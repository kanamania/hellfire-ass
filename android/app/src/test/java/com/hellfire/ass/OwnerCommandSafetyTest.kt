package com.hellfire.ass

import android.app.Application
import android.content.Context
import androidx.room.Room
import com.hellfire.ass.assistant.AssistantCommands
import com.hellfire.ass.assistant.CommandIdentity
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.security.PayloadCipher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.hellfire.ass.tasks.TaskScheduler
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OwnerCommandSafetyTest {
    private lateinit var db: EventDatabase
    private lateinit var app: HellFireApp

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, EventDatabase::class.java).build()
        app = HellFireApp()
        ReflectionHelpers.callInstanceMethod<Unit>(app, "attach", ClassParameter.from(Context::class.java, context))
        ReflectionHelpers.setField(app, "database\$delegate", lazyOf(db))
        ReflectionHelpers.setField(app, "cipher\$delegate", lazyOf(PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())))
    }
    @After fun close() = db.close()

    @Test fun `confirming the same proposal twice applies it once`() = runBlocking {
        val now = System.currentTimeMillis()
        val cash = OwnerCommand.Cash("log cash maji 1500", listOf("maji" to 1500L), now)
        AssistantCommands.execute(app, cash)
        assertEquals("Already applied.", AssistantCommands.execute(app, cash))
        // A restored value is a different object but retains the durable proposal identity.
        assertNotSame(cash, cash.copy())
        assertEquals("Already applied.", AssistantCommands.execute(app, cash.copy()))
        assertEquals(1, db.finances().allCandidates().size)
        val execution = db.ownerCommands().find(cash.proposalId)!!
        assertEquals("APPLIED", execution.state)
        assertNotNull(execution.approvedAt)
        // Asking again is a new proposal and applies.
        AssistantCommands.execute(app, OwnerCommand.Cash("log cash maji 1500", listOf("maji" to 1500L), now + 1))
        assertEquals(2, db.finances().allCandidates().size)
    }

    @Test fun `prepared and discarded proposals do not mutate records during recovery`() = runBlocking {
        val command = OwnerCommand.Cash("log cash maji 1500", listOf("maji" to 1500L), System.currentTimeMillis())
        AssistantCommands.prepare(app, command)
        assertEquals("PROPOSED", db.ownerCommands().find(command.proposalId)!!.state)
        AssistantCommands.recover(app)
        assertTrue(db.finances().allCandidates().isEmpty())
        AssistantCommands.discard(app, command)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { AssistantCommands.execute(app, command.copy()) } }
        assertTrue(db.finances().allCandidates().isEmpty())
    }

    @Test fun `changed proposal payload cannot reuse an existing approval identity`() = runBlocking {
        val command = OwnerCommand.Cash("log cash maji 1500", listOf("maji" to 1500L), System.currentTimeMillis())
        AssistantCommands.prepare(app, command)
        val changed = command.copy(items = listOf("maji" to 150_000L))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { AssistantCommands.execute(app, changed) } }
        assertTrue(db.finances().allCandidates().isEmpty())
        AssistantCommands.execute(app, command)
        assertEquals(1500L, db.finances().allCandidates().single().amount)
    }

    @Test fun `stale proposal needs a fresh review before its first application`() = runBlocking {
        val command = OwnerCommand.Cash("log cash maji 1500", listOf("maji" to 1500L), System.currentTimeMillis(),
            proposedAt = System.currentTimeMillis() - CommandIdentity.APPROVAL_WINDOW - 1000)
        AssistantCommands.prepare(app, command)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { AssistantCommands.execute(app, command) } }
        assertEquals("PROPOSED", db.ownerCommands().find(command.proposalId)!!.state)
        assertNull(db.ownerCommands().find(command.proposalId)!!.approvedAt)
        assertTrue(db.finances().allCandidates().isEmpty())
    }

    @Test fun `committed reminder schedules can be reconciled without reapplying the mutation`() = runBlocking {
        val now = System.currentTimeMillis()
        val command = OwnerCommand.Remind("remind me to check invoice tomorrow", "check invoice", now + 86_400_000)
        AssistantCommands.execute(app, command)
        val task = db.tasks().all().single()
        // Simulate death after the approved database commit, before pending scheduling was marked complete.
        db.openHelper.writableDatabase.execSQL("UPDATE owner_command_execution SET schedulePending = 1 WHERE id = ?", arrayOf(command.proposalId))
        AssistantCommands.recover(app)
        assertFalse(db.ownerCommands().find(command.proposalId)!!.schedulePending)
        assertEquals(listOf(task.id), db.tasks().all().map { it.id })
        assertEquals("Already applied.", AssistantCommands.execute(app, command.copy()))
        assertEquals(1, db.tasks().all().size)
    }
    @Test fun `a reminder confirmed after its time is refused and can be retried`() = runBlocking {
        val late = OwnerCommand.Remind("remind me to pay rent today 06:00", "pay rent", System.currentTimeMillis() - 3_600_000)
        assertTrue(runCatching { AssistantCommands.execute(app, late) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { AssistantCommands.execute(app, late) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(db.tasks().all().isEmpty())
    }

    @Test fun `reminder notification Done button closes the task`() = runBlocking {
        val now = System.currentTimeMillis()
        val remind = OwnerCommand.Remind("remind me to pay rent tomorrow", "pay rent", now + 86_400_000)
        AssistantCommands.execute(app, remind)
        val task = db.tasks().all().single()
        assertEquals("ACTIVE", task.state)
        val intent = TaskScheduler.actionIntent(app, task.id, "DONE")
        org.robolectric.Shadows.shadowOf(intent).savedIntent.let { saved ->
            assertEquals("hellfire://task/${task.id}?action=DONE", saved.dataString)
            com.hellfire.ass.tasks.TaskActionReceiver().onReceive(object : android.content.ContextWrapper(app) { override fun getApplicationContext() = app }, saved)
        }
        withTimeout(5_000) { while (db.tasks().task(task.id)!!.state != "DONE") delay(20) }
        assertEquals("DONE", db.tasks().task(task.id)!!.state)
    }
}
