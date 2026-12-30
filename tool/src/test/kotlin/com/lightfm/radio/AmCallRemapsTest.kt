package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmCallRemapsTest {

    private val file = (
        "# comment\n" +
            "KGO\tKSFO\t810\n" +
            "KFMB\tKGB\t760\n" +
            "WMAL\tWSBN\t630\n" +
            "WEPN\tWEPN\t1050\n" +
            "BAD\tKSFO\t810\n" +
            "BAD\n" +
            "KFMB\tKGB\t761\n"
        ).toByteArray()

    private val remaps = AmCallRemaps.parse(file)

    @Test
    fun parseKeepsKhzScopedUsCallsAndDropsSelfAndOffGrid() {
        assertEquals(
            listOf(
                AmCallRemap(current = "KSFO", former = "KGO", khz = 810),
                AmCallRemap(current = "KGB", former = "KFMB", khz = 760),
                AmCallRemap(current = "WSBN", former = "WMAL", khz = 630),
            ),
            remaps,
        )
        assertTrue(AmCallRemaps.parse(null).isEmpty())
        assertTrue(AmCallRemaps.parse("# only\n".toByteArray()).isEmpty())
    }

    @Test
    fun catalogFindsFormerCallOnCurrentFccTickOnly() {
        val cat = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = (
                "KGO-AM\thttps://ksfo.example/kgo\t810 KGO\n" +
                    "WHSQ-AM\thttps://espn.example/880\tESPN 880\n" +
                    "KGB\thttps://kgb.example/fm\tKGB 101.5\n" +
                    "KFMB-AM\thttps://kgb.example/am\t760 KFMB\n"
                ).toByteArray(),
            manual = null,
            remaps = file,
        )
        assertEquals("810 KGO", cat.overrideFor("KSFO", 810.0)?.name)
        assertEquals("https://ksfo.example/kgo", cat.overrideFor("KSFO", 810.0)?.url)
        assertNull(cat.overrideFor("WEPN", 1050.0))
        assertEquals("ESPN 880", cat.overrideFor("WHSQ", 880.0)?.name)
        assertEquals("760 KFMB", cat.overrideFor("KGB", 760.0)?.name)
        assertEquals("KGB 101.5", cat.overrideFor("KGB", 101.5)?.name)
        assertNull(cat.overrideFor("KSFO", 560.0))

        val wmalFm = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = "WMAL\thttps://wmal.example/fm\t105.9 FM WMAL\n".toByteArray(),
            manual = null,
            remaps = file,
        )
        assertNull(wmalFm.overrideFor("WSBN", 630.0))
        assertEquals("105.9 FM WMAL", wmalFm.overrideFor("WMAL", 105.9)?.name)

        val kgoUnsuffixed = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = "KGO\thttps://ksfo.example/kgo\t810 KGO\n".toByteArray(),
            manual = null,
            remaps = file,
        )
        assertEquals("810 KGO", kgoUnsuffixed.overrideFor("KSFO", 810.0)?.name)
        assertEquals("https://ksfo.example/kgo", kgoUnsuffixed.overrideFor("KSFO", 810.0)?.url)
    }

    @Test
    fun currentCatalogKeyStillBeatsFormer() {
        val cat = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = "KGO-AM\thttps://old.example/kgo\t810 KGO\n".toByteArray(),
            manual = "KSFO-AM\thttps://ksfo.example/now\t810 KSFO-AM\n".toByteArray(),
            remaps = file,
        )
        assertEquals("810 KSFO-AM", cat.overrideFor("KSFO", 810.0)?.name)
        assertTrue(cat.overrideFor("KSFO", 810.0)!!.url.contains("ksfo.example/now"))
    }

    @Test
    fun radioBrowserMatchesFormerCallOnRemappedKhz() {
        assertTrue(amCallTokenMatches("KSFO", "810 KGO", 810, remaps))
        assertTrue(amCallTokenMatches("KSFO", "KGO-AM 810", 810, remaps))
        assertTrue(amCallTokenMatches("KSFO", "KGO 810 AM / FM 99.9", 810, remaps))
        assertFalse(amCallTokenMatches("KSFO", "810 KGO", 560, remaps))
        assertFalse(amCallTokenMatches("KSFO", "810 WGY", 810, remaps))
        assertFalse(amCallTokenMatches("KJR", "950 KJRG", 950, remaps))
        assertFalse(amCallTokenMatches("WEPN", "ESPN 880 WHSQ", 1050, remaps))
        assertTrue(amCallTokenMatches("WSBN", "630 WMAL", 630, remaps))
        assertTrue(amCallTokenMatches("WSBN", "WMAL-AM 630", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "630 AM / WMAL-FM", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "WMALFM 630", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "630 AM / 630-WMAL-FM", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "630 AM / WMAL-FM-HD1", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "WMAL FM", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "630 AM / WMAL FM", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "105.9 FM WMAL", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "105.9 WMAL", 630, remaps))
        assertFalse(amCallTokenMatches("WSBN", "FM WMAL 105.9", 630, remaps))
    }

    @Test
    fun uniqueOnChannelTreatsFormerAsOwnNotOtherCall() {
        val ksfo = Station(
            uuid = "KSFO",
            name = "KSFO",
            url = "",
            callSign = "KSFO",
            frequency = 810.0,
            frequencyKhz = 810,
        )
        val kgo = Station("kgo", "810 KGO", "https://ksfo.example/rb", frequency = 810.0)
        val kgoSimulcast = Station(
            "kgosim",
            "KGO 810 AM / FM 99.9",
            "https://ksfo.example/sim",
            frequency = 810.0,
        )
        val wgy = Station("wgy", "810 WGY", "https://wgy.example/live", frequency = 810.0)
        assertTrue(amLicenseeMatchesRb(ksfo, kgo, remaps))
        assertTrue(amLicenseeMatchesRb(ksfo, kgoSimulcast, remaps))
        assertFalse(amLicenseeMatchesRb(ksfo, wgy, remaps))
        assertTrue(amUniqueOnChannelMayAttach(ksfo, kgo, remaps))
        assertTrue(amUniqueOnChannelMayAttach(ksfo, kgoSimulcast, remaps))
        assertFalse(amUniqueOnChannelMayAttach(ksfo, wgy, remaps))
        assertFalse(amRbNamesOtherCall(ksfo, kgo, remaps))
        assertFalse(amRbNamesOtherCall(ksfo, kgoSimulcast, remaps))
        assertTrue(amRbNamesOtherCall(ksfo, wgy, remaps))

        val wsbn = Station(
            uuid = "WSBN",
            name = "WSBN",
            url = "",
            callSign = "WSBN",
            frequency = 630.0,
            frequencyKhz = 630,
        )
        val wmalAm = Station("wmal", "630 WMAL", "https://wsbn.example/am", frequency = 630.0)
        val wmalFm = Station("wmalfm", "630 AM / WMAL-FM", "https://wmal.example/fm", frequency = 630.0)
        val wmalFmKhz = Station("wmalfmkhz", "630 AM / 630-WMAL-FM", "https://wmal.example/khz", frequency = 630.0)
        val wmalFmHd = Station("wmalfmhd", "630 AM / WMAL-FM-HD1", "https://wmal.example/hd", frequency = 630.0)
        val wmalFmSpace = Station("wmalsp", "WMAL FM", "https://wmal.example/space", frequency = 630.0)
        val wmalBareFm = Station("wmalbare", "105.9 WMAL", "https://wmal.example/mhz", frequency = 630.0)
        val wmalFmWords = Station("wmalfmwords", "105.9 FM WMAL", "https://wmal.example/words", frequency = 630.0)
        assertTrue(amLicenseeMatchesRb(wsbn, wmalAm, remaps))
        assertFalse(amLicenseeMatchesRb(wsbn, wmalFm, remaps))
        assertFalse(amLicenseeMatchesRb(wsbn, wmalFmKhz, remaps))
        assertFalse(amLicenseeMatchesRb(wsbn, wmalFmHd, remaps))
        assertFalse(amLicenseeMatchesRb(wsbn, wmalFmSpace, remaps))
        assertFalse(amLicenseeMatchesRb(wsbn, wmalBareFm, remaps))
        assertFalse(amLicenseeMatchesRb(wsbn, wmalFmWords, remaps))
        assertTrue(amUniqueOnChannelMayAttach(wsbn, wmalAm, remaps))
        assertFalse(amUniqueOnChannelMayAttach(wsbn, wmalFm, remaps))
        assertFalse(amUniqueOnChannelMayAttach(wsbn, wmalFmKhz, remaps))
        assertFalse(amUniqueOnChannelMayAttach(wsbn, wmalFmHd, remaps))
        assertFalse(amUniqueOnChannelMayAttach(wsbn, wmalFmSpace, remaps))
        assertFalse(amUniqueOnChannelMayAttach(wsbn, wmalBareFm, remaps))
        assertFalse(amUniqueOnChannelMayAttach(wsbn, wmalFmWords, remaps))
        assertFalse(amRbNamesOtherCall(wsbn, wmalAm, remaps))
        assertTrue(amRbNamesOtherCall(wsbn, wmalFm, remaps))
        assertTrue(amRbNamesOtherCall(wsbn, wmalFmKhz, remaps))
        assertTrue(amRbNamesOtherCall(wsbn, wmalFmHd, remaps))
        assertTrue(amRbNamesOtherCall(wsbn, wmalFmSpace, remaps))
        assertTrue(amRbNamesOtherCall(wsbn, wmalBareFm, remaps))
        assertTrue(amRbNamesOtherCall(wsbn, wmalFmWords, remaps))
    }

    @Test
    fun fillParsedAmKhzAttachesFormerCallWithoutLeftoverPack() {
        val grid = DialGrid(channelCount = 117, minFreq = 540.0, step = 10.0)
        val ch = exactChannelForKhz(grid, 810)!!
        val ksfo = Station(
            uuid = "KSFO",
            name = "KSFO",
            url = "",
            callSign = "KSFO",
            frequency = 810.0,
            frequencyKhz = 810,
        )
        val dial = linkedMapOf(ch to ksfo)
        DialAssembly.fillParsedAmKhz(
            dial,
            listOf(Station("kgo", "810 KGO", "https://ksfo.example/rb", frequency = 810.0)),
            grid,
            remaps,
        )
        assertEquals("https://ksfo.example/rb", dial[ch]?.url)
        assertEquals("KSFO", dial[ch]?.name)
        assertEquals("KSFO", dial[ch]?.callSign)

        val empty = LinkedHashMap<Int, Station>()
        DialAssembly.fillParsedAmKhz(
            empty,
            listOf(Station("web", "Internet Radio", "https://example.com/live")),
            grid,
            remaps,
        )
        assertTrue(empty.isEmpty())
    }

    @Test
    fun fccDialUsesCatalogRemapAndStillRefusesWepnToWhsq() {
        val grid = DialGrid(channelCount = 117, minFreq = 540.0, step = 10.0)
        val catalog = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = (
                "KGO-AM\thttps://ksfo.example/kgo\t810 KGO\n" +
                    "WHSQ-AM\thttps://espn.example/880\tESPN 880\n"
                ).toByteArray(),
            manual = null,
            remaps = file,
        )
        val dial = DialAssembly.buildAmDial(
            rb = emptyList(),
            grid = grid,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            fccAmStations = listOf(
                FccStation("KSFO", 810.0, 37.53, -122.10),
                FccStation("WEPN", 1050.0, 40.78, -74.05),
                FccStation("WHSQ", 880.0, 40.86, -73.79),
            ),
            usStreamCatalog = catalog,
            radiusKm = 5000.0,
        )
        assertEquals("https://ksfo.example/kgo", dial[exactChannelForKhz(grid, 810)!!]?.url)
        assertEquals("KSFO", dial[exactChannelForKhz(grid, 810)!!]?.callSign)
        assertEquals("", dial[exactChannelForKhz(grid, 1050)!!]?.url)
        assertEquals("WEPN", dial[exactChannelForKhz(grid, 1050)!!]?.callSign)
        assertEquals("https://espn.example/880", dial[exactChannelForKhz(grid, 880)!!]?.url)
        assertEquals("WHSQ", dial[exactChannelForKhz(grid, 880)!!]?.callSign)
    }

    @Test
    fun usOverlayLoadsRemapFileIntoCatalog() {
        val assets = mapOf(
            "am_call_remaps.txt" to "KGO\tKSFO\t810\n".toByteArray(),
            "iheart_streams.txt" to "KGO-AM\thttps://ksfo.example/kgo\t810 KGO\n".toByteArray(),
        )
        val ov = MarketCatalogs.load("US") { assets[it] }
        assertEquals(1, ov.usStreamCatalog?.amRemaps?.size)
        assertEquals("KSFO", ov.usStreamCatalog?.amRemaps?.single()?.current)
        assertEquals("https://ksfo.example/kgo", ov.usStreamCatalog?.overrideFor("KSFO", 810.0)?.url)
    }
}
