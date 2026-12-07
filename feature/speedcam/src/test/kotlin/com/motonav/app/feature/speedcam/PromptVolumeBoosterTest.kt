package com.motonav.app.feature.speedcam

import com.motonav.app.core.model.AudioAlertPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptVolumeBoosterTest {

    private class FakeVolume(var current: Int, val max: Int = 15, var allowSet: Boolean = true) : StreamVolumeGateway {
        val history = mutableListOf<Int>()
        override fun currentIndex(): Int = current
        override fun minIndex(): Int = 0
        override fun maxIndex(): Int = max
        override fun setIndex(index: Int): Boolean {
            if (!allowSet) return false
            current = index
            history += index
            return true
        }
    }

    private class FakeFocus : AudioFocusGateway {
        var held = false
        override fun requestNavigationFocus(): Boolean {
            held = true
            return true
        }
        override fun abandonNavigationFocus() {
            held = false
        }
    }

    private var prefs = AudioAlertPreferences(boostEnabled = true, boostTargetPercent = 80)

    @Test
    fun raisesToTarget_thenRestoresOriginal() {
        val vol = FakeVolume(current = 4)
        val booster = PromptVolumeBooster(vol) { prefs }
        booster.raise()
        assertEquals(12, vol.current)
        assertTrue(booster.isBoosted)
        booster.restore()
        assertEquals(4, vol.current)
        assertFalse(booster.isBoosted)
    }

    @Test
    fun disabled_doesNothing() {
        prefs = prefs.copy(boostEnabled = false)
        val vol = FakeVolume(current = 4)
        val booster = PromptVolumeBooster(vol) { prefs }
        booster.raise()
        booster.restore()
        assertEquals(emptyList<Int>(), vol.history)
    }

    @Test
    fun alreadyLouderThanTarget_isNotLowered() {
        val vol = FakeVolume(current = 14)
        val booster = PromptVolumeBooster(vol) { prefs }
        booster.raise()
        booster.restore()
        assertEquals(14, vol.current)
        assertEquals(emptyList<Int>(), vol.history)
    }

    @Test
    fun userChangedVolumeDuringPrompt_isRespected() {
        val vol = FakeVolume(current = 4)
        val booster = PromptVolumeBooster(vol) { prefs }
        booster.raise()
        vol.current = 9 // 使用者播報中自己按了音量鍵
        booster.restore()
        assertEquals(9, vol.current)
    }

    @Test
    fun secondRaise_keepsFirstOriginal() {
        val vol = FakeVolume(current = 4)
        val booster = PromptVolumeBooster(vol) { prefs }
        booster.raise()
        booster.raise()
        booster.restore()
        assertEquals(4, vol.current)
    }

    @Test
    fun setRefused_leavesNothingToRestore() {
        val vol = FakeVolume(current = 4, allowSet = false)
        val booster = PromptVolumeBooster(vol) { prefs }
        booster.raise()
        assertFalse(booster.isBoosted)
        booster.restore()
        assertEquals(4, vol.current)
    }

    @Test
    fun focusGateway_boostsWhileFocusHeld() {
        val vol = FakeVolume(current = 3)
        val focus = FakeFocus()
        val gateway = BoostingAudioFocusGateway(focus, PromptVolumeBooster(vol) { prefs })
        assertTrue(gateway.requestNavigationFocus())
        assertEquals(12, vol.current)
        gateway.abandonNavigationFocus()
        assertEquals(3, vol.current)
        assertFalse(focus.held)
    }

    @Test
    fun shortSpeechTexts() {
        assertEquals("測速 60", SpeechTexts.approach(com.motonav.app.core.model.CameraType.FIXED_SPEED, 60))
        assertEquals("闖紅燈 50", SpeechTexts.approach(com.motonav.app.core.model.CameraType.RED_LIGHT, 50))
        assertEquals("區間 70", SpeechTexts.approach(com.motonav.app.core.model.CameraType.SECTION_SPEED, 70))
        assertEquals("兩百", SpeechTexts.countdown(200))
    }
}
