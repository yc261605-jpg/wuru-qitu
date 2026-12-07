package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.CameraSource
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** v1.6.0 T2：來源規格、7320 新資源 ID、每來源白名單（完整主機名）與重新導向檢查。 */
class CameraSourceSpecTest {

    private val a = CameraSourceSpec.NPA_7320
    private val b = CameraSourceSpec.NPA_HWY_13940

    @Test
    fun npa7320_fallbackUsesNewResourceId() {
        assertTrue(CameraRepository.DEFAULT_CSV_URL.contains("5E4A9368-6939-419D-B377-CF208D22D29D"))
        assertFalse(CameraRepository.DEFAULT_CSV_URL.contains("287EB137"))
        assertEquals(CameraRepository.DEFAULT_CSV_URL, a.fallbackDownloadUrl)
        assertNull("13940 檔名帶日期，不設固定備援網址", b.fallbackDownloadUrl)
        assertEquals(CameraRepository.DATASET_KEY, CameraSource.NPA_7320.key)
        assertEquals(listOf(CameraSource.NPA_7320, CameraSource.NPA_HWY_13940), CameraSourceSpec.ALL.map { it.source })
    }

    @Test
    fun tgosHost_isAllowedOnlyForHighwaySource() {
        val zip = "https://www.tgos.tw/tgos/VirtualDir/Product/x/1150720-國道公路固定式測速照相地點.zip"
        assertTrue(b.isAllowedUrl(zip))
        assertFalse("www.tgos.tw 只對 13940 有效", a.isAllowedUrl(zip))
        assertTrue(b.isAllowedUrl("https://data.gov.tw/api/v2/rest/dataset/13940"))
    }

    @Test
    fun lookalikeHostsAndPlainHttp_areRejected() {
        assertFalse(b.isAllowedUrl("https://evil.tgos.tw.example.com/a.zip"))
        assertFalse(b.isAllowedUrl("http://www.tgos.tw/a.zip"))
        assertFalse("只接受完整主機名，不接受其他 *.tgos.tw", b.isAllowedUrl("https://map.tgos.tw/a.zip"))
        assertFalse(b.isAllowedUrl("https://tgos.tw/a.zip"))
        assertFalse(b.isAllowedUrl("https://opdadm.moi.gov.tw/x"))
        assertFalse(a.isAllowedUrl("https://opdadm.moi.gov.tw.evil.com/x"))
        assertFalse(a.isAllowedUrl("http://opdadm.moi.gov.tw/x"))
        assertFalse(a.isAllowedUrl("not a url"))
    }

    @Test
    fun npa7320_keepsLegacySuffixCompatibility() {
        assertTrue(a.isAllowedUrl("https://opdadm.moi.gov.tw/api/v1/download"))
        assertTrue(a.isAllowedUrl("https://data.gov.tw/api/v2/rest/dataset/7320"))
        assertTrue(a.isAllowedUrl("https://www.npa.gov.tw/x.csv"))
        assertTrue(a.isAllowedUrl("https://foo.moi.gov.tw/x.csv"))
    }

    @Test
    fun chineseFileName_isPercentEncodedByOkHttp() {
        val url = "https://www.tgos.tw/tgos/VirtualDir/Product/c2dd3a68/1150720-國道公路固定式測速照相地點.zip"
        val parsed = url.toHttpUrlOrNull()!!
        assertTrue(parsed.toString().contains("%E5%9C%8B%E9%81%93"))
        assertTrue(b.isAllowedUrl(parsed))
    }

    @Test
    fun redirectToHostOutsideAllowlist_isRejected() {
        val start = CameraRepository.DEFAULT_CSV_URL
        val http = FakeHttp().on(
            start,
            FakeHttp.Route(body = ByteArray(500) { 'a'.code.toByte() }, redirectTo = "https://evil.example.com/x.csv"),
        )
        val updater = CameraDataUpdater(
            repository = StubRepository.allocate(),
            httpClient = http.client,
        )
        try {
            updater.downloadBytes(start)
            fail("導向到白名單外主機必須拒絕")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("白名單外"))
        }

        // 導向到白名單內主機則允許
        val ok = FakeHttp().on(
            start,
            FakeHttp.Route(body = ByteArray(500) { 'a'.code.toByte() }, redirectTo = "https://www.npa.gov.tw/x.csv"),
        )
        val bytes = CameraDataUpdater(StubRepository.allocate(), ok.client).downloadBytes(start)
        assertEquals(500, bytes.size)
    }
}

/** 不需要 DB 的純函式測試用：略過建構子配置一個 CameraRepository 實例 */
internal object StubRepository {
    fun allocate(): CameraRepository {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val f = unsafeClass.getDeclaredField("theUnsafe")
        f.isAccessible = true
        val unsafe = f.get(null)
        val alloc = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return alloc.invoke(unsafe, CameraRepository::class.java) as CameraRepository
    }
}
