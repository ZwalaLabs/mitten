package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PeopleTest {
    private fun client(name: String, at: Long, vararg open: Pair<NoteKind, String>) =
        Client(name, name, upTo = at, notes = open.map { (kind, what) -> ClientNote(kind, what, what, ChatLine(at, kind == NoteKind.OWE, what)) })

    private fun note(vararg all: Client) = People(all.toList()).note()?.let { (title, text) -> title to text.removePrefix("\u200e") }

    private val mei = client("Mei Tanaka", 9, NoteKind.OWE to "send the floor plan", NoteKind.WAIT to "pick a day")
    private val tomas = client("Tomás Rivera", 8, NoteKind.OWE to "book a viewing for Saturday.")
    private val kenji = client("Kenji Mori", 7, NoteKind.WAIT to "decide on the balcony flat")
    private val lucia = client("Lucía Fernández", 6, NoteKind.WAIT to "is the lease signed?")
    private val aisha = client("Aisha Khan", 5, NoteKind.WANTS to "a flat with a garden")

    @Test
    fun theNoteNamesTwoPeopleWithOneThingEachThenTheFollowUps() {
        assertNull(note())
        assertNull(note(aisha))
        assertEquals("Pending with Mei" to "Mei: send the floor plan.", note(mei, aisha))
        assertEquals(
            "Pending with Mei and Tomás" to "Mei: send the floor plan. Tomás: book a viewing for Saturday.\nFollow up with Kenji and Lucía.",
            note(lucia, kenji, tomas, mei, aisha),
        )
        assertEquals("Follow up with Kenji and Lucía" to "Kenji: decide on the balcony flat. Lucía: is the lease signed?", note(kenji, lucia))
    }

    @Test
    fun moreThanTwoPeopleAreCounted() {
        val owed = listOf("Amara", "Priya", "Arjun").mapIndexed { i, n -> client(n, i.toLong(), NoteKind.OWE to "call back") }
        val asked = listOf("Leila", "Mateo").map { client(it, 1, NoteKind.WAIT to "pay the deposit") }
        assertEquals(
            "Pending with 5 people" to "Mei: send the floor plan. Tomás: book a viewing for Saturday.\nFollow up with 4 people.",
            note(mei, tomas, kenji, lucia, *owed.toTypedArray(), *asked.toTypedArray()),
        )
    }
}
