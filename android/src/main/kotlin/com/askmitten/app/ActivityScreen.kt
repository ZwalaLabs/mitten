package com.askmitten.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object RunRows {
    fun date(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()

    fun day(d: LocalDate, today: LocalDate = LocalDate.now()) = when (d) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> d.format(DateTimeFormatter.ofPattern("EEE d MMM")).lowercase()
    }

    fun mark(o: RunOutcome?) = when (o) {
        RunOutcome.DONE -> Mark.GOOD
        RunOutcome.DIDNT_FINISH -> Mark.WARN
        RunOutcome.STOPPED -> Mark.STOPPED
        RunOutcome.MISSED, null -> Mark.QUIET
    }

    fun line(e: RunEntry) = when (e.outcome) {
        RunOutcome.STOPPED -> "you stopped me"
        null -> "on it now"
        else -> RunLog.firstSentence(e.result)
    }

    fun took(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> if (s % 60 == 0L) "${s / 60} min" else "${s / 60} min ${s % 60} s"
            else -> "${s / 3600} h ${s % 3600 / 60} min"
        }
    }

    fun closed(ctx: Context) = Runs.list(ctx).filter { it.end != null }

    // The run as a list row: its mark, the task, one line, and the time or day on the right.
    fun row(app: MittenActivity, e: RunEntry, trailing: String): View {
        val c = app
        val warn = e.outcome == RunOutcome.DIDNT_FINISH
        val time = c.text(c.texts.line, trailing, Look.soft)
        return c.groupRow(c.mark(mark(e.outcome)), e.task, line(e), if (warn) Look.ember else Look.soft, time).apply {
            gravity = Gravity.TOP
            (getChildAt(1) as? LinearLayout)?.let { words ->
                (words.getChildAt(0) as? TextView)?.apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
                (words.getChildAt(1) as? TextView)?.apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END }
            }
            contentDescription = "${e.task}. ${line(e)}. $trailing"
            setOnClickListener { app.push(MittenActivity.Page.RUN, e.id) }
            pressable()
        }
    }
}

class ActivityScreen(app: MittenActivity) : PageScreen(app) {
    private val list = c.column()
    private var drawn = ""

    init {
        title("activity", "what i've done lately.")
        body.addView(list)
    }

    override fun refresh() {
        val runs = RunRows.closed(c)
        val proposal = if (!Agent.running) Agent.proposal() else null
        val minute = if (Agent.waiting) (System.currentTimeMillis() - Agent.askedAt) / 60_000 else 0
        val key = listOf(runs, Agent.running, Agent.waiting, Agent.question, Agent.step, proposal, minute, java.time.LocalDate.now()).toString()
        if (key == drawn) return
        drawn = key
        list.removeAllViews()
        attention(proposal, minute)?.let { list.addView(it, lp { topMargin = c.dp(Space.s24) }) }
        if (runs.isEmpty()) {
            if (list.childCount == 0) empty()
            return
        }
        runs.groupBy { RunRows.date(it.start) }.forEach { (d, day) ->
            list.addView(c.section(RunRows.day(d)))
            list.addView(c.group(day.map { RunRows.row(app, it, Wording.clockText(c, java.time.Instant.ofEpochMilli(it.start).atZone(ZoneId.systemDefault()).toLocalTime())) }))
        }
        list.addView(c.note("i keep the last ${RunLog.MAX}."))
        list.addView(c.textButton("clear activity", R.drawable.ic_trash) {
            val n = RunRows.closed(c).size
            app.confirm.show(
                "clear activity?", if (n == 1) "this run will be gone from this list. everything i do on my own stays." else "all $n runs will be gone from this list. everything i do on my own stays.",
                "slide to clear", if (n == 1) "keep it" else "keep them", slideToConfirm = true,
            ) {
                Runs.clear(c)
                Agent.forgetLast()
            }
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s12) })
    }

    // A waiting question or rule comes first, in peach; a run in progress gets the plain card.
    private fun attention(proposal: Pair<Int, String>?, minute: Long): View? {
        val waiting = Agent.waiting || proposal != null
        if (!waiting && !Agent.running) return null
        val title = when {
            Agent.waiting -> Agent.question.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
            proposal != null -> proposal.second.substringBefore("\n\n")
            else -> Agent.task
        }
        val line = when {
            Agent.waiting -> "waiting for your ok · " + when (minute) { 0L -> "just now"; 1L -> "1 minute"; else -> "$minute minutes" }
            waiting -> "waiting for your ok"
            else -> Agent.step.ifBlank { "getting started" }
        }
        return c.row {
            background = c.box(if (waiting) Look.peach else Look.card, Radius.card)
            setPadding(c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16), c.dp(Space.s16))
            addView(c.column {
                addView(c.text(c.texts.row, title, Look.ink, Weight.strong).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
                addView(c.ellipsized(c.texts.line, if (waiting) Look.ember else Look.soft).apply { text = line })
            }, lp(0, WRAP_CONTENT, 1f) { marginEnd = c.dp(Space.s12) })
            val bleed = -c.dp((Size.touch - Size.buttonSmall) / 2f)
            addView(c.button("look", Btn.PRIMARY, small = true) { c.startActivity(AskActivity.look(c)) }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = bleed; bottomMargin = bleed })
        }
    }

    private fun empty() {
        list.addView(centred(c.column {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(c.dp(Space.s16), c.dp(Space.s64), c.dp(Space.s16), 0)
            addView(PebbleView(c), lp(c.dp(Space.s96), c.dp(Space.s96)) { bottomMargin = c.dp(Space.s24) })
            addView(c.text(c.texts.section, "nothing yet.", Look.ink, Weight.strong).apply { gravity = Gravity.CENTER })
            val power = Checks.one(c, Checks.Id.POWER)?.state == Checks.State.ON
            addView(c.text(c.texts.row, if (power) "hold the power button and ask me something." else "tap below and ask me something.", Look.soft).apply {
                gravity = Gravity.CENTER
                maxWidth = c.dp(Space.s256)
            }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8); bottomMargin = c.dp(Space.s24) })
            addView(c.button("ask mitten", Btn.PRIMARY, R.drawable.ic_mic) { c.startActivity(AskActivity.open(c, AskActivity.OPEN_LISTEN)) }, lp(WRAP_CONTENT, WRAP_CONTENT))
        }))
    }
}

class RunScreen(app: MittenActivity, private val id: String) : PageScreen(app) {
    private var drawn = ""

    override fun refresh() {
        val e = Runs.find(c, id) ?: return gone()
        val key = listOf(e, e.steps?.size, Agent.running).toString()
        if (key == drawn) return
        drawn = key
        body.removeAllViews()
        // One touch target tall, so a tappable source tag fits without moving the tags.
        body.addView(c.row {
            addView(outcomeTag(e), lp(WRAP_CONTENT, WRAP_CONTENT) { marginEnd = c.dp(Space.s8) })
            addView(sourceTag(e), lp(WRAP_CONTENT, WRAP_CONTENT))
        }, lp(WRAP_CONTENT, c.dp(Size.touch)) { marginStart = c.dp(Space.s4) })
        body.addView(Headline(c, e.task).apply { setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), 0) })
        val end = e.end
        val took = if (end != null && e.outcome != RunOutcome.MISSED) " · took " + RunRows.took(end - e.start) else ""
        body.addView(c.text(c.texts.line, Wording.at(c, e.start) + took, Look.soft).apply { setPadding(c.dp(Space.s4), c.dp(Space.s4), c.dp(Space.s4), 0) })
        if (e.result.isNotBlank()) body.addView(c.text(c.texts.row, e.result, Look.ink, Weight.strong).apply { setPadding(c.dp(Space.s4), c.dp(Space.s16), c.dp(Space.s4), 0) })
        val steps = e.steps.orEmpty()
        if (steps.isEmpty() && end != null) {
            body.addView(c.note("i didn't keep the steps for this one."))
        } else {
            body.addView(c.section("what i did"))
            body.addView(timeline(steps.ifEmpty { listOf(RunStep("getting started")) }, e.outcome == RunOutcome.DONE))
        }
        val live = end == null && Agent.running && Agent.logId == e.id
        // Try again reruns it as it ran, a rule's with its notifications and trust; that is kept only until Mitten restarts.
        val again = if (e.outcome == RunOutcome.DIDNT_FINISH) Agent.retryFor(e.id) else null
        body.addView(
            when {
                live -> c.button("look", Btn.LINE) { c.startActivity(AskActivity.look(c)) }
                again != null -> c.button(again.label, Btn.PRIMARY) { runCatching { c.startActivity(AskActivity.retry(c, again)) } }
                else -> c.button("ask this again", Btn.LINE) { c.startActivity(AskActivity.open(c, AskActivity.OPEN_FILL, e.task)) }
            },
            lp { topMargin = c.dp(Space.s16) },
        )
    }

    private fun gone() {
        body.removeAllViews()
        view.post { app.back() }
    }

    private fun outcomeTag(e: RunEntry) = when (e.outcome) {
        RunOutcome.DONE -> c.tag("done", R.drawable.ic_check)
        RunOutcome.DIDNT_FINISH -> c.tag("couldn't do it", R.drawable.ic_alert, warn = true)
        RunOutcome.STOPPED -> c.tag("stopped", R.drawable.ic_stop)
        RunOutcome.MISSED -> c.tag("missed", R.drawable.ic_clock)
        null -> c.tag("on it", R.drawable.ic_play)
    }

    private fun sourceTag(e: RunEntry): View {
        if (e.source == RunSource.USER) return c.tag("you asked", R.drawable.ic_mic)
        val schedule = e.schedule?.let { id -> Schedules.load(c).firstOrNull { it.id == id } }
        val ref = when (e.source) {
            RunSource.ONCE, RunSource.ROUTINE -> schedule?.let { SavedTaskRef.Schedule(it.id) }
            else -> Rules.load(c).firstOrNull { it.task == e.task }?.let { SavedTaskRef.Rule(it) }
        }
        val (label, icon) = when {
            e.source == RunSource.RULE -> "rule" to R.drawable.ic_bell
            e.source == RunSource.ONCE || schedule?.once == true -> "once" to R.drawable.ic_clock
            else -> "routine" to R.drawable.ic_repeat
        }
        return c.tag(label, icon).apply {
            if (ref != null) {
                val inset = c.dp((Size.touch - Size.tag) / 2f)
                val (l, r) = paddingLeft to paddingRight
                background = android.graphics.drawable.InsetDrawable(background, 0, inset, 0, inset)
                // A new background resets the padding to the drawable's own.
                setPadding(l, 0, r, 0)
                minimumHeight = c.dp(Size.touch)
                contentDescription = "$label, open it"
                setOnClickListener { app.push(MittenActivity.Page.SAVED_TASK, ref) }
                pressable()
            }
        }
    }

    private fun timeline(steps: List<RunStep>, done: Boolean) = c.card().apply {
        setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s16), c.dp(Space.s12))
        steps.forEachIndexed { i, s ->
            val last = i == steps.lastIndex
            val color = when {
                s.asked -> Look.accent
                last && done -> Look.good
                else -> Look.line
            }
            addView(c.row {
                gravity = Gravity.TOP
                addView(Tick(c, color, above = i > 0, below = !last), lp(c.dp(Space.s24), MATCH_PARENT) { marginEnd = c.dp(Space.s12) })
                addView(
                    c.text(c.texts.row, s.text, Look.ink, if (s.asked) Weight.strong else Weight.text).apply {
                        setPadding(0, c.dp(Space.s4), 0, c.dp(Space.s4))
                    },
                    lp(0, WRAP_CONTENT, 1f),
                )
            })
        }
    }

    // One stop on the "what i did" line: a dot at the first line of text, joined to the stops above and below.
    private class Tick(ctx: Context, val color: Int, val above: Boolean, val below: Boolean) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val middle = ctx.dp(Space.s4) + Look.px(ctx, ctx.texts.row) * ctx.texts.row.line / 2

        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val x = width / 2f
            val y = middle
            paint.color = Look.line
            paint.strokeWidth = Border.strong * d
            if (above) c.drawLine(x, 0f, x, y, paint)
            if (below) c.drawLine(x, y, x, height.toFloat(), paint)
            paint.color = color
            c.drawCircle(x, y, Space.s8 / 2f * d, paint)
        }
    }
}
