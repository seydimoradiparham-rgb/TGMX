package com.zxergram.adapter.messaging

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType
import okio.BufferedSink
import okio.source
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Private conversation-media pipeline.
 *
 * The authenticated API issues short-lived upload/download URLs. Binary bytes
 * go directly to object storage; bearer tokens are never sent to that URL.
 */
class ZxergramMediaGateway(
    private val baseUrl: String,
    private val connectTimeoutSeconds: Long = 20,
    private val readTimeoutSeconds: Long = 60
) {
    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSeconds, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val objectClient = OkHttpClient.Builder()
        .connectTimeout(connectTimeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .callTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    init {
        require(baseUrl.startsWith("https://", ignoreCase = true)) {
            "ZXERGRAM media requires HTTPS"
        }
    }

    fun upload(
        accessToken: String,
        conversationId: String,
        resolver: ContentResolver,
        uri: Uri
    ): ZxergramAttachment {
        val metadata = readMetadata(resolver, uri)
        val intent = apiRequest(
            "POST",
            "/v1/media/upload-intents",
            accessToken,
            JSONObject()
                .put("conversationId", conversationId)
                .put("filename", metadata.filename)
                .put("contentType", metadata.contentType)
                .put("sizeBytes", metadata.sizeBytes)
        )
        val mediaId = intent.optString("mediaId")
        val uploadUrl = intent.optString("uploadUrl")
        if (mediaId.isBlank() || uploadUrl.isBlank()) {
            throw IOException("ZXERGRAM API returned an incomplete upload intent")
        }
        if (!uploadUrl.startsWith("https://", ignoreCase = true)) {
            throw IOException("Private media upload URL must use HTTPS")
        }
        val requiredHeaders = intent.optJSONObject("requiredHeaders")
        val uploadBody = object : RequestBody() {
            override fun contentType(): MediaType = metadata.contentType.toMediaType()
            override fun contentLength(): Long = metadata.sizeBytes
            override fun writeTo(sink: BufferedSink) {
                val input = resolver.openInputStream(uri)
                    ?: throw IOException("Cannot open selected attachment")
                input.source().use { source ->
                    val copied = sink.writeAll(source)
                    if (copied != metadata.sizeBytes) {
                        throw IOException("Selected file size changed during upload")
                    }
                }
            }
        }
        val uploadBuilder = Request.Builder().url(uploadUrl).put(uploadBody)
        requiredHeaders?.keys()?.forEach { key ->
            val value = requiredHeaders.optString(key)
            if (value.isNotBlank()) uploadBuilder.header(key, value)
        }
        objectClient.newCall(uploadBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Private media upload failed (HTTP ${response.code})")
            }
        }

        apiRequest("POST", "/v1/media/$mediaId/complete", accessToken, JSONObject())
        return ZxergramAttachment(
            id = mediaId,
            filename = metadata.filename,
            contentType = metadata.contentType,
            sizeBytes = metadata.sizeBytes
        )
    }

    fun uploadFile(
        accessToken: String,
        conversationId: String,
        file: java.io.File,
        filename: String,
        contentType: String
    ): ZxergramAttachment {
        val safeName = filename.replace(Regex("[\\\\/\\u0000-\\u001f]"), "_").take(180).ifBlank { "voice.m4a" }
        val size = file.length()
        require(file.isFile && size in 1..(25L * 1024 * 1024)) { "Recorded audio is missing or exceeds 25 MB" }
        require(contentType in setOf("audio/mp4", "audio/mpeg", "audio/ogg", "audio/webm", "audio/wav")) {
            "Unsupported audio format"
        }
        val intent = apiRequest(
            "POST", "/v1/media/upload-intents", accessToken,
            JSONObject().put("conversationId", conversationId).put("filename", safeName)
                .put("contentType", contentType).put("sizeBytes", size)
        )
        val mediaId = intent.optString("mediaId")
        val uploadUrl = intent.optString("uploadUrl")
        if (mediaId.isBlank() || !uploadUrl.startsWith("https://", ignoreCase = true)) {
            throw IOException("ZXERGRAM API returned an invalid private upload intent")
        }
        val body = object : RequestBody() {
            override fun contentType(): MediaType = contentType.toMediaType()
            override fun contentLength(): Long = size
            override fun writeTo(sink: BufferedSink) {
                file.inputStream().source().use { source ->
                    if (sink.writeAll(source) != size) throw IOException("Recorded audio changed during upload")
                }
            }
        }
        val builder = Request.Builder().url(uploadUrl).put(body)
        intent.optJSONObject("requiredHeaders")?.keys()?.forEach { key ->
            intent.optJSONObject("requiredHeaders")?.optString(key)?.takeIf { it.isNotBlank() }?.let { builder.header(key, it) }
        }
        objectClient.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Private audio upload failed (HTTP ${response.code})")
        }
        apiRequest("POST", "/v1/media/$mediaId/complete", accessToken, JSONObject())
        return ZxergramAttachment(mediaId, safeName, contentType, size)
    }

    fun attachToMessage(
        accessToken: String,
        conversationId: String,
        messageId: String,
        mediaId: String
    ) {
        apiRequest(
            "POST",
            "/v1/conversations/$conversationId/messages/$messageId/attachments",
            accessToken,
            JSONObject().put("mediaId", mediaId)
        )
    }

    fun downloadUrl(
        accessToken: String,
        conversationId: String,
        mediaId: String
    ): ZxergramMediaDownload {
        val result = apiRequest(
            "GET",
            "/v1/conversations/$conversationId/media/$mediaId/url",
            accessToken
        )
        val url = result.optString("downloadUrl")
        if (!url.startsWith("https://", ignoreCase = true)) {
            throw IOException("Private media download URL must use HTTPS")
        }
        return ZxergramMediaDownload(
            url = url,
            filename = result.optString("filename"),
            contentType = result.optString("contentType")
        )
    }

    private fun readMetadata(resolver: ContentResolver, uri: Uri): UploadMetadata {
        var filename = "attachment"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) filename = cursor.getString(nameIndex) ?: filename
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        filename = filename.replace(Regex("[\\\\/\\u0000-\\u001f]"), "_").take(180).ifBlank { "attachment" }
        if (size !in 1..(25L * 1024 * 1024)) {
            throw IOException("File size is unavailable or exceeds the 25 MB limit")
        }
        val contentType = resolver.getType(uri)?.lowercase()?.substringBefore(';')
            ?: "application/octet-stream"
        val allowed = setOf(
            "image/jpeg", "image/png", "image/webp", "image/gif",
            "video/mp4", "video/webm", "audio/mpeg", "audio/mp4",
            "audio/ogg", "audio/webm", "audio/wav"
        )
        if (contentType !in allowed) throw IOException("This file type is not supported")
        return UploadMetadata(filename, contentType, size)
    }

    private fun apiRequest(
        method: String,
        path: String,
        accessToken: String,
        body: JSONObject? = null
    ): JSONObject {
        val requestBody = body?.toString()?.toRequestBody("application/json; charset=utf-8".toMediaType())
        val builder = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $accessToken")
            .method(method, requestBody)
        apiClient.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                throw IOException(error.ifBlank { "ZXERGRAM media API failed (HTTP ${response.code})" })
            }
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    private data class UploadMetadata(
        val filename: String,
        val contentType: String,
        val sizeBytes: Long
    )
}

data class ZxergramMediaDownload(
    val url: String,
    val filename: String,
    val contentType: String
)
