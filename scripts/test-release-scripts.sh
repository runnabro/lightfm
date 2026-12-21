#!/usr/bin/env bash
# Exercise check-tool-version.sh and prepare-release.sh in a throwaway git repo.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

mkdir -p "$tmp/tool" "$tmp/scripts" "$tmp/tool/src/main"
cp "$root/scripts/check-tool-version.sh" "$tmp/scripts/"
cp "$root/scripts/prepare-release.sh" "$tmp/scripts/"
chmod +x "$tmp/scripts/"*.sh

write_toml() {
  local code=$1
  local name=$2
  cat >"$tmp/tool/lighttool.toml" <<EOF
[tool]
id = "com.lightfm.radio"
versionCode = ${code}
versionName = "${name}"
EOF
}

cd "$tmp"
git init -q
git config user.email "test@example.com"
git config user.name "Test"
write_toml 1 "1.0.0"
echo "src" > tool/src/main/app.kt
git add tool scripts
git commit -q -m "initial"
git tag v1.0.0

echo "changed" >> tool/src/main/app.kt
git add tool/src/main/app.kt
git commit -q -m "shipping change without bump"

if ! ./scripts/check-tool-version.sh --base v1.0.0 >/tmp/check-pr.out 2>&1; then
  echo "FAIL: shipping change without bump should pass" >&2
  cat /tmp/check-pr.out >&2
  exit 1
fi

if ./scripts/check-tool-version.sh --base v1.0.0 --tag v1.0.1 >/tmp/check-tag.out 2>&1; then
  echo "FAIL: tag v1.0.1 with versionName 1.0.0 should fail" >&2
  cat /tmp/check-tag.out >&2
  exit 1
fi

./scripts/prepare-release.sh --bump patch --write --notes-file /tmp/notes.md >/tmp/prep.out
name="$(sed -n 's/^versionName = "\(.*\)"/\1/p' tool/lighttool.toml)"
code="$(sed -n 's/^versionCode = //p' tool/lighttool.toml)"
if [[ "$name" != "1.0.1" || "$code" != "2" ]]; then
  echo "FAIL: expected 1.0.1 / 2, got ${name} / ${code}" >&2
  cat /tmp/prep.out >&2
  exit 1
fi
if ! grep -q "shipping change without bump" /tmp/notes.md; then
  echo "FAIL: release notes missing commit subject" >&2
  cat /tmp/notes.md >&2
  exit 1
fi

git add tool/lighttool.toml
git commit -q -m "release bump"
git tag v1.0.1
if ! ./scripts/check-tool-version.sh --tag v1.0.1 >/tmp/check-ok.out 2>&1; then
  echo "FAIL: matching tag should pass" >&2
  cat /tmp/check-ok.out >&2
  exit 1
fi

write_toml 0 "1.0.2"
git add tool/lighttool.toml
git commit -q -m "drop code"
if ./scripts/check-tool-version.sh --base v1.0.1 >/tmp/check-drop.out 2>&1; then
  echo "FAIL: versionCode drop should fail" >&2
  cat /tmp/check-drop.out >&2
  exit 1
fi

# Tag names ahead of toml (v1.4.1 tagged on 1.4.0 metadata) must not reuse 1.4.1.
write_toml 12 "1.4.0"
git add tool/lighttool.toml
git commit -q -m "desynced tag"
git tag v1.4.1
./scripts/prepare-release.sh --bump patch --write >/tmp/prep2.out
name="$(sed -n 's/^versionName = "\(.*\)"/\1/p' tool/lighttool.toml)"
code="$(sed -n 's/^versionCode = //p' tool/lighttool.toml)"
if [[ "$name" != "1.4.2" || "$code" != "13" ]]; then
  echo "FAIL: expected skip of existing tag 1.4.1 -> 1.4.2 / 13, got ${name} / ${code}" >&2
  cat /tmp/prep2.out >&2
  exit 1
fi

echo "ok"
