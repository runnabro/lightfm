package com.lightfm.radio

import kotlin.math.max

const val PRESET_PLACE_RADIUS_KM = 5.0

fun padPresetSlots(saved: List<RadioPreset>): List<RadioPreset?> {
    val size = max(PRESET_COUNT, (saved.maxOfOrNull { it.slot } ?: -1) + 1)
    return List(size) { slot -> saved.firstOrNull { it.slot == slot } }
}

/** Call signs like KYLD/KQED are not city names (we used to stamp those as the location). */
fun isUsablePlaceLabel(label: String): Boolean {
    val t = label.substringBefore(",").trim()
    if (t.isEmpty()) return false
    // Legacy stamps were ALL CAPS (KYLD). Title-case cities (Warsaw, Kyoto, Waco) must pass.
    if (t.any { it.isLowerCase() }) return true
    val key = t.replace("-FM", "", ignoreCase = true).replace(" ", "")
    val looksLikeCall =
        key.length in 3..7 &&
            (key.startsWith("K") || key.startsWith("W")) &&
            key.all { it.isLetterOrDigit() } &&
            key.any { it.isLetter() }
    return !looksLikeCall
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

/** If this memory belongs to another city, the query to retune to before playing it. */
fun recallLocation(
    preset: RadioPreset,
    currentLat: Double?,
    currentLon: Double?,
    currentLabel: String,
    inferred: StationQuery? = null,
): StationQuery? {
    val dest = preset.location?.takeIf { isUsablePlaceLabel(it.label) } ?: inferred ?: return null
    val samePlace = placesMatch(currentLat, currentLon, currentLabel, dest.lat, dest.lon, dest.label)
    // Same tower coords with a leftover call-sign label still needs a city rename.
    if (samePlace && isUsablePlaceLabel(currentLabel)) return null
    if (!isUsablePlaceLabel(dest.label)) return null
    return dest
}

data class TransmitterFix(
    val countryCode: String,
    val lat: Double,
    val lon: Double,
)

/**
 * Old memories have no city stamp. Recover the market from the bundled license table
 * (US call sign, or GB/IE name) or the station's own coordinates.
 */
fun lookupTransmitter(
    station: Station,
    fcc: List<FccStation>,
    gb: List<OfcomStation>,
    ie: List<OfcomStation>,
): TransmitterFix? {
    val freq = station.frequency
    val call = station.callSign
    if (!call.isNullOrBlank()) {
        FccStations.find(fcc, call, freq)?.let { return TransmitterFix("US", it.lat, it.lon) }
    }
    OfcomStations.find(gb, station.name, freq, station.lat, station.lon)?.let {
        return TransmitterFix("GB", it.lat, it.lon)
    }
    OfcomStations.find(ie, station.name, freq, station.lat, station.lon)?.let {
        return TransmitterFix("IE", it.lat, it.lon)
    }
    val lat = station.lat
    val lon = station.lon
    if (lat == null || lon == null) return null
    val cc = when {
        lon < -30.0 -> "US"
        lat in 51.0..56.5 && lon in -11.0..2.0 -> "GB"
        lat in 51.2..55.5 && lon in -10.8..-5.3 -> "IE"
        else -> "US"
    }
    return TransmitterFix(cc, lat, lon)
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
