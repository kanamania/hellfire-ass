package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.hellfire.ass.assistant.AssistantCommands
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.assistant.SupervisedPlans
import com.hellfire.ass.communications.OutboundDraft
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.events.NotificationSnapshot
import com.hellfire.ass.finance.FinanceAccount
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.library.ActionRecord
import com.hellfire.ass.security.PayloadCipher
import com.hellfire.ass.tasks.AssistantTask
import kotlinx.coroutines.flow.first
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
import javax.crypto.KeyGenerator

/** Real database/cipher paths with synthetic evidence; no provider accounts, model or external sends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlanRecoveryTest {
    private lateinit var app: HellFireApp
    private lateinit var db: EventDatabase
    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        app = HellFireApp()
        ReflectionHelpers.callInstanceMethod<Unit>(app, "attach", ClassParameter.from(Context::class.java, context))
        ReflectionHelpers.setField(app, "database\$delegate", lazyOf(db))
        ReflectionHelpers.setField(app, "cipher\$delegate", lazyOf(PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())))
    }
    @After fun close() = db.close()
    private suspend fun captured(key: String = "agreement"): String {
        val at = System.currentTimeMillis()
        return app.events.store(NotificationSnapshot(key, "fixture.plan", at, at, source = "owner_share",
            fields = mapOf("text" to listOf("Synthetic supplier agreed to provide the invoice before our meeting."))), app.packageName)!!.id
    }
    private suspend fun record(id: String): ActionRecord = requireNotNull(db.inbox().action(id))
    private suspend fun meeting(): Pair<String, String> {
        val source = captured()
        val plan = SupervisedPlans.create(app, "MEETING", listOf(source))
        SupervisedPlans.acknowledge(app, plan, "EVIDENCE")
        SupervisedPlans.acknowledge(app, plan, "COMMITMENTS")
        return plan to source
    }
    private fun notes(text: String) = OwnerCommand.Remember("Meeting preparation: $text", "Meeting preparation", text)
    private suspend fun receipt(): Pair<String, LedgerEntry> {
        val source = captured("receipt")
        db.finances().addAccount(FinanceAccount("wallet", "Synthetic wallet"))
        db.finances().candidate(FinanceCandidate("receipt-payment", source, provider = "MANUAL", reference = "synthetic-receipt",
            kind = "EXPENSE", amount = 15_000, fee = 0, merchant = null, evidence = "Synthetic receipt", occurredAt = System.currentTimeMillis()))
        app.finances.approve("receipt-payment", "wallet", "EXPENSE", "Other", "Synthetic receipt")
        val entry = db.finances().entriesFor(source).single()
        val plan = SupervisedPlans.create(app, "RECEIPT", listOf(source))
        SupervisedPlans.acknowledge(app, plan, "EVIDENCE")
        SupervisedPlans.choosePayment(app, plan, entry.id)
        return plan to entry
    }

    @Test fun replacing_notes_discards_the_old_proposal_and_only_the_new_one_can_execute() = runBlocking {
        val (plan, _) = meeting()
        val first = notes("First preparation notes")
        val second = notes("Updated preparation notes")
        SupervisedPlans.attachProposal(app, plan, "NOTES", first)
        SupervisedPlans.attachProposal(app, plan, "NOTES", second)
        assertEquals("DISCARDED", db.ownerCommands().find(first.proposalId)!!.state)
        assertEquals("PROPOSED", db.ownerCommands().find(second.proposalId)!!.state)
        assertTrue(runCatching { AssistantCommands.execute(app, first) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(db.memory().items().first().isEmpty())
        AssistantCommands.execute(app, second)
        SupervisedPlans.reconcile(app, plan)
        assertEquals("EXECUTED", record(plan).state)
        assertEquals("Updated preparation notes", db.memory().items().first().single().text)
        assertTrue(db.communications().allDrafts().isEmpty())
    }

    @Test fun cancelling_a_plan_discards_its_outstanding_proposal_and_never_applies_it_on_reconcile() = runBlocking {
        val (plan, _) = meeting()
        val command = notes("Cancelled preparation")
        SupervisedPlans.attachProposal(app, plan, "NOTES", command)
        SupervisedPlans.cancel(app, plan)
        assertEquals("DISMISSED", record(plan).state)
        assertEquals("DISCARDED", db.ownerCommands().find(command.proposalId)!!.state)
        assertTrue(runCatching { AssistantCommands.execute(app, command) }.exceptionOrNull() is IllegalArgumentException)
        SupervisedPlans.reconcile(app, plan)
        assertEquals(listOf("EVIDENCE", "COMMITMENTS"), SupervisedPlans.completed(record(plan)))
        assertTrue(db.memory().items().first().isEmpty())
        assertEquals(0, db.finances().entryCount())
    }

    @Test fun changed_source_hash_blocks_reconciliation_without_undoing_an_already_approved_note() = runBlocking {
        val (plan, source) = meeting()
        val command = notes("Owner approved preparation notes")
        SupervisedPlans.attachProposal(app, plan, "NOTES", command)
        AssistantCommands.execute(app, command)
        db.openHelper.writableDatabase.execSQL("UPDATE source_event SET payloadHash=? WHERE id=?", arrayOf("changed-fixture-hash", source))
        assertTrue(runCatching { SupervisedPlans.liveSources(app, record(plan)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { SupervisedPlans.reconcile(app, plan) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("NOTES", SupervisedPlans.current(record(plan)))
        assertEquals("Owner approved preparation notes", db.memory().items().first().single().text)
    }

    @Test fun applied_reminder_does_not_finish_a_followup_until_pending_scheduling_is_reconciled() = runBlocking {
        val source = captured()
        val plan = SupervisedPlans.create(app, "FOLLOW_UP", listOf(source))
        SupervisedPlans.acknowledge(app, plan, "EVIDENCE")
        val draft = OwnerCommand.Draft("email synthetic@example.invalid: Invoice", "EMAIL_IMAP", "synthetic@example.invalid", "Invoice", "Please send the invoice.")
        SupervisedPlans.attachProposal(app, plan, "DRAFT", draft)
        // Durable rows at the post-commit boundary: a draft exists, but no transport was invoked.
        db.communications().draft(OutboundDraft("saved-draft", "EMAIL_IMAP", "synthetic-account", draft.recipient, draft.subject, draft.body, System.currentTimeMillis()))
        assertEquals(1, db.ownerCommands().applied(draft.proposalId, System.currentTimeMillis(), "Draft saved", false, null))
        SupervisedPlans.reconcile(app, plan)
        assertEquals("REMINDER", SupervisedPlans.current(record(plan)))
        val at = System.currentTimeMillis()
        val reminder = OwnerCommand.Remind("remind me about the invoice tomorrow", "Follow up invoice", at + 86_400_000L)
        SupervisedPlans.attachProposal(app, plan, "REMINDER", reminder)
        db.tasks().insert(AssistantTask("followup-task", source, reminder.title, reminder.dueAt, party = "OWNER", evidence = "Owner approved reminder",
            state = "ACTIVE", createdAt = at, updatedAt = at, nextAlertAt = at + 1000))
        assertEquals(1, db.ownerCommands().applied(reminder.proposalId, at, "Reminder saved", true, "followup-task"))
        SupervisedPlans.reconcile(app, plan)
        assertEquals("REMINDER", SupervisedPlans.current(record(plan)))
        assertEquals("PROPOSED", record(plan).state)
        db.ownerCommands().scheduled(reminder.proposalId)
        SupervisedPlans.reconcile(app, plan)
        assertEquals("EXECUTED", record(plan).state)
        assertEquals(1, db.tasks().active().size)
        assertEquals("DRAFT", db.communications().allDrafts().single().state)
    }

    @Test fun reversing_alone_keeps_receipt_open_and_corrected_posting_completes_it() = runBlocking {
        val (plan, original) = receipt()
        app.finances.reverse(original.id)
        SupervisedPlans.reconcile(app, plan)
        assertEquals("CORRECTION", SupervisedPlans.current(record(plan)))
        assertEquals(0L, db.finances().balance("wallet"))
        assertTrue(runCatching { SupervisedPlans.noCorrectionNeeded(app, plan) }.exceptionOrNull() is IllegalArgumentException)
        app.finances.approve("receipt-payment", "wallet", "EXPENSE", "Fuel", "Reviewed receipt")
        SupervisedPlans.reconcile(app, plan)
        assertEquals("EXECUTED", record(plan).state)
        assertEquals(-15_000L, db.finances().balance("wallet"))
        assertEquals(3, db.finances().entryCount())
    }

    @Test fun receipt_resolution_follows_repeated_reversals_to_the_live_corrected_posting() = runBlocking {
        val (plan, original) = receipt()
        app.finances.reverse(original.id)
        app.finances.approve("receipt-payment", "wallet", "EXPENSE", "Fuel", "First correction")
        val corrected = db.finances().allEntries().single { it.reversesId == null && !db.finances().reversed(it.id) }
        app.finances.reverse(corrected.id)
        SupervisedPlans.reconcile(app, plan)
        assertEquals("CORRECTION", SupervisedPlans.current(record(plan)))
        app.finances.approve("receipt-payment", "wallet", "EXPENSE", "Business", "Second correction")
        SupervisedPlans.reconcile(app, plan)
        assertEquals("EXECUTED", record(plan).state)
        assertEquals(-15_000L, db.finances().balance("wallet"))
        assertEquals(5, db.finances().entryCount())
    }

    @Test fun explicit_no_correction_finishes_with_an_audit_and_no_ledger_mutation() = runBlocking {
        val (plan, original) = receipt()
        val before = db.finances().allEntries()
        SupervisedPlans.noCorrectionNeeded(app, plan)
        assertEquals("EXECUTED", record(plan).state)
        assertEquals(before, db.finances().allEntries())
        assertEquals(-15_000L, db.finances().balance("wallet"))
        val audit = db.communications().audits("OWNER_PLAN_NO_CORRECTION").single()
        assertEquals(plan, audit.draftId)
        assertEquals(original.id, audit.state)
    }
}
