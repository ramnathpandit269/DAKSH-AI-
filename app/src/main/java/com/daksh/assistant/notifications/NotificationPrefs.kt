package com.daksh.assistant.notifications

import android.content.Context
import android.provider.Telephony
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

enum class MessagingApp(
    val id: String,
    val packageName: String,
    val displayName: String,
    val subtitleHi: String,
    val defaultReadAloud: Boolean,
    val isGroupStrict: Boolean,
) {
    WHATSAPP(
        id = "whatsapp",
        packageName = "com.whatsapp",
        displayName = "WhatsApp",
        subtitleHi = "1:1 पर्सनल चैट (ग्रुप ब्लॉक)",
        defaultReadAloud = true,
        isGroupStrict = true,
    ),
    WHATSAPP_BUSINESS(
        id = "whatsapp_business",
        packageName = "com.whatsapp.w4b",
        displayName = "WhatsApp Business",
        subtitleHi = "1:1 बिज़नेस चैट (ग्रुप ब्लॉक)",
        defaultReadAloud = false,
        isGroupStrict = true,
    ),
    INSTAGRAM(
        id = "instagram",
        packageName = "com.instagram.android",
        displayName = "Instagram",
        subtitleHi = "Direct Messages (DM)",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    MESSENGER(
        id = "messenger",
        packageName = "com.facebook.orca",
        displayName = "Facebook Messenger",
        subtitleHi = "व्यक्तिगत चैट मैसेज",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    TELEGRAM(
        id = "telegram",
        packageName = "org.telegram.messenger",
        displayName = "Telegram",
        subtitleHi = "1:1 प्राइवेट चैट (ग्रुप/चैनल ब्लॉक)",
        defaultReadAloud = false,
        isGroupStrict = true,
    ),
    SMS_DEFAULT(
        id = "sms_default",
        packageName = "sms_default",
        displayName = "SMS / Messages",
        subtitleHi = "डिफ़ॉल्ट SMS ऐप संदेश",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    ;

    companion object {
        private val FALLBACK_SMS_PACKAGES = setOf(
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.coloros.mms",
            "com.oneplus.mms",
            "com.miui.mms",
            "com.android.messaging",
        )

        private val TELEGRAM_PACKAGES = setOf(
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.thunderdog.challegram",
        )

        fun resolveDefaultSmsPackage(context: Context): String {
            return runCatching {
                Telephony.Sms.getDefaultSmsPackage(context.applicationContext)
                    ?.trim()
                    ?.lowercase()
                    .orEmpty()
            }.getOrDefault("")
        }

        fun resolveForPackage(context: Context, packageName: String): MessagingApp? {
            val pkg = packageName.trim().lowercase()
            if (pkg.isEmpty()) return null
            return when {
                pkg == WHATSAPP.packageName -> WHATSAPP
                pkg == WHATSAPP_BUSINESS.packageName -> WHATSAPP_BUSINESS
                pkg == INSTAGRAM.packageName -> INSTAGRAM
                pkg == MESSENGER.packageName -> MESSENGER
                pkg in TELEGRAM_PACKAGES -> TELEGRAM
                else -> {
                    val defaultSmsPkg = resolveDefaultSmsPackage(context)
                    if ((defaultSmsPkg.isNotEmpty() && pkg == defaultSmsPkg) || pkg in FALLBACK_SMS_PACKAGES) {
                        SMS_DEFAULT
                    } else {
                        null
                    }
                }
            }
        }
    }
}

data class AppNotificationPolicy(
    val readAloud: Boolean,
    val askByVoice: Boolean,
    val autoReply: Boolean,
) {
    val anyEnabled: Boolean
        get() = readAloud || askByVoice || autoReply
}

object NotificationPrefs {
    private const val PREFS_NAME = "daksh_notification_prefs"
    const val KEY_AUTO_READ_NOTIFICATIONS = "autoReadNotifications"
    const val KEY_WHATSAPP_AUTO_REPLY_ENABLED = "whatsappAutoReplyNoResponseEnabled"
    const val KEY_WHATSAPP_AUTO_REPLY_TEXT = "whatsappAutoReplyNoResponseText"
    private const val KEY_AUTO_REPLY_COOLDOWNS_JSON = "whatsappAutoReplyCooldownsJson"

    private const val PREFIX_READ_ALOUD = "app_read_aloud_"
    private const val PREFIX_ASK_BY_VOICE = "app_ask_voice_"
    private const val PREFIX_AUTO_REPLY = "app_auto_reply_"

    const val DEFAULT_WHATSAPP_AUTO_REPLY_TEXT =
        "नमस्ते, अभी अक्षय कुमार अभी व्यस्त/उपलब्ध नहीं हैं। मैं उनका AI असिस्टेंट दक्ष बोल रहा हूँ — उनके आते ही आपका मैसेज बता दूँगा।"

    const val AUTO_REPLY_COOLDOWN_MS = 20L * 60L * 1000L

    private val _autoReadFlow = MutableStateFlow<Boolean?>(null)
    val autoReadFlow: StateFlow<Boolean?> = _autoReadFlow.asStateFlow()

    private val _autoReplyEnabledFlow = MutableStateFlow(false)
    val autoReplyEnabledFlow: StateFlow<Boolean> = _autoReplyEnabledFlow.asStateFlow()

    private val _autoReplyTextFlow = MutableStateFlow(DEFAULT_WHATSAPP_AUTO_REPLY_TEXT)
    val autoReplyTextFlow: StateFlow<String> = _autoReplyTextFlow.asStateFlow()

    private val _appPoliciesFlow = MutableStateFlow(
        MessagingApp.entries.associateWith { app ->
            AppNotificationPolicy(
                readAloud = app.defaultReadAloud,
                askByVoice = false,
                autoReply = false,
            )
        },
    )
    val appPoliciesFlow: StateFlow<Map<MessagingApp, AppNotificationPolicy>> = _appPoliciesFlow.asStateFlow()

    private val cooldownCache = ConcurrentHashMap<String, Long>()
    @Volatile
    private var cooldownsLoaded = false

    fun refreshAllAppPolicies(context: Context): Map<MessagingApp, AppNotificationPolicy> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val map = MessagingApp.entries.associateWith { app ->
            readPolicyFromPrefs(prefs, app)
        }
        _appPoliciesFlow.value = map
        val waPolicy = map[MessagingApp.WHATSAPP]
        if (waPolicy != null) {
            if (_autoReadFlow.value != waPolicy.readAloud) {
                _autoReadFlow.value = waPolicy.readAloud
            }
            if (_autoReplyEnabledFlow.value != waPolicy.autoReply) {
                _autoReplyEnabledFlow.value = waPolicy.autoReply
            }
        }
        return map
    }

    fun getAppPolicy(context: Context, app: MessagingApp): AppNotificationPolicy {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val policy = readPolicyFromPrefs(prefs, app)
        val current = _appPoliciesFlow.value
        if (current[app] != policy) {
            _appPoliciesFlow.value = current.toMutableMap().apply { put(app, policy) }
        }
        return policy
    }

    fun getAppPolicyForPackage(context: Context, packageName: String): AppNotificationPolicy? {
        val app = MessagingApp.resolveForPackage(context, packageName) ?: return null
        return getAppPolicy(context, app)
    }

    fun setAppReadAloudEnabled(context: Context, app: MessagingApp, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit().putBoolean("$PREFIX_READ_ALOUD${app.id}", enabled)
        if (app == MessagingApp.WHATSAPP) {
            editor.putBoolean(KEY_AUTO_READ_NOTIFICATIONS, enabled)
            _autoReadFlow.value = enabled
        }
        editor.apply()
        refreshAllAppPolicies(context)
    }

    fun setAppAskByVoiceEnabled(context: Context, app: MessagingApp, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("$PREFIX_ASK_BY_VOICE${app.id}", enabled).apply()
        refreshAllAppPolicies(context)
    }

    fun setAppAutoReplyEnabled(context: Context, app: MessagingApp, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit().putBoolean("$PREFIX_AUTO_REPLY${app.id}", enabled)
        if (app == MessagingApp.WHATSAPP) {
            editor.putBoolean(KEY_WHATSAPP_AUTO_REPLY_ENABLED, enabled)
            _autoReplyEnabledFlow.value = enabled
        }
        editor.apply()
        refreshAllAppPolicies(context)
    }

    fun isAutoReadEnabled(context: Context): Boolean {
        val enabled = getAppPolicy(context, MessagingApp.WHATSAPP).readAloud
        if (_autoReadFlow.value != enabled) {
            _autoReadFlow.value = enabled
        }
        return enabled
    }

    fun setAutoReadEnabled(context: Context, enabled: Boolean) {
        setAppReadAloudEnabled(context, MessagingApp.WHATSAPP, enabled)
    }

    fun isWhatsAppAutoReplyEnabled(context: Context): Boolean {
        val enabled = getAppPolicy(context, MessagingApp.WHATSAPP).autoReply
        if (_autoReplyEnabledFlow.value != enabled) {
            _autoReplyEnabledFlow.value = enabled
        }
        return enabled
    }

    fun setWhatsAppAutoReplyEnabled(context: Context, enabled: Boolean) {
        setAppAutoReplyEnabled(context, MessagingApp.WHATSAPP, enabled)
    }

    private fun readPolicyFromPrefs(
        prefs: android.content.SharedPreferences,
        app: MessagingApp,
    ): AppNotificationPolicy {
        val readKey = "$PREFIX_READ_ALOUD${app.id}"
        val askKey = "$PREFIX_ASK_BY_VOICE${app.id}"
        val autoKey = "$PREFIX_AUTO_REPLY${app.id}"

        val readAloud = if (app == MessagingApp.WHATSAPP && !prefs.contains(readKey)) {
            prefs.getBoolean(KEY_AUTO_READ_NOTIFICATIONS, true)
        } else {
            prefs.getBoolean(readKey, app.defaultReadAloud)
        }
        val askByVoice = prefs.getBoolean(askKey, false)
        val autoReply = if (app == MessagingApp.WHATSAPP && !prefs.contains(autoKey)) {
            prefs.getBoolean(KEY_WHATSAPP_AUTO_REPLY_ENABLED, false)
        } else {
            prefs.getBoolean(autoKey, false)
        }
        return AppNotificationPolicy(
            readAloud = readAloud,
            askByVoice = askByVoice,
            autoReply = autoReply,
        )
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

    private const val KEY_AUTO_CHAT_CONTACTS_SET = "whatsappAutoChatContactsSet"
    private val _autoChatContactsFlow = MutableStateFlow<Set<String>>(emptySet())
    val autoChatContactsFlow: StateFlow<Set<String>> = _autoChatContactsFlow.asStateFlow()
    @Volatile
    private var autoChatLoaded = false

    private fun ensureAutoChatLoaded(context: Context) {
        if (autoChatLoaded) return
        synchronized(this) {
            if (autoChatLoaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val saved = prefs.getStringSet(KEY_AUTO_CHAT_CONTACTS_SET, emptySet()).orEmpty().toSet()
            _autoChatContactsFlow.value = saved
            autoChatLoaded = true
        }
    }

    fun isAutoChatEnabledForContact(context: Context, senderName: String): Boolean {
        val norm = senderName.trim().lowercase()
        if (norm.isEmpty()) return false
        ensureAutoChatLoaded(context)
        return _autoChatContactsFlow.value.contains(norm)
    }

    fun setAutoChatForContact(context: Context, senderName: String, enabled: Boolean) {
        val norm = senderName.trim().lowercase()
        if (norm.isEmpty()) return
        ensureAutoChatLoaded(context)
        val updated = _autoChatContactsFlow.value.toMutableSet().apply {
            if (enabled) add(norm) else remove(norm)
        }.toSet()
        _autoChatContactsFlow.value = updated
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_AUTO_CHAT_CONTACTS_SET, updated)
            .apply()
    }
}
