package com.askmitten.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.PhoneLookup
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager

// The phone's own contacts, read only to find the person a task names, so `phone call` and `phone chat` need no search screen.
object Contacts {
    class Number(val name: String, val number: String, val type: String, val primary: Boolean) {
        fun shown() = if (name.isBlank()) number else "$name ($number)"
    }

    sealed class Pick {
        // partial: the name given is only part of a word of the contact's ("Ali" for "Alicia Gómez").
        class One(val n: Number, val partial: Boolean = false) : Pick()
        class Many(val all: List<Number>, val cut: Boolean) : Pick()
        object None : Pick()
        object NoAccess : Pick()
    }

    fun allowed(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    // A number as written, with its spacing and punctuation: at least 3 digits and nothing that isn't part of one.
    fun isNumber(s: String) = Regex("\\+?[0-9 ()./-]{3,30}").matches(s.trim()) && s.count { it.isDigit() } >= 3

    // A number names its contact when it has one; a name is looked up with Android's own filter, which matches the start of any
    // word ("Kenji" finds "Kenji Watanabe"). One person with one number, or with a default number, is the pick.
    fun pick(ctx: Context, who: String): Pick {
        val w = who.trim()
        if (isNumber(w)) return Pick.One(Number(if (allowed(ctx)) nameOf(ctx, w).orEmpty() else "", w, "", true))
        if (!allowed(ctx)) return Pick.NoAccess
        // Android's filter matches the start of a word, so a Latin name of one or two letters ("An", "J") keeps only contacts it is a whole word of.
        val found = find(ctx, w).filter { !latin(w) || key(w).length > 2 || fits(w, it.name) }
        if (found.isEmpty()) return Pick.None
        // "Kenji Watanabe" written in full is that contact, even beside a "Kenji Watanabe (work)".
        val exact = found.filter { it.name.trim().equals(w, ignoreCase = true) }.ifEmpty { found }
        val people = exact.groupBy { it.name }
        if (people.size > 1) return Pick.Many(exact.take(MAX_LISTED), exact.size > MAX_LISTED)
        val nums = exact.distinctBy { digits(it.number) }
        val one = nums.singleOrNull() ?: nums.singleOrNull { it.primary } ?: return Pick.Many(nums.take(MAX_LISTED), nums.size > MAX_LISTED)
        return Pick.One(one, partial(w, one.name))
    }

    // Scripts written without spaces (田中 in 田中太郎) fit anywhere in the name.
    fun fits(given: String, name: String) = key(given) == key(name) || !latin(given) && key(given).isNotEmpty() && key(name).contains(key(given)) ||
        words(given).let { g -> g.isNotEmpty() && g.all { it in words(name) } }

    private fun latin(s: String) = s.any { it in 'a'..'z' || it in 'A'..'Z' }

    private fun partial(given: String, name: String): Boolean {
        if (key(given) == key(name)) return false
        val words = words(name).toSet()
        return !words(given).all { it in words }
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    // Only a name the user wrote or Mitten remembers is looked up, so a name read off a screen can't pick whom to call.
    // Scripts written without spaces (妈, 田中) count when they appear anywhere in the words.
    fun named(who: String, sources: List<String>): Boolean {
        val w = words(who)
        if (w.isEmpty()) return false
        val joined = " " + w.joinToString(" ") + " "
        val k = key(who)
        return sources.any { s ->
            val ws = words(s)
            (" " + ws.joinToString(" ") + " ").contains(joined) || ws.any { key(it) == k } ||
                (!latin(who) && key(s).contains(k))
        }
    }

    // Whether the user's words hold this number, both read as full international numbers in the phone's country.
    fun written(number: String, sources: List<String>, iso: String): Boolean {
        if (digits(number).length < 3) return false
        val n = e164(number, iso)
        return sources.any { s -> Regex("\\+?[0-9][0-9 ()./-]*[0-9]").findAll(s).any { e164(it.value, iso) == n } }
    }

    // A number's one spelling for comparing: E.164 when it parses in the phone's country, else its digits.
    fun e164(n: String, iso: String): String = PhoneNumberUtils.formatNumberToE164(n, iso) ?: digits(n)

    // Null unless Android reads it as a valid number with its country code: "415 555 0104" on an Indian SIM is not +1 415….
    fun international(n: String, iso: String): String? = PhoneNumberUtils.formatNumberToE164(n, iso)?.takeIf { it.startsWith("+") }

    fun country(ctx: Context): String {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        return listOfNotNull(tm?.simCountryIso, tm?.networkCountryIso, java.util.Locale.getDefault().country).firstOrNull { it.isNotBlank() }.orEmpty().uppercase()
    }

    // Android's own list for this phone and network. Android places these only from its dialler, so Mitten opens it with the number.
    fun emergency(ctx: Context, n: String): Boolean = runCatching { ctx.getSystemService(TelephonyManager::class.java).isEmergencyNumber(n) }.getOrDefault(false)

    private fun find(ctx: Context, name: String): List<Number> {
        if (name.isEmpty()) return emptyList()
        val found = rows(ctx, Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(name))) { true }
        // Android's filter matches word starts, so "yt" misses "Y.T." and "Mei-Lin" misses "meilin": then letters and digits alone decide, on this phone only.
        val key = key(name)
        return found.ifEmpty { if (key.isEmpty()) emptyList() else rows(ctx, Phone.CONTENT_URI) { key(it) == key } }
    }

    private fun rows(ctx: Context, uri: Uri, keep: (String) -> Boolean): List<Number> {
        val out = ArrayList<Number>()
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY), null, null, null)?.use { c ->
                while (c.moveToNext() && out.size < MAX_READ) {
                    val name = c.getString(0).orEmpty()
                    val number = c.getString(1)?.trim().orEmpty()
                    if (number.isEmpty() || !keep(name)) continue
                    val type = Phone.getTypeLabel(ctx.resources, c.getInt(2), c.getString(3)).toString().lowercase()
                    out += Number(name, number, type, c.getInt(4) != 0)
                }
            }
        }
        return out.distinctBy { it.name to digits(it.number) }
    }

    private fun key(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    private fun nameOf(ctx: Context, number: String): String? = runCatching {
        ctx.contentResolver.query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)), arrayOf(PhoneLookup.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    fun digits(n: String): String = PhoneNumberUtils.normalizeNumber(n)

    // What the model gets to choose from: names, kinds and numbers of the people the name matched, never the whole book.
    fun list(p: Pick.Many) = p.all.joinToString("; ") { n -> n.shown() + if (n.type.isNotEmpty()) ", ${n.type}" else "" } +
        if (p.cut) "; more match and aren't listed" else ""

    private const val MAX_LISTED = 6
    // Rows read for one name: a one-letter name can match most of the book, and only MAX_LISTED are ever shown.
    private const val MAX_READ = 200
}
