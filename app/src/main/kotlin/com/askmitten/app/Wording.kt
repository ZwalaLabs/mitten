package com.askmitten.app

import android.content.Context
import android.text.format.DateFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

// Words for one-time tasks, routines and rules, and the clock and day words the screens share.
object Wording {
    // The label Android's settings lists show for this build (app_name); with both installed, "Mitten" alone points at the other one.
    val APP = if (BuildConfig.DEBUG) "Mitten Dev" else "Mitten"

    enum class Tone { PLAIN, GOOD, EMBER }

    private val WEEKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    private val WEEKEND = setOf(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY)

    fun clock(ctx: Context, t: LocalTime): Pair<String, String> =
        if (DateFormat.is24HourFormat(ctx)) t.format(DateTimeFormatter.ofPattern("H:mm")) to ""
        else t.format(DateTimeFormatter.ofPattern("h:mm")) to (if (t.hour < 12) "am" else "pm")

    fun clockText(ctx: Context, t: LocalTime) = clock(ctx, t).let { (time, half) -> if (half.isEmpty()) time else "$time $half" }

    private fun short(d: DayOfWeek) = d.getDisplayName(TextStyle.SHORT, Locale.getDefault()).lowercase()

    fun day(d: LocalDate, today: LocalDate = LocalDate.now()): String = when (val n = ChronoUnit.DAYS.between(today, d)) {
        0L -> "today"
        1L -> "tomorrow"
        -1L -> "yesterday"
        else -> if (n in -6..6) short(d.dayOfWeek) else d.format(DateTimeFormatter.ofPattern("d MMM")).lowercase()
    }

    fun at(ctx: Context, t: LocalDateTime) = day(t.toLocalDate()) + ", " + clockText(ctx, t.toLocalTime())

    fun at(ctx: Context, millis: Long) = at(ctx, Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDateTime())

    fun repeat(w: Schedules.When): String = when (w) {
        is Schedules.When.Days -> when {
            w.days.size == 7 -> "every day"
            w.days == WEEKDAYS -> "weekdays"
            w.days == WEEKEND -> "weekends"
            w.days.size == 1 -> w.days.first().getDisplayName(TextStyle.FULL, Locale.getDefault()).lowercase() + "s"
            else -> w.days.sorted().joinToString(", ") { short(it) }
        }
        is Schedules.When.Every -> if (w.n == 1) "every day" else "every ${w.n} days"
        is Schedules.When.Once -> w.date?.let { day(it) } ?: "once"
    }

    // "today at 6:00 pm" for a one-time task, "every day at 7:00 am" for a routine.
    fun spoken(ctx: Context, s: Schedules.Schedule): String =
        Schedules.parse(s.spec)?.let { repeat(it) + " at " + clockText(ctx, it.time) } ?: s.spec

    // For the saved notice, which can sit in the shade past midnight: only today stays relative, other days read "Wed 9 Dec at 7:00 am".
    fun dated(ctx: Context, s: Schedules.Schedule): String {
        val once = Schedules.parse(s.spec) as? Schedules.When.Once ?: return spoken(ctx, s)
        val d = once.date
        if (d == null || d == LocalDate.now()) return spoken(ctx, s)
        return d.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())) + " at " + clockText(ctx, once.time)
    }

    fun noun(s: Schedules.Schedule) = if (s.once) "one-time task" else "routine"

    // What a schedule's kind looks like in a caption: "once", or how often a routine repeats.
    fun label(s: Schedules.Schedule) = if (s.once) "once" else Schedules.parse(s.spec)?.let(::repeat) ?: s.spec

    fun running(s: Schedules.Schedule) = Agent.running && Agent.origin == Scheduler.ORIGIN + s.id

    private fun today(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate() == LocalDate.now()

    fun outcome(title: String) = when (title) {
        "Done" -> "done"
        "Didn't finish" -> "couldn't do it"
        "Stopped" -> "you stopped me"
        "Missed" -> "missed"
        "Skipped" -> "skipped"
        else -> title.lowercase()
    }

    fun tone(title: String) = when (title) {
        "Done" -> Tone.GOOD
        "Didn't finish", Agent.TURN -> Tone.EMBER
        else -> Tone.PLAIN
    }

    fun status(s: Schedules.Schedule): Pair<String, Tone> {
        if (s.paused) return "paused" to Tone.PLAIN
        if (running(s)) return "running now" to Tone.PLAIN
        if (s.once) return "just this once" to Tone.PLAIN
        val next = Schedules.nextOf(s)?.let { "next " + day(it.toLocalDate()) }
        val last = s.last?.takeIf { today(it.at) } ?: return (next ?: "") to Tone.PLAIN
        return when (last.title) {
            "Done" -> listOfNotNull("done today", next).joinToString(" · ") to Tone.GOOD
            "Didn't finish" -> "couldn't do it today" to Tone.EMBER
            Agent.TURN -> "your turn today" to Tone.EMBER
            "Stopped" -> listOfNotNull("stopped today", next).joinToString(" · ") to Tone.PLAIN
            "Skipped" -> listOfNotNull("skipped today", next).joinToString(" · ") to Tone.PLAIN
            else -> listOfNotNull("missed today", next).joinToString(" · ") to Tone.PLAIN
        }
    }

    fun appName(r: Rules.Rule) = if (r.pkg == "*") "any app" else r.app

    // A rule or schedule saved to read its answer aloud says so wherever it is shown.
    const val ALOUD = "reads aloud"

    const val DRAFT_KEPT = "I didn't send it: it's a draft for you to send."

    const val NOT_SENT = "I didn't send it."

    fun aloud(say: Boolean) = if (say && Features.SPEECH) " · $ALOUD" else ""

    fun match(r: Rules.Rule) = listOfNotNull(
        r.from.takeIf { it.isNotEmpty() }?.let { "from $it" },
        r.match.takeIf { it.isNotEmpty() }?.let { "says “$it”" },
        r.cond.takeIf { it.isNotEmpty() }?.let { "if $it" },
    ).joinToString(" · ").ifEmpty { "any message" }

    // "when WhatsApp says “Mom”", "when Dave messages on WhatsApp", "when Dave messages on WhatsApp, if it's about rent".
    fun spoken(r: Rules.Rule) = "when " + (if (r.from.isNotEmpty()) "${r.from} messages on ${appName(r)}" + (if (r.match.isNotEmpty()) " saying “${r.match}”" else "")
        else "${appName(r)} " + if (r.match.isNotEmpty()) "says “${r.match}”" else "sends anything") +
        (if (r.cond.isNotEmpty()) ", if ${r.cond}" else "")
}
