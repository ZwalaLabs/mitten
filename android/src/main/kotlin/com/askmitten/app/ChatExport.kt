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
        // titled: the name the file alone gives. me: the user's own name, known only once the other person has written too.
        data class Chat(val name: String, val titled: String, val me: String?, val lines: List<ChatLine>) : Read()
        object Group : Read()
        // Nobody the file is named after, and not the user alone either: guessing could swap the sides.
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
    // Dots match everything: text pasted from a note or a PDF can hold U+2028, which isn't a new line here.
    private val HEADER = Regex("""(\p{Nd}{1,4})([./-]) ?(\p{Nd}{1,2})\2 ?(\p{Nd}{1,4})([^\p{Nd}]{1,16})(\p{Nd}{1,2})[.:](\p{Nd}{2})([^\p{Nd}:\-–]{0,16}) [-–] (.*)""", RegexOption.DOT_MATCHES_ALL)
    private val TITLE = Regex("WhatsApp Chat (?:with|-) (.+)", RegexOption.IGNORE_CASE)
    private val FILE = Regex("""(.+\.\w{2,5}) \(file attached\)""")
    private val FILLER = Regex("""[\p{Z}\p{P}\p{C}]""")
    // WhatsApp's language can differ from the phone's. Read only when the phone's own words don't fit: it takes 3 to 4 seconds on an old phone.
    private val CLOCKS by lazy { Locale.getISOLanguages().flatMap { clock(Locale(it)).toList() }.toMap() }
    // Every time zone is a whole number of these from the next.
    private const val QUARTER_MS = 900_000L
    private const val DAY_MS = 86_400_000L
    private const val EDITED = "<This message was edited>"
    private val DELETED = setOf("This message was deleted", "You deleted this message")

    // titles: every name the file came with, best first. me: the user's name in an earlier chat.
    fun read(text: String, titles: List<String>, me: String?, locale: Locale, zone: ZoneId = ZoneId.systemDefault()): Read {
        val raw = split(text, locale)
        // "(2)" is a second download, or the end of the name the contact is saved under, so the whole name goes first.
        val named = titles.map { it.replace(MARKS, "").replace(Regex("(?i)\\.(txt|zip)$"), "").trim() }.flatMap { listOf(it, uncopied(it)) }.filter { it.isNotEmpty() }.distinct()
        val given = named.mapNotNull { TITLE.matchEntire(it)?.groupValues?.get(1) }
        val titled = uncopied(given.firstOrNull() ?: named.firstOrNull().orEmpty())
        val people = raw.mapNotNull { it.who }.distinct()
        if (people.isEmpty()) return Read.NotAChat
        // "Arjun created group “Site visit”", in any language: only a group's own lines put its name in quotes.
        val made = Regex("[\"“”„«「]" + Regex.escape(titled) + "[\"“”»」]")
        if (people.size > 2 || raw.any { it.who == null && made.containsMatchIn(it.text) }) return Read.Group
        val name = given.firstOrNull { n -> people.any { same(it, n) } } ?: given.firstOrNull()
        val fit = people.filter { if (name != null) same(it, name) else named.any { n -> Contacts.fits(it, n) } }
        val left = fit - setOfNotNull(me)
        val exact = left.filter { if (name != null) it == name else named.any { n -> it in n } }
        // "Khan" is in "Chat con Aisha Khan" too, but only Aisha Khan can be who it names.
        val them = exact.firstOrNull { e -> exact.all { it in e } } ?: left.singleOrNull()
        if (them == null && (fit.isNotEmpty() || me == null || people.singleOrNull() != me || titled.isEmpty())) return Read.Unsure
        val monthFirst = monthFirst(raw.map { it.stamp }, locale)
        val lines = raw.mapNotNull { r ->
            val who = r.who ?: return@mapNotNull null
            val at = r.stamp.date(monthFirst)?.atTime(r.stamp.time)?.atZone(zone)?.toInstant()?.toEpochMilli() ?: return@mapNotNull null
            line(at, who != them, r.text.toString().trim())
        }
        return if (lines.isEmpty()) Read.NotAChat else Read.Chat(them ?: titled, titled, if (them != null) (people - them).singleOrNull() else me, lines)
    }

    // A file name can't hold every character a contact's name can, so punctuation doesn't count.
    private fun same(a: String, b: String) = a == b || a.filter { it.isLetterOrDigit() }.let { it.isNotEmpty() && it.equals(b.filter { c -> c.isLetterOrDigit() }, ignoreCase = true) }

    private fun uncopied(name: String) = name.replace(Regex(" ?\\(\\d+\\)$"), "").trim()

    // Everything kept, brought up to date by the file: a cleared chat, disappearing messages or WhatsApp's export limit leave gaps in it.
    fun merge(kept: List<ChatLine>, shared: List<ChatLine>): List<ChatLine> {
        if (redated(kept, shared)) return shared
        // The one that ends later knows of edits and deletions the other doesn't.
        val by = moved(kept, shared)
        val (old, new) = if (shared.last().at - by < kept.last().at) later(shared, -by) to kept else later(kept, by) to shared
        val there = new.groupBy { it.at }
        val missing = old.groupBy { it.at }.flatMap { (at, those) ->
            val now = there[at] ?: return@flatMap those
            // Times are whole minutes. An edited message is new under the same minute, and a file cut inside a minute lacks its first ones.
            val gone = those.toMutableList().apply { now.forEach { remove(it) } }
            val changed = now.toMutableList().apply { those.forEach { remove(it) } }
            // Where one ends and the other starts, a message may also be new.
            if (at == old.last().at && at == new.first().at) changed.removeAll { it.mark == null }
            gone.take((gone.size - changed.size).coerceAtLeast(0))
        }
        return if (missing.isEmpty()) new else (missing + new).sortedBy { it.at }
    }

    // The kept messages, each at the time it has once merged.
    fun timed(kept: List<ChatLine>, shared: List<ChatLine>): List<ChatLine> {
        if (redated(kept, shared)) return shared.take(kept.size)
        val by = moved(kept, shared)
        return if (shared.last().at - by < kept.last().at) kept else later(kept, by)
    }

    // The same messages at other dates: with no day above 12 yet, the first file may have been read month first.
    private fun redated(kept: List<ChatLine>, shared: List<ChatLine>) =
        shared.size >= kept.size && kept.indices.all { i -> kept[i].copy(at = shared[i].at) == shared[i] && (kept[i].at - shared[i].at) % QUARTER_MS == 0L }

    // One offer goes out to many clients in the same minute, so once a client has written, only their own messages tell whose chat it is.
    fun shares(kept: List<ChatLine>, shared: List<ChatLine>): Boolean {
        val silent = kept.all { it.mine } || shared.all { it.mine }
        val seen = later(kept, moved(kept, shared)).toSet()
        return shared.any { (silent || !it.mine) && it in seen }
    }

    // Under another name one "ok" in the same minute proves nothing: most of what they wrote while both chats ran has to be the same.
    fun renamed(kept: List<ChatLine>, shared: List<ChatLine>): Boolean {
        if (kept.isEmpty()) return false
        val both = maxOf(kept.first().at, shared.first().at)..minOf(kept.last().at, shared.last().at)
        val (a, b) = listOf(kept, shared).map { l -> l.filter { !it.mine && it.at in both }.toSet() }
        val same = a.count { it in b }
        return same > 1 && same * 2 > maxOf(a.size, b.size)
    }

    // A file written in one time zone and shared in another reads some hours off. Only messages sent once tell by how much: an "ok" fits anywhere.
    private fun moved(kept: List<ChatLine>, shared: List<ChatLine>): Long {
        fun once(l: List<ChatLine>) = l.groupBy { it.copy(at = 0) }.filterValues { it.size == 1 }.mapValues { it.value[0].at }
        val there = once(shared)
        val gaps = once(kept).mapNotNull { (l, at) -> there[l]?.minus(at) }
        val (by, n) = gaps.groupingBy { it }.eachCount().maxByOrNull { it.value } ?: return 0
        return if (n > 1 && n * 2 > gaps.size && by % QUARTER_MS == 0L && by in -DAY_MS..DAY_MS) by else 0
    }

    private fun later(l: List<ChatLine>, by: Long) = if (by == 0L) l else l.map { it.copy(at = it.at + by) }

    private fun split(text: String, locale: Locale): List<Raw> {
        val clock = clock(locale)
        val out = ArrayList<Raw>()
        var shape: String? = null
        text.replace(MARKS, "").lineSequence().forEach { l ->
            val m = HEADER.matchEntire(l.replace('\u202f', ' ').replace('\u00a0', ' '))
            val stamp = m?.let { stamp(it, clock) }
            // One export writes every header the same way, so a line that only looks like one ("29.12. 18:00 - site visit") is part of a message.
            val s = m?.groupValues?.let { g -> "${g[2]} ${if (g[1].length == 4) 0 else g[4].length} ${g[5].first()} ${g[8].isBlank()}" }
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

    private fun stamp(m: MatchResult, clock: Map<String, Boolean>): Stamp? {
        val g = m.groupValues
        // Chinese, Japanese and Korean write the half of the day before the time.
        val pm = listOf(half(g[5]), half(g[8])).filter { it.isNotEmpty() }.firstNotNullOfOrNull { clock[it] ?: if (it.startsWith("am")) false else if (it.startsWith("pm")) true else CLOCKS[it] }
        val h = g[6].toInt()
        val hour = if (pm == true && h < 12) h + 12 else if (pm == false && h == 12) 0 else h
        val time = runCatching { LocalTime.of(hour, g[7].toInt()) }.getOrNull() ?: return null
        return Stamp(g[1].toInt(), g[3].toInt(), g[4].toInt(), g[1].length == 4, time)
    }

    private fun half(s: String) = s.lowercase().replace(FILLER, "")

    private fun clock(l: Locale) = DateFormatSymbols.getInstance(l).amPmStrings.let { mapOf(half(it[0]) to false, half(it[1]) to true) }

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
