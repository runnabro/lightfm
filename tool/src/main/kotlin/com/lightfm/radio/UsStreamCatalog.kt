package com.lightfm.radio

import java.util.Locale
import kotlin.math.abs

/**
 * Bundled US call-sign streams from several catalogs. Keys collide when AM and FM share letters
 * (e.g. WBZ-FM vs WBZ-AM) or when iHeart and Audacy list different URLs for the same call.
 * [overrideFor] picks the best simulcast for an FCC FM row by band heuristics, not merge order alone.
 */
class UsStreamCatalog private constructor(
    private val manual: Map<String, StreamOverride>,
    private val layers: List<Map<String, StreamOverride>>,
) {

    fun overrideFor(callSign: String, frequencyMHz: Double): StreamOverride? {
        val key = StreamOverrides.streamKey(callSign)
        manual[key]?.let { return it }
        val candidates = LinkedHashMap<String, StreamOverride>()
        for (layer in layers) {
            layer[key]?.let { candidates.putIfAbsent(it.url, it) }
        }
        return when (candidates.size) {
            0 -> null
            1 -> candidates.values.first()
            else -> candidates.values.maxByOrNull { UsFmStreamRules.fmOverrideScore(frequencyMHz, it) }
        }
    }

    companion object {
        fun from(
            radioGarden: ByteArray?,
            triton: ByteArray?,
            npr: ByteArray?,
            audacy: ByteArray?,
            iheart: ByteArray?,
            manual: ByteArray?,
        ): UsStreamCatalog = UsStreamCatalog(
            manual = StreamOverrides.parse(manual),
            layers = listOf(
                StreamOverrides.parse(radioGarden),
                StreamOverrides.parse(triton),
                StreamOverrides.parse(npr),
                StreamOverrides.parse(audacy),
                StreamOverrides.parse(iheart),
            ),
        )
    }
}

internal object UsFmStreamRules {

    private val AM_FREQ_IN_NAME = Regex("""\b([5-9]\d{2}|1[0-9]{3})\b""")
    private val FM_FREQ_IN_NAME = Regex("""(?<!\d)(8[7-9]|9\d|10[0-7])\.(\d)(?!\d)""")

    fun fmFrequenciesInTitle(brandName: String): List<Double> =
        FM_FREQ_IN_NAME.findAll(brandName.uppercase()).map { m ->
            m.groupValues[1].toInt() + m.groupValues[2].toInt() / 10.0
        }.toList()

    fun amBrandingWrongForFm(brandName: String, fmFrequencyMHz: Double): Boolean {
        if (fmFrequencyMHz !in 87.5..108.0) return false
        val n = brandName.uppercase()
        if (Regex("""\bAM\b""").containsMatchIn(n)) return true
        for (m in AM_FREQ_IN_NAME.findAll(n)) {
            val f = m.groupValues[1].toIntOrNull() ?: continue
            if (f in 530..1700) return true
        }
        val fmInTitle = fmFrequenciesInTitle(brandName)
        if (fmInTitle.isNotEmpty()) {
            return fmInTitle.none { abs(it - fmFrequencyMHz) < 0.15 }
        }
        val fmLabel = String.format(Locale.US, "%.1f", fmFrequencyMHz)
        if (n.contains("NEWSRADIO") && !n.contains("FM") && !n.contains(fmLabel)) return true
        return false
    }

    fun fmOverrideScore(frequencyMHz: Double, override: StreamOverride): Int {
        var score = 0
        val name = override.name
        val url = override.url.uppercase()
        if (amBrandingWrongForFm(name, frequencyMHz)) score -= 100
        if (url.contains("FMAAC") || url.contains("FMMP3") || url.contains("FMM")) score += 22
        if (url.contains("/DIRECT/") && !url.contains(".M3U")) score += 18
        if (url.contains("LIVESTREAM-REDIRECT") && url.endsWith(".MP3")) score += 12
        if (url.contains(".M3U") && !url.contains("/DIRECT/")) score -= 25
        val freqLabel = String.format(Locale.US, "%.1f", frequencyMHz)
        if (name.contains(freqLabel, ignoreCase = true)) score += 35
        FM_FREQ_IN_NAME.findAll(name.uppercase()).forEach { m ->
            val parsed = m.groupValues[1].toInt() + m.groupValues[2].toInt() / 10.0
            if (abs(parsed - frequencyMHz) < 0.15) score += 25
        }
        return score
    }
}