package com.hellfire.ass.insights

import android.content.Context
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.calendar.CalendarAgenda
import com.hellfire.ass.calendar.CalendarAgendaLogic
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

data class PlanningPreference(val durationMinutes: Int = 30, val priority: Int = 1) {
    init { require(durationMinutes in 15..240 && priority in 0..2) }
}
data class PlanningSuggestion(val id: String, val task: AssistantTask, val start: Long, val end: Long,
    val durationMinutes: Int, val priority: Int, val reason: String)
data class DailyPlan(val suggestions: List<PlanningSuggestion>, val unplaced: Int, val explanation: String)

/** Read-only, deterministic slot proposals. Existing reminders and calendar entries are never changed here. */
object DailyPlanning {
    private const val PREFS = "daily-planning"
    private const val DAY = 86_400_000L
    private const val MINUTE = 60_000L
    private val statuses = setOf("ACCEPTED", "DISMISSED", "NOT_USEFUL", "COMPLETED")
    private fun id(task: AssistantTask) = UUID.nameUUIDFromBytes("planning:${task.id}:${task.dueAt}".toByteArray()).toString()

    fun build(now: Long, tasks: List<AssistantTask>, calendar: CalendarAgenda,
        preferences: Map<String, PlanningPreference> = emptyMap(), suppressed: Set<String> = emptySet(),
        startHour: Int = 9, endHour: Int = 18, limit: Int = 3): DailyPlan {
        require(startHour in 0..23 && endHour in 1..24 && startHour < endHour && limit in 1..10)
        val candidates = tasks.filter { it.state == "ACTIVE" && it.party == "OWNER" && it.kind != "BILL" &&
            it.condition == null && id(it) !in suppressed && it.dueAt >= now }
        if (calendar.status != "AVAILABLE" || calendar.truncated) return DailyPlan(emptyList(), candidates.size,
            "Calendar availability is incomplete; no free-time claim or slot proposal was made.")
        val day = Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate()
        val windows = (0L..1L).map { offset ->
            val d = day.plusDays(offset)
            val start = d.atStartOfDay(TaskTime.zone).plusHours(startHour.toLong()).toInstant().toEpochMilli()
            val end = d.atStartOfDay(TaskTime.zone).plusHours(endHour.toLong()).toInstant().toEpochMilli()
            maxOf(start, ((now + MINUTE + 15 * MINUTE - 1) / (15 * MINUTE)) * (15 * MINUTE)) to end
        }.filter { it.first < it.second }
        val busy = calendar.events.filter { it.busy }.map { event ->
            if (!event.allDay) event.start to event.end else {
                // Android all-day bounds are UTC calendar dates, not local midnight instants.
                val first = Instant.ofEpochMilli(event.start).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                val last = Instant.ofEpochMilli(event.end).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                first.atStartOfDay(TaskTime.zone).toInstant().toEpochMilli() to last.atStartOfDay(TaskTime.zone).toInstant().toEpochMilli()
            }
        }.filter { it.first < it.second }.toMutableList()
        val sorted = candidates.sortedWith(compareByDescending<AssistantTask> { preferences[it.id]?.priority ?: 1 }
            .thenBy { it.dueAt }.thenBy { it.id })
        val suggestions = mutableListOf<PlanningSuggestion>()
        for (task in sorted) {
            if (suggestions.size >= limit) break
            val pref = preferences[task.id] ?: PlanningPreference()
            val duration = pref.durationMinutes * MINUTE
            var slot: Pair<Long, Long>? = null
            for ((windowStart, windowEnd) in windows) {
                var start = windowStart
                val latest = minOf(windowEnd, task.dueAt)
                for ((busyStart, busyEnd) in busy.sortedBy { it.first }) {
                    if (busyEnd <= start) continue
                    if (busyStart >= start + duration) break
                    start = maxOf(start, busyEnd)
                }
                if (start + duration <= latest) { slot = start to start + duration; break }
            }
            if (slot != null) {
                busy += slot
                suggestions += PlanningSuggestion(id(task), task, slot.first, slot.second, pref.durationMinutes, pref.priority,
                    "A ${pref.durationMinutes}-minute gap before the ${TaskTime.display(task.dueAt)} EAT deadline; " +
                        when (pref.priority) { 2 -> "your high priority"; 0 -> "your low priority"; else -> "normal priority" } +
                        if (task.id !in preferences) ". Duration is an editable 30-minute assumption." else ". Uses your saved duration.")
            }
        }
        return DailyPlan(suggestions, (candidates.size - suggestions.size).coerceAtLeast(0),
            "Suggested work slots in $startHour:00–$endHour:00 EAT today/tomorrow. No reminders or calendar entries have changed.")
    }

    fun preference(context: Context, task: String): PlanningPreference {
        val prefs = context.getSharedPreferences(PREFS, 0)
        return PlanningPreference(prefs.getInt("duration:$task", 30).coerceIn(15, 240), prefs.getInt("priority:$task", 1).coerceIn(0, 2))
    }

    fun savePreference(context: Context, task: String, preference: PlanningPreference) {
        context.getSharedPreferences(PREFS, 0).edit().putInt("duration:$task", preference.durationMinutes)
            .putInt("priority:$task", preference.priority).apply()
    }

    /** Only opaque IDs, timestamps and states are stored here; never task text or source contents. */
    fun feedback(context: Context, suggestion: PlanningSuggestion, status: String, now: Long = System.currentTimeMillis()) {
        require(status in statuses)
        val prefs = context.getSharedPreferences(PREFS, 0)
        val value = JSONObject().put("task", suggestion.task.id).put("status", status).put("at", now)
        prefs.edit().putString("feedback:${suggestion.id}", value.toString()).apply()
    }

    fun feedbackStatus(context: Context, suggestion: String): String? = context.getSharedPreferences(PREFS, 0)
        .getString("feedback:$suggestion", null)?.let { runCatching { JSONObject(it).getString("status") }.getOrNull() }

    suspend fun load(app: HellFireApp, now: Long = System.currentTimeMillis()): DailyPlan = withContext(Dispatchers.IO) {
        val prefs = app.getSharedPreferences(PREFS, 0)
        val suppressed = mutableSetOf<String>()
        for ((key, raw) in prefs.all) {
            if (!key.startsWith("feedback:") || raw !is String) continue
            val value = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            if (now - value.optLong("at") > 30 * DAY) { prefs.edit().remove(key).apply(); continue }
            if (value.optString("status") == "DISMISSED" &&
                Instant.ofEpochMilli(value.optLong("at")).atZone(TaskTime.zone).toLocalDate() != Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate()) {
                prefs.edit().remove(key).apply(); continue
            }
            val task = app.database.tasks().task(value.optString("task"))
            if (task?.state == "DONE" && value.optString("status") == "ACCEPTED")
                prefs.edit().putString(key, value.put("status", "COMPLETED").toString()).apply()
            suppressed += key.removePrefix("feedback:")
        }
        val today = Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate()
        val calendar = app.calendar.agenda(today.atStartOfDay(TaskTime.zone).toInstant().toEpochMilli(),
            today.plusDays(2).atStartOfDay(TaskTime.zone).toInstant().toEpochMilli())
        val tasks = app.database.tasks().period(now, now + 7 * DAY).filter { app.database.calendar().link(it.id)?.state != "LINKED" }
        val overrides = tasks.filter { prefs.contains("duration:${it.id}") || prefs.contains("priority:${it.id}") }
            .associate { it.id to preference(app, it.id) }
        build(now, tasks, calendar, overrides, suppressed)
    }

    fun validate(suggestion: PlanningSuggestion, current: AssistantTask?, calendar: CalendarAgenda, now: Long) {
        require(current != null && current.state == "ACTIVE" && current.updatedAt == suggestion.task.updatedAt && current.dueAt == suggestion.task.dueAt) { "The task changed. Refresh the plan before reviewing its slot." }
        require(suggestion.start > now && suggestion.end <= current.dueAt) { "The suggested time has passed. Refresh the plan." }
        require(calendar.status == "AVAILABLE" && !calendar.truncated) { "Calendar availability cannot be checked. Review your calendar first." }
        require(calendar.events.none { it.busy && CalendarAgendaLogic.inWindow(it, suggestion.start, suggestion.end) }) { "Another event now occupies this slot. Refresh the plan." }
    }
}
