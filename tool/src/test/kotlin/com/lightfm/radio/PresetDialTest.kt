package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Test
    fun sharedOverlayUuidDoesNotJumpAmPresetToFmSister() {
        val am = kjrAm.copy(uuid = "ov_KJR")
        val fm = kjrFm.copy(uuid = "ov_KJR")
        val hiddenAm = sfDial(showAm = false).copy(
            amStationByChannel = mapOf(41 to am),
            stationByChannel = mapOf(26 to fm, 34 to kyld),
        )
        assertNull(presetOnCurrentDial(hiddenAm, am))
        assertFalse(stationsMatchForPreset(fm, am))
        val shown = sfDial().copy(
            amStationByChannel = mapOf(27 to ksfo, 41 to am),
            stationByChannel = mapOf(26 to fm, 34 to kyld),
        )
        assertEquals(PresetDialHit(RadioBand.AM, 41), presetOnCurrentDial(shown, am))
    }

    @Test
    fun sharedStreamUrlDoesNotMatchConflictingCallSigns() {
        val shared = "https://streaming.live365.com/a23236"
        val kbvm = Station(
            callSign = "KBVM",
            frequency = 88.3,
            name = "Mater Dei Radio",
            url = shared,
            uuid = "ov_KBVM",
        )
        val kmme = Station(
            callSign = "KMME",
            frequency = 100.5,
            name = "Mater Dei Radio",
            url = shared,
            uuid = "ov_KMME",
        )
        assertFalse(stationsMatchForPreset(kbvm, kmme))
        val state = sfDial().copy(stationByChannel = mapOf(1 to kbvm, 34 to kyld))
        assertNull(presetOnCurrentDial(state, kmme))
    }

    @Test
    fun presetJumpClearsPendingUserSettleWithoutChangingSnapFollowUp() {
        assertEquals(false, DialCommand.ToPreset(41).pendingUserSettleAfter())
        assertNull(DialCommand.To(41, userGesture = false).pendingUserSettleAfter())
        assertEquals(true, DialCommand.To(41, userGesture = true).pendingUserSettleAfter())
        assertEquals(41, DialCommand.ToPreset(41).targetIndex(0))
    }

    @Test
    fun settleFromAPreviousBandIsIgnored() {
        assertTrue(ignoreDialSettle(RadioBand.AM, 1, RadioBand.FM, 1))
        assertFalse(ignoreDialSettle(RadioBand.AM, 2, RadioBand.AM, 2))
    }

    @Test
    fun settleFromAReplacedMoveIsIgnored() {
        assertTrue(ignoreDialSettle(RadioBand.FM, 2, RadioBand.FM, 1))
        assertEquals(5, DialCommand.ToPreset(41, epoch = 5).dialEpoch)
        assertEquals(1, DialCommand.To(10, epoch = 1, userGesture = true).dialEpoch)
    }

    @Test
    fun swipeAfterCrossBandRecallUsesThePublishedEpoch() {
        val afterRecall = sfDial(activeBand = RadioBand.AM).copy(dialMoveEpoch = 2)
        assertEquals(2, afterRecall.dialMoveEpoch)
        assertFalse(ignoreDialSettle(afterRecall.activeBand, afterRecall.dialMoveEpoch, RadioBand.AM, 2))
        assertTrue(ignoreDialSettle(afterRecall.activeBand, afterRecall.dialMoveEpoch, RadioBand.AM, 1))
    }

    @Test
    fun offMarketRecallStillInvalidatesAnInFlightSettle() {
        val afterRecall = sfDial().copy(activePresetSlot = 3, dialMoveEpoch = 2, dialPreviewing = false)
        assertTrue(ignoreDialSettle(afterRecall.activeBand, afterRecall.dialMoveEpoch, RadioBand.FM, 1))
        assertFalse(ignoreDialSettle(afterRecall.activeBand, afterRecall.dialMoveEpoch, RadioBand.FM, 2))
    }

    @Test
    fun replacementMoveCommitsTheEpochThatTookControl() {
        assertEquals(2, settleEpochWhenMoveTakesControl(fromCommand = true, commandEpoch = 2, publishedEpoch = 2))
        assertEquals(2, settleEpochWhenMoveTakesControl(fromCommand = false, commandEpoch = 1, publishedEpoch = 2))
        assertTrue(ignoreDialSettle(RadioBand.FM, 2, RadioBand.FM, 1))
        assertFalse(ignoreDialSettle(RadioBand.FM, 2, RadioBand.FM, 2))
    }

    @Test
    fun pressDuringSettleDebounceKeepsTheOldEpoch() {
        assertEquals(
            1,
            settleEpochAfterDebounceResume(
                commandEpoch = 1,
                fromCommand = false,
                previousEpoch = 1,
                publishedEpoch = 2,
                scrolling = false,
            ),
        )
        assertFalse(shouldArmUserSettleAfterDebounceResume(fromCommand = false, scrolling = false))
        assertTrue(ignoreDialSettle(RadioBand.FM, 2, RadioBand.FM, 1))
    }

    @Test
    fun swipeDuringSettleDebounceArmsThePublishedEpoch() {
        assertEquals(
            2,
            settleEpochAfterDebounceResume(
                commandEpoch = 1,
                fromCommand = false,
                previousEpoch = 1,
                publishedEpoch = 2,
                scrolling = true,
            ),
        )
        assertTrue(shouldArmUserSettleAfterDebounceResume(fromCommand = false, scrolling = true))
        assertFalse(shouldArmUserSettleAfterDebounceResume(fromCommand = true, scrolling = true))
        assertEquals(
            3,
            settleEpochAfterDebounceResume(
                commandEpoch = 3,
                fromCommand = true,
                previousEpoch = 1,
                publishedEpoch = 2,
                scrolling = true,
            ),
        )
    }

    @Test
    fun staleWheelCommandsAreNotLiveAfterARecall() {
        val wheel = DialCommand.To(10, epoch = 1, userGesture = true)
        val recall = DialCommand.ToPreset(41, epoch = 2)
        assertFalse(dialCommandIsLive(wheel, liveEpoch = 2))
        assertTrue(dialCommandIsLive(recall, liveEpoch = 2))
        assertTrue(dialCommandIsLive(DialCommand.To(10, epoch = 2, userGesture = true), liveEpoch = 2))
    }
}
