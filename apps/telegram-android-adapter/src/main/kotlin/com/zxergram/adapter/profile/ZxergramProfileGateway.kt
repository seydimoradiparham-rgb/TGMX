package com.zxergram.adapter.profile

import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** ZXERGRAM-owned account profile API. Uses only the configured HTTPS ZXERGRAM origin. */
class ZxergramProfileGateway(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    init { require(baseUrl.startsWith("https://", true)) }

    fun get(accessToken: String): ZxergramProfile =
        request("GET", "/v1/me/profile", accessToken, null)
            .getJSONObject("profile").toProfile()

    fun progression(accessToken: String): ZxergramProgression? {
        val value = request("GET", "/v1/me/progression", accessToken, null)
            .optJSONObject("progression") ?: return null
        return ZxergramProgression(
            level = value.optInt("level", 1),
            totalXp = value.optLong("totalXp"),
            levelLocked = value.optBoolean("levelLocked"),
            xpInLevel = value.optLong("xpInLevel"),
            xpForNextLevel = value.optLong("xpForNextLevel"),
            xpRemaining = value.optLong("xpRemaining")
        )
    }

    fun update(accessToken: String, displayName: String, username: String): ZxergramProfile {
        val name = displayName.trim()
        val handle = username.trim().removePrefix("@")
        require(name.length in 1..60) { "نام نمایشی باید بین ۱ تا ۶۰ نویسه باشد" }
        require(Regex("^[A-Za-z0-9_]{4,32}$").matches(handle)) {
            "نام کاربری باید ۴ تا ۳۲ حرف انگلیسی، عدد یا زیرخط باشد"
        }
        val payload = JSONObject().put("displayName", name).put("username", handle)
        return request("PATCH", "/v1/me/profile", accessToken, payload)
            .getJSONObject("profile").toProfile()
    }

    private fun request(method: String, path: String, token: String, body: JSONObject?): JSONObject {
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
                    .ifBlank { "درخواست پروفایل ناموفق بود (${response.code})" }
                throw ZxergramProfileException(response.code, error)
            }
            return try { JSONObject(raw) }
            catch (_: Exception) { throw IOException("پاسخ پروفایل ZXERGRAM نامعتبر است") }
        }
    }

    private fun JSONObject.toProfile() = ZxergramProfile(
        id = optString("id"),
        displayName = optString("displayName"),
        username = if (isNull("username")) "" else optString("username"),
        verified = optBoolean("verified"),
        major = optBoolean("major"),
        official = optBoolean("official"),
        creator = optBoolean("creator"),
        level = optInt("level", 1)
    )
}

data class ZxergramProgression(
    val level: Int,
    val totalXp: Long,
    val levelLocked: Boolean,
    val xpInLevel: Long,
    val xpForNextLevel: Long,
    val xpRemaining: Long
)

data class ZxergramProfile(
    val id: String,
    val displayName: String,
    val username: String,
    val verified: Boolean,
    val major: Boolean,
    val official: Boolean,
    val creator: Boolean,
    val level: Int
)

class ZxergramProfileException(val status: Int, override val message: String) : IOException(message)
