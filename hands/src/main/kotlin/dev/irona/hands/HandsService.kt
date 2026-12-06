package dev.irona.hands

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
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

class HandsService : AccessibilityService() {
    companion object {
        const val PORT = 8765
        private const val WAITING = "error: waiting for the user's answer"
        private const val MAX_TASK = 200
        private const val STOPPED = "error: stopped by the user. Stop now and report what you had done."

        @Volatile
        var running = false

        @Volatile
        private var instance: HandsService? = null

        // Nobody touches the phone during a scheduled run, so without this the screen would time out and lock mid-task.
        fun keepAwake(on: Boolean) {
            val svc = instance ?: return
            android.os.Handler(android.os.Looper.getMainLooper()).post { svc.awake(on) }
        }

        private const val MAX_LABEL = 120
        private const val MAX_ABSORBED_PIECES = 4
        private const val SETTLE_MS = 700L
        private const val MAX_HEADERS = 50
        private const val MAX_LINE = 65536
        private val ACTIONS = setOf("/tap", "/tapxy", "/longpress", "/type", "/swipe", "/key", "/open", "/do", "/intent", "/link", "/wait")
        private const val MAX_STEPS = 10
        private const val TARGET_WAIT_MS = 3000L
        private const val POLL_MS = 250L
        private const val MAX_STEP_WAIT_S = 10
        // Well inside phone's 60 s curl limit, so a batch never outlives the call that started it.
        private const val BATCH_MS = 25_000L
        private val NOT_IN_BATCH = setOf("ask", "done", "when", "remember", "forget", "intent", "link")
        private const val NO_RUN = "error: no task is running"
    }

    @Volatile
    private var server: ServerSocket? = null
    private val nodes = ArrayList<AccessibilityNodeInfo>()
    private val workers = java.util.concurrent.Executors.newFixedThreadPool(6)
    private val bounds = ArrayList<Rect>()
    private val texts = ArrayList<String>()
    private var shown = ""

    @Volatile
    private var batchEnd = 0L

    @Volatile
    private var batchInRun = false

    // A manifest receiver never gets USER_PRESENT on Android 8+, and this service runs whenever the agent can.
    private val unlocked = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) = Scheduler.unlocked(c)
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

    // Pressing power during a scheduled run means "not now": end it rather than act on a dark screen.
    private val screenOff = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            if (Agent.scheduled()) Agent.stop(c)
        }
    }

    override fun onServiceConnected() {
        instance = this
        registerReceiver(screenOff, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF))
        Agent.reset(this)
        thread(name = "hands-server", isDaemon = true) { serve() }
        registerReceiver(unlocked, android.content.IntentFilter(android.content.Intent.ACTION_USER_PRESENT))
        Scheduler.fire(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        runCatching { unregisterReceiver(unlocked) }
        runCatching { unregisterReceiver(screenOff) }
        awake(false)
        instance = null
        runCatching { server?.close() }
        workers.shutdownNow()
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
                        workers.execute {
                            c.use {
                                runCatching {
                                    it.soTimeout = 5000
                                    handle(it)
                                }.onFailure { e -> Log.w("hands", "request failed", e) }
                            }
                        }
                    }
                }
                break
            } catch (e: IOException) {
                Log.e("hands", "could not listen on port $PORT, retrying", e)
                running = false
                Thread.sleep(5000)
            }
        }
        running = false
    }

    private fun handle(c: Socket) {
        val input = c.getInputStream().bufferedReader()
        val deadline = System.currentTimeMillis() + 5000
        val requestLine = readLine(input, deadline) ?: return
        var token = ""
        for (n in 0 until MAX_HEADERS) {
            val line = readLine(input, deadline)
            if (line.isNullOrEmpty()) break
            val i = line.indexOf(':')
            if (i > 0 && line.substring(0, i).trim().equals("X-Token", ignoreCase = true)) {
                token = line.substring(i + 1).trim()
            }
        }
        val target = requestLine.split(" ").getOrElse(1) { "/" }
        val path = target.substringBefore('?')
        val pairs = parseQuery(target.substringAfter('?', ""))
        val params = pairs.toMap()
        val steps = pairs.filter { it.first == "s" }.map { it.second }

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
                route(path, params, steps)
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

    private fun route(path: String, p: Map<String, String>, steps: List<String>): String = when (path) {
        "/ask" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else Agent.ask(this, p["q"].orEmpty().ifBlank { "Continue?" }, 180)
        "/done" -> { Agent.done(this, p["text"].orEmpty(), p["run"]?.toIntOrNull()); "ok" }
        "/notifs" -> NotifReader.list(p.int("n").takeIf { it > 0 } ?: 15)
        "/rules" -> Triggers.list(this)
        "/forget" -> Triggers.remove(this, p.int("n"))
        "/when" -> if (!Agent.running) NO_RUN else addRule(p)
        "/every" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else addSchedule(p)
        "/schedules" -> Schedules.list(this)
        "/unschedule" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else removeSchedule(p["id"].orEmpty().trim().trimEnd('.'))
        "/apps" -> apps()
        else -> synchronized(nodes) { screenRoute(path, p, steps) }
    }

    private fun addSchedule(p: Map<String, String>): String {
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
        if (Agent.ask(this, q.replace(Regex("\\s+"), " "), 180) != "approved") return "error: the user did not approve this schedule"
        return Schedules.add(this, plan, task)
    }

    private fun removeSchedule(id: String): String {
        if (!Agent.interactive) return "error: schedules can only be removed in a task the user started"
        val s = Schedules.load(this).firstOrNull { it.id == id } ?: return "error: no schedule $id; run `phone schedules`"
        if (Agent.ask(this, "Delete the schedule? ${Schedules.describe(s)}: ${s.task}", 180) != "approved") return "error: the user did not approve deleting it"
        return Schedules.remove(this, id)
    }

    private fun addRule(p: Map<String, String>): String {
        val app = p["app"].orEmpty()
        val match = p["match"].orEmpty()
        val task = p["task"].orEmpty()
        // The approval prompt has to show the whole rule, so rules stay short.
        if (task.length > MAX_TASK || match.length > 60) return "error: keep the task under $MAX_TASK characters and the words under 60"
        // A run steered by a malicious message could otherwise make itself permanent, so every rule needs the user's OK.
        val q = "Save a rule? When ${app.ifBlank { "?" }}${if (match.isNotBlank()) " says \"$match\"" else ""}: $task"
        if (Agent.ask(this, q.replace(Regex("\\s+"), " "), 180) != "approved") return "error: the user did not approve this rule"
        return Triggers.add(this, app, match, task)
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
            "/tapxy" -> then(if (gestureTap(p.int("x"), p.int("y"))) "tapped" else "error: tap failed")
            "/longpress" -> then(
                if (p.containsKey("x")) { if (gestureHold(p.int("x"), p.int("y"))) "long-pressed" else "error: long press failed" }
                else pick(p) { longPress(it) },
            )
            "/type" -> then(if (p.containsKey("sel") || p.containsKey("id")) pick(p) { type(it, p["text"]) } else type(null, p["text"]))
            "/swipe" -> then(swipe(p["dir"].orEmpty()))
            "/key" -> then(key(p["k"].orEmpty()))
            "/open" -> then(open(p["app"].orEmpty()))
            "/do" -> batch(steps)
            else -> "error: unknown command $path"
        }
    }

    private fun moveSheet() {
        val sheet = Agent.sheet ?: return
        // Someone who opened the sheet mid-run gets a moment to read it or press stop before the agent's taps close it.
        if (sheet.userOpened) {
            val until = System.currentTimeMillis() + 5_000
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
                else -> "opening $k"
            }
            "/open" -> "opening ${p["app"].orEmpty()}"
            "/do" -> "working through a few steps"
            else -> null
        }
    }

    private fun Map<String, String>.int(key: String): Int = this[key]?.trim()?.toIntOrNull() ?: -1

    private fun longPress(id: Int): String {
        if (id < 1 || id > nodes.size) return "error: no element [$id]; run `phone screen` first"
        var t: AccessibilityNodeInfo? = nodes[id - 1]
        while (t != null) {
            if (t.isLongClickable) {
                Agent.injected()
                if (t.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return "long-pressed [$id]"
            }
            t = t.parent
        }
        val r = bounds[id - 1]
        return if (gestureHold(r.centerX(), r.centerY())) "long-pressed [$id]" else "error: long press failed"
    }

    private fun gestureHold(x: Int, y: Int): Boolean {
        if (x < 0 || y < 0) return false
        return gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 900)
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
        val root = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName != packageName }?.root
            ?: rootInActiveWindow ?: return "screen unavailable (no active window)".also { shown = it }
        val dm = realMetrics()
        val sb = StringBuilder("app: ${root.packageName} | screen ${dm.widthPixels}x${dm.heightPixels}\n")
        walk(root, false, sb, 0)
        if (nodes.isEmpty()) sb.append("(no readable elements)")
        shown = sb.toString().trim()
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
                    if (pieces.size <= MAX_ABSORBED_PIECES) {
                        text = clip(pieces.joinToString(" · "))
                        childAbsorbed = true
                    }
                }
                emit(n, text, sb)
            } else if (n.isScrollable) {
                emit(n, own, sb)
                childAbsorbed = false
            } else if (own.isNotEmpty() && !absorbed) {
                emit(n, own, sb)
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

    private fun label(n: AccessibilityNodeInfo): String {
        if (n.isPassword) return "(password field)"
        val raw = n.text?.takeIf { it.isNotEmpty() } ?: n.contentDescription ?: return ""
        val s = clip(raw.toString().replace(Regex("\\s+"), " ").trim())
        return if (n.isEditable && n.isShowingHintText) "(hint) $s" else s
    }

    private fun clip(s: String): String = if (s.length > MAX_LABEL) s.substring(0, MAX_LABEL) + "…" else s

    private fun tap(id: Int): String {
        if (id < 1 || id > nodes.size) return "error: no element [$id]; run `phone screen` first"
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
        return if (gestureTap(r.centerX(), r.centerY())) "tapped [$id]" else "error: tap failed"
    }

    private fun gestureTap(x: Int, y: Int): Boolean {
        if (x < 0 || y < 0) return false
        return gesture(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, 60)
    }

    private fun gesture(path: Path, durationMs: Long): Boolean {
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        Agent.injected()
        val ok = dispatchGesture(g, null, null)
        Thread.sleep(durationMs + 100)
        Agent.injected()
        return ok
    }

    private fun swipe(dir: String): String {
        val dm = realMetrics()
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels / 2f
        val dx = dm.widthPixels * 0.3f
        val dy = dm.heightPixels * 0.22f
        val path = Path()
        when (dir) {
            "up" -> { path.moveTo(cx, cy + dy); path.lineTo(cx, cy - dy) }
            "down" -> { path.moveTo(cx, cy - dy); path.lineTo(cx, cy + dy) }
            "left" -> { path.moveTo(cx + dx, cy); path.lineTo(cx - dx, cy) }
            "right" -> { path.moveTo(cx - dx, cy); path.lineTo(cx + dx, cy) }
            else -> return "error: swipe needs up, down, left or right"
        }
        return if (gesture(path, 300)) "swiped $dir" else "error: swipe failed"
    }

    private fun type(id: Int?, text: String?): String {
        if (text == null) return "error: type needs text"
        val target = if (id != null) {
            if (id < 1 || id > nodes.size) return "error: no element [$id]; run `phone screen` first"
            nodes[id - 1]
        } else {
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        } ?: return "error: no focused input; give an element number"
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
            else -> return "error: unknown key $k"
        }
        Agent.injected()
        return if (performGlobalAction(action)) "pressed $k" else "error: $k failed"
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
            in NOT_IN_BATCH -> "phone $verb is not allowed inside phone do; run it on its own"
            "tap", "longpress", "expect" -> if (n == 1) null else "$verb needs one target"
            "type" -> if (n in 1..2) null else "type needs \"text\" or a target and \"text\""
            "swipe" -> if (n == 1) null else "swipe needs up, down, left or right"
            "back", "home", "recents", "notifications" -> if (n == 0) null else "$verb takes no arguments"
            "open" -> if (n >= 1) null else "open needs an app name"
            "wait" -> if (n == 1 && t[1].first.toDoubleOrNull()?.let { it > 0 && it <= MAX_STEP_WAIT_S } == true) null
                else "wait needs a number of seconds up to $MAX_STEP_WAIT_S"
            else -> "unknown step $verb"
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
            "open" -> open(t.drop(1).joinToString(" ") { it.first })
            "wait" -> return pause((t[1].first.toDouble() * 1000).toLong()) ?: "ok"
            "expect" -> return expect(t[1].first)
            else -> "error: unknown step $verb"
        }
        if (r.startsWith("error")) return r
        return pause(SETTLE_MS) ?: "ok"
    }

    private fun typeFocused(text: String): String {
        val until = System.currentTimeMillis() + TARGET_WAIT_MS
        while (true) {
            guard()?.let { return it }
            if (rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) != null || System.currentTimeMillis() >= until) {
                return type(null, text)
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
                    Agent.note("step ${i + 1} of ${steps.size}: ${steps[i]}")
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
        val pkg = all.entries.firstOrNull { it.key.lowercase() == want || it.value == want }?.value
            ?: all.entries.firstOrNull { want in it.key.lowercase() }?.value
        val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
            ?: return "error: no app matching \"$app\"; run `phone apps`"
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "opened $pkg"
    }
}
