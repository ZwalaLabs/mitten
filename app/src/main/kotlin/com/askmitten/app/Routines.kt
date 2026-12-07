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

// Words for schedules and rules, which the user sees as one thing: a routine.
object Routines {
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
        is Schedules.When.Once -> "once" + (w.date?.let { ", " + it.format(DateTimeFormatter.ofPattern("d MMM")).lowercase() } ?: "")
    }

    fun spoken(ctx: Context, s: Schedules.Schedule): String =
        Schedules.parse(s.spec)?.let { repeat(it) + " at " + clockText(ctx, it.time) } ?: s.spec

    fun running(s: Schedules.Schedule) = Agent.running && Agent.origin == Scheduler.ORIGIN + s.id

    private fun today(millis: Long) = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate() == LocalDate.now()

    fun outcome(title: String) = when (title) {
        "Done" -> "done"
        "Didn't finish" -> "didn't finish"
        "Stopped" -> "you stopped me"
        "Missed" -> "missed"
        "Skipped" -> "skipped"
        else -> title.lowercase()
    }

    fun tone(title: String) = when (title) {
        "Done" -> Tone.GOOD
        "Didn't finish" -> Tone.EMBER
        else -> Tone.PLAIN
    }

    fun status(s: Schedules.Schedule): Pair<String, Tone> {
        if (s.paused) return "paused" to Tone.PLAIN
        if (running(s)) return "running now" to Tone.PLAIN
        val next = Schedules.nextOf(s)?.let { "next " + day(it.toLocalDate()) }
        val last = s.last?.takeIf { today(it.at) } ?: return (next ?: "") to Tone.PLAIN
        return when (last.title) {
            "Done" -> listOfNotNull("done today", next).joinToString(" · ") to Tone.GOOD
            "Didn't finish" -> "didn't finish today" to Tone.EMBER
            "Stopped" -> listOfNotNull("stopped today", next).joinToString(" · ") to Tone.PLAIN
            "Skipped" -> listOfNotNull("skipped today", next).joinToString(" · ") to Tone.PLAIN
            else -> listOfNotNull("missed today", next).joinToString(" · ") to Tone.PLAIN
        }
    }

    fun appName(r: Triggers.Rule) = if (r.pkg == "*") "any app" else r.app

    fun match(r: Triggers.Rule) = if (r.match.isNotEmpty()) "says “${r.match}”" else "any message"

    fun spoken(r: Triggers.Rule) = "when ${appName(r)} " + if (r.match.isNotEmpty()) "says “${r.match}”" else "sends anything"

    fun soonest(ctx: Context): Pair<Schedules.Schedule, LocalDateTime>? =
        Schedules.load(ctx).mapNotNull { s -> Schedules.nextOf(s)?.let { s to it } }.minByOrNull { it.second }

    fun on(ctx: Context) = Schedules.load(ctx).count { !it.paused } + Triggers.load(ctx).count { !it.paused }
}
