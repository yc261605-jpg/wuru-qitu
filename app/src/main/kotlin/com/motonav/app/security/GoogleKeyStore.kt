package com.motonav.app.security

import android.content.Context
import com.motonav.app.core.data.network.AndroidCertHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import com.motonav.app.core.data.network.GoogleApiHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

internal fun requiresGoogleKeySetup(publicEdition: Boolean, hasKey: Boolean): Boolean =
    publicEdition && !hasKey

internal class GoogleKeyStore(context: Context) {
    private val store = SecureSecretStore(context, "google_api_credentials", "google_api_key", "motonav-google")
    fun read(): String? = store.read()
    fun save(value: String): Boolean = store.save(value)
    fun clear(): Boolean = store.clear()
}

internal data class GoogleKeyValidation(val placesError: String?, val routesError: String?) {
    val passed: Boolean get() = placesError == null && routesError == null
}

internal object GoogleKeyVerifier {
    private val keyFormat = Regex("[A-Za-z0-9_-]{20,100}")
    private val http = GoogleApiHttpClient.create(
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS),
    )

    fun inputError(key: String): String? =
        if (keyFormat.matches(key)) null else "Google API 金鑰格式不正確。"

    suspend fun validate(context: Context, key: String): GoogleKeyValidation = withContext(Dispatchers.IO) {
        val cert = AndroidCertHelper.getSigningCertSha1(context)
        GoogleKeyValidation(
            placesError = check("Places API (New)", "https://places.googleapis.com/v1/places:autocomplete",
                "suggestions.placePrediction.placeId", """{"input":"Taipei"}""", key, context.packageName, cert),
            routesError = check("Routes API", "https://routes.googleapis.com/directions/v2:computeRoutes",
                "routes.distanceMeters", ROUTES_PROBE, key, context.packageName, cert),
        )
    }

    private fun check(
        service: String,
        url: String,
        fieldMask: String,
        payload: String,
        key: String,
        packageName: String,
        cert: String?,
    ): String? {
        if (cert == null) return "無法取得 App 簽章，請重新安裝官方 APK。"
        val request = Request.Builder()
            .url(url)
            .header("X-Goog-Api-Key", key)
            .header("X-Goog-FieldMask", fieldMask)
            .header("X-Android-Package", packageName)
            .header("X-Android-Cert", cert)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                if (response.isSuccessful) null else error(response.code, response.peekBody(8192).string(), service)
            }
        } catch (_: IOException) {
            "無法連線，請檢查網路後再試。"
        }
    }

    fun error(code: Int, body: String, service: String = "Places API (New)"): String = when {
        "API_KEY_SERVICE_BLOCKED" in body -> "這把金鑰未允許 $service，請檢查 API 限制。"
        "API_KEY_ANDROID_APP_BLOCKED" in body -> "套件名稱或 SHA-1 不符，請檢查 Android 應用程式限制。"
        "API_KEY_INVALID" in body || code == 401 -> "Google 拒絕這把金鑰，請確認輸入內容。"
        code == 403 -> "Google 拒絕存取，請確認已啟用 API、綁定帳單並設定正確限制。"
        code == 429 -> "配額已用盡，請檢查 Google Cloud 專案。"
        else -> "驗證失敗（HTTP $code）。"
    }

    // Fixed public coordinates; validation never sends the rider's location.
    private const val ROUTES_PROBE =
        """{"origin":{"location":{"latLng":{"latitude":25.0478,"longitude":121.5170}}},"destination":{"location":{"latLng":{"latitude":25.0409,"longitude":121.5125}}},"travelMode":"DRIVE"}"""
}
