package com.hellfire.ass

import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.finance.ReviewGroups
import com.hellfire.ass.finance.ReviewGroups.Bulk
import org.junit.Assert.*
import org.junit.Test

/** Synthetic DTB and M-Pesa candidates; names and numbers are invented. */
class ReviewGroupsTest {
    private val confirmation = "Dear Asha, TIPS transaction of TZS 30000.00 from 1XXXXX2345 to 255700000000 has been successfully processed Ref 12345678 Diamond Trust Bank"
    private val debit = "ALERT: Your account no. 1XXXXX2345 has been debited with TZS 30000 for TIPS OUTGOING on 01/12/2026."
    private val t0 = 1_764_576_000_000L

    private fun c(id: String, evidence: String, provider: String = "DTB", kind: String = "EXPENSE", amount: Long = 30_000,
        at: Long = t0, state: String = "REVIEW", account: String? = null, category: String? = null) =
        FinanceCandidate(id, "src-$id", provider = provider, reference = null, kind = kind, amount = amount, fee = 0,
            merchant = null, evidence = evidence, occurredAt = at, state = state, accountId = account, category = category)

    @Test fun groups_by_provider_and_kind_largest_first() {
        val groups = ReviewGroups.of(listOf(
            c("a", debit), c("b", debit, at = t0 + 1), c("c", "M-Pesa in", provider = "MPESA", kind = "INCOME"),
            c("d", debit, state = "APPROVED"),
        ))
        assertEquals(listOf("DTB|EXPENSE", "MPESA|INCOME"), groups.map { it.key })
        assertEquals(listOf("a", "b"), groups.first().items.map { it.id })
    }

    @Test fun confirmation_without_debit_is_held_from_every_bulk_change() {
        val held = c("conf", confirmation)
        val all = listOf(held)
        assertTrue(ReviewGroups.heldForDebit(held, all))
        Bulk.entries.forEach { assertTrue(ReviewGroups.affected(it, all, all).isEmpty()) }
    }

    @Test fun confirmation_with_matching_debit_can_be_cleared_but_never_bulk_posted() {
        val conf = c("conf", confirmation, account = "dtb", category = "Family")
        val all = listOf(conf, c("debit", debit, at = t0 + 60_000, state = "APPROVED"))
        assertFalse(ReviewGroups.heldForDebit(conf, all))
        assertEquals(listOf("conf"), ReviewGroups.affected(Bulk.NOT_PAYMENT, listOf(conf), all).map { it.id })
        assertTrue(ReviewGroups.affected(Bulk.POST, listOf(conf), all).isEmpty())
    }

    @Test fun debit_for_another_amount_or_day_does_not_release_a_confirmation() {
        val conf = c("conf", confirmation)
        assertTrue(ReviewGroups.heldForDebit(conf, listOf(conf, c("x", debit, amount = 31_000))))
        assertTrue(ReviewGroups.heldForDebit(conf, listOf(conf, c("y", debit, at = t0 + 2 * 86_400_000L))))
        assertTrue(ReviewGroups.heldForDebit(conf, listOf(conf, c("z", debit, state = "REJECTED"))))
    }

    @Test fun posting_needs_account_category_and_no_transfer() {
        val ready = c("ready", debit, account = "dtb", category = "Food")
        val items = listOf(ready, c("noAccount", debit, category = "Food"), c("noCategory", debit, account = "dtb"),
            c("transfer", debit, kind = "OWN_TRANSFER", account = "dtb", category = "Other"))
        assertEquals(listOf("ready"), ReviewGroups.affected(Bulk.POST, items, items).map { it.id })
        assertEquals(4, ReviewGroups.affected(Bulk.FILL, items, items).size)
    }
}
