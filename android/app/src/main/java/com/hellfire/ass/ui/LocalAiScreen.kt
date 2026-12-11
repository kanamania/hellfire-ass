package com.hellfire.ass.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.R
import com.hellfire.ass.performance.BackendChoice
import com.hellfire.ass.performance.NpuBundles
import kotlinx.coroutines.*
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.media.LocalOcr

@Composable
fun LocalAiScreen(app: HellFireApp) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var prompt by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    var backend by remember { mutableStateOf(BackendChoice.choice(context)) }
    val npuBlocker = remember { BackendChoice.blocker(context) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            result = try { app.localModel.import(uri); "Local model imported. Compatibility and speed require physical verification." }
                catch (caught: Exception) { Diagnostics.warn(caught); "Model import failed. Select a compatible .litertlm file with sufficient free storage." }
            finally { busy = false }
        }
    }
    val imageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            result = try { LocalOcr.read(app, uri).ifBlank { "No readable text found." } }
                catch (caught: Exception) { Diagnostics.warn(caught); "Local OCR could not read this image." }
            finally { busy = false }
        }
    }
    ModelCatalogSection(app)
    HorizontalDivider()
    OutlinedButton(enabled = !busy, onClick = { imageLauncher.launch(arrayOf("image/*")) }) { Text(stringResource(R.string.ui_read_selected_image_offline)) }
    Text(stringResource(R.string.ui_local_ai), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.ui_capture_ledger_calculations_and))
    OutlinedButton(enabled = !busy, onClick = { launcher.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.ui_use_my_own_litertlm_model_instead)) }
    Choice(stringResource(R.string.ai_backend_label), BackendChoice.options, backend,
        display = { context.getString(backendName(it)) }, enabled = { it != "NPU" || npuBlocker == null }) {
        backend = it; BackendChoice.setChoice(context, it); BackendChoice.clearFailures(context)
    }
    Text(stringResource(R.string.ai_backend_help))
    if (npuBlocker != null) Text(stringResource(R.string.ai_backend_npu_unavailable, stringResource(blockerText(npuBlocker))))
    if (npuBlocker == null && BackendChoice.bundleFit(context) == NpuBundles.Fit.COMPATIBILITY_ATTEMPT) {
        val bundle = BackendChoice.installedBundleSoc(context).orEmpty()
        val knownFailure = NpuBundles.hasKnownUpstreamFailure(bundle, BackendChoice.deviceSoc())
        Text(stringResource(if (knownFailure) R.string.ai_backend_npu_attempt_known_failure else R.string.ai_backend_npu_attempt, bundle, BackendChoice.deviceSoc().orEmpty()))
    }
    BackendChoice.lastFallback(context).takeIf { it.isNotEmpty() }?.let { Text(stringResource(R.string.ai_backend_last_fallback, it)) }
    OutlinedTextField(prompt, { prompt = it }, label = { Text(stringResource(R.string.ui_local_question_or_extraction_prompt)) }, modifier = Modifier.fillMaxWidth())
    Button(enabled = !busy && prompt.isNotBlank(), onClick = {
        scope.launch {
            busy = true
            result = try {
                val answer = app.localModel.generate(prompt)
                "${answer.text}\n\nMeasured ${answer.elapsedMs} ms · ${answer.backend} · process PSS ${answer.pssKb} KB. Generated answer; verify source evidence."
            } catch (caught: Exception) { Diagnostics.warn(caught); "Local inference unavailable. Check model compatibility, backend and free memory. No cloud fallback was used." }
            finally { busy = false }
        }
    }) { Text(if (busy) "Working locally…" else "Run local question") }
    Text(result)
    TextButton(enabled = !busy, onClick = { scope.launch { app.localModel.remove(); result = "Language model removed and will not download again until you choose Download. Core features remain available." } }) { Text(stringResource(R.string.ui_remove_language_model)) }
    HorizontalDivider()
    Text(stringResource(R.string.ui_meaning_search), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.ui_import_a_mediapipe_text_embedder))
    var semanticStatus by remember { mutableStateOf("") }
    LaunchedEffect(busy) { if (!busy) semanticStatus = try { app.semantic.status() } catch (caught: Exception) { Diagnostics.warn(caught); "Index status unavailable." } }
    Text(semanticStatus)
    Text(stringResource(R.string.ui_automatic_indexing_waits_for_charging))
    val embedderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            result = try { app.semantic.import(uri); "Embedding model imported. Tap Index now or let automatic indexing run while charging." }
                catch (e: IllegalArgumentException) { e.message ?: "Embedding model import failed." }
                catch (caught: Exception) { Diagnostics.warn(caught); "Embedding model import failed. Check free storage." }
            finally { busy = false }
        }
    }
    Button(enabled = !busy, onClick = { embedderLauncher.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.ui_import_embedding_model)) }
    OutlinedButton(enabled = !busy && app.semantic.configured, onClick = { scope.launch {
        busy = true
        result = try { "Indexed ${app.semantic.indexPending(2000)} sources in this run." }
            catch (caught: Exception) { Diagnostics.warn(caught); "Indexing stopped. Check model compatibility, device temperature and free memory." }
        finally { busy = false }
    } }) { Text(stringResource(R.string.ui_index_now_up_to_2_000_sources)) }
    TextButton(enabled = !busy && app.semantic.configured, onClick = { scope.launch { busy = true; try { app.semantic.remove(); result = "Embedding model and vectors removed; literal search remains." } finally { busy = false } } }) { Text(stringResource(R.string.ui_remove_embedding_model_and_index)) }
    OutlinedButton(enabled = !busy && app.semantic.configured, onClick = { scope.launch {
        busy = true
        result = try {
            app.semantic.evaluateRetrieval().joinToString("\n\n") { it.json().toString(2) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Diagnostics.warn(e); "Retrieval evaluation unavailable. Import a supported model and check device temperature." }
        finally { busy = false }
    } }) { Text(stringResource(R.string.ui_evaluate_this_embedding_model)) }
    Text(stringResource(R.string.ui_this_runs_real_inference_on_the))
}

private fun backendName(choice: String) = when (choice) {
    "CPU" -> R.string.ai_backend_cpu
    "GPU" -> R.string.ai_backend_gpu
    "NPU" -> R.string.ai_backend_npu
    else -> R.string.ai_backend_auto
}

private fun blockerText(blocker: BackendChoice.NpuBlocker) = when (blocker) {
    BackendChoice.NpuBlocker.NO_DISPATCH_LIBRARY -> R.string.ai_backend_npu_no_library
    BackendChoice.NpuBlocker.NO_QNN_RUNTIME -> R.string.ai_backend_npu_no_qnn
    BackendChoice.NpuBlocker.NO_HTP_FOR_CHIP -> R.string.ai_backend_npu_no_htp
    BackendChoice.NpuBlocker.NOT_NPU_BUNDLE -> R.string.ai_backend_npu_no_bundle
    BackendChoice.NpuBlocker.SOC_MISMATCH -> R.string.ai_backend_npu_soc_mismatch
}
