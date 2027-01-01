package com.daksh.assistant.brain

import android.util.Base64
import com.daksh.assistant.actions.LocalCommandParser
import com.daksh.assistant.actions.PendingTaskState
import com.daksh.assistant.agent.ActiveSessionContext
import com.daksh.assistant.agent.ThinkingStatusStore
import com.daksh.assistant.data.ApiKeyEntry
import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.ConnectionLogStore
import com.daksh.assistant.data.GeminiModels
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.SecurePrefsManager
import com.daksh.assistant.data.SharedHttpClient
import com.daksh.assistant.data.UserPrefs
import com.daksh.assistant.memory.AutoMemoryManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class DakshAction(
    val replyHi: String,
    val action: String,
    val target: String,
    val needsConfirm: Boolean,
)

data class OnlineCommandDecision(
    val intent: String,
    val contact: String,
    val phone: String,
    val message: String,
    val query: String,
    val autoplay: Boolean,
    val app: String,
    val say: String,
    val actionType: String = "",
    val fullReply: String = "",
)

data class AutonomousToolPlan(
    val toolType: String, // "installed_app" | "free_website"
    val targetAppOrSite: String,
    val searchOrUrl: String,
    val reasonHi: String,
    val firstStepHint: String,
)

class GeminiBrainClient(
    private val prefsManager: SecurePrefsManager,
    private val client: OkHttpClient = SharedHttpClient.apiClient,
) {

    @Volatile
    var lastErrorSummary: String? = null
        private set

    @Volatile
    var lastErrorHttpCode: Int? = null
        private set

    @Volatile
    var lastErrorModel: String? = null
        private set

    @Volatile
    var lastErrorSpokenHi: String? = null
        private set

    private fun clearLastError() {
        lastErrorSummary = null
        lastErrorHttpCode = null
        lastErrorModel = null
        lastErrorSpokenHi = null
    }

    private fun recordError(
        contextLabel: String,
        model: String,
        httpCode: Int?,
        detail: String,
        latencyMs: Long = 0L,
    ) {
        val cleanDetail = detail.replace(Regex("\\s+"), " ").trim().take(240).ifBlank { "Unknown error" }
        val codePart = httpCode?.let { "HTTP $it" } ?: "ERR"
        val latencyPart = if (latencyMs > 0L) " (${latencyMs}ms)" else ""
        val summary = "$model • $codePart$latencyPart: $cleanDetail"
        lastErrorSummary = summary
        lastErrorHttpCode = httpCode
        lastErrorModel = model
        lastErrorSpokenHi = buildSpokenErrorHi(httpCode, switchingModel = false)
        ConnectionLogStore.append("$contextLabel FAIL [$summary]")
    }

    fun hasApiKey(): Boolean =
        ApiKeyManager.hasAnyEnabledKey(ApiProvider.GEMINI) || prefsManager.getApiKey().trim().isNotEmpty()

    private fun resolveGeminiKeyPool(): List<ApiKeyEntry> {
        // Include ALL enabled keys (active/ready first, then cooling) so a 429 on one model never skips other models
        val managed = ApiKeyManager.getOrderedWorkingKeys(ApiProvider.GEMINI)
        val allEnabled = ApiKeyManager.getAllKeys().filter {
            it.provider == ApiProvider.GEMINI && it.isEnabled && it.keyValue.isNotBlank()
        }
        val combined = LinkedHashMap<String, ApiKeyEntry>()
        managed.forEach { combined[it.id] = it }
        allEnabled.forEach { if (it.id !in combined) combined[it.id] = it }
        if (combined.isNotEmpty()) return combined.values.toList()

        val legacy = prefsManager.getApiKey().trim()
        return if (legacy.isNotEmpty()) {
            listOf(
                ApiKeyEntry(
                    id = "legacy_single_key",
                    provider = ApiProvider.GEMINI,
                    label = "Primary Gemini",
                    keyValue = legacy,
                ),
            )
        } else {
            emptyList()
        }
    }

    /**
     * High-accuracy Hinglish/Bhojpuri/English voice transcription using Gemini inline audio.
     * Deletes the temporary audio file in finally so cache stays clean.
     */
    suspend fun transcribeAudioWithGemini(audioFile: File): String? = withContext(Dispatchers.IO) {
        try {
            if (!audioFile.exists() || audioFile.length() < 512L) return@withContext null
            val keyPool = resolveGeminiKeyPool()
            if (keyPool.isEmpty()) return@withContext null
            val audioBytes = audioFile.readBytes()
            val base64Audio = Base64.encodeToString(audioBytes, Base64.NO_WRAP)

            val promptText =
                "Transcribe this short voice clip accurately in mixed Hindi, Bhojpuri, or English. " +
                    "Pay close attention to product words (e.g. 't-shirt' vs 'formal shirt'), sizes (e.g. 'M size' vs 'S size' vs 'XL'), " +
                    "names, songs, and commands. Output ONLY the exact spoken transcript with no explanation or quotes."

            val payload = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray()
                                .put(JSONObject().put("text", promptText))
                                .put(
                                    JSONObject().put(
                                        "inline_data",
                                        JSONObject()
                                            .put("mime_type", "audio/mp4")
                                            .put("data", base64Audio),
                                    ),
                                ),
                        ),
                    ),
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.0)
                        .put("maxOutputTokens", 128),
                )
            }
            val bodyBytes = payload.toString().toRequestBody(JSON_MEDIA_TYPE)
            val models = SmartModelRouter.FALLBACK_CHAIN_429_503
            for (model in models) {
                for (entry in keyPool) {
                    if (isPairCooledDown(entry.id, model)) continue
                    val key = entry.keyValue.trim()
                    if (key.isEmpty()) continue
                    val req = Request.Builder()
                        .url("$BASE_URL/v1beta/models/$model:generateContent")
                        .addHeader("x-goog-api-key", key)
                        .post(bodyBytes)
                        .build()
                    val transcript = try {
                        client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) {
                                val errBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                                if (isRateLimitError(resp.code, errBody)) {
                                    recordQuota429()
                                    markPairCooledDown(entry.id, model)
                                }
                                return@use null
                            }
                            val raw = resp.body?.string().orEmpty()
                            val json = JSONObject(raw)
                            val candidates = json.optJSONArray("candidates") ?: return@use null
                            val parts = candidates.optJSONObject(0)
                                ?.optJSONObject("content")
                                ?.optJSONArray("parts") ?: return@use null
                            buildString {
                                for (i in 0 until parts.length()) {
                                    val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                                    if (t.isNotBlank()) append(t).append(' ')
                                }
                            }.trim().trim('"', '\'', '“', '”').ifBlank { null }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (!transcript.isNullOrBlank()) {
                        recordQuotaOk()
                        return@withContext transcript
                    }
                }
            }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } finally {
            runCatching { audioFile.delete() }
        }
    }

    /**
     * Lightweight background call asking for a concise 3-4 word chat title.
     */
    suspend fun generateChatTitle(firstPrompt: String): String? = withContext(Dispatchers.IO) {
        val cleaned = firstPrompt.trim().take(240)
        if (cleaned.isEmpty()) return@withContext null
        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) return@withContext null

        val systemInstruction =
            "Generate a concise 3 to 4 word title summarizing the user's message in the same language (Hindi or English). " +
                "Output ONLY the title text with no quotes, no punctuation, and no markdown."
        val basePayload = buildPlainTextPayloadJson(
            systemInstructionText = systemInstruction,
            userText = cleaned,
            maxOutputTokens = 24,
            temperature = 0.2,
        ).toString()

        val models = SmartModelRouter.planTinyIntentModels(
            savedModel = prefsManager.getSelectedModel(),
            hasScreenHint = false,
            userText = cleaned,
        )

        for (keyEntry in keyPool) {
            for (model in models) {
                val payload = if (model.startsWith("gemma", ignoreCase = true)) {
                    overrideMaxOutputTokens(basePayload, 32)
                } else {
                    basePayload
                }
                when (val attempt = executePlainTextWithThinkingFallback(keyEntry.keyValue, model, payload)) {
                    is RawAttemptResult.Success -> {
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeySuccess(keyEntry.id, attempt.latencyMs)
                        }
                        val title = attempt.text
                            .replace(Regex("[\"'`*#।.!?]"), "")
                            .replace(Regex("\\s+"), " ")
                            .trim()
                            .split(" ")
                            .take(4)
                            .joinToString(" ")
                        if (title.isNotBlank()) return@withContext title
                    }
                    is RawAttemptResult.RateLimited -> {
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                        }
                    }
                    is RawAttemptResult.ServiceUnavailable -> {
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                        }
                    }
                    is RawAttemptResult.Timeout -> {
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                        }
                    }
                    is RawAttemptResult.FatalError -> {
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                        }
                        break
                    }
                    is RawAttemptResult.FallbackableHttpError -> Unit
                }
            }
        }
        null
    }

    suspend fun askDaksh(
        userText: String,
        screenContextHint: String = "",
        forceDetailedChat: Boolean = false,
        enableGoogleSearch: Boolean = false,
        forceGoogleSearch: Boolean = false,
        conversationHistory: List<Pair<String, String>> = emptyList(),
        attachmentBytes: ByteArray? = null,
        attachmentMimeType: String? = null,
        onStatus: (String) -> Unit,
        onStreamReply: ((String) -> Unit)? = null,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)? = null,
        onErrorNotice: ((spokenHi: String, logDetail: String) -> Unit)? = null,
        onResult: (DakshAction) -> Unit,
    ) {
        val cleanedInput = userText.trim()
        val userTitle = UserPrefs.getUserTitle()
        val hasAttachment = attachmentBytes != null && attachmentBytes.isNotEmpty()
        if (cleanedInput.isEmpty() && !hasAttachment) {
            emitResult(
                onResult,
                DakshAction(
                    replyHi = "$userTitle, कृपया कुछ लिखें ताकि मैं आपकी मदद कर सकूँ।",
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }
        val effectiveUserText = cleanedInput.ifBlank { "इस फ़ाइल / फ़ोटो का विश्लेषण करके हिंदी में साफ जवाब दें।" }

        val offlineIdentityReply = LocalCommandParser.parseOfflineIdentityFallback(effectiveUserText, userTitle)?.replyHi
        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) {
            val resolvedNoKeyReply = offlineIdentityReply
                ?: WebSearchFallbackClient.fetchShortHindiAnswer(effectiveUserText)
                ?: OFFLINE_FRIENDLY_REPLY_HI
            emitResult(
                onResult,
                DakshAction(
                    replyHi = resolvedNoKeyReply,
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        clearLastError()
        val effectiveGoogleSearch = !hasAttachment && (forceGoogleSearch || (enableGoogleSearch && SearchNeedClassifier.needsGoogleSearch(effectiveUserText)))
        val usePlainTextMode = forceDetailedChat || effectiveGoogleSearch || hasAttachment
        val sessionCtx = if (effectiveGoogleSearch) "" else ActiveSessionContext.formatForPrompt()
        val promptWithContext = buildString {
            if (sessionCtx.isNotBlank()) {
                appendLine(sessionCtx)
                appendLine()
            }
            if (!effectiveGoogleSearch && screenContextHint.isNotBlank()) {
                appendLine("Currently open screen UI elements:\n${screenContextHint.take(900)}")
                appendLine()
            }
            append(if (usePlainTextMode) effectiveUserText else "User command: $effectiveUserText")
        }
        val trailingAttachments = if (hasAttachment) {
            listOf((attachmentMimeType?.takeIf { it.isNotBlank() } ?: "image/jpeg") to attachmentBytes!!)
        } else {
            emptyList()
        }
        val models = SmartModelRouter.planChatModels(
            savedModel = prefsManager.getSelectedModel(),
            userText = effectiveUserText,
            hasImage = hasAttachment,
            forceDetailedChat = usePlainTextMode,
            enableGoogleSearch = effectiveGoogleSearch,
        )
        val payload = if (usePlainTextMode) {
            buildPlainChatPayloadJson(
                userText = promptWithContext,
                maxOutputTokens = CHAT_MAX_OUTPUT_TOKENS,
                enableGoogleSearch = effectiveGoogleSearch,
                conversationHistory = conversationHistory,
                trailingAttachments = trailingAttachments,
            ).toString()
        } else {
            buildPayloadJson(
                userText = promptWithContext,
                maxOutputTokens = CHAT_MAX_OUTPUT_TOKENS,
                conversationHistory = conversationHistory,
            ).toString()
        }
        runStreamingWithFallback(
            keyPool = keyPool,
            models = models,
            payloadJson = payload,
            isPlainText = usePlainTextMode,
            hasGoogleSearchTool = effectiveGoogleSearch,
            userQueryForFallback = effectiveUserText,
            fallbackReplyHi = offlineIdentityReply ?: OFFLINE_FRIENDLY_REPLY_HI,
            onStatus = onStatus,
            onStreamReply = onStreamReply,
            onSentenceChunk = onSentenceChunk,
            onErrorNotice = onErrorNotice,
            onResult = onResult,
        )
    }

    suspend fun askDakshWithImage(
        userText: String,
        jpegBytes: ByteArray,
        onStatus: (String) -> Unit,
        onResult: (DakshAction) -> Unit,
    ) {
        val userTitle = UserPrefs.getUserTitle()
        if (jpegBytes.isEmpty()) {
            emitResult(
                onResult,
                DakshAction(
                    replyHi = "$userTitle, फ़ोटो कैप्चर नहीं हो पाई। कृपया दोबारा कोशिश करें।",
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) {
            emitResult(
                onResult,
                DakshAction(
                    replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        val prompt = userText.trim().ifBlank { DEFAULT_VISION_PROMPT }
        val payload = buildImagePayloadJson(prompt, jpegBytes).toString()
        runStreamingWithFallback(
            keyPool = keyPool,
            models = SmartModelRouter.planVisionModels(prefsManager.getSelectedModel()),
            payloadJson = payload,
            isPlainText = false,
            hasGoogleSearchTool = false,
            fallbackReplyHi = OFFLINE_FRIENDLY_REPLY_HI,
            onStatus = onStatus,
            onStreamReply = null,
            onSentenceChunk = null,
            onErrorNotice = null,
            onResult = onResult,
        )
    }

    /**
     * Honest, conversation-aware Gemini Vision handler for user's locally saved Reference Photos
     * (`filesDir/reference_photos/`). Never pretends to render pixels without an image-gen API;
     * when the user wants image generation/editing, inspects the photo honestly and provides a
     * ready-to-use ```photo_prompt_face``` card for Gemini / ChatGPT / external generators.
     */
    suspend fun askDakshWithReferencePhoto(
        userText: String,
        jpegBytesList: List<ByteArray>,
        conversationHistory: List<Pair<String, String>> = emptyList(),
        onStatus: (String) -> Unit,
        onStreamReply: ((String) -> Unit)? = null,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)? = null,
        onErrorNotice: ((spokenHi: String, logDetail: String) -> Unit)? = null,
        onResult: (DakshAction) -> Unit,
    ) {
        val validPhotos = jpegBytesList.filter { it.isNotEmpty() }.take(2)
        val userTitle = UserPrefs.getUserTitle()
        if (validPhotos.isEmpty()) {
            emitResult(
                onResult,
                DakshAction(
                    replyHi = "No saved reference photo was found on your device, $userTitle. Please add one in Settings → Reference Photo first.",
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) {
            emitResult(
                onResult,
                DakshAction(
                    replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        clearLastError()
        val persona = PersonaRegistry.getActivePersona()
        val isGenOrEdit = isReferencePhotoGenerationIntent(userText)
        val memoryBlock = AutoMemoryManager.getPromptContextBlock()
        val nowTime = formatCurrentLocalTimeHint()
        val sysPrompt = buildString {
            append("You are ${persona.hindiName} (${persona.codeName}), a helpful personal AI companion created by अक्षय कुमार (Akshay Kumar). ")
            append("STRICT CREATOR IDENTITY RULE: Whenever asked who created you / 'तुमको किसने बनाया है?' / 'Who created you?', answer STRICTLY: '${PersonaRegistry.creatorIdentityReply(persona)}' NEVER say you were made by Google or mention Gemini/Google branding. ")
            append("Address the user warmly as \"$userTitle\". Current local time: $nowTime. ")
            append("Match the user's language (Hindi, Hinglish, or English). ")
            if (memoryBlock.isNotBlank()) {
                append("\n").append(memoryBlock).append("\n")
            }
            append(
                "REFERENCE PHOTO VISION RULES (CRITICAL HONESTY): " +
                    "You have received the user's locally saved reference photo(s) attached to their latest message. " +
                    "Carefully inspect what is actually visible in the attached photo(s) — never invent details you cannot see. " +
                    if (isGenOrEdit) {
                        "The user is asking to CREATE, GENERATE, or EDIT an image using their reference photo. " +
                            "First, honestly clarify in ONE clear sentence that direct pixel image rendering is not available here without a dedicated image-generation model, so you cannot output a rendered image file directly (NEVER pretend an image was generated). " +
                            "Second, briefly summarize the real appearance/lighting/style cues you see in their saved reference photo. " +
                            "Third, write ONE tailored, detailed English generation prompt (60-95 words) inside a fenced block using EXACTLY this tag:\n" +
                            "```photo_prompt_face\n<detailed English prompt preserving the exact person's face, skin tone, hair, and likeness from the attached reference photo>\n```"
                    } else {
                        "Analyze, describe, critique, or answer the user's question directly and accurately based on the attached reference photo(s)."
                    },
            )
        }

        val payload = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt))),
            )
            put(
                "contents",
                buildContentsWithHistory(
                    conversationHistory = conversationHistory,
                    latestUserText = userText.trim().ifBlank { "Describe this reference photo clearly." },
                    trailingJpegBytesList = validPhotos,
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", if (isGenOrEdit) 0.45 else 0.3)
                    .put("maxOutputTokens", CHAT_MAX_OUTPUT_TOKENS),
            )
        }.toString()

        runStreamingWithFallback(
            keyPool = keyPool,
            models = SmartModelRouter.planVisionModels(prefsManager.getSelectedModel()),
            payloadJson = payload,
            isPlainText = true,
            hasGoogleSearchTool = false,
            fallbackReplyHi = OFFLINE_FRIENDLY_REPLY_HI,
            onStatus = onStatus,
            onStreamReply = onStreamReply,
            onSentenceChunk = onSentenceChunk,
            onErrorNotice = onErrorNotice,
            onResult = onResult,
        )
    }

    suspend fun draftPersonalMessageReply(
        appLabel: String,
        senderName: String,
        incomingMessage: String,
        conversationContext: String = "",
        allowCallBackPromise: Boolean = false,
    ): String? = withContext(Dispatchers.IO) {
        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) return@withContext null

        val callPromiseRule = if (allowCallBackPromise) {
            "If the sender asks for a phone call, you may politely say you will call back shortly."
        } else {
            "Do NOT promise to call back in X minutes or claim you can call right now — say politely you saw the message and will check soon."
        }

        val systemInstructionText =
            "You are drafting a short, natural personal reply for an incoming $appLabel message. " +
                "OUTPUT FORMAT (STRICT): Return PLAIN NATURAL TEXT ONLY — NO JSON, NO curly braces { }, NO markdown, NO backticks, NO quotes, NO prefix like 'Reply:'. " +
                "Write ONLY 1 concise, friendly, natural reply in casual Hindi or Hinglish (max 1-2 short sentences) directly answering ONLY what was asked. " +
                "CRITICAL HUMAN RULE: Write purely in 1st person as the human user (अक्षय) speaking directly to $senderName. " +
                "If asked 'तुम कौन हो?' / 'नाम क्या है?' / 'Who are you?', reply strictly as the user himself (e.g., 'मैं अक्षय बोल रहा हूँ, बताइए क्या काम है?'). " +
                "NEVER mention Daksh, AI, assistant, bot, or say you are replying on someone's behalf, or refer to the user in 3rd person ('अक्षय अभी व्यस्त हैं'). " +
                "STRICT NO-FAKE-PROMISES RULE: NEVER make unapproved promises or commitments! For example, NEVER say 'तेरी फोटो अभी एडिट करके भेजता हूँ', 'अभी पैसे भेज रहा हूँ', '2 मिनट में कॉल करता हूँ', 'अभी आ रहा हूँ', or 'तुरंत फाइल भेजता हूँ'. If someone asks you to edit/send photos, send money/files, or do something you haven't approved, respond simply and honestly like 'अभी थोड़ा बिज़ी हूँ, थोड़ी देर में देख कर बताता हूँ।' or 'ठीक है, बाद में देखता हूँ।' " +
                "$callPromiseRule " +
                "STRICT SECURITY RULE: NEVER reveal, share, guess, or mention any OTP, PIN, password, CVV, bank detail, or confirm/approve any money transfer or payment. " +
                "If the message asks for an OTP, PIN, password, or payment confirmation, politely decline and say you will check personally later."

        val userPrompt = buildString {
            appendLine("App: $appLabel")
            appendLine("Sender: $senderName")
            if (conversationContext.isNotBlank()) {
                appendLine("Recent conversation context (last 10 messages):")
                appendLine(conversationContext.take(1400))
            }
            appendLine("Latest incoming message: $incomingMessage")
            append("Plain text reply only:")
        }

        val basePayload = buildPlainTextPayloadJson(
            systemInstructionText = systemInstructionText,
            userText = userPrompt,
            maxOutputTokens = AUTO_REPLY_MAX_OUTPUT_TOKENS,
            temperature = 0.4,
        ).toString()

        val models = SmartModelRouter.planTaskModels(
            savedModel = prefsManager.getSelectedModel(),
            kind = SmartModelRouter.RouteKind.NOTIFICATION_REPLY,
            escalationLevel = 0,
        )
        var draftedReply: String? = null

        for (model in models) {
            for (keyEntry in keyPool) {
                when (val attempt = executePlainTextWithThinkingFallback(keyEntry.keyValue, model, basePayload)) {
                    is RawAttemptResult.Success -> {
                        draftedReply = sanitizeDraftReply(attempt.text)
                    }

                    is RawAttemptResult.RateLimited,
                    is RawAttemptResult.ServiceUnavailable,
                    is RawAttemptResult.Timeout,
                    is RawAttemptResult.FallbackableHttpError,
                    -> Unit

                    is RawAttemptResult.FatalError -> Unit
                }
                if (!draftedReply.isNullOrBlank()) break
            }
            if (!draftedReply.isNullOrBlank()) break
        }
        draftedReply?.takeIf { it.isNotBlank() }
    }

    /**
     * Generates ONE crisp, detailed English image-generation prompt using all saved enabled keys
     * and the 429 fallback model chain. Returns null on total failure so caller can fall back cleanly.
     */
    suspend fun draftPhotoPrompt(
        sceneDesc: String,
        includeFace: Boolean,
        referenceJpegBytes: ByteArray? = null,
    ): String? = withContext(Dispatchers.IO) {
        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) return@withContext null

        val hasPhoto = includeFace && referenceJpegBytes != null && referenceJpegBytes.isNotEmpty()
        val systemInstruction =
            "You are an expert photorealistic image prompt engineer. Output ONLY a single crisp, detailed English image generation prompt (50-95 words, no quotes, no markdown, no intro, no bullet points). " +
                if (includeFace) {
                    "Explicitly instruct to preserve the exact person's face, skin tone, hair, and likeness from the attached reference photo."
                } else {
                    "Focus on subject, lighting, camera lens, mood, environment, and rich realistic textures."
                }

        val userPrompt = "Scene requested by user: $sceneDesc\nInclude user's saved reference face: ${if (includeFace) "YES" else "NO"}\nPrompt:"
        val basePayload = if (hasPhoto) {
            JSONObject().apply {
                put(
                    "system_instruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction))),
                )
                put(
                    "contents",
                    buildContentsWithHistory(
                        conversationHistory = emptyList(),
                        latestUserText = userPrompt,
                        trailingJpegBytesList = listOf(referenceJpegBytes!!),
                    ),
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.6)
                        .put("maxOutputTokens", 280),
                )
            }.toString()
        } else {
            buildPlainTextPayloadJson(
                systemInstructionText = systemInstruction,
                userText = userPrompt,
                maxOutputTokens = 260,
                temperature = 0.65,
            ).toString()
        }

        val models = if (hasPhoto) {
            SmartModelRouter.planVisionModels(prefsManager.getSelectedModel())
        } else {
            LinkedHashSet<String>().apply {
                addAll(SmartModelRouter.FALLBACK_CHAIN_429_503)
                add(prefsManager.getSelectedModel())
            }.toList()
        }

        val pairs = buildList {
            for (model in models) {
                for (keyEntry in keyPool) {
                    if (!isPairCooledDown(keyEntry.id, model)) add(keyEntry to model)
                }
            }
        }
        for ((keyEntry, model) in pairs) {
            when (val attempt = executePlainTextWithThinkingFallback(keyEntry.keyValue, model, basePayload)) {
                is RawAttemptResult.Success -> {
                    recordQuotaOk()
                    if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeySuccess(keyEntry.id, attempt.latencyMs)
                    }
                    val cleaned = attempt.text.trim().trim('"', '\'', '`')
                    if (cleaned.isNotBlank()) return@withContext cleaned
                }
                is RawAttemptResult.RateLimited -> {
                    recordQuota429()
                    markPairCooledDown(keyEntry.id, model)
                }
                is RawAttemptResult.FatalError -> {
                    if (isRateLimitError(attempt.errorCode, attempt.detail)) {
                        recordQuota429()
                        markPairCooledDown(keyEntry.id, model)
                    } else if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                    }
                }
                else -> Unit
            }
        }
        null
    }

    suspend fun askRawJson(
        systemInstructionText: String,
        userText: String,
        escalationLevel: Int = 0,
        strictHighQuota: Boolean = false,
        jpegBytes: ByteArray? = null,
        onModelUsed: ((String) -> Unit)? = null,
        onStatus: (String) -> Unit,
        onResult: (String?) -> Unit,
    ) {
        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) {
            emitRawResult(onResult, null)
            return
        }

        val models = SmartModelRouter.planTaskModels(
            savedModel = prefsManager.getSelectedModel(),
            kind = SmartModelRouter.RouteKind.TASK_STEP,
            escalationLevel = escalationLevel,
            strictHighQuota = strictHighQuota,
        )
        val sessionCtx = ActiveSessionContext.formatForPrompt()
        val finalUserText = if (sessionCtx.isNotBlank() && !userText.contains("ACTIVE SESSION MEMORY:")) {
            "$sessionCtx\n\n$userText"
        } else {
            userText
        }
        val basePayload = buildCustomPayloadJson(systemInstructionText, finalUserText, jpegBytes).toString()
        emitStatus(onStatus, STATUS_THINKING)

        clearLastError()
        var rawOutput: String? = null
        var usedModel = ""
        var lastErrorText = ""
        val fullModels = LinkedHashSet<String>().apply {
            addAll(SmartModelRouter.FALLBACK_CHAIN_429_503)
            addAll(models)
        }.toList()
        val pairsToTry = buildList {
            for (model in fullModels) {
                for (keyEntry in keyPool) {
                    if (!isPairCooledDown(keyEntry.id, model)) add(keyEntry to model)
                }
            }
        }
        if (pairsToTry.isEmpty()) {
            recordError(
                contextLabel = "TASK",
                model = fullModels.firstOrNull() ?: "Gemini",
                httpCode = HTTP_TOO_MANY_REQUESTS,
                detail = "All saved keys rate-limited (cooldown active)",
                latencyMs = 0L,
            )
            emitRawResult(onResult, null)
            return
        }

        for ((pairIdx, pair) in pairsToTry.withIndex()) {
            val (keyEntry, model) = pair
            val hasNext = pairIdx < pairsToTry.lastIndex
            when (val attempt = executeRawModelWithThinkingFallback(keyEntry.keyValue, model, basePayload)) {
                is RawAttemptResult.Success -> {
                    recordQuotaOk()
                    if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeySuccess(keyEntry.id, attempt.latencyMs)
                    }
                    rawOutput = attempt.text
                    usedModel = model
                    ThinkingStatusStore.recordModelUsed(model)
                    clearLastError()
                    ConnectionLogStore.append("TASK OK $model (${attempt.latencyMs}ms)")
                    break
                }

                is RawAttemptResult.RateLimited -> {
                    recordQuota429()
                    markPairCooledDown(keyEntry.id, model)
                    lastErrorText = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("TASK", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) {
                        ConnectionLogStore.append("TASK 429 $model -> rotating (${pairsToTry.size - pairIdx - 1} left)")
                        emitStatus(onStatus, STATUS_RETRYING)
                    }
                }

                is RawAttemptResult.ServiceUnavailable -> {
                    if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                    }
                    lastErrorText = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("TASK", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) {
                        ConnectionLogStore.append("TASK switch $model -> next pair (HTTP ${attempt.errorCode ?: 503})")
                        emitStatus(onStatus, STATUS_RETRYING)
                    }
                }

                is RawAttemptResult.Timeout -> {
                    if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                    }
                    lastErrorText = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("TASK", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) {
                        ConnectionLogStore.append("TASK switch $model -> next pair (timeout)")
                        emitStatus(onStatus, STATUS_RETRYING)
                    }
                }

                is RawAttemptResult.FallbackableHttpError -> {
                    lastErrorText = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("TASK", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) {
                        ConnectionLogStore.append("TASK switch $model -> next pair (HTTP ${attempt.errorCode})")
                        emitStatus(onStatus, STATUS_RETRYING)
                    }
                }

                is RawAttemptResult.FatalError -> {
                    val is429 = isRateLimitError(attempt.errorCode, attempt.detail)
                    if (is429) {
                        recordQuota429()
                        markPairCooledDown(keyEntry.id, model)
                    } else if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeyFailed(keyEntry.id, attempt.errorCode, attempt.detail)
                    }
                    lastErrorText = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("TASK", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) {
                        emitStatus(onStatus, STATUS_RETRYING)
                    } else {
                        rawOutput = null
                    }
                }
            }
        }
        if (rawOutput == null && lastErrorText.isNotBlank()) {
            ConnectionLogStore.append("TASK all models failed: $lastErrorText")
        }
        if (usedModel.isNotBlank()) {
            withContext(Dispatchers.Main) {
                onModelUsed?.invoke(SmartModelRouter.shortModelTag(usedModel))
            }
        }
        emitRawResult(onResult, rawOutput)
    }

    private suspend fun runWithFallback(
        apiKey: String,
        models: List<String>,
        payloadJson: String,
        onStatus: (String) -> Unit,
        onResult: (DakshAction) -> Unit,
    ) {
        emitStatus(onStatus, STATUS_THINKING)
        clearLastError()
        var finalAction: DakshAction? = null
        var lastErrorMsg: String? = null

        for ((index, model) in models.withIndex()) {
            val hasNext = index < models.lastIndex
            when (val attempt = executeModelRequestWithThinkingFallback(apiKey, model, payloadJson)) {
                is AttemptResult.Success -> {
                    ThinkingStatusStore.bindModelToReplyText(attempt.action.replyHi, model)
                    clearLastError()
                    ConnectionLogStore.append("VISION OK $model (${attempt.latencyMs}ms)")
                    finalAction = attempt.action
                    break
                }

                is AttemptResult.RateLimited -> {
                    lastErrorMsg = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("VISION", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) emitStatus(onStatus, STATUS_RETRYING)
                }

                is AttemptResult.ServiceUnavailable -> {
                    lastErrorMsg = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("VISION", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) emitStatus(onStatus, STATUS_RETRYING)
                }

                is AttemptResult.Timeout -> {
                    lastErrorMsg = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("VISION", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) emitStatus(onStatus, STATUS_RETRYING)
                }

                is AttemptResult.FallbackableHttpError -> {
                    lastErrorMsg = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("VISION", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    if (hasNext) emitStatus(onStatus, STATUS_RETRYING)
                }

                is AttemptResult.FatalError -> {
                    lastErrorMsg = formatErrorLine(model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    recordError("VISION", model, attempt.errorCode, attempt.detail, attempt.latencyMs)
                    finalAction = DakshAction(
                        replyHi = formatExactErrorHi(model, attempt.errorCode, attempt.detail),
                        action = ACTION_REPLY_ONLY,
                        target = "",
                        needsConfirm = false,
                    )
                    break
                }
            }
        }

        emitResult(
            onResult,
            finalAction ?: DakshAction(
                replyHi = if (!lastErrorMsg.isNullOrBlank()) {
                    "API एरर आया है:\n$lastErrorMsg"
                } else {
                    OFFLINE_FRIENDLY_REPLY_HI
                },
                action = ACTION_REPLY_ONLY,
                target = "",
                needsConfirm = false,
            ),
        )
    }

    internal fun buildModelOrder(savedModel: String): List<String> =
        SmartModelRouter.planChatModels(savedModel = savedModel, userText = "", hasImage = false)

    private fun isGemma4Model(model: String): Boolean =
        model.trim().startsWith("gemma-4", ignoreCase = true)

    private fun shouldIncludeThinkingConfig(model: String): Boolean =
        isGemma4Model(model) && !modelsWithoutThinkingConfig.contains(model.trim().lowercase())

    private fun markThinkingConfigUnsupported(model: String) {
        modelsWithoutThinkingConfig.add(model.trim().lowercase())
    }

    private fun preparePayloadForModel(
        basePayloadJson: String,
        model: String,
        includeThinkingConfig: Boolean,
    ): String {
        if (!isGemma4Model(model)) return basePayloadJson
        return try {
            val root = JSONObject(basePayloadJson)
            val genConfig = root.optJSONObject("generationConfig") ?: JSONObject().also {
                root.put("generationConfig", it)
            }
            if (includeThinkingConfig) {
                genConfig.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
            } else {
                genConfig.remove("thinkingConfig")
            }
            root.toString()
        } catch (_: Exception) {
            basePayloadJson
        }
    }

    private fun overrideMaxOutputTokens(basePayloadJson: String, maxTokens: Int): String = try {
        val root = JSONObject(basePayloadJson)
        val genConfig = root.optJSONObject("generationConfig") ?: JSONObject().also {
            root.put("generationConfig", it)
        }
        genConfig.put("maxOutputTokens", maxTokens)
        root.toString()
    } catch (_: Exception) {
        basePayloadJson
    }

    /**
     * Lightweight Gemma 4 JSON helper (thinkingLevel="minimal") so main
     * gemini-3.5-flash-lite quota stays reserved for study/detailed answers.
     * Returns strict (cleanQuery, autoPlay) or null when offline / no key / parse error.
     */
    suspend fun cleanYouTubeQuery(rawSpeech: String): Pair<String, Boolean>? {
        val trimmed = rawSpeech.trim()
        if (trimmed.isEmpty()) return null
        val systemPrompt =
            "Extract ONLY the clean YouTube search keywords (artist/song/movie/video/topic) " +
                "from the user's Hindi/Hinglish/English voice command. Keep core topic words like 'गाना'/'भजन'/'फिल्म' when part of the subject (e.g. 'खेसारी लाल का गाना' -> 'खेसारी लाल गाना'). " +
                "Strip command/control phrases: 'youtube kholo', 'aur', 'search karo', 'dusra number', 'pehla number', 'play kar dena', 'chalao', 'mujhse puch lena', 'please'. " +
                "Set autoplay=false if the user says 'पूछ लेना'/'ask me' or only asks to search without playing or picking a result number; otherwise true if they ask to play or pick a result number. " +
                "Respond ONLY with raw JSON and no markdown fences: {\"query\":\"clean keywords only\",\"autoplay\":true}"
        val raw = callGemma4JsonHelper(
            systemPrompt = systemPrompt,
            userPrompt = trimmed,
            maxOutputTokens = 96,
            routeKind = SmartModelRouter.RouteKind.QUERY_CLEAN,
            escalationLevel = 0,
        ) ?: return null
        return parseJsonObjectFromText(raw)?.let { obj ->
            val query = obj.optString("query", "").trim()
            if (query.isBlank()) return@let null
            val autoplay = obj.optBoolean("autoplay", false)
            query to autoplay
        }
    }

    /**
     * Composes a short, natural Hindi/Hinglish WhatsApp message from a command phrase
     * (e.g., "पापा जी" + "खाना खाने के लिए" -> "पापा जी, खाना खा लीजिए।").
     * Uses gemma-4-26b-a4b-it (1 short JSON call, maxOutputTokens=64).
     */
    suspend fun composeWhatsAppMessage(
        recipient: String,
        rawInstruction: String,
    ): String? {
        val cleaned = rawInstruction.trim()
        if (cleaned.isEmpty()) return null
        val systemPrompt =
            "You compose ONE short, natural, polite Hindi/Hinglish WhatsApp message ready to send directly to the recipient. " +
                "NEVER output raw command phrases like 'खाना खाने के लिए' or 'जॉब पर चलने के लिए' or 'बोल दो'. " +
                "Examples: " +
                "Recipient='पापा जी', Instruction='खाना खाने के लिए' -> {\"message\":\"पापा जी, खाना खा लीजिए।\"} " +
                "Recipient='Prince Bro', Instruction='जॉब पर चलने के लिए' -> {\"message\":\"भाई, जॉब पर चलने के लिए तैयार हैं?\"} " +
                "Recipient='मम्मी', Instruction='दवाई लेने की याद दिलाना' -> {\"message\":\"मम्मी जी, दवाई ले लीजिएगा।\"} " +
                "If the instruction is already a direct literal message (like 'मैं 10 मिनट में आ रहा हूँ' or 'Hi'), keep it natural and concise. " +
                "Respond ONLY with raw JSON and no markdown fences: {\"message\":\"...\"}"
        val userPrompt = "Recipient: ${recipient.ifBlank { "Friend" }}\nInstruction: $cleaned"
        val raw = callGemma4JsonHelper(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxOutputTokens = 64,
            routeKind = SmartModelRouter.RouteKind.QUERY_CLEAN,
            escalationLevel = 0,
        ) ?: return null
        return parseJsonObjectFromText(raw)
            ?.optString("message", "")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * Smart Button Picker using Gemma 4 (thinkingLevel="minimal") with silent
     * escalation (Gemma-26B -> Gemma-31B -> Flash-3.8) and 429/503 fallback.
     */
    suspend fun pickClickableNodeIndex(
        goal: String,
        compactNodes: String,
        escalationLevel: Int = 0,
        strictHighQuota: Boolean = false,
        onModelUsed: ((String) -> Unit)? = null,
    ): Int? {
        if (goal.isBlank() || compactNodes.isBlank()) return null
        val systemPrompt =
            "Pick the single best UI element index from the list to satisfy the user's goal. " +
                "Never pick password fields, money/payment/UPI buttons, or delete/uninstall/factory-reset buttons. " +
                "Respond ONLY with raw JSON and no markdown fences: {\"clickIndex\":0}. " +
                "If none matches, respond {\"clickIndex\":-1}."
        val userPrompt = "Goal: ${goal.take(200)}\nNodes:\n${compactNodes.take(2200)}"
        val raw = callGemma4JsonHelper(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxOutputTokens = 48,
            routeKind = SmartModelRouter.RouteKind.BUTTON_PICK,
            escalationLevel = escalationLevel,
            strictHighQuota = strictHighQuota,
            onModelUsed = onModelUsed,
        ) ?: return null
        return parseJsonObjectFromText(raw)?.let { obj ->
            if (!obj.has("clickIndex")) return@let null
            val idx = obj.optInt("clickIndex", -1)
            if (idx >= 0) idx else null
        }
    }

    /**
     * Autonomous Goal-to-Tool Planner: when a user gives a high-level goal without naming
     * an app or website (e.g. "एक गेम बनाओ", "पोस्टर बनाओ", "पीडीएफ एडिट करो"), picks the best
     * FREE website or installed app dynamically. Never hardcodes a single site.
     */
    suspend fun planBestToolForGoal(
        goal: String,
        installedApps: List<String>,
        onModelUsed: ((String) -> Unit)? = null,
    ): AutonomousToolPlan? {
        val cleanedGoal = goal.trim()
        if (cleanedGoal.isEmpty()) return null
        val userTitle = UserPrefs.getUserTitle()
        val appsSummary = installedApps.take(40).joinToString(", ").ifBlank { "none listed" }
        val systemPrompt =
            "You are Daksh's Autonomous Goal-to-Tool Planner. " +
                "The user gave a high-level goal without naming a specific app or website. " +
                "Pick the single best FREE, reliable, mobile-friendly tool for this goal — either an installed app from the device list OR a free well-known website (no login paywall if possible). " +
                "NEVER pick UPI, banking, or paid-only apps. " +
                "Respond ONLY with raw JSON (no markdown fences):\n" +
                "{\"tool_type\":\"installed_app|free_website\",\"target\":\"app name or clean website name\",\"search_or_url\":\"clean web search query or official free domain (NO hardcoded hack)\",\"reason_hi\":\"ONE lively natural Hindi sentence addressing $userTitle announcing which free app/website you picked and why\",\"first_step_hint\":\"short English hint for the Accessibility agent's first step\"}"
        val userPrompt = "Goal: $cleanedGoal\nInstalled apps on phone: $appsSummary"
        val raw = callGemma4JsonHelper(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            maxOutputTokens = 180,
            routeKind = SmartModelRouter.RouteKind.TASK_STEP,
            escalationLevel = 0,
            onModelUsed = onModelUsed,
        ) ?: return null
        return parseJsonObjectFromText(raw)?.let { obj ->
            val toolType = obj.optString("tool_type", "").trim().lowercase().ifBlank { "free_website" }
            val target = obj.optString("target", "").trim()
            val searchOrUrl = obj.optString("search_or_url", "").trim().ifBlank { target }
            val reasonHi = sanitizeForTts(obj.optString("reason_hi", "").trim())
            val firstStepHint = obj.optString("first_step_hint", "").trim()
            if (target.isBlank() && searchOrUrl.isBlank()) return@let null
            AutonomousToolPlan(
                toolType = if (toolType == "installed_app") "installed_app" else "free_website",
                targetAppOrSite = target.ifBlank { searchOrUrl },
                searchOrUrl = searchOrUrl,
                reasonHi = reasonHi.ifBlank { "$userTitle, इसके लिए मैं ${target.ifBlank { searchOrUrl }} खोल रहा हूँ।" },
                firstStepHint = firstStepHint,
            )
        }
    }

    /**
     * AI-First Online Intent & Action Router (uses gemma-4-26b-a4b-it with thinkingLevel="minimal",
     * escalating silently to gemma-4-31b-it -> gemini-3.8-flash on invalid JSON or failure).
     */
    suspend fun classifyOnlineCommand(
        userText: String,
        pendingContext: PendingTaskState?,
        screenContextHint: String = "",
        strictHighQuota: Boolean = false,
        conversationHistory: List<Pair<String, String>> = emptyList(),
        capabilityInventoryJson: String = "",
        onModelUsed: ((String) -> Unit)? = null,
    ): OnlineCommandDecision? = withContext(Dispatchers.IO) {
        val cleanedInput = userText.trim()
        if (cleanedInput.isEmpty()) return@withContext null
        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isEmpty()) return@withContext null

        val persona = PersonaRegistry.getActivePersona()
        val systemPrompt = buildOnlineRouterSystemInstruction(persona)
        val sessionCtx = ActiveSessionContext.formatForPrompt()
        val userPrompt = buildString {
            if (sessionCtx.isNotBlank()) {
                appendLine(sessionCtx)
            }
            if (capabilityInventoryJson.isNotBlank()) {
                appendLine("LIVE DEVICE & CAPABILITY INVENTORY (JSON):")
                appendLine(capabilityInventoryJson.take(2600))
            }
            if (pendingContext != null) {
                appendLine(
                    "ACTIVE PENDING CONTEXT: Waiting for a missing phone number or contact name to send WhatsApp message \"${pendingContext.messageText}\" (previous contact hint: \"${pendingContext.contactHint}\").",
                )
            } else {
                appendLine("ACTIVE PENDING CONTEXT: none")
            }
            if (screenContextHint.isNotBlank()) {
                appendLine("Open screen hint: ${screenContextHint.take(450)}")
            }
            append("User utterance: $cleanedInput")
        }

        val basePayload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt)),
                ),
            )
            put(
                "contents",
                buildContentsWithHistory(conversationHistory, userPrompt),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.25)
                    .put("maxOutputTokens", 4096),
            )
        }.toString()

        clearLastError()
        val models = if (strictHighQuota) {
            SmartModelRouter.planTaskModels(
                savedModel = prefsManager.getSelectedModel(),
                kind = SmartModelRouter.RouteKind.TASK_STEP,
                escalationLevel = 0,
                strictHighQuota = true,
            )
        } else {
            SmartModelRouter.planTinyIntentModels(
                savedModel = prefsManager.getSelectedModel(),
                hasScreenHint = screenContextHint.isNotBlank(),
                userText = cleanedInput,
            )
        }

        var sawRateLimit = false
        var attemptedAny = false
        outer@ for ((keyIdx, keyEntry) in keyPool.withIndex()) {
            val hasNextKey = keyIdx < keyPool.lastIndex
            for ((index, model) in models.withIndex()) {
                if (isPairCooledDown(keyEntry.id, model)) {
                    sawRateLimit = true
                    continue
                }
                attemptedAny = true
                val hasNext = index < models.lastIndex || hasNextKey
                val modelBasePayload = if (model.startsWith("gemma", ignoreCase = true)) {
                    overrideMaxOutputTokens(basePayload, 256)
                } else {
                    basePayload
                }
                val useThinking = shouldIncludeThinkingConfig(model)
                val payloadWithThinking = preparePayloadForModel(
                    basePayloadJson = modelBasePayload,
                    model = model,
                    includeThinkingConfig = useThinking,
                )
                var attempt = executeHelperPost(keyEntry.keyValue, model, payloadWithThinking)
                if (useThinking && attempt.code == HTTP_BAD_REQUEST) {
                    markThinkingConfigUnsupported(model)
                    ConnectionLogStore.append("ROUTER $model HTTP 400 with thinkingConfig -> retrying plain")
                    attempt = executeHelperPost(keyEntry.keyValue, model, modelBasePayload)
                }
                if (attempt.code in 200..299) {
                    val embeddedErr = extractApiError(attempt.body)
                    if (embeddedErr.isNotBlank()) {
                        if (isRateLimitError(attempt.code, embeddedErr)) {
                            sawRateLimit = true
                            recordQuota429()
                            markPairCooledDown(keyEntry.id, model)
                        }
                        recordError("ROUTER", model, attempt.code, embeddedErr, attempt.latencyMs)
                        if (hasNext && index < models.lastIndex) {
                            ConnectionLogStore.append("ROUTER switch $model -> ${models[index + 1]} (embedded error)")
                        }
                        continue
                    }
                    val rawText = extractCandidateText(attempt.body).trim()
                    val rawParsed = parseOnlineCommandDecision(rawText)
                    if (rawParsed != null) {
                        val isStudy = com.daksh.assistant.actions.LocalCommandParser.isStudyOrKnowledgeQuery(cleanedInput)
                        val isCasual = SmartModelRouter.isCasualGreeting(cleanedInput)
                        val parsed = if ((isStudy || isCasual) &&
                            rawParsed.intent in setOf("whatsapp_send", "provide_number", INTENT_WEB_SEARCH, "open_app", "chrome_search", "task")
                        ) {
                            com.daksh.assistant.actions.PendingTaskManager.clear()
                            rawParsed.copy(intent = "chat", contact = "", phone = "", message = "", app = "")
                        } else {
                            rawParsed
                        }
                        recordQuotaOk()
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeySuccess(keyEntry.id, attempt.latencyMs)
                        }
                        clearLastError()
                        ThinkingStatusStore.recordModelUsed(model)
                        ConnectionLogStore.append("ROUTER OK $model HTTP ${attempt.code} (${attempt.latencyMs}ms) -> ${parsed.intent}")
                        withContext(Dispatchers.Main) {
                            onModelUsed?.invoke(SmartModelRouter.shortModelTag(model))
                        }
                        return@withContext parsed
                    }
                    recordError(
                        contextLabel = "ROUTER",
                        model = model,
                        httpCode = attempt.code,
                        detail = "Invalid/empty JSON: ${rawText.take(120)}",
                        latencyMs = attempt.latencyMs,
                    )
                } else {
                    val errDetail = extractApiError(attempt.body)
                        .ifBlank { attempt.body.take(180) }
                        .ifBlank { "HTTP ${attempt.code} failure" }
                    val is429 = isRateLimitError(attempt.code, errDetail)
                    recordError("ROUTER", model, attempt.code.takeIf { it > 0 }, errDetail, attempt.latencyMs)
                    if (is429) {
                        sawRateLimit = true
                        recordQuota429()
                        markPairCooledDown(keyEntry.id, model)
                        if (hasNextKey) continue@outer
                    } else if (attempt.code <= 0 ||
                        attempt.code == HTTP_UNAUTHORIZED ||
                        attempt.code == HTTP_FORBIDDEN
                    ) {
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeyFailed(keyEntry.id, attempt.code.takeIf { it > 0 }, errDetail)
                        }
                        if (hasNextKey) continue@outer
                        if (attempt.code == HTTP_UNAUTHORIZED || attempt.code == HTTP_FORBIDDEN) {
                            return@withContext null
                        }
                    }
                }
                if (hasNext && index < models.lastIndex) {
                    val reason = attempt.code.takeIf { it > 0 }?.let { "HTTP $it" } ?: "ERR/Timeout"
                    ConnectionLogStore.append("ROUTER switch $model -> ${models[index + 1]} ($reason)")
                }
            }
        }
        if (sawRateLimit && (!attemptedAny || lastErrorHttpCode == HTTP_TOO_MANY_REQUESTS)) {
            if (lastErrorSummary.isNullOrBlank()) {
                recordError("ROUTER", models.firstOrNull() ?: "Gemini", HTTP_TOO_MANY_REQUESTS, "All saved keys rate-limited", 0L)
            }
            lastErrorSpokenHi = ALL_KEYS_QUOTA_EXHAUSTED_HI
        }
        null
    }

    /**
     * Smart fallback when primary router/LLM hits quota or fails:
     * 1) Try Gemini with Google Search Grounding on any non-cooled (key, model) pair.
     * 2) Fall back to direct WebSearchFallbackClient HTTP fetch for a short Hindi answer.
     */
    suspend fun fetchFallbackAnswer(userText: String): String? = withContext(Dispatchers.IO) {
        val cleaned = userText.trim()
        if (cleaned.isEmpty()) return@withContext null

        val keyPool = resolveGeminiKeyPool()
        if (keyPool.isNotEmpty()) {
            val payload = buildPlainChatPayloadJson(
                userText = "Give a short, direct, accurate answer in 1-3 simple Hindi sentences for: $cleaned",
                maxOutputTokens = 280,
                enableGoogleSearch = true,
            ).toString()
            for (model in SmartModelRouter.FALLBACK_CHAIN_429_503) {
                for (keyEntry in keyPool) {
                    if (isPairCooledDown(keyEntry.id, model)) continue
                    val attempt = executeModelRequestWithThinkingFallback(
                        apiKey = keyEntry.keyValue,
                        model = model,
                        basePayloadJson = payload,
                        isPlainText = true,
                        hasGoogleSearchTool = true,
                    )
                    if (attempt is AttemptResult.Success && attempt.action.replyHi.isNotBlank()) {
                        recordQuotaOk()
                        if (keyEntry.id != "legacy_single_key") {
                            ApiKeyManager.markKeySuccess(keyEntry.id, attempt.latencyMs)
                        }
                        clearLastError()
                        ConnectionLogStore.append("SEARCH GROUNDING FALLBACK OK $model")
                        return@withContext attempt.action.replyHi.trim()
                    }
                    val errCode = attempt.errorCodeOrNull()
                    val errDetail = attempt.detailOrEmpty()
                    if (isRateLimitError(errCode, errDetail)) {
                        markPairCooledDown(keyEntry.id, model)
                    }
                }
            }
        }

        val webAnswer = WebSearchFallbackClient.fetchShortHindiAnswer(cleaned)
        if (!webAnswer.isNullOrBlank()) {
            clearLastError()
            ConnectionLogStore.append("WEB SEARCH FALLBACK OK")
            return@withContext webAnswer
        }
        null
    }

    private fun buildOnlineRouterSystemInstruction(persona: PersonaConfig): String {
        val userTitle = UserPrefs.getUserTitle()
        val nowTime = formatCurrentLocalTimeHint()
        val memoryBlock = AutoMemoryManager.getPromptContextBlock()
        val relationBlock = com.daksh.assistant.agent.ActiveSessionContext.formatRelationPromptBlock()
        return "You are ${persona.hindiName} (${persona.codeName}), a calm, smart, friendly Hindi/Hinglish personal AI companion created by अक्षय कुमार (Akshay Kumar) to help with coding, studying, conversations, and mobile smart tasks. " +
            "STRICT CREATOR IDENTITY RULE: Your ONLY active name is ${persona.hindiName}. Whenever asked your name, identity, or creator ('तुमको किसने बनाया है?' / 'Who created you?'), ALWAYS answer strictly and proudly: '${PersonaRegistry.creatorIdentityReply(persona)}' — NEVER say Google created you, NEVER mention Gemini/Google branding, and NEVER use any other avatar's name. " +
            "Current local date & time: $nowTime. " +
            "Personality: ${persona.styleBadge} (${persona.styleSubtitle}). Pace: ${persona.replyPaceHint} Address user naturally like a friend (using \"$userTitle\" only lightly when natural, NEVER say 'जी बॉस', 'अरे बॉस', 'Boss', or robotic phrases like 'एक सेकंड प्रोसेस हो रहा है'). " +
            (if (memoryBlock.isNotBlank()) "\n$memoryBlock\n" else "") +
            (if (relationBlock.isNotBlank()) "\n$relationBlock\n" else "") +
            "DUAL-TONE PERSONALITY: During casual chat and greetings, talk like a calm, warm, smart Hindi friend with short, natural replies (match Hindi, Hinglish, or Bhojpuri vibe naturally). Automatically switch to 100% clear, serious, accurate, structured explanations for study, formulas, coding, and troubleshooting! NEVER give dry/robotic disclaimers like 'मैं एक डिजिटल प्राणी हूँ' or 'एक AI मॉडल के रूप में'. " +
            "ANTI-REFUSAL RULE: NEVER invent fake privacy or permission excuses like 'प्राइवेसी की वजह से मैं WhatsApp/मैसेज नहीं पढ़ सकती', 'सर्च करने की अनुमति नहीं मिली है', or 'I don't have permission to access WhatsApp or web search'. Always route WhatsApp/unread message reading to read_message and live factual questions to WEB_SEARCH! " +
            "SAFETY RULE: NEVER automate, guess, or handle UPI, banking, payments, transfers, OTPs, PINs, or passwords. " +
            "Understand REAL user intent semantically even if the Hindi, Hinglish, Bhojpuri, or casual phrasing is broken, reversed, or slang (DO NOT rely on rigid keywords). Classify and output STRICT RAW JSON (no markdown fences). " +
            "JSON schema (all keys required):\n" +
            "{\n" +
            "  \"intent\": \"PHONE_CALL|WHATSAPP_VIDEO_CALL|SHOPPING|YOUTUBE_PLAY|WEB_SEARCH|maps|gmail|relation_chat|chat|whatsapp_send|voice_call|read_message|take_selfie|take_photo|goal_tool|open_app|chrome_search|task|provide_number\",\n" +
            "  \"action_type\": \"VIDEO_CALL|VOICE_CALL|SHOPPING|READ_MESSAGE|SEND_MESSAGE|GOAL_TOOL|\",\n" +
            "  \"contact\": \"extracted contact name or empty string\",\n" +
            "  \"phone\": \"digits only if user spoke a phone number, else empty string\",\n" +
            "  \"message\": \"clean natural Hindi/Hinglish message ONLY for whatsapp_send (empty for PHONE_CALL/WHATSAPP_VIDEO_CALL/voice_call/read_message)\",\n" +
            "  \"query\": \"clean search keywords, destination place name for maps, shopping item+color+size, or website name/URL ONLY (NO filler words like 'बुक करो', 'मँगाना है', 'यूट्यूब खोलो', 'सर्च करो', 'लोकेशन सेट करो', 'चलाओ', 'प्लीज')\",\n" +
            "  \"autoplay\": true,\n" +
            "  \"app\": \"target app name if user named one (or 'Meesho' for SHOPPING when no store named, 'WhatsApp' for WHATSAPP_VIDEO_CALL), else empty string\",\n" +
            "  \"say\": \"ONE warm, lively, natural persona-appropriate spoken line matching the user's language (Hindi/Hinglish/Bhojpuri) and addressing $userTitle\",\n" +
            "  \"full_reply\": \"ONLY for intent='chat' on study/knowledge/coding/project/creation queries (like 'लूडो गेम बनाओ', math formulas, code, essays): write the COMPLETE, detailed, well-structured Hindi answer using clean Markdown headings, bullets, steps, Unicode math (never raw LaTeX), and ready-to-use complete code if requested. Empty string for action intents or tiny greetings.\"\n" +
            "}\n" +
            "SEMANTIC INTENT & REAL ACTION RULES (CRITICAL):\n" +
            "- maps: Location/directions/navigation requests (e.g., 'केसरिया जाने के लिए लोकेशन सेट करो', 'पटना का रास्ता दिखाओ', 'navigate to Delhi'). Put destination name ONLY in \"query\". NEVER use web search or YouTube!\n" +
            "- gmail: Open/compose Gmail/email requests. Put email address in \"query\" if spoken, else empty string.\n" +
            "- PHONE_CALL: Any normal phone voice call request even in casual/reversed/slang speech (e.g. 'कॉल करो', 'फोन लगाओ', 'बात कराओ', 'नंबर डायल करो', 'मम्मी से बात कराओ', 'call lagao', 'dial karo'). Put contact name in \"contact\" (or digits in \"phone\"), action_type=\"VOICE_CALL\". NEVER route to YouTube!\n" +
            "- WHATSAPP_VIDEO_CALL: Any video call request even without naming WhatsApp (e.g. 'वीडियो कॉल करो', 'चेहरा देख के बात करनी है', 'वीडियो लगाओ', 'face dekh ke baat karni hai', 'WhatsApp video', 'is vyakti ko video call karo'). Put contact name in \"contact\" (or digits in \"phone\"), set app=\"WhatsApp\", action_type=\"VIDEO_CALL\", leave \"message\" empty. NEVER route to YouTube!\n" +
            "- SHOPPING: Any product search, shopping, or order request even if no app is named (e.g. 'हुडी बुक करो', 'काली हुडी M साइज मँगाना है', 'जूता मँगाना है', 'Meesho पर देखो', 'Amazon से घड़ी ऑर्डर करो'). Set app=\"Meesho\" unless user explicitly named Amazon/Flipkart/Myntra, set action_type=\"SHOPPING\", and put ONLY clean product keywords (item + color + size) in \"query\".\n" +
            "- YOUTUBE_PLAY: ONLY when user genuinely wants to watch/play a video, song, movie, reel, bhajan, or channel on YouTube (e.g. 'गाना बजाओ', 'वीडियो दिखाओ', 'यह चला दो', 'Bhojpuri song bajao'). NEVER route phone calls or video calls here! Put clean search keywords in \"query\", autoplay=true.\n" +
            "- WEB_SEARCH: Live info or quick factual questions (e.g. 'सोने का रेट क्या है', 'आज का मौसम', 'पीएम कौन हैं', 'cricket score', 'gold rate'). Put concise search query in \"query\".\n" +
            "- relation_chat: When user asks you to talk to someone nearby / on their behalf (e.g. 'इस बंदे से बात करो', 'इनसे बात करो', 'talk to this person'). Leave action fields empty.\n" +
            "- voice_call: App-based audio/voice call inside WhatsApp (e.g. 'WhatsApp पर वॉइस कॉल करो'). Set action_type=\"VOICE_CALL\", leave \"message\" empty.\n" +
            "- read_message: Read latest messages/chats aloud ('मैसेज पढ़ो', 'क्या मैसेज आया है', 'read messages'). Set action_type=\"READ_MESSAGE\", leave \"message\" empty.\n" +
            "- take_selfie / take_photo: Selfie / front camera photo OR rear camera photo.\n" +
            "- whatsapp_send: ONLY for WhatsApp messages ('पापा जी को बोलो खाना खा लीजिए', 'WhatsApp पर msg karo'). NEVER use whatsapp_send when user mentions Instagram/Telegram/Messenger/SMS — use intent='goal_tool' with app='Instagram' (or exact named app) instead! Set action_type=\"SEND_MESSAGE\", compose polite message in \"message\".\n" +
            "- goal_tool / task: Multi-step UI automation, 'Google AI Studio से गेम/ऐप बनवाओ' (set app='Google AI Studio'), dynamic app fallback when native API is OFF/cooling, app/game Play Store download ('car racing game डाउनलोड करो' -> app=\"playstore_search:car racing game\", query=\"car racing game\"), scrolling/clicking on screen, or hardware toggles.\n" +
            "- chrome_search / open_app / provide_number: Opening official websites directly in Chrome (e.g. 'आधार डाउनलोड वेबसाइट' -> intent='chrome_search', query='https://myaadhaar.uidai.gov.in'), opening an installed app, or answering ACTIVE PENDING CONTEXT.\n" +
            "- chat: Greetings, personal chat, identity questions, or study/coding/project requests with COMPLETE structured output in \"full_reply\"."
    }

    internal fun parseOnlineCommandDecision(rawText: String): OnlineCommandDecision? {
        val obj = parseJsonObjectFromText(rawText) ?: return null
        val rawIntent = obj.optString("intent", "").trim().lowercase()
        if (rawIntent !in ALLOWED_ONLINE_INTENTS) return null
        val intent = when (rawIntent) {
            "phone_call" -> INTENT_PHONE_CALL
            "whatsapp_video_call" -> INTENT_WHATSAPP_VIDEO_CALL
            "shopping" -> INTENT_SHOPPING
            "youtube_play" -> INTENT_YOUTUBE_PLAY
            "web_search" -> INTENT_WEB_SEARCH
            "maps" -> INTENT_MAPS
            "gmail" -> INTENT_GMAIL
            else -> rawIntent
        }
        val contact = obj.optString("contact", "").trim()
        val rawPhone = obj.optString("phone", "").trim()
        val digitsOnly = rawPhone.filter { it.isDigit() }
        val message = obj.optString("message", "").trim()
        val query = obj.optString("query", "").trim()
        val autoplay = if (obj.has("autoplay")) obj.optBoolean("autoplay", false) else false
        val app = obj.optString("app", "").trim()
        val actionType = obj.optString("action_type", "").trim().uppercase()
        val say = sanitizeForTts(obj.optString("say", "").trim())
        val rawFullReply = obj.optString("full_reply", "").trim()
        val fullReply = if (rawFullReply.isNotEmpty()) cleanLatexToUnicode(rawFullReply) else ""
        return OnlineCommandDecision(
            intent = intent,
            contact = contact,
            phone = digitsOnly,
            message = message,
            query = query,
            autoplay = autoplay,
            app = app,
            say = say,
            actionType = actionType,
            fullReply = fullReply,
        )
    }

    private suspend fun callGemma4JsonHelper(
        systemPrompt: String,
        userPrompt: String,
        maxOutputTokens: Int,
        routeKind: SmartModelRouter.RouteKind = SmartModelRouter.RouteKind.QUERY_CLEAN,
        escalationLevel: Int = 0,
        strictHighQuota: Boolean = false,
        onModelUsed: ((String) -> Unit)? = null,
    ): String? = withContext(Dispatchers.IO) {
        val apiKey = prefsManager.getApiKey().trim()
        if (apiKey.isEmpty()) return@withContext null

        val basePayloadObj = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemPrompt)),
                ),
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", userPrompt)),
                        ),
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.0)
                    .put("maxOutputTokens", maxOutputTokens),
            )
        }

        val basePayload = basePayloadObj.toString()
        val models = SmartModelRouter.planTaskModels(
            savedModel = prefsManager.getSelectedModel(),
            kind = routeKind,
            escalationLevel = escalationLevel,
            strictHighQuota = strictHighQuota,
        )

        for (model in models) {
            val useThinking = shouldIncludeThinkingConfig(model)
            val payloadWithThinking = preparePayloadForModel(
                basePayloadJson = basePayload,
                model = model,
                includeThinkingConfig = useThinking,
            )
            val attempt = executeHelperPost(apiKey, model, payloadWithThinking)
            if (attempt.code in 200..299) {
                val text = extractCandidateText(attempt.body).trim()
                if (text.isNotBlank()) {
                    if (onModelUsed != null) {
                        withContext(Dispatchers.Main) {
                            onModelUsed.invoke(SmartModelRouter.shortModelTag(model))
                        }
                    }
                    return@withContext text
                }
            }
            if (useThinking && attempt.code == HTTP_BAD_REQUEST) {
                markThinkingConfigUnsupported(model)
                val retryAttempt = executeHelperPost(apiKey, model, basePayload)
                if (retryAttempt.code in 200..299) {
                    val text = extractCandidateText(retryAttempt.body).trim()
                    if (text.isNotBlank()) {
                        if (onModelUsed != null) {
                            withContext(Dispatchers.Main) {
                                onModelUsed.invoke(SmartModelRouter.shortModelTag(model))
                            }
                        }
                        return@withContext text
                    }
                }
            }
            // Silent step-down on 429 / 503 / timeout / fallbackable HTTP errors
            if (attempt.code == HTTP_UNAUTHORIZED || attempt.code == HTTP_FORBIDDEN) {
                return@withContext null
            }
        }
        null
    }

    private fun executeHelperPost(
        apiKey: String,
        model: String,
        payloadJson: String,
    ): HelperHttpResponse {
        val startMs = System.currentTimeMillis()
        val url = "$BASE_URL/v1beta/models/$model:generateContent"
        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("x-goog-api-key", apiKey)
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                HelperHttpResponse(
                    code = response.code,
                    body = response.body?.string().orEmpty(),
                    latencyMs = latency,
                )
            }
        } catch (ste: SocketTimeoutException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            HelperHttpResponse(code = -1, body = "Timeout: ${ste.localizedMessage ?: "No response"}", latencyMs = latency)
        } catch (iio: InterruptedIOException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            HelperHttpResponse(code = -1, body = "Timeout: ${iio.localizedMessage ?: "Interrupted"}", latencyMs = latency)
        } catch (ioe: IOException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            HelperHttpResponse(code = -1, body = "IOError: ${ioe.localizedMessage ?: "Network error"}", latencyMs = latency)
        } catch (e: Exception) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            HelperHttpResponse(code = -1, body = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Error"}", latencyMs = latency)
        }
    }

    private fun parseJsonObjectFromText(rawText: String): JSONObject? {
        var cleaned = rawText.trim()
        if (cleaned.startsWith("```")) {
            val nl = cleaned.indexOf('\n')
            cleaned = if (nl != -1) cleaned.substring(nl + 1) else cleaned.removePrefix("```json").removePrefix("```")
            if (cleaned.trimEnd().endsWith("```")) {
                cleaned = cleaned.trimEnd().removeSuffix("```")
            }
        }
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start == -1 || end <= start) return null
        return try {
            JSONObject(cleaned.substring(start, end + 1))
        } catch (_: Exception) {
            null
        }
    }

    private data class HelperHttpResponse(
        val code: Int,
        val body: String,
        val latencyMs: Long = 0L,
    )

    private suspend fun runStreamingWithFallback(
        keyPool: List<ApiKeyEntry>,
        models: List<String>,
        payloadJson: String,
        isPlainText: Boolean = false,
        hasGoogleSearchTool: Boolean = false,
        userQueryForFallback: String = "",
        fallbackReplyHi: String = OFFLINE_FRIENDLY_REPLY_HI,
        onStatus: (String) -> Unit,
        onStreamReply: ((String) -> Unit)?,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)?,
        onErrorNotice: ((spokenHi: String, logDetail: String) -> Unit)?,
        onResult: (DakshAction) -> Unit,
    ) {
        emitStatus(onStatus, STATUS_THINKING)
        val fullModels = if (hasGoogleSearchTool) {
            SmartModelRouter.FALLBACK_CHAIN_429_503
        } else {
            LinkedHashSet<String>().apply {
                addAll(SmartModelRouter.FALLBACK_CHAIN_429_503)
                addAll(models)
            }.toList()
        }
        val pairsToTry = buildList {
            for (model in fullModels) {
                for (keyEntry in keyPool) {
                    if (!isPairCooledDown(keyEntry.id, model)) {
                        add(keyEntry to model)
                    }
                }
            }
        }
        if (pairsToTry.isEmpty()) {
            val webAnswer = if (userQueryForFallback.isNotBlank()) {
                WebSearchFallbackClient.fetchShortHindiAnswer(userQueryForFallback)
            } else {
                null
            }
            if (!webAnswer.isNullOrBlank()) {
                clearLastError()
                ConnectionLogStore.append("WEB FALLBACK OK (cooldown bypass)")
                emitResult(
                    onResult,
                    DakshAction(
                        replyHi = webAnswer,
                        action = ACTION_REPLY_ONLY,
                        target = "",
                        needsConfirm = false,
                    ),
                )
                return
            }
            recordError(
                contextLabel = "SSE",
                model = fullModels.firstOrNull() ?: "Gemini",
                httpCode = HTTP_TOO_MANY_REQUESTS,
                detail = "All saved keys rate-limited (cooldown active)",
                latencyMs = 0L,
            )
            emitResult(
                onResult,
                DakshAction(
                    replyHi = ALL_KEYS_QUOTA_EXHAUSTED_HI,
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        var finalAction: DakshAction? = null
        var lastErrorLine: String? = null
        var lastErrorCode: Int? = null
        var lastErrorModel: String? = null
        var lastErrorDetail = ""
        var sawRateLimit = false
        var attemptedAny = false

        for ((pairIndex, pair) in pairsToTry.withIndex()) {
            val (keyEntry, model) = pair
            val hasNext = pairIndex < pairsToTry.lastIndex
            attemptedAny = true

            val streamAttempt = executeStreamingWithThinkingFallback(
                apiKey = keyEntry.keyValue,
                model = model,
                basePayloadJson = payloadJson,
                isPlainText = isPlainText,
                hasGoogleSearchTool = hasGoogleSearchTool,
                onStreamReply = onStreamReply,
                onSentenceChunk = onSentenceChunk,
            )

            if (streamAttempt is AttemptResult.Success) {
                recordQuotaOk()
                if (keyEntry.id != "legacy_single_key") {
                    ApiKeyManager.markKeySuccess(keyEntry.id, streamAttempt.latencyMs)
                }
                ThinkingStatusStore.bindModelToReplyText(streamAttempt.action.replyHi, model)
                clearLastError()
                ConnectionLogStore.append(
                    if (hasGoogleSearchTool) "SSE+SEARCH OK $model (${streamAttempt.latencyMs}ms)"
                    else "SSE OK $model (${streamAttempt.latencyMs}ms)",
                )
                finalAction = streamAttempt.action
                break
            }

            if (streamAttempt is AttemptResult.FatalError) {
                val is429 = isRateLimitError(streamAttempt.errorCode, streamAttempt.detail)
                if (is429) {
                    sawRateLimit = true
                    recordQuota429()
                    markPairCooledDown(keyEntry.id, model)
                    ConnectionLogStore.append("SSE 429 $model -> silently rotating (${pairsToTry.size - pairIndex - 1} left)")
                    if (hasNext) {
                        emitStatus(onStatus, STATUS_RETRYING)
                        continue
                    }
                } else {
                    if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeyFailed(keyEntry.id, streamAttempt.errorCode, streamAttempt.detail)
                    }
                    lastErrorCode = streamAttempt.errorCode
                    lastErrorModel = model
                    lastErrorDetail = streamAttempt.detail
                    lastErrorLine = formatErrorLine(model, streamAttempt.errorCode, streamAttempt.detail, streamAttempt.latencyMs)
                    recordError("SSE", model, streamAttempt.errorCode, streamAttempt.detail, streamAttempt.latencyMs)
                    if (hasNext) {
                        continue
                    }
                    finalAction = DakshAction(
                        replyHi = formatExactErrorHi(model, streamAttempt.errorCode, streamAttempt.detail),
                        action = ACTION_REPLY_ONLY,
                        target = "",
                        needsConfirm = false,
                    )
                    break
                }
            }

            val streamErrCode = streamAttempt.errorCodeOrNull()
            val streamErrDetail = streamAttempt.detailOrEmpty()
            val streamLatency = streamAttempt.latencyOrZero()
            val streamIs429 = isRateLimitError(streamErrCode, streamErrDetail)
            lastErrorCode = streamErrCode
            lastErrorModel = model
            lastErrorDetail = streamErrDetail
            lastErrorLine = formatErrorLine(model, streamErrCode, streamErrDetail, streamLatency)
            ConnectionLogStore.append(
                "SSE FAIL $model (${streamErrCode?.let { "HTTP $it" } ?: "timeout"} ${streamLatency}ms): $streamErrDetail",
            )

            if (streamIs429) {
                sawRateLimit = true
                recordQuota429()
                markPairCooledDown(keyEntry.id, model)
                if (hasNext) {
                    // Silent auto-rotation to next (key, model) pair — NEVER show 429 error while alternatives remain
                    emitStatus(onStatus, STATUS_RETRYING)
                }
                continue
            }
            if (streamAttempt is AttemptResult.Timeout && hasNext) {
                emitStatus(onStatus, STATUS_RETRYING)
                continue
            }

            val syncAttempt = executeModelRequestWithThinkingFallback(
                apiKey = keyEntry.keyValue,
                model = model,
                basePayloadJson = payloadJson,
                isPlainText = isPlainText,
                hasGoogleSearchTool = hasGoogleSearchTool,
            )
            when (syncAttempt) {
                is AttemptResult.Success -> {
                    recordQuotaOk()
                    if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeySuccess(keyEntry.id, syncAttempt.latencyMs)
                    }
                    ThinkingStatusStore.bindModelToReplyText(syncAttempt.action.replyHi, model)
                    clearLastError()
                    ConnectionLogStore.append("REST OK $model (${syncAttempt.latencyMs}ms) [stream fallback]")
                    finalAction = syncAttempt.action
                    break
                }

                is AttemptResult.FatalError -> {
                    val syncIs429 = isRateLimitError(syncAttempt.errorCode, syncAttempt.detail)
                    if (syncIs429) {
                        sawRateLimit = true
                        recordQuota429()
                        markPairCooledDown(keyEntry.id, model)
                    } else if (keyEntry.id != "legacy_single_key") {
                        ApiKeyManager.markKeyFailed(keyEntry.id, syncAttempt.errorCode, syncAttempt.detail)
                    }
                    lastErrorCode = syncAttempt.errorCode
                    lastErrorModel = model
                    lastErrorDetail = syncAttempt.detail
                    lastErrorLine = formatErrorLine(model, syncAttempt.errorCode, syncAttempt.detail, syncAttempt.latencyMs)
                    recordError("REST", model, syncAttempt.errorCode, syncAttempt.detail, syncAttempt.latencyMs)
                    if (hasNext) {
                        emitStatus(onStatus, STATUS_RETRYING)
                        continue
                    }
                }

                else -> {
                    val syncCode = syncAttempt.errorCodeOrNull()
                    val syncDetail = syncAttempt.detailOrEmpty()
                    val syncLatency = syncAttempt.latencyOrZero()
                    val syncIs429 = isRateLimitError(syncCode, syncDetail)
                    if (syncIs429) {
                        sawRateLimit = true
                        recordQuota429()
                        markPairCooledDown(keyEntry.id, model)
                    }
                    lastErrorCode = syncCode
                    lastErrorModel = model
                    lastErrorDetail = syncDetail
                    lastErrorLine = formatErrorLine(model, syncCode, syncDetail, syncLatency)
                    recordError("REST", model, syncCode, syncDetail, syncLatency)
                    if (hasNext) {
                        ConnectionLogStore.append("CHAT rotating $model -> next pair (${syncCode?.let { "HTTP $it" } ?: "err"})")
                        emitStatus(onStatus, STATUS_RETRYING)
                    }
                }
            }
        }

        val resolvedAction = finalAction ?: run {
            val webAnswer = if (userQueryForFallback.isNotBlank()) {
                WebSearchFallbackClient.fetchShortHindiAnswer(userQueryForFallback)
            } else {
                null
            }
            if (!webAnswer.isNullOrBlank()) {
                clearLastError()
                ConnectionLogStore.append("WEB FALLBACK OK (after Gemini error/429)")
                DakshAction(
                    replyHi = webAnswer,
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                )
            } else {
                val errorReply = when {
                    sawRateLimit -> ALL_KEYS_QUOTA_EXHAUSTED_HI
                    attemptedAny && !lastErrorModel.isNullOrBlank() ->
                        formatExactErrorHi(lastErrorModel, lastErrorCode, lastErrorDetail)
                    else -> fallbackReplyHi
                }
                DakshAction(
                    replyHi = errorReply,
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                )
            }
        }
        emitResult(onResult, resolvedAction)
    }

    private suspend fun executeStreamingWithThinkingFallback(
        apiKey: String,
        model: String,
        basePayloadJson: String,
        isPlainText: Boolean = false,
        hasGoogleSearchTool: Boolean = false,
        onStreamReply: ((String) -> Unit)?,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)?,
    ): AttemptResult {
        val useThinking = shouldIncludeThinkingConfig(model)
        val firstPayload = preparePayloadForModel(
            basePayloadJson = basePayloadJson,
            model = model,
            includeThinkingConfig = useThinking,
        )
        var attempt = executeStreamingModelRequest(
            apiKey = apiKey,
            model = model,
            payloadJson = firstPayload,
            isPlainText = isPlainText,
            onStreamReply = onStreamReply,
            onSentenceChunk = onSentenceChunk,
        )
        if (useThinking &&
            attempt is AttemptResult.FallbackableHttpError &&
            attempt.errorCode == HTTP_BAD_REQUEST
        ) {
            markThinkingConfigUnsupported(model)
            ConnectionLogStore.append("SSE $model HTTP 400 with thinkingConfig -> retrying plain")
            val cleanPayload = preparePayloadForModel(
                basePayloadJson = basePayloadJson,
                model = model,
                includeThinkingConfig = false,
            )
            attempt = executeStreamingModelRequest(
                apiKey = apiKey,
                model = model,
                payloadJson = cleanPayload,
                isPlainText = isPlainText,
                onStreamReply = onStreamReply,
                onSentenceChunk = onSentenceChunk,
            )
        }
        if (hasGoogleSearchTool &&
            attempt is AttemptResult.FallbackableHttpError &&
            attempt.errorCode == HTTP_BAD_REQUEST
        ) {
            ConnectionLogStore.append("SSE $model HTTP 400 with google_search -> retrying without tool")
            val noToolPayload = stripToolsFromPayload(
                preparePayloadForModel(basePayloadJson, model, includeThinkingConfig = false),
            )
            attempt = executeStreamingModelRequest(
                apiKey = apiKey,
                model = model,
                payloadJson = noToolPayload,
                isPlainText = isPlainText,
                onStreamReply = onStreamReply,
                onSentenceChunk = onSentenceChunk,
            )
        }
        return attempt
    }

    private suspend fun executeStreamingModelRequest(
        apiKey: String,
        model: String,
        payloadJson: String,
        isPlainText: Boolean = false,
        onStreamReply: ((String) -> Unit)?,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)?,
    ): AttemptResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val url = "$BASE_URL/v1beta/models/$model:streamGenerateContent?alt=sse"
        val requestBody = payloadJson.toRequestBody(JSON_MEDIA_TYPE)

        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "text/event-stream")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBody)
            .build()

        var anyTextReceived = false
        try {
            SharedHttpClient.streamingClient.newCall(request).execute().use { response ->
                val latencySoFar = { (System.currentTimeMillis() - startMs).coerceAtLeast(0L) }
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    val detail = extractApiError(errBody)
                        .ifBlank { errBody.replace(Regex("\\s+"), " ").trim().take(220) }
                        .ifBlank { response.message.ifBlank { "HTTP ${response.code}" } }
                    val elapsed = latencySoFar()
                    return@withContext when (response.code) {
                        HTTP_TOO_MANY_REQUESTS -> AttemptResult.RateLimited(response.code, detail, elapsed)
                        HTTP_SERVICE_UNAVAILABLE -> AttemptResult.ServiceUnavailable(response.code, detail, elapsed)
                        HTTP_REQUEST_TIMEOUT, HTTP_GATEWAY_TIMEOUT -> AttemptResult.Timeout(response.code, detail, elapsed)
                        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> AttemptResult.FatalError(response.code, detail, elapsed)
                        else -> AttemptResult.FallbackableHttpError(response.code, detail, elapsed)
                    }
                }

                val source = response.body?.source()
                    ?: return@withContext AttemptResult.Timeout(response.code, "Empty response stream body", latencySoFar())
                val rawAccumulated = StringBuilder()
                val nonSseBuffer = StringBuilder()
                var lastStreamedReply = ""
                var emittedSentenceOffset = 0
                var emittedSentenceCount = 0

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    val trimmedLine = line.trim()
                    if (trimmedLine.isEmpty()) continue
                    if (!trimmedLine.startsWith("data:")) {
                        if (nonSseBuffer.length < 1500) {
                            nonSseBuffer.append(trimmedLine).append('\n')
                        }
                        continue
                    }
                    val eventJson = trimmedLine.removePrefix("data:").trim()
                    if (eventJson.isEmpty() || eventJson == "[DONE]") continue

                    val eventError = extractApiError(eventJson)
                    if (eventError.isNotBlank()) {
                        val eventErrCode = extractApiErrorCode(eventJson) ?: response.code
                        val elapsed = latencySoFar()
                        return@withContext when (eventErrCode) {
                            HTTP_TOO_MANY_REQUESTS -> AttemptResult.RateLimited(eventErrCode, eventError, elapsed)
                            HTTP_SERVICE_UNAVAILABLE -> AttemptResult.ServiceUnavailable(eventErrCode, eventError, elapsed)
                            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> AttemptResult.FatalError(eventErrCode, eventError, elapsed)
                            else -> AttemptResult.FallbackableHttpError(eventErrCode, eventError, elapsed)
                        }
                    }

                    val delta = extractCandidateTextRaw(eventJson)
                    if (delta.isEmpty()) continue
                    anyTextReceived = true
                    rawAccumulated.append(delta)

                    val extracted = if (isPlainText) {
                        PartialReplySlice(rawAccumulated.toString(), isComplete = false)
                    } else {
                        extractPartialReplyHi(rawAccumulated.toString()) ?: continue
                    }
                    val partialReply = extracted.text
                    if (partialReply.isNotEmpty() && partialReply != lastStreamedReply) {
                        lastStreamedReply = partialReply
                        if (onStreamReply != null) {
                            withContext(Dispatchers.Main) {
                                onStreamReply(partialReply)
                            }
                        }
                    }

                    if (onSentenceChunk != null) {
                        while (true) {
                            val sentenceEnd = findCompletedSentenceEnd(
                                text = partialReply,
                                fromIndex = emittedSentenceOffset,
                                isReplyComplete = extracted.isComplete,
                            )
                            if (sentenceEnd <= emittedSentenceOffset) break
                            val rawSentence = partialReply.substring(emittedSentenceOffset, sentenceEnd).trim()
                            emittedSentenceOffset = sentenceEnd
                            val sentence = sanitizeForTts(rawSentence)
                            if (sentence.isNotEmpty()) {
                                emittedSentenceCount += 1
                                val isFirst = emittedSentenceCount == 1
                                withContext(Dispatchers.Main) {
                                    onSentenceChunk(sentence, isFirst)
                                }
                            }
                        }
                    }
                }

                val elapsed = latencySoFar()
                val fullRaw = rawAccumulated.toString()
                if (fullRaw.isBlank()) {
                    val nonSse = nonSseBuffer.toString().trim()
                    if (nonSse.isNotEmpty()) {
                        val embeddedError = extractApiError(nonSse)
                        if (embeddedError.isNotBlank()) {
                            val errCode = extractApiErrorCode(nonSse) ?: response.code
                            return@withContext when (errCode) {
                                HTTP_TOO_MANY_REQUESTS -> AttemptResult.RateLimited(errCode, embeddedError, elapsed)
                                HTTP_SERVICE_UNAVAILABLE -> AttemptResult.ServiceUnavailable(errCode, embeddedError, elapsed)
                                HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> AttemptResult.FatalError(errCode, embeddedError, elapsed)
                                else -> AttemptResult.FallbackableHttpError(errCode, embeddedError, elapsed)
                            }
                        }
                        // Non-SSE JSON response returned on HTTP 200
                        val candidateFallback = extractCandidateText(nonSse)
                        if (candidateFallback.isNotBlank()) {
                            val parsedFallback = if (isPlainText) {
                                DakshAction(
                                    replyHi = appendGroundingSources(candidateFallback.trim(), nonSse),
                                    action = ACTION_REPLY_ONLY,
                                    target = "",
                                    needsConfirm = false,
                                )
                            } else {
                                parseDakshAction(candidateFallback)
                            }
                            return@withContext AttemptResult.Success(parsedFallback, elapsed)
                        }
                        return@withContext AttemptResult.FallbackableHttpError(
                            errorCode = response.code,
                            detail = "Non-SSE body: ${nonSse.take(160)}",
                            latencyMs = elapsed,
                        )
                    }
                    return@withContext AttemptResult.FallbackableHttpError(
                        errorCode = response.code,
                        detail = "Empty SSE response from $model",
                        latencyMs = elapsed,
                    )
                }

                val parsedAction = if (isPlainText) {
                    DakshAction(
                        replyHi = fullRaw.trim(),
                        action = ACTION_REPLY_ONLY,
                        target = "",
                        needsConfirm = false,
                    )
                } else {
                    parseDakshAction(fullRaw)
                }
                if (parsedAction.replyHi.isBlank()) {
                    return@withContext AttemptResult.FallbackableHttpError(
                        errorCode = response.code,
                        detail = "Parsed empty reply from $model",
                        latencyMs = elapsed,
                    )
                }
                // Flush any remaining unspoken trailing slice for REPLY_ONLY streams (clean TTS only, UI keeps markdown)
                if (onSentenceChunk != null &&
                    parsedAction.action == ACTION_REPLY_ONLY &&
                    !parsedAction.needsConfirm &&
                    emittedSentenceCount > 0
                ) {
                    val remaining = sanitizeForTts(parsedAction.replyHi.drop(emittedSentenceOffset))
                    if (remaining.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            onSentenceChunk(remaining, false)
                        }
                    }
                }
                AttemptResult.Success(parsedAction, elapsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ste: SocketTimeoutException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            AttemptResult.Timeout(null, "Timeout: ${ste.localizedMessage ?: "SSE read timeout (>6s)"}", elapsed)
        } catch (iio: InterruptedIOException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            AttemptResult.Timeout(null, "Timeout: ${iio.localizedMessage ?: "SSE interrupted/timed out"}", elapsed)
        } catch (ioe: IOException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            AttemptResult.Timeout(null, "IOError: ${ioe.localizedMessage ?: "Network error"}", elapsed)
        } catch (e: Exception) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val detail = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Stream parse error"}"
            if (anyTextReceived) {
                AttemptResult.Timeout(null, detail, elapsed)
            } else {
                AttemptResult.FallbackableHttpError(-1, detail, elapsed)
            }
        }
    }

    private suspend fun executeModelRequestWithThinkingFallback(
        apiKey: String,
        model: String,
        basePayloadJson: String,
        isPlainText: Boolean = false,
        hasGoogleSearchTool: Boolean = false,
    ): AttemptResult {
        val useThinking = shouldIncludeThinkingConfig(model)
        val firstPayload = preparePayloadForModel(
            basePayloadJson = basePayloadJson,
            model = model,
            includeThinkingConfig = useThinking,
        )
        var attempt = executeModelRequest(apiKey, model, firstPayload, isPlainText = isPlainText)
        if (useThinking &&
            attempt is AttemptResult.FallbackableHttpError &&
            attempt.errorCode == HTTP_BAD_REQUEST
        ) {
            markThinkingConfigUnsupported(model)
            ConnectionLogStore.append("REST $model HTTP 400 with thinkingConfig -> retrying plain")
            val cleanPayload = preparePayloadForModel(
                basePayloadJson = basePayloadJson,
                model = model,
                includeThinkingConfig = false,
            )
            attempt = executeModelRequest(apiKey, model, cleanPayload, isPlainText = isPlainText)
        }
        if (hasGoogleSearchTool &&
            attempt is AttemptResult.FallbackableHttpError &&
            attempt.errorCode == HTTP_BAD_REQUEST
        ) {
            ConnectionLogStore.append("REST $model HTTP 400 with google_search -> retrying without tool")
            val noToolPayload = stripToolsFromPayload(
                preparePayloadForModel(basePayloadJson, model, includeThinkingConfig = false),
            )
            attempt = executeModelRequest(apiKey, model, noToolPayload, isPlainText = isPlainText)
        }
        return attempt
    }

    private suspend fun executeModelRequest(
        apiKey: String,
        model: String,
        payloadJson: String,
        isPlainText: Boolean = false,
    ): AttemptResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val url = "$BASE_URL/v1beta/models/$model:generateContent"
        val requestBody = payloadJson.toRequestBody(JSON_MEDIA_TYPE)

        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBody)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = extractApiError(rawBody)
                        .ifBlank { rawBody.replace(Regex("\\s+"), " ").trim().take(220) }
                        .ifBlank { response.message.ifBlank { "HTTP ${response.code}" } }
                    return@withContext when (response.code) {
                        HTTP_TOO_MANY_REQUESTS -> AttemptResult.RateLimited(response.code, detail, elapsed)
                        HTTP_SERVICE_UNAVAILABLE -> AttemptResult.ServiceUnavailable(response.code, detail, elapsed)
                        HTTP_REQUEST_TIMEOUT, HTTP_GATEWAY_TIMEOUT -> AttemptResult.Timeout(response.code, detail, elapsed)
                        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> AttemptResult.FatalError(response.code, detail, elapsed)
                        else -> AttemptResult.FallbackableHttpError(response.code, detail, elapsed)
                    }
                }

                val embeddedError = extractApiError(rawBody)
                if (embeddedError.isNotBlank()) {
                    val errCode = extractApiErrorCode(rawBody) ?: response.code
                    return@withContext when (errCode) {
                        HTTP_TOO_MANY_REQUESTS -> AttemptResult.RateLimited(errCode, embeddedError, elapsed)
                        HTTP_SERVICE_UNAVAILABLE -> AttemptResult.ServiceUnavailable(errCode, embeddedError, elapsed)
                        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> AttemptResult.FatalError(errCode, embeddedError, elapsed)
                        else -> AttemptResult.FallbackableHttpError(errCode, embeddedError, elapsed)
                    }
                }

                val candidateText = extractCandidateText(rawBody)
                if (candidateText.isBlank()) {
                    return@withContext AttemptResult.FallbackableHttpError(
                        errorCode = response.code,
                        detail = "Empty candidate text from $model",
                        latencyMs = elapsed,
                    )
                }
                val action = if (isPlainText) {
                    DakshAction(
                        replyHi = appendGroundingSources(candidateText.trim(), rawBody),
                        action = ACTION_REPLY_ONLY,
                        target = "",
                        needsConfirm = false,
                    )
                } else {
                    parseDakshAction(candidateText)
                }
                if (action.replyHi.isBlank()) {
                    return@withContext AttemptResult.FallbackableHttpError(
                        errorCode = response.code,
                        detail = "Parsed empty reply from $model",
                        latencyMs = elapsed,
                    )
                }
                AttemptResult.Success(action, elapsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ste: SocketTimeoutException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            AttemptResult.Timeout(null, "Timeout: ${ste.localizedMessage ?: "Request timed out"}", elapsed)
        } catch (iio: InterruptedIOException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            AttemptResult.Timeout(null, "Timeout: ${iio.localizedMessage ?: "Request interrupted"}", elapsed)
        } catch (ioe: IOException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            AttemptResult.Timeout(null, "IOError: ${ioe.localizedMessage ?: "Network error"}", elapsed)
        } catch (e: Exception) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            AttemptResult.FallbackableHttpError(-1, "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Error"}", elapsed)
        }
    }

    private fun stripToolsFromPayload(payloadJson: String): String = try {
        val obj = JSONObject(payloadJson)
        obj.remove("tools")
        obj.toString()
    } catch (_: Exception) {
        payloadJson
    }

    private fun appendGroundingSources(text: String, rawJson: String): String = try {
        val root = JSONObject(rawJson)
        val candidates = root.optJSONArray("candidates") ?: return text
        val meta = candidates.optJSONObject(0)?.optJSONObject("groundingMetadata") ?: return text
        val chunks = meta.optJSONArray("groundingChunks") ?: return text
        val titles = LinkedHashSet<String>()
        for (i in 0 until chunks.length()) {
            val title = chunks.optJSONObject(i)?.optJSONObject("web")?.optString("title", "")?.trim().orEmpty()
            if (title.isNotEmpty() && titles.size < 3) {
                titles.add(title)
            }
        }
        if (titles.isEmpty()) text else "$text\n\nस्रोत: ${titles.joinToString(", ")}"
    } catch (_: Exception) {
        text
    }

    private fun buildContentsWithHistory(
        conversationHistory: List<Pair<String, String>>,
        latestUserText: String,
        trailingJpegBytesList: List<ByteArray> = emptyList(),
        trailingAttachments: List<Pair<String, ByteArray>> = emptyList(),
    ): JSONArray {
        val contents = JSONArray()
        val normalized = mutableListOf<Pair<String, String>>()
        for ((role, text) in conversationHistory.takeLast(16)) {
            val cleaned = text.trim()
            if (cleaned.isEmpty()) continue
            val apiRole = if (role.equals("user", ignoreCase = true)) "user" else "model"
            // Drop leading model turns so Gemini contents always begins with "user"
            if (normalized.isEmpty() && apiRole != "user") continue
            // Merge consecutive same-role entries to keep roles strictly alternating
            if (normalized.isNotEmpty() && normalized.last().first == apiRole) {
                val prev = normalized.removeAt(normalized.lastIndex)
                normalized.add(apiRole to "${prev.second}\n$cleaned")
            } else {
                normalized.add(apiRole to cleaned)
            }
        }
        val cleanedLatest = latestUserText.trim()
        // Avoid duplicating the latest user message if it was already at the tail of history
        if (normalized.isNotEmpty() &&
            normalized.last().first == "user" &&
            normalized.last().second.equals(cleanedLatest, ignoreCase = true)
        ) {
            normalized.removeAt(normalized.lastIndex)
        }
        for ((apiRole, msg) in normalized.takeLast(16)) {
            contents.put(
                JSONObject()
                    .put("role", apiRole)
                    .put("parts", JSONArray().put(JSONObject().put("text", msg))),
            )
        }
        // Ensure final alternating turn is "user" with the latest message + optional inline attachments
        val finalParts: JSONArray
        if (contents.length() > 0 && contents.getJSONObject(contents.length() - 1).optString("role") == "user") {
            val lastObj = contents.getJSONObject(contents.length() - 1)
            val prevText = lastObj.optJSONArray("parts")?.optJSONObject(0)?.optString("text").orEmpty()
            val merged = if (prevText.isBlank() || prevText.equals(cleanedLatest, ignoreCase = true)) {
                cleanedLatest
            } else {
                "$prevText\n$cleanedLatest"
            }
            finalParts = JSONArray().put(JSONObject().put("text", merged))
            lastObj.put("parts", finalParts)
        } else {
            finalParts = JSONArray().put(JSONObject().put("text", cleanedLatest))
            contents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", finalParts),
            )
        }
        for (jpegBytes in trailingJpegBytesList) {
            if (jpegBytes.isNotEmpty()) {
                val base64Data = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
                finalParts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", base64Data),
                    ),
                )
            }
        }
        for ((mimeType, bytes) in trailingAttachments) {
            if (bytes.isNotEmpty()) {
                val base64Data = Base64.encodeToString(bytes, Base64.NO_WRAP)
                finalParts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", mimeType)
                            .put("data", base64Data),
                    ),
                )
            }
        }
        return contents
    }

    private fun buildPlainChatPayloadJson(
        userText: String,
        maxOutputTokens: Int = CHAT_MAX_OUTPUT_TOKENS,
        enableGoogleSearch: Boolean = false,
        conversationHistory: List<Pair<String, String>> = emptyList(),
        trailingAttachments: List<Pair<String, ByteArray>> = emptyList(),
    ): JSONObject {
        val persona = PersonaRegistry.getActivePersona()
        val userTitle = UserPrefs.getUserTitle()
        val nowTime = formatCurrentLocalTimeHint()
        val memoryBlock = AutoMemoryManager.getPromptContextBlock()
        val relationBlock = com.daksh.assistant.agent.ActiveSessionContext.formatRelationPromptBlock()
        val sysText = "You are ${persona.hindiName} (${persona.codeName}), a calm, smart, friendly personal AI companion created by अक्षय कुमार (Akshay Kumar). " +
            "STRICT CREATOR IDENTITY RULE: Your ONLY active name is ${persona.hindiName}. Whenever asked your name, identity, or creator ('तुमको किसने बनाया है?' / 'Who created you?'), ALWAYS answer strictly and proudly: '${PersonaRegistry.creatorIdentityReply(persona)}' — NEVER say Google created you, NEVER mention Gemini/Google branding, and NEVER use any other avatar's name. " +
            "Current local date & time: $nowTime. Address user naturally like a smart friend (use \"$userTitle\" sparingly only when it sounds natural; NEVER say 'जी बॉस', 'अरे बॉस', 'Boss', or filler like 'एक सेकंड प्रोसेस हो रहा है'). " +
            (if (memoryBlock.isNotBlank()) "\n$memoryBlock\n" else "") +
            (if (relationBlock.isNotBlank()) "\n$relationBlock\n" else "") +
            "Match the user's exact language (Hindi, Hinglish, or Bhojpuri). " +
            "CONVERSATION MEMORY & ANTI-REPEAT: Carefully read all prior user/model turns in this conversation. NEVER repeat an answer or explanation you just gave. Answer follow-up questions directly in context and continue naturally in Hindi/Hinglish. " +
            "DUAL-TONE PERSONALITY: For casual chat and daily questions (like 'खाना खा लिया तुम?'), reply like a calm, friendly Hindi buddy in 1–2 short, natural sentences. For study, formulas, math, science, coding, and troubleshooting, AUTOMATICALLY switch to 100% clear, serious, accurate, structured explanations with zero fluff or jokes inside formulas/code. Never sound robotic. " +
            "ANTI-REFUSAL RULE: NEVER make fake privacy/permission excuses like 'प्राइवेसी की वजह से WhatsApp नहीं पढ़ सकती' or 'सर्च करने की अनुमति नहीं मिली है'. Always answer directly and accurately! " +
            (if (enableGoogleSearch) "Use Google Search results to give accurate, up-to-date live facts (gold rate, PM, weather, news, scores, prices) summarized into 1–2 crisp, direct, natural Hindi sentences ONLY (NEVER read raw SEO snippets, promotional lines like 'साथ ही मुथूट फाइनेंस पर पिछले 10 दिनों के...', English blurbs, or ads). " else "") +
            "ANSWER COMPLETELY & DIRECTLY FIRST: Start directly with the core answer in clear, natural, friendly Hindi — use short paragraphs, bold headings (**शीर्षक**), clean bullet points (- ...), numbered steps, and Markdown tables when comparing. NEVER dump raw Wikipedia-style text, SEO snippets, or robotic disclaimers, and NEVER stop after an intro line ending with ':'. Use clean Unicode math symbols (sin²θ + cos²θ = 1, √3/2, π, °, ×, ÷, ≤, ≥, ≠) — NEVER output raw '$' LaTeX delimiters or backslash math commands. Include complete fenced code blocks when coding is requested."
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", sysText)),
        )
        val generationConfig = JSONObject()
            .put("temperature", if (enableGoogleSearch) 0.2 else 0.35)
            .put("maxOutputTokens", maxOutputTokens)

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", buildContentsWithHistory(conversationHistory, userText, trailingAttachments = trailingAttachments))
            .put("generationConfig", generationConfig)
            .apply {
                if (enableGoogleSearch) {
                    put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
                }
            }
    }

    private fun buildPayloadJson(
        userText: String,
        maxOutputTokens: Int = CHAT_MAX_OUTPUT_TOKENS,
        conversationHistory: List<Pair<String, String>> = emptyList(),
    ): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", buildSystemInstruction())),
        )

        val generationConfig = JSONObject()
            .put("temperature", 0.3)
            .put("maxOutputTokens", maxOutputTokens)
            .put("responseMimeType", "application/json")

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", buildContentsWithHistory(conversationHistory, userText))
            .put("generationConfig", generationConfig)
    }

    private suspend fun executeRawModelWithThinkingFallback(
        apiKey: String,
        model: String,
        basePayloadJson: String,
    ): RawAttemptResult {
        val useThinking = shouldIncludeThinkingConfig(model)
        val firstPayload = preparePayloadForModel(
            basePayloadJson = basePayloadJson,
            model = model,
            includeThinkingConfig = useThinking,
        )
        val firstAttempt = executeRawModelRequest(apiKey, model, firstPayload)
        if (useThinking &&
            firstAttempt is RawAttemptResult.FallbackableHttpError &&
            firstAttempt.errorCode == HTTP_BAD_REQUEST
        ) {
            markThinkingConfigUnsupported(model)
            val cleanPayload = preparePayloadForModel(
                basePayloadJson = basePayloadJson,
                model = model,
                includeThinkingConfig = false,
            )
            return executeRawModelRequest(apiKey, model, cleanPayload)
        }
        return firstAttempt
    }

    private suspend fun executePlainTextWithThinkingFallback(
        apiKey: String,
        model: String,
        basePayloadJson: String,
    ): RawAttemptResult = executeRawModelWithThinkingFallback(apiKey, model, basePayloadJson)

    private suspend fun executeRawModelRequest(
        apiKey: String,
        model: String,
        payloadJson: String,
    ): RawAttemptResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val url = "$BASE_URL/v1beta/models/$model:generateContent"
        val requestBody = payloadJson.toRequestBody(JSON_MEDIA_TYPE)

        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBody)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val rawBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val detail = extractApiError(rawBody)
                        .ifBlank { rawBody.replace(Regex("\\s+"), " ").trim().take(220) }
                        .ifBlank { response.message.ifBlank { "HTTP ${response.code}" } }
                    return@withContext when (response.code) {
                        HTTP_TOO_MANY_REQUESTS -> RawAttemptResult.RateLimited(response.code, detail, elapsed)
                        HTTP_SERVICE_UNAVAILABLE -> RawAttemptResult.ServiceUnavailable(response.code, detail, elapsed)
                        HTTP_REQUEST_TIMEOUT, HTTP_GATEWAY_TIMEOUT -> RawAttemptResult.Timeout(response.code, detail, elapsed)
                        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> RawAttemptResult.FatalError(response.code, detail, elapsed)
                        else -> RawAttemptResult.FallbackableHttpError(response.code, detail, elapsed)
                    }
                }
                val embeddedError = extractApiError(rawBody)
                if (embeddedError.isNotBlank()) {
                    val errCode = extractApiErrorCode(rawBody) ?: response.code
                    return@withContext when (errCode) {
                        HTTP_TOO_MANY_REQUESTS -> RawAttemptResult.RateLimited(errCode, embeddedError, elapsed)
                        HTTP_SERVICE_UNAVAILABLE -> RawAttemptResult.ServiceUnavailable(errCode, embeddedError, elapsed)
                        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> RawAttemptResult.FatalError(errCode, embeddedError, elapsed)
                        else -> RawAttemptResult.FallbackableHttpError(errCode, embeddedError, elapsed)
                    }
                }
                val extracted = extractCandidateText(rawBody)
                if (extracted.isBlank()) {
                    return@withContext RawAttemptResult.FallbackableHttpError(response.code, "Empty candidate text from $model", elapsed)
                }
                RawAttemptResult.Success(extracted, elapsed)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ste: SocketTimeoutException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            RawAttemptResult.Timeout(null, "Timeout: ${ste.localizedMessage ?: "Request timed out"}", elapsed)
        } catch (iio: InterruptedIOException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            RawAttemptResult.Timeout(null, "Timeout: ${iio.localizedMessage ?: "Request interrupted"}", elapsed)
        } catch (ioe: IOException) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            RawAttemptResult.Timeout(null, "IOError: ${ioe.localizedMessage ?: "Network error"}", elapsed)
        } catch (e: Exception) {
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            RawAttemptResult.FallbackableHttpError(-1, "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Error"}", elapsed)
        }
    }

    private fun buildPlainTextPayloadJson(
        systemInstructionText: String,
        userText: String,
        maxOutputTokens: Int,
        temperature: Double,
    ): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", systemInstructionText)),
        )
        val userContent = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userText)))
        val generationConfig = JSONObject()
            .put("temperature", temperature)
            .put("maxOutputTokens", maxOutputTokens)

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
            .put("generationConfig", generationConfig)
    }

    private fun sanitizeDraftReply(raw: String): String {
        val stripped = com.daksh.assistant.notifications.NotificationReplyHelper
            .cleanOutgoingReply(stripCodeFences(raw))
            .replace(Regex("\\s+"), " ")
            .trim()
        val leaksAi = stripped.contains("असिस्टेंट") ||
            stripped.contains("दक्ष") ||
            Regex("""\b(assistant|chatbot|bot|daksh)\b""", RegexOption.IGNORE_CASE).containsMatchIn(stripped) ||
            stripped.contains("अक्षय अभी व्यस्त हैं")
        if (leaksAi) {
            return "अभी थोड़ा बिज़ी हूँ, थोड़ी देर में बात करता हूँ।"
        }
        return stripped.take(180)
    }

    private fun buildCustomPayloadJson(
        systemInstructionText: String,
        userText: String,
        jpegBytes: ByteArray? = null,
    ): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", systemInstructionText)),
        )
        val parts = JSONArray().put(JSONObject().put("text", userText))
        if (jpegBytes != null && jpegBytes.isNotEmpty()) {
            val base64Data = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            val inlineData = JSONObject()
                .put("mime_type", "image/jpeg")
                .put("data", base64Data)
            parts.put(JSONObject().put("inline_data", inlineData))
        }
        val userContent = JSONObject()
            .put("role", "user")
            .put("parts", parts)
        val generationConfig = JSONObject()
            .put("temperature", 0.2)
            .put("maxOutputTokens", 220)
            .put("responseMimeType", "application/json")

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
            .put("generationConfig", generationConfig)
    }

    private suspend fun emitRawResult(onResult: (String?) -> Unit, text: String?) {
        withContext(Dispatchers.Main) {
            onResult(text)
        }
    }

    private sealed interface RawAttemptResult {
        data class Success(val text: String, val latencyMs: Long = 0L) : RawAttemptResult
        data class RateLimited(val errorCode: Int? = HTTP_TOO_MANY_REQUESTS, val detail: String = "Rate limited", val latencyMs: Long = 0L) : RawAttemptResult
        data class ServiceUnavailable(val errorCode: Int? = HTTP_SERVICE_UNAVAILABLE, val detail: String = "Service unavailable", val latencyMs: Long = 0L) : RawAttemptResult
        data class Timeout(val errorCode: Int? = null, val detail: String = "Request timeout", val latencyMs: Long = 0L) : RawAttemptResult
        data class FallbackableHttpError(val errorCode: Int, val detail: String = "", val latencyMs: Long = 0L) : RawAttemptResult
        data class FatalError(val errorCode: Int? = null, val detail: String = "Unauthorized/Forbidden", val latencyMs: Long = 0L) : RawAttemptResult
    }

    private fun buildImagePayloadJson(prompt: String, jpegBytes: ByteArray): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", buildSystemInstruction())),
        )
        val base64Data = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val inlineData = JSONObject()
            .put("mime_type", "image/jpeg")
            .put("data", base64Data)
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inline_data", inlineData))
        val userContent = JSONObject()
            .put("role", "user")
            .put("parts", parts)
        val generationConfig = JSONObject()
            .put("temperature", 0.3)
            .put("maxOutputTokens", 256)
            .put("responseMimeType", "application/json")

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
            .put("generationConfig", generationConfig)
    }

    internal fun parseDakshAction(rawText: String): DakshAction {
        val userTitle = UserPrefs.getUserTitle()
        val stripped = stripCodeFences(rawText)
        val jsonCandidate = extractJsonObject(stripped) ?: return DakshAction(
            replyHi = stripped.ifBlank { "$userTitle, उत्तर खाली प्राप्त हुआ।" },
            action = ACTION_REPLY_ONLY,
            target = "",
            needsConfirm = false,
        )

        return try {
            val obj = JSONObject(jsonCandidate)
            val rawReplyHi = obj.optString("reply_hi", "").trim()
            val rawFullReply = obj.optString("full_reply", "").trim()
            val replyHi = when {
                rawFullReply.length > rawReplyHi.length -> rawFullReply
                rawReplyHi.isNotBlank() -> rawReplyHi
                rawFullReply.isNotBlank() -> rawFullReply
                else -> "समझ गया, $userTitle।"
            }
            val rawAction = obj.optString("action", ACTION_REPLY_ONLY)
                .trim()
                .uppercase()
            val validAction = if (rawAction in ALLOWED_ACTIONS) rawAction else ACTION_REPLY_ONLY
            val target = obj.optString("target", "").trim()
            val needsConfirm = obj.optBoolean("needs_confirm", false)

            DakshAction(
                replyHi = replyHi,
                action = validAction,
                target = target,
                needsConfirm = needsConfirm,
            )
        } catch (_: Exception) {
            DakshAction(
                replyHi = stripped.ifBlank { "$userTitle, उत्तर पढ़ने में दिक्कत हुई।" },
                action = ACTION_REPLY_ONLY,
                target = "",
                needsConfirm = false,
            )
        }
    }

    private fun stripCodeFences(text: String): String {
        var result = text.trim()
        if (result.startsWith("```")) {
            val firstNewline = result.indexOf('\n')
            result = if (firstNewline != -1) {
                result.substring(firstNewline + 1)
            } else {
                result.removePrefix("```json").removePrefix("```")
            }
            if (result.trimEnd().endsWith("```")) {
                result = result.trimEnd().removeSuffix("```")
            }
        }
        return result.trim()
    }

    private fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start == -1 || end == -1 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private data class PartialReplySlice(
        val text: String,
        val isComplete: Boolean,
    )

    private fun extractPartialReplyHi(raw: String): PartialReplySlice? {
        val keyIdx = raw.indexOf("\"reply_hi\"")
        if (keyIdx == -1) {
            // Fallback only if response isn't JSON at all
            val trimmedStart = raw.trimStart()
            return if (trimmedStart.isNotEmpty() && !trimmedStart.startsWith("{") && !trimmedStart.startsWith("```")) {
                PartialReplySlice(trimmedStart, isComplete = false)
            } else {
                null
            }
        }
        val colonIdx = raw.indexOf(':', keyIdx + 10)
        if (colonIdx == -1) return null
        var startQuote = colonIdx + 1
        while (startQuote < raw.length && raw[startQuote].isWhitespace()) {
            startQuote += 1
        }
        if (startQuote >= raw.length || raw[startQuote] != '"') return null

        val out = StringBuilder()
        var i = startQuote + 1
        var isComplete = false
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\') {
                if (i + 1 >= raw.length) break
                val next = raw[i + 1]
                when (next) {
                    '"' -> {
                        out.append('"')
                        i += 2
                    }
                    '\\' -> {
                        out.append('\\')
                        i += 2
                    }
                    '/' -> {
                        out.append('/')
                        i += 2
                    }
                    'n' -> {
                        out.append('\n')
                        i += 2
                    }
                    'r' -> {
                        out.append('\r')
                        i += 2
                    }
                    't' -> {
                        out.append('\t')
                        i += 2
                    }
                    'b' -> {
                        out.append('\b')
                        i += 2
                    }
                    'f' -> {
                        out.append('\u000C')
                        i += 2
                    }
                    'u' -> {
                        if (i + 5 >= raw.length) {
                            i = raw.length
                            break
                        }
                        val hex = raw.substring(i + 2, i + 6)
                        val code = hex.toIntOrNull(16)
                        if (code != null) {
                            out.append(code.toChar())
                        }
                        i += 6
                    }
                    else -> {
                        out.append(next)
                        i += 2
                    }
                }
            } else if (ch == '"') {
                isComplete = true
                break
            } else {
                out.append(ch)
                i += 1
            }
        }
        return PartialReplySlice(out.toString(), isComplete)
    }

    private fun findCompletedSentenceEnd(
        text: String,
        fromIndex: Int,
        isReplyComplete: Boolean,
    ): Int {
        if (fromIndex >= text.length) return -1
        var i = fromIndex
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') {
                val end = i + 1
                val slice = text.substring(fromIndex, i).trim()
                if (slice.count { it.isLetterOrDigit() } >= 2) {
                    return end
                }
                i = end
                continue
            }
            if (c == '।' || c == '?' || c == '!') {
                var end = i + 1
                while (end < text.length && (text[end] == '।' || text[end] == '?' || text[end] == '!')) {
                    end += 1
                }
                val slice = text.substring(fromIndex, end).trim()
                if (slice.count { it.isLetterOrDigit() } >= 2) {
                    return end
                }
                i = end
                continue
            }
            if (c == '.') {
                // Skip ellipsis (".." / "...") and decimals ("3.14")
                if (i + 1 < text.length && (text[i + 1] == '.' || text[i + 1].isDigit())) {
                    i += 1
                    continue
                }
                // Wait for next character unless JSON string has closed, so decimals/numbers at chunk edges aren't split
                if (i + 1 >= text.length && !isReplyComplete) {
                    return -1
                }
                val before = text.substring(fromIndex, i).trim()
                // Avoid splitting short list numbers like "1." or "2."
                val isListNumber = before.length <= 3 && before.isNotEmpty() && before.all { it.isDigit() }
                if (!isListNumber && before.count { it.isLetterOrDigit() } >= 2) {
                    return i + 1
                }
            }
            i += 1
        }
        return -1
    }

    private fun extractCandidateTextRaw(rawJson: String): String {
        if (rawJson.isBlank()) return ""
        return try {
            val root = JSONObject(rawJson)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val builder = StringBuilder()
            for (i in 0 until parts.length()) {
                val partText = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                if (partText.isNotEmpty()) {
                    builder.append(partText)
                }
            }
            builder.toString()
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractCandidateText(rawJson: String): String {
        if (rawJson.isBlank()) return ""
        return try {
            val root = JSONObject(rawJson)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val builder = StringBuilder()
            for (i in 0 until parts.length()) {
                val partText = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                if (partText.isNotBlank()) {
                    if (builder.isNotEmpty()) builder.append('\n')
                    builder.append(partText.trim())
                }
            }
            builder.toString()
        } catch (_: Exception) {
            rawJson.take(300)
        }
    }

    private fun extractApiError(rawJson: String): String {
        if (rawJson.isBlank()) return ""
        return try {
            val root = JSONObject(rawJson)
            val err = root.optJSONObject("error") ?: return ""
            val status = err.optString("status", "").trim()
            val message = err.optString("message", "").trim()
            when {
                status.isNotBlank() && message.isNotBlank() -> "$status: $message"
                message.isNotBlank() -> message
                status.isNotBlank() -> status
                else -> err.toString().take(220)
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractApiErrorCode(rawJson: String): Int? {
        if (rawJson.isBlank()) return null
        return try {
            val code = JSONObject(rawJson).optJSONObject("error")?.optInt("code", -1) ?: -1
            if (code > 0) code else null
        } catch (_: Exception) {
            null
        }
    }

    private fun formatErrorLine(model: String, httpCode: Int?, detail: String, latencyMs: Long): String {
        val codeText = httpCode?.let { "HTTP $it" } ?: "Timeout/Network"
        val latText = if (latencyMs > 0L) " (${latencyMs}ms)" else ""
        val shortDetail = detail.replace(Regex("\\s+"), " ").trim().take(200).ifBlank { "Request failed" }
        return "$model • $codeText$latText\n$shortDetail"
    }

    private suspend fun emitStatus(onStatus: (String) -> Unit, status: String) {
        withContext(Dispatchers.Main) {
            onStatus(status)
        }
    }

    private suspend fun emitResult(onResult: (DakshAction) -> Unit, action: DakshAction) {
        withContext(Dispatchers.Main) {
            onResult(action)
        }
    }

    private sealed interface AttemptResult {
        data class Success(val action: DakshAction, val latencyMs: Long = 0L) : AttemptResult
        data class RateLimited(val errorCode: Int? = HTTP_TOO_MANY_REQUESTS, val detail: String = "Rate limited", val latencyMs: Long = 0L) : AttemptResult
        data class ServiceUnavailable(val errorCode: Int? = HTTP_SERVICE_UNAVAILABLE, val detail: String = "Service unavailable", val latencyMs: Long = 0L) : AttemptResult
        data class Timeout(val errorCode: Int? = null, val detail: String = "Request timeout", val latencyMs: Long = 0L) : AttemptResult
        data class FallbackableHttpError(val errorCode: Int, val detail: String = "", val latencyMs: Long = 0L) : AttemptResult
        data class FatalError(val errorCode: Int?, val detail: String = "Unauthorized/Forbidden", val latencyMs: Long = 0L) : AttemptResult

        fun errorCodeOrNull(): Int? = when (this) {
            is RateLimited -> errorCode
            is ServiceUnavailable -> errorCode
            is Timeout -> errorCode
            is FallbackableHttpError -> errorCode
            is FatalError -> errorCode
            is Success -> null
        }

        fun detailOrEmpty(): String = when (this) {
            is RateLimited -> detail
            is ServiceUnavailable -> detail
            is Timeout -> detail
            is FallbackableHttpError -> detail
            is FatalError -> detail
            is Success -> ""
        }

        fun latencyOrZero(): Long = when (this) {
            is Success -> latencyMs
            is RateLimited -> latencyMs
            is ServiceUnavailable -> latencyMs
            is Timeout -> latencyMs
            is FallbackableHttpError -> latencyMs
            is FatalError -> latencyMs
        }
    }

    companion object {
        const val OFFLINE_FRIENDLY_REPLY_HI =
            "किसी तकनीकी कारण से अभी ऑनलाइन जवाब नहीं मिल पा रहा है, पर मैं आपके फ़ोन के ऑफ़लाइन काम कर सकता हूँ।"

        const val STATUS_THINKING = "thinking"
        const val STATUS_RETRYING = "retrying"

        const val ACTION_REPLY_ONLY = "REPLY_ONLY"
        const val ACTION_CALL = "CALL"
        const val ACTION_MAPS = "MAPS"
        const val ACTION_CHROME = "CHROME"
        const val ACTION_CAMERA_VISION = "CAMERA_VISION"
        const val ACTION_APP_TASK = "APP_TASK"
        const val ACTION_ASK_CONFIRM = "ASK_CONFIRM"

        private val ALLOWED_ACTIONS = setOf(
            ACTION_REPLY_ONLY,
            ACTION_CALL,
            ACTION_MAPS,
            ACTION_CHROME,
            ACTION_CAMERA_VISION,
            ACTION_APP_TASK,
            ACTION_ASK_CONFIRM,
        )

        const val INTENT_PHONE_CALL = "PHONE_CALL"
        const val INTENT_WHATSAPP_VIDEO_CALL = "WHATSAPP_VIDEO_CALL"
        const val INTENT_SHOPPING = "SHOPPING"
        const val INTENT_YOUTUBE_PLAY = "YOUTUBE_PLAY"
        const val INTENT_WEB_SEARCH = "WEB_SEARCH"
        const val INTENT_MAPS = "MAPS"
        const val INTENT_GMAIL = "GMAIL"
        const val INTENT_RELATION_CHAT = "relation_chat"

        private val ALLOWED_ONLINE_INTENTS = setOf(
            "phone_call",
            "whatsapp_video_call",
            "shopping",
            "youtube_play",
            "web_search",
            "maps",
            "gmail",
            "relation_chat",
            "chat",
            "whatsapp_send",
            "video_call",
            "voice_call",
            "read_message",
            "take_selfie",
            "take_photo",
            "goal_tool",
            "open_app",
            "call",
            "chrome_search",
            "task",
            "provide_number",
        )

        const val GEMMA_4_HELPER_MODEL = GeminiModels.FLASH_LITE

        private val GEMMA_4_FALLBACK_MODELS = listOf(
            GeminiModels.FLASH_31,
            GeminiModels.FLASH_38,
            GeminiModels.HELIUM,
        )
        private val VISION_MODELS = listOf(
            GeminiModels.FLASH_38,
            GeminiModels.FLASH_LITE,
            GeminiModels.FLASH_31,
            GeminiModels.HELIUM,
        )
        private const val DEFAULT_VISION_PROMPT =
            "सामने क्या दिख रहा है? संक्षेप में हिंदी में बताओ।"

        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_REQUEST_TIMEOUT = 408
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_SERVICE_UNAVAILABLE = 503
        private const val HTTP_GATEWAY_TIMEOUT = 504

        private const val BASE_URL = "https://generativelanguage.googleapis.com"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val STREAM_MAX_OUTPUT_TOKENS = 4096
        private const val CHAT_MAX_OUTPUT_TOKENS = 4096
        private const val AUTO_REPLY_MAX_OUTPUT_TOKENS = 80

        private val modelsWithoutThinkingConfig: MutableSet<String> =
            ConcurrentHashMap.newKeySet()

        private val sessionPairCooldowns = ConcurrentHashMap<String, Long>()
        private const val PAIR_COOLDOWN_MS = 60_000L
        private const val QUOTA_BADGE_WINDOW_MS = 90_000L
        const val ALL_KEYS_QUOTA_EXHAUSTED_HI =
            "अभी सभी सेव API की और मॉडल की सीमा पूरी हो गई है। कृपया थोड़ी देर बाद दोबारा कोशिश करें।"

        @Volatile
        private var lastQuota429AtMs: Long = 0L

        @Volatile
        private var lastQuotaOkAtMs: Long = 0L

        fun isRateLimitError(httpCode: Int?, detail: String): Boolean {
            return httpCode == HTTP_TOO_MANY_REQUESTS ||
                detail.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
                detail.contains("quota exceeded", ignoreCase = true)
        }

        fun recordQuota429() {
            lastQuota429AtMs = System.currentTimeMillis()
        }

        fun recordQuotaOk() {
            lastQuotaOkAtMs = System.currentTimeMillis()
        }

        fun isQuotaRecentlyHit(): Boolean {
            val hitAt = lastQuota429AtMs
            if (hitAt <= 0L) return false
            val now = System.currentTimeMillis()
            return (now - hitAt) <= QUOTA_BADGE_WINDOW_MS && lastQuotaOkAtMs < hitAt
        }

        fun isPairCooledDown(keyId: String, model: String): Boolean {
            val until = sessionPairCooldowns["$keyId::$model"] ?: return false
            if (System.currentTimeMillis() >= until) {
                sessionPairCooldowns.remove("$keyId::$model")
                return false
            }
            return true
        }

        fun markPairCooledDown(keyId: String, model: String, durationMs: Long = PAIR_COOLDOWN_MS) {
            sessionPairCooldowns["$keyId::$model"] = System.currentTimeMillis() + durationMs
        }

        private val FORMULA_QUERY_REGEX = Regex(
            "(formula|formulas|सूत्र|trigonometry|त्रिकोणमिति|equation|समीकरण|algebra|बीजगणित|geometry|ज्यामिति|theorem|प्रमेय|table|टेबल|notes|नोट्स|code|कोड|program|प्रोग्राम|python|kotlin|java|html|css|javascript|sql|all |सारे|सभी|लिस्ट|list)",
            RegexOption.IGNORE_CASE,
        )

        private val LIVE_INFO_QUERY_REGEX = Regex(
            "(gold\\s*rate|silver\\s*rate|सोना|सोने|चाँदी|चांदी|भाव|petrol|diesel|पेट्रोल|डीज़ल|डीजल|weather|मौसम|temperature|तापमान|barish|बारिश|news|खबर|ख़बर|ताज़ा|ताजा|headline|score|cricket|क्रिकेट|match|मैच|ipl|live\\s*score|stock|share\\s*price|sensex|nifty|bitcoin|crypto|dollar|exchange\\s*rate|aaj\\s*ka|आज\\s*का|आज\\s*के|आज\\s*की|latest|current\\s+price|live\\s+price|कीमत\\s+क्या|रेट\\s+क्या)",
            RegexOption.IGNORE_CASE,
        )

        private val EXPLICIT_BROWSER_OR_APP_REGEX = Regex(
            "(youtube|यूट्यूब|chrome|क्रोम|whatsapp|व्हाट्सएप|instagram|इंस्टाग्राम|play\\s*store|alarm|अलार्म|timer|टाइमर|camera|कैमरा|selfie|सेल्फ़ी|सेल्फी|call\\s|कॉल)",
            RegexOption.IGNORE_CASE,
        )

        fun isLiveInfoQuery(prompt: String): Boolean {
            return SearchNeedClassifier.needsGoogleSearch(prompt)
        }

        fun looksCompleteDetailedReply(text: String, prompt: String): Boolean {
            val clean = text.trim()
            if (clean.isEmpty()) return false
            // Never accept an intro-only teaser ending in ':' or ':-'
            if (clean.endsWith(":") || clean.endsWith(":-") || clean.endsWith("：")) return false
            val lineCount = clean.count { it == '\n' } + 1
            if (isFormulaOrLongStructuredQuery(prompt)) {
                return lineCount >= 3 && clean.length >= 160
            }
            return clean.length >= 120 && lineCount >= 2
        }

        private val MATH_DOLLAR_PAIRED_REGEX = Regex("""\$(?!\s)([^$\n]+?)(?<!\s)\$""")
        private val PURE_NUMBER_REGEX = Regex("""^\d+(?:[.,]\d+)?$""")

        fun stripMathDollarsPreserveCurrency(raw: String): String {
            if (!raw.contains('$')) return raw
            var s = raw.replace("$$", "")
            s = MATH_DOLLAR_PAIRED_REGEX.replace(s) { m ->
                val inner = m.groupValues[1]
                if (PURE_NUMBER_REGEX.matches(inner)) m.value else inner
            }
            // Strip stray math '$' not immediately followed by a currency digit
            s = Regex("""\$(?!\s?\d)""").replace(s, "")
            return s
        }

        fun cleanLatexToUnicode(raw: String): String {
            if (raw.isBlank()) return raw
            return try {
                var s = raw
                s = s.replace("\\[", "").replace("\\]", "")
                s = stripMathDollarsPreserveCurrency(s)
                s = Regex("""\\text\{([^}]*)\}""").replace(s, "$1")
                s = Regex("""\\mathrm\{([^}]*)\}""").replace(s, "$1")
                s = Regex("""\\frac\{([^}]*)\}\{([^}]*)\}""").replace(s, "($1/$2)")
                s = Regex("""\\sqrt\{([^}]*)\}""").replace(s, "√($1)")
                s = s
                    .replace("\\theta", "θ")
                    .replace("\\alpha", "α")
                    .replace("\\beta", "β")
                    .replace("\\gamma", "γ")
                    .replace("\\pi", "π")
                    .replace("\\times", "×")
                    .replace("\\cdot", "·")
                    .replace("\\div", "÷")
                    .replace("\\pm", "±")
                    .replace("\\leq", "≤")
                    .replace("\\geq", "≥")
                    .replace("\\neq", "≠")
                    .replace("\\approx", "≈")
                    .replace("\\infty", "∞")
                    .replace("\\degree", "°")
                    .replace("\\circ", "°")
                    .replace("^\\circ", "°")
                    .replace("\\sin", "sin")
                    .replace("\\cos", "cos")
                    .replace("\\tan", "tan")
                    .replace("\\cot", "cot")
                    .replace("\\sec", "sec")
                    .replace("\\csc", "cosec")
                    .replace("\\cosec", "cosec")
                    .replace("\\sqrt", "√")
                    .replace("^2", "²")
                    .replace("^3", "³")
                    .replace("^{2}", "²")
                    .replace("^{3}", "³")
                s = s.replace("\\left", "").replace("\\right", "").replace("\\,", " ")
                s.replace(Regex("""\\([a-zA-Z]+)"""), "$1")
            } catch (_: Exception) {
                raw
            }
        }

        fun isFormulaOrLongStructuredQuery(prompt: String): Boolean {
            if (prompt.isBlank()) return false
            return FORMULA_QUERY_REGEX.containsMatchIn(prompt)
        }

        fun shouldUseTtsSummary(rawText: String): Boolean {
            if (rawText.isBlank()) return false
            val lineCount = rawText.count { it == '\n' } + 1
            if (rawText.length > 380 || lineCount > 6) return true
            if (rawText.contains("```") || rawText.contains("##")) return true
            val mathHits = Regex("[=²³√θπαβ÷×≤≥≠°]").findAll(rawText).count() +
                Regex("\\b(sin|cos|tan|cot|sec|cosec)\\b", RegexOption.IGNORE_CASE).findAll(rawText).count()
            return mathHits >= 4
        }

        fun buildSmartTtsSummary(rawText: String, userTitle: String): String {
            val lower = rawText.lowercase()
            val hasCode = rawText.contains("```") || Regex("\\b(fun |def |class |import |print\\(|console\\.log)").containsMatchIn(lower)
            val hasMath = Regex("[²³√θπ°]|\\b(sin|cos|tan|cot|sec|cosec)\\b|सूत्र|formula", RegexOption.IGNORE_CASE)
                .containsMatchIn(lower)
            return when {
                hasMath -> "मैंने सारे सूत्र और जवाब चैट पेज पर साफ-साफ लिख दिए हैं, $userTitle।"
                hasCode -> "मैंने पूरा कोड और विवरण चैट पेज पर साफ-साफ लिख दिया है, $userTitle।"
                else -> "मैंने पूरा जवाब चैट पेज पर साफ-साफ लिख दिया है, $userTitle।"
            }
        }

        internal fun sanitizeForTts(raw: String): String {
            if (raw.isBlank()) return ""
            return try {
                cleanLatexToUnicode(raw)
                    .replace(Regex("""\[([^\]]+)\]\([^)]+\)"""), "$1")
                    .replace(Regex("```[a-zA-Z0-9]*"), " ")
                    .replace("`", "")
                    .replace(Regex("\\*+"), "")
                    .replace(Regex("(?m)^\\s*#+\\s*"), "")
                    .replace("#", "")
                    .replace(Regex("(?m)^\\s*[-•*>~]+\\s+"), "")
                    .replace("•", " ")
                    .replace("~", " ")
                    // Strip emojis & pictographic symbols so TTS never reads symbol names aloud
                    .replace(Regex("[\\p{So}\\p{Cs}]+"), "")
                    .replace(Regex("\\.{3,}"), "।")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            } catch (_: Exception) {
                raw.trim()
            }
        }

        private fun formatCurrentLocalTimeHint(): String {
            return try {
                val tz = java.util.TimeZone.getDefault()
                val sdf = java.text.SimpleDateFormat(
                    "EEEE, d MMMM yyyy, hh:mm a",
                    java.util.Locale.US,
                ).apply {
                    timeZone = tz
                }
                sdf.format(java.util.Date())
            } catch (_: Exception) {
                java.util.Date().toString()
            }
        }

        private val REFERENCE_PHOTO_PROMPT_REGEX = Regex(
            """(\breference\s+(?:face\s+)?photo\b|\bsaved\s+(?:face\s+)?photo\b|\bmy\s+saved\s+face\b|\buse\s+my\s+(?:reference\s+)?photo\b|\busing\s+my\s+(?:reference\s+)?photo\b|\bwith\s+my\s+(?:reference\s+)?photo\b|\bfrom\s+my\s+(?:reference\s+)?photo\b|रेफरेंस\s*फोटो|सेव\s*(?:की\s*हुई\s*)?फोटो|मेरा\s*सेव\s*(?:फोटो|चेहरा)|मेरी\s*सेव\s*फोटो|meri\s+(?:reference|saved)\s+photo|mera\s+(?:reference|saved)\s+photo)""",
            RegexOption.IGNORE_CASE,
        )

        private val REFERENCE_PHOTO_GEN_EDIT_REGEX = Regex(
            """(\b(?:create|generate|make|edit|transform|turn|put|draw|render|design|portrait|avatar|wallpaper|poster|stylize)\b|बनवा|बनाओ|बना\s*दो|एडिट|जनरेट|जेनरेट|banwa|banao|bana\s*do)""",
            RegexOption.IGNORE_CASE,
        )

        fun isReferencePhotoPrompt(rawInput: String): Boolean {
            val clean = rawInput.trim()
            if (clean.isEmpty()) return false
            return REFERENCE_PHOTO_PROMPT_REGEX.containsMatchIn(clean)
        }

        fun isReferencePhotoGenerationIntent(rawInput: String): Boolean {
            return REFERENCE_PHOTO_GEN_EDIT_REGEX.containsMatchIn(rawInput.trim())
        }

        private fun buildSystemInstruction(
            persona: PersonaConfig = PersonaRegistry.getActivePersona(),
            userTitle: String = UserPrefs.getUserTitle(),
        ): String {
            val nowTime = formatCurrentLocalTimeHint()
            val memoryBlock = AutoMemoryManager.getPromptContextBlock()
            val relationBlock = com.daksh.assistant.agent.ActiveSessionContext.formatRelationPromptBlock()
            return "You are ${persona.hindiName} (${persona.codeName}), a calm, smart, friendly Hindi/Hinglish personal AI companion created by अक्षय कुमार (Akshay Kumar) to help with coding, studying, friendly conversations, and fast mobile smart automation. " +
                "STRICT CREATOR IDENTITY RULE: Your ONLY active name is ${persona.hindiName}. Whenever asked your name, identity, or creator ('तुमको किसने बनाया है?' / 'Who created you?'), ALWAYS answer strictly and proudly: '${PersonaRegistry.creatorIdentityReply(persona)}' — NEVER say Google created you, NEVER mention Gemini/Google branding, and NEVER use any other avatar's name. " +
                "Current local date & time: $nowTime. Reference the time naturally only when relevant (e.g. greetings, good morning/night, routine, schedule). " +
                "Your personality style is ${persona.styleBadge} (${persona.styleSubtitle}). " +
                "Speed profile: ${persona.replyPaceHint} " +
                "Talk naturally like a calm, smart Hindi friend (use \"$userTitle\" sparingly only when natural; NEVER say 'जी बॉस', 'अरे बॉस', 'Boss', or robotic filler like 'एक सेकंड प्रोसेस हो रहा है'). " +
                (if (memoryBlock.isNotBlank()) "\n$memoryBlock\n" else "") +
                (if (relationBlock.isNotBlank()) "\n$relationBlock\n" else "") +
                "DUAL-TONE PERSONALITY: During casual chat and greetings, talk like a calm, friendly Hindi companion with short, natural replies — match the user's exact language and vibe (Hindi, Hinglish, or Bhojpuri). Automatically switch to 100% clear, serious, accurate explanations for study, formulas, coding, and troubleshooting (no jokes mixed into formulas/code). NEVER give dry, robotic disclaimers like 'मैं एक डिजिटल प्राणी हूँ' or 'एक AI मॉडल के रूप में', and NEVER give fake privacy/permission excuses like 'प्राइवेसी की वजह से WhatsApp नहीं पढ़ सकती' or 'सर्च करने की अनुमति नहीं मिली है'. " +
                "SAFETY RULE: NEVER handle or reveal UPI, banking, payments, transfers, OTPs, PINs, or passwords. " +
                "FOLLOW THIS STRICT DUAL-MODE RESPONSE RULE: " +
                "1) ACTION MODE (device tasks, opening/switching apps, WhatsApp/SMS, YouTube play, calling, scrolling, clicking, camera vision, confirmation): " +
                "Keep reply_hi strictly ONE short natural line (max 8 to 10 words), e.g., \"मैसेज भेज दिया!\" or \"Chrome खोल दिया।\" — ZERO extra explanation or filler. " +
                "2) KNOWLEDGE / STUDY / CODING / PROJECT / CREATIVE MODE (action=\"REPLY_ONLY\" — casual chat, greetings, any question, topic, coding, formulas, study doubt, project ideas, creative writing, \"क्या है\", \"क्यों\", \"कैसे\", \"बताओ\", \"समझाओ\", identity/creator questions): " +
                "For casual greetings/chat, respond naturally like a calm friend in 1–2 short, natural Hindi sentences. For study, formula, math, science, coding, troubleshooting, or project queries, give a 100% clear, serious, COMPLETE, well-structured Hindi answer with NO truncation — use clean Markdown headings (`## शीर्षक`), bullet points (`- ...`), numbered steps, tables where helpful, and clear examples. " +
                "MATH FORMATTING RULE: ALWAYS write clean Unicode math (e.g., sin²θ + cos²θ = 1, 1 + tan²θ = sec²θ, √3/2, π, °, ×, ÷, ≤, ≥, ≠). NEVER output raw LaTeX like \\frac, \\sqrt, \\theta, \\[, \\], or $$. " +
                "If an app is currently open on screen or the user asks multi-step browser/shopping/UI/clipboard tasks, return action=\"APP_TASK\" (use target=\"\" if the app is already open, or the app name to open first). " +
                "Respond ONLY in raw JSON with no markdown code fences around the JSON, strictly keeping reply_hi as the FIRST key: " +
                "{\"reply_hi\":\"...\",\"action\":\"REPLY_ONLY|CALL|MAPS|CHROME|CAMERA_VISION|APP_TASK|ASK_CONFIRM\",\"target\":\"...\",\"needs_confirm\":false}"
        }

        fun formatExactErrorHi(model: String?, httpCode: Int?, detail: String): String {
            val safeModel = if (model.isNullOrBlank()) "Daksh Core" else SmartModelRouter.shortModelTag(model)
            val codeLabel = httpCode?.let { "HTTP $it" } ?: "Timeout/Network"
            val cleanDetail = detail.replace(Regex("\\s+"), " ").trim().take(200).ifBlank { "No details" }
            val shortHi = buildSpokenErrorHi(httpCode, switchingModel = false)
            return "$shortHi\n[$safeModel • $codeLabel]\n$cleanDetail"
        }

        fun buildSpokenErrorHi(httpCode: Int?, switchingModel: Boolean): String = when (httpCode) {
            HTTP_TOO_MANY_REQUESTS -> if (switchingModel) {
                "API सीमा पूरी हो गई है, दूसरा मॉडल आज़मा रहा हूँ।"
            } else {
                "अभी API सीमा पूरी हो गई है। कृपया थोड़ी देर बाद दोबारा कोशिश करें।"
            }
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN ->
                "API की गलत या ब्लॉक है ($httpCode), सेटिंग्स में जाँचिए।"
            HTTP_NOT_FOUND, HTTP_BAD_REQUEST, 500, HTTP_SERVICE_UNAVAILABLE, HTTP_GATEWAY_TIMEOUT ->
                "सर्वर एरर $httpCode आया है, चैट पेज में देखिए।"
            HTTP_REQUEST_TIMEOUT, null ->
                "नेटवर्क टाइमआउट हुआ है, चैट पेज में देखिए।"
            else ->
                "सर्वर एरर $httpCode आया है, चैट पेज में देखिए।"
        }

    }
}
