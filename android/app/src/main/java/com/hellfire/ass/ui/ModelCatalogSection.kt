package com.hellfire.ass.ui

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.ai.*
import com.hellfire.ass.performance.BackendChoice
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.delay

private val roleNames = mapOf("LANGUAGE" to R.string.models_kind_language, "SPEECH" to R.string.models_kind_speech, "EMBEDDING" to R.string.models_kind_meaning)
private val roleHelp = mapOf("LANGUAGE" to R.string.models_kind_language_help, "SPEECH" to R.string.models_kind_speech_help, "EMBEDDING" to R.string.models_kind_meaning_help)

/** What is installed, in plain words, then one picker to get or replace a model. Hashes and update checks show only with [technical]. */
@Composable
fun ModelCatalogSection(app: HellFireApp, technical: Boolean) {
    val work by remember { androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(ModelCatalog.WORK) }.collectAsState(initial = emptyList())
    val managedWork by remember { androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWorkFlow(ModelUpdates.DOWNLOAD) }.collectAsState(initial = emptyList())
    val managedRunning = managedWork.any { !it.state.isFinished }
    val busy = work.any { !it.state.isFinished }
    var selected by rememberSaveable { mutableStateOf("gemma4-e2b") }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(busy) { do { status = app.getSharedPreferences("model-catalog", 0).getString("status", "").orEmpty(); if (busy) delay(1500) } while (busy) }
    var managed by remember { mutableStateOf(ModelUpdates.state(app)) }
    LaunchedEffect(managedRunning, busy) { do { managed = ModelUpdates.state(app); if (managedRunning || busy) delay(1500) } while (managedRunning || busy) }
    val update = ModelUpdates.pendingUpdate(managed)
    val model = ModelCatalog.entry(selected)
    val catalogPrefs = app.getSharedPreferences("model-catalog", 0)
    fun installedFor(role: String): Boolean = when (role) { "LANGUAGE" -> app.localModel.configured; "SPEECH" -> app.speech.model.isFile; else -> app.semantic.configured }

    SectionCard(stringResource(R.string.models_installed_title)) {
        Note(stringResource(R.string.models_installed_note))
        listOf("LANGUAGE", "SPEECH", "EMBEDDING").forEach { role ->
            val installedId = if (role == "LANGUAGE" && managed.source == "managed") "gemma4-e2b" else catalogPrefs.getString("installed-$role", null)
            val value = when {
                !installedFor(role) -> stringResource(R.string.ui_not_installed)
                ModelCatalog.entries.any { it.id == installedId } -> ModelCatalog.entry(installedId!!).name
                role == "LANGUAGE" -> BackendChoice.installedBundleSoc(app)?.let { stringResource(R.string.models_own_file_npu, it) } ?: stringResource(R.string.models_own_file)
                else -> stringResource(R.string.models_own_file)
            }
            val size = if (role == "LANGUAGE" && app.localModel.configured) " · %.1f GB".format(app.localModel.modelFile.length() / 1e9) else ""
            Column {
                Text(stringResource(roleNames.getValue(role)), style = Hf.type.rowTitle, color = Hf.colors.onSurface)
                Text(value + size, style = Hf.type.rowSubtitle, color = if (installedFor(role)) Hf.colors.onSurface else Hf.colors.muted)
                Text(stringResource(roleHelp.getValue(role)), style = Hf.type.rowSubtitle, color = Hf.colors.muted)
            }
        }
        if (update != null) SecondaryButton(stringResource(R.string.ui_install_published_gemma_update), { ModelUpdates.download(app, update) }, Modifier.fillMaxWidth(), enabled = !busy)
    }

    SectionCard(stringResource(R.string.models_get_title)) {
        ChoiceField(stringResource(R.string.ui_model), model, ModelCatalog.entries, { "${it.name} · ${app.getString(roleNames.getValue(it.role))}" }, { selected = it.id })
        Note(stringResource(R.string.models_choice_summary, model.release.size / 1_000_000, stringResource(model.description)))
        if (installedFor(model.role)) Note(stringResource(R.string.models_replaces))
        PrimaryButton(stringResource(R.string.models_download), { ModelCatalog.download(app, model.id) }, Modifier.fillMaxWidth(),
            enabled = !busy && !(managedRunning && selected == "gemma4-e2b"))
        if (managedRunning) SecondaryButton(stringResource(R.string.ui_pause_gemma_download), { ModelUpdates.cancel(app); ModelUpdates.suppressAutomaticDownload(app) })
        if (busy) SecondaryButton(stringResource(R.string.ui_pause_download), { androidx.work.WorkManager.getInstance(app).cancelUniqueWork(ModelCatalog.WORK) })
        if (busy && status.isNotBlank()) Banner(status)
        if (managedRunning && managed.status.isNotBlank()) Banner(managed.status)
        if (technical) {
            Note("${model.publisher} · ${model.license}")
            Note(stringResource(R.string.ui_sha_256_nrevision, model.release.sha256, model.release.commit))
            SecondaryButton(stringResource(R.string.ui_publisher_and_model_details), { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(model.source)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) })
            if (managed.source == "managed")
                Note(stringResource(R.string.ui_gemma_4_e2b_installed_revision_sha_256, managed.installed?.commit.toString(), managed.installed?.sha256.toString()))
            SecondaryButton(stringResource(R.string.ui_check_gemma_updates), { ModelUpdates.checkNow(app) }, enabled = !busy)
            if (!busy && status.isNotBlank()) Note(stringResource(R.string.models_last_message, status))
            if (!managedRunning && managed.status.isNotBlank()) Note(stringResource(R.string.models_last_message, managed.status))
            Note(stringResource(R.string.ui_downloads_wait_for_wi_fi_and_adequate))
        }
    }
}
