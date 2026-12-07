package com.motonav.app.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioAlertModelsTest {

    @Test
    fun promptGain_mapsPercentToUnitRange() {
        assertEquals(1f, AudioAlertPreferences().promptGain, 0f)
        assertEquals(0.35f, AudioAlertPreferences(promptVolumePercent = 35).promptGain, 0.0001f)
        assertEquals(1f, AudioAlertPreferences(promptVolumePercent = 150).promptGain, 0f)
        assertEquals(0f, AudioAlertPreferences(promptVolumePercent = -5).promptGain, 0f)
    }

    @Test
    fun targetStreamIndex_roundsUpAndClamps() {
        assertEquals(12, AudioAlertPreferences.targetStreamIndex(80, 0, 15))
        assertEquals(15, AudioAlertPreferences.targetStreamIndex(100, 0, 15))
        assertEquals(1, AudioAlertPreferences.targetStreamIndex(0, 1, 15))
        assertEquals(1, AudioAlertPreferences.targetStreamIndex(1, 0, 15))
        assertEquals(4, AudioAlertPreferences.targetStreamIndex(50, 0, 7))
    }
}
