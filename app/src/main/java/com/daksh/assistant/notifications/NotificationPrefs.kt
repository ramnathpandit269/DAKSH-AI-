package com.daksh.assistant.notifications

import android.content.Context
import android.content.SharedPreferences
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
    val hindiLabel: String,
    val subtitleHi: String,
    val defaultReadAloud: Boolean,
    val isGroupStrict: Boolean,
) {
    WHATSAPP(
        id = "whatsapp",
        packageName = "com.whatsapp",
        displayName = "WhatsApp",
        hindiLabel = "व्हाट्सएप",
        subtitleHi = "DM और ग्रुप मैसेज",
        defaultReadAloud = true,
        isGroupStrict = false,
    ),
    WHATSAPP_BUSINESS(
        id = "whatsapp_business",
        packageName = "com.whatsapp.w4b",
        displayName = "WhatsApp Business",
        hindiLabel = "व्हाट्सएप बिज़नेस",
        subtitleHi = "बिज़नेस DM और ग्रुप",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    INSTAGRAM(
        id = "instagram",
        packageName = "com.instagram.android",
        displayName = "Instagram",
        hindiLabel = "इंस्टाग्राम",
        subtitleHi = "DM और ग्रुप (लाइक/अपलोड इग्नोर)",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    TELEGRAM(
        id = "telegram",
        packageName = "org.telegram.messenger",
        displayName = "Telegram",
        hindiLabel = "टेलीग्राम",
        subtitleHi = "प्राइवेट और ग्रुप चैट",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    MESSENGER(
        id = "messenger",
        packageName = "com.facebook.orca",
        displayName = "Messenger",
        hindiLabel = "मैसेंजर",
        subtitleHi = "फेसबुक मैसेंजर चैट और ग्रुप",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    FACEBOOK(
        id = "facebook",
        packageName = "com.facebook.katana",
        displayName = "Facebook",
        hindiLabel = "फेसबुक",
        subtitleHi = "फेसबुक मैसेज व अलर्ट",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    SMS_DEFAULT(
        id = "sms_default",
        packageName = "sms_default",
        displayName = "SMS / Messages",
        hindiLabel = "SMS",
        subtitleHi = "डिफ़ॉल्ट SMS ऐप संदेश",
        defaultReadAloud = false,
        isGroupStrict = false,
    ),
    GMAIL(
        id = "gmail",
        packageName = "com.google.android.gm",
        displayName = "Gmail",
        hindiLabel = "जीमेल",
        subtitleHi = "आने वाले ईमेल नोटिफिकेशन",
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
                pkg == FACEBOOK.packageName -> FACEBOOK
                pkg == GMAIL.packageName -> GMAIL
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

enum class NotificationReplyMode(
    val id: String,
    val shortLabelHi: String,
    val descriptionHi: String,
) {
    READ_ALOUD_ONLY(
        id = "read_only",
        shortLabelHi = "सिर्फ़ पढ़े",
        descriptionHi = "सिर्फ़ पढ़कर सुनाए — पूछे या रिप्लाई न करे",
    ),
    ASK_BEFORE_REPLY(
        id = "ask_first",
        shortLabelHi = "पूछकर रिप्लाई",
        descriptionHi = "पढ़कर पूछे, आपकी आवाज़ सुनकर रिप्लाई भेजे",
    ),
    SMART_AUTO_REPLY(
        id = "smart_auto",
        shortLabelHi = "स्मार्ट ऑटो",
        descriptionHi = "पढ़कर सुनाए और बिना स्क्रीन खोले तुरंत Gemini से रिप्लाई भेजे",
    ),
    ;

    companion object {
        fun fromId(raw: String?): NotificationReplyMode? =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) }
    }
}

data class AppNotificationPolicy(
    val readAloud: Boolean,
    val askByVoice: Boolean,
    val autoReply: Boolean,
    val replyMode: NotificationReplyMode = when {
        autoReply -> NotificationReplyMode.SMART_AUTO_REPLY
        askByVoice -> NotificationReplyMode.ASK_BEFORE_REPLY
        else -> NotificationReplyMode.READ_ALOUD_ONLY
    },
) {
    /** App is strictly ON only when its master readAloud toggle is enabled. */
    val anyEnabled: Boolean
        get() = readAloud
}

object NotificationPrefs {
    private const val PREFS_NAME = "daksh_notification_prefs"
    const val KEY_AUTO_READ_NOTIFICATIONS = "autoReadNotifications"
    const val KEY_WHATSAPP_AUTO_REPLY_ENABLED = "whatsappAutoReplyNoResponseEnabled"
    const val KEY_WHATSAPP_AUTO_REPLY_TEXT = "whatsappAutoReplyNoResponseText"
    const val KEY_CONFIRM_AFTER_AUTO_REPLY = "confirmAfterAutoReply"
    const val KEY_AUTO_REPLY_SILENT_MODE = "autoReplySilentMode"
    const val KEY_OPEN_HIDDEN_NOTIF_ENABLED = "openHiddenNotifEnabled"
    const val KEY_CONTINUOUS_REPLY_SPAM_ALERT = "continuousReplySpamAlert"
    private const val KEY_AUTO_REPLY_COOLDOWNS_JSON = "whatsappAutoReplyCooldownsJson"

    private const val PREFIX_READ_ALOUD = "app_read_aloud_"
    private const val PREFIX_ASK_BY_VOICE = "app_ask_voice_"
    private const val PREFIX_AUTO_REPLY = "app_auto_reply_"
    private const val PREFIX_REPLY_MODE = "app_reply_mode_"

    const val DEFAULT_WHATSAPP_AUTO_REPLY_TEXT =
        "अभी थोड़ा बिज़ी हूँ, थोड़ी देर में देखकर बात करता हूँ।"

    const val AUTO_REPLY_COOLDOWN_MS = 20L * 60L * 1000L

    private val _autoReadFlow = MutableStateFlow<Boolean?>(null)
    val autoReadFlow: StateFlow<Boolean?> = _autoReadFlow.asStateFlow()

    private val _autoReplyEnabledFlow = MutableStateFlow(false)
    val autoReplyEnabledFlow: StateFlow<Boolean> = _autoReplyEnabledFlow.asStateFlow()

    private val _autoReplyTextFlow = MutableStateFlow(DEFAULT_WHATSAPP_AUTO_REPLY_TEXT)
    val autoReplyTextFlow: StateFlow<String> = _autoReplyTextFlow.asStateFlow()

    private val _confirmAfterAutoReplyFlow = MutableStateFlow(true)
    val confirmAfterAutoReplyFlow: StateFlow<Boolean> = _confirmAfterAutoReplyFlow.asStateFlow()

    private val _autoReplySilentModeFlow = MutableStateFlow(false)
    val autoReplySilentModeFlow: StateFlow<Boolean> = _autoReplySilentModeFlow.asStateFlow()

    private val _openHiddenNotifEnabledFlow = MutableStateFlow(false)
    val openHiddenNotifEnabledFlow: StateFlow<Boolean> = _openHiddenNotifEnabledFlow.asStateFlow()

    private val _continuousReplySpamAlertFlow = MutableStateFlow(true)
    val continuousReplySpamAlertFlow: StateFlow<Boolean> = _continuousReplySpamAlertFlow.asStateFlow()

    private val _appPoliciesFlow = MutableStateFlow(
        MessagingApp.entries.associateWith { app ->
            AppNotificationPolicy(
                readAloud = app.defaultReadAloud,
                askByVoice = false,
                autoReply = false,
                replyMode = NotificationReplyMode.READ_ALOUD_ONLY,
            )
        },
    )
    val appPoliciesFlow: StateFlow<Map<MessagingApp, AppNotificationPolicy>> = _appPoliciesFlow.asStateFlow()

    private val cooldownCache = ConcurrentHashMap<String, Long>()
    @Volatile
    private var cooldownsLoaded = false

    private fun openPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun refreshAllAppPolicies(context: Context): Map<MessagingApp, AppNotificationPolicy> {
        val prefs = openPrefs(context)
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
        _confirmAfterAutoReplyFlow.value = prefs.getBoolean(KEY_CONFIRM_AFTER_AUTO_REPLY, true)
        _autoReplySilentModeFlow.value = prefs.getBoolean(KEY_AUTO_REPLY_SILENT_MODE, false)
        _openHiddenNotifEnabledFlow.value = prefs.getBoolean(KEY_OPEN_HIDDEN_NOTIF_ENABLED, false)
        _continuousReplySpamAlertFlow.value = prefs.getBoolean(KEY_CONTINUOUS_REPLY_SPAM_ALERT, true)
        return map
    }

    /**
     * Always reads live from SharedPreferences so toggle changes take effect immediately
     * inside NotificationListenerService without restarting the app.
     */
    fun getAppPolicy(context: Context, app: MessagingApp): AppNotificationPolicy {
        val prefs = openPrefs(context)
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

    /**
     * Persists synchronously via commit() so NotificationListenerService reads the exact
     * new toggle state immediately on the next notification.
     */
    fun setAppReadAloudEnabled(context: Context, app: MessagingApp, enabled: Boolean) {
        val prefs = openPrefs(context)
        val editor = prefs.edit().putBoolean("$PREFIX_READ_ALOUD${app.id}", enabled)
        if (!enabled) {
            // Turning OFF an app keeps its preferred mode saved, or strictly disables reading/replying via readAloud=false.
        }
        if (app == MessagingApp.WHATSAPP) {
            editor.putBoolean(KEY_AUTO_READ_NOTIFICATIONS, enabled)
            _autoReadFlow.value = enabled
        }
        editor.commit()
        refreshAllAppPolicies(context)
    }

    fun setAppReplyMode(
        context: Context,
        app: MessagingApp,
        mode: NotificationReplyMode,
        enableAppIfOff: Boolean = true,
    ) {
        val prefs = openPrefs(context)
        val askOn = mode == NotificationReplyMode.ASK_BEFORE_REPLY
        val autoOn = mode == NotificationReplyMode.SMART_AUTO_REPLY
        val editor = prefs.edit()
            .putString("$PREFIX_REPLY_MODE${app.id}", mode.id)
            .putBoolean("$PREFIX_ASK_BY_VOICE${app.id}", askOn)
            .putBoolean("$PREFIX_AUTO_REPLY${app.id}", autoOn)
        if (enableAppIfOff) {
            editor.putBoolean("$PREFIX_READ_ALOUD${app.id}", true)
            if (app == MessagingApp.WHATSAPP) {
                editor.putBoolean(KEY_AUTO_READ_NOTIFICATIONS, true)
                _autoReadFlow.value = true
            }
        }
        if (app == MessagingApp.WHATSAPP) {
            editor.putBoolean(KEY_WHATSAPP_AUTO_REPLY_ENABLED, autoOn)
            _autoReplyEnabledFlow.value = autoOn
        }
        editor.commit()
        refreshAllAppPolicies(context)
    }

    fun setAppAskByVoiceEnabled(context: Context, app: MessagingApp, enabled: Boolean) {
        val current = getAppPolicy(context, app)
        val nextMode = when {
            enabled -> NotificationReplyMode.ASK_BEFORE_REPLY
            current.replyMode == NotificationReplyMode.ASK_BEFORE_REPLY -> NotificationReplyMode.READ_ALOUD_ONLY
            else -> current.replyMode
        }
        setAppReplyMode(context, app, nextMode, enableAppIfOff = enabled)
    }

    fun setAppAutoReplyEnabled(context: Context, app: MessagingApp, enabled: Boolean) {
        val current = getAppPolicy(context, app)
        val nextMode = when {
            enabled -> NotificationReplyMode.SMART_AUTO_REPLY
            current.replyMode == NotificationReplyMode.SMART_AUTO_REPLY -> NotificationReplyMode.READ_ALOUD_ONLY
            else -> current.replyMode
        }
        setAppReplyMode(context, app, nextMode, enableAppIfOff = enabled)
    }

    fun isConfirmAfterAutoReplyEnabled(context: Context): Boolean {
        val enabled = openPrefs(context).getBoolean(KEY_CONFIRM_AFTER_AUTO_REPLY, true)
        if (_confirmAfterAutoReplyFlow.value != enabled) {
            _confirmAfterAutoReplyFlow.value = enabled
        }
        return enabled
    }

    fun setConfirmAfterAutoReplyEnabled(context: Context, enabled: Boolean) {
        openPrefs(context).edit().putBoolean(KEY_CONFIRM_AFTER_AUTO_REPLY, enabled).commit()
        _confirmAfterAutoReplyFlow.value = enabled
    }

    fun isAutoReplySilentModeEnabled(context: Context): Boolean {
        val enabled = openPrefs(context).getBoolean(KEY_AUTO_REPLY_SILENT_MODE, false)
        if (_autoReplySilentModeFlow.value != enabled) {
            _autoReplySilentModeFlow.value = enabled
        }
        return enabled
    }

    fun setAutoReplySilentModeEnabled(context: Context, enabled: Boolean) {
        openPrefs(context).edit().putBoolean(KEY_AUTO_REPLY_SILENT_MODE, enabled).commit()
        _autoReplySilentModeFlow.value = enabled
    }

    fun isOpenHiddenNotifEnabled(context: Context): Boolean {
        val enabled = openPrefs(context).getBoolean(KEY_OPEN_HIDDEN_NOTIF_ENABLED, false)
        if (_openHiddenNotifEnabledFlow.value != enabled) {
            _openHiddenNotifEnabledFlow.value = enabled
        }
        return enabled
    }

    fun setOpenHiddenNotifEnabled(context: Context, enabled: Boolean) {
        openPrefs(context).edit().putBoolean(KEY_OPEN_HIDDEN_NOTIF_ENABLED, enabled).commit()
        _openHiddenNotifEnabledFlow.value = enabled
    }

    fun isContinuousReplySpamAlertEnabled(context: Context): Boolean {
        val enabled = openPrefs(context).getBoolean(KEY_CONTINUOUS_REPLY_SPAM_ALERT, true)
        if (_continuousReplySpamAlertFlow.value != enabled) {
            _continuousReplySpamAlertFlow.value = enabled
        }
        return enabled
    }

    fun setContinuousReplySpamAlertEnabled(context: Context, enabled: Boolean) {
        openPrefs(context).edit().putBoolean(KEY_CONTINUOUS_REPLY_SPAM_ALERT, enabled).commit()
        _continuousReplySpamAlertFlow.value = enabled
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
        prefs: SharedPreferences,
        app: MessagingApp,
    ): AppNotificationPolicy {
        val readKey = "$PREFIX_READ_ALOUD${app.id}"
        val askKey = "$PREFIX_ASK_BY_VOICE${app.id}"
        val autoKey = "$PREFIX_AUTO_REPLY${app.id}"
        val modeKey = "$PREFIX_REPLY_MODE${app.id}"

        val readAloud = if (app == MessagingApp.WHATSAPP && !prefs.contains(readKey)) {
            prefs.getBoolean(KEY_AUTO_READ_NOTIFICATIONS, true)
        } else {
            prefs.getBoolean(readKey, app.defaultReadAloud)
        }

        val explicitMode = NotificationReplyMode.fromId(prefs.getString(modeKey, null))
        val replyMode = if (explicitMode != null) {
            explicitMode
        } else {
            val legacyAuto = if (app == MessagingApp.WHATSAPP && !prefs.contains(autoKey)) {
                prefs.getBoolean(KEY_WHATSAPP_AUTO_REPLY_ENABLED, false)
            } else {
                prefs.getBoolean(autoKey, false)
            }
            val legacyAsk = prefs.getBoolean(askKey, false)
            when {
                legacyAuto -> NotificationReplyMode.SMART_AUTO_REPLY
                legacyAsk -> NotificationReplyMode.ASK_BEFORE_REPLY
                else -> NotificationReplyMode.READ_ALOUD_ONLY
            }
        }

        return AppNotificationPolicy(
            readAloud = readAloud,
            askByVoice = readAloud && replyMode == NotificationReplyMode.ASK_BEFORE_REPLY,
            autoReply = readAloud && replyMode == NotificationReplyMode.SMART_AUTO_REPLY,
            replyMode = replyMode,
        )
    }

    fun getWhatsAppAutoReplyText(context: Context): String {
        val prefs = openPrefs(context)
        val saved = prefs.getString(KEY_WHATSAPP_AUTO_REPLY_TEXT, null)?.trim()
        val isLegacyAiSelfDisclosure = !saved.isNullOrBlank() && (
            saved.contains("AI असिस्टेंट", ignoreCase = true) ||
                saved.contains("दक्ष बोल रहा", ignoreCase = true) ||
                saved.contains("अक्षय कुमार अभी व्यस्त", ignoreCase = true)
            )
        val resolved = if (saved.isNullOrBlank() || isLegacyAiSelfDisclosure) {
            if (isLegacyAiSelfDisclosure) {
                prefs.edit().putString(KEY_WHATSAPP_AUTO_REPLY_TEXT, DEFAULT_WHATSAPP_AUTO_REPLY_TEXT).apply()
            }
            DEFAULT_WHATSAPP_AUTO_REPLY_TEXT
        } else {
            saved
        }
        if (_autoReplyTextFlow.value != resolved) {
            _autoReplyTextFlow.value = resolved
        }
        return resolved
    }

    fun setWhatsAppAutoReplyText(context: Context, text: String) {
        val cleaned = text.trim().ifBlank { DEFAULT_WHATSAPP_AUTO_REPLY_TEXT }
        openPrefs(context).edit().putString(KEY_WHATSAPP_AUTO_REPLY_TEXT, cleaned).commit()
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
            val prefs = openPrefs(context)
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
        openPrefs(context).edit().putString(KEY_AUTO_REPLY_COOLDOWNS_JSON, obj.toString()).apply()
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
            val prefs = openPrefs(context)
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
        openPrefs(context).edit().putStringSet(KEY_AUTO_CHAT_CONTACTS_SET, updated).commit()
    }
}
