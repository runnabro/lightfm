package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DialAssemblyTest {

    @Test
    fun applyPinsOverridesMatchingRadioBrowserUrls() {
        val rb = listOf(
            Station("1", "Радио Рекорд", "https://rb.example/record"),
            Station("2", "Other FM", "https://rb.example/other"),
        )
        val pins = mapOf(
            StreamOverrides.matchKey("Радио Рекорд") to StreamOverride("https://radio-record.ru/live", "Record"),
        )
        val out = DialAssembly.applyPins(rb, pins)
        assertEquals("https://radio-record.ru/live", out[0].url)
        assertEquals("Record", out[0].name)
        assertEquals("https://rb.example/other", out[1].url)
    }

    @Test
    fun fillEmptySlotsKeepsTrueChannelsAndPacksTheRest() {
        val grid = DialGrid.REGION1
        val dial = LinkedHashMap<Int, Station>()
        val onFreq = Station("a", "Radio Eins 95.8", "https://rbb.example/eins", frequency = 95.8)
        val noFreq = Station("b", "FluxFM", "https://flux.example/live")
        fillRbByFrequencyForTest(dial, listOf(onFreq), grid)
        DialAssembly.fillEmptySlots(dial, listOf(onFreq, noFreq), grid, lat = 52.5, lon = 13.4)
        val ch958 = grid.channelForFrequency(95.8)!!
        assertEquals("Radio Eins 95.8", dial[ch958]?.name)
        assertTrue(dial.values.any { it.name == "FluxFM" && it.hasStream })
        assertEquals(2, dial.size)
    }

    @Test
    fun fillEmptySlotsSkipsRowsAlreadyOnALicensedChannel() {
        val grid = DialGrid.REGION1
        val rb = Station("flux", "FluxFM", "https://flux.example/live")
        val licensed = Station("flux", "FluxFM", "https://flux.example/live", frequency = 101.0)
        val extra = Station("c", "ByteFM", "https://byte.example/live")
        val dial = LinkedHashMap<Int, Station>()
        dial[grid.channelForFrequency(101.0)!!] = licensed
        DialAssembly.fillEmptySlots(dial, listOf(rb, extra), grid, lat = null, lon = null)
        assertEquals(1, dial.values.count { it.uuid == "flux" })
        assertTrue(dial.values.any { it.uuid == "c" })
    }

    private fun fillRbByFrequencyForTest(dial: MutableMap<Int, Station>, rb: List<Station>, grid: DialGrid) {
        for (s in rb) {
            val ch = s.frequency?.let(grid::channelForFrequency) ?: continue
            if (ch !in dial) dial[ch] = s
        }
    }
}
