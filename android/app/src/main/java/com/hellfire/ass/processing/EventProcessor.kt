package com.hellfire.ass.processing

import com.hellfire.ass.data.EventDao
import com.hellfire.ass.security.PayloadCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import com.hellfire.ass.Diagnostics

class EventProcessor(private val dao: EventDao,
    private val collectFinance: suspend (String, Long, String, String) -> Unit = { _, _, _, _ -> },
    private val collectTask: suspend (String, Long, String, Boolean) -> Unit = { _, _, _, _ -> },
    private val collectMissedCall: suspend (String, Long, String) -> Unit = { _, _, _ -> },
    private val clarify: suspend (com.hellfire.ass.data.SourceEvent, String) -> Unit = { _, _ -> },
    /** (event id, time, sender, text) of readable, non-security content; the reference finder keeps labelled numbers from it. */
    private val collectReferences: suspend (String, Long, String, String) -> Unit = { _, _, _, _ -> },
    private val cipher: () -> PayloadCipher) {
    suspend fun drain() {
        while (true) {
            val batch = dao.pending()
            if (batch.isEmpty()) return
            for (event in batch) {
                currentCoroutineContext().ensureActive()
                val enabled = event.source != "android_notification" || dao.processEnabled(event.packageName) != false
                if (!enabled) {
                    dao.finish(event.id, "CAPTURE_ONLY", null, null, System.currentTimeMillis())
                    continue
                }
                try {
                    val label = when {
                        event.source == "device_calendar" -> "CALENDAR_SNAPSHOT" // Already scheduled; do not extract duplicate tasks or payments.
                        event.securitySensitive -> "SECURITY_REDACTED"
                        !event.contentAvailable -> "CONTENT_UNAVAILABLE"
                        // The removal is retained as evidence; its content was already processed when posted.
                        event.kind == "REMOVED" -> "REMOVAL_RECORD"
                        else -> {
                            val payload = JSONObject(cipher().decrypt(event.encryptedPayload).toString(Charsets.UTF_8))
                            val fields = payload.getJSONObject("fields")
                            val text = listOf("title", "text", "big_text", "text_lines", "sub_text", "messages")
                                .flatMap { name -> fields.optJSONArray(name)?.let { array ->
                                    (0 until array.length()).map { array.optString(it) }
                                }.orEmpty() }.joinToString("\n")
                            if (event.kind != "REMOVED" && event.source !in com.hellfire.ass.memory.ReferenceSources.skipped)
                                collectReferences(event.id, event.occurredAt, com.hellfire.ass.memory.ReferenceSources.sender(fields, event.packageName), text)
                            val label = RuleClassifier.classify(text, fields.optJSONArray("category")?.optString(0), event.source)
                            if (event.source !in setOf("owner_share", "owner_memory", "owner_clarification", "owner_command", "owner_skill_use") && label == "FINANCE_CANDIDATE") collectFinance(event.id, event.occurredAt,
                                fields.optJSONArray("sender_hint")?.join(" ").orEmpty() + " " + event.packageName, text.replace("\"", ""))
                            if (event.source !in setOf("owner_share", "owner_memory", "owner_clarification", "owner_command", "owner_skill_use") && label != "PROMOTION_CANDIDATE" && label != "SYSTEM" &&
                                payload.optJSONObject("provenance")?.optString("recorded_time_known") != "false" && event.source != "media_summary")
                                collectTask(event.id, event.occurredAt, text, event.kind == "OUTGOING")
                            if (event.source == "android_notification" && event.kind != "OUTGOING")
                                MissedCalls.caller(fields.optJSONArray("category")?.optString(0), fields.optJSONArray("title")?.optString(0).orEmpty(),
                                    fields.optJSONArray("text")?.optString(0).orEmpty())?.let { collectMissedCall(event.id, event.occurredAt, it) }
                            label
                        }
                    }
                    clarify(event, label)
                    dao.finish(event.id, "DONE", label, null, System.currentTimeMillis())
                } catch (e: CancellationException) { throw e }
                catch (caught: Exception) { Diagnostics.warn(caught);
                    dao.finish(event.id, "FAILED", null, "PAYLOAD_OR_KEY_UNAVAILABLE", System.currentTimeMillis())
                }
            }
        }
    }
}
