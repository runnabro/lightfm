#!/usr/bin/env python3
"""Build ca_am.txt from the ISED broadcasting database (amstatio.dbf).

Keeps Canadian-province BANNER=O (operating) AM rows. Night-site DDMMSS coords,
falling back to the day site when the night site is empty. 530 kHz TIS and
carrier-current (CC) rows are left out. Same TSV shape as ofcom_fm.txt:
name, kHz, lat, lon.

  python3 scripts/generate_ca_am.py
  python3 scripts/generate_ca_am.py --zip /path/to/baserad.zip
"""
from __future__ import annotations

import argparse
import io
import struct
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "ca_am.txt"
COVERAGE = ROOT / "scripts" / "ca_am_coverage.txt"

UA = "LightFM/1.7 (am catalog; https://github.com/runnabro/lightfm)"
BASERAD_URL = "https://www.ic.gc.ca/engineering/BC_DBF_FILES/baserad.zip"

# ISED PROVINCE for Canada. "CA" in this file is California, not Canada.
CA_PROVINCES = {
    "AB",
    "BC",
    "MB",
    "NB",
    "NF",
    "NL",
    "NS",
    "NT",
    "NU",
    "ON",
    "PE",
    "QC",
    "SK",
    "YT",
}
AM_MIN_KHZ, AM_MAX_KHZ, AM_STEP = 540, 1700, 10


def fetch_zip() -> bytes:
    req = urllib.request.Request(BASERAD_URL, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=180) as r:
        return r.read()


def read_dbf(data: bytes) -> list[dict[str, str]]:
    nrecords = struct.unpack_from("<I", data, 4)[0]
    header_len = struct.unpack_from("<H", data, 8)[0]
    rec_len = struct.unpack_from("<H", data, 10)[0]
    fields: list[tuple[str, int]] = []
    off = 32
    while off < header_len - 1 and data[off] != 0x0D:
        name = data[off : off + 11].split(b"\x00", 1)[0].decode("latin-1").strip()
        length = data[off + 16]
        fields.append((name, length))
        off += 32
    rows: list[dict[str, str]] = []
    pos = header_len
    for _ in range(nrecords):
        rec = data[pos : pos + rec_len]
        pos += rec_len
        if not rec or rec[0:1] == b"*":
            continue
        d: dict[str, str] = {}
        o = 1
        for name, length in fields:
            d[name] = rec[o : o + length].decode("latin-1", "replace").strip()
            o += length
        rows.append(d)
    return rows


def dms(raw: str, west: bool = False) -> float | None:
    """ISED AM lat/lon is DDMMSS (west-positive longitude)."""
    if not raw:
        return None
    try:
        v = abs(int(float(raw)))
    except ValueError:
        return None
    if v == 0:
        return None
    seconds = v % 100
    minutes = (v // 100) % 100
    degrees = v // 10000
    if seconds > 59 or minutes > 59:
        return None
    dec = degrees + minutes / 60.0 + seconds / 3600.0
    if west:
        if dec > 180:
            dec = 360 - dec
        return -dec
    return dec


def coords(row: dict[str, str]) -> tuple[float, float] | None:
    lat = dms(row.get("LATITUDE", ""))
    lon = dms(row.get("LONGITUDE", ""), west=True)
    if lat is None or lon is None:
        lat = dms(row.get("LATITUDE2", ""))
        lon = dms(row.get("LONGITUDE2", ""), west=True)
    if lat is None or lon is None:
        return None
    if not (41.0 <= lat <= 84.0 and -141.0 <= lon <= -52.0):
        return None
    return lat, lon


def khz_of(row: dict[str, str]) -> int | None:
    try:
        khz = int(round(float(row.get("FREQUENCY", ""))))
    except ValueError:
        return None
    if khz < AM_MIN_KHZ or khz > AM_MAX_KHZ:
        return None
    if (khz - AM_MIN_KHZ) % AM_STEP != 0:
        return None
    return khz


def catalog_from_dbf(rows: list[dict[str, str]]) -> list[tuple[str, int, float, float]]:
    out: list[tuple[str, int, float, float]] = []
    seen: set[tuple[str, int, float, float]] = set()
    for row in rows:
        if row.get("PROVINCE", "").upper() not in CA_PROVINCES:
            continue
        if row.get("BANNER", "").upper() != "O":
            continue
        if row.get("CLASS", "").upper() == "CC":
            continue
        call = row.get("CALL_SIGN", "").strip().upper()
        if not call or call.startswith("-"):
            continue
        khz = khz_of(row)
        xy = coords(row)
        if khz is None or xy is None:
            continue
        rec = (call, khz, round(xy[0], 4), round(xy[1], 4))
        if rec in seen:
            continue
        seen.add(rec)
        out.append(rec)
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
        "Canadian AM license overlay (ISED amstatio.dbf, BANNER=O)",
        f"unique_ca_am_calls: {len(unique)}",
        f"transmitter_rows: {len(rows)}",
        "",
        "## calls",
        *unique,
        "",
    ]
    path.write_text("\n".join(lines), encoding="utf-8")


def dbf_from_zip(blob: bytes) -> bytes | None:
    with zipfile.ZipFile(io.BytesIO(blob)) as zf:
        for name in zf.namelist():
            if name.lower().endswith("amstatio.dbf"):
                return zf.read(name)
    return None


def _self_check() -> None:
    sample = {
        "PROVINCE": "ON",
        "CALL_SIGN": "CFRB",
        "FREQUENCY": "1010.00",
        "CLASS": "A",
        "LATITUDE": "433017",
        "LONGITUDE": "793749",
        "LATITUDE2": "0",
        "LONGITUDE2": "0",
        "BANNER": "O",
    }
    rows = catalog_from_dbf(
        [
            sample,
            {**sample, "BANNER": "A", "CALL_SIGN": "SKIP-ALLOT"},
            {**sample, "PROVINCE": "NY", "CALL_SIGN": "WABC"},
            {**sample, "FREQUENCY": "530.00", "CALL_SIGN": "CHLO"},
            {
                **sample,
                "CALL_SIGN": "CFTR",
                "FREQUENCY": "680.00",
                "LATITUDE": "0",
                "LONGITUDE": "0",
                "LATITUDE2": "431250",
                "LONGITUDE2": "793629",
            },
        ]
    )
    calls = {r[0]: r for r in rows}
    assert "CFRB" in calls and calls["CFRB"][1] == 1010
    assert abs(calls["CFRB"][2] - 43.5047) < 0.0002
    assert abs(calls["CFRB"][3] + 79.6303) < 0.0002
    assert "CFTR" in calls and calls["CFTR"][1] == 680
    assert "WABC" not in calls and "CHLO" not in calls and "SKIP-ALLOT" not in calls
    assert catalog_from_dbf([]) == []


def main() -> None:
    _self_check()
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--zip", type=Path, help="reuse a saved ISED baserad.zip")
    args = ap.parse_args()

    blob = args.zip.read_bytes() if args.zip else fetch_zip()
    dbf = dbf_from_zip(blob)
    if dbf is None:
        print("no amstatio.dbf in zip; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)
    collapsed = catalog_from_dbf(read_dbf(dbf))
    if not collapsed:
        print("no Canadian operating AM rows; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)
    write_tsv(collapsed, OUT)
    write_coverage(collapsed, COVERAGE)
    print(f"wrote {OUT} ({len(collapsed)} Canadian operating AM stations)")
    print(f"wrote {COVERAGE}")


if __name__ == "__main__":
    main()
