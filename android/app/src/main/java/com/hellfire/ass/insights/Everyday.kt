package com.hellfire.ass.insights

import android.content.Context
import com.hellfire.ass.tasks.TaskTime
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** What the owner decided about one person: whether they break through quiet hours, and how often to hear from them (0 = no cadence). */
data class PersonRule(val vip: Boolean = false, val cadenceDays: Int = 0)

/**
 * Owner-set people rules, kept as one small string in the "everyday" preferences (no database table), so they travel
 * in backups. One line per person: key, tab, "v" for VIP or "-", tab, cadence in days.
 */
object PeopleRules {
    const val PREFS = "everyday"
    private const val RULES = "people_rules"
    private const val NUDGED = "nudged"
    val cadenceChoices = listOf(7, 14, 30, 90)

    fun parse(text: String?): Map<String, PersonRule> = text.orEmpty().lines().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size != 3 || p[0].isBlank()) return@mapNotNull null
        p[0] to PersonRule(p[1] == "v", p[2].toIntOrNull()?.coerceIn(0, 365) ?: 0)
    }.filter { it.second.vip || it.second.cadenceDays > 0 }.toMap()

    fun write(rules: Map<String, PersonRule>): String = rules.filterValues { it.vip || it.cadenceDays > 0 }
        .entries.joinToString("\n") { (key, r) -> key.replace(Regex("[\\t\\n\\r]"), " ") + "\t" + (if (r.vip) "v" else "-") + "\t" + r.cadenceDays }

    private fun prefs(app: Context) = app.getSharedPreferences(PREFS, 0)
    fun all(app: Context): Map<String, PersonRule> = parse(prefs(app).getString(RULES, null))
    fun rule(app: Context, key: String): PersonRule = all(app)[key] ?: PersonRule()
    fun set(app: Context, key: String, rule: PersonRule) {
        prefs(app).edit().putString(RULES, write(all(app) + (key to rule))).apply()
    }
    /** Payments at or above this many shillings break through quiet hours; 0 means amounts alone never do. */
    fun vipAmount(app: Context): Long = prefs(app).getLong("vip_amount", 0)
    fun setVipAmount(app: Context, amount: Long) = prefs(app).edit().putLong("vip_amount", amount.coerceAtLeast(0)).apply()

    /** Person keys already nudged this week, with the time. Older entries are dropped. */
    fun nudged(app: Context, now: Long): Map<String, Long> = prefs(app).getString(NUDGED, "").orEmpty().lines().mapNotNull { line ->
        line.split('\t').takeIf { it.size == 2 }?.let { p -> p[1].toLongOrNull()?.let { p[0] to it } }
    }.filter { now - it.second < 7 * 86_400_000L }.toMap()
    fun recordNudges(app: Context, keys: Collection<String>, now: Long) {
        val merged = nudged(app, now) + keys.associateWith { now }
        prefs(app).edit().putString(NUDGED, merged.entries.joinToString("\n") { it.key.replace(Regex("[\\t\\n\\r]"), " ") + "\t" + it.value }).apply()
    }
}

/** VIP and focus rules: who and what may pass quiet hours. Everything else waits for the next brief or catch-up. */
object VipRules {
    fun breaksThrough(vipPerson: Boolean, amount: Long?, threshold: Long): Boolean = vipPerson || (threshold > 0 && amount != null && amount >= threshold)

    data class Alert(val text: String, val at: Long)

    /** VIP messages and large payments newer than [since]. Pure so quiet-hours behaviour can be tested. */
    fun pick(interactions: List<Interaction>, payments: List<Pair<String, Pair<Long, Long>>>, aliases: Map<String, String>, identities: Map<String, String>,
        rules: Map<String, PersonRule>, threshold: Long, since: Long, now: Long, sw: Boolean = false): List<Alert> {
        val messages = interactions.filter { it.incoming && !it.group && it.at > since && it.at <= now }
            .filter { rules[People.personKey(it.handle, aliases, identities)]?.vip == true }
            .groupBy { People.personKey(it.handle, aliases, identities) }.map { (_, list) ->
                val latest = list.maxBy { it.at }
                Alert((if (sw) "Ujumbe kutoka kwa " else "Message from ") + (aliases[latest.handle] ?: Handles.display(latest.raw)), latest.at)
            }
        val money = payments.filter { (_, v) -> v.second > since && v.second <= now && breaksThrough(false, v.first, threshold) }
            .map { (label, v) -> Alert((if (sw) "Malipo makubwa: " else "Large payment: ") + label + " " + com.hellfire.ass.finance.Money.display(v.first), v.second) }
        return (messages + money).sortedByDescending { it.at }
    }
}

/** Nudges for people the owner wants to stay in touch with, and birthdays from the phone's contacts. */
object Cadence {
    const val WEEKLY_CAP = 2
    data class Quiet(val key: String, val name: String, val days: Int, val weeks: Long)

    /** People whose last saved message is older than their cadence. Calls and meetings are not tracked, and the wording says so. */
    fun overdue(rules: Map<String, PersonRule>, people: List<Person>, names: Map<String, String>, now: Long): List<Quiet> =
        rules.filterValues { it.cadenceDays > 0 }.mapNotNull { (key, rule) ->
            val person = people.firstOrNull { it.key == key }
            val last = person?.lastAt ?: 0L
            val idle = (now - last) / 86_400_000L
            if (last > 0 && idle < rule.cadenceDays) return@mapNotNull null
            Quiet(key, person?.name ?: names[key] ?: key.substringAfter(':'), rule.cadenceDays, if (last > 0) (idle / 7).coerceAtLeast(1) else 0)
        }.sortedByDescending { it.weeks }

    /** Nudges already sent this week stay in the list; new ones fill the remaining slots, never more than [WEEKLY_CAP] in all. */
    fun pick(due: List<Quiet>, nudgedThisWeek: Set<String>): List<Quiet> {
        val already = due.filter { it.key in nudgedThisWeek }
        return (already + due.filter { it.key !in nudgedThisWeek }).take(WEEKLY_CAP)
    }

    fun text(q: Quiet, sw: Boolean): String = when {
        q.weeks == 0L -> if (sw) "Hakuna ujumbe uliohifadhiwa na ${q.name} (simu hazihesabiwi)" else "No message with ${q.name} saved (calls aren't tracked)"
        sw -> "Hakuna ujumbe na ${q.name} kwa wiki ${q.weeks} (simu hazihesabiwi)"
        else -> "No message with ${q.name} in ${q.weeks} week${if (q.weeks == 1L) "" else "s"} (calls aren't tracked)"
    }

    data class Birthday(val name: String, val month: Int, val day: Int)

    /** Contact event dates look like "1990-05-12" or "--05-12". */
    fun parseBirthday(value: String?): Pair<Int, Int>? {
        val m = Regex("^(?:\\d{4}|-)-(\\d{2})-(\\d{2})").find(value.orEmpty().trim()) ?: return null
        val month = m.groupValues[1].toInt(); val day = m.groupValues[2].toInt()
        return if (month in 1..12 && day in 1..31) month to day else null
    }

    /** Birthdays today and tomorrow, once each. */
    fun upcoming(all: List<Birthday>, today: LocalDate): List<Pair<Birthday, Int>> = all.mapNotNull { b ->
        (0..1).firstOrNull { offset -> today.plusDays(offset.toLong()).let { it.monthValue == b.month && it.dayOfMonth == b.day } }?.let { b to it }
    }.sortedBy { it.second }.take(3)

    fun birthdayText(b: Birthday, offset: Int, sw: Boolean) = if (sw) "${if (offset == 0) "Leo" else "Kesho"} ni siku ya kuzaliwa ya ${b.name}" else "${b.name}'s birthday is ${if (offset == 0) "today" else "tomorrow"}"
}

/** Suggested brief and review hours from what the owner actually does. Suggestions only; nothing changes without the owner. */
object SuggestedTimes {
    private const val MIN_SAMPLES = 8

    /** The most common local hour of [times] inside [range], or null with too few samples or no clear winner (under 35% of them). */
    fun busiestHour(times: List<Long>, range: IntRange): Int? {
        val hours = times.map { Instant.ofEpochMilli(it).atZone(TaskTime.zone).hour }.filter { it in range }
        if (hours.size < MIN_SAMPLES) return null
        val (hour, count) = hours.groupingBy { it }.eachCount().maxWith(compareBy<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key }).toPair()
        return hour.takeIf { count * 100 >= hours.size * 35 }
    }

    /** The review hour the owner usually finishes it at, if it differs from the current one. Brief: an hour before the owner's usual first task completion. */
    fun review(completedReviews: List<Long>, current: Int): Int? = busiestHour(completedReviews, 18..23)?.takeIf { it != current }
    fun brief(completedTasks: List<Long>, current: Int): Int? =
        busiestHour(completedTasks, 6..12)?.let { (it - 1).coerceIn(5, 9) }?.takeIf { it != current }
}

/** When the owner last left the app, so "what did I miss?" and the Home card know how long they were away. */
object AppPresence {
    private const val AWAY = 6 * 3_600_000L
    @Volatile var awaySince: Long? = null

    fun lastSeen(app: Context, now: Long): Long = app.getSharedPreferences(PeopleRules.PREFS, 0).getLong("last_seen", now - 12 * 3_600_000L)

    /** Call when the app comes to the foreground: remembers the absence if it was long enough to need a catch-up. */
    fun resumed(app: Context, now: Long) {
        val last = app.getSharedPreferences(PeopleRules.PREFS, 0).getLong("last_seen", 0)
        if (last > 0 && now - last >= AWAY && awaySince == null) awaySince = last
    }
    fun stopped(app: Context, now: Long) = app.getSharedPreferences(PeopleRules.PREFS, 0).edit().putLong("last_seen", now).apply()
}

/** Weekly review scheduling: the day (ISO 1 = Monday .. 7 = Sunday) and hour are the owner's; the hour stays out of quiet hours. */
object WeeklySchedule {
    const val DEFAULT_DAY = 7
    const val DEFAULT_HOUR = 19
    fun hour(raw: Int) = raw.coerceIn(8, 21)

    /** The next time to show the review: today if the slot has just arrived and today's review is not yet shown, otherwise the next slot. */
    fun next(day: Int, hour: Int, shownOn: String?, now: Long): Long {
        val local = Instant.ofEpochMilli(now).atZone(TaskTime.zone)
        val today = local.toLocalDate()
        var date = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(day.coerceIn(1, 7))))
        fun at(d: LocalDate) = d.atTime(hour, 0).atZone(TaskTime.zone).toInstant().toEpochMilli()
        if (date == today && at(date) <= now && shownOn != date.toString() && now - at(date) < 4 * 3_600_000L) return now
        if (at(date) <= now || shownOn == date.toString()) date = date.plusWeeks(1)
        return at(date)
    }
}
