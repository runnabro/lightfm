#!/usr/bin/env python3
"""Build fcc_am.csv from the FCC AM Query text dump (list=4).

Keeps service == AM, status == LIC, country == US. Hours-of-operation rows are
collapsed to one coordinate per facility (prefer unlimited, then daytime).
CA/MX international notifications are left out on purpose.

  python3 scripts/generate_fcc_am.py
  python3 scripts/generate_fcc_am.py --dump /path/to/amq.txt
  python3 scripts/generate_fcc_am.py --dump scripts/testdata/fcc-am-empty.dump
  python3 scripts/generate_fcc_am.py --audit-only

Empty or unrecognized dumps (see scripts/testdata/) abort without rewriting fcc_am.csv so
bundled license ticks — including streamless catalog holes — stay explicit.
"""
from __future__ import annotations

import argparse
import re
import sys
import tempfile
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "tool" / "src" / "main" / "assets"
OUT = ASSETS / "fcc_am.csv"
COVERAGE = ROOT / "scripts" / "us_am_coverage.txt"
TESTDATA = Path(__file__).resolve().parent / "testdata"
EMPTY_DUMP = TESTDATA / "fcc-am-empty.dump"
UNRECOGNIZED_DUMP = TESTDATA / "fcc-am-unrecognized.dump"

sys.path.insert(0, str(Path(__file__).resolve().parent))
from us_am_stream_keys import already_am_key_suffix, call_base, is_am_branded  # noqa: E402

UA = "LightFM/1.7 (am catalog; https://github.com/runnabro/lightfm)"
AMQ_URL = (
    "https://transition.fcc.gov/fcc-bin/amq?"
    "state=&call=&arn=&city=&freq=530&fre2=1700&serv=AM&status=LIC"
    "&facid=&class=&list=4&ThisTab=Results+to+This+Page%2FTab&size=9"
)
FREQ_RE = re.compile(r"(\d+)\s*kHz", re.I)
CALL_SUFFIX_RE = re.compile(r"-(AM|FM|LP)$", re.I)
HOURS_RANK = {"UNL": 0, "DAY": 1, "CRI": 2, "NIG": 3}

STREAM_CATALOGS = (
    "manual_streams.txt",
    "iheart_streams.txt",
    "audacy_streams.txt",
    "npr_streams.txt",
    "triton_streams.txt",
    "radiogarden_streams.txt",
    "simulcast_streams.txt",
)
REMAPS = ASSETS / "am_call_remaps.txt"


def dms(hemi: str, deg: str, minutes: str, seconds: str) -> float:
    val = abs(float(deg)) + float(minutes) / 60.0 + float(seconds) / 3600.0
    if hemi.strip().upper() in {"S", "W"}:
        val = -val
    return val


def strip_call(raw: str) -> str:
    return CALL_SUFFIX_RE.sub("", raw.strip()).strip()


def fetch_dump() -> str:
    req = urllib.request.Request(AMQ_URL, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=180) as r:
        return r.read().decode("latin-1")


def parse_rows(text: str) -> list[tuple[str, int, float, float, str, str]]:
    """call, khz, lat, lon, facid, hours — US LIC AM only."""
    out: list[tuple[str, int, float, float, str, str]] = []
    for line in text.splitlines():
        if not line.startswith("|"):
            continue
        p = [x.strip() for x in line.split("|")]
        if len(p) < 27:
            continue
        call = strip_call(p[1])
        freq_s, serv = p[2], p[3]
        hours, status, country = p[5], p[9], p[12]
        facid = p[18]
        ns, latd, latm, lats, ew, lond, lonm, lons = p[19:27]
        if serv != "AM" or status != "LIC" or country != "US":
            continue
        if not call or call == "-":
            continue
        m = FREQ_RE.match(freq_s)
        if not m:
            continue
        khz = int(m.group(1))
        if not 540 <= khz <= 1700:
            continue
        try:
            lat = dms(ns, latd, latm, lats)
            lon = dms(ew, lond, lonm, lons)
        except ValueError:
            continue
        out.append((call, khz, lat, lon, facid, hours))
    return out


def catalog_from_dump(text: str) -> list[tuple[str, int, float, float]] | None:
    """Collapsed US LIC AM rows, or None when the dump is empty or unrecognized."""
    collapsed = collapse_hours(parse_rows(text))
    return collapsed or None


def collapse_hours(
    rows: list[tuple[str, int, float, float, str, str]],
) -> list[tuple[str, int, float, float]]:
    best: dict[str, tuple[int, str, int, float, float]] = {}
    for call, khz, lat, lon, facid, hours in rows:
        rank = HOURS_RANK.get(hours, 9)
        prev = best.get(facid)
        if prev is None or rank < prev[0]:
            best[facid] = (rank, call, khz, lat, lon)
    collapsed = [(call, khz, lat, lon) for _, call, khz, lat, lon in best.values()]
    collapsed.sort(key=lambda r: (r[0], r[1]))
    return collapsed


def write_csv(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    lines = [f"{call},{khz},{lat:.4f},{lon:.4f}\n" for call, khz, lat, lon in rows]
    path.write_text("".join(lines), encoding="utf-8")


def load_am_covered_calls() -> set[str]:
    """FCC call signs that have an AM-qualified catalog row (CALL-AM or AM-branded title)."""
    covered: set[str] = set()
    for name in STREAM_CATALOGS:
        path = ASSETS / name
        if not path.exists():
            continue
        for line in path.read_text(encoding="utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) < 2 or not parts[1].strip().startswith("https://"):
                continue
            key = parts[0]
            title = parts[2] if len(parts) > 2 else key
            if already_am_key_suffix(key) or is_am_branded(title):
                covered.add(call_base(key))
    return covered


def load_am_call_remaps(path: Path = REMAPS) -> list[tuple[str, str, int]]:
    """former, current, kHz — same TSV as bundled am_call_remaps.txt."""
    if not path.exists():
        return []
    out: list[tuple[str, str, int]] = []
    seen: set[str] = set()
    for line in path.read_text(encoding="utf-8").splitlines():
        raw = line.strip()
        if not raw or raw.startswith("#"):
            continue
        parts = raw.split("\t")
        if len(parts) < 3:
            continue
        former, current = call_base(parts[0]), call_base(parts[1])
        try:
            khz = int(parts[2].strip())
        except ValueError:
            continue
        if not is_us_am_call(former) or not is_us_am_call(current):
            continue
        if former == current or not (540 <= khz <= 1700 and khz % 10 == 0):
            continue
        ident = f"{former}->{current}@{khz}"
        if ident in seen:
            continue
        seen.add(ident)
        out.append((former, current, khz))
    return out


def is_us_am_call(base: str) -> bool:
    """Same 3–4-letter K/W rule as AmCallRemaps.parse."""
    return 3 <= len(base) <= 4 and base[0] in "KW" and base.isalpha()


def remapped_fcc_calls(
    rows: list[tuple[str, int, float, float]],
    remaps: list[tuple[str, str, int]],
    streams: set[str],
) -> tuple[set[str], list[str]]:
    """FCC current calls covered only via a former catalog key at that kHz."""
    fcc_ticks = {(call, khz) for call, khz, _, _ in rows}
    extra: set[str] = set()
    hits: list[str] = []
    for former, current, khz in remaps:
        if (current, khz) not in fcc_ticks:
            continue
        if current in streams:
            continue
        if former in streams:
            extra.add(current)
            hits.append(f"{former} → {current} {khz}")
    return extra, hits


def write_coverage(rows: list[tuple[str, int, float, float]], path: Path) -> None:
    unique_calls = sorted({r[0] for r in rows})
    streams = load_am_covered_calls()
    remaps = load_am_call_remaps()
    extra, remap_hits = remapped_fcc_calls(rows, remaps, streams)
    covered = [c for c in unique_calls if c in streams or c in extra]
    gap = [c for c in unique_calls if c not in streams and c not in extra]
    remap_lines = [f"{former}\t{current}\t{khz}" for former, current, khz in remaps]
    lines = [
        "US AM stream coverage audit (FCC unique call signs vs bundled streams)",
        f"unique_fcc_am_calls: {len(unique_calls)}",
        f"covered_by_bundled_streams: {len(covered) - len(extra)}",
        f"covered_via_call_remap: {len(extra)}",
        f"still_no_stream: {len(gap)}",
        "",
        "## call remaps",
        "# former → current kHz (catalog/Radio Browser may still name former)",
        *remap_lines,
        "",
        "## remapped coverage (former catalog key, current FCC call still otherwise uncovered)",
        *(remap_hits or ["(none)"]),
        "",
        "## covered",
        *covered,
        "",
        "## remaining gap",
        *gap,
        "",
    ]
    path.write_text("\n".join(lines), encoding="utf-8")


def apply_dump(text: str, out: Path = OUT, coverage: Path = COVERAGE) -> int:
    """Write catalog + coverage, or leave both unchanged when the dump is empty."""
    collapsed = catalog_from_dump(text)
    if collapsed is None:
        return 1
    write_csv(collapsed, out)
    write_coverage(collapsed, coverage)
    print(f"wrote {out} ({len(collapsed)} US LIC AM facilities)")
    print(f"wrote {coverage}")
    return 0


def _self_check() -> None:
    fields = [""] * 27
    fields[1] = "KGO"
    fields[2] = "810 kHz"
    fields[3] = "AM"
    fields[5] = "UNL"
    fields[9] = "LIC"
    fields[12] = "US"
    fields[18] = "27930"
    fields[19:27] = ["N", "37", "26", "21", "W", "121", "59", "1"]
    sample = "|".join(fields)
    rows = catalog_from_dump(sample)
    assert rows is not None and rows[0][0] == "KGO" and rows[0][1] == 810
    assert catalog_from_dump("") is None
    assert catalog_from_dump("<html>error</html>") is None
    assert catalog_from_dump("|not|an|fcc|row") is None
    empty_text = EMPTY_DUMP.read_text(encoding="latin-1")
    unrecognized_text = UNRECOGNIZED_DUMP.read_text(encoding="latin-1")
    assert catalog_from_dump(empty_text) is None
    assert catalog_from_dump(unrecognized_text) is None

    with tempfile.TemporaryDirectory() as td:
        td_path = Path(td)
        csv_path = td_path / "fcc_am.csv"
        cov_path = td_path / "coverage.txt"
        original_csv = "KSFO,810,37.7700,-122.4200\n"
        original_cov = "old coverage\n"
        csv_path.write_text(original_csv, encoding="utf-8")
        cov_path.write_text(original_cov, encoding="utf-8")
        assert apply_dump(empty_text, csv_path, cov_path) == 1
        assert csv_path.read_text(encoding="utf-8") == original_csv
        assert cov_path.read_text(encoding="utf-8") == original_cov
        assert apply_dump(unrecognized_text, csv_path, cov_path) == 1
        assert csv_path.read_text(encoding="utf-8") == original_csv
        assert cov_path.read_text(encoding="utf-8") == original_cov
    remap_text = "# comment\nKGO\tKSFO\t810\nWEPN\tWEPN\t1050\nBAD\tKSFO\t810\nBAD\nKFMB\tKGB\t761\n"
    with tempfile.NamedTemporaryFile("w", encoding="utf-8", suffix=".txt", delete=False) as tmp:
        tmp.write(remap_text)
        tmp_path = Path(tmp.name)
    try:
        got = load_am_call_remaps(tmp_path)
    finally:
        tmp_path.unlink()
    assert got == [("KGO", "KSFO", 810)]
    remap_kgo = [("KGO", "KSFO", 810)]
    assert remapped_fcc_calls([("KSFO", 560, 0.0, 0.0)], remap_kgo, {"KGO"}) == (set(), [])
    extra, hits = remapped_fcc_calls([("KSFO", 810, 0.0, 0.0)], remap_kgo, {"KGO"})
    assert extra == {"KSFO"} and hits == ["KGO → KSFO 810"]
    assert remapped_fcc_calls([("KSFO", 810, 0.0, 0.0)], remap_kgo, {"KGO", "KSFO"}) == (set(), [])


def main() -> None:
    _self_check()
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--dump", type=Path, help="reuse a saved AM Query list=4 dump")
    ap.add_argument("--audit-only", action="store_true", help="rewrite coverage from existing fcc_am.csv")
    args = ap.parse_args()

    if args.audit_only:
        bundled: list[tuple[str, int, float, float]] = []
        for line in OUT.read_text(encoding="utf-8").splitlines():
            p = line.split(",")
            if len(p) < 4:
                continue
            bundled.append((p[0], int(float(p[1])), float(p[2]), float(p[3])))
        write_coverage(bundled, COVERAGE)
        print(f"wrote {COVERAGE} ({len(bundled)} rows)")
        return

    text = args.dump.read_text(encoding="latin-1") if args.dump else fetch_dump()
    if apply_dump(text) != 0:
        print("no US LIC AM rows in dump; leaving catalog unchanged", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
