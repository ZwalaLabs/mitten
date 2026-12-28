package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallNotesTest {
    private val answer = """
        seller | B
        1 | wants | a two bedroom flat | the two bedroom flat
        2 | promised | send the floor plan | send you the floor plan | open
        3 | promised | pay the deposit | pay the deposit on Monday | open
    """.trimIndent()

    private fun call(me: Set<Int>?, speakers: List<Int> = listOf(4, 1, 4)) = Call(
        "c", "file", null, "p", 60_000, 0, 1,
        listOf(CallPart(0, listOf("I saw the two bedroom flat", "I'll send you the floor plan", "And I'll pay the deposit on Monday").mapIndexed { i, t -> Said(0, 0, speakers[i], t) })), me, answer,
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
        assertEquals(setOf(4, 1), seller("2 | asked | x | y | open\nseller | A, B"))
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
}
