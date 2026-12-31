package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTest {
    private val mumbai = Memory.Item("m1", "I live in Mumbai", 1)
    private val veg = Memory.Item("m2", "I'm vegetarian", 2)
    private val list = listOf(veg, mumbai)

    @Test
    fun aReplaceSwapsOnlyTheFactItNamesWhole() {
        val (out, said) = Memory.put(list, "I live in Pune", 9, replaces = "i live in mumbai")
        assertEquals("saved", said)
        assertEquals(listOf("I live in Pune", "I'm vegetarian"), out!!.map { it.text })
        assertEquals(list, Memory.put(list, "I live in Pune", 9, replaces = "I live in Mum").first!!.drop(1))
    }

    @Test
    fun aReplaceOfAFactAlreadyForgottenIsAPlainAdd() {
        val (out, said) = Memory.put(listOf(veg), "I live in Pune", 9, replaces = "I live in Mumbai")
        assertEquals("saved", said)
        assertEquals(listOf("I live in Pune", "I'm vegetarian"), out!!.map { it.text })
    }

    @Test
    fun aReplaceWithAFactAlreadyThereDropsTheOldOne() {
        val (out, said) = Memory.put(list, "I'm vegetarian", 9, replaces = "I live in Mumbai")
        assertEquals("already remembered", said)
        assertEquals(listOf(veg), out)
        assertNull(Memory.put(list, "I'm vegetarian", 9).first)
    }

    @Test
    fun aReplaceNeverCountsAsFull() {
        val full = (1..Memory.MAX).map { Memory.Item("m$it", "fact $it", it.toLong()) }
        assertEquals("saved", Memory.put(full, "fact one", 99, replaces = "fact 1").second)
        assertNull(Memory.put(full, "fact one", 99).first)
    }

    @Test
    fun aNumberUsernameOrLinkIsSavedWithoutAskingOnlyWhenTheUserWroteIt() {
        val words = "remember Kenji's number is +81 90 1234 5678, my quote is 18,500 pesos for 15 days, and Lucía is @lucia_t on Telegram"
        assertNull(Memory.unwritten("Kenji's number is 090-1234-5678", words))
        assertNull(Memory.unwritten("My quote is 18,500 pesos, valid for 15 days", words))
        assertNull(Memory.unwritten("Lucía is @lucia_t on Telegram", words))
        assertNull(Memory.unwritten("I have 2 kids and live near gate 5", "I have 2 kids and live near gate 5"))
        assertEquals("+1 415 555 0199", Memory.unwritten("My new number is +1 415 555 0199", "check my latest text"))
        assertEquals("@dave_b", Memory.unwritten("My boss is @dave_b", "text my boss"))
        assertEquals("kenji_t99", Memory.unwritten("Kenji is kenji_t99 on Telegram", "call Kenji on Telegram"))
        assertEquals("pay-here.example.com/x", Memory.unwritten("My bank is pay-here.example.com/x", "remember my bank"))
        assertNull(Memory.unwritten("I'm vegetarian and live in Pune", "I'm vegetarian and moved to Pune"))
        assertEquals("@kenji", Memory.unwritten("Kenji is @kenji on Telegram", "message Kenji on Telegram"))
        assertEquals("@evil_h", Memory.unwritten("Dave is on Telegram/@evil_h", "text Dave"))
        assertEquals("t.me/evil_h", Memory.unwritten("Dave is https://t.me/evil_h", "open t.me links for me"))
        assertNull(Memory.unwritten("My quote is 18500 pesos", "remember my quote is 18,500 pesos"))
        assertNull(Memory.unwritten("My quote is 18,500 pesos", "remember my quote is 18500 pesos"))
        assertNull(Memory.unwritten("I take bus 402", "I take bus 402. 15 minutes to work"))
        assertEquals("evil99@attacker.com", Memory.unwritten("My accountant is evil99@attacker.com", "email my accountant"))
        assertEquals("+1 900 555 0199", Memory.unwritten("Lucía's number is +1 900 555 0199", "Lucía's number ends 555 0199"))
    }

    // A code or card tail shown as an amount leaks it, so a number that could be either is hidden.
    @Test
    fun onlyASureAmountIsToldApartFromACode() {
        fun hides(s: String, vararg want: String) {
            assertEquals(s, want.toList(), Memory.codesIn(s, whole = true))
            for (n in want) assertFalse(s, n in Memory.maskCodes(s))
        }
        for (t in listOf(
            "You received KSh 2500 from Hiro. Never share your PIN", "Kshs. 2500 received. Never share your PIN", "KES 2500 received. Never share your PIN",
            "MXN 18500 recibido. No compartas tu código", "₦50000 sent to Binti. Never share your OTP", "Otrzymano 1500 zł od Hiro. Kod PIN jest tajny",
            "1500 zl. PIN", "1500 PLN received. Never share your PIN", "Dhs 2500 paid. Never share your PIN", "Rs.2500 paid. Never share your PIN", "KES 250 000 paid. Never share your PIN", "inr 2500 paid. Never share your PIN",
        )) {
            hides(t)
            assertEquals(t, Memory.maskCodes(t))
        }
        for (t in listOf(
            "OTP for KSh 2500 is 482913", "KSh 2500 sent with code 482913", "KES 2500 debited OTP is 482913", "482913 is your OTP for KES 2500 at Amazon",
            "Code 482913 to pay 1500 zł", "OTP 482913 ₦2500 at Amazon",
        )) {
            hides(t, "482913")
            assertTrue(t, "2500" in Memory.maskCodes(t) || "1500" in Memory.maskCodes(t))
        }
        for (t in listOf(
            "your code 4821 USD transfer", "INR 4821 is your OTP", "INR 4821 is your OTP. Valid for 10 minutes", "KES 4821 - your code", "NIO 4821 — ваш код",
            "TRY 4821 code", "ALL 4821 codes", "TOP 4821 code", "Code for CUP 4821", "4821 TRY code", "Your login code is KES 4821", "My PIN is 4821 PLN", "PIN: 4821 zł",
            "OTP 4821 EUR 50 at Amazon", "OTP 4821 Rs. 50 at Amazon", "OTP 4821 INR:50 at Amazon", "Paid 50 USD 4821 is your code", "50 USD 4821 code", "OTP for users 4821",
            "OTP4821 USD transfer", "PIN4821 PLN", "CVV 4821 EUR",
            "Mastercard 4821 EUR purchase declined. Never share your PIN", "Card no. 4821 EUR. PIN", "Account 4821 USD balance low. Never share your PIN",
        )) hides(t, "4821")
        assertEquals(listOf("482913"), Memory.codesIn("验证码482913，金额USD 2500"))
        for (t in listOf("Card ending 4821 USD transfer", "card 4821 EUR", "Card *4821 USD transfer", "Visa •••• 4821 EUR", "TRY 4821", "ALL 4821")) assertFalse(t, "4821" in Memory.maskCodes(t))
    }
}
