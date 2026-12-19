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
}
