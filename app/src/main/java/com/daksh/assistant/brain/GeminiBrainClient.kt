package com.daksh.assistant.brain

import android.util.Base64
import com.daksh.assistant.data.GeminiModels
import com.daksh.assistant.data.SecurePrefsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import java.util.concurrent.TimeUnit

data class DakshAction(
    val replyHi: String,
    val action: String,
    val target: String,
    val needsConfirm: Boolean,
)

class GeminiBrainClient(
    private val prefsManager: SecurePrefsManager,
    private val client: OkHttpClient = defaultHttpClient(),
) {

    suspend fun askDaksh(
        userText: String,
        screenContextHint: String = "",
        onStatus: (String) -> Unit,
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
        val models = buildModelOrder(prefsManager.getSelectedModel())
        val payload = buildPayloadJson(promptWithContext).toString()
        runWithFallback(
            apiKey = apiKey,
            models = models,
            payloadJson = payload,
            onStatus = onStatus,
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
            models = VISION_MODELS,
            payloadJson = payload,
            onStatus = onStatus,
            onResult = onResult,
        )
    }

    suspend fun askRawJson(
        systemInstructionText: String,
        userText: String,
        onStatus: (String) -> Unit,
        onResult: (String?) -> Unit,
    ) {
        val apiKey = prefsManager.getApiKey().trim()
        if (apiKey.isEmpty()) {
            emitRawResult(onResult, null)
            return
        }

        val models = buildModelOrder(prefsManager.getSelectedModel())
        val payload = buildCustomPayloadJson(systemInstructionText, userText).toString()
        emitStatus(onStatus, STATUS_THINKING)

        var rawOutput: String? = null
        for ((index, model) in models.withIndex()) {
            val hasNext = index < models.lastIndex
            when (val attempt = executeRawModelRequest(apiKey, model, payload)) {
                is RawAttemptResult.Success -> {
                    rawOutput = attempt.text
                    break
                }

                is RawAttemptResult.RateLimited -> {
                    if (hasNext) {
                        val backoffMs = BACKOFF_DELAYS_MS.getOrElse(index) { LAST_BACKOFF_MS }
                        emitStatus(onStatus, STATUS_RETRYING)
                        delay(backoffMs)
                    }
                }

                is RawAttemptResult.Timeout -> {
                    if (hasNext) {
                        emitStatus(onStatus, STATUS_RETRYING)
                    }
                }

                is RawAttemptResult.FatalError -> {
                    rawOutput = null
                    break
                }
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
            when (val attempt = executeModelRequest(apiKey, model, payloadJson)) {
                is AttemptResult.Success -> {
                    finalAction = attempt.action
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
                }

                is AttemptResult.Timeout -> {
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
                }

                is AttemptResult.FatalError -> {
                    finalAction = DakshAction(
                        replyHi = attempt.messageHi,
                        action = ACTION_REPLY_ONLY,
                        target = attempt.errorCode?.let { "HTTP $it" }.orEmpty(),
                        needsConfirm = false,
                    )
                    break
                }
            }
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

    internal fun buildModelOrder(savedModel: String): List<String> {
        val ordered = LinkedHashSet<String>()
        val trimmed = savedModel.trim()
        if (trimmed.isNotEmpty() && trimmed in FALLBACK_MODELS) {
            ordered.add(trimmed)
        }
        ordered.addAll(FALLBACK_MODELS)
        return ordered.toList()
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
                    response.code == HTTP_REQUEST_TIMEOUT || response.code == HTTP_GATEWAY_TIMEOUT ->
                        AttemptResult.Timeout

                    response.isSuccessful -> {
                        val candidateText = extractCandidateText(rawBody)
                        val action = parseDakshAction(candidateText)
                        AttemptResult.Success(action)
                    }

                    else -> {
                        val apiError = extractApiError(rawBody)
                            .ifBlank { response.message.ifBlank { "Request failed" } }
                        AttemptResult.FatalError(
                            errorCode = response.code,
                            messageHi = OFFLINE_FRIENDLY_REPLY_HI,
                        )
                    }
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

    private fun buildPayloadJson(userText: String): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", SYSTEM_INSTRUCTION)),
        )
        val userContent = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userText)))

        val generationConfig = JSONObject()
            .put("temperature", 0.3)
            .put("maxOutputTokens", 256)
            .put("responseMimeType", "application/json")

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
            .put("generationConfig", generationConfig)
    }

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
                    response.code == HTTP_REQUEST_TIMEOUT || response.code == HTTP_GATEWAY_TIMEOUT ->
                        RawAttemptResult.Timeout
                    response.isSuccessful -> RawAttemptResult.Success(extractCandidateText(rawBody))
                    else -> RawAttemptResult.FatalError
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
        data object Timeout : RawAttemptResult
        data object FatalError : RawAttemptResult
    }

    private fun buildImagePayloadJson(prompt: String, jpegBytes: ByteArray): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", SYSTEM_INSTRUCTION)),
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
        data object Timeout : AttemptResult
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

        private val FALLBACK_MODELS = GeminiModels.supported
        private val VISION_MODELS = listOf(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
        )
        private const val DEFAULT_VISION_PROMPT =
            "सामने क्या दिख रहा है? संक्षेप में हिंदी में बताओ।"

        private val BACKOFF_DELAYS_MS = longArrayOf(1500L, 3000L)
        private const val LAST_BACKOFF_MS = 3000L

        private const val HTTP_REQUEST_TIMEOUT = 408
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val HTTP_GATEWAY_TIMEOUT = 504

        private const val BASE_URL = "https://generativelanguage.googleapis.com"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private const val SYSTEM_INSTRUCTION =
            "You are DAKSH (दक्ष), a sharp, respectful personal AI assistant. " +
                "Always speak in short, natural, respectful Hindi or Hinglish and address the user as \"बॉस\" or \"सर\". " +
                "If an app is currently open on screen or the user asks to click/type/search/open items/browse inside an app, return action=\"APP_TASK\" (use target=\"\" if the app is already open, or the app name to open first). " +
                "Respond ONLY in raw JSON with no markdown code fences or extra text, strictly matching this schema: " +
                "{\"reply_hi\":\"...\",\"action\":\"REPLY_ONLY|CALL|MAPS|CHROME|CAMERA_VISION|APP_TASK|ASK_CONFIRM\",\"target\":\"...\",\"needs_confirm\":false}"

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }
}
