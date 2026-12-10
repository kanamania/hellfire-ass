package com.hellfire.ass.ai

import android.content.Context
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import com.google.ai.edge.litertlm.*
import com.hellfire.ass.performance.BackendBenchmark
import com.hellfire.ass.performance.BackendChoice
import com.hellfire.ass.performance.BenchmarkPrompts
import com.hellfire.ass.performance.BenchmarkStore
import com.hellfire.ass.performance.DeviceProbe
import com.hellfire.ass.performance.ExecutionScheduler
import com.hellfire.ass.performance.ModelSlots
import com.hellfire.ass.performance.NpuBundles
import com.hellfire.ass.performance.OperatingProfile
import com.hellfire.ass.performance.PerfLog
import com.hellfire.ass.performance.WorkPriority
import com.hellfire.ass.performance.rolesToEvict
import com.hellfire.ass.performance.timedStage
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.HellFireApp
import java.io.FileNotFoundException

/** One bounded inference at a time. Each request releases its engine and conversation. */
class LocalModel(private val context: Context) {
    private val mutex = HeavyModelGate.mutex
    private var engine: Engine? = null
    private var engineKey: String? = null
    val modelFile get() = File(context.filesDir, "models/assistant.litertlm")
    val configured get() = modelFile.isFile

    suspend fun releaseCached() = mutex.withLock { closeCached() }

    /** Caller must already hold [HeavyModelGate]. */
    fun closeCached() {
        runCatching { engine?.close() }
        engine = null
        engineKey = null
        ModelSlots.drop("LANGUAGE")
    }
    suspend fun import(uri: Uri) = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeCached()
            modelFile.parentFile!!.mkdirs()
            val temp = File(modelFile.parentFile, "assistant.part")
            try {
                (context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Android could not open that file")).use { input -> temp.outputStream().use { output ->
                    val buffer = ByteArray(65536); var size = 0L
                    while (true) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); val n = input.read(buffer); if (n < 0) break
                        require(n > 0); size += n; require(size <= 12L * 1024 * 1024 * 1024); output.write(buffer, 0, n) }
                } }
                require(temp.length() in 1024..(12L * 1024 * 1024 * 1024)) { "Select a compatible .litertlm model" }
                java.nio.file.Files.move(temp.toPath(), modelFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                ModelUpdates.markImported(context)
                BackendChoice.setInstalledBundleSoc(context, NpuBundles.socFromFileName(displayName(uri)))
                BackendChoice.clearFailures(context)
                context.getSharedPreferences("model-catalog", 0).edit().remove("installed-LANGUAGE").apply()
            } finally { temp.delete() }
        }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()

    /** True when the runtime can open [file] on CPU. Used before a downloaded model replaces the current one. */
    suspend fun loads(file: File): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeCached()
            runCatching {
                Engine(EngineConfig(modelPath = file.path, backend = Backend.CPU(), cacheDir = context.cacheDir.path, maxNumTokens = 512)).use { it.initialize() }
            }.onFailure { Diagnostics.warn(it) }.isSuccess
        }
    }

    /** Atomically replaces the model with a verified file; a running inference finishes on the old one first. */
    suspend fun install(file: File) = withContext(Dispatchers.IO) {
        mutex.withLock {
            closeCached()
            modelFile.parentFile!!.mkdirs()
            java.nio.file.Files.move(file.toPath(), modelFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            BackendChoice.setInstalledBundleSoc(context, null)
        }
    }
    /** [priority] DEFERRED is for background work: it waits behind the owner's requests and never claims to be interactive. */
    suspend fun generate(prompt: String, gpu: Boolean = false, backend: String? = null, priority: WorkPriority = WorkPriority.INTERACTIVE, tools: List<ToolProvider> = emptyList()): ModelAnswer = withContext(Dispatchers.IO) {
        require(prompt.length <= 12_000) { "Input exceeds the local request limit" }
        val interactive = priority == WorkPriority.INTERACTIVE
        if (!interactive) ExecutionScheduler.awaitTurn(priority)
        if (interactive) ExecutionScheduler.noteWaiting(WorkPriority.INTERACTIVE)
        var waiting = interactive
        try {
            mutex.withLock {
                if (interactive) ExecutionScheduler.clearWaiting(WorkPriority.INTERACTIVE)
                waiting = false
                check(context.getSystemService(android.os.PowerManager::class.java).currentThermalStatus < android.os.PowerManager.THERMAL_STATUS_SEVERE) { "Device must cool before local inference" }
                check(configured) { "No local model imported. Core capture and finance still work." }
                val profile = OperatingProfile.of(DeviceProbe.signals(context).copy(foreground = true))
                val choice = backend ?: if (gpu) "GPU" else BackendChoice.choice(context)
                val fileKey = DeviceProbe.fileKey(modelFile)
                BackendChoice.settleInterruptedNpuLoad(context, fileKey)
                val automatic = backend == null && !gpu && choice == BackendChoice.AUTO
                val attempts = if (automatic && !profile.allowAccelerator) listOf("CPU")
                    else BackendChoice.attempts(choice, BackendChoice.blocker(context) == null, if (automatic || choice == "NPU") BackendChoice.failedFor(context, fileKey) else emptySet())
                releaseOthers("LANGUAGE", profile)
                val started = SystemClock.elapsedRealtime()
                var produced: Triple<String, String, List<ToolCall>>? = null
                for (name in attempts) { produced = infer(name, prompt, profile.reuseModels, tools); if (produced != null) break }
                val (text, used, calls) = produced ?: error("Local inference failed. Check the model and free memory.")
                val elapsed = SystemClock.elapsedRealtime() - started
                PerfLog.record("inference_ms", elapsed)
                PerfLog.record("inference_pss_kb", Debug.getPss())
                PerfLog.detail("inference_backend", used)
                ModelAnswer(text, elapsed, Debug.getPss(), used, calls)
            }
        } finally { if (waiting) ExecutionScheduler.clearWaiting(WorkPriority.INTERACTIVE) }
    }

    /** Owner-started only. Loads each usable backend once and times the replay prompts. Output text is discarded and never stored. */
    @OptIn(ExperimentalApi::class)
    suspend fun measureBackends(): List<BackendBenchmark> = withContext(Dispatchers.IO) {
        check(configured) { "No local model imported." }
        mutex.withLock {
            check(context.getSystemService(android.os.PowerManager::class.java).currentThermalStatus < android.os.PowerManager.THERMAL_STATUS_SEVERE) { "Device must cool before local inference" }
            val profile = OperatingProfile.of(DeviceProbe.signals(context).copy(foreground = true))
            releaseOthers("LANGUAGE", profile)
            val npuBlocker = BackendChoice.blocker(context)
            val results = mutableListOf<BackendBenchmark>()
            ExperimentalFlags.enableBenchmark = true
            try {
            for (name in DeviceProbe.litertBackends()) {
                if (name == "NPU" && npuBlocker != null) { results += BackendBenchmark(name, false, note = "skipped: ${npuBlocker.english}"); continue }
                closeCached()
                if (name == "NPU") BackendChoice.markNpuLoading(context, DeviceProbe.fileKey(modelFile))
                val batteryBefore = DeviceProbe.signals(context).batteryPercent
                val started = SystemClock.elapsedRealtime()
                results += try {
                    Engine(EngineConfig(modelPath = modelFile.path, backend = DeviceProbe.backend(context, name), cacheDir = context.cacheDir.path, maxNumTokens = 256)).use { probe ->
                        probe.initialize()
                        if (name == "NPU") BackendChoice.clearNpuLoading(context)
                        val loadMs = SystemClock.elapsedRealtime() - started
                        var firstMs: Long? = null
                        var rate: Double? = null
                        for (prompt in BenchmarkPrompts.replay) probe.createConversation(ConversationConfig(automaticToolCalling = false)).use { conversation ->
                            val sent = SystemClock.elapsedRealtime()
                            kotlinx.coroutines.runBlocking { conversation.sendMessageAsync(prompt).collect { if (firstMs == null) firstMs = SystemClock.elapsedRealtime() - sent } }
                            rate = rate ?: runCatching { conversation.getBenchmarkInfo().lastDecodeTokensPerSecond.takeIf { it > 0 } }.getOrNull()
                        }
                        BackendBenchmark(name, true, loadMs, firstMs, rate, Debug.getPss(), DeviceProbe.signals(context).batteryPercent - batteryBefore)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (error: Exception) { Diagnostics.warn(error); BackendBenchmark(name, false, note = "failed to load or run (${error.javaClass.simpleName})") }
                finally { if (name == "NPU") BackendChoice.clearNpuLoading(context) }
            }
            } finally { ExperimentalFlags.enableBenchmark = false }
            BenchmarkStore.save(context, BackendChoice.deviceSoc(), results)
            results
        }
    }

    private fun releaseOthers(keep: String, profile: OperatingProfile) {
        rolesToEvict(keep, ModelSlots.snapshot(), profile).forEach { role ->
            when (role) {
                "SPEECH" -> (context.applicationContext as? HellFireApp)?.speech?.closeCached()
                "EMBEDDING" -> (context.applicationContext as? HellFireApp)?.semantic?.closeCached()
                "SPEAKER" -> (context.applicationContext as? HellFireApp)?.speakers?.closeCached()
            }
        }
    }

    /** Returns null when [name] fails so the caller can fall back to CPU. Token budget stays 4096. */
    private fun infer(name: String, prompt: String, reuse: Boolean, tools: List<ToolProvider>): Triple<String, String, List<ToolCall>>? {
        val key = "${modelFile.path}:${DeviceProbe.fileKey(modelFile)}:$name"
        val opened = if (reuse && engineKey == key && engine?.isInitialized() == true) engine!! else {
            closeCached()
            val created = Engine(EngineConfig(modelPath = modelFile.path, backend = DeviceProbe.backend(context, name), cacheDir = context.cacheDir.path, maxNumTokens = 4096))
            if (name == "NPU") BackendChoice.markNpuLoading(context, DeviceProbe.fileKey(modelFile))
            val ready = runCatching { timedStage("language_load") { created.initialize() }; created }.also { if (name == "NPU") BackendChoice.clearNpuLoading(context) }.onFailure { runCatching { created.close() }; Diagnostics.warn(it); BackendChoice.recordFailure(context, name, DeviceProbe.fileKey(modelFile), it) }.getOrNull() ?: return null
            if (reuse) { engine = ready; engineKey = key; ModelSlots.mark("LANGUAGE") }
            ready
        }
        return try {
            // Tool calls are only returned, never executed here; the caller turns them into proposals.
            val reply = timedStage("language_infer") {
                opened.createConversation(ConversationConfig(tools = tools, automaticToolCalling = false)).use { it.sendMessage(prompt) }
            }
            if (!reuse) runCatching { opened.close() }
            Triple(reply.toString(), name, reply.toolCalls)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (engine === opened) closeCached() else runCatching { opened.close() }
            throw cancelled
        } catch (error: Exception) {
            if (engine === opened) closeCached() else runCatching { opened.close() }
            Diagnostics.warn(error)
            BackendChoice.recordFailure(context, name, DeviceProbe.fileKey(modelFile), error)
            null
        }
    }
    /** The owner removed the model: it is not downloaded again until they ask. */
    suspend fun remove() = withContext(Dispatchers.IO) {
        ModelUpdates.cancel(context)
        if (context.getSharedPreferences("model-catalog", 0).getString("target-role", "") == "LANGUAGE")
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork(ModelCatalog.WORK).result.get()
        mutex.withLock { closeCached(); modelFile.delete() }
        BackendChoice.setInstalledBundleSoc(context, null)
        ModelUpdates.markRemoved(context)
    }
}

data class ModelAnswer(val text: String, val elapsedMs: Long, val pssKb: Long, val backend: String, val toolCalls: List<ToolCall> = emptyList())

object HeavyModelGate { val mutex = Mutex() }
