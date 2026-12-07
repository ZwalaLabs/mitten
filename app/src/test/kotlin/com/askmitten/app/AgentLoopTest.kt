package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {
    @Test
    fun everyNoAndTimeoutCounts() {
        val no = listOf(
            "/ask" to "denied",
            "/ask" to "no answer within 180 seconds",
            "/ask" to "the question was cancelled",
            "/intent" to "${AgentLoop.DECLINE} opening it (denied)",
            "/link" to "${AgentLoop.DECLINE} opening it (no answer within 180 seconds)",
            "/once" to "${AgentLoop.DECLINE} this one-time task (denied)",
            "/every" to "${AgentLoop.DECLINE} this routine (no answer within 180 seconds)",
            "/when" to "${AgentLoop.DECLINE} this rule (denied)",
            "/cancel" to "${AgentLoop.DECLINE} deleting it (the question was cancelled)",
        )
        no.forEach { (path, out) -> assertTrue("$path $out", AgentLoop.notApproved(path, out)) }
        val yes = listOf(
            "/ask" to "approved",
            "/ask" to "error: use phone ask call \"NAME\" or phone ask join \"MEETING\"",
            "/screen" to "app: com.android.chrome | screen 1080x2400\n[1] text \"denied\"",
            "/intent" to "opened Contacts",
            "/once" to "saved: today at 5:00 pm: tell me to stretch",
        )
        yes.forEach { (path, out) -> assertFalse("$path $out", AgentLoop.notApproved(path, out)) }
    }

    @Test
    fun onlyATimeoutReadsAsUnanswered() {
        assertTrue(AgentLoop.unanswered("no answer within 180 seconds"))
        assertTrue(AgentLoop.unanswered("${AgentLoop.DECLINE} opening it (no answer within 180 seconds)"))
        assertTrue(AgentLoop.unanswered("the question was cancelled"))
        assertFalse(AgentLoop.unanswered("denied"))
        assertFalse(AgentLoop.unanswered("${AgentLoop.DECLINE} this rule (denied)"))
    }

    @Test
    fun anyActionAfterANoStopsTheRun() {
        val stops = listOf(
            "phone do 'open Contacts' 'tap \"Create contact\"'",
            "phone tap \"Save\"",
            "phone type 3 \"Mei Lin\"",
            "phone intent android.intent.action.INSERT type=vnd.android.cursor.dir/contact name=Mei",
            "phone link https://wa.me/",
            "phone once \"18:00\" \"tell me to stretch\"",
            "phone when any \"mango\" \"tell me\"",
            "phone cancel s1",
            "phone ask \"Shall I try again?\"",
            "phone remember \"I like mango\"",
        )
        stops.forEach { assertTrue(it, AgentLoop.stopsAfterNo(PhoneCommand.parse(it))) }
        listOf("phone screen", "phone notifs", "phone saved", "phone wait 2").forEach {
            assertFalse(it, AgentLoop.stopsAfterNo(PhoneCommand.parse(it)))
        }
        assertEquals(false, AgentLoop.stopsAfterNo(PhoneCommand.Call.Done("I didn't do it.")))
    }
}
