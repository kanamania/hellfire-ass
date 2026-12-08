package com.hellfire.ass

import android.app.Application
import androidx.room.Room
import com.hellfire.ass.data.EventDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Data-dependent migrations run against real rows (synthetic data only). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MigrationWithRowsTest {
    private val context = RuntimeEnvironment.getApplication()
    private fun migrate(name: String) = Room.databaseBuilder(context, EventDatabase::class.java, name).addMigrations(*EventDatabase.ALL_MIGRATIONS).build()
    private fun event(db: android.database.sqlite.SQLiteDatabase, id: String, source: String) =
        db.execSQL("INSERT INTO source_event VALUES (?, ?, ?, 'fixture', 1, 2, 'POSTED', 'hash', X'01', 1, 0, 0, 1, 'captured')", arrayOf(id, source, "ext-$id"))
    private fun task(db: android.database.sqlite.SQLiteDatabase, id: String, source: String, party: String, state: String) =
        db.execSQL("INSERT INTO assistant_task (id,sourceId,title,dueAt,timezone,party,evidence,state,createdAt,updatedAt,nextAlertAt,lastAlertAt,alertCount) VALUES (?,?,'Synthetic',100,'Africa/Dar_es_Salaam',?,'fixture',?,1,1,NULL,NULL,0)",
            arrayOf(id, source, party, state))

    @Test fun `migrations 9 to 11 fill completion time and promise direction from existing rows`() = runBlocking {
        val name = "synthetic-9.db"
        MigrationFixture.create(context, name, 9) { old ->
            event(old, "notif", "android_notification"); event(old, "own", "owner_entry")
            task(old, "done-audited", "notif", "OWNER", "DONE"); task(old, "done-unknown", "notif", "OWNER", "DONE")
            task(old, "theirs", "notif", "OTHER", "ACTIVE"); task(old, "typed", "own", "OWNER", "ACTIVE")
            old.execSQL("INSERT INTO action_audit VALUES ('a1', 'done-audited', 'OWNER_TASK_DONE', 'DONE', 777, NULL)")
        }
        val db = migrate(name)
        try {
            assertEquals(777L, db.tasks().task("done-audited")!!.completedAt)
            assertNull(db.tasks().task("done-unknown")!!.completedAt)
            assertEquals("I_OWE", db.tasks().task("done-audited")!!.direction)
            assertEquals("OWED_TO_ME", db.tasks().task("theirs")!!.direction)
            assertEquals("NONE", db.tasks().task("typed")!!.direction)
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun `migration 15 to 16 links debts and aliases to contacts`() = runBlocking {
        val name = "synthetic-15.db"
        MigrationFixture.create(context, name, 15) { old ->
            old.execSQL("INSERT INTO debt_entry VALUES ('d1','Synthetic Asha',5000,'OWED_TO_ME','note',1,NULL,NULL,2)")
            old.execSQL("INSERT INTO person_alias VALUES ('tel:712345678','Synthetic Juma',1)")
        }
        val db = migrate(name)
        try {
            val keys = db.contacts().all().associate { it.displayName to it.personKey }
            assertEquals("n:synthetic asha", keys["Synthetic Asha"])
            assertEquals("n:synthetic juma", keys["Synthetic Juma"])
            db.openHelper.readableDatabase.query("SELECT personKey FROM debt_entry WHERE id = 'd1'").use { it.moveToFirst(); assertEquals("n:synthetic asha", it.getString(0)) }
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun `migration 17 to 18 keeps media rows and transcripts and fills defaults`() = runBlocking {
        val name = "synthetic-17.db"
        MigrationFixture.create(context, name, 17) { old ->
            event(old, "src", "media")
            old.execSQL("INSERT INTO media_item VALUES ('m1','src','Synthetic clip','audio/mp4','AUDIO','hash',100,1,NULL,0,'READY','summary','DONE',NULL,5000)")
            old.execSQL("INSERT INTO transcript_segment VALUES ('seg1','m1','src',0,1000,'A','Synthetic words')")
        }
        val db = migrate(name)
        try {
            db.openHelper.readableDatabase.query("SELECT name, durationMs, storage, contentKind, availability FROM media_item WHERE id = 'm1'").use {
                assertTrue(it.moveToFirst())
                assertEquals("Synthetic clip", it.getString(0)); assertEquals(5000L, it.getLong(1))
                assertEquals("MANAGED", it.getString(2)); assertEquals("AUDIO", it.getString(3)); assertEquals("AVAILABLE", it.getString(4))
            }
            db.openHelper.readableDatabase.query("SELECT text FROM transcript_segment WHERE id = 'seg1'").use { assertTrue(it.moveToFirst()); assertEquals("Synthetic words", it.getString(0)) }
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun `migration 24 to 25 adds goals beside real ledger rows and tags count`() = runBlocking<Unit> {
        val name = "synthetic-24.db"
        MigrationFixture.create(context, name, 24) { old ->
            old.execSQL("INSERT INTO finance_account VALUES ('acc','Synthetic savings','MANUAL','TZS',1)")
            old.execSQL("INSERT INTO ledger_entry VALUES ('l1','acc','k1','INCOME',40000,'Income','Synthetic deposit',10,10,'l1',NULL,NULL)")
        }
        val db = migrate(name)
        try {
            assertEquals(40_000L, db.finances().balance("acc"))
            db.goals().save(com.hellfire.ass.finance.SavingsGoal("g1", "Synthetic phone", 100_000, null, "acc", 1))
            db.goals().tag(com.hellfire.ass.finance.GoalEntry("l1", "g1", 2))
            assertEquals(40_000L, db.goals().saved("g1"))
            db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            assertThrows(Exception::class.java) { db.openHelper.writableDatabase.execSQL("DELETE FROM ledger_entry WHERE id = 'l1'") }
        } finally { db.close(); context.deleteDatabase(name) }
    }

    @Test fun `migration 25 to 26 adds references beside real events and deletes follow the source`() = runBlocking<Unit> {
        val name = "synthetic-25.db"
        MigrationFixture.create(context, name, 25) { old -> event(old, "e1", "android_sms"); event(old, "e2", "android_sms") }
        val db = migrate(name)
        try {
            assertEquals(2, db.events().find("e1")?.let { 2 } ?: 0)
            db.references().insert(com.hellfire.ass.memory.ReferenceItem("r1", "TIN", "6789", byteArrayOf(1, 2), "e1", null, "synthetic", 1, 1))
            db.references().insert(com.hellfire.ass.memory.ReferenceItem("r2", "TIN", "1234", byteArrayOf(3), "e2", null, "synthetic", 1, 1))
            db.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            db.events().deleteIds(listOf("e1"))
            assertEquals(listOf("r2"), db.references().all().map { it.id })
        } finally { db.close(); context.deleteDatabase(name) }
    }
}
