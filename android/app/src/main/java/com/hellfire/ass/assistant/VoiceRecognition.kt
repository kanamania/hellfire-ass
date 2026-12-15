package com.hellfire.ass.assistant

import java.util.Locale

/** Recognition uncertainty is a reason to review a command, never permission to change it. */
data class VoiceRecognition(val alternatives: List<String>, val confidence: List<Float> = emptyList()) {
    val text: String get() = alternatives.firstOrNull().orEmpty()

    /** Android confidence is optional and is not an estimate of money/date/person correctness. */
    val needsReview: Boolean get() {
        val score = confidence.firstOrNull()
        if (score != null && score.isFinite() && score in 0f..1f && score < 0.75f) return true
        val first = normalized(text)
        return alternatives.drop(1).any { normalized(it) != first }
    }

    fun confirmation(): Boolean? {
        val answer = SpokenAnswer.confirmation(text) ?: return null
        if (confidence.firstOrNull()?.let { it.isFinite() && it in 0f..1f && it < 0.75f } == true) return null
        return answer.takeIf { alternatives.all { SpokenAnswer.confirmation(it) == answer } }
    }

    companion object {
        private fun normalized(text: String) = text.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}:@+]+"), " ").trim()

        /**
         * The recognizer must be asked for a tag the phone already speaks. en-TZ on an en-IN phone
         * makes the on-device service start a download and drop the session before listening.
         * A different language is left unchanged so a support check can still find a Swahili pack.
         */
        fun recognizerLocale(preferred: Locale, device: Locale): Locale =
            if (preferred.language.equals(device.language, true) && device.country.isNotEmpty()) device else preferred

        fun installedLanguage(requested: String, installed: List<String>): String? {
            val wanted = Locale.forLanguageTag(requested)
            return installed.firstOrNull { it.equals(requested, true) }
                ?: installed.firstOrNull { Locale.forLanguageTag(it).language == wanted.language }
        }

        /** Switching is requested only when both language packs are already installed. */
        fun bilingualLanguages(installed: List<String>): List<String> =
            listOfNotNull(installedLanguage("en-TZ", installed), installedLanguage("sw-TZ", installed))
                .takeIf { it.size == 2 }.orEmpty()
    }
}
