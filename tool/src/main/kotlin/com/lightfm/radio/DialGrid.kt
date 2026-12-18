package com.lightfm.radio

/**
 * FM band geometry for the scrollable dial. US (and most markets) use the classic 88.1–107.9 / 0.2 MHz
 * layout; GB and IE use 0.1 MHz allocations on 87.5–108.0.
 */
data class DialGrid(
    val minFreq: Double,
    val step: Double,
    val channelCount: Int,
) {
    fun channelFrequency(channel: Int): Double = minFreq + channel * step

    fun channelLabel(channel: Int): String = "%.1f".format(channelFrequency(channel))

    /** Nearest dial index for a real frequency, or null if outside the band. */
    fun channelForFrequency(freq: Double): Int? {
        val c = Math.round((freq - minFreq) / step).toInt()
        return if (c in 0 until channelCount) c else null
    }

    val lastChannel: Int get() = channelCount - 1

    /** Major tick labels every 2 MHz (same visual density on US and UK scales). */
    fun showMajorLabel(channel: Int): Boolean = channel % majorLabelInterval == 0

    private val majorLabelInterval: Int
        get() = (2.0 / step).toInt().coerceAtLeast(1)

    companion object {
        /** US FCC dial: 88.1 → 107.9 MHz, 0.2 MHz steps (100 channels). */
        val US = DialGrid(minFreq = 88.1, step = 0.2, channelCount = 100)

        /** UK/Ireland Band II dial: 87.5 → 108.0 MHz, 0.1 MHz steps (206 channels). */
        val UK = DialGrid(minFreq = 87.5, step = 0.1, channelCount = 206)

        fun forCountry(countryCode: String?): DialGrid =
            if (usesEuropeanDial(countryCode)) UK else US
    }
}

fun usesEuropeanDial(countryCode: String?): Boolean {
    val cc = countryCode?.uppercase()
    return cc == "GB" || cc == "IE"
}

/** Header / dial readout: licensed frequency when known, else the grid label for the channel. */
fun tunedFrequencyLabel(grid: DialGrid, channel: Int, station: Station?): String {
    val freq = station?.frequency
    return if (freq != null) "%.1f".format(freq) else grid.channelLabel(channel)
}