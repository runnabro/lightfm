package com.lightfm.radio

import kotlin.math.max

const val PRESET_PLACE_RADIUS_KM = 5.0

fun padPresetSlots(saved: List<RadioPreset>): List<RadioPreset?> {
    val size = max(PRESET_COUNT, (saved.maxOfOrNull { it.slot } ?: -1) + 1)
    return List(size) { slot -> saved.firstOrNull { it.slot == slot } }
}

fun placesMatch(
    aLat: Double?,
    aLon: Double?,
    aLabel: String,
    bLat: Double?,
    bLon: Double?,
    bLabel: String,
    radiusKm: Double = PRESET_PLACE_RADIUS_KM,
): Boolean {
    if (aLat != null && aLon != null && bLat != null && bLon != null) {
        return haversineKm(aLat, aLon, bLat, bLon) < radiusKm
    }
    return aLabel == bLabel
}

/** If this memory was saved in another city, the query to retune to before playing it. */
fun recallLocation(
    preset: RadioPreset,
    currentLat: Double?,
    currentLon: Double?,
    currentLabel: String,
): StationQuery? {
    val dest = preset.location ?: return null
    if (placesMatch(currentLat, currentLon, currentLabel, dest.lat, dest.lon, dest.label)) return null
    return dest
}

/**
 * Collapse the short-lived per-city banks back into one global list, stamping each slot
 * with the city it was saved in so a tap can retune there.
 */
fun flattenPresetBanks(banks: List<PresetBank>): List<RadioPreset> {
    val out = ArrayList<RadioPreset>()
    for (bank in banks) {
        val query = StationQuery(
            countryCode = bank.countryCode,
            label = bank.label,
            lat = bank.lat,
            lon = bank.lon,
            state = null,
        )
        for (preset in bank.presets.sortedBy { it.slot }) {
            out += RadioPreset(
                location = preset.location ?: query,
                slot = out.size,
                station = preset.station,
            )
        }
    }
    return out
}

/** One city's memory slots, from the brief per-location storage format. */
@kotlinx.serialization.Serializable
data class PresetBank(
    val countryCode: String? = null,
    val label: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val presets: List<RadioPreset> = emptyList(),
)
