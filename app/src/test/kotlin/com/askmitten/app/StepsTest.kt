package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Test

class StepsTest {
    @Test
    fun firstStepsOnlyGrow() {
        assertEquals(0, Steps.shift(emptyList(), listOf("getting started")))
        assertEquals(0, Steps.shift(listOf("open Maps"), listOf("open Maps", "search Lagos")))
    }

    @Test
    fun aFullListMovesUpOne() {
        assertEquals(1, Steps.shift(listOf("a", "b", "c"), listOf("b", "c", "d")))
    }

    @Test
    fun theFirstRealStepReplacesTheFiller() {
        assertEquals(1, Steps.shift(listOf("getting started"), listOf("open Maps")))
    }

    @Test
    fun aRepeatedStepStillRisesInAtTheBottom() {
        assertEquals(1, Steps.shift(listOf("x", "a", "b"), listOf("a", "b", "a")))
    }

    @Test
    fun severalStepsAtOnceMoveUpByThatMany() {
        assertEquals(2, Steps.shift(listOf("a", "b", "c"), listOf("c", "d", "e")))
        assertEquals(3, Steps.shift(listOf("a", "b", "c"), listOf("d", "e", "f")))
    }
}
