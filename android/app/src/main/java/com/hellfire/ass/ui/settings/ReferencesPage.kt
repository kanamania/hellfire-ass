package com.hellfire.ass.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.R
import com.hellfire.ass.memory.*
import com.hellfire.ass.security.AppLock
import com.hellfire.ass.security.confirmReveal
import com.hellfire.ass.ui.*
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.money.ChipPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reference numbers found in captured messages. Values are masked; showing one needs a fresh biometric or device PIN. */
@Composable
fun ReferencesPage() {
    val app = LocalEnv.current.app
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current as? ComponentActivity
    var refresh by remember { mutableIntStateOf(0) }
    var items by remember { mutableStateOf<List<ReferenceItem>>(emptyList()) }
    var on by remember { mutableStateOf(ReferenceBook.enabled(app)) }
    val shown = remember { mutableStateMapOf<String, String>() }
    var editing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ReferenceItem?>(null) }
    var deletingAll by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) { items = withContext(Dispatchers.IO) { app.database.references().all() } }
    DisposableEffect(Unit) { onDispose { shown.clear() } }
    fun change(work: suspend () -> Unit) { scope.launch {
        try { withContext(Dispatchers.IO) { work() }; refresh++ } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (caught: Exception) { Diagnostics.warn(caught); message = context.getString(R.string.ref_error) }
    } }
    PushedPage(stringResource(R.string.ref_title), breadcrumb = stringResource(R.string.ui_settings)) {
        message?.let { Banner(it) }
        Note(stringResource(R.string.ref_note))
        SwitchRow(stringResource(R.string.ref_enable), on, { value ->
            on = value
            app.getSharedPreferences(ReferenceBook.PREFS, 0).edit().putBoolean(ReferenceBook.ENABLED, value).apply()
            if (value) ReferenceBackfill.reset(app)
        }, subtitle = stringResource(R.string.ref_enable_note))
        if (items.isEmpty()) Note(stringResource(R.string.ref_empty))
        items.forEach { item ->
            val label = RefLabel.valueOf(item.label)
            SectionCard(label.title(context)) {
                Text(shown[item.id] ?: ReferenceBook.mask(item.tail))
                Note(stringResource(R.string.ref_from, item.origin.ifBlank { "-" }, Fmt.dayTime(item.lastSeen)) + " · " + stringResource(R.string.ref_first_seen, Fmt.dayTime(item.firstSeen)))
                if (shown[item.id] == null) QuietButton(stringResource(R.string.ref_reveal), {
                    if (activity != null) AppLock.confirmReveal(activity, activity.getString(R.string.ref_auth_title), activity.getString(R.string.ref_auth_description),
                        onSuccess = { scope.launch { shown[item.id] = withContext(Dispatchers.IO) { app.references.read(item) } } },
                        onError = { message = it })
                }) else QuietButton(stringResource(R.string.ref_hide), { shown.remove(item.id) })
                SecondaryButton(stringResource(R.string.ref_original), { nav.push(Screen.Source, item.sourceId) })
                SecondaryButton(stringResource(R.string.ref_change_label), { editing = if (editing == item.id) null else item.id })
                if (editing == item.id) ChipPicker(RefLabel.entries.map { it.name }, item.label, { RefLabel.valueOf(it).title(context) }) { chosen ->
                    editing = null; change { app.references.relabel(item.id, RefLabel.valueOf(chosen)) }
                }
                SecondaryButton(stringResource(R.string.ref_delete), { deleting = item })
            }
        }
        if (items.isNotEmpty()) SecondaryButton(stringResource(R.string.ref_delete_all), { deletingAll = true })
    }
    deleting?.let { item -> ConfirmDialog(stringResource(R.string.ref_delete), stringResource(R.string.ref_delete_confirm), stringResource(R.string.ref_delete), {
        deleting = null; shown.remove(item.id); change { app.database.references().delete(item.id) } }, { deleting = null }, destructive = true) }
    if (deletingAll) ConfirmDialog(stringResource(R.string.ref_delete_all), stringResource(R.string.ref_delete_all_confirm), stringResource(R.string.ref_delete_all), {
        deletingAll = false; shown.clear(); change { app.database.references().deleteAll() } }, { deletingAll = false }, destructive = true)
}
