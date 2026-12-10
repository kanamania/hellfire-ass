package com.hellfire.ass

import com.hellfire.ass.communications.CommunicationMessage
import com.hellfire.ass.communications.ReplyDrafts
import android.app.Application
import androidx.room.Room
import com.hellfire.ass.communications.ActionAudit
import com.hellfire.ass.communications.OutboundDraft
import com.hellfire.ass.data.EventDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReplyDraftsTest {
    @Test fun `untouched worker drafts expire after three days while edited approved and older ones stay`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).allowMainThreadQueries().build()
        val dao = db.communications()
        val day = 86_400_000L
        val t0 = 1_000 * day
        ReplyDrafts.expire(context, dao, t0) // first run records the cut-off
        suspend fun draft(id: String, createdAt: Long, state: String = "DRAFT") {
            dao.draft(OutboundDraft(id, "EMAIL_IMAP", "a", "x@y.com", "Re: s", "body", createdAt, state))
            dao.audit(ActionAudit("a-$id", id, "AUTO_REPLY_DRAFT", "DRAFT", createdAt))
        }
        draft("old-untouched", t0 + day)
        draft("edited", t0 + day); dao.audit(ActionAudit("e", "edited", ReplyDrafts.EDITED, "DRAFT", t0 + 2 * day))
        draft("approved", t0 + day, "APPROVED")
        draft("fresh", t0 + 3 * day)
        draft("before-cutoff", t0 - 10 * day)
        assertEquals(1, ReplyDrafts.expire(context, dao, t0 + 4 * day + 1))
        assertEquals(setOf("edited", "approved", "fresh", "before-cutoff"), dao.allDrafts().map { it.id }.toSet())
        db.close()
    }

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
