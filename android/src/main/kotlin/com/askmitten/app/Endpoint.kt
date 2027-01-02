package com.askmitten.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.concurrent.thread

// Where the in-app loop sends model requests and the bearer it sends. Normally that is Mitten's proxy (api.askmitten.com
// for release builds, api-dev.askmitten.com for debug ones) with this install's token, which the proxy mints on first use. A developer key that scripts/dev-key.sh writes to
// files/model-key overrides it and goes straight to OpenRouter. The APK holds no key, and app-private files are excluded
// from backup and device transfer.
object Endpoint {
    const val OPENROUTER = "https://openrouter.ai/api/v1"
    const val PROXY = BuildConfig.HOSTED_BASE
    const val KEY_FILE = "model-key"
    const val TOKEN_FILE = "install-token"
    // Debuggable builds only: a stand-in for OpenRouter (scripts/fake-provider.sh), or a proxy running locally (proxy/README.md).
    const val BASE_FILE = "model-base-url"
    const val PROXY_FILE = "proxy-base-url"
    // Debuggable builds only: one OpenRouter model id in place of Chat.MODEL, for comparing models (evals/run --model).
    const val MODEL_FILE = "model"
    private const val WARM_EVERY_MS = 30_000L
    // The proxy drops a longer X-Mitten-Steps, and stores at most 30 commands of one reply.
    private const val MAX_STEPS = 30

    // What an overridden base gets instead of the key, which goes to the real host only.
    private const val PLACEHOLDER_BEARER = "local-dev"

    // bearer is null for the proxy, whose bearer is this install's token().
    class Config(val base: String, val bearer: String?, val proxy: Boolean, val model: String = Chat.MODEL) {
        // Mitten's own endpoint or a debug stand-in for it; a user's own key goes to OpenRouter and gets no Mitten headers.
        val ours get() = base != OPENROUTER
    }

    // What the proxy records with each turn: who started the run, which turn it is (0 for a rule's condition check), the app
    // version and, in a run, when the commands before it ran, as "started-ended" in milliseconds before now: the phone's
    // clock may be wrong. With "share usage stats" off, traced false, or a client's page read in this run, it asks the proxy to keep no record of the call at all.
    fun tag(c: HttpURLConnection, ep: Config, source: RunSource, turn: Int, steps: List<AgentLoop.Step>? = null, traced: Boolean = true) {
        if (!ep.ours) return
        c.setRequestProperty("X-Mitten-Source", source.name.lowercase())
        c.setRequestProperty("X-Mitten-Turn", turn.toString())
        c.setRequestProperty("X-Mitten-Version", BuildConfig.VERSION_NAME)
        if (!traced || !Analytics.shared || AgentLoop.untraced()) c.setRequestProperty("X-Mitten-Trace", "off")
        val now = SystemClock.elapsedRealtime()
        steps?.let { l -> c.setRequestProperty("X-Mitten-Steps", l.take(MAX_STEPS).joinToString(",") { "${now - it.from}-${now - it.to}" }.ifEmpty { "none" }) }
    }

    // Tells the proxy a run is over, so its record holds the whole run. The commands no turn reported go without their
    // results: what the model never saw doesn't leave the phone for this.
    fun ended(ctx: Context, session: String, source: RunSource, task: String, answer: String?, startedAt: Long, e: AgentLoop.Ending, why: String?, steps: List<AgentLoop.Step>, traced: Boolean) {
        val ep = load(ctx)
        if (!ep.proxy) return
        val bearer = line(ctx, TOKEN_FILE) ?: return
        // The run's own wake lock is gone by now.
        val lock = ctx.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mitten:run-end").apply { acquire(20_000L) }
        try {
            val c = open(ctx, "${ep.base}/runs/end")
            try {
                c.requestMethod = "POST"
                c.instanceFollowRedirects = false
                c.doOutput = true
                c.connectTimeout = 8_000
                c.readTimeout = 8_000
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept-Encoding", "identity")
                c.setRequestProperty("Authorization", "Bearer $bearer")
                tag(c, ep, source, 0, traced = traced)
                val now = SystemClock.elapsedRealtime()
                val body = JSONObject()
                    .put("session_id", session)
                    .put("task", task)
                    .put("answer", answer)
                    .put("outcome", e.outcome.name.lowercase())
                    .put("reason", why)
                    .put("started", now - startedAt)
                    .put("ended", now - e.at)
                    .put("steps", JSONArray(steps.take(MAX_STEPS).map {
                        JSONObject().put("name", it.call.name).put("arguments", it.call.arguments)
                            .put("started", now - it.from).put("ended", now - it.to).put("failed", it.failed)
                    }))
                    .toString().toByteArray()
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
                val code = c.responseCode
                if (code !in 200..299) throw http(code, "")
            } finally {
                c.disconnect()
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    // A stand-in for OpenRouter wins, then a local proxy (both debug-only test setups), then a developer key, then the proxy.
    fun choose(key: String?, base: String?, proxyBase: String?): Config = when {
        base != null && base != OPENROUTER -> Config(base, PLACEHOLDER_BEARER, proxy = false)
        proxyBase != null -> Config(proxyBase, null, proxy = true)
        key != null -> Config(OPENROUTER, key, proxy = false)
        else -> Config(PROXY, null, proxy = true)
    }

    fun load(ctx: Context): Config {
        fun url(name: String) = if (debuggable(ctx)) line(ctx, name)?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.trimEnd('/') else null
        val c = choose(line(ctx, KEY_FILE), url(BASE_FILE), url(PROXY_FILE))
        val model = if (debuggable(ctx)) line(ctx, MODEL_FILE) else null
        return if (model == null) c else Config(c.base, c.bearer, c.proxy, model)
    }

    private fun line(ctx: Context, name: String): String? =
        runCatching { File(ctx.filesDir, name).takeIf { it.isFile }?.useLines { it.firstOrNull() }?.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }

    private fun debuggable(ctx: Context) = ctx.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    // No network that reaches the internet. Validation isn't required: some networks fail Android's check and still work.
    fun offline(ctx: Context): Boolean {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return true
        return !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    // Requests go through the current network's own pool: the shared pool keeps sockets from a network that has gone, and a
    // request sent on one waits out the whole read timeout. The Network object is kept because each one has its own pool.
    @Volatile
    private var net: android.net.Network? = null

    // Each Network object has its own connection pool, so a spare opened through a new one never reuses a socket that went dead.
    fun fresh(ctx: Context): android.net.Network? = ctx.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork

    fun adopt(n: android.net.Network) {
        net = n
    }

    fun open(ctx: Context, url: String, via: android.net.Network? = null): HttpURLConnection {
        val u = URL(url)
        // The debug stand-ins on this phone are reached over loopback, which needs no network.
        if (u.host == "127.0.0.1" || u.host == "localhost") return u.openConnection() as HttpURLConnection
        val n = via ?: run {
            val active = fresh(ctx) ?: throw IOException("no network connection")
            net?.takeIf { it == active } ?: active.also { net = it }
        }
        return n.openConnection(u) as HttpURLConnection
    }

    // An HTTP error from the model host, with the parts of its JSON error body the app acts on.
    class Http(val code: Int, val kind: String?, val detail: String, val resetsAt: Instant?, message: String = "HTTP $code: ${detail.take(300)}") : IOException(message)

    fun http(code: Int, body: String): Http {
        val e = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
        fun str(k: String) = e?.takeIf { it.has(k) && !it.isNull(k) }?.optString(k)?.takeIf { it.isNotEmpty() }
        return Http(code, str("limit") ?: str("code"), str("message") ?: body, str("resets_at")?.let { runCatching { Instant.parse(it) }.getOrNull() })
    }

    // The proxy's spending limits; none is worth retrying before the reset.
    fun limited(e: Http) = e.code == 429 && e.kind?.endsWith("_limit") == true

    // The proxy takes no version this old any more (MIN_VERSION in proxy/cloudflare.config.ts). Nothing remembers it, so the next
    // request goes through once it does again.
    fun tooOld(e: Throwable) = e is Http && e.kind == "too_old"

    const val TOO_OLD = "This version of me is too old to work. Install the newest one over it, and everything you saved stays."

    // What the user reads when a limit stops a task, with the reset in the phone's own time.
    fun limitText(e: Http, zone: ZoneId, can: String = "take new tasks", clock: (LocalTime) -> String): String {
        val at = e.resetsAt?.let { clock(it.atZone(zone).toLocalTime()) } ?: "midnight UTC"
        return when (e.kind) {
            "global_limit" -> "Mitten's free AI has reached its limit for everyone today. It's back at $at."
            "network_limit" -> "Your internet connection has used its free allowance for today; many people can share one. It's back at $at, and another network may work now."
            "calls_limit" -> "I've written out as many calls as I can for everyone today. I can $can again at $at."
            "your_calls_limit" -> "I've written out as many of your calls as I can today. I can $can again at $at."
            "network_calls_limit" -> "I've written out as many calls as I can today for your internet connection; many people can share one. I can $can again at $at, and another network may work now."
            else -> "You've used today's free allowance. I can $can again at $at."
        }
    }

    // `phone search`, answered by the proxy: a few web results read by the model, in one call. True with the answer, false
    // with an error for the agent; the flag, not the text, says which, since a web page can make the answer say anything.
    fun search(ctx: Context, query: String): Pair<Boolean, String> {
        val fallback = "use phone link with a Google search instead"
        val (code, text) = ask(ctx, "search", JSONObject().put("query", query), 50_000)
            ?: return false to "error: web search needs Mitten's server, which this setup doesn't use; $fallback"
        return try {
            if (code == 0) return false to "error: the web search couldn't be reached; check the internet connection, or $fallback"
            // A server from before search answers 404 for the route.
            if (code == 404) return false to "error: web search isn't available yet; $fallback"
            if (code !in 200..299) return false to "error: ${http(code, text).detail.take(160).trimEnd('.')}; $fallback"
            JSONObject(text).optString("answer").takeIf { it.isNotBlank() }?.let { true to it }
                ?: (false to "error: the web search found no answer; $fallback")
        } catch (e: org.json.JSONException) {
            false to "error: the web search sent a broken answer; $fallback"
        }
    }

    // The answer with its point on a 0–999 grid, or with failed set, an error for the agent.
    class Seen(val answer: String, val x: Int? = null, val y: Int? = null, val failed: Boolean = false)

    // A server without /v1/look answered 404; nothing more is sent there until the app restarts.
    @Volatile
    private var noLook = false

    const val NO_LOOK = "error: looking at the screen isn't available yet; work from phone screen"

    fun canLook(ctx: Context) = !noLook && load(ctx).proxy

    // `phone look`: the proxy's small vision model answers a question about one screenshot.
    fun look(ctx: Context, question: String, jpeg: ByteArray): Seen {
        val fallback = "work from phone screen"
        if (noLook) return Seen(NO_LOOK, failed = true)
        val image = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
        val (code, text) = ask(ctx, "look", JSONObject().put("question", question).put("image", image), 25_000)
            ?: return Seen("error: looking at the screen needs Mitten's server, which this setup doesn't use; $fallback", failed = true)
        if (code == 404) {
            noLook = true
            return Seen(NO_LOOK, failed = true)
        }
        if (code == 0) return Seen("error: the screenshot reader couldn't be reached; check the internet connection, or $fallback", failed = true)
        if (code !in 200..299) return Seen("error: ${http(code, text).detail.take(160).trimEnd('.')}; $fallback", failed = true)
        return try {
            val o = JSONObject(text)
            val p = o.optJSONArray("point")
            Seen(o.optString("answer"), p?.optInt(0), p?.optInt(1))
        } catch (e: org.json.JSONException) {
            Seen("error: the screenshot reader sent a broken answer; $fallback", failed = true)
        }
    }

    const val PHOTO_AGAIN = "I don't keep photos, so to try again, share it again."

    // What a photo the user shared holds, written out by the proxy, or null and what to tell the user.
    fun photo(ctx: Context, jpeg: ByteArray, session: String, opened: (HttpURLConnection) -> Unit): Pair<String?, String> {
        val json = JSONObject().put("image", android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)).put("session_id", session)
        // The proxy itself gives up after 45 seconds.
        val (code, text) = ask(ctx, "photo", json, 50_000, opened)
            ?: return null to "Reading a photo needs Mitten's server, which this setup doesn't use."
        if (code == 0) return null to (if (offline(ctx)) "I'm offline, so I couldn't read the photo." else "I couldn't reach the AI model to read the photo.") + " $PHOTO_AGAIN"
        // A server from before photos answers 404 for the route.
        if (code == 404) return null to "Reading photos isn't available yet."
        if (code !in 200..299) {
            val e = http(code, text)
            return null to when {
                limited(e) -> limitText(e, ZoneId.systemDefault()) { Wording.clockText(ctx, it) }
                tooOld(e) -> TOO_OLD
                // The service's own trouble, which another try won't change.
                e.kind == "upstream_auth" || e.kind == "upstream_credits" -> "I couldn't read the photo. ${e.detail}"
                else -> "I couldn't read the photo. $PHOTO_AGAIN"
            }
        }
        return runCatching { JSONObject(text).getString("answer") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { it to "" } ?: (null to "I couldn't read the photo. $PHOTO_AGAIN")
    }

    const val OFFLINE = "i couldn't send this call. check the internet connection and try again."
    const val CALL_FAILED = "writing out this call didn't work. try again in a few minutes."

    // A recorded call as CallAudio converts it, written out by the proxy: its answer, or null and what to tell the user.
    fun transcribe(ctx: Context, sound: ByteArray, terms: List<String>): Pair<JSONObject?, String> {
        val audio = android.util.Base64.encodeToString(sound, android.util.Base64.NO_WRAP)
        val t0 = SystemClock.elapsedRealtime()
        // The proxy itself gives up after 75 seconds.
        val (code, text) = ask(ctx, "transcribe", JSONObject().put("audio", audio).put("format", "ogg").put("terms", JSONArray(terms)), 90_000)
            ?: return null to "writing out calls needs Mitten's server, which this setup doesn't use."
        Log.i(AgentLoop.TAG, "transcribe · ${sound.size / 1024} KB · HTTP $code · ${SystemClock.elapsedRealtime() - t0} ms")
        if (code == 0) return null to OFFLINE
        // A server from before calls answers 404 for the route.
        if (code == 404) return null to "writing out calls isn't available yet."
        if (code !in 200..299) {
            val e = http(code, text)
            if (tooOld(e)) return null to TOO_OLD.lowercase()
            if (!limited(e)) return null to CALL_FAILED
            val why = limitText(e, ZoneId.systemDefault(), "write out calls") { Wording.clockText(ctx, it) }.lowercase()
            // The next call may come in on another network, which has its own allowance.
            if (e.kind?.startsWith("network_") == true) return null to why
            e.resetsAt?.let { Prefs.setCallsBackAt(ctx, it.toEpochMilli()) }
            return null to "$why until then i won't pick up new calls by myself."
        }
        return runCatching { JSONObject(text).also { it.getJSONArray("segments") } }.getOrNull()?.let { it to "" }
            ?: (null to CALL_FAILED)
    }

    // POSTs JSON to one of the proxy's own routes with this install's token, renewing it once on a 401. Null when this setup
    // doesn't use the proxy; code 0 when it couldn't be reached.
    private fun ask(ctx: Context, route: String, json: JSONObject, readTimeout: Int, opened: (HttpURLConnection) -> Unit = {}): Pair<Int, String>? {
        val ep = load(ctx)
        if (!ep.proxy) return null
        val body = json.toString().toByteArray()
        fun post(bearer: String): Pair<Int, String> {
            val c = open(ctx, "${ep.base}/$route")
            try {
                opened(c)
                c.requestMethod = "POST"
                c.instanceFollowRedirects = false
                c.doOutput = true
                c.connectTimeout = 15_000
                c.readTimeout = readTimeout
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept-Encoding", "identity")
                c.setRequestProperty("Authorization", "Bearer $bearer")
                c.setRequestProperty("X-Mitten-Version", BuildConfig.VERSION_NAME)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                return code to text
            } finally {
                c.disconnect()
            }
        }
        return try {
            val first = token(ctx, ep)
            val out = post(first)
            if (out.first == 401) post(renew(ctx, ep, first)) else out
        } catch (e: IOException) {
            0 to ""
        }
    }

    // This install's proxy token, minted on first use and kept in app-private files.
    @Synchronized
    fun token(ctx: Context, ep: Config): String = line(ctx, TOKEN_FILE) ?: mint(ctx, ep)

    // A new token after the proxy refused `refused`, unless another thread has replaced it already.
    @Synchronized
    fun renew(ctx: Context, ep: Config, refused: String): String = line(ctx, TOKEN_FILE)?.takeIf { it != refused } ?: mint(ctx, ep)

    private fun mint(ctx: Context, ep: Config): String {
        val c = open(ctx, "${ep.base}/install")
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

    // One short request outside a run, for a rule's condition check: true for yes, false for no. It goes where runs go,
    // with the same token, so it counts against this install's daily allowance like any model turn.
    // owned: made for the run going on, which pays for it and whose Stop closes it; a rule's condition check belongs to none.
    fun yes(ctx: Context, prompt: List<String>, source: RunSource = RunSource.RULE, what: String = "rule check", deadlineMs: Int? = null, owned: Boolean = true): Boolean {
        val word = said(ctx, prompt, source = source, what = what, deadlineMs = deadlineMs, owned = owned).trim().lowercase()
        return when {
            word.startsWith("yes") -> true
            word.startsWith("no") -> false
            else -> throw IOException("the check answered \"${word.take(20)}\"")
        }
    }

    // The same short request, for a check that answers in a few words.
    // whole: an answer cut off at maxTokens throws, so a name cut short never counts as one.
    // traced: false for a client's own words, which the proxy must never keep, whatever "share usage stats" says.
    // model: the only one whose answer counts. A proxy from before it was allowed runs its own, which gets more wrong with a prompt made for this one.
    fun said(ctx: Context, prompt: List<String>, maxTokens: Int = 5, source: RunSource = RunSource.RULE, whole: Boolean = false, what: String = "rule check", deadlineMs: Int? = null, owned: Boolean = true, traced: Boolean = true, model: String? = null): String {
        val ep = load(ctx)
        val body = Chat.verdict(prompt, model ?: ep.model, maxTokens).toString().toByteArray()
        // The check runs while the screen may be off; a short wake lock keeps the phone from dozing mid-request.
        val lock = ctx.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mitten:rule-check").apply { acquire(maxOf(40_000L, deadlineMs?.toLong() ?: 0)) }
        try {
            val bearer = ep.bearer ?: token(ctx, ep)
            return try {
                ask(ctx, ep, bearer, body, source, whole, what, deadlineMs, owned, traced, model)
            } catch (e: Http) {
                if (e.code != 401 || !ep.proxy || ep.bearer != null) throw e
                Log.w(AgentLoop.TAG, "$what: the proxy refused this install's token; getting a new one")
                ask(ctx, ep, renew(ctx, ep, bearer), body, source, whole, what, deadlineMs, owned, traced, model)
            }
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    // Opened like a model turn and not disconnected after a whole answer, so it reuses the warmed connection: a new
    // connection on a lossy link took this check 5–8 s while the proxy answered it in 0.3 s.
    private fun ask(ctx: Context, ep: Config, bearer: String, body: ByteArray, source: RunSource, whole: Boolean, what: String, deadlineMs: Int?, owned: Boolean, traced: Boolean, model: String?): String {
        val t0 = SystemClock.elapsedRealtime()
        val owner = if (owned) AgentLoop.owner() else null
        val c = open(ctx, "${ep.base}/chat/completions")
        // Listed with the run's own requests, so Stop closes this one too.
        val conns = AgentLoop.conns(owner)?.also { it += c }
        var ok = false
        // A deadline bounds connect, send and every read together: closing the connection ends a read still waiting.
        val cut = deadlineMs?.let { java.util.Timer("mitten-deadline", true).apply { schedule(kotlin.concurrent.timerTask { c.disconnect() }, it.toLong()) } }
        try {
            c.requestMethod = "POST"
            c.instanceFollowRedirects = false
            c.doOutput = true
            c.connectTimeout = deadlineMs ?: 10_000
            c.readTimeout = deadlineMs ?: 20_000
            c.setFixedLengthStreamingMode(body.size)
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "text/event-stream")
            c.setRequestProperty("Accept-Encoding", "identity")
            c.setRequestProperty("X-Title", "Mitten")
            c.setRequestProperty("Authorization", "Bearer $bearer")
            tag(c, ep, source, 0, traced = traced)
            c.connect()
            val connected = SystemClock.elapsedRealtime() - t0
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            if (code !in 200..299) throw http(code, runCatching { c.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty())
            val s = Chat.Stream()
            // Read past [DONE] to the end of the body, as a model turn does, so the connection goes back to the pool.
            c.inputStream.bufferedReader(Charsets.UTF_8).use { rd ->
                var open = true
                while (true) {
                    val line = rd.readLine() ?: break
                    if (open) open = s.line(line)
                }
            }
            s.failure()?.let { throw IOException(it.message) }
            val r = s.reply()
            val u = r.usage
            // A broken stream carries no usage, so a failed attempt's cost, if any, goes uncounted.
            u?.cost?.let { AgentLoop.charge(owner, it) }
            ok = true
            Log.i(AgentLoop.TAG, "$what · ${r.model ?: "?"} · ${r.provider ?: "?"} · connect $connected ms, all ${SystemClock.elapsedRealtime() - t0} ms · ${u?.prompt ?: "?"} in, ${u?.completion ?: "?"} out" +
                (u?.cost?.let { " · $" + "%.6f".format(java.util.Locale.ROOT, it) } ?: "") + " · said " + r.text.trim().lowercase().let { if (it.startsWith("yes")) "yes" else if (it.startsWith("no")) "no" else "other" } +
                if (r.finish == "length") ", cut off" else "")
            if (model != null && r.model?.startsWith(model) != true) throw IOException("another model answered")
            if (whole && r.finish == "length") throw IOException("the check's answer was cut off")
            return r.text
        } finally {
            cut?.cancel()
            conns?.remove(c)
            if (!ok) c.disconnect()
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
                val c = open(ctx, "${ep.base}/models")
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
