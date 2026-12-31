package com.lightfm.radio

import kotlin.math.abs

/** AM leftover packing puts internet streams on real empty carriers — FM-only. */
internal fun isAmGrid(grid: DialGrid): Boolean = grid.step >= 1.0

/**
 * Shared international-dial helpers: overlay pins on Radio Browser rows, then pack leftover
 * streamable stations onto empty **FM** channels. AM never packs leftovers — only licensees
 * and Radio Browser rows whose AM kHz parsed onto a real tick. Empty AM ticks stay empty
 * (static); packing leftovers onto real kHz recreates the wrong-station-on-a-real-channel
 * failure.
 */
internal object DialAssembly {

    const val AM_RADIUS_KM = 90.0

    fun applyPins(stations: List<Station>, pins: Map<String, StreamOverride>): List<Station> {
        if (pins.isEmpty() || stations.isEmpty()) return stations
        return stations.map { s ->
            val pin = pins[StreamOverrides.matchKey(s.name)] ?: return@map s
            s.copy(
                name = pin.name.ifBlank { s.name },
                url = pin.url,
            )
        }
    }

    /**
     * AM dial: nearby licensees (FCC / `{cc}_am.txt`) first, then Radio Browser only when the
     * title parsed to a region-valid kHz. Does not call [fillEmptySlots].
     *
     * An empty US FCC dump must not collapse the dial to Radio Browser-only: seed from
     * [lastAmSnapshot] (the last painted license ticks, including static holes) then attach
     * streams as usual. Snapshot rows outside [radiusKm] are dropped so a new city cannot
     * keep the previous market's holes.
     */
    fun buildAmDial(
        rb: List<Station>,
        grid: DialGrid,
        lat: Double?,
        lon: Double?,
        amLicenseStations: List<OfcomStation> = emptyList(),
        countryCode: String? = null,
        fccAmStations: List<FccStation> = emptyList(),
        lastAmSnapshot: Map<Int, Station> = emptyMap(),
        pins: Map<String, StreamOverride> = emptyMap(),
        radiusKm: Double = AM_RADIUS_KM,
        usStreamCatalog: UsStreamCatalog? = null,
    ): Map<Int, Station> {
        val dial = LinkedHashMap<Int, Station>()
        val amGrid = AmGrid.forCountry(countryCode)
        val remaps = usStreamCatalog?.amRemaps.orEmpty()
        val pinned = parseAmFromTitles(applyPins(rb, pins), amGrid, countryCode)
        if (lat != null && lon != null) {
            if (fccAmStations.isNotEmpty()) {
                for ((ch, f) in FccStations.nearAm(fccAmStations, lat, lon, radiusKm, amGrid)) {
                    val pin = usStreamCatalog?.overrideFor(f.callSign, f.frequency)
                    val khz = Math.round(f.frequency).toInt()
                    dial[ch] = Station(
                        callSign = f.callSign,
                        frequency = f.frequency,
                        frequencyKhz = khz,
                        lat = f.lat,
                        lon = f.lon,
                        name = pin?.name?.ifBlank { f.callSign } ?: f.callSign,
                        url = pin?.url.orEmpty(),
                        uuid = pin?.let { "ov_${StreamOverrides.streamKey(f.callSign)}" } ?: f.callSign,
                    )
                }
            } else if (usesUsFccAmSnapshot(countryCode)) {
                seedAmSnapshot(dial, lastAmSnapshot, lat, lon, radiusKm, usStreamCatalog)
            }
            if (amLicenseStations.isNotEmpty()) {
                for ((ch, t) in OfcomStations.near(amLicenseStations, lat, lon, radiusKm, grid)) {
                    if (ch in dial) continue
                    val pin = pins[StreamOverrides.matchKey(t.name)]
                    val khz = Math.round(t.frequency).toInt()
                    dial[ch] = Station(
                        callSign = amOverlayCallSign(t.name, countryCode),
                        frequency = t.frequency,
                        frequencyKhz = khz,
                        lat = t.lat,
                        lon = t.lon,
                        name = pin?.name?.ifBlank { t.name } ?: t.name,
                        url = pin?.url.orEmpty(),
                        uuid = pin?.let { "ov_${StreamOverrides.streamKey(t.name)}" } ?: t.name,
                    )
                }
            }
        }
        fillParsedAmKhz(
            dial,
            pinned,
            grid,
            remaps,
            refreshExisting = fccAmStations.isEmpty() && usesUsFccAmSnapshot(countryCode) && dial.isNotEmpty(),
        )
        return dial
    }

    /** Last painted US AM ticks when the bundled FCC table parsed to zero rows. */
    private fun seedAmSnapshot(
        dial: MutableMap<Int, Station>,
        snapshot: Map<Int, Station>,
        lat: Double,
        lon: Double,
        radiusKm: Double,
        usStreamCatalog: UsStreamCatalog?,
    ) {
        if (snapshot.isEmpty()) return
        for ((ch, s) in snapshot) {
            val slat = s.lat ?: continue
            val slon = s.lon ?: continue
            if (haversineKm(lat, lon, slat, slon) > radiusKm) continue
            val freq = s.frequency ?: s.frequencyKhz?.toDouble()
            val call = s.callSign?.takeIf { it.isNotBlank() }
            val pin = if (call != null && freq != null) usStreamCatalog?.overrideFor(call, freq) else null
            dial[ch] = if (pin != null && call != null) {
                s.copy(
                    name = pin.name.ifBlank { s.name },
                    url = pin.url,
                    uuid = "ov_${StreamOverrides.streamKey(call)}",
                )
            } else {
                s
            }
        }
    }

    /** Copy region-valid AM kHz from titles onto [Station.frequencyKhz] when missing. */
    private fun parseAmFromTitles(
        stations: List<Station>,
        amGrid: AmGrid,
        countryCode: String?,
    ): List<Station> =
        stations.map { s ->
            val khz = s.frequencyKhz ?: parseAmKhz(s.name, amGrid, countryCode, s.tags)
            if (khz != null) s.copy(frequency = khz.toDouble(), frequencyKhz = khz) else s
        }

    /**
     * Place Radio Browser rows onto empty AM ticks when [Station.frequency] is integer kHz on
     * [grid]. Occupied ticks take a stream after complete-token match, then unique-on-channel
     * (exactly one remaining row on that kHz that names this call or names no other call).
     * Overlay MW brands without kHz attach by name before unique-on-channel. Never invents a kHz
     * and never leftover-packs.
     */
    fun fillParsedAmKhz(
        dial: MutableMap<Int, Station>,
        rb: List<Station>,
        grid: DialGrid,
        remaps: List<AmCallRemap> = emptyList(),
        refreshExisting: Boolean = false,
    ) {
        val usedUuids = HashSet<String>()
        for (s in rb) {
            if (amMwBrandIsSibling(s.name, s.tags)) continue
            if (s.uuid in usedUuids) continue
            val khz = amKhzOf(s) ?: continue
            val ch = exactChannelForKhz(grid, khz) ?: continue
            val existing = dial[ch]
            if (existing == null) {
                dial[ch] = s.copy(frequency = khz.toDouble(), frequencyKhz = khz)
                usedUuids.add(s.uuid)
                continue
            }
            if (!s.hasStream || !amLicenseeMatchesRb(existing, s, remaps)) continue
            if (existing.hasStream &&
                (!refreshExisting || isBundledAmOverride(existing) || existing.uuid in usedUuids)
            ) {
                continue
            }
            dial[ch] = existing.copy(uuid = s.uuid, url = s.url)
            usedUuids.add(s.uuid)
        }
        attachUnparsedMwBrands(dial, rb, remaps)
        attachUniqueOnChannel(dial, rb, grid, usedUuids, remaps, refreshExisting)
    }

    fun fillEmptySlots(
        dial: MutableMap<Int, Station>,
        rb: List<Station>,
        grid: DialGrid,
        lat: Double?,
        lon: Double?,
        packLeftovers: Boolean = true,
    ) {
        if (!packLeftovers || isAmGrid(grid)) return
        val usedUuids = HashSet<String>()
        val usedUrls = HashSet<String>()
        for (s in dial.values) {
            usedUuids.add(s.uuid)
            if (s.url.startsWith("https://")) usedUrls.add(s.url)
        }
        val ranked = rb.asSequence()
            .filter { it.hasStream }
            .sortedBy { s ->
                if (lat != null && lon != null && s.lat != null && s.lon != null) {
                    haversineKm(lat, lon, s.lat, s.lon)
                } else Double.MAX_VALUE
            }
            .toList()
        var i = 0
        for (ch in 0..grid.lastChannel) {
            if (ch in dial) continue
            while (i < ranked.size) {
                val s = ranked[i++]
                if (s.uuid in usedUuids) continue
                if (s.url in usedUrls) continue
                if (s.frequency?.let(grid::channelForFrequency) != null) continue
                dial[ch] = s.copy(frequency = grid.channelFrequency(ch))
                usedUuids.add(s.uuid)
                usedUrls.add(s.url)
                break
            }
        }
    }
}

/** US (and null-country fallback) paint from bundled `fcc_am.csv`; an empty dump keeps the snapshot. */
internal fun usesUsFccAmSnapshot(countryCode: String?): Boolean =
    countryCode.isNullOrBlank() || countryCode.equals("US", ignoreCase = true)

/** Previous AM map is only US FCC; a CA border dial must not seed US ticks. */
internal fun usFccAmSnapshotToReuse(
    lastCountryCode: String?,
    lastAmSnapshot: Map<Int, Station>,
): Map<Int, Station> =
    if (usesUsFccAmSnapshot(lastCountryCode)) lastAmSnapshot else emptyMap()

internal fun isBundledAmOverride(station: Station): Boolean = station.uuid.startsWith("ov_")

/** Integer kHz on [Station.frequencyKhz], or kHz stored on [Station.frequency]; FM MHz is never AM. */
internal fun amKhzOf(station: Station): Int? {
    station.frequencyKhz?.let { return it }
    val f = station.frequency ?: return null
    if (f in 76.0..108.0) return null
    val khz = f.toInt()
    if (abs(khz - f) > 0.01) return null
    return khz
}

/** Call/name overlap so 810 WGY cannot supply KSFO's stream. Empty ticks still take parsed kHz. */
internal fun amLicenseeMatchesRb(
    licensee: Station,
    rb: Station,
    remaps: List<AmCallRemap> = emptyList(),
): Boolean {
    if (amMwBrandIsSibling(rb.name, rb.tags)) return false
    val hay = "${rb.name} ${rb.tags.orEmpty()}"
    if (amNhkr1Row(rb.name, rb.tags)) return amNhkr1IdentifiesLicensee(licensee, hay)
    val alias = amMwBrandAliasCall(hay)
    if (alias != null) return licenseeOwnCall(licensee) == alias
    val call = licensee.callSign?.takeIf { it.isNotBlank() }
    if (call != null) return amCallTokenMatches(call, hay, amKhzOf(licensee), remaps)
    return amBrandNameAffinity(licensee.name, hay)
}

/** ISED CA / MIC JP / ACMA AU overlay names are calls; Ofcom MF names are brands. */
internal fun amOverlayCallSign(name: String, countryCode: String?): String? {
    if (name.isBlank()) return null
    val cc = countryCode?.uppercase() ?: return null
    return if (cc == "CA" || cc == "JP" || cc == "AU") name else null
}

/** NHK AM / Radio 1: JO*K keys, JO*G locals (JOTG), JO*P (JOFP). JOKR / JOQR / JOAM are not. */
private val AM_JP_RADIO1_CALL = Regex("^JO[A-Z][KGP]$")

internal fun amJpRadio1Licensee(licensee: Station): Boolean {
    val call = licensee.callSign?.takeIf { it.isNotBlank() } ?: licensee.name
    return AM_JP_RADIO1_CALL.matches(UsFmStreamRules.callBase(call))
}

internal fun amUnparsedNhkr1(name: String, tags: String? = null): Boolean {
    if (!amKeepUnparsedMwBrand(name, tags)) return false
    val n = name.uppercase().trim()
    val tagText = tags?.uppercase()?.trim().orEmpty()
    return n.startsWith("NHK") || tagText.startsWith("NHK")
}

/** Parsed kHz rows ("1071 NHK Radio 1 Hiroshima" / "1071 NHK AM Hiroshima"). */
private val AM_NHKR1_BRAND = Regex("""(?<![A-Z0-9])NHK\s+(?:RADIO\s+1|AM)(?![A-Z0-9])""")

internal fun amNhkr1Row(name: String, tags: String? = null): Boolean {
    if (amMwBrandIsSibling(name, tags)) return false
    val n = name.uppercase()
    val tagText = tags?.uppercase().orEmpty()
    return AM_NHKR1_BRAND.containsMatchIn(n) || AM_NHKR1_BRAND.containsMatchIn(tagText)
}

/** ABC Sydney / ABC Radio Sydney is 2BL; unique-on-channel must not give it to 6KP 702. */
private val AM_ABC_SYDNEY = Regex("""(?<![A-Z0-9])ABC(?:\s+RADIO)?\s+SYDNEY(?![A-Z0-9])""")
private const val AM_ABC_SYDNEY_CALL = "2BL"

internal fun amMwBrandAliasCall(hay: String): String? {
    val n = hay.uppercase()
    return if (AM_ABC_SYDNEY.containsMatchIn(n)) AM_ABC_SYDNEY_CALL else null
}

private val AM_NHKR1_REGION_CALLS = listOf(
    Regex("(?<![A-Z0-9])FUKUOKA(?![A-Z0-9])|福岡") to "JOLK",
    Regex("(?<![A-Z0-9])HIROSHIMA(?![A-Z0-9])|広島") to "JOFK",
    Regex("(?<![A-Z0-9])MATSUYAMA(?![A-Z0-9])|松山") to "JOZK",
    Regex("(?<![A-Z0-9])NAGOYA(?![A-Z0-9])|名古屋") to "JOCK",
    Regex("(?<![A-Z0-9])OSAKA(?![A-Z0-9])|大阪") to "JOBK",
    Regex("(?<![A-Z0-9])SAPPORO(?![A-Z0-9])|札幌") to "JOIK",
    Regex("(?<![A-Z0-9])SENDAI(?![A-Z0-9])|仙台") to "JOHK",
    Regex("(?<![A-Z0-9])TOKYO(?![A-Z0-9])|東京") to "JOAK",
)

internal fun amNhkr1RegionCall(hay: String): String? {
    val n = hay.uppercase()
    val hits = LinkedHashSet<String>()
    for ((re, call) in AM_NHKR1_REGION_CALLS) {
        if (re.containsMatchIn(hay) || re.containsMatchIn(n)) hits.add(call)
    }
    return hits.singleOrNull()
}

/** JO* tokens only; WEB and other KW tags are not NHK identity. */
private val AM_JP_CALL_TOKEN = Regex("^JO[A-Z]{2,3}$")

/** JONK-AM → JONK after callBase yields JONKAM; bare JOAM stays JOAM. */
internal fun amJpCallWithoutAmSuffix(token: String): String? {
    if (AM_JP_CALL_TOKEN.matches(token)) return token
    if (token.endsWith("AM")) {
        val base = token.removeSuffix("AM")
        if (AM_JP_CALL_TOKEN.matches(base)) return base
    }
    return null
}

internal fun amNhkr1NamedJpCalls(hay: String): Set<String> {
    val out = LinkedHashSet<String>()
    for (tok in amCompleteCallTokens(hay)) {
        amJpCallWithoutAmSuffix(tok)?.let { out.add(it) }
    }
    return out
}

internal fun amNhkr1IdentifiesLicensee(licensee: Station, hay: String): Boolean {
    if (!amJpRadio1Licensee(licensee)) return false
    val own = licenseeOwnCall(licensee)
    val named = amNhkr1NamedJpCalls(hay)
    if (named.size > 1) return false
    if (named.size == 1) return own in named
    val region = amNhkr1RegionCall(hay) ?: return false
    return region == own
}

private fun licenseeOwnCall(licensee: Station): String =
    UsFmStreamRules.callBase(
        licensee.callSign?.takeIf { it.isNotBlank() } ?: licensee.name,
    )

/**
 * After complete-token match, a licensee with no URL may take the only remaining
 * Radio Browser row on that kHz when it names this call or names no other call.
 */
internal fun amUniqueOnChannelMayAttach(
    licensee: Station,
    rb: Station,
    remaps: List<AmCallRemap> = emptyList(),
): Boolean {
    if (amMwBrandIsSibling(rb.name, rb.tags)) return false
    if (amLicenseeMatchesRb(licensee, rb, remaps)) return true
    if (amNhkr1Row(rb.name, rb.tags)) return false
    return !amRbNamesOtherCall(licensee, rb, remaps)
}

internal fun amRbNamesOtherCall(
    licensee: Station,
    rb: Station,
    remaps: List<AmCallRemap> = emptyList(),
): Boolean {
    val hay = "${rb.name} ${rb.tags.orEmpty()}"
    val own = licenseeCallBases(licensee, remaps)
    val alias = amMwBrandAliasCall(hay)
    if (alias != null && alias !in own) return true
    val rbCalls = amCompleteCallTokens(hay)
    if (rbCalls.isEmpty()) return false
    val current = licensee.callSign?.takeIf { it.isNotBlank() }?.let { UsFmStreamRules.callBase(it) }
        ?: UsFmStreamRules.callBase(licensee.name)
    val former = own.filter { it != current }.toSet()
    if (amHayNamesFormerFm(hay, former)) return true
    return rbCalls.any { it !in own }
}

private fun licenseeCallBases(licensee: Station, remaps: List<AmCallRemap>): Set<String> {
    val khz = amKhzOf(licensee)
    val out = LinkedHashSet<String>()
    licensee.callSign?.takeIf { it.isNotBlank() }?.let {
        out.addAll(AmCallRemaps.ownBases(it, khz, remaps))
    }
    out.addAll(AmCallRemaps.ownBases(licensee.name, khz, remaps))
    return out
}

private fun attachUniqueOnChannel(
    dial: MutableMap<Int, Station>,
    rb: List<Station>,
    grid: DialGrid,
    usedUuids: Set<String>,
    remaps: List<AmCallRemap>,
    refreshExisting: Boolean = false,
) {
    val byKhz = HashMap<Int, MutableList<Station>>()
    for (s in rb) {
        if (!s.hasStream || s.uuid in usedUuids) continue
        if (amMwBrandIsSibling(s.name, s.tags)) continue
        val khz = amKhzOf(s) ?: continue
        if (exactChannelForKhz(grid, khz) == null) continue
        byKhz.getOrPut(khz) { ArrayList() }.add(s)
    }
    val channels = dial.keys.toList()
    for (ch in channels) {
        val existing = dial[ch] ?: continue
        if (existing.hasStream) {
            if (!refreshExisting || isBundledAmOverride(existing) || existing.uuid in usedUuids) continue
        }
        val khz = amKhzOf(existing) ?: continue
        val candidates = byKhz[khz] ?: continue
        if (candidates.size != 1) continue
        val s = candidates[0]
        if (!amUniqueOnChannelMayAttach(existing, s, remaps)) continue
        dial[ch] = existing.copy(uuid = s.uuid, url = s.url)
    }
}

/** Overlay ticks (Talk Sport, BBC Radio 5 live) take a matching MW brand that omitted kHz. */
private fun attachUnparsedMwBrands(
    dial: MutableMap<Int, Station>,
    rb: List<Station>,
    remaps: List<AmCallRemap>,
) {
    val brands = rb.filter { it.hasStream && amKhzOf(it) == null }
    if (brands.isEmpty()) return
    val channels = dial.keys.toList()
    for (ch in channels) {
        val existing = dial[ch] ?: continue
        if (existing.hasStream) continue
        val hit = brands.firstOrNull {
            amKeepUnparsedMwBrand(it.name, it.tags) && amLicenseeMatchesRb(existing, it, remaps)
        } ?: continue
        dial[ch] = existing.copy(uuid = hit.uuid, url = hit.url)
    }
}

/** Keep CBKF-1 whole, including inside CBKF-1-690 / 690-CBKF-1; also CFRB / KJR. */
private val AM_TOKEN_SPLIT = Regex("[^A-Z0-9-]+")

/** KJR matches "950 KJR" / "KJR-AM", not KJRG. */
internal fun amCallTokenMatches(
    call: String,
    candidate: String,
    khz: Int? = null,
    remaps: List<AmCallRemap> = emptyList(),
): Boolean {
    val current = UsFmStreamRules.callBase(call)
    val bases = AmCallRemaps.ownBases(call, khz, remaps)
    if (bases.isEmpty()) return false
    val former = bases.filter { it != current }.toSet()
    val want = HashSet<String>()
    for (base in bases) {
        want.add(base)
        want.add("${base}AM")
        if (base !in former) want.add("${base}FM")
    }
    if (amHayNamesFormerFm(candidate, former)) return false
    for (rawTok in amCandidateRawTokens(candidate)) {
        val windows = if ('-' in rawTok) hyphenWindows(rawTok) else sequenceOf(rawTok)
        if (windows.any { tok -> tok in want || StreamOverrides.matchKey(tok) in want }) return true
    }
    return false
}

internal fun amBrandNameAffinity(licensee: String, candidate: String): Boolean {
    val a = StreamOverrides.matchKey(licensee)
    val b = StreamOverrides.matchKey(candidate)
    if (a.isEmpty() || b.isEmpty()) return false
    if (a == b) return true
    if (a.length >= 6 && (b.contains(a) || a.contains(b))) return true
    val want = setOf(a, "${a}AM", "${a}FM")
    return amCandidateTokens(candidate).any { tok ->
        tok in want || StreamOverrides.matchKey(tok) in want
    }
}

private fun amCandidateRawTokens(candidate: String): Sequence<String> =
    candidate.uppercase().splitToSequence(AM_TOKEN_SPLIT).filter { it.isNotEmpty() }

private fun amCandidateTokens(candidate: String): Sequence<String> =
    amCandidateRawTokens(candidate).flatMap { tok ->
        if ('-' in tok) hyphenWindows(tok) else sequenceOf(tok)
    }

/** WMAL-FM / WMALFM is a separate FM service, not the former AM call. */
private fun amTokenIsExplicitFm(tok: String): Boolean {
    val key = StreamOverrides.streamKey(tok)
    if (!key.endsWith("FM")) return false
    val prefix = key.dropLast(2)
    return prefix.length in 3..4 && prefix[0] in "KWNX" && prefix.all { it.isLetter() } &&
        UsFmStreamRules.callBase(tok) == prefix
}

/** `630-WMAL-FM` / `WMAL-FM-HD1` still expose a former FM suffix in a hyphen window. */
private fun amTokenOrWindowsNameFormerFm(rawTok: String, former: Set<String>): Boolean {
    if (former.isEmpty()) return false
    val windows = if ('-' in rawTok) hyphenWindows(rawTok) else sequenceOf(rawTok)
    return windows.any { tok ->
        amTokenIsExplicitFm(tok) && UsFmStreamRules.callBase(tok) in former
    }
}

/**
 * Former AM aliases must not match a separate FM service: hyphen/glued (`WMAL-FM`,
 * `WMALFM`), space-separated (`WMAL FM`), or a bare alias next to an FM MHz (`105.9 WMAL`).
 * FM MHz in another `/` or `|` segment (`KGO 810 AM / FM 99.9`) is not that FM service.
 */
private fun amHayNamesFormerFm(hay: String, former: Set<String>): Boolean {
    if (former.isEmpty()) return false
    val n = hay.uppercase()
    if (amCandidateRawTokens(n).any { amTokenOrWindowsNameFormerFm(it, former) }) return true
    for (base in former) {
        val re = Regex("(?<![A-Z])${Regex.escape(base)}(?:-AM|-FM|AM|FM)?(?![A-Z])")
        for (m in re.findAll(n)) {
            if (amTokenIsExplicitFm(m.value)) return true
            if (callHasAttachedFm(n, m.range)) return true
            val key = StreamOverrides.streamKey(m.value)
            val amSuffixed = key.endsWith("AM") && UsFmStreamRules.callBase(m.value) == base
            val segment = amSlashSegment(n, m.range)
            if (!amSuffixed && UsFmStreamRules.fmFrequenciesInTitle(segment).isNotEmpty()) return true
        }
    }
    return false
}

/** `/` and `|` split AM/FM simulcast titles so an FM MHz in the other segment does not veto. */
private fun amSlashSegment(text: String, range: IntRange): String {
    val breaks = charArrayOf('/', '|')
    val start = text.lastIndexOfAny(breaks, range.first).let { if (it < 0) 0 else it + 1 }
    val end = text.indexOfAny(breaks, range.last + 1).let { if (it < 0) text.length else it }
    return text.substring(start, end)
}

/** CBKF-1-690 yields CBKF-1; 690-CBKF-1 yields CBKF-1; CFRB-1010 still yields CFRB. */
private fun hyphenWindows(tok: String): Sequence<String> {
    val parts = tok.split('-').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return emptySequence()
    return sequence {
        for (i in parts.indices) {
            var joined = parts[i]
            yield(joined)
            for (j in i + 1 until parts.size) {
                joined += "-${parts[j]}"
                yield(joined)
            }
        }
    }
}

internal fun exactChannelForKhz(grid: DialGrid, khz: Int): Int? {
    val ch = grid.channelForFrequency(khz.toDouble()) ?: return null
    if (abs(grid.channelFrequency(ch) - khz) > 0.01) return null
    return ch
}
