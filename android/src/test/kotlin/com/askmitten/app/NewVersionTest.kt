package com.askmitten.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewVersionTest {
    @Test
    fun comparesVersionsAsNumbers() {
        assertTrue(NewVersion.newer("0.0.10", "0.0.9"))
        assertTrue(NewVersion.newer("0.1.0", "0.0.12"))
        assertTrue(NewVersion.newer("1.0.0", "0.9.9"))
        assertFalse(NewVersion.newer("0.0.9", "0.0.10"))
        assertFalse(NewVersion.newer("0.9.9", "1.0.0"))
        assertFalse(NewVersion.newer("0.0.2", "0.0.2"))
        for (odd in listOf("", "null", "0.0", "0.0.3-beta", "v0.0.3", "99999999999.0.0")) assertFalse(odd, NewVersion.newer(odd, "0.0.2"))
    }
}
