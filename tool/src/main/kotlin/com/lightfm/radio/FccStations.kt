package com.lightfm.radio

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A licensed US station from a bundled FCC table (call sign + frequency + coordinates).
 * [frequency] is MHz for FM rows and kHz for AM rows.
 */
data class FccStation(val callSign: String, val frequency: Double, val lat: Double, val lon: Double)

/**
 * US AM channel list for the FCC AM catalog: 540–1700 kHz in 10 kHz steps.
 * Catalog indices only — not a DialGrid and not wired into the FM dial.
 */
object AmChannels {
    const val CHANNEL_COUNT = 117
    const val MAX_KHZ = 1700
    const val MIN_KHZ = 540
    const val STEP_KHZ = 10

    fun channelForKhz(khz: Double): Int? {
        val c = Math.round((khz - MIN_KHZ) / STEP_KHZ).toInt()
        return if (c in 0 until CHANNEL_COUNT) c else null
    }

    fun khzForChannel(channel: Int): Int = MIN_KHZ + channel * STEP_KHZ
}

object FccStations {

    /** Parse bundled `fcc_fm.csv` / `fcc_am.csv` (call,freq,lat,lon per line). */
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
    ): Map<Int, FccStation> = near(all, lat, lon, radiusKm, grid.channelCount, grid::channelForFrequency)

    /** Nearest FCC AM licensee per kHz channel within [radiusKm] of (lat,lon). */
    fun nearAm(
        all: List<FccStation>,
        lat: Double,
        lon: Double,
        radiusKm: Double,
    ): Map<Int, FccStation> = near(all, lat, lon, radiusKm, AmChannels.CHANNEL_COUNT, AmChannels::channelForKhz)

    private fun near(
        all: List<FccStation>,
        lat: Double,
        lon: Double,
        radiusKm: Double,
        channelCount: Int,
        channelForFrequency: (Double) -> Int?,
    ): Map<Int, FccStation> {
        val box = GeoBox.around(lat, lon, radiusKm)
        val bestStation = arrayOfNulls<FccStation>(channelCount)
        val bestKm = DoubleArray(channelCount) { Double.POSITIVE_INFINITY }
        for (s in all) {
            if (!box.contains(s.lat, s.lon)) continue
            val ch = channelForFrequency(s.frequency) ?: continue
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
