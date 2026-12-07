package com.motonav.app.di

import android.app.Application
import android.content.Context
import com.motonav.app.engine.navsdk.configureNavSdkApiKey
import com.motonav.app.core.data.quota.QuotaGuard
import com.motonav.app.core.navapi.RoutePlanner
import com.motonav.app.engine.navsdk.NavsdkLocationProvider
import com.motonav.app.engine.navsdk.NavsdkMapSurfaceFactory
import com.motonav.app.engine.navsdk.NavsdkNavigationEngine
import com.motonav.app.feature.speedcam.SpeechArbiter

object EngineBindings {
    const val includeRouteSteps: Boolean = false
    const val navSdkSpeaksGuidance: Boolean = true

    fun configureRuntimeKey(key: String) = configureNavSdkApiKey(key)

    fun createBundle(
        context: Context,
        isApiKeyConfigured: Boolean,
        routePlanner: RoutePlanner,
        quotaGuard: QuotaGuard,
        speechArbiter: SpeechArbiter,
        avoidHighwaysProvider: () -> Boolean = { true },
    ): EngineBundle {
        val app = context.applicationContext as Application
        val engine = NavsdkNavigationEngine(
            application = app,
            isApiKeyConfigured = isApiKeyConfigured,
            quotaGuard = quotaGuard,
            avoidHighwaysProvider = avoidHighwaysProvider,
        )
        val locationProvider = NavsdkLocationProvider(app)
        val surfaceFactory = NavsdkMapSurfaceFactory()
        return EngineBundle(
            navigationEngine = engine,
            locationProvider = locationProvider,
            mapSurfaceFactory = surfaceFactory,
        )
    }
}
