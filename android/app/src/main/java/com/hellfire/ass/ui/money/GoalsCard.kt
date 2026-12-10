package com.hellfire.ass.ui.money

import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.R
import com.hellfire.ass.finance.GoalProgress
import com.hellfire.ass.finance.SavingsGoal
import com.hellfire.ass.finance.SavingsGoals
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** Savings goals on the Money screen: progress comes from the payments tagged to each goal; goals never move money. */
@Composable
fun GoalsCard() {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    var goals by remember { mutableStateOf<List<GoalProgress>>(emptyList()) }
    var editing by remember { mutableStateOf<SavingsGoal?>(null) }
    var creating by remember { mutableStateOf(false) }
    var archived by remember { mutableStateOf<List<SavingsGoal>>(emptyList()) }
    LaunchedEffect(refresh) {
        goals = withContext(Dispatchers.IO) { runCatching { SavingsGoals.load(app.database.goals()) }.getOrDefault(emptyList()) }
        archived = withContext(Dispatchers.IO) { runCatching { app.database.goals().archived() }.getOrDefault(emptyList()) }
    }
    val now = System.currentTimeMillis()
    val sw = UiLanguage.code == "sw"
    SectionCard(stringResource(R.string.goal_title)) {
        if (goals.isEmpty()) Note(stringResource(R.string.goal_empty))
        goals.forEach { p ->
            Text(SavingsGoals.line(p, now, sw), style = Hf.type.rowSubtitle, color = Hf.colors.onSurface)
            LinearProgressIndicator(progress = { SavingsGoals.percent(p.saved, p.goal.target) / 100f }, Modifier.fillMaxWidth(), color = Hf.colors.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QuietButton(stringResource(R.string.ui_edit), { editing = p.goal })
                QuietButton(stringResource(R.string.goal_archive), { scope.launch { withContext(Dispatchers.IO) { app.finances.archiveGoal(p.goal.id, true) }; refresh++ } })
            }
        }
        if (archived.isNotEmpty()) {
            Note(stringResource(R.string.goal_archived))
            archived.forEach { g ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(g.name, style = Hf.type.rowSubtitle, color = Hf.colors.onSurface, modifier = Modifier.weight(1f))
                    QuietButton(stringResource(R.string.goal_unarchive), { scope.launch { withContext(Dispatchers.IO) { app.finances.archiveGoal(g.id, false) }; refresh++ } })
                }
            }
        }
        SecondaryButton(stringResource(R.string.goal_add), { creating = true })
    }
    if (creating || editing != null) GoalSheet(editing, { creating = false; editing = null; refresh++ })
}

@Composable
private fun GoalSheet(goal: SavingsGoal?, onDone: () -> Unit) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    val accounts by remember { app.database.finances().accounts() }.collectAsStateWithLifecycle(emptyList())
    var name by remember { mutableStateOf(goal?.name.orEmpty()) }
    var target by remember { mutableStateOf(goal?.target?.toString().orEmpty()) }
    var date by remember { mutableStateOf(goal?.targetDate?.let { Fmt.zoned(it).toLocalDate().toString() }.orEmpty()) }
    var accountId by remember { mutableStateOf(goal?.accountId) }
    var error by remember { mutableStateOf(false) }
    HfBottomSheet(onDone) {
        Text(stringResource(if (goal == null) R.string.goal_add else R.string.ui_edit), style = Hf.type.cardTitle.copy(fontSize = 18.sp), color = Hf.colors.onSurface)
        if (error) Banner(stringResource(R.string.goal_invalid), Tone.Warning)
        HfTextField(name, { name = it }, stringResource(R.string.goal_name))
        HfTextField(target, { target = it.filter(Char::isDigit) }, stringResource(R.string.goal_target), number = true)
        HfTextField(date, { date = it }, stringResource(R.string.goal_date))
        if (accounts.isNotEmpty()) {
            Note(stringResource(R.string.goal_account))
            val labels = accounts.associate { it.id to it.label }
            ChipPicker(accounts.map { it.id }, accountId, { labels[it].orEmpty() }) { accountId = if (accountId == it) null else it }
        }
        PrimaryButton(stringResource(R.string.ui_save), {
            val amount = target.toLongOrNull()
            val day = if (date.isBlank()) null else runCatching { LocalDate.parse(date.trim()) }.getOrNull()
            if (amount == null || (date.isNotBlank() && day == null)) { error = true; return@PrimaryButton }
            scope.launch {
                val saved = withContext(Dispatchers.IO) { runCatching {
                    app.finances.saveGoal((goal ?: SavingsGoal(name = "", target = 1)).copy(name = name.trim(), target = amount, targetDate = day?.let(Fmt::startOf), accountId = accountId))
                }.onFailure { Diagnostics.warn(it) }.isSuccess }
                if (saved) onDone() else error = true
            }
        })
    }
}
