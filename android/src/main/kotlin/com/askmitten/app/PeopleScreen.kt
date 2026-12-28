package com.askmitten.app

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private fun day(d: LocalDate, today: LocalDate = LocalDate.now()) =
    if (d.year == today.year || d > today.minusDays(7)) Wording.day(d) else d.format(DateTimeFormatter.ofPattern("d MMM yyyy")).lowercase()

private fun clock(ctx: Context, at: Long) = Wording.clockText(ctx, java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime())

private fun at(ctx: Context, at: Long) = day(RunRows.date(at)) + ", " + clock(ctx, at)

private fun words(l: ChatLine) = when (l.mark) {
    ChatMark.DELETED -> "deleted message"
    ChatMark.MEDIA -> l.text.ifEmpty { "photo, voice note or file" }
    else -> l.text
}

class PeopleScreen(app: MittenActivity) : PageScreen(app) {
    private val list = c.column()
    private var drawn: Any? = null

    init {
        title("people", "from the chats you shared with me.")
        body.addView(list, lp { topMargin = c.dp(Space.s24) })
    }

    override fun refresh() {
        val people = Clients.list(c)
        val key = people to LocalDate.now()
        if (key == drawn) return
        drawn = key
        list.removeAllViews()
        list.addView(if (people.isEmpty()) empty() else c.group(people.map(::person)))
    }

    private fun person(p: Client): View {
        val line = (if (p.last.mine) "you: " else "") + words(p.last)
        val day = day(RunRows.date(p.upTo))
        return c.groupRow(c.lead(R.drawable.ic_person, Look.well, Look.ink), p.name, line, trailing = c.text(Type.text14, day, Look.soft)).apply {
            (getChildAt(1) as? LinearLayout)?.let { words ->
                for (i in 0 until words.childCount) (words.getChildAt(i) as? TextView)?.apply {
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    // An Arabic name would otherwise sit against the time, away from the other names.
                    textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                }
            }
            contentDescription = "${p.name}. $line. $day"
            setOnClickListener { app.push(MittenActivity.Page.CLIENT, p.id) }
            pressable()
        }
    }

    private fun empty() = centred(c.column {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(c.dp(Space.s16), c.dp(Space.s48), c.dp(Space.s16), 0)
        addView(PebbleView(c), lp(c.dp(Space.s96), c.dp(Space.s96)) { bottomMargin = c.dp(Space.s24) })
        addView(c.text(Type.text24, "no one yet.", Look.ink, Weight.strong).apply { gravity = Gravity.CENTER })
        addView(c.text(Type.text16, "in WhatsApp, open a client's chat, tap Export chat and pick me. i'll make their page.", Look.soft).apply {
            gravity = Gravity.CENTER
            maxWidth = c.dp(Space.s256)
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8) })
    })
}

class ClientScreen(app: MittenActivity, private val id: String) : PageScreen(app) {
    private val chat = c.column()
    private var drawn: Any? = null

    override fun refresh() {
        val p = Clients.find(c, id) ?: return view.post { app.back() }.let {}
        val key = p to LocalDate.now()
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        title(p.name, "from your chat up to ${at(c, p.upTo)}.")
        if (p.number.isNotEmpty() && p.number != p.name) body.addView(c.text(Type.text16, p.number, Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), 0) })
        body.addView(c.section("last heard"))
        body.addView(c.group(listOf(
            c.groupRow(c.lead(R.drawable.ic_person, Look.well, Look.ink), "from them", p.theirs?.let { at(c, it) } ?: "nothing yet."),
            c.groupRow(c.lead(R.drawable.ic_send, Look.well, Look.ink), "from you", p.mine?.let { at(c, it) } ?: "nothing yet."),
        )))
        body.addView(c.section("latest messages"))
        body.addView(chat)
        Clients.messages(c, id) { draw(p, it.takeLast(SHOWN)) }
    }

    private fun draw(p: Client, lines: List<ChatLine>) {
        chat.removeAllViews()
        lines.groupBy { RunRows.date(it.at) }.forEach { (d, those) ->
            chat.addView(c.text(Type.text14, day(d), Look.soft, Weight.strong).apply { gravity = Gravity.CENTER }, lp { topMargin = c.dp(Space.s12); bottomMargin = c.dp(Space.s8) })
            those.forEach { l ->
                chat.addView(bubble(p, l), lp(WRAP_CONTENT, WRAP_CONTENT) {
                    gravity = if (l.mine) Gravity.END else Gravity.START
                    bottomMargin = c.dp(Space.s8)
                    if (l.mine) marginStart = c.dp(Space.s48) else marginEnd = c.dp(Space.s48)
                })
            }
        }
    }

    private fun bubble(p: Client, l: ChatLine) = c.card(color = if (l.mine) Look.well else Look.card).apply {
        setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s16), c.dp(Space.s12))
        val time = clock(c, l.at) + if (l.mark == ChatMark.EDITED) " · edited" else ""
        addView(c.text(Type.text16, words(l), if (l.mark == ChatMark.MEDIA || l.mark == ChatMark.DELETED) Look.soft else Look.ink), lp(WRAP_CONTENT, WRAP_CONTENT))
        addView(c.text(Type.text12, time, Look.soft), lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s4); gravity = Gravity.END })
        contentDescription = "${if (l.mine) "you" else p.name}: ${words(l)}. $time"
        together()
    }

    private companion object {
        const val SHOWN = 30
    }
}
