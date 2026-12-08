package com.hellfire.ass.assistant

import java.util.Locale

object ConversationContext {
    const val LIFETIME = 10 * 60_000L
    private val followUp = Regex("(?i)\\b(it|that|this|them|those|they|same|before|after|hilo|hiyo|hicho|huyu|hapo|hayo|kabla|baada)\\b")
    private val draft = Regex("(?i)\\b(draft|prepare|andika|andaa)\\b.*\\b(reply|response|follow[- ]?up|message|jibu|ujumbe|ufuatiliaji)\\b")
    fun isFollowUp(query: String) = query.length <= 500 && (followUp.containsMatchIn(query) || draft.containsMatchIn(query))
    fun wantsDraft(query: String) = draft.containsMatchIn(query)
    fun expired(at: Long, now: Long) = now < at || now - at > LIFETIME
    fun anchored(query: String, anchor: String): String = query.take(500) + " " + anchor.take(600)
    fun comparison(query: String) = Regex("\\b(before|after|kabla|baada)\\b").containsMatchIn(query.lowercase(Locale.ROOT))
}
