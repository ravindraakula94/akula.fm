#!/usr/bin/env bash
# Prepare matching build Python and a private Perl (minimal Linux installations
# can omit core modules such as FindBin/IPC::Cmd required by OpenSSL).
source "$(dirname "${BASH_SOURCE[0]}")/common.sh"
grep -qxF 'Pkg.Revision = 28.2.13676358' "$NDK/source.properties"
test -f "$NDK/.akula-verified"
fetch_inputs "$ROOT/native/python.tsv"
base="$WORK/python"
src="$base/src"
host="$base/host-3.13.18"
cpy="$src/Python-3.13.18"
perlhost="$base/perl-5.42.3-host"
mkdir -p "$base/tmp" "$src"
export TMPDIR="$base/tmp" PYTHONHASHSEED=0 PYTHONDONTWRITEBYTECODE=1
unset CC CXX AR LD AS NM RANLIB OBJDUMP READELF STRIP CPPFLAGS CFLAGS CXXFLAGS LDFLAGS LIBS
unset PYTHONHOME PYTHONPATH CPATH C_INCLUDE_PATH CPLUS_INCLUDE_PATH LIBRARY_PATH LD_LIBRARY_PATH
unset PERL5LIB PERL5OPT PERL_LOCAL_LIB_ROOT PERL_MB_OPT PERL_MM_OPT MAKEFLAGS
export CONFIG_SITE=/dev/null
lock=$(sha256sum "$ROOT/native/python.tsv" | cut -d ' ' -f 1)
if [[ ! -f "$src/$lock.ready" ]]; then
    rm -rf -- "$src"
    mkdir -p "$src"
    while IFS=$'\t' read -r hash file url || [[ -n "$hash" ]]; do
        [[ -z "$hash" || "$hash" == \#* ]] && continue
        case "$file" in
            *.zip) unzip -q "$SOURCES/$file" -d "$src" ;;
            *) tar -xf "$SOURCES/$file" -C "$src" ;;
        esac
    done < "$ROOT/native/python.tsv"
    touch "$src/$lock.ready"
fi
if [[ ! -f "$perlhost/$lock.ready" ]]; then
    echo "Building private host Perl (log: $base/perl.log)"
    rm -rf -- "$base/perl-build" "$perlhost"
    cp -a "$src/perl-5.42.3" "$base/perl-build"
    (
        cd "$base/perl-build"
        sh Configure -des -Dprefix="$perlhost" -Dman1dir=none -Dman3dir=none
        make -j"$JOBS"
        make install
    ) > "$base/perl.log" 2>&1
    "$perlhost/bin/perl" -MFindBin -MIPC::Cmd -MDigest::SHA -e 'die unless $] == 5.042003'
    touch "$perlhost/$lock.ready"
fi
export PATH="$perlhost/bin:$PATH"
if [[ ! -f "$host/$lock.ready" ]]; then
    echo "Building matching host CPython (log: $base/host.log)"
    rm -rf -- "$host"
    mkdir -p "$host"
    (
        cd "$host"
        "$cpy/configure" --without-ensurepip --disable-test-modules
        make -j"$JOBS" all
    ) > "$base/host.log" 2>&1
    "$host/python" -c 'import sys; assert sys.version_info[:3] == (3, 13, 18)'
    touch "$host/$lock.ready"
fi
build_triple=$("$cpy/config.guess")
