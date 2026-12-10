package com.zxergram.adapter.notifications

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/** Private notification inbox backed by ZXERGRAM's own notification records. */
class ZxergramNotificationGateway(private val baseUrl: String) {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    init { require(baseUrl.startsWith("https://", true)) }

    fun list(accessToken: String, limit: Int = 50): List<ZxergramNotification> {
        val json = request(
            "GET",
            "/v1/me/notifications?limit=${limit.coerceIn(1, 100)}",
            accessToken
        )
        val array = json.optJSONArray("notifications") ?: JSONArray()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.toNotification() }
    }

    fun markRead(accessToken: String, notificationId: String): Boolean {
        require(UUID_PATTERN.matches(notificationId))
        return request("PATCH", "/v1/me/notifications/$notificationId/read", accessToken)
            .optBoolean("read")
    }

    fun markAllRead(accessToken: String): Int =
        request("PATCH", "/v1/me/notifications/read-all", accessToken).optInt("markedRead")

    private fun request(method: String, path: String, token: String): JSONObject {
        require(token.isNotBlank())
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $token")
            .method(method, if (method == "PATCH") "{}".toRequestBody(jsonType) else null)
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "دریافت اعلان‌ها ناموفق بود (${response.code})" }
                throw ZxergramNotificationException(response.code, error)
            }
            return try { JSONObject(raw) }
            catch (_: Exception) { throw IOException("پاسخ اعلان‌های ZXERGRAM نامعتبر است") }
        }
    }

    private fun JSONObject.toNotification() = ZxergramNotification(
        id = optString("id"),
        kind = optString("kind"),
        title = optString("title"),
        body = optString("body"),
        readAt = if (isNull("readAt")) null else optString("readAt"),
        createdAt = optString("createdAt")
    )

    companion object {
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
    }
}

data class ZxergramNotification(
    val id: String,
    val kind: String,
    val title: String,
    val body: String,
    val readAt: String?,
    val createdAt: String
)

class ZxergramNotificationException(val status: Int, override val message: String) : IOException(message)
