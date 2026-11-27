#!/usr/bin/env bash
# Sourced by build-python.sh. All target headers and static archives are staged
# under a private DESTDIR; never search the workstation's pkg-config database.
python_target_env() {
    android_target "$1"
    case "$1" in
        arm64-v8a)   ssl_target=android-arm64;      gnu_host=$TRIPLE ;;
        armeabi-v7a) ssl_target=android-arm;        gnu_host=arm-linux-androideabi ;;
        x86)         ssl_target=android-x86;        gnu_host=$TRIPLE ;;
        x86_64)      ssl_target=android-x86_64;     gnu_host=$TRIPLE ;;
    esac
    build="$base/$1"
    stage="$build/deps/stage"
    prefix="$stage/usr"
    export PATH="$TOOLS:$PATH" ANDROID_NDK_ROOT="$NDK"
    # Keep build directory names out of generated compiler-identification strings.
    CC=${CC##*/} CXX=${CXX##*/} AR=llvm-ar RANLIB=llvm-ranlib STRIP=llvm-strip NM=llvm-nm
    export OBJDUMP=llvm-objdump READELF=llvm-readelf LD=ld.lld
    export CFLAGS="-O2 -g0 -fPIC -D__BIONIC_NO_PAGE_SIZE_MACRO" CXXFLAGS
    CXXFLAGS="$CFLAGS"
    export LDFLAGS="-Wl,--build-id=sha1 -Wl,--no-rosegment -Wl,-z,max-page-size=16384 -Wl,-z,relro,-z,now"
    export PKG_CONFIG_PATH= PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" PKG_CONFIG_SYSROOT_DIR="$stage"
    unset CPPFLAGS LIBS
}

python_build_deps() (
    python_target_env "$1"
    local dep="$build/deps" d f
    mkdir -p "$dep"/{openssl,zlib,bzip2,xz,libffi,sqlite} "$prefix"/{include,lib}
    cd "$dep/openssl"
    echo "Building OpenSSL for $1"
    perl "$(realpath --relative-to=. "$src/openssl-3.5.9/Configure")" "$ssl_target" \
        -D__ANDROID_API__=29 --prefix=/usr --openssldir=/etc/ssl --libdir=lib \
        no-shared no-module no-dso no-engine no-legacy no-tests no-apps no-docs no-filenames
    make -j"$JOBS" build_libs
    make install_dev DESTDIR="$stage"

    CFLAGS+=" -ffile-prefix-map=$base=/usr/src/python-build"
    cd "$dep/zlib"
    CHOST="$gnu_host" "$(realpath --relative-to=. "$src/zlib-1.4/configure")" --static --prefix=/usr
    make -j"$JOBS" libz.a
    make install-libs DESTDIR="$stage"

    cd "$dep/bzip2"
    d=$(realpath --relative-to=. "$src/bzip2-1.0.8")
    for f in blocksort huffman crctable randtable compress decompress bzlib; do
        "$CC" $CFLAGS -c "$d/$f.c" -o "$f.o"
    done
    "$AR" rcs "$prefix/lib/libbz2.a" ./*.o
    install -m644 "$d/bzlib.h" "$prefix/include/"

    cd "$dep/xz"
    "$(realpath --relative-to=. "$src/xz-5.8.4/configure")" \
        --build="$build_triple" --host="$gnu_host" --prefix=/usr --enable-static --disable-shared \
        --disable-xz --disable-xzdec --disable-lzmadec --disable-lzmainfo --disable-scripts --disable-nls
    make -C src/liblzma -j"$JOBS"
    make -C src/liblzma install DESTDIR="$stage"

    cd "$dep/libffi"
    "$(realpath --relative-to=. "$src/libffi-3.8.2/configure")" \
        --build="$build_triple" --host="$gnu_host" --prefix=/usr --enable-static --disable-shared \
        --with-pic --disable-docs --disable-multi-os-directory
    make -j"$JOBS"
    make install DESTDIR="$stage"

    cd "$dep/sqlite"
    d=$(realpath --relative-to=. "$src/sqlite-amalgamation-3540100")
    "$CC" $CFLAGS -DSQLITE_THREADSAFE=1 -DSQLITE_OMIT_LOAD_EXTENSION \
        -c "$d/sqlite3.c" -o sqlite3.o
    "$AR" rcs "$prefix/lib/libsqlite3.a" sqlite3.o
    install -m644 "$d/sqlite3.h" "$prefix/include/"
    for f in ssl crypto z bz2 lzma ffi sqlite3; do test -s "$prefix/lib/lib$f.a"; done
)
