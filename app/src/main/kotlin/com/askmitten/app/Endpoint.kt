package com.askmitten.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.concurrent.thread

// Where the in-app loop sends model requests and the bearer it sends. Normally that is Mitten's proxy at api.askmitten.com
// with this install's token, which the proxy mints on first use. A developer key that scripts/dev-key.sh writes to
// files/model-key overrides it and goes straight to OpenRouter. The APK holds no key, and app-private files are excluded
// from backup and device transfer.
object Endpoint {
    const val OPENROUTER = "https://openrouter.ai/api/v1"
    const val PROXY = "https://api.askmitten.com/v1"
    const val KEY_FILE = "model-key"
    const val TOKEN_FILE = "install-token"
    // Debuggable builds only: a stand-in for OpenRouter (scripts/fake-provider.sh), or a proxy running locally (proxy/README.md).
    const val BASE_FILE = "model-base-url"
    const val PROXY_FILE = "proxy-base-url"
    private const val WARM_EVERY_MS = 30_000L

    // What an overridden base gets instead of the key, which goes to the real host only.
    private const val PLACEHOLDER_BEARER = "local-dev"

    // bearer is null for the proxy, whose bearer is this install's token().
    class Config(val base: String, val bearer: String?, val proxy: Boolean)

    // A stand-in for OpenRouter wins, then a local proxy (both debug-only test setups), then a developer key, then the proxy.
    fun choose(key: String?, base: String?, proxyBase: String?): Config = when {
        base != null && base != OPENROUTER -> Config(base, PLACEHOLDER_BEARER, proxy = false)
        proxyBase != null -> Config(proxyBase, null, proxy = true)
        key != null -> Config(OPENROUTER, key, proxy = false)
        else -> Config(PROXY, null, proxy = true)
    }

    fun load(ctx: Context): Config {
        fun url(name: String) = if (debuggable(ctx)) line(ctx, name)?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.trimEnd('/') else null
        return choose(line(ctx, KEY_FILE), url(BASE_FILE), url(PROXY_FILE))
    }

    private fun line(ctx: Context, name: String): String? =
        runCatching { File(ctx.filesDir, name).takeIf { it.isFile }?.useLines { it.firstOrNull() }?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun debuggable(ctx: Context) = ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    // An HTTP error from the model host, with the parts of its JSON error body the app acts on.
    class Http(val code: Int, val kind: String?, val detail: String, val resetsAt: Instant?, message: String = "HTTP $code: ${detail.take(300)}") : IOException(message)

    fun http(code: Int, body: String): Http {
        val e = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
        fun str(k: String) = e?.takeIf { it.has(k) && !it.isNull(k) }?.optString(k)?.takeIf { it.isNotEmpty() }
        return Http(code, str("code"), str("message") ?: body, str("resets_at")?.let { runCatching { Instant.parse(it) }.getOrNull() })
    }

    // The proxy's spending limits; neither is worth retrying before the reset.
    fun limited(e: Http) = e.code == 429 && (e.kind == "daily_limit" || e.kind == "global_limit")

    // What the user reads when a limit stops a task, with the reset in the phone's own time.
    fun limitText(e: Http, zone: ZoneId, clock: (LocalTime) -> String): String {
        val at = e.resetsAt?.let { clock(it.atZone(zone).toLocalTime()) } ?: "midnight UTC"
        return if (e.kind == "global_limit") "Mitten's free AI has reached its limit for everyone today. It's back at $at."
        else "You've used today's free allowance. I can take new tasks again at $at."
    }

    // This install's proxy token, minted on first use and kept in app-private files.
    @Synchronized
    fun token(ctx: Context, ep: Config): String = line(ctx, TOKEN_FILE) ?: mint(ctx, ep)

    // A new token after the proxy refused `refused`, unless another thread has replaced it already.
    @Synchronized
    fun renew(ctx: Context, ep: Config, refused: String): String = line(ctx, TOKEN_FILE)?.takeIf { it != refused } ?: mint(ctx, ep)

    private fun mint(ctx: Context, ep: Config): String {
        val c = URL("${ep.base}/install").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 15_000
            c.doOutput = true
            c.setFixedLengthStreamingMode(0)
            c.setRequestProperty("Accept-Encoding", "identity")
            c.outputStream.close()
            val code = c.responseCode
            if (code !in 200..299) throw http(code, runCatching { c.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty())
            val token = c.inputStream.bufferedReader().use { JSONObject(it.readText()).optString("token") }
            if (token.isBlank() || token.any { it.isWhitespace() }) throw IOException("the proxy sent no token")
            val tmp = File(ctx.filesDir, "$TOKEN_FILE.tmp")
            tmp.writeText(token + "\n")
            if (!tmp.renameTo(File(ctx.filesDir, TOKEN_FILE))) throw IOException("couldn't save the install token")
            Log.i(AgentLoop.TAG, "install token saved")
            return token
        } finally {
            c.disconnect()
        }
    }

    @Volatile
    private var warmedAt = 0L

    // Opens the TLS connection while the sheet is up, so the first model request reuses it from the pool. On the proxy,
    // the first open also fetches the install token, so the first task doesn't wait for it.
    fun warm(context: Context) {
        val ctx = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        if (warmedAt > 0 && now - warmedAt < WARM_EVERY_MS) return
        warmedAt = now
        thread(name = "mitten-warm", isDaemon = true) {
            if (!Prefs.inApp(ctx)) return@thread
            val ep = load(ctx)
            val t0 = SystemClock.elapsedRealtime()
            runCatching {
                val c = URL("${ep.base}/models").openConnection() as HttpURLConnection
                c.requestMethod = "HEAD"
                c.connectTimeout = 10_000
                c.readTimeout = 10_000
                c.setRequestProperty("Accept-Encoding", "identity")
                val code = c.responseCode
                (if (code < 400) c.inputStream else c.errorStream)?.close()
                Log.i(AgentLoop.TAG, "warmed ${ep.base} in ${SystemClock.elapsedRealtime() - t0} ms ($code)")
                if (ep.proxy) token(ctx, ep)
            }.onFailure { Log.w(AgentLoop.TAG, "warm failed: $it") }
        }
    }
}
