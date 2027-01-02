package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallNotesTest {
    private val answer = """
        seller | B
        1 | wants | a two bedroom flat | the two bedroom flat
        2 | promised | send the floor plan | none | none | open | send you the floor plan
        3 | promised | pay the deposit | none | none | open | pay the deposit on Monday
    """.trimIndent()

    private fun call(me: Set<Int>?, speakers: List<Int> = listOf(4, 1, 4)) = Call(
        "c", "file", null, "p", 60_000, 0, 1,
        listOf("I saw the two bedroom flat", "I'll send you the floor plan", "And I'll pay the deposit on Monday").mapIndexed { i, t -> Said(0, 0, speakers[i], t) }, me, answer,
    )

    @Test
    fun theSideOfAnItemIsThatOfWhoeverSaidIt() {
        fun kinds(me: Set<Int>?) = CallNotes.notes(call(me)).map { it.kind to it.what }
        assertEquals(listOf(NoteKind.WAIT to "pay the deposit", NoteKind.OWE to "send the floor plan", NoteKind.WANTS to "a two bedroom flat"), kinds(setOf(1)))
        assertEquals(listOf(NoteKind.OWE to "pay the deposit", NoteKind.WAIT to "send the floor plan"), kinds(setOf(4)))
        assertEquals(emptyList<Any>(), kinds(null))
    }

    @Test
    fun oneVoiceThatIsBothPeopleGivesItemsNoSide() {
        val one = call(null, listOf(0, 0, 0))
        assertEquals(listOf(NoteKind.OPEN to "pay the deposit", NoteKind.OPEN to "send the floor plan", NoteKind.WANTS to "a two bedroom flat"), CallNotes.notes(one.copy(both = true)).map { it.kind to it.what })
        assertEquals(listOf(true, false, false), listOf(one, one.copy(both = true), one.copy(answer = "seller | not sure\nnone")).map(CallNotes::asks))
    }

    @Test
    fun theSellerIsKnownOnlyWhenTheAnswerNamesASpeaker() {
        fun seller(said: String) = CallNotes.seller(said, call(null))
        assertEquals(setOf(4), seller("Seller | A"))
        assertEquals(setOf(1), seller("**seller** | b."))
        assertEquals(setOf(4), seller("1 | A\n2 | wants | a flat | the two bedroom flat"))
        assertEquals(setOf(4, 1), seller("2 | asked | x | none | none | open | y\nseller | A, B"))
        listOf("seller | not sure", "seller | C", "seller |", "A is the seller", "2 | promised | a | b | open").forEach { assertNull(it, seller(it)) }
    }

    @Test
    fun oneSourceReadAgainLeavesTheOthersItems() {
        fun note(what: String, at: Long, call: String?) = ClientNote(NoteKind.OWE, what, "q", ChatLine(at, true, what), call)
        val old = listOf(note("a", 3, null), note("b", 2, "c1"), note("c", 1, "c2"))
        assertEquals(listOf("new", "b", "c"), ClientNotes.merged(old, listOf(note("new", 9, null)), null).map { it.what })
        assertEquals(listOf("a", "new", "c"), ClientNotes.merged(old, listOf(note("new", 2, "c1")), "c1").map { it.what })
        assertEquals(listOf("a", "c"), ClientNotes.merged(old, emptyList(), "c1").map { it.what })
    }

    private val twoOnOneLine = """
        seller | B
        2 | promised | send the floor plan | none | none | open | send you the floor plan tonight
        2 | promised | ask about the kitchen | none | none | open | ask about the kitchen
        4 | promised | send the floor plan | none | none | open | send you the floor plan tonight
    """.trimIndent()

    private fun told(me: Set<Int>?) = Call("c", "file", null, "p", 60_000, 0, 1, listOf(
        Said(0, 1, 4, "Is it still free?"), Said(1_000, 2, 1, "I'll send you the floor plan tonight and ask about the kitchen"),
        Said(3_000, 4, 4, "Thanks"), Said(5_000, 6, 1, "I'll send you the floor plan tonight and ask about the kitchen"),
    ), me, twoOnOneLine)

    private fun client(notes: List<ClientNote>) = Client("p", "Kenji", upTo = 1, notes = notes)

    @Test
    fun whatIsSettledOnACallStaysAwayWhoeverTheUserIs() {
        val all = CallNotes.notes(told(setOf(1)))
        val plan = all.single { it.what == "send the floor plan" && it.line.at == 61_000L }
        val p = ClientNotes.settle(client(all), plan, done = true)
        assertEquals(all - plan, p.notes)
        for (now in listOf(told(setOf(1)), told(setOf(4)), told(setOf(1, 4)), told(emptySet()), told(null).copy(both = true)))
            assertEquals(listOf("send the floor plan" to 65_000L, "ask about the kitchen" to 61_000L), ClientNotes.left(CallNotes.notes(now), p.settled).map { it.what to it.line.at })
        assertEquals(3, ClientNotes.left(CallNotes.notes(told(setOf(1)).copy(id = "d")), p.settled).size)
        assertEquals(all.toSet(), ClientNotes.putBack(p, p.settled.single()).notes!!.toSet())
    }

    @Test
    fun whatIsRemovedFromACallStaysAwayOnlyOnThatSide() {
        val all = CallNotes.notes(told(setOf(1)))
        val plan = all.single { it.what == "send the floor plan" && it.line.at == 61_000L }
        val p = ClientNotes.settle(client(all), plan, done = false)
        fun left(call: Call) = ClientNotes.left(CallNotes.notes(call), p.settled).size
        assertEquals(listOf(2, 3, 3), listOf(told(setOf(1)), told(setOf(4)), told(null).copy(both = true)).map(::left))
    }

    @Test
    fun aCallAndAChatDontSettleEachOther() {
        val line = ChatLine(60_000, true, "I'll send you the floor plan")
        val (chat, call) = listOf(null, "c").map { ClientNote(NoteKind.OWE, "send the floor plan", "send you the floor plan", line, it) }
        assertEquals(listOf(call), ClientNotes.settle(client(listOf(chat, call)), chat, done = true).notes)
        assertEquals(listOf(chat), ClientNotes.settle(client(listOf(chat, call)), call, done = true).notes)
        assertEquals(call, ClientNotes.moved(call, listOf(line), listOf(line.copy(at = 0))))
    }

    @Test
    fun settlingOneOfManyKeepsAllTheOthers() {
        val many = (1..12).map { ClientNote(NoteKind.OWE, "item $it", "item number $it", ChatLine(it.toLong(), true, "item number $it"), if (it > 6) "c" else null) }
        assertEquals(many.drop(1), ClientNotes.settle(client(many), many[0], done = true).notes)
    }

    @Test
    fun aPromiseToCallIsDoneOnlyByWordsFromTheCall() {
        val open = listOf("call tomorrow", "call the bank").mapIndexed { i, w -> ClientNote(NoteKind.OWE, w, w, ChatLine(i.toLong(), true, w)) }
        fun kept(said: String) = CallNotes.kept(said, open, call(null)).map { it.what }
        assertEquals(listOf("call tomorrow"), kept("1 | the seller phones the client | nothing | kept | send you the floor plan\n2 | the seller phones the bank | a loan | open | none"))
        listOf(
            "1 | the seller phones the client | nothing | kept | send you the contract",
            "1 | the seller phones the client | nothing | kept | flat",
            "1 | the seller phones the client | nothing | kept | none",
            "1 | the seller phones the client | nothing | kept",
            "1 | the seller phones the client | nothing | open | send you the floor plan",
            "3 | the seller phones the client | nothing | kept | send you the floor plan",
            "none",
        ).forEach { assertEquals(it, emptyList<String>(), kept(it)) }
    }

    @Test
    fun aCallKeepsOnlyWhatWasPromisedBeforeIt() {
        fun note(what: String, at: Long, call: String? = null) = ClientNote(NoteKind.OWE, what, what, ChatLine(at, true, what), call)
        val timed = call(null).copy(id = "timed", at = 10)
        val shared = call(null).copy(id = "shared", at = null, added = 90_000)
        val open = listOf(note("before", 59_999), note("after", 60_000), note("on it", 1, "c"), note("on one before", 11, "timed"), note("on one without a time", 11, "shared"), note("budget", 1).copy(kind = NoteKind.BUDGET))
        fun before(call: Call) = CallNotes.before(open, call, listOf(call(null), timed, shared)).map { it.what }
        assertEquals(listOf("before", "on one before"), before(call(null)))
        assertEquals(emptyList<String>(), before(shared))
    }

    @Test
    fun aPromiseACallKeptComesBackWithUndoAndStaysAwayWithout() {
        val note = ClientNote(NoteKind.OWE, "call tomorrow", "I'll call you", ChatLine(1, true, "I'll call you"))
        val p = ClientNotes.settle(client(listOf(note)), note, done = true, by = "c")
        assertEquals(emptyList<ClientNote>(), ClientNotes.left(listOf(note.copy(what = "ring them")), p.settled))
        assertEquals("c", p.settled.single().by)
        assertEquals(client(listOf(note)), ClientNotes.putBack(p, p.settled.single()))
        val two = listOf("call tomorrow", "ring about the keys").map { ClientNote(NoteKind.OWE, it, it, ChatLine(1, true, "call tomorrow and ring about the keys")) }
        val both = two.fold(client(two)) { q, n -> ClientNotes.settle(q, n, done = true, by = "c") }
        assertEquals(emptyList<ClientNote>() to 2, both.notes to both.settled.size)
        assertEquals(two.toSet() to 0, both.settled.fold(both) { q, s -> ClientNotes.putBack(q, s.note) }.let { it.notes.orEmpty().toSet() to it.settled.size })
    }
}
