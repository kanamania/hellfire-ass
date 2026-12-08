package com.hellfire.ass

import android.app.Application
import com.hellfire.ass.calendar.CalendarAgenda
import com.hellfire.ass.calendar.CalendarEvent
import com.hellfire.ass.insights.DailyPlanning
import com.hellfire.ass.insights.PlanningPreference
import com.hellfire.ass.tasks.AssistantTask
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DailyPlanningTest {
    private fun at(text: String) = Instant.parse("2026-12-07T${text}:00Z").toEpochMilli()
    private val now get() = at("06:00") // 09:00 EAT
    private fun task(id: String, due: Long = at("12:00")) = AssistantTask(id, "source-$id", "Task $id", due,
        party = "OWNER", evidence = "synthetic", state = "ACTIVE", createdAt = 1, updatedAt = 2)

    @Test fun `slots avoid overlapping busy events and each other before deadlines`() {
        val agenda = CalendarAgenda("AVAILABLE", listOf(CalendarEvent(1, 1, "Busy", at("06:00"), at("08:00")),
            CalendarEvent(2, 1, "Lunch", at("09:00"), at("10:00")),
            CalendarEvent(3, 1, "Free", at("06:00"), at("15:00"), busy = false)))
        val tasks = listOf(task("one"), task("two"), task("three"))
        val plan = DailyPlanning.build(now, tasks, agenda)
        assertEquals(3, plan.suggestions.size)
        for (suggestion in plan.suggestions) {
            assertTrue(suggestion.end <= suggestion.task.dueAt)
            assertFalse(agenda.events.filter { it.busy }.any { it.start < suggestion.end && suggestion.start < it.end })
        }
        plan.suggestions.zipWithNext().forEach { (a, b) -> assertTrue(a.end <= b.start) }
        assertEquals(at("08:00"), plan.suggestions.first().start)
        assertTrue(plan.explanation.contains("No reminders or calendar entries have changed"))
    }

    @Test fun `owner duration and priority affect proposals without changing task deadline`() {
        val high = task("high")
        val normal = task("normal")
        val plan = DailyPlanning.build(now, listOf(normal, high), CalendarAgenda("AVAILABLE"),
            mapOf(high.id to PlanningPreference(45, 2)))
        assertEquals(high.id, plan.suggestions.first().task.id)
        assertEquals(45 * 60_000L, plan.suggestions.first().end - plan.suggestions.first().start)
        assertEquals(high.dueAt, plan.suggestions.first().task.dueAt)
        assertTrue(plan.suggestions.first().reason.contains("high priority"))
    }

    @Test fun `missing truncated and all-day busy calendar do not claim free time`() {
        assertTrue(DailyPlanning.build(now, listOf(task("one")), CalendarAgenda("READ_PERMISSION_MISSING")).suggestions.isEmpty())
        assertTrue(DailyPlanning.build(now, listOf(task("one")), CalendarAgenda("AVAILABLE", truncated = true)).suggestions.isEmpty())
        val allDay = CalendarAgenda("AVAILABLE", listOf(CalendarEvent(1, 1, "Busy all day",
            Instant.parse("2026-12-07T00:00:00Z").toEpochMilli(), Instant.parse("2026-12-08T00:00:00Z").toEpochMilli(), allDay = true)))
        assertTrue(DailyPlanning.build(now, listOf(task("one")), allDay).suggestions.isEmpty())
    }

    @Test fun `review other-party conditional and overdue tasks remain outside automatic planning`() {
        val tasks = listOf(task("review").copy(state = "REVIEW"), task("other").copy(party = "OTHER"),
            task("conditional").copy(condition = "NO_REPLY:asha"), task("late", due = now - 1))
        assertTrue(DailyPlanning.build(now, tasks, CalendarAgenda("AVAILABLE")).suggestions.isEmpty())
    }

    @Test fun `stale tasks and newly occupied slots require a fresh review`() {
        val task = task("one")
        val suggestion = DailyPlanning.build(now, listOf(task), CalendarAgenda("AVAILABLE")).suggestions.single()
        assertTrue(runCatching { DailyPlanning.validate(suggestion, task.copy(updatedAt = 3), CalendarAgenda("AVAILABLE"), now) }.isFailure)
        assertTrue(runCatching { DailyPlanning.validate(suggestion, task, CalendarAgenda("AVAILABLE",
            listOf(CalendarEvent(1, 1, "New appointment", suggestion.start, suggestion.end))), now) }.isFailure)
        DailyPlanning.validate(suggestion, task, CalendarAgenda("AVAILABLE"), now)
    }

    @Test fun `per-suggestion feedback persists without changing alarm policy or exposing task text`() {
        val context = RuntimeEnvironment.getApplication()
        val task = task("one").copy(title = "Private task title")
        val suggestion = DailyPlanning.build(now, listOf(task), CalendarAgenda("AVAILABLE")).suggestions.single()
        val alarms = context.getSharedPreferences("capture", 0)
        alarms.edit().putBoolean("quiet_hours", true).putInt("overdue_minutes", 10).commit()
        DailyPlanning.feedback(context, suggestion, "NOT_USEFUL", now)
        assertEquals("NOT_USEFUL", DailyPlanning.feedbackStatus(context, suggestion.id))
        assertFalse(context.getSharedPreferences("daily-planning", 0).all.values.joinToString().contains("Private task title"))
        assertEquals(10, alarms.getInt("overdue_minutes", 0))
        assertTrue(alarms.getBoolean("quiet_hours", false))
        assertTrue(DailyPlanning.build(now, listOf(task), CalendarAgenda("AVAILABLE"), suppressed = setOf(suggestion.id)).suggestions.isEmpty())
    }
}
