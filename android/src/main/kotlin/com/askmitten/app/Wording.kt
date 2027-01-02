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

    // Said when a task the user started shows no step yet, so the wait doesn't feel broken.
    const val ACK = "on it."

    // How the note about what is pending ends when there is nothing to tell.
    const val NOTHING = "Nothing"

    // Ends the question before a routine's first delete; the routine's later single deletes go without one (Schedules.deleteOk).
    const val ROUTINE_FIRST_DELETE = "this is the first time this routine deletes something, so i'm checking with you. after your yes, it deletes single items like this one without asking."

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

    // "a WhatsApp call", "an Instagram call": by the label's first letter, which is close enough for app names.
    fun aOr(label: String) = (if (label.firstOrNull()?.lowercaseChar() in setOf('a', 'e', 'i', 'o', 'u')) "an " else "a ") + label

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
        if (s.once) return if (s.last == null) "just this once" to Tone.PLAIN else "couldn't do it" to Tone.EMBER
        val next = Schedules.nextOf(s)?.let { "next " + day(it.toLocalDate()) }
        val last = s.last?.takeIf { today(it.at) } ?: return (next ?: "") to Tone.PLAIN
        return when (last.title) {
            "Done" -> listOfNotNull("done today", next).joinToString(" · ") to Tone.GOOD
            "Didn't finish" -> "couldn't do it today" to Tone.EMBER
            Agent.TURN -> "your turn today" to Tone.EMBER
            "Stopped" -> listOfNotNull("stopped today", next).joinToString(" · ") to Tone.PLAIN
            "Skipped" -> listOfNotNull("skipped today", next).joinToString(" · ") to Tone.PLAIN
            NOTHING -> listOfNotNull("nothing pending today", next).joinToString(" · ") to Tone.PLAIN
            else -> listOfNotNull("missed today", next).joinToString(" · ") to Tone.PLAIN
        }
    }

    fun appName(r: Rules.Rule) = if (r.pkg == "*") "any app" else r.app

    // A rule or schedule saved to read its answer aloud says so wherever it is shown.
    const val ALOUD = "reads aloud"

    const val DRAFT_KEPT = "I didn't send it: it's a draft for you to send."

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

    // Mitten's own line under a reply when the agent saved a fact without asking; the memory page forgets it.
    fun remembered(text: String, old: String?, room: Boolean = false) = "Remembered: \u201c$text\u201d" +
        (old?.let { if (room) ". To make room, forgot \u201c$it\u201d, the one least likely to matter" else ", instead of \u201c$it\u201d" } ?: "") + "."

    // Said after the answer, which is clipped to its first sentences, so someone who can't read still hears that a fact was kept.
    fun rememberedAloud(count: Int, forgot: Boolean) = (if (count > 1) "i'll remember those." else "i'll remember that.") +
        if (forgot) " to make room, i forgot the one least likely to matter." else ""

    // Mitten's own line under a run's answer, so a message it held back is never reported as sent.
    fun heldBack(chats: List<String>) = chats.distinct().let { c ->
        val names = c.map { "\u201c$it\u201d" }.let { n -> if (n.size == 1) n[0] else n.dropLast(1).joinToString(", ") + " and " + n.last() }
        (if (c.size == 1) "Not sent: the message to " else "Not sent: the messages to ") + names +
            ", since I couldn't confirm who " + (if (c.size == 1) "it was" else "they were") + " for. " + (if (c.size == 1) "It's" else "They're") + " in your notifications."
    }
}
