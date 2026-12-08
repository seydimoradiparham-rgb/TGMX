package com.zxergram.adapter.auth

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Lists and revokes refresh sessions owned by the authenticated account. */
class ZxergramSessionManagementGateway(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    init { require(baseUrl.startsWith("https://", true)) }

    fun list(accessToken: String): List<ZxergramDeviceSession> {
        val json = request("GET", "/v1/me/sessions", accessToken)
        val rows = json.optJSONArray("sessions") ?: JSONArray()
        return (0 until rows.length()).mapNotNull { index ->
            rows.optJSONObject(index)?.let { row ->
                ZxergramDeviceSession(
                    id = row.optString("id"),
                    createdAt = row.optString("createdAt"),
                    expiresAt = row.optString("expiresAt"),
                    userAgent = row.optString("userAgent"),
                    ipAddress = if (row.isNull("ipAddress")) "" else row.optString("ipAddress"),
                    isCurrent = row.optBoolean("isCurrent")
                )
            }
        }
    }

    fun revoke(accessToken: String, sessionId: String): Boolean {
        require(UUID_PATTERN.matches(sessionId))
        return request("DELETE", "/v1/me/sessions/$sessionId", accessToken).optBoolean("revoked")
    }

    fun revokeAll(accessToken: String): Int =
        request("POST", "/v1/me/sessions/revoke-all", accessToken).optInt("revokedCount")

    private fun request(method: String, path: String, token: String): JSONObject {
        require(token.isNotBlank())
        val body = if (method == "POST") "{}".toRequestBody(jsonType) else null
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $token")
            .method(method, body)
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "مدیریت نشست‌ها ناموفق بود (${response.code})" }
                throw ZxergramSessionManagementException(response.code, error)
            }
            return try { JSONObject(raw) }
            catch (_: Exception) { throw IOException("پاسخ نشست‌های ZXERGRAM نامعتبر است") }
        }
    }

    companion object {
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
    }
}

data class ZxergramDeviceSession(
    val id: String,
    val createdAt: String,
    val expiresAt: String,
    val userAgent: String,
    val ipAddress: String,
    val isCurrent: Boolean
)

class ZxergramSessionManagementException(val status: Int, override val message: String) : IOException(message)
