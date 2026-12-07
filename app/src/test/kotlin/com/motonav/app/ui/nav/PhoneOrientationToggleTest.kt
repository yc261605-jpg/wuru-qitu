package com.motonav.app.ui.nav

import com.motonav.app.core.model.MapOrientationMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** M3.1-T5：手機導航頁朝向切換鈕與 fallback 2D 俯視跟車鏡頭 bearing */
class PhoneOrientationToggleTest {

    @Test
    fun 車頭朝上沿用定位航向_正北朝上固定0() {
        assertEquals(87f, phoneNavigationCameraBearing(MapOrientationMode.HEADING_UP, 87f)!!, 0f)
        assertNull(phoneNavigationCameraBearing(MapOrientationMode.HEADING_UP, null))
        assertEquals(0f, phoneNavigationCameraBearing(MapOrientationMode.NORTH_UP, 87f)!!, 0f)
        assertEquals(0f, phoneNavigationCameraBearing(MapOrientationMode.NORTH_UP, null)!!, 0f)
    }

    @Test
    fun 快捷鈕文字顯示目前模式且點擊後切換() {
        assertEquals("車頭", phoneOrientationChipLabel(MapOrientationMode.HEADING_UP))
        assertEquals("正北", phoneOrientationChipLabel(MapOrientationMode.NORTH_UP))
        assertEquals("正北", phoneOrientationChipLabel(MapOrientationMode.HEADING_UP.toggled()))
        assertEquals("車頭", phoneOrientationChipLabel(MapOrientationMode.NORTH_UP.toggled()))
    }
}
