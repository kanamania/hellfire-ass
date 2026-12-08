package com.hellfire.ass.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.MainActivity
import com.hellfire.ass.R
import com.hellfire.ass.insights.Interruptions
import java.time.Instant

/**
 * What another assistant may ask HellFire to do through App Functions. Nothing here writes owner data: a request is
 * checked with the owner's own command grammar, then waits as a notification. Tapping it (behind the app lock) fills
 * the Ask box, and the usual proposal card still needs the owner's confirmation.
 */
object ExternalRequests {
    /** App Functions exist from Android 16 (API 36); on older releases the service is never bound. */
    const val MIN_API = 36
    const val KIND = "external-request"
    const val DAILY_CAP = 10
    const val MAX_SNIPPETS = 5
    const val SNIPPET_CHARS = 240
    private const val CHANNEL = "external-request"

    fun supported(sdk: Int): Boolean = sdk >= MIN_API

    enum class Gate { OPEN, DEVICE_LOCKED, APP_LOCKED }

    /** A locked device refuses everything; reading data also needs the app lock off, because only the app UI can show the unlock prompt. */
    fun gate(deviceLocked: Boolean, appLockEnabled: Boolean, readsData: Boolean): Gate = when {
        deviceLocked -> Gate.DEVICE_LOCKED
        readsData && appLockEnabled -> Gate.APP_LOCKED
        else -> Gate.OPEN
    }

    private fun line(text: String) = text.replace(Regex("\\s+"), " ").trim()

    fun reminderUtterance(title: String, due: String?) = "remind me to " + listOfNotNull(line(title), due?.let(::line)?.takeIf(String::isNotEmpty)).joinToString(" ")

    fun memoryUtterance(subject: String?, note: String) = "remember " + (subject?.let(::line)?.takeIf(String::isNotEmpty) ?: "Note").replace(":", " ") + ": " + line(note)

    fun cashUtterance(description: String, amountTzs: Long, income: Boolean) =
        (if (income) "log income " else "log cash ") + line(description).replace(";", " ") + " " + amountTzs

    /** Parses with the same grammar as typing to Ask, so secrets, limits and time rules apply unchanged. Throws IllegalArgumentException with an agent-readable reason. */
    fun command(utterance: String, now: Instant): OwnerCommand =
        requireNotNull(AssistantCommands.parse(utterance, now)) { "That request could not be understood as a reminder, note or cash entry." }

    fun reminder(title: String, due: String?, now: Instant): OwnerCommand.Remind =
        command(reminderUtterance(title, due), now) as? OwnerCommand.Remind ?: throw IllegalArgumentException("Give a short title and when it is due.")

    fun memory(subject: String?, note: String, now: Instant): OwnerCommand.Remember =
        command(memoryUtterance(subject, note), now) as? OwnerCommand.Remember ?: throw IllegalArgumentException("Give a note to remember.")

    fun cash(description: String, amountTzs: Long, income: Boolean, now: Instant): OwnerCommand.Cash {
        require(amountTzs in 1..1_000_000_000_000L) { "The amount must be a whole number of shillings above zero." }
        val parsed = command(cashUtterance(description, amountTzs, income), now) as? OwnerCommand.Cash
        require(parsed != null && parsed.items.size == 1 && parsed.items[0].second == amountTzs) { "Give one description and one amount." }
        return parsed
    }

    /** A search is a question: anything that reads as a command is refused so this cannot become a side-effect path. */
    fun requireQuestion(query: String, now: Instant) {
        require(query.trim().length in 2..300) { "Use 2 to 300 characters." }
        val command = try { AssistantCommands.parse(query, now) } catch (_: IllegalArgumentException) { Unit }
        require(command == null) { "That is an instruction, not a question. Use a propose function instead." }
    }

    fun snippets(evidence: List<EvidencePassage>): List<String> =
        evidence.take(MAX_SNIPPETS).map { line(it.label + ": " + it.text).take(SNIPPET_CHARS) }

    /** Posts the generic notification that carries the request to the owner's Ask box. False when notifications are off or the daily cap is reached. */
    fun notify(app: HellFireApp, utterance: String, now: Long = System.currentTimeMillis()): Boolean {
        val manager = app.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled() || !Interruptions.allow(app, KIND, DAILY_CAP, now, vip = true)) return false
        manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.external_request_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val id = utterance.hashCode()
        val open = PendingIntent.getActivity(app, id, Intent(app, MainActivity::class.java)
            .setData(Uri.parse("hellfire://ask").buildUpon().appendQueryParameter("draft", utterance.take(2000)).build()),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(KIND, id, Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_hellfire)
            .setContentTitle(app.getString(R.string.external_request_title))
            .setContentText(app.getString(R.string.external_request_text))
            .setVisibility(Notification.VISIBILITY_SECRET).setContentIntent(open).setAutoCancel(true).build())
        Interruptions.record(app, KIND, now)
        return true
    }
}
