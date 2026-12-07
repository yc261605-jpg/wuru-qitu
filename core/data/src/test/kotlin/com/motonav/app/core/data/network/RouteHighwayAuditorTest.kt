package com.motonav.app.core.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** m4：非行駛語境排除與快速公路／快速道路提示。 */
class RouteHighwayAuditorTest {

    @Test
    fun nonDrivingContextsAreNotReported() {
        val hints = RouteHighwayAuditor.detect(
            description = "高速公路局前路口",
            stepInstructions = listOf(
                "沿高速公路橋下直行",
                "於中山高速公路橋下右轉",
                "經快速道路橋下迴轉",
                "前往交通部高速公路局",
            ),
        )
        assertTrue(hints.toString(), hints.isEmpty())
    }

    @Test
    fun expresswaysAreReportedWithTheirOwnName() {
        assertEquals(
            listOf("台61線快速公路"),
            RouteHighwayAuditor.detect(description = "台61線快速公路"),
        )
        assertEquals(
            listOf("快速道路"),
            RouteHighwayAuditor.detect(description = null, stepInstructions = listOf("靠左行駛上快速道路")),
        )
    }

    @Test
    fun realHighwayStillReportedAlongsideExcludedContext() {
        assertEquals(
            listOf("國道1號"),
            RouteHighwayAuditor.detect(
                description = null,
                stepInstructions = listOf("高速公路橋下左轉後併入國道1號"),
            ),
        )
    }
}
