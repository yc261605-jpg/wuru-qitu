package com.motonav.app.security

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.motonav.app.core.data.network.GoogleApiHttpClient
import okhttp3.Request
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GoogleKeyTest {
    @Test
    fun encryptsStoresReadsAndClearsSecret() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val key = SecretKeySpec(ByteArray(32) { 42 }, "AES")
        val store = SecureSecretStore(context, "test_secrets", "google", "test") { key }
        val example = "sample-api-key"
        assertNull(store.read())
        assertTrue(store.save(example))
        assertNotEquals(example, context.getSharedPreferences("test_secrets", 0).getString("google", null))
        assertEquals(example, store.read())
        assertTrue(store.clear())
        assertNull(store.read())
    }

    @Test
    fun requiresSetupOnlyForPublicUsersWithoutKey() {
        assertTrue(requiresGoogleKeySetup(publicEdition = true, hasKey = false))
        assertFalse(requiresGoogleKeySetup(publicEdition = true, hasKey = true))
        assertFalse(requiresGoogleKeySetup(publicEdition = false, hasKey = false))
    }

    @Test
    fun explainsGoogleHttpAndServiceErrors() {
        assertTrue(GoogleKeyVerifier.error(401, "").contains("確認輸入"))
        assertTrue(GoogleKeyVerifier.error(403, "").contains("帳單"))
        assertTrue(GoogleKeyVerifier.error(403, "API_KEY_SERVICE_BLOCKED").contains("未允許 Places"))
        assertTrue(GoogleKeyVerifier.error(403, "API_KEY_SERVICE_BLOCKED", "Routes API").contains("未允許 Routes"))
        assertFalse(GoogleKeyValidation(null, "denied").passed)
        assertFalse(GoogleKeyValidation("denied", null).passed)
        assertTrue(GoogleKeyValidation(null, null).passed)
    }

    @Test
    fun keyTransportRejectsNonGoogleDestinationsWithoutFollowingRedirects() {
        val client = GoogleApiHttpClient.create()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        listOf(
            "http://places.googleapis.com/",
            "https://routes.googleapis.com.example.invalid/",
            "https://routes.googleapis.com:444/",
        ).forEach { url ->
            val request = Request.Builder().url(url).header("X-Goog-Api-Key", "test-key").build()
            val failure = runCatching { client.newCall(request).execute().close() }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertEquals("Unexpected Google API destination", failure?.message)
        }
    }
}
