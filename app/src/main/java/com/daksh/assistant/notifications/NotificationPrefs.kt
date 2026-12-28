package com.daksh.assistant.notifications

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

object NotificationPrefs {
    private const val PREFS_NAME = "daksh_notification_prefs"
    const val KEY_AUTO_READ_NOTIFICATIONS = "autoReadNotifications"
    const val KEY_WHATSAPP_AUTO_REPLY_ENABLED = "whatsappAutoReplyNoResponseEnabled"
    const val KEY_WHATSAPP_AUTO_REPLY_TEXT = "whatsappAutoReplyNoResponseText"
    private const val KEY_AUTO_REPLY_COOLDOWNS_JSON = "whatsappAutoReplyCooldownsJson"

    const val DEFAULT_WHATSAPP_AUTO_REPLY_TEXT =
        "नमस्ते, अभी अक्षय कुमार अभी व्यस्त/उपलब्ध नहीं हैं। मैं उनका AI असिस्टेंट दक्ष बोल रहा हूँ — उनके आते ही आपका मैसेज बता दूँगा।"

    const val AUTO_REPLY_COOLDOWN_MS = 20L * 60L * 1000L

    private val _autoReadFlow = MutableStateFlow<Boolean?>(null)
    val autoReadFlow: StateFlow<Boolean?> = _autoReadFlow.asStateFlow()

    private val _autoReplyEnabledFlow = MutableStateFlow(false)
    val autoReplyEnabledFlow: StateFlow<Boolean> = _autoReplyEnabledFlow.asStateFlow()

    private val _autoReplyTextFlow = MutableStateFlow(DEFAULT_WHATSAPP_AUTO_REPLY_TEXT)
    val autoReplyTextFlow: StateFlow<String> = _autoReplyTextFlow.asStateFlow()

    private val cooldownCache = ConcurrentHashMap<String, Long>()
    @Volatile
    private var cooldownsLoaded = false

    fun isAutoReadEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_AUTO_READ_NOTIFICATIONS, true)
        if (_autoReadFlow.value != enabled) {
            _autoReadFlow.value = enabled
        }
        return enabled
    }

    fun setAutoReadEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTO_READ_NOTIFICATIONS, enabled).apply()
        _autoReadFlow.value = enabled
    }

    fun isWhatsAppAutoReplyEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_WHATSAPP_AUTO_REPLY_ENABLED, false)
        if (_autoReplyEnabledFlow.value != enabled) {
            _autoReplyEnabledFlow.value = enabled
        }
        return enabled
    }

    fun setWhatsAppAutoReplyEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_WHATSAPP_AUTO_REPLY_ENABLED, enabled).apply()
        _autoReplyEnabledFlow.value = enabled
    }

    fun getWhatsAppAutoReplyText(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_WHATSAPP_AUTO_REPLY_TEXT, null)?.trim()
        val resolved = if (saved.isNullOrBlank()) DEFAULT_WHATSAPP_AUTO_REPLY_TEXT else saved
        if (_autoReplyTextFlow.value != resolved) {
            _autoReplyTextFlow.value = resolved
        }
        return resolved
    }

    fun setWhatsAppAutoReplyText(context: Context, text: String) {
        val cleaned = text.trim().ifBlank { DEFAULT_WHATSAPP_AUTO_REPLY_TEXT }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_WHATSAPP_AUTO_REPLY_TEXT, cleaned).apply()
        _autoReplyTextFlow.value = cleaned
    }

    fun normalizedSenderKey(packageName: String, senderName: String): String {
        val pkg = packageName.trim().lowercase()
        val sender = senderName.trim().lowercase().replace(Regex("\\s+"), " ")
        return "$pkg|$sender"
    }

    fun canAutoReplyToSender(
        context: Context,
        packageName: String,
        senderName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val key = normalizedSenderKey(packageName, senderName)
        if (senderName.isBlank()) return false
        ensureCooldownsLoaded(context)
        pruneExpiredCooldowns(nowMs)
        val lastSent = cooldownCache[key] ?: return true
        return (nowMs - lastSent) >= AUTO_REPLY_COOLDOWN_MS
    }

    fun remainingCooldownMinutes(
        context: Context,
        packageName: String,
        senderName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val key = normalizedSenderKey(packageName, senderName)
        ensureCooldownsLoaded(context)
        val lastSent = cooldownCache[key] ?: return 0L
        val elapsed = nowMs - lastSent
        if (elapsed >= AUTO_REPLY_COOLDOWN_MS) return 0L
        return ((AUTO_REPLY_COOLDOWN_MS - elapsed) / 60_000L).coerceAtLeast(1L)
    }

    fun recordAutoReplySent(
        context: Context,
        packageName: String,
        senderName: String,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val key = normalizedSenderKey(packageName, senderName)
        if (senderName.isBlank()) return
        ensureCooldownsLoaded(context)
        cooldownCache[key] = nowMs
        pruneExpiredCooldowns(nowMs)
        persistCooldowns(context)
    }

    private fun ensureCooldownsLoaded(context: Context) {
        if (cooldownsLoaded) return
        synchronized(this) {
            if (cooldownsLoaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_AUTO_REPLY_COOLDOWNS_JSON, null).orEmpty()
            if (raw.isNotBlank()) {
                runCatching {
                    val obj = JSONObject(raw)
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val ts = obj.optLong(k, 0L)
                        if (ts > 0L) {
                            cooldownCache[k] = ts
                        }
                    }
                }
            }
            cooldownsLoaded = true
        }
    }

    private fun pruneExpiredCooldowns(nowMs: Long) {
        cooldownCache.entries.removeIf { (nowMs - it.value) >= AUTO_REPLY_COOLDOWN_MS }
    }

    private fun persistCooldowns(context: Context) {
        val obj = JSONObject()
        for ((k, v) in cooldownCache.entries) {
            obj.put(k, v)
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_AUTO_REPLY_COOLDOWNS_JSON, obj.toString()).apply()
    }
}
