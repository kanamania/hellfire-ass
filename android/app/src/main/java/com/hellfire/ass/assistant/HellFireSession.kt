package com.hellfire.ass.assistant

import android.app.KeyguardManager
import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.service.voice.VoiceInteractionSession
import android.speech.tts.TextToSpeech
import android.view.View
import android.widget.*
import com.hellfire.ass.MainActivity
import kotlinx.coroutines.*
import com.hellfire.ass.HellFireApp
import com.hellfire.ass.Diagnostics
import com.hellfire.ass.R
import com.hellfire.ass.communications.ReplyDrafts
import com.hellfire.ass.security.AppLock
import com.hellfire.ass.ui.UiLanguage

class HellFireSession(private val sessionContext: Context) : VoiceInteractionSession(sessionContext) {
    private val assistant = LocalAssistant()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var queryJob: Job? = null
    private var speech: TextToSpeech? = null
    private var speechReady = false
    private var lastAnswer = assistant.answer("hello")
    private var lastSpokenAnswer = SpokenAnswer.of(lastAnswer)
    private var voiceStatus: TextView? = null
    private var pending: OwnerCommand? = null
    private var wasLocked = false
    private var showing = false
    private var allowSpokenConfirmation = false
    private var readbackCompleted = false
    private var speechSequence = 0L
    private var confirmUtteranceId: String? = null
    /** Active "read my replies" pass; its steps are spoken and the next utterance is read as a triage command. */
    private var triage: ReplyTriage? = null
    private var voices = mapOf<String, android.speech.tts.Voice>()
    private var ttsSettingsButton: Button? = null
    private var swahiliMissing = false
    private val voice by lazy { LocalVoiceInput(sessionContext,
        onStatus = { voiceStatus?.text = it },
        onPartial = { input?.setText(it) },
        onResult = ::handleVoiceResult,
    ) }

    override fun onCreate() {
        super.onCreate()
        if (!com.hellfire.ass.BuildConfig.DEBUG) window?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        showing = true
        if (AppLock.enabled(sessionContext)) {
            queryJob?.cancel()
            voice.cancel()
            speech?.stop()
            pending = null
            lastAnswer = assistant.answer("hello")
            setContentView(lockedView())
            wasLocked = true
        } else {
            if (wasLocked) {
                wasLocked = false
                setContentView(onCreateContentView())
            }
            // Invoking the assistant is a request to talk: listen straight away when an on-device recognizer is allowed.
            if (canListen()) scope.launch { delay(250); if (showing && input != null && pending == null) listen() }
        }
    }

    private fun lockedView(): View = Button(sessionContext).apply {
        text = "HellFire Ass is locked · open and unlock"
        setOnClickListener {
            sessionContext.startActivity(Intent(sessionContext, MainActivity::class.java)
                .setAction(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            hide()
        }
    }

    private var input: EditText? = null
    private var screenView: Button? = null
    private var screen = ""

    override fun onHandleAssist(state: AssistState) {
        super.onHandleAssist(state)
        if (!ScreenText.enabled(sessionContext) || AppLock.enabled(sessionContext)) return
        screen = ScreenText.from(state.assistStructure)
        screenView?.let { button -> button.visibility = if (screen.isEmpty()) View.GONE else View.VISIBLE
            button.text = "Save what's on screen to HellFire (${screen.length} characters)" }
    }
    private var answerView: TextView? = null
    private var confirmButton: Button? = null
    /** The current turn started by voice: answer aloud and listen for a spoken yes or no. */
    private var voiceTurn = false

    private val app get() = sessionContext.applicationContext as HellFireApp

    private fun ask(text: String, spoken: Boolean, recognitionUncertain: Boolean = false) {
        voice.cancel()
        speech?.stop()
        confirmUtteranceId = null
        queryJob?.cancel()
        voiceTurn = spoken
        triage = null
        pending = null
        readbackCompleted = false
        confirmButton?.visibility = View.GONE
        // With AppLock off the keyguard is the only gate: answer nothing personal while the device is locked.
        if (!SpokenAnswer.publicWhileLocked(text) && sessionContext.getSystemService(KeyguardManager::class.java).isDeviceLocked) {
            lastAnswer = strings(R.string.voice_unlock_required)
            lastSpokenAnswer = lastAnswer
            answerView?.text = lastAnswer
            if (spoken) say(lastAnswer)
            return
        }
        if (ReplyTriage.isStart(text)) { startTriage(); return }
        queryJob = scope.launch {
            answerView?.text = "Checking local evidence…"
            try {
                val result = app.conversations.respond(text, "voice")
                lastAnswer = result.text
                lastSpokenAnswer = SpokenAnswer.of(result.text, result.figureLabel, result.figure, swahili = UiLanguage.code == "sw")
                answerView?.text = result.text + if (result.sources.isNotEmpty()) "\n${result.sources.size} saved source(s) · open HellFire Ass to view them" else ""
                pending = result.command
                allowSpokenConfirmation = pending?.let { SpokenAnswer.canConfirmByVoice(it.summary, recognitionUncertain) } == true
                if (pending != null) confirmButton?.visibility = View.VISIBLE
                if (spoken) {
                    val proposal = pending
                    if (proposal == null) say(lastSpokenAnswer)
                    else if (allowSpokenConfirmation) say(proposal.summary + ". " + strings(R.string.voice_confirm_prompt), confirmAfter = true)
                    else {
                        val warning = strings(R.string.voice_check_proposal)
                        voiceStatus?.text = warning
                        say(if (proposal.summary.length <= 1200) proposal.summary + ". " + warning else warning)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (caught: Exception) { Diagnostics.warn(caught); answerView?.text = "Local evidence unavailable. Open HellFire Ass to check storage, dates and source access." }
        }
    }

    private fun confirm() {
        val command = pending ?: return
        voice.cancel()
        speech?.stop()
        confirmUtteranceId = null
        pending = null
        confirmButton?.visibility = View.GONE
        queryJob = scope.launch {
            // Closing the panel or asking again must not cut a confirmed command off half-way.
            val outcome = withContext(Dispatchers.IO + NonCancellable) { runConfirmedCommand { AssistantCommands.execute(app, command) } }
            lastAnswer = if (outcome.state == CommandState.SCHEDULING_PENDING) strings(R.string.assistant_scheduling_pending) else outcome.message
            answerView?.text = lastAnswer
            lastSpokenAnswer = SpokenAnswer.of(lastAnswer)
            if (voiceTurn) say(SpokenAnswer.of(lastAnswer))
        }
    }

    private fun cancelPending() {
        voice.cancel()
        speech?.stop()
        confirmUtteranceId = null
        pending = null
        confirmButton?.visibility = View.GONE
        lastAnswer = "Cancelled. Nothing was changed."
        lastSpokenAnswer = lastAnswer
        answerView?.text = lastAnswer
        if (voiceTurn) say(lastAnswer)
    }

    /** Speaks [text]; after a proposal, listens again for the spoken yes or no. */
    private fun say(text: String, confirmAfter: Boolean = false) {
        if (!speechReady) { voiceStatus?.text = strings(R.string.voice_output_unavailable); return }
        voice.cancel()
        val id = "hellfire-speech:${++speechSequence}"
        confirmUtteranceId = id.takeIf { confirmAfter && ((pending != null && allowSpokenConfirmation) || triage != null) }
        // Each sentence group is read with a voice for its own language where one is installed; the last chunk carries the id the listener waits for.
        val chunks = SpeechChunks.split(text, UiLanguage.code)
        chunks.forEachIndexed { i, chunk ->
            voices[chunk.language]?.let { speech?.voice = it } ?: voices[UiLanguage.locale.language]?.let { speech?.voice = it }
            speech?.speak(chunk.text, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, if (i == chunks.lastIndex) id else "$id:$i")
        }
    }

    private fun startTriage() {
        if (!speechReady) { voiceStatus?.text = strings(R.string.voice_output_unavailable); return }
        queryJob = scope.launch {
            try {
                val machine = ReplyTriage(withContext(Dispatchers.IO) { ReplyDrafts.triageItems(app) })
                triage = machine
                present(machine.start())
            } catch (e: CancellationException) { throw e }
            catch (caught: Exception) { Diagnostics.warn(caught); answerView?.text = "Local evidence unavailable. Open HellFire Ass to check storage, dates and source access." }
        }
    }

    private fun present(step: ReplyTriage.Step) {
        val item = step.item
        val text = listOfNotNull(when (step.prefix) {
            ReplyTriage.Kind.STAGE -> strings(R.string.triage_staged); ReplyTriage.Kind.STAGE_FAILED -> strings(R.string.triage_stage_failed); else -> null },
            when (step.kind) {
                ReplyTriage.Kind.NONE -> strings(R.string.triage_none)
                ReplyTriage.Kind.ITEM -> strings(R.string.triage_item, item?.name, item?.channel, item?.gist)
                ReplyTriage.Kind.ITEM_READONLY -> strings(R.string.triage_item_readonly, item?.name, item?.channel, item?.gist)
                ReplyTriage.Kind.DICTATE -> strings(R.string.triage_dictate)
                ReplyTriage.Kind.READBACK -> strings(R.string.triage_readback, step.text)
                ReplyTriage.Kind.UNCLEAR -> strings(R.string.triage_unclear)
                ReplyTriage.Kind.DONE -> strings(R.string.triage_done)
                ReplyTriage.Kind.STOPPED -> strings(R.string.triage_stopped)
                else -> null
            }).joinToString(" ")
        if (!step.listens) triage = null
        voiceTurn = true
        lastAnswer = text; lastSpokenAnswer = text; answerView?.text = text
        say(text, confirmAfter = step.listens)
    }

    private fun triageHeard(machine: ReplyTriage, result: VoiceRecognition) {
        val step = machine.hear(result.text, result.confirmation())
        if (step.kind != ReplyTriage.Kind.STAGE) { present(step); return }
        val messageId = step.item?.messageId
        queryJob = scope.launch {
            val saved = messageId != null && runCatching { withContext(Dispatchers.IO + NonCancellable) { ReplyDrafts.stage(app, messageId, step.text) } }
                .onFailure { if (it is CancellationException) throw it; Diagnostics.warn(it) }.getOrDefault(false)
            present(machine.staged(saved))
        }
    }

    private fun canListen(): Boolean = sessionContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
        LocalVoiceInput.available(sessionContext)

    private fun listen() {
        if (!showing) return
        speech?.stop()
        confirmUtteranceId = null
        voice.start(UiLanguage.locale)
    }

    private fun strings(id: Int, vararg args: Any?): String = UiLanguage.context(sessionContext).getString(id, *args)

    private fun handleVoiceResult(result: VoiceRecognition) {
        if (!showing) return
        input?.setText(result.text)
        triage?.let { triageHeard(it, result); return }
        if (pending != null) {
            val confirmation = result.confirmation()
            when {
                confirmation == false -> cancelPending()
                confirmation == true && allowSpokenConfirmation && readbackCompleted -> confirm()
                SpokenAnswer.confirmation(result.text) != null -> voiceStatus?.text = strings(
                    if (allowSpokenConfirmation) R.string.voice_confirmation_uncertain else R.string.voice_check_proposal)
                else -> ask(result.text, spoken = true, recognitionUncertain = result.needsReview)
            }
        } else ask(result.text, spoken = true, recognitionUncertain = result.needsReview)
    }

    override fun onCreateContentView(): View {
        if (AppLock.enabled(sessionContext)) return lockedView()
        val padding = (20 * sessionContext.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(sessionContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, padding)
            setBackgroundColor(Color.rgb(250, 247, 244))
        }
        fun label(text: String) = TextView(sessionContext).apply {
            this.text = text
            setTextColor(Color.rgb(35, 30, 27))
            textSize = 18f
            setPadding(0, 8, 0, 8)
            layout.addView(this)
        }
        label("HellFire Ass · offline assistant")
        val field = EditText(sessionContext).apply {
            hint = sessionContext.getString(R.string.assistant_ask_hint)
            contentDescription = "Question for HellFire"
            setSingleLine(true)
            setTextColor(Color.rgb(35, 30, 27))
            setHintTextColor(Color.DKGRAY)
        }
        input = field
        layout.addView(field)
        answerView = label(lastAnswer)
        // Only text the owner chose to share: nothing is saved until this tap, and it goes through the usual share intake.
        screenView = Button(sessionContext).apply {
            visibility = if (screen.isEmpty()) View.GONE else View.VISIBLE
            text = "Save what's on screen to HellFire (${screen.length} characters)"
            setOnClickListener {
                if (screen.isEmpty()) return@setOnClickListener
                sessionContext.startActivity(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, screen)
                    .putExtra("hellfire-share-id", java.util.UUID.randomUUID().toString()).setClass(sessionContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                screen = ""
                hide()
            }
        }
        layout.addView(screenView)
        confirmButton = Button(sessionContext).apply {
            text = "Confirm proposed action"; visibility = View.GONE
            setOnClickListener { confirm() }
        }
        layout.addView(confirmButton)
        layout.addView(Button(sessionContext).apply {
            this.text = "Ask HellFire"
            setOnClickListener { ask(field.text.toString(), spoken = false) }
        })
        voiceStatus = label("Offline voice output is optional; text input works without microphone access.")
        speech = TextToSpeech(sessionContext) { status ->
            val engine = speech
            // Only a matching installed offline voice is eligible; no network or wrong-language fallback.
            val offline = if (status == TextToSpeech.SUCCESS) engine?.voices.orEmpty().filter { !it.isNetworkConnectionRequired } else emptyList()
            voices = listOf("sw", "en").mapNotNull { language -> offline.firstOrNull { it.locale.language == language }?.let { language to it } }.toMap()
            val voice = voices[UiLanguage.locale.language] ?: voices.values.firstOrNull()
            speechReady = voice != null
            if (speechReady) {
                engine?.voice = voice
                engine?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { }
                    @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) {
                        scope.launch {
                            if (utteranceId == confirmUtteranceId) { confirmUtteranceId = null; readbackCompleted = false }
                            voiceStatus?.text = strings(R.string.voice_output_unavailable)
                        }
                    }
                    override fun onDone(utteranceId: String?) {
                        scope.launch {
                            if (showing && ((pending != null && allowSpokenConfirmation) || triage != null) && utteranceId == confirmUtteranceId) {
                                readbackCompleted = true
                                listen()
                            }
                        }
                    }
                })
            }
            val noSwahili = status == TextToSpeech.SUCCESS && voices["sw"] == null
            voiceStatus?.text = strings(if (!speechReady) R.string.voice_output_unavailable else if (noSwahili) R.string.voice_no_swahili else R.string.voice_output_ready)
            swahiliMissing = noSwahili
            ttsSettingsButton?.visibility = if (noSwahili) View.VISIBLE else View.GONE
        }
        ttsSettingsButton = Button(sessionContext).apply {
            text = strings(R.string.voice_tts_settings); visibility = if (swahiliMissing) View.VISIBLE else View.GONE
            setOnClickListener {
                // The settings screen name differs between Android builds; fall back to the general settings screen.
                val intent = Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { sessionContext.startActivity(intent) }.onFailure {
                    sessionContext.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                hide()
            }
        }
        layout.addView(ttsSettingsButton)
        layout.addView(Button(sessionContext).apply {
            text = "Speak a question offline"
            setOnClickListener { listen() }
        })
        layout.addView(Button(sessionContext).apply {
            text = "Read answer aloud"
            setOnClickListener {
                if (speechReady) say(lastSpokenAnswer)
                else voiceStatus?.text = strings(R.string.voice_output_unavailable)
            }
        })
        layout.addView(Button(sessionContext).apply {
            text = strings(R.string.voice_finish)
            setOnClickListener { voice.stop() }
        })
        layout.addView(Button(sessionContext).apply {
            text = strings(R.string.voice_cancel)
            setOnClickListener { voice.cancel(); voiceStatus?.text = strings(R.string.voice_stopped) }
        })
        layout.addView(Button(sessionContext).apply {
            text = strings(R.string.voice_stop_reading)
            setOnClickListener { confirmUtteranceId = null; speech?.stop() }
        })
        layout.addView(Button(sessionContext).apply {
            text = "Open HellFire Ass"
            setOnClickListener {
                sessionContext.startActivity(Intent(sessionContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                hide()
            }
        })
        layout.addView(Button(sessionContext).apply { text = "Close"; setOnClickListener { hide() } })
        return ScrollView(sessionContext).apply { addView(layout) }
    }

    override fun onHide() {
        showing = false; screen = ""; pending = null; triage = null; confirmUtteranceId = null; readbackCompleted = false
        queryJob?.cancel(); voice.cancel(); speech?.stop(); super.onHide()
    }
    override fun onDestroy() {
        scope.cancel()
        speechReady = false
        showing = false
        confirmUtteranceId = null
        voice.close()
        speech?.shutdown()
        speech = null
        super.onDestroy()
    }
}
