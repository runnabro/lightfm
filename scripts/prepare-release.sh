#!/usr/bin/env bash
# Compute (and optionally write) the next Light library version.
#
# Light preflight requires versionName to match tag vX.Y.Z, and versionCode
# strictly above the last successful submit. This script is the source of those
# two fields so feature PRs do not have to bump them.
#
# Usage:
#   ./scripts/prepare-release.sh [--bump patch|minor|major] [--write] [--notes-file PATH]
set -euo pipefail

here="$(cd "$(dirname "$0")/.." && pwd)"
cd "$here"

bump="patch"
write=0
notes_file=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --bump)
      bump="${2:-}"
      shift 2
      ;;
    --write)
      write=1
      shift
      ;;
    --notes-file)
      notes_file="${2:-}"
      shift 2
      ;;
    *)
      echo "error: unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

case "$bump" in
  patch|minor|major) ;;
  *)
    echo "error: --bump must be patch, minor, or major (got '${bump}')" >&2
    exit 2
    ;;
esac

toml_path="tool/lighttool.toml"
if [[ ! -f "$toml_path" ]]; then
  echo "error: missing ${toml_path}" >&2
  exit 1
fi

parse_field() {
  local content=$1
  local key=$2
  printf '%s\n' "$content" | sed -n "s/^${key} = //p" | head -1 | tr -d '"'
}

toml_at() {
  local rev=$1
  git show "${rev}^{commit}:tool/lighttool.toml" 2>/dev/null
}

bump_semver() {
  local ver=$1
  local kind=$2
  local major minor patch
  IFS=. read -r major minor patch <<< "$ver"
  case "$kind" in
    major) echo "$((major + 1)).0.0" ;;
    minor) echo "${major}.$((minor + 1)).0" ;;
    patch) echo "${major}.${minor}.$((patch + 1))" ;;
  esac
}

is_semver() {
  [[ "$1" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
}

toml="$(cat "$toml_path")"
cur_code="$(parse_field "$toml" versionCode)"
cur_name="$(parse_field "$toml" versionName)"

if [[ ! "$cur_code" =~ ^[0-9]+$ ]]; then
  echo "error: versionCode must be a positive integer, got '${cur_code}'" >&2
  exit 1
fi
if ! is_semver "$cur_name"; then
  echo "error: versionName must be semver X.Y.Z, got '${cur_name}'" >&2
  exit 1
fi

latest_name="$cur_name"
latest_code="$cur_code"
latest_tag=""
max_tag_code=-1

while IFS= read -r tag; do
  [[ -z "$tag" ]] && continue
  name="${tag#v}"
  if is_semver "$name"; then
    if [[ "$(printf '%s\n%s\n' "$latest_name" "$name" | sort -t. -k1,1n -k2,2n -k3,3n | tail -1)" == "$name" ]]; then
      latest_name="$name"
    fi
  fi
  tag_toml="$(toml_at "$tag" || true)"
  if [[ -n "$tag_toml" ]]; then
    tag_code="$(parse_field "$tag_toml" versionCode)"
    if [[ "$tag_code" =~ ^[0-9]+$ ]] && (( tag_code > max_tag_code )); then
      max_tag_code=$tag_code
      latest_tag="$tag"
    fi
  fi
done < <(git tag -l 'v*' | sort -V)

if (( max_tag_code > latest_code )); then
  latest_code=$max_tag_code
fi

next_name="$(bump_semver "$latest_name" "$bump")"
while git rev-parse -q --verify "refs/tags/v${next_name}" >/dev/null; do
  next_name="$(bump_semver "$next_name" "$bump")"
done
next_code=$((latest_code + 1))

anchor=""
if git rev-parse -q --verify "refs/tags/v${latest_name}" >/dev/null; then
  anchor="v${latest_name}"
elif [[ -n "$latest_tag" ]]; then
  anchor="$latest_tag"
fi

notes=""
if [[ -n "$anchor" ]]; then
  notes="$(git log --no-merges --pretty=format:'- %s' "${anchor}..HEAD")"
else
  notes="$(git log --no-merges --pretty=format:'- %s' -20)"
fi
if [[ -z "$notes" ]]; then
  notes="- (no commits since ${anchor:-start})"
fi

echo "current: versionName=${cur_name} versionCode=${cur_code}"
if [[ -n "$latest_tag" ]]; then
  echo "highest tagged versionCode: ${max_tag_code} (${latest_tag})"
fi
echo "next:    versionName=${next_name} versionCode=${next_code} (bump=${bump})"
echo "tag:     v${next_name}"
echo "notes:"
printf '%s\n' "$notes"

if [[ -n "$notes_file" ]]; then
  mkdir -p "$(dirname "$notes_file")"
  printf '%s\n' "$notes" >"$notes_file"
fi

if (( write == 0 )); then
  exit 0
fi

tmp="$(mktemp)"
awk -v code="$next_code" -v name="$next_name" '
  /^versionCode = / { print "versionCode = " code; next }
  /^versionName = / { print "versionName = \"" name "\""; next }
  { print }
' "$toml_path" >"$tmp"
mv "$tmp" "$toml_path"
echo "wrote ${toml_path}"
