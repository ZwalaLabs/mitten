package com.askmitten.app

import java.net.URLDecoder

object Gate {
    const val OWN = "com.askmitten.app"
    private const val TERMUX = "com.termux"
    const val OFF_LIMITS = "error: Mitten's own screens are off limits; ask the user"
    const val TERMUX_OFF = "error: Termux is off limits; use phone home or phone open to continue"
    const val NO_CALL = "error: direct calls are not supported; use android.intent.action.DIAL data=tel:NUMBER, which opens the dialler"
    private const val MAX_BODY = 120
    private const val MAX_URL = 200

    private const val VIEW = "android.intent.action.VIEW"
    private const val DIAL = "android.intent.action.DIAL"
    private const val CALL = "android.intent.action.CALL"
    private const val SEND = "android.intent.action.SEND"
    private const val SENDTO = "android.intent.action.SENDTO"
    private const val INSERT = "android.intent.action.INSERT"
    private const val SEARCH = "android.intent.action.SEARCH"
    private const val WEB_SEARCH = "android.intent.action.WEB_SEARCH"
    private const val SETTINGS = "android.settings."
    private val ALARMS = setOf(
        "android.intent.action.SET_ALARM", "android.intent.action.SET_TIMER",
        "android.intent.action.SHOW_ALARMS", "android.intent.action.SHOW_TIMERS",
    )
    // Settings pages whose actions sit outside android.settings.*.
    private val SETTINGS_PAGES = setOf("android.intent.action.POWER_USAGE_SUMMARY", "android.intent.action.MANAGE_NETWORK_USAGE")
    private val CALENDAR_TYPES = setOf("vnd.android.cursor.dir/event", "vnd.android.cursor.item/event")
    private val CONTACT_TYPES = setOf("vnd.android.cursor.dir/contact", "vnd.android.cursor.dir/raw_contact")
    // ContactsContract.Intents.Insert's text fields, named as the contact form labels them.
    private val CONTACT_FIELDS = mapOf(
        "name" to "name", "phone" to "phone", "secondary_phone" to "second phone", "email" to "email",
        "company" to "company", "job_title" to "job title", "notes" to "notes", "postal" to "address",
    )
    private val SHARED = mapOf("text/plain" to "text", "application/pdf" to "a PDF", "image/" to "an image", "video/" to "a video", "audio/" to "audio")
    private const val MAX_VALUE = 60
    private const val MAX_PARTS = 6
    private const val MAX_CHARS = 300
    private val BODY_EXTRAS = setOf("sms_body", "android.intent.extra.TEXT")
    private const val SUBJECT_EXTRA = "android.intent.extra.SUBJECT"
    private val MAIL_PARAMS = setOf("to", "cc", "bcc", "subject", "body")
    private val COMPOSE = setOf("sms", "smsto", "mailto")
    private val KINDS = setOf("int", "long", "bool", "ints")

    class Args(val pkg: String?, val data: String?, val type: String?, val extras: List<Pair<String, Any>>)

    enum class Verdict { RUN, ASK, REFUSE }

    class Decision(val verdict: Verdict, val error: String = "")

    fun parse(raw: List<String>): Args {
        var pkg: String? = null
        var data: String? = null
        var type: String? = null
        val extras = ArrayList<Pair<String, Any>>()
        val seen = HashSet<String>()
        for (a in raw) {
            val eq = a.indexOf('=')
            require(eq > 0) { "\"$a\" is not key=value" }
            val v = a.substring(eq + 1)
            val key = a.substring(0, eq).trim()
            // One value per key, so the question can never show one value while Android uses another.
            require(seen.add(key.substringBefore(':'))) { "${key.substringBefore(':')} is given twice" }
            when (key) {
                "pkg" -> pkg = v.trim().ifEmpty { null }
                "data" -> data = v.trim().ifEmpty { null }
                "type" -> type = v.trim().ifEmpty { null }
                else -> extras.add(extra(key, v))
            }
        }
        return Args(pkg, data, type, extras)
    }

    fun extra(left: String, v: String): Pair<String, Any> {
        val c = left.lastIndexOf(':')
        val kind = if (c >= 0) left.substring(c + 1) else ""
        require(c < 0 || kind in KINDS) { "unknown type in \"$left\"; use k=text, k:int=, k:long=, k:bool= or k:ints=1,2" }
        val key = if (c >= 0) left.substring(0, c) else left
        require(key.isNotEmpty() && key.none { it.isWhitespace() }) { "bad extra name \"$left\"" }
        val t = v.trim()
        val value: Any = when (kind) {
            "int" -> requireNotNull(t.toIntOrNull()) { "$left needs a whole number, not \"$v\"" }
            "long" -> requireNotNull(t.toLongOrNull()) { "$left needs a whole number, not \"$v\"" }
            "bool" -> when (t.lowercase()) {
                "true" -> true
                "false" -> false
                else -> throw IllegalArgumentException("$left needs true or false, not \"$v\"")
            }
            "ints" -> t.split(',').mapTo(ArrayList()) { requireNotNull(it.trim().toIntOrNull()) { "$left needs whole numbers separated by commas" } }
            else -> v
        }
        return key to value
    }

    const val SET_ALARM = "android.intent.action.SET_ALARM"
    const val SET_TIMER = "android.intent.action.SET_TIMER"
    private const val SKIP_UI = "android.intent.extra.alarm.SKIP_UI"
    private const val DAYS = "android.intent.extra.alarm.DAYS"
    private val TIME_EXTRAS = mapOf(
        "android.intent.extra.alarm.HOUR" to 0..23,
        "android.intent.extra.alarm.MINUTES" to 0..59,
        "android.intent.extra.alarm.LENGTH" to 1..Int.MAX_VALUE,
    )

    // With SKIP_UI nobody sees Clock, and Clock silently drops a time sent as text or out of range, so catch that here.
    fun skipUi(action: String, extras: List<Pair<String, Any>>): String? {
        if (extras.none { it.first == SKIP_UI && it.second == true }) return null
        val needed = when (action) {
            SET_ALARM -> "android.intent.extra.alarm.HOUR"
            SET_TIMER -> "android.intent.extra.alarm.LENGTH"
            else -> null
        }
        if (needed != null && extras.none { it.first == needed }) return "error: $action with SKIP_UI needs $needed:int"
        for ((k, v) in extras) {
            // Clock reads DAYS only as a list of ints; as text it quietly sets a one-off alarm instead of a repeating one.
            if (k == DAYS && (v !is List<*> || v.isEmpty() || v.any { it !is Int || it !in 1..7 }))
                return "error: with SKIP_UI, $DAYS must be days 1 to 7 (1 is Sunday): write $DAYS:ints=2,3,4,5,6"
            val range = TIME_EXTRAS[k] ?: continue
            if (v !is Int) return "error: with SKIP_UI, $k must be a number: write $k:int=…"
            if (v !in range) return "error: with SKIP_UI, $k must be ${range.first}" + if (range.last == Int.MAX_VALUE) " or more" else " to ${range.last}"
        }
        return null
    }

    // Labels and view ids of buttons that start or answer a call: "Call", "Voice call", "Call Kenji", "Signal voice call", "Answer",
    // WhatsApp's voice_call, the dialler's FAB. "Call log", "Call history" and the like only open lists.
    private const val NOT_A_CALL = "(?!\\s+(?:log|history|settings|recordings?|blocking|forwarding|details|screen|of)(?!\\p{L}))"
    private val CALL_LABEL = Regex(
        "^(?:start |place |make (?:a )?)?(?:voice |video |audio |phone |free )?call$NOT_A_CALL(?!\\p{L})" +
            "|(?<!\\p{L})(?:voice|video|audio|free) call$NOT_A_CALL(?!\\p{L})|(?<!\\p{L})join (?:the )?(?:voice |video )?call(?!\\p{L})" +
            "|^(?:whatsapp|signal|telegram|messenger|skype|meet|duo|viber|line|zoom|teams) call$" +
            "|^(?:dial|redial|answer(?: call)?|accept call|appeler|appel(?: vocal| vidéo)?|anrufen|videoanruf|llamar|llamada|videollamada|chiama|videochiamata|ligar|sprachanruf|llamada de voz|chiamata vocale|कॉल|कॉल करें|वीडियो कॉल|वॉइस कॉल)$",
        RegexOption.IGNORE_CASE,
    )
    // Too common elsewhere ("Accept" cookies, a camera's "Video" mode), so these count only in phone, chat and meeting apps.
    private val CHAT_CALL_LABEL = Regex("^(?:audio|video|voice|accept|join(?: now| meeting)?|ask to join)$", RegexOption.IGNORE_CASE)
    // Answer in other languages, which also means "reply" in a chat, so only on the phone's own call screens.
    private val PHONE_CALL_LABEL = Regex("^(?:rappeler|répondre|annehmen|contestar|rispondi|atender|उत्तर दें)$", RegexOption.IGNORE_CASE)
    private val CALL_ID = Regex(
        "voice_?call|video_?call|audio_?call|call_?button|call_?action|call_?icon|start_?call|place_?call|action_call|menu_call|menu_video|menu_voice|" +
            "dial_?button|dialpad_floating_action_button|answer_?(?:call|button)",
        RegexOption.IGNORE_CASE,
    )
    // Controls of a call already going on, whose ids can still say "call".
    private val IN_CALL_ID = Regex("mute|hold|speaker|merge|swap|record|audio_?route|bluetooth", RegexOption.IGNORE_CASE)
    private val END_LABEL = Regex(
        "^(?:end|hang ?up|decline|reject|leave|disconnect)(?: (?:the )?(?:voice |video |audio )?call(?: .*)?)?$" +
            "|^(?:auflegen|ablehnen|anruf beenden|raccrocher|refuser|colgar|rechazar|riattacca|riaggancia|rifiuta|desligar|recusar|terminar llamada|कॉल समाप्त करें|अस्वीकार करें)$",
        RegexOption.IGNORE_CASE,
    )
    private val END_ID = Regex("end_?call|call_?end|end_?video|hang_?up|decline|reject|disconnect|leave_?call", RegexOption.IGNORE_CASE)

    private fun viewName(id: String?) = id?.substringAfter(":id/")

    // chat: the element is in a phone, contacts, chat or meeting app, where a bare "Video" or "Accept" button means a call;
    // phone: it is on the phone's own call screens or the shade.
    fun startsCall(text: String?, desc: String?, id: String?, chat: Boolean = false, phone: Boolean = false): Boolean {
        val labels = listOfNotNull(text, desc).map { it.trim().replace(Regex("\\s+"), " ") }
        if (labels.any { CALL_LABEL.containsMatchIn(it) || (chat && CHAT_CALL_LABEL.matches(it)) || (phone && PHONE_CALL_LABEL.matches(it)) }) return true
        val v = viewName(id) ?: return false
        return CALL_ID.containsMatchIn(v) && !IN_CALL_ID.containsMatchIn(v)
    }

    fun endsCall(text: String?, desc: String?, id: String? = null): Boolean =
        listOfNotNull(text, desc).any { END_LABEL.matches(it.trim().replace(Regex("\\s+"), " ")) } || viewName(id)?.let { END_ID.containsMatchIn(it) } == true

    fun scheme(data: String?): String? =
        data?.let { Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(it.trim())?.groupValues?.get(1)?.lowercase() }

    fun offLimits(pkg: String?): String? = when {
        pkg == null -> null
        pkg == OWN -> OFF_LIMITS
        pkg == TERMUX || pkg.startsWith("$TERMUX.") -> TERMUX_OFF
        else -> null
    }

    // An app decodes what it receives, so com%2Etermux (or %252E) must count as com.termux.
    private fun fully(s: String): String {
        var cur = s
        repeat(6) {
            val next = decode(cur)
            if (next == cur) return cur
            cur = next
        }
        return cur
    }

    private fun mentions(s: String?, pkg: String) =
        s != null && Regex("(?<![\\w.])" + Regex.escape(pkg) + "(?![\\w])", RegexOption.IGNORE_CASE).containsMatchIn(fully(s))

    // handler is the package that will open it (null when Android will show a chooser); browser is the one that opens https://example.com.
    // askFirst is the user's "ask before acting"; off, a compose or share screen opens at once, since nothing goes out until the agent taps send.
    fun decide(action: String, a: Args, handler: String?, browser: String?, askFirst: Boolean = true): Decision {
        val settings = action.startsWith(SETTINGS) || action in SETTINGS_PAGES
        val target = a.data?.takeIf { scheme(it) == "package" }?.let { fully(it.substringAfter(':')).trim() }
        listOfNotNull(handler, a.pkg?.let { fully(it).trim() }, target).firstNotNullOfOrNull { offLimits(it) }?.let { return Decision(Verdict.REFUSE, it) }
        val named = listOfNotNull(a.pkg, a.data, handler) + if (settings) a.extras.map { it.second.toString() } else emptyList()
        if (named.any { mentions(it, OWN) }) return Decision(Verdict.REFUSE, OFF_LIMITS)
        if (named.any { mentions(it, TERMUX) }) return Decision(Verdict.REFUSE, TERMUX_OFF)
        if (action == CALL) return Decision(Verdict.REFUSE, NO_CALL)
        val s = scheme(a.data)
        val run = when {
            action in ALARMS || settings || action == WEB_SEARCH -> true
            action == DIAL -> s == "tel"
            action == VIEW && s == "geo" -> true
            (action == VIEW || action == SEARCH) && a.data == null && a.type in CONTACT_TYPES -> true
            action == VIEW && (s == "http" || s == "https") -> handler != null && handler == browser
            // A new contact's form saves nothing until Save is tapped, like a compose screen.
            action == INSERT -> a.data?.startsWith("content://com.android.calendar/") == true || a.type in CALENDAR_TYPES || (!askFirst && a.type in CONTACT_TYPES)
            !askFirst && action == SEND -> true
            !askFirst && (action == SENDTO || action == VIEW) -> s in COMPOSE
            else -> false
        }
        return Decision(if (run) Verdict.RUN else Verdict.ASK)
    }

    private fun clean(s: String) = s.replace(Regex("[\\p{Cc}\\p{Cf}\\s]+"), " ").trim()

    private fun clip(s: String, max: Int) = clean(s).let { if (it.length > max) it.take(max) + "…" else it }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun query(q: String): List<Pair<String, String>> =
        q.split('&').filter { it.isNotEmpty() }.map { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }

    private class Link(val scheme: String, val address: String, val params: List<Pair<String, String>>, val fragment: String?)

    private fun link(data: String): Link {
        val s = scheme(data).orEmpty()
        var rest = data.trim().drop(s.length + 1)
        val fragment = rest.substringAfter('#', "").ifEmpty { null }
        rest = rest.substringBefore('#')
        val params = query(rest.substringAfter('?', ""))
        return Link(s, "$s:" + decode(rest.substringBefore('?')), params, fragment)
    }

    private fun recipients(list: List<String>): String {
        val all = list.flatMap { it.split(',', ';') }.map { clean(it) }.filter { it.isNotEmpty() }
        val joined = clip(all.joinToString(", "), MAX_URL)
        return if (all.size > 1) "${all.size} recipients: $joined" else joined
    }

    private fun quoted(s: String, max: Int = MAX_BODY) = "\u201c${clip(s, max)}\u201d"

    private val NAMES = mapOf(
        "android.intent.action.POWER_USAGE_SUMMARY" to "open battery usage",
        "android.intent.action.MANAGE_NETWORK_USAGE" to "open data usage",
        "android.intent.action.VIEW_DOWNLOADS" to "open your downloads",
        "android.intent.action.SET_WALLPAPER" to "choose a wallpaper",
        "android.intent.action.MUSIC_PLAYER" to "open the music player",
        "android.intent.action.MAIN" to "open the app",
        "android.media.action.IMAGE_CAPTURE" to "take a photo",
        "android.media.action.STILL_IMAGE_CAMERA" to "open the camera",
        "android.media.action.VIDEO_CAPTURE" to "record a video",
        "android.media.action.VIDEO_CAMERA" to "open the video camera",
    )

    private fun words(action: String) = action.substringAfterLast('.').lowercase().replace('_', ' ')

    // Only Android defines android.* actions, so their words are enough; another app's action keeps its full name, since its words could pass for Android's.
    private fun plain(action: String) = when {
        action == SEND -> "share"
        action == INSERT -> "add a new entry"
        action in NAMES -> NAMES.getValue(action)
        action.startsWith(SETTINGS) -> "open " + words(action).let { if (it.endsWith("settings")) it else "$it settings" }
        action.startsWith("android.") -> words(action)
        else -> "${words(action)} ($action)"
    }

    // Built from the intent as it will fire: its action, data, type and every extra, recipients and text first, padding last.
    fun question(app: String, action: String, data: String?, type: String?, extras: List<Pair<String, Any?>>): String {
        val l = data?.let { link(it) }
        val first = ArrayList<String>()
        var params = l?.params.orEmpty()
        var shownType = type
        val head = when {
            l != null && (action == VIEW || action == SENDTO) && l.scheme in COMPOSE &&
                params.all { it.first.lowercase() in (if (l.scheme == "mailto") MAIL_PARAMS else setOf("body")) } -> {
                fun values(k: String) = params.filter { it.first.lowercase() == k }.map { it.second }
                val to = listOf(l.address.substringAfter(':').removePrefix("//")) + values("to")
                params.filter { it.first.lowercase() == "body" }.forEach { first.add(quoted(it.second)) }
                values("subject").forEach { first.add("subject ${quoted(it)}") }
                for (k in listOf("cc", "bcc")) values(k).takeIf { it.isNotEmpty() }?.let { first.add("$k ${recipients(it)}") }
                params = emptyList()
                (if (l.scheme == "mailto") "write an email to " else "write a text to ") + recipients(to)
            }
            l != null && (action == VIEW || action == DIAL) && l.scheme == "tel" -> "open the dialler with ${clip(l.address.substringAfter(':'), MAX_URL)}"
            l != null && action == VIEW && (l.scheme == "http" || l.scheme == "https") -> "open the link ${clip(l.address, MAX_URL)}"
            l != null && action == VIEW -> "open ${clip(l.address, MAX_URL)}"
            l != null && action == SENDTO -> "send to ${clip(l.address, MAX_URL)}"
            else -> {
                l?.let { first.add("data: ${clip(it.address, MAX_URL)}") }
                val thing = when {
                    action == INSERT && type in CONTACT_TYPES -> "add a contact"
                    action == INSERT && type in CALENDAR_TYPES -> "add a calendar event"
                    action == SEARCH && type in CONTACT_TYPES -> "search contacts"
                    action == SEND -> SHARED.entries.firstOrNull { (k, _) -> if (k.endsWith("/")) type?.startsWith(k) == true else type == k }?.let { "share ${it.value}" }
                    else -> null
                }
                if (thing != null) shownType = null
                thing ?: plain(action)
            }
        }
        val contact = action == INSERT && type in CONTACT_TYPES
        val search = action == SEARCH && type in CONTACT_TYPES
        val padding = ArrayList<String>()
        for ((k, v) in extras) {
            when {
                v is CharSequence && k in BODY_EXTRAS -> first.add(quoted(v.toString()))
                v is CharSequence && k == SUBJECT_EXTRA -> first.add("subject ${quoted(v.toString())}")
                v is CharSequence && search && k == "query" -> first.add("for ${quoted(v.toString(), MAX_VALUE)}")
                v is CharSequence && contact && k in CONTACT_FIELDS -> first.add("${CONTACT_FIELDS.getValue(k)} ${quoted(v.toString(), MAX_VALUE)}")
                v is CharSequence -> padding.add("${clip(k, MAX_VALUE)} ${quoted(v.toString(), MAX_VALUE)}")
                else -> padding.add("${clip(k, MAX_VALUE)}=${clip(v.toString(), MAX_VALUE)}")
            }
        }
        val parts = first + params.map { "${clip(it.first, 30)}=${clip(it.second, MAX_VALUE)}" } +
            listOfNotNull(l?.fragment?.let { "#" + clip(decode(it), MAX_VALUE) }, shownType?.let { "type ${clip(it, MAX_VALUE)}" }) + padding
        var n = 0
        var used = 0
        // The sheet shows about six lines and scrolls the rest, with yes locked until the end is read; past these limits parts are counted, not silently dropped.
        while (n < parts.size) {
            val room = if (n == parts.size - 1) MAX_PARTS else MAX_PARTS - 1
            if (n >= room || used + parts[n].length > MAX_CHARS) break
            used += parts[n].length
            n++
        }
        val more = if (n < parts.size) listOf("and ${parts.size - n} more not shown") else emptyList()
        return (listOf("${clip(app, 60)}: $head") + parts.take(n) + more + "Allow?").joinToString("\n")
    }
}
