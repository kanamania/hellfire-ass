package com.hellfire.ass.assistant

import android.app.KeyguardManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionDisabledException
import androidx.appfunctions.AppFunctionInvalidArgumentException
import androidx.appfunctions.AppFunctionLimitExceededException
import androidx.appfunctions.AppFunctionSerializable
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.security.AppLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/** Outcome of asking HellFire to prepare an action. [queued] is true when the owner has been notified to review it; nothing has been saved or sent. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class ProposalResult(
    /** True when the request now waits for the owner's confirmation inside HellFire. */
    val queued: Boolean,
    /** What the owner will be asked to confirm, in words. */
    val summary: String,
    /** Plain-language status for the person, for example that confirmation is still needed. */
    val note: String,
)

/** Short text snippets from the owner's saved data that match a question. */
@AppFunctionSerializable(isDescribedByKDoc = true)
data class SearchResult(
    /** Up to five short excerpts, newest relevant first; empty when nothing matched. */
    val matches: List<String>,
    /** Plain-language status for the person. */
    val note: String,
)

/**
 * Actions another assistant may ask of HellFire. They only prepare a proposal for the owner to confirm in HellFire; they never
 * save, send or pay anything themselves. Android binds this service only on API 36+.
 */
@RequiresApi(Build.VERSION_CODES.BAKLAVA)
@AppFunctionServiceEntryPoint(serviceName = "HellFireAppFunctionService", appFunctionXmlFileName = "hellfire_app_functions")
abstract class BaseHellFireAppFunctionService : AppFunctionService() {
    private val app get() = application as HellFireApp

    private fun open(readsData: Boolean) {
        val locked = getSystemService(KeyguardManager::class.java).isDeviceLocked
        when (ExternalRequests.gate(locked, AppLock.enabled(this), readsData)) {
            ExternalRequests.Gate.OPEN -> Unit
            ExternalRequests.Gate.DEVICE_LOCKED -> throw AppFunctionDisabledException("The phone is locked. Ask the owner to unlock it first.")
            ExternalRequests.Gate.APP_LOCKED -> throw AppFunctionDisabledException("HellFire is locked. Ask the owner to open HellFire and use Ask there.")
        }
    }

    private suspend fun propose(build: (Instant) -> OwnerCommand): ProposalResult {
        open(readsData = false)
        val command = try { build(Instant.now()) } catch (e: IllegalArgumentException) { throw AppFunctionInvalidArgumentException(e.message ?: "Invalid request.") }
        val queued = withContext(Dispatchers.IO) { ExternalRequests.notify(app, command.utterance) }
        if (!queued) throw AppFunctionLimitExceededException("HellFire could not notify the owner (notifications are off or too many requests today).")
        return ProposalResult(true, command.summary.substringBefore('\n').take(300), "Waiting for the owner to review and confirm in HellFire. Nothing has been saved yet.")
    }

    /**
     * Prepares a reminder for the owner to confirm.
     *
     * @param title What to be reminded about, for example "Call Asha".
     * @param due When it is due, for example "tomorrow 17:00", "in 20 minutes" or "2026-12-20 09:00".
     * @return The proposed reminder, waiting for the owner's confirmation.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun proposeReminder(title: String, due: String?): ProposalResult = propose { ExternalRequests.reminder(title, due, it) }

    /**
     * Prepares a memory note for the owner to confirm.
     *
     * @param subject Who or what the note is about, for example "Asha". Optional.
     * @param note The fact to remember, for example "prefers calls after 17:00".
     * @return The proposed note, waiting for the owner's confirmation.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun proposeMemoryNote(subject: String?, note: String): ProposalResult = propose { ExternalRequests.memory(subject, note, it) }

    /**
     * Prepares one cash expense or income entry for the owner to confirm. It goes to Money, To confirm; it is not posted.
     *
     * @param description What the money was for or from, for example "bodaboda".
     * @param amountTzs The whole-shilling amount, for example 3000.
     * @param income True for money received, false (or omitted) for an expense.
     * @return The proposed entry, waiting for the owner's confirmation.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun proposeCashEntry(description: String, amountTzs: Long, income: Boolean?): ProposalResult =
        propose { ExternalRequests.cash(description, amountTzs, income == true, it) }

    /**
     * Searches the owner's saved messages, notes and notifications for a question and returns a few short excerpts. Read-only; only works while the phone is unlocked and HellFire's app lock is off.
     *
     * @param query A question or keywords, for example "what did Asha say about the invoice".
     * @return Up to five short excerpts.
     */
    @AppFunctionDeclaration(isDescribedByKDoc = true)
    suspend fun searchOwnData(query: String): SearchResult {
        open(readsData = true)
        try { ExternalRequests.requireQuestion(query, Instant.now()) } catch (e: IllegalArgumentException) { throw AppFunctionInvalidArgumentException(e.message ?: "Invalid query.") }
        val found = try { AssistantEngine(app).searchEvidence(query.trim()) } catch (e: IllegalArgumentException) { throw AppFunctionInvalidArgumentException(e.message ?: "Invalid query.") }
        val matches = ExternalRequests.snippets(found.evidence)
        return SearchResult(matches, if (matches.isEmpty()) found.text.take(300) else "Excerpts from the owner's saved data; they may be incomplete.")
    }
}
