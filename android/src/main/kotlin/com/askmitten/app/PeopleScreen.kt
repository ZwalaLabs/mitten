package com.askmitten.app

import android.content.Intent
import android.graphics.Paint
import android.text.TextUtils
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate

private const val LOOKING_AT_CALL = "looking for what's pending on your call…"
// For someone whose screen Mitten can't see, so it can't export the chat itself.
private const val BY_HAND = "to add someone, open their chat in WhatsApp. tap ⋮, then More, then Export chat, and pick me. i'll make their page."

class PeopleScreen(app: MittenActivity) : PageScreen(
    app,
    app.button("add a client", Btn.QUIET, small = true) { app.startActivity(AskActivity.open(app, AskActivity.OPEN_FILL, "add a client: ")) },
) {
    private var drawn: Any? = null
    // Why the chat just shared made no page.
    private var refused: String? = null

    override fun refresh() {
        val came = Clients.arrival?.takeIf { it.here }
        val reading = came != null && (came.said == null || came.client != null)
        if (came?.client != null) view.post {
            Clients.told(came)
            app.push(MittenActivity.Page.CLIENT, came.client)
        } else if (came?.said != null) {
            Clients.told(came)
            // Worded for a notification, in sentence case.
            refused = Regex("(^|[.!?] )[A-Z]|\\bI\\b").replace(came.said) { it.value.lowercase() }
        }
        val all = Clients.list(c)
        val calls = Calls.list(c)
        val byHand = !Setup.screenOn(c)
        action?.visibility = if (byHand) View.GONE else View.VISIBLE
        val key = listOf(all, calls, all.map { ClientNotes.working(it.id) }, calls.map { CallNotes.working(it.id) }, LocalDate.now(), reading, refused, byHand)
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        title("people", if (reading) "reading your chat…" else null)
        if (reading) return
        refused?.let { body.addView(c.banner(it), lp { topMargin = c.dp(Space.s16) }) }
        unclaimedCalls(app)?.let { body.addView(it) }
        if (all.isEmpty()) return body.addView(empty(byHand))
        val who = People(all, calls)
        if (who.unread.isNotEmpty()) body.addView(c.group(who.unread.map { row(it, unread(it, who.calls(it)), who.heard(it)) }), lp { topMargin = c.dp(Space.s24) })
        part("pending", who.pending, who)
        part("follow up", who.followUp, who)
        part("nothing pending", who.nothing, who)
        if (byHand) body.addView(c.note(BY_HAND), lp { topMargin = c.dp(Space.s16) })
    }

    private fun unread(p: Client, calls: List<Call>) = when {
        calls.any(CallNotes::asks) -> "which one is you on your call?"
        ClientNotes.working(p.id) -> ClientPage.LOOKING
        calls.any { CallNotes.working(it.id) } -> LOOKING_AT_CALL
        else -> ClientPage.NOT_LOOKED
    }

    private fun part(label: String, some: List<Client>, who: People) {
        if (some.isEmpty()) return
        body.addView(c.section(label))
        body.addView(c.group(some.map { p -> row(p, p.top?.what.orEmpty(), p.top?.line?.at ?: who.heard(p)) }))
    }

    private fun row(p: Client, line: String, at: Long): View {
        val day = if (p.sample) "sample" else if (at > 0) ClientPage.day(RunRows.date(at)) else ""
        return c.groupRow(null, p.name, line, trailing = c.text(c.texts.line, day, Look.soft)).apply {
            minimumHeight = c.dp(Size.touch + Space.s8)
            (getChildAt(0) as LinearLayout).let { words ->
                for (i in 0 until words.childCount) (words.getChildAt(i) as TextView).apply {
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                    // An Arabic name would otherwise sit against the day, away from the other names.
                    gravity = Gravity.LEFT
                }
            }
            contentDescription = listOf(p.name, line, day).filter { it.isNotEmpty() }.joinToString(". ")
            setOnClickListener { app.push(MittenActivity.Page.CLIENT, p.id) }
            pressable()
        }
    }

    private fun empty(byHand: Boolean) = centred(c.column {
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(c.dp(Space.s16), c.dp(Space.s64), c.dp(Space.s16), 0)
        addView(PebbleView(c), lp(c.dp(Space.s96), c.dp(Space.s96)) { bottomMargin = c.dp(Space.s24) })
        addView(c.text(c.texts.section, "no one yet.", Look.ink, Weight.strong).apply { gravity = Gravity.CENTER })
        addView(c.text(c.texts.row, if (byHand) BY_HAND else "tap add a client and tell me who. i'll make their page from your WhatsApp chat.", Look.soft).apply {
            gravity = Gravity.CENTER
            balanced()
            maxWidth = c.dp(Space.s256)
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8) })
        addView(c.button("try it with a sample", Btn.QUIET, small = true) { Clients.trySample(c) { app.push(MittenActivity.Page.CLIENT, it) } }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s16) })
    })
}

private fun chat(app: MittenActivity, id: String): Intent? {
    val p = Clients.find(app, id)?.takeUnless { it.sample } ?: return null
    val number = Contacts.international(p.number.ifEmpty { p.name }, Contacts.country(app)) ?: return null
    return listOf(Gate.WHATSAPP, Gate.WHATSAPP_BUSINESS).firstNotNullOfOrNull { pkg -> Agent.chatIntent(app, pkg, Gate.chatLink(pkg, number))?.takeIf { it.data != null } }
}

private fun openWhatsApp(app: MittenActivity, id: String): View? {
    val chat = chat(app, id) ?: return null
    return app.button("open WhatsApp", Btn.QUIET, small = true) { runCatching { app.startActivity(chat.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

class ClientScreen(app: MittenActivity, private val id: String) : PageScreen(app, openWhatsApp(app, id)) {
    // What the user marked done on this visit, and whether it still is: those rows stay until the page is left.
    private val touched = LinkedHashMap<ClientNote, Boolean>()
    private var items = emptyList<Item>()
    private var opened: ClientNote? = null
    private val calls = ClientCalls(app, id)
    private var read = emptyMap<String?, Any>()
    private var drawn: Any? = null

    override fun refresh() {
        calls.refresh()
        val p = Clients.find(c, id) ?: return view.post { app.back() }.let {}
        val working = ClientNotes.working(id)
        val failure = ClientNotes.failure(id)
        // A new reading words its items anew, so a row kept from the one before could stand beside its own copy.
        val theirs = Calls.list(c).filter { it.client == id }
        val reading = mapOf<String?, Any>(null to (ClientNotes.turn(id) to p.unread)) + theirs.associate { it.id to listOf(it.answer, it.me, it.both) }
        touched.keys.removeAll { reading[it.call] != read[it.call] }
        read = reading
        val waits = theirs.any(CallNotes::waits)
        val now = p.pending + p.followUp + touched.keys
        val notes = (items.map { it.note }.filter { it in now } + now).distinct().sortedByDescending { it.line.at }
        val facts = p.notes.orEmpty().filter { it.kind in ClientPage.FACTS }
        val aged = p.aged(System.currentTimeMillis())
        val key = listOf(p.name, p.upTo, aged, notes, facts, working, failure, p.unread, theirs.size, waits, LocalDate.now())
        if (key == drawn) return items.forEach { it.draw() }
        drawn = key
        body.removeAllViews()
        title(p.name, ClientPage.upTo(c, p, theirs))
        if (aged) body.addView(c.button("get the latest chat", Btn.QUIET, small = true) {
            val task = "get the latest WhatsApp chat for my client ‘${Clients.plain(p.name)}’"
            // A name only the shared file gives may be anyone's words, so the user reads it before it starts.
            app.startActivity(if (sure(p)) AskActivity.retry(app, Agent.Retry(task, task, null, interactive = true)) else AskActivity.open(app, AskActivity.OPEN_FILL, task))
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8) })
        body.addView(calls.asks)
        val who = People(Clients.list(c)).short(p)
        val named = Clients.plain(p.name).takeIf { sure(p) && chat(app, id) != null }
        items = notes.map { Item(it, who, named) }
        part("pending", items.filter { it.note.kind != NoteKind.WAIT }.map { it.view })
        part("follow up", items.filter { it.note.kind == NoteKind.WAIT }.map { it.view })
        val said = ClientPage.standing(p, notes.isNotEmpty(), theirs)?.let {
            val old = failure == Endpoint.TOO_OLD.lowercase()
            if (p.unread && !working) c.banner(it, c.column {
                if (old) addView(c.button(NewVersion.OPEN, Btn.PRIMARY, small = true) { runCatching { c.startActivity(NewVersion.page()) } }, lp(WRAP_CONTENT, WRAP_CONTENT))
                addView(c.button("try again", if (old) Btn.QUIET else Btn.PRIMARY, small = true) { Clients.note(c, p.id) }, lp(WRAP_CONTENT, WRAP_CONTENT))
            })
            else c.text(c.texts.row, it).apply { setPadding(c.dp(Space.s4), 0, c.dp(Space.s4), 0) }
        }
        said?.let { body.addView(it, lp { topMargin = c.dp(Space.s24) }) }
        part("what i know", ClientPage.FACTS.mapNotNull { (k, label) -> facts.firstOrNull { it.kind == k }?.let { fact(label, it.what) } })
        body.addView(calls.view)
        val delete = if (p.sample) "delete this sample" else "delete $who's page"
        fun gone() {
            Clients.delete(c, id)
            app.back()
        }
        body.addView(c.textButton(delete, R.drawable.ic_trash) {
            if (p.sample) gone() else app.confirm.show("$delete?", "i'll delete their chat, what's pending, what was said on your calls and my answers from their page, for good. your WhatsApp chat stays.", delete, onYes = ::gone)
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s32) })
    }

    private fun sure(p: Client) = p.contact != null || Contacts.isNumber(Clients.plain(p.name))

    private fun part(label: String, rows: List<View>) {
        if (rows.isEmpty()) return
        body.addView(c.section(label))
        body.addView(c.group(rows))
    }

    private fun fact(label: String, value: String) = c.row {
        gravity = Gravity.TOP
        setPadding(0, c.dp(Space.s12), 0, c.dp(Space.s12))
        val name = c.text(c.texts.line, label, Look.soft)
        val wide = ClientPage.FACTS.values.maxOf { name.paint.measureText(it) }.toInt() + c.dp(Space.s16)
        addView(name, lp(wide, WRAP_CONTENT))
        addView(c.text(c.texts.line, value), lp(0, WRAP_CONTENT, 1f))
        together()
    }

    // named: who the chat is with, null when it can't be opened or only the shared file gives their name.
    private inner class Item(val note: ClientNote, who: String, named: String?) {
        // The mark keeps "Layla, yesterday, 12:00" in that order when the name is in Arabic.
        private val source = "\u200e" + ClientPage.source(c, note, who)
        private val title = c.text(c.texts.row, note.what, Look.ink, Weight.strong).apply { gravity = Gravity.LEFT }
        private val line = c.text(c.texts.line, source, Look.soft).apply {
            gravity = Gravity.LEFT
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        private val said = c.column {
            addView(c.text(c.texts.line, ClientPage.words(note)).apply {
                background = c.box(Look.well, Radius.row)
                setPadding(c.dp(Space.s12), c.dp(Space.s8), c.dp(Space.s12), c.dp(Space.s8))
            }, lp { topMargin = c.dp(Space.s8) })
            if (note.call == null && named != null) addView(c.button("show in chat", Btn.QUIET, small = true) { show(named) }.apply { contentDescription = "show in chat, ${note.what}" }, lp(WRAP_CONTENT, WRAP_CONTENT))
            addView(c.button("remove", Btn.QUIET, small = true) { remove() }.apply { contentDescription = "remove, ${note.what}" }, lp(WRAP_CONTENT, WRAP_CONTENT))
        }
        private val check = c.glyph(R.drawable.ic_check, Look.card)
        private val circle = FrameLayout(c).apply { addView(check, FrameLayout.LayoutParams(c.dp(Size.iconSmall), c.dp(Size.iconSmall), Gravity.CENTER)) }
        private val tick = FrameLayout(c).apply {
            addView(circle, FrameLayout.LayoutParams(c.dp(Size.icon), c.dp(Size.icon), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = c.dp(Space.s4) })
            setOnClickListener { mark() }
            pressable()
        }
        val view = c.row {
            gravity = Gravity.TOP
            addView(c.column {
                setPadding(0, c.dp(Space.s12), 0, c.dp(Space.s12))
                addView(title)
                addView(line)
                addView(said, lp { bottomMargin = -c.dp(Space.s8) })
                setOnClickListener { tapped() }
                pressable()
            }, lp(0, WRAP_CONTENT, 1f))
            addView(tick, lp(c.dp(Size.touch), c.dp(Size.touch)) { topMargin = c.dp(Space.s8) })
        }

        init {
            draw()
        }

        fun draw() {
            val done = touched[note] == true
            title.setTextColor(if (done) Look.soft else Look.ink)
            title.paintFlags = if (done) title.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else title.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
            line.say(if (done) "done. tap again to undo." else source)
            said.visibility = if (opened == note && !done) View.VISIBLE else View.GONE
            check.visibility = if (done) View.VISIBLE else View.INVISIBLE
            circle.background = Look.pill(if (done) Look.good else 0, c.dp(Radius.pill(Size.icon)).toFloat(), if (done) 0 else c.dp(Border.strong), Look.soft)
            tick.contentDescription = "${if (done) "undo" else "mark done"}, ${note.what}"
        }

        private fun remove() = Clients.settle(c, id, note, done = false)

        // The message goes along as shared text, never in the task itself: a task's words count as the user's own, and these may be the client's.
        private fun show(name: String) {
            val task = "show me this message from ${ClientPage.at(c, note.line.at)} in my WhatsApp chat with ‘$name’"
            c.startActivity(AskActivity.retry(c, Agent.Retry(Shared.prompt(task, note.line.text), task, null, interactive = true, client = id)))
        }

        private fun mark() {
            val done = touched[note] != true
            touched[note] = done
            if (done) Clients.settle(c, id, note, done = true) else Clients.putBack(c, id, note)
            redraw()
        }

        private fun tapped() {
            if (touched[note] == true) return mark()
            opened = note.takeIf { it != opened }
            redraw()
        }
    }

    private fun redraw() {
        TransitionManager.beginDelayedTransition(content, AutoTransition().setOrdering(AutoTransition.ORDERING_TOGETHER).setDuration(Motion.fast).setInterpolator(Motion.ease()))
        items.forEach { it.draw() }
    }
}
