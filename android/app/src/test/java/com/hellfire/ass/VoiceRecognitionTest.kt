package com.hellfire.ass

import com.hellfire.ass.assistant.AssistantCommands
import com.hellfire.ass.assistant.OwnerCommand
import com.hellfire.ass.assistant.SpokenAnswer
import com.hellfire.ass.assistant.VoiceRecognition
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class VoiceRecognitionTest {
    @Test fun `same words with punctuation do not create false uncertainty`() {
        assertFalse(VoiceRecognition(listOf("Nimelipa elfu tano.", "nimelipa elfu tano"), listOf(0.9f)).needsReview)
        assertFalse(VoiceRecognition(listOf("a question"), listOf(-1f)).needsReview) // Android can omit confidence.
        assertEquals("Asha promised an invoice.", SpokenAnswer.of("Asha promised an invoice [source_123456]."))
    }

    @Test fun `names amounts and times differing between hypotheses need review`() {
        val fixture = javaClass.classLoader!!.getResource("eval/voice-recognition.tsv")!!.readText()
        for (line in fixture.lines().filter { it.isNotBlank() && !it.startsWith("#") }) {
            val (first, alternate, confidence, expected) = line.split('\t')
            val result = VoiceRecognition(listOf(first, alternate), listOf(confidence.toFloat()))
            assertEquals(line, expected.toBoolean(), result.needsReview)
        }
    }

    @Test fun `confirmation must be standalone and all hypotheses must agree`() {
        assertEquals(true, VoiceRecognition(listOf("ndiyo", "yes"), listOf(0.9f)).confirmation())
        assertEquals(false, VoiceRecognition(listOf("hapana", "cancel"), listOf(0.9f)).confirmation())
        assertNull(VoiceRecognition(listOf("yes", "no"), listOf(0.95f)).confirmation())
        assertNull(VoiceRecognition(listOf("yes"), listOf(0.3f)).confirmation())
        for (text in listOf("yes but use tomorrow", "okay send 50000 instead", "sawa lakini elfu kumi", "no change the amount"))
            assertNull(text, SpokenAnswer.confirmation(text))
    }

    @Test fun `same language uses the phone region so listening can start`() {
        val phone = java.util.Locale.forLanguageTag("en-IN")
        assertEquals(phone, VoiceRecognition.recognizerLocale(java.util.Locale.forLanguageTag("en-TZ"), phone))
        assertEquals(java.util.Locale.forLanguageTag("sw-TZ"), VoiceRecognition.recognizerLocale(java.util.Locale.forLanguageTag("sw-TZ"), phone))
    }

    @Test fun `language selection never treats a downloadable language as installed`() {
        assertEquals("sw-KE", VoiceRecognition.installedLanguage("sw-TZ", listOf("en-US", "sw-KE")))
        assertNull(VoiceRecognition.installedLanguage("sw-TZ", listOf("en-US")))
        assertTrue(VoiceRecognition.bilingualLanguages(listOf("en-US")).isEmpty())
        assertEquals(listOf("en-US", "sw-TZ"), VoiceRecognition.bilingualLanguages(listOf("en-US", "sw-TZ", "fr-FR")))
    }

    @Test fun `critical command readback is complete or spoken confirmation is disabled`() {
        val command = AssistantCommands.parse("nimelipa bodaboda elfu tano", Instant.parse("2026-12-07T07:00:00Z")) as OwnerCommand.Cash
        assertEquals(5000L, command.items.single().second)
        assertTrue(command.summary.contains("5,000"))
        assertTrue(SpokenAnswer.canConfirmByVoice(command.summary, false))
        assertFalse(SpokenAnswer.canConfirmByVoice(command.summary, true))
        assertFalse(SpokenAnswer.canConfirmByVoice("Asha " + "full details ".repeat(120), false))
        val spokenMoney = SpokenAnswer.of("period\nwindow\nIncome TZS 0\nNet expenses TZS 15,000", "Spent today", 15000L)
        assertTrue(spokenMoney.contains("15,000"))
        assertFalse(spokenMoney.contains("Income"))
    }
}
