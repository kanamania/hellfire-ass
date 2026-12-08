package com.hellfire.ass.insights

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.MainActivity
import com.hellfire.ass.R
import com.hellfire.ass.ui.UiLanguage
import kotlinx.coroutines.flow.first

/**
 * Focus rules. Messages from VIP people and payments over the owner's amount may pass quiet hours (a few a day at most).
 * Everything else stays out of the way and is listed in the next brief or catch-up. Does nothing until the owner sets a VIP or an amount.
 */
object VipAlerts {
    private const val KIND = "vip_alert"
    private const val DAILY_CAP = 4

    /** Run from the periodic maintenance. Checks what arrived since the last run and posts at most one notice. */
    suspend fun run(app: HellFireApp, now: Long = System.currentTimeMillis()) {
        val rules = PeopleRules.all(app)
        val threshold = PeopleRules.vipAmount(app)
        val prefs = app.getSharedPreferences(PeopleRules.PREFS, 0)
        val since = prefs.getLong("vip_checked", 0)
        prefs.edit().putLong("vip_checked", now).apply()
        if (since == 0L || (rules.none { it.value.vip } && threshold <= 0)) return
        val from = maxOf(since, now - 6 * 3_600_000L)
        val sw = UiLanguage.code == "sw"
        val aliases = loadAliases(app); val identities = loadIdentities(app)
        val interactions = if (rules.any { it.value.vip }) loadInteractions(app, from, now + 1) else emptyList()
        val payments = if (threshold > 0) app.database.finances().candidates().first()
            .map { (it.merchant ?: it.provider) to (it.amount to it.occurredAt) } else emptyList()
        val alerts = VipRules.pick(interactions, payments, aliases, identities, rules, threshold, from, now, sw)
        if (alerts.isEmpty() || !Interruptions.allow(app, KIND, DAILY_CAP, now, vip = true)) return
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("vip-alert", app.getString(R.string.vip_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(app, 79, Intent(app, MainActivity::class.java).setData(Uri.parse("hellfire://waiting")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify("vip-alert", 79, Notification.Builder(app, "vip-alert").setSmallIcon(R.drawable.ic_hellfire)
            .setContentTitle(app.getString(R.string.vip_title))
            .setContentText(alerts.first().text + if (alerts.size > 1) " · +${alerts.size - 1}" else "")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setContentIntent(open).setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, app.getString(R.string.vip_not_useful), Interruptions.notUsefulIntent(app, KIND, "vip-alert", 79)).build()).build())
        Interruptions.record(app, KIND, now)
    }
}
