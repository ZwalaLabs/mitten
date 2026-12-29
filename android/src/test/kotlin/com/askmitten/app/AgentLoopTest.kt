package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {
    // phone fail marks a failure, except after a no or no answer, which was the user's choice.
    @Test
    fun failAfterNoIsNotAFailure() {
        assertEquals(true, AgentLoop.ending(PhoneCommand.Call.Fail("Spotify isn't installed."), declined = false))
        assertEquals(false, AgentLoop.ending(PhoneCommand.Call.Fail("I didn't delete them."), declined = true))
        assertEquals(false, AgentLoop.ending(PhoneCommand.Call.Done("Alarm set."), declined = false))
        assertEquals(null, AgentLoop.ending(PhoneCommand.Call.Route("/screen", emptyList()), declined = false))
    }

    // A run ends in a glance only on a step that worked and shows now; a miss here would hide a failure.
    @Test
    fun onlyAStepThatShowsCanEndInAGlance() {
        fun shows(path: String, out: String) = AgentLoop.shows(PhoneCommand.Call.Route(path, listOf("to" to "on")), out)
        assertTrue(shows("/torch", "torch: on"))
        assertTrue(shows("/open", "app: com.google.android.apps.maps | Maps\n1 Search here"))
        assertFalse(shows("/open", "error: no app named \"Snapchat\""))
        assertFalse(shows("/do", "1. open Clock: ok\n2. tap \"Start\": error: nothing matches\nstopped at step 2\napp: com.google.android.deskclock | Clock"))
        assertFalse(shows("/once", "saved: once 18:00 tell me to stretch"))
        assertFalse(shows("/search", "It's 28 degrees in Nairobi."))
    }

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
            "phone media pause",
        )
        stops.forEach { assertTrue(it, AgentLoop.stopsAfterNo(PhoneCommand.parse(it))) }
        listOf("phone screen", "phone notifs", "phone saved", "phone wait 2", "phone media").forEach {
            assertFalse(it, AgentLoop.stopsAfterNo(PhoneCommand.parse(it)))
        }
        assertEquals(false, AgentLoop.stopsAfterNo(PhoneCommand.Call.Done("I didn't do it.")))
    }

    @Test
    fun wordsAddedAfterANoEndTheRunAndAreNamed() {
        val no = "You didn't approve, so I stopped and didn't do it."
        assertTrue(AgentLoop.endsOnAdded(no, added = true))
        assertFalse(AgentLoop.endsOnAdded(no, added = false))
        assertFalse(AgentLoop.endsOnAdded(null, added = true))
        assertEquals(
            "$no I didn't get to what you added: “also set an alarm for 7”. Send it again if you still want it.",
            AgentLoop.unread(no, listOf("also set an alarm for 7")),
        )
        assertEquals(no, AgentLoop.unread(no, emptyList()))
    }

    @Test
    fun aSendClaimNeedsASend() {
        val task = "Mei paid 84 dollars for pizza for me, Mei, Kenji and Amara. text Kenji and Amara what they owe her"
        assertTrue(AgentLoop.claimsSend(task, "Texted Kenji and Amara. Both messages appear sent.", sends = 0))
        assertFalse(AgentLoop.claimsSend(task, "Texted Kenji and Amara.", sends = 2))
        assertTrue(AgentLoop.claimsSend("tell Binti I'm on my way", "Done \u2014 I texted Binti and Maps is open.", sends = 0))
        assertFalse(AgentLoop.claimsSend("what time is it in Madrid", "It's 19:28; Kenji sent you a photo.", sends = 0))
        // Reading messages asks for no send, and a send that didn't happen isn't claimed.
        assertFalse(AgentLoop.claimsSend("read my latest text from Kenji", "Kenji texted: I sent the file.", sends = 0))
        assertFalse(AgentLoop.claimsSend("what did Amara message me", "Amara messaged you at 3: sent the slides.", sends = 0))
        assertFalse(AgentLoop.claimsSend("text Kenji I'm late", "I couldn't text Kenji: Messages wouldn't open, so nothing was sent.", sends = 0))
    }
}
