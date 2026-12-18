#!/usr/bin/env python3
"""Build simulcast_streams.txt: K-Love / Air1 full-power calls + branded FM sisters.

K-Love / Air1 call signs come from Wikipedia station lists (CC BY-SA), matched to
fcc_fm.csv. Sister copies come from existing catalog titles that name two FM
frequencies (e.g. Que Buena 98.9/99.1). Only net-new FCC calls are written.
"""
from __future__ import annotations

import json
import math
import re
import urllib.parse
import urllib.request
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "simulcast_streams.txt"

UA = "LightFM/1.2 (simulcast catalog regen; https://github.com/runnabro/lightfm)"
WIKI_API = "https://en.wikipedia.org/w/api.php?action=parse&page={page}&prop=wikitext&format=json"

KLOVE_URL = "https://maestro.emfcdn.com/stream_for/k-love/iheart/aac"
AIR1_URL = "https://maestro.emfcdn.com/stream_for/air1/iheart/aac"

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


def wiki_call(raw: str) -> str:
    s = raw.strip()
    s = re.sub(r"<[^>]+>", "", s)
    s = s.split("|")[-1].strip()
    s = re.sub(r"-HD\d+$", "", s, flags=re.I)
    s = re.sub(r"-(FM|LP)$", "", s, flags=re.I)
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


def fetch_wikitext(page: str) -> str:
    req = urllib.request.Request(
        WIKI_API.format(page=urllib.parse.quote(page)),
        headers={"User-Agent": UA},
    )
    with urllib.request.urlopen(req, timeout=60) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    return data["parse"]["wikitext"]["*"]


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
    added: dict[str, tuple[str, str]] = {}
    for key, (url, name) in covered.items():
        freqs = fm_freqs_in_title(name)
        # Two named frequencies only — "Thunder 102,104.5,102.9, 92.1" is too loose.
        if len(freqs) != 2:
            continue
        parent = fcc_by_call.get(key)
        if parent is None:
            continue
        p_call, p_freq, p_lat, p_lon = parent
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
            added[best[1]] = (url, name)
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

    already = dict(covered)
    already.update(out)
    sisters = sister_candidates(covered, fcc_by_call, fcc_by_freq, already)
    out.update(sisters)

    lines = [f"{k}\t{url}\t{name}\n" for k, (url, name) in sorted(out.items())]
    OUT.write_text("".join(lines), encoding="utf-8")
    print(f"wrote {OUT} ({len(out)} rows)")
    print(f"  k-love new: {klove_n}")
    print(f"  air1 new: {air1_n}")
    print(f"  sisters new: {len(sisters)}")
    print(f"  skipped already covered: {skipped_covered}")
    print(f"  skipped no FCC row: {skipped_no_fcc}")
    sf = {
        "KLVS": "K-Love SF 107.3",
        "KWAI": "Air1 South Bay 97.7",
        "KSQL": "Que Buena sister 99.1",
        "KVVZ": "Latino Mix sister 100.7",
        "KMVS": "K-Love Pacifica 89.3",
    }
    print("SF test calls in bundle:")
    for c, label in sf.items():
        print(f"  {c}: {'YES '+out[c][1] if c in out else 'no'}  ({label})")


if __name__ == "__main__":
    main()
