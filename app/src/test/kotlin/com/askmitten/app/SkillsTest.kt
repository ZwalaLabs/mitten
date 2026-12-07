package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SkillsTest {
    private val assets = File("src/main/assets")

    @Test
    fun parsesFrontmatterAndMetadata() {
        val s = Skills.parse(
            """
            ---
            name: clock-google
            description: Google Clock: alarms and timers.
            metadata:
              packages: com.google.android.deskclock
              aliases: clock, alarm,  wake me
              rom: any
            ---

            ## Fast paths
            body
            """.trimIndent(),
        )
        assertEquals("clock-google", s.name)
        assertEquals("Google Clock: alarms and timers.", s.description)
        assertEquals("com.google.android.deskclock", s.meta["packages"])
        assertEquals(listOf("clock", "alarm", "wake me"), s.list("aliases"))
        assertEquals("## Fast paths\nbody", s.body)
    }

    @Test
    fun rejectsBrokenCards() {
        assertThrows(IllegalArgumentException::class.java) { Skills.parse("name: x\n") }
        assertThrows(IllegalArgumentException::class.java) { Skills.parse("---\nname: x\n") }
        assertThrows(IllegalArgumentException::class.java) { Skills.parse("---\ndescription: y\n---\n") }
        assertThrows(IllegalArgumentException::class.java) { Skills.parse("---\nname: x\n  rom: any\n---\n") }
    }

    @Test
    fun bundledCardsMatchTheirFolders() {
        val dirs = File(assets, "skills").listFiles().orEmpty().filter { it.isDirectory }
        assertTrue(dirs.any { it.name == Skills.BASICS })
        for (d in dirs) assertEquals(d.name, Skills.parse(File(d, "SKILL.md").readText()).name)
    }

    @Test
    fun briefHoldsTheRulesThenTheBasicsOnce() {
        val agents = File(assets, "agent/AGENTS.md").readText()
        val basics = Skills.parse(File(assets, "skills/${Skills.BASICS}/SKILL.md").readText())
        val brief = Skills.compose(agents, basics)
        // mitten-run checks for this heading, and pi would read a brief that names an existing file as that file.
        assertTrue(brief.startsWith("# "))
        assertEquals(0, brief.indexOf(agents.trim()))
        assertEquals(0, brief.lastIndexOf(agents.trim()))
        assertEquals(1, Regex("# Skill: ${Skills.BASICS}").findAll(brief).count())
        assertTrue(brief.indexOf(agents.trim()) < brief.indexOf(basics.body))
        assertFalse(brief.contains(Memory.NOTE))
    }

    @Test
    fun memoriesComeLastInTheirOwnBlock() {
        val agents = File(assets, "agent/AGENTS.md").readText()
        val basics = Skills.parse(File(assets, "skills/${Skills.BASICS}/SKILL.md").readText())
        val brief = Skills.compose(agents, basics, memories = listOf(Memory.Item("m1", "i'm vegetarian", 1), Memory.Item("m2", "milk is Amul Taaza", 2)))
        assertTrue(brief.endsWith(Memory.CLOSE))
        // AGENTS.md names the tag too, so the block is the last one.
        assertTrue(brief.indexOf(basics.body) < brief.lastIndexOf(Memory.OPEN))
        assertTrue(brief.indexOf("milk is Amul Taaza") < brief.indexOf("i'm vegetarian"))
    }

    private fun skill(name: String, body: String = "body of $name", aliases: String = "") = Skills.Skill(
        name, "About $name.", mapOf("covers" to "things", "aliases" to aliases), body,
    )

    @Test
    fun fullMemoriesStayWithinTheirBudgetAndKeepTheCards() {
        val agents = File(assets, "agent/AGENTS.md").readText()
        val basics = Skills.parse(File(assets, "skills/${Skills.BASICS}/SKILL.md").readText())
        val clock = Skills.parse(File(assets, "skills/clock-google/SKILL.md").readText())
        val memories = (1..Memory.MAX).map { Memory.Item("m$it", "x".repeat(Memory.MAX_TEXT), it.toLong()) }
        val without = Skills.compose(agents, basics, listOf(entry(clock, matched = true)))
        val with = Skills.compose(agents, basics, listOf(entry(clock, matched = true)), memories)
        assertTrue(with.startsWith(without))
        assertTrue(with.length <= Skills.CAP + 2 + Memory.BUDGET)
        assertTrue(with.endsWith(Memory.CLOSE))
    }

    private fun entry(s: Skills.Skill, matched: Boolean = false) = Skills.Entry(s, s.name.uppercase(), "pkg.${s.name}", matched)

    @Test
    fun appCardsFollowTheFormat() {
        val dirs = File(assets, "skills").listFiles().orEmpty().filter { it.isDirectory && it.name != Skills.BASICS }
        assertTrue(dirs.isNotEmpty())
        for (d in dirs) {
            val s = Skills.parse(File(d, "SKILL.md").readText())
            assertTrue(d.name, s.body.length <= 1500)
            assertTrue(d.name, s.card().length <= Skills.CARD_MAX)
            assertTrue(d.name, s.packages.isNotEmpty() && s.covers.isNotEmpty() && s.verifiedOn.isNotEmpty())
            assertTrue(d.name, s.meta["rom"] in setOf("any", "coloros", "stock"))
            assertFalse(d.name, Regex("tapxy|\\btap\\s+'?\\d").containsMatchIn(s.body))
        }
    }

    // Cards serve both engines, and the in-app one runs nothing but phone commands.
    @Test
    fun everyFastPathIsAPhoneCommandForBothEngines() {
        val cards = File(assets, "skills").listFiles().orEmpty().filter { it.isDirectory }
        var lines = 0
        for (d in cards) {
            val body = File(d, "SKILL.md").readText()
            for (block in Regex("```[A-Za-z]*\\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(body)) {
                for (l in block.groupValues[1].lines().filter { it.isNotBlank() }) {
                    assertTrue("${d.name}: $l", l.startsWith("phone "))
                    assertTrue("${d.name}: $l", PhoneCommand.parse(l) is PhoneCommand.Call.Route)
                    // pi's bash would expand these, and the in-app loop passes them on as text: $ outside single quotes, globs and ~ outside any.
                    val unsingle = l.replace(Regex("'[^']*'"), "")
                    assertFalse("${d.name}: $l", unsingle.contains('$') || unsingle.contains('`'))
                    val bare = unsingle.replace(Regex("\"(\\\\.|[^\"\\\\])*\""), "")
                    assertFalse("${d.name}: $l", Regex("[*?\\[~]").containsMatchIn(bare))
                    lines++
                }
            }
            assertFalse(d.name, Regex("\\$\\(|\\${"$"}HOME|~/|\\bcurl\\b|\\bgetprop\\b|\\bam start\\b").containsMatchIn(body))
        }
        assertTrue(lines > 10)
    }

    @Test
    fun addedCardsGoInOnceAfterTheBasics() {
        val agents = File(assets, "agent/AGENTS.md").readText()
        val basics = Skills.parse(File(assets, "skills/${Skills.BASICS}/SKILL.md").readText())
        val clock = Skills.parse(File(assets, "skills/clock-google/SKILL.md").readText())
        val brief = Skills.compose(agents, basics, listOf(entry(clock, matched = true)))
        assertTrue(brief.length <= Skills.CAP)
        assertEquals(brief.indexOf(clock.body), brief.lastIndexOf(clock.body))
        assertTrue(brief.indexOf(basics.body) < brief.indexOf("# Skill: clock-google"))
        assertFalse(brief.contains("# More skills"))
    }

    @Test
    fun overTheCapCardsFallBackToIndexLinesThatDropOldestFirst() {
        val base = "# Rules"
        val basics = skill(Skills.BASICS)
        val a = skill("a", "A".repeat(900))
        val b = skill("b", "B".repeat(900))
        val c = skill("c", "C".repeat(900))
        val entries = listOf(entry(a), entry(b), entry(c, matched = true))
        val fixed = Skills.compose(base, basics).length

        val roomy = Skills.compose(base, basics, entries, cap = 100_000)
        assertTrue(roomy.indexOf("CCC") < roomy.indexOf("AAA") && roomy.indexOf("AAA") < roomy.indexOf("BBB"))

        val tight = Skills.compose(base, basics, entries, cap = fixed + 1500)
        assertTrue(tight.contains("CCC"))
        assertFalse(tight.contains("AAA") || tight.contains("BBB"))
        assertTrue(tight.contains("`phone skill a`") && tight.contains("`phone skill b`"))

        val tighter = Skills.compose(base, basics, entries, cap = fixed + 1060)
        assertTrue(tighter.contains("CCC"))
        assertFalse(tighter.contains("`phone skill a`"))
        assertTrue(tighter.contains("`phone skill b`"))

        val none = Skills.compose(base, basics, entries, cap = fixed)
        assertTrue("the first task-matched card is never dropped", none.contains("CCC"))
        assertFalse(none.contains("phone skill"))
    }

    @Test
    fun matchesTheTaskByWordNotBySubstring() {
        val clock = skill("clock-google", aliases = "clock, alarm, wake me")
        assertTrue(Skills.matches("Which ALARMS are on?", clock, "Clock"))
        assertTrue(Skills.matches("wake me at 7", clock, "Clock"))
        assertFalse(Skills.matches("open the calarm app", clock, "Clock"))
        assertFalse(Skills.matches("", clock, "Clock"))
    }

    @Test
    fun stockCardsSkipPhonesWithTheirOwnSkin() {
        assertTrue(Skills.romFits("stock", "Google"))
        assertTrue(Skills.romFits("stock", "Nothing"))
        assertFalse(Skills.romFits("stock", "OPPO"))
        assertFalse(Skills.romFits("stock", "samsung"))
        assertTrue(Skills.romFits("coloros", "realme"))
        assertFalse(Skills.romFits("coloros", "Google"))
        assertTrue(Skills.romFits("any", "samsung"))
    }

    @Test
    fun aSecondFullCardNeverPushesOutAnIndexLine() {
        val base = "# Rules"
        val basics = skill(Skills.BASICS)
        val matched = skill("m", "M".repeat(900))
        val others = (1..5).map { skill("s$it", "S$it".repeat(450)) }
        val entries = others.map { entry(it) } + entry(matched, matched = true)
        val fixed = Skills.compose(base, basics).length
        val brief = Skills.compose(base, basics, entries, cap = fixed + 1900)
        assertTrue(brief.contains("MMM"))
        for (o in others) assertTrue(o.name, brief.contains("`phone skill ${o.name}`"))
        assertFalse(brief.contains("S1S1"))
    }

    @Test
    fun stockMatchesTheMakersFirstWordAndRomProperties() {
        assertFalse(Skills.romFits("stock", "INFINIX MOBILITY LIMITED"))
        assertFalse(Skills.romFits("stock", "TECNO MOBILE LIMITED"))
        assertFalse(Skills.romFits("stock", "ZTE"))
        assertFalse(Skills.romFits("stock", "LGE"))
        assertTrue(Skills.romFits("stock", "motorola"))
        assertFalse(Skills.romFits("stock", "Google") { if (it == "ro.miui.ui.version.name") "V14" else "" })
        assertTrue(Skills.romFits("coloros", "Google") { if (it == "ro.build.version.opporom") "V7.1" else "" })
    }

    @Test
    fun darkModeOnMyPhoneLoadsSettingsNotTheDialer() {
        val assetsSkill = { n: String -> Skills.parse(File(assets, "skills/$n/SKILL.md").readText()) }
        val dialer = assetsSkill("dialer-google")
        val settings = assetsSkill("settings-pixel")
        val task = "turn on dark mode on my phone"
        val entries = listOf(
            Skills.Entry(dialer, "Phone", "com.google.android.dialer", Skills.score(task, dialer, "Phone")),
            Skills.Entry(settings, "Settings", "com.android.settings", Skills.score(task, settings, "Settings")),
        )
        assertEquals(0, entries[0].score)
        val agents = File(assets, "agent/AGENTS.md").readText()
        val basics = Skills.parse(File(assets, "skills/${Skills.BASICS}/SKILL.md").readText())
        val roomForOne = Skills.compose(agents, basics).length + settings.card().length + 300
        val brief = Skills.compose(agents, basics, entries, cap = roomForOne)
        assertTrue(brief.contains(settings.body))
        assertFalse(brief.contains(dialer.body))
    }

    @Test
    fun anAliasHitBeatsALabelHitAndLongerBeatsShorter() {
        val a = skill("a", aliases = "call")
        val b = skill("b", aliases = "missed call")
        assertTrue(Skills.score("any missed call today", b, "B") > Skills.score("any missed call today", a, "A"))
        assertTrue(Skills.score("open chrome", skill("x", aliases = "chrome"), "Y") > Skills.score("open chrome", skill("y"), "Chrome"))
    }
}
