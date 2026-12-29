package com.daksh.assistant.brain

import com.daksh.assistant.data.ApiKeyManager
import com.daksh.assistant.data.ApiProvider
import com.daksh.assistant.data.GeminiModels
import com.daksh.assistant.data.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Lightweight, zero-SDK Web Search HTTP fallback used when Gemini API keys/models
 * fail or hit quota (HTTP 429) or when quick live web grounding is needed.
 * Filters ad/SEO noise and summarizes results into 1–2 clean, natural Hindi sentences.
 */
object WebSearchFallbackClient {

    private val searchHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private const val GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta/models"

    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val DDG_SNIPPET_REGEX = Regex(
        """class=["'][^"']*result__snippet[^"']*["'][^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val DDG_ALT_SNIPPET_REGEX = Regex(
        """class=["'][^"']*result-snippet[^"']*["'][^>]*>(.*?)</td>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val HTML_TAG_REGEX = Regex("<[^>]+>")

    private val QUERY_NOISE_REGEX = Regex(
        """(?:^|\s)(?:दक्ष|daksh|jarvis|जार्विस|भाई|जरा|ज़रा|प्लीज|please|बताओ|बताइए|बता|बोलो|क्या\s+है|कौन\s+हैं|कौन\s+है)(?=\s|$|[?।!])""",
        RegexOption.IGNORE_CASE,
    )

    suspend fun fetchShortHindiAnswer(rawQuery: String): String? = withContext(Dispatchers.IO) {
        val fullQuery = rawQuery.replace(Regex("\\s+"), " ").trim()
        if (fullQuery.length < 2) return@withContext null

        val compactQuery = fullQuery
            .replace(QUERY_NOISE_REGEX, " ")
            .replace(Regex("[?।!]+$"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .ifBlank { fullQuery }

        // 1. DuckDuckGo Instant Answer JSON API (fast facts / calculations / definitions)
        val ddgInstant = fetchDuckDuckGoInstant(compactQuery)
        if (!ddgInstant.isNullOrBlank() && !isNoiseSnippet(ddgInstant)) {
            formatAsDirectHindiAnswer(fullQuery, ddgInstant)?.let { return@withContext it }
        }

        // 2. DuckDuckGo HTML Lite (live prices, weather, news, PM, local facts)
        val ddgLite = fetchDuckDuckGoLiteSnippet(fullQuery)
            ?: if (compactQuery != fullQuery) fetchDuckDuckGoLiteSnippet(compactQuery) else null
        if (!ddgLite.isNullOrBlank()) {
            formatAsDirectHindiAnswer(fullQuery, ddgLite)?.let { return@withContext it }
        }

        // 3. Wikipedia Summary (Hindi first, then English) for general knowledge
        val wikiHi = fetchWikipediaSummary(compactQuery, lang = "hi")
        if (!wikiHi.isNullOrBlank() && !isNoiseSnippet(wikiHi)) {
            formatAsDirectHindiAnswer(fullQuery, wikiHi)?.let { return@withContext it }
        }
        val wikiEn = fetchWikipediaSummary(compactQuery, lang = "en")
        if (!wikiEn.isNullOrBlank() && !isNoiseSnippet(wikiEn)) {
            formatAsDirectHindiAnswer(fullQuery, wikiEn)?.let { return@withContext it }
        }

        null
    }

    private fun fetchDuckDuckGoInstant(query: String): String? {
        return runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://api.duckduckgo.com/?q=$encoded&format=json&no_html=1&skip_disambig=1"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_USER_AGENT)
                .get()
                .build()
            searchHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return null
                val json = JSONObject(body)
                val answer = json.optString("Answer", "").trim()
                if (answer.length >= 4 && !isNoiseSnippet(answer)) return cleanSnippet(answer)
                val abstract = json.optString("AbstractText", "").trim()
                if (abstract.length >= 12 && !isNoiseSnippet(abstract)) return cleanSnippet(abstract)
                val related = json.optJSONArray("RelatedTopics")
                if (related != null && related.length() > 0) {
                    val first = related.optJSONObject(0)
                    val text = first?.optString("Text", "").orEmpty().trim()
                    if (text.length >= 16 && !isNoiseSnippet(text)) return cleanSnippet(text)
                }
                null
            }
        }.getOrNull()
    }

    private fun fetchDuckDuckGoLiteSnippet(query: String): String? {
        return runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val url = "https://html.duckduckgo.com/html/?q=$encoded"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept-Language", "hi-IN,hi;q=0.9,en-US;q=0.8,en;q=0.7")
                .get()
                .build()
            searchHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val html = resp.body?.string().orEmpty()
                if (html.isBlank()) return null
                val matches = DDG_SNIPPET_REGEX.findAll(html).toList()
                    .ifEmpty { DDG_ALT_SNIPPET_REGEX.findAll(html).toList() }
                for (m in matches) {
                    val raw = m.groupValues.getOrNull(1).orEmpty()
                    val cleaned = cleanSnippet(decodeHtmlEntities(HTML_TAG_REGEX.replace(raw, " ")))
                    if (cleaned.length >= 18 && !isNoiseSnippet(cleaned)) {
                        return cleaned
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun fetchWikipediaSummary(query: String, lang: String): String? {
        return runCatching {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val searchUrl =
                "https://$lang.wikipedia.org/w/api.php?action=opensearch&limit=1&namespace=0&format=json&search=$encoded"
            val searchReq = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", BROWSER_USER_AGENT)
                .get()
                .build()
            val title = searchHttpClient.newCall(searchReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val arr = JSONArray(resp.body?.string().orEmpty())
                val titles = arr.optJSONArray(1) ?: return null
                titles.optString(0, "").trim()
            }
            if (title.isBlank()) return null

            val encodedTitle = URLEncoder.encode(title.replace(" ", "_"), "UTF-8")
            val summaryUrl = "https://$lang.wikipedia.org/api/rest_v1/page/summary/$encodedTitle"
            val summaryReq = Request.Builder()
                .url(summaryUrl)
                .header("User-Agent", BROWSER_USER_AGENT)
                .get()
                .build()
            searchHttpClient.newCall(summaryReq).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val obj = JSONObject(resp.body?.string().orEmpty())
                val extract = obj.optString("extract", "").trim()
                if (extract.length >= 16) cleanSnippet(extract) else null
            }
        }.getOrNull()
    }

    private fun cleanSnippet(raw: String): String {
        val collapsed = raw
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("\\.{2,}\\s*(?:Read more|More|See more|Click here).*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*[|•—]\\s*(?:Check|Track|Buy|Subscribe|Read).*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return trimToMaxTwoSentences(collapsed, maxChars = 260)
    }

    private fun trimToMaxTwoSentences(text: String, maxChars: Int = 240): String {
        val sentences = text.split(Regex("(?<=[।.!?])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val joined = if (sentences.isNotEmpty()) {
            sentences.take(2).joinToString(" ")
        } else {
            text
        }
        if (joined.length <= maxChars) return joined
        val cut = joined.take(maxChars)
        val sentenceEnd = maxOf(cut.lastIndexOf('।'), cut.lastIndexOf('.'))
        return if (sentenceEnd >= 48) {
            cut.substring(0, sentenceEnd + 1).trim()
        } else {
            val spaceEnd = cut.lastIndexOf(' ')
            if (spaceEnd >= 48) cut.substring(0, spaceEnd).trim() + "…" else cut
        }
    }

    private fun isNoiseSnippet(text: String): Boolean {
        val lower = text.lowercase()
        val isPromoOrBlock = lower.contains("javascript") ||
            lower.contains("enable cookies") ||
            lower.contains("captcha") ||
            lower.contains("access denied") ||
            lower.contains("check the live price") ||
            lower.contains("live price of") ||
            lower.contains("check live") ||
            lower.contains("track live") ||
            lower.contains("price today with") ||
            lower.contains("buy now") ||
            lower.contains("click here") ||
            lower.contains("subscribe now") ||
            lower.contains("sign up") ||
            lower.contains("download app") ||
            lower.contains("sponsored") ||
            lower.contains("advertisement") ||
            lower.contains("get latest updates") ||
            lower.contains("visit our website") ||
            lower.contains("know more at")
        if (isPromoOrBlock) return true
        val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
        val looksLikeMarketingCallout = !hasDevanagari &&
            (lower.startsWith("check ") || lower.startsWith("find ") || lower.startsWith("get ") || lower.startsWith("view ")) &&
            !text.any { it.isDigit() }
        return looksLikeMarketingCallout
    }

    private fun decodeHtmlEntities(input: String): String {
        return input
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#x27;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&#8377;", "₹")
            .replace("&ndash;", "-")
            .replace("&mdash;", "-")
    }

    private fun formatAsDirectHindiAnswer(query: String, snippet: String): String? {
        val devanagariCount = snippet.count { it in '\u0900'..'\u097F' }
        val letterCount = snippet.count { it.isLetter() }.coerceAtLeast(1)
        val isMostlyHindi = devanagariCount >= 8 && (devanagariCount.toFloat() / letterCount.toFloat()) >= 0.35f
        if (isMostlyHindi) {
            return trimToMaxTwoSentences(snippet)
        }

        // Summarize English/mixed snippet cleanly into 1–2 natural Hindi sentences via Gemini
        val summarized = summarizeSnippetToHindiViaGemini(query, snippet)
        if (!summarized.isNullOrBlank()) {
            return trimToMaxTwoSentences(summarized)
        }

        // Never dump raw English website/SEO blurbs verbatim if there are no concrete numbers/facts
        val hasConcreteFact = snippet.any { it.isDigit() || it == '₹' || it == '$' || it == '%' || it == '°' }
        if (!hasConcreteFact || isNoiseSnippet(snippet)) {
            return null
        }
        return "ताज़ा जानकारी के अनुसार: ${trimToMaxTwoSentences(snippet, 180)}"
    }

    private fun summarizeSnippetToHindiViaGemini(query: String, snippet: String): String? {
        val workingKeys = runCatching { ApiKeyManager.getOrderedWorkingKeys(ApiProvider.GEMINI) }.getOrNull()
            .orEmpty()
        if (workingKeys.isEmpty()) return null

        val promptText = "User asked: \"$query\"\n" +
            "Web snippet: \"$snippet\"\n" +
            "Task: Summarize ONLY the real factual answer into 1 or 2 clean, natural, polite Hindi sentences. " +
            "Keep exact numbers/prices/dates/names. Ignore website ads, CTAs, or marketing blurbs like 'check live price'. " +
            "Output ONLY the Hindi answer text."
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", promptText))),
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.1)
                    .put("maxOutputTokens", 140),
            )
        }.toString()

        val models = listOf(GeminiModels.FLASH_LITE, GeminiModels.FLASH_31, GeminiModels.FLASH_38)
        for (model in models) {
            for (keyEntry in workingKeys) {
                val url = "$GEMINI_API_BASE/$model:generateContent"
                val req = Request.Builder()
                    .url(url)
                    .header("x-goog-api-key", keyEntry.keyValue)
                    .post(payload.toRequestBody(JSON_MEDIA))
                    .build()
                val text = runCatching {
                    searchHttpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val root = JSONObject(resp.body?.string().orEmpty())
                        val candidates = root.optJSONArray("candidates") ?: return@use null
                        val first = candidates.optJSONObject(0) ?: return@use null
                        val content = first.optJSONObject("content") ?: return@use null
                        val parts = content.optJSONArray("parts") ?: return@use null
                        buildString {
                            for (i in 0 until parts.length()) {
                                val t = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                                if (t.isNotBlank()) append(t)
                            }
                        }.trim()
                    }
                }.getOrNull()
                if (!text.isNullOrBlank() && text.any { it in '\u0900'..'\u097F' }) {
                    return text.replace(Regex("\\s+"), " ").trim()
                }
            }
        }
        return null
    }
}
