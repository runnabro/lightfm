package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RadioBrowserNormalizeTest {

    @Test
    fun httpsUrlsPassThrough() {
        assertEquals(
            "https://example.com/live.mp3",
            normalizeStreamUrl("https://example.com/live.mp3"),
        )
    }

    @Test
    fun bbcAndRteHttpUpgradeToHttps() {
        assertEquals(
            "https://as-hls-ww-live.akamaized.net/pool.m3u8",
            normalizeStreamUrl("http://as-hls-ww-live.akamaized.net/pool.m3u8"),
        )
        assertEquals(
            "https://icecast.rte.ie/radio1",
            normalizeStreamUrl("http://icecast.rte.ie/radio1"),
        )
        assertEquals(
            "https://stream.audioxi.com/SP",
            normalizeStreamUrl("http://stream.audioxi.com/SP"),
        )
    }

    @Test
    fun knownCdnHttpUpgrades() {
        assertEquals(
            "https://playerservices.streamtheworld.com/api/livestream-redirect/FFM.mp3",
            normalizeStreamUrl("http://playerservices.streamtheworld.com/api/livestream-redirect/FFM.mp3"),
        )
        assertEquals(
            "https://ice.streamguys1.com/live",
            normalizeStreamUrl("http://ice.streamguys1.com/live"),
        )
        assertEquals(
            "https://addr.streamabc.net/live",
            normalizeStreamUrl("http://addr.streamabc.net/live"),
        )
    }

    @Test
    fun amHttpIcecastCdnsUpgradeToHttps() {
        assertEquals(
            "https://media-ice.musicradio.com/LBC1152",
            normalizeStreamUrl("http://media-ice.musicradio.com/LBC1152"),
        )
        assertEquals(
            "https://media-sov.musicradio.com/LBCLondon",
            normalizeStreamUrl("http://media-sov.musicradio.com/LBCLondon"),
        )
        assertEquals(
            "https://live.leanstream.co/CJOBAM-MP3",
            normalizeStreamUrl("http://live.leanstream.co/CJOBAM-MP3"),
        )
        assertEquals(
            "https://newcap.leanstream.co/VOCMAM",
            normalizeStreamUrl("http://newcap.leanstream.co/VOCMAM"),
        )
        assertEquals(
            "https://ice8.securenetsystems.net/CINA",
            normalizeStreamUrl("http://ice8.securenetsystems.net/CINA"),
        )
        assertEquals(
            "https://ais-sa1.streamon.fm/7681_64k.mp3",
            normalizeStreamUrl("http://ais-sa1.streamon.fm/7681_64k.mp3"),
        )
        assertEquals(
            "https://simul2.drdi.st.nhk/live/3/joined/master.m3u8",
            normalizeStreamUrl("http://simul2.drdi.st.nhk/live/3/joined/master.m3u8"),
        )
    }

    @Test
    fun amHttpIcecastKeepsTlsBrokenHostsOnlyWhenAm() {
        val kest = "http://radiokest.serverroom.us:6670/stream.mp3"
        val cjlo = "http://rosetta.shoutca.st:8883/;"
        assertEquals(kest, normalizeStreamUrl(kest, am = true))
        assertEquals(cjlo, normalizeStreamUrl(cjlo, am = true))
        assertNull(normalizeStreamUrl(kest))
        assertNull(normalizeStreamUrl(cjlo, am = false))
        assertTrue(
            Station("kest", "KEST 1450 AM", kest, frequency = 1450.0, frequencyKhz = 1450).hasStream,
        )
        assertFalse(Station("kest-empty", "KEST", "", frequencyKhz = 1450).hasStream)
    }

    @Test
    fun unknownHttpIsDropped() {
        assertNull(normalizeStreamUrl("http://random-icecast.example/stream"))
        assertNull(normalizeStreamUrl("http://random-icecast.example/stream", am = true))
        assertNull(normalizeStreamUrl("icecast://nope"))
        assertNull(normalizeStreamUrl("icecast://nope", am = true))
    }

    @Test
    fun httpAllowlistIgnoresUserinfoHostSpoof() {
        assertNull(
            normalizeStreamUrl("http://serverroom.us:80@random-icecast.example/stream", am = true),
        )
        assertNull(normalizeStreamUrl("http://leanstream.co@evil.example/live"))
        assertNull(normalizeStreamUrl("http://musicradio.com:443@evil.example/LBC1152", am = true))
        assertEquals(
            "http://radiokest.serverroom.us:6670/stream.mp3",
            normalizeStreamUrl("http://radiokest.serverroom.us:6670/stream.mp3", am = true),
        )
        assertEquals(
            "https://live.leanstream.co/CJOBAM-MP3",
            normalizeStreamUrl("http://live.leanstream.co/CJOBAM-MP3"),
        )
    }

    @Test
    fun bbcHttpsMasterPlaylistsAreDropped() {
        assertNull(normalizeStreamUrl("https://a.bbci.co.uk/cf/bbc_radio_two.m3u8"))
    }

    @Test
    fun thinJapanStatePoolMergesTheCountry() {
        assertTrue(
            shouldAbsorbCountryPool(
                state = "Tokyo",
                extraQueries = false,
                streamableCount = 40,
                dialCap = 220,
                stepMhz = DialGrid.JP.step,
            ),
        )
    }

    @Test
    fun gbAlwaysMergesNationals() {
        assertTrue(
            shouldAbsorbCountryPool(
                state = "Greater London",
                extraQueries = true,
                streamableCount = 500,
                dialCap = 220,
                stepMhz = DialGrid.REGION1.step,
            ),
        )
    }

    @Test
    fun usStatePoolStaysLocal() {
        assertFalse(
            shouldAbsorbCountryPool(
                state = "California",
                extraQueries = false,
                streamableCount = 10,
                dialCap = 120,
                stepMhz = DialGrid.US.step,
            ),
        )
        assertFalse(
            shouldAbsorbCountryPool(
                state = null,
                extraQueries = false,
                streamableCount = 0,
                dialCap = 220,
                stepMhz = DialGrid.JP.step,
            ),
        )
    }

    @Test
    fun parseFrequencyFindsBandIiAndJapan() {
        assertEquals(95.0, parseFrequency("BBC Radio 95.0"))
        assertEquals(88.5, parseFrequency("88.5 KQED"))
        assertEquals(76.1, parseFrequency("NHK-FM 76.1"))
        assertEquals(82.5, parseFrequency("TOKYO FM 82.5FM"))
        assertNull(parseFrequency("Live 105"))
        assertNull(parseFrequency("no frequency here"))
    }

    @Test
    fun parseFrequencyDoesNotTreatAmOrCompactAsMhz() {
        assertEquals(94.9, parseFrequency("94.9"))
        assertEquals(94.9, parseFrequency("Wild 94.9"))
        assertEquals(94.1, parseFrequency("KOA 850 AM / 94.1 FM"))
        assertNull(parseFrequency("810 KSFO"))
        assertNull(parseFrequency("AM 810"))
        assertNull(parseFrequency("949"))
        assertNull(parseFrequency("Live 105"))
    }

    @Test
    fun parseAmKhzUsTenKhzNeedsContext() {
        val us = AmGrid.REGION2
        assertEquals(810, parseAmKhz("810 KSFO", us))
        assertEquals(810, parseAmKhz("810KSFO", us))
        assertEquals(810, parseAmKhz("KSFO 810", us))
        assertEquals(810, parseAmKhz("KSFO-AM 810", us))
        assertEquals(640, parseAmKhz("KFI AM 640", us))
        assertEquals(1170, parseAmKhz("AM 1170 The Answer", us))
        assertEquals(810, parseAmKhz("810 kHz", us))
        assertEquals(1180, parseAmKhz("NewsRadio WHAM 1180", us))
        assertEquals(1180, parseAmKhz("1180AM", us))
        assertEquals(1620, parseAmKhz("AM 1620", us))
        assertEquals(1700, parseAmKhz("AM 1700", us))
        assertEquals(850, parseAmKhz("KOA 850 AM / 94.1 FM", us))
        assertEquals(1010, parseAmKhz("1010 AM", us))
        assertEquals(550, parseAmKhz("550 AM", us))
        assertNull(parseAmKhz("94.9", us))
        assertNull(parseAmKhz("94.9 Wild", us))
        assertNull(parseAmKhz("94.9 AM", us))
        assertNull(parseAmKhz("949", us))
        assertNull(parseAmKhz("949 The End", us))
        assertNull(parseAmKhz("949 KSFO", us))
        assertNull(parseAmKhz("Live 105", us))
        assertNull(parseAmKhz("1019", us))
        assertNull(parseAmKhz("1010", us))
        assertNull(parseAmKhz("since 1999", us))
        assertNull(parseAmKhz("Hits of 2024", us))
        assertNull(parseAmKhz("810 Oak Street", us))
        assertNull(parseAmKhz("810 City Radio", us))
        assertNull(parseAmKhz("1600 Pennsylvania", us))
        assertNull(parseAmKhz("AM 1710", us))
        assertNull(parseAmKhz("AM 531", us))
        assertNull(parseAmKhz("88.5 KQED", us))
        assertNull(parseAmKhz("no frequency here", us))
        assertNull(parseAmKhz("1089 AM", us))
    }

    @Test
    fun parseAmKhzRegion1NineKhz() {
        val r1 = AmGrid.REGION1
        assertEquals(909, parseAmKhz("BBC Radio 5 Live 909 AM", r1))
        assertEquals(1089, parseAmKhz("Talksport 1089 AM", r1))
        assertEquals(693, parseAmKhz("693 kHz NHK", r1))
        assertEquals(531, parseAmKhz("531 AM", r1))
        assertEquals(1602, parseAmKhz("1602 kHz", r1))
        assertEquals(810, parseAmKhz("810 KSFO", r1))
        assertEquals(810, parseAmKhz("810KSFO", r1))
        assertNull(parseAmKhz("94.9", r1))
        assertNull(parseAmKhz("949", r1))
        assertNull(parseAmKhz("FM 999", r1))
        assertNull(parseAmKhz("972 pop", r1))
        assertNull(parseAmKhz("550 AM", r1))
        assertNull(parseAmKhz("1620 AM", r1))
        assertNull(parseAmKhz("1700 AM", r1))
        assertEquals(1089, parseAmKhz("Talksport 1089", r1))
        assertEquals(1152, parseAmKhz("LBC 1152", r1))
        assertEquals(1035, parseAmKhz("Lyca Gold 1035", r1))
        assertNull(parseAmKhz("1152", r1))
        assertNull(parseAmKhz("Talksport 1089", AmGrid.REGION2))
        assertNull(parseAmKhz("since 1999", r1))
        assertNull(parseAmKhz("Live 105", r1))
    }

    @Test
    fun parseAmKhzUsesRegionStepsAndContext() {
        assertEquals(810, parseAmKhz("810 KSFO", "US"))
        assertEquals(810, parseAmKhz("810KSFO", "US"))
        assertEquals(1010, parseAmKhz("1010 WINS", "US"))
        assertEquals(720, parseAmKhz("WDR 720 AM", "DE"))
        assertEquals(909, parseAmKhz("BBC Radio 5 Live 909 AM", "GB"))
        assertEquals(1089, parseAmKhz("Talksport 1089 kHz", "GB"))
        assertEquals(1089, parseAmKhz("Talksport 1089", "GB"))
        assertEquals(1152, parseAmKhz("LBC 1152", "GB"))
        assertEquals(1035, parseAmKhz("Lyca Gold 1035", "GB"))
        assertNull(parseAmKhz("3MBS 1035 FM", "AU"))
        assertNull(parseAmKhz("3MBS-FM 1035", "AU"))
        assertNull(parseAmKhz("1035 3MBS FM", "AU"))
        assertNull(parseAmKhz("1035 3MBS\u2013FM", "AU"))
        assertNull(parseAmKhz("3MBS FM 1035", "AU"))
        assertEquals(1035, parseAmKhz("3MBS 1035", "AU"))
        assertNull(parseAmKhz("3MBS 1035", "AU", "fm"))
        assertEquals(1035, parseAmKhz("3MBS 1035", "AU", "mw"))
        assertEquals(1035, parseAmKhz("3MBS 1035 AM", "AU", "fm"))
        assertEquals(693, parseAmKhz("3AW 693 / 1035 FM", "AU"))
        assertEquals(693, parseAmKhz("1035 FM / 693 3AW", "AU"))
        assertEquals(810, parseAmKhz("AM 810 / FM 99.9", "US"))
        assertEquals(810, parseAmKhz("AM 810 | FM 99.9", "US"))
        assertEquals(693, parseAmKhz("3AW 693", "AU", "fm,mw"))
        assertEquals(693, parseAmKhz("3AW 693", "AU", "mw,fm"))
        assertNull(parseAmKhz("972", "GB", "pop"))
        assertNull(parseAmKhz("KSFO-FM 810", "US"))
        assertEquals(680, parseAmKhz("CJOB 680", "CA"))
        assertEquals(680, parseAmKhz("680 CJOB", "CA"))
        assertEquals(680, parseAmKhz("CFTR \"City News 680\" Toronto, ON", "CA"))
        assertEquals(680, parseAmKhz("City News 680", "CA"))
        assertEquals(1010, parseAmKhz("CFRB News/Talk 1010 (Toronto, ON)", "CA"))
        assertEquals(1010, parseAmKhz("News/Talk 1010", "CA"))
        assertNull(parseAmKhz("News 1035", "GB", "fm"))
        assertEquals(1035, parseAmKhz("News 1035 AM", "GB", "fm"))
        assertEquals(1050, parseAmKhz("CHUM TSN 1050 Toronto", "CA"))
        assertEquals(540, parseAmKhz("CBK 540", "CA"))
        assertEquals(900, parseAmKhz("XEW 900", "MX"))
        assertEquals(693, parseAmKhz("3AW 693", "AU"))
        assertEquals(594, parseAmKhz("JOAK 594", "JP"))
        assertEquals(594, parseAmKhz("NHK Radio 1 594", "JP"))
        assertEquals(1071, parseAmKhz("1071 NHK AM Hiroshima", "JP"))
        assertEquals(963, parseAmKhz("963 NHK Radio 1 JOTG", "JP"))
        assertEquals(819, parseAmKhz("819 NHK Radio 1 JONK-AM", "JP"))
        assertEquals(702, parseAmKhz("702 ABC Sydney", "AU"))
        assertEquals(702, parseAmKhz("ABC Radio Sydney 702", "AU"))
        assertNull(parseAmKhz("ABC Classic 999", "AU"))
        assertNull(parseAmKhz("ABC Classic 999", "AU", "abc"))
        assertNull(parseAmKhz("88.5 KQED", "US"))
        assertNull(parseAmKhz("94.9", "US"))
        assertNull(parseAmKhz("Live 105", "US"))
        assertNull(parseAmKhz("Internet Radio", "US"))
        assertNull(parseAmKhz("909 AM", "US"))
        assertNull(parseAmKhz("720", "DE"))
        assertNull(parseAmKhz("CJOB 680", "GB"))
        assertNull(parseAmKhz("CJOB 680", "US"))
        assertNull(parseAmKhz("810 City Radio", "US"))
        assertNull(parseAmKhz("810 City Radio", "CA"))
        assertNull(parseAmKhz("3AW 693", "US"))
        assertNull(parseAmKhz("JOAK 594", "US"))
        assertNull(parseAmKhz("XEW 900", "US"))
        assertNull(parseAmKhz("1152", "GB"))
        assertNull(parseAmKhz("FM 999", "GB"))
        assertNull(parseAmKhz("972 pop", "GB"))
        assertNull(parseAmKhz("949 CJOB", "CA"))
        assertNull(parseAmKhz("810 Oak Street", "US"))
    }

    @Test
    fun amKhzRangeIsTenInAmericasNineElsewhere() {
        assertEquals(Triple(540, 1700, 10), amKhzRange("US"))
        assertEquals(Triple(540, 1700, 10), amKhzRange("BR"))
        assertEquals(Triple(540, 1700, 10), amKhzRange("MX"))
        assertEquals(Triple(540, 1700, 10), amKhzRange(null))
        assertEquals(Triple(531, 1602, 9), amKhzRange("DE"))
        assertEquals(Triple(531, 1602, 9), amKhzRange("JP"))
        assertEquals(Triple(531, 1602, 9), amKhzRange("AU"))
        assertEquals(Triple(531, 1602, 9), amKhzRange("GB"))
    }

    @Test
    fun amDialCapIsRaisedAfterRealAmPool() {
        assertEquals(RadioBrowserClient.AM_DIAL_CAP, radioBrowserDialCap("US", am = true))
        assertEquals(RadioBrowserClient.AM_DIAL_CAP, radioBrowserDialCap("GB", am = true))
        assertEquals(RadioBrowserClient.AM_DIAL_CAP, radioBrowserDialCap("DE", am = true))
        assertEquals(RadioBrowserClient.FINE_DIAL_CAP, radioBrowserDialCap("GB", am = false))
        assertEquals(RadioBrowserClient.DIAL_CAP, radioBrowserDialCap("US", am = false))
        assertEquals(320, RadioBrowserClient.AM_DIAL_CAP)
        assertTrue(RadioBrowserClient.AM_DIAL_CAP > RadioBrowserClient.FINE_DIAL_CAP)
    }

    @Test
    fun extraQueriesStillCoverBbcAndRte() {
        val gb = extraQueriesFor("GB")
        val ie = extraQueriesFor("IE")
        assertTrue(gb.contains("BBC Radio 4"))
        assertTrue(gb.contains("BBC Radio 5 live"))
        assertTrue(gb.contains("BBC World Service"))
        assertTrue(ie.any { it.contains("RTÉ Radio 1") || it.contains("RTE Radio 1") })
        assertTrue(ie.any { it.contains("2FM") })
        assertTrue(extraQueriesFor("US").isEmpty())
        assertTrue(extraQueriesFor("DE").isEmpty())
        assertTrue(extraQueriesFor("GB").none { it.equals("Talksport", ignoreCase = true) })
        assertTrue(extraQueriesFor("GB").none { it == "LBC" })
        val gbAm = extraQueriesFor("GB", am = true)
        assertTrue(gbAm.contains("Talksport"))
        assertTrue(gbAm.none { it == "LBC" })
        assertTrue(gbAm.any { it.contains("BBC Radio 5", ignoreCase = true) })
        assertTrue(gbAm.none { it == "BBC Radio 4" })
        val caAm = extraQueriesFor("CA", am = true)
        assertTrue(caAm.contains("CJOB"))
        assertTrue(caAm.contains("CFTR"))
        assertTrue(caAm.contains("CFRB"))
        assertTrue(caAm.contains("CHUM"))
        assertTrue(caAm.contains("City News"))
        assertTrue(extraQueriesFor("GB", am = true).contains("Lyca Gold"))
        assertTrue(extraQueriesFor("AU", am = true).contains("3AW"))
        assertTrue(extraQueriesFor("AU", am = true).contains("2GB"))
        assertTrue(extraQueriesFor("AU", am = true).contains("ABC Sydney"))
        assertTrue(extraQueriesFor("AU", am = true).contains("ABC Radio Sydney"))
        assertTrue(extraQueriesFor("JP", am = true).contains("NHK AM"))
        assertTrue(extraQueriesFor("JP", am = true).contains("NHK Radio 1"))
        assertTrue(extraQueriesFor("US", am = true).isEmpty())
        assertTrue(extraQueriesFor("IE", am = true).isEmpty())
    }

    @Test
    fun amRadioBrowserPoolIsParsedKhzNotFmLeftovers() {
        assertEquals(810, parseAmKhz("810 KSFO", "US"))
        assertEquals(909, parseAmKhz("BBC Radio 5 Live 909 AM", "GB"))
        assertEquals(1089, parseAmKhz("Talksport 1089", "GB"))
        assertEquals(1089, parseAmKhz("talkSPORT 1089", "GB"))
        assertNull(parseAmKhz("909 BBC Radio 5 Live (Sports Extra)", "GB"))
        assertNull(parseAmKhz("BBC Radio 5 Live Sports Extra 909", "GB"))
        assertFalse(amMwBrandIsSibling("talkSPORT 1089"))
        assertTrue(amMwBrandIsSibling("909 BBC Radio 5 Live (Sports Extra)"))
        assertEquals(1152, parseAmKhz("LBC 1152", "GB"))
        assertEquals(680, parseAmKhz("CJOB 680 Winnipeg, MB", "CA"))
        assertEquals(680, parseAmKhz("CFTR \"City News 680\" Toronto, ON", "CA"))
        assertTrue(amKeepUnparsedMwBrand("talkSPORT"))
        assertTrue(amKeepUnparsedMwBrand("BBC Radio 5 Live (128k)"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1 (128k)"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1 JOAK"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1 Tokyo"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1 Tokyo JONK"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1 JONK web"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1 JONKAM"))
        assertTrue(amKeepUnparsedMwBrand("NHK Radio 1 JONK-AM"))
        assertTrue(amKeepUnparsedMwBrand("NHK AM"))
        assertTrue(amKeepUnparsedMwBrand("NHK AM Tokyo"))
        assertFalse(amKeepUnparsedMwBrand("NHK Radio 1 Nagano"))
        assertFalse(amKeepUnparsedMwBrand("NHK WORLD RADIO"))
        assertFalse(amKeepUnparsedMwBrand("NHK-FM"))
        assertFalse(amKeepUnparsedMwBrand("NHK AMATEUR"))
        assertFalse(amKeepUnparsedMwBrand("talkSPORT 2"))
        assertFalse(amKeepUnparsedMwBrand("talkSPORT 2", "talkSPORT"))
        assertFalse(amKeepUnparsedMwBrand("talkSPORT (2)"))
        assertFalse(amKeepUnparsedMwBrand("BBC Radio 5 Live Sports Extra"))
        assertFalse(amKeepUnparsedMwBrand("BBC Radio 5 Live (Sports Extra)"))
        assertFalse(amKeepUnparsedMwBrand("LBC London"))
        assertFalse(amKeepUnparsedMwBrand("SomaFM Groove Salad"))
        assertTrue(amCompleteCallTokens("1370 AM / WXXI-FM").contains("WXXI"))
        assertTrue(amCompleteCallTokens("WXXIFM 1370 AM").contains("WXXI"))
        assertFalse(amCompleteCallTokens("1370 kHz").contains("KHZ"))
        assertNull(parseAmKhz("FluxFM", "DE"))
        assertNull(parseAmKhz("SomaFM Groove Salad", "US"))
        assertNull(parseAmKhz("Internet Radio", "US"))
        assertEquals(RadioBrowserClient.AM_DIAL_CAP, radioBrowserDialCap("US", am = true))
    }

    @Test
    fun gbAmStillMergesNationalsViaExtraQueries() {
        assertTrue(
            shouldAbsorbCountryPool(
                state = "Greater London",
                extraQueries = extraQueriesFor("GB", am = true).isNotEmpty(),
                streamableCount = 500,
                dialCap = RadioBrowserClient.AM_DIAL_CAP,
                stepMhz = 9.0,
                thinGrid = true,
            ),
        )
    }

    @Test
    fun amPoolFetchesTaggedThenUntaggedWithBoundedConcurrency() {
        val am = radioBrowserPoolFetches(am = true)
        assertEquals(
            listOf(
                RadioBrowserPoolFetch(httpsOnly = true, tag = "mw"),
                RadioBrowserPoolFetch(httpsOnly = false, tag = "mw"),
                RadioBrowserPoolFetch(httpsOnly = true, tag = "am"),
                RadioBrowserPoolFetch(httpsOnly = false, tag = "am"),
                RadioBrowserPoolFetch(httpsOnly = true, tag = null),
                RadioBrowserPoolFetch(httpsOnly = false, tag = null),
            ),
            am,
        )
        val fm = radioBrowserPoolFetches(am = false)
        assertEquals(
            listOf(
                RadioBrowserPoolFetch(httpsOnly = true, tag = null),
                RadioBrowserPoolFetch(httpsOnly = false, tag = null),
            ),
            fm,
        )
        assertEquals(4, RADIO_BROWSER_POOL_FETCH_CONCURRENCY)
        assertTrue(RADIO_BROWSER_POOL_FETCH_CONCURRENCY < am.size)
    }

    @Test
    fun amRadioBrowserSearchUsesExactMwAndAmTags() {
        assertEquals(listOf("mw", "am"), AM_RADIO_BROWSER_TAGS)
        val mw = radioBrowserSearchParams("GB", "England", 400, httpsOnly = true, tag = "mw")
        assertTrue(mw.contains("tag=mw"))
        assertTrue(mw.contains("tagExact=true"))
        assertTrue(mw.contains("countrycode=GB"))
        val am = radioBrowserSearchParams("CA", null, 400, httpsOnly = false, tag = "am")
        assertTrue(am.contains("tag=am"))
        assertTrue(am.contains("tagExact=true"))
        assertFalse(am.contains("is_https=true"))
        val fm = radioBrowserSearchParams("US", "California", 400, httpsOnly = true)
        assertFalse(fm.contains("tag="))
        assertFalse(fm.contains("tagExact"))
        assertTrue(fm.contains("is_https=true"))
    }
}
