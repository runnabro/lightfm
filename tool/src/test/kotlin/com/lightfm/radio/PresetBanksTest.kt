package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresetBanksTest {

    private val kqed = RadioPreset(
        0,
        Station("kqed", "KQED", "https://example/kqed", frequency = 88.5, callSign = "KQED"),
    )
    private val bbc = RadioPreset(
        0,
        Station("bbc", "BBC Radio 1", "https://example/bbc", frequency = 98.5),
    )

    @Test
    fun sanFranciscoAndLondonAreDifferentPlaces() {
        assertTrue(!placesMatch(SF_LAT, SF_LON, "San Francisco", LDN_LAT, LDN_LON, "London"))
    }

    @Test
    fun nearbyCoordinatesShareABank() {
        assertTrue(placesMatch(SF_LAT, SF_LON, "San Francisco", SF_LAT + 0.01, SF_LON + 0.01, "Mission"))
    }

    @Test
    fun missingCoordinatesFallBackToLabel() {
        assertTrue(placesMatch(null, null, "London", null, null, "London"))
        assertTrue(!placesMatch(null, null, "London", null, null, "San Francisco"))
    }

    @Test
    fun presetsSavedInSfAreEmptyInLondon() {
        val banks = upsertPresetBank(emptyList(), SF_LAT, SF_LON, "San Francisco", "US", padPresetSlots(listOf(kqed)))
        val london = presetsAt(banks, LDN_LAT, LDN_LON, "London")
        assertTrue(london.all { it == null })
        assertEquals(PRESET_COUNT, london.size)
        assertEquals("KQED", presetsAt(banks, SF_LAT, SF_LON, "San Francisco")[0]?.station?.callSign)
    }

    @Test
    fun recallingLondonDoesNotSurfaceTheSfStation() {
        var banks = upsertPresetBank(emptyList(), SF_LAT, SF_LON, "San Francisco", "US", padPresetSlots(listOf(kqed)))
        banks = upsertPresetBank(banks, LDN_LAT, LDN_LON, "London", "GB", padPresetSlots(listOf(bbc)))
        assertEquals("BBC Radio 1", presetsAt(banks, LDN_LAT, LDN_LON, "London")[0]?.station?.name)
        assertNotEquals("KQED", presetsAt(banks, LDN_LAT, LDN_LON, "London")[0]?.station?.callSign)
    }

    @Test
    fun upsertReplacesTheMatchingCityInsteadOfAppending() {
        val first = upsertPresetBank(emptyList(), SF_LAT, SF_LON, "San Francisco", "US", padPresetSlots(listOf(kqed)))
        val wild = RadioPreset(1, Station("wild", "Wild 94.9", "https://example/wild", frequency = 94.9))
        val second = upsertPresetBank(first, SF_LAT + 0.002, SF_LON, "SF", "US", padPresetSlots(listOf(kqed, wild)))
        assertEquals(1, second.size)
        assertEquals(2, second[0].presets.size)
        assertEquals("SF", second[0].label)
    }

    @Test
    fun legacyGlobalPresetsAttachToTheCurrentCityOnly() {
        val migrated = migrateLegacyPresets(
            emptyList(),
            listOf(kqed),
            SF_LAT,
            SF_LON,
            "San Francisco",
            "US",
        )
        assertEquals("KQED", presetsAt(migrated, SF_LAT, SF_LON, "San Francisco")[0]?.station?.callSign)
        assertNull(presetsAt(migrated, LDN_LAT, LDN_LON, "London")[0])
    }

    @Test
    fun padGrowsToAtLeastSixSlots() {
        val padded = padPresetSlots(listOf(kqed))
        assertEquals(PRESET_COUNT, padded.size)
        assertEquals(kqed, padded[0])
        assertTrue(padded.drop(1).all { it == null })
    }

    companion object {
        private const val SF_LAT = 37.7749
        private const val SF_LON = -122.4194
        private const val LDN_LAT = 51.5074
        private const val LDN_LON = -0.1278
    }
}
