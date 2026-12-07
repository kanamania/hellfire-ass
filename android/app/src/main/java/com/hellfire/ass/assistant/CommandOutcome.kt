package com.hellfire.ass.assistant

import kotlinx.coroutines.CancellationException
import com.hellfire.ass.Diagnostics

enum class CommandState { COMPLETED, SCHEDULING_PENDING, FAILED }

data class CommandOutcome(val completed: Boolean, val message: String,
    val state: CommandState = if (completed) CommandState.COMPLETED else CommandState.FAILED) {
    val applied get() = state != CommandState.FAILED
    val proposalState get() = when (state) {
        CommandState.COMPLETED -> "DONE"
        CommandState.SCHEDULING_PENDING -> "APPLIED_PENDING"
        CommandState.FAILED -> "FAILED"
    }
}

/** The database mutation committed; only its recoverable OS reminder reconciliation is pending. */
class CommandSchedulingPending(cause: Exception) : Exception(
    "Your approved change was saved. Reminder scheduling is pending and HellFire will retry automatically. Check Tasks; do not confirm the change again.", cause)

suspend fun reconcileApprovedCommand(schedule: suspend () -> Unit) {
    try { schedule() }
    catch (e: CancellationException) { throw e }
    catch (e: Exception) { throw CommandSchedulingPending(e) }
}

/** Failure is a result, never a success badge. Call only after explicit owner approval. */
suspend fun runConfirmedCommand(action: suspend () -> String): CommandOutcome = try {
    CommandOutcome(true, action())
} catch (e: CancellationException) { throw e }
catch (e: CommandSchedulingPending) { Diagnostics.warn(e.cause ?: e); CommandOutcome(false, requireNotNull(e.message), CommandState.SCHEDULING_PENDING) }
catch (e: IllegalArgumentException) { CommandOutcome(false, e.message ?: "Command could not be applied.") }
catch (e: Exception) { Diagnostics.warn(e); CommandOutcome(false, "Command could not be fully applied. Check Tasks, Inbox or Money before trying again; nothing was sent.") }
