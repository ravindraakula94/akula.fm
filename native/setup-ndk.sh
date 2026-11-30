#!/usr/bin/env bash
source "$(dirname "$0")/common.sh"
[[ "$(uname -sm)" == 'Linux x86_64' ]] || { echo 'Use an x86_64 Linux build host (or WSL2).' >&2; exit 1; }
fetch_inputs "$ROOT/native/ndk.tsv"
if [[ ! -f "$NDK/.akula-verified" ]]; then
    [[ ! -e "$NDK" ]] || { echo "Incomplete toolchain at $NDK. Inspect it before retrying." >&2; exit 1; }
    stage=$(mktemp -d "$CACHE/ndk.XXXXXXXX")
    unzip -q "$SOURCES/android-ndk-r28c-linux.zip" -d "$stage"
    grep -qx 'Pkg.Revision = 28.2.13676358' "$stage/android-ndk-r28c/source.properties"
    touch "$stage/android-ndk-r28c/.akula-verified"
    mv "$stage/android-ndk-r28c" "$NDK"
    rmdir "$stage"
fi
"$TOOLS/clang" --version
