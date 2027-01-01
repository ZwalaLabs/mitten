package com.askmitten.app

import android.app.Notification
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NotifReader : NotificationListenerService() {
    companion object {
        private const val KEEP = 50
        // Android flagged it sensitive and Mitten read its words from the accessibility event: keyed when it names a code or
        // password anywhere, plain is the line with code-shaped values hidden. masked is the line for runs nobody watches:
        // cleaned, so invisible characters can't split a number, then masked, then cut to length.
        // at is when the notification's news happened, which a silent re-post (Messages re-posts every conversation) keeps.
        private class Seen(val line: String, val sig: String, val masked: String, val keyed: Boolean = false, val plain: String? = null, val at: Long = 0)
        private val recent = LinkedHashMap<String, Seen>()

        @Volatile
        var connected = false

        // When the listener last connected: what was posted and taken down before then was never seen.
        @Volatile
        var since = 0L

        // Calls ringing or going on, any app's, so the answer of a task nobody watched never covers one; this sees silent and internet calls too.
        private val calls = HashMap<String, StatusBarNotification>()

        fun inCall() = synchronized(calls) { calls.isNotEmpty() }

        fun ringingPackages(): List<String> = synchronized(calls) { calls.values.filter { !live(it.notification) }.map { it.packageName } }

        // Apps whose ringing call notification calls itself an ongoing call (first) or anything else (second): an Android 12+
        // call style typed ongoing, with no answer button, against one typed incoming or screening, or untyped as before
        // Android 12, which may be someone calling in.
        fun ringingByKind(): Pair<List<String>, List<String>> = synchronized(calls) {
            calls.values.filter { !live(it.notification) }.partition { outgoing(it.notification) }
                .let { (out, other) -> out.map { it.packageName } to other.map { it.packageName } }
        }

        private fun outgoing(n: Notification): Boolean =
            n.extras.getInt(EXTRA_CALL_TYPE, 0) == CALL_TYPE_ONGOING && !n.extras.containsKey(EXTRA_ANSWER_INTENT)

        // A call someone is on, as opposed to one still ringing.
        fun talking() = synchronized(calls) { calls.values.any { live(it.notification) } }

        // A ringing call's notification opens full screen; an answered one doesn't.
        private fun live(n: Notification): Boolean {
            if (Build.VERSION.SDK_INT >= 34) {
                val type = n.extras.getInt(Notification.EXTRA_CALL_TYPE, 0)
                if (type != 0) return type == Notification.CallStyle.CALL_TYPE_ONGOING
            }
            return n.fullScreenIntent == null
        }

        // The screen of the call going on opens from its notification; the app's own icon may open its call list instead (Google Phone).
        fun showCall(ctx: android.content.Context, apps: Set<String>): Boolean {
            val live = synchronized(calls) { calls.values.filter { live(it.notification) && it.packageName in apps } }
            val opts = if (Build.VERSION.SDK_INT >= 34) android.app.ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
            return live.any { sbn ->
                val pi = sbn.notification.contentIntent ?: return@any false
                runCatching { pi.send(ctx, 0, null, null, null, null, opts) }.isSuccess
            }
        }

        // A call's own notification carries a hang-up button that works whatever is on screen.
        fun hangUp(): Boolean {
            val live = synchronized(calls) { calls.values.filter { live(it.notification) } }
            return live.any { sbn ->
                val a = sbn.notification.actions?.firstOrNull { Gate.endsCall(it.title?.toString(), null) } ?: return@any false
                runCatching { a.actionIntent.send() }.isSuccess
            }
        }

        private fun call(sbn: StatusBarNotification, on: Boolean) = synchronized(calls) {
            // A missed call keeps the category but is neither ongoing nor full-screen, and must not count as a call.
            val n = sbn.notification
            if (on && n.category == Notification.CATEGORY_CALL && (sbn.isOngoing || n.fullScreenIntent != null)) {
                calls[sbn.key] = sbn
                main.removeCallbacks(ended)
                // After a restart of this app mid-call the post time is only the latest update's.
                val at = if (n.`when` > 0) minOf(n.`when`, sbn.postTime) else sbn.postTime
                callAt = if (callOn) minOf(callAt, at) else at
                callOn = true
                // Google's Phone app titles a call it is still placing with its own name.
                words(n).first.takeIf { !Gate.isPrivate(sbn.packageName) && it.isNotEmpty() && it != reader?.appLabel(sbn.packageName) }?.let { callWith += it }
            } else calls.remove(sbn.key)
            settle()
        }

        // When the call going on now, or the last one, began.
        @Volatile
        var callAt = 0L
            private set
        private var callOn = false
        private val callWith = LinkedHashSet<String>()

        // A dialer takes its ringing notification down before it puts up the one of the answered call.
        private const val SETTLE_MS = 1_500L

        private fun settle() {
            if (callOn && calls.isEmpty() && !main.hasCallbacks(ended)) main.postDelayed(ended, SETTLE_MS)
        }

        private val ended = Runnable {
            val ctx = reader?.applicationContext
            val who = synchronized(calls) {
                callOn = false
                callWith.toList().also { callWith.clear() }
            }
            if (ctx != null) Recordings.callEnded(ctx, callAt, System.currentTimeMillis() - SETTLE_MS, who.singleOrNull())
        }

        // Notification.EXTRA_CALL_TYPE, CallStyle.CALL_TYPE_ONGOING and EXTRA_ANSWER_INTENT, by value, as the constants are newer than the Android 10 test build's minSdk.
        private const val EXTRA_CALL_TYPE = "android.callType"
        private const val CALL_TYPE_ONGOING = 2
        private const val EXTRA_ANSWER_INTENT = "android.answerIntent"
        // Notification.EXTRA_IS_GROUP_CONVERSATION, Android 9+.
        private const val EXTRA_IS_GROUP = "android.isGroupConversation"

        const val HIDDEN = "(Android hides this text from apps like Mitten because it looks like a one-time code or other sensitive content; " +
            "the notification shade shows it: phone notifications, then phone screen)"
        const val HIDDEN_FOR_RULES = "(hidden by Android)"
        // A task that didn't ask for a code isn't pointed at the shade to find one.
        private const val UNASKED = "(Android hides this text because it looks like a one-time code or other sensitive content; the user didn't ask for a code, so leave it hidden)"
        private const val REDACTED_EN = "Sensitive notification content hidden"

        private fun flat(s: String) = s.replace(Regex("\\s+"), " ").trim()

        // Android 15 hands listeners without a system role this placeholder for notifications it judges sensitive, with the app's name as the title.
        fun redacted(title: String, text: String, app: String, placeholder: String?): Boolean =
            (flat(text) == REDACTED_EN || (placeholder != null && flat(text) == flat(placeholder))) && (title.isEmpty() || title == app)

        // A hidden notification's text is the same placeholder every time, so a new code posted under the same key is told apart by its time.
        fun signature(app: String, title: String, text: String, hidden: Boolean, `when`: Long): String =
            if (hidden) "$app|hidden|$`when`" else "$app|$title|${text.take(300)}"

        fun line(time: String, app: String, title: String, text: String, placeholder: String?): String =
            if (redacted(title, text, app, placeholder)) "$time $app | $HIDDEN" else "$time $app | ${title.take(300)} | ${text.take(300)}${if (text.length > 300) "… (cut)" else ""}"

        // A run nobody started just now reads notifications nobody is watching it read, so its numbers of 4 or more digits are masked
        // and a line Android hid, or whose recovered words name a code, is left out.
        // reveal: the user's own task asks for a code, so a line Android hid comes whole.
        fun list(limit: Int, mask: Boolean = false, reveal: Boolean = false): String = synchronized(recent) {
            val left = if (Gate.privateApps.isEmpty()) "" else "\n(Apps on the user's own list of apps you stay out of are left out, so never say this is all there is: if they ask about an app that isn't above, " +
                "say it may be on that list, in Mitten's settings under \u201capps i stay out of\u201d, never that it sent nothing.)"
            if (recent.isEmpty()) return "(${if (left.isEmpty()) "the notification shade is empty" else "nothing you may read is in the notification shade"}; dismissed ones are gone)$left"
            val all = recent.size <= limit
            val head = if (all) "Everything ${if (left.isEmpty()) "" else "you may read "}still in the notification shade, newest first; dismissed ones are gone:"
                else "The newest $limit of ${recent.size} notifications in the shade; phone notifs ${recent.size} lists them all:"
            // By when the news happened, not arrival: Messages re-posts every conversation, so arrival order puts an old text first.
            val lines = recent.values.reversed().sortedByDescending { it.at }.take(limit).joinToString("\n") {
                // Android's own hint sends the reader to the shade, which such a run must not open for a code.
                if (!mask) (if (reveal) it.line else it.plain ?: if (it.line.endsWith(HIDDEN)) it.line.removeSuffix(HIDDEN) + UNASKED else it.line)
                else if (it.line.endsWith(HIDDEN) || it.keyed) it.line.substringBefore(" | ") + " | $MASKED"
                else Memory.hideLinks(it.masked)
            }
            // Without this and the brief's word on it, the agent went on to phone replied, the calendar or a chat in 6 of 11 runs.
            // A list the loop will cut in the middle isn't whole.
            val end = if (all && !reveal && lines.length < AgentLoop.MAX_RESULT - 1000) "\n${if (left.isEmpty()) "That is the whole list. " else ""}If the task only asks what came in or was missed, this is final: answer from it now, with no other command, and say in a few words that it covers what is still in the shade${if (left.isEmpty()) "" else ", without the apps on that list"}." else ""
            "$head\n$lines$left$end"
        }

        private const val MASKED = "(hidden in a task the user isn't watching: it looks like a one-time code or password)"

        // Android 15 can give this listener a placeholder for a notification it judges sensitive (on some phones every SMS),
        // while the accessibility event for the same notification carries its words; MittenService passes those here.
        // Both run on the main thread. A placeholder waits this long for its words before it counts as hidden.
        private const val REVEAL_MS = 1500L
        // Words are matched by app and post time, so they are used once and soon, never for a later notification. Only what was in the
        // shade before the listener connected takes older ones.
        private const val SHOWN_MS = 5000L
        private class Shown(val title: String, val text: String, val at: Long)
        private val shown = LinkedHashMap<String, Shown>()
        // Words recovered for a notification, by its key: a silent re-post of it (same key, same time) sends no event of its own.
        private val kept = LinkedHashMap<String, Pair<Long, Shown>>()
        private val waiting = HashMap<String, StatusBarNotification>()
        private val main = Handler(Looper.getMainLooper())
        private var reader: NotifReader? = null

        private fun shownKey(pkg: String, n: Notification) = "$pkg|${n.`when`}"

        fun shown(pkg: String, n: Notification) {
            if (n.`when` <= 0 || Gate.isPrivate(pkg)) return
            val (title, text) = words(n)
            if (text.isEmpty()) return
            val k = shownKey(pkg, n)
            shown[k] = Shown(title, text, SystemClock.elapsedRealtime())
            while (shown.size > 20) shown.remove(shown.keys.first())
            waiting.remove(k)?.let { reader?.remember(it, fire = true) }
        }

        // Title and text, falling back to the conversation title, the newest MessagingStyle message and InboxStyle lines.
        private fun words(n: Notification): Pair<String, String> {
            val e = n.extras
            fun cs(k: String) = e.getCharSequence(k)?.toString()?.let(::flat)?.takeIf { it.isNotEmpty() }
            val title = cs(Notification.EXTRA_TITLE) ?: cs(Notification.EXTRA_CONVERSATION_TITLE).orEmpty()
            @Suppress("DEPRECATION")
            val message = e.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull()?.let { (it as? Bundle)?.getCharSequence("text") }
            val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString(" · ")
            val text = cs(Notification.EXTRA_BIG_TEXT) ?: cs(Notification.EXTRA_TEXT) ?: listOfNotNull(message, lines).map { flat(it.toString()) }.firstOrNull { it.isNotEmpty() }
            return title to text.orEmpty()
        }
        // One message of a conversation (MessagingStyle) notification. sender is "" when the user wrote it; in a group chat it
        // is the person, where the title is the group.
        private class Msg(val text: String, val sender: String, val time: Long)

        private fun messages(n: Notification): List<Msg>? {
            @Suppress("DEPRECATION")
            val all = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES) ?: return null
            return all.mapNotNull { b ->
                val m = b as? Bundle ?: return@mapNotNull null
                @Suppress("DEPRECATION")
                val person = if (Build.VERSION.SDK_INT >= 28) m.getParcelable<android.app.Person>("sender_person")?.name else null
                Msg(flat(m.getCharSequence("text")?.toString().orEmpty()), flat((person ?: m.getCharSequence("sender"))?.toString().orEmpty()), m.getLong("time"))
            }.takeIf { it.isNotEmpty() }
        }

        // A conversation notification showing now that has a reply box. senders are the people in its messages, not the user.
        class Chat(
            val key: String, val pkg: String, val app: String, val title: String, val conversation: String, val senders: List<String>,
            val numbers: List<String>, val group: Boolean, val newest: Long, val mine: List<String>,
            val action: Notification.Action, val input: android.app.RemoteInput,
        )

        // Every live chat notification with a free-text reply action: the reply goes through the app's own action, as the shade's does.
        fun chats(): List<Chat> {
            val r = reader ?: return emptyList()
            val live = runCatching { r.activeNotifications }.getOrNull() ?: return emptyList()
            return live.mapNotNull { sbn -> chat(r, sbn) }
        }

        private fun chat(r: NotifReader, sbn: StatusBarNotification): Chat? {
            val n = sbn.notification
            if (Gate.mitten(sbn.packageName) || Gate.isPrivate(sbn.packageName) || sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return null
            val msgs = messages(n) ?: return null
            val replies = n.actions.orEmpty().filter { a -> a.actionIntent != null && a.remoteInputs?.any { it.allowFreeFormInput } == true }
            val action = replies.firstOrNull { Build.VERSION.SDK_INT >= 28 && it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
                ?: replies.singleOrNull() ?: return null
            val input = action.remoteInputs.first { it.allowFreeFormInput }
            val e = n.extras
            fun cs(k: String) = e.getCharSequence(k)?.toString()?.let(::flat).orEmpty()
            val conversation = cs(Notification.EXTRA_CONVERSATION_TITLE)
            val senders = msgs.map { it.sender }.filter { it.isNotEmpty() }.distinct()
            val group = Gate.groupChat(e.getBoolean(EXTRA_IS_GROUP), conversation, senders)
            @Suppress("DEPRECATION")
            val numbers = if (Build.VERSION.SDK_INT < 28) emptyList() else e.getParcelableArray(Notification.EXTRA_MESSAGES).orEmpty().mapNotNull { b ->
                (b as? Bundle)?.getParcelable<android.app.Person>("sender_person")?.uri?.takeIf { it.startsWith("tel:") }?.removePrefix("tel:")
            }.distinct()
            val newest = msgs.filter { it.sender.isNotEmpty() }.maxOfOrNull { it.time }?.takeIf { it > 0 } ?: n.`when`.takeIf { it > 0 } ?: sbn.postTime
            return Chat(
                sbn.key, sbn.packageName, r.appLabel(sbn.packageName), cs(Notification.EXTRA_TITLE).ifEmpty { conversation }, conversation, senders,
                numbers, group, newest, msgs.filter { it.sender.isEmpty() }.map { it.text }, action, input,
            )
        }

        // The same notification as it shows now, or null once it has gone.
        fun chat(key: String): Chat? {
            val r = reader ?: return null
            val sbn = runCatching { r.activeNotifications }.getOrNull()?.firstOrNull { it.key == key } ?: return null
            return chat(r, sbn)
        }

        // Whether a row of the shade is sure to be another app's than the user's listed ones. Android names the shade itself as the owner of every row, so its
        // words are matched with the live notifications; a row that fits none of them may hold words Android hides from this listener.
        fun open(row: Set<String>): Boolean {
            val (kept, rest) = (runCatching { reader?.activeNotifications }.getOrNull() ?: return false).partition { Gate.isPrivate(it.packageName) }
            fun says(sbn: StatusBarNotification, keys: List<String>) = keys.any { sbn.notification.extras.getCharSequence(it)?.let { s -> flat(s.toString()) } in row }
            fun shows(sbn: StatusBarNotification) = says(sbn, listOf(Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT)) || messages(sbn.notification).orEmpty().any { it.text in row } ||
                sbn.notification.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES).orEmpty().any { flat(it.toString()) in row }
            return kept.isEmpty() || rest.any { says(it, listOf(Notification.EXTRA_TITLE, Notification.EXTRA_CONVERSATION_TITLE)) && shows(it) } && kept.none(::shows)
        }

        fun live(key: String) = reader?.let { r -> runCatching { r.activeNotifications }.getOrNull()?.any { it.key == key } } ?: false

        // Whether the notification showing now still holds this message: an app can post again under the same key without the older ones.
        fun shows(key: String, time: Long): Boolean {
            val sbn = reader?.let { r -> runCatching { r.activeNotifications }.getOrNull()?.firstOrNull { it.key == key } } ?: return false
            val n = sbn.notification
            val at = if (n.`when` > 0) minOf(n.`when`, sbn.postTime) else sbn.postTime
            return messages(n)?.any { (it.time.takeIf { t -> t > 0 } ?: at) == time } ?: (time == at)
        }

        // Fills the reply action's box with text and fires it, as tapping the shade's reply would.
        fun reply(c: Chat, text: String): Boolean {
            val r = reader ?: return false
            val fill = android.content.Intent()
            android.app.RemoteInput.addResultsToIntent(arrayOf(c.input), fill, Bundle().apply { putCharSequence(c.input.resultKey, text) })
            if (Build.VERSION.SDK_INT >= 28) android.app.RemoteInput.setResultsSource(fill, android.app.RemoteInput.SOURCE_FREE_FORM_INPUT)
            return runCatching { c.action.actionIntent.send(r, 0, fill) }.onFailure { android.util.Log.w("mitten", "notification reply failed: ${it.javaClass.simpleName}") }.isSuccess
        }

        // Chat messages seen in notifications, kept after the notification goes, for `phone replied`. sender "" is the user (an
        // inline reply); a message Android hid keeps its time with HIDDEN_FOR_RULES for its words.
        class Heard(val key: String, val pkg: String, val chat: String, val group: Boolean, val sender: String, val text: String, val time: Long)
        private val heard = ArrayList<Heard>()
        // When each notification was last read: tapped, or taken down by its app, as a chat app does once the chat is opened.
        private val read = HashMap<String, Long>()
        private const val HEARD = 300
        // The newest message dropped to keep within HEARD: no answer may rest on the record before it.
        @Volatile
        var gap = 0L
        private const val NOTIFIED = "notified_chats"

        // An app was just made private: all that is held of its notifications goes, but not that a call is on.
        fun forget(ctx: android.content.Context, pkg: String) {
            fun its(key: String) = key.split('|').getOrNull(1) == pkg
            synchronized(recent) { recent.keys.removeAll(::its) }
            listOf(shown, waiting).forEach { m -> m.keys.removeAll { it.startsWith("$pkg|") } }
            listOf(kept, handed).forEach { m -> m.keys.removeAll(::its) }
            synchronized(heard) { heard.removeAll { it.pkg == pkg } }
            synchronized(calls) { if (calls.values.any { it.packageName == pkg }) callWith.clear() }
            ctx.getSharedPreferences("mitten", android.content.Context.MODE_PRIVATE).edit()
                .putStringSet(NOTIFIED, notified(ctx).filterNot { it.startsWith("$pkg|") }.toSet()).apply()
        }

        // An app is no longer private: what it shows now can be read again, and what it said meanwhile is a gap.
        fun recall(pkg: String) {
            gap = System.currentTimeMillis()
            val r = reader ?: return
            runCatching { r.activeNotifications }.getOrNull()?.filter { it.packageName == pkg }?.sortedBy { it.postTime }?.forEach { r.remember(it) }
        }

        fun heard(pkgs: Set<String>): Pair<List<Heard>, Map<String, Long>> = synchronized(heard) { heard.filter { it.pkg in pkgs } to HashMap(read) }

        // Senders whose one-to-one chats have notified on this phone, by app, kept for good: a chat that never has may be muted.
        fun notified(ctx: android.content.Context): Set<String> = ctx.getSharedPreferences("mitten", android.content.Context.MODE_PRIVATE).getStringSet(NOTIFIED, null).orEmpty()

        private fun hear(ctx: android.content.Context, all: List<Heard>) {
            val fresh = synchronized(heard) {
                all.filter { h -> heard.none { it.key == h.key && it.sender == h.sender && it.time == h.time && it.text == h.text } }.also {
                    heard += it
                    while (heard.size > HEARD) gap = maxOf(gap, heard.removeAt(0).time)
                }
            }
            val names = fresh.filter { !it.group && Names.tokens(it.sender).isNotEmpty() }.map { it.pkg + "|" + Names.tokens(it.sender).joinToString(" ") }.toSet()
            val old = notified(ctx)
            if (!old.containsAll(names)) ctx.getSharedPreferences("mitten", android.content.Context.MODE_PRIVATE).edit().putStringSet(NOTIFIED, old + names).apply()
        }

        // The newest message time handed to rules, by notification key; kept past a dismissal, since an app can post the
        // conversation again under the same key with its older messages still in it.
        private val handed = LinkedHashMap<String, Long>()
        private const val FRESH_MS = 2 * 60_000L

        // The messages a rule hasn't seen: a quick second message can fold into the same post as the first, so each counts.
        // A key seen for the first time brings only what was written just before it was posted, not a conversation's history.
        private fun fresh(sbn: StatusBarNotification, msgs: List<Msg>): List<Msg> {
            val last = handed[sbn.key]
            val out = msgs.filter { if (last == null) it.time >= sbn.postTime - FRESH_MS else it.time > last }
            handed.remove(sbn.key)
            handed[sbn.key] = maxOf(last ?: 0, msgs.maxOf { it.time })
            while (handed.size > KEEP * 2) handed.remove(handed.keys.first())
            return out.takeLast(5)
        }
    }

    override fun onListenerConnected() {
        since = System.currentTimeMillis()
        reader = this
        synchronized(calls) { calls.clear() }
        // Nothing told Mitten of those taken down while the listener was off.
        synchronized(recent) { recent.clear() }
        runCatching { activeNotifications }.getOrNull()?.sortedBy { it.postTime }?.forEach { call(it, true); remember(it) }
        // A call can end while Android has the listener disconnected.
        synchronized(calls) { settle() }
        // Last, so nothing reads the list before what is in the shade has been added to it.
        connected = true
        Setup.handBack(this, Checks.Id.READ_NOTIFS)
    }

    override fun onListenerDisconnected() {
        connected = false
        reader = null
        synchronized(calls) { calls.clear() }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != packageName && !sbn.isOngoing) Agent.othersNotified(this)
        call(sbn, true)
        remember(sbn, fire = true)
    }

    // Mitten's own answer opened or cleared by the user has been seen, so it isn't read out later.
    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap, reason: Int) {
        super.onNotificationRemoved(sbn, rankingMap, reason)
        if (sbn.packageName == packageName && reason in setOf(REASON_CLICK, REASON_CANCEL, REASON_CANCEL_ALL)) Agent.forget(this, sbn.id)
        if (reason in setOf(REASON_CLICK, REASON_APP_CANCEL, REASON_APP_CANCEL_ALL)) synchronized(heard) { read[sbn.key] = System.currentTimeMillis() }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        kept.remove(sbn.key)
        call(sbn, false)
        synchronized(recent) { recent.remove(sbn.key) }
    }

    private fun remember(sbn: StatusBarNotification, fire: Boolean = false, late: Boolean = false) {
        val n = sbn.notification
        if (Gate.mitten(sbn.packageName) || Gate.isPrivate(sbn.packageName) || sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        var (title, text) = words(n)
        if (title.isEmpty() && text.isEmpty()) return
        // A future `when` (an event's start) is not news yet, so the post time caps it.
        val at = if (n.`when` > 0) minOf(n.`when`, sbn.postTime) else sbn.postTime
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date(at))
        val app = appLabel(sbn.packageName)
        val placeholder = placeholder()
        val k = shownKey(sbn.packageName, n)
        var recovered = false
        if (redacted(title, text, app, placeholder) && n.`when` > 0) {
            val real = shown.remove(k)?.takeIf { !fire || SystemClock.elapsedRealtime() - it.at < SHOWN_MS }
                ?.also { kept[sbn.key] = n.`when` to it; while (kept.size > KEEP) kept.remove(kept.keys.first()) }
                ?: kept[sbn.key]?.takeIf { it.first == n.`when` }?.second
            if (real != null) {
                title = real.title
                text = real.text
                recovered = true
            } else if (fire && !late) {
                if (waiting.put(k, sbn) == null) main.postDelayed({ waiting.remove(k)?.let { remember(it, fire = true, late = true) } }, REVEAL_MS)
                return
            }
        }
        val hidden = redacted(title, text, app, placeholder)
        // A code Android hid stays out of rule runs whenever its words name one, even if it isn't shaped like one.
        val keyed = recovered && (Memory.keyword(title) || Memory.keyword(text))
        val line = line(time, app, title, text, placeholder)
        val sig = signature(app, title, text, hidden, n.`when`.takeIf { it > 0 } ?: sbn.postTime)
        val changed = synchronized(recent) {
            val old = recent.remove(sbn.key)
            val masked = line(time, app, Memory.maskTitle(Memory.clean(title)), Memory.maskNumbers(Memory.clean(text)), placeholder)
            recent[sbn.key] = if (!recovered) Seen(line, sig, masked, at = at)
            else Seen(line, sig, masked, keyed, line(time, app, if (Memory.phoneShaped(title)) title else Memory.maskCodes(title), Memory.maskCodes(text), placeholder), at)
            while (recent.size > KEEP) recent.remove(recent.keys.first())
            old?.sig != sig
        }
        // Words recovered from the accessibility event, hidden ones and keyed ones come without the conversation's messages,
        // so every message of a notification Android judged sensitive stays behind the same gate as its text.
        val gated = recovered || hidden || keyed
        val all = messages(n)
        val conversation = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.let(::flat).orEmpty()
        val chat = conversation.ifEmpty { title }
        val group = Gate.groupChat(n.extras.getBoolean(EXTRA_IS_GROUP), conversation, all.orEmpty().map { it.sender }.filter { it.isNotEmpty() })
        // Words Android hid stay behind the same gate as in `phone notifs`: codes masked, a keyed line not at all.
        hear(this, if (gated || all == null) listOf(Heard(sbn.key, sbn.packageName, chat, group, title, if (hidden || keyed || recovered && Memory.keyword(Memory.clean(text))) HIDDEN_FOR_RULES else if (recovered) Memory.maskCodes(Memory.clean(text)) else text, at))
            else all.map { Heard(sbn.key, sbn.packageName, chat, group, it.sender, it.text, it.time.takeIf { t -> t > 0 } ?: at) })
        val msgs = if (gated) null else all
        // A gated post still counts as seen, so an unredacted repost of the same conversation can't hand its message to rules.
        val new = all?.let { fresh(sbn, it) }.orEmpty().takeUnless { gated }.orEmpty()
        // A new message can come under the same title and text (an app's fixed summary line), so it counts as a change.
        if (!fire || (!changed && new.isEmpty())) return
        // The user's own messages (sender "") are left out, so a rule's reply in the chat doesn't count as a new match.
        if (new.isNotEmpty()) new.filter { it.sender.isNotEmpty() }.forEach { Rules.check(this, sbn.packageName, app, title, it.text, it.sender) }
        else Rules.check(this, sbn.packageName, app, title, if (hidden || keyed) HIDDEN_FOR_RULES else text, msgs?.last()?.sender)
    }

    // Read on every notification, so a language change is picked up.
    private fun placeholder(): String? {
        val r = android.content.res.Resources.getSystem()
        return r.getIdentifier("redacted_notification_message", "string", "android").takeIf { it != 0 }?.let { runCatching { r.getString(it) }.getOrNull() }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }
}
