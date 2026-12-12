package com.hellfire.ass

import com.hellfire.ass.finance.FinanceChecks
import com.hellfire.ass.finance.FinanceParser
import org.junit.Assert.*
import org.junit.Test

class FinanceLoopTest {
    private fun kind(sender: String, text: String) = FinanceParser.parse(sender, text)!!.kind

    @Test fun `synthetic own-account phrase is OWN_TRANSFER`() {
        assertEquals("OWN_TRANSFER", kind("M-PESA", "Synthetic transferred from your M-Pesa to your CRDB TZS 5,000"))
        assertEquals("OWN_TRANSFER", kind("M-PESA", "Synthetic umetuma kutoka akaunti yako kwenda akaunti yako TZS 5,000"))
        assertEquals("OWN_TRANSFER", kind("CRDB", "Synthetic own account transfer TZS 10,000"))
    }

    @Test fun `synthetic transfer to a person stays EXPENSE`() {
        assertEquals("EXPENSE", kind("M-PESA", "Synthetic you transferred TZS 5000 to JOHN"))
        assertEquals("EXPENSE", kind("M-PESA", "Synthetic umetuma kwa Juma TZS 5,000"))
    }

    @Test fun `synthetic incoming credit stays INCOME`() {
        assertEquals("INCOME", kind("M-PESA", "Synthetic umepokea TZS 5,000"))
        assertEquals("INCOME", kind("CRDB", "Synthetic TZS 50,000 credited to your account from JOHN"))
    }

    @Test fun `synthetic balanceGap is null when equal and the difference when not`() {
        assertNull(FinanceChecks.balanceGap(1_000, 1_000))
        assertNull(FinanceChecks.balanceGap(null, 1_000))
        assertEquals(250L, FinanceChecks.balanceGap(1_250, 1_000))
    }

    @Test fun `synthetic reference is removed from mirrored evidence and the amount stays`() {
        val text = FinanceParser.redactReference("Synthetic ref SYNTHETIC-123 TZS 5,000 lipa namba 123456")
        assertFalse(text, text.contains("SYNTHETIC-123"))
        assertTrue(text, text.contains("5,000"))
        assertTrue(text, text.contains("123456"))
    }

    @Test fun `synthetic leading id is removed and plain words after a reference keyword stay`() {
        val text = FinanceParser.redactReference("SYN12ABC34 Confirmed. TZS 2,000 paid")
        assertFalse(text, text.contains("SYN12ABC34"))
        assertTrue(text, text.contains("2,000"))
        assertEquals("Muamala umekamilika", FinanceParser.redactReference("Muamala umekamilika"))
        assertEquals("Reference: invoice", FinanceParser.redactReference("Reference: invoice"))
    }
}
