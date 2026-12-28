package com.daksh.assistant.notifications

import android.app.Notification
import android.app.Person
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.os.BundleCompat
import com.daksh.assistant.memory.TaskMemoryStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

data class PersonalMessageRecord(
    val logId: Long,
    val notifKey: String,
    val appLabel: String,
    val packageName: String,
    val senderName: String,
    val messageText: String,
    val timestamp: Long,
    val hasDirectReply: Boolean,
    val mediaKind: PersonalMediaKind = PersonalMediaKind.TEXT,
)

class DakshNotificationListener : NotificationListenerService() {

    fun interface PersonalMessageListener {
        fun onNewPersonalMessage(record: PersonalMessageRecord)
    }

    private data class ActiveReplyTarget(
        val notifKey: String,
        val packageName: String,
        val senderName: String,
        val action: Notification.Action,
        val remoteInput: RemoteInput,
        val timestamp: Long,
        @Volatile var isExpired: Boolean = false,
    )

    private var memoryStore: TaskMemoryStore? = null

    override fun onCreate() {
        super.onCreate()
        memoryStore = TaskMemoryStore(applicationContext)
        instance = this
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) {
            instance = null
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        memoryStore?.close()
        memoryStore = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val statusBarNotif = sbn ?: return
        val pkg = statusBarNotif.packageName?.trim()?.lowercase().orEmpty()
        if (pkg !in ALLOWED_PACKAGES) return
        if (pkg == PKG_WHATSAPP || pkg == PKG_WHATSAPP_BUSINESS) {
            if (NotificationRadarService.isBlockedWhatsAppNotification(statusBarNotif)) return
        }

        val notification = statusBarNotif.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: Bundle.EMPTY
        if (extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return

        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        if (convTitle.isNotBlank() && !convTitle.equals(rawTitle, ignoreCase = true)) {
            return
        }

        if (containsIgnoredHeaderToken(rawTitle) || containsIgnoredHeaderToken(convTitle)) {
            return
        }

        val extracted = extractMessageContent(extras, rawTitle) ?: return
        val senderName = extracted.senderName
        val messageText = extracted.messageText

        if (senderName.isBlank() || messageText.isBlank()) return
        if (containsIgnoredHeaderToken(senderName) || containsIgnoredBodyText(messageText) || containsIgnoredBodyText(senderName)) {
            return
        }

        val now = System.currentTimeMillis()
        val eventTs = statusBarNotif.postTime.takeIf { it > 0L } ?: now
        if (isDuplicateWithinWindow(pkg, senderName, messageText, now)) {
            return
        }

        val notifKey = statusBarNotif.key?.takeIf { it.isNotBlank() }
            ?: "$pkg|$senderName|$eventTs"
        val appLabel = resolveAppLabel(pkg)

        val store = memoryStore ?: TaskMemoryStore(applicationContext).also { memoryStore = it }
        // Immediately persist valid 1-to-1 message BEFORE any callback or reply handling.
        val logId = store.insertNotificationLog(
            notifKey = notifKey,
            appLabel = appLabel,
            packageName = pkg,
            senderName = senderName,
            messageText = messageText,
            timestamp = eventTs,
        )

        val directReply = extractDirectReplyAction(notification)
        if (directReply != null) {
            val (action, remoteInput) = directReply
            activeReplies[notifKey] = ActiveReplyTarget(
                notifKey = notifKey,
                packageName = pkg,
                senderName = senderName,
                action = action,
                remoteInput = remoteInput,
                timestamp = eventTs,
                isExpired = false,
            )
            latestActiveNotifKey = notifKey
        }

        val record = PersonalMessageRecord(
            logId = logId,
            notifKey = notifKey,
            appLabel = appLabel,
            packageName = pkg,
            senderName = senderName,
            messageText = messageText,
            timestamp = eventTs,
            hasDirectReply = directReply != null,
        )

        _latestPersonalMessage.value = record
        listeners.forEach { listener ->
            try {
                listener.onNewPersonalMessage(record)
            } catch (_: Exception) {
                // Keep listener loop resilient if a subscriber throws.
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key?.takeIf { it.isNotBlank() } ?: return
        // NEVER delete from notification_logs; only expire in-memory RemoteInput/action.
        activeReplies[key]?.isExpired = true
        if (latestActiveNotifKey == key) {
            val replacement = activeReplies.values
                .filter { !it.isExpired }
                .maxByOrNull { it.timestamp }
            latestActiveNotifKey = replacement?.notifKey
        }
    }

    private fun extractMessageContent(
        extras: Bundle,
        rawTitle: String,
    ): ExtractedMessage? {
        val selfDisplayName = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)
            ?.toString()
            ?.trim()
            .orEmpty()

        val rawMessages = BundleCompat.getParcelableArray(
            extras,
            Notification.EXTRA_MESSAGES,
            Parcelable::class.java,
        )

        if (!rawMessages.isNullOrEmpty()) {
            var lastText = ""
            var lastMsgSender = ""
            for (item in rawMessages) {
                val msgBundle = item as? Bundle ?: continue
                val text = msgBundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (text.isEmpty()) continue
                val sender = extractSenderFromMessageBundle(msgBundle)
                lastText = text
                lastMsgSender = sender
            }
            if (lastText.isNotEmpty()) {
                // Ignore self-echo updates posted right after replying from notification shade.
                if (lastMsgSender.isNotBlank() &&
                    selfDisplayName.isNotBlank() &&
                    lastMsgSender.equals(selfDisplayName, ignoreCase = true)
                ) {
                    return null
                }
                val resolvedSender = rawTitle.ifBlank { lastMsgSender }
                return ExtractedMessage(
                    senderName = resolvedSender,
                    messageText = lastText,
                )
            }
        }

        val fallbackText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (fallbackText.isEmpty()) return null
        return ExtractedMessage(
            senderName = rawTitle,
            messageText = fallbackText,
        )
    }

    private fun extractSenderFromMessageBundle(msgBundle: Bundle): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val person = BundleCompat.getParcelable(msgBundle, "sender_person", Person::class.java)
            val personName = person?.name?.toString()?.trim().orEmpty()
            if (personName.isNotEmpty()) return personName
        }
        return msgBundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
    }

    private fun extractDirectReplyAction(
        notification: Notification,
    ): Pair<Notification.Action, RemoteInput>? {
        val actions = notification.actions ?: return null
        var fallbackAction: Pair<Notification.Action, RemoteInput>? = null

        for (action in actions) {
            if (action?.actionIntent == null) continue
            val inputs = action.remoteInputs
            if (inputs.isNullOrEmpty()) continue
            val freeFormInput = inputs.firstOrNull { it != null && it.allowFreeFormInput }
                ?: inputs.firstOrNull { it != null }
                ?: continue

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                action.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY
            ) {
                return action to freeFormInput
            }
            if (fallbackAction == null) {
                fallbackAction = action to freeFormInput
            }
        }
        return fallbackAction
    }

    private fun containsIgnoredHeaderToken(value: String): Boolean {
        if (value.isBlank()) return false
        val lower = value.lowercase()
        return IGNORED_HEADER_TOKENS.any { token -> lower.contains(token) }
    }

    private fun containsIgnoredBodyText(value: String): Boolean {
        if (value.isBlank()) return false
        val lower = value.lowercase()
        return IGNORED_BODY_TOKENS.any { token -> lower.contains(token) }
    }

    private fun isDuplicateWithinWindow(
        pkg: String,
        senderName: String,
        messageText: String,
        nowMs: Long,
    ): Boolean {
        val sig = "$pkg|${senderName.lowercase()}|${messageText.lowercase()}"
        val prev = recentMessageSignatures[sig]
        recentMessageSignatures[sig] = nowMs

        if (recentMessageSignatures.size > 120) {
            val cutoff = nowMs - DEDUP_WINDOW_MS
            recentMessageSignatures.entries.removeIf { it.value < cutoff }
        }
        return prev != null && (nowMs - prev) < DEDUP_WINDOW_MS
    }

    private fun resolveAppLabel(pkg: String): String = when (pkg) {
        PKG_WHATSAPP -> "WhatsApp"
        PKG_WHATSAPP_BUSINESS -> "WhatsApp Business"
        PKG_INSTAGRAM -> "Instagram"
        else -> try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString().trim().ifBlank { pkg }
        } catch (_: Exception) {
            pkg
        }
    }

    private data class ExtractedMessage(
        val senderName: String,
        val messageText: String,
    )

    companion object {
        private const val PKG_WHATSAPP = "com.whatsapp"
        private const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
        private const val PKG_INSTAGRAM = "com.instagram.android"

        private const val DEDUP_WINDOW_MS = 10_000L

        private val ALLOWED_PACKAGES = setOf(
            PKG_WHATSAPP,
            PKG_WHATSAPP_BUSINESS,
            PKG_INSTAGRAM,
        )

        private val IGNORED_HEADER_TOKENS = listOf(
            ":",
            "channel",
            "चैनल",
            "community",
            "broadcast",
            "group",
            "@newsletter",
        )

        private val IGNORED_BODY_TOKENS = listOf(
            "checking for new messages",
            "new messages",
            "messages from",
            "you reacted",
            "incoming call",
            "missed call",
            "backup",
            "syncing",
        )

        @Volatile
        var instance: DakshNotificationListener? = null
            private set

        @Volatile
        private var latestActiveNotifKey: String? = null

        private val activeReplies = ConcurrentHashMap<String, ActiveReplyTarget>()
        private val recentMessageSignatures = ConcurrentHashMap<String, Long>()
        private val listeners = CopyOnWriteArraySet<PersonalMessageListener>()

        private val _latestPersonalMessage = MutableStateFlow<PersonalMessageRecord?>(null)
        val latestPersonalMessage: StateFlow<PersonalMessageRecord?> = _latestPersonalMessage.asStateFlow()

        fun addListener(listener: PersonalMessageListener) {
            listeners.add(listener)
        }

        fun removeListener(listener: PersonalMessageListener) {
            listeners.remove(listener)
        }

        fun replyDirect(
            notifKeyOrLatest: String?,
            replyText: String,
        ): Boolean {
            val context = instance?.applicationContext ?: return false
            val cleanedReply = replyText.trim()
            if (cleanedReply.isEmpty()) return false

            val target = resolveReplyTarget(notifKeyOrLatest) ?: return false
            if (target.isExpired) return false
            val pendingIntent = target.action.actionIntent ?: return false

            return try {
                val fillInIntent = Intent()
                val resultsBundle = Bundle().apply {
                    putCharSequence(target.remoteInput.resultKey, cleanedReply)
                }
                RemoteInput.addResultsToIntent(
                    arrayOf(target.remoteInput),
                    fillInIntent,
                    resultsBundle,
                )
                pendingIntent.send(context, 0, fillInIntent)
                true
            } catch (_: Exception) {
                target.isExpired = true
                false
            }
        }

        private fun resolveReplyTarget(notifKeyOrLatest: String?): ActiveReplyTarget? {
            val requestedKey = notifKeyOrLatest?.trim().orEmpty()
            if (requestedKey.isNotEmpty() && !requestedKey.equals("latest", ignoreCase = true)) {
                return activeReplies[requestedKey]?.takeUnless { it.isExpired }
            }
            val latestKey = latestActiveNotifKey
            if (!latestKey.isNullOrBlank()) {
                activeReplies[latestKey]?.takeUnless { it.isExpired }?.let { return it }
            }
            return activeReplies.values
                .filter { !it.isExpired }
                .maxByOrNull { it.timestamp }
        }

        fun isEnabledInSettings(context: Context): Boolean {
            return try {
                val expected = ComponentName(context, DakshNotificationListener::class.java)
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners",
                ).orEmpty()
                enabled.split(':').any { entry ->
                    ComponentName.unflattenFromString(entry) == expected
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}
