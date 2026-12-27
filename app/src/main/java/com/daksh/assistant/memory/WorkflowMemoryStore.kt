package com.daksh.assistant.memory

import android.content.Context
import com.daksh.assistant.automation.DakshAccessibilityService
import org.json.JSONArray
import org.json.JSONObject

data class CachedWorkflow(
    val key: String,
    val actionType: String,
    val packageOrTarget: String,
    val appLabel: String,
    val hitCount: Int,
    val lastUsedMs: Long,
)

/**
 * Lightweight local workflow memory (learn once, replay fast).
 * Caches repeated successful app-launch / action mappings in SharedPreferences
 * so common daily commands execute immediately with 0 API calls.
 *
 * Strictly skips all financial/UPI/banking/payment/PIN/OTP terms.
 */
object WorkflowMemoryStore {

    const val ACTION_OPEN_PACKAGE = "OPEN_PACKAGE"

    private const val PREFS_NAME = "daksh_workflow_memory"
    private const val KEY_ENTRIES = "entries_json"
    private const val MAX_ENTRIES = 60

    private val lock = Any()

    private val FILLER_REGEX = Regex(
        "\\b(open|launch|start|run|please|plz|zara|mera|meri|mere|app|ko|karo|kardo|kar|do|chalo|chalao)\\b|" +
            "(खोलो|खोल\\s*दो|खोल\\s*दीजिए|ओपन\\s*करो|ओपन\\s*कर\\s*दो|ओपन|शुरू\\s*करो|चलाओ|चला\\s*दो|ज़रा|जरा|प्लीज|प्लीज़|कृपया|ऐप|एप्प)",
        RegexOption.IGNORE_CASE,
    )

    private val NON_SIMPLE_LAUNCH_REGEX = Regex(
        "(video|song|gaana|गाना|भजन|movie|फिल्म|search|सर्च|खोजो|message|मैसेज|whatsapp|व्हाट्सएप|call|कॉल|rate|भाव|weather|मौसम|news|खबर|formula|सूत्र|code|कोड|why|what|how|कैसे|क्यों|क्या|कौन|कब|कहाँ|कहां|बताओ|समझाओ|\\?)",
        RegexOption.IGNORE_CASE,
    )

    private val SENSITIVE_REGEX = Regex(
        "(upi|paytm|phonepe|gpay|google\\s*pay|bhim|bank|बैंक|payment|पेमेंट|transfer|ट्रांसफर|otp|pin|पिन|password|पासवर्ड|cvv|card|कार्ड)",
        RegexOption.IGNORE_CASE,
    )

    fun normalizeKey(raw: String): String {
        val cleaned = raw.trim().lowercase()
        if (cleaned.isEmpty()) return ""
        return cleaned
            .replace(FILLER_REGEX, " ")
            .replace(Regex("[^\\p{L}\\p{N}\\s._-]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Checks whether the raw utterance looks like a short, simple repeatable
     * app-launch command (never hijacks Q&A, search, messaging, or calling).
     */
    fun isSimpleLaunchUtterance(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > 48) return false
        if (SENSITIVE_REGEX.containsMatchIn(trimmed)) return false
        if (NON_SIMPLE_LAUNCH_REGEX.containsMatchIn(trimmed)) return false
        val words = normalizeKey(trimmed).split(" ").filter { it.isNotBlank() }
        return words.size in 1..3
    }

    fun recordAppLaunch(
        context: Context,
        userPhrase: String,
        packageName: String,
        appLabel: String,
    ) {
        val pkg = packageName.trim()
        val label = appLabel.trim()
        if (pkg.isEmpty() || label.isEmpty()) return
        if (DakshAccessibilityService.isBlockedFinancialPackage(pkg) ||
            DakshAccessibilityService.isBlockedFinancialAppName(label) ||
            DakshAccessibilityService.isBlockedFinancialAppName(userPhrase)
        ) {
            return
        }
        val key = normalizeKey(userPhrase)
        if (key.isEmpty() || key.length < 2) return
        if (SENSITIVE_REGEX.containsMatchIn(userPhrase) || SENSITIVE_REGEX.containsMatchIn(label)) {
            return
        }
        if (NON_SIMPLE_LAUNCH_REGEX.containsMatchIn(userPhrase)) return

        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val entries = loadLocked(prefs).toMutableList()
            val now = System.currentTimeMillis()
            val existingIdx = entries.indexOfFirst { it.key == key && it.actionType == ACTION_OPEN_PACKAGE }
            if (existingIdx >= 0) {
                val prev = entries[existingIdx]
                entries[existingIdx] = prev.copy(
                    packageOrTarget = pkg,
                    appLabel = label,
                    hitCount = prev.hitCount + 1,
                    lastUsedMs = now,
                )
            } else {
                entries.add(
                    CachedWorkflow(
                        key = key,
                        actionType = ACTION_OPEN_PACKAGE,
                        packageOrTarget = pkg,
                        appLabel = label,
                        hitCount = 1,
                        lastUsedMs = now,
                    ),
                )
            }
            saveLocked(prefs, entries)
        }
    }

    fun lookup(context: Context, rawUtterance: String): CachedWorkflow? {
        if (!isSimpleLaunchUtterance(rawUtterance)) return null
        val key = normalizeKey(rawUtterance)
        if (key.length < 2) return null

        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val entries = loadLocked(prefs).toMutableList()
            val idx = entries.indexOfFirst { it.key == key }
            if (idx < 0) return null
            val match = entries[idx]
            if (DakshAccessibilityService.isBlockedFinancialPackage(match.packageOrTarget) ||
                DakshAccessibilityService.isBlockedFinancialAppName(match.appLabel)
            ) {
                entries.removeAt(idx)
                saveLocked(prefs, entries)
                return null
            }
            val updated = match.copy(hitCount = match.hitCount + 1, lastUsedMs = System.currentTimeMillis())
            entries[idx] = updated
            saveLocked(prefs, entries)
            return updated
        }
    }

    private fun loadLocked(prefs: android.content.SharedPreferences): List<CachedWorkflow> {
        val raw = prefs.getString(KEY_ENTRIES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.optString("k", "").trim()
                    val action = obj.optString("a", "").trim()
                    val pkg = obj.optString("p", "").trim()
                    val label = obj.optString("l", "").trim()
                    if (key.isEmpty() || action.isEmpty() || pkg.isEmpty()) continue
                    add(
                        CachedWorkflow(
                            key = key,
                            actionType = action,
                            packageOrTarget = pkg,
                            appLabel = label.ifBlank { pkg },
                            hitCount = obj.optInt("h", 1).coerceAtLeast(1),
                            lastUsedMs = obj.optLong("t", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveLocked(
        prefs: android.content.SharedPreferences,
        entries: List<CachedWorkflow>,
    ) {
        val trimmed = entries
            .sortedByDescending { it.lastUsedMs }
            .take(MAX_ENTRIES)
        val arr = JSONArray()
        for (entry in trimmed) {
            arr.put(
                JSONObject()
                    .put("k", entry.key)
                    .put("a", entry.actionType)
                    .put("p", entry.packageOrTarget)
                    .put("l", entry.appLabel)
                    .put("h", entry.hitCount)
                    .put("t", entry.lastUsedMs),
            )
        }
        prefs.edit().putString(KEY_ENTRIES, arr.toString()).apply()
    }
}
