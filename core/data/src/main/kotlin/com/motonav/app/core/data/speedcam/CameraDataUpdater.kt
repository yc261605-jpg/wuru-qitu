package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.CameraDatasetDiff
import com.motonav.app.core.model.DatasetMeta
import com.motonav.app.core.model.SourceUpdateOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * 測速開放資料遠端更新（v1.6.0 多來源，規格 §2.6、§2.7）：
 * 1. 逐來源（7320 全國 CSV、13940 國道 ZIP）查 data.gov.tw metadata 取得 modifiedDate 與下載網址。
 * 2. modifiedDate 與本機相同（且非強制）→ Unchanged；否則下載並比對 CSV 的 SHA-256。
 * 3. 內容不同才解析、換成穩定 ID 並套用該來源的匯入防呆，未通過即視為該來源 Failed。
 * 4. 任一來源 Fresh：Fresh 新資料＋其他來源 DB 舊資料重新合併，單一交易整批取代；
 *    全部 Unchanged／Failed：不寫入，只更新 Unchanged 來源的 lastCheckedAt。
 * 任何來源的例外都只影響該來源，其他來源與本機資料照常保留。
 */
class CameraDataUpdater(
    private val repository: CameraRepository,
    private val httpClient: OkHttpClient,
    private val specs: List<CameraSourceSpec> = CameraSourceSpec.ALL,
    private val maxResponseBytes: Int = MAX_CSV_RESPONSE_BYTES,
    private val zipReader: SafeZipReader = SafeZipReader(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 一次多來源更新的結果 */
    data class UpdateResult(
        /** 依來源優先序排列 */
        val outcomes: List<SourceUpdateOutcome>,
        /** 有寫入 DB 時才非 null */
        val diff: CameraDatasetDiff?,
        /** 本次結束後本機總筆數 */
        val totalCount: Int,
        /** 有寫入時為寫入後全部相機的穩定 ID */
        val validIds: Set<Long>?,
    ) {
        val wroteData: Boolean get() = diff != null
        val failures: List<SourceUpdateOutcome.Failed>
            get() = outcomes.filterIsInstance<SourceUpdateOutcome.Failed>()
        val allFailed: Boolean get() = outcomes.isNotEmpty() && failures.size == outcomes.size
        val isPartial: Boolean get() = failures.isNotEmpty() && !allFailed
    }

    data class DatasetMetadataPayload(
        val modifiedDate: String?,
        val downloadUrl: String?,
    )

    suspend fun checkAndUpdate(forceDownload: Boolean = false): UpdateResult = withContext(Dispatchers.IO) {
        val currentMetas = runCatching { repository.getMetas() }.getOrElse { emptyMap() }
        val completeSources = repository.getCompleteSources()
        val outcomes = specs.map { spec ->
            fetchSource(spec, currentMetas[spec.source], spec.source in completeSources, forceDownload)
        }
        val now = clock()
        val fresh = outcomes.filterIsInstance<SourceUpdateOutcome.Fresh>()
        val unchanged = outcomes.filterIsInstance<SourceUpdateOutcome.Unchanged>().mapTo(HashSet()) { it.source }

        if (fresh.isNotEmpty()) {
            try {
                val applied = repository.replaceAllSources(fresh, unchanged, now)
                return@withContext UpdateResult(outcomes, applied.diff, applied.diff.totalCount, applied.validIds)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 寫入失敗：交易已整批回滾，所有 Fresh 來源改記為失敗
                val reason = "寫入本機資料庫失敗：${e.message ?: e::class.java.simpleName}"
                val degraded = outcomes.map {
                    if (it is SourceUpdateOutcome.Fresh) SourceUpdateOutcome.Failed(it.source, reason) else it
                }
                return@withContext UpdateResult(degraded, null, safeCount(), null)
            }
        }

        if (unchanged.isNotEmpty()) {
            runCatching { repository.markChecked(unchanged, now) }
        }
        UpdateResult(outcomes, null, safeCount(), null)
    }

    private suspend fun safeCount(): Int = runCatching { repository.countAll() }.getOrDefault(0)

    private fun fetchSource(
        spec: CameraSourceSpec,
        current: DatasetMeta?,
        hasSnapshot: Boolean,
        force: Boolean,
    ): SourceUpdateOutcome {
        val source = spec.source
        return try {
            // 7320 metadata 失敗時降級走固定備援網址；13940 檔名帶日期、無備援，metadata 失敗即失敗
            val remoteMeta = runCatching { fetchRemoteMetadata(spec) }.getOrNull()
            val remoteModified = remoteMeta?.modifiedDate
            val candidateUrl = remoteMeta?.downloadUrl?.takeIf { it.isNotBlank() && spec.isAllowedUrl(it) }
            val downloadUrl = candidateUrl ?: spec.fallbackDownloadUrl
                ?: return SourceUpdateOutcome.Failed(
                    source,
                    if (remoteMeta == null) "無法取得資料集資訊（data.gov.tw ${spec.datasetId}）" else "資料集資訊中找不到可用的 CSV 下載網址",
                )

            val parserUpToDate = hasSnapshot && current != null && current.parserVersion >= CameraCsvParser.PARSER_VERSION
            if (!force && parserUpToDate && !remoteModified.isNullOrBlank() &&
                current?.remoteModifiedDate == remoteModified
            ) {
                return SourceUpdateOutcome.Unchanged(source, "遠端 modifiedDate（$remoteModified）與本機相同")
            }

            val payload = downloadBytes(
                downloadUrl,
                spec,
                maxBytes = if (spec.zipped) SafeZipReader.MAX_ZIP_BYTES else maxResponseBytes,
            )
            val csvBytes = if (spec.zipped) zipReader.extractCsv(payload).bytes else payload
            val newSha256 = CameraCsvParser.sha256Hex(csvBytes)
            if (parserUpToDate && current?.contentSha256 == newSha256) {
                return SourceUpdateOutcome.Unchanged(source, "CSV 內容 SHA-256 與本機一致（${newSha256.take(10)}）")
            }

            val report = CameraRepository.parseSourceCsv(source, csvBytes)
            CameraRepository.validateImportReport(report, existingCount = current?.rowCount ?: 0, spec = spec)
            val now = clock()
            SourceUpdateOutcome.Fresh(
                source = source,
                cameras = report.cameras,
                meta = DatasetMeta(
                    datasetKey = source.key,
                    sourceUrl = downloadUrl,
                    remoteModifiedDate = remoteModified,
                    contentSha256 = newSha256,
                    rowCount = report.cameras.size,
                    parserVersion = CameraCsvParser.PARSER_VERSION,
                    importedAt = now,
                    lastCheckedAt = now,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SourceUpdateOutcome.Failed(source, e.message ?: e::class.java.simpleName)
        }
    }

    internal fun parseMetadataJson(body: String): DatasetMetadataPayload {
        val root = json.parseToJsonElement(body).jsonObject
        val resultObj: JsonObject = root["result"]?.jsonObject ?: root

        val modifiedDate = resultObj["modifiedDate"]?.jsonPrimitive?.contentOrNull
            ?: resultObj["metadataModified"]?.jsonPrimitive?.contentOrNull
            ?: resultObj["modified"]?.jsonPrimitive?.contentOrNull

        val distArray: JsonArray? = resultObj["distribution"]?.jsonArray
        // 嚴格只選擇 CSV 資源，避免誤挑 JSON/XML 下載連結（m5）
        val csvUrl = distArray
            ?.mapNotNull { it as? JsonObject }
            ?.firstOrNull { obj ->
                val format = obj["resourceFormat"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                val url = obj["resourceDownloadUrl"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                format.equals("CSV", ignoreCase = true) && url.isNotBlank()
            }
            ?.get("resourceDownloadUrl")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.trim()

        return DatasetMetadataPayload(
            modifiedDate = modifiedDate,
            downloadUrl = csvUrl,
        )
    }

    /** 以 7320 白名單檢查（舊版相容）；各來源請用 [CameraSourceSpec.isAllowedUrl] */
    internal fun isAllowedDownloadUrl(rawUrl: String): Boolean = CameraSourceSpec.NPA_7320.isAllowedUrl(rawUrl)

    private fun fetchRemoteMetadata(spec: CameraSourceSpec): DatasetMetadataPayload? {
        if (!spec.isAllowedUrl(spec.metadataUrl)) return null
        val req = Request.Builder()
            .url(spec.metadataUrl)
            .header("Accept", "application/json")
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            // 重新導向後的最終網址也必須通過白名單
            if (!spec.isAllowedUrl(resp.request.url)) return null
            val bytes = readBoundedBytes(resp.body.byteStream(), MAX_METADATA_RESPONSE_BYTES)
            val body = bytes.toString(Charsets.UTF_8)
            if (body.isBlank()) return null
            return runCatching { parseMetadataJson(body) }.getOrNull()
        }
    }

    internal fun downloadBytes(
        url: String,
        spec: CameraSourceSpec = CameraSourceSpec.NPA_7320,
        maxBytes: Int = maxResponseBytes,
    ): ByteArray {
        if (!spec.isAllowedUrl(url)) {
            throw IOException("測速資料下載網址未通過 HTTPS 與官方網域白名單驗證")
        }
        val req = Request.Builder()
            .url(url)
            .get()
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IOException("下載測速資料失敗：HTTP ${resp.code}")
            }
            if (!spec.isAllowedUrl(resp.request.url)) {
                throw IOException("測速資料下載被重新導向至白名單外的主機（${resp.request.url.host}）")
            }
            val contentLength = resp.body.contentLength()
            if (contentLength > maxBytes) {
                throw IOException("測速資料檔案超過大小上限（$contentLength bytes）")
            }
            val bytes = readBoundedBytes(resp.body.byteStream(), maxBytes)
            if (bytes.size < 100) {
                throw IOException("測速資料檔案異常過小（${bytes.size} bytes）")
            }
            return bytes
        }
    }

    private fun readBoundedBytes(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw IOException("遠端回應超過安全大小上限（${maxBytes / (1024 * 1024)} MB）")
                }
                out.write(buf, 0, read)
            }
            return out.toByteArray()
        }
    }

    companion object {
        const val MAX_METADATA_RESPONSE_BYTES: Int = 1 * 1024 * 1024 // 1 MB
        const val MAX_CSV_RESPONSE_BYTES: Int = 10 * 1024 * 1024 // 10 MB
    }
}
