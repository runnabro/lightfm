#!/usr/bin/env python3
"""Build au_am.txt from the ACMA MF AM stations book (frequency order).

Keeps National / Commercial / Community rows with a call sign. HPON and
call-less rows are left out. Same TSV shape as ofcom_fm.txt: name, kHz,
lat, lon.

  python3 scripts/generate_au_am.py
  python3 scripts/generate_au_am.py --text /path/to/txparams.txt
  python3 scripts/generate_au_am.py --pdf /path/to/3_MF_AM_Radio_in_Frequency_Order.pdf
"""
from __future__ import annotations

import argparse
import re
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "au_am.txt"
COVERAGE = ROOT / "scripts" / "au_am_coverage.txt"

UA = "LightFM/1.7 (am catalog; https://github.com/runnabro/lightfm)"
OFFICIAL_PDF = (
    "https://www.acma.gov.au/sites/default/files/2026-07/"
    "3%20MF%20AM%20Radio%20in%20Frequency%20Order.pdf"
)
AM_MIN_KHZ, AM_MAX_KHZ, AM_STEP = 531, 1602, 9
AU_CALL_RE = re.compile(r"^(?:VL)?[1-8][A-Z]{2,3}$")
PURPOSE = {"NATIONAL", "COMMERCIAL", "COMMUNITY", "HPON"}
PATTERN = {"OD", "DA"}
KHZ_RE = re.compile(r"^\d{3,4}$")
INT_RE = re.compile(r"^-?\d+$")


def fetch_pdf() -> bytes:
    req = urllib.request.Request(OFFICIAL_PDF, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def khz_ok(khz: int) -> bool:
    if khz < AM_MIN_KHZ or khz > AM_MAX_KHZ:
        return False
    return (khz - AM_MIN_KHZ) % AM_STEP == 0


def dms(deg: int, minutes: int, seconds: int) -> float:
    sign = -1.0 if deg < 0 else 1.0
    return deg + sign * (abs(minutes) / 60.0 + abs(seconds) / 3600.0)


def split_cells(line: str) -> list[str]:
    raw = [c.strip() for c in line.strip().strip("|").split("|")]
    out: list[str] = []
    for cell in raw:
        if not cell:
            continue
        if " " in cell and INT_RE.match(cell.replace(" ", "").replace("-", "", 1) or "x"):
            out.extend(cell.split())
        else:
            out.append(cell)
    return out


def coord_nums(nums: list[int]) -> list[int]:
    """Latitude is south-negative; skip a leading integer power if present."""
    for i, n in enumerate(nums):
        if i + 5 >= len(nums):
            break
        lat_d, lon_d = n, nums[i + 3]
        if -45 <= lat_d <= -9 and 110 <= lon_d <= 180:
            return nums[i : i + 6]
    return []


def row_from_parts(
    khz: int | None,
    call: str | None,
    purpose: str,
    nums: list[int],
) -> tuple[str, int, float, float] | None:
    if purpose == "HPON" or not call or khz is None or not khz_ok(khz):
        return None
    coords = coord_nums(nums)
    if len(coords) < 6:
        return None
    lat_d, lat_m, lat_s, lon_d, lon_m, lon_s = coords
    if lat_m > 60 or lon_m > 60 or lat_s > 60 or lon_s > 60:
        return None
    lat, lon = dms(lat_d, lat_m, lat_s), dms(lon_d, lon_m, lon_s)
    return (call, khz, round(lat, 6), round(lon, 6))


def parse_table_row(
    cells: list[str], current_khz: int | None
) -> tuple[int | None, tuple[str, int, float, float] | None]:
    if not cells or "acma" in {c.lower() for c in cells}:
        return current_khz, None
    khz = current_khz
    rest = list(cells)
    if rest and KHZ_RE.match(rest[0]) and khz_ok(int(rest[0])):
        khz = int(rest.pop(0))
    call = rest.pop(0).upper() if rest and AU_CALL_RE.match(rest[0].upper()) else None
    purpose = ""
    nums: list[int] = []
    for cell in rest:
        up = cell.upper()
        if up in PURPOSE:
            purpose = up
            continue
        if INT_RE.match(cell):
            nums.append(int(cell))
    return khz, row_from_parts(khz, call, purpose, nums)


def parse_plain_line(
    line: str, current_khz: int | None
) -> tuple[int | None, tuple[str, int, float, float] | None]:
    tokens = line.split()
    if len(tokens) < 8:
        return current_khz, None
    khz = current_khz
    i = 0
    if KHZ_RE.match(tokens[0]) and khz_ok(int(tokens[0])):
        khz = int(tokens[0])
        i = 1
    call = None
    if i < len(tokens) and AU_CALL_RE.match(tokens[i].upper()):
        call = tokens[i].upper()
        i += 1
    purpose_i = next((j for j in range(i, len(tokens)) if tokens[j].upper() in PURPOSE), -1)
    if purpose_i < 0:
        return khz, None
    purpose = tokens[purpose_i].upper()
    nums = [int(t) for t in tokens[purpose_i + 1 :] if INT_RE.match(t)]
    return khz, row_from_parts(khz, call, purpose, nums)


def catalog_from_text(text: str) -> list[tuple[str, int, float, float]]:
    out: list[tuple[str, int, float, float]] = []
    seen: set[tuple[str, int, float, float]] = set()
    khz: int | None = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "MF AM" in line:
            continue
        if "|" in line:
            khz, rec = parse_table_row(split_cells(line), khz)
        else:
            khz, rec = parse_plain_line(line, khz)
        if rec is None or rec in seen:
            continue
        seen.add(rec)
        out.append(rec)
    out.sort(key=lambda r: (r[0], r[1], r[2], r[3]))
    return out


def catalog_from_pdf(blob: bytes) -> list[tuple[str, int, float, float]]:
    """Best-effort extract of Latin-1 strings from an ACMA stations-book PDF."""
    chunks: list[str] = []
    for m in re.finditer(rb"[\x20-\x7e\n]{8,}", blob):
        chunks.append(m.group().decode("latin-1", "replace"))
    return catalog_from_text("\n".join(chunks))


def write_tsv(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    path.write_text(
        "".join(f"{call}\t{khz}\t{lat}\t{lon}\n" for call, khz, lat, lon in rows),
        encoding="utf-8",
    )


def write_coverage(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    names = sorted({r[0] for r in rows})
    lines = [
        "Australian AM license overlay (ACMA MF AM stations book)",
        f"unique_au_am_calls: {len(names)}",
        f"transmitter_rows: {len(rows)}",
        "",
        "## calls",
        *names,
        "",
    ]
    path.write_text("\n".join(lines), encoding="utf-8")


def _self_check() -> None:
    sample = (
        "| Frequency | Call– | Area Served | Purpose |\n"
        "| 693 | 3AW | Melbourne | Commercial | DA | 5k | -37 | 47 | 55 | 144 | 36 | 59 | 10301710 |\n"
        "| | 4KQ | Brisbane | Commercial | DA | 5k | -27 | 27 | 49 | 153 | 8 | 47 | 1385007 |\n"
        "| 531 | | Adelaide | HPON | OD | 500 | -34 | 50 | 14 | 138 | 34 | 28 | 1170737 |\n"
        "873 2GB Sydney Commercial OD 6k -33 50 22 151 3 46 1385019\n"
        "2GB Sydney Commercial OD 8k -33 50 17 151 3 46 1385019\n"
        "747 Gosford HPON OD 0 -33 25 14 151 19 32 11304283\n"
    )
    rows = catalog_from_text(sample)
    calls = {r[0]: r for r in rows}
    assert "3AW" in calls and calls["3AW"][1] == 693
    assert abs(calls["3AW"][2] + 37.7986) < 0.002
    assert abs(calls["3AW"][3] - 144.6164) < 0.002
    assert "4KQ" in calls and calls["4KQ"][1] == 693
    assert "2GB" in calls and calls["2GB"][1] == 873
    assert all(r[0] != "" for r in rows)
    assert catalog_from_text("") == []
    assert all(r[1] != 531 for r in rows)


def main() -> None:
    _self_check()
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--text", type=Path, help="reuse extracted stations-book text")
    ap.add_argument("--pdf", type=Path, help="reuse a saved frequency-order PDF")
    args = ap.parse_args()

    if args.text:
        collapsed = catalog_from_text(args.text.read_text(encoding="utf-8", errors="replace"))
    elif args.pdf:
        collapsed = catalog_from_pdf(args.pdf.read_bytes())
    else:
        try:
            collapsed = catalog_from_pdf(fetch_pdf())
        except Exception as e:  # noqa: BLE001 — leave the bundled table alone
            print(f"could not download ACMA MF PDF: {e}", file=sys.stderr)
            sys.exit(1)
    if not collapsed:
        print("no ACMA MF AM rows; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)
    write_tsv(collapsed, OUT)
    write_coverage(collapsed, COVERAGE)
    print(f"wrote {OUT} ({len(collapsed)} Australian AM transmitters)")
    print(f"wrote {COVERAGE}")


if __name__ == "__main__":
    main()
