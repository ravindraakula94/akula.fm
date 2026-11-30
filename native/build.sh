#!/usr/bin/env bash
source "$(dirname "$0")/common.sh"
bash "$ROOT/native/setup-ndk.sh"
bash "$ROOT/native/build-engine.sh"
bash "$ROOT/native/build-python.sh"
bash "$ROOT/native/build-ffmpeg.sh"
python3 -B "$ROOT/native/bundle.py" bundle --runtime "$OUT" --sources "$SOURCES" \
    --output "$ROOT/build/distributions/native-sources.zip"
