package com.askmitten.app

import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.telephony.PhoneNumberUtils
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// `phone replied`: whether someone wrote after the user's last message, from the phone's own text store by exact time, or
// from the chat notifications Mitten saw, so the agent opens the chat only when this can't tell.
object Replied {
    private const val MINUTE = 60_000L
    // Newest first, so this many rows reach far back before the user's last text in any real thread.
    private const val MAX_ROWS = 5000
    private val MINE = setOf(Telephony.Sms.MESSAGE_TYPE_SENT, Telephony.Sms.MESSAGE_TYPE_OUTBOX, Telephony.Sms.MESSAGE_TYPE_QUEUED)

    // "14:05" as today's minute unless it is more than a minute ahead of now (then yesterday's): the user's clock may already show
    // the next minute. So just before midnight, yesterday's 23:59 reads as today's.
    fun since(hhmm: String, now: Long = System.currentTimeMillis()): Long? {
        val m = Regex("([01]?\\d|2[0-3])[:.]([0-5]\\d)").matchEntire(hhmm.trim()) ?: return null
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, m.groupValues[1].toInt())
            set(Calendar.MINUTE, m.groupValues[2].toInt())
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (c.timeInMillis > now + MINUTE) c.add(Calendar.DAY_OF_MONTH, -1)
        return c.timeInMillis
    }

    private fun at(t: Long, seconds: Boolean): String {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val clock = if (seconds) "HH:mm:ss" else "HH:mm"
        return SimpleDateFormat(if (day.format(Date(t)) == day.format(Date())) clock else "yyyy-MM-dd $clock", Locale.US).format(Date(t))
    }

    // In a run nobody watches, their words get the masking `phone notifs` gives them there.
    private fun quoted(text: String, mask: Boolean) = "\"" + Memory.clean(text).take(300).let { if (mask) Memory.hideLinks(Memory.maskNumbers(it)) else it } + "\""

    // A fast model on the Oppo opened the chat after a yes and read a GIF as the user's own, so yes and no say they are final.
    private const val FINAL = " This is final: answer the user from it, without opening the chat."

    fun cantTell(why: String, chat: String) = "can't tell: $why. Open the chat to read it: $chat"

    private class Row(val type: Int, val date: Long, val body: String, val thread: Long)

    // The user's newest text to the number (at or after --since) and every text from it after that; Messages prints its thread
    // newest first, which made a same-minute tie a guess. A text from them at the very same millisecond is still one.
    fun sms(ctx: Context, name: String, number: String, since: Long?, chat: String, mask: Boolean): String {
        val rows = ArrayList<Row>()
        var tie = false
        val floor = since ?: 0L
        val cols = arrayOf(Telephony.Sms.TYPE, Telephony.Sms.DATE, Telephony.Sms.BODY, Telephony.Sms.ADDRESS, Telephony.Sms.THREAD_ID)
        ctx.contentResolver.query(Telephony.Sms.CONTENT_URI, cols, "${Telephony.Sms.DATE} >= ?", arrayOf("$floor"), "${Telephony.Sms.DATE} DESC")?.use { c ->
            var n = 0
            var mine: Row? = null
            while (n++ < MAX_ROWS && c.moveToNext()) {
                if (mine != null && c.getLong(1) != mine.date) break
                if (!PhoneNumberUtils.compare(ctx, c.getString(3) ?: continue, number)) continue
                val r = Row(c.getInt(0), c.getLong(1), c.getString(2).orEmpty(), c.getLong(4))
                if (r.type != Telephony.Sms.MESSAGE_TYPE_INBOX && r.type !in MINE) continue
                if (mine != null) tie = tie || r.type == Telephony.Sms.MESSAGE_TYPE_INBOX else rows += r
                if (r.type in MINE && mine == null) mine = r
            }
        } ?: return cantTell("the phone's text messages can't be read", chat)
        val mine = rows.lastOrNull()?.takeIf { it.type in MINE }
        val theirs = rows.filter { it.type == Telephony.Sms.MESSAGE_TYPE_INBOX }
        if (mine == null) {
            val after = theirs.filter { since != null && it.date >= since + MINUTE }
            return when {
                after.isNotEmpty() -> yes(name, after, "after ${at(since!!, false)}", true, mask)
                since == null -> cantTell("no text from the user to $name is in the phone's text messages", chat)
                theirs.isNotEmpty() -> cantTell("$name texted at ${at(theirs.first().date, true)}, in the minute of --since, and the user's text isn't in the phone's text messages to compare", chat)
                else -> cantTell("the user's text at ${at(since, false)} isn't in the phone's text messages; it may have gone as a chat (RCS) message", chat)
            }
        }
        if (tie || theirs.any { it.date == mine.date }) return cantTell("$name texted at the same moment as the user's text at ${at(mine.date, true)}", chat)
        // A picture or group message (MMS) after the user's text keeps only whole seconds and sits elsewhere.
        if (mms(ctx, rows.map { it.thread }.toSet(), mine.date) != false) return cantTell("a picture or group message is in the thread after the user's text at ${at(mine.date, true)}", chat)
        return if (theirs.isEmpty()) "no: nothing from $name since the user's text at ${at(mine.date, true)}, by the exact times in the phone's text messages.$FINAL"
        else yes(name, theirs, "after the user's text at ${at(mine.date, true)}", true, mask)
    }

    // Null when the MMS store can't be read, which proves nothing.
    private fun mms(ctx: Context, threads: Set<Long>, from: Long): Boolean? = runCatching {
        ctx.contentResolver.query(
            Uri.parse("content://mms"), arrayOf("_id"), "thread_id IN (${threads.joinToString(",")}) AND date >= ?", arrayOf("${from / 1000}"), null,
        )?.use { it.count > 0 }
    }.getOrNull()

    private fun yes(name: String, theirs: List<Row>, after: String, seconds: Boolean, mask: Boolean): String {
        val first = theirs.minBy { it.date }
        val newest = theirs.maxBy { it.date }
        return "yes: $name wrote at ${at(first.date, seconds)}, $after: ${quoted(first.body, mask)}" +
            (if (theirs.size > 1) "; ${theirs.size} messages in all, the newest at ${at(newest.date, seconds)}: ${quoted(newest.body, mask)}" else "") + "." + FINAL
    }

    // From the notifications Mitten saw: an app posts none for a chat that is muted or open on screen, so a no needs Mitten to
    // have watched since --since, the app to have stayed off screen, and this chat to have notified before (Android shows no app
    // whether a chat is muted now). Without --since only messages still unread count: an app takes its notification down once the
    // chat is opened, and the user writes only there.
    fun notified(ctx: Context, name: String, since: Long?, pkgs: Set<String>, app: String, watched: Long, front: Long, chat: String, mask: Boolean): String {
        if (!NotifReader.connected) return cantTell("Mitten can't read notifications right now", chat)
        val (heard, read) = NotifReader.heard(pkgs)
        if (Names.tokens(name).isEmpty()) return cantTell("\"$name\" has no letters or digits to match a chat by", chat)
        val one = heard.filter { !it.group && (Names.exactly(name, it.chat) || Names.exactly(name, it.sender)) }
        val theirs = one.filter { it.sender.isNotEmpty() }
        if (since == null) {
            // A notification still showing is unread; one swiped away counts only if Mitten watched since and the app stayed closed.
            val unread = theirs.filter { h ->
                h.time > maxOf(read[h.key] ?: 0L, one.filter { it.key == h.key && it.sender.isEmpty() }.maxOfOrNull { it.time } ?: 0L) &&
                    (NotifReader.shows(h.key, h.time) || h.time >= watched && h.time > front)
            }
            return if (unread.isNotEmpty()) yes(name, unread.map { Row(0, it.time, it.text, 0) }, "unread since the user last had the chat open, so after their last message", false, mask)
            else cantTell("no unread $app message from $name; without --since, a reply the user already read can't be told apart", chat)
        }
        val after = theirs.filter { it.time >= since + MINUTE }
        if (after.isNotEmpty()) return yes(name, after.map { Row(0, it.time, it.text, 0) }, "after ${at(since, false)}", false, mask)
        theirs.lastOrNull { it.time >= since }?.let { return cantTell("$name wrote at ${at(it.time, true)}, in the same minute as the user's message", chat) }
        val names = NotifReader.notified(ctx).filter { e -> pkgs.any { e.startsWith("$it|") } }.map { it.substringAfter('|') }
        return when {
            watched >= since -> cantTell("Mitten has seen notifications only since ${at(watched, false)}, after ${at(since, false)}", chat)
            front >= since -> cantTell("$app was open at ${at(front, false)}, after ${at(since, false)}, and it posts no notification for messages that arrive while it's open", chat)
            names.none { Names.exactly(name, it) } -> cantTell("$name's $app chat has never notified on this phone, so it may be muted", chat)
            else -> "no: no $app message from $name since ${at(since, false)}; Mitten has seen every notification since then, $app stayed closed, and this chat notifies.$FINAL"
        }
    }
}
