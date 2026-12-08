package com.hellfire.ass.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.R
import com.hellfire.ass.assistant.*
import com.hellfire.ass.finance.LedgerEntry
import com.hellfire.ass.finance.Money
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
fun SourcePlanActions(sourceId: String) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    GroupLabel(stringResource(R.string.plan_start))
    FlowRow {
        SupervisedPlans.kinds.forEach { kind ->
            SecondaryButton(stringResource(when (kind) { "FOLLOW_UP" -> R.string.plan_followup; "MEETING" -> R.string.plan_meeting; else -> R.string.plan_receipt }), {
                if (!busy) scope.launch {
                    busy = true
                    try {
                        withContext(Dispatchers.IO) { SupervisedPlans.create(app, kind, listOf(sourceId)) }
                        nav.push(Screen.Review)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { message = e.message }
                    finally { busy = false }
                }
            }, enabled = !busy)
        }
    }
    message?.let { Note(it) }
}

@Composable
fun SupervisedPlanSection() {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val plans by remember { app.database.inbox().activeActions(SupervisedPlans.TYPE) }.collectAsStateWithLifecycle(emptyList())
    var selected by remember { mutableStateOf<String?>(null) }
    if (plans.isNotEmpty()) SectionCard(stringResource(R.string.plan_title)) {
        plans.forEach { plan -> ListRow(plan.label, subtitle = SupervisedPlans.current(plan)?.let(SupervisedPlans::label),
            chevron = true, onClick = { selected = plan.id }) }
    }
    val plan = plans.firstOrNull { it.id == selected }
    if (plan != null) key(plan.id) {
        var evidence by remember { mutableStateOf<List<EvidencePassage>>(emptyList()) }
        var tasks by remember { mutableStateOf<List<AssistantTask>>(emptyList()) }
        var matches by remember { mutableStateOf<List<LedgerEntry>>(emptyList()) }
        var amount by remember { mutableStateOf("") }
        var title by rememberPrivateDraft("plan-title-" + plan.id)
        var due by remember { mutableStateOf("") }
        var note by rememberPrivateDraft("plan-note-" + plan.id)
        var proposal by remember { mutableStateOf<OwnerCommand?>(null) }
        var message by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        val step = SupervisedPlans.current(plan)
        fun run(work: suspend () -> Unit) {
            if (busy) return
            busy = true
            scope.launch {
                try { withContext(Dispatchers.IO) { work() } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { message = e.message ?: "Unable to complete this step. Check the current source." }
                finally { busy = false }
            }
        }
        LaunchedEffect(plan.updatedAt) {
            withContext(Dispatchers.IO) {
                try {
                    SupervisedPlans.reconcile(app, plan.id)
                    evidence = SupervisedPlans.liveSources(app, plan)
                    tasks = evidence.flatMap { app.database.tasks().fromSource(it.sourceId) }.distinctBy { it.id }.filter { it.state in setOf("ACTIVE", "REVIEW") }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { message = e.message }
            }
        }
        HfBottomSheet({ if (!busy) selected = null }) {
            Text(plan.label, style = Hf.type.cardTitle, color = Hf.colors.onSurface)
            Note(stringResource(R.string.plan_boundary))
            Text((SupervisedPlans.completed(plan).size + 1).toString() + "/3 · " + step?.let(SupervisedPlans::label).orEmpty(), color = Hf.colors.onSurface)
            message?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Hf.colors.onSurface) }
            when (step) {
                "EVIDENCE" -> {
                    evidence.forEach { p ->
                        EvidenceCard(p.label, p.text)
                        QuietButton(stringResource(R.string.ui_show_source), { selected = null; nav.push(Screen.Source, p.sourceId) })
                    }
                    PrimaryButton(stringResource(R.string.plan_reviewed), { run { SupervisedPlans.acknowledge(app, plan.id, step) } }, enabled = !busy && evidence.isNotEmpty())
                }
                "COMMITMENTS" -> {
                    if (tasks.isEmpty()) Note(stringResource(R.string.plan_no_tasks))
                    tasks.forEach { t -> QuietButton(t.title, { selected = null; nav.push(Screen.Task, t.id) }) }
                    PrimaryButton(stringResource(R.string.plan_reviewed), { run { SupervisedPlans.acknowledge(app, plan.id, step) } }, enabled = !busy)
                }
                "DRAFT" -> PrimaryButton(stringResource(R.string.plan_prepare_draft), { run {
                    val answer = app.conversations.prepareReply(SupervisedPlans.sources(plan))
                    message = answer.text
                    answer.command?.let { SupervisedPlans.attachProposal(app, plan.id, step, it); proposal = it }
                } }, enabled = !busy)
                "REMINDER" -> {
                    HfTextField(title, { title = it }, stringResource(R.string.clarify_task_title))
                    DateTimeField(due, { due = it })
                    PrimaryButton(stringResource(R.string.plan_prepare_reminder), { run {
                        val command = OwnerCommand.Remind("Follow-up reminder: " + title, title.trim(), TaskTime.parse(due))
                        val answer = app.assistant.propose(command)
                        SupervisedPlans.attachProposal(app, plan.id, step, command)
                        proposal = command; message = answer.text
                    } }, enabled = !busy)
                }
                "NOTES" -> {
                    if (note.isEmpty()) SecondaryButton(stringResource(R.string.plan_collect_notes), { note = evidence.joinToString("\n\n") { it.record() }.take(3500) })
                    HfTextField(note, { note = it }, stringResource(R.string.plan_notes), singleLine = false)
                    PrimaryButton(stringResource(R.string.plan_prepare_notes), { run {
                        val command = OwnerCommand.Remember("Meeting preparation: " + note, "Meeting preparation", note.trim())
                        app.assistant.propose(command)
                        SupervisedPlans.attachProposal(app, plan.id, step, command)
                        proposal = command
                    } }, enabled = !busy)
                }
                "MATCH" -> {
                    Note(stringResource(R.string.plan_match_caution))
                    HfTextField(amount, { amount = it }, stringResource(R.string.ui_amount_tzs), number = true)
                    PrimaryButton(stringResource(R.string.plan_find_payment), { run {
                        val value = Money.tzs(amount)
                        val at = app.database.events().find(SupervisedPlans.sources(plan).first())!!.occurredAt
                        matches = app.database.finances().period((at - 86_400_000L).coerceAtLeast(0), at + 86_400_000L).filter {
                            it.reversesId == null && it.kind in setOf("EXPENSE", "INCOME") && Math.absExact(it.amount) == value && !app.database.finances().reversed(it.id)
                        }
                        if (matches.isEmpty()) message = "No confirmed payment for this amount within one day of the source timestamp. Use Money to check a wider period."
                    } }, enabled = !busy)
                    matches.forEach { entry ->
                        SecondaryButton(Fmt.dayTime(entry.occurredAt) + " · " + entry.description, { run { SupervisedPlans.choosePayment(app, plan.id, entry.id) } }, enabled = !busy)
                    }
                }
                "CORRECTION" -> {
                    Note(stringResource(R.string.plan_correction_caution))
                    val ledger = SupervisedPlans.progress(plan).optString("ledger")
                    PrimaryButton(stringResource(R.string.plan_review_correction), { selected = null; nav.push(Screen.Transaction, ledger) })
                    SecondaryButton(stringResource(R.string.plan_no_correction), { run { SupervisedPlans.noCorrectionNeeded(app, plan.id) } }, enabled = !busy)
                    SecondaryButton(stringResource(R.string.plan_check_result), { run { SupervisedPlans.reconcile(app, plan.id) } }, enabled = !busy)
                }
            }
            proposal?.let { command ->
                EvidenceCard(stringResource(R.string.plan_proposal), command.summary)
                PrimaryButton(stringResource(R.string.plan_confirm_step), { run {
                    SupervisedPlans.liveSources(app, plan)
                    message = AssistantCommands.execute(app, command)
                    SupervisedPlans.reconcile(app, plan.id)
                    proposal = null
                } }, enabled = !busy)
            }
            QuietButton(stringResource(R.string.plan_cancel), { run { SupervisedPlans.cancel(app, plan.id); selected = null } }, enabled = !busy)
        }
    }
}
