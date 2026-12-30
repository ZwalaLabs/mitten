package com.askmitten.app

import android.Manifest
import android.accounts.AccountManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.PhoneLookup
import android.provider.ContactsContract.RawContacts
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager

// The phone's own contacts, read only to find the person a task names, so `phone call` and `phone chat` need no search screen.
object Contacts {
    class Number(val name: String, val number: String, val type: String, val primary: Boolean, val id: Long = 0) {
        fun shown() = if (name.isBlank()) number else "$name ($number)"
    }

    sealed class Pick {
        // partial: the name given is only part of a word of the contact's ("Ali" for "Alicia Gómez"). sounded: it meets the contact
        // only in Latin letters (प्रिया for Priya Nair, or मां for "Miranda Mam"), so it may be someone else.
        class One(val n: Number, val partial: Boolean = false, val sounded: Boolean = false) : Pick()
        class Many(val all: List<Number>, val cut: Boolean) : Pick()
        // None saved by that name, but these sound like it (डेव and Dave Bowman): the model, which knows names, says which, or asks.
        class Like(val all: List<Number>, val cut: Boolean) : Pick()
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
        if (isNumber(w)) return Pick.One((if (allowed(ctx)) owner(ctx, w) else null)?.let { Number(it.first, w, "", true, it.second) } ?: Number("", w, "", true))
        if (!allowed(ctx)) return Pick.NoAccess
        // Android's filter matches the start of a word, so a Latin name of one or two letters ("An", "J") keeps only contacts it is a whole word of.
        val found = find(ctx, w).filter { !latin(w) || key(w).length > 2 || fits(w, it.name) }
        if (found.isEmpty()) return like(ctx, w)
        // "Kenji Watanabe" written in full is that contact, even beside a "Kenji Watanabe (work)".
        val exact = found.filter { it.name.trim().equals(w, ignoreCase = true) }.ifEmpty { found }
        val people = exact.groupBy { it.name }
        if (people.size > 1) return Pick.Many(exact.take(MAX_LISTED), exact.size > MAX_LISTED)
        val nums = exact.distinctBy { digits(it.number) }
        val one = nums.singleOrNull() ?: nums.singleOrNull { it.primary } ?: return Pick.Many(nums.take(MAX_LISTED), nums.size > MAX_LISTED)
        // On the names as written, so a transliteration (मां to "mam", a word of "Miranda Mam") can't clear it; accents alone don't count.
        val part = partial(w, one.name) && (!latin(w) || !latin(one.name) || partial(roman(w), roman(one.name)))
        return Pick.One(one, part, sounded = !latin(w) && !fits(w, one.name))
    }

    // Every number saved under exactly this name, whoever holds it.
    fun exactly(ctx: Context, name: String) = rows(ctx, Phone.CONTENT_URI) { it.trim().equals(name.trim(), ignoreCase = true) }

    fun numbers(ctx: Context, id: Long): List<String> = rows(ctx, Phone.CONTENT_URI, "${Phone.CONTACT_ID} = $id") { true }.map { it.number }

    // The one contact with exactly this name, by each of their numbers; none when two share it, or without access.
    fun one(ctx: Context, name: String): List<Number> = exactly(ctx, name).takeIf { l -> l.distinctBy { it.id }.size == 1 }.orEmpty()

    // Scripts written without spaces (田中 in 田中太郎) fit anywhere in the name; any other script only by whole words.
    fun fits(given: String, name: String) = key(given) == key(name) || unspaced(given) && key(given).isNotEmpty() && key(name).contains(key(given)) ||
        words(given).let { g -> g.isNotEmpty() && g.all { it in words(name) } }

    private fun latin(s: String) = s.any { it in 'a'..'z' || it in 'A'..'Z' }

    private fun unspaced(s: String) = s.any { Character.UnicodeScript.of(it.code) in UNSPACED }
    private val UNSPACED = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR,
    )

    private fun partial(given: String, name: String): Boolean {
        if (key(given) == key(name)) return false
        val words = words(name).toSet()
        return !words(given).all { it in words }
    }

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    // Only a name the user wrote or Mitten remembers is looked up, so a name read off a screen can't pick whom to call.
    // Scripts written without spaces (妈, 田中) count when they appear anywhere in the words. The same name in another script
    // (प्रिया and Priya) counts too, compared in Latin letters.
    fun named(who: String, sources: List<String>): Boolean = said(who, sources) || said(roman(who), sources.map { roman(it) })

    // The name word for word, never respelled or by sound: the only match that may say which remembered fact names someone.
    fun said(who: String, sources: List<String>): Boolean {
        val w = words(who)
        if (w.isEmpty()) return false
        val joined = " " + w.joinToString(" ") + " "
        val k = key(who)
        return sources.any { s ->
            val ws = words(s)
            (" " + ws.joinToString(" ") + " ").contains(joined) || ws.any { key(it) == k } ||
                (unspaced(who) && key(s).contains(k))
        }
    }

    // A word of the name that the user's words hold as written ("Kenji" of "Kenji Watanabe" for "call Kenji"), or null.
    fun ownWord(who: String, sources: List<String>): String? = words(who).firstOrNull { it.length >= MIN_SOUNDED && said(it, sources) }

    // Contacts whose words sound like each word of the name, when no spelling met it: a name in another script, or one speech
    // to text wrote as an English word ("hero" for Hiro). Vowels are where spellings differ most (दीपक, dipak, Deepak), so only
    // the first letter and the consonants count.
    private fun like(ctx: Context, w: String): Pick {
        val r = roman(w)
        if (!latin(r)) return Pick.None
        // A word of one or two letters sounds like too many names.
        val want = words(r).also { ws -> if (ws.any { it.length < MIN_SOUNDED }) return Pick.None }.map(::sound)
        if (want.isEmpty()) return Pick.None
        val all = rows(ctx, Phone.CONTENT_URI) { name -> words(roman(name)).filter { it.length >= MIN_SOUNDED }.map(::sound).let { have -> want.all { it in have } } }
        return if (all.isEmpty()) Pick.None else Pick.Like(all.take(MAX_LISTED), all.size > MAX_LISTED)
    }

    fun sound(word: String): String {
        val w = word.lowercase().replace("w", "v").replace("ph", "f")
        if (w.isEmpty()) return ""
        return (w[0] + w.drop(1).filter { it !in "aeiouyh" }).fold("") { acc, c -> if (acc.lastOrNull() == c) acc else acc + c }
    }

    // A name in Latin letters without accents, so one written in Devanagari, Cyrillic or Greek meets its saved spelling, with
    // श, ष and च as sh and ch, as Indian names are usually spelled. Devanagari, Bengali, Gurmukhi and Gujarati consonants carry
    // an "a" the name doesn't say at its end (अर्जुन is Arjun, not Arjuna), so a word's last one is made silent first. Chinese
    // characters are left as they are: read as Chinese, 妈 would be "ma" and a Japanese name's kanji would be wrong.
    // Unchanged where Android's transliterator is missing, as in unit tests.
    fun roman(s: String): String {
        if (s.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) return s
        val t = (if (s.any { it.code in 0x0900..0x0DFF }) indic else latinizer) ?: return s
        val b = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            b.append(c)
            val block = c.code and 0xFF80
            val off = c.code - block
            val consonant = block in SILENT_END && (off in 0x15..0x39 || off in 0x58..0x5F)
            val next = s.getOrNull(i + 1)
            if (consonant && (next == null || !Character.isLetter(next) && Character.getType(next) != Character.NON_SPACING_MARK.toInt() &&
                    Character.getType(next) != Character.COMBINING_SPACING_MARK.toInt())) b.append((block + 0x4D).toChar())
            i++
        }
        return runCatching { t.transliterate(b.toString()).replace("'", "").replace("ʼ", "") }.getOrDefault(s)
    }

    private val latinizer by lazy { runCatching { android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII") }.getOrNull() }
    private val indic by lazy {
        runCatching {
            android.icu.text.Transliterator.createFromRules("Indic-Name", "::Any-Latin; ch > chh; c > ch; [śṣ] > sh; ::Latin-ASCII;", android.icu.text.Transliterator.FORWARD)
        }.getOrNull()
    }
    private val SILENT_END = setOf(0x0900, 0x0980, 0x0A00, 0x0A80)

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
        // A name in another script than the saved one (प्रिया for Priya Nair) meets it in Latin letters.
        val r = roman(name)
        return found.ifEmpty { if (key.isEmpty()) emptyList() else rows(ctx, Phone.CONTENT_URI) { key(it) == key || (unspaced(r) || key(r).length >= MIN_SOUNDED) && fits(r, roman(it)) } }
    }

    private fun rows(ctx: Context, uri: Uri, where: String? = null, keep: (String) -> Boolean): List<Number> {
        val out = ArrayList<Number>()
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY, Phone.CONTACT_ID), where, null, null)?.use { c ->
                while (c.moveToNext() && out.size < MAX_READ) {
                    val name = c.getString(0).orEmpty()
                    val number = c.getString(1)?.trim().orEmpty()
                    if (number.isEmpty() || !keep(name)) continue
                    val type = Phone.getTypeLabel(ctx.resources, c.getInt(2), c.getString(3)).toString().lowercase()
                    out += Number(name, number, type, c.getInt(4) != 0, c.getLong(5))
                }
            }
        }
        return out.distinctBy { it.name to digits(it.number) }
    }

    private fun key(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

    private fun owner(ctx: Context, number: String): Pair<String, Long>? = runCatching {
        ctx.contentResolver.query(Uri.withAppendedPath(PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)), arrayOf(PhoneLookup.DISPLAY_NAME, PhoneLookup._ID), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0).orEmpty() to c.getLong(1) else null }
    }.getOrNull()

    // The apps that keep their own entry for a contact: WhatsApp, Telegram and Signal each add one, under their own account, for every
    // contact who is on them, with rows of their own kind ("…/vnd.com.whatsapp.profile"). Google's and the phone maker's accounts only
    // store the standard kinds. One indexed query; an app that doesn't sync contacts is missing here even when the person is on it.
    fun apps(ctx: Context, ids: Collection<Long>): Map<Long, List<String>> {
        val known = ids.filter { it > 0 }.distinct()
        if (known.isEmpty() || !allowed(ctx)) return emptyMap()
        val owners = runCatching { AccountManager.get(ctx).authenticatorTypes.associate { it.type to it.packageName } }.getOrDefault(emptyMap())
        val pm = ctx.packageManager
        val out = LinkedHashMap<Long, MutableSet<String>>()
        runCatching {
            ctx.contentResolver.query(Data.CONTENT_URI, arrayOf(Data.CONTACT_ID, RawContacts.ACCOUNT_TYPE),
                "${Data.CONTACT_ID} IN (${known.joinToString(",")}) AND ${Data.MIMETYPE} LIKE 'vnd.android.cursor.item/vnd.%'", null, null)?.use { c ->
                while (c.moveToNext()) {
                    val pkg = owners[c.getString(1) ?: continue] ?: continue
                    if (pkg == ctx.packageName || Gate.isPrivate(pkg) || pm.getLaunchIntentForPackage(pkg) == null) continue
                    val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrNull() ?: continue
                    out.getOrPut(c.getLong(0)) { linkedSetOf() } += label
                }
            }
        }
        return out.mapValues { it.value.toList() }
    }

    fun digits(n: String): String = PhoneNumberUtils.normalizeNumber(n)

    // What the model gets to choose from: names, kinds and numbers of the people the name matched, never the whole book.
    fun list(all: List<Number>, cut: Boolean) = all.joinToString("; ") { n -> n.shown() + if (n.type.isNotEmpty()) ", ${n.type}" else "" } +
        if (cut) "; more match and aren't listed" else ""

    private const val MAX_LISTED = 6
    private const val MIN_SOUNDED = 3
    // Rows read for one name: a one-letter name can match most of the book, and only MAX_LISTED are ever shown.
    private const val MAX_READ = 200
}
