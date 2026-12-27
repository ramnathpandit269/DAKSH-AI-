package com.daksh.assistant.data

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
import java.util.concurrent.TimeUnit

class GeminiApiClient(
    private val client: OkHttpClient = defaultHttpClient(),
) {

    suspend fun testConnection(apiKey: String, model: String): ConnectionResult =
        withContext(Dispatchers.IO) {
            val trimmedKey = apiKey.trim()
            val safeModel = when {
                model == GeminiModels.AUTO -> GeminiModels.FLASH_LITE
                model in GeminiModels.supported -> model
                else -> GeminiModels.FLASH_LITE
            }
            val startMs = System.currentTimeMillis()

            if (trimmedKey.isEmpty()) {
                return@withContext ConnectionResult.Failure(
                    message = "API key is empty.",
                    httpCode = null,
                    model = safeModel,
                    latencyMs = 0L,
                )
            }

            val url = "$BASE_URL/v1beta/models/$safeModel:generateContent"
            val payload = buildTestRequestJson().toString()
            val requestBody = payload.toRequestBody(JSON_MEDIA_TYPE)

            val request = Request.Builder()
                .url(url)
                .addHeader("Content-Type", "application/json")
                .addHeader("x-goog-api-key", trimmedKey)
                .post(requestBody)
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    val bodyString = response.body?.string().orEmpty()

                    if (response.isSuccessful) {
                        val reply = extractReplyText(bodyString)
                        ConnectionResult.Success(
                            reply = reply.ifBlank { "Connected (empty text response)." },
                            httpCode = response.code,
                            model = safeModel,
                            latencyMs = latency,
                        )
                    } else {
                        val errorDetail = extractErrorMessage(bodyString)
                            .ifBlank { response.message.ifBlank { "Request failed." } }
                        ConnectionResult.Failure(
                            message = errorDetail,
                            httpCode = response.code,
                            model = safeModel,
                            latencyMs = latency,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ioe: IOException) {
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                ConnectionResult.Failure(
                    message = ioe.localizedMessage ?: "Network error while contacting Gemini API.",
                    httpCode = null,
                    model = safeModel,
                    latencyMs = latency,
                )
            } catch (e: Exception) {
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                ConnectionResult.Failure(
                    message = e.localizedMessage ?: "Unexpected error.",
                    httpCode = null,
                    model = safeModel,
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
            root.optJSONObject("error")?.optString("message", "").orEmpty()
        } catch (_: Exception) {
            rawJson.take(240)
        }
    }

    companion object {
        private const val BASE_URL = "https://generativelanguage.googleapis.com"
        private const val TEST_PROMPT = "Reply with DAKSH ONLINE in one short line."
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
