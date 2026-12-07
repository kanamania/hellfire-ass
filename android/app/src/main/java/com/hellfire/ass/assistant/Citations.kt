package com.hellfire.ass.assistant

/**
 * A model answer may only cite the sources it was given. Bracketed ids outside that set are marked, and the answer
 * lists only the sources it actually cited, so the owner checks the evidence the answer rests on.
 */
object Citations {
    data class Checked(val text: String, val sources: List<String>, val invented: Int,
        val consulted: List<String> = emptyList(), val uncitedClaims: Int = 0)

    private val bracket = Regex("\\[([A-Za-z0-9:_-]{6,80})]")

    fun check(answer: String, supplied: List<String>): Checked {
        val allowed = supplied.toSet()
        var invented = 0
        val cited = linkedSetOf<String>()
        val text = bracket.replace(answer) { match ->
            val id = match.groupValues[1]
            when {
                id in allowed -> { cited += id; match.value }
                else -> { invented++; "[not a supplied source]" }
            }
        }
        val uncited = text.lines().flatMap { it.split(Regex("(?<=[.!?])\\s+")) }.count { claim ->
            claim.any(Char::isLetter) && !claim.contains(bracket) && !claim.contains("[not a supplied source]")
        }
        val note = buildString {
            if (invented > 0) append("\nThe model cited $invented source(s) it was not given; those parts are not supported by your saved evidence.")
            if (cited.isEmpty()) append("\nNo supplied passage was validly cited. This interpretation is not established by your saved evidence.")
            else append("\nCitations identify passages supplied to the model; they do not independently verify that its claims follow from those passages.")
            if (uncited > 0 && cited.isNotEmpty()) append("\n$uncited sentence(s) have no source citation; treat them as uncited interpretation.")
        }
        return Checked(text + note, cited.toList(), invented, supplied.distinct(), uncited)
    }
}
