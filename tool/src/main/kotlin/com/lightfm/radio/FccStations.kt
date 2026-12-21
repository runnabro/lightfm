package com.lightfm.radio

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** A licensed US FM station from the bundled FCC table (call sign + real frequency + coordinates). */
data class FccStation(val callSign: String, val frequency: Double, val lat: Double, val lon: Double)

object FccStations {

    /** Parse the bundled `fcc_fm.csv` (call,freq,lat,lon per line). */
    fun parse(bytes: ByteArray?): List<FccStation> {
        if (bytes == null) return emptyList()
        val text = String(bytes, Charsets.UTF_8)
        val out = ArrayList<FccStation>(16_384)
        var start = 0
        while (start < text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            parseLine(text, start, end)?.let { out.add(it) }
            start = end + 1
        }
        return out
    }

    private fun parseLine(text: String, start: Int, end: Int): FccStation? {
        val c1 = text.indexOf(',', start, end) ?: return null
        if (c1 == start) return null
        val c2 = text.indexOf(',', c1 + 1, end) ?: return null
        val c3 = text.indexOf(',', c2 + 1, end) ?: return null
        val freq = text.substring(c1 + 1, c2).toDoubleOrNull() ?: return null
        val lat = text.substring(c2 + 1, c3).toDoubleOrNull() ?: return null
        val lon = text.substring(c3 + 1, end).trimEnd('\r').toDoubleOrNull() ?: return null
        return FccStation(text.substring(start, c1), freq, lat, lon)
    }

    /** Nearest FCC station per FM channel within [radiusKm] of (lat,lon). */
    fun near(
        all: List<FccStation>,
        lat: Double,
        lon: Double,
        radiusKm: Double,
        grid: DialGrid = DialGrid.US,
    ): Map<Int, FccStation> {
        val box = GeoBox.around(lat, lon, radiusKm)
        val bestStation = arrayOfNulls<FccStation>(grid.channelCount)
        val bestKm = DoubleArray(grid.channelCount) { Double.POSITIVE_INFINITY }
        for (s in all) {
            if (!box.contains(s.lat, s.lon)) continue
            val ch = grid.channelForFrequency(s.frequency) ?: continue
            val d = haversineKm(lat, lon, s.lat, s.lon)
            if (d > radiusKm || d >= bestKm[ch]) continue
            bestKm[ch] = d
            bestStation[ch] = s
        }
        val map = LinkedHashMap<Int, FccStation>()
        for (ch in bestStation.indices) {
            bestStation[ch]?.let { map[ch] = it }
        }
        return map
    }

    /** Match a saved US memory to its transmitter (call sign, preferring the saved frequency). */
    fun find(all: List<FccStation>, callSign: String, frequency: Double?): FccStation? {
        val want = normalizeCallSign(callSign) ?: return null
        var best: FccStation? = null
        var bestDiff = Double.POSITIVE_INFINITY
        for (s in all) {
            if (normalizeCallSign(s.callSign) != want) continue
            if (frequency == null) return s
            val d = kotlin.math.abs(s.frequency - frequency)
            if (d < bestDiff) {
                bestDiff = d
                best = s
            }
        }
        if (frequency != null && best != null && bestDiff > 0.06) return null
        return best
    }
}

internal fun normalizeCallSign(raw: String): String? {
    val t = raw.trim().uppercase()
    if (t.isEmpty()) return null
    return t.removeSuffix("-FM")
}

internal class GeoBox(
    private val latMax: Double,
    private val latMin: Double,
    private val lonMax: Double,
    private val lonMin: Double,
) {
    fun contains(lat: Double, lon: Double): Boolean =
        lat in latMin..latMax && lon in lonMin..lonMax

    companion object {
        fun around(lat: Double, lon: Double, radiusKm: Double): GeoBox {
            val latDelta = radiusKm / 111.0
            val lonDelta = radiusKm / (111.0 * cos(Math.toRadians(lat)).coerceAtLeast(0.2))
            return GeoBox(
                latMax = lat + latDelta,
                latMin = lat - latDelta,
                lonMax = lon + lonDelta,
                lonMin = lon - lonDelta,
            )
        }
    }
}

fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
    return 2 * 6371.0 * asin(min(1.0, sqrt(a)))
}

internal fun String.indexOf(ch: Char, start: Int, end: Int): Int? {
    var i = start
    while (i < end) {
        if (this[i] == ch) return i
        i++
    }
    return null
}
