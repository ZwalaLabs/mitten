package com.askmitten.app

class ChatSoFar(val pkg: String, val title: String, val run: String?, var messages: List<Message>) {
    // day: null when no date shows above it. cut: only its lower part has been on a screen. taps: its elements' numbers, while it is on the screen.
    class Message(val side: String, val day: String?, val text: String, val cut: Boolean = false, val taps: List<Int> = emptyList())

    private var gap = false
    private var alike = false

    fun add(now: List<Message>, newer: Boolean) {
        val met = joined(messages, now)
        gap = (met == null || gap) && newer
        alike = met != null && (alike || met.zipWithNext().any { (a, b) -> same(a, b) } && places(messages, now).let { p -> p.first() + 1 in p || p.first() - 1 in p })
        messages = met ?: now
    }

    // Replayed, 118 of 120 questions about the last messages came out right with a list like this, 64 of 90 with who, day and rank on the screen's own rows.
    fun list(older: Boolean): String {
        if (messages.all { it.side == Sides.UNSURE }) return ""
        val met = HashMap<String, Int>()
        var dated = false
        val rows = messages.withIndex().joinToString("\n") { (i, m) ->
            val nth = met.merge(m.side, 1, Int::plus)!!
            val mark = when {
                gap -> ""
                i == 0 -> " (the newest)"
                m.side == Sides.THEM -> " (their ${listOf("", "2nd ", "3rd ").getOrNull(nth - 1) ?: "${nth}th "}newest)"
                m.side == Sides.YOU && nth == 1 -> " (your newest)"
                else -> ""
            }
            if (m.day != null) dated = true
            "${i + 1}. ${if (m.side == Sides.THEM) title else m.side}$mark, ${m.day ?: if (dated) "an earlier day" else "on a day the screen doesn't show"}: “${m.text}”${if (m.taps.isEmpty()) "" else " ${m.taps}"}${if (m.cut) " (cut off by the top of the screen: phone swipe down shows the rest)" else ""}"
        }
        val theirs = messages.indices.filter { messages[it].side == Sides.THEM }.joinToString(", ") { "${it + 1}" }.ifEmpty { if (older) "none so far" else "none" }
        // Replayed, 25 of 40 answers passed this on, 6 of 80 said it without; with no ranks below such a row 8 of 40 gave the right three, 37 of 80 with them.
        val maybe = messages.indices.filter { messages[it].side == Sides.UNSURE && it < messages.indexOfLast { m -> m.side == Sides.THEM } }.joinToString(", ") { "${it + 1}" }
        return (if (gap) "\nThe list below started again after a gap: messages between it and the one before were not read, so don't put the two together. For the last messages, run phone chat again: it starts from the newest." else "") +
            "\nThe messages read so far, newest first, with who wrote each, its day and, if it is on the screen, the [number] to tap:\n$rows\nFrom $title, newest first: $theirs." +
            (if (maybe.isEmpty()) "" else " $maybe may be theirs too, as the screen doesn't show who wrote it: say so if you list or count theirs.") +
            (if (alike) "\nSome of these look exactly alike, so there may be more of them than are listed: say so if you list or count them." else "") +
            if (older) "\nOlder messages may be above. If the task needs more than these, from $title or in all, phone swipe down adds them to this list." else ""
    }

    companion object {
        // Not \b, as Japanese and Chinese write the time right after a letter ("午後2:14").
        val CLOCK = Regex("(?<!\\d)\\d{1,2}[:.]\\d{2}(?!\\d)")

        // Where now fits known, most messages shared first; on a tie the older place, as scrolls go up from the newest message.
        private fun places(known: List<Message>, now: List<Message>): List<Int> {
            fun shared(by: Int) = known.indices.filter { it - by in now.indices }
            return (known.size - 1 downTo 1 - now.size).filter { d -> shared(d).all { same(known[it], now[it - d]) } }.sortedByDescending { shared(it).size }
        }

        // Null when they share no message: some in between went by unread.
        fun joined(known: List<Message>, now: List<Message>): List<Message>? {
            val by = places(known, now).firstOrNull() ?: return null
            val all = (minOf(0, by) until maxOf(known.size, by + now.size)).map { fuller(known.getOrNull(it), now.getOrNull(it - by)) }
            // Neighbours were on one screen together, so a date between them would have shown: without one, they are of the same day.
            var day: String? = null
            return all.asReversed().map { m -> Message(m.side, m.day ?: day, m.text, m.cut, m.taps).also { day = it.day } }.asReversed()
        }

        // ticks: with what follows the time of a message that may be the user's own ("Read"), which changes while the chat is read.
        private fun pieces(m: Message, ticks: Boolean) = m.text.split(" · ").let { all ->
            all.filterIndexed { i, piece -> ticks || i == 0 || !CLOCK.containsMatchIn(all[i - 1]) || CLOCK.containsMatchIn(piece) }.toSet()
        }

        // Times and words count apart: on the Oppo a GIF that the screen's edge cut off from its time had stopped, and so gained a "Play GIF".
        private fun same(a: Message, b: Message) = (a.side == b.side || Sides.UNSURE in listOf(a.side, b.side)) && listOf(true, Sides.THEM in listOf(a.side, b.side)).any { ticks ->
            val (one, other) = pieces(a, ticks) to pieces(b, ticks)
            one.any { it in other } && (one + other).partition { CLOCK.containsMatchIn(it) }.toList().all { one.containsAll(it) || other.containsAll(it) }
        }

        private fun fuller(a: Message?, b: Message?): Message {
            if (b == null) return Message(a!!.side, a.day, a.text, a.cut)
            if (a == null) return b
            val text = listOf(b.text, a.text).maxWith(compareBy({ CLOCK.containsMatchIn(it) }, { t -> t.count { it == '·' } }))
            return Message(if (a.side == Sides.UNSURE) b.side else a.side, a.day ?: b.day, text, a.cut && b.cut, b.taps)
        }
    }
}
