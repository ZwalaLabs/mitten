package com.askmitten.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test
    fun latinNamesMatchByFirstNameAsFarAsBothGo() {
        assertTrue(Names.same("Dave", "Dave Bowman"))
        assertTrue(Names.same("Dave", "Dave B."))
        assertTrue(Names.same("Dave Bowman", "Dave"))
        assertTrue(Names.same("dave bowman", "DAVE BOWMAN"))
        // A lone first name says nothing about the surname, so any Dave counts.
        assertTrue(Names.same("Dave", "Dave Smith"))
        assertFalse(Names.same("Dave Bowman", "Dave Smith"))
        assertFalse(Names.same("Dave", "Davey"))
        assertFalse(Names.same("Dave", "Kenji Watanabe"))
    }

    @Test
    fun devanagariVowelSignsStayInTheirWord() {
        assertEquals(listOf("मां"), Names.tokens("मां"))
        assertFalse(Names.same("मां", "मोहन"))
        assertTrue(Names.same("मां", "मां"))
        assertTrue(Names.same("राहुल", "राहुल शर्मा"))
        assertFalse(Names.same("राहुल", "रोहित"))
    }

    @Test
    fun cjkNamesCompareAsWholeWords() {
        assertTrue(Names.same("王伟", "王伟"))
        assertFalse(Names.same("王伟", "王芳"))
        assertTrue(Names.same("健二", "健二 渡辺"))
    }

    @Test
    fun replyEvidenceNeedsTheWholeNameAndSomeWords() {
        assertTrue(Names.exactly("Kenji Watanabe", "Kenji Watanabe 🎸"))
        assertFalse(Names.exactly("Kenji", "Kenji Tanaka"))
        assertFalse(Names.exactly("Kenji Watanabe", "Kenji"))
        assertFalse(Names.exactly("🎸", "🎸🎸"))
        assertFalse(Names.exactly("", ""))
    }

    @Test
    fun emojiAndPunctuationDropOut() {
        assertEquals(listOf("dave"), Names.tokens("Dave 🎸"))
        assertTrue(Names.same("Dave", "🎸 Dave B. 🎸"))
        assertTrue(Names.tokens("🎸🎸").isEmpty())
        assertFalse(Names.same("🎸", "Dave"))
    }

    @Test
    fun emojiVariationSelectorIsNeverAWord() {
        assertEquals(listOf("mum"), Names.tokens("❤️ Mum"))
        assertTrue(Names.same("Mum", "❤️ Mum"))
        assertTrue(Names.same("Dave Bowman", "Dave ❤️ Bowman"))
        // Rules.add refuses a --from whose tokens are empty.
        assertTrue(Names.tokens("❤️").isEmpty())
    }

    @Test
    fun devanagariConjunctsAndSurnames() {
        assertTrue(Names.same("प्रिया", "प्रिया शर्मा"))
        assertFalse(Names.same("मां", "मोहन"))
    }

    @Test
    fun aRuleRepeatsAnotherThatFiresOnTheSameMessages() {
        val kenji = Rules.Rule("Telegram", "org.telegram.messenger", "", "read it to me", from = "Kenji")
        assertTrue(Alike.rules(kenji, kenji.copy(app = "telegram", from = "kenji.", task = "tell me Kenji messaged")))
        assertTrue(Alike.rules(kenji.copy(match = "Running late"), kenji.copy(match = "running  late!")))
        assertFalse(Alike.rules(kenji, kenji.copy(from = "Mei")))
        assertFalse(Alike.rules(kenji, kenji.copy(match = "rent")))
        assertFalse(Alike.rules(kenji, kenji.copy(cond = "it's about rent")))
        assertFalse(Alike.rules(kenji, kenji.copy(pkg = "com.whatsapp")))
    }

    @Test
    fun symbolOnlyWordsNeverEqualAnEmptyOrShorterOne() {
        val any = Rules.Rule("Telegram", "org.telegram.messenger", "", "read it to me")
        listOf("❤️", "?", "$", ":)").forEach {
            assertFalse(it, Alike.rules(any, any.copy(match = it)))
            assertTrue(it, Alike.rules(any.copy(match = it), any.copy(match = " $it ")))
        }
        assertFalse(Alike.rules(any.copy(match = "c++"), any.copy(match = "c")))
    }

    @Test
    fun theLookAlikeWithTheSameTaskIsTheOneOffered() {
        val tell = Rules.Rule("Telegram", "org.telegram.messenger", "", "tell me", from = "Kenji")
        val aloud = tell.copy(task = "read it aloud")
        assertEquals(aloud, Alike.pick(listOf(tell, aloud), tell.copy(task = "read it aloud")))
        assertEquals(aloud, Alike.pick(listOf(tell, aloud), tell.copy(task = "Read it aloud.")))
        assertEquals(tell, Alike.pick(listOf(tell, aloud), tell.copy(task = "read it to me")))
        assertEquals(null, Alike.pick(listOf(tell, aloud), tell.copy(from = "Mei")))
    }

    @Test
    fun anExactCopyIsNeverAddedAndAPausedOneIsOfferedBack() {
        val kenji = Rules.Rule("Telegram", "org.telegram.messenger", "", "read it aloud", from = "Kenji")
        val loose = kenji.copy(from = "kenji.")
        assertEquals(kenji, Alike.pick(listOf(loose, kenji), kenji))
        assertEquals(Alike.Offer.ALREADY_ON, Alike.offer(kenji, kenji.copy(app = "telegram")))
        assertEquals(Alike.Offer.RESUME, Alike.offer(kenji.copy(paused = true), kenji))
        assertEquals(Alike.Offer.ADD_AGAIN, Alike.offer(loose, kenji))
        assertEquals(Alike.Offer.UPDATE, Alike.offer(kenji.copy(paused = true), kenji.copy(task = "tell me")))
    }

    @Test
    fun aTopicOrIntentInTheRequestReadsAsACondition() {
        val trips = mapOf(
            "when someone texts asking about prices, reply with my standard quote" to "asking about prices",
            "silence my phone, only tell me if Chrisjen texts about the board deck, and turn the sound back on after" to "texts about the board deck",
            "if Dave Bowman texts that he's ready to sign, call him straight away" to "texts that he's ready to sign",
            "call Dave only if he says he's ready" to "only if he says he's ready",
            "if Dave texts me that he's ready then call him" to "texts me that he's ready",
            "when Mei messages me saying she's outside, open the gate" to "messages me saying she's outside",
            "when Kenji tells me he's late, move the meeting" to "tells me he's late",
            "when a customer asks how much it costs, send the price list" to "asks how much it costs",
            "when Amara asks the price, reply with 45 dollars" to "asks the price",
            "tell me about any text regarding the invoice" to "regarding the invoice",
            "forward every Slack message to me unless it's from a bot" to "unless it's from a bot",
            "when Kenji texts, tell me if it's about rent" to "it's about rent",
            "tell me when a WhatsApp mentions the wedding" to "mentions the wedding",
            "when customers text about pricing, send the price list" to "text about pricing",
            "when clients ask about prices, reply with the quote" to "ask about prices",
            "when leads message me about a demo, book a call" to "message me about a demo",
            "when the kids text that they're home, turn on the lights" to "text that they're home",
            "when people email about the job post, reply with the form" to "email about the job post",
            "when my parents say they're leaving, tell me" to "say they're leaving",
        )
        trips.forEach { (request, clause) -> assertEquals(request, clause, Conditions.said(request)) }
        listOf(
            "when Kenji messages me, tell me what he says",
            "whenever my parcel is delivered, tell me",
            "remind me about rent when the bank texts",
            "when Kenji texts, tell me what it's about",
            "when my Uber is about to arrive, tell me",
            "when Mei texts, ask him about dinner",
            "when Slack mentions me, read it to me",
            "when the OTP comes, text it to Mom",
            "when Mom texts, reply saying I'm busy",
            "when Kenji texts, text her back saying I'll call later",
            "when Mei texts, text Mei that I'm on my way",
        ).forEach { assertEquals(it, null, Conditions.said(it)) }
    }

    @Test
    fun aChatIsACandidateWhenItsFirstNameIsOneOfTheUsersWords() {
        assertEquals("Dave", Names.named("reply to Dave: yes to Thursday", "Dave Bowman"))
        assertEquals("Dave", Names.named("reply to Dave Smith: yes", "Dave Bowman"))
        assertEquals("kenji", Names.named("reply to kenji watanabe: yes", "Kenji Tanaka"))
        assertEquals("Kenji", Names.named("tell Kenji Thursday works", "Kenji Tanaka"))
        assertEquals("Lucía", Names.named("responde a Lucía: ya voy", "Lucía Fernández"))
        assertEquals("Dave", Names.named("tell Dave's brother hi", "Dave"))
        assertEquals(null, Names.named("reply to Kenji: yes", "Dave Bowman"))
        assertEquals(null, Names.named("reply to Davey: yes", "Dave"))
        assertEquals(null, Names.named("reply to him: yes", ""))
        assertEquals("प्रिया", Names.named("प्रिया को जवाब दो: हाँ", "प्रिया शर्मा"))
    }

    @Test
    fun aGroupAnswersOnlyToItsWholeName() {
        assertTrue(Names.whole("reply to the Book Club: see you there", "Book club"))
        assertFalse(Names.whole("tell Kenji happy birthday", "Kenji's birthday"))
        assertFalse(Names.whole("tell Mum I'm late", "Mum and Dad"))
        assertTrue(Names.whole("Mum and Dad", "Mum and Dad"))
    }

    @Test
    fun aReplyGoesOnlyToAChatThatFitsTheJudgesRecipient() {
        assertFalse(Names.fitsTo("kenji watanabe", "Kenji", group = false))
        assertFalse(Names.fitsTo("Dave's brother", "Dave", group = false))
        assertFalse(Names.fitsTo("mei li", "Mei Lin", group = false))
        assertFalse(Names.fitsTo("Kenji Tan", "Kenji Tanaka", group = false))
        assertFalse(Names.fitsTo("Kenji, Priya", "Kenji Tanaka", group = false))
        assertFalse(Names.fitsTo("Kenji from Book Club", "Book Club", group = true))
        assertFalse(Names.fitsTo("Priya Sharma", "Sharma", group = true))
        assertTrue(Names.fitsTo("Kenji", "Kenji Tanaka", group = false))
        assertTrue(Names.fitsTo("kenji tanaka", "Kenji Tanaka", group = false))
        assertTrue(Names.fitsTo("Kenji T", "Kenji Tanaka", group = false))
        assertTrue(Names.fitsTo("Dave Bowman", "Dave B.", group = false))
        assertTrue(Names.fitsTo("priya", "Priya Sharma", group = false))
        assertTrue(Names.fitsTo("Book club", "Book Club", group = true))
        assertTrue(Names.fitsTo("555-123-4567", "(555) 123-4567", group = false))
    }

    @Test
    fun onlyANameInTheUsersWordsIsLookedUp() {
        assertTrue(Contacts.named("Kenji", listOf("call Kenji")))
        assertTrue(Contacts.named("妈", listOf("给妈打电话")))
        assertFalse(Contacts.named("Kenji Watanabe", listOf("call Kenji")))
        assertTrue(Contacts.named("An", listOf("call An")))
        assertFalse(Contacts.named("Dave", listOf("call Kenji")))
        // A name that only sounds like the user's word is never one they gave; sounds only pick among contacts once they named someone.
        assertFalse(Contacts.named("Hiro", listOf("call hero")))
        // Letters run together across words count only for scripts written without spaces.
        assertFalse(Contacts.named("Анна", listOf("позвони Ан на работу")))
    }

    @Test
    fun aNameHeardAsAnEnglishWordSoundsLikeTheContact() {
        assertEquals(Contacts.sound("Hiro"), Contacts.sound("hero"))
        assertEquals(Contacts.sound("Heero"), Contacts.sound("hero"))
        assertEquals(Contacts.sound("Deepak"), Contacts.sound("dipak"))
        assertFalse(Contacts.sound("Kenji") == Contacts.sound("hero"))
        assertFalse(Contacts.sound("Arjun") == Contacts.sound("Amara"))
    }

    @Test
    fun aRememberedFactNamesSomeoneOnlyWordForWord() {
        assertTrue(Contacts.said("Arjun Mehta", listOf("My son is Arjun Mehta")))
        assertFalse(Contacts.said("Hiro", listOf("My son is Hero")))
        assertEquals("kenji", Contacts.ownWord("Kenji Watanabe", listOf("call Kenji")))
        assertEquals(null, Contacts.ownWord("Al Watanabe", listOf("call Al")))
    }

    @Test
    fun aShortNameFitsOnlyAContactItIsAWholeWordOf() {
        assertTrue(Contacts.fits("An", "An Nguyen"))
        assertFalse(Contacts.fits("An", "Anna Kowalski"))
        assertTrue(Contacts.fits("J", "J Okafor"))
        assertFalse(Contacts.fits("J", "Jamal Okafor"))
        assertTrue(Contacts.fits("yt", "Y.T."))
        assertTrue(Contacts.fits("田中", "田中太郎"))
    }

    @Test
    fun anAppOpensByAWordOfItsLabelOrTheStartOfOne() {
        for ((want, label) in listOf("maps" to "Google Maps", "amazon" to "Amazon Shopping", "insta" to "Instagram", "youtube m" to "YouTube Music", "信" to "微信", "マンガ" to "LINEマンガ", "music" to "楽天Music"))
            assertTrue(want, Labels.startsWord(label, want))
        for ((want, label) in listOf("app" to "WhatsApp", "ai" to "Gmail", "tube" to "YouTube", "मरा" to "कैमरा")) assertFalse(want, Labels.startsWord(label, want))
    }
}
