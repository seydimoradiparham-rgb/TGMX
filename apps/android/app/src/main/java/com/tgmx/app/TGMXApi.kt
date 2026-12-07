package com.tgmx.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.Response

/** HTTPS-only API client; tokens remain in memory in this initial client integration. */
object TGMXApi {
    @Volatile private var configuredBaseUrl: String? = null
    private val baseUrl get() = (configuredBaseUrl ?: BuildConfig.TGMX_API_BASE_URL).trimEnd('/')
    private val realtimeClient by lazy { OkHttpClient.Builder().pingInterval(25, java.util.concurrent.TimeUnit.SECONDS).build() }

    fun connectRealtime(token: String, onNewMessage: () -> Unit): WebSocket {
        require(baseUrl.startsWith("https://")) { "API URL must use HTTPS" }
        val wsUrl = baseUrl.replaceFirst("https://", "wss://") + "/v1/realtime"
        val request = Request.Builder().url(wsUrl).header("Authorization", "Bearer " + token).build()
        return realtimeClient.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val event = runCatching { JSONObject(text) }.getOrNull()
                if (event?.optString("type") in setOf("message.new", "message.updated", "message.deleted", "message.reactions", "conversation.read")) onNewMessage()
            }
        })
    }

    fun configureBaseUrl(value: String) {
        val normalized = value.trim().trimEnd('/')
        require(normalized.startsWith("https://") && normalized.length <= 240 && !normalized.contains(' ')) {
            "آدرس سرور باید HTTPS معتبر باشد"
        }
        configuredBaseUrl = normalized
    }

    private fun request(method: String, path: String, token: String? = null, body: JSONObject? = null): JSONObject {
        require(baseUrl.startsWith("https://")) { "API URL must use HTTPS" }
        val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            token?.let { setRequestProperty("Authorization", "Bearer " + it) }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = if (raw.isBlank()) JSONObject() else JSONObject(raw)
            if (status !in 200..299) throw IllegalStateException(json.optString("error", "خطای سرور: " + status))
            return json
        } finally { connection.disconnect() }
    }

    suspend fun login(phone: String, password: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/auth/login", body = JSONObject().put("phone", phone).put("password", password))
    }
    suspend fun refreshSession(refreshToken: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/auth/refresh", body = JSONObject().put("refreshToken", refreshToken))
    }
    suspend fun logout(token: String, refreshToken: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/auth/logout", token = token, body = JSONObject().put("refreshToken", refreshToken))
    }
    suspend fun myGifts(token: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/me/gifts", token = token).optJSONArray("gifts") ?: org.json.JSONArray()
    }
    suspend fun myPremium(token: String): JSONObject = withContext(Dispatchers.IO) {
        request("GET", "/v1/me/premium", token = token)
    }
    suspend fun getStars(token: String): JSONObject = withContext(Dispatchers.IO) {
        request("GET", "/v1/me/stars", token = token)
    }
    suspend fun adminOverview(token: String): JSONObject = withContext(Dispatchers.IO) {
        request("GET", "/v1/admin/overview", token = token)
    }
    suspend fun searchUsers(token: String, query: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        request("GET", "/v1/admin/users?q=" + encoded + "&limit=20", token = token).optJSONArray("users") ?: org.json.JSONArray()
    }
    suspend fun adjustStars(token: String, userId: String, delta: Int, reason: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/admin/users/" + userId + "/stars", token = token, body = JSONObject().put("delta", delta).put("reason", reason))
    }
    suspend fun getStarHistory(token: String, userId: String): JSONObject = withContext(Dispatchers.IO) {
        request("GET", "/v1/admin/users/" + userId + "/stars?limit=30", token = token)
    }
    suspend fun createUser(token: String, phone: String, displayName: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/admin/users", token = token,
            body = JSONObject().put("phone", phone).put("displayName", displayName).put("activationTtlHours", 24))
    }
    suspend fun activate(phone: String, activationCode: String, password: String, displayName: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/auth/activate", body = JSONObject()
            .put("phone", phone).put("activationCode", activationCode)
            .put("password", password).put("displayName", displayName))
    }
    suspend fun marketplaceAssets(token: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/marketplace/assets", token = token).optJSONArray("assets") ?: org.json.JSONArray()
    }
    suspend fun premiumPlans(token: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/premium/plans", token = token).optJSONArray("plans") ?: org.json.JSONArray()
    }
    suspend fun createOrder(token: String, assetId: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/marketplace/orders", token = token, body = JSONObject().put("assetId", assetId))
    }
    suspend fun me(token: String): JSONObject = withContext(Dispatchers.IO) {
        request("GET", "/v1/me", token = token)
    }
    suspend fun updateProfile(token: String, displayName: String, username: String): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().put("displayName", displayName.trim())
        if (username.isNotBlank()) body.put("username", username.trim())
        request("PATCH", "/v1/me/profile", token = token, body = body)
    }
    suspend fun searchPublicUsers(token: String, query: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        request("GET", "/v1/users/search?q=" + encoded, token = token).optJSONArray("users") ?: org.json.JSONArray()
    }
    suspend fun createConversation(token: String, memberId: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/conversations", token = token,
            body = JSONObject().put("kind", "direct").put("memberIds", org.json.JSONArray().put(memberId)))
    }
    suspend fun createGroupConversation(token: String, memberIds: List<String>, title: String): JSONObject = withContext(Dispatchers.IO) {
        val members = org.json.JSONArray()
        memberIds.distinct().forEach { members.put(it) }
        request("POST", "/v1/conversations", token = token,
            body = JSONObject().put("kind", "group").put("title", title.trim()).put("memberIds", members))
    }
    suspend fun conversations(token: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/conversations", token = token).optJSONArray("conversations") ?: org.json.JSONArray()
    }
    suspend fun messages(token: String, conversationId: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/conversations/" + conversationId + "/messages?limit=50", token = token).optJSONArray("messages") ?: org.json.JSONArray()
    }
    suspend fun sendMessage(token: String, conversationId: String, body: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/conversations/" + conversationId + "/messages", token = token, body = JSONObject().put("body", body))
    }

    suspend fun editMessage(token: String, messageId: String, body: String): JSONObject = withContext(Dispatchers.IO) {
        request("PATCH", "/v1/messages/" + messageId, token = token, body = JSONObject().put("body", body))
    }
    suspend fun deleteMessage(token: String, messageId: String): JSONObject = withContext(Dispatchers.IO) {
        request("DELETE", "/v1/messages/" + messageId, token = token)
    }
    suspend fun addReaction(token: String, messageId: String, emoji: String): JSONObject = withContext(Dispatchers.IO) {
        request("PUT", "/v1/messages/" + messageId + "/reaction", token = token, body = JSONObject().put("emoji", emoji))
    }
    suspend fun removeReaction(token: String, messageId: String, emoji: String): JSONObject = withContext(Dispatchers.IO) {
        val encoded = java.net.URLEncoder.encode(emoji, "UTF-8")
        request("DELETE", "/v1/messages/" + messageId + "/reaction?emoji=" + encoded, token = token)
    }
    suspend fun markConversationRead(token: String, conversationId: String, lastMessageId: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/conversations/" + conversationId + "/read", token = token,
            body = JSONObject().put("lastReadMessageId", lastMessageId))
    }
    suspend fun adminGifts(token: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/admin/gifts", token = token).optJSONArray("gifts") ?: org.json.JSONArray()
    }
    suspend fun createGift(token: String, code: String, title: String, priceMinor: Int, durationDays: Int?): JSONObject = withContext(Dispatchers.IO) {
        val body = JSONObject().put("code", code).put("title", title).put("priceMinor", priceMinor).put("currency", "EUR")
        if (durationDays != null) body.put("durationDays", durationDays)
        request("POST", "/v1/admin/gifts", token = token, body = body)
    }
    suspend fun setGiftActive(token: String, giftId: String, active: Boolean): JSONObject = withContext(Dispatchers.IO) {
        request("PATCH", "/v1/admin/gifts/" + giftId, token = token, body = JSONObject().put("isActive", active))
    }
    suspend fun createPremiumPlan(token: String, code: String, title: String, priceMinor: Int, durationDays: Int): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/admin/premium/plans", token = token,
            body = JSONObject().put("code", code).put("title", title).put("priceMinor", priceMinor).put("currency", "EUR").put("durationDays", durationDays))
    }
    suspend fun grantPremium(token: String, userId: String, planId: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/admin/users/" + userId + "/premium", token = token, body = JSONObject().put("planId", planId))
    }
    suspend fun setUserStatus(token: String, userId: String, status: String): JSONObject = withContext(Dispatchers.IO) {
        request("PATCH", "/v1/admin/users/" + userId + "/status", token = token, body = JSONObject().put("status", status))
    }
    suspend fun adminAssets(token: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/admin/marketplace/assets", token = token).optJSONArray("assets") ?: org.json.JSONArray()
    }
    suspend fun setAssetStatus(token: String, assetId: String, status: String): JSONObject = withContext(Dispatchers.IO) {
        request("PATCH", "/v1/admin/marketplace/assets/" + assetId, token = token, body = JSONObject().put("status", status))
    }
    suspend fun adminOrders(token: String): org.json.JSONArray = withContext(Dispatchers.IO) {
        request("GET", "/v1/admin/marketplace/orders", token = token).optJSONArray("orders") ?: org.json.JSONArray()
    }
    suspend fun reviewOrder(token: String, orderId: String, decision: String): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/admin/marketplace/orders/" + orderId + "/review", token = token, body = JSONObject().put("decision", decision))
    }
    suspend fun createAsset(token: String, assetType: String, code: String, title: String, priceMinor: Int): JSONObject = withContext(Dispatchers.IO) {
        request("POST", "/v1/admin/marketplace/assets", token = token,
            body = JSONObject().put("assetType", assetType).put("assetCode", code).put("title", title).put("priceMinor", priceMinor).put("currency", "EUR"))
    }
}
