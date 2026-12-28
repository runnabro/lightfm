package com.lightfm.radio

/**
 * Medium-wave AM band geometry. Frequencies are integer kHz — never MHz (610 kHz is not 0.61).
 *
 * - ITU Region 2 (Americas, broadly): 540–1700 kHz / 10 kHz (117 channels)
 * - ITU Region 1 and 3 MW: 531–1602 kHz / 9 kHz (120 channels), including AU/JP/GB/IE
 *
 * Latin America is 10 kHz AM even when FM is 100 kHz — this set is not the FM 200 kHz market list.
 * LW, SW, and 530 kHz TIS are out of band.
 *
 * Unknown ISO2 codes default to Region 1. [null] (no country yet) stays US so a failed IP-geo
 * launch does not flip the US home path onto a 9 kHz dial.
 */
data class AmGrid(
    val minFreqKhz: Int,
    val stepKhz: Int,
    val channelCount: Int,
) {
    fun channelFrequency(channel: Int): Int = minFreqKhz + channel * stepKhz

    fun channelLabel(channel: Int): String = channelFrequency(channel).toString()

    val maxFreqKhz: Int get() = minFreqKhz + (channelCount - 1) * stepKhz

    /** True when [khz] is an exact carrier on this grid. */
    fun contains(khz: Int): Boolean {
        if (khz < minFreqKhz || khz > maxFreqKhz) return false
        return (khz - minFreqKhz) % stepKhz == 0
    }

    /** FM-shaped view of this MW grid so the two-sided dial can reuse DialGrid layout. */
    fun toDialGrid(): DialGrid = DialGrid(
        channelCount = channelCount,
        minFreq = minFreqKhz.toDouble(),
        step = stepKhz.toDouble(),
    )

    /** Nearest dial index for a real kHz frequency, or null if outside the band. */
    fun channelForFrequency(freqKhz: Int): Int? {
        val c = Math.round((freqKhz - minFreqKhz).toDouble() / stepKhz).toInt()
        return if (c in 0 until channelCount) c else null
    }

    val lastChannel: Int get() = channelCount - 1

    /** Major tick labels every 100 kHz on the 10 kHz grid (90 kHz on 9 kHz, nearest even step). */
    fun showMajorLabel(channel: Int): Boolean = channel % majorLabelInterval == 0

    private val majorLabelInterval: Int
        get() = (100 / stepKhz).coerceAtLeast(1)

    companion object {
        /** ITU Region 2 MW: 540 → 1700 kHz, 10 kHz steps (117 channels). */
        val US = AmGrid(minFreqKhz = 540, stepKhz = 10, channelCount = 117)

        /** Same geometry as [US]; Latin America uses this even when FM is 100 kHz. */
        val REGION2 = US

        /** ITU Region 1 / 3 MW: 531 → 1602 kHz, 9 kHz steps (120 channels). */
        val REGION1 = AmGrid(minFreqKhz = 531, stepKhz = 9, channelCount = 120)

        fun forCountry(countryCode: String?): AmGrid {
            val cc = countryCode?.uppercase() ?: return US
            if (cc in REGION2_AM) return REGION2
            return REGION1
        }
    }
}

/**
 * ITU Region 2 Americas (10 kHz MW). Broader than the FM 200 kHz market list: Brazil and the rest of
 * Latin America are 10 kHz AM. Pacific US territories (AS/GU/MP) stay Region 3 (9 kHz).
 */
private val REGION2_AM = setOf(
    "AG", // Antigua and Barbuda
    "AI", // Anguilla
    "AR",
    "AW", // Aruba
    "BB",
    "BL", // Saint Barthélemy
    "BM", // Bermuda
    "BO",
    "BQ", // Bonaire, Sint Eustatius and Saba
    "BR",
    "BS",
    "BZ",
    "CA",
    "CL",
    "CO",
    "CR",
    "CU",
    "CW", // Curaçao
    "DM",
    "DO",
    "EC",
    "FK", // Falkland Islands
    "GD",
    "GF", // French Guiana
    "GL", // Greenland
    "GP", // Guadeloupe
    "GS", // South Georgia and the South Sandwich Islands
    "GT",
    "GY",
    "HN",
    "HT",
    "JM",
    "KN",
    "KY",
    "LC",
    "MF", // Saint Martin (French)
    "MQ", // Martinique
    "MS", // Montserrat
    "MX",
    "NI",
    "PA",
    "PE",
    "PM", // Saint Pierre and Miquelon
    "PR",
    "PY",
    "SR",
    "SV",
    "SX", // Sint Maarten
    "TC",
    "TT",
    "UM", // US Minor Outlying Islands (Navassa is Caribbean)
    "US",
    "UY",
    "VC",
    "VE",
    "VG",
    "VI",
)
