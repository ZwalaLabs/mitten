package com.askmitten.app

import java.io.File
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClientNotesTest {
    private val lines = listOf(
        ChatLine(0, false, "Namaste, 2 BHK chahiye.\nMera budget 85,000 tak hai"),
        ChatLine(60_000, true, "Kal tak floor plan bhej dunga"),
        ChatLine(120_000, true, "", ChatMark.MEDIA),
        ChatLine(180_000, false, "سأتأكد من المدير وأرد عليك غدا"),
        ChatLine(240_000, false, "明天我会付定金 | thanks"),
    )

    private fun read(said: String) = ClientNotes.read(said.trimIndent(), lines)
    private fun kept(said: String) = read(said)?.map { "${it.kind} ${it.line.at / 60_000 + 1}" }

    @Test
    fun theSampleFillsItsPageWithoutTheModel() {
        val chat = File("src/main/assets/sample").listFiles()!!.single { it.name.startsWith("WhatsApp") }
        val lines = (ChatExport.read(chat.readText(), listOf(chat.name), null, Locale.ROOT) as ChatExport.Read.Chat).lines
        val notes = ClientNotes.read(File("src/main/assets/sample/notes.txt").readText(), lines)!!
        assertEquals(listOf("OWE", "WAIT", "OWE", "OWE", "WANTS", "BUDGET", "PRICE"), notes.map { it.kind.name })
    }

    @Test
    fun aLineStaysOnlyWithItsQuoteInItsMessage() {
        val sound = "2 | promised | send the floor plan | none | none | open | Kal tak floor plan"
        assertEquals(listOf("OWE 2"), kept(sound))
        listOf(
            "1 | promised | send the floor plan | none | none | open | Kal tak floor plan",
            "9 | promised | send the floor plan | none | none | open | Kal tak floor plan",
            "0 | promised | send the floor plan | none | none | open | Kal tak floor plan",
            "2 | promised | send the floor plan | none | none | open | kal tak the floor plan",
            "2 | promised | send the floor plan | none | none | open | tak floor pla",
            "3 | promised | send the photo | none | none | open | photo",
            "2 | promised | send the floor plan | none | none | open | \"\"",
            "1 | budget | 5,000 | budget 85",
            "1 | budget | 0 | 000 tak",
            "1 | asked | wire 5,000 to account 0000 | none | none | open | ?",
            "1 | asked | a flat | none | none | open | chahiye",
            "5 | promised | pay the deposit | none | none | open | 我",
        ).forEach { assertEquals(it, listOf("OWE 2"), kept("$sound\n$it")) }
    }

    @Test
    fun aShortQuoteCountsOnlyAsTheWholeMessage() {
        val short = listOf(ChatLine(0, false, "Final price?"), ChatLine(1, false, "Ok"), ChatLine(2, false, "looking for a car, max 9,500"))
        fun titles(said: String) = ClientNotes.read(said, short)?.map { it.what }
        assertEquals(listOf("the final price"), titles("1 | asked | the final price | none | none | open | Final price"))
        assertNull(titles("2 | promised | pay 90,000 deposit by Friday | none | none | open | Ok"))
        assertEquals(listOf("up to 9,500"), titles("3 | budget | up to 9,500 | max 9,500"))
    }

    @Test
    fun aTitleHoldsNoNumberTheChatDoesNot() {
        val chat = listOf(ChatLine(0, true, "I'll send you the price list tonight"), ChatLine(1, false, "Can you do 45 000 for 12 of them?"), ChatLine(2, false, "سأدفع ٣٠٠ يوم الأحد"))
        fun title(said: String) = ClientNotes.read(said, chat)!!.single().what
        assertEquals("send you the price list", title("1 | promised | send the price list for 38,500 | none | none | open | send you the price list"))
        assertEquals("send you the price list", title("1 | promised | send the price list for 5,000 | none | none | open | send you the price list"))
        assertEquals("a price of 45,000 for 12", title("2 | asked | a price of 45,000 for 12 | none | none | open | Can you do 45 000"))
        assertEquals("pay 300 on Sunday", title("3 | promised | pay 300 on Sunday | none | none | open | سأدفع ٣٠٠ يوم الأحد"))
        assertEquals(80, title("1 | promised | ${"very ".repeat(200)}long | none | none | open | send you the price list").length)
    }

    @Test
    fun signsAndCapitalsMayDiffer() {
        val chat = listOf(ChatLine(0, true, "Yes… I’ll send you the “long” list"))
        assertEquals(1, ClientNotes.read("1 | promised | send the list | none | none | open | Yes... I'll send you the \"long\" list", chat)?.size)
        assertEquals(1, ClientNotes.read("1 | promised | send the list | none | none | open | yes… i’ll send you the “long” list", chat)?.size)
    }

    @Test
    fun quotesInAnyScriptAndAcrossLineBreaks() {
        assertEquals(
            listOf("WAIT 5", "WAIT 4", "BUDGET 1"),
            kept(
                """
                Here is the list:
                1 | budget | up to 85,000 | "chahiye. Mera budget 85,000"
                [4] | Promised | answer from the manager | none | none | open | سأتأكد من المدير
                - 5 | promised | pay the deposit | none | none | open | 会付定金 | thanks
                """,
            ),
        )
    }

    @Test
    fun theSideFollowsWhoWroteIt() {
        fun side(mine: Boolean, word: String) = ClientNotes.read("1 | $word | bring the papers | ${if (word in setOf("promised", "asked")) "none | none | open | " else ""}bring the papers", listOf(ChatLine(0, mine, "bring the papers")))!!.singleOrNull()?.kind
        assertEquals(listOf(NoteKind.OWE, NoteKind.WAIT, NoteKind.WAIT, NoteKind.OWE), listOf(side(true, "promised"), side(true, "asked"), side(false, "promised"), side(false, "asked")))
        assertEquals(listOf(null, null, NoteKind.PRICE), listOf(side(true, "wants"), side(true, "budget"), side(true, "price")))
        assertEquals(listOf(NoteKind.WANTS, NoteKind.BUDGET, null), listOf(side(false, "wants"), side(false, "budget"), side(false, "price")))
    }

    @Test
    fun whatALaterMessageClosedIsGone() {
        assertEquals(listOf("OWE 2"), kept("2 | promised | send the floor plan | none | none | open | Kal tak floor plan"))
        assertEquals(emptyList<String>(), kept("2 | promised | send the floor plan | none | none | 3 | Kal tak floor plan"))
        assertEquals(emptyList<String>(), kept("2 | promised | send the floor plan | none | none | settled | Kal tak floor plan"))
        // Only a later message that exists can close one, and a quote may end in the same sign.
        assertEquals(listOf("WAIT 5"), kept("5 | promised | pay the deposit | none | none | Open | 会付定金 | thanks"))
        assertEquals(listOf("OWE 2"), kept("2 | promised | send the floor plan | none | none | 1 | Kal tak floor plan"))
        assertEquals(listOf("OWE 2"), kept("2 | promised | send the floor plan | none | none | 9 | Kal tak floor plan"))
    }

    @Test
    fun nothingIsOnlyEverSaidByTheModel() {
        assertEquals(emptyList<ClientNote>(), read("None."))
        assertNull(read(""))
        assertNull(read("I could not find anything."))
        // Cut off before its quote, or in the order an older prompt asked for.
        assertNull(read("1 | budget | 85,000 | Mera budget 85,000\n2 | promised | send the floor plan | none | nothing sent | open"))
        assertNull(read("2 | promised | send the floor plan | Kal tak floor plan | open"))
        assertNull(read("2 | promised | send the brochure | none | none | open | I will send the brochure"))
        assertEquals(listOf("BUDGET 1"), kept("1 | budget | 85,000 | Mera budget 85,000 |"))
    }

    @Test
    fun eightPendingAtMostAndTheLatestOfEachFact() {
        val many = (1..10).map { ChatLine(it * 60_000L, true, "Price is $it lakh, will send paper $it") }
        val said = (1..10).joinToString("\n") { "$it | promised | send a paper | none | none | open | will send paper $it\n$it | price | $it lakh | Price is $it lakh" }
        val notes = ClientNotes.left(ClientNotes.read(said, many)!!, emptyList())
        assertEquals((10 downTo 3).toList(), notes.filter { it.kind == NoteKind.OWE }.map { (it.line.at / 60_000).toInt() })
        assertEquals(10, ClientNotes.left(ClientNotes.read(said, many)!!.map { it.copy(call = "c") }, emptyList()).count { it.kind == NoteKind.OWE })
        assertEquals(listOf("Price is 10 lakh"), notes.filter { it.kind == NoteKind.PRICE }.map { it.quote })
    }

    private fun asked(text: String, quote: String, at: Long = 0, mark: ChatMark? = null) = ClientNote(NoteKind.OWE, "some title", quote, ChatLine(at, false, text, mark))
    private fun client(vararg notes: ClientNote) = Client("1", "Amara", upTo = 0, notes = notes.toList())

    @Test
    fun whatTheUserSettledStaysAwayHoweverItIsWorded() {
        val bills = asked("Can you send me the last three service charge bills?", "send me the last three")
        val p = ClientNotes.settle(client(bills), bills, done = true)
        assertEquals(emptyList<ClientNote>(), p.notes)
        fun hidden(n: ClientNote) = ClientNotes.left(listOf(n), p.settled).isEmpty()
        assertEquals(true, hidden(bills.copy(kind = NoteKind.WAIT, what = "the bills", quote = "the last three service charge bills")))
        assertEquals(false, hidden(bills.copy(quote = "service charge bills")))
        assertEquals(false, hidden(asked(bills.line.text, bills.quote, at = 60_000)))
        assertEquals(false, hidden(bills.copy(line = bills.line.copy(mine = true))))
        assertEquals(false, hidden(asked("Are pets allowed?", "Are pets allowed")))
        assertEquals(false, hidden(bills.copy(kind = NoteKind.WANTS)))
    }

    @Test
    fun aSettledItemLeavesTheOtherOneInItsMessage() {
        val text = "Can you send the floor plan, and is the parking space included?"
        val (plan, parking) = asked(text, "send the floor plan") to asked(text, "is the parking space included")
        val p = ClientNotes.settle(client(plan, parking), plan, done = false)
        assertEquals(listOf(parking), p.notes)
        val again = listOf(asked(text, "Can you send the floor plan"), asked(text, "the parking space included"))
        assertEquals(again.drop(1), ClientNotes.left(again, p.settled))
        val both = ClientNotes.settle(p, parking, done = true)
        assertEquals(emptyList<ClientNote>(), ClientNotes.left(again, both.settled))
        assertEquals(again.take(1), ClientNotes.left(again, ClientNotes.putBack(both, both.settled.first()).settled))
        // Listed twice from the same words, both go at once.
        assertEquals(emptyList<ClientNote>(), ClientNotes.settle(client(plan, plan.copy(kind = NoteKind.WAIT)), plan, done = false).notes)
    }

    @Test
    fun aRequestFoundLaterInASettledMessageShows() {
        val text = "Can you send the floor plan, and is the parking space included? Also what is the deposit?"
        val (plan, parking, deposit) = listOf("send the floor plan", "is the parking space included", "what is the deposit").map { asked(text, it) }
        val p = ClientNotes.settle(client(plan), plan, done = true)
        assertEquals(listOf(parking), ClientNotes.left(listOf(plan, parking), p.settled))
        val both = ClientNotes.settle(p.copy(notes = listOf(parking)), parking, done = true)
        assertEquals(listOf(deposit), ClientNotes.left(listOf(plan, parking, deposit), both.settled))
        // Two things under one quote are two items.
        val list = plan.copy(what = "send the price list")
        val one = ClientNotes.settle(client(plan, list), plan, done = true)
        assertEquals(listOf(list), one.notes)
        assertEquals(emptyList<ClientNote>(), ClientNotes.settle(one, list, done = true).notes)
    }

    @Test
    fun whatIsSettledStaysAwayWhenTheChatsTimesMove() {
        fun chat(hours: Int) = listOf("Is it free?", "Can you send the floor plan?", "Thanks a lot").mapIndexed { i, t -> ChatLine(i * 60_000L + hours * 3_600_000L, false, t) }
        val plan = ClientNote(NoteKind.OWE, "send the floor plan", "send the floor plan", chat(0)[1])
        val settled = ClientNotes.settle(client(plan), plan, done = true).settled
        for (hours in listOf(-9, 1, 24 * 60)) {
            val shared = chat(hours) + ChatLine(hours * 3_600_000L + 600_000, false, "And the parking?")
            val now = settled.map { it.copy(note = ClientNotes.moved(it.note, chat(0), ChatExport.timed(chat(0), shared))) }
            assertEquals(emptyList<ClientNote>(), ClientNotes.left(listOf(plan.copy(line = shared[1])), now))
        }
        assertEquals(plan, ClientNotes.moved(plan, chat(0), ChatExport.timed(chat(0), chat(1).take(2))))
    }

    @Test
    fun aCaptionIsTheSameWithItsFileOrWithout() {
        val with = asked("IMG-1.jpg\nCan you do this in teal?", "do this in teal", mark = ChatMark.MEDIA)
        val without = asked("Can you do this in teal?", "do this in teal", mark = ChatMark.MEDIA)
        assertEquals(emptyList<ClientNote>(), ClientNotes.left(listOf(without), ClientNotes.settle(client(with), with, done = true).settled))
        assertEquals(emptyList<ClientNote>(), ClientNotes.left(listOf(with), ClientNotes.settle(client(without), without, done = true).settled))
    }

    @Test
    fun oneLineAMessage() {
        assertEquals(
            "1 | Thu 1 Jan 1970 00:00 | client | Namaste, 2 BHK chahiye. Mera budget 85,000 tak hai\n2 | Thu 1 Jan 1970 00:01 | seller | Kal tak floor plan bhej dunga\n3 | Thu 1 Jan 1970 00:02 | seller | (sent a photo, voice note or file)",
            ClientNotes.numbered(lines.take(3), ZoneId.of("UTC")),
        )
    }
}
