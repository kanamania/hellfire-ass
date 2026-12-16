package com.hellfire.ass.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.R
import com.hellfire.ass.clarification.*
import com.hellfire.ass.finance.FinanceCandidate
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.money.Categories
import com.hellfire.ass.ui.money.ChipPicker
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.*

/** The same questions opened by the notification and evening review; no second inbox. */
@Composable
fun CaptureClarificationSection(skipPayments: Boolean = false) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val observed by remember { app.database.clarifications().observe() }.collectAsStateWithLifecycle(emptyList())
    // Payment questions are answered in the grouped payment review, which saves the same details.
    val questions = if (skipPayments) observed.filter { it.kind != "PAYMENT" } else observed
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(app) { withContext(Dispatchers.IO) { Clarifications.reconcile(app) } }
    if (questions.isNotEmpty()) SectionCard(stringResource(if (skipPayments) R.string.oh_other_questions else R.string.clarify_title)) {
        status?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Hf.colors.onSurface) }
        questions.take(4).forEach { q ->
            val label = stringResource(when (q.kind) { "PAYMENT", "PAYMENT_DETAILS" -> R.string.clarify_payment
                "TASK", "TASK_DETAILS" -> R.string.clarify_task; else -> R.string.clarify_purpose })
            ListRow(label, subtitle = Fmt.dayTime(q.createdAt) + if (q.notBefore > System.currentTimeMillis() && q.updatedAt > q.createdAt) " · " + stringResource(R.string.clarify_later) else "",
                chevron = true, onClick = { selected = q.id })
        }
        if (questions.size > 4) Note(stringResource(R.string.oh_review_waiting, questions.size - 4))
    }
    val q = questions.firstOrNull { it.id == selected }
    if (q != null) key(q.id) {
        var source by remember { mutableStateOf("") }
        var candidate by remember { mutableStateOf<FinanceCandidate?>(null) }
        var task by remember { mutableStateOf<AssistantTask?>(null) }
        val accounts by remember { app.database.finances().accounts() }.collectAsStateWithLifecycle(emptyList())
        var type by rememberSaveable { mutableStateOf(when (q.kind) {
            "PAYMENT", "PAYMENT_DETAILS" -> "PAYMENT"; "TASK", "TASK_DETAILS" -> "TASK"; else -> "MESSAGE"
        }) }
        var account by rememberSaveable { mutableStateOf<String?>(null) }
        var category by rememberSaveable { mutableStateOf<String?>(null) }
        var amount by rememberSaveable { mutableStateOf("") }
        var paymentKind by remember { mutableStateOf<String?>(null) }
        var merchantName by rememberPrivateDraft("clarification-merchant-" + q.id)
        var title by rememberSaveable { mutableStateOf("") }
        var due by rememberSaveable { mutableStateOf("") }
        var party by rememberSaveable { mutableStateOf<String?>(null) }
        var note by rememberPrivateDraft("clarification-" + q.id)
        var rememberChoice by rememberSaveable { mutableStateOf(false) }
        var busy by remember { mutableStateOf(false) }
        var loaded by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var voiceActive by remember { mutableStateOf(false) }
        var voiceStatus by remember { mutableStateOf("") }
        val context = LocalContext.current
        val categoryNames = Categories.associateWith { categoryLabel(it) }
        val voice = remember(q.id, context) { com.hellfire.ass.assistant.LocalVoiceInput(context,
            onStatus = { voiceStatus = it }, onPartial = { voiceStatus = it },
            onResult = { result ->
                val choice = categoryNames.entries.firstOrNull { it.key.equals(result.text.trim(), true) || it.value.equals(result.text.trim(), true) }
                if (type == "PAYMENT" && choice != null) category = choice.key else note = result.text
                voiceStatus = context.getString(R.string.voice_check_transcript)
            }, onActiveChanged = { voiceActive = it }) }
        DisposableEffect(voice) { onDispose { voice.close() } }
        androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { voice.cancel() }
        LaunchedEffect(q.id) {
            withContext(Dispatchers.IO) {
                source = app.database.events().find(q.sourceId)?.let { EventText.raw(app, it) }.orEmpty()
                candidate = if (q.kind == "PAYMENT") app.database.finances().findCandidate(q.targetId) else null
                task = if (q.kind == "TASK") app.database.tasks().task(q.targetId) else null
            }
            account = candidate?.accountId
            category = candidate?.category
            title = task?.title.orEmpty()
            due = task?.dueAt?.let(TaskTime::display).orEmpty()
            party = task?.party?.takeIf { it in setOf("OWNER", "OTHER") }
            loaded = true
        }
        fun act(work: suspend () -> String) {
            if (busy) return
            busy = true
            scope.launch {
                try {
                    status = withContext(Dispatchers.IO) { work() }
                    selected = null
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { error = e.message ?: "Unable to save these details. Try again." }
                finally { busy = false }
            }
        }
        HfBottomSheet({ if (!busy) selected = null }) {
            Text(stringResource(R.string.clarify_title), style = Hf.type.cardTitle, color = Hf.colors.onSurface)
            EvidenceCard(stringResource(R.string.ui_show_source), source.take(2000))
            QuietButton(stringResource(R.string.ui_show_source), { selected = null; nav.push(Screen.Source, q.sourceId) })
            if (q.kind !in setOf("PAYMENT", "TASK")) {
                GroupLabel(stringResource(R.string.clarify_type))
                ChipPicker(listOf("PAYMENT", "TASK", "MESSAGE"), type, { stringResource(when (it) {
                    "PAYMENT" -> R.string.clarify_type_payment; "TASK" -> R.string.clarify_type_task; else -> R.string.clarify_message
                }) }) { type = it }
            }
            when (type) {
                "PAYMENT" -> {
                    ChoiceField(stringResource(R.string.ui_account), accounts.firstOrNull { it.id == account }, accounts, { it.label }, { account = it.id })
                    GroupLabel(stringResource(R.string.ui_category))
                    ChipPicker(Categories, category, { categoryLabel(it) }) { category = it }
                    if (candidate == null) HfTextField(amount, { amount = it }, stringResource(R.string.ui_amount_tzs), number = true)
                    if (candidate == null) ChipPicker(listOf("EXPENSE", "INCOME", "OWN_TRANSFER", "REFUND"), paymentKind, { Fmt.kind(it) }) { paymentKind = it }
                    if (candidate?.merchant != null) HfTextField(merchantName, { merchantName = it }, stringResource(R.string.clarify_merchant))
                    if (accounts.isEmpty()) Note(stringResource(R.string.clarify_no_account))
                    if (candidate != null) CheckRow(stringResource(R.string.clarify_remember), rememberChoice, { rememberChoice = it })
                }
                "TASK" -> {
                    HfTextField(title, { title = it }, stringResource(R.string.clarify_task_title))
                    DateTimeField(due, { due = it })
                    GroupLabel(stringResource(R.string.clarify_party))
                    ChipPicker(listOf("OWNER", "OTHER"), party, { stringResource(if (it == "OWNER") R.string.clarify_owner else R.string.clarify_other) }) { party = it }
                }
            }
            HfTextField(note, { note = it }, stringResource(R.string.clarify_note), singleLine = false)
            SecondaryButton(stringResource(if (voiceActive) R.string.voice_finish else R.string.clarify_voice), {
                if (voiceActive) voice.stop() else voice.start(UiLanguage.locale)
            }, enabled = !busy)
            if (voiceActive) QuietButton(stringResource(R.string.voice_cancel), { voice.cancel() })
            if (voiceStatus.isNotEmpty()) Text(voiceStatus, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Hf.colors.onSurface)
            Note(stringResource(R.string.clarify_boundary))
            error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Hf.colors.danger) }
            val savedLabel = stringResource(R.string.clarify_saved)
            PrimaryButton(stringResource(R.string.clarify_save), {
                act {
                    Clarifications.answer(app, q.id, type, account, category, amount, title, due, party.orEmpty(), rememberChoice, note,
                        merchantName, candidate?.kind ?: paymentKind.orEmpty())
                    savedLabel
                }
            }, enabled = loaded && !busy)
            val laterLabel = stringResource(R.string.clarify_later)
            SecondaryButton(laterLabel, { act { Clarifications.defer(app, q.id); laterLabel } }, enabled = !busy)
            val dismissed = stringResource(R.string.clarify_dismiss)
            QuietButton(dismissed, { act { Clarifications.dismiss(app, q.id); dismissed } })
        }
    }
}
