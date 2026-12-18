package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarketCatalogsTest {

    @Test
    fun bundledLicenseTablesAreUsGbIe() {
        assertTrue(MarketCatalogs.hasBundledLicenseTable(null))
        assertTrue(MarketCatalogs.hasBundledLicenseTable("US"))
        assertTrue(MarketCatalogs.hasBundledLicenseTable("gb"))
        assertTrue(MarketCatalogs.hasBundledLicenseTable("IE"))
        assertFalse(MarketCatalogs.hasBundledLicenseTable("DE"))
        assertFalse(MarketCatalogs.hasBundledLicenseTable("JP"))
    }

    @Test
    fun genericOverlayLoadsOfcomShapedTsvAndPins() {
        val assets = mapOf(
            "de_fm.txt" to "Deutschlandfunk\t100.5\t52.52\t13.41\n".toByteArray(),
            "de_streams.generated.txt" to "DLF\thttp://example.com/nope\tDLF\n".toByteArray(),
            "de_streams.pinned.txt" to "DEUTSCHLANDFUNK\thttps://st01.dlf.de/dlf/01/128/mp3/stream.mp3\tDeutschlandfunk\n".toByteArray(),
        )
        val ov = MarketCatalogs.load("DE") { assets[it] }
        assertEquals("DE", ov.countryCode)
        assertTrue(ov.hasLicenseTable)
        assertEquals(1, ov.licenseStations.size)
        assertEquals("Deutschlandfunk", ov.licenseStations[0].name)
        assertEquals(100.5, ov.licenseStations[0].frequency)
        assertEquals(
            "https://st01.dlf.de/dlf/01/128/mp3/stream.mp3",
            ov.streamOverrides[StreamOverrides.matchKey("Deutschlandfunk")]?.url,
        )
    }

    @Test
    fun genericOverlayKeysKeepNonLatinLetters() {
        val radio = StreamOverrides.matchKey("Радио Рекорд")
        val russkoe = StreamOverrides.matchKey("Русское Радио")
        assertTrue(radio.isNotEmpty())
        assertTrue(russkoe.isNotEmpty())
        assertTrue(radio != russkoe)
        val assets = mapOf(
            "ru_streams.pinned.txt" to (
                "Радио Рекорд\thttps://radio-record.ru/live\tRecord\n" +
                    "Русское Радио\thttps://rusradio.ru/live\tRusskoe\n"
                ).toByteArray(),
        )
        val ov = MarketCatalogs.load("RU") { assets[it] }
        assertEquals(2, ov.streamOverrides.size)
        assertEquals("https://radio-record.ru/live", ov.streamOverrides[radio]?.url)
        assertEquals("https://rusradio.ru/live", ov.streamOverrides[russkoe]?.url)
    }

    @Test
    fun missingGenericAssetsYieldEmptyOverlay() {
        val ov = MarketCatalogs.load("NL") { null }
        assertFalse(ov.hasLicenseTable)
        assertTrue(ov.streamOverrides.isEmpty())
        assertTrue(ov.fccStations.isEmpty())
    }
}
