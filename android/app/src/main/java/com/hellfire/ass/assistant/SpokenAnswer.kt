package com.hellfire.ass.assistant

/** What the voice session says aloud and accepts as a spoken confirmation. Pure, so it can be tested without Android. */
object SpokenAnswer {
    /** Footers that explain the evidence model; useful on screen, noise when spoken. */
    private val footer = Regex("^(Evidence IDs:|Only confirmed payments|Balances reflect|Keyword search covers|Sources and inferences|Meaning matches|Import a text-embedding|Exact phrases are matched|Local model interpretation)", RegexOption.IGNORE_CASE)

    /** The answer without footers or source IDs, at most three lines and about 320 characters. */
    fun of(text: String, figureLabel: String? = null, figure: Long? = null, swahili: Boolean = false): String {
        if (figure != null) return "${figureLabel.orEmpty()}: ${if (swahili && figure >= 0) SwahiliSpoken.amount(figure) else com.hellfire.ass.finance.Money.display(figure)}".trimStart(':', ' ')
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() && !footer.containsMatchIn(it) }
        val short = lines.take(3).joinToString(". ").replace(Regex("\\[[A-Za-z0-9:_-]{6,80}]"), "")
            .replace(Regex("\\.\\s*\\."), ".").replace(Regex("\\s+([.,!?])"), "$1")
            .replace(Regex(" +"), " ").trim()
        return if (short.length <= 320) short else short.take(317).substringBeforeLast(' ') + "…"
    }

    private val yes = Regex("^(yes|yeah|yep|confirm(?: it)?|do it|ok(?:ay)?|sure|ndiyo|ndio|sawa|thibitisha|endelea)$", RegexOption.IGNORE_CASE)
    private val no = Regex("^(no|nope|cancel(?: it)?|stop|don't|hapana|acha|ghairi|sitaki)$", RegexOption.IGNORE_CASE)
    /** true to confirm, false to cancel, null when the reply is a new question. */
    fun confirmation(reply: String): Boolean? {
        val text = reply.trim().trimEnd('.', '!', '?')
        return when { yes.matches(text) -> true; no.matches(text) -> false; else -> null }
    }

    private val publicQuery = setOf("", "hello", "hi", "hellfire", "habari", "hujambo", "help", "msaada", "time", "what time is it", "what time is it?", "saa ngapi")
    /** Greetings, the time and help reveal nothing private, so they still work on a locked device. */
    fun publicWhileLocked(query: String): Boolean = query.trim().lowercase(java.util.Locale.ROOT) in publicQuery

    /** A long or uncertain command needs on-screen review; never truncate away critical fields and then ask yes. */
    fun canConfirmByVoice(summary: String, recognitionUncertain: Boolean): Boolean =
        !recognitionUncertain && summary.isNotBlank() && summary.length <= 1200
}
