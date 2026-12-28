package com.lightfm.radio

import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DualScaleDialTest {

    @Test
    fun defaultBandIsFmWithIndependentParkedChannels() {
        val state = HomeUiState(
            parkedAmChannel = 27,
            parkedFmChannel = 34,
            currentChannel = 34,
            displayChannel = 34,
        )
        assertEquals(RadioBand.FM, state.activeBand)
        assertFalse(state.showAm)
        assertEquals(DialGrid.US, state.activeGrid)
        assertEquals(34, state.parkedChannel(RadioBand.FM))
        assertEquals(27, state.parkedChannel(RadioBand.AM))
        assertEquals("810", state.gridFor(RadioBand.AM).channelLabel(27))
        assertEquals("94.9", state.gridFor(RadioBand.FM).channelLabel(34))
    }

    @Test
    fun amBandReadsAmStationsAndGrid() {
        val ksfo = Station(uuid = "ksfo", name = "KSFO", url = "https://example.com/ksfo", frequency = 810.0)
        val kyld = Station(uuid = "kyld", name = "KYLD", url = "https://example.com/kyld", frequency = 94.9)
        val state = HomeUiState(
            activeBand = RadioBand.AM,
            amStationByChannel = mapOf(27 to ksfo),
            currentChannel = 27,
            displayChannel = 27,
            parkedAmChannel = 27,
            parkedFmChannel = 34,
            stationByChannel = mapOf(34 to kyld),
        )
        assertEquals(DialGrid.US_AM, state.activeGrid)
        assertEquals(ksfo, state.current)
        assertEquals(ksfo, state.heardStation)
        assertEquals(kyld, state.stationsFor(RadioBand.FM)[34])
    }

    @Test
    fun cachedDialWithoutBandFieldsDefaultsToFm() {
        val json = """{"label":"SF","currentChannel":34,"slots":[]}"""
        val dial = LightFmJson.decodeFromString<CachedDial>(json)
        assertEquals(RadioBand.FM, dial.activeBand)
        assertEquals(0, dial.amChannel)
        assertEquals(34, dial.currentChannel)
        assertTrue(dial.amSlots.isEmpty())
    }

    @Test
    fun cachedDialRoundTripKeepsBandAndBothChannels() {
        val dial = CachedDial(
            activeBand = RadioBand.AM,
            amChannel = 27,
            currentChannel = 34,
            label = "SF",
        )
        val back = LightFmJson.decodeFromString<CachedDial>(LightFmJson.encodeToString(dial))
        assertEquals(RadioBand.AM, back.activeBand)
        assertEquals(27, back.amChannel)
        assertEquals(34, back.currentChannel)
        assertTrue(back.currentChannel != back.amChannel)
    }

    @Test
    fun cachedDialRoundTripKeepsAmSlots() {
        val ksfo = Station(
            uuid = "ksfo",
            name = "KSFO",
            url = "https://example.com/ksfo",
            frequency = 810.0,
            frequencyKhz = 810,
        )
        val kyld = Station(uuid = "kyld", name = "KYLD", url = "https://example.com/kyld", frequency = 94.9)
        val dial = CachedDial(
            activeBand = RadioBand.AM,
            amChannel = 27,
            amSlots = listOf(DialSlot(27, ksfo)),
            currentChannel = 34,
            label = "SF",
            slots = listOf(DialSlot(34, kyld)),
        )
        val back = LightFmJson.decodeFromString<CachedDial>(LightFmJson.encodeToString(dial))
        assertEquals(ksfo, back.toAmChannelMap()[27])
        assertEquals(kyld, back.toChannelMap()[34])
        assertTrue(back.slotsMatchGrid(DialGrid.US))
        assertTrue(back.amSlotsMatchGrid(DialGrid.US_AM))
        assertTrue(back.amSlotsMatchGrid(AmGrid.forCountry("US").toDialGrid()))
        assertTrue(!back.amSlotsMatchGrid(AmGrid.forCountry("GB").toDialGrid()))
    }
}
