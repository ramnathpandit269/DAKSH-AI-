package com.daksh.assistant.data.db

import kotlinx.coroutines.flow.Flow
import java.util.UUID

class ChatRepository(private val chatDao: ChatDao) {

    val allSessions: Flow<List<ChatSession>> = chatDao.observeAllSessions()

    fun observeMessages(chatId: String): Flow<List<ChatMessage>> =
        chatDao.observeMessagesForSession(chatId)

    suspend fun ensureActiveSession(): ChatSession {
        return chatDao.getLatestSession() ?: createNewSession()
    }

    suspend fun createNewSession(initialTitle: String = ChatSession.DEFAULT_TITLE): ChatSession {
        val session = ChatSession(
            chatId = UUID.randomUUID().toString(),
            title = initialTitle.trim().ifBlank { ChatSession.DEFAULT_TITLE },
            updatedAt = System.currentTimeMillis(),
        )
        chatDao.upsertSession(session)
        return session
    }

    suspend fun getSession(chatId: String): ChatSession? =
        chatDao.getSessionById(chatId)

    /**
     * Inserts a message and returns true if this was the very first user message in the session
     * (so callers can trigger a lightweight background 3-4 word auto-title call).
     */
    suspend fun insertMessage(
        chatId: String,
        role: String,
        content: String,
    ): Pair<Long, Boolean> {
        val cleaned = content.trim()
        if (cleaned.isEmpty()) return -1L to false
        val existingCount = chatDao.countMessagesInSession(chatId)
        val now = System.currentTimeMillis()
        if (chatDao.getSessionById(chatId) == null) {
            chatDao.upsertSession(ChatSession(chatId = chatId, updatedAt = now))
        }
        val id = chatDao.insertMessage(
            ChatMessage(
                chatId = chatId,
                role = role,
                content = cleaned,
                timestamp = now,
            ),
        )
        chatDao.touchSession(chatId, now)
        val isFirstUserMessage = role == ChatMessage.ROLE_USER && existingCount == 0
        return id to isFirstUserMessage
    }

    /**
     * Returns the last [limit] messages of [chatId] in chronological order (oldest -> newest)
     * as (role, content) pairs ready to send as API conversation context.
     */
    suspend fun getContextMessages(
        chatId: String,
        limit: Int = DEFAULT_CONTEXT_WINDOW,
    ): List<Pair<String, String>> {
        val safeLimit = limit.coerceIn(1, 20)
        return chatDao.getRecentMessagesDesc(chatId, safeLimit)
            .asReversed()
            .map { it.role to it.content }
    }

    suspend fun updateTitle(chatId: String, newTitle: String) {
        val cleaned = newTitle
            .replace(Regex("[\"'`*#]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
            .split(" ")
            .take(5)
            .joinToString(" ")
            .take(48)
        if (cleaned.isNotEmpty()) {
            chatDao.updateSessionTitle(chatId, cleaned)
        }
    }

    suspend fun clearMessages(chatId: String) {
        chatDao.clearMessagesForSession(chatId)
        chatDao.updateSessionTitle(chatId, ChatSession.DEFAULT_TITLE)
    }

    suspend fun deleteSession(chatId: String) {
        chatDao.deleteSession(chatId)
    }

    companion object {
        const val DEFAULT_CONTEXT_WINDOW = 10
    }
}
