package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RunLogTest {
    private fun entry(i: Int, start: Long = i.toLong(), proc: String = "p", end: Long? = start + 1) =
        RunEntry("r$i", "task $i", RunSource.USER, null, start, end, if (end == null) null else RunOutcome.DONE, proc = proc)

    @Test
    fun keepsTheNewestFifty() {
        var l = emptyList<RunEntry>()
        for (i in 1..60) l = RunLog.add(l, entry(i))
        assertEquals(RunLog.MAX, l.size)
        assertEquals("r60", l.first().id)
        assertEquals("r11", l.last().id)
    }

    @Test
    fun ordersNewestFirstWhateverTheInsertOrder() {
        var l = emptyList<RunEntry>()
        for (i in listOf(3, 1, 2)) l = RunLog.add(l, entry(i))
        assertEquals(listOf("r3", "r2", "r1"), l.map { it.id })
    }

    @Test
    fun addingTheSameIdReplacesIt() {
        val l = RunLog.add(RunLog.add(emptyList(), entry(1)), entry(1).copy(task = "again"))
        assertEquals(1, l.size)
        assertEquals("again", l.single().task)
    }

    @Test
    fun repairClosesEntriesFromAnotherProcess() {
        val open = entry(1, proc = "old", end = null)
        val l = RunLog.repair(listOf(open), proc = "new", live = "r1")
        assertEquals(RunOutcome.DIDNT_FINISH, l.single().outcome)
        assertEquals(open.start, l.single().end)
        assertEquals(RunLog.LOST, l.single().result)
    }

    @Test
    fun repairClosesAnOpenEntryThatIsNotTheLiveRun() {
        val l = RunLog.repair(listOf(entry(1, proc = "p", end = null)), proc = "p", live = null)
        assertEquals(RunOutcome.DIDNT_FINISH, l.single().outcome)
    }

    @Test
    fun repairLeavesTheLiveRunAndClosedEntriesAlone() {
        val live = entry(2, proc = "p", end = null)
        val done = entry(1)
        val l = RunLog.repair(listOf(live, done), proc = "p", live = "r2")
        assertNull(l[0].end)
        assertEquals(done, l[1])
    }

    @Test
    fun finishAfterRepairStillWins() {
        val repaired = RunLog.repair(listOf(entry(1, proc = "p", end = null)), "p", null)
        val l = RunLog.update(repaired, "r1") { RunLog.finish(it, RunOutcome.STOPPED, "Stopped.", 7) }
        assertEquals(RunOutcome.STOPPED, l.single().outcome)
        assertEquals("Stopped.", l.single().result)
    }

    @Test
    fun repairTouchesOnlyTheIdsItWasGiven() {
        val l = RunLog.repair(listOf(entry(2, end = null), entry(1, end = null)), "p", live = null, only = setOf("r1"))
        assertNull(l[0].end)
        assertEquals(RunOutcome.DIDNT_FINISH, l[1].outcome)
    }

    @Test
    fun repairEndsAtTheLastStep() {
        val e = RunLog.step(entry(1, start = 10, end = null), RunStep("opened Blinkit", at = 40))
        assertEquals(40L, RunLog.repair(listOf(e), "p", null).single().end)
    }

    @Test
    fun theStepCapKeepsWhatYouWereAsked() {
        var e = RunLog.step(entry(1, end = null), RunStep("asked you: order milk? · you said yes", asked = true))
        for (i in 1..45) e = RunLog.step(e, RunStep("step $i"))
        val steps = e.steps!!
        assertEquals(RunLog.MAX_STEPS, steps.size)
        assertTrue(steps.first().asked)
        assertEquals("step 7", steps[1].text)
        assertEquals("step 45", steps.last().text)
    }

    @Test
    fun aClosedRunIsNotClosedAgain() {
        val l = RunLog.update(listOf(entry(1)), "r1") { RunLog.finish(it, RunOutcome.STOPPED, "Stopped.", 9) }
        assertEquals(RunOutcome.DONE, l.single().outcome)
    }

    @Test
    fun stepsAreCappedKeepingTheLatestAndSkipRepeats() {
        var e = entry(1, end = null)
        for (i in 1..RunLog.MAX_STEPS + 5) {
            e = RunLog.step(e, RunStep("step $i"))
            e = RunLog.step(e, RunStep("step $i"))
        }
        assertEquals(RunLog.MAX_STEPS, e.steps!!.size)
        assertEquals("step ${RunLog.MAX_STEPS + 5}", e.steps!!.last().text)
        assertEquals("step 6", e.steps!!.first().text)
    }

    @Test
    fun anEntryWithoutStepsKeepsNone() {
        val e = RunLog.step(entry(1).copy(steps = null), RunStep("opened Blinkit"))
        assertNull(e.steps)
    }

    @Test
    fun firstSentence() {
        assertEquals("Ordered 1 L Amul Taaza for ₹64, cash on delivery.", RunLog.firstSentence("Ordered 1 L Amul Taaza for ₹64, cash on delivery. Blinkit says 9 minutes."))
        assertEquals("alarm set for 6.15 am", RunLog.firstSentence("alarm set for 6.15 am"))
        assertTrue(RunLog.firstSentence("x".repeat(200)).length <= 80)
    }
}
