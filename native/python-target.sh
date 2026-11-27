#!/usr/bin/env bash
# Sourced after host preparation. Keep per-ABI build caches and verbose logs off
# the APK tree. Only publish stripped, verified executables.
source "$ROOT/native/python-deps.sh"

python_compile() (
    python_target_env "$1"
    local dir="$build/cpython" cfg mod lib opts="../deps/stage/usr"
    rm -rf -- "$dir"
    mkdir -p "$dir"
    cd "$dir"
    export CPPFLAGS="-I$opts/include" LDFLAGS="$LDFLAGS -L$opts/lib -Wl,--no-undefined"
    export CFLAGS="$CFLAGS -ffile-prefix-map=$base=/usr/src/python-build"
    export MODULE_BUILDTYPE=static
    export ZLIB_CFLAGS="$CPPFLAGS" ZLIB_LIBS="$opts/lib/libz.a"
    export BZIP2_CFLAGS="$CPPFLAGS" BZIP2_LIBS="$opts/lib/libbz2.a"
    export LIBLZMA_CFLAGS="$CPPFLAGS" LIBLZMA_LIBS="$opts/lib/liblzma.a"
    export LIBFFI_CFLAGS="$CPPFLAGS" LIBFFI_LIBS="$opts/lib/libffi.a"
    export LIBSQLITE3_CFLAGS="$CPPFLAGS" LIBSQLITE3_LIBS="$opts/lib/libsqlite3.a"
    "$(realpath --relative-to=. "$cpy/configure")" --build="$build_triple" --host="$gnu_host" \
        --with-build-python="$host/python" --prefix=/usr --disable-shared --disable-test-modules \
        --without-ensurepip --without-system-libmpdec --without-system-expat \
        --with-openssl="$opts" --with-openssl-rpath=no
    make -j"$JOBS" pybuilddir.txt
    local -a configs=( "$(cat pybuilddir.txt)"/_sysconfigdata__android_*.py )
    ((${#configs[@]} == 1))
    cfg=${configs[0]}
    test -s "$cfg"
    mod=$(basename "$cfg" .py)
    "$host/python" "$ROOT/native/python-assets.py" config "$cfg" sysconfig-target.py "$base" "$NDK"
    "$host/Programs/_freeze_module" android_sysconfig sysconfig-target.py python-config.h
    printf '\n#define CONFIG_NAME "%s"\n#define CONFIG_CODE _Py_M__android_sysconfig\n' "$mod" >> python-config.h
    cp "$ROOT/native/python-main.c" .
    make -f Makefile -f "$ROOT/native/python-main.mk" -j"$JOBS" android-python
    # All seven private archives must have actually contributed bytes to the executable.
    for lib in ssl crypto z bz2 lzma ffi sqlite3; do
        grep -Fq "lib$lib.a(" android-python.map || { echo "Missing link input lib$lib.a" >&2; exit 1; }
    done
    "$STRIP" --strip-all -o libpython.so android-python
    "$host/python" "$ROOT/native/python-verify.py" "$1" libpython.so "$TOOLS"
)

python_outputs() {
    local abi lib manifest key
    local -a chosen=("$@") archives=(libssl.a libcrypto.a libz.a libbz2.a liblzma.a libffi.a libsqlite3.a)
    if ((${#chosen[@]} == 0)); then
        chosen=(x86_64)
        for abi in "${ABIS[@]}"; do [[ $abi == x86_64 ]] || chosen+=("$abi"); done
    fi
    for abi in "${chosen[@]}"; do (android_target "$abi"); done
    build_triple=$("$cpy/config.guess")
    key=$(sha256sum "$ROOT/native/python-deps.sh" "$ROOT/native/common.sh" "$ROOT/native/python.tsv" |
        cut -d ' ' -f 1 | sha256sum | cut -d ' ' -f 1)
    mkdir -p "$OUT/assets/runtime" "$OUT/assets/licenses/native/python"
    "$host/python" "$ROOT/native/python-assets.py" stdlib "$cpy" "$base/python.zip"
    "$host/python" "$ROOT/native/python-assets.py" notices "$src" "$base/notices" "$NDK"
    install -m644 "$base/notices/"*.txt "$OUT/assets/licenses/native/python/"
    install -m644 "$base/python.zip" "$OUT/assets/runtime/.python.zip.new"
    mv -f "$OUT/assets/runtime/.python.zip.new" "$OUT/assets/runtime/python.zip"
    for abi in "${chosen[@]}"; do
        local dir="$base/$abi/deps"
        manifest="$dir/libs-$key.sha256"
        if [[ ! -f "$manifest" ]]; then
            echo "Building $abi libraries (log: $base/deps-$abi.log)"
            rm -rf -- "$dir"
            python_build_deps "$abi" > "$base/deps-$abi.log" 2>&1
            # Only record fully-built, nonempty archives after all configure/make
            # steps have succeeded. Verify every digest again before linking.
            (cd "$dir/stage/usr/lib"; sha256sum "${archives[@]}") > "$manifest.new"
            mv "$manifest.new" "$manifest"
        fi
        (cd "$dir/stage/usr/lib"; sha256sum --check "$manifest")
        echo "Building $abi CPython (log: $base/target-$abi.log)"
        python_compile "$abi" > "$base/target-$abi.log" 2>&1
        tail -1 "$base/target-$abi.log"
        mkdir -p "$OUT/jni/$abi"
        install -m755 "$base/$abi/cpython/libpython.so" "$OUT/jni/$abi/.libpython.so.new"
        mv -f "$OUT/jni/$abi/.libpython.so.new" "$OUT/jni/$abi/libpython.so"
        echo "Ready: $OUT/jni/$abi/libpython.so with $OUT/assets/runtime/python.zip"
    done
}
