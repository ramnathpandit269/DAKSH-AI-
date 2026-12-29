package com.daksh.assistant.brain

import com.daksh.assistant.data.SharedHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Lightweight, zero-SDK Web Search HTTP fallback used when Gemini API keys/models
 * fail or hit quota (HTTP 429) or when quick live web grounding is needed.
 * Returns a short, direct Hindi/Hinglish answer without exposing raw API errors.
 */
object WebSearchFallbackClient {

    private val searchHttpClient by lazy {
        SharedHttpClient.apiClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(6, TimeUnit.SECONDS)
            .build()
    }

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
        if (!ddgInstant.isNullOrBlank()) {
            return@withContext formatAsDirectHindiAnswer(ddgInstant)
        }

        // 2. DuckDuckGo HTML Lite (live prices, weather, news, PM, local facts)
        val ddgLite = fetchDuckDuckGoLiteSnippet(fullQuery)
            ?: if (compactQuery != fullQuery) fetchDuckDuckGoLiteSnippet(compactQuery) else null
        if (!ddgLite.isNullOrBlank()) {
            return@withContext formatAsDirectHindiAnswer(ddgLite)
        }

        // 3. Wikipedia Summary (Hindi first, then English) for general knowledge
        val wikiHi = fetchWikipediaSummary(compactQuery, lang = "hi")
        if (!wikiHi.isNullOrBlank()) {
            return@withContext formatAsDirectHindiAnswer(wikiHi)
        }
        val wikiEn = fetchWikipediaSummary(compactQuery, lang = "en")
        if (!wikiEn.isNullOrBlank()) {
            return@withContext formatAsDirectHindiAnswer(wikiEn)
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
                if (answer.length >= 4) return cleanSnippet(answer)
                val abstract = json.optString("AbstractText", "").trim()
                if (abstract.length >= 12) return cleanSnippet(abstract)
                val related = json.optJSONArray("RelatedTopics")
                if (related != null && related.length() > 0) {
                    val first = related.optJSONObject(0)
                    val text = first?.optString("Text", "").orEmpty().trim()
                    if (text.length >= 16) return cleanSnippet(text)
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
            .replace(Regex("\\s+"), " ")
            .trim()
        if (collapsed.length <= 240) return collapsed
        val cut = collapsed.take(240)
        val sentenceEnd = maxOf(cut.lastIndexOf('।'), cut.lastIndexOf('.'))
        return if (sentenceEnd >= 60) {
            cut.substring(0, sentenceEnd + 1).trim()
        } else {
            val spaceEnd = cut.lastIndexOf(' ')
            if (spaceEnd >= 60) cut.substring(0, spaceEnd).trim() + "..." else cut
        }
    }

    private fun isNoiseSnippet(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("javascript") ||
            lower.contains("enable cookies") ||
            lower.contains("captcha") ||
            lower.contains("access denied")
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

    private fun formatAsDirectHindiAnswer(snippet: String): String {
        val hasDevanagari = snippet.any { it in '\u0900'..'\u097F' }
        return if (hasDevanagari) {
            snippet
        } else {
            "वेब जानकारी के अनुसार: $snippet"
        }
    }
}
