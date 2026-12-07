package com.motonav.app.core.data.network

import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.QuotaCategory
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * M1（重算僅扣一次額度）、M2（重算略過快取、扣額在快取未命中之後）、M19（固定 Beta 警語）、m2/m3 驗證測試。
 */
class RoutesApiClientTest {

    private val sampleRoutesJson = """
        {
          "routes": [
            {
              "distanceMeters": 3200,
              "duration": "420s",
              "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
              "routeToken": "tok_123",
              "routeLabels": ["DEFAULT_ROUTE"],
              "warnings": ["部分路段可能施工"],
              "legs": [
                {
                  "steps": [
                    {
                      "distanceMeters": 500,
                      "navigationInstruction": {
                        "maneuver": "DEPART",
                        "instructions": "往北沿中華路直行"
                      },
                      "startLocation": { "latLng": { "latitude": 24.6800, "longitude": 120.8800 } },
                      "endLocation": { "latLng": { "latitude": 24.6845, "longitude": 120.8800 } }
                    }
                  ]
                }
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun m19_m3_parseRoutesResponse_alwaysPrependsBetaWarningAndLeavesUnknownRoadNameNull() {
        val guard = QuotaGuard(InMemoryQuotaPersistence())
        val client = RoutesApiClient(
            context = null,
            apiKey = "test-key",
            isApiKeyConfigured = true,
            includeSteps = true,
            quotaGuard = guard,
            httpClient = OkHttpClient(),
            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { null },
        )

        val parsed = client.parseRoutesResponse(sampleRoutesJson)
        assertEquals(1, parsed.size)
        val route = parsed.first()
        assertEquals(RoutesApiClient.TWO_WHEELER_BETA_WARNING, route.warnings.first())
        assertTrue(route.warnings.contains("部分路段可能施工"))
        assertNull("無明確路名時應留空，不應截斷 instructions 前 24 字", route.steps.first().roadName)
    }

    @Test
    fun m1_m2_previewDoesNotReuseCompleteResponses_andRerouteChargesOnce() = runTest {
        var httpCalls = 0
        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                httpCalls++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sampleRoutesJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val clock = Clock.fixed(Instant.parse("2026-12-03T04:00:00Z"), ZoneId.of("Asia/Taipei"))
        val guard = QuotaGuard(InMemoryQuotaPersistence(), clock = clock)
        val client = RoutesApiClient(
            context = null,
            apiKey = "test-key",
            isApiKeyConfigured = true,
            includeSteps = true,
            quotaGuard = guard,
            httpClient = fakeClient,

            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { null },
        )

        val origin = GeoPoint(24.6800, 120.8800)
        val dest = Destination(DemoLocations.STATION_NAME, DemoLocations.STATION_POINT)

        // 1. 首次預覽：送出 HTTP、扣 1 次 ROUTES_PREVIEW
        assertTrue(client.preview(origin, dest, maxOptions = 1).isSuccess)
        assertEquals(1, httpCalls)
        assertEquals(1, guard.snapshot().counts[QuotaCategory.ROUTES_PREVIEW])

        // 2. 相同座標仍需重新向 Routes API 取得路線
        assertTrue(client.preview(origin, dest, maxOptions = 1).isSuccess)
        assertEquals(2, httpCalls)
        assertEquals(2, guard.snapshot().counts[QuotaCategory.ROUTES_PREVIEW])

        // 3. 偏航重算（bypassCache = true, quotaCategory = FALLBACK_REROUTE）：
        //    送出第 3 次 HTTP，重算僅增加一次配額。
        val reroute = client.preview(
            origin = origin,
            dest = dest,
            maxOptions = 1,
            bypassCache = true,
            quotaCategory = QuotaCategory.FALLBACK_REROUTE,
        )
        assertTrue(reroute.isSuccess)
        assertEquals(3, httpCalls)
        val snap = guard.snapshot()
        assertEquals("重算僅應扣一次 ROUTES_PREVIEW", 3, snap.counts[QuotaCategory.ROUTES_PREVIEW])
        assertEquals(1, snap.tripRerouteCount)
    }

    @Test
    fun m21_t3_requestBodyIncludesTwoWheelerAndAvoidHighways_cacheKeySplitsOnToggle_andFieldMaskIncludesDescription() = runTest {
        val capturedBodies = mutableListOf<String>()
        val capturedFieldMasks = mutableListOf<String>()

        val richRoutesJson = """
            {
              "routes": [
                {
                  "description": "台1線和中華路",
                  "distanceMeters": 6400,
                  "duration": "780s",
                  "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
                  "routeToken": "tok_moto_01",
                  "routeLabels": ["DEFAULT_ROUTE"],
                  "warnings": [],
                  "legs": [
                    {
                      "steps": [
                        {
                          "navigationInstruction": {
                            "instructions": "沿台1線往北行駛"
                          }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val fakeClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBodies.add(buf.readUtf8())
                capturedFieldMasks.add(req.header("X-Goog-FieldMask").orEmpty())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(richRoutesJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        var avoidHighways = true
        val guard = QuotaGuard(InMemoryQuotaPersistence())
        val client = RoutesApiClient(
            context = null,
            apiKey = "test-key",
            isApiKeyConfigured = true,
            includeSteps = false,
            quotaGuard = guard,
            httpClient = fakeClient,
            avoidHighwaysProvider = { avoidHighways },

            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { null },
        )

        val origin = GeoPoint(24.6800, 120.8800)
        val dest = Destination("新竹火車站", GeoPoint(24.8016, 120.9715))

        // 1. 白牌模式（avoidHighways = true）
        val res1 = client.preview(origin, dest, maxOptions = 3)
        assertTrue(res1.isSuccess)
        val opt1 = res1.getOrThrow().first()
        assertEquals("TWO_WHEELER", opt1.travelMode)
        assertTrue(opt1.avoidHighwaysApplied)
        assertEquals("台1線和中華路", opt1.description)
        assertTrue("平面道路不應出現國道警示", opt1.highwayHints.isEmpty())

        assertEquals(1, capturedBodies.size)
        assertTrue(capturedBodies[0].contains("\"travelMode\":\"TWO_WHEELER\""))
        assertTrue(capturedBodies[0].contains("\"routeModifiers\":{\"avoidHighways\":true}"))
        assertTrue(capturedFieldMasks[0].contains("routes.description"))
        assertTrue(capturedFieldMasks[0].contains("routes.legs.steps.navigationInstruction.instructions"))

        // 2. 切換為重機模式（avoidHighways = false）：絕不可命中舊快取，必須重發並送出 false
        avoidHighways = false
        val res2 = client.preview(origin, dest, maxOptions = 3)
        assertTrue(res2.isSuccess)
        val opt2 = res2.getOrThrow().first()
        assertFalse(opt2.avoidHighwaysApplied)
        assertEquals("切換 avoidHighways 後應不命中舊快取而送出第 2 次 HTTP", 2, capturedBodies.size)
        assertTrue(capturedBodies[1].contains("\"routeModifiers\":{\"avoidHighways\":false}"))

        // 驗證 WITH_STEPS FieldMask 不重複列出 navigationInstruction 並包含 description 與 instructions
        assertTrue(RoutesApiClient.FIELD_MASK_WITH_STEPS.contains("routes.description"))
        assertTrue(RoutesApiClient.FIELD_MASK_WITH_STEPS.contains("routes.legs.steps.navigationInstruction.instructions"))
        assertTrue(RoutesApiClient.FIELD_MASK_WITH_STEPS.contains("routes.legs.steps.navigationInstruction.maneuver"))
    }

    @Test
    fun m21_t3_routeHighwayAuditor_detectsHighwaysAccuratelyWithoutFalsePositives() {
        // 1. 偵測國道編號與高速公路別稱（去重且上限 3 筆）
        val detected = RouteHighwayAuditor.detect(
            description = "國道1號和中山高速公路",
            warnings = listOf("此路線包含高速公路路段"),
            stepInstructions = listOf("併入國道 3 號往南", "靠右行駛五楊高架"),
        )
        assertEquals(listOf("國道1號", "中山高速公路", "高速公路"), detected)

        // 2. 僅存在於步驟 instructions（navsdk 變體 includeSteps=false 仍可掃出）
        val fromStepsOnly = RouteHighwayAuditor.detect(
            description = "中華路",
            warnings = emptyList(),
            stepInstructions = listOf("靠左併入國道1號往新竹"),
        )
        assertEquals(listOf("國道1號"), fromStepsOnly)

        // 3. 一般平面道路（台1線、中華路）與非上國道詞組（國道客運轉運站、往國道方向）絕不誤報
        val safe = RouteHighwayAuditor.detect(
            description = "台1線和中華路",
            warnings = emptyList(),
            stepInstructions = listOf(
                "右轉經過國道客運轉運站",
                "靠右沿往國道方向平面側車道行駛",
                "左轉進入光復路二段",
            ),
        )
        assertTrue("平面道路與國道客運／往國道方向不得誤報：$safe", safe.isEmpty())
    }
}
