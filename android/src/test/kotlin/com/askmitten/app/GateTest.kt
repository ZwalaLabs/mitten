package com.askmitten.app

import com.askmitten.app.Gate.Verdict.REFUSE
import com.askmitten.app.Gate.Verdict.RUN
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GateTest {
    private fun verdict(action: String, vararg args: String, handler: String? = "com.example.app") =
        Gate.decide(action, Gate.parse(args.toList()), handler)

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
        assertEquals(RUN, verdict("android.intent.action.SEARCH", "type=vnd.android.cursor.dir/contact", "data=content://com.android.contacts/data").verdict)
        assertEquals(RUN, verdict("android.intent.action.DIAL", "data=tel:+15551234").verdict)
        assertEquals(RUN, verdict("android.media.action.STILL_IMAGE_CAMERA").verdict)
        assertEquals(RUN, verdict("android.media.action.STILL_IMAGE_CAMERA", "android.intent.extra.TIMER_DURATION_SECONDS:int=3").verdict)
        assertEquals(RUN, verdict("android.media.action.IMAGE_CAPTURE").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=geo:0,0?q=coffee").verdict)
        assertEquals(RUN, verdict("android.intent.action.WEB_SEARCH", "query=weather").verdict)
        assertEquals(RUN, verdict("android.intent.action.INSERT", "type=vnd.android.cursor.dir/event", "title=Dentist").verdict)
        assertEquals(RUN, verdict("android.intent.action.INSERT", "data=content://com.android.calendar/events").verdict)
        // A web link opens wherever Android sends it, even to the app picker.
        for (h in listOf("com.android.chrome", "com.whatsapp", null)) assertEquals("$h", RUN, verdict("android.intent.action.VIEW", "data=https://example.com", handler = h).verdict)
    }

    @Test
    fun mapsRoutesAndSearchesRun() {
        val maps = "com.google.android.apps.maps"
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=google.navigation:q=National+Theatre+Iganmu+Lagos", handler = maps).verdict)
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
    fun sendsInManyWordings() {
        for (l in listOf(
            "Send", "Send SMS", "Send end-to-end encrypted message", "Send anyway", "Schedule send", "Send without sound", "Enviar SMS", "Envoyer", "Отправить", "Gönder",
            "إرسال", "भेजें", "发送", "送信", "SMS を送信", "보내기", "Kirim", "Gửi",
        )) assertTrue(l, Gate.sendsMessage(listOf(l), null))
        for (id in listOf("com.android.systemui:id/remote_input_send", "com.whatsapp:id/send", "Compose:Draft:Send")) assertTrue(id, Gate.sendsMessage(emptyList(), id))
        for (l in listOf("Send to Kenji Watanabe", "Send money", "Send feedback", "Sent", "Sender", "Reply", "Save draft", "送信済み", "Attach file"))
            assertFalse(l, Gate.sendsMessage(listOf(l), "com.google.android.apps.messaging:id/contact_row"))
    }

    @Test
    fun everyOtherIntentRuns() {
        assertEquals(RUN, verdict("android.intent.action.SENDTO", "data=smsto:+15551234", "sms_body=hi").verdict)
        assertEquals(RUN, verdict("android.intent.action.SEND", "type=text/plain", "android.intent.extra.TEXT=hi").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=sms:+15551234").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=mailto:a@b.c").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=whatsapp://send?text=hi").verdict)
        assertEquals(RUN, verdict("android.intent.action.VIEW", "data=market://details?id=com.whatsapp").verdict)
        assertEquals(RUN, verdict("android.intent.action.DIAL").verdict)
        assertEquals(RUN, verdict("android.intent.action.INSERT", "type=vnd.android.cursor.dir/contact").verdict)
        assertEquals(RUN, verdict("com.example.DO_SOMETHING").verdict)
    }

    // A upi: link fills in a payment, and a share aimed at one chat sends with no Send tap and no recipient check.
    @Test
    fun paymentLinksAndSharesAimedAtAChatAreRefused() {
        assertEquals(Gate.PAY_LINK, verdict("android.intent.action.VIEW", "data=upi://pay?pa=x").error)
        assertEquals(Gate.PAY_LINK, verdict("android.intent.action.VIEW", "data=UPI://pay?pa=x").error)
        for (extra in listOf("android.intent.extra.shortcut.ID=did3_5550199", "dialogId:long=5550199", "jid=15550199@s.whatsapp.net"))
            assertEquals(extra, Gate.TO_CHAT, verdict("android.intent.action.SEND", "type=text/plain", "android.intent.extra.TEXT=On my way", extra, handler = "org.telegram.messenger").error)
        assertEquals(RUN, verdict("android.intent.action.SEND", "type=text/plain", "android.intent.extra.TEXT=On my way", handler = "org.telegram.messenger").verdict)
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
        assertEquals(RUN, verdict("android.intent.action.SEND", "android.intent.extra.TEXT=see com.termuxfoo").verdict)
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
    fun privateApps() {
        Gate.privateApps = setOf("com.savannabank.app")
        try {
            assertEquals(Gate.PRIVATE, Gate.offLimits("com.savannabank.app"))
            assertEquals(null, Gate.offLimits("com.savannabank.app.pro"))
            assertEquals(null, Gate.offLimits("com.savannabank"))
            assertEquals(Gate.PRIVATE, Gate.decide("android.intent.action.VIEW", Gate.Args("com.savannabank.app", null, null, emptyList()), null).error)
        } finally {
            Gate.privateApps = emptySet()
        }
        assertEquals(null, Gate.offLimits("com.savannabank.app"))
    }

    @Test
    fun offLimitsPackages() {
        assertEquals(Gate.OFF_LIMITS, Gate.offLimits("com.askmitten.app"))
        assertEquals(Gate.TERMUX_OFF, Gate.offLimits("com.termux"))
        assertEquals(Gate.TERMUX_OFF, Gate.offLimits("com.termux.api"))
        assertEquals(Gate.PERMISSION_OFF, Gate.offLimits("com.google.android.permissioncontroller"))
        assertEquals(Gate.PERMISSION_OFF, Gate.offLimits("com.android.permissioncontroller"))
        assertEquals(null, Gate.offLimits("com.termuxfoo"))
        assertEquals(null, Gate.offLimits("com.android.launcher3"))
        assertEquals(null, Gate.offLimits(null))
    }

    @Test
    fun onlyMittensOwnRowInAShareListIsItsOwn() {
        assertTrue(Gate.ownRow(listOf("Mitten"), "Mitten"))
        assertTrue(Gate.ownRow(listOf("Mitten Dev", " Mitten Dev "), "Mitten Dev"))
        for (other in listOf(emptyList(), listOf("Amara Okafor"), listOf("WhatsApp"), listOf("Mitten Dev"), listOf("Mitten Patel"), listOf("Mitten", "WhatsApp"), listOf("Mitten", "Mitten  Telegram"), listOf("Mitten", "Telegram", "Gmail")))
            assertFalse(other.toString(), Gate.ownRow(other, "Mitten"))
        // Android 15 says so when a row is pinned; a pinned person's row still names their app.
        assertTrue(Gate.ownRow(listOf("Mitten. Pinned", "Mitten"), "Mitten", "Pinned"))
        for (other in listOf(listOf("Mitten Patel. Pinned", "Mitten Patel"), listOf("Mitten  Telegram. Pinned", "Mitten"), listOf("Mitten. Telegram", "Mitten")))
            assertFalse(other.toString(), Gate.ownRow(other, "Mitten", "Pinned"))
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

    // Bulk deletes ask once even in act mode, in any app; a delete for good the user named is the change check's to judge.
    @Test
    fun deletesThatAsk() {
        for (l in listOf("Delete all", "Delete 12 messages", "Erase everything")) assertTrue(l, Gate.bulkDeletes(l))
        for (l in listOf("Delete", "Delete alarm", "Move to bin", "Clear all", "Clear cache", "Trash", "Empty trash", "Clear storage", "Delete forever"))
            assertFalse(l, Gate.bulkDeletes(l))
        // Content that merely starts with the words: a file's name, a mail's subject.
        assertFalse(Gate.bulkDeletes("Delete all the old newsletters from 2019 before Friday"))
        assertFalse(Gate.bulkDeletes("Delete all photos.zip"))
    }

    // Which controls trigger the change check, by their own words or id and never their app; the check, not this, decides.
    @Test
    fun changeCheckTrigger() {
        fun c(vararg l: String) = Gate.mightChange(l.toList(), emptyList())
        for (l in listOf("Delete", "Delete for everyone", "Move to bin", "Move 3 items to trash", "Remove from device", "Remove",
            "Löschen", "Chat löschen", "Supprimer la conversation", "Eliminar", "删除", "Discard", "Clear chat", "Empty trash"))
            assertTrue(l, c(l))
        // Only deletes ask: archiving, marking, cancelling, blocking and leaving go straight through.
        for (l in listOf("Archive", "Archive chat", "Mark as read", "Mark as unread", "Archivar", "Marquer comme non lu", "Cancel timer", "Unsubscribe", "Block",
            "Leave group", "Unarchive", "Archived chats", "Trash", "Bin", "Recently deleted", "Deleted items", "Select all", "Share", "Reply", "Send", "Cancel",
            "Delete me.txt", "Delete last digit", "Backspace", "Clear search"))
            assertFalse(l, c(l))
        fun i(id: String) = Gate.mightChange(emptyList(), listOf(id))
        assertTrue(i("com.google.android.documentsui:id/action_menu_delete"))
        assertFalse(i("com.example.mail:id/archive"))
        // Ids only trigger: a search box's delete key or an Archive folder goes to the check, which answers go for it.
        for (id in listOf("com.example.app:id/context_delete", "com.example.app:id/passkey_delete", "com.example.app:id/api_key_remove", "com.example.app:id/search_delete"))
            assertTrue(id, i(id))
    }

    // A plain confirm counts only in a dialog about a bulk delete; one item, or one delete for good, is the change check's.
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
            listOf("Empty trash?"),
            listOf("Delete your account?"),
            listOf("Delete conversation?", "This is permanent and can't be undone"),
            listOf("Items in trash will be deleted permanently"),
        )
        for (t in single) assertFalse(t.toString(), Gate.bulkDialog(listOf("Cancel") + t))
    }

    // Once a dialog is about a bulk delete, every button but a cancel carries it out.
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
    fun messagingAppsAndSites() {
        assertTrue(Gate.safeScreen("com.android.settings") && !Gate.safeScreen("com.android.chrome") && !Gate.safeScreen(null))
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

    // The answer to "what's the gate code?" holds a code from the calendar; what is kept of it never does, and a password never shows.
    @Test
    fun aCodeAskedForShowsButIsNeverKept() {
        val title = "Move in, wifi password: Kx7-tRqM, card 4111 1111 1111 1111, door code: 7306"
        val hidden = Memory.CODE_HIDDEN
        assertEquals("Move in, wifi password: $hidden, card $hidden, door code: 7306", Memory.maskCodes(title, Memory.codesIn(title, whole = true)))
        assertTrue(Memory.maskCodes(title).endsWith("door code: $hidden"))
        fun open(t: String) = Memory.codesIn(t, whole = true, passwords = false)
        assertEquals(listOf("7306"), open("Router setup, wifi password: 84213377, door code: 7306"))
        assertEquals(listOf("7306"), open("Door code 7306, wifi pass 84213377, cvv 1234"))
        assertEquals(listOf("4821"), open("Gate code 4821, 84213377 is the wifi password"))
        assertEquals(listOf("7306", "9034"), open("door code: 7306, lift code 9034"))
        for (t in listOf("84213377 is the wifi password", "Wifi pw 84213377, gate code to follow", "84213377, gate code later", "Gate code later, clave 84213377", "Gate code on arrival, wifi 84213377"))
            assertEquals(t, emptyList<String>(), open(t))
        assertEquals("Router, wifi password: $hidden, door code: 7306", Memory.maskCodes("Router, wifi password: 84213377, door code: 7306", listOf("7306")))
        for (t in listOf("it's 7306.", "7 3 0 6", "73-06", "code7306", "الرمز ٧٣٠٦", "कोड ७३०६"))
            assertFalse(t, Memory.maskSeen(t, mapOf("7306" to "(hidden)")).any { it.isDigit() })
        assertEquals("Flat 17306, at ११:०० (hidden)", Memory.maskSeen("Flat 17306, at ११:०० ७३०६", mapOf("7306" to "(hidden)")))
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
        val sms = Gate.intentWords(Gate.parse(listOf("data=smsto:5551234?body=On+my+way%2B1")))
        assertTrue(Gate.ownWords("On my way+1", sms))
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
    fun onlyASavedTaskFiringTwiceIsARepeat() {
        val h = 60 * 60_000L
        val now = 100 * h
        fun past(ago: Long, origin: String? = null, firing: String? = null) = Gate.PastSend("k", now - ago, origin, firing)
        fun repeat(p: Gate.PastSend, origin: String? = null, firing: String? = null, rule: Boolean = false, key: String = "k") =
            Gate.repeatOf(listOf(p), key, now, origin, firing, rule) != null
        // A task the user started sends as asked, whatever went before.
        assertFalse(repeat(past(10 * 60_000)))
        assertFalse(repeat(past(h, "schedule:a")))
        // Only the same saved task within half an hour counts: two routines with the same text, or one routine a day later, go.
        assertFalse(repeat(past(10 * 60_000), origin = "schedule:a"))
        assertFalse(repeat(past(10 * 60_000, "schedule:b"), origin = "schedule:a"))
        assertTrue(repeat(past(5 * 60_000, "schedule:a"), origin = "schedule:a"))
        assertFalse(repeat(past(5 * 60_000, "schedule:a"), origin = "schedule:a", key = "other"))
        assertFalse(repeat(past(31 * 60_000, "schedule:a"), origin = "schedule:a"))
        assertFalse(repeat(past(23 * h, "schedule:a"), origin = "schedule:a"))
        // A rule's run is a new firing when its notifications differ, however soon.
        assertFalse(repeat(past(2 * 60_000, "rule:x", "n1"), origin = "rule:x", firing = "n2", rule = true))
        assertTrue(repeat(past(2 * 60_000, "rule:x", "n1"), origin = "rule:x", firing = "n1", rule = true))
        // The same words typed with other case or punctuation are the same send; other words, symbols or another chat aren't.
        fun key(chat: String, text: String) = Gate.repeatKey(Gate.sendKey("sms", chat, text))
        val k = key("Kenji Tanaka", "The basil needs water today.")
        assertEquals(k, key("kenji tanaka", "the basil needs water today"))
        assertNotEquals(k, key("Kenji Tanaka", "the basil needs water tomorrow"))
        assertNotEquals(k, key("Mei Lin", "the basil needs water today"))
        for ((a, b) in listOf("👍" to "🎉", "😂" to "👍", "✅" to "❌", "+1" to "-1", "\$5" to "5€", "?" to "!")) assertNotEquals(key("Kenji", a), key("Kenji", b))
        assertNull(key("", "running late"))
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

    // A miss here lets words someone else wrote, carried from the last task, pick where a message goes.
    @Test
    fun aFollowUpNamingNoOneSendsOnlyWhereItWasAskedFrom() {
        val kenji = "com.google.android.apps.messaging\u0000kenji watanabe"
        assertFalse(Sends.unsure(followUp = true, askedIn = kenji, chat = kenji))
        assertTrue(Sends.unsure(followUp = true, askedIn = kenji, chat = "com.google.android.apps.messaging\u0000mei lin"))
        assertTrue(Sends.unsure(followUp = true, askedIn = kenji, chat = "com.whatsapp\u0000kenji watanabe"))
        assertTrue(Sends.unsure(followUp = true, askedIn = null, chat = kenji))
        assertTrue(Sends.unsure(followUp = true, askedIn = null, chat = null))
        assertFalse(Sends.unsure(followUp = false, askedIn = null, chat = kenji))
        assertEquals("him" to true, Sends.reply("? him").let { it.to to it.vague })
        assertEquals("Mei Lin" to false, Sends.reply("Mei Lin").let { it.to to it.vague })
        assertEquals(null to false, Sends.reply("-").let { it.to to it.vague })
    }
}
