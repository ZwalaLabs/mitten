package com.askmitten.app

import android.annotation.SuppressLint
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout

// The one place anything is deleted: Mitten asks, the delete sits on top and "keep it" sits where a second tap lands.
@SuppressLint("ClickableViewAccessibility")
class Confirm(private val app: MittenActivity) : MittenActivity.Dismissable {
    private val c = app
    private val head = Head(c).apply { eye.mood = PebbleView.Mood.ASKING }
    private var action: (() -> Unit)? = null
    private var shownAt = 0L

    private val yes = c.button("yes", Btn.LINE) { decide(true) }.apply { filterTouchesWhenObscured = true }
    private val keep = c.button("keep it", Btn.PRIMARY) { decide(false) }.apply { filterTouchesWhenObscured = true }
    // Clearing many things at once takes the ink slide instead of a tap; "keep" goes quiet beside it.
    private val slide = Slide(c, ink = true).apply { onYes = { decide(true) } }
    private val keepQuiet = c.button("keep them", Btn.QUIET) { decide(false) }.apply { filterTouchesWhenObscured = true }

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
        addView(View(c).apply { background = c.box(Look.line, 2f) }, lp(c.dp(36f), c.dp(4f)) {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = c.dp(10f)
            bottomMargin = c.dp(18f)
        })
        addView(head.view)
        addView(yes, lp { topMargin = c.dp(24f) })
        addView(slide, lp { topMargin = c.dp(24f) })
        addView(keep, lp { topMargin = c.dp(10f) })
        addView(keepQuiet, lp { topMargin = c.dp(10f) })
    }

    val view: FrameLayout = FrameLayout(c).apply {
        visibility = View.GONE
        addView(scrim, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(sheet, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
    }

    fun show(title: String, line: String, yesLabel: String, keepLabel: String = "keep it", slideToConfirm: Boolean = false, onYes: () -> Unit) {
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
        yes.visibility = if (slideToConfirm) View.GONE else View.VISIBLE
        keep.visibility = yes.visibility
        slide.visibility = if (slideToConfirm) View.VISIBLE else View.GONE
        keepQuiet.visibility = slide.visibility
        if (slideToConfirm) slide.arm(yesLabel)
        action = onYes
        sheet.setPadding(c.dp(24f), 0, c.dp(24f), c.dp(24f) + app.barBottom)
        view.visibility = View.VISIBLE
        app.overlay = this
        app.shade(true)
        shownAt = SystemClock.uptimeMillis()
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(Look.QUICK).setInterpolator(Look.quick())
        sheet.translationY = c.dp(400f).toFloat()
        sheet.animate().translationY(0f).setDuration(Look.ENTER).setInterpolator(Look.enter())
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
        scrim.animate().alpha(0f).setDuration(Look.EXIT).setInterpolator(Look.exit())
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(Look.EXIT).setInterpolator(Look.exit())
            .withEndAction { if (app.overlay !== this) view.visibility = View.GONE }
    }
}
