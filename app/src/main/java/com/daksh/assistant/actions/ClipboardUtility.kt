package com.daksh.assistant.actions

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.media.ReferencePhotoManager
import com.daksh.assistant.memory.TaskMemoryStore
import com.daksh.assistant.notifications.NotificationRadarStore

/**
 * Power-user utility commands for:
 *  - Safe clipboard read (never leaks OTP/PIN/passwords aloud)
 *  - Copy explicit text or last Daksh reply to clipboard (verified via primaryClip readback)
 *  - Share saved reference face photo + optional prompt to Gemini/ChatGPT/Share Sheet
 */
object ClipboardUtility {

    sealed interface PowerUserCommand {
        data object ReadClipboard : PowerUserCommand
        data object CopyLastReply : PowerUserCommand
        data class CopyExplicitText(val text: String) : PowerUserCommand
        data class ShareReferenceFace(
            val targetPackage: String?,
            val targetAppName: String,
        ) : PowerUserCommand
    }

    private val READ_CLIPBOARD_REGEX = Regex(
        "(क्लिपबोर्ड\\s*(?:पढ़ो|सुनाओ|बताओ|दिखाओ|में\\s*क्या)|क्या\\s*कॉपी\\s*(?:किया|है)|copied\\s*text|read\\s+(?:my\\s+)?clipboard|what(?:'s|s|\\s+is)\\s+on\\s+(?:my\\s+)?clipboard)",
        RegexOption.IGNORE_CASE,
    )

    private val COPY_LAST_REPLY_REGEX = Regex(
        "(?:आखिरी|अंतिम|लास्ट|पिछला|यह|ये|ये\\s*वाला|ईस)?\\s*(?:जवाब|उत्तर|रिप्लाई|प्रॉम्प्ट|कोड|reply|answer|prompt|code)\\s*(?:को\\s*)?(?:क्लिपबोर्ड\\s*पर\\s*)?(?:कॉपी|copy)\\s*(?:करो|कर\\s*दो|करना)?|(?:copy|कॉपी\\s*करो)\\s+(?:last|आखिरी|अंतिम)\\s+(?:reply|answer|जवाब|उत्तर)",
        RegexOption.IGNORE_CASE,
    )

    private val COPY_EXPLICIT_REGEX = Regex(
        "^(?:हे\\s*दक्ष\\s*,?\\s*|दक्ष\\s*,?\\s*)?(?:क्लिपबोर्ड\\s*(?:पर|में)\\s*)?(?:इसे\\s+|यह\\s+)?(?:कॉपी\\s*करो|कॉपी\\s*कर\\s*दो|copy\\s+this|copy\\s+to\\s+clipboard)\\s*(?::|-|कि)?\\s*(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val SHARE_FACE_PHOTO_REGEX = Regex(
        "(?:रेफरेंस\\s*फोटो|सेव\\s*फोटो|फेस\\s*फोटो|reference\\s*(?:face\\s*)?photo|face\\s*photo).*(?:शेयर|भेजो|ओपन|खोलो|share|send|gemini|chatgpt|जेमिनी|चैटजीपीटी)|(?:gemini|chatgpt|जेमिनी|चैटजीपीटी)\\s*(?:में|पर)\\s*(?:मेरा\\s*)?(?:रेफरेंस\\s*|फेस\\s*)?फोटो\\s*(?:शेयर\\s*करो|भेजो)",
        RegexOption.IGNORE_CASE,
    )

    fun classifyCommand(rawInput: String): PowerUserCommand? {
        val clean = rawInput.trim()
        if (clean.isEmpty()) return null

        if (SHARE_FACE_PHOTO_REGEX.containsMatchIn(clean)) {
            val lower = clean.lowercase()
            return when {
                lower.contains("chatgpt") || lower.contains("चैटजीपीटी") ->
                    PowerUserCommand.ShareReferenceFace(ReferencePhotoManager.PKG_CHATGPT, "ChatGPT")
                else ->
                    PowerUserCommand.ShareReferenceFace(ReferencePhotoManager.PKG_GEMINI, "Gemini")
            }
        }

        if (READ_CLIPBOARD_REGEX.containsMatchIn(clean)) {
            return PowerUserCommand.ReadClipboard
        }

        if (COPY_LAST_REPLY_REGEX.containsMatchIn(clean)) {
            return PowerUserCommand.CopyLastReply
        }

        COPY_EXPLICIT_REGEX.matchEntire(clean)?.let { match ->
            val payload = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (payload.isNotEmpty()) {
                return PowerUserCommand.CopyExplicitText(payload)
            }
        }

        return null
    }

    fun readClipboard(context: Context, userTitle: String): String {
        val title = userTitle.trim().ifBlank { "दोस्त" }
        val cm = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return "$title, इस डिवाइस पर क्लिपबोर्ड उपलब्ध नहीं है।"

        val clipText = runCatching {
            val clip = cm.primaryClip ?: return "$title, अभी क्लिपबोर्ड खाली है।"
            if (clip.itemCount <= 0) return "$title, अभी क्लिपबोर्ड खाली है।"
            clip.getItemAt(0).coerceToText(context.applicationContext)?.toString()?.trim().orEmpty()
        }.getOrDefault("")

        if (clipText.isBlank()) {
            return "$title, अभी क्लिपबोर्ड खाली है।"
        }
        val unsafeKind = DakshAccessibilityService.isUnsafeUserGoal(clipText)
        if (unsafeKind != null || NotificationRadarStore.isSensitiveMessage(clipText)) {
            return "$title, क्लिपबोर्ड में OTP, PIN या पासवर्ड जैसा संवेदनशील डेटा है — सुरक्षा के लिए पढ़कर नहीं सुना रहा हूँ।"
        }
        val preview = if (clipText.length > 220) clipText.take(220).trimEnd() + "…" else clipText
        return "$title, क्लिपबोर्ड में यह कॉपी है: \"$preview\""
    }

    fun copyToClipboardVerified(
        context: Context,
        label: String,
        textToCopy: String,
        userTitle: String,
        isLastReply: Boolean = false,
    ): String {
        val title = userTitle.trim().ifBlank { "दोस्त" }
        val cleaned = textToCopy.trim()
        if (cleaned.isEmpty()) {
            return if (isLastReply) {
                "$title, कॉपी करने के लिए कोई पिछला जवाब नहीं मिला।"
            } else {
                "$title, कॉपी करने के लिए टेक्स्ट साफ़ नहीं मिला।"
            }
        }

        val cm = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return "$title, क्लिपबोर्ड सेवा उपलब्ध नहीं है।"

        val verified = runCatching {
            cm.setPrimaryClip(ClipData.newPlainText(label, cleaned))
            val readBack = cm.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(context.applicationContext)?.toString()?.trim()
            readBack == cleaned
        }.getOrDefault(false)

        return if (verified) {
            if (isLastReply) {
                "जी $title, आखिरी जवाब क्लिपबोर्ड पर कॉपी कर दिया है।"
            } else {
                "जी $title, टेक्स्ट क्लिपबोर्ड पर कॉपी कर दिया है।"
            }
        } else {
            "$title, क्लिपबोर्ड पर कॉपी सत्यापित नहीं हो सका।"
        }
    }

    fun fetchLastAssistantReplyIo(context: Context): String {
        val store = TaskMemoryStore(context.applicationContext)
        return try {
            store.getRecentChats(limit = 20)
                .firstOrNull { it.role == TaskMemoryStore.ROLE_ASSISTANT && it.text.isNotBlank() }
                ?.text
                ?.trim()
                .orEmpty()
        } finally {
            store.close()
        }
    }

    fun shareSavedReferenceFace(
        context: Context,
        command: PowerUserCommand.ShareReferenceFace,
        lastReplyText: String,
        userTitle: String,
    ): String {
        val appCtx = context.applicationContext
        val title = userTitle.trim().ifBlank { "दोस्त" }
        val saved = ReferencePhotoManager.getSavedPhotos(appCtx)
        if (saved.isEmpty()) {
            return "$title, अभी कोई रेफरेंस फोटो सेव नहीं है। Settings या Chat में पहले अपना फेस फोटो जोड़ें।"
        }
        val pkg = command.targetPackage ?: ReferencePhotoManager.PKG_GEMINI
        ReferencePhotoManager.sharePromptAndOptionalFace(
            context = appCtx,
            targetPackage = pkg,
            targetAppName = command.targetAppName,
            promptText = lastReplyText,
            includeSavedPhoto = true,
        )
        return "जी $title, सेव किया गया रेफरेंस फोटो ${command.targetAppName} के लिए शेयर शीट/ऐप में भेजा है।"
    }
}
