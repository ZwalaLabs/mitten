package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
