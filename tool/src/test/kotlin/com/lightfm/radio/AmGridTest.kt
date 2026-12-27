package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmGridTest {

    @Test
    fun region1And3CountriesUseNineKhzMediumWave() {
        for (cc in listOf("AU", "DE", "JP", "GB", "IE", "FR", "ZA")) {
            val grid = AmGrid.forCountry(cc)
            assertEquals(AmGrid.REGION1, grid, cc)
            assertEquals(531, grid.minFreqKhz, cc)
            assertEquals(9, grid.stepKhz, cc)
            assertEquals(120, grid.channelCount, cc)
            assertEquals(0, grid.channelForFrequency(531), cc)
            assertEquals(grid.lastChannel, grid.channelForFrequency(1602), cc)
            assertEquals(1602, grid.channelFrequency(grid.lastChannel), cc)
        }
    }

    @Test
    fun americasUseTenKhzEvenWhenFmIsOneHundredKhz() {
        for (cc in listOf("US", "BR", "MX", "CA", "AR", "CL")) {
            val grid = AmGrid.forCountry(cc)
            assertEquals(AmGrid.REGION2, grid, cc)
            assertEquals(540, grid.minFreqKhz, cc)
            assertEquals(10, grid.stepKhz, cc)
            assertEquals(117, grid.channelCount, cc)
            assertEquals(0, grid.channelForFrequency(540), cc)
            assertEquals(grid.lastChannel, grid.channelForFrequency(1700), cc)
            assertEquals(1700, grid.channelFrequency(grid.lastChannel), cc)
            assertEquals(7, grid.channelForFrequency(610), cc)
            assertEquals(610, grid.channelFrequency(7), cc)
        }
    }

    @Test
    fun latinAmericaAmIsNotTheFmRegion2TwoHundredKhzSet() {
        assertEquals(DialGrid.REGION1, DialGrid.forCountry("BR"))
        assertEquals(AmGrid.REGION2, AmGrid.forCountry("BR"))
        assertEquals(DialGrid.US, DialGrid.forCountry("MX"))
        assertEquals(AmGrid.REGION2, AmGrid.forCountry("MX"))
    }

    @Test
    fun pacificUsTerritoriesStayOnNineKhz() {
        for (cc in listOf("AS", "GU", "MP")) {
            assertEquals(AmGrid.REGION1, AmGrid.forCountry(cc), cc)
            assertEquals(DialGrid.US, DialGrid.forCountry(cc), cc)
        }
    }

    @Test
    fun missingCountryStaysUsSoLaunchPathIsUnchanged() {
        assertEquals(AmGrid.US, AmGrid.forCountry(null))
        assertEquals(10, AmGrid.forCountry(null).stepKhz)
    }

    @Test
    fun unknownIso2DefaultsToRegion1() {
        assertEquals(AmGrid.REGION1, AmGrid.forCountry("ZZ"))
        assertEquals(AmGrid.REGION1, AmGrid.forCountry("xx"))
    }

    @Test
    fun tisAndShortwaveAreOutOfBand() {
        val us = AmGrid.US
        assertNull(us.channelForFrequency(530))
        assertNull(us.channelForFrequency(1710))
        assertNull(us.channelForFrequency(2500))
        val r1 = AmGrid.REGION1
        assertNull(r1.channelForFrequency(522))
        assertNull(r1.channelForFrequency(1602 + 9))
    }

    @Test
    fun amIsStoredAsIntegerKhzNeverFractionalMhz() {
        val grid = AmGrid.forCountry("US")
        val ch = grid.channelForFrequency(610)!!
        val station = Station(
            uuid = "u",
            name = "KFRC",
            url = "https://x.example/live",
            frequencyKhz = grid.channelFrequency(ch),
        )
        assertEquals(610, station.frequencyKhz)
        assertNull(station.frequency)
        assertTrue(station.frequencyKhz!! >= 531)
    }

    @Test
    fun toDialGridMatchesIntegerKhzGeometry() {
        assertEquals(DialGrid.US_AM, AmGrid.US.toDialGrid())
        assertTrue(AmGrid.US.toDialGrid().isKhz)
        val r1 = AmGrid.forCountry("GB").toDialGrid()
        assertEquals(531.0, r1.minFreq)
        assertEquals(9.0, r1.step)
        assertEquals(120, r1.channelCount)
        assertEquals("909", r1.channelLabel(r1.channelForFrequency(909.0)!!))
    }

    @Test
    fun region1MajorLabelsAreEveryElevenChannels() {
        val grid = AmGrid.REGION1
        assertTrue(grid.showMajorLabel(0))
        assertTrue(grid.showMajorLabel(11))
        assertTrue(!grid.showMajorLabel(41)) // 900 kHz is on-grid but not a cadence major
        assertTrue((0 until grid.channelCount).count { grid.showMajorLabel(it) } > 2)
    }
}
