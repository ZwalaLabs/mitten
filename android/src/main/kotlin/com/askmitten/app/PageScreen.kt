package com.askmitten.app

import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

// Every page below Home: a back button, an optional action on the right, a title, then the page's own rows.
abstract class PageScreen(app: MittenActivity, protected val action: View? = null) : Screen(app) {
    protected val c = app
    val content: LinearLayout = c.column { setPadding(c.dp(Space.s16), 0, c.dp(Space.s16), 0); clipToPadding = false }
    val body: LinearLayout = c.column()
    private val scroll = Pane(c).apply {
        // A fixed id lets Android keep the scroll position when choosing a look recreates the activity.
        id = R.id.page_scroll
        isVerticalScrollBarEnabled = false
        clipToPadding = false
        addView(content)
    }

    private var lift = 0
    // Rows scroll away under the status bar instead of behind the clock.
    private val scrim = View(c).apply { setBackgroundColor(Look.paper) }

    override val view: View = FrameLayout(c).apply {
        setBackgroundColor(Look.paper)
        addView(scroll)
        addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, 0))
    }

    init {
        val bar = c.row {
            minimumHeight = c.dp(Space.s64)
            addView(c.round(R.drawable.ic_back, "back") { app.back() }, lp(c.dp(Size.round), c.dp(Size.round)))
            addView(c.space(), lp(0, 1, 1f))
            action?.let { addView(it, lp(WRAP_CONTENT, WRAP_CONTENT)) }
        }
        content.addView(bar, lp())
        content.addView(body)
    }

    fun title(name: String, line: String? = null) {
        body.addView(Headline(c, name).apply {
            // A client's name in Arabic would otherwise sit against the other edge.
            gravity = Gravity.LEFT
            setPadding(c.dp(Space.s4), c.dp(Space.s8), c.dp(Space.s4), 0)
            heading()
        })
        // TalkBack reads a page's name as it arrives.
        if (Build.VERSION.SDK_INT >= 28) view.accessibilityPaneTitle = name
        line?.let { body.addView(c.text(c.texts.row, it, Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), 0) }) }
    }

    override fun inset(top: Int, bottom: Int) {
        scroll.setPadding(0, top, 0, bottom + c.dp(Space.s24))
        scrim.layoutParams = scrim.layoutParams.apply { height = top }
        if (bottom > lift) reveal()
        lift = bottom
    }

    // ScrollView only chases focus when its own size changes, and a keyboard inset changes only its padding.
    protected fun reveal() {
        scroll.post(::chase)
    }

    private fun chase() {
        val f = scroll.findFocus() ?: return
        val gap = c.dp(Space.s16)
        f.requestRectangleOnScreen(Rect(0, -gap, f.width, f.height + gap))
    }

    protected fun centred(v: View) = FrameLayout(c).apply { addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)) }
}

// Stock ScrollView counts its padding as visible, but here the top padding sits under the scrim and the bottom
// under the nav bar or keyboard, so focus and TalkBack moves would stop on rows the user can't see.
private class Pane(c: Context) : ScrollView(c) {
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int {
        val child = getChildAt(0) ?: return 0
        val top = scrollY + paddingTop
        val bottom = scrollY + height - paddingBottom
        val delta = when {
            rect.bottom > bottom && rect.top > top -> minOf(rect.bottom - bottom, rect.top - top)
            rect.top < top && rect.bottom < bottom -> maxOf(rect.top - top, rect.bottom - bottom)
            else -> 0
        }
        return delta.coerceIn(-scrollY, maxOf(0, child.bottom + paddingBottom - height - scrollY))
    }
}
