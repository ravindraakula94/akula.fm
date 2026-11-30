#!/usr/bin/env bash
# Invoked after compilation: keep per-file credits and alternate terms, not
# only the two projects' top-level licenses. Include headers and assembler.
set -euo pipefail
dir=$1
ffmpeg=$2
lame=$3
notices=$4
abi=$5
ndk=$6

python3 -I - "$dir" "$ffmpeg" "$lame" "$abi" "$ndk" <<'PY' >"$dir/source-notices.txt"
import re
import shlex
import sys
from collections import defaultdict
from pathlib import Path

work = Path(sys.argv[1]).resolve()
ff, lame = work / sys.argv[2], work / sys.argv[3]
abi, ndk = sys.argv[4], Path(sys.argv[5]).resolve()
staged_header = work / "prefix/include/lame/lame.h"
resources = {ff / "fftools/resources/graph.css", ff / "fftools/resources/graph.html"}
sources = set(resources)

def add_dependencies(dep, cwd):
    first_rule = dep.read_text().replace("\\\n", " ").splitlines()[0]
    _, prerequisites = first_rule.split(":", 1)
    for filename in shlex.split(prerequisites):
        source = (cwd / filename).resolve(strict=True)
        if source == staged_header:
            source = lame / "include/lame.h"
        if ndk in source.parents:  # Covered by the NDK's verbatim notices.
            continue
        if ff not in source.parents and lame not in source.parents:
            sys.exit(f"Unexpected dependency outside the pinned sources/NDK: {source}")
        sources.add(source)

# Enumerate built objects rather than assuming the same SIMD sources on all ABIs.
for exe in ("ffmpeg", "ffprobe"):
    assert (ff / "fftools" / f"{exe}.o").is_file()
for obj in ff.rglob("*.o"):
    # bin2c is a host helper. The two embedded data files deliberately have
    # no compiler depfiles; their original bytes are already in the inventory.
    if obj.parent != ff / "ffbuild" and obj.with_suffix("") not in resources:
        add_dependencies(obj.with_suffix(".d"), ff)
assert (lame / "libmp3lame/lame.lo").is_file()
for obj in (lame / "libmp3lame").rglob("*.lo"):
    add_dependencies(obj.parent / ".deps" / (obj.stem + ".Plo"), obj.parent)

block = re.compile(r"/\*.*?\*/|<!--.*?-->", re.S)
lines = re.compile(r"(?m)(?:^[ \t]*(?://|;|@)[^\n]*(?:\n|$))+")
notice = re.compile(r"copyright|©|licen[cs]e|redistribut|public domain|"
                    r"permission (?:is|to)|all rights reserved|no warranty|"
                    r"@author|written by|derived from|contributed by", re.I)
credits = defaultdict(set)
for source in sorted(sources):
    data = source.read_bytes()
    try:
        text = data.decode("utf-8")
    except UnicodeDecodeError:
        text = data.decode("latin-1")
    for pattern in (block, lines):
        for match in pattern.finditer(text):
            comment = match[0].strip()
            if notice.search(comment):
                credits[comment].add(source.relative_to(work).as_posix())

print(f"Source copyright, license and attribution notices ({abi})")
print("From the compilation units and their headers; identical notices grouped.")
for comment, paths in sorted(credits.items(), key=lambda item: (min(item[1]), item[0])):
    print("\n" + ", ".join(sorted(paths)) + "\n" + comment)
PY

mkdir -p "$notices/FFmpeg" "$notices/LAME" "$notices/NDK"
cp "$dir/$ffmpeg"/COPYING.* "$dir/$ffmpeg"/{CREDITS,LICENSE.md,doc/authors.texi} "$notices/FFmpeg/"
cp "$dir/$lame"/{COPYING,LICENSE,README,doc/html/contributors.html} "$notices/LAME/"
cp "$ndk"/{NOTICE,NOTICE.toolchain} "$notices/NDK/"
sed 's/\r$//' "$(dirname "$0")/ffmpeg-NOTICE.txt" >"$notices/NOTICE.txt"
install -m 644 "$dir/source-notices.txt" "$notices/source-notices-$abi.txt"
