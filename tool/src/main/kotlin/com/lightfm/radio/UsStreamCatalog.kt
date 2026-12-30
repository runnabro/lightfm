package com.lightfm.radio

import java.util.Locale
import kotlin.math.abs

/** US MW AM (kHz) vs FM broadcast band. Inferred from the dial frequency's magnitude. */
internal enum class BroadcastBand { AM, FM }

/**
 * AM is stored as integer kHz (531–1700), never MHz. FM is 76–108 MHz. Those ranges do not overlap,
 * so a bundled FCC AM tick at 810 and an FM tick at 98.5 can share this entry point.
 */
internal fun inferBroadcastBand(frequency: Double): BroadcastBand =
    if (frequency in 531.0..1700.0) BroadcastBand.AM else BroadcastBand.FM

/**
 * Bundled US call-sign streams from several catalogs. Keys collide when AM and FM share letters
 * (e.g. WBZ-FM vs WBZ-AM) or when iHeart and Audacy list different URLs for the same call.
 * [overrideFor] picks the best simulcast for an FCC row by band heuristics, not merge order alone.
 *
 * AM catalog rows are keyed `CALL-AM` (stream key `CALLAM`) so they cannot attach to an FM tick.
 * Pass FM MHz or AM kHz; manual pins still win when they fit that band. AM call remaps
 * (`am_call_remaps.txt`) also try the former call on that kHz.
 */
class UsStreamCatalog private constructor(
    private val layers: List<Map<String, StreamOverride>>,
    private val manual: Map<String, StreamOverride>,
    internal val amRemaps: List<AmCallRemap> = emptyList(),
) {

    fun overrideFor(callSign: String, frequency: Double): StreamOverride? =
        overrideFor(callSign, frequency, inferBroadcastBand(frequency))

    internal fun overrideFor(callSign: String, frequency: Double, band: BroadcastBand): StreamOverride? {
        val keys = lookupKeysFor(callSign, frequency, band)
        for (key in keys) {
            val pin = manual[key] ?: continue
            if (UsFmStreamRules.fitsBand(pin, key, frequency, band)) return pin
        }
        val candidates = ArrayList<Pair<Int, StreamOverride>>()
        for ((layerIndex, layer) in layers.withIndex()) {
            for (key in keys) {
                val ov = layer[key] ?: continue
                if (!UsFmStreamRules.fitsBand(ov, key, frequency, band)) continue
                if (candidates.none { it.second.url == ov.url }) {
                    candidates.add(layerIndex to ov)
                }
            }
        }
        return when (candidates.size) {
            0 -> null
            1 -> candidates[0].second
            else -> candidates.maxWithOrNull(layerPrecedenceComparator(frequency, band))?.second
        }
    }

    private fun layerPrecedenceComparator(
        frequency: Double,
        band: BroadcastBand,
    ): Comparator<Pair<Int, StreamOverride>> =
        compareBy<Pair<Int, StreamOverride>> { (_, ov) ->
            when (band) {
                BroadcastBand.FM -> UsFmStreamRules.fmOverrideScore(frequency, ov)
                BroadcastBand.AM -> UsFmStreamRules.amOverrideScore(frequency, ov)
            }
        }.thenBy { it.first }

    private fun lookupKeysFor(callSign: String, frequency: Double, band: BroadcastBand): List<String> {
        val keys = LinkedHashSet<String>()
        keys.addAll(UsFmStreamRules.lookupKeys(callSign, band))
        if (band == BroadcastBand.AM) {
            val khz = Math.round(frequency).toInt()
            for (former in AmCallRemaps.formerCalls(callSign, khz, amRemaps)) {
                val base = UsFmStreamRules.callBase(former)
                if (base.length >= 3) keys.add("${base}AM")
            }
        }
        return keys.toList()
    }

    companion object {
        fun from(
            radioGarden: ByteArray?,
            triton: ByteArray?,
            npr: ByteArray?,
            audacy: ByteArray?,
            iheart: ByteArray?,
            manual: ByteArray?,
            simulcast: ByteArray? = null,
            remaps: ByteArray? = null,
        ): UsStreamCatalog = UsStreamCatalog(
            layers = listOf(
                StreamOverrides.parse(radioGarden),
                StreamOverrides.parse(triton),
                StreamOverrides.parse(npr),
                StreamOverrides.parse(audacy),
                StreamOverrides.parse(iheart),
                StreamOverrides.parse(simulcast),
            ),
            manual = StreamOverrides.parse(manual),
            amRemaps = AmCallRemaps.parse(remaps),
        )
    }
}

internal object UsFmStreamRules {

    private val AM_FREQ_IN_NAME = Regex("""\b([5-9]\d{2}|1[0-9]{3})\b""")
    private val AM_WORD = Regex("""\bAM\b""")
    private val FM_FREQ_IN_NAME = Regex("""(?<!\d)(8[7-9]|9\d|10[0-7])\.(\d)(?!\d)""")
    private val FM_WHOLE_MHZ_IN_NAME = Regex("""(?<!\d)(8[8-9]|9\d|10[0-7])(?!\.?\d)""")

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

    /** "NewsRadio 95" / "Power 103" — whole MHz branding, not used for 0.15 rejection. */
    fun wholeFmMhzInTitle(brandName: String): List<Int> =
        FM_WHOLE_MHZ_IN_NAME.findAll(brandName.uppercase()).map { it.groupValues[1].toInt() }.distinct().toList()

    fun amKhzInTitle(brandName: String): List<Int> {
        val out = ArrayList<Int>()
        for (m in AM_FREQ_IN_NAME.findAll(brandName.uppercase())) {
            val digits = m.groupValues[1].toIntOrNull() ?: continue
            if (isUsAmKhz(digits)) out.add(digits)
        }
        return out.distinct()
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
        if (fmFrequenciesInTitle(brandName).any { abs(it - fmFrequencyMHz) < 0.15 }) return true
        return wholeFmMhzInTitle(brandName).any { it == fmFrequencyMHz.toInt() }
    }

    fun titleAmMatchesDial(brandName: String, amKhz: Double): Boolean {
        val khz = amKhz.toInt()
        return amKhzInTitle(brandName).any { abs(it - khz) < 1 }
    }

    fun amBrandingWrongForFm(brandName: String, fmFrequencyMHz: Double): Boolean {
        if (fmFrequencyMHz !in 87.5..108.0) return false
        if (titleFmMatchesDial(brandName, fmFrequencyMHz)) return false
        val n = brandName.uppercase()
        if (AM_WORD.containsMatchIn(n)) return true
        val fmInTitle = fmFrequenciesInTitle(brandName)
        if (fmInTitle.isNotEmpty()) {
            return fmInTitle.none { abs(it - fmFrequencyMHz) < 0.15 }
        }
        if (amKhzInTitle(brandName).isNotEmpty()) return true
        return false
    }

    fun fmBrandingWrongForAm(brandName: String, amKhz: Double): Boolean {
        if (amKhz !in 531.0..1700.0) return false
        if (titleAmMatchesDial(brandName, amKhz)) return false
        return fmFrequenciesInTitle(brandName).isNotEmpty()
    }

    fun callBase(callSign: String): String {
        val key = StreamOverrides.streamKey(callSign)
        if (key.endsWith("FM") && isCallPrefix(key.dropLast(2))) return key.dropLast(2)
        if (key.endsWith("AM") && isCallPrefix(key.dropLast(2))) return key.dropLast(2)
        return key
    }

    fun lookupKeys(callSign: String, band: BroadcastBand): List<String> {
        val base = callBase(callSign)
        return when (band) {
            BroadcastBand.AM -> listOf("${base}AM", base)
            BroadcastBand.FM -> listOf(base, "${base}FM")
        }
    }

    private fun isCallPrefix(raw: String): Boolean =
        raw.length in 3..4 && raw[0] in "KWNX" && raw.all { it.isLetter() }

    fun streamLooksAm(name: String, url: String, key: String): Boolean {
        if (key.endsWith("AM") && isCallPrefix(key.dropLast(2))) return true
        if (amKhzInTitle(name).isNotEmpty()) return true
        val n = name.uppercase()
        if (AM_WORD.containsMatchIn(n)) return true
        val u = url.uppercase()
        val urlAm = u.contains("AMAAC") || u.contains("AMMP3") || u.contains("/AM")
        val urlFm = u.contains("FMAAC") || u.contains("FMMP3") || u.contains("/FM")
        return urlAm && !urlFm
    }

    fun fitsBand(override: StreamOverride, key: String, frequency: Double, band: BroadcastBand): Boolean {
        return when (band) {
            BroadcastBand.FM -> !amBrandingWrongForFm(override.name, frequency)
            BroadcastBand.AM -> {
                if (key.endsWith("AM") && isCallPrefix(key.dropLast(2))) true
                else {
                    streamLooksAm(override.name, override.url, key) &&
                        !fmBrandingWrongForAm(override.name, frequency)
                }
            }
        }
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

    fun amOverrideScore(amKhz: Double, override: StreamOverride): Int {
        var score = 0
        val name = override.name
        val url = override.url.uppercase()
        if (fmBrandingWrongForAm(name, amKhz)) score -= 100
        if (titleAmMatchesDial(name, amKhz)) score += 40
        if (url.contains("AMAAC") || url.contains("AMMP3") || url.contains("AMM")) score += 22
        if (url.contains("FMAAC") || url.contains("FMMP3") || url.contains("FMM")) score -= 22
        if (url.contains("/DIRECT/") && !url.contains(".M3U")) score += 18
        if (url.contains("LIVESTREAM-REDIRECT") && url.endsWith(".MP3")) score += 12
        if (url.contains(".M3U") && !url.contains("/DIRECT/")) score -= 25
        val freqLabel = String.format(Locale.US, "%d", amKhz.toInt())
        if (Regex("""\b${Regex.escape(freqLabel)}\b""").containsMatchIn(name.uppercase())) score += 35
        amKhzInTitle(name).forEach { parsed ->
            if (abs(parsed - amKhz) < 1) score += 25
        }
        if (AM_WORD.containsMatchIn(name.uppercase())) score += 8
        return score
    }
}
