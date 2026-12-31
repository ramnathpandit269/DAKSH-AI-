package com.daksh.assistant.memory

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TaskLogEntry(
    val id: Long,
    val goal: String,
    val currentStep: Int,
    val lastAction: String,
    val status: String,
    val updatedAt: Long,
)

data class ChatHistoryEntry(
    val id: Long,
    val role: String,
    val text: String,
    val timestamp: Long,
)

data class NotificationLogEntry(
    val id: Long,
    val notifKey: String,
    val appLabel: String,
    val packageName: String,
    val senderName: String,
    val messageText: String,
    val timestamp: Long,
)

class TaskMemoryStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION,
) {

    override fun onCreate(db: SQLiteDatabase) {
        createTaskLogsTable(db)
        createChatHistoryTable(db)
        createNotificationLogsTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Keep existing logs intact across upgrades.
        createTaskLogsTable(db)
        createChatHistoryTable(db)
        createNotificationLogsTable(db)
    }

    private fun createTaskLogsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TASK_LOGS (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_GOAL TEXT NOT NULL,
                $COL_CURRENT_STEP INTEGER NOT NULL,
                $COL_LAST_ACTION TEXT NOT NULL,
                $COL_STATUS TEXT NOT NULL,
                $COL_UPDATED_AT INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    private fun createChatHistoryTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CHAT_HISTORY (
                $COL_CHAT_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_CHAT_ROLE TEXT NOT NULL,
                $COL_CHAT_TEXT TEXT NOT NULL,
                $COL_CHAT_TIMESTAMP INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    private fun createNotificationLogsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_NOTIFICATION_LOGS (
                $COL_NOTIF_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_NOTIF_KEY TEXT NOT NULL,
                $COL_APP_LABEL TEXT NOT NULL,
                $COL_PACKAGE_NAME TEXT NOT NULL,
                $COL_SENDER_NAME TEXT NOT NULL,
                $COL_MESSAGE_TEXT TEXT NOT NULL,
                $COL_NOTIF_TIMESTAMP INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    fun startTask(goal: String): Long {
        clearStalePausedConfirmTasks()
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put(COL_GOAL, goal.trim())
            put(COL_CURRENT_STEP, 0)
            put(COL_LAST_ACTION, "Task started")
            put(COL_STATUS, STATUS_RUNNING)
            put(COL_UPDATED_AT, now)
        }
        return try {
            writableDatabase.insert(TABLE_TASK_LOGS, null, values)
        } catch (_: Exception) {
            -1L
        }
    }

    fun updateStep(id: Long, step: Int, lastAction: String, status: String) {
        if (id <= 0L) return
        val safeStatus = if (status in VALID_STATUSES) status else STATUS_RUNNING
        val values = ContentValues().apply {
            put(COL_CURRENT_STEP, step)
            put(COL_LAST_ACTION, lastAction.take(200))
            put(COL_STATUS, safeStatus)
            put(COL_UPDATED_AT, System.currentTimeMillis())
        }
        try {
            writableDatabase.update(
                TABLE_TASK_LOGS,
                values,
                "$COL_ID = ?",
                arrayOf(id.toString()),
            )
        } catch (_: Exception) {
            // Avoid crashing loop if disk is temporarily full.
        }
    }

    fun clearStalePausedConfirmTasks() {
        try {
            val values = ContentValues().apply {
                put(COL_STATUS, STATUS_STOPPED)
                put(COL_UPDATED_AT, System.currentTimeMillis())
            }
            writableDatabase.update(
                TABLE_TASK_LOGS,
                values,
                "$COL_STATUS = ?",
                arrayOf(STATUS_PAUSED_CONFIRM),
            )
        } catch (_: Exception) {
            // Avoid crashing if storage is unavailable.
        }
    }

    fun getLastActiveTask(): TaskLogEntry? {
        return try {
            readableDatabase.query(
                TABLE_TASK_LOGS,
                PROJECTION,
                "$COL_STATUS IN (?, ?, ?, ?)",
                arrayOf(
                    STATUS_RUNNING,
                    STATUS_THINKING,
                    STATUS_ACTING,
                    STATUS_NEED_USER_INPUT,
                ),
                null,
                null,
                "$COL_UPDATED_AT DESC",
                "1",
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.toTaskLogEntry() else null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getRecentTasks(limit: Int = 10): List<TaskLogEntry> {
        val safeLimit = limit.coerceIn(1, 50)
        return try {
            readableDatabase.query(
                TABLE_TASK_LOGS,
                PROJECTION,
                null,
                null,
                null,
                null,
                "$COL_UPDATED_AT DESC",
                safeLimit.toString(),
            ).use { cursor ->
                val list = mutableListOf<TaskLogEntry>()
                while (cursor.moveToNext()) {
                    list.add(cursor.toTaskLogEntry())
                }
                list
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun logChat(role: String, text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        if (liveModeActive && !liveSessionLoggingEnabled) {
            return
        }
        val safeRole = if (role == ROLE_USER) ROLE_USER else ROLE_ASSISTANT
        val finalContent = if (liveModeActive) {
            val compact = cleaned.replace(Regex("\\s+"), " ").take(140)
            "[$activePersonaTag] $compact"
        } else {
            cleaned.take(16_000)
        }
        val values = ContentValues().apply {
            put(COL_CHAT_ROLE, safeRole)
            put(COL_CHAT_TEXT, finalContent)
            put(COL_CHAT_TIMESTAMP, System.currentTimeMillis())
        }
        try {
            val rowId = writableDatabase.insert(TABLE_CHAT_HISTORY, null, values)
            if (rowId != -1L) {
                _chatUpdatedSeq.value = _chatUpdatedSeq.value + 1L
            }
        } catch (_: Exception) {
            // Ignore disk write failure to avoid interrupting voice replies.
        }
    }

    fun getRecentChats(limit: Int = 80): List<ChatHistoryEntry> {
        val safeLimit = limit.coerceIn(1, 200)
        return try {
            readableDatabase.query(
                TABLE_CHAT_HISTORY,
                CHAT_PROJECTION,
                null,
                null,
                null,
                null,
                "$COL_CHAT_TIMESTAMP DESC, $COL_CHAT_ID DESC",
                safeLimit.toString(),
            ).use { cursor ->
                val list = mutableListOf<ChatHistoryEntry>()
                while (cursor.moveToNext()) {
                    list.add(cursor.toChatHistoryEntry())
                }
                list
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clearChats() {
        try {
            writableDatabase.delete(TABLE_CHAT_HISTORY, null, null)
            _chatUpdatedSeq.value = _chatUpdatedSeq.value + 1L
        } catch (_: Exception) {
            // Ignore cleanup failure.
        }
    }

    fun insertNotificationLog(
        notifKey: String,
        appLabel: String,
        packageName: String,
        senderName: String,
        messageText: String,
        timestamp: Long = System.currentTimeMillis(),
    ): Long {
        val cleanedSender = senderName.trim()
        val cleanedMsg = messageText.trim()
        if (cleanedSender.isEmpty() || cleanedMsg.isEmpty()) return -1L

        val values = ContentValues().apply {
            put(COL_NOTIF_KEY, notifKey.take(300))
            put(COL_APP_LABEL, appLabel.trim().take(80))
            put(COL_PACKAGE_NAME, packageName.trim().take(120))
            put(COL_SENDER_NAME, cleanedSender.take(160))
            put(COL_MESSAGE_TEXT, cleanedMsg.take(1200))
            put(COL_NOTIF_TIMESTAMP, timestamp)
        }

        val db = writableDatabase
        return try {
            db.beginTransaction()
            val rowId = db.insert(TABLE_NOTIFICATION_LOGS, null, values)
            if (rowId != -1L) {
                db.execSQL(
                    """
                    DELETE FROM $TABLE_NOTIFICATION_LOGS
                    WHERE $COL_NOTIF_ID NOT IN (
                        SELECT $COL_NOTIF_ID FROM $TABLE_NOTIFICATION_LOGS
                        ORDER BY $COL_NOTIF_TIMESTAMP DESC, $COL_NOTIF_ID DESC
                        LIMIT $MAX_NOTIFICATION_LOGS
                    )
                    """.trimIndent(),
                )
                db.setTransactionSuccessful()
                _notificationUpdatedSeq.value = _notificationUpdatedSeq.value + 1L
            }
            rowId
        } catch (_: Exception) {
            -1L
        } finally {
            try {
                if (db.inTransaction()) {
                    db.endTransaction()
                }
            } catch (_: Exception) {
                // Ignore endTransaction error.
            }
        }
    }

    fun getRecentNotificationLogs(limit: Int = 5): List<NotificationLogEntry> {
        val safeLimit = limit.coerceIn(1, MAX_NOTIFICATION_LOGS)
        return try {
            readableDatabase.query(
                TABLE_NOTIFICATION_LOGS,
                NOTIFICATION_PROJECTION,
                null,
                null,
                null,
                null,
                "$COL_NOTIF_TIMESTAMP DESC, $COL_NOTIF_ID DESC",
                safeLimit.toString(),
            ).use { cursor ->
                val list = mutableListOf<NotificationLogEntry>()
                while (cursor.moveToNext()) {
                    list.add(cursor.toNotificationLogEntry())
                }
                list
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun Cursor.toTaskLogEntry(): TaskLogEntry = TaskLogEntry(
        id = getLong(getColumnIndexOrThrow(COL_ID)),
        goal = getString(getColumnIndexOrThrow(COL_GOAL)),
        currentStep = getInt(getColumnIndexOrThrow(COL_CURRENT_STEP)),
        lastAction = getString(getColumnIndexOrThrow(COL_LAST_ACTION)),
        status = getString(getColumnIndexOrThrow(COL_STATUS)),
        updatedAt = getLong(getColumnIndexOrThrow(COL_UPDATED_AT)),
    )

    private fun Cursor.toChatHistoryEntry(): ChatHistoryEntry = ChatHistoryEntry(
        id = getLong(getColumnIndexOrThrow(COL_CHAT_ID)),
        role = getString(getColumnIndexOrThrow(COL_CHAT_ROLE)),
        text = getString(getColumnIndexOrThrow(COL_CHAT_TEXT)),
        timestamp = getLong(getColumnIndexOrThrow(COL_CHAT_TIMESTAMP)),
    )

    private fun Cursor.toNotificationLogEntry(): NotificationLogEntry = NotificationLogEntry(
        id = getLong(getColumnIndexOrThrow(COL_NOTIF_ID)),
        notifKey = getString(getColumnIndexOrThrow(COL_NOTIF_KEY)),
        appLabel = getString(getColumnIndexOrThrow(COL_APP_LABEL)),
        packageName = getString(getColumnIndexOrThrow(COL_PACKAGE_NAME)),
        senderName = getString(getColumnIndexOrThrow(COL_SENDER_NAME)),
        messageText = getString(getColumnIndexOrThrow(COL_MESSAGE_TEXT)),
        timestamp = getLong(getColumnIndexOrThrow(COL_NOTIF_TIMESTAMP)),
    )

    companion object {
        const val DB_NAME = "daksh_task_memory.db"
        const val DB_VERSION = 3

        const val TABLE_TASK_LOGS = "task_logs"
        const val COL_ID = "id"
        const val COL_GOAL = "goal"
        const val COL_CURRENT_STEP = "current_step"
        const val COL_LAST_ACTION = "last_action"
        const val COL_STATUS = "status"
        const val COL_UPDATED_AT = "updated_at"

        const val TABLE_CHAT_HISTORY = "chat_history"
        const val COL_CHAT_ID = "id"
        const val COL_CHAT_ROLE = "role"
        const val COL_CHAT_TEXT = "text"
        const val COL_CHAT_TIMESTAMP = "timestamp"

        const val TABLE_NOTIFICATION_LOGS = "notification_logs"
        const val COL_NOTIF_ID = "id"
        const val COL_NOTIF_KEY = "notif_key"
        const val COL_APP_LABEL = "app_label"
        const val COL_PACKAGE_NAME = "package_name"
        const val COL_SENDER_NAME = "sender_name"
        const val COL_MESSAGE_TEXT = "message_text"
        const val COL_NOTIF_TIMESTAMP = "timestamp"
        const val MAX_NOTIFICATION_LOGS = 50

        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"

        @Volatile
        var liveModeActive: Boolean = false

        @Volatile
        var liveSessionLoggingEnabled: Boolean = true

        @Volatile
        var activePersonaTag: String = "DAKSH"

        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_THINKING = "THINKING"
        const val STATUS_ACTING = "ACTING"
        const val STATUS_NEED_USER_INPUT = "NEED_USER_INPUT"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_BLOCKED_SENSITIVE = "BLOCKED_SENSITIVE"
        const val STATUS_PAUSED_CONFIRM = "PAUSED_CONFIRM"
        const val STATUS_DONE = "DONE"
        const val STATUS_STOPPED = "STOPPED"

        private val _chatUpdatedSeq = MutableStateFlow(0L)
        val chatUpdatedSeq: StateFlow<Long> = _chatUpdatedSeq.asStateFlow()

        private val _notificationUpdatedSeq = MutableStateFlow(0L)
        val notificationUpdatedSeq: StateFlow<Long> = _notificationUpdatedSeq.asStateFlow()

        private val VALID_STATUSES = setOf(
            STATUS_RUNNING,
            STATUS_THINKING,
            STATUS_ACTING,
            STATUS_NEED_USER_INPUT,
            STATUS_COMPLETED,
            STATUS_BLOCKED_SENSITIVE,
            STATUS_PAUSED_CONFIRM,
            STATUS_DONE,
            STATUS_STOPPED,
        )

        private val PROJECTION = arrayOf(
            COL_ID,
            COL_GOAL,
            COL_CURRENT_STEP,
            COL_LAST_ACTION,
            COL_STATUS,
            COL_UPDATED_AT,
        )

        private val CHAT_PROJECTION = arrayOf(
            COL_CHAT_ID,
            COL_CHAT_ROLE,
            COL_CHAT_TEXT,
            COL_CHAT_TIMESTAMP,
        )

        private val NOTIFICATION_PROJECTION = arrayOf(
            COL_NOTIF_ID,
            COL_NOTIF_KEY,
            COL_APP_LABEL,
            COL_PACKAGE_NAME,
            COL_SENDER_NAME,
            COL_MESSAGE_TEXT,
            COL_NOTIF_TIMESTAMP,
        )
    }
}
