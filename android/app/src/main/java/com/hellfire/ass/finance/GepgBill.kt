package com.hellfire.ass.finance

import com.hellfire.ass.HellFireApp
import com.hellfire.ass.events.NotificationNormalizer
import com.hellfire.ass.tasks.AssistantTask
import com.hellfire.ass.tasks.TaskTime
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** A bill announced by a GePG control number. It only proposes a bill reminder for the owner to confirm; nothing is created or paid. */
data class GepgNotice(val controlNumber: String, val amount: Long, val dueAt: Long)

object GepgBill {
    private val control = Regex("(?i)\\b(?:control\\s*(?:no\\.?|number|namba)|namba\\s+ya\\s+(?:control|malipo|kumbukumbu))[\\s:#.-]*([0-9]{12})\\b")
    private val amount = Regex("(?i)\\b(?:TZS|TShs?|Tsh)\\.?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)")
    private val payWords = Regex("(?i)\\b(pay|payable|bill|due|lipa|kulipa|ankara|kabla)\\b")
    private val paidWords = Regex("(?i)\\b(paid|received|successful(?:ly)?|umelipa|imelipwa|malipo yamepokelewa|imefanikiwa)\\b")
    private val date = Regex("\\b(?:([0-9]{4})-([0-9]{2})-([0-9]{2})|([0-9]{1,2})[/.-]([0-9]{1,2})[/.-]([0-9]{4}))\\b")
    private const val DEFAULT_DAYS = 3L

    fun parse(text: String, sourceTime: Long): GepgNotice? {
        if (paidWords.containsMatchIn(text) || !payWords.containsMatchIn(text)) return null
        val number = control.find(text)?.groupValues?.get(1) ?: return null
        val shillings = amount.find(text)?.groupValues?.get(1)?.let { runCatching { Money.tzsRounded(it) }.getOrNull() } ?: return null
        val day = date.find(text)?.let { m ->
            runCatching {
                if (m.groupValues[1].isNotEmpty()) LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
                else LocalDate.of(m.groupValues[6].toInt(), m.groupValues[5].toInt(), m.groupValues[4].toInt())
            }.getOrNull()
        } ?: Instant.ofEpochMilli(sourceTime).atZone(TaskTime.zone).toLocalDate().plusDays(DEFAULT_DAYS)
        return GepgNotice(number, shillings, day.atTime(9, 0).atZone(TaskTime.zone).toInstant().toEpochMilli())
    }

    /** Inserts a bill for review. Returns true when the message was a GePG bill notice, so the generic task reader skips it. */
    suspend fun collect(app: HellFireApp, sourceId: String, sourceTime: Long, text: String): Boolean {
        val notice = parse(text, sourceTime) ?: return false
        val now = System.currentTimeMillis()
        if (!TaskTime.reviewable(notice.dueAt, now)) return true
        app.database.tasks().insert(AssistantTask(NotificationNormalizer.sha256("gepg:${notice.controlNumber}"), sourceId,
            "Pay bill, control number ${notice.controlNumber} (${Money.display(notice.amount).uppercase(Locale.ROOT)})", notice.dueAt, party = "OWNER",
            evidence = text.take(300), createdAt = now, updatedAt = now, direction = "I_OWE", amount = notice.amount, kind = "BILL"))
        return true
    }
}
