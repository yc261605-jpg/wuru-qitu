package com.motonav.app.core.model

/**
 * 純 Kotlin Google Encoded Polyline 解碼器，供 :app 雙變體路線預覽與 :engine:fallback 共用。
 * 格式規格見 https://developers.google.com/maps/documentation/utilities/polylinealgorithm
 */
object PolylineDecoder {
    fun decode(encoded: String): List<GeoPoint> {
        if (encoded.isBlank()) return emptyList()
        val poly = ArrayList<GeoPoint>()
        var index = 0
        val len = encoded.length
        var lat = 0
        var lng = 0
        while (index < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            val dLat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lat += dLat

            shift = 0
            result = 0
            do {
                if (index >= len) break
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            val dLng = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lng += dLng

            poly.add(GeoPoint(lat / 1E5, lng / 1E5))
        }
        return poly
    }
}
