package com.askmitten.app

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NotifReader : NotificationListenerService() {
    companion object {
        private const val KEEP = 50
        private class Seen(val line: String, val sig: String)
        private val recent = LinkedHashMap<String, Seen>()

        @Volatile
        var connected = false

        const val HIDDEN = "(Android hides this text from apps like Mitten because it looks like a one-time code or other sensitive content; " +
            "the notification shade shows it: phone notifications, then phone screen)"
        const val HIDDEN_FOR_RULES = "(hidden by Android)"
        private const val REDACTED_EN = "Sensitive notification content hidden"

        private fun flat(s: String) = s.replace(Regex("\\s+"), " ").trim()

        // Android 15 hands listeners without a system role this placeholder for notifications it judges sensitive, with the app's name as the title.
        fun redacted(title: String, text: String, app: String, placeholder: String?): Boolean =
            (flat(text) == REDACTED_EN || (placeholder != null && flat(text) == flat(placeholder))) && (title.isEmpty() || title == app)

        // A hidden notification's text is the same placeholder every time, so a new code posted under the same key is told apart by its time.
        fun signature(app: String, title: String, text: String, hidden: Boolean, `when`: Long): String =
            if (hidden) "$app|hidden|$`when`" else "$app|$title|${text.take(300)}"

        fun line(time: String, app: String, title: String, text: String, placeholder: String?): String =
            if (redacted(title, text, app, placeholder)) "$time $app | $HIDDEN" else "$time $app | $title | ${text.take(300)}"

        // A routine's run reads notifications nobody is watching it read, so anything that looks like a secret is left out of it.
        fun list(limit: Int, mask: Boolean = false): String = synchronized(recent) {
            if (!connected) return "error: notification access is off for Mitten"
            if (recent.isEmpty()) return "(no notifications yet)"
            recent.values.reversed().take(limit).joinToString("\n") {
                // Android's own hint sends the reader to the shade, which a routine must not open for a code.
                if (!mask) it.line
                else if (it.line.endsWith(HIDDEN) || Memory.leaks(it.line)) it.line.substringBefore(" | ") + " | $MASKED"
                else Memory.hideLinks(it.line)
            }
        }

        private const val MASKED = "(hidden from routines: it looks like a password, code or card number)"
    }

    override fun onListenerConnected() {
        connected = true
        runCatching { activeNotifications }.getOrNull()?.sortedBy { it.postTime }?.forEach { remember(it) }
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        remember(sbn, fire = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        synchronized(recent) { recent.remove(sbn.key) }
    }

    private fun remember(sbn: StatusBarNotification, fire: Boolean = false) {
        val n = sbn.notification
        if (sbn.packageName == packageName || sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty().replace(Regex("\\s+"), " ").trim()
        if (title.isEmpty() && text.isEmpty()) return
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date(sbn.postTime))
        val app = appLabel(sbn.packageName)
        val placeholder = placeholder()
        val hidden = redacted(title, text, app, placeholder)
        val line = line(time, app, title, text, placeholder)
        val sig = signature(app, title, text, hidden, n.`when`.takeIf { it > 0 } ?: sbn.postTime)
        val changed = synchronized(recent) {
            val old = recent.remove(sbn.key)
            recent[sbn.key] = Seen(line, sig)
            while (recent.size > KEEP) recent.remove(recent.keys.first())
            old?.sig != sig
        }
        if (fire && changed) Triggers.check(this, sbn.packageName, app, title, if (hidden) HIDDEN_FOR_RULES else text)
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
