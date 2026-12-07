package com.motonav.app.engine.fallback

import com.motonav.app.core.data.quota.InMemoryQuotaPersistence
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.model.DemoLocations
import com.motonav.app.core.model.Destination
import com.motonav.app.core.model.GeoFix
import com.motonav.app.core.model.GeoPoint
import com.motonav.app.core.model.QuotaCategory
import com.motonav.app.core.model.RouteOption
import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.feature.speedcam.AudioFocusGateway
import com.motonav.app.feature.speedcam.SpeechArbiter
import com.motonav.app.feature.speedcam.SpeechSink
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.9.2 審查項 C：改道失敗（離線）後暫停不能永遠不解除，騎回原路線要恢復原路線測速。 */
class V192RerouteFailureRecoveryTest {
    private val initialEncoded = "_p~iF~ps|U_ulLnnqC_mqNvxq`@"
    private val initialPts = FallbackRouteFollower.decodePolyline(initialEncoded)
    private var nextTimeMs = 10_000L

    private fun fixAt(point: GeoPoint, accuracyM: Float = 5f) =
        GeoFix(point, 0f, 12f, accuracyM, nextTimeMs).also { nextTimeMs += 1_000L }

    private suspend fun TestScope.failedReroute(): Pair<FallbackNavigationEngine, MutableSharedFlow<GeoFix>> {
        val fixes = MutableSharedFlow<GeoFix>(extraBufferCapacity = 16)
        val planner = object : RoutePlanner {
            override suspend fun preview(
                origin: GeoPoint,
                dest: Destination,
                maxOptions: Int,
                bypassCache: Boolean,
                quotaCategory: QuotaCategory,
            ): Result<List<RouteOption>> = Result.failure(IllegalStateException("offline"))
        }
        val location = object : LocationProvider {
            override val fixes: Flow<GeoFix> = fixes
            override fun start() = Unit
            override fun stop() = Unit
            override suspend fun awaitCurrentFix(timeoutMs: Long): GeoFix? = null
        }
        val arbiter = SpeechArbiter(
            audioFocusGateway = object : AudioFocusGateway {
                override fun requestNavigationFocus(): Boolean = true
                override fun abandonNavigationFocus() = Unit
            },
            speechSink = object : SpeechSink {
                override suspend fun speakText(text: String, utteranceId: String): Boolean = true
                override suspend fun playOverspeedTone(): Boolean = true
                override fun stopImmediate() = Unit
                override fun release() = Unit
            },
            navSdkSpeaksGuidance = false,
            guidanceProvider = { null },
            scope = this,
        )
        val engine = FallbackNavigationEngine(
            isApiKeyConfigured = true,
            routePlanner = planner,
            locationProvider = location,
            quotaGuard = QuotaGuard(InMemoryQuotaPersistence()),
            speechArbiter = arbiter,
            scope = this,
        )
        val option = RouteOption("r_init", 1_500, 180, initialEncoded, "建議機車路線")
        assertTrue(engine.startGuidance(Destination("目的地", initialPts.last()), option = option).isSuccess)
        testScheduler.runCurrent()
        repeat(3) {
            fixes.emit(fixAt(DemoLocations.STATION_POINT))
            testScheduler.runCurrent()
        }
        testScheduler.advanceUntilIdle()
        return engine to fixes
    }

    @Test
    fun failedRerouteIsFlaggedSoAlertsCanFallBackToCruise() = runTest {
        val (engine, _) = failedReroute()
        val state = engine.cameraRouteState.value
        assertTrue(state.pending)
        assertTrue(state.rerouteFailed)
        assertEquals(initialPts, state.points)
        engine.stopGuidance()
    }

    @Test
    fun threeAccurateFixesBackOnTheOriginalRouteRepublishIt() = runTest {
        val (engine, fixes) = failedReroute()
        val failed = engine.cameraRouteState.value
        repeat(2) {
            fixes.emit(fixAt(initialPts.first()))
            testScheduler.runCurrent()
        }
        assertTrue("two fixes are not enough", engine.cameraRouteState.value.pending)
        fixes.emit(fixAt(initialPts.first()))
        testScheduler.runCurrent()
        val restored = engine.cameraRouteState.value
        assertFalse(restored.pending)
        assertFalse(restored.rerouteFailed)
        assertEquals(initialPts, restored.points)
        assertTrue(restored.revision > failed.revision)
        engine.stopGuidance()
    }

    @Test
    fun inaccurateFixResetsTheBackOnRouteCount() = runTest {
        val (engine, fixes) = failedReroute()
        listOf(5f, 5f, 60f, 5f, 5f).forEach { accuracy ->
            fixes.emit(fixAt(initialPts.first(), accuracy))
            testScheduler.runCurrent()
        }
        assertTrue(engine.cameraRouteState.value.pending)
        fixes.emit(fixAt(initialPts.first()))
        testScheduler.runCurrent()
        assertFalse(engine.cameraRouteState.value.pending)
        engine.stopGuidance()
    }
}
