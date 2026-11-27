# Building the Android downloader

The Android downloader uses executables built here, not the binaries in a
Seal/youtubedl-android release. Its required layout is CPython, FFmpeg and ffprobe for
`arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`, plus two architecture-neutral
Python archives. Android supplies the trust anchors for HTTPS. There is no
native runtime download at installation or first launch. Packaging rejects
missing files, unreviewed build inputs, and unexpected native payloads.

## Build

Use x86-64 Linux (WSL2 works), a C build toolchain, GNU Make, Bash, Perl,
Python 3.11+, curl, unzip, tar and the standard compression utilities.
Keep the build cache on a Linux filesystem, not a Windows mount. The scripts
run as an ordinary user. From the repository root or an extracted
`native-sources.zip`:

```sh
bash native/build.sh
```

On first use, this fetches and checks the Android NDK r28c for Linux and the
pinned inputs listed in the TSVs here. In the source distribution the upstream
source archives are already present in `sources/`. The NDK is an unmodified
build tool; the lock records its download and digest, not a second bundled
copy of the compiler. To build offline, populate the cache once (including
the NDK). A bad or missing input cannot become a successful release.

The cache defaults to `~/.cache/akula-fm-native`; `AKULA_NATIVE_CACHE` can
select a different one. `AKULA_JOBS` limits parallel compilation. The output
for Gradle is `build/source-runtime/{jni,assets}`. No generated ELF files or
upstream source tarballs need to be committed to Git.

The Python recipe builds a matching host CPython and project-local Perl,
then cross-compiles CPython 3.13.18 with OpenSSL 3.5.9 and the other native
modules linked into each executable. The standard-library ZIP is shared by
all architectures; the executable carries its own frozen target configuration.
`ctypes` looks up the Python C API in the executable instead of trying to
open an Android shared library. Both the compiled SQLite amalgamation and
its preferred sources/generator are included and matched by source ID.

## Corresponding source and verification

`build/distributions/native-sources.zip` contains the actual pinned source
archives, build scripts and patches, native notices, toolchain pin, and the
reviewed output hashes. The Android application/build scripts and JVM
dependency sources are separate release assets. Native executables, private
keys and user-specific paths are not inputs to the source ZIP.

The checked-in `runtime-lock.json` binds recipes and upstream source digests
to the exact packaged outputs. An ordinary build **checks** that lock; it
doesn't silently replace it. To verify the native archive and an APK, from the
matching **trusted application checkout**:

```sh
python3 -B native/bundle.py verify \
  --bundle build/distributions/native-sources.zip \
  --apk app/build/outputs/apk/release/app-release-unsigned.apk
```

For an intentional input change, build all components, generate a **candidate**
lock outside this directory with `bundle.py candidate --sources <cache>/sources
--output <candidate.json>`, inspect the differences, and test the resulting
Android package. Only adopt a candidate from a known build; do not regenerate
the lock just to silence an unexpected mismatch. Recreate the source ZIP with
`bundle.py bundle --sources <cache>/sources --output <native-sources.zip>`.
Changing architectures, compiler, source versions, build options, or
third-party components requires reviewing the corresponding notices again.
