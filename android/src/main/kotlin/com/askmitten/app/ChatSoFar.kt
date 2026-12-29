package com.askmitten.app

// A chat as far as `phone chat`, and each scroll after it, has read it: one list, newest first, however the screen runs.
class ChatSoFar(val pkg: String, val title: String, val run: String?, var messages: List<Message>) {
    // day: null when no date shows above it. cut: only its lower part has been on a screen. taps: its elements' numbers, while it is on the screen.
    class Message(val side: String, val day: String?, val text: String, val cut: Boolean = false, val taps: List<Int> = emptyList())

    // A row shows a time but no day. Replayed with a list like this, 118 of 120 questions about the last messages came out right; with who, day and rank on the screen's own rows, 64 of 90.
    // older: the chat may go on above the screen.
    fun list(older: Boolean): String {
        if (messages.all { it.side == Sides.UNSURE }) return ""
        val met = HashSet<String>()
        var dated = false
        val rows = messages.withIndex().joinToString("\n") { (i, m) ->
            val first = met.add(m.side)
            val mark = if (i == 0) " (the newest)" else if (!first) "" else when (m.side) { Sides.YOU -> " (your newest)"; Sides.THEM -> " (their newest)"; else -> "" }
            if (m.day != null) dated = true
            "${i + 1}. ${if (m.side == Sides.THEM) title else m.side}$mark, ${m.day ?: if (dated) "an earlier day" else "on a day the screen doesn't show"}: “${m.text}”${if (m.taps.isEmpty()) "" else " ${m.taps}"}${if (m.cut) " (cut off by the top of the screen: phone swipe down shows the rest)" else ""}"
        }
        val theirs = messages.indices.filter { messages[it].side == Sides.THEM }.joinToString(", ") { "${it + 1}" }.ifEmpty { if (older) "none so far" else "none" }
        return "\nThe messages read so far, newest first, with who wrote each, its day and, if it is on the screen, the [number] to tap:\n$rows\nFrom $title, newest first: $theirs." +
            if (older) "\nOlder messages may be above. If the task needs more than these, from $title or in all, phone swipe down adds them to this list." else ""
    }

    companion object {
        // What was read before a scroll and what shows after it, laid over each other where the most messages agree, whichever way the chat moved.
        // Null when they share none: some in between went by unread.
        fun joined(known: List<Message>, now: List<Message>): List<Message>? {
            fun shared(by: Int) = known.indices.filter { it - by in now.indices }
            val by = (1 - now.size until known.size).filter { d -> shared(d).all { same(known[it], now[it - d]) } }.maxByOrNull { shared(it).size } ?: return null
            val all = (minOf(0, by) until maxOf(known.size, by + now.size)).map { fuller(known.getOrNull(it), now.getOrNull(it - by)) }
            // Neighbours were on one screen together, so a date between them would have shown: without one, they are of the same day.
            var day: String? = null
            return all.asReversed().map { m -> Message(m.side, m.day ?: day, m.text, m.cut, m.taps).also { day = it.day } }.asReversed()
        }

        private fun pieces(m: Message) = m.text.split(" · ").toSet()

        // The screen's edge can cut a message down to some of its pieces, such as a photo's time without the photo.
        private fun same(a: Message, b: Message) = pieces(a).containsAll(pieces(b)) || pieces(b).containsAll(pieces(a))

        private fun fuller(a: Message?, b: Message?): Message {
            if (b == null) return Message(a!!.side, a.day, a.text, a.cut)
            if (a == null) return b
            val m = if (b.text.length > a.text.length || b.text.length == a.text.length && a.side == Sides.UNSURE) b else a
            return Message(m.side, a.day ?: b.day, m.text, a.cut && b.cut, b.taps)
        }
    }
}
