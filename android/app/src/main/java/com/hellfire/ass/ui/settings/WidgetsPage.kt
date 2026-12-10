package com.hellfire.ass.ui.settings

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.money.Categories
import com.hellfire.ass.ui.money.ChipPicker
import com.hellfire.ass.widgets.WidgetPrefs
import com.hellfire.ass.widgets.AskReceiver
import com.hellfire.ass.widgets.AskShortcutReceiver
import com.hellfire.ass.widgets.BriefingReceiver
import com.hellfire.ass.widgets.BudgetReceiver
import com.hellfire.ass.widgets.CaptureHealthReceiver
import com.hellfire.ass.widgets.CashShortcutReceiver
import com.hellfire.ass.widgets.MoneyTodayReceiver
import com.hellfire.ass.widgets.NoteShortcutReceiver
import com.hellfire.ass.widgets.PromisesReceiver
import com.hellfire.ass.widgets.RecordReceiver
import com.hellfire.ass.widgets.RepliesReceiver
import com.hellfire.ass.widgets.ReviewReceiver
import com.hellfire.ass.widgets.WalletsReceiver

private val pinnable = listOf(
    "Daily briefing" to BriefingReceiver::class.java, "Money today" to MoneyTodayReceiver::class.java,
    "Promises" to PromisesReceiver::class.java, "Wallets" to WalletsReceiver::class.java,
    "Replies waiting" to RepliesReceiver::class.java, "Ask HellFire" to AskReceiver::class.java,
    "Record" to RecordReceiver::class.java, "Nightly review" to ReviewReceiver::class.java,
    "Budget" to BudgetReceiver::class.java, "Capture health" to CaptureHealthReceiver::class.java,
    "Ask by voice" to AskShortcutReceiver::class.java, "Add cash" to CashShortcutReceiver::class.java,
    "Quick note" to NoteShortcutReceiver::class.java,
)

/** Settings › Home screen widgets (not drawn): privacy for amounts and previews, and the Budget widget's category. */
@Composable
fun WidgetsPage() {
    val app = LocalEnv.current.app
    var hideAll by remember { mutableStateOf(WidgetPrefs.hideAll(app)) }
    val shows = remember { mutableStateMapOf<String, Boolean>().apply { WidgetPrefs.widgets.forEach { (id, _) -> put(id, WidgetPrefs.shows(app, id)) } } }
    var budget by remember { mutableStateOf(WidgetPrefs.budgetCategory(app)) }
    PushedPage(stringResource(R.string.ui_home_screen_widgets), breadcrumb = "Settings") {
        Note(stringResource(R.string.ui_anyone_holding_your_unlocked_phone_can))
        HfCard {
            SwitchRow(stringResource(R.string.ui_hide_all_amounts), hideAll, { hideAll = it; WidgetPrefs.setHideAll(app, it); app.requestWidgetRefresh() },
                subtitle = stringResource(R.string.ui_overrides_every_widget_below))
        }
        GroupLabel(stringResource(R.string.ui_show_amounts_and_previews_on))
        HfCard {
            WidgetPrefs.widgets.forEachIndexed { i, (id, label) ->
                if (i > 0) ListDivider(16.dp)
                SwitchRow(label, shows[id] == true, { shows[id] = it; WidgetPrefs.setShows(app, id, it); app.requestWidgetRefresh() },
                    subtitle = if (id == "wallets") "Wallet balances still need a tap and hide again after a minute" else null, enabled = !hideAll)
            }
        }
        SectionCard("Budget widget") {
            Note(stringResource(R.string.ui_category_shown_on_the_budget_widget))
            ChipPicker(Categories.filter { it != "Income" }, budget, { categoryLabel(it) }) { budget = it; WidgetPrefs.setBudgetCategory(app, it); app.requestWidgetRefresh() }
        }
        GroupLabel(stringResource(R.string.ui_add_to_home_screen))
        val manager = remember { android.appwidget.AppWidgetManager.getInstance(app) }
        HfCard {
            pinnable.forEachIndexed { i, (label, receiver) ->
                if (i > 0) ListDivider(16.dp)
                ListRow(label, trailing = {
                    QuietButton(stringResource(R.string.ui_add_2), {
                        if (manager.isRequestPinAppWidgetSupported) manager.requestPinAppWidget(android.content.ComponentName(app, receiver), null, null)
                    }, enabled = manager.isRequestPinAppWidgetSupported)
                })
            }
        }
        if (!manager.isRequestPinAppWidgetSupported) Note(stringResource(R.string.ui_this_launcher_does_not_let_apps_add))
        Note(stringResource(R.string.ui_widgets_refresh_when_your_payments))
    }
}
