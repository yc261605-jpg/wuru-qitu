package com.motonav.app.di

import android.content.Context
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.engine.fallback.FallbackLocationProvider
import com.motonav.app.engine.fallback.FallbackMapSurfaceFactory
import com.motonav.app.engine.fallback.FallbackNavigationEngine
import com.motonav.app.feature.speedcam.SpeechArbiter

object EngineBindings {
    const val includeRouteSteps: Boolean = true
    const val navSdkSpeaksGuidance: Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun configureRuntimeKey(key: String) = Unit

    fun createBundle(
        context: Context,
        isApiKeyConfigured: Boolean,
        routePlanner: RoutePlanner,
        quotaGuard: QuotaGuard,
        speechArbiter: SpeechArbiter,
        avoidHighwaysProvider: () -> Boolean = { true },
    ): EngineBundle {
        val locationProvider = FallbackLocationProvider(context)
        val engine = FallbackNavigationEngine(
            isApiKeyConfigured = isApiKeyConfigured,
            routePlanner = routePlanner,
            locationProvider = locationProvider,
            quotaGuard = quotaGuard,
            speechArbiter = speechArbiter,
        )
        val surfaceFactory = FallbackMapSurfaceFactory()
        return EngineBundle(
            navigationEngine = engine,
            locationProvider = locationProvider,
            mapSurfaceFactory = surfaceFactory,
        )
    }
}
