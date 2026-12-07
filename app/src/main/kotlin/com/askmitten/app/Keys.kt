package com.askmitten.app

import java.util.Locale

object Keys {
    // The words `phone key` takes for the field's keyboard action.
    val IME = listOf("enter", "search", "send", "done")

    // Labels a keyboard gives its action key, whatever word the agent used.
    val ACTION = listOf("enter", "search", "send", "done", "go", "next", "return")

    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int)

    fun isAction(label: String): Boolean {
        val l = label.trim().lowercase(Locale.ROOT)
        return l.isNotEmpty() && ACTION.any { l == it || l.startsWith("$it ") }
    }

    // Suggestion chips and toolbars sit above the key rows, so the action key is the lowest match, then the rightmost.
    fun actionKey(keys: List<Pair<String, Box>>): Int? =
        keys.indices.filter { isAction(keys[it].first) }.maxWithOrNull(compareBy({ keys[it].second.bottom }, { keys[it].second.right }))

    // Reading order: rows top to bottom, where tops within rowTol share a row, then left to right.
    fun order(boxes: List<Box>, rowTol: Int): List<Int> {
        val row = IntArray(boxes.size)
        var r = -1
        var rowTop = 0
        for (i in boxes.indices.sortedBy { boxes[it].top }) {
            if (r < 0 || boxes[i].top - rowTop > rowTol) {
                r++
                rowTop = boxes[i].top
            }
            row[i] = r
        }
        return boxes.indices.sortedWith(compareBy({ row[it] }, { boxes[it].left }))
    }

    // The field after the focused one in reading order; `current` is its index in fields, or -1 when it is not among them.
    fun nextInOrder(fields: List<Box>, current: Int, at: Box, rowTol: Int = 0): Int? {
        val all = if (current >= 0) fields else fields + at
        val me = if (current >= 0) current else fields.size
        val o = order(all, rowTol)
        return o.getOrNull(o.indexOf(me) + 1)
    }
}
