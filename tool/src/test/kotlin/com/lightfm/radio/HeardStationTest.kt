package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HeardStationTest {

    private val london = Station(
        uuid = "bbc",
        name = "BBC Radio 1",
        url = "https://example.com/radio1",
        frequency = 97.3,
    )
    private val kyld = Station(
        uuid = "kyld",
        name = "KYLD",
        url = "https://example.com/kyld",
        frequency = 94.9,
        callSign = "KYLD",
    )

    private fun londonDial(activeSlot: Int? = null, display: Int = 1) = HomeUiState(
        activePresetSlot = activeSlot,
        currentChannel = 1,
        displayChannel = display,
        presets = listOf(RadioPreset(0, kyld)),
        stationByChannel = mapOf(1 to london),
    )

    @Test
    fun idlePresetShowsSavedStationNotTheNeedle() {
        assertEquals(kyld, londonDial(activeSlot = 0).heardStation)
    }

    @Test
    fun idleWithoutPresetShowsTheNeedle() {
        assertEquals(london, londonDial().heardStation)
    }

    @Test
    fun scrollingTheDialPreviewsTheTickUnderTheNeedle() {
        assertNull(londonDial(activeSlot = 0, display = 0).heardStation)
    }
}
