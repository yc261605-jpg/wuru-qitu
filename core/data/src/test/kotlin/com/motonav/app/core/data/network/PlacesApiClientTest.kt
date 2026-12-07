package com.motonav.app.core.data.network

import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.QuotaCategory
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * M2-T3：PlacesApiClient（Places API New REST）單元測試：
 * - 驗證 Autocomplete URL、Headers、TW 區域偏置、無 biasLocation 時不帶假座標
 * - 驗證 Place Details Essentials FieldMask（不含 rating/openingHours 等高價欄位）與回應解析
 * - 驗證 PLACES_AUTOCOMPLETE(150) / PLACES_DETAILS(50) 配額扣抵與滿額拒絕
 */
class PlacesApiClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val sampleAutocompleteJson = """
        {
          "suggestions": [
            {
              "placePrediction": {
                "placeId": "ChIJ_demo_station",
                "structuredFormat": {
                  "mainText": { "text": "${DemoLocations.STATION_NAME}" },
                  "secondaryText": { "text": "${DemoLocations.STATION_ADDRESS_WITH_COUNTRY}" }
                },
                "distanceMeters": 1250
              }
            }
          ]
        }
    """.trimIndent()

    private val sampleDetailsJson = """
        {
          "id": "ChIJ_demo_station",
          "formattedAddress": "${DemoLocations.FORMATTED_STATION_ADDRESS}",
          "location": {
            "latitude": ${DemoLocations.STATION_LAT},
            "longitude": ${DemoLocations.STATION_LNG}
          }
        }
    """.trimIndent()

    private fun readRequestBody(req: Request): String {
        val buf = Buffer()
        req.body?.writeTo(buf)
        return buf.readUtf8()
    }

    @Test
    fun autocomplete_sendsRequiredHeadersAndTaiwanBias_andOmitsFakeLocationWhenBiasIsNull() = runTest {
        val capturedRequests = mutableListOf<Pair<Request, String>>()
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                capturedRequests.add(req to readRequestBody(req))
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sampleAutocompleteJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val clock = Clock.fixed(Instant.parse("2026-12-03T04:00:00Z"), ZoneId.of("Asia/Taipei"))
        val guard = QuotaGuard(InMemoryQuotaPersistence(), clock = clock)
        val client = PlacesApiClient(
            context = null,
            apiKey = "test-api-key",
            isApiKeyConfigured = true,
            quotaGuard = guard,
            httpClient = fakeClient,
            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { "AABBCCDDEEFF" },
        )

        // 1. 無真實定位（biasLocation = null）-> 不得附帶假座標 locationBias 或 origin
        val res1 = client.autocomplete(
            query = DemoLocations.TOWN,
            sessionToken = "tok-uuid-1",
            biasLocation = null,
        )
        assertTrue(res1.isSuccess)
        val list = res1.getOrThrow()
        assertEquals(1, list.size)
        assertEquals("ChIJ_demo_station", list[0].placeId)
        assertEquals(DemoLocations.STATION_NAME, list[0].primaryText)
        assertEquals(DemoLocations.STATION_ADDRESS_WITH_COUNTRY, list[0].secondaryText)
        assertEquals(1250, list[0].distanceMeters)

        val (req1, body1Str) = capturedRequests[0]
        assertEquals(PlacesApiClient.AUTOCOMPLETE_URL, req1.url.toString())
        assertEquals("test-api-key", req1.header("X-Goog-Api-Key"))
        assertEquals("com.motonav.app", req1.header("X-Android-Package"))
        assertEquals("AABBCCDDEEFF", req1.header("X-Android-Cert"))
        assertEquals(PlacesApiClient.AUTOCOMPLETE_FIELD_MASK, req1.header("X-Goog-FieldMask"))

        val body1 = json.parseToJsonElement(body1Str).jsonObject
        assertEquals(DemoLocations.TOWN, body1["input"]!!.jsonPrimitive.content)
        assertEquals("tok-uuid-1", body1["sessionToken"]!!.jsonPrimitive.content)
        assertEquals("zh-TW", body1["languageCode"]!!.jsonPrimitive.content)
        assertEquals("TW", body1["regionCode"]!!.jsonPrimitive.content)
        assertEquals(listOf("TW"), body1["includedRegionCodes"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertNull("biasLocation=null 時不得送出假座標 locationBias", body1["locationBias"])
        assertNull("biasLocation=null 時不得送出假座標 origin", body1["origin"])

        // 2. 有真實定位 -> 附帶 20km locationBias 與 origin
        val res2 = client.autocomplete(
            query = DemoLocations.STATION_NAME,
            sessionToken = "tok-uuid-1",
            biasLocation = GeoPoint(24.6800, 120.8800),
        )
        assertTrue(res2.isSuccess)
        val body2 = json.parseToJsonElement(capturedRequests[1].second).jsonObject
        assertNotNull(body2["locationBias"])
        assertNotNull(body2["origin"])
        assertEquals(2, guard.snapshot().counts[QuotaCategory.PLACES_AUTOCOMPLETE])
    }

    @Test
    fun fetchDetails_locksEssentialsFieldMask_parsesDestination_andEnforcesQuota() = runTest {
        var capturedReq: Request? = null
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                capturedReq = chain.request()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sampleDetailsJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val clock = Clock.fixed(Instant.parse("2026-12-03T04:00:00Z"), ZoneId.of("Asia/Taipei"))
        val persistence = InMemoryQuotaPersistence()
        val guard = QuotaGuard(persistence, clock = clock)
        val client = PlacesApiClient(
            context = null,
            apiKey = "test-api-key",
            isApiKeyConfigured = true,
            quotaGuard = guard,
            httpClient = fakeClient,
            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { "AABBCCDDEEFF" },
        )

        // 1. 呼叫端傳入 Autocomplete mainText -> 直接沿用作為景點名稱（免請求 Pro displayName）
        val res = client.fetchDetails("ChIJ_demo_station", "tok-uuid-1", preferredName = DemoLocations.STATION_NAME)
        assertTrue(res.isSuccess)
        val dest = res.getOrThrow()
        assertEquals(DemoLocations.STATION_NAME, dest.name)
        assertEquals("ChIJ_demo_station", dest.placeId)
        assertEquals(DemoLocations.FORMATTED_STATION_ADDRESS, dest.address)
        assertEquals(DemoLocations.STATION_LAT, dest.point.lat, 1e-5)
        assertEquals(DemoLocations.STATION_LNG, dest.point.lng, 1e-5)

        val req = capturedReq!!
        assertEquals("GET", req.method)
        assertTrue(req.url.toString().contains("/v1/places/ChIJ_demo_station"))
        assertTrue(req.url.toString().contains("sessionToken=tok-uuid-1"))
        val mask = req.header("X-Goog-FieldMask")!!
        assertEquals("id,formattedAddress,location,attributions", mask)
        assertFalse("FieldMask 嚴禁包含 Pro 計費層級欄位 displayName", mask.contains("displayName"))
        assertFalse("FieldMask 嚴禁包含高價欄位 rating", mask.contains("rating"))
        assertFalse("FieldMask 嚴禁包含高價欄位 openingHours", mask.contains("openingHours"))
        assertEquals(1, guard.snapshot().counts[QuotaCategory.PLACES_DETAILS])

        // 2. 呼叫端未傳 preferredName -> 安全退回 formattedAddress
        val fallbackRes = client.fetchDetails("ChIJ_demo_station", "tok-uuid-2")
        assertTrue(fallbackRes.isSuccess)
        assertEquals(DemoLocations.FORMATTED_STATION_ADDRESS, fallbackRes.getOrThrow().name)

        // 消耗至配額上限 (50) 後必須回傳 QuotaDeniedException
        repeat(QuotaCategory.PLACES_DETAILS.dailyLimit - 2) {
            assertTrue(client.fetchDetails("ChIJ_demo_station", "tok-x").isSuccess)
        }
        val denied = client.fetchDetails("ChIJ_demo_station", "tok-over")
        assertTrue(denied.isFailure)
        assertTrue("配額用盡必須回 QuotaDeniedException", denied.exceptionOrNull() is QuotaDeniedException)
    }

    @Test
    fun m2_oversizedResponseOver256Kb_isSafelyRejected() = runTest {
        val oversizedPayload = """{"suggestions":[],"pad":"${"A".repeat(260 * 1024)}"}"""
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(oversizedPayload.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val guard = QuotaGuard(InMemoryQuotaPersistence())
        val client = PlacesApiClient(
            context = null,
            apiKey = "test-api-key",
            isApiKeyConfigured = true,
            quotaGuard = guard,
            httpClient = fakeClient,
            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { "AABB" },
        )

        val autoRes = client.autocomplete(DemoLocations.TOWN, "tok-big", null)
        assertTrue("超過 256 KB 的 Autocomplete 回應應安全拒絕", autoRes.isFailure)

        val detailRes = client.fetchDetails("ChIJ_big", "tok-big")
        assertTrue("超過 256 KB 的 Place Details 回應應安全拒絕", detailRes.isFailure)
    }

    @Test
    fun m3_autocompleteFieldMaskIncludesTextText_andFallbackParsingWorks() {
        assertTrue(
            "AUTOCOMPLETE_FIELD_MASK 應包含 suggestions.placePrediction.text.text 與備援解析對齊",
            PlacesApiClient.AUTOCOMPLETE_FIELD_MASK.contains("suggestions.placePrediction.text.text"),
        )
        val guard = QuotaGuard(InMemoryQuotaPersistence())
        val client = PlacesApiClient(
            context = null,
            apiKey = "test-api-key",
            isApiKeyConfigured = true,
            quotaGuard = guard,
            httpClient = OkHttpClient(),
        )
        val textOnlyJson = """
            {
              "suggestions": [
                {
                  "placePrediction": {
                    "placeId": "ChIJ_text_only",
                    "text": { "text": "${DemoLocations.STATION_STREET}" }
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = client.parseAutocompleteResponse(textOnlyJson)
        assertEquals(1, parsed.size)
        assertEquals("ChIJ_text_only", parsed[0].placeId)
        assertEquals(DemoLocations.STATION_STREET, parsed[0].primaryText)
        assertEquals("", parsed[0].secondaryText)
    }
}
