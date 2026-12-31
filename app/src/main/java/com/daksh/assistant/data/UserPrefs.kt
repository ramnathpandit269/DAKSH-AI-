package com.daksh.assistant.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object UserPrefs {
    private const val PREFS_NAME = "daksh_user_prefs"
    const val KEY_USER_TITLE = "user_title"
    const val DEFAULT_USER_TITLE = "दोस्त"
    const val KEY_WHATSAPP_CONFIRM_BEFORE_SEND = "whatsapp_confirm_before_send"
    const val DEFAULT_WHATSAPP_CONFIRM = true
    const val KEY_VOICE_BOOST = "voice_boost_enabled"
    const val DEFAULT_VOICE_BOOST = true
    const val KEY_HIGH_ACCURACY_AUDIO = "high_accuracy_audio_mode"
    const val DEFAULT_HIGH_ACCURACY_AUDIO = false
    const val KEY_LIVE_PERSONA_UI_MODE = "live_persona_ui_mode_enabled"
    const val DEFAULT_LIVE_PERSONA_UI_MODE = false
    const val KEY_LIVE_SESSION_LOGGING = "live_session_logging_enabled"
    const val DEFAULT_LIVE_SESSION_LOGGING = true
    const val KEY_USE_GEMINI_LIVE_AUDIO = "use_gemini_live_audio"
    const val DEFAULT_USE_GEMINI_LIVE_AUDIO = true

    @Volatile
    private var initialized = false

    @Volatile
    private var cachedUserTitle: String = DEFAULT_USER_TITLE

    @Volatile
    private var cachedWhatsAppConfirm: Boolean = DEFAULT_WHATSAPP_CONFIRM

    @Volatile
    private var cachedVoiceBoost: Boolean = DEFAULT_VOICE_BOOST

    @Volatile
    private var cachedHighAccuracyAudio: Boolean = DEFAULT_HIGH_ACCURACY_AUDIO

    @Volatile
    private var cachedLivePersonaUiMode: Boolean = DEFAULT_LIVE_PERSONA_UI_MODE

    @Volatile
    private var cachedLiveSessionLogging: Boolean = DEFAULT_LIVE_SESSION_LOGGING

    @Volatile
    private var cachedUseGeminiLiveAudio: Boolean = DEFAULT_USE_GEMINI_LIVE_AUDIO

    private val _userTitleFlow = MutableStateFlow(DEFAULT_USER_TITLE)
    val userTitleFlow: StateFlow<String> = _userTitleFlow.asStateFlow()

    private val _whatsappConfirmFlow = MutableStateFlow(DEFAULT_WHATSAPP_CONFIRM)
    val whatsappConfirmFlow: StateFlow<Boolean> = _whatsappConfirmFlow.asStateFlow()

    private val _voiceBoostFlow = MutableStateFlow(DEFAULT_VOICE_BOOST)
    val voiceBoostFlow: StateFlow<Boolean> = _voiceBoostFlow.asStateFlow()

    private val _highAccuracyAudioFlow = MutableStateFlow(DEFAULT_HIGH_ACCURACY_AUDIO)
    val highAccuracyAudioFlow: StateFlow<Boolean> = _highAccuracyAudioFlow.asStateFlow()

    private val _livePersonaUiModeFlow = MutableStateFlow(DEFAULT_LIVE_PERSONA_UI_MODE)
    val livePersonaUiModeFlow: StateFlow<Boolean> = _livePersonaUiModeFlow.asStateFlow()

    private val _liveSessionLoggingFlow = MutableStateFlow(DEFAULT_LIVE_SESSION_LOGGING)
    val liveSessionLoggingFlow: StateFlow<Boolean> = _liveSessionLoggingFlow.asStateFlow()

    private val _useGeminiLiveAudioFlow = MutableStateFlow(DEFAULT_USE_GEMINI_LIVE_AUDIO)
    val useGeminiLiveAudioFlow: StateFlow<Boolean> = _useGeminiLiveAudioFlow.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedTitle = prefs.getString(KEY_USER_TITLE, null)?.trim()?.takeIf { it.isNotEmpty() }
                ?: DEFAULT_USER_TITLE
            val savedConfirm = prefs.getBoolean(KEY_WHATSAPP_CONFIRM_BEFORE_SEND, DEFAULT_WHATSAPP_CONFIRM)
            val savedVoiceBoost = prefs.getBoolean(KEY_VOICE_BOOST, DEFAULT_VOICE_BOOST)
            val savedHighAccuracy = prefs.getBoolean(KEY_HIGH_ACCURACY_AUDIO, DEFAULT_HIGH_ACCURACY_AUDIO)
            val savedLiveUiMode = prefs.getBoolean(KEY_LIVE_PERSONA_UI_MODE, DEFAULT_LIVE_PERSONA_UI_MODE)
            val savedLiveLogging = prefs.getBoolean(KEY_LIVE_SESSION_LOGGING, DEFAULT_LIVE_SESSION_LOGGING)
            val savedUseGeminiLive = prefs.getBoolean(KEY_USE_GEMINI_LIVE_AUDIO, DEFAULT_USE_GEMINI_LIVE_AUDIO)
            cachedUserTitle = savedTitle
            cachedWhatsAppConfirm = savedConfirm
            cachedVoiceBoost = savedVoiceBoost
            cachedHighAccuracyAudio = savedHighAccuracy
            cachedLivePersonaUiMode = savedLiveUiMode
            cachedLiveSessionLogging = savedLiveLogging
            cachedUseGeminiLiveAudio = savedUseGeminiLive
            _userTitleFlow.value = savedTitle
            _whatsappConfirmFlow.value = savedConfirm
            _voiceBoostFlow.value = savedVoiceBoost
            _highAccuracyAudioFlow.value = savedHighAccuracy
            _livePersonaUiModeFlow.value = savedLiveUiMode
            _liveSessionLoggingFlow.value = savedLiveLogging
            _useGeminiLiveAudioFlow.value = savedUseGeminiLive
            initialized = true
        }
    }

    fun getUserTitle(context: Context? = null): String {
        if (!initialized && context != null) {
            init(context)
        }
        return cachedUserTitle
    }

    fun saveUserTitle(context: Context, title: String): String {
        init(context)
        val cleanTitle = title.trim().take(24).ifBlank { DEFAULT_USER_TITLE }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_USER_TITLE, cleanTitle)
            .apply()
        cachedUserTitle = cleanTitle
        _userTitleFlow.value = cleanTitle
        return cleanTitle
    }

    fun isWhatsAppConfirmBeforeSend(context: Context? = null): Boolean {
        if (!initialized && context != null) {
            init(context)
        }
        return cachedWhatsAppConfirm
    }

    fun setWhatsAppConfirmBeforeSend(context: Context, enabled: Boolean) {
        init(context)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WHATSAPP_CONFIRM_BEFORE_SEND, enabled)
            .apply()
        cachedWhatsAppConfirm = enabled
        _whatsappConfirmFlow.value = enabled
    }

    fun isVoiceBoostEnabled(context: Context? = null): Boolean {
        if (!initialized && context != null) {
            init(context)
        }
        return cachedVoiceBoost
    }

    fun setVoiceBoostEnabled(context: Context, enabled: Boolean) {
        init(context)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_VOICE_BOOST, enabled)
            .apply()
        cachedVoiceBoost = enabled
        _voiceBoostFlow.value = enabled
    }

    fun isHighAccuracyAudioMode(context: Context? = null): Boolean {
        if (!initialized && context != null) {
            init(context)
        }
        return cachedHighAccuracyAudio
    }

    fun setHighAccuracyAudioMode(context: Context, enabled: Boolean) {
        init(context)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_HIGH_ACCURACY_AUDIO, enabled)
            .apply()
        cachedHighAccuracyAudio = enabled
        _highAccuracyAudioFlow.value = enabled
    }

    fun isLivePersonaUiModeEnabled(context: Context? = null): Boolean {
        if (!initialized && context != null) {
            init(context)
        }
        return cachedLivePersonaUiMode
    }

    fun setLivePersonaUiModeEnabled(context: Context, enabled: Boolean) {
        init(context)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIVE_PERSONA_UI_MODE, enabled)
            .apply()
        cachedLivePersonaUiMode = enabled
        _livePersonaUiModeFlow.value = enabled
    }

    fun isLiveSessionLoggingEnabled(context: Context? = null): Boolean {
        if (!initialized && context != null) {
            init(context)
        }
        return cachedLiveSessionLogging
    }

    fun setLiveSessionLoggingEnabled(context: Context, enabled: Boolean) {
        init(context)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_LIVE_SESSION_LOGGING, enabled)
            .apply()
        cachedLiveSessionLogging = enabled
        _liveSessionLoggingFlow.value = enabled
    }

    fun isUseGeminiLiveAudioEnabled(context: Context? = null): Boolean {
        if (!initialized && context != null) {
            init(context)
        }
        return cachedUseGeminiLiveAudio
    }

    fun setUseGeminiLiveAudioEnabled(context: Context, enabled: Boolean) {
        init(context)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_USE_GEMINI_LIVE_AUDIO, enabled)
            .apply()
        cachedUseGeminiLiveAudio = enabled
        _useGeminiLiveAudioFlow.value = enabled
    }
}
