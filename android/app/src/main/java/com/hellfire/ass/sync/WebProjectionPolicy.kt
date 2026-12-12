package com.hellfire.ass.sync

import org.json.JSONArray
import org.json.JSONObject

/** Plaintext mirror permissions are separate from encrypted library sync and cloud-AI consent. */
object WebProjectionPolicy {
    val labels: Map<String, String> = linkedMapOf(
        "account" to "Account names", "ledger" to "Confirmed payments", "candidate" to "Payment amounts awaiting review",
        "balance" to "Provider balances", "summary" to "Money totals and account balances", "task" to "Tasks and their evidence",
        "message" to "Email and linked messages", "draft" to "Reply drafts", "event" to "SMS and message/payment notifications",
        "media" to "Recording details and summaries", "transcript" to "Recording transcripts. The server can read the transcript text in plaintext.", "memory" to "Saved memory",
        "news_event" to "News stories", "news_version" to "News updates", "news_article" to "News articles",
        "news_briefing" to "News briefings", "news_state" to "News choices", "news_progress" to "News playback progress",
        "news_source" to "News sources",
    )
    val allKinds: Set<String> get() = labels.keys
    /** Tables that are never mirrored, whatever the owner selects: reference numbers (meter, ID, account) stay on the phone. */
    val neverMirrored = setOf("reference_item")

    fun validate(kinds: Set<String>): Set<String> {
        require(kinds.all { it in allKinds }) { "Unknown web-copy category" }
        return kinds.toSet()
    }

    /** Missing consent pauses legacy configurations instead of silently opting them into every category. */
    fun read(config: JSONObject): Set<String>? = config.optJSONArray("kinds")?.let { array ->
        validate((0 until array.length()).map { array.getString(it) }.toSet())
    }

    fun write(config: JSONObject, kinds: Set<String>): JSONObject = config.put("kinds", JSONArray(validate(kinds).sorted()))
}
