package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HeardStationTest {

    private val london = Station(
        frequency = 97.3,
        name = "BBC Radio 1",
        url = "https://example.com/radio1",
        uuid = "bbc",
    )
    private val kyld = Station(
        callSign = "KYLD",
        frequency = 94.9,
        name = "KYLD",
        url = "https://example.com/kyld",
        uuid = "kyld",
    )

    private fun londonDial(
        activeSlot: Int? = null,
        dialPreviewing: Boolean = false,
        display: Int = 1,
        playback: Station? = null,
        presets: List<RadioPreset?> = listOf(RadioPreset(0, kyld)),
    ) = HomeUiState(
        activePresetSlot = activeSlot,
        currentChannel = 1,
        dialPreviewing = dialPreviewing,
        displayChannel = display,
        playbackStation = playback,
        presets = presets,
        stationByChannel = mapOf(1 to london),
    )

    @Test
    fun idlePlaybackShowsSavedStationNotTheNeedle() {
        assertEquals(kyld, londonDial(activeSlot = 0, playback = kyld).heardStation)
    }

    @Test
    fun idleWithoutPlaybackShowsTheNeedle() {
        assertEquals(london, londonDial().heardStation)
    }

    @Test
    fun scrollingTheDialPreviewsTheTickUnderTheNeedle() {
        assertNull(londonDial(activeSlot = 0, dialPreviewing = true, display = 0, playback = kyld).heardStation)
    }

    @Test
    fun crossingTheOriginalTickStillPreviewsTheLocalStation() {
        assertEquals(
            london,
            londonDial(activeSlot = 0, dialPreviewing = true, display = 1, playback = kyld).heardStation,
        )
    }

    @Test
    fun amPreviewUsesTheAmGridNotFmSlots() {
        val ksfo = Station(uuid = "ksfo", name = "KSFO", url = "https://example.com/ksfo", frequency = 810.0)
        val state = HomeUiState(
            activeBand = RadioBand.AM,
            amStationByChannel = mapOf(27 to ksfo),
            currentChannel = 27,
            dialPreviewing = true,
            displayChannel = 27,
            playbackStation = kyld,
            stationByChannel = mapOf(1 to london),
        )
        assertEquals(ksfo, state.heardStation)
        assertEquals("810", tunedFrequencyLabel(state.activeGrid, state.displayChannel, state.heardStation))
    }

    @Test
    fun overwritingTheActiveSlotDoesNotChangeHeardStation() {
        val overwritten = londonDial(
            activeSlot = 0,
            playback = kyld,
            presets = listOf(RadioPreset(0, london)),
        )
        assertEquals(kyld, overwritten.heardStation)
        assertEquals(kyld, overwritten.playbackStation)
    }
}
