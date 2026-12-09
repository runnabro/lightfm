package com.lightfm.radio

/** A licensed UK FM transmitter from the bundled Ofcom TxParams extract. */
data class OfcomStation(val name: String, val frequency: Double, val lat: Double, val lon: Double)

object OfcomStations {

    /** Parse bundled `ofcom_fm.tsv` (station, freq, lat, lon — tab-separated). */
    fun parse(bytes: ByteArray?): List<OfcomStation> {
        if (bytes == null) return emptyList()
        return String(bytes, Charsets.UTF_8).lineSequence().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 4 || p[0].isBlank()) return@mapNotNull null
            val freq = p[1].toDoubleOrNull() ?: return@mapNotNull null
            val lat = p[2].toDoubleOrNull() ?: return@mapNotNull null
            val lon = p[3].toDoubleOrNull() ?: return@mapNotNull null
            OfcomStation(p[0].trim(), freq, lat, lon)
        }.toList()
    }

    /** Nearest Ofcom transmitter per FM channel within [radiusKm] of (lat, lon). */
    fun near(
        all: List<OfcomStation>,
        lat: Double,
        lon: Double,
        radiusKm: Double,
        grid: DialGrid = DialGrid.UK,
    ): Map<Int, OfcomStation> {
        val map = LinkedHashMap<Int, OfcomStation>()
        all.asSequence()
            .mapNotNull { s ->
                grid.channelForFrequency(s.frequency)?.let { ch ->
                    Triple(ch, s, haversineKm(lat, lon, s.lat, s.lon))
                }
            }
            .filter { it.third <= radiusKm }
            .sortedBy { it.third }
            .forEach { (ch, s, _) -> map.putIfAbsent(ch, s) }
        return map
    }
}