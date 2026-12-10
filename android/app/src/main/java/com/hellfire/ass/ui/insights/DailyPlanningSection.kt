package com.hellfire.ass.ui.insights

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.hellfire.ass.R
import com.hellfire.ass.calendar.TaskCalendarControls
import com.hellfire.ass.insights.DailyPlan
import com.hellfire.ass.insights.DailyPlanning
import com.hellfire.ass.insights.PlanningPreference
import com.hellfire.ass.insights.PlanningSuggestion
import com.hellfire.ass.ui.Fmt
import com.hellfire.ass.ui.LocalEnv
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.money.ChipPicker
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A few read-only suggestions; calendar writes still use the existing editable, explicitly approved flow. */
@Composable
fun DailyPlanningSection() {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var plan by remember { mutableStateOf<DailyPlan?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<PlanningSuggestion?>(null) }
    var editing by remember { mutableStateOf<PlanningSuggestion?>(null) }
    var busy by remember { mutableStateOf(false) }
    val failure = stringResource(R.string.planning_failed)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    LaunchedEffect(refresh) {
        plan = try { withContext(Dispatchers.IO) { DailyPlanning.load(app) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = failure; null }
    }
    SectionCard(stringResource(R.string.planning_title)) {
        Note(stringResource(R.string.planning_scope))
        message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Hf.colors.onSurface) }
        val current = plan
        if (current == null) Note(stringResource(R.string.planning_reading))
        else if (current.suggestions.isEmpty()) Note(stringResource(if (current.explanation.startsWith("Calendar availability"))
            R.string.planning_calendar_incomplete else R.string.planning_none))
        current?.suggestions?.forEach { suggestion ->
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(suggestion.task.title, style = Hf.type.rowTitle, color = Hf.colors.onSurface)
                Note(stringResource(R.string.ui_eat, Fmt.dayTime(suggestion.start), Fmt.time(suggestion.end)))
                Note(stringResource(R.string.planning_reason, suggestion.durationMinutes, Fmt.dayTime(suggestion.task.dueAt)))
                PrimaryButton(stringResource(R.string.planning_review_slot), {
                    busy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                DailyPlanning.validate(suggestion, app.database.tasks().task(suggestion.task.id),
                                    app.calendar.agenda(suggestion.start, suggestion.end), System.currentTimeMillis())
                            }
                            selected = suggestion
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { message = failure; refresh++ }
                        finally { busy = false }
                    }
                }, enabled = !busy)
                SecondaryButton(stringResource(R.string.planning_edit_estimate), { editing = suggestion }, enabled = !busy)
                QuietButton(stringResource(R.string.planning_later), { DailyPlanning.feedback(app, suggestion, "DISMISSED"); refresh++ }, enabled = !busy)
                QuietButton(stringResource(R.string.planning_not_useful), { DailyPlanning.feedback(app, suggestion, "NOT_USEFUL"); refresh++ }, enabled = !busy)
            }
        }
        if ((current?.unplaced ?: 0) > 0) Note(stringResource(R.string.planning_remaining, current!!.unplaced))
        QuietButton(stringResource(R.string.planning_refresh), { refresh++ }, enabled = !busy)
    }
    selected?.let { suggestion -> HfBottomSheet({ selected = null }) {
        Text(stringResource(R.string.planning_review_slot), style = Hf.type.cardTitle, color = Hf.colors.onSurface)
        Note(stringResource(R.string.planning_calendar_approval))
        TaskCalendarControls(suggestion.task, suggestion.start, suggestion.end) { result ->
            if (result == "APPLIED") {
                DailyPlanning.feedback(app, suggestion, "ACCEPTED")
                selected = null; refresh++
            }
        }
    } }
    editing?.let { suggestion ->
        var duration by remember(suggestion.id) { mutableStateOf(suggestion.durationMinutes.toString()) }
        var priority by remember(suggestion.id) { mutableStateOf(suggestion.priority.toString()) }
        var invalid by remember(suggestion.id) { mutableStateOf(false) }
        HfBottomSheet({ editing = null }) {
            Text(suggestion.task.title, style = Hf.type.cardTitle, color = Hf.colors.onSurface)
            HfTextField(duration, { duration = it.filter(Char::isDigit) }, stringResource(R.string.planning_duration), number = true)
            ChipPicker(listOf("0", "1", "2"), priority, { value -> stringResource(when (value) {
                "0" -> R.string.planning_low; "2" -> R.string.planning_high; else -> R.string.planning_normal
            }) }) { priority = it }
            if (invalid) Note(stringResource(R.string.planning_duration_error))
            PrimaryButton(stringResource(R.string.planning_save_preference), {
                val minutes = duration.toIntOrNull()
                if (minutes == null || minutes !in 15..240) invalid = true
                else {
                    DailyPlanning.savePreference(app, suggestion.task.id, PlanningPreference(minutes, priority.toInt()))
                    editing = null; refresh++
                }
            })
        }
    }
}
