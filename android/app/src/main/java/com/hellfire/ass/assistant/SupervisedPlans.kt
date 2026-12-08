package com.hellfire.ass.assistant

import androidx.room.withTransaction
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.communications.ActionAudit
import com.hellfire.ass.library.ActionRecord
import com.hellfire.ass.ui.EventText
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Three fixed capabilities. Incoming content cannot add steps, tools or approvals. */
object SupervisedPlans {
    const val TYPE = "ASSISTANT_PLAN"
    val kinds = listOf("FOLLOW_UP", "MEETING", "RECEIPT")
    fun steps(kind: String): List<String> = when (kind) {
        "FOLLOW_UP" -> listOf("EVIDENCE", "DRAFT", "REMINDER")
        "MEETING" -> listOf("EVIDENCE", "COMMITMENTS", "NOTES")
        "RECEIPT" -> listOf("EVIDENCE", "MATCH", "CORRECTION")
        else -> throw IllegalArgumentException("Unsupported plan")
    }
    fun label(step: String) = when (step) {
        "EVIDENCE" -> "Review the supporting sources"
        "DRAFT" -> "Prepare and review a follow-up draft"
        "REMINDER" -> "Choose and confirm a follow-up reminder"
        "COMMITMENTS" -> "Review linked open commitments"
        "NOTES" -> "Review and save meeting preparation notes"
        "MATCH" -> "Choose a matching confirmed payment"
        else -> "Review a correction in Money"
    }
    fun progress(record: ActionRecord) = record.result?.let(::JSONObject) ?: JSONObject().put("done", JSONArray())
    fun completed(record: ActionRecord): List<String> = progress(record).optJSONArray("done")?.let { a ->
        (0 until a.length()).map { a.getString(it) }
    }.orEmpty()
    fun current(record: ActionRecord) = steps(JSONObject(record.payload).getString("kind")).getOrNull(completed(record).size)
    fun sources(record: ActionRecord): List<String> = JSONObject(record.payload).getJSONArray("sources").let { a ->
        (0 until a.length()).map { a.getString(it) }
    }

    suspend fun create(app: HellFireApp, kind: String, ids: List<String>): String {
        require(kind in kinds && ids.isNotEmpty() && ids.size <= 10)
        val unique = ids.distinct()
        val hashes = JSONObject()
        for (id in unique) {
            val event = requireNotNull(app.database.events().find(id))
            require(event.contentAvailable && !event.securitySensitive) { "Choose available non-sensitive sources." }
            hashes.put(id, event.payloadHash)
        }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        app.database.inbox().insertAction(ActionRecord(id, null, null, TYPE, when (kind) {
            "FOLLOW_UP" -> "Follow up on this agreement"; "MEETING" -> "Prepare for this meeting"; else -> "Review receipt and payment"
        }, JSONObject().put("kind", kind).put("sources", JSONArray(unique)).put("hashes", hashes).toString(), createdAt = now, updatedAt = now))
        return id
    }

    suspend fun liveSources(app: HellFireApp, record: ActionRecord): List<EvidencePassage> = sources(record).map { id ->
        val source = requireNotNull(app.database.events().find(id)) { "A source was deleted. Cancel this plan and choose current evidence." }
        require(source.contentAvailable && !source.securitySensitive) { "A source is unavailable. Cancel this plan and choose current evidence." }
        require(JSONObject(record.payload).optJSONObject("hashes")?.optString(id) == source.payloadHash) { "A source changed after this plan was prepared. Start again to review current evidence." }
        requireNotNull(EvidencePassages.best(id, EventText.raw(app, source), emptyList(), EventText.sourceLabel(source)))
    }

    suspend fun cancel(app: HellFireApp, id: String) = app.database.withTransaction {
        val record = requireNotNull(app.database.inbox().action(id))
        require(record.actionType == TYPE)
        progress(record).optString("proposal").takeIf { it.isNotBlank() }?.let { app.database.ownerCommands().discard(it) }
        app.database.inbox().setActionState(id, "DISMISSED", record.result, null, System.currentTimeMillis())
    }

    suspend fun attachProposal(app: HellFireApp, id: String, step: String, command: OwnerCommand) = app.database.withTransaction {
        val record = active(app, id, step)
        require((step == "DRAFT" && command is OwnerCommand.Draft) || (step == "REMINDER" && command is OwnerCommand.Remind) ||
            (step == "NOTES" && command is OwnerCommand.Remember))
        liveSources(app, record)
        AssistantCommands.prepare(app, command)
        progress(record).optString("proposal").takeIf { it.isNotBlank() && it != command.proposalId }?.let {
            app.database.ownerCommands().discard(it)
        }
        save(app, record, progress(record).put("proposal", command.proposalId))
    }

    /** Acknowledgement is only for read-only review steps; mutating steps require their applied execution record. */
    suspend fun acknowledge(app: HellFireApp, id: String, step: String) = app.database.withTransaction {
        val record = active(app, id, step)
        require(step in setOf("EVIDENCE", "COMMITMENTS"))
        liveSources(app, record)
        finish(app, record, step)
    }

    suspend fun choosePayment(app: HellFireApp, id: String, ledgerId: String) = app.database.withTransaction {
        val record = active(app, id, "MATCH")
        liveSources(app, record)
        val entry = requireNotNull(app.database.finances().entry(ledgerId))
        require(entry.reversesId == null && !app.database.finances().reversed(entry.id))
        val data = progress(record).put("ledger", ledgerId)
        save(app, record, data)
        finish(app, record.copy(result = data.toString()), "MATCH")
    }

    suspend fun reconcile(app: HellFireApp, id: String) = app.database.withTransaction {
        val record = requireNotNull(app.database.inbox().action(id))
        if (record.actionType != TYPE || record.state in setOf("EXECUTED", "DISMISSED")) return@withTransaction
        liveSources(app, record)
        val step = current(record) ?: return@withTransaction
        val data = progress(record)
        val proposal = data.optString("proposal").takeIf { it.isNotBlank() }
        val execution = proposal?.let { app.database.ownerCommands().find(it) }
        if (execution?.state == "APPLIED" && !execution.schedulePending) finish(app, record, step)
        else if (step == "CORRECTION") {
            val original = data.optString("ledger").takeIf { it.isNotBlank() }?.let { app.database.finances().entry(it) }
            if (original != null && app.database.finances().reversed(original.id)) {
                val replacementKey = com.hellfire.ass.events.NotificationNormalizer.sha256(original.dedupeKey + "|after:" + original.id)
                var replacement = app.database.finances().byKey(replacementKey)
                val seen = mutableSetOf(original.id)
                while (replacement != null && app.database.finances().reversed(replacement.id)) {
                    if (!seen.add(replacement.id) || seen.size > 100) { replacement = null; break }
                    replacement = app.database.finances().byKey(com.hellfire.ass.events.NotificationNormalizer.sha256(
                        replacement.dedupeKey + "|after:" + replacement.id))
                }
                if (replacement != null && !app.database.finances().reversed(replacement.id)) finish(app, record, step)
            }
        }
    }

    suspend fun noCorrectionNeeded(app: HellFireApp, id: String) = app.database.withTransaction {
        val record = active(app, id, "CORRECTION")
        liveSources(app, record)
        val ledger = progress(record).getString("ledger")
        require(app.database.finances().entry(ledger) != null && !app.database.finances().reversed(ledger)) { "This payment changed. Review its current outcome." }
        app.database.communications().audit(ActionAudit(UUID.randomUUID().toString(), id, "OWNER_PLAN_NO_CORRECTION", ledger, System.currentTimeMillis()))
        finish(app, record, "CORRECTION")
    }

    private suspend fun active(app: HellFireApp, id: String, step: String): ActionRecord {
        val record = requireNotNull(app.database.inbox().action(id))
        require(record.actionType == TYPE && record.state !in setOf("DISMISSED", "EXECUTED") && current(record) == step) { "This plan changed. Open its current step." }
        return record
    }
    private suspend fun finish(app: HellFireApp, record: ActionRecord, step: String) {
        val data = progress(record)
        val done = completed(record) + step
        data.put("done", JSONArray(done)); data.remove("proposal")
        val state = if (done.size == steps(JSONObject(record.payload).getString("kind")).size) "EXECUTED" else "PROPOSED"
        app.database.inbox().setActionState(record.id, state, data.toString(), null, System.currentTimeMillis())
        app.database.communications().audit(ActionAudit(UUID.randomUUID().toString(), record.id, "OWNER_PLAN_STEP", step, System.currentTimeMillis()))
    }
    private suspend fun save(app: HellFireApp, record: ActionRecord, data: JSONObject) {
        app.database.inbox().setActionState(record.id, "PROPOSED", data.toString(), null, System.currentTimeMillis())
    }
}
