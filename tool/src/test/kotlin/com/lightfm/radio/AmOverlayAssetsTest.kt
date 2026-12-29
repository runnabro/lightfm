package com.lightfm.radio

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
