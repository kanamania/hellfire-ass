package com.hellfire.ass.ui.settings

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkManager
import com.hellfire.ass.sync.ServerDomain
import com.hellfire.ass.sync.WebSync
import com.hellfire.ass.sync.WebProjectionPolicy
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Settings › Web access: mirror records to the owner's own server (web/ in the repository). */
@Composable
fun WebAccessPage() {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    val manager = remember { WorkManager.getInstance(app) }
    val periodic by manager.getWorkInfosForUniqueWorkFlow(WebSync.PERIODIC).collectAsStateWithLifecycle(emptyList())
    val immediate by manager.getWorkInfosForUniqueWorkFlow(WebSync.NOW).collectAsStateWithLifecycle(emptyList())
    var server by remember { mutableStateOf<String?>(null) }
    var url by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf(ServerDomain.get(app)) }
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var last by remember { mutableLongStateOf(0L) }
    var refresh by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var selectionLoaded by remember { mutableStateOf(false) }
    var legacySelection by remember { mutableStateOf(false) }
    LaunchedEffect(periodic, immediate, refresh) {
        status = WebSync.readStatus(app); last = WebSync.lastSuccess(app)
        val config = withContext(Dispatchers.IO) { runCatching { app.secrets.read(WebSync.CONFIG) }.getOrNull() }
        server = config?.optString("url")
        if (!selectionLoaded) {
            selected = config?.let(WebProjectionPolicy::read).orEmpty()
            legacySelection = config != null && WebProjectionPolicy.read(config) == null
            selectionLoaded = true
        }
        if (url.isBlank()) url = server ?: domain.takeIf { it.isNotBlank() }?.let(ServerDomain::web).orEmpty()
    }
    fun act(work: suspend () -> String) {
        busy = true
        scope.launch {
            message = try { work() } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "That did not work." }
            busy = false; refresh++
        }
    }
    PushedPage(stringResource(R.string.ui_web_access), breadcrumb = "Settings") {
        message?.let { Banner(it, Tone.Info, null) }
        Note(stringResource(R.string.ui_choose_which_records_your_own_server))
        KvList(listOf("Status" to if (server == null) "Off" else status, "Server" to (server ?: "Not set"),
            "Last successful sync" to if (last == 0L) "Never" else Fmt.dayTime(last)))
        SectionCard("Choose what the server may copy") {
            Note(stringResource(R.string.ui_the_selected_records_are_sent_over))
            if (legacySelection) Note(stringResource(R.string.ui_web_uploads_are_paused_until_you_save))
            WebProjectionPolicy.labels.forEach { (kind, label) ->
                SwitchRow(label, kind in selected, { checked -> selected = if (checked) selected + kind else selected - kind })
            }
            Note(stringResource(R.string.ui_categories_selected_selecting_none, selected.size))
            Note(stringResource(R.string.ui_never_copied_by_this_mirror_security))
            Note(stringResource(R.string.ui_changing_the_selection_rebuilds_the))
            if (server != null) SecondaryButton(stringResource(R.string.ui_save_selection_and_rebuild_web_copy), {
                val choices = selected.toSet()
                act {
                    WebSync.select(app, choices); legacySelection = false
                    "Selection saved. Excluded server copies await deletion; check for a successful sync."
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && selectionLoaded)
        }
        SectionCard(stringResource(R.string.ui_server_domain)) {
            HfTextField(domain, { domain = it.trim() }, stringResource(R.string.ui_server_domain), supporting = stringResource(R.string.ui_server_domain_hint))
            PrimaryButton(stringResource(R.string.ui_server_domain_apply), {
                act {
                    val saved = ServerDomain.apply(app, domain)
                    domain = saved; url = ServerDomain.web(saved)
                    app.getString(R.string.ui_server_domain_applied, saved)
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && ServerDomain.parse(domain) != null)
            Note(stringResource(R.string.ui_server_domain_note))
        }
        SectionCard(if (server == null) "Connect your server" else "Change server") {
            HfTextField(url, { url = it }, stringResource(R.string.ui_server_address), supporting = stringResource(R.string.ui_https_address_of_your_hellfire_web))
            HfTextField(token, { token = it }, stringResource(R.string.ui_sync_token), password = true, supporting = stringResource(R.string.ui_sync_token_from_the_server_s_settings))
            PrimaryButton(if (server == null) "Save and turn on" else "Save", {
                val secret = token
                act {
                    withContext(Dispatchers.IO) { WebSync.enable(app, url, secret, selected.toSet()) }
                    token = ""; legacySelection = false; "Web access is on. Only your selected categories will be copied; check the sync result."
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && url.isNotBlank() && token.isNotBlank())
            Note(stringResource(R.string.ui_syncs_about_every_15_minutes_when_the))
        }
        if (server != null) SectionCard("Sync") {
            SecondaryButton(stringResource(R.string.ui_sync_now), { WebSync.now(app); message = UiLanguage.context(app).getString(R.string.ui_sync_queued) }, Modifier.fillMaxWidth(), enabled = !busy)
            SecondaryButton(stringResource(R.string.ui_rebuild_the_selected_web_copy), { act {
                withContext(Dispatchers.IO) { WebSync.mutex.withLock { app.secrets.remove(WebSync.STATE) } }
                WebSync.now(app); "The server copy will be replaced with a fresh copy of selected categories only."
            } }, Modifier.fillMaxWidth(), enabled = !busy)
            QuietButton(stringResource(R.string.ui_turn_off), { act { WebSync.disable(app, wipe = false); "Web access is off. The server keeps the copy from the last sync." } },
                Modifier.fillMaxWidth(), enabled = !busy)
            QuietButton(stringResource(R.string.ui_turn_off_and_delete_the_web_copy), { confirmWipe = true }, Modifier.fillMaxWidth(), enabled = !busy)
        }
    }
    if (confirmWipe) ConfirmDialog("Delete the web copy?", "This removes everything HellFire copied to your server and turns web access off. Nothing on this phone changes.",
        "Delete web copy", onConfirm = {
            confirmWipe = false
            act {
                try { WebSync.disable(app, wipe = true); "Web copy deleted and web access turned off." }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { "Could not reach the server, so nothing was deleted. Web access is still on." }
            }
        }, onDismiss = { confirmWipe = false }, destructive = true)
}
