package com.lightfm.radio

/** A licensed FM transmitter from a bundled name/freq/lat/lon table (Ofcom or Ireland). */
data class OfcomStation(val name: String, val frequency: Double, val lat: Double, val lon: Double)

object OfcomStations {

    /** Parse bundled `ofcom_fm.txt` / `ie_fm.txt` (station, freq, lat, lon — tab-separated). */
    fun parse(bytes: ByteArray?): List<OfcomStation> {
        if (bytes == null) return emptyList()
        val text = String(bytes, Charsets.UTF_8)
        val out = ArrayList<OfcomStation>(2_560)
        var start = 0
        while (start < text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            parseLine(text, start, end)?.let { out.add(it) }
            start = end + 1
        }
        return out
    }

    private fun parseLine(text: String, start: Int, end: Int): OfcomStation? {
        val c1 = text.indexOf('\t', start, end) ?: return null
        if (c1 == start) return null
        val c2 = text.indexOf('\t', c1 + 1, end) ?: return null
        val c3 = text.indexOf('\t', c2 + 1, end) ?: return null
        val freq = text.substring(c1 + 1, c2).toDoubleOrNull() ?: return null
        val lat = text.substring(c2 + 1, c3).toDoubleOrNull() ?: return null
        val lon = text.substring(c3 + 1, end).trimEnd('\r').toDoubleOrNull() ?: return null
        return OfcomStation(text.substring(start, c1).trim(), freq, lat, lon)
    }

    /** Nearest Ofcom transmitter per FM channel within [radiusKm] of (lat, lon). */
    fun near(
        all: List<OfcomStation>,
        lat: Double,
        lon: Double,
        radiusKm: Double,
        grid: DialGrid = DialGrid.REGION1,
    ): Map<Int, OfcomStation> {
        val box = GeoBox.around(lat, lon, radiusKm)
        val bestStation = arrayOfNulls<OfcomStation>(grid.channelCount)
        val bestKm = DoubleArray(grid.channelCount) { Double.POSITIVE_INFINITY }
        for (s in all) {
            if (!box.contains(s.lat, s.lon)) continue
            val ch = grid.channelForFrequency(s.frequency) ?: continue
            val d = haversineKm(lat, lon, s.lat, s.lon)
            if (d > radiusKm || d >= bestKm[ch]) continue
            bestKm[ch] = d
            bestStation[ch] = s
        }
        val map = LinkedHashMap<Int, OfcomStation>()
        for (ch in bestStation.indices) {
            bestStation[ch]?.let { map[ch] = it }
        }
        return map
    }

    /** Match a saved GB/IE memory to its transmitter (name + frequency when we have it). */
    fun find(
        all: List<OfcomStation>,
        name: String,
        frequency: Double?,
        hintLat: Double? = null,
        hintLon: Double? = null,
    ): OfcomStation? {
        val want = StreamOverrides.matchKey(name)
        if (want.isEmpty()) return null
        val matches = ArrayList<OfcomStation>()
        for (s in all) {
            if (StreamOverrides.matchKey(s.name) != want) continue
            if (frequency != null && kotlin.math.abs(s.frequency - frequency) > 0.06) continue
            matches += s
        }
        if (matches.isEmpty()) return null
        if (hintLat != null && hintLon != null) {
            return matches.minBy { haversineKm(hintLat, hintLon, it.lat, it.lon) }
        }
        val first = matches[0]
        if (matches.any { haversineKm(first.lat, first.lon, it.lat, it.lon) >= PRESET_PLACE_RADIUS_KM }) {
            return null
        }
        return first
    }
}
