package com.hellfire.ass.notifications

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import com.hellfire.ass.R

/** Quiet ongoing progress notification for long work that is not a foreground service (restore, transcription). No names or content. */
object WorkProgress {
    private const val CHANNEL = "work-progress"
    const val RESTORE = 87
    const val ANALYSIS = 88

    /** [percent] null means indeterminate. */
    fun show(context: Context, id: Int, title: String, percent: Int? = null) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.work_progress_channel), NotificationManager.IMPORTANCE_LOW))
        manager.notify(id, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_hellfire).setContentTitle(title)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setProgress(100, (percent ?: 0).coerceIn(0, 100), percent == null).build())
    }

    fun clear(context: Context, id: Int) = context.getSystemService(NotificationManager::class.java).cancel(id)
}
