package com.askmitten.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

// A box around the one thing the user is asked to tap, with a few words beside it, for as long as the run waits for them.
// answer: around what answers their question instead, so nothing is asked of them and it isn't peach.
class Highlight(private val svc: MittenService, private val say: String, private val answer: Boolean, private val touched: (Long) -> Unit, private val where: () -> Aimed?) {
    // menu: the bounds of the pop-up or dialog the target is in, if it is in one. keys: the top of a keyboard below the target.
    data class Aimed(val at: Rect, val menu: Rect?, val keys: Int? = null)

    // label: where the words go. from and to: the arrow's ends, when it has one.
    data class Spot(val label: Keys.Box, val from: Pair<Int, Int>? = null, val to: Pair<Int, Int>? = null)

    companion object {
        private const val STEADY_MS = 250L
        private const val MOVING_MS = 60L
        private const val QUIET_MS = 200L
        private const val GAP_MS = 150L
        private const val WAIT_MS = 300L

        // The middle of a run's last box, which its next one leaves from, so a few steps read as one pointer.
        private var last: Pair<String?, Pair<Float, Float>>? = null

        // Below the target, else above, else on the roomier side; null when w by h fits nowhere in room without covering it. The
        // arrow is for a target under `small` both ways, or one so near an edge that the words can't sit centred on it. With a menu
        // the words go outside it, beside it first: on it they would cover another item.
        fun place(target: Keys.Box, w: Int, h: Int, room: Keys.Box, near: Int, far: Int, small: Int, inset: Int, menu: Keys.Box? = null): Spot? {
            if (w > room.right - room.left || h > room.bottom - room.top) return null
            val cx = (target.left + target.right) / 2
            val cy = (target.top + target.bottom) / 2
            val tiny = target.right - target.left < small && target.bottom - target.top < small
            val x = (cx - w / 2).coerceIn(room.left, room.right - w)
            val y = (cy - h / 2).coerceIn(room.top, room.bottom - h)
            val off = menu ?: target
            val arrowUp = menu != null || tiny || abs(x + w / 2 - cx) > (target.right - target.left) / 2
            val arrowAside = menu != null || tiny || abs(y + h / 2 - cy) > (target.bottom - target.top) / 2
            val gap = if (arrowUp) far else near
            val aside = if (arrowAside) far else near
            val fromX = cx.coerceIn(x + inset, maxOf(x + inset, x + w - inset))
            val fromY = cy.coerceIn(y + inset, maxOf(y + inset, y + h - inset))
            val below = maxOf(off.bottom + gap, room.top)
            val above = minOf(off.top - gap, room.bottom) - h
            val after = maxOf(off.right + aside, room.left)
            val before = minOf(off.left - aside, room.right) - w
            fun spot(l: Int, t: Int, arrow: Boolean, from: Pair<Int, Int>, to: Pair<Int, Int>) =
                Keys.Box(l, t, l + w, t + h).let { if (arrow) Spot(it, from, to) else Spot(it) }
            val upright = when {
                below + h <= room.bottom -> spot(x, below, arrowUp, fromX to below, cx to target.bottom)
                above >= room.top -> spot(x, above, arrowUp, fromX to above + h, cx to target.top)
                else -> null
            }
            if (menu == null && upright != null) return upright
            return when {
                after + w <= room.right && (before < room.left || room.right - off.right >= off.left - room.left) ->
                    spot(after, y, arrowAside, after to fromY, target.right to cy)
                before >= room.left -> spot(before, y, arrowAside, before + w to fromY, target.left to cy)
                else -> upright
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val bell = Semaphore(0)
    private val view = Sheet(svc)

    // Takes the touches on the words, which the sheet lets through and the app would take for whatever it has under them. It is
    // added last, so it lies over the sheet, which then hears nothing of them either.
    private val shield = object : View(svc) {
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) if (answer) touched(e.eventTime) else view.replay()
            return true
        }
    }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

    // Without SPLIT_TOUCH a thumb resting on the words would take every other finger's touch too.
    private val over = params("mitten highlight words", 1, WindowManager.LayoutParams.FLAG_SPLIT_TOUCH).apply { gravity = Gravity.TOP or Gravity.LEFT }

    @Volatile
    private var on = true

    @Volatile
    private var movedAt = 0L

    fun start() {
        main.post {
            if (!on) return@post
            WorkingTab.point(emptyList())
            val p = params("mitten highlight", WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)
            runCatching {
                wm.addView(view, p)
                wm.addView(shield, over)
            }.onFailure { android.util.Log.w("mitten", "highlight: not added: $it") }
        }
        // Shown only where two looks in a row agree, so it is gone while its target moves.
        thread(name = "mitten-highlight", isDaemon = true) {
            var last: Aimed? = null
            while (on) {
                val from = SystemClock.uptimeMillis()
                // Each look asks the app's main thread, which is busy drawing while it scrolls.
                val wait = movedAt + QUIET_MS - from
                if (wait > 0) {
                    Thread.sleep(wait)
                    continue
                }
                val now = runCatching { where() }.getOrNull()
                val at = now.takeIf { it == last && movedAt < from }
                main.post { view.aim(at) }
                // A slow look means a busy app, so it gets at least as long to itself.
                Thread.sleep(maxOf(SystemClock.uptimeMillis() - from, if (now == last || now == null) GAP_MS else MOVING_MS))
                if (now == last && bell.tryAcquire(STEADY_MS - GAP_MS, TimeUnit.MILLISECONDS)) bell.drainPermits()
                last = now
            }
        }
    }

    // Android 12+ blocks touches that pass through another app's overlay unless it is a trusted type, which an accessibility
    // overlay is; as any other type the sheet would stop the tap it asks for.
    private fun params(name: String, size: Int, flags: Int) = WindowManager.LayoutParams(
        size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or flags,
        PixelFormat.TRANSLUCENT,
    ).apply {
        title = name
        if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (android.os.Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
    }

    // Puts the shield where the words were last drawn, and lets every touch through while there are none.
    private fun cover() {
        if (!on) return
        val r = view.words
        val off = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (r == null) over.flags or off else over.flags and off.inv()
        if (flags == over.flags && (r == null || r == Rect(over.x, over.y, over.x + over.width, over.y + over.height))) return
        over.flags = flags
        if (r != null) {
            over.x = r.left
            over.y = r.top
            over.width = r.width()
            over.height = r.height()
        }
        runCatching { wm.updateViewLayout(shield, over) }
    }

    // Something on the screen changed, so it looks again now rather than at the next tick.
    fun look() = bell.release()

    // Its target is moving: gone at once, and back once it has been still for a moment.
    fun moving() {
        movedAt = SystemClock.uptimeMillis()
        main.post { view.aim(null) }
    }

    // Returns once nothing of it takes a touch; what is still drawn leaves on its own, so the run never waits for it.
    // ticked: they did the step, so the box closes into a tick where it was.
    fun end(ticked: Boolean = false) {
        if (!on) return
        on = false
        val gone = CountDownLatch(1)
        val off = Runnable {
            WorkingTab.point(null)
            drop(shield)
            view.leave(ticked)
            gone.countDown()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) off.run()
        else {
            main.post(off)
            gone.await(WAIT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun drop(v: View) {
        if (v.isAttachedToWindow || v.parent != null) runCatching { wm.removeViewImmediate(v) }
    }

    private fun dp(v: Float) = Look.dp(svc, v)

    private fun tone(name: String) = Look.TONES.getValue(name).let { if (Look.wanted(svc)) it.dark else it.light }

    private fun line() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    // A pale edge under the line keeps it visible on any app's colours.
    private fun twice(c: Canvas, line: Paint, draw: Canvas.() -> Unit) {
        line.strokeWidth = dp(6f).toFloat()
        line.color = Look.white
        c.draw()
        line.strokeWidth = dp(3f).toFloat()
        line.color = Look.accent
        c.draw()
    }

    private inner class Sheet(ctx: Context) : ViewGroup(ctx) {
        private var target: Aimed? = null
        private val ring = Ring(ctx)
        private val bubble = Bubble(ctx)

        // Where the box is drawn in this window, kept while it hides so a tick can still land there.
        private var box: RectF? = null
        private var arrived = false

        // Where on the screen the words are drawn, if they are.
        var words: Rect? = null
            private set
        private var hiddenAt = 0L
        private val at = IntArray(2)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            for (v in listOf(ring, bubble)) {
                v.alpha = 0f
                addView(v)
            }
        }

        fun aim(a: Aimed?) {
            if (a == target || !on) return
            target = a
            if (a == null) hiddenAt = SystemClock.uptimeMillis()
            val r = a?.at
            android.util.Log.i("mitten", if (r == null) "highlight: hidden" else "highlight: at ${r.toShortString()}")
            put()
        }

        // Android tells it only that a touch began somewhere below, never where, and can say so after what it tapped is gone.
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && (target != null || e.eventTime < hiddenAt)) touched(e.eventTime)
            return false
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) = put()

        override fun onConfigurationChanged(c: android.content.res.Configuration) = put()

        private fun room(keys: Int?): Keys.Box {
            val i = if (android.os.Build.VERSION.SDK_INT >= 30) {
                wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    .let { Rect(it.left, it.top, it.right, it.bottom) }
            } else {
                @Suppress("DEPRECATION")
                rootWindowInsets?.let { Rect(it.stableInsetLeft, it.stableInsetTop, it.stableInsetRight, it.stableInsetBottom) } ?: Rect()
            }
            val m = dp(Space.s8)
            // The Oppo reports smaller bars than it draws, so the top and bottom keep at least a bar's usual height clear.
            val bar = dp(Space.s24)
            return Keys.Box(i.left + m, maxOf(i.top, bar) + m, width - i.right - m, minOf(height - maxOf(i.bottom, bar), keys ?: height) - m)
        }

        // Boxes the target and sets the words beside it, at once: only the first time does the box travel there.
        private fun put() {
            words = null
            val (r, menu, keys) = target ?: run {
                ring.hide()
                bubble.hide()
                if (on) WorkingTab.point(emptyList())
                cover()
                return
            }
            if (!on || width == 0) return
            // The window may not start at the screen's corner, and the target's bounds are the screen's.
            getLocationOnScreen(at)
            val stroke = dp(3f)
            val out = stroke + dp(2f)
            val b = Keys.Box(
                maxOf(r.left - at[0] - out, stroke), maxOf(r.top - at[1] - out, stroke),
                minOf(r.right - at[0] + out, width - stroke), minOf(r.bottom - at[1] + out, height - stroke),
            )
            val to = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
            box = to
            val room = room(keys?.minus(at[1]))
            val padX = dp(Space.s16)
            val padY = dp(Space.s12)
            val text = bubble.wrapped((minOf(room.right - room.left, dp(340f)) - 2 * padX).coerceAtLeast(1))
            fun placed(m: Keys.Box?) = place(b, text.width + 2 * padX, text.height + 2 * padY, room, dp(Space.s12), dp(40f), dp(72f), dp(20f), m)
            val outer = menu?.let { Keys.Box(minOf(it.left - at[0], b.left), minOf(it.top - at[1], b.top), maxOf(it.right - at[0], b.right), maxOf(it.bottom - at[1], b.bottom)) }
            val spot = outer?.let { placed(it) } ?: placed(null)
            val said = spot?.label?.let { Rect(it.left + at[0], it.top + at[1], it.right + at[0], it.bottom + at[1]) }
            words = said
            WorkingTab.point(listOfNotNull(r, said))
            cover()
            if (spot != null) bubble.set(text, spot, b)
            if (arrived) {
                ring.set(to)
                if (spot != null) bubble.show(0L, Motion.fast)
            } else {
                arrived = true
                ring.fly(from() ?: around(to.centerX(), to.centerY()), to)
                if (spot != null) bubble.show(Motion.fast, Motion.base)
            }
        }

        private fun around(x: Float, y: Float) = (dp(Size.round) / 2f).let { RectF(x - it, y - it, x + it, y + it) }

        // Out of the run's last box, else out of Mitten's face.
        private fun from(): RectF? {
            val (x, y) = last?.takeIf { it.first == Agent.logId }?.second ?: WorkingTab.face() ?: return null
            return around(x - at[0], y - at[1])
        }

        // They tapped the words, so the box leaves from under their finger and shows them where to tap instead.
        fun replay() {
            val w = words ?: return
            if (on) box?.let { ring.fly(around(w.exactCenterX() - at[0], w.exactCenterY() - at[1]), it) }
        }

        fun leave(ticked: Boolean) {
            val b = box ?: return drop(this)
            last = Agent.logId to (b.centerX() + at[0] to b.centerY() + at[1])
            bubble.animate().alpha(0f).setStartDelay(0L).setDuration(Motion.fast).start()
            if (ticked) ring.tick(b)
            // A timer, since with animations off the tick would otherwise be gone before it is seen.
            main.postDelayed({
                ring.animate().alpha(0f).setStartDelay(0L).setDuration(Motion.fast).start()
                main.postDelayed({ drop(this) }, Motion.fast)
            }, if (ticked) Motion.fast + Motion.base else 0L)
        }
    }

    // Travels as a small circle that opens into the box, and closes into the tick. It is laid out just around what it draws, so a
    // frame redraws one outline and never the whole screen; scaling it instead would stretch the line.
    private inner class Ring(ctx: Context) : View(ctx) {
        private val now = RectF()
        private var round = 0f
        private var good = 0f
        private var move: ValueAnimator? = null
        private val line = line()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val mark = Path()

        fun hide() {
            move?.cancel()
            animate().cancel()
            alpha = 0f
        }

        fun set(to: RectF) {
            move?.cancel()
            draw(to, dp(Radius.r12).toFloat(), 0f)
            animate().alpha(1f).setStartDelay(0L).setDuration(Motion.fast).start()
        }

        // Whole from its first frame: a fade would hide the part of the way that shows where it comes from.
        fun fly(from: RectF, to: RectF) {
            animate().cancel()
            alpha = 1f
            move(from, from.width() / 2, to, dp(Radius.r12).toFloat(), Motion.slow)
        }

        fun tick(at: RectF) {
            animate().cancel()
            alpha = 1f
            val r = dp(Space.s32) / 2f
            move(if (now.isEmpty) RectF(at) else RectF(now), round, RectF(at.centerX() - r, at.centerY() - r, at.centerX() + r, at.centerY() + r), r, Motion.fast, ticks = true)
        }

        private fun move(from: RectF, r0: Float, to: RectF, r1: Float, ms: Long, ticks: Boolean = false) {
            move?.cancel()
            move = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ms
                interpolator = Motion.ease()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    fun mid(a: Float, b: Float) = a + (b - a) * t
                    draw(RectF(mid(from.left, to.left), mid(from.top, to.top), mid(from.right, to.right), mid(from.bottom, to.bottom)), mid(r0, r1), if (ticks) t else 0f)
                }
                start()
            }
        }

        private fun draw(at: RectF, r: Float, g: Float) {
            now.set(at)
            round = r
            good = g
            val pad = dp(Space.s8)
            layout(at.left.toInt() - pad, at.top.toInt() - pad, at.right.toInt() + pad, at.bottom.toInt() + pad)
            invalidate()
        }

        override fun onDraw(c: Canvas) {
            c.translate(-left.toFloat(), -top.toFloat())
            if (good < 1f) twice(c, line) { drawRoundRect(now, round, round, line) }
            if (good == 0f) return
            fill.color = tone("good")
            fill.alpha = (255 * good).toInt()
            c.drawRoundRect(now, round, round, fill)
            line.color = Look.white
            line.alpha = fill.alpha
            line.strokeWidth = dp(Border.strong).toFloat()
            c.drawRoundRect(now, round, round, line)
            val u = dp(Space.s4).toFloat()
            mark.rewind()
            mark.moveTo(now.centerX() - 1.6f * u, now.centerY() + 0.1f * u)
            mark.lineTo(now.centerX() - 0.4f * u, now.centerY() + 1.3f * u)
            mark.lineTo(now.centerX() + 1.7f * u, now.centerY() - 1.2f * u)
            line.color = tone("paper")
            line.alpha = fill.alpha
            c.drawPath(mark, line)
        }
    }

    // The words, with the tail or arrow that ties them to the box. Drawn once for each place; it grows from the tip by scale alone.
    private inner class Bubble(ctx: Context) : View(ctx) {
        private val line = line()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private var text: StaticLayout? = null
        private var spot: Spot? = null
        private var box: Keys.Box? = null

        fun set(t: StaticLayout, s: Spot, b: Keys.Box) {
            text = t
            spot = s
            box = b
            val l = s.label
            val tip = s.to ?: tip(l, b)
            val pad = dp(Space.s12)
            layout(minOf(l.left, tip.first) - pad, minOf(l.top, tip.second) - pad, maxOf(l.right, tip.first) + pad, maxOf(l.bottom, tip.second) + pad)
            pivotX = (tip.first - left).toFloat()
            pivotY = (tip.second - top).toFloat()
            invalidate()
        }

        fun hide() {
            animate().cancel()
            alpha = 0f
        }

        fun show(after: Long, ms: Long) {
            alpha = 0f
            scaleX = Motion.scaleFrom
            scaleY = Motion.scaleFrom
            animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(after).setDuration(ms).setInterpolator(Motion.ease()).withLayer().start()
        }

        fun wrapped(max: Int): StaticLayout {
            val step = context.texts.row
            ink.typeface = Look.font(context, Weight.strong)
            ink.textSize = Look.px(context, step)
            ink.letterSpacing = step.tracking
            ink.color = tone("ink")
            val gap = (Look.line(context, step) - ink.getFontMetricsInt(null)).toFloat()
            fun lay(w: Int) = StaticLayout.Builder.obtain(say, 0, say.length, ink, w).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setLineSpacing(gap, 1f).setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
            val l = lay(max)
            return lay((0 until l.lineCount).maxOf { ceil(l.getLineWidth(it)).toInt() }.coerceIn(1, max))
        }

        override fun onDraw(c: Canvas) {
            val t = text ?: return
            val (l, from, to) = spot ?: return
            c.translate(-left.toFloat(), -top.toFloat())
            val round = dp(Radius.r12).toFloat()
            val shell = Path().apply { addRoundRect(RectF(l.left.toFloat(), l.top.toFloat(), l.right.toFloat(), l.bottom.toFloat()), round, round, Path.Direction.CW) }
            if (from != null && to != null) twice(c, line) { arrow(this, from, to) } else shell.op(tail(l, box ?: return), Path.Op.UNION)
            fill.color = tone(if (answer) "card" else "peach")
            fill.setShadowLayer(dp(4f).toFloat(), 0f, dp(1f).toFloat(), 0x33000000)
            c.drawPath(shell, fill)
            fill.clearShadowLayer()
            line.strokeWidth = dp(Border.hair).toFloat()
            line.color = tone(if (answer) "line" else "cheek")
            c.drawPath(shell, line)
            c.translate((l.left + dp(Space.s16)).toFloat(), (l.top + dp(Space.s12)).toFloat())
            t.draw(c)
        }

        private fun tip(l: Keys.Box, b: Keys.Box): Pair<Int, Int> {
            val inset = dp(20f)
            val x = ((b.left + b.right) / 2).coerceIn(l.left + inset, maxOf(l.left + inset, l.right - inset))
            val y = ((b.top + b.bottom) / 2).coerceIn(l.top + inset, maxOf(l.top + inset, l.bottom - inset))
            return when {
                l.top >= b.bottom -> x to l.top - dp(Space.s8)
                l.bottom <= b.top -> x to l.bottom + dp(Space.s8)
                l.left >= b.right -> l.left - dp(Space.s8) to y
                else -> l.right + dp(Space.s8) to y
            }
        }

        // Without an arrow the words lie right beside the target; the tail ties them to it, or they read as a button of their own.
        private fun tail(l: Keys.Box, b: Keys.Box) = Path().apply {
            val half = dp(Space.s8).toFloat()
            val (x, y) = tip(l, b).let { it.first.toFloat() to it.second.toFloat() }
            // It starts inside the words, so the two outlines join without a seam.
            if (l.top >= b.bottom || l.bottom <= b.top) {
                val inside = if (y < l.top) 2 * half else -2 * half
                moveTo(x, y)
                for ((dx, dy) in listOf(-half to inside / 2, -half to inside, half to inside, half to inside / 2)) lineTo(x + dx, y + dy)
            } else {
                val inside = if (x < l.left) 2 * half else -2 * half
                moveTo(x, y)
                for ((dx, dy) in listOf(inside / 2 to -half, inside to -half, inside to half, inside / 2 to half)) lineTo(x + dx, y + dy)
            }
            close()
        }

        private fun arrow(c: Canvas, from: Pair<Int, Int>, to: Pair<Int, Int>) {
            val a = atan2((to.second - from.second).toDouble(), (to.first - from.first).toDouble())
            val x = to.first - dp(4f) * cos(a)
            val y = to.second - dp(4f) * sin(a)
            val head = dp(12f)
            val p = Path()
            p.moveTo(from.first.toFloat(), from.second.toFloat())
            p.lineTo(x.toFloat(), y.toFloat())
            for (turn in listOf(-0.6, 0.6)) {
                p.moveTo(x.toFloat(), y.toFloat())
                p.lineTo((x - head * cos(a + turn)).toFloat(), (y - head * sin(a + turn)).toFloat())
            }
            c.drawPath(p, line)
        }
    }
}
