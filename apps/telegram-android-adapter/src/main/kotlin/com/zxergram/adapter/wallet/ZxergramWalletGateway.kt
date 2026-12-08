package com.zxergram.adapter.wallet

import org.json.JSONArray
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** ZXERGRAM Stars, Premium and gift economy API, including privileged instant-grant actions. */
class ZxergramWalletGateway(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    init { require(baseUrl.startsWith("https://", true)) }

    fun snapshot(accessToken: String): ZxergramWalletSnapshot {
        require(accessToken.isNotBlank())
        return ZxergramWalletSnapshot(
            stars = get("/v1/me/stars", accessToken),
            starPackages = get("/v1/me/stars/packages", accessToken),
            premium = get("/v1/me/premium", accessToken),
            gifts = get("/v1/me/gifts", accessToken),
            plans = get("/v1/premium/plans", accessToken),
            access = get("/v1/me/access", accessToken).optJSONObject("access") ?: JSONObject()
        )
    }

    fun marketplaceAssets(accessToken: String): List<ZxergramMarketplaceAsset> {
        val array = get("/v1/marketplace/assets", accessToken).optJSONArray("assets") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { asset ->
                ZxergramMarketplaceAsset(
                    id = asset.optString("id"),
                    type = asset.optString("asset_type"),
                    code = asset.optString("asset_code"),
                    title = asset.optString("title"),
                    description = asset.optString("description"),
                    priceMinor = asset.optLong("price_minor"),
                    currency = asset.optString("currency", "USD")
                )
            }
        }
    }

    fun requestMarketplaceOrder(accessToken: String, assetId: String): ZxergramMarketplaceOrder {
        require(UUID_PATTERN.matches(assetId))
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/v1/marketplace/orders")
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $accessToken")
            .post(JSONObject().put("assetId", assetId).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "ثبت درخواست ناموفق بود (${response.code})" }
                throw IOException(error)
            }
            val result = JSONObject(raw)
            return ZxergramMarketplaceOrder(
                id = result.optString("orderId"),
                status = result.optString("status"),
                amountMinor = result.optLong("amountMinor"),
                currency = result.optString("currency", "USD")
            )
        }
    }

    /** Server grants internal Stars immediately, but only for server-verified owner/admin roles. */
    fun purchaseStars(accessToken: String, packageId: String, idempotencyKey: String): JSONObject {
        require(UUID_PATTERN.matches(packageId) && UUID_PATTERN.matches(idempotencyKey))
        return post("/v1/me/stars/purchase", accessToken,
            JSONObject().put("packageId", packageId).put("idempotencyKey", idempotencyKey))
    }

    /** Activates a configured Premium plan immediately for server-verified owner/admin roles. */
    fun purchasePremium(accessToken: String, planId: String, idempotencyKey: String): JSONObject {
        require(UUID_PATTERN.matches(planId) && UUID_PATTERN.matches(idempotencyKey))
        return post("/v1/me/premium/purchase", accessToken,
            JSONObject().put("planId", planId).put("idempotencyKey", idempotencyKey))
    }

    private fun post(path: String, token: String, payload: JSONObject): JSONObject {
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "عملیات فروشگاه ناموفق بود (${response.code})" }
                throw IOException(error)
            }
            return try { JSONObject(raw) }
            catch (_: Exception) { throw IOException("پاسخ فروشگاه ZXERGRAM نامعتبر است") }
        }
    }

    private fun get(path: String, token: String): JSONObject {
        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + path)
            .header("Accept", "application/json")
            .header("Cache-Control", "no-store")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val error = runCatching { JSONObject(raw).optString("error") }.getOrDefault("")
                    .ifBlank { "درخواست کیف پول ناموفق بود (${response.code})" }
                throw IOException(error)
            }
            return try { JSONObject(raw) }
            catch (_: Exception) { throw IOException("پاسخ کیف پول ZXERGRAM نامعتبر است") }
        }
    }
}

data class ZxergramWalletSnapshot(
    val stars: JSONObject,
    val starPackages: JSONObject,
    val premium: JSONObject,
    val gifts: JSONObject,
    val plans: JSONObject,
    val access: JSONObject
) {
    fun canPurchase(): Boolean = access.optString("role") in setOf("owner", "admin")
    fun starBalance(): String = if (stars.optBoolean("unlimited")) "نامحدود" else stars.optString("balance", "0")

    fun premiumTitle(): String {
        val subscription = premium.optJSONObject("subscription") ?: return "فعال نیست"
        return subscription.optString("title").ifBlank { "فعال" }
    }

    fun premiumExpiry(): String {
        val subscription = premium.optJSONObject("subscription") ?: return ""
        val expiry = subscription.optString("ends_at").takeUnless { it.isBlank() || it == "null" }
            ?: return "بدون تاریخ انقضا"
        return expiry.replace("T", " ").take(16)
    }

    fun giftItems(): List<String> {
        val array = gifts.optJSONArray("gifts") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { gift ->
                val title = gift.optString("title").ifBlank { gift.optString("code") }
                val expiry = gift.optString("expires_at").takeUnless { it.isBlank() || it == "null" }
                if (expiry == null) "🎁 $title · دائمی" else "🎁 $title · تا ${expiry.replace("T", " ").take(10)}"
            }
        }
    }

    fun planItems(): List<String> {
        val array = plans.optJSONArray("plans") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { plan ->
                val title = plan.optString("title")
                val days = plan.optInt("duration_days")
                val price = plan.optLong("price_minor")
                val currency = plan.optString("currency", "USD")
                val features = plan.optJSONArray("features")?.let(::stringArray).orEmpty()
                buildString {
                    append(title).append(" · ").append(days).append(" روز · ")
                    append(price).append(" ").append(currency)
                    if (features.isNotEmpty()) append("\n").append(features.joinToString("، "))
                }
            }
        }
    }

    fun recentTransactions(): List<String> {
        val array = stars.optJSONArray("transactions") ?: JSONArray()
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { tx ->
                val delta = tx.optLong("delta")
                val sign = if (delta > 0) "+" else ""
                "$sign$delta ستاره · ${tx.optString("reason")} · ${tx.optString("created_at").replace("T", " ").take(16)}"
            }
        }
    }

    private fun stringArray(array: JSONArray): List<String> =
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
}

data class ZxergramMarketplaceAsset(
    val id: String,
    val type: String,
    val code: String,
    val title: String,
    val description: String,
    val priceMinor: Long,
    val currency: String
)

data class ZxergramMarketplaceOrder(
    val id: String,
    val status: String,
    val amountMinor: Long,
    val currency: String
)

private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
