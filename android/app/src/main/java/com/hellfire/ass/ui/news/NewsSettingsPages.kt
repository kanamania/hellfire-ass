package com.hellfire.ass.ui.news

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.news.*
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import com.hellfire.ass.ui.theme.HfIcons
import kotlinx.coroutines.launch

/** "−  value  +" control used for counts, rates, priorities and weights. */
@Composable
internal fun Stepper(label: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit, minusEnabled: Boolean = true, plusEnabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, Modifier.weight(1f), style = Hf.type.rowTitle.copy(fontWeight = FontWeight.Medium), color = Hf.colors.onSurface)
        QuietButton("−", onMinus, enabled = minusEnabled)
        Text(value, Modifier.widthIn(min = 44.dp), style = Hf.type.figure, color = Hf.colors.onSurface, maxLines = 1)
        QuietButton("+", onPlus, enabled = plusEnabled)
    }
}

@Composable
fun NewsSettingsPage() {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf<Result<NewsSettings>?>(null) }
    var s by remember { mutableStateOf(NewsSettings()) }
    var weights by remember { mutableStateOf(List(6) { "" }) }
    var extra by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<Pair<String, Tone>?>(null) }
    fun weightText(w: ScoreWeights) = listOf(w.impact, w.relevance, w.recency, w.corroboration, w.reliability, w.novelty)
        .map { if (it % 1.0 == 0.0) it.toLong().toString() else it.toString() }
    LaunchedEffect(Unit) {
        val r = newsCall { app.news.settings() }
        r.getOrNull()?.let { s = it; weights = weightText(it.weights) }
        loaded = r
    }
    PushedPage("News settings", breadcrumb = "News") {
        val r = loaded
        if (r == null) { Note(stringResource(R.string.ui_loading_2)); return@PushedPage }
        r.exceptionOrNull()?.let { Banner(failText(it, "Could not read news settings"), Tone.Danger, null); return@PushedPage }
        message?.let { (text, tone) -> Banner(text, tone, HfIcons.Info) }

        SectionCard("Briefings") {
            SwitchRow(stringResource(R.string.ui_news_briefings), s.enabled, { s = s.copy(enabled = it) }, subtitle = stringResource(R.string.ui_fetch_public_news_and_build_scheduled))
            HfTextField(s.morning, { s = s.copy(morning = it.take(5)) }, stringResource(R.string.ui_morning_briefing_hh_mm),
                supporting = if (NewsUi.validTime(s.morning)) null else stringResource(R.string.ui_use_24_hour_time_e_g_07_00))
            HfTextField(s.evening, { s = s.copy(evening = it.take(5)) }, stringResource(R.string.ui_evening_briefing_hh_mm),
                supporting = if (NewsUi.validTime(s.evening)) null else stringResource(R.string.ui_use_24_hour_time_e_g_19_00))
            HfTextField(s.zone, { s = s.copy(zone = it.take(60)) }, stringResource(R.string.ui_time_zone),
                supporting = if (NewsUi.validZone(s.zone)) null else stringResource(R.string.ui_unknown_time_zone_e_g_africa_dar_es))
            if (s.extra.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                s.extra.forEach { t -> HfChip(t, { s = s.copy(extra = s.extra - t) }, style = ChipStyle.Filter) }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HfTextField(extra, { extra = it.take(5) }, stringResource(R.string.ui_extra_briefing_hh_mm), Modifier.weight(1f))
                SecondaryButton(stringResource(R.string.ui_add_3), { if (NewsUi.validTime(extra) && extra !in s.extra) { s = s.copy(extra = (s.extra + extra).sorted()); extra = "" } },
                    enabled = NewsUi.validTime(extra))
            }
            GroupLabel(stringResource(R.string.ui_length))
            SegmentedControl(NewsUi.lengths.map { it.second }, NewsUi.lengths.firstOrNull { it.first == s.length }?.second ?: "Standard",
                { label -> s = s.copy(length = NewsUi.lengths.first { it.second == label }.first) })
            Stepper("Maximum stories", s.maxStories.toString(), { s = s.copy(maxStories = s.maxStories - 1) }, { s = s.copy(maxStories = s.maxStories + 1) },
                minusEnabled = s.maxStories > 3, plusEnabled = s.maxStories < 30)
        }
        SectionCard("Alerts") {
            SwitchRow(stringResource(R.string.ui_breaking_news_alerts), s.breakingAlerts, { s = s.copy(breakingAlerts = it) })
            SwitchRow(stringResource(R.string.ui_followed_story_updates), s.updateAlerts, { s = s.copy(updateAlerts = it) }, subtitle = stringResource(R.string.ui_a_what_changed_alert_when_a_story_you))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HfTextField(s.quietStart, { s = s.copy(quietStart = it.take(5)) }, stringResource(R.string.ui_quiet_from), Modifier.weight(1f))
                HfTextField(s.quietEnd, { s = s.copy(quietEnd = it.take(5)) }, stringResource(R.string.ui_quiet_until), Modifier.weight(1f))
            }
            SwitchRow(stringResource(R.string.ui_critical_alerts_during_quiet_hours), s.criticalOverridesQuiet, { s = s.copy(criticalOverridesQuiet = it) },
                subtitle = stringResource(R.string.ui_emergencies_and_public_safety_news_may))
        }
        SectionCard("Listening and reading") {
            SwitchRow(stringResource(R.string.ui_autoplay), s.autoplay, { s = s.copy(autoplay = it) }, subtitle = stringResource(R.string.ui_keep_reading_the_next_story_aloud_and))
            Stepper("Speech rate", "${s.speechRate}×", { s = s.copy(speechRate = (s.speechRate - 0.25f).coerceAtLeast(0.75f)) },
                { s = s.copy(speechRate = (s.speechRate + 0.25f).coerceAtMost(2f)) }, minusEnabled = s.speechRate > 0.75f, plusEnabled = s.speechRate < 2f)
            GroupLabel(stringResource(R.string.ui_summary_language))
            SegmentedControl(listOf("English", "Kiswahili"), if (s.language == "sw") "Kiswahili" else "English", { s = s.copy(language = if (it == "Kiswahili") "sw" else "en") }, label = { languageLabel(it) })
            SwitchRow(stringResource(R.string.ui_ai_summaries), s.aiSummaries, { s = s.copy(aiSummaries = it) },
                subtitle = stringResource(R.string.ui_uses_your_ai_routing_cloud_only_if))
            if (s.language == "sw" && !s.aiSummaries) Note(stringResource(R.string.ui_kiswahili_summaries_of_english_reports))
            SwitchRow(stringResource(R.string.ui_wi_fi_only), s.wifiOnly, { s = s.copy(wifiOnly = it) }, subtitle = stringResource(R.string.ui_fetch_news_only_on_unmetered_networks))
        }
        SectionCard("Importance weights") {
            Note(stringResource(R.string.ui_how_much_each_factor_counts_toward_a))
            val parsed = weights.map { it.toDoubleOrNull() }
            val shares = NewsUi.percentages(ScoreWeights(parsed[0] ?: 0.0, parsed[1] ?: 0.0, parsed[2] ?: 0.0, parsed[3] ?: 0.0, parsed[4] ?: 0.0, parsed[5] ?: 0.0))
            NewsUi.weightNames.forEachIndexed { i, name ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HfTextField(weights[i], { v -> weights = weights.toMutableList().also { it[i] = v.take(6) } }, name, Modifier.weight(1f), number = true,
                        supporting = if (parsed[i] == null || parsed[i]!! < 0) stringResource(R.string.ui_enter_a_number_0_or_more) else null)
                    Text("${shares[i]}%", Modifier.widthIn(min = 48.dp), style = Hf.type.figure, color = Hf.colors.muted)
                }
            }
            QuietButton(stringResource(R.string.ui_reset_to_defaults), { weights = weightText(ScoreWeights()) })
        }
        ListCard {
            ListRow(stringResource(R.string.ui_sources), subtitle = stringResource(R.string.ui_feeds_x_accounts_health_and), icon = HfIcons.Inbox, chevron = true, onClick = { nav.push(Screen.NewsSources) })
            ListDivider()
            ListRow(stringResource(R.string.ui_interests), subtitle = stringResource(R.string.ui_topics_you_follow_learned_preferences), icon = HfIcons.Spark, chevron = true, onClick = { nav.push(Screen.NewsInterests) })
            ListDivider()
            ListRow(stringResource(R.string.ui_news_health), subtitle = stringResource(R.string.ui_fetch_errors_ai_cost_and_corrections), icon = HfIcons.Reports, chevron = true, onClick = { nav.push(Screen.NewsHealth) })
        }
        PrimaryButton(stringResource(R.string.ui_save_news_settings), {
            val parsed = weights.map { it.toDoubleOrNull() }
            val error = when {
                !NewsUi.validTime(s.morning) || !NewsUi.validTime(s.evening) -> "Briefing times must be HH:mm."
                !NewsUi.validTime(s.quietStart) || !NewsUi.validTime(s.quietEnd) -> "Quiet hours must be HH:mm."
                !NewsUi.validZone(s.zone) -> "Unknown time zone."
                parsed.any { it == null || it < 0 } || parsed.sumOf { it ?: 0.0 } <= 0 -> "Importance weights must be numbers, 0 or more, and not all 0."
                else -> null
            }
            if (error != null) { message = error to Tone.Danger; return@PrimaryButton }
            val next = s.copy(zone = s.zone.trim(), weights = ScoreWeights(parsed[0]!!, parsed[1]!!, parsed[2]!!, parsed[3]!!, parsed[4]!!, parsed[5]!!))
            scope.launch {
                val saved = newsCall { app.news.saveSettings(next) }
                message = if (saved.isSuccess) "News settings saved." to Tone.Success else failText(saved.exceptionOrNull(), "Could not save news settings") to Tone.Danger
            }
        }, Modifier.fillMaxWidth())
    }
}

@Composable
fun NewsInterestsPage() {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf<Throwable?>(null) }
    val prefs by remember { safeFlow(emptyList(), { failed = it }) { app.news.preferences() } }.collectAsStateWithLifecycle(null)
    var term by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    fun act(what: String, block: suspend () -> Unit) = scope.launch {
        newsCall { block() }.exceptionOrNull()?.let { message = failText(it, what) }
    }
    PushedPage("Interests", breadcrumb = "News settings") {
        failed?.let { Banner(failText(it, "Could not read your interests"), Tone.Danger, null) }
        message?.let { Banner(it, Tone.Info, HfIcons.Info, Modifier.clickableRow { message = null }) }
        val all = prefs
        if (all == null) { Note(stringResource(R.string.ui_loading_3)); return@PushedPage }
        val explicit = all.filter { it.kind == "EXPLICIT" }.associateBy { it.key }
        SectionCard("Topics you follow") {
            Note(stringResource(R.string.ui_tap_a_topic_to_follow_it_then_set_how))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NewsUi.topics.forEach { (key, label) ->
                    val on = key in explicit
                    HfChip(if (key == "topic:business") stringResource(R.string.ui_business) else label, { act("Could not update $label") { if (on) app.news.removeInterest(key, "EXPLICIT") else app.news.setInterest(key, label, 1.0) } },
                        style = if (on) ChipStyle.Selected else ChipStyle.Outline)
                }
            }
            val custom = explicit.values.filter { p -> NewsUi.topics.none { it.first == p.key } }
            (NewsUi.topics.mapNotNull { explicit[it.first] } + custom).forEach { p ->
                Stepper(p.label, String.format(java.util.Locale.ROOT, "%.1f", p.weight),
                    { act("Could not update ${p.label}") { app.news.setInterest(p.key, p.label, (p.weight - 0.5).coerceAtLeast(0.5)) } },
                    { act("Could not update ${p.label}") { app.news.setInterest(p.key, p.label, (p.weight + 0.5).coerceAtMost(3.0)) } },
                    minusEnabled = p.weight > 0.5, plusEnabled = p.weight < 3.0)
            }
            custom.forEach { p -> QuietButton(stringResource(R.string.ui_remove) + " " + p.label, { act("Could not remove ${p.label}") { app.news.removeInterest(p.key, "EXPLICIT") } }) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HfTextField(term, { term = it.take(60) }, stringResource(R.string.ui_custom_term_e_g_tanesco), Modifier.weight(1f))
                SecondaryButton(stringResource(R.string.ui_add_4), {
                    val t = term.trim()
                    act("Could not add $t") { app.news.setInterest("term:" + t.lowercase(), t, 1.0) }; term = ""
                }, enabled = term.isNotBlank())
            }
        }
        val learned = all.filter { it.kind == "INFERRED" }
        SectionCard("Learned from your reading") {
            Note(stringResource(R.string.ui_hellfire_learns_from_what_you_open))
            if (learned.isEmpty()) Note(stringResource(R.string.ui_nothing_learned_yet))
            learned.forEach { p -> ListRow(p.label.ifBlank { p.key }, subtitle = String.format(java.util.Locale.ROOT, "%+.2f", p.weight)) }
            if (learned.isNotEmpty()) SecondaryButton(stringResource(R.string.ui_reset_learned_preferences), { confirmReset = true }, Modifier.fillMaxWidth())
        }
        val hidden = all.filter { it.kind == "HIDDEN" }
        SectionCard("Hidden subjects") {
            if (hidden.isEmpty()) Note(stringResource(R.string.ui_no_hidden_subjects_hide_one_from_a))
            hidden.forEach { p ->
                ListRow(p.label.ifBlank { p.key }, trailing = { QuietButton(stringResource(R.string.ui_unhide), { act("Could not unhide ${p.label}") { app.news.removeInterest(p.key, "HIDDEN") } }) })
            }
        }
    }
    if (confirmReset) ConfirmDialog("Reset learned preferences?", "Topics you chose and hidden subjects stay. Only what HellFire learned from your reading is cleared.",
        "Reset", { confirmReset = false; act("Could not reset") { app.news.resetLearned() } }, { confirmReset = false }, destructive = true)
}

@Composable
fun NewsHealthPage() {
    val app = LocalEnv.current.app
    var health by remember { mutableStateOf<Result<List<NewsStageCount>>?>(null) }
    var corrections by remember { mutableStateOf<Int?>(null) }
    var failed by remember { mutableStateOf<Throwable?>(null) }
    val sources by remember { safeFlow(emptyList(), { failed = it }) { app.news.sources() } }.collectAsStateWithLifecycle(emptyList())
    LaunchedEffect(Unit) {
        health = newsCall { app.news.health(7) }
        corrections = newsCall { app.database.news().clusterCorrections() }.getOrNull()
    }
    PushedPage("News health", breadcrumb = "News settings") {
        Note(stringResource(R.string.ui_the_last_7_days_on_this_phone))
        val r = health
        val rows = r?.getOrNull()
        when {
            r == null -> Note(stringResource(R.string.ui_loading_4))
            rows == null -> Banner(failText(r.exceptionOrNull(), "Could not read news health"), Tone.Danger, null)
            else -> {
                fun runs(stage: String, ok: Boolean) = rows.filter { it.stage == stage && it.ok == ok }.sumOf { it.runs }
                fun items(stage: String) = rows.filter { it.stage == stage && it.ok }.sumOf { it.items }
                KvList(listOf(
                    "Source fetches OK" to "${runs("INGEST", true)} · ${items("INGEST")} " + "reports",
                    "Source fetches failed" to runs("INGEST", false).toString(),
                    "Grouping errors" to runs("CLUSTER", false).toString(),
                    "Summary errors" to runs("SUMMARY", false).toString(),
                    "Briefings built" to runs("BRIEFING", true).toString(),
                    "Estimated AI cost" to NewsUi.money(rows.sumOf { it.microUsd }),
                    "Grouping corrections" to (corrections?.toString() ?: "—"),
                ))
            }
        }
        failed?.let { Banner(failText(it, "Could not read sources"), Tone.Danger, null) }
        val failing = sources.filter { it.failures > 0 || it.lastError != null }
        SectionHeader("Sources with failures", trailing = failing.size.toString())
        if (failing.isEmpty()) Note(stringResource(R.string.ui_no_source_is_failing))
        else ListCard {
            failing.forEachIndexed { i, src ->
                if (i > 0) ListDivider(16.dp)
                ListRow(src.name, subtitle = "${src.failures} " + "failures" + (src.lastError?.let { " · $it" } ?: ""),
                    trailing = { StatusPill(NewsUi.sourceStateLabel(src.state), NewsUi.sourceStateTone(src.state)) })
            }
        }
        Note(stringResource(R.string.ui_ai_cost_is_an_estimate_from_your_ai))
    }
}
