package com.askmitten.app

import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.view.animation.AnimationUtils
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

// pose: how he is drawn out of his tab, where Pointer moves him; without one he fills the view and has no point.
class PebbleView(ctx: Context, private val pose: Pose? = null) : View(ctx) {
    enum class Mood { IDLE, LISTENING, WORKING, ASKING, HAPPY, SORRY }

    // The working dot circles over whatever is behind Mitten; on Home's night sky it has to be light in either theme.
    var orbit: Int? = null

    var mood = Mood.IDLE
        set(v) {
            if (field != v && entrances) arrive(v)
            field = v
            invalidate()
        }

    // Which way a working Mitten looks while something is pointed at; then he holds still, as the eye should go there.
    var gaze: Pair<Float, Float>? = null
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }

    // The slide's thumb changes mood under the finger, where a squash or hop would fight the drag.
    var entrances = true

    // How far the current mood's entrance has run, 0 to 1; it stays at 1 once landed.
    private var entered = 1f
    private var entrance: ValueAnimator? = null

    private var level = 0f
    private var shown = 0f
    private val start = SystemClock.uptimeMillis()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tick = Runnable { invalidate() }
    private val oval = RectF()
    private val shape = Path()
    private val outline = Outline()
    private val white = Look.dp(ctx, Border.strong).toFloat()
    private val back = Look.dp(ctx, Space.s4).toFloat()

    // How far back his nod had him when he was last drawn, in px.
    var nodded = 0f
        private set

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun arrive(next: Mood) {
        entrance?.cancel()
        entrance = null
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow) {
            entered = 1f
            return
        }
        entered = 0f
        entrance = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (next == Mood.ASKING) Motion.base else Motion.spring
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { entered = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        entrance?.cancel()
        entrance = null
        entered = 1f
        super.onDetachedFromWindow()
    }

    // Each mood lands once: idle, working and sorry squash, listening swells and stays big, asking shakes, happy hops.
    private fun entering(c: Canvas) {
        val p = POP.getInterpolation(entered)
        when (mood) {
            Mood.IDLE, Mood.WORKING, Mood.SORRY -> c.scale(1f, 0.92f + 0.08f * p, 60f, 106f)
            Mood.LISTENING -> c.scale(1f + 0.08f * p, 1f + 0.08f * p, 60f, 60f)
            Mood.ASKING -> if (entered < 1f) c.rotate(6f * sin(entered * 2f * Math.PI.toFloat()), 60f, 106f)
            Mood.HAPPY -> c.translate(0f, -8f * resources.displayMetrics.density / (min(width, height) / 120f) * sin(entered * Math.PI.toFloat()))
        }
    }

    fun hear(rmsDb: Float) {
        level = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
        if (!ValueAnimator.areAnimatorsEnabled()) invalidate()
    }

    // Until he is next drawn.
    fun pause() = removeCallbacks(tick)

    override fun onDraw(c: Canvas) {
        // With animations off in system settings Pebble holds still: one static pose, no frame loop.
        val moving = ValueAnimator.areAnimatorsEnabled()
        val t = if (moving) (SystemClock.uptimeMillis() - start) / 1000f else 0f
        shown = if (moving) shown + (level - shown) * 0.25f else level
        // Everything is drawn on the 120-unit grid of the Pebble artwork, then scaled to the view.
        val s = pose?.size ?: (min(width, height) / 120f)
        c.save()
        c.translate((width - 120f * s) / 2f, (height - 120f * s) / 2f)
        c.scale(s, s)

        when (mood) {
            Mood.LISTENING -> {
                fill.color = Look.accent
                fill.alpha = 90
                c.drawCircle(60f, 60f, 50f + 10f * shown + 2f * sin(t * WAVE), fill)
                fill.alpha = 255
            }
            Mood.WORKING -> if (gaze == null) {
                fill.color = orbit ?: Look.ink
                c.drawCircle(60f + 54f * cos(t * SPIN), 60f + 54f * sin(t * SPIN), 4f, fill)
            }
            else -> {}
        }

        entering(c)
        val bob = if (pose == null && (mood == Mood.IDLE || mood == Mood.HAPPY)) 2.5f * sin(t * 2.4f) else 0f
        c.translate(0f, bob)
        if (mood == Mood.ASKING) {
            // A puzzled head tilt reads as "not sure, can you help?" rather than cross.
            c.rotate(-7f + 2f * sin(t * 1.6f), 60f, 60f)
        }
        val nod = if (moving && pose != null && pose.landedAt > 0) Math.floorMod(AnimationUtils.currentAnimationTimeMillis() - pose.landedAt - Motion.loop, NOD_MS) else Motion.spring
        if (pose != null) point(c, pose, nod)
        fill.color = Look.accent
        c.drawPath(outline.path, fill)
        fill.color = Look.cheek
        c.drawCircle(35f, 72f, 6f, fill)
        c.drawCircle(85f, 72f, 6f, fill)

        fill.color = Look.face
        line.color = Look.face
        line.strokeWidth = 3.2f
        when (mood) {
            Mood.HAPPY -> {
                shape.reset()
                shape.moveTo(39f, 60f); shape.lineTo(46f, 52f); shape.lineTo(53f, 60f)
                shape.moveTo(67f, 60f); shape.lineTo(74f, 52f); shape.lineTo(81f, 60f)
                c.drawPath(shape, line)
                shape.reset()
                shape.moveTo(50f, 72f); shape.quadTo(60f, 86f, 70f, 72f); shape.close()
                c.drawPath(shape, fill)
            }
            Mood.ASKING -> {
                eyes(c, 0f, 0f, 1.1f, blink(t))
                shape.reset()
                shape.moveTo(39f, 43f); shape.quadTo(46f, 35f, 53f, 42f)
                shape.moveTo(68f, 46f); shape.lineTo(80f, 45f)
                shape.moveTo(52f, 77f); shape.quadTo(56f, 73f, 60f, 77f); shape.quadTo(64f, 81f, 68f, 77f)
                c.drawPath(shape, line)
                puzzled(c, t)
            }
            Mood.LISTENING -> {
                eyes(c, 0f, -6f, 1.1f, 1f)
                oval.set(54f, 71f - 2f * shown, 66f, 81f + 2f * shown)
                c.drawOval(oval, fill)
            }
            Mood.WORKING -> {
                val (x, y) = gaze?.let { (x, y) -> hypot(x, y).coerceAtLeast(1f).let { x / it to y / it } } ?: (cos(t * 2.3f) to sin(t * 1.7f))
                eyes(c, 5f * x, 3f * y, 1f, blink(t))
                shape.reset()
                shape.moveTo(54f, 76f); shape.lineTo(66f, 76f)
                c.drawPath(shape, line)
            }
            // Eyes down, brows up in the middle and a small frown: the task couldn't be done.
            Mood.SORRY -> {
                eyes(c, 0f, 3f, 0.9f, blink(t))
                shape.reset()
                shape.moveTo(39f, 45f); shape.lineTo(52f, 41f)
                shape.moveTo(68f, 41f); shape.lineTo(81f, 45f)
                shape.moveTo(53f, 79f); shape.quadTo(60f, 72f, 67f, 79f)
                c.drawPath(shape, line)
            }
            Mood.IDLE -> {
                if (pose == null) eyes(c, 2f * sin(t * 0.7f), 0f, 1f, blink(t))
                else eyes(c, 4f * pose.point * cos(pose.aim), 4f * pose.point * sin(pose.aim), 1f, blink(nod / 1000f))
                shape.reset()
                shape.moveTo(54f, 73f); shape.quadTo(60f, 80f, 66f, 73f)
                c.drawPath(shape, line)
            }
        }
        c.restore()
        // One pending tick at most, so redraws from mood changes never start a second loop.
        removeCallbacks(tick)
        when {
            !moving -> Unit
            // Nothing is drawn from one nod to the next, and the animator draws him while he flies.
            pose != null -> if (nod < Motion.spring) postInvalidateOnAnimation() else if (pose.landedAt > 0) postDelayed(tick, NOD_MS - nod)
            // Only the orbiting dot and the voice ring move fast; the idle bob and blink look the same at 25 fps.
            mood == Mood.WORKING && gaze == null || mood == Mood.LISTENING -> postOnAnimation(tick)
            else -> postDelayed(tick, SLOW_MS)
        }
    }

    // His point, his nod at what it shows, and the white edge that keeps him clear of any app's colours.
    private fun point(c: Canvas, p: Pose, nod: Long) {
        outline.point(p.aim, p.point)
        nodded = if (nod < Motion.spring) back * sin(nod * Math.PI.toFloat() / Motion.spring) else 0f
        c.translate(-nodded / p.size * cos(p.aim), -nodded / p.size * sin(p.aim))
        if (p.edge <= 0f) return
        line.color = Look.white
        line.strokeWidth = 2 * white * p.edge / p.size
        c.drawPath(outline.path, line)
    }

    // Cartoon shorthand for confusion: a chunky outlined "?" that wobbles above the head and a small sweat drop sliding down.
    private fun puzzled(c: Canvas, t: Float) {
        c.save()
        c.rotate(10f * sin(t * 3f), 101f, 24f)
        c.translate(0f, 1.5f * sin(t * 2.2f))
        shape.reset()
        shape.moveTo(96f, 15f)
        shape.cubicTo(96f, 9f, 106f, 9f, 106f, 15f)
        shape.cubicTo(106f, 20f, 101f, 20f, 101f, 25f)
        for (i in OUTLINE_W.indices) {
            val w = OUTLINE_W[i]
            line.color = OUTLINE_COLOR[i]
            line.strokeWidth = w
            c.drawPath(shape, line)
            fill.color = OUTLINE_COLOR[i]
            c.drawCircle(101f, 31f, w / 2f + 0.5f, fill)
        }
        c.restore()

        val slide = (t * 0.6f) % 1f
        c.save()
        c.translate(96f, 36f + 10f * slide)
        shape.reset()
        shape.moveTo(0f, -8f)
        shape.quadTo(7f, 2f, 0f, 6f)
        shape.quadTo(-7f, 2f, 0f, -8f)
        fill.color = Look.drop
        fill.alpha = (255 * (1f - slide * 0.6f)).toInt()
        c.drawPath(shape, fill)
        fill.color = Look.white
        c.drawCircle(-1.6f, 1f, 1.6f, fill)
        c.restore()
        line.color = Look.face
        line.strokeWidth = 3.2f
        fill.color = Look.face
    }

    // A short blink every few seconds keeps Pebble alive while it waits.
    private fun blink(t: Float): Float {
        val phase = t % 4.2f
        return if (phase < 0.16f) 1f - sin(phase / 0.16f * Math.PI.toFloat()) * 0.9f else 1f
    }

    private fun eyes(c: Canvas, dx: Float, dy: Float, size: Float, open: Float) {
        for (x in EYES) {
            oval.set(x + dx - 5f * size, 58f + dy - 7f * size * open, x + dx + 5f * size, 58f + dy + 7f * size * open)
            c.drawOval(oval, fill)
        }
    }

    private companion object {
        const val SLOW_MS = 40L
        // From one nod to the next, and so also from blink to blink.
        const val NOD_MS = 4200L
        // Radians per second, so the listening wave takes one Motion.loop and the working dot one Motion.spin per turn.
        val WAVE = (2 * Math.PI * 1000 / Motion.loop).toFloat()
        val SPIN = (2 * Math.PI * 1000 / Motion.spin).toFloat()
        val POP = Motion.spring()
        val EYES = floatArrayOf(46f, 74f)
        val OUTLINE_W = floatArrayOf(7f, 3.8f)
        val OUTLINE_COLOR = intArrayOf(Look.white, Look.face)
    }
}
