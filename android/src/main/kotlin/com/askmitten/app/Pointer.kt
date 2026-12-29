package com.askmitten.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AnimationUtils
import android.widget.FrameLayout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

// Somewhere for Mitten to be: his middle on the screen, the px to one unit of his grid, and the way he points there.
data class Place(val x: Float, val y: Float, val size: Float, val aim: Float = 0f)

// How he is drawn out of his tab. point and edge: how much of his point and of his white edge he shows, 0 to 1. landedAt: since
// when he has stood still, on the animations' clock, or 0 while he flies.
class Pose {
    var x = 0f
    var y = 0f
    var size = 0f
    var aim = 0f
    var point = 0f
    var edge = 0f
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

// Mitten himself as the pointer: he leaves his tab, flies to a place, waits there with a nod now and then, and flies home. aim and
// home are for the main thread, and each starts from wherever he is.
class Pointer(private val svc: MittenService) {
    private companion object {
        // The flight home, and a frame each to start it, end it, show the tab's face and take the window away.
        const val HOME_MS = Motion.base + 4 * 17L
        const val WAIT_MS = 300L
    }

    private val main = Handler(Looper.getMainLooper())
    private val wm = svc.getSystemService(WindowManager::class.java)
    private val gone = CountDownLatch(1)
    private val now = Pose()
    private val from = Pose()
    private val mitten = PebbleView(svc, now).apply {
        entrances = false
        visibility = View.INVISIBLE
    }
    private val root = FrameLayout(svc).apply {
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(mitten, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.LEFT))
    }
    private val clock = ValueAnimator.ofFloat(0f, 1f).apply {
        interpolator = Motion.ease()
        addUpdateListener { step(it.animatedFraction) }
    }

    // Where he should be; null is his tab.
    private var place: Place? = null
    private var to = Place(0f, 0f, 0f)
    private var out = false
    private var ending = false
    private var over = false
    private var kneeX = 0f
    private var kneeY = 0f
    private var lag = 0f
    private val at = IntArray(2)

    fun start() {
        main.post {
            if (!over) runCatching { wm.addView(root, params("mitten pointer", WindowManager.LayoutParams.MATCH_PARENT, 0)) }
                .onFailure { android.util.Log.w("mitten", "pointer: not added: $it") }
        }
    }

    fun aim(p: Place) {
        if (p == place || ending) return
        place = p
        mitten.mood = PebbleView.Mood.IDLE
        go()
    }

    // glad: they just touched the screen, which is most often the step done.
    fun home(glad: Boolean = false) {
        if (place == null) return
        place = null
        if (glad) mitten.mood = PebbleView.Mood.HAPPY
        go()
    }

    // Returns once nothing of him is over the screen. He flies home first, except on the main thread, which can't wait for that.
    fun end(glad: Boolean = false) {
        if (Looper.myLooper() == Looper.getMainLooper()) return off()
        main.post {
            ending = true
            home(glad)
            if (!out) off()
        }
        if (gone.await(HOME_MS, TimeUnit.MILLISECONDS)) return
        main.postAtFrontOfQueue(::off)
        gone.await(WAIT_MS, TimeUnit.MILLISECONDS)
    }

    private fun off() {
        over = true
        out = false
        clock.cancel()
        WorkingTab.lend(false)
        if (root.isAttachedToWindow || root.parent != null) runCatching { wm.removeViewImmediate(root) }
        gone.countDown()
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
        if (!out) {
            out = true
            mitten.visibility = View.VISIBLE
            // Two windows can't change in one frame, so the tab keeps its face until he is drawn over it.
            mitten.viewTreeObserver.registerFrameCommitCallback { if (out) WorkingTab.lend(true) }
        }
        clock.start()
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
        if (place != null) {
            now.landedAt = AnimationUtils.currentAnimationTimeMillis()
            return
        }
        out = false
        WorkingTab.lend(false)
        // The tab draws its face in this frame, so his goes in the next.
        mitten.postOnAnimation {
            if (!out) mitten.visibility = View.INVISIBLE
            if (ending) off()
        }
    }

    // From (x, y) to the spot on the ring that his tip will rest before, so that he points at it all the way there.
    private fun towards(x: Float, y: Float): Float {
        val reach = Outline.TIP * to.size + dp(Space.s8)
        return atan2(to.y + sin(to.aim) * reach - y, to.x + cos(to.aim) * reach - x)
    }

    private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun dp(v: Float) = Look.dp(svc, v).toFloat()
}

// What his tab shows in his place while he is out: a tap there stops the run.
class Cross(ctx: Context) : View(ctx) {
    private val mark = Path()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = Look.dp(ctx, Border.strong).toFloat()
    }

    init {
        alpha = 0f
    }

    fun show(on: Boolean) {
        animate().cancel()
        // It goes at once, as his face is over it by then.
        if (on) animate().alpha(1f).setDuration(Motion.fast).setInterpolator(Motion.ease()).start() else alpha = 0f
    }

    fun ink(color: Int) {
        if (line.color == color) return
        line.color = color
        invalidate()
    }

    // One path, so a fade needs no layer.
    override fun hasOverlappingRendering() = false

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
