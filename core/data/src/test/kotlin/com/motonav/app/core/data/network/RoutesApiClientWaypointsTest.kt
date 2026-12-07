package com.motonav.app.core.data.network

import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoPoint
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

/**
 * M3-T3：RoutesApiClient 多停靠點（intermediates）、關閉替代路線、完整多 legs 解析與停靠點順序快取鍵測試。
 */
class RoutesApiClientWaypointsTest {

    private val multiLegJson = """
        {
          "routes": [
            {
              "distanceMeters": 5200,
              "duration": "660s",
              "polyline": { "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@" },
              "routeToken": "tok_multi_01",
              "routeLabels": ["DEFAULT_ROUTE"],
              "description": "中華路和光復路",
              "warnings": [],
              "legs": [
                {
                  "distanceMeters": 1800,
                  "duration": "240s",
                  "steps": [
                    {
                      "distanceMeters": 1800,
                      "navigationInstruction": { "maneuver": "DEPART", "instructions": "沿中華路前往第一停靠點" },
                      "startLocation": { "latLng": { "latitude": 24.6800, "longitude": 120.8800 } },
                      "endLocation": { "latLng": { "latitude": 24.6950, "longitude": 120.8850 } }
                    }
                  ]
                },
                {
                  "distanceMeters": 1400,
                  "duration": "180s",
                  "steps": [
                    {
                      "distanceMeters": 900,
                      "navigationInstruction": { "maneuver": "TURN_RIGHT", "instructions": "右轉光復路" },
                      "startLocation": { "latLng": { "latitude": 24.6950, "longitude": 120.8850 } },
                      "endLocation": { "latLng": { "latitude": 24.7020, "longitude": 120.8900 } }
                    },
                    {
                      "distanceMeters": 500,
                      "navigationInstruction": { "maneuver": "STRAIGHT", "instructions": "直行至第二停靠點" },
                      "startLocation": { "latLng": { "latitude": 24.7020, "longitude": 120.8900 } },
                      "endLocation": { "latLng": { "latitude": 24.7060, "longitude": 120.8920 } }
                    }
                  ]
                },
                {
                  "distanceMeters": 2000,
                  "duration": "240s",
                  "steps": [
                    {
                      "distanceMeters": 2000,
                      "navigationInstruction": { "maneuver": "TURN_LEFT", "instructions": "左轉前往最終目的地" },
                      "startLocation": { "latLng": { "latitude": 24.7060, "longitude": 120.8920 } },
                      "endLocation": { "latLng": { "latitude": 24.7200, "longitude": 120.9000 } }
                    }
                  ]
                }
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun sendsIntermediatesAsStopover_disablesAlternatives_parsesAllLegs_andSplitsCacheByOrder() = runTest {
        val capturedBodies = mutableListOf<String>()
        val fakeHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBodies.add(buf.readUtf8())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(multiLegJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = RoutesApiClient(
            context = null,
            apiKey = "test-key",
            isApiKeyConfigured = true,
            includeSteps = true,
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            httpClient = fakeHttp,

            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { null },
        )

        val origin = GeoPoint(24.6800, 120.8800)
        val stopA = Destination("加油站 A", GeoPoint(24.6950, 120.8850))
        val stopB = Destination("超商 B", GeoPoint(24.7060, 120.8920))
        val dest = Destination("新竹車站", GeoPoint(24.7200, 120.9000))

        // 1. 呼叫 A -> B：驗證 intermediates 格式（無 via=true）、computeAlternativeRoutes=false、完整解析 3 個 legs
        val resAB = client.preview(origin, dest, waypoints = listOf(stopA, stopB), maxOptions = 3)
        assertTrue(resAB.isSuccess)
        val option = resAB.getOrThrow().first()
        assertEquals("tok_multi_01", option.engineToken)
        assertEquals(3, option.legSummaries.size)
        assertEquals(listOf(1800, 1400, 2000), option.legSummaries.map { it.distanceM })
        assertEquals(listOf(240, 180, 240), option.legSummaries.map { it.durationSec })
        assertEquals("應解析全部 3 個 legs 共 4 個 steps", 4, option.steps.size)
        assertEquals(listOf(0, 1, 1, 2), option.steps.map { it.legIndex })

        assertEquals(1, capturedBodies.size)
        val bodyObj = Json.parseToJsonElement(capturedBodies[0]).jsonObject
        assertEquals(false, bodyObj["computeAlternativeRoutes"]?.jsonPrimitive?.booleanOrNull)
        val intermediates = bodyObj["intermediates"]!!.jsonArray
        assertEquals(2, intermediates.size)
        val firstWp = intermediates[0].jsonObject
        assertNull("標準 stopover 不應設 via 欄位", firstWp["via"])
        assertEquals(
            24.6950,
            firstWp["location"]!!.jsonObject["latLng"]!!.jsonObject["latitude"]!!.jsonPrimitive.doubleOrNull!!,
            1e-6,
        )

        // 2. 同順序仍重新取路線
        assertTrue(client.preview(origin, dest, waypoints = listOf(stopA, stopB), maxOptions = 3).isSuccess)
        assertEquals(2, capturedBodies.size)

        // 3. 調換順序為 B -> A 時，新請求應依調換後順序送出
        assertTrue(client.preview(origin, dest, waypoints = listOf(stopB, stopA), maxOptions = 3).isSuccess)
        assertEquals("停靠點順序改變時必須重發請求", 3, capturedBodies.size)
        val secondBody = Json.parseToJsonElement(capturedBodies[2]).jsonObject
        val firstAfterSwap = secondBody["intermediates"]!!.jsonArray[0]
            .jsonObject["location"]!!.jsonObject["latLng"]!!.jsonObject["latitude"]!!.jsonPrimitive.doubleOrNull!!
        assertEquals(24.7060, firstAfterSwap, 1e-6)
    }

    @Test
    fun capsIntermediatesAtMaxFiveStops_andKeepsAlternativesEnabledWhenNoWaypoints() = runTest {
        val capturedBodies = mutableListOf<String>()
        val fakeHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = Buffer()
                req.body?.writeTo(buf)
                capturedBodies.add(buf.readUtf8())
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(multiLegJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = RoutesApiClient(
            context = null,
            apiKey = "test-key",
            isApiKeyConfigured = true,
            includeSteps = true,
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            httpClient = fakeHttp,

            packageNameProvider = { "com.motonav.app" },
            certSha1Provider = { null },
        )

        val origin = GeoPoint(24.6800, 120.8800)
        val dest = Destination("終點", GeoPoint(24.7500, 120.9200))
        val sevenStops = (1..7).map { i ->
            Destination("站 $i", GeoPoint(24.68 + i * 0.005, 120.88 + i * 0.003))
        }

        assertTrue(client.preview(origin, dest, waypoints = sevenStops, maxOptions = 3).isSuccess)
        val bodyWithStops = Json.parseToJsonElement(capturedBodies[0]).jsonObject
        assertEquals(5, bodyWithStops["intermediates"]!!.jsonArray.size)
        assertFalse(bodyWithStops["computeAlternativeRoutes"]!!.jsonPrimitive.booleanOrNull!!)

        assertTrue(client.preview(origin, dest, waypoints = emptyList(), maxOptions = 3).isSuccess)
        val bodyNoStops = Json.parseToJsonElement(capturedBodies[1]).jsonObject
        assertNull(bodyNoStops["intermediates"])
        assertTrue(bodyNoStops["computeAlternativeRoutes"]!!.jsonPrimitive.booleanOrNull!!)
    }
}
