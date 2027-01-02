package com.askmitten.app

import com.askmitten.app.PhoneCommand.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// Commands taken from the recorded pi transcripts (2026-12-05) and from AGENTS.md and the bundled cards.
class PhoneCommandTest {
    private fun route(cmd: String) = PhoneCommand.parse(cmd) as Call.Route

    private fun rejected(cmd: String): String = assertThrows(PhoneCommand.Rejected::class.java) { PhoneCommand.parse(cmd) }.message.orEmpty()

    @Test
    fun singleCommandsFromTranscriptsMapLikePhone() {
        assertEquals(Call.Route("/tap", listOf("sel" to "3")), route("phone tap 3"))
        assertEquals(Call.Route("/open", listOf("app" to "Clock")), route("phone open Clock"))
        assertEquals(Call.Route("/screen", emptyList()), route("phone screen"))
        assertEquals(Call.Route("/swipe", listOf("dir" to "up")), route("phone swipe up"))
        assertEquals(Call.Route("/scroll", listOf("sel" to "About phone")), route("phone scroll to \"About phone\""))
        assertEquals(Call.Route("/scroll", listOf("sel" to "About phone")), route("phone scroll to About phone"))
        assertEquals(Call.Route("/scroll", listOf("sel" to "15")), route("phone scroll to 15"))
        assertEquals(Call.Route("/scroll", listOf("sel" to "")), route("phone scroll down"))
        assertEquals(Call.Route("/key", listOf("k" to "back")), route("phone back"))
        assertEquals(Call.Route("/key", listOf("k" to "notifications")), route("phone notifications"))
        assertEquals(Call.Route("/key", listOf("k" to "enter")), route("phone key enter"))
        assertEquals(Call.Route("/tapxy", listOf("x" to "360", "y" to "1100")), route("phone tapxy 360 1100"))
        assertEquals(Call.Route("/type", listOf("sel" to "7", "text" to "5551234")), route("phone type 7 \"5551234\""))
        assertEquals(Call.Route("/notifs", listOf("n" to "30")), route("phone notifs"))
    }

    @Test
    fun replyTakesTheChatThenTheText() {
        assertEquals(Call.Route("/reply", listOf("to" to "Dave", "text" to "yes to Thursday")), route("phone reply \"Dave\" \"yes to Thursday\""))
        assertEquals(Call.Route("/reply", listOf("to" to "Mei Lin", "text" to "on my way")), route("phone reply 'Mei Lin' on my way"))
        assertEquals(Call.Route("/reply", listOf("to" to "Aisha", "text" to "")), route("reply Aisha"))
    }

    @Test
    fun peopleTakesOneNameOrNone() {
        assertEquals(Call.Route("/people", listOf("who" to "Mei Lin")), route("phone people \"Mei Lin\""))
        assertEquals(Call.Route("/people", listOf("who" to "Mei Lin")), route("people Mei Lin"))
        assertEquals(Call.Route("/people", listOf("who" to "")), route("phone people"))
    }

    @Test
    fun calendarTakesUpToTwoDays() {
        assertEquals(Call.Route("/calendar", listOf("from" to "", "to" to "")), route("phone calendar"))
        assertEquals(Call.Route("/calendar", listOf("from" to "2027-01-08", "to" to "")), route("phone calendar 2027-01-08"))
        assertEquals(Call.Route("/calendar", listOf("from" to "2027-01-08", "to" to "2027-01-12")), route("calendar 2027-01-08 2027-01-12"))
        assertEquals(Call.Route("/calendar", listOf("from" to "code", "to" to "2027-01-08 11:00")), route("phone calendar code 2027-01-08 11:00"))
    }

    @Test
    fun shellChainsPipesAndRedirectsAreRefused() {
        listOf(
            "phone back; phone back",
            "phone tap 3; sleep 3; phone screen",
            "phone tap 20 >/dev/null; sleep 2; phone screen",
            "phone notifications 2>&1 | tail -25",
            "phone screen | grep '^\\[18\\]'",
            "phone tap 3 && phone screen",
            "phone tap 3 &",
            "phone tap 3\nphone screen",
        ).forEach { assertEquals(it, PhoneCommand.ONE, rejected(it)) }
        assertTrue(rejected("for i in 1 2 3; do phone tapxy 60 600; done").isNotEmpty())
        assertEquals("/screen", route("  phone screen\n").path)
    }

    @Test
    fun otherProgramsAreRefusedWithAHint() {
        assertTrue(rejected("date").startsWith("only `phone` commands"))
        assertTrue(rejected("sleep 2").contains("phone wait"))
        assertTrue(rejected("set -e").startsWith("only `phone` commands"))
        assertEquals("/set", route("set \"Ring volume\" 50").path)
        assertEquals(PhoneCommand.NO_SHELL, rejected("phone intent android.intent.action.INSERT type=vnd.android.cursor.dir/event title=Dentist beginTime:long=\$(date -d '2026-12-24 09:00' +%s000)"))
        assertEquals(PhoneCommand.NO_SHELL, rejected("phone type `whoami`"))
    }

    @Test
    fun batchStepsStayOneArgumentEach() {
        assertEquals(
            Call.Route("/do", listOf("s" to "open Settings", "s" to "tap \"Wi-Fi\"", "s" to "expect \"Wi-Fi\"")),
            route("phone do 'open Settings' 'tap \"Wi-Fi\"' 'expect \"Wi-Fi\"'"),
        )
        assertEquals(
            Call.Route("/do", listOf("s" to "tap \"Search\"", "s" to "type \"pad thai\"", "s" to "expect \"pad thai\"")),
            route("phone do 'tap \"Search\"' 'type \"pad thai\"' 'expect \"pad thai\"'"),
        )
    }

    @Test
    fun aLabelThatIsANumberKeepsItsQuotes() {
        assertEquals(Call.Route("/tap", listOf("sel" to "\"6\"")), route("phone tap '\"6\"'"))
        assertEquals(Call.Route("/tap", listOf("sel" to "#no_such_view_id")), route("phone tap \"#no_such_view_id\""))
    }

    @Test
    fun anElementNumberMayKeepTheScreensBrackets() {
        listOf("phone tap [15]", "phone tap \"[15]\"", "phone longpress [15]", "phone set [15] 40", "phone type [15] \"hi\"").forEach {
            assertEquals(it, 15, PhoneCommand.number(route(it).pairs[0].second))
        }
        assertEquals(15, PhoneCommand.number("15"))
        listOf("'\"[15]\"'", "\"[x]\"", "[]", "\"[15] Save\"", "[15", "#15").forEach { assertNull(it, PhoneCommand.number(route("phone tap $it").pairs[0].second)) }
    }

    @Test
    fun intentsFromTheBasicsCard() {
        assertEquals(
            Call.Route("/intent", listOf(
                "action" to "android.intent.action.SET_ALARM",
                "a" to "android.intent.extra.alarm.HOUR:int=6", "a" to "android.intent.extra.alarm.MINUTES:int=15",
                "a" to "android.intent.extra.alarm.MESSAGE=Gym", "a" to "android.intent.extra.alarm.SKIP_UI:bool=true",
            )),
            route("phone intent android.intent.action.SET_ALARM android.intent.extra.alarm.HOUR:int=6 android.intent.extra.alarm.MINUTES:int=15 'android.intent.extra.alarm.MESSAGE=Gym' android.intent.extra.alarm.SKIP_UI:bool=true"),
        )
        assertEquals(listOf("action" to "android.intent.action.VIEW", "a" to "data=geo:0,0?q=coffee+near+me"), route("phone intent android.intent.action.VIEW 'data=geo:0,0?q=coffee+near+me'").pairs)
        assertEquals("data=mailto:a@example.com?subject=Hi&body=See you", route("phone intent android.intent.action.SENDTO 'data=mailto:a@example.com?subject=Hi&body=See you'").pairs[1].second)
        assertEquals(Call.Route("/link", listOf("url" to "https://wa.me/?text=hi")), route("phone link 'https://wa.me/?text=hi'"))
    }

    @Test
    fun chatTakesAppHandleTextAndANameAnywhere() {
        assertEquals(
            Call.Route("/chat", listOf("app" to "telegram", "who" to "@kenji_t", "text" to "", "name" to "")),
            route("phone chat telegram \"@kenji_t\""),
        )
        assertEquals(
            Call.Route("/chat", listOf("app" to "telegram", "who" to "@kenji_t", "text" to "running 10 minutes late", "name" to "Kenji Tanaka")),
            route("phone chat telegram \"@kenji_t\" --name \"Kenji Tanaka\" \"running 10 minutes late\""),
        )
        assertEquals("running late", route("phone chat telegram @kenji_t running late --name Kenji").pairs[2].second)
        assertEquals(
            Call.Route("/chat", listOf("app" to "whatsapp", "who" to "Amara Okafor", "text" to "the bus is late, 10 minutes", "name" to "")),
            route("phone chat whatsapp \"Amara Okafor\" \"the bus is late, 10 minutes\""),
        )
        assertEquals(
            Call.Route("/chat", listOf("app" to "WhatsApp Business", "who" to "+91 98290 12345", "text" to "", "name" to "")),
            route("phone chat \"WhatsApp Business\" \"+91 98290 12345\""),
        )
    }

    @Test
    fun repliedTakesTheAppNameAndSince() {
        assertEquals(Call.Route("/replied", listOf("app" to "sms", "who" to "Kenji Watanabe", "since" to "14:05")), route("phone replied sms \"Kenji Watanabe\" --since 14:05"))
        assertEquals(Call.Route("/replied", listOf("app" to "whatsapp", "who" to "Amara Okafor")), route("phone replied whatsapp \"Amara Okafor\""))
        assertEquals(Call.Route("/replied", listOf("app" to "WhatsApp Business", "who" to "Mei Lin", "since" to "09:30")), route("phone replied --since 09:30 \"WhatsApp Business\" \"Mei Lin\""))
    }

    @Test
    fun callTakesTheWholeNameOrNumber() {
        assertEquals(Call.Route("/call", listOf("who" to "Kenji Watanabe")), route("phone call \"Kenji Watanabe\""))
        assertEquals(Call.Route("/who", listOf("who" to "Amara Okafor")), route("phone who \"Amara Okafor\""))
        assertEquals(Call.Route("/client", emptyList()), route("phone client"))
        assertEquals(Call.Route("/client", emptyList()), route("phone client \"Mei\""))
        assertEquals(Call.Route("/call", listOf("who" to "+81 90 1234 5678")), route("phone call +81 90 1234 5678"))
        assertEquals(Call.Route("/call", listOf("who" to "Amara Okafor", "app" to "WhatsApp")), route("phone call \"Amara Okafor\" --app WhatsApp"))
        assertEquals(Call.Route("/call", listOf("who" to "Mei", "app" to "Telegram")), route("phone call --app Telegram Mei"))
        assertEquals(Call.Route("/call", listOf("who" to "Kenji Watanabe", "app" to "WhatsApp", "video" to "1")), route("phone call \"Kenji Watanabe\" --app WhatsApp --video"))
        assertEquals(Call.Route("/call", listOf("who" to "Lucía", "app" to "WhatsApp", "video" to "1")), route("phone call --video Lucía --app WhatsApp"))
        assertEquals(
            Call.Route("/chat", listOf("app" to "sms", "who" to "Mei Lin", "text" to "on my way", "name" to "")),
            route("phone chat sms \"Mei Lin\" \"on my way\""),
        )
    }

    @Test
    fun trailingWordsJoinWithSpacesAsBashDoes() {
        assertEquals(Call.Route("/open", listOf("app" to "Google Maps")), route("phone open Google Maps"))
        assertEquals(Call.Route("/open", listOf("app" to "WA Business", "fresh" to "1")), route("phone open --fresh \"WA Business\""))
        assertEquals(Call.Route("/skill", listOf("name" to "WA Business")), route("phone skill WA Business"))
        assertEquals(Call.Route("/ask", listOf("q" to "Send the message to Kenji?")), route("phone ask \"Send the message to Kenji?\""))
        assertEquals(Call.Route("/ask", listOf("kind" to "delete", "who" to "6 screenshots")), route("phone ask delete \"6 screenshots\""))
        assertEquals(Call.Route("/ask", listOf("kind" to "send", "who" to "")), route("phone ask send"))
        assertEquals(Call.Route("/ask", listOf("kind" to "change", "who" to "")), route("phone ask change"))
        assertEquals(Call.Route("/ask", listOf("kind" to "send", "who" to "the draft to Mei")), route("phone ask send \"the draft to Mei\""))
        assertEquals(
            Call.Route("/ask", listOf("q" to "which Mei?", "pick" to "Mei Lin", "pick" to "Mei Tanaka")),
            route("phone ask \"which Mei?\" --pick \"Mei Lin\" \"Mei Tanaka\""),
        )
        assertEquals(Call.Route("/ask", listOf("q" to "which alarm?", "pick" to "7:00", "pick" to "7:30")), route("phone ask which alarm? --pick 7:00 7:30"))
        assertEquals(Call.Route("/ask", listOf("q" to "which one?", "pick" to "")), route("phone ask \"which one?\" --pick"))
        assertEquals(Call.Route("/remember", listOf("text" to "I'm vegetarian")), route("phone remember \"I'm vegetarian\""))
        assertEquals(Call.Route("/remember", listOf("text" to "I like pineapple")), route("phone remember I like pineapple"))
        assertEquals(
            Call.Route("/remember", listOf("text" to "I live in Pune", "replace" to "I live in Mumbai")),
            route("phone remember \"I live in Pune\" --replace \"I live in Mumbai\""),
        )
        assertEquals(
            Call.Route("/remember", listOf("text" to "I live in Pune", "replace" to "I live in Mumbai")),
            route("phone remember --replace \"I live in Mumbai\" \"I live in Pune\""),
        )
        assertEquals(Call.Route("/when", listOf("app" to "any", "match" to "", "task" to "reply to Mei")), route("phone when any \"\" \"reply to Mei\""))
        assertEquals(
            Call.Route("/when", listOf("app" to "WhatsApp", "match" to "", "task" to "read it to me", "from" to "Dave B.", "if" to "it's about rent")),
            route("phone when WhatsApp --from \"Dave B.\" --if \"it's about rent\" \"\" \"read it to me\""),
        )
        assertEquals(Call.Route("/when", listOf("app" to "Messages", "match" to "", "task" to "read it", "from" to "Amara")), route("phone when Messages \"\" read it --from Amara"))
        assertEquals(
            Call.Route("/once", listOf("when" to "+30m", "task" to "if Kenji hasn't written since 14:05, tell me", "reply" to "Kenji")),
            route("phone once \"+30m\" --reply Kenji \"if Kenji hasn't written since 14:05, tell me\""),
        )
        assertEquals(Call.Route("/every", listOf("when" to "daily 07:00", "task" to "check the weather in Lagos")), route("phone every \"daily 07:00\" \"check the weather in Lagos\""))
        assertEquals(Call.Route("/longpress", listOf("sel" to "3")), route("phone longpress 3"))
        assertEquals(Call.Route("/longpress", listOf("x" to "100", "y" to "200")), route("phone longpress 100 200"))
        assertEquals(Call.Route("/set", listOf("sel" to "Media volume", "to" to "40")), route("phone set \"Media volume\" 40"))
        assertEquals(Call.Route("/media", emptyList()), route("phone media"))
        assertEquals(Call.Route("/media", listOf("do" to "pause")), route("phone media pause"))
    }

    @Test
    fun quotingFollowsPosixWithNoExpansion() {
        assertEquals("say \"hi\" to Amara", route("phone type \"say \\\"hi\\\" to Amara\"").pairs[0].second)
        assertEquals("it's fine", route("phone type it\\'s\\ fine").pairs[0].second)
        assertEquals("\$HOME", route("phone type \$HOME").pairs[0].second)
        assertEquals("a && b; c", route("phone type 'a && b; c'").pairs[0].second)
        assertEquals("costs \\n $5 *", route("phone type \"costs \\n \$5 *\"").pairs[0].second)
        assertTrue(rejected("phone type \"unclosed").contains("unclosed"))
        assertTrue(rejected("phone type 'unclosed").contains("unclosed"))
    }

    @Test
    fun builtInsAndTheLeadingWord() {
        assertEquals(Call.Route("/tap", listOf("sel" to "3")), route("tap 3"))
        assertEquals(Call.Done("Your alarm is set for 6:15."), PhoneCommand.parse("phone done \"Your alarm is set for 6:15.\""))
        assertEquals(Call.Fail("Calendar needs a Google account."), PhoneCommand.parse("phone fail \"Calendar needs a Google account.\""))
        assertEquals(Call.Wait(5.0), PhoneCommand.parse("phone wait 5"))
        assertTrue(rejected("phone wait 90").contains("up to ${PhoneCommand.MAX_WAIT_S}"))
        assertTrue(rejected("phone wait 5s").contains("up to ${PhoneCommand.MAX_WAIT_S}"))
        assertTrue(rejected("phone wait").contains("up to ${PhoneCommand.MAX_WAIT_S}"))
        assertEquals(Call.Wait(0.5), PhoneCommand.parse("phone wait .5"))
        assertEquals(Call.Wait(2.0), PhoneCommand.parse("phone wait +2"))
        assertTrue(rejected("phone wait -1").contains("up to ${PhoneCommand.MAX_WAIT_S}"))
        assertEquals(Call.Route("/turn", listOf("text" to "type the code from the SMS")), route("phone wait \"type the code from the SMS\""))
        val more = Call.Route("/turn", listOf("text" to "tap the three dots", "sel" to "More options"))
        for (c in listOf("\"More options\" --say \"tap the three dots\"", "--say \"tap the three dots\" \"More options\"", "\"More options\" \"tap the three dots\"")) assertEquals(more, route("phone highlight $c"))
        assertEquals(Call.Route("/turn", listOf("text" to "", "sel" to "3")), route("phone highlight 3"))
        assertEquals(Call.Route("/turn", listOf("text" to "tap 5", "sel" to "\"5\"")), route("phone highlight \"5\" --say \"tap 5\""))
        val held = Call.Route("/turn", listOf("text" to "hold this", "sel" to "3", "hold" to "1"))
        for (c in listOf("3 --hold --say \"hold this\"", "--hold 3 --say \"hold this\"", "3 --say \"hold this\" --hold")) assertEquals(held, route("phone highlight $c"))
        assertEquals(Call.Route("/turn", listOf("text" to "", "sel" to "")), route("phone highlight"))
        assertEquals(Call.Help(), PhoneCommand.parse("phone help"))
        assertEquals(Call.Help("once"), PhoneCommand.parse("phone help once"))
        assertEquals(Call.Help(), PhoneCommand.parse("phone"))
        assertEquals(Call.Help(), PhoneCommand.parse("phone frobnicate"))
        assertTrue(rejected("").startsWith("empty"))
    }

    @Test
    fun sayIsAFlagInAnyPlace() {
        assertEquals(Call.Done("It's 18 degrees.", say = true), PhoneCommand.parse("phone done --say \"It's 18 degrees.\""))
        assertEquals(Call.Done("It's 18 degrees.", say = true), PhoneCommand.parse("phone done \"It's 18 degrees.\" --say"))
        assertEquals(Call.Done("timer, 5 minutes", glance = true), PhoneCommand.parse("phone done --glance \"timer, 5 minutes\""))
        for (c in listOf("\"blue mug, 4 euros\" --at 7", "--at 7 \"blue mug, 4 euros\"")) assertEquals(Call.Done("blue mug, 4 euros", at = "7"), PhoneCommand.parse("phone done $c"))
        assertEquals(Call.Done("on thursday", say = true, at = "Arrives Thu"), PhoneCommand.parse("phone done --say \"on thursday\" --at \"Arrives Thu\""))
        assertEquals(
            Call.Route("/when", listOf("app" to "Messages", "match" to "", "task" to "read it to me", "from" to "Kenji", "say" to "1")),
            route("phone when Messages --from Kenji --say \"\" \"read it to me\""),
        )
        assertEquals(Call.Route("/once", listOf("when" to "+10m", "task" to "tell me to stretch", "say" to "1")), route("phone once \"+10m\" \"tell me to stretch\" --say"))
        assertEquals(Call.Route("/every", listOf("when" to "daily 07:00", "task" to "read me the weather", "say" to "1")), route("phone every --say \"daily 07:00\" \"read me the weather\""))
    }

    @Test
    fun aTelegramUsernameIsReadFromAnAtOrALink() {
        assertEquals("kenji_t", PhoneCommand.telegramHandle("@kenji_t"))
        assertEquals("Kenji_T", PhoneCommand.telegramHandle("https://t.me/Kenji_T"))
        for (bad in listOf("", "@", "@ken", "kenji t", "@kenji-t", "1kenji", "kenji_t?text=hi", "tg://resolve?domain=kenji_t")) assertNull(bad, PhoneCommand.telegramHandle(bad))
    }

    // The plan is shown back every turn, so its marks must parse exactly.
    @Test
    fun planTakesOneItemPerArgumentWithItsMark() {
        assertEquals(
            Call.Plan(listOf(
                PhoneCommand.Item('x', "turn on dark mode"),
                PhoneCommand.Item(' ', "delete old lists"),
                PhoneCommand.Item('-', "add a photo: no photo was given"),
                PhoneCommand.Item('!', "book the table: the restaurant is full"),
                PhoneCommand.Item(' ', "text Amara"),
                PhoneCommand.Item('x', "set an alarm"),
            )),
            PhoneCommand.parse("phone plan \"[x] turn on dark mode\" '[ ] delete old lists' \"[-] add a photo: no photo was given\" " +
                "\"[!] book the table: the restaurant is full\" \"text Amara\" \"- [X] set an alarm\""),
        )
        assertTrue(rejected("phone plan").contains("needs items"))
        assertTrue(rejected("phone plan \"[ ]\"").contains("no text"))
        assertTrue(rejected("phone plan " + (1..PhoneCommand.MAX_PLAN + 1).joinToString(" ") { "\"[ ] part $it\"" }).contains("at most"))
    }
}
