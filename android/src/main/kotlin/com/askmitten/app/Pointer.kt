package com.askmitten.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// x and y: his middle on the screen. size: the px to one unit of his grid.
data class Place(val x: Float, val y: Float, val size: Float, val aim: Float = 0f)

class Pose {
    var x = 0f
    var y = 0f
    var size = 0f
    var aim = 0f
    var point = 0f
    var edge = 0f

    // On the animations' clock, or 0 while he flies.
    var landedAt = 0L

    fun set(p: Pose) {
        x = p.x
        y = p.y
        size = p.size
        aim = p.aim
        point = p.point
        edge = p.edge
    }

    fun set(p: Place) {
        x = p.x
        y = p.y
        size = p.size
        aim = p.aim
        point = 0f
        edge = 0f
    }
}

// Mitten out of his tab, in a window that is there until he is home. He is for the main thread, and starts from wherever he is.
class Pointer private constructor(private val svc: MittenService) {
    companion object {
        private const val FRAME_MS = 17L
        // As many of his frames can be waiting for the display, and the tab's would overtake them.
        private const val SEEN_MS = 3 * FRAME_MS
        // By then the next planned step's mark shows, or this one's again after a touch that was nothing; else he waits at home.
        private const val STAY_MS = 1000L

        private var current: Pointer? = null

        // There is only one of him, so a step takes over the one the step before it left out.
        fun take(svc: MittenService): Pointer =
            (current?.takeIf { it.svc === svc && it.root.parent != null } ?: Pointer(svc).also { it.open() }).also {
                current = it
                it.ending = false
            }
    }

    private val wm = svc.getSystemService(WindowManager::class.java)
    private val now = Pose()
    private val from = Pose()
    private val mitten = PebbleView(svc, now).apply {
        entrances = false
        // Drawn once unseen as the window opens, as his first drawing takes 30 ms more, for the shaders.
        alpha = 0.004f
        now.size = 1f
    }
    val root = FrameLayout(svc).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        // Room for him at the height of any row, as laying him out again would cost his first frame.
        val side = Look.dp(svc, Space.s128)
        addView(mitten, FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.LEFT))
    }
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        interpolator = Motion.fly()
        addUpdateListener { step(it.animatedFraction) }
    }

    // null is his tab.
    private var place: Place? = null
    private var to = Place(0f, 0f, 0f)
    private var out = false
    private var ending = false
    private var over = false
    private var kneeX = 0f
    private var kneeY = 0f
    private var lag = 0f
    private val at = IntArray(2)

    private fun open() {
        // Opens the tab, which has to be there before him, or he would land underneath it.
        WorkingTab.point(emptyList())
        runCatching { wm.addView(root, params("mitten pointer", WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH)) }
            .onFailure { android.util.Log.w("mitten", "pointer: not added: $it") }
    }

    fun aim(p: Place) {
        mitten.removeCallbacks(leave)
        mitten.mood = PebbleView.Mood.IDLE
        if (p == place) return
        place = p
        go()
    }

    // glad: they just touched the screen, which is most often the step done.
    fun home(glad: Boolean = false) {
        mitten.removeCallbacks(leave)
        if (place == null) return
        place = null
        if (glad) mitten.mood = PebbleView.Mood.HAPPY
        go()
    }

    // Where he is, for a moment: the next place to point at is most likely on its way.
    fun stay(glad: Boolean = false) {
        if (glad) mitten.mood = PebbleView.Mood.HAPPY
        mitten.removeCallbacks(leave)
        mitten.postDelayed(leave, STAY_MS)
    }

    private val leave = Runnable { home() }

    // At once: the screen turned or its text grew, so his way home isn't where it was.
    fun vanish() {
        place = null
        out = false
        now.landedAt = 0L
        clock.cancel()
        for (r in listOf(leave, sit, gone)) mitten.removeCallbacks(r)
        mitten.visibility = View.INVISIBLE
        WorkingTab.lend(false)
        if (ending) off()
    }

    // He nods now rather than at his next turn.
    fun nod() {
        if (now.landedAt == 0L) return
        now.landedAt = AnimationUtils.currentAnimationTimeMillis() - Motion.loop
        mitten.invalidate()
    }

    // Nothing points any more, so his window goes once he is home.
    fun end() {
        ending = true
        if (!out) off()
    }

    private fun off() {
        over = true
        if (current === this) current = null
        if (root.parent != null) runCatching { wm.removeViewImmediate(root) }
        WorkingTab.point(null)
    }

    private fun go() {
        if (over) return
        // Before that the window doesn't know where on the screen it is.
        if (!root.isLaidOut) {
            root.post(::go)
            return
        }
        val p = place
        if (p == null && !out) return
        clock.cancel()
        for (r in listOf(sit, gone)) mitten.removeCallbacks(r)
        // The tab has its face back, so he leaves it anew.
        if (p != null && !WorkingTab.lent) out = false
        clock.duration = if (p != null && now.landedAt == 0L) Motion.slow else Motion.base
        // A touch in the middle of a nod is likely, and he must not jump out of it.
        if (now.landedAt > 0) {
            now.x -= mitten.nodded * cos(now.aim)
            now.y -= mitten.nodded * sin(now.aim)
        }
        now.landedAt = 0L
        root.getLocationOnScreen(at)
        val home = WorkingTab.home()
        if (!out) now.set(home ?: p!!)
        from.set(now)
        to = p ?: home ?: to
        if (p != null) {
            // He comes in along the line he will point.
            val back = (0.45f * hypot(to.x - from.x, to.y - from.y)).coerceIn(dp(Space.s16), dp(Space.s128))
            kneeX = to.x - cos(to.aim) * back
            kneeY = to.y - sin(to.aim) * back
            lag = if (from.point == 0f) 0f else (from.aim - towards(from.x, from.y)).let { atan2(sin(it), cos(it)) }
        } else {
            val back = dp(Space.s24) * from.point
            kneeX = from.x - cos(from.aim) * back
            kneeY = from.y - sin(from.aim) * back
        }
        val side = 2 * (ceil(Outline.TIP * maxOf(from.size, to.size) + dp(Border.strong)).toInt() + 1)
        if (mitten.layoutParams.width < side) mitten.layoutParams = FrameLayout.LayoutParams(side, side, Gravity.TOP or Gravity.LEFT)
        WorkingTab.rest(clock.duration)
        // A frame in, as he is drawn where the flight begins before it does.
        clock.currentPlayTime = FRAME_MS
        if (out) return clock.start()
        out = true
        step(0f)
        mitten.alpha = 1f
        mitten.visibility = View.VISIBLE
        // Two windows can't change in one frame: he is drawn over the tab's face, then the tab without it, and only then he moves.
        mitten.viewTreeObserver.registerFrameCommitCallback {
            if (out) {
                WorkingTab.lend(true)
                if (!clock.isStarted) clock.start()
            }
        }
    }

    private fun step(f: Float) {
        val k = 1f - f
        now.x = k * k * from.x + 2 * k * f * kneeX + f * f * to.x
        now.y = k * k * from.y + 2 * k * f * kneeY + f * f * to.y
        now.size = mix(from.size, to.size, f)
        if (place != null) {
            val grown = (f / 0.6f).coerceAtMost(1f)
            now.aim = towards(now.x, now.y) + lag * (1f - grown)
            now.point = mix(from.point, 1f, grown)
            now.edge = mix(from.edge, 1f, (f / 0.25f).coerceAtMost(1f))
        } else {
            now.point = from.point * (1f - f / 0.3f).coerceAtLeast(0f)
            now.edge = from.edge * (k / 0.25f).coerceAtMost(1f)
        }
        if (f == 1f) land()
        val half = mitten.layoutParams.width / 2f
        mitten.x = now.x - at[0] - half
        mitten.y = now.y - at[1] - half
        mitten.invalidate()
    }

    private fun land() {
        if (place != null) now.landedAt = AnimationUtils.currentAnimationTimeMillis() else mitten.postDelayed(sit, SEEN_MS)
    }

    // He goes once the tab's own face is on the display, or its bare × would show for a frame.
    private val sit = Runnable {
        WorkingTab.lend(false)
        mitten.postDelayed(gone, SEEN_MS)
    }

    private val gone = Runnable {
        out = false
        mitten.visibility = View.INVISIBLE
        if (ending) off()
    }

    // To the spot on the ring that his tip will rest before, so that he points at it all the way there.
    private fun towards(x: Float, y: Float): Float {
        val reach = Outline.TIP * to.size + dp(Space.s8)
        return atan2(to.y + sin(to.aim) * reach - y, to.x + cos(to.aim) * reach - x)
    }

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun dp(v: Float) = Look.dp(svc, v).toFloat()
}

class Cross(ctx: Context) : View(ctx) {
    private val mark = Path()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = Look.dp(ctx, Border.strong).toFloat()
    }

    fun ink(color: Int) {
        if (line.color == color) return
        line.color = color
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        val r = Look.dp(context, Space.s12) / 2f
        mark.rewind()
        for (d in floatArrayOf(-r, r)) {
            mark.moveTo(w / 2f - r, h / 2f - d)
            mark.lineTo(w / 2f + r, h / 2f + d)
        }
    }

    override fun onDraw(c: Canvas) = c.drawPath(mark, line)
}

// Android 12+ blocks touches that pass through another app's overlay unless it is a trusted type, which an accessibility
// overlay is; as any other type the sheet would stop the tap it asks for.
fun params(name: String, size: Int, flags: Int) = WindowManager.LayoutParams(
    size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or flags,
    PixelFormat.TRANSLUCENT,
).apply {
    title = name
    if (android.os.Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    if (android.os.Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
}
