package com.askmitten.app

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SchedulesTest {
    private val now = LocalDateTime.of(2026, 12, 8, 2, 30, 59, 800_000_000)

    @Test
    fun relativeTimesCountFromNowToTheSecond() {
        val two = Schedules.later("+2m", now)!!
        assertEquals(LocalDate.of(2026, 12, 8), two.date)
        assertEquals(LocalTime.of(2, 32, 59), two.time)
        assertEquals(LocalTime.of(3, 30, 59), Schedules.later("once +1h", now)!!.time)
        assertEquals(LocalDate.of(2026, 12, 9), Schedules.later("+22h", now)!!.date)
        assertNull(Schedules.later("+0m", now))
        assertNull(Schedules.later("10m", now))
        assertNull(Schedules.later("18:00", now))
    }

    @Test
    fun aSavedSpecKeepsItsSeconds() {
        val w = Schedules.parse("once 2026-12-08 2:32:59") as Schedules.When.Once
        assertEquals(LocalTime.of(2, 32, 59), w.time)
        assertEquals(LocalTime.of(18, 0), (Schedules.parse("once 18:00") as Schedules.When.Once).time)
    }
}
