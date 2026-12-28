package com.daksh.assistant.scheduler

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ScheduledActionType(val labelHi: String, val buttonLabelHi: String) {
    YOUTUBE_PLAY("YouTube प्ले", "YouTube पर चलाएं"),
    CALL_CONTACT("कॉल", "कॉल करें"),
    WHATSAPP_VIDEO_CALL("WhatsApp वीडियो कॉल", "WhatsApp खोलें"),
    WHATSAPP_MESSAGE_REMINDER("मैसेज रिमाइंडर", "WhatsApp खोलें"),
    REMINDER("रिमाइंडर", "Daksh खोलें"),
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
)

/**
 * Dedicated local SQLite store for Scheduled Action Queue.
 * Keeps Room's daksh_chat_memory.db untouched so user chats are never migrated/dropped.
 * Invoke all read/write methods off the Main thread (Dispatchers.IO).
 */
object ScheduledActionStore {

    private const val DB_NAME = "daksh_scheduled_actions.db"
    private const val DB_VERSION = 1
    private const val TABLE = "scheduled_actions"

    private const val COL_ID = "id"
    private const val COL_TYPE = "action_type"
    private const val COL_TARGET = "target"
    private const val COL_LABEL = "display_label"
    private const val COL_TRIGGER_AT = "trigger_at_ms"
    private const val COL_COMMAND = "original_command"
    private const val COL_STATUS = "status"
    private const val COL_CREATED_AT = "created_at_ms"

    const val STATUS_PENDING = "PENDING"
    const val STATUS_FIRED = "FIRED"
    const val STATUS_CANCELLED = "CANCELLED"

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
                    $COL_CREATED_AT INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_sched_status_time ON $TABLE ($COL_STATUS, $COL_TRIGGER_AT ASC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Preserve existing scheduled tasks on upgrade.
        }
    }

    fun insert(
        context: Context,
        type: ScheduledActionType,
        target: String,
        displayLabel: String,
        triggerAtMillis: Long,
        originalCommand: String,
    ): ScheduledAction {
        val now = System.currentTimeMillis()
        val db = helper(context).writableDatabase
        val cv = ContentValues().apply {
            put(COL_TYPE, type.name)
            put(COL_TARGET, target)
            put(COL_LABEL, displayLabel)
            put(COL_TRIGGER_AT, triggerAtMillis)
            put(COL_COMMAND, originalCommand)
            put(COL_STATUS, STATUS_PENDING)
            put(COL_CREATED_AT, now)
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
        return ScheduledAction(
            id = c.getLong(c.getColumnIndexOrThrow(COL_ID)),
            type = parsedType,
            target = c.getString(c.getColumnIndexOrThrow(COL_TARGET)),
            displayLabel = c.getString(c.getColumnIndexOrThrow(COL_LABEL)),
            triggerAtMillis = c.getLong(c.getColumnIndexOrThrow(COL_TRIGGER_AT)),
            originalCommand = c.getString(c.getColumnIndexOrThrow(COL_COMMAND)),
            status = c.getString(c.getColumnIndexOrThrow(COL_STATUS)),
            createdAtMillis = c.getLong(c.getColumnIndexOrThrow(COL_CREATED_AT)),
        )
    }
}
