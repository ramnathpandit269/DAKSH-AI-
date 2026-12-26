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

class TaskMemoryStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION,
) {

    override fun onCreate(db: SQLiteDatabase) {
        createTaskLogsTable(db)
        createChatHistoryTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Keep existing logs intact across upgrades.
        createTaskLogsTable(db)
        createChatHistoryTable(db)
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

    fun startTask(goal: String): Long {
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

    fun getLastActiveTask(): TaskLogEntry? {
        return try {
            readableDatabase.query(
                TABLE_TASK_LOGS,
                PROJECTION,
                "$COL_STATUS = ? OR $COL_STATUS = ?",
                arrayOf(STATUS_RUNNING, STATUS_PAUSED_CONFIRM),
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
        val safeRole = if (role == ROLE_USER) ROLE_USER else ROLE_ASSISTANT
        val values = ContentValues().apply {
            put(COL_CHAT_ROLE, safeRole)
            put(COL_CHAT_TEXT, cleaned.take(1000))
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

    companion object {
        const val DB_NAME = "daksh_task_memory.db"
        const val DB_VERSION = 2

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

        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"

        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_PAUSED_CONFIRM = "PAUSED_CONFIRM"
        const val STATUS_DONE = "DONE"
        const val STATUS_STOPPED = "STOPPED"

        private val _chatUpdatedSeq = MutableStateFlow(0L)
        val chatUpdatedSeq: StateFlow<Long> = _chatUpdatedSeq.asStateFlow()

        private val VALID_STATUSES = setOf(
            STATUS_RUNNING,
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
    }
}
