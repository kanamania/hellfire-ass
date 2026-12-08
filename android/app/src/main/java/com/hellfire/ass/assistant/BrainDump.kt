package com.hellfire.ass.assistant

import com.hellfire.ass.finance.CashParser
import com.hellfire.ass.insights.ExpiryFinder
import com.hellfire.ass.tasks.TaskExtractor
import com.hellfire.ass.tasks.TaskTime
import java.time.Instant

/**
 * One spoken or typed dump ("brain dump: pay Juma tomorrow, passport expires 3 March 2027, nimelipa bodaboda 3000") split into
 * clauses and read by the existing command, task, cash and expiry readers. Nothing is saved here: every item is a normal
 * owner command for the grouped review sheet, and a clause with no usable time or amount is listed as needing detail.
 */
object BrainDump {
    private val prefix = Regex("(?is)^(?:brain\\s?dump|mawazo(?:\\s+yangu)?)\\s*[:,-]?\\s+(.+)$")
    private val titles = Regex("(?i)\\b(dr|mr|mrs|ms|prof)\\.")
    private val verbs = "remind|nikumbushe|kumbuka|remember|note|nimelipa|nimepokea|log|pay|lipa|call|piga|nunua|buy|tuma|send|andika|email|paid|spent|received"
    private val split = Regex("(?i)[;\\n]+|,\\s+|\\.(?=\\s|$)|\\s+(?:kisha|halafu|then|and then)\\s+|\\s+(?:na|and)\\s+(?=(?:$verbs)\\b)")
    private val paid = Regex("(?is)^(?:paid|spent|bought|nililipa|nimenunua|nimetumia)\\s+(.+)$")
    private val received = Regex("(?is)^received\\s+(.+)$")
    private val note = Regex("(?is)^(?:note(?: that)?|andika)\\s*:?\\s+(.+)$")

    data class Result(val items: List<OwnerCommand>, val needsDetail: List<String>)

    /** The dump text when [query] starts with "brain dump" or "mawazo", otherwise null. */
    fun text(query: String): String? = prefix.find(query.trim())?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    fun clauses(text: String): List<String> = text.replace(titles, "$1\u0001").split(split)
        .map { it.replace('\u0001', '.').trim().trim(',', '.', ' ') }.filter { it.length >= 3 }

    fun parse(text: String, now: Long): Result {
        val items = mutableListOf<OwnerCommand>(); val left = mutableListOf<String>()
        val today = Instant.ofEpochMilli(now).atZone(TaskTime.zone).toLocalDate()
        for (clause in clauses(text.take(2000)).take(12)) {
            val command = try { AssistantCommands.parse(clause, Instant.ofEpochMilli(now)) } catch (e: IllegalArgumentException) { left += clause; continue }
            when {
                command is OwnerCommand.Remind || command is OwnerCommand.Remember || command is OwnerCommand.Cash -> items += command
                command != null -> left += clause // drafts, template and task actions belong in Ask, one at a time
                paid.containsMatchIn(clause) && runCatching { CashParser.parse(paid.find(clause)!!.groupValues[1]) }.getOrNull() != null ->
                    items += OwnerCommand.Cash(clause, CashParser.parse(paid.find(clause)!!.groupValues[1]), now)
                received.containsMatchIn(clause) && runCatching { CashParser.parseIncome(received.find(clause)!!.groupValues[1]) }.getOrNull() != null ->
                    items += OwnerCommand.Cash(clause, CashParser.parseIncome(received.find(clause)!!.groupValues[1]), now, "INCOME")
                note.containsMatchIn(clause) -> items += note.find(clause)!!.groupValues[1].trim().let { OwnerCommand.Remember(clause, "Note", it) }
                else -> {
                    val expiry = ExpiryFinder.find(clause, today).firstOrNull()
                    val due = TaskExtractor.extract(clause, now, outgoing = true, requireCommitment = false)?.dueAt
                    when {
                        expiry != null -> {
                            val on = ExpiryFinder.remindOn(expiry.date, today).atTime(9, 0).atZone(TaskTime.zone).toInstant().toEpochMilli()
                            items += OwnerCommand.Remind(clause, "Renew ${expiry.label ?: clause.take(60)} · expires ${expiry.date}", on)
                        }
                        due != null && due >= now - 60_000 -> AssistantCommands.stripWhen(clause).takeIf { it.isNotEmpty() && it.length <= 300 }
                            ?.let { items += OwnerCommand.Remind(clause, it, due) } ?: run { left += clause }
                        else -> left += clause
                    }
                }
            }
        }
        return Result(items, left)
    }
}
