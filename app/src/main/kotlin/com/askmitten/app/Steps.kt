package com.askmitten.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout

// The run's last three steps in plain words, newest at the bottom and largest.
class Steps(ctx: Context) : LinearLayout(ctx) {
    private var shown: List<String> = emptyList()

    init {
        orientation = VERTICAL
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        background = ctx.box(Look.card, Radius.card)
        setPadding(ctx.dp(Space.s12), ctx.dp(Space.s16), ctx.dp(Space.s16), ctx.dp(Space.s16))
    }

    fun reset() {
        shown = emptyList()
        removeAllViews()
    }

    fun show(steps: List<String>) {
        val list = steps.takeLast(3).ifEmpty { listOf("getting started") }
        if (list == shown) return
        val before = shown
        shown = list
        val moving = ValueAnimator.areAnimatorsEnabled() && isLaidOut && before.size == childCount
        val gone = shift(before, list)
        val tops = if (moving) (gone until before.size).associate { it - gone to getChildAt(it).top } else emptyMap()
        val leaving = if (moving) (0 until gone).map { getChildAt(it) } else emptyList()
        removeAllViews()
        list.forEachIndexed { i, s ->
            val now = i == list.lastIndex
            addView(context.row {
                gravity = Gravity.CENTER_VERTICAL
                addView(Dot(context, now, above = i > 0, below = !now), lp(context.dp(Space.s24), context.dp(Space.s32)) { marginEnd = context.dp(Space.s8) })
                addView(
                    if (now) context.text(Type.text16, s, Look.ink, Weight.strong) else context.text(Type.text14, s, Look.soft),
                    lp(0, WRAP_CONTENT, 1f),
                )
                maxLinesOf(this, now)
                if (list.size == 3 && i == 0) alpha = 0.55f
                // The live region reads only the newest step; the older ones were read as they arrived.
                if (!now) importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            })
        }
        if (moving) viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                viewTreeObserver.removeOnPreDrawListener(this)
                slide(tops, leaving)
                return true
            }
        })
    }

    // A new step rises into the bottom row, the others glide up, and the ones pushed out fade where they were.
    private fun slide(tops: Map<Int, Int>, leaving: List<View>) {
        for (i in 0 until childCount) {
            val row = getChildAt(i)
            val was = tops[i]
            val target = row.alpha
            if (was != null) row.translationY = (was - row.top).toFloat()
            else {
                row.translationY = context.dp(Motion.rise).toFloat()
                row.alpha = 0f
            }
            row.animate().translationY(0f).alpha(target).setDuration(Motion.base).setInterpolator(Motion.ease())
        }
        leaving.forEach { old ->
            overlay.add(old)
            old.animate().alpha(0f).setDuration(Motion.leave(Motion.base)).setInterpolator(Motion.ease()).withEndAction { overlay.remove(old) }
        }
    }

    private fun maxLinesOf(row: LinearLayout, now: Boolean) {
        (row.getChildAt(1) as android.widget.TextView).apply {
            maxLines = if (now) 2 else 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
    }

    private class Dot(ctx: Context, val now: Boolean, val above: Boolean, val below: Boolean) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var halo = 56
        private var breath: ValueAnimator? = null

        // The current dot's halo breathes between 22% and 8% once per Motion.loop; with animations off it holds at 22%.
        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            if (!now || !ValueAnimator.areAnimatorsEnabled()) return
            breath = ValueAnimator.ofInt(56, 20).apply {
                duration = Motion.loop / 2
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                addUpdateListener { halo = it.animatedValue as Int; invalidate() }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            breath?.cancel()
            breath = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val x = width / 2f
            val y = height / 2f
            paint.color = Look.line
            paint.strokeWidth = Border.strong * d
            if (above) c.drawLine(x, 0f, x, y, paint)
            if (below) c.drawLine(x, y, x, height.toFloat(), paint)
            if (now) {
                paint.color = Look.accent
                paint.alpha = halo
                c.drawCircle(x, y, Space.s16 / 2f * d, paint)
                paint.alpha = 255
            }
            c.drawCircle(x, y, Space.s8 / 2f * d, paint)
        }
    }

    companion object {
        // How many rows the list moved up (0 when it only grew). Rows are matched by place, not by their words, since a
        // step can repeat.
        fun shift(before: List<String>, after: List<String>): Int =
            (0..before.size).first { k -> after.take(before.size - k) == before.drop(k) }
    }
}
