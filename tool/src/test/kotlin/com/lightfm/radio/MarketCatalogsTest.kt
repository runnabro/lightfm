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
        assertTrue(ov.fccAmStations.isEmpty())
        assertTrue(ov.fccStations.isEmpty())
    }

    @Test
    fun usOverlayLoadsFccAmAndFmTables() {
        val assets = mapOf(
            "fcc_am.csv" to "KNBR,680,37.5472,-122.2344\n".toByteArray(),
            "fcc_fm.csv" to "KYLD,94.9,37.6894,-122.4372\n".toByteArray(),
        )
        val ov = MarketCatalogs.load("US") { assets[it] }
        assertEquals("US", ov.countryCode)
        assertTrue(ov.hasLicenseTable)
        assertEquals(1, ov.fccAmStations.size)
        assertEquals("KNBR", ov.fccAmStations[0].callSign)
        assertEquals(680.0, ov.fccAmStations[0].frequency)
        assertEquals(1, ov.fccStations.size)
        assertEquals("KYLD", ov.fccStations[0].callSign)
    }

    @Test
    fun gbOverlayDoesNotNeedAnAmTable() {
        val ov = MarketCatalogs.load("GB") { name ->
            if (name == "ofcom_fm.txt") "BBC Radio 1\t98.8\t51.5\t-0.1\n".toByteArray() else null
        }
        assertTrue(ov.hasLicenseTable)
        assertTrue(ov.fccAmStations.isEmpty())
        assertEquals(1, ov.licenseStations.size)
    }
}
