package com.zxergram.adapter.messaging

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Authenticated realtime transport for ZXERGRAM-native events.
 *
 * The access token is sent in the Authorization header, never in the URL.
 * The current API fanout is process-local; this client does not imply durable
 * delivery or multi-instance presence guarantees.
 */
class ZxergramRealtimeGateway(
    private val httpsBaseUrl: String,
    private val connectTimeoutSeconds: Long = 15
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    init {
        require(httpsBaseUrl.startsWith("https://", ignoreCase = true)) {
            "ZXERGRAM realtime requires HTTPS/WSS"
        }
        require(connectTimeoutSeconds > 0)
    }

    fun connect(accessToken: String, listener: Listener): WebSocket {
        require(accessToken.isNotBlank()) { "A ZXERGRAM access token is required" }
        val url = httpsBaseUrl.trimEnd('/') + "/v1/realtime"
        val request = Request.Builder()
            .url(url.replaceFirst(Regex("^https://", RegexOption.IGNORE_CASE), "wss://"))
            .header("Authorization", "Bearer $accessToken")
            .header("Cache-Control", "no-store")
            .build()
        return client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                listener.onConnected()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    listener.onProtocolError("Invalid realtime event JSON")
                    return
                }
                listener.onEvent(event)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                listener.onProtocolError("Binary realtime events are unsupported")
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                listener.onClosing(code, reason)
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                listener.onClosed(code, reason)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                listener.onFailure(t, response?.code)
            }
        })
    }

    fun sendTypingStart(socket: WebSocket, conversationId: String): Boolean =
        sendTyping(socket, "typing.start", conversationId)

    fun sendTypingStop(socket: WebSocket, conversationId: String): Boolean =
        sendTyping(socket, "typing.stop", conversationId)

    private fun sendTyping(socket: WebSocket, type: String, conversationId: String): Boolean {
        require(UUID_PATTERN.matches(conversationId)) { "Invalid ZXERGRAM conversation identifier" }
        return socket.send(JSONObject()
            .put("type", type)
            .put("conversationId", conversationId)
            .toString())
    }

    fun close(socket: WebSocket, reason: String = "client_closed") {
        socket.close(1000, reason.take(120))
    }

    interface Listener {
        fun onConnected()
        fun onEvent(event: JSONObject)
        fun onClosing(code: Int, reason: String) {}
        fun onClosed(code: Int, reason: String) {}
        fun onFailure(error: Throwable, httpStatus: Int?) {}
        fun onProtocolError(message: String) {}
    }

    companion object {
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
    }
}
