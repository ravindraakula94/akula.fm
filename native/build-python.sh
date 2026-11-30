#!/usr/bin/env bash
# Build the Android command-line interpreter (an executable PIE, not a libpython DSO).
set -euo pipefail
source "$(dirname "$0")/python-host.sh"
fetch_inputs "$ROOT/native/python-corresponding.tsv"
sqlite_id=$(unzip -p "$SOURCES/sqlite-src-3540100.zip" sqlite-src-3540100/manifest.uuid)
if [[ ! "$sqlite_id" =~ ^[a-f0-9]{64}$ ]] ||
    ! grep -Eq "^#define SQLITE_SOURCE_ID .* ${sqlite_id}\"$" "$src/sqlite-amalgamation-3540100/sqlite3.h"; then
    echo "SQLite source tree does not correspond to the compiled amalgamation" >&2
    exit 1
fi
source "$ROOT/native/python-target.sh"
python_outputs "$@"
