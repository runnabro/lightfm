package com.lightfm.radio

/**
 * Facility call change: FCC now uses [current], catalogs / Radio Browser may still name [former].
 * kHz-scoped so WEPN 1050 cannot take ESPN 880 / WHSQ.
 */
internal data class AmCallRemap(
    val current: String,
    val former: String,
    val khz: Int,
)

/**
 * Bundled `am_call_remaps.txt` (`former\tcurrent\tkHz`). Catalog lookup for the FCC call also
 * tries the former `CALL-AM` key on that kHz. Radio Browser complete-token match treats former
 * and current as the same licensee there. Does not leftover-pack empty ticks.
 */
internal object AmCallRemaps {

    fun parse(bytes: ByteArray?): List<AmCallRemap> {
        if (bytes == null) return emptyList()
        val out = ArrayList<AmCallRemap>()
        val seen = HashSet<String>()
        for (raw in String(bytes, Charsets.UTF_8).lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split('\t')
            if (parts.size < 3) continue
            val former = UsFmStreamRules.callBase(parts[0])
            val current = UsFmStreamRules.callBase(parts[1])
            val khz = parts[2].trim().toIntOrNull() ?: continue
            if (!isUsAmCall(former) || !isUsAmCall(current)) continue
            if (former == current) continue
            if (!isUsAmKhz(khz)) continue
            val id = "$former->$current@$khz"
            if (!seen.add(id)) continue
            out.add(AmCallRemap(current = current, former = former, khz = khz))
        }
        return out
    }

    /** Former calls to try when looking up [current] at [khz] in US stream catalogs. */
    fun formerCalls(current: String, khz: Int, remaps: List<AmCallRemap>): List<String> {
        val base = UsFmStreamRules.callBase(current)
        if (base.length < 3) return emptyList()
        return remaps.mapNotNull { r ->
            if (r.khz == khz && r.current == base) r.former else null
        }
    }

    /**
     * Complete-token bases that count as this licensee on [khz]: the call itself, plus former
     * or current partners in the remap file. Other kHz stay unmatched (KJR ≠ KJRG).
     */
    fun ownBases(call: String, khz: Int?, remaps: List<AmCallRemap>): Set<String> {
        val base = UsFmStreamRules.callBase(call)
        if (base.length < 3) return emptySet()
        val out = LinkedHashSet<String>()
        out.add(base)
        if (khz == null) return out
        for (r in remaps) {
            if (r.khz != khz) continue
            if (r.current == base) out.add(r.former)
            if (r.former == base) out.add(r.current)
        }
        return out
    }

    private fun isUsAmCall(base: String): Boolean =
        base.length in 3..4 && (base.startsWith("K") || base.startsWith("W")) &&
            base.all { it.isLetter() }

    private fun isUsAmKhz(khz: Int): Boolean = khz in 540..1700 && khz % 10 == 0
}
