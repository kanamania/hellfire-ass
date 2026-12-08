package com.hellfire.ass

import com.hellfire.ass.assistant.SwahiliSpoken
import com.hellfire.ass.finance.CashParser
import com.hellfire.ass.finance.EnglishAmount
import com.hellfire.ass.finance.SwahiliAmount
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime

class SwahiliSpokenTest {
    private val table = listOf(
        1L to "moja", 9L to "tisa", 10L to "kumi", 15L to "kumi na tano", 40L to "arobaini", 99L to "tisini na tisa",
        100L to "mia moja", 250L to "mia mbili na hamsini", 500L to "mia tano", 1_000L to "elfu moja", 1_005L to "elfu moja na tano",
        2_500L to "elfu mbili na mia tano", 15_000L to "elfu kumi na tano", 100_000L to "laki moja",
        1_200_000L to "milioni moja na laki mbili", 1_234_567L to "milioni moja na laki mbili na elfu thelathini na nne na mia tano na sitini na saba",
        50_000_000L to "milioni hamsini",
    )

    @Test fun `numbers are spoken in Swahili`() {
        for ((value, words) in table) assertEquals(value.toString(), words, SwahiliSpoken.number(value))
        assertEquals("shilingi milioni moja na laki mbili", SwahiliSpoken.amount(1_200_000))
        assertEquals("sifuri", SwahiliSpoken.number(0))
        assertEquals("123456789", SwahiliSpoken.number(123_456_789))
    }

    @Test fun `spoken numbers parse back to the same value`() {
        // A bare number below 100 has no multiplier and is not an amount on its own, so only 100 and up round-trips.
        for ((value, _) in table.filter { it.first in 100..99_999_999 }) {
            val tokens = SwahiliSpoken.number(value).split(" ").filter { it != "na" }
            assertEquals(value.toString(), value, SwahiliAmount.parse(tokens))
        }
        // Every value below 10,000 and a spread of larger ones, except the ones that say the same thing as another number.
        for (value in (100L..9_999L) + listOf(10_500L, 99_999L, 100_050L, 250_300L, 1_000_001L, 7_654_321L, 99_999_999L)) {
            val ambiguous = value % 1_000 in 1..9 && value / 1_000 % 10 == 0L && value / 1_000 in 10..99
            if (ambiguous) continue
            assertEquals(value.toString(), value, SwahiliAmount.parse(SwahiliSpoken.number(value).split(" ").filter { it != "na" }))
        }
    }

    @Test fun `clock times follow Swahili hours`() {
        val cases = listOf("07:00" to "saa moja asubuhi", "19:00" to "saa moja jioni", "13:00" to "saa saba mchana", "12:00" to "saa sita mchana",
            "00:00" to "saa sita usiku", "01:00" to "saa saba usiku", "06:30" to "saa kumi na mbili na nusu asubuhi",
            "15:45" to "saa tisa na dakika arobaini na tano mchana", "22:10" to "saa nne na dakika kumi usiku", "05:00" to "saa kumi na moja asubuhi")
        for ((time, words) in cases) assertEquals(time, words, SwahiliSpoken.clock(LocalTime.parse(time)))
    }

    @Test fun `English number words`() {
        val cases = listOf("three thousand" to 3_000L, "twenty-five thousand" to 25_000L, "two thousand five hundred" to 2_500L,
            "one hundred and fifty" to 150L, "one million two hundred thousand" to 1_200_000L, "fifteen" to 15L, "hundred" to 100L)
        for ((words, value) in cases) assertEquals(words, value, EnglishAmount.parse(words.split(" ")))
        assertNull(EnglishAmount.parse(listOf("soda", "three")))
        assertNull(EnglishAmount.parse(listOf("and")))
    }

    @Test fun `cash parser takes English and Swahili words`() {
        assertEquals(listOf("bodaboda" to 3_000L), CashParser.parse("bodaboda three thousand"))
        assertEquals(listOf("lunch" to 12_500L), CashParser.parse("lunch twelve thousand five hundred"))
        assertEquals(listOf("soda" to 2_500L), CashParser.parse("soda elfu mbili mia tano"))
        assertEquals(listOf("chakula" to 5_550L), CashParser.parse("chakula elfu tano mia tano hamsini"))
    }
}
