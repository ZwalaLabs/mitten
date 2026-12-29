package com.askmitten.app

import com.askmitten.app.ChatSoFar.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatSoFarTest {
    private fun you(text: String, day: String? = null) = Message(Sides.YOU, day, text)
    private fun them(text: String, day: String? = null) = Message(Sides.THEM, day, text)

    private fun joined(known: List<Message>, now: List<Message>) = ChatSoFar.joined(known, now)?.map { "${it.side}, ${it.day}: ${it.text}" }

    // As WhatsApp Business printed it on the Oppo, newest first: the scroll cut the first message's time off, and the last GIF had only its time on screen before.
    private val before = listOf(you("Which phone? · 18:18 · Read", "Yesterday"), you("I will send it. · 18:18 · Read", "Yesterday"), them("hey · 18:10", "Yesterday"), them("hello · 21:40"), Message(Sides.UNSURE, null, "21:40"))
    private val after = listOf(you("I will send it.", "Yesterday"), them("hey · 18:10", "Yesterday"), them("hello · 21:40"), them("21:40 · View GIF Thank You"), them("21:29 · View GIF Pizza"))
    private val both = listOf("you, Yesterday: Which phone? · 18:18 · Read", "you, Yesterday: I will send it. · 18:18 · Read", "them, Yesterday: hey · 18:10", "them, null: hello · 21:40", "them, null: 21:40 · View GIF Thank You", "them, null: 21:29 · View GIF Pizza")

    @Test
    fun aScrollAddsWhatIsNewOnceWhicheverWayItGoes() {
        assertEquals(both, joined(before, after))
        assertEquals(both, joined(after, before))
        assertEquals(both, joined(ChatSoFar.joined(before, after)!!, before))
    }

    @Test
    fun aMessageThatCameMeanwhileGoesOnTop() {
        assertEquals(listOf("them, Today: are you there? · 09:02") + both, joined(ChatSoFar.joined(before, after)!!, listOf(them("are you there? · 09:02", "Today")) + before))
    }

    @Test
    fun repeatedMessagesLineUpWhereMostAgree() {
        val ok = them("ok · 18:18")
        assertEquals(listOf("a", "ok · 18:18", "ok · 18:18", "b", "c"), ChatSoFar.joined(listOf(you("a"), ok, ok, you("b")), listOf(ok, ok, you("b"), you("c")))!!.map { it.text })
    }

    @Test
    fun aDateFoundFurtherUpCountsForWhatIsBelowIt() {
        assertEquals(listOf("them, Today: c", "you, Today: b", "them, Today: a", "you, null: z"), joined(listOf(them("c"), you("b"), them("a")), listOf(you("b", "Today"), them("a", "Today"), you("z"))))
    }

    @Test
    fun screensThatShareNothingAreNotJoined() = assertNull(joined(before, listOf(them("bye · 10:00"), you("see you · 10:01 · Read"))))
}
