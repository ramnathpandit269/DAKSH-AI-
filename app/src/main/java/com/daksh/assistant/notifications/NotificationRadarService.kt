package com.daksh.assistant.notifications

import android.app.Notification
import android.app.PendingIntent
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
    val groupName: String = "",
)

/**
 * Live multi-app NotificationListenerService supporting:
 * - WhatsApp (`com.whatsapp`) & Business (`com.whatsapp.w4b`) DMs + Groups
 * - Instagram (`com.instagram.android`) DMs + Groups (ignores likes/follows/uploads)
 * - Telegram (`org.telegram.messenger`, `org.telegram.messenger.web`, `org.thunderdog.challegram`)
 * - Facebook Messenger (`com.facebook.orca`) & Facebook (`com.facebook.katana`)
 * - Default SMS (`Telephony.Sms.getDefaultSmsPackage` + common SMS fallbacks)
 * - Gmail (`com.google.android.gm`)
 *
 * Strictly checks each app's live SharedPreferences toggle immediately on every notification.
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
        val groupName: String,
        val messageText: String,
        val mediaKind: PersonalMediaKind,
    )

    private data class ExtractedContent(
        val senderOverride: String,
        val groupName: String,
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

        // Always read live SharedPreferences so any toggle change applies immediately (no restart).
        val policy = NotificationPrefs.getAppPolicy(appCtx, messagingApp)
        if (!policy.anyEnabled) return

        val appName = messagingApp.displayName
        val parsed = inspectMessagingNotification(appCtx, statusBarNotif, messagingApp) ?: return
        val now = System.currentTimeMillis()
        val ts = statusBarNotif.postTime.takeIf { it > 0L } ?: now
        if (isDuplicateWithinWindow(pkg, parsed.groupName, parsed.senderName, parsed.messageText, now)) {
            return
        }

        val notifKey = statusBarNotif.key?.takeIf { it.isNotBlank() }
            ?: "$pkg|${parsed.groupName}|${parsed.senderName}|$ts"
        val replyLookupName = parsed.groupName.ifBlank { parsed.senderName }
        val senderKey = NotificationPrefs.normalizedSenderKey(pkg, replyLookupName)
        val notification = statusBarNotif.notification
        val contentIntent = notification?.contentIntent
        if (contentIntent != null) {
            activeContentIntentsByKey[notifKey] = contentIntent
            activeContentIntentsBySender[senderKey] = contentIntent
            if (parsed.groupName.isNotBlank()) {
                val indivKey = NotificationPrefs.normalizedSenderKey(pkg, parsed.senderName)
                activeContentIntentsBySender[indivKey] = contentIntent
            }
        }

        val directReply = notification?.let { extractDirectReplyAction(it) }
        if (directReply != null) {
            val (action, remoteInput) = directReply
            val target = ActiveReplyTarget(
                notifKey = notifKey,
                senderKey = senderKey,
                packageName = pkg,
                senderName = replyLookupName,
                action = action,
                remoteInput = remoteInput,
                timestamp = ts,
                isExpired = false,
            )
            activeRepliesByKey[notifKey] = target
            activeRepliesBySender[senderKey] = target
            if (parsed.groupName.isNotBlank()) {
                val indivKey = NotificationPrefs.normalizedSenderKey(pkg, parsed.senderName)
                activeRepliesBySender[indivKey] = target
            }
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
            groupName = parsed.groupName,
        )

        WhatsAppChatCoordinator.onIncomingWhatsAppMessage(appCtx, record)

        val logSender = if (parsed.groupName.isNotBlank()) {
            "${parsed.groupName} (${parsed.senderName})"
        } else {
            parsed.senderName
        }

        ioScope.launch {
            NotificationRadarStore.upsertUnread(
                context = appCtx,
                notifKey = notifKey,
                packageName = pkg,
                appName = appName,
                sender = logSender,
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
                        senderName = logSender,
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
        activeContentIntentsByKey.remove(key)
        val appCtx = applicationContext
        ioScope.launch {
            NotificationRadarStore.markReadByKey(appCtx, key)
        }
    }

    private fun inspectMessagingNotification(
        context: Context,
        statusBarNotif: StatusBarNotification,
        messagingApp: MessagingApp,
    ): ParsedPersonalMessage? {
        if (isBlockedMessagingNotification(context, statusBarNotif, messagingApp)) return null

        val notification = statusBarNotif.notification ?: return null
        val extras = notification.extras ?: Bundle.EMPTY
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val hasDirectReply = extractDirectReplyAction(notification) != null

        val extracted = extractLatestMessageContent(
            notification = notification,
            extras = extras,
            rawTitle = rawTitle,
            convTitle = convTitle,
            subText = subText,
            messagingApp = messagingApp,
        ) ?: return null

        if (extracted.messageText.isBlank()) return null

        // Determine final sender & group cleanly across WhatsApp, Instagram, Telegram, Messenger, SMS
        var resolvedGroup = extracted.groupName
        var resolvedSender = extracted.senderOverride.ifBlank { rawTitle }.trim()
        var resolvedText = extracted.messageText.trim()

        // Handle "GroupName: Sender" or "Sender" inside title when MessagingStyle wasn't populated
        if (resolvedGroup.isBlank() && resolvedSender.contains(": ")) {
            val idx = resolvedSender.indexOf(": ")
            val left = resolvedSender.substring(0, idx).trim()
            val right = resolvedSender.substring(idx + 2).trim()
            if (left.isNotEmpty() && right.isNotEmpty()) {
                resolvedGroup = left
                resolvedSender = right
            }
        }

        // Handle "GroupName (@sender)" style in WhatsApp titles
        if (resolvedGroup.isBlank() && resolvedSender.contains(" (") && resolvedSender.endsWith(")")) {
            val parenIdx = resolvedSender.lastIndexOf(" (")
            if (parenIdx > 0) {
                val left = resolvedSender.substring(0, parenIdx).trim()
                val inside = resolvedSender.substring(parenIdx + 2, resolvedSender.length - 1).trim()
                if (inside.startsWith("@") || (messagingApp == MessagingApp.WHATSAPP && subText.isNotBlank())) {
                    resolvedGroup = left
                    resolvedSender = inside.removePrefix("@").trim().ifBlank { resolvedSender }
                }
            }
        }

        // Handle "Sender: actual message" inside message body for group chats
        if (resolvedGroup.isNotBlank() || extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) {
            val colonIdx = resolvedText.indexOf(": ")
            if (colonIdx in 1..40 && (resolvedSender.equals(resolvedGroup, ignoreCase = true) || resolvedSender == rawTitle)) {
                val possibleSender = resolvedText.substring(0, colonIdx).trim().removePrefix("~").trim()
                val bodyAfter = resolvedText.substring(colonIdx + 2).trim()
                if (possibleSender.isNotBlank() && bodyAfter.isNotBlank()) {
                    if (resolvedGroup.isBlank()) resolvedGroup = rawTitle
                    resolvedSender = possibleSender
                    resolvedText = bodyAfter
                }
            }
        } else if (messagingApp == MessagingApp.WHATSAPP || messagingApp == MessagingApp.WHATSAPP_BUSINESS) {
            // WhatsApp unsaved member in group often uses "~Rahul: hello"
            if (TILDE_GROUP_SENDER_PREFIX_REGEX.containsMatchIn(resolvedText)) {
                val colonIdx = resolvedText.indexOf(": ")
                if (colonIdx in 1..40) {
                    val member = resolvedText.substring(0, colonIdx).removePrefix("~").trim()
                    val bodyAfter = resolvedText.substring(colonIdx + 2).trim()
                    if (member.isNotBlank() && bodyAfter.isNotBlank()) {
                        resolvedGroup = rawTitle
                        resolvedSender = member
                        resolvedText = bodyAfter
                    }
                }
            }
        }

        // Strip trailing Instagram account tag if title looks like "rahul_k (my_account)"
        if (messagingApp == MessagingApp.INSTAGRAM && resolvedGroup.isBlank()) {
            val parenIdx = resolvedSender.indexOf(" (")
            if (parenIdx > 0 && resolvedSender.endsWith(")")) {
                resolvedSender = resolvedSender.substring(0, parenIdx).trim()
            }
        }

        if (resolvedSender.isBlank() ||
            resolvedSender.equals("You", ignoreCase = true) ||
            resolvedSender.equals("आप", ignoreCase = true) ||
            isGenericAppTitle(resolvedSender, messagingApp)
        ) {
            return null
        }

        // Filter Instagram non-DM noise (likes, follows, uploads, reel/story notifications)
        if (messagingApp == MessagingApp.INSTAGRAM &&
            isInstagramNoiseNotification(resolvedSender, resolvedText, hasDirectReply, notification.category)
        ) {
            return null
        }

        if (isGroupSummaryOrTitle(resolvedSender) || isGroupSummaryOrTitle(resolvedText)) {
            return null
        }
        if (isNoiseText(resolvedSender) || isNoiseText(resolvedText) || isNoiseText(subText)) {
            return null
        }
        if (NotificationRadarStore.isSensitiveMessage(resolvedSender) ||
            NotificationRadarStore.isSensitiveMessage(resolvedText)
        ) {
            return null
        }

        // Avoid repeating groupName if identical to senderName
        val cleanGroup = if (resolvedGroup.equals(resolvedSender, ignoreCase = true)) "" else resolvedGroup

        return ParsedPersonalMessage(
            senderName = resolvedSender,
            groupName = cleanGroup,
            messageText = resolvedText,
            mediaKind = extracted.mediaKind,
        )
    }

    private fun extractLatestMessageContent(
        notification: Notification,
        extras: Bundle,
        rawTitle: String,
        convTitle: String,
        subText: String,
        messagingApp: MessagingApp,
    ): ExtractedContent? {
        val selfDisplayName = extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME)
            ?.toString()?.trim().orEmpty()

        // 1. Prefer AndroidX MessagingStyle (handles WhatsApp, Instagram, Telegram, Messenger, Google Messages reliably)
        val style = runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
        }.getOrNull()
        if (style != null && style.messages.isNotEmpty()) {
            val styleGroup = style.conversationTitle?.toString()?.trim().orEmpty()
                .ifBlank { convTitle }
            val selfName = style.user.name?.toString()?.trim().orEmpty().ifBlank { selfDisplayName }
            var latestSender = ""
            var latestText = ""
            var latestMime: String? = null

            for (idx in style.messages.indices) {
                val msg = style.messages[idx]
                val msgSender = msg.person?.name?.toString()?.trim().orEmpty()
                if (msgSender.isNotBlank() && isSelfSender(msgSender, selfName)) {
                    if (idx == style.messages.lastIndex) return null
                    continue
                }
                val text = msg.text?.toString()?.trim().orEmpty()
                val mime = msg.dataMimeType?.trim()?.lowercase()
                if (text.isNotEmpty() || !mime.isNullOrBlank()) {
                    latestSender = msgSender
                    latestText = text
                    latestMime = mime
                }
            }
            if (latestText.isNotEmpty() || !latestMime.isNullOrBlank()) {
                val formatted = formatPersonalMediaOrText(latestText, latestMime)
                val finalGroup = if (style.isGroupConversation || styleGroup.isNotBlank()) {
                    styleGroup.ifBlank { rawTitle }
                } else {
                    ""
                }
                return ExtractedContent(
                    senderOverride = latestSender.ifBlank { rawTitle },
                    groupName = finalGroup,
                    messageText = formatted.messageText,
                    mediaKind = formatted.mediaKind,
                )
            }
        }

        // 2. Fallback to Notification.EXTRA_MESSAGES bundle array
        val rawMessages = BundleCompat.getParcelableArray(
            extras,
            Notification.EXTRA_MESSAGES,
            Parcelable::class.java,
        )
        if (!rawMessages.isNullOrEmpty()) {
            var latestSender = ""
            var latestText = ""
            var latestMime: String? = null
            for (idx in rawMessages.indices) {
                val bundle = rawMessages[idx] as? Bundle ?: continue
                val msgSender = extractSenderFromMessageBundle(bundle)
                if (msgSender.isNotBlank() && isSelfSender(msgSender, selfDisplayName)) {
                    if (idx == rawMessages.lastIndex) return null
                    continue
                }
                val text = bundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                val mime = bundle.getString("type")?.trim()?.lowercase()
                if (text.isNotEmpty() || !mime.isNullOrBlank()) {
                    latestSender = msgSender
                    latestText = text
                    latestMime = mime
                }
            }
            if (latestText.isNotEmpty() || !latestMime.isNullOrBlank()) {
                val formatted = formatPersonalMediaOrText(latestText, latestMime)
                val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) ||
                    (convTitle.isNotBlank() && messagingApp != MessagingApp.GMAIL)
                val finalGroup = if (isGroup) convTitle.ifBlank { rawTitle } else ""
                return ExtractedContent(
                    senderOverride = latestSender.ifBlank { rawTitle },
                    groupName = finalGroup,
                    messageText = formatted.messageText,
                    mediaKind = formatted.mediaKind,
                )
            }
        }

        // 3. Fallback to EXTRA_BIG_TEXT / EXTRA_TEXT / EXTRA_TEXT_LINES
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val extraText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf { line -> line.isNotEmpty() } }
            .orEmpty()
        val lastMeaningfulLine = textLines.lastOrNull { !NotificationReplyHelper.isHiddenMessagePreview(it) }
            ?: textLines.lastOrNull().orEmpty()

        val primaryCandidate = extraText.ifBlank { bigText }
        val candidate = when {
            primaryCandidate.isBlank() -> lastMeaningfulLine
            NotificationReplyHelper.isHiddenMessagePreview(primaryCandidate) &&
                lastMeaningfulLine.isNotBlank() &&
                !NotificationReplyHelper.isHiddenMessagePreview(lastMeaningfulLine) -> lastMeaningfulLine
            else -> primaryCandidate
        }
        if (candidate.isBlank()) return null

        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) ||
            (convTitle.isNotBlank() && messagingApp != MessagingApp.GMAIL && !convTitle.equals(rawTitle, ignoreCase = true))
        val formatted = formatPersonalMediaOrText(candidate, mimeType = null)
        return ExtractedContent(
            senderOverride = rawTitle,
            groupName = if (isGroup) convTitle.ifBlank { subText } else "",
            messageText = formatted.messageText,
            mediaKind = formatted.mediaKind,
        )
    }

    private fun isSelfSender(sender: String, selfDisplayName: String): Boolean =
        (selfDisplayName.isNotBlank() && sender.equals(selfDisplayName, ignoreCase = true)) ||
            sender.equals("You", ignoreCase = true) ||
            sender.equals("आप", ignoreCase = true)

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

        private val TILDE_GROUP_SENDER_PREFIX_REGEX = Regex("^~\\s*[^\\n:]{1,40}:\\s+.+")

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
            "posting to",
            "posted to",
            "finished uploading",
            "upload complete",
        )

        private val INSTAGRAM_NON_DM_TOKENS = listOf(
            "liked your",
            "started following",
            "requested to follow",
            "accepted your follow",
            "mentioned you in",
            "commented:",
            "commented on",
            "replied to your comment",
            "tagged you",
            "is live now",
            "posted a reel",
            "shared a reel",
            "viewed your story",
            "suggested for you",
            "new post from",
            "uploaded",
            "posting",
            "finishing up",
            "added to their story",
            "reacted to your story",
            "likes on your",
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
        private val activeContentIntentsByKey = ConcurrentHashMap<String, PendingIntent>()
        private val activeContentIntentsBySender = ConcurrentHashMap<String, PendingIntent>()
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
            val cleanedReply = NotificationReplyHelper.cleanOutgoingReply(replyText)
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

        /**
         * Opens a messaging notification's PendingIntent directly into the conversation screen
         * so in-app auto-reply can complete when RemoteInput is unavailable (e.g. some Instagram/group alerts).
         */
        fun openNotificationContentIntent(
            notifKey: String?,
            packageName: String,
            senderName: String,
        ): Boolean {
            val senderKey = NotificationPrefs.normalizedSenderKey(packageName, senderName)
            val intent = notifKey?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { activeContentIntentsByKey[it] }
                ?: activeContentIntentsBySender[senderKey]
                ?: return false
            return try {
                intent.send()
                true
            } catch (_: Exception) {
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
         * Filters out summaries, ongoing/progress/call/promo/system alerts, and channels,
         * while ALLOWING real 1:1 DMs and Group chats for all supported apps (including Instagram & WhatsApp Groups).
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
            val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
            val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
            val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            val ticker = notification.tickerText?.toString()?.trim().orEmpty()

            if (rawTitle.isBlank() && rawText.isBlank() && bigText.isBlank()) return true

            // Block broadcast channels / newsletters (not personal or group chats)
            val groupKey = statusBarNotif.groupKey.orEmpty()
            val tag = statusBarNotif.tag.orEmpty()
            if (groupKey.contains("@newsletter", ignoreCase = true) ||
                tag.contains("@newsletter", ignoreCase = true)
            ) {
                return true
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

            // Extra check for silent/social Instagram alerts when no MessagingStyle/RemoteInput is attached
            if (messagingApp == MessagingApp.INSTAGRAM) {
                val hasReply = !notification.actions.isNullOrEmpty() &&
                    notification.actions.any { !it?.remoteInputs.isNullOrEmpty() }
                if (isInstagramNoiseNotification(rawTitle, rawText.ifBlank { bigText }, hasReply, notification.category)) {
                    return true
                }
            }

            return false
        }

        private fun isGenericAppTitle(title: String, messagingApp: MessagingApp): Boolean =
            title.equals(messagingApp.displayName, ignoreCase = true) ||
                title.equals("WhatsApp", ignoreCase = true) ||
                title.equals("WhatsApp Business", ignoreCase = true) ||
                title.equals("Instagram", ignoreCase = true) ||
                title.equals("Messenger", ignoreCase = true) ||
                title.equals("Facebook", ignoreCase = true) ||
                title.equals("Telegram", ignoreCase = true) ||
                title.equals("Messages", ignoreCase = true) ||
                title.equals("Gmail", ignoreCase = true)

        private fun isInstagramNoiseNotification(
            sender: String,
            text: String,
            hasDirectReply: Boolean,
            category: String?,
        ): Boolean {
            if (category == Notification.CATEGORY_SOCIAL && !hasDirectReply) {
                val lower = text.lowercase()
                if (INSTAGRAM_NON_DM_TOKENS.any { lower.contains(it) }) return true
            }
            val combined = "$sender $text".lowercase()
            if (INSTAGRAM_NON_DM_TOKENS.any { combined.contains(it) } && !hasDirectReply) {
                return true
            }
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
                    ExtractedContent("", "", "स्टीकर भेजा है", PersonalMediaKind.STICKER)
                }
                PURE_GIF_LABELS.matches(cleaned) || mime == "image/gif" -> {
                    ExtractedContent("", "", "GIF भेजा है", PersonalMediaKind.GIF)
                }
                PURE_PHOTO_LABELS.matches(cleaned) ||
                    (mime.startsWith("image/") && cleaned.isBlank()) -> {
                    ExtractedContent("", "", "📷 फोटो भेजी है", PersonalMediaKind.PHOTO)
                }
                cleaned.startsWith("📷") ||
                    (mime.startsWith("image/") && cleaned.isNotBlank()) -> {
                    val caption = cleaned.removePrefix("📷").trim()
                        .removePrefix("Photo").removePrefix("फ़ोटो").removePrefix("फोटो")
                        .trimStart(':', '-', ' ')
                    val display = if (caption.isNotBlank()) "📷 फोटो: $caption" else "📷 फोटो भेजी है"
                    ExtractedContent("", "", display, PersonalMediaKind.PHOTO)
                }
                PURE_VIDEO_LABELS.matches(cleaned) ||
                    (mime.startsWith("video/") && cleaned.isBlank()) -> {
                    ExtractedContent("", "", "🎥 वीडियो भेजा है", PersonalMediaKind.VIDEO)
                }
                cleaned.startsWith("🎥") || cleaned.startsWith("📹") ||
                    (mime.startsWith("video/") && cleaned.isNotBlank()) -> {
                    val caption = cleaned.removePrefix("🎥").removePrefix("📹").trim()
                        .removePrefix("Video").removePrefix("वीडियो")
                        .trimStart(':', '-', ' ')
                    val display = if (caption.isNotBlank()) "🎥 वीडियो: $caption" else "🎥 वीडियो भेजा है"
                    ExtractedContent("", "", display, PersonalMediaKind.VIDEO)
                }
                PURE_VOICE_LABELS.matches(cleaned) -> {
                    ExtractedContent("", "", "🎤 वॉइस मैसेज भेजा है", PersonalMediaKind.VOICE_NOTE)
                }
                cleaned.startsWith("🎤") || cleaned.startsWith("🎙️") -> {
                    ExtractedContent("", "", "🎤 वॉइस मैसेज भेजा है", PersonalMediaKind.VOICE_NOTE)
                }
                PURE_AUDIO_LABELS.matches(cleaned) || mime.startsWith("audio/") || cleaned.startsWith("🎵") -> {
                    ExtractedContent("", "", "🎵 ऑडियो भेजा है", PersonalMediaKind.AUDIO)
                }
                PURE_DOC_LABELS.matches(cleaned) ||
                    cleaned.startsWith("📄") ||
                    cleaned.startsWith("📎") ||
                    mime.startsWith("application/") -> {
                    ExtractedContent("", "", "📄 डॉक्यूमेंट भेजा है", PersonalMediaKind.DOCUMENT)
                }
                else -> ExtractedContent("", "", cleaned, PersonalMediaKind.TEXT)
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

        private fun isDuplicateWithinWindow(
            pkg: String,
            groupName: String,
            senderName: String,
            messageText: String,
            nowMs: Long,
        ): Boolean {
            val sig = "$pkg|${groupName.trim().lowercase()}|${senderName.trim().lowercase()}|${messageText.trim().lowercase()}"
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
