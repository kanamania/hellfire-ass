package com.hellfire.ass

import com.hellfire.ass.assistant.CommandState
import com.hellfire.ass.assistant.reconcileApprovedCommand
import com.hellfire.ass.assistant.runConfirmedCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CommandOutcomeTest {
    @Test fun `committed mutation with failed scheduling stays applied and pending`() = runBlocking {
        var mutations = 0
        val outcome = runConfirmedCommand {
            mutations++
            reconcileApprovedCommand { throw SecurityException("Synthetic revoked alarm permission") }
            "Reminder active"
        }
        assertEquals(1, mutations)
        assertTrue(outcome.applied)
        assertFalse(outcome.completed)
        assertEquals(CommandState.SCHEDULING_PENDING, outcome.state)
        assertEquals("APPLIED_PENDING", outcome.proposalState)
        assertTrue(outcome.message.contains("saved"))
        assertFalse(outcome.message.contains("Reminder active"))
    }

    @Test fun `successful reconciliation and rejected commands keep existing contracts`() = runBlocking {
        val saved = runConfirmedCommand { reconcileApprovedCommand {}; "Saved" }
        assertTrue(saved.completed); assertTrue(saved.applied); assertEquals("DONE", saved.proposalState)
        val rejected = runConfirmedCommand { require(false) { "Invalid date" }; "Saved" }
        assertFalse(rejected.completed); assertFalse(rejected.applied); assertEquals("FAILED", rejected.proposalState)
        assertEquals("Invalid date", rejected.message)
        assertTrue(runCatching { runConfirmedCommand { reconcileApprovedCommand { throw CancellationException() }; "Saved" } }
            .exceptionOrNull() is CancellationException)
    }
}
