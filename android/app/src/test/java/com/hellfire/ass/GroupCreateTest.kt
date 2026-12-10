package com.hellfire.ass

import android.app.Application
import androidx.room.Room
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.data.SourceEvent
import com.hellfire.ass.insights.Debts
import com.hellfire.ass.insights.MoneyInsights
import com.hellfire.ass.tasks.TaskTime
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GroupCreateTest {
    private lateinit var db: EventDatabase
    private val now = LocalDate.of(2026, 12, 10).atTime(10, 0).atZone(TaskTime.zone).toInstant().toEpochMilli()
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), EventDatabase::class.java).build() }
    @After fun close() = db.close()

    private suspend fun source() = db.events().insertCaptured(SourceEvent("s", source = "owner_entry", externalId = "s", packageName = "owner.balance", occurredAt = 1, receivedAt = 1, kind = "POSTED",
        payloadHash = "h", encryptedPayload = byteArrayOf(1), contentAvailable = true, contentRedacted = false, securitySensitive = false))

    @Test fun `one confirmation creates the person, the monthly bill and the opening contribution`() = runBlocking {
        source()
        MoneyInsights.createGroup(db, MoneyInsights.NewGroup("Mama Neema", 20_000, MoneyInsights.firstDue(5, now), 60_000), "s", now)
        val bill = db.tasks().open().single()
        assertEquals("BILL", bill.kind); assertTrue(bill.repeatMonthly); assertEquals(20_000L, bill.amount); assertEquals("Mama Neema (kikundi)", bill.title)
        val groups = MoneyInsights.groups(db.tasks().open(), Debts.balances(db.debts().all()))
        assertEquals(1, groups.size)
        assertEquals("Mama Neema", groups.single().name); assertEquals(20_000L, groups.single().monthly); assertEquals(60_000L, groups.single().contributed)
        assertNotNull(db.contacts().find(bill.personKey!!))
    }

    @Test fun `without an opening amount the bill alone shows as a group, and bad input creates nothing`() = runBlocking {
        source()
        MoneyInsights.createGroup(db, MoneyInsights.NewGroup("VICOBA Tumaini", 10_000, MoneyInsights.firstDue(1, now)), "s", now)
        assertEquals("VICOBA Tumaini", MoneyInsights.groups(db.tasks().open(), emptyList()).single().name)
        assertTrue(runCatching { MoneyInsights.createGroup(db, MoneyInsights.NewGroup("X", 0, now), "s", now) }.isFailure)
        assertTrue(runCatching { MoneyInsights.createGroup(db, MoneyInsights.NewGroup("X", 5, now, 0), "s", now) }.isFailure)
        assertEquals(1, db.tasks().open().size)
    }

    @Test fun `first due is the next day-of-month at 09 00 and Ask recognises the create request`() {
        assertEquals(LocalDate.of(2026, 12, 15), java.time.Instant.ofEpochMilli(MoneyInsights.firstDue(15, now)).atZone(TaskTime.zone).toLocalDate())
        assertEquals(LocalDate.of(2027, 1, 5), java.time.Instant.ofEpochMilli(MoneyInsights.firstDue(5, now)).atZone(TaskTime.zone).toLocalDate())
        for (q in listOf("anzisha kikundi", "new vicoba group", "unda kikundi kipya")) assertTrue(q, MoneyInsights.wantsNewGroup(q))
        for (q in listOf("kikundi changu", "vicoba contributions", "ongeza 5000 kikundi")) assertFalse(q, MoneyInsights.wantsNewGroup(q))
        assertEquals(MoneyInsights.Ask.NEW_GROUP, MoneyInsights.route("anzisha kikundi"))
        assertEquals(MoneyInsights.Ask.GROUPS, MoneyInsights.route("vikundi vyangu"))
    }
}
