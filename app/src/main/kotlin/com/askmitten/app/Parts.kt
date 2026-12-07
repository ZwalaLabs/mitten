package com.askmitten.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

fun Context.dp(v: Float) = Look.dp(this, v)

fun Context.text(t: Look.Type, s: CharSequence = "", color: Int = Look.ink, weight: Int = t.weight) = TextView(this).apply {
    Look.type(this, t, weight, color)
    text = s
}

// Live regions speak on every setText, even of the same words; the sheet re-renders on each step of a run.
fun TextView.say(s: CharSequence) {
    if (text.toString() != s.toString()) text = s
}

fun Context.glyph(res: Int, color: Int) = ImageView(this).apply {
    setImageResource(res)
    imageTintList = ColorStateList.valueOf(color)
    scaleType = ImageView.ScaleType.FIT_CENTER
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

fun Context.box(color: Int, radius: Float) = Look.pill(color, dp(radius).toFloat())

fun lp(w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT, weight: Float = 0f, block: LinearLayout.LayoutParams.() -> Unit = {}) =
    LinearLayout.LayoutParams(w, h, weight).apply(block)

fun Context.row(block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    block()
}

fun Context.column(block: LinearLayout.() -> Unit = {}) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    block()
}

fun Context.space() = View(this)

// The stock focus highlight is a grey rectangle over our rounded shapes; a keyboard user gets a rounded Tangerine ring instead.
fun View.ring(radius: Float = 24f): View {
    defaultFocusHighlightEnabled = false
    foreground = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), Look.pill(0, context.dp(radius).toFloat(), context.dp(2f), Look.accent))
    }
    return this
}

// A press shrinks the control a little and lets it spring back, so a tap feels taken without a ripple. Buttons and
// chips also square off from a pill to 16 dp while held.
@SuppressLint("ClickableViewAccessibility")
fun View.pressable(morph: Boolean = false): View {
    ring()
    val shape = if (morph) (background as? GradientDrawable ?: (background as? InsetDrawable)?.drawable as? GradientDrawable)?.mutate() as? GradientDrawable else null
    val round = shape?.cornerRadius ?: 0f
    var corner: ValueAnimator? = null
    fun cornerTo(r: Float, ms: Long, how: TimeInterpolator) {
        shape ?: return
        corner?.cancel()
        corner = ValueAnimator.ofFloat(shape.cornerRadius, r).apply {
            duration = ms
            interpolator = how
            addUpdateListener { shape.cornerRadius = it.animatedValue as Float }
            start()
        }
    }
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(Look.QUICK).setInterpolator(Look.quick())
                cornerTo(context.dp(16f).toFloat(), Look.QUICK, Look.quick())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().scaleX(1f).scaleY(1f).setDuration(Look.POP).setInterpolator(Look.pop())
                cornerTo(round, Look.POP, Look.pop())
            }
        }
        false
    }
    return this
}

// A forgotten card shrinks away once the confirm sheet has gone, and only then is it deleted, so the list rebuilds
// without it in the same frame.
fun View.collapse(then: () -> Unit) {
    if (!ValueAnimator.areAnimatorsEnabled() || !isLaidOut) return then()
    val params = layoutParams as ViewGroup.MarginLayoutParams
    val tall = height
    val gap = params.bottomMargin
    ValueAnimator.ofFloat(1f, 0f).apply {
        startDelay = Look.EXIT
        duration = Look.MOVE
        interpolator = Look.move()
        addUpdateListener {
            val f = it.animatedValue as Float
            params.height = (tall * f).toInt()
            params.bottomMargin = (gap * f).toInt()
            alpha = f
            requestLayout()
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = then()
        })
        start()
    }
}

enum class Btn { PRIMARY, LINE, QUIET }

fun Context.button(label: String, kind: Btn, icon: Int? = null, small: Boolean = false, onClick: () -> Unit) = row {
    gravity = Gravity.CENTER
    val fg = if (kind == Btn.PRIMARY) Look.paper else Look.ink
    val fill = when (kind) {
        Btn.PRIMARY -> box(Look.ink, 26f)
        Btn.LINE -> Look.pill(0, dp(26f).toFloat(), dp(1.5f), Look.ink)
        Btn.QUIET -> box(Look.well, 26f)
    }
    // A small button still draws 36 dp tall but takes touches across 48.
    background = if (small) InsetDrawable(fill, 0, dp(6f), 0, dp(6f)) else fill
    setPadding(dp(if (small) 16f else 24f), 0, dp(if (small) 16f else 24f), 0)
    minimumHeight = dp(if (small) 48f else 52f)
    icon?.let { addView(glyph(it, fg), lp(dp(18f), dp(18f)) { marginEnd = dp(8f) }) }
    addView(text(if (small) Look.Type.SMALL else Look.Type.LABEL, label, fg, 600))
    contentDescription = label
    // A hardware Enter that sends a task would otherwise land on a button once focus moves off the text box.
    isFocusable = false
    setOnClickListener { onClick() }
    pressable(morph = true)
}

fun Context.textButton(label: String, icon: Int, onClick: () -> Unit) = row {
    minimumHeight = dp(48f)
    setPadding(dp(4f), 0, dp(12f), 0)
    addView(glyph(icon, Look.soft), lp(dp(18f), dp(18f)) { marginEnd = dp(10f) })
    addView(text(Look.Type.LABEL, label, Look.soft))
    contentDescription = label
    setOnClickListener { onClick() }
    pressable()
}

fun Context.round(icon: Int, label: String, color: Int = Look.well, tint: Int = Look.ink, onClick: () -> Unit) = FrameLayout(this).apply {
    val circle = FrameLayout(context).apply {
        background = box(color, 20f)
        addView(glyph(icon, tint), FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
    }
    addView(circle, FrameLayout.LayoutParams(dp(40f), dp(40f), Gravity.CENTER))
    contentDescription = label
    isFocusable = false
    setOnClickListener { onClick() }
    pressable()
}

fun Context.chip(label: String, icon: Int? = null, onClick: () -> Unit) = row {
    // Drawn 38 dp tall inside a 48 dp touch target; callers size it 48.
    background = InsetDrawable(Look.pill(Look.card, dp(19f).toFloat(), dp(1f), Look.line), 0, dp(5f), 0, dp(5f))
    setPadding(dp(14f), 0, dp(14f), 0)
    minimumHeight = dp(48f)
    icon?.let { addView(glyph(it, Look.ink), lp(dp(16f), dp(16f)) { marginEnd = dp(6f) }) }
    addView(text(Look.Type.SMALL, label).apply { maxLines = 1 })
    isFocusable = false
    setOnClickListener { onClick() }
    pressable(morph = true)
}

fun Context.tag(label: String, icon: Int? = null, warn: Boolean = false) = row {
    val fg = if (warn) Look.ember else Look.ink
    background = box(if (warn) Look.peach else Look.well, 14f)
    setPadding(dp(8f), 0, dp(10f), 0)
    minimumHeight = dp(28f)
    icon?.let { addView(glyph(it, fg), lp(dp(16f), dp(16f)) { marginEnd = dp(6f) }) }
    addView(text(Look.Type.CAPTION, label, fg, 600))
}

fun Context.section(label: String) = text(Look.Type.CAPTION, label, Look.soft, 700).apply {
    setPadding(dp(4f), dp(24f), dp(4f), dp(10f))
    heading()
}

// TalkBack reads a title and its line as one item instead of two stops.
fun View.together() {
    if (Build.VERSION.SDK_INT >= 28) isScreenReaderFocusable = true
}

// TalkBack's heading navigation jumps between these; before Android 9 there is no heading flag to set.
fun View.heading() {
    if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
}

fun Context.note(s: String) = text(Look.Type.CAPTION, s, Look.soft).apply { setPadding(dp(4f), dp(14f), dp(4f), 0) }

fun Context.banner(s: String, action: View? = null) = row {
    gravity = Gravity.TOP
    background = box(Look.peach, 20f)
    setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
    addView(glyph(R.drawable.ic_alert, Look.ember), lp(dp(18f), dp(18f)) { marginEnd = dp(10f); topMargin = dp(1f) })
    addView(column {
        addView(text(Look.Type.SMALL, s))
        action?.let { addView(it, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = dp(4f); bottomMargin = -dp(6f) }) }
    }, lp(0, WRAP_CONTENT, 1f))
}

fun Context.card(radius: Float = 24f, color: Int = Look.card) = column { background = box(color, radius) }

fun Context.ellipsized(t: Look.Type, color: Int = Look.ink, weight: Int = t.weight) = text(t, "", color, weight).apply {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

// Rounds only the top corners and still clips, which a rounded-corner background alone cannot do before Android 11.
fun View.clipTop(radius: Float) {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height + radius.toInt(), radius)
    }
    clipToOutline = true
}

fun topRounded(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
}

class Head(ctx: Context) {
    val eye = PebbleView(ctx)
    val title = ctx.text(Look.Type.VOICE)
    val line = ctx.text(Look.Type.BODY, "", Look.soft)
    val words = ctx.column {
        addView(title)
        addView(line, lp { topMargin = ctx.dp(4f) })
    }
    val view = ctx.row {
        gravity = Gravity.TOP
        addView(eye, lp(ctx.dp(76f), ctx.dp(76f)) { marginEnd = ctx.dp(14f) })
        addView(words, lp(0, WRAP_CONTENT, 1f) { topMargin = ctx.dp(10f) })
    }
}

enum class Mark { GOOD, STOPPED, WARN, QUIET }

fun Context.mark(kind: Mark) = FrameLayout(this).apply {
    background = box(if (kind == Mark.WARN) Look.peach else Look.well, 20f)
    val (res, tint) = when (kind) {
        Mark.GOOD -> R.drawable.ic_check to Look.good
        Mark.STOPPED -> R.drawable.ic_stop to Look.ink
        Mark.WARN -> R.drawable.ic_alert to Look.ember
        Mark.QUIET -> R.drawable.ic_clock to Look.soft
    }
    addView(glyph(res, tint), FrameLayout.LayoutParams(dp(20f), dp(20f), Gravity.CENTER))
}

fun Context.groupRow(lead: View?, title: String, line: CharSequence, lineColor: Int = Look.soft, trailing: View? = null) = row {
    minimumHeight = dp(68f)
    setPadding(0, dp(12f), 0, dp(12f))
    lead?.let { addView(it, lp(dp(40f), dp(40f)) { marginEnd = dp(14f) }) }
    // Read as one item; a tappable row already groups its words itself, so then the column steps aside.
    addView(object : LinearLayout(context) {
        override fun isScreenReaderFocusable() = !(parent as View).isClickable
    }.apply {
        orientation = LinearLayout.VERTICAL
        addView(text(Look.Type.LABEL, title))
        if (line.isNotEmpty()) addView(text(Look.Type.CAPTION, line, lineColor))
    }, lp(0, WRAP_CONTENT, 1f))
    trailing?.let { addView(it, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = dp(12f) }) }
}

fun Context.group(rows: List<View>) = card().apply {
    setPadding(dp(16f), 0, dp(16f), 0)
    rows.forEachIndexed { i, r ->
        if (i > 0) addView(View(context).apply { setBackgroundColor(Look.line) }, lp(MATCH_PARENT, dp(1f)))
        addView(r)
    }
}

fun LinearLayout.relabel(s: String) {
    (getChildAt(childCount - 1) as TextView).text = s
    contentDescription = s
}
