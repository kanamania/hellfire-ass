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
        Note("Choose which records your own server may copy for browser access. The phone remains authoritative; supported browser commands are validated here. Sending and posting money still require phone approval.")
        KvList(listOf("Status" to if (server == null) "Off" else status, "Server" to (server ?: "Not set"),
            "Last successful sync" to if (last == 0L) "Never" else Fmt.dayTime(last)))
        SectionCard("Choose what the server may copy") {
            Note("The selected records are sent over HTTPS and stored UNENCRYPTED in your server database and its backups. This is separate from the passphrase-encrypted library. Names and private message text can be readable by the server operator.")
            if (legacySelection) Note("Web uploads are paused until you save a category selection. Previously copied records remain on the server until a deletion sync succeeds.")
            WebProjectionPolicy.labels.forEach { (kind, label) ->
                SwitchRow(label, kind in selected, { checked -> selected = if (checked) selected + kind else selected - kind })
            }
            Note("${selected.size} categories selected. Selecting none removes the ordinary web copy on the next successful sync. Encrypted library sync has separate controls and is not changed here.")
            Note("Never copied by this mirror: security codes and content captured alongside them, recording originals, photos/video, passwords/tokens, models or search vectors. Excluded copies are deleted from the active server database on the next successful sync; server backups may retain older copies.")
            Note("Changing the selection rebuilds the ordinary web copy and clears pending browser commands/news choices. Records already applied on the phone and the encrypted library are preserved.")
            if (server != null) SecondaryButton("Save selection and rebuild web copy", {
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
            HfTextField(url, { url = it }, "Server address", supporting = "https:// address of your HellFire web site")
            HfTextField(token, { token = it }, "Sync token", password = true, supporting = "SYNC_TOKEN from the server’s settings")
            PrimaryButton(if (server == null) "Save and turn on" else "Save", {
                val secret = token
                act {
                    withContext(Dispatchers.IO) { WebSync.enable(app, url, secret, selected.toSet()) }
                    token = ""; legacySelection = false; "Web access is on. Only your selected categories will be copied; check the sync result."
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && url.isNotBlank() && token.isNotBlank())
            Note("Syncs about every 15 minutes when the phone is online and the battery is not low. Android may delay it.")
        }
        if (server != null) SectionCard("Sync") {
            SecondaryButton("Sync now", { WebSync.now(app); message = "Sync queued." }, Modifier.fillMaxWidth(), enabled = !busy)
            SecondaryButton("Rebuild the selected web copy", { act {
                withContext(Dispatchers.IO) { WebSync.mutex.withLock { app.secrets.remove(WebSync.STATE) } }
                WebSync.now(app); "The server copy will be replaced with a fresh copy of selected categories only."
            } }, Modifier.fillMaxWidth(), enabled = !busy)
            QuietButton(stringResource(R.string.ui_turn_off), { act { WebSync.disable(app, wipe = false); "Web access is off. The server keeps the copy from the last sync." } },
                Modifier.fillMaxWidth(), enabled = !busy)
            QuietButton("Turn off and delete the web copy…", { confirmWipe = true }, Modifier.fillMaxWidth(), enabled = !busy)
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
