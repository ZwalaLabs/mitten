package com.askmitten.app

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
class Highlight(private val svc: MittenService, private val say: String, private val touched: (Long) -> Unit, private val where: () -> Aimed?) {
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
        override fun onTouchEvent(e: MotionEvent) = true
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

    // Returns once it is off the screen, so nothing read or captured after a wait still shows it.
    fun end() {
        on = false
        val gone = CountDownLatch(1)
        val off = Runnable {
            WorkingTab.clearOf(emptyList())
            for (v in listOf(shield, view)) if (v.isAttachedToWindow || v.parent != null) runCatching { wm.removeViewImmediate(v) }
            gone.countDown()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) off.run()
        else {
            main.post(off)
            gone.await(WAIT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private inner class Sheet(ctx: Context) : View(ctx) {
        private var target: Aimed? = null

        // Where on the screen the words are drawn, if they are.
        var words: Rect? = null
            private set
        private var hiddenAt = 0L
        private val at = IntArray(2)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        fun aim(a: Aimed?) {
            if (a == target || !on) return
            target = a
            if (a == null) hiddenAt = SystemClock.uptimeMillis()
            val r = a?.at
            WorkingTab.clearOf(listOfNotNull(r))
            android.util.Log.i("mitten", if (r == null) "highlight: hidden" else "highlight: at ${r.toShortString()}")
            invalidate()
        }

        // Android tells it only that a touch began somewhere below, never where, and can say so after what it tapped is gone.
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && (target != null || e.eventTime < hiddenAt)) touched(e.eventTime)
            return false
        }

        override fun onConfigurationChanged(c: android.content.res.Configuration) = invalidate()

        private fun dp(v: Float) = Look.dp(context, v)

        private fun tone(name: String) = Look.TONES.getValue(name).let { if (Look.wanted(svc)) it.dark else it.light }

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

        private fun wrapped(max: Int): StaticLayout {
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
            words = null
            main.post { cover() }
            val (r, menu, keys) = target ?: return
            // The window may not start at the screen's corner, and the target's bounds are the screen's.
            getLocationOnScreen(at)
            val stroke = dp(3f)
            val out = stroke + dp(2f)
            val box = Keys.Box(
                maxOf(r.left - at[0] - out, stroke), maxOf(r.top - at[1] - out, stroke),
                minOf(r.right - at[0] + out, width - stroke), minOf(r.bottom - at[1] + out, height - stroke),
            )
            val shape = RectF(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat())
            val round = dp(Radius.r12).toFloat()
            twice(c, stroke) { drawRoundRect(shape, round, round, line) }

            val room = room(keys?.minus(at[1]))
            val padX = dp(Space.s16)
            val padY = dp(Space.s12)
            val text = wrapped((minOf(room.right - room.left, dp(340f)) - 2 * padX).coerceAtLeast(1))
            fun placed(m: Keys.Box?) = place(box, text.width + 2 * padX, text.height + 2 * padY, room, dp(Space.s12), dp(40f), dp(72f), dp(20f), m)
            val around = menu?.let { Keys.Box(minOf(it.left - at[0], box.left), minOf(it.top - at[1], box.top), maxOf(it.right - at[0], box.right), maxOf(it.bottom - at[1], box.bottom)) }
            val spot = around?.let { placed(it) } ?: placed(null) ?: return
            val l = spot.label
            val bubble = RectF(l.left.toFloat(), l.top.toFloat(), l.right.toFloat(), l.bottom.toFloat())
            val shell = Path().apply { addRoundRect(bubble, round, round, Path.Direction.CW) }
            if (spot.from != null && spot.to != null) twice(c, stroke) { arrow(this, spot.from, spot.to) } else shell.op(tail(l, box), Path.Op.UNION)
            val said = Rect(l.left + at[0], l.top + at[1], l.right + at[0], l.bottom + at[1])
            words = said
            WorkingTab.clearOf(listOf(r, said))
            fill.color = tone("peach")
            fill.setShadowLayer(dp(4f).toFloat(), 0f, dp(1f).toFloat(), 0x33000000)
            c.drawPath(shell, fill)
            fill.clearShadowLayer()
            line.strokeWidth = dp(Border.hair).toFloat()
            line.color = tone("cheek")
            c.drawPath(shell, line)
            c.save()
            c.translate(bubble.left + padX, bubble.top + padY)
            text.draw(c)
            c.restore()
        }

        // Without an arrow the words lie right beside the target; the tail ties them to it, or they read as a button of their own.
        private fun tail(l: Keys.Box, box: Keys.Box) = Path().apply {
            val long = dp(Space.s8).toFloat()
            val half = dp(Space.s8).toFloat()
            val room = dp(20f)
            val upright = l.top >= box.bottom || l.bottom <= box.top
            val x = ((box.left + box.right) / 2).coerceIn(l.left + room, maxOf(l.left + room, l.right - room)).toFloat()
            val y = ((box.top + box.bottom) / 2).coerceIn(l.top + room, maxOf(l.top + room, l.bottom - room)).toFloat()
            // It starts inside the words, so the two outlines join without a seam.
            fun up(edge: Int, to: Float) {
                moveTo(x - half, edge - to)
                lineTo(x - half, edge.toFloat())
                lineTo(x, edge + to)
                lineTo(x + half, edge.toFloat())
                lineTo(x + half, edge - to)
            }
            fun aside(edge: Int, to: Float) {
                moveTo(edge - to, y - half)
                lineTo(edge.toFloat(), y - half)
                lineTo(edge + to, y)
                lineTo(edge.toFloat(), y + half)
                lineTo(edge - to, y + half)
            }
            when {
                upright && l.top >= box.bottom -> up(l.top, -long)
                upright -> up(l.bottom, long)
                l.left >= box.right -> aside(l.left, -long)
                else -> aside(l.right, long)
            }
            close()
        }

        // A pale edge under the line keeps it visible on any app's colours.
        private fun twice(c: Canvas, stroke: Int, draw: Canvas.() -> Unit) {
            line.strokeWidth = stroke + dp(3f).toFloat()
            line.color = Look.white
            c.draw()
            line.strokeWidth = stroke.toFloat()
            line.color = Look.accent
            c.draw()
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
