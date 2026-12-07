package com.tgmx.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** HTTPS-only API client; tokens remain in memory in this initial client integration. */
object TGMXApi {
    private val baseUrl get() = BuildConfig.TGMX_API_BASE_URL.trimEnd('/')

    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        require(baseUrl.startsWith("https://")) { "API URL must use HTTPS" }
        val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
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
        request("POST", "/v1/auth/login", JSONObject().put("phone", phone).put("password", password))
    }
}
