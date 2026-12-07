package com.motonav.app.core.data.speedcam

import com.motonav.app.core.model.CameraDatasetDiff
import com.motonav.app.core.model.CameraSource
import com.motonav.app.core.model.DirectionMode
import com.motonav.app.core.model.SpeedCamera
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * v1.6.0 多來源合併、穩定 ID 與差異統計（純函式，規格 §2.4、§2.5、§2.8）。
 *
 * - 身分鍵 = (round(lat,5), round(lng,5), directionMode, primaryBearing, secondaryBearing)，不含速限
 * - 穩定 ID = SHA-256(source.key + "|" + 身分鍵) 前 8 bytes → Long，`and Long.MAX_VALUE`；0 改為 1
 * - 合併：依來源優先序，主來源（7320）全收；次來源每筆若在 50 m 內有「速限相同、方向相容」的已收錄點即視為重複
 */
object CameraMerger {

    const val DUPLICATE_RADIUS_M: Double = 50.0
    const val DIRECTION_COMPATIBLE_MAX_DEG: Float = 45f
    const val SAMPLE_ADDED_LIMIT: Int = 5

    private const val EARTH_RADIUS_M = 6_371_000.0

    data class IdentityKey(
        val latE5: Long,
        val lngE5: Long,
        val directionMode: DirectionMode,
        val primaryBearing: Float?,
        val secondaryBearing: Float?,
    ) {
        /** 用於雜湊的固定字串表示（不依賴 data class 的 toString） */
        fun canonical(): String =
            "$latE5,$lngE5,${directionMode.name},${primaryBearing ?: "-"},${secondaryBearing ?: "-"}"
    }

    data class StableIdResult(val cameras: List<SpeedCamera>, val deduplicatedRows: Int)

    data class MergeResult(
        val cameras: List<SpeedCamera>,
        /** 被判定與高優先來源重複而丟棄的筆數（依來源） */
        val droppedAsDuplicate: Map<CameraSource, Int>,
    )

    fun identityKey(camera: SpeedCamera): IdentityKey = IdentityKey(
        latE5 = (camera.lat * 1e5).roundToLong(),
        lngE5 = (camera.lng * 1e5).roundToLong(),
        directionMode = camera.directionMode,
        primaryBearing = camera.primaryBearing,
        secondaryBearing = camera.secondaryBearing,
    )

    fun stableId(source: CameraSource, key: IdentityKey): Long {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("${source.key}|${key.canonical()}".toByteArray(Charsets.UTF_8))
        val id = ByteBuffer.wrap(digest, 0, 8).long and Long.MAX_VALUE
        return if (id == 0L) 1L else id
    }

    fun stableId(camera: SpeedCamera): Long = stableId(camera.source, identityKey(camera))

    /**
     * 把同一來源的解析結果換成穩定 ID（並設定 source）。
     * 身分鍵相同、速限不同時保留速限較低者（提醒偏保守），其餘計入 [StableIdResult.deduplicatedRows]。
     * 保留原本出現順序。
     */
    fun assignStableIds(source: CameraSource, cameras: List<SpeedCamera>): StableIdResult {
        val byKey = LinkedHashMap<IdentityKey, SpeedCamera>(cameras.size * 2)
        var dedup = 0
        for (camera in cameras) {
            val key = identityKey(camera)
            val existing = byKey[key]
            if (existing == null) {
                byKey[key] = camera.copy(id = stableId(source, key), source = source)
            } else {
                dedup++
                if (camera.speedLimitKmh < existing.speedLimitKmh) {
                    byKey[key] = camera.copy(id = existing.id, source = source)
                }
            }
        }
        return StableIdResult(byKey.values.toList(), dedup)
    }

    /** 依來源優先序合併去重；輸入的相機應已套用 [assignStableIds]。 */
    fun merge(bySource: Map<CameraSource, List<SpeedCamera>>): MergeResult {
        val kept = ArrayList<SpeedCamera>(bySource.values.sumOf { it.size })
        val index = HashMap<GridSpec.GridCell, MutableList<SpeedCamera>>()
        val dropped = LinkedHashMap<CameraSource, Int>()

        val ordered = bySource.entries.sortedBy { it.key.priority }
        ordered.forEachIndexed { order, (source, cameras) ->
            val isPrimary = order == 0
            var droppedCount = 0
            for (camera in cameras) {
                val tagged = if (camera.source == source) camera else camera.copy(source = source)
                if (!isPrimary && hasEquivalent(tagged, index)) {
                    droppedCount++
                    continue
                }
                kept.add(tagged)
                index.getOrPut(GridSpec.cellOf(tagged.lat, tagged.lng)) { ArrayList() }.add(tagged)
            }
            dropped[source] = droppedCount
        }
        return MergeResult(kept, dropped)
    }

    /** 以穩定 ID 比對新舊集合（規格 §2.8）；totalCount 為寫入後總筆數＝[new] 的筆數 */
    fun diff(old: List<SpeedCamera>, new: List<SpeedCamera>): CameraDatasetDiff {
        val oldById = old.associateBy { it.id }
        val newById = new.associateBy { it.id }
        val added = new.filter { it.id !in oldById }
        val removed = old.count { it.id !in newById }
        val modified = new.count { camera ->
            val prev = oldById[camera.id] ?: return@count false
            prev.speedLimitKmh != camera.speedLimitKmh ||
                prev.isSectionSpeed != camera.isSectionSpeed ||
                prev.isRedLightCombo != camera.isRedLightCombo ||
                prev.address != camera.address ||
                prev.rawDirection != camera.rawDirection
        }
        val samples = added
            .sortedWith(compareBy<SpeedCamera>({ it.source.priority }, { it.address }, { it.id }))
            .take(SAMPLE_ADDED_LIMIT)
            .map { it.displayLocation }
        return CameraDatasetDiff(
            addedCount = added.size,
            removedCount = removed,
            modifiedCount = modified,
            totalCount = new.size,
            sampleAddedAddresses = samples,
        )
    }

    private fun hasEquivalent(camera: SpeedCamera, index: Map<GridSpec.GridCell, List<SpeedCamera>>): Boolean {
        val cell = GridSpec.cellOf(camera.lat, camera.lng)
        for (dLat in -1..1) {
            for (dLng in -1..1) {
                val bucket = index[GridSpec.GridCell(cell.gridLat + dLat, cell.gridLng + dLng)] ?: continue
                for (other in bucket) {
                    if (other.speedLimitKmh == camera.speedLimitKmh &&
                        isDirectionCompatible(other, camera) &&
                        distanceMeters(other.lat, other.lng, camera.lat, camera.lng) <= DUPLICATE_RADIUS_M
                    ) {
                        return true
                    }
                }
            }
        }
        return false
    }

    /** 任一方為 ALL，或任一組 bearing 差 ≤ 45° 即視為方向相容 */
    internal fun isDirectionCompatible(a: SpeedCamera, b: SpeedCamera): Boolean {
        if (a.directionMode == DirectionMode.ALL || b.directionMode == DirectionMode.ALL) return true
        val aBearings = listOfNotNull(a.primaryBearing, a.secondaryBearing)
        val bBearings = listOfNotNull(b.primaryBearing, b.secondaryBearing)
        if (aBearings.isEmpty() || bBearings.isEmpty()) return true
        return aBearings.any { x -> bBearings.any { y -> angleDiff(x, y) <= DIRECTION_COMPATIBLE_MAX_DEG } }
    }

    private fun angleDiff(a: Float, b: Float): Float {
        val d = abs(a - b) % 360f
        return min(d, 360f - d)
    }

    internal fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(min(1.0, h)))
    }
}
