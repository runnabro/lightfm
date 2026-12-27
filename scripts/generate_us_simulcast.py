#!/usr/bin/env python3
"""Build simulcast_streams.txt: national Christian nets + branded FM sisters + boosters.

K-Love / Air1 / Family Radio / AFR / Relevant / Bott call signs come from
Wikipedia station lists (CC BY-SA), matched to fcc_fm.csv. AFR Talk and Hybrid
use separate mounts. Sister copies come from existing catalog titles that name
two FM frequencies (e.g. Que Buena 98.9/99.1). Boosters copy a stream we already
have when Wikipedia lists both calls on one dual-station infobox with one shared
brand, or when an uncovered last-letter sibling redirects to that parent. Only net-new
FCC calls are written.

AM sisters (and wiki AM network rows) copy only onto AM kHz as CALL-AM when
fcc_am.csv is present — never onto an FM tick (Family Radio SF AM 610 / KFRC 106.9).
"""
from __future__ import annotations

import json
import math
import re
import sys
import urllib.parse
import urllib.request
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "simulcast_streams.txt"

sys.path.insert(0, str(Path(__file__).resolve().parent))
from us_am_stream_keys import (  # noqa: E402
    am_catalog_key,
    am_khz_in_title,
    already_am_key_suffix,
    call_base as am_call_base,
    is_us_am_khz,
)

UA = "LightFM/1.2 (simulcast catalog regen; https://github.com/runnabro/lightfm)"
WIKI_API = "https://en.wikipedia.org/w/api.php?action=parse&page={page}&prop=wikitext&format=json"
WIKI_QUERY = "https://en.wikipedia.org/w/api.php"

KLOVE_URL = "https://maestro.emfcdn.com/stream_for/k-love/iheart/aac"
AIR1_URL = "https://maestro.emfcdn.com/stream_for/air1/iheart/aac"
FAMILY_WEST_URL = "https://ais-sa3.cdnstream1.com/2638_64.aac"
FAMILY_EAST_URL = "https://ais-sa3.cdnstream1.com/2640_64.aac"
AFR_TALK_URL = "https://mediaserver3.afa.net:8443/talk.mp3"
AFR_HYBRID_URL = "https://mediaserver3.afa.net:8443/music.mp3"
RELEVANT_URL = "https://playerservices.streamtheworld.com/api/livestream-redirect/RR_MAINAAC.aac"
BOTT_URL = "https://streaming.live365.com/a71179_2"

CALL_RE = re.compile(r"^[KWNX][A-Z]{2,3}$")
TRANSLATOR_RE = re.compile(r"^[KW]\d{3}[A-Z]{0,3}$")
FM_FREQ_RE = re.compile(r"(?<!\d)(8[7-9]|9\d|10[0-7])\.(\d)(?!\d)")
NON_ALNUM = re.compile(r"[^A-Z0-9]")
WIKI_ROW_RE = re.compile(
    r"! scope=\"row\" \|\s*(?:\[\[(?:[^|\]]*\|)?([^\]]+)\]\]|([A-Z0-9-]+))\s*"
    r"(?:\{\{[^}]+\}\}[^\n]*)?\n\|\s*([0-9]{2,3}(?:\.[0-9])?(?:-\d)?)",
    re.I,
)

EXISTING_CATALOGS = (
    "manual_streams.txt",
    "iheart_streams.txt",
    "audacy_streams.txt",
    "npr_streams.txt",
    "triton_streams.txt",
    "radiogarden_streams.txt",
)


def stream_key(raw: str) -> str:
    return NON_ALNUM.sub("", raw.upper())


def wiki_call(raw: str, *, strip_am: bool = False) -> str:
    s = raw.strip()
    s = re.sub(r"<[^>]+>", "", s)
    s = s.split("|")[-1].strip()
    s = re.sub(r"-HD\d+$", "", s, flags=re.I)
    s = re.sub(r"-(FM|LP)$", "", s, flags=re.I)
    if strip_am:
        s = re.sub(r"-AM$", "", s, flags=re.I)
    return stream_key(s)


def load_fcc(
    path: Path,
) -> tuple[dict[str, tuple[str, float, float, float]], dict[int, list[tuple[str, float, float, float]]]]:
    by_call: dict[str, tuple[str, float, float, float]] = {}
    by_freq: dict[int, list[tuple[str, float, float, float]]] = defaultdict(list)
    for line in path.read_text(encoding="utf-8").splitlines():
        p = line.split(",")
        if len(p) < 4:
            continue
        call = p[0].strip()
        try:
            freq, lat, lon = float(p[1]), float(p[2]), float(p[3])
        except ValueError:
            continue
        row = (call, freq, lat, lon)
        if call and call != "-":
            by_call.setdefault(stream_key(call), row)
        ch = round(freq * 10)
        by_freq[ch].append(row)
    return by_call, by_freq


def load_fcc_am(
    path: Path,
) -> tuple[dict[str, tuple[str, float, float, float]], dict[int, list[tuple[str, float, float, float]]]]:
    """Same TSV shape as fcc_fm.csv but frequency is integer kHz (810, not 0.81)."""
    by_call: dict[str, tuple[str, float, float, float]] = {}
    by_khz: dict[int, list[tuple[str, float, float, float]]] = defaultdict(list)
    if not path.exists() or path.stat().st_size == 0:
        return by_call, by_khz
    for line in path.read_text(encoding="utf-8").splitlines():
        p = line.split(",")
        if len(p) < 4:
            continue
        call = p[0].strip()
        try:
            freq, lat, lon = float(p[1]), float(p[2]), float(p[3])
        except ValueError:
            continue
        khz = int(round(freq))
        if not is_us_am_khz(khz):
            continue
        row = (call, float(khz), lat, lon)
        if call and call != "-":
            by_call.setdefault(am_call_base(call), row)
        by_khz[khz].append(row)
    return by_call, by_khz


def load_streams(path: Path) -> dict[str, tuple[str, str]]:
    out: dict[str, tuple[str, str]] = {}
    if not path.exists() or path.stat().st_size == 0:
        return out
    for line in path.read_text(encoding="utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) < 2 or not parts[1].strip().startswith("https://"):
            continue
        name = parts[2].strip() if len(parts) > 2 else parts[0]
        out[stream_key(parts[0])] = (parts[1].strip(), name)
    return out


def wiki_get(params: dict[str, str]) -> dict:
    q = urllib.parse.urlencode(params)
    req = urllib.request.Request(f"{WIKI_QUERY}?{q}", headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_wikitext(page: str) -> str:
    req = urllib.request.Request(
        WIKI_API.format(page=urllib.parse.quote(page)),
        headers={"User-Agent": UA},
    )
    with urllib.request.urlopen(req, timeout=60) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    return data["parse"]["wikitext"]["*"]


RH_CALL_RE = re.compile(
    r"(?:\{\{rh\}\}\s*\|\s*|!\s*)(?:\[\[(?:[^|\]]*\|)?)?([KWN][A-Z]{2,3}(?:-FM|-LP)?)",
    re.I,
)
LINK_CALL_RE = re.compile(
    r"\[\[(?:[^|\]]*\|)?([KWN][A-Z]{2,3}(?:-FM|-LP)?)[^\]]*\]\]",
    re.I,
)


def parse_wiki_network_rows(wikitext: str) -> list[tuple[str, float, str | None]]:
    """Family Radio / AFR / Bott / Relevant tables: `{{rh}} | CALL || 89.5 FM`."""
    rows: list[tuple[str, float, str | None]] = []
    for chunk in re.split(r"\n\|-", wikitext):
        if re.search(r"-HD\d", chunk, re.I):
            continue
        if TRANSLATOR_RE.search(chunk):
            continue
        if re.search(r"\b\d{3,4}\s*AM\b", chunk, re.I) and not re.search(r"\bFM\b", chunk, re.I):
            continue
        fm_m = FM_FREQ_RE.search(chunk)
        if not fm_m:
            continue
        freq = int(fm_m.group(1)) + int(fm_m.group(2)) / 10.0
        if not 87.5 <= freq <= 108.0:
            continue
        raw = None
        m = RH_CALL_RE.search(chunk)
        if m:
            raw = m.group(1)
        else:
            m = LINK_CALL_RE.search(chunk)
            if m:
                raw = m.group(1)
        if not raw:
            continue
        call = wiki_call(raw)
        if not CALL_RE.match(call) or TRANSLATOR_RE.match(call):
            continue
        kind = None
        if re.search(r"AFR\s+Talk", chunk, re.I):
            kind = "talk"
        elif re.search(r"AFR\s+Hybrid", chunk, re.I):
            kind = "hybrid"
        rows.append((call, freq, kind))
    return rows


def parse_wiki_network_am_rows(wikitext: str) -> list[tuple[str, int, str | None]]:
    """AM kHz wiki rows only. Never returned to the FM add_network path."""
    rows: list[tuple[str, int, str | None]] = []
    for chunk in re.split(r"\n\|-", wikitext):
        if re.search(r"-HD\d", chunk, re.I):
            continue
        if TRANSLATOR_RE.search(chunk):
            continue
        khz = None
        for m in re.finditer(r"\b([5-9]\d{2}|1[0-9]{3})\b", chunk):
            k = int(m.group(1))
            if is_us_am_khz(k):
                khz = k
                break
        if khz is None:
            continue
        if FM_FREQ_RE.search(chunk) and not re.search(r"\bAM\b", chunk, re.I):
            continue
        raw = None
        m = RH_CALL_RE.search(chunk)
        if m:
            raw = m.group(1)
        else:
            m = LINK_CALL_RE.search(chunk)
            if m:
                raw = m.group(1)
        if not raw:
            continue
        call = wiki_call(raw, strip_am=True)
        if not CALL_RE.match(call) or TRANSLATOR_RE.match(call):
            continue
        kind = None
        if re.search(r"AFR\s+Talk", chunk, re.I):
            kind = "talk"
        elif re.search(r"AFR\s+Hybrid", chunk, re.I):
            kind = "hybrid"
        rows.append((call, khz, kind))
    return rows


def add_network(
    *,
    rows: list[tuple[str, float, str | None]],
    fcc_by_call: dict[str, tuple[str, float, float, float]],
    covered: dict[str, tuple[str, str]],
    out: dict[str, tuple[str, str]],
    url_for,
) -> tuple[int, int, int]:
    added = skipped_covered = skipped_no_fcc = 0
    for call, freq, kind in rows:
        fcc = fcc_by_call.get(call)
        if fcc is None:
            skipped_no_fcc += 1
            continue
        if abs(fcc[1] - freq) > 0.15:
            continue
        if call in covered or call in out:
            skipped_covered += 1
            continue
        url, name = url_for(call, fcc, kind)
        out[call] = (url, name)
        added += 1
    return added, skipped_covered, skipped_no_fcc


def parse_wiki_full_power(wikitext: str) -> list[tuple[str, float]]:
    """Keep full-power / LPFM calls. Skip translators and HD subchannels.

    Wikipedia row colors are hints only (some full-power rows inherit the HD gray).
    """
    rows: list[tuple[str, float]] = []
    chunks = re.split(r"\n\|-", wikitext)
    for chunk in chunks:
        m = WIKI_ROW_RE.search(chunk)
        if not m:
            continue
        raw_call = m.group(1) or m.group(2)
        freq_s = m.group(3)
        if "-" in freq_s:
            continue
        if re.search(r"-HD\d+", raw_call, re.I):
            continue
        call = wiki_call(raw_call)
        if not CALL_RE.match(call) or TRANSLATOR_RE.match(call):
            continue
        freq = float(freq_s)
        if not 87.5 <= freq <= 108.0:
            continue
        rows.append((call, freq))
    return rows


def haversine_km(lat1, lon1, lat2, lon2) -> float:
    r = 6371.0
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dlat = math.radians(lat2 - lat1)
    dlon = math.radians(lon2 - lon1)
    a = math.sin(dlat / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dlon / 2) ** 2
    return 2 * r * math.asin(min(1.0, math.sqrt(a)))


def fm_freqs_in_title(title: str) -> list[float]:
    out = []
    for m in FM_FREQ_RE.finditer(title):
        freq = int(m.group(1)) + int(m.group(2)) / 10.0
        if 87.5 <= freq <= 108.0:
            out.append(freq)
    return list(dict.fromkeys(out))


def sister_candidates(
    covered: dict[str, tuple[str, str]],
    fcc_by_call: dict[str, tuple[str, float, float, float]],
    fcc_by_freq: dict[int, list[tuple[str, float, float, float]]],
    already: dict[str, tuple[str, str]],
) -> dict[str, tuple[str, str]]:
    added: dict[str, tuple[str, str, str]] = {}
    for key, (url, name) in covered.items():
        freqs = fm_freqs_in_title(name)
        # Two named frequencies only — "Thunder 102,104.5,102.9, 92.1" is too loose.
        if len(freqs) != 2:
            continue
        parent = fcc_by_call.get(key)
        if parent is None:
            continue
        p_call, p_freq, p_lat, p_lon = parent
        # Title must describe this parent (WIRK 103.1 "True Oldies 95.9/106.9" is stale).
        if not any(abs(f - p_freq) < 0.15 for f in freqs):
            continue
        others = [f for f in freqs if abs(f - p_freq) >= 0.15]
        if not others:
            continue
        for sf in others:
            ch = round(sf * 10)
            nearby = []
            same_url_already = False
            for call, freq, lat, lon in fcc_by_freq.get(ch, []):
                k = stream_key(call)
                d = haversine_km(p_lat, p_lon, lat, lon)
                if d > 160:
                    continue
                if k != key and k in already and already[k][0] == url:
                    same_url_already = True
                    break
                if k == key or k in already or k in added:
                    continue
                if not CALL_RE.match(k):
                    continue
                nearby.append((d, k, call, freq))
            if same_url_already or not nearby:
                continue
            nearby.sort()
            best = nearby[0]
            if len(nearby) > 1 and nearby[1][0] < max(15.0, best[0] * 1.5):
                continue
            added[best[1]] = (url, name, key)
    return {
        k: (url, name)
        for k, (url, name, parent) in added.items()
        if sister_wiki_ok(k, parent, name)
    }


def title_names_call(title: str, call: str) -> bool:
    return bool(re.search(rf"\b{re.escape(call)}\b", title, re.I))


def am_copy_has_affinity(parent_key: str, am_call: str, title: str) -> bool:
    """Same call or the title names this AM licensee — not kHz-only (KSFO vs WGY 810)."""
    if am_call_base(parent_key) == am_call_base(am_call):
        return True
    return title_names_call(title, am_call)


def am_sister_candidates(
    covered: dict[str, tuple[str, str]],
    fcc_am_by_call: dict[str, tuple[str, float, float, float]],
    fcc_am_by_khz: dict[int, list[tuple[str, float, float, float]]],
    fcc_fm_by_call: dict[str, tuple[str, float, float, float]],
    already: dict[str, tuple[str, str]],
) -> dict[str, tuple[str, str]]:
    """Copy a catalog stream onto AM kHz named in the title. File keys are CALL-AM only."""
    added: dict[str, tuple[str, str]] = {}
    if not fcc_am_by_call:
        return added
    already_sk = set(already)
    for key, (url, name) in covered.items():
        khzs = am_khz_in_title(name)
        if not khzs:
            continue
        parent = fcc_fm_by_call.get(key) or fcc_am_by_call.get(am_call_base(key))
        if parent is None:
            continue
        _p_call, _p_freq, p_lat, p_lon = parent
        for khz in khzs:
            nearby: list[tuple[float, str]] = []
            for call, freq, lat, lon in fcc_am_by_khz.get(khz, []):
                _ = freq
                base = am_call_base(call)
                if not am_copy_has_affinity(key, base, name):
                    continue
                d = haversine_km(p_lat, p_lon, lat, lon)
                if d > 160:
                    continue
                file_key = am_catalog_key(base)
                sk = stream_key(file_key)
                if sk in already_sk or file_key in added or sk in {stream_key(k) for k in added}:
                    continue
                if not CALL_RE.match(base):
                    continue
                nearby.append((d, base))
            if not nearby:
                continue
            nearby.sort()
            best = nearby[0]
            if len(nearby) > 1 and nearby[1][0] < max(15.0, best[0] * 1.5):
                continue
            file_key = am_catalog_key(best[1])
            added[file_key] = (url, name)
            already_sk.add(stream_key(file_key))
    return added


def wiki_extract(title: str) -> str | None:
    data = wiki_get(
        {
            "action": "query",
            "titles": title,
            "prop": "extracts",
            "exintro": "1",
            "explaintext": "1",
            "redirects": "1",
            "format": "json",
        }
    )
    page = next(iter(data.get("query", {}).get("pages", {}).values()), None)
    if not page or "missing" in page:
        return None
    text = (page.get("extract") or "").strip()
    if not text:
        return None
    if re.search(r" may refer to:", text, re.I):
        return None
    return text


def sister_wiki_ok(call: str, parent: str, title: str) -> bool:
    """Require the wiki intro to name this brand or the parent call, not just 'simulcast'."""
    text = None
    for t in (call, f"{call} (FM)", f"{call}-FM"):
        text = wiki_extract(t)
        if text:
            break
    if not text:
        return False
    blob = text.lower()
    if re.search(rf"\b{re.escape(parent.lower())}\b", blob):
        return True
    title_bits = [
        b.lower()
        for b in re.findall(r"[A-Za-z]{3,}", title)
        if b.lower() not in {"and", "the", "fm"}
    ]
    return sum(1 for b in title_bits if b in blob) >= 2


WIKI_NAME_RE = re.compile(r"\|\s*name(\d+)\s*=\s*\[*([A-Z0-9\-]+)\]*", re.I)
WIKI_FREQ_RE = re.compile(
    r"\|\s*frequency(\d+)\s*=\s*\{\{Frequency\|([0-9.]+)",
    re.I,
)
WIKI_BRAND_RE = re.compile(r"\|\s*branding(\d+)?\s*=\s*([^\n]+)", re.I)
WIKI_FORMAT_RE = re.compile(r"\|\s*format(\d+)?\s*=\s*([^\n]+)", re.I)
WIKI_BR_RE = re.compile(r"<br\s*/?>", re.I)
WIKI_LINK_RE = re.compile(r"\[\[(?:[^|\]]*\|)?([^\]]+)\]\]")
# Own programming at times (Berkeley City Council); do not copy KPFA's mount.
SKIP_STREAM_COPY_CALLS = frozenset({"KPFB"})


def wiki_search_titles(query: str, limit: int = 200) -> list[str]:
    titles: list[str] = []
    offset = 0
    while len(titles) < limit:
        data = wiki_get(
            {
                "action": "query",
                "list": "search",
                "format": "json",
                "srsearch": query,
                "srnamespace": "0",
                "srlimit": "50",
                "sroffset": str(offset),
            }
        )
        hits = data.get("query", {}).get("search", [])
        if not hits:
            break
        titles.extend(h["title"] for h in hits)
        cont = data.get("continue")
        if not cont:
            break
        offset = int(cont["sroffset"])
    return titles


def fetch_pages_wikitext(titles: list[str]) -> dict[str, str]:
    out: dict[str, str] = {}
    for i in range(0, len(titles), 20):
        batch = titles[i : i + 20]
        data = wiki_get(
            {
                "action": "query",
                "prop": "revisions",
                "rvprop": "content",
                "rvslots": "main",
                "format": "json",
                "titles": "|".join(batch),
            }
        )
        for page in data.get("query", {}).get("pages", {}).values():
            revs = page.get("revisions")
            if not revs:
                continue
            out[page["title"]] = revs[0]["slots"]["main"]["*"]
    return out


def infobox_brand_tokens(raw: str) -> list[str]:
    """Split HTML/wikitext branding so 'Joy FM<br />Joy Worship' is two brands."""
    b = WIKI_LINK_RE.sub(r"\1", raw)
    b = WIKI_BR_RE.sub("|", b)
    b = re.sub(r"<[^>]+>", " ", b)
    parts = re.split(r"\{\{ubl\|", b, flags=re.I)
    chunks: list[str] = []
    for part in parts:
        chunks.extend(re.split(r"\|", part))
    brands: list[str] = []
    for chunk in chunks:
        chunk = re.sub(r"'{2,}", "", chunk)
        chunk = re.sub(r"\{\{[^}]+\}\}", "", chunk)
        chunk = re.sub(r"[A-Z]{3,6}\s*:", "", chunk)
        chunk = chunk.strip(" {}[]'\"").strip()
        if len(chunk) >= 3:
            brands.append(chunk.lower())
    return brands


def dual_infobox_boosters(
    already: dict[str, tuple[str, str]],
    fcc_by_call: dict[str, tuple[str, float, float, float]],
    fcc_am_by_call: dict[str, tuple[str, float, float, float]] | None = None,
) -> dict[str, tuple[str, str]]:
    """Copy a stream onto sibling calls listed on the same Wikipedia dual infobox."""
    titles = wiki_search_titles('insource:"Infobox radio station dual"')
    pages = fetch_pages_wikitext(titles)
    added: dict[str, tuple[str, str]] = {}
    for text in pages.values():
        names = {int(n): wiki_call(c) for n, c in WIKI_NAME_RE.findall(text)}
        freqs = {int(n): float(f) for n, f in WIKI_FREQ_RE.findall(text)}
        brands: list[str] = []
        for _n, raw in WIKI_BRAND_RE.findall(text):
            brands.extend(infobox_brand_tokens(raw))
        unique_brands = {re.sub(r"[^a-z0-9]+", "", b) for b in brands if b}
        unique_brands.discard("")
        format_tokens: list[str] = []
        for _n, raw in WIKI_FORMAT_RE.findall(text):
            format_tokens.extend(infobox_brand_tokens(raw))
        unique_formats = {re.sub(r"[^a-z0-9]+", "", b) for b in format_tokens if b}
        unique_formats.discard("")
        # Dual infobox is also used for different-format sisters (Joy FM vs Joy Worship).
        if len(unique_brands) > 1:
            continue
        if len(unique_brands) != 1:
            # No brand: only copy when the infobox lists one shared format token.
            if len(unique_formats) != 1:
                continue
        if len(names) < 2:
            continue
        fm_slots = []
        for n, call in names.items():
            freq = freqs.get(n)
            if freq is None or not 87.5 <= freq <= 108.0:
                continue
            fcc = fcc_by_call.get(call)
            if fcc is None or abs(fcc[1] - freq) > 0.15:
                continue
            if not CALL_RE.match(call) or TRANSLATOR_RE.match(call):
                continue
            if call in SKIP_STREAM_COPY_CALLS:
                continue
            fm_slots.append(call)
        am_slots: list[str] = []
        fcc_am = fcc_am_by_call or {}
        for n, call in names.items():
            freq = freqs.get(n)
            if freq is None:
                continue
            khz = int(round(freq))
            if not is_us_am_khz(khz):
                continue
            base = am_call_base(call)
            fcc = fcc_am.get(base)
            if fcc is None or abs(fcc[1] - khz) > 1:
                continue
            if not CALL_RE.match(base) or TRANSLATOR_RE.match(base):
                continue
            if base in SKIP_STREAM_COPY_CALLS:
                continue
            am_slots.append(base)
        donors = [c for c in fm_slots if c in already]
        if donors:
            url, name = already[donors[0]]
            for call in fm_slots:
                if call in already or call in added:
                    continue
                added[call] = (url, name)
            for call in am_slots:
                ak = am_catalog_key(call)
                if stream_key(ak) in already or ak in added:
                    continue
                added[ak] = (url, name)
        elif am_slots:
            am_donors = [
                c
                for c in am_slots
                if stream_key(am_catalog_key(c)) in already or stream_key(c) in already
            ]
            if not am_donors:
                continue
            d = am_donors[0]
            url, name = already.get(stream_key(am_catalog_key(d))) or already[stream_key(d)]
            for call in am_slots:
                ak = am_catalog_key(call)
                if stream_key(ak) in already or ak in added:
                    continue
                added[ak] = (url, name)
            # AM donor must not copy onto remaining FM slots (Family Radio 610 / KFRC).
    return added


def last_letter_redirect_boosters(
    already: dict[str, tuple[str, str]],
    fcc_by_call: dict[str, tuple[str, float, float, float]],
) -> dict[str, tuple[str, str]]:
    """Nearby last-letter siblings whose Wikipedia page redirects to a covered parent."""
    groups: dict[str, list[str]] = defaultdict(list)
    for key, row in fcc_by_call.items():
        if len(key) == 4 and CALL_RE.match(key):
            groups[key[:3]].append(key)

    candidates: list[tuple[str, str]] = []
    for rows in groups.values():
        cov = [k for k in rows if k in already]
        gap = [k for k in rows if k not in already]
        if not cov or not gap:
            continue
        for g in gap:
            g_row = fcc_by_call[g]
            best: tuple[float, str] | None = None
            for p in cov:
                if already_am_key_suffix(p):
                    continue
                p_row = fcc_by_call[p]
                d = haversine_km(g_row[2], g_row[3], p_row[2], p_row[3])
                if d > 40:
                    continue
                if best is None or d < best[0]:
                    best = (d, p)
            if best:
                candidates.append((g, best[1]))

    added: dict[str, tuple[str, str]] = {}
    for i in range(0, len(candidates), 40):
        batch = candidates[i : i + 40]
        titles = [g for g, _ in batch]
        data = wiki_get(
            {
                "action": "query",
                "format": "json",
                "redirects": "1",
                "titles": "|".join(titles),
            }
        )
        redirs = {r["from"].upper(): r["to"] for r in data.get("query", {}).get("redirects", [])}
        want = dict(batch)
        for gap, parent in want.items():
            target = redirs.get(gap)
            if not target:
                continue
            tcall = wiki_call(target.split()[0].split("(")[0])
            if tcall != parent:
                continue
            if gap in already or gap in added or gap in SKIP_STREAM_COPY_CALLS:
                continue
            added[gap] = already[parent]
    return added


def main() -> None:
    fcc_by_call, fcc_by_freq = load_fcc(ASSETS / "fcc_fm.csv")
    covered: dict[str, tuple[str, str]] = {}
    for name in EXISTING_CATALOGS:
        for k, v in load_streams(ASSETS / name).items():
            covered.setdefault(k, v)

    klove_wiki = parse_wiki_full_power(fetch_wikitext("List_of_K-Love_stations"))
    air1_wiki = parse_wiki_full_power(fetch_wikitext("List_of_Air1_stations"))

    out: dict[str, tuple[str, str]] = {}
    klove_n = air1_n = 0
    skipped_covered = skipped_no_fcc = 0

    for call, freq in klove_wiki:
        fcc = fcc_by_call.get(call)
        if fcc is None:
            skipped_no_fcc += 1
            continue
        if abs(fcc[1] - freq) > 0.15:
            continue
        if call in covered:
            skipped_covered += 1
            continue
        out[call] = (KLOVE_URL, "K-LOVE")
        klove_n += 1

    for call, freq in air1_wiki:
        fcc = fcc_by_call.get(call)
        if fcc is None:
            skipped_no_fcc += 1
            continue
        if abs(fcc[1] - freq) > 0.15:
            continue
        if call in covered or call in out:
            skipped_covered += 1
            continue
        out[call] = (AIR1_URL, "Air1")
        air1_n += 1

    def family_url(call, fcc, kind):
        _ = (call, kind)
        lon = fcc[3]
        if lon <= -100:
            return FAMILY_WEST_URL, "Family Radio"
        return FAMILY_EAST_URL, "Family Radio"

    def afr_url(call, fcc, kind):
        _ = (call, fcc)
        if kind == "hybrid":
            return AFR_HYBRID_URL, "AFR Hybrid"
        return AFR_TALK_URL, "AFR Talk"

    extra_skip_cov = extra_skip_fcc = 0
    family_n, c, n = add_network(
        rows=parse_wiki_network_rows(fetch_wikitext("Family_Radio")),
        fcc_by_call=fcc_by_call,
        covered=covered,
        out=out,
        url_for=family_url,
    )
    extra_skip_cov += c
    extra_skip_fcc += n
    afr_rows = [
        row for row in parse_wiki_network_rows(fetch_wikitext("American_Family_Radio")) if row[2]
    ]
    afr_n, c, n = add_network(
        rows=afr_rows,
        fcc_by_call=fcc_by_call,
        covered=covered,
        out=out,
        url_for=afr_url,
    )
    extra_skip_cov += c
    extra_skip_fcc += n
    relevant_wiki = fetch_wikitext("Relevant_Radio")
    relevant_owned = re.split(
        r"Stations owned by another company|Affiliate Stations",
        relevant_wiki,
        maxsplit=1,
        flags=re.I,
    )[0]
    relevant_n, c, n = add_network(
        rows=parse_wiki_network_rows(relevant_owned),
        fcc_by_call=fcc_by_call,
        covered=covered,
        out=out,
        url_for=lambda call, fcc, kind: (RELEVANT_URL, "Relevant Radio"),
    )
    extra_skip_cov += c
    extra_skip_fcc += n
    bott_n, c, n = add_network(
        rows=parse_wiki_network_rows(fetch_wikitext("Bott_Radio_Network")),
        fcc_by_call=fcc_by_call,
        covered=covered,
        out=out,
        url_for=lambda call, fcc, kind: (BOTT_URL, "Bott Radio Network"),
    )
    extra_skip_cov += c
    extra_skip_fcc += n

    fcc_am_by_call, fcc_am_by_khz = load_fcc_am(ASSETS / "fcc_am.csv")
    family_am_n = afr_am_n = relevant_am_n = bott_am_n = 0
    if fcc_am_by_call:
        def add_am_network(rows, url_for):
            added = skipped_cov = skipped_fcc = 0
            for call, khz, kind in rows:
                fcc = fcc_am_by_call.get(am_call_base(call))
                if fcc is None:
                    skipped_fcc += 1
                    continue
                if abs(fcc[1] - khz) > 1:
                    continue
                file_key = am_catalog_key(call)
                sk = stream_key(file_key)
                if sk in covered or sk in {stream_key(k) for k in out} or file_key in out:
                    skipped_cov += 1
                    continue
                url, name = url_for(call, fcc, kind)
                out[file_key] = (url, name)
                added += 1
            return added, skipped_cov, skipped_fcc

        n, c, skipped = add_am_network(
            parse_wiki_network_am_rows(fetch_wikitext("Family_Radio")),
            family_url,
        )
        family_am_n = n
        extra_skip_cov += c
        extra_skip_fcc += skipped
        n, c, skipped = add_am_network(
            [row for row in parse_wiki_network_am_rows(fetch_wikitext("American_Family_Radio")) if row[2]],
            afr_url,
        )
        afr_am_n = n
        extra_skip_cov += c
        extra_skip_fcc += skipped
        n, c, skipped = add_am_network(
            parse_wiki_network_am_rows(relevant_owned),
            lambda call, fcc, kind: (RELEVANT_URL, "Relevant Radio"),
        )
        relevant_am_n = n
        extra_skip_cov += c
        extra_skip_fcc += skipped
        n, c, skipped = add_am_network(
            parse_wiki_network_am_rows(fetch_wikitext("Bott_Radio_Network")),
            lambda call, fcc, kind: (BOTT_URL, "Bott Radio Network"),
        )
        bott_am_n = n
        extra_skip_cov += c
        extra_skip_fcc += skipped

    already = dict(covered)
    already.update({stream_key(k): v for k, v in out.items()})
    sisters = sister_candidates(covered, fcc_by_call, fcc_by_freq, already)
    out.update(sisters)
    already.update(sisters)
    am_sisters = am_sister_candidates(covered, fcc_am_by_call, fcc_am_by_khz, fcc_by_call, already)
    out.update(am_sisters)
    already.update({stream_key(k): v for k, v in am_sisters.items()})
    boosters = dual_infobox_boosters(already, fcc_by_call, fcc_am_by_call)
    out.update(boosters)
    already.update({stream_key(k): v for k, v in boosters.items()})
    redirects = last_letter_redirect_boosters(already, fcc_by_call)
    out.update(redirects)

    lines = [f"{k}\t{url}\t{name}\n" for k, (url, name) in sorted(out.items())]
    OUT.write_text("".join(lines), encoding="utf-8")
    print(f"wrote {OUT} ({len(out)} rows)")
    print(f"  k-love new: {klove_n}")
    print(f"  air1 new: {air1_n}")
    print(f"  family radio new: {family_n}")
    print(f"  afr new: {afr_n}")
    print(f"  relevant new: {relevant_n}")
    print(f"  bott new: {bott_n}")
    print(f"  sisters new: {len(sisters)}")
    print(f"  am sisters new: {len(am_sisters)}")
    print(f"  family radio AM new: {family_am_n}")
    print(f"  afr AM new: {afr_am_n}")
    print(f"  relevant AM new: {relevant_am_n}")
    print(f"  bott AM new: {bott_am_n}")
    print(f"  dual-infobox boosters new: {len(boosters)}")
    print(f"  last-letter wiki-redirect boosters new: {len(redirects)}")
    print(f"  skipped already covered: {skipped_covered + extra_skip_cov}")
    print(f"  skipped no FCC row: {skipped_no_fcc + extra_skip_fcc}")
    sf = {
        "KLVS": "K-Love SF 107.3",
        "KWAI": "Air1 South Bay 97.7",
        "KSQL": "Que Buena sister 99.1",
        "KVVZ": "Latino Mix sister 100.7",
        "KEBR": "Family Radio Sacramento 88.1 (96km — not on SF 90km dial)",
        "KFRC": "must NOT be Family Radio (KCBS news)",
        "KFRC-AM": "must NOT be Family Radio on an AM-suffixed KFRC key",
        "KEAR-AM": "Family Radio SF AM 610 (only if fcc_am.csv is present)",
        "KCIV": "Bott 99.9 Mariposa",
        "KPJP": "Relevant 89.3 Greenville CA",
        "KFRB": "Family Radio Bakersfield 91.3",
        "KFNO": "Family Radio Fresno 90.3",
        "KPFB": "must NOT copy KPFA (own stream; council coverage)",
        "KBVM": "must NOT be Relevant national (Mater Dei mix)",
        "KMME": "must NOT be Relevant national (Mater Dei mix)",
    }
    print("spot checks:")
    for c, label in sf.items():
        print(f"  {c}: {'YES '+out[c][1] if c in out else 'no'}  ({label})")


if __name__ == "__main__":
    assert am_copy_has_affinity("WGY", "WGY", "NewsRadio 103.1 / 810 WGY")
    assert not am_copy_has_affinity("WGY", "KSFO", "NewsRadio 103.1 / 810 WGY")
    assert am_copy_has_affinity("KSFO-AM", "KSFO", "810 KSFO")
    main()
