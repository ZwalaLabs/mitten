package com.askmitten.app

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo

// The switch: 52 × 32 drawn, 48 tall to touch. It only reports a change; the caller decides what it means.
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
            duration = Look.MOVE
            interpolator = Look.move()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(context.dp(52f), context.dp(48f))

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val top = (height - 32 * d) / 2f
        rect.set(d, top + d, width - d, top + 31 * d)
        paint.style = Paint.Style.FILL
        paint.color = Look.ink
        paint.alpha = (255 * t).toInt()
        c.drawRoundRect(rect, 15 * d, 15 * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * d
        paint.color = Look.line
        paint.alpha = (255 * (1 - t)).toInt()
        c.drawRoundRect(rect, 15 * d, 15 * d, paint)
        paint.style = Paint.Style.FILL
        paint.alpha = 255
        paint.color = argb.evaluate(t, Look.soft, Look.paper) as Int
        val r = (10 + 2 * t) * d
        val x = (16 + 20 * t) * d
        c.drawCircle(x, height / 2f, r, paint)
    }

    override fun getAccessibilityClassName(): CharSequence = "android.widget.Switch"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = true
        info.isChecked = on
    }
}
