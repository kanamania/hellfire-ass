package com.hellfire.ass.ui.ask

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.hellfire.ass.ai.*
import com.hellfire.ass.assistant.AssistantCommands
import com.hellfire.ass.assistant.AssistantEngine
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.assistant.CommandState
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import com.hellfire.ass.ui.theme.HfIcons
import kotlinx.coroutines.*
import com.hellfire.ass.security.confirmReveal
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.assistant.AskHistory
import com.hellfire.ass.assistant.AskStats
import com.hellfire.ass.assistant.runConfirmedCommand
import com.hellfire.ass.assistant.LocalVoiceInput
import com.hellfire.ass.ui.money.ChipPicker

/** One chat entry. Kept in memory for the app session only; never written to disk. */
sealed interface ChatItem {
    data class Question(val text: String) : ChatItem
    data class Reply(val answer: AssistantEngine.Answer, val via: String) : ChatItem
    data class Proposal(val command: OwnerCommand, val state: String = "OPEN") : ChatItem
    data class Status(val text: String) : ChatItem
    /** Several proposals reviewed and confirmed together; each is an ordinary owner command. */
    data class Batch(val commands: List<OwnerCommand>, val title: Int) : ChatItem
}

/** Selected route: null means "On this phone" (offline evidence answers and commands). */
data class AskRoute(val task: AiTask, val model: ModelRef?)

object AskSession {
    val items = mutableStateListOf<ChatItem>()
    var route by mutableStateOf<AskRoute?>(null)
}

@Composable
fun AskTab() {
    val env = LocalEnv.current
    val nav = LocalNav.current
    val app = env.app
    val scope = rememberCoroutineScope()
    val engine = app.assistant
    var input by remember { mutableStateOf("") }
    var running by remember { mutableStateOf<Job?>(null) }
    var historySheet by remember { mutableStateOf(false) }
    var historyEnabled by remember { mutableStateOf(AskHistory.enabled(app)) }
    var sourceNames by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var picker by remember { mutableStateOf(false) }
    var sources by remember { mutableStateOf<List<String>?>(null) }
    var voiceActive by remember { mutableStateOf(false) }
    var voiceStatus by remember { mutableStateOf("") }
    var voicePartial by remember { mutableStateOf("") }
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val voice = remember(context) { LocalVoiceInput(context,
        onStatus = { voiceStatus = it },
        onPartial = { voicePartial = it },
        onResult = { result ->
            input = result.text
            voicePartial = ""
            voiceStatus = context.getString(if (result.needsReview) R.string.voice_uncertain_transcript else R.string.voice_check_transcript)
        },
        onActiveChanged = { voiceActive = it },
    ) }
    DisposableEffect(voice, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { voice.cancel(); voicePartial = "" } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); voice.close() }
    }
    val list = rememberLazyListState()
    val items = AskSession.items
    LaunchedEffect(Unit) {
        if (items.isEmpty()) withContext(Dispatchers.IO) { runCatching { AskHistory.read(app) }.getOrDefault(emptyList()) }.forEach { (q, a) ->
            items += ChatItem.Question(q); items += ChatItem.Reply(AssistantEngine.Answer(a), context.getString(R.string.assistant_saved_history))
        }
    }
    LaunchedEffect(sources) {
        sourceNames = withContext(Dispatchers.IO) { sources.orEmpty().mapNotNull { id ->
            if (id.startsWith("news:")) app.database.news().event(id.removePrefix("news:"))?.let { id to "News · ${it.headline}" }
            else app.database.events().find(id)?.let { event ->
                val fields = EventText.fields(app, event)
                id to (EventText.sourceLabel(event) + " · " + (fields["title"]?.firstOrNull() ?: fields["sender_hint"]?.firstOrNull() ?: event.packageName) + " · " + Fmt.dayTime(event.occurredAt))
            }
        }.toMap() }
    }
    LaunchedEffect(items.size) { if (items.isNotEmpty()) list.animateScrollToItem(items.size - 1) }

    fun send(text: String) {
        val q = text.trim(); if (q.isEmpty() || running != null) return
        voice.cancel(); voiceStatus = ""; voicePartial = ""
        items += ChatItem.Question(q); input = ""
        if (com.hellfire.ass.insights.MoneyInsights.wantsNewGroup(q.lowercase())) {
            items += ChatItem.Reply(AssistantEngine.Answer(context.getString(R.string.mi_group_opened)), context.getString(R.string.ui_on_this_phone))
            nav.tab(MainTab.Money, "group")
            return
        }
        val route = AskSession.route
        running = scope.launch {
            AskStats.count(app, AskStats.ASKS)
            try {
                if (route == null || route.model?.model == "grounded-local") {
                    val answer = withContext(Dispatchers.IO) { app.conversations.respond(q, "ask") }
                    items += answer.command?.let { ChatItem.Proposal(it) } ?: ChatItem.Reply(answer, context.getString(R.string.ui_on_this_phone))
                    if (answer.batch.isNotEmpty()) items += ChatItem.Batch(answer.batch, if (answer.batch.all { it is OwnerCommand.TaskAction }) R.string.ed_batch_weekly else R.string.ed_batch_dump)
                    rememberLast(app, q, answer.text)
                } else {
                    val started = android.os.SystemClock.elapsedRealtime()
                    val result = withContext(Dispatchers.IO) { app.ai.generate(route.task, q, route.model) }
                    AskStats.latency(app, result.provider.name.lowercase(), android.os.SystemClock.elapsedRealtime() - started)
                    if (result.attempts.isNotEmpty()) AskStats.count(app, AskStats.FALLBACK)
                    items += ChatItem.Reply(AssistantEngine.Answer(result.generation.text +
                        if (result.generation.truncated) "\n\n" + context.getString(R.string.assistant_output_truncated) else ""),
                        context.getString(R.string.assistant_provider_status, result.provider.label, result.generation.model, usd(result.estimatedMicroUsd)) +
                            result.attempts.joinToString("") { "\n${it.ref.provider.label}: ${it.error.message}" })
                    rememberLast(app, q, result.generation.text)
                }
            } catch (e: CancellationException) { items += ChatItem.Status(AiError.CANCELLED.message); throw e }
            catch (e: AiException) { items += ChatItem.Status(e.error.message) }
            catch (caught: Exception) { Diagnostics.warn(caught); items += ChatItem.Status(context.getString(R.string.assistant_request_failed)) }
            finally { running = null }
        }
    }
    fun listen() {
        voicePartial = ""
        voice.start(UiLanguage.locale)
    }
    LaunchedEffect(Unit) { if (nav.consume("voice")) listen() }
    // A request from another assistant (App Functions) only pre-fills the box; the owner sends it and confirms the proposal.
    LaunchedEffect(nav.action) { nav.consumePrefix("draft:")?.let { input = it } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ui_ask), Modifier.weight(1f).semantics { heading() }, style = Hf.type.screenTitle, color = Hf.colors.onSurface)
            QuietButton(stringResource(R.string.ui_history), { historySheet = true })
            Row(
                Modifier.heightIn(min = 48.dp).clip(CircleShape).background(Hf.colors.surface).border(1.dp, Hf.colors.outline, CircleShape)
                    .clickableRow { picker = true }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val r = AskSession.route
                val local = r == null || r.model?.provider == ProviderId.LOCAL
                Icon(if (local) HfIcons.Chip else HfIcons.Cloud, null, Modifier.size(16.dp), tint = if (local) Hf.colors.success else Hf.colors.info)
                Text(if (r?.model?.model == "grounded-local") stringResource(R.string.ui_local_model_saved_sources) else r?.let { it.model?.label() ?: it.task.label } ?: stringResource(R.string.ui_on_this_phone), style = Hf.type.label, color = Hf.colors.onSurface, maxLines = 1)
                Icon(HfIcons.ChevronDown, null, Modifier.size(14.dp), tint = Hf.colors.muted)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = ScreenPadding, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (items.isEmpty()) item {
                HfCard(padding = PaddingValues(16.dp)) {
                    Text(stringResource(R.string.ui_ask_about_your_money_tasks_and_messages), style = Hf.type.cardTitle, color = Hf.colors.onSurface)
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.assistant_ask_intro),
                        style = Hf.type.rowSubtitle.copy(fontSize = 13.sp), color = Hf.colors.muted)
                }
            }
            items(items) { item ->
                when (item) {
                    is ChatItem.Question -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                        Text(item.text, Modifier.fillMaxWidth(0.78f).wrapContentWidth(Alignment.End)
                            .clip(RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp)).background(Hf.colors.inverse).padding(horizontal = 15.dp, vertical = 11.dp),
                            style = Hf.type.body.copy(lineHeight = 20.sp), color = Hf.colors.onInverse)
                    }
                    is ChatItem.Reply -> AnswerCard(item, onSources = { sources = it }, onSeeAll = { when { item.answer.category != null -> nav.push(Screen.ReportCategory, item.answer.category); item.answer.accountId != null -> nav.push(Screen.ReportStatement, item.answer.accountId); else -> nav.push(Screen.ReportMoney, "table") } })
                    is ChatItem.Proposal -> ProposalCard(item, onConfirm = {
                        items[items.indexOf(item)] = item.copy(state = "APPLYING")
                        app.captureScope.launch {
                            val outcome = runConfirmedCommand { AssistantCommands.execute(app, item.command) }
                            withContext(Dispatchers.Main) {
                                val i = items.indexOfFirst { it is ChatItem.Proposal && it.command == item.command }
                                if (i >= 0) items[i] = item.copy(state = outcome.proposalState)
                                items += ChatItem.Reply(AssistantEngine.Answer(if (outcome.state == CommandState.SCHEDULING_PENDING) context.getString(R.string.assistant_scheduling_pending) else outcome.message), context.getString(R.string.ui_on_this_phone))
                            }
                        }
                    }, onEdit = { input = item.command.utterance }, onDiscard = {
                        app.captureScope.launch { AssistantCommands.discard(app, item.command) }
                        items[items.indexOf(item)] = item.copy(state = "DISCARDED")
                        items += ChatItem.Status(context.getString(R.string.assistant_proposal_discarded))
                    })
                    is ChatItem.Batch -> BatchCard(item.commands, stringResource(item.title))
                    is ChatItem.Status -> Text(item.text, Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = Hf.type.rowSubtitle, color = Hf.colors.muted)
                }
            }
            if (running != null) item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ui_working), style = Hf.type.rowSubtitle, color = Hf.colors.muted)
                    QuietButton(stringResource(R.string.ui_cancel), { running?.cancel() })
                }
            }
        }
        if (voiceStatus.isNotEmpty()) Column(Modifier.padding(horizontal = ScreenPadding).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(voiceStatus, style = Hf.type.rowSubtitle, color = Hf.colors.muted)
            if (voicePartial.isNotBlank()) Text(voicePartial, style = Hf.type.body, color = Hf.colors.onSurface)
            if (voiceActive) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietButton(stringResource(R.string.voice_finish), { voice.stop() })
                QuietButton(stringResource(R.string.voice_cancel), {
                    voice.cancel(); voicePartial = ""; voiceStatus = context.getString(R.string.voice_stopped)
                })
            }
        }
        Box(Modifier.fillMaxWidth().background(Hf.colors.background).border(width = 0.dp, color = Hf.colors.background)) {
            Composer(input, { input = it }, { send(input) }, placeholder = stringResource(R.string.assistant_ask_placeholder),
                suggestions = listOf(stringResource(R.string.ui_morning_brief), stringResource(R.string.ui_spent_today),
                    stringResource(R.string.assistant_tasks_tomorrow), stringResource(R.string.assistant_log_cash)),
                onSuggestion = { label -> when (label) {
                    context.getString(R.string.assistant_log_cash) -> input = "log cash "
                    context.getString(R.string.ui_morning_brief) -> send("morning brief")
                    context.getString(R.string.ui_spent_today) -> send("spending today")
                    else -> send("tasks tomorrow")
                } },
                onMic = { if (voiceActive) voice.stop() else listen() }, micActive = voiceActive, enabled = running == null)
        }
    }
    if (historySheet) HfBottomSheet({ historySheet = false }) {
        Text(stringResource(R.string.ui_ask_history), style = Hf.type.cardTitle, color = Hf.colors.onSurface)
        SwitchRow(stringResource(R.string.ui_keep_encrypted_history), historyEnabled, { value -> historyEnabled = value; app.getSharedPreferences("ui", 0).edit().putBoolean(AskHistory.KEY, value).apply() })
        Note(stringResource(R.string.assistant_history_detail))
        SecondaryButton(stringResource(R.string.ui_clear_history_and_conversation), { scope.launch {
            voice.cancel(); voiceStatus = ""; voicePartial = ""
            running?.cancelAndJoin()
            withContext(Dispatchers.IO) { app.secrets.remove(AskHistory.KEY); app.secrets.remove("ask-last") }
            app.assistant.clearContext(); app.conversations.clear()
            items.clear()
            app.requestWidgetRefresh()
            historySheet = false
        } })
    }
    if (picker) RoutePicker { picker = false }
    sources?.let { ids -> HfBottomSheet({ sources = null }) {
        Text(stringResource(R.string.ui_sources), style = Hf.type.cardTitle.copy(fontSize = 18.sp), color = Hf.colors.onSurface)
        Note(stringResource(R.string.ui_the_saved_records_this_answer_used_tap))
        ListCard {
            ids.take(50).forEachIndexed { i, id -> if (i > 0) ListDivider(16.dp)
                ListRow(sourceNames[id] ?: stringResource(R.string.assistant_reading_source), chevron = true, onClick = { sources = null; if (id.startsWith("news:")) nav.push(Screen.NewsStory, id.removePrefix("news:")) else nav.push(Screen.Source, id) }) }
        }
        if (ids.size > 50) Note(stringResource(R.string.assistant_sources_limited, ids.size))
    } }
}

/** The last question and answer feed the Ask widget. Stored encrypted; previews start hidden on the widget. */
private suspend fun rememberLast(app: HellFireApp, question: String, answer: String) = withContext(Dispatchers.IO) {
    runCatching { app.secrets.save("ask-last", org.json.JSONObject().put("q", question.take(200)).put("a", answer.take(400)).put("at", System.currentTimeMillis())) }
    runCatching { AskHistory.append(app, question, answer) }
    app.requestWidgetRefresh()
}

@Composable
private fun AnswerCard(item: ChatItem.Reply, onSources: (List<String>) -> Unit, onSeeAll: () -> Unit) {
    val a = item.answer
    val app = LocalEnv.current.app
    var marked by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // Revealed reference numbers live only in this card's memory; they are not saved with the chat history.
    var revealed by remember { mutableStateOf<String?>(null) }
    var revealNote by remember { mutableStateOf<String?>(null) }
    val activity = androidx.activity.compose.LocalActivity.current as? androidx.activity.ComponentActivity
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    Column(
        Modifier.fillMaxWidth(0.92f).clip(RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)).background(Hf.colors.surface)
            .border(1.dp, Hf.colors.outline, RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)).padding(16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (a.figure != null) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(a.figureLabel.orEmpty(), style = Hf.type.label.copy(fontWeight = FontWeight.Normal), color = Hf.colors.muted)
            Text("TZS " + Fmt.amount(a.figure), style = Hf.type.bigFigure.copy(fontSize = 28.sp), color = Hf.colors.onSurface)
        }
        if (a.breakdown.isNotEmpty()) {
            HorizontalBars(a.breakdown.take(3), Fmt::amount, labelWidth = 76.dp)
            Row(Modifier.clickableRow(onSeeAll), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.assistant_top_categories, minOf(3, a.breakdown.size)), style = Hf.type.label.copy(fontWeight = FontWeight.SemiBold), color = Hf.colors.primary)
                Icon(HfIcons.ChevronRight, null, Modifier.size(14.dp), tint = Hf.colors.primary)
            }
            Text(stringResource(R.string.ui_only_confirmed_payments_are_counted_own), style = Hf.type.rowSubtitle, color = Hf.colors.muted)
        } else Text(revealed ?: a.text, style = Hf.type.body.copy(lineHeight = 21.sp), color = Hf.colors.onSurface)
        if (a.reveal.isNotEmpty() && activity != null) {
            revealNote?.let { Text(it, style = Hf.type.rowSubtitle, color = Hf.colors.muted) }
            if (revealed == null) QuietButton(stringResource(R.string.ref_reveal), {
                com.hellfire.ass.security.AppLock.confirmReveal(activity, activity.getString(R.string.ref_auth_title), activity.getString(R.string.ref_auth_description),
                    onSuccess = { scope.launch { revealed = withContext(kotlinx.coroutines.Dispatchers.IO) { app.references.lines(a.reveal, true, app) }; revealNote = null } },
                    onError = { revealNote = it })
            }) else QuietButton(stringResource(R.string.ref_hide), { revealed = null })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(item.via, Modifier.weight(1f), style = Hf.type.caption.copy(fontWeight = FontWeight.Normal), color = Hf.colors.muted)
            if (!marked) QuietButton(stringResource(R.string.ask_not_useful), { marked = true; AskStats.count(app, AskStats.NOT_USEFUL) })
            if (a.sources.isNotEmpty()) Text(stringResource(R.string.assistant_source_count, a.sources.size), Modifier.heightIn(min = 48.dp).clip(CircleShape).clickableRow { onSources(a.sources) }.padding(horizontal = 8.dp, vertical = 12.dp),
                style = Hf.type.label.copy(fontWeight = FontWeight.SemiBold), color = Hf.colors.primary)
        }
    }
}

@Composable
private fun proposalRows(c: OwnerCommand): Pair<String, List<Pair<String, String>>> = when (c) {
    is OwnerCommand.Remind -> stringResource(R.string.assistant_create_reminder) to listOfNotNull(stringResource(R.string.assistant_what) to c.title, stringResource(R.string.assistant_when) to Fmt.weekdayDayTime(c.dueAt), stringResource(R.string.assistant_alert) to stringResource(R.string.assistant_until_done), c.condition?.let { stringResource(R.string.assistant_condition) to com.hellfire.ass.tasks.TaskConditions.describe(it) })
    is OwnerCommand.Remember -> stringResource(R.string.assistant_save_note) to listOf(stringResource(R.string.assistant_about) to c.subject, stringResource(R.string.assistant_note) to c.text)
    is OwnerCommand.TaskAction -> stringResource(R.string.assistant_update_task) to listOfNotNull(stringResource(R.string.ui_task) to (c.title ?: c.query),
        stringResource(R.string.assistant_change) to when (c.action) { "DONE" -> stringResource(R.string.assistant_mark_done); "SNOOZE" -> stringResource(R.string.assistant_snooze_saved_setting); else -> stringResource(R.string.assistant_move) }, c.dueAt?.let { stringResource(R.string.assistant_new_time) to Fmt.weekdayDayTime(it) })
    is OwnerCommand.Draft -> stringResource(R.string.assistant_save_draft) to listOfNotNull(stringResource(R.string.assistant_channel) to Fmt.channel(c.channel), stringResource(R.string.assistant_to) to c.recipient,
        c.subject.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.ui_subject) to it }, stringResource(R.string.assistant_message_preview) to (c.body.take(300) + if (c.body.length > 300) "…" else ""))
    is OwnerCommand.UseTemplate -> stringResource(R.string.assistant_use_template, c.name ?: c.query) to c.lines.map { it.substringBefore(": ") to it.substringAfter(": ") }
    is OwnerCommand.Cash -> (if (c.kind == "INCOME") stringResource(R.string.assistant_review_income) else stringResource(R.string.assistant_review_cash)) to (c.items.map { it.first to "TZS " + Fmt.amount(it.second) } + (stringResource(R.string.assistant_when) to Fmt.dayTime(c.occurredAt)))
}

@Composable
internal fun ProposalCard(item: ChatItem.Proposal, onConfirm: () -> Unit, onEdit: () -> Unit, onDiscard: () -> Unit) {
    val (title, rows) = proposalRows(item.command)
    Column(
        Modifier.fillMaxWidth(0.92f).clip(RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)).background(Hf.colors.surface)
            .border(1.5.dp, if (item.state == "OPEN") Hf.colors.primary else Hf.colors.outline, RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)).padding(16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconTile(icon = when (item.command) { is OwnerCommand.Remind, is OwnerCommand.TaskAction -> HfIcons.Alarm; is OwnerCommand.Cash -> HfIcons.Money; is OwnerCommand.UseTemplate -> HfIcons.Bolt
                is OwnerCommand.Draft -> HfIcons.Chat; is OwnerCommand.Remember -> HfIcons.Key }, size = 30.dp)
            Text(title, modifier = Modifier.semantics { heading() }, style = Hf.type.cardTitle.copy(fontSize = 15.sp), color = Hf.colors.onSurface)
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Hf.colors.subtle).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEach { (k, v) -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(k, style = Hf.type.body.copy(fontSize = 14.sp), color = Hf.colors.muted)
                Text(v, style = Hf.type.body.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold), color = Hf.colors.onSurface)
            } }
        }
        if (item.command is OwnerCommand.Draft) Note(stringResource(R.string.ui_confirming_saves_a_draft_sending_still))
        when (item.state) {
            "OPEN" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(stringResource(R.string.ui_confirm), onConfirm, Modifier.heightIn(min = 48.dp))
                SecondaryButton(stringResource(R.string.ui_edit), onEdit, Modifier.heightIn(min = 48.dp))
                QuietButton(stringResource(R.string.ui_discard), onDiscard, Modifier.heightIn(min = 48.dp))
            }
            "APPLYING" -> StatusPill(stringResource(R.string.ui_applying), Tone.Neutral)
            "DONE" -> Note(stringResource(when (item.command) {
                is OwnerCommand.Draft -> R.string.assistant_draft_saved
                is OwnerCommand.Cash -> R.string.assistant_saved_for_review
                is OwnerCommand.Remind -> R.string.assistant_reminder_saved
                is OwnerCommand.Remember -> R.string.assistant_note_saved
                is OwnerCommand.TaskAction -> R.string.assistant_task_updated
                is OwnerCommand.UseTemplate -> R.string.assistant_template_applied
            }), color = Hf.colors.success)
            "APPLIED_PENDING" -> Note(stringResource(R.string.assistant_scheduling_pending), color = Hf.colors.warning)
            "FAILED" -> Note(stringResource(R.string.ui_could_not_complete_check_the_result), color = Hf.colors.danger)
            else -> StatusPill(stringResource(R.string.ui_discarded), Tone.Neutral)
        }
    }
}

/** "On this phone" or an AI task route / model. Cloud models still require consent in Settings › Cloud AI. */
@Composable
private fun RoutePicker(onDone: () -> Unit) {
    val app = LocalEnv.current.app
    var state by remember { mutableStateOf<AiState?>(null) }
    LaunchedEffect(Unit) { state = runCatching { withContext(Dispatchers.IO) { app.ai.store.read() } }.getOrNull() }
    var task by remember { mutableStateOf(AskSession.route?.task ?: AiTask.CHAT) }
    HfBottomSheet(onDone) {
        Text(stringResource(R.string.ui_who_answers), style = Hf.type.cardTitle.copy(fontSize = 18.sp), color = Hf.colors.onSurface)
        OptionCard(stringResource(R.string.ui_local_model_saved_sources), stringResource(R.string.assistant_local_evidence_detail), AskSession.route?.model?.model == "grounded-local", { AskSession.route = AskRoute(AiTask.CHAT, ModelRef(ProviderId.LOCAL, "grounded-local")); onDone() })
        OptionCard(stringResource(R.string.ui_on_this_phone), stringResource(R.string.assistant_local_commands_detail), AskSession.route == null, { AskSession.route = null; onDone() })
        val s = state
        if (s != null) {
            GroupLabel(stringResource(R.string.ui_ai_task))
            ChipPicker(AiTask.entries.map { it.name }, task.name, { AiTask.valueOf(it).label }) { task = AiTask.valueOf(it) }
            OptionCard(stringResource(R.string.assistant_saved_route, task.label), s.route(task).joinToString(" → ") { it.label() },
                AskSession.route?.let { it.task == task && it.model == null } == true, { AskSession.route = AskRoute(task, null); onDone() })
            s.modelChoices().forEach { m ->
                OptionCard(m.label(), if (m.provider == ProviderId.LOCAL) stringResource(R.string.assistant_local_model_detail) else if (s.cloudEnabled) stringResource(R.string.assistant_cloud_model_detail) else stringResource(R.string.assistant_cloud_off_settings),
                    AskSession.route?.model == m, { AskSession.route = AskRoute(task, m); onDone() })
            }
            if (!s.cloudEnabled) Note(stringResource(R.string.assistant_cloud_setup_detail))
        }
    }
}

/** A grouped review sheet: every item is shown and ticked, nothing is saved until the owner confirms the ticked ones. */
@Composable
internal fun BatchCard(commands: List<OwnerCommand>, title: String) {
    val app = LocalEnv.current.app
    var chosen by remember { mutableStateOf(commands.map { it.proposalId }.toSet()) }
    var state by remember { mutableStateOf("OPEN") }
    var result by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth(0.92f).clip(RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)).background(Hf.colors.surface)
            .border(1.5.dp, if (state == "OPEN") Hf.colors.primary else Hf.colors.outline, RoundedCornerShape(6.dp, 22.dp, 22.dp, 22.dp)).padding(16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, Modifier.semantics { heading() }, style = Hf.type.cardTitle.copy(fontSize = 15.sp), color = Hf.colors.onSurface)
        commands.forEach { c ->
            val (heading, rows) = proposalRows(c)
            CheckRow(heading + " · " + rows.joinToString(" · ") { it.second }.take(160), c.proposalId in chosen,
                { on -> chosen = if (on) chosen + c.proposalId else chosen - c.proposalId }, Modifier.fillMaxWidth())
        }
        when (state) {
            "OPEN" -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(stringResource(R.string.ed_batch_confirm, chosen.size), {
                    val picked = commands.filter { it.proposalId in chosen }
                    state = "APPLYING"
                    app.captureScope.launch {
                        val outcomes = picked.map { runConfirmedCommand { AssistantCommands.execute(app, it) } }
                        withContext(Dispatchers.Main) {
                            val failed = outcomes.filter { !it.applied }
                            result = app.getString(R.string.ed_batch_saved, outcomes.size - failed.size) +
                                if (failed.isEmpty()) "" else " " + app.getString(R.string.ed_batch_failed, failed.size, failed.first().message)
                            state = "DONE"
                        }
                    }
                }, Modifier.heightIn(min = 48.dp), enabled = chosen.isNotEmpty())
                QuietButton(stringResource(R.string.ed_batch_discard), {
                    app.captureScope.launch { commands.forEach { AssistantCommands.discard(app, it) } }
                    result = app.getString(R.string.ed_batch_discarded); state = "DISCARDED"
                }, Modifier.heightIn(min = 48.dp))
            }
            "APPLYING" -> StatusPill(stringResource(R.string.ui_applying), Tone.Neutral)
            else -> Note(result, color = if (state == "DONE") Hf.colors.success else Hf.colors.muted)
        }
    }
}
