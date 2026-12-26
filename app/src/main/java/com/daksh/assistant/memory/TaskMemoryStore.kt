package com.daksh.assistant.memory

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class TaskLogEntry(
    val id: Long,
    val goal: String,
    val currentStep: Int,
    val lastAction: String,
    val status: String,
    val updatedAt: Long,
)

class TaskMemoryStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION,
) {

    override fun onCreate(db: SQLiteDatabase) {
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

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Keep existing logs intact across future minor upgrades when possible.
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

    private fun Cursor.toTaskLogEntry(): TaskLogEntry = TaskLogEntry(
        id = getLong(getColumnIndexOrThrow(COL_ID)),
        goal = getString(getColumnIndexOrThrow(COL_GOAL)),
        currentStep = getInt(getColumnIndexOrThrow(COL_CURRENT_STEP)),
        lastAction = getString(getColumnIndexOrThrow(COL_LAST_ACTION)),
        status = getString(getColumnIndexOrThrow(COL_STATUS)),
        updatedAt = getLong(getColumnIndexOrThrow(COL_UPDATED_AT)),
    )

    companion object {
        const val DB_NAME = "daksh_task_memory.db"
        const val DB_VERSION = 1

        const val TABLE_TASK_LOGS = "task_logs"
        const val COL_ID = "id"
        const val COL_GOAL = "goal"
        const val COL_CURRENT_STEP = "current_step"
        const val COL_LAST_ACTION = "last_action"
        const val COL_STATUS = "status"
        const val COL_UPDATED_AT = "updated_at"

        const val STATUS_RUNNING = "RUNNING"
        const val STATUS_PAUSED_CONFIRM = "PAUSED_CONFIRM"
        const val STATUS_DONE = "DONE"
        const val STATUS_STOPPED = "STOPPED"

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
    }
}
