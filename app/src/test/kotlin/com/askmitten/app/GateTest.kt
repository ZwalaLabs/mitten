package com.askmitten.app

import com.askmitten.app.Gate.Verdict.ASK
import com.askmitten.app.Gate.Verdict.REFUSE
import com.askmitten.app.Gate.Verdict.RUN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    private companion object {
        val NO_CALL_REFUSED = REFUSE to Gate.NO_CALL
    }
}
