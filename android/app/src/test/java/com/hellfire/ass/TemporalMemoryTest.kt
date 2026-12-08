package com.hellfire.ass

import android.app.Application
import androidx.room.Room
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.data.SourceEvent
import com.hellfire.ass.memory.MemoryItem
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TemporalMemoryTest {
    private lateinit var db: EventDatabase
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), EventDatabase::class.java).build() }
    @After fun close() = db.close()
    private suspend fun source(id: String, at: Long) {
        db.events().insertCaptured(SourceEvent(id, source = "owner_memory", externalId = id, packageName = "owner.memory", occurredAt = at,
            receivedAt = at, kind = "CORRECTION", payloadHash = id, encryptedPayload = byteArrayOf(1), contentAvailable = true,
            contentRedacted = false, securitySensitive = false))
    }
    private suspend fun original(): MemoryItem {
        source("first-source", 100)
        return MemoryItem("first", "first-source", "Asha contact preference", "Prefers email", "OWNER_NOTE", 100, 100, 100)
            .also { db.memory().insert(it) }
    }

    @Test fun `correction preserves original provenance and gives exact current and past answers`() = runBlocking {
        val original = original()
        source("correction-source", 200)
        val changed = db.memory().revise(original.id, original.subject, "Prefers calls", 200, "correction-source")
        assertEquals(listOf(original.id), db.memory().searchAt("Asha", 199).map { it.id })
        assertEquals(listOf(changed.id), db.memory().searchAt("Asha", 200).map { it.id })
        assertEquals(listOf(changed.id), db.memory().browse("Asha", "", 50).first().map { it.id })
        val old = db.memory().item(original.id)!!
        assertEquals("first-source", old.sourceId)
        assertEquals("Prefers email", old.text)
        assertEquals(changed.id, old.supersededBy)
        assertEquals(200L, old.validUntil)
        assertEquals("correction-source", changed.sourceId)
        assertEquals(2, db.memory().searchBetween("Asha", 150, 250).size)
        assertEquals(listOf(original.id), db.memory().searchBetween("Asha", 150, 200).map { it.id })
        assertTrue(db.memory().searchBetween("Asha", 200, 200).isEmpty())
    }

    @Test fun `stale correction or missing correction source cannot damage the active version`() = runBlocking {
        val original = original()
        assertTrue(runCatching { db.memory().revise(original.id, original.subject, "Bad", 200, original.sourceId) }.isFailure)
        assertTrue(runCatching { db.memory().revise(original.id, original.subject, "Bad", 200, "missing") }.isFailure)
        assertNull(db.memory().item(original.id)!!.supersededBy)
        assertTrue(db.memory().revisions(original.id).first().isEmpty())
        source("correction-source", 200)
        val changed = db.memory().revise(original.id, original.subject, "Prefers calls", 200, "correction-source")
        source("another-source", 300)
        assertTrue(runCatching { db.memory().revise(original.id, original.subject, "Stale edit", 300, "another-source") }.isFailure)
        assertEquals(changed.id, db.memory().searchAt("Asha", 300).single().id)
    }

    @Test fun `forgetting a version removes its whole correction chain but keeps capture evidence`() = runBlocking {
        val original = original()
        source("second-source", 200); source("third-source", 300)
        val second = db.memory().revise(original.id, original.subject, "Prefers calls", 200, "second-source")
        val third = db.memory().revise(second.id, original.subject, "Prefers messages", 300, "third-source")
        assertEquals(listOf(third.id, second.id, original.id), db.memory().versions(third.id).first().map { it.id })
        db.memory().forget(second.id)
        assertTrue(db.memory().searchAt("Asha", 150).isEmpty())
        assertTrue(db.memory().searchAt("Asha", 350).isEmpty())
        assertTrue(db.memory().revisions(original.id).first().isEmpty())
        assertNotNull(db.events().find("first-source"))
        assertNotNull(db.events().find("second-source"))
        assertNotNull(db.events().find("third-source"))
    }
}
