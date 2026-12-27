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
    fun unknownHttpIsDropped() {
        assertNull(normalizeStreamUrl("http://random-icecast.example/stream"))
        assertNull(normalizeStreamUrl("icecast://nope"))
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
    fun parseAmKhzUsesRegionStepsAndContext() {
        assertEquals(810, parseAmKhz("810 KSFO", "US"))
        assertEquals(1010, parseAmKhz("1010 WINS", "US"))
        assertEquals(720, parseAmKhz("WDR 720 AM", "DE"))
        assertEquals(909, parseAmKhz("BBC Radio 5 Live 909 AM", "GB"))
        assertEquals(1152, parseAmKhz("LBC 1152 kHz", "GB"))
        assertNull(parseAmKhz("88.5 KQED", "US"))
        assertNull(parseAmKhz("94.9", "US"))
        assertNull(parseAmKhz("Live 105", "US"))
        assertNull(parseAmKhz("Internet Radio", "US"))
        assertNull(parseAmKhz("909 AM", "US"))
        assertNull(parseAmKhz("720", "DE"))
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
    fun amDialCapMatchesFineFmHeadroom() {
        assertEquals(RadioBrowserClient.AM_DIAL_CAP, radioBrowserDialCap("US", am = true))
        assertEquals(RadioBrowserClient.AM_DIAL_CAP, radioBrowserDialCap("GB", am = true))
        assertEquals(RadioBrowserClient.AM_DIAL_CAP, radioBrowserDialCap("DE", am = true))
        assertEquals(RadioBrowserClient.FINE_DIAL_CAP, radioBrowserDialCap("GB", am = false))
        assertEquals(RadioBrowserClient.DIAL_CAP, radioBrowserDialCap("US", am = false))
        assertEquals(220, RadioBrowserClient.AM_DIAL_CAP)
        assertEquals(RadioBrowserClient.FINE_DIAL_CAP, RadioBrowserClient.AM_DIAL_CAP)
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
    }

    @Test
    fun gbAmStillMergesNationalsViaExtraQueries() {
        assertTrue(
            shouldAbsorbCountryPool(
                state = "Greater London",
                extraQueries = extraQueriesFor("GB").isNotEmpty(),
                streamableCount = 500,
                dialCap = RadioBrowserClient.AM_DIAL_CAP,
                stepMhz = 9.0,
                thinGrid = true,
            ),
        )
    }
}
