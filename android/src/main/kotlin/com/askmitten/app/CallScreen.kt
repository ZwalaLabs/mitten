package com.askmitten.app

import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import java.time.LocalDate

fun Context.name(call: Call) = (if (call.at == null) "shared " else "") + Wording.at(this, call.began)

// Enough of a turn to tell one call, or one person, from another.
private fun short(said: String) = if (said.length > 120) said.take(120) + "…" else said

// Beside an item that came from a call. One that was shared doesn't say when it was, only when it came in.
fun onCall(ctx: Context, id: String) = if (Calls.find(ctx, id)?.at == null) "on a call you shared" else "on a call"

// On top of the people list, null when every call has its client.
fun unclaimedCalls(app: MittenActivity): View? {
    val calls = Calls.unclaimed(app).ifEmpty { return null }
    return app.column {
        addView(app.section("whose call is this?"))
        addView(app.group(calls.map { call ->
            app.groupRow(app.lead(R.drawable.ic_phone, Look.well, Look.ink), app.name(call), "“${short(call.said.firstOrNull()?.text.orEmpty())}”").apply {
                setOnClickListener { app.push(MittenActivity.Page.CALL, call.id) }
                pressable()
            }
        }))
    }
}

class CallScreen(app: MittenActivity, private val callId: String) : PageScreen(app) {
    private var drawn: Any? = null

    override fun refresh() {
        val call = Calls.find(c, callId)?.takeIf { it.client == null } ?: return view.post { app.back() }.let {}
        val people = Clients.real(c)
        val key = listOf(call, people, LocalDate.now())
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        title("whose call is this?", "${app.name(call)}, ${RunRows.took(call.ms)}.")
        body.addView(words(app, call.said.take(SHOWN)), lp { topMargin = c.dp(Space.s24) })
        body.addView(c.section("your clients"))
        body.addView(if (people.isEmpty()) c.text(c.texts.row, "no one yet. share their WhatsApp chat with me first, then pick them here.", Look.soft) else c.group(people.map { p ->
            c.groupRow(c.lead(R.drawable.ic_person, Look.well, Look.ink), p.name, "").apply {
                setOnClickListener {
                    CallNotes.give(c, callId, p.id)
                    app.back()
                    app.push(MittenActivity.Page.CLIENT, p.id)
                }
                pressable()
            }
        }))
        body.addView(c.button("forget this call", Btn.QUIET, small = true) {
            app.confirm.show("forget this call?", "i'll delete what was said. the recording itself stays where it is.", "forget it") {
                Calls.forget(c, callId)
                Clients.forget(c, callId)
                app.back()
            }
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s24) })
    }

    private companion object {
        const val SHOWN = 8
    }
}

private fun words(app: MittenActivity, said: List<Said>, me: Set<Int>? = null) = app.column {
    background = app.box(Look.well, Radius.inner)
    setPadding(app.dp(Space.s16), app.dp(Space.s4), app.dp(Space.s16), app.dp(Space.s12))
    said.forEach { addView(app.text(app.texts.line, me?.let { m -> if (it.speaker in m) "you: " else "them: " }.orEmpty() + it.text), lp { topMargin = app.dp(Space.s8) }) }
}

// The calls on a client's page: when each was, how long, and its words on a tap.
class ClientCalls(private val app: MittenActivity, private val client: String) {
    val view = app.column()
    // The calls that wait for the user to say who they are, for the top of the page.
    val asks = app.column()
    private val opened = HashSet<String>()
    private var drawn: Any? = null

    fun refresh() {
        val calls = Calls.list(app).filter { it.client == client }
        val key = listOf(calls, calls.map { CallNotes.working(it.id) to CallNotes.failure(it.id) }, opened.toSet(), LocalDate.now())
        if (key == drawn) return
        drawn = key
        view.removeAllViews()
        asks.removeAllViews()
        calls.filter(CallNotes::asks).forEach { call ->
            asks.addView(app.card().apply {
                setPadding(app.dp(Space.s16), app.dp(Space.s16), app.dp(Space.s16), app.dp(Space.s12))
                addView(which(call))
            }, lp { topMargin = app.dp(Space.s24) })
        }
        if (calls.isEmpty()) return
        view.addView(app.section("calls"))
        view.addView(app.group(calls.map(::row)))
    }

    private fun row(call: Call) = app.column {
        val open = call.id in opened
        val working = CallNotes.working(call.id)
        val line = RunRows.took(call.ms) + if (working) "\nlooking for what's pending…" else ""
        addView(app.groupRow(app.lead(R.drawable.ic_phone, Look.well, Look.ink), app.name(call), line, trailing = app.text(app.texts.line, if (open) "close" else "read it", Look.soft)).apply {
            setOnClickListener {
                if (!opened.add(call.id)) opened -= call.id
                refresh()
            }
            pressable()
        })
        if (call.answer == null && !working) {
            CallNotes.failure(call.id)?.let { addView(app.text(app.texts.line, it, Look.soft)) }
            addView(app.button("look for what's pending", Btn.QUIET, small = true) { CallNotes.start(app, call.id); refresh() }, lp(WRAP_CONTENT, WRAP_CONTENT) { bottomMargin = app.dp(Space.s8) })
        }
        if (open) addView(words(app, call.said, call.me))
        if (open && (call.me != null || call.both)) addView(which(call), lp { topMargin = app.dp(Space.s12) })
        if (open) addView(app.button("not their call", Btn.QUIET, small = true) {
            CallNotes.give(app, call.id, null)
            app.push(MittenActivity.Page.CALL, call.id)
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = app.dp(Space.s4); bottomMargin = app.dp(Space.s8) })
    }

    // Asks who the user is on this call, and puts a wrong guess right.
    private fun which(call: Call) = app.column {
        val alone = call.speakers.size == 1
        addView(app.text(app.texts.row, if (alone) "is this you?" else "which one is you?", Look.ink, Weight.strong).apply { heading() })
        if (CallNotes.asks(call)) addView(app.text(app.texts.line, "from your call, ${app.name(call)}. then i can tell what's pending.", Look.soft))
        call.speakers.forEach { s ->
            val said = call.said.filter { it.speaker == s }.map { it.text }
            val line = said.firstOrNull { it.length >= TELLING } ?: said.maxBy { it.length }
            addView(app.row {
                val now = call.me.orEmpty()
                addView(app.text(app.texts.line, "“${short(line)}”"), lp(0, WRAP_CONTENT, 1f) { topMargin = app.dp(Space.s4); bottomMargin = app.dp(Space.s4) })
                // One person can be heard as two, so with more than two voices each is picked by itself.
                val several = call.speakers.size > 2
                addView(if (s !in now) app.button("that's me", Btn.QUIET, small = true) { CallNotes.me(app, call.id, if (several) now + s else setOf(s)) }
                    else if (several) app.button("not me", Btn.QUIET, small = true) { CallNotes.me(app, call.id, now - s) }
                    else app.text(app.texts.line, "you", Look.ink, Weight.strong).apply { setPadding(0, app.dp(Space.s12), app.dp(Space.s16), app.dp(Space.s12)) },
                    lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = app.dp(Space.s12) })
            })
        }
        if (alone) addView(app.row {
            if (call.me?.isEmpty() != true) addView(app.button("that's them", Btn.QUIET, small = true) { CallNotes.me(app, call.id, emptySet()) }, lp(WRAP_CONTENT, WRAP_CONTENT) { marginEnd = app.dp(Space.s12) })
            if (!call.both) addView(app.button("both of us", Btn.QUIET, small = true) { CallNotes.me(app, call.id, null) }, lp(WRAP_CONTENT, WRAP_CONTENT))
        })
    }

    private companion object {
        // Long enough to tell a person by, unlike a "yes" or a "hello".
        const val TELLING = 20
    }
}
