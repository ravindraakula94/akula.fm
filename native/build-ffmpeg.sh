#!/usr/bin/env bash
# Run in x86_64 Linux/WSL, after setup-ndk.sh. Optional arguments select ABIs.
source "$(dirname "$0")/common.sh"
[[ -f "$ROOT/native/ffmpeg-notices.sh" ]] || {
    echo 'Incomplete: the matching FFmpeg notice-collection recipe is missing. No release artifacts will be staged.' >&2
    exit 1
}

ffmpeg=ffmpeg-9.1
lame=lame-3.100
verify_only=false
if [[ ${1:-} == --verify-only ]]; then verify_only=true; shift; fi
if (($# == 0)); then set -- "${ABIS[@]}"; fi
for abi in "$@"; do android_target "$abi"; done
[[ -f "$NDK/.akula-verified" ]] && grep -qx 'Pkg.Revision = 28.2.13676358' "$NDK/source.properties" ||
    { echo 'Run native/setup-ndk.sh for the pinned Linux NDK r28c first.' >&2; exit 1; }

verify_elf() {
    local abi=$1 elf=$2 class machine linker header segments dynamic notes offset vaddr align needed segment
    local -a loads libs
    case "$abi" in
        arm64-v8a)   class=ELF64; machine=AArch64 ;;
        armeabi-v7a) class=ELF32; machine=ARM ;;
        x86)         class=ELF32; machine='Intel 80386' ;;
        x86_64)      class=ELF64; machine='Advanced Micro Devices X86-64' ;;
    esac
    linker=/system/bin/linker
    if [[ $class == ELF64 ]]; then linker+=64; fi
    header=$("$TOOLS/llvm-readelf" -hW "$elf")
    segments=$("$TOOLS/llvm-readelf" -lW "$elf")
    dynamic=$("$TOOLS/llvm-readelf" -dW "$elf")
    notes=$("$TOOLS/llvm-readelf" -nW "$elf")
    grep -Eq "Class: +$class\$" <<<"$header"
    grep -Eq "Type: +DYN " <<<"$header"
    grep -Eq "Machine: +$machine\$" <<<"$header"
    grep -Fq "[Requesting program interpreter: $linker]" <<<"$segments"
    grep -Eq '\(FLAGS_1\).*PIE' <<<"$dynamic"
    grep -Fq 'NT_ANDROID_TYPE_IDENT' <<<"$notes"
    # NDK crtbrand emits Android API 29 (little endian), then the NDK release string.
    grep -Fq 'description data: 1d 00 00 00 72 32 38 63 00' <<<"$notes"
    if grep -Eq '\((TEXTREL|RPATH|RUNPATH)\)' <<<"$dynamic"; then
        echo "Unexpected relocation or library search path: $elf" >&2; return 1
    fi
    mapfile -t loads < <(awk '$1 == "LOAD" {print $2, $3, $NF}' <<<"$segments")
    ((${#loads[@]} > 0))
    for segment in "${loads[@]}"; do
        read -r offset vaddr align <<<"$segment"
        ((align >= 16384 && (vaddr - offset) % 16384 == 0))
    done
    mapfile -t libs < <(sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' <<<"$dynamic")
    ((${#libs[@]} > 0))
    for needed in "${libs[@]}"; do
        case "$needed" in libc.so|libm.so|libdl.so) ;; *)
            echo "Unexpected DT_NEEDED $needed: $elf" >&2; return 1 ;;
        esac
    done
    printf '%s %s: %s %s Android 29/r28c PIE, %s; all %d LOADs 16 KiB compatible; NEEDED: %s\n' \
        "$abi" "${elf##*/}" "$class" "$machine" "$linker" "${#loads[@]}" "${libs[*]}"
}

if "$verify_only"; then
    for abi in "$@"; do
        for exe in ffmpeg ffprobe; do verify_elf "$abi" "$OUT/jni/$abi/lib$exe.so"; done
    done
    exit
fi

fetch_inputs "$ROOT/native/ffmpeg.tsv"
export PATH="$TOOLS:$PATH"
# Allow the NDK to supply target headers/libraries; never ask host pkg-config.
unset CFLAGS CXXFLAGS CPPFLAGS LDFLAGS CPATH C_INCLUDE_PATH CPLUS_INCLUDE_PATH LIBRARY_PATH
export CONFIG_SITE=/dev/null
notices="$OUT/assets/licenses/native/ffmpeg"

build_abi() (
    local abi=$1 arch dir cc exe option group component
    local lame_cflags='-Os -fPIC -ffunction-sections -fdata-sections'
    local -a arch_options=() names media=(
        --enable-protocol=file,pipe
        --enable-demuxer=aac,ac3,aiff,asf,eac3,flac,matroska,mov,mp3,mpegts,ogg,wav
        --enable-muxer=adts,flac,ipod,matroska,matroska_audio,mov,mp3,mp4,null,oga,ogg,opus,wav,webm
        --enable-decoder=aac,aac_latm,ac3,adpcm_ima_wav,adpcm_ms,alac,eac3,flac,mp1float,mp2float,mp3float,opus,vorbis,wmav1,wmav2
        --enable-decoder=pcm_alaw,pcm_mulaw,pcm_u8,pcm_s8,pcm_s16be,pcm_s16le,pcm_s24be,pcm_s24le,pcm_s32be,pcm_s32le,pcm_f32be,pcm_f32le,pcm_f64be,pcm_f64le
        --enable-encoder=aac,alac,flac,libmp3lame,pcm_s16le
        --enable-parser=aac,aac_latm,ac3,av1,flac,h264,hevc,mpegaudio,opus,vorbis,vp8,vp9
        --enable-bsf=aac_adtstoasc
        --enable-filter=aresample
    )
    android_target "$abi"
    case "$abi" in
        arm64-v8a) arch=aarch64 ;;
        armeabi-v7a) arch=arm ;;
        # FFmpeg's i686 inline SSE2 LPC code uses absolute references to pd_1,
        # which cannot be relocated in an Android PIE. Use its C fallback.
        x86) arch=i686; arch_options=(--disable-inline-asm) ;;
        x86_64) arch=x86_64 ;;
    esac
    dir="$WORK/ffmpeg/$abi"
    # No objects, generated headers, or probe results carry over from earlier builds.
    mkdir -p "$dir"
    cd "$dir"
    rm -rf -- "$ffmpeg" "$lame" prefix compiler-scratch
    rm -f -- lame.log configure.log make.log
    mkdir -p prefix/include/lame prefix/lib compiler-scratch
    export TMPDIR="$PWD/compiler-scratch"
    tar xf "$SOURCES/$ffmpeg.tar.xz"
    tar xf "$SOURCES/$lame.tar.gz"
    printf 'Building LAME and FFmpeg for %s (logs: %s)\n' "$abi" "$dir"
    (
        cd "$lame"
        CFLAGS="$lame_cflags" \
            ./configure --build="$(./config.guess)" --host="$TRIPLE" \
            --disable-shared --enable-static --with-pic --disable-decoder \
            --disable-frontend --disable-analyzer-hooks --disable-nasm --disable-gtktest
        # LAME's configure adds -mtune=native for i686 even when cross-compiling.
        make -j"$JOBS" -C libmp3lame CFLAGS="$lame_cflags"
        cp include/lame.h ../prefix/include/lame/
        cp libmp3lame/.libs/libmp3lame.a ../prefix/lib/
    ) >lame.log 2>&1

    cd "$ffmpeg"
    cc=${CC##*/}
    # Use relative paths and NDK tool basenames: FFmpeg embeds its configure line.
    ./configure --target-os=android --arch="$arch" "${arch_options[@]}" --enable-cross-compile \
        --cc="$cc" --cxx="${CXX##*/}" --ld="$cc" --ar="${AR##*/}" --nm="${NM##*/}" \
        --ranlib="${RANLIB##*/}" --strip="${STRIP##*/}" --pkg-config=false \
        --disable-autodetect --disable-network --disable-doc --disable-debug \
        --disable-avdevice --disable-swscale --disable-x86asm --disable-ffplay \
        --enable-small --enable-pic --enable-static --disable-shared --enable-gpl --enable-version3 \
        --extra-cflags='-I../prefix/include -ffunction-sections -fdata-sections' \
        --extra-ldflags='-L../prefix/lib -Wl,--gc-sections,-z,max-page-size=16384,-z,common-page-size=16384' \
        --extra-ldexeflags=-pie \
        --disable-everything --enable-ffmpeg --enable-ffprobe --enable-libmp3lame \
        "${media[@]}" >../configure.log 2>&1
    grep -qx '#define FFMPEG_LICENSE "GPL version 3 or later"' config.h
    grep -qx '#define CONFIG_NETWORK 0' config.h
    for option in "${media[@]}"; do
        group=${option%%=*}; group=${group#--enable-}
        IFS=, read -ra names <<<"${option#*=}"
        for component in "${names[@]}"; do
            grep -Fxq "#define CONFIG_${component^^}_${group^^} 1" config_components.h ||
                { echo "$component $group not configured for $abi" >&2; exit 1; }
        done
    done
    make -j"$JOBS" V=1 "LD=$cc -Wl,-Map,\$@.map" ffmpeg ffprobe >../make.log 2>&1
    [[ -s ffmpeg_g.map && -s ffprobe_g.map ]]
    for exe in ffmpeg ffprobe; do verify_elf "$abi" "$exe"; done

    bash "$ROOT/native/ffmpeg-notices.sh" "$dir" "$ffmpeg" "$lame" "$notices" "$abi" "$NDK"
    mkdir -p "$OUT/jni/$abi"
    for exe in ffmpeg ffprobe; do
        install -m 755 "$exe" "$OUT/jni/$abi/lib$exe.so.new"
    done
    for exe in ffmpeg ffprobe; do
        mv -f -- "$OUT/jni/$abi/lib$exe.so.new" "$OUT/jni/$abi/lib$exe.so"
    done
    (cd "$OUT/jni/$abi" && sha256sum libffmpeg.so libffprobe.so)
)

for abi in "$@"; do build_abi "$abi"; done
