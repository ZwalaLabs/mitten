package com.askmitten.app

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.posthog.PersonProfiles
import com.posthog.PostHog
import com.posthog.PostHogBootstrapConfig
import com.posthog.PostHogEvent
import com.posthog.android.PostHogAndroid
import com.posthog.android.PostHogAndroidConfig
import com.posthog.internal.PostHogNetworkStatus
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import kotlin.concurrent.thread

// How the app is used, sent to PostHog: counts, states and timings only. Never what the user
// asked, screen or notification text, names, or other apps' package names; task records go through the proxy instead.
// A build without a PostHog token (mitten.posthog.dev or .prod in gradle.properties) never sets the SDK up and sends nothing,
// and neither does one whose user turned "share usage stats" off in Settings.
object Analytics {
    private const val TAG = "mitten-analytics"
    private const val LOCAL_ID = "analytics-id"
    private const val PREFS = "mitten-analytics"
    private const val FIRST_OPEN = "first_open"
    private const val CHECKS = "checks"
    private const val CHECKS_AT = "checks_at"
    private const val LINKED = "linked_id"
    private const val CHECKS_EVERY_MS = 6 * 60 * 60 * 1000L
    private const val EARLY_MAX = 200

    // Everything else is dropped before it is queued, so an SDK default turned on later can't send something unvetted.
    private val EVENTS = setOf(
        "setup_started", "setup_step", "restricted_help", "setup_done", "checks",
        "run_started", "run_ended", "approval", "sheet_opened", "sheet_submitted", "sheet_abandoned", "saved_task_created",
        "\$screen", "\$exception", "Application Installed", "Application Updated", "Application Opened", "Application Backgrounded",
    )

    val available get() = BuildConfig.POSTHOG_KEY.isNotEmpty()

    // The user's "share usage stats" switch, which also tells the proxy not to keep task records (Endpoint.tag).
    @Volatile
    var shared = true
        private set

    val on get() = available && shared

    // Whether the hosted proxy keeps task records of this install's runs: only runs of the in-app loop that go through it.
    fun records(ctx: Context) = Prefs.inApp(ctx) && Endpoint.load(ctx).proxy

    // Events from before the SDK is set up (it waits for the install token), sent once it is.
    private val early = ArrayList<Pair<String, Map<String, Any>>>()

    @Volatile
    private var ready = false

    fun start(app: Application) {
        shared = Prefs.usageStats(app)
        if (!on) {
            Log.i(TAG, if (available) "off: usage stats turned off" else "off: this build has no PostHog token")
            return
        }
        prefs(app).let { if (!it.contains(FIRST_OPEN)) it.edit().putLong(FIRST_OPEN, System.currentTimeMillis()).apply() }
        thread(name = "mitten-analytics", isDaemon = true) {
            // The proxy names an install by its token, so the token is fetched now rather than at the first task: setup's
            // events then carry the same id as the install's runs and its records in the proxy.
            runCatching {
                val ep = Endpoint.load(app)
                if (!File(app.filesDir, Endpoint.TOKEN_FILE).isFile && Prefs.inApp(app) && ep.proxy && !Endpoint.offline(app)) Endpoint.token(app, ep)
            }.onFailure { Log.w(TAG, "no install token yet: ${it.javaClass.simpleName}") }
            val id = installId(app)
            Handler(Looper.getMainLooper()).post { setup(app, id) }
        }
    }

    private fun setup(app: Application, id: String) {
        // Turned off while the install token was fetched, or set up already by a second start(): the switch starts it again.
        if (!on || ready) return
        val config = PostHogAndroidConfig(BuildConfig.POSTHOG_KEY, BuildConfig.POSTHOG_HOST).apply {
            captureDeepLinks = false
            // Its screen names are class or title strings; only show()'s own page names go out as \$screen.
            captureScreenViews = false
            // Requests still arrive from the phone's IP address, so each PostHog project must have "Discard client IP data" on.
            disableGeoIp = true
            captureElementInteractions = false
            capturePushNotificationSubscriptions = false
            capturePushNotificationOpened = false
            sessionReplay = false
            surveys = false
            preloadFeatureFlags = false
            sendFeatureFlagEvent = false
            setDefaultPersonProperties = false
            // A person per install, so "email us and we'll delete yours" can delete it with its events.
            personProfiles = PersonProfiles.ALWAYS
            bootstrap = PostHogBootstrapConfig(distinctId = id)
            // Does nothing unless the PostHog project's own exception autocapture setting is on.
            errorTrackingConfig.autoCapture = true
            errorTrackingConfig.inAppIncludes.add("com.askmitten.app")
            debug = BuildConfig.DEBUG
            addBeforeSend { clean(app, it) }
            // Opting out stops new events but not the queue's timer, which would still send what was queued: while off, the
            // queue sees no network, so those wait on the phone and go only if the user turns usage stats back on.
            networkStatus = object : PostHogNetworkStatus {
                override fun isConnected() = on && !Endpoint.offline(app)
            }
        }
        PostHogAndroid.setup(app, config)
        // The SDK keeps an opt-out from an earlier process.
        PostHog.optIn()
        val held = synchronized(early) {
            ready = true
            early.toList().also { early.clear() }
        }
        held.forEach { (e, p) -> PostHog.capture(e, properties = p) }
        link(app)
        Log.i(TAG, "on: PostHog set up for install $id")
    }

    // The switch in Settings. Off, nothing more is captured or sent; on again, the SDK is set up if this process skipped it.
    fun share(app: Application, yes: Boolean) {
        Prefs.setUsageStats(app, yes)
        shared = yes
        Log.i(TAG, if (yes) "usage stats on" else "usage stats off")
        if (!yes) {
            synchronized(early) { early.clear() }
            synchronized(this) { run = null }
        }
        if (!available) return
        when {
            !yes -> if (ready) PostHog.optOut()
            ready -> {
                PostHog.optIn()
                link(app)
            }
            else -> start(app)
        }
    }

    private val common by lazy {
        mapOf(
            "app_version" to BuildConfig.VERSION_NAME,
            "build" to if (BuildConfig.DEBUG) "dev" else "prod",
            "sdk" to Build.VERSION.SDK_INT,
            "oem" to Build.MANUFACTURER,
            "brand" to Build.BRAND,
            "model" to Build.MODEL,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun clean(ctx: Context, e: PostHogEvent): PostHogEvent? {
        // link() sets both ids itself.
        if (e.event == ALIAS) return e
        if (e.event !in EVENTS) return null
        val p = e.properties ?: mutableMapOf()
        p.putAll(common)
        p["installer"] = installer(ctx)
        (p["\$exception_list"] as? List<*>)?.let { p["\$exception_list"] = it.mapNotNull { x -> (x as? Map<String, Any?>)?.let(::exception) } }
        p.remove("\$exception_steps")
        val (id, from) = identity(ctx)
        p["id_from"] = from
        return e.copy(distinctId = id, properties = p)
    }

    // An exception's message can quote what it was handling, which may be the user's words or a screen; type and frames stay.
    private val EXCEPTION_KEYS = setOf("type", "mechanism", "module", "thread_id", "stacktrace")

    private fun exception(m: Map<String, Any?>) = m.filterKeys { it in EXCEPTION_KEYS }

    private const val ALIAS = "\$create_alias"

    // When the id changes (the first token after a local id, or a new token after the proxy refused one), the old id is
    // aliased to the new one, so the events sent under it stay with the id Settings shows and are deleted with it.
    // PostHog.alias() would send the SDK's own distinct id, which clean() never uses, so its event is sent here by hand.
    // Skipped while off, so the alias waits in LINKED's old value and is sent when usage stats are back on.
    private fun link(ctx: Context) {
        if (!ready || !on) return
        val now = installId(ctx)
        val p = prefs(ctx)
        val before = p.getString(LINKED, null)
        if (before == now) return
        p.edit().putString(LINKED, now).apply()
        if (before != null) PostHog.capture(ALIAS, distinctId = before, properties = mapOf("alias" to now))
    }

    private var installerKind: String? = null

    // Only the kind of install: another app's package name never leaves the phone.
    private fun installer(ctx: Context): String = installerKind ?: run {
        @Suppress("DEPRECATION")
        val pkg = runCatching {
            if (Build.VERSION.SDK_INT >= 30) ctx.packageManager.getInstallSourceInfo(ctx.packageName).installingPackageName
            else ctx.packageManager.getInstallerPackageName(ctx.packageName)
        }.getOrNull()
        when (pkg) {
            null -> "unknown"
            "com.android.vending" -> "play"
            "com.android.shell" -> "adb"
            else -> "other"
        }.also { installerKind = it }
    }

    // The proxy's idHash (proxy/src/token.ts): SHA-256 of the install id in the token mt1.<id>.<sig>, first 6 bytes as hex.
    // With no token (the user's own key, or offline so far) a random id kept here stands in, hashed the same way.
    // Empty in a build without a PostHog token and no install token yet: nothing is filed under an id then.
    fun installId(ctx: Context): String = identity(ctx).first

    fun hash(id: String): String = MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(Locale.ROOT, it) }

    @Volatile
    private var cached: Triple<Long, String, String>? = null

    private fun identity(ctx: Context): Pair<String, String> {
        val file = File(ctx.filesDir, Endpoint.TOKEN_FILE)
        val stamp = file.lastModified()
        cached?.takeIf { it.first == stamp }?.let { return it.second to it.third }
        val token = runCatching { file.takeIf { it.isFile }?.useLines { it.firstOrNull() }?.trim() }.getOrNull()
        val id = token?.split('.')?.takeIf { it.size == 3 && it[0] == "mt1" && it[1].isNotEmpty() }?.get(1)
        val r = if (id != null) hash(id) to "token" else if (available) hash(localId(ctx)) to "local" else return "" to "none"
        val changed = cached != null && cached?.second != r.first
        cached = Triple(stamp, r.first, r.second)
        if (changed) Handler(Looper.getMainLooper()).post { link(ctx) }
        return r
    }

    @Synchronized
    private fun localId(ctx: Context): String {
        val f = File(ctx.filesDir, LOCAL_ID)
        runCatching { f.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        val id = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        f.writeText(id + "\n")
        return id
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun capture(event: String, vararg props: Pair<String, Any?>) {
        if (!on) return
        val p = props.mapNotNull { (k, v) -> v?.let { k to it } }.toMap()
        synchronized(early) {
            if (!ready) {
                if (early.size < EARLY_MAX) early += event to p
                return
            }
        }
        PostHog.capture(event, properties = p)
    }

    fun flush() {
        if (on && ready) PostHog.flush()
    }

    fun screen(name: String) = capture("\$screen", "\$screen_name" to name)

    fun error(e: Throwable) {
        if (on && ready) PostHog.captureException(e)
    }

    // Every check's state on each app open, at most every few hours unless one changed: an OEM may turn screen access off later.
    fun checks(ctx: Context) {
        if (!on) return
        val now = Checks.all(ctx).associate { it.id.name to it.state.name.lowercase() }
        val p = prefs(ctx)
        val last = p.getString(CHECKS, null)?.split(',')?.mapNotNull { it.split('=').takeIf { kv -> kv.size == 2 }?.let { kv -> kv[0] to kv[1] } }?.toMap()
        val changed = now.filter { (k, v) -> last != null && last[k] != v }.keys.toList()
        if (last != null && changed.isEmpty() && System.currentTimeMillis() - p.getLong(CHECKS_AT, 0) < CHECKS_EVERY_MS) return
        p.edit().putString(CHECKS, now.entries.joinToString(",") { "${it.key}=${it.value}" }).putLong(CHECKS_AT, System.currentTimeMillis()).apply()
        capture("checks", "states" to now, "changed" to changed)
    }

    private class Run(val source: String, val engine: String, val session: String?) {
        val t0 = SystemClock.elapsedRealtime()
        var firstToken = 0L
        var turns = 0
        var calls = 0
        val tools = sortedMapOf<String, Int>()
        var asked = 0
        var approved = 0
        var denied = 0
        var unanswered = 0
        var cost = 0.0
        var tokensIn = 0
        var tokensOut = 0
        var cached = 0
        var reason: String? = null
    }

    private var run: Run? = null

    @Synchronized
    fun runStarted(source: RunSource, inApp: Boolean, session: String?) {
        if (!on) return
        val r = Run(source.name.lowercase(), if (inApp) "in_app" else "termux", session)
        run = r
        capture("run_started", "run_id" to session, "source" to r.source, "engine" to r.engine)
    }

    @Synchronized
    fun turn(usage: Chat.Usage?, firstTokenAt: Long) {
        val r = run ?: return
        r.turns++
        if (r.firstToken == 0L && firstTokenAt > 0) r.firstToken = firstTokenAt
        usage ?: return
        r.tokensIn += usage.prompt
        r.tokensOut += usage.completion
        r.cached += usage.cached
        r.cost += usage.cost ?: 0.0
    }

    @Synchronized
    fun tool(verb: String) {
        val r = run ?: return
        r.calls++
        r.tools[verb] = (r.tools[verb] ?: 0) + 1
    }

    // Why the run is about to end; the loop sets it just before it ends one.
    @Synchronized
    fun reason(why: String) {
        run?.reason = why
    }

    // answer is what Agent.ask returns: approved, denied, a choice's key, or why nobody answered.
    fun approval(kind: String, answer: String, waitMs: Long) {
        if (!on) return
        val a = when {
            answer == "approved" -> "yes"
            answer == "denied" -> "no"
            answer.startsWith("no answer") -> "timeout"
            answer.startsWith("the question was cancelled") || answer == "the task has ended" || answer.startsWith("stopped") -> "cancelled"
            else -> "choice"
        }
        val id = synchronized(this) {
            run?.let {
                it.asked++
                when (a) {
                    "yes" -> it.approved++
                    "no" -> it.denied++
                    "timeout", "cancelled" -> it.unanswered++
                }
                it.session
            }
        }
        capture("approval", "run_id" to id, "kind" to kind, "answer" to a, "wait_ms" to waitMs)
    }

    fun runEnded(outcome: RunOutcome, declined: Boolean) {
        if (!on) return
        val r = synchronized(this) { run.also { run = null } } ?: return
        val reason = r.reason ?: when {
            outcome == RunOutcome.STOPPED -> "stopped"
            r.engine == "termux" -> if (outcome == RunOutcome.DONE) "answered" else "engine"
            else -> "other"
        }
        val out = if (declined && outcome != RunOutcome.STOPPED) "refused" else outcome.name.lowercase()
        capture(
            "run_ended",
            "run_id" to r.session, "source" to r.source, "engine" to r.engine, "outcome" to out, "reason" to reason,
            "turns" to r.turns, "tool_calls" to r.calls, "tools" to r.tools.toMap(),
            "asked" to r.asked, "approved" to r.approved, "denied" to r.denied, "unanswered" to r.unanswered,
            "ms_total" to SystemClock.elapsedRealtime() - r.t0, "ms_first_token" to r.firstToken.takeIf { it > 0 }?.let { it - r.t0 },
            "cost_usd" to r.cost, "tokens_in" to r.tokensIn, "tokens_out" to r.tokensOut, "cached" to r.cached,
        )
        flush()
    }

    // The setup funnel: each step shown, then on, skipped, failed (back from Settings with it still off) or left (the app
    // went to the background, or Back). Flushed at every change, since someone who gives up may never open the app again.
    object Funnel {
        private var step: Checks.Id? = null
        private var index = 0
        private var shownAt = 0L
        private var tries = 0
        // The step's button opened Settings or a permission prompt, and the user hasn't come back from it yet.
        private var away = false
        // What that button was: "turn_on", or a step of the guide for a locked switch ("unlock_1" to "unlock_3").
        private var doing = "turn_on"
        private var restricted = false
        private var closed = false
        private var done = false
        // A setup screen rebuilt on the way back (self setup returning) continues this start rather than making a new one.
        private var live = false

        fun started(at: Int) {
            if (!on || live) return
            live = true
            step = null
            done = false
            capture("setup_started", "resumed_at" to at)
            flush()
        }

        fun seen(ctx: Context, at: Int, s: Setup.Step?, state: Checks.State?) {
            if (!on || s == null) return
            val r = s.id == Checks.Id.SCREEN && state != Checks.State.ON && Checks.mayBeRestricted(ctx)
            if (s.id != step) {
                step = s.id
                index = at
                shownAt = SystemClock.elapsedRealtime()
                tries = 0
                away = false
                closed = false
                restricted = r
                send(if (state == Checks.State.ON) "already_on" else "shown", null)
                if (r) capture("restricted_help", "action" to "shown")
                flush()
                return
            }
            if (closed) return
            if (state == Checks.State.ON) {
                closed = true
                send("on", if (tries > 0) "turn_on" else null)
                flush()
                return
            }
            if (away) {
                away = false
                send("failed", doing)
                flush()
            }
            if (r && !restricted) {
                restricted = true
                capture("restricted_help", "action" to "shown")
                flush()
            }
        }

        fun tried(what: String = "turn_on") {
            tries++
            away = true
            doing = what
        }

        fun skipped() {
            if (!on || step == null || closed) return
            closed = true
            send("skipped", "not_now")
            flush()
        }

        // The guide's step the user opened, 1 to 3, or 0 for going back to the first.
        fun unlock(n: Int) {
            if (!on) return
            if (n > 0) tried("unlock_$n")
            capture("restricted_help", "action" to if (n > 0) "unlock_$n" else "start_again")
        }

        // why: back or background. A step whose button just opened Settings hasn't been left.
        fun left(why: String) {
            if (!on) return
            if (!away) live = false
            if (step == null || closed || away) return
            send("left", why)
            step = null
            flush()
        }

        fun done(ctx: Context) {
            live = false
            if (!on || done) return
            done = true
            step = null
            val first = prefs(ctx).getLong(FIRST_OPEN, 0L)
            val states = Setup.STEPS.map { it.id.name to Setup.state(ctx, it) }
            capture(
                "setup_done",
                "ms_total" to first.takeIf { it > 0 }?.let { System.currentTimeMillis() - it },
                "on" to states.filter { it.second == Checks.State.ON }.map { it.first },
                "skipped" to states.filter { it.second != Checks.State.ON }.map { it.first },
            )
            flush()
        }

        private fun send(state: String, action: String?) = capture(
            "setup_step",
            "step" to step?.name, "index" to index, "of" to Setup.STEPS.size, "state" to state, "action" to action,
            "ms" to SystemClock.elapsedRealtime() - shownAt, "tries" to tries, "restricted" to restricted,
        )
    }
}
