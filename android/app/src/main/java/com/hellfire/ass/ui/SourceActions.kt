package com.hellfire.ass.ui

import androidx.compose.ui.res.stringResource
import com.hellfire.ass.R

import androidx.compose.foundation.layout.*
import androidx.room.withTransaction
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hellfire.ass.memory.MemoryItem
import com.hellfire.ass.ui.components.*
import com.hellfire.ass.ui.tasks.*
import com.hellfire.ass.ui.theme.Hf
import kotlinx.coroutines.*
import java.util.UUID
import com.hellfire.ass.events.NotificationNormalizer
import com.hellfire.ass.events.NotificationSnapshot

@Composable
fun SourceActions(sourceId: String, evidence: String) {
    val app = LocalEnv.current.app
    val scope = rememberCoroutineScope()
    var note by rememberSaveable { mutableStateOf(false) }
    var task by rememberSaveable { mutableStateOf(false) }
    var cloud by remember { mutableStateOf(false) }
    var subject by rememberPrivateDraft("source-$sourceId-subject")
    var quote by rememberPrivateDraft("source-$sourceId-quote", evidence.take(4000))
    var result by remember { mutableStateOf<String?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton(stringResource(R.string.ui_remember_this), { note = true })
        SecondaryButton(stringResource(R.string.ui_create_task), { task = true })
        SecondaryButton(stringResource(R.string.ui_preview_cloud_question), { cloud = true })
    }
    result?.let { Note(it) }
    if (note) HfBottomSheet({ note = false }) {
        Text(stringResource(R.string.ui_remember_this), style = Hf.type.cardTitle, color = Hf.colors.onSurface)
        HfTextField(subject, { subject = it }, stringResource(R.string.ui_person_or_subject))
        HfTextField(quote, { quote = it }, stringResource(R.string.ui_source_excerpt), singleLine = false, minLines = 3)
        Note(stringResource(R.string.ui_choose_an_exact_passage_from_the_source))
        PrimaryButton(stringResource(R.string.ui_save_memory), {
            scope.launch {
                result = try { withContext(Dispatchers.IO) {
                    val source = requireNotNull(app.database.events().find(sourceId))
                    require(source.contentAvailable && !source.securitySensitive)
                    require(quote.isNotBlank() && evidence.contains(quote) && subject.isNotBlank())
                    val safeSubject = NotificationNormalizer.normalize(NotificationSnapshot("subject", "owner.memory", 0, 0, fields = mapOf("text" to listOf(subject))), app.packageName)!!
                    require(!safeSubject.securitySensitive && !safeSubject.contentRedacted) { "Remove authentication codes from the subject." }
                    val now = System.currentTimeMillis()
                    app.database.withTransaction {
                    app.database.memory().insert(MemoryItem(UUID.randomUUID().toString(), sourceId, subject.trim().take(200), quote, "SOURCE_EXCERPT", 100, now, now))
                    if (subject.trim().length >= 2) app.skills.suggest("Remember: $subject", "GUIDANCE", subject.trim().take(200), quote, "You saved this source excerpt for future reference. Review whether it should guide related answers.", sourceId)
                    }
                    PrivateDrafts.write(app, "source-$sourceId-subject", ""); PrivateDrafts.write(app, "source-$sourceId-quote", "")
                }; note = false; "Memory saved with its source." }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { "Not saved. Select an exact excerpt and enter a subject." }
            }
        }, Modifier.fillMaxWidth(), enabled = subject.isNotBlank() && quote.isNotBlank())
    }
    if (task) TaskEditSheet(TaskDraft(null, evidence.take(300), System.currentTimeMillis() + 3_600_000, "OWNER", sourceId = sourceId)) { result = it; task = false }
    if (cloud) PersonalEvidenceSheet(sourceId) { cloud = false }
}
