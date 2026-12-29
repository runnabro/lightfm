#!/usr/bin/env python3
"""Build ofcom_am.txt from Ofcom TxParams MF (medium-wave) data.

Same TSV shape as ofcom_fm.txt: station, kHz, lat, lon. One row per
transmitter; runtime keeps the nearest per channel within 90 km.

  python3 scripts/generate_ofcom_am.py
  python3 scripts/generate_ofcom_am.py --csv /path/to/txparamsmf.csv
"""
from __future__ import annotations

import argparse
import csv
import io
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "ofcom_am.txt"
COVERAGE = ROOT / "scripts" / "gb_am_coverage.txt"

UA = "LightFM-regenerate/1.0"
OFFICIAL_CSV = (
    "https://www.ofcom.org.uk/siteassets/resources/documents/spectrum/"
    "tv-transmitter-guidance/tech-parameters/txparamsmf.csv"
)
# Same Ofcom MF extract, hosted by a TxParams visualiser if ofcom.org.uk 403s.
MIRROR_CSV = "https://www.radiocontent.co.uk/ofcomtxparams/txparamsmf.csv"

AM_MIN_KHZ, AM_MAX_KHZ, AM_STEP = 531, 1602, 9


def fetch_csv() -> str:
    last_err: Exception | None = None
    for url in (OFFICIAL_CSV, MIRROR_CSV):
        req = urllib.request.Request(url, headers={"User-Agent": UA})
        try:
            with urllib.request.urlopen(req, timeout=120) as r:
                return r.read().decode("utf-8", "replace")
        except Exception as e:  # noqa: BLE001 — try the next host
            last_err = e
            print(f"warn: {url}: {e}", file=sys.stderr)
    raise SystemExit(f"could not download Ofcom MF CSV: {last_err}")


def catalog_from_csv(text: str) -> list[tuple[str, int, float, float]]:
    rows = list(csv.reader(io.StringIO(text)))
    if not rows:
        return []
    header = [h.strip() for h in rows[0]]
    cols = {h: i for i, h in enumerate(header)}
    for need in ("Station", "Frequency", "Lat", "Long"):
        if need not in cols:
            return []
    out: list[tuple[str, int, float, float]] = []
    seen: set[tuple[str, int, float, float]] = set()
    for raw in rows[1:]:
        if len(raw) <= max(cols["Station"], cols["Frequency"], cols["Lat"], cols["Long"]):
            continue
        station = raw[cols["Station"]].strip()
        if not station:
            continue
        try:
            khz = int(round(float(raw[cols["Frequency"]].strip())))
            lat = float(raw[cols["Lat"]].strip())
            lon = float(raw[cols["Long"]].strip())
        except ValueError:
            continue
        if khz < AM_MIN_KHZ or khz > AM_MAX_KHZ:
            continue
        if (khz - AM_MIN_KHZ) % AM_STEP != 0:
            continue
        rec = (station, khz, round(lat, 6), round(lon, 6))
        if rec in seen:
            continue
        seen.add(rec)
        out.append(rec)
    out.sort(key=lambda r: (r[0].casefold(), r[1], r[2], r[3]))
    return out


def write_tsv(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    path.write_text(
        "".join(f"{name}\t{khz}\t{lat}\t{lon}\n" for name, khz, lat, lon in rows),
        encoding="utf-8",
    )


def write_coverage(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    names = sorted({r[0] for r in rows}, key=str.casefold)
    lines = [
        "GB AM license overlay (Ofcom TxParams MF)",
        f"unique_ofcom_am_services: {len(names)}",
        f"transmitter_rows: {len(rows)}",
        "",
        "## services",
        *names,
        "",
    ]
    path.write_text("\n".join(lines), encoding="utf-8")


def _self_check() -> None:
    sample = (
        "Date,Station,Area,Site,Licence,Frequency,NGR,Site Ht,Lat,Long\n"
        "01/01/1900,Talk Sport,London,Brookmans Park,AL000001,1089,TL26040481,127,"
        "51.727848,-0.176463\n"
        "01/01/1900,Talk Sport,London,Brookmans Park,AL000001,1089,TL26040481,127,"
        "51.727848,-0.176463\n"
        "01/01/1900,Skip FM,London,X,AL0,97.3,TL,1,51.5,-0.1\n"
    )
    rows = catalog_from_csv(sample)
    assert len(rows) == 1
    assert rows[0][0] == "Talk Sport" and rows[0][1] == 1089
    assert catalog_from_csv("") == []
    assert catalog_from_csv("not,a,header\n") == []


def main() -> None:
    _self_check()
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--csv", type=Path, help="reuse a saved txparamsmf.csv")
    args = ap.parse_args()

    text = args.csv.read_text(encoding="utf-8", errors="replace") if args.csv else fetch_csv()
    collapsed = catalog_from_csv(text)
    if not collapsed:
        print("no Ofcom MF rows; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)
    write_tsv(collapsed, OUT)
    write_coverage(collapsed, COVERAGE)
    print(f"wrote {OUT} ({len(collapsed)} Ofcom MF transmitters)")
    print(f"wrote {COVERAGE}")


if __name__ == "__main__":
    main()
