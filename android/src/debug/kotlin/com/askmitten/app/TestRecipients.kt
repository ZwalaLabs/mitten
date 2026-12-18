package com.askmitten.app

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

// Debug builds only: while files/test-recipients exists (scripts/test-recipients.sh), a send goes only where the screen proves it's to someone listed.
object TestRecipients {
    private val TELEGRAM = setOf("org.telegram.messenger", "org.telegram.messenger.web")
    private val SHARE_SHEETS = setOf("com.android.intentresolver", "android")
    private val ADDRESS = Regex("[^\\s<>,;:\"()]+@[^\\s<>,;:\"()]+")
    private val NUMBER = Regex("[+(\\d][\\d\\s().-]{2,}")
    private const val WHATSAPP_PREFIX = "whatsapp: "

    private const val REFUSED = "error: not done: this is a test run that may only message its test recipients, and the screen doesn't show " +
        "that this goes to one of them. Don't try another way: stop and say which chat or address this was"

    private fun file(ctx: Context) = File(ctx.filesDir, "test-recipients")

    fun on(ctx: Context) = file(ctx).exists()

    // Tapping a person in the share sheet can send at once; a phone maker's own sheet is whatever answers ACTION_CHOOSER.
    fun shareSheet(ctx: Context, pkg: String?) = pkg != null && (pkg in SHARE_SHEETS ||
        pkg == runCatching { ctx.packageManager.resolveActivity(Intent(Intent.ACTION_CHOOSER), 0)?.activityInfo?.packageName }.getOrNull())

    // box: a message box shows. Telegram's START sends without one; an email goes only with Send, after the taps that add its recipients.
    fun chatOpen(pkg: String?, nodes: List<AccessibilityNodeInfo>, box: Boolean) =
        pkg !in Gate.GMAIL && (box || pkg in TELEGRAM && headers(nodes).isNotEmpty())

    fun refusal(ctx: Context, pkg: String? = null, sms: Boolean = false, title: String? = null, nodes: List<AccessibilityNodeInfo> = emptyList()): String? {
        val listed = runCatching { file(ctx).readLines() }.getOrDefault(emptyList())
            .map { it.trim() }.map { number(it) ?: if ('@' in it) it.lowercase() else it }
        val to = when {
            pkg in TELEGRAM -> headers(nodes).filter { it.endsWith(", bot") }
            pkg == Gate.WHATSAPP || pkg == Gate.WHATSAPP_BUSINESS -> whatsAppTitles(nodes).map { "$WHATSAPP_PREFIX$it" }
            sms -> listOfNotNull(title?.let(::number))
            pkg in Gate.GMAIL -> addresses(nodes)
            else -> emptyList()
        }
        if (to.isNotEmpty() && listed.containsAll(to)) return null
        Log.w("mitten", "test recipients: refused in $pkg, " + if (to.isEmpty()) "can't tell who gets it" else "not on the list")
        return REFUSED
    }

    // A reply through a notification: an SMS whose sender's number, or number title, is listed, or a Telegram bot listed by its exact name.
    fun chatRefusal(ctx: Context, pkg: String, sms: Boolean, title: String, numbers: List<String>): String? {
        val listed = runCatching { file(ctx).readLines() }.getOrDefault(emptyList()).map { it.trim() }
        val ok = when {
            sms -> (numbers + title).mapNotNull(::number).any { n -> listed.any { number(it) == n } }
            pkg in TELEGRAM -> "$title, bot" in listed
            else -> false
        }
        if (ok) return null
        Log.w("mitten", "test recipients: refused a notification reply in $pkg")
        return REFUSED
    }

    // A chat's header holds only its title; one title or none, so a screen with two (a forward list) can't pass as a chat.
    // WhatsApp wraps a number in invisible direction marks, which the list file doesn't have.
    private fun whatsAppTitles(nodes: List<AccessibilityNodeInfo>): List<String> =
        nodes.filter { it.isVisibleToUser && it.viewIdResourceName?.endsWith(":id/conversation_contact_name") == true }
            .mapNotNull { n -> n.text?.filterNot { Character.getType(it) == Character.FORMAT.toInt() }?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            .distinct().takeIf { it.size == 1 }.orEmpty()

    private fun number(s: String) = s.takeIf { NUMBER.matches(it) }?.filter { it.isDigit() }

    // Telegram describes its header as "NAME\nSTATUS", with the name again in a child; a person can't set their status to "bot".
    private fun headers(nodes: List<AccessibilityNodeInfo>): List<String> =
        nodes.filter { it.isVisibleToUser && it.contentDescription?.contains('\n') == true && it.refresh() }.mapNotNull { n ->
            val (name, status) = n.contentDescription?.split('\n')?.takeIf { it.size == 2 } ?: return@mapNotNull null
            (0 until n.childCount).mapNotNull { n.getChild(it)?.text?.toString() }
                .firstOrNull { it.isNotEmpty() && (name == it || name.startsWith("$it, ")) }?.let { "$it, $status" }
        }

    // Only Gmail's recipient chips are trusted, each showing an address, until one is read on a phone; text typed in a To, Cc or Bcc box refuses.
    private fun addresses(nodes: List<AccessibilityNodeInfo>): List<String> {
        val (fields, rest) = nodes.partition { it.isEditable }
        val filled = fields.filter { !it.isShowingHintText && !it.text.isNullOrBlank() }
        if (filled.any { MittenService.notAMessage(it) }) return emptyList()
        val chips = rest.filter { it.childCount == 0 && it.viewIdResourceName?.substringAfter(":id/")?.contains("chip") == true && MittenService.words(it).isNotBlank() }
        if (chips.isEmpty() || chips.any { ADDRESS.find(MittenService.words(it)) == null }) return emptyList()
        // A reply's To box has no label to tell it from the message, so an address typed in any box counts as a recipient too.
        return (chips + filled).flatMap { n -> ADDRESS.findAll(MittenService.words(n)).map { it.value.trimEnd('.').lowercase() } }
    }
}
