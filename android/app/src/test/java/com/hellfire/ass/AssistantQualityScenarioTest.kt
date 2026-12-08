package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.hellfire.ass.assistant.AssistantConversation
import com.hellfire.ass.assistant.AssistantEngine
import com.hellfire.ass.clarification.Clarifications
import com.hellfire.ass.communications.CommunicationMessage
import com.hellfire.ass.contacts.PersonContact
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.insights.PersonAlias
import com.hellfire.ass.processing.EventProcessor
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.tasks.TaskScheduler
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
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.KeyGenerator

/** Separate synthetic life scenarios through real Room/capture/retrieval APIs; never a model accuracy claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistantQualityScenarioTest {
    private lateinit var app: HellFireApp
    private lateinit var db: EventDatabase
    private val dataset get() = JSONObject(javaClass.classLoader!!.getResource("eval/assistant-scenarios.json")!!.readText())
    private val now get() = Instant.parse(dataset.getString("clock"))
    private val clock get() = Clock.fixed(now, ZoneOffset.UTC)

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        app = HellFireApp()
        ReflectionHelpers.callInstanceMethod<Unit>(app, "attach", ClassParameter.from(Context::class.java, context))
        ReflectionHelpers.setField(app, "database\$delegate", lazyOf(db))
        ReflectionHelpers.setField(app, "cipher\$delegate", lazyOf(PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())))
    }
    @After fun close() { app.captureScope.coroutineContext[kotlinx.coroutines.Job]?.cancel(); db.close() }

    private suspend fun seed(): Map<String, String> {
        db.contacts().save(PersonContact("asha", null, "Asha Mwita", 1))
        db.contacts().save(PersonContact("juma", null, "Juma Ali", 1))
        db.people().save(PersonAlias("mail:asha@example.invalid", "Asha Mwita", 1, "asha"))
        db.people().save(PersonAlias("tel:712345678", "Asha Mwita", 1, "asha"))
        db.people().save(PersonAlias("mail:juma@example.invalid", "Juma Ali", 1, "juma"))
        val sources = dataset.getJSONArray("sources")
        return (0 until sources.length()).associate { index ->
            val row = sources.getJSONObject(index)
            val at = Instant.parse(row.getString("at")).toEpochMilli()
            val id = row.getString("id")
            val source = row.getString("source")
            val stored = app.events.store(NotificationSnapshot(id, "synthetic.fixture", at, at, source = source,
                fields = mapOf("text" to listOf(row.getString("body")), "sender_hint" to listOf(row.getString("sender")))), app.packageName)!!.id
            db.communications().message(CommunicationMessage(id, when (source) { "whatsapp_web" -> "WHATSAPP_WEB"; "telegram" -> "TELEGRAM"; else -> "EMAIL_IMAP" },
                "fixture", id, stored, row.getString("thread"), row.getString("sender"), "owner@example.invalid", "",
                row.getString("body"), at, "INCOMING"))
            id to stored
        }
    }

    private fun report(name: String, metrics: JSONObject, cases: JSONArray) {
        File("build/reports").mkdirs()
        File("build/reports/assistant-quality-$name.json").writeText(JSONObject().put("schema_version", 1)
            .put("synthetic", true).put("evidence_class", "host_synthetic").put("actual_model_inference", false)
            .put("set", dataset.getString("set")).put("metrics", metrics).put("cases", cases).toString(2) + "\n")
    }

    @Test fun `separate bilingual cross-source cases preserve requested evidence scope`() = runBlocking {
        val ids = seed()
        val questions = dataset.getJSONArray("queries")
        val engine = AssistantEngine(app, clock)
        val results = JSONArray()
        var matched = 0; var expectedCount = 0; var correct = 0
        for (i in 0 until questions.length()) {
            val q = questions.getJSONObject(i)
            val expected = q.getJSONArray("expected").let { a -> (0 until a.length()).map { ids.getValue(a.getString(it)) }.toSet() }
            val answer = engine.searchEvidence(q.getString("query").substringAfter(' '))
            val found = answer.sources.take(10).toSet()
            matched += expected.count { it in found }; expectedCount += expected.size
            if (found == expected) correct++
            results.put(JSONObject().put("query", q.getString("query")).put("language", q.getString("language"))
                .put("expected", JSONArray(expected.toList())).put("retrieved", JSONArray(found.toList())).put("exact_scope", found == expected))
        }
        report("retrieval", JSONObject().put("scenario_completion", JSONObject().put("passed", correct).put("total", questions.length()))
            .put("retrieval_recall_at_10", JSONObject().put("matched", matched).put("expected", expectedCount)), results)
        assertEquals(results.toString(2), questions.length(), correct)
    }

    @Test fun `context follows the topic while changing month and never transfers between surfaces`() = runBlocking {
        val ids = seed()
        val conversation = AssistantConversation(app, clock)
        val first = conversation.respond("search Asha invoice September", "ask")
        assertEquals(setOf(ids.getValue("mail-sept"), ids.getValue("wa-sept")), first.sources.toSet())
        val changed = conversation.respond("What about that in October?", "ask")
        assertEquals(setOf(ids.getValue("mail-oct")), changed.sources.toSet())
        val third = conversation.respond("When did she say that?", "ask")
        assertEquals(setOf(ids.getValue("mail-oct")), third.sources.toSet())
        val voice = conversation.respond("What about that?", "voice")
        assertTrue("Ask evidence must not leak into a fresh voice session", voice.sources.isEmpty())
        assertTrue(db.communications().allDrafts().isEmpty())
        assertEquals(0, db.finances().entryCount())
        report("conversation", JSONObject().put("scenario_completion", JSONObject().put("passed", 1).put("total", 1)),
            JSONArray().put(JSONObject().put("case", "topic-month-change-and-surface-isolation").put("completed", true)))
    }

    @Test fun `daytime clarification survives replay and leaves only unresolved questions for evening`() = runBlocking {
        val at = now.toEpochMilli()
        val inputs = listOf(
            NotificationSnapshot("sms-provider:901", "android.provider.Telephony.Sms", at, at, source = "android_sms", kind = "INCOMING",
                provenance = mapOf("provider_row_id" to "901"), fields = mapOf("text" to listOf("Umelipa TZS 15,000 kwa DUKA. Ref SLC901"), "sender_hint" to listOf("SELCOM"))),
            NotificationSnapshot("linked:promise", "web.whatsapp", at, at, source = "whatsapp_web", kind = "INCOMING",
                fields = mapOf("text" to listOf("Nitakutumia ankara"), "sender_hint" to listOf("255712345678@c.us"))),
            NotificationSnapshot("imap:purpose", "imap.mail", at, at, source = "email_imap", kind = "INCOMING",
                fields = mapOf("text" to listOf("Please clarify the invoice purpose"), "sender_hint" to listOf("asha@example.invalid"))))
        inputs.forEach { app.events.capture(it, app.packageName) }
        suspend fun drain() = EventProcessor(db.events(), { id, time, sender, text -> app.finances.collect(id, time, sender, text) },
            { id, time, text, outgoing -> TaskScheduler.collect(app, id, time, text, outgoing) },
            clarify = { event, label -> Clarifications.collect(app, event, label, at) }) { app.cipher }.drain()
        drain()
        val initial = db.clarifications().open()
        assertEquals(3, initial.size)
        assertTrue(initial.all { it.notBefore in (at + 60_000)..(at + 15 * 60_000) })
        db.finances().addAccount(FinanceAccount("cash", "Cash"))
        val payment = initial.single { it.kind == "PAYMENT" }
        Clarifications.answer(app, payment.id, "PAYMENT", "cash", "Food", "", "", "", "OWNER", false)
        val purpose = initial.single { it.kind == "PURPOSE" }
        Clarifications.answer(app, purpose.id, "MESSAGE", null, null, "", "", "", "OWNER", false, "Personal quotation")
        val pending = initial.single { it.kind == "TASK_DETAILS" }
        // This host scenario verifies durable Later state; Android worker/notification delivery is a separate gate.
        db.clarifications().defer(pending.id, at + 30 * 60_000L, at)
        inputs.forEach { app.events.capture(it, app.packageName) }
        drain(); Clarifications.reconcile(app)
        assertEquals(listOf(pending.id), db.clarifications().open().map { it.id })
        assertEquals(1, db.finances().allCandidates().size)
        assertEquals(0, db.finances().entryCount())
        assertTrue(db.tasks().active().isEmpty())
        assertTrue(db.communications().allDrafts().isEmpty())
        report("clarification", JSONObject().put("scenario_completion", JSONObject().put("passed", 1).put("total", 1)),
            JSONArray().put(JSONObject().put("case", "capture-clarify-defer-redeliver-evening")
                .put("initial_questions", initial.size).put("resolved_during_day", 2).put("evening_questions", 1)
                .put("duplicate_questions", 0).put("ledger_posts_without_posting_approval", 0)))
    }
}
