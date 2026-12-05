package dev.irona.hands

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class EyeView(ctx: Context) : View(ctx) {
    enum class Mood { IDLE, LISTENING, WORKING, ASKING, HAPPY }

    var mood = Mood.IDLE
        set(v) { field = v; invalidate() }

    private var level = 0f
    private var shown = 0f
    private val start = SystemClock.uptimeMillis()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val oval = RectF()
    private val caret = Path()

    fun hear(rmsDb: Float) {
        level = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
    }

    override fun onDraw(c: Canvas) {
        val t = (SystemClock.uptimeMillis() - start) / 1000f
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f * 0.74f
        shown += (level - shown) * 0.25f

        when (mood) {
            Mood.LISTENING -> {
                fill.color = Look.tangerine
                fill.alpha = 70
                c.drawCircle(cx, cy, r * (1.08f + 0.28f * shown + 0.03f * sin(t * 4f)), fill)
                fill.alpha = 255
            }
            Mood.WORKING -> {
                stroke.color = Look.tangerine
                stroke.strokeWidth = r * 0.1f
                val rr = r * 1.2f
                oval.set(cx - rr, cy - rr, cx + rr, cy + rr)
                c.drawArc(oval, t * 300f, 90f, false, stroke)
            }
            Mood.ASKING -> {
                fill.color = Look.tangerine
                c.drawCircle(cx + r * 0.78f, cy - r * 0.78f, r * 0.2f, fill)
            }
            else -> {}
        }

        fill.color = Look.ink
        c.drawCircle(cx, cy, r, fill)

        if (mood == Mood.HAPPY) {
            stroke.color = Look.white
            stroke.strokeWidth = r * 0.16f
            stroke.strokeJoin = Paint.Join.ROUND
            val a = r * 0.4f
            caret.reset()
            caret.moveTo(cx - a, cy + a * 0.38f)
            caret.lineTo(cx, cy - a * 0.38f)
            caret.lineTo(cx + a, cy + a * 0.38f)
            c.drawPath(caret, stroke)
            return
        }

        // A short blink every few seconds keeps the character alive while idle.
        val phase = t % 4.2f
        val blink = if (phase < 0.16f) 1f - sin(phase / 0.16f * Math.PI.toFloat()) * 0.92f else 1f
        val wide = if (mood == Mood.ASKING) 1.12f else 1f
        val ew = r * 0.62f * wide
        val eh = r * 0.62f * wide * blink
        fill.color = Look.white
        oval.set(cx - ew, cy - eh, cx + ew, cy + eh)
        c.drawOval(oval, fill)

        val (px, py) = when (mood) {
            Mood.LISTENING -> 0f to -r * (0.1f + 0.08f * shown)
            Mood.WORKING -> r * 0.24f * cos(t * 2.3f) to r * 0.14f * sin(t * 1.7f)
            Mood.ASKING -> 0f to 0f
            else -> r * 0.12f * sin(t * 0.7f) to r * 0.05f * sin(t * 1.1f)
        }
        val pr = r * 0.3f * (if (mood == Mood.LISTENING) 1f + 0.15f * shown else 1f)
        if (eh > pr * 0.5f) {
            fill.color = Look.ink
            c.drawCircle(cx + px, cy + py * blink, min(pr, max(eh - 2f, 0f)), fill)
            fill.color = Look.white
            c.drawCircle(cx + px - pr * 0.32f, cy + py * blink - pr * 0.32f, pr * 0.26f, fill)
        }
        postInvalidateOnAnimation()
    }
}
