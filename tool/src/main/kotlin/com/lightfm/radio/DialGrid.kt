package com.lightfm.radio

import kotlin.math.roundToInt

/**
 * FM tops out ~108 MHz; AM is stored as integer kHz (531+). Values in between are not a real
 * broadcast channel, so the readout may suffix the band name.
 */
private const val AM_KHZ_READOUT_FLOOR = 200.0

/** ITU Region 1 MW starts at 531 kHz; below that an integer is not a clear AM channel. */
private const val MW_KHZ_MIN = 531.0

fun inferRadioBand(frequency: Double): RadioBand =
    if (frequency >= AM_KHZ_READOUT_FLOOR) RadioBand.AM else RadioBand.FM

/** Major-tick / header number for AM. Real kHz ("810"), never Sony compressed x10 kHz ("81"). */
fun amScaleLabel(khz: Int): String = khz.toString()

/**
 * Header and preset readout. Scale captions carry AM/FM, so this is "810" or "94.9" unless the
 * number could be either band.
 */
fun frequencyReadout(frequency: Double, band: RadioBand = inferRadioBand(frequency)): String {
    val number = when (band) {
        RadioBand.AM -> amScaleLabel(frequency.roundToInt())
        RadioBand.FM -> "%.1f".format(frequency)
    }
    return if (bandSuffixNeeded(frequency, band)) "$number ${band.name}" else number
}

internal fun bandSuffixNeeded(frequency: Double, band: RadioBand): Boolean {
    // "94.9" is never AM. Integer kHz on the MW dial is never FM.
    if (band == RadioBand.FM) return false
    if (frequency >= MW_KHZ_MIN) return false
    return true
}

/**
 * FM band geometry for the scrollable dial.
 *
 * - ITU Region 2 200 kHz markets (US/CA/MX and US territories): 88.1–107.9 / 0.2 MHz
 * - Japan: 76.0–95.0 / 0.1 MHz
 * - Everyone else (ITU Region 1 Band II, and most of Region 3): 87.5–108.0 / 0.1 MHz
 *
 * Unknown ISO2 codes default to Region 1. [null] (no country yet) stays US so a failed IP-geo
 * launch does not flip the US home path onto a 0.1 MHz dial.
 */
data class DialGrid(
    val minFreq: Double,
    val step: Double,
    val channelCount: Int,
) {
    fun channelFrequency(channel: Int): Double = minFreq + channel * step

    /** Integer kHz for AM (step ≥ 1); one-decimal MHz for FM. */
    val isKhz: Boolean get() = step >= 1.0

    fun channelLabel(channel: Int): String =
        frequencyReadout(channelFrequency(channel), if (isKhz) RadioBand.AM else RadioBand.FM)

    /** Nearest dial index for a real frequency, or null if outside the band. */
    fun channelForFrequency(freq: Double): Int? {
        val c = Math.round((freq - minFreq) / step).toInt()
        return if (c in 0 until channelCount) c else null
    }

    val lastChannel: Int get() = channelCount - 1

    /**
     * Frequency numbers on the scale: a real station on that tick, or a cadence major.
     * Empty selected ticks stay unlabeled; the header already shows the tuned channel.
     */
    fun showScaleLabel(channel: Int, hasStation: Boolean): Boolean =
        hasStation || showMajorLabel(channel)

    /**
     * FM: a number every 2 MHz. US AM: 540 then every 100 kHz (600, 700, …). 9 kHz AM: every
     * 11 channels (~99 kHz from 531) so the scale is not only 531 and 900.
     */
    fun showMajorLabel(channel: Int): Boolean {
        if (channel !in 0 until channelCount) return false
        if (!isKhz) return channel % majorLabelInterval == 0
        val stepKhz = step.roundToInt()
        if (stepKhz == 9) {
            val interval = (100 / stepKhz).coerceAtLeast(1)
            return channel % interval == 0
        }
        val khz = channelFrequency(channel).roundToInt()
        return khz == minFreq.roundToInt() || khz % 100 == 0
    }

    private val majorLabelInterval: Int
        get() = (2.0 / step).toInt().coerceAtLeast(1)

    companion object {
        /** US FCC / Region 2 200 kHz: 88.1 → 107.9 MHz, 0.2 MHz steps (100 channels). */
        val US = DialGrid(minFreq = 88.1, step = 0.2, channelCount = 100)

        /** US MW view of [AmGrid.US]. Prefer [AmGrid.forCountry] then [AmGrid.toDialGrid] for other ISO2. */
        val US_AM = AmGrid.US.toDialGrid()

        /** ITU Region 1 Band II: 87.5 → 108.0 MHz, 0.1 MHz steps (206 channels). */
        val REGION1 = DialGrid(minFreq = 87.5, step = 0.1, channelCount = 206)

        /** GB/IE historically used [REGION1]; keep the name for Ofcom defaults. */
        val UK = REGION1

        /** Japan FM: 76.0 → 95.0 MHz, 0.1 MHz steps (191 channels). */
        val JP = DialGrid(minFreq = 76.0, step = 0.1, channelCount = 191)

        fun forCountry(countryCode: String?): DialGrid {
            val cc = countryCode?.uppercase() ?: return US
            if (cc == "JP") return JP
            if (cc in REGION2_200KHZ) return US
            return REGION1
        }
    }
}

/**
 * Americas markets that allocate FM on 200 kHz odd channels (same geometry as the FCC dial).
 * Most of Latin America is ITU Region 2 geographically but uses 100 kHz — those stay Region 1.
 */
private val REGION2_200KHZ = setOf(
    "AS", // American Samoa
    "CA",
    "GU", // Guam
    "MP", // Northern Mariana Islands
    "MX",
    "PR", // Puerto Rico
    "UM", // US Minor Outlying Islands
    "US",
    "VI", // US Virgin Islands
)

/** Header / dial readout: station units when known (preset may be off-band), else the grid label. */
fun tunedFrequencyLabel(grid: DialGrid, channel: Int, station: Station?): String {
    if (station == null) return grid.channelLabel(channel)
    station.frequencyKhz?.let { return frequencyReadout(it.toDouble(), RadioBand.AM) }
    station.frequency?.let { return frequencyReadout(it, inferRadioBand(it)) }
    return grid.channelLabel(channel)
}
