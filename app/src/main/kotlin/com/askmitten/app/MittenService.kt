package com.askmitten.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.TreeMap
import kotlin.concurrent.thread

class MittenService : AccessibilityService() {
    companion object {
        const val PORT = 8765
        private const val WAITING = "error: waiting for the user's answer"
        private const val MAX_TASK = 200
        private const val STOPPED = "error: stopped by the user. Stop now and report what you had done."

        @Volatile
        var running = false

        @Volatile
        private var instance: MittenService? = null

        // Nobody touches the phone during a scheduled run, so without this the screen would time out and lock mid-task.
        // The in-app loop's way in: the same run-key gate and router as a localhost request from phone, without the HTTP hop.
        fun call(path: String, pairs: List<Pair<String, String>>, runKey: String): String {
            val svc = instance ?: return "error: Mitten is not reachable; is Mitten on in Accessibility settings?"
            return try {
                svc.gated(path, pairs.toMap(), pairs, runKey, keyed = true)
            } catch (e: RuntimeException) {
                "error: $e"
            }
        }

        fun keepAwake(on: Boolean) {
            val svc = instance ?: return
            android.os.Handler(android.os.Looper.getMainLooper()).post { svc.awake(on) }
        }

        private const val MAX_LABEL = 120
        // Plain text can be a message the user asked about, so it gets more room than a button's label.
        private const val MAX_TEXT = 500
        private const val MAX_ABSORBED_PIECES = 4
        private const val SETTLE_MS = 700L
        private const val FRONT_WAIT_MS = 1800L
        private val SKIP_UI_CLOCKS = setOf("com.google.android.deskclock", "com.android.deskclock")
        private const val MAX_HEADERS = 50
        private const val MAX_LINE = 65536
        private val KEY_WORDS = listOf("enter", "search", "send", "done", "tab", "back", "home", "recents", "notifications")
        private val ACTIONS = setOf("/tap", "/tapxy", "/longpress", "/type", "/swipe", "/key", "/open", "/do", "/intent", "/link", "/wait")
        private const val MAX_STEPS = 10
        private const val TARGET_WAIT_MS = 3000L
        private const val IME_EFFECT_MS = 2000L
        private const val FLATTEN_MAX = 500
        private const val POLL_MS = 250L
        private const val OPEN_WAIT_MS = 6000L
        private const val HIDDEN_SCREEN = "screen unavailable: a protected system screen is showing (such as permissions or default apps), and Android hides it from the agent; ask the user to do this step, or use phone back"
        private const val MAX_STEP_WAIT_S = 10
        // Well inside phone's 60 s curl limit, so a batch never outlives the call that started it.
        private const val BATCH_MS = 25_000L
        private val NOT_IN_BATCH = setOf("ask", "done", "when", "remember", "forget", "intent", "link")
        private const val NO_RUN = "error: no task is running"
        private const val ENDED = "error: this task has ended"
        // Commands that ask the user or change what Mitten does; only the agent of the live run, holding its key, may send them.
        private val RUN_SCOPED = setOf("/ask", "/intent", "/link", "/when", "/every", "/unschedule", "/remember", "/forget")
        private const val OLD_PHONE = "error: phone tools are out of date; rerun scripts/install.sh"
        private const val OWN_SCREEN = "Mitten's own screen is showing; use phone home or phone open to continue."
        private const val TERMUX_SCREEN = "Termux is showing and is off limits; use phone home or phone open to continue."
        private const val LEFT_TERMUX = "Termux is off limits during a task, so Mitten pressed Home."
        private const val LEFT_TERMUX_MS = 10_000L
    }

    @Volatile
    private var server: ServerSocket? = null
    private val nodes = ArrayList<AccessibilityNodeInfo>()
    private val workers = java.util.concurrent.Executors.newFixedThreadPool(6)
    private val bounds = ArrayList<Rect>()
    private val texts = ArrayList<String>()
    private var shown = ""
    private var blockedScreen: String? = null

    @Volatile
    private var leftTermuxAt = 0L

    @Volatile
    private var batchEnd = 0L

    @Volatile
    private var batchInRun = false

    // A manifest receiver never gets USER_PRESENT on Android 8+, and this service runs whenever the agent can.
    private val unlocked = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            Scheduler.unlocked(c)
            Triggers.unlocked(c)
        }
    }

    private var awakeView: android.view.View? = null

    private fun awake(on: Boolean) {
        val wm = getSystemService(android.view.WindowManager::class.java)
        if (on && awakeView == null) {
            val v = android.view.View(this)
            val lp = android.view.WindowManager.LayoutParams(
                1, 1, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                android.graphics.PixelFormat.TRANSLUCENT,
            )
            lp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
            if (runCatching { wm.addView(v, lp) }.isSuccess) awakeView = v
        } else if (!on) {
            awakeView?.let { runCatching { wm.removeView(it) } }
            awakeView = null
        }
    }

    // Pressing power during a scheduled or rule run means "not now": end it rather than act on a dark screen.
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            if (Agent.unattended()) Agent.stop(c)
        }
    }

    override fun onServiceConnected() {
        // A connection to this same instance again must not add a second server or second receivers.
        if (instance === this) return
        instance = this
        // The old instance's onDestroy let the screen sleep; a scheduled run still needs it awake.
        if (Agent.unattended()) awake(true)
        registerReceiver(screenOff, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF))
        Agent.reset(this)
        thread(name = "mitten-server", isDaemon = true) { serve() }
        registerReceiver(unlocked, android.content.IntentFilter(android.content.Intent.ACTION_USER_PRESENT))
        Scheduler.fire(this)
        Triggers.connected(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && Gate.offLimits(event.packageName?.toString()) == Gate.TERMUX_OFF) leaveTermux()
    }

    // Android 14+ hides permission and other sensitive system screens from services that aren't accessibility tools.
    private fun hiddenApp() = Build.VERSION.SDK_INT >= 34 && windows.any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive && it.root == null }

    private fun topApp(): AccessibilityNodeInfo? =
        windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.firstNotNullOfOrNull { w -> w.root?.takeIf { !own(it) } }

    // With Termux in front the agent could type `am start` there and skip the intent gate, so during a run it never stays on screen.
    private fun leaveTermux(): Boolean {
        if (!Agent.running) return false
        if (Gate.offLimits(topApp()?.packageName?.toString()) != Gate.TERMUX_OFF) return false
        performGlobalAction(GLOBAL_ACTION_HOME)
        leftTermuxAt = System.currentTimeMillis()
        Log.i("mitten", "termux came to the front during a run; pressed home")
        return true
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        runCatching { unregisterReceiver(unlocked) }
        runCatching { unregisterReceiver(screenOff) }
        awake(false)
        instance = null
        runCatching { server?.close() }
        // Some phones rebind the service mid-run; a `phone ask` still waiting must get its answer on its open connection.
        workers.shutdown()
        super.onDestroy()
    }

    private fun serve() {
        while (true) {
            try {
                ServerSocket().use { s ->
                    s.reuseAddress = true
                    s.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 8)
                    server = s
                    running = true
                    while (!s.isClosed) {
                        val c = try { s.accept() } catch (e: IOException) { if (s.isClosed) break else continue }
                        // Several workers: `phone ask` waits minutes, and stop or done must still get through.
                        try {
                            workers.execute {
                                c.use {
                                    runCatching {
                                        it.soTimeout = 5000
                                        handle(it)
                                    }.onFailure { e -> Log.w("mitten", "request failed", e) }
                                }
                            }
                        } catch (e: java.util.concurrent.RejectedExecutionException) {
                            c.close()
                        }
                    }
                }
                break
            } catch (e: IOException) {
                Log.e("mitten", "could not listen on port $PORT, retrying", e)
                running = false
                Thread.sleep(5000)
            }
        }
        // After a rebind the new instance may already be serving.
        if (instance == null) running = false
    }

    private fun handle(c: Socket) {
        val input = c.getInputStream().bufferedReader()
        val deadline = System.currentTimeMillis() + 5000
        val requestLine = readLine(input, deadline) ?: return
        var token = ""
        var runKey = ""
        var keyed = false
        for (n in 0 until MAX_HEADERS) {
            val line = readLine(input, deadline)
            if (line.isNullOrEmpty()) break
            val i = line.indexOf(':')
            if (i > 0 && line.substring(0, i).trim().equals("X-Token", ignoreCase = true)) {
                token = line.substring(i + 1).trim()
            } else if (i > 0 && line.substring(0, i).trim().equals("X-Run", ignoreCase = true)) {
                runKey = line.substring(i + 1).trim()
                keyed = true
            }
        }
        val target = requestLine.split(" ").getOrElse(1) { "/" }
        val path = target.substringBefore('?')
        val pairs = parseQuery(target.substringAfter('?', ""))
        val params = pairs.toMap()

        // The token header keeps other apps and web pages on this phone from driving the screen through localhost.
        val expected = readToken()
        val authorised = expected != null &&
            MessageDigest.isEqual(expected.toByteArray(), token.toByteArray())
        var status = 200
        val body = if (!authorised) {
            status = 403
            "error: bad or missing token"
        } else {
            try {
                gated(path, params, pairs, runKey, keyed)
            } catch (e: RuntimeException) {
                status = 500
                "error: $e"
            }
        }
        val bytes = (body + "\n").toByteArray()
        val head = "HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\n" +
            "Content-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        c.getOutputStream().apply {
            write(head.toByteArray())
            write(bytes)
            flush()
        }
    }

    private fun gated(path: String, params: Map<String, String>, pairs: List<Pair<String, String>>, runKey: String, keyed: Boolean): String {
        val run = Agent.live(runKey)
        return when {
            path !in RUN_SCOPED || run >= 0 -> route(path, params, pairs, run)
            !Agent.running -> NO_RUN
            // The phone script always sends this header, "none" outside a run; one that sends nothing predates run keys.
            !keyed -> OLD_PHONE
            else -> ENDED
        }
    }

    private fun readLine(r: java.io.BufferedReader, deadline: Long): String? {
        val sb = StringBuilder()
        while (true) {
            if (System.currentTimeMillis() > deadline) throw IOException("request too slow")
            val ch = r.read()
            if (ch == -1) return if (sb.isEmpty()) null else sb.toString()
            if (ch == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length >= MAX_LINE) throw IOException("request line too long")
            sb.append(ch.toChar())
        }
    }

    private fun readToken(): String? = try {
        File(filesDir, "token").takeIf { it.isFile }?.readLines()?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: IOException) {
        null
    }

    private fun parseQuery(query: String): List<Pair<String, String>> =
        query.split("&").mapNotNull { pair ->
            val i = pair.indexOf('=')
            if (i <= 0) return@mapNotNull null
            runCatching {
                URLDecoder.decode(pair.substring(0, i), "UTF-8") to URLDecoder.decode(pair.substring(i + 1), "UTF-8")
            }.getOrNull()
        }

    private fun route(path: String, p: Map<String, String>, pairs: List<Pair<String, String>>, run: Int): String = when (path) {
        "/ask" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else Agent.ask(this, p["q"].orEmpty().ifBlank { "Continue?" }, 180, run)
        // pi exits non-zero when it never got going (no key, no network); 124 and 143 are the timeout and the stop, worded already.
        "/done" -> { Agent.done(this, p["text"].orEmpty(), p["run"]?.toIntOrNull(), failed = (p["exit"]?.toIntOrNull() ?: 0) !in setOf(0, 124, 143)); "ok" }
        "/notifs" -> NotifReader.list(p.int("n").takeIf { it > 0 } ?: 15, mask = Agent.running && !Agent.interactive)
        "/rules" -> Triggers.list(this)
        "/forget" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else removeRule(p.int("n"), run)
        "/when" -> if (!Agent.running) NO_RUN else addRule(p, run)
        "/remember" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else remember(p["text"].orEmpty())
        "/every" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else addSchedule(p, run)
        "/schedules" -> Schedules.list(this)
        "/unschedule" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else removeSchedule(p["id"].orEmpty().trim().trimEnd('.'), run)
        "/apps" -> apps()
        "/ping" -> "ok"
        "/brief" -> runCatching { Skills.brief(this, inApp = run >= 0 && Agent.inApp) }.getOrElse { "error: could not build the brief: ${it.message}" }
        "/skill" -> runCatching { Skills.card(this, p["name"].orEmpty()) }.getOrElse { "error: could not read skills: ${it.message}" }
        "/intent", "/link" -> launch(path, p, pairs.filter { it.first == "a" }.map { it.second }, run)
        else -> synchronized(nodes) { screenRoute(path, p, pairs.filter { it.first == "s" }.map { it.second }) }
    }

    private fun handler(i: Intent): Pair<String?, android.content.pm.ResolveInfo>? {
        val all = packageManager.queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY)
        if (all.isEmpty()) return null
        val best = packageManager.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)
        val chosen = all.firstOrNull { best != null && it.activityInfo.packageName == best.activityInfo.packageName && it.activityInfo.name == best.activityInfo.name }
        // When resolveActivity answers with something outside the candidates, it is the system chooser.
        return if (chosen != null) chosen.activityInfo.packageName to chosen else null to all[0]
    }

    private fun launch(path: String, p: Map<String, String>, raw: List<String>, run: Int): String {
        if (Agent.halted()) return STOPPED
        if (Agent.waiting) return WAITING
        val link = path == "/link"
        val a = try {
            if (link) {
                val url = p["url"].orEmpty().trim()
                if (url.isEmpty()) return "error: link needs a URL"
                Gate.Args(null, if (Gate.scheme(url) == null) "https://$url" else url, null, emptyList())
            } else Gate.parse(raw)
        } catch (e: IllegalArgumentException) {
            return "error: ${e.message}"
        }
        val action = if (link) Intent.ACTION_VIEW else p["action"].orEmpty().trim()
        if (action.isEmpty()) return "error: intent needs an action, such as android.intent.action.SET_ALARM"
        Gate.skipUi(action, a.extras)?.let { return it }
        val i = Intent(action)
        val uri = a.data?.let { android.net.Uri.parse(it) }
        when {
            uri != null && a.type != null -> i.setDataAndType(uri, a.type)
            uri != null -> i.data = uri
            a.type != null -> i.type = a.type
        }
        if (link) i.addCategory(Intent.CATEGORY_BROWSABLE)
        a.pkg?.let { i.setPackage(it) }
        for ((k, v) in a.extras) {
            @Suppress("UNCHECKED_CAST")
            when (v) {
                is Int -> i.putExtra(k, v)
                is Long -> i.putExtra(k, v)
                is Boolean -> i.putExtra(k, v)
                is ArrayList<*> -> i.putIntegerArrayListExtra(k, v as ArrayList<Int>)
                else -> i.putExtra(k, v.toString())
            }
        }
        val (pkg, ri) = handler(i) ?: return "error: nothing handles $action${a.data?.let { " $it" }.orEmpty()}${a.type?.let { " ($it)" }.orEmpty()}"
        val browser = handler(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE))?.first
        val d = Gate.decide(action, a, pkg, browser, Prefs.askFirst(this))
        if (d.verdict == Gate.Verdict.REFUSE) return d.error
        val app = if (pkg == null) "An app you choose" else ri.activityInfo.applicationInfo.loadLabel(packageManager).toString()
        if (pkg != null) i.setClassName(pkg, ri.activityInfo.name)
        if (d.verdict == Gate.Verdict.ASK) {
            if (!Agent.running) return NO_RUN
            // Asked before taking the nodes lock, so a three-minute wait never blocks phone screen or stop.
            @Suppress("DEPRECATION")
            val extras = i.extras?.let { b -> b.keySet().sorted().map { k -> k to b.get(k) } }.orEmpty()
            val answer = Agent.ask(this, Gate.question(app, i.action.orEmpty(), i.dataString, i.type, extras), 180, run)
            if (Agent.halted()) return STOPPED
            if (answer != "approved") return "error: the user did not approve opening it ($answer)"
        }
        // Android can rebind this service while the user decides; only the live instance can still read the screen.
        return (instance ?: this).start(i, app, pkg)
    }

    private fun start(i: Intent, app: String, pkg: String?): String {
        return synchronized(nodes) {
            if (Agent.halted()) return STOPPED
            if (Agent.waiting) return WAITING
            Agent.note("opening $app")
            moveSheet()
            if (Agent.halted()) return STOPPED
            val before = topApp()?.packageName?.toString()
            try {
                startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: RuntimeException) {
                return "error: could not open it: ${e.message ?: e.javaClass.simpleName}"
            }
            val quiet = i.getBooleanExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, false)
            if (!quiet) launched("opened", before, pkg)
            Thread.sleep(SETTLE_MS)
            // An unchanged screen after a SKIP_UI alarm looked like a failure, and the agent went into Clock to "fix" alarms it hadn't made.
            // Only an alarm or timer whose handler stayed out of sight counts: one that ignores SKIP_UI comes to the front with its own screen.
            // Not "front == before": with the sheet up nothing else may be in front before, and the launcher shows once the sheet steps aside.
            fun away() = topApp()?.packageName?.toString() != pkg && !hiddenApp()
            var silent = quiet && pkg != null && i.action in setOf(Gate.SET_ALARM, Gate.SET_TIMER) && away()
            // Other Clocks (ColorOS, Samsung) may ignore SKIP_UI and come up late, so only a Clock known to honour it gets the single early look.
            if (silent && pkg !in SKIP_UI_CLOCKS) {
                val until = System.currentTimeMillis() + FRONT_WAIT_MS
                while (silent && System.currentTimeMillis() < until && !Agent.halted()) {
                    Thread.sleep(150)
                    silent = away()
                }
            }
            val head = if (silent) "sent to $app ($pkg) with SKIP_UI: it handles it in the background and stays closed, so the screen below is unchanged. " +
                "This line is the confirmation: report it done without opening $app to check, unless the task asked you to check"
            else "opened ${if (pkg == null) "the app chooser" else "$app ($pkg)"}"
            "$head\n" + finalScreen()
        }
    }

    private fun addSchedule(p: Map<String, String>, run: Int): String {
        val task = p["task"].orEmpty().trim()
        // A task started by a notification could be steered by its text, so only the user's own requests may set up schedules.
        if (!Agent.interactive) return "error: schedules can only be set up in a task the user started"
        if (task.isEmpty() || task.length > MAX_TASK) return "error: give a task under $MAX_TASK characters"
        val plan = when (val r = Schedules.resolve(this, p["when"].orEmpty())) {
            is Schedules.Plan -> r
            else -> return r.toString()
        }
        Scheduler.blocker(this)?.let { return it }
        val q = "Save a schedule that runs by itself? ${plan.text}: $task"
        val ask = Prefs.askFirst(this)
        if (ask && Agent.ask(this, q.replace(Regex("\\s+"), " "), 180, run) != "approved") return "error: the user did not approve this schedule"
        val out = Schedules.add(this, plan, task)
        if (!ask) Regex("^saved schedule (\\S+): (.*)").find(out.lineSequence().first())?.let { Triggers.savedSchedule(this, it.groupValues[1], it.groupValues[2]) }
        return out
    }

    private fun removeRule(n: Int, run: Int): String {
        if (!Agent.interactive) return "error: rules can only be removed in a task the user started"
        val r = Triggers.load(this).getOrNull(n - 1) ?: return "error: no rule $n; run `phone rules`"
        if (Prefs.askFirst(this) && Agent.ask(this, "Delete the rule? ${Triggers.describe(r)}: ${r.task}", 180, run) != "approved") return "error: the user did not approve deleting it"
        return Triggers.remove(this, r)
    }

    private fun removeSchedule(id: String, run: Int): String {
        if (!Agent.interactive) return "error: schedules can only be removed in a task the user started"
        val s = Schedules.load(this).firstOrNull { it.id == id } ?: return "error: no schedule $id; run `phone schedules`"
        if (Prefs.askFirst(this) && Agent.ask(this, "Delete the schedule? ${Schedules.describe(s)}: ${s.task}", 180, run) != "approved") return "error: the user did not approve deleting it"
        return Schedules.remove(this, id)
    }

    private fun remember(raw: String): String {
        // A run started by a notification could be steered by its text into saving something, so only the user's own tasks may ask.
        if (!Agent.interactive) return "error: memories can only be offered in a task the user started"
        val text = Memory.clean(raw)
        Memory.refuse(text)?.let { return it }
        val saved = Memory.load(this)
        if (saved.any { it.text.equals(text, ignoreCase = true) }) return "already remembered"
        // Offers still waiting for an answer take room too.
        if (saved.size + Agent.memoryOffers() >= Memory.MAX) return "error: memory is full (${Memory.MAX} things); tell the user they can forget one on Mitten's memory page"
        return Agent.offerMemory(this, text)
    }

    private fun addRule(p: Map<String, String>, run: Int): String {
        val app = p["app"].orEmpty()
        val match = p["match"].orEmpty()
        val task = p["task"].orEmpty()
        // The approval prompt has to show the whole rule, so rules stay short.
        if (task.length > MAX_TASK || match.length > 60) return "error: keep the task under $MAX_TASK characters and the words under 60"
        // A run steered by a malicious message could otherwise make itself permanent, so only the user's own tasks may save rules.
        if (!Agent.interactive) return "error: rules can only be set up in a task the user started"
        val q = "Save a rule? When ${app.ifBlank { "?" }}${if (match.isNotBlank()) " says \"$match\"" else ""}: $task"
        val ask = Prefs.askFirst(this)
        if (ask && Agent.ask(this, q.replace(Regex("\\s+"), " "), 180, run) != "approved") return "error: the user did not approve this rule"
        val out = Triggers.add(this, app, match, task)
        if (!ask && !out.startsWith("error")) Triggers.load(this).lastOrNull()?.let { Triggers.savedRule(this, it) }
        return out
    }

    private fun screenRoute(path: String, p: Map<String, String>, steps: List<String>): String {
        if (Agent.halted() && path in ACTIONS) return STOPPED
        // While a question is open only the user may answer it; the agent must not tap its own Approve button.
        if (Agent.waiting && path in ACTIONS) return WAITING
        describe(path, p)?.let { Agent.note(it) }
        if (path in ACTIONS) {
            moveSheet()
            if (Agent.halted()) return STOPPED
            if (Agent.waiting) return WAITING
        }
        return when (path) {
            "/screen" -> screen()
            "/tap" -> then(pick(p) { tap(it) })
            "/tapxy" -> then(gestureTap(p.int("x"), p.int("y"), "tapped"))
            "/longpress" -> then(if (p.containsKey("x")) gestureHold(p.int("x"), p.int("y"), "long-pressed") else pick(p) { longPress(it) })
            "/type" -> then(if (p.containsKey("sel") || p.containsKey("id")) pick(p) { type(it, p["text"]) } else type(null, p["text"]))
            "/swipe" -> then(swipe(p["dir"].orEmpty()))
            "/key" -> then(key(p["k"].orEmpty().trim().lowercase()))
            "/open" -> then(openApp(p["app"].orEmpty()))
            "/do" -> batch(steps)
            else -> "error: unknown command $path"
        }
    }

    private fun moveSheet() {
        val sheet = Agent.sheet ?: return
        // Someone who opened the sheet mid-run gets a moment to read it or press stop before the agent's taps close it.
        if (sheet.userOpened) {
            // "remember this?" doesn't stop the run, so the user gets longer to answer it before the agent's taps close it.
            val until = System.currentTimeMillis() + if (Agent.memory() != null) 15_000 else 5_000
            while (Agent.sheet === sheet && !Agent.halted() && System.currentTimeMillis() < until) Thread.sleep(200)
            if (Agent.halted()) return
        }
        Agent.sheet?.close?.invoke()
        Thread.sleep(400)
    }

    private fun describe(path: String, p: Map<String, String>): String? {
        fun el(): String {
            val t = target(p["sel"] ?: p["id"] ?: return "")
            return if (t.num > 0) t.num.takeIf { it <= nodes.size }?.let { label(nodes[it - 1]) }.orEmpty() else t.id ?: t.text
        }
        return when (path) {
            "/screen" -> "looking at the screen"
            "/tap" -> el().let { if (it.isEmpty()) "tapping" else "tapping \u201c$it\u201d" }
            "/tapxy" -> "tapping"
            "/longpress" -> el().let { if (it.isEmpty()) "pressing and holding" else "holding \u201c$it\u201d" }
            "/type" -> "typing"
            "/swipe" -> "scrolling"
            "/key" -> when (val k = p["k"].orEmpty()) {
                "back", "home" -> "going $k"
                "recents", "notifications" -> "opening $k"
                "tab" -> "moving to the next field"
                else -> "pressing $k"
            }
            "/open" -> "opening ${p["app"].orEmpty()}"
            "/do" -> "working through a few steps"
            else -> null
        }
    }

    private fun Map<String, String>.int(key: String): Int = this[key]?.trim()?.toIntOrNull() ?: -1

    private fun own(n: AccessibilityNodeInfo?) = n?.packageName?.toString() == packageName

    private fun blocked(n: AccessibilityNodeInfo?) = Gate.offLimits(n?.packageName?.toString())

    private fun longPress(id: Int): String {
        if (id < 1 || id > nodes.size) return "error: no element [$id]; run `phone screen` first"
        blocked(nodes[id - 1])?.let { return it }
        var t: AccessibilityNodeInfo? = nodes[id - 1]
        while (t != null) {
            if (t.isLongClickable) {
                Agent.injected()
                if (t.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return "long-pressed [$id]"
            }
            t = t.parent
        }
        val r = bounds[id - 1]
        return gestureHold(r.centerX(), r.centerY(), "long-pressed [$id]")
    }

    private fun gestureHold(x: Int, y: Int, done: String): String {
        if (x < 0 || y < 0) return "error: long press failed"
        return gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, x.toFloat(), y.toFloat(), 900, done, "error: long press failed")
    }

    // A cold start can take seconds on a stock phone; reading before the app's window is up shows the launcher or nothing.
    // Waits until the front app changes from what it was or is the one asked for; a trampoline into another package also counts.
    // Our own sheet and the launcher show up in between while the sheet moves away, so they never count as the new app.
    private fun launched(result: String, before: String? = null, pkg: String? = result.removePrefix("opened ").trim()): String {
        if (result.startsWith("error")) return result
        val passing = setOf(before, packageName, homePackage())
        val until = System.currentTimeMillis() + OPEN_WAIT_MS
        while (System.currentTimeMillis() < until && !Agent.halted()) {
            val front = topApp()?.packageName?.toString()
            if ((pkg != null && front == pkg) || (front != null && front !in passing) || hiddenApp()) break
            Thread.sleep(POLL_MS)
        }
        return result
    }

    private fun homePackage(): String? =
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName

    private fun openApp(app: String): String {
        val before = topApp()?.packageName?.toString()
        return launched(open(app), before)
    }

    private fun then(result: String): String {
        if (result.startsWith("error")) return result
        Thread.sleep(SETTLE_MS)
        return result + "\n" + screen()
    }

    private fun realMetrics(): DisplayMetrics = DisplayMetrics().also {
        @Suppress("DEPRECATION")
        (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(it)
    }

    private fun screen(): String {
        nodes.clear()
        bounds.clear()
        texts.clear()
        blockedScreen = null
        var root = topApp() ?: rootInActiveWindow ?: return (if (hiddenApp()) HIDDEN_SCREEN else "screen unavailable (no active window)").also { shown = it }
        if (blocked(root) == Gate.TERMUX_OFF && leaveTermux()) {
            Thread.sleep(SETTLE_MS)
            root = topApp() ?: rootInActiveWindow ?: return "screen unavailable (no active window)".also { shown = it }
        }
        val note = if (Agent.running && System.currentTimeMillis() - leftTermuxAt < LEFT_TERMUX_MS) "$LEFT_TERMUX\n" else ""
        blocked(root)?.let {
            blockedScreen = it
            shown = note + if (it == Gate.OFF_LIMITS) OWN_SCREEN else TERMUX_SCREEN
            return shown
        }
        val dm = realMetrics()
        val sb = StringBuilder("app: ${root.packageName} | screen ${dm.widthPixels}x${dm.heightPixels}\n")
        walk(root, false, sb, 0)
        if (nodes.isEmpty()) sb.append("(no readable elements)")
        shown = note + sb.toString().trim()
        return shown
    }

    private fun walk(n: AccessibilityNodeInfo?, absorbed: Boolean, sb: StringBuilder, depth: Int) {
        if (n == null || depth > 60) return
        var childAbsorbed = absorbed
        if (n.isVisibleToUser) {
            val own = label(n)
            val tappable = n.isClickable || n.isCheckable || n.isLongClickable
            if (tappable || n.isEditable) {
                var text = own
                childAbsorbed = false
                if (text.isEmpty() && tappable) {
                    val pieces = ArrayList<String>()
                    collect(n, pieces, 0)
                    val joined = pieces.joinToString(" · ")
                    // A list that is itself tappable (a chat's messages) would lose all but its first words, so list its texts one by one.
                    if (pieces.size <= MAX_ABSORBED_PIECES && joined.length <= MAX_LABEL) {
                        text = joined
                        childAbsorbed = true
                    }
                }
                emit(n, text, sb)
            } else if (n.isScrollable) {
                emit(n, own, sb)
                childAbsorbed = false
            } else if (own.isNotEmpty() && !absorbed) {
                emit(n, label(n, MAX_TEXT), sb)
            }
        }
        for (i in 0 until n.childCount) walk(n.getChild(i), childAbsorbed, sb, depth + 1)
    }

    private fun collect(n: AccessibilityNodeInfo, pieces: MutableList<String>, depth: Int) {
        if (depth > 12 || pieces.size > MAX_ABSORBED_PIECES) return
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (!c.isVisibleToUser || c.isClickable || c.isCheckable || c.isEditable) continue
            label(c).takeIf { it.isNotEmpty() }?.let { pieces.add(it) }
            collect(c, pieces, depth + 1)
        }
    }

    private fun emit(n: AccessibilityNodeInfo, text: String, sb: StringBuilder) {
        nodes.add(n)
        bounds.add(Rect().also { n.getBoundsInScreen(it) })
        texts.add(text)
        sb.append('[').append(nodes.size).append("] ").append(role(n))
        val viewId = n.viewIdResourceName
        if (text.isNotEmpty()) {
            sb.append(" \"").append(text).append('"')
        } else if (viewId != null) {
            sb.append(" #").append(viewId.substringAfterLast('/'))
        }
        if (n.isCheckable) sb.append(if (n.isChecked) " ON" else " OFF")
        if (n.isSelected) sb.append(" selected")
        if (n.isScrollable) sb.append(" scrollable")
        if (n.isEditable && n.isFocused) sb.append(" focused")
        if (!n.isEnabled) sb.append(" disabled")
        sb.append('\n')
    }

    private fun role(n: AccessibilityNodeInfo): String {
        val c = n.className?.toString().orEmpty()
        return when {
            n.isEditable -> "input"
            n.isCheckable -> if ("Radio" in c) "radio" else if ("CheckBox" in c) "checkbox" else "switch"
            n.isClickable || n.isLongClickable -> "button"
            n.isScrollable -> "list"
            else -> "text"
        }
    }

    private fun label(n: AccessibilityNodeInfo, max: Int = MAX_LABEL): String {
        if (n.isPassword) return "(password field)"
        val raw = n.text?.takeIf { it.isNotEmpty() } ?: n.contentDescription ?: return ""
        val s = clip(raw.toString().replace(Regex("\\s+"), " ").trim(), max)
        return if (n.isEditable && n.isShowingHintText) "(hint) $s" else s
    }

    private fun clip(s: String, max: Int = MAX_LABEL): String = if (s.length > max) s.substring(0, max) + "…" else s

    private fun tap(id: Int): String {
        if (id < 1 || id > nodes.size) return "error: no element [$id]; run `phone screen` first"
        blocked(nodes[id - 1])?.let { return it }
        var t: AccessibilityNodeInfo? = nodes[id - 1]
        while (t != null) {
            if (t.isClickable) {
                Agent.injected()
                if (t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "tapped [$id]"
                break
            }
            t = t.parent
        }
        val r = bounds[id - 1]
        return gestureTap(r.centerX(), r.centerY(), "tapped [$id]")
    }

    private fun gestureTap(x: Int, y: Int, done: String): String {
        if (x < 0 || y < 0) return "error: tap failed"
        return gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, x.toFloat(), y.toFloat(), 60, done, "error: tap failed")
    }

    // Bounds can be stale and coordinates are the agent's guess, so only the window under the point right now decides.
    private fun blockedAt(x: Float, y: Float): String? {
        val r = Rect()
        val ws = windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.sortedByDescending { it.layer }
        if (ws.isEmpty()) return blocked(rootInActiveWindow)
        val top = ws.firstOrNull { it.getBoundsInScreen(r); r.contains(x.toInt(), y.toInt()) } ?: return null
        return blocked(top.root)
    }

    private fun gesture(path: Path, x: Float, y: Float, durationMs: Long, done: String, failed: String): String {
        blockedAt(x, y)?.let { return it }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        Agent.injected()
        val ok = dispatchGesture(g, null, null)
        Thread.sleep(durationMs + 100)
        Agent.injected()
        return if (ok) done else failed
    }

    private fun swipe(dir: String): String {
        val dm = realMetrics()
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val dx = dm.widthPixels * 0.3f
        val dy = dm.heightPixels * 0.22f
        val (x0, y0, x1, y1) = when (dir) {
            "up" -> listOf(cx, cy + dy, cx, cy - dy)
            "down" -> listOf(cx, cy - dy, cx, cy + dy)
            "left" -> listOf(cx + dx, cy, cx - dx, cy)
            "right" -> listOf(cx - dx, cy, cx + dx, cy)
            else -> return "error: swipe needs up, down, left or right"
        }
        val path = Path().apply { moveTo(x0, y0); lineTo(x1, y1) }
        return gesture(path, x0, y0, 300, "swiped $dir", "error: swipe failed")
    }

    private fun type(id: Int?, text: String?): String {
        if (text == null) return "error: type needs text"
        val target = if (id != null) {
            if (id < 1 || id > nodes.size) return "error: no element [$id]; run `phone screen` first"
            nodes[id - 1]
        } else {
            focusedInput()
        } ?: return "error: no text field has focus; tap the field first or give its element number"
        blocked(target)?.let { return it }
        if (target.isPassword) return "error: refusing to type into a password field; ask the user to do it"
        if (!target.isEditable) return "error: that element is not a text input"
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "typed" else "error: typing failed"
    }

    private fun key(k: String): String {
        val action = when (k) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            in Keys.IME -> return imeAction(k)
            "tab" -> return nextField()
            else -> return "error: unknown key $k; use ${KEY_WORDS.joinToString(", ")}"
        }
        Agent.injected()
        return if (performGlobalAction(action)) "pressed $k" else "error: $k failed"
    }

    // The service-wide focus also finds a field in a dialog or popup that is not the active window.
    private fun focusedInput(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    // Enter, search, send and done all run the field's own keyboard action, whichever the app gave it.
    private fun imeAction(k: String): String {
        val n = focusedInput() ?: return "error: no text field has focus; tap the field or type into it first"
        blocked(n)?.let { return it }
        Agent.injected()
        if (Build.VERSION.SDK_INT < 30) return imeKeyTap()
        val before = Look(n)
        if (!n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return "error: the field did not take the $k key; check the screen"
        // TextView answers true even when the app declined the action, and then only closes the keyboard or moves focus itself,
        // so only a new window or new text on the page confirms the app acted.
        val until = System.currentTimeMillis() + IME_EFFECT_MS
        var after = before
        while (System.currentTimeMillis() < until) {
            Thread.sleep(150)
            after = Look(n)
            if (after.confirms(before)) return "pressed $k"
        }
        return when {
            after.keyboard != before.keyboard || after.focused != before.focused ->
                "pressed $k; the keyboard closed or focus moved, but i can't tell if the app acted. check the screen"
            else -> "pressed $k but saw no change; check the screen before trying again"
        }
    }

    // What a keyboard action changes. The field's own text is left out of the page text, since enter in a composer only adds a line.
    private inner class Look(val field: AccessibilityNodeInfo) {
        val windowsSeen = windows.filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }.map { it.id }.toSet()
        val keyboard = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val focused = field.refresh() && field.isFocused
        val fieldText = if (field.isShowingHintText) "" else field.text?.toString().orEmpty()
        val texts: Set<String> = windowRoot(field)?.let { r ->
            flatten(r).filter { it != field }.mapNotNull { (it.text ?: it.contentDescription)?.toString()?.trim() }.toSet()
        }.orEmpty()

        // Two or more new lines with letters in them, so a ticking clock or a counter does not count.
        fun confirms(before: Look): Boolean =
            windowsSeen != before.windowsSeen ||
                (before.fieldText.isNotEmpty() && fieldText.isEmpty()) ||
                (texts - before.texts).count { t -> t.any { it.isLetter() } } >= 2
    }

    // Before Android 11 a service cannot send the action key, so it taps the action key on the on-screen keyboard when the keyboard labels it.
    private fun imeKeyTap(): String {
        val ime = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.root
            ?: return "error: the keyboard is not showing, and Android ${Build.VERSION.RELEASE} can't press its action key for Mitten; tap the app's own button"
        val keys = flatten(ime).filter { it.isVisibleToUser }.map { n ->
            val r = Rect().also { n.getBoundsInScreen(it) }
            (n.contentDescription ?: n.text)?.toString().orEmpty() to Keys.Box(r.left, r.top, r.right, r.bottom)
        }
        val b = Keys.actionKey(keys)?.let { keys[it].second }
            ?: return "error: the keyboard doesn't label its action key, and Android ${Build.VERSION.RELEASE} can't press it for Mitten; tap the app's own button"
        return gestureTap((b.left + b.right) / 2, (b.top + b.bottom) / 2, "tapped the keyboard's action key, but i can't tell if the app acted. check the screen")
    }

    private var flattenCapped = false

    private fun flatten(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty() && out.size < FLATTEN_MAX) {
            val n = queue.removeFirst()
            out += n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
        }
        flattenCapped = queue.isNotEmpty()
        return out
    }

    private fun windowRoot(n: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        windows.firstOrNull { it.id == n.windowId }?.root ?: n.window?.root

    // focusSearch starts from the host view, so in Compose and web pages it misses fields or lands outside the form.
    // Its answer is only used when no visible field lies between, which still lets it reach a field scrolled out of view.
    private fun nextField(): String {
        val n = focusedInput() ?: return "error: no text field has focus; tap a field first"
        fun box(x: AccessibilityNodeInfo) = Rect().also { x.getBoundsInScreen(it) }.let { Keys.Box(it.left, it.top, it.right, it.bottom) }
        val fields = windowRoot(n)?.let { r -> flatten(r).filter { it.isEditable && it.isVisibleToUser && it.isEnabled } }.orEmpty().toMutableList()
        val capped = if (flattenCapped) " (only the first $FLATTEN_MAX elements on screen were searched)" else ""
        n.focusSearch(android.view.View.FOCUS_FORWARD)?.takeIf { it.isEditable && it.windowId == n.windowId && it != n && it !in fields }?.let { fields += it }
        val rowTol = (8 * resources.displayMetrics.density).toInt()
        val next = Keys.nextInOrder(fields.map(::box), fields.indexOf(n), box(n), rowTol)?.let { fields[it] }
            ?: return "error: there is no next field on this screen; tap the field you want$capped"
        blocked(next)?.let { return it }
        if (next.isPassword) return "error: the next field is a password field; ask the user to fill it"
        Agent.injected()
        // Input focus lands a moment after the action, and some fields take it only from a click.
        for (action in intArrayOf(AccessibilityNodeInfo.ACTION_FOCUS, AccessibilityNodeInfo.ACTION_CLICK)) {
            if (!next.performAction(action)) continue
            val until = System.currentTimeMillis() + 1500
            while (System.currentTimeMillis() < until) {
                if ((next.refresh() && next.isFocused) || focusedInput() == next) return "moved to the next field" + label(next).takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty() + capped
                Thread.sleep(100)
            }
        }
        return "error: could not move to the next field; tap it instead$capped"
    }

    private class Target(val num: Int = -1, val id: String? = null, val text: String = "")

    private fun target(raw: String, quoted: Boolean = false): Target {
        val s = raw.trim()
        if (quoted) return Target(text = s)
        if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) return Target(text = s.substring(1, s.length - 1))
        s.toIntOrNull()?.let { return Target(num = it) }
        if (s.length > 1 && s.startsWith('#')) return Target(id = s.substring(1))
        return Target(text = s)
    }

    private fun norm(s: String) = s.removePrefix("(hint) ").replace(Regex("\\s+"), " ").trim().lowercase()

    // Returns a 0-based index into nodes, or an error. Text and #id selectors read the current screen first.
    private fun locate(t: Target, exactOnly: Boolean): Any {
        if (t.num > 0 || (t.id == null && t.text.isBlank())) {
            return if (t.num in 1..nodes.size) t.num - 1 else "error: no element [${t.num}]; run `phone screen` first"
        }
        screen()
        blockedScreen?.let { return it }
        val want = norm(t.text)
        val exact = if (t.id != null) {
            nodes.indices.filter { nodes[it].viewIdResourceName?.substringAfterLast('/') == t.id }
        } else {
            nodes.indices.filter { i -> norm(texts[i]) == want || texts[i].split(" · ").any { norm(it) == want } }
        }
        val partial = exact.isEmpty() && t.id == null && !exactOnly
        val hits = if (partial) nodes.indices.filter { want in norm(texts[it]) } else exact
        val what = t.id?.let { "#$it" } ?: "\"${t.text}\""
        // A page title often repeats the label of the row that opened it; the one you can act on wins.
        val acts = hits.filter { nodes[it].run { isClickable || isCheckable || isLongClickable || isEditable } }
        return when {
            hits.size == 1 -> hits[0]
            acts.size == 1 && !partial -> acts[0]
            hits.isEmpty() -> "error: nothing on screen matches $what"
            else -> "error: ${hits.size} elements match $what: " +
                hits.take(8).joinToString(", ") { "[${it + 1}] \"${texts[it]}\"" } + "; use a number or a longer label"
        }
    }

    private fun pick(p: Map<String, String>, act: (Int) -> String): String {
        val raw = p["sel"] ?: p["id"] ?: return "error: give an element number, \"text\" or #viewId"
        val t = target(raw)
        val r = locate(t, exactOnly = false)
        val out = if (r is Int) act(r + 1) else r as String
        // A label or #id lookup re-reads the screen, so an error must show it: numbers always refer to the last printed screen.
        return if (t.num > 0 || !out.startsWith("error")) out else "$out\n$shown"
    }

    private fun guard(): String? = when {
        Agent.halted() -> STOPPED
        Agent.waiting -> WAITING
        batchInRun && !Agent.running -> "error: the task has ended"
        batchEnd > 0 && System.currentTimeMillis() > batchEnd -> "error: phone do ran out of time"
        else -> null
    }

    private fun pause(ms: Long): String? {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            guard()?.let { return it }
            Thread.sleep(minOf(POLL_MS, until - System.currentTimeMillis()).coerceAtLeast(0))
        }
        return guard()
    }

    // Only exact matches count while waiting, so `tap "Delete"` can never land on "Delete all".
    private fun waitFor(t: Target, act: (Int) -> String): String {
        val until = System.currentTimeMillis() + TARGET_WAIT_MS
        while (true) {
            guard()?.let { return it }
            val r = locate(t, exactOnly = true)
            if (r is Int) return act(r + 1)
            if ((r as String).contains(" elements match ") || System.currentTimeMillis() >= until) return r
            Thread.sleep(POLL_MS)
        }
    }

    private fun tokens(step: String): List<Pair<String, Boolean>> {
        val out = ArrayList<Pair<String, Boolean>>()
        var i = 0
        while (i < step.length) {
            val c = step[i]
            when {
                c.isWhitespace() -> i++
                c == '"' || c == '\'' -> {
                    val end = step.indexOf(c, i + 1).let { if (it < 0) step.length else it }
                    out.add(step.substring(i + 1, end) to true)
                    i = end + 1
                }
                else -> {
                    var end = i
                    while (end < step.length && !step[end].isWhitespace()) end++
                    out.add(step.substring(i, end) to false)
                    i = end
                }
            }
        }
        return out
    }

    private fun check(t: List<Pair<String, Boolean>>, first: Boolean): String? {
        val verb = t.firstOrNull()?.first?.lowercase() ?: return "empty step"
        val n = t.size - 1
        val numbered = verb in setOf("tap", "longpress") || (verb == "type" && n == 2)
        if (!first && numbered && n >= 1 && target(t[1].first, t[1].second).num > 0) {
            return "use a \"label\" or #viewId after the first step; numbers change"
        }
        return when (verb) {
            "done" -> "phone done ends the task and is not allowed inside phone do; for the keyboard's Done key write key done"
            in NOT_IN_BATCH -> "phone $verb is not allowed inside phone do; run it on its own"
            "tap", "longpress", "expect" -> if (n == 1) null else "$verb needs one target"
            "type" -> if (n in 1..2) null else "type needs \"text\" or a target and \"text\""
            "swipe" -> if (n == 1) null else "swipe needs up, down, left or right"
            "back", "home", "recents", "notifications" -> if (n == 0) null else "$verb takes no arguments"
            "key" -> if (n == 1 && t[1].first.lowercase() in KEY_WORDS) null else "key needs one of ${KEY_WORDS.joinToString(", ")}"
            "open" -> if (n >= 1) null else "open needs an app name"
            "wait" -> if (n == 1 && t[1].first.toDoubleOrNull()?.let { it > 0 && it <= MAX_STEP_WAIT_S } == true) null
                else "wait needs a number of seconds up to $MAX_STEP_WAIT_S"
            else -> "unknown step $verb"
        }
    }

    // A batch step in plain words, as describe() puts single commands: typed text is never shown or kept.
    private fun spoken(t: List<Pair<String, Boolean>>): String {
        fun el(): String {
            val g = target(t[1].first, t[1].second)
            return if (g.num > 0) g.num.takeIf { it <= nodes.size }?.let { label(nodes[it - 1]) }.orEmpty() else g.id ?: g.text
        }
        return when (val verb = t[0].first.lowercase()) {
            "tap" -> el().let { if (it.isEmpty()) "tapping" else "tapping \u201c$it\u201d" }
            "longpress" -> el().let { if (it.isEmpty()) "pressing and holding" else "holding \u201c$it\u201d" }
            "type" -> "typing"
            "swipe" -> "scrolling"
            "back", "home" -> "going $verb"
            "recents", "notifications" -> "opening $verb"
            "key" -> when (val k = t[1].first.lowercase()) {
                "tab" -> "moving to the next field"
                "back", "home" -> "going $k"
                "recents", "notifications" -> "opening $k"
                else -> "pressing $k"
            }
            "open" -> "opening " + t.drop(1).joinToString(" ") { it.first }
            "wait" -> "waiting"
            "expect" -> "checking the screen"
            else -> verb
        }
    }

    private fun step(t: List<Pair<String, Boolean>>): String {
        val verb = t[0].first.lowercase()
        fun tgt(i: Int) = target(t[i].first, t[i].second)
        val r = when (verb) {
            "tap" -> waitFor(tgt(1)) { tap(it) }
            "longpress" -> waitFor(tgt(1)) { longPress(it) }
            "type" -> if (t.size == 3) waitFor(tgt(1)) { type(it, t[2].first) } else typeFocused(t[1].first)
            "swipe" -> swipe(t[1].first)
            "back", "home", "recents", "notifications" -> key(verb)
            "key" -> key(t[1].first.lowercase())
            "open" -> openApp(t.drop(1).joinToString(" ") { it.first })
            "wait" -> return pause((t[1].first.toDouble() * 1000).toLong()) ?: "ok"
            "expect" -> return expect(t[1].first)
            else -> "error: unknown step $verb"
        }
        if (r.startsWith("error")) return r
        return pause(SETTLE_MS) ?: "ok"
    }

    // Right after a tap the focused field can belong to a window that is being replaced, so a failed attempt is retried until the deadline.
    private fun typeFocused(text: String): String {
        val until = System.currentTimeMillis() + TARGET_WAIT_MS
        while (true) {
            guard()?.let { return it }
            val focused = focusedInput() != null
            val last = System.currentTimeMillis() >= until
            if (focused || last) {
                val r = type(null, text)
                if (!r.startsWith("error") || last || r != "error: typing failed") return r
            }
            Thread.sleep(POLL_MS)
        }
    }

    // Mid-transition there can briefly be no active window to read.
    private fun finalScreen(): String {
        repeat(8) {
            val s = screen()
            if (!s.startsWith("screen unavailable")) return s
            Thread.sleep(POLL_MS)
        }
        return screen()
    }

    private fun expect(text: String): String {
        val word = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(text.trim()) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
        val until = System.currentTimeMillis() + TARGET_WAIT_MS
        while (true) {
            guard()?.let { return it }
            if (word.containsMatchIn(screen().substringAfter('\n', ""))) return "ok"
            if (System.currentTimeMillis() >= until) return "error: \"$text\" is not on screen"
            Thread.sleep(POLL_MS)
        }
    }

    private fun batch(steps: List<String>): String {
        if (steps.isEmpty()) return "error: phone do needs steps, each as its own quoted argument"
        if (steps.size > MAX_STEPS) return "error: phone do takes at most $MAX_STEPS steps"
        val parsed = steps.map { tokens(it) }
        parsed.forEachIndexed { i, t -> check(t, i == 0)?.let { return "error: step ${i + 1} (${steps[i]}): $it; nothing was done" } }
        val out = StringBuilder()
        batchInRun = Agent.running
        batchEnd = System.currentTimeMillis() + BATCH_MS
        try {
            for ((i, t) in parsed.withIndex()) {
                val r = guard() ?: run {
                    Agent.note("step ${i + 1} of ${steps.size}: ${spoken(t)}")
                    step(t)
                }
                out.append(i + 1).append(". ").append(steps[i]).append(": ").append(r).append('\n')
                if (r == STOPPED || r == WAITING || (batchInRun && !Agent.running)) return out.toString().trim()
                if (r.startsWith("error")) {
                    out.append("stopped at step ${i + 1}\n")
                    break
                }
            }
        } finally {
            batchEnd = 0L
            batchInRun = false
        }
        return out.append(finalScreen()).toString()
    }

    private fun launchable(): Map<String, String> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
        for (ri in packageManager.queryIntentActivities(main, 0)) {
            apps[ri.loadLabel(packageManager).toString()] = ri.activityInfo.packageName
        }
        return apps
    }

    private fun apps(): String = launchable().entries.joinToString("\n") { "${it.key} (${it.value})" }

    private fun open(app: String): String {
        val want = app.trim().lowercase()
        if (want.isEmpty()) return "error: open needs an app name"
        val all = launchable()
        val hits = all.entries.filter { it.key.lowercase() == want || it.value == want }
            .ifEmpty { all.entries.filter { want in it.key.lowercase() } }
        val pkg = hits.firstOrNull { Gate.offLimits(it.value) == null }?.value
        if (pkg == null && hits.isNotEmpty()) return Gate.offLimits(hits[0].value) ?: Gate.OFF_LIMITS
        val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
            ?: return "error: no app matching \"$app\"; run `phone apps`"
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "opened $pkg"
    }
}
