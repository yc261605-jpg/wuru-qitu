package com.motonav.app.core.data.speedcam

import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraDataUpdaterTest {

    @Test
    fun parseMetadataJson_extractsModifiedDateAndCsvDownloadUrl() {
        val sampleJson = """
            {
              "result": {
                "datasetId": 7320,
                "modifiedDate": "2026-12-02 15:05:19",
                "distribution": [
                  {
                    "resourceFormat": "CSV",
                    "resourceDownloadUrl": "https://opdadm.moi.gov.tw/api/v1/no-auth/resource/api/dataset/TEST/download"
                  }
                ]
              }
            }
        """.trimIndent()

        // 僅測試純 JSON 解析函式，無需真實 DB
        val parser = CameraDataUpdater(
            repository = DummyRepoHelper.nullSafeStub(),
            httpClient = OkHttpClient(),
        )
        val parsed = parser.parseMetadataJson(sampleJson)
        assertEquals("2026-12-02 15:05:19", parsed.modifiedDate)
        assertEquals(
            "https://opdadm.moi.gov.tw/api/v1/no-auth/resource/api/dataset/TEST/download",
            parsed.downloadUrl,
        )
    }

    @Test
    fun m5_parseMetadataSkipsNonCsv_andEnforcesHttpsHostAllowlist() {
        val mixedJson = """
            {
              "result": {
                "modifiedDate": "2026-12-03 10:00:00",
                "distribution": [
                  {
                    "resourceFormat": "JSON",
                    "resourceDownloadUrl": "https://opdadm.moi.gov.tw/dataset/json"
                  },
                  {
                    "resourceFormat": "CSV",
                    "resourceDownloadUrl": "https://opdadm.moi.gov.tw/dataset/csv"
                  }
                ]
              }
            }
        """.trimIndent()
        val onlyJson = """
            {
              "result": {
                "modifiedDate": "2026-12-03 10:00:00",
                "distribution": [
                  {
                    "resourceFormat": "JSON",
                    "resourceDownloadUrl": "https://opdadm.moi.gov.tw/dataset/json"
                  }
                ]
              }
            }
        """.trimIndent()

        val updater = CameraDataUpdater(
            repository = DummyRepoHelper.nullSafeStub(),
            httpClient = OkHttpClient(),
        )

        assertEquals("https://opdadm.moi.gov.tw/dataset/csv", updater.parseMetadataJson(mixedJson).downloadUrl)
        assertNull("找不到 CSV 格式資源時應回傳 null 以走備援 CSV 網址", updater.parseMetadataJson(onlyJson).downloadUrl)

        assertTrue(updater.isAllowedDownloadUrl("https://opdadm.moi.gov.tw/api/v1/download"))
        assertTrue(updater.isAllowedDownloadUrl("https://data.gov.tw/api/v2/rest/dataset/7320"))
        assertFalse("不允許明文 HTTP", updater.isAllowedDownloadUrl("http://opdadm.moi.gov.tw/api/v1/download"))
        assertFalse("不允許非白名單網域", updater.isAllowedDownloadUrl("https://evil.example.com/fake.csv"))
    }
}

private object DummyRepoHelper {
    @Suppress("UNCHECKED_CAST")
    fun nullSafeStub(): CameraRepository {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe")
        f.isAccessible = true
        val unsafe = f.get(null)
        val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return alloc.invoke(unsafe, CameraRepository::class.java) as CameraRepository
    }
}
