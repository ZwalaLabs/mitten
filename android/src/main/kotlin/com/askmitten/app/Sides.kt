package com.askmitten.app

// Who wrote each message of a conversation, from where its row draws: the user's hug the end edge (right, or left in a
// right-to-left app), the other person's the start. A silent break here puts one person's words in the other's mouth.
object Sides {
    const val YOU = "you"
    const val THEM = "them"
    const val UNSURE = "who?"

    // left and right: all a row draws, pictures and ticks included. wordsLeft and wordsRight: its text alone. wraps: it holds a line too
    // long for the screen. pressable: it takes a tap or a long press, as every message does and a "New" label between them doesn't.
    class Row(val left: Int, val right: Int, val wordsLeft: Int = left, val wordsRight: Int = right, val wraps: Boolean = false, val pressable: Boolean = true)

    // Distances from the start and end edges, whichever way the app runs.
    private class Gaps(val start: Int, val end: Int, val words: Int, val row: Row)

    private fun gaps(r: Row, left: Int, right: Int, rtl: Boolean) =
        if (rtl) Gaps(right - r.right, r.left - left, right - r.wordsRight, r) else Gaps(r.left - left, right - r.right, r.wordsLeft - left, r)

    // The room each row leaves, and which rows hug the user's edge and the other person's.
    private class Split(rows: List<Row>, left: Int, right: Int, rtl: Boolean) {
        val width = right - left
        val all = rows.map { gaps(it, left, right, rtl) }
        // A picture beside a group's messages can be missing from the screen's text, which leaves up to a sixth.
        val mine = all.filter { !centred(it) && it.end < it.start && it.end <= width / 6 }
        val theirs = all.filter { !centred(it) && it.start < it.end && it.start <= width / 6 }
        // Slack and Discord start everyone's at one edge: a long message reaches the other too, but its words start where a short one's do.
        val apart = if (theirs.isEmpty()) emptyList() else mine.filter { m -> theirs.none { Math.abs(it.words - m.words) <= width / 40 } }

        fun centred(g: Gaps) = Math.abs(g.start - g.end) <= width / 40
        fun noOnes(g: Gaps) = centred(g) && g.start > width / 6
        private val split = apart.size == mine.size && all.none { m -> m.end <= width / 8 && theirs.any { Math.abs(it.words - m.words) <= width / 40 } }
        // An indented quote or a card is one odd row, so two on each side.
        val both = split && theirs.size > 1 && apart.size > 1
        // Enough for this screen alone: a short message past any indent, or long ones that all keep the same room at the end.
        val likely = mine.any { it.start > width / 3 && it.row.pressable } && (if (theirs.isEmpty()) all.all { it in mine || noOnes(it) } else split) ||
            split && theirs.filter { it.row.wraps }.let { long -> long.size > 1 && long.all { it.end in width / 8..width / 4 } }
    }

    // A date or a short notice leaves the same wide room on both sides; a message that fills the row may do so too, so it stays unsure.
    fun centred(from: Int, to: Int, left: Int, right: Int) = Split(listOf(Row(from, to)), left, right, false).let { it.noOnes(it.all[0]) }

    // Whether this screen proves that the app keeps the user's messages on their own side. It is remembered for good, so both sides must show.
    fun twoSided(rows: List<Row>, left: Int, right: Int, rtl: Boolean?): Boolean = rtl != null && Split(rows, left, right, rtl).both

    // One mark a row, null for what is no one's. rtl: null when it can't be told. box: the screen has a message box. known: twoSided once held in this app.
    fun of(rows: List<Row>, left: Int, right: Int, rtl: Boolean?, box: Boolean, known: Boolean): List<String?> {
        val s = Split(rows, left, right, rtl == true)
        // Without a message box it may be a list of chats or settings, so both sides must show for themselves.
        if (!box && (s.apart.size < 2 || s.theirs.size < 2)) return rows.map { null }
        val sure = rtl != null && (known || s.both || s.likely)
        return s.all.map {
            when {
                s.noOnes(it) -> null
                !sure -> UNSURE
                it in s.mine -> YOU
                it in s.theirs -> THEM
                else -> UNSURE
            }
        }
    }
}
