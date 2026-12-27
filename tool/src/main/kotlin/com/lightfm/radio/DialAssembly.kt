package com.lightfm.radio

/**
 * Shared international-dial helpers: overlay pins on Radio Browser rows, then pack leftover
 * streamable stations onto empty channels. Used whether or not a transmitter table is present.
 *
 * Do not call [fillEmptySlots] on a US AM licensed dial — empty AM ticks stay empty (static).
 * Packing leftovers onto real kHz recreates the wrong-station-on-a-real-channel failure.
 */
internal object DialAssembly {

    fun applyPins(stations: List<Station>, pins: Map<String, StreamOverride>): List<Station> {
        if (pins.isEmpty() || stations.isEmpty()) return stations
        return stations.map { s ->
            val pin = pins[StreamOverrides.matchKey(s.name)] ?: return@map s
            s.copy(
                name = pin.name.ifBlank { s.name },
                url = pin.url,
            )
        }
    }

    fun fillEmptySlots(
        dial: MutableMap<Int, Station>,
        rb: List<Station>,
        grid: DialGrid,
        lat: Double?,
        lon: Double?,
    ) {
        val usedUuids = HashSet<String>()
        val usedUrls = HashSet<String>()
        for (s in dial.values) {
            usedUuids.add(s.uuid)
            if (s.url.startsWith("https://")) usedUrls.add(s.url)
        }
        val ranked = rb.asSequence()
            .filter { it.hasStream }
            .sortedBy { s ->
                if (lat != null && lon != null && s.lat != null && s.lon != null) {
                    haversineKm(lat, lon, s.lat, s.lon)
                } else Double.MAX_VALUE
            }
            .toList()
        var i = 0
        for (ch in 0..grid.lastChannel) {
            if (ch in dial) continue
            while (i < ranked.size) {
                val s = ranked[i++]
                if (s.uuid in usedUuids) continue
                if (s.url in usedUrls) continue
                if (s.frequency?.let(grid::channelForFrequency) != null) continue
                dial[ch] = s.copy(frequency = grid.channelFrequency(ch))
                usedUuids.add(s.uuid)
                usedUrls.add(s.url)
                break
            }
        }
    }
}
