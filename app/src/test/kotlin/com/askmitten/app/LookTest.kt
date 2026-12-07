package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

class LookTest {
    private fun channel(c: Int): Double {
        val v = c / 255.0
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun luminance(c: Int) = 0.2126 * channel(c shr 16 and 0xFF) + 0.7152 * channel(c shr 8 and 0xFF) + 0.0722 * channel(c and 0xFF)

    private fun ratio(a: Int, b: Int): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun light(n: String) = Look.TONES.getValue(n).light
    private fun dark(n: String) = Look.TONES.getValue(n).dark

    // The pairs and ratios app.md lists as checked; each must still hold to the rounding the doc uses.
    private fun check(fg: Int, bg: Int, atLeast: Double, what: String) {
        val r = ratio(fg, bg)
        assertTrue("$what is %.2f:1, doc says %.1f:1".format(r, atLeast), r >= atLeast - 0.05)
    }

    @Test
    fun lightPairsFromTheDoc() {
        check(light("soft"), light("paper"), 5.3, "soft on paper")
        check(light("soft"), light("well"), 4.7, "soft on well")
        check(light("soft"), light("card"), 5.8, "soft on card")
        check(light("soft"), light("peach"), 4.9, "soft on peach")
        check(light("ember"), light("paper"), 5.8, "ember on paper")
        check(light("ember"), light("peach"), 5.3, "ember on peach")
        check(light("good"), light("card"), 5.1, "good on card")
        check(light("face"), light("accent"), 6.0, "face on accent")
    }

    @Test
    fun darkPairsFromTheDoc() {
        check(dark("soft"), dark("card"), 6.3, "dark soft on card")
        check(dark("ember"), dark("peach"), 8.5, "dark ember on peach")
        check(dark("face"), dark("accent"), 6.0, "face on accent in dark")
    }

    @Test
    fun everyTextTokenReadsOnEverySurfaceInBothThemes() {
        for (tone in listOf<(String) -> Int>(::light, ::dark)) {
            for (fg in listOf("ink", "soft", "ember")) for (bg in listOf("paper", "card", "well", "peach")) {
                check(tone(fg), tone(bg), 4.5, "$fg on $bg")
            }
            check(tone("good"), tone("card"), 4.5, "good on card")
            check(tone("paper"), tone("ink"), 4.5, "primary button label")
        }
    }

    @Test
    fun skyText() {
        Look.skyDay.forEach { check(light("face"), it, 7.6, "face on the day sky") }
        Look.skyNight.forEach { check(Look.moon, it, 8.6, "text on the night sky") }
    }

    @Test
    fun faceAndAccentDoNotFlip() {
        assertEquals(light("face"), dark("face"))
        assertEquals(light("accent"), dark("accent"))
        assertEquals(light("cheek"), dark("cheek"))
    }

    @Test
    fun windowBackgroundsMatchPaper() {
        fun paper(dir: String) = Regex("<color name=\"paper\">(#[0-9A-Fa-f]{6})</color>").find(File("src/main/res/$dir/colors.xml").readText())!!.groupValues[1]
        assertEquals(light("paper"), Look.hex(paper("values")))
        assertEquals(dark("paper"), Look.hex(paper("values-night")))
    }

    @Test
    fun nightSkyHours() {
        assertTrue(Look.night(20))
        assertTrue(Look.night(4))
        assertTrue(!Look.night(5) || Look.dark)
        assertTrue(!Look.night(19) || Look.dark)
    }
}
