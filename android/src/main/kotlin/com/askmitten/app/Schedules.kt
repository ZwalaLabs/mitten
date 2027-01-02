package com.askmitten.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.UUID

object Schedules {
    const val GRAMMAR_EVERY = "use one of: daily HH:MM, weekdays HH:MM, weekends HH:MM, mon,wed,fri HH:MM, every Nd HH:MM [from YYYY-MM-DD] (24-hour, phone's local time); for a single time use phone once \"HH:MM\" \"task\""
    const val GRAMMAR_ONCE = "use +10m for 10 minutes from now, HH:MM for the next time it comes round, or YYYY-MM-DD HH:MM (24-hour, phone's local time)"
    private const val MAX_SCHEDULES = 20
    // Mitten's own routine: its task is these words, and it posts a note from the saved pages instead of starting a run.
    const val PENDING = "tell me what's pending"

    fun isNote(task: String) = task.equals(PENDING, ignoreCase = true)

    class Last(val at: Long, val title: String, val text: String)

    data class Schedule(
        val id: String,
        val spec: String,
        val task: String,
        val paused: Boolean = false,
        val created: Long = System.currentTimeMillis(),
        val anchor: String? = null,
        val last: Last? = null,
        // The latest due time already started, missed or skipped, so a later check never repeats it.
        val handled: String? = null,
        // Saved from a request to read its answer aloud.
        val say: Boolean = false,
        // The shop app (and site, in a browser) and task a yes to this routine's order was given for (orderKey): later runs may
        // order there without one.
        val orderOk: String? = null,
        // False for a task saved as draft-only, whose runs never send; null for every other.
        val sends: Boolean? = null,
        // Whether the routine places orders, as the order check read its task at save time; null when it wasn't asked or couldn't answer.
        val orders: Boolean? = null,
        // The task a yes to this routine's deletes was given for (deleteKey): later runs may delete one item at a time without one.
        val deleteOk: String? = null,
        // What the user said when this was saved from text they shared: the task itself is then not their words (Shared.saved).
        val said: String? = null,
    ) {
        // A one-time task, which the user sees apart from a routine; the spec is the only place that says which.
        val once get() = parse(spec) is When.Once

        val note get() = isNote(task)
    }

    sealed class When(val time: LocalTime) {
        class Days(val days: Set<DayOfWeek>, time: LocalTime) : When(time)
        class Every(val n: Int, time: LocalTime, val from: LocalDate? = null) : When(time)
        class Once(val date: LocalDate?, time: LocalTime) : When(time)
    }

    private val DAYS = mapOf(
        "mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY,
    )
    private val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)

    fun parse(spec: String): When? {
        val parts = spec.trim().lowercase().replace(Regex("\\s*,\\s*"), ",").split(Regex("\\s+"))
        if (parts.size == 5 && parts[0] == "every" && parts[3] == "from") {
            val from = runCatching { LocalDate.parse(parts[4]) }.getOrNull() ?: return null
            return (parse(parts.take(3).joinToString(" ")) as? When.Every)?.let { When.Every(it.n, it.time, from) }
        }
        val time = parts.lastOrNull()?.let(::time) ?: return null
        return when {
            parts.size == 2 && parts[0] == "daily" -> When.Days(DayOfWeek.values().toSet(), time)
            parts.size == 2 && parts[0] == "weekdays" -> When.Days(WEEKDAYS, time)
            parts.size == 2 && parts[0] == "weekends" -> When.Days(setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY), time)
            // Whole days only: a routine every few minutes or hours would keep taking over the phone.
            parts.size == 3 && parts[0] == "every" -> Regex("(\\d{1,2})d").matchEntire(parts[1])?.groupValues?.get(1)?.toInt()
                ?.takeIf { it in 1..60 }?.let { When.Every(it, time) }
            parts.size == 2 && parts[0] == "once" -> When.Once(null, time)
            parts.size == 3 && parts[0] == "once" -> runCatching { LocalDate.parse(parts[1]) }.getOrNull()?.let { When.Once(it, time) }
            parts.size == 2 -> parts[0].split(",").map { DAYS[it] ?: return null }.toSet().takeIf { it.isNotEmpty() }?.let { When.Days(it, time) }
            else -> null
        }
    }

    // "+10m" or "+2h" from now, to the second, so "in 2 minutes" is two minutes and not up to one less.
    fun later(spec: String, now: LocalDateTime): When.Once? {
        val m = Regex("(?:once\\s+)?\\+(\\d{1,4})\\s*([mh])").matchEntire(spec.trim().lowercase()) ?: return null
        val n = m.groupValues[1].toLong().takeIf { it > 0 } ?: return null
        val at = now.withNano(0).plusMinutes(if (m.groupValues[2] == "h") n * 60 else n)
        return When.Once(at.toLocalDate(), at.toLocalTime())
    }

    private fun time(s: String): LocalTime? = Regex("([01]?\\d|2[0-3]):([0-5]\\d)(?::([0-5]\\d))?").matchEntire(s)?.let {
        LocalTime.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].ifEmpty { "0" }.toInt())
    }

    private fun clock(t: LocalTime) = t.format(DateTimeFormatter.ofPattern("H:mm"))

    // A spec keeps the seconds a relative time gave it; one typed as HH:MM has none.
    private fun stamp(t: LocalTime) = t.format(DateTimeFormatter.ofPattern(if (t.second == 0) "H:mm" else "H:mm:ss"))

    fun sentence(w: When): String = when (w) {
        is When.Days -> when {
            w.days.size == 7 -> "Every day at ${clock(w.time)}"
            w.days == WEEKDAYS -> "Every weekday at ${clock(w.time)}"
            w.days == setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY) -> "Every weekend day at ${clock(w.time)}"
            else -> "Every " + w.days.sorted().joinToString(", ") { it.name.lowercase().replaceFirstChar(Char::uppercase) } + " at ${clock(w.time)}"
        }
        is When.Every -> if (w.n == 1) "Every day at ${clock(w.time)}" else "Every ${w.n} days at ${clock(w.time)}"
        is When.Once -> (w.date?.let { it.format(DateTimeFormatter.ofPattern("EEE d MMM")) + " at " } ?: "At ") + clock(w.time)
    }

    // The first due moment strictly after `after`; null once a one-time schedule has passed.
    fun next(w: When, anchor: LocalDate?, after: LocalDateTime): LocalDateTime? = when (w) {
        is When.Days -> (0..7).map { after.toLocalDate().plusDays(it.toLong()).atTime(w.time) }
            .firstOrNull { it.isAfter(after) && it.dayOfWeek in w.days }
        is When.Every -> {
            val start = anchor ?: after.toLocalDate()
            var d = start
            if (d.atTime(w.time) <= after) {
                val gap = ChronoUnit.DAYS.between(start, after.toLocalDate())
                d = start.plusDays((gap / w.n) * w.n)
                while (d.atTime(w.time) <= after) d = d.plusDays(w.n.toLong())
            }
            d.atTime(w.time)
        }
        is When.Once -> (w.date?.atTime(w.time) ?: after.toLocalDate().atTime(w.time).let { if (it.isAfter(after)) it else it.plusDays(1) })
            .takeIf { it.isAfter(after) }
    }

    // phone every still takes "once …" from prompts written before phone once existed; it saves a one-time task.
    // What the user approves: the spec pinned to dates, so what runs is exactly what was shown.
    class Plan(val spec: String, val anchor: LocalDate?, val first: LocalDateTime, val text: String)

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM")

    fun resolve(ctx: Context, spec: String, once: Boolean = false, now: LocalDateTime = now()): Any {
        val w = (if (once) later(spec, now) else null) ?: parse(spec)?.takeIf { !once || it is When.Once }
            ?: return if (once) "error: can't read \"${spec.removePrefix("once ")}\"; $GRAMMAR_ONCE" else "error: can't read \"$spec\"; $GRAMMAR_EVERY"
        if (load(ctx).size >= MAX_SCHEDULES) return "error: $MAX_SCHEDULES one-time tasks and routines are saved already; cancel one first"
        return when (w) {
            is When.Every -> {
                val anchor = w.from ?: next(When.Every(1, w.time), null, now)!!.toLocalDate()
                val first = next(w, anchor, now)!!
                Plan("every ${w.n}d ${clock(w.time)}", anchor, first, "${sentence(w)}, first on ${first.format(DAY)}")
            }
            is When.Once -> {
                val first = next(w, null, now) ?: return "error: that time has already passed"
                val pinned = When.Once(first.toLocalDate(), w.time)
                Plan("once ${first.toLocalDate()} ${stamp(w.time)}", null, first, sentence(pinned))
            }
            is When.Days -> {
                val first = next(w, null, now)!!
                val canon = spec.trim().lowercase().replace(Regex("\\s*,\\s*"), ",").replace(Regex("\\s+"), " ")
                Plan(canon, null, first, "${sentence(w)}, first on ${first.format(DAY)}")
            }
        }
    }

    private var cache: List<Schedule>? = null

    private fun file(ctx: Context) = File(ctx.filesDir, "schedules.json")

    @Synchronized
    fun load(ctx: Context): List<Schedule> {
        cache?.let { return it }
        val f = file(ctx)
        val list = if (!f.isFile) emptyList() else runCatching {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Schedule(
                    o.getString("id"), o.getString("when"), o.getString("task"), o.optBoolean("paused"), o.optLong("created"),
                    o.optString("anchor").ifEmpty { null },
                    o.optJSONObject("last")?.let { Last(it.getLong("at"), it.getString("title"), it.getString("text")) },
                    o.optString("handled").ifEmpty { null },
                    o.optBoolean("say"),
                    o.optString("orderOk").ifEmpty { null },
                    if (o.has("sends")) o.optBoolean("sends") else null,
                    if (o.has("orders")) o.optBoolean("orders") else null,
                    o.optString("deleteOk").ifEmpty { null },
                    o.optString("said").ifEmpty { null },
                )
            }
        }.getOrElse { emptyList() }
        cache = list
        return list
    }

    @Synchronized
    private fun save(ctx: Context, list: List<Schedule>) {
        val a = JSONArray()
        list.forEach { s ->
            a.put(
                JSONObject().put("id", s.id).put("when", s.spec).put("task", s.task).put("paused", s.paused).put("created", s.created)
                    .apply { s.anchor?.let { put("anchor", it) } }
                    .apply { s.last?.let { put("last", JSONObject().put("at", it.at).put("title", it.title).put("text", it.text)) } }
                    .apply { s.handled?.let { put("handled", it) } }
                    .apply { if (s.say) put("say", true) }
                    .apply { s.orderOk?.let { put("orderOk", it) } }
                    .apply { s.sends?.let { put("sends", it) } }
                    .apply { s.orders?.let { put("orders", it) } }
                    .apply { s.deleteOk?.let { put("deleteOk", it) } }
                    .apply { s.said?.let { put("said", it) } },
            )
        }
        val f = file(ctx)
        File(f.path + ".tmp").apply { writeText(a.toString(2)); renameTo(f) }
        cache = list
    }

    fun now(): LocalDateTime = LocalDateTime.now(ZoneId.systemDefault())

    fun nextOf(s: Schedule, after: LocalDateTime = now()): LocalDateTime? =
        if (s.paused) null else parse(s.spec)?.let { next(it, s.anchor?.let(LocalDate::parse), after) }

    // The oldest due time not yet handled, looking back at most a day; null if nothing is due.
    fun dueOf(s: Schedule, now: LocalDateTime): LocalDateTime? {
        if (s.paused) return null
        val w = parse(s.spec) ?: return null
        val floor = listOfNotNull(
            now.minusDays(1),
            s.handled?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() },
            java.time.Instant.ofEpochMilli(s.created).atZone(ZoneId.systemDefault()).toLocalDateTime(),
        ).max()
        return next(w, s.anchor?.let(LocalDate::parse), floor)?.takeIf { !it.isAfter(now) }
    }

    @Synchronized
    fun touch(ctx: Context, id: String, due: LocalDateTime) {
        save(ctx, load(ctx).map { if (it.id == id) it.copy(handled = due.toString()) else it })
    }

    // where is the shop app, or app/site in a browser. Keyed by the task too, so a routine whose task changes asks again
    // before its next order.
    private fun orderKey(s: Schedule, where: String) = where + " " + Integer.toHexString(s.task.hashCode())

    // Where this routine's order was approved, while its task is unchanged; null otherwise.
    fun orderedAt(s: Schedule): String? =
        s.orderOk?.takeIf { !s.once }?.substringBeforeLast(' ')?.takeIf { s.orderOk == orderKey(s, it) }

    fun orderApproved(ctx: Context, id: String, where: String) = load(ctx).firstOrNull { it.id == id }?.let { !it.once && it.orderOk == orderKey(it, where) } == true

    @Synchronized
    fun approveOrder(ctx: Context, id: String, where: String) {
        val list = load(ctx)
        val s = list.firstOrNull { it.id == id }?.takeIf { !it.once && it.orderOk != orderKey(it, where) } ?: return
        save(ctx, list.map { if (it.id == id) it.copy(orderOk = orderKey(s, where)) else it })
    }

    // A routine that orders, by the order check or by an order the user already said yes to; its page promises cash on delivery only then.
    fun orders(s: Schedule) = !s.once && (s.orders == true || orderedAt(s) != null)

    // A cheap model call reads the task in any language, so a routine's page never promises orders for one that only reminds or checks.
    fun ordering(task: String) = listOf(
        "You read a task that a phone assistant will run by itself on a schedule. Answer with one word, yes or no.\n" +
            "Say yes only if doing the task places an order or buys something: food, groceries, a ride, a ticket, a product. Checking prices, " +
            "tracking an order, reminding the user to order, or writing a shopping list is no. Examples:\n" +
            "order 1 litre of Amul milk on Blinkit: yes\nreorder my usual biryani from Narmada on Swiggy: yes\npide un taxi a la oficina con Cabify: yes\n" +
            "buy the cheapest flight to Lagos if it's under 300 dollars: yes\ntell me to order milk: no\ncheck if my parcel from Lucía shipped: no\n" +
            "send Kenji the shopping list: no\nwhat's on my calendar today: no",
        "Task: $task\n\nYes or no?",
    )

    // Null when the check couldn't answer, or on an engine without one.
    fun ordered(ctx: Context, task: String): Boolean? =
        if (!Prefs.inApp(ctx)) null else runCatching { Endpoint.yes(ctx, ordering(task), RunSource.USER, "order check") }.getOrNull()

    private fun deleteKey(s: Schedule) = Integer.toHexString(s.task.hashCode())

    // Whether this routine's user said yes to its deletes in an earlier run, while its task is unchanged.
    fun deletesApproved(ctx: Context, id: String) = load(ctx).firstOrNull { it.id == id }?.let { !it.once && it.deleteOk == deleteKey(it) } == true

    @Synchronized
    fun approveDelete(ctx: Context, id: String) {
        val list = load(ctx)
        val s = list.firstOrNull { it.id == id }?.takeIf { !it.once && it.deleteOk != deleteKey(it) } ?: return
        save(ctx, list.map { if (it.id == id) it.copy(deleteOk = deleteKey(s)) else it })
    }

    fun describe(s: Schedule) = parse(s.spec)?.let(::sentence) ?: s.spec

    // Scheduler.plan is always called after this object's lock is released: the scheduler holds its own lock while it reads schedules.
    fun add(ctx: Context, plan: Plan, task: String, say: Boolean = false, orders: Boolean? = null, said: String? = null): String {
        val s = synchronized(this) {
            if (!plan.first.isAfter(now())) return "error: that time passed while waiting for the user; ask again with a later time"
            Schedule(UUID.randomUUID().toString().take(6), plan.spec, task.trim(), anchor = plan.anchor?.toString(), handled = now().toString(), say = say, orders = orders, said = said)
                .also { save(ctx, load(ctx) + it) }
        }
        Scheduler.plan(ctx)
        Analytics.capture("saved_task_created", "kind" to if (s.once) "once" else "routine", "from" to "agent", "say" to say)
        return "saved ${Wording.noun(s)} ${s.id}: ${describe(s)}: ${s.task}\n" + Rules.promise(ctx, s.task, routine = !s.once) + SavedTasks.list(ctx)
    }

    // Saved once, with the first client, so it stays gone when the user deletes it.
    fun tellPending(ctx: Context) {
        if (Prefs.tellPendingSaved(ctx)) return
        synchronized(this) {
            if (load(ctx).none { it.note }) save(ctx, load(ctx) + Schedule(UUID.randomUUID().toString().take(6), "daily 8:30", PENDING, handled = now().toString()))
        }
        Prefs.setTellPendingSaved(ctx)
        Scheduler.plan(ctx)
    }

    fun move(ctx: Context, id: String, time: LocalTime) {
        synchronized(this) {
            save(ctx, load(ctx).map { if (it.id == id) it.copy(spec = it.spec.substringBeforeLast(' ') + " " + clock(time), handled = now().toString()) else it })
        }
        Scheduler.plan(ctx)
    }

    fun remove(ctx: Context, id: String): String {
        Rules.hideSaved(ctx, id)
        synchronized(this) {
            val list = load(ctx)
            if (list.none { it.id == id }) return "error: nothing saved has id $id; run `phone saved`"
            save(ctx, list.filter { it.id != id })
        }
        Prefs.markDeleted(ctx, "schedule:$id")
        Scheduler.plan(ctx)
        return "cancelled\n" + SavedTasks.list(ctx)
    }

    fun setPaused(ctx: Context, id: String, paused: Boolean) {
        synchronized(this) {
            save(ctx, load(ctx).map { if (it.id == id) it.copy(paused = paused, handled = if (paused) it.handled else now().toString()) else it })
        }
        Scheduler.plan(ctx)
    }

    // keep: a one-time task stays on the list, for the user to run by hand.
    fun finished(ctx: Context, id: String, title: String, text: String, keep: Boolean = false) {
        val s = synchronized(this) {
            val list = load(ctx)
            val s = list.firstOrNull { it.id == id } ?: return
            val last = Last(System.currentTimeMillis(), title, text.take(500))
            // A one-time schedule is done once it has run or been missed.
            save(ctx, if (s.once && !keep) list.filter { it.id != id } else list.map { if (it.id == id) it.copy(last = last) else it })
            s
        }
        if (s.once) Rules.hideSaved(ctx, id)
        // A run reports itself; a schedule that never ran would otherwise vanish without a word.
        if (title == "Missed" || title == "Skipped") {
            // A routine comes round again, and the notice about screen access already speaks for it.
            if (s.once || !Checks.accessOff(ctx)) Agent.notifyUser(ctx, Agent.ID_MISSED + (s.id.hashCode() and 0xfff), "$title: ${s.task}", text, emptyList(), shown = "$title: your ${Wording.noun(s)}")
            Runs.missed(ctx, if (s.once) RunSource.ONCE else RunSource.ROUTINE, s.id, s.task, text)
        }
        Scheduler.plan(ctx)
        // The outcome lands after the run's own change notice, so an open on-my-own page would otherwise keep the old one.
        Agent.onChange?.invoke()
    }

    fun lines(ctx: Context, once: Boolean): List<String> {
        val f = DateTimeFormatter.ofPattern("EEE d MMM H:mm")
        return load(ctx).filter { it.once == once }.map { s ->
            val next = nextOf(s)?.format(f) ?: "never"
            "${s.id}. ${describe(s)}: ${s.task}" + (if (s.paused) " (paused)" else " · next $next") +
                (s.last?.let { " · last: ${it.title}" } ?: "") + Wording.aloud(s.say)
        }
    }
}

// One-time tasks, routines and rules together: what phone saved lists and the on-my-own page shows.
object SavedTasks {
    fun list(ctx: Context): String {
        val parts = listOf("once" to Schedules.lines(ctx, true), "routines" to Schedules.lines(ctx, false), (if (ctx.readsNotifications()) "rules" else "rules (all asleep: notification reading is off for Mitten)") to Rules.lines(ctx))
            .filter { it.second.isNotEmpty() }
        if (parts.isEmpty()) return "(nothing saved)"
        return parts.joinToString("\n") { (head, lines) -> "$head:\n" + lines.joinToString("\n") }
    }
}
