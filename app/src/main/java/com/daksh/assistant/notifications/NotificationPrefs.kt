package com.daksh.assistant.notifications

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object NotificationPrefs {
    private const val PREFS_NAME = "daksh_notification_prefs"
    const val KEY_AUTO_READ_NOTIFICATIONS = "autoReadNotifications"

    private val _autoReadFlow = MutableStateFlow<Boolean?>(null)
    val autoReadFlow: StateFlow<Boolean?> = _autoReadFlow.asStateFlow()

    fun isAutoReadEnabled(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val enabled = prefs.getBoolean(KEY_AUTO_READ_NOTIFICATIONS, true)
        if (_autoReadFlow.value != enabled) {
            _autoReadFlow.value = enabled
        }
        return enabled
    }

    fun setAutoReadEnabled(context: Context, enabled: Boolean) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_AUTO_READ_NOTIFICATIONS, enabled).apply()
        _autoReadFlow.value = enabled
    }
}
