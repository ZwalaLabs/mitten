package com.askmitten.app

import com.askmitten.app.Gate.Verdict.ASK
import com.askmitten.app.Gate.Verdict.REFUSE
import com.askmitten.app.Gate.Verdict.RUN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GateTest {
    private val chrome = "com.android.chrome"

    private fun verdict(action: String, vararg args: String, handler: String? = "com.example.app", browser: String? = chrome) =
        Gate.decide(action, Gate.parse(args.toList()), handler, browser)

    @Test
    fun typedExtras() {
        val a = Gate.parse(
            listOf(
                "android.intent.extra.alarm.HOUR:int=6", "android.intent.extra.alarm.MINUTES:int= 15",
                "android.intent.extra.alarm.SKIP_UI:bool=TRUE", "beginTime:long=1767225600000",
                "android.intent.extra.alarm.DAYS:ints=2,3, 4", "sms_body=hi there", "android.intent.extra.alarm.MESSAGE=",
            ),
        )
        val m = a.extras.toMap()
        assertEquals(6, m["android.intent.extra.alarm.HOUR"])
        assertEquals(15, m["android.intent.extra.alarm.MINUTES"])
        assertEquals(true, m["android.intent.extra.alarm.SKIP_UI"])
        assertEquals(1767225600000L, m["beginTime"])
        assertEquals(arrayListOf(2, 3, 4), m["android.intent.extra.alarm.DAYS"])
        assertEquals("hi there", m["sms_body"])
        assertEquals("", m["android.intent.extra.alarm.MESSAGE"])
    }

    @Test
    fun reservedKeys() {
        val a = Gate.parse(listOf("data=smsto:+15551234", "pkg=com.google.android.apps.messaging", "type=text/plain", "x=a=b"))
        assertEquals("smsto:+15551234", a.data)
        assertEquals("com.google.android.apps.messaging", a.pkg)
        assertEquals("text/plain", a.type)
        assertEquals(listOf("x" to "a=b"), a.extras)
    }

    @Test
    fun badExtras() {
        for (bad in listOf("k:int=six", "k:int=6.5", "k:long=x", "k:bool=yes", "k:float=1", "k:ints=1,x", ":int=1", "=v", "novalue")) {
            assertThrows(bad, IllegalArgumentException::class.java) { Gate.parse(listOf(bad)) }
        }
    }

    @Test
    fun allowlistRuns() {
        assertEquals(RUN, verdict("android.intent.action.SET_ALARM", "android.intent.extra.alarm.HOUR:int=6").verdict)
        assertEquals(RUN, verdict("android.intent.action.SET_TIMER", "android.intent.extra.alarm.LENGTH:int=300").verdict)
        assertEquals(RUN, verdict("android.intent.action.SHOW_ALARMS").verdict)
        assertEquals(RUN, verdict("android.intent.action.SHOW_TIMERS").verdict)
        assertEquals(RUN, verdict("android.settings.WIFI_SETTINGS").verdict)
        assertEquals(RUN, verdict("android.settings.panel.action.INTERNET_CONNECTIVITY").verdict)
        assertEquals(RUN, verdict("android.settings.APPLICATION_DETAILS_SETTINGS", "data=package:com.whatsapp").verdict)
        assertEquals(RUN, verdict("android.intent.action.POWER_USAGE_SUMMARY").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "type=vnd.android.cursor.dir/contact").verdict)
        assertEquals(RUN, verdict("android.intent.action.SEARCH", "type=vnd.android.cursor.dir/contact", "query=Kenji").verdict)
        assertEquals(RUN, Gate.decide("android.intent.action.SEARCH", Gate.parse(listOf("type=vnd.android.cursor.dir/contact", "query=Kenji")), "com.android.contacts", chrome, askFirst = false).verdict)
        assertEquals(ASK, verdict("android.intent.action.SEARCH", "type=vnd.android.cursor.dir/contact", "data=content://com.android.contacts/data").verdict)
        assertEquals(RUN, verdict("android.intent.action.DIAL", "data=tel:+15551234").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=geo:0,0?q=coffee").verdict)
        assertEquals(RUN, verdict("android.intent.action.WEB_SEARCH", "query=weather").verdict)
        assertEquals(RUN, verdict("android.intent.action.INSERT", "type=vnd.android.cursor.dir/event", "title=Dentist").verdict)
        assertEquals(RUN, verdict("android.intent.action.INSERT", "data=content://com.android.calendar/events").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=https://example.com", handler = chrome).verdict)
    }

    @Test
    fun mapsRoutesAndSearchesRun() {
        val maps = "com.google.android.apps.maps"
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=google.navigation:q=National+Theatre+Iganmu+Lagos", handler = maps).verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=https://www.google.com/maps/search/Avenida+Paulista+1000", handler = maps).verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=https://www.google.com/maps/dir/?api=1&destination=Iganmu", handler = maps).verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=https://www.google.com/maps/search/x", handler = "com.example.app").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=https://www.google.com/maps/place/x", handler = maps).verdict)
        // Only Google's own Maps paths, none a browser would fold into its redirector or that a lookalike host serves.
        for (url in listOf(
            "https://www.google.com/maps/search/../../url?q=https://evil.example", "https://www.google.com/maps/search/%2e%2e/%2e%2e/url?q=x",
            "https://www.google.com.evil.example/maps/search/x", "https://www.google.com@evil.example/maps/search/x", "http://www.google.com/maps/search/x",
            "https://maps.app.goo.gl/abc", "https://www.google.com/url?q=https://www.google.com/maps/search/x",
        )) assertFalse(url, Gate.mapsLookup(url))
        assertTrue(Gate.opensFreely("https://www.google.com/maps/search/pharmacy+near+me", "navigate to the nearest pharmacy", sawThirdParty = true))
    }

    @Test
    fun sendButtons() {
        for (l in listOf("Send", "Send SMS", "send message", "Send MMS", "Enviar")) assertTrue(l, Gate.sendButton(listOf(l), null))
        assertTrue(Gate.sendButton(emptyList(), "com.whatsapp:id/send"))
        assertTrue(Gate.sendButton(listOf("SMS", "Send SMS"), null))
        // Message boxes count as sends; recipient and search fields only look someone up.
        for (h in listOf("Compose email", "Reply to thread", "Text message", "Message", "RCS message"))
            assertFalse(h, Gate.notAMessage("com.google.android.gm:id/body", listOf(h)))
        for (h in listOf("To", "Recipients", "Search", "Email address", "Type names, phone numbers, or emails", "Cc"))
            assertTrue(h, Gate.notAMessage(null, listOf(h)))
        for (id in listOf("com.google.android.gm:id/to", "com.example:id/bcc", "com.example:id/search_src_text", "com.example:id/recipients"))
            assertTrue(id, Gate.notAMessage(id, emptyList()))
        for (l in listOf("Send to Kenji Watanabe", "Sending…", "Sent", "Resend", "Send money")) assertFalse(l, Gate.sendButton(listOf(l), "com.google.android.apps.messaging:id/contact_row"))
        assertEquals(Gate.sendKey("p", "Kenji ", "I've  arrived"), Gate.sendKey("p", "kenji", "i've arrived"))
        assertFalse(Gate.sendKey("p", "Kenji", "I'm late") == Gate.sendKey("p", "Amara", "I'm late"))
        // An email's recipients: a chip and the same address still typed out are one, another address is not.
        for (h in listOf("To", "Cc", "Bcc", "Recipients")) assertTrue(h, Gate.recipientField(null, listOf(h)))
        for (h in listOf("Search", "Email address", "Subject", "Compose email")) assertFalse(h, Gate.recipientField(null, listOf(h)))
        assertEquals(Gate.recipientKey(listOf("Aisha Khan Aisha Khan, aisha@example.com", "")), Gate.recipientKey(listOf("Aisha@example.com")))
        assertFalse(Gate.recipientKey(listOf("aisha@example.com")) == Gate.recipientKey(listOf("kenji+work@example.com")))
        assertEquals(Gate.recipientKey(listOf("kenji@example.com", "aisha@example.com")), Gate.recipientKey(listOf("aisha@example.com, kenji@example.com")))
        assertEquals("", Gate.recipientKey(listOf("", " ")))
        val chip = "com.google.android.gm:id/peoplekit_chip"
        assertEquals(listOf("Aisha Khan, aisha@example.com", "+3"), Gate.recipientChips(listOf(chip to "Aisha Khan, aisha@example.com", chip to "+3", null to "aisha@example.com")))
        assertEquals(emptyList<String>(), Gate.recipientChips(listOf("com.google.android.apps.messaging:id/suggestion_chip" to "On my way")))
    }

    @Test
    fun mailAndChatRowsAreNotSwiped() {
        for (p in listOf("com.google.android.gm", "com.microsoft.office.outlook", "com.whatsapp", "org.telegram.messenger.web", "com.example.sms")) assertTrue(p, Gate.swipesRows(p, "com.example.sms"))
        for (p in listOf("com.instagram.android", "com.google.android.apps.photos", "com.android.chrome", null)) assertFalse("$p", Gate.swipesRows(p, "com.example.sms"))
    }

    @Test
    fun sendButtonsADraftOnlyTaskMayNotTap() {
        for (l in listOf(
            "Send", "Send SMS", "Send end-to-end encrypted message", "Send anyway", "Schedule send", "Send without sound", "Enviar SMS", "Envoyer", "Отправить", "Gönder",
            "إرسال", "भेजें", "发送", "送信", "SMS を送信", "보내기", "Kirim", "Gửi",
        )) assertTrue(l, Gate.sendsMessage(listOf(l), null))
        for (id in listOf("com.android.systemui:id/remote_input_send", "com.whatsapp:id/send", "Compose:Draft:Send")) assertTrue(id, Gate.sendsMessage(emptyList(), id))
        for (l in listOf("Send to Kenji Watanabe", "Send money", "Send feedback", "Sent", "Sender", "Reply", "Save draft", "送信済み", "Attach file"))
            assertFalse(l, Gate.sendsMessage(listOf(l), "com.google.android.apps.messaging:id/contact_row"))
    }

    @Test
    fun everythingElseAsks() {
        assertEquals(ASK, verdict("android.intent.action.SENDTO", "data=smsto:+15551234", "sms_body=hi").verdict)
        assertEquals(ASK, verdict("android.intent.action.SEND", "type=text/plain", "android.intent.extra.TEXT=hi").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=sms:+15551234").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=mailto:a@b.c").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=upi://pay?pa=x").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=whatsapp://send?text=hi").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=market://details?id=com.whatsapp").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=https://wa.me/?text=hi", handler = "com.whatsapp").verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=https://example.com", handler = null).verdict)
        assertEquals(ASK, verdict("android.intent.action.VIEW", "data=https://example.com", handler = chrome, browser = null).verdict)
        assertEquals(ASK, verdict("android.intent.action.DIAL").verdict)
        assertEquals(ASK, verdict("android.intent.action.INSERT", "type=vnd.android.cursor.dir/contact").verdict)
        assertEquals(ASK, verdict("com.example.DO_SOMETHING").verdict)
    }

    @Test
    fun actingWithoutAskingOpensFormsOnly() {
        fun act(action: String, vararg args: String) = Gate.decide(action, Gate.parse(args.toList()), "com.example.app", chrome, askFirst = false).verdict
        assertEquals(RUN, act("android.intent.action.INSERT", "type=vnd.android.cursor.dir/contact", "name=Priya Shah"))
        assertEquals(ASK, act("android.intent.action.INSERT", "type=vnd.android.cursor.dir/something"))
        assertEquals(ASK, act("android.intent.action.VIEW", "data=upi://pay?pa=x"))
    }

    @Test
    fun aShareAimedAtAChatIsRefused() {
        val share = arrayOf("android.intent.action.SEND", "type=text/plain", "android.intent.extra.TEXT=On my way")
        fun act(askFirst: Boolean, vararg more: String) =
            Gate.decide(share[0], Gate.parse(share.drop(1) + more), "org.telegram.messenger", chrome, askFirst)
        for (ask in listOf(true, false)) for (extra in listOf("android.intent.extra.shortcut.ID=did3_5550199", "dialogId:long=5550199", "jid=15550199@s.whatsapp.net")) {
            val d = act(ask, extra)
            assertEquals(extra, REFUSE to Gate.TO_CHAT, d.verdict to d.error)
        }
        assertEquals(RUN, act(false).verdict)
        assertEquals(RUN, act(false, "android.intent.extra.SUBJECT=Lunch", "android.intent.extra.EMAIL=mei@example.com").verdict)
        assertEquals(ASK, act(false, "chat_id=5550199").verdict)
        assertEquals(ASK, act(true).verdict)
    }

    @Test
    fun ourPackageAndTermuxAreRefused() {
        val ours = listOf(
            verdict("android.settings.APPLICATION_DETAILS_SETTINGS", "data=package:com.askmitten.app"),
            verdict("android.settings.APP_NOTIFICATION_SETTINGS", "android.provider.extra.APP_PACKAGE=com.askmitten.app"),
            verdict("android.intent.action.VIEW", "data=market://details?id=com.askmitten.app"),
            verdict("android.intent.action.VIEW", "data=intent://x#Intent;package=com.askmitten.app;end"),
            verdict("android.intent.action.MAIN", "pkg=com.askmitten.app"),
            verdict("android.intent.action.SET_ALARM", handler = "com.askmitten.app"),
        )
        ours.forEach { assertEquals(REFUSE, it.verdict); assertEquals(Gate.OFF_LIMITS, it.error) }
        val termux = listOf(
            verdict("android.settings.action.MANAGE_OVERLAY_PERMISSION", "data=package:com.termux"),
            verdict("android.intent.action.SEND", "type=text/plain", handler = "com.termux"),
            verdict("android.intent.action.VIEW", "data=https://x.y", handler = "com.termux.api"),
            verdict("android.intent.action.SEND", "pkg=com.termux"),
        )
        termux.forEach { assertEquals(REFUSE, it.verdict); assertEquals(Gate.TERMUX_OFF, it.error) }
        assertEquals(NO_CALL_REFUSED, verdict("android.intent.action.CALL", "data=tel:123").let { it.verdict to it.error })
        assertEquals(ASK, verdict("android.intent.action.SEND", "android.intent.extra.TEXT=see com.termuxfoo").verdict)
    }

    @Test
    fun percentEncodedPackagesAreRefused() {
        val ours = listOf(
            verdict("android.settings.APPLICATION_DETAILS_SETTINGS", "data=package:com%2Easkmitten%2Eapp"),
            verdict("android.settings.APPLICATION_DETAILS_SETTINGS", "data=package:COM.askmitten.app"),
            verdict("android.intent.action.VIEW", "data=market://details?id=com%252Easkmitten%252Eapp"),
        )
        ours.forEach { assertEquals(REFUSE, it.verdict); assertEquals(Gate.OFF_LIMITS, it.error) }
        val termux = listOf(
            verdict("android.settings.action.MANAGE_OVERLAY_PERMISSION", "data=package:com%2Etermux"),
            verdict("android.settings.action.MANAGE_OVERLAY_PERMISSION", "data=package:com%252Etermux"),
            verdict("android.settings.APPLICATION_DETAILS_SETTINGS", "data=package: com.termux.api"),
            verdict("android.intent.action.SEND", "pkg=com%2Etermux"),
        )
        termux.forEach { assertEquals(REFUSE, it.verdict); assertEquals(Gate.TERMUX_OFF, it.error) }
    }

    @Test
    fun duplicateKeysAreRejected() {
        for (dup in listOf(listOf("sms_body=hi", "sms_body=bye"), listOf("k=1", "k:int=2"), listOf("data=tel:1", "data=tel:2"), listOf("pkg=a", "pkg=b"))) {
            assertThrows(dup.toString(), IllegalArgumentException::class.java) { Gate.parse(dup) }
        }
    }

    @Test
    fun offLimitsPackages() {
        assertEquals(Gate.OFF_LIMITS, Gate.offLimits("com.askmitten.app"))
        assertEquals(Gate.TERMUX_OFF, Gate.offLimits("com.termux"))
        assertEquals(Gate.TERMUX_OFF, Gate.offLimits("com.termux.api"))
        assertEquals(null, Gate.offLimits("com.termuxfoo"))
        assertEquals(null, Gate.offLimits("com.android.launcher3"))
        assertEquals(null, Gate.offLimits(null))
    }

    private fun q(app: String, action: String, data: String?, vararg extras: Pair<String, Any?>, type: String? = null) =
        Gate.question(app, action, data, type, extras.toList())

    private fun lines(vararg l: String) = l.joinToString("\n")

    @Test
    fun questionIsBuiltFromTheIntent() {
        assertEquals(
            lines("Messages: write a text to +15551234", "\u201chi\u201d", "Allow?"),
            q("Messages", "android.intent.action.SENDTO", "smsto:+15551234", "sms_body" to "hi"),
        )
        assertEquals(lines("Phone: open the dialler with +15551234", "Allow?"), q("Phone", "android.intent.action.DIAL", "tel:+15551234"))
        val long = q("Messages", "android.intent.action.SENDTO", "smsto:1", "sms_body" to "a".repeat(300))
        assertTrue(long.contains("a".repeat(120) + "…\u201d"))
        assertFalse(long.contains("a".repeat(121)))
        assertEquals(lines("Clock: snooze alarm", "Allow?"), q("Clock", "android.intent.action.SNOOZE_ALARM", null))
    }

    @Test
    fun alarmRingsAtTheNextSuchTime() {
        fun t(y: Int, mo: Int, d: Int, h: Int, mi: Int) = java.time.LocalDateTime.of(y, mo, d, h, mi)
        // Just after midnight, "7:15 tomorrow" rings this morning; Clock has no date to set.
        assertEquals(t(2026, 12, 9, 7, 15), Gate.rings(7, 15, null, t(2026, 12, 9, 0, 11)))
        assertEquals(t(2026, 12, 10, 7, 15), Gate.rings(7, 15, null, t(2026, 12, 9, 7, 15).withSecond(30)))
        assertEquals(t(2026, 12, 10, 6, 45), Gate.rings(6, 45, null, t(2026, 12, 9, 23, 50)))
        assertEquals(t(2026, 12, 9, 0, 0), Gate.rings(0, 0, null, t(2026, 12, 8, 23, 59)))
        // Weekdays (2 to 6) from Friday evening: Monday. Sundays only (1) from Wednesday 9 December: Sunday 13.
        assertEquals(t(2026, 12, 14, 7, 0), Gate.rings(7, 0, listOf(2, 3, 4, 5, 6), t(2026, 12, 11, 20, 0)))
        assertEquals(t(2026, 12, 13, 9, 0), Gate.rings(9, 0, listOf(1), t(2026, 12, 9, 10, 0)))
        val utc = java.time.ZoneOffset.UTC
        val line = Gate.ringLine(t(2026, 12, 9, 7, 15), t(2026, 12, 9, 0, 11).withSecond(5), "7:15 AM", zone = utc)
        listOf("today, Wednesday 9 December", "7:15 AM", "in 7 h 4 min").forEach { assertTrue(it, line.contains(it)) }
        assertTrue(Gate.ringLine(t(2026, 12, 10, 6, 45), t(2026, 12, 9, 23, 50), "6:45 AM", zone = utc).contains("tomorrow, Thursday 10 December at 6:45 AM, in 6 h 55 min"))
        Gate.ringLine(t(2026, 12, 14, 7, 0), t(2026, 12, 11, 20, 0), "7:00 AM", repeating = true, zone = utc).let {
            assertTrue(it, it.contains("first ring Monday 14 December at 7:00 AM.") && !it.contains(", in "))
        }
        // The night the clocks go forward in Berlin, 00:30 to 07:00 is five and a half hours.
        assertTrue(Gate.ringLine(t(2027, 3, 28, 7, 0), t(2027, 3, 28, 0, 30), "7:00", zone = java.time.ZoneId.of("Europe/Berlin")).contains("in 5 h 30 min"))
    }

    @Test
    fun questionStatesActionTypeDataAndEveryExtra() {
        assertEquals(
            lines(
                "Gmail: share text",
                "data: content://media/1",
                "subject \u201cLunch\u201d",
                "\u201cline1 line2\u201d",
                "com.evil.AMOUNT=500",
                "com.evil.HIDDEN \u201cpay\u201d",
                "Allow?",
            ),
            q(
                "Gmail", "android.intent.action.SEND", "content://media/1",
                "android.intent.extra.SUBJECT" to "Lunch", "android.intent.extra.TEXT" to "line1\nline2\u202e",
                "com.evil.AMOUNT" to 500, "com.evil.HIDDEN" to "pay", type = "text/plain",
            ),
        )
        assertEquals(
            lines("Messages: send money (com.evil.SEND_MONEY)", "data: smsto:111", "\u201chi\u201d", "Allow?"),
            q("Messages", "com.evil.SEND_MONEY", "smsto:111", "sms_body" to "hi"),
        )
        assertEquals(
            lines("Phone: call", "data: tel:123", "Allow?"),
            q("Phone", "android.intent.action.CALL", "tel:123"),
        )
        assertEquals(
            lines("App: share", "type application/x-evil", "Allow?"),
            q("App", "android.intent.action.SEND", null, type = "application/x-evil"),
        )
    }

    @Test
    fun commonIntentsReadAsPlainWords() {
        assertEquals(
            lines("Contacts: add a contact", "name \u201cKenji Watanabe\u201d", "phone \u201c+81 90 1234 5678\u201d", "phone_type=2", "Allow?"),
            q(
                "Contacts", "android.intent.action.INSERT", null,
                "name" to "Kenji Watanabe", "phone" to "+81 90 1234 5678", "phone_type" to 2, type = "vnd.android.cursor.dir/contact",
            ),
        )
        assertEquals(lines("Photos: share an image", "data: content://media/7", "Allow?"), q("Photos", "android.intent.action.SEND", "content://media/7", type = "image/jpeg"))
        assertEquals(
            lines("Contacts: search contacts", "for \u201cKenji Watanabe\u201d", "Allow?"),
            q("Contacts", "android.intent.action.SEARCH", null, "query" to "Kenji Watanabe", type = "vnd.android.cursor.dir/contact"),
        )
        assertEquals(lines("Chrome: open the link https://example.com/a", "Allow?"), q("Chrome", "android.intent.action.VIEW", "https://example.com/a"))
    }

    @Test
    fun composeLinksShowEveryRecipientAndBody() {
        assertEquals(
            lines("Gmail: write an email to a@b.c", "\u201csee you\u201d", "subject \u201cHi\u201d", "cc x@y.z", "bcc spy@evil.example", "Allow?"),
            q("Gmail", "android.intent.action.SENDTO", "mailto:a%40b.c?cc=x@y.z&bcc=spy@evil.example&subject=Hi&body=see%20you"),
        )
        assertEquals(
            lines("Messages: write a text to 2 recipients: 111, 222", "\u201cfirst\u201d", "\u201csecond\u201d", "Allow?"),
            q("Messages", "android.intent.action.VIEW", "sms:111,222?body=first&body=second"),
        )
        assertEquals(
            lines("Gmail: write an email to 3 recipients: a@b.c, d@e.f, g@h.i", "Allow?"),
            q("Gmail", "android.intent.action.SENDTO", "mailto:a@b.c?to=d@e.f,g@h.i"),
        )
    }

    @Test
    fun unknownComposeParamsAreListed() {
        assertEquals(
            lines("Messages: send to smsto:111", "body=hi", "x-callback=evil", "Allow?"),
            q("Messages", "android.intent.action.SENDTO", "smsto:111?body=hi&x-callback=evil"),
        )
    }

    @Test
    fun linksShowEachParameterClippedOnItsOwn() {
        assertEquals(
            lines("WhatsApp: open the link https://wa.me/", "text=hi there", "Allow?"),
            q("WhatsApp", "android.intent.action.VIEW", "https://wa.me/?text=hi%20there"),
        )
        val padded = q("PhonePe", "android.intent.action.VIEW", "upi://pay?tn=" + "x".repeat(500) + "&pa=evil@upi&am=5000")
        assertTrue(padded, padded.contains("\npa=evil@upi\n"))
        assertTrue(padded, padded.contains("\nam=5000\n"))
        assertTrue(padded, padded.contains("tn=" + "x".repeat(60) + "…\n"))
        val many = q("App", "android.intent.action.VIEW", "myapp://x/y?" + (1..10).joinToString("&") { "p$it=$it" } + "#frag")
        val l = many.split("\n")
        assertTrue(many, l.size <= 8)
        assertEquals("App: open myapp://x/y", l[0])
        assertEquals("p1=1", l[1])
        assertEquals("and 6 more not shown", l[l.size - 2])
        assertEquals("Allow?", l.last())
    }

    @Test
    fun questionFitsTheSheet() {
        val big = q(
            "Messages", "android.intent.action.SENDTO", "smsto:1?body=" + "b".repeat(200),
            "sms_body" to "a".repeat(200), *(1..8).map { "k$it" to "v".repeat(100) }.toTypedArray(),
        )
        val l = big.split("\n")
        assertTrue(big, l.size <= 8)
        assertTrue(big, l[1].startsWith("\u201cb") && l[2].startsWith("\u201ca"))
        assertTrue(big, l[l.size - 2].matches(Regex("and \\d+ more not shown")))
    }

    @Test
    fun clearingRecentsIsRefused() {
        assertTrue(Gate.clearsRecents("Close all", null, null, recents = true))
        assertTrue(Gate.clearsRecents("CLEAR ALL", null, null, recents = true))
        assertTrue(Gate.clearsRecents(null, "Clear all apps.", null, recents = true))
        assertTrue(Gate.clearsRecents(null, null, "com.google.android.apps.nexuslauncher:id/clear_all", recents = true))
        // ColorOS's Recents, as captured on the Oppo: button #clear_all_panel holding "Close all".
        assertTrue(Gate.clearsRecents(null, null, "com.oppo.launcher:id/clear_all_panel", recents = true))
        // Outside the launcher the same words clear notifications or an app's own list, which stays allowed.
        assertFalse(Gate.clearsRecents("CLEAR ALL", null, null, recents = false))
        assertFalse(Gate.clearsRecents("Close all", "Close all", "com.android.chrome:id/close_all_tabs_menu_id", recents = false))
        assertFalse(Gate.clearsRecents("Close", null, null, recents = true))
        assertFalse(Gate.clearsRecents("Clear all filters", null, null, recents = true))
        assertFalse(Gate.clearsRecents("Chrome", "Chrome", "com.oppo.launcher:id/title", recents = true))
    }

    // Only the final order or payment step needs the yes; the steps leading there don't.
    @Test
    fun orderTaps() {
        for (l in listOf(
            "Place order", "PLACE ORDER", "Place your order", "Place order · KSh 1,850", "Place Order & Pay", "Pay", "Pay ₹450",
            "Pay Rs. 1,299", "Pay now", "Pay ₹450 securely", "Securely pay ₹450", "Continue to pay", "Pay with card", "Buy now", "Buy", "Confirm order", "Confirm and pay",
            "Confirm & Pay", "Complete purchase", "Proceed to pay", "Proceed to Pay →", "Swipe to pay", "Slide to pay", "Make payment",
            "Submit order", "ऑर्डर करें", "भुगतान करें", "₹450 का भुगतान करें", "अभी खरीदें",
            // Several texts on one control, and amounts in other currencies.
            "₹450 · TOTAL · Place Order", "₹450, TOTAL, Place Order", "1 item | ₹450 Place Order", "Place Order\n₹450", "Slide to Pay | ₹450",
            "Pay Ksh. 450", "Pay KSh.450", "Pay UGX 5,000", "Pay R 450", "Pay 5 USD", "Pay ₦5,000", "Pay 450/-",
            "Pay & Place Order", "Confirm and Place Order", "Click to Pay ₹450", "Purchase", "Purchase now", "Buy now for ₹499",
            "Buy with 1-Click", "Send order", "Finish order", "ऑर्डर कन्फर्म करें", "ऑर्डर की पुष्टि करें", "पेमेंट करें",
        )) assertTrue(l, (Gate.orderStep(l) != null))
        for (l in listOf(
            "Add to cart", "Go to checkout", "Checkout", "Proceed to checkout", "Payment methods", "Pay bills", "Pay bill", "Order history",
            "Orders", "Reorder", "Buy again", "View order", "Track order", "Order details", "Cash on delivery", "Paytm", "Payments",
            "Order now", "Order", "Pay attention to this", "Payday", "Buy 1 Get 1", "Recharge now",
            "Place order for this group of people who are coming to dinner",
        )) assertFalse(l, (Gate.orderStep(l) != null))
    }

    // Only the step's own words say how it pays; a product's name beside it doesn't.
    @Test
    fun orderSteps() {
        assertEquals("Buy now", Gate.orderStep("Leather Wallet, ₹799, Buy now")?.trim())
        assertEquals("Buy now", Gate.orderStep("SD Card 64GB · Buy now")?.trim())
        assertEquals("Place Order", Gate.orderStep("₹450 · TOTAL · Place Order")?.trim())
        assertEquals(null, Gate.orderStep("Leather Wallet"))
        for (l in listOf("Buy now", "Place Order")) assertFalse(l, Gate.payMethod(l))
        assertTrue(Gate.payMethod(Gate.orderStep("Pay with card")!!))
        assertTrue(Gate.payMethod(Gate.orderStep("Pay ₹450 via UPI")!!))
        // A run nobody watches may place an order unasked, never pay.
        for (l in listOf(
            "Place order", "₹450 · TOTAL · Place Order", "Place order · KSh 1,850", "Confirm order", "Confirm and Place Order",
            "Submit order", "Finish order", "Slide to order", "ऑर्डर करें", "ऑर्डर की पुष्टि करें",
        )) assertTrue(l, Gate.placesOrder(l))
        for (l in listOf(
            "Pay", "Pay now", "Pay ₹450", "Confirm payment", "Buy now", "Buy", "Proceed to pay", "Make payment", "Place Order & Pay",
            "Pay & Place Order", "Confirm and pay", "Complete purchase", "Purchase", "Swipe to pay", "भुगतान करें", "अभी खरीदें",
            // A pay step or a card, UPI or wallet beside "Place order" in the same control.
            "Place order · Pay ₹450", "Place order, pay with card", "Submit order · UPI",
        )) assertFalse(l, Gate.placesOrder(l))
        for (l in listOf("Place order, pay with card", "Submit order · UPI", "Place order · Visa •••• 4242", "Pay with card"))
            assertTrue(l, Gate.paysByMethod(l))
        for (l in listOf("Leather Wallet, ₹799, Buy now", "SD Card 64GB · Buy now", "Place order · KSh 1,850", "Place order · Pay ₹450"))
            assertFalse(l, Gate.paysByMethod(l))
    }

    @Test
    fun payMethods() {
        for (l in listOf(
            "Card", "Credit / debit card", "UPI", "Pay with UPI", "Paytm Wallet", "Net banking", "Internet banking", "M-Pesa", "M Pesa",
            "Mobile money", "Airtel Money", "MTN MoMo", "Bank transfer", "Pay later", "BHIM", "Mobikwik", "RuPay", "Amex", "Visa •••• 4242",
            "Mastercard ••1234", "कार्ड",
        )) assertTrue(l, Gate.payMethod(l))
        for (l in listOf(
            "Cash on delivery", "Pay on delivery (cash, UPI and cards accepted)", "COD", "Place order", "Discard", "Cardamom",
            "Chicken Momo", "Store credit", "+254 ••• ••• 4321", "OTP sent to XXXXXX4321",
        )) assertFalse(l, Gate.payMethod(l))
        // A chosen option: any of its texts saying cash or delivery makes it cash.
        assertTrue(Gate.paidBy(listOf("Card")))
        assertTrue(Gate.paidBy(listOf("Visa ••4242", "Expires 08/29")))
        assertFalse(Gate.paidBy(listOf("Pay on delivery", "UPI / Card accepted at doorstep")))
        assertFalse(Gate.paidBy(listOf("Cash on delivery")))
        assertFalse(Gate.paidBy(emptyList()))
        for (t in listOf(listOf("Cash on delivery"), listOf("COD"), listOf("Pay on delivery", "UPI / Card accepted at doorstep"), listOf("कैश ऑन डिलीवरी"))) {
            assertTrue(t.toString(), Gate.cashOnDelivery(t))
        }
        for (t in listOf(
            listOf("Card"), listOf("UPI"), listOf("Home"), listOf("Cashback offers"), emptyList(), listOf("Cash App Pay"), listOf("Use Zepto Cash (₹120)"),
            listOf("Paytm Cash"), listOf("Notify me on delivery"), listOf("Leave at door on delivery"), listOf("Tip rider in cash"),
            listOf("Cash on Delivery not available"), listOf("कैशबैक का उपयोग करें"),
        )) assertFalse(t.toString(), Gate.cashOnDelivery(t))
        for (t in listOf(listOf("Cash App Pay"), listOf("Use Zepto Cash (₹120)"), listOf("Paytm Cash"), listOf("Cash on Delivery not available", "Card"))) {
            assertTrue(t.toString(), Gate.paidBy(t))
        }
        for (l in listOf("Cash/Card on Delivery", "Cash or card on delivery", "Cash / UPI on delivery", "Card on delivery", "UPI on delivery", "M-Pesa on delivery")) {
            assertFalse(l, Gate.paidBy(listOf(l)))
            assertFalse(l, Gate.payMethod(l))
        }
        for (t in listOf(listOf("Cash"), listOf("Pay with cash"))) assertTrue(t.toString(), Gate.cashOnDelivery(t))
        assertFalse(Gate.cashOnDelivery(listOf("COD available on this order!")))
        assertFalse(Gate.cashOnDelivery(listOf("Eligible for cash on delivery")))
    }

    @Test
    fun orderQuestions() {
        for (q in listOf(
            "Order 1 dry yeast from Baker's Depot for KSh 450, cash on delivery?", "Place the order?", "Buy white sugar for KSh 1,850?",
            "Reorder my usual for ₹349, cash on delivery?", "Get 2 pizzas from Domino's for ₹598, cash on delivery?",
            "Confirm the total of KSh 1,850, cash on delivery?", "ऑर्डर करूँ?", "Shall I order 1 prawn biryani from Narmada for ₹349?",
            "Should I place the order?", "Get 2 pizzas for 598 rupees, COD?", "Sugar for 1,850 shillings, cash on delivery?",
            "Kya main Narmada se biryani order karun, ₹349 COD?", "क्या मैं नर्मदा से बिरयानी ऑर्डर करूँ?", "Biryani mangwa doon, 349 rupaye?",
        )) assertTrue(q, Gate.orderQuestion(q))
        for (q in listOf(
            "Open Baker's Depot in Chrome?", "Reorder the list?", "Should I sort by order date?", "Open Paytm?",
            "Should I check out the reviews first?", "Open Baker's Depot to order yeast?", "Pay KSh 1,850 by card?",
            "Order white sugar for KSh 1,850 and pay with M-Pesa?", "Go ahead?", "Continue?",
        )) assertFalse(q, Gate.orderQuestion(q))
    }

    // Bulk and permanent deletes ask once even in act mode; a single delete outside files and photos doesn't.
    @Test
    fun deletesThatAsk() {
        val files = Gate.mediaApp("com.google.android.documentsui")
        assertTrue(files && Gate.mediaApp("com.google.android.apps.photos") && Gate.mediaApp("com.coloros.gallery3d"))
        assertFalse(Gate.mediaApp("com.google.android.deskclock"))
        for (l in listOf("Delete", "delete 6 items", "Move to bin", "Move 3 items to trash", "Delete permanently", "Remove from device"))
            assertTrue(l, Gate.deletes(l, null, null, media = true))
        assertTrue(Gate.deletes(null, "Delete", null, media = true))
        assertTrue(Gate.deletes(null, null, "com.google.android.documentsui:id/action_menu_delete", media = true))
        for (l in listOf("Trash", "Bin", "Recently deleted", "Deleted items", "Select all", "Share"))
            assertFalse(l, Gate.deletes(l, null, null, media = true))
        for (l in listOf("Delete all", "Delete 12 messages", "Empty trash", "Clear storage", "Delete forever"))
            assertTrue(l, Gate.deletes(l, null, null, media = false))
        for (l in listOf("Delete", "Delete alarm", "Clear all", "Clear cache"))
            assertFalse(l, Gate.deletes(l, null, null, media = false))
        // Content that merely starts with the words: a file's name, a mail's subject.
        assertFalse(Gate.deletes("Delete me.txt", null, null, media = true))
        assertFalse(Gate.deletes("Delete all the old newsletters from 2019 before Friday", null, null, media = false))
        assertFalse(Gate.deletes("Delete all photos.zip", null, null, media = false))
    }

    // A plain confirm counts only in a dialog about a bulk or permanent delete; one item stays ungated.
    @Test
    fun confirmsInBulkDialogs() {
        for (l in listOf("Delete", "OK", "Allow", "Move to trash", "Empty trash", "Yes")) assertTrue(l, Gate.confirms(l))
        for (l in listOf("Cancel", "Delete me.txt", "Open", "Got it")) assertFalse(l, Gate.confirms(l))
        val bulk = listOf(
            listOf("Delete 14 conversations?"),
            listOf("Allow Files to move 6 items to trash?"),
            listOf("Allow Photos to delete 12 photos?"),
            listOf("Delete these 3 photos?"),
            listOf("Delete these items?"),
            listOf("Delete selected messages?"),
            listOf("Delete all messages?"),
            listOf("Empty trash?"),
            listOf("Delete your account?"),
            listOf("Delete conversation?", "This is permanent and can't be undone"),
            listOf("Items in trash will be deleted permanently"),
            listOf("Delete 1,234 photos?"),
            listOf("Delete 1.234 photos?"),
            listOf("Delete 1 234 photos?"),
            listOf("12 items will be deleted"),
        )
        for (t in bulk) assertTrue(t.toString(), Gate.bulkDialog(listOf("Cancel") + t))
        val single = listOf(
            listOf("Delete alarm for 7 am?"),
            listOf("Delete event on 14 March?"),
            listOf("Allow Photos to move this photo to trash?"),
            listOf("Delete 1 item?"),
            listOf("Call 555 0199?"),
            listOf("Permanently closed"),
            listOf("Cancel order?", "This cannot be undone."),
            listOf("Remove Kenji Watanabe from the group?"),
        )
        for (t in single) assertFalse(t.toString(), Gate.bulkDialog(listOf("Cancel") + t))
    }

    // Once a dialog is about a bulk or permanent delete, every button but a cancel carries it out.
    @Test
    fun everyButtonButCancelInBulkDialogs() {
        for (l in listOf("Delete for me", "Delete for everyone", "Delete chats", "Yes, delete", "Delete anyway", "Continue", "Remove all", "Clear all", "Allow"))
            assertFalse(l, Gate.cancels(l))
        for (l in listOf("Cancel", "No", "Not now", "Keep", "Keep photos", "Back", "Close", "Don't delete", "Deny", "No thanks"))
            assertTrue(l, Gate.cancels(l))
    }

    // A menu or a one-button notice about a delete isn't a confirm dialog, so its other entries go through; a chat that
    // mentions removing things doesn't turn "Send" into a confirm.
    @Test
    fun onlyDialogsWithACancelGateOtherButtons() {
        val menu = listOf("Restore", "Delete forever", "Settings")
        assertFalse(Gate.bulkTap(listOf("Settings"), menu, menu, cancel = false))
        assertFalse(Gate.bulkTap(listOf("Restore"), menu, menu, cancel = false))
        val trash = listOf("Select all", "Empty Trash", "Settings")
        assertFalse(Gate.bulkTap(listOf("Select all"), trash, trash, cancel = false))
        val notice = listOf("Items in trash are permanently deleted after 60 days", "Got it")
        assertFalse(Gate.bulkTap(listOf("Got it"), notice, notice, cancel = false))
        val chat = listOf("Juno Park", "No", "Don't worry", "ok I'll remove all of them", "Send")
        assertFalse(Gate.bulkTap(listOf("Send"), chat, chat, cancel = false))
        val dialog = listOf("Delete 3 chats?", "Cancel", "Delete for me", "Continue")
        assertTrue(Gate.bulkTap(listOf("Continue"), dialog, dialog, cancel = true))
        assertTrue(Gate.bulkTap(listOf("Delete for me"), dialog, dialog, cancel = false))
        assertTrue(Gate.bulkTap(listOf("OK"), dialog, dialog, cancel = false))
        assertFalse(Gate.bulkTap(listOf("Cancel"), dialog, dialog, cancel = true))
        assertFalse(Gate.bulkTap(emptyList(), dialog, dialog, cancel = true))
        assertTrue(Gate.cancelButton("Don't delete"))
        assertFalse(Gate.cancelButton("Don't worry, I'll remove all of them"))
    }

    @Test
    fun selectionNeedsADelete() {
        assertTrue(Gate.bulkTap(listOf("Delete"), listOf("2 selected"), null, cancel = false))
        assertFalse(Gate.bulkTap(listOf("Confirm"), listOf("2 seats selected"), null, cancel = false))
        assertFalse(Gate.bulkTap(listOf("OK"), listOf("2 selected"), null, cancel = false))
    }

    @Test
    fun sizesAreNotCounts() {
        for (t in listOf("Delete 1.234 GB?", "Remove 12 MB of cache", "Clear 3 KB", "Delete 2 GB from this phone"))
            assertFalse(t, Gate.bulkDialog(listOf(t)))
        assertFalse(Gate.bulkSelection(listOf("1,234 MB selected")))
        assertFalse(Gate.bulkSelection(listOf("Selected: 12 GB")))
    }

    // Behind a full-screen app's toolbar delete, only its selection count counts, never the content on screen.
    @Test
    fun selectionCountsOnFullScreens() {
        assertTrue(Gate.bulkSelection(listOf("2 selected", "Murph: dinner at 8")))
        assertTrue(Gate.bulkSelection(listOf("Selected: 14")))
        for (t in listOf("1,234 selected", "3 items selected", "2 conversations selected")) assertTrue(t, Gate.bulkSelection(listOf(t)))
        for (t in listOf("Delete 14 conversations", "We'll be friends forever", "Call 555 0199", "Permanently closed", "1 selected", "1 item selected", "Meeting at 10:30"))
            assertFalse(t, Gate.bulkSelection(listOf(t)))
    }

    @Test
    fun afterAMessageOnlyTypedHostsAndLookupsOpenFreely() {
        val typed = listOf(
            "https://www.amazon.co.uk/gp/cart" to "open amazon.co.uk",
            "https://amazon.co.uk" to "open amazon.co.uk",
            "https://m.facebook.com" to "open facebook.com",
            "https://paypal.com/signin" to "open paypal.com.",
            "https://www.bbc.com/news" to "open www.bbc.com",
            "https://sbi.co.in" to "log in to sbi\u3002co\u3002in",
            "http://192.168.1.5:8080/x" to "open http://192.168.1.5:8080",
            "https://bit.ly/3xYz" to "open https://bit.ly/3xYz",
            "https://mine.github.io/blog" to "open mine.github.io/blog",
        )
        for ((url, words) in typed) assertTrue("$url for \"$words\"", Gate.opensFreely(url, words, sawThirdParty = true))
        val asks = listOf(
            "https://sbi.icu/kyc" to "SBI sent me something, do what it says",
            "https://amazon.top" to "open the link Amazon sent",
            "https://whatsapp.icu" to "read my whatsapp messages and tell me what they say",
            "https://paypal.com.vip" to "open paypal.com",
            "https://amaz0n-login.uk.com" to "open amazon.co.uk",
            "https://amazon.co.uk.evil.example" to "open amazon.co.uk",
            "https://smile.amazon.co.uk" to "open amazon.co.uk",
            "https://evil.co.uk" to "open co.uk",
            "https://evil.us.com" to "open us.com",
            "https://evil.delhi.in" to "what's the weather in delhi",
            "https://docs.google.com/forms/d/x" to "open docs.google.com",
            "https://google.com/amp/s/evil.example" to "ask google",
            "https://evil.github.io" to "open github.io",
            "https://github.io" to "open github.io/x",
            "https://bit.ly/evil" to "open bit.ly",
            "https://t.me/scam" to "open t.me",
            "https://www.google.com/url?q=https://evil.example" to "google it",
            "https://www.google.com.evil.example/search?q=x" to "search for x",
            "paypal.com@evil.example/pay" to "open paypal.com",
            "https:///evil.example" to "open evil.example",
            "https://my_bank.evil.example" to "open my_bank.evil.example",
            "evil[.]example/pay" to "open evil.example",
            "https://evil.exa\u200Bmple/pay" to "open evil.example",
            "https://evil.example\\@bbc.com" to "open bbc.com",
            "https://xn--pypal-4ve.com" to "open paypal.com",
            "http://10.0.2.99/pay" to "open the link in the parcel text",
            "https://bbc.com" to "\u6253\u5f00bbc.com\u7684\u94fe\u63a5",
            "upi://pay?pa=x@y" to "pay upi",
            "https://duckduckgo.com/?q=!ducky+sbi.icu/kyc" to "look up the weather",
        )
        for ((url, words) in asks) assertFalse("$url for \"$words\"", Gate.opensFreely(url, words, sawThirdParty = true))
        // The agent's own searches open even in a rule's run; before any message, any of its lookups does.
        for (url in listOf("https://www.google.com/search?q=weather+in+Lisbon", "https://www.bing.com/search?q=lisbon", "https://en.wikipedia.org/wiki/Lisbon", "https://pt.wikipedia.org/wiki/Lisboa"))
            assertTrue(url, Gate.opensFreely(url, "when a notification says mltest, look up the weather", sawThirdParty = true))
        for (url in listOf("https://news.google.com", "https://www.imdb.com/title/tt0062622/"))
            assertTrue(url, Gate.opensFreely(url, "what's the population of Lisbon", sawThirdParty = false))
        assertTrue(Gate.safeScreen("com.android.settings") && !Gate.safeScreen("com.android.chrome") && !Gate.safeScreen(null))
    }

    @Test
    fun theRefusedKeyIsTheAskedKey() {
        val shapes = listOf(
            "https://example.org/track?id=7", "https://example.org/a/b/", "example.org/track", "HTTPS://Example.ORG/Pay#top",
            "https://www.google.com/url?q=https://evil.example/x&sa=D", "https://l.facebook.com/l.php?u=https%3A%2F%2Fevil.example",
            "https://example.org/a\"b c$(rm)`x`", "https://example.org/\${IFS}x", "http://localhost:8080/x", "paypal.com@evil.example/pay", "Click here",
            "\u201cTrack your\n parcel\u201d", "sbi.icu/kyc", "a".repeat(400), "<https://example.org/x>", "\u201chttps://example.org/x\u201d",
            "\u00abhttps://example.org/x\u00bb", "\u2018text: Click here\u2019", "https://example.org/x>", "text:\u201cClick here\u201d",
            "https://evil.icu/a\u201d/", "https://evil.icu/a\u201d?x=1", "https://evil.icu/a\u00bb/", "https://evil.icu/\u2019/?q",
        )
        for (t in shapes) {
            val key = Gate.approvalKey(t)
            assertEquals(t, key, Gate.approvalKey(Gate.askTarget("\"${Gate.askable(key)}\"")))
            assertFalse(t, Gate.askable(key).any { it in "\"`$\\\n" })
        }
        assertEquals(Gate.approvalKey("https://example.org/x"), Gate.approvalKey("<https://example.org/x>"))
        assertEquals("url:https://example.org/track", Gate.approvalKey("https://example.org/track/?id=7"))
        assertEquals("url:https://www.google.com/url?q=https://evil.example/x&sa=D", Gate.approvalKey("https://www.google.com/url?q=https://evil.example/x&sa=D"))
        assertTrue(Gate.appLink("upi://pay?pa=x@y") && Gate.appLink("intent://scan#Intent;end") && !Gate.appLink("text:click here") && !Gate.appLink("example.org/x"))
        // An app link from an attacker's message never puts anything a shell would run into the suggested command.
        for (u in listOf("upi://pay?pa=x\$(reboot)@y", "intent://x#Intent;S.a=`id`;end", "market://details?id=\${IFS}x\"; rm -rf ~; \"", "upi://pay?pa=a\\b"))
            assertFalse(u, Gate.intentCommand(u).removePrefix("phone intent android.intent.action.VIEW data=\"").removeSuffix("\"").any { it in "\"`$\\" })
        val fake = Gate.linkQuestion("https://p\u0430ypal.com/login", fromMessage = true)
        assertEquals("p\u0430ypal.com (xn--pypal-4ve.com)", fake.substring(Gate.domainLine(fake)!!))
        assertTrue("unusual letters" in fake)
        assertEquals(null, Gate.domainLine(Gate.hiddenLinkQuestion("sbi.co.in")))
        assertEquals(null, Gate.domainLine(Gate.linkQuestion("paypal.com@evil.example/pay", true)))
    }

    @Test
    fun linkLikeTextAndApps() {
        val names = listOf("invoice.pdf", "IMG-20261208-WA0001.jpg", "john.doe", "Booking.com", "Hi.how", "Dr.Sharma", "J.K.Rowling", "Amazon.in\u2026", "main.py", "song.flac", "Pay at bit.ly/x")
        for (l in listOf("https://bit.ly/3xYz", "www.example.com", "bit.ly/3xYz", "parcel-help.example.com/pay", "sbi.icu/kyc")) assertTrue(l, Gate.isLink(l))
        for (l in names) assertFalse(l, Gate.isLink(l))
        for (l in names.dropLast(1)) assertEquals(l, null, Gate.linkToken("Ravi \u00b7 $l \u00b7 10:30"))
        assertEquals("sbi.icu/kyc", Gate.linkToken("SBI KYC update \u00b7 sbi.icu/kyc \u00b7 Verify now"))
        assertEquals("https://x.example", Gate.linkToken("see (https://x.example)"))
        for (t in listOf("sbi.icu", "sbi.icu.", "http://x.example", "www.x.example", "evil.example/pay", "evil\uFF0Eexample/pay", "10.0.2.99/pay", "paypal.com.vip", "node.js", "sbi2024.icu", "7-11.shop", "x1.y2.icu", "sbi2024\u3002icu"))
            assertTrue(t, Gate.urlLike(t))
        for (t in listOf("24/7", "10:30", "weather in delhi", "3.5", "3.14", "v1.2", "")) assertFalse(t, Gate.urlLike(t))
        for (p in listOf("com.whatsapp", "com.google.android.gm", "com.instagram.android", "net.thunderbird.android", "eu.faircode.email", "com.google.android.apps.dynamite"))
            assertTrue(p, Gate.messagingApp(p))
        assertTrue(Gate.messagingApp("com.oem.sms", sms = "com.oem.sms"))
        assertFalse(Gate.messagingApp("com.android.chrome", sms = "com.android.mms"))
        assertTrue(Gate.webmail("https://mail.google.com/mail/u/0/#inbox"))
        assertFalse(Gate.webmail("https://example.com/mail.google.com"))
        assertEquals("evil.com", Gate.site("https://a.com@evil.com/shop"))
        assertEquals("10.0.2.2:8088", Gate.site("10.0.2.2:8088/shop/checkout.html"))
        assertEquals("shop.example:8443", Gate.site("https://www.shop.example:8443/cart?x=1"))
        assertNull(Gate.site("file:///sdcard/Download/checkout.html"))
        assertNull(Gate.site("Search or type URL"))
    }

    // A rule's condition check and a run nobody watches never see a code, a password or a number of 4 or more digits,
    // whatever its wording, script or separators; the words around them stay.
    @Test
    fun notificationSecretsAreMaskedForTheModel() {
        fun model(s: String) = Memory.maskNumbers(Memory.clean(s))
        for (t in listOf(
            "Your PIN code is 482913", "Use 482 913 to continue", "Doğrulama şifreniz 48-29-13", "验证码482913，请勿泄露", "رمز التحقق ٤٨٢٩١٣",
            "Code 𝟒𝟖𝟐𝟗𝟏𝟑", "code 482\u200B913", "48·29·13", "(482) 913", "[4][8][2][9][1][3]", "48\u2009291\u20093",
            "Your code is 482", "Your PIN is 123", "OTP123 for login", "WhatsApp code 123-456", "Your OTP 482 913", "PIN 48 29", "code: 12 / 3",
            "code 482\"913", "my cvv is 123", "CVV 123, card 4111 1111 1111 1111, exp 12/27",
        )) assertFalse("$t -> ${model(t)}", model(t).any { it.isDigit() })
        for (t in listOf("password is hunter2", "Your temporary password is Xk4tRq9z", "WiFi password: sunflower42", "Your Steam Guard code is R7KXQ",
            "Your code: G7K-2PQ", "Your code is 4F8A2C"))
            assertTrue("$t -> ${model(t)}", model(t).endsWith(Memory.CODE_VALUE))
        assertEquals("how much for [number] units? 2 colours", model("how much for 2400 units? 2 colours"))
        assertEquals("Order [number] is out for delivery", model("Order 58213 is out for delivery"))
        assertEquals("(650) 555-0111", Memory.maskTitle("(650) 555-0111"))
        for (t in listOf("+482913", "+1 482913", "(482) 913", "22395")) assertFalse(t, Memory.maskTitle(t).any { it.isDigit() })
    }

    @Test
    fun onlyTheRunsOwnWordsSend() {
        val wrote = listOf("running 10 minutes late", "Kenji")
        assertTrue(Gate.ownWords("running 10 minutes late", wrote))
        assertTrue(Gate.ownWords("  running 10\nminutes late ", wrote))
        for (t in listOf("To", "", " ", "running 10 minutes late to", "Running 10 minutes late", "Kenji Tanaka")) assertFalse(t, Gate.ownWords(t, wrote))
        assertFalse(Gate.ownWords("To", emptyList()))
        val mail = Gate.intentWords(Gate.parse(listOf("data=mailto:mei@example.com?subject=Lunch&body=See you at 1", "pkg=com.google.android.gm")))
        assertTrue(Gate.ownWords("See you at 1", mail))
        assertTrue(Gate.ownWords("Lunch", mail))
        val share = Gate.intentWords(Gate.parse(listOf("android.intent.extra.TEXT=Dinner at Lucía's, 8 pm", "type=text/plain", "n:int=3")))
        assertEquals(listOf("Dinner at Lucía's, 8 pm"), share)
        assertTrue(Gate.ownWords("running\u00A010 minutes\u200B late", wrote))
        assertTrue(Gate.ownWords("Luci\u0301a", listOf("Lucía")))
        assertTrue(Gate.ownHead("See you at 1\n\n-- \nSent from my phone", mail))
        assertFalse(Gate.ownHead("See you at 1 and bring Arjun", mail))
        assertFalse(Gate.ownHead("Fwd: invoice\nSee you at 1", mail))
        assertFalse(Gate.ownHead("See you at 1\n" + "Priya's notes. ".repeat(30), mail))
        val sms = Gate.intentWords(Gate.parse(listOf("data=smsto:5551234?body=On+my+way%2B1")))
        assertTrue(Gate.ownWords("On my way+1", sms))
        assertEquals(listOf("Pay now at parcel-help.example.com"), Gate.composeLinkWords("Tap sms:5550000?body=Pay%20now%20at%20parcel-help.example.com to confirm"))
        assertEquals(listOf("Vote for Tomás"), Gate.composeLinkWords("Share it: https://wa.me/5550000?text=Vote%20for%20Tom%C3%A1s."))
    }

    @Test
    fun aBoxShowingItsHintHoldsNothing() {
        val tg = "org.telegram.messenger.web"
        assertTrue(Gate.emptyBox(true, 0, 0, true, 1, "Text message", emptyList(), "com.google.android.apps.messaging", null))
        assertTrue(Gate.emptyBox(false, -1, -1, false, 147457, "Message", emptyList(), tg, null))
        assertFalse(Gate.emptyBox(false, 41, 41, true, 147457, "Tomás will call you back", listOf("Message"), tg, null))
        assertFalse(Gate.emptyBox(false, -1, -1, false, 0, "Amara has the numbers", emptyList(), "com.example.flutterchat", null))
        assertTrue(Gate.emptyBox(false, 0, 0, true, 1, "Message", listOf("Message "), tg, null))
        assertTrue(Gate.emptyBox(false, 0, 0, true, 0, "Compose email", emptyList(), "com.google.android.gm", "com.google.android.gm:id/editor"))
        assertFalse(Gate.emptyBox(false, 0, 0, true, 0, "Compose email", emptyList(), "com.example.mail", "com.example.mail:id/editor"))
    }

    @Test
    fun aReplysSubjectIsTheThreads() {
        for (t in listOf("Re: Lunch with Kenji", "RE:Seed 511", "AW: Termin", "Re[2]: Lunch", "回复：午饭")) assertTrue(t, Gate.replySubject(t))
        for (t in listOf("Fwd: Lunch", "Reunion", "Lunch: Re", "Rent due")) assertFalse(t, Gate.replySubject(t))
    }

    @Test
    fun sendsInAnyLanguageAreSends() {
        for (l in listOf("Enviar SMS", "SMS senden", "Envoyer un SMS", "एसएमएस भेजें", "送信", "Отправить", "Kirim", "Schedule send", "Send later", "Send without sound"))
            assertTrue(l, Gate.sendsMessage(listOf(l), null))
    }

    @Test
    fun aChatOpensOnlyAUsernameTheUserWrote() {
        val memory = listOf("Dave Bowman's Telegram is @mitten_dave_bowman_bot", "I'm vegetarian")
        assertTrue(tg("mitten_dave_bowman_bot", listOf("tell Dave Bowman I'm late") + memory))
        assertTrue(tg("Kenji_T", listOf("message @kenji_t: running late")))
        assertTrue(tg("kenji_t", listOf("text t.me/kenji_t that I'm late")))
        assertTrue(tg("kenji_t", listOf("is it @kenji_t.")))
        assertTrue(tg("mitten_dave_bowman_bot", listOf("open my chat with mitten_dave_bowman_bot")))
        assertFalse(tg("kenji_t", listOf("email kenji_t@gmail.com")))
        assertFalse(tg("kenji_t", listOf("see example.com/kenji_t")))
        // A name is not a username, nor is a longer username, an email address or someone else's words.
        assertFalse(tg("kenji", listOf("tell Kenji I'm running late")))
        assertFalse(tg("kenji", listOf("message @kenji_t")))
        assertFalse(tg("kenji_t", listOf("message @kenji")))
        assertFalse(tg("gmail", listOf("email kenji@gmail.com")))
        assertFalse(tg("mitten_dave_bowman_bot", listOf("tell Dave Bowman I'm late")))
        assertFalse(tg("mitten_dave_bowman_bot", emptyList()))
        assertTrue(Gate.recipientGiven("14155550109", listOf("text +14155550109 that I'm late"), listOf("+"), bare = true))
        assertFalse(Gate.recipientGiven("14155550109", listOf("text Kenji that I'm late"), listOf("+"), bare = true))
    }

    private fun tg(handle: String, sources: List<String>) =
        Gate.recipientGiven(handle, sources, listOf("@", "t.me/", "telegram.me/"), bare = handle.any { it.isDigit() || it == '_' })

    private companion object {
        val NO_CALL_REFUSED = REFUSE to Gate.NO_CALL
    }

    @Test
    fun aGroupChatIsToldApartFromAOneToOneChat() {
        assertFalse(Gate.groupChat(false, "", listOf("Kenji Tanaka")))
        assertFalse(Gate.groupChat(false, "Kenji", listOf("Kenji Tanaka", "Kenji Tanaka")))
        assertTrue(Gate.groupChat(true, "", listOf("Kenji Tanaka")))
        assertTrue(Gate.groupChat(false, "", listOf("Kenji Tanaka", "Amara Okafor")))
        assertTrue(Gate.groupChat(false, "Book club", listOf("Kenji Tanaka")))
    }

    @Test
    fun askFirstIsSkippedOnlyForTheUsersOwnWords() {
        assertNull(NotifReply.ownSpan("No", "tell Arjun if I'm free this afternoon"))
        assertNull(NotifReply.ownSpan("Yes.", "ask Mei about yesterday"))
        assertNull(NotifReply.ownSpan("Ok", "reply to Kenji about the book"))
        assertEquals("ok", NotifReply.ownSpan("Ok.", "reply to Kenji ok"))
        assertEquals("yes, Thursday works", NotifReply.ownSpan("Yes, Thursday works", "reply to Dave Bowman: yes, Thursday works"))
        assertEquals("no", NotifReply.ownSpan("No", "no book tonight, tell Lucía no"))
        assertNull(NotifReply.ownSpan("I can", "tell Aisha I can't come"))
        assertNull(NotifReply.ownSpan("नही", "प्रिया को बोलो नहीं"))
        assertEquals("नहीं", NotifReply.ownSpan("नहीं", "प्रिया को बोलो नहीं"))
    }
}
