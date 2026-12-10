package com.zxergram.adapter.auth

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * ZXERGRAM-owned authentication transport for the Telegram-Android UI migration.
 *
 * This class deliberately does not know about Telegram LoginActivity, MTProto,
 * Telegram phone-code delivery, or Telegram session files. UI integration must
 * be performed by a separate adapter after the upstream account/session
 * lifecycle has been mapped and tested.
 *
 * The caller must provide a SessionStore backed by Android Keystore encryption.
 */
class ZxergramAuthGateway(
    private val baseUrl: String,
    private val sessions: SessionStore,
    private val connectionFactory: (URL) -> HttpURLConnection = {
        it.openConnection() as HttpURLConnection
    },
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000
) {
    init {
        require(baseUrl.startsWith("https://", ignoreCase = true)) {
            "ZXERGRAM authentication requires HTTPS"
        }
        require(connectTimeoutMs > 0 && readTimeoutMs > 0)
    }

    @Throws(IOException::class, AuthApiException::class)
    fun verifyCode(phoneE164: String, code: String, displayName: String = ""): AuthSession {
        require(phoneE164.matches(Regex("^\\+[1-9][0-9]{7,14}$")))
        require(code.matches(Regex("^[0-9]{8}$"))) {
            "ZXERGRAM activation code must contain eight digits"
        }
        val json = post(
            "/v1/auth/verify-code",
            JSONObject().put("phone", phoneE164).put("code", code).put("displayName", displayName.trim())
        )
        val access = json.optString("accessToken")
        val refresh = json.optString("refreshToken")
        val expires = json.optLong("expiresIn", 900L)
        if (access.isBlank() || refresh.isBlank()) {
            throw AuthApiException(200, "Malformed authentication response")
        }
        val user = json.optJSONObject("user")
            ?: throw AuthApiException(200, "Missing ZXERGRAM account in authentication response")
        val account = ZxergramAccount(
            id = user.optString("id"),
            phoneE164 = user.optString("phone"),
            displayName = user.optString("displayName"),
            role = user.optString("role")
        )
        if (account.id.isBlank() || account.phoneE164.isBlank() ||
            account.role !in setOf("user", "admin", "owner")) {
            throw AuthApiException(200, "Malformed ZXERGRAM account in authentication response")
        }
        val session = AuthSession(access, refresh, expires, account)
        sessions.save(session)
        return session
    }

    @Throws(IOException::class, AuthApiException::class)
    fun refresh(): AuthSession {
        val current = sessions.load()
            ?: throw AuthApiException(401, "No active ZXERGRAM session")
        val json = try {
            post(
                "/v1/auth/refresh",
                JSONObject().put("refreshToken", current.refreshToken)
            )
        } catch (error: AuthApiException) {
            if (error.httpStatus == 401 || error.httpStatus == 403) {
                sessions.clear()
            }
            throw error
        }
        val access = json.optString("accessToken")
        val refresh = json.optString("refreshToken")
        val expires = json.optLong("expiresIn", 900L)
        if (access.isBlank() || refresh.isBlank()) {
            sessions.clear()
            throw AuthApiException(200, "Malformed refresh response")
        }
        return AuthSession(access, refresh, expires, current.account).also(sessions::save)
    }

    @Throws(IOException::class, AuthApiException::class)
    fun logout() {
        val current = sessions.load() ?: return
        try {
            post(
                "/v1/auth/logout",
                JSONObject().put("refreshToken", current.refreshToken)
            )
        } finally {
            sessions.clear()
        }
    }

    private fun post(path: String, body: JSONObject): JSONObject {
        val normalized = baseUrl.trimEnd('/')
        val connection = connectionFactory(URL(normalized + path))
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Cache-Control", "no-store")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.outputStream.use {
                it.write(body.toString().toByteArray(StandardCharsets.UTF_8))
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream
                         else connection.errorStream
            val response = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }
                .orEmpty()
            if (status !in 200..299) {
                val errorCode = runCatching { JSONObject(response).optString("error") }
                    .getOrDefault("")
                val message = when (errorCode) {
                    "invalid_or_expired_code" -> "شماره یا کد ورود نادرست است یا اعتبار کد تمام شده است."
                    "invalid_credentials" -> "شماره تلفن یا رمز عبور مدیر نادرست است."
                    "unauthorized", "invalid_refresh_token", "refresh_token_expired",
                    "refresh_token_reuse_detected" -> "نشست شما معتبر نیست؛ دوباره وارد شوید."
                    "forbidden", "owner_only" -> "اجازه انجام این کار را ندارید."
                    "phone_already_exists" -> "برای این شماره قبلاً حساب ساخته شده است."
                    "too_many_requests" -> "تعداد تلاش‌ها زیاد است؛ کمی بعد دوباره امتحان کنید."
                    "internal_error" -> "خطای داخلی سرور رخ داد؛ بعداً دوباره تلاش کنید."
                    else -> if (status == 429) "تعداد درخواست‌ها زیاد است؛ کمی بعد دوباره تلاش کنید."
                            else "ارتباط با سرور ZXERGRAM ناموفق بود (HTTP $status)."
                }
                throw AuthApiException(status, message)
            }
            return try {
                JSONObject(response)
            } catch (_: Exception) {
                throw AuthApiException(status, "Invalid JSON response from ZXERGRAM API")
            }
        } finally {
            connection.disconnect()
        }
    }
}


data class ZxergramAccount(
    val id: String,
    val phoneE164: String,
    val displayName: String,
    val role: String
)

data class AuthSession(
    val accessToken: String,
    val refreshToken: String,
    val accessTokenExpiresInSeconds: Long,
    val account: ZxergramAccount,
    val issuedAtEpochMs: Long = System.currentTimeMillis()
)

interface SessionStore {
    /** Persist tokens using Android Keystore-backed encryption; never plain preferences. */
    fun save(session: AuthSession)
    fun load(): AuthSession?
    fun clear()
}

class AuthApiException(
    val httpStatus: Int,
    override val message: String
) : IOException(message)
