#!/usr/bin/env python3
"""AM/FM catalog key helpers shared by iHeart rekey, NPR regen, and simulcast copy.

AM rows are written as CALL-AM so StreamOverrides.streamKey becomes CALLAM and cannot
collide with an FM CALL tick. Dual AM+FM titles keep the unsuffixed key (FM still
matches when the title names that FM frequency) and also get a CALL-AM copy.
"""
from __future__ import annotations

import re

AM_FREQ_RE = re.compile(r"\b([5-9]\d{2}|1[0-9]{3})\b")
AM_WORD_RE = re.compile(r"\bAM\b", re.I)
FM_FREQ_RE = re.compile(r"(?<!\d)(8[7-9]|9\d|10[0-7])\.(\d)(?!\d)")
NON_ALNUM = re.compile(r"[^A-Z0-9]")


def stream_key(raw: str) -> str:
    return NON_ALNUM.sub("", raw.upper())


def is_us_am_khz(khz: int) -> bool:
    return 540 <= khz <= 1700 and khz % 10 == 0


def fm_freqs_in_title(title: str) -> list[float]:
    out: list[float] = []
    for m in FM_FREQ_RE.finditer(title):
        freq = int(m.group(1)) + int(m.group(2)) / 10.0
        if 87.5 <= freq <= 108.0:
            out.append(freq)
    return list(dict.fromkeys(out))


def am_khz_in_title(title: str) -> list[int]:
    out: list[int] = []
    for m in AM_FREQ_RE.finditer(title.upper()):
        khz = int(m.group(1))
        if is_us_am_khz(khz):
            out.append(khz)
    return list(dict.fromkeys(out))


def is_call_prefix(raw: str) -> bool:
    return 3 <= len(raw) <= 4 and raw[0] in "KWNX" and raw.isalpha()


def already_am_key_suffix(key: str) -> bool:
    """True for WBZAM / WBZ-AM, false for real calls KPAM / WHAM / KAMU."""
    k = stream_key(key)
    if not k.endswith("AM") or len(k) < 5:
        return False
    return is_call_prefix(k[:-2])


def call_base(call: str) -> str:
    k = stream_key(call)
    if k.endswith("FM") and is_call_prefix(k[:-2]):
        return k[:-2]
    if k.endswith("AM") and is_call_prefix(k[:-2]):
        return k[:-2]
    return k


def am_catalog_key(call: str) -> str:
    return f"{call_base(call)}-AM"


def is_am_branded(title: str) -> bool:
    n = title.upper()
    if AM_WORD_RE.search(n):
        return True
    if am_khz_in_title(title):
        return True
    # NewsRadio 1030 is AM via kHz; NewsRadio 95 WXTK is FM 95.1 — branding alone is not AM.
    return False


def is_dual_am_fm(title: str) -> bool:
    return is_am_branded(title) and bool(fm_freqs_in_title(title))


def rekey_catalog_line(line: str) -> list[str]:
    """Return 1–2 TSV lines: pure AM becomes CALL-AM; dual keeps CALL and adds CALL-AM."""
    raw = line.rstrip("\n")
    if not raw.strip():
        return [line] if line.endswith("\n") or not line else [line]
    parts = raw.split("\t")
    if len(parts) < 2:
        return [line if line.endswith("\n") else line + "\n"]
    key, url = parts[0], parts[1]
    name = parts[2] if len(parts) > 2 else key
    rest = "\t".join(parts[1:])
    suffix = "\n" if line.endswith("\n") else ""
    if already_am_key_suffix(key):
        return [f"{am_catalog_key(key)}\t{rest}{suffix}"]
    if not is_am_branded(name):
        return [f"{key}\t{rest}{suffix}"]
    am_line = f"{am_catalog_key(key)}\t{rest}{suffix}"
    if is_dual_am_fm(name):
        return [f"{key}\t{rest}{suffix}", am_line]
    return [am_line]


def rekey_catalog_text(text: str) -> str:
    out: list[str] = []
    seen: set[str] = set()
    for line in text.splitlines(keepends=True):
        for item in rekey_catalog_line(line):
            k = item.split("\t", 1)[0]
            sk = stream_key(k)
            if not sk or sk in seen:
                if not sk:
                    out.append(item if item.endswith("\n") else item + "\n")
                continue
            seen.add(sk)
            out.append(item if item.endswith("\n") else item + "\n")
    return "".join(out)


if __name__ == "__main__":
    assert am_catalog_key("KFI") == "KFI-AM"
    assert am_catalog_key("WBZ-AM") == "WBZ-AM"
    assert am_catalog_key("WBZAM") == "WBZ-AM"
    assert call_base("KAMU") == "KAMU"
    assert call_base("KPAM") == "KPAM"
    assert is_am_branded("KFI AM 640")
    assert is_am_branded("TalkRadio 790 KABC")
    assert is_am_branded("WBZ NewsRadio 1030")
    assert not is_am_branded("Wild 94.9")
    assert not is_am_branded("NewsRadio 95 WXTK")
    assert is_dual_am_fm("850 AM / 94.1 FM KOA")
    assert not is_dual_am_fm("KFI AM 640")
    text = rekey_catalog_text(
        "KFI\thttps://example.com/kfi\tKFI AM 640\n"
        "KOA\thttps://example.com/koa\t850 AM / 94.1 FM KOA\n"
        "KYLD\thttps://example.com/kyld\tWild 94.9\n"
        "WBZAM\thttps://example.com/wbz\tWBZ NewsRadio 1030\n"
        "KAMU\thttps://example.com/kamu\tKAMU\n"
        "WXTK\thttps://example.com/wxtk\tNewsRadio 95 WXTK\n"
    )
    assert "KFI-AM\thttps://example.com/kfi\tKFI AM 640\n" in text
    assert "KFI\thttps://example.com/kfi\tKFI AM 640\n" not in text
    assert "KOA\thttps://example.com/koa\t850 AM / 94.1 FM KOA\n" in text
    assert "KOA-AM\thttps://example.com/koa\t850 AM / 94.1 FM KOA\n" in text
    assert "KYLD\thttps://example.com/kyld\tWild 94.9\n" in text
    assert "WBZ-AM\thttps://example.com/wbz\tWBZ NewsRadio 1030\n" in text
    assert "KAMU\thttps://example.com/kamu\tKAMU\n" in text
    assert "WXTK\thttps://example.com/wxtk\tNewsRadio 95 WXTK\n" in text
    assert "WXTK-AM\thttps://example.com/wxtk\tNewsRadio 95 WXTK\n" not in text
    print("us_am_stream_keys ok")
