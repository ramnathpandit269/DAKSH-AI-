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
import androidx.core.os.BundleCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Silent Background Notification Radar (0 API calls, 0 external uploads).
 * Tracks ONLY unread incoming messages from WhatsApp, WhatsApp Business, and SMS/Messages apps
 * in local SQLite, and marks them read automatically when the notification is dismissed.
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
        val appName = resolveMessagingAppName(pkg) ?: return

        val notification = statusBarNotif.notification ?: return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notification.extras ?: Bundle.EMPTY
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val messageText = extractLatestText(extras) ?: return

        val sender = when {
            convTitle.isNotBlank() && rawTitle.isNotBlank() && !convTitle.equals(rawTitle, ignoreCase = true) -> rawTitle
            rawTitle.isNotBlank() -> rawTitle
            convTitle.isNotBlank() -> convTitle
            else -> return
        }

        if (isNoiseText(sender) || isNoiseText(messageText)) return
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

    private fun extractLatestText(extras: Bundle): String? {
        val rawMessages = BundleCompat.getParcelableArray(
            extras,
            Notification.EXTRA_MESSAGES,
            Parcelable::class.java,
        )
        if (!rawMessages.isNullOrEmpty()) {
            for (idx in rawMessages.lastIndex downTo 0) {
                val bundle = rawMessages[idx] as? Bundle ?: continue
                val text = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (text.isNotEmpty()) return text
            }
        }
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        return text.ifBlank { null }
    }

    private fun isNoiseText(value: String): Boolean {
        val lower = value.lowercase()
        return NOISE_TOKENS.any { lower.contains(it) }
    }

    private fun resolveMessagingAppName(pkg: String): String? = when (pkg) {
        NotificationRadarStore.PKG_WHATSAPP -> "WhatsApp"
        NotificationRadarStore.PKG_WHATSAPP_BUSINESS -> "WhatsApp Business"
        in SMS_PACKAGES -> "SMS"
        else -> null
    }

    companion object {
        private val SMS_PACKAGES = setOf(
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.oplus.messaging",
            "com.coloros.messaging",
            "com.miui.sms",
        )

        private val NOISE_TOKENS = listOf(
            "checking for new messages",
            "backup in progress",
            "syncing messages",
            "whatsapp web is currently active",
            "missed voice call",
            "missed video call",
            "ongoing call",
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
