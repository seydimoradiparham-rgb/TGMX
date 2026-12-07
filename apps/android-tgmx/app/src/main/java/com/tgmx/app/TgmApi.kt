package com.tgmx.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class TgmUser(val id: String, val phone: String, val displayName: String, val role: String)

class TgmApi(baseUrl: String) {
    private val base = baseUrl.trimEnd('/') + "/"
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS).build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()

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

    fun me(token: String): TgmUser = get("v1/me", token).toTgmUser()

    private fun post(path: String, body: JSONObject): JSONObject {
        val request = Request.Builder().url(base + path)
            .post(body.toString().toRequestBody(jsonType))
            .header("Accept", "application/json").build()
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
                throw IOException(when (response.code) {
                    401 -> "اطلاعات ورود نادرست است یا نشست منقضی شده."
                    429 -> "تعداد تلاش‌ها زیاد است. کمی بعد دوباره امتحان کن."
                    else -> code?.takeIf { it.isNotBlank() } ?: "خطای ارتباط با سرور (${response.code})"
                })
            }
            return runCatching { JSONObject(raw) }
                .getOrElse { throw IOException("پاسخ سرور قابل خواندن نیست") }
        }
    }

    private fun JSONObject.toTgmUser() = TgmUser(
        id = optString("id"), phone = optString("phone"),
        displayName = optString("displayName"), role = optString("role", "user")
    )
}
