package com.hellfire.ass

import com.hellfire.ass.calendar.HolidayPrefs
import com.hellfire.ass.calendar.Holidays
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class HolidaysTest {
    private fun d(text: String) = LocalDate.parse(text)

    @Test fun `Easter follows the Gregorian rule`() {
        assertEquals(d("2026-04-05"), Holidays.easter(2026))
        assertEquals(d("2027-03-28"), Holidays.easter(2027))
        assertEquals(d("2026-04-03"), Holidays.year(2026).first { it.id == "good_friday" }.date)
        assertEquals(d("2027-03-29"), Holidays.year(2027).first { it.id == "easter_monday" }.date)
    }

    @Test fun `fixed holidays are confirmed and moon holidays are expected`() {
        val year = Holidays.year(2027)
        assertEquals(d("2027-12-09"), year.first { it.id == "independence" }.date)
        assertEquals(d("2027-10-14"), year.first { it.id == "nyerere" }.date)
        assertEquals(d("2027-04-07"), year.first { it.id == "karume" }.date)
        assertTrue(year.filter { it.id in setOf("eid_fitr", "eid_adha", "maulid") }.all { it.expected })
        assertTrue(year.filter { it.id !in setOf("eid_fitr", "eid_adha", "maulid") }.none { it.expected })
        assertEquals(16, year.size)
        assertEquals(11 + 2, Holidays.year(2030).size)
    }

    @Test fun `owner confirmation moves an expected holiday and clears the flag`() {
        val eid = Holidays.year(2027).first { it.id == "eid_fitr" }
        val moved = Holidays.year(2027, mapOf(eid.key to d("2027-03-11"))).first { it.id == "eid_fitr" }
        assertEquals(d("2027-03-11"), moved.date)
        assertFalse(moved.expected)
        // A stored date never moves a fixed holiday.
        assertEquals(d("2027-12-09"), Holidays.year(2027, mapOf("independence:2027" to d("2027-12-10"))).first { it.id == "independence" }.date)
        assertEquals(mapOf(eid.key to d("2027-03-11")), HolidayPrefs.parse("${eid.key}=2027-03-11,bad,x=notadate"))
    }

    @Test fun `weekends and holidays are non-working and suggest the previous working day`() {
        assertTrue(Holidays.nonWorking(d("2026-12-12"))) // Saturday
        assertTrue(Holidays.nonWorking(d("2026-12-09"))) // Independence Day, a Wednesday
        assertFalse(Holidays.nonWorking(d("2026-12-10")))
        assertEquals(d("2026-12-11"), Holidays.previousWorkingDay(d("2026-12-12")))
        assertEquals(d("2026-12-24"), Holidays.previousWorkingDay(d("2026-12-28")))
        assertEquals(d("2026-12-08"), Holidays.previousWorkingDay(d("2026-12-09")))
        assertEquals("falls on Saturday, banks are closed. Consider Friday 11 Dec", Holidays.shiftHint(d("2026-12-12")))
        assertTrue(Holidays.shiftHint(d("2026-12-09"))!!.startsWith("falls on Independence Day"))
        assertNull(Holidays.shiftHint(d("2026-12-10")))
    }

    @Test fun `window lookup crosses year ends`() {
        assertEquals(listOf("christmas", "boxing", "new_year", "zanzibar_revolution"), Holidays.between(d("2026-12-20"), d("2027-01-12")).map { it.id })
    }
}
