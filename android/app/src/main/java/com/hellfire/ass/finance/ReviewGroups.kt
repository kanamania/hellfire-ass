package com.hellfire.ass.finance

import kotlin.math.abs

/** Groups payments waiting for review and decides which of them a bulk change may touch. Reads only. */
object ReviewGroups {
    data class Group(val key: String, val provider: String, val kind: String, val items: List<FinanceCandidate>) {
        /** The one category every item already has, or null. */
        val category: String? get() = items.map { it.category }.distinct().singleOrNull()
    }

    enum class Bulk { FILL, POST, NOT_PAYMENT }

    fun key(c: FinanceCandidate) = c.provider + "|" + c.kind

    /** Largest group first; oldest payment first inside a group. */
    fun of(candidates: List<FinanceCandidate>): List<Group> = candidates.filter { it.state == "REVIEW" }.groupBy(::key)
        .map { (key, items) -> Group(key, items.first().provider, items.first().kind, items.sortedBy { it.occurredAt }) }
        .sortedWith(compareByDescending<Group> { it.items.size }.thenBy { it.key })

    /** A confirmation with no debit alert for the same amount within a day stays in review. */
    fun heldForDebit(c: FinanceCandidate, all: List<FinanceCandidate>): Boolean =
        FinanceNotice.isConfirmation(c.evidence) && all.none { other ->
            other.id != c.id && other.state != "REJECTED" && other.provider == c.provider && other.amount == c.amount &&
                !FinanceNotice.isConfirmation(other.evidence) && abs(other.occurredAt - c.occurredAt) <= DAY
        }

    /**
     * The items a bulk change applies to. Confirmations are never bulk-posted: with a debit alert they repeat it,
     * without one they are ambiguous. Posting also needs an account and category, and transfers need a target account.
     */
    fun affected(action: Bulk, items: List<FinanceCandidate>, all: List<FinanceCandidate>): List<FinanceCandidate> = items.filter { c ->
        c.state == "REVIEW" && when (action) {
            Bulk.FILL -> !heldForDebit(c, all)
            Bulk.NOT_PAYMENT -> !heldForDebit(c, all)
            Bulk.POST -> !FinanceNotice.isConfirmation(c.evidence) && c.accountId != null && !c.category.isNullOrBlank() && c.kind != "OWN_TRANSFER"
        }
    }

    private const val DAY = 86_400_000L
}
