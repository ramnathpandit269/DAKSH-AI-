package com.daksh.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SecurePrefsManager(context: Context) {

    private val appContext = context.applicationContext

    @Volatile
    private var prefsPair: Pair<SharedPreferences, Boolean>? = null

    val isEncrypted: Boolean
        get() = prefsPair?.second ?: true

    private val prefs: SharedPreferences
        get() = ensurePrefs().first

    private fun ensurePrefs(): Pair<SharedPreferences, Boolean> {
        prefsPair?.let { return it }
        return synchronized(this) {
            prefsPair ?: run {
                PersonaRegistry.init(appContext)
                UserPrefs.init(appContext)
                createEncryptedPrefsOrFallback(appContext).also { prefsPair = it }
            }
        }
    }

    /**
     * Safe to call from Dispatchers.IO after the first frame renders.
     * Pre-warms EncryptedSharedPreferences off the main thread.
     */
    fun warmUp(): Pair<String, String> {
        val store = ensurePrefs().first
        val key = store.getString(KEY_API_KEY, "") ?: ""
        val storedModel = store.getString(KEY_SELECTED_MODEL, GeminiModels.DEFAULT)
        val model = if (storedModel != null && storedModel in GeminiModels.supported) {
            storedModel
        } else {
            GeminiModels.DEFAULT
        }
        return key to model
    }

    fun getApiKey(): String = prefs.getString(KEY_API_KEY, "") ?: ""

    fun getSelectedModel(): String {
        val stored = prefs.getString(KEY_SELECTED_MODEL, GeminiModels.DEFAULT)
        return if (stored != null && stored in GeminiModels.supported) {
            stored
        } else {
            GeminiModels.DEFAULT
        }
    }

    fun saveSettings(apiKey: String, model: String) {
        val safeModel = if (model in GeminiModels.supported) model else GeminiModels.DEFAULT
        prefs.edit()
            .putString(KEY_API_KEY, apiKey.trim())
            .putString(KEY_SELECTED_MODEL, safeModel)
            .apply()
        if (apiKey.trim().isNotEmpty()) {
            ApiKeyManager.init(appContext, apiKey)
            ApiKeyManager.syncLegacyGeminiKey(apiKey)
        }
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_API_KEY).apply()
    }

    fun getElevenLabsApiKey(): String = prefs.getString(KEY_ELEVENLABS_API_KEY, "") ?: ""

    fun saveElevenLabsApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        if (cleaned.isEmpty()) {
            prefs.edit().remove(KEY_ELEVENLABS_API_KEY).apply()
        } else {
            prefs.edit().putString(KEY_ELEVENLABS_API_KEY, cleaned).apply()
        }
    }

    @Suppress("DEPRECATION")
    private fun createEncryptedPrefsOrFallback(context: Context): Pair<SharedPreferences, Boolean> {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            val encryptedPrefs = EncryptedSharedPreferences.create(
                context,
                ENCRYPTED_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
            encryptedPrefs to true
        } catch (_: Throwable) {
            val fallback = context.getSharedPreferences(FALLBACK_PREFS_NAME, Context.MODE_PRIVATE)
            fallback to false
        }
    }

    companion object {
        private const val ENCRYPTED_PREFS_NAME = "daksh_secure_prefs"
        private const val FALLBACK_PREFS_NAME = "daksh_private_prefs_fallback"
        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_SELECTED_MODEL = "gemini_selected_model"
        private const val KEY_ELEVENLABS_API_KEY = "elevenlabs_api_key"
    }
}
