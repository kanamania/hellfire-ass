package com.hellfire.ass.finance

import com.hellfire.ass.tasks.TaskTime
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

/** Today's posted cash lines and unnamed Lipa numbers, from lists the caller already loaded. */
object CashCheckIn {
    data class Lines(val expenses: List<String>, val unknownMerchants: List<String>)

    fun lines(
        entries: List<LedgerEntry>,
        reviews: List<FinanceCandidate>,
        aliases: List<MerchantAlias>,
        now: Long,
        zone: ZoneId = TaskTime.zone,
    ): Lines {
        val day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val expenses = entries.filter { entry ->
            entry.kind in setOf("EXPENSE", "FEE") && entry.reversesId == null && entry.occurredAt in start until end
        }.sortedBy { it.occurredAt }.map { entry ->
            "${entry.description} · ${Money.display(abs(entry.amount))}"
        }
        val known = aliases.map { it.provider to it.number }.toSet()
        val unknown = reviews.filter { candidate ->
            val number = candidate.merchant
            candidate.state == "REVIEW" && !number.isNullOrBlank() && (candidate.provider to number) !in known
        }.distinctBy { it.provider to it.merchant }.map { "${it.provider} · ${it.merchant}" }
        return Lines(expenses, unknown)
    }

    /** A chosen category applies to every item. The default "Other" uses the item words, so bodaboda and chakula are not both Other. */
    fun categoryFor(description: String, chosen: String): String {
        if (!chosen.equals("Other", ignoreCase = true)) return chosen
        val text = description.lowercase()
        return when {
            Regex("\\b(bodaboda|taxi|dala|bus|transport)\\b").containsMatchIn(text) -> "Transport"
            Regex("\\b(chakula|food|lunch|dinner|grocer(?:y|ies))\\b").containsMatchIn(text) -> "Food"
            Regex("\\b(mafuta|fuel|petrol)\\b").containsMatchIn(text) -> "Fuel"
            else -> chosen
        }
    }
}
