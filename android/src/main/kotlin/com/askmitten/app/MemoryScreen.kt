package com.askmitten.app

import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

class MemoryScreen(app: MittenActivity) : PageScreen(app) {
    private val notes = c.column()
    private val empty = c.column {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(c.dp(Space.s16), c.dp(Space.s48), c.dp(Space.s16), c.dp(Space.s24))
        addView(PebbleView(c), lp(c.dp(Space.s96), c.dp(Space.s96)) { bottomMargin = c.dp(Space.s24) })
        addView(c.text(Type.text24, "nothing yet.", Look.ink, Weight.strong).apply { gravity = Gravity.CENTER })
        addView(c.text(Type.text16, "tell me “i'm vegetarian” and i'll keep it for next time. i say so when i do.", Look.soft).apply {
            gravity = Gravity.CENTER
            maxWidth = c.dp(Space.s256)
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8) })
    }
    private val field = EditText(c).apply {
        hint = "add something to remember…"
        Look.type(this, Type.text16)
        setTextColor(Look.ink)
        setHintTextColor(Look.soft)
        background = null
        imeOptions = EditorInfo.IME_ACTION_DONE
        inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT
        // Wraps at a large font instead of scrolling sideways, and the keyboard still offers done. Must follow inputType, which resets single-line.
        maxLines = 3
        setHorizontallyScrolling(false)
        filters = arrayOf(InputFilter.LengthFilter(Memory.MAX_TEXT))
        setPadding(0, c.dp(Space.s12), c.dp(Space.s8), c.dp(Space.s12))
        setOnEditorActionListener { _, id, e ->
            val enter = id == EditorInfo.IME_ACTION_DONE || (e?.keyCode == KeyEvent.KEYCODE_ENTER && e.action == KeyEvent.ACTION_DOWN)
            enter.also { if (it) add() }
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = warn()
        })
    }
    private val send = c.round(R.drawable.ic_send, "remember it", Look.ink, Look.paper) { add() }
    private val pill = c.row {
        background = c.box(Look.well, Radius.pill(Size.input))
        minimumHeight = c.dp(Size.input)
        setPadding(c.dp(Space.s16), 0, 0, 0)
        addView(c.glyph(R.drawable.ic_plus, Look.soft), lp(c.dp(Size.icon), c.dp(Size.icon)) { marginEnd = c.dp(Space.s12) })
        addView(field, lp(0, WRAP_CONTENT, 1f))
        addView(send, lp(c.dp(Size.round), c.dp(Size.round)) { marginEnd = c.dp((Size.input - Size.round) / 2f) })
    }
    private val secret = c.text(Type.text14, "i don't keep passwords, codes or card numbers.", Look.ember).apply { setPadding(c.dp(Space.s16), c.dp(Space.s8), c.dp(Space.s4), 0) }
    private val full = c.note("i can hold ${Memory.MAX} things. forget one to add another.")
    private val forgetAll = c.textButton("forget everything", R.drawable.ic_trash) {
        val n = Memory.load(c).size
        app.confirm.show(
            "forget everything?", if (n == 1) "the one thing i remember will be gone for good. your skills and everything i do on my own stay." else "all $n things i remember will be gone for good. your skills and everything i do on my own stay.",
            if (n == 1) "slide to forget it" else "slide to forget all $n", if (n == 1) "keep it" else "keep them", slideToConfirm = true,
        ) { Memory.clear(c) }
    }
    private var drawn: List<Memory.Item>? = null
    private var day: LocalDate? = null

    init {
        title("memory", "only things you told me. i share them with the ai model while i work, so keep secrets out.")
        body.addView(notes, lp { topMargin = c.dp(Space.s12) })
        body.addView(centred(empty))
        body.addView(pill, lp { topMargin = c.dp(Space.s4) })
        body.addView(secret)
        body.addView(full)
        body.addView(forgetAll, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s16) })
        warn()
    }

    override fun refresh() {
        val items = Memory.load(c)
        val today = LocalDate.now()
        if (items == drawn && today == day) return
        drawn = items
        day = today
        notes.removeAllViews()
        items.forEach { notes.addView(note(it, today), lp { bottomMargin = c.dp(Space.s12) }) }
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        val room = items.size < Memory.MAX
        pill.visibility = if (room) View.VISIBLE else View.GONE
        full.visibility = if (room) View.GONE else View.VISIBLE
        forgetAll.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        warn()
    }

    private fun note(m: Memory.Item, today: LocalDate): View = c.row {
        val r = c.dp(Radius.card).toFloat()
        val tail = c.dp(Radius.r8).toFloat()
        background = GradientDrawable().apply {
            setColor(Look.card)
            cornerRadii = floatArrayOf(r, r, r, r, r, r, tail, tail)
        }
        setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s4), c.dp(Space.s12))
        addView(c.column {
            addView(c.text(Type.text16, m.text))
            addView(c.text(Type.text12, saved(m.at, today), Look.soft, Weight.strong), lp { topMargin = c.dp(Space.s4) })
            together()
        }, lp(0, WRAP_CONTENT, 1f) { marginEnd = c.dp(Space.s4) })
        addView(FrameLayout(c).apply {
            addView(c.glyph(R.drawable.ic_x, Look.soft), FrameLayout.LayoutParams(c.dp(Size.iconSmall), c.dp(Size.iconSmall), Gravity.CENTER))
            contentDescription = "forget “${m.text}”"
            setOnClickListener {
                val card = this@row
                app.confirm.show("forget this?", "“${m.text}”", "yes, forget it") { card.collapse { Memory.remove(c, m.id) } }
            }
            pressable()
        }, lp(c.dp(Size.touch), c.dp(Size.touch)))
    }

    private fun warn() {
        val looks = Memory.secret(Memory.clean(field.text.toString()))
        secret.visibility = if (looks && pill.visibility == View.VISIBLE) View.VISIBLE else View.GONE
        send.visibility = if (field.text.isNotBlank() && !looks) View.VISIBLE else View.INVISIBLE
    }

    // Typed here by the user, so it is saved without asking; the same checks still apply.
    private fun add() {
        val text = Memory.clean(field.text.toString())
        if (text.isEmpty() || Memory.secret(text)) return
        val said = Memory.add(c, text)
        if (said == "saved" || said == "already remembered") field.setText("")
        refresh()
        reveal()
    }

    companion object {
        fun saved(at: Long, today: LocalDate = LocalDate.now()): String {
            val d = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
            return "saved " + when (val n = ChronoUnit.DAYS.between(d, today)) {
                in Long.MIN_VALUE..0L -> "today"
                1L -> "yesterday"
                in 2L..6L -> "$n days ago"
                in 7L..13L -> "last week"
                in 14L..59L -> "${n / 7} weeks ago"
                else -> "on " + d.format(DateTimeFormatter.ofPattern("d MMM")).lowercase()
            }
        }
    }
}
