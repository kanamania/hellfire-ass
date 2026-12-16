package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.hellfire.ass.clarification.*
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.insights.PersonAlias
import com.hellfire.ass.security.BackupPlanner
import com.hellfire.ass.security.PortableBackup
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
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
import org.json.JSONObject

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
    private suspend fun captured(source: String, text: String, key: String = "1", sender: String = "SELCOM"): String {
        val at = System.currentTimeMillis()
        return app.events.store(NotificationSnapshot(key, "fixture", at, at, source = source,
            fields = mapOf("text" to listOf(text), "sender_hint" to listOf(sender))), app.packageName)!!.id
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
    @Test fun recognized_balance_only_needs_no_payment_question_but_unparsed_payment_does() = runBlocking {
        val balance = captured("android_sms", "Available balance TZS 20000", "balance")
        app.finances.collect(balance, System.currentTimeMillis(), "SELCOM", "Available balance TZS 20000")
        Clarifications.collect(app, db.events().find(balance)!!, "FINANCE_CANDIDATE")
        assertTrue(db.clarifications().open().isEmpty())
        val unclear = captured("android_sms", "Payment was deducted. Available balance TZS 20000", "unclear-payment")
        Clarifications.collect(app, db.events().find(unclear)!!, "FINANCE_CANDIDATE")
        assertEquals("PAYMENT_DETAILS", db.clarifications().open().single().kind)
    }

    @Test fun a_late_payment_candidate_is_updated_instead_of_silently_conflicting() = runBlocking {
        val id = captured("android_sms", "Payment details for the invoice are unclear")
        Clarifications.collect(app, db.events().find(id)!!, "FINANCE_CANDIDATE")
        val question = db.clarifications().open().single()
        assertEquals("PAYMENT_DETAILS", question.kind)
        db.finances().addAccount(FinanceAccount("wallet", "Wallet"))
        db.finances().candidate(FinanceCandidate("late-payment", id, provider = "MANUAL", reference = null,
            kind = "INCOME", amount = 4000, fee = 50, merchant = null, evidence = "Synthetic", occurredAt = System.currentTimeMillis()))
        Clarifications.answer(app, question.id, "PAYMENT", "wallet", "Income", "", "", "", "", false)
        val candidate = db.finances().allCandidates().single()
        assertEquals("late-payment", candidate.id)
        assertEquals("INCOME", candidate.kind)
        assertEquals(4000L, candidate.amount)
        assertEquals(50L, candidate.fee)
        assertEquals("wallet", candidate.accountId)
        assertEquals("Income", candidate.category)
        assertEquals(0, db.finances().entryCount())
        assertTrue(db.clarifications().open().isEmpty())
        Clarifications.collect(app, db.events().find(id)!!, "FINANCE_CANDIDATE")
        assertTrue(db.clarifications().open().isEmpty())
    }

    @Test fun reconciliation_backfills_real_payments_and_closes_old_notice_questions() = runBlocking {
        val text = "Imethibitishwa. Tsh10,000.00 imetumwa kwa LUKU kwenye akaunti namba 12345678901."
        val payment = captured("android_sms", text, "payment", "M-PESA")
        val notice = captured("android_sms", "Umefikia 80% ya matumizi ya MB za kifurushi chako.", "usage")
        val now = System.currentTimeMillis()
        for (id in listOf(payment, notice)) db.clarifications().insert(
            CaptureQuestion("details:$id", id, "PAYMENT_DETAILS", id, createdAt = now, updatedAt = now, notBefore = now))
        repeat(2) { Clarifications.reconcile(app) }
        val candidate = db.finances().allCandidates().single()
        val question = db.clarifications().open().single()
        assertEquals("EXPENSE", candidate.kind)
        assertEquals("Utilities", candidate.category)
        assertEquals("PAYMENT", question.kind)
        assertEquals(candidate.id, question.targetId)
        assertEquals("RESOLVED", db.clarifications().find("details:$notice")!!.state)

        db.finances().addAccount(FinanceAccount("wallet", "Wallet", "MPESA"))
        Clarifications.reconcile(app)
        assertTrue(db.clarifications().open().isEmpty())
        assertEquals("wallet", db.finances().findCandidate(candidate.id)!!.accountId)
        assertEquals(0, db.finances().entryCount())
    }

    @Test fun legacy_parser_corrections_apply_to_review_only() = runBlocking {
        val text = "QK12ABC3D4 Confirmed. TEST SHOP has received Tsh 25000."
        val pending = "Dear Customer, your Instant Payment transfer request for TZS 50,000 has been received and is being processed."
        val now = System.currentTimeMillis()
        suspend fun legacy(id: String, sender: String, provider: String, body: String, state: String, amount: Long, ref: String?) {
            val source = captured("android_sms", body, id, sender)
            db.finances().candidate(FinanceCandidate(id, source, provider = provider, reference = ref,
                kind = "INCOME", amount = amount, fee = 0, merchant = null, evidence = body, occurredAt = now, state = state))
            db.clarifications().insert(CaptureQuestion("q:$id", source, "PAYMENT", id, createdAt = now, updatedAt = now, notBefore = now))
        }
        legacy("recipient", "M-PESA", "MPESA", text, "REVIEW", 25_000L, "QK12ABC3D4")
        legacy("pending", "DTB", "DTB", pending, "REVIEW", 50_000L, null)
        legacy("approved", "M-PESA", "MPESA", text.replace("QK12ABC3D4", "QK12ABC3D5"), "APPROVED", 25_000L, "QK12ABC3D5")
        Clarifications.reconcile(app)
        assertEquals("EXPENSE", db.finances().findCandidate("recipient")!!.kind)
        assertEquals("REJECTED", db.finances().findCandidate("pending")!!.state)
        assertEquals("INCOME", db.finances().findCandidate("approved")!!.kind)
        assertEquals("q:recipient", db.clarifications().open().single().id)
    }

    @Test fun reconciliation_reaches_questions_beyond_the_open_list_limit() = runBlocking {
        val source = captured("android_sms", "Payment notice", "old")
        val notice = captured("android_sms", "Umefikia 80% ya matumizi ya MB za kifurushi chako.", "new")
        val now = System.currentTimeMillis()
        db.withTransaction {
            repeat(500) { index ->
                val id = "task-$index"
                db.tasks().insert(AssistantTask(id, source, "Review invoice", now + 60_000L, party = "UNKNOWN",
                    evidence = "Synthetic", createdAt = now, updatedAt = now))
                db.clarifications().insert(CaptureQuestion("q:$id", source, "TASK", id, createdAt = now, updatedAt = now, notBefore = now))
            }
            db.clarifications().insert(CaptureQuestion("q:notice", notice, "PAYMENT_DETAILS", notice,
                createdAt = now + 1L, updatedAt = now, notBefore = now))
        }
        Clarifications.reconcile(app)
        assertEquals("RESOLVED", db.clarifications().find("q:notice")!!.state)
        assertEquals(500, db.clarifications().openIdsForReconciliation().size)
    }

    @Test fun generic_questions_follow_the_derived_record_and_clear_when_handled_elsewhere() = runBlocking {
        val id = captured("email_imap", "Payment for the invoice needs context")
        Clarifications.collect(app, db.events().find(id)!!, "UNCLASSIFIED")
        val generic = db.clarifications().open().single()
        assertEquals("PURPOSE", generic.kind)
        db.finances().addAccount(FinanceAccount("wallet", "Wallet"))
        db.finances().candidate(FinanceCandidate("later", id, provider = "MANUAL", reference = null,
            kind = "INCOME", amount = 4000, fee = 0, merchant = null, evidence = "Synthetic", occurredAt = System.currentTimeMillis()))
        Clarifications.reconcile(app)
        val specific = db.clarifications().open().single()
        assertEquals("PAYMENT", specific.kind)
        assertEquals("later", specific.targetId)
        assertEquals("RESOLVED", db.clarifications().find(generic.id)!!.state)
        db.finances().suggestReview("later", "wallet", "Income")
        Clarifications.reconcile(app)
        assertTrue(db.clarifications().open().isEmpty())
        assertThrows(IllegalArgumentException::class.java) { runBlocking {
            Clarifications.answer(app, generic.id, "PAYMENT", "wallet", "Food", "4000", "", "", "", false, paymentKind = "EXPENSE")
        } }
        assertEquals("Income", db.finances().findCandidate("later")!!.category)
    }

    @Test fun late_source_task_is_reused_and_replay_cannot_ask_the_answered_question_again() = runBlocking {
        val id = captured("whatsapp_web", "I will send the invoice sometime")
        Clarifications.collect(app, db.events().find(id)!!, "UNCLASSIFIED")
        val generic = db.clarifications().open().single()
        val now = System.currentTimeMillis()
        db.tasks().insert(AssistantTask("later-task", id, "Send invoice", now + 3600_000, party = "UNKNOWN",
            evidence = "Synthetic", createdAt = now, updatedAt = now))
        val due = TaskTime.display(now + 7200_000)
        Clarifications.answer(app, generic.id, "TASK", null, null, "", "Send corrected invoice", due, "OTHER", false)
        val task = db.tasks().all().single()
        assertEquals("later-task", task.id)
        assertEquals("Send corrected invoice", task.title)
        assertEquals("OTHER", task.party)
        assertEquals("REVIEW", task.state)
        assertTrue(db.tasks().active().isEmpty())
        Clarifications.collect(app, db.events().find(id)!!, "UNCLASSIFIED")
        assertTrue(db.clarifications().open().isEmpty())
    }

    @Test fun unparsed_payment_requires_explicit_amount_meaning() = runBlocking {
        val id = captured("android_sms", "Payment for the invoice needs details")
        Clarifications.collect(app, db.events().find(id)!!, "FINANCE_CANDIDATE")
        val q = db.clarifications().open().single()
        db.finances().addAccount(FinanceAccount("wallet", "Wallet"))
        assertThrows(IllegalArgumentException::class.java) { runBlocking {
            Clarifications.answer(app, q.id, "PAYMENT", "wallet", "Income", "4000", "", "", "", false)
        } }
        assertTrue(db.finances().allCandidates().isEmpty())
        assertEquals("OPEN", db.clarifications().find(q.id)!!.state)
        Clarifications.answer(app, q.id, "PAYMENT", "wallet", "Income", "4000", "", "", "", false, paymentKind = "INCOME")
        assertEquals("INCOME", db.finances().allCandidates().single().kind)
        assertEquals(0, db.finances().entryCount())
    }

    @Test fun cleared_sources_close_generic_questions_and_refuse_stale_answers() = runBlocking {
        val id = captured("email_imap", "I will send the invoice sometime")
        Clarifications.collect(app, db.events().find(id)!!, "UNCLASSIFIED")
        val q = db.clarifications().open().single()
        db.openHelper.writableDatabase.execSQL("UPDATE source_event SET contentAvailable=0 WHERE id=?", arrayOf(id))
        Clarifications.reconcile(app)
        assertTrue(db.clarifications().open().isEmpty())
        assertThrows(IllegalArgumentException::class.java) { runBlocking {
            Clarifications.answer(app, q.id, "MESSAGE", null, null, "", "", "", "", false)
        } }
        assertTrue(db.tasks().all().isEmpty())
    }

    @Test fun corroborated_notification_and_linked_message_produce_one_task_question() = runBlocking {
        val at = System.currentTimeMillis()
        val body = "I will send the invoice tomorrow"
        db.people().save(PersonAlias("tel:712345678", "Asha", at, "person-asha"))
        suspend fun source(key: String, kind: String, sender: String) = app.events.store(
            NotificationSnapshot(key, if (kind == "android_notification") "com.whatsapp" else "fixture", at, at,
                source = kind, fields = mapOf("text" to listOf(body), "sender_hint" to listOf(sender), "category" to listOf("msg"))), app.packageName)!!.id
        val notification = source("notification", "android_notification", "Asha")
        val relay = source("relay", "whatsapp_web", "+255712345678")
        for ((id, taskId) in listOf(notification to "task-a", relay to "task-b")) {
            db.tasks().insert(AssistantTask(taskId, id, "Send invoice", at + 86_400_000, party = "OTHER", evidence = body, createdAt = at, updatedAt = at))
            Clarifications.collect(app, db.events().find(id)!!, "MESSAGE", at)
        }
        assertEquals(1, db.clarifications().open().size)
        assertEquals("DUPLICATE", db.tasks().task("task-b")!!.state)
        assertEquals("REVIEW", db.tasks().task("task-a")!!.state)
    }

    @Test fun backup_preserves_prompt_opt_out_and_integer_delay() {
        val keys = BackupPlanner.settings.first { it.first == "capture" }.second
        assertTrue("clarify_after_capture" in keys && "clarify_delay_minutes" in keys)
        val settings = JSONObject().put("capture", JSONObject().put("clarify_after_capture", false).put("clarify_delay_minutes", 9))
        PortableBackup(app).applySettings(JSONObject().put("settings", settings))
        assertFalse(app.getSharedPreferences("capture", 0).getBoolean("clarify_after_capture", true))
        assertEquals(9, app.getSharedPreferences("capture", 0).getInt("clarify_delay_minutes", 2))
    }
}
