#!/usr/bin/env bash
# Fail library releases that reuse the last successful versionCode, or tag a
# commit whose lighttool.toml versionName does not match the tag.
#
# Usage: ./scripts/check-tool-version.sh [--base <ref>] [--head <ref>] [--tag vX.Y.Z]
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"

base_ref=""
head_ref="HEAD"
tag_name=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --base) base_ref="${2:-}"; shift 2 ;;
    --head) head_ref="${2:-}"; shift 2 ;;
    --tag) tag_name="${2:-}"; shift 2 ;;
    *)
      echo "error: unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

if [[ -z "$tag_name" && "${GITHUB_REF:-}" == refs/tags/v* ]]; then
  tag_name="${GITHUB_REF#refs/tags/}"
fi
if [[ -z "$base_ref" && -n "${GITHUB_BASE_REF:-}" ]]; then
  base_ref="origin/${GITHUB_BASE_REF}"
fi
if [[ -z "$base_ref" ]] && git rev-parse --verify origin/main >/dev/null 2>&1; then
  base_ref="origin/main"
fi

toml_at() {
  local rev=$1
  git show "${rev}^{commit}:tool/lighttool.toml" 2>/dev/null
}

parse_field() {
  local content=$1
  local key=$2
  printf '%s\n' "$content" | sed -n "s/^${key} = //p" | head -1 | tr -d '"'
}

head_toml="$(toml_at "$head_ref")" || {
  echo "error: no tool/lighttool.toml at ${head_ref}" >&2
  exit 1
}

head_code="$(parse_field "$head_toml" versionCode)"
head_name="$(parse_field "$head_toml" versionName)"

if [[ ! "$head_code" =~ ^[0-9]+$ ]]; then
  echo "error: versionCode must be a positive integer, got '${head_code}'" >&2
  exit 1
fi
if [[ ! "$head_name" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "error: versionName must be semver X.Y.Z, got '${head_name}'" >&2
  exit 1
fi

echo "HEAD ${head_ref}: versionName=${head_name} versionCode=${head_code}"

if [[ -n "$tag_name" ]]; then
  expected="${tag_name#v}"
  if [[ "$head_name" != "$expected" ]]; then
    echo "error: tag ${tag_name} requires versionName \"${expected}\" in tool/lighttool.toml (found \"${head_name}\")." >&2
    echo "Light library preflight will reject this tag." >&2
    exit 1
  fi
fi

max_prior_tag_code() {
  local skip="${1:-}"
  local tag tag_toml tag_code
  max_tag_code=-1
  max_tag=""
  while IFS= read -r tag; do
    [[ -z "$tag" || "$tag" == "$skip" ]] && continue
    tag_toml="$(toml_at "$tag")" || continue
    tag_code="$(parse_field "$tag_toml" versionCode)"
    if [[ "$tag_code" =~ ^[0-9]+$ ]] && (( tag_code > max_tag_code )); then
      max_tag_code=$tag_code
      max_tag=$tag
    fi
  done < <(git tag -l 'v*' | sort -V)
}

require_code_above_tags() {
  local skip="${1:-}"
  max_prior_tag_code "$skip"
  if (( max_tag_code >= 0 )); then
    echo "highest tagged versionCode: ${max_tag_code} (${max_tag})"
    if (( head_code <= max_tag_code )); then
      echo "error: versionCode ${head_code} is not above ${max_tag} (versionCode ${max_tag_code})." >&2
      echo "Bump versionCode (and versionName) in tool/lighttool.toml before tagging a library build." >&2
      exit 1
    fi
  fi
}

if [[ -n "$tag_name" ]]; then
  require_code_above_tags "$tag_name"
  echo "tag ${tag_name} matches lighttool.toml and versionCode is above prior tags."
  exit 0
fi

if [[ -z "$base_ref" ]] || ! git rev-parse --verify "$base_ref" >/dev/null 2>&1; then
  require_code_above_tags
  exit 0
fi

base_toml="$(toml_at "$base_ref")" || exit 0
base_code="$(parse_field "$base_toml" versionCode)"
base_name="$(parse_field "$base_toml" versionName)"
echo "base ${base_ref}: versionName=${base_name} versionCode=${base_code}"

if [[ "$base_code" =~ ^[0-9]+$ ]] && (( head_code < base_code )); then
  echo "error: versionCode dropped from ${base_code} to ${head_code}." >&2
  exit 1
fi

changed="$(git diff --name-only "${base_ref}...${head_ref}")"
shipping=0
while IFS= read -r path; do
  case "$path" in
    tool/src/main/*|tool/build.gradle.kts|tool/lighttool.toml) shipping=1 ;;
  esac
done <<< "$changed"

if (( shipping == 0 )); then
  exit 0
fi

require_code_above_tags

bumped=0
if [[ "$base_code" =~ ^[0-9]+$ ]] && (( head_code > base_code )); then
  bumped=1
fi
if [[ "$head_name" != "$base_name" && "$bumped" == 1 ]]; then
  echo "shipping tool changes include a version bump (${base_name}/${base_code} -> ${head_name}/${head_code})."
  exit 0
fi
echo "error: shipping files under tool/ changed without bumping both versionName and versionCode in tool/lighttool.toml." >&2
echo "Library builds require versionCode above the last successful submit; bump it in this PR so a tag of main can ship." >&2
echo "changed:" >&2
printf '%s\n' "$changed" | sed -n 's/^/  /p' >&2
exit 1
