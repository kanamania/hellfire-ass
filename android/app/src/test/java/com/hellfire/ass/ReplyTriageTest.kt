package com.hellfire.ass

import com.hellfire.ass.assistant.ReplyTriage
import com.hellfire.ass.assistant.ReplyTriage.Kind
import com.hellfire.ass.assistant.SpeechChunks
import org.junit.Assert.*
import org.junit.Test

class ReplyTriageTest {
    private val a = ReplyTriage.Item("m1", "Juma", "Email", "Can you send the invoice?", true)
    private val b = ReplyTriage.Item("m2", "Neema", "SMS", "Naomba unipigie", false)
    private val c = ReplyTriage.Item("m3", "Asha", "WhatsApp", "Lini tunakutana?", true)

    @Test fun `start phrases in English and Swahili`() {
        for (q in listOf("read my replies", "Read my replies owed", "nisomee jumbe", "nisomee majibu", "read replies")) assertTrue(q, ReplyTriage.isStart(q))
        for (q in listOf("read my messages from Juma about the invoice contract", "what did I spend", "habari", "reply to Juma")) assertFalse(q, ReplyTriage.isStart(q))
    }

    @Test fun `empty list says so`() = assertEquals(Kind.NONE, ReplyTriage(emptyList()).start().kind)

    @Test fun `reads each item and skips in both languages`() {
        val t = ReplyTriage(listOf(a, b, c))
        assertEquals(a, t.start().item)
        assertEquals(Kind.ITEM_READONLY, t.hear("skip", null).also { assertEquals(b, it.item) }.kind)
        assertEquals(c, t.hear("Next.", null).item)
        val last = t.hear("ruka", null)
        assertEquals(Kind.DONE, last.kind)
        assertFalse(last.listens)
    }

    @Test fun `read-only item cannot take a reply`() {
        val t = ReplyTriage(listOf(b, a))
        assertEquals(Kind.ITEM_READONLY, t.start().kind)
        assertEquals(Kind.UNCLEAR, t.hear("jibu", null).kind)
        assertEquals(a, t.hear("inayofuata", null).item)
    }

    @Test fun `dictate, read back, confirm and stage`() {
        val t = ReplyTriage(listOf(a, c))
        t.start()
        assertEquals(Kind.DICTATE, t.hear("reply", null).kind)
        val back = t.hear("I will send it tonight", null)
        assertEquals(Kind.READBACK, back.kind); assertEquals("I will send it tonight", back.text)
        assertEquals(Kind.UNCLEAR, t.hear("maybe", null).kind)
        val stage = t.hear("yes", true)
        assertEquals(Kind.STAGE, stage.kind); assertEquals(a, stage.item); assertEquals("I will send it tonight", stage.text)
        val next = t.staged(true)
        assertEquals(Kind.ITEM, next.kind); assertEquals(Kind.STAGE, next.prefix); assertEquals(c, next.item)
        t.hear("reply: ok", null); t.hear("yes", true)
        val done = t.staged(false)
        assertEquals(Kind.DONE, done.kind); assertEquals(Kind.STAGE_FAILED, done.prefix)
    }

    @Test fun `inline reply and redo`() {
        val t = ReplyTriage(listOf(a))
        t.start()
        assertEquals("nitakupigia jioni", t.hear("jibu: nitakupigia jioni", null).text)
        assertEquals(Kind.DICTATE, t.hear("hapana", false).kind)
        assertEquals(Kind.READBACK, t.hear("nitakupigia kesho", null).kind)
    }

    @Test fun `stop works in every phase`() {
        for (word in listOf("stop", "acha", "simama")) {
            val t = ReplyTriage(listOf(a)); t.start()
            assertEquals(Kind.STOPPED, t.hear(word, null).kind)
        }
        val t = ReplyTriage(listOf(a)); t.start(); t.hear("reply", null)
        assertEquals(Kind.STOPPED, t.hear("stop", null).kind)
    }

    @Test fun `speech chunks follow the language of each sentence`() {
        val chunks = SpeechChunks.split("Habari yako rafiki yangu leo. Your invoice was paid on time yesterday. Asante sana kwa kazi nzuri.", "sw")
        assertEquals(listOf("sw", "en", "sw"), chunks.map { it.language })
        assertEquals(1, SpeechChunks.split("Sawa. Nimeelewa.", "sw").size)
        assertEquals("en", SpeechChunks.split("OK.", "en").single().language)
    }
}
