package com.askmitten.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.FrameLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.hypot

// Mitten's face on the screen's edge while he works in other apps: one window per run, hidden by making it invisible and untouchable.
class WorkingTab(private val svc: MittenService) {
    private enum class State { WORKING, POINTING, ASKING, SENDING, DONE, SORRY, STOPPED, GLANCE }

    companion object {
        private const val TICK_MS = 250L
        // A task that never touches the screen and ends within this never shows the tab.
        private const val QUIET_MS = 2_000L
        private const val DONE_MS = 4_000
        private const val SORRY_MS = 8_000
        private const val STOPPED_MS = 2_000
        private const val GLANCE_MS = 2_000
        // An untouchable flag this old has reached input; a newer one waits for its frame to commit, then one more vsync.
        private const val SETTLE_MS = 150L
        private const val FRAME_MS = 20L
        private const val WAIT_MS = 300L
        private const val SIDE = "tab_side"
        private const val HEIGHT = "tab_height"
        // Within a right thumb's reach.
        private const val DEFAULT_HEIGHT = 0.65f
        private val PEACH_LINE = Look.Tone("#FFB199", "#6B3A28")

        @Volatile
        private var current: WorkingTab? = null

        // Mitten's screens started in this process, counted from its start, so a service that reconnects sees them too.
        @Volatile
        private var started = 0

        val screens = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { started++; poke() }
            override fun onActivityStopped(a: Activity) { started = (started - 1).coerceAtLeast(0); poke() }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        }

        fun poke() {
            current?.let { it.main.post { it.update() } } ?: android.util.Log.i("mitten", "tab: none to update; the service isn't connected")
        }

        // Whether words at the edge would be seen now.
        fun seen() = current?.dark() == false

        // The end of run id in a few words: Mitten's face pulls them out from the edge, and they slide away on their own.
        fun glance(id: String?, words: String) {
            current?.let { it.main.post { it.pull(id, words) } }
        }

        // dispatchGesture lands on the topmost touchable window, so the tab takes no touches while Mitten's own gesture is in flight.
        fun <T> aside(area: RectF, gesture: () -> T): T {
            val t = current ?: return gesture()
            t.touchedAt = SystemClock.uptimeMillis()
            t.inFlight.incrementAndGet()
            try {
                val ready = CountDownLatch(1)
                t.main.post { t.clear(area) { ready.countDown() } }
                ready.await(WAIT_MS, TimeUnit.MILLISECONDS)
                return gesture()
            } finally {
                t.inFlight.decrementAndGet()
                t.main.post { t.show() }
            }
        }

        // From here to home() all is for the main thread.
        private var pointed: List<Rect>? = null

        // His ring, and him with his words, which the tab would cover and whose taps it would take: none while they hide, null once
        // he points no more. Until then a tap on the tab stops him.
        fun point(rs: List<Rect>?) {
            val turns = (rs == null) != (pointed == null)
            pointed = rs
            current?.run { if (turns) update() else if (lent) dodge() }
        }

        // True while Mitten is out of his tab, which keeps his place.
        var lent = false
            private set

        // It changes no more than it has to, as a flight waits for it; the rest follows with the next look.
        fun lend(on: Boolean) {
            lent = on
            current?.run {
                tab?.swap()
                if (on) dodge()
            }
        }

        // He flies for ms, and a second window to draw or the window list to read would cost him frames.
        fun rest(ms: Long) {
            current?.run {
                tab?.pebble?.pause()
                main.removeCallbacks(tick)
                main.postDelayed(tick, ms + TICK_MS)
            }
        }

        fun at(): Rect? = current?.run { tab?.takeIf { it.visibility == View.VISIBLE }?.let { t -> lp?.let { Rect(it.x, it.y, it.x + t.w, it.y + t.h) } } }

        fun home(): Place? = current?.home()

        // The tab is drawn into a screenshot like any window, so it is hidden, and the frame without it shown, before one is taken.
        fun <T> unseen(shot: () -> T): T {
            val t = current ?: return shot()
            t.shooting.incrementAndGet()
            try {
                val ready = CountDownLatch(1)
                t.main.post { t.vanish { ready.countDown() } }
                ready.await(WAIT_MS, TimeUnit.MILLISECONDS)
                return shot()
            } finally {
                t.shooting.decrementAndGet()
                t.main.post { t.show() }
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val inFlight = AtomicInteger()
    private val shooting = AtomicInteger()

    @Volatile
    private var touchedAt = 0L

    private var untouchableAt = 0L
    private var imeBounds: Rect? = null
    private var imeTop: Int? = null
    private var said: State? = null

    // It gave way to what is pointed at, so it isn't where the user put it.
    private var astray = false

    private var run: String? = null
    private var startedAt = 0L
    private var endAt = 0L
    private var glanced: String? = null
    private var state = State.WORKING
    private var sendingFrom = 0L
    private var tab: Tab? = null
    private var lp: WindowManager.LayoutParams? = null
    private val tick = Runnable { update() }

    fun start() {
        current = this
        lent = false
        pointed = null
        main.post { update() }
    }

    fun end() {
        if (current === this) current = null
        main.removeCallbacks(tick)
        close()
    }

    private fun update() {
        main.removeCallbacks(tick)
        if (current !== this) return
        // The words get their time even when the next run has already begun.
        if (state == State.GLANCE) return hold()
        if (!Prefs.showTab(svc)) {
            close()
            run = null
            return
        }
        val now = SystemClock.uptimeMillis()
        // An answer is pointed at for a while after its run is over.
        if (Agent.running || pointed != null) {
            val id = Agent.logId
            if (id != run) {
                close()
                run = id
                startedAt = now
                endAt = 0L
            }
            val next = when {
                Agent.sending != null -> State.SENDING
                Agent.waiting || Agent.paused -> State.ASKING
                pointed != null -> State.POINTING
                else -> State.WORKING
            }
            if (next == State.SENDING && state != State.SENDING) sendingFrom = now
            state = next
            if (tab == null && (now - startedAt >= QUIET_MS || touchedAt >= startedAt || pointed != null)) open()
        } else {
            if (run == null) return
            if (tab == null) {
                run = null
                return
            }
            if (endAt == 0L) {
                // done() clears running a moment before it sets the outcome.
                val out = Agent.outcome
                if (out == null) {
                    main.postDelayed(tick, TICK_MS)
                    return
                }
                state = when (out) {
                    RunOutcome.DONE -> State.DONE
                    RunOutcome.STOPPED -> State.STOPPED
                    else -> State.SORRY
                }
                endAt = now + linger(state)
                android.util.Log.i("mitten", "tab: run ended ${state.name.lowercase()}, lingers ${endAt - now} ms")
            }
            if (now >= endAt) {
                close()
                run = null
                return
            }
        }
        show()
        main.postDelayed(tick, TICK_MS)
    }

    private fun linger(s: State): Long {
        val ms = when (s) {
            State.DONE -> DONE_MS
            State.SORRY -> SORRY_MS
            State.GLANCE -> GLANCE_MS
            else -> STOPPED_MS
        }
        // Android's "time to take action" setting stretches it.
        return svc.getSystemService(AccessibilityManager::class.java).getRecommendedTimeoutMillis(ms, AccessibilityManager.FLAG_CONTENT_ICONS or AccessibilityManager.FLAG_CONTENT_TEXT).toLong()
    }

    private fun pull(id: String?, words: String) {
        val old = tab
        val from = old?.let { it.w - abs(it.translationX) } ?: 0f
        open(words)
        val t = tab?.takeIf { it !== old } ?: return
        glanced = id
        state = State.GLANCE
        endAt = Long.MAX_VALUE
        t.away(from)
        // The face hops only once its view is attached, over a second late when the sheet's leaving turns the screen, and the words' time starts then.
        t.post {
            endAt = SystemClock.uptimeMillis() + Motion.slow + linger(State.GLANCE)
            show()
            t.animate().translationX(0f).setDuration(Motion.slow).setInterpolator(Motion.ease())
            t.announceForAccessibility(words)
            android.util.Log.i("mitten", "tab: the glance shows")
            // By now the new window covers the old one.
            main.postDelayed({ old?.let(::remove) }, SETTLE_MS)
        }
        main.postDelayed(tick, TICK_MS)
    }

    private fun hold() {
        val t = tab ?: return gone()
        val left = endAt - SystemClock.uptimeMillis()
        show()
        if (left > 0) main.postDelayed(tick, minOf(TICK_MS, left))
        else if (!t.leaving) {
            t.leaving = true
            t.animate().translationX(t.off(0f)).setDuration(Motion.leave(Motion.slow)).setInterpolator(Motion.ease()).withEndAction { if (tab === t) gone() }
        }
    }

    private fun gone() {
        close()
        state = State.WORKING
        run = null
        update()
    }

    private fun dark(): Boolean {
        val lock = svc.getSystemService(android.app.KeyguardManager::class.java)
        val power = svc.getSystemService(android.os.PowerManager::class.java)
        return lock.isKeyguardLocked || !power.isInteractive
    }

    // Mitten's own pages show how a run goes, but not a glance.
    private fun covered() = started > 0 && state != State.GLANCE || AskActivity.open() || dark()

    private fun prefs() = svc.getSharedPreferences("mitten", Context.MODE_PRIVATE)

    private fun open(words: String? = null) {
        val t = Tab(svc, words)
        val p = WindowManager.LayoutParams(
            0, 0, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        p.gravity = Gravity.TOP or Gravity.LEFT
        p.title = "mitten tab"
        t.visibility = View.INVISIBLE
        place(t, p)
        val added = runCatching { wm.addView(t, p) }
        android.util.Log.i("mitten", "tab: added ${SystemClock.uptimeMillis() - startedAt} ms into the run" + (added.exceptionOrNull()?.let { ", failed: $it" } ?: ""))
        if (added.isFailure) return
        tab = t
        lp = p
        untouchableAt = SystemClock.uptimeMillis()
    }

    private fun close() {
        tab?.let(::remove)
        tab = null
        lp = null
        said = null
    }

    private fun remove(t: Tab) {
        runCatching { wm.removeViewImmediate(t) }
        android.util.Log.i("mitten", "tab: removed")
    }

    // Calls go once a gesture over area can no longer land on the tab: at once when the tab is clear of it.
    private fun clear(area: RectF, go: () -> Unit) {
        val t = tab
        val p = lp
        val pad = Look.dp(svc, 4f).toFloat()
        if (t == null || p == null || !RectF(p.x - pad, p.y - pad, p.x + t.w + pad, p.y + t.h + pad).intersects(area.left, area.top, area.right + 1f, area.bottom + 1f)) return go()
        show()
        val waited = SystemClock.uptimeMillis() - untouchableAt
        if (waited >= SETTLE_MS) return go()
        var done = false
        val once = Runnable { if (!done) { done = true; go() } }
        main.postDelayed(once, SETTLE_MS - waited)
        if (t.isShown) {
            t.viewTreeObserver.registerFrameCommitCallback { main.postDelayed(once, FRAME_MS) }
            t.invalidate()
        }
    }

    private fun vanish(go: () -> Unit) {
        val t = tab
        if (t == null || !t.isShown) return go()
        var done = false
        val once = Runnable { if (!done) { done = true; go() } }
        // A window whose root turns invisible may commit no frame at all.
        main.postDelayed(once, SETTLE_MS)
        t.viewTreeObserver.registerFrameCommitCallback { main.postDelayed(once, FRAME_MS) }
        show()
        t.invalidate()
    }

    private fun screen() = DisplayMetrics().also {
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(it)
    }

    // Where the window's corner may go: inside the system bars and cutouts, and above an open keyboard when keys is set.
    private fun room(s: DisplayMetrics, t: Tab, keys: Boolean): Rect {
        val ws = runCatching { svc.windows }.getOrNull().orEmpty()
        val i = if (android.os.Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                .let { Rect(it.left, it.top, it.right, it.bottom) }
        } else bars(s, ws, t)
        val floor = minOf(s.heightPixels - i.bottom, (if (keys) keyboard(ws) else null) ?: Int.MAX_VALUE) - t.h
        return Rect(i.left, i.top, maxOf(i.left, s.widthPixels - i.right - t.w), maxOf(i.top, floor))
    }

    // Before Android 11 an overlay's own insets can miss the bars (the Oppo reports its 40 px cutout, not its 56 px status bar), so the bars' windows decide.
    private fun bars(s: DisplayMetrics, ws: List<AccessibilityWindowInfo>, t: Tab): Rect {
        @Suppress("DEPRECATION")
        val i = t.rootWindowInsets?.let { w ->
            val c = w.displayCutout
            Rect(maxOf(w.stableInsetLeft, c?.safeInsetLeft ?: 0), maxOf(w.stableInsetTop, c?.safeInsetTop ?: 0),
                maxOf(w.stableInsetRight, c?.safeInsetRight ?: 0), maxOf(w.stableInsetBottom, c?.safeInsetBottom ?: 0))
        } ?: Rect(0, Look.dp(svc, 24f), 0, 0)
        // Gesture navigation's handle has no window a service can see, so the bottom keeps at least its usual height clear.
        i.bottom = maxOf(i.bottom, Look.dp(svc, 24f))
        val b = Rect()
        for (w in ws) {
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            w.getBoundsInScreen(b)
            val wide = b.width() >= s.widthPixels / 2
            val tall = b.height() >= s.heightPixels / 2
            when {
                wide && tall -> {}
                wide && b.top <= 0 -> i.top = maxOf(i.top, b.bottom)
                wide && b.bottom >= s.heightPixels -> i.bottom = maxOf(i.bottom, s.heightPixels - b.top)
                tall && b.left <= 0 -> i.left = maxOf(i.left, b.right)
                tall && b.right >= s.widthPixels -> i.right = maxOf(i.right, s.widthPixels - b.left)
            }
        }
        return i
    }

    // The keys' top, read again only when the keyboard's window moves.
    private fun keyboard(ws: List<AccessibilityWindowInfo>): Int? {
        val r = Rect()
        val w = ws.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.also { it.getBoundsInScreen(r) }
        if (w == null) {
            imeBounds = null
            imeTop = null
            return null
        }
        if (r != imeBounds) {
            imeBounds = r
            imeTop = runCatching { svc.keyboardTop()?.first }.getOrNull() ?: r.top
        }
        return imeTop
    }

    // The user's last side and height (its middle, as a share of the screen's), clamped to this screen; a keyboard's push isn't saved.
    private fun spot(t: Tab): Pair<Int, Int> {
        val s = screen()
        t.right = prefs().getString(SIDE, "right") == "right"
        val y = (prefs().getFloat(HEIGHT, DEFAULT_HEIGHT) * s.heightPixels - t.h / 2f).toInt()
        val r = room(s, t, keys = true)
        val x = if (t.right) r.right else r.left
        val own = y.coerceIn(r.top, r.bottom)
        return x to aside(t, x, own, r).also { astray = it != own }
    }

    // Only when it has to, as moving a window costs a flight a frame.
    private fun dodge() {
        val at = at() ?: return
        if (astray || pointed.orEmpty().any { Rect.intersects(it, at) }) show()
    }

    // Up or down the edge past what a highlight points at and says, by the shorter way: a tap on the tab is how the user stops it.
    private fun aside(t: Tab, x: Int, y: Int, room: Rect): Int {
        val rs = pointed.orEmpty()
        fun free(at: Int) = rs.none { it.intersects(x, at, x + t.w, at + t.h) }
        if (free(y)) return y
        return rs.flatMap { listOf(it.top - t.h, it.bottom) }.filter { it in room.top..room.bottom && free(it) }.minByOrNull { kotlin.math.abs(it - y) } ?: y
    }

    private fun place(t: Tab, p: WindowManager.LayoutParams) {
        t.right = prefs().getString(SIDE, "right") == "right"
        t.size(Look.dp(svc, if (svc.resources.configuration.fontScale >= 1.3f) 56f else 48f), Look.dp(svc, 4f))
        p.width = t.w
        p.height = t.h
        val (x, y) = spot(t)
        p.x = x
        p.y = y
    }

    // His face in the tab, or with no tab a tab's width past the edge it would be at.
    private fun home(): Place {
        val t = tab ?: Tab(svc, null)
        val p = lp ?: WindowManager.LayoutParams().also { place(t, it) }
        val past = if (tab != null) 0 else if (t.right) t.w else -t.w
        return Place(p.x + past + t.mid, p.y + t.h / 2f, t.pebble.layoutParams.width / Outline.GRID)
    }

    private fun drag(x: Int, y: Int) {
        val t = tab ?: return
        val p = lp ?: return
        val s = screen()
        val r = room(s, t, keys = true)
        p.x = x.coerceIn(r.left, r.right)
        p.y = y.coerceIn(r.top, r.bottom)
        runCatching { wm.updateViewLayout(t, p) }
    }

    private fun drop() {
        val t = tab ?: return
        val p = lp ?: return
        val s = screen()
        prefs().edit()
            .putString(SIDE, if (p.x + t.w / 2 > s.widthPixels / 2) "right" else "left")
            .putFloat(HEIGHT, ((p.y + t.h / 2f) / s.heightPixels).coerceIn(0f, 1f))
            .apply()
        place(t, p)
        t.invalidate()
        runCatching { wm.updateViewLayout(t, p) }
    }

    private fun show() {
        val t = tab ?: return
        val p = lp ?: return
        val off = covered() || shooting.get() > 0
        val right = t.right
        // While off it keeps its place, so no window list is read.
        val (x, y) = if (t.dragging || off) p.x to p.y else spot(t)
        val hidden = off || !t.dragging && pointed.orEmpty().any { it.intersects(x, y, x + t.w, y + t.h) }
        val take = !hidden && inFlight.get() == 0 && state != State.STOPPED
        val dark = Look.wanted(svc)
        t.render(state, dark, sendingFrom)
        t.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        val flags = if (take) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv() else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0 && !take) untouchableAt = SystemClock.uptimeMillis()
        if (flags != p.flags || x != p.x || y != p.y) {
            p.flags = flags
            p.x = x
            p.y = y
            if (right != t.right) place(t, p)
            runCatching { wm.updateViewLayout(t, p) }
        }
        if (BuildConfig.DEBUG && !hidden && said != state) logActions()
    }

    // Debug builds: what an accessibility service is offered on the tab, read back through the service.
    private fun logActions() {
        main.postDelayed({
            val node = runCatching { svc.windows.filter { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }.mapNotNull { it.root }.firstOrNull { it.packageName == svc.packageName && it.className == android.widget.Button::class.java.name } }.getOrNull() ?: return@postDelayed
            said = state
            android.util.Log.i("mitten", "tab: ${state.name.lowercase()} offers \"${node.contentDescription}\" " + node.actionList.filter { it.label != null }.joinToString { "${it.label} (${it.id})" })
        }, FRAME_MS * 5)
    }

    private fun tapped(shown: State) {
        // The step itself is on the screen, so the sheet would only cover it: one tap here is the way out.
        if (shown == State.POINTING) return Agent.stop(svc, seen = true)
        if (shown == State.STOPPED) return
        val run = glanced?.takeIf { shown == State.GLANCE }
        runCatching { svc.startActivity(run?.let { MittenActivity.openRun(svc, it) } ?: Intent(svc, AskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        if (run != null) {
            endAt = 0L
            update()
        }
    }

    private inner class Tab(ctx: Context, words: String?) : FrameLayout(ctx) {
        val pebble = PebbleView(ctx)
        private val cross = Cross(ctx)
        val label = words?.let {
            TextView(ctx).apply {
                text = it
                gravity = Gravity.CENTER_VERTICAL
                compoundDrawablePadding = Look.dp(ctx, Space.s4)
            }
        }
        var leaving = false
        var right = true
        var dragging = false
        var w = 0
        var h = 0
        private var s = 0
        private var m = 0
        private var shown = State.WORKING
        private var dark = false
        private var from = 0L
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val shape = RectF()
        private val arc = RectF()
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var fromX = 0
        private var fromY = 0
        private var stops = false

        init {
            setWillNotDraw(false)
            // After a typed key Android marks whatever could take focus, which would turn this window's whole square grey.
            defaultFocusHighlightEnabled = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            // A glance is announced as it shows instead: its window opens with the words already in it.
            accessibilityLiveRegion = if (label == null) ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
            isClickable = true
            addView(cross)
            addView(pebble)
            label?.let(::addView)
        }

        // The middle of his face across the window, which a glance's words widen.
        val mid get() = (if (right) m else w - m - s) + s / 2f

        // Where it sits with only v pixels of it out from the edge.
        fun off(v: Float) = (w - v) * if (right) 1 else -1

        fun away(v: Float) {
            translationX = off(v.coerceAtMost(w.toFloat()))
        }

        fun size(size: Int, margin: Int) {
            s = size
            m = margin
            w = size + margin
            h = size + 2 * margin
            label?.let {
                Look.type(it, Type.text16, Weight.strong)
                val tick = (it.textSize * 1.25f).toInt()
                it.setCompoundDrawables(context.getDrawable(R.drawable.ic_check)?.mutate()?.apply { setBounds(0, 0, tick, tick) }, null, null, null)
                // Whole words wrap rather than being cut: the number in them is what the user checks.
                it.maxWidth = screen().widthPixels * 2 / 3
                it.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                val gap = Look.dp(context, Space.s12)
                w += it.measuredWidth + gap
                h = maxOf(h, it.measuredHeight + gap + 2 * margin)
                it.layoutParams = LayoutParams(it.measuredWidth, it.measuredHeight, Gravity.CENTER_VERTICAL or Gravity.LEFT).apply { leftMargin = if (right) m + s else gap }
            }
            val face = size - Look.dp(context, 8f)
            pebble.layoutParams = LayoutParams(face, face, Gravity.CENTER_VERTICAL or Gravity.LEFT).apply {
                leftMargin = (if (right) m else w - m - s) + (s - face) / 2
            }
            cross.layoutParams = LayoutParams(pebble.layoutParams as LayoutParams)
        }

        fun render(state: State, dark: Boolean, from: Long) {
            val changed = state != shown || dark != this.dark || from != this.from
            shown = state
            this.dark = dark
            this.from = from
            pebble.mood = when (state) {
                State.WORKING -> PebbleView.Mood.WORKING
                State.ASKING -> PebbleView.Mood.ASKING
                State.DONE, State.GLANCE -> PebbleView.Mood.HAPPY
                State.SORRY -> PebbleView.Mood.SORRY
                State.POINTING, State.SENDING, State.STOPPED -> PebbleView.Mood.IDLE
            }
            pebble.orbit = tone("ink")
            cross.ink(tone("ink"))
            swap()
            label?.setTextColor(tone("ink"))
            label?.compoundDrawableTintList = android.content.res.ColorStateList.valueOf(tone("good"))
            // TalkBack says this each time he leaves, so it is news and not an order.
            contentDescription = when (state) {
                State.WORKING -> "mitten, on it."
                State.ASKING -> "mitten needs you."
                State.POINTING -> "mitten is pointing. tap here to stop."
                State.SENDING -> "sending to ${Agent.sending?.first.orEmpty()}."
                State.DONE -> "mitten, done."
                State.SORRY -> "mitten couldn't do it."
                State.STOPPED -> "mitten, stopped."
                State.GLANCE -> label?.text
            }
            if (changed) invalidate()
        }

        // He is over the × as it comes and as it goes, so it needs no fade, which would draw a second window through his start.
        fun swap() {
            pebble.visibility = if (lent) INVISIBLE else VISIBLE
            cross.visibility = if (lent) VISIBLE else INVISIBLE
        }

        private fun tone(name: String) = Look.TONES.getValue(name).let { if (dark) it.dark else it.light }

        override fun onDraw(c: Canvas) {
            val r = s / 2f
            val asking = shown == State.ASKING
            // Flat against the screen's edge: the shape runs past the window on that side.
            if (right) shape.set(m.toFloat(), m.toFloat(), (w + s).toFloat(), (h - m).toFloat())
            else shape.set(-s.toFloat(), m.toFloat(), (w - m).toFloat(), (h - m).toFloat())
            fill.color = if (asking) tone("peach") else tone("card")
            fill.setShadowLayer(m * 0.75f, 0f, m * 0.25f, 0x33000000)
            c.drawRoundRect(shape, r, r, fill)
            fill.clearShadowLayer()
            edge.strokeWidth = resources.displayMetrics.density
            edge.color = if (asking) PEACH_LINE.let { if (dark) it.dark else it.light } else tone("line")
            c.drawRoundRect(shape, r, r, edge)
        }

        override fun dispatchDraw(c: Canvas) {
            super.dispatchDraw(c)
            if (shown != State.SENDING) return
            val left = 1f - ((SystemClock.uptimeMillis() - from).toFloat() / NotifReply.CANCEL_MS).coerceIn(0f, 1f)
            val cx = mid
            val cy = m + s / 2f
            val rr = s / 2f - Look.dp(context, 3f)
            arc.set(cx - rr, cy - rr, cx + rr, cy + rr)
            ring.strokeWidth = Look.dp(context, 2.5f).toFloat()
            ring.color = tone("line")
            c.drawOval(arc, ring)
            ring.color = Look.accent
            c.drawArc(arc, -90f, 360f * left, false, ring)
            if (left > 0f) postInvalidateOnAnimation()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val p = lp ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    fromX = p.x
                    fromY = p.y
                    dragging = false
                    // An answer leaves as the finger comes down, and by the time it lifts the tab may be back to opening Mitten.
                    stops = shown == State.POINTING
                    isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (label == null && !dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) {
                        dragging = true
                        isPressed = false
                    }
                    if (dragging) drag(fromX + (e.rawX - downX).toInt(), fromY + (e.rawY - downY).toInt())
                }
                MotionEvent.ACTION_UP -> {
                    isPressed = false
                    if (dragging) {
                        dragging = false
                        drop()
                    } else if (stops) Agent.stop(svc, seen = true) else performClick()
                }
                MotionEvent.ACTION_CANCEL -> {
                    isPressed = false
                    if (dragging) {
                        dragging = false
                        drop()
                    }
                }
            }
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            tapped(shown)
            return true
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = android.widget.Button::class.java.name
            if (shown == State.STOPPED) {
                info.isClickable = false
                info.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
                return
            }
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, if (shown == State.POINTING) "stop" else "open"))
        }
    }
}
