#!/usr/bin/env bash
source "$(dirname "$0")/common.sh"
fetch_inputs "$ROOT/native/engine.tsv"
fetch_inputs "$ROOT/native/ejs-corresponding.tsv"
python3 -B "$ROOT/native/engine.py" "$SOURCES/yt_dlp-2026.11.23.tar.gz" "$OUT/assets"
cp "$SOURCES/yt-dlp-third-party-licenses.txt" "$OUT/assets/licenses/native/yt-dlp/THIRD_PARTY_LICENSES.txt"
mkdir -p "$OUT/assets/licenses/native/ndk"
cp "$NDK/NOTICE" "$NDK/NOTICE.toolchain" "$OUT/assets/licenses/native/ndk/"
grep -qF 'UNICODE LICENSE V3' "$OUT/assets/licenses/native/ndk/NOTICE"
bash "$ROOT/native/build-quickjs.sh"
TMPDIR="$WORK/quickjs/compiler-scratch" python3 -IBS "$ROOT/native/check-engine.py" \
    "$OUT/assets/runtime/yt-dlp.zip" "$WORK/quickjs/host-qjs"
