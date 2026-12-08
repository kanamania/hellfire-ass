package com.hellfire.ass

import com.hellfire.ass.communications.CommunicationMessage
import com.hellfire.ass.communications.ReplyDrafts
import org.junit.Assert.*
import org.junit.Test

class ReplyDraftsTest {
    private fun out(body: String, at: Long) = CommunicationMessage("m$at", "EMAIL_IMAP", "a", "e$at", "s", "t", "me", "juma@x.com", "", body, at, "OUTGOING")

    @Test fun `language follows the counterpart's message`() {
        assertEquals("sw", ReplyDrafts.language("Habari, naomba unitumie ankara ya mwezi huu tafadhali"))
        assertEquals("en", ReplyDrafts.language("Hello, could you please send me this month's invoice"))
    }

    @Test fun `template matches language and the owner's greeting habit`() {
        assertEquals("Hi Juma, I got your message, I'll get back to you shortly.", ReplyDrafts.template("en", "Juma Said", listOf("Hi Mary, sent it")))
        assertEquals("Got your message, I'll get back to you shortly.", ReplyDrafts.template("en", "Juma", listOf("sent it", "ok tomorrow")))
        assertEquals("Habari Neema, nimepokea ujumbe wako, nitakujibu hivi karibuni.", ReplyDrafts.template("sw", "Neema", emptyList()))
        assertEquals("Nimepokea ujumbe wako, nitakujibu hivi karibuni.", ReplyDrafts.template("sw", "Neema", listOf("sawa nitafanya")))
        assertEquals("Hi juma, I got your message, I'll get back to you shortly.", ReplyDrafts.template("en", "juma@x.com", emptyList()))
    }

    @Test fun `style sample is the last five outgoing messages without codes`() {
        val sample = ReplyDrafts.styleSample((1L..8L).map { out("message $it", it) } + out("Your code is 482913 please use it", 9))
        assertEquals(5, sample.size)
        assertEquals("message 8", sample[1])
        assertFalse(sample.any { it.contains("482913") })
    }

    @Test fun `prompt carries the language and samples and forbids invention`() {
        val prompt = ReplyDrafts.prompt("sw", "Lini tunakutana?", listOf("sawa kesho"))
        assertTrue(prompt.contains("Kiswahili")); assertTrue(prompt.contains("- sawa kesho")); assertTrue(prompt.contains("Do not invent"))
    }
}
