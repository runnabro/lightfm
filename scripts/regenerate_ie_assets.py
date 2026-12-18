#!/usr/bin/env python3
"""
Offline regeneration for Republic of Ireland dial + stream bundles (see README).

  python3 scripts/regenerate_ie_assets.py

Writes:
  tool/src/main/assets/ie_fm.txt
  tool/src/main/assets/rte_ie_streams.txt
  tool/src/main/assets/ie_streams.generated.txt
  scripts/ie_coverage.txt   (audit)

Pinned commercial URLs live in ie_streams.pinned.txt and are never overwritten.
"""
from __future__ import annotations

import json
import re
import sys
import time
import unicodedata
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool/src/main/assets"
RB_MIRROR = "https://de1.api.radio-browser.info"
PINNED = ASSETS / "ie_streams.pinned.txt"
GENERATED = ASSETS / "ie_streams.generated.txt"
COVERAGE_AUDIT = ROOT / "scripts" / "ie_coverage.txt"
FM_MIN, FM_MAX = 87.5, 108.0
UNPLAYABLE_STREAM = re.compile(r"\.(pls|m3u|mpd|ism|isml)(\?.*)?$", re.I)


def normalize_key(name: str) -> str:
    folded = unicodedata.normalize("NFD", name.upper())
    folded = "".join(ch for ch in folded if unicodedata.category(ch) != "Mn")
    return re.sub(r"[^A-Z0-9]", "", folded)


def fetch_json(url: str, timeout: float = 45) -> object:
    req = urllib.request.Request(url, headers={"User-Agent": "LightFM-ie-regenerate/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.load(r)


# WGS84 for 2RN main sites (Wikipedia) and city/relay approximations for 90 km nearest-tx.
SITES: dict[str, tuple[float, float]] = {
    "Achill": (53.962, -10.053),
    "Árainn Mhór": (54.990, -8.520),
    "Athlone": (53.4239, -7.9408),
    "Ballybofey": (54.800, -7.783),
    "Ballydavid": (52.177, -10.379),
    "Bantry": (51.680, -9.451),
    "Cahirciveen": (51.948, -10.224),
    "Cairn Hill": (53.8056, -7.5420),
    "Casla": (53.280, -9.540),
    "Castlebar": (53.855, -9.287),
    "Castletownbere": (51.652, -9.909),
    "Clermont Carn": (54.0806, -6.3231),
    "Clifden": (53.489, -10.021),
    "Clonmel": (52.355, -7.704),
    "Cnoc an Óir": (52.248, -9.973),
    "Collins Barracks": (51.901, -8.477),
    "Cork": (51.8985, -8.4756),
    "Crosshaven": (51.806, -8.176),
    "Dublin": (53.3498, -6.2603),
    "Dungarvan": (52.089, -7.625),
    "Fanad": (55.275, -7.635),
    "Fermoy": (52.139, -8.276),
    "Galway": (53.2707, -9.0568),
    "Greystones": (53.140, -6.063),
    "Holywell Hill": (54.997, -7.317),
    "Kilduff": (52.868, -8.145),
    "Kinsale": (51.707, -8.530),
    "Kippure": (53.1764, -6.3311),
    "Knockmoyle": (52.070, -9.550),
    "Lehinch": (52.974, -9.351),
    "Limerick": (52.6638, -8.6267),
    "Mám Clasach": (52.129, -10.454),
    "Maghera": (52.9717, -8.7175),
    "Magheraroarty": (55.162, -8.167),
    "Malin": (55.372, -7.308),
    "Mitchelstown": (52.266, -8.268),
    "Monaghan": (54.249, -6.968),
    "Mount Leinster": (52.6181, -6.7803),
    "Moville": (55.190, -7.039),
    "Mullaghanish": (51.983393, -9.144209),
    "Spur Hill": (51.851, -8.515),
    "Suir Valley": (52.2224, -7.1546),
    "Three Rock": (53.24528, -6.23917),
    "Truskmore": (54.3747, -8.3731),
    "Waterford": (52.2593, -7.1101),
    "Woodcock Hill": (52.710, -8.673),
}

# 2RN FM table, Nov 2023: Radio 1, 2fm, RnaG, lyric fm
RTE_TABLE: list[tuple[str, float, float | None, float | None, float | None]] = [
    ("Cairn Hill", 89.8, 92.0, 94.2, 99.4),
    ("Clermont Carn", 87.8, 97.0, 102.7, 95.2),
    ("Kippure", 89.1, 91.3, 93.5, 98.7),
    ("Maghera", 88.8, 91.0, 93.2, 98.4),
    ("Mount Leinster", 89.6, 91.8, 94.0, 99.2),
    ("Mullaghanish", 90.0, 92.2, 94.4, 99.6),
    ("Three Rock", 88.5, 90.7, 92.9, 96.7),
    ("Truskmore", 88.2, 90.4, 92.6, 97.8),
    ("Achill", 89.9, 92.1, 94.3, 99.5),
    ("Árainn Mhór", 89.6, 91.8, 94.0, 99.2),
    ("Athlone", 89.3, 91.5, 93.7, 98.9),
    ("Ballybofey", 89.7, 91.9, 94.1, 99.3),
    ("Ballydavid", 89.1, 91.3, 93.5, 98.8),
    ("Bantry", 88.7, 90.9, 93.1, 98.3),
    ("Cahirciveen", 89.5, 91.7, 93.9, 99.1),
    ("Casla", 88.4, 90.6, 92.8, 98.0),
    ("Castlebar", 89.3, 91.5, 93.7, 98.9),
    ("Castletownbere", 88.3, 90.5, 92.7, 97.9),
    ("Clifden", 89.5, 91.7, 93.9, 99.1),
    ("Clonmel", 88.3, 90.5, 92.7, 97.9),
    ("Cnoc an Óir", 89.2, 91.4, 93.6, 98.7),
    ("Collins Barracks", 89.7, 92.0, 94.1, 99.3),
    ("Crosshaven", 88.2, 90.4, 92.6, 97.8),
    ("Dungarvan", 88.5, 90.7, 92.9, 98.1),
    ("Fanad", 89.8, 92.0, 94.2, 99.4),
    ("Fermoy", 89.4, 91.6, 93.8, 99.0),
    ("Greystones", 89.5, 91.7, 93.9, 99.1),
    ("Holywell Hill", 89.2, 91.4, 93.6, 98.8),
    ("Kilduff", 90.2, None, None, None),
    ("Kinsale", 89.0, 91.2, 93.4, 98.6),
    ("Knockmoyle", 88.4, 90.6, 92.8, 98.0),
    ("Lehinch", 89.7, 91.9, 94.1, 99.3),
    ("Mám Clasach", 88.7, 90.9, 93.1, 98.3),
    ("Magheraroarty", 88.8, 91.0, 93.2, 98.4),
    ("Malin", 88.9, 91.1, 93.3, 98.5),
    ("Mitchelstown", 88.6, 90.8, 93.0, 98.2),
    ("Monaghan", 88.9, 91.1, 93.3, 98.5),
    ("Moville", 88.3, 90.5, 92.7, 97.9),
    ("Spur Hill", 89.2, 91.4, 93.6, 98.8),
    ("Suir Valley", 89.0, 91.2, 93.4, 98.6),
    ("Waterford", 88.3, 90.5, 92.7, 97.9),
    ("Woodcock Hill", 89.4, 91.6, 93.8, 99.0),
]

# Today FM / Newstalk extras from 2RN + Frequency Finder (Irish Radio).
TODAY_FM: list[tuple[str, float]] = [
    ("Three Rock", 101.8),
    ("Kippure", 100.9),
    ("Greystones", 101.3),
    ("Mount Leinster", 101.4),
    ("Suir Valley", 100.8),
    ("Clonmel", 100.1),
    ("Dungarvan", 100.3),
    ("Crosshaven", 100.0),
    ("Spur Hill", 101.0),
    ("Collins Barracks", 101.5),
    ("Fermoy", 101.2),
    ("Kinsale", 100.8),
    ("Mullaghanish", 101.8),
    ("Cahirciveen", 101.3),
    ("Knockmoyle", 100.2),
    ("Maghera", 100.6),
    ("Woodcock Hill", 101.2),
    ("Cairn Hill", 100.5),
    ("Athlone", 100.2),
    ("Clifden", 101.3),
    ("Castlebar", 101.1),
    ("Achill", 101.7),
    ("Truskmore", 100.0),
    ("Holywell Hill", 101.0),
    ("Fanad", 101.6),
    ("Moville", 100.1),
    ("Monaghan", 100.7),
    ("Clermont Carn", 105.5),
]

NEWSTALK: list[tuple[str, float]] = [
    ("Three Rock", 106.0),
    ("Mount Leinster", 107.2),
    ("Dungarvan", 107.6),
    ("Spur Hill", 107.8),
    ("Mullaghanish", 107.4),
    ("Cahirciveen", 107.8),
    ("Knockmoyle", 107.2),
    ("Woodcock Hill", 107.0),
    ("Maghera", 107.6),
    ("Clifden", 107.0),
    ("Castlebar", 107.2),
    ("Achill", 106.8),
    ("Truskmore", 107.4),
    ("Cairn Hill", 106.9),
    ("Athlone", 107.2),
    ("Clermont Carn", 107.9),
    ("Holywell Hill", 106.9),
    ("Monaghan", 103.3),
    ("Kilduff", 107.8),
    ("Clonmel", 106.0),
]

# Independent / community: (name, mhz, site_or_city)
INDEPENDENTS: list[tuple[str, float, str]] = [
    ("98FM", 98.1, "Three Rock"),
    ("98FM", 97.4, "Dublin"),
    ("FM104", 104.4, "Three Rock"),
    ("FM104", 103.1, "Dublin"),
    ("Q102", 102.2, "Three Rock"),
    ("Q102", 101.5, "Dublin"),
    ("Radio Nova", 100.3, "Three Rock"),
    ("Radio Nova", 95.7, "Dublin"),
    ("SPIN 1038", 103.8, "Three Rock"),
    ("SPIN 1038", 103.5, "Dublin"),
    ("Sunshine 106.8", 106.8, "Three Rock"),
    ("Sunshine 106.8", 106.6, "Dublin"),
    ("Dublin City FM", 103.2, "Three Rock"),
    ("Classic Hits", 94.9, "Three Rock"),
    ("Spirit Radio", 89.9, "Three Rock"),
    ("Raidió na Life", 106.4, "Three Rock"),
    ("Near FM", 90.3, "Dublin"),
    ("Phoenix FM", 92.5, "Dublin"),
    ("Dublin South FM", 93.9, "Dublin"),
    ("Liffey Sound FM", 96.4, "Dublin"),
    ("C103", 102.6, "Cork"),
    ("Cork's 96FM", 96.4, "Cork"),
    ("Red FM", 106.1, "Cork"),
    ("Life FM", 93.1, "Cork"),
    ("UCC 98.3FM", 98.3, "Cork"),
    ("Galway Bay FM", 95.8, "Galway"),
    ("iRadio", 105.0, "Galway"),
    ("Flirt FM", 101.3, "Galway"),
    ("MidWest Radio", 96.1, "Castlebar"),
    ("Ocean FM", 102.5, "Truskmore"),
    ("Shannonside FM", 104.1, "Cairn Hill"),
    ("East Coast FM", 96.2, "Greystones"),
    ("KCLR 96FM", 96.6, "Mount Leinster"),
    ("Kfm", 97.6, "Dublin"),
    ("LMFM", 95.8, "Clermont Carn"),
    ("Midlands 103", 103.5, "Athlone"),
    ("South East Radio", 95.6, "Mount Leinster"),
    ("Clare FM", 96.4, "Maghera"),
    ("Live 95", 95.0, "Woodcock Hill"),
    ("Radio Kerry", 97.0, "Mullaghanish"),
    ("Tipp FM", 97.1, "Clonmel"),
    ("WLR FM", 95.1, "Waterford"),
    ("Beat 102-103", 102.0, "Mount Leinster"),
    ("Beat 102-103", 102.8, "Waterford"),
    ("SPIN South West", 103.0, "Woodcock Hill"),
    ("SPIN South West", 102.7, "Maghera"),
    ("Highland Radio", 103.3, "Holywell Hill"),
    ("Northern Sound", 94.8, "Monaghan"),
    ("Community Radio Kilkenny City", 88.7, "Mount Leinster"),
    ("Dundalk FM", 97.7, "Clermont Carn"),
    ("Wired FM", 99.9, "Limerick"),
    ("West Limerick 102", 102.2, "Woodcock Hill"),
    ("Athlone Community Radio", 88.4, "Athlone"),
    ("Connemara Community Radio", 87.8, "Clifden"),
    ("Community Radio Youghal", 104.0, "Cork"),
]


def write_ie_fm(dest: Path) -> int:
    rows: list[tuple[str, float, float, float]] = []
    rte_names = ("RTÉ Radio 1", "RTÉ 2FM", "RTÉ Raidió na Gaeltachta", "RTÉ lyric fm")
    for site, r1, r2, rnag, lyric in RTE_TABLE:
        lat, lon = SITES[site]
        for name, freq in zip(rte_names, (r1, r2, rnag, lyric)):
            if freq is None:
                continue
            rows.append((name, freq, lat, lon))
    for site, freq in TODAY_FM:
        lat, lon = SITES[site]
        rows.append(("Today FM", freq, lat, lon))
    for site, freq in NEWSTALK:
        lat, lon = SITES[site]
        rows.append(("Newstalk", freq, lat, lon))
    for name, freq, site in INDEPENDENTS:
        lat, lon = SITES[site]
        rows.append((name, freq, lat, lon))
    seen: set[tuple[str, float, float, float]] = set()
    lines: list[str] = []
    for name, freq, lat, lon in rows:
        if not (FM_MIN <= freq <= FM_MAX):
            continue
        key = (name, freq, lat, lon)
        if key in seen:
            continue
        seen.add(key)
        lines.append(f"{name}\t{freq}\t{lat}\t{lon}\n")
    dest.write_text("".join(lines), encoding="utf-8")
    return len(lines)


# Official RTÉ internet-radio manifests (https://www.rte.ie/radio/.../help).
RTE_STREAMS = [
    ("RTERADIO1", "https://www.rte.ie/manifests/radio1.m3u8", "RTÉ Radio 1"),
    ("RTE2FM", "https://www.rte.ie/manifests/2fm.m3u8", "RTÉ 2FM"),
    ("RTERAIDIONAGAELTACHTA", "https://www.rte.ie/manifests/rnag.m3u8", "RTÉ Raidió na Gaeltachta"),
    ("RTELYRICFM", "https://www.rte.ie/manifests/lyric.m3u8", "RTÉ lyric fm"),
]


def write_rte_streams(dest: Path) -> int:
    dest.write_text("".join(f"{k}\t{u}\t{n}\n" for k, u, n in RTE_STREAMS), encoding="utf-8")
    return len(RTE_STREAMS)


def load_stream_tsv(path: Path) -> dict[str, tuple[str, str]]:
    rows: dict[str, tuple[str, str]] = {}
    if not path.exists():
        return rows
    for line in path.read_text(encoding="utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) < 2 or not parts[1].startswith("https://"):
            continue
        rows[normalize_key(parts[0])] = (parts[1], parts[2] if len(parts) > 2 else parts[0])
    return rows


def unique_services(path: Path) -> dict[str, float]:
    out: dict[str, float] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        p = line.split("\t")
        if len(p) < 2:
            continue
        try:
            freq = float(p[1])
        except ValueError:
            continue
        name = p[0].strip()
        out.setdefault(name, freq)
    return out


def covered_by_nationals(name: str, rte_keys: set[str], pinned: set[str]) -> bool:
    key = normalize_key(name)
    if key in rte_keys or key in pinned:
        return True
    if key.startswith("RTE") or key.startswith("TODAYFM") or key.startswith("NEWSTALK"):
        return True
    if "SPINSOUTHWEST" in key and "SPINSOUTHWEST" in pinned:
        return True
    if key.startswith("SPIN") and "SPIN1038" in pinned:
        return True
    return False


def search_rb(name: str, limit: int = 12) -> list[dict]:
    q = urllib.parse.quote(name)
    url = (
        f"{RB_MIRROR}/json/stations/search?name={q}&countrycode=IE"
        f"&hidebroken=true&order=votes&reverse=true&limit={limit}"
    )
    data = fetch_json(url, timeout=25)
    return data if isinstance(data, list) else []


def pick_https(row: dict) -> str | None:
    for field in ("url_resolved", "url"):
        u = (row.get(field) or "").strip()
        if u.startswith("http://"):
            host = u.split("/")[2].split(":")[0].lower()
            if host.endswith("rte.ie") or host.endswith("audioxi.com") or host.endswith("sharp-stream.com"):
                u = "https://" + u[len("http://") :]
        if not u.startswith("https://"):
            continue
        if any(tok in u.lower() for tok in ("aw_0", "listenerid=", "listenerid%", "?_=")):
            u = u.split("?", 1)[0]
        elif "?_=" in u:
            u = u.split("?", 1)[0]
        if UNPLAYABLE_STREAM.search(u):
            continue
        return u
    return None


def write_generated(services: dict[str, float]) -> int:
    rte_keys = {k for k, _, _ in RTE_STREAMS}
    pinned = load_stream_tsv(PINNED)
    generated = dict(load_stream_tsv(GENERATED))
    need: list[str] = []
    for name in sorted(services):
        if covered_by_nationals(name, rte_keys, set(pinned)):
            generated.pop(normalize_key(name), None)
            continue
        if normalize_key(name) in pinned:
            continue
        need.append(name)

    empty: list[str] = []
    matched: list[str] = []
    for name in need:
        time.sleep(0.12)
        key = normalize_key(name)
        try:
            batch = search_rb(name)
        except Exception as e:
            print(f"warn: RB {name!r}: {e}", file=sys.stderr)
            continue
        pick = None
        for row in batch:
            url = pick_https(row)
            if not url:
                continue
            cand = normalize_key(row.get("name") or "")
            if cand == key or key in cand or cand in key:
                pick = (url, (row.get("name") or name).strip())
                break
        if pick is None:
            empty.append(name)
            generated.pop(key, None)
            continue
        generated[key] = pick
        matched.append(name)

    for stale in list(generated):
        if stale in rte_keys or stale.startswith("RTE") or stale in {"RTRADIO1", "RT2FM", "RTLYRICFM", "RTLYRIC"}:
            generated.pop(stale, None)

    GENERATED.write_text(
        "".join(f"{k}\t{u}\t{n}\n" for k, (u, n) in sorted(generated.items())),
        encoding="utf-8",
    )
    gaps = [
        n
        for n in sorted(services)
        if not covered_by_nationals(n, rte_keys, set(pinned))
        and normalize_key(n) not in generated
        and normalize_key(n) not in pinned
    ]
    COVERAGE_AUDIT.write_text(
        "".join(
            [
                "Ireland stream coverage audit\n",
                f"unique_services: {len(services)}\n",
                f"pinned: {len(pinned)}\n",
                f"generated: {len(generated)}\n",
                f"matched_this_run: {len(matched)}\n",
                f"rb_no_https_match: {len(empty)}\n",
                f"still_no_stream: {len(gaps)}\n",
                "\n## matched\n",
                *[f"{n}\n" for n in matched],
                "\n## no HTTPS RB match\n",
                *[f"{n}\n" for n in empty],
                "\n## remaining gap\n",
                *[f"{n}\n" for n in gaps],
            ]
        ),
        encoding="utf-8",
    )
    return len(generated)


def main() -> None:
    n = write_ie_fm(ASSETS / "ie_fm.txt")
    print(f"ie_fm.txt: {n} transmitters")
    n_rte = write_rte_streams(ASSETS / "rte_ie_streams.txt")
    print(f"rte_ie_streams.txt: {n_rte} stations")
    if not PINNED.exists():
        print(f"error: missing {PINNED}", file=sys.stderr)
        sys.exit(1)
    services = unique_services(ASSETS / "ie_fm.txt")
    n_gen = write_generated(services)
    print(f"ie_streams.generated.txt: {n_gen} stations")
    print(f"ie_coverage.txt: {COVERAGE_AUDIT}")


if __name__ == "__main__":
    main()
