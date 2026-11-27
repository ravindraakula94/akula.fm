#!/usr/bin/env bash
source "$(dirname "$0")/common.sh"
fetch_inputs "$ROOT/native/engine.tsv"
python3 "$ROOT/native/engine.py" "$SOURCES/yt_dlp-2026.11.23.tar.gz" "$OUT/assets"
cp "$SOURCES/yt-dlp-third-party-licenses.txt" "$OUT/assets/licenses/native/yt-dlp/THIRD_PARTY_LICENSES.txt"
mkdir -p "$OUT/assets/licenses/native/ndk"
cp "$NDK/NOTICE" "$NDK/NOTICE.toolchain" "$OUT/assets/licenses/native/ndk/"
