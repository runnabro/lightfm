package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PresetDialTest {

    private val kyld = Station(
        callSign = "KYLD",
        frequency = 94.9,
        name = "Wild 94.9",
        url = "https://example.com/kyld",
        uuid = "kyld",
    )
    private val london = Station(
        frequency = 97.3,
        name = "BBC Radio 1",
        url = "https://example.com/radio1",
        uuid = "bbc",
    )
    private val wildFreqOnly = Station(
        frequency = 94.9,
        name = "Capital",
        url = "https://example.com/capital",
        uuid = "capital",
    )
    private val ksfo = Station(
        callSign = "KSFO",
        frequencyKhz = 810,
        name = "KSFO",
        url = "https://example.com/ksfo",
        uuid = "ksfo",
    )
    private val kjrAm = Station(
        callSign = "KJR-AM",
        frequencyKhz = 950,
        name = "SportsRadio 950",
        url = "https://example.com/kjr-am",
        uuid = "kjr-am",
    )
    private val kjrFm = Station(
        callSign = "KJR",
        frequency = 93.3,
        name = "93.3 KJR",
        url = "https://example.com/kjr-fm",
        uuid = "kjr-fm",
    )

    private fun sfDial(
        activeBand: RadioBand = RadioBand.FM,
        showAm: Boolean = true,
    ) = HomeUiState(
        activeBand = activeBand,
        amStationByChannel = mapOf(27 to ksfo, 41 to kjrAm),
        currentChannel = 0,
        displayChannel = 0,
        showAm = showAm,
        stationByChannel = mapOf(26 to kjrFm, 34 to kyld),
    )

    @Test
    fun localFmPresetJumpsToItsTick() {
        val hit = presetOnCurrentDial(sfDial(), kyld)
        assertEquals(PresetDialHit(RadioBand.FM, 34), hit)
    }

    @Test
    fun offMarketPresetDoesNotMoveTheScale() {
        assertNull(presetOnCurrentDial(sfDial(), london))
    }

    @Test
    fun sameFrequencyInThisMarketIsNotAMatch() {
        assertNull(presetOnCurrentDial(sfDial(), wildFreqOnly))
    }

    @Test
    fun uuidMatchStillFindsTheTickIfTheNameDrifted() {
        val saved = kyld.copy(name = "KYLD-FM")
        assertEquals(PresetDialHit(RadioBand.FM, 34), presetOnCurrentDial(sfDial(), saved))
    }

    @Test
    fun urlMatchFindsTheTickIfTheUuidChanged() {
        val saved = kyld.copy(uuid = "other")
        assertEquals(PresetDialHit(RadioBand.FM, 34), presetOnCurrentDial(sfDial(), saved))
    }

    @Test
    fun amPresetJumpsWhenTheAmScaleIsShown() {
        val hit = presetOnCurrentDial(sfDial(activeBand = RadioBand.FM), ksfo)
        assertEquals(PresetDialHit(RadioBand.AM, 27), hit)
    }

    @Test
    fun amPresetDoesNotJumpWhenTheAmScaleIsHidden() {
        assertNull(presetOnCurrentDial(sfDial(showAm = false), ksfo))
    }

    @Test
    fun amAndFmSistersWithTheSameCallStayOnTheirBand() {
        val state = sfDial()
        assertEquals(PresetDialHit(RadioBand.AM, 41), presetOnCurrentDial(state, kjrAm))
        assertEquals(PresetDialHit(RadioBand.FM, 26), presetOnCurrentDial(state, kjrFm))
    }

    @Test
    fun callSignMatchIgnoresAmSuffix() {
        val saved = kjrAm.copy(callSign = "KJR", uuid = "saved-kjr", url = "https://example.com/other")
        assertEquals(PresetDialHit(RadioBand.AM, 41), presetOnCurrentDial(sfDial(), saved))
    }
}
