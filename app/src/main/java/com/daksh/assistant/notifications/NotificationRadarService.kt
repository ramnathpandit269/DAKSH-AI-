package com.daksh.assistant.notifications

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcelable
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.os.BundleCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Silent Background Notification Radar (0 API calls, 0 external uploads).
 * Strictly allowlists ONLY 1-to-1 personal incoming messages from WhatsApp
 * (`com.whatsapp` and `com.whatsapp.w4b`) in local SQLite, silently ignoring
 * all other apps, group chats, summaries, calls, and ongoing/system banners.
 */
class NotificationRadarService : NotificationListenerService() {

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        NotificationRadarStore.setNotificationAccessNeeded(false)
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
        ioScope.cancel()
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val statusBarNotif = sbn ?: return
        val pkg = statusBarNotif.packageName?.trim()?.lowercase().orEmpty()
        val appName = resolveWhatsAppName(pkg) ?: return

        if (statusBarNotif.isOngoing) return
        val notification = statusBarNotif.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if (isIgnoredCategory(notification.category)) return

        val extras = notification.extras ?: Bundle.EMPTY
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        // Hard group exclusion: OS flag, MessagingStyle flag, conversation title mismatch, and WhatsApp group metadata
        if (isWhatsAppGroupNotification(statusBarNotif, notification, extras, rawTitle, convTitle, subText)) {
            return
        }

        val messageText = extractLatestPersonalMessageText(extras, rawTitle) ?: return
        if (messageText.isBlank()) return

        val sender = rawTitle.trim()
        if (sender.isBlank() ||
            sender.equals("WhatsApp", ignoreCase = true) ||
            sender.equals("WhatsApp Business", ignoreCase = true) ||
            sender.equals("You", ignoreCase = true)
        ) {
            return
        }

        // Skip group-sender prefixed strings ("Sender: msg") when EXTRA_SUB_TEXT is present
        if (subText.isNotBlank() && (sender.contains(": ") || GROUP_SENDER_PREFIX_REGEX.matches(messageText))) {
            return
        }

        if (isGroupSummaryOrTitle(sender) || isGroupSummaryOrTitle(convTitle) || isGroupSummaryOrTitle(messageText)) {
            return
        }
        if (isNoiseText(sender) || isNoiseText(messageText) || isNoiseText(convTitle) || isNoiseText(subText)) {
            return
        }
        if (NotificationRadarStore.isSensitiveMessage(sender) ||
            NotificationRadarStore.isSensitiveMessage(messageText)
        ) {
            return
        }

        val notifKey = statusBarNotif.key?.takeIf { it.isNotBlank() }
            ?: "$pkg|$sender|${statusBarNotif.postTime}"
        val ts = statusBarNotif.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val appCtx = applicationContext

        ioScope.launch {
            NotificationRadarStore.upsertUnread(
                context = appCtx,
                notifKey = notifKey,
                packageName = pkg,
                appName = appName,
                sender = sender,
                messageText = messageText,
                timestamp = ts,
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key?.takeIf { it.isNotBlank() } ?: return
        val appCtx = applicationContext
        ioScope.launch {
            NotificationRadarStore.markReadByKey(appCtx, key)
        }
    }

    private fun isIgnoredCategory(category: String?): Boolean = when (category) {
        Notification.CATEGORY_CALL,
        Notification.CATEGORY_SERVICE,
        Notification.CATEGORY_PROGRESS,
        Notification.CATEGORY_STATUS,
        Notification.CATEGORY_SYSTEM,
        Notification.CATEGORY_PROMO,
        Notification.CATEGORY_ALARM,
        Notification.CATEGORY_TRANSPORT,
        -> true
        else -> false
    }

    private fun isWhatsAppGroupNotification(
        sbn: StatusBarNotification,
        notification: Notification,
        extras: Bundle,
        rawTitle: String,
        convTitle: String,
        subText: String,
    ): Boolean {
        if (extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return true

        val messagingStyle = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull()
        if (messagingStyle != null) {
            if (messagingStyle.isGroupConversation) return true
            val styleConvTitle = messagingStyle.conversationTitle?.toString()?.trim().orEmpty()
            if (styleConvTitle.isNotBlank() && rawTitle.isNotBlank() && !styleConvTitle.equals(rawTitle, ignoreCase = true)) {
                return true
            }
            if (styleConvTitle.isNotBlank() && AT_GROUP_INDICATOR_REGEX.containsMatchIn(styleConvTitle)) {
                return true
            }
        }

        if (convTitle.isNotBlank() && !convTitle.equals(rawTitle, ignoreCase = true)) {
            return true
        }
        if (rawTitle.isBlank()) return true

        val groupKey = sbn.groupKey.orEmpty()
        val tag = sbn.tag.orEmpty()
        if (groupKey.contains("@g.us", ignoreCase = true) || tag.contains("@g.us", ignoreCase = true)) {
            return true
        }
        if (AT_GROUP_INDICATOR_REGEX.containsMatchIn(rawTitle) ||
            AT_GROUP_INDICATOR_REGEX.containsMatchIn(convTitle) ||
            AT_GROUP_INDICATOR_REGEX.containsMatchIn(subText)
        ) {
            return true
        }
        if (subText.isNotBlank() && (rawTitle.contains(": ") || rawTitle.contains(" @ "))) {
            return true
        }
        return false
    }

    private fun extractLatestPersonalMessageText(extras: Bundle, individualTitle: String): String? {
        val rawMessages = BundleCompat.getParcelableArray(
            extras,
            Notification.EXTRA_MESSAGES,
            Parcelable::class.java,
        )
        if (!rawMessages.isNullOrEmpty()) {
            val distinctSenders = LinkedHashSet<String>()
            var latestText: String? = null
            for (idx in 0 until rawMessages.size) {
                val bundle = rawMessages[idx] as? Bundle ?: continue
                val msgSender = bundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
                if (msgSender.isNotBlank() && !msgSender.equals("You", ignoreCase = true)) {
                    distinctSenders.add(msgSender.lowercase())
                }
                val text = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) {
                    latestText = text
                }
            }
            // If more than one sender appears in the same notification, treat as a group chat and skip
            if (distinctSenders.size > 1) return null
            if (distinctSenders.size == 1 && individualTitle.isNotBlank()) {
                val onlySender = distinctSenders.first()
                if (!onlySender.equals(individualTitle.trim(), ignoreCase = true)) {
                    return null
                }
            }
            if (!latestText.isNullOrBlank()) return latestText
        }
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        return text.ifBlank { null }
    }

    private fun isGroupSummaryOrTitle(value: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return false
        return GROUP_SUMMARY_REGEX.containsMatchIn(trimmed)
    }

    private fun isNoiseText(value: String): Boolean {
        val lower = value.lowercase()
        return NOISE_TOKENS.any { lower.contains(it) }
    }

    private fun resolveWhatsAppName(pkg: String): String? = when (pkg) {
        NotificationRadarStore.PKG_WHATSAPP -> "WhatsApp"
        NotificationRadarStore.PKG_WHATSAPP_BUSINESS -> "WhatsApp Business"
        else -> null
    }

    companion object {
        private val GROUP_SUMMARY_REGEX = Regex(
            "(\\b\\d+\\s+(?:new\\s+)?messages?\\s+from\\s+\\d+\\s+chats?\\b|" +
                "^\\d+\\s+(?:new\\s+)?messages?$|" +
                "\\bfrom\\s+\\d+\\s+chats?\\b|" +
                "\\d+\\s*(?:नए\\s*)?(?:मैसेज|संदेश)\\s*\\d+\\s*चैट)",
            RegexOption.IGNORE_CASE,
        )

        private val AT_GROUP_INDICATOR_REGEX = Regex(
            "(@g\\.us\\b|\\s@\\s|^@|@\\s*\\S+)",
            RegexOption.IGNORE_CASE,
        )

        private val GROUP_SENDER_PREFIX_REGEX = Regex("^[^\\n:]{1,40}:\\s+.+")

        private val NOISE_TOKENS = listOf(
            "checking for new messages",
            "you may have new messages",
            "backup in progress",
            "backing up messages",
            "restoring messages",
            "restoring media",
            "syncing messages",
            "whatsapp web is currently active",
            "whatsapp web",
            "logged in on",
            "incoming voice call",
            "incoming video call",
            "missed voice call",
            "missed video call",
            "missed call",
            "ongoing voice call",
            "ongoing video call",
            "ongoing call",
            "ringing",
            "status update",
            "new status",
            "uploading",
            "downloading",
            "sending message",
        )

        @Volatile
        var instance: NotificationRadarService? = null
            private set

        fun isEnabledInSettings(context: Context): Boolean {
            return try {
                val expected = ComponentName(context, NotificationRadarService::class.java)
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    "enabled_notification_listeners",
                ).orEmpty()
                enabled.split(':').any { entry ->
                    ComponentName.unflattenFromString(entry) == expected
                }
            } catch (_: Throwable) {
                false
            }
        }

        fun openNotificationAccessSettings(context: Context): Boolean {
            return try {
                val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}
