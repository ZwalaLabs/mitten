package com.askmitten.app

import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import kotlin.concurrent.thread

class PrivateAppsScreen(app: MittenActivity) : PageScreen(app) {
    private val field = EditText(c).apply {
        hint = "find an app"
        Look.type(this, c.texts.row, Weight.strong)
        setTextColor(Look.ink)
        setHintTextColor(Look.soft)
        background = c.box(Look.well, Radius.pill(Size.input))
        minimumHeight = c.dp(Size.input)
        setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s16), c.dp(Space.s12))
        inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_ACTION_DONE
        visibility = View.GONE
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = find()
        })
    }
    private val list = c.column()
    private val none = c.note("no app by that name.").apply { visibility = View.GONE }
    private var drawn = emptySet<String>()
    private var rows = emptyList<Pair<String, View>>()

    init {
        title("apps i stay out of", "turn one on, and i won't open it, look at it or read its notifications.")
        body.addView(field, lp { topMargin = c.dp(Space.s16) })
        body.addView(list, lp { topMargin = c.dp(Space.s16) })
        body.addView(none)
        body.addView(c.note("i may still see what they show in other places, like the notification shade, a widget, another app or a website."))
    }

    // Off the main thread, as each app's name and icon is read from its own package.
    override fun refresh() {
        thread(name = "mitten-apps") {
            val apps = PrivateApps.all(c)
            val now = apps.map { it.pkg }.toSet()
            if (now == drawn) return@thread
            val icons = apps.map { c.appIcon(it.pkg, Size.round, Radius.row) }
            view.post {
                drawn = now
                rows = apps.zip(icons) { a, icon -> a.label to c.groupRow(icon, a.label, "", trailing = toggle(a)) }
                field.visibility = if (rows.size > MANY) View.VISIBLE else View.GONE
                find()
            }
        }
    }

    private fun toggle(a: PrivateApps.App) = Toggle(c).apply {
        set(Gate.isPrivate(a.pkg))
        contentDescription = a.label
        onChange = { PrivateApps.set(c, a.pkg, it) }
    }

    private fun find() {
        val shown = rows.filter { it.first.contains(field.text.trim(), ignoreCase = true) }.map { it.second }
        (list.getChildAt(0) as? LinearLayout)?.removeAllViews()
        list.removeAllViews()
        if (shown.isNotEmpty()) list.addView(c.group(shown))
        none.visibility = if (shown.isEmpty() && rows.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private companion object {
        // About two screens of rows.
        const val MANY = 20
    }
}
