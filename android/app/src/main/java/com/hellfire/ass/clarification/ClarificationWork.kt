package com.hellfire.ass.clarification

import android.app.*
import android.content.*
import android.net.Uri
import androidx.work.*
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.MainActivity
import com.hellfire.ass.R
import com.hellfire.ass.insights.Interruptions
import com.hellfire.ass.tasks.TaskAlerts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

object ClarificationWork {
    private const val NAME = "capture-clarification"
    const val CHANNEL = "capture-clarification"
    const val NOTICE = 81
    suspend fun refresh(app: HellFireApp) {
        val manager = app.getSystemService(NotificationManager::class.java)
        val existing = manager.activeNotifications.firstOrNull { it.tag == "clarifications" && it.id == NOTICE } ?: return
        val count = app.database.clarifications().open().count { it.notBefore <= System.currentTimeMillis() }
        if (count == 0) manager.cancel("clarifications", NOTICE)
        else manager.notify("clarifications", NOTICE, Notification.Builder.recoverBuilder(app, existing.notification)
            .setContentText(app.getString(R.string.clarify_notification_body, count)).setOnlyAlertOnce(true).build())
    }
    suspend fun schedule(app: HellFireApp, replace: Boolean = false, minimumDelay: Long = 0) {
        if (!Clarifications.enabled(app)) return
        val at = app.database.clarifications().next() ?: return
        val now = System.currentTimeMillis()
        val manager = WorkManager.getInstance(app)
        if (!replace) {
            val waiting = WorkQuery.Builder.fromUniqueWorkNames(listOf(NAME))
                .addStates(listOf(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)).build()
            if (manager.getWorkInfos(waiting).get().isNotEmpty()) return
        }
        val work = OneTimeWorkRequestBuilder<ClarificationWorker>()
            .setInitialDelay(maxOf(at - now, minimumDelay, 0), TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
        manager.enqueueUniqueWork(NAME, if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE, work).result.get()
    }
}

class ClarificationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as HellFireApp
        return try {
            Clarifications.reconcile(app)
            if (!Clarifications.enabled(app)) return Result.success()
            val now = System.currentTimeMillis()
            val questions = app.database.clarifications().due(now)
            if (questions.isNotEmpty()) {
                val manager = app.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(NotificationChannel(ClarificationWork.CHANNEL,
                    app.getString(R.string.clarify_channel), NotificationManager.IMPORTANCE_DEFAULT))
                val permitted = manager.areNotificationsEnabled() &&
                    manager.getNotificationChannel(ClarificationWork.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
                if (!permitted || !Interruptions.allow(app, "clarification", 6, now)) {
                    val quiet = TaskAlerts.quietUntil(now, app.getSharedPreferences("capture", 0).getBoolean("quiet_hours", true))
                    ClarificationWork.schedule(app, minimumDelay = maxOf(15 * 60_000L, (quiet ?: now) - now))
                    return Result.success()
                }
                val open = PendingIntent.getActivity(app, 81, Intent(app, MainActivity::class.java)
                    .setData(Uri.parse("hellfire://review")), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val visible = app.database.clarifications().open().filter { it.notBefore <= now }
                val later = PendingIntent.getBroadcast(app, 81, Intent(app, ClarificationLaterReceiver::class.java)
                    .setAction(ClarificationLaterReceiver.ACTION).putExtra("ids", visible.map { it.id }.take(100).toTypedArray()),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                manager.notify("clarifications", ClarificationWork.NOTICE,
                    Notification.Builder(app, ClarificationWork.CHANNEL).setSmallIcon(R.drawable.ic_hellfire)
                        .setContentTitle(app.getString(R.string.clarify_notification_title))
                        .setContentText(app.getString(R.string.clarify_notification_body, visible.size))
                        .setVisibility(Notification.VISIBILITY_SECRET).setOnlyAlertOnce(true).setAutoCancel(true)
                        .setContentIntent(open)
                        .addAction(Notification.Action.Builder(null, app.getString(R.string.clarify_open), open).build())
                        .addAction(Notification.Action.Builder(null, app.getString(R.string.clarify_later), later).build()).build())
                app.database.clarifications().notified(questions.map { it.id }, now)
                Interruptions.record(app, "clarification", now)
            }
            ClarificationWork.schedule(app)
            Result.success()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            com.hellfire.ass.Diagnostics.warn(e)
            runCatching { app.database.events().failure("clarification", "CLARIFICATION_DELIVERY_DELAYED") }
            Result.retry()
        }
    }
}

class ClarificationLaterReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val ids = intent.getStringArrayExtra("ids")?.take(100) ?: return
        val pending = goAsync()
        val app = context.applicationContext as HellFireApp
        app.captureScope.launch {
            try {
                val now = System.currentTimeMillis()
                ids.forEach { app.database.clarifications().defer(it, now + 30 * 60_000L, now) }
                context.getSystemService(NotificationManager::class.java).cancel("clarifications", ClarificationWork.NOTICE)
                ClarificationWork.schedule(app, replace = true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                com.hellfire.ass.Diagnostics.warn(e)
                runCatching { app.database.events().failure("clarification", "CLARIFICATION_SNOOZE_FAILED") }
            } finally { pending.finish() }
        }
    }
    companion object { const val ACTION = "com.hellfire.ass.CLARIFY_LATER" }
}
