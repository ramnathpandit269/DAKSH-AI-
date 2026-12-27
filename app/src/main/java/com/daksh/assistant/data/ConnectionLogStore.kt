package com.daksh.assistant.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory ring buffer of recent Gemini API calls, HTTP status codes,
 * latencies, streaming->non-streaming fallbacks, model switches, and errors.
 * Displayed live inside Settings -> CONNECTION LOG.
 */
object ConnectionLogStore {

    private const val MAX_ENTRIES = 40

    private val lock = Any()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _entries = MutableStateFlow<List<String>>(emptyList())
    val entries: StateFlow<List<String>> = _entries.asStateFlow()

    fun append(message: String) {
        val cleaned = message
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(360)
        if (cleaned.isEmpty()) return
        synchronized(lock) {
            val stamp = timeFormat.format(Date())
            val line = "[$stamp] $cleaned"
            val updated = ArrayList<String>(_entries.value.size + 1)
            updated.add(line)
            updated.addAll(_entries.value)
            if (updated.size > MAX_ENTRIES) {
                _entries.value = updated.subList(0, MAX_ENTRIES).toList()
            } else {
                _entries.value = updated
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            _entries.value = emptyList()
        }
    }
}
