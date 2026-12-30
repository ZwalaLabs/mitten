package com.askmitten.app

import android.animation.ValueAnimator
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.roundToInt

// Mitten beside the one thing the user is asked to tap, with a ring round it and a few words, for as long as the run waits for them.
// answer: beside what answers their question instead, so nothing is asked of them and it isn't peach.
// leads: another step is planned after this one. away: how long after a touch he stays away.
class Highlight(
    private val svc: MittenService, private val say: String, private val answer: Boolean, private val leads: Boolean, private val away: Long,
    private val touched: (Long) -> Unit, private val around: () -> Around, private val where: () -> Aimed?,
) {
    // keys: the top of a keyboard below the target.
    data class Aimed(val at: Keys.Box, val keys: Int? = null)

    // parts: what the target is made of. busy: every word and switch on the screen, which he had better not cover.
    class Around(val parts: List<Stand.Part>, val busy: List<Keys.Box>)

    private companion object {
        const val STEADY_MS = 250L
        const val MOVING_MS = 60L
        const val QUIET_MS = 200L
        const val GAP_MS = 150L
        const val WAIT_MS = 300L
        const val LINES = 4
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val bell = Semaphore(0)
    private val ring = Ring()
    private val words = Words()

    // Takes the touches on him and his words, which the app would take for whatever it has under them.
    private val shield = object : View(svc) {
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_UP) if (answer) touched(e.eventTime) else {
                ring.start()
                mitten?.nod()
            }
            return true
        }
    }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

    @Volatile
    private var on = true

    @Volatile
    private var movedAt = 0L

    // From here on all is for the main thread.
    private var mitten: Pointer? = null
    private var target: Aimed? = null
    private var up = false
    private var touchedAt = 0L
    private var hiddenAt = 0L

    // Him with his words.
    private var unit: Rect? = null
    private val at = IntArray(2)

    fun start() {
        main.post {
            if (!on) return@post
            mitten = Pointer.take(svc).also { m ->
                m.root.addView(ring, 0)
                m.root.addView(words, 1)
                m.root.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) touch(e.eventTime); false }
            }
        }
        // Shown only where two looks in a row agree, so it is gone while its target moves.
        thread(name = "mitten-highlight", isDaemon = true) {
            var last: Aimed? = null
            var round = Around(emptyList(), emptyList())
            while (on) {
                val from = SystemClock.uptimeMillis()
                // Each look asks the app's main thread, which is busy drawing while it scrolls.
                val wait = movedAt + QUIET_MS - from
                if (wait > 0) {
                    Thread.sleep(wait)
                    continue
                }
                val now = runCatching { where() }.getOrNull()
                val same = now == last
                val at = now.takeIf { same && movedAt < from }
                val near = round
                main.post { aim(at, near, from) }
                // A slow look means a busy app, so it gets at least as long to itself.
                val next = SystemClock.uptimeMillis().let { it + maxOf(it - from, if (same || now == null) GAP_MS else MOVING_MS) }
                // Read in the pause before the look that decides, so that it holds up no mark.
                if (now != null && !same) round = runCatching(around).getOrDefault(round)
                Thread.sleep((next - SystemClock.uptimeMillis()).coerceAtLeast(0L))
                if (same && bell.tryAcquire(STEADY_MS - GAP_MS, TimeUnit.MILLISECONDS)) bell.drainPermits()
                last = now
            }
        }
    }

    // Something on the screen changed, so it looks again now rather than at the next tick.
    fun look() = bell.release()

    // Its target is moving: gone at once, and back once it has been still for a moment.
    fun moving() {
        movedAt = SystemClock.uptimeMillis()
        main.post {
            if (!on) return@post
            lose()
            hide(cut = true)
            // Until it has pointed he is still beside the step before, and a page moves as it opens.
            if (unit != null) mitten?.home()
        }
    }

    // Returns once nothing of it takes a touch; what is still drawn leaves on its own, so the run never waits for it.
    // heard: they did the step, so he waits beside it for the next one, if there is one. Flying home and out again in between
    // would send him twice across the screen in the half second it takes.
    fun end(heard: Boolean = false) {
        if (!on) return
        on = false
        val gone = CountDownLatch(1)
        val off = Runnable {
            mitten?.let { m ->
                hide()
                if (heard && leads) m.stay(glad = true) else m.home()
                m.root.setOnTouchListener(null)
                m.end()
                main.postDelayed({ for (v in listOf(ring, words)) m.root.removeView(v) }, Motion.fast)
            }
            gone.countDown()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) off.run()
        else {
            main.post(off)
            gone.await(WAIT_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun aim(a: Aimed?, near: Around, from: Long) {
        if (!on) return
        if (a != null) {
            target = a
            if (!up && from > touchedAt + away) put(a, near)
            return
        }
        lose()
        if (!up) return
        hide()
        mitten?.home()
    }

    private fun lose() {
        if (target != null) hiddenAt = SystemClock.uptimeMillis()
        target = null
    }

    // Android tells it only that a touch began somewhere below, never where, and can say so after what it tapped is gone.
    private fun touch(at: Long) {
        if (target == null && at >= hiddenAt) return
        touchedAt = at
        touched(at)
        if (!on) return
        hide()
        if (leads) mitten?.stay() else mitten?.home(glad = true)
    }

    // cut: at once, as a fade would sit where the target no longer is.
    private fun hide(cut: Boolean = false) {
        if (!up && !cut) return
        if (up) android.util.Log.i("mitten", "highlight: hidden")
        up = false
        for (v in listOf(ring, words)) {
            v.animate().cancel()
            if (cut) v.alpha = 0f else v.animate().alpha(0f).setStartDelay(0L).setDuration(Motion.fast).start()
        }
        main.removeCallbacks(cover)
        if (shield.parent != null) runCatching { wm.removeViewImmediate(shield) }
        WorkingTab.point(emptyList())
    }

    // Rings the target, sends him beside it, and has his words come out from behind him.
    private fun put(a: Aimed, near: Around) {
        val m = mitten ?: return
        if (!m.root.isLaidOut) {
            m.root.post { if (on && !up && a == target) put(a, near) }
            return
        }
        // The window may not start at the screen's corner, and the target's bounds are the screen's.
        m.root.getLocationOnScreen(at)
        val screen = screen(m.root, a.keys)
        val r = Stand.ringed(a.at, near.parts, screen)
        val g = Stand.ring(r, screen)
        val tab = WorkingTab.at()?.let { Keys.Box(it.left, it.top, it.right, it.bottom) }
        val spot = Stand.spot(r, words.high(1), words.ways.map(words::size), near.busy + listOfNotNull(tab), screen, near.parts.filter { it.leaf && it.turns }.map { it.at })
        android.util.Log.i("mitten", "highlight: at ${rect(a.at).toShortString()}")
        up = true
        unit = spot?.all?.let(::rect)
        WorkingTab.point(listOfNotNull(rect(g.at), unit))
        ring.set(g, spot?.place)
        ring.start()
        spot?.pill?.let { words.show(it, spot.place) }
        if (spot != null) m.aim(spot.place) else m.home()
        // In the target's own row a touch on him has to reach the row, unless he or his words reach past it, where another button may
        // be. A third window would cost his flight frames.
        val own = unit?.let { u -> rect(a.at).contains(maxOf(u.left, 0), u.top, minOf(u.right, screen.wide), u.bottom) }
        if (own == false) main.postDelayed(cover, Motion.slow + Motion.fast)
    }

    // Without SPLIT_TOUCH a thumb resting on the words would take every other finger's touch too. Added last, it lies over his
    // window, which then hears nothing of these touches.
    private val cover = Runnable {
        val r = unit ?: return@Runnable
        val p = params("mitten highlight words", 0, WindowManager.LayoutParams.FLAG_SPLIT_TOUCH).apply {
            flags = flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            gravity = Gravity.TOP or Gravity.LEFT
            x = r.left
            y = r.top
            width = r.width()
            height = r.height()
        }
        runCatching { wm.addView(shield, p) }.onFailure { android.util.Log.w("mitten", "highlight: not shielded: $it") }
    }

    private fun screen(root: View, keys: Int?): Stand.Screen {
        val i = if (android.os.Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                .let { Rect(it.left, it.top, it.right, it.bottom) }
        } else {
            @Suppress("DEPRECATION")
            root.rootWindowInsets?.let { Rect(it.stableInsetLeft, it.stableInsetTop, it.stableInsetRight, it.stableInsetBottom) } ?: Rect()
        }
        val wide = at[0] + root.width
        val high = at[1] + root.height
        val m = dp(Space.s4)
        // The Oppo reports smaller bars than it draws, so the top and bottom keep at least a bar's usual height clear.
        val bar = dp(Space.s24)
        val room = Keys.Box(i.left + m, maxOf(i.top, bar) + m, wide - i.right - m, minOf(high - maxOf(i.bottom, bar), keys ?: high) - m)
        val c = svc.resources.configuration
        return Stand.Screen(wide, high, svc.resources.displayMetrics.density, room, c.layoutDirection == View.LAYOUT_DIRECTION_RTL)
    }

    private fun rect(b: Keys.Box) = Rect(b.left, b.top, b.right, b.bottom)

    private fun dp(v: Float) = Look.dp(svc, v)

    private fun tone(name: String) = Look.TONES.getValue(name).let { if (Look.wanted(svc)) it.dark else it.light }

    // Laid out just around what it draws, so a frame never redraws the whole screen.
    private abstract inner class Mark : View(svc) {
        protected val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        init {
            alpha = 0f
        }

        protected fun lay(b: Keys.Box, pad: Int) {
            layoutParams = FrameLayout.LayoutParams(b.right - b.left + 2 * pad, b.bottom - b.top + 2 * pad, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = b.left - pad - at[0]
                topMargin = b.top - pad - at[1]
            }
            invalidate()
        }

        // A fade then needs no layer of its own.
        override fun hasOverlappingRendering() = false
    }

    // Drawn from its far side both ways round, so that it closes where his tip comes to rest.
    private inner class Ring : Mark() {
        private val whole = Path()
        private val part = Path()
        private val length = PathMeasure()
        private var drawn = 1f
        private val draw = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.base
            interpolator = Motion.ease()
            addUpdateListener {
                drawn = it.animatedValue as Float
                invalidate()
            }
        }

        fun set(g: Stand.Ring, tip: Place?) {
            val pad = dp(3f)
            val l = pad.toFloat()
            val r = l + g.at.right - g.at.left
            val b = l + g.at.bottom - g.at.top
            // The side he is on, clockwise from the top.
            val side = if (tip == null) 0 else ((tip.aim / (PI / 2)).roundToInt() + 3) % 4
            val x = if (tip == null) (l + r) / 2 else tip.x - g.at.left + pad
            val y = if (tip == null) l else tip.y - g.at.top + pad
            whole.rewind()
            whole.moveTo(if (side == 1) r else if (side == 3) l else x, if (side == 0) l else if (side == 2) b else y)
            val d = 2 * g.corner
            for (n in side..side + 3) {
                val right = n % 4 < 2
                val low = n % 4 in 1..2
                whole.arcTo(if (right) r - d else l, if (low) b - d else l, if (right) r else l + d, if (low) b else l + d, 90f * (n % 4) - 90f, 90f, false)
            }
            whole.close()
            length.setPath(whole, false)
            lay(g.at, pad)
        }

        fun start() {
            animate().cancel()
            alpha = 1f
            draw.start()
        }

        override fun onDraw(c: Canvas) {
            if (drawn < 1f) {
                val from = length.length / 2 * (1f - drawn)
                part.rewind()
                if (!length.getSegment(from, length.length - from, part, true)) return
            }
            val path = if (drawn < 1f) part else whole
            // A pale edge under the line keeps it visible on any app's colours.
            line.strokeWidth = dp(6f).toFloat()
            line.color = Look.white
            c.drawPath(path, line)
            line.strokeWidth = dp(3f).toFloat()
            line.color = Look.accent
            c.drawPath(path, line)
        }
    }

    // The words on a pill that comes out from behind him.
    private inner class Words : Mark() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ink = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val shape = RectF()
        private var pill: Stand.Pill? = null
        var ways = ways()
            private set

        fun high(lines: Int) = lines * Look.line(svc, svc.texts.row) + 2 * (dp(Space.s4) + dp(Border.hair))

        fun size(t: StaticLayout) = Stand.Words(t.width, high(t.lineCount))

        // On one line, then on two to four, each as narrow as keeps the words whole. The last way cuts them short, to fit in the
        // half of the screen he has beside a target in its middle, as some words are better than none.
        private fun ways(): List<StaticLayout> {
            val step = svc.texts.row
            ink.typeface = Look.font(svc, Weight.strong)
            ink.textSize = Look.px(svc, step)
            ink.letterSpacing = step.tracking
            val gap = (Look.line(svc, step) - ink.getFontMetricsInt(null)).toFloat()
            fun lay(wide: Int, lines: Int = Int.MAX_VALUE) = StaticLayout.Builder.obtain(say, 0, say.length, ink, wide).setLineSpacing(gap, 1f)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).build()
            fun wide(s: String) = ceil(ink.measureText(s)).toInt().coerceAtLeast(1)
            val word = say.split(' ').maxOf(::wide)
            val all = (1..LINES).map { lines ->
                var from = maxOf(word, wide(say) / lines)
                var to = wide(say)
                while (from < to) ((from + to) / 2).let { if (lay(it).lineCount <= lines) to = it else from = it + 1 }
                lay(to)
            }
            val half = svc.resources.displayMetrics.widthPixels / 2 - high(1) / 2 - dp(Space.s8) - dp(Space.s12) - dp(Space.s4)
            return if (all.last().width <= half) all else all + lay(half.coerceAtLeast(1), LINES)
        }

        fun show(p: Stand.Pill, him: Place) {
            pill = p
            animate().cancel()
            alpha = 0f
            translationX = dp(Space.s12) * if (p.text > him.x) -1f else 1f
            animate().alpha(1f).translationX(0f).setStartDelay(Motion.base).setDuration(Motion.fast).setInterpolator(Motion.ease()).start()
            lay(p.at, dp(Border.strong))
        }

        override fun onDraw(c: Canvas) {
            val p = pill ?: return
            val t = ways.firstOrNull { size(it) == p.words } ?: return
            val edge = dp(Border.strong).toFloat()
            val hair = dp(Border.hair).toFloat()
            var r = if (t.lineCount == 1) p.words.high / 2f else dp(Radius.card).toFloat()
            // Where it runs off the screen its round end is past the view, which cuts it flat.
            val left = p.flat && p.at.left <= 0
            shape.set(if (left) -r - edge else 0f, 0f, if (p.flat && !left) width + r + edge else width.toFloat(), height.toFloat())
            fill.color = Look.white
            c.drawRoundRect(shape, r + edge, r + edge, fill)
            shape.inset(edge, edge)
            fill.color = tone(if (answer) "card" else "peach")
            c.drawRoundRect(shape, r, r, fill)
            shape.inset(hair / 2, hair / 2)
            r -= hair / 2
            line.strokeWidth = hair
            line.color = tone(if (answer) "line" else "cheek")
            c.drawRoundRect(shape, r, r, line)
            ink.color = tone("ink")
            c.translate(p.text - p.at.left + edge, (height - t.height) / 2f)
            t.draw(c)
        }

        // The screen turned, or its text or theme changed: whatever is up is in the wrong place, and comes back in the right one.
        override fun onConfigurationChanged(c: Configuration) {
            if (!on) return
            movedAt = SystemClock.uptimeMillis()
            ways = ways()
            lose()
            hide(cut = true)
            mitten?.vanish()
        }
    }
}
