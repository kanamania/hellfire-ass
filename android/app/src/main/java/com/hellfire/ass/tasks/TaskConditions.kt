package com.hellfire.ass.tasks

import com.hellfire.ass.insights.DebtBalance
import com.hellfire.ass.insights.Handles
import com.hellfire.ass.insights.Interaction
import com.hellfire.ass.communications.CommunicationMessage
import com.hellfire.ass.HellFireApp
import java.util.Base64
import java.util.Locale

/**
 * "Remind me Friday if Juma hasn't paid" / "nikumbushe ijumaa kama Juma hajalipa". The reminder fires as usual unless,
 * by then, a specific linked commitment is resolved. Person-wide balances and unrelated replies cannot prove that.
 * When the intended commitment cannot be linked unambiguously, it reminds anyway.
 */
object TaskConditions {
    private val english = Regex("(?i)\\s*,?\\s*\\b(?:if|unless)\\s+(\\p{L}{2,})\\s+(?:still\\s+)?(?:hasn't|has not|hasnt|haven't|didn't|did not|doesn't|does not)\\s+" +
        "(?:yet\\s+)?(paid|pay|replied|reply|responded|respond|answered|answer|written|written back|called back)\\b(?:\\s+(?:me|back|yet))*")
    private val swahili = Regex("(?i)\\s*,?\\s*\\bkama\\s+(\\p{L}{2,})\\s+(?:bado\\s+)?(hajalipa|hajanilipa|hajarudisha|hajajibu|hajanijibu|hajaniandikia)\\b")

    data class Parsed(val rest: String, val condition: String?)
    // "when I get to Kariakoo", "once I arrive at the office", "nikifika Kariakoo" (owner Priority 3, audit HF-064).
    private val arriveEnglish = Regex("(?i)\\s*,?\\s*\\b(?:when|once|as soon as)\\s+i\\s+(?:get|arrive|reach|am)\\s+(?:to\\s+|at\\s+|in\\s+)?(?:the\\s+)?([\\p{L}\\p{N}' -]{2,40}?)\\s*$")
    private val arriveSwahili = Regex("(?i)\\s*,?\\s*\\bnikifika\\s+(?:kwa\\s+|kwenye\\s+|pale\\s+)?([\\p{L}\\p{N}' -]{2,40}?)\\s*$")
    fun arrival(condition: String?) = condition?.startsWith("ARRIVE:") == true || condition?.startsWith("ARRIVED:") == true

    fun parse(text: String): Parsed {
        (arriveEnglish.find(text) ?: arriveSwahili.find(text))?.let { m ->
            return Parsed(text.removeRange(m.range).trim(), "ARRIVE:${m.groupValues[1].trim().lowercase(Locale.ROOT)}")
        }
        english.find(text)?.let { m ->
            val kind = if (m.groupValues[2].startsWith("pa")) "DEBT_UNPAID" else "NO_REPLY"
            return Parsed(text.removeRange(m.range).trim(), "$kind:${m.groupValues[1].lowercase(Locale.ROOT)}")
        }
        swahili.find(text)?.let { m ->
            val kind = if (m.groupValues[2].contains("lipa") || m.groupValues[2] == "hajarudisha") "DEBT_UNPAID" else "NO_REPLY"
            return Parsed(text.removeRange(m.range).trim(), "$kind:${m.groupValues[1].lowercase(Locale.ROOT)}")
        }
        return Parsed(text, null)
    }

    fun describe(condition: String): String {
        if (condition.startsWith("ARRIVE:")) return "when you arrive at " + condition.substringAfter('|', condition.substringAfter(':')).replaceFirstChar(Char::titlecase)
        decode(condition, "NO_REPLY_ID", 4)?.let { return "only if ${it[3].replaceFirstChar(Char::titlecase)} has not replied to the linked email" }
        decode(condition, "DEBT_TASK", 2)?.let { return "only if the linked payment commitment with ${it[1].replaceFirstChar(Char::titlecase)} is still open" }
        val (kind, name) = condition.split(':', limit = 2).let { it[0] to it.getOrElse(1) { "" }.replaceFirstChar(Char::titlecase) }
        return (if (kind == "DEBT_UNPAID") "only if $name still hasn't paid you back" else "only if $name still hasn't replied") +
            " (if no specific agreement can be linked, HellFire will remind you rather than assume it is resolved)"
    }

    private fun words(text: String) = Regex("\\p{L}+").findAll(text.lowercase(Locale.ROOT)).map { it.value }.toSet()

    private fun encode(kind: String, vararg fields: String): String = kind + ":" + fields.joinToString(".") {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8))
    }
    private fun decode(condition: String, kind: String, count: Int): List<String>? {
        if (!condition.startsWith("$kind:")) return null
        return runCatching { condition.substringAfter(':').split('.').map {
            Base64.getUrlDecoder().decode(it).toString(Charsets.UTF_8)
        }.takeIf { it.size == count && it.all(String::isNotBlank) } }.getOrNull()
    }

    /** Explicit targets are also usable by the contextual assistant when the owner selected a particular record. */
    fun replyTo(accountId: String, externalId: String, senderHandle: String, name: String): String {
        require(accountId.isNotBlank() && externalId.isNotBlank() && Handles.person(senderHandle) && name.isNotBlank())
        return encode("NO_REPLY_ID", accountId, externalId, senderHandle, name)
    }
    fun paymentCommitment(taskId: String, name: String): String {
        require(taskId.isNotBlank() && name.isNotBlank())
        return encode("DEBT_TASK", taskId, name)
    }
    fun paymentTaskId(condition: String): String? = decode(condition, "DEBT_TASK", 2)?.first()

    /** Database-only binding, safe to call before a command's mutation transaction; no scheduling or sends. */
    suspend fun bindForApproval(app: HellFireApp, condition: String?, taskId: String?, now: Long): String? {
        if (condition == null || condition.substringBefore(':') !in setOf("NO_REPLY", "DEBT_UNPAID")) return condition
        return bind(condition,
            if (condition.startsWith("NO_REPLY:")) app.database.communications().messagesIn(now - 14 * 86_400_000L, now + 1) else emptyList(),
            if (condition.startsWith("DEBT_UNPAID:")) app.database.tasks().active().filter { it.id != taskId } else emptyList(),
            com.hellfire.ass.insights.loadAliases(app), com.hellfire.ass.insights.loadIdentities(app), now)
    }

    /** Bind once at approval, never reinterpret a person's name against whichever conversation is latest at fire time. */
    fun bind(condition: String, messages: List<CommunicationMessage>, tasks: List<AssistantTask>,
        aliases: Map<String, String>, identities: Map<String, String>, now: Long): String {
        val kind = condition.substringBefore(':')
        if (kind !in setOf("NO_REPLY", "DEBT_UNPAID")) return condition
        val name = condition.substringAfter(':')
        val handles = aliases.filter { name in words(it.value) }.keys.filter(Handles::person)
        // A first name shared by two saved people does not identify either of them.
        val people = handles.map { identities[it] ?: it }.toSet()
        if (people.size != 1) return condition
        if (kind == "DEBT_UNPAID") {
            val candidates = tasks.filter { it.state == "ACTIVE" && it.direction == "OWED_TO_ME" &&
                it.amount != null && it.amount > 0 && it.personKey == people.single() && it.condition == null }
            return candidates.singleOrNull()?.let { paymentCommitment(it.id, name) } ?: condition
        }
        val requests = messages.filter { m -> m.channel == "EMAIL_IMAP" && m.direction == "OUTGOING" &&
            m.externalId.isNotBlank() && m.occurredAt <= now && Handles.key(m.recipient) in handles &&
            Regex("(?i)\\?|\\b(please|confirm|can you|could you|when|tafadhali|naomba|thibitisha|lini)\\b").containsMatchIn(m.body) &&
            messages.none { reply -> reply.direction == "INCOMING" && reply.channel == m.channel &&
                reply.accountId == m.accountId && reply.threadKey == m.externalId && reply.occurredAt >= m.occurredAt &&
                reply.occurredAt <= now && Handles.key(reply.sender) == Handles.key(m.recipient) }
        }.distinctBy { it.accountId to it.externalId }
        return requests.singleOrNull()?.let { replyTo(it.accountId, it.externalId, requireNotNull(Handles.key(it.recipient)), name) } ?: condition
    }

    /** True only for an exact linked reply or an owner-completed payment commitment. Legacy name-only conditions stay open. */
    @Suppress("UNUSED_PARAMETER")
    fun met(condition: String, debts: List<DebtBalance>, interactions: List<Interaction>, aliases: Map<String, String>, since: Long,
        tasks: List<AssistantTask> = emptyList()): Boolean {
        decode(condition, "NO_REPLY_ID", 4)?.let { target ->
            return interactions.any { it.incoming && it.at >= since && it.channel == "Email" &&
                it.handle == target[2] && it.thread == "${target[0]}:${target[1]}" }
        }
        decode(condition, "DEBT_TASK", 2)?.let { target ->
            return tasks.any { it.id == target[0] && it.direction == "OWED_TO_ME" && it.amount != null && it.amount > 0 &&
                it.state == "DONE" && it.completedAt != null && it.completedAt >= since && it.condition == null }
        }
        return false
    }
}
