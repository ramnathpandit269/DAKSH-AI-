package com.daksh.assistant.notifications

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RadarMessage(
    val id: Long,
    val notifKey: String,
    val packageName: String,
    val appName: String,
    val sender: String,
    val messageText: String,
    val timestamp: Long,
    val isRead: Boolean,
)

data class RadarQuery(
    val appFilterPackage: String? = null,
    val appFilterLabel: String? = null,
)

data class RadarQueryReply(
    val replyHi: String,
    val needsNotificationAccess: Boolean = false,
)

/**
 * Local-only SQLite store for unread incoming messaging notifications (0 API calls, 0 cloud upload).
 * Uses a dedicated database so Room's chat history schema is never altered or migrated.
 * All read/write calls should be invoked off the Main thread (Dispatchers.IO).
 */
object NotificationRadarStore {

    private const val DB_NAME = "daksh_notification_radar.db"
    private const val DB_VERSION = 1
    private const val TABLE_MESSAGES = "radar_messages"

    private const val COL_ID = "id"
    private const val COL_NOTIF_KEY = "notif_key"
    private const val COL_PKG = "package_name"
    private const val COL_APP_NAME = "app_name"
    private const val COL_SENDER = "sender"
    private const val COL_TEXT = "message_text"
    private const val COL_TS = "timestamp"
    private const val COL_READ = "is_read"

    const val PKG_WHATSAPP = "com.whatsapp"
    const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val PKG_GMAIL = "com.google.android.gm"

    private val _unreadCountFlow = MutableStateFlow(0)
    val unreadCountFlow: StateFlow<Int> = _unreadCountFlow.asStateFlow()

    private val _notificationAccessNeededFlow = MutableStateFlow(false)
    val notificationAccessNeededFlow: StateFlow<Boolean> = _notificationAccessNeededFlow.asStateFlow()

    fun setNotificationAccessNeeded(needed: Boolean) {
        _notificationAccessNeededFlow.value = needed
    }

    @Volatile
    private var dbHelper: RadarDbHelper? = null

    private fun helper(context: Context): RadarDbHelper {
        dbHelper?.let { return it }
        return synchronized(this) {
            dbHelper ?: RadarDbHelper(context.applicationContext).also { dbHelper = it }
        }
    }

    private class RadarDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS $TABLE_MESSAGES (
                    $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                    $COL_NOTIF_KEY TEXT NOT NULL UNIQUE,
                    $COL_PKG TEXT NOT NULL,
                    $COL_APP_NAME TEXT NOT NULL,
                    $COL_SENDER TEXT NOT NULL,
                    $COL_TEXT TEXT NOT NULL,
                    $COL_TS INTEGER NOT NULL,
                    $COL_READ INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_radar_read_ts ON $TABLE_MESSAGES ($COL_READ, $COL_TS DESC)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Keep existing local records intact on schema upgrades.
        }
    }

    private val MESSAGE_CHECK_REGEX = Regex(
        "(किसने\\s*(?:मैसेज|मेसेज|संदेश)|किसका\\s*(?:मैसेज|मेसेज|संदेश)|कोई\\s*नया\\s*(?:मैसेज|मेसेज|संदेश)|नए\\s*(?:मैसेज|मेसेज)|मैसेज\\s*(?:चेक|देख|पढ़|सुना|बता|दिखा|आया|आए|आये)|मेसेज\\s*(?:चेक|देख|पढ़|सुना|बता|दिखा|आया)|अनपढ़े\\s*(?:मैसेज|मेसेज)|(?:whatsapp|व्हाट्सएप|वॉट्सएप|instagram|इंस्टाग्राम|telegram|टेलीग्राम|messenger|मैसेंजर)\\s*(?:par|pe|पर|के|का|की|से|में)?\\s*(?:किसने|किसका|कोई|मैसेज|मेसेज|संदेश|पढ़|सुना|चेक|बता|दिखा|kisne|kiska|koi|message|msg|padh|read|check|batao|dikhao)|(?:मेरा|मेरे)\\s*(?:whatsapp|व्हाट्सएप|मैसेज|मेसेज)\\s*(?:पढ़|चेक|देख|बता|सुना)|who\\s+messaged|any\\s+new\\s+message|check\\s+(?:my\\s+)?(?:messages?|whatsapp|instagram)|read\\s+(?:my\\s+)?(?:messages?|whatsapp|instagram)|unread\\s+messages?|sms\\s*(?:check|padh|read|aaya|आया))",
        RegexOption.IGNORE_CASE,
    )

    private val ACTION_SEND_EXCLUSION_REGEX = Regex(
        "(भेजो|भेज\\s*दो|करो|कर\\s*दो|रिप्लाई|जवाब|send\\s+message|reply\\s+to|type\\s+message)",
        RegexOption.IGNORE_CASE,
    )

    private val SENSITIVE_MESSAGE_REGEX = Regex(
        "(\\botp\\b|ओटीपी|one\\s*time\\s*password|\\bpin\\b|पिन|upi\\s*pin|cvv|passcode|password|पासवर्ड|a/c\\s*debited|debited|credited|account\\s*no|bank\\s*alert|netbanking)",
        RegexOption.IGNORE_CASE,
    )

    fun isSensitiveMessage(text: String): Boolean {
        return text.isNotBlank() && SENSITIVE_MESSAGE_REGEX.containsMatchIn(text)
    }

    fun classifyQuery(rawInput: String): RadarQuery? {
        val clean = rawInput.trim()
        if (clean.isEmpty()) return null
        if (ACTION_SEND_EXCLUSION_REGEX.containsMatchIn(clean)) return null
        if (!MESSAGE_CHECK_REGEX.containsMatchIn(clean)) return null

        val lower = clean.lowercase()
        return when {
            lower.contains("whatsapp business") || lower.contains("व्हाट्सएप बिजनेस") ->
                RadarQuery(PKG_WHATSAPP_BUSINESS, "WhatsApp Business")
            lower.contains("whatsapp") || lower.contains("व्हाट्सएप") || lower.contains("वॉट्सएप") ->
                RadarQuery(PKG_WHATSAPP, "WhatsApp")
            lower.contains("instagram") || lower.contains("इंस्टाग्राम") ->
                RadarQuery(MessagingApp.INSTAGRAM.packageName, "Instagram")
            lower.contains("messenger") || lower.contains("मैसेंजर") ->
                RadarQuery(MessagingApp.MESSENGER.packageName, "Messenger")
            lower.contains("telegram") || lower.contains("टेलीग्राम") ->
                RadarQuery(MessagingApp.TELEGRAM.packageName, "Telegram")
            lower.contains("sms") || lower.contains("एसएमएस") ->
                RadarQuery("sms_group", "SMS")
            else -> RadarQuery(null, null)
        }
    }

    fun upsertUnread(
        context: Context,
        notifKey: String,
        packageName: String,
        appName: String,
        sender: String,
        messageText: String,
        timestamp: Long,
    ) {
        if (notifKey.isBlank() || sender.isBlank() || messageText.isBlank()) return
        if (MessagingApp.resolveForPackage(context, packageName) == null) return
        if (isSensitiveMessage(messageText) || isSensitiveMessage(sender)) return
        runCatching {
            val db = helper(context).writableDatabase
            val cv = ContentValues().apply {
                put(COL_NOTIF_KEY, notifKey)
                put(COL_PKG, packageName)
                put(COL_APP_NAME, appName)
                put(COL_SENDER, sender.take(80))
                put(COL_TEXT, messageText.take(280))
                put(COL_TS, timestamp)
                put(COL_READ, 0)
            }
            db.insertWithOnConflict(TABLE_MESSAGES, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            // Keep store compact: trim rows older than 7 days
            val cutoff = System.currentTimeMillis() - (7L * 24L * 60L * 60L * 1000L)
            db.delete(TABLE_MESSAGES, "$COL_TS < ?", arrayOf(cutoff.toString()))
            _unreadCountFlow.value = queryUnreadCountInternal(db)
        }
    }

    fun markReadByKey(context: Context, notifKey: String) {
        if (notifKey.isBlank()) return
        runCatching {
            val db = helper(context).writableDatabase
            val cv = ContentValues().apply { put(COL_READ, 1) }
            db.update(TABLE_MESSAGES, cv, "$COL_NOTIF_KEY = ?", arrayOf(notifKey))
            _unreadCountFlow.value = queryUnreadCountInternal(db)
        }
    }

    fun getUnreadCount(context: Context): Int {
        return runCatching {
            val count = queryUnreadCountInternal(helper(context).readableDatabase)
            _unreadCountFlow.value = count
            count
        }.getOrDefault(0)
    }

    fun getUnreadMessages(
        context: Context,
        appFilterPackage: String? = null,
        limit: Int = 30,
    ): List<RadarMessage> {
        return runCatching {
            val db = helper(context).readableDatabase
            val selection: String?
            val args: Array<String>?
            when {
                appFilterPackage == "sms_group" -> {
                    selection = "$COL_READ = 0 AND $COL_APP_NAME = ?"
                    args = arrayOf(MessagingApp.SMS_DEFAULT.displayName)
                }
                !appFilterPackage.isNullOrBlank() -> {
                    selection = "$COL_READ = 0 AND $COL_PKG = ?"
                    args = arrayOf(appFilterPackage)
                }
                else -> {
                    selection = "$COL_READ = 0"
                    args = null
                }
            }
            val list = mutableListOf<RadarMessage>()
            db.query(
                TABLE_MESSAGES,
                null,
                selection,
                args,
                null,
                null,
                "$COL_TS DESC",
                limit.toString(),
            ).use { cursor ->
                val idxId = cursor.getColumnIndexOrThrow(COL_ID)
                val idxKey = cursor.getColumnIndexOrThrow(COL_NOTIF_KEY)
                val idxPkg = cursor.getColumnIndexOrThrow(COL_PKG)
                val idxApp = cursor.getColumnIndexOrThrow(COL_APP_NAME)
                val idxSender = cursor.getColumnIndexOrThrow(COL_SENDER)
                val idxText = cursor.getColumnIndexOrThrow(COL_TEXT)
                val idxTs = cursor.getColumnIndexOrThrow(COL_TS)
                val idxRead = cursor.getColumnIndexOrThrow(COL_READ)
                while (cursor.moveToNext()) {
                    list.add(
                        RadarMessage(
                            id = cursor.getLong(idxId),
                            notifKey = cursor.getString(idxKey),
                            packageName = cursor.getString(idxPkg),
                            appName = cursor.getString(idxApp),
                            sender = cursor.getString(idxSender),
                            messageText = cursor.getString(idxText),
                            timestamp = cursor.getLong(idxTs),
                            isRead = cursor.getInt(idxRead) != 0,
                        ),
                    )
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    fun queryAndFormatHindi(
        context: Context,
        query: RadarQuery,
        userTitle: String,
        fromOverlay: Boolean = false,
    ): RadarQueryReply {
        val safeTitle = userTitle.trim().ifBlank { "दोस्त" }
        val enabled = NotificationRadarService.isEnabledInSettings(context)
        if (!enabled) {
            setNotificationAccessNeeded(true)
            val hint = if (fromOverlay) {
                "Daksh ऐप खोलकर Notification Access अनुमति दें।"
            } else {
                "नीचे दिए बटन से सीधे अनुमति दें।"
            }
            return RadarQueryReply(
                replyHi = "$safeTitle, अनपढ़े मैसेज देखने के लिए एक बार Notification Access परमिशन चाहिए। $hint",
                needsNotificationAccess = true,
            )
        }
        setNotificationAccessNeeded(false)

        val unread = getUnreadMessages(context, query.appFilterPackage, limit = 40)
        if (unread.isEmpty()) {
            val where = query.appFilterLabel ?: "किसी भी ऐप"
            return RadarQueryReply(
                replyHi = "अभी $where पर कोई नया अनपढ़ा मैसेज नहीं है, $safeTitle।",
                needsNotificationAccess = false,
            )
        }

        val uniqueSenders = unread.map { it.sender.trim() }.filter { it.isNotEmpty() }.distinct()
        val senderCount = uniqueSenders.size
        val namesFormatted = when {
            senderCount == 1 -> uniqueSenders[0]
            senderCount == 2 -> "${uniqueSenders[0]} और ${uniqueSenders[1]}"
            senderCount == 3 -> "${uniqueSenders[0]}, ${uniqueSenders[1]} और ${uniqueSenders[2]}"
            else -> "${uniqueSenders[0]}, ${uniqueSenders[1]}, ${uniqueSenders[2]} और ${senderCount - 3} अन्य"
        }

        val appText = query.appFilterLabel ?: unread.first().appName

        val reply = if (senderCount == 1) {
            val latestMsg = unread.first().messageText.trim().take(120)
            "अभी $appText पर $namesFormatted का नया मैसेज है: \"$latestMsg\"।"
        } else {
            "अभी $appText पर $senderCount लोगों के मैसेज अनपढ़े हैं: $namesFormatted।"
        }
        return RadarQueryReply(replyHi = reply, needsNotificationAccess = false)
    }

    private fun queryUnreadCountInternal(db: SQLiteDatabase): Int {
        return db.rawQuery(
            "SELECT COUNT(*) FROM $TABLE_MESSAGES WHERE $COL_READ = 0",
            null,
        ).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }
}
