package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FccStationsTest {

    @Test
    fun usAmChannelsAreFiveFortyToSeventeenHundredByTens() {
        val grid = AmGrid.US
        assertEquals(117, grid.channelCount)
        assertEquals(0, grid.channelForFrequency(540))
        assertEquals(23, grid.channelForFrequency(770))
        assertEquals(116, grid.channelForFrequency(1700))
        assertEquals(540, grid.channelFrequency(0))
        assertEquals(1700, grid.channelFrequency(116))
        assertNull(grid.channelForFrequency(530))
        assertNull(grid.channelForFrequency(1710))
    }

    @Test
    fun parseReadsCallKhzLatLon() {
        val csv = "KNBR,680,37.5472,-122.2344\nWABC,770,40.8807,-74.0693\n"
        val rows = FccStations.parse(csv.toByteArray())
        assertEquals(2, rows.size)
        assertEquals("KNBR", rows[0].callSign)
        assertEquals(680.0, rows[0].frequency)
        assertEquals(37.5472, rows[0].lat)
        assertEquals(-122.2344, rows[0].lon)
        assertEquals("WABC", rows[1].callSign)
        assertEquals(770.0, rows[1].frequency)
    }

    @Test
    fun nearAmPicksNearestLicenseePerKhzWithin90Km() {
        val all = listOf(
            FccStation("KNBR", 680.0, 37.5472, -122.2344),
            FccStation("KOMB", 680.0, 38.90, -121.00),
            FccStation("KGO", 810.0, 37.4394, -121.9836),
            FccStation("WBZ", 1030.0, 42.2790, -70.8756),
        )
        val near = FccStations.nearAm(all, lat = 37.77, lon = -122.42, radiusKm = 90.0)
        assertEquals("KNBR", near[AmGrid.US.channelForFrequency(680)]?.callSign)
        assertEquals("KGO", near[AmGrid.US.channelForFrequency(810)]?.callSign)
        assertNull(near[AmGrid.US.channelForFrequency(1030)])
        assertEquals(2, near.size)
    }

    @Test
    fun nearFmStillMapsMegahertzOntoTheUsDial() {
        val all = listOf(FccStation("KYLD", 94.9, 37.6894, -122.4372))
        val near = FccStations.near(all, lat = 37.77, lon = -122.42, radiusKm = 90.0)
        assertEquals("KYLD", near[DialGrid.US.channelForFrequency(94.9)]?.callSign)
    }

    @Test
    fun parseSkipsBlankAndMalformedLines() {
        val csv = "\n,680,37.5,-122.2\nKNBR,nope,37.5,-122.2\nKNBR,680,37.5472,-122.2344\n"
        val rows = FccStations.parse(csv.toByteArray())
        assertEquals(1, rows.size)
        assertEquals("KNBR", rows[0].callSign)
        assertTrue(FccStations.parse(null).isEmpty())
    }
}
