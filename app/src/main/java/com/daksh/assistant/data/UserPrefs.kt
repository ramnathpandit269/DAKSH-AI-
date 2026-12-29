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

    private val _userTitleFlow = MutableStateFlow(DEFAULT_USER_TITLE)
    val userTitleFlow: StateFlow<String> = _userTitleFlow.asStateFlow()

    private val _whatsappConfirmFlow = MutableStateFlow(DEFAULT_WHATSAPP_CONFIRM)
    val whatsappConfirmFlow: StateFlow<Boolean> = _whatsappConfirmFlow.asStateFlow()

    private val _voiceBoostFlow = MutableStateFlow(DEFAULT_VOICE_BOOST)
    val voiceBoostFlow: StateFlow<Boolean> = _voiceBoostFlow.asStateFlow()

    private val _highAccuracyAudioFlow = MutableStateFlow(DEFAULT_HIGH_ACCURACY_AUDIO)
    val highAccuracyAudioFlow: StateFlow<Boolean> = _highAccuracyAudioFlow.asStateFlow()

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
            cachedUserTitle = savedTitle
            cachedWhatsAppConfirm = savedConfirm
            cachedVoiceBoost = savedVoiceBoost
            cachedHighAccuracyAudio = savedHighAccuracy
            _userTitleFlow.value = savedTitle
            _whatsappConfirmFlow.value = savedConfirm
            _voiceBoostFlow.value = savedVoiceBoost
            _highAccuracyAudioFlow.value = savedHighAccuracy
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
}
