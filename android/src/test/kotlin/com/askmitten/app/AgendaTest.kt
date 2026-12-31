package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class AgendaTest {
    private val friday = LocalDate.of(2027, 1, 8)
    private val west = ZoneId.of("America/Los_Angeles")
    private val east = ZoneId.of("Asia/Tokyo")

    private fun timed(zone: ZoneId, from: LocalDateTime, to: LocalDateTime, status: Int? = null, mine: Int? = null) =
        Agenda.Event(from.atZone(zone).toInstant().toEpochMilli(), to.atZone(zone).toInstant().toEpochMilli(), false, status, mine)

    private fun Agenda.Event.days(zone: ZoneId) = (-2L..2L).map { friday.plusDays(it) }.filter { on(it, it, zone) }.map { it.dayOfMonth }

    @Test
    fun anAllDayEventIsOnItsOwnDayInEveryZone() {
        val e = Agenda.Event(friday.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), friday.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(), true)
        for (zone in listOf(west, east)) {
            assertEquals(listOf(8), e.days(zone))
            assertEquals("Fri 8 Jan, all day", e.time(zone))
        }
    }

    @Test
    fun aLateNightEventIsOnBothDaysAndOneEndingAtMidnightOnlyOnTheFirst() {
        for (zone in listOf(west, east)) {
            val late = timed(zone, friday.atTime(23, 30), friday.plusDays(1).atTime(1, 0))
            assertEquals(listOf(8, 9), late.days(zone))
            assertEquals("Fri 8 Jan 23:30 to Sat 9 Jan 01:00", late.time(zone))
            assertEquals(listOf(8), timed(zone, friday.atTime(22, 0), friday.plusDays(1).atStartOfDay()).days(zone))
        }
    }

    @Test
    fun onlyACancelledOrDeclinedEventDoesNotCount() {
        fun counts(status: Int?, mine: Int?) = timed(east, friday.atTime(10, 0), friday.atTime(11, 0), status, mine).days(east) == listOf(8)
        assertEquals(listOf(true, true, true, false), listOf(null, 0, 1, 2).map { counts(it, null) })
        assertEquals(listOf(true, true, true, false, true, true), listOf(null, 0, 1, 2, 3, 4).map { counts(null, it) })
    }
}
