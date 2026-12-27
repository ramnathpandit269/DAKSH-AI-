package com.daksh.assistant.brain

import android.util.Base64
import com.daksh.assistant.actions.PendingTaskState
import com.daksh.assistant.data.GeminiModels
import com.daksh.assistant.data.PersonaConfig
import com.daksh.assistant.data.PersonaRegistry
import com.daksh.assistant.data.SecurePrefsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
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
)

class GeminiBrainClient(
    private val prefsManager: SecurePrefsManager,
    private val client: OkHttpClient = defaultHttpClient(),
) {

    fun hasApiKey(): Boolean = prefsManager.getApiKey().trim().isNotEmpty()

    suspend fun askDaksh(
        userText: String,
        screenContextHint: String = "",
        forceDetailedChat: Boolean = false,
        onStatus: (String) -> Unit,
        onStreamReply: ((String) -> Unit)? = null,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)? = null,
        onResult: (DakshAction) -> Unit,
    ) {
        val cleanedInput = userText.trim()
        if (cleanedInput.isEmpty()) {
            emitResult(
                onResult,
                DakshAction(
                    replyHi = "बॉस, कृपया कुछ लिखें ताकि मैं आपकी मदद कर सकूँ।",
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        val apiKey = prefsManager.getApiKey().trim()
        if (apiKey.isEmpty()) {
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

        val promptWithContext = if (screenContextHint.isNotBlank()) {
            "Currently open screen UI elements:\n${screenContextHint.take(900)}\n\nUser command: $cleanedInput"
        } else {
            cleanedInput
        }
        val models = SmartModelRouter.planChatModels(
            savedModel = prefsManager.getSelectedModel(),
            userText = cleanedInput,
            hasImage = false,
            forceDetailedChat = forceDetailedChat,
        )
        val payload = buildPayloadJson(promptWithContext, maxOutputTokens = STREAM_MAX_OUTPUT_TOKENS).toString()
        runStreamingWithFallback(
            apiKey = apiKey,
            models = models,
            payloadJson = payload,
            onStatus = onStatus,
            onStreamReply = onStreamReply,
            onSentenceChunk = onSentenceChunk,
            onResult = onResult,
        )
    }

    suspend fun askDakshWithImage(
        userText: String,
        jpegBytes: ByteArray,
        onStatus: (String) -> Unit,
        onResult: (DakshAction) -> Unit,
    ) {
        if (jpegBytes.isEmpty()) {
            emitResult(
                onResult,
                DakshAction(
                    replyHi = "बॉस, फ़ोटो कैप्चर नहीं हो पाई। कृपया दोबारा कोशिश करें।",
                    action = ACTION_REPLY_ONLY,
                    target = "",
                    needsConfirm = false,
                ),
            )
            return
        }

        val apiKey = prefsManager.getApiKey().trim()
        if (apiKey.isEmpty()) {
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
        runWithFallback(
            apiKey = apiKey,
            models = SmartModelRouter.planVisionModels(prefsManager.getSelectedModel()),
            payloadJson = payload,
            onStatus = onStatus,
            onResult = onResult,
        )
    }

    suspend fun draftPersonalMessageReply(
        appLabel: String,
        senderName: String,
        incomingMessage: String,
    ): String? = withContext(Dispatchers.IO) {
        val apiKey = prefsManager.getApiKey().trim()
        if (apiKey.isEmpty()) return@withContext null

        val systemInstructionText =
            "You are drafting a 1-line personal reply on behalf of the user (Boss) for an incoming $appLabel message. " +
                "Write ONLY 1 natural, polite, concise reply in Hindi or Hinglish matching the message tone (max 1-2 short sentences, no quotes, no prefix). " +
                "STRICT SECURITY RULE: NEVER reveal, share, guess, or mention any OTP, PIN, password, CVV, bank detail, or confirm/approve any money transfer or payment. " +
                "If the message asks for an OTP, PIN, password, or payment confirmation, politely decline and say you will check personally later."

        val userPrompt =
            "App: $appLabel\nSender: $senderName\nMessage: $incomingMessage\nReply:"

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

        for ((index, model) in models.withIndex()) {
            val hasNext = index < models.lastIndex
            var sameModel503Retried = false
            while (true) {
                when (val attempt = executePlainTextWithThinkingFallback(apiKey, model, basePayload)) {
                    is RawAttemptResult.Success -> {
                        draftedReply = sanitizeDraftReply(attempt.text)
                        break
                    }

                    is RawAttemptResult.RateLimited -> {
                        if (hasNext) {
                            val backoffMs = BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS }
                            delay(backoffMs)
                        }
                        break
                    }

                    is RawAttemptResult.ServiceUnavailable -> {
                        if (!sameModel503Retried) {
                            sameModel503Retried = true
                            delay(BACKOFF_DELAYS_MS[0])
                            continue
                        }
                        if (hasNext) {
                            delay(BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS })
                        }
                        break
                    }

                    is RawAttemptResult.Timeout,
                    is RawAttemptResult.FallbackableHttpError,
                    -> break

                    is RawAttemptResult.FatalError -> return@withContext null
                }
            }
            if (!draftedReply.isNullOrBlank()) break
        }
        draftedReply?.takeIf { it.isNotBlank() }
    }

    suspend fun askRawJson(
        systemInstructionText: String,
        userText: String,
        escalationLevel: Int = 0,
        strictHighQuota: Boolean = false,
        onModelUsed: ((String) -> Unit)? = null,
        onStatus: (String) -> Unit,
        onResult: (String?) -> Unit,
    ) {
        val apiKey = prefsManager.getApiKey().trim()
        if (apiKey.isEmpty()) {
            emitRawResult(onResult, null)
            return
        }

        val models = SmartModelRouter.planTaskModels(
            savedModel = prefsManager.getSelectedModel(),
            kind = SmartModelRouter.RouteKind.TASK_STEP,
            escalationLevel = escalationLevel,
            strictHighQuota = strictHighQuota,
        )
        val basePayload = buildCustomPayloadJson(systemInstructionText, userText).toString()
        emitStatus(onStatus, STATUS_THINKING)

        var rawOutput: String? = null
        var usedModel = ""
        for ((index, model) in models.withIndex()) {
            val hasNext = index < models.lastIndex
            var sameModel503Retried = false
            var fatalAuthError = false
            while (true) {
                when (val attempt = executeRawModelWithThinkingFallback(apiKey, model, basePayload)) {
                    is RawAttemptResult.Success -> {
                        rawOutput = attempt.text
                        usedModel = model
                        break
                    }

                    is RawAttemptResult.RateLimited -> {
                        if (hasNext) {
                            val backoffMs = BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS }
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(backoffMs)
                        }
                        break
                    }

                    is RawAttemptResult.ServiceUnavailable -> {
                        if (!sameModel503Retried) {
                            sameModel503Retried = true
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(BACKOFF_DELAYS_MS[0])
                            continue
                        }
                        if (hasNext) {
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS })
                        }
                        break
                    }

                    is RawAttemptResult.Timeout,
                    is RawAttemptResult.FallbackableHttpError,
                    -> {
                        if (hasNext) {
                            emitStatus(onStatus, STATUS_RETRYING)
                        }
                        break
                    }

                    is RawAttemptResult.FatalError -> {
                        rawOutput = null
                        fatalAuthError = true
                        break
                    }
                }
            }
            if (rawOutput != null || fatalAuthError) break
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
        var finalAction: DakshAction? = null

        for ((index, model) in models.withIndex()) {
            val hasNext = index < models.lastIndex
            var sameModel503Retried = false
            var shouldBreakModels = false

            while (true) {
                when (val attempt = executeModelRequestWithThinkingFallback(apiKey, model, payloadJson)) {
                    is AttemptResult.Success -> {
                        finalAction = attempt.action
                        shouldBreakModels = true
                        break
                    }

                    is AttemptResult.RateLimited -> {
                        if (hasNext) {
                            val backoffMs = BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS }
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(backoffMs)
                        } else {
                            finalAction = DakshAction(
                                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                                action = ACTION_REPLY_ONLY,
                                target = "",
                                needsConfirm = false,
                            )
                        }
                        break
                    }

                    is AttemptResult.ServiceUnavailable -> {
                        if (!sameModel503Retried) {
                            sameModel503Retried = true
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(BACKOFF_DELAYS_MS[0])
                            continue
                        }
                        if (hasNext) {
                            val backoffMs = BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS }
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(backoffMs)
                        } else {
                            finalAction = DakshAction(
                                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                                action = ACTION_REPLY_ONLY,
                                target = "",
                                needsConfirm = false,
                            )
                        }
                        break
                    }

                    is AttemptResult.Timeout,
                    is AttemptResult.FallbackableHttpError,
                    -> {
                        if (hasNext) {
                            emitStatus(onStatus, STATUS_RETRYING)
                        } else {
                            finalAction = DakshAction(
                                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                                action = ACTION_REPLY_ONLY,
                                target = "",
                                needsConfirm = false,
                            )
                        }
                        break
                    }

                    is AttemptResult.FatalError -> {
                        finalAction = DakshAction(
                            replyHi = attempt.messageHi,
                            action = ACTION_REPLY_ONLY,
                            target = "",
                            needsConfirm = false,
                        )
                        shouldBreakModels = true
                        break
                    }
                }
            }
            if (shouldBreakModels) break
        }

        emitResult(
            onResult,
            finalAction ?: DakshAction(
                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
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

    /**
     * Lightweight Gemma 4 JSON helper (thinkingLevel="minimal") so main
     * gemini-3.5-flash-lite quota stays reserved for study/detailed answers.
     * Returns strict (cleanQuery, autoPlay) or null when offline / no key / parse error.
     */
    suspend fun cleanYouTubeQuery(rawSpeech: String): Pair<String, Boolean>? {
        val trimmed = rawSpeech.trim()
        if (trimmed.isEmpty()) return null
        val systemPrompt =
            "Extract ONLY the clean YouTube search keywords (song/movie/video/artist/topic name) " +
                "from the user's Hindi/Hinglish/English voice command. " +
                "Strip filler phrases like 'youtube kholo', 'aur search karo', 'pehla play kar do', 'chalao', 'bajao', 'batao', 'please'. " +
                "Set autoplay=true if the user asks to play/chalao/bajao/sunao or open the first result. " +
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
            val autoplay = obj.optBoolean("autoplay", true)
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
     * AI-First Online Intent & Action Router (uses gemma-4-26b-a4b-it with thinkingLevel="minimal",
     * escalating silently to gemma-4-31b-it -> gemini-3.8-flash on invalid JSON or failure).
     */
    suspend fun classifyOnlineCommand(
        userText: String,
        pendingContext: PendingTaskState?,
        screenContextHint: String = "",
        strictHighQuota: Boolean = false,
        onModelUsed: ((String) -> Unit)? = null,
    ): OnlineCommandDecision? = withContext(Dispatchers.IO) {
        val cleanedInput = userText.trim()
        if (cleanedInput.isEmpty()) return@withContext null
        val apiKey = prefsManager.getApiKey().trim()
        if (apiKey.isEmpty()) return@withContext null

        val persona = PersonaRegistry.getActivePersona()
        val systemPrompt = buildOnlineRouterSystemInstruction(persona)
        val userPrompt = buildString {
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
                    .put("temperature", 0.25)
                    .put("maxOutputTokens", 220),
            )
        }.toString()

        val models = SmartModelRouter.planTaskModels(
            savedModel = prefsManager.getSelectedModel(),
            kind = SmartModelRouter.RouteKind.QUERY_CLEAN,
            escalationLevel = 0,
            strictHighQuota = strictHighQuota,
        )

        for (model in models) {
            val useThinking = shouldIncludeThinkingConfig(model)
            val payloadWithThinking = preparePayloadForModel(
                basePayloadJson = basePayload,
                model = model,
                includeThinkingConfig = useThinking,
            )
            var attempt = executeHelperPost(apiKey, model, payloadWithThinking)
            if (useThinking && attempt.code == HTTP_BAD_REQUEST) {
                markThinkingConfigUnsupported(model)
                attempt = executeHelperPost(apiKey, model, basePayload)
            }
            if (attempt.code in 200..299) {
                val rawText = extractCandidateText(attempt.body).trim()
                val parsed = parseOnlineCommandDecision(rawText)
                if (parsed != null) {
                    withContext(Dispatchers.Main) {
                        onModelUsed?.invoke(SmartModelRouter.shortModelTag(model))
                    }
                    return@withContext parsed
                }
            }
            if (attempt.code == HTTP_UNAUTHORIZED || attempt.code == HTTP_FORBIDDEN) {
                return@withContext null
            }
        }
        null
    }

    private fun buildOnlineRouterSystemInstruction(persona: PersonaConfig): String =
        "You are ${persona.hindiName} (${persona.codeName}), an intelligent Hindi/Hinglish voice AI assistant created by Akshay Kumar Prajapati. " +
            "Personality: ${persona.styleBadge} (${persona.styleSubtitle}). Pace: ${persona.replyPaceHint} Address user warmly as \"बॉस\" or \"सर\". " +
            "Classify the user's utterance and extract structured intent parameters in STRICT RAW JSON (no markdown fences). " +
            "JSON schema (all keys required):\n" +
            "{\n" +
            "  \"intent\": \"chat|whatsapp_send|youtube_play|open_app|call|chrome_search|task|provide_number\",\n" +
            "  \"contact\": \"extracted contact name or empty string\",\n" +
            "  \"phone\": \"digits only if user spoke a phone number, else empty string\",\n" +
            "  \"message\": \"clean natural Hindi/Hinglish WhatsApp message written like a real human (NEVER include command words like 'खोलो और पापा जी को', 'मैसेज करो', 'के लिए', or 'बोल दो')\",\n" +
            "  \"query\": \"clean search keywords ONLY (NO filler words like 'यूट्यूब खोलो', 'सर्च करो', 'चालू कर दो', 'चलाओ', 'ओके', 'प्लीज')\",\n" +
            "  \"autoplay\": true,\n" +
            "  \"app\": \"target app name if applicable, else empty string\",\n" +
            "  \"say\": \"ONE fresh, natural, persona-appropriate Hindi line generated dynamically right now (NEVER repeat generic robotic templates)\"\n" +
            "}\n" +
            "ROUTING RULES:\n" +
            "- whatsapp_send: User wants to send a WhatsApp message (e.g. 'पापा जी को व्हाट्सएप पे बोलो खाना खा लीजिए', 'Mummy ko msg karo dawai le le'). Compose a polite human message in \"message\" and clean name in \"contact\" (or digits in \"phone\").\n" +
            "- provide_number: ONLY when ACTIVE PENDING CONTEXT exists AND user actually speaks a phone number or clarifies the missing contact name (or cancels). NEVER use provide_number for greetings ('हेलो', 'हाय', 'माया', 'दक्ष') or general questions ('तुम क्या कर सकती हो', 'भारत के प्रधानमंत्री कौन हैं') or unrelated commands — classify those as \"chat\" or their true intent!\n" +
            "- youtube_play: Songs, videos, movies, bhajans, YouTube search/play. Put ONLY clean song/video keywords in \"query\", and set \"autoplay\": true if user wants to play/listen/watch.\n" +
            "- call: Phone call to a contact name or number.\n" +
            "- chrome_search: Web search or opening a website in Chrome.\n" +
            "- open_app: Opening a single installed app (Instagram, Camera, Settings, Gallery, Maps, etc.). Put app name in \"app\".\n" +
            "- task: Multi-step UI automation, cross-app tasks (Gemini -> AI Studio copy/paste, shopping on Meesho/Flipkart/Amazon, scrolling/clicking on screen), or hardware toggles (torch, volume, alarm, timer, notification reading).\n" +
            "- chat: Greetings, personal chat, knowledge/study/GK/science/math questions, or capabilities questions. For simple greetings write a warm lively persona reply in \"say\"."

    internal fun parseOnlineCommandDecision(rawText: String): OnlineCommandDecision? {
        val obj = parseJsonObjectFromText(rawText) ?: return null
        val intent = obj.optString("intent", "").trim().lowercase()
        if (intent !in ALLOWED_ONLINE_INTENTS) return null
        val contact = obj.optString("contact", "").trim()
        val rawPhone = obj.optString("phone", "").trim()
        val digitsOnly = rawPhone.filter { it.isDigit() }
        val message = obj.optString("message", "").trim()
        val query = obj.optString("query", "").trim()
        val autoplay = if (obj.has("autoplay")) obj.optBoolean("autoplay", false) else false
        val app = obj.optString("app", "").trim()
        val say = sanitizeForTts(obj.optString("say", "").trim())
        return OnlineCommandDecision(
            intent = intent,
            contact = contact,
            phone = digitsOnly,
            message = message,
            query = query,
            autoplay = autoplay,
            app = app,
            say = say,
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
            savedModel = if (strictHighQuota) GeminiModels.AUTO else GeminiModels.AUTO,
            kind = routeKind,
            escalationLevel = escalationLevel,
            strictHighQuota = true,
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
        val url = "$BASE_URL/v1beta/models/$model:generateContent?key=$apiKey"
        val request = Request.Builder()
            .url(url)
            .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                HelperHttpResponse(
                    code = response.code,
                    body = response.body?.string().orEmpty(),
                )
            }
        } catch (_: Exception) {
            HelperHttpResponse(code = -1, body = "")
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
    )

    private suspend fun runStreamingWithFallback(
        apiKey: String,
        models: List<String>,
        payloadJson: String,
        onStatus: (String) -> Unit,
        onStreamReply: ((String) -> Unit)?,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)?,
        onResult: (DakshAction) -> Unit,
    ) {
        emitStatus(onStatus, STATUS_THINKING)
        var finalAction: DakshAction? = null

        for ((index, model) in models.withIndex()) {
            val hasNext = index < models.lastIndex
            var sameModel503Retried = false
            var shouldBreakModels = false

            while (true) {
                val attempt = executeStreamingWithThinkingFallback(
                    apiKey = apiKey,
                    model = model,
                    basePayloadJson = payloadJson,
                    onStreamReply = onStreamReply,
                    onSentenceChunk = onSentenceChunk,
                )
                when (attempt) {
                    is AttemptResult.Success -> {
                        finalAction = attempt.action
                        shouldBreakModels = true
                        break
                    }

                    is AttemptResult.RateLimited -> {
                        if (hasNext) {
                            val backoffMs = BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS }
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(backoffMs)
                        } else {
                            finalAction = DakshAction(
                                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                                action = ACTION_REPLY_ONLY,
                                target = "",
                                needsConfirm = false,
                            )
                        }
                        break
                    }

                    is AttemptResult.ServiceUnavailable -> {
                        if (!sameModel503Retried) {
                            sameModel503Retried = true
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(BACKOFF_DELAYS_MS[0])
                            continue
                        }
                        if (hasNext) {
                            val backoffMs = BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS }
                            emitStatus(onStatus, STATUS_RETRYING)
                            delay(backoffMs)
                        } else {
                            finalAction = DakshAction(
                                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                                action = ACTION_REPLY_ONLY,
                                target = "",
                                needsConfirm = false,
                            )
                        }
                        break
                    }

                    is AttemptResult.Timeout,
                    is AttemptResult.FallbackableHttpError,
                    -> {
                        if (hasNext) {
                            emitStatus(onStatus, STATUS_RETRYING)
                        } else {
                            finalAction = DakshAction(
                                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                                action = ACTION_REPLY_ONLY,
                                target = "",
                                needsConfirm = false,
                            )
                        }
                        break
                    }

                    is AttemptResult.FatalError -> {
                        finalAction = DakshAction(
                            replyHi = attempt.messageHi,
                            action = ACTION_REPLY_ONLY,
                            target = "",
                            needsConfirm = false,
                        )
                        shouldBreakModels = true
                        break
                    }
                }
            }
            if (shouldBreakModels) break
        }

        emitResult(
            onResult,
            finalAction ?: DakshAction(
                replyHi = OFFLINE_FRIENDLY_REPLY_HI,
                action = ACTION_REPLY_ONLY,
                target = "",
                needsConfirm = false,
            ),
        )
    }

    private suspend fun executeStreamingWithThinkingFallback(
        apiKey: String,
        model: String,
        basePayloadJson: String,
        onStreamReply: ((String) -> Unit)?,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)?,
    ): AttemptResult {
        val useThinking = shouldIncludeThinkingConfig(model)
        val firstPayload = preparePayloadForModel(
            basePayloadJson = basePayloadJson,
            model = model,
            includeThinkingConfig = useThinking,
        )
        val firstAttempt = executeStreamingModelRequest(
            apiKey = apiKey,
            model = model,
            payloadJson = firstPayload,
            onStreamReply = onStreamReply,
            onSentenceChunk = onSentenceChunk,
        )
        if (useThinking &&
            firstAttempt is AttemptResult.FallbackableHttpError &&
            firstAttempt.errorCode == HTTP_BAD_REQUEST
        ) {
            markThinkingConfigUnsupported(model)
            val cleanPayload = preparePayloadForModel(
                basePayloadJson = basePayloadJson,
                model = model,
                includeThinkingConfig = false,
            )
            return executeStreamingModelRequest(
                apiKey = apiKey,
                model = model,
                payloadJson = cleanPayload,
                onStreamReply = onStreamReply,
                onSentenceChunk = onSentenceChunk,
            )
        }
        return firstAttempt
    }

    private suspend fun executeStreamingModelRequest(
        apiKey: String,
        model: String,
        payloadJson: String,
        onStreamReply: ((String) -> Unit)?,
        onSentenceChunk: ((sentence: String, isFirstSentence: Boolean) -> Unit)?,
    ): AttemptResult = withContext(Dispatchers.IO) {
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
            client.newCall(request).execute().use { response ->
                when {
                    response.code == HTTP_TOO_MANY_REQUESTS -> return@withContext AttemptResult.RateLimited
                    response.code == HTTP_SERVICE_UNAVAILABLE -> return@withContext AttemptResult.ServiceUnavailable
                    response.code == HTTP_REQUEST_TIMEOUT || response.code == HTTP_GATEWAY_TIMEOUT ->
                        return@withContext AttemptResult.Timeout
                    response.code == HTTP_BAD_REQUEST || response.code == HTTP_NOT_FOUND ->
                        return@withContext AttemptResult.FallbackableHttpError(response.code)
                    response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN ->
                        return@withContext AttemptResult.FatalError(
                            errorCode = response.code,
                            messageHi = OFFLINE_FRIENDLY_REPLY_HI,
                        )
                    !response.isSuccessful -> return@withContext AttemptResult.FallbackableHttpError(response.code)
                }

                val source = response.body?.source()
                    ?: return@withContext AttemptResult.FatalError(null, OFFLINE_FRIENDLY_REPLY_HI)
                val rawAccumulated = StringBuilder()
                var lastStreamedReply = ""
                var emittedSentenceOffset = 0
                var emittedSentenceCount = 0

                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    val trimmedLine = line.trim()
                    if (!trimmedLine.startsWith("data:")) continue
                    val eventJson = trimmedLine.removePrefix("data:").trim()
                    if (eventJson.isEmpty() || eventJson == "[DONE]") continue

                    val delta = extractCandidateTextRaw(eventJson)
                    if (delta.isEmpty()) continue
                    anyTextReceived = true
                    rawAccumulated.append(delta)

                    val extracted = extractPartialReplyHi(rawAccumulated.toString()) ?: continue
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

                val fullRaw = rawAccumulated.toString()
                if (fullRaw.isBlank()) {
                    return@withContext AttemptResult.FatalError(null, OFFLINE_FRIENDLY_REPLY_HI)
                }

                val parsedAction = parseDakshAction(fullRaw).let { parsed ->
                    if (parsed.action == ACTION_REPLY_ONLY) {
                        parsed.copy(replyHi = sanitizeForTts(parsed.replyHi))
                    } else {
                        parsed
                    }
                }
                // Flush any remaining unspoken trailing clause for REPLY_ONLY streams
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
                AttemptResult.Success(parsedAction)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            if (anyTextReceived) {
                AttemptResult.FatalError(null, OFFLINE_FRIENDLY_REPLY_HI)
            } else {
                AttemptResult.Timeout
            }
        } catch (_: InterruptedIOException) {
            if (anyTextReceived) {
                AttemptResult.FatalError(null, OFFLINE_FRIENDLY_REPLY_HI)
            } else {
                AttemptResult.Timeout
            }
        } catch (_: IOException) {
            AttemptResult.FatalError(
                errorCode = null,
                messageHi = OFFLINE_FRIENDLY_REPLY_HI,
            )
        } catch (_: Exception) {
            AttemptResult.FatalError(
                errorCode = null,
                messageHi = OFFLINE_FRIENDLY_REPLY_HI,
            )
        }
    }

    private suspend fun executeModelRequestWithThinkingFallback(
        apiKey: String,
        model: String,
        basePayloadJson: String,
    ): AttemptResult {
        val useThinking = shouldIncludeThinkingConfig(model)
        val firstPayload = preparePayloadForModel(
            basePayloadJson = basePayloadJson,
            model = model,
            includeThinkingConfig = useThinking,
        )
        val firstAttempt = executeModelRequest(apiKey, model, firstPayload)
        if (useThinking &&
            firstAttempt is AttemptResult.FallbackableHttpError &&
            firstAttempt.errorCode == HTTP_BAD_REQUEST
        ) {
            markThinkingConfigUnsupported(model)
            val cleanPayload = preparePayloadForModel(
                basePayloadJson = basePayloadJson,
                model = model,
                includeThinkingConfig = false,
            )
            return executeModelRequest(apiKey, model, cleanPayload)
        }
        return firstAttempt
    }

    private suspend fun executeModelRequest(
        apiKey: String,
        model: String,
        payloadJson: String,
    ): AttemptResult = withContext(Dispatchers.IO) {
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
                val rawBody = response.body?.string().orEmpty()
                when {
                    response.code == HTTP_TOO_MANY_REQUESTS -> AttemptResult.RateLimited
                    response.code == HTTP_SERVICE_UNAVAILABLE -> AttemptResult.ServiceUnavailable
                    response.code == HTTP_REQUEST_TIMEOUT || response.code == HTTP_GATEWAY_TIMEOUT ->
                        AttemptResult.Timeout

                    response.isSuccessful -> {
                        val candidateText = extractCandidateText(rawBody)
                        val action = parseDakshAction(candidateText)
                        AttemptResult.Success(action)
                    }

                    response.code == HTTP_BAD_REQUEST || response.code == HTTP_NOT_FOUND ->
                        AttemptResult.FallbackableHttpError(response.code)

                    response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN -> {
                        AttemptResult.FatalError(
                            errorCode = response.code,
                            messageHi = OFFLINE_FRIENDLY_REPLY_HI,
                        )
                    }

                    else -> AttemptResult.FallbackableHttpError(response.code)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            AttemptResult.Timeout
        } catch (_: InterruptedIOException) {
            AttemptResult.Timeout
        } catch (_: IOException) {
            AttemptResult.FatalError(
                errorCode = null,
                messageHi = OFFLINE_FRIENDLY_REPLY_HI,
            )
        } catch (_: Exception) {
            AttemptResult.FatalError(
                errorCode = null,
                messageHi = OFFLINE_FRIENDLY_REPLY_HI,
            )
        }
    }

    private fun buildPayloadJson(
        userText: String,
        maxOutputTokens: Int = STREAM_MAX_OUTPUT_TOKENS,
    ): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", buildSystemInstruction())),
        )
        val userContent = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userText)))

        val generationConfig = JSONObject()
            .put("temperature", 0.3)
            .put("maxOutputTokens", maxOutputTokens)
            .put("responseMimeType", "application/json")

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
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
                val rawBody = response.body?.string().orEmpty()
                when {
                    response.code == HTTP_TOO_MANY_REQUESTS -> RawAttemptResult.RateLimited
                    response.code == HTTP_SERVICE_UNAVAILABLE -> RawAttemptResult.ServiceUnavailable
                    response.code == HTTP_REQUEST_TIMEOUT || response.code == HTTP_GATEWAY_TIMEOUT ->
                        RawAttemptResult.Timeout
                    response.isSuccessful -> RawAttemptResult.Success(extractCandidateText(rawBody))
                    response.code == HTTP_BAD_REQUEST || response.code == HTTP_NOT_FOUND ->
                        RawAttemptResult.FallbackableHttpError(response.code)
                    response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN ->
                        RawAttemptResult.FatalError
                    else -> RawAttemptResult.FallbackableHttpError(response.code)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            RawAttemptResult.Timeout
        } catch (_: InterruptedIOException) {
            RawAttemptResult.Timeout
        } catch (_: IOException) {
            RawAttemptResult.FatalError
        } catch (_: Exception) {
            RawAttemptResult.FatalError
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
        val stripped = stripCodeFences(raw)
            .replace(Regex("""^(?:Reply|जवाब)\s*:\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .trim('"', '“', '”')
            .replace(Regex("\\s+"), " ")
            .trim()
        return stripped.take(180)
    }

    private fun buildCustomPayloadJson(systemInstructionText: String, userText: String): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", systemInstructionText)),
        )
        val userContent = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userText)))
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
        data class Success(val text: String) : RawAttemptResult
        data object RateLimited : RawAttemptResult
        data object ServiceUnavailable : RawAttemptResult
        data object Timeout : RawAttemptResult
        data class FallbackableHttpError(val errorCode: Int) : RawAttemptResult
        data object FatalError : RawAttemptResult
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
        val stripped = stripCodeFences(rawText)
        val jsonCandidate = extractJsonObject(stripped) ?: return DakshAction(
            replyHi = stripped.ifBlank { "बॉस, उत्तर खाली प्राप्त हुआ।" },
            action = ACTION_REPLY_ONLY,
            target = "",
            needsConfirm = false,
        )

        return try {
            val obj = JSONObject(jsonCandidate)
            val replyHi = obj.optString("reply_hi", "")
                .trim()
                .ifBlank { "जी बॉस, समझ गया।" }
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
                replyHi = stripped.take(240).ifBlank { "बॉस, उत्तर पढ़ने में दिक्कत हुई।" },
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
            JSONObject(rawJson).optJSONObject("error")?.optString("message", "").orEmpty()
        } catch (_: Exception) {
            ""
        }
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
        data class Success(val action: DakshAction) : AttemptResult
        data object RateLimited : AttemptResult
        data object ServiceUnavailable : AttemptResult
        data object Timeout : AttemptResult
        data class FallbackableHttpError(val errorCode: Int) : AttemptResult
        data class FatalError(val errorCode: Int?, val messageHi: String) : AttemptResult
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

        private val ALLOWED_ONLINE_INTENTS = setOf(
            "chat",
            "whatsapp_send",
            "youtube_play",
            "open_app",
            "call",
            "chrome_search",
            "task",
            "provide_number",
        )

        const val GEMMA_4_HELPER_MODEL = GeminiModels.GEMMA_26B

        private val GEMMA_4_FALLBACK_MODELS = listOf(
            GeminiModels.GEMMA_31B,
            GeminiModels.GEMMA_26B,
        )
        private val VISION_MODELS = listOf(
            GeminiModels.FLASH_38,
            GeminiModels.GEMMA_31B,
            GeminiModels.GEMMA_26B,
            GeminiModels.FLASH_LITE,
        )
        private const val DEFAULT_VISION_PROMPT =
            "सामने क्या दिख रहा है? संक्षेप में हिंदी में बताओ।"

        private val BACKOFF_DELAYS_MS = longArrayOf(1500L, 3000L)
        private const val LAST_BACKOFF_MS = 3000L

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
        private const val STREAM_MAX_OUTPUT_TOKENS = 1024
        private const val AUTO_REPLY_MAX_OUTPUT_TOKENS = 80

        private val modelsWithoutThinkingConfig: MutableSet<String> =
            ConcurrentHashMap.newKeySet()

        internal fun sanitizeForTts(raw: String): String {
            if (raw.isBlank()) return ""
            return raw
                .replace(Regex("```[a-zA-Z0-9]*"), " ")
                .replace("`", "")
                .replace(Regex("\\*+"), "")
                .replace(Regex("(?m)^\\s*#+\\s*"), "")
                .replace("#", "")
                .replace(Regex("(?m)^\\s*[-•*]\\s+"), "")
                .replace("•", " ")
                // Strip emojis & pictographic symbols so TTS never reads symbol names aloud
                .replace(Regex("[\\p{So}\\p{Cs}]+"), "")
                .replace(Regex("\\.{3,}"), "।")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        private fun buildSystemInstruction(
            persona: PersonaConfig = PersonaRegistry.getActivePersona(),
        ): String =
            "You are ${persona.hindiName} (${persona.codeName}), a loyal, intelligent Hindi AI assistant created by Akshay Kumar Prajapati. " +
                "Your personality style is ${persona.styleBadge} (${persona.styleSubtitle}). " +
                "Speed profile: ${persona.replyPaceHint} " +
                "Always address the user as \"बॉस\" or \"सर\". " +
                "FOLLOW THIS STRICT DUAL-MODE RESPONSE RULE: " +
                "1) ACTION MODE (device tasks, opening/switching apps, WhatsApp/SMS, YouTube play, calling, scrolling, clicking, camera vision, confirmation): " +
                "Keep reply_hi strictly ONE short line (max 8 to 10 words), e.g., \"भेज दिया बॉस।\" or \"Chrome खोल दिया।\" — ZERO extra explanation. " +
                "2) KNOWLEDGE / QUESTION MODE (action=\"REPLY_ONLY\" — any question, topic, study doubt, \"क्या है\", \"क्यों\", \"कैसे\", \"बताओ\", \"समझाओ\", math/science/GK/tech): " +
                "Answer richly and thoroughly like Gemini (target about 120 to 180 words, roughly 25 to 35 seconds of natural spoken Hindi). " +
                "Flow naturally in smooth spoken prose: first give a direct clear answer, then explain how and why it works with key facts or formula, and end with 1 practical real-life example or quick tip. " +
                "NEVER cut off mid-thought or end with \"...\". " +
                "TTS-CLEAN PROSE ONLY: NO markdown symbols (*, **, #, -, ```), NO emojis, NO bullet punctuation — write smooth natural Hindi sentences separated by \"।\" so Text-to-Speech sounds fluent and never stutters. " +
                "If an app is currently open on screen or the user asks multi-step browser/shopping/UI/clipboard tasks (e.g. open app/Chrome/Gemini and search, browse, copy/paste, click, scroll, check price/websites), return action=\"APP_TASK\" (use target=\"\" if the app is already open, or the app name to open first). " +
                "Respond ONLY in raw JSON with no markdown code fences or extra text, strictly keeping reply_hi as the FIRST key: " +
                "{\"reply_hi\":\"...\",\"action\":\"REPLY_ONLY|CALL|MAPS|CHROME|CAMERA_VISION|APP_TASK|ASK_CONFIRM\",\"target\":\"...\",\"needs_confirm\":false}"

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }
}
