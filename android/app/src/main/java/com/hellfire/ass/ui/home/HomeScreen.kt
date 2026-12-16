package com.hellfire.ass.ui.home

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
    val db = app.database
    val skillCount by remember { db.skills().pendingCount() }.collectAsStateWithLifecycle(0)
    val questionCount by remember { db.clarifications().countOther() }.collectAsStateWithLifecycle(0)
    val candidates by remember { db.finances().candidates() }.collectAsStateWithLifecycle(emptyList())
    val drafts by remember { db.communications().drafts() }.collectAsStateWithLifecycle(emptyList())
    val tasks by remember { db.tasks().tasks() }.collectAsStateWithLifecycle(emptyList())
    val today = remember { Fmt.today() }
    val start = Fmt.startOf(today); val end = Fmt.startOf(today.plusDays(1))
    val todayEntries by remember(start) { db.finances().periodFlow(start, end) }.collectAsStateWithLifecycle(emptyList())
    var spent by remember { mutableStateOf<Long?>(null) }
    var received by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(todayEntries) {
        runCatching { withContext(Dispatchers.IO) { app.finances.summary(start, end) } }.getOrNull()?.let { spent = it.expenses; received = it.income }
    }
    var brief by remember { mutableStateOf<Brief?>(null) }
    LaunchedEffect(Unit) { brief = com.hellfire.ass.ui.insights.io { Briefs.load(app) } }
    val now = remember { java.time.ZonedDateTime.now(TaskTime.zone) }
    val greeting = stringResource(when (now.hour) { in 5..11 -> R.string.ui_good_morning; in 12..16 -> R.string.ui_good_afternoon; else -> R.string.ui_good_evening })
    val waiting = candidates.size + questionCount + drafts.count { it.state == "DRAFT" } + tasks.count { it.state == "REVIEW" } + skillCount

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = ScreenPadding, end = ScreenPadding, top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ScreenHeader(greeting, overline = DateTimeFormatter.ofPattern("EEEE, d MMMM", UiLanguage.locale).format(now))
            val gaps = brief?.sections?.firstOrNull { it.title == "Capture" }?.lines.orEmpty()
            if (gaps.isNotEmpty()) Banner(gaps.first().text + (if (gaps.size > 1) stringResource(R.string.assistant_more_gaps, gaps.size - 1) else "") + stringResource(R.string.assistant_tap_fix), Tone.Warning, HfIcons.Info,
                Modifier.clickableRow { nav.push(Screen.Recovery) })
            TwoColumnGrid(listOf(
                { m -> SummaryTile(stringResource(R.string.ui_spent_today), spent?.let(Fmt::amount) ?: "—",
                    "TZS · " + todayEntries.count { it.kind == "EXPENSE" && it.reversesId == null }.let { androidx.compose.ui.res.pluralStringResource(R.plurals.assistant_payments, it, it) },
                    null, m) { nav.tab(MainTab.Money) } },
                { m -> SummaryTile(stringResource(R.string.ui_received_today), received?.let { if (it > 0) Fmt.signed(it) else "0" } ?: "—",
                    "TZS · " + todayEntries.count { it.kind == "INCOME" && it.reversesId == null }.let { androidx.compose.ui.res.pluralStringResource(R.plurals.assistant_transfers, it, it) },
                    Hf.colors.success.takeIf { (received ?: 0) > 0 }, m) { nav.tab(MainTab.Money) } },
            ))
            val nowMs = System.currentTimeMillis()
            val upNext = tasks.filter { it.state == "ACTIVE" && it.dueAt < Fmt.startOf(today.plusDays(2)) }.sortedBy { it.dueAt }.take(2)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(stringResource(R.string.ui_up_next), action = stringResource(R.string.ui_all_tasks), onAction = { nav.push(Screen.Tasks) })
                HfCard {
                    if (upNext.isEmpty()) ListRow(stringResource(R.string.oh_nothing_next), chevron = true, onClick = { nav.push(Screen.Tasks) })
                    upNext.forEachIndexed { i, t ->
                        if (i > 0) ListDivider(72.dp)
                        UpNextRow(if (t.dueAt in start until end) Fmt.time(t.dueAt) else Fmt.day(t.dueAt), t.title,
                            stringResource(if (t.dueAt < nowMs) R.string.ui_overdue else R.string.ui_reminder), t.dueAt < nowMs, highlight = i == 0) { nav.push(Screen.Task, t.id) }
                    }
                }
            }
        }
        TodayDock(waiting, onReview = { nav.push(Screen.Review) }, onCash = { nav.tab(MainTab.Money, "cash") },
            onTask = { nav.push(Screen.Tasks); nav.action = "new" }, onBrief = { nav.push(Screen.Brief) })
    }
}

/** The four daily actions, kept in the bottom third of the screen for one thumb. */
@Composable
private fun TodayDock(waiting: Int, onReview: () -> Unit, onCash: () -> Unit, onTask: () -> Unit, onBrief: () -> Unit) {
    val c = Hf.colors
    Column(Modifier.fillMaxWidth().padding(start = ScreenPadding, end = ScreenPadding, top = 4.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(20.dp)).background(c.primary).clickable(role = Role.Button, onClick = onReview)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.ui_review), style = Hf.type.cardTitle, color = c.onPrimary)
                Text(stringResource(R.string.oh_review_detail), style = Hf.type.rowSubtitle, color = c.onPrimary, maxLines = 2)
            }
            if (waiting > 0) Text(Fmt.amount(waiting.toLong()), style = Hf.type.figure, color = c.onPrimary, maxLines = 1)
            Icon(HfIcons.ChevronRight, null, Modifier.size(20.dp), tint = c.onPrimary)
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DockTile(HfIcons.Plus, stringResource(R.string.ui_add_cash), onCash, Modifier.weight(1f))
            DockTile(HfIcons.Task, stringResource(R.string.oh_new_task), onTask, Modifier.weight(1f))
            DockTile(HfIcons.Bell, stringResource(R.string.oh_brief), onBrief, Modifier.weight(1f))
        }
    }
}

@Composable
private fun DockTile(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.fillMaxHeight().heightIn(min = 64.dp).clip(shape).background(Hf.colors.surface).border(1.dp, Hf.colors.outline, shape)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 6.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = Hf.colors.primary)
        Text(label, style = Hf.type.label, color = Hf.colors.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2)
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
