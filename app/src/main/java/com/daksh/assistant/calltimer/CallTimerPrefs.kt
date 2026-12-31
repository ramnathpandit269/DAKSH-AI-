package com.daksh.assistant.calltimer

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class CallTimerActionMode(
    val id: String,
    val labelHi: String,
    val descriptionHi: String,
) {
    ALERT_ONLY(
        id = "alert_only",
        labelHi = "Alert Only",
        descriptionHi = "नोटिफिकेशन चाइम बजेगी + 1-टैप 'Call Now' / 'Dismiss' बटन",
    ),
    AUTO_DIAL(
        id = "auto_dial",
        labelHi = "Auto-Dial",
        descriptionHi = "टाइमर पूरे होते ही अपने-आप फोन डायलर/कॉल खुलेगी ताकि आप सीधे बात कर सकें",
    ),
    ;

    companion object {
        fun fromId(raw: String?): CallTimerActionMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: ALERT_ONLY
    }
}

data class CallBackTimerEntry(
    val id: Int,
    val contactName: String,
    val phoneNumber: String?,
    val triggerAtMs: Long,
    val actionMode: CallTimerActionMode,
    val sourceText: String,
    val createdAtMs: Long,
)

object CallTimerPrefs {
    private const val PREFS_NAME = "daksh_call_timer_prefs"

    const val KEY_SMART_DETECTION = "smart_call_back_detection"
    const val KEY_ALLOW_AI_PROMISE = "allow_ai_call_back_promise"
    const val KEY_DEFAULT_DELAY_MIN = "default_call_back_delay_min"
    const val KEY_ACTION_MODE = "call_timer_action_mode"
    const val KEY_IMMEDIATE_CALL_ALERT = "immediate_call_request_alert"
    private const val KEY_TIMERS_JSON = "pending_call_timers_json"

    val DELAY_PRESETS_MIN = listOf(2, 5, 10, 30, 60)

    private val _smartDetectionFlow = MutableStateFlow(true)
    val smartDetectionFlow: StateFlow<Boolean> = _smartDetectionFlow.asStateFlow()

    private val _allowAiPromiseFlow = MutableStateFlow(false)
    val allowAiPromiseFlow: StateFlow<Boolean> = _allowAiPromiseFlow.asStateFlow()

    private val _defaultDelayMinFlow = MutableStateFlow(5)
    val defaultDelayMinFlow: StateFlow<Int> = _defaultDelayMinFlow.asStateFlow()

    private val _actionModeFlow = MutableStateFlow(CallTimerActionMode.ALERT_ONLY)
    val actionModeFlow: StateFlow<CallTimerActionMode> = _actionModeFlow.asStateFlow()

    private val _immediateCallAlertFlow = MutableStateFlow(true)
    val immediateCallAlertFlow: StateFlow<Boolean> = _immediateCallAlertFlow.asStateFlow()

    private val _pendingTimersFlow = MutableStateFlow<List<CallBackTimerEntry>>(emptyList())
    val pendingTimersFlow: StateFlow<List<CallBackTimerEntry>> = _pendingTimersFlow.asStateFlow()

    private fun openPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun refreshAll(context: Context) {
        val prefs = openPrefs(context)
        _smartDetectionFlow.value = prefs.getBoolean(KEY_SMART_DETECTION, true)
        _allowAiPromiseFlow.value = prefs.getBoolean(KEY_ALLOW_AI_PROMISE, false)
        _defaultDelayMinFlow.value = prefs.getInt(KEY_DEFAULT_DELAY_MIN, 5).coerceIn(1, 10_080)
        _actionModeFlow.value = CallTimerActionMode.fromId(prefs.getString(KEY_ACTION_MODE, null))
        _immediateCallAlertFlow.value = prefs.getBoolean(KEY_IMMEDIATE_CALL_ALERT, true)
        _pendingTimersFlow.value = readTimersFromPrefs(prefs)
    }

    fun isSmartDetectionEnabled(context: Context): Boolean =
        openPrefs(context).getBoolean(KEY_SMART_DETECTION, true).also {
            _smartDetectionFlow.value = it
        }

    fun setSmartDetectionEnabled(context: Context, enabled: Boolean) {
        openPrefs(context).edit().putBoolean(KEY_SMART_DETECTION, enabled).commit()
        _smartDetectionFlow.value = enabled
    }

    fun isAllowAiPromiseEnabled(context: Context): Boolean =
        openPrefs(context).getBoolean(KEY_ALLOW_AI_PROMISE, false).also {
            _allowAiPromiseFlow.value = it
        }

    fun setAllowAiPromiseEnabled(context: Context, enabled: Boolean) {
        openPrefs(context).edit().putBoolean(KEY_ALLOW_AI_PROMISE, enabled).commit()
        _allowAiPromiseFlow.value = enabled
    }

    fun getDefaultDelayMinutes(context: Context): Int =
        openPrefs(context).getInt(KEY_DEFAULT_DELAY_MIN, 5).coerceIn(1, 10_080).also {
            _defaultDelayMinFlow.value = it
        }

    fun setDefaultDelayMinutes(context: Context, minutes: Int) {
        val clamped = minutes.coerceIn(1, 10_080)
        openPrefs(context).edit().putInt(KEY_DEFAULT_DELAY_MIN, clamped).commit()
        _defaultDelayMinFlow.value = clamped
    }

    fun getActionMode(context: Context): CallTimerActionMode =
        CallTimerActionMode.fromId(openPrefs(context).getString(KEY_ACTION_MODE, null)).also {
            _actionModeFlow.value = it
        }

    fun setActionMode(context: Context, mode: CallTimerActionMode) {
        openPrefs(context).edit().putString(KEY_ACTION_MODE, mode.id).commit()
        _actionModeFlow.value = mode
    }

    fun isImmediateCallAlertEnabled(context: Context): Boolean =
        openPrefs(context).getBoolean(KEY_IMMEDIATE_CALL_ALERT, true).also {
            _immediateCallAlertFlow.value = it
        }

    fun setImmediateCallAlertEnabled(context: Context, enabled: Boolean) {
        openPrefs(context).edit().putBoolean(KEY_IMMEDIATE_CALL_ALERT, enabled).commit()
        _immediateCallAlertFlow.value = enabled
    }

    fun getPendingTimers(context: Context): List<CallBackTimerEntry> {
        val list = readTimersFromPrefs(openPrefs(context))
        _pendingTimersFlow.value = list
        return list
    }

    fun upsertTimer(context: Context, entry: CallBackTimerEntry) {
        val prefs = openPrefs(context)
        val current = readTimersFromPrefs(prefs).filterNot { it.id == entry.id }.toMutableList()
        current.add(entry)
        val sorted = current.sortedBy { it.triggerAtMs }
        saveTimersToPrefs(prefs, sorted)
        _pendingTimersFlow.value = sorted
    }

    fun removeTimer(context: Context, timerId: Int): CallBackTimerEntry? {
        val prefs = openPrefs(context)
        val current = readTimersFromPrefs(prefs)
        val removed = current.firstOrNull { it.id == timerId }
        val remaining = current.filterNot { it.id == timerId }
        saveTimersToPrefs(prefs, remaining)
        _pendingTimersFlow.value = remaining
        return removed
    }

    private fun readTimersFromPrefs(prefs: SharedPreferences): List<CallBackTimerEntry> {
        val raw = prefs.getString(KEY_TIMERS_JSON, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            val now = System.currentTimeMillis()
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val triggerAt = obj.optLong("triggerAtMs", 0L)
                    // Drop entries that expired more than 1 hour ago
                    if (triggerAt <= now - 3_600_000L) continue
                    add(
                        CallBackTimerEntry(
                            id = obj.optInt("id"),
                            contactName = obj.optString("contactName").ifBlank { "संपर्क" },
                            phoneNumber = obj.optString("phoneNumber").takeIf { it.isNotBlank() },
                            triggerAtMs = triggerAt,
                            actionMode = CallTimerActionMode.fromId(obj.optString("actionMode")),
                            sourceText = obj.optString("sourceText"),
                            createdAtMs = obj.optLong("createdAtMs", now),
                        ),
                    )
                }
            }.sortedBy { it.triggerAtMs }
        }.getOrDefault(emptyList())
    }

    private fun saveTimersToPrefs(prefs: SharedPreferences, list: List<CallBackTimerEntry>) {
        val arr = JSONArray()
        for (entry in list) {
            arr.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("contactName", entry.contactName)
                    .put("phoneNumber", entry.phoneNumber.orEmpty())
                    .put("triggerAtMs", entry.triggerAtMs)
                    .put("actionMode", entry.actionMode.id)
                    .put("sourceText", entry.sourceText)
                    .put("createdAtMs", entry.createdAtMs),
            )
        }
        prefs.edit().putString(KEY_TIMERS_JSON, arr.toString()).commit()
    }
}
