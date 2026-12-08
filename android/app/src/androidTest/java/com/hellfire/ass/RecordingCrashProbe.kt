package com.hellfire.ass

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import com.hellfire.ass.audio.MicrophoneService
import com.hellfire.ass.audio.MicrophoneStatus
import com.hellfire.ass.media.ChunkedMedia
import com.hellfire.ass.security.AppLock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID

/** Optional instrumentation-only probe; no exported service, production backdoor or normal-suite fake pass. */
object RecordingCrashProbe {
    private const val MARKER = "recording-crash-probe.json"
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun run(runner: AndroidJUnitRunner, phase: String) = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HellFireApp
        val report = JSONObject().put("phase", phase).put("status", "BLOCKED").put("synthetic_fixture", true)
            .put("evidence_class", "emulator_attempt").put("physical_device_tested", false)
        try {
            check(BuildConfig.EMULATOR_BUILD && app.packageName == "com.hellfire.ass.emulator") { "Only the isolated emulator package is allowed" }
            check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.HARDWARE.contains("goldfish")) { "An emulator is required" }
            withTimeout(30_000) { app.storageStatus.first { it == "READY" } }
            check(!AppLock.enabled(app)) { "Unlock/prepare the isolated fixture normally; the probe never bypasses app lock" }
            when (phase) {
                "setup" -> setup(runner, app, report)
                "recover" -> recover(app, report)
                else -> error("Unsupported recording crash phase")
            }
        } catch (e: TimeoutCancellationException) {
            report.put("reason", "Timed out waiting for a complete authenticated recording chunk or host interruption; no recovery pass is claimed")
        } catch (e: Exception) {
            report.put("reason", e.message?.take(250) ?: "Recording crash probe failed")
        }
        runner.finish(if (report.optString("status") == "PASS") Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putString("recording_crash_report", report.toString()) })
    }

    private suspend fun setup(runner: AndroidJUnitRunner, app: HellFireApp, report: JSONObject) {
        check(app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Microphone permission is missing" }
        check(app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) { "Recording notifications are blocked" }
        val before = app.media.directory.listFiles().orEmpty().map { it.name }.toSet()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            scenario.onActivity { activity ->
                check(MicrophoneService.requestStart(activity, Intent(activity, MicrophoneService::class.java)
                    .setAction(MicrophoneService.ACTION_START).putExtra("monitoring", true).putExtra("notice", true)
                    .putExtra("participants", "Synthetic emulator recording crash fixture").putExtra("queue", false))) { "Visible recording was not allowed" }
            }
            withTimeout(15_000) { MicrophoneStatus.active.first { it } }
            check(app.getSystemService(NotificationManager::class.java).activeNotifications.any { it.id == 41 }) { "Recording notice is not visible" }
            val marker = withTimeout(90_000) {
                var ready: JSONObject? = null
                while (ready == null) {
                    check(MicrophoneStatus.busy.value) { "Recording stopped before committing an authenticated chunk" }
                    val file = app.media.directory.listFiles().orEmpty().firstOrNull { it.name !in before && it.extension == "hfm" &&
                        it.length() >= ChunkedMedia.HEADER + 4 + ChunkedMedia.CHUNK + 29 }
                    ready = file?.let { firstChunk(it, app) }
                    if (ready == null) delay(200)
                }
                requireNotNull(ready)
            }
            File(app.noBackupFilesDir, MARKER).writeText(marker.toString())
            runner.sendStatus(10, Bundle().apply {
                putString("recording_crash_state", "READY")
                putString("fixture_id", marker.getString("id"))
            })
            // The guarded host harness kills this process while the real FGS/encoder remains active.
            withTimeout(180_000) { while (true) delay(1000) }
        } finally {
            scenario.onActivity { it.startService(Intent(it, MicrophoneService::class.java).setAction(MicrophoneService.ACTION_STOP)) }
            scenario.close()
        }
    }

    private fun firstChunk(file: File, app: HellFireApp): JSONObject? = runCatching {
        RandomAccessFile(file, "r").use { input ->
            val magic = ByteArray(9); input.readFully(magic)
            check(magic.toString(Charsets.US_ASCII) == "HFAMEDIA2")
            val id = UUID(input.readLong(), input.readLong()).toString()
            check(file.nameWithoutExtension == id && input.readInt() == 0 && input.readInt() == ChunkedMedia.CHUNK)
            input.readLong()
            val size = input.readInt(); check(size == ChunkedMedia.CHUNK)
            val encrypted = ByteArray(size + 29); input.readFully(encrypted)
            val plain = app.cipher.decrypt(encrypted, ChunkedMedia.aad(id, 0, size))
            try {
                check((plain[0].toInt() and 255) == 255 && (plain[1].toInt() and 0xF6) == 0xF0) { "The committed original is not AAC ADTS" }
                JSONObject().put("id", id).put("first_chunk_sha256", hash(plain)).put("committed_bytes", size)
            } finally { plain.fill(0) }
        }
    }.getOrNull()

    private suspend fun recover(app: HellFireApp, report: JSONObject) {
        val marker = JSONObject(File(app.noBackupFilesDir, MARKER).readText())
        val id = marker.getString("id"); UUID.fromString(id)
        check(!MicrophoneStatus.busy.value) { "Another recording is active; recovery was not attempted" }
        app.media.recover()
        val item = requireNotNull(app.database.media().item(id)) { "No recovered item with the fixture ID; inspect recovery/deduplication before retrying" }
        check(item.state == "INTERRUPTED_RETAINED" && item.mime == "audio/aac") { "Recovery did not retain an interrupted AAC original" }
        ChunkedMedia.Reader(app.media.file(id), app.cipher, id).use { reader ->
            check(!reader.pcm && reader.size >= ChunkedMedia.CHUNK)
            val plain = ByteArray(ChunkedMedia.CHUNK)
            try {
                check(reader.readAt(0, plain, 0, plain.size) == plain.size)
                check(hash(plain) == marker.getString("first_chunk_sha256")) { "Authenticated original bytes differ after process death" }
            } finally { plain.fill(0) }
            report.put("authenticated_bytes_retained", reader.size)
        }
        report.put("status", "PASS").put("evidence_class", "emulator_tested").put("actual_microphone_fgs", true)
            .put("fixture_id", id).put("first_authenticated_chunk_preserved", true)
            .put("limits", "Emulated audio/codec only. Uncommitted tail may be lost; this is process death, not power-loss, OEM survival or real-world audio quality evidence.")
    }
}
