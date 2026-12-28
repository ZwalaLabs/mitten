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
        val key = listOf(people, Calls.unclaimed(c), LocalDate.now())
        if (key == drawn) return
        drawn = key
        list.removeAllViews()
        unclaimedCalls(app)?.let { list.addView(it, lp { bottomMargin = c.dp(Space.s24) }) }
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
                    gravity = Gravity.LEFT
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
    private val calls = ClientCalls(app, id)
    private var drawn: Any? = null

    override fun refresh() {
        calls.refresh()
        val p = Clients.find(c, id) ?: return view.post { app.back() }.let {}
        val key = listOf(p, LocalDate.now(), ClientNotes.working(id), ClientNotes.failure(id))
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        title(p.name, "from your chat up to ${at(c, p.upTo)}.")
        if (p.number.isNotEmpty() && p.number != p.name) body.addView(c.text(Type.text16, p.number, Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), 0) })
        body.addView(calls.asks)
        notes(p)
        body.addView(calls.view)
        body.addView(c.section("last heard"))
        body.addView(c.group(listOf(
            c.groupRow(c.lead(R.drawable.ic_person, Look.well, Look.ink), "from them", p.theirs?.let { at(c, it) } ?: "nothing yet."),
            c.groupRow(c.lead(R.drawable.ic_send, Look.well, Look.ink), "from you", p.mine?.let { at(c, it) } ?: "nothing yet."),
        )))
        body.addView(c.section("latest messages"))
        body.addView(chat)
        Clients.messages(c, id) { draw(p, it.takeLast(SHOWN)) }
    }

    private fun notes(p: Client) {
        val made = p.notes.orEmpty().groupBy { it.kind }
        val working = ClientNotes.working(id)
        val failure = ClientNotes.failure(id)
        fun part(label: String, rows: List<View>) {
            if (rows.isEmpty()) return
            body.addView(c.section(label))
            body.addView(c.group(rows))
        }
        part("pending", made[NoteKind.OWE].orEmpty().map { source(it.what, it) })
        part("follow up", made[NoteKind.WAIT].orEmpty().map { source(it.what, it) })
        part("still open", made[NoteKind.OPEN].orEmpty().map { source(it.what, it) })
        val before = if (p.stale && p.notes.orEmpty().any { it.call == null }) " what you see here is from before." else ""
        val said = when {
            working -> "looking for what's pending in your chat…"
            failure != null -> failure + before
            p.notes == null -> "i haven't looked for what's pending yet."
            p.stale -> "i haven't looked through the newest messages yet.$before"
            made.keys.none { it in setOf(NoteKind.OWE, NoteKind.WAIT, NoteKind.OPEN) } -> "nothing pending in what i've seen."
            else -> null
        }
        said?.let { body.addView(if (failure != null && !working) c.banner(it) else c.text(Type.text16, it).apply { setPadding(c.dp(Space.s4), 0, c.dp(Space.s4), 0) }, lp { topMargin = c.dp(Space.s24) }) }
        part("what i know", listOf(NoteKind.WANTS to "what they want", NoteKind.BUDGET to "their budget", NoteKind.PRICE to "a price you gave").mapNotNull { (k, label) -> made[k]?.firstOrNull()?.let { source(label, it) } })
        if (!working) body.addView(c.button(if (p.notes == null) "look for what's pending" else "look again", Btn.QUIET, small = true) { Clients.note(c, id) }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s12) })
    }

    private fun source(title: String, n: ClientNote) =
        c.groupRow(null, title, "“${if (n.line.text.length > LONG) "…${n.quote}…" else n.line.text}”\n${if (n.kind == NoteKind.OPEN) "" else if (n.line.mine) "you, " else "them, "}${n.call?.let { "${onCall(c, it)}, " }.orEmpty()}${at(c, n.line.at)}")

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
        const val LONG = 240
    }
}
