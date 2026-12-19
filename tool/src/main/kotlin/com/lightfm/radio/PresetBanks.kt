package com.lightfm.radio

import kotlinx.serialization.Serializable
import kotlin.math.max

/** One city's memory slots. Matched by coordinates (~5 km) or, if those are missing, by label. */
@Serializable
data class PresetBank(
    val countryCode: String? = null,
    val label: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val presets: List<RadioPreset> = emptyList(),
)

const val PRESET_PLACE_RADIUS_KM = 5.0

fun emptyPresetSlots(): List<RadioPreset?> = List(PRESET_COUNT) { null }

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

fun findPresetBank(
    banks: List<PresetBank>,
    lat: Double?,
    lon: Double?,
    label: String,
): PresetBank? = banks.firstOrNull { placesMatch(it.lat, it.lon, it.label, lat, lon, label) }

fun presetsAt(
    banks: List<PresetBank>,
    lat: Double?,
    lon: Double?,
    label: String,
): List<RadioPreset?> {
    val bank = findPresetBank(banks, lat, lon, label) ?: return emptyPresetSlots()
    return padPresetSlots(bank.presets)
}

fun upsertPresetBank(
    banks: List<PresetBank>,
    lat: Double?,
    lon: Double?,
    label: String,
    countryCode: String?,
    slots: List<RadioPreset?>,
): List<PresetBank> {
    val bank = PresetBank(
        countryCode = countryCode,
        label = label,
        lat = lat,
        lon = lon,
        presets = slots.filterNotNull(),
    )
    val idx = banks.indexOfFirst { placesMatch(it.lat, it.lon, it.label, lat, lon, label) }
    if (idx < 0) return banks + bank
    return banks.toMutableList().also { it[idx] = bank }
}

/**
 * First launch of per-location memories: attach the old global slot list to the current city
 * so existing presets stay on that dial instead of following the user worldwide.
 */
fun migrateLegacyPresets(
    banks: List<PresetBank>,
    legacy: List<RadioPreset>,
    lat: Double?,
    lon: Double?,
    label: String,
    countryCode: String?,
): List<PresetBank> {
    if (legacy.isEmpty()) return banks
    if (findPresetBank(banks, lat, lon, label) != null) return banks
    return upsertPresetBank(banks, lat, lon, label, countryCode, padPresetSlots(legacy))
}
