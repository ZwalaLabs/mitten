package com.askmitten.app

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallFileTest {
    private val at = LocalDateTime.of(2026, 12, 28, 10, 30)

    private fun reads(file: String, who: String, time: LocalDateTime = at) = assertEquals(CallFile.Named(who, time), CallFile.read(file))

    @Test
    fun readsWhoAndWhenFromAName() {
        reads("Kenji Sato-2612281030.amr", "Kenji Sato")
        reads("Kenji Sato-2612281030-1.amr", "Kenji Sato")
        reads("Lucía Anne-Marie-2612281030.amr", "Lucía Anne-Marie")
        reads("Dr. Amara-2612281030", "Dr. Amara")
        reads("प्रिया-2612281030.amr", "प्रिया")
        reads("+5511987654321-2612281030.amr", "+5511987654321")
        reads("Call recording Mei Lin_261228_103005.m4a", "Mei Lin", at.withSecond(5))
        reads("Tomás(0123456789)_20261228103005.mp3", "Tomás", at.withSecond(5))
    }

    @Test
    fun aNameThatHoldsNoDateIsNotGuessedAt() {
        assertNull(CallFile.read("Arjun-9876543210.amr"))
        assertNull(CallFile.read("Arjun-2602301030.amr"))
        assertNull(CallFile.read("-2612281030.amr"))
        assertNull(CallFile.read("recording.m4a"))
    }

    @Test
    fun onlyCallFoldersCount() {
        for (f in listOf("Music/Recordings/Call Recordings/", "Recordings/Call/", "Call/", "MIUI/sound_recorder/call_rec/", "Sounds/CallRecord/")) assertTrue(f, CallFile.inFolder(f))
        for (f in listOf("Music/", "Music/Calling All Hearts/", "Recordings/", "Music/Recall/")) assertFalse(f, CallFile.inFolder(f))
    }

    // The call ran from 10:30:20 to 10:34:00.
    private fun ofCall(file: String, written: LocalDateTime): Boolean {
        val zone = ZoneId.of("Asia/Tokyo")
        fun ms(t: LocalDateTime) = CallFile.millis(t, zone)
        return CallFile.ofCall(file, ms(written), ms(at.withSecond(20)), ms(at.withMinute(34)), zone)
    }

    @Test
    fun aRecordingBelongsToTheCallItWasWrittenDuring() {
        val end = at.withMinute(34)
        assertTrue(ofCall("Kenji Sato-2612281030.amr", end))
        assertTrue(ofCall("Kenji Sato-2612281030.amr", end.plusSeconds(4)))
        assertTrue(ofCall("Call recording Mei Lin_261228_103023.m4a", end))
        assertTrue(ofCall("Call recording Mei Lin_261228_103402.m4a", end.plusSeconds(2)))
        assertTrue(ofCall("recording.m4a", end))
        // An earlier call, one that ended in the minute this one began, a later one, and an old one touched since.
        assertFalse(ofCall("Kenji Sato-2612280930.amr", at.withHour(9).withMinute(40)))
        assertFalse(ofCall("Kenji Sato-2612281030.amr", at.withSecond(15)))
        assertFalse(ofCall("recording.m4a", at.withSecond(15)))
        assertFalse(ofCall("Kenji Sato-2612281035.amr", end.plusMinutes(3)))
        assertFalse(ofCall("Kenji Sato-2612271030.amr", end))
    }

    @Test
    fun skipsRecordingsWithNothingOnThem() {
        assertTrue(CallFile.empty(42, 0))
        assertTrue(CallFile.empty(5_000, 2_999))
        assertTrue(CallFile.empty(42, 60_000))
        assertFalse(CallFile.empty(5_000, 3_000))
    }
}
