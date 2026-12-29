package com.askmitten.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.Layout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.BreakIterator

fun Context.dp(v: Float) = Look.dp(this, v)

val Context.texts get() = (this as? MittenActivity)?.texts ?: Texts.MAIN

fun Context.large() = resources.configuration.fontScale >= 1.5f
fun Context.low() = resources.configuration.screenHeightDp < 480

fun Context.text(t: Text, s: CharSequence = "", color: Int = Look.ink, weight: Int = Weight.text) = TextView(this).apply {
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

// What may outgrow the screen: given a weight, it gives up height and scrolls, so the buttons beside it stay on screen.
fun <T : ScrollView> T.holding(v: View) = apply {
    isVerticalFadingEdgeEnabled = true
    setFadingEdgeLength(context.dp(Space.s24))
    isScrollbarFadingEnabled = false
    defaultFocusHighlightEnabled = false
    addView(v)
}

// The stock focus highlight is a grey rectangle over our rounded shapes; a keyboard user gets a rounded Tangerine ring instead.
fun View.ring(radius: Float = Radius.card): View {
    defaultFocusHighlightEnabled = false
    foreground = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), Look.pill(0, context.dp(radius).toFloat(), context.dp(Border.strong), Look.accent))
    }
    return this
}

// A press shrinks the control a little and lets it spring back, so a tap feels taken without a ripple. Buttons and
// chips also square off from a pill to the inner radius while held.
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
                v.animate().scaleX(Motion.pressScale).scaleY(Motion.pressScale).setDuration(Motion.fast).setInterpolator(Motion.ease())
                cornerTo(context.dp(Radius.inner).toFloat(), Motion.fast, Motion.ease())
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().scaleX(1f).scaleY(1f).setDuration(Motion.spring).setInterpolator(Motion.spring())
                cornerTo(round, Motion.spring, Motion.spring())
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
        startDelay = Motion.leave(Motion.spring)
        duration = Motion.base
        interpolator = Motion.ease()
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
    val tall = if (small) Size.buttonSmall else Size.button
    val fill = when (kind) {
        Btn.PRIMARY -> box(Look.ink, Radius.pill(tall))
        Btn.LINE -> Look.pill(0, dp(Radius.pill(tall)).toFloat(), dp(Border.hair), Look.ink)
        Btn.QUIET -> box(Look.well, Radius.pill(tall))
    }
    // A small button still draws 32 dp tall but takes touches across 48.
    val inset = dp((Size.touch - tall) / 2f)
    background = if (small) InsetDrawable(fill, 0, inset, 0, inset) else fill
    val side = dp(if (small) Space.s16 else Space.s24)
    val ends = dp(if (small) Space.s12 else Space.s8)
    setPadding(side, ends, side, ends)
    minimumHeight = dp(Size.touch)
    icon?.let { addView(glyph(it, fg), lp(dp(Size.iconSmall), dp(Size.iconSmall)) { marginEnd = dp(Space.s8) }) }
    addView(text(if (small) texts.line else texts.row, label, fg, Weight.strong).apply { gravity = Gravity.CENTER })
    contentDescription = label
    // A hardware Enter that sends a task would otherwise land on a button once focus moves off the text box.
    isFocusable = false
    setOnClickListener { onClick() }
    pressable(morph = true)
}

fun Context.textButton(label: String, icon: Int, onClick: () -> Unit) = row {
    minimumHeight = dp(Size.touch)
    setPadding(dp(Space.s4), 0, dp(Space.s12), 0)
    addView(glyph(icon, Look.soft), lp(dp(Size.iconSmall), dp(Size.iconSmall)) { marginEnd = dp(Space.s8) })
    addView(text(texts.row, label, Look.ink, Weight.strong))
    contentDescription = label
    setOnClickListener { onClick() }
    pressable()
}

// Drawn smaller (32) inside a field, where a 48 circle would fill it; the touch target stays 48 either way.
fun Context.round(icon: Int, label: String, color: Int = Look.well, tint: Int = Look.ink, size: Float = Size.round, onClick: () -> Unit) = FrameLayout(this).apply {
    val glyphSize = if (size >= Size.round) Size.icon else Size.iconSmall
    val circle = FrameLayout(context).apply {
        background = box(color, Radius.pill(size))
        addView(glyph(icon, tint), FrameLayout.LayoutParams(dp(glyphSize), dp(glyphSize), Gravity.CENTER))
    }
    addView(circle, FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER))
    contentDescription = label
    isFocusable = false
    setOnClickListener { onClick() }
    pressable()
}

fun Context.chip(label: String, onClick: () -> Unit) = row {
    // Drawn 32 dp tall inside a 48 dp touch target; callers size it 48.
    val inset = dp((Size.touch - Size.chip) / 2f)
    background = InsetDrawable(Look.pill(Look.card, dp(Radius.pill(Size.chip)).toFloat(), dp(Border.hair), Look.line), 0, inset, 0, inset)
    setPadding(dp(Space.s12), 0, dp(Space.s12), 0)
    minimumHeight = dp(Size.touch)
    addView(text(texts.line, label).apply { maxLines = 1 })
    isFocusable = false
    setOnClickListener { onClick() }
    pressable(morph = true)
}

fun Context.tag(label: String, icon: Int? = null, warn: Boolean = false) = row {
    val fg = if (warn) Look.ember else Look.soft
    background = box(if (warn) Look.peach else Look.well, Radius.pill(Size.tag))
    setPadding(dp(Space.s8), 0, dp(Space.s12), 0)
    minimumHeight = dp(Size.tag)
    icon?.let { addView(glyph(it, fg), lp(dp(Size.iconSmall), dp(Size.iconSmall)) { marginEnd = dp(Space.s4) }) }
    addView(text(texts.line, label, fg))
}

fun Context.section(label: String) = text(texts.section, label, if (texts == Texts.SMALL) Look.soft else Look.ink, Weight.strong).apply {
    setPadding(dp(Space.s4), dp(Space.s24), dp(Space.s4), dp(texts.pad))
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

fun Context.note(s: String) = text(texts.line, s, Look.soft).apply { setPadding(dp(Space.s4), dp(Space.s16), dp(Space.s4), 0) }

fun Context.banner(s: String, action: View? = null) = row {
    gravity = Gravity.TOP
    background = box(Look.peach, Radius.inner)
    setPadding(dp(Space.s16), dp(Space.s12), dp(Space.s16), dp(Space.s12))
    addView(glyph(R.drawable.ic_alert, Look.ember), lp(dp(Size.iconSmall), dp(Size.iconSmall)) { marginEnd = dp(Space.s8); topMargin = dp(Space.s4) })
    addView(column {
        addView(text(texts.line, s))
        action?.let { addView(it, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = dp(Space.s4); bottomMargin = -dp((Size.touch - Size.buttonSmall) / 2f) }) }
    }, lp(0, WRAP_CONTENT, 1f))
}

fun Context.card(radius: Float = Radius.card, color: Int = Look.card) = column { background = box(color, radius) }

fun Context.ellipsized(t: Text, color: Int = Look.ink, weight: Int = Weight.text) = text(t, "", color, weight).apply {
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

fun topRounded(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
}

class Head(ctx: Context, lead: Boolean = false) {
    val eye = PebbleView(ctx)
    val title = Headline(ctx, lead = lead)
    val line = ctx.text(Type.text18, "", Look.soft).apply { balanced() }
    val view = ctx.column {
        addView(eye, lp(ctx.dp(Space.s64), ctx.dp(Space.s64)))
        addView(title, lp { topMargin = ctx.dp(Space.s12) })
        addView(line, lp { topMargin = ctx.dp(Space.s8) })
    }
}

class Headline(ctx: Context, words: CharSequence = "", lead: Boolean = false) : TextView(ctx) {
    var lead = lead
        set(v) {
            field = v
            fit()
        }
    // Read once, since the page after this one may use the other set while this one fades out.
    private val texts = ctx.texts
    private var step: Text? = null
    private var room = 0

    init {
        setTextColor(Look.ink)
        balanced()
        text = words
    }

    override fun onTextChanged(s: CharSequence, start: Int, before: Int, after: Int) {
        super.onTextChanged(s, start, before, after)
        fit()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) room = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        fit()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // The step for its length, or the first one below it that keeps every word whole. Typed only when the step changes,
    // since a new size asks for another layout.
    private fun fit() {
        val most = if (texts == Texts.SMALL) Type.text24 else Type.headline(length(), lead)
        val best = if (room <= 0) most else listOf(Type.text48, Type.text36, Type.text24, Type.text18).dropWhile { it !== most }.let { steps -> steps.firstOrNull(::whole) ?: steps.last() }
        if (best === step) return
        step = best
        Look.type(this, best, Weight.strong)
    }

    private fun whole(t: Text): Boolean {
        val ink = TextPaint(paint).apply {
            textSize = Look.px(context, t)
            letterSpacing = t.tracking
        }
        val s = text.toString()
        // Line breaks rather than spaces, which Japanese and Thai don't write.
        val breaks = BreakIterator.getLineInstance().apply { setText(s) }
        return generateSequence(breaks.first()) { breaks.next().takeIf { it != BreakIterator.DONE } }
            .zipWithNext().all { (from, to) -> ink.measureText(s.substring(from, to).trimEnd()) <= room }
    }
}

fun TextView.answer(s: CharSequence, weight: Int = Weight.text) {
    Look.type(this, Type.answer(s.length), weight)
    say(s)
}

// Even lines, so a short sentence never leaves one word alone on the last line.
@SuppressLint("WrongConstant")
fun TextView.balanced() {
    breakStrategy = Layout.BREAK_STRATEGY_BALANCED
}

enum class Mark { GOOD, STOPPED, WARN, QUIET }

fun Context.mark(kind: Mark) = FrameLayout(this).apply {
    background = box(if (kind == Mark.WARN) Look.peach else Look.well, Radius.pill(Size.round))
    val (res, tint) = when (kind) {
        Mark.GOOD -> R.drawable.ic_check to Look.good
        Mark.STOPPED -> R.drawable.ic_stop to Look.ink
        Mark.WARN -> R.drawable.ic_alert to Look.ember
        Mark.QUIET -> R.drawable.ic_clock to Look.soft
    }
    addView(glyph(res, tint), FrameLayout.LayoutParams(dp(Size.icon), dp(Size.icon), Gravity.CENTER))
}

fun Context.groupRow(lead: View?, title: String, line: CharSequence, lineColor: Int = Look.soft, trailing: View? = null) = row {
    val small = texts == Texts.SMALL
    minimumHeight = dp(if (small) Size.touch else Size.round + 2 * Space.s12)
    setPadding(0, dp(texts.pad), 0, dp(texts.pad))
    lead?.let { addView(it, lp(dp(Size.round), dp(Size.round)) { marginEnd = dp(Space.s16) }) }
    // A button, a tag or a value that would leave the words less than about 20 characters goes under them.
    val least = if (small) Space.s128 * resources.configuration.fontScale else 200f
    val under = (trailing is TextView || trailing is LinearLayout) && line.isNotEmpty() && trailing!!.run {
        measure(0, 0)
        val taken = 2 * Space.s32 + Space.s12 + if (lead == null) 0f else Size.round + Space.s16
        dp(resources.configuration.screenWidthDp - taken) - measuredWidth < dp(least)
    }
    // Read as one item; a tappable row already groups its words itself, so then the column steps aside.
    addView(object : LinearLayout(context) {
        override fun isScreenReaderFocusable() = !(parent as View).isClickable
    }.apply {
        orientation = LinearLayout.VERTICAL
        addView(text(texts.row, title, Look.ink, Weight.strong))
        if (line.isNotEmpty()) addView(text(texts.line, line, lineColor))
        if (under) addView(trailing, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = dp(Space.s4) })
    }, lp(0, WRAP_CONTENT, 1f))
    if (!under) trailing?.let { addView(it, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = dp(Space.s12) }) }
}

fun Context.group(rows: List<View>) = card().apply {
    val ends = dp(if (texts == Texts.SMALL) Space.s4 else 0f)
    setPadding(dp(Space.s16), ends, dp(Space.s16), ends)
    rows.forEachIndexed { i, r ->
        if (i > 0) addView(View(context).apply { setBackgroundColor(Look.line) }, lp(MATCH_PARENT, dp(Border.hair)))
        addView(r)
    }
}

fun LinearLayout.relabel(s: String) {
    (getChildAt(childCount - 1) as TextView).text = s
    contentDescription = s
}
