"""Ofcom ↔ Radio Browser matching helpers (mirrors app logic in HomeViewModel / StreamOverrides)."""
from __future__ import annotations

import re
import unicodedata
from collections import defaultdict

FM_FREQ_RE = re.compile(r"(?<!\d)(8[7-9]|9\d|10[0-7])\.(\d)(?!\d)")
UNPLAYABLE_STREAM = re.compile(r"\.(pls|m3u|mpd|ism|isml)(\?.*)?$", re.I)

UK_PREFIXES = (
    "GREATESTHITSRADIO",
    "ABSOLUTERADIO",
    "ABSOLUTE",
    "RADIOX",
    "CLASSICFM",
    "SMOOTH",
    "CAPITAL",
    "HEART",
    "GOLD",
    "LBC",
    "TALKSPORT",
)


def normalize_key(name: str) -> str:
    folded = unicodedata.normalize("NFD", name.upper())
    folded = "".join(ch for ch in folded if unicodedata.category(ch) != "Mn")
    return re.sub(r"[^A-Z0-9]", "", folded)


def strip_ofcom_suffix(raw: str) -> str:
    s = raw.strip()
    s = re.sub(r"\s*\(FM\)\s*$", "", s, flags=re.I)
    s = re.sub(r"\s*\(AM\)\s*$", "", s, flags=re.I)
    return s


def match_key(raw: str) -> str:
    return normalize_key(strip_ofcom_suffix(raw))


def rb_search_name(ofcom_name: str) -> str:
    """Query text for Radio Browser (Ofcom strings often include a trailing (FM))."""
    return strip_ofcom_suffix(ofcom_name)


def parse_frequency_mhz(title: str) -> float | None:
    m = FM_FREQ_RE.search(title)
    if not m:
        return None
    f = int(m.group(1)) + int(m.group(2)) / 10.0
    return f if 87.5 <= f <= 108.0 else None


def bbc_bundle_key(key: str) -> str | None:
    if not key.startswith("BBC"):
        return "WORLDSERVICE" if "WORLDSERVICE" in key else None
    m = re.search(r"BBCRADIO(\d)", key)
    if m:
        return f"BBCRADIO{m.group(1)}"
    if "6MUSIC" in key:
        return "BBCRADIO6MUSIC"
    if "5LIVE" in key or "RADIO5" in key:
        return "BBCRADIO5LIVE"
    if "WORLDSERVICE" in key:
        return "WORLDSERVICE"
    return None


def rb_name_affinity(licensee: str, candidate: str) -> int:
    a = match_key(licensee)
    b = match_key(candidate)
    if a == b:
        return 100
    if a.startswith("BBC") and b.startswith("BBC"):
        an = re.search(r"\d", a)
        bn = re.search(r"\d", b)
        if an and bn and an.group(0) == bn.group(0):
            return 80
    if len(a) >= 6 and (b in a or a in b):
        return 40
    return 0


def alias_bundle_key(key: str, freq_mhz: float) -> str | None:
    if "CAPITALXTRA" in key:
        return "CAPITALXTRAUK"
    if "COOLFMDOWNTOWN" in key:
        return "COOLFM" if freq_mhz <= 97.6 else "DOWNTOWNRADIO"
    if key == "MAGIC":
        return "MAGICRADIO"
    if key.startswith("MORAYFIRTH"):
        return "MFR"
    if "GREATESTHITS" in key:
        return "GREATESTHITSRADIO"
    if "HITSRADIO" in key or key == "HITS":
        return "HITSRADIO"
    return None


def is_covered_by_bundles(
    ofcom_name: str,
    freq_mhz: float,
    bundle_keys: set[str],
    bbc_keys: set[str],
) -> bool:
    key = match_key(ofcom_name)
    bbc = bbc_bundle_key(key)
    if bbc and bbc in bbc_keys:
        return True
    if key in bundle_keys:
        return True
    alias = alias_bundle_key(key, freq_mhz)
    if alias and alias in bundle_keys:
        return True
    for prefix in UK_PREFIXES:
        if prefix == "CAPITAL" and "CAPITALXTRA" in key:
            continue
        if key.startswith(prefix) and prefix in bundle_keys:
            return True
    return False


def is_stable_bundle_url(url: str) -> bool:
    """Reject short-lived signed redirects (e.g. aiir `zt=` JWT) unsuitable for offline bundles."""
    low = url.lower()
    if "zt=ey" in low or "&zt=" in low or "?zt=" in low:
        return False
    if "eyjhbgci" in low:
        return False
    return True


def ofcom_rb_title_match(ofcom_name: str, rb_title: str, freq_mhz: float) -> bool:
    """Exact Ofcom↔RB names, plus MHz-prefixed/suffixed decorations (not substring collisions)."""
    if match_key(rb_title) == match_key(ofcom_name):
        parsed = parse_frequency_mhz(rb_title)
        return parsed is None or abs(parsed - freq_mhz) <= 0.15
    parsed = parse_frequency_mhz(rb_title)
    if parsed is None or abs(parsed - freq_mhz) > 0.15:
        return False
    stripped = re.sub(r"^(?:8[7-9]|9\d|10[0-7])\.\d\s*", "", rb_title.strip(), count=1)
    if match_key(stripped) == match_key(ofcom_name):
        return True
    stripped_tail = re.sub(
        r"\s*(?:8[7-9]|9\d|10[0-7])\.\d\s*FM\s*$",
        "",
        rb_title.strip(),
        flags=re.I,
    )
    return stripped_tail != rb_title.strip() and match_key(stripped_tail) == match_key(ofcom_name)


def playable_https_url(url: str) -> bool:
    u = url.strip()
    if not u.startswith("https://"):
        return False
    if UNPLAYABLE_STREAM.search(u):
        return False
    # Radio Garden listen links are HTML/302 hops, not stable direct mounts for ExoPlayer.
    if "radio.garden/" in u.lower():
        return False
    if not is_stable_bundle_url(u):
        return False
    return True


def pick_rb_match(ofcom_name: str, freq_mhz: float, candidates: list[dict]) -> tuple[dict, int] | None:
    """Best Radio Browser row for an Ofcom service, or None if ambiguous / weak."""
    scored: list[tuple[int, dict]] = []
    for row in candidates:
        url = (row.get("url_resolved") or row.get("url") or "").strip()
        if not playable_https_url(url):
            continue
        title = (row.get("name") or "").strip()
        if not title:
            continue
        if not ofcom_rb_title_match(ofcom_name, title, freq_mhz):
            continue
        scored.append((100, row))

    if not scored:
        return None
    scored.sort(key=lambda t: (-t[0], -(t[1].get("votes") or 0)))
    best_score = scored[0][0]
    best_rows = [r for s, r in scored if s == best_score]
    if len(best_rows) > 1 and best_score < 100:
        return None
    if best_score < 40:
        return None
    return scored[0][0], best_rows[0]


def unique_ofcom_services(rows: list[dict]) -> dict[str, float]:
    """Ofcom service name → representative FM frequency (mode)."""
    freq_counts: dict[str, dict[float, int]] = defaultdict(lambda: defaultdict(int))
    for row in rows:
        freq_counts[row["station"]][row["freq"]] += 1
    out: dict[str, float] = {}
    for name, counts in freq_counts.items():
        out[name] = max(counts.items(), key=lambda kv: kv[1])[0]
    return out