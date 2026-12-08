package com.hellfire.ass.assistant

import android.content.Context

/**
 * Counts only, never question or answer text. Plain SharedPreferences: not in the backup allowlist and excluded from Android backup.
 * "Fallback" is an Ask turn that could not use the language model (not installed, no valid citation, or a cloud provider failed first).
 */
object AskStats {
    private const val FILE = "ask_stats"
    const val ASKS = "asks"; const val CITED = "cited"; const val UNCITED = "uncited"; const val FALLBACK = "fallback"; const val NOT_USEFUL = "not_useful"

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, 0)

    @Synchronized fun count(context: Context, key: String, by: Int = 1) {
        prefs(context).let { it.edit().putInt(key, it.getInt(key, 0) + by).apply() }
    }

    @Synchronized fun latency(context: Context, backend: String, ms: Long) {
        prefs(context).let { it.edit().putInt("n:$backend", it.getInt("n:$backend", 0) + 1).putLong("ms:$backend", it.getLong("ms:$backend", 0) + ms).apply() }
    }

    data class Summary(val asks: Int, val cited: Int, val uncited: Int, val fallback: Int, val notUseful: Int, val latencyMs: Map<String, Long>)

    fun summary(context: Context): Summary {
        val all = prefs(context).all
        val latency = all.keys.filter { it.startsWith("n:") }.associate { key ->
            val backend = key.removePrefix("n:")
            backend to (all["ms:$backend"] as? Long ?: 0L) / ((all[key] as? Int ?: 1).coerceAtLeast(1))
        }
        fun n(key: String) = all[key] as? Int ?: 0
        return Summary(n(ASKS), n(CITED), n(UNCITED), n(FALLBACK), n(NOT_USEFUL), latency)
    }

    /** Whole percent of [part] in [whole], or null when nothing was counted yet. */
    fun percent(part: Int, whole: Int): Int? = if (whole > 0) part * 100 / whole else null

    fun reset(context: Context) = prefs(context).edit().clear().apply()
}
