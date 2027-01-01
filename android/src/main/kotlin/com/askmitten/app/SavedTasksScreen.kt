package com.askmitten.app

import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.format.DateFormat
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalTime

sealed class SavedTaskRef {
    data class Schedule(val id: String) : SavedTaskRef()
    data class Rule(val rule: Rules.Rule) : SavedTaskRef()
}

private fun Context.time(text: String, half: String) = row {
    gravity = Gravity.TOP
    addView(text(texts.section, text, Look.ink, Weight.strong).apply { fontFeatureSettings = "tnum" })
    if (half.isNotEmpty()) addView(text(texts.line, half, Look.soft), lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = dp(Space.s4) })
}

fun Context.appIcon(pkg: String, size: Float, radius: Float): View =
    runCatching { packageManager.getApplicationIcon(pkg) }.getOrNull()?.let { d ->
        ImageView(this).apply {
            setImageDrawable(d)
            background = box(Look.well, radius)
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
    } ?: android.widget.FrameLayout(this).apply {
        background = box(Look.well, radius)
        addView(glyph(R.drawable.ic_bell, Look.ink), android.widget.FrameLayout.LayoutParams(dp(if (size > Space.s32) Size.icon else Size.iconSmall), dp(if (size > Space.s32) Size.icon else Size.iconSmall), Gravity.CENTER))
    }

// TalkBack reads the task as the switch's name and on or off from its checked state.
private fun Context.toggle(on: Boolean, task: String, change: (Boolean) -> Unit) = Toggle(this).apply {
    set(on)
    contentDescription = task
    onChange = change
}

private val END = android.text.TextUtils.TruncateAt.END

fun Context.readsNotifications(): Boolean =
    if (Build.VERSION.SDK_INT >= 27) getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(this, NotifReader::class.java))
    else NotifReader.connected

class SavedTasksScreen(app: MittenActivity) : PageScreen(
    app,
    app.round(R.drawable.ic_plus, "add something for me to do") { app.startActivity(AskActivity.open(app, AskActivity.OPEN_FILL, "every day at 7, ")) },
) {
    private val list = c.column()
    private var drawn = ""
    private var shownSchedules = emptyList<Schedules.Schedule>()
    private var shownRules = emptyList<Rules.Rule>()

    init {
        title("on my own", "things i'll do without you asking.")
        body.addView(list)
    }

    private fun key(schedules: List<Schedules.Schedule>, rules: List<Rules.Rule>) =
        listOf(schedules.sortedBy { it.id }, rules, Gate.privateApps, Agent.origin, Agent.running, MittenService.running, c.readsNotifications(), java.time.LocalDate.now()).toString()

    // A flipped switch changes only its own card, so the list stays put and the switch keeps focus.
    // Only that flip is marked as drawn; anything else that changed since still rebuilds the list.
    private fun flipped(id: String) {
        val now = Schedules.load(c).firstOrNull { it.id == id } ?: return refresh()
        shownSchedules = shownSchedules.map { if (it.id == id) it.copy(paused = now.paused, handled = now.handled) else it }
        drawn = key(shownSchedules, shownRules)
        refresh()
    }

    private fun flipped(r: Rules.Rule, paused: Boolean) {
        shownRules = shownRules.map { if (Rules.origin(it) == Rules.origin(r)) it.copy(paused = paused) else it }
        drawn = key(shownSchedules, shownRules)
        refresh()
    }

    override fun refresh() {
        val schedules = Schedules.load(c).sortedWith(compareBy<Schedules.Schedule> { it.paused }.thenBy { Schedules.nextOf(it) ?: java.time.LocalDateTime.MAX })
        val rules = Rules.load(c)
        val key = key(schedules, rules)
        if (key == drawn) return
        drawn = key
        shownSchedules = schedules
        shownRules = rules
        list.removeAllViews()
        if (schedules.isEmpty() && rules.isEmpty()) return empty()
        val runs = rules.isNotEmpty() || schedules.any { !it.note }
        if (runs && !MittenService.running) {
            list.addView(c.banner("i can't run anything until setup is fixed.", c.button("open settings", Btn.PRIMARY, small = true) { app.push(MittenActivity.Page.SETTINGS) }), lp { topMargin = c.dp(Space.s24) })
        }
        val (once, routines) = schedules.partition { it.once }
        if (once.isNotEmpty()) {
            list.addView(c.section("once"))
            once.forEach { list.addView(schedule(it), lp { bottomMargin = c.dp(Space.s8) }) }
        }
        if (routines.isNotEmpty()) {
            list.addView(c.section("routines"))
            routines.forEach { list.addView(schedule(it), lp { bottomMargin = c.dp(Space.s8) }) }
        }
        if (rules.isNotEmpty()) {
            list.addView(c.section("rules"))
            if (!c.readsNotifications()) {
                list.addView(c.banner("i can't read notifications, so these are asleep.", c.button("turn on", Btn.PRIMARY, small = true) {
                    Checks.one(c, Checks.Id.READ_NOTIFS)?.fix?.invoke(app)
                }), lp { bottomMargin = c.dp(Space.s12) })
            }
            rules.forEach { list.addView(rule(it), lp { bottomMargin = c.dp(Space.s8) }) }
        }
        if (runs) list.addView(c.note(if (Prefs.askFirst(c)) "orders, messages and payments still wait for your ok, every time."
        else "these act on their own. card, upi and wallet payments always wait for you."))
    }

    private fun empty() {
        list.addView(centred(c.column {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(c.dp(Space.s16), c.dp(Space.s64), c.dp(Space.s16), 0)
            addView(PebbleView(c), lp(c.dp(Space.s96), c.dp(Space.s96)) { bottomMargin = c.dp(Space.s24) })
            // Wrap-content, not the default match-parent: in this wrap-content column that clips it to the line below's width at one line's height.
            addView(c.text(c.texts.section, "nothing to do on my own yet.", Look.ink, Weight.strong).apply { gravity = Gravity.CENTER }, lp(WRAP_CONTENT, WRAP_CONTENT))
            addView(c.text(c.texts.row, "say “at 6, order dinner”, “every day at 7, order milk” or “whenever Mei messages, read it to me”. " +
                if (Prefs.askFirst(c)) "i'll show you before i save." else "you can undo it right after i save.", Look.soft).apply {
                gravity = Gravity.CENTER
                maxWidth = c.dp(Space.s256)
            }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8); bottomMargin = c.dp(Space.s24) })
            addView(c.button("tell mitten", Btn.PRIMARY, R.drawable.ic_mic) { c.startActivity(AskActivity.open(c, AskActivity.OPEN_LISTEN)) }, lp(WRAP_CONTENT, WRAP_CONTENT))
        }))
    }

    // The when-row's words sit in a weighted box, so a long time or app name ellipsizes and the switch always keeps its room.
    private fun shell(lead: View, status: LinearLayout, task: String, toggle: Toggle, open: () -> Unit) = c.card().apply {
        setPadding(c.dp(Space.s16), c.dp(Space.s12), c.dp(Space.s16), c.dp(Space.s12))
        // The switch's touch target is taller than the line it sits on; the row gives that back to the card's padding.
        val bleed = -c.dp(Space.s8)
        addView(c.row {
            addView(lead, lp(0, WRAP_CONTENT, 1f))
            addView(toggle, lp(c.dp(Space.s48), c.dp(Size.touch)))
        }, lp(h = c.dp(Size.touch)) { topMargin = bleed; bottomMargin = bleed })
        addView(c.text(c.texts.row, task, Look.ink, Weight.strong), lp { topMargin = c.dp(Space.s4) })
        addView(status)
        setOnClickListener { open() }
        pressable()
    }

    private fun fade(card: LinearLayout, lead: View, paused: Boolean) {
        val a = if (paused) 0.45f else 1f
        lead.alpha = a
        for (i in 1 until card.childCount) card.getChildAt(i).alpha = a
    }

    private fun schedule(s: Schedules.Schedule): View {
        val w = Schedules.parse(s.spec)
        val (time, half) = w?.let { Wording.clock(c, it.time) } ?: (s.spec to "")
        val lead = c.row {
            addView(c.time(time, half).apply { (getChildAt(0) as TextView).apply { maxLines = 1; ellipsize = END } })
            addView(c.text(c.texts.line, w?.let(Wording::repeat).orEmpty(), Look.soft).apply { maxLines = 1; ellipsize = END }, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = c.dp(Space.s8) })
        }
        val status = c.row()
        fun paint(s: Schedules.Schedule) {
            status.removeAllViews()
            val (line, tone) = Wording.status(s)
            if (tone == Wording.Tone.GOOD) status.addView(c.glyph(R.drawable.ic_check, Look.good), lp(c.dp(Size.iconSmall), c.dp(Size.iconSmall)) { marginEnd = c.dp(Space.s4) })
            status.addView(c.text(c.texts.line, (line + Wording.aloud(s.say)).removePrefix(" · "), if (tone == Wording.Tone.EMBER) Look.ember else Look.soft))
        }
        paint(s)
        lateinit var card: LinearLayout
        val toggle = c.toggle(!s.paused, s.task) { on ->
            Schedules.setPaused(c, s.id, !on)
            Schedules.load(c).firstOrNull { it.id == s.id }?.let(::paint)
            fade(card, lead, !on)
            flipped(s.id)
        }
        card = shell(lead, status, s.task, toggle) { app.push(MittenActivity.Page.SAVED_TASK, SavedTaskRef.Schedule(s.id)) }
        fade(card, lead, s.paused)
        return card
    }

    private fun rule(r: Rules.Rule): View {
        val lead = c.row {
            addView(c.appIcon(r.pkg, Space.s32, Radius.r8), lp(c.dp(Space.s32), c.dp(Space.s32)) { marginEnd = c.dp(Space.s8) })
            addView(c.text(c.texts.section, Wording.appName(r), Look.ink, Weight.strong).apply { maxLines = 1; ellipsize = END; maxWidth = c.dp(Space.s128) })
            addView(c.text(c.texts.line, Wording.match(r), Look.soft).apply { maxLines = 1; ellipsize = END }, lp(WRAP_CONTENT, WRAP_CONTENT) { marginStart = c.dp(Space.s8) })
        }
        val line = c.text(c.texts.line, "", Look.soft)
        fun paint(paused: Boolean) {
            val start = if (paused) "paused" else if (Gate.isPrivate(r.pkg)) "resting. it's on your list of apps i stay out of" else if (Prefs.askFirst(c)) "asks before it starts" else "starts by itself"
            line.text = listOfNotNull(start, Wording.ALOUD.takeIf { r.say && Features.SPEECH }).joinToString(" · ")
        }
        paint(r.paused)
        val status = c.row { addView(line) }
        lateinit var card: LinearLayout
        val toggle = c.toggle(!r.paused, r.task) { on ->
            Rules.setPaused(c, r, !on)
            paint(!on)
            fade(card, lead, !on)
            flipped(r, !on)
        }
        card = shell(lead, status, r.task, toggle) { app.push(MittenActivity.Page.SAVED_TASK, SavedTaskRef.Rule(r)) }
        fade(card, lead, r.paused)
        return card
    }
}

class SavedTaskScreen(app: MittenActivity, private val ref: SavedTaskRef) : PageScreen(app) {
    private var drawn = ""
    private var shownSchedule: Schedules.Schedule? = null
    private var shownRule: Rules.Rule? = null
    private var pausedBanner: View? = null
    private var next: TextView? = null

    private fun recent(s: Schedules.Schedule) = Runs.list(c).filter { it.schedule == s.id && it.end != null }.take(3)

    private fun scheduleKey(s: Schedules.Schedule) = listOf(s, Agent.running, java.time.LocalDate.now(), recent(s).map { listOf(it.id, it.outcome, it.end) }).toString()

    private fun ruleKey(r: Rules.Rule) = listOf(r, Gate.isPrivate(r.pkg), Agent.running, Rules.skipped(r)).toString()

    override fun refresh() {
        when (ref) {
            is SavedTaskRef.Schedule -> {
                val s = Schedules.load(c).firstOrNull { it.id == ref.id } ?: return gone()
                val key = scheduleKey(s)
                if (key == drawn) return
                drawn = key
                shownSchedule = s
                body.removeAllViews()
                schedule(s)
            }
            is SavedTaskRef.Rule -> {
                val i = Rules.indexOf(c, ref.rule)
                if (i < 0) return gone()
                val r = Rules.load(c)[i]
                val key = ruleKey(r)
                if (key == drawn) return
                drawn = key
                shownRule = r
                body.removeAllViews()
                rule(r)
            }
        }
    }

    // Flipping the switch changes the banner and the next run in place, so the page doesn't jump and the switch keeps focus.
    // Only the flip is marked as drawn; anything else that changed since (a run's outcome, say) still rebuilds.
    private fun flipped(paused: Boolean) {
        pausedBanner?.visibility = if (paused) View.VISIBLE else View.GONE
        when (ref) {
            is SavedTaskRef.Schedule -> {
                val now = Schedules.load(c).firstOrNull { it.id == ref.id } ?: return refresh()
                next?.text = nextText(now)
                shownSchedule = shownSchedule?.copy(paused = now.paused, handled = now.handled)?.also { drawn = scheduleKey(it) }
            }
            is SavedTaskRef.Rule -> shownRule = shownRule?.copy(paused = paused)?.also { drawn = ruleKey(it) }
        }
        refresh()
    }

    private fun nextText(s: Schedules.Schedule) = Schedules.nextOf(s)?.let { Wording.at(c, it) } ?: if (s.paused) "paused" else "not planned"

    private fun gone() {
        body.removeAllViews()
        view.post { app.back() }
    }

    private fun top(tag: View, task: String, paused: Boolean) {
        body.addView(tag, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s8); marginStart = c.dp(Space.s4) })
        body.addView(Headline(c, task).apply { setPadding(c.dp(Space.s4), c.dp(Space.s16), c.dp(Space.s4), 0) })
        pausedBanner = c.banner("paused. i won't run this until you turn it back on.").also {
            it.visibility = if (paused) View.VISIBLE else View.GONE
            body.addView(it, lp { topMargin = c.dp(Space.s16) })
        }
    }

    // first: what a tap on the first row does.
    private fun facts(rows: List<Pair<String, View>>, first: (() -> Unit)? = null) {
        body.addView(c.card().apply {
            setPadding(c.dp(Space.s16), c.dp(Space.s4), c.dp(Space.s16), c.dp(Space.s4))
            rows.forEachIndexed { i, (k, v) ->
                if (i > 0) addView(View(c).apply { setBackgroundColor(Look.line) }, lp(MATCH_PARENT, c.dp(Border.hair)))
                addView(c.row {
                    minimumHeight = c.dp(Size.touch)
                    // Words wrap beside their label; a switch keeps its own width.
                    val words = v is TextView
                    addView(c.text(c.texts.row, k, Look.ink, Weight.strong), if (words) lp(WRAP_CONTENT) else lp(0, WRAP_CONTENT, 1f))
                    addView(v, (if (words) lp(0, WRAP_CONTENT, 1f) else lp(WRAP_CONTENT)).apply { marginStart = c.dp(Space.s16) })
                    if (i == 0 && first != null) {
                        setOnClickListener { first() }
                        pressable()
                    }
                })
            }
        }, lp { topMargin = c.dp(Space.s24) })
    }

    private fun value(s: CharSequence) = c.text(c.texts.line, s, Look.soft).apply { gravity = Gravity.END }

    private fun switch(on: Boolean, task: String, change: (Boolean) -> Unit) = c.toggle(on, task) { change(it); flipped(!it) }.apply {
        layoutParams = LinearLayout.LayoutParams(c.dp(Space.s48), c.dp(Size.touch))
    }

    private fun bottom(note: String) {
        body.addView(
            if (Agent.running) c.button("look", Btn.LINE) { c.startActivity(AskActivity.look(c)) }
            else c.button("run now", Btn.PRIMARY, R.drawable.ic_play) { runNow() },
            lp { topMargin = c.dp(Space.s16) },
        )
        body.addView(c.note(note))
    }

    // kind is "task" for a one-time task, "routine" or "rule".
    private fun end(task: String, kind: String, told: Boolean = true, delete: () -> Unit) {
        if (told) body.addView(c.note(if (kind == "task") "to change it, tell me. for example “make it 7 instead”." else "to change it, tell me. for example “move my milk order to 8”."))
        val gone = if (kind == "task") "“$task” won't happen. you can ask me again any time." else "“$task” won't run again. you can ask me to set it up again any time."
        body.addView(c.textButton("delete $kind", R.drawable.ic_trash) {
            app.confirm.show("delete this $kind?", gone, "yes, delete it") {
                delete()
                app.back()
            }
        }, lp(WRAP_CONTENT, WRAP_CONTENT) { topMargin = c.dp(Space.s12) })
    }

    private fun schedule(s: Schedules.Schedule) {
        top(c.tag((if (s.once) "once, " else "") + Wording.spoken(c, s), R.drawable.ic_clock), s.task, s.paused)
        val last: CharSequence = s.last?.let { l ->
            val word = Wording.outcome(l.title)
            val color = when (Wording.tone(l.title)) {
                Wording.Tone.GOOD -> Look.good
                Wording.Tone.EMBER -> Look.ember
                Wording.Tone.PLAIN -> Look.soft
            }
            SpannableStringBuilder(word).apply {
                setSpan(ForegroundColorSpan(color), 0, word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                append(" · ").append(Wording.at(c, l.at))
            }
        } ?: "not yet"
        val on = "turned on" to switch(!s.paused, s.task) { Schedules.setPaused(c, s.id, !it) }
        if (s.note) return note(s, value(last), on)
        val aloud = if (s.say && Features.SPEECH) listOf("answer" to value(Wording.ALOUD)) else emptyList()
        facts(if (s.once) listOf("when" to value(nextText(s)).also { next = it }) + aloud + on
        else listOf("next" to value(nextText(s)).also { next = it }, "last time" to value(last)) + aloud + on)
        bottom(listOfNotNull(
            "i'll do this once, then take it off the list.".takeIf { s.once },
            when {
                Prefs.askFirst(c) -> "orders, messages and payments wait for your ok."
                s.once -> "orders wait for your ok; card, upi and wallet payments wait for you."
                Schedules.orders(s) -> "its first order waits for your ok; after that it can order cash on delivery. card, upi and wallet payments wait for you."
                else -> "card, upi and wallet payments wait for you."
            },
            "if your phone is locked and i need the screen, i'll ask you to unlock first.",
        ).joinToString(" "))
        val log = recent(s)
        if (log.isNotEmpty()) {
            body.addView(c.section("last few times"))
            body.addView(c.group(log.map { RunRows.row(app, it, Wording.day(RunRows.date(it.start))) }))
        } else s.last?.let { l ->
            body.addView(c.section("last few times"))
            val mark = when (l.title) {
                "Done" -> Mark.GOOD
                "Didn't finish", Agent.TURN -> Mark.WARN
                "Stopped" -> Mark.STOPPED
                else -> Mark.QUIET
            }
            val line = l.text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
            val day = c.text(c.texts.line, Wording.day(java.time.Instant.ofEpochMilli(l.at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()), Look.soft)
            val r = c.groupRow(c.mark(mark), Wording.outcome(l.title), line, if (mark == Mark.WARN) Look.ember else Look.soft, day).apply { gravity = Gravity.TOP }
            (r.getChildAt(1) as? LinearLayout)?.getChildAt(1)?.let { (it as TextView).maxLines = 2; it.ellipsize = android.text.TextUtils.TruncateAt.END }
            body.addView(c.group(listOf(r)))
        }
        end(s.task, if (s.once) "task" else "routine") { Schedules.remove(c, s.id) }
    }

    private fun note(s: Schedules.Schedule, last: View, on: Pair<String, View>) {
        val at = Schedules.parse(s.spec)?.time ?: LocalTime.MIDNIGHT
        val time = Wording.clockText(c, at)
        facts(listOf("time" to value("$time\u00a0›").apply { contentDescription = time }, "last time" to last, on)) {
            TimePickerDialog(c, { _, h, m -> Schedules.move(c, s.id, LocalTime.of(h, m)); refresh() }, at.hour, at.minute, DateFormat.is24HourFormat(c)).show()
        }
        body.addView(c.button("run now", Btn.PRIMARY, R.drawable.ic_play) { Scheduler.start(c, s.id) }, lp { topMargin = c.dp(Space.s16) })
        body.addView(c.note("when there's nothing to tell, i stay quiet."))
        end(s.task, "routine", told = false) { Schedules.remove(c, s.id) }
    }

    private fun rule(r: Rules.Rule) {
        top(c.tag(Wording.spoken(r), R.drawable.ic_bell), r.task, r.paused)
        if (Gate.isPrivate(r.pkg)) body.addView(c.banner("resting. ${Wording.appName(r)} is on your list of apps i stay out of.", c.button("open the list", Btn.PRIMARY, small = true) {
            app.push(MittenActivity.Page.PRIVATE_APPS)
        }), lp { topMargin = c.dp(Space.s16) })
        facts(listOfNotNull(
            "next" to value("whenever it happens"),
            // A reason can be long; capped, it wraps under itself and leaves the label its room.
            Rules.skipped(r)?.let { "skipped" to value("${Wording.at(c, it.at)}, ${it.why}" + if (it.today > 1) " · ${it.today} today" else "").apply { maxWidth = c.dp(Space.s192) } },
            if (r.say && Features.SPEECH) "answer" to value(Wording.ALOUD) else null,
            "turned on" to switch(!r.paused, r.task) { Rules.setPaused(c, r, !it) },
        ))
        bottom(
            if (Prefs.askFirst(c)) "i'll ask before i start, every time."
            else "i start on my own. if your phone is locked, i'll ask you to unlock first. if it starts 6 times in an hour, i pause it.",
        )
        end(r.task, "rule") { Rules.remove(c, r) }
    }

    private fun runNow() {
        if (Agent.running) return c.startActivity(AskActivity.look(c))
        // Starting a run clears the stop latch, so a run just stopped gets the same grace the scheduler gives it.
        if (Agent.halted()) return c.startActivity(AskActivity.open(c, AskActivity.OPEN_FAILED, "i'm still stopping the last task. try again in a minute."))
        when (ref) {
            is SavedTaskRef.Schedule -> {
                // A countdown or unlock wait for this schedule ends here, or it would start a second run once this one is done.
                Scheduler.cancelPending(c, ref.id)
                Scheduler.start(c, ref.id, confirmed = true)
            }
            is SavedTaskRef.Rule -> Agent.runOrQueue(c, Shared.saved(ref.rule.task, ref.rule.said), ref.rule.task, watched = true)
        }
        c.startActivity(if (Agent.running) AskActivity.look(c) else AskActivity.open(c, AskActivity.OPEN_FAILED))
    }
}
