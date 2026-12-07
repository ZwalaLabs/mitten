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
        setPadding(c.dp(20f), c.dp(48f), c.dp(20f), c.dp(24f))
        addView(PebbleView(c), lp(c.dp(112f), c.dp(112f)) { bottomMargin = c.dp(20f) })
        addView(c.text(Look.Type.VOICE, "nothing yet.").apply { gravity = Gravity.CENTER })
        addView(c.text(Look.Type.BODY, "say “remember that i'm vegetarian” and i'll ask before i save it.", Look.soft).apply {
            gravity = Gravity.CENTER
            maxWidth = c.dp(272f)
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(8f) })
    }
    private val field = EditText(c).apply {
        hint = "add something to remember…"
        Look.type(this, Look.Type.LABEL, 400)
        setTextColor(Look.ink)
        setHintTextColor(Look.soft)
        background = null
        isSingleLine = true
        imeOptions = EditorInfo.IME_ACTION_DONE
        inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_AUTO_CORRECT
        filters = arrayOf(InputFilter.LengthFilter(Memory.MAX_TEXT))
        setPadding(0, 0, c.dp(8f), 0)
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
        background = c.box(Look.well, 28f)
        minimumHeight = c.dp(56f)
        setPadding(c.dp(20f), 0, c.dp(4f), 0)
        addView(c.glyph(R.drawable.ic_plus, Look.soft), lp(c.dp(20f), c.dp(20f)) { marginEnd = c.dp(14f) })
        addView(field, lp(0, WRAP_CONTENT, 1f))
        addView(send, lp(c.dp(48f), c.dp(48f)))
    }
    private val secret = c.text(Look.Type.CAPTION, "i don't keep passwords, codes or card numbers.", Look.ember).apply { setPadding(c.dp(20f), c.dp(8f), c.dp(4f), 0) }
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
        title("memory", "only things you said yes to. i share them with the ai model while i work, so keep secrets out.")
        body.addView(notes, lp { topMargin = c.dp(12f) })
        body.addView(centred(empty))
        body.addView(pill, lp { topMargin = c.dp(4f) })
        body.addView(secret)
        body.addView(full)
        body.addView(forgetAll, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(16f) })
        warn()
    }

    override fun refresh() {
        val items = Memory.load(c)
        val today = LocalDate.now()
        if (items == drawn && today == day) return
        drawn = items
        day = today
        notes.removeAllViews()
        items.forEach { notes.addView(note(it, today), lp { bottomMargin = c.dp(10f) }) }
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        val room = items.size < Memory.MAX
        pill.visibility = if (room) View.VISIBLE else View.GONE
        full.visibility = if (room) View.GONE else View.VISIBLE
        forgetAll.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        warn()
    }

    private fun note(m: Memory.Item, today: LocalDate): View = c.row {
        val r = c.dp(20f).toFloat()
        val tail = c.dp(6f).toFloat()
        background = GradientDrawable().apply {
            setColor(Look.card)
            cornerRadii = floatArrayOf(r, r, r, r, r, r, tail, tail)
        }
        setPadding(c.dp(18f), c.dp(14f), c.dp(4f), c.dp(14f))
        addView(c.column {
            addView(c.text(Look.Type.LABEL, m.text, Look.ink, 500))
            addView(c.text(Look.Type.MICRO, saved(m.at, today), Look.soft), lp { topMargin = c.dp(4f) })
            together()
        }, lp(0, WRAP_CONTENT, 1f) { marginEnd = c.dp(4f) })
        addView(FrameLayout(c).apply {
            addView(c.glyph(R.drawable.ic_x, Look.soft), FrameLayout.LayoutParams(c.dp(20f), c.dp(20f), Gravity.CENTER))
            contentDescription = "forget “${m.text}”"
            setOnClickListener {
                val card = this@row
                app.confirm.show("forget this?", "“${m.text}”", "yes, forget it") { card.collapse { Memory.remove(c, m.id) } }
            }
            pressable()
        }, lp(c.dp(48f), c.dp(48f)))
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
