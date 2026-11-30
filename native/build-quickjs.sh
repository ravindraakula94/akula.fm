#!/usr/bin/env bash
source "$(dirname "$0")/common.sh"
test -f "$NDK/.akula-verified"
grep -qxF 'Pkg.Revision = 28.2.13676358' "$NDK/source.properties"
fetch_inputs "$ROOT/native/quickjs.tsv"

release=quickjs-2026-06-04
base="$WORK/quickjs"
mkdir -p "$base/compiler-scratch"
export TMPDIR="$base/compiler-scratch"
unset CC CXX CFLAGS CXXFLAGS CPPFLAGS LDFLAGS LIBS MAKEFLAGS CPATH C_INCLUDE_PATH LIBRARY_PATH
cd "$base"
rm -rf -- "$release"
tar xf "$SOURCES/$release.tar.xz"
cd "$release"
grep -qxF '2026-06-04' VERSION

# Recreate and compare the upstream table; do not ship the UCD or any host tool.
mkdir data
unzip -qj "$SOURCES/UCD-17.0.0.zip" UnicodeData.txt SpecialCasing.txt CaseFolding.txt \
    CompositionExclusions.txt DerivedCoreProperties.txt DerivedNormalizationProps.txt \
    PropList.txt Scripts.txt ScriptExtensions.txt emoji/emoji-data.txt -d data
for file in emoji-sequences emoji-zwj-sequences; do cp "$SOURCES/$file-17.0.0.txt" "data/$file.txt"; done
cc -O2 -fwrapv -D_GNU_SOURCE unicode_gen.c cutils.c -lm -o unicode_gen
./unicode_gen data reviewed-table.h > "$base/unicode.log"
cmp reviewed-table.h libunicode-table.h

# Generate the little-endian REPL bytecode from repl.js with this release's
# host qjsc. Use upstream qjs unchanged, including its real version/help CLI.
make -s -j"$JOBS" qjs > "$base/host.log"
cp qjs "$base/host-qjs"
for abi in "${ABIS[@]}"; do
    android_target "$abi"
    make -s -j"$JOBS" qjs CC="$CC" CONFIG_CLANG=y OBJDIR=".obj-$abi" \
        QJSC="$PWD/qjsc" LIBS='-lm -ldl' LDEXPORT= \
        CFLAGS_OPT='$(CFLAGS) -Os -g0 -fPIE -ffunction-sections -fdata-sections' \
        LDFLAGS='-pie -Wl,--gc-sections,--build-id=sha1,-z,max-page-size=16384,-z,common-page-size=16384' \
        > "$base/$abi.log"
    "$STRIP" --strip-all -o "$base/$abi-qjs" qjs
    dynamic=$("$TOOLS/llvm-readelf" -dW "$base/$abi-qjs")
    grep -Eq '\(FLAGS_1\).*PIE' <<<"$dynamic"
    if grep -Eq '\((TEXTREL|RPATH|RUNPATH)\)' <<<"$dynamic"; then exit 1; fi
    mapfile -t needed < <(sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' <<<"$dynamic")
    ((${#needed[@]} > 0))
    for lib in "${needed[@]}"; do
        case "$lib" in libc.so|libm.so|libdl.so) ;; *) echo "Unexpected DT_NEEDED: $lib" >&2; exit 1 ;; esac
    done
    printf '%s qjs: %s\n' "$abi" "${needed[*]}"
done

notices="$OUT/assets/licenses/native/quickjs"
mkdir -p "$notices"
cp LICENSE "$notices/LICENSE"
unzip -p "$SOURCES/UCD-17.0.0.zip" ReadMe.txt > "$notices/Unicode-17.txt"
{
    for file in cutils.{c,h} dtoa.{c,h} libregexp{.c,.h,-opcode.h} libunicode.{c,h} list.h \
                qjs.c quickjs.{c,h} quickjs-{atom.h,libc.c,libc.h,opcode.h} repl.js; do
        printf '%s\n' "$file"
        sed -n '1,/\*\//p' "$file"
    done
} > "$notices/source-notices.txt"
for abi in "${ABIS[@]}"; do
    mkdir -p "$OUT/jni/$abi"
    install -m 755 "$base/$abi-qjs" "$OUT/jni/$abi/libquickjs.so.new"
    mv "$OUT/jni/$abi/libquickjs.so.new" "$OUT/jni/$abi/libquickjs.so"
done
