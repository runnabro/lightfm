#!/usr/bin/env bash
# Gate Light library tags: versionName must match the tag, and versionCode must
# be above every prior v* tag. Feature PRs do not bump versions; use
# ./scripts/prepare-release.sh (or the Prepare release workflow) before tagging.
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
    echo "Run the Prepare release workflow (or ./scripts/prepare-release.sh --write) so the tag commit carries the bump." >&2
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
      echo "Run the Prepare release workflow so versionCode is above the last library submit." >&2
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

echo "version fields are well-formed; shipping PRs do not require a bump (use Prepare release before tagging)."
exit 0
