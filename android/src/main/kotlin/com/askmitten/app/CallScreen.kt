package com.askmitten.app

import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import java.time.LocalDate

private fun MittenActivity.name(call: Call) = (if (call.at == null) "shared " else "") + Wording.at(this, call.began)

// The first thing said, for telling one call from another.
private fun opening(call: Call) = call.said.firstOrNull()?.text.orEmpty()

// On top of the people list, null when every call has its client.
fun unclaimedCalls(app: MittenActivity): View? {
    val calls = Calls.unclaimed(app).ifEmpty { return null }
    return app.column {
        addView(app.section("whose call is this?"))
        addView(app.group(calls.map { call ->
            app.groupRow(app.lead(R.drawable.ic_phone, Look.well, Look.ink), app.name(call), "“${opening(call)}”").apply {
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
        val people = Clients.list(c)
        val key = listOf(call, people, LocalDate.now())
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        title("whose call is this?", "${app.name(call)}, ${RunRows.took(call.ms)}.")
        body.addView(words(app, call.said.take(SHOWN)), lp { topMargin = c.dp(Space.s24) })
        body.addView(c.section("your clients"))
        body.addView(if (people.isEmpty()) c.text(Type.text16, "no one yet. share their WhatsApp chat with me first, then pick them here.", Look.soft) else c.group(people.map { p ->
            c.groupRow(c.lead(R.drawable.ic_person, Look.well, Look.ink), p.name, "").apply {
                setOnClickListener {
                    Calls.change(c, callId) { it.copy(client = p.id) }
                    app.back()
                    app.push(MittenActivity.Page.CLIENT, p.id)
                }
                pressable()
            }
        }))
        body.addView(c.button("forget this call", Btn.QUIET, small = true) {
            app.confirm.show("forget this call?", "i'll delete what was said. the recording itself stays where it is.", "forget it") {
                Calls.forget(c, callId)
                app.back()
            }
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s24) })
    }

    private companion object {
        const val SHOWN = 8
    }
}

private fun words(app: MittenActivity, said: List<Said>) = app.column {
    background = app.box(Look.well, Radius.inner)
    setPadding(app.dp(Space.s16), app.dp(Space.s4), app.dp(Space.s16), app.dp(Space.s12))
    said.forEach { addView(app.text(Type.text14, it.text), lp { topMargin = app.dp(Space.s8) }) }
}

// The calls on a client's page: when each was, how long, and its words on a tap.
class ClientCalls(private val app: MittenActivity, private val client: String) {
    val view = app.column()
    private val opened = HashSet<String>()
    private var drawn: Any? = null

    fun refresh() {
        val calls = Calls.list(app).filter { it.client == client && it.whole }
        val key = listOf(calls, opened.toSet(), LocalDate.now())
        if (key == drawn) return
        drawn = key
        view.removeAllViews()
        if (calls.isEmpty()) return
        view.addView(app.section("calls"))
        view.addView(app.group(calls.map(::row)))
    }

    private fun row(call: Call) = app.column {
        val open = call.id in opened
        addView(app.groupRow(app.lead(R.drawable.ic_phone, Look.well, Look.ink), app.name(call), RunRows.took(call.ms), trailing = app.text(Type.text14, if (open) "close" else "read it", Look.soft)).apply {
            setOnClickListener {
                if (!opened.add(call.id)) opened -= call.id
                refresh()
            }
            pressable()
        })
        if (!open) return@column
        addView(words(app, call.said))
        addView(app.button("not their call", Btn.QUIET, small = true) {
            Calls.change(app, call.id) { it.copy(client = null) }
            app.push(MittenActivity.Page.CALL, call.id)
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = app.dp(Space.s4); bottomMargin = app.dp(Space.s8) })
    }
}
