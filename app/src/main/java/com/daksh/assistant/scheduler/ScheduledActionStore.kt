package com.daksh.assistant.scheduler

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ScheduledActionType(
    val labelHi: String,
    val buttonLabelHi: String,
    val actionTypeCode: String,
) {
    YOUTUBE_PLAY("YouTube प्ले", "YouTube पर चलाएं", "YOUTUBE_PLAY"),
    CALL_CONTACT("कॉल", "कॉल करें", "PHONE_CALL"),
    WHATSAPP_VIDEO_CALL("WhatsApp वीडियो कॉल", "WhatsApp वीडियो कॉल", "WHATSAPP_VIDEO_CALL"),
    WHATSAPP_VOICE_CALL("WhatsApp वॉइस कॉल", "WhatsApp वॉइस कॉल", "WHATSAPP_VOICE_CALL"),
    WHATSAPP_MESSAGE_REMINDER("WhatsApp मैसेज", "WhatsApp मैसेज", "SEND_MESSAGE"),
    REMINDER("रिमाइंडर", "Daksh खोलें", "REMINDER"),
}

data class ScheduledAction(
    val id: Long,
    val type: ScheduledActionType,
    val target: String,
    val displayLabel: String,
    val triggerAtMillis: Long,
    val originalCommand: String,
    val status: String,
    val createdAtMillis: Long,
    val contactName: String = "",
    val messageBody: String = "",
    val retryCount: Int = 0,
    val taskLockId: String = "",
)

/**
 * Dedicated local SQLite store for Scheduled Action Queue.
 * Keeps Room's daksh_chat_memory.db untouched so user chats are never migrated/dropped.
 * Invoke all read/write methods off the Main thread (Dispatchers.IO).
 */
object ScheduledActionStore {

    private const val DB_NAME = "daksh_scheduled_actions.db"
    private const val DB_VERSION = 3
    private const val TABLE = "scheduled_actions"

    private const val COL_ID = "id"
    private const val COL_TYPE = "action_type"
    private const val COL_TARGET = "target"
    private const val COL_LABEL = "display_label"
    private const val COL_TRIGGER_AT = "trigger_at_ms"
    private const val COL_COMMAND = "original_command"
    private const val COL_STATUS = "status"
    private const val COL_CREATED_AT = "created_at_ms"
    private const val COL_CONTACT_NAME = "contact_name"
    private const val COL_MESSAGE_BODY = "message_body"
    private const val COL_RETRY_COUNT = "retry_count"
    private const val COL_TASK_LOCK_ID = "task_lock_id"

    const val STATUS_PENDING = "PENDING"
    const val STATUS_FIRED = "FIRED"
    const val STATUS_EXECUTING = "EXECUTING"
    const val STATUS_COMPLETED = "COMPLETED"
    const val STATUS_CANCELLED = "CANCELLED"
    const val MAX_RETRIES = 3

    private val _pendingActionsFlow = MutableStateFlow<List<ScheduledAction>>(emptyList())
    val pendingActionsFlow: StateFlow<List<ScheduledAction>> = _pendingActionsFlow.asStateFlow()

    @Volatile
    private var dbHelper: SchedulerDbHelper? = null

    private fun helper(context: Context): SchedulerDbHelper {
        dbHelper?.let { return it }
        return synchronized(this) {
            dbHelper ?: SchedulerDbHelper(context.applicationContext).also { dbHelper = it }
        }
    }

    private class SchedulerDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE (
                    $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                    $COL_TYPE TEXT NOT NULL,
                    $COL_TARGET TEXT NOT NULL,
                    $COL_LABEL TEXT NOT NULL,
                    $COL_TRIGGER_AT INTEGER NOT NULL,
                    $COL_COMMAND TEXT NOT NULL,
                    $COL_STATUS TEXT NOT NULL,
                    $COL_CREATED_AT INTEGER NOT NULL,
                    $COL_CONTACT_NAME TEXT NOT NULL DEFAULT '',
                    $COL_MESSAGE_BODY TEXT NOT NULL DEFAULT '',
                    $COL_RETRY_COUNT INTEGER NOT NULL DEFAULT 0,
                    $COL_TASK_LOCK_ID TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_sched_status_time ON $TABLE ($COL_STATUS, $COL_TRIGGER_AT ASC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Preserve existing scheduled tasks across schema upgrades.
            if (oldVersion < 2) {
                runCatching {
                    db.execSQL("ALTER TABLE $TABLE ADD COLUMN $COL_CONTACT_NAME TEXT NOT NULL DEFAULT ''")
                }
                runCatching {
                    db.execSQL("ALTER TABLE $TABLE ADD COLUMN $COL_MESSAGE_BODY TEXT NOT NULL DEFAULT ''")
                }
            }
            if (oldVersion < 3) {
                runCatching {
                    db.execSQL("ALTER TABLE $TABLE ADD COLUMN $COL_RETRY_COUNT INTEGER NOT NULL DEFAULT 0")
                }
                runCatching {
                    db.execSQL("ALTER TABLE $TABLE ADD COLUMN $COL_TASK_LOCK_ID TEXT NOT NULL DEFAULT ''")
                }
            }
        }
    }

    fun insert(
        context: Context,
        type: ScheduledActionType,
        target: String,
        displayLabel: String,
        triggerAtMillis: Long,
        originalCommand: String,
        contactName: String = "",
        messageBody: String = "",
        taskLockId: String = "",
    ): ScheduledAction {
        val now = System.currentTimeMillis()
        val effectiveLockId = taskLockId.ifBlank { "sched_${type.actionTypeCode}_${now}" }
        val db = helper(context).writableDatabase
        val cv = ContentValues().apply {
            put(COL_TYPE, type.name)
            put(COL_TARGET, target)
            put(COL_LABEL, displayLabel)
            put(COL_TRIGGER_AT, triggerAtMillis)
            put(COL_COMMAND, originalCommand)
            put(COL_STATUS, STATUS_PENDING)
            put(COL_CREATED_AT, now)
            put(COL_CONTACT_NAME, contactName)
            put(COL_MESSAGE_BODY, messageBody)
            put(COL_RETRY_COUNT, 0)
            put(COL_TASK_LOCK_ID, effectiveLockId)
        }
        val id = db.insert(TABLE, null, cv)
        val created = ScheduledAction(
            id = id,
            type = type,
            target = target,
            displayLabel = displayLabel,
            triggerAtMillis = triggerAtMillis,
            originalCommand = originalCommand,
            status = STATUS_PENDING,
            createdAtMillis = now,
            contactName = contactName,
            messageBody = messageBody,
            retryCount = 0,
            taskLockId = effectiveLockId,
        )
        refreshPendingFlowInternal(db)
        return created
    }

    fun markStatus(context: Context, id: Long, status: String) {
        runCatching {
            val db = helper(context).writableDatabase
            val cv = ContentValues().apply { put(COL_STATUS, status) }
            db.update(TABLE, cv, "$COL_ID = ?", arrayOf(id.toString()))
            refreshPendingFlowInternal(db)
        }
    }

    fun markStatusIfPending(context: Context, id: Long, newStatus: String): Boolean {
        return runCatching {
            val db = helper(context).writableDatabase
            val cv = ContentValues().apply { put(COL_STATUS, newStatus) }
            val updated = db.update(
                TABLE,
                cv,
                "$COL_ID = ? AND $COL_STATUS = ?",
                arrayOf(id.toString(), STATUS_PENDING),
            )
            if (updated > 0) {
                refreshPendingFlowInternal(db)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    /**
     * Atomically claims a PENDING task for execution/confirmation if retryCount < maxRetries.
     * Prevents duplicate alarm triggers and infinite retry loops.
     */
    fun tryClaimForExecution(
        context: Context,
        id: Long,
        maxRetries: Int = MAX_RETRIES,
    ): Boolean {
        return runCatching {
            val db = helper(context).writableDatabase
            var claimed = false
            db.beginTransaction()
            try {
                db.query(
                    TABLE,
                    arrayOf(COL_STATUS, COL_RETRY_COUNT),
                    "$COL_ID = ?",
                    arrayOf(id.toString()),
                    null,
                    null,
                    null,
                    "1",
                ).use { c ->
                    if (c.moveToFirst()) {
                        val status = c.getString(0)
                        val retries = c.getInt(1)
                        if (status == STATUS_PENDING && retries < maxRetries) {
                            val cv = ContentValues().apply {
                                put(COL_STATUS, STATUS_FIRED)
                                put(COL_RETRY_COUNT, retries + 1)
                            }
                            claimed = db.update(
                                TABLE,
                                cv,
                                "$COL_ID = ? AND $COL_STATUS = ?",
                                arrayOf(id.toString(), STATUS_PENDING),
                            ) > 0
                        }
                    }
                }
                if (claimed) {
                    db.setTransactionSuccessful()
                }
            } finally {
                db.endTransaction()
            }
            if (claimed) {
                refreshPendingFlowInternal(db)
            }
            claimed
        }.getOrDefault(false)
    }

    fun incrementRetryCount(context: Context, id: Long): Int {
        return runCatching {
            val db = helper(context).writableDatabase
            var nextCount = 0
            db.beginTransaction()
            try {
                db.query(
                    TABLE,
                    arrayOf(COL_RETRY_COUNT),
                    "$COL_ID = ?",
                    arrayOf(id.toString()),
                    null,
                    null,
                    null,
                    "1",
                ).use { c ->
                    if (c.moveToFirst()) {
                        nextCount = c.getInt(0) + 1
                    }
                }
                val cv = ContentValues().apply { put(COL_RETRY_COUNT, nextCount) }
                db.update(TABLE, cv, "$COL_ID = ?", arrayOf(id.toString()))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshPendingFlowInternal(db)
            nextCount
        }.getOrDefault(MAX_RETRIES)
    }

    fun deleteById(context: Context, id: Long) {
        runCatching {
            val db = helper(context).writableDatabase
            db.delete(TABLE, "$COL_ID = ?", arrayOf(id.toString()))
            refreshPendingFlowInternal(db)
        }
    }

    fun deleteByIds(context: Context, ids: List<Long>): Int {
        if (ids.isEmpty()) return 0
        return runCatching {
            val db = helper(context).writableDatabase
            var deleted = 0
            db.beginTransaction()
            try {
                for (id in ids) {
                    deleted += db.delete(TABLE, "$COL_ID = ?", arrayOf(id.toString()))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshPendingFlowInternal(db)
            deleted
        }.getOrDefault(0)
    }

    fun getById(context: Context, id: Long): ScheduledAction? {
        return runCatching {
            val db = helper(context).readableDatabase
            db.query(
                TABLE,
                null,
                "$COL_ID = ?",
                arrayOf(id.toString()),
                null,
                null,
                null,
                "1",
            ).use { c ->
                if (c.moveToFirst()) mapRow(c) else null
            }
        }.getOrNull()
    }

    fun getPendingActions(context: Context): List<ScheduledAction> {
        return runCatching {
            val db = helper(context).readableDatabase
            queryPendingInternal(db).also { _pendingActionsFlow.value = it }
        }.getOrDefault(emptyList())
    }

    private fun refreshPendingFlowInternal(db: SQLiteDatabase) {
        _pendingActionsFlow.value = queryPendingInternal(db)
    }

    private fun queryPendingInternal(db: SQLiteDatabase): List<ScheduledAction> {
        val list = mutableListOf<ScheduledAction>()
        db.query(
            TABLE,
            null,
            "$COL_STATUS = ?",
            arrayOf(STATUS_PENDING),
            null,
            null,
            "$COL_TRIGGER_AT ASC",
            "50",
        ).use { c ->
            while (c.moveToNext()) {
                list.add(mapRow(c))
            }
        }
        return list
    }

    private fun mapRow(c: android.database.Cursor): ScheduledAction {
        val rawType = c.getString(c.getColumnIndexOrThrow(COL_TYPE))
        val parsedType = runCatching { ScheduledActionType.valueOf(rawType) }
            .getOrDefault(ScheduledActionType.REMINDER)
        val contactIdx = c.getColumnIndex(COL_CONTACT_NAME)
        val messageIdx = c.getColumnIndex(COL_MESSAGE_BODY)
        val retryIdx = c.getColumnIndex(COL_RETRY_COUNT)
        val lockIdx = c.getColumnIndex(COL_TASK_LOCK_ID)
        val id = c.getLong(c.getColumnIndexOrThrow(COL_ID))
        val target = c.getString(c.getColumnIndexOrThrow(COL_TARGET))
        val contactName = if (contactIdx >= 0) c.getString(contactIdx).orEmpty() else ""
        val messageBody = if (messageIdx >= 0) c.getString(messageIdx).orEmpty() else ""
        val retryCount = if (retryIdx >= 0) c.getInt(retryIdx) else 0
        val taskLockId = if (lockIdx >= 0) c.getString(lockIdx).orEmpty() else ""
        return ScheduledAction(
            id = id,
            type = parsedType,
            target = target,
            displayLabel = c.getString(c.getColumnIndexOrThrow(COL_LABEL)),
            triggerAtMillis = c.getLong(c.getColumnIndexOrThrow(COL_TRIGGER_AT)),
            originalCommand = c.getString(c.getColumnIndexOrThrow(COL_COMMAND)),
            status = c.getString(c.getColumnIndexOrThrow(COL_STATUS)),
            createdAtMillis = c.getLong(c.getColumnIndexOrThrow(COL_CREATED_AT)),
            contactName = contactName.ifBlank {
                if (parsedType == ScheduledActionType.CALL_CONTACT ||
                    parsedType == ScheduledActionType.WHATSAPP_VIDEO_CALL ||
                    parsedType == ScheduledActionType.WHATSAPP_VOICE_CALL
                ) {
                    target
                } else {
                    ""
                }
            },
            messageBody = messageBody,
            retryCount = retryCount,
            taskLockId = taskLockId.ifBlank { "sched_${parsedType.actionTypeCode}_$id" },
        )
    }
}
