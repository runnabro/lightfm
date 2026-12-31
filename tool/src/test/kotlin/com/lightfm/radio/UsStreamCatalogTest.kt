package com.lightfm.radio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsStreamCatalogTest {

    private val wbzAm = "WBZ-AM\thttps://stream.revma.ihrhls.com/zc7729\tWBZ NewsRadio 1030\n"
    private val wbzFmAudacy =
        "WBZ\thttps://playerservices.streamtheworld.com/api/livestream-redirect/WBZFM.mp3\t98.5 The Sports Hub\n"
    private val kfiAm = "KFI-AM\thttps://stream.revma.ihrhls.com/zc177\tKFI AM 640\n"
    private val koaDual = "KOA\thttps://stream.revma.ihrhls.com/zc389\t850 AM / 94.1 FM KOA\n"
    private val koaAm = "KOA-AM\thttps://stream.revma.ihrhls.com/zc389\t850 AM / 94.1 FM KOA\n"
    private val kqedFm = "KQED\thttps://streams.kqed.org/kqedradio\tKQED\n"
    private val knthAm = "KNTH-AM\thttps://example.com/knth\tAM 1070 KNTH The Answer\n"
    private val winsAm = "WINS-AM\thttps://live.amperwave.net/direct/audacy-winsamaac-imc\t1010 WINS\n"
    private val winsFm = "WINS\thttps://live.amperwave.net/direct/audacy-winshd2mp3-imc\tALT 92.3\n"
    private val kamuFm = "KAMU\thttps://kamu.streamguys1.com/hd1-192\tKAMU\n"
    private val familyAm = "KEAR-AM\thttps://ais-sa3.cdnstream1.com/2639_64.aac\tFamily Radio 610\n"

    private fun catalog(
        iheart: String? = null,
        npr: String? = null,
        audacy: String? = null,
        manual: String? = null,
        remaps: String? = null,
        simulcast: String? = null,
    ) = UsStreamCatalog.from(
        radioGarden = null,
        triton = null,
        npr = npr?.toByteArray(),
        audacy = audacy?.toByteArray(),
        iheart = iheart?.toByteArray(),
        manual = manual?.toByteArray(),
        simulcast = simulcast?.toByteArray(),
        remaps = remaps?.toByteArray(),
    )

    @Test
    fun inferBandFromKhzVersusMhz() {
        assertEquals(BroadcastBand.AM, inferBroadcastBand(540.0))
        assertEquals(BroadcastBand.AM, inferBroadcastBand(810.0))
        assertEquals(BroadcastBand.AM, inferBroadcastBand(1070.0))
        assertEquals(BroadcastBand.AM, inferBroadcastBand(1700.0))
        assertEquals(BroadcastBand.FM, inferBroadcastBand(88.1))
        assertEquals(BroadcastBand.FM, inferBroadcastBand(98.5))
        assertEquals(BroadcastBand.FM, inferBroadcastBand(107.9))
    }

    @Test
    fun callBaseDoesNotStripKamu() {
        assertEquals("KAMU", UsFmStreamRules.callBase("KAMU"))
        assertEquals("KPAM", UsFmStreamRules.callBase("KPAM"))
        assertEquals("WBZ", UsFmStreamRules.callBase("WBZ-AM"))
        assertEquals("WBZ", UsFmStreamRules.callBase("WBZAM"))
        assertEquals("WBZ", UsFmStreamRules.callBase("WBZ-FM"))
        assertEquals("KFI", UsFmStreamRules.callBase("KFI"))
    }

    @Test
    fun amBrandingStillBlocksFmTicks() {
        assertTrue(UsFmStreamRules.amBrandingWrongForFm("WBZ NewsRadio 1030", 98.5))
        assertTrue(UsFmStreamRules.amBrandingWrongForFm("KFI AM 640", 98.5))
        assertTrue(UsFmStreamRules.amBrandingWrongForFm("810 KSFO-AM", 94.9))
        assertFalse(UsFmStreamRules.amBrandingWrongForFm("98.5 The Sports Hub", 98.5))
        assertFalse(UsFmStreamRules.amBrandingWrongForFm("850 AM / 94.1 FM KOA", 94.1))
        assertFalse(UsFmStreamRules.amBrandingWrongForFm("1010 WINS 92.3", 92.3))
        assertFalse(UsFmStreamRules.amBrandingWrongForFm("NewsRadio 95 WXTK", 95.1))
        assertFalse(UsFmStreamRules.amBrandingWrongForFm("Power 103", 103.7))
        assertFalse(UsFmStreamRules.amBrandingWrongForFm("Live 105", 105.3))
    }

    @Test
    fun wholeNumberFmBrandingDoesNotRejectSameCall() {
        val cat = catalog(
            iheart = "KCDD\thttps://example.com/kcdd\tPower 103\n" +
                "KITS\thttps://example.com/kits\tLive 105\n",
        )
        assertEquals("Power 103", cat.overrideFor("KCDD", 103.7)?.name)
        assertEquals("Live 105", cat.overrideFor("KITS", 105.3)?.name)
    }

    @Test
    fun wbzAmDoesNotStealFmSportsHub() {
        val cat = catalog(iheart = wbzAm, audacy = wbzFmAudacy)
        val fm = cat.overrideFor("WBZ", 98.5)
        assertEquals("98.5 The Sports Hub", fm?.name)
        assertTrue(fm!!.url.contains("WBZFM"))
        val am = cat.overrideFor("WBZ", 1030.0)
        assertEquals("WBZ NewsRadio 1030", am?.name)
        assertTrue(am!!.url.contains("zc7729"))
    }

    @Test
    fun pureAmIheartStaysOffFm() {
        val cat = catalog(iheart = kfiAm)
        assertNull(cat.overrideFor("KFI", 98.5))
        val am = cat.overrideFor("KFI", 640.0)
        assertEquals("KFI AM 640", am?.name)
    }

    @Test
    fun manualFmPinStaysTopOnFmButDoesNotStealAm() {
        val cat = catalog(
            iheart = wbzAm,
            audacy = wbzFmAudacy,
            manual = "WBZ\thttps://example.com/manual-wbz-fm\t98.5 The Sports Hub\n",
        )
        val fm = cat.overrideFor("WBZ", 98.5)
        assertEquals("https://example.com/manual-wbz-fm", fm?.url)
        val am = cat.overrideFor("WBZ", 1030.0)
        assertEquals("WBZ NewsRadio 1030", am?.name)
        assertTrue(am!!.url.contains("zc7729"))
    }

    @Test
    fun manualAmPinBeatsIheartOnAm() {
        val cat = catalog(
            iheart = kfiAm,
            manual = "KFI-AM\thttps://example.com/kfi-pin\tKFI AM 640\n",
        )
        assertEquals("https://example.com/kfi-pin", cat.overrideFor("KFI", 640.0)?.url)
        assertNull(cat.overrideFor("KFI", 98.5))
    }

    @Test
    fun dualAmFmTitleServesAmKhz() {
        val cat = catalog(iheart = koaDual + koaAm)
        val am = cat.overrideFor("KOA", 850.0)
        assertNotNull(am)
        assertTrue(am!!.name.contains("850"))
        assertTrue(am.url.contains("zc389"))
    }

    @Test
    fun nprAmKeyDoesNotCollideWithFmCall() {
        val cat = catalog(npr = kqedFm + "KQED-AM\thttps://example.com/kqed-am\tKQED AM 740\n")
        assertEquals("KQED", cat.overrideFor("KQED", 88.5)?.name)
        assertEquals("KQED AM 740", cat.overrideFor("KQED", 740.0)?.name)
        assertFalse(cat.overrideFor("KQED", 88.5)!!.url.contains("kqed-am"))
    }

    @Test
    fun nprFmDoesNotAttachToAmTick() {
        val cat = catalog(npr = kqedFm)
        assertNull(cat.overrideFor("KQED", 740.0))
        assertEquals("KQED", cat.overrideFor("KQED", 88.5)?.name)
    }

    @Test
    fun kamuFmCallIsNotTreatedAsAmSuffix() {
        val cat = catalog(npr = kamuFm)
        assertEquals("KAMU", cat.overrideFor("KAMU", 90.9)?.name)
        assertNull(cat.overrideFor("KAMU", 1240.0))
    }

    @Test
    fun collisionScoringIsBandAwareForWins() {
        val cat = catalog(iheart = winsAm, audacy = winsFm)
        assertEquals("ALT 92.3", cat.overrideFor("WINS", 92.3)?.name)
        assertEquals("1010 WINS", cat.overrideFor("WINS", 1010.0)?.name)
    }

    @Test
    fun am1070IsKhzNotCompactFm() {
        assertEquals(listOf(1070), UsFmStreamRules.amKhzInTitle("AM 1070 KNTH The Answer"))
        assertTrue(UsFmStreamRules.titleAmMatchesDial("AM 1070 KNTH The Answer", 1070.0))
        val cat = catalog(iheart = knthAm)
        assertEquals("AM 1070 KNTH The Answer", cat.overrideFor("KNTH", 1070.0)?.name)
        assertNull(cat.overrideFor("KNTH", 107.0))
    }

    @Test
    fun familyRadioAm610DoesNotLandOnFm() {
        val cat = catalog(simulcast = familyAm)
        assertNull(cat.overrideFor("KEAR", 106.9))
        assertNull(cat.overrideFor("KFRC", 106.9))
        assertEquals("Family Radio 610", cat.overrideFor("KEAR", 610.0)?.name)
    }

    @Test
    fun nprAmKeyAttachesEvenWhenBrandNameIsFm() {
        val cat = catalog(npr = "KUAZ-AM\thttps://azpm.streamguys1.com/kuaz128.mp3\tNPR 89.1\n")
        assertEquals("NPR 89.1", cat.overrideFor("KUAZ", 1550.0)?.name)
        assertNull(cat.overrideFor("KUAZ", 89.1))
    }

    @Test
    fun nprWhaAmUsesNewsMount() {
        val cat = catalog(
            npr = "WHA-AM\thttps://wpr-ice.streamguys1.com/wpr-ideas-mp3-64\tWPR News\n" +
                "WHAA\thttps://wpr-ice.streamguys1.com/wpr-music-mp3-96\tWPR Music\n",
        )
        assertTrue(cat.overrideFor("WHA", 970.0)!!.url.contains("wpr-ideas"))
        assertFalse(cat.overrideFor("WHA", 970.0)!!.url.contains("wpr-music"))
    }

    @Test
    fun nprWnycAmIsTheAm820Feed() {
        val cat = catalog(
            npr = "WNYC\thttps://fm939.wnyc.org/wnycfm-npr\tWNYC\n" +
                "WNYC-AM\thttps://am820.wnyc.org/wnycam\tWNYC\n",
        )
        assertTrue(cat.overrideFor("WNYC", 820.0)!!.url.contains("wnycam"))
        assertTrue(cat.overrideFor("WNYC", 93.9)!!.url.contains("wnycfm"))
    }

    @Test
    fun nprIowaAmUsesNewsNotStudioOne() {
        val cat = catalog(
            npr = "WOI\thttps://news-stream.iowapublicradio.org/News.mp3\tIowa Public Radio\n" +
                "WOI-AM\thttps://news-stream.iowapublicradio.org/News.mp3\tIowa Public Radio\n" +
                "KRNI-AM\thttps://news-stream.iowapublicradio.org/News.mp3\tIowa Public Radio\n",
        )
        assertTrue(cat.overrideFor("WOI", 640.0)!!.url.contains("News.mp3"))
        assertTrue(cat.overrideFor("KRNI", 1010.0)!!.url.contains("News.mp3"))
        assertFalse(cat.overrideFor("WOI", 640.0)!!.url.contains("StudioOne"))
    }

    @Test
    fun espn880AttachesToWhsqNotWepn() {
        val cat = catalog(
            iheart = "WHSQ-AM\thttps://live.amperwave.net/direct/goodkarma-whsqamaac-ibc\tESPN 880\n" +
                "WHSQ\thttps://live.amperwave.net/direct/audacy-metsradioaac-imc\tMets Radio\n",
        )
        assertEquals("ESPN 880", cat.overrideFor("WHSQ", 880.0)?.name)
        assertNull(cat.overrideFor("WEPN", 1050.0))
        assertEquals("Mets Radio", cat.overrideFor("WHSQ", 98.7)?.name)
    }

    @Test
    fun wxtkNewsRadioStaysOnFm() {
        val cat = catalog(iheart = "WXTK\thttps://stream.revma.ihrhls.com/zc6675\tNewsRadio 95 WXTK\n")
        assertEquals("NewsRadio 95 WXTK", cat.overrideFor("WXTK", 95.1)?.name)
        assertNull(cat.overrideFor("WXTK", 950.0))
    }

    @Test
    fun majorMarketAmPinsUseCallAmKeys() {
        val cat = catalog(
            iheart = "KJR\thttps://stream.revma.ihrhls.com/zc2577\tSportsRadio 93.3 KJR\n" +
                "KCBS\thttps://live.amperwave.net/direct/audacy-kcbsfmaac-imc\t93.1 Jack FM\n" +
                "WHSQ-AM\thttps://live.amperwave.net/direct/goodkarma-whsqamaac-ibc\tESPN 880\n",
            manual = "KJR-AM\thttps://stream.revma.ihrhls.com/zc2565\tSportsRadio 950 KJR\n" +
                "KCBS-AM\thttps://live.amperwave.net/direct/audacy-kcbsamaac-imc\tKCBS 740\n" +
                "WEPN-AM\thttps://live.amperwave.net/direct/goodkarma-wepnamaac-ibc\tESPN 1050\n" +
                "KEAR-AM\thttps://ais-sa3.cdnstream1.com/2639_64.aac\tFamily Radio 610\n",
        )
        assertEquals("SportsRadio 93.3 KJR", cat.overrideFor("KJR", 93.3)?.name)
        assertEquals("SportsRadio 950 KJR", cat.overrideFor("KJR", 950.0)?.name)
        assertTrue(cat.overrideFor("KJR", 950.0)!!.url.contains("zc2565"))
        assertEquals("93.1 Jack FM", cat.overrideFor("KCBS", 93.1)?.name)
        assertEquals("KCBS 740", cat.overrideFor("KCBS", 740.0)?.name)
        assertEquals("ESPN 880", cat.overrideFor("WHSQ", 880.0)?.name)
        assertEquals("ESPN 1050", cat.overrideFor("WEPN", 1050.0)?.name)
        assertNull(cat.overrideFor("WEPN", 98.7))
        assertNull(cat.overrideFor("KEAR", 106.9))
        assertEquals("Family Radio 610", cat.overrideFor("KEAR", 610.0)?.name)
        assertTrue(cat.overrideFor("KEAR", 610.0)!!.url.contains("2639"))
    }

    @Test
    fun kjrAmPinDoesNotAttachKjrg() {
        val cat = catalog(
            iheart = "KJRG-AM\thttps://kjrg.example/live\t950 KJRG\n",
            manual = "KJR-AM\thttps://stream.revma.ihrhls.com/zc2565\tSportsRadio 950 KJR\n",
        )
        assertEquals("SportsRadio 950 KJR", cat.overrideFor("KJR", 950.0)?.name)
        assertTrue(cat.overrideFor("KJR", 950.0)!!.url.contains("zc2565"))
        assertEquals("950 KJRG", cat.overrideFor("KJRG", 950.0)?.name)
        assertTrue(cat.overrideFor("KJRG", 950.0)!!.url.contains("kjrg.example"))
    }

    @Test
    fun espn880StillDoesNotRemapOntoWepn1050() {
        val cat = catalog(
            iheart = "WHSQ-AM\thttps://live.amperwave.net/direct/goodkarma-whsqamaac-ibc\tESPN 880\n",
            remaps = "KGO\tKSFO\t810\n",
        )
        assertEquals("ESPN 880", cat.overrideFor("WHSQ", 880.0)?.name)
        assertNull(cat.overrideFor("WEPN", 1050.0))
        assertNull(cat.overrideFor("WEPN", 880.0))
    }

    @Test
    fun parseHyphenAmKeys() {
        val parsed = StreamOverrides.parse("KFI-AM\thttps://example.com/kfi\tKFI AM 640\n".toByteArray())
        assertTrue("KFIAM" in parsed)
        assertEquals("KFI AM 640", parsed["KFIAM"]?.name)
    }
}
