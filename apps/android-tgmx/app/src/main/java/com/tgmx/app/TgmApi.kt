package com.tgmx.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class TgmSession(val accessToken: String, val refreshToken: String, val user: TgmUser)

data class TgmUser(
    val id: String, val phone: String, val displayName: String, val role: String,
    val level: Int = 1, val starsUnlimited: Boolean = false, val premiumUnlimited: Boolean = false
)
data class TgmContact(val id: String, val displayName: String, val username: String?, val verified: Boolean = false, val major: Boolean = false, val official: Boolean = false, val creator: Boolean = false) {
    val badgeText: String get() = buildList { if (verified) add("✓"); if (major) add("★"); if (official) add("◆"); if (creator) add("✦") }.joinToString("")
}
data class TgmConversation(val id: String, val kind: String, val title: String?, val members: List<TgmContact>, val lastMessage: String?, val canPost: Boolean = true) {
    val displayTitle: String get() = title?.takeIf { it.isNotBlank() } ?: members.joinToString(", ") { it.displayName.ifBlank { "کاربر ZXERGRAM" } + if (it.badgeText.isNotBlank()) " " + it.badgeText else "" }.ifBlank { "گفت‌وگو" }
}
data class TgmAttachment(val id: String, val filename: String, val contentType: String, val sizeBytes: Long)
data class TgmMessagePage(val messages: List<TgmMessage>, val hasMore: Boolean)
data class TgmMessage(
    val id: String, val senderId: String, val body: String, val createdAt: String,
    val editedAt: String? = null, val attachments: List<TgmAttachment> = emptyList(), val readByCount: Int = 0, val replyToMessageId: String? = null, val forwardedFromMessageId: String? = null
)
data class TgmReaction(val emoji: String, val count: Int, val reactedByMe: Boolean)
data class TgmChannel(val id: String, val title: String, val slug: String, val description: String, val memberCount: Int)
data class TgmProfile(val id: String, val phone: String, val displayName: String, val username: String?, val bio: String, val verified: Boolean = false, val major: Boolean = false, val official: Boolean = false, val creator: Boolean = false)
data class TgmNotification(val id: String, val kind: String, val title: String, val body: String, val read: Boolean)
data class TgmEvent(val id: String, val title: String, val body: String, val startsAt: String, val reminderSet: Boolean)
data class TgmGift(val id: String, val serialNumber: String, val title: String, val artworkKey: String)
data class TgmProgression(val level: Int, val totalXp: Long, val xpInLevel: Long, val xpForNextLevel: Long, val xpRemaining: Long, val levelLocked: Boolean)
data class TgmStickerPack(val id: String, val title: String, val shortName: String, val description: String, val visibility: String, val published: Boolean, val stickerCount: Int)
data class TgmStickerItem(val id: String, val filename: String, val contentType: String, val position: Int)
data class TgmStickerMedia(val url: String, val contentType: String, val filename: String)
data class TgmEmojiPack(val id: String, val title: String, val shortName: String, val emojis: List<String>, val published: Boolean)

class TgmApi(baseUrl: String) {
    @Volatile private var base = baseUrl.trimEnd('/') + "/"
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS).build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    fun currentBaseUrl(): String = base

    fun setBaseUrl(value: String) {
        val normalized = value.trim().trimEnd('/') + "/"
        val parsed = runCatching { normalized.toHttpUrl() }.getOrElse {
            throw IllegalArgumentException("آدرس سرور معتبر نیست.")
        }
        require(parsed.isHttps) { "آدرس سرور باید با HTTPS شروع شود." }
        base = normalized
    }

    fun requestCode(phone: String) {
        post("v1/auth/request-code", JSONObject().put("phone", normalizePhone(phone)))
    }

    fun verifyCode(phone: String, code: String, displayName: String): TgmSession {
        val result = post("v1/auth/verify-code", JSONObject()
            .put("phone", normalizePhone(phone))
            .put("code", code.trim())
            .put("displayName", displayName.trim()))
        val token = result.optString("accessToken")
        if (token.isBlank()) throw IOException("پاسخ تأیید کد معتبر نیست")
        val user = result.optJSONObject("user") ?: throw IOException("اطلاعات حساب دریافت نشد")
        val refresh = result.optString("refreshToken")
        if (refresh.isBlank()) throw IOException("توکن تمدید نشست دریافت نشد")
        return TgmSession(token, refresh, user.toTgmUser())
    }

    fun refreshSession(refreshToken: String): Pair<String, String> {
        val result = post("v1/auth/refresh", JSONObject().put("refreshToken", refreshToken))
        val access = result.optString("accessToken")
        val refresh = result.optString("refreshToken")
        if (access.isBlank() || refresh.isBlank()) throw IOException("تمدید نشست ناموفق بود")
        return access to refresh
    }

    fun logout(refreshToken: String) {
        post("v1/auth/logout", JSONObject().put("refreshToken", refreshToken))
    }

    fun login(phone: String, password: String): Pair<String, TgmUser> {
        val payload = JSONObject().put("phone", phone.trim()).put("password", password)
        val result = post("v1/auth/login", payload)
        val token = result.optString("accessToken")
        if (token.isBlank()) throw IOException("پاسخ ورود معتبر نیست")
        val user = result.optJSONObject("user") ?: throw IOException("اطلاعات حساب دریافت نشد")
        return token to user.toTgmUser()
    }

    fun activate(phone: String, activationCode: String, password: String, displayName: String): Pair<String, TgmUser> {
        val payload = JSONObject()
            .put("phone", phone.trim())
            .put("activationCode", activationCode.trim())
            .put("password", password)
            .put("displayName", displayName.trim())
        val result = post("v1/auth/activate", payload)
        val token = result.optString("accessToken")
        if (token.isBlank()) throw IOException("پاسخ فعال‌سازی معتبر نیست")
        val user = result.optJSONObject("user") ?: throw IOException("اطلاعات حساب دریافت نشد")
        return token to user.toTgmUser()
    }

    fun conversations(token: String): List<TgmConversation> {
        val array = get("v1/conversations", token).optJSONArray("conversations") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val membersJson = item.optJSONArray("members")
            val members = if (membersJson == null) emptyList() else (0 until membersJson.length()).mapNotNull { i ->
                membersJson.optJSONObject(i)?.let {
                    TgmContact(it.optString("id"), it.optString("displayName"), it.optString("username").takeIf(String::isNotBlank), it.optBoolean("verified"), it.optBoolean("major"), it.optBoolean("official"), it.optBoolean("creator"))
                }
            }
            val last = item.optJSONObject("last_message")?.optString("body")
            TgmConversation(item.optString("id"), item.optString("kind"), item.optString("title").takeIf(String::isNotBlank), members, last)
        }
    }

    fun messages(token: String, conversationId: String): List<TgmMessage> =
        messagesPage(token, conversationId).messages

    fun messagesPage(token: String, conversationId: String, before: String? = null, limit: Int = 50): TgmMessagePage {
        val builder = (base + "v1/conversations/" + conversationId + "/messages").toHttpUrl()
            .newBuilder().addQueryParameter("limit", limit.coerceIn(1, 100).toString())
        if (!before.isNullOrBlank()) builder.addQueryParameter("before", before)
        val request = Request.Builder().url(builder.build()).get()
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        val result = execute(request)
        val array = result.optJSONArray("messages")
        val parsed = if (array == null) emptyList() else (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let {
                TgmMessage(it.optString("id"), it.optString("sender_id"), it.optString("body"), it.optString("created_at"),
                    it.optString("edited_at").takeIf(String::isNotBlank),
                    it.optJSONArray("attachments")?.let { a -> (0 until a.length()).mapNotNull { n -> a.optJSONObject(n)?.let { x ->
                        TgmAttachment(x.optString("id"), x.optString("filename"), x.optString("contentType"), x.optLong("sizeBytes"))
                    } } } ?: emptyList(),
                    it.optInt("read_by_count"), it.optString("reply_to_message_id").takeIf(String::isNotBlank),
                    it.optString("forwarded_from_message_id").takeIf(String::isNotBlank))
            }
        }
        return TgmMessagePage(parsed, result.optBoolean("hasMore"))
    }

    fun sendMessage(token: String, conversationId: String, body: String, replyToMessageId: String? = null): String {
        val payload = JSONObject().put("body", body)
        if (replyToMessageId != null) payload.put("replyToMessageId", replyToMessageId)
        val message = post("v1/conversations/" + conversationId + "/messages", payload, token)
            .optJSONObject("message") ?: throw IOException("پیام ارسال نشد")
        return message.optString("id").takeIf(String::isNotBlank) ?: throw IOException("شناسه پیام دریافت نشد")
    }

    fun uploadVoiceMessage(token: String, conversationId: String, bytes: ByteArray) {
        val (mediaId, uploadUrl) = createMediaUploadIntent(
            token, conversationId, "voice-note.m4a", "audio/mp4", bytes.size.toLong()
        )
        uploadPresigned(uploadUrl, bytes, "audio/mp4")
        completeMediaUpload(token, mediaId)
        val messageId = sendMessage(token, conversationId, "🎙️ پیام صوتی")
        attachMedia(token, conversationId, messageId, mediaId)
    }

    fun createMediaUploadIntent(token: String, conversationId: String, filename: String, contentType: String, sizeBytes: Long): Pair<String, String> {
        val result = post("v1/media/upload-intents", JSONObject()
            .put("conversationId", conversationId).put("filename", filename)
            .put("contentType", contentType).put("sizeBytes", sizeBytes), token)
        val mediaId = result.optString("mediaId")
        val uploadUrl = result.optString("uploadUrl")
        if (mediaId.isBlank() || uploadUrl.isBlank()) throw IOException("لینک آپلود دریافت نشد")
        return mediaId to uploadUrl
    }

    fun uploadPresigned(url: String, bytes: ByteArray, contentType: String) {
        val request = Request.Builder().url(url)
            .put(bytes.toRequestBody(contentType.toMediaType()))
            .header("Content-Type", contentType).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("آپلود فایل ناموفق بود (${response.code})")
        }
    }

    fun completeMediaUpload(token: String, mediaId: String) {
        val request = Request.Builder().url(base + "v1/media/" + mediaId + "/complete")
            .post("{}".toRequestBody(jsonType))
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun attachMedia(token: String, conversationId: String, messageId: String, mediaId: String) {
        post("v1/conversations/" + conversationId + "/messages/" + messageId + "/attachments",
            JSONObject().put("mediaId", mediaId), token)
    }

    fun mediaDownloadUrl(token: String, conversationId: String, mediaId: String): String {
        val request = Request.Builder().url(base + "v1/conversations/" + conversationId + "/media/" + mediaId + "/url")
            .get().header("Accept", "application/json")
            .header("Authorization", "Bearer $token").build()
        return execute(request).optString("downloadUrl").takeIf(String::isNotBlank)
            ?: throw IOException("لینک دانلود دریافت نشد")
    }

    fun editMessage(token: String, conversationId: String, messageId: String, body: String) {
        val request = Request.Builder().url(base + "v1/conversations/" + conversationId + "/messages/" + messageId)
            .patch(JSONObject().put("body", body.trim()).toString().toRequestBody(jsonType))
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun deleteMessage(token: String, conversationId: String, messageId: String) {
        val request = Request.Builder().url(base + "v1/conversations/" + conversationId + "/messages/" + messageId)
            .delete().header("Accept", "application/json")
            .header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun addReaction(token: String, messageId: String, emoji: String) {
        put("v1/messages/" + messageId + "/reactions", JSONObject().put("emoji", emoji), token)
    }

    fun removeReaction(token: String, messageId: String, emoji: String) {
        val url = (base + "v1/messages/" + messageId + "/reactions").toHttpUrl()
            .newBuilder().addQueryParameter("emoji", emoji).build()
        val request = Request.Builder().url(url).delete()
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun reactions(token: String, messageId: String): List<TgmReaction> {
        val array = get("v1/messages/" + messageId + "/reactions", token).optJSONArray("reactions")
            ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmReaction(it.optString("emoji"), it.optInt("count"), it.optBoolean("reactedByMe"))
        } }
    }

    fun myStickerPacks(token: String): List<TgmStickerPack> {
        val array = get("v1/me/sticker-packs", token).optJSONArray("packs") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmStickerPack(it.optString("id"), it.optString("title"), it.optString("short_name"),
                it.optString("description"), it.optString("visibility"), it.optBoolean("is_published"),
                it.optInt("sticker_count"))
        } }
    }

    fun publicStickerPacks(token: String): List<TgmStickerPack> {
        val array = get("v1/sticker-packs", token).optJSONArray("packs") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmStickerPack(it.optString("id"), it.optString("title"), it.optString("short_name"),
                it.optString("description"), "public", true, it.optInt("sticker_count"))
        } }
    }

    fun installedStickerPacks(token: String): List<TgmStickerPack> {
        val array = get("v1/me/sticker-packs/installed", token).optJSONArray("packs") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmStickerPack(it.optString("id"), it.optString("title"), it.optString("short_name"),
                it.optString("description"), it.optString("visibility"), it.optBoolean("is_published"),
                it.optInt("sticker_count"))
        } }
    }

    fun installStickerPack(token: String, packId: String) {
        post("v1/sticker-packs/$packId/install", JSONObject(), token)
    }

    fun stickerPackItems(token: String, packId: String): List<TgmStickerItem> {
        val array = get("v1/sticker-packs/$packId", token).optJSONArray("stickers") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmStickerItem(it.optString("id"), it.optString("original_name"), it.optString("content_type"), it.optInt("position"))
        } }
    }

    fun stickerMedia(token: String, stickerId: String): TgmStickerMedia {
        val result = get("v1/stickers/$stickerId/url", token)
        val url = result.optString("downloadUrl")
        if (url.isBlank()) throw IOException("لینک استیکر دریافت نشد")
        return TgmStickerMedia(url, result.optString("contentType"), result.optString("filename"))
    }

    fun uninstallStickerPack(token: String, packId: String) {
        val request = Request.Builder().url(base + "v1/sticker-packs/$packId/install")
            .delete().header("Accept", "application/json")
            .header("Authorization", "Bearer $token").build()
        execute(request)
    }
    fun createStickerPack(token: String, title: String, shortName: String): TgmStickerPack {
        val p = post("v1/sticker-packs", JSONObject().put("title", title.trim())
            .put("shortName", shortName.trim().lowercase()), token).optJSONObject("pack")
            ?: throw IOException("پک ساخته نشد")
        return TgmStickerPack(p.optString("id"), p.optString("title"), p.optString("short_name"),
            p.optString("description"), p.optString("visibility"), p.optBoolean("is_published"), 0)
    }

    fun createStickerUploadIntent(token: String, packId: String, filename: String, contentType: String, sizeBytes: Long): Pair<String, String> {
        val result = post("v1/sticker-packs/$packId/upload-intents", JSONObject()
            .put("filename", filename).put("contentType", contentType).put("sizeBytes", sizeBytes), token)
        val id = result.optString("stickerId")
        val url = result.optString("uploadUrl")
        if (id.isBlank() || url.isBlank()) throw IOException("لینک آپلود استیکر دریافت نشد")
        return id to url
    }

    fun completeStickerUpload(token: String, stickerId: String) {
        post("v1/stickers/$stickerId/complete", JSONObject(), token)
    }

    fun publishStickerPack(token: String, packId: String) {
        post("v1/sticker-packs/$packId/publish", JSONObject(), token)
    }

    private fun parseEmojiPacks(token: String, path: String): List<TgmEmojiPack> {
        val array = get(path, token).optJSONArray("packs") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let { item ->
            val values = item.optJSONArray("emojis")
            val emojis = if (values == null) emptyList() else (0 until values.length()).map { values.optString(it) }
            TgmEmojiPack(item.optString("id"), item.optString("title"), item.optString("short_name"), emojis, item.optBoolean("is_published"))
        } }
    }

    fun myEmojiPacks(token: String) = parseEmojiPacks(token, "v1/me/emoji-packs")
    fun publicEmojiPacks(token: String) = parseEmojiPacks(token, "v1/emoji-packs")
    fun installedEmojiPacks(token: String) = parseEmojiPacks(token, "v1/me/emoji-packs/installed")

    fun createEmojiPack(token: String, title: String, shortName: String, emojis: List<String>): TgmEmojiPack {
        val payload = JSONObject().put("title", title.trim()).put("shortName", shortName.trim().lowercase())
            .put("emojis", org.json.JSONArray(emojis))
        val item = post("v1/emoji-packs", payload, token).optJSONObject("pack") ?: throw IOException("پک ایموجی ساخته نشد")
        val values = item.optJSONArray("emojis") ?: org.json.JSONArray(emojis)
        return TgmEmojiPack(item.optString("id"), item.optString("title"), item.optString("short_name"),
            (0 until values.length()).map { values.optString(it) }, item.optBoolean("is_published"))
    }

    fun publishEmojiPack(token: String, packId: String) { post("v1/emoji-packs/$packId/publish", JSONObject(), token) }
    fun installEmojiPack(token: String, packId: String) { post("v1/emoji-packs/$packId/install", JSONObject(), token) }
    fun uninstallEmojiPack(token: String, packId: String) {
        val request = Request.Builder().url(base + "v1/emoji-packs/$packId/install").delete()
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        execute(request)
    }

    private fun put(path: String, body: JSONObject, token: String): JSONObject {
        val request = Request.Builder().url(base + path)
            .put(body.toString().toRequestBody(jsonType))
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        return execute(request)
    }

    fun searchUsers(token: String, query: String): List<TgmContact> {
        val url = (base + "v1/users/search").toHttpUrl().newBuilder()
            .addQueryParameter("q", query).build()
        val request = Request.Builder().url(url).get()
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        val array = execute(request).optJSONArray("users") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            array.optJSONObject(i)?.let {
                TgmContact(it.optString("id"), it.optString("display_name"), it.optString("username").takeIf(String::isNotBlank), it.optBoolean("verified"), it.optBoolean("major"), it.optBoolean("official"), it.optBoolean("creator"))
            }
        }
    }

    fun createDirect(token: String, contactId: String): String {
        val members = org.json.JSONArray().put(contactId)
        val result = post("v1/conversations", JSONObject().put("kind", "direct").put("memberIds", members), token)
        return result.optString("id").takeIf(String::isNotBlank) ?: throw IOException("گفت‌وگو ساخته نشد")
    }

    fun createGroup(token: String, title: String, memberIds: Set<String>): String {
        val members = org.json.JSONArray()
        memberIds.forEach { members.put(it) }
        val result = post("v1/conversations", JSONObject()
            .put("kind", "group")
            .put("title", title.trim())
            .put("memberIds", members), token)
        return result.optString("id").takeIf(String::isNotBlank) ?: throw IOException("گروه ساخته نشد")
    }

    fun markConversationRead(token: String, conversationId: String) {
        post("v1/conversations/" + conversationId + "/read", JSONObject(), token)
    }

    fun pinMessage(token: String, conversationId: String, messageId: String) {
        val request = Request.Builder().url(base + "v1/conversations/" + conversationId + "/pin/" + messageId)
            .put("{}".toRequestBody(jsonType)).header("Accept", "application/json")
            .header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun unpinMessage(token: String, conversationId: String) {
        val request = Request.Builder().url(base + "v1/conversations/" + conversationId + "/pin")
            .delete().header("Accept", "application/json")
            .header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun forwardMessage(token: String, sourceConversationId: String, messageId: String, destinationConversationId: String): String {
        val result = post("v1/conversations/" + sourceConversationId + "/forward",
            JSONObject().put("messageId", messageId).put("destinationConversationId", destinationConversationId), token)
        return result.optJSONObject("message")?.optString("id")?.takeIf(String::isNotBlank)
            ?: throw IOException("فوروارد پیام ناموفق بود")
    }

    fun presence(token: String, userId: String): JSONObject = get("v1/users/" + userId + "/presence", token)
        .optJSONObject("presence") ?: JSONObject()

    fun sendTyping(socket: WebSocket, conversationId: String, typing: Boolean) {
        socket.send(JSONObject().put("type", if (typing) "typing.start" else "typing.stop")
            .put("conversationId", conversationId).toString())
    }

    fun connectRealtime(token: String, onEvent: (JSONObject) -> Unit): WebSocket {
        val origin = base.toHttpUrl()
        val socketUrl = origin.newBuilder()
            .scheme(if (origin.isHttps) "wss" else "ws")
            .addPathSegments("v1/realtime")
            .build()
        val request = Request.Builder()
            .url(socketUrl)
            .header("Authorization", "Bearer $token")
            .build()
        return client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { JSONObject(text) }.getOrNull()?.let(onEvent)
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit
        })
    }

    fun profile(token: String): TgmProfile {
        val p = get("v1/me/profile", token).optJSONObject("profile") ?: throw IOException("پروفایل دریافت نشد")
        return TgmProfile(p.optString("id"), p.optString("phone"), p.optString("displayName"),
            p.optString("username").takeIf(String::isNotBlank), p.optString("bio"), p.optBoolean("verified"),
            p.optBoolean("major"), p.optBoolean("official"), p.optBoolean("creator"))
    }

    fun updateProfile(token: String, displayName: String, username: String, bio: String): TgmProfile {
        val payload = JSONObject().put("displayName", displayName.trim())
            .put("username", username.trim().ifBlank { JSONObject.NULL })
            .put("bio", bio.trim())
        val request = Request.Builder().url(base + "v1/me/profile")
            .patch(payload.toString().toRequestBody(jsonType))
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        execute(request)
        return profile(token)
    }

    fun channels(token: String, query: String = ""): List<TgmChannel> {
        val url = (base + "v1/channels").toHttpUrl().newBuilder()
            .addQueryParameter("q", query).build()
        val request = Request.Builder().url(url).get()
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        val array = execute(request).optJSONArray("channels") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmChannel(it.optString("id"), it.optString("title"), it.optString("slug"),
                it.optString("description"), it.optInt("memberCount"))
        } }
    }

    fun createChannel(token: String, title: String, slug: String, description: String): TgmChannel {
        val result = post("v1/channels", JSONObject().put("title", title.trim())
            .put("slug", slug.trim().lowercase()).put("description", description.trim()), token)
        val c = result.optJSONObject("channel") ?: throw IOException("کانال ساخته نشد")
        return TgmChannel(c.optString("id"), c.optString("title"), c.optString("slug"), description, 1)
    }

    fun joinChannel(token: String, slug: String): Pair<String, Boolean> {
        val result = post("v1/channels/" + slug + "/join", JSONObject(), token)
        val id = result.optString("conversationId").takeIf(String::isNotBlank)
            ?: throw IOException("عضویت در کانال انجام نشد")
        return id to (result.optString("role") in setOf("owner", "moderator"))
    }

    fun myGifts(token: String): List<TgmGift> {
        val array = get("v1/me/gifts", token).optJSONArray("gifts") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmGift(it.optString("id"), it.optString("serialNumber"), it.optString("title"), it.optString("artworkKey"))
        } }
    }

    fun transferGift(token: String, giftId: String, recipientId: String) {
        post("v1/gifts/" + giftId + "/transfer", JSONObject().put("recipientId", recipientId), token)
    }

    fun activeCalls(token: String): List<JSONObject> {
        val array = get("v1/me/calls/active", token).optJSONArray("calls") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    fun startCall(token: String, conversationId: String, callType: String): String {
        val result = post("v1/conversations/" + conversationId + "/calls",
            JSONObject().put("callType", callType), token)
        return result.optString("callId").takeIf(String::isNotBlank) ?: throw IOException("شروع تماس ناموفق بود")
    }

    fun acceptCall(token: String, callId: String) {
        post("v1/calls/" + callId + "/accept", JSONObject(), token)
    }

    fun closeCall(token: String, callId: String, reason: String = "ended") {
        post("v1/calls/" + callId + "/close", JSONObject().put("reason", reason), token)
    }

    fun sendCallSignal(token: String, callId: String, signalType: String, payload: JSONObject) {
        post("v1/calls/" + callId + "/signals",
            JSONObject().put("signalType", signalType).put("payload", payload), token)
    }

    fun registerPushDevice(token: String, installationId: String, provider: String, deviceToken: String, deviceLabel: String? = null) {
        val payload = JSONObject().put("installationId", installationId).put("provider", provider).put("deviceToken", deviceToken)
        if (deviceLabel != null) payload.put("deviceLabel", deviceLabel)
        put("v1/me/push-devices", payload, token)
    }

    fun unregisterPushDevice(token: String, installationId: String) {
        val request = Request.Builder().url(base + "v1/me/push-devices/" + installationId)
            .delete().header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun notifications(token: String): List<TgmNotification> {
        val array = get("v1/me/notifications", token).optJSONArray("notifications") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmNotification(it.optString("id"), it.optString("kind"), it.optString("title"),
                it.optString("body"), it.optString("readAt").isNotBlank())
        } }
    }

    fun markNotificationRead(token: String, id: String) {
        val request = Request.Builder().url(base + "v1/me/notifications/" + id + "/read")
            .patch("{}".toRequestBody(jsonType))
            .header("Accept", "application/json").header("Authorization", "Bearer $token").build()
        execute(request)
    }

    fun events(token: String): List<TgmEvent> {
        val array = get("v1/events", token).optJSONArray("events") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let {
            TgmEvent(it.optString("id"), it.optString("title"), it.optString("body"),
                it.optString("startsAt"), it.optBoolean("reminderSet"))
        } }
    }

    fun setEventReminder(token: String, id: String) {
        post("v1/events/" + id + "/reminder", JSONObject(), token)
    }

    fun officialChannel(token: String): TgmChannel {
        val c = get("v1/channels/official", token).optJSONObject("channel")
            ?: throw IOException("کانال رسمی تنظیم نشده است")
        return TgmChannel(c.optString("id"), c.optString("title"), c.optString("slug"), c.optString("description"), 0)
    }

    fun joinOfficialChannel(token: String): Pair<TgmChannel, Boolean> {
        val channel = officialChannel(token)
        val result = post("v1/channels/" + channel.slug + "/join", JSONObject(), token)
        return channel to (result.optString("role") in setOf("owner", "moderator"))
    }

    fun progression(token: String): TgmProgression? {
        val p = get("v1/me/progression", token).optJSONObject("progression") ?: return null
        return TgmProgression(p.optInt("level", 1), p.optLong("totalXp"), p.optLong("xpInLevel"),
            p.optLong("xpForNextLevel"), p.optLong("xpRemaining"), p.optBoolean("levelLocked"))
    }

    fun me(token: String): TgmUser = get("v1/me", token).toTgmUser()

    private fun post(path: String, body: JSONObject, token: String? = null): JSONObject {
        val request = Request.Builder().url(base + path)
            .post(body.toString().toRequestBody(jsonType))
            .header("Accept", "application/json").apply { if (token != null) header("Authorization", "Bearer $token") }.build()
        return execute(request)
    }

    private fun get(path: String, token: String): JSONObject {
        val request = Request.Builder().url(base + path).get()
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token").build()
        return execute(request)
    }

    private fun execute(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val code = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                throw IOException(when (code) {
                    "invalid_or_expired_code" -> "کد اشتباه است یا اعتبار آن تمام شده است."
                    "invalid_or_expired_activation" -> "کد فعال‌سازی معتبر نیست."
                    "phone_already_exists" -> "این شماره قبلاً در TGMX ثبت شده است."
                    else -> when (response.code) {
                        401 -> "نشست معتبر نیست؛ دوباره وارد شو."
                        429 -> "درخواست‌های زیادی فرستادی. کمی بعد دوباره امتحان کن."
                        else -> code?.takeIf { it.isNotBlank() } ?: "خطای ارتباط با سرور (${response.code})"
                    }
                })
            }
            return runCatching { JSONObject(raw) }
                .getOrElse { throw IOException("پاسخ سرور قابل خواندن نیست") }
        }
    }

    private fun normalizePhone(value: String): String = value.trim().replace(Regex("[\\s()-]"), "")

    private fun JSONObject.toTgmUser() = TgmUser(
        id = optString("id"), phone = optString("phone"),
        displayName = optString("displayName"), role = optString("role", "user"),
        level = optInt("level", 1), starsUnlimited = optBoolean("starsUnlimited"),
        premiumUnlimited = optBoolean("premiumUnlimited")
    )
}
