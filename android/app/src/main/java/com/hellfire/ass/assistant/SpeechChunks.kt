package com.hellfire.ass.assistant

import com.hellfire.ass.news.NewsText

/** Splits an answer into sentences and groups neighbours of the same language so each group can be read with that language's voice. */
object SpeechChunks {
    data class Chunk(val text: String, val language: String)

    /** Very short sentences ("Sawa.", "OK.") are too little to tell apart and keep the language of the sentence before them. */
    fun split(text: String, fallback: String): List<Chunk> {
        val chunks = mutableListOf<Chunk>()
        var language = fallback
        for (sentence in text.split(Regex("(?<=[.!?;])\\s+|\\n+")).map { it.trim() }.filter { it.isNotEmpty() }) {
            if (Regex("\\p{L}{2,}").findAll(sentence).count() >= 3) language = NewsText.detectLanguage(sentence)
            val last = chunks.lastOrNull()
            if (last != null && last.language == language) chunks[chunks.lastIndex] = last.copy(text = last.text + " " + sentence)
            else chunks += Chunk(sentence, language)
        }
        return chunks
    }
}
