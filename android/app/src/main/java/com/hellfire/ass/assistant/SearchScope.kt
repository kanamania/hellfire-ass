package com.hellfire.ass.assistant

import com.hellfire.ass.contacts.PersonContact
import com.hellfire.ass.insights.PersonAlias
import com.hellfire.ass.insights.Handles
import com.hellfire.ass.data.SearchText
import com.hellfire.ass.tasks.TaskTime
import java.time.Instant
import java.time.YearMonth
import java.util.Locale

/**
 * Narrows source search by who and when: "what did Asha and I agree about the invoice in September?" searches Asha's
 * saved numbers and addresses within September, instead of looking for the words "asha" and "september".
 */
object SearchScope {
    data class Month(val start: Long, val end: Long, val words: Set<String>, val label: String)
    data class Person(val word: String, val clause: String, val handles: Set<String> = emptySet(),
        val labels: Set<String> = emptySet(), val ambiguous: List<String> = emptyList())
    data class Resolved(val query: String, val terms: List<String>, val period: Month?, val person: Person?,
        val sources: Set<String> = emptySet(), val thread: String? = null) {
        fun includes(source: String, occurredAt: Long, identities: List<String>, threadKey: String?): Boolean {
            if (period != null && occurredAt !in period.start until period.end) return false
            if (sources.isNotEmpty() && source !in sources) return false
            if (thread != null && thread != threadKey) return false
            if (person?.ambiguous?.isNotEmpty() == true) return false
            return person == null || identities.any { raw ->
                Handles.key(raw) in person.handles || raw.trim().lowercase(Locale.ROOT) in person.labels
            }
        }
        fun describe(): String = listOfNotNull(period?.let { "in ${it.label}" }, person?.let { "person ${it.word}" },
            sources.takeIf { it.isNotEmpty() }?.joinToString(prefix = "sources "), thread?.let { "thread $it" }).joinToString(" · ")
    }

    private val sourceNames = mapOf("sms" to setOf("android_sms"), "email" to setOf("email_imap"),
        "mail" to setOf("email_imap"), "whatsapp" to setOf("whatsapp_web", "whatsapp_business"),
        "telegram" to setOf("telegram"), "notification" to setOf("android_notification"),
        "audio" to setOf("media_transcript", "in_person_audio", "call_recording_import"),
        "memory" to setOf("owner_memory", "owner_command", "owner_entry", "owner_clarification"))
    private val sourceFilter = Regex("(?i)\\b(?:source|channel|chanzo)\\s*:\\s*([a-z_]+)")
    private val threadFilter = Regex("(?i)\\b(?:thread|mazungumzo)\\s*:\\s*(?:\"([^\"]{1,300})\"|([^\\s]{1,300}))")
    private val relativePeriod = Regex("(?i)\\b(today|yesterday|tomorrow|this week|last week|this month|last month|leo|jana|kesho|wiki hii|wiki iliyopita|mwezi huu|mwezi uliopita)\\b|\\b20\\d{2}-\\d{2}-\\d{2}\\b")

    fun resolve(query: String, now: Instant, aliases: List<PersonAlias>, contacts: List<PersonContact>): Resolved {
        val sourceMatches = sourceFilter.findAll(query).toList()
        val sources = sourceMatches.flatMap { match ->
            sourceNames[match.groupValues[1].lowercase(Locale.ROOT)] ?: throw IllegalArgumentException("Unknown source filter. Try source:sms, source:email, source:whatsapp, source:telegram, source:audio or source:memory.")
        }.toSet()
        val threadMatch = threadFilter.find(query)
        val thread = threadMatch?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
        val clean = sourceFilter.replace(threadFilter.replace(query, " "), " ")
        val named = month(clean, now)
        val relative = relativePeriod.findAll(clean).toList()
        val period = named ?: if (relative.isEmpty()) null else QueryDates.range(clean.lowercase(Locale.ROOT), now).let { (start, end) ->
            Month(start, end, relative.flatMap { SearchText.keywords(it.value) }.toSet(), "${TaskTime.display(start)} to ${TaskTime.display(end)} (exclusive)")
        }
        val words = SearchText.keywords(clean).filter { it !in period?.words.orEmpty() }
        val person = person(words, aliases, contacts)
        return Resolved(clean, words.filter { it != person?.word && it !in person?.labels.orEmpty().flatMap(::nameWords) }, period, person, sources, thread)
    }

    private fun nameWords(name: String) = Regex("[\\p{L}\\p{N}]+").findAll(name.lowercase(Locale.ROOT)).map { it.value }.toSet()

    private val months = mapOf("january" to 1, "januari" to 1, "february" to 2, "februari" to 2, "march" to 3, "machi" to 3,
        "april" to 4, "aprili" to 4, "mei" to 5, "june" to 6, "juni" to 6, "july" to 7, "julai" to 7, "august" to 8, "agosti" to 8,
        "september" to 9, "septemba" to 9, "october" to 10, "oktoba" to 10, "november" to 11, "novemba" to 11,
        "december" to 12, "desemba" to 12, "disemba" to 12)

    /** A named month, with an optional year; without one, the most recent such month up to now. "may" counts only as "in may" or "may 2026". */
    fun month(query: String, now: Instant): Month? {
        val lower = query.lowercase(Locale.ROOT)
        val match = Regex("\\b(${months.keys.joinToString("|")}|may)\\b(?:\\s+(20[0-9]{2}))?").findAll(lower).firstOrNull { m ->
            m.groupValues[1] != "may" || m.groupValues[2].isNotEmpty() || Regex("\\bin\\s+may\\b").containsMatchIn(lower)
        } ?: return null
        val number = months[match.groupValues[1]] ?: 5
        val today = YearMonth.from(now.atZone(TaskTime.zone))
        val year = match.groupValues[2].toIntOrNull() ?: if (number <= today.monthValue) today.year else today.year - 1
        val month = YearMonth.of(year, number)
        return Month(month.atDay(1).atStartOfDay(TaskTime.zone).toInstant().toEpochMilli(),
            month.plusMonths(1).atDay(1).atStartOfDay(TaskTime.zone).toInstant().toEpochMilli(),
            setOfNotNull(match.groupValues[1], match.groupValues[2].ifEmpty { null }), month.toString())
    }

    /** Full-text terms that find a handle as captured: a Tanzanian number as 255…, 0… or the bare nine digits; an email address as its words. */
    fun handleTerms(key: String): List<String> = when {
        key.startsWith("tel:") -> key.removePrefix("tel:").filter(Char::isDigit).let { d ->
            if (d.length == 9) listOf("255$d", "0$d", d) else listOf(d) }
        key.startsWith("mail:") -> listOf("\"" + Regex("[\\p{L}\\p{N}]+").findAll(key.removePrefix("mail:")).joinToString(" ") { it.value } + "\"")
        key.startsWith("wa:") -> listOf(key.removePrefix("wa:").filter(Char::isLetterOrDigit))
        else -> emptyList()
    }.filter { it.length >= 3 }

    /** The first query word that names a saved person, as an FTS OR-clause of the name and all their handles. */
    fun person(words: List<String>, aliases: List<PersonAlias>, contacts: List<PersonContact>): Person? {
        for (word in words.filter { it.length >= 3 }) {
            val candidates = contacts.filter { word in nameWords(it.displayName) }
            val ranked = candidates.groupBy { nameWords(it.displayName).count { name -> name in words } }
            val best = ranked.maxByOrNull { it.key }?.value.orEmpty()
            if (best.size > 1) return Person(word, "", ambiguous = best.map { it.displayName })
            val keys = best.map { it.personKey }.toSet()
            val aliasCandidates = aliases.filter { word in nameWords(it.name) }
            val aliasScores = aliasCandidates.groupBy { nameWords(it.name).count { name -> name in words } }
            val matched = if (keys.isEmpty()) aliasScores.maxByOrNull { it.key }?.value.orEmpty()
                else aliases.filter { it.personKey != null && it.personKey in keys }
            val names = (best.map { it.displayName } + matched.map { it.name }).map { it.lowercase(Locale.ROOT) }.toSet()
            // Unlinked aliases with different names are not silently merged by their shared first name.
            if (keys.isEmpty() && names.size > 1 && names.map(::nameWords).distinct().size > 1)
                return Person(word, "", ambiguous = names.toList())
            val handles = matched.map { it.handle }
            val terms = handles.flatMap(::handleTerms)
            if (terms.isNotEmpty() || names.isNotEmpty()) return Person(word, (listOf(word) + terms).distinct().joinToString(" OR "),
                handles.toSet(), names + word)
        }
        return null
    }
}
