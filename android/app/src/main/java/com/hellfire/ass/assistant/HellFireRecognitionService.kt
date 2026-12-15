package com.hellfire.ass.assistant

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import com.hellfire.ass.Diagnostics

/** Delegates only to an installed on-device recognizer; never starts a model download. */
class HellFireRecognitionService : RecognitionService() {
    private var recognizer: SpeechRecognizer? = null

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        if (Build.VERSION.SDK_INT < 31 || !LocalVoiceInput.available(this)) {
            listener.error(SpeechRecognizer.ERROR_CLIENT)
            return
        }
        try {
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { listener.readyForSpeech(params) }
                    override fun onBeginningOfSpeech() { listener.beginningOfSpeech() }
                    override fun onRmsChanged(rmsdB: Float) { listener.rmsChanged(rmsdB) }
                    override fun onBufferReceived(buffer: ByteArray?) { if (buffer != null) listener.bufferReceived(buffer) }
                    override fun onEndOfSpeech() { listener.endOfSpeech() }
                    override fun onError(error: Int) { listener.error(error) }
                    override fun onResults(results: Bundle?) { if (results != null) listener.results(results) else listener.error(SpeechRecognizer.ERROR_NO_MATCH) }
                    override fun onPartialResults(partialResults: Bundle?) { if (partialResults != null) listener.partialResults(partialResults) }
                    override fun onEvent(eventType: Int, params: Bundle?) { }
                })
                // Identity is enforced by createOnDeviceSpeechRecognizer, not an ignorable offline preference.
                val device = resources.configuration.locales[0]
                val asked = recognizerIntent.getStringExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE)
                val language = VoiceRecognition.recognizerLocale(java.util.Locale.forLanguageTag(asked ?: device.toLanguageTag()), device)
                startListening(Intent(recognizerIntent)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, language.toLanguageTag())
                    .putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true))
            }
        } catch (caught: Exception) { Diagnostics.warn(caught); listener.error(SpeechRecognizer.ERROR_CLIENT) }
    }
    override fun onStopListening(listener: Callback) { recognizer?.stopListening() }
    override fun onCancel(listener: Callback) { recognizer?.cancel(); recognizer?.destroy(); recognizer = null }
    override fun onDestroy() { recognizer?.destroy(); super.onDestroy() }
}
