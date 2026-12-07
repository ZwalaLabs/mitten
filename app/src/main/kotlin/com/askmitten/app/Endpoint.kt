package com.askmitten.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

// Where the in-app loop sends model requests and the bearer it sends. Until the api.askmitten.com proxy lands this is OpenRouter
// with a developer key that scripts/dev-key.sh writes to files/model-key; the proxy slice swaps BASE and sends this install's token instead.
// Nothing here ships a key: the APK holds none, and app-private files are excluded from backup and device transfer.
object Endpoint {
    const val BASE = "https://openrouter.ai/api/v1"
    const val KEY_FILE = "model-key"
    // Debuggable builds only, so scripts/fake-provider.sh can point the loop at a local stand-in.
    const val BASE_FILE = "model-base-url"
    private const val WARM_EVERY_MS = 30_000L

    // What an overridden base gets instead of the key, which goes to the real host only.
    private const val PLACEHOLDER_BEARER = "local-dev"

    class Config(val base: String, val bearer: String?)

    fun load(ctx: Context): Config? {
        val key = line(ctx, KEY_FILE)
        val base = if (debuggable(ctx)) line(ctx, BASE_FILE)?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.trimEnd('/') else null
        if (base != null && base != BASE) return Config(base, PLACEHOLDER_BEARER)
        return key?.let { Config(BASE, it) }
    }

    fun ready(ctx: Context) = load(ctx) != null

    private fun line(ctx: Context, name: String): String? =
        runCatching { File(ctx.filesDir, name).takeIf { it.isFile }?.useLines { it.firstOrNull() }?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun debuggable(ctx: Context) = ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    @Volatile
    private var warmedAt = 0L

    // Opens the TLS connection while the sheet is up, so the first model request reuses it from the pool.
    fun warm(context: Context) {
        val ctx = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        if (warmedAt > 0 && now - warmedAt < WARM_EVERY_MS) return
        warmedAt = now
        thread(name = "mitten-warm", isDaemon = true) {
            if (!Prefs.inApp(ctx)) return@thread
            val ep = load(ctx) ?: return@thread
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
            }.onFailure { Log.w(AgentLoop.TAG, "warm failed: $it") }
        }
    }
}
