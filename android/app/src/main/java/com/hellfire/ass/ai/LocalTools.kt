package com.hellfire.ass.ai

import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import com.hellfire.ass.assistant.AssistantCommands
import com.hellfire.ass.assistant.OwnerCommand
import org.json.JSONObject
import java.time.Instant

/**
 * Structured calls the on-device model may make for the owner's own instruction (HF-050 with native tool calling).
 * A call is never executed: [command] rewrites it to the one-line form the fixed rules parse, so it becomes the same
 * proposal and confirmation as typed text. Unknown tools, extra arguments and malformed values are rejected.
 */
object LocalTools {
    const val CREATE_TASK = "create_task"
    const val ADD_NOTE = "add_note"
    const val CASH_ENTRY = "cash_entry"
    const val SEARCH = "search"

    private fun definition(name: String, description: String, params: Map<String, String>): ToolProvider {
        val properties = JSONObject().apply { params.forEach { (key, text) -> put(key, JSONObject().put("type", if (key == "amount") "integer" else "string").put("description", text)) } }
        val schema = JSONObject().put("name", name).put("description", description)
            .put("parameters", JSONObject().put("type", "object").put("properties", properties).put("required", org.json.JSONArray(params.keys.toList())))
        return tool(object : OpenApiTool {
            override fun getToolDescriptionJsonString() = schema.toString()
            override fun execute(paramsJson: String) = "{}" // automaticToolCalling is off; nothing runs here
        })
    }

    val providers: List<ToolProvider> by lazy {
        listOf(
            definition(CREATE_TASK, "Create a reminder task for the owner.", mapOf("title" to "What to do, in the owner's words", "when" to "When, e.g. tomorrow 17:00, on friday 9am, in 20 minutes")),
            definition(ADD_NOTE, "Save a note about a person or subject.", mapOf("subject" to "Person or subject", "note" to "What to remember")),
            definition(CASH_ENTRY, "Record a cash expense or income in whole shillings.", mapOf("kind" to "expense or income", "item" to "What it was for", "amount" to "Whole shilling amount")),
            definition(SEARCH, "Search the owner's saved records.", mapOf("query" to "What to look for")),
        )
    }

    private fun text(call: ToolCall, key: String): String? =
        (call.arguments[key] as? String)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 200 && '\n' !in it }

    /** The one-line command for a call, or null. [SEARCH] has no command; see [query]. */
    fun line(call: ToolCall): String? = when (call.name) {
        CREATE_TASK -> text(call, "title")?.let { title -> text(call, "when")?.let { "remind me to $title $it" } }
        ADD_NOTE -> text(call, "subject")?.let { subject -> text(call, "note")?.let { "remember $subject: $it" } }
        CASH_ENTRY -> {
            val amount = (call.arguments["amount"] as? Number)?.toLong()?.takeIf { it in 1..1_000_000_000 }
            val kind = if (text(call, "kind")?.lowercase() == "income") "income" else "cash"
            text(call, "item")?.let { item -> amount?.let { "log $kind $item $it" } }
        }
        else -> null
    }

    fun command(call: ToolCall, now: Instant): OwnerCommand? = line(call)?.let { runCatching { AssistantCommands.parse(it, now) }.getOrNull() }

    fun query(call: ToolCall): String? = if (call.name == SEARCH) text(call, "query") else null
}
