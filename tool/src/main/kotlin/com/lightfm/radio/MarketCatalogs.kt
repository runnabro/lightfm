package com.lightfm.radio

/**
 * Optional per-country overlay on the generic Radio Browser path: a license table (true channels)
 * plus stream pins. US/GB/IE are the first three overlays; CA/JP/AU ship `{cc}_am.txt` on the
 * generic path. Any other ISO2 can drop in `{cc}_fm.txt` / `{cc}_am.txt` + `{cc}_streams*.txt`
 * (FM) and `{cc}_am_streams*.txt` (AM) without a new dial builder.
 */
internal data class MarketOverlay(
    val amLicenseStations: List<OfcomStation> = emptyList(),
    val amStreamOverrides: Map<String, StreamOverride> = emptyMap(),
    val bbcStreamOverrides: Map<String, StreamOverride> = emptyMap(),
    val countryCode: String,
    val fccAmStations: List<FccStation> = emptyList(),
    val fccStations: List<FccStation> = emptyList(),
    val licenseStations: List<OfcomStation> = emptyList(),
    val rteStreamOverrides: Map<String, StreamOverride> = emptyMap(),
    val streamOverrides: Map<String, StreamOverride> = emptyMap(),
    val usStreamCatalog: UsStreamCatalog? = null,
) {
    /** GB/IE/US keep FM+BBC+RTÉ pins on AM; generic overlays use `{cc}_am_streams*` only. */
    val amDialPins: Map<String, StreamOverride>
        get() = when (countryCode) {
            "GB", "IE", "US" -> streamOverrides + bbcStreamOverrides + rteStreamOverrides +
                amStreamOverrides
            else -> amStreamOverrides
        }
    val hasAmLicenseTable: Boolean get() = fccAmStations.isNotEmpty() || amLicenseStations.isNotEmpty()
    val hasLicenseTable: Boolean get() = fccStations.isNotEmpty() || licenseStations.isNotEmpty()
}

internal object MarketCatalogs {

    /** Countries that ship a bundled transmitter table (offline dial from coords alone). */
    val BUNDLED_LICENSE_COUNTRIES = setOf("GB", "IE", "US")

    fun hasBundledLicenseTable(countryCode: String?): Boolean {
        val cc = countryCode?.uppercase()
        return cc == null || cc in BUNDLED_LICENSE_COUNTRIES
    }

    fun load(countryCode: String?, readAsset: (String) -> ByteArray?): MarketOverlay {
        val cc = countryCode?.uppercase() ?: "US"
        return when (cc) {
            "GB" -> loadGb(readAsset)
            "IE" -> loadIe(readAsset)
            "US" -> loadUs(readAsset)
            else -> loadGeneric(cc, readAsset)
        }
    }

    private fun loadUs(readAsset: (String) -> ByteArray?): MarketOverlay = MarketOverlay(
        amLicenseStations = OfcomStations.parse(readAsset("us_am.txt")),
        countryCode = "US",
        fccAmStations = FccStations.parse(readAsset("fcc_am.csv")),
        fccStations = FccStations.parse(readAsset("fcc_fm.csv")),
        usStreamCatalog = UsStreamCatalog.from(
            readAsset("radiogarden_streams.txt"),
            readAsset("triton_streams.txt"),
            readAsset("npr_streams.txt"),
            readAsset("audacy_streams.txt"),
            readAsset("iheart_streams.txt"),
            readAsset("manual_streams.txt"),
            readAsset("simulcast_streams.txt"),
            remaps = readAsset("am_call_remaps.txt"),
        ),
    )

    private fun loadGb(readAsset: (String) -> ByteArray?): MarketOverlay = MarketOverlay(
        amLicenseStations = loadGbAm(readAsset),
        bbcStreamOverrides = StreamOverrides.parse(readAsset("bbc_uk_streams.txt")),
        countryCode = "GB",
        licenseStations = OfcomStations.parse(readAsset("ofcom_fm.txt")),
        // Map `+` keeps the right-hand entries on key collisions; pinned must be last.
        streamOverrides = StreamOverrides.parse(readAsset("bauer_uk_streams.txt")) +
            StreamOverrides.parse(readAsset("global_uk_streams.txt")) +
            StreamOverrides.parse(readAsset("community_uk_streams.generated.txt")) +
            StreamOverrides.parse(readAsset("community_uk_streams.pinned.txt")),
    )

    private fun loadIe(readAsset: (String) -> ByteArray?): MarketOverlay = MarketOverlay(
        amLicenseStations = OfcomStations.parse(readAsset("ie_am.txt")),
        countryCode = "IE",
        licenseStations = OfcomStations.parse(readAsset("ie_fm.txt")),
        rteStreamOverrides = StreamOverrides.parse(readAsset("rte_ie_streams.txt")),
        streamOverrides = StreamOverrides.parse(readAsset("ie_streams.generated.txt")) +
            StreamOverrides.parse(readAsset("ie_streams.pinned.txt")),
    )

    /** Optional `{cc}_fm.txt` / `{cc}_am.txt` + stream pins — same TSV shapes as Ofcom / IE. */
    private fun loadGeneric(cc: String, readAsset: (String) -> ByteArray?): MarketOverlay {
        val prefix = cc.lowercase()
        return MarketOverlay(
            amLicenseStations = OfcomStations.parse(readAsset("${prefix}_am.txt")),
            // AM-only: `{cc}_streams.pinned.txt` is still applied to FM via matchKey, which
            // strips "(FM)", so JOAK Radio 1 must not live there.
            amStreamOverrides = StreamOverrides.parse(readAsset("${prefix}_am_streams.txt")) +
                StreamOverrides.parse(readAsset("${prefix}_am_streams.generated.txt")) +
                StreamOverrides.parse(readAsset("${prefix}_am_streams.pinned.txt")),
            countryCode = cc,
            licenseStations = OfcomStations.parse(readAsset("${prefix}_fm.txt")),
            streamOverrides = StreamOverrides.parse(readAsset("${prefix}_streams.txt")) +
                StreamOverrides.parse(readAsset("${prefix}_streams.generated.txt")) +
                StreamOverrides.parse(readAsset("${prefix}_streams.pinned.txt")),
        )
    }

    /** Ofcom MF (`ofcom_am.txt`) if bundled; otherwise the generic `gb_am.txt` overlay. */
    private fun loadGbAm(readAsset: (String) -> ByteArray?): List<OfcomStation> {
        val ofcom = OfcomStations.parse(readAsset("ofcom_am.txt"))
        if (ofcom.isNotEmpty()) return ofcom
        return OfcomStations.parse(readAsset("gb_am.txt"))
    }
}
