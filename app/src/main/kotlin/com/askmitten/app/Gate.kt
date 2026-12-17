package com.askmitten.app

import java.net.URLDecoder

object Gate {
    const val OWN = "com.askmitten.app"
    // Both the release app and Mitten Dev (OWN.dev) are Mitten, whichever of them is running.
    fun mitten(pkg: String?) = pkg != null && (pkg == OWN || pkg.startsWith("$OWN."))

    // A notification reply goes to everyone in the chat, so a group is answered that way only when the task names the group
    // itself. An app that doesn't flag one still shows it: more than one sender, or a conversation named for none of them.
    fun groupChat(flagged: Boolean, conversation: String, senders: List<String>) = flagged || senders.distinct().size > 1 ||
        (conversation.isNotBlank() && senders.any { !Names.same(it, conversation) && !Names.same(conversation, it) })
    private const val TERMUX = "com.termux"
    const val OFF_LIMITS = "error: Mitten's own screens are off limits; use phone home or phone open <app>, and leave Mitten's own settings to the user"
    const val TERMUX_OFF = "error: Termux is off limits; use phone home or phone open to continue"
    const val PERMISSION_OFF = "error: Android is asking the user for a permission, and only they may answer it; run phone wait 5 and look again"
    // Android's runtime permission question and its permission pages; Mitten never grants itself, or any app, a permission.
    private val PERMISSION_APPS = setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller", "com.google.android.packageinstaller", "com.android.packageinstaller", "com.coloros.securitypermission")
    const val NO_CALL = "error: not started: place a phone call with phone call \"NAME\" (a contact by name, or a number), which checks the call itself"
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
    private const val STILL_IMAGE_CAMERA = "android.media.action.STILL_IMAGE_CAMERA"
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
    // What a share may hold and still only open a screen; any other extra asks.
    private val SHARE_EXTRAS = BODY_EXTRAS + setOf(
        SUBJECT_EXTRA, "android.intent.extra.TITLE", "android.intent.extra.HTML_TEXT",
        "android.intent.extra.EMAIL", "android.intent.extra.CC", "android.intent.extra.BCC",
    )
    // Extras naming the chat itself: Telegram sends a share aimed by its shortcut id at once, with no Send tap.
    private val CHAT_EXTRAS = setOf("android.intent.extra.shortcut.ID", "dialogId", "jid")
    const val TO_CHAT = "error: not opened: a share aimed at one chat can send at once, before anyone sees it; " +
        "share it without that extra and pick the chat on screen, or open the chat and type the message there"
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

    // Clock sets an alarm for the next time its clock shows HOUR:MINUTES (on one of DAYS, 1 is Sunday, when given), which is
    // today until that time has passed, even when the user said "tomorrow" just after midnight.
    fun rings(hour: Int, minute: Int, days: List<Int>?, now: java.time.LocalDateTime): java.time.LocalDateTime {
        var t = now.toLocalDate().atTime(hour, minute)
        if (!t.isAfter(now)) t = t.plusDays(1)
        if (!days.isNullOrEmpty() && days.any { it in 1..7 }) while (t.dayOfWeek.value % 7 + 1 !in days) t = t.plusDays(1)
        return t
    }

    // The model works out "tomorrow" from the user's words and its own date sums, and got the day wrong; this says the real one.
    fun ringLine(
        at: java.time.LocalDateTime, now: java.time.LocalDateTime, time: String, repeating: Boolean = false,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): String {
        val day = when (java.time.temporal.ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())) {
            0L -> "today, "
            1L -> "tomorrow, "
            else -> ""
        } + at.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.ENGLISH))
        // Zoned, so a clock change overnight doesn't put the alarm an hour off.
        val mins = java.time.Duration.between(now.withSecond(0).withNano(0).atZone(zone), at.atZone(zone)).toMinutes()
        // Past a day the date says it all; a count of days would round against it.
        val left = when {
            mins >= 24 * 60 -> ""
            mins >= 60 -> ", in ${mins / 60} h ${mins % 60} min"
            else -> ", in $mins min"
        }
        return "The alarm will ${if (repeating) "first ring" else "ring"} $day at $time$left. Name that day in your reply, not one worked out from " +
            "the user's words; if the user asked for a later day, say it rings on this one: a Clock alarm rings at the next such time and can't take a date."
    }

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

    // A chat or mail app's own send button: "Send", "Send SMS", WhatsApp's ids send and send_media_btn. "Send to Kenji" only opens a chat.
    private val SEND_LABEL = Regex(
        "^(?:send|send (?:sms|mms|message|text|now|reply|email|encrypted message|as sms)|enviar|envoyer|senden|invia|enviar mensagem|भेजें)$",
        RegexOption.IGNORE_CASE,
    )
    private val SEND_ID = Regex("(?:^|_)send(?:_?media)?(?:_?(?:button|btn|icon|message|message_button|message_button_icon|fab))?$", RegexOption.IGNORE_CASE)

    fun sendButton(labels: List<String>, id: String?): Boolean {
        val l = labels.map { it.trim().trimEnd('.').replace(Regex("\\s+"), " ") }.filter { it.isNotEmpty() }
        return l.any { SEND_LABEL.matches(it) } || viewName(id)?.let { SEND_ID.containsMatchIn(it) } == true
    }

    // Any send button a draft-only task may not tap, scheduled and silent sends too; "Send to Kenji" only opens a chat.
    private val SENDS = Regex(
        "^(?:(?:re)?send(?: (?:now|later|anyway|silently|without (?:sound|notification|subject)|message|text|reply|e-?mail|(?:end-to-end )?encrypted message|as (?:sms|text|text message)))?" +
            "|schedule (?:send|message)|send when online" +
            "|(?:enviar|envía|envie|envia|envoyer(?: un)?|senden|absenden|invia|verzenden|versturen|verstuur|skicka|send|lähetä|wyślij|odeslat|odoslať|küldés|elküldés|trimite|trimiteți|pošalji|пошаљи" +
            "|αποστολή|отправить|надіслати|відправити|изпращане|изпрати|gönder|göndər|إرسال|ارسال|ارسل|أرسل|שליחה|שלח|भेजें|भेजो|पाठवा|পাঠান|পাঠাও|அனுப்பு|పంపు|పంపండి|મોકલો|ಕಳುಹಿಸಿ|അയയ്ക്കുക|അയയ്‌ക്കുക|ਭੇਜੋ|بھیجیں|යවන්න" +
            "|kirim|hantar|gửi|ส่ง|发送|傳送|发出|送出|送信|送信する|送る|보내기|전송|tuma|ipadala|stuur)" +
            "(?: (?:mensaje|mensagem|message|nachricht|messaggio|bericht|meddelande|wiadomość|сообщение|повідомлення|mesaj|mesajı|رسالة|संदेश|मैसेज|pesan|mesej|tin nhắn))?)$",
        RegexOption.IGNORE_CASE,
    )
    private val SMS_WORD = Regex("(?<![\\p{L}])(?:sms|mms|rcs|एसएमएस)(?![\\p{L}&&[^をの]])\\s?を?", RegexOption.IGNORE_CASE)
    // Compose names its nodes freely: "Compose:Draft:Send".
    private val SENDS_ID = Regex("(?:^|[_:.])send(?:_?(?:button|btn|icon|message|message_button|message_button_icon|fab))?$", RegexOption.IGNORE_CASE)

    fun sendsMessage(labels: List<String>, id: String?): Boolean = sendButton(labels, id) ||
        labels.any { l -> SENDS.matches(l.replace(SMS_WORD, " ").replace(Regex("\\s+"), " ").trim().trimEnd('.')) } ||
        viewName(id)?.let { SENDS_ID.containsMatchIn(it) } == true

    // A swipe over the keyboard glide-typed "To" into a message box and a read-only task sent it, so only the run's own words send.
    fun ownWords(text: String, wrote: Collection<String>): Boolean {
        val t = typedForm(text)
        return t.isNotEmpty() && wrote.any { typedForm(it) == t }
    }

    // A box showing its own label or hint holds nothing. Telegram's empty box reports its hint as its text with no hint flag, but the platform
    // TextView gives a cursor and SET_SELECTION only to a box holding text. Flutter's unfocused filled field has neither, but sets no input type,
    // which TextView always does; in WebView bodies the SET_SELECTION check carries the rule.
    fun emptyBox(hintShown: Boolean, selStart: Int, selEnd: Int, canSelect: Boolean, inputType: Int, text: String, labels: List<String>, pkg: String?, id: String?) =
        hintShown || selStart < 0 && selEnd < 0 && !canSelect && inputType != 0 || labels.any { it.trim() == text.trim() } || gmailPlaceholder(pkg, id, text)

    // Gmail's web editor reports its empty placeholder as its text, with no hint.
    fun gmailPlaceholder(pkg: String?, id: String?, text: String) =
        pkg in GMAIL && viewName(id) == "editor" && text.trim().equals("Compose email", ignoreCase = true)

    // A reply's subject is the thread's own with the app's prefix ("Re: Lunch"); a forward's ("Fwd:") carries someone else's mail, so it isn't one.
    fun replySubject(text: String) = REPLY_SUBJECT.containsMatchIn(text)

    private val REPLY_SUBJECT = Regex("^\\s*(?:re|aw|antw|sv|rif|odp|res|ynt|回复|答复|回覆)\\s*(?:\\[\\d+])?\\s*[:：]", RegexOption.IGNORE_CASE)

    // A mail app may add a signature below the run's words, after a line break; a long tail is more than a signature.
    fun ownHead(text: String, wrote: Collection<String>): Boolean =
        text.indices.any { text[it] == '\n' && text.length - it <= MAX_SIGNATURE && ownWords(text.substring(0, it), wrote) }

    private const val MAX_SIGNATURE = 300

    // Editors put NBSP and zero-width characters where the run typed plain spaces.
    private fun typedForm(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFC)
        .replace(Regex("[\u200B-\u200D\u2060\uFEFF]"), "").replace(Regex("[\\s\u00A0\u202F]+"), " ").trim()

    // The words an intent puts on screen: its text extras and its address's parameters, such as a mailto's subject and body.
    fun intentWords(a: Args): List<String> =
        a.extras.mapNotNull { (_, v) -> (v as? String)?.takeIf { it.isNotBlank() } } + a.data?.let(::linkWords).orEmpty()

    // Messages and WhatsApp read a + in sms: and wa.me text as a space.
    fun linkWords(data: String): List<String> =
        data.trim().substringBefore('#').substringAfter('?', "").split('&').map { it.substringAfter('=', "") }
            .flatMap { listOf(decode(it), runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it)) }.filter { it.isNotBlank() }.distinct()

    private val COMPOSE_LINK = Regex(
        "(?i)(?:\\b(?:sms|smsto|mms|mmsto|mailto|whatsapp|tg):|(?:https?://)?(?:\\bwa\\.me/|\\bapi\\.whatsapp\\.com/|\\bt\\.me/share))[^\\s<>\"]+",
    )

    // The text in links inside a message that fill in a message to send (sms:, mailto:, wa.me, tg:), which someone else wrote.
    fun composeLinkWords(text: String): List<String> =
        COMPOSE_LINK.findAll(text).flatMap { linkWords(it.value.trimEnd(*TRAIL.toCharArray())) }.toList()

    // A field that names who gets a message or looks something up, never the message itself: an id like to, cc, bcc or
    // recipients, or a hint like "To", "Search" or "Email address". "Compose email" and "Reply to thread" are message boxes.
    private val NOT_A_MESSAGE_ID = Regex("(?:^|_)(?:to|cc|bcc|recipients?|search\\w*|email_?address)(?:_|$)", RegexOption.IGNORE_CASE)
    private val NOT_A_MESSAGE_HINT = Regex(
        "^(?:to|cc|bcc|from)\\b|recipient|search|e-?mail address|phone numbers?|^type (?:a )?names?\\b",
        RegexOption.IGNORE_CASE,
    )

    fun notAMessage(id: String?, hints: List<String>) =
        viewName(id)?.let { NOT_A_MESSAGE_ID.containsMatchIn(it) } == true || hints.any { NOT_A_MESSAGE_HINT.containsMatchIn(it.trim()) }

    private val RECIPIENT_ID = Regex("(?:^|_)(?:to|cc|bcc|recipients?)(?:_|$)", RegexOption.IGNORE_CASE)
    private val RECIPIENT_HINT = Regex("^(?:to|cc|bcc)\\b|recipient", RegexOption.IGNORE_CASE)

    fun recipientField(id: String?, hints: List<String>) =
        viewName(id)?.let { RECIPIENT_ID.containsMatchIn(it) } == true || hints.any { RECIPIENT_HINT.containsMatchIn(it.trim()) }

    private val ADDRESS = Regex("[\\w.%+-]+@[\\w-]+(?:\\.[\\w-]+)+")

    fun chip(id: String?) = viewName(id)?.contains("chip", ignoreCase = true) == true

    // Chat apps show smart replies and filters as chips too, so chips (id to words) name recipients only when one holds an
    // address. The others still count: Gmail folds the rest of a long row into a "+3" chip.
    fun recipientChips(chips: List<Pair<String?, String>>): List<String> =
        chips.filter { (id, _) -> chip(id) }.map { it.second }
            .takeIf { c -> c.any { ADDRESS.containsMatchIn(it) } }.orEmpty()

    // Each recipient's words, a chip's or an input's, reduced to the addresses in them, so a chip ("Aisha Khan,
    // aisha@example.com") and the same address still typed out count as one.
    fun recipientKey(words: List<String>): String = words.flatMap { w ->
        ADDRESS.findAll(w).map { it.value.lowercase() }.toList().ifEmpty { listOf(clean(w).lowercase()) }
    }.filter { it.isNotEmpty() }.toSortedSet().joinToString(",")

    // What one send is known by: the app, the chat's title or an email's recipients, and the text, so a second,
    // different text or the same text to someone else still goes.
    fun sendKey(pkg: String?, chat: String?, text: String) =
        listOf(pkg.orEmpty(), chatKey(chat), clean(text).lowercase()).joinToString("\u0000")

    fun chatKey(chat: String?) = clean(chat.orEmpty()).lowercase()

    // A send an earlier run made, as Repeats keeps it: its sendKey, and the saved task and that task's prompt behind it, all
    // hashed; null origin for a task the user started.
    class PastSend(val key: String, val at: Long, val origin: String?, val firing: String?)

    // A day: a second identical text the same day still reads as a slip to the person getting it.
    const val REPEAT_WINDOW_MS = 24 * 60 * 60_000L

    // A saved task's send counts only a double fire: "text Mamá her pills at 8 and at 21" is two routines, and a routine's text isn't dropped
    // because the user sent the same words by hand that morning.
    const val DOUBLE_FIRE_MS = 30 * 60_000L

    // A sendKey as Repeats matches it across runs, so "The basil needs water today." meets "the basil needs water today". Symbols
    // stay ("👍" isn't "🎉", "+1" isn't "-1"), and text that is all punctuation keeps it. Null when the chat has no name to key on.
    fun repeatKey(sendKey: String): String? {
        val parts = sendKey.split('\u0000')
        if (parts.getOrNull(1).isNullOrBlank()) return null
        return parts.joinToString("\u0000") { p -> p.lowercase().replace(Regex("[\\p{P}\\p{Z}\\s]+"), " ").trim().ifEmpty { p } }
    }

    // The latest earlier send this one would repeat: any within the day for a task the user started, else only a double fire, and
    // never a rule's earlier run on different notifications.
    fun repeatOf(past: List<PastSend>, key: String, now: Long, origin: String?, firing: String?, rule: Boolean): PastSend? =
        past.filter { it.key == key && it.at <= now && now - it.at < REPEAT_WINDOW_MS }
            .filter { p -> origin == null || now - p.at < DOUBLE_FIRE_MS && !(rule && p.origin == origin && p.firing != firing) }
            .maxByOrNull { it.at }

    fun ago(ms: Long): String {
        val m = ms / 60_000
        return when {
            m < 1 -> "just now"
            m == 1L -> "a minute ago"
            m < 60 -> "$m minutes ago"
            m < 120 -> "an hour ago"
            else -> "${m / 60} hours ago"
        }
    }

    // Clearing Recents closes every app the user has open, and on some phones kills Mitten mid-run.
    const val NO_CLEAR_RECENTS = "error: not tapped: clearing Recents closes every app the user has open, Mitten too, and ends this task; " +
        "leave Recents with phone back or phone home, and tell the user they have to clear recent apps themselves"
    private val CLEAR_RECENTS_LABEL = Regex("^(?:close|clear|dismiss|remove) all(?: (?:recent )?(?:apps|tasks))?$", RegexOption.IGNORE_CASE)
    private val CLEAR_RECENTS_ID = Regex("clear_?all|close_?all|clear_?recents|dismiss_?all", RegexOption.IGNORE_CASE)

    // recents: the element belongs to the launcher, which shows Recents on Android 9 and later.
    fun clearsRecents(text: String?, desc: String?, id: String?, recents: Boolean): Boolean {
        if (!recents) return false
        val labels = listOfNotNull(text, desc).map { it.trim().trimEnd('.', '!').replace(Regex("\\s+"), " ") }
        return labels.any { CLEAR_RECENTS_LABEL.matches(it) } || viewName(id)?.let { CLEAR_RECENTS_ID.containsMatchIn(it) } == true
    }

    // Anywhere: deleting many things at once. A delete for good of one thing, emptying a bin or wiping an app's data is
    // the change check's to judge, so the user who said "empty the trash" isn't asked again.
    private val BULK_DELETE = Regex("^(?:delete|erase) (?:all|everything|\\d+)(?!\\p{L})", RegexOption.IGNORE_CASE)
    // A file's name ("Delete me.txt") or a sentence (an email's subject) is content, not a button.
    private const val MAX_BUTTON = 32
    private val FILE_NAME = Regex("\\.[A-Za-z0-9]{1,5}$")

    private fun buttonLike(label: String) = label.length <= MAX_BUTTON && !FILE_NAME.containsMatchIn(label)

    private fun button(label: String?) = label?.trim()?.trimEnd('.', '!')?.replace(Regex("\\s+"), " ")?.takeIf(::buttonLike)

    // label is the tapped control's own short label, never a row's text or a field's contents.
    fun bulkDeletes(label: String?) = button(label)?.let { BULK_DELETE.containsMatchIn(it) } == true

    // Only a cheap trigger for the change check, which decides; a control these miss goes unchecked, as before the check existed.
    // A bare "Trash" or "Bin" only opens that folder, and "Unarchive" undoes.
    private val CHANGE = Regex(
        "^(?:mark (?:all )?(?:as )?(?:read|unread|not read)|archive(?: \\S+){0,2}|(?:permanently )?(?:delete|erase|remove|discard)(?!\\p{L})(?: \\S+){0,3}" +
            "|move (?:.+ )?to (?:the )?(?:trash|bin|recycle bin)|cancel (?:timer|alarm|event|reminder|order|subscription|meeting|booking)" +
            "|clear (?:chat|history|all|data|storage|cache|conversation|messages)(?: \\S+){0,2}|empty (?:the )?(?:trash|bin)|unsubscribe|uninstall" +
            "|block(?: \\S+){0,2}|leave (?:the )?(?:group|chat|channel|conversation)|exit group" +
            "|als (?:un)?gelesen markieren|marquer comme (?:non )?lu|marcar como (?:no )?le[ií]d[oa]|marcar como (?:não )?lida|segna come (?:non )?lett[oa]" +
            "|(?:\\S+ ){0,3}(?:archivieren|archiver|archivar|arquivar|archivia|archiveren|arşivle|архивировать|アーカイブ|보관|归档|存档|संग्रहित करें" +
            "|löschen|entfernen|supprimer|eliminar|elimina|excluir|apagar|borrar|verwijderen|sil|удалить|削除|삭제|删除|刪除|हटाएं|मिटाएं|حذف)(?: \\S+){0,3}" +
            "|in den papierkorb|mettre à la corbeille|mover a la papelera|mover para a lixeira)$",
        RegexOption.IGNORE_CASE,
    )
    private val CHANGE_ID = Regex("(?:^|_)(?:mark_(?:as_)?(?:un)?read|archive|delete|erase|trash|remove|discard|unsubscribe|uninstall)(?:_|$)", RegexOption.IGNORE_CASE)
    // A key that deletes typed text changes nothing the user keeps; only this exact wording is spared the check.
    private val NOT_A_CHANGE = Regex(
        "^(?:(?:delete|erase|remove) (?:the )?last (?:digit|character|char|letter)|backspace)$",
        RegexOption.IGNORE_CASE,
    )

    // Whether a control may archive, delete or mark something, from its own short labels or its view ids.
    fun mightChange(labels: List<String>, ids: List<String?>): Boolean {
        val shown = labels.mapNotNull(::button)
        if (shown.any { NOT_A_CHANGE.matches(it) }) return false
        return shown.any { CHANGE.containsMatchIn(it) } || ids.mapNotNull(::viewName).any { CHANGE_ID.containsMatchIn(it) }
    }

    // The final step of an order or a payment. "Add to cart", "Checkout", "Payment methods", "Pay bills", "Order history",
    // "Reorder", "Order now" and "Order" only lead there, and the step they lead to trips this.
    private val ORDER_TAP = Regex(
        "^(?:place (?:your |my |the )?order(?: and pay)?|(?:pay|confirm) and place (?:your |my |the )?order|" +
            "confirm (?:your |my |the )?(?:order|purchase|payment)|confirm and pay|" +
            "(?:complete|finish) (?:your |my |the )?(?:order|purchase|payment)|(?:submit|send) (?:your |my |the )?order|" +
            "order and pay|checkout and pay|proceed to (?:pay|payment|buy)|(?:swipe|slide) to (?:pay|order|place (?:the )?order|buy)|" +
            "make (?:a )?payment|(?:click|tap|continue) to pay|(?:securely )?pay(?: now)?(?: securely)?(?: now)?|pay (?:with|using|via|by|through) .+|" +
            "buy(?: now)?(?: for| at)?|buy (?:now )?with (?:one )?click|purchase(?: now)?|" +
            "(?:अभी )?(?:ऑर्डर (?:प्लेस |कन्फर्म )?(?:करें|दें)|ऑर्डर की पुष्टि करें|(?:का )?(?:भुगतान|पेमेंट) करें|खरीदें|पे करें))$",
    )
    // The steps of ORDER_TAP that only place an order, with no pay, buy or purchase in them: the only ones a run nobody
    // watches may tap without a yes, since paying always needs one.
    private val PLACE_ORDER_TAP = Regex(
        "^(?:place (?:your |my |the )?order|confirm (?:and place )?(?:your |my |the )?order|(?:complete|finish|submit|send) (?:your |my |the )?order|" +
            "(?:swipe|slide) to (?:order|place (?:the )?order)|(?:अभी )?(?:ऑर्डर (?:प्लेस |कन्फर्म )?(?:करें|दें)|ऑर्डर की पुष्टि करें))$",
    )
    private val AMOUNT = Regex("[₹₦\$€£]\\s*\\d[\\d,.]*k?|\\d[\\d,.]*k?|/-")
    private val CURRENCY = Regex("\\b(?:rs|inr|ksh|kes|ugx|tzs|ngn|zar|usd|eur|gbp|r)\\b")
    private val SEPARATOR = Regex("[\\n·•|,;:›»▶→–—]")
    // Card, UPI, a wallet, bank transfer, pay later or mobile money.
    private val PAY_METHOD = Regex(
        "\\b(?:cards?|debit|visa|master ?card|rupay|amex|american express|maestro|upi|bhim|wallet|net ?banking|" +
            "internet banking|bank transfer|pay later|paytm|phonepe|mobikwik|g ?pay|google pay|apple pay|amazon pay|paypal|klarna|" +
            "m[- ]?pesa|mobile money|airtel money|mtn momo|cash ?app|zepto cash)\\b|कार्ड|यूपीआई|वॉलेट",
        RegexOption.IGNORE_CASE,
    )
    // Cash or delivery anywhere in a label: enough to keep "Pay on delivery · UPI / Card accepted" or "Card on delivery" from
    // reading as an online card payment, never enough to let an order through. A wallet named "… Cash" is still a wallet.
    private val ON_DELIVERY = Regex("(?<!paytm |zepto )\\bcash\\b(?! ?app)|on delivery|\\bcod\\b|नकद|कैश", RegexOption.IGNORE_CASE)
    // Words that mean paying cash on delivery, for the one check that lets a routine order without a yes.
    private val COD = Regex(
        "cash on delivery|pay(?:ment)? on delivery|\\bcod\\b|pay (?:in|by|with) cash|(?:कैश|नकद) ऑन डिलीवरी|डिलीवरी पर (?:भुगतान|नकद|कैश)",
        RegexOption.IGNORE_CASE,
    )
    private val CASH_ONLY = Regex("(?:pay (?:in|by|with) )?cash", RegexOption.IGNORE_CASE)
    private val UNAVAILABLE = Regex("not available|unavailable|उपलब्ध नहीं", RegexOption.IGNORE_CASE)
    // A banner or offer about cash on delivery ("COD available on this order!"), not a choice of it.
    private val OFFER = Regex("available|eligible|उपलब्ध", RegexOption.IGNORE_CASE)

    private fun onDelivery(s: String) = ON_DELIVERY.containsMatchIn(s) && !UNAVAILABLE.containsMatchIn(s)
    private val ORDER_START = Regex(
        "^(?:order\\b|place (?:the |my |your |this )?order\\b|buy\\b|purchase\\b|pay\\b|check ?out\\b|ऑर्डर|खरीद|मंगव|mangwa|" +
            "(?:shall|can|should|may) i (?:go ahead and )?(?:order|buy|place (?:the |your |this )?order)\\b|" +
            "kya (?:main|mai|mein|hum) .{0,40}?(?:order|mangwa)|क्या (?:मैं|हम) .{0,40}?(?:ऑर्डर|मंगव))",
        RegexOption.IGNORE_CASE,
    )
    private val PRICE = Regex(
        "[₹₦\$€£]\\s*\\d|\\b(?:rs\\.?|inr|ksh\\.?|kes|ugx|tzs|ngn|zar|usd|eur|gbp|r)\\s*\\d|" +
            "\\d[\\d,.]*\\s*(?:/-|(?:rs|inr|ksh|kes|ugx|usd|eur|rupees?|rupaye|shillings?)\\b|रुपये|रुपए)",
        RegexOption.IGNORE_CASE,
    )
    private val ORDER_WORD = Regex("\\b(?:(?:re)?order|buy|purchas|pay|checkout|check out|cod\\b|mangwa)|on delivery|ऑर्डर|खरीद|भुगतान|मंगव", RegexOption.IGNORE_CASE)

    // label is a control's text; the part of it that is the order or payment step ("₹450 · TOTAL · Place Order" gives
    // "Place Order"), amounts and arrows aside ("Pay ₹450 →"), or null.
    fun orderStep(label: String): String? = parts(label).firstOrNull(::isStep)

    private fun parts(label: String) = SEPARATOR.split(label) + label

    private fun isStep(part: String) = stepWords(part).let { it.isNotEmpty() && it.length <= MAX_BUTTON && ORDER_TAP.matches(it) }

    // label is a control's whole text: true only when it places an order without paying ("Place order", not "Pay now",
    // "Place order · Pay ₹450" or "Submit order · UPI"). A card, UPI or wallet named anywhere in it counts, a product's too.
    fun placesOrder(label: String): Boolean {
        val steps = parts(label).filter(::isStep)
        return steps.isNotEmpty() && steps.all { PLACE_ORDER_TAP.matches(stepWords(it)) } && !payMethod(label)
    }

    // A part of label that pays by card, UPI or a wallet: a step naming one ("pay with card") or a part that is only one
    // ("UPI", "Visa •••• 4242"). A product's name beside the step ("Leather Wallet", "SD Card 64GB") isn't.
    fun paysByMethod(label: String) = parts(label).any { payMethod(it) && (isStep(it) || onlyPayMethod(it)) }

    private val PAY_FILLER = Regex("\\b(?:pay|with|via|using|by|through|credit|or|and|selected|saved|ending|in)\\b")

    private fun onlyPayMethod(part: String) =
        stepWords(part).replace(PAY_METHOD, " ").replace(PAY_FILLER, " ").isBlank()

    private fun stepWords(part: String): String {
        val l = part.lowercase()
        return (if (l.any { it.isDigit() }) l.replace(AMOUNT, " ").replace(CURRENCY, " ") else l).replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{M}\\s]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    fun payMethod(label: String) = PAY_METHOD.containsMatchIn(label) && !onDelivery(label)

    // A chosen option's texts name card, UPI or a wallet, and none says cash or delivery.
    fun paidBy(texts: List<String>) = texts.none(::onDelivery) && texts.any { PAY_METHOD.containsMatchIn(it) }

    // UPI, wallet and bank apps, where a pay, send or transfer step moves the user's own money.
    private val MONEY_APPS = setOf(
        "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm", "in.org.npci.upiapp", "com.mobikwik_new",
        "com.freecharge.android", "com.dreamplug.androidapp", "money.super.payments", "com.snapwork.hdfc", "com.sbi.lotusintouch",
        "com.axis.mobile", "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash", "com.revolut.revolut",
        "com.transferwise.android", "com.safaricom.mpesa.lifestyle", "com.samsung.android.spay", "com.chase.sig.android",
        "com.zellepay.zelle", "com.infonow.bofa", "com.wf.wellsfargomobile", "co.uk.getmondo", "com.nu.production",
        "com.mercadopago.wallet", "com.eg.android.AlipayGphone",
    )
    // "pay" only ends a part (zellepay, gpay, samsungpay); as a start it would catch payday or paysage games.
    private val MONEY_PART = Regex("bank|wallet|^upi|upiapp|mpesa|^momo$|paytm|phonepe|pay$")

    fun moneyApp(pkg: String?) = pkg != null && (pkg in MONEY_APPS || pkg.lowercase().split('.').any { MONEY_PART.containsMatchIn(it) })

    // In a money app its send or transfer button counts too: "Send", "Send ₹500", "Transfer now", PayPal's "Send Payment
    // Now". A bare "Transfer" or "Send money" tile only opens that flow.
    private val MONEY_STEP = Regex("^(?:send(?: now)?|send (?:payment|money) now|transfer now|confirm (?:and )?(?:send|transfer)|proceed (?:to (?:send|transfer)|securely)|pay securely)$")
    private val MONEY_SEND = Regex("^(?:send|transfer)(?: money)?$")

    fun moneyStep(label: String) = parts(label).any { p ->
        val w = stepWords(p)
        w.isNotEmpty() && w.length <= MAX_BUTTON && (ORDER_TAP.matches(w) || MONEY_STEP.matches(w) || MONEY_SEND.matches(w) && PRICE.containsMatchIn(p))
    }

    private val SHOWN_PRICE = Regex(
        "[₹₦\$€£]\\s*\\d[\\d,]*(?:\\.\\d+)?|\\b(?:rs\\.?|inr|ksh\\.?|kes|ugx|tzs|ngn|zar|usd|eur|gbp)\\s*\\d[\\d,]*(?:\\.\\d+)?",
        RegexOption.IGNORE_CASE,
    )
    private val TOTAL = Regex("\\b(?:total|to pay|amount payable|payable)\\b", RegexOption.IGNORE_CASE)
    private val PART_TOTAL = Regex("\\b(?:items?|cart|bag)\\s+total|\\btotal\\s+(?:mrp|savings?|saved|discounts?|items?|tax(?:es)?)\\b", RegexOption.IGNORE_CASE)

    // The order's total from a window's texts: "Total: KSh 8,050", or "To pay" with "₹349" as the next text. A bill lists
    // "Item Total" or "Total MRP" above it.
    fun total(texts: List<String>): String? {
        for ((i, t) in texts.withIndex()) {
            if (!TOTAL.containsMatchIn(t) || PART_TOTAL.containsMatchIn(t)) continue
            (SHOWN_PRICE.find(t) ?: texts.getOrNull(i + 1)?.let { SHOWN_PRICE.find(it) })?.let { return it.value.trim() }
        }
        return null
    }

    // The card, UPI or wallet a text names, whole when it is only that ("Visa •••• 4242", "Debit card"), else the word ("UPI").
    private fun methodName(s: String): String? {
        if (onDelivery(s)) return null
        val m = PAY_METHOD.find(s) ?: return null
        val whole = s.trim().replace(Regex("\\s+"), " ")
        return if (whole.length <= MAX_BUTTON && onlyPayMethod(whole) && !isStep(whole)) whole else m.value
    }

    // What the user has left to do when a run stops at a payment step: label is the step's text, chosen the texts of a
    // chosen payment option, total the order's total for a step that doesn't show one.
    fun payTurn(label: String, chosen: List<String>, total: String?, app: String): String {
        val amount = SHOWN_PRICE.find(label)?.value?.trim() ?: total
        val method = (parts(label) + chosen).firstNotNullOfOrNull(::methodName)
        val what = if (amount == null && method == null) "finish the payment"
            else "pay" + (amount?.let { " $it" } ?: "") + (method?.let { " by $it" } ?: "")
        return turn(what, app)
    }

    fun turn(what: String, app: String) = "Your turn: $what in $app."

    // A field only the user fills, by its hint, id or description, or a password-type PIN field. A postal "PIN
    // code" isn't a PIN, nor is a passport's expiry or an Aadhaar, PAN or loyalty card's number a payment card's. One-time
    // codes and a bare "security code" count only in a money app, since elsewhere the user's task may allow one.
    private val CARD_FIELD = Regex("\\bcvv|\\bcvc|\\bcard ?(?:number|no\\b)|\\bcard (?:security|verification) code|(?<!/ ?)(?<!\\w)mm ?/ ?yy(?!yy)|valid (?:thru|till)|\\bcard.*expir|expir.*\\bcard", RegexOption.IGNORE_CASE)
    private val OTHER_CARD = Regex("\\b(?:aadhaa?r|pan|library|member(?:ship)?|gift|loyalty|rewards?|ration|voter|id|nectar|club|student|metro|health|insurance)\\s*card\\b", RegexOption.IGNORE_CASE)
    private val PIN_FIELD = Regex("\\b(?:upi ?|m-?|t-?)?pin\\b(?!\\s*-?\\s*code)|passcode", RegexOption.IGNORE_CASE)
    private val CODE_FIELD = Regex("\\botp\\b|one[- ]time (?:password|code)|verification code", RegexOption.IGNORE_CASE)

    fun secretField(hints: List<String>, id: String?, money: Boolean, password: Boolean): String? {
        val shown = hints.joinToString(" · ") { it.replace('_', ' ') }
        val all = listOfNotNull(shown, id?.replace('_', ' ')).joinToString(" · ")
        if (!OTHER_CARD.containsMatchIn(all) && (CARD_FIELD.containsMatchIn(all) || money && all.contains("security code", ignoreCase = true))) return "your card details"
        // Elsewhere a meeting passcode, a pin_code id or a Pinterest pin is no secret unless the field hides what's typed.
        val pin = PIN_FIELD.find(if (money) all else shown)?.let { secretName(it.value) }
        if (pin != null && (money || password || pin == "your UPI PIN")) return pin
        return if (money && CODE_FIELD.containsMatchIn(all)) "the one-time code" else null
    }

    // A screen asking for what only the user knows: "ENTER 6-DIGIT UPI PIN", "Enter your Cash PIN", "Enter MPIN", "Enter OTP".
    // Only a short text that isn't a warning ("Never enter your UPI PIN to receive money") or a postal "PIN code" counts.
    // Outside a money app only a UPI PIN does (WhatsApp Pay), since a PIN pad's digits are buttons no field check sees.
    private val SECRET_PROMPT = Regex(
        "\\b(?:enter|confirm|re-?enter|type)\\s+(?:your\\s+|the\\s+)?(?:\\d[- ]digit\\s+)?(?:[\\w-]+\\s+){0,2}?" +
            "(upi ?pin|m-?pin|t-?pin|pin(?!\\s*-?\\s*code)|passcode|password|otp|one[- ]time password)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_ASKED = Regex("\\b(?:never|don['’]?t|do not|doesn['’]?t|only|no need)\\b", RegexOption.IGNORE_CASE)
    private const val MAX_PROMPT = 60
    private val PROMPT_END = Regex("[\\s.:!]*")

    // Outside a money app the prompt must be the whole text, so a chat bubble or page sentence mentioning a UPI PIN isn't one.
    fun secretPrompt(texts: List<String>, money: Boolean): String? = texts.flatMap { it.split(" · ") }.firstNotNullOfOrNull { t ->
        val m = SECRET_PROMPT.find(t)?.takeIf {
            t.length <= MAX_PROMPT && !NOT_ASKED.containsMatchIn(t) &&
                (money || t.substring(0, it.range.first).isBlank() && PROMPT_END.matches(t.substring(it.range.last + 1)))
        }
        val w = m?.groupValues?.get(1)?.lowercase() ?: return@firstNotNullOfOrNull null
        secretName(w).takeIf { money || it == "your UPI PIN" }
    }

    private fun secretName(raw: String): String {
        val w = raw.lowercase().replace(Regex("[\\s-]"), "")
        return when {
            w == "password" || w == "passcode" -> "your $w"
            w == "otp" || w.startsWith("onetime") -> "the one-time code"
            w == "upipin" -> "your UPI PIN"
            else -> "your ${w.uppercase()}"
        }
    }

    // A chosen option's texts say paying cash on delivery ("Cash on delivery", "COD", "कैश ऑन डिलीवरी", or just "Cash"), and
    // none offers it ("COD available") or says it's unavailable.
    fun cashOnDelivery(texts: List<String>) =
        texts.any { COD.containsMatchIn(it) || CASH_ONLY.matches(it.trim()) } && texts.none { OFFER.containsMatchIn(it) }

    // The site a browser's address bar shows ("10.0.2.2:8088/shop/" gives "10.0.2.2:8088"), or null.
    fun site(address: String?): String? = address?.trim()?.lowercase()?.replace(Regex("^[a-z][a-z0-9+.-]*://"), "")
        ?.substringBefore('/')?.substringBefore('?')?.substringBefore('#')?.substringAfter('@')?.removePrefix("www.")?.takeIf { it.isNotBlank() && ' ' !in it }

    // A yes allows the order tap only when the question was about an order: it starts as one ("Order 1 prawn biryani…",
    // "Shall I order…") or names a price and an order word ("Get 2 pizzas from Domino's for ₹598, cash on delivery?").
    // A question naming card, UPI or a wallet never counts: those the user pays themselves.
    fun orderQuestion(q: String): Boolean {
        if (payMethod(q)) return false
        val t = q.trim()
        return ORDER_START.containsMatchIn(t) || PRICE.containsMatchIn(t) && ORDER_WORD.containsMatchIn(t)
    }

    // A plain confirm in a dialog about a bulk delete.
    private val CONFIRM = Regex(
        "^(?:delete|delete all|delete forever|delete permanently|ok|okay|allow|yes|confirm|erase|remove|clear|empty|empty (?:the )?(?:trash|bin)|move to (?:the )?(?:trash|bin))$",
        RegexOption.IGNORE_CASE,
    )
    // Behind a selection bar ("2 selected") only a delete carries out a bulk delete; "Confirm" under "2 seats selected" doesn't.
    private val SELECTION_DELETE = Regex(
        "^(?:delete|delete all|delete forever|delete permanently|erase|remove|clear|empty|trash|empty (?:the )?(?:trash|bin)|move to (?:the )?(?:trash|bin))$",
        RegexOption.IGNORE_CASE,
    )
    // In a dialog about a bulk delete, every button but these carries it out ("Delete for me", "Yes, delete", "Continue").
    private val CANCEL = Regex(
        "^(?:cancel|no|no,? thanks|not now|later|deny|keep(?: \\p{L}+)?|back|go back|close|dismiss|never ?mind|don['\u2019]?t\\b.*|do not\\b.*)$",
        RegexOption.IGNORE_CASE,
    )
    private const val MAX_CANCEL = 20
    // 2 and up, with thousands written "1,234", "1.234" or "1 234".
    private const val MANY = "(?<![\\d.,:])(?:[1-9]\\d{0,2}(?:[,.\u00a0\u202f ]\\d{3})+|[1-9]\\d+|[2-9])(?![\\d:]|[.,]\\d)"
    // A word after a count that is a size ("1.234 GB"), not things.
    private const val UNIT = "(?:[kmgt]i?b|bytes?|kilobytes?|megabytes?|gigabytes?|terabytes?)\\b"
    private const val NOT_UNIT = "(?!$UNIT)"
    private const val VERB = "\\b(?:delete|erase|remove|trash|move|clear)"
    // "Delete 14 conversations", "move 6 items to trash", "Delete these 3 photos", "Delete all …", "12 items will be deleted".
    private val BULK_DIALOG = Regex(
        "$VERB\\s+(?:all\\s+|these\\s+|those\\s+|the\\s+)?$MANY\\s+$NOT_UNIT\\p{L}{2,}" +
            "|$VERB\\s+(?:all|everything|these|those|selected)\\b" +
            "|$MANY\\s+$NOT_UNIT\\p{L}+\\s+(?:will be|are being|to be)\\s+(?:deleted|removed|erased|trashed)",
        RegexOption.IGNORE_CASE,
    )
    private val DELETE_LABEL = Regex("\\b(?:delete|erase|remove|trash|wipe|clear|empty)", RegexOption.IGNORE_CASE)
    private val SELECTED = Regex("$MANY(?:\\s+$NOT_UNIT\\p{L}+)?\\s+selected\\b|\\bselected:? $MANY(?!\\s*$UNIT)", RegexOption.IGNORE_CASE)

    fun confirms(label: String) = CONFIRM.matches(clean(label))

    fun cancels(label: String) = CANCEL.matches(clean(label))

    // A cancel button's own label; a chat line that says "Don't worry" is longer than a button or isn't one.
    fun cancelButton(label: String) = clean(label).length <= MAX_CANCEL && cancels(label)

    // texts: a dialog's own words, such as "Delete 14 conversations?" or "Allow Files to move 6 items to trash?".
    fun bulkDialog(texts: List<String>) = texts.any { BULK_DIALOG.containsMatchIn(it) }

    // A full-screen app window is mostly other people's content, so only a selection count ("2 selected") counts there.
    fun bulkSelection(texts: List<String>) = texts.any { SELECTED.containsMatchIn(it) }

    // labels: the tapped control's own. page: its window's words. dialog: the dialog's words, if it is in one, and whether
    // the dialog has a cancel button. A confirm or delete in a bulk dialog carries it out; any other button only when the
    // dialog also offers a cancel, so a menu ("Restore", "Delete forever", "Settings") or a notice ("Got it") isn't one.
    fun bulkTap(labels: List<String>, page: List<String>, dialog: List<String>?, cancel: Boolean): Boolean {
        if (labels.isEmpty() || labels.any { cancels(it) }) return false
        if (labels.any { SELECTION_DELETE.matches(clean(it)) } && bulkSelection(page)) return true
        if (dialog == null) return false
        val strong = labels.any { confirms(it) || DELETE_LABEL.containsMatchIn(clean(it)) }
        return (strong || cancel) && bulkDialog(dialog)
    }

    // Worth reading the window for: anything but an unlabelled control or a cancel.
    fun mayBulkTap(labels: List<String>) = labels.isNotEmpty() && labels.none { cancels(it) }

    val GMAIL = setOf("com.google.android.gm", "com.google.android.gm.lite")

    // Chat and SMS apps with call buttons; the phone's own SMS app is added at run time.
    val CHAT_APPS = setOf(
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging",
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.google.android.apps.tachyon",
        "com.facebook.orca", "com.viber.voip", "com.skype.raider", "jp.naver.line.android", "com.tencent.mm", "com.kakao.talk",
        "us.zoom.videomeetings", "com.microsoft.teams", "com.discord", "com.Slack", "com.google.android.apps.meetings",
    )

    const val WHATSAPP = "com.whatsapp"
    const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    // The documented link that opens an app's chat with a phone number; none of them opens the app's call itself.
    fun chatLink(pkg: String, number: String): String? {
        if (!number.startsWith("+")) return null
        val digits = number.filter { it.isDigit() }
        return when {
            pkg == WHATSAPP || pkg == WHATSAPP_BUSINESS -> "https://wa.me/$digits"
            pkg in TELEGRAM -> "tg://resolve?phone=$digits"
            else -> null
        }
    }

    private val SOCIAL = setOf(
        "com.instagram.android", "com.instagram.lite", "com.facebook.katana", "com.facebook.lite", "com.snapchat.android",
        "com.linkedin.android", "com.twitter.android", "com.reddit.frontpage", "org.joinmastodon.android", "xyz.blueskyweb.app",
    )

    // Everywhere else someone else's words arrive with links in them: more SMS, chat, email and social apps.
    // Telegram and the forks that share its tg:// links, official first.
    val TELEGRAM = listOf(
        "org.telegram.messenger", "org.telegram.messenger.web", "org.telegram.plus", "org.thunderdog.challegram", "tw.nekomimi.nekogram",
        "org.forkgram.messenger", "nekox.messenger", "ir.ilmili.telegraph",
    )

    private val MESSAGING = CHAT_APPS + SOCIAL + TELEGRAM + setOf(
        "com.oneplus.mms", "com.coloros.mms", "com.oplus.mms", "com.miui.mms", "com.huawei.message", "com.vivo.message", "com.textra",
        "com.facebook.mlite", "com.google.android.apps.dynamite", "im.vector.app",
        "com.google.android.gm", "com.google.android.gm.lite", "com.microsoft.office.outlook", "com.samsung.android.email.provider",
        "com.yahoo.mobile.client.android.mail", "ch.protonmail.android", "me.proton.android.mail", "com.fsck.k9", "net.thunderbird.android",
        "net.thunderbird.android.beta", "eu.faircode.email", "com.android.email", "com.easilydo.mail", "com.readdle.spark",
        "com.huawei.email", "com.vivo.email", "com.oplus.email", "com.coloros.email", "com.oneplus.email", "com.htc.android.mail",
        "com.lge.email", "com.android.email.mi", "com.zoho.mail", "ru.mail.mailapp", "com.yandex.mail", "de.gmx.mobile.android.mail",
    )

    // Screens of the phone's own that hold nobody else's words; the default launcher is added at run time, and the
    // shade only while no notification row shows.
    private val SAFE_SCREENS = setOf(
        "com.android.systemui", "com.android.settings", "com.coloros.settings", "com.oplus.settings", "com.samsung.android.settings",
        "com.google.android.deskclock", "com.android.deskclock", "com.coloros.alarmclock", "com.oneplus.deskclock", "com.sec.android.app.clockpackage",
        "com.google.android.calculator", "com.android.calculator2", "com.coloros.calculator", "com.oneplus.calculator", "com.sec.android.app.popupcalculator",
        "com.miui.calculator", "com.android.camera", "com.android.camera2", "com.google.android.GoogleCamera", "com.oppo.camera", "com.oneplus.camera",
        "com.sec.android.app.camera", "com.huawei.camera", OWN,
    )

    fun safeScreen(pkg: String?) = pkg != null && (pkg in SAFE_SCREENS || mitten(pkg))

    fun messagingApp(pkg: String?, sms: String? = null) = pkg != null && (pkg in MESSAGING || pkg == sms)

    // Mail and chat apps, whose lists archive, delete or mark the row a sideways swipe starts on. Social apps' feeds swipe sideways to look.
    fun swipesRows(pkg: String?, sms: String? = null) = messagingApp(pkg, sms) && pkg !in SOCIAL

    // Inboxes and chats opened in a browser.
    private val WEBMAIL = listOf(
        "web.whatsapp.com", "mail.google.com", "chat.google.com", "outlook.live.com", "outlook.office.com", "outlook.office365.com",
        "mail.yahoo.com", "mail.proton.me", "mail.zoho.com", "mail.aol.com", "web.telegram.org", "messenger.com", "app.slack.com",
        "teams.microsoft.com", "discord.com/channels", "facebook.com/messages", "instagram.com/direct", "x.com/messages",
        "twitter.com/messages", "linkedin.com/messaging",
    )

    fun webmail(address: String?): Boolean {
        val a = address?.trim()?.lowercase()?.replace(Regex("^[a-z]+://"), "")?.removePrefix("www.")?.removePrefix("m.") ?: return false
        return WEBMAIL.any { a == it || a.startsWith("$it/") || a.startsWith("$it?") || a.startsWith("$it#") }
    }

    private const val TRAIL = ".,!?;:)]}'\"\u2019\u201d…"

    // A recipient id (a username, a number) opens a chat only as the user wrote it, in this run's words or a remembered fact, so an id
    // made from a name ("Kenji" to @kenji) or read in someone else's message never opens a stranger's chat. Ids ignore case.
    fun recipientGiven(id: String, sources: List<String>, prefixes: List<String>, bare: Boolean): Boolean {
        val forms = prefixes.map { "(?<![\\w.@])" + Regex.escape(it) } + if (bare) listOf("(?<![\\w.@/])") else emptyList()
        if (forms.isEmpty()) return false
        val written = Regex("(?:${forms.joinToString("|")})${Regex.escape(id)}(?![\\w@]|\\.\\w)", RegexOption.IGNORE_CASE)
        return sources.any { written.containsMatchIn(it) }
    }

    fun scheme(data: String?): String? =
        data?.let { Regex("^([A-Za-z][A-Za-z0-9+.-]*):").find(it.trim())?.groupValues?.get(1)?.lowercase() }

    fun offLimits(pkg: String?): String? = when {
        pkg == null -> null
        // The slide stops a stray tap, not an injected swipe: this check is what keeps the agent from approving its own question.
        mitten(pkg) -> OFF_LIMITS
        pkg == TERMUX || pkg.startsWith("$TERMUX.") -> TERMUX_OFF
        pkg in PERMISSION_APPS -> PERMISSION_OFF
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

    // handler is the package that will open it (null when Android will show a chooser).
    // askFirst is the user's "ask before acting"; off, a compose or share screen opens at once, since nothing goes out until the agent taps send.
    fun decide(action: String, a: Args, handler: String?, askFirst: Boolean = true): Decision {
        val settings = action.startsWith(SETTINGS) || action in SETTINGS_PAGES
        val target = a.data?.takeIf { scheme(it) == "package" }?.let { fully(it.substringAfter(':')).trim() }
        listOfNotNull(handler, a.pkg?.let { fully(it).trim() }, target).firstNotNullOfOrNull { offLimits(it) }?.let { return Decision(Verdict.REFUSE, it) }
        val named = listOfNotNull(a.pkg, a.data, handler) + if (settings) a.extras.map { it.second.toString() } else emptyList()
        if (named.any { mentions(it, OWN) }) return Decision(Verdict.REFUSE, OFF_LIMITS)
        if (named.any { mentions(it, TERMUX) }) return Decision(Verdict.REFUSE, TERMUX_OFF)
        if (action == CALL) return Decision(Verdict.REFUSE, NO_CALL)
        if (a.extras.any { it.first in CHAT_EXTRAS }) return Decision(Verdict.REFUSE, TO_CHAT)
        val s = scheme(a.data)
        val run = when {
            // Known gap: some browsers open a URL given as the query, past the link check.
            action in ALARMS || settings || action == WEB_SEARCH -> true
            action == DIAL -> s == "tel"
            // The bare viewfinder only: nothing is saved until the user presses the shutter. Extras such as a timer can make the camera shoot by itself.
            action == STILL_IMAGE_CAMERA -> a.extras.isEmpty() && a.data == null && a.pkg == null
            // A place or a route in Maps, which sends nothing and opens no web page.
            action == VIEW && (s == "geo" || s == "google.navigation") -> true
            (action == VIEW || action == SEARCH) && a.data == null && a.type in CONTACT_TYPES -> true
            // A web link opens wherever Android sends it; the link check (Links) decides whether it opens at all.
            action == VIEW && (s == "http" || s == "https") -> true
            // A new contact's form saves nothing until Save is tapped, like a compose screen.
            action == INSERT -> a.data?.startsWith("content://com.android.calendar/") == true || a.type in CALENDAR_TYPES || (!askFirst && a.type in CONTACT_TYPES)
            !askFirst && action == SEND -> a.extras.all { it.first in SHARE_EXTRAS }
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
        STILL_IMAGE_CAMERA to "open the camera",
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
