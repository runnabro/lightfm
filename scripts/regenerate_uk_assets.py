#!/usr/bin/env python3
"""
Offline regeneration for UK dial + stream bundles (see README).

  python3 scripts/regenerate_uk_assets.py [--ofcom path/to/txparamsvhf.csv]

Writes:
  tool/src/main/assets/ofcom_fm.txt
  tool/src/main/assets/bauer_uk_streams.txt
  tool/src/main/assets/global_uk_streams.txt
"""
from __future__ import annotations

import argparse
import csv
import json
import re
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool/src/main/assets"
DEFAULT_OFCOM = (
    "https://www.ofcom.org.uk/siteassets/resources/documents/spectrum/"
    "tv-transmitter-guidance/tech-parameters/txparamsvhf.csv"
)

FM_MIN, FM_MAX = 87.5, 108.0


def normalize_key(name: str) -> str:
    return re.sub(r"[^A-Z0-9]", "", name.upper())


def fetch_json(url: str) -> object:
    req = urllib.request.Request(url, headers={"User-Agent": "LightFM-regenerate/1.0"})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.load(r)


def load_ofcom_rows(path: Path) -> list[dict]:
    text = path.read_text(encoding="utf-8", errors="replace")
    rows = list(csv.reader(text.splitlines()))
    header = rows[0]
    cols = {h.strip(): i for i, h in enumerate(header)}
    out: list[dict] = []
    for r in rows[1:]:
        if len(r) <= cols["Long"]:
            continue
        try:
            freq = float(r[cols["Frequency"]])
            lat = float(r[cols["Lat"]])
            lon = float(r[cols["Long"]])
        except (ValueError, KeyError):
            continue
        if not (FM_MIN <= freq <= FM_MAX):
            continue
        station = r[cols["Station"]].strip()
        if not station:
            continue
        out.append(
            {
                "station": station,
                "freq": freq,
                "lat": lat,
                "lon": lon,
                "rds": r[cols.get("RDS PS", 0)].strip() if "RDS PS" in cols else "",
            }
        )
    return out


def write_ofcom_tsv(rows: list[dict], dest: Path) -> int:
    lines: list[str] = []
    seen: set[tuple[str, float, float, float]] = set()
    for row in rows:
        key = (row["station"], row["freq"], row["lat"], row["lon"])
        if key in seen:
            continue
        seen.add(key)
        lines.append(f"{row['station']}\t{row['freq']}\t{row['lat']}\t{row['lon']}\n")
    dest.write_text("".join(lines), encoding="utf-8")
    return len(lines)


def pick_global_url(playable: dict) -> str | None:
    for entry in playable.get("playback") or []:
        if entry.get("canUse") == "true":
            url = (entry.get("url") or "").strip()
            if url.startswith("https://"):
                return url
    for entry in playable.get("playback") or []:
        url = (entry.get("url") or "").strip()
        if url.startswith("https://") and ".m3u8" not in url.lower():
            return url
    return None


# Global Player station ids (national / common regionals) → Ofcom-style keys in global_uk_streams.txt
# Scraped from https://www.globalplayer.com/live/{slug}/ (__NEXT_DATA__ station.id), Dec 2025.
GLOBAL_PLAYABLES: list[tuple[str, str, str]] = [
    ("CLASSICFM", "2mwwv", "Classic FM"),
    ("HEARTUK", "2mwx4", "Heart UK"),
    ("HEARTLONDON", "AMqg", "Heart London"),
    ("CAPITALUK", "2mwx3", "Capital UK"),
    ("CAPITALLONDON", "AMpT", "Capital London"),
    ("SMOOTHUK", "AMqB", "Smooth UK"),
    ("SMOOTHRADIO", "AMqB", "Smooth Radio"),  # Ofcom name alias
    ("GOLD", "AMpo", "Gold Radio"),
    ("RADIOXUK", "2mwws", "Radio X UK"),
    ("LBCLONDON", "2mwwp", "LBC UK"),
    ("LBC", "2mwwp", "LBC"),
    ("CAPITALXTRAUK", "2mwwk", "Capital XTRA UK"),
    ("CAPITAL", "2mwx3", "Capital"),  # Ofcom generic → national simulcast
    ("HEART", "2mwx4", "Heart"),
    ("RADIOX", "2mwws", "Radio X"),
]


def write_bauer_streams(dest: Path) -> int:
    data = fetch_json("https://listenapi.planetradio.co.uk/api9.2/stations?premium=0")
    lines: list[str] = []
    for s in data:
        name = (s.get("stationName") or "").strip()
        streams = s.get("stationStreams") or []
        url = ""
        for st in streams:
            u = (st.get("streamUrl") or "").strip()
            if u.startswith("https://"):
                url = u
                break
        if not name or not url:
            continue
        key = normalize_key(name)
        lines.append(f"{key}\t{url}\t{name}\n")
    dest.write_text("".join(lines), encoding="utf-8")
    return len(lines)


def load_stream_tsv(path: Path) -> dict[str, tuple[str, str]]:
    rows: dict[str, tuple[str, str]] = {}
    if not path.exists():
        return rows
    for line in path.read_text(encoding="utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) < 2 or not parts[1].startswith("https://"):
            continue
        rows[parts[0]] = (parts[1], parts[2] if len(parts) > 2 else parts[0])
    return rows


def write_global_streams(dest: Path) -> int:
    existing = load_stream_tsv(dest)
    merged = dict(existing)
    refreshed = 0
    for key, playable_id, label in GLOBAL_PLAYABLES:
        try:
            data = fetch_json(f"https://bff-web-guacamole.musicradio.com/playables/{playable_id}")
            url = pick_global_url(data)
        except Exception as e:
            print(f"warn: global {label} ({playable_id}): {e}", file=sys.stderr)
            url = None
        if url:
            merged[key] = (url, label)
            refreshed += 1
    merged.setdefault(
        "TALKSPORT",
        ("https://radio.talksport.com/stream", "talkSPORT"),
    )
    min_rows = max(8, len(GLOBAL_PLAYABLES) // 2)
    if refreshed < min_rows and existing:
        print(
            f"error: only {refreshed} Global rows refreshed (need {min_rows}); keeping existing bundle",
            file=sys.stderr,
        )
        return len(existing)
    dest.write_text(
        "".join(f"{k}\t{u}\t{n}\n" for k, (u, n) in sorted(merged.items())),
        encoding="utf-8",
    )
    return len(merged)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--ofcom", type=Path, help="Local txparamsvhf.csv (else download)")
    args = ap.parse_args()

    if args.ofcom:
        ofcom_path = args.ofcom
    else:
        ofcom_path = Path("/tmp/txparamsvhf.csv")
        print(f"Downloading Ofcom VHF CSV…", file=sys.stderr)
        req = urllib.request.Request(DEFAULT_OFCOM, headers={"User-Agent": "LightFM-regenerate/1.0"})
        with urllib.request.urlopen(req, timeout=120) as r:
            ofcom_path.write_bytes(r.read())

    rows = load_ofcom_rows(ofcom_path)
    n_ofcom = write_ofcom_tsv(rows, ASSETS / "ofcom_fm.txt")
    print(f"ofcom_fm.txt: {n_ofcom} transmitters")

    try:
        n_bauer = write_bauer_streams(ASSETS / "bauer_uk_streams.txt")
        print(f"bauer_uk_streams.txt: {n_bauer} stations")
    except Exception as e:
        print(f"bauer_uk_streams.txt: skipped ({e})", file=sys.stderr)

    try:
        n_global = write_global_streams(ASSETS / "global_uk_streams.txt")
        print(f"global_uk_streams.txt: {n_global} stations")
    except Exception as e:
        print(f"global_uk_streams.txt: skipped ({e})", file=sys.stderr)


if __name__ == "__main__":
    main()