package com.hellfire.ass

import android.app.Application
import androidx.room.Room
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.data.SourceEvent
import com.hellfire.ass.finance.*
import com.hellfire.ass.insights.MoneyData
import com.hellfire.ass.insights.MoneyInsights
import com.hellfire.ass.insights.MoneyInsights.Ask
import com.hellfire.ass.security.BackupTables
import com.hellfire.ass.security.PayloadCipher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SavingsGoalsTest {
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L
    private fun goal(target: Long, date: Long?, created: Long = now - 30 * day) = SavingsGoal("g", "Phone", target, date, null, created)
    private fun cipher() = PayloadCipher(KeyGenerator.getInstance("AES").apply { init(256) }.generateKey())
    private fun newDb() = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), EventDatabase::class.java).allowMainThreadQueries().build()
    private suspend fun seed(db: EventDatabase) {
        db.finances().addAccount(FinanceAccount("acc", "Synthetic savings", "MANUAL"))
        db.finances().addAccount(FinanceAccount("other", "Synthetic other", "MANUAL"))
        db.finances().post(LedgerEntry("in1", "acc", "k1", "INCOME", 30_000, "Income", "Synthetic", 10, 10, "in1"))
        db.finances().post(LedgerEntry("in2", "acc", "k2", "INCOME", 20_000, "Income", "Synthetic", 11, 11, "in2"))
        db.finances().post(LedgerEntry("fee", "acc", "k3", "FEE", -500, "Fees", "Synthetic", 11, 11, "in2"))
        db.finances().post(LedgerEntry("out", "other", "k4", "EXPENSE", -5_000, "Food", "Synthetic", 12, 12, "out"))
    }

    @Test fun `progress counts tagged entries and drops reversed or untagged ones`() = runBlocking<Unit> {
        val db = newDb()
        try {
            seed(db)
            val repo = FinanceRepository(db)
            repo.saveGoal(SavingsGoal("g", "Phone", 100_000, null, null, 1))
            repo.tagGoal("in1", "g"); repo.tagGoal("in2", "g")
            assertEquals(50_000L, db.goals().saved("g"))
            db.finances().post(LedgerEntry("rev", "acc", "reverse:in1", "ADJUSTMENT", -30_000, "Income", "Reversal", 10, 12, "reverse:in1", "in1"))
            assertEquals(20_000L, db.goals().saved("g"))
            repo.untagGoal("in2")
            assertEquals(0L, db.goals().saved("g"))
            assertEquals(0, db.goals().saved("none").toInt())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.tagGoal("fee", "g") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.tagGoal("rev", "g") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.tagGoal("in1", "g") } }
            repo.tagGoal("out", "g")
            assertEquals(5_000L, db.goals().saved("g"))
        } finally { db.close() }
    }

    @Test fun `a goal linked to an account refuses other accounts and archived goals refuse tags`() = runBlocking<Unit> {
        val db = newDb()
        try {
            seed(db)
            val repo = FinanceRepository(db)
            repo.saveGoal(SavingsGoal("g", "Phone", 100_000, null, "acc", 1))
            repo.tagGoal("in1", "g")
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.tagGoal("out", "g") } }
            repo.archiveGoal("g", true)
            assertTrue(db.goals().active().isEmpty())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.tagGoal("in2", "g") } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.saveGoal(SavingsGoal("x", " ", 5, null, null, 1)) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { repo.saveGoal(SavingsGoal("x", "Zero", 0, null, null, 1)) } }
        } finally { db.close() }
    }

    @Test fun `an archived goal is listed and unarchiving brings it back with its tagged payments`() = runBlocking<Unit> {
        val db = newDb()
        try {
            seed(db)
            val repo = FinanceRepository(db)
            repo.saveGoal(SavingsGoal("g", "Phone", 100_000, null, "acc", 1))
            repo.tagGoal("in1", "g")
            repo.archiveGoal("g", true)
            assertEquals(listOf("g"), db.goals().archived().map { it.id })
            repo.archiveGoal("g", false)
            assertTrue(db.goals().archived().isEmpty())
            assertEquals(listOf("g"), db.goals().active().map { it.id })
            assertEquals(30_000L, SavingsGoals.load(db.goals()).single().saved)
        } finally { db.close() }
    }

    @Test fun `needed per month and week use integer rounding up and handle past or absent dates`() {
        val date = now + 59 * day   // the target day plus the rest of today is 60 days
        val need = SavingsGoals.need(600_000, date, now)!!
        assertEquals(60, need.days)
        assertEquals(300_000L, need.perMonth)
        assertEquals(70_000L, need.perWeek)
        assertEquals(1L, SavingsGoals.need(1, now + 400 * day, now)!!.perMonth)
        assertEquals(5L, SavingsGoals.need(5, now, now)!!.perWeek)
        assertNull(SavingsGoals.need(1000, null, now))
        assertNull(SavingsGoals.need(1000, now - 2 * day, now))
        assertNull(SavingsGoals.need(0, now + day, now))
        assertEquals(50, SavingsGoals.percent(500, 1000)); assertEquals(100, SavingsGoals.percent(5000, 1000)); assertEquals(0, SavingsGoals.percent(-5, 1000))
        assertEquals(0L, SavingsGoals.left(2000, 1000))
    }

    @Test fun `status is on track behind past or done`() {
        val g = goal(1_000_000, now + 29 * day)   // created 30 days ago, 60 days in total
        assertEquals(SavingsGoals.Status.ON_TRACK, SavingsGoals.status(g, 500_000, now))
        assertEquals(SavingsGoals.Status.BEHIND, SavingsGoals.status(g, 100_000, now))
        assertEquals(SavingsGoals.Status.DONE, SavingsGoals.status(g, 1_000_000, now))
        assertEquals(SavingsGoals.Status.PAST, SavingsGoals.status(goal(1_000_000, now - 5 * day), 10, now))
        assertEquals(SavingsGoals.Status.NO_DATE, SavingsGoals.status(goal(1_000_000, null), 10, now))
        assertTrue(SavingsGoals.line(GoalProgress(g, 100_000), now, false).contains("behind"))
        assertTrue(SavingsGoals.line(GoalProgress(g, 100_000), now, true).contains("uko nyuma"))
    }

    @Test fun `brief only mentions goals that are behind`() {
        val behind = GoalProgress(goal(1_000_000, now + 29 * day), 100_000)
        val fine = GoalProgress(goal(1_000_000, now + 29 * day).copy(id = "f", name = "Trip"), 600_000)
        val lines = SavingsGoals.briefLines(listOf(behind, fine), now, false)
        assertEquals(1, lines.size)
        assertTrue(lines.single().first.contains("Phone"))
        assertTrue(SavingsGoals.briefLines(listOf(fine), now, true).isEmpty())
    }

    @Test fun `ask routes goal questions in English and Swahili and answers by name`() {
        for (q in listOf("how is my phone goal", "lengo la akiba", "malengo yangu", "savings goals", "akiba yangu")) assertEquals(q, Ask.GOALS, MoneyInsights.route(q))
        assertNull(MoneyInsights.route("how much did I spend on goals this month"))
        val data = MoneyData(emptyList(), emptyList(), emptyMap(), emptyList(), emptyList(), goals = listOf(
            GoalProgress(goal(1_000_000, null), 250_000), GoalProgress(goal(500_000, null).copy(id = "t", name = "Trip"), 0)))
        val one = MoneyInsights.answer(Ask.GOALS, data, "how is my trip goal", now, false)
        assertTrue(one.startsWith("Trip: 0%") && !one.contains("Phone"))
        assertEquals(2, MoneyInsights.answer(Ask.GOALS, data, "lengo la akiba", now, true).lines().size)
        assertTrue(MoneyInsights.answer(Ask.GOALS, data.copy(goals = emptyList()), "lengo la akiba", now, true).contains("Bado huna lengo"))
    }

    @Test fun `backup round trip at schema 25 keeps goals and a schema 24 archive restores without them`() = runBlocking<Unit> {
        val source = newDb(); val full = newDb(); val old = newDb()
        try {
            seed(source)
            val repo = FinanceRepository(source)
            repo.saveGoal(SavingsGoal("g", "Phone", 100_000, now, "acc", 1))
            repo.tagGoal("in1", "g")
            val key = cipher()
            val archive = ByteArrayOutputStream()
            ZipOutputStream(archive).use { BackupTables.write(source.openHelper.writableDatabase, it, key) }
            ZipInputStream(ByteArrayInputStream(archive.toByteArray())).use { zip ->
                for (table in BackupTables.tablesFor(25)) { zip.nextEntry; BackupTables.readTable(full.openHelper.writableDatabase, zip, table, key) }
            }
            assertEquals(30_000L, full.goals().saved("g"))
            assertEquals(now, full.goals().find("g")!!.targetDate)
            full.openHelper.writableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            // A schema 24 archive has no goal tables; only its tables are read and the goal tables stay empty.
            ZipInputStream(ByteArrayInputStream(archive.toByteArray())).use { zip ->
                for (table in BackupTables.tables) { zip.nextEntry; if (table in BackupTables.tablesFor(24)) BackupTables.readTable(old.openHelper.writableDatabase, zip, table, key) }
            }
            assertEquals(49_500L - 5_000L, old.finances().balance("acc") + old.finances().balance("other"))
            assertTrue(old.goals().active().isEmpty())
            assertEquals(listOf("capture_question", "owner_command_execution"), BackupTables.tablesFor(24).takeLast(2))
        } finally { source.close(); full.close(); old.close() }
    }
}
