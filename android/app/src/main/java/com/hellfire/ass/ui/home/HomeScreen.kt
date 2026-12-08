package com.hellfire.ass.ui.home

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import com.hellfire.ass.ui.theme.HfIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.util.Locale
import com.hellfire.ass.insights.Brief
import com.hellfire.ass.insights.Briefs
import com.hellfire.ass.library.ContentKind
import com.hellfire.ass.library.LibraryRoutes
import com.hellfire.ass.tasks.TaskTime

@Composable
fun HomeScreen() {
    val env = LocalEnv.current
    val nav = LocalNav.current
    val app = env.app
    val skillCount by remember { app.database.skills().pendingCount() }.collectAsStateWithLifecycle(0)
    val questionCount by remember { app.database.clarifications().count() }.collectAsStateWithLifecycle(0)
    val db = app.database
    val candidates by remember { db.finances().candidates() }.collectAsStateWithLifecycle(emptyList())
    val drafts by remember { db.communications().drafts() }.collectAsStateWithLifecycle(emptyList())
    val tasks by remember { db.tasks().tasks() }.collectAsStateWithLifecycle(emptyList())
    val reviews by remember { db.tasks().reviews() }.collectAsStateWithLifecycle(emptyList())
    val today = remember { Fmt.today() }
    val start = Fmt.startOf(today); val end = Fmt.startOf(today.plusDays(1))
    val todayEntries by remember(start) { db.finances().periodFlow(start, end) }.collectAsStateWithLifecycle(emptyList())
    var spent by remember { mutableStateOf<Long?>(null) }
    var received by remember { mutableStateOf<Long?>(null) }
    var cloudOn by remember { mutableStateOf(false) }
    var tools by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(todayEntries) {
        runCatching { withContext(Dispatchers.IO) { app.finances.summary(start, end) } }.getOrNull()?.let { spent = it.expenses; received = it.income }
    }
    LaunchedEffect(Unit) { cloudOn = runCatching { withContext(Dispatchers.IO) { app.ai.store.read().cloudEnabled } }.getOrDefault(false) }
    var brief by remember { mutableStateOf<Brief?>(null) }
    LaunchedEffect(Unit) { brief = com.hellfire.ass.ui.insights.io { Briefs.load(app) } }
    val now = remember { java.time.ZonedDateTime.now(TaskTime.zone) }
    val greeting = stringResource(when (now.hour) { in 5..11 -> R.string.ui_good_morning; in 12..16 -> R.string.ui_good_afternoon; else -> R.string.ui_good_evening })

    ScrollPage(gap = 18.dp) {
        ScreenHeader(greeting, overline = DateTimeFormatter.ofPattern("EEEE, d MMMM", UiLanguage.locale).format(now)) {
            IconCircleButton(HfIcons.Reports, stringResource(R.string.ui_reports), { nav.push(Screen.Reports) })
            IconCircleButton(HfIcons.Settings, stringResource(R.string.ui_settings), { nav.push(Screen.Settings) })
        }
        AskBar(onAsk = { nav.tab(MainTab.Ask) }, onVoice = { nav.tab(MainTab.Ask, "voice") })
        if (questionCount > 0) Banner(stringResource(R.string.clarify_pending, questionCount), Tone.Info, HfIcons.Info,
            Modifier.clickableRow { nav.push(Screen.Review) })
        Row(Modifier.padding(start = 4.dp).offset(y = (-8).dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(if (cloudOn) HfIcons.Cloud else HfIcons.Lock, null, Modifier.size(14.dp), tint = Hf.colors.muted)
            Text(stringResource(if (cloudOn) R.string.assistant_cloud_on else R.string.assistant_cloud_off),
                style = Hf.type.rowSubtitle, color = Hf.colors.muted)
        }

        ListCard {
            ListRow(stringResource(R.string.ui_needs_attention), subtitle = stringResource(R.string.ui_connections_models_backups_and_recovery), chevron = true, onClick = { nav.push(Screen.Recovery) })
        }
        val gaps = brief?.sections?.firstOrNull { it.title == "Capture" }?.lines.orEmpty()
        if (gaps.isNotEmpty()) Banner(gaps.first().text + (if (gaps.size > 1) stringResource(R.string.assistant_more_gaps, gaps.size - 1) else "") + stringResource(R.string.assistant_tap_fix), Tone.Warning, HfIcons.Info,
            Modifier.clickableRow { nav.push(Screen.Recovery) })
        var away by remember { mutableStateOf<com.hellfire.ass.insights.Digest?>(null) }
        LaunchedEffect(Unit) {
            com.hellfire.ass.insights.AppPresence.awaySince?.let { since ->
                away = com.hellfire.ass.ui.insights.io { com.hellfire.ass.insights.Catchup.load(app, since) }?.takeIf { it.sections.isNotEmpty() }
            }
        }
        away?.let { digest ->
            ListCard(title = stringResource(R.string.ed_away_title)) {
                ListRow(digest.headline)
                digest.sections.flatMap { it.lines }.take(4).forEach { line ->
                    ListDivider()
                    ListRow(line.text, subtitle = line.detail, chevron = line.link != null, onClick = line.link?.let { link -> { nav.open(android.net.Uri.parse(link)) } })
                }
                QuietButton(stringResource(R.string.ed_away_dismiss), { com.hellfire.ass.insights.AppPresence.awaySince = null; away = null })
            }
        }
        ListCard {
            ListRow(if (brief?.evening ?: Briefs.isEvening(System.currentTimeMillis())) stringResource(R.string.ui_evening_wrap_up) else stringResource(R.string.ui_morning_brief),
                subtitle = brief?.headline ?: stringResource(R.string.assistant_brief_subtitle), icon = HfIcons.Bell, tone = Tone.Primary, chevron = true,
                onClick = { nav.push(Screen.Brief) })
        }


        val pendingDrafts = drafts.filter { it.state == "DRAFT" }
        val proposals = tasks.filter { it.state == "REVIEW" }
        val needs = candidates.size + pendingDrafts.size + proposals.size + reviews.size + skillCount
        if (needs > 0) ListCard(title = stringResource(R.string.ui_needs_you), count = needs) {
            ListRow(stringResource(R.string.ui_review_next), subtitle = stringResource(R.string.assistant_review_subtitle), chevron = true, onClick = { nav.push(Screen.Review) })
            ListDivider()
            if (skillCount > 0) ListRow(stringResource(R.string.ui_review_ai_skills) + " ($skillCount)", subtitle = stringResource(R.string.ui_learned_from_your_corrections), chevron = true, onClick = { nav.push(Screen.Skills) })
            var first = true
            @Composable fun divider() { if (!first) ListDivider(); first = false }
            if (candidates.isNotEmpty()) {
                divider()
                ListRow(androidx.compose.ui.res.pluralStringResource(R.plurals.assistant_confirm_payments, candidates.size, candidates.size),
                    subtitle = stringResource(R.string.assistant_review_payment_detail),
                    icon = HfIcons.Money, tone = Tone.Info, chevron = true, onClick = { nav.tab(MainTab.Money, "review") })
            }
            if (pendingDrafts.isNotEmpty()) {
                divider()
                val d = pendingDrafts.first()
                ListRow(if (pendingDrafts.size == 1) stringResource(R.string.assistant_approve_reply_to, d.recipient) else androidx.compose.ui.res.pluralStringResource(R.plurals.assistant_approve_replies, pendingDrafts.size, pendingDrafts.size),
                    subtitle = stringResource(R.string.assistant_draft_ready, Fmt.channel(d.channel)), icon = HfIcons.Chat, tone = Tone.Success, chevron = true,
                    onClick = { nav.tab(MainTab.Inbox, "draft:${d.id}") })
            }
            if (proposals.isNotEmpty()) {
                divider()
                ListRow(androidx.compose.ui.res.pluralStringResource(R.plurals.assistant_check_tasks, proposals.size, proposals.size),
                    subtitle = stringResource(R.string.assistant_task_not_scheduled), icon = HfIcons.Task, tone = Tone.Primary, chevron = true,
                    onClick = { nav.tab(MainTab.Tasks) })
            }
            if (reviews.isNotEmpty()) {
                divider()
                ListRow(stringResource(R.string.ui_finish_the_nightly_review), subtitle = reviews.joinToString { it.day } + stringResource(R.string.assistant_review_not_finished),
                    icon = HfIcons.Alarm, tone = Tone.Warning, chevron = true, onClick = { nav.tab(MainTab.Money, "review") })
            }
            Spacer(Modifier.height(6.dp))
        }

        TwoColumnGrid(listOf(
            { m -> SummaryTile(stringResource(R.string.ui_spent_today), spent?.let(Fmt::amount) ?: "—",
                "TZS · " + todayEntries.count { it.kind == "EXPENSE" && it.reversesId == null }.let { androidx.compose.ui.res.pluralStringResource(R.plurals.assistant_payments, it, it) },
                null, m) { nav.tab(MainTab.Money) } },
            { m -> SummaryTile(stringResource(R.string.ui_received_today), received?.let { if (it > 0) Fmt.signed(it) else "0" } ?: "—",
                "TZS · " + todayEntries.count { it.kind == "INCOME" && it.reversesId == null }.let { androidx.compose.ui.res.pluralStringResource(R.plurals.assistant_transfers, it, it) },
                Hf.colors.success.takeIf { (received ?: 0) > 0 }, m) { nav.tab(MainTab.Money) } },
        ))
        Note(stringResource(R.string.ui_only_payments_you_confirmed_count_here), Modifier.offset(y = (-8).dp))

        val nowMs = System.currentTimeMillis()
        val horizon = Fmt.startOf(today.plusDays(2))
        val upNext = tasks.filter { it.state == "ACTIVE" && it.dueAt < horizon }.sortedBy { it.dueAt }.take(4)
        val nightly = app.getSharedPreferences("capture", 0).getBoolean("nightly_review", true)
        if (upNext.isNotEmpty() || nightly) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionHeader(stringResource(R.string.ui_up_next), action = stringResource(R.string.ui_all_tasks), onAction = { nav.tab(MainTab.Tasks) })
            HfCard {
                upNext.forEachIndexed { i, t ->
                    if (i > 0) ListDivider(72.dp)
                    UpNextRow(if (t.dueAt < start + 86_400_000L && t.dueAt >= start) Fmt.time(t.dueAt) else Fmt.day(t.dueAt), t.title,
                        when { t.dueAt < nowMs -> stringResource(R.string.ui_overdue); else -> stringResource(R.string.ui_reminder) }, t.dueAt < nowMs, highlight = i == 0) { nav.push(Screen.Task, t.id) }
                }
                if (nightly) {
                    if (upNext.isNotEmpty()) ListDivider(72.dp)
                    UpNextRow("%02d:00".format(com.hellfire.ass.tasks.TaskScheduler.reviewHour(app)), stringResource(R.string.ui_nightly_cash_review), stringResource(R.string.ui_daily), false, highlight = upNext.isEmpty()) { nav.push(Screen.Reminders) }
                }
            }
        }
        com.hellfire.ass.ui.insights.DailyPlanningSection()
        ListCard {
            ListRow(stringResource(R.string.assistant_more_tools), modifier = Modifier.testTag("home-tools-button"),
                subtitle = stringResource(R.string.assistant_more_tools_detail), chevron = true, onClick = { tools = true })
        }
    }
    if (tools) HfBottomSheet({ tools = false }) {
        Text(stringResource(R.string.assistant_more_tools), modifier = Modifier.testTag("home-tools-heading").semantics { heading() },
            style = Hf.type.cardTitle, color = Hf.colors.onSurface)
        GroupLabel(stringResource(R.string.assistant_tools_media))
        ListCard {
            ListRow(stringResource(R.string.ui_intel_search), chevron = true, onClick = { tools = false; nav.push(LibraryRoutes.search()) })
            ListRow(stringResource(R.string.ui_library), chevron = true, onClick = { tools = false; nav.push(LibraryRoutes.library()) })
            ListRow(stringResource(R.string.ui_pictures), chevron = true, onClick = { tools = false; nav.push(LibraryRoutes.library(ContentKind.IMAGE)) })
            ListRow(stringResource(R.string.ui_videos), chevron = true, onClick = { tools = false; nav.push(LibraryRoutes.library(ContentKind.VIDEO)) })
            ListRow(stringResource(R.string.ui_audio), chevron = true, onClick = { tools = false; nav.push(LibraryRoutes.library(ContentKind.AUDIO)) })
            ListRow(stringResource(R.string.ui_collections), chevron = true, onClick = { tools = false; nav.push(LibraryRoutes.library()); nav.action = "collections" })
            ListRow(stringResource(R.string.ui_record), chevron = true, onClick = { tools = false; nav.push(Screen.Recordings) })
        }
        GroupLabel(stringResource(R.string.assistant_tools_organize))
        ListCard {
            ListRow(stringResource(R.string.ui_review), chevron = true, onClick = { tools = false; nav.push(Screen.Review) })
            ListRow(stringResource(R.string.ui_templates), chevron = true, onClick = { tools = false; nav.push(Screen.Templates) })
            ListRow(stringResource(R.string.ui_waiting_on), chevron = true, onClick = { tools = false; nav.push(Screen.Waiting) })
            ListRow(stringResource(R.string.ui_people), chevron = true, onClick = { tools = false; nav.push(Screen.People) })
            ListRow(stringResource(R.string.ui_debts), chevron = true, onClick = { tools = false; nav.push(Screen.Debts) })
            ListRow(stringResource(R.string.ui_bills), chevron = true, onClick = { tools = false; nav.push(Screen.Bills) })
        }
        ListCard { ListRow(stringResource(R.string.assistant_news), chevron = true, onClick = { tools = false; nav.push(Screen.News) }) }
    }
}

@Composable
private fun AskBar(onAsk: () -> Unit, onVoice: () -> Unit) {
    val c = Hf.colors
    val voiceLabel = stringResource(R.string.assistant_ask_by_voice)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(CircleShape).background(c.surface).border(1.dp, c.outline, CircleShape)
            .clickable(role = Role.Button, onClick = onAsk).padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(HfIcons.Spark, null, Modifier.size(22.dp), tint = c.primary)
        Text(stringResource(R.string.assistant_ask_hint), Modifier.weight(1f), style = Hf.type.body.copy(fontSize = 15.sp), color = c.muted, maxLines = 2)
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(c.primaryContainer).clickable(role = Role.Button, onClick = onVoice)
                .semantics { contentDescription = voiceLabel },
            contentAlignment = Alignment.Center,
        ) { Icon(HfIcons.Mic, null, Modifier.size(18.dp), tint = c.primary) }
    }
}

@Composable
private fun SummaryTile(label: String, value: String, detail: String, valueColor: androidx.compose.ui.graphics.Color?, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier.clip(shape).background(Hf.colors.surface).border(1.dp, Hf.colors.outline, shape).clickableRow(onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, style = Hf.type.rowSubtitle.copy(fontWeight = FontWeight.Medium), color = Hf.colors.muted)
        Text(value, style = Hf.type.figure, color = valueColor ?: Hf.colors.onSurface, maxLines = 1)
        Text(detail, style = Hf.type.caption.copy(fontSize = 12.sp, fontWeight = FontWeight.Normal), color = Hf.colors.muted)
    }
}

@Composable
private fun UpNextRow(time: String, title: String, trailing: String, warn: Boolean, highlight: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickableRow(onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(time, Modifier.width(44.dp), style = Hf.type.figure.copy(fontSize = 13.sp),
            color = if (highlight) Hf.colors.primary else Hf.colors.muted, maxLines = 1)
        Text(title, Modifier.weight(1f), style = Hf.type.body.copy(fontWeight = FontWeight.Medium), color = Hf.colors.onSurface, maxLines = 2)
        Text(trailing, style = Hf.type.caption.copy(fontSize = 12.sp, fontWeight = if (warn) FontWeight.SemiBold else FontWeight.Normal),
            color = if (warn) Hf.colors.warning else Hf.colors.muted)
    }
}
