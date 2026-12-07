package com.motonav.app.core.data.network

import android.content.Context
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.PlaceAttribution
import com.motonav.app.core.model.PlaceSuggestion
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.QuotaCheckResult
import com.motonav.app.core.navapi.PlaceSearchClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Places API (New) Session Token 生命週期管理器（純 Kotlin，便於單元測試）：
 * - 同一搜尋輪次（連續輸入）共用單一 UUID v4 sessionToken，合併 Google 計費
 * - 選取候選地點呼叫 fetchDetails 前取出並立即作廢，下一輪搜尋自動生成新 UUID
 * - 清空輸入框或閒置超過 3 分鐘（180,000 ms）自動作廢
 */
class PlaceSessionManager(
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val tokenGenerator: () -> String = { UUID.randomUUID().toString() },
    private val idleTtlMs: Long = DEFAULT_IDLE_TTL_MS,
) {
    private var activeToken: String? = null
    private var lastActivityMs: Long = 0L

    @Synchronized
    fun currentOrCreateToken(): String {
        val now = nowProvider()
        val existing = activeToken
        if (existing != null && (now - lastActivityMs) < idleTtlMs) {
            lastActivityMs = now
            return existing
        }
        val created = tokenGenerator()
        activeToken = created
        lastActivityMs = now
        return created
    }

    /**
     * 取出當前 Session Token 供 Place Details 使用，並立即作廢輪替（無論成功或失敗，下輪搜尋皆換新 UUID）。
     */
    @Synchronized
    fun consumeTokenForDetails(): String {
        val token = currentOrCreateToken()
        activeToken = null
        lastActivityMs = 0L
        return token
    }

    @Synchronized
    fun invalidate() {
        activeToken = null
        lastActivityMs = 0L
    }

    @Synchronized
    internal fun peekActiveTokenForTest(): String? = activeToken

    companion object {
        const val DEFAULT_IDLE_TTL_MS: Long = 180_000L
        const val DEBOUNCE_MS: Long = 400L

        /**
         * 觸發門檻：英數字至少 2 字，或含任一中文字（非 ASCII 字元）即觸發。
         */
        fun shouldTriggerAutocomplete(query: String): Boolean {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return false
            return trimmed.length >= 2 || trimmed.any { it.code > 0x7F }
        }
    }
}

/**
 * Google Places API (New) REST 客戶端：
 * - 零 Places SDK 相依，純 OkHttp + kotlinx.serialization
 * - 附帶 X-Android-Package / X-Android-Cert，相容 Android-restricted API Key
 * - Place Details FieldMask 嚴格鎖定 Essentials 階層（id,formattedAddress,location，不含 Pro 層級 displayName）
 * - HTTP 回應嚴格套用 256 KB 讀取上限，避免異常大回應導致 OOM
 * - 整合 QuotaGuard（PLACES_AUTOCOMPLETE 150/日、PLACES_DETAILS 50/日）
 */
class PlacesApiClient(
    private val context: Context?,
    private val apiKey: String,
    private val isApiKeyConfigured: Boolean,
    private val quotaGuard: QuotaGuard,
    private val httpClient: OkHttpClient,
    private val packageNameProvider: () -> String = { context?.packageName.orEmpty() },
    private val certSha1Provider: () -> String? = { context?.let { AndroidCertHelper.getSigningCertSha1(it) } },
    private val apiKeyProvider: () -> String = { apiKey },
) : PlaceSearchClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun autocomplete(
        query: String,
        sessionToken: String,
        biasLocation: GeoPoint?,
    ): Result<List<PlaceSuggestion>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@withContext Result.success(emptyList())
        }
        val apiKey = apiKeyProvider()
        if (!isApiKeyConfigured || apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("尚未設定 MAPS_API_KEY（請於 local.properties 填入後重新編譯）"),
            )
        }

        when (val check = quotaGuard.tryConsume(QuotaCategory.PLACES_AUTOCOMPLETE)) {
            is QuotaCheckResult.Denied -> {
                return@withContext Result.failure(QuotaDeniedException(check.category, check.reason))
            }
            QuotaCheckResult.Allowed -> Unit
        }

        try {
            val bodyJson = buildJsonObject {
                put("input", trimmed)
                put("sessionToken", sessionToken)
                putJsonArray("includedRegionCodes") { add("TW") }
                put("regionCode", "TW")
                put("languageCode", "zh-TW")
                if (biasLocation != null) {
                    putJsonObject("locationBias") {
                        putJsonObject("circle") {
                            putJsonObject("center") {
                                put("latitude", biasLocation.lat)
                                put("longitude", biasLocation.lng)
                            }
                            put("radius", BIAS_RADIUS_METERS)
                        }
                    }
                    putJsonObject("origin") {
                        put("latitude", biasLocation.lat)
                        put("longitude", biasLocation.lng)
                    }
                }
            }.toString()

            val reqBuilder = Request.Builder()
                .url(AUTOCOMPLETE_URL)
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .header("X-Goog-Api-Key", apiKey)
                .header("X-Goog-FieldMask", AUTOCOMPLETE_FIELD_MASK)
                .header("X-Android-Package", packageNameProvider())

            certSha1Provider()?.let { sha1 ->
                reqBuilder.header("X-Android-Cert", sha1)
            }

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException(mapHttpErrorToFriendlyMessage(resp.code)))
                }
                val rawBody = readBoundedBody(resp)
                Result.success(parseAutocompleteResponse(rawBody))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IOException("地點搜尋失敗，請檢查網路連線（離線仍可使用下方常用地點）", e))
        }
    }

    override suspend fun fetchDetails(
        placeId: String,
        sessionToken: String,
        preferredName: String?,
    ): Result<Destination> = withContext(Dispatchers.IO) {
        val cleanId = placeId.trim()
        if (cleanId.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("地點識別碼不可為空"))
        }
        val apiKey = apiKeyProvider()
        if (!isApiKeyConfigured || apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("尚未設定 MAPS_API_KEY（請於 local.properties 填入後重新編譯）"),
            )
        }

        when (val check = quotaGuard.tryConsume(QuotaCategory.PLACES_DETAILS)) {
            is QuotaCheckResult.Denied -> {
                return@withContext Result.failure(QuotaDeniedException(check.category, check.reason))
            }
            QuotaCheckResult.Allowed -> Unit
        }

        try {
            val encodedId = URLEncoder.encode(cleanId, StandardCharsets.UTF_8.name())
            val url = "$PLACE_DETAILS_BASE_URL/$encodedId?languageCode=zh-TW&regionCode=TW" +
                sessionToken.takeIf { it.isNotBlank() }?.let {
                    "&sessionToken=${URLEncoder.encode(it, StandardCharsets.UTF_8.name())}"
                }.orEmpty()

            val reqBuilder = Request.Builder()
                .url(url)
                .get()
                .header("X-Goog-Api-Key", apiKey)
                .header("X-Goog-FieldMask", DETAILS_FIELD_MASK)
                .header("X-Android-Package", packageNameProvider())

            certSha1Provider()?.let { sha1 ->
                reqBuilder.header("X-Android-Cert", sha1)
            }

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(IOException(mapHttpErrorToFriendlyMessage(resp.code)))
                }
                val rawBody = readBoundedBody(resp)
                val dest = parseDetailsResponse(
                    rawBody = rawBody,
                    fallbackPlaceId = cleanId,
                    preferredName = preferredName,
                )
                    ?: return@withContext Result.failure(IOException("無法取得此地點的座標資訊"))
                Result.success(dest)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IOException("讀取地點詳情失敗，請檢查網路連線（離線仍可使用下方常用地點）", e))
        }
    }

    /**
     * m2：限制 HTTP 回應讀取上限（預設 256 KB），避免異常或惡意超大回應造成 OOM。
     */
    private fun readBoundedBody(resp: Response, maxBytes: Long = MAX_RESPONSE_BYTES): String {
        val body = resp.body
        val contentLength = body.contentLength()
        if (contentLength > maxBytes) {
            throw IOException("回應內容超過 ${maxBytes / 1024} KB 上限")
        }
        val source = body.source()
        val buffer = Buffer()
        var totalRead = 0L
        while (true) {
            val toRead = (maxBytes + 1L) - totalRead
            val read = source.read(buffer, toRead)
            if (read == -1L) break
            totalRead += read
            if (totalRead > maxBytes) {
                throw IOException("回應內容超過 ${maxBytes / 1024} KB 上限")
            }
        }
        return buffer.readUtf8()
    }

    internal fun parseAutocompleteResponse(rawBody: String): List<PlaceSuggestion> {
        if (rawBody.isBlank()) return emptyList()
        val root = json.parseToJsonElement(rawBody).jsonObject
        val suggestions = root["suggestions"]?.jsonArray ?: return emptyList()
        return suggestions.mapNotNull { elem ->
            val prediction = (elem as? JsonObject)?.get("placePrediction")?.jsonObject
                ?: return@mapNotNull null
            val placeId = prediction["placeId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val structured = prediction["structuredFormat"]?.jsonObject
            val mainText = structured?.get("mainText")?.jsonObject?.get("text")
                ?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: prediction["text"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull?.trim()
                ?: return@mapNotNull null
            val secondaryText = structured?.get("secondaryText")?.jsonObject?.get("text")
                ?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val distanceM = prediction["distanceMeters"]?.jsonPrimitive?.intOrNull

            PlaceSuggestion(
                placeId = placeId,
                primaryText = mainText,
                secondaryText = secondaryText,
                distanceMeters = distanceM,
            )
        }
    }

    internal fun parseDetailsResponse(
        rawBody: String,
        fallbackPlaceId: String,
        preferredName: String? = null,
    ): Destination? {
        if (rawBody.isBlank()) return null
        val root = json.parseToJsonElement(rawBody).jsonObject
        val loc = root["location"]?.jsonObject ?: return null
        val lat = loc["latitude"]?.jsonPrimitive?.doubleOrNull ?: return null
        val lng = loc["longitude"]?.jsonPrimitive?.doubleOrNull ?: return null
        val id = root["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: fallbackPlaceId
        val address = root["formattedAddress"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        // m1：沿用 Autocomplete 建議清單的 mainText，未傳則退回 formattedAddress，避免請求 Pro 計費層級 displayName
        val name = preferredName?.trim()?.takeIf { it.isNotEmpty() }
            ?: address
            ?: "目的地"

        return Destination(
            name = name,
            point = GeoPoint(lat, lng),
            placeId = id,
            address = address,
            attributions = (root["attributions"] as? JsonArray).orEmpty().mapNotNull { item ->
                val fields = item as? JsonObject ?: return@mapNotNull null
                val provider = fields["provider"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val uri = fields["providerUri"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                PlaceAttribution(provider, uri)
            },
        )
    }

    private fun mapHttpErrorToFriendlyMessage(code: Int): String = when (code) {
        400 -> "地點搜尋參數無效，請重新輸入關鍵字"
        401, 403 -> "Places API (New) 授權失敗，請確認已於 GCP 啟用 Places API (New) 並檢查 API Key 套件與憑證限制"
        429 -> "地點搜尋過於頻繁，請稍後再試"
        in 500..599 -> "Google 地點服務暫時異常（HTTP $code），請稍後再試"
        else -> "地點搜尋失敗（HTTP $code），請稍後再試"
    }

    companion object {
        const val AUTOCOMPLETE_URL = "https://places.googleapis.com/v1/places:autocomplete"
        const val PLACE_DETAILS_BASE_URL = "https://places.googleapis.com/v1/places"
        // m3：與 parseAutocompleteResponse 備援欄位對齊，補上 suggestions.placePrediction.text.text
        const val AUTOCOMPLETE_FIELD_MASK =
            "suggestions.placePrediction.placeId,suggestions.placePrediction.text.text,suggestions.placePrediction.structuredFormat.mainText.text,suggestions.placePrediction.structuredFormat.secondaryText.text,suggestions.placePrediction.distanceMeters"
        // m1：僅請求 Essentials 階層欄位（移除 Pro 層級 displayName）
        const val DETAILS_FIELD_MASK = "id,formattedAddress,location,attributions"
        const val MAX_RESPONSE_BYTES: Long = 256L * 1024L
        const val BIAS_RADIUS_METERS = 20_000.0
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
