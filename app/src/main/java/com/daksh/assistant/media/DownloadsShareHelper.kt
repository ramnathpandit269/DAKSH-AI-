package com.daksh.assistant.media

import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.daksh.assistant.actions.ContactMatcher
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.actions.PendingTaskManager
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.ui.FloatingDakshService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Policy-safe helper (zero broad storage permissions) that locates the latest matching
 * PDF or image in [MediaStore.Downloads], copies its readable stream into app-private
 * `filesDir/shared_downloads/`, wraps it with [FileProvider], and launches Android
 * [Intent.ACTION_SEND] targeting WhatsApp while strictly honoring Confirm Before Send.
 */
object DownloadsShareHelper {

    private const val SHARED_DIR_NAME = "shared_downloads"
    private const val MAX_STAGE_FILE_BYTES = 25L * 1024L * 1024L
    private const val STALE_STAGE_MAX_AGE_MS = 30L * 60L * 1000L
    private const val WHATSAPP_PACKAGE = "com.whatsapp"
    private const val WHATSAPP_BUSINESS_PACKAGE = "com.whatsapp.w4b"

    enum class ShareFileKind {
        PDF,
        IMAGE,
        ANY,
    }

    data class ParsedDownloadShareRequest(
        val recipientHint: String,
        val fileKind: ShareFileKind,
        val filenameKeywords: List<String>,
    )

    data class ShareOutcome(
        val launched: Boolean,
        val replyHi: String,
        val autoSent: Boolean = false,
    )

    private data class CandidateDownload(
        val id: Long,
        val uri: Uri,
        val displayName: String,
        val mimeType: String,
        val dateModifiedSec: Long,
        val sizeBytes: Long,
        val keywordScore: Int,
    )

    private data class StagedDownload(
        val shareUri: Uri,
        val displayName: String,
        val mimeType: String,
    )

    private val SEND_VERBS_REGEX = Regex(
        """(?i)(?:^|[\s,।|])(send|share|forward|bhej|bhejo|bhejna|bhej\s*do|bhej\s*de|भेज|भेजो|भेज\s*दो|भेज\s*दे|भेजना|शेयर|फॉरवर्ड)(?:$|[\s,।?!|])""",
    )

    private val DOWNLOAD_CUE_REGEX = Regex(
        """(?i)(?:डाउनलोड|download(?:ed|s)?|अभी\s+वाल[ाी]|ताज़[ाी]|तुरंत\s+वाल[ाी]|latest|recent|last\s+(?:pdf|file|photo|image|document))""",
    )

    private val FILE_TYPE_CUE_REGEX = Regex(
        """(?i)(?:पीडीएफ|pdf|फ़ाइल|फाइल|file|दस्तावेज़|डॉक्यूमेंट|document|doc|फ़ोटो|फोटो|तस्वीर|इमेज|image|photo|picture|pic|स्क्रीनशॉट|screenshot|रिज्यूमे|resume|cv|बिल|bill|इनवॉइस|invoice|रसीद|receipt|टिकट|ticket|मार्कशीट|marksheet|सर्टिफिकेट|certificate)""",
    )

    private val PDF_CUE_REGEX = Regex(
        """(?i)(?:पीडीएफ|pdf|दस्तावेज़|डॉक्यूमेंट|document|doc|रिज्यूमे|resume|cv|बिल|bill|इनवॉइस|invoice|रसीद|receipt|टिकट|ticket|मार्कशीट|marksheet|सर्टिफिकेट|certificate)""",
    )

    private val IMAGE_CUE_REGEX = Regex(
        """(?i)(?:फ़ोटो|फोटो|तस्वीर|इमेज|image|photo|picture|pic|png|jpg|jpeg|webp|स्क्रीनशॉट|screenshot)""",
    )

    private val NON_WHATSAPP_CHANNEL_REGEX = Regex(
        """(?i)(?:gmail|जीमेल|email|ईमेल|mail|telegram|टेलीग्राम|instagram|इंस्टाग्राम|bluetooth|ब्लूटूथ)""",
    )

    private val WHATSAPP_MENTION_REGEX = Regex(
        """(?i)(?:whatsapp|व्हाट्सएप|व्हाट्सऐप|वाट्सएप|वाट्सऐप|वॉट्सएप|वॉट्सऐप|whatsup|watsap)""",
    )

    private val KEYWORD_STOP_WORDS = setOf(
        "whatsapp", "whatsup", "watsap", "par", "pe", "per", "mein", "me", "ko", "ki", "ka", "ke",
        "se", "download", "downloaded", "downloads", "latest", "recent", "last", "new", "file",
        "pdf", "image", "photo", "picture", "pic", "document", "doc", "send", "share", "forward",
        "kar", "karo", "kardo", "karna", "do", "de", "dena", "bhej", "bhejo", "bhejna", "please",
        "plz", "aur", "and", "to", "the", "a", "an", "mera", "meri", "mere", "abhi", "wala", "wali",
        "hua", "hui", "huya", "kiya", "kiye", "ki", "that", "this", "jo", "hai", "ho",
        "व्हाट्सएप", "व्हाट्सऐप", "वाट्सएप", "वाट्सऐप", "वॉट्सएप", "पर", "में", "को", "की", "का", "के",
        "से", "डाउनलोड", "किया", "किए", "हुआ", "हुई", "वाला", "वाली", "अभी", "लेटेस्ट", "ताज़ा",
        "पीडीएफ", "फ़ाइल", "फाइल", "दस्तावेज़", "डॉक्यूमेंट", "फ़ोटो", "फोटो", "तस्वीर", "इमेज",
        "भेज", "भेजो", "भेजना", "दो", "दे", "कर", "करो", "शेयर", "फॉरवर्ड", "जो", "है", "वो", "यह",
    )

    /**
     * Parses a command requesting to share a downloaded file / PDF / photo directly over WhatsApp.
     * Returns null for regular text messages, open-app queries, or non-WhatsApp shares.
     */
    fun parseShareRequest(rawInput: String): ParsedDownloadShareRequest? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val normalized = LocalCommandParser.normalizeHindiSttTypos(trimmed)
        val lower = normalized.lowercase()
        val latin = LocalCommandParser.transliterateDevanagariToLatin(lower)

        if (!SEND_VERBS_REGEX.containsMatchIn(lower) && !SEND_VERBS_REGEX.containsMatchIn(latin)) {
            return null
        }

        // Do not hijack shares explicitly targeting Gmail / Telegram / Instagram / Email.
        if (NON_WHATSAPP_CHANNEL_REGEX.containsMatchIn(lower) &&
            !WHATSAPP_MENTION_REGEX.containsMatchIn(lower)
        ) {
            return null
        }

        // Guard against text messages talking about a download ("राहुल को मैसेज करो कि फाइल डाउनलोड हो गई").
        val looksLikeTextStatementAboutDownload = Regex(
            """(?:मैसेज|message|likho|लिखो|बोलो|कहो)\s+(?:कि|that)\b""",
            RegexOption.IGNORE_CASE,
        ).containsMatchIn(lower)
        if (looksLikeTextStatementAboutDownload) return null

        val hasDownloadCue = DOWNLOAD_CUE_REGEX.containsMatchIn(lower) ||
            DOWNLOAD_CUE_REGEX.containsMatchIn(latin)
        val hasFileTypeCue = FILE_TYPE_CUE_REGEX.containsMatchIn(lower) ||
            FILE_TYPE_CUE_REGEX.containsMatchIn(latin)
        val hasWhatsAppMention = WHATSAPP_MENTION_REGEX.containsMatchIn(lower) ||
            WHATSAPP_MENTION_REGEX.containsMatchIn(latin)

        // Require clear downloaded-file intent:
        // either download cue + (file type OR WhatsApp), or explicit PDF + file/send when WhatsApp is named.
        val isDownloadedFileShare = when {
            hasDownloadCue && (hasFileTypeCue || hasWhatsAppMention) -> true
            hasWhatsAppMention && PDF_CUE_REGEX.containsMatchIn(lower) -> true
            else -> false
        }
        if (!isDownloadedFileShare) return null

        val fileKind = when {
            PDF_CUE_REGEX.containsMatchIn(lower) && !IMAGE_CUE_REGEX.containsMatchIn(lower) ->
                ShareFileKind.PDF
            IMAGE_CUE_REGEX.containsMatchIn(lower) && !PDF_CUE_REGEX.containsMatchIn(lower) ->
                ShareFileKind.IMAGE
            else -> ShareFileKind.ANY
        }

        val recipientHint = extractRecipientHint(normalized)
        val recipientTokens = recipientHint
            .lowercase()
            .split(Regex("[\\s,]+"))
            .filter { it.isNotBlank() }
            .toSet()

        val filenameKeywords = normalized
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s._-]"), " ")
            .split(Regex("\\s+"))
            .map { it.trim('.', '-', '_') }
            .filter { tok ->
                tok.length >= 3 &&
                    tok !in KEYWORD_STOP_WORDS &&
                    tok !in recipientTokens &&
                    !tok.all { it.isDigit() }
            }
            .distinct()

        return ParsedDownloadShareRequest(
            recipientHint = recipientHint,
            fileKind = fileKind,
            filenameKeywords = filenameKeywords,
        )
    }

    private fun extractRecipientHint(normalizedInput: String): String {
        PendingTaskManager.extractPhoneDigits(normalizedInput)?.let { digits ->
            if (digits.length >= 10) return digits
        }

        // Remove known download/file/app/verb boilerplate so candidate recipient stands out cleanly.
        var cleaned = normalizedInput
            .replace(WHATSAPP_MENTION_REGEX, " ")
            .replace(Regex("""(?i)\b(?:par|pe|per|mein|me|on|via|using|through|over)\b"""), " ")
            .replace(Regex("""(?:पर|में|पे)"""), " ")

        val hindiRecipientMatch = Regex(
            """([^\s,।?!]+(?:\s+[^\s,।?!]+){0,2})\s+को(?=\s|$|[।?!])""",
        ).findAll(cleaned)
            .map { it.groupValues[1].trim() }
            .lastOrNull { cand ->
                cand.isNotBlank() &&
                    !FILE_TYPE_CUE_REGEX.containsMatchIn(cand) &&
                    !DOWNLOAD_CUE_REGEX.containsMatchIn(cand) &&
                    !SEND_VERBS_REGEX.containsMatchIn(cand)
            }
        if (!hindiRecipientMatch.isNullOrBlank()) {
            return stripFillerFromRecipient(hindiRecipientMatch)
        }

        val englishToMatch = Regex(
            """(?i)\b(?:to|for)\s+([a-z\u0900-\u097F][a-z\u0900-\u097F0-9.\s]{0,30}?)(?=\s+(?:on|via|by|in|with|send|share|forward)\b|$)""",
        ).find(cleaned)?.groupValues?.getOrNull(1)?.trim()
        if (!englishToMatch.isNullOrBlank()) {
            val candidate = stripFillerFromRecipient(englishToMatch)
            if (candidate.isNotBlank() && !FILE_TYPE_CUE_REGEX.containsMatchIn(candidate)) {
                return candidate
            }
        }

        return ""
    }

    private fun stripFillerFromRecipient(raw: String): String {
        return raw
            .replace(Regex("""(?i)\b(?:mera|meri|mere|abhi|wala|wali|ye|yeh|woh|wo|please|plz)\b"""), " ")
            .replace(Regex("""(?:मेरा|मेरी|मेरे|अभी|वाला|वाली|यह|ये|वो|कृपया|प्लीज)"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Stages the latest matching downloaded file off the Main thread and launches WhatsApp
     * via [Intent.ACTION_SEND]. Strictly pauses on WhatsApp preview when Confirm Before Send is enabled.
     */
    suspend fun prepareAndShareOnWhatsApp(
        context: Context,
        request: ParsedDownloadShareRequest,
    ): ShareOutcome {
        val appCtx = context.applicationContext
        val title = UserPrefs.getUserTitle(appCtx)

        val targetWaPkg = resolveWhatsAppPackage(appCtx)
            ?: return ShareOutcome(
                launched = false,
                replyHi = "$title, इस फ़ोन में WhatsApp इंस्टॉल नहीं है।",
            )

        val staged = withContext(Dispatchers.IO) {
            findAndStageLatestDownload(appCtx, request)
        } ?: return ShareOutcome(
            launched = false,
            replyHi = buildNoReadableDownloadReply(title, request.fileKind),
        )

        val (resolvedDigits, displayRecipient) = withContext(Dispatchers.IO) {
            resolveRecipient(appCtx, request.recipientHint)
        }

        val waJid = resolvedDigits
            ?.takeIf { it.length >= 7 }
            ?.let { "$it@s.whatsapp.net" }

        val launched = withContext(Dispatchers.Main) {
            FloatingDakshService.temporarilyHideOverlay(2000L)
            launchWhatsAppSendIntent(
                context = appCtx,
                packageName = targetWaPkg,
                shareUri = staged.shareUri,
                mimeType = staged.mimeType,
                displayName = staged.displayName,
                waJid = waJid,
            )
        }

        if (!launched) {
            return ShareOutcome(
                launched = false,
                replyHi = "$title, WhatsApp पर फ़ाइल शेयर करने की स्क्रीन खुल नहीं सकी।",
            )
        }

        val fileShort = staged.displayName.take(42)
        val confirmBeforeSend = UserPrefs.isWhatsAppConfirmBeforeSend(appCtx)
        if (confirmBeforeSend || waJid == null) {
            val reply = when {
                waJid != null && displayRecipient.isNotBlank() ->
                    "$title, डाउनलोड फ़ाइल ($fileShort) WhatsApp पर $displayRecipient के लिए तैयार कर दी है। कृपया जांचकर Send बटन दबा दीजिए।"
                request.recipientHint.isNotBlank() && !ContactMatcher.hasReadContactsPermission(appCtx) ->
                    "$title, डाउनलोड फ़ाइल ($fileShort) WhatsApp में अटैच कर दी है। कॉन्टैक्ट चुनने के लिए सूची से नाम चुनकर Send दबा दीजिए।"
                else ->
                    "$title, डाउनलोड फ़ाइल ($fileShort) WhatsApp में अटैच कर दी है। कृपया कॉन्टैक्ट चुनकर Send बटन दबा दीजिए।"
            }
            return ShareOutcome(
                launched = true,
                replyHi = reply,
                autoSent = false,
            )
        }

        // Only when Confirm Before Send is explicitly turned OFF and jid is resolved, wait briefly
        // and attempt safe Accessibility Send click (respecting sensitive-screen guard).
        val service = DakshAccessibilityService.instance
        if (service == null) {
            return ShareOutcome(
                launched = true,
                replyHi = "$title, डाउनलोड फ़ाइल ($fileShort) WhatsApp पर तैयार कर दी है। कृपया Send बटन दबा दीजिए।",
                autoSent = false,
            )
        }

        delay(1150L)
        var sentClicked = false
        for (attempt in 1..5) {
            val liveSvc = DakshAccessibilityService.instance ?: break
            if (!liveSvc.isWhatsAppOpen()) {
                delay(250L)
                continue
            }
            if (liveSvc.clickWhatsAppSendButton() || liveSvc.tapWhatsAppSendViaGesture()) {
                sentClicked = true
                break
            }
            delay(280L)
        }

        val reply = if (sentClicked) {
            "$title, डाउनलोड फ़ाइल ($fileShort) $displayRecipient को WhatsApp पर भेज दी।"
        } else {
            "$title, डाउनलोड फ़ाइल ($fileShort) WhatsApp पर तैयार है, कृपया Send बटन दबा दीजिए।"
        }
        return ShareOutcome(
            launched = true,
            replyHi = reply,
            autoSent = sentClicked,
        )
    }

    private fun resolveWhatsAppPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in listOf(WHATSAPP_PACKAGE, WHATSAPP_BUSINESS_PACKAGE)) {
            val available = try {
                pm.getLaunchIntentForPackage(pkg) != null
            } catch (_: Exception) {
                false
            }
            if (available) return pkg
        }
        return null
    }

    private fun resolveRecipient(context: Context, recipientHint: String): Pair<String?, String> {
        val hint = recipientHint.trim()
        if (hint.isEmpty()) return null to ""

        PendingTaskManager.extractPhoneDigits(hint)?.let { digits ->
            if (digits.length >= 10) {
                return digits to digits.takeLast(10)
            }
        }

        if (!ContactMatcher.hasReadContactsPermission(context)) {
            return null to hint
        }

        val match = ContactMatcher.findBestMatch(context, hint, forceRefreshIfMiss = true)
            ?: return null to hint

        val digitsOnly = match.number.filter { it.isDigit() }
        val normalized = when {
            digitsOnly.length == 10 -> "91$digitsOnly"
            digitsOnly.length == 11 && digitsOnly.startsWith("0") -> "91${digitsOnly.drop(1)}"
            else -> digitsOnly
        }
        return if (normalized.length >= 7) {
            normalized to match.displayName
        } else {
            null to match.displayName
        }
    }

    private fun findAndStageLatestDownload(
        context: Context,
        request: ParsedDownloadShareRequest,
    ): StagedDownload? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return null
        }

        val candidates = queryDownloadCandidates(context, request)
        if (candidates.isEmpty()) return null

        val sharedDir = File(context.filesDir, SHARED_DIR_NAME).apply { mkdirs() }
        pruneOldStagedFiles(sharedDir)

        val authority = "${context.packageName}.fileprovider"

        // Try keyword-ranked candidates first, then fall back cleanly to newest readable download.
        for (candidate in candidates) {
            val safeName = sanitizeFilename(candidate.displayName, candidate.mimeType)
            val destFile = File(sharedDir, "${System.currentTimeMillis()}_$safeName")
            val copiedOk = try {
                context.contentResolver.openInputStream(candidate.uri)?.use { input ->
                    destFile.outputStream().use { output ->
                        val total = input.copyTo(output, bufferSize = 16 * 1024)
                        total > 0L && total <= MAX_STAGE_FILE_BYTES
                    }
                } ?: false
            } catch (_: SecurityException) {
                false
            } catch (_: Exception) {
                false
            }

            if (!copiedOk || !destFile.exists() || destFile.length() <= 0L) {
                destFile.delete()
                continue
            }

            val shareUri = try {
                FileProvider.getUriForFile(context, authority, destFile)
            } catch (_: Exception) {
                destFile.delete()
                continue
            }

            val effectiveMime = normalizeMimeType(candidate.mimeType, candidate.displayName)
            return StagedDownload(
                shareUri = shareUri,
                displayName = candidate.displayName.ifBlank { safeName },
                mimeType = effectiveMime,
            )
        }
        return null
    }

    private fun queryDownloadCandidates(
        context: Context,
        request: ParsedDownloadShareRequest,
    ): List<CandidateDownload> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()

        val projection = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.MIME_TYPE,
            MediaStore.Downloads.DATE_MODIFIED,
            MediaStore.Downloads.SIZE,
        )
        val sortOrder = "${MediaStore.Downloads.DATE_MODIFIED} DESC"

        val allMatches = mutableListOf<CandidateDownload>()
        try {
            context.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Downloads.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(MediaStore.Downloads.MIME_TYPE)
                val dateCol = cursor.getColumnIndex(MediaStore.Downloads.DATE_MODIFIED)
                val sizeCol = cursor.getColumnIndex(MediaStore.Downloads.SIZE)

                var scanned = 0
                while (cursor.moveToNext() && scanned < 60) {
                    scanned++
                    val id = cursor.getLong(idCol)
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                    val rawMime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
                    val dateSec = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                    val sizeBytes = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L

                    if (sizeBytes > MAX_STAGE_FILE_BYTES) continue
                    val mime = normalizeMimeType(rawMime, displayName)
                    if (!matchesKind(request.fileKind, mime, displayName)) continue

                    val lowerName = displayName.lowercase()
                    val score = request.filenameKeywords.count { kw -> lowerName.contains(kw) }
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        id,
                    )
                    allMatches.add(
                        CandidateDownload(
                            id = id,
                            uri = contentUri,
                            displayName = displayName,
                            mimeType = mime,
                            dateModifiedSec = dateSec,
                            sizeBytes = sizeBytes,
                            keywordScore = score,
                        ),
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }

        // Prioritize keyword matches while keeping newest-first order inside each tier.
        return allMatches.sortedWith(
            compareByDescending<CandidateDownload> { it.keywordScore }
                .thenByDescending { it.dateModifiedSec },
        )
    }

    private fun matchesKind(kind: ShareFileKind, mime: String, displayName: String): Boolean {
        val lowerMime = mime.lowercase()
        val lowerName = displayName.lowercase()
        val isPdf = lowerMime == "application/pdf" || lowerName.endsWith(".pdf")
        val isImage = lowerMime.startsWith("image/") ||
            lowerName.endsWith(".jpg") ||
            lowerName.endsWith(".jpeg") ||
            lowerName.endsWith(".png") ||
            lowerName.endsWith(".webp")
        return when (kind) {
            ShareFileKind.PDF -> isPdf
            ShareFileKind.IMAGE -> isImage
            ShareFileKind.ANY -> isPdf || isImage || lowerMime.startsWith("application/") || lowerMime.startsWith("text/")
        }
    }

    private fun normalizeMimeType(rawMime: String, displayName: String): String {
        val clean = rawMime.trim().lowercase()
        if (clean.isNotEmpty() && clean != "application/octet-stream") return clean
        val lowerName = displayName.lowercase()
        return when {
            lowerName.endsWith(".pdf") -> "application/pdf"
            lowerName.endsWith(".png") -> "image/png"
            lowerName.endsWith(".webp") -> "image/webp"
            lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") -> "image/jpeg"
            lowerName.endsWith(".txt") -> "text/plain"
            else -> "*/*"
        }
    }

    private fun sanitizeFilename(displayName: String, mimeType: String): String {
        val trimmed = displayName.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")
        if (trimmed.isNotBlank() && trimmed.contains('.')) {
            return trimmed.take(80)
        }
        val ext = when {
            mimeType.contains("pdf", ignoreCase = true) -> ".pdf"
            mimeType.contains("png", ignoreCase = true) -> ".png"
            mimeType.contains("webp", ignoreCase = true) -> ".webp"
            mimeType.startsWith("image/", ignoreCase = true) -> ".jpg"
            else -> ".bin"
        }
        val base = trimmed.ifBlank { "daksh_download" }.take(64)
        return "$base$ext"
    }

    private fun pruneOldStagedFiles(dir: File) {
        val cutoff = System.currentTimeMillis() - STALE_STAGE_MAX_AGE_MS
        dir.listFiles()?.forEach { file ->
            if (file.isFile && file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    private fun launchWhatsAppSendIntent(
        context: Context,
        packageName: String,
        shareUri: Uri,
        mimeType: String,
        displayName: String,
        waJid: String?,
    ): Boolean {
        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            setPackage(packageName)
            putExtra(Intent.EXTRA_STREAM, shareUri)
            clipData = ClipData.newRawUri(displayName.ifBlank { "file" }, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!waJid.isNullOrBlank()) {
                putExtra("jid", waJid)
            }
        }
        runCatching {
            context.grantUriPermission(packageName, shareUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        if (tryStart(context, baseIntent)) return true

        // Fallback without jid (opens WhatsApp contact picker cleanly if jid was rejected)
        if (!waJid.isNullOrBlank()) {
            val pickerIntent = Intent(baseIntent).apply { removeExtra("jid") }
            if (tryStart(context, pickerIntent)) return true
        }
        return false
    }

    private fun tryStart(context: Context, intent: Intent): Boolean =
        try {
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }

    private fun buildNoReadableDownloadReply(title: String, kind: ShareFileKind): String {
        val label = when (kind) {
            ShareFileKind.PDF -> "PDF फ़ाइल"
            ShareFileKind.IMAGE -> "इमेज/फ़ोटो"
            ShareFileKind.ANY -> "डाउनलोड फ़ाइल (PDF/फ़ोटो)"
        }
        return "$title, Downloads फ़ोल्डर में कोई पढ़ने योग्य $label नहीं मिली। अगर फ़ाइल किसी दूसरे ऐप से डाउनलोड हुई है, तो कृपया Android सुरक्षा के कारण सीधे उस ऐप या WhatsApp से शेयर कर लीजिए।"
    }
}
