package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    @Test
    fun fillEmptySlotsDoesNotPackAmLeftovers() {
        val grid = AM_US
        val leftover = Station("x", "Internet Radio", "https://example.com/live")
        val dial = LinkedHashMap<Int, Station>()
        DialAssembly.fillEmptySlots(dial, listOf(leftover), grid, lat = 37.77, lon = -122.42)
        assertTrue(dial.isEmpty())
        DialAssembly.fillEmptySlots(
            dial,
            listOf(leftover),
            DialGrid.US,
            lat = 37.77,
            lon = -122.42,
            packLeftovers = false,
        )
        assertTrue(dial.isEmpty())
    }

    @Test
    fun fillParsedAmKhzPlacesOnlyOnGridAndSkipsFmMhz() {
        val grid = AM_US
        val dial = LinkedHashMap<Int, Station>()
        val ksfo = Station("ksfo", "810 KSFO", "https://ksfo.example/live", frequency = 810.0)
        val fm = Station("kqed", "88.5 KQED", "https://kqed.example/live", frequency = 88.5)
        val noFreq = Station("web", "SomaFM", "https://soma.example/live")
        DialAssembly.fillParsedAmKhz(dial, listOf(ksfo, fm, noFreq), grid)
        val ch = exactChannelForKhz(grid, 810)!!
        assertEquals("810 KSFO", dial[ch]?.name)
        assertEquals(1, dial.size)
    }

    @Test
    fun genericAmDialPlacesParsedKhzOnly() {
        val leftover = Station("web", "FluxFM", "https://flux.example/live")
        val wdr = Station("wdr", "WDR 720 AM", "https://wdr.example/live", frequency = 720.0)
        val dial = DialAssembly.buildAmDial(
            rb = listOf(leftover, wdr),
            grid = AM_R1,
            lat = 50.94,
            lon = 6.96,
        )
        val ch = exactChannelForKhz(AM_R1, 720)!!
        assertEquals("WDR 720 AM", dial[ch]?.name)
        assertTrue(dial.values.none { it.name == "FluxFM" })
        assertEquals(1, dial.size)
    }

    @Test
    fun usAmLicenseesPlusParsedRbNoLeftoverPack() {
        val fcc = listOf(FccStation("KSFO", 810.0, 37.77, -122.42))
        val rb = listOf(
            Station("ksfo", "810 KSFO", "https://ksfo.example/live", frequency = 810.0),
            Station("web", "Internet Radio", "https://example.com/live"),
        )
        val dial = DialAssembly.buildAmDial(
            rb = rb,
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            fccAmStations = fcc,
        )
        val ch = exactChannelForKhz(AM_US, 810)!!
        assertEquals("KSFO", dial[ch]?.name)
        assertEquals("https://ksfo.example/live", dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun caAmLicenseesPlusParsedRbNoLeftoverPack() {
        val ised = listOf(OfcomStation("CFRB", 1010.0, 43.5047, -79.6303))
        val rb = listOf(
            Station("cfrb", "1010 CFRB", "https://cfrb.example/live", frequency = 1010.0),
            Station("web", "Internet Radio", "https://example.com/live"),
        )
        val dial = DialAssembly.buildAmDial(
            rb = rb,
            grid = AM_US,
            lat = 43.65,
            lon = -79.38,
            amLicenseStations = ised,
            countryCode = "CA",
        )
        val ch = exactChannelForKhz(AM_US, 1010)!!
        assertEquals("CFRB", dial[ch]?.name)
        assertEquals("https://cfrb.example/live", dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun gbAmLicenseesPlusParsedRbNoLeftoverPack() {
        val ofcom = listOf(OfcomStation("LBC", 1152.0, 51.51, -0.13))
        val rb = listOf(
            Station("lbc", "LBC 1152 AM", "https://lbc.example/live", frequency = 1152.0),
            Station("web", "Community Web", "https://web.example/live"),
        )
        val dial = DialAssembly.buildAmDial(
            rb = rb,
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        val ch = exactChannelForKhz(AM_R1, 1152)!!
        assertEquals("LBC", dial[ch]?.name)
        assertEquals("https://lbc.example/live", dial[ch]?.url)
        assertTrue(dial.values.none { it.name.contains("Community") })
        assertEquals(1, dial.size)
    }

    @Test
    fun jpAmLicenseesPlusParsedRbNoLeftoverPack() {
        val mic = listOf(OfcomStation("JOAK", 594.0, 36.0622, 139.6669))
        val rb = listOf(
            Station("joak", "JOAK 594 NHK Radio 1", "https://joak.example/live", frequency = 594.0),
            Station("web", "Internet Radio", "https://example.com/live"),
        )
        val dial = DialAssembly.buildAmDial(
            rb = rb,
            grid = AM_R1,
            lat = 35.68,
            lon = 139.69,
            amLicenseStations = mic,
            countryCode = "JP",
        )
        val ch = exactChannelForKhz(AM_R1, 594)!!
        assertEquals("JOAK", dial[ch]?.name)
        assertEquals("https://joak.example/live", dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun auAmLicenseesPlusParsedRbNoLeftoverPack() {
        val acma = listOf(OfcomStation("3AW", 693.0, -37.7986, 144.6164))
        val rb = listOf(
            Station("3aw", "3AW 693", "https://3aw.example/live", frequency = 693.0),
            Station("web", "Internet Radio", "https://example.com/live"),
        )
        val dial = DialAssembly.buildAmDial(
            rb = rb,
            grid = AM_R1,
            lat = -37.81,
            lon = 144.96,
            amLicenseStations = acma,
            countryCode = "AU",
        )
        val ch = exactChannelForKhz(AM_R1, 693)!!
        assertEquals("3AW", dial[ch]?.name)
        assertEquals("https://3aw.example/live", dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun majorMarketAmPinsAttachToFccWithoutLooseningTokens() {
        val fcc = listOf(
            FccStation("KJR", 950.0, 47.43, -122.47),
            FccStation("KCBS", 740.0, 38.14, -122.53),
            FccStation("WEPN", 1050.0, 40.78, -74.05),
            FccStation("KEAR", 610.0, 37.85, -122.30),
        )
        val catalog = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = "KJR\thttps://stream.revma.ihrhls.com/zc2577\tSportsRadio 93.3 KJR\n".toByteArray(),
            manual = (
                "KJR-AM\thttps://stream.revma.ihrhls.com/zc2565\tSportsRadio 950 KJR\n" +
                    "KCBS-AM\thttps://live.amperwave.net/direct/audacy-kcbsamaac-imc\tKCBS 740\n" +
                    "WEPN-AM\thttps://live.amperwave.net/direct/goodkarma-wepnamaac-ibc\tESPN 1050\n" +
                    "KEAR-AM\thttps://ais-sa3.cdnstream1.com/2639_64.aac\tFamily Radio 610\n"
                ).toByteArray(),
        )
        val dial = DialAssembly.buildAmDial(
            rb = listOf(Station("kjrg", "950 KJRG", "https://kjrg.example/live", frequency = 950.0)),
            grid = AM_US,
            lat = 47.61,
            lon = -122.33,
            countryCode = "US",
            fccAmStations = fcc,
            usStreamCatalog = catalog,
            radiusKm = 5000.0,
        )
        assertEquals("https://stream.revma.ihrhls.com/zc2565", dial[exactChannelForKhz(AM_US, 950)!!]?.url)
        assertEquals("SportsRadio 950 KJR", dial[exactChannelForKhz(AM_US, 950)!!]?.name)
        assertEquals("https://live.amperwave.net/direct/audacy-kcbsamaac-imc", dial[exactChannelForKhz(AM_US, 740)!!]?.url)
        assertEquals("https://live.amperwave.net/direct/goodkarma-wepnamaac-ibc", dial[exactChannelForKhz(AM_US, 1050)!!]?.url)
        assertEquals("https://ais-sa3.cdnstream1.com/2639_64.aac", dial[exactChannelForKhz(AM_US, 610)!!]?.url)
        assertTrue(dial.values.none { it.url.contains("kjrg.example") })
        assertTrue(dial.values.none { it.url.contains("zc2577") })
    }

    @Test
    fun cjobParsesOntoEmptyCanadianTickWithoutLeftoverPack() {
        val leftover = Station("web", "Internet Radio", "https://example.com/live")
        val cjob = Station("cjob", "CJOB 680 Winnipeg, MB", "https://cjob.example/live", frequency = 680.0)
        val dial = DialAssembly.buildAmDial(
            rb = listOf(leftover, cjob),
            grid = AM_US,
            lat = 49.90,
            lon = -97.14,
            countryCode = "CA",
        )
        val ch = exactChannelForKhz(AM_US, 680)!!
        assertEquals("CJOB 680 Winnipeg, MB", dial[ch]?.name)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun cityRadioDoesNotParseAsUsAm() {
        val city = Station("city", "810 City Radio", "https://example.com/city")
        val dial = DialAssembly.buildAmDial(
            rb = listOf(city),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
        )
        assertTrue(dial.isEmpty())
    }

    @Test
    fun usAmCatalogPinAttachesToFccLicensee() {
        val fcc = listOf(FccStation("KSFO", 810.0, 37.77, -122.42))
        val catalog = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = null,
            manual = "KSFO-AM\thttps://ksfo.example/iheart\tKSFO\n".toByteArray(),
        )
        val dial = DialAssembly.buildAmDial(
            rb = emptyList(),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            fccAmStations = fcc,
            usStreamCatalog = catalog,
        )
        val ch = exactChannelForKhz(AM_US, 810)!!
        assertEquals("KSFO", dial[ch]?.name)
        assertEquals("https://ksfo.example/iheart", dial[ch]?.url)
        assertEquals(810, dial[ch]?.frequencyKhz)
    }

    @Test
    fun hyphenatedCanadianCallsAttachRbWithoutSplittingTheDigit() {
        val grid = AM_US
        val cbkf1 = exactChannelForKhz(grid, 690)!!
        val ch860 = exactChannelForKhz(grid, 860)!!
        val cbon12 = exactChannelForKhz(grid, 1090)!!
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("cbkf1", "CBKF-1 690 AM", "https://cbkf1.example/live", frequency = 690.0),
                Station("cbkf2", "CBKF-2 860 AM", "https://cbkf2.example/live", frequency = 860.0),
                Station("cksb2", "CKSB-2 860 AM", "https://cksb2.example/live", frequency = 860.0),
                Station("cbon12", "CBON-12 1090 AM", "https://cbon12.example/live", frequency = 1090.0),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = grid,
            lat = 49.87,
            lon = -106.47,
            amLicenseStations = listOf(
                OfcomStation("CBKF-1", 690.0, 49.8711, -106.4728),
                OfcomStation("CBKF-2", 860.0, 52.2500, -106.6600),
                OfcomStation("CKSB-2", 860.0, 50.4467, -101.2931),
                OfcomStation("CBON-12", 1090.0, 46.3136, -78.7214),
            ),
            countryCode = "CA",
            radiusKm = 5000.0,
        )
        assertEquals("https://cbkf1.example/live", dial[cbkf1]?.url)
        assertEquals("CBKF-1", dial[cbkf1]?.name)
        assertEquals("https://cbkf2.example/live", dial[ch860]?.url)
        assertEquals("CBKF-2", dial[ch860]?.name)
        assertEquals("https://cbon12.example/live", dial[cbon12]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        val far = DialAssembly.buildAmDial(
            rb = listOf(
                Station("cksb2", "CKSB-2 860 AM", "https://cksb2.example/live", frequency = 860.0),
            ),
            grid = grid,
            lat = 50.45,
            lon = -101.29,
            amLicenseStations = listOf(OfcomStation("CKSB-2", 860.0, 50.4467, -101.2931)),
            countryCode = "CA",
        )
        assertEquals("https://cksb2.example/live", far[ch860]?.url)
        assertEquals("CKSB-2", far[ch860]?.name)
    }

    @Test
    fun hyphenBetweenCallAndFrequencyStillAttachesRb() {
        val grid = AM_US
        val cfrbCh = exactChannelForKhz(grid, 1010)!!
        val kjrCh = exactChannelForKhz(grid, 950)!!
        val ca = DialAssembly.buildAmDial(
            rb = listOf(
                Station("cfrb", "CFRB-1010 AM", "https://cfrb.example/hyphen", frequency = 1010.0),
            ),
            grid = grid,
            lat = 43.65,
            lon = -79.38,
            amLicenseStations = listOf(OfcomStation("CFRB", 1010.0, 43.5047, -79.6303)),
            countryCode = "CA",
        )
        assertEquals("https://cfrb.example/hyphen", ca[cfrbCh]?.url)
        assertEquals("CFRB", ca[cfrbCh]?.name)

        val kjr = Station(
            uuid = "KJR",
            name = "KJR",
            url = "",
            callSign = "KJR",
            frequency = 950.0,
            frequencyKhz = 950,
        )
        val kjrDial = linkedMapOf(kjrCh to kjr)
        DialAssembly.fillParsedAmKhz(
            kjrDial,
            listOf(Station("kjr-hy", "950-KJR AM", "https://kjr.example/hyphen", frequency = 950.0)),
            grid,
        )
        assertEquals("https://kjr.example/hyphen", kjrDial[kjrCh]?.url)
        assertEquals("KJR", kjrDial[kjrCh]?.name)
    }

    @Test
    fun leftoverHyphenNumberedCall() {
        assertEquals(690, parseAmKhz("CBKF-1-690 AM", "CA"))
        assertEquals(690, parseAmKhz("690-CBKF-1 AM", "CA"))
        assertTrue(amBrandNameAffinity("CBKF-1", "CBKF-1-690 AM"))
        assertTrue(amBrandNameAffinity("CBKF-1", "690-CBKF-1 AM"))

        val grid = AM_US
        val ch = exactChannelForKhz(grid, 690)!!
        val licensee = Station(
            uuid = "CBKF-1",
            name = "CBKF-1",
            url = "",
            frequency = 690.0,
            frequencyKhz = 690,
        )
        val glued = linkedMapOf(ch to licensee)
        DialAssembly.fillParsedAmKhz(
            glued,
            listOf(Station("cbkf1a", "CBKF-1-690 AM", "https://cbkf1.example/glued", frequency = 690.0)),
            grid,
        )
        assertEquals("https://cbkf1.example/glued", glued[ch]?.url)
        assertEquals("CBKF-1", glued[ch]?.name)

        val prefixed = linkedMapOf(ch to licensee.copy(url = ""))
        DialAssembly.fillParsedAmKhz(
            prefixed,
            listOf(Station("cbkf1b", "690-CBKF-1 AM", "https://cbkf1.example/prefixed", frequency = 690.0)),
            grid,
        )
        assertEquals("https://cbkf1.example/prefixed", prefixed[ch]?.url)
        assertEquals("CBKF-1", prefixed[ch]?.name)
    }

    @Test
    fun fillParsedAmKhzRequiresCallAffinityBeforeAttachingStream() {
        val grid = AM_US
        val ch = exactChannelForKhz(grid, 810)!!
        val ksfo = Station(
            uuid = "KSFO",
            name = "KSFO",
            url = "",
            callSign = "KSFO",
            frequency = 810.0,
            frequencyKhz = 810,
        )
        val wgy = Station("wgy", "810 WGY", "https://wgy.example/live", frequency = 810.0)
        val ksfoStream = Station("ksfo-rb", "810 KSFO", "https://ksfo.example/live", frequency = 810.0)
        val dial = linkedMapOf(ch to ksfo)
        DialAssembly.fillParsedAmKhz(dial, listOf(wgy), grid)
        assertEquals("", dial[ch]?.url)
        DialAssembly.fillParsedAmKhz(dial, listOf(ksfoStream), grid)
        assertEquals("https://ksfo.example/live", dial[ch]?.url)
        assertEquals("KSFO", dial[ch]?.name)
    }

    @Test
    fun fillParsedAmKhzRequiresCompleteCallTokens() {
        val grid = AM_US
        val kjrCh = exactChannelForKhz(grid, 950)!!
        val wolCh = exactChannelForKhz(grid, 1450)!!
        val kjr = Station(
            uuid = "KJR",
            name = "KJR",
            url = "",
            callSign = "KJR",
            frequency = 950.0,
            frequencyKhz = 950,
        )
        val wol = Station(
            uuid = "WOL",
            name = "WOL",
            url = "",
            callSign = "WOL",
            frequency = 1450.0,
            frequencyKhz = 1450,
        )
        val kjrDial = linkedMapOf(kjrCh to kjr)
        DialAssembly.fillParsedAmKhz(
            kjrDial,
            listOf(Station("kjrg", "950 KJRG", "https://kjrg.example/live", frequency = 950.0)),
            grid,
        )
        assertEquals("", kjrDial[kjrCh]?.url)
        DialAssembly.fillParsedAmKhz(
            kjrDial,
            listOf(Station("kjr-rb", "950 KJR", "https://kjr.example/live", frequency = 950.0)),
            grid,
        )
        assertEquals("https://kjr.example/live", kjrDial[kjrCh]?.url)

        val kjrAm = linkedMapOf(kjrCh to kjr.copy(url = ""))
        DialAssembly.fillParsedAmKhz(
            kjrAm,
            listOf(Station("kjr-am", "KJR-AM 950", "https://kjr.example/am", frequency = 950.0)),
            grid,
        )
        assertEquals("https://kjr.example/am", kjrAm[kjrCh]?.url)

        val wolDial = linkedMapOf(wolCh to wol)
        DialAssembly.fillParsedAmKhz(
            wolDial,
            listOf(Station("woly", "1450 WOLY", "https://woly.example/live", frequency = 1450.0)),
            grid,
        )
        assertEquals("", wolDial[wolCh]?.url)
        DialAssembly.fillParsedAmKhz(
            wolDial,
            listOf(Station("wol-rb", "1450 WOL", "https://wol.example/live", frequency = 1450.0)),
            grid,
        )
        assertEquals("https://wol.example/live", wolDial[wolCh]?.url)
    }

    @Test
    fun parsedAmKhzDoesNotSnapNineKhzOntoTenKhzGrid() {
        val grid = AM_US
        val dial = LinkedHashMap<Int, Station>()
        val r1 = Station("five", "BBC Radio 5 Live 909 AM", "https://bbc.example/5", frequency = 909.0)
        DialAssembly.fillParsedAmKhz(dial, listOf(r1), grid)
        assertTrue(dial.isEmpty())
    }

    @Test
    fun uniqueOnChannelAttachesLeftoverUsTickWhenRowNamesNoOtherCall() {
        val grid = AM_US
        val ch = exactChannelForKhz(grid, 1370)!!
        val wlid = Station(
            uuid = "WLID",
            name = "WLID",
            url = "",
            callSign = "WLID",
            frequency = 1370.0,
            frequencyKhz = 1370,
        )
        val dial = linkedMapOf(ch to wlid)
        DialAssembly.fillParsedAmKhz(
            dial,
            listOf(Station("patch", "1370 AM Patchogue", "https://wlid.example/live", frequency = 1370.0)),
            grid,
        )
        assertEquals("https://wlid.example/live", dial[ch]?.url)
        assertEquals("WLID", dial[ch]?.name)
        assertEquals("WLID", dial[ch]?.callSign)
    }

    @Test
    fun uniqueOnChannelAttachesKhzUnitTitleAndRefusesFmSuffixedCall() {
        val grid = AM_US
        val ch = exactChannelForKhz(grid, 1370)!!
        val wlid = Station(
            uuid = "WLID",
            name = "WLID",
            url = "",
            callSign = "WLID",
            frequency = 1370.0,
            frequencyKhz = 1370,
        )
        val khzDial = linkedMapOf(ch to wlid)
        DialAssembly.fillParsedAmKhz(
            khzDial,
            listOf(Station("khz", "1370 kHz", "https://wlid.example/khz", frequency = 1370.0)),
            grid,
        )
        assertEquals("https://wlid.example/khz", khzDial[ch]?.url)

        val fmDial = linkedMapOf(ch to wlid.copy(url = ""))
        DialAssembly.fillParsedAmKhz(
            fmDial,
            listOf(Station("wxxifm", "1370 AM / WXXI-FM", "https://wxxi.example/fm", frequency = 1370.0)),
            grid,
        )
        assertEquals("", fmDial[ch]?.url)

        val compactDial = linkedMapOf(ch to wlid.copy(url = ""))
        DialAssembly.fillParsedAmKhz(
            compactDial,
            listOf(Station("wxxifm2", "WXXIFM 1370 AM", "https://wxxi.example/compact", frequency = 1370.0)),
            grid,
        )
        assertEquals("", compactDial[ch]?.url)
    }

    @Test
    fun uniqueOnChannelRefusesCoChannelRowThatNamesAnotherCall() {
        val grid = AM_US
        val wlidCh = exactChannelForKhz(grid, 1370)!!
        val wgchCh = exactChannelForKhz(grid, 1490)!!
        val wlid = Station(
            uuid = "WLID",
            name = "WLID",
            url = "",
            callSign = "WLID",
            frequency = 1370.0,
            frequencyKhz = 1370,
        )
        val wgch = Station(
            uuid = "WGCH",
            name = "WGCH",
            url = "",
            callSign = "WGCH",
            frequency = 1490.0,
            frequencyKhz = 1490,
        )
        val wlidDial = linkedMapOf(wlidCh to wlid)
        DialAssembly.fillParsedAmKhz(
            wlidDial,
            listOf(Station("wxxi", "WXXI 1370 AM", "https://wxxi.example/live", frequency = 1370.0)),
            grid,
        )
        assertEquals("", wlidDial[wlidCh]?.url)
        assertEquals("WLID", wlidDial[wlidCh]?.name)

        val wgchDial = linkedMapOf(wgchCh to wgch)
        DialAssembly.fillParsedAmKhz(
            wgchDial,
            listOf(Station("wbta", "WBTA 1490 AM", "https://wbta.example/live", frequency = 1490.0)),
            grid,
        )
        assertEquals("", wgchDial[wgchCh]?.url)
        assertEquals("WGCH", wgchDial[wgchCh]?.name)
    }

    @Test
    fun completeTokenStillWinsBeforeUniqueOnChannel() {
        val grid = AM_US
        val ch = exactChannelForKhz(grid, 1490)!!
        val wgch = Station(
            uuid = "WGCH",
            name = "WGCH",
            url = "",
            callSign = "WGCH",
            frequency = 1490.0,
            frequencyKhz = 1490,
        )
        val dial = linkedMapOf(ch to wgch)
        DialAssembly.fillParsedAmKhz(
            dial,
            listOf(
                Station("wbta", "WBTA 1490 AM", "https://wbta.example/live", frequency = 1490.0),
                Station("wgch", "WGCH 1490 AM", "https://listen.warpradio.com:8005/WGCH", frequency = 1490.0),
            ),
            grid,
        )
        assertEquals("https://listen.warpradio.com:8005/WGCH", dial[ch]?.url)
        assertEquals("WGCH", dial[ch]?.name)
    }

    @Test
    fun uniqueOnChannelDoesNotAttachWhenTwoBrandRowsShareTheChannel() {
        val grid = AM_US
        val ch = exactChannelForKhz(grid, 1370)!!
        val wlid = Station(
            uuid = "WLID",
            name = "WLID",
            url = "",
            callSign = "WLID",
            frequency = 1370.0,
            frequencyKhz = 1370,
        )
        val dial = linkedMapOf(ch to wlid)
        DialAssembly.fillParsedAmKhz(
            dial,
            listOf(
                Station("a", "1370 AM Patchogue", "https://a.example/live", frequency = 1370.0),
                Station("b", "1370 AM Long Island", "https://b.example/live", frequency = 1370.0),
            ),
            grid,
        )
        assertEquals("", dial[ch]?.url)
    }

    @Test
    fun uniqueOnChannelStillRefusesKjrgForKjr() {
        val grid = AM_US
        val ch = exactChannelForKhz(grid, 950)!!
        val kjr = Station(
            uuid = "KJR",
            name = "KJR",
            url = "",
            callSign = "KJR",
            frequency = 950.0,
            frequencyKhz = 950,
        )
        val dial = linkedMapOf(ch to kjr)
        DialAssembly.fillParsedAmKhz(
            dial,
            listOf(Station("kjrg", "950 KJRG", "https://kjrg.example/live", frequency = 950.0)),
            grid,
        )
        assertEquals("", dial[ch]?.url)
    }

    @Test
    fun uniqueOnChannelDoesNotLeftoverPackEmptyAmTicks() {
        val grid = AM_US
        val dial = LinkedHashMap<Int, Station>()
        DialAssembly.fillParsedAmKhz(
            dial,
            listOf(
                Station("web", "Internet Radio", "https://example.com/live"),
                Station("talk", "talkSPORT", "https://radio.talksport.com/stream"),
            ),
            grid,
        )
        assertTrue(dial.isEmpty())
    }

    @Test
    fun httpIcecastAmAttachesWithoutLeftoverPack() {
        val fcc = listOf(FccStation("KEST", 1450.0, 37.78, -122.42))
        val kestUrl = "http://radiokest.serverroom.us:6670/stream.mp3"
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("kest", "KEST 1450 AM", kestUrl, frequency = 1450.0),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            fccAmStations = fcc,
        )
        val ch = exactChannelForKhz(AM_US, 1450)!!
        assertEquals("KEST", dial[ch]?.name)
        assertEquals(kestUrl, dial[ch]?.url)
        assertTrue(dial[ch]!!.hasStream)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun cjobLeanstreamHttpUpgradeAttachesOnCaOverlay() {
        val ised = listOf(OfcomStation("CJOB", 680.0, 49.90, -97.14))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station(
                    "cjob",
                    "CJOB 680 Winnipeg, MB",
                    "https://live.leanstream.co/CJOBAM-MP3",
                    frequency = 680.0,
                ),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_US,
            lat = 49.90,
            lon = -97.14,
            amLicenseStations = ised,
            countryCode = "CA",
        )
        val ch = exactChannelForKhz(AM_US, 680)!!
        assertEquals("CJOB", dial[ch]?.name)
        assertEquals("https://live.leanstream.co/CJOBAM-MP3", dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
    }

    @Test
    fun lbcMusicradioHttpUpgradeAttachesOnGbOverlay() {
        val ofcom = listOf(OfcomStation("LBC", 1152.0, 51.51, -0.13))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("lbc", "LBC 1152", "https://media-ice.musicradio.com/LBC1152", frequency = 1152.0),
                Station("web", "Community Web", "https://web.example/live"),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        val ch = exactChannelForKhz(AM_R1, 1152)!!
        assertEquals("LBC", dial[ch]?.name)
        assertEquals("https://media-ice.musicradio.com/LBC1152", dial[ch]?.url)
        assertTrue(dial.values.none { it.name.contains("Community") })
    }


    @Test
    fun emptyFccDumpKeepsLastSnapshotHolesExplicit() {
        val snapshot = mapOf(
            fccSnapshot("KSFO", 810, 37.77, -122.42),
            fccSnapshot("KIQI", 1010, 37.75, -122.50),
        )
        val leftover = Station("web", "Internet Radio", "https://example.com/live")
        val dial = DialAssembly.buildAmDial(
            rb = listOf(leftover),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            fccAmStations = emptyList(),
            lastAmSnapshot = snapshot,
        )
        assertEquals("KSFO", dial[exactChannelForKhz(AM_US, 810)!!]?.callSign)
        assertEquals("", dial[exactChannelForKhz(AM_US, 810)!!]?.url)
        assertEquals("KIQI", dial[exactChannelForKhz(AM_US, 1010)!!]?.callSign)
        assertEquals("", dial[exactChannelForKhz(AM_US, 1010)!!]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(2, dial.size)
    }

    @Test
    fun emptyFccDumpSnapshotStillAttachesTokenAndUniqueOnChannel() {
        val snapshot = mapOf(
            fccSnapshot("KSFO", 810, 37.77, -122.42),
            fccSnapshot("WLID", 1370, 40.76, -73.00),
        )
        val token = DialAssembly.buildAmDial(
            rb = listOf(Station("ksfo", "810 KSFO", "https://ksfo.example/live", frequency = 810.0)),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            lastAmSnapshot = snapshot,
        )
        assertEquals("https://ksfo.example/live", token[exactChannelForKhz(AM_US, 810)!!]?.url)
        assertEquals("KSFO", token[exactChannelForKhz(AM_US, 810)!!]?.name)

        val unique = DialAssembly.buildAmDial(
            rb = listOf(
                Station("patch", "1370 AM Patchogue", "https://wlid.example/live", frequency = 1370.0),
            ),
            grid = AM_US,
            lat = 40.76,
            lon = -73.00,
            countryCode = "US",
            lastAmSnapshot = snapshot,
        )
        assertEquals("https://wlid.example/live", unique[exactChannelForKhz(AM_US, 1370)!!]?.url)
        assertEquals("WLID", unique[exactChannelForKhz(AM_US, 1370)!!]?.callSign)
    }

    @Test
    fun emptyFccDumpSnapshotDropsFarCityAndIgnoresWhenFccPresent() {
        val sf = mapOf(fccSnapshot("KSFO", 810, 37.77, -122.42))
        val nyc = DialAssembly.buildAmDial(
            rb = emptyList(),
            grid = AM_US,
            lat = 40.71,
            lon = -74.01,
            countryCode = "US",
            lastAmSnapshot = sf,
        )
        assertTrue(nyc.isEmpty())

        val fcc = listOf(FccStation("KSFO", 810.0, 37.77, -122.42))
        val stale = mapOf(fccSnapshot("KGO", 810, 37.44, -121.98))
        val live = DialAssembly.buildAmDial(
            rb = emptyList(),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            fccAmStations = fcc,
            lastAmSnapshot = stale,
        )
        assertEquals("KSFO", live[exactChannelForKhz(AM_US, 810)!!]?.callSign)
        assertTrue(live.values.none { it.callSign == "KGO" })
    }

    @Test
    fun emptyFccDumpWithoutSnapshotStaysRadioBrowserOnly() {
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("ksfo", "810 KSFO", "https://ksfo.example/live", frequency = 810.0),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
        )
        assertEquals("810 KSFO", dial[exactChannelForKhz(AM_US, 810)!!]?.name)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun emptyFccDumpDoesNotSeedCaOrGbFromUsSnapshot() {
        val us = mapOf(fccSnapshot("KSFO", 810, 37.77, -122.42))
        val ca = DialAssembly.buildAmDial(
            rb = emptyList(),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "CA",
            lastAmSnapshot = us,
        )
        assertTrue(ca.isEmpty())
        assertTrue(!usesUsFccAmSnapshot("CA"))
        assertTrue(!usesUsFccAmSnapshot("GB"))
        assertTrue(usesUsFccAmSnapshot("US"))
        assertTrue(usesUsFccAmSnapshot(null))
        assertTrue(usFccAmSnapshotToReuse("US", us).isNotEmpty())
        assertTrue(usFccAmSnapshotToReuse(null, us).isNotEmpty())
        assertTrue(usFccAmSnapshotToReuse("CA", us).isEmpty())
        assertTrue(usFccAmSnapshotToReuse("GB", us).isEmpty())
    }

    @Test
    fun emptyFccDumpSnapshotAppliesBundledOverrideWhenRbEmpty() {
        val snapshot = mapOf(fccSnapshot("KSFO", 810, 37.77, -122.42))
        val catalog = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = null,
            manual = "KSFO-AM\thttps://ksfo.example/iheart\tKSFO\n".toByteArray(),
        )
        val dial = DialAssembly.buildAmDial(
            rb = emptyList(),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            lastAmSnapshot = snapshot,
            usStreamCatalog = catalog,
        )
        val ch = exactChannelForKhz(AM_US, 810)!!
        assertEquals("https://ksfo.example/iheart", dial[ch]?.url)
        assertEquals("KSFO", dial[ch]?.name)
        assertEquals("KSFO", dial[ch]?.callSign)
        assertTrue(isBundledAmOverride(dial[ch]!!))
    }

    @Test
    fun emptyFccDumpSnapshotRefreshesCachedUrlUnlessBundledOverride() {
        val stale = mapOf(
            fccSnapshot("KSFO", 810, 37.77, -122.42, url = "https://ksfo.example/old"),
        )
        val fresh = DialAssembly.buildAmDial(
            rb = listOf(Station("ksfo", "810 KSFO", "https://ksfo.example/live", frequency = 810.0)),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            lastAmSnapshot = stale,
        )
        assertEquals("https://ksfo.example/live", fresh[exactChannelForKhz(AM_US, 810)!!]?.url)

        val catalog = UsStreamCatalog.from(
            radioGarden = null,
            triton = null,
            npr = null,
            audacy = null,
            iheart = null,
            manual = "KSFO-AM\thttps://ksfo.example/iheart\tKSFO\n".toByteArray(),
        )
        val leftover = Station("web", "Internet Radio", "https://example.com/live")
        val pinned = DialAssembly.buildAmDial(
            rb = listOf(
                leftover,
                Station("ksfo", "810 KSFO", "https://ksfo.example/live", frequency = 810.0),
            ),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            lastAmSnapshot = stale,
            usStreamCatalog = catalog,
        )
        assertEquals("https://ksfo.example/iheart", pinned[exactChannelForKhz(AM_US, 810)!!]?.url)
        assertTrue(isBundledAmOverride(pinned[exactChannelForKhz(AM_US, 810)!!]!!))
        assertTrue(pinned.values.none { it.name == "Internet Radio" })
    }

    @Test
    fun emptyFccDumpSnapshotKeepsFirstMatchingStreamUrl() {
        val stale = mapOf(
            fccSnapshot("KSFO", 810, 37.77, -122.42, url = "https://ksfo.example/old"),
        )
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("ksfo-near", "810 KSFO", "https://ksfo.example/first", frequency = 810.0),
                Station("ksfo-far", "KSFO 810 AM", "https://ksfo.example/last", frequency = 810.0),
            ),
            grid = AM_US,
            lat = 37.77,
            lon = -122.42,
            countryCode = "US",
            lastAmSnapshot = stale,
        )
        val ch = exactChannelForKhz(AM_US, 810)!!
        assertEquals("https://ksfo.example/first", dial[ch]?.url)
        assertEquals("ksfo-near", dial[ch]?.uuid)
        assertEquals("KSFO", dial[ch]?.callSign)
        assertTrue(dial.values.none { it.url == "https://ksfo.example/last" })
    }

    @Test
    fun overlayCftrCallInTitleAttachesWithoutUniqueFallback() {
        val ised = listOf(OfcomStation("CFTR", 680.0, 43.21, -79.61))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station(
                    "cftr",
                    "CFTR \"City News 680\" Toronto, ON",
                    "https://rogers-hls.leanstream.co/rogers/tor680.stream/playlist.m3u8",
                    frequency = 680.0,
                ),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_US,
            lat = 43.65,
            lon = -79.38,
            amLicenseStations = ised,
            countryCode = "CA",
        )
        val ch = exactChannelForKhz(AM_US, 680)!!
        assertEquals("CFTR", dial[ch]?.name)
        assertEquals("CFTR", dial[ch]?.callSign)
        assertEquals(
            "https://rogers-hls.leanstream.co/rogers/tor680.stream/playlist.m3u8",
            dial[ch]?.url,
        )
        assertTrue(dial.values.none { it.name == "Internet Radio" })
    }

    @Test
    fun overlayCfrbUniqueOnChannelAttachesNewsTalkTitle() {
        val ised = listOf(OfcomStation("CFRB", 1010.0, 43.50, -79.63))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("news", "News/Talk 1010", "https://cfrb.example/live", frequency = 1010.0),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_US,
            lat = 43.65,
            lon = -79.38,
            amLicenseStations = ised,
            countryCode = "CA",
        )
        val ch = exactChannelForKhz(AM_US, 1010)!!
        assertEquals("CFRB", dial[ch]?.name)
        assertEquals("https://cfrb.example/live", dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
    }

    @Test
    fun overlayBrandMatchRunsBeforeUniqueOnChannel() {
        val ofcom = listOf(OfcomStation("Talk Sport", 1089.0, 51.73, -0.18))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("generic", "1089 AM", "https://generic.example/1089", frequency = 1089.0),
                Station("talk", "talkSPORT", "https://radio.talksport.com/stream"),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        val ch = exactChannelForKhz(AM_R1, 1089)!!
        assertEquals("https://radio.talksport.com/stream", dial[ch]?.url)
        assertEquals("Talk Sport", dial[ch]?.name)
    }

    @Test
    fun overlayTalkSportAttachesUnparsedMwBrand() {
        val ofcom = listOf(OfcomStation("Talk Sport", 1089.0, 51.73, -0.18))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("talk", "talkSPORT", "https://radio.talksport.com/stream"),
                Station("web", "Community Web", "https://web.example/live"),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        val ch = exactChannelForKhz(AM_R1, 1089)!!
        assertEquals("Talk Sport", dial[ch]?.name)
        assertEquals("https://radio.talksport.com/stream", dial[ch]?.url)
        assertTrue(dial.values.none { it.name.contains("Community") })
        assertEquals(1, dial.size)
    }

    @Test
    fun overlayBbcFiveLiveAttachesUnparsedMwBrand() {
        val ofcom = listOf(OfcomStation("BBC Radio 5 live", 909.0, 51.73, -0.18))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("five", "BBC Radio 5 Live (128k)", "https://as-hls-ww-live.akamaized.net/five"),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        val ch = exactChannelForKhz(AM_R1, 909)!!
        assertEquals("BBC Radio 5 live", dial[ch]?.name)
        assertEquals("https://as-hls-ww-live.akamaized.net/five", dial[ch]?.url)
    }

    @Test
    fun overlayLycaGoldParsesOnGridKhz() {
        val ofcom = listOf(OfcomStation("Lyca Gold", 1035.0, 51.50, -0.36))
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("lyca", "Lyca Gold 1035", "https://listen-lycaradio.sharp-stream.com/1035.mp3", frequency = 1035.0),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        val ch = exactChannelForKhz(AM_R1, 1035)!!
        assertEquals("Lyca Gold", dial[ch]?.name)
        assertEquals("https://listen-lycaradio.sharp-stream.com/1035.mp3", dial[ch]?.url)
    }

    @Test
    fun overlayCallSignIsCaJpAu() {
        assertEquals("CFRB", amOverlayCallSign("CFRB", "CA"))
        assertEquals("JOAK", amOverlayCallSign("JOAK", "JP"))
        assertEquals("2GB", amOverlayCallSign("2GB", "AU"))
        assertEquals(null, amOverlayCallSign("Talk Sport", "GB"))
        assertEquals(null, amOverlayCallSign("KSFO", "US"))
        assertFalse(amUniqueOnChannelMayAttach(
            Station("WLID", "WLID", "", callSign = "WLID", frequencyKhz = 1370),
            Station("wxxi", "WXXI 1370 AM", "https://wxxi.example/live", frequency = 1370.0),
        ))
        assertTrue(amUniqueOnChannelMayAttach(
            Station("WLID", "WLID", "", callSign = "WLID", frequencyKhz = 1370),
            Station("patch", "1370 AM Patchogue", "https://wlid.example/live", frequency = 1370.0),
        ))
        assertFalse(amUniqueOnChannelMayAttach(
            Station("WLID", "WLID", "", callSign = "WLID", frequencyKhz = 1370),
            Station("wxxifm", "1370 AM / WXXI-FM", "https://wxxi.example/fm", frequency = 1370.0),
        ))
        assertFalse(amUniqueOnChannelMayAttach(
            Station("WLID", "WLID", "", callSign = "WLID", frequencyKhz = 1370),
            Station("wxxifm2", "WXXIFM 1370 AM", "https://wxxi.example/compact", frequency = 1370.0),
        ))
        assertTrue(amUniqueOnChannelMayAttach(
            Station("WLID", "WLID", "", callSign = "WLID", frequencyKhz = 1370),
            Station("khz", "1370 kHz", "https://wlid.example/khz", frequency = 1370.0),
        ))
        assertTrue(amJpRadio1Licensee(Station("JOAK", "JOAK", "", callSign = "JOAK")))
        assertTrue(amJpRadio1Licensee(Station("JOTG", "JOTG", "", callSign = "JOTG")))
        assertTrue(amJpRadio1Licensee(Station("JOFP", "JOFP", "", callSign = "JOFP")))
        assertFalse(amJpRadio1Licensee(Station("JOKR", "JOKR", "", callSign = "JOKR")))
        assertFalse(amJpRadio1Licensee(Station("JOAM", "JOAM", "", callSign = "JOAM")))
        assertTrue(amUnparsedNhkr1("NHK Radio 1"))
        assertTrue(amUnparsedNhkr1("NHK Radio 1 JOAK"))
        assertTrue(amUnparsedNhkr1("NHK Radio 1 Tokyo"))
        assertFalse(amUnparsedNhkr1("NHK WORLD RADIO"))
        assertFalse(amUnparsedNhkr1("talkSPORT"))
        val joak = Station("JOAK", "JOAK", "", callSign = "JOAK")
        val jonk = Station("JONK", "JONK", "", callSign = "JONK")
        val jokr = Station("JOKR", "JOKR", "", callSign = "JOKR")
        assertFalse(amNhkr1IdentifiesLicensee(joak, "NHK Radio 1"))
        assertFalse(amNhkr1IdentifiesLicensee(jonk, "NHK Radio 1"))
        assertTrue(amNhkr1IdentifiesLicensee(joak, "NHK Radio 1 JOAK"))
        assertFalse(amNhkr1IdentifiesLicensee(jonk, "NHK Radio 1 JOAK"))
        assertTrue(amNhkr1IdentifiesLicensee(joak, "NHK Radio 1 Tokyo"))
        assertFalse(amNhkr1IdentifiesLicensee(jonk, "NHK Radio 1 Tokyo"))
        assertFalse(amNhkr1IdentifiesLicensee(jokr, "NHK Radio 1 Tokyo"))
        assertTrue(amNhkr1IdentifiesLicensee(joak, "NHK Radio 1 Tokyo web"))
        assertTrue(amNhkr1IdentifiesLicensee(joak, "NHK Radio 1 Tokyo WEB"))
        val joqk = Station("JOQK", "JOQK", "", callSign = "JOQK")
        assertFalse(amNhkr1IdentifiesLicensee(jonk, "NHK Radio 1 JONK JOQK"))
        assertFalse(amNhkr1IdentifiesLicensee(joqk, "NHK Radio 1 JONK JOQK"))
        assertTrue(amNhkr1IdentifiesLicensee(jonk, "NHK Radio 1 JONK web"))
        assertFalse(amNhkr1IdentifiesLicensee(joak, "NHK Radio 1 JONK web"))
        assertFalse(amNhkr1IdentifiesLicensee(joak, "NHK Radio 1 Tokyo JONK"))
        assertTrue(amNhkr1IdentifiesLicensee(jonk, "NHK Radio 1 Tokyo JONK"))
        assertTrue(amNhkr1IdentifiesLicensee(jonk, "819 NHK Radio 1 JONK-AM"))
        assertTrue(amNhkr1IdentifiesLicensee(jonk, "819 NHK Radio 1 JONKAM"))
        assertEquals(setOf("JONK"), amNhkr1NamedJpCalls("819 NHK Radio 1 JONK-AM"))
        assertEquals(setOf("JOAM"), amNhkr1NamedJpCalls("NHK Radio 1 JOAM"))
        val jotg = Station("JOTG", "JOTG", "", callSign = "JOTG")
        assertTrue(amNhkr1IdentifiesLicensee(jotg, "963 NHK Radio 1 JOTG"))
        assertFalse(amNhkr1IdentifiesLicensee(joak, "963 NHK Radio 1 JOTG"))
        assertTrue(amNhkr1Row("1071 NHK AM Hiroshima"))
        assertTrue(amNhkr1IdentifiesLicensee(Station("JOFK", "JOFK", "", callSign = "JOFK"), "1071 NHK AM Hiroshima"))
        assertFalse(amNhkr1IdentifiesLicensee(Station("JOWM", "JOWM", "", callSign = "JOWM"), "1071 NHK AM Hiroshima"))
        assertTrue(
            amLicenseeMatchesRb(
                joak,
                Station("nhk", "NHK Radio 1 Tokyo", "https://nhk.example/tokyo", tags = "web"),
            ),
        )
        assertFalse(
            amLicenseeMatchesRb(
                jonk,
                Station("nhk", "NHK Radio 1 JONK", "https://nhk.example/jonk", tags = "JOQK"),
            ),
        )
        assertFalse(
            amLicenseeMatchesRb(
                joqk,
                Station("nhk", "NHK Radio 1 JONK", "https://nhk.example/jonk", tags = "JOQK"),
            ),
        )
        assertEquals("2BL", amMwBrandAliasCall("702 ABC Sydney"))
        assertEquals("2BL", amMwBrandAliasCall("ABC Radio Sydney 702"))
        assertEquals(null, amMwBrandAliasCall("ABC Classic 999"))
        val twobl = Station("2BL", "2BL", "", callSign = "2BL", frequencyKhz = 702)
        val sixkp = Station("6KP", "6KP", "", callSign = "6KP", frequencyKhz = 702)
        val abcSydney = Station("abc", "702 ABC Sydney", "https://abc.example/sydney", frequency = 702.0)
        assertTrue(amLicenseeMatchesRb(twobl, abcSydney))
        assertFalse(amLicenseeMatchesRb(sixkp, abcSydney))
        assertTrue(amUniqueOnChannelMayAttach(twobl, abcSydney))
        assertFalse(amUniqueOnChannelMayAttach(sixkp, abcSydney))
    }

    @Test
    fun jpJoakPinAttachesWithoutLeftoverPack() {
        val joakUrl = "https://simul2.drdi.st.nhk/live/3/joined/master.m3u8"
        val dial = DialAssembly.buildAmDial(
            rb = listOf(Station("web", "Internet Radio", "https://example.com/live")),
            grid = AM_R1,
            lat = 35.68,
            lon = 139.69,
            amLicenseStations = listOf(
                OfcomStation("JOAK", 594.0, 36.0622, 139.6669),
                OfcomStation("JOKR", 954.0, 35.8176, 139.6780),
            ),
            countryCode = "JP",
            pins = mapOf(
                StreamOverrides.matchKey("JOAK") to StreamOverride(joakUrl, "JOAK"),
            ),
        )
        val joakCh = exactChannelForKhz(AM_R1, 594)!!
        val jokrCh = exactChannelForKhz(AM_R1, 954)!!
        assertEquals("JOAK", dial[joakCh]?.name)
        assertEquals("JOAK", dial[joakCh]?.callSign)
        assertEquals(joakUrl, dial[joakCh]?.url)
        assertEquals("JOKR", dial[jokrCh]?.name)
        assertEquals("JOKR", dial[jokrCh]?.callSign)
        assertEquals("", dial[jokrCh]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(2, dial.size)
    }

    @Test
    fun jpNhkr1UnparsedStaysStaticUnlessCallOrRegion() {
        val generic = DialAssembly.buildAmDial(
            rb = listOf(
                Station("nhk", "NHK Radio 1", "https://nhk.example/r1"),
                Station("world", "NHK WORLD RADIO", "https://nhkworld.example/live"),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_R1,
            lat = 35.68,
            lon = 139.69,
            amLicenseStations = listOf(
                OfcomStation("JOAK", 594.0, 36.0622, 139.6669),
                OfcomStation("JONK", 819.0, 35.70, 139.70),
                OfcomStation("JOKR", 954.0, 35.8176, 139.6780),
            ),
            countryCode = "JP",
        )
        assertEquals("", generic[exactChannelForKhz(AM_R1, 594)!!]?.url)
        assertEquals("", generic[exactChannelForKhz(AM_R1, 819)!!]?.url)
        assertEquals("", generic[exactChannelForKhz(AM_R1, 954)!!]?.url)
        assertTrue(generic.values.none { it.name.contains("WORLD") })
        assertTrue(generic.values.none { it.name == "Internet Radio" })

        val named = DialAssembly.buildAmDial(
            rb = listOf(
                Station("nhk", "NHK Radio 1 JOAK", "https://nhk.example/joak"),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_R1,
            lat = 35.68,
            lon = 139.69,
            amLicenseStations = listOf(
                OfcomStation("JOAK", 594.0, 36.0622, 139.6669),
                OfcomStation("JONK", 819.0, 35.70, 139.70),
            ),
            countryCode = "JP",
        )
        assertEquals("https://nhk.example/joak", named[exactChannelForKhz(AM_R1, 594)!!]?.url)
        assertEquals("", named[exactChannelForKhz(AM_R1, 819)!!]?.url)

        val tokyo = DialAssembly.buildAmDial(
            rb = listOf(Station("nhk", "NHK Radio 1 Tokyo", "https://nhk.example/tokyo")),
            grid = AM_R1,
            lat = 35.68,
            lon = 139.69,
            amLicenseStations = listOf(
                OfcomStation("JOAK", 594.0, 36.0622, 139.6669),
                OfcomStation("JONK", 819.0, 35.70, 139.70),
            ),
            countryCode = "JP",
        )
        assertEquals("https://nhk.example/tokyo", tokyo[exactChannelForKhz(AM_R1, 594)!!]?.url)
        assertEquals("", tokyo[exactChannelForKhz(AM_R1, 819)!!]?.url)
    }

    @Test
    fun jpParsedNhkr1HiroshimaDoesNotAttachToJowm() {
        val url = "https://nhk.example/hiroshima"
        val rb = Station("nhk", "1071 NHK Radio 1 Hiroshima", url, frequency = 1071.0)
        val jofk = Station("JOFK", "JOFK", "", callSign = "JOFK", frequencyKhz = 1071)
        val jowm = Station("JOWM", "JOWM", "", callSign = "JOWM", frequencyKhz = 1071)
        assertTrue(amNhkr1Row(rb.name, rb.tags))
        assertTrue(amLicenseeMatchesRb(jofk, rb))
        assertFalse(amLicenseeMatchesRb(jowm, rb))
        assertTrue(amUniqueOnChannelMayAttach(jofk, rb))
        assertFalse(amUniqueOnChannelMayAttach(jowm, rb))

        val obihiro = DialAssembly.buildAmDial(
            rb = listOf(rb, Station("web", "Internet Radio", "https://example.com/live")),
            grid = AM_R1,
            lat = 42.99,
            lon = 143.20,
            amLicenseStations = listOf(OfcomStation("JOWM", 1071.0, 42.9940, 143.1981)),
            countryCode = "JP",
        )
        assertEquals("", obihiro[exactChannelForKhz(AM_R1, 1071)!!]?.url)
        assertTrue(obihiro.values.none { it.name == "Internet Radio" })

        val hiroshima = DialAssembly.buildAmDial(
            rb = listOf(rb),
            grid = AM_R1,
            lat = 34.45,
            lon = 132.47,
            amLicenseStations = listOf(OfcomStation("JOFK", 1071.0, 34.4519, 132.4717)),
            countryCode = "JP",
        )
        assertEquals(url, hiroshima[exactChannelForKhz(AM_R1, 1071)!!]?.url)
        assertEquals("JOFK", hiroshima[exactChannelForKhz(AM_R1, 1071)!!]?.name)
    }

    @Test
    fun jpParsedNhkr1JotgAttachesWithoutEndingInK() {
        val url = "https://nhk.example/aomori"
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("nhk", "963 NHK Radio 1 JOTG", url, frequency = 963.0),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_R1,
            lat = 40.82,
            lon = 140.75,
            amLicenseStations = listOf(OfcomStation("JOTG", 963.0, 40.8226, 140.7470)),
            countryCode = "JP",
        )
        val ch = exactChannelForKhz(AM_R1, 963)!!
        assertEquals("JOTG", dial[ch]?.name)
        assertEquals(url, dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
    }

    @Test
    fun jpParsedNhkAmHiroshimaDoesNotAttachToJowm() {
        val url = "https://nhk.example/am-hiroshima"
        val rb = Station("nhk", "1071 NHK AM Hiroshima", url, frequency = 1071.0)
        val jowm = Station("JOWM", "JOWM", "", callSign = "JOWM", frequencyKhz = 1071)
        assertTrue(amNhkr1Row(rb.name))
        assertFalse(amUniqueOnChannelMayAttach(jowm, rb))
        val obihiro = DialAssembly.buildAmDial(
            rb = listOf(rb, Station("web", "Internet Radio", "https://example.com/live")),
            grid = AM_R1,
            lat = 42.99,
            lon = 143.20,
            amLicenseStations = listOf(OfcomStation("JOWM", 1071.0, 42.9940, 143.1981)),
            countryCode = "JP",
        )
        assertEquals("", obihiro[exactChannelForKhz(AM_R1, 1071)!!]?.url)
        val hiroshima = DialAssembly.buildAmDial(
            rb = listOf(rb),
            grid = AM_R1,
            lat = 34.45,
            lon = 132.47,
            amLicenseStations = listOf(OfcomStation("JOFK", 1071.0, 34.4519, 132.4717)),
            countryCode = "JP",
        )
        assertEquals(url, hiroshima[exactChannelForKhz(AM_R1, 1071)!!]?.url)
    }

    @Test
    fun jpUnparsedNhkr1TokyoJonkAttachesToJonk() {
        val url = "https://nhk.example/nagano"
        val named = DialAssembly.buildAmDial(
            rb = listOf(
                Station("nhk", "NHK Radio 1 Tokyo JONK", url),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_R1,
            lat = 36.65,
            lon = 138.19,
            amLicenseStations = listOf(OfcomStation("JONK", 819.0, 36.6485, 138.1948)),
            countryCode = "JP",
        )
        assertEquals(url, named[exactChannelForKhz(AM_R1, 819)!!]?.url)
        assertTrue(named.values.none { it.name == "Internet Radio" })
        val web = DialAssembly.buildAmDial(
            rb = listOf(Station("nhk", "NHK Radio 1 JONK web", url)),
            grid = AM_R1,
            lat = 36.65,
            lon = 138.19,
            amLicenseStations = listOf(OfcomStation("JONK", 819.0, 36.6485, 138.1948)),
            countryCode = "JP",
        )
        assertEquals(url, web[exactChannelForKhz(AM_R1, 819)!!]?.url)
        val hyphen = DialAssembly.buildAmDial(
            rb = listOf(Station("nhk", "819 NHK Radio 1 JONK-AM", url, frequency = 819.0)),
            grid = AM_R1,
            lat = 36.65,
            lon = 138.19,
            amLicenseStations = listOf(OfcomStation("JONK", 819.0, 36.6485, 138.1948)),
            countryCode = "JP",
        )
        assertEquals(url, hyphen[exactChannelForKhz(AM_R1, 819)!!]?.url)
        val compact = DialAssembly.buildAmDial(
            rb = listOf(
                Station("nhk", "NHK Radio 1 JONKAM", url),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_R1,
            lat = 36.65,
            lon = 138.19,
            amLicenseStations = listOf(OfcomStation("JONK", 819.0, 36.6485, 138.1948)),
            countryCode = "JP",
        )
        assertEquals(url, compact[exactChannelForKhz(AM_R1, 819)!!]?.url)
        assertTrue(compact.values.none { it.name == "Internet Radio" })
    }

    @Test
    fun au2blUniqueOnChannelAttachesAbcSydney() {
        val abcUrl = "https://streaming.abc-cdn.net.au/audio/hls/localsydney.m3u8"
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("abc", "702 ABC Sydney", abcUrl, frequency = 702.0),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_R1,
            lat = -33.87,
            lon = 151.21,
            amLicenseStations = listOf(OfcomStation("2BL", 702.0, -33.87, 151.21)),
            countryCode = "AU",
        )
        val ch = exactChannelForKhz(AM_R1, 702)!!
        assertEquals("2BL", dial[ch]?.name)
        assertEquals("2BL", dial[ch]?.callSign)
        assertEquals(abcUrl, dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun au6kpDoesNotTakeAbcSydneyOn702() {
        val abcUrl = "https://streaming.abc-cdn.net.au/audio/hls/localsydney.m3u8"
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("abc", "702 ABC Sydney", abcUrl, frequency = 702.0),
                Station("web", "Internet Radio", "https://example.com/live"),
            ),
            grid = AM_R1,
            lat = -20.73,
            lon = 116.85,
            amLicenseStations = listOf(OfcomStation("6KP", 702.0, -20.791944, 116.893611)),
            countryCode = "AU",
        )
        val ch = exactChannelForKhz(AM_R1, 702)!!
        assertEquals("6KP", dial[ch]?.name)
        assertEquals("6KP", dial[ch]?.callSign)
        assertEquals("", dial[ch]?.url)
        assertTrue(dial.values.none { it.name == "Internet Radio" })
        assertEquals(1, dial.size)
    }

    @Test
    fun overlayDoesNotAttachSiblingMwBrands() {
        val ofcom = listOf(
            OfcomStation("Talk Sport", 1089.0, 51.73, -0.18),
            OfcomStation("BBC Radio 5 live", 909.0, 51.73, -0.18),
        )
        val dial = DialAssembly.buildAmDial(
            rb = listOf(
                Station("ts2", "talkSPORT 2", "https://radio.talksport.com/stream2", tags = "talkSPORT"),
                Station("ts2p", "talkSPORT (2)", "https://radio.talksport.com/stream2p"),
                Station("extra", "BBC Radio 5 Live Sports Extra", "https://bbc.example/5extra"),
                Station("extrap", "BBC Radio 5 Live (Sports Extra)", "https://bbc.example/5extrap"),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        assertEquals("", dial[exactChannelForKhz(AM_R1, 1089)!!]?.url)
        assertEquals("", dial[exactChannelForKhz(AM_R1, 909)!!]?.url)
    }

    @Test
    fun overlayDoesNotAttachParsedKhzSiblingMwBrands() {
        val ofcom = listOf(
            OfcomStation("Talk Sport", 1089.0, 51.73, -0.18),
            OfcomStation("BBC Radio 5 live", 909.0, 51.73, -0.18),
        )
        val siblingOnly = DialAssembly.buildAmDial(
            rb = listOf(
                Station(
                    "extra",
                    "909 BBC Radio 5 Live (Sports Extra)",
                    "https://bbc.example/5extra",
                    frequency = 909.0,
                ),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        assertEquals("", siblingOnly[exactChannelForKhz(AM_R1, 909)!!]?.url)
        assertEquals("BBC Radio 5 live", siblingOnly[exactChannelForKhz(AM_R1, 909)!!]?.name)

        val withPrimary = DialAssembly.buildAmDial(
            rb = listOf(
                Station(
                    "extra",
                    "909 BBC Radio 5 Live (Sports Extra)",
                    "https://bbc.example/5extra",
                    frequency = 909.0,
                ),
                Station("talk", "talkSPORT 1089", "https://radio.talksport.com/stream", frequency = 1089.0),
            ),
            grid = AM_R1,
            lat = 51.51,
            lon = -0.13,
            amLicenseStations = ofcom,
            countryCode = "GB",
        )
        assertEquals("", withPrimary[exactChannelForKhz(AM_R1, 909)!!]?.url)
        assertEquals("https://radio.talksport.com/stream", withPrimary[exactChannelForKhz(AM_R1, 1089)!!]?.url)
        assertEquals("Talk Sport", withPrimary[exactChannelForKhz(AM_R1, 1089)!!]?.name)
    }

    private fun fillRbByFrequencyForTest(dial: MutableMap<Int, Station>, rb: List<Station>, grid: DialGrid) {
        for (s in rb) {
            val ch = s.frequency?.let(grid::channelForFrequency) ?: continue
            if (ch !in dial) dial[ch] = s
        }
    }

    private fun fccSnapshot(
        call: String,
        khz: Int,
        lat: Double,
        lon: Double,
        url: String = "",
    ): Pair<Int, Station> {
        val ch = exactChannelForKhz(AM_US, khz)!!
        return ch to Station(
            uuid = call,
            name = call,
            url = url,
            lat = lat,
            lon = lon,
            frequency = khz.toDouble(),
            callSign = call,
            frequencyKhz = khz,
        )
    }

    companion object {
        private val AM_US = DialGrid(channelCount = 117, minFreq = 540.0, step = 10.0)
        private val AM_R1 = DialGrid(channelCount = 120, minFreq = 531.0, step = 9.0)
    }
}
