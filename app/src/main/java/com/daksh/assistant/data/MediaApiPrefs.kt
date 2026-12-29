package com.daksh.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Secure optional configuration for Photo Generation (Imagen) and Video Generation (Veo).
 * Stored independently via EncryptedSharedPreferences so users can add keys whenever ready.
 * Official Google safety watermarks (e.g., SynthID) are never modified or stripped.
 */
object MediaApiPrefs {

    private const val ENCRYPTED_PREFS_NAME = "daksh_media_api_secure"
    private const val FALLBACK_PREFS_NAME = "daksh_media_api_fallback"

    private const val KEY_IMAGEN_ENABLED = "imagen_enabled"
    private const val KEY_IMAGEN_API_KEY = "imagen_api_key"
    private const val KEY_IMAGEN_MODEL = "imagen_model"

    private const val KEY_VEO_ENABLED = "veo_enabled"
    private const val KEY_VEO_API_KEY = "veo_api_key"
    private const val KEY_VEO_MODEL = "veo_model"

    val IMAGEN_MODELS = listOf(
        "imagen-3.0-generate-002",
        "imagen-4.0-generate-preview-06-06",
    )
    val VEO_MODELS = listOf(
        "veo-2.0-generate-001",
        "veo-3.0-generate-preview",
    )

    private val lock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _imagenEnabledFlow = MutableStateFlow(false)
    val imagenEnabledFlow: StateFlow<Boolean> = _imagenEnabledFlow.asStateFlow()

    private val _imagenKeyFlow = MutableStateFlow("")
    val imagenKeyFlow: StateFlow<String> = _imagenKeyFlow.asStateFlow()

    private val _imagenModelFlow = MutableStateFlow(IMAGEN_MODELS.first())
    val imagenModelFlow: StateFlow<String> = _imagenModelFlow.asStateFlow()

    private val _veoEnabledFlow = MutableStateFlow(false)
    val veoEnabledFlow: StateFlow<Boolean> = _veoEnabledFlow.asStateFlow()

    private val _veoKeyFlow = MutableStateFlow("")
    val veoKeyFlow: StateFlow<String> = _veoKeyFlow.asStateFlow()

    private val _veoModelFlow = MutableStateFlow(VEO_MODELS.first())
    val veoModelFlow: StateFlow<String> = _veoModelFlow.asStateFlow()

    fun init(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val appCtx = context.applicationContext
            val store = createEncryptedPrefsOrFallback(appCtx)
            prefs = store
            _imagenEnabledFlow.value = store.getBoolean(KEY_IMAGEN_ENABLED, false)
            _imagenKeyFlow.value = store.getString(KEY_IMAGEN_API_KEY, "").orEmpty().trim()
            _imagenModelFlow.value = store.getString(KEY_IMAGEN_MODEL, IMAGEN_MODELS.first())
                ?.takeIf { it in IMAGEN_MODELS } ?: IMAGEN_MODELS.first()
            _veoEnabledFlow.value = store.getBoolean(KEY_VEO_ENABLED, false)
            _veoKeyFlow.value = store.getString(KEY_VEO_API_KEY, "").orEmpty().trim()
            _veoModelFlow.value = store.getString(KEY_VEO_MODEL, VEO_MODELS.first())
                ?.takeIf { it in VEO_MODELS } ?: VEO_MODELS.first()
            initialized = true
        }
    }

    fun setImagenEnabled(context: Context, enabled: Boolean) {
        init(context)
        _imagenEnabledFlow.value = enabled
        prefs?.edit()?.putBoolean(KEY_IMAGEN_ENABLED, enabled)?.apply()
    }

    fun saveImagenKey(context: Context, key: String) {
        init(context)
        val cleaned = key.trim()
        _imagenKeyFlow.value = cleaned
        prefs?.edit()?.apply {
            if (cleaned.isEmpty()) remove(KEY_IMAGEN_API_KEY) else putString(KEY_IMAGEN_API_KEY, cleaned)
            apply()
        }
    }

    fun setImagenModel(context: Context, model: String) {
        init(context)
        val safe = if (model in IMAGEN_MODELS) model else IMAGEN_MODELS.first()
        _imagenModelFlow.value = safe
        prefs?.edit()?.putString(KEY_IMAGEN_MODEL, safe)?.apply()
    }

    fun setVeoEnabled(context: Context, enabled: Boolean) {
        init(context)
        _veoEnabledFlow.value = enabled
        prefs?.edit()?.putBoolean(KEY_VEO_ENABLED, enabled)?.apply()
    }

    fun saveVeoKey(context: Context, key: String) {
        init(context)
        val cleaned = key.trim()
        _veoKeyFlow.value = cleaned
        prefs?.edit()?.apply {
            if (cleaned.isEmpty()) remove(KEY_VEO_API_KEY) else putString(KEY_VEO_API_KEY, cleaned)
            apply()
        }
    }

    fun setVeoModel(context: Context, model: String) {
        init(context)
        val safe = if (model in VEO_MODELS) model else VEO_MODELS.first()
        _veoModelFlow.value = safe
        prefs?.edit()?.putString(KEY_VEO_MODEL, safe)?.apply()
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefsOrFallback(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                ENCRYPTED_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Throwable) {
            context.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
        }
    }
}
