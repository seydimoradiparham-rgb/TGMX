package com.zxergram.adapter.events

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Upcoming platform events and per-account reminders, owned by ZXERGRAM. */
class ZxergramEventGateway(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    init { require(baseUrl.startsWith("https://", true)) }

    fun list(accessToken: String): List<ZxergramEvent> {
        val result = request("GET", "/v1/events", accessToken)
        val array = result.optJSONArray("events") ?: JSONArray()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let { item ->
            ZxergramEvent(
                id = item.optString("id"),
                title = item.optString("title"),
                body = item.optString("body"),
                startsAt = item.optString("startsAt"),
                endsAt = if (item.isNull("endsAt")) null else item.optString("endsAt"),
                reminderSet = item.optBoolean("reminderSet")
            )
        } }
    }

    fun setReminder(accessToken: String, eventId: String): Boolean {
        require(UUID_PATTERN.matches(eventId))
        return request("POST", "/v1/events/$eventId/reminder", accessToken, JSONObject())
            .optBoolean("reminderSet")
    }

    fun removeReminder(accessToken: String, eventId: String): Boolean {
        require(UUID_PATTERN.matches(eventId))
        return request("DELETE", "/v1/events/$eventId/reminder", accessToken)
            .optBoolean("reminderSet")
    }

    private fun request(method: String, path: String, token: String, body: JSONObject? = null): JSONObject {
        require(token.isNotBlank())
        val requestBody = body?.toString()?.toRequestBody(jsonType)
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $token")
            .method(method, requestBody)
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "درخواست رویداد ناموفق بود (${response.code})" }
                throw ZxergramEventException(response.code, error)
            }
            return try { if (raw.isBlank()) JSONObject() else JSONObject(raw) }
            catch (_: Exception) { throw IOException("پاسخ رویدادهای ZXERGRAM نامعتبر است") }
        }
    }

    companion object {
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
    }
}

data class ZxergramEvent(
    val id: String,
    val title: String,
    val body: String,
    val startsAt: String,
    val endsAt: String?,
    val reminderSet: Boolean
)

class ZxergramEventException(val status: Int, override val message: String) : IOException(message)
