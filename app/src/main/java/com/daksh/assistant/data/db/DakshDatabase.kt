package com.daksh.assistant.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [ChatSession::class, ChatMessage::class, UserMemoryFact::class],
    version = 2,
    exportSchema = false,
)
abstract class DakshDatabase : RoomDatabase() {

    abstract fun chatDao(): ChatDao
    abstract fun userMemoryDao(): UserMemoryDao

    companion object {
        private const val DB_NAME = "daksh_chat_memory.db"

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS user_memory_facts (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        factKey TEXT NOT NULL,
                        category TEXT NOT NULL,
                        factText TEXT NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_user_memory_facts_factKey ON user_memory_facts (factKey)",
                )
            }
        }

        @Volatile
        private var instance: DakshDatabase? = null

        fun getInstance(context: Context): DakshDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DakshDatabase::class.java,
                    DB_NAME,
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
