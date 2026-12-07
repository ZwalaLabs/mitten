package com.askmitten.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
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

        // The Hang up button on the notice about a call that started during a task.
        fun hangUpCall(ctx: android.content.Context) {
            val svc = instance ?: run {
                NotifReader.hangUp()
                Agent.cancel(ctx, Agent.ID_CALL)
                return
            }
            svc.main.post { svc.hangUpFromNotice() }
        }

        fun keyboardShown(): Boolean = instance?.let { svc ->
            runCatching { svc.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } }.getOrDefault(false)
        } == true

        // Watches the run for a call it starts without the user's yes, whatever button or gesture started it.
        fun watchCalls() {
            val svc = instance ?: return
            svc.main.post { svc.startWatch() }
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
        private const val HIDDEN_SCREEN = "screen unavailable: a protected system screen is showing (such as a permission prompt or default apps), and Android hides it from the agent; leave it for the user and tell them what it asks, or use phone back"
        private const val MAX_STEP_WAIT_S = 10
        // Well inside phone's 60 s curl limit, so a batch never outlives the call that started it.
        private const val BATCH_MS = 25_000L
        private val NOT_IN_BATCH = setOf("ask", "done", "when", "once", "every", "cancel", "remember", "intent", "link")
        private const val NO_RUN = "error: no task is running"
        private const val CALL_YES = "a call needs its own yes first: `phone ask call \"<who>\"`, or `phone ask join \"<meeting>\"` for a meeting (no other question allows one), and that yes allows one call within a minute"
        private const val NO_CALL_TAP = "error: not tapped: this would start or answer a call; $CALL_YES"
        private const val NO_CALL_APP = "error: not done: a task the user didn't start can't touch the phone app or a call screen; $CALL_YES"
        private const val NO_CALL_SWIPE = "error: not swiped: a sideways swipe in a phone, contacts or chat app can start a call on some phones; $CALL_YES"
        private val CALL_APPS = setOf(
            "com.android.server.telecom", "com.android.dialer", "com.google.android.dialer", "com.android.incallui",
            "com.samsung.android.dialer", "com.samsung.android.incallui", "com.android.contacts", "com.google.android.contacts",
            "com.samsung.android.app.contacts",
        )
        private val IN_CALL_UI = setOf("com.android.incallui", "com.samsung.android.incallui", "com.android.server.telecom")
        // Chat and SMS apps with call buttons; the phone's own SMS app is added at run time.
        private val CHAT_APPS = setOf(
            "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging",
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.google.android.apps.tachyon",
            "com.facebook.orca", "com.viber.voip", "com.skype.raider", "jp.naver.line.android", "com.tencent.mm", "com.kakao.talk",
            "us.zoom.videomeetings", "com.microsoft.teams", "com.discord", "com.Slack", "com.google.android.apps.meetings",
        )
        private const val MAX_CALLEE = 60
        private const val CALL_POLL_MS = 300L
        // A call that goes live this soon after the run's own input is the run's; otherwise the user placed it.
        private const val BLAME_MS = 3000L
        private const val GRACE_MS = 10_000L
        // Inside the 30 s limit of both phone and the in-app loop, so a held action never fires after its command gave up.
        private const val RING_HOLD_MS = 25_000L
        // A line that goes live this soon after ringing was answered, by the user since the run's actions wait while it rings.
        private const val RING_SEEN_MS = 5000L
        // Some VoIP apps flicker from ringing to idle before the call goes live, so a hold ends only after this long without a ring.
        private const val RING_QUIET_MS = 1000L
        private const val NOTICE_POLL_MS = 1000L
        // After the last of hangUp's four tries, 2.5 s apart.
        private const val HANG_UP_CHECK_MS = 9000L
        private val STOPPED_NOTICE = "Mitten stopped a task" to "a call started while a task was running. if you didn't start it, hang up."
        private val AFTER_NOTICE = "A call started after a task" to "a call started just after a task. if you didn't start it, hang up."
        private const val RINGING = "error: not done: the phone is ringing and a run never touches a ringing call; run `phone wait 10`, then try again"
        private const val PHONE_VERSION = 3
        private const val OLD_CALL_PHONE = "error: this phone command is too old to ask for a call; tell the user to run scripts/install.sh to update the phone command, and stop"
        private const val ENDED = "error: this task has ended"
        // Commands that ask the user or change what Mitten does; only the agent of the live run, holding its key, may send them.
        private val RUN_SCOPED = setOf("/ask", "/intent", "/link", "/when", "/once", "/every", "/cancel", "/unschedule", "/remember")
        private const val OLD_PHONE = "error: phone tools are out of date; rerun scripts/install.sh"
        private const val SHEET_GONE_MS = 2_000L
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

    // Per request: set while a request from a phone script older than `phone ask call` is handled.
    private val oldPhone = ThreadLocal<Boolean>()

    @Volatile
    private var ringSeenAt = 0L

    // When the current ring began, and whether the ringtone sounded for it or the phone's dialer showed it: either way a call
    // coming in, as an outgoing phone call never reads as ringing. Otherwise only some app's call notification showed it.
    @Volatile
    private var ringStart = 0L

    @Volatile
    private var ringByMode = false

    @Volatile
    private var ringByDialer = false

    // Apps whose call notification showed the current ring as an ongoing call, apps that showed it any other way at any
    // point (an incoming call can turn ongoing as it is answered), and the app in front at the run's last input.
    @Volatile
    private var ringOutgoing = emptySet<String>()

    @Volatile
    private var ringOther = emptySet<String>()

    @Volatile
    private var inputApp: String? = null

    private fun injected() {
        Agent.injected()
        inputApp = topApp()?.packageName?.toString()
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private enum class Line { IDLE, RINGING, LIVE }

    // The rest of the call watch runs on the main thread; callLive is also read by the guard on a worker.
    @Volatile
    private var callLive = false
    private var callUi = false
    private var watchRun: String? = null
    private var lastLine = Line.IDLE
    private var exempt = false
    private var graceUntil = 0L
    private val watch = object : Runnable {
        override fun run() {
            watchCalls()
            if (watching()) main.postDelayed(this, CALL_POLL_MS)
        }
    }

    @Volatile
    private var batchEnd = 0L

    @Volatile
    private var batchInRun = false

    // A manifest receiver never gets USER_PRESENT on Android 8+, and this service runs whenever the agent can.
    private val unlocked = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            Scheduler.unlocked(c)
            Rules.unlocked(c)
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
        Rules.connected(this)
        if (Agent.running) startWatch()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            (event.parcelableData as? android.app.Notification)?.let { n -> event.packageName?.let { NotifReader.shown(it.toString(), n) } }
            return
        }
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()
        if (Gate.offLimits(pkg) == Gate.TERMUX_OFF) leaveTermux()
        if (pkg != null && pkg != packageName && pkg != "com.android.systemui") {
            val cls = event.className?.toString().orEmpty()
            callUi = pkg in IN_CALL_UI || cls.contains("InCallActivity", ignoreCase = true) || cls.contains(".incallui.", ignoreCase = true)
            if (callUi) watchCalls()
        }
    }

    private fun startWatch() {
        main.removeCallbacks(watch)
        watchRun = Agent.logId
        graceUntil = 0L
        // A call the user was already on when the run started is theirs, unless the last run's input just started it;
        // one the last watch already knew as the user's or as approved stays so, however soon this run follows.
        val now = line()
        val known = lastLine == Line.LIVE && (exempt || callLive)
        callLive = false
        exempt = now == Line.LIVE && (known || answered() || !Agent.injectedWithin(BLAME_MS))
        // A phone ringing as the run starts counts as a first ring.
        lastLine = if (exempt) Line.LIVE else Line.IDLE
        watchCalls()
        main.postDelayed(watch, CALL_POLL_MS)
    }

    // A tap and `done` in one reply end the run before the call they started connects, so the watch outlasts a run
    // whose last input was recent.
    private fun watching(): Boolean {
        if (Agent.logId != watchRun || watchRun == null) return false
        if (Agent.running) return true
        if (graceUntil == 0L) graceUntil = if (Agent.injectedWithin(GRACE_MS)) SystemClock.elapsedRealtime() + GRACE_MS else -1L
        return SystemClock.elapsedRealtime() < graceUntil
    }

    // The in-call screen counts too, unless what it shows is a ringing call; a hang-up waits on the audio and notifications only.
    private fun line(screen: Boolean = true): Line {
        val mode = audioMode()
        return when {
            mode == android.media.AudioManager.MODE_IN_CALL || mode == android.media.AudioManager.MODE_IN_COMMUNICATION || NotifReader.talking() -> Line.LIVE
            mode == android.media.AudioManager.MODE_RINGTONE || NotifReader.inCall() -> Line.RINGING.also {
                val t = SystemClock.elapsedRealtime()
                if (t - ringSeenAt > RING_QUIET_MS) {
                    ringStart = t
                    ringByMode = false
                    ringByDialer = false
                    ringOutgoing = emptySet()
                    ringOther = emptySet()
                }
                if (mode == android.media.AudioManager.MODE_RINGTONE) ringByMode = true
                if (NotifReader.ringingPackages().any { it in dialers() }) ringByDialer = true
                val (out, other) = NotifReader.ringingByKind()
                ringOutgoing = ringOutgoing + out
                ringOther = ringOther + other
                ringSeenAt = t
            }
            screen && callUi -> Line.LIVE
            else -> Line.IDLE
        }
    }

    // A poll can miss the step from ringing to live; a call that rang just now, with no input from the run since, was answered.
    private fun answered(): Boolean {
        val since = SystemClock.elapsedRealtime() - ringSeenAt
        return since < RING_SEEN_MS && !Agent.injectedWithin(since) && incoming()
    }

    // Another app's outgoing "calling…" notification can read as ringing, so such a ring counts as someone calling in only
    // if the run's input didn't come just before it began.
    private fun incoming() = ringByMode || ringByDialer || !Agent.injectedWithin(SystemClock.elapsedRealtime() - ringStart + BLAME_MS)

    private fun dialers(): Set<String> {
        val telecom = getSystemService(android.telecom.TelecomManager::class.java)
        return IN_CALL_UI + listOfNotNull(
            runCatching { telecom.defaultDialerPackage }.getOrNull(),
            if (Build.VERSION.SDK_INT >= 29) runCatching { telecom.systemDialerPackage }.getOrNull() else null,
        )
    }

    private fun audioMode() = getSystemService(android.media.AudioManager::class.java).mode

    // Labels can miss a call button, so this watches the call itself: one the run started without the user's yes is hung up.
    private fun watchCalls() {
        if (!watching()) return
        val now = line()
        val was = lastLine
        lastLine = now
        if (now != was) Log.i("mitten", "line $was -> $now" + if (now == Line.RINGING) " (" + (if (ringByMode) "ringtone" else if (ringByDialer) "dialer, no ringtone" else "another app's call notification") + ")" else "")
        if (now == Line.IDLE) {
            exempt = false
            callLive = false
        }
        // While the phone rings the run's actions wait (ringHold), so whoever answers is the user.
        if (now == Line.RINGING && was != Line.RINGING && !exempt && !callLive) {
            // After the run, a ring its last input may have started is still watched until the grace period ends.
            if (Agent.running) Log.i("mitten", "a call is ringing; holding run ${Agent.logId}'s actions") else if (incoming()) watchRun = null
            return
        }
        if (now != Line.LIVE || was == Line.LIVE || exempt || callLive) return
        // Checked first so an approved Answer tap uses up its approval.
        if (Agent.callExpected()) {
            Agent.callConnected()
            callLive = true
            Log.i("mitten", "the call the user approved is on")
            return
        }
        if ((was == Line.RINGING && incoming()) || answered()) {
            exempt = true
            Log.i("mitten", "the user answered a call during run ${Agent.logId}; it goes on " +
                "(ringtone $ringByMode, dialer $ringByDialer, ring began ${SystemClock.elapsedRealtime() - ringStart} ms ago, input ${Agent.injectedAgo()} ms ago)")
            return
        }
        // A ring the run's input may have begun could be its own outgoing call or one the user took on a silent phone, so the
        // run stops and the user decides. Only a ring from the app the run was acting in, whose notification calls it an
        // ongoing call, is surely the run's own.
        val rang = was == Line.RINGING || SystemClock.elapsedRealtime() - ringSeenAt < RING_SEEN_MS
        val ownCall = rang && !incoming() && inputApp?.let { it in ringOutgoing && it !in ringOther } == true
        if (rang && !incoming() && !ownCall) {
            watchRun = null
            Log.w("mitten", "a call went live from a ring just after run ${Agent.logId}'s input; stopping the run, leaving the call")
            val stopped = Agent.running
            if (stopped) Agent.stop(this, "I stopped because a call started.")
            callNotice = if (stopped) STOPPED_NOTICE else AFTER_NOTICE
            postCallNotice()
            return
        }
        // A call with no input from the run just before it was placed some other way: from a car, a watch, a headset.
        if (!ownCall && !Agent.injectedWithin(BLAME_MS)) {
            watchRun = null
            if (Agent.running) {
                Log.i("mitten", "a call started during run ${Agent.logId}, not from its input; ending the run")
                Agent.stop(this, "I stopped because a call started.")
            }
            return
        }
        val unattended = Agent.unattended() || (!Agent.running && Agent.lastUnattended)
        watchRun = null
        Log.w("mitten", "run ${Agent.logId} placed a call without the user's yes; hanging up" + if (Agent.running) " and stopping it" else ", after it ended")
        hangUp(0)
        if (Agent.running) Agent.stop(this, "I stopped: this task started a call you hadn't approved, so I hung up.")
        val who = if (unattended) "a task i started on my own" else "a task"
        Agent.notifyUser(this, Agent.ID_CALL, "Mitten stopped a call", "$who tried to place a call; i stopped it.", emptyList())
    }

    // The call's own notification first, then an end-call button in a call or chat app, then the headset key, until the line is quiet.
    // A ringing phone is never touched: that call is someone else's.
    private fun hangUp(attempt: Int) {
        val now = line(screen = false)
        if (attempt > 0 && now == Line.IDLE) {
            Log.i("mitten", "the call is over")
            return
        }
        if (now == Line.RINGING) {
            Log.i("mitten", "the phone is ringing; no more hang-up tries")
            return
        }
        val how = when {
            NotifReader.hangUp() -> "its notification"
            endCallButton()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true -> "the end-call button"
            Build.VERSION.SDK_INT >= 31 && audioMode() == android.media.AudioManager.MODE_IN_CALL &&
                performGlobalAction(GLOBAL_ACTION_KEYCODE_HEADSETHOOK) -> "the headset key"
            else -> null
        }
        Log.i("mitten", "hang-up try ${attempt + 1}: ${how ?: "nothing to press"}")
        // Audio stays in call mode for a moment after a hang-up, so the next try waits long enough not to press anything twice.
        if (attempt < 3) main.postDelayed({ hangUp(attempt + 1) }, 2500)
    }

    // The notice about a call that may be the run's stays until the line is quiet, and comes back if its Hang up ended nothing.
    private var callNotice: Pair<String, String>? = null

    private val noticeWatch = object : Runnable {
        override fun run() {
            if (callNotice == null) return
            if (line(screen = false) == Line.IDLE) {
                callNotice = null
                Agent.cancel(this@MittenService, Agent.ID_CALL)
                Log.i("mitten", "the call is over; cleared the notice")
                return
            }
            main.postDelayed(this, NOTICE_POLL_MS)
        }
    }

    private fun postCallNotice() {
        val (title, text) = callNotice ?: return
        Agent.notifyUser(this, Agent.ID_CALL, title, text, listOf("Hang up" to Agent.hangUpIntent(this)))
        main.removeCallbacks(noticeWatch)
        main.postDelayed(noticeWatch, NOTICE_POLL_MS)
    }

    private fun hangUpFromNotice() {
        Log.i("mitten", "the user tapped hang up")
        Agent.cancel(this, Agent.ID_CALL)
        main.removeCallbacks(noticeWatch)
        hangUp(0)
        main.postDelayed({
            if (callNotice == null) return@postDelayed
            if (line(screen = false) == Line.IDLE) {
                callNotice = null
                return@postDelayed
            }
            Log.i("mitten", "hang up ended nothing; the notice is back")
            postCallNotice()
        }, HANG_UP_CHECK_MS)
    }

    // Only call and chat apps' windows: a VPN's "Disconnect" or a cookie banner's "Reject" is no hang-up.
    private fun endCallButton(): AccessibilityNodeInfo? {
        val apps = callApps() + chatApps() + IN_CALL_UI
        return windows.mapNotNull { it.root }.filter { it.packageName?.toString() in apps }.firstNotNullOfOrNull { findEnd(it, 0) }
    }

    private fun findEnd(n: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40 || !n.isVisibleToUser) return null
        if (Gate.endsCall(n.text?.toString(), n.contentDescription?.toString(), n.viewIdResourceName)) {
            var t: AccessibilityNodeInfo? = n
            while (t != null && !t.isClickable) t = t.parent
            if (t != null) return t
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> findEnd(c, depth + 1)?.let { return it } }
        return null
    }

    // Android 14+ hides permission and other sensitive system screens from services that aren't accessibility tools.
    private fun hiddenApp() = hiddenWindow() != null

    private fun hiddenWindow() =
        if (Build.VERSION.SDK_INT >= 34) windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive && it.root == null } else null

    // Its title still says what it asks, such as "Allow YouTube to send you notifications?", so the agent can pass that on.
    private fun hiddenScreen(): String {
        val title = hiddenWindow()?.title?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return if (title.isEmpty()) HIDDEN_SCREEN else "$HIDDEN_SCREEN. Its title: \"${clip(title, 120)}\""
    }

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
        var phoneVersion = ""
        var runKey = ""
        var keyed = false
        for (n in 0 until MAX_HEADERS) {
            val line = readLine(input, deadline)
            if (line.isNullOrEmpty()) break
            val i = line.indexOf(':')
            if (i > 0 && line.substring(0, i).trim().equals("X-Token", ignoreCase = true)) {
                token = line.substring(i + 1).trim()
            } else if (i > 0 && line.substring(0, i).trim().equals("X-Phone", ignoreCase = true)) {
                phoneVersion = line.substring(i + 1).trim()
            } else if (i > 0 && line.substring(0, i).trim().equals("X-Run", ignoreCase = true)) {
                runKey = line.substring(i + 1).trim()
                keyed = true
            }
        }
        // Scripts from before `phone ask call` send an older version or none; then a call can't be approved, and the agent is told so once.
        oldPhone.set((phoneVersion.toIntOrNull() ?: 0) < PHONE_VERSION)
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
            } finally {
                oldPhone.remove()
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
        "/ask" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else ask(p["q"].orEmpty().trim(), p["kind"], p["who"].orEmpty(), run)
        // pi exits non-zero when it never got going (no key, no network); 124 and 143 are the timeout and the stop, worded already.
        "/done" -> { Agent.done(this, p["text"].orEmpty(), p["run"]?.toIntOrNull(), failed = (p["exit"]?.toIntOrNull() ?: 0) !in setOf(0, 124, 143)); "ok" }
        "/notifs" -> NotifReader.list(
            p.int("n").takeIf { it > 0 } ?: 15, mask = Agent.running && !Agent.interactive,
            reveal = Agent.running && Agent.interactive && Memory.keyword(Agent.task),
        )
        // rules, schedules and unschedule are the old verbs, kept working for prompts written before saved and cancel.
        "/saved", "/rules", "/schedules" -> SavedTasks.list(this)
        "/cancel" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else cancelSaved(p["id"].orEmpty().trim().trimEnd('.'), run)
        "/when" -> if (!Agent.running) NO_RUN else addRule(p, run)
        "/remember" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else remember(p["text"].orEmpty())
        "/once" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else addSchedule(p, run, once = true)
        "/every" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else addSchedule(p, run, once = false)
        "/unschedule" -> if (!Agent.running) NO_RUN else if (Agent.halted()) STOPPED else cancelSaved(p["id"].orEmpty().trim().trimEnd('.'), run)
        "/apps" -> apps()
        "/ping" -> "ok"
        "/brief" -> runCatching { Skills.brief(this, inApp = run >= 0 && Agent.inApp) }.getOrElse { "error: could not build the brief: ${it.message}" }
        "/skill" -> runCatching { Skills.card(this, p["name"].orEmpty()) }.getOrElse { "error: could not read skills: ${it.message}" }
        "/intent", "/link" -> ringHold() ?: launch(path, p, pairs.filter { it.first == "a" }.map { it.second }, run)
        else -> (if (path in ACTIONS) ringHold() else null) ?: synchronized(nodes) { screenRoute(path, p, pairs.filter { it.first == "s" }.map { it.second }) }
    }

    // `phone ask call "Kenji"` is the only question whose yes allows a call, and the service words it, so a yes to
    // anything else ("Shall I sort this out?") never turns into one.
    // kind is set only by the verbs `phone ask call "NAME"` and `phone ask join "MEETING"`, so a question that merely starts
    // with "Call" or "Join" ("Join the waitlist?") stays a plain question.
    private fun ask(q: String, kind: String?, rawWho: String, run: Int): String {
        if (kind == null && oldPhone.get() == true && Regex("^(?:video )?(?:call|join)\\b", RegexOption.IGNORE_CASE).containsMatchIn(q)) return OLD_CALL_PHONE
        if (kind == null) return Agent.ask(this, q.ifBlank { "Continue?" }, 180, run)
        if (kind != "call" && kind != "join") return "error: use phone ask call \"NAME\" or phone ask join \"MEETING\""
        // One short line, so padding can't push anything else into the question.
        val who = clip(rawWho.trim().lineSequence().first().replace(Regex("\\s+"), " ").trim().trimEnd('.', '?', '!').trim(), MAX_CALLEE)
        val join = kind == "join"
        if (who.isEmpty() && !join) return "error: say who the call is to: phone ask call \"Kenji\""
        val question = if (join) "This will join a call" + (if (who.isEmpty()) "." else ": $who.") else "This will place a phone call to $who."
        val a = Agent.ask(this, question, 180, run)
        if (a == "approved") Agent.approveCall()
        return a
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
            if (answer != "approved") return "${AgentLoop.DECLINE} opening it ($answer)"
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

    private fun addSchedule(p: Map<String, String>, run: Int, once: Boolean): String {
        val task = p["task"].orEmpty().trim()
        // A task started by a notification could be steered by its text, so only the user's own requests may set up schedules.
        if (!Agent.interactive) return "error: one-time tasks and routines can only be saved in a task the user started"
        if (task.isEmpty() || task.length > MAX_TASK) return "error: give a task under $MAX_TASK characters"
        val spec = p["when"].orEmpty().trim().let { if (once && !it.startsWith("once", ignoreCase = true)) "once $it" else it }
        val plan = when (val r = Schedules.resolve(this, spec, once)) {
            is Schedules.Plan -> r
            else -> return r.toString()
        }
        Scheduler.blocker(this)?.let { return it }
        // phone every still takes a "once …" spec, so the plan, not the verb, says which kind this is.
        val kind = if (Schedules.parse(plan.spec) is Schedules.When.Once) "one-time task" else "routine"
        val q = "Save a $kind that runs by itself? ${plan.text}: $task"
        val ask = Prefs.askFirst(this)
        if (ask) Agent.ask(this, q.replace(Regex("\\s+"), " "), 180, run).let { if (it != "approved") return "${AgentLoop.DECLINE} this $kind ($it)" }
        val out = Schedules.add(this, plan, task)
        if (!ask && !out.startsWith("error")) Schedules.load(this).lastOrNull()?.let { Rules.savedSchedule(this, it) }
        return out
    }

    // A rule's id is its position, r1, r2, … as phone saved prints it; a one-time task's or routine's is its six-character id.
    private fun cancelSaved(id: String, run: Int): String {
        if (!Agent.interactive) return "error: one-time tasks, routines and rules can only be cancelled in a task the user started"
        val missing = "error: nothing saved has id $id; run `phone saved`"
        val n = Regex("r(\\d{1,3})", RegexOption.IGNORE_CASE).matchEntire(id)?.groupValues?.get(1)?.toInt()
        if (n != null) {
            val r = Rules.load(this).getOrNull(n - 1) ?: return missing
            if (Prefs.askFirst(this)) Agent.ask(this, "Delete this rule? ${Wording.spoken(r)}: ${r.task}", 180, run).let { if (it != "approved") return "${AgentLoop.DECLINE} deleting it ($it)" }
            return Rules.remove(this, r)
        }
        val s = Schedules.load(this).firstOrNull { it.id == id } ?: return missing
        if (Prefs.askFirst(this)) Agent.ask(this, "Delete this ${Wording.noun(s)}? ${Wording.spoken(this, s)}: ${s.task}", 180, run).let { if (it != "approved") return "${AgentLoop.DECLINE} deleting it ($it)" }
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
        val from = p["from"].orEmpty().trim()
        val cond = p["if"].orEmpty().trim()
        // An old phone script, or a flag written as --from=Dave, would otherwise save the flag as the words or the task.
        if (listOf(app, match, task).any { it.trim().startsWith("--") } || Regex("(^|\\s)--(from|if)\\b").containsMatchIn(task)) {
            return "error: a flag ended up in the app, words or task; write --from \"NAME\" and --if \"condition\" as separate arguments, and if this keeps happening tell the user to run scripts/install.sh to update the phone command"
        }
        // The approval prompt has to show the whole rule, so rules stay short.
        if (task.length > MAX_TASK || match.length > 60 || from.length > 60 || cond.length > 120) {
            return "error: keep the task under $MAX_TASK characters, the words and --from under 60 and --if under 120"
        }
        // A run steered by a malicious message could otherwise make itself permanent, so only the user's own tasks may save rules.
        if (!Agent.interactive) return "error: rules can only be set up in a task the user started"
        val any = app.trim().equals("any", true)
        val q = "Save a rule? " + Wording.spoken(Rules.Rule(app.ifBlank { "?" }, if (any) "*" else "", match.trim(), task, from = from, cond = cond))
            .replaceFirstChar { it.uppercase() } + ": $task"
        val ask = Prefs.askFirst(this)
        if (ask) Agent.ask(this, q.replace(Regex("\\s+"), " "), 180, run).let { if (it != "approved") return "${AgentLoop.DECLINE} this rule ($it)" }
        val out = Rules.add(this, app, match, task, from, cond)
        if (!ask && !out.startsWith("error")) Rules.load(this).lastOrNull()?.let { Rules.savedRule(this, it) }
        return out
    }

    // A ringing phone holds the run's actions until it stops, so the run never answers or declines it, unless the user
    // approved a call. Never called holding the nodes lock: the screen must stay readable meanwhile.
    private fun ringHold(): String? {
        if (!ringing()) return null
        val id = Agent.logId
        Agent.note("waiting: the phone is ringing")
        val until = SystemClock.elapsedRealtime() + RING_HOLD_MS
        while (ringing() && !Agent.halted() && Agent.logId == id && SystemClock.elapsedRealtime() < until) Thread.sleep(POLL_MS)
        Log.i("mitten", "ring hold over after ${RING_HOLD_MS - (until - SystemClock.elapsedRealtime())} ms: line ${line()}, running ${Agent.running}, approved ${Agent.callApproved()}")
        return when {
            Agent.halted() -> STOPPED
            !Agent.running || Agent.logId != id -> ENDED
            ringing() -> RINGING
            else -> null
        }
    }

    private fun ringing() = Agent.running && !Agent.callApproved() &&
        (line() == Line.RINGING || SystemClock.elapsedRealtime() - ringSeenAt < RING_QUIET_MS)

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
            "/screen" -> screen().let {
                // Android leaves the app under the sheet out of the windows a service can read, so the sheet steps aside as it does for an action.
                if (blockedScreen != Gate.OFF_LIMITS || Agent.sheet == null || !Agent.running || Agent.waiting) it
                else {
                    moveSheet()
                    // The sheet's exit animation keeps its window listed for a moment.
                    val until = SystemClock.elapsedRealtime() + SHEET_GONE_MS
                    var out = screen()
                    while (blockedScreen == Gate.OFF_LIMITS && SystemClock.elapsedRealtime() < until && !Agent.halted()) {
                        Thread.sleep(POLL_MS)
                        out = screen()
                    }
                    if (Agent.halted()) STOPPED else out
                }
            }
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
        callGuard(nodes[id - 1])?.let { return it }
        var t: AccessibilityNodeInfo? = nodes[id - 1]
        while (t != null) {
            if (t.isLongClickable) {
                injected()
                if (t.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return "long-pressed [$id]"
            }
            t = t.parent
        }
        val r = bounds[id - 1]
        return gestureHold(r.centerX(), r.centerY(), "long-pressed [$id]", guarded = true)
    }

    private fun gestureHold(x: Int, y: Int, done: String, guarded: Boolean = false): String {
        if (x < 0 || y < 0) return "error: long press failed"
        if (!guarded) callGuard(nodeAt(x, y))?.let { return it }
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
        var root = topApp() ?: rootInActiveWindow ?: return (if (hiddenApp()) hiddenScreen() else "screen unavailable (no active window)").also { shown = it }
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
        callGuard(nodes[id - 1])?.let { return it }
        var t: AccessibilityNodeInfo? = nodes[id - 1]
        while (t != null) {
            if (t.isClickable) {
                injected()
                if (t.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "tapped [$id]"
                break
            }
            t = t.parent
        }
        val r = bounds[id - 1]
        return gestureTap(r.centerX(), r.centerY(), "tapped [$id]", guarded = true)
    }

    private fun gestureTap(x: Int, y: Int, done: String, guarded: Boolean = false): String {
        if (x < 0 || y < 0) return "error: tap failed"
        if (!guarded) callGuard(nodeAt(x, y))?.let { return it }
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

    // The deepest element under a point in the topmost window there, which is what a tap at that point lands on.
    private fun nodeAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val r = Rect()
        val ws = windows.filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.sortedByDescending { it.layer }
        var n = ws.firstOrNull { it.getBoundsInScreen(r); r.contains(x, y) }?.root ?: rootInActiveWindow ?: return null
        while (true) {
            val child = (0 until n.childCount).mapNotNull { n.getChild(it) }
                .lastOrNull { c -> c.isVisibleToUser && Rect().also { c.getBoundsInScreen(it) }.contains(x, y) } ?: return n
            n = child
        }
    }

    // A call can't be taken back, and a dialler or a chat app's call button starts one without any intent the gate would see.
    // So a tap that would start or answer a call needs the user's yes to `phone ask call "…"`, which it uses up, and a run the
    // user didn't start can't touch the phone app or a call screen at all without one. Hanging up is always allowed.
    private fun callGuard(n: AccessibilityNodeInfo?): String? =
        callRule(n)?.also { Log.i("mitten", "refused a tap in ${n?.packageName}: " + if (it == NO_CALL_APP) "phone app in an unattended run" else "it would start a call") }

    private fun callRule(n: AccessibilityNodeInfo?): String? {
        if (n == null || !Agent.running) return null
        val pkg = n.packageName?.toString()
        val apps = callApps()
        // The shade's incoming-call buttons say just "Accept" on some phones.
        val phone = pkg in apps || pkg in IN_CALL_UI || pkg == "com.android.systemui"
        when (callButton(n, phone || pkg in chatApps(), phone)) {
            false -> return null
            true -> {
                if (!Agent.callApproved()) return if (oldPhone.get() == true) OLD_CALL_PHONE else NO_CALL_TAP
                Agent.useCall()
                return null
            }
            null -> {}
        }
        // The SIM picker that follows an approved tap is part of placing that call.
        if (!Agent.interactive && pkg in apps && !Agent.callExpected() && !callLive) return NO_CALL_APP
        return null
    }

    // false for a button that ends a call, true for one that starts or answers one, null for anything else.
    private fun callButton(n: AccessibilityNodeInfo, chat: Boolean, phone: Boolean): Boolean? {
        // What gets clicked is the nearest clickable ancestor, and a button's name often sits on its icon, a child.
        var t: AccessibilityNodeInfo? = n
        var clicked: AccessibilityNodeInfo = n
        repeat(6) {
            val node = t ?: return@repeat
            val text = node.text?.toString()
            val desc = node.contentDescription?.toString()
            if (Gate.endsCall(text, desc, node.viewIdResourceName)) return false
            if (Gate.startsCall(text, desc, node.viewIdResourceName, chat, phone)) return true
            if (node.isClickable) {
                clicked = node
                t = null
            } else t = node.parent
        }
        val inside = ArrayList<String>()
        collect(clicked, inside, 0)
        if (inside.any { Gate.endsCall(it, null) }) return false
        return if (inside.any { Gate.startsCall(it, null, null, chat, phone) }) true else null
    }

    // A swipe starts on an element like a tap does, and on some phones a sideways swipe on a contact or a chat calls it.
    private fun swipeRule(n: AccessibilityNodeInfo?, sideways: Boolean): String? {
        if (n == null || !Agent.running || Agent.callApproved()) return null
        val pkg = n.packageName?.toString()
        val apps = callApps()
        if (!Agent.interactive && pkg in apps && !callLive) return NO_CALL_APP
        if (sideways && (pkg in apps || pkg in chatApps())) return NO_CALL_SWIPE
        return null
    }

    private fun callApps(): Set<String> {
        val dial = Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:1"))
        return CALL_APPS + listOfNotNull(
            runCatching { getSystemService(android.telecom.TelecomManager::class.java).defaultDialerPackage }.getOrNull(),
            packageManager.resolveActivity(dial, 0)?.activityInfo?.packageName,
        )
    }

    private fun chatApps(): Set<String> = CHAT_APPS + listOfNotNull(runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(this) }.getOrNull())

    private fun gesture(path: Path, x: Float, y: Float, durationMs: Long, done: String, failed: String): String {
        blockedAt(x, y)?.let { return it }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build()
        injected()
        val ok = dispatchGesture(g, null, null)
        Thread.sleep(durationMs + 100)
        injected()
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
        swipeRule(nodeAt(x0.toInt(), y0.toInt()), dir == "left" || dir == "right")?.let {
            Log.i("mitten", "refused a swipe: ${it.substringBefore(';')}")
            return it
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
        injected()
        return if (performGlobalAction(action)) "pressed $k" else "error: $k failed"
    }

    // The service-wide focus also finds a field in a dialog or popup that is not the active window.
    private fun focusedInput(): AccessibilityNodeInfo? =
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

    // Enter, search, send and done all run the field's own keyboard action, whichever the app gave it.
    private fun imeAction(k: String): String {
        val n = focusedInput() ?: return "error: no text field has focus; tap the field or type into it first"
        blocked(n)?.let { return it }
        callGuard(n)?.let { return it }
        injected()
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
        injected()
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
                // The hold happens before the batch takes the nodes lock; a ring that starts mid-batch ends it here.
                val r = guard() ?: (if (ringing()) RINGING else null) ?: run {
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
