package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresetBanksTest {

    private val kqed = Station("kqed", "KQED", "https://example/kqed", frequency = 88.5, callSign = "KQED")
    private val bbc = Station("bbc", "BBC Radio 1", "https://example/bbc", frequency = 98.5)
    private val sf = StationQuery("US", "California", "San Francisco", SF_LAT, SF_LON)
    private val london = StationQuery("GB", "England", "London", LDN_LAT, LDN_LON)

    @Test
    fun sanFranciscoAndLondonAreDifferentPlaces() {
        assertTrue(!placesMatch(SF_LAT, SF_LON, "San Francisco", LDN_LAT, LDN_LON, "London"))
    }

    @Test
    fun nearbyCoordinatesShareAPlace() {
        assertTrue(placesMatch(SF_LAT, SF_LON, "San Francisco", SF_LAT + 0.01, SF_LON + 0.01, "Mission"))
    }

    @Test
    fun tappingAnSfPresetFromLondonReturnsTheSfQuery() {
        val preset = RadioPreset(0, kqed, sf)
        assertEquals(sf, recallLocation(preset, LDN_LAT, LDN_LON, "London"))
        assertNull(recallLocation(preset, SF_LAT, SF_LON, "San Francisco"))
    }

    @Test
    fun legacyPresetsWithoutALocationStayOnTheCurrentDialUntilInferred() {
        val preset = RadioPreset(0, kqed, location = null)
        assertNull(recallLocation(preset, LDN_LAT, LDN_LON, "London"))
        val inferred = StationQuery("US", null, "San Francisco", SF_LAT, SF_LON)
        assertEquals(inferred, recallLocation(preset, LDN_LAT, LDN_LON, "London", inferred))
        assertNull(recallLocation(preset, SF_LAT, SF_LON, "San Francisco", inferred))
    }

    @Test
    fun leftoverCallSignLabelAtTheSameTowerStillGetsACity() {
        val preset = RadioPreset(0, kqed, location = StationQuery("US", null, "KYLD", SF_LAT, SF_LON))
        val city = StationQuery("US", "California", "San Francisco, CA", SF_LAT, SF_LON)
        assertEquals(city, recallLocation(preset, SF_LAT, SF_LON, "KYLD", city))
    }

    @Test
    fun kyldTransmitterMapsToSanFrancisco() {
        val q = nearestMetro(37.6894, -122.4372)
        assertEquals("San Francisco, CA", q?.label)
    }

    @Test
    fun callSignsAreNotUsablePlaceLabels() {
        assertTrue(!isUsablePlaceLabel("KYLD"))
        assertTrue(!isUsablePlaceLabel("KQED"))
        assertTrue(isUsablePlaceLabel("San Francisco"))
        assertTrue(isUsablePlaceLabel("London, England, United Kingdom"))
        assertTrue(isUsablePlaceLabel("Warsaw, Poland"))
        assertTrue(isUsablePlaceLabel("Kyoto, Japan"))
        assertTrue(isUsablePlaceLabel("Waco, TX"))
    }

    @Test
    fun nominatimFallsBackToCountyWhenCityIsMissing() {
        val addr = NominatimAddress(county = "San Mateo County", state = "California", countryCode = "us")
        assertEquals("San Mateo County", nominatimPlaceName(addr, null))
    }

    @Test
    fun kqedCallSignLooksUpTheSanFranciscoTransmitter() {
        val fcc = listOf(FccStation("KQED", 88.5, SF_LAT, SF_LON))
        val fix = lookupTransmitter(kqed, fcc, emptyList(), emptyList())
        assertEquals(SF_LAT, fix?.lat)
        assertEquals(SF_LON, fix?.lon)
        assertEquals("US", fix?.countryCode)
    }

    @Test
    fun ofcomRejectsAmbiguousTransmittersUnlessCoordsHint() {
        val london = OfcomStation("BBC Radio 1", 98.5, LDN_LAT, LDN_LON)
        val manchester = OfcomStation("BBC Radio 1", 98.5, 53.4808, -2.2426)
        val all = listOf(london, manchester)
        assertNull(OfcomStations.find(all, "BBC Radio 1", 98.5))
        assertEquals(london, OfcomStations.find(all, "BBC Radio 1", 98.5, LDN_LAT, LDN_LON))
    }

    @Test
    fun flattenKeepsPresetsFromEveryCityOnOneList() {
        val banks = listOf(
            PresetBank("US", "San Francisco", SF_LAT, SF_LON, listOf(RadioPreset(0, kqed))),
            PresetBank("GB", "London", LDN_LAT, LDN_LON, listOf(RadioPreset(0, bbc))),
        )
        val flat = flattenPresetBanks(banks)
        assertEquals(2, flat.size)
        assertEquals("KQED", flat[0].station.callSign)
        assertEquals("San Francisco", flat[0].location?.label)
        assertEquals("BBC Radio 1", flat[1].station.name)
        assertEquals("London", flat[1].location?.label)
    }

    @Test
    fun oldPresetJsonStillDecodes() {
        val json = """[{"slot":0,"station":{"uuid":"kqed","name":"KQED","url":"https://example/kqed"}}]"""
        val decoded = LightFmJson.decodeFromString<List<RadioPreset>>(json)
        assertEquals("KQED", decoded.single().station.name)
        assertNull(decoded.single().location)
    }

    companion object {
        private const val SF_LAT = 37.7749
        private const val SF_LON = -122.4194
        private const val LDN_LAT = 51.5074
        private const val LDN_LON = -0.1278
    }
}
