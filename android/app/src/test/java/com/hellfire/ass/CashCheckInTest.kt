package com.hellfire.ass

import com.hellfire.ass.finance.CashCheckIn
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.finance.MerchantAlias
import com.hellfire.ass.tasks.TaskTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CashCheckInTest {
    private val now = TaskTime.parse("2026-12-12 21:00")

    private fun entry(id: String, kind: String, amount: Long, at: String, description: String = id, reversesId: String? = null) =
        LedgerEntry(id, "cash", id, kind, amount, "Food", description, TaskTime.parse(at), 1, id, reversesId = reversesId)

    private fun review(id: String, merchant: String?, provider: String = "MPESA") = FinanceCandidate(
        id, "src-$id", provider = provider, reference = null, kind = "EXPENSE", amount = 1_000, fee = 0,
        merchant = merchant, evidence = id, occurredAt = now,
    )

    @Test fun `empty day`() {
        val yesterday = entry("yesterday", "EXPENSE", -2_000, "2026-12-11 21:00")
        val lines = CashCheckIn.lines(listOf(yesterday), emptyList(), emptyList(), now)
        assertTrue(lines.expenses.isEmpty())
        assertTrue(lines.unknownMerchants.isEmpty())
        val blank = CashCheckIn.lines(emptyList(), emptyList(), emptyList(), now)
        assertTrue(blank.expenses.isEmpty())
        assertTrue(blank.unknownMerchants.isEmpty())
    }

    @Test fun `one expense line`() {
        val lines = CashCheckIn.lines(listOf(
            entry("lunch", "EXPENSE", -3_000, "2026-12-12 18:00", "bodaboda"),
            entry("pay", "INCOME", 9_000, "2026-12-12 08:00", "salary"),
        ), emptyList(), emptyList(), now)
        assertEquals(listOf("bodaboda · TZS 3,000"), lines.expenses)
    }

    @Test fun `one unknown merchant`() {
        val alias = MerchantAlias("MPESA", "111", "Shop", "Food", 1)
        val lines = CashCheckIn.lines(emptyList(), listOf(review("known", "111"), review("unknown", "222"), review("blank", null)), listOf(alias), now)
        assertEquals(listOf("MPESA · 222"), lines.unknownMerchants)
    }

    @Test fun `reversal excluded`() {
        val lines = CashCheckIn.lines(listOf(
            entry("lunch", "EXPENSE", -4_000, "2026-12-12 12:00", "lunch"),
            entry("rev", "ADJUSTMENT", 4_000, "2026-12-12 12:00", "Reversal: lunch", reversesId = "lunch"),
            entry("fake", "EXPENSE", 4_000, "2026-12-12 13:00", "fake reversal", reversesId = "other"),
        ), emptyList(), emptyList(), now)
        assertEquals(listOf("lunch · TZS 4,000"), lines.expenses)
        assertTrue(lines.expenses.none { it.contains("Reversal") || it.contains("fake") })
    }

    @Test fun `default category follows the item words`() {
        assertEquals("Transport", CashCheckIn.categoryFor("bodaboda", "Other"))
        assertEquals("Food", CashCheckIn.categoryFor("chakula", "Other"))
        assertEquals("Family", CashCheckIn.categoryFor("bodaboda", "Family"))
    }
}
