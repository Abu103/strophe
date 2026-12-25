#!/usr/bin/env bash
# Materialize the pinned NSH v0.11.0 fork used by the Spike 1 Windows harness.
# Downloads the commit tarball, verifies its SHA-256, extracts it to vendor/nsh
# and applies patches/nsh-v0.11.0/*.patch in order. Idempotent.
set -euo pipefail

NSH_COMMIT="02c8f4fbae450c705340178e1ce34e49a44961c8"
NSH_TARBALL_SHA256="22a43f32f5fac5b3c96f397f5e32047b8d1344b47e557d6a038e87c9a9dd3d7f"
NSH_URL="https://github.com/longbridge/nsh/archive/${NSH_COMMIT}.tar.gz"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
VENDOR_DIR="${VENDOR_DIR:-$ROOT/vendor/nsh}"
PATCH_DIR="$ROOT/patches/nsh-v0.11.0"
STAMP="$VENDOR_DIR/.strophe-patched"

if [ -d "$VENDOR_DIR" ] && [ -f "$STAMP" ] && [ "$(cat "$STAMP")" = "$NSH_COMMIT" ]; then
  echo "NSH fork already materialized at $VENDOR_DIR"
  exit 0
fi

mapfile -t PATCHES < <(find "$PATCH_DIR" -maxdepth 1 -name '*.patch' | sort)
if [ "${#PATCHES[@]}" -eq 0 ]; then
  echo "no patches found in $PATCH_DIR" >&2
  exit 1
fi

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

echo "Downloading NSH ${NSH_COMMIT}"
curl -fsSL "$NSH_URL" -o "$WORK/nsh.tar.gz"
echo "${NSH_TARBALL_SHA256}  $WORK/nsh.tar.gz" | sha256sum -c -
tar -xzf "$WORK/nsh.tar.gz" -C "$WORK"
SRC="$(find "$WORK" -maxdepth 1 -mindepth 1 -type d | head -n 1)"
if [ ! -d "$SRC/crates/nsh-platform-windows" ]; then
  echo "downloaded archive does not look like NSH source" >&2
  exit 1
fi

rm -rf "$VENDOR_DIR"
mkdir -p "$(dirname "$VENDOR_DIR")"
mv "$SRC" "$VENDOR_DIR"

git -C "$VENDOR_DIR" init -q
for patch in "${PATCHES[@]}"; do
  # Git on Windows checks patches out with CRLF; the extracted source is LF.
  clean="$WORK/$(basename "$patch")"
  tr -d '\r' < "$patch" > "$clean"
  echo "Applying $(basename "$patch")"
  git -C "$VENDOR_DIR" apply --whitespace=nowarn "$clean"
done
rm -rf "$VENDOR_DIR/.git"

printf '%s\n' "$NSH_COMMIT" > "$STAMP"
echo "NSH fork ready at $VENDOR_DIR"
