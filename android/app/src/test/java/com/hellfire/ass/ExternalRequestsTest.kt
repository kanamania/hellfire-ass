package com.hellfire.ass

import com.hellfire.ass.assistant.EvidencePassage
import com.hellfire.ass.assistant.ExternalRequests
import com.hellfire.ass.assistant.ExternalRequests.Gate
import com.hellfire.ass.assistant.OwnerCommand
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class ExternalRequestsTest {
    private val now = Instant.parse("2026-12-07T07:00:00Z")

    @Test fun appFunctionsNeedAndroid16() {
        assertFalse(ExternalRequests.supported(29))
        assertFalse(ExternalRequests.supported(35))
        assertTrue(ExternalRequests.supported(36))
        assertTrue(ExternalRequests.supported(37))
    }

    @Test fun lockedDeviceRefusesEverythingAndAppLockRefusesReads() {
        assertEquals(Gate.DEVICE_LOCKED, ExternalRequests.gate(deviceLocked = true, appLockEnabled = false, readsData = false))
        assertEquals(Gate.DEVICE_LOCKED, ExternalRequests.gate(true, true, true))
        assertEquals(Gate.APP_LOCKED, ExternalRequests.gate(false, true, readsData = true))
        assertEquals(Gate.OPEN, ExternalRequests.gate(false, true, readsData = false))
        assertEquals(Gate.OPEN, ExternalRequests.gate(false, false, readsData = true))
    }

    @Test fun reminderBecomesARemindProposal() {
        val command = ExternalRequests.reminder("Call Asha", "tomorrow 17:00", now)
        assertEquals("Call Asha", command.title)
        assertTrue(command.dueAt > now.toEpochMilli())
        assertTrue(command.summary.contains("Alarms start after you confirm"))
    }

    @Test fun reminderWithoutATimeIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.reminder("Call Asha", null, now) }
    }

    @Test fun reminderInThePastIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.reminder("Call Asha", "2026-01-02 09:00", now) }
    }

    @Test fun memoryNoteKeepsSubjectAndText() {
        val command = ExternalRequests.memory("Asha", "prefers calls after 17:00", now)
        assertEquals("Asha", command.subject)
        assertEquals("prefers calls after 17:00", command.text)
        assertEquals("Note", ExternalRequests.memory(null, "Rent is due on the 5th", now).subject)
    }

    @Test fun secretsAreNotAcceptedAsMemory() {
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.memory("Bank", "my pin is 1234 and password hunter2", now) }
    }

    @Test fun cashEntryIsOneItemWithExactAmount() {
        val expense = ExternalRequests.cash("bodaboda", 3000, income = false, now = now)
        assertEquals(listOf("bodaboda" to 3000L), expense.items)
        assertEquals("EXPENSE", expense.kind)
        val income = ExternalRequests.cash("salary", 500_000, income = true, now = now)
        assertEquals("INCOME", income.kind)
        assertEquals(500_000L, income.items.single().second)
    }

    @Test fun cashEntryRejectsBadAmountsAndSplitItems() {
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.cash("bodaboda", 0, false, now) }
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.cash("bodaboda", -5, false, now) }
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.cash("bodaboda 3000 na chakula", 7000, false, now) }
    }

    @Test fun searchRefusesInstructionsAndTooShortQueries() {
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.requireQuestion("remind me to call Asha tomorrow 17:00", now) }
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.requireQuestion("log cash bodaboda 3000", now) }
        assertThrows(IllegalArgumentException::class.java) { ExternalRequests.requireQuestion("a", now) }
        ExternalRequests.requireQuestion("what did Asha say about the invoice", now)
    }

    @Test fun searchSnippetsAreFewShortAndSingleLine() {
        val long = "x".repeat(1000) + "\nsecond line"
        val passages = (1..9).map { EvidencePassage("id$it", long, 0, long.length, "SMS") }
        val out = ExternalRequests.snippets(passages)
        assertEquals(ExternalRequests.MAX_SNIPPETS, out.size)
        assertTrue(out.all { it.length <= ExternalRequests.SNIPPET_CHARS && !it.contains('\n') && !it.contains("id1") })
    }
}
