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

# Station Finder lists WNYC AM under the FM/Q2 org streams; pin the official AM feed.
MANUAL_AM = {
    "WNYCAM": ("WNYC-AM", "https://am820.wnyc.org/wnycam", "WNYC"),
}


class FetchIncomplete(Exception):
    """Timeout, 5xx, or other incomplete NPR Station Finder response."""


def station_from_http(status: int, body: bytes) -> dict | None:
    """Interpret a completed HTTP response. 404 is a missing org; anything else unusable aborts."""
    if status == 404:
        return None
    if status != 200:
        raise FetchIncomplete(f"HTTP {status}")
    try:
        return json.loads(body.decode("utf-8"))
    except (json.JSONDecodeError, UnicodeDecodeError) as e:
        raise FetchIncomplete("invalid json") from e


def fetch_station(org_id: int) -> dict | None:
    """Return station JSON, or None if this org id does not exist.

    Raises FetchIncomplete on timeouts, 5xx, and truncated/invalid bodies so regen
    can abort instead of treating those as missing organizations.
    """
    req = urllib.request.Request(
        API.format(org_id=org_id),
        headers={"User-Agent": UA, "Accept": "application/json"},
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return station_from_http(resp.status, resp.read())
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise FetchIncomplete(f"org {org_id}: HTTP {e.code}") from e
    except (urllib.error.URLError, TimeoutError) as e:
        raise FetchIncomplete(f"org {org_id}: {e}") from e


def pick_encoding(stream: dict) -> str | None:
    ranked: list[tuple[int, str]] = []
    for url in stream.get("urls") or []:
        href = (url.get("href") or "").strip()
        if not href.startswith("https://"):
            continue
        if UNPLAYABLE.search(href):
            continue
        ctype = (url.get("content-type") or "").lower()
        rel = (url.get("rel") or "").lower()
        if "logo" in rel or ctype.startswith("image/"):
            continue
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


def service_score(stream: dict, brand: dict) -> int | None:
    """Match this org's broadcast service; skip music extras and the other band's feed."""
    band = (brand.get("band") or "").upper()
    call = (brand.get("call") or "").strip().upper()
    freq = str(brand.get("frequency") or "").strip()
    name = (brand.get("name") or "").strip().upper()
    title = (stream.get("title") or "").upper()
    blob = f"{title} {(stream.get('description') or '')}".upper()
    music = bool(stream.get("isMusicOnly"))
    has_am = bool(re.search(r"\bAM\b", blob)) or (band == "AM" and freq and freq in blob)
    has_fm = bool(re.search(r"\bFM\b", blob))
    if band == "AM":
        if has_fm and not has_am:
            return None
        if music and name and name not in title:
            return None
    else:
        if music and name and name not in title:
            return None
        if has_am and not has_fm:
            return None
    score = 0
    if stream.get("primary"):
        score += 20
    compact = re.sub(r"[^A-Z0-9]+", "", blob)
    if call and call in compact:
        score += 30
    if name and name in title:
        score += 20
    if band == "AM" and has_am:
        score += 40
    if band == "FM" and (has_fm or (freq and freq in blob)):
        score += 40
    return score


def pick_stream_url(payload: dict) -> str | None:
    brand = (payload.get("attributes") or {}).get("brand") or {}
    streams = (payload.get("attributes") or {}).get("streamsV2") or []
    scored: list[tuple[int, dict]] = []
    for stream in streams:
        score = service_score(stream, brand)
        if score is None:
            continue
        if pick_encoding(stream) is None:
            continue
        scored.append((score, stream))
    if not scored:
        return None
    scored.sort(key=lambda item: item[0], reverse=True)
    best_score, best = scored[0]
    if len(scored) > 1 and scored[1][0] == best_score:
        t0 = (best.get("title") or "")
        t1 = (scored[1][1].get("title") or "")
        if t0 != t1:
            return None
    return pick_encoding(best)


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
    rows.update(MANUAL_AM)
    lines = [
        f"{display}\t{url}\t{name}\n"
        for _sk, (display, url, name) in sorted(rows.items(), key=lambda kv: kv[1][0].upper())
    ]
    OUT.write_text("".join(lines), encoding="utf-8")


def _self_check() -> None:
    wnyc_streams = [
        {
            "title": "WNYC FM",
            "primary": True,
            "isMusicOnly": False,
            "urls": [{"href": "https://fm939.wnyc.org/wnycfm-npr", "rel": "stream-mp3-audio", "content-type": "audio/mp3"}],
        },
        {
            "title": "New Sounds",
            "primary": False,
            "isMusicOnly": True,
            "urls": [{"href": "https://q2stream.wqxr.org/q2-npr", "rel": "stream-mp3-audio", "content-type": "audio/mp3"}],
        },
    ]
    iowa_streams = [
        {
            "title": "Iowa Public Radio News",
            "primary": True,
            "isMusicOnly": False,
            "urls": [{"href": "https://news-stream.iowapublicradio.org/News.mp3", "rel": "stream-mp3-audio", "content-type": "audio/mp3"}],
        },
        {
            "title": "Iowa Public Radio Studio One",
            "primary": False,
            "isMusicOnly": True,
            "urls": [{"href": "https://studioone-stream.iowapublicradio.org/StudioOne.mp3", "rel": "stream-mp3-audio", "content-type": "audio/mp3"}],
        },
    ]
    wnyc_am = {"attributes": {"brand": {"band": "AM", "call": "WNYC", "frequency": "820", "name": "WNYC"}, "streamsV2": wnyc_streams}}
    wnyc_fm = {"attributes": {"brand": {"band": "FM", "call": "WNYC", "frequency": "93.9", "name": "WNYC"}, "streamsV2": wnyc_streams}}
    iowa_am = {"attributes": {"brand": {"band": "AM", "call": "WOI", "frequency": "640", "name": "Iowa Public Radio"}, "streamsV2": iowa_streams}}
    assert pick_stream_url(wnyc_am) is None
    assert pick_stream_url(wnyc_fm) == "https://fm939.wnyc.org/wnycfm-npr"
    assert pick_stream_url(iowa_am) == "https://news-stream.iowapublicradio.org/News.mp3"
    wpr_music_am = {
        "attributes": {
            "brand": {"band": "AM", "call": "WLBL", "frequency": "930", "name": "WPR Music"},
            "streamsV2": [
                {
                    "title": "WPR Music",
                    "primary": True,
                    "isMusicOnly": True,
                    "urls": [{"href": "https://wpr-ice.streamguys1.com/wpr-music-mp3-96", "rel": "stream-mp3-audio", "content-type": "audio/mp3"}],
                }
            ],
        }
    }
    assert pick_stream_url(wpr_music_am) == "https://wpr-ice.streamguys1.com/wpr-music-mp3-96"
    unplayable_then_https = {
        "attributes": {
            "brand": {"band": "AM", "call": "TEST", "frequency": "810", "name": "TEST"},
            "streamsV2": [
                {
                    "title": "TEST AM",
                    "primary": True,
                    "isMusicOnly": False,
                    "urls": [{"href": "http://example.com/live.mp3", "rel": "stream-mp3-audio", "content-type": "audio/mp3"}],
                },
                {
                    "title": "TEST AM extra",
                    "primary": False,
                    "isMusicOnly": False,
                    "urls": [{"href": "https://example.com/ok.mp3", "rel": "stream-mp3-audio", "content-type": "audio/mp3"}],
                },
            ],
        }
    }
    assert pick_stream_url(unplayable_then_https) == "https://example.com/ok.mp3"
    assert station_from_http(404, b"") is None
    assert station_from_http(200, b'{"attributes":{}}') == {"attributes": {}}
    try:
        station_from_http(503, b"unavailable")
        raise AssertionError("503 should be incomplete")
    except FetchIncomplete:
        pass
    try:
        station_from_http(200, b"not-json")
        raise AssertionError("invalid json should be incomplete")
    except FetchIncomplete:
        pass


def main() -> None:
    _self_check()
    parser = argparse.ArgumentParser()
    parser.add_argument("--am-only", action="store_true", help="Keep existing FM rows; add AM as CALL-AM")
    parser.add_argument("--max-id", type=int, default=2300)
    parser.add_argument("--workers", type=int, default=16)
    args = parser.parse_args()

    existing = load_existing() if args.am_only else {}
    found: dict[str, tuple[str, str, str]] = dict(existing)
    am_n = fm_n = failures = 0

    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        futs = {pool.submit(fetch_station, i): i for i in range(1, args.max_id + 1)}
        for fut in as_completed(futs):
            try:
                payload = fut.result()
            except FetchIncomplete:
                failures += 1
                continue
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

    if failures:
        print(f"{failures} NPR fetches failed; leaving {OUT} unchanged", file=sys.stderr)
        sys.exit(1)
    if am_n + fm_n == 0:
        print(f"no NPR rows this run; leaving {OUT} unchanged", file=sys.stderr)
        sys.exit(1)
    write_rows(found)
    print(f"wrote {OUT} ({len(found)} rows; AM {am_n} this run, FM {fm_n} this run)")


if __name__ == "__main__":
    main()
