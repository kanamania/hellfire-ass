package com.hellfire.ass.ui

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.work.WorkManager
import com.google.android.gms.auth.api.identity.Identity
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.security.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID
import com.hellfire.ass.Diagnostics

@Composable
fun DriveBackupScreen(app: HellFireApp) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val manager = remember { WorkManager.getInstance(app) }
    val daily by manager.getWorkInfosForUniqueWorkFlow(DriveBackupWork.DAILY).collectAsStateWithLifecycle(emptyList())
    val immediate by manager.getWorkInfosForUniqueWorkFlow(DriveBackupWork.NOW).collectAsStateWithLifecycle(emptyList())
    var account by rememberSaveable { mutableStateOf("") }
    var token by remember { mutableStateOf<String?>(null) }
    var passphrase by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(false) }
    var dailyAccount by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var keep by remember { mutableStateOf(DriveBackupWork.DEFAULT_KEEP) }
    var message by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var snapshots by remember { mutableStateOf(emptyList<DriveSnapshot>()) }
    var restore by remember { mutableStateOf<DriveSnapshot?>(null) }
    LaunchedEffect(daily, immediate) {
        status = DriveBackupWork.readStatus(app)
        try {
            val config = withContext(Dispatchers.IO) { app.secrets.read(DriveBackupWork.CONFIG) }
            enabled = config?.optBoolean("enabled") == true
            dailyAccount = config?.optString("account").orEmpty()
            if (config != null) keep = config.optInt("keep", DriveBackupWork.DEFAULT_KEEP)
            if (account.isBlank()) account = config?.optString("account").orEmpty()
        } catch (caught: Exception) { Diagnostics.warn(caught); message = UiLanguage.context(app).getString(R.string.ui_saved_drive_settings_unavailable) }
    }
    fun authorized(result: com.google.android.gms.auth.api.identity.AuthorizationResult) {
        try {
            token = DriveAuthorization.token(result)
            message = "Google Drive authorized. Enter a passphrase to enable daily uploads, or find backups to restore."
        } catch (caught: Exception) { Diagnostics.warn(caught); token = null; message = UiLanguage.context(app).getString(R.string.ui_google_drive_access_was_not_granted) }
        busy = false
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        try {
            if (result.resultCode == Activity.RESULT_OK) authorized(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data))
            else { busy = false; token = null; message = UiLanguage.context(app).getString(R.string.ui_google_drive_connection_cancelled) }
        } catch (caught: Exception) { Diagnostics.warn(caught); busy = false; token = null; message = UiLanguage.context(app).getString(R.string.ui_google_authorization_failed_check) }
    }
    val chooser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val email = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        if (result.resultCode == Activity.RESULT_OK && !email.isNullOrBlank()) {
            account = email; token = null; snapshots = emptyList(); busy = true
            scope.launch {
                try {
                    val authorization = withContext(Dispatchers.IO) { DriveAuthorization.authorize(app, email) }
                    if (authorization.hasResolution()) consent.launch(IntentSenderRequest.Builder(requireNotNull(authorization.pendingIntent)).build())
                    else authorized(authorization)
                } catch (e: CancellationException) { busy = false; throw e }
                catch (caught: Exception) { Diagnostics.warn(caught); busy = false; message = UiLanguage.context(app).getString(R.string.ui_google_authorization_failed_check_play) }
            }
        } else message = "Google account selection cancelled."
    }
    Text(stringResource(R.string.ui_daily_google_drive_backup), style = MaterialTheme.typography.titleLarge)
    Text(if (enabled) "Daily backups enabled for $dailyAccount" else "Daily backups disabled")
    Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Text(stringResource(R.string.ui_after_you_enable_backups_hellfire))
    Text(stringResource(R.string.ui_keep_the_newest_backups_on_drive))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in listOf(3, 7, 14, 0)) FilterChip(selected = keep == option, enabled = !busy, onClick = {
            keep = option
            scope.launch {
                message = try {
                    withContext(Dispatchers.IO) { DriveBackupWork.setKeep(app, option) }
                    if (option == 0) "All backups are kept. Delete old ones in Drive when storage runs low."
                    else "After each confirmed upload, HellFire deletes its own older backups beyond the newest $option."
                } catch (e: CancellationException) { throw e }
                catch (caught: Exception) { Diagnostics.warn(caught); "Could not save the retention setting." }
            }
        }, label = { Text(if (option == 0) "All" else "$option") })
    }
    Text(stringResource(R.string.ui_the_backup_passphrase_is_saved))
    Text(stringResource(R.string.ui_google_account, account.ifBlank { "not connected" }))
    OutlinedButton(enabled = !busy, onClick = {
        try { chooser.launch(AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), null, null, null, null)) }
        catch (caught: Exception) { Diagnostics.warn(caught); message = UiLanguage.context(app).getString(R.string.ui_google_account_chooser_unavailable) }
    }) { Text(stringResource(R.string.ui_connect_reconnect_google_drive)) }
    OutlinedTextField(passphrase, { passphrase = it }, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.ui_drive_backup_restore_passphrase_12)) },
        singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
    Button(enabled = !busy && token != null && account.isNotBlank() && passphrase.length in 12..1024, onClick = {
        val secret = passphrase; passphrase = ""; busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    app.secrets.save(DriveBackupWork.CONFIG, JSONObject().put("account", account).put("passphrase", secret)
                        .put("enabled", true).put("generation", UUID.randomUUID().toString()).put("keep", keep))
                    DriveBackupWork.schedule(app); DriveBackupWork.now(app)
                }
                enabled = true; dailyAccount = account; message = "Daily backups enabled. First backup queued under Wi-Fi, battery and storage conditions."
            } catch (e: CancellationException) { throw e }
            catch (caught: Exception) { Diagnostics.warn(caught); message = UiLanguage.context(app).getString(R.string.ui_could_not_enable_daily_backups_check) }
            finally { busy = false }
        }
    }) { Text(stringResource(R.string.ui_enable_daily_encrypted_backups)) }
    if (enabled) {
        OutlinedButton(enabled = !busy, onClick = { DriveBackupWork.now(app); message = UiLanguage.context(app).getString(R.string.ui_backup_queued_under_wi_fi_battery_and) }) { Text(stringResource(R.string.ui_back_up_now)) }
        TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        app.secrets.remove(DriveBackupWork.CONFIG); DriveBackupWork.stop(app)
                        DriveBackupWork.status(app, "Daily backups disabled; existing Drive backups retained")
                    }
                    enabled = false; status = DriveBackupWork.readStatus(app)
                    message = "Daily uploads stopped and saved passphrase removed. Existing Drive files retained."
                } catch (e: CancellationException) { throw e }
                catch (caught: Exception) { Diagnostics.warn(caught); message = UiLanguage.context(app).getString(R.string.ui_could_not_disable_backup_try_again) }
                finally { busy = false }
            }
        }) { Text(stringResource(R.string.ui_disable_daily_backups)) }
    }
    OutlinedButton(enabled = !busy && token != null, onClick = {
        busy = true; snapshots = emptyList()
        scope.launch {
            try {
                snapshots = withContext(Dispatchers.IO) { GoogleDriveBackup().list(requireNotNull(token)) }
                message = if (snapshots.isEmpty()) "No HellFire backups found for this Google account and app registration." else "Showing up to 100 newest backups. Select one to restore."
            } catch (e: CancellationException) { throw e }
            catch (_: DriveReconnectRequired) { token = null; message = UiLanguage.context(app).getString(R.string.ui_reconnect_google_drive_to_list_backups) }
            catch (caught: Exception) { Diagnostics.warn(caught); message = UiLanguage.context(app).getString(R.string.ui_could_not_list_drive_backups_check) }
            finally { busy = false; status = DriveBackupWork.readStatus(app) }
        }
    }) { Text(stringResource(R.string.ui_find_google_drive_backups_to_restore)) }
    Text(stringResource(R.string.ui_restore_needs_an_empty_installation))
    snapshots.forEach { snapshot ->
        Text(stringResource(R.string.ui_n_mib, snapshot.name, snapshot.createdAt, snapshot.size / (1024 * 1024)))
        OutlinedButton(enabled = !busy && passphrase.length in 12..1024, onClick = { restore = snapshot }) { Text(stringResource(R.string.ui_restore, snapshot.createdAt)) }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    restore?.let { selected ->
        AlertDialog(onDismissRequest = { restore = null }, title = { Text(stringResource(R.string.ui_restore_google_drive_backup)) },
            text = { Text(stringResource(R.string.ui_restore_using_the_entered_passphrase, selected.name)) },
            confirmButton = { TextButton(onClick = {
                restore = null; busy = true
                val password = passphrase.toCharArray(); passphrase = ""
                scope.launch {
                    val file = File(app.noBackupFilesDir, "drive-restore-${UUID.randomUUID()}.hfb")
                    val extra = mutableListOf<File>()
                    try {
                        val report = withContext(Dispatchers.IO) {
                            DriveBackupWork.mutex.withLock {
                                PortableBackup(app).checkRestoreAllowed()
                                val coroutine = currentCoroutineContext()
                                val drive = GoogleDriveBackup()
                                drive.download(selected, file, requireNotNull(token)) { coroutine.ensureActive() }
                                val files = mutableListOf(file)
                                val missing = PortableBackup(app).catalog(file, password.copyOf()).filter { it.action == BackupAction.OMITTED }.map { it.contentHash }.toMutableSet()
                                val older = snapshots.filter { it.id != selected.id && it.createdAt <= selected.createdAt }.sortedByDescending { it.createdAt }
                                for (olderSnapshot in older) {
                                    if (missing.isEmpty()) break
                                    val parent = File(app.noBackupFilesDir, "drive-parent-${UUID.randomUUID()}.hfb")
                                    extra += parent
                                    files += parent
                                    drive.download(olderSnapshot, parent, requireNotNull(token)) { coroutine.ensureActive() }
                                    val covered = PortableBackup(app).catalog(parent, password.copyOf())
                                    missing.removeAll(covered.filter { it.action == BackupAction.INCLUDE || it.action == BackupAction.DEDUPE }.map { it.contentHash }.toSet())
                                }
                                val report = PortableBackup(app).restore(file, password, files.drop(1))
                                files.drop(1).forEach { it.delete() }
                                report
                            }
                        }
                        message = "Backup authenticated and restored (${report.restoredOriginals} originals)." +
                            (if (report.missing.isEmpty()) "" else " ${report.missing.size} item(s) had no original in the archive and were restored as records marked missing.") +
                            " Regrant permissions and reconnect accounts as needed."
                    } catch (e: CancellationException) { throw e }
                    catch (_: DriveReconnectRequired) { token = null; message = UiLanguage.context(app).getString(R.string.ui_reconnect_google_drive_and_try_restore) }
                    catch (caught: Exception) { Diagnostics.warn(caught); message = UiLanguage.context(app).getString(R.string.ui_restore_failed_check_passphrase_empty) }
                    finally { password.fill('\u0000'); file.delete(); extra.forEach { it.delete() }; busy = false }
                }
            }) { Text(stringResource(R.string.ui_download_and_restore)) } },
            dismissButton = { TextButton(onClick = { restore = null }) { Text(stringResource(R.string.ui_cancel)) } })
    }
}
