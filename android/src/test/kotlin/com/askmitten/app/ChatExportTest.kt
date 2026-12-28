package com.askmitten.app

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatExportTest {
    private val zone = ZoneId.of("Asia/Kolkata")
    private val india = Locale("en", "IN")

    private fun read(text: String, title: String, locale: Locale, me: String? = null) = ChatExport.read(text, listOf(title), me, locale, zone)
    private fun chat(text: String, title: String, locale: Locale, me: String? = null) = read(text, title, locale, me) as ChatExport.Read.Chat
    private fun times(c: ChatExport.Read.Chat) = c.lines.map { LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.at), zone).toString() }
    private fun sides(c: ChatExport.Read.Chat) = c.lines.map { if (it.mine) "me" else "them" }

    @Test
    fun anAmericanTwelveHourChat() {
        val c = chat(
            """
            12/9/26, 12:05 AM - Messages and calls are end-to-end encrypted. Only people in this chat can read, listen to, or share them. Learn more.
            12/9/26, 12:05 AM - Tomás Rivera: Hi, is the oak table still for sale?
            12/9/26, 12:30 PM - Amara Obi: Yes: ${'$'}450.
            It is 180 cm long.

            29.12. 18:00 - is that a good time to see it?
            12/10/26, 6:40${'\u202f'}PM - Tomás Rivera: <Media omitted>
            """.trimIndent(),
            "WhatsApp Chat with Tomás Rivera.txt", Locale.US,
        )
        assertEquals("Tomás Rivera", c.name)
        assertEquals(listOf("2026-12-09T00:05", "2026-12-09T12:30", "2026-12-10T18:40"), times(c))
        assertEquals(listOf("them", "me", "them"), sides(c))
        assertEquals("Yes: \$450.\nIt is 180 cm long.\n\n29.12. 18:00 - is that a good time to see it?", c.lines[1].text)
        assertEquals(ChatLine(c.lines[2].at, false, "", ChatMark.MEDIA), c.lines[2])
    }

    @Test
    fun aHindiEnglishChatWithMarkers() {
        val c = chat(
            """
            01/12/26, 9:15 am - Priya Nair: Namaste, 2 BHK ka rate kya hai?
            01/12/26, 9:20 am - Arjun Mehta: 85 lakh, thoda kam ho jayega <This message was edited>
            02/12/26, 12:10 pm - Priya Nair: This message was deleted
            02/12/26, 12:11 pm - Arjun Mehta: You deleted this message
            02/12/26, 1:00 pm - Arjun Mehta: ${'\u200e'}IMG-20261202-WA0004.jpg (file attached)
            Yeh floor plan hai
            02/12/26, 1:05 pm - Priya Nair: ठीक है, कल मिलते हैं
            """.trimIndent(),
            "WhatsApp Chat with Priya Nair (1).txt", india,
        )
        assertEquals(listOf("them", "me", "them", "me", "me", "them"), sides(c))
        assertEquals(listOf(null, ChatMark.EDITED, ChatMark.DELETED, ChatMark.DELETED, ChatMark.MEDIA, null), c.lines.map { it.mark })
        assertEquals("85 lakh, thoda kam ho jayega", c.lines[1].text)
        assertEquals("IMG-20261202-WA0004.jpg\nYeh floor plan hai", c.lines[4].text)
        assertEquals(listOf("2026-12-01T09:15", "2026-12-02T13:05"), times(c).let { listOf(it.first(), it.last()) })
    }

    @Test
    fun anArabicEnglishChatWithDirectionMarksAndArabicDigits() {
        val text =
            """
            ٢٨${'\u200f'}/١٢${'\u200f'}/٢٠٢٦، ١٢:٠٥ ص - ${'\u200f'}ليلى حداد: مرحبا، كم سعر the blue sofa؟
            ٢٨${'\u200f'}/١٢${'\u200f'}/٢٠٢٦، ٦:٤٠ م - Kenji Watanabe: 1,200 AED، التوصيل مجاني
            """.trimIndent()
        val c = chat(text, "محادثة واتساب مع ليلى حداد.txt", Locale("ar", "EG"))
        assertEquals("Kenji Watanabe", c.me)
        assertEquals(c, chat(text, "محادثة واتساب مع ليلى حداد.txt", Locale.US))
        assertEquals("ليلى حداد", c.name)
        assertEquals(listOf("2026-12-28T00:05", "2026-12-28T18:40"), times(c))
        assertEquals(listOf("them", "me"), sides(c))
        assertEquals("1,200 AED، التوصيل مجاني", c.lines[1].text)
    }

    @Test
    fun dayAndMonthComeFromThePhoneUnlessTheFileSaysOtherwise() {
        fun first(locale: Locale, vararg days: String) =
            times(chat(days.joinToString("\n") { "$it, 18:40 - Mei Lin: hello" }, "WhatsApp Chat with Mei Lin.zip", locale)).first().take(10)
        assertEquals("2026-03-04", first(Locale.US, "3/4/26"))
        assertEquals("2026-04-03", first(india, "3/4/26"))
        assertEquals("2026-04-03", first(Locale.US, "3/4/26", "13/4/26"))
        assertEquals("2026-03-04", first(india, "3/4/26", "3/14/26"))
        assertEquals("2026-01-05", first(Locale.US, "5/1/26", "6/1/26", "1/2/26"))
        assertEquals("2026-04-03", first(Locale.US, "2026-04-03"))
    }

    @Test
    fun otherSeparatorsAndHalvesOfTheDay() {
        fun one(header: String, locale: Locale) = times(chat("$header - Kenji: ok", "WhatsApp Chat with Kenji.txt", locale)).single()
        assertEquals("2026-12-29T18:40", one("29.12.26, 18:40", Locale.GERMANY))
        assertEquals("2026-12-29T18:40", one("29/12/2026 à 18:40", Locale.FRANCE))
        assertEquals("2026-12-29T18:40", one("29/12/26, 6:40 p. m.", Locale("es", "CO")))
        assertEquals("2026-12-29T18:40", one("2026/12/29 下午6:40", Locale.TAIWAN))
        assertEquals("2026-12-29T18:40", one("29/12/26, 6:40 பிற்பகல்", india))
        assertEquals("2026-12-29T18:40", one("29/12/26, 6:40 μ.μ.", india))
        assertEquals("2026-12-29T06:40", one("2026-12-29 පෙ.ව. 6:40", Locale("si", "LK")))
    }

    @Test
    fun yearFirstDaysOfOneAndTwoDigits() {
        val text = "2026/12/9 下午6:40 - Mei Lin: 你好\n2026/12/10 上午9:00 - Kenji: 早\n2026/12/11 上午9:05 - Mei Lin: 好"
        assertEquals(listOf("2026-12-09T18:40", "2026-12-10T09:00", "2026-12-11T09:05"), times(chat(text, "WhatsApp Chat with Mei Lin.txt", Locale.TAIWAN)))
    }

    @Test
    fun aGroupIsTurnedDown() {
        val three = "1/12/26, 10:00 - Aisha: hi\n1/12/26, 10:01 - Kenji: hello\n1/12/26, 10:02 - Lucía: hola"
        assertEquals(ChatExport.Read.Group, read(three, "WhatsApp Chat with Aisha.txt", india))
        val quiet = "1/12/26, 10:00 - Arjun created group \"Site visit\"\n1/12/26, 10:01 - Arjun: who is coming?"
        assertEquals(ChatExport.Read.Group, read(quiet, "WhatsApp Chat with Site visit.txt", india))
    }

    @Test
    fun sidesAreNeverGuessed() {
        val two = "1/12/26, 10:00 - Aisha Khan: hi\n1/12/26, 10:01 - Khan: hello"
        assertEquals(ChatExport.Read.Unsure, read(two, "chat.txt", india))
        assertEquals(listOf("them", "me"), sides(chat(two, "WhatsApp Chat with Aisha Khan.txt", india)))
        val lone = "1/12/26, 10:00 - Arjun added you\n1/12/26, 10:01 - Arjun: who is coming on Friday?"
        assertEquals(ChatExport.Read.Unsure, read(lone, "WhatsApp Chat with Site visit.txt", india))
        assertEquals(ChatExport.Read.Unsure, read("1/12/26, 10:01 - Aisha Khan: is the flat still free?", "chat.txt", india))
        val unanswered = chat("1/12/26, 10:01 - Khan: the quote is ready", "WhatsApp Chat with Aisha Khan.txt", india, me = "Khan")
        assertEquals("Aisha Khan" to listOf("me"), unanswered.name to sides(unanswered))
        assertEquals(ChatExport.Read.Unsure, read("1/12/26, 10:01 - Khan: the quote is ready", "", india, me = "Khan"))
    }

    @Test
    fun namesThatLookAlikeNeverSwapTheSides() {
        val two = "1/12/26, 10:00 - Mohammed: price?\n1/12/26, 10:01 - Mohammed 🏠: 5000"
        val title = "WhatsApp Chat with Mohammed.txt"
        listOf(null, "Mohammed 🏠", "Kenji").forEach { assertEquals(listOf("them", "me"), sides(chat(two, title, india, me = it))) }
        assertEquals(listOf("me", "them"), sides(chat(two, "WhatsApp Chat with MOHAMMED.txt", india, me = "Mohammed")))
        assertEquals(ChatExport.Read.Unsure, read(two, "WhatsApp Chat with MOHAMMED.txt", india))
        assertEquals(ChatExport.Read.Unsure, read("1/12/26, 10:00 - Mohammed: price?\n1/12/26, 10:01 - Mohammed: 5000", title, india, me = "Mohammed"))
        val khans = "1/12/26, 10:00 - Aisha Khan: hi\n1/12/26, 10:01 - Khan: hello"
        assertEquals(listOf("them", "me"), sides(chat(khans, "Chat de WhatsApp con Aisha Khan.txt", india)))
        assertEquals(ChatExport.Read.Unsure, read("1/12/26, 10:00 - Aisha: hi\n1/12/26, 10:01 - Kenji: hello", "Aisha y Kenji.txt", india))
    }

    @Test
    fun sharingAgainLosesAndDoublesNothing() {
        fun l(minute: Int, text: String, mark: ChatMark? = null) = ChatLine(minute * 60_000L, false, text, mark)
        val (a, b, c, d) = listOf(l(1, "a"), l(2, "b"), l(2, "c"), l(3, "d"))
        val kept = listOf(a, b, c, d)
        fun same(shared: List<ChatLine>, all: List<ChatLine>) = assertEquals(all, ChatExport.merge(kept, shared).also { assertEquals(it, ChatExport.merge(it, shared)) })
        same(kept + l(4, "e"), kept + l(4, "e"))
        same(listOf(l(9, "e")), kept + l(9, "e"))
        same(listOf(a, b), kept)
        same(listOf(l(0, "z"), a), listOf(l(0, "z")) + kept)
        same(listOf(c, d), kept)
        same(listOf(a, l(9, "e")), kept + l(9, "e"))
        same(listOf(l(2, "c2", ChatMark.EDITED), d), listOf(a, b, l(2, "c2", ChatMark.EDITED), d))
        same(listOf(a, l(2, "", ChatMark.DELETED), c, d), listOf(a, l(2, "", ChatMark.DELETED), c, d))
        same(listOf(l(3, "d2", ChatMark.EDITED), l(3, "e")), listOf(a, b, c, l(3, "d2", ChatMark.EDITED), l(3, "e")))
        same(listOf(l(3, "e"), l(4, "f")), kept + l(3, "e") + l(4, "f"))
        val redated = kept.map { it.copy(at = it.at + 86_400_000L * 30) }
        same(redated, redated)
    }

    @Test
    fun aFileReadInAnotherTimeZoneDoublesNothing() {
        fun l(minute: Int, text: String, mark: ChatMark? = null) = ChatLine(minute * 60_000L, minute % 2 == 0, text, mark)
        val kept = listOf(l(1, "is it free?"), l(2, "yes"), l(3, "ok"), l(5, "ok"), l(6, "come at 5"))
        for (hours in listOf(-1.5, 1.0, -9.75)) {
            fun away(l: List<ChatLine>) = l.map { it.copy(at = it.at + (hours * 3_600_000).toLong()) }
            fun same(shared: List<ChatLine>, all: List<ChatLine>) {
                assertEquals(all, ChatExport.merge(kept, shared))
                assertEquals(all, ChatExport.merge(all, shared))
                assertEquals(true, ChatExport.shares(kept, shared))
            }
            val new = l(9, "here")
            same(away(kept + new), away(kept + new))
            same(away(kept.drop(1) + new), away(kept + new))
            val edited = kept.dropLast(1) + l(6, "come at 6", ChatMark.EDITED) + new
            same(away(edited), away(edited))
            assertEquals(kept, ChatExport.merge(kept, away(kept.take(3))))
        }
    }

    @Test
    fun aRenamedClientIsKnownByMostOfWhatTheyWrote() {
        fun l(minute: Int, text: String, mine: Boolean = false) = ChatLine(minute * 60_000L, mine, text)
        val kept = listOf(l(1, "hi"), l(2, "how much?"), l(3, "450", mine = true), l(4, "ok"))
        assertEquals(true, ChatExport.renamed(kept, kept + l(9, "is it sold?")))
        assertEquals(true, ChatExport.renamed(kept, kept.drop(1) + l(9, "is it sold?")))
        assertEquals(false, ChatExport.renamed(kept, listOf(l(1, "hi"), l(3, "450", mine = true), l(9, "is it sold?"))))
        assertEquals(false, ChatExport.renamed(kept, listOf(l(0, "hello"), l(1, "hi"), l(2, "is it new?"), l(3, "where?"), l(4, "ok"), l(5, "thanks"))))
        assertEquals(false, ChatExport.renamed(kept, kept.map { it.copy(at = it.at + 3_600_000L) }))
        assertEquals(false, ChatExport.renamed(kept, listOf(l(9, "hi"), l(10, "how much?"))))
    }

    @Test
    fun onlyTheClientsOwnWordsTellWhoseChatItIs() {
        val offer = ChatLine(0, true, "20% off today")
        val hers = ChatLine(60_000, false, "is it new?")
        val another = ChatLine(120_000, false, "do you deliver?")
        assertEquals(false, ChatExport.shares(listOf(offer, hers), listOf(offer, another)))
        assertEquals(true, ChatExport.shares(listOf(offer, hers), listOf(hers, another)))
        assertEquals(true, ChatExport.shares(listOf(offer), listOf(offer, hers)))
    }

    @Test
    fun aFileNamedInAnotherLanguageKeepsItsTitleOnceTheClientAnswers() {
        val title = "Chat de WhatsApp con Lucía Fernández.txt"
        val mine = "1/12/26, 10:00 - Tomás: hola, le mando el precio"
        val before = chat(mine, title, Locale("es", "MX"), me = "Tomás")
        val after = chat("$mine\n1/12/26, 10:05 - Lucía Fernández: gracias", title, Locale("es", "MX"))
        assertEquals("Lucía Fernández", after.name)
        assertEquals(before.name, after.titled)
    }

    @Test
    fun theNameOutsideTheZipHelpsWhenTheOneInsideSaysNothing() {
        val text = "1/12/26, 10:00 - Aisha Khan: hi\n1/12/26, 10:01 - Kenji: hello"
        val c = ChatExport.read(text, listOf("chat.txt", "WhatsApp Chat with Aisha Khan.zip"), null, india, zone) as ChatExport.Read.Chat
        assertEquals("Aisha Khan" to listOf("them", "me"), c.name to sides(c))
    }

    @Test
    fun otherTextIsNotAChat() {
        assertEquals(ChatExport.Read.NotAChat, read("Shopping: rice, tea\n29/12/26 call Mei", "notes.txt", india))
        assertEquals(ChatExport.Read.NotAChat, read("", "WhatsApp Chat with Mei.txt", india))
    }
}
