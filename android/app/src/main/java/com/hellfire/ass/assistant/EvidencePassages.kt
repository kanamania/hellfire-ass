package com.hellfire.ass.assistant

import java.util.Locale

/** Character offsets refer to the exact normalized source text, never to generated prose. */
data class EvidencePassage(val sourceId: String, val text: String, val start: Int, val end: Int,
    val label: String = "Saved source", val mediaId: String? = null, val startMs: Long? = null, val endMs: Long? = null,
    val interpretation: Boolean = false) {
    fun record(): String = "[$sourceId] $label · characters $start–$end" +
        (startMs?.let { " · audio ${it}ms–${endMs ?: it}ms" } ?: "") +
        (if (interpretation) " · owner note/correction or inference; not an original quote" else "") + "\n$text"
}

object EvidencePassages {
    const val SIZE = 900
    private const val OVERLAP = 140

    /** Overlapping windows cover the whole captured source, including late evidence. */
    fun windows(text: String): List<IntRange> {
        if (text.isBlank()) return emptyList()
        val result = mutableListOf<IntRange>()
        var start = 0
        while (start < text.length) {
            var end = minOf(start + SIZE, text.length)
            if (end < text.length) {
                val boundary = text.lastIndexOf('\n', end - 1).takeIf { it >= start + SIZE / 2 }
                    ?: text.lastIndexOf(' ', end - 1).takeIf { it >= start + SIZE / 2 }
                if (boundary != null) end = boundary + 1
            }
            result += start until end
            if (end == text.length) break
            start = (end - OVERLAP).coerceAtLeast(start + 1)
        }
        return result
    }

    fun best(sourceId: String, text: String, terms: List<String>, label: String = "Saved source",
        mediaId: String? = null, startMs: Long? = null, endMs: Long? = null): EvidencePassage? {
        val best = windows(text).maxWithOrNull(compareBy<IntRange> { range ->
            val part = text.substring(range.first, range.last + 1).lowercase(Locale.ROOT)
            terms.count { part.contains(it.lowercase(Locale.ROOT)) }
        }.thenBy { -it.first }) ?: return null
        return EvidencePassage(sourceId, text.substring(best.first, best.last + 1), best.first, best.last + 1,
            label, mediaId, startMs, endMs)
    }

    /** Admit complete records only: the citation allowlist must match what the model actually receives. */
    fun pack(passages: List<EvidencePassage>, limit: Int = 8_500): List<EvidencePassage> {
        require(limit >= 0)
        var used = 0
        return passages.distinctBy { Triple(it.sourceId, it.start, it.text) }.filter { passage ->
            val size = passage.record().length + 2
            if (used + size > limit) false else { used += size; true }
        }
    }

    /** Reciprocal rank fusion does not pretend that lexical counts and cosine scores share a calibrated scale. */
    fun rank(lexical: List<EvidencePassage>, semantic: List<EvidencePassage>, limit: Int = 20): List<EvidencePassage> {
        val scores = linkedMapOf<String, Double>()
        val passages = linkedMapOf<String, EvidencePassage>()
        for (ranked in listOf(lexical, semantic)) ranked.distinctBy { it.sourceId }.forEachIndexed { index, passage ->
            scores[passage.sourceId] = scores.getOrDefault(passage.sourceId, 0.0) + 1.0 / (60 + index + 1)
            passages.putIfAbsent(passage.sourceId, passage)
        }
        return scores.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
            .take(limit).map { passages.getValue(it.key) }
    }
}
