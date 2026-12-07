package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.hellfire.ass.assistant.AssistantEngine
import com.hellfire.ass.assistant.SearchScope
import com.hellfire.ass.communications.CommunicationMessage
import com.hellfire.ass.contacts.PersonContact
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.insights.PersonAlias
import com.hellfire.ass.memory.MemoryItem
import com.hellfire.ass.memory.SemanticPassage
import com.hellfire.ass.memory.SemanticVector
import com.hellfire.ass.memory.VectorMath
import com.hellfire.ass.security.PayloadCipher
import kotlinx.coroutines.runBlocking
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScopedRetrievalTest {
    private lateinit var app: HellFireApp
    private lateinit var db: EventDatabase
    private val now = Instant.parse("2026-12-07T09:00:00Z")

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        app = HellFireApp()
        ReflectionHelpers.callInstanceMethod<Unit>(app, "attach", ClassParameter.from(Context::class.java, context))
        ReflectionHelpers.setField(app, "database\$delegate", lazyOf(db))
        ReflectionHelpers.setField(app, "cipher\$delegate", lazyOf(PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())))
    }
    @After fun close() { app.captureScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); db.close() }

    private suspend fun source(key: String, at: String, sender: String, source: String = "email_imap", thread: String = "invoice-thread"): String {
        val time = Instant.parse(at).toEpochMilli()
        val id = app.events.store(NotificationSnapshot(key, "fixture", time, time, source = source,
            fields = mapOf("sender_hint" to listOf(sender), "text" to listOf("Invoice agreement with a synthetic owner."))), app.packageName)!!.id
        db.communications().message(CommunicationMessage(key, "EMAIL_IMAP", "fixture", key, id, thread, sender,
            "owner@example.invalid", "Invoice", "Invoice agreement", time, "INCOMING"))
        return id
    }

    @Test fun `person date source and thread constraints also exclude unrelated saved memory`() = runBlocking {
        db.people().save(PersonAlias("mail:asha@example.invalid", "Asha Mwita", 1, "asha"))
        db.contacts().save(PersonContact("asha", null, "Asha Mwita", 1))
        val correct = source("right", "2026-09-10T10:00:00Z", "Asha <asha@example.invalid>")
        val old = source("old", "2026-08-10T10:00:00Z", "Asha <asha@example.invalid>")
        source("wrong-person", "2026-09-10T10:00:00Z", "Juma <juma@example.invalid>")
        source("wrong-thread", "2026-09-10T10:00:00Z", "Asha <asha@example.invalid>", thread = "other-thread")
        source("wrong-source", "2026-09-10T10:00:00Z", "Asha <asha@example.invalid>", source = "android_sms")
        val august = Instant.parse("2026-08-10T10:00:00Z").toEpochMilli()
        db.memory().insert(MemoryItem("old-memory", old, "Asha Mwita", "Invoice was approved in August", "OWNER_NOTE", 100, august, august,
            validUntil = Instant.parse("2026-09-01T00:00:00Z").toEpochMilli()))
        val answer = AssistantEngine(app, Clock.fixed(now, ZoneOffset.UTC)).answer("search Asha invoice September source:email thread:invoice-thread")
        assertEquals(listOf(correct), answer.sources)
        assertFalse(answer.text.contains("approved in August"))
        assertTrue(answer.evidence.all { it.sourceId == correct })
    }

    @Test fun `a shared first name asks instead of merging the evidence`() = runBlocking {
        db.contacts().save(PersonContact("one", null, "Asha Mwita", 1))
        db.contacts().save(PersonContact("two", null, "Asha Juma", 1))
        val answer = AssistantEngine(app).answer("search Asha invoice")
        assertTrue(answer.text.contains("Which Asha"))
        assertTrue(answer.sources.isEmpty())
        val resolved = SearchScope.resolve("Asha Mwita invoice", now,
            listOf(PersonAlias("mail:asha@example.invalid", "Asha Mwita", 1, "one")), db.contacts().all())
        assertTrue(resolved.person!!.ambiguous.isEmpty())
    }

    @Test fun `semantic eligibility uses the same scope before ranking`() {
        val scope = SearchScope.resolve("Asha invoice September source:email thread:invoice-thread", now,
            listOf(PersonAlias("mail:asha@example.invalid", "Asha", 1)), emptyList())
        val at = Instant.parse("2026-09-10T10:00:00Z").toEpochMilli()
        assertTrue(scope.includes("email_imap", at, listOf("Asha <asha@example.invalid>"), "invoice-thread"))
        assertFalse(scope.includes("email_imap", at, listOf("Juma <juma@example.invalid>"), "invoice-thread"))
        assertFalse(scope.includes("android_sms", at, listOf("Asha <asha@example.invalid>"), "invoice-thread"))
        assertFalse(scope.includes("email_imap", now.toEpochMilli(), listOf("Asha <asha@example.invalid>"), "invoice-thread"))
        assertFalse(scope.includes("email_imap", at, listOf("Asha <asha@example.invalid>"), "other-thread"))
    }

    @Test fun `forgetting source vectors purges all passage vectors too`() = runBlocking {
        val id = source("forget", "2026-09-10T10:00:00Z", "asha@example.invalid")
        db.semantic().indexed(SemanticVector(id, "model", byteArrayOf(1), 1), listOf(
            SemanticPassage(id, 0, 12, "model", VectorMath.encode(floatArrayOf(1f, 0f))),
            SemanticPassage(id, 10, 20, "model", VectorMath.encode(floatArrayOf(0f, 1f)))))
        assertEquals(2, db.semantic().passagePage("model", "", -1, 10).size)
        db.semantic().forget(listOf(id))
        assertTrue(db.semantic().passagePage("model", "", -1, 10).isEmpty())
    }
}
