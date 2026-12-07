package com.zxergram.adapter.messaging

import com.zxergram.adapter.auth.ZxergramSessionCoordinator
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Thread-safe asynchronous facade intended for native Telegram-UI controllers.
 *
 * UI code should depend on this repository interface instead of calling
 * Telegram MessagesController/ConnectionsManager for ZXERGRAM accounts.
 * All callbacks are delivered on the supplied callbackExecutor (main-thread
 * executor in the Android host). The repository never exposes Telegram TL
 * types and never persists a Telegram account/session.
 */
class ZxergramNativeMessagingRepository(
    private val sessions: ZxergramSessionCoordinator,
    private val messaging: ZxergramMessagingGateway,
    private val realtime: ZxergramRealtimeGateway,
    private val io: ExecutorService = Executors.newFixedThreadPool(3),
    private val callbackExecutor: Executor
) : AutoCloseable {

    fun loadInbox(callback: Callback<List<ZxergramConversation>>) = submit(callback) { token ->
        messaging.conversations(token)
    }

    fun loadMessages(
        conversationId: String,
        before: String? = null,
        limit: Int = 30,
        callback: Callback<ZxergramMessagePage>
    ) = submit(callback) { token ->
        messaging.messages(token, conversationId, before, limit)
    }

    fun sendMessage(
        conversationId: String,
        body: String,
        replyToMessageId: String? = null,
        callback: Callback<ZxergramMessage>
    ) = submit(callback) { token ->
        messaging.sendMessage(token, conversationId, body, replyToMessageId)
    }

    fun editMessage(
        conversationId: String,
        messageId: String,
        body: String,
        callback: Callback<ZxergramMessage>
    ) = submit(callback) { token ->
        messaging.editMessage(token, conversationId, messageId, body)
    }

    fun deleteMessage(
        conversationId: String,
        messageId: String,
        callback: Callback<Boolean>
    ) = submit(callback) { token ->
        messaging.deleteMessage(token, conversationId, messageId)
    }

    fun markRead(
        conversationId: String,
        callback: Callback<Int>
    ) = submit(callback) { token ->
        messaging.markConversationRead(token, conversationId)
    }

    fun loadReactions(
        messageId: String,
        callback: Callback<List<ZxergramReaction>>
    ) = submit(callback) { token ->
        messaging.reactions(token, messageId)
    }

    fun addReaction(
        messageId: String,
        emoji: String,
        callback: Callback<Boolean>
    ) = submit(callback) { token ->
        messaging.addReaction(token, messageId, emoji)
    }

    fun removeReaction(
        messageId: String,
        emoji: String,
        callback: Callback<Boolean>
    ) = submit(callback) { token ->
        messaging.removeReaction(token, messageId, emoji)
    }

    fun connectRealtime(listener: ZxergramRealtimeGateway.Listener, callback: Callback<okhttp3.WebSocket>) {
        submit(callback) { token -> realtime.connect(token, listener) }
    }

    private fun <T> submit(callback: Callback<T>, operation: (String) -> T) {
        io.execute {
            val result = runCatching {
                val token = sessions.validAccessToken()
                    ?: throw IOException("No active ZXERGRAM session")
                operation(token)
            }
            callbackExecutor.execute {
                result.fold(callback::onSuccess, callback::onError)
            }
        }
    }

    override fun close() {
        io.shutdown()
    }

    interface Callback<T> {
        fun onSuccess(value: T)
        fun onError(error: Throwable)
    }
}
