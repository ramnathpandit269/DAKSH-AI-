package com.daksh.assistant.data

import com.daksh.assistant.brain.SmartModelRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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

class GeminiApiClient(
    private val client: OkHttpClient = SharedHttpClient.apiClient,
) {

    private val fastTestClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    suspend fun testConnection(apiKey: String, model: String): ConnectionResult =
        withContext(Dispatchers.IO) {
            val trimmedKey = apiKey.trim()
            val isAuto = model == GeminiModels.AUTO || model.isBlank()
            val modelsToTest: List<String> = when {
                isAuto -> FAST_TEST_CHAIN
                model in GeminiModels.supported -> listOf(model)
                else -> FAST_TEST_CHAIN
            }

            if (trimmedKey.isEmpty()) {
                val msg = "API key is empty."
                ConnectionLogStore.append("TEST FAIL: $msg")
                return@withContext ConnectionResult.Failure(
                    message = msg,
                    httpCode = null,
                    model = modelsToTest.firstOrNull() ?: GeminiModels.FLASH_LITE,
                    latencyMs = 0L,
                    details = msg,
                )
            }

            ConnectionLogStore.append(
                if (isAuto) {
                    "TEST AUTO chain: ${modelsToTest.joinToString(" -> ")}"
                } else {
                    "TEST model: ${modelsToTest.first()}"
                },
            )

            val traceLines = mutableListOf<String>()
            var lastFailure: ConnectionResult.Failure? = null

            for (candidateModel in modelsToTest) {
                val single = testSingleModel(trimmedKey, candidateModel)
                when (single) {
                    is ConnectionResult.Success -> {
                        val line = "✓ ${single.model} -> HTTP ${single.httpCode} (${single.latencyMs}ms)"
                        traceLines.add(line)
                        ConnectionLogStore.append("TEST $line")
                        return@withContext single.copy(
                            details = traceLines.joinToString("\n"),
                        )
                    }

                    is ConnectionResult.Failure -> {
                        val codeText = single.httpCode?.let { "HTTP $it" } ?: "ERR"
                        val line = "✗ ${single.model} -> $codeText (${single.latencyMs}ms): ${single.message}"
                        traceLines.add(line)
                        ConnectionLogStore.append("TEST $line")
                        lastFailure = single
                        // Stop early only on invalid/unauthorized API key for single-model or auth failures
                        if (single.httpCode == 401 || single.httpCode == 403 ||
                            single.message.contains("API_KEY_INVALID", ignoreCase = true) ||
                            single.message.contains("API key not valid", ignoreCase = true)
                        ) {
                            break
                        }
                    }
                }
            }

            val finalFailure = lastFailure ?: ConnectionResult.Failure(
                message = "No models available to test.",
                httpCode = null,
                model = modelsToTest.firstOrNull() ?: GeminiModels.FLASH_LITE,
                latencyMs = 0L,
            )
            finalFailure.copy(
                message = if (isAuto) {
                    traceLines.joinToString("\n")
                } else {
                    val codeText = finalFailure.httpCode?.let { "HTTP $it" } ?: "Network/Timeout"
                    "${finalFailure.model} • $codeText (${finalFailure.latencyMs}ms)\n${finalFailure.message}"
                },
                details = traceLines.joinToString("\n"),
            )
        }

    private fun testSingleModel(apiKey: String, targetModel: String): ConnectionResult {
        val startMs = System.currentTimeMillis()
        val url = "$BASE_URL/v1beta/models/$targetModel:generateContent"
        val payload = buildTestRequestJson().toString()
        val requestBody = payload.toRequestBody(JSON_MEDIA_TYPE)

        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/json")
            .addHeader("x-goog-api-key", apiKey)
            .post(requestBody)
            .build()

        return try {
            fastTestClient.newCall(request).execute().use { response ->
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val bodyString = response.body?.string().orEmpty()

                if (response.isSuccessful) {
                    val embeddedError = extractErrorMessage(bodyString)
                    if (embeddedError.isNotBlank()) {
                        return ConnectionResult.Failure(
                            message = embeddedError,
                            httpCode = response.code,
                            model = targetModel,
                            latencyMs = latency,
                        )
                    }
                    val reply = extractReplyText(bodyString)
                    ConnectionResult.Success(
                        reply = reply.ifBlank { "Connected (empty text response)." },
                        httpCode = response.code,
                        model = targetModel,
                        latencyMs = latency,
                    )
                } else {
                    val errorDetail = extractErrorMessage(bodyString)
                        .ifBlank { bodyString.replace(Regex("\\s+"), " ").trim().take(240) }
                        .ifBlank { response.message.ifBlank { "Request failed." } }
                    ConnectionResult.Failure(
                        message = errorDetail,
                        httpCode = response.code,
                        model = targetModel,
                        latencyMs = latency,
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ste: SocketTimeoutException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            ConnectionResult.Failure(
                message = "Timeout: ${ste.localizedMessage ?: "No response within 6s"}",
                httpCode = null,
                model = targetModel,
                latencyMs = latency,
            )
        } catch (iio: InterruptedIOException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            ConnectionResult.Failure(
                message = "Timeout: ${iio.localizedMessage ?: "No response within 6s"}",
                httpCode = null,
                model = targetModel,
                latencyMs = latency,
            )
        } catch (ioe: IOException) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            ConnectionResult.Failure(
                message = "IOError: ${ioe.localizedMessage ?: "Network error contacting Gemini API."}",
                httpCode = null,
                model = targetModel,
                latencyMs = latency,
            )
        } catch (e: Exception) {
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            ConnectionResult.Failure(
                message = "${e.javaClass.simpleName}: ${e.localizedMessage ?: "Unexpected error."}",
                httpCode = null,
                model = targetModel,
                latencyMs = latency,
            )
        }
    }

    private fun buildTestRequestJson(): JSONObject {
        val part = JSONObject().put("text", TEST_PROMPT)
        val content = JSONObject().put("parts", JSONArray().put(part))
        val generationConfig = JSONObject()
            .put("maxOutputTokens", 64)
            .put("temperature", 0.2)

        return JSONObject()
            .put("contents", JSONArray().put(content))
            .put("generationConfig", generationConfig)
    }

    private fun extractReplyText(rawJson: String): String {
        if (rawJson.isBlank()) return ""
        return try {
            val root = JSONObject(rawJson)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val builder = StringBuilder()
            for (i in 0 until parts.length()) {
                val text = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                if (text.isNotBlank()) {
                    if (builder.isNotEmpty()) builder.append('\n')
                    builder.append(text.trim())
                }
            }
            builder.toString()
        } catch (_: Exception) {
            rawJson.take(240)
        }
    }

    private fun extractErrorMessage(rawJson: String): String {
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
                else -> err.toString().take(240)
            }
        } catch (_: Exception) {
            ""
        }
    }

    companion object {
        private const val BASE_URL = "https://generativelanguage.googleapis.com"
        private const val TEST_PROMPT = "Reply with DAKSH ONLINE in one short line."
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val FAST_TEST_CHAIN = listOf(
            GeminiModels.FLASH_LITE,
            GeminiModels.FLASH_31,
            GeminiModels.FLASH_38,
        )
    }
}
