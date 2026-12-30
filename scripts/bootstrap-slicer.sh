#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
tools="$root/.tools"
metadata="$root/slicer/src/main/resources/dev/voxelbrew/slicer/downloads/linux/prusa-slicer.properties"
url=$(sed -n 's/^url=//p' "$metadata")
digest=$(sed -n 's/^sha256=//p' "$metadata")
executable=$(sed -n 's/^executable=//p' "$metadata")
target="$tools/PrusaSlicer-2.9.8"
archive="$tools/bundled-slicers/$(basename "$url")"
if (( $# )); then
    sudo apt-get update
    sudo apt-get install -y "$@"
fi
mkdir -p "$tools/bundled-slicers" "$target"
if [[ ! -f "$archive" ]]; then
    curl -fL --retry 3 "$url" -o "$archive"
fi
echo "$digest  $archive" | sha256sum -c -
if [[ ! -x "$target/$executable" ]]; then
    chmod u+x "$archive"
    (cd "$target" && "$archive" --appimage-extract >/dev/null)
fi
version=$("$target/$executable" --help | sed -n '1p')
[[ "$version" == PrusaSlicer-2.9.8* ]]
echo "$version"
