package com.zxergram.adapter.messaging

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * First ZXERGRAM-native messaging seam for the preserved Android UI.
 * Every request is authorized by a ZXERGRAM access token and goes only to
 * the configured HTTPS ZXERGRAM API. It never creates Telegram TL objects.
 */
class ZxergramMessagingGateway(
    private val baseUrl: String,
    private val connectTimeoutMs: Long = 15,
    private val readTimeoutMs: Long = 20
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutMs, TimeUnit.SECONDS)
        .readTimeout(readTimeoutMs, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    init {
        require(baseUrl.startsWith("https://", ignoreCase = true)) {
            "ZXERGRAM messaging requires HTTPS"
        }
        require(connectTimeoutMs > 0 && readTimeoutMs > 0)
    }

    fun searchUsers(accessToken: String, query: String): List<ZxergramUser> {
        val normalized = query.trim()
        if (normalized.length < 2) return emptyList()
        require(normalized.length <= 40)
        val result = request("GET", "/v1/users/search?q=${encode(normalized)}", accessToken)
        val array = result.optJSONArray("users") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { user ->
                ZxergramUser(
                    id = user.optString("id"),
                    displayName = user.optString("display_name"),
                    username = user.nullableString("username"),
                    verified = user.optBoolean("verified"),
                    major = user.optBoolean("major"),
                    official = user.optBoolean("official"),
                    creator = user.optBoolean("creator")
                )
            }
        }
    }

    fun createConversation(
        accessToken: String,
        memberIds: List<String>,
        kind: String? = null,
        title: String? = null
    ): ZxergramConversationCreated {
        require(memberIds.isNotEmpty() && memberIds.size <= 99)
        memberIds.forEach(::requireUuid)
        require(kind == null || kind in setOf("direct", "group"))
        require(title == null || title.length in 1..80)
        val payload = JSONObject().put("memberIds", JSONArray(memberIds))
        if (kind != null) payload.put("kind", kind)
        if (title != null) payload.put("title", title)
        val result = request("POST", "/v1/conversations", accessToken, payload)
        val id = result.optString("id")
        val createdKind = result.optString("kind", kind ?: if (memberIds.size == 1) "direct" else "group")
        if (id.isBlank()) throw IOException("ZXERGRAM API omitted the conversation identifier")
        requireUuid(id)
        return ZxergramConversationCreated(id, createdKind, result.optBoolean("existing"))
    }

    fun conversations(accessToken: String): List<ZxergramConversation> {
        val array = request("GET", "/v1/conversations", accessToken)
            .optJSONArray("conversations") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.toConversation()
        }
    }

    fun messages(
        accessToken: String,
        conversationId: String,
        before: String? = null,
        limit: Int = 30,
        beforeId: String? = null
    ): ZxergramMessagePage {
        requireUuid(conversationId)
        val query = buildString {
            append("?limit=").append(limit.coerceIn(1, 100))
            if (!before.isNullOrBlank()) {
                append("&before=").append(encode(before))
                require(!beforeId.isNullOrBlank()) { "A message ID is required for a stable pagination cursor" }
                requireUuid(beforeId)
                append("&beforeId=").append(encode(beforeId))
            } else {
                require(beforeId.isNullOrBlank()) { "A message timestamp is required with the cursor ID" }
            }
        }
        val result = request(
            "GET",
            "/v1/conversations/$conversationId/messages$query",
            accessToken
        )
        val array = result.optJSONArray("messages") ?: JSONArray()
        val items = (0 until array.length()).mapNotNull { array.optJSONObject(it)?.toMessage() }
        return ZxergramMessagePage(items, result.optBoolean("hasMore"))
    }

    fun sendMessage(
        accessToken: String,
        conversationId: String,
        body: String,
        replyToMessageId: String? = null
    ): ZxergramMessage {
        requireUuid(conversationId)
        require(body.isNotBlank() && body.length <= 4096)
        val payload = JSONObject().put("body", body)
        if (!replyToMessageId.isNullOrBlank()) {
            requireUuid(replyToMessageId)
            payload.put("replyToMessageId", replyToMessageId)
        }
        val message = request(
            "POST",
            "/v1/conversations/$conversationId/messages",
            accessToken,
            payload
        ).optJSONObject("message") ?: throw IOException("ZXERGRAM API omitted the sent message")
        return message.toMessage()
    }

    fun sendSticker(
        accessToken: String,
        conversationId: String,
        stickerId: String
    ): ZxergramMessage {
        requireUuid(conversationId)
        requireUuid(stickerId)
        val message = request(
            "POST",
            "/v1/conversations/$conversationId/stickers",
            accessToken,
            JSONObject().put("stickerId", stickerId)
        ).optJSONObject("message") ?: throw IOException("ZXERGRAM API omitted the sticker message")
        return message.toMessage()
    }

    fun forwardMessage(
        accessToken: String,
        sourceConversationId: String,
        sourceMessageId: String,
        destinationConversationId: String
    ): ZxergramMessage {
        requireUuid(sourceConversationId)
        requireUuid(sourceMessageId)
        requireUuid(destinationConversationId)
        val message = request(
            "POST",
            "/v1/conversations/$destinationConversationId/forward",
            accessToken,
            JSONObject()
                .put("sourceConversationId", sourceConversationId)
                .put("sourceMessageId", sourceMessageId)
        ).optJSONObject("message") ?: throw IOException("ZXERGRAM API omitted the forwarded message")
        return message.toMessage()
    }

    fun editMessage(
        accessToken: String,
        conversationId: String,
        messageId: String,
        body: String
    ): ZxergramMessage {
        requireUuid(conversationId)
        requireUuid(messageId)
        require(body.isNotBlank() && body.length <= 4096)
        val message = request(
            "PATCH",
            "/v1/conversations/$conversationId/messages/$messageId",
            accessToken,
            JSONObject().put("body", body)
        ).optJSONObject("message") ?: throw IOException("ZXERGRAM API omitted the edited message")
        return message.toMessage()
    }

    fun deleteMessage(accessToken: String, conversationId: String, messageId: String): Boolean {
        requireUuid(conversationId)
        requireUuid(messageId)
        return request(
            "DELETE",
            "/v1/conversations/$conversationId/messages/$messageId",
            accessToken
        ).optBoolean("deleted")
    }

    fun markConversationRead(accessToken: String, conversationId: String): Int {
        requireUuid(conversationId)
        return request(
            "POST",
            "/v1/conversations/$conversationId/read",
            accessToken,
            JSONObject()
        ).optInt("markedRead")
    }

    fun pinnedMessage(accessToken: String, conversationId: String): ZxergramPinnedMessage? {
        requireUuid(conversationId)
        val pin = request("GET", "/v1/conversations/$conversationId/pin", accessToken)
            .optJSONObject("pin") ?: return null
        return ZxergramPinnedMessage(
            messageId = pin.optString("messageId"),
            senderId = pin.optString("senderId"),
            body = pin.optString("body"),
            pinnedAt = pin.optString("pinnedAt")
        )
    }

    fun pinMessage(accessToken: String, conversationId: String, messageId: String): Boolean {
        requireUuid(conversationId)
        requireUuid(messageId)
        return request("PUT", "/v1/conversations/$conversationId/pin/$messageId", accessToken)
            .optBoolean("pinned")
    }

    fun unpinMessage(accessToken: String, conversationId: String): Boolean {
        requireUuid(conversationId)
        return request("DELETE", "/v1/conversations/$conversationId/pin", accessToken)
            .optBoolean("unpinned")
    }

    fun reactions(accessToken: String, messageId: String): List<ZxergramReaction> {
        requireUuid(messageId)
        val array = request(
            "GET",
            "/v1/messages/$messageId/reactions",
            accessToken
        ).optJSONArray("reactions") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let {
                ZxergramReaction(
                    emoji = it.optString("emoji"),
                    count = it.optInt("count"),
                    reactedByMe = it.optBoolean("reactedByMe")
                )
            }
        }
    }

    fun addReaction(accessToken: String, messageId: String, emoji: String): Boolean {
        requireUuid(messageId)
        require(emoji in ALLOWED_REACTIONS) { "Unsupported ZXERGRAM reaction" }
        return request(
            "PUT",
            "/v1/messages/$messageId/reactions",
            accessToken,
            JSONObject().put("emoji", emoji)
        ).optBoolean("added")
    }

    fun removeReaction(accessToken: String, messageId: String, emoji: String): Boolean {
        requireUuid(messageId)
        require(emoji in ALLOWED_REACTIONS) { "Unsupported ZXERGRAM reaction" }
        return request(
            "DELETE",
            "/v1/messages/$messageId/reactions?emoji=${encode(emoji)}",
            accessToken
        ).optBoolean("removed")
    }

    private fun request(
        method: String,
        path: String,
        accessToken: String,
        body: JSONObject? = null
    ): JSONObject {
        require(accessToken.isNotBlank()) { "A ZXERGRAM access token is required" }
        val payload = body?.toString()?.toRequestBody(jsonType)
        val builder = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $accessToken")
            .method(method, payload)
        val response = client.newCall(builder.build()).execute()
        response.use {
            val status = it.code
            val raw = it.body?.string().orEmpty()
            if (!it.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "ZXERGRAM messaging request failed (HTTP $status)" }
                throw ZxergramMessagingException(status, error)
            }
            if (raw.isBlank()) return JSONObject()
            return try {
                JSONObject(raw)
            } catch (_: Exception) {
                throw ZxergramMessagingException(status, "Invalid JSON response from ZXERGRAM API")
            }
        }
    }

    private fun requireUuid(value: String) {
        require(UUID_PATTERN.matches(value)) { "Invalid ZXERGRAM resource identifier" }
    }

    private fun encode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun JSONObject.nullableString(key: String): String? =
        if (isNull(key) || !has(key)) null else optString(key).takeIf(String::isNotBlank)

    private fun JSONObject.toConversation(): ZxergramConversation {
        val membersJson = optJSONArray("members") ?: JSONArray()
        val members = (0 until membersJson.length()).mapNotNull { index ->
            membersJson.optJSONObject(index)?.let { member ->
                ZxergramMember(
                    id = member.optString("id"),
                    displayName = member.optString("displayName"),
                    username = member.nullableString("username"),
                    verified = member.optBoolean("verified"),
                    major = member.optBoolean("major"),
                    official = member.optBoolean("official"),
                    creator = member.optBoolean("creator")
                )
            }
        }
        val last = optJSONObject("last_message")?.let { message ->
            ZxergramMessagePreview(
                id = message.optString("id"),
                senderId = message.optString("senderId"),
                body = message.optString("body"),
                createdAt = message.optString("createdAt")
            )
        }
        return ZxergramConversation(
            id = optString("id"),
            kind = optString("kind"),
            title = nullableString("title"),
            members = members,
            lastMessage = last,
            unreadCount = optInt("unread_count"),
            isBlocked = optBoolean("is_blocked")
        )
    }

    /** Parse the snake_case message payload broadcast by the ZXERGRAM realtime API. */
    fun parseRealtimeMessage(payload: JSONObject): ZxergramMessage = payload.toMessage()

    private fun JSONObject.toMessage(): ZxergramMessage {
        val attachmentJson = optJSONArray("attachments") ?: JSONArray()
        val attachments = (0 until attachmentJson.length()).mapNotNull { index ->
            attachmentJson.optJSONObject(index)?.let {
                ZxergramAttachment(
                    id = it.optString("id"),
                    filename = it.optString("filename"),
                    contentType = it.optString("contentType"),
                    sizeBytes = it.optLong("sizeBytes")
                )
            }
        }
        return ZxergramMessage(
            id = optString("id"),
            conversationId = optString("conversation_id"),
            senderId = optString("sender_id"),
            body = optString("body"),
            createdAt = optString("created_at"),
            editedAt = nullableString("edited_at"),
            replyToMessageId = nullableString("reply_to_message_id"),
            forwardedFromMessageId = nullableString("forwarded_from_message_id"),
            readByCount = optInt("read_by_count"),
            attachments = attachments
        )
    }

    companion object {
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
        private val ALLOWED_REACTIONS = setOf("👍", "❤️", "😂", "😮", "😢", "🔥", "👏", "🎉")
    }
}

data class ZxergramUser(
    val id: String,
    val displayName: String,
    val username: String?,
    val verified: Boolean,
    val major: Boolean,
    val official: Boolean,
    val creator: Boolean
)

data class ZxergramConversationCreated(
    val id: String,
    val kind: String,
    val existing: Boolean
)

data class ZxergramConversation(
    val id: String,
    val kind: String,
    val title: String?,
    val members: List<ZxergramMember>,
    val lastMessage: ZxergramMessagePreview?,
    val unreadCount: Int,
    val isBlocked: Boolean
)

data class ZxergramMember(
    val id: String,
    val displayName: String,
    val username: String?,
    val verified: Boolean,
    val major: Boolean,
    val official: Boolean,
    val creator: Boolean
)

data class ZxergramMessagePreview(
    val id: String,
    val senderId: String,
    val body: String,
    val createdAt: String
)

data class ZxergramMessage(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val body: String,
    val createdAt: String,
    val editedAt: String?,
    val replyToMessageId: String?,
    val forwardedFromMessageId: String?,
    val readByCount: Int,
    val attachments: List<ZxergramAttachment>
)

data class ZxergramAttachment(
    val id: String,
    val filename: String,
    val contentType: String,
    val sizeBytes: Long
)

data class ZxergramMessagePage(
    val messages: List<ZxergramMessage>,
    val hasMore: Boolean
)

data class ZxergramPinnedMessage(
    val messageId: String,
    val senderId: String,
    val body: String,
    val pinnedAt: String
)

data class ZxergramReaction(
    val emoji: String,
    val count: Int,
    val reactedByMe: Boolean
)

class ZxergramMessagingException(
    val httpStatus: Int,
    override val message: String
) : IOException(message)
