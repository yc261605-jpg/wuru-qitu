package com.motonav.app.di

import com.motonav.app.core.navapi.LocationProvider
import com.motonav.app.core.navapi.MapSurfaceFactory
import com.motonav.app.core.navapi.NavigationEngine

data class EngineBundle(
    val navigationEngine: NavigationEngine,
    val locationProvider: LocationProvider,
    val mapSurfaceFactory: MapSurfaceFactory,
)
