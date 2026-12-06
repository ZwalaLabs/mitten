package dev.irona.hands

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class PebbleView(ctx: Context) : View(ctx) {
    enum class Mood { IDLE, LISTENING, WORKING, ASKING, HAPPY }

    var mood = Mood.IDLE
        set(v) { field = v; invalidate() }

    private var level = 0f
    private var shown = 0f
    private val start = SystemClock.uptimeMillis()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val oval = RectF()
    private val shape = Path()
    private val body = Path().apply {
        moveTo(60f, 14f)
        cubicTo(92f, 14f, 106f, 32f, 106f, 62f)
        cubicTo(106f, 92f, 90f, 106f, 60f, 106f)
        cubicTo(30f, 106f, 14f, 92f, 14f, 62f)
        cubicTo(14f, 32f, 28f, 14f, 60f, 14f)
        close()
    }

    fun hear(rmsDb: Float) {
        level = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
    }

    override fun onDraw(c: Canvas) {
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        shown += (level - shown) * 0.25f
        // Everything is drawn on the 120-unit grid of the Pebble artwork, then scaled to the view.
        val s = min(width, height) / 120f
        c.save()
        c.translate((width - 120f * s) / 2f, (height - 120f * s) / 2f)
        c.scale(s, s)

        when (mood) {
            Mood.LISTENING -> {
                fill.color = Look.accent
                fill.alpha = 90
                c.drawCircle(60f, 60f, 50f + 10f * shown + 2f * sin(t * 4f), fill)
                fill.alpha = 255
            }
            Mood.WORKING -> {
                fill.color = Look.ink
                c.drawCircle(60f + 54f * cos(t * 3f), 60f + 54f * sin(t * 3f), 4f, fill)
            }
            else -> {}
        }

        val bob = if (mood == Mood.IDLE || mood == Mood.HAPPY) 2.5f * sin(t * 2.4f) else 0f
        c.translate(0f, bob)
        if (mood == Mood.ASKING) {
            // A puzzled head tilt reads as "not sure, can you help?" rather than cross.
            c.rotate(-7f + 2f * sin(t * 1.6f), 60f, 60f)
        }
        fill.color = Look.accent
        c.drawPath(body, fill)
        fill.color = Look.cheek
        c.drawCircle(35f, 72f, 6f, fill)
        c.drawCircle(85f, 72f, 6f, fill)

        fill.color = Look.ink
        line.color = Look.ink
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
                eyes(c, 5f * cos(t * 2.3f), 3f * sin(t * 1.7f), 1f, blink(t))
                shape.reset()
                shape.moveTo(54f, 76f); shape.lineTo(66f, 76f)
                c.drawPath(shape, line)
            }
            Mood.IDLE -> {
                eyes(c, 2f * sin(t * 0.7f), 0f, 1f, blink(t))
                shape.reset()
                shape.moveTo(54f, 73f); shape.quadTo(60f, 80f, 66f, 73f)
                c.drawPath(shape, line)
            }
        }
        c.restore()
        postInvalidateOnAnimation()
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
        for ((w, color) in OUTLINE) {
            line.color = color
            line.strokeWidth = w
            c.drawPath(shape, line)
            fill.color = color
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
        line.color = Look.ink
        line.strokeWidth = 3.2f
        fill.color = Look.ink
    }

    // A short blink every few seconds keeps Pebble alive while it waits.
    private fun blink(t: Float): Float {
        val phase = t % 4.2f
        return if (phase < 0.16f) 1f - sin(phase / 0.16f * Math.PI.toFloat()) * 0.9f else 1f
    }

    private fun eyes(c: Canvas, dx: Float, dy: Float, size: Float, open: Float) {
        for (x in floatArrayOf(46f, 74f)) {
            oval.set(x + dx - 5f * size, 58f + dy - 7f * size * open, x + dx + 5f * size, 58f + dy + 7f * size * open)
            c.drawOval(oval, fill)
        }
    }

    private companion object {
        val OUTLINE = listOf(7f to Look.white, 3.8f to Look.ink)
    }
}
