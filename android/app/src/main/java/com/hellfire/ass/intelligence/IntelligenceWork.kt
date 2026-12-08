package com.hellfire.ass.intelligence

import com.hellfire.ass.R
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.library.ContentKind
import com.hellfire.ass.library.JobDao
import com.hellfire.ass.library.ProcessingJob
import com.hellfire.ass.library.StorageMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit
import com.hellfire.ass.library.JobState
import com.hellfire.ass.performance.ExecutionScheduler
import com.hellfire.ass.performance.WorkPriority

object QueueStep {
    suspend fun run(jobs: JobDao, job: ProcessingJob, token: String, now: Long, work: suspend () -> Unit): String = try {
        work()
        "completed"
    } catch (cancelled: CancellationException) {
        withContext(kotlinx.coroutines.NonCancellable) { jobs.unclaim(job.id, token, now) }
        throw cancelled
    } catch (error: Throwable) {
        jobs.fail(job.id, (error.message ?: "failed").take(200), now + 60_000, 3, now)
        "failed"
    }
}

object IntelligenceWork {
    const val NAME = "intelligence-queue"

    fun constraints(prefs: IntelligencePrefs): Constraints {
        val builder = Constraints.Builder().setRequiresBatteryNotLow(true)
        if (prefs.storageNotLow) builder.setRequiresStorageNotLow(true)
        if (prefs.chargingOnly) builder.setRequiresCharging(true)
        if (prefs.idlePreference) builder.setRequiresDeviceIdle(true)
        return builder.build()
    }

    suspend fun schedule(context: Context) = withContext(Dispatchers.IO) {
        if (context.getSharedPreferences("media", 0).getBoolean("analysis_paused", false)) return@withContext
        val prefs = IntelligencePrefs(context)
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.KEEP, request(prefs)).result.get()
        Unit
    }

    suspend fun recover(app: HellFireApp) {
        app.database.jobs().normalizeLegacy()
        app.database.jobs().recoverType(ContentEngine.JOB, System.currentTimeMillis(), 3, System.currentTimeMillis())
        val refs = app.database.library().segmentThumbs().map { java.io.File(it).name }.toSet()
        java.io.File(app.filesDir, "intelligence-thumbs").deleteRecursively()
        java.io.File(app.cacheDir, "intelligence-thumbs").listFiles()?.filter { it.name !in refs }?.forEach { it.delete() }
        enqueueMissing(app, 10)
        schedule(app)
    }

    suspend fun enqueueMissing(app: HellFireApp, limit: Int) {
        val now = System.currentTimeMillis()
        val items = app.database.library().unqueued(ContentEngine.JOB, Long.MAX_VALUE, "", limit)
        for (item in items) app.database.jobs().enqueue(ContentEngine.newJob(item.id, now))
    }

    private fun request(prefs: IntelligencePrefs) = OneTimeWorkRequestBuilder<IntelligenceWorker>()
        .setConstraints(constraints(prefs))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()

    fun snapshot(context: Context): DeviceSnapshot {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val percent = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val thermal = context.getSystemService(PowerManager::class.java).currentThermalStatus
        return DeviceSnapshot(
            status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            percent, thermal, context.filesDir.usableSpace < 256L * 1024 * 1024,
        )
    }
}

class IntelligenceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as HellFireApp
        if (app.getSharedPreferences("media", 0).getBoolean("analysis_paused", false)) return@withContext Result.success()
        val prefs = IntelligencePrefs(app)
        val blocked = DeviceGate.blockReason(prefs.policy(), IntelligenceWork.snapshot(app))
        if (blocked != null) return@withContext Result.retry()
        app.database.jobs().normalizeLegacy()
        app.database.jobs().recoverType(ContentEngine.JOB, System.currentTimeMillis() - 30 * 60_000, 3, System.currentTimeMillis())
        IntelligenceWork.enqueueMissing(app, 5)
        val engine = ContentEngine(app)
        try {
        var ran = 0
        var pending = false
        while (ran < prefs.maxConcurrent) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (ExecutionScheduler.shouldYield(WorkPriority.DEFERRED) ||
                DeviceGate.blockReason(prefs.policy(), IntelligenceWork.snapshot(app)) != null) {
                pending = true
                break
            }
            val token = UUID.randomUUID().toString()
            val job = app.database.jobs().claim(token, System.currentTimeMillis(), ContentEngine.JOB) ?: break
            val item = job.itemId?.let { app.database.library().item(it) }
            if (item == null) {
                app.database.jobs().complete(job.id, token, System.currentTimeMillis())
                continue
            }
            val outcome = QueueStep.run(app.database.jobs(), job, token, System.currentTimeMillis()) {
                val checkpoint = AnalysisCheckpoint.decode(job.checkpoint)
                val (finished, next) = engine.step(item, checkpoint)
                val now = System.currentTimeMillis()
                if (finished) {
                    app.database.jobs().complete(job.id, token, now)
                    if (item.storage == StorageMode.MANAGED.name) app.database.media().state(item.id, "INDEXED", null)
                }
                else {
                    item.durationMs?.takeIf { it > 0 }?.let { total ->
                        com.hellfire.ass.notifications.WorkProgress.show(app, com.hellfire.ass.notifications.WorkProgress.ANALYSIS,
                            app.getString(R.string.work_analysing_media), ((if (next.phase == "audio") next.audioDoneMs else next.doneMs) * 100 / total).toInt())
                    }
                    app.database.jobs().checkpoint(job.id, token, JobState.PROCESSING.name, (next.doneMs.coerceAtLeast(1)).toDouble() / 1000.0, next.encode(), now)
                    app.database.jobs().release(job.id, token, now)
                    pending = true
                }
            }
            if (outcome == "failed") pending = true
            ran++
        }
        // Drain both the existing queue and older, as-yet undiscovered items on subsequent bounded runs.
        pending = pending || app.database.jobs().runnable(ContentEngine.JOB) > 0 ||
            app.database.library().unqueued(ContentEngine.JOB, Long.MAX_VALUE, "", 1).isNotEmpty()
        if (pending) {
            WorkManager.getInstance(app).enqueueUniqueWork(IntelligenceWork.NAME, ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<IntelligenceWorker>().setInitialDelay(30, TimeUnit.SECONDS).setConstraints(IntelligenceWork.constraints(prefs))
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build())
        }
        Result.success()
        } finally { engine.close(); com.hellfire.ass.notifications.WorkProgress.clear(app, com.hellfire.ass.notifications.WorkProgress.ANALYSIS) }
    }
}
