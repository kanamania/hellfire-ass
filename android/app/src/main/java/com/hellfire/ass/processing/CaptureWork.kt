package com.hellfire.ass.processing

import android.content.Context
import androidx.work.*
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.sms.SmsCaptureSettings
import com.hellfire.ass.sms.SmsSyncWorker
import com.hellfire.ass.memory.SemanticIndexWork
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.communications.CommunicationWork
import com.hellfire.ass.insights.CaptureGaps
import com.hellfire.ass.media.MediaWork
import com.hellfire.ass.tasks.TaskScheduler

object CaptureWork {
    private val scheduling = Mutex()

    suspend fun process(context: Context) = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            val queued = WorkQuery.Builder.fromUniqueWorkNames(listOf("process-events"))
                .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)).build()
            // Keep one queued drain. A running drain needs a successor in case it
            // has already read its last empty batch when a new event commits.
            if (manager.getWorkInfos(queued).get().isEmpty()) {
                manager.enqueueUniqueWork("process-events", ExistingWorkPolicy.APPEND_OR_REPLACE,
                    OneTimeWorkRequestBuilder<ProcessEventsWorker>()
                        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS).build()).result.get()
            }
        }
        Unit
    }

    suspend fun recover(context: Context) = withContext(Dispatchers.IO) {
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("capture-maintenance", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CaptureMaintenanceWorker>(15, TimeUnit.MINUTES).build()).result.get()
        process(context)
        if ((context.applicationContext as HellFireApp).semantic.configured) SemanticIndexWork.schedule(context)
        Unit
    }
}

class ProcessEventsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as HellFireApp
        try {
            EventProcessor(app.database.events(), { id, at, sender, text ->
                    app.finances.collect(id, at, sender, text)
                    com.hellfire.ass.finance.AutoPost.consider(app, id, sender)
                }, { id, time, text, outgoing ->
                    if (outgoing || !com.hellfire.ass.finance.GepgBill.collect(app, id, time, text)) TaskScheduler.collect(app, id, time, text, outgoing)
                },
                { id, time, caller -> TaskScheduler.missedCall(app, id, time, caller) },
                { event, label -> com.hellfire.ass.clarification.Clarifications.collect(app, event, label) },
                { id, at, sender, text -> if (com.hellfire.ass.memory.ReferenceBook.enabled(app)) app.references.collect(id, at, sender, text) }) { app.cipher }.drain()
            com.hellfire.ass.clarification.Clarifications.reconcile(app)
            com.hellfire.ass.clarification.ClarificationWork.schedule(app)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (caught: Exception) { Diagnostics.warn(caught); Result.retry() }
    }
}

class CaptureMaintenanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            TaskScheduler.restore(applicationContext as HellFireApp)
            com.hellfire.ass.assistant.AssistantCommands.recover(applicationContext as HellFireApp)
            CaptureWork.process(applicationContext)
            CommunicationWork.schedule(applicationContext)
            com.hellfire.ass.clarification.Clarifications.reconcile(applicationContext as HellFireApp)
            com.hellfire.ass.clarification.ClarificationWork.schedule(applicationContext as HellFireApp)
            if (SmsCaptureSettings.enabled(applicationContext)) SmsSyncWorker.schedule(applicationContext)
            // A failed health check must not stop the maintenance above from counting as done.
            runCatching { MediaWork.pump(applicationContext as HellFireApp) }
                .onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }
            runCatching { (applicationContext as HellFireApp).let { app -> CaptureGaps.report(app, CaptureGaps.check(app)) } }
                .onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }
            runCatching { com.hellfire.ass.insights.VipAlerts.run(applicationContext as HellFireApp) }
                .onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }
            runCatching { com.hellfire.ass.data.Retention.daily(applicationContext as HellFireApp) }
                .onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (caught: Exception) { Diagnostics.warn(caught); Result.retry() }
    }
}
