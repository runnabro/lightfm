package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FrequencyReadoutTest {

    @Test
    fun fmReadoutIsOneDecimalWithoutBandSuffix() {
        assertEquals("94.9", frequencyReadout(94.9))
        assertEquals("88.1", frequencyReadout(88.1, RadioBand.FM))
        assertEquals("76.0", frequencyReadout(76.0, RadioBand.FM))
        assertEquals("94.9", tunedFrequencyLabel(DialGrid.US, 34, station(94.9)))
    }

    @Test
    fun amReadoutIsIntegerKhzWithoutBandSuffix() {
        assertEquals("810", frequencyReadout(810.0))
        assertEquals("540", frequencyReadout(540.0, RadioBand.AM))
        assertEquals("1600", tunedFrequencyLabel(DialGrid.US, 0, station(1600.0)))
        assertEquals("1000", amScaleLabel(1000))
    }

    @Test
    fun amMajorLabelsAreRealKhzNotSonyCompressed() {
        assertEquals("810", amScaleLabel(810))
        assertEquals("540", amScaleLabel(540))
        assertEquals("1600", amScaleLabel(1600))
        // Sony analog faces often print x10 kHz (81 for 810 kHz). We don't.
        assertEquals("810", frequencyReadout(810.0, RadioBand.AM))
        assertFalse(amScaleLabel(810) == "81")
        assertFalse(amScaleLabel(1000) == "100")
        assertFalse(amScaleLabel(540) == "54")
    }

    @Test
    fun fmGridChannelLabelsStayOneDecimal() {
        assertEquals("88.1", DialGrid.US.channelLabel(0))
        assertEquals("94.9", DialGrid.US.channelLabel(34))
        assertEquals("87.5", DialGrid.REGION1.channelLabel(0))
    }

    @Test
    fun bandSuffixOnlyWhenTheNumberIsAmbiguous() {
        assertFalse(bandSuffixNeeded(94.9, RadioBand.FM))
        assertFalse(bandSuffixNeeded(810.0, RadioBand.AM))
        assertFalse(bandSuffixNeeded(531.0, RadioBand.AM))
        assertTrue(bandSuffixNeeded(300.0, RadioBand.AM))
        assertEquals("300 AM", frequencyReadout(300.0))
        assertEquals("810", frequencyReadout(810.0))
        assertEquals("94.9", frequencyReadout(94.9))
    }

    @Test
    fun inferBandSplitsKhzFromMhz() {
        assertEquals(RadioBand.FM, inferRadioBand(94.9))
        assertEquals(RadioBand.FM, inferRadioBand(76.0))
        assertEquals(RadioBand.AM, inferRadioBand(810.0))
        assertEquals(RadioBand.AM, inferRadioBand(531.0))
        assertEquals(RadioBand.AM, inferRadioBand(1700.0))
    }

    @Test
    fun emptyChannelFallsBackToFmGridLabel() {
        assertEquals("88.1", tunedFrequencyLabel(DialGrid.US, 0, null))
        assertEquals("94.9", tunedFrequencyLabel(DialGrid.US, 34, null))
    }

    @Test
    fun presetReadoutUsesStationUnitsNotActiveGrid() {
        assertEquals("94.9", tunedFrequencyLabel(DialGrid.US_AM, 27, station(94.9)))
        assertEquals(
            "810",
            tunedFrequencyLabel(
                DialGrid.US,
                34,
                Station("u", "KSFO", "https://x.example/live", frequencyKhz = 810),
            ),
        )
    }

    @Test
    fun presetCaptionMatchesHeaderReadout() {
        assertEquals("810", station(810.0).presetFrequencyLabel())
        assertEquals("94.9", station(94.9).presetFrequencyLabel())
    }

    private fun station(frequency: Double) =
        Station("u", "KSFO", "https://x.example/live", frequency = frequency)
}
