package com.hellfire.ass.calendar

import android.content.Context
import com.hellfire.ass.tasks.TaskTime
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** [expected] dates depend on moon sighting; they stay "expected" until the owner confirms or moves them in Settings. */
data class Holiday(val id: String, val date: LocalDate, val name: String, val nameSw: String, val expected: Boolean = false) {
    fun label(sw: Boolean) = if (sw) nameSw else name
    /** Key under which the owner's confirmation is stored: moon-dependent dates are per year. */
    val key get() = "$id:${date.year}"
}

/**
 * Tanzania public holidays, bundled and offline.
 * Fixed dates and the Easter rule (Good Friday, Easter Monday) agree across timeanddate.com/holidays/tanzania/2027,
 * publicholidays.africa/tanzania and Wikipedia "Public holidays in Tanzania".
 * Eid al-Fitr, Eid al-Adha and Maulid follow moon sighting and those sources disagree by a day or more, so the dates below are
 * astronomical estimates marked "expected"; the government announcement decides. Years other than 2026 and 2027 list fixed holidays only.
 */
object Holidays {
    private val fixed = listOf(
        Triple("new_year", 1 to 1, "New Year's Day" to "Mwaka Mpya"),
        Triple("zanzibar_revolution", 1 to 12, "Zanzibar Revolution Day" to "Siku ya Mapinduzi ya Zanzibar"),
        Triple("karume", 4 to 7, "Karume Day" to "Siku ya Karume"),
        Triple("union", 4 to 26, "Union Day" to "Siku ya Muungano"),
        Triple("labour", 5 to 1, "Workers' Day" to "Siku ya Wafanyakazi"),
        Triple("saba_saba", 7 to 7, "Saba Saba" to "Saba Saba"),
        Triple("nane_nane", 8 to 8, "Farmers' Day (Nane Nane)" to "Siku ya Wakulima (Nane Nane)"),
        Triple("nyerere", 10 to 14, "Nyerere Day" to "Siku ya Mwalimu Nyerere"),
        Triple("independence", 12 to 9, "Independence Day" to "Siku ya Uhuru"),
        Triple("christmas", 12 to 25, "Christmas Day" to "Krismasi"),
        Triple("boxing", 12 to 26, "Boxing Day" to "Siku ya Boksi"),
    )
    private val islamic = mapOf(
        2026 to listOf(Triple("eid_fitr", LocalDate.of(2026, 3, 20), "Eid al-Fitr" to "Idd el Fitr"),
            Triple("eid_adha", LocalDate.of(2026, 5, 27), "Eid al-Adha" to "Idd el Hajj"),
            Triple("maulid", LocalDate.of(2026, 8, 25), "Maulid" to "Maulid")),
        2027 to listOf(Triple("eid_fitr", LocalDate.of(2027, 3, 10), "Eid al-Fitr" to "Idd el Fitr"),
            Triple("eid_adha", LocalDate.of(2027, 5, 17), "Eid al-Adha" to "Idd el Hajj"),
            Triple("maulid", LocalDate.of(2027, 8, 15), "Maulid" to "Maulid")),
    )

    /** Western Easter Sunday (anonymous Gregorian algorithm). */
    fun easter(year: Int): LocalDate {
        val a = year % 19; val b = year / 100; val c = year % 100
        val d = b / 4; val e = b % 4; val f = (b + 8) / 25; val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30; val i = c / 4; val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7; val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31; val day = (h + l - 7 * m + 114) % 31 + 1
        return LocalDate.of(year, month, day)
    }

    /** [confirmed] maps [Holiday.key] to the date the owner confirmed or moved the holiday to. */
    fun year(year: Int, confirmed: Map<String, LocalDate> = emptyMap()): List<Holiday> {
        val easter = easter(year)
        val all = fixed.map { (id, md, names) -> Holiday(id, LocalDate.of(year, md.first, md.second), names.first, names.second) } +
            Holiday("good_friday", easter.minusDays(2), "Good Friday", "Ijumaa Kuu") +
            Holiday("easter_monday", easter.plusDays(1), "Easter Monday", "Jumatatu ya Pasaka") +
            islamic[year].orEmpty().map { (id, date, names) -> Holiday(id, date, names.first, names.second, expected = true) }
        return all.map { h -> confirmed[h.key]?.takeIf { h.expected }?.let { h.copy(date = it, expected = false) } ?: h }.sortedBy { it.date }
    }

    fun between(from: LocalDate, to: LocalDate, confirmed: Map<String, LocalDate> = emptyMap()): List<Holiday> =
        (from.year..to.year).flatMap { year(it, confirmed) }.filter { it.date >= from && it.date <= to }

    fun on(date: LocalDate, confirmed: Map<String, LocalDate> = emptyMap()): Holiday? = year(date.year, confirmed).firstOrNull { it.date == date }

    fun nonWorking(date: LocalDate, confirmed: Map<String, LocalDate> = emptyMap()): Boolean =
        date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY || on(date, confirmed) != null

    fun previousWorkingDay(date: LocalDate, confirmed: Map<String, LocalDate> = emptyMap()): LocalDate {
        var day = date.minusDays(1)
        while (nonWorking(day, confirmed)) day = day.minusDays(1)
        return day
    }

    /** "Saturday", "Independence Day" or null when banks are open that day. */
    fun closedReason(date: LocalDate, confirmed: Map<String, LocalDate> = emptyMap()): String? =
        on(date, confirmed)?.name ?: date.dayOfWeek.takeIf { it == DayOfWeek.SATURDAY || it == DayOfWeek.SUNDAY }?.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

    /** A proposal only: "falls on Saturday; banks are closed. Consider Friday 12 Dec." Null on a working day. */
    fun shiftHint(date: LocalDate, confirmed: Map<String, LocalDate> = emptyMap()): String? {
        val reason = closedReason(date, confirmed) ?: return null
        val earlier = previousWorkingDay(date, confirmed)
        return "falls on $reason, banks are closed. Consider ${earlier.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${earlier.dayOfMonth} ${earlier.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)}"
    }

    /** Holiday lines for the Ask calendar answer, one per holiday in [start, end). Empty when there are none. */
    fun text(start: Long, end: Long, confirmed: Map<String, LocalDate> = emptyMap()): String {
        val from = java.time.Instant.ofEpochMilli(start).atZone(TaskTime.zone).toLocalDate()
        val to = java.time.Instant.ofEpochMilli(end - 1).atZone(TaskTime.zone).toLocalDate()
        return between(from, to, confirmed).joinToString("") { "\nPublic holiday · ${it.date} · ${it.name}" + if (it.expected) " (expected, not confirmed)" else "" }
    }
}

/** The owner's confirmed or moved moon-dependent dates, stored as one string "eid_fitr:2027=2027-03-10,..." (part of the backup settings). */
object HolidayPrefs {
    private fun prefs(context: Context) = context.getSharedPreferences("holidays", 0)
    fun confirmed(context: Context): Map<String, LocalDate> = parse(prefs(context).getString("confirmed", ""))
    fun set(context: Context, key: String, date: LocalDate?) {
        val map = confirmed(context).toMutableMap()
        if (date == null) map.remove(key) else map[key] = date
        prefs(context).edit().putString("confirmed", map.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()
    }
    fun parse(text: String?): Map<String, LocalDate> = text.orEmpty().split(',').mapNotNull { part ->
        val (key, date) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
        runCatching { key to LocalDate.parse(date) }.getOrNull()
    }.toMap()
}
