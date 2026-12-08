package com.hellfire.ass.assistant

import java.time.LocalTime

/** Numbers and clock times as a Swahili speaker says them; the inverse of [com.hellfire.ass.finance.SwahiliAmount.parse]. */
object SwahiliSpoken {
    private val units = listOf("", "moja", "mbili", "tatu", "nne", "tano", "sita", "saba", "nane", "tisa")
    private val tens = listOf("", "kumi", "ishirini", "thelathini", "arobaini", "hamsini", "sitini", "sabini", "themanini", "tisini")

    /** "elfu kumi na tano" for 15,000. Digits are kept at 100 million and above, where the words get unwieldy. */
    fun number(value: Long): String {
        require(value >= 0)
        if (value == 0L) return "sifuri"
        if (value >= 100_000_000L) return value.toString()
        val parts = mutableListOf<String>()
        fun group(multiplier: String, count: Long) { if (count > 0) parts += "$multiplier ${below100(count)}" }
        group("milioni", value / 1_000_000)
        group("laki", value % 1_000_000 / 100_000)
        group("elfu", value % 100_000 / 1_000)
        group("mia", value % 1_000 / 100)
        val rest = value % 100
        if (rest > 0) parts += below100(rest)
        return parts.joinToString(" na ")
    }

    private fun below100(n: Long): String = when {
        n < 10 -> units[n.toInt()]
        n % 10 == 0L -> tens[(n / 10).toInt()]
        else -> tens[(n / 10).toInt()] + " na " + units[(n % 10).toInt()]
    }

    fun amount(value: Long): String = "shilingi " + number(value)

    /**
     * Swahili hours count from sunrise, so 07:00 is "saa moja asubuhi" and 19:00 "saa moja jioni".
     * Periods: asubuhi 04-11, mchana 12-15, jioni 16-19, usiku 20-03.
     */
    fun clock(time: LocalTime): String {
        val hour = time.hour
        val period = when (hour) { in 4..11 -> "asubuhi"; in 12..15 -> "mchana"; in 16..19 -> "jioni"; else -> "usiku" }
        val words = number(((hour + 5) % 12 + 1).toLong())
        val minutes = when (time.minute) { 0 -> ""; 30 -> " na nusu"; else -> " na dakika " + number(time.minute.toLong()) }
        return "saa $words$minutes $period"
    }
}
