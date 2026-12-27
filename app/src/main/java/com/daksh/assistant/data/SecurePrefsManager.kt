package com.daksh.assistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class SecurePrefsManager(context: Context) {

    private val appContext = context.applicationContext

    val isEncrypted: Boolean
    private val prefs: SharedPreferences

    init {
        PersonaRegistry.init(appContext)
        UserPrefs.init(appContext)
        val result = createEncryptedPrefsOrFallback(appContext)
        prefs = result.first
        isEncrypted = result.second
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
    }

    fun clearApiKey() {
        prefs.edit().remove(KEY_API_KEY).apply()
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
    }
}
