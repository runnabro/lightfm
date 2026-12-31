#!/usr/bin/env python3
"""Build jp_am.txt from MIC 無線局等情報検索 (特定地上基幹放送局 / 中波放送).

Call, kHz, and transmitter city come from the public Web-API. Coordinates are
the GSI address search of the first listed 設置場所. A masked first line is
skipped entirely (not replaced by a later 演奏所). Same TSV shape as
ofcom_fm.txt: name, kHz, lat, lon. A GSI request/parse failure aborts without
rewriting the catalog.

  python3 scripts/generate_jp_am.py
  python3 scripts/generate_jp_am.py --json /path/to/mic_am.json
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import time
import urllib.parse
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "jp_am.txt"
COVERAGE = ROOT / "scripts" / "jp_am_coverage.txt"

UA = "LightFM/1.7 (am catalog; https://github.com/runnabro/lightfm)"
MIC_LIST = (
    "https://www.tele.soumu.go.jp/musen/list"
    "?ST=1&OF=2&OW=BC&KHS=BMF&MK=BBC&DA=1&DC=2&SC=1"
)
GSI_SEARCH = "https://msearch.gsi.go.jp/address-search/AddressSearch"
AM_MIN_KHZ, AM_MAX_KHZ, AM_STEP = 531, 1602, 9
CALL_RE = re.compile(r"\b(JO[A-Z]{2,3})\b")
KHZ_RE = re.compile(r"(\d{3,4})\s*kHz", re.I)
MASKED_SITE = re.compile(r"^\*+$")
JP_BBOX = (24.0, 46.5, 122.0, 154.0)


class GeocodeError(Exception):
    """Request or parse failure — abort before rewriting the catalog."""


def _request(url: str, timeout: int = 180) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def fetch_mic() -> dict:
    return json.loads(_request(MIC_LIST).decode("utf-8"))


def first_location(raw: str) -> str:
    """First 設置場所 line. A masked first line is rejected — not the later 演奏所."""
    for part in re.split(r"[\n\r]+", raw.replace("\\n", "\n")):
        loc = part.strip()
        if not loc:
            continue
        if MASKED_SITE.match(loc):
            return ""
        return loc
    return ""


def call_of(sig: str) -> str | None:
    m = CALL_RE.search((sig or "").replace("\\n", " ").upper())
    return m.group(1) if m else None


def khz_of(spec: str) -> int | None:
    m = KHZ_RE.search((spec or "").replace("\\n", " "))
    if not m:
        return None
    khz = int(m.group(1))
    if khz < AM_MIN_KHZ or khz > AM_MAX_KHZ:
        return None
    if (khz - AM_MIN_KHZ) % AM_STEP != 0:
        return None
    return khz


def catalog_from_mic(payload: dict) -> list[tuple[str, int, str]]:
    out: list[tuple[str, int, str]] = []
    seen: set[tuple[str, int, str]] = set()
    for rec in payload.get("musen") or []:
        detail = rec.get("detailInfo") or {}
        listed = rec.get("listInfo") or {}
        call = call_of(detail.get("identificationSignals") or "")
        khz = khz_of(detail.get("radioSpec1") or "")
        loc = first_location(
            detail.get("radioEuipmentLocation") or listed.get("tdfkCd") or ""
        )
        if call is None or khz is None or not loc:
            continue
        rec_t = (call, khz, loc)
        if rec_t in seen:
            continue
        seen.add(rec_t)
        out.append(rec_t)
    out.sort(key=lambda r: (r[0], r[1], r[2]))
    return out


def gsi_coords(rows: object, address: str) -> tuple[float, float] | None:
    """Parse a GSI JSON body. Empty list is a no-match; a hit without coords aborts."""
    if not isinstance(rows, list):
        raise GeocodeError(f"GSI lookup returned non-list for {address}")
    if not rows:
        return None
    geom = (rows[0] or {}).get("geometry") or {}
    coords = geom.get("coordinates") or []
    if len(coords) < 2:
        raise GeocodeError(f"GSI lookup had missing coordinates for {address}")
    try:
        lon, lat = float(coords[0]), float(coords[1])
    except (TypeError, ValueError) as e:
        raise GeocodeError(f"GSI lookup had bad coordinates for {address}: {e}") from e
    lat_lo, lat_hi, lon_lo, lon_hi = JP_BBOX
    if not (lat_lo <= lat <= lat_hi and lon_lo <= lon <= lon_hi):
        return None
    return lat, lon


def geocode(address: str) -> tuple[float, float] | None:
    """Return coords, None for a genuine no-match, or raise GeocodeError."""
    q = urllib.parse.urlencode({"q": address})
    try:
        blob = _request(f"{GSI_SEARCH}?{q}", timeout=30)
        rows = json.loads(blob.decode("utf-8"))
    except Exception as e:  # noqa: BLE001 — abort regen rather than a partial catalog
        raise GeocodeError(f"GSI lookup failed for {address}: {e}") from e
    return gsi_coords(rows, address)


def with_coords(
    rows: list[tuple[str, int, str]],
    pause_s: float = 0.05,
) -> list[tuple[str, int, float, float]]:
    cache: dict[str, tuple[float, float] | None] = {}
    out: list[tuple[str, int, float, float]] = []
    seen: set[tuple[str, int, float, float]] = set()
    for i, (call, khz, loc) in enumerate(rows):
        if loc not in cache:
            cache[loc] = geocode(loc)
            time.sleep(pause_s)
        xy = cache[loc]
        if xy is None:
            print(f"warn: no coords for {call} {khz} ({loc})", file=sys.stderr)
            continue
        rec = (call, khz, round(xy[0], 4), round(xy[1], 4))
        if rec in seen:
            continue
        seen.add(rec)
        out.append(rec)
        if (i + 1) % 50 == 0:
            print(f"geocoded {i + 1}/{len(rows)}", file=sys.stderr)
    out.sort(key=lambda r: (r[0], r[1]))
    return out


def write_tsv(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    path.write_text(
        "".join(f"{call}\t{khz}\t{lat:.4f}\t{lon:.4f}\n" for call, khz, lat, lon in rows),
        encoding="utf-8",
    )


def write_coverage(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    unique = sorted({r[0] for r in rows})
    lines = [
        "Japanese AM license overlay (MIC 特定地上基幹放送局 / 中波放送)",
        f"unique_jp_am_calls: {len(unique)}",
        f"transmitter_rows: {len(rows)}",
        "",
        "## calls",
        *unique,
        "",
    ]
    path.write_text("\n".join(lines), encoding="utf-8")


def _self_check() -> None:
    sample = {
        "musen": [
            {
                "detailInfo": {
                    "identificationSignals": "*****        JOAK",
                    "radioSpec1": "A3E\\t594 kHz\\t300  kW",
                    "radioEuipmentLocation": "埼玉県久喜市\\n\\n東京都渋谷区",
                }
            },
            {
                "detailInfo": {
                    "identificationSignals": "JONR         *****",
                    "radioSpec1": "A3E\\t1008 kHz\\t50  kW",
                    "radioEuipmentLocation": "大阪府高石市",
                }
            },
            {
                "detailInfo": {
                    "identificationSignals": "*****",
                    "radioSpec1": "A3E\\t594 kHz\\t10  kW",
                    "radioEuipmentLocation": "東京都渋谷区",
                }
            },
            {
                "detailInfo": {
                    "identificationSignals": "JOAK",
                    "radioSpec1": "A3E\\t80.0 MHz\\t1  kW",
                    "radioEuipmentLocation": "東京都渋谷区",
                }
            },
            {
                "detailInfo": {
                    "identificationSignals": "JOXX",
                    "radioSpec1": "A3E\\t594 kHz\\t10  kW",
                    "radioEuipmentLocation": "*****\\n\\n東京都渋谷区",
                }
            },
        ]
    }
    rows = catalog_from_mic(sample)
    assert rows == [
        ("JOAK", 594, "埼玉県久喜市"),
        ("JONR", 1008, "大阪府高石市"),
    ]
    assert catalog_from_mic({"musen": []}) == []
    assert first_location("埼玉県久喜市\n東京都渋谷区") == "埼玉県久喜市"
    assert first_location("*****\n東京都渋谷区") == ""
    assert gsi_coords([], "x") is None
    try:
        gsi_coords([{"geometry": {"type": "Point"}}], "x")
    except GeocodeError:
        pass
    else:
        raise AssertionError("expected GeocodeError for a hit without coordinates")
    assert gsi_coords([{"geometry": {"coordinates": [139.6669, 36.0622]}}], "x") == (
        36.0622,
        139.6669,
    )


def main() -> None:
    _self_check()
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--json", type=Path, help="reuse a saved MIC list JSON")
    args = ap.parse_args()

    payload = json.loads(args.json.read_text(encoding="utf-8")) if args.json else fetch_mic()
    pending = catalog_from_mic(payload)
    if not pending:
        print("no Japanese AM rows; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)
    try:
        collapsed = with_coords(pending)
    except GeocodeError as e:
        print(f"{e}; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)
    if not collapsed:
        print("no geocoded Japanese AM rows; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)
    write_tsv(collapsed, OUT)
    write_coverage(collapsed, COVERAGE)
    print(f"wrote {OUT} ({len(collapsed)} Japanese AM transmitters)")
    print(f"wrote {COVERAGE}")


if __name__ == "__main__":
    main()
