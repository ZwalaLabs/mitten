package dev.irona.hands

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
        private val recent = LinkedHashMap<String, String>()

        @Volatile
        var connected = false

        fun list(limit: Int): String = synchronized(recent) {
            if (!connected) return "error: notification access is off for Irona Hands"
            if (recent.isEmpty()) return "(no notifications yet)"
            recent.values.reversed().take(limit).joinToString("\n")
        }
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
        val line = "$time $app | $title | ${text.take(300)}"
        val changed = synchronized(recent) {
            val old = recent.remove(sbn.key)
            recent[sbn.key] = line
            while (recent.size > KEEP) recent.remove(recent.keys.first())
            old?.substringAfter(' ') != line.substringAfter(' ')
        }
        if (fire && changed) Triggers.check(this, sbn.packageName, app, title, text)
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }
}
