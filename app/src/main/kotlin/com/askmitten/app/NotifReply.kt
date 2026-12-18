package com.askmitten.app

import android.content.Context
import android.os.SystemClock
import android.util.Log

object NotifReply {
    const val CANCEL_MS = 4_000L
    private const val CONFIRM_MS = 1_500L
    private const val MAX_TITLE = 60
    private const val MAX_TEXT = 2_000

    // How long the first message waits for the reply judge, from its start; send() waits its own full time.
    private const val OFFER_WAIT_MS = 5_000L

    private const val IN_APP = "reply in the app instead, under the brief's rules for sending"

    // The chats the user's words loosely name, with the reply judge started on them; null when none could be offered.
    // Call the result once the rest of the prompt is built: it waits for the judge and words the offer.
    fun offer(ctx: Context, task: String): (() -> String?)? {
        if (!Agent.running || Agent.source != RunSource.USER || !NotifReader.connected) return null
        val chats = NotifReader.chats()
        val loose = chats.mapNotNull { c -> named(task, c)?.let { it to c } }.distinctBy { it.second.key }
        if (loose.isEmpty()) {
            if (chats.isNotEmpty()) Log.i(AgentLoop.TAG, "reply not offered: ${chats.size} chat notifications, none named in the task")
            return null
        }
        Agent.judgeReply(ctx)
        val started = SystemClock.elapsedRealtime()
        return { hint(ctx, loose, started) }
    }

    // Emulator: Kenji's chat offered for "reply to Priya: Kenji says he's running late" led the model to send it to Kenji in
    // the app, 1 of 10 runs. So the offer names only chats that fit the judge's recipient; with no answer there is no offer.
    private fun hint(ctx: Context, loose: List<Pair<String, NotifReader.Companion.Chat>>, started: Long): String? {
        val t0 = SystemClock.elapsedRealtime()
        val verdict = Agent.replyVerdict(ctx, until = started + OFFER_WAIT_MS)
        val fits = verdict?.to?.takeIf { verdict.send }?.let { r -> loose.filter { forThem(r, it.second) } }.orEmpty()
        val now = SystemClock.elapsedRealtime()
        Log.i(AgentLoop.TAG, "reply judge waited ${now - t0} ms (${now - started} ms since it started): " +
            if (verdict == null) "no answer" else if (!verdict.send) "no send" else "${fits.size} of ${loose.size} chats fit")
        // Two chats that both fit leave the model to pick one; the app shows it which is which.
        if (fits.size != 1) return null
        return fits.joinToString("\n") { (said, c) ->
            "A message notification from ${their(c)} (${c.app}) is showing with a reply box. Only if the task is to message this chat, not someone it " +
                "merely mentions, nor another surname, use `phone reply \"$said\" \"text\"`: it sends through the notification without opening the app. " +
                "If it fails, use the app."
        }
    }

    // A group goes by its whole conversation name, never by someone writing in it; a one-to-one chat by its first name.
    private fun named(task: String, c: NotifReader.Companion.Chat) =
        if (c.group) c.conversation.takeIf { it.isNotBlank() && Names.whole(task, it) }?.take(MAX_TITLE) else Names.named(task, c.title)

    // Which chat the model's NAME points at; loose, since who may get the reply is forThem's call.
    private fun fits(name: String, c: NotifReader.Companion.Chat) =
        if (c.group) c.conversation.isNotBlank() && Names.whole(name, c.conversation) else Names.same(name, c.title)

    // Whether the judge's recipient may get a reply through this chat.
    private fun forThem(r: String, c: NotifReader.Companion.Chat) = !Sends.self(r) && name(c).isNotBlank() && Names.fitsTo(r, name(c), c.group)

    private fun name(c: NotifReader.Companion.Chat) = if (c.group) c.conversation else c.title

    private fun label(c: NotifReader.Companion.Chat) = name(c).take(MAX_TITLE)

    // The chat's name is the sender's own text: quoted, and the run counts as having read someone else's words.
    private fun their(c: NotifReader.Companion.Chat): String {
        Agent.readThirdParty()
        return "\u201c${label(c)}\u201d"
    }

    fun send(ctx: Context, rawTo: String, rawText: String, run: Int): String {
        val to = rawTo.trim().replace(Regex("\\s+"), " ")
        val words = Agent.userWords
        val own = ownSpan(rawText.trim(), words)
        val text = own ?: rawText.trim()
        if (to.isEmpty() || text.isEmpty()) return "error: phone reply needs the chat and the text: phone reply \"Kenji\" \"on my way\""
        if (text.length > MAX_TEXT) return "error: not sent: that text is too long for a notification reply; $IN_APP"
        if (Agent.source != RunSource.USER) return "error: not sent: phone reply works only in a task the user started just now; $IN_APP"
        if (!NotifReader.connected) return "error: not sent: notification access is off for Mitten; $IN_APP"
        val all = NotifReader.chats()
        val matches = all.filter { fits(to, it) }
        if (matches.isEmpty()) return missing(ctx, to, all)
        val verdict = Agent.replyVerdict(ctx) ?: return if (Agent.halted()) STOPPED else "error: not sent: I couldn't check that the user asked to send; $IN_APP"
        if (Agent.replyJudgedOn() != words) return CHANGED
        if (!verdict.send) {
            Log.i("mitten", "refused a notification reply: the user didn't ask to send")
            Agent.heldReply()
            // Oppo, ask-first mode: after this refusal the model sent its own words in the app without asking, 3 of 4 runs.
            val rule = if (Prefs.askFirst(ctx)) ", which in this mode means `phone ask` first for words the user didn't give" else ""
            return "error: not sent: the task doesn't plainly ask to send, so phone reply won't. If the user wants a draft, type it in the app and leave it unsent; " +
                "otherwise send it in the app under the brief's rules for sending$rule"
        }
        val r = verdict.to ?: return "error: not sent: I couldn't tell from the task who to message; $IN_APP"
        if (verdict.self) return "error: not sent: this message is for the user themself, and phone reply only answers other people; $IN_APP"
        // The one check on who it goes to: the person the judge read in the user's words, not the name the model passed.
        val chats = matches.filter { forThem(r, it) }
        if (chats.isEmpty()) return notThem(r, matches.first())
        if (chats.size > 1) return "error: not sent: notifications from ${chats.size} chats fit \"$to\" (" +
            chats.joinToString(", ") { "${their(it)} in ${it.app}" } + "); open the app and use the chat the user means, or ask them which"
        val c = chats.single()
        val sms = c.pkg == smsApp(ctx)
        if (TestRecipients.on(ctx)) TestRecipients.chatRefusal(ctx, c.pkg, sms, c.title, c.numbers)?.let { return it }
        val key = Gate.sendKey(c.pkg, name(c), text)
        if (Agent.sentBefore(key)) return "error: not sent: you already sent \u201c${text.take(60)}\u201d to ${their(c)} in this task, and sending it again would text them twice"
        // The app never opens on this route, so the model can't see the earlier send in the chat; the hold is the only brake.
        Agent.repeatAgo(key)?.let { ago ->
            val again = Agent.resendAsked(key)
            if (Agent.halted()) return STOPPED
            if (!again) {
                Agent.heldRepeat()
                Log.i("mitten", "held back a notification reply that repeats one from an earlier task ${ago / 1000} s ago")
                if (!Agent.watched) return "error: not sent: \u201c${text.take(60)}\u201d already went to ${their(c)} ${Gate.ago(ago)}, in an earlier task, " +
                    "and sending it again would text them twice. Don't send it; say in your answer that it went earlier"
                val a = Agent.ask(ctx, "you sent ${label(c)} \u201c$text\u201d in ${c.app} ${Gate.ago(ago)}. send it again?", 180, run, kind = "send")
                if (Agent.halted()) return STOPPED
                if (a != "approved") return "${AgentLoop.DECLINE} sending it again ($a)"
                Agent.approveRepeat(key)
                return go(ctx, c, text, key, run, words, wait = false)
            }
        }
        // Settings promise that ask-first mode waits for the user's ok on every message; only the user's own span, as they
        // typed it, needs none: "I'll pay him $500" for "i'll pay him 500", or an added emoji, is Mitten's wording.
        val asked = own == null && Prefs.askFirst(ctx)
        if (asked) {
            val a = Agent.ask(ctx, "Send this to ${label(c)} in ${c.app}?\n\u201c$text\u201d", 180, run, kind = "send")
            if (Agent.halted()) return STOPPED
            if (a != "approved") return "${AgentLoop.DECLINE} sending it ($a)"
        }
        return go(ctx, c, text, key, run, words, wait = !asked)
    }

    // No chat answers to the name the model passed. A chat with the same first name is called someone else only when the
    // judge's recipient doesn't fit it either: "priya ji" may well be Priya Sharma.
    // Emulator: "reply to kenji watanabe" was refused here, then sent to Kenji Tanaka's chat in Messages in 2 of 3 runs.
    private fun missing(ctx: Context, to: String, all: List<NotifReader.Companion.Chat>): String {
        val first = Names.tokens(to).firstOrNull()
        val others = all.filter { !it.group && Names.tokens(it.title).firstOrNull() == first }
        if (others.isNotEmpty()) {
            val who = others.joinToString(" and ") { their(it) }
            val r = Agent.replyVerdict(ctx)?.takeIf { it.send }?.to
            if (r != null && others.none { forThem(r, it) }) return "error: not sent: no notification from $to is showing. $who is someone else, " +
                "so don't message them. Look for $to in the app; if there is no chat with $to, tell the user so"
            if (r != null && !r.equals(to, ignoreCase = true)) return "error: not sent: no notification from $to is showing, and the task reads as addressed to " +
                "\"$r\", which fits $who; if that is who the user means, run phone reply \"$r\" with the same text"
            return "error: not sent: no notification from $to is showing, and $who may be someone else. Look for $to in the app; " +
                "if there is no chat with $to, tell the user so"
        }
        all.firstOrNull { it.group && it.senders.any { s -> Names.same(to, s) } }?.let {
            return "error: not sent: $to's message is in a group chat (${their(it)}), and phone reply answers a group only by its own name; $IN_APP"
        }
        return "error: not sent: no message notification from $to is showing with a reply box; $IN_APP"
    }

    // The judge read the task as being for someone this chat doesn't fit. Its reading of a name ("priya ji", "rahul sir") can
    // be wrong, so this never calls the chat someone else; and it doesn't point the text at anyone, since the task may name two.
    private fun notThem(r: String, c: NotifReader.Companion.Chat): String {
        val name = their(c)
        val sameFirst = !c.group && Names.tokens(r).firstOrNull() == Names.tokens(c.title).firstOrNull()
        if (sameFirst) return "error: not sent: phone reply only answers the person the task is addressed to, and this notification is from $name, " +
            "who may be someone other than \"$r\". Look for them in the app; if there is no such chat, tell the user so"
        return "error: not sent: phone reply only answers the person the task is addressed to. Mitten read the task as addressed to \"$r\", " +
            "and this notification is from $name; message $name only if the task also asks to, in the app"
    }

    private fun go(ctx: Context, c: NotifReader.Companion.Chat, text: String, key: String, run: Int, words: String, wait: Boolean): String {
        val started = SystemClock.elapsedRealtime()
        // After an explicit yes there is nothing left to take back.
        if (wait) {
            Agent.sending(ctx, label(c), text)
            Log.i("mitten", "a notification reply waits ${CANCEL_MS} ms for a stop")
        }
        try {
            while (wait && SystemClock.elapsedRealtime() - started < CANCEL_MS && !Agent.halted()) Thread.sleep(50)
            // Stop takes the same lock, so a tap on "don't send" either lands before this or finds the reply gone.
            val fresh = synchronized(Agent) {
                if (Agent.halted() || !Agent.isRun(run)) return STOPPED
                // Words the user is typing or has just added may change the reply, or call it off.
                if (Agent.typing()) return MittenService.TYPING
                if (Agent.userWords != words) return CHANGED
                val now = NotifReader.chat(c.key) ?: return "error: not sent: the notification from ${their(c)} went away; $IN_APP"
                // The app may have posted another conversation under the same key while the user could still stop it.
                val same = now.group == c.group && if (c.group) now.conversation == c.conversation else now.title == c.title
                if (!same) return "error: not sent: the notification changed while it waited; $IN_APP"
                if (!NotifReader.reply(now, text)) return "error: not sent: ${c.app} didn't take the reply; $IN_APP"
                Agent.noteWrote(text)
                Agent.noteSend(key)
                Agent.sendingOver(ctx)
                now
            }
            Log.i("mitten", "sent a reply through a ${c.app} notification")
            Agent.note("sent to ${label(c)}.")
            val seen = if (shown(c.key, text)) "${fresh.app} shows it in the chat." else "${fresh.app} took it but doesn't show it in the notification yet."
            return "sent to ${their(fresh)} in ${fresh.app} through its notification: “$text”. $seen " +
                "This is the confirmation: don't send it again or open the app to check. Tell the user it's sent."
        } finally {
            Agent.sendingOver(ctx)
        }
    }

    // The app takes the reply in the background, then updates or clears its notification.
    private fun shown(key: String, text: String): Boolean {
        val until = SystemClock.elapsedRealtime() + CONFIRM_MS
        while (SystemClock.elapsedRealtime() < until) {
            val c = NotifReader.chat(key)
            if (c == null && !NotifReader.live(key)) return true
            if (c != null && c.mine.any { it.trim() == text.trim() }) return true
            Thread.sleep(100)
        }
        return false
    }

    // The user's own span the text is, case and a trailing full stop or "!" aside, as they typed it; null when Mitten wrote any
    // of it. The model capitalised the user's first word, or added a full stop, in about a third of device runs.
    // The span starts and ends on word boundaries: "No" inside "afternoon", "I can" inside "I can't" and "नही" inside "नहीं"
    // are not the user's words.
    fun ownSpan(text: String, words: String): String? {
        fun edge(i: Int) = i < 0 || i >= words.length || !(words[i].isLetterOrDigit() || words[i] in "'\u2019" ||
            Character.getType(words[i]).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt() || it == Character.ENCLOSING_MARK.toInt() })
        for (t in listOf(text, text.trimEnd('.', '!'))) {
            if (t.isEmpty()) continue
            var i = words.indexOf(t, ignoreCase = true)
            while (i >= 0) {
                if (edge(i - 1) && edge(i + t.length)) return words.substring(i, i + t.length)
                i = words.indexOf(t, i + 1, ignoreCase = true)
            }
        }
        return null
    }

    private const val CHANGED = "error: not sent: the user added words to the task while it waited; read them, then run phone reply again only if " +
        "it still fits"

    private const val STOPPED = "error: stopped by the user. Stop now and report what you had done."

    private fun smsApp(ctx: Context): String? = runCatching { android.provider.Telephony.Sms.getDefaultSmsPackage(ctx) }.getOrNull()
}
