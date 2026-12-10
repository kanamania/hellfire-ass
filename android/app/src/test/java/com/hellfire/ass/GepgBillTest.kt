package com.hellfire.ass

import com.hellfire.ass.finance.GepgBill
import com.hellfire.ass.tasks.TaskTime
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class GepgBillTest {
    private val now = LocalDate.of(2026, 12, 10).atTime(10, 0).atZone(TaskTime.zone).toInstant().toEpochMilli()
    private fun due(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).atTime(9, 0).atZone(TaskTime.zone).toInstant().toEpochMilli()

    @Test fun `a bill notice with control number amount and date proposes a bill`() {
        val n = GepgBill.parse("SYNTHETIC GePG: Control number 991234567890 amount TZS 120,000.00, pay before 20/12/2026.", now)!!
        assertEquals("991234567890", n.controlNumber); assertEquals(120_000L, n.amount); assertEquals(due(2026, 12, 20), n.dueAt)
    }
    @Test fun `without a date the bill is due in three days`() {
        val n = GepgBill.parse("Namba ya malipo 991234567890. Kiasi TZS 5,000. Lipa kabla ya wakati.", now)!!
        assertEquals(due(2026, 12, 13), n.dueAt)
    }
    @Test fun `payment confirmations, missing amounts and short numbers are not bills`() {
        assertNull(GepgBill.parse("Control number 991234567890 TZS 120,000 paid successfully.", now))
        assertNull(GepgBill.parse("Control number 991234567890, pay before 20/12/2026.", now))
        assertNull(GepgBill.parse("Control number 12345 amount TZS 120,000, pay before 20/12/2026.", now))
        assertNull(GepgBill.parse("Call 255712345678 to pay TZS 5,000 tomorrow.", now))
    }
}
