package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.hellfire.ass.communications.Accounts
import com.hellfire.ass.communications.GatewayAdapter
import com.hellfire.ass.communications.MailConfig
import com.hellfire.ass.communications.MailMime
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.security.SecretStore
import java.io.ByteArrayInputStream
import javax.crypto.KeyGenerator
import javax.mail.Session
import javax.mail.internet.MimeMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CaptureRobustnessTest {
    private lateinit var db: EventDatabase
    private lateinit var app: HellFireApp
    private val cipher = PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        app = HellFireApp()
        ReflectionHelpers.callInstanceMethod<Unit>(app, "attach", ClassParameter.from(Context::class.java, context))
        ReflectionHelpers.setField(app, "database\$delegate", lazyOf(db))
        ReflectionHelpers.setField(app, "cipher\$delegate", lazyOf(cipher))
    }
    @After fun close() = db.close()

    private fun id(n: Int) = n.toString().repeat(64).take(64).replace(Regex("[^a-f0-9]"), "a")
    private fun envelope(n: Int, thread: String? = "chat@c.us", text: String = "Habari $n") = JSONObject().put("id", n.toString(16).padStart(64, 'a')).put("created", 1_800_000_000L + n)
        .put("box", JSONObject().put("transport", "whatsapp_web").put("collection", "messages").put("item",
            JSONObject().put("id", "m$n").apply { if (thread != null) put("thread_id", thread) }.put("from", "a@c.us").put("to", "b@c.us")
                .put("text", JSONObject().put("body", text))))

    @Test fun `one unreadable relay event is counted and acknowledged without blocking the good ones`() = runBlocking {
        val events = JSONArray().put(envelope(1)).put(envelope(2, thread = null)).put(envelope(3))
        val acked = GatewayAdapter(app).ingest(JSONObject().put("id", "acct"), "web", "WHATSAPP_WEB", events) { it }
        assertEquals(listOf(1, 2, 3).map { it.toString(16).padStart(64, 'a') }, acked)
        assertEquals(setOf("m1", "m3"), db.communications().messages().first().map { it.externalId }.toSet())
        val audit = db.events().auditsNow().single { it.source == "whatsapp_web" }
        assertEquals(1, audit.failures)
        assertEquals("EVENT_UNREADABLE", audit.lastError)
    }

    @Test fun `an event whose box cannot be opened does not stop later events`() = runBlocking {
        val events = JSONArray().put(envelope(1)).put(envelope(2))
        var calls = 0
        val acked = GatewayAdapter(app).ingest(JSONObject().put("id", "acct"), "web", "WHATSAPP_WEB", events) { calls++; if (calls == 1) error("bad box") else it }
        assertEquals(2, acked.size)
        assertEquals(listOf("m2"), db.communications().messages().first().map { it.externalId })
    }

    @Test fun `a malformed address header does not throw`() {
        val raw = "From: <<not an address\r\nTo: also bad@@\r\nSubject: Hi\r\n\r\nBody"
        val message = MimeMessage(Session.getInstance(java.util.Properties()), ByteArrayInputStream(raw.toByteArray()))
        assertTrue(MailMime.addresses(message, true).contains("not an address"))
        assertTrue(MailMime.addresses(message, false).contains("bad"))
    }

    @Test fun `one invalid mail account does not hide the others`() {
        val secrets = SecretStore(RuntimeEnvironment.getApplication()) { cipher }
        val good = MailConfig("good", "owner@example.invalid", "pw", "imap.example.invalid", "smtp.example.invalid", 465)
        Accounts.save(secrets, Accounts.MAIL, good.copy(id = "old").json().put("smtp_port", 25))
        Accounts.save(secrets, Accounts.MAIL, good.json())
        val invalid = mutableListOf<String>()
        assertEquals(listOf("good"), Accounts.mail(secrets) { invalid += it }.map { it.id })
        assertEquals(listOf("old"), invalid)
    }

    @Test fun `a chat notification stores only the lines it has not stored before`() {
        val first = com.hellfire.ass.notifications.AndroidNotificationAdapter.newMessages("chat", listOf(1L, 2L, 3L)) { it }
        assertEquals(listOf(1L, 2L, 3L), first)
        assertEquals(listOf(4L), com.hellfire.ass.notifications.AndroidNotificationAdapter.newMessages("chat", listOf(2L, 3L, 4L)) { it })
        assertTrue(com.hellfire.ass.notifications.AndroidNotificationAdapter.newMessages("chat", listOf(2L, 3L, 4L)) { it }.isEmpty())
    }

    @Test fun `deleting a referenced record also clears text copied into derived rows`() = runBlocking {
        val payload = cipher.encrypt("{\"fields\":{\"text\":[\"Synthetic secret\"]}}".toByteArray())
        db.events().insertCaptured(com.hellfire.ass.data.SourceEvent("e1", source = "email_imap", externalId = "e1", packageName = "x", occurredAt = 1, receivedAt = 1,
            kind = "INCOMING", payloadHash = "h", encryptedPayload = payload, contentAvailable = true, contentRedacted = false, securitySensitive = false), "Synthetic secret")
        db.communications().message(com.hellfire.ass.communications.CommunicationMessage("m1", "EMAIL_IMAP", "a", "x", "e1", "t", "Sender", "Rcpt", "Subj", "Synthetic secret", 1, "INCOMING"))
        db.tasks().insert(com.hellfire.ass.tasks.AssistantTask("t1", "e1", "Task", 1, party = "OWNER", evidence = "Synthetic secret", createdAt = 1, updatedAt = 1))
        db.memory().insert(com.hellfire.ass.memory.MemoryItem("mem1", "e1", "subject", "Synthetic secret", "FACT", 80, 1, null))
        assertFalse(com.hellfire.ass.data.Retention.deleteRecord(app, "e1"))
        val message = db.communications().messages().first().single()
        assertEquals("", message.body + message.subject + message.sender + message.recipient)
        assertEquals("", db.tasks().task("t1")!!.evidence)
        assertEquals("", db.memory().item("mem1")!!.text)
    }
}
