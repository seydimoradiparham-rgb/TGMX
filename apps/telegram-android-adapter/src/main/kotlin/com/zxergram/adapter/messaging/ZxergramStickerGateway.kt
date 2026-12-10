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
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * ZXERGRAM-owned sticker-pack API client.
 *
 * TGS bytes are uploaded directly to private object storage using a short-lived
 * signed URL. The API validates the gzip/Lottie payload before it becomes ready.
 * This class does not depend on Telegram sticker APIs or Telegram TL objects.
 */
class ZxergramStickerGateway(
    private val baseUrl: String,
    private val maxStickerBytes: Long = 5L * 1024 * 1024
) {
    private val api = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
    private val objects = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    init {
        require(baseUrl.startsWith("https://", true)) { "ZXERGRAM stickers require HTTPS" }
        require(maxStickerBytes in 1..(5L * 1024 * 1024))
    }

    fun createPack(
        token: String,
        title: String,
        shortName: String,
        description: String = "",
        visibility: String = "public"
    ): ZxergramStickerPack {
        val result = request("POST", "/v1/sticker-packs", token, JSONObject()
            .put("title", title.trim())
            .put("shortName", shortName.trim())
            .put("description", description.trim())
            .put("visibility", visibility))
        return parsePack(result.getJSONObject("pack"))
    }

    fun myPacks(token: String): List<ZxergramStickerPack> =
        parsePacks(request("GET", "/v1/me/sticker-packs", token).optJSONArray("packs"))

    fun installedPacks(token: String): List<ZxergramStickerPack> =
        parsePacks(request("GET", "/v1/me/sticker-packs/installed", token).optJSONArray("packs"))

    fun search(token: String, query: String = ""): List<ZxergramStickerPack> {
        val suffix = if (query.isBlank()) "" else "?q=" + java.net.URLEncoder.encode(query.trim(), "UTF-8")
        return parsePacks(request("GET", "/v1/sticker-packs$suffix", token).optJSONArray("packs"))
    }

    fun pack(token: String, packId: String): ZxergramStickerPackDetails {
        val result = request("GET", "/v1/sticker-packs/$packId", token)
        val stickers = result.optJSONArray("stickers") ?: JSONArray()
        return ZxergramStickerPackDetails(
            pack = parsePack(result.getJSONObject("pack")),
            stickers = (0 until stickers.length()).map { i ->
                val item = stickers.getJSONObject(i)
                ZxergramSticker(
                    id = item.optString("id"),
                    filename = item.optString("original_name"),
                    contentType = item.optString("content_type"),
                    sizeBytes = item.optLong("size_bytes"),
                    position = item.optInt("position"),
                    width = item.optInt("width").takeIf { item.has("width") && !item.isNull("width") },
                    height = item.optInt("height").takeIf { item.has("height") && !item.isNull("height") },
                    durationMs = item.optLong("duration_ms").takeIf { item.has("duration_ms") && !item.isNull("duration_ms") }
                )
            }
        )
    }

    fun uploadTgs(
        token: String,
        packId: String,
        resolver: ContentResolver,
        uri: Uri
    ): ZxergramSticker {
        val metadata = metadata(resolver, uri)
        if (metadata.contentType != "application/x-tgsticker") {
            throw IOException("Only Telegram animated TGS files are accepted in this upload flow")
        }
        val intent = request("POST", "/v1/sticker-packs/$packId/upload-intents", token,
            JSONObject().put("filename", metadata.filename)
                .put("contentType", metadata.contentType)
                .put("sizeBytes", metadata.sizeBytes))
        val stickerId = intent.optString("stickerId")
        val uploadUrl = intent.optString("uploadUrl")
        if (stickerId.isBlank() || !uploadUrl.startsWith("https://", true)) {
            throw IOException("Sticker upload intent is incomplete or insecure")
        }
        val headers = intent.optJSONObject("requiredHeaders")
        val body = object : RequestBody() {
            override fun contentType(): MediaType = metadata.contentType.toMediaType()
            override fun contentLength(): Long = metadata.sizeBytes
            override fun writeTo(sink: BufferedSink) {
                val input = resolver.openInputStream(uri) ?: throw IOException("Cannot open selected TGS file")
                input.source().use { source ->
                    if (sink.writeAll(source) != metadata.sizeBytes) {
                        throw IOException("Sticker file changed during upload")
                    }
                }
            }
        }
        val builder = Request.Builder().url(uploadUrl).put(body)
        headers?.keys()?.forEach { key ->
            val value = headers.optString(key)
            if (value.isNotBlank()) builder.header(key, value)
        }
        objects.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Sticker object upload failed (HTTP ${response.code})")
        }
        request("POST", "/v1/stickers/$stickerId/complete", token, JSONObject())
        return ZxergramSticker(stickerId, metadata.filename, metadata.contentType, metadata.sizeBytes, 0)
    }

    fun deleteSticker(token: String, stickerId: String) {
        request("DELETE", "/v1/stickers/$stickerId", token)
    }

    fun publish(token: String, packId: String): ZxergramStickerPack =
        parsePack(request("POST", "/v1/sticker-packs/$packId/publish", token, JSONObject()).getJSONObject("pack"))

    fun install(token: String, packId: String) {
        request("POST", "/v1/sticker-packs/$packId/install", token, JSONObject())
    }

    fun uninstall(token: String, packId: String) {
        request("DELETE", "/v1/sticker-packs/$packId/install", token)
    }

    fun stickerDownloadUrl(token: String, stickerId: String): String {
        val url = request("GET", "/v1/stickers/$stickerId/url", token).optString("downloadUrl")
        if (!url.startsWith("https://", true)) throw IOException("Sticker download URL is not HTTPS")
        return url
    }

    /** Fetch a signed sticker object without redirects and enforce the TGS size cap. */
    fun downloadTgs(downloadUrl: String): ByteArray {
        if (!downloadUrl.startsWith("https://", true)) {
            throw IOException("Sticker download URL is not HTTPS")
        }
        val request = Request.Builder().url(downloadUrl).get().build()
        objects.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Sticker download failed (HTTP ${response.code})")
            val body = response.body ?: throw IOException("Sticker download returned no body")
            val declaredLength = body.contentLength()
            if (declaredLength > maxStickerBytes) throw IOException("Sticker exceeds the 5 MB limit")
            // Do not trust Content-Length: stream into a bounded buffer so a
            // malformed or chunked object cannot exhaust app memory.
            val output = ByteArrayOutputStream(minOf(maxStickerBytes.toInt(), 64 * 1024))
            val buffer = ByteArray(8 * 1024)
            var total = 0
            body.byteStream().use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > maxStickerBytes.toInt()) {
                        throw IOException("Sticker exceeds the 5 MB limit")
                    }
                    output.write(buffer, 0, count)
                }
            }
            val bytes = output.toByteArray()
            if (bytes.size !in 18..maxStickerBytes.toInt() ||
                bytes[0] != 0x1f.toByte() || bytes[1] != 0x8b.toByte()
            ) {
                throw IOException("Downloaded sticker is not a valid bounded TGS gzip file")
            }
            return bytes
        }
    }

    private fun metadata(resolver: ContentResolver, uri: Uri): UploadMetadata {
        var name = "sticker.tgs"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val n = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0) name = cursor.getString(n) ?: name
                if (s >= 0 && !cursor.isNull(s)) size = cursor.getLong(s)
            }
        }
        name = name.replace(Regex("[\\\\/\\u0000-\\u001f]"), "_").take(180)
        if (!name.endsWith(".tgs", true)) throw IOException("Sticker file must use the .tgs extension")
        if (size !in 18..maxStickerBytes) throw IOException("TGS size must be between 18 bytes and 5 MB")
        val type = resolver.getType(uri)?.lowercase()?.substringBefore(';') ?: "application/x-tgsticker"
        if (type != "application/x-tgsticker" && type != "application/gzip" && type != "application/octet-stream") {
            throw IOException("Unsupported TGS content type")
        }
        return UploadMetadata(name, "application/x-tgsticker", size)
    }

    private fun parsePacks(array: JSONArray?): List<ZxergramStickerPack> =
        (0 until (array?.length() ?: 0)).map { parsePack(array!!.getJSONObject(it)) }

    private fun parsePack(value: JSONObject) = ZxergramStickerPack(
        id = value.optString("id"),
        title = value.optString("title"),
        shortName = value.optString("short_name"),
        description = value.optString("description"),
        visibility = value.optString("visibility"),
        published = value.optBoolean("is_published"),
        stickerCount = value.optInt("sticker_count")
    )

    private fun request(method: String, path: String, token: String, body: JSONObject? = null): JSONObject {
        if (token.isBlank()) throw IOException("A ZXERGRAM session is required")
        val requestBody = body?.toString()?.toRequestBody("application/json; charset=utf-8".toMediaType())
        val builder = Request.Builder().url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $token")
            .method(method, requestBody)
        api.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val message = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                throw IOException(message.ifBlank { "ZXERGRAM sticker API failed (HTTP ${response.code})" })
            }
            return if (raw.isBlank()) JSONObject() else JSONObject(raw)
        }
    }

    private data class UploadMetadata(val filename: String, val contentType: String, val sizeBytes: Long)
}

data class ZxergramStickerPack(
    val id: String,
    val title: String,
    val shortName: String,
    val description: String,
    val visibility: String,
    val published: Boolean,
    val stickerCount: Int
)

data class ZxergramStickerPackDetails(
    val pack: ZxergramStickerPack,
    val stickers: List<ZxergramSticker>
)

data class ZxergramSticker(
    val id: String,
    val filename: String,
    val contentType: String,
    val sizeBytes: Long,
    val position: Int,
    val width: Int? = null,
    val height: Int? = null,
    val durationMs: Long? = null
)
