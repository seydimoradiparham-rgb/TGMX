package com.zxergram.adapter.moderation

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ZxergramModerationGateway(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS).followRedirects(false).build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    init { require(baseUrl.startsWith("https://", true)) }

    fun blockedUsers(token: String): List<ZxergramBlockedUser> {
        val rows = request("GET", "/v1/me/blocked-users", token, null).optJSONArray("users") ?: JSONArray()
        return (0 until rows.length()).mapNotNull { i ->
            rows.optJSONObject(i)?.let { ZxergramBlockedUser(it.optString("id"), it.optString("displayName"), it.optString("username")) }
        }
    }

    fun block(token: String, userId: String) {
        require(UUID_PATTERN.matches(userId))
        request("POST", "/v1/users/$userId/block", token, JSONObject())
    }

    fun unblock(token: String, userId: String) {
        require(UUID_PATTERN.matches(userId))
        request("DELETE", "/v1/users/$userId/block", token, null)
    }

    fun report(token: String, userId: String, reason: String, details: String = ""): String {
        require(UUID_PATTERN.matches(userId))
        require(reason in setOf("spam", "harassment", "impersonation", "scam", "other"))
        require(details.length <= 2000)
        return request("POST", "/v1/users/$userId/report", token,
            JSONObject().put("reason", reason).put("details", details)).optJSONObject("report")?.optString("id").orEmpty()
    }

    private fun request(method: String, path: String, token: String, payload: JSONObject?): JSONObject {
        require(token.isNotBlank())
        val body = payload?.toString()?.toRequestBody(jsonType)
        val request = Request.Builder().url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json").header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $token").method(method, body).build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "درخواست ایمنی حساب ناموفق بود (${response.code})" }
                throw ZxergramModerationException(response.code, error)
            }
            return try { JSONObject(raw) } catch (_: Exception) { throw IOException("پاسخ سرور نامعتبر است") }
        }
    }

    companion object {
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
    }
}

data class ZxergramBlockedUser(val id: String, val displayName: String, val username: String)
class ZxergramModerationException(val status: Int, override val message: String) : IOException(message)
