package com.hellfire.ass.finance

import androidx.room.withTransaction
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.events.NotificationNormalizer
import java.util.UUID
import com.hellfire.ass.communications.ActionAudit
import com.hellfire.ass.contacts.ContactLinks

class FinanceRepository(private val db: EventDatabase, private val suppress: suspend (String, String) -> Boolean = { _, _ -> false }) {
    private val dao get() = db.finances()
    suspend fun approve(candidateId: String, accountId: String, kind: String, category: String,
        description: String, transferTo: String? = null, amount: Long? = null, fee: Long? = null, occurredAt: Long? = null, personKey: String? = null): String = db.withTransaction {
        val original = requireNotNull(dao.findCandidate(candidateId))
        val candidate = original.copy(amount = amount ?: original.amount, fee = fee ?: original.fee, occurredAt = occurredAt ?: original.occurredAt)
        require(candidate.occurredAt >= 0)
        require(candidate.state == "REVIEW") { "This candidate has already been reviewed" }
        val account = requireNotNull(dao.account(accountId))
        require(account.currency == "TZS" && candidate.amount > 0 && candidate.fee >= 0)
        Math.addExact(candidate.amount, candidate.fee)
        var key = NotificationNormalizer.sha256("$accountId|${candidate.provider}|${candidate.kind}|${candidate.reference ?: candidate.id}")
        var existing = dao.byKey(key)
        // A reversed posting no longer counts; the corrected post gets a key derived from the reversed one, so it still dedupes.
        while (existing != null && dao.reversed(existing.id)) {
            key = NotificationNormalizer.sha256("$key|after:${existing.id}")
            existing = dao.byKey(key)
        }
        if (existing == null && candidate.reference != null) {
            // Entries posted before the kind joined the key still absorb a same-kind copy; a reversal stays separate.
            var legacy = NotificationNormalizer.sha256("$accountId|${candidate.provider}|${candidate.reference}")
            var old = dao.byKey(legacy)
            while (old != null && dao.reversed(old.id)) {
                legacy = NotificationNormalizer.sha256("$legacy|after:${old.id}")
                old = dao.byKey(legacy)
            }
            if (old != null && old.kind == kind) existing = old
        }
        if (existing != null) {
            if (personKey != null) ContactLinks(db).ledger(existing.id, personKey)
            dao.evidence(LedgerEvidence(existing.id, candidate.sourceId))
            linkReferenceDuplicates(existing.id, candidate)
            linkCrossSourceDuplicates(existing.id, candidate.id)
            dao.candidateState(candidateId, "DUPLICATE_LINKED")
            return@withTransaction "Duplicate reference linked to existing evidence; no transaction added."
        }
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        val delta = if (kind == "OWN_TRANSFER") Math.negateExact(candidate.amount) else Money.delta(kind, candidate.amount)
        Math.addExact(dao.balance(accountId), Math.subtractExact(delta, candidate.fee))
        val destination = if (kind == "OWN_TRANSFER") requireNotNull(transferTo?.let { dao.account(it) }).also {
            require(it.id != accountId && it.currency == account.currency)
            Math.addExact(dao.balance(it.id), candidate.amount)
        } else null
        dao.post(LedgerEntry(id, accountId, key, kind, delta, category, description,
            candidate.occurredAt, now, id))
        if (personKey != null) ContactLinks(db).ledger(id, personKey)
        dao.evidence(LedgerEvidence(id, candidate.sourceId))
        if (destination != null) {
            val credit = "$id:credit"
            dao.post(LedgerEntry(credit, destination.id, "$key:credit", kind, candidate.amount, "Own transfer", description, candidate.occurredAt, now, id))
            dao.evidence(LedgerEvidence(credit, candidate.sourceId))
        }
        if (candidate.fee > 0) {
            val feeId = "$id:fee"
            dao.post(LedgerEntry(feeId, accountId, "$key:fee", "FEE", Math.negateExact(candidate.fee), "Fees", description, candidate.occurredAt, now, id))
            dao.evidence(LedgerEvidence(feeId, candidate.sourceId))
        }
        linkReferenceDuplicates(id, candidate)
        linkCrossSourceDuplicates(id, candidate.id)
        dao.candidateState(candidateId, "APPROVED")
        db.communications().audit(ActionAudit(UUID.randomUUID().toString(), id, "OWNER_LEDGER_APPROVAL", "POSTED", now))
        "Transaction posted with source evidence."
    }

    /** Reverses a posting. Its candidate returns to review so the corrected transaction can be posted from the same evidence. */
    suspend fun reverse(id: String): String = db.withTransaction {
        val original = requireNotNull(dao.entry(id))
        require(original.reversesId == null && !dao.reversed(original.id)) { "Already corrected or a correction entry" }
        val group = dao.group(original.groupId)
        for (entry in group) {
            require(!dao.reversed(entry.id))
            val delta = Math.negateExact(entry.amount)
            Math.addExact(dao.balance(entry.accountId), delta)
            val reversalId = UUID.randomUUID().toString()
            dao.post(entry.copy(id = reversalId, dedupeKey = "reverse:${entry.id}",
                // Dated with the original so period totals net to zero where the mistake was, not in the month of the fix.
                kind = "ADJUSTMENT", amount = delta, description = "Reversal: ${entry.description}",
                occurredAt = entry.occurredAt, createdAt = System.currentTimeMillis(),
                groupId = "reverse:${original.groupId}", reversesId = entry.id))
            dao.sources(entry.id).forEach { dao.evidence(LedgerEvidence(reversalId, it)) }
            db.communications().audit(ActionAudit(UUID.randomUUID().toString(), reversalId, "OWNER_LEDGER_REVERSAL", "POSTED", System.currentTimeMillis()))
        }
        val approved = dao.approvedCandidatesFor(dao.sources(original.id))
        val reopen = approved.singleOrNull() ?: approved.singleOrNull { it.amount == Math.absExact(original.amount) }
        if (reopen != null) dao.candidateState(reopen.id, "REVIEW")
        if (reopen != null) "Reversal entries posted. The payment is back in To confirm, so you can post it correctly."
        else "Reversal entries posted."
    }

    /**
     * Records the owner's stated balance for an account at [at] as one BALANCE ledger entry for the difference.
     * Evidence is [sourceId]: the owner's own statement, or the provider SMS that stated the balance.
     * BALANCE entries move the account balance but never count as income or spending; they can be reversed like any entry.
     */
    suspend fun setBalance(accountId: String, target: Long, at: Long, sourceId: String): Long = db.withTransaction {
        val account = requireNotNull(dao.account(accountId)) { "Unknown account" }
        require(account.currency == "TZS" && at >= 0 && target in -1_000_000_000_000L..1_000_000_000_000L)
        requireNotNull(db.events().find(sourceId)) { "Balance needs evidence" }
        val delta = Math.subtractExact(target, dao.balanceAt(accountId, at))
        if (delta == 0L) return@withTransaction 0L
        Math.addExact(dao.balance(accountId), delta)
        val opening = dao.entryCount(accountId) == 0
        val now = System.currentTimeMillis()
        val id = UUID.randomUUID().toString()
        dao.post(LedgerEntry(id, accountId, "balance:$accountId:$at:$id", "BALANCE", delta, if (opening) "Opening balance" else "Balance correction",
            "${if (opening) "Opening balance" else "Balance set"} · TZS ${String.format(java.util.Locale.ENGLISH, "%,d", target)}", at, now, id))
        dao.evidence(LedgerEvidence(id, sourceId))
        db.communications().audit(ActionAudit(UUID.randomUUID().toString(), id, "OWNER_BALANCE_SET", "POSTED", now))
        delta
    }

    /** Changes only the category label of a posted entry. Amounts, accounts and balances never change here; those need a reversal. */
    suspend fun recategorize(id: String, category: String): Unit = db.withTransaction {
        require(category.isNotBlank() && category.length <= 60)
        val entry = requireNotNull(dao.entry(id))
        require(entry.reversesId == null && entry.kind != "FEE" && !dao.reversed(id)) { "Only original payments can be recategorised" }
        require(dao.setCategory(id, category) == 1)
        db.communications().audit(ActionAudit(UUID.randomUUID().toString(), id, "OWNER_LEDGER_RECATEGORIZE", category, System.currentTimeMillis()))
    }

    /** Creates a goal, or changes the name, target, date or account of an existing one. Never touches the ledger. */
    suspend fun saveGoal(goal: SavingsGoal): Unit = db.withTransaction {
        require(goal.name.isNotBlank() && goal.name.length <= 60 && goal.target in 1..1_000_000_000_000L)
        goal.accountId?.let { require(dao.account(it)?.currency == "TZS") { "Unknown account" } }
        db.goals().save(goal)
    }

    suspend fun archiveGoal(id: String, archived: Boolean): Unit = db.withTransaction {
        db.goals().archive(id, if (archived) System.currentTimeMillis() else null)
    }

    /** Counts a confirmed payment towards a goal (moving it if it counted for another). Only original, unreversed, non-fee entries can be tagged. */
    suspend fun tagGoal(ledgerId: String, goalId: String): Unit = db.withTransaction {
        val entry = requireNotNull(dao.entry(ledgerId))
        val goal = requireNotNull(db.goals().find(goalId))
        require(goal.archivedAt == null) { "This goal is archived" }
        require(entry.reversesId == null && entry.kind != "FEE" && !dao.reversed(ledgerId)) { "Only original payments can count towards a goal" }
        require(goal.accountId == null || goal.accountId == entry.accountId) { "This goal counts only its own account" }
        db.goals().tag(GoalEntry(ledgerId, goalId, System.currentTimeMillis()))
    }

    suspend fun untagGoal(ledgerId: String): Unit = db.withTransaction { db.goals().untag(ledgerId) }

    suspend fun selected(start: Long, end: Long, category: String? = null, accountId: String? = null, merchant: String? = null, personKey: String? = null): List<LedgerEntry> {
        require(start >= 0 && end > start)
        return dao.period(start, end).map { entry ->
            val original = entry.reversesId?.let { dao.entry(it) } ?: entry
            val person = original.personKey ?: if (original.kind == "FEE") dao.entry(original.groupId)?.personKey else null
            entry.copy(category = original.category, personKey = person)
        }.filter { entry ->
            (category == null || entry.category.equals(category, true)) && (accountId == null || entry.accountId == accountId) &&
                (merchant == null || entry.description.contains(merchant, true)) && (personKey == null || entry.personKey == personKey)
        }
    }

    suspend fun summary(start: Long, end: Long, category: String? = null, accountId: String? = null, merchant: String? = null, personKey: String? = null): FinanceSummary {
        require(start >= 0 && end > start)
        var income = 0L
        var expenses = 0L
        val sources = linkedSetOf<String>()
        for (entry in selected(start, end, category, accountId, merchant, personKey)) {
            val original = entry.reversesId?.let { dao.entry(it) }
            val kind = original?.kind ?: entry.kind
            when (kind) {
                "INCOME" -> income = Math.addExact(income, entry.amount)
                "EXPENSE", "FEE", "REFUND" -> expenses = Math.subtractExact(expenses, entry.amount)
            }
            dao.sources(entry.id).forEach(sources::add)
        }
        return FinanceSummary(income, expenses, sources.toList())
    }

    /** Other sources of the same provider reference stay as evidence, out of the review queue. */
    private suspend fun linkReferenceDuplicates(ledgerId: String, candidate: FinanceCandidate) {
        val reference = candidate.reference ?: return
        dao.duplicateSources(candidate.provider, reference, candidate.kind).forEach { dao.evidence(LedgerEvidence(ledgerId, it)) }
        dao.linkDuplicates(candidate.provider, reference, candidate.kind)
    }

    /** "Not a payment": the candidate and the copies of it seen in other sources leave the review queue. */
    suspend fun reject(candidateId: String): Unit = db.withTransaction {
        dao.candidateState(candidateId, "REJECTED")
        dao.resolveDuplicatesOf(candidateId, "REJECTED")
    }

    /** Undo of [reject], e.g. for a payment dismissed from the web: back to review with its copies. */
    suspend fun restore(candidateId: String): Unit = db.withTransaction {
        require(dao.findCandidate(candidateId)?.state == "REJECTED") { "Only a dismissed payment can be restored" }
        dao.candidateState(candidateId, "REVIEW")
        dao.restoreDuplicatesOf(candidateId)
        db.communications().audit(ActionAudit(UUID.randomUUID().toString(), candidateId, "OWNER_CANDIDATE_RESTORED", "RESTORED", System.currentTimeMillis()))
    }

    /** Copies of one payment seen in another source become evidence of the posted entry. */
    private suspend fun linkCrossSourceDuplicates(ledgerId: String, candidateId: String) {
        dao.duplicatesOf(candidateId).forEach { dao.evidence(LedgerEvidence(ledgerId, it.sourceId)) }
        dao.resolveDuplicatesOf(candidateId, "DUPLICATE_LINKED")
    }

    suspend fun collect(sourceId: String, occurredAt: Long, sender: String, text: String): Unit = db.withTransaction {
        FinanceParser.balance(sender, text)?.let { (provider, amount) -> db.widgetData().observeBalance(ProviderBalance(provider, amount, occurredAt, sourceId)) }
        val parsed = FinanceParser.parse(sender, text) ?: return@withTransaction
        val id = NotificationNormalizer.sha256("finance:$sourceId:0")
        if (dao.findCandidate(id) != null) return@withTransaction
        if (suppress(sourceId, text)) return@withTransaction
        val referenced = parsed.reference != null && dao.hasReference(parsed.provider, parsed.reference, parsed.kind)
        // An SMS and the notifications about it rarely share a parsed reference. Only a different channel (source kind
        // or app) counts, so two genuine equal payments arriving as two SMS both stay in review.
        val event = db.events().find(sourceId)
        val till = parsed.merchant
        val match = if (referenced || event == null) null else {
            val day = if (till == null) null else dao.crossSourceMatch(parsed.provider, parsed.kind, parsed.amount,
                occurredAt, occurredAt - MERCHANT_CROSS_SOURCE_WINDOW, occurredAt + MERCHANT_CROSS_SOURCE_WINDOW,
                event.source, event.packageName, parsed.reference)?.takeIf { it.merchant == till }
            day ?: dao.crossSourceMatch(parsed.provider, parsed.kind, parsed.amount,
                occurredAt, occurredAt - CROSS_SOURCE_WINDOW, occurredAt + CROSS_SOURCE_WINDOW, event.source, event.packageName, parsed.reference)
        }
        val candidate = FinanceCandidate(id, sourceId, provider = parsed.provider, reference = parsed.reference, kind = parsed.kind,
            amount = parsed.amount, fee = parsed.fee, merchant = parsed.merchant, evidence = parsed.evidence, occurredAt = occurredAt,
            state = if (referenced || match != null) "DUPLICATE" else "REVIEW", duplicateOf = match?.id)
        dao.candidate(candidate)
        if (match?.state == "APPROVED") {
            // Already posted: attach this source to the posted entry now.
            dao.entriesFor(match.sourceId).filter { it.reversesId == null }.forEach { dao.evidence(LedgerEvidence(it.id, sourceId)) }
            dao.candidateState(id, "DUPLICATE_LINKED")
        }
    }

    companion object {
        const val CROSS_SOURCE_WINDOW = 10 * 60_000L
        /** Same Lipa namba on another channel; amount-only copies stay on [CROSS_SOURCE_WINDOW]. */
        const val MERCHANT_CROSS_SOURCE_WINDOW = 24 * 60 * 60_000L
    }
}

data class FinanceSummary(val income: Long, val expenses: Long, val sourceIds: List<String>)
