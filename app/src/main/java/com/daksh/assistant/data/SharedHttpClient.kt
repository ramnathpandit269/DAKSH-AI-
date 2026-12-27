package com.daksh.assistant.data

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

/**
 * Single shared HTTP/2 OkHttpClient reused across all Gemini/Gemma API calls.
 * Keeps a warm ConnectionPool (5 idle connections, 5 min keep-alive) so TLS
 * handshakes are NOT repeated on every message, saving ~0.5s–1s per call.
 */
object SharedHttpClient {

    private val connectionPool = ConnectionPool(5, 5, TimeUnit.MINUTES)

    val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .connectionPool(connectionPool)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * Streaming variant sharing the EXACT same ConnectionPool and Dispatcher
     * as [apiClient], only widening the read timeout for SSE streams.
     */
    val streamingClient: OkHttpClient by lazy {
        apiClient.newBuilder()
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
