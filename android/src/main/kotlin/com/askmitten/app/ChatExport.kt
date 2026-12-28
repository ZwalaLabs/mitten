package com.askmitten.app

import java.text.DateFormat
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

// Stored by name in client-ID.json: add names, never rename one.
enum class ChatMark { MEDIA, DELETED, EDITED }

data class ChatLine(val at: Long, val mine: Boolean, val text: String, val mark: ChatMark? = null)

// WhatsApp's exported .txt, kept free of Android so it can be unit tested. Dates and system lines follow the phone's language, so nothing here
// counts on English words except the markers; a marker in another language stays as the text WhatsApp wrote.
object ChatExport {
    sealed class Read {
        data class Chat(val name: String, val lines: List<ChatLine>) : Read()
        object Group : Read()
        // Two people, neither of them the one the file is named after: guessing could swap the sides.
        object Unsure : Read()
        object NotAChat : Read()
    }

    private class Stamp(val a: Int, val b: Int, val c: Int, val yearFirst: Boolean, val time: LocalTime) {
        fun date(monthFirst: Boolean): LocalDate? = runCatching {
            if (yearFirst) LocalDate.of(a, b, c) else LocalDate.of(if (c < 100) 2000 + c else c, if (monthFirst) a else b, if (monthFirst) b else a)
        }.getOrNull()
    }

    private class Raw(val stamp: Stamp, val who: String?, val text: StringBuilder)

    // Direction marks WhatsApp puts around names, dates and placeholders; they hide a match and show nothing.
    private val MARKS = Regex("[\u200e\u200f\u061c\u202a-\u202e\u2066-\u2069\ufeff]")
    // \p{Nd}, not \d: Arabic phones write ٢٩/١٢/٢٠٢٦, and \d means different things on Android and in unit tests. Android also reads "[:" as a named class.
    private val HEADER = Regex("""(\p{Nd}{1,4})([./-]) ?(\p{Nd}{1,2})\2 ?(\p{Nd}{1,4})([^\p{Nd}]{1,16})(\p{Nd}{1,2})[.:](\p{Nd}{2})([^\p{Nd}:\-–]{0,16}) [-–] (.*)""")
    private val TITLE = Regex("WhatsApp Chat (?:with|-) (.+)", RegexOption.IGNORE_CASE)
    private val FILE = Regex("""(.+\.\w{2,5}) \(file attached\)""")
    private const val EDITED = "<This message was edited>"
    private val DELETED = setOf("This message was deleted", "You deleted this message")

    fun read(text: String, title: String, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): Read {
        val raw = split(text, locale)
        val named = title.replace(MARKS, "").replace(Regex("(?i)\\.(txt|zip)$"), "").replace(Regex(" ?\\(\\d+\\)$"), "").trim()
        val name = TITLE.matchEntire(named)?.groupValues?.get(1)
        val people = raw.mapNotNull { it.who }.distinct()
        if (people.isEmpty()) return Read.NotAChat
        // "Arjun created group “Site visit”", in any language: only a group's own lines put its name in quotes.
        val made = Regex("[\"“”„«「]" + Regex.escape(name ?: named) + "[\"“”»」]")
        if (people.size > 2 || raw.any { it.who == null && made.containsMatchIn(it.text) }) return Read.Group
        val them = people.filter { if (name != null) same(it, name) else Contacts.fits(it, named) }.maxByOrNull { it.length }
        if (them == null && people.size == 2) return Read.Unsure
        val monthFirst = monthFirst(raw.map { it.stamp }, locale)
        val lines = raw.mapNotNull { r ->
            val who = r.who ?: return@mapNotNull null
            val at = r.stamp.date(monthFirst)?.atTime(r.stamp.time)?.atZone(zone)?.toInstant()?.toEpochMilli() ?: return@mapNotNull null
            line(at, who != them, r.text.toString().trim())
        }
        return if (lines.isEmpty()) Read.NotAChat else Read.Chat(them ?: name ?: named, lines)
    }

    // A file name can't hold every character a contact's name can, so punctuation doesn't count.
    private fun same(a: String, b: String) = a == b || a.filter { it.isLetterOrDigit() }.let { it.isNotEmpty() && it.equals(b.filter { c -> c.isLetterOrDigit() }, ignoreCase = true) }

    private fun split(text: String, locale: Locale): List<Raw> {
        val halves = DateFormatSymbols.getInstance(locale).amPmStrings.map(::half)
        val out = ArrayList<Raw>()
        var shape: String? = null
        text.replace(MARKS, "").lineSequence().forEach { l ->
            val m = HEADER.matchEntire(l.replace('\u202f', ' ').replace('\u00a0', ' '))
            val stamp = m?.let { stamp(it, halves) }
            // One export writes every header the same way, so a line that only looks like one ("29.12. 18:00 - site visit") is part of a message.
            val s = m?.groupValues?.let { g -> "${g[2]} ${g[1].length == 4} ${g[4].length} ${g[5].first()} ${g[8].isBlank()}" }
            if (stamp == null || s != (shape ?: s)) {
                out.lastOrNull()?.text?.append('\n')?.append(l)
                return@forEach
            }
            shape = s
            // From the line as written, so a no-break space inside a message stays.
            val rest = l.takeLast(m.groupValues[9].length)
            val colon = rest.indexOf(": ").takeIf { it > 0 } ?: (rest.length - 1).takeIf { it > 0 && rest.endsWith(":") }
            out += Raw(stamp, colon?.let { rest.take(it).trim() }, StringBuilder(if (colon == null) rest else rest.drop(colon + 1).trimStart()))
        }
        return out
    }

    private fun stamp(m: MatchResult, halves: List<String>): Stamp? {
        val g = m.groupValues
        // Chinese, Japanese and Korean write the half of the day before the time.
        val said = listOf(half(g[5]), half(g[8]))
        val am = said.any { it.startsWith("am") || it == halves[0] }
        val pm = said.any { it.startsWith("pm") || it == halves[1] }
        val h = g[6].toInt()
        val hour = if (pm && h < 12) h + 12 else if (am && h == 12) 0 else h
        val time = runCatching { LocalTime.of(hour, g[7].toInt()) }.getOrNull() ?: return null
        return Stamp(g[1].toInt(), g[3].toInt(), g[4].toInt(), g[1].length == 4, time)
    }

    private fun half(s: String) = s.lowercase().filter { it.isLetter() }

    // The phone's own order, unless the file reads better the other way: a month above 12, or days that run backwards, count against an order.
    private fun monthFirst(stamps: List<Stamp>, locale: Locale): Boolean {
        val pattern = (DateFormat.getDateInstance(DateFormat.SHORT, locale) as? SimpleDateFormat)?.toPattern().orEmpty()
        val phone = pattern.indexOf('M') < pattern.indexOf('d')
        return listOf(phone, !phone).minByOrNull { order ->
            val days = stamps.map { it.date(order) }
            days.count { it == null } + days.filterNotNull().zipWithNext().count { (a, b) -> b < a }
        }!!
    }

    private fun line(at: Long, mine: Boolean, text: String): ChatLine {
        val first = text.substringBefore('\n')
        val under = text.substringAfter('\n', "")
        FILE.matchEntire(first)?.let { return ChatLine(at, mine, (it.groupValues[1] + "\n" + under).trim(), ChatMark.MEDIA) }
        return when {
            first == "<Media omitted>" -> ChatLine(at, mine, under.trim(), ChatMark.MEDIA)
            text.trimEnd('.') in DELETED -> ChatLine(at, mine, "", ChatMark.DELETED)
            text.endsWith(EDITED) -> ChatLine(at, mine, text.removeSuffix(EDITED).trim(), ChatMark.EDITED)
            else -> ChatLine(at, mine, text)
        }
    }
}
