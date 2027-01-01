package com.askmitten.app

// How `phone screen` names a toggle and which element a label tap means: a silent break here is a wrong tap.
object Labels {
    val STATE_WORDS = setOf("on", "off", "enabled", "disabled", "checked", "unchecked", "not checked", "selected", "not selected")

    // Empty, the element's own state description, or a state word in English or the phone's language.
    fun stateOnly(s: String, stateDescription: String?, words: Set<String>): Boolean {
        val w = s.trim().trimEnd('.', ',').trim().lowercase()
        return w.isEmpty() || w == stateDescription?.trim()?.lowercase() || w in words
    }

    // Whether every letter and digit of text, in order, is part of name: "Auto Rotate" is in "Auto-rotate Screen".
    fun covers(name: String, text: String): Boolean {
        fun letters(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        return letters(text).let { it.isNotEmpty() && it in letters(name) }
    }

    private val IN_WORD = Regex("[\\p{L}\\p{M}\\p{N}]")

    // Whether want is a word of an app's label or starts one: "maps" of "Google Maps", not "app" of "WhatsApp". In a script without spaces a word can start anywhere.
    fun startsWord(label: String, want: String): Boolean {
        val l = label.lowercase()
        return l.indices.any { i -> l.startsWith(want, i) && (i == 0 || !IN_WORD.matches(l.substring(i - 1, i)) || Contacts.unspaced(l.substring(i - 1, i + 1))) }
    }

    // Google Messages names a bubble's sender and time only in its description ("Kenji Tanaka said  Hi 2:14 PM ."): the words before and after the text there.
    fun around(text: String, description: String?): Pair<String, String>? {
        val t = text.replace(Regex("\\s+"), " ").trim()
        val d = description?.replace(Regex("\\s+"), " ")?.trim()
        if (t.isEmpty() || d == null || d.length <= t.length) return null
        val m = Regex("(?<![\\p{L}\\p{M}\\p{N}])" + Regex.escape(t) + "(?![\\p{L}\\p{M}\\p{N}])", RegexOption.IGNORE_CASE).findAll(d).lastOrNull() ?: return null
        // On the Oppo the shade's clock reads "08:11 null" and launcher badges end in ";".
        fun part(s: String) = s.trim(' ', '.', ',', ':', ';').takeIf { p -> p.any { it.isLetterOrDigit() } && !p.equals("null", ignoreCase = true) }.orEmpty()
        val before = part(d.substring(0, m.range.first))
        val after = part(d.substring(m.range.last + 1))
        return if (before.isEmpty() && after.isEmpty()) null else before to after
    }

    // ColorOS writes "Bluetooth.,Not connected."; that reads as "Bluetooth", "Not connected", without parts that are only a state.
    fun segments(description: String?, state: (String) -> Boolean): List<String> =
        description.orEmpty().replace(Regex("\\s+"), " ").split(',')
            .map { it.trim().trimEnd('.').trim() }
            .filter { it.isNotEmpty() && !state(it) }

    // The toggle's own texts (state words removed) win only when they name what its description's first part names.
    fun toggleName(pieces: List<String>, description: List<String>, maxPieces: Int, maxLength: Int): String? {
        val joined = pieces.joinToString(" · ")
        val own = when {
            pieces.isEmpty() -> null
            pieces.size <= maxPieces && joined.length <= maxLength -> joined
            else -> pieces[0]
        }
        val described = description.joinToString(" · ").ifEmpty { null }
        if (own == null || described == null) return own ?: described
        val first = description[0]
        return if (covers(first, own) || covers(own, first)) own else described
    }

    // One printed element: borrowed is a toggle named after its row's title; clickable, that the element itself takes a click.
    class Item(
        val text: String, val role: String, val acts: Boolean, val borrowed: Boolean = false, val viewId: String? = null,
        val clickable: Boolean = acts, val slider: Boolean = false, val checkable: Boolean = false,
    )

    // A row-title name loses to the title's own element if that acts or the toggle taps on its own (`tap "Buy milk"` opens the item).
    private fun preferOwn(items: List<Item>, hits: List<Int>): List<Int> {
        val own = hits.filter { !items[it].borrowed }
        if (own.isEmpty()) return hits
        val ownActs = own.any { items[it].acts }
        return hits.filter { !items[it].borrowed || (!ownActs && !items[it].clickable) }
    }

    fun norm(s: String) = s.removePrefix("(hint) ").replace(Regex("\\s+"), " ").trim().lowercase()

    private val STATE_SUFFIX = Regex(",\\s*(on|off)$")

    // A tile's label carries its state on Pixel ("Flashlight, Off") and not on ColorOS (a switch "Flashlight"); either is "Flashlight".
    private fun names(item: Item, want: String): Boolean {
        val label = norm(item.text)
        return label == want || item.text.split(" · ").any { norm(it) == want } || (item.checkable && STATE_SUFFIX.replace(label, "") == want)
    }

    // For `expect "label" ON|OFF`: the one checkable element the label names exactly, else the one whose label has it as a word.
    fun toggle(items: List<Item>, text: String): Any {
        val want = norm(text)
        val checks = items.indices.filter { items[it].checkable }
        val word = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(want) + "(?![\\p{L}\\p{N}])")
        val hits = checks.filter { names(items[it], want) }.ifEmpty { checks.filter { word.containsMatchIn(norm(items[it].text)) } }
        return when (hits.size) {
            1 -> hits[0]
            0 -> "error: no switch \"$text\" on screen"
            else -> "error: ${hits.size} switches match \"$text\": " + hits.take(8).joinToString(", ") { "[${it + 1}] \"${items[it].text}\"" } +
                "; use a longer label"
        }
    }

    const val NO_MATCH = "error: nothing on screen matches"

    // A 0-based index into items, or an error. slider: for set, where only a slider can act.
    fun locate(items: List<Item>, text: String, id: String?, exactOnly: Boolean, slider: Boolean = false): Any {
        val want = norm(text)
        val exact = if (id != null) {
            items.indices.filter { items[it].viewId == id }
        } else {
            items.indices.filter { names(items[it], want) }
        }.let { if (id == null) preferOwn(items, it) else it }
        val partial = exact.isEmpty() && id == null && !exactOnly
        val hits = if (partial) preferOwn(items, items.indices.filter { want in norm(items[it].text) }) else exact
        val what = id?.let { "#$it" } ?: "\"$text\""
        // A page title often repeats the label of the row that opened it; the one you can act on wins.
        // For set, the slider a row's title names is the one.
        val acts = hits.filter { if (slider) items[it].slider else items[it].acts }
        return when {
            hits.size == 1 -> hits[0]
            acts.size == 1 && (!partial || slider) -> acts[0]
            hits.isEmpty() -> "$NO_MATCH $what"
            else -> {
                val same = hits.map { norm(items[it].text) }.distinct().size == 1
                "error: ${hits.size} elements match $what: " +
                    hits.take(8).joinToString(", ") { "[${it + 1}] ${items[it].role} \"${items[it].text}\"" } +
                    if (same) "; they share a label, so use its number" else "; use a number or a longer label"
            }
        }
    }
}
