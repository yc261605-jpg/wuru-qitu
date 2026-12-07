package com.motonav.app.core.data.network

import android.content.Context
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.Maneuver
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.QuotaCheckResult
import com.motonav.app.core.model.RouteLegSummary
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.model.RouteStep
import com.motonav.app.core.navapi.RoutePlanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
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
import java.io.IOException
import kotlin.math.roundToInt

class QuotaDeniedException(
    val category: QuotaCategory,
    override val message: String,
) : IllegalStateException(message)

/**
 * 共用 Google Routes API v2（TWO_WHEELER）REST 實作，主案與備案共用：
 * - 不依賴 Places SDK / Maps SDK，避免與 Navigation SDK 衝突
 * - 帶 X-Android-Package / X-Android-Cert / X-Goog-FieldMask
 * - 每次規劃重新向服務請求，僅供當前預覽或行程使用，並由 QuotaGuard 控制請求配額
 */
class RoutesApiClient(
    private val context: Context?,
    private val apiKey: String,
    private val isApiKeyConfigured: Boolean,
    private val includeSteps: Boolean,
    private val quotaGuard: QuotaGuard,
    private val httpClient: OkHttpClient,
    private val avoidHighwaysProvider: () -> Boolean = { true },
    private val packageNameProvider: () -> String = { context?.packageName.orEmpty() },
    private val certSha1Provider: () -> String? = { context?.let { AndroidCertHelper.getSigningCertSha1(it) } },
    private val apiKeyProvider: () -> String = { apiKey },
) : RoutePlanner {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun preview(
        origin: GeoPoint,
        dest: Destination,
        maxOptions: Int,
        bypassCache: Boolean,
        quotaCategory: QuotaCategory,
    ): Result<List<RouteOption>> = preview(
        origin = origin,
        dest = dest,
        waypoints = emptyList(),
        maxOptions = maxOptions,
        bypassCache = bypassCache,
        quotaCategory = quotaCategory,
    )

    override suspend fun preview(
        origin: GeoPoint,
        dest: Destination,
        waypoints: List<Destination>,
        maxOptions: Int,
        bypassCache: Boolean,
        quotaCategory: QuotaCategory,
    ): Result<List<RouteOption>> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider()
        if (!isApiKeyConfigured || apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("尚未設定 MAPS_API_KEY（請於 local.properties 填入後重新編譯）"),
            )
        }

        val stops = waypoints.take(RouteOption.MAX_INTERMEDIATE_WAYPOINTS)
        val avoidHighways = avoidHighwaysProvider()
        when (val check = quotaGuard.tryConsume(quotaCategory)) {
            is QuotaCheckResult.Denied -> {
                return@withContext Result.failure(QuotaDeniedException(check.category, check.reason))
            }
            QuotaCheckResult.Allowed -> Unit
        }

        try {
            val bodyJson = buildJsonObject {
                putJsonObject("origin") {
                    putJsonObject("location") {
                        putJsonObject("latLng") {
                            put("latitude", origin.lat)
                            put("longitude", origin.lng)
                        }
                    }
                }
                putJsonObject("destination") {
                    putJsonObject("location") {
                        putJsonObject("latLng") {
                            put("latitude", dest.point.lat)
                            put("longitude", dest.point.lng)
                        }
                    }
                }
                if (stops.isNotEmpty()) {
                    // M3-T3：標準停靠點（不設 via=true）以確保相容 routeToken 與 NavSDK 多站導航
                    putJsonArray("intermediates") {
                        stops.forEach { stop ->
                            addJsonObject {
                                putJsonObject("location") {
                                    putJsonObject("latLng") {
                                        put("latitude", stop.point.lat)
                                        put("longitude", stop.point.lng)
                                    }
                                }
                            }
                        }
                    }
                }
                put("travelMode", "TWO_WHEELER")
                put("polylineQuality", "HIGH_QUALITY")
                put("routingPreference", "TRAFFIC_AWARE")
                putJsonObject("routeModifiers") {
                    put("avoidHighways", avoidHighways)
                }
                put("computeAlternativeRoutes", stops.isEmpty() && maxOptions > 1)
                put("languageCode", "zh-TW")
                put("units", "METRIC")
            }.toString()

            val fieldMask = if (includeSteps) FIELD_MASK_WITH_STEPS else FIELD_MASK_BASIC
            val reqBuilder = Request.Builder()
                .url(COMPUTE_ROUTES_URL)
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .header("X-Goog-Api-Key", apiKey)
                .header("X-Goog-FieldMask", fieldMask)
                .header("X-Android-Package", packageNameProvider())

            certSha1Provider()?.let { sha1 ->
                reqBuilder.header("X-Android-Cert", sha1)
            }

            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IOException(mapHttpErrorToFriendlyMessage(resp.code)),
                    )
                }
                val rawBody = resp.body.string()
                val parsed = parseRoutesResponse(rawBody, avoidHighwaysApplied = avoidHighways).take(maxOptions)
                if (parsed.isEmpty()) {
                    return@withContext Result.failure(IOException("目前無法規劃此目的地的機車路線"))
                }
                Result.success(parsed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IOException("路線查詢失敗，請檢查網路連線後重試", e))
        }
    }

    internal fun parseRoutesResponse(
        rawBody: String,
        avoidHighwaysApplied: Boolean = avoidHighwaysProvider(),
    ): List<RouteOption> {
        val root = json.parseToJsonElement(rawBody).jsonObject
        val routes: JsonArray = root["routes"]?.jsonArray ?: return emptyList()
        return routes.mapIndexedNotNull { idx, elem ->
            val obj = elem as? JsonObject ?: return@mapIndexedNotNull null
            val distanceM = obj["distanceMeters"]?.jsonPrimitive?.intOrNull ?: 0
            val durationStr = obj["duration"]?.jsonPrimitive?.contentOrNull ?: "0s"
            val durationSec = durationStr.removeSuffix("s").toDoubleOrNull()?.roundToInt() ?: 0
            val polyline = obj["polyline"]?.jsonObject?.get("encodedPolyline")
                ?.jsonPrimitive?.contentOrNull.orEmpty()
            val token = obj["routeToken"]?.jsonPrimitive?.contentOrNull
            val description = obj["description"]?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val labels = obj["routeLabels"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                .orEmpty()
            val remoteWarnings = obj["warnings"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
                .orEmpty()
            // M19 合規：永遠固定將機車路線測試版警語列於首位，其餘遠端警語附加其後
            val combinedWarnings = buildList {
                add(TWO_WHEELER_BETA_WARNING)
                remoteWarnings.forEach { w ->
                    if (w != TWO_WHEELER_BETA_WARNING) add(w)
                }
            }
            val legs = obj["legs"]?.jsonArray
            val steps = parseSteps(legs)
            val legSummaries = parseLegSummaries(legs)
            val stepInstructions = extractStepInstructions(legs)
            val highwayHints = RouteHighwayAuditor.detect(
                description = description,
                warnings = remoteWarnings,
                stepInstructions = stepInstructions,
            )

            RouteOption(
                id = "route_$idx",
                distanceM = distanceM,
                durationSec = durationSec,
                encodedPolyline = polyline,
                label = labels.firstOrNull() ?: if (idx == 0) "建議機車路線" else "替代路線 ${idx + 1}",
                warnings = combinedWarnings,
                engineToken = token,
                steps = steps,
                travelMode = "TWO_WHEELER",
                avoidHighwaysApplied = avoidHighwaysApplied,
                description = description,
                highwayHints = highwayHints,
                legSummaries = legSummaries,
            )
        }
    }

    private fun extractStepInstructions(legs: JsonArray?): List<String> {
        if (legs == null) return emptyList()
        return buildList {
            for (legElem in legs) {
                val legObj = legElem as? JsonObject ?: continue
                val stepsArr = legObj["steps"]?.jsonArray ?: continue
                for (stepElem in stepsArr) {
                    val stepObj = stepElem as? JsonObject ?: continue
                    val text = stepObj["navigationInstruction"]?.jsonObject
                        ?.get("instructions")?.jsonPrimitive?.contentOrNull
                        ?.trim()
                    if (!text.isNullOrEmpty()) {
                        add(text)
                    }
                }
            }
        }
    }

    private fun parseLegSummaries(legs: JsonArray?): List<RouteLegSummary> {
        if (legs == null) return emptyList()
        return legs.mapIndexedNotNull { legIdx, legElem ->
            val legObj = legElem as? JsonObject ?: return@mapIndexedNotNull null
            val legDist = legObj["distanceMeters"]?.jsonPrimitive?.intOrNull ?: 0
            val legDurStr = legObj["duration"]?.jsonPrimitive?.contentOrNull ?: "0s"
            val legDurSec = legDurStr.removeSuffix("s").toDoubleOrNull()?.roundToInt() ?: 0
            RouteLegSummary(
                legIndex = legIdx,
                distanceM = legDist,
                durationSec = legDurSec,
            )
        }
    }

    private fun parseSteps(legs: JsonArray?): List<RouteStep> {
        if (legs == null) return emptyList()
        return buildList {
            legs.forEachIndexed { legIdx, legElem ->
                val legObj = legElem as? JsonObject ?: return@forEachIndexed
                val stepsArr = legObj["steps"]?.jsonArray ?: return@forEachIndexed
                for (elem in stepsArr) {
                    val s = elem as? JsonObject ?: continue
                    val dist = s["distanceMeters"]?.jsonPrimitive?.intOrNull ?: 0
                    val navInst = s["navigationInstruction"]?.jsonObject
                    val maneuverStr = navInst?.get("maneuver")?.jsonPrimitive?.contentOrNull
                    val instructions = navInst?.get("instructions")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val startLatLng = s["startLocation"]?.jsonObject?.get("latLng")?.jsonObject
                    val endLatLng = s["endLocation"]?.jsonObject?.get("latLng")?.jsonObject
                    val startLat = startLatLng?.get("latitude")?.jsonPrimitive?.doubleOrNull ?: continue
                    val startLng = startLatLng["longitude"]?.jsonPrimitive?.doubleOrNull ?: continue
                    val endLat = endLatLng?.get("latitude")?.jsonPrimitive?.doubleOrNull ?: startLat
                    val endLng = endLatLng?.get("longitude")?.jsonPrimitive?.doubleOrNull ?: startLng
                    val stepPoly = s["polyline"]?.jsonObject?.get("encodedPolyline")?.jsonPrimitive?.contentOrNull

                    add(
                        RouteStep(
                            maneuver = mapRoutesManeuver(maneuverStr),
                            instruction = instructions.ifBlank { "直行" },
                            roadName = null,
                            distanceM = dist,
                            startPoint = GeoPoint(startLat, startLng),
                            endPoint = GeoPoint(endLat, endLng),
                            encodedPolyline = stepPoly,
                            legIndex = legIdx,
                        ),
                    )
                }
            }
        }
    }

    private fun mapHttpErrorToFriendlyMessage(code: Int): String = when (code) {
        400 -> "路線查詢參數無效，請重新確認目的地"
        401, 403 -> "Google Routes API 授權失敗，請檢查 MAPS_API_KEY 與套件限制設定"
        429 -> "路線查詢過於頻繁，請稍後再試"
        in 500..599 -> "Google 路線服務暫時異常（HTTP $code），請稍後再試"
        else -> "路線查詢失敗（HTTP $code），請稍後再試"
    }

    companion object {
        const val COMPUTE_ROUTES_URL = "https://routes.googleapis.com/directions/v2:computeRoutes"
        const val TWO_WHEELER_BETA_WARNING =
            "Google 機車路線為測試版，可能缺少部分禁行機車或兩段式左轉資訊，請依現場標誌與實際路況行駛。"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        internal const val FIELD_MASK_BASIC =
            "routes.duration,routes.distanceMeters,routes.polyline.encodedPolyline,routes.routeToken,routes.routeLabels,routes.warnings,routes.description,routes.legs.distanceMeters,routes.legs.duration,routes.legs.steps.navigationInstruction.instructions"
        internal const val FIELD_MASK_WITH_STEPS =
            "$FIELD_MASK_BASIC,routes.legs.steps.navigationInstruction.maneuver,routes.legs.steps.distanceMeters,routes.legs.steps.polyline,routes.legs.steps.startLocation,routes.legs.steps.endLocation"

        fun mapRoutesManeuver(raw: String?): Maneuver = when (raw?.uppercase()) {
            "STRAIGHT", "DEPART" -> Maneuver.STRAIGHT
            "TURN_LEFT" -> Maneuver.TURN_LEFT
            "TURN_RIGHT" -> Maneuver.TURN_RIGHT
            "TURN_SLIGHT_LEFT" -> Maneuver.SLIGHT_LEFT
            "TURN_SLIGHT_RIGHT" -> Maneuver.SLIGHT_RIGHT
            "TURN_SHARP_LEFT" -> Maneuver.SHARP_LEFT
            "TURN_SHARP_RIGHT" -> Maneuver.SHARP_RIGHT
            "UTURN_LEFT" -> Maneuver.U_TURN_LEFT
            "UTURN_RIGHT" -> Maneuver.U_TURN_RIGHT
            "ROUNDABOUT_LEFT", "ROUNDABOUT_RIGHT" -> Maneuver.ROUNDABOUT
            "MERGE" -> Maneuver.MERGE
            "FORK_LEFT" -> Maneuver.FORK_LEFT
            "FORK_RIGHT" -> Maneuver.FORK_RIGHT
            "NAME_CHANGE" -> Maneuver.STRAIGHT
            else -> Maneuver.UNKNOWN
        }
    }
}
