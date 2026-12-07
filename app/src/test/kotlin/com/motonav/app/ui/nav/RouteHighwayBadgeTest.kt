package com.motonav.app.ui.nav

import com.motonav.app.core.model.RouteOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteHighwayBadgeTest {

    private fun option(hints: List<String> = emptyList()) = RouteOption(
        id = "route_0",
        distanceM = 1_000,
        durationSec = 120,
        encodedPolyline = "",
        highwayHints = hints,
    )

    @Test
    fun noConclusionBeforeLoadingCompletes() {
        assertNull(resolveHighwayBadge(isLoading = true, selectedOption = option(), avoidHighwaysActive = true))
        assertNull(resolveHighwayBadge(isLoading = false, selectedOption = null, avoidHighwaysActive = true))
    }

    @Test
    fun badgeReflectsHintsAndPreference() {
        assertEquals("✓ 已要求避開國道", resolveHighwayBadge(false, option(), true)?.text)
        assertEquals("⚠️ 請確認路段", resolveHighwayBadge(false, option(listOf("國道1號")), true)?.text)
        assertEquals("含國道（重機）", resolveHighwayBadge(false, option(), false)?.text)
    }

    @Test
    fun missingDescriptionIsStatedHonestly() {
        assertEquals("未提供主要道路", routeViaLabel(null))
        assertEquals("未提供主要道路", routeViaLabel(" "))
        assertEquals("經由：中華路", routeViaLabel("中華路"))
    }
}
