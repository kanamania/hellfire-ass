package com.hellfire.ass

import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.insights.*
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import org.junit.Assert.*
import org.junit.Test

class CashFlowTest {
    private val now = TaskTime.parse("2026-11-20 07:00")
    private fun salary(day: String) = LedgerEntry("s$day", "dtb", "s$day", "INCOME", 2_450_000, "Salary", "SALARY", TaskTime.parse("$day 08:00"), 1, "s$day")
    private fun bill(id: String, amount: Long, due: String) = AssistantTask(id, "src", id, TaskTime.parse(due), party = "OWNER", evidence = "Synthetic",
        state = "ACTIVE", createdAt = 1, updatedAt = 1, kind = "BILL", amount = amount)
    private fun brief(balance: Long, bills: List<AssistantTask>, income: List<RecurringPayment>) = Briefs.build(BriefInputs(false, now, bills, 0, 0, 0, 0,
        WaitingOn(emptyList(), emptyList()), emptyList(), Recurring.forecast(bills, balance, now), emptyList(), income = income))

    @Test fun `salary seen three months running counts as expected income`() {
        val income = Recurring.detect(listOf(salary("2026-08-25"), salary("2026-09-25"), salary("2026-10-25")), now, "INCOME")
        assertEquals(1, income.size); assertEquals(2_450_000, income.single().amount)
        assertEquals("2026-11-25 08:00", TaskTime.display(income.single().nextAt))
        assertTrue(Recurring.detect(listOf(salary("2026-08-25"), salary("2026-09-25"), salary("2026-10-25")), now).isEmpty()) // not an expense
    }
    @Test fun `brief counts expected income before warning about bills`() {
        val income = Recurring.detect(listOf(salary("2026-08-25"), salary("2026-09-25"), salary("2026-10-25")), now, "INCOME")
        val bills = listOf(bill("Rent", 900_000, "2026-12-01 09:00"))
        // Balance alone would be short, but the salary arrives first: an informational line, not a warning.
        val covered = brief(300_000, bills, income).sections.first { it.title == "Bills" }.lines.last()
        assertFalse(covered.warn)
        assertEquals("Next 30 days: TZS 300,000 + expected income TZS 2,450,000 − bills TZS 900,000 = TZS 1,850,000", covered.text)
        val short = brief(300_000, bills, emptyList()).sections.first { it.title == "Bills" }.lines.last()
        assertTrue(short.warn)
        assertTrue(short.text.contains("shortfall from 1 Dec, 09:00"))
        assertTrue(short.text.contains("TZS 600,000"))
        assertTrue(short.detail!!.contains("excludes unlogged cash"))
    }

    @Test fun `bill before salary warns even when the ending balance is positive`() {
        val income = listOf(RecurringPayment("Salary", "Income", 1_000_000, 3, now - 1, TaskTime.parse("2026-11-25 08:00"), false))
        val bills = listOf(bill("Rent", 500_000, "2026-11-23 09:00"))
        val projection = Recurring.cashFlow(Recurring.forecast(bills, 100_000, now), income, now)
        assertEquals(600_000L, projection.end)
        assertEquals(-400_000L, projection.minimum)
        assertEquals(TaskTime.parse("2026-11-23 09:00"), projection.firstShortfallAt!!)
        assertEquals(400_000L, projection.largestShortfall)
        assertTrue(brief(100_000, bills, income).sections.first { it.title == "Bills" }.lines.last().warn)
    }

    @Test fun `same timestamp does not assume income clears before a bill`() {
        val at = TaskTime.parse("2026-11-25 08:00")
        val income = listOf(RecurringPayment("Salary", "Income", 900_000, 3, now - 1, at, false))
        val bills = listOf(bill("Rent", 500_000, "2026-11-25 08:00"))
        val p = Recurring.cashFlow(Recurring.forecast(bills, 100_000, now), income, now)
        assertEquals(at, p.firstShortfallAt!!)
        assertFalse(p.points.first().expectedIncome)
        assertEquals(500_000L, p.end)
    }

    @Test fun `unpriced bills and variable income remain visible assumptions`() {
        val unknown = bill("School", 1, "2026-11-24 09:00").copy(amount = null)
        val income = listOf(RecurringPayment("Sales", "Income", 900_000, 3, now - 1, now + 1000, true))
        val p = Recurring.cashFlow(Recurring.forecast(listOf(unknown), 100_000, now), income, now)
        assertEquals(1, p.unpricedBills)
        assertEquals(1, p.variableIncome)
        assertEquals(100_000L, p.withoutIncomeEnd)
        val line = brief(100_000, listOf(unknown), income).sections.first { it.title == "Bills" }.lines.last()
        assertTrue(line.warn)
        assertTrue(line.detail!!.contains("not guaranteed"))
        assertTrue(line.detail!!.contains("1 bill(s) have no amount"))
    }

    @Test fun `overdue bill and late income are charged and credited now, income outside the window is excluded`() {
        val bills = listOf(bill("Late bill", 500_000, "2026-11-19 09:00"))
        val income = listOf(RecurringPayment("Late salary", "Income", 900_000, 3, now - 2, now - 1, false),
            RecurringPayment("Later salary", "Income", 900_000, 3, now - 2, now + 30 * 86_400_000L, false))
        val p = Recurring.cashFlow(Recurring.forecast(bills, 100_000, now), income, now)
        assertEquals(now, p.firstShortfallAt!!)
        assertEquals(2, p.points.size) // the late salary counts at now; the one 30 days out does not
        assertEquals(400_000L, p.largestShortfall)
        assertEquals(500_000L, p.end)
    }

    @Test fun `cash flow refuses integer overflow`() {
        val income = listOf(RecurringPayment("Income", "Income", 1, 3, now - 1, now + 1, false))
        assertThrows(ArithmeticException::class.java) {
            Recurring.cashFlow(Recurring.forecast(emptyList(), Long.MAX_VALUE, now), income, now)
        }
    }
    @Test fun `a salary a few days late still counts as expected income`() {
        val late = TaskTime.parse("2026-11-27 07:00")
        val income = Recurring.detect(listOf(salary("2026-08-25"), salary("2026-09-25"), salary("2026-10-25")), late, "INCOME")
        val bills = listOf(bill("Rent", 900_000, "2026-12-01 09:00"))
        assertEquals(2_450_000 + 300_000 - 900_000, Recurring.cashFlowEnd(Recurring.forecast(bills, 300_000, late), income, late))
    }
}
