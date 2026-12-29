#!/usr/bin/env python3
"""
Offline regeneration for UK dial + stream bundles (see README).

  python3 scripts/regenerate_uk_assets.py [--ofcom path/to/txparamsvhf.csv]
  python3 scripts/regenerate_uk_assets.py --community-only   # RB community bundle + audit only

Writes:
  tool/src/main/assets/ofcom_fm.txt
  tool/src/main/assets/bauer_uk_streams.txt
  tool/src/main/assets/global_uk_streams.txt
  tool/src/main/assets/community_uk_streams.generated.txt
  scripts/uk_community_coverage.txt   (audit; --community-only or full run)

MF/AM overlay is a separate regen: python3 scripts/generate_ofcom_am.py
"""
from __future__ import annotations

import argparse
import csv
import json
import re
import sys
from collections import defaultdict
import time
import urllib.parse
import urllib.request
from pathlib import Path

from uk_stream_match import (
    is_covered_by_bundles,
    match_key,
    normalize_key,
    pick_rb_match,
    rb_search_name,
    unique_ofcom_services,
)

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
ASSETS = ROOT / "tool/src/main/assets"
DEFAULT_OFCOM = (
    "https://www.ofcom.org.uk/siteassets/resources/documents/spectrum/"
    "tv-transmitter-guidance/tech-parameters/txparamsvhf.csv"
)

FM_MIN, FM_MAX = 87.5, 108.0
RB_MIRROR = "https://de1.api.radio-browser.info"
COMMUNITY_PINNED = ASSETS / "community_uk_streams.pinned.txt"
COMMUNITY_GENERATED = ASSETS / "community_uk_streams.generated.txt"
COVERAGE_AUDIT = ROOT / "scripts" / "uk_community_coverage.txt"


def normalize_key(name: str) -> str:
    import unicodedata
    folded = unicodedata.normalize("NFD", name.upper())
    folded = "".join(ch for ch in folded if unicodedata.category(ch) != "Mn")
    return re.sub(r"[^A-Z0-9]", "", folded)


def fetch_json(url: str, timeout: float = 60) -> object:
    req = urllib.request.Request(url, headers={"User-Agent": "LightFM-regenerate/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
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


def load_ofcom_tsv(path: Path) -> list[dict]:
    rows: list[dict] = []
    for line in path.read_text(encoding="utf-8").splitlines():
        p = line.split("\t")
        if len(p) < 4:
            continue
        try:
            rows.append(
                {"station": p[0].strip(), "freq": float(p[1]), "lat": float(p[2]), "lon": float(p[3])}
            )
        except ValueError:
            continue
    return rows


def bundle_key_sets() -> tuple[set[str], set[str]]:
    keys: set[str] = set()
    for path in (
        ASSETS / "bauer_uk_streams.txt",
        ASSETS / "global_uk_streams.txt",
        ASSETS / "bbc_uk_streams.txt",
    ):
        keys.update(load_stream_tsv(path).keys())
    bbc_keys = set(load_stream_tsv(ASSETS / "bbc_uk_streams.txt").keys())
    return keys, bbc_keys


def search_rb_by_name(name: str, limit: int = 15) -> list[dict]:
    q = urllib.parse.quote(rb_search_name(name))
    url = (
        f"{RB_MIRROR}/json/stations/search?name={q}&countrycode=GB"
        f"&hidebroken=true&order=votes&reverse=true&limit={limit}"
    )
    data = fetch_json(url, timeout=25)
    return data if isinstance(data, list) else []


def write_community_streams(
    services: dict[str, float],
    *,
    rb_delay_s: float = 0.12,
    limit: int | None = None,
) -> int:
    bundle_keys, bbc_keys = bundle_key_sets()
    pinned = load_stream_tsv(COMMUNITY_PINNED)
    # Start from last good bundle so RB timeouts do not wipe working rows.
    generated: dict[str, tuple[str, str]] = dict(load_stream_tsv(COMMUNITY_GENERATED))
    retained_on_failure: list[str] = []
    newly_matched: list[str] = []

    audit_need_rb: list[str] = []
    for ofcom_name, freq in sorted(services.items()):
        key = match_key(ofcom_name)
        if is_covered_by_bundles(ofcom_name, freq, bundle_keys, bbc_keys):
            if key not in pinned:
                generated.pop(key, None)
            continue
        if key in pinned:
            continue
        audit_need_rb.append(ofcom_name)

    groups: dict[str, list[tuple[str, float]]] = defaultdict(list)
    for ofcom_name in audit_need_rb:
        groups[match_key(ofcom_name)].append((ofcom_name, services[ofcom_name]))

    group_items = sorted(groups.items())
    if limit is not None:
        group_items = group_items[:limit]

    ambiguous: list[str] = []
    empty: list[str] = []
    weak: list[str] = []
    rb_lookup_failures = 0
    lookup_idx = 0

    for key, aliases in group_items:
        matched = False
        all_attempts_transport_error = True

        for ofcom_name, freq in aliases:
            if lookup_idx and rb_delay_s:
                time.sleep(rb_delay_s)
            lookup_idx += 1
            try:
                batch = search_rb_by_name(ofcom_name)
            except Exception as e:
                print(f"warn: RB search failed for {ofcom_name!r}: {e}", file=sys.stderr)
                rb_lookup_failures += 1
                continue
            all_attempts_transport_error = False
            if not batch:
                empty.append(ofcom_name)
                continue
            pick = pick_rb_match(ofcom_name, freq, batch)
            if pick is None:
                ambiguous.append(ofcom_name)
                continue
            score, row = pick
            if score < 40:
                weak.append(ofcom_name)
                continue
            url = (row.get("url_resolved") or row.get("url") or "").strip()
            label = (row.get("name") or ofcom_name).strip()
            generated[key] = (url, label)
            newly_matched.append(ofcom_name)
            matched = True
            break

        if matched:
            continue
        if all_attempts_transport_error and key in generated:
            retained_on_failure.extend(name for name, _ in aliases)
            continue
        generated.pop(key, None)

    COMMUNITY_GENERATED.write_text(
        "".join(f"{k}\t{u}\t{n}\n" for k, (u, n) in sorted(generated.items())),
        encoding="utf-8",
    )

    total_services = len(services)
    covered_bundle = sum(
        1
        for name, freq in services.items()
        if is_covered_by_bundles(name, freq, bundle_keys, bbc_keys)
    )
    stream_keys = set(pinned) | set(generated)
    gap_names: list[str] = []
    for name, freq in sorted(services.items()):
        if is_covered_by_bundles(name, freq, bundle_keys, bbc_keys):
            continue
        if match_key(name) in stream_keys:
            continue
        gap_names.append(name)

    audit_lines = [
        "UK community stream coverage audit (Ofcom unique service names)\n",
        f"unique_ofcom_services: {total_services}\n",
        f"covered_by_bauer_global_bbc_rules: {covered_bundle}\n",
        f"needs_community_or_rb: {len(audit_need_rb)}\n",
        f"needs_community_or_rb_keys: {len(groups)}\n",
        f"pinned_streams: {len(pinned)}\n",
        f"generated_streams_total: {len(generated)}\n",
        f"generated_streams_new_or_updated: {len(newly_matched)}\n",
        f"generated_streams_retained_on_failure: {len(retained_on_failure)}\n",
        f"rb_lookup_failures: {rb_lookup_failures}\n",
        f"rb_no_results: {len(empty)}\n",
        f"rb_ambiguous: {len(ambiguous)}\n",
        f"rb_weak_match: {len(weak)}\n",
        f"still_no_stream_after_regen: {len(gap_names)}\n",
        "\n## matched (new or updated)\n",
        *[f"{n}\n" for n in newly_matched],
        "\n## retained from prior bundle (lookup/match failed)\n",
        *[f"{n}\n" for n in retained_on_failure],
        "\n## ambiguous (manual review)\n",
        *[f"{n}\n" for n in ambiguous],
        "\n## no RB results\n",
        *[f"{n}\n" for n in empty],
        "\n## weak match rejected\n",
        *[f"{n}\n" for n in weak],
        "\n## remaining gap (not in commercial bundles, no stream)\n",
        *[f"{n}\n" for n in gap_names],
    ]
    COVERAGE_AUDIT.write_text("".join(audit_lines), encoding="utf-8")
    print(f"community_uk_streams.generated.txt: {len(generated)} stations")
    print(f"uk_community_coverage.txt: {COVERAGE_AUDIT}")
    return len(generated)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--ofcom", type=Path, help="Local txparamsvhf.csv (else download)")
    ap.add_argument(
        "--community-only",
        action="store_true",
        help="Only rebuild community_uk_streams.generated.txt + audit (read bundled ofcom_fm.txt)",
    )
    ap.add_argument("--skip-community", action="store_true", help="Skip community RB regeneration")
    ap.add_argument(
        "--community-limit",
        type=int,
        default=None,
        help="Cap RB lookups (debug)",
    )
    args = ap.parse_args()

    rows: list[dict]
    if args.community_only:
        ofcom_tsv = ASSETS / "ofcom_fm.txt"
        if not ofcom_tsv.exists():
            print(f"error: missing {ofcom_tsv}", file=sys.stderr)
            sys.exit(1)
        rows = load_ofcom_tsv(ofcom_tsv)
    else:
        if args.ofcom:
            ofcom_path = args.ofcom
        else:
            ofcom_path = Path("/tmp/txparamsvhf.csv")
            print("Downloading Ofcom VHF CSV…", file=sys.stderr)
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

    if not args.skip_community:
        services = unique_ofcom_services(rows)
        write_community_streams(services, limit=args.community_limit)


if __name__ == "__main__":
    main()