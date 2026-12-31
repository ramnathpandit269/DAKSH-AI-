package com.daksh.assistant.voice

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.brain.NetworkUtils
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.PersonaVoiceGender
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.system.KeepAwakeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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

    private val listeningWakeToken = "voice_listen:${System.identityHashCode(this)}"
    private val speakingWakeToken = "voice_speak:${System.identityHashCode(this)}"

    private fun setListeningActive(active: Boolean) {
        if (_isListening.value != active) {
            _isListening.value = active
        }
        KeepAwakeController.setActive(appContext, listeningWakeToken, active, holdWakeLock = true)
    }

    private fun setSpeakingActive(active: Boolean) {
        if (_isSpeaking.value != active) {
            _isSpeaking.value = active
        }
        KeepAwakeController.setActive(appContext, speakingWakeToken, active, holdWakeLock = true)
    }

    private val isTtsReady = AtomicBoolean(false)

    private fun setTtsReady(ready: Boolean) {
        isTtsReady.set(ready)
        _isTtsInitializedFlow.value = ready
    }
    private val isTtsInitializing = AtomicBoolean(false)
    private val finalDelivered = AtomicBoolean(false)
    private val isReleased = AtomicBoolean(false)
    private val retrySpoken = AtomicBoolean(false)

    private var tts: TextToSpeech? = null
    private val voiceBoostEnabled = AtomicBoolean(true)
    private var audioFocusRequest: AudioFocusRequest? = null
    @Volatile
    private var hasAudioFocus = false
    private var ttsInitRetryCount = 0
    private var forceSystemDefaultTts = false
    private var pendingSpeech: PendingSpeech? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var mediaRecorder: MediaRecorder? = null
    private var activeRecordingFile: File? = null
    private var recordingStopJob: Job? = null
    private var recordingAmpJob: Job? = null
    private val isHighAccuracyRecording = AtomicBoolean(false)
    private var fillerTimerJob: Job? = null
    private var speechPulseJob: Job? = null
    private var finalFallbackJob: Job? = null

    private var globalAmplitudeListener: ((Float) -> Unit)? = null
    private val finalCallbacks = ConcurrentHashMap<String, () -> Unit>()
    private val activeStreamUtterances = ConcurrentHashMap.newKeySet<String>()
    private val finalUtteranceSeq = AtomicInteger(0)
    private val listenSessionSeq = AtomicInteger(0)
    private var pendingStreamFinishCallback: (() -> Unit)? = null
    private var lastStreamUtteranceId: String? = null
    private var streamCharBudget: Int = 0
    private var streamFallbackJob: Job? = null
    private var chunkWatchdogJob: Job? = null
    private val streamFirstChunkSent = AtomicBoolean(false)

    // Optional Gemini Native Audio TTS playback state (falls back silently to local TTS on any failure/timeout)
    private val geminiPlayerLock = Any()
    private var geminiPlayer: MediaPlayer? = null
    private var geminiEnhancer: LoudnessEnhancer? = null
    private var geminiActiveFile: File? = null
    private var geminiJob: Job? = null
    private var geminiStreamJob: Job? = null
    private var geminiStreamChannel: Channel<String>? = null
    private var geminiStreamFinishCallback: (() -> Unit)? = null
    private val geminiSpeechSeq = AtomicInteger(0)
    private val geminiStreamActive = AtomicBoolean(false)
    @Volatile
    private var geminiStreamFallenBack = false

    @Volatile
    private var lastStepCueAtMs: Long = 0L
    @Volatile
    private var lastStepCueText: String = ""

    @Volatile
    private var currentVoiceGender: PersonaVoiceGender = PersonaVoiceGender.MALE

    @Volatile
    private var usingPitchFallbackForGender = false

    private val hindiLocale: Locale = Locale.forLanguageTag(LOCALE_HINDI_TAG)

    private data class PendingSpeech(
        val text: String,
        val utteranceId: String,
        val flush: Boolean,
        val isFinal: Boolean,
        val onFinished: (() -> Unit)?,
        val replayedAfterReinit: Boolean = false,
    )

    init {
        UserPrefs.init(appContext)
        PersonaRegistry.init(appContext)
        GeminiTtsClient.initPrefs(appContext)
        ElevenLabsVoiceClient.initPrefs(appContext)
        currentVoiceGender = PersonaRegistry.getActiveVoiceGender(appContext)
        scope.launch {
            GeminiTtsClient.warmUpIo(appContext)
            ElevenLabsVoiceClient.warmUpIo(appContext)
        }
        mainHandler.postDelayed({
            if (!isReleased.get()) {
                initTts(isRetry = false)
            }
        }, 350L)
        observePersonaVoiceChanges()
        observeVoiceBoostChanges()
    }

    private fun observeVoiceBoostChanges() {
        scope.launch {
            UserPrefs.voiceBoostFlow.collect { enabled ->
                runOnMain {
                    if (isReleased.get()) return@runOnMain
                    applyLoudnessBoost(enabled)
                }
            }
        }
    }

    private fun observePersonaVoiceChanges() {
        scope.launch {
            combine(
                PersonaRegistry.activePersonaFlow,
                PersonaRegistry.voiceMapFlow,
            ) { activePersona, voiceMap ->
                activePersona.id to (voiceMap[activePersona.id] ?: activePersona.defaultVoice)
            }.collect { (_, desiredGender) ->
                GeminiTtsClient.onAvatarGenderChanged(appContext, desiredGender)
                currentVoiceGender = desiredGender
                runOnMain {
                    val engine = tts
                    if (isTtsReady.get() && engine != null && !isReleased.get()) {
                        configureHindiVoice(engine, desiredGender)
                        applyTtsTuning(engine)
                    }
                }
            }
        }
    }

    private fun initTts(isRetry: Boolean) {
        if (isReleased.get()) return
        if (!isRetry && isTtsReady.get() && tts != null) return
        if (!isTtsInitializing.compareAndSet(false, true)) return

        runOnMain {
            if (isReleased.get()) {
                isTtsInitializing.set(false)
                return@runOnMain
            }
            try {
                try {
                    tts?.shutdown()
                } catch (_: Exception) {
                    // Ignore previous instance shutdown error.
                }
                tts = null
                setTtsReady(false)

                val useGoogleTts = !forceSystemDefaultTts && isGoogleTtsInstalled()
                val engineLabel = if (useGoogleTts) GOOGLE_TTS_PACKAGE else "system_default"
                lateinit var newEngine: TextToSpeech
                val initListener = TextToSpeech.OnInitListener { status ->
                    runOnMain {
                        isTtsInitializing.set(false)
                        if (isReleased.get()) {
                            try {
                                newEngine.shutdown()
                            } catch (_: Exception) {
                            }
                            return@runOnMain
                        }
                        if (status == TextToSpeech.SUCCESS) {
                            ttsInitRetryCount = 0
                            tts = newEngine
                            Log.i(TAG, "TTS initialized using $engineLabel")
                            configureAudioAttributes(newEngine)
                            configureHindiVoice(newEngine, currentVoiceGender)
                            applyTtsTuning(newEngine)
                            attachUtteranceListener(newEngine)
                            setTtsReady(true)

                            val queued = pendingSpeech
                            pendingSpeech = null
                            if (queued != null) {
                                dispatchQueuedSpeechOnMain(queued)
                            }
                        } else {
                            setTtsReady(false)
                            recordTtsError(
                                "TTS init failed ($engineLabel, status=$status, attempt=${ttsInitRetryCount + 1}/$MAX_TTS_INIT_RETRIES)",
                            )
                            try {
                                newEngine.shutdown()
                            } catch (_: Exception) {
                            }
                            tts = null
                            if (useGoogleTts) {
                                // Fall back immediately to system default TTS engine
                                forceSystemDefaultTts = true
                                ttsInitRetryCount = 0
                                mainHandler.post { initTts(isRetry = true) }
                            } else if (ttsInitRetryCount < MAX_TTS_INIT_RETRIES) {
                                val delayMs = (ttsInitRetryCount + 1) * TTS_RETRY_BACKOFF_MS
                                ttsInitRetryCount += 1
                                mainHandler.postDelayed({ initTts(isRetry = true) }, delayMs)
                            } else {
                                val queued = pendingSpeech
                                pendingSpeech = null
                                if (queued?.onFinished != null) {
                                    queued.onFinished.invoke()
                                }
                            }
                        }
                    }
                }
                newEngine = if (useGoogleTts) {
                    try {
                        TextToSpeech(appContext, initListener, GOOGLE_TTS_PACKAGE)
                    } catch (e: Exception) {
                        recordTtsError("Google TTS bind failed, falling back: ${e.message ?: e.javaClass.simpleName}")
                        forceSystemDefaultTts = true
                        TextToSpeech(appContext, initListener)
                    }
                } else {
                    TextToSpeech(appContext, initListener)
                }
                tts = newEngine
            } catch (e: Exception) {
                isTtsInitializing.set(false)
                setTtsReady(false)
                recordTtsError("TTS init exception: ${e.message ?: e.javaClass.simpleName}")
                if (!forceSystemDefaultTts) {
                    forceSystemDefaultTts = true
                    ttsInitRetryCount = 0
                    mainHandler.post { initTts(isRetry = true) }
                } else if (ttsInitRetryCount < MAX_TTS_INIT_RETRIES) {
                    val delayMs = (ttsInitRetryCount + 1) * TTS_RETRY_BACKOFF_MS
                    ttsInitRetryCount += 1
                    mainHandler.postDelayed({ initTts(isRetry = true) }, delayMs)
                }
            }
        }
    }

    private fun isGoogleTtsInstalled(): Boolean = try {
        appContext.packageManager.getPackageInfo(GOOGLE_TTS_PACKAGE, 0)
        true
    } catch (_: Exception) {
        false
    }

    private fun configureAudioAttributes(engine: TextToSpeech) {
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            engine.setAudioAttributes(attrs)
        } catch (e: Exception) {
            recordTtsError("AudioAttributes error: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun requestAudioFocusDuck() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                val req = audioFocusRequest ?: AudioFocusRequest.Builder(
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                )
                    .setAudioAttributes(attrs)
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener { /* Keep speaking cleanly */ }
                    .build()
                    .also { audioFocusRequest = it }
                audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
            if (granted) {
                hasAudioFocus = true
            }
        } catch (_: Exception) {
            // Do not block speech if AudioFocus fails on OEM ROMs.
        }
    }

    private fun abandonAudioFocusSafe() {
        if (!hasAudioFocus && audioFocusRequest == null) return
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { req ->
                    audioManager.abandonAudioFocusRequest(req)
                }
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
            // Ignore abandon error.
        } finally {
            hasAudioFocus = false
        }
    }

    private fun applyLoudnessBoost(enabled: Boolean) {
        // Avoid deprecated global output-mix session 0 LoudnessEnhancer(0):
        // AudioFlinger rejects it on modern Android/emulators (status -1 / initCheck failed -3),
        // and TextToSpeech does not expose a per-utterance audio session ID.
        // Voice clarity/volume is applied via KEY_PARAM_VOLUME = 1.0f on STREAM_MUSIC instead.
        voiceBoostEnabled.set(enabled)
    }

    private fun releaseLoudnessBoost() {
        // No global AudioEffect handle held.
    }

    private fun checkAudioVolumeDiagnostics() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val musicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (musicVol == 0) {
                recordTtsError("Media/TTS volume is 0 (muted) — audio will be silent until raised")
            }
        } catch (_: Exception) {
            // Ignore diagnostic check error.
        }
    }

    private fun buildSpeakParams(): Bundle = Bundle().apply {
        putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
    }

    private fun configureHindiVoice(
        engine: TextToSpeech,
        gender: PersonaVoiceGender = PersonaRegistry.getActiveVoiceGender(appContext),
    ) {
        currentVoiceGender = gender
        val langResult = engine.setLanguage(hindiLocale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            val reason = if (langResult == TextToSpeech.LANG_MISSING_DATA) {
                "hi-IN TTS language data missing"
            } else {
                "hi-IN TTS language not supported"
            }
            recordTtsError("$reason — falling back to default locale")
            engine.setLanguage(Locale.getDefault())
        }

        val (bestVoice, distinctGenderFound) = try {
            selectBestHindiVoiceForGender(engine.voices.orEmpty(), gender)
        } catch (e: Exception) {
            recordTtsError("TTS voice list error: ${e.message ?: e.javaClass.simpleName}")
            null to false
        }
        usingPitchFallbackForGender = !distinctGenderFound
        if (bestVoice != null) {
            try {
                engine.voice = bestVoice
                _selectedVoiceName.value = bestVoice.name
            } catch (e: Exception) {
                recordTtsError("Voice set failed (${bestVoice.name}): ${e.message ?: "error"}")
            }
        }
    }

    private fun selectBestHindiVoiceForGender(
        voices: Set<Voice>,
        targetGender: PersonaVoiceGender,
    ): Pair<Voice?, Boolean> {
        val hindiVoices = voices.filter { voice ->
            val lang = voice.locale?.language.orEmpty()
            lang.equals("hi", ignoreCase = true) ||
                voice.name.startsWith("hi-", ignoreCase = true) ||
                voice.name.startsWith("hi_", ignoreCase = true)
        }
        if (hindiVoices.isEmpty()) return null to false

        val explicitGenderMatches = hindiVoices.filter { voice ->
            isExplicitGenderVoice(voice, targetGender)
        }
        if (explicitGenderMatches.isNotEmpty()) {
            val best = explicitGenderMatches.maxByOrNull { scoreHindiVoice(it, targetGender) }
            return best to true
        }

        val bestFallback = hindiVoices.maxByOrNull { scoreHindiVoice(it, targetGender) }
        return bestFallback to false
    }

    private fun isExplicitGenderVoice(voice: Voice, targetGender: PersonaVoiceGender): Boolean {
        val name = voice.name.lowercase(Locale.ROOT)
        val featuresText = voice.features?.joinToString(" ")?.lowercase(Locale.ROOT).orEmpty()
        val combined = "$name $featuresText"
        val isExplicitFemale = FEMALE_TOKENS.any { token -> combined.contains(token) }
        val isExplicitMale = MALE_TOKENS.any { token -> combined.contains(token) }
        return when (targetGender) {
            PersonaVoiceGender.MALE -> isExplicitMale && !isExplicitFemale
            PersonaVoiceGender.FEMALE -> isExplicitFemale && !isExplicitMale
        }
    }

    private fun scoreHindiVoice(voice: Voice, targetGender: PersonaVoiceGender): Int {
        val name = voice.name.lowercase(Locale.ROOT)
        var score = 0

        if (voice.locale?.country.equals("IN", ignoreCase = true)) {
            score += 40
        }

        val isExplicitFemale = FEMALE_TOKENS.any { token -> name.contains(token) }
        val isExplicitMale = MALE_TOKENS.any { token -> name.contains(token) }
        val matchesTarget = (targetGender == PersonaVoiceGender.MALE && isExplicitMale) ||
            (targetGender == PersonaVoiceGender.FEMALE && isExplicitFemale)
        val matchesOpposite = (targetGender == PersonaVoiceGender.MALE && isExplicitFemale) ||
            (targetGender == PersonaVoiceGender.FEMALE && isExplicitMale)

        if (matchesTarget) {
            score += 120
        } else if (matchesOpposite) {
            score -= 100
        }

        // Strongly prefer offline/local voices for fast, reliable zero-internet confirmation speech
        if (!voice.isNetworkConnectionRequired) {
            score += 80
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
                    setSpeakingActive(true)
                    startSpeechPulseWave()
                }

                override fun onDone(utteranceId: String?) {
                    handleUtteranceEnded(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    recordTtsError("TTS playback error (id=${utteranceId ?: "none"})")
                    handleUtteranceEnded(utteranceId)
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    recordTtsError("TTS playback error: ${mapTtsErrorCode(errorCode)} (code=$errorCode)")
                    handleUtteranceEnded(utteranceId)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    handleUtteranceEnded(utteranceId)
                }
            },
        )
    }

    private fun handleUtteranceEnded(utteranceId: String?) {
        if (utteranceId != null) {
            activeStreamUtterances.remove(utteranceId)
        }
        val stillHasQueuedStream = utteranceId != null &&
            utteranceId.startsWith(UTTERANCE_STREAM_PREFIX) &&
            activeStreamUtterances.isNotEmpty()
        if (!stillHasQueuedStream) {
            cancelChunkWatchdog()
            stopSpeechPulseWave()
            abandonAudioFocusSafe()
            setSpeakingActive(false)
            emitAmplitude(0f)
        } else {
            scheduleChunkWatchdog()
        }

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
        } else if (utteranceId != null &&
            utteranceId.startsWith(UTTERANCE_STREAM_PREFIX) &&
            activeStreamUtterances.isEmpty() &&
            pendingStreamFinishCallback != null
        ) {
            streamFallbackJob?.cancel()
            streamFallbackJob = null
            lastStreamUtteranceId = null
            streamCharBudget = 0
            val callback = pendingStreamFinishCallback
            pendingStreamFinishCallback = null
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
            val activePersonaId = PersonaRegistry.getActivePersona(appContext).id.lowercase()
            val basePitch = if (usingPitchFallbackForGender) {
                when (currentVoiceGender) {
                    PersonaVoiceGender.MALE -> FALLBACK_PITCH_MALE
                    PersonaVoiceGender.FEMALE -> FALLBACK_PITCH_FEMALE
                }
            } else {
                FIXED_PITCH
            }
            val personaPitchOffset = when (activePersonaId) {
                "ultron" -> -0.10f
                "venom" -> -0.14f
                "rudra" -> -0.05f
                "maya" -> 0.06f
                "friday" -> 0.02f
                else -> 0.0f
            }
            val personaRate = when (activePersonaId) {
                "ultron" -> 0.96f
                "venom" -> 0.94f
                "rudra" -> 1.08f
                "friday" -> 1.08f
                "maya" -> 1.02f
                else -> FIXED_SPEECH_RATE
            }
            engine.setPitch((basePitch + personaPitchOffset).coerceIn(0.75f, 1.35f))
            engine.setSpeechRate(personaRate.coerceIn(0.85f, 1.25f))
        } catch (e: Exception) {
            recordTtsError("TTS pitch/rate error: ${e.message ?: e.javaClass.simpleName}")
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

    fun isRecordingHighAccuracy(): Boolean = isHighAccuracyRecording.get()

    /**
     * Cancels active mic capture if media playback (e.g. YouTube video) is currently outputting audio,
     * preventing playback audio from looping back into the recognizer.
     */
    fun cancelMicIfMediaPlaying(): Boolean {
        val playing = runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.isMusicActive == true
        }.getOrDefault(false)
        if (playing) {
            stopListening()
        }
        return playing
    }

    fun startHighAccuracyRecording(
        maxDurationMs: Long = 8000L,
        onAutoStop: (File) -> Unit,
        onError: (String) -> Unit,
        onAmplitude: ((Float) -> Unit)? = null,
    ): Boolean {
        if (isReleased.get()) return false
        cancelFillerTimer()
        stopTtsPlayback()
        listenSessionSeq.incrementAndGet()
        runOnMain { destroyRecognizerOnMain() }
        releaseMediaRecorder(deleteFile = true)

        val outFile = try {
            File(appContext.cacheDir, "daksh_voice_${System.currentTimeMillis()}.m4a")
        } catch (e: Exception) {
            onError(e.localizedMessage ?: "ऑडियो फ़ाइल नहीं बन सकी।")
            return false
        }

        val recorder = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(appContext)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
        } catch (e: Exception) {
            outFile.delete()
            onError(e.localizedMessage ?: "माइक्रोफ़ोन रिकॉर्डर शुरू नहीं हो सका।")
            return false
        }

        return try {
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            recorder.setAudioEncodingBitRate(64_000)
            recorder.setAudioSamplingRate(16_000)
            recorder.setOutputFile(outFile.absolutePath)
            recorder.setMaxDuration(maxDurationMs.toInt())
            recorder.prepare()
            recorder.start()

            mediaRecorder = recorder
            activeRecordingFile = outFile
            isHighAccuracyRecording.set(true)
            setListeningActive(true)

            recordingAmpJob?.cancel()
            recordingAmpJob = scope.launch {
                while (isActive && isHighAccuracyRecording.get()) {
                    val amp = runCatching {
                        val maxAmp = mediaRecorder?.maxAmplitude ?: 0
                        (maxAmp / 18_000f).coerceIn(0.08f, 1f)
                    }.getOrDefault(0.15f)
                    _amplitude.value = amp
                    onAmplitude?.invoke(amp)
                    globalAmplitudeListener?.invoke(amp)
                    delay(120L)
                }
            }

            recordingStopJob?.cancel()
            recordingStopJob = scope.launch {
                delay(maxDurationMs)
                if (isHighAccuracyRecording.get()) {
                    val recorded = stopHighAccuracyRecording()
                    if (recorded != null) {
                        onAutoStop(recorded)
                    } else {
                        onError("ऑडियो रिकॉर्डिंग खाली रही। कृपया दोबारा बोलें।")
                    }
                }
            }
            true
        } catch (e: Exception) {
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
            runCatching { outFile.delete() }
            mediaRecorder = null
            activeRecordingFile = null
            isHighAccuracyRecording.set(false)
            setListeningActive(false)
            emitAmplitude(0f)
            onError(e.localizedMessage ?: "माइक्रोफ़ोन रिकॉर्डिंग शुरू नहीं हो सकी।")
            false
        }
    }

    fun stopHighAccuracyRecording(): File? {
        recordingStopJob?.cancel()
        recordingStopJob = null
        recordingAmpJob?.cancel()
        recordingAmpJob = null
        val wasRecording = isHighAccuracyRecording.getAndSet(false)
        val recorder = mediaRecorder
        val file = activeRecordingFile
        mediaRecorder = null
        activeRecordingFile = null
        setListeningActive(false)
        emitAmplitude(0f)

        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
        }
        return if (wasRecording && file != null && file.exists() && file.length() > 512L) {
            file
        } else {
            runCatching { file?.delete() }
            null
        }
    }

    private fun releaseMediaRecorder(deleteFile: Boolean) {
        recordingStopJob?.cancel()
        recordingStopJob = null
        recordingAmpJob?.cancel()
        recordingAmpJob = null
        isHighAccuracyRecording.set(false)
        val recorder = mediaRecorder
        val file = activeRecordingFile
        mediaRecorder = null
        activeRecordingFile = null
        if (recorder != null) {
            runCatching { recorder.stop() }
            runCatching { recorder.reset() }
            runCatching { recorder.release() }
        }
        if (deleteFile) {
            runCatching { file?.delete() }
        }
    }

    fun stopListening() {
        val nextSeq = listenSessionSeq.incrementAndGet()
        releaseMediaRecorder(deleteFile = true)
        runOnMain {
            if (listenSessionSeq.get() != nextSeq) return@runOnMain
            setListeningActive(false)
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
        val sessionId = listenSessionSeq.incrementAndGet()
        startListeningInternal(
            sessionId = sessionId,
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
        runOnMain {
            if (isReleased.get() || sessionId != listenSessionSeq.get()) return@runOnMain
            cancelFillerTimer()
            stopTtsPlayback()

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                setListeningActive(false)
                emitAmplitude(0f)
                onError("${UserPrefs.getUserTitle(appContext)}, इस डिवाइस पर Speech Recognition उपलब्ध नहीं है।")
                return@runOnMain
            }

            destroyRecognizerOnMain()

            try {
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appContext)
                speechRecognizer = recognizer
                recognizer.setRecognitionListener(
                    object : RecognitionListener {
                        private var delivered = false

                        override fun onReadyForSpeech(params: Bundle?) {
                            if (sessionId == listenSessionSeq.get()) {
                                setListeningActive(true)
                            }
                        }

                        override fun onBeginningOfSpeech() {
                            if (sessionId == listenSessionSeq.get()) {
                                setListeningActive(true)
                            }
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            if (sessionId != listenSessionSeq.get()) return
                            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                            _amplitude.value = normalized
                            onAmplitude?.invoke(normalized)
                            globalAmplitudeListener?.invoke(normalized)
                        }

                        override fun onBufferReceived(buffer: ByteArray?) = Unit

                        override fun onEndOfSpeech() {
                            if (sessionId != listenSessionSeq.get()) return
                            setListeningActive(false)
                            emitAmplitude(0f)
                            onAmplitude?.invoke(0f)
                        }

                        override fun onError(error: Int) {
                            if (sessionId != listenSessionSeq.get()) {
                                destroyRecognizerOnMain()
                                return
                            }
                            setListeningActive(false)
                            emitAmplitude(0f)
                            onAmplitude?.invoke(0f)
                            if (delivered) {
                                destroyRecognizerOnMain()
                                return
                            }
                            // Destroy and recreate cleanly once on transient recognition errors so engine never hangs
                            val isTransientError = error == SpeechRecognizer.ERROR_NO_MATCH ||
                                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
                            if (isTransientError && !silenceRetryUsed && !isReleased.get()) {
                                delivered = true
                                destroyRecognizerOnMain()
                                val retryDelay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                                    BUSY_RETRY_DELAY_MS
                                } else {
                                    SILENCE_RETRY_DELAY_MS
                                }
                                mainHandler.postDelayed(
                                    {
                                        if (sessionId == listenSessionSeq.get() && !isReleased.get()) {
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
                                    retryDelay,
                                )
                                return
                            }
                            delivered = true
                            destroyRecognizerOnMain()
                            onError(mapRecognizerError(error))
                        }

                        override fun onResults(results: Bundle?) {
                            if (sessionId != listenSessionSeq.get()) {
                                destroyRecognizerOnMain()
                                return
                            }
                            setListeningActive(false)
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
                                onError("${UserPrefs.getUserTitle(appContext)}, आवाज़ साफ़ नहीं सुनाई दी। कृपया दोबारा बोलें।")
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            if (sessionId != listenSessionSeq.get()) return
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
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, MAX_STT_RESULTS)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                }

                setListeningActive(true)
                recognizer.startListening(intent)
            } catch (e: Exception) {
                setListeningActive(false)
                emitAmplitude(0f)
                onAmplitude?.invoke(0f)
                destroyRecognizerOnMain()
                onError(e.localizedMessage ?: "माइक्रोफ़ोन शुरू नहीं हो सका।")
            }
        }
    }

    fun beginStreamingSpeech() {
        finalDelivered.set(true)
        cancelFillerTimer()
        cancelGeminiPlayback(incrementSeq = true)
        cancelChunkWatchdog()
        finalFallbackJob?.cancel()
        finalFallbackJob = null
        streamFallbackJob?.cancel()
        streamFallbackJob = null
        finalCallbacks.clear()
        activeStreamUtterances.clear()
        pendingStreamFinishCallback = null
        lastStreamUtteranceId = null
        streamCharBudget = 0
        streamFirstChunkSent.set(false)
        geminiStreamFallenBack = false

        if (shouldUseGeminiTts()) {
            val seq = geminiSpeechSeq.incrementAndGet()
            val channel = Channel<String>(Channel.UNLIMITED)
            geminiStreamChannel = channel
            geminiStreamActive.set(true)
            geminiStreamFinishCallback = null
            geminiStreamJob = scope.launch {
                runGeminiStreamWorker(seq, channel)
            }
        }
    }

    fun speakStreamSentence(sentence: String) {
        val cleaned = stripMarkdownAndEmojiForTts(sentence)
        if (cleaned.isEmpty() || isReleased.get()) return
        finalDelivered.set(true)
        cancelFillerTimer()

        if (geminiStreamActive.get() && !geminiStreamFallenBack) {
            val channel = geminiStreamChannel
            if (channel != null && channel.trySend(cleaned).isSuccess) {
                return
            }
        }
        speakStreamSentenceOffline(cleaned)
    }

    private fun speakStreamSentenceOffline(cleaned: String) {
        val chunks = splitSpeechChunks(cleaned, MAX_TTS_CHUNK_CHARS)
        runOnMain {
            if (isReleased.get()) return@runOnMain
            for (chunk in chunks) {
                val utteranceId = "${UTTERANCE_STREAM_PREFIX}_${finalUtteranceSeq.incrementAndGet()}"
                activeStreamUtterances.add(utteranceId)
                lastStreamUtteranceId = utteranceId
                streamCharBudget += chunk.length + 12
                // QUEUE_FLUSH ONLY for the very first streamed chunk; QUEUE_ADD for all following chunks
                val shouldFlush = streamFirstChunkSent.compareAndSet(false, true)
                val item = PendingSpeech(
                    text = chunk,
                    utteranceId = utteranceId,
                    flush = shouldFlush,
                    isFinal = true,
                    onFinished = null,
                )
                if (isTtsReady.get() && tts != null) {
                    dispatchQueuedSpeechOnMain(item)
                } else {
                    pendingSpeech = item
                    ttsInitRetryCount = 0
                    initTts(isRetry = true)
                }
            }
        }
    }

    fun finishStreamingSpeech(onFinished: (() -> Unit)? = null) {
        if (geminiStreamActive.get() && !geminiStreamFallenBack) {
            geminiStreamFinishCallback = onFinished
            geminiStreamChannel?.close()
            return
        }
        finishStreamingSpeechOffline(onFinished)
    }

    private fun finishStreamingSpeechOffline(onFinished: (() -> Unit)?) {
        if (onFinished == null) return
        runOnMain {
            if (isReleased.get()) return@runOnMain
            if (activeStreamUtterances.isEmpty()) {
                streamFallbackJob?.cancel()
                streamFallbackJob = null
                lastStreamUtteranceId = null
                streamCharBudget = 0
                onFinished()
            } else {
                pendingStreamFinishCallback = onFinished
                scheduleStreamFallback(streamCharBudget)
            }
        }
    }

    fun speakThinkingFillerNow() {
        // Silenced robotic processing voice filler for a calmer, cleaner assistant experience.
        cancelFillerTimer()
        retrySpoken.set(false)
    }

    fun startFillerTimer() {
        // Silenced robotic thinking timer voice filler.
        cancelFillerTimer()
        retrySpoken.set(false)
    }

    fun speakRetryFiller() {
        // Silenced robotic retry filler.
        cancelFillerTimer()
    }

    fun speakNarration(text: String) {
        val cleaned = stripMarkdownAndEmojiForTts(text)
        if (cleaned.isEmpty() || isReleased.get()) return
        if (shouldUseGeminiTts()) {
            speakWithGeminiTtsOrFallback(
                cleanedText = cleaned,
                moodSourceText = text,
                isFinal = false,
                onFinished = null,
            )
            return
        }
        reportSpokenEngine(ActiveVoiceEngine.ANDROID_FALLBACK, "Offline / No Cloud Key")
        val utteranceId = "${UTTERANCE_NARRATION_PREFIX}_${finalUtteranceSeq.incrementAndGet()}"
        speakOnMain(cleaned, utteranceId = utteranceId, flush = true)
    }

    fun resetStepCueCooldown() {
        lastStepCueAtMs = 0L
        lastStepCueText = ""
        finalDelivered.set(false)
    }

    /**
     * Speaks a crisp 2-3 word status cue on major state changes with >= 2.5s cooldown,
     * suppressing repetitive wait/screen-watching spam.
     */
    fun speakStepCue(cue: String): Boolean {
        val cleaned = stripMarkdownAndEmojiForTts(cue).trim()
        if (cleaned.isEmpty() || isReleased.get() || finalDelivered.get()) return false
        if (NOISY_FILLER_CUE_TERMS.any { cleaned.contains(it, ignoreCase = true) }) return false
        if (!isFillerEnabled() || _isListening.value || _isSpeaking.value) return false
        val now = System.currentTimeMillis()
        if (now - lastStepCueAtMs < STEP_CUE_COOLDOWN_MS) return false
        if (cleaned == lastStepCueText && now - lastStepCueAtMs < STEP_CUE_DUPLICATE_WINDOW_MS) return false
        lastStepCueAtMs = now
        lastStepCueText = cleaned
        val utteranceId = "${UTTERANCE_NARRATION_PREFIX}_cue_${finalUtteranceSeq.incrementAndGet()}"
        speakOnMain(cleaned, utteranceId = utteranceId, flush = true)
        return true
    }

    suspend fun speakAndAwait(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || isReleased.get()) return
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                stopTtsPlayback()
            }
            speakFinal(cleaned) {
                if (cont.isActive) {
                    cont.resumeWith(Result.success(Unit))
                }
            }
        }
    }

    fun speakFinal(text: String, onFinished: (() -> Unit)? = null) {
        finalDelivered.set(true)
        cancelFillerTimer()
        cancelGeminiPlayback(incrementSeq = true)
        finalFallbackJob?.cancel()
        finalFallbackJob = null
        streamFallbackJob?.cancel()
        streamFallbackJob = null
        finalCallbacks.clear()
        activeStreamUtterances.clear()
        pendingStreamFinishCallback = null
        lastStreamUtteranceId = null
        streamCharBudget = 0

        val cleaned = stripMarkdownAndEmojiForTts(text)
        if (cleaned.isEmpty() || isReleased.get()) {
            stopTtsPlayback()
            onFinished?.let { mainHandler.post(it) }
            return
        }

        if (shouldUseGeminiTts()) {
            speakWithGeminiTtsOrFallback(
                cleanedText = cleaned,
                moodSourceText = text,
                isFinal = true,
                onFinished = onFinished,
            )
            return
        }

        reportSpokenEngine(ActiveVoiceEngine.ANDROID_FALLBACK, "Offline / No Cloud Key")
        speakFinalOfflineInternal(cleaned, onFinished)
    }

    /**
     * Speaks [text] strictly via built-in Android TextToSpeech (hi-IN, 0 API calls).
     * Used by chat message replay speaker buttons.
     */
    fun speakWithBuiltInTtsOnly(text: String, onFinished: (() -> Unit)? = null) {
        finalDelivered.set(true)
        cancelFillerTimer()
        cancelGeminiPlayback(incrementSeq = true)
        finalFallbackJob?.cancel()
        finalFallbackJob = null
        streamFallbackJob?.cancel()
        streamFallbackJob = null
        finalCallbacks.clear()
        activeStreamUtterances.clear()
        pendingStreamFinishCallback = null
        lastStreamUtteranceId = null
        streamCharBudget = 0

        val cleaned = stripMarkdownAndEmojiForTts(text)
        if (cleaned.isEmpty() || isReleased.get()) {
            stopTtsPlayback()
            onFinished?.let { mainHandler.post(it) }
            return
        }
        reportSpokenEngine(ActiveVoiceEngine.ANDROID_FALLBACK, "Replay (Local)")
        speakFinalOfflineInternal(cleaned, onFinished)
    }

    private fun speakFinalOfflineInternal(cleaned: String, onFinished: (() -> Unit)?) {
        if (isReleased.get()) return
        val chunks = splitSpeechChunks(cleaned, MAX_TTS_CHUNK_CHARS)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(cleaned.take(MAX_TTS_CHUNK_CHARS)) }

        runOnMain {
            if (isReleased.get()) return@runOnMain
            try {
                tts?.stop()
            } catch (_: Exception) {
                // Ignore pre-final stop failure.
            }
            streamCharBudget = 0
            if (chunks.size == 1) {
                val utteranceId = "${UTTERANCE_FINAL_PREFIX}_${finalUtteranceSeq.incrementAndGet()}"
                val item = PendingSpeech(
                    text = chunks.first(),
                    utteranceId = utteranceId,
                    flush = true,
                    isFinal = true,
                    onFinished = onFinished,
                )
                if (isTtsReady.get() && tts != null) {
                    dispatchQueuedSpeechOnMain(item)
                } else {
                    pendingSpeech = item
                    ttsInitRetryCount = 0
                    initTts(isRetry = true)
                    if (onFinished != null) {
                        scheduleFinalFallback(utteranceId, chunks.first().length + 30)
                        finalCallbacks[utteranceId] = onFinished
                    }
                }
            } else {
                // Multi-sentence uninterrupted queue: QUEUE_FLUSH first chunk, QUEUE_ADD every subsequent chunk
                pendingStreamFinishCallback = onFinished
                chunks.forEachIndexed { idx, chunk ->
                    val utteranceId = "${UTTERANCE_STREAM_PREFIX}_${finalUtteranceSeq.incrementAndGet()}"
                    activeStreamUtterances.add(utteranceId)
                    lastStreamUtteranceId = utteranceId
                    streamCharBudget += chunk.length + 12
                    val item = PendingSpeech(
                        text = chunk,
                        utteranceId = utteranceId,
                        flush = (idx == 0),
                        isFinal = true,
                        onFinished = null,
                    )
                    if (isTtsReady.get() && tts != null) {
                        dispatchQueuedSpeechOnMain(item)
                    } else if (idx == 0) {
                        pendingSpeech = item
                        ttsInitRetryCount = 0
                        initTts(isRetry = true)
                    }
                }
                if (onFinished != null) {
                    scheduleStreamFallback(streamCharBudget)
                }
            }
        }
    }

    private fun shouldUseGeminiTts(): Boolean {
        val online = NetworkUtils.isOnline(appContext)
        if (!online) return false
        return ElevenLabsVoiceClient.isReadyForSpeech(appContext) ||
            GeminiTtsClient.isReadyForSpeech(appContext)
    }

    private data class SynthesizedCloudAudio(
        val file: File,
        val engine: ActiveVoiceEngine,
        val detail: String,
    )

    /**
     * Strict sequential fallback synthesizer:
     * 1) ElevenLabs (if ON & has enabled keys -> eleven_multilingual_v2, round-robin Key 1 -> 2 -> 3 -> 1)
     * 2) Gemini Native Voice (if ON & has enabled keys -> 3.8-flash-tts / 3.8-flash-lite-tts, Key 1 -> 2 -> 3 -> 1)
     * Returns null ONLY when offline, keys are missing, or cloud APIs return errors.
     */
    private suspend fun synthesizeCloudAudioStrictOrder(
        chunk: String,
        moodSourceText: String,
        activeGender: PersonaVoiceGender,
    ): Pair<SynthesizedCloudAudio?, String> {
        if (!NetworkUtils.isOnline(appContext)) return null to "ऑफ़लाइन"

        val reasons = mutableListOf<String>()

        // 1) ElevenLabs priority
        if (ElevenLabsVoiceClient.isReadyForSpeech(appContext)) {
            val elResult = withTimeoutOrNull(GEMINI_TTS_TIMEOUT_GUARD_MS) {
                ElevenLabsVoiceClient.synthesizeToAudioFile(
                    context = appContext,
                    text = chunk,
                    genderOverride = activeGender,
                    isPreview = false,
                )
            } ?: ElevenLabsSynthesisResult.Failure(null, "timeout")
            when (elResult) {
                is ElevenLabsSynthesisResult.Success -> return SynthesizedCloudAudio(
                    file = elResult.audioFile,
                    engine = ActiveVoiceEngine.ELEVENLABS,
                    detail = elResult.usedKeyLabel ?: "ElevenLabs",
                ) to ""
                is ElevenLabsSynthesisResult.Failure -> {
                    val err = "ElevenLabs: ${elResult.httpCode?.let { "HTTP $it " }.orEmpty()}${elResult.detail}"
                    reasons.add(err)
                    Log.w(TAG, "ElevenLabs fallback -> Gemini/Android ($err)")
                }
            }
        }

        // 2) Gemini Native Voice fallback
        if (GeminiTtsClient.isReadyForSpeech(appContext)) {
            val geminiVoice = GeminiTtsClient.getVoiceNameForGender(appContext, activeGender)
            val gemResult = withTimeoutOrNull(GEMINI_TTS_TIMEOUT_GUARD_MS) {
                GeminiTtsClient.synthesizeToAudioFile(
                    context = appContext,
                    text = chunk,
                    moodSourceText = moodSourceText,
                    voiceNameOverride = geminiVoice,
                    isPreview = false,
                )
            } ?: GeminiSynthesisResult.Failure(null, "timeout")
            when (gemResult) {
                is GeminiSynthesisResult.Success -> return SynthesizedCloudAudio(
                    file = gemResult.audioFile,
                    engine = ActiveVoiceEngine.GEMINI_TTS,
                    detail = geminiVoice,
                ) to ""
                is GeminiSynthesisResult.Failure -> {
                    val err = "Gemini TTS: ${gemResult.httpCode?.let { "HTTP $it " }.orEmpty()}${gemResult.detail}"
                    reasons.add(err)
                    Log.w(TAG, "Gemini TTS fallback -> Android TTS ($err)")
                }
            }
        }

        val fallbackReason = if (reasons.isNotEmpty()) {
            reasons.joinToString(" | ")
        } else {
            "API key missing or disabled"
        }
        return null to fallbackReason
    }

    private fun speakWithGeminiTtsOrFallback(
        cleanedText: String,
        moodSourceText: String,
        isFinal: Boolean,
        onFinished: (() -> Unit)?,
    ) {
        val seq = geminiSpeechSeq.incrementAndGet()
        val activeGender = PersonaRegistry.getActiveVoiceGender(appContext)
        currentVoiceGender = activeGender

        if (!shouldUseGeminiTts()) {
            val reason = if (!NetworkUtils.isOnline(appContext)) "ऑफ़लाइन" else "API key missing or disabled"
            reportSpokenEngine(ActiveVoiceEngine.ANDROID_FALLBACK, reason)
            if (isFinal) {
                speakFinalOfflineInternal(cleanedText, onFinished)
            } else {
                val utteranceId = "${UTTERANCE_NARRATION_PREFIX}_${finalUtteranceSeq.incrementAndGet()}"
                speakOnMain(cleanedText, utteranceId = utteranceId, flush = true)
            }
            return
        }

        // Stop offline TTS & SpeechRecognizer cleanly before starting cloud TTS
        runOnMain {
            try {
                tts?.stop()
            } catch (_: Exception) {
            }
            if (speechRecognizer != null || _isListening.value) {
                listenSessionSeq.incrementAndGet()
                setListeningActive(false)
                destroyRecognizerOnMain()
            }
        }

        val chunks = if (cleanedText.length <= GEMINI_TTS_CHUNK_MAX_CHARS) {
            listOf(cleanedText)
        } else {
            splitSpeechChunks(cleanedText, GEMINI_TTS_CHUNK_MAX_CHARS)
                .ifEmpty { listOf(cleanedText.take(GEMINI_TTS_CHUNK_MAX_CHARS)) }
        }

        geminiJob = scope.launch {
            KeepAwakeController.setActive(appContext, speakingWakeToken, true, holdWakeLock = true)
            try {
                for (idx in chunks.indices) {
                    if (!isActive || isReleased.get() || seq != geminiSpeechSeq.get()) {
                        return@launch
                    }
                    val chunk = chunks[idx]
                    val (synth, failReason) = synthesizeCloudAudioStrictOrder(chunk, moodSourceText, activeGender)

                    if (!isActive || isReleased.get() || seq != geminiSpeechSeq.get()) {
                        return@launch
                    }

                    val playedOk = if (synth != null) {
                        reportSpokenEngine(synth.engine, synth.detail)
                        playGeminiFileAwait(seq, synth.file)
                    } else {
                        false
                    }

                    if (!isActive || isReleased.get() || seq != geminiSpeechSeq.get()) {
                        return@launch
                    }

                    if (!playedOk) {
                        reportSpokenEngine(ActiveVoiceEngine.ANDROID_FALLBACK, failReason.ifBlank { "Cloud playback failed" })
                        stopGeminiMediaPlayerOnly()
                        stopSpeechPulseWave()
                        abandonAudioFocusSafe()
                        setSpeakingActive(false)
                        emitAmplitude(0f)
                        val remaining = chunks.drop(idx).joinToString(" ").trim()
                        if (isFinal) {
                            speakFinalOfflineInternal(remaining.ifEmpty { cleanedText }, onFinished)
                        } else {
                            val uid = "${UTTERANCE_NARRATION_PREFIX}_${finalUtteranceSeq.incrementAndGet()}"
                            speakOnMain(remaining.ifEmpty { cleanedText }, utteranceId = uid, flush = true)
                        }
                        return@launch
                    }
                }

                if (isActive && !isReleased.get() && seq == geminiSpeechSeq.get()) {
                    stopSpeechPulseWave()
                    abandonAudioFocusSafe()
                    setSpeakingActive(false)
                    emitAmplitude(0f)
                    if (isFinal && onFinished != null) {
                        mainHandler.post {
                            if (!isReleased.get() && seq == geminiSpeechSeq.get()) {
                                onFinished()
                            }
                        }
                    }
                }
            } finally {
                if (seq == geminiSpeechSeq.get()) {
                    stopGeminiMediaPlayerOnly()
                    stopSpeechPulseWave()
                    abandonAudioFocusSafe()
                    setSpeakingActive(false)
                    emitAmplitude(0f)
                }
            }
        }
    }

    private suspend fun runGeminiStreamWorker(seq: Int, channel: Channel<String>) {
        var fellBack = false
        try {
            KeepAwakeController.setActive(appContext, speakingWakeToken, true, holdWakeLock = true)
            for (sentence in channel) {
                if (isReleased.get() || seq != geminiSpeechSeq.get()) return
                val activeGender = PersonaRegistry.getActiveVoiceGender(appContext)
                currentVoiceGender = activeGender
                if (!fellBack && shouldUseGeminiTts()) {
                    val (synth, failReason) = synthesizeCloudAudioStrictOrder(sentence, sentence, activeGender)
                    if (isReleased.get() || seq != geminiSpeechSeq.get()) return
                    val played = if (synth != null) {
                        reportSpokenEngine(synth.engine, synth.detail)
                        playGeminiFileAwait(seq, synth.file)
                    } else {
                        false
                    }
                    if (!played) {
                        fellBack = true
                        geminiStreamFallenBack = true
                        geminiStreamActive.set(false)
                        reportSpokenEngine(ActiveVoiceEngine.ANDROID_FALLBACK, failReason.ifBlank { "Cloud playback failed" })
                        stopGeminiMediaPlayerOnly()
                        stopSpeechPulseWave()
                        abandonAudioFocusSafe()
                        setSpeakingActive(false)
                        emitAmplitude(0f)
                        speakStreamSentenceOffline(sentence)
                    }
                } else {
                    fellBack = true
                    reportSpokenEngine(ActiveVoiceEngine.ANDROID_FALLBACK, if (!NetworkUtils.isOnline(appContext)) "ऑफ़लाइन" else "API key missing or disabled")
                    speakStreamSentenceOffline(sentence)
                }
            }
        } finally {
            geminiStreamActive.set(false)
            if (seq == geminiSpeechSeq.get() && !isReleased.get()) {
                val cb = geminiStreamFinishCallback
                geminiStreamFinishCallback = null
                if (fellBack) {
                    finishStreamingSpeechOffline(cb)
                } else {
                    stopGeminiMediaPlayerOnly()
                    stopSpeechPulseWave()
                    abandonAudioFocusSafe()
                    setSpeakingActive(false)
                    emitAmplitude(0f)
                    if (cb != null) {
                        mainHandler.post {
                            if (!isReleased.get() && seq == geminiSpeechSeq.get()) {
                                cb()
                            }
                        }
                    }
                }
            } else {
                stopGeminiMediaPlayerOnly()
            }
        }
    }

    private suspend fun playGeminiFileAwait(seq: Int, audioFile: File): Boolean {
        if (!audioFile.exists() || audioFile.length() <= 0L || isReleased.get() || seq != geminiSpeechSeq.get()) {
            return false
        }
        return suspendCancellableCoroutine { cont ->
            val finished = AtomicBoolean(false)
            fun complete(success: Boolean) {
                if (finished.compareAndSet(false, true)) {
                    stopGeminiMediaPlayerOnly()
                    if (cont.isActive) {
                        cont.resumeWith(Result.success(success))
                    }
                }
            }

            cont.invokeOnCancellation {
                finished.set(true)
                stopGeminiMediaPlayerOnly()
            }

            runOnMain {
                if (isReleased.get() || seq != geminiSpeechSeq.get() || finished.get()) {
                    complete(false)
                    return@runOnMain
                }
                if (speechRecognizer != null || _isListening.value) {
                    listenSessionSeq.incrementAndGet()
                    setListeningActive(false)
                    destroyRecognizerOnMain()
                }
                checkAudioVolumeDiagnostics()
                requestAudioFocusDuck()

                val mp = MediaPlayer()
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()

                synchronized(geminiPlayerLock) {
                    geminiPlayer = mp
                    geminiActiveFile = audioFile
                }

                try {
                    mp.setAudioAttributes(attrs)
                    mp.setVolume(1.0f, 1.0f)
                    mp.setDataSource(audioFile.absolutePath)
                    mp.setOnPreparedListener { ready ->
                        if (isReleased.get() || seq != geminiSpeechSeq.get() || finished.get()) {
                            complete(false)
                            return@setOnPreparedListener
                        }
                        if (voiceBoostEnabled.get()) {
                            runCatching {
                                val enhancer = LoudnessEnhancer(ready.audioSessionId)
                                enhancer.setTargetGain(TTS_TARGET_GAIN_MB)
                                enhancer.enabled = true
                                synchronized(geminiPlayerLock) {
                                    geminiEnhancer?.release()
                                    geminiEnhancer = enhancer
                                }
                            }
                        }
                        runCatching { ready.setVolume(1.0f, 1.0f) }
                        setSpeakingActive(true)
                        startSpeechPulseWave()
                        runCatching { ready.start() }.onFailure {
                            complete(false)
                        }
                    }
                    mp.setOnCompletionListener {
                        complete(true)
                    }
                    mp.setOnErrorListener { _, _, _ ->
                        complete(false)
                        true
                    }
                    mp.prepareAsync()
                } catch (_: Exception) {
                    complete(false)
                }
            }
        }
    }

    private fun stopGeminiMediaPlayerOnly() {
        val toRelease: MediaPlayer?
        val enhancerToRelease: LoudnessEnhancer?
        val fileToClean: File?
        synchronized(geminiPlayerLock) {
            toRelease = geminiPlayer
            enhancerToRelease = geminiEnhancer
            fileToClean = geminiActiveFile
            geminiPlayer = null
            geminiEnhancer = null
            geminiActiveFile = null
        }
        if (enhancerToRelease != null) {
            runCatching { enhancerToRelease.release() }
        }
        if (toRelease != null) {
            runCatching {
                if (toRelease.isPlaying) {
                    toRelease.stop()
                }
            }
            runCatching { toRelease.reset() }
            runCatching { toRelease.release() }
        }
        if (fileToClean != null) {
            runCatching { fileToClean.delete() }
        }
    }

    private fun cancelGeminiPlayback(incrementSeq: Boolean) {
        if (incrementSeq) {
            geminiSpeechSeq.incrementAndGet()
        }
        geminiJob?.cancel()
        geminiJob = null
        geminiStreamActive.set(false)
        geminiStreamFallenBack = false
        geminiStreamFinishCallback = null
        geminiStreamChannel?.close()
        geminiStreamChannel = null
        geminiStreamJob?.cancel()
        geminiStreamJob = null
        stopGeminiMediaPlayerOnly()
    }

    private fun dispatchQueuedSpeechOnMain(item: PendingSpeech) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { dispatchQueuedSpeechOnMain(item) }
            return
        }
        val engine = tts ?: run {
            recordTtsError("TTS engine null when speaking — reinitializing")
            if (item.isFinal && !item.replayedAfterReinit) {
                pendingSpeech = item.copy(replayedAfterReinit = true)
                ttsInitRetryCount = 0
                initTts(isRetry = true)
            } else if (item.isFinal) {
                item.onFinished?.invoke()
            }
            return
        }
        if (isReleased.get()) return
        if (!item.isFinal && finalDelivered.get()) return

        // Release/cancel SpeechRecognizer BEFORE tts.speak() so AudioFocus never clashes
        if (speechRecognizer != null || _isListening.value) {
            listenSessionSeq.incrementAndGet()
            setListeningActive(false)
            destroyRecognizerOnMain()
        }

        checkAudioVolumeDiagnostics()

        try {
            if (item.isFinal && item.onFinished != null) {
                finalCallbacks[item.utteranceId] = item.onFinished
                scheduleFinalFallback(item.utteranceId, item.text.length)
            }

            applyTtsTuning(engine)
            requestAudioFocusDuck()
            applyLoudnessBoost(UserPrefs.isVoiceBoostEnabled(appContext))
            val queueMode = if (item.flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            scheduleChunkWatchdog(item.text.length)
            KeepAwakeController.setActive(appContext, speakingWakeToken, true, holdWakeLock = true)
            val result = engine.speak(item.text, queueMode, buildSpeakParams(), item.utteranceId)
            if (result == TextToSpeech.ERROR) {
                val activeVoice = _selectedVoiceName.value ?: "default"
                recordTtsError("TTS speak() returned ERROR (voice=$activeVoice) — reinitializing")
                if (!item.replayedAfterReinit) {
                    // Self-heal: re-init TTS (preferring Google TTS, fallback system default) and replay once
                    setTtsReady(false)
                    forceSystemDefaultTts = false
                    pendingSpeech = item.copy(flush = true, replayedAfterReinit = true)
                    ttsInitRetryCount = 0
                    initTts(isRetry = true)
                } else {
                    recordTtsError("TTS replay after reinit still returned ERROR — releasing state")
                    cancelChunkWatchdog()
                    stopSpeechPulseWave()
                    setSpeakingActive(false)
                    emitAmplitude(0f)
                    if (item.isFinal) {
                        finalCallbacks.remove(item.utteranceId)?.invoke()
                        if (item.utteranceId.startsWith(UTTERANCE_STREAM_PREFIX)) {
                            handleUtteranceEnded(item.utteranceId)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            recordTtsError("TTS speak exception: ${e.message ?: e.javaClass.simpleName}")
            cancelChunkWatchdog()
            stopSpeechPulseWave()
            setSpeakingActive(false)
            emitAmplitude(0f)
            if (item.isFinal) {
                finalCallbacks.remove(item.utteranceId)?.invoke()
                if (item.utteranceId.startsWith(UTTERANCE_STREAM_PREFIX)) {
                    handleUtteranceEnded(item.utteranceId)
                }
            }
        }
    }

    private fun scheduleChunkWatchdog(charCount: Int = 240) {
        chunkWatchdogJob?.cancel()
        val timeoutMs = (charCount * 110L).coerceIn(CHUNK_WATCHDOG_MAX_MS, 95_000L)
        chunkWatchdogJob = scope.launch {
            delay(timeoutMs)
            if (isReleased.get()) return@launch
            if (_isSpeaking.value) {
                recordTtsError("TTS chunk watchdog fired (${timeoutMs / 1000}s) — resetting stuck isSpeaking state")
                activeStreamUtterances.clear()
                stopSpeechPulseWave()
                abandonAudioFocusSafe()
                setSpeakingActive(false)
                emitAmplitude(0f)
                val callback = pendingStreamFinishCallback
                pendingStreamFinishCallback = null
                if (callback != null) {
                    mainHandler.post {
                        if (!isReleased.get()) callback()
                    }
                }
            }
        }
    }

    private fun cancelChunkWatchdog() {
        chunkWatchdogJob?.cancel()
        chunkWatchdogJob = null
    }

    private fun splitSpeechChunks(text: String, maxChars: Int): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val sentenceRegex = Regex("(?<=[.।?!])\\s+|\\r?\\n+")
        val parts = trimmed.split(sentenceRegex).map { it.trim() }.filter { it.isNotEmpty() }
        val result = mutableListOf<String>()
        for (part in parts) {
            if (part.length <= maxChars) {
                result.add(part)
            } else {
                var remaining = part
                while (remaining.length > maxChars) {
                    val splitAt = remaining.lastIndexOf(' ', startIndex = maxChars)
                        .takeIf { it > 0 } ?: maxChars
                    val slice = remaining.substring(0, splitAt).trim()
                    if (slice.isNotEmpty()) result.add(slice)
                    remaining = remaining.substring(splitAt).trim()
                }
                if (remaining.isNotEmpty()) result.add(remaining)
            }
        }
        return result
    }

    private fun scheduleStreamFallback(charCount: Int) {
        streamFallbackJob?.cancel()
        // Total stream timer allows full 25-35s detailed answers while per-chunk watchdog stays 15s
        val estimatedMs = (charCount * 110L).coerceIn(4000L, STREAM_TOTAL_FALLBACK_MAX_MS)
        streamFallbackJob = scope.launch {
            delay(estimatedMs)
            val callback = pendingStreamFinishCallback
            if (callback != null && !isReleased.get()) {
                pendingStreamFinishCallback = null
                activeStreamUtterances.clear()
                lastStreamUtteranceId = null
                streamCharBudget = 0
                cancelChunkWatchdog()
                stopSpeechPulseWave()
                abandonAudioFocusSafe()
                setSpeakingActive(false)
                emitAmplitude(0f)
                mainHandler.post {
                    if (!isReleased.get()) callback()
                }
            }
        }
    }

    private fun scheduleFinalFallback(utteranceId: String, charCount: Int) {
        finalFallbackJob?.cancel()
        // Safety fallback capped at 15s max per chunk in case OEM TTS engine never invokes onDone
        val estimatedMs = (charCount * 90L).coerceIn(2600L, CHUNK_WATCHDOG_MAX_MS)
        finalFallbackJob = scope.launch {
            delay(estimatedMs)
            val pending = finalCallbacks.remove(utteranceId)
            if (pending != null) {
                cancelChunkWatchdog()
                stopSpeechPulseWave()
                abandonAudioFocusSafe()
                setSpeakingActive(false)
                emitAmplitude(0f)
                mainHandler.post {
                    if (!isReleased.get()) pending()
                }
            }
        }
    }

    fun stopAll() {
        val nextSeq = listenSessionSeq.incrementAndGet()
        finalDelivered.set(true)
        cancelFillerTimer()
        cancelGeminiPlayback(incrementSeq = true)
        cancelChunkWatchdog()
        finalFallbackJob?.cancel()
        finalFallbackJob = null
        streamFallbackJob?.cancel()
        streamFallbackJob = null
        finalCallbacks.clear()
        activeStreamUtterances.clear()
        pendingStreamFinishCallback = null
        lastStreamUtteranceId = null
        streamCharBudget = 0
        streamFirstChunkSent.set(false)
        stopTtsPlayback()
        releaseMediaRecorder(deleteFile = true)
        runOnMain {
            if (listenSessionSeq.get() == nextSeq) {
                setListeningActive(false)
            }
            setSpeakingActive(false)
            emitAmplitude(0f)
            destroyRecognizerOnMain()
        }
    }

    /**
     * Immediately cancels any pending/stuck TTS playback, watchdogs, and queued audio
     * buffers without destroying the speech recognizer, ensuring the next utterance
     * plays cleanly without repeating syllables.
     */
    fun stopAndResetAudioBuffer() {
        cancelFillerTimer()
        cancelGeminiPlayback(incrementSeq = true)
        cancelChunkWatchdog()
        finalFallbackJob?.cancel()
        finalFallbackJob = null
        streamFallbackJob?.cancel()
        streamFallbackJob = null
        finalCallbacks.clear()
        activeStreamUtterances.clear()
        pendingStreamFinishCallback = null
        lastStreamUtteranceId = null
        streamCharBudget = 0
        streamFirstChunkSent.set(false)
        pendingSpeech = null
        stopSpeechPulseWave()
        abandonAudioFocusSafe()
        setSpeakingActive(false)
        emitAmplitude(0f)
        runOnMain {
            try {
                tts?.stop()
            } catch (_: Exception) {
                // Ignore stop failure.
            }
        }
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        stopAll()
        stopGeminiMediaPlayerOnly()
        KeepAwakeController.setActive(appContext, listeningWakeToken, false)
        KeepAwakeController.setActive(appContext, speakingWakeToken, false)
        globalAmplitudeListener = null
        scope.cancel()
        mainHandler.post {
            abandonAudioFocusSafe()
            releaseLoudnessBoost()
            try {
                tts?.shutdown()
            } catch (_: Exception) {
                // Ignore shutdown failure.
            } finally {
                tts = null
                setTtsReady(false)
            }
        }
    }

    private fun cancelFillerTimer() {
        fillerTimerJob?.cancel()
        fillerTimerJob = null
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun speakOnMain(text: String, utteranceId: String, flush: Boolean) {
        runOnMain {
            if (isReleased.get()) return@runOnMain
            val allowAfterFinal = utteranceId.startsWith(UTTERANCE_FINAL_PREFIX) ||
                utteranceId.startsWith(UTTERANCE_NARRATION_PREFIX)
            if (!allowAfterFinal && finalDelivered.get()) return@runOnMain
            val item = PendingSpeech(
                text = text,
                utteranceId = utteranceId,
                flush = flush,
                isFinal = false,
                onFinished = null,
            )
            if (isTtsReady.get() && tts != null) {
                dispatchQueuedSpeechOnMain(item)
            } else {
                pendingSpeech = item
                initTts(isRetry = true)
            }
        }
    }

    private fun stopTtsPlayback() {
        cancelGeminiPlayback(incrementSeq = true)
        stopSpeechPulseWave()
        abandonAudioFocusSafe()
        setSpeakingActive(false)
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

    private fun mapRecognizerError(errorCode: Int): String {
        val title = UserPrefs.getUserTitle(appContext)
        return when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO -> "ऑडियो रिकॉर्ड करने में दिक्कत हुई।"
            SpeechRecognizer.ERROR_CLIENT -> "माइक्रोफ़ोन तैयार हो रहा है, कृपया फिर से बोलें।"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "माइक्रोफ़ोन अनुमति आवश्यक है।"
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "नेटवर्क धीमा है $title, आवाज़ प्रोसेस नहीं हो पाई।"
            SpeechRecognizer.ERROR_NO_MATCH -> "$title, आपकी आवाज़ समझ नहीं आई। कृपया फिर से बोलें।"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "स्पीच इंजन अभी व्यस्त है, कृपया दोबारा बोलें।"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "कुछ सुनाई नहीं दिया $title, दोबारा प्रयास करें।"
            ERROR_CODE_SERVER_DISCONNECTED -> "स्पीच सेवा से संपर्क टूट गया, कृपया माइक दोबारा दबाएँ।"
            ERROR_CODE_LANGUAGE_UNAVAILABLE,
            ERROR_CODE_LANGUAGE_NOT_SUPPORTED -> "हिंदी स्पीच सेवा अभी उपलब्ध नहीं है।"
            else -> "आवाज़ पहचानने में दिक्कत आई, कृपया दोबारा बोलें।"
        }
    }

    private fun mapTtsErrorCode(errorCode: Int): String = when (errorCode) {
        TextToSpeech.ERROR_SYNTHESIS -> "ERROR_SYNTHESIS"
        TextToSpeech.ERROR_SERVICE -> "ERROR_SERVICE"
        TextToSpeech.ERROR_OUTPUT -> "ERROR_OUTPUT"
        TextToSpeech.ERROR_NETWORK -> "ERROR_NETWORK"
        TextToSpeech.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        TextToSpeech.ERROR_INVALID_REQUEST -> "ERROR_INVALID_REQUEST"
        TextToSpeech.ERROR_NOT_INSTALLED_YET -> "ERROR_NOT_INSTALLED_YET"
        else -> "ERROR_UNKNOWN"
    }

    enum class ActiveVoiceEngine(val label: String) {
        IDLE(""),
        GEMINI_LIVE("Voice Engine Live"),
        ELEVENLABS("ElevenLabs"),
        GEMINI_TTS("Voice Engine"),
        ANDROID_FALLBACK("Android Fallback"),
    }

    companion object {
        private const val TAG = "DakshTTS"
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        const val FIXED_PITCH = 1.0f
        const val FALLBACK_PITCH_MALE = 0.92f
        const val FALLBACK_PITCH_FEMALE = 1.12f
        const val FIXED_SPEECH_RATE = 1.05f
        private const val ERROR_CODE_SERVER_DISCONNECTED = 11
        private const val ERROR_CODE_LANGUAGE_NOT_SUPPORTED = 12
        private const val ERROR_CODE_LANGUAGE_UNAVAILABLE = 13

        private val _isTtsInitializedFlow = MutableStateFlow(false)
        val isTtsInitializedFlow: StateFlow<Boolean> = _isTtsInitializedFlow.asStateFlow()

        private val _lastTtsError = MutableStateFlow<String?>(null)
        val lastTtsError: StateFlow<String?> = _lastTtsError.asStateFlow()

        private val _lastSpokenEngineFlow = MutableStateFlow(ActiveVoiceEngine.IDLE)
        val lastSpokenEngineFlow: StateFlow<ActiveVoiceEngine> = _lastSpokenEngineFlow.asStateFlow()

        private val _lastSpokenEngineReasonFlow = MutableStateFlow("")
        val lastSpokenEngineReasonFlow: StateFlow<String> = _lastSpokenEngineReasonFlow.asStateFlow()

        fun reportSpokenEngine(engine: ActiveVoiceEngine, detail: String = "") {
            _lastSpokenEngineFlow.value = engine
            _lastSpokenEngineReasonFlow.value = detail.trim()
        }

        fun clearTtsError() {
            _lastTtsError.value = null
        }

        private fun recordTtsError(detail: String) {
            Log.e(TAG, detail)
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            _lastTtsError.value = "$time — $detail"
        }

        private const val PREFS_NAME = "daksh_voice_prefs"
        private const val KEY_FILLER_VOICE_ENABLED = "filler_voice_enabled"
        private const val LOCALE_HINDI_TAG = "hi-IN"
        private const val MAX_STT_RESULTS = 5
        private const val FILLER_DELAY_MS = 1200L
        private const val SILENCE_RETRY_DELAY_MS = 220L
        private const val BUSY_RETRY_DELAY_MS = 320L

        private const val UTTERANCE_FILLER = "daksh_filler"
        private const val UTTERANCE_RETRY_FILLER = "daksh_retry_filler"
        private const val UTTERANCE_FINAL_PREFIX = "daksh_final"
        private const val UTTERANCE_STREAM_PREFIX = "daksh_stream"
        private const val UTTERANCE_NARRATION_PREFIX = "daksh_narration"
        private const val STEP_CUE_COOLDOWN_MS = 2_500L
        private const val STEP_CUE_DUPLICATE_WINDOW_MS = 4_500L
        private const val MAX_TTS_INIT_RETRIES = 3
        private const val TTS_RETRY_BACKOFF_MS = 700L
        private const val MAX_TTS_CHUNK_CHARS = 3400
        private const val GEMINI_TTS_CHUNK_MAX_CHARS = 900
        private const val GEMINI_TTS_TIMEOUT_GUARD_MS = 9800L
        private const val TTS_TARGET_GAIN_MB = 550
        private const val CHUNK_WATCHDOG_MAX_MS = 30000L
        private const val STREAM_TOTAL_FALLBACK_MAX_MS = 300000L
        private const val CODE_BLOCK_SPOKEN_NOTICE = " बाकी कोड चैट पेज पर लिखा है। "

        private val NOISY_FILLER_CUE_TERMS = listOf(
            "स्क्रीन देख रहा",
            "इंतज़ार कर रहा",
            "लोड होने का इंतज़ार",
            "प्रोसेस हो रहा",
        )

        private fun stripMarkdownAndEmojiForTts(raw: String): String {
            if (raw.isBlank()) return ""
            val codeReplaced = raw
                .replace(Regex("```[\\s\\S]*?```"), CODE_BLOCK_SPOKEN_NOTICE)
                .replace(Regex("```[\\s\\S]*$"), CODE_BLOCK_SPOKEN_NOTICE)
            return GeminiTtsClient.sanitizeForSpeech(codeReplaced)
        }

        private val MALE_TOKENS = listOf(
            "male", "hid", "hie", "prabhat", "madhur", "rishi", "arjun", "mohan", "hemant", "amit",
        )
        private val FEMALE_TOKENS = listOf(
            "female", "hia", "hic", "hif", "swara", "aditi", "priya", "neerja", "kalpana", "lekha",
        )
    }
}
