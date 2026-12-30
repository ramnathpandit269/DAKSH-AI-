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
import androidx.core.app.NotificationCompat
import androidx.core.os.BundleCompat
import com.daksh.assistant.memory.TaskMemoryStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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

/**
 * Silent Background Notification Radar (0 API calls, 0 external uploads).
 * Strictly allowlists ONLY 1-to-1 personal incoming messages from WhatsApp
 * (`com.whatsapp` and `com.whatsapp.w4b`) in local SQLite, captures RemoteInput
 * reply actions in memory by sender key & notifKey, and drops ALL group
 * notifications (text, photos, videos, audio, document, stickers) and summaries.
 */
class NotificationRadarService : NotificationListenerService() {

    fun interface PersonalMessageListener {
        fun onNewPersonalMessage(record: PersonalMessageRecord)
    }

    private data class ActiveReplyTarget(
        val notifKey: String,
        val senderKey: String,
        val packageName: String,
        val senderName: String,
        val action: Notification.Action,
        val remoteInput: RemoteInput,
        val timestamp: Long,
        @Volatile var isExpired: Boolean = false,
    )

    private data class ParsedPersonalMessage(
        val senderName: String,
        val messageText: String,
        val mediaKind: PersonalMediaKind,
    )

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
        val appCtx = applicationContext
        val messagingApp = MessagingApp.resolveForPackage(appCtx, pkg) ?: return

        // Connected directly to per-app SharedPreferences so any toggle change applies immediately
        val policy = NotificationPrefs.getAppPolicy(appCtx, messagingApp)
        if (!policy.anyEnabled) return

        val appName = messagingApp.displayName
        val parsed = inspectPersonalMessagingNotification(appCtx, statusBarNotif, messagingApp) ?: return
        val now = System.currentTimeMillis()
        val ts = statusBarNotif.postTime.takeIf { it > 0L } ?: now
        if (isDuplicateWithinWindow(pkg, parsed.senderName, parsed.messageText, now)) {
            return
        }

        val notifKey = statusBarNotif.key?.takeIf { it.isNotBlank() }
            ?: "$pkg|${parsed.senderName}|$ts"
        val senderKey = NotificationPrefs.normalizedSenderKey(pkg, parsed.senderName)
        val notification = statusBarNotif.notification

        val directReply = notification?.let { extractDirectReplyAction(it) }
        if (directReply != null) {
            val (action, remoteInput) = directReply
            val target = ActiveReplyTarget(
                notifKey = notifKey,
                senderKey = senderKey,
                packageName = pkg,
                senderName = parsed.senderName,
                action = action,
                remoteInput = remoteInput,
                timestamp = ts,
                isExpired = false,
            )
            activeRepliesByKey[notifKey] = target
            activeRepliesBySender[senderKey] = target
            pruneExpiredReplies(now)
        }

        val record = PersonalMessageRecord(
            logId = 0L,
            notifKey = notifKey,
            appLabel = appName,
            packageName = pkg,
            senderName = parsed.senderName,
            messageText = parsed.messageText,
            timestamp = ts,
            hasDirectReply = directReply != null,
            mediaKind = parsed.mediaKind,
        )

        WhatsAppChatCoordinator.onIncomingWhatsAppMessage(appCtx, record)

        ioScope.launch {
            NotificationRadarStore.upsertUnread(
                context = appCtx,
                notifKey = notifKey,
                packageName = pkg,
                appName = appName,
                sender = parsed.senderName,
                messageText = parsed.messageText,
                timestamp = ts,
            )
            runCatching {
                val store = TaskMemoryStore(appCtx)
                try {
                    store.insertNotificationLog(
                        notifKey = notifKey,
                        appLabel = appName,
                        packageName = pkg,
                        senderName = parsed.senderName,
                        messageText = parsed.messageText,
                        timestamp = ts,
                    )
                } finally {
                    store.close()
                }
            }
        }

        listeners.forEach { listener ->
            try {
                listener.onNewPersonalMessage(record)
            } catch (_: Exception) {
                // Keep listener dispatch resilient.
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val key = sbn?.key?.takeIf { it.isNotBlank() } ?: return
        val removed = activeRepliesByKey.remove(key)
        if (removed != null) {
            removed.isExpired = true
            val mapped = activeRepliesBySender[removed.senderKey]
            if (mapped?.notifKey == key) {
                activeRepliesBySender.remove(removed.senderKey)
            }
        }
        val appCtx = applicationContext
        ioScope.launch {
            NotificationRadarStore.markReadByKey(appCtx, key)
        }
    }

    private fun inspectPersonalMessagingNotification(
        context: Context,
        statusBarNotif: StatusBarNotification,
        messagingApp: MessagingApp,
    ): ParsedPersonalMessage? {
        if (isBlockedMessagingNotification(context, statusBarNotif, messagingApp)) return null

        val notification = statusBarNotif.notification ?: return null
        val extras = notification.extras ?: Bundle.EMPTY
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val sender = rawTitle.trim()

        if (sender.isBlank() ||
            sender.equals(messagingApp.displayName, ignoreCase = true) ||
            sender.equals("WhatsApp", ignoreCase = true) ||
            sender.equals("WhatsApp Business", ignoreCase = true) ||
            sender.equals("Instagram", ignoreCase = true) ||
            sender.equals("Messenger", ignoreCase = true) ||
            sender.equals("Telegram", ignoreCase = true) ||
            sender.equals("Messages", ignoreCase = true) ||
            sender.equals("You", ignoreCase = true) ||
            sender.equals("आप", ignoreCase = true)
        ) {
            return null
        }

        val extracted = extractLatestPersonalContent(
            notification = notification,
            extras = extras,
            individualTitle = rawTitle,
            subText = subText,
            enforceStrictSubTextGroupRule = messagingApp.isGroupStrict,
        ) ?: return null
        if (extracted.messageText.isBlank()) return null

        if (isGroupSummaryOrTitle(sender) || isGroupSummaryOrTitle(extracted.messageText)) {
            return null
        }
        if (isNoiseText(sender) || isNoiseText(extracted.messageText) || isNoiseText(subText)) {
            return null
        }
        if (NotificationRadarStore.isSensitiveMessage(sender) ||
            NotificationRadarStore.isSensitiveMessage(extracted.messageText)
        ) {
            return null
        }

        return ParsedPersonalMessage(
            senderName = sender,
            messageText = extracted.messageText,
            mediaKind = extracted.mediaKind,
        )
    }

    private data class ExtractedContent(
        val messageText: String,
        val mediaKind: PersonalMediaKind,
    )

    private fun extractLatestPersonalContent(
        @Suppress("UNUSED_PARAMETER") notification: Notification,
        extras: Bundle,
        individualTitle: String,
        subText: String,
        enforceStrictSubTextGroupRule: Boolean,
    ): ExtractedContent? {
        val selfDisplayName = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)
            ?.toString()?.trim().orEmpty()

        val rawMessages = BundleCompat.getParcelableArray(
            extras,
            Notification.EXTRA_MESSAGES,
            Parcelable::class.java,
        )
        if (!rawMessages.isNullOrEmpty()) {
            var latestText = ""
            var latestMime: String? = null
            for (idx in 0 until rawMessages.size) {
                val bundle = rawMessages[idx] as? Bundle ?: continue
                val msgSender = extractSenderFromMessageBundle(bundle)
                if (msgSender.isNotBlank()) {
                    if ((selfDisplayName.isNotBlank() && msgSender.equals(selfDisplayName, ignoreCase = true)) ||
                        msgSender.equals("You", ignoreCase = true) ||
                        msgSender.equals("आप", ignoreCase = true)
                    ) {
                        if (idx == rawMessages.lastIndex) return null
                        continue
                    }
                    // Any message with non-empty sender differing from EXTRA_TITLE is a group chat.
                    if (!msgSender.equals(individualTitle.trim(), ignoreCase = true)) {
                        return null
                    }
                }
                val text = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                val mime = bundle.getString("type")?.trim()?.lowercase()
                if (text.isNotEmpty() || !mime.isNullOrBlank()) {
                    latestText = text
                    latestMime = mime
                }
            }
            if (latestText.isNotEmpty() || !latestMime.isNullOrBlank()) {
                if (enforceStrictSubTextGroupRule && hasGroupSenderPrefix(latestText, subText)) return null
                return formatPersonalMediaOrText(latestText, latestMime)
            }
        }

        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val extraText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val candidate = extraText.ifBlank { bigText }
        if (candidate.isBlank()) return null
        if (enforceStrictSubTextGroupRule &&
            (hasGroupSenderPrefix(candidate, subText) || hasGroupSenderPrefix(bigText, subText))
        ) {
            return null
        }
        return formatPersonalMediaOrText(candidate, mimeType = null)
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

    companion object {
        private const val DEDUP_WINDOW_MS = 10_000L
        private const val MAX_REPLY_CACHE = 40

        private val GROUP_SUMMARY_REGEX = Regex(
            "(\\b\\d+\\s+(?:new\\s+)?messages?\\s+from\\s+\\d+\\s+chats?\\b|" +
                "^\\d+\\s+(?:new\\s+)?messages?$|" +
                "\\bfrom\\s+\\d+\\s+chats?\\b|" +
                "\\d+\\s*(?:नए\\s*)?(?:मैसेज|संदेश)\\s*\\d+\\s*चैट)",
            RegexOption.IGNORE_CASE,
        )

        private val AT_GROUP_INDICATOR_REGEX = Regex(
            "(\\(@|@g\\.us\\b|\\s@\\s|^@|@\\s*\\S+)",
            RegexOption.IGNORE_CASE,
        )

        // Matches "~Rahul: message" unconditionally (WhatsApp group unsaved-member signature)
        private val TILDE_GROUP_SENDER_PREFIX_REGEX = Regex("^~\\s*[^\\n:]{1,40}:\\s+.+")

        // Matches "Rahul: message" when EXTRA_SUB_TEXT is present
        private val GROUP_SENDER_PREFIX_REGEX = Regex("^[^\\n:]{1,40}:\\s+.+")

        private val NOISE_TOKENS = listOf(
            "checking for new messages",
            "you may have new messages",
            "backup in progress",
            "backing up messages",
            "restoring messages",
            "restoring media",
            "syncing messages",
            "whatsapp web is active",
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

        private val PURE_PHOTO_LABELS = Regex("^(?:📷\\s*)?(?:photo|image|फ़ोटो|फोटो)$", RegexOption.IGNORE_CASE)
        private val PURE_VIDEO_LABELS = Regex("^(?:🎥|📹)?\\s*(?:video|वीडियो)$", RegexOption.IGNORE_CASE)
        private val PURE_VOICE_LABELS = Regex("^(?:🎤|🎙️)?\\s*(?:voice\\s*message|ptt|वॉइस\\s*मैसेज)(?:\\s*\\([0-9:]+\\))?$", RegexOption.IGNORE_CASE)
        private val PURE_AUDIO_LABELS = Regex("^(?:🎵|🎧)?\\s*(?:audio|ऑडियो)(?:\\s*\\([0-9:]+\\))?$", RegexOption.IGNORE_CASE)
        private val PURE_DOC_LABELS = Regex("^(?:📄|📎)?\\s*(?:document|doc|pdf|दस्तावेज़)(?:\\s*\\([^)]+\\))?$", RegexOption.IGNORE_CASE)
        private val PURE_STICKER_LABELS = Regex("^(?:👾|🖼️)?\\s*(?:sticker|स्टीकर|स्टिकर)$", RegexOption.IGNORE_CASE)
        private val PURE_GIF_LABELS = Regex("^(?:👾|🎞️)?\\s*gif$", RegexOption.IGNORE_CASE)

        @Volatile
        var instance: NotificationRadarService? = null
            private set

        private val activeRepliesByKey = ConcurrentHashMap<String, ActiveReplyTarget>()
        private val activeRepliesBySender = ConcurrentHashMap<String, ActiveReplyTarget>()
        private val recentMessageSignatures = ConcurrentHashMap<String, Long>()
        private val listeners = CopyOnWriteArraySet<PersonalMessageListener>()

        fun addListener(listener: PersonalMessageListener) {
            listeners.add(listener)
        }

        fun removeListener(listener: PersonalMessageListener) {
            listeners.remove(listener)
        }

        fun hasActiveReplyForSender(
            packageName: String,
            senderName: String,
        ): Boolean {
            val senderKey = NotificationPrefs.normalizedSenderKey(packageName, senderName)
            val target = activeRepliesBySender[senderKey] ?: return false
            return !target.isExpired
        }

        /**
         * Silent RemoteInput auto-reply / direct reply (NEVER opens any app or screen).
         */
        fun sendAutoReply(
            notifKey: String?,
            packageName: String,
            senderName: String,
            replyText: String,
        ): Boolean {
            val context = instance?.applicationContext ?: return false
            val cleanedReply = replyText.trim()
            if (cleanedReply.isEmpty()) return false

            val senderKey = NotificationPrefs.normalizedSenderKey(packageName, senderName)
            val target = notifKey?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { activeRepliesByKey[it]?.takeUnless { t -> t.isExpired } }
                ?: activeRepliesBySender[senderKey]?.takeUnless { it.isExpired }
                ?: return false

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

        fun isBlockedWhatsAppNotification(statusBarNotif: StatusBarNotification): Boolean {
            val pkg = statusBarNotif.packageName?.trim()?.lowercase().orEmpty()
            val app = when (pkg) {
                NotificationRadarStore.PKG_WHATSAPP -> MessagingApp.WHATSAPP
                NotificationRadarStore.PKG_WHATSAPP_BUSINESS -> MessagingApp.WHATSAPP_BUSINESS
                else -> return true
            }
            return isBlockedMessagingNotification(null, statusBarNotif, app)
        }

        /**
         * Bulletproof group/summary/noise blocker across all supported messaging apps.
         * Strictly blocks WhatsApp/Telegram groups, summaries, channels, and multi-sender alerts.
         */
        fun isBlockedMessagingNotification(
            @Suppress("UNUSED_PARAMETER") context: Context?,
            statusBarNotif: StatusBarNotification,
            messagingApp: MessagingApp,
        ): Boolean {
            if (statusBarNotif.isOngoing) return true
            val notification = statusBarNotif.notification ?: return true
            if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return true
            if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return true
            if (isIgnoredCategory(notification.category)) return true

            val extras = notification.extras ?: Bundle.EMPTY
            if (extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return true

            val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
            val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val ticker = notification.tickerText?.toString()?.trim().orEmpty()

            // WhatsApp & Telegram set EXTRA_CONVERSATION_TITLE on group/channel chats
            if (convTitle.isNotBlank()) return true

            val messagingStyle = runCatching {
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            }.getOrNull()
            if (messagingStyle != null) {
                if (messagingStyle.isGroupConversation) return true
                val styleConvTitle = messagingStyle.conversationTitle?.toString()?.trim().orEmpty()
                if (styleConvTitle.isNotBlank()) return true

                val distinctStyleSenders = LinkedHashSet<String>()
                for (msg in messagingStyle.messages) {
                    val mSender = msg.person?.name?.toString()?.trim().orEmpty()
                    if (mSender.isNotBlank() &&
                        !mSender.equals("You", ignoreCase = true) &&
                        !mSender.equals("आप", ignoreCase = true)
                    ) {
                        distinctStyleSenders.add(mSender.lowercase())
                        if (rawTitle.isNotBlank() && !mSender.equals(rawTitle, ignoreCase = true)) {
                            return true
                        }
                    }
                }
                if (distinctStyleSenders.size > 1) return true
            }

            if (rawTitle.isBlank()) return true

            if (messagingApp.isGroupStrict) {
                if (rawTitle.contains("(@", ignoreCase = true) ||
                    AT_GROUP_INDICATOR_REGEX.containsMatchIn(rawTitle) ||
                    AT_GROUP_INDICATOR_REGEX.containsMatchIn(subText)
                ) {
                    return true
                }

                val groupKey = statusBarNotif.groupKey.orEmpty()
                val tag = statusBarNotif.tag.orEmpty()
                if (groupKey.contains("@g.us", ignoreCase = true) ||
                    tag.contains("@g.us", ignoreCase = true) ||
                    groupKey.contains("@newsletter", ignoreCase = true) ||
                    groupKey.contains("channel", ignoreCase = true) ||
                    tag.contains("channel", ignoreCase = true)
                ) {
                    return true
                }

                val hasGroupWordInTitle = rawTitle.contains("ग्रुप", ignoreCase = true) ||
                    rawTitle.contains("group", ignoreCase = true) ||
                    rawTitle.contains("channel", ignoreCase = true)
                if (hasGroupWordInTitle &&
                    (rawTitle.contains(":") || rawTitle.contains(",") || rawTitle.contains("•") || subText.isNotBlank())
                ) {
                    return true
                }

                // Telegram / WhatsApp group sender-in-title patterns: "GroupName: Alice"
                if (rawTitle.contains(": ") || (subText.isNotBlank() && rawTitle.contains(" @ "))) {
                    return true
                }
                if (hasGroupSenderPrefix(rawText, subText) || hasGroupSenderPrefix(bigText, subText)) {
                    return true
                }
            }

            val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (!textLines.isNullOrEmpty()) {
                val lineSenders = LinkedHashSet<String>()
                for (line in textLines) {
                    val s = line?.toString()?.trim().orEmpty()
                    if (s.isEmpty()) continue
                    if (isGroupSummaryOrTitle(s) || isNoiseText(s)) return true
                    val colon = s.indexOf(": ")
                    if (colon in 1..40) {
                        lineSenders.add(s.substring(0, colon).trim().lowercase())
                    }
                }
                if (lineSenders.size > 1 || (messagingApp.isGroupStrict && lineSenders.size == 1 && subText.isNotBlank())) {
                    return true
                }
            }

            // Inspect EXTRA_MESSAGES sender & sender_person directly even if MessagingStyle returned null
            val rawMessages = BundleCompat.getParcelableArray(
                extras,
                Notification.EXTRA_MESSAGES,
                Parcelable::class.java,
            )
            if (!rawMessages.isNullOrEmpty()) {
                val distinctSenders = LinkedHashSet<String>()
                val selfDisplayName = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)
                    ?.toString()?.trim().orEmpty()
                for (item in rawMessages) {
                    val bundle = item as? Bundle ?: continue
                    val msgSender = extractSenderFromMessageBundle(bundle)
                    if (msgSender.isNotBlank() &&
                        !msgSender.equals("You", ignoreCase = true) &&
                        !msgSender.equals("आप", ignoreCase = true) &&
                        !(selfDisplayName.isNotBlank() && msgSender.equals(selfDisplayName, ignoreCase = true))
                    ) {
                        distinctSenders.add(msgSender.lowercase())
                        if (!msgSender.equals(rawTitle, ignoreCase = true)) {
                            return true
                        }
                    }
                }
                if (distinctSenders.size > 1) return true
            }

            if (isGroupSummaryOrTitle(rawTitle) ||
                isGroupSummaryOrTitle(subText) ||
                isGroupSummaryOrTitle(rawText) ||
                isGroupSummaryOrTitle(ticker)
            ) {
                return true
            }

            if (isNoiseText(rawTitle) ||
                isNoiseText(subText) ||
                isNoiseText(rawText) ||
                isNoiseText(ticker)
            ) {
                return true
            }

            return false
        }

        private fun hasGroupSenderPrefix(text: String, subText: String): Boolean {
            if (text.isBlank()) return false
            if (TILDE_GROUP_SENDER_PREFIX_REGEX.containsMatchIn(text)) return true
            if (subText.isNotBlank() && GROUP_SENDER_PREFIX_REGEX.containsMatchIn(text)) return true
            return false
        }

        private fun extractSenderFromMessageBundle(bundle: Bundle): String {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val person = BundleCompat.getParcelable(bundle, "sender_person", Person::class.java)
                val personName = person?.name?.toString()?.trim().orEmpty()
                if (personName.isNotEmpty()) return personName
            }
            return bundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
        }

        private fun formatPersonalMediaOrText(
            rawText: String,
            mimeType: String?,
        ): ExtractedContent {
            val cleaned = rawText.trim()
            val lower = cleaned.lowercase()
            val mime = mimeType?.lowercase().orEmpty()

            return when {
                PURE_STICKER_LABELS.matches(cleaned) ||
                    (mime == "image/webp" && lower.contains("sticker")) -> {
                    ExtractedContent("स्टीकर भेजा है", PersonalMediaKind.STICKER)
                }
                PURE_GIF_LABELS.matches(cleaned) || mime == "image/gif" -> {
                    ExtractedContent("GIF भेजा है", PersonalMediaKind.GIF)
                }
                PURE_PHOTO_LABELS.matches(cleaned) ||
                    (mime.startsWith("image/") && cleaned.isBlank()) -> {
                    ExtractedContent("📷 फोटो भेजी है", PersonalMediaKind.PHOTO)
                }
                cleaned.startsWith("📷") ||
                    (mime.startsWith("image/") && cleaned.isNotBlank()) -> {
                    val caption = cleaned.removePrefix("📷").trim()
                        .removePrefix("Photo").removePrefix("फ़ोटो").removePrefix("फोटो")
                        .trimStart(':', '-', ' ')
                    val display = if (caption.isNotBlank()) "📷 फोटो: $caption" else "📷 फोटो भेजी है"
                    ExtractedContent(display, PersonalMediaKind.PHOTO)
                }
                PURE_VIDEO_LABELS.matches(cleaned) ||
                    (mime.startsWith("video/") && cleaned.isBlank()) -> {
                    ExtractedContent("🎥 वीडियो भेजा है", PersonalMediaKind.VIDEO)
                }
                cleaned.startsWith("🎥") || cleaned.startsWith("📹") ||
                    (mime.startsWith("video/") && cleaned.isNotBlank()) -> {
                    val caption = cleaned.removePrefix("🎥").removePrefix("📹").trim()
                        .removePrefix("Video").removePrefix("वीडियो")
                        .trimStart(':', '-', ' ')
                    val display = if (caption.isNotBlank()) "🎥 वीडियो: $caption" else "🎥 वीडियो भेजा है"
                    ExtractedContent(display, PersonalMediaKind.VIDEO)
                }
                PURE_VOICE_LABELS.matches(cleaned) -> {
                    ExtractedContent("🎤 वॉइस मैसेज भेजा है", PersonalMediaKind.VOICE_NOTE)
                }
                cleaned.startsWith("🎤") || cleaned.startsWith("🎙️") -> {
                    ExtractedContent("🎤 वॉइस मैसेज भेजा है", PersonalMediaKind.VOICE_NOTE)
                }
                PURE_AUDIO_LABELS.matches(cleaned) || mime.startsWith("audio/") || cleaned.startsWith("🎵") -> {
                    ExtractedContent("🎵 ऑडियो भेजा है", PersonalMediaKind.AUDIO)
                }
                PURE_DOC_LABELS.matches(cleaned) ||
                    cleaned.startsWith("📄") ||
                    cleaned.startsWith("📎") ||
                    mime.startsWith("application/") -> {
                    ExtractedContent("📄 डॉक्यूमेंट भेजा है", PersonalMediaKind.DOCUMENT)
                }
                else -> ExtractedContent(cleaned, PersonalMediaKind.TEXT)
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

        private fun isDuplicateWithinWindow(
            pkg: String,
            senderName: String,
            messageText: String,
            nowMs: Long,
        ): Boolean {
            val sig = "$pkg|${senderName.trim().lowercase()}|${messageText.trim().lowercase()}"
            val prev = recentMessageSignatures[sig]
            recentMessageSignatures[sig] = nowMs
            if (recentMessageSignatures.size > 120) {
                val cutoff = nowMs - DEDUP_WINDOW_MS
                recentMessageSignatures.entries.removeIf { it.value < cutoff }
            }
            return prev != null && (nowMs - prev) < DEDUP_WINDOW_MS
        }

        private fun pruneExpiredReplies(nowMs: Long) {
            if (activeRepliesByKey.size <= MAX_REPLY_CACHE) return
            val staleCutoff = nowMs - (6L * 60L * 60L * 1000L)
            activeRepliesByKey.entries.removeIf { it.value.isExpired || it.value.timestamp < staleCutoff }
            activeRepliesBySender.entries.removeIf { it.value.isExpired || it.value.timestamp < staleCutoff }
        }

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
