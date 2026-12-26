package com.daksh.assistant.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.daksh.assistant.actions.LocalCommandParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class FillerVoiceEngine(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isFillerVoiceEnabled = MutableStateFlow(
        prefs.getBoolean(KEY_FILLER_VOICE_ENABLED, true),
    )
    val isFillerVoiceEnabled: StateFlow<Boolean> = _isFillerVoiceEnabled.asStateFlow()

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _amplitude = MutableStateFlow(0f)
    val amplitude: StateFlow<Float> = _amplitude.asStateFlow()

    private val _selectedVoiceName = MutableStateFlow<String?>(null)
    val selectedVoiceName: StateFlow<String?> = _selectedVoiceName.asStateFlow()

    private val isTtsReady = AtomicBoolean(false)
    private val finalDelivered = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val retrySpoken = AtomicBoolean(false)

    private var tts: TextToSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var fillerTimerJob: Job? = null
    private var speechPulseJob: Job? = null
    private var finalFallbackJob: Job? = null

    private var globalAmplitudeListener: ((Float) -> Unit)? = null
    private val finalCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private var finalUtteranceSeq = 0
    private var listenSessionSeq = 0

    private val hindiLocale: Locale = Locale.forLanguageTag(LOCALE_HINDI_TAG)

    init {
        initTts()
    }

    private fun initTts() {
        mainHandler.post {
            if (isReleased.get()) return@post
            try {
                tts = TextToSpeech(appContext) { status ->
                    if (status == TextToSpeech.SUCCESS && !isReleased.get()) {
                        val engine = tts
                        if (engine != null) {
                            configureHindiMaleVoice(engine)
                            applyTtsTuning(engine)
                            attachUtteranceListener(engine)
                            isTtsReady.set(true)
                        }
                    } else {
                        isTtsReady.set(false)
                    }
                }
            } catch (_: Exception) {
                isTtsReady.set(false)
            }
        }
    }

    private fun configureHindiMaleVoice(engine: TextToSpeech) {
        val langResult = engine.setLanguage(hindiLocale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            engine.setLanguage(Locale.getDefault())
        }

        val bestMaleVoice = try {
            selectBestHindiMaleVoice(engine.voices.orEmpty())
        } catch (_: Exception) {
            null
        }
        if (bestMaleVoice != null) {
            try {
                engine.voice = bestMaleVoice
                _selectedVoiceName.value = bestMaleVoice.name
            } catch (_: Exception) {
                // Keep default locale voice if OEM engine rejects explicit assignment.
            }
        }
    }

    private fun selectBestHindiMaleVoice(voices: Set<Voice>): Voice? {
        val hindiVoices = voices.filter { voice ->
            val lang = voice.locale?.language.orEmpty()
            lang.equals("hi", ignoreCase = true) ||
                voice.name.startsWith("hi-", ignoreCase = true) ||
                voice.name.startsWith("hi_", ignoreCase = true)
        }
        if (hindiVoices.isEmpty()) return null

        return hindiVoices.maxByOrNull { voice ->
            scoreHindiMaleVoice(voice)
        }
    }

    private fun scoreHindiMaleVoice(voice: Voice): Int {
        val name = voice.name.lowercase(Locale.ROOT)
        var score = 0

        if (voice.locale?.country.equals("IN", ignoreCase = true)) {
            score += 40
        }

        // Strongly prefer explicit male voice tags & known Hindi male TTS IDs
        val isExplicitFemale = FEMALE_TOKENS.any { token -> name.contains(token) }
        val isExplicitMale = MALE_TOKENS.any { token -> name.contains(token) }

        if (isExplicitMale) {
            score += 120
        } else if (isExplicitFemale) {
            score -= 100
        }

        // Prefer offline/local low-latency voices when tied, while keeping network male voices viable
        if (!voice.isNetworkConnectionRequired) {
            score += 15
        }
        if (voice.quality >= Voice.QUALITY_HIGH) {
            score += 10
        } else if (voice.quality >= Voice.QUALITY_NORMAL) {
            score += 5
        }
        return score
    }

    private fun attachUtteranceListener(engine: TextToSpeech) {
        engine.setOnUtteranceProgressListener(
            object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (isReleased.get()) return
                    _isSpeaking.value = true
                    startSpeechPulseWave()
                }

                override fun onDone(utteranceId: String?) {
                    handleUtteranceEnded(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    handleUtteranceEnded(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    handleUtteranceEnded(utteranceId)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    handleUtteranceEnded(utteranceId)
                }
            },
        )
    }

    private fun handleUtteranceEnded(utteranceId: String?) {
        stopSpeechPulseWave()
        _isSpeaking.value = false
        emitAmplitude(0f)

        if (utteranceId != null && utteranceId.startsWith(UTTERANCE_FINAL_PREFIX)) {
            finalFallbackJob?.cancel()
            finalFallbackJob = null
            val callback = finalCallbacks.remove(utteranceId)
            if (callback != null) {
                mainHandler.post {
                    if (!isReleased.get()) {
                        callback()
                    }
                }
            }
        }
    }

    private fun startSpeechPulseWave() {
        speechPulseJob?.cancel()
        speechPulseJob = scope.launch {
            var t = 0.0
            while (isActive && _isSpeaking.value && !isReleased.get()) {
                val wave = (0.48 + 0.24 * sin(t * 9.5) + 0.16 * cos(t * 15.2) + 0.08 * sin(t * 23.0))
                    .toFloat()
                    .coerceIn(0.18f, 0.96f)
                emitAmplitude(wave)
                t += 0.033
                delay(33L)
            }
        }
    }

    private fun stopSpeechPulseWave() {
        speechPulseJob?.cancel()
        speechPulseJob = null
    }

    private fun emitAmplitude(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        _amplitude.value = clamped
        val listener = globalAmplitudeListener
        if (listener != null) {
            mainHandler.post { listener(clamped) }
        }
    }

    private fun applyTtsTuning(engine: TextToSpeech?) {
        if (engine == null) return
        try {
            engine.setPitch(FIXED_PITCH)
            engine.setSpeechRate(FIXED_SPEECH_RATE)
        } catch (_: Exception) {
            // Keep running if OEM TTS rejects custom pitch/rate bounds.
        }
    }

    fun setAmplitudeListener(listener: ((Float) -> Unit)?) {
        globalAmplitudeListener = listener
    }

    fun setFillerVoiceEnabled(enabled: Boolean) {
        _isFillerVoiceEnabled.value = enabled
        prefs.edit().putBoolean(KEY_FILLER_VOICE_ENABLED, enabled).apply()
        if (!enabled) {
            cancelFillerTimer()
        }
    }

    fun isFillerEnabled(): Boolean = _isFillerVoiceEnabled.value

    fun stopListening() {
        mainHandler.post {
            listenSessionSeq += 1
            _isListening.value = false
            if (!_isSpeaking.value) {
                emitAmplitude(0f)
            }
            destroyRecognizerOnMain()
        }
    }

    fun startListening(
        onTranscript: (String) -> Unit,
        onError: (String) -> Unit,
        onAmplitude: ((Float) -> Unit)? = null,
        onPartialResult: ((String) -> Unit)? = null,
    ) {
        startListeningInternal(
            sessionId = ++listenSessionSeq,
            silenceRetryUsed = false,
            onTranscript = onTranscript,
            onError = onError,
            onAmplitude = onAmplitude,
            onPartialResult = onPartialResult,
        )
    }

    private fun startListeningInternal(
        sessionId: Int,
        silenceRetryUsed: Boolean,
        onTranscript: (String) -> Unit,
        onError: (String) -> Unit,
        onAmplitude: ((Float) -> Unit)?,
        onPartialResult: ((String) -> Unit)?,
    ) {
        mainHandler.post {
            if (isReleased.get() || sessionId != listenSessionSeq) return@post
            cancelFillerTimer()
            stopTtsPlayback()

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                _isListening.value = false
                emitAmplitude(0f)
                onError("सर, इस डिवाइस पर Speech Recognition उपलब्ध नहीं है।")
                return@post
            }

            destroyRecognizerOnMain()

            try {
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                speechRecognizer = recognizer
                recognizer.setRecognitionListener(
                    object : RecognitionListener {
                        private var delivered = false

                        override fun onReadyForSpeech(params: Bundle?) {
                            if (sessionId == listenSessionSeq) {
                                _isListening.value = true
                            }
                        }

                        override fun onBeginningOfSpeech() {
                            if (sessionId == listenSessionSeq) {
                                _isListening.value = true
                            }
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            if (sessionId != listenSessionSeq) return
                            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                            _amplitude.value = normalized
                            onAmplitude?.invoke(normalized)
                            globalAmplitudeListener?.invoke(normalized)
                        }

                        override fun onBufferReceived(buffer: ByteArray?) = Unit

                        override fun onEndOfSpeech() {
                            if (sessionId != listenSessionSeq) return
                            _isListening.value = false
                            emitAmplitude(0f)
                            onAmplitude?.invoke(0f)
                        }

                        override fun onError(error: Int) {
                            if (sessionId != listenSessionSeq) {
                                destroyRecognizerOnMain()
                                return
                            }
                            _isListening.value = false
                            emitAmplitude(0f)
                            onAmplitude?.invoke(0f)
                            if (delivered) {
                                destroyRecognizerOnMain()
                                return
                            }
                            // Do not fail immediately on brief silence — silently retry once
                            val isBriefSilence = error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                            if (isBriefSilence && !silenceRetryUsed && !isReleased.get()) {
                                delivered = true
                                destroyRecognizerOnMain()
                                mainHandler.postDelayed(
                                    {
                                        if (sessionId == listenSessionSeq && !isReleased.get()) {
                                            startListeningInternal(
                                                sessionId = sessionId,
                                                silenceRetryUsed = true,
                                                onTranscript = onTranscript,
                                                onError = onError,
                                                onAmplitude = onAmplitude,
                                                onPartialResult = onPartialResult,
                                            )
                                        }
                                    },
                                    SILENCE_RETRY_DELAY_MS,
                                )
                                return
                            }
                            delivered = true
                            destroyRecognizerOnMain()
                            onError(mapRecognizerError(error))
                        }

                        override fun onResults(results: Bundle?) {
                            if (sessionId != listenSessionSeq) {
                                destroyRecognizerOnMain()
                                return
                            }
                            _isListening.value = false
                            emitAmplitude(0f)
                            onAmplitude?.invoke(0f)
                            if (delivered) return
                            val matches = results
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.map { it.trim() }
                                ?.filter { it.isNotEmpty() }
                                .orEmpty()
                            delivered = true
                            destroyRecognizerOnMain()
                            if (matches.isNotEmpty()) {
                                val (bestCandidate, _) = LocalCommandParser.bestMatchingCandidate(matches)
                                onTranscript(bestCandidate)
                            } else {
                                onError("बॉस, आवाज़ साफ़ नहीं सुनाई दी। कृपया दोबारा बोलें।")
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            if (sessionId != listenSessionSeq) return
                            val partial = partialResults
                                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull { it.isNotBlank() }
                                ?.trim()
                            if (!partial.isNullOrEmpty()) {
                                onPartialResult?.invoke(partial)
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) = Unit
                    },
                )

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, LOCALE_HINDI_TAG)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, LOCALE_HINDI_TAG)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                    putExtra(
                        RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                        COMPLETE_SILENCE_MS,
                    )
                    putExtra(
                        RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                        POSSIBLY_COMPLETE_SILENCE_MS,
                    )
                }

                _isListening.value = true
                recognizer.startListening(intent)
            } catch (e: Exception) {
                _isListening.value = false
                emitAmplitude(0f)
                onAmplitude?.invoke(0f)
                destroyRecognizerOnMain()
                onError(e.localizedMessage ?: "माइक्रोफ़ोन शुरू नहीं हो सका।")
            }
        }
    }

    fun startFillerTimer() {
        cancelFillerTimer()
        finalDelivered.set(false)
        retrySpoken.set(false)

        if (!_isFillerVoiceEnabled.value || isReleased.get()) return

        fillerTimerJob = scope.launch {
            delay(FILLER_DELAY_MS)
            if (!finalDelivered.get() &&
                !retrySpoken.get() &&
                _isFillerVoiceEnabled.value &&
                !isReleased.get()
            ) {
                val filler = FILLER_PHRASES[Random.nextInt(FILLER_PHRASES.size)]
                speakOnMain(text = filler, utteranceId = UTTERANCE_FILLER, flush = true)
            }
        }
    }

    fun speakRetryFiller() {
        cancelFillerTimer()
        if (finalDelivered.get() || !_isFillerVoiceEnabled.value || isReleased.get()) return
        if (retrySpoken.compareAndSet(false, true)) {
            speakOnMain(
                text = RETRY_FILLER_PHRASE,
                utteranceId = UTTERANCE_RETRY_FILLER,
                flush = true,
            )
        }
    }

    fun speakFinal(text: String, onFinished: (() -> Unit)? = null) {
        finalDelivered.set(true)
        cancelFillerTimer()
        finalFallbackJob?.cancel()
        finalFallbackJob = null
        finalCallbacks.clear()

        val cleaned = text.trim()
        if (cleaned.isEmpty() || isReleased.get()) {
            stopTtsPlayback()
            onFinished?.let { mainHandler.post(it) }
            return
        }

        mainHandler.post {
            if (isReleased.get()) return@post
            try {
                applyTtsTuning(tts)
                tts?.stop()
                if (isTtsReady.get()) {
                    val utteranceId = "${UTTERANCE_FINAL_PREFIX}_${++finalUtteranceSeq}"
                    if (onFinished != null) {
                        finalCallbacks[utteranceId] = onFinished
                        // Safety fallback in case OEM TTS engine never invokes onDone
                        val estimatedMs = (cleaned.length * 85L).coerceIn(2200L, 14000L)
                        finalFallbackJob = scope.launch {
                            delay(estimatedMs)
                            val pending = finalCallbacks.remove(utteranceId)
                            if (pending != null) {
                                stopSpeechPulseWave()
                                _isSpeaking.value = false
                                emitAmplitude(0f)
                                mainHandler.post {
                                    if (!isReleased.get()) pending()
                                }
                            }
                        }
                    }
                    tts?.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                } else {
                    onFinished?.invoke()
                }
            } catch (_: Exception) {
                onFinished?.invoke()
            }
        }
    }

    fun stopAll() {
        finalDelivered.set(true)
        cancelFillerTimer()
        finalFallbackJob?.cancel()
        finalFallbackJob = null
        finalCallbacks.clear()
        stopTtsPlayback()
        mainHandler.post {
            listenSessionSeq += 1
            _isListening.value = false
            _isSpeaking.value = false
            emitAmplitude(0f)
            destroyRecognizerOnMain()
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        stopAll()
        globalAmplitudeListener = null
        scope.cancel()
        mainHandler.post {
            try {
                tts?.shutdown()
            } catch (_: Exception) {
                // Ignore shutdown failure.
            } finally {
                tts = null
                isTtsReady.set(false)
            }
        }
    }

    private fun cancelFillerTimer() {
        fillerTimerJob?.cancel()
        fillerTimerJob = null
    }

    private fun speakOnMain(text: String, utteranceId: String, flush: Boolean) {
        mainHandler.post {
            if (isReleased.get() || !isTtsReady.get()) return@post
            if (!utteranceId.startsWith(UTTERANCE_FINAL_PREFIX) && finalDelivered.get()) return@post
            try {
                applyTtsTuning(tts)
                val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                tts?.speak(text, queueMode, null, utteranceId)
            } catch (_: Exception) {
                // Fail silently to avoid crashing during audio focus issues.
            }
        }
    }

    private fun stopTtsPlayback() {
        stopSpeechPulseWave()
        _isSpeaking.value = false
        emitAmplitude(0f)
        mainHandler.post {
            try {
                tts?.stop()
            } catch (_: Exception) {
                // Ignore stop failure.
            }
        }
    }

    private fun destroyRecognizerOnMain() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
            // Ignore cleanup failure.
        } finally {
            speechRecognizer = null
        }
    }

    private fun mapRecognizerError(errorCode: Int): String = when (errorCode) {
        SpeechRecognizer.ERROR_AUDIO -> "ऑडियो रिकॉर्ड करने में दिक्कत हुई।"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "माइक्रोफ़ोन अनुमति आवश्यक है।"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "नेटवर्क धीमा है बॉस, आवाज़ प्रोसेस नहीं हो पाई।"
        SpeechRecognizer.ERROR_NO_MATCH -> "बॉस, आपकी आवाज़ समझ नहीं आई। कृपया फिर से बोलें।"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "स्पीच इंजन अभी व्यस्त है।"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "कुछ सुनाई नहीं दिया सर, दोबारा प्रयास करें।"
        else -> "आवाज़ पहचानने में त्रुटि आई (code $errorCode)।"
    }

    companion object {
        const val FIXED_PITCH = 0.88f
        const val FIXED_SPEECH_RATE = 0.84f

        private const val PREFS_NAME = "daksh_voice_prefs"
        private const val KEY_FILLER_VOICE_ENABLED = "filler_voice_enabled"
        private const val LOCALE_HINDI_TAG = "hi-IN"
        private const val FILLER_DELAY_MS = 1200L
        private const val SILENCE_RETRY_DELAY_MS = 250L
        private const val COMPLETE_SILENCE_MS = 2500L
        private const val POSSIBLY_COMPLETE_SILENCE_MS = 2000L

        private const val UTTERANCE_FILLER = "daksh_filler"
        private const val UTTERANCE_RETRY_FILLER = "daksh_retry_filler"
        private const val UTTERANCE_FINAL_PREFIX = "daksh_final"

        private val MALE_TOKENS = listOf(
            "male", "hid", "hie", "prabhat", "madhur", "rishi", "arjun", "mohan", "hemant", "amit",
        )
        private val FEMALE_TOKENS = listOf(
            "female", "hia", "hic", "hif", "swara", "aditi", "priya", "neerja", "kalpana", "lekha",
        )

        private val FILLER_PHRASES = listOf(
            "हां जी बॉस, देख रहा हूँ...",
            "एक सेकंड सर, प्रोसेस हो रहा है...",
            "बस हो रहा है जी...",
        )

        private const val RETRY_FILLER_PHRASE =
            "नेट थोड़ा धीमा है बॉस, फिर से ट्राई कर रहा हूँ..."
    }
}
