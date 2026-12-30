package com.askmitten.app

import com.askmitten.app.ChatSoFar.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        assertEquals(listOf("a", "ok · 18:18", "ok · 18:18", "ok · 18:18", "c"), ChatSoFar.joined(listOf(you("a"), ok, ok, ok), listOf(ok, ok, you("c")))!!.map { it.text })
        assertNull(joined(listOf(them("21:40 · View GIF Pizza")), listOf(them("21:40 · View GIF Wow"))))
        assertEquals(listOf("ok · 18:18", "hi", "ok · 18:18", "bye", "ok · 18:18"), ChatSoFar.joined(listOf(ok, you("hi"), ok), listOf(ok, you("bye"), ok))!!.map { it.text })
    }

    @Test
    fun theListSaysWhenAMessageMayBeMissingFromARunOfTheSameOnes() {
        val photo = them("19:47 · Photo")
        val chat = ChatSoFar("app", "Mei Lin", null, before)
        chat.add(after, newer = false)
        assertFalse("exactly alike" in chat.list(older = true))
        val run = ChatSoFar("app", "Mei Lin", null, listOf(them("bye · 19:48"), photo, photo, them("19:47")))
        run.add(listOf(photo, photo, them("hi · 19:40")), newer = true)
        assertTrue("exactly alike" in run.list(older = true))
        assertTrue(run.list(older = true), "\n2. Mei Lin (their 2nd newest), " in run.list(older = true) && "\n5. Mei Lin, " in run.list(older = true))
        val gifs = ChatSoFar("app", "Mei Lin", null, listOf(you("See you · 21:45 · Read"), them("21:40 · View GIF Pizza"), them("21:40")))
        gifs.add(listOf(them("21:40 · View GIF Pizza"), them("21:40 · View GIF Wow"), them("hey · 21:29")), newer = false)
        assertFalse("exactly alike" in gifs.list(older = true))
    }

    @Test
    fun aFirstScreenThatCantTellWhoWroteLosesNoMessage() {
        fun unsure(text: String) = Message(Sides.UNSURE, null, text)
        val now = listOf(them("21:40 · View GIF Wow"), them("21:40 · View GIF Hi"), them("hey · 21:29"))
        assertEquals(listOf("ok · 21:41", "21:40 · View GIF Pizza", "21:40 · View GIF Wow", "21:40 · View GIF Hi", "hey · 21:29"),
            ChatSoFar.joined(listOf(unsure("ok · 21:41"), unsure("21:40 · View GIF Pizza"), unsure("21:40 · View GIF Wow")), now)!!.map { it.text })
    }

    @Test
    fun theListNamesWhoWroteEachMessageItsDayAndWhereToTap() {
        val list = ChatSoFar("app", "Mei Lin", null, listOf(Message(Sides.YOU, "Today", "Yes · 午後2:14", taps = listOf(12)), them("Is it ready? · 14:12", "Today"), them("Photo · 14:10"), Message(Sides.UNSURE, null, "14:02"), them("Hi · 13:59"))).list(older = false)
        assertTrue(list, list.endsWith("""
            |1. you (the newest), Today: “Yes · 午後2:14” [12]
            |2. Mei Lin (their newest), Today: “Is it ready? · 14:12”
            |3. Mei Lin (their 2nd newest), an earlier day: “Photo · 14:10”
            |4. who?, an earlier day: “14:02”
            |5. Mei Lin, an earlier day: “Hi · 13:59”
            |From Mei Lin, newest first: 2, 3, 5.""".trimMargin()))
    }

    @Test
    fun aTimeWrittenRightAfterALetterIsATime() {
        val now = listOf(you("了解 · 午後2:14 · 既読"), them("こんにちは · 午後2:10"))
        assertEquals(1, ChatSoFar.joined(listOf(you("了解 · 午後2:14 · 配信済み")), now)!!.count { it.side == Sides.YOU })
    }

    @Test
    fun aDateFoundFurtherUpCountsForWhatIsBelowIt() {
        assertEquals(listOf("them, Today: c", "you, Today: b", "them, Today: a", "you, null: z"), joined(listOf(them("c"), you("b"), them("a")), listOf(you("b", "Today"), them("a", "Today"), you("z"))))
    }

    @Test
    fun ticksThatChangeOnSeveralAtOnceDontHideAMessage() {
        val known = listOf(you("Shall I do both? · 09:04 · Sent"), you("09:03 · Delivered · Photo"), them("How long? · 08:50"))
        val now = listOf(you("09:03 · Read · Photo"), them("How long? · 08:50"), you("Hi · 08:41 · Read"))
        assertEquals(listOf("Shall I do both? · 09:04 · Sent", "09:03 · Read · Photo", "How long? · 08:50", "Hi · 08:41 · Read"), ChatSoFar.joined(known, now)!!.map { it.text })
        assertNull(joined(listOf(you("ok · 09:03 · Delivered")), listOf(you("yes · 09:03 · Read"))))
    }

    // As the Oppo printed it: the GIF stopped between the two screens, and the second cut its time off.
    @Test
    fun aGifThatStopsWhileTheEdgeHidesItsTimeIsTheSameGif() {
        val known = listOf(them("21:40 · View GIF Pizza"), them("21:29 · View GIF Wow"), them("hi · 21:29"))
        val now = listOf(them("Play GIF Wow · View GIF Wow"), them("hi · 21:29"), them("hi · 18:29"))
        assertEquals(listOf("21:40 · View GIF Pizza", "21:29 · View GIF Wow", "hi · 21:29", "hi · 18:29"), ChatSoFar.joined(known, now)!!.map { it.text })
    }

    @Test
    fun photosOfOneMinuteFromTwoPeopleStayApart() {
        val mine = you("19:47 · Read · Photo")
        val theirs = them("19:47 · Photo")
        assertEquals(listOf(mine, theirs, mine, them("hi · 19:40")).map { it.side to it.text }, ChatSoFar.joined(listOf(mine, theirs), listOf(theirs, mine, them("hi · 19:40")))!!.map { it.side to it.text })
    }

    @Test
    fun afterAGapTheListStartsAgainAndCallsNothingTheNewestUntilTheEndShows() {
        val chat = ChatSoFar("app", "Mei Lin", null, before)
        val far = listOf(them("bye · 10:00"), you("see you · 10:01 · Read"))
        chat.add(far, newer = true)
        chat.add(listOf(them("later · 10:02")) + far, newer = true)
        assertEquals(listOf("later · 10:02", "bye · 10:00", "see you · 10:01 · Read"), chat.messages.map { it.text })
        assertFalse("newest)" in chat.list(older = true))
        chat.add(chat.messages, newer = false)
        assertTrue("later · 10:02" in chat.list(older = true).lineSequence().first { "(the newest)" in it })
    }

    @Test
    fun screensThatShareNothingAreNotJoined() = assertNull(joined(before, listOf(them("bye · 10:00"), you("see you · 10:01 · Read"))))
}
