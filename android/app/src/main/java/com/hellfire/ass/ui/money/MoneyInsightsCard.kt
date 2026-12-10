package com.hellfire.ass.ui.money

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.sp
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R
import com.hellfire.ass.insights.MoneyData
import com.hellfire.ass.insights.MoneyInsights
import com.hellfire.ass.insights.Recurring
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.YearMonth

/** Quiet money checks: payday envelope, fees, unusual or doubled payments, estimated bill cycles, groups. Shows nothing when there is nothing to say. */
@Composable
fun MoneyInsightsCard() {
    val app = LocalEnv.current.app
    var refresh by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<MoneyData?>(null) }
    LaunchedEffect(refresh) { data = withContext(Dispatchers.IO) { runCatching { MoneyInsights.load(app) }.getOrNull() } }
    val nav = LocalNav.current
    var creating by remember { mutableStateOf(nav.consume("group")) }
    val d = data ?: return
    val now = System.currentTimeMillis()
    val sw = UiLanguage.code == "sw"
    val flags = MoneyInsights.flags(d.entries, now, d.dismissed)
    val envelope = MoneyInsights.envelope(now, d, Recurring.detect(d.entries, now, "INCOME"))
    val month = YearMonth.now(com.hellfire.ass.tasks.TaskTime.zone)
    val fees = MoneyInsights.feeReport(d.entries, d.accounts, Fmt.startOf(month.atDay(1)), Fmt.startOf(month.plusMonths(1).atDay(1)))
    val cycles = MoneyInsights.cycles(d.entries, now)
    val advice = MoneyInsights.routeAdvice(d.entries, d.accounts)
    val groups = MoneyInsights.groups(d.tasks, d.debts)
    if (flags.isNotEmpty()) SectionCard(stringResource(R.string.mi_worth_a_look)) {
        flags.take(3).forEach { f ->
            Note(MoneyInsights.flagText(f, sw))
            QuietButton(stringResource(R.string.mi_dismiss), { MoneyInsights.dismiss(app, f.entryId); refresh++ })
        }
    }
    if (envelope != null) SectionCard(stringResource(R.string.mi_payday)) { Note(MoneyInsights.envelopeText(envelope, sw)) }
    if (fees.count > 0) SectionCard(stringResource(R.string.mi_fees_month)) { Note(MoneyInsights.feeText(fees, "", sw).substringAfter(": ")) }
    if (advice.isNotEmpty()) SectionCard(stringResource(R.string.mi_cheaper)) { Note(MoneyInsights.routeText(advice, sw)) }
    if (cycles.isNotEmpty()) SectionCard(stringResource(R.string.mi_bills_ahead)) { cycles.forEach { Note(MoneyInsights.cycleText(it, sw)) } }
    SectionCard(stringResource(R.string.mi_groups)) {
        Note(MoneyInsights.groupText(groups, sw))
        SecondaryButton(stringResource(R.string.mi_group_new), { creating = true })
    }
    if (creating) GroupSheet { creating = false; refresh++ }
}

@Composable
private fun GroupSheet(onDone: () -> Unit) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var monthly by remember { mutableStateOf("") }
    var day by remember { mutableStateOf("1") }
    var opening by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    HfBottomSheet(onDone) {
        Text(stringResource(R.string.mi_group_new), style = Hf.type.cardTitle.copy(fontSize = 18.sp), color = Hf.colors.onSurface)
        if (error) Banner(stringResource(R.string.mi_group_invalid), Tone.Warning)
        HfTextField(name, { name = it.take(200) }, stringResource(R.string.mi_group_name))
        HfTextField(monthly, { monthly = it.filter(Char::isDigit) }, stringResource(R.string.mi_group_monthly), number = true)
        HfTextField(day, { day = it.filter(Char::isDigit).take(2) }, stringResource(R.string.mi_group_day), number = true)
        HfTextField(opening, { opening = it.filter(Char::isDigit) }, stringResource(R.string.mi_group_opening), number = true)
        Note(stringResource(R.string.mi_group_note))
        PrimaryButton(stringResource(R.string.ui_save), {
            val amount = monthly.toLongOrNull()
            val dayOfMonth = day.toIntOrNull()
            val start = if (opening.isBlank()) null else opening.toLongOrNull()
            if (name.isBlank() || amount == null || amount <= 0 || dayOfMonth == null || dayOfMonth !in 1..28 || (opening.isNotBlank() && (start == null || start <= 0))) { error = true; return@PrimaryButton }
            scope.launch {
                val saved = withContext(Dispatchers.IO) { runCatching {
                    val now = System.currentTimeMillis()
                    val sourceId = ownerStatement(app, "Owner created the group ${name.trim()} with a monthly contribution of TZS $amount", now)
                    MoneyInsights.createGroup(app.database, MoneyInsights.NewGroup(name, amount, MoneyInsights.firstDue(dayOfMonth, now), start), sourceId, now)
                }.onFailure { Diagnostics.warn(it) }.isSuccess }
                if (saved) onDone() else error = true
            }
        })
    }
}
