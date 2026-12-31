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
        assertFalse(ov.hasAmLicenseTable)
        assertTrue(ov.streamOverrides.isEmpty())
        assertTrue(ov.amStreamOverrides.isEmpty())
        assertTrue(ov.fccAmStations.isEmpty())
        assertTrue(ov.fccStations.isEmpty())
        assertTrue(ov.amLicenseStations.isEmpty())
    }

    @Test
    fun genericAmDialPinsOmitFmStreamOverrides() {
        val joakFm = StreamOverride("https://fm.example/joak", "JOAK")
        val joakAm = StreamOverride("https://simul.example/r1", "JOAK")
        val jp = MarketOverlay(
            amStreamOverrides = mapOf(StreamOverrides.matchKey("JOAK") to joakAm),
            countryCode = "JP",
            streamOverrides = mapOf(StreamOverrides.matchKey("JOAK") to joakFm),
        )
        assertEquals(joakAm.url, jp.amDialPins[StreamOverrides.matchKey("JOAK")]?.url)
        assertEquals(1, jp.amDialPins.size)

        val talk = StreamOverride("https://talk.example/live", "talkSPORT")
        val gb = MarketOverlay(
            countryCode = "GB",
            streamOverrides = mapOf(StreamOverrides.matchKey("talkSPORT") to talk),
        )
        assertEquals(talk.url, gb.amDialPins[StreamOverrides.matchKey("talkSPORT")]?.url)
    }

    @Test
    fun genericAmPinsStayOutOfFmStreamOverrides() {
        val assets = mapOf(
            "jp_am_streams.pinned.txt" to "JOAK\thttps://simul.example/r1\tJOAK\n".toByteArray(),
            "jp_streams.pinned.txt" to "JOAK\thttps://fm.example/joak\tJOAK\n".toByteArray(),
        )
        val ov = MarketCatalogs.load("JP") { assets[it] }
        assertEquals(
            "https://fm.example/joak",
            ov.streamOverrides[StreamOverrides.matchKey("JOAK")]?.url,
        )
        assertEquals(
            "https://simul.example/r1",
            ov.amStreamOverrides[StreamOverrides.matchKey("JOAK")]?.url,
        )
    }

    @Test
    fun genericOverlayLoadsAmTsvBesideFm() {
        val assets = mapOf(
            "de_fm.txt" to "Deutschlandfunk\t100.5\t52.52\t13.41\n".toByteArray(),
            "de_am.txt" to "WDR 720\t720\t50.94\t6.96\n".toByteArray(),
        )
        val ov = MarketCatalogs.load("DE") { assets[it] }
        assertTrue(ov.hasLicenseTable)
        assertTrue(ov.hasAmLicenseTable)
        assertEquals(1, ov.amLicenseStations.size)
        assertEquals("WDR 720", ov.amLicenseStations[0].name)
        assertEquals(720.0, ov.amLicenseStations[0].frequency)
    }

    @Test
    fun usLoadsFccAmCsvWhenPresent() {
        val assets = mapOf(
            "fcc_am.csv" to "KSFO,810,37.77,-122.42\n".toByteArray(),
        )
        val ov = MarketCatalogs.load("US") { assets[it] }
        assertTrue(ov.hasAmLicenseTable)
        assertEquals(1, ov.fccAmStations.size)
        assertEquals("KSFO", ov.fccAmStations[0].callSign)
        assertEquals(810.0, ov.fccAmStations[0].frequency)
    }

    @Test
    fun caLoadsGenericAmTsvWithoutUsStreamCatalog() {
        val assets = mapOf(
            "ca_am.txt" to "CFRB\t1010\t43.5047\t-79.6303\n".toByteArray(),
        )
        val ov = MarketCatalogs.load("CA") { assets[it] }
        assertEquals("CA", ov.countryCode)
        assertTrue(ov.hasAmLicenseTable)
        assertFalse(ov.hasLicenseTable)
        assertEquals(1, ov.amLicenseStations.size)
        assertEquals("CFRB", ov.amLicenseStations[0].name)
        assertEquals(1010.0, ov.amLicenseStations[0].frequency)
        assertTrue(ov.fccAmStations.isEmpty())
        assertTrue(ov.streamOverrides.isEmpty())
        assertEquals(null, ov.usStreamCatalog)
    }

    @Test
    fun gbPrefersOfcomAmThenGenericGbAm() {
        val ofcom = mapOf("ofcom_am.txt" to "LBC\t1152\t51.51\t-0.13\n".toByteArray())
        val ofcomOv = MarketCatalogs.load("GB") { ofcom[it] }
        assertEquals(listOf("LBC"), ofcomOv.amLicenseStations.map { it.name })
        assertEquals(1152.0, ofcomOv.amLicenseStations[0].frequency)

        val generic = mapOf("gb_am.txt" to "Talksport\t1089\t51.51\t-0.13\n".toByteArray())
        val genericOv = MarketCatalogs.load("GB") { generic[it] }
        assertEquals(listOf("Talksport"), genericOv.amLicenseStations.map { it.name })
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
