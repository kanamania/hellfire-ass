package com.hellfire.ass.assistant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.R
import java.util.Locale

/** Main-thread, explicitly on-device speech input shared by Ask and the system assistant. */
class LocalVoiceInput(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onResult: (VoiceRecognition) -> Unit,
    private val onActiveChanged: (Boolean) -> Unit = {},
) {
    private var recognizer: SpeechRecognizer? = null
    private var generation = 0
    private var strings = context

    fun start(locale: Locale) {
        cancel()
        strings = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onStatus(strings.getString(R.string.voice_permission_missing)); return
        }
        if (Build.VERSION.SDK_INT < 31 || !available(context)) {
            onStatus(strings.getString(R.string.voice_local_unavailable)); return
        }
        val turn = generation
        try {
            val created = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            recognizer = created
            onActiveChanged(true)
            created.setRecognitionListener(object : RecognitionListener {
                private fun current() = turn == generation
                override fun onReadyForSpeech(params: Bundle?) { if (current()) onStatus(strings.getString(R.string.voice_listening)) }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { if (current()) onStatus(strings.getString(R.string.voice_processing)) }
                override fun onError(error: Int) {
                    if (!current()) return
                    cancel()
                    onStatus(strings.getString(errorMessage(error)))
                }
                override fun onResults(results: Bundle?) {
                    if (!current()) return
                    val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val scores = results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)
                    val kept = texts.indices.filter { texts[it].isNotBlank() }
                    val result = VoiceRecognition(kept.map(texts::get), kept.map { scores?.getOrNull(it) ?: Float.NaN })
                    cancel()
                    if (result.text.isBlank()) onStatus(strings.getString(R.string.voice_no_match)) else onResult(result)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    if (current()) partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.let(onPartial)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val device = context.resources.configuration.locales[0]
            val request = request(VoiceRecognition.recognizerLocale(locale, device))
            if (Build.VERSION.SDK_INT >= 33) {
                onStatus(strings.getString(R.string.voice_checking_language))
                created.checkRecognitionSupport(request, context.mainExecutor, object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) {
                        if (turn != generation) return
                        val installed = support.installedOnDeviceLanguages
                        val selected = VoiceRecognition.installedLanguage(locale.toLanguageTag(), installed)
                            ?: VoiceRecognition.installedLanguage(device.toLanguageTag(), installed)
                        if (selected == null) {
                            cancel(); onStatus(strings.getString(R.string.voice_language_unavailable)); return
                        }
                        request.putExtra(RecognizerIntent.EXTRA_LANGUAGE, selected)
                        val bilingual = VoiceRecognition.bilingualLanguages(installed)
                        if (Build.VERSION.SDK_INT >= 34 && bilingual.isNotEmpty()) {
                            request.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                                .putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, ArrayList(bilingual))
                        }
                        begin(created, request, turn)
                    }
                    override fun onError(error: Int) {
                        if (turn != generation) return
                        if (error == SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT) begin(created, request, turn)
                        else { cancel(); onStatus(strings.getString(errorMessage(error))) }
                    }
                })
            } else begin(created, request, turn)
        } catch (caught: Exception) {
            Diagnostics.warn(caught); cancel(); onStatus(strings.getString(R.string.voice_start_failed))
        }
    }

    private fun begin(created: SpeechRecognizer, request: Intent, turn: Int) {
        if (turn != generation) return
        try { created.startListening(request) }
        catch (caught: Exception) { Diagnostics.warn(caught); cancel(); onStatus(strings.getString(R.string.voice_start_failed)) }
    }

    /** Stop keeps a final result; cancel invalidates callbacks and never submits a partial result. */
    fun stop() {
        try { recognizer?.stopListening() }
        catch (caught: Exception) { Diagnostics.warn(caught); cancel(); onStatus(strings.getString(R.string.voice_start_failed)) }
    }
    fun cancel() {
        generation++
        val old = recognizer
        recognizer = null
        runCatching { old?.cancel() }
        runCatching { old?.destroy() }
        onActiveChanged(false)
    }
    fun close() = cancel()

    companion object {
        fun available(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)

        fun request(locale: Locale) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)

        private fun errorMessage(error: Int): Int = when (error) {
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.voice_permission_missing
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> R.string.voice_language_unavailable
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.voice_no_match
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> R.string.voice_busy
            else -> R.string.voice_start_failed
        }
    }
}
