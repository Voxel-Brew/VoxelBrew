#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
tools="$root/.tools"
app="$tools/PrusaSlicer-2.9.8/PrusaSlicer.app"
if [[ ! -x "$app/Contents/MacOS/PrusaSlicer" ]]; then
    mkdir -p "$tools/downloads" "$tools/PrusaSlicer-2.9.8"
    archive="$tools/downloads/PrusaSlicer-2.9.8-macos.dmg"
    if [[ ! -f "$archive" ]]; then
        curl -fL --retry 3 'https://github.com/prusa3d/PrusaSlicer/releases/download/version_2.9.8/PrusaSlicer-2.9.8.dmg' -o "$archive"
    fi
    echo "5197755e24f3f11d354b8920b95dbaed20049ad4cea70656d2a7f7e98171a2c3  $archive" | shasum -a 256 -c -
    mount="$tools/slicer-mount"
    mkdir -p "$mount"
    hdiutil attach -nobrowse -readonly -mountpoint "$mount" "$archive"
    trap 'hdiutil detach "$mount"' EXIT
    # Prefer an app bundle on the mounted image. Some upstream layouts put it
    # inside a package/subdirectory; extract only when necessary, never install drivers.
    source_app=$(find "$mount" -type d -name PrusaSlicer.app -prune -print -quit)
    if [[ -z "$source_app" ]]; then
        package=$(find "$mount" -name '*.pkg' -print -quit)
        if [[ -z "$package" ]]; then
            echo 'No PrusaSlicer.app or installer package found on the pinned image:' >&2
            find "$mount" -maxdepth 3 -print >&2
            exit 1
        fi
        expanded="$tools/slicer-expanded-2.9.8"
        if [[ ! -d "$expanded" ]]; then pkgutil --expand-full "$package" "$expanded"; fi
        source_app=$(find "$expanded" -type d -name PrusaSlicer.app -prune -print -quit)
    fi
    test -n "$source_app"
    ditto "$source_app" "$app"
fi
version=$("$app/Contents/MacOS/PrusaSlicer" --help | sed -n '1p')
[[ "$version" == PrusaSlicer-2.9.8* ]]
echo "$version"
