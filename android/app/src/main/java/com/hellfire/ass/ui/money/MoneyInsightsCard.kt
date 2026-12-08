package com.hellfire.ass.ui.money

import androidx.compose.runtime.*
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
    if (groups.isNotEmpty()) SectionCard(stringResource(R.string.mi_groups)) { Note(MoneyInsights.groupText(groups, sw)) }
}
