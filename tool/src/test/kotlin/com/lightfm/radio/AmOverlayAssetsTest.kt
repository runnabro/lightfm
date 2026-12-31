package com.lightfm.radio

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AmOverlayAssetsTest {

    @Test
    fun bundledCaAmPaintsTorontoAndVancouverWithin90Km() {
        val rows = OfcomStations.parse(bundledAsset("ca_am.txt"))
        assertTrue(rows.size in 100..400, "sparse CA AM, got ${rows.size}")
        assertTrue(rows.all { AmGrid.US.contains(Math.round(it.frequency).toInt()) })
        assertTrue(rows.any { it.name == "CFRB" && it.frequency == 1010.0 })
        assertTrue(rows.any { it.name == "CBU" && it.frequency == 690.0 })
        assertTrue(rows.none { it.frequency == 530.0 })

        val grid = AmGrid.US.toDialGrid()
        val toronto = OfcomStations.near(rows, 43.65, -79.38, 90.0, grid)
        assertEquals("CFRB", toronto[grid.channelForFrequency(1010.0)]?.name)
        assertEquals("CFTR", toronto[grid.channelForFrequency(680.0)]?.name)
        assertTrue(toronto.size in 8..40, "Toronto 90 km AM, got ${toronto.size}")

        val vancouver = OfcomStations.near(rows, 49.28, -123.12, 90.0, grid)
        assertEquals("CBU", vancouver[grid.channelForFrequency(690.0)]?.name)

        val ov = MarketCatalogs.load("CA") { name ->
            if (name == "ca_am.txt") bundledAsset(name) else null
        }
        assertTrue(ov.hasAmLicenseTable)
        assertEquals(null, ov.usStreamCatalog)
    }

    @Test
    fun bundledOfcomAmPaintsLondonMwWithin90Km() {
        val rows = OfcomStations.parse(bundledAsset("ofcom_am.txt"))
        assertTrue(rows.size in 40..200, "sparse GB AM, got ${rows.size}")
        assertTrue(rows.all { AmGrid.REGION1.contains(Math.round(it.frequency).toInt()) })
        assertTrue(rows.any { it.name == "Talk Sport" && it.frequency == 1089.0 })
        assertTrue(rows.any { it.name == "BBC Radio 5 live" && it.frequency == 909.0 })

        val grid = AmGrid.REGION1.toDialGrid()
        val london = OfcomStations.near(rows, 51.51, -0.13, 90.0, grid)
        assertEquals("Talk Sport", london[grid.channelForFrequency(1089.0)]?.name)
        assertEquals("BBC Radio 5 live", london[grid.channelForFrequency(909.0)]?.name)
        assertTrue(london.size in 6..30, "London 90 km AM, got ${london.size}")

        val ov = MarketCatalogs.load("GB") { name ->
            when (name) {
                "ofcom_am.txt" -> bundledAsset(name)
                else -> null
            }
        }
        assertTrue(ov.hasAmLicenseTable)
        assertEquals("Talk Sport", ov.amLicenseStations.first { it.frequency == 1089.0 }.name)
    }

    @Test
    fun bundledJpAmPaintsTokyoAndOsakaWithin90Km() {
        val rows = OfcomStations.parse(bundledAsset("jp_am.txt"))
        assertTrue(rows.size in 80..250, "sparse JP AM, got ${rows.size}")
        assertTrue(rows.all { AmGrid.REGION1.contains(Math.round(it.frequency).toInt()) })
        assertTrue(rows.any { it.name == "JOAK" && it.frequency == 594.0 })
        assertTrue(rows.any { it.name == "JONR" && it.frequency == 1008.0 })

        val grid = AmGrid.REGION1.toDialGrid()
        val tokyo = OfcomStations.near(rows, 35.68, 139.69, 90.0, grid)
        assertEquals("JOAK", tokyo[grid.channelForFrequency(594.0)]?.name)
        assertEquals("JOKR", tokyo[grid.channelForFrequency(954.0)]?.name)
        assertTrue(tokyo.size in 4..30, "Tokyo 90 km AM, got ${tokyo.size}")

        val osaka = OfcomStations.near(rows, 34.69, 135.50, 90.0, grid)
        assertEquals("JONR", osaka[grid.channelForFrequency(1008.0)]?.name)

        val ov = MarketCatalogs.load("JP") { name ->
            when (name) {
                "jp_am.txt", "jp_am_streams.pinned.txt" -> bundledAsset(name)
                else -> null
            }
        }
        assertTrue(ov.hasAmLicenseTable)
        assertEquals(null, ov.usStreamCatalog)
        assertEquals(
            "https://simul2.drdi.st.nhk/live/3/joined/master.m3u8",
            ov.amStreamOverrides[StreamOverrides.matchKey("JOAK")]?.url,
        )
        assertEquals(
            "https://simul2.drdi.st.nhk/live/18/joined/master.m3u8",
            ov.amStreamOverrides[StreamOverrides.matchKey("JOLK")]?.url,
        )
        assertEquals(
            "https://simul2.drdi.st.nhk/live/16/joined/master.m3u8",
            ov.amStreamOverrides[StreamOverrides.matchKey("JOZK")]?.url,
        )
        assertNull(ov.amStreamOverrides[StreamOverrides.matchKey("JOKR")])
        assertNull(ov.streamOverrides[StreamOverrides.matchKey("JOAK")])
        assertEquals("JOAK", StreamOverrides.matchKey("JOAK (FM)"))
        val joakFm = Station("fm", "JOAK (FM)", "https://fm.example/joak")
        val fmPinned = DialAssembly.applyPins(listOf(joakFm), ov.streamOverrides)
        assertEquals("https://fm.example/joak", fmPinned[0].url)
        val amLeaked = DialAssembly.applyPins(listOf(joakFm), ov.amStreamOverrides)
        assertEquals(
            "https://simul2.drdi.st.nhk/live/3/joined/master.m3u8",
            amLeaked[0].url,
        )
    }

    @Test
    fun bundledAuAmPaintsSydneyAndMelbourneWithin90Km() {
        val rows = OfcomStations.parse(bundledAsset("au_am.txt"))
        assertTrue(rows.size in 150..400, "sparse AU AM, got ${rows.size}")
        assertTrue(rows.all { AmGrid.REGION1.contains(Math.round(it.frequency).toInt()) })
        assertTrue(rows.any { it.name == "2GB" && it.frequency == 873.0 })
        assertTrue(rows.any { it.name == "3AW" && it.frequency == 693.0 })
        assertTrue(rows.none { it.name.isBlank() })

        val grid = AmGrid.REGION1.toDialGrid()
        val sydney = OfcomStations.near(rows, -33.87, 151.21, 90.0, grid)
        assertEquals("2GB", sydney[grid.channelForFrequency(873.0)]?.name)
        assertEquals("2BL", sydney[grid.channelForFrequency(702.0)]?.name)
        assertTrue(sydney.size in 6..40, "Sydney 90 km AM, got ${sydney.size}")

        val melbourne = OfcomStations.near(rows, -37.81, 144.96, 90.0, grid)
        assertEquals("3AW", melbourne[grid.channelForFrequency(693.0)]?.name)

        val ov = MarketCatalogs.load("AU") { name ->
            if (name == "au_am.txt") bundledAsset(name) else null
        }
        assertTrue(ov.hasAmLicenseTable)
        assertEquals(null, ov.usStreamCatalog)
    }

    private fun bundledAsset(name: String): ByteArray {
        val candidates = listOf(
            File("../tool/src/main/assets/$name"),
            File("tool/src/main/assets/$name"),
            File("src/main/assets/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
        assertNotNull(file, "missing bundled asset $name")
        return file.readBytes()
    }
}
