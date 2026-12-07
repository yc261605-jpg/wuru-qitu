package com.motonav.app.ui.settings

import com.motonav.app.BuildConfig
import com.motonav.app.di.AppGraph
import android.app.Activity
import android.app.Application
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FeedbackFormTest {
    @Test
    fun multiMarkerSettingIsAvailableOnlyInThePrivateEdition() {
        val hasSetter = AppGraph::class.java.methods.any { it.name == "setShowOnlyApproachingCameraOnCar" }
        assertEquals(!BuildConfig.IS_PUBLIC_EDITION, hasSetter)
    }

    @Test
    fun opensFormWithoutPrefilledData() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

        FeedbackForm.open(activity)

        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(
            "https://docs.google.com/forms/d/e/1FAIpQLScV9vcpGYAAIJakMO0j0Ug-5MXn6TubZTn4Rh4N4iPUHOnV7A/viewform",
            intent.dataString,
        )
    }
}
