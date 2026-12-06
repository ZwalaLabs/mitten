package dev.irona.hands

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue

object Look {
    val paper = Color.parseColor("#F7F3EC")
    val well = Color.parseColor("#ECE5D9")
    val line = Color.parseColor("#DDD4C5")
    val ink = Color.parseColor("#1E1C19")
    val soft = Color.parseColor("#776F65")
    val accent = Color.parseColor("#FF6A3D")
    val cheek = Color.parseColor("#FFB199")
    val drop = Color.parseColor("#7CC8FF")
    val white = Color.WHITE

    fun dp(ctx: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    fun pill(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun sheet(ctx: Context) = GradientDrawable().apply {
        setColor(paper)
        val r = dp(ctx, 28f).toFloat()
        cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
    }
}
