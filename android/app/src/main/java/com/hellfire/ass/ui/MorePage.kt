package com.hellfire.ass.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.R
import com.hellfire.ass.library.LibraryRoutes
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.drawer.DrawerController
import com.hellfire.ass.ui.theme.Hf
import com.hellfire.ass.ui.theme.HfIcons

/** Everything that is not a daily action, two tiles per row. */
@Composable
fun MorePage() {
    val nav = LocalNav.current
    val app = LocalEnv.current.app
    val tasks by remember { app.database.tasks().tasks() }.collectAsStateWithLifecycle(emptyList())
    val endToday = Fmt.startOf(Fmt.today().plusDays(1))
    val dueToday = tasks.count { it.state == "ACTIVE" && it.dueAt < endToday }
    ScrollPage(gap = 12.dp) {
        ScreenHeader(stringResource(R.string.oh_more))
        GroupLabel(stringResource(R.string.oh_more_everyday))
        TwoColumnGrid(listOf(
            { m -> MoreTile(HfIcons.Task, stringResource(R.string.ui_tasks), stringResource(R.string.oh_due_today, dueToday), m) { nav.push(Screen.Tasks) } },
            { m -> MoreTile(HfIcons.Bolt, stringResource(R.string.ui_bills), null, m) { nav.push(Screen.Bills) } },
            { m -> MoreTile(HfIcons.Bank, stringResource(R.string.ui_debts), null, m) { nav.push(Screen.Debts) } },
            { m -> MoreTile(HfIcons.Chat, stringResource(R.string.ui_people), null, m) { nav.push(Screen.People) } },
            { m -> MoreTile(HfIcons.Alarm, stringResource(R.string.ui_waiting_on), null, m) { nav.push(Screen.Waiting) } },
            { m -> MoreTile(HfIcons.Plus, stringResource(R.string.ui_templates), null, m) { nav.push(Screen.Templates) } },
        ), gap = 10.dp)
        GroupLabel(stringResource(R.string.oh_more_files))
        TwoColumnGrid(listOf(
            { m -> MoreTile(HfIcons.Inbox, stringResource(R.string.ui_library), null, m) { nav.push(LibraryRoutes.library()) } },
            { m -> MoreTile(HfIcons.Mic, stringResource(R.string.ui_recordings), null, m) { nav.push(Screen.Recordings) } },
            { m -> MoreTile(HfIcons.Bell, stringResource(R.string.assistant_news), null, m) { nav.push(Screen.News) } },
            { m -> MoreTile(HfIcons.Spark, stringResource(R.string.oh_ai_panel), null, m) { DrawerController.expanded = true } },
        ), gap = 10.dp)
        GroupLabel(stringResource(R.string.oh_more_setup))
        TwoColumnGrid(listOf(
            { m -> MoreTile(HfIcons.Reports, stringResource(R.string.ui_reports), null, m) { nav.push(Screen.Reports) } },
            { m -> MoreTile(HfIcons.Search, stringResource(R.string.ui_intel_search), null, m) { nav.push(LibraryRoutes.search()) } },
            { m -> MoreTile(HfIcons.Info, stringResource(R.string.ui_needs_attention), null, m) { nav.push(Screen.Recovery) } },
            { m -> MoreTile(HfIcons.Settings, stringResource(R.string.ui_settings), null, m) { nav.push(Screen.Settings) } },
        ), gap = 10.dp)
    }
}

@Composable
private fun MoreTile(icon: ImageVector, title: String, detail: String?, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier.heightIn(min = 64.dp).clip(shape).background(Hf.colors.surface).border(1.dp, Hf.colors.outline, shape)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = Hf.colors.primary)
        Column(Modifier.weight(1f)) {
            Text(title, style = Hf.type.rowTitle, color = Hf.colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = Hf.type.rowSubtitle, color = Hf.colors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
