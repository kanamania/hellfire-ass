package com.hellfire.ass.finance

import androidx.room.withTransaction
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.data.EventDatabase
import com.hellfire.ass.ui.EventText
import java.util.Locale

/**
 * Owner decision 2026-12-16: accounts come from the captured payments. Each provider that sent the owner payment
 * messages gets an account, and payments waiting in review are assigned to it. Statements show money in, money out
 * and fees per account and per named person or lender. Payments not yet posted are counted as waiting; only the
 * owner's approval moves them into the ledger.
 */
object AccountStatements {
    data class Totals(val moneyIn: Long = 0, val moneyOut: Long = 0, val fees: Long = 0, val count: Int = 0) {
        val net: Long get() = Math.subtractExact(Math.subtractExact(moneyIn, moneyOut), fees)
        operator fun plus(o: Totals) = Totals(Math.addExact(moneyIn, o.moneyIn), Math.addExact(moneyOut, o.moneyOut),
            Math.addExact(fees, o.fees), count + o.count)
    }

    data class Statement(val account: FinanceAccount, val posted: Totals, val waiting: Totals,
        /** Opening balances and balance corrections in the ledger: part of the balance, never money in or out. */
        val adjustments: Long,
        /** The newest balance the provider stated in a message, when this is the provider's only account. */
        val stated: ProviderBalance?) {
        val all: Totals get() = posted + waiting
        val ledgerBalance: Long get() = Math.addExact(adjustments, posted.net)
        /** The ledger balance after the waiting payments are posted. */
        val total: Long get() = Math.addExact(ledgerBalance, waiting.net)
    }

    /** A person, shop or lender named in the payment messages. [net] > 0: more came from them than went to them. */
    data class Party(val name: String, val totals: Totals, val lender: Boolean, val lastAt: Long) {
        val net: Long get() = Math.subtractExact(totals.moneyIn, totals.moneyOut)
    }

    data class Overview(val statements: List<Statement>, val parties: List<Party>)

    /**
     * Creates the missing account of each provider whose own sender ID sent a payment now in review, then assigns
     * every unassigned payment in review to its provider's single account. Never posts. Returns the accounts created.
     */
    suspend fun setUp(app: HellFireApp): Int {
        repairPendingFees(app.database)
        val db = app.database
        val dao = db.finances()
        val review = dao.reviewCandidates().filter { it.provider != "MANUAL" }
        if (review.isEmpty()) return 0
        val missing = review.map { it.provider }.distinct().filter { provider ->
            dao.accountsFor(provider).isEmpty() && review.any { it.provider == provider && fromProvider(app, it) }
        }
        return db.withTransaction {
            var created = 0
            for (provider in missing) if (dao.accountsFor(provider).isEmpty()) {
                dao.addAccount(FinanceAccount(label = providerName(provider), provider = provider))
                created++
            }
            val byProvider = dao.allAccounts().groupBy { it.provider }
            for (c in dao.reviewCandidates()) if (c.accountId == null)
                byProvider[c.provider]?.singleOrNull()?.let { dao.fillReview(c.id, it.id, FinanceParser.categoryHint(c.kind, c.evidence)) }
            created
        }
    }

    /**
     * Payments already in review were parsed before "Ada Jumla" counted as a fee, so their saved fee is still 0.
     * Re-read that fee from the same message when the amount and kind still match. Never posts, and never lowers a fee.
     */
    suspend fun repairPendingFees(db: EventDatabase): Int = db.withTransaction {
        val dao = db.finances()
        var fixed = 0
        for (c in dao.reviewCandidates()) {
            if (c.provider != "MPESA") continue
            val parsed = FinanceParser.parse("M-PESA", c.evidence) ?: continue
            if (parsed.amount != c.amount || parsed.kind != c.kind) continue
            if (parsed.reference != null && c.reference != null && parsed.reference != c.reference) continue
            if (parsed.fee <= c.fee) continue
            dao.correctReviewFee(c.id, parsed.fee)
            fixed++
        }
        fixed
    }

    /** An SMS or app notification from the provider itself, not a message that only mentions it. */
    private suspend fun fromProvider(app: HellFireApp, c: FinanceCandidate): Boolean {
        val event = app.database.events().find(c.sourceId) ?: return false
        val sender = EventText.fields(app, event)["sender_hint"].orEmpty().joinToString(" ") + " " + event.packageName
        return FinanceParser.senderProvider(sender) == c.provider
    }

    suspend fun load(db: EventDatabase): Overview {
        val dao = db.finances()
        val candidates = dao.allCandidates()
        return Overview(statements(dao.allAccounts(), dao.allEntries(), candidates, db.widgetData().balances()), parties(candidates))
    }

    fun statements(accounts: List<FinanceAccount>, entries: List<LedgerEntry>, candidates: List<FinanceCandidate>,
        stated: List<ProviderBalance>): List<Statement> {
        val byId = entries.associateBy { it.id }
        val reversed = entries.mapNotNullTo(HashSet()) { it.reversesId }
        val waiting = candidates.filter(::counts).filter { it.state == "REVIEW" && it.accountId != null }.groupBy { it.accountId }
        val perProvider = accounts.groupingBy { it.provider }.eachCount()
        return accounts.map { account ->
            var posted = Totals()
            var adjustments = 0L
            for (e in entries) if (e.accountId == account.id) {
                val original = e.reversesId?.let(byId::get) ?: e
                val live = if (e.reversesId == null && e.id !in reversed) 1 else 0
                when {
                    original.kind == "BALANCE" -> adjustments = Math.addExact(adjustments, e.amount)
                    original.kind == "FEE" -> posted += Totals(fees = Math.negateExact(e.amount))
                    original.amount > 0 -> posted += Totals(moneyIn = e.amount, count = live)
                    else -> posted += Totals(moneyOut = Math.negateExact(e.amount), count = live)
                }
            }
            val pending = waiting[account.id].orEmpty().fold(Totals()) { sum, c -> sum + totals(c) }
            Statement(account, posted, pending, adjustments,
                stated.firstOrNull { it.provider == account.provider && perProvider[account.provider] == 1 })
        }
    }

    /** People, shops and lenders named in payments that are posted or waiting, busiest first. */
    fun parties(candidates: List<FinanceCandidate>): List<Party> = candidates
        .filter { counts(it) && it.state in setOf("REVIEW", "APPROVED") && it.kind != "OWN_TRANSFER" }
        .mapNotNull { c ->
            val name = FinanceParser.counterparty(c.evidence) ?: if (FinanceParser.isLoan(c.evidence)) providerName(c.provider) + " loan" else null
            name?.let { it to c }
        }
        .groupBy { (name, _) -> name.uppercase(Locale.ROOT) }
        .map { (_, list) ->
            Party(list.maxBy { it.second.occurredAt }.first, list.fold(Totals()) { sum, (_, c) -> sum + totals(c) },
                list.any { FinanceParser.isLoan(it.second.evidence) }, list.maxOf { it.second.occurredAt })
        }
        .sortedByDescending { Math.addExact(it.totals.moneyIn, it.totals.moneyOut) }

    /** A bank confirmation repeats a debit alert or is ambiguous on its own, so it never counts twice. */
    private fun counts(c: FinanceCandidate) = !FinanceNotice.isConfirmation(c.evidence)

    private fun totals(c: FinanceCandidate) = when (c.kind) {
        "INCOME", "REFUND" -> Totals(moneyIn = c.amount, fees = c.fee, count = 1)
        else -> Totals(moneyOut = c.amount, fees = c.fee, count = 1)
    }
}

/** How the owner's providers are usually written. */
fun providerName(code: String) = when (code) {
    "MPESA" -> "M-Pesa"; "AIRTEL" -> "Airtel Money"; "MIXX" -> "Mixx by Yas"; "HALOPESA" -> "HaloPesa"; "AZAMPESA" -> "AzamPesa"
    "SELCOM" -> "Selcom"; else -> code
}
