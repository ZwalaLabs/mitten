package com.askmitten.app

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

// The switch: 48 × 32 drawn, 48 tall to touch. It only reports a change; the caller decides what it means.
class Toggle(ctx: Context) : View(ctx) {
    var on = true
        private set
    var onChange: ((Boolean) -> Unit)? = null

    private var t = 1f
    private var anim: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val argb = ArgbEvaluator()

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener {
            set(!on, true)
            onChange?.invoke(on)
        }
    }

    fun set(value: Boolean, animate: Boolean = false) {
        if (value == on && anim == null) return
        on = value
        anim?.cancel()
        anim = null
        val to = if (value) 1f else 0f
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) {
            t = to
            invalidate()
            return
        }
        anim = ValueAnimator.ofFloat(t, to).apply {
            duration = Motion.fast
            interpolator = Motion.ease()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(context.dp(WIDE), context.dp(Size.touch))

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        // The track's border is drawn inside its edge, so its stroke sits half a border in.
        val edge = Border.strong / 2f * d
        val top = (height - TALL * d) / 2f
        rect.set(edge, top + edge, width - edge, top + TALL * d - edge)
        val round = rect.height() / 2f
        paint.style = Paint.Style.FILL
        paint.color = Look.ink
        paint.alpha = (255 * t).toInt()
        c.drawRoundRect(rect, round, round, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = Border.strong * d
        paint.color = Look.line
        paint.alpha = (255 * (1 - t)).toInt()
        c.drawRoundRect(rect, round, round, paint)
        paint.style = Paint.Style.FILL
        paint.alpha = 255
        paint.color = argb.evaluate(t, Look.soft, Look.paper) as Int
        // The knob grows from 16 off to 24 on as it crosses to the other end.
        val r = (KNOB_OFF + (KNOB_ON - KNOB_OFF) * t) / 2f * d
        val x = TALL / 2f * d + (WIDE - TALL) * t * d
        c.drawCircle(x, height / 2f, r, paint)
    }

    private companion object {
        const val WIDE = Space.s48
        const val TALL = Space.s32
        const val KNOB_ON = Space.s24
        const val KNOB_OFF = Space.s16
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = on
    }
}
