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
        val candidates = ArrayList<Pair<Int, StreamOverride>>()
        for ((layerIndex, layer) in layers.withIndex()) {
            val ov = layer[key] ?: continue
            if (candidates.none { it.second.url == ov.url }) {
                candidates.add(layerIndex to ov)
            }
        }
        return when (candidates.size) {
            0 -> null
            1 -> candidates[0].second
            else -> candidates.maxWithOrNull(layerPrecedenceComparator(frequencyMHz))?.second
        }
    }

    private fun layerPrecedenceComparator(frequencyMHz: Double): Comparator<Pair<Int, StreamOverride>> =
        compareBy<Pair<Int, StreamOverride>> { UsFmStreamRules.fmOverrideScore(frequencyMHz, it.second) }
            .thenBy { it.first }

    companion object {
        fun from(
            radioGarden: ByteArray?,
            triton: ByteArray?,
            npr: ByteArray?,
            audacy: ByteArray?,
            iheart: ByteArray?,
            manual: ByteArray?,
            simulcast: ByteArray? = null,
        ): UsStreamCatalog = UsStreamCatalog(
            manual = StreamOverrides.parse(manual),
            layers = listOf(
                StreamOverrides.parse(radioGarden),
                StreamOverrides.parse(triton),
                StreamOverrides.parse(npr),
                StreamOverrides.parse(audacy),
                StreamOverrides.parse(iheart),
                StreamOverrides.parse(simulcast),
            ),
        )
    }
}

internal object UsFmStreamRules {

    private val AM_FREQ_IN_NAME = Regex("""\b([5-9]\d{2}|1[0-9]{3})\b""")
    private val FM_FREQ_IN_NAME = Regex("""(?<!\d)(8[7-9]|9\d|10[0-7])\.(\d)(?!\d)""")

    fun fmFrequenciesInTitle(brandName: String): List<Double> {
        val parsed = FM_FREQ_IN_NAME.findAll(brandName.uppercase()).map { m ->
            m.groupValues[1].toInt() + m.groupValues[2].toInt() / 10.0
        }.toMutableList()
        for (m in AM_FREQ_IN_NAME.findAll(brandName.uppercase())) {
            val digits = m.groupValues[1].toIntOrNull() ?: continue
            compactFmMhzFromDigits(digits)?.let { parsed.add(it) }
        }
        return parsed.distinct()
    }

    private fun compactFmMhzFromDigits(digits: Int): Double? {
        if (digits !in 875..1080) return null
        val mhz = digits / 10.0
        return mhz.takeIf { it in 87.5..108.0 }
    }

    /** US AM dial: 540–1700 kHz in 10 kHz steps (excludes compact FM branding like 949 → 94.9). */
    private fun isUsAmKhz(khz: Int): Boolean = khz in 540..1700 && khz % 10 == 0

    fun titleFmMatchesDial(brandName: String, fmFrequencyMHz: Double): Boolean {
        val fmLabel = String.format(Locale.US, "%.1f", fmFrequencyMHz)
        if (brandName.contains(fmLabel, ignoreCase = true)) return true
        return fmFrequenciesInTitle(brandName).any { abs(it - fmFrequencyMHz) < 0.15 }
    }

    fun amBrandingWrongForFm(brandName: String, fmFrequencyMHz: Double): Boolean {
        if (fmFrequencyMHz !in 87.5..108.0) return false
        if (titleFmMatchesDial(brandName, fmFrequencyMHz)) return false
        val n = brandName.uppercase()
        if (Regex("""\bAM\b""").containsMatchIn(n)) return true
        val fmInTitle = fmFrequenciesInTitle(brandName)
        if (fmInTitle.isNotEmpty()) {
            return fmInTitle.none { abs(it - fmFrequencyMHz) < 0.15 }
        }
        for (m in AM_FREQ_IN_NAME.findAll(n)) {
            val khz = m.groupValues[1].toIntOrNull() ?: continue
            if (isUsAmKhz(khz)) return true
        }
        if (n.contains("NEWSRADIO") && !n.contains("FM")) return true
        return false
    }

    fun fmOverrideScore(frequencyMHz: Double, override: StreamOverride): Int {
        var score = 0
        val name = override.name
        val url = override.url.uppercase()
        if (amBrandingWrongForFm(name, frequencyMHz)) score -= 100
        if (titleFmMatchesDial(name, frequencyMHz)) score += 40
        if (url.contains("FMAAC") || url.contains("FMMP3") || url.contains("FMM")) score += 22
        if (url.contains("/DIRECT/") && !url.contains(".M3U")) score += 18
        if (url.contains("LIVESTREAM-REDIRECT") && url.endsWith(".MP3")) score += 12
        if (url.contains(".M3U") && !url.contains("/DIRECT/")) score -= 25
        val freqLabel = String.format(Locale.US, "%.1f", frequencyMHz)
        if (name.contains(freqLabel, ignoreCase = true)) score += 35
        fmFrequenciesInTitle(name).forEach { parsed ->
            if (abs(parsed - frequencyMHz) < 0.15) score += 25
        }
        return score
    }
}