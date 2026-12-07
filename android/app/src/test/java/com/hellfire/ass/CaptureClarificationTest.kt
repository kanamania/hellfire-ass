package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.hellfire.ass.clarification.*
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.tasks.AssistantTask
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CaptureClarificationTest {
    private lateinit var app: HellFireApp
    private lateinit var db: EventDatabase
    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        app = HellFireApp()
        ReflectionHelpers.callInstanceMethod<Unit>(app, "attach", ClassParameter.from(Context::class.java, context))
        ReflectionHelpers.setField(app, "database\$delegate", lazyOf(db))
        ReflectionHelpers.setField(app, "cipher\$delegate", lazyOf(PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())))
        // These tests inspect durable decisions; Android delivery is covered separately.
        app.getSharedPreferences("capture", 0).edit().putBoolean("clarify_after_capture", false).commit()
    }
    @After fun close() = db.close()
    private suspend fun captured(source: String, text: String, key: String = "1"): String {
        val at = System.currentTimeMillis()
        return app.events.store(NotificationSnapshot(key, "fixture", at, at, source = source,
            fields = mapOf("text" to listOf(text), "sender_hint" to listOf("SELCOM"))), app.packageName)!!.id
    }
    @Test fun missing_payment_details_are_one_question_and_do_not_post() = runBlocking {
        val id = captured("android_sms", "Umelipa TZS 15000 kwa DUKA. Ref SLC12345")
        app.finances.collect(id, System.currentTimeMillis(), "SELCOM", "Umelipa TZS 15000 kwa DUKA. Ref SLC12345")
        repeat(2) { Clarifications.collect(app, db.events().find(id)!!, "FINANCE_CANDIDATE") }
        val q = db.clarifications().open().single()
        assertEquals("PAYMENT", q.kind)
        assertEquals(0, db.finances().entryCount())
        db.finances().addAccount(FinanceAccount("wallet", "Wallet"))
        Clarifications.answer(app, q.id, "PAYMENT", "wallet", "Food", "", "", "", "", false)
        assertEquals("Food", db.finances().findCandidate(q.targetId)!!.category)
        assertTrue(db.clarifications().open().isEmpty())
        assertEquals(0, db.finances().entryCount())
    }
    @Test fun email_and_linked_messages_with_unclear_commitments_need_context() = runBlocking {
        for (source in listOf("email_imap", "whatsapp_web", "telegram")) {
            val id = captured(source, "I will send the invoice sometime", source)
            Clarifications.collect(app, db.events().find(id)!!, "UNCLASSIFIED")
        }
        assertEquals(3, db.clarifications().open().size)
        assertTrue(db.tasks().active().isEmpty())
    }
    @Test fun later_and_resolution_from_another_screen_are_durable() = runBlocking {
        val id = captured("android_sms", "I will pay the invoice")
        val now = System.currentTimeMillis()
        db.tasks().insert(AssistantTask("task", id, "Pay invoice", now + 3600_000, party = "UNKNOWN",
            evidence = "I will pay the invoice", createdAt = now, updatedAt = now))
        Clarifications.collect(app, db.events().find(id)!!, "MESSAGE")
        val q = db.clarifications().open().single()
        db.clarifications().defer(q.id, now + 1800_000, now + 1)
        assertTrue(db.clarifications().due(now + 60_000).isEmpty())
        db.tasks().close("task", "REJECTED", now + 2)
        Clarifications.reconcile(app)
        assertTrue(db.clarifications().open().isEmpty())
    }
    @Test fun noise_and_authentication_never_become_questions() = runBlocking {
        for ((index, text) in listOf("Discount offer on your next invoice", "Your verification code is 123456", "Hello, how are you?").withIndex()) {
            val id = captured("android_sms", text, index.toString())
            Clarifications.collect(app, db.events().find(id)!!, if (index == 0) "PROMOTION_CANDIDATE" else "MESSAGE")
        }
        assertTrue(db.clarifications().open().isEmpty())
    }
    @Test fun privacy_and_delay_policy_are_bounded() {
        assertEquals(1, ClarificationPolicy.delayMinutes(-1))
        assertEquals(15, ClarificationPolicy.delayMinutes(50))
        assertNull(ClarificationPolicy.missing("SYSTEM", "Payment invoice", false, false))
        assertNull(ClarificationPolicy.missing("MESSAGE", "Thanks for lunch", false, false))
    }
}
