#!/usr/bin/env bash
# Copy the LightFM tool sources into a light-sdk clone's `tool/` module so it can be built.
# Usage: ./install-into-sdk.sh [path-to-light-sdk-clone]
# Default clone path: ./.context/light-sdk
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
sdk="${1:-$(cd "$here/.context/light-sdk" && pwd)}"
tool_source="$here/tool"
pkg="com/lightfm/radio"
source_pkg="$tool_source/src/main/kotlin/$pkg"
source_assets="$tool_source/src/main/assets"

if [[ ! -d "$sdk/tool" ]]; then
  echo "error: '$sdk' doesn't look like a light-sdk clone (no tool/ dir)." >&2
  echo "       pass the path: ./install-into-sdk.sh /path/to/light-sdk" >&2
  exit 1
fi

# LightStreamDisplay.IcyTitle / streamMetadata landed in 0.4.5.
python3 - "$sdk" <<'PY'
import re, sys
from pathlib import Path
props = Path(sys.argv[1]) / "gradle.properties"
text = props.read_text() if props.exists() else ""
m = re.search(r"(?m)^sdkVersion=(.*)$", text)
ver = (m.group(1).strip() if m else "") or "unknown"
def parts(v):
    try:
        return tuple(int(x) for x in v.split("."))
    except ValueError:
        return None
need = (0, 4, 5)
got = parts(ver)
if got is None or got < need:
    print(f"error: light-sdk {ver} is too old; LightFM needs ≥ 0.4.5 (current pin is v0.4.7).", file=sys.stderr)
    sys.exit(1)
print(f"SDK clone version {ver}")
PY

if [[ ! -d "$source_pkg" || ! -f "$tool_source/lighttool.toml" || ! -d "$source_assets" ]]; then
  echo "error: LightFM source files are missing; expected them under '$tool_source'." >&2
  exit 1
fi

echo "Installing LightFM → $sdk/tool"
echo "Replaces com/lightfm/radio and removes other tool packages (duplicate @InitialScreen)."
# This SDK clone is shared across tools; only LightFM may remain or KSP fails.
if [[ -d "$sdk/tool/src/main/kotlin/com" ]]; then
  for pkg_dir in "$sdk/tool/src/main/kotlin/com"/*; do
    [[ -d "$pkg_dir" ]] || continue
    [[ "$(basename "$pkg_dir")" == "lightfm" ]] && continue
    rm -rf "$pkg_dir"
  done
fi
rm -rf "$sdk/tool/src/main/kotlin/$pkg"
mkdir -p "$sdk/tool/src/main/kotlin/$pkg"
cp "$source_pkg"/*.kt "$sdk/tool/src/main/kotlin/$pkg/"
cp "$tool_source/lighttool.toml" "$sdk/tool/lighttool.toml"
mkdir -p "$sdk/tool/src/main/assets"
cp -R "$source_assets/." "$sdk/tool/src/main/assets/"
if [[ -d "$tool_source/src/test/kotlin/$pkg" ]]; then
  mkdir -p "$sdk/tool/src/test/kotlin/$pkg"
  cp "$tool_source/src/test/kotlin/$pkg"/*.kt "$sdk/tool/src/test/kotlin/$pkg/"
fi

# The stock SDK's media3 setup omits the HLS module, so any .m3u8 stream (many radio streams are
# HLS) crashes ExoPlayer with ClassNotFoundException. Add the matching media3-exoplayer-hls
# dependency (idempotent, version pulled from the SDK's own catalog) so HLS streams play.
python3 - "$sdk" <<'PY'
import sys, os, re
sdk = sys.argv[1]
build = os.path.join(sdk, "tool/build.gradle.kts")
if not os.path.exists(build):
    print("warn: tool/build.gradle.kts not found; skipping HLS patch"); raise SystemExit(0)
s = open(build).read()
if "LightFM-hls" in s:
    print("HLS dependency patch already present"); raise SystemExit(0)
ver = "1.10.1"
try:
    m = re.search(r'(?m)^\s*media3\s*=\s*"([^"]+)"', open(os.path.join(sdk, "gradle/libs.versions.toml")).read())
    if m: ver = m.group(1)
except Exception:
    pass
anchor = 'implementation(project(":sdk:client"))'
s = s.replace(anchor, anchor + f'\n    implementation("androidx.media3:media3-exoplayer-hls:{ver}") // LightFM-hls', 1)
open(build, "w").write(s)
print(f"patched tool build for media3-exoplayer-hls:{ver}")
PY

# ICY now-playing: sanitize StreamTitle (iTunesTrackId etc.) and join ID3/ICY artist
# so the LightOS lock/home now-playing and the tool marquee show the same line.
python3 "$here/scripts/patch-sdk-icy.py" "$sdk" "$here/sdk-patches/IcyNowPlaying.kt"
python3 "$here/scripts/patch-sdk-live-resume.py" "$sdk"

# (Screen-off playback is now handled by the SDK's detached-audio capability — `capabilities =
# ["detached-audio"]` in lighttool.toml + a Detached player — so the old wake-mode patch is gone.)

echo "Done. Next:"
echo "  cd \"$sdk\""
echo "  # ensure local.properties has gpr.user / gpr.key (GitHub PAT with read:packages)"
echo "  ./gradlew :tool:installDebug"
