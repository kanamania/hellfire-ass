package com.hellfire.ass.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.hellfire.ass.ai.*
import com.hellfire.ass.assistant.Citations
import com.hellfire.ass.communications.ActionAudit
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.*
import java.util.UUID

/** A source-page action only: the normal capture and local assistant paths never open or approve this sheet. */
@Composable
fun PersonalEvidenceSheet(sourceId: String, onDismiss: () -> Unit) {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var record by remember(sourceId) { mutableStateOf<PersonalEvidenceRecord?>(null) }
    var ai by remember { mutableStateOf<AiState?>(null) }
    var destination by remember { mutableStateOf<ModelRef?>(null) }
    var question by remember { mutableStateOf("Summarize this excerpt and identify any uncertainty.") }
    var permitted by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Reading the selected source on this phone…") }
    var answer by remember { mutableStateOf<String?>(null) }
    var operation by remember { mutableStateOf<Job?>(null) }
    LaunchedEffect(sourceId) {
        try {
            val loaded = withContext(Dispatchers.IO) {
                val event = requireNotNull(app.database.events().find(sourceId)) { "This source no longer exists." }
                PersonalEvidencePreview.source(event, EventText.raw(app, event), app.database.events().processing(sourceId)?.label) to app.ai.store.read()
            }
            record = loaded.first; ai = loaded.second
            status = "Nothing has left this phone. Choose a destination and inspect the exact request below."
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { status = e.message ?: "This source cannot be prepared for cloud AI." }
    }
    val choices = ai?.modelChoices().orEmpty().filter { it.provider != ProviderId.LOCAL }
    val preview = remember(record, question, destination) {
        record?.let { source -> destination?.let { model -> runCatching { PersonalEvidencePreview.build(question, listOf(source), model) }.getOrNull() } }
    }
    LaunchedEffect(preview) { permitted = false }
    HfBottomSheet({ operation?.cancel(); onDismiss() }) {
        Text("Preview a cloud request", Modifier.semantics { heading() }, style = Hf.type.cardTitle, color = Hf.colors.onSurface)
        Note(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Note("This is a one-request exception for the source and category shown here. Automatic capture stays local. Redaction removes security content, emails and long numbers; names and sensitive prose may remain. Your provider can receive and retain this text and may charge for it.")
        if (ai?.cloudEnabled != true || choices.isEmpty()) {
            Note("Cloud AI is off or no cloud model is configured. Nothing will be uploaded.")
            SecondaryButton("Open cloud AI settings", { onDismiss(); nav.push(Screen.CloudAi) })
        } else {
            AiChoice("Send only to", destination?.label() ?: "Choose a model", choices.map { it to it.label() }, enabled = operation == null) { destination = it }
            HfTextField(question, { question = it; answer = null }, "Question", singleLine = false, enabled = operation == null)
            record?.let { Note("Selected source: ${it.sourceId}\nCategory: ${it.category.name}\nText excerpt: up to the first 6,000 characters. Originals and other sources are excluded.") }
            preview?.let { shown ->
                Text("Exact request text", style = Hf.type.rowTitle, color = Hf.colors.onSurface)
                SelectionContainer { Text(shown.prompt, style = Hf.type.body, color = Hf.colors.onSurface) }
                SwitchRow("Allow ${shown.categories.joinToString { it.name }} for this selected source and this request only", permitted,
                    { permitted = it }, enabled = operation == null)
                PrimaryButton("Approve and send this request", {
                    val approval = shown.approve(shown.sourceIds, shown.categories, System.currentTimeMillis())
                    permitted = false
                    operation = scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                app.ai.generatePersonal(shown, approval) {
                                    val current = requireNotNull(app.database.events().find(sourceId)) { "This source was deleted. Nothing was sent." }
                                    val fresh = PersonalEvidencePreview.source(current, EventText.raw(app, current), app.database.events().processing(sourceId)?.label)
                                    require(fresh == shown.records.single()) { "The source interpretation changed. Close this preview and review it again." }
                                    app.database.communications().audit(ActionAudit(UUID.randomUUID().toString(), sourceId, "OWNER_CLOUD_SOURCE_APPROVAL",
                                        "${shown.destination.provider.name}/${shown.destination.model.take(100)}:${fresh.category.name}", System.currentTimeMillis()))
                                    listOf(current)
                                }
                            }
                            val checked = Citations.check(result.generation.text, shown.sourceIds.toList())
                            answer = checked.text + "\nCloud interpretation; verify claims against the selected source."
                            status = "Response from ${result.provider.label} / ${result.generation.model}. USD ${usd(result.estimatedMicroUsd)} estimated. No action was executed."
                        } catch (e: CancellationException) { status = AiError.CANCELLED.message; throw e }
                        catch (e: Exception) { status = (e as? AiException)?.error?.message ?: e.message ?: "The request failed. Review and approve again to retry." }
                        finally { operation = null }
                    }
                }, Modifier.fillMaxWidth(), enabled = permitted && operation == null)
            } ?: Note("Choose a model and enter a question of up to 1,500 characters to prepare a preview.")
        }
        if (operation != null) SecondaryButton("Cancel request", { operation?.cancel() })
        answer?.let { SelectionContainer { Text(it, style = Hf.type.body, color = Hf.colors.onSurface) } }
    }
}
