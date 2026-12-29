package com.daksh.assistant.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "chat_sessions")
data class ChatSession(
    @PrimaryKey val chatId: String = UUID.randomUUID().toString(),
    val title: String = DEFAULT_TITLE,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    companion object {
        const val DEFAULT_TITLE = "नई चैट"
    }
}

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSession::class,
            parentColumns = ["chatId"],
            childColumns = ["chatId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["chatId"]), Index(value = ["timestamp"])],
)
data class ChatMessage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val chatId: String,
    val role: String, // "user" or "assistant"
    val content: String,
    val timestamp: Long = System.currentTimeMillis(),
) {
    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
    }
}

@Entity(
    tableName = "user_memory_facts",
    indices = [Index(value = ["factKey"], unique = true)],
)
data class UserMemoryFact(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val factKey: String,
    val category: String,
    val factText: String,
    val updatedAt: Long = System.currentTimeMillis(),
)

