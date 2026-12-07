package com.askmitten.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout

// The run's last three steps in plain words, newest at the bottom and largest.
class Steps(ctx: Context) : LinearLayout(ctx) {
    private var shown: List<String> = emptyList()

    init {
        orientation = VERTICAL
        background = ctx.box(Look.card, 22f)
        setPadding(ctx.dp(13f), ctx.dp(16f), ctx.dp(16f), ctx.dp(16f))
    }

    fun show(steps: List<String>) {
        val list = steps.takeLast(3).ifEmpty { listOf("getting started") }
        if (list == shown) return
        shown = list
        removeAllViews()
        list.forEachIndexed { i, s ->
            val now = i == list.lastIndex
            addView(context.row {
                gravity = Gravity.CENTER_VERTICAL
                addView(Dot(context, now, above = i > 0, below = !now), lp(context.dp(19f), if (now) context.dp(36f) else context.dp(30f)) { marginEnd = context.dp(9f) })
                addView(
                    if (now) context.text(Look.Type.LABEL, s) else context.text(Look.Type.SMALL, s, Look.soft),
                    lp(0, WRAP_CONTENT, 1f),
                )
                maxLinesOf(this, now)
                if (list.size == 3 && i == 0) alpha = 0.55f
            })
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

        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val x = width / 2f
            val y = height / 2f
            paint.color = Look.line
            paint.strokeWidth = 2 * d
            if (above) c.drawLine(x, 0f, x, y, paint)
            if (below) c.drawLine(x, y, x, height.toFloat(), paint)
            if (now) {
                paint.color = Look.accent
                paint.alpha = 56
                c.drawCircle(x, y, 9.5f * d, paint)
                paint.alpha = 255
            }
            c.drawCircle(x, y, 4.5f * d, paint)
        }
    }
}
