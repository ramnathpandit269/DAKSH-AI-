package com.daksh.assistant.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ChatSession::class, ChatMessage::class],
    version = 1,
    exportSchema = false,
)
abstract class DakshDatabase : RoomDatabase() {

    abstract fun chatDao(): ChatDao

    companion object {
        private const val DB_NAME = "daksh_chat_memory.db"

        @Volatile
        private var instance: DakshDatabase? = null

        fun getInstance(context: Context): DakshDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DakshDatabase::class.java,
                    DB_NAME,
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
