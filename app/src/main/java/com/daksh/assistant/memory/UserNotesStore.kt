package com.daksh.assistant.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.daksh.assistant.automation.DakshAccessibilityService
import com.daksh.assistant.notifications.NotificationRadarStore

data class UserNoteEntry(
    val id: Long,
    val content: String,
    val createdAtMs: Long,
)

/**
 * Local-only SQLite store for user notes & personal memory facts (0 API calls, 0 cloud upload).
 * All SQLite operations MUST be called off the Main thread (e.g., Dispatchers.IO).
 * Strictly refuses storing sensitive credentials (UPI PIN, OTP, CVV, bank passwords).
 */
object UserNotesStore {

    private const val DB_NAME = "daksh_user_notes.db"
    private const val DB_VERSION = 1
    private const val TABLE_NOTES = "user_notes"

    private const val COL_ID = "id"
    private const val COL_CONTENT = "content"
    private const val COL_TS = "created_at_ms"

    @Volatile
    private var dbHelper: NotesDbHelper? = null

    private fun helper(context: Context): NotesDbHelper {
        dbHelper?.let { return it }
        return synchronized(this) {
            dbHelper ?: NotesDbHelper(context.applicationContext).also { dbHelper = it }
        }
    }

    private class NotesDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_NOTES (
                    $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                    $COL_CONTENT TEXT NOT NULL,
                    $COL_TS INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_notes_ts ON $TABLE_NOTES ($COL_TS DESC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    sealed interface NoteCommand {
        data class Save(val content: String) : NoteCommand
        data class Recall(val searchQuery: String?) : NoteCommand
        data class Delete(val searchQuery: String?, val clearAll: Boolean) : NoteCommand
    }

    private val NOTE_SAVE_REGEX = Regex(
        "^(?:हे\\s*दक्ष\\s*,?\\s*|दक्ष\\s*,?\\s*)?(?:एक\\s+)?(?:नोट|मेमोरी|रिमाइंड\\s*मेमोरी|note|memory)\\s*(?:में\\s*)?(?:सेव|लिख|जोड़|डाल|save|add)\\s*(?:करो|कर\\s*दो|करना|कर\\s*देना)?\\s*(?:कि|:|-)?\\s*(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val REMEMBER_FACT_REGEX = Regex(
        "^(?:हे\\s*दक्ष\\s*,?\\s*|दक्ष\\s*,?\\s*)?(?:यह\\s+|ये\\s+)?(?:याद\\s*रखो|याद\\s*रखना|मेमोरी\\s*में\\s*रखो|remember\\s+that|save\\s+this\\s+note)\\s*(?:कि|:|-)?\\s*(.+)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val NOTE_LIST_REGEX = Regex(
        "(?:मेरे\\s*(?:सेव\\s*)?(?:नोट्स?|नोट|मेमोरी)|मेमोरी\\s*में\\s*क्या|नोट्स?\\s*(?:दिखाओ|बताओ|पढ़ो|सुनाओ|लिस्ट)|show\\s+(?:my\\s+)?notes|read\\s+(?:my\\s+)?notes|what\\s+did\\s+i\\s+save\\s+in\\s+notes)",
        RegexOption.IGNORE_CASE,
    )

    private val NOTE_DELETE_REGEX = Regex(
        "(?:(?:सारे|सभी|आखिरी|लास्ट|अंतिम|all|last)?\\s*(?:नोट्स?|नोट|मेमोरी|notes?)\\s*(?:हटाओ|हटा\\s*दो|साफ\\s*करो|क्लियर\\s*करो|डिलीट|delete|clear|remove)|(?:delete|clear|remove)\\s+(?:all\\s+|last\\s+)?notes?)",
        RegexOption.IGNORE_CASE,
    )

    fun classifyCommand(rawInput: String): NoteCommand? {
        val clean = rawInput.trim()
        if (clean.isEmpty()) return null

        NOTE_SAVE_REGEX.matchEntire(clean)?.let { match ->
            val body = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (body.isNotEmpty()) return NoteCommand.Save(body)
        }

        REMEMBER_FACT_REGEX.matchEntire(clean)?.let { match ->
            val body = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (body.isNotEmpty()) return NoteCommand.Save(body)
        }

        if (NOTE_DELETE_REGEX.containsMatchIn(clean)) {
            val lower = clean.lowercase()
            val clearAll = lower.contains("सारे") || lower.contains("सभी") || lower.contains("all")
            return NoteCommand.Delete(searchQuery = null, clearAll = clearAll)
        }

        if (NOTE_LIST_REGEX.containsMatchIn(clean)) {
            return NoteCommand.Recall(searchQuery = null)
        }

        return null
    }

    fun executeCommandIo(
        context: Context,
        command: NoteCommand,
        userTitle: String,
    ): String {
        val title = userTitle.trim().ifBlank { "दोस्त" }
        return when (command) {
            is NoteCommand.Save -> saveNoteIo(context, command.content, title)
            is NoteCommand.Recall -> recallNotesIo(context, command.searchQuery, title)
            is NoteCommand.Delete -> deleteNotesIo(context, command.searchQuery, command.clearAll, title)
        }
    }

    private fun saveNoteIo(context: Context, rawContent: String, title: String): String {
        val cleaned = rawContent.trim().take(500)
        if (cleaned.isEmpty()) {
            return "$title, नोट में क्या लिखना है? कृपया फिर से बोलें।"
        }
        val unsafeKind = DakshAccessibilityService.isUnsafeUserGoal(cleaned)
        if (unsafeKind != null || NotificationRadarStore.isSensitiveMessage(cleaned)) {
            return "$title, सुरक्षा के लिए UPI PIN, OTP, CVV या बैंक पासवर्ड जैसी जानकारी नोट्स में सेव नहीं की जाती।"
        }

        val insertedId = runCatching {
            val db = helper(context).writableDatabase
            val cv = ContentValues().apply {
                put(COL_CONTENT, cleaned)
                put(COL_TS, System.currentTimeMillis())
            }
            db.insert(TABLE_NOTES, null, cv)
        }.getOrDefault(-1L)

        return if (insertedId > 0L) {
            val preview = if (cleaned.length > 90) cleaned.take(90).trimEnd() + "…" else cleaned
            "ठीक है $title, मैंने यह नोट सेव कर लिया है: \"$preview\"।"
        } else {
            "$title, नोट सेव करने में दिक्कत आई — कृपया दोबारा प्रयास करें।"
        }
    }

    private fun recallNotesIo(context: Context, searchQuery: String?, title: String): String {
        val notes = runCatching {
            val db = helper(context).readableDatabase
            val list = mutableListOf<UserNoteEntry>()
            val selection = if (!searchQuery.isNullOrBlank()) "$COL_CONTENT LIKE ?" else null
            val args = if (!searchQuery.isNullOrBlank()) arrayOf("%${searchQuery.trim()}%") else null
            db.query(
                TABLE_NOTES,
                arrayOf(COL_ID, COL_CONTENT, COL_TS),
                selection,
                args,
                null,
                null,
                "$COL_TS DESC",
                "6",
            ).use { c ->
                while (c.moveToNext()) {
                    list.add(
                        UserNoteEntry(
                            id = c.getLong(0),
                            content = c.getString(1),
                            createdAtMs = c.getLong(2),
                        ),
                    )
                }
            }
            list
        }.getOrDefault(emptyList())

        if (notes.isEmpty()) {
            return "$title, अभी आपका कोई सेव किया हुआ नोट नहीं है।"
        }

        val summary = notes.mapIndexed { idx, entry ->
            val shortBody = if (entry.content.length > 100) entry.content.take(100).trimEnd() + "…" else entry.content
            "${idx + 1}. $shortBody"
        }.joinToString("\n")
        return "$title, आपके हाल के ${notes.size} सेव नोट्स:\n$summary"
    }

    private fun deleteNotesIo(
        context: Context,
        searchQuery: String?,
        clearAll: Boolean,
        title: String,
    ): String {
        val deletedCount = runCatching {
            val db = helper(context).writableDatabase
            when {
                clearAll -> db.delete(TABLE_NOTES, null, null)
                !searchQuery.isNullOrBlank() -> db.delete(TABLE_NOTES, "$COL_CONTENT LIKE ?", arrayOf("%${searchQuery.trim()}%"))
                else -> {
                    val latestId = db.rawQuery(
                        "SELECT $COL_ID FROM $TABLE_NOTES ORDER BY $COL_TS DESC LIMIT 1",
                        null,
                    ).use { c -> if (c.moveToFirst()) c.getLong(0) else -1L }
                    if (latestId > 0L) {
                        db.delete(TABLE_NOTES, "$COL_ID = ?", arrayOf(latestId.toString()))
                    } else {
                        0
                    }
                }
            }
        }.getOrDefault(0)

        return when {
            deletedCount <= 0 -> "$title, हटाने के लिए कोई सेव नोट नहीं मिला।"
            clearAll -> "ठीक है $title, सभी $deletedCount सेव नोट्स हटा दिए हैं।"
            else -> "ठीक है $title, आखिरी नोट हटा दिया है।"
        }
    }
}
