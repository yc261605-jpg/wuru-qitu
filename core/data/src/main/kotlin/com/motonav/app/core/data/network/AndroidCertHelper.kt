package com.motonav.app.core.data.network

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

object AndroidCertHelper {
    /**
     * 取得目前 App 簽章憑證的 SHA-1（大寫無冒號），供 Google REST API
     * `X-Android-Cert` 標頭驗證 Android-restricted API Key。
     */
    fun getSigningCertSha1(context: Context): String? {
        return runCatching {
            val pm = context.packageManager
            val pkg = context.packageName
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
            }
            val certBytes = signatures?.firstOrNull()?.toByteArray() ?: return null
            val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
            digest.joinToString(separator = "") { "%02X".format(it) }
        }.getOrNull()
    }
}
