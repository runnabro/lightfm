#!/usr/bin/env bash
# Install LightFM into a light-sdk clone and build the :tool debug APK.
# Usage: ./scripts/build-in-sdk.sh [path-to-light-sdk]
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
# ICY lock-screen titles need ≥ 0.4.5; pin fresh clones to the current SDK release.
LIGHT_SDK_TAG="${LIGHT_SDK_TAG:-v0.4.7}"
sdk="${1:-$here/.context/light-sdk}"
if [[ $# -gt 0 ]]; then
  shift
fi

if [[ ! -d "$sdk/tool" ]]; then
  echo "Cloning light-sdk ${LIGHT_SDK_TAG} into $sdk…" >&2
  mkdir -p "$(dirname "$sdk")"
  git clone --depth 1 --branch "$LIGHT_SDK_TAG" https://github.com/lightphone/light-sdk.git "$sdk"
else
  echo "Using existing SDK clone at $sdk (build against ${LIGHT_SDK_TAG} or later; ICY titles need ≥ v0.4.5)" >&2
fi

"$here/install-into-sdk.sh" "$sdk"

if [[ ! -f "$sdk/local.properties" ]]; then
  if [[ -z "${ANDROID_HOME:-}" && -z "${ANDROID_SDK_ROOT:-}" ]]; then
    echo "error: set ANDROID_HOME (or create $sdk/local.properties with sdk.dir=…)" >&2
    exit 1
  fi
  sdk_dir="${ANDROID_HOME:-$ANDROID_SDK_ROOT}"
  {
    echo "sdk.dir=$sdk_dir"
    if [[ -n "${GPR_USER:-}" && -n "${GPR_KEY:-}" ]]; then
      echo "gpr.user=${GPR_USER}"
      echo "gpr.key=${GPR_KEY}"
    elif command -v gh >/dev/null 2>&1; then
      echo "gpr.user=$(gh api user -q .login 2>/dev/null || echo "")"
      echo "gpr.key=$(gh auth token 2>/dev/null || echo "")"
    fi
  } >"$sdk/local.properties"
fi

extra=()
if grep -q 'com.thelightphone.sdk.emulator' "$sdk/tool/lighttool.toml" 2>/dev/null; then
  extra+=(-DlightSdk.allowAltServerPackage=true)
fi

cd "$sdk"
./gradlew :tool:assembleDebug "${extra[@]}" "$@"
echo ""
echo "APK: $sdk/tool/build/outputs/apk/debug/tool-debug.apk"