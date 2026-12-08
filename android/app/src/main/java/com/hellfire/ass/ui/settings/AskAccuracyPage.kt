package com.hellfire.ass.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R
import com.hellfire.ass.assistant.AskStats
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*

/** Settings › Ask accuracy: counts kept on this phone, never question or answer text. */
@Composable
fun AskAccuracyPage() {
    val app = LocalEnv.current.app
    var refresh by remember { mutableIntStateOf(0) }
    val s = remember(refresh) { AskStats.summary(app) }
    val none = stringResource(R.string.ask_accuracy_none)
    fun pct(part: Int, whole: Int) = AskStats.percent(part, whole)?.let { "$it% ($part/$whole)" } ?: none
    PushedPage(stringResource(R.string.ui_ask_accuracy), breadcrumb = "Settings") {
        Note(stringResource(R.string.ask_accuracy_note))
        KvList(listOf(
            stringResource(R.string.ask_accuracy_asks) to s.asks.toString(),
            stringResource(R.string.ask_accuracy_citations) to pct(s.cited, s.cited + s.uncited),
            stringResource(R.string.ask_accuracy_not_useful) to pct(s.notUseful, s.asks),
            stringResource(R.string.ask_accuracy_fallback) to pct(s.fallback, s.asks),
        ) + s.latencyMs.map { (backend, ms) -> stringResource(R.string.ask_accuracy_latency, backend) to "$ms ms" })
        QuietButton(stringResource(R.string.ask_accuracy_reset), { AskStats.reset(app); refresh++ }, Modifier.fillMaxWidth())
    }
}
