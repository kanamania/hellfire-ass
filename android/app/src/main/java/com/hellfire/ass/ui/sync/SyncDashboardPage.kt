package com.hellfire.ass.ui.sync

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hellfire.ass.library.ContentKind
import com.hellfire.ass.library.LibraryRoutes
import com.hellfire.ass.sync.LibrarySync
import com.hellfire.ass.sync.WebSync
import com.hellfire.ass.sync.resolveConflict
import com.hellfire.ass.sync.saveLibraryPassphrase
import com.hellfire.ass.sync.syncQueue
import com.hellfire.ass.sync.SyncQueueRow
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SyncDashboardPage() {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val counts by remember { app.database.sync().counts() }.collectAsStateWithLifecycle(emptyList())
    val queueChanges by remember { app.database.sync().queueChanges() }.collectAsStateWithLifecycle(emptyList())
    var queue by remember { mutableStateOf(emptyList<SyncQueueRow>()) }
    val conflicts by remember { app.database.sync().openConflicts() }.collectAsStateWithLifecycle(emptyList())
    var status by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var wifi by remember { mutableStateOf(false) }
    var server by remember { mutableStateOf<String?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var hasPass by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var external by remember { mutableStateOf(emptyList<Pair<String, String>>()) }
    DisposableEffect(app) {
        val prefs = app.getSharedPreferences(LibrarySync.PREFS, android.content.Context.MODE_PRIVATE)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            status = LibrarySync.readStatus(app)
            paused = LibrarySync.isPaused(app)
            wifi = LibrarySync.wifiOnly(app)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    LaunchedEffect(queueChanges) { queue = syncQueue(app) }
    LaunchedEffect(counts, conflicts) {
        status = LibrarySync.readStatus(app)
        paused = LibrarySync.isPaused(app)
        wifi = LibrarySync.wifiOnly(app)
        withContext(Dispatchers.IO) {
            server = runCatching { app.secrets.read(WebSync.CONFIG)?.getString("url") }.getOrNull()
            hasPass = app.secrets.read(LibrarySync.PASS)?.optString("passphrase").orEmpty().length >= 12
            external = app.database.library().page(ContentKind.entries.map { it.name }, listOf("EXTERNAL"), false, Long.MAX_VALUE, "", 12)
                .map { it.id to it.name }
        }
    }
    PushedPage(stringResource(R.string.drawer_sync), breadcrumb = stringResource(R.string.ui_settings)) {
        message?.let { Banner(it, Tone.Info, null) }
        Note(stringResource(R.string.ui_drawer_and_share_captures_are_queued))
        KvList(listOf(
            "Web access" to (server ?: "Off"),
            "Library sync" to if (paused) "Paused" else status,
            "Passphrase" to if (hasPass) "Saved on this phone" else "Not set",
            "Network" to if (wifi) "Wi-Fi only" else "Any connection",
        ) + counts.map { it.state to it.count.toString() })
        if (server == null) SecondaryButton(stringResource(R.string.ui_web_access), { nav.push(Screen.WebAccess) }, Modifier.fillMaxWidth())
        SectionCard("Passphrase") {
            HfTextField(passphrase, { passphrase = it }, stringResource(R.string.ui_library_passphrase), password = true, supporting = stringResource(R.string.ui_at_least_12_characters_it_never_leaves))
            PrimaryButton(stringResource(R.string.ui_save_passphrase), {
                if (passphrase.length < 12) message = "Use at least 12 characters."
                else scope.launch {
                    try {
                        saveLibraryPassphrase(app, passphrase)
                        passphrase = ""
                        hasPass = true
                        LibrarySync.now(app)
                        message = "Passphrase verified and saved on this phone."
                    } catch (e: Exception) { message = e.message ?: "Could not verify the passphrase. The saved passphrase was kept." }
                }
            }, Modifier.fillMaxWidth(), enabled = passphrase.isNotBlank())
        }
        SectionCard("Queue") {
            SecondaryButton(if (paused) "Resume" else "Pause", {
                LibrarySync.setPaused(app, !paused)
                paused = !paused
                message = if (paused) "Library sync is paused." else "Library sync will continue."
            }, Modifier.fillMaxWidth())
            SecondaryButton(if (wifi) "Use any connection" else "Wi-Fi only", {
                LibrarySync.setWifiOnly(app, !wifi)
                wifi = !wifi
            }, Modifier.fillMaxWidth())
            SecondaryButton(stringResource(R.string.ui_sync_now_2), { LibrarySync.now(app); message = UiLanguage.context(app).getString(R.string.ui_library_sync_queued) }, Modifier.fillMaxWidth(), enabled = server != null && !paused)
        }
        if (queue.isNotEmpty()) SectionCard("Items waiting to sync") {
            queue.forEach { row ->
                val progress = if (row.bytesTotal > 0) " · ${row.bytesDone} / ${row.bytesTotal} bytes" else ""
                ListRow(row.label.ifBlank { row.entityType }, subtitle = row.state + progress + (row.error?.let { " · $it" } ?: ""))
            }
        }
        if (conflicts.isNotEmpty()) SectionCard("Conflicts") {
            Note(stringResource(R.string.ui_the_same_field_changed_on_two_devices))
            conflicts.forEach { conflict ->
                ListRow(conflict.entityType, subtitle = conflict.entityId)
                SecondaryButton(stringResource(R.string.ui_keep_this_phone_s_edit), {
                    scope.launch {
                        try { resolveConflict(app, conflict, true); message = UiLanguage.context(app).getString(R.string.ui_phone_edit_queued) }
                        catch (e: Exception) { message = e.message ?: "Could not resolve this conflict." }
                    }
                }, Modifier.fillMaxWidth())
                SecondaryButton(stringResource(R.string.ui_keep_the_other_device_s_edit), {
                    scope.launch {
                        try { resolveConflict(app, conflict, false); message = UiLanguage.context(app).getString(R.string.ui_other_device_s_edit_queued) }
                        catch (e: Exception) { message = e.message ?: "Could not resolve this conflict." }
                    }
                }, Modifier.fillMaxWidth())
            }
        }
        SectionCard("Discovered library") {
            Note(stringResource(R.string.ui_these_items_were_indexed_from_the))
            if (external.isEmpty()) Note(stringResource(R.string.ui_no_discovered_items_are_waiting))
            external.forEach { (id, name) ->
                ListRow(name, subtitle = stringResource(R.string.ui_not_synced), onClick = { nav.push(LibraryRoutes.mediaDetail(id)) })
                SecondaryButton(stringResource(R.string.ui_sync_original), {
                    scope.launch {
                        message = try {
                            withContext(Dispatchers.IO) { app.media.promote(id, true) }
                            LibrarySync.now(app)
                            "Queued the original for encrypted sync."
                        } catch (e: Exception) { e.message ?: "Could not copy that item." }
                    }
                }, Modifier.fillMaxWidth())
            }
        }
    }
}
