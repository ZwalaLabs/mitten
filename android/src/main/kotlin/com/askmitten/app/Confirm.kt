package com.askmitten.app

import android.annotation.SuppressLint
import android.content.ContextWrapper
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ScrollView

// The one place anything is deleted: Mitten asks, the delete sits on top and "keep it" sits where a second tap lands.
@SuppressLint("ClickableViewAccessibility")
class Confirm(private val app: MittenActivity) : MittenActivity.Dismissable {
    // Wrapped, it keeps the main sizes over any page, since this is a question to decide.
    private val c = ContextWrapper(app)
    private val head = Head(c).apply { eye.mood = PebbleView.Mood.ASKING }
    private val words = ScrollView(c).holding(head.view)
    private var action: (() -> Unit)? = null
    private var shownAt = 0L

    private val yes = c.button("yes", Btn.LINE) { decide(true) }.apply { filterTouchesWhenObscured = true }
    private val keep = c.button("keep it", Btn.PRIMARY) { decide(false) }.apply { filterTouchesWhenObscured = true }
    // Clearing many things at once takes the ink slide instead of a tap; "keep" goes quiet beside it.
    private val slide = Slide(c, ink = true).apply { onYes = { decide(true) } }
    private val keepQuiet = c.button("keep them", Btn.QUIET) { decide(false) }.apply { filterTouchesWhenObscured = true }
    // A step forward (turning something on) takes the filled button on top; not doing it is the outlined one below.
    private val go = c.button("continue", Btn.PRIMARY) { decide(true) }.apply { filterTouchesWhenObscured = true }
    private val skip = c.button("not now", Btn.LINE) { decide(false) }.apply { filterTouchesWhenObscured = true }

    private val scrim = View(c).apply {
        setBackgroundColor(Look.scrim)
        setOnClickListener { dismiss() }
        // "keep it" does the same for TalkBack; an unnamed full-screen button would only be in the way.
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val sheet = c.column {
        background = Look.sheet(c)
        // Takes the taps that miss a button, so they don't reach the scrim, without becoming a TalkBack stop that swallows the title.
        setOnTouchListener { _, _ -> true }
        addView(View(c).apply { background = c.box(Look.line, Radius.pill(Space.s4)) }, lp(c.dp(Space.s32), c.dp(Space.s4)) {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = c.dp(Space.s12)
            bottomMargin = c.dp(Space.s16)
        })
        addView(words, lp(weight = 1f))
        addView(yes, lp { topMargin = c.dp(Space.s24) })
        addView(slide, lp { topMargin = c.dp(Space.s24) })
        addView(keep, lp { topMargin = c.dp(Space.s12) })
        addView(keepQuiet, lp { topMargin = c.dp(Space.s12) })
        addView(go, lp { topMargin = c.dp(Space.s24) })
        addView(skip, lp { topMargin = c.dp(Space.s12) })
    }

    val view: FrameLayout = FrameLayout(c).apply {
        visibility = View.GONE
        addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setOnApplyWindowInsetsListener { _, insets -> insets.also { edges() } }
    }

    private fun edges() {
        // The words need his room more than he does.
        head.eye.visibility = if (c.large() || c.low()) View.GONE else View.VISIBLE
        // A margin, not the view's padding: the scrim still reaches under the status bar.
        sheet.layoutParams = (sheet.layoutParams as FrameLayout.LayoutParams).apply { topMargin = app.barTop }
        sheet.setPadding(c.dp(Space.s24), 0, c.dp(Space.s24), c.dp(Space.s24) + app.barBottom)
    }

    fun show(title: String, line: String, yesLabel: String, keepLabel: String = "keep it", slideToConfirm: Boolean = false, forward: Boolean = false, onYes: () -> Unit) {
        // Up from the Memory field, the keyboard would cover the sheet's buttons.
        app.currentFocus?.let {
            app.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0)
            it.clearFocus()
        }
        head.title.text = title
        head.line.text = line
        head.title.heading()
        if (Build.VERSION.SDK_INT >= 28) sheet.accessibilityPaneTitle = title
        yes.relabel(yesLabel)
        keep.relabel(keepLabel)
        keepQuiet.relabel(keepLabel)
        go.relabel(yesLabel)
        skip.relabel(keepLabel)
        go.visibility = if (forward) View.VISIBLE else View.GONE
        skip.visibility = go.visibility
        yes.visibility = if (slideToConfirm || forward) View.GONE else View.VISIBLE
        keep.visibility = yes.visibility
        slide.visibility = if (slideToConfirm) View.VISIBLE else View.GONE
        keepQuiet.visibility = slide.visibility
        if (slideToConfirm) slide.arm(yesLabel)
        action = onYes
        words.scrollTo(0, 0)
        edges()
        view.visibility = View.VISIBLE
        app.overlay = this
        app.shade(true)
        shownAt = SystemClock.uptimeMillis()
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(Motion.base).setInterpolator(Motion.ease())
        // Rises from just below the screen: its own height, measured before it is laid out.
        sheet.measure(View.MeasureSpec.makeMeasureSpec(app.root.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(app.root.height - app.barTop, View.MeasureSpec.AT_MOST))
        sheet.translationY = sheet.measuredHeight.toFloat()
        // Anchored to the bottom edge, so it eases in: a spring's overshoot would lift it off the edge.
        sheet.animate().translationY(0f).setDuration(Motion.slow).setInterpolator(Motion.ease())
    }

    private fun decide(yes: Boolean) {
        // A sheet that rises under a moving finger must not take that touch as an answer.
        if (SystemClock.uptimeMillis() - shownAt < 700) return
        val a = action
        dismiss()
        if (yes) a?.invoke()
    }

    override fun dismiss() {
        if (app.overlay === this) app.overlay = null
        action = null
        app.shade(false)
        scrim.animate().alpha(0f).setDuration(Motion.leave(Motion.base)).setInterpolator(Motion.ease())
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(Motion.leave(Motion.slow)).setInterpolator(Motion.ease())
            .withEndAction { if (app.overlay !== this) view.visibility = View.GONE }
    }
}
