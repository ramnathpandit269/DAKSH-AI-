package com.daksh.assistant.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {

    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC")
    fun observeAllSessions(): Flow<List<ChatSession>>

    @Query("SELECT * FROM chat_sessions ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatestSession(): ChatSession?

    @Query("SELECT * FROM chat_sessions WHERE chatId = :chatId LIMIT 1")
    suspend fun getSessionById(chatId: String): ChatSession?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSession(session: ChatSession)

    @Query("UPDATE chat_sessions SET title = :title, updatedAt = :updatedAt WHERE chatId = :chatId")
    suspend fun updateSessionTitle(chatId: String, title: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE chat_sessions SET updatedAt = :updatedAt WHERE chatId = :chatId")
    suspend fun touchSession(chatId: String, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM chat_sessions WHERE chatId = :chatId")
    suspend fun deleteSession(chatId: String)

    @Query("SELECT * FROM chat_messages WHERE chatId = :chatId ORDER BY timestamp ASC, id ASC")
    fun observeMessagesForSession(chatId: String): Flow<List<ChatMessage>>

    @Query("SELECT * FROM chat_messages WHERE chatId = :chatId ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecentMessagesDesc(chatId: String, limit: Int): List<ChatMessage>

    @Query("SELECT COUNT(*) FROM chat_messages WHERE chatId = :chatId")
    suspend fun countMessagesInSession(chatId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: ChatMessage): Long

    @Query("DELETE FROM chat_messages WHERE chatId = :chatId")
    suspend fun clearMessagesForSession(chatId: String)
}

@Dao
interface UserMemoryDao {

    @Query("SELECT * FROM user_memory_facts ORDER BY updatedAt DESC")
    fun observeAllFacts(): Flow<List<UserMemoryFact>>

    @Query("SELECT * FROM user_memory_facts ORDER BY updatedAt DESC")
    suspend fun getAllFacts(): List<UserMemoryFact>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFact(fact: UserMemoryFact): Long

    @Query("DELETE FROM user_memory_facts WHERE id = :id")
    suspend fun deleteFactById(id: Long)

    @Query("DELETE FROM user_memory_facts")
    suspend fun clearAllFacts()
}

