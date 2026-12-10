package com.hellfire.ass.ui

import com.hellfire.ass.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.ai.*
import kotlinx.coroutines.*
import java.math.BigDecimal
import com.hellfire.ass.Diagnostics

internal fun usd(micro: Long): String = BigDecimal.valueOf(micro, 6).stripTrailingZeros().toPlainString()
private fun microUsd(text: String): Long = text.toBigDecimal().movePointRight(6).longValueExact().also { require(it >= 0) }

@Composable
internal fun <T> AiChoice(label: String, value: String, choices: List<Pair<T, String>>, enabled: Boolean = true, onSelect: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = enabled, onClick = { open = true }) { Text("$label: $value") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            choices.forEach { (id, text) -> DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onSelect(id) }) }
        }
    }
}
internal fun ModelRef.label() = "${provider.label} / $model"
internal fun AiState.modelChoices(): List<ModelRef> = listOf(OfflineProvider.ref) + providers.flatMap { (id, config) ->
    if (!config.enabled || id == ProviderId.LOCAL) emptyList()
    else (config.models.map { ModelRef(id, it.id) } + listOfNotNull(config.defaultModel.takeIf(String::isNotBlank)?.let { ModelRef(id, it) })).distinct()
}

@Composable
fun AiSettingsScreen(app: HellFireApp, budgetOnly: Boolean = false) {
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<AiState?>(null) }
    var message by remember { mutableStateOf("Loading encrypted settings…") }
    var busy by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var cap by remember { mutableStateOf("") }
    var provider by remember { mutableStateOf(ProviderId.OPENAI) }
    var task by remember { mutableStateOf(AiTask.CHAT) }
    fun runOperation(success: String, action: suspend () -> Unit) {
        operation = scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) { action(); state = app.ai.store.read() }
                message = success
            } catch (e: CancellationException) { message = AiError.CANCELLED.message; throw e }
            catch (e: Exception) {
                message = (e as? AiException)?.error?.message ?: "Could not save settings. Check the entered values."
                runCatching { state = withContext(Dispatchers.IO) { app.ai.store.read() } }
            }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        try {
            state = withContext(Dispatchers.IO) { app.ai.store.read() }
            cap = usd(state!!.monthlyCap)
            message = "Cloud is off by default. Keys stay encrypted on this device."
        } catch (caught: Exception) { Diagnostics.warn(caught); message = AiError.STORAGE.message }
    }
    val current = state
    if (current == null) { Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }); return }
    val month = app.ai.month()
    val monthly = current.usage.filterKeys { it.startsWith("$month/") }
    Banner(message, Tone.Info, null, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (!budgetOnly) {
        HfCard {
            SwitchRow(stringResource(R.string.ui_allow_cloud_ai), current.cloudEnabled, { enabled ->
                runOperation("Cloud ${if (enabled) "enabled for text you submit in Ask" else "disabled"}.") { app.ai.store.update { it.copy(cloudEnabled = enabled) } }
            }, subtitle = stringResource(R.string.ui_for_text_you_submit_in_ask_or_a), enabled = !busy)
        }
        Note(stringResource(R.string.ui_automatic_capture_and_reasoning_over))
    }
    SectionCard("Monthly budget") {
        Text(stringResource(R.string.ui_usd_of_estimated_or_reserved, month, usd(monthly.values.sumOf { it.charged }), usd(current.monthlyCap)), style = Hf.type.body, color = Hf.colors.onSurface)
        HfTextField(cap, { cap = it }, stringResource(R.string.ui_monthly_estimated_spending_cap_usd), number = true)
        PrimaryButton(stringResource(R.string.ui_save_spending_cap), { runOperation("Monthly cap saved.") {
            val amount = microUsd(cap)
            require(amount <= 1_000_000_000_000)
            app.ai.store.update { it.copy(monthlyCap = amount) }
        } }, Modifier.fillMaxWidth(), enabled = !busy)
        Note(stringResource(R.string.ui_set_input_and_output_prices_per_model))
    }
    if (!budgetOnly) {
        SectionCard("Providers") {
            ProviderId.entries.filter { it != ProviderId.LOCAL }.forEach { id ->
                val config = current.config(id)
                Text("${id.label}: ${if (config.enabled) "on" else "off"} · ${if (config.apiKey.isBlank()) "no key" else "key saved"} · ${config.status}", style = Hf.type.rowSubtitle, color = Hf.colors.bodySecondary)
            }
            AiChoice(stringResource(R.string.ui_configure_provider), provider.label, ProviderId.entries.filter { it != ProviderId.LOCAL }.map { it to it.label }, enabled = !busy) { provider = it }
            key(provider) {
                ProviderEditor(provider, current.config(provider), busy,
                    onSave = { enabled, key, model, price, clear -> runOperation("Provider settings saved.") {
                        require(model.length <= 200 && model.all { it.isLetterOrDigit() || it in "-._:/" })
                        require(key.length <= 4096 && key.none { it.isWhitespace() || it.isISOControl() })
                        app.ai.store.update { latest ->
                            val old = latest.config(provider)
                            val credential = if (clear) "" else key.ifBlank { old.apiKey }
                            latest.copy(providers = latest.providers + (provider to old.copy(enabled = enabled, apiKey = credential,
                                defaultModel = model, prices = if (price == null) old.prices - model else old.prices + (model to price),
                                models = if (credential == old.apiKey) old.models else emptyList(),
                                status = if (credential == old.apiKey) old.status else "Credentials changed; test connection")))
                        }
                    } },
                    onTest = { runOperation("Model discovery passed. Select a model and set its prices; inference is tested by asking a question.") { app.ai.testConnection(provider) } })
            }
        }
        SectionCard("Task routing") {
            Note(stringResource(R.string.ui_the_first_entry_is_preferred_later))
            AiChoice(stringResource(R.string.ui_task), task.label, AiTask.entries.map { it to it.label }, enabled = !busy) { task = it }
            val route = current.route(task)
            val choices = current.modelChoices()
            route.forEachIndexed { index, ref ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("${index + 1}. ${ref.label()}", Modifier.weight(1f), style = Hf.type.body, color = Hf.colors.onSurface)
                    if (index > 0) QuietButton(stringResource(R.string.ui_up), { runOperation("Route order saved.") {
                        val updated = route.toMutableList().apply { add(index - 1, removeAt(index)) }
                        app.ai.store.update { it.copy(routes = it.routes + (task to updated)) }
                    } }, enabled = !busy)
                    QuietButton(stringResource(R.string.ui_remove), { runOperation("Route saved.") {
                        app.ai.store.update { it.copy(routes = it.routes + (task to route.filterIndexed { i, _ -> i != index })) }
                    } }, enabled = !busy)
                }
            }
            if (!busy) AiChoice(stringResource(R.string.ui_add_to_route), stringResource(R.string.ui_select_provider_model), choices.filter { it !in route }.map { it to it.label() }) { ref ->
                runOperation("Route saved.") { app.ai.store.update { it.copy(routes = it.routes + (task to (route + ref))) } }
            }
        }
    }
    SectionCard("Usage this month") {
        if (monthly.isEmpty()) Text(stringResource(R.string.ui_no_requests_yet), style = Hf.type.body, color = Hf.colors.muted)
        monthly.forEach { (key, total) ->
            Text(stringResource(R.string.ui_requests_in_out_tokens_usd, key.substringAfter('/'), total.requests, total.input, total.output, usd(total.charged)), style = Hf.type.rowSubtitle, color = Hf.colors.bodySecondary)
        }
        current.audit.takeLast(10).reversed().forEach { a -> Text("${a.provider.label} / ${a.model} · ${a.result} · ${a.task.label} · ${a.requestId.take(8)}", style = Hf.type.rowSubtitle, color = Hf.colors.muted) }
        Note(stringResource(R.string.ui_records_hold_task_time_provider_model))
    }
    if (busy) SecondaryButton(stringResource(R.string.ui_cancel_operation), { operation?.cancel() })
    if (!budgetOnly) Note(stringResource(R.string.ui_official_api_keys_only_no_account_sign))
}

@Composable
private fun ProviderEditor(
    id: ProviderId, config: ProviderConfig, busy: Boolean,
    onSave: (Boolean, String, String, ModelPrice?, Boolean) -> Unit, onTest: () -> Unit,
) {
    var enabled by remember(config.enabled) { mutableStateOf(config.enabled) }
    // Never rememberSaveable: credentials must not enter activity saved-instance state.
    var credential by remember { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    var model by remember(config.defaultModel) { mutableStateOf(config.defaultModel) }
    var inputPrice by remember(model, config.prices) { mutableStateOf(config.prices[model]?.let { usd(it.input) }.orEmpty()) }
    var outputPrice by remember(model, config.prices) { mutableStateOf(config.prices[model]?.let { usd(it.output) }.orEmpty()) }
    var error by remember { mutableStateOf("") }
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(enabled, { enabled = it }, modifier = Modifier.describedBy(R.string.ui_enable, id.label)); Text(stringResource(R.string.ui_enable_2, id.label))
    }
    OutlinedTextField(credential, { credential = it }, label = { Text(stringResource(R.string.ui_api_key_blank_keeps_saved_key)) },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Checkbox(clear, { clear = it }, modifier = Modifier.describedBy(R.string.ui_delete_saved_api_key_on_save)); Text(stringResource(R.string.ui_delete_saved_api_key_on_save_2))
    }
    if (config.models.isNotEmpty()) AiChoice(stringResource(R.string.ui_discovered_model), model.ifBlank { "Select" }, config.models.map { it.id to it.id }) { model = it }
    OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.ui_default_model_id)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(inputPrice, { inputPrice = it }, label = { Text(stringResource(R.string.ui_input_usd_per_million_tokens)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(outputPrice, { outputPrice = it }, label = { Text(stringResource(R.string.ui_output_usd_per_million_tokens)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.fillMaxWidth())
    Text(stringResource(R.string.ui_use_the_highest_applicable_uncached))
    Button(enabled = !busy, onClick = {
        try {
            val price = if (inputPrice.isBlank() && outputPrice.isBlank()) null else ModelPrice(microUsd(inputPrice), microUsd(outputPrice))
            onSave(enabled, credential.trim(), model.trim(), price, clear)
            credential = ""; clear = false; error = ""
        } catch (caught: Exception) { Diagnostics.warn(caught); error = "Enter nonnegative USD prices with at most six decimal places." }
    }) { Text(stringResource(R.string.ui_save_provider)) }
    TextButton(enabled = !busy, onClick = onTest) { Text(stringResource(R.string.ui_test_saved_connection_and_discover)) }
    if (error.isNotEmpty()) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Text(stringResource(R.string.ui_save_changes_before_testing_discovery))
}
