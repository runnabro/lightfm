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
            // 95.0 is a Region 1 even channel; nearest US tick is 94.9 or 95.1, not 95.0.
            assertTrue(grid.channelForFrequency(95.0)?.let(grid::channelFrequency) != 95.0)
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
}
