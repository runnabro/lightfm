package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DialGridTest {

    @Test
    fun region1CountriesUseTenthMegahertzBandIi() {
        for (cc in listOf("AU", "DE", "FR", "GB", "IE", "NL", "ZA")) {
            val grid = DialGrid.forCountry(cc)
            assertEquals(DialGrid.REGION1, grid, cc)
            assertEquals(87.5, grid.minFreq, cc)
            assertEquals(0.1, grid.step, cc)
            assertEquals(0, grid.channelForFrequency(87.5))
            assertEquals(grid.lastChannel, grid.channelForFrequency(108.0))
            assertEquals(75, grid.channelForFrequency(95.0))
        }
    }

    @Test
    fun region2TwoHundredKhzMarketsStayOnUsGrid() {
        for (cc in listOf("US", "CA", "MX", "PR")) {
            val grid = DialGrid.forCountry(cc)
            assertEquals(DialGrid.US, grid, cc)
            assertEquals(88.1, grid.minFreq, cc)
            assertEquals(0.2, grid.step, cc)
            assertEquals(34, grid.channelForFrequency(94.9))
            assertEquals(35, grid.channelForFrequency(95.0))
            assertEquals(95.1, grid.channelFrequency(35))
        }
    }

    @Test
    fun japanUsesSeventySixToNinetyFive() {
        val grid = DialGrid.forCountry("JP")
        assertEquals(DialGrid.JP, grid)
        assertEquals(76.0, grid.minFreq)
        assertEquals(0.1, grid.step)
        assertEquals(0, grid.channelForFrequency(76.0))
        assertEquals(grid.lastChannel, grid.channelForFrequency(95.0))
        assertNull(grid.channelForFrequency(96.0))
        assertNull(grid.channelForFrequency(107.9))
    }

    @Test
    fun missingCountryStaysUsSoLaunchPathIsUnchanged() {
        assertEquals(DialGrid.US, DialGrid.forCountry(null))
    }

    @Test
    fun autocompleteIso2SelectsTheMatchingGrid() {
        val berlin = GeoChoice("Berlin, Berlin, Germany", "DE", "Berlin", 52.52, 13.405)
        val paris = GeoChoice("Paris, Île-de-France, France", "FR", "Île-de-France", 48.8566, 2.3522)
        val amsterdam = GeoChoice("Amsterdam, North Holland, Netherlands", "NL", "North Holland", 52.367, 4.90)
        val tokyo = GeoChoice("Tokyo, Tokyo, Japan", "JP", "Tokyo", 35.68, 139.69)
        val sydney = GeoChoice("Sydney, New South Wales, Australia", "AU", "New South Wales", -33.87, 151.21)
        val london = GeoChoice("London, England, United Kingdom", "GB", "England", 51.51, -0.13)
        val dublin = GeoChoice("Dublin, Leinster, Ireland", "IE", "Leinster", 53.35, -6.26)
        val sf = GeoChoice("San Francisco, California", "US", "California", 37.77, -122.42)
        assertEquals(DialGrid.REGION1, DialGrid.forCountry(berlin.countryCode))
        assertEquals(DialGrid.REGION1, DialGrid.forCountry(paris.countryCode))
        assertEquals(DialGrid.REGION1, DialGrid.forCountry(amsterdam.countryCode))
        assertEquals(DialGrid.JP, DialGrid.forCountry(tokyo.countryCode))
        assertEquals(DialGrid.REGION1, DialGrid.forCountry(sydney.countryCode))
        assertEquals(DialGrid.REGION1, DialGrid.forCountry(london.countryCode))
        assertEquals(DialGrid.REGION1, DialGrid.forCountry(dublin.countryCode))
        assertEquals(DialGrid.US, DialGrid.forCountry(sf.countryCode))
    }

    @Test
    fun zipQueriesStayUsOnly() {
        assertTrue(isUsZipQuery("94110"))
        assertTrue(!isUsZipQuery("SW1A1"))
        assertTrue(!isUsZipQuery("Berlin"))
        assertTrue(!isUsZipQuery("D02"))
    }

    @Test
    fun usAmStubIsTenKhzFrom540To1700() {
        val grid = DialGrid.US_AM
        assertEquals(540.0, grid.minFreq)
        assertEquals(10.0, grid.step)
        assertEquals(117, grid.channelCount)
        assertEquals(0, grid.channelForFrequency(540.0))
        assertEquals(27, grid.channelForFrequency(810.0))
        assertEquals(53, grid.channelForFrequency(1070.0))
        assertEquals(grid.lastChannel, grid.channelForFrequency(1700.0))
        assertNull(grid.channelForFrequency(530.0))
        assertNull(grid.channelForFrequency(1710.0))
    }

    @Test
    fun amLabelsAreRealKhzNotSonyX10() {
        val grid = DialGrid.US_AM
        assertEquals("540", grid.channelLabel(0))
        assertEquals("810", grid.channelLabel(27))
        assertEquals("1070", grid.channelLabel(53))
        assertEquals("1700", grid.channelLabel(grid.lastChannel))
        assertTrue(grid.channelLabel(0) != "54")
        assertTrue(grid.channelLabel(27) != "81")
        assertTrue(grid.showMajorLabel(0))
        assertTrue(grid.showMajorLabel(grid.channelForFrequency(600.0)!!))
        assertTrue(!grid.showMajorLabel(27)) // 810 is a station/parked number, not a 100 kHz major
        assertTrue(grid.showScaleLabel(27, hasStation = true))
        assertTrue(!grid.showScaleLabel(27, hasStation = false))
        assertTrue(grid.showScaleLabel(grid.channelForFrequency(600.0)!!, hasStation = false))
        assertTrue(grid.showScaleLabel(grid.channelForFrequency(600.0)!!, hasStation = true))
    }

    @Test
    fun region1AmMajorLabelsFollowChannelCadence() {
        val grid = AmGrid.REGION1.toDialGrid()
        assertTrue(grid.showMajorLabel(0)) // 531
        assertTrue(grid.showMajorLabel(11)) // 630
        assertTrue(grid.showMajorLabel(22)) // 729
        assertTrue(!grid.showMajorLabel(grid.channelForFrequency(900.0)!!))
        assertTrue(!grid.showMajorLabel(1))
        val majors = (0..grid.lastChannel).count { grid.showMajorLabel(it) }
        assertTrue(majors > 2)
        assertTrue(grid.showScaleLabel(0, hasStation = false))
        assertTrue(!grid.showScaleLabel(1, hasStation = false))
        assertTrue(grid.showScaleLabel(1, hasStation = true))
    }

    @Test
    fun scaleLabelsSkipEmptyNonMajorTicks() {
        val fm = DialGrid.US
        assertTrue(fm.showMajorLabel(0))
        assertTrue(fm.showScaleLabel(0, hasStation = false))
        assertTrue(!fm.showMajorLabel(34))
        assertTrue(!fm.showScaleLabel(34, hasStation = false))
        assertTrue(fm.showScaleLabel(34, hasStation = true))
    }

    @Test
    fun tunedFrequencyLabelUsesBandUnits() {
        assertEquals("94.9", tunedFrequencyLabel(DialGrid.US, 34, null))
        assertEquals("810", tunedFrequencyLabel(DialGrid.US_AM, 27, null))
        assertEquals(
            "810",
            tunedFrequencyLabel(
                DialGrid.US_AM,
                27,
                Station(uuid = "ksfo", name = "KSFO", url = "", frequency = 810.0),
            ),
        )
        assertEquals(
            "94.9",
            tunedFrequencyLabel(
                DialGrid.US,
                34,
                Station(uuid = "kyld", name = "KYLD", url = "", frequency = 94.9),
            ),
        )
        assertEquals(
            "94.9",
            tunedFrequencyLabel(
                DialGrid.US_AM,
                27,
                Station(uuid = "kyld", name = "KYLD", url = "", frequency = 94.9),
            ),
        )
        assertEquals(
            "810",
            tunedFrequencyLabel(
                DialGrid.US,
                34,
                Station(uuid = "ksfo", name = "KSFO", url = "", frequencyKhz = 810),
            ),
        )
    }
}
