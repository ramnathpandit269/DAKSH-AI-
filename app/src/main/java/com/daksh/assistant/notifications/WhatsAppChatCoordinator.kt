package com.daksh.assistant.notifications

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.daksh.assistant.actions.ContactMatcher
import com.daksh.assistant.brain.GeminiBrainClient
import com.daksh.assistant.data.SecurePrefsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

data class ActiveWhatsAppChatState(
    val notifKey: String,
    val packageName: String,
    val senderName: String,
    val lastIncomingText: String,
    val hasDirectReply: Boolean,
    val timestamp: Long,
    val draftReplyText: String = "",
    val isDrafting: Boolean = false,
    val statusNote: String = "",
    val autoChatEnabled: Boolean = false,
)

/**
 * Coordinates background WhatsApp Smart Chat directly on top of NotificationRadarService
 * (zero duplicate NotificationListenerService registration):
 * - Captures incoming 1:1 WhatsApp message + RemoteInput availability
 * - Supports silent background reply via RemoteInput without opening WhatsApp
 * - Falls back to opening the contact in WhatsApp if no unread notification exists
 * - Powers the "पूछकर रिप्लाई करो" & "समझकर रिप्लाई करो (AI Reply)" quick actions
 * - Enforces explicit per-contact Auto-Chat Mode (OFF by default)
 */
object WhatsAppChatCoordinator {

    private val _activeChat = MutableStateFlow<ActiveWhatsAppChatState?>(null)
    val activeChat: StateFlow<ActiveWhatsAppChatState?> = _activeChat.asStateFlow()

    fun onIncomingWhatsAppMessage(context: Context, record: PersonalMessageRecord) {
        if (record.packageName != NotificationRadarStore.PKG_WHATSAPP &&
            record.packageName != NotificationRadarStore.PKG_WHATSAPP_BUSINESS
        ) {
            return
        }
        val autoChat = NotificationPrefs.isAutoChatEnabledForContact(context, record.senderName)
        _activeChat.value = ActiveWhatsAppChatState(
            notifKey = record.notifKey,
            packageName = record.packageName,
            senderName = record.senderName,
            lastIncomingText = record.messageText,
            hasDirectReply = record.hasDirectReply,
            timestamp = record.timestamp,
            autoChatEnabled = autoChat,
        )
    }

    private val WA_CHAT_MODE_PATTERNS = listOf(
        Regex("""^(.+?)\s+(?:से|se|के\s+साथ|ke\s+saath|ke\s+sath)\s+(?:व्हाट्सएप|व्हाट्सऐप|whatsapp|wa)\s+(?:पर|pe|par|mein|me|में)\s+(?:बात|चैट|chat|baat|message|मैसेज)\s*(?:करो|करना|शुरू\s*करो|karo|shuru\s*karo|start\s*karo)?$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:व्हाट्सएप|व्हाट्सऐप|whatsapp|wa)\s+(?:पर|pe|par|mein|me|में)\s+(.+?)\s+(?:से|se|के\s+साथ|ke\s+saath|ke\s+sath)\s+(?:बात|चैट|chat|baat)\s*(?:करो|करना|शुरू\s*करो|karo|shuru\s*karo|start\s*karo)?$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:chat|talk|smart\s+chat)\s+(?:with\s+)?(.+?)\s+(?:on|via)\s+(?:whatsapp|wa)$""", RegexOption.IGNORE_CASE),
    )

    fun parseWhatsAppChatModeContact(rawInput: String): String? {
        val cleaned = rawInput.trim()
            .replace(Regex("""[।.!?]+$"""), "")
            .trim()
        if (cleaned.length < 4) return null
        for (pattern in WA_CHAT_MODE_PATTERNS) {
            val m = pattern.find(cleaned) ?: continue
            val candidate = m.groupValues.getOrNull(1)
                ?.trim()
                ?.replace(Regex("""^(?:जरा|प्लीज़|please|dakhs|daksh|दक्ष)\s+""", RegexOption.IGNORE_CASE), "")
                ?.trim()
                .orEmpty()
            if (candidate.isNotBlank() && candidate.length <= 40) {
                return candidate
            }
        }
        return null
    }

    fun startChatModeWithContact(context: Context, rawContactName: String): String {
        val cleaned = rawContactName.trim()
        if (cleaned.isEmpty()) return "चैट शुरू करने के लिए कॉन्टैक्ट का नाम बताएं।"
        val resolved = ContactMatcher.findBestMatch(context, cleaned)?.displayName ?: cleaned
        val autoChat = NotificationPrefs.isAutoChatEnabledForContact(context, resolved)
        val hasReply = NotificationRadarService.hasActiveReplyForSender(
            NotificationRadarStore.PKG_WHATSAPP,
            resolved,
        )
        _activeChat.value = ActiveWhatsAppChatState(
            notifKey = "",
            packageName = NotificationRadarStore.PKG_WHATSAPP,
            senderName = resolved,
            lastIncomingText = _activeChat.value?.takeIf {
                it.senderName.equals(resolved, ignoreCase = true)
            }?.lastIncomingText.orEmpty(),
            hasDirectReply = hasReply,
            timestamp = System.currentTimeMillis(),
            autoChatEnabled = autoChat,
            statusNote = if (hasReply) "बैकग्राउंड रिप्लाई तैयार है" else "WhatsApp चैट खोलने के लिए तैयार",
        )
        return if (hasReply) {
            "$resolved का अनरीड WhatsApp मैसेज तैयार है। नीचे से 'पूछकर रिप्लाई करो' या 'AI Reply' चुनें।"
        } else {
            "$resolved का कोई अनरीड नोटिफिकेशन नहीं मिला — WhatsApp चैट खोल रहा हूँ।"
        }
    }

    fun updateDraftText(newText: String) {
        _activeChat.update { current ->
            current?.copy(draftReplyText = newText, statusNote = "")
        }
    }

    fun clearDraft() {
        _activeChat.update { current ->
            current?.copy(draftReplyText = "", isDrafting = false, statusNote = "")
        }
    }

    fun dismiss() {
        _activeChat.value = null
    }

    fun toggleAutoChatForActive(context: Context, enabled: Boolean) {
        val current = _activeChat.value ?: return
        NotificationPrefs.setAutoChatForContact(context, current.senderName, enabled)
        _activeChat.update {
            it?.copy(
                autoChatEnabled = enabled,
                statusNote = if (enabled) {
                    "${it.senderName} के लिए Auto-Chat चालू है"
                } else {
                    "${it.senderName} के लिए Auto-Chat बंद है"
                },
            )
        }
    }

    suspend fun draftSmartAiReply(context: Context): String? = withContext(Dispatchers.IO) {
        val state = _activeChat.value ?: return@withContext null
        _activeChat.update { it?.copy(isDrafting = true, statusNote = "AI ड्राफ्ट बना रहा है...") }
        val prefs = SecurePrefsManager(context.applicationContext)
        val brain = GeminiBrainClient(prefs)
        if (!brain.hasApiKey()) {
            _activeChat.update {
                it?.copy(isDrafting = false, statusNote = "AI ड्राफ्ट के लिए Settings में Gemini API key जोड़ें")
            }
            return@withContext null
        }
        val prompt = buildString {
            appendLine("You are drafting a short, polite, natural WhatsApp reply in Hindi/Hinglish (1 sentence, friendly tone, no quotes, no markdown).")
            appendLine("Sender name: ${state.senderName}")
            if (state.lastIncomingText.isNotBlank()) {
                appendLine("Incoming message: ${state.lastIncomingText}")
            } else {
                appendLine("Incoming message: (user started chat mode proactively)")
            }
            append("Write ONLY the reply message ready to send:")
        }
        var rawReply: String? = null
        brain.askRawJson(
            systemInstructionText = "Reply with ONLY a single plain short WhatsApp reply message in friendly Hindi/Hinglish. No JSON, no quotes, no extra commentary.",
            userText = prompt,
            escalationLevel = 0,
            strictHighQuota = false,
            jpegBytes = null,
            onModelUsed = {},
            onStatus = {},
            onResult = { rawReply = it },
        )
        val sanitized = rawReply?.trim()
            ?.removeSurrounding("\"")
            ?.removeSurrounding("'")
            ?.let { NotificationReplyHelper.sanitizeAiDraftForSensitiveContent(state.lastIncomingText, it) }
            .orEmpty()
        if (sanitized.isBlank()) {
            _activeChat.update { it?.copy(isDrafting = false, statusNote = "ड्राफ्ट नहीं बन पाया, कृपया खुद लिखें") }
            return@withContext null
        }
        _activeChat.update {
            it?.copy(
                isDrafting = false,
                draftReplyText = sanitized,
                statusNote = "ड्राफ्ट तैयार है — Send दबाएं या एडिट करें",
            )
        }
        sanitized
    }

    /**
     * Attempts silent background RemoteInput reply first (without opening WhatsApp).
     * If no active notification RemoteInput handle exists, opens the contact in WhatsApp.
     */
    fun sendReplyOrFallbackToWhatsApp(
        context: Context,
        replyText: String,
    ): String {
        val state = _activeChat.value ?: return "कोई सक्रिय WhatsApp चैट नहीं है।"
        val cleaned = replyText.trim()
        if (cleaned.isEmpty()) return "रिप्लाई टेक्स्ट खाली है।"

        val sentSilent = NotificationRadarService.sendAutoReply(
            notifKey = state.notifKey.ifBlank { null },
            packageName = state.packageName,
            senderName = state.senderName,
            replyText = cleaned,
        )
        if (sentSilent) {
            NotificationPrefs.recordAutoReplySent(context, state.packageName, state.senderName)
            _activeChat.update {
                it?.copy(
                    draftReplyText = "",
                    statusNote = "${state.senderName} को बैकग्राउंड में भेज दिया गया!",
                )
            }
            return "${state.senderName} को WhatsApp पर बैकग्राउंड रिप्लाई भेज दिया।"
        }

        // Fallback: open WhatsApp chat via phone number if matched
        val matched = ContactMatcher.findBestMatch(context, state.senderName)
        val digits = matched?.number?.filter { it.isDigit() }.orEmpty()
        val withCountry = when {
            digits.length == 10 -> "91$digits"
            digits.length >= 11 -> digits
            else -> ""
        }
        val opened = if (withCountry.isNotEmpty()) {
            val uri = Uri.parse("https://api.whatsapp.com/send?phone=$withCountry&text=${Uri.encode(cleaned)}")
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, uri).apply {
                        setPackage(state.packageName)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
                true
            }.getOrDefault(false)
        } else {
            runCatching {
                context.packageManager.getLaunchIntentForPackage(state.packageName)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(it)
                    true
                } ?: false
            }.getOrDefault(false)
        }
        return if (opened) {
            _activeChat.update { it?.copy(draftReplyText = "", statusNote = "WhatsApp में चैट खोल दी गई") }
            "अनरीड नोटिफिकेशन नहीं था, इसलिए ${state.senderName} की WhatsApp चैट खोल दी है।"
        } else {
            "WhatsApp नहीं खुल सका।"
        }
    }
}
