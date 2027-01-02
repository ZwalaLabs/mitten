package com.askmitten.app

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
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
    fun wordsOfALaterMessageAloneSayWhichPromiseItIs() {
        val chat = listOf("Which door is it?", "I'll ask the owner about the door", "Bring the keys, please", "I will", "I'll ask the owner about the roof").mapIndexed { i, t -> ChatLine(i.toLong(), i % 2 == 1, t) }
        fun at(n: Int, quote: String) = ClientNotes.read("$n | promised | ask the owner | none | none | open | $quote", chat)?.map { it.kind to it.line.at.toInt() + 1 }
        assertEquals(listOf(NoteKind.OWE to 2), at(1, "the owner about the door"))
        assertNull(at(1, "I'll ask the owner"))
        assertNull(at(4, "Bring the keys"))
        assertNull(at(0, "the owner about the door"))
        assertNull(ClientNotes.read("1 | asked | which door it is | none | none | open | the owner about the door", chat))
    }

    private val monday = LocalDate.of(2026, 12, 21)
    private val plan = listOf("Can I see it on Saturday?" to false, "Saturday at eleven works" to true, "Great" to false, "And lunch on Sunday?" to false)
        .mapIndexed { i, (text, mine) -> ChatLine(monday.atTime(10, i).toInstant(ZoneOffset.UTC).toEpochMilli(), mine, text) }

    private fun agreed(said: String) = ClientNotes.read("$said\nnone", plan, ZoneOffset.UTC)?.map { it.day to it.time }

    @Test
    fun aTimeIsAgreedOnlyWithAYesFromTheOtherSideAndADay() {
        val saturday = LocalDate.of(2026, 12, 26)
        assertEquals(listOf(saturday to LocalTime.of(11, 0)), agreed("2 | agreed | see the flat | 1 | none | Saturday | 11:00 | Saturday at eleven works"))
        assertEquals(listOf(saturday to null), agreed("1 | agreed | see the flat | 2 | none | Saturday | none | see it on Saturday"))
        assertEquals(listOf(saturday to LocalTime.of(16, 30)), agreed("2 | agreed | see the flat | 1 | none | Saturday | 4:30 pm | Saturday at eleven works"))
        listOf(
            "4 | agreed | have lunch | none | none | Sunday | none | lunch on Sunday",
            "4 | agreed | have lunch | 3 | none | Sunday | none | lunch on Sunday",
            "4 | agreed | have lunch | 4 | none | Sunday | none | lunch on Sunday",
            "2 | agreed | see the flat | 1 | 4 | Saturday | 11:00 | Saturday at eleven works",
            "2 | agreed | see the flat | 1 | none | soon | 11:00 | Saturday at eleven works",
            "2 | agreed | see the flat | 1 | none | Saturday | 11:00 | Saturday at noon works",
        ).forEach { assertEquals(it, emptyList<Any>(), agreed(it)) }
    }

    @Test
    fun theDayIsCountedFromTheMessageThatNamesIt() {
        fun day(s: String, said: LocalDate = monday, first: LocalDate = said) = ClientNotes.day(s, said, first)?.toString()
        assertEquals(listOf("2026-12-21", "2026-12-22", "2026-12-23", "2026-12-24"), listOf("today", "tomorrow", "day after tomorrow", "in 3 days").map { day(it) })
        assertEquals(listOf("2026-12-26", "2026-12-28", "2027-01-02", "2026-12-28"), listOf("Saturday", "Monday", "Saturday next week", "Monday next week").map { day(it) })
        assertEquals(listOf("2027-01-14", "2026-12-24", "2027-01-14", "2026-12-28"), listOf("14 Jan", "Thursday 24 Dec", "the 14th", "28th").map { day(it) })
        assertEquals(listOf("2027-01-02", "2026-12-22", "2027-01-04", "2026-12-26"), listOf("Saturday the 2nd", "tomorrow, Tuesday", "in 2 weeks", "Saturday morning").map { day(it) })
        // Said yes to on the Saturday itself, and one that had passed when it was written.
        assertEquals("2026-12-26", day("Saturday", LocalDate.of(2026, 12, 26), monday))
        assertEquals("2026-12-30", day("30 Dec", LocalDate.of(2027, 1, 2)))
        listOf("none", "", "soon", "31 Feb", "after Eid", "next month", "the 5th of next month", "in 1 month", "Saturday the 5th", "Saturday or Sunday", "Saturday 3 weeks").forEach { assertNull(it, day(it)) }
    }

    private fun viewing(call: String?, at: LocalDateTime) =
        ClientNote(NoteKind.AGREED, "see the flat", "Saturday at eleven works", plan[1], call, at.toLocalDate(), at.toLocalTime())

    @Test
    fun aTimeMovedOrCalledOffLaterElsewhereGoes() {
        val known = listOf(listOf(viewing("c", LocalDate.of(2026, 12, 26).atTime(11, 0))))
        fun off(said: String) = ClientNotes.off(said, plan, known, 0).size
        val off = ClientNotes.off("none\nT1 | off | 4 | lunch on Sunday", plan, known, 0).single()
        fun on(vararg more: ClientNote) = client(known[0][0], off, *more).let { p -> p.agreed(monday.atStartOfDay()).map { it.call } to p.off(monday.atStartOfDay()).size }
        assertEquals(emptyList<String>() to 1, on())
        // Agreed on again after that, on another call.
        assertEquals(listOf("d") to 0, on(known[0][0].copy(call = "d", line = ChatLine(plan[3].at + 1, true, "So Saturday at eleven"))))
        assertEquals(listOf("c") to 0, ClientNotes.settle(client(known[0][0], off), off, done = false).let { p -> p.agreed(monday.atStartOfDay()).map { it.call } to p.off(monday.atStartOfDay()).size })
        listOf("T2 | off | 4 | lunch on Sunday", "T1 | off | 1 | see it on Saturday", "T1 | off | 4 | not on Sunday", "T1 | off | none | none", "1 | off | 9 | lunch on Sunday").forEach { assertEquals(it, 0, off(it)) }
    }

    @Test
    fun aRemovedTimeStaysAwayWhicheverMessageItIsReadFrom() {
        val saturday = viewing(null, LocalDate.of(2026, 12, 26).atTime(11, 0))
        val promise = ClientNote(NoteKind.OWE, "be there on Saturday", saturday.quote, saturday.line)
        val p = ClientNotes.settle(client(saturday, promise), saturday, done = false)
        assertEquals(listOf(promise), p.notes)
        fun left(n: ClientNote) = ClientNotes.left(listOf(n), p.settled).size
        assertEquals(listOf(0, 1, 1, 1), listOf(saturday.copy(quote = "see it on Saturday", line = plan[0]), saturday.copy(time = null), saturday.copy(day = monday), saturday.copy(call = "c")).map(::left))
    }

    @Test
    fun aRemovedTimeTakesItsCopyFromACallAlongButNothingElseOfThatDay() {
        val saturday = viewing(null, LocalDate.of(2026, 12, 26).atTime(11, 0))
        val contract = saturday.copy(what = "bring the contract", quote = "bring the contract too", line = plan[1].copy(text = "And bring the contract too"), time = null)
        val p = client(saturday, contract, saturday.copy(what = "view the flat", call = "c", time = null))
        fun on(p: Client) = p.agreed(monday.atStartOfDay()).map { it.what }
        assertEquals(listOf("bring the contract", "see the flat"), on(p).sorted())
        assertEquals(listOf("bring the contract"), on(ClientNotes.settle(p, saturday, done = false)))
        assertEquals(listOf("see the flat"), on(ClientNotes.settle(p, contract, done = false)))
    }

    private val saturday = LocalDate.of(2026, 12, 26)

    private fun on(what: String, text: String, time: LocalTime?, call: String? = null, quote: String = text, minute: Int = 0) =
        ClientNote(NoteKind.AGREED, what, quote, ChatLine(monday.atTime(9, minute).toInstant(ZoneOffset.UTC).toEpochMilli(), true, text), call, saturday, time)

    private val ten = LocalTime.of(10, 0)
    private val flat = on("see the flat", "Saturday at ten works for me", ten, quote = "Saturday at ten works")
    private val flatAgain = flat.copy(what = "view the flat", quote = "ten works for me")
    private val contract = on("bring the contract", "And bring the contract on Saturday", null, quote = "bring the contract on Saturday", minute = 1)
    private val contractAgain = contract.copy(what = "the contract", quote = "bring the contract")
    private val photos = on("bring the photos", "Photos on Saturday too please", null, quote = "Photos on Saturday", minute = 2)

    // What is on, and what is crossed out.
    private fun Client.page() = agreed(monday.atStartOfDay()).map { it.what }.sorted() to off(monday.atStartOfDay()).map { it.what }.sorted()
    private fun Client.remove(what: String) = ClientNotes.settle(this, (agreed(monday.atStartOfDay()) + off(monday.atStartOfDay())).single { it.what == what }, done = false)
    private fun Client.read(call: String?, vararg new: ClientNote) = copy(readTo = maxOf(readTo, upTo(new.filter { call == null })), notes = ClientNotes.merged(notes.orEmpty(), ClientNotes.left(new.toList(), settled), call))

    // That source is read, the chat or a call, and takes off the row of this name.
    private fun Client.readOff(call: String?, what: String, minute: Int = 0): Client {
        val rows = copy(notes = notes?.filter { it.call != call }).rows(monday.atStartOfDay())
        val words = listOf(ChatLine(monday.atTime(10, minute).toInstant(ZoneOffset.UTC).toEpochMilli(), false, "Sorry, that won't work after all"))
        return read(call, ClientNotes.off("T${rows.indexOfFirst { it.first().what == what } + 1} | off | 1 | that won't work", words, rows, readTo).single().copy(call = call))
    }

    @Test
    fun whatIsRemovedLeavesTheOtherThingOfThatDayHoweverItIsReadNext() {
        val p = client(flat, contract)
        assertEquals(listOf("view the flat") to emptyList<String>(), p.remove("bring the contract").read(null, flatAgain, contractAgain).page())
        assertEquals(listOf("the contract") to emptyList<String>(), p.remove("see the flat").read(null, flatAgain, contractAgain).page())
        // Two without a time, also when the other one was agreed only after the tap.
        val two = client(contract, photos).remove("bring the contract")
        assertEquals(listOf("the photos"), two.read(null, contractAgain, photos.copy(what = "the photos", quote = "Photos on Saturday too")).page().first)
        assertEquals(listOf("bring the photos"), client(contract).remove("bring the contract").read(null, contractAgain, photos).page().first)
        // Two at one time, from two messages and from one.
        val (a, b) = flat to contract.copy(time = ten)
        assertEquals(listOf("view the flat"), client(a, b).remove("bring the contract").read(null, flatAgain, contractAgain.copy(time = ten)).page().first)
        val text = "Saturday at ten works, and bring the contract then"
        val (c, d) = on("see the flat", text, ten, quote = "Saturday at ten works") to on("bring the contract", text, ten, quote = "bring the contract then")
        assertEquals(listOf("view the flat"), client(c, d).remove("bring the contract").read(null, c.copy(what = "view the flat", quote = "Saturday at ten"), d.copy(what = "the contract", quote = "and bring the contract")).page().first)
    }

    @Test
    fun aTimeTakenOffLeavesTheOtherThingOfThatDayOn() {
        val p = client(flat, contract)
        val contractOff = p.readOff("c", "bring the contract")
        assertEquals(listOf("see the flat") to listOf("bring the contract"), contractOff.page())
        assertEquals(listOf("bring the contract") to listOf("see the flat"), p.readOff("c", "see the flat").page())
        assertEquals(listOf("bring the contract", "see the flat") to emptyList<String>(), contractOff.remove("bring the contract").page())
        // The chat is shared again, and told in other words or from another message.
        assertEquals(listOf("view the flat") to listOf("bring the contract"), contractOff.read(null, flatAgain, contractAgain).page())
        assertEquals(listOf("the contract") to listOf("see the flat"), p.readOff("c", "see the flat").read(null, on("view the flat", "Ten on Saturday?", ten, minute = 3), contractAgain).page())
        assertEquals(emptyList<String>() to listOf("bring the contract"), client(contract).readOff("c", "bring the contract").read(null, on("the contract", "I'll have it on Saturday", null)).page())
        val both = client(flat, contract.copy(time = ten)).readOff("c", "bring the contract")
        assertEquals(listOf("view the flat") to listOf("bring the contract"), both.read(null, flatAgain, contractAgain.copy(time = ten)).page())
        // The chat takes off one of two that a call holds, and another call the other.
        val calls = client(flat.copy(call = "c"), contract.copy(call = "c")).readOff(null, "bring the contract")
        assertEquals(listOf("see the flat") to listOf("bring the contract"), calls.page())
        val none = calls.readOff("d", "see the flat", 1)
        assertEquals(emptyList<String>() to listOf("bring the contract", "see the flat"), none.page())
        assertEquals(listOf("bring the contract") to listOf("see the flat"), none.remove("bring the contract").page())
    }

    @Test
    fun whatTheChatAgreedBeforeACallButWasReadAfterItStays() {
        // The photos were agreed on between the last share of the chat and the call.
        val p = client(contract).readOff("c", "bring the contract").read(null, contractAgain, photos)
        assertEquals(listOf("bring the photos") to listOf("bring the contract"), p.page())
        // The chat was shared again before the call, and its reading came in after it.
        assertEquals(p.page(), client(contract).copy(upTo = photos.line.at, stale = true).readOff("c", "bring the contract").read(null, contractAgain, photos).page())
        // Agreed on again in the chat after the call, the contract is on and no longer crossed out.
        val again = on("the contract", "So do bring the contract on Saturday", null).let { it.copy(line = it.line.copy(at = it.line.at + 7_200_000)) }
        assertEquals(listOf("the contract") to emptyList<String>(), client(contract).readOff("c", "bring the contract").read(null, again).page())
        // The same for a time the user removed: it comes back only with a later message.
        val gone = client(flat, photos).remove("see the flat")
        assertEquals(listOf("bring the photos"), gone.read(null, photos, on("view the flat", "Ten on Saturday?", ten, minute = 2)).page().first)
        assertEquals(listOf("bring the photos", "view the flat"), gone.read(null, photos, on("view the flat", "So ten on Saturday after all", ten, minute = 9)).page().first)
    }

    @Test
    fun aTimeCalledOffLeavesAViewingThatOnlyAnotherCallHolds() {
        val viewing = on("see the flat", "So ten on Saturday", ten, "c", minute = 5)
        // Its row holds the photos too, which the chat has for that day without a time.
        assertEquals(listOf("see the flat") to listOf("bring the contract"), client(photos, contract, viewing).readOff("d", "bring the contract").page())
        // Read only once the user has said who is who on that call.
        assertEquals(listOf("see the flat") to listOf("bring the contract"), client(contract).readOff("d", "bring the contract").read("c", viewing).page())
        assertEquals(listOf("bring the photos") to listOf("bring the contract"), client(contract.copy(call = "c")).readOff("d", "bring the contract").read(null, photos).page())
    }

    @Test
    fun aCopyOnACallGoesWithItsOwnRowAlone() {
        for (copy in listOf(on("see the flat", "So ten on Saturday", ten, "c", minute = 5), on("meet", "See you on Saturday", null, "c", minute = 5))) {
            val p = client(copy, contract, flat)
            assertEquals(listOf("bring the contract", "see the flat"), p.page().first)
            assertEquals(listOf("bring the contract") to emptyList<String>(), p.remove("see the flat").page())
            assertEquals(listOf("see the flat") to emptyList<String>(), p.remove("bring the contract").page())
            assertEquals(listOf("bring the contract") to listOf("see the flat"), p.readOff("d", "see the flat").page())
            assertEquals(listOf("see the flat") to listOf("bring the contract"), p.readOff("d", "bring the contract").page())
        }
        assertEquals(listOf("bring the contract", "see the flat"), client(on("see the flat", "So ten on Saturday", ten, "c", minute = 5), contract, flat.copy(time = null)).page().first)
    }

    @Test
    fun whatWasPutBackIsOffAgainOnceALaterMessageSaysSo() {
        val p = client(flat.copy(call = "c")).readOff(null, "see the flat")
        assertEquals(emptyList<String>() to listOf("see the flat"), p.page())
        val back = p.remove("see the flat")
        assertEquals(listOf("see the flat") to emptyList<String>(), back.page())
        assertEquals(listOf("see the flat") to emptyList<String>(), back.readOff(null, "see the flat").page())
        assertEquals(emptyList<String>() to listOf("see the flat"), back.readOff(null, "see the flat", 5).page())
        // The next reading takes the old words from another message, sent before the user put it back.
        val told = p.copy(readTo = p.readTo + 120_000).remove("see the flat")
        assertEquals(listOf("see the flat") to emptyList<String>(), told.readOff(null, "see the flat", 1).page())
    }

    @Test
    fun whatWasTakenOffKeepsNoWordsOfACallThatIsGoneAndMovesWithTheChat() {
        val p = client(flat.copy(call = "c")).readOff(null, "see the flat")
        fun held(p: Client) = p.notes!!.flatMap { it.over } + p.settled.flatMap { it.note.over }
        assertEquals(listOf(1, 1), listOf(p, p.remove("see the flat")).map { held(it).size })
        assertEquals(listOf(0, 0), listOf(p, p.remove("see the flat")).map { held(ClientNotes.forget(it, "c")).size })
        val off = client(contract, photos).readOff("d", "bring the contract").notes!!.single { it.kind == NoteKind.OFF }
        val later = contract.line.copy(at = contract.line.at + 60_000)
        val moved = ClientNotes.moved(off, listOf(contract.line), listOf(later))
        assertEquals(listOf(later) to off.line, moved.over.map { it.note.line } to moved.line)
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
    private fun client(vararg notes: ClientNote) = Client("1", "Amara", upTo = upTo(notes.toList()), notes = notes.toList(), readTo = upTo(notes.toList()))
    private fun upTo(notes: List<ClientNote>) = notes.filter { it.call == null }.maxOfOrNull { it.line.at } ?: 0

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
