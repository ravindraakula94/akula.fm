#!/usr/bin/env bash
# Shared by the Linux/WSL native builds; nothing is downloaded when sourced.
set -euo pipefail
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
CACHE=${AKULA_NATIVE_CACHE:-"$HOME/.cache/akula-fm-native"}
SOURCES="$CACHE/sources"
WORK="$CACHE/work"
NDK="$CACHE/android-ndk-r28c"
TOOLS="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
OUT=${AKULA_NATIVE_OUT:-"$ROOT/build/source-runtime"}
JOBS=${AKULA_JOBS:-4}
ABIS=(arm64-v8a armeabi-v7a x86 x86_64)
export SOURCE_DATE_EPOCH=1762905600 LC_ALL=C TZ=UTC

fetch_inputs() {
    local lock=$1 hash file url extra
    mkdir -p "$SOURCES"
    while IFS=$'\t' read -r hash file url extra || [[ -n "$hash" ]]; do
        [[ -z "$hash" || "$hash" == \#* ]] && continue
        [[ "$hash" =~ ^[a-f0-9]{64}$ && "$file" =~ ^[a-zA-Z0-9._+-]+$ && "$url" == https://* && -z "$extra" ]] ||
            { echo "Invalid input in $lock: $file" >&2; return 1; }
        if [[ ! -f "$SOURCES/$file" ]]; then
            if [[ -f "$ROOT/sources/$file" ]]; then
                cp "$ROOT/sources/$file" "$SOURCES/$file.part"
            else
                curl --fail --show-error --silent --location --proto '=https' --proto-redir '=https' \
                    --output "$SOURCES/$file.part" "$url"
            fi
            (cd "$SOURCES" && printf '%s  %s.part\n' "$hash" "$file" | sha256sum -c -)
            mv "$SOURCES/$file.part" "$SOURCES/$file"
        else
            (cd "$SOURCES" && printf '%s  %s\n' "$hash" "$file" | sha256sum -c -)
        fi
    done < "$lock"
}

android_target() {
    case "$1" in
        arm64-v8a) TRIPLE=aarch64-linux-android ;;
        armeabi-v7a) TRIPLE=armv7a-linux-androideabi ;;
        x86) TRIPLE=i686-linux-android ;;
        x86_64) TRIPLE=x86_64-linux-android ;;
        *) echo "Unsupported Android ABI: $1" >&2; return 1 ;;
    esac
    export CC="$TOOLS/${TRIPLE}29-clang" CXX="$TOOLS/${TRIPLE}29-clang++"
    export AR="$TOOLS/llvm-ar" RANLIB="$TOOLS/llvm-ranlib" STRIP="$TOOLS/llvm-strip" NM="$TOOLS/llvm-nm"
}
