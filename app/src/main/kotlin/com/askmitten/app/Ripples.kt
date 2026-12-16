package com.askmitten.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.min

// Rings that leave Pebble while the user speaks, and a halo that swells with their voice.
class Ripples(ctx: Context) : View(ctx) {
    // Where the rings start, in px from the centre: Pebble's edge.
    var inner = 0f

    var active = false
        set(v) {
            field = v
            if (!v) level = 0f
            invalidate()
        }

    private var level = 0f
    private var shown = 0f
    private var lastRing = 0L
    private val rings = ArrayList<Long>()
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun hear(rmsDb: Float) {
        level = ((rmsDb + 2f) / 12f).coerceIn(0f, 1f)
        if (!ValueAnimator.areAnimatorsEnabled()) invalidate()
    }

    override fun onDraw(c: Canvas) {
        val moving = ValueAnimator.areAnimatorsEnabled()
        val now = SystemClock.uptimeMillis()
        shown = if (moving) shown + (level - shown) * 0.2f else level
        val cx = width / 2f
        val cy = height / 2f
        val outer = min(width, height) / 2f
        val span = outer - inner
        halo.color = Look.accent
        halo.alpha = (28 + 70 * shown).toInt()
        c.drawCircle(cx, cy, inner + span * (0.08f + 0.3f * shown), halo)
        if (moving && active && shown > SPEAKING && now - lastRing > RING_GAP_MS) {
            rings += now
            lastRing = now
        }
        ring.color = Look.accent
        val it = rings.iterator()
        while (it.hasNext()) {
            val p = (now - it.next()) / RING_MS.toFloat()
            if (p >= 1f) { it.remove(); continue }
            val eased = 1f - (1f - p) * (1f - p)
            ring.alpha = (190 * (1f - p)).toInt()
            ring.strokeWidth = Look.dp(context, 3f) * (1f - p) + Look.dp(context, 1f)
            c.drawCircle(cx, cy, inner + span * eased, ring)
        }
        if (moving && (active || rings.isNotEmpty())) postInvalidateOnAnimation()
    }

    private companion object {
        const val SPEAKING = 0.12f
        const val RING_GAP_MS = 420L
        const val RING_MS = 1400L
    }
}
