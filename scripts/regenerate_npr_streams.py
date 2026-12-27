#!/usr/bin/env python3
"""Rebuild npr_streams.txt from NPR Station Finder.

  python3 scripts/regenerate_npr_streams.py
  python3 scripts/regenerate_npr_streams.py --am-only   # keep FM rows; add brand.band == AM as CALL-AM

Enumerate https://station.api.npr.org/v3/stations/{orgId} (orgId ~1..2300, no auth).
FM stays keyed by call sign. AM is keyed CALL-AM so it cannot collide with an FM call.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "npr_streams.txt"
UA = "LightFM/1.7 (npr catalog regen; https://github.com/runnabro/lightfm)"
API = "https://station.api.npr.org/v3/stations/{org_id}"
UNPLAYABLE = re.compile(r"\.(pls|m3u|mpd|ism|isml)(\?.*)?$", re.I)

sys.path.insert(0, str(Path(__file__).resolve().parent))
from us_am_stream_keys import am_catalog_key, stream_key  # noqa: E402


def fetch_station(org_id: int) -> dict | None:
    req = urllib.request.Request(
        API.format(org_id=org_id),
        headers={"User-Agent": UA, "Accept": "application/json"},
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            if resp.status != 200:
                return None
            return json.loads(resp.read().decode("utf-8"))
    except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError, json.JSONDecodeError):
        return None


def pick_stream_url(payload: dict) -> str | None:
    streams = (payload.get("attributes") or {}).get("streamsV2") or []
    ranked: list[tuple[int, str]] = []
    for stream in streams:
        for url in stream.get("urls") or []:
            href = (url.get("href") or "").strip()
            if not href.startswith("https://"):
                continue
            if UNPLAYABLE.search(href):
                continue
            ctype = (url.get("content-type") or "").lower()
            rel = (url.get("rel") or "").lower()
            score = 0
            if "mp3" in ctype or "mp3" in rel:
                score += 30
            if "aac" in ctype or "aac" in rel:
                score += 20
            if href.endswith(".m3u8"):
                score -= 10
            ranked.append((score, href))
    if not ranked:
        return None
    ranked.sort(reverse=True)
    return ranked[0][1]


def catalog_row(payload: dict) -> tuple[str, str, str] | None:
    brand = (payload.get("attributes") or {}).get("brand") or {}
    band = (brand.get("band") or "").upper()
    call = (brand.get("call") or "").strip()
    name = (brand.get("name") or call).strip()
    if not call or band not in {"AM", "FM"}:
        return None
    url = pick_stream_url(payload)
    if not url:
        return None
    if band == "AM":
        key = am_catalog_key(call)
    else:
        key = re.sub(r"-(FM|LP)$", "", call, flags=re.I)
    if not stream_key(key):
        return None
    return key, url, name or key


def load_existing() -> dict[str, tuple[str, str, str]]:
    out: dict[str, tuple[str, str, str]] = {}
    if not OUT.exists():
        return out
    for line in OUT.read_text(encoding="utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) < 2 or not parts[1].startswith("https://"):
            continue
        name = parts[2] if len(parts) > 2 else parts[0]
        out[stream_key(parts[0])] = (parts[0], parts[1], name)
    return out


def write_rows(rows: dict[str, tuple[str, str, str]]) -> None:
    lines = [
        f"{display}\t{url}\t{name}\n"
        for _sk, (display, url, name) in sorted(rows.items(), key=lambda kv: kv[1][0].upper())
    ]
    OUT.write_text("".join(lines), encoding="utf-8")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--am-only", action="store_true", help="Keep existing FM rows; add AM as CALL-AM")
    parser.add_argument("--max-id", type=int, default=2300)
    parser.add_argument("--workers", type=int, default=16)
    args = parser.parse_args()

    existing = load_existing() if args.am_only else {}
    found: dict[str, tuple[str, str, str]] = dict(existing)
    am_n = fm_n = 0

    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        futs = {pool.submit(fetch_station, i): i for i in range(1, args.max_id + 1)}
        for fut in as_completed(futs):
            payload = fut.result()
            if not payload:
                continue
            row = catalog_row(payload)
            if row is None:
                continue
            key, url, name = row
            sk = stream_key(key)
            band = ((payload.get("attributes") or {}).get("brand") or {}).get("band") or ""
            if band.upper() == "AM":
                if args.am_only and sk in found and not key.upper().endswith("-AM"):
                    continue
                found[sk] = (key, url, name)
                am_n += 1
            else:
                if args.am_only:
                    continue
                found[sk] = (key, url, name)
                fm_n += 1

    write_rows(found)
    print(f"wrote {OUT} ({len(found)} rows; AM {am_n} this run, FM {fm_n} this run)")


if __name__ == "__main__":
    main()
