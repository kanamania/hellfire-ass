package com.hellfire.ass.assistant

import java.util.Locale

/**
 * Hands-free pass over the replies the owner owes: read one, take a dictated reply, read it back, stage a draft.
 * Pure state machine; the voice session speaks each step and does the staging. Commands work in English and Kiswahili.
 */
class ReplyTriage(private val items: List<Item>) {
    data class Item(val messageId: String?, val name: String, val channel: String, val gist: String, val canReply: Boolean)
    enum class Kind { NONE, ITEM, ITEM_READONLY, DICTATE, READBACK, STAGE, UNCLEAR, DONE, STOPPED, STAGE_FAILED }
    /** [prefix] is what happened just before this step: a saved or failed draft. */
    data class Step(val kind: Kind, val item: Item? = null, val text: String = "", val prefix: Kind? = null) {
        val listens get() = kind in setOf(Kind.ITEM, Kind.ITEM_READONLY, Kind.DICTATE, Kind.READBACK, Kind.UNCLEAR)
    }

    private enum class Phase { ITEM, DICTATE, READBACK }
    private var index = 0
    private var phase = Phase.ITEM
    private var draft = ""
    val current: Item? get() = items.getOrNull(index)

    fun start(): Step = if (items.isEmpty()) Step(Kind.NONE) else item()
    private fun item(prefix: Kind? = null): Step = current?.let { Step(if (it.canReply) Kind.ITEM else Kind.ITEM_READONLY, it, prefix = prefix) } ?: Step(Kind.DONE, prefix = prefix)

    /** [text] is what the owner said; [confirmed] is the strict yes/no reading of it ([VoiceRecognition.confirmation]). */
    fun hear(text: String, confirmed: Boolean?): Step {
        val said = text.trim().trimEnd('.', '!', '?', ',')
        val lower = said.lowercase(Locale.ROOT)
        if (stop.matches(lower)) return Step(Kind.STOPPED)
        return when (phase) {
            Phase.ITEM -> {
                val reply = replyWord.matchEntire(said)
                when {
                    skip.matches(lower) -> { index++; phase = Phase.ITEM; item() }
                    reply != null && current?.canReply == true -> {
                        val inline = reply.groupValues[1].trim().trimStart(':', ',', ' ')
                        if (inline.isEmpty()) { phase = Phase.DICTATE; Step(Kind.DICTATE, current) } else readBack(inline)
                    }
                    else -> Step(Kind.UNCLEAR, current)
                }
            }
            Phase.DICTATE -> if (said.isEmpty()) Step(Kind.UNCLEAR, current) else readBack(said)
            Phase.READBACK -> when (confirmed) {
                true -> Step(Kind.STAGE, current, draft)
                false -> { phase = Phase.DICTATE; Step(Kind.DICTATE, current) }
                null -> Step(Kind.UNCLEAR, current, draft)
            }
        }
    }

    private fun readBack(reply: String): Step { draft = reply.take(1000); phase = Phase.READBACK; return Step(Kind.READBACK, current, draft) }

    /** Called after the session tried to save the staged draft; moves on to the next reply owed. */
    fun staged(saved: Boolean): Step { index++; phase = Phase.ITEM; return item(if (saved) Kind.STAGE else Kind.STAGE_FAILED) }

    companion object {
        private val start = Regex("^(?:(?:please )?read|nisomee|soma)\\b.{0,25}\\b(?:repl(?:y|ies)|jumbe|ujumbe|majibu)\\b.{0,15}$")
        private val stop = Regex("^(stop|enough|quit|exit|cancel|that's all|acha|simama|maliza|ghairi|inatosha)$")
        private val skip = Regex("^(skip|next|ruka|pita|inayofuata|ifuatayo|endelea)$")
        private val replyWord = Regex("^(?:reply|respond|answer|jibu|andika)\\b(.*)$", RegexOption.IGNORE_CASE)

        /** "read my replies", "read my replies owed", "nisomee jumbe". */
        fun isStart(query: String): Boolean = start.matches(query.trim().lowercase(Locale.ROOT).trimEnd('.', '!', '?'))
    }
}
