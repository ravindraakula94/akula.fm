# Downloader 0.18.1: public distribution blocked

This audit describes the retired Maven-prebuilt integration only. The
[current downloader](../../native/README.md) is built directly from source.
Do not treat these old inputs or notices as corresponding source for it.

Scope: `io.github.junkfood02.youtubedl-android:{library,ffmpeg}:0.18.1`, **all four**
ABIs, including files inside the `.zip.so` archives and the embedded `res/raw/ytdlp`.
`common:0.18.1` has wrapper code but no native payload. This is not a review of
aria2c, separate JVM dependencies, the app, or files installed by a future runtime update.

## Commands

```powershell
# Private evidence only. Requires Python 3.11+ (standard library) and PowerShell.
& .\scripts\Get-DownloaderSources.ps1 -EvidenceOnly

# Re-verify already cached inputs; output must be a NEW directory.
& .\scripts\Get-DownloaderSources.ps1 -EvidenceOnly -Offline `
  -CacheDirectory .\build\downloader-cache-0.18.1 `
  -OutputDirectory .\build\downloader-second-review
```

No complete public bundle exists for these prebuilt payloads. The evidence
command is for an investigator, not a release preflight, and never produces
a ZIP. The [release preflight](../../scripts/Test-ReleaseSources.ps1) verifies
both the **actual APK** and the new source-built runtime's bundle. Passing it
a prebuilt 0.18.1 APK must fail, even alongside a valid newer source ZIP.

Default cache: `build\downloader-cache-0.18.1`. Default output:
`build\downloader-0.18.1-INCOMPLETE`. Both can be changed independently. Files in
`inputs.tsv` use the `file` column as the cache basename (e.g. copy the exact
Gradle-cached `library-0.18.1.aar` to `library.aar`, not a stripped APK).
`.deb` witnesses are under `deb\`, named `package_version_arch.deb`, with `:`
in the Debian epoch replaced by `_` locally. The pool URL retains the epoch.
Every input is SHA-256 checked, including cache hits. A changed download, bad
cache, missing offline input, unexpected file, or conflicting evidence is an
error; a failed collection does not leave a finished directory. Rolling Termux
versions can disappear: retain the pinned bytes, not just URLs. The public PyPI
mirror at Tsinghua is a transport fallback; the PyPI digest is unchanged.

The private directory contains:

* `inventory.tsv` — 5,622 rows: 16 standalone native executables, 4,484 nested
  runtime files/symlinks and 1,122 zipapp members. Each row has ABI, full path,
  size, type, SHA-256 and symlink target where applicable. Empty match columns
  mean **no proof**. The 25 outer payloads (including eight ZIPs and the
  zipapp) are separately locked in `payloads.tsv`.
* `wrapper`, `sources`, `build-input`, `data`, `candidate-bases`,
  `candidate-recipes` and `metadata` — exact locked files from `inputs.tsv`.
  The Termux tree contains the historical package recipes, patches, bundled
  source files and build driver. **Its date and matching upstream tarball
  checksums do not prove these recipes built all the shipped bytes.**
* `build-evidence` — per-ABI FFmpeg configuration and CPython's shipped
  `_sysconfigdata` (read as data, never executed). `deb-control` — original
  `control` records. `notices` — original primary texts, the EJS dependency
  banner and copyright/notice files recovered from matched binary packages.
  For shared license links, `deb-notice-links.tsv` records the `.deb` member,
  exact target, and text used from the pinned Termux `termux-licenses` tree;
  no filesystem symlink is followed. This is a partial notice set.
  `SHA256SUMS` covers each other output file.

## Established facts

1. Maven `.module` digests agree with the downloaded AARs and wrapper source
   JARs. `library.aar` SHA-256 `579b5fb480892b1abc2b218c2089699d52759cc8d7ba256bf876453f0365faef`;
   `ffmpeg.aar` `0a87ffa6cf912b0fe76c1a99b9107f543ee2f247935fae2c71f0822eb7bc5f49`.
   Each `jni/<abi>/...` is byte-identical (Git blob ID) to `<module>/src/main/jniLibs/<abi>/...`
   at [wrapper d725d5c](https://github.com/yausername/youtubedl-android/tree/d725d5c9a18c3a99a13ee0308bf78275dc310760).
   The same check covers `library/src/main/res/raw/ytdlp`. A wrapper tag/JAR is
   not the source of the embedded native code.
2. `res/raw/ytdlp` **is** the [official Unix release](https://github.com/yt-dlp/yt-dlp/releases/tag/2025.11.12),
   SHA-256 `89a0d9058ea9018e380b7771898ff46e393a1986dcd13fef331693c87ce1fca4`.
   Both the zipapp and official source `.tar.gz` match the publisher's
   `SHA2-256SUMS`; the tarball contains the exact zipapp and byte-matching sources
   for all 1,116 non-EJS entries. Release tag `5977782142ca7e41240f07202cc9b8dcc087b401`
   is distinct from the generated `RELEASE_GIT_HEAD=335653be82d5ef999cfc2879d005397402eebec1`.
   Use the included `Makefile` **`yt-dlp-extra`** target. Its pinned EJS wheel
   matches the other six entries byte-for-byte. The EJS sdist and
   [source tree](https://github.com/yt-dlp/ejs/tree/4b4ac2b896d32e7f74e9135e1c35cbf6f0739a4c)
   include TypeScript, `hatch_build.py`, `rollup.config.js`, and `deno.lock`.
   `astring@1.9.0` (MIT) and `meriyah@6.1.4` (ISC) are verified in the JS
   banner/lock; their standalone preferred-source archives are **not** collected.
   The wrapper README credits `xibr/ytdlp-lazy`; that credit is **not** the
   provenance of the actual official release bytes. No signature verification
   or bit-for-bit native rebuild is claimed.
3. Python bundles include CPython **3.12.11**, Bellard QuickJS **2025-04-26**
   (also `usr/lib/quickjs/libquickjs.a`), PyCryptodomex **3.23.0**, Mutagen
   **1.47.0**, TLS data and native libraries. All 57 shipped Mutagen `.py`
   and all 109 shipped Cryptodome `.py` per ABI match their respective sdists.
   The 40 ARM / 42 x86-family Cryptodome ELF extensions are **not** established
   by that comparison. The dated curl CA file matches all four `cert.pem`
   entries. Identical CPython stdlib sources are labeled individually; generated,
   patched or unknown files are not silently attributed to the pristine tarball.
4. FFmpeg and ffprobe are accompanied by 178 files/symlinks per ABI, not just
   eight libav* files. Actual config has `--enable-gpl --enable-version3`,
   `/data/data/com.termux/files/usr` and an `android-r28c-api-24-v1` toolchain.
   The audit includes codecs, GLib typelibs, the OpenCL static archive, v4l
   plugins/helpers, Android wrapper stubs, and the separate C++ runtime in the
   Python archives. `components.tsv` maps **every** inventoried path family
   to its component/candidate recipe. Read `identicalDebMember` separately:
   only matching member path, type and bytes (or exact link target) count.
5. `debs.tsv` pins exact SHA-256 for **20 packages × four architectures**
   from [Termux's published repository](https://packages.termux.dev/apt/termux-main/).
   Each `.deb`'s `Package`, `Version`, `Architecture`, and at least one actual
   ELF/archive member are checked; identical symlinks alone do not qualify.
   This identifies 160 payload rows, including 116 of the 1,028 ELF rows;
   the remaining 912 ELF rows have no byte-matched `.deb` witness here.
   This proves identical files, **not** that the packager downloaded this
   particular `.deb`, or that its current recipe is the source. Example:
   `libsamplerate_0.2.2-4` contains the identical library, but the historical
   snapshot recipe has revision **3**. Do not infer package revisions from a
   SONAME or from matching a subset of files.

## Release blockers and how to close them

* **Original assembly and package lock.** Binary update history:
  [#331](https://github.com/yausername/youtubedl-android/pull/331) (references
  [#323](https://github.com/yausername/youtubedl-android/issues/323)):
  `ed17169174832cbdd3839f7f5d5b35c9cc72e85f` (Python),
  `f2280ae7d8bc8d59590c8727a89f047983867c10` (FFmpeg);
  [#338](https://github.com/yausername/youtubedl-android/pull/338) / #337:
  `4e2bb8b4dbe15d13f57cf37c72e155b9f359d3fb` (QuickJS + Python ZIP changes),
  `0611bd9bdb55093ebbeeedc03bc7325e3fb1f94f` (yt-dlp). The PR association is
  known; a verified xibr native build-repository commit, CI run and complete
  `.deb` lock have **not** been obtained. Ask the packager for those artifacts,
  four-ABI manifests and the actual extract/remove/rename/strip/patch/zip
  scripts. Compare outputs and each changed file with `payloads.tsv` and
  `inventory.tsv` including the symlinks; do not substitute a generic
  FFmpegKit build or the wrapper's old Python 3.7 example.
* **Historical `.debs` and patched sources.** The
  [2025-09-27 Termux tree](https://github.com/termux/termux-packages/tree/8ddd9a7fc8e06330545487d81bb7591cb40f1aa6)
  was selected by archive date, **not an attestation**. It specifies
  `ffmpeg 7.1.1-6`, `python 3.12.11-1`, `quickjs 1:20250426-1`,
  `python-pycryptodomex 3.23.0-1`, `ca-certificates 1:2025.09.09`.
  The first three exact aarch64 pool paths returned 404 during review. The
  installed Crypto binaries could instead be a device/pip build. Recover
  the original `.deb` control/data archives (or equivalent CI build evidence)
  for `aarch64`, `arm`, `i686`, `x86_64`. Resolve every blank native
  `identicalDebMember` **and** establish the generating source/recipe even for
  matches. `packages/<candidateRecipe>/` contains the candidate `build.sh`,
  local `.patch` files, helper C sources and extra download declarations;
  record immutable source hashes, local changes and exact build/installation
  procedure. A source archive that merely hashes to a plausible recipe's pin
  is not by itself corresponding source.
* **Secondary material.** Recover the LLVM/libc++ source revision, Android
  NDK notices and actual toolchain for the shipped `libc++_shared.so`. The
  historical `packages/libc++/build.sh` copies a prebuilt file from NDK
  r28c; the NDK Linux ZIP SHA-256 there is
  `59c2f6dc96743b5daf5d1626684640b20a6bd2b1d85b13156b90333741bad5cc`,
  **not** a libc++ source hash. `libandroid.so`, `libmediandk.so` and
  `libOpenSLES.so` are separate shipped files with a `libandroid-stub`
  candidate recipe. Audit vendored/static code and secondary downloads
  (e.g. rav1e Cargo inputs, ncurses additional sources, Readline patches);
  the collector does **not** claim an offline rebuild of them. Fetch/verify
  the two JS dependency preferred-source archives against the EJS lock as
  well. Include all applicable copyright, license, exception and attribution
  texts from the actual sources/packages, not just a GPL text or POM list.
* **Decision.** Preserve the verified inputs, review the correspondence and
  notice matrix, and test a rebuild/repack (or replace the payloads with a
  fully traceable build). Only then implement a verifier for a specific
  reviewed distributable bundle. Until then even this evidence directory,
  zipped or renamed, must not accompany a public binary as corresponding source.

## Verification

`python -B .\third-party\downloader\test_collector.py -v` exercises corrupt
and missing offline inputs, path/type/byte-sensitive `.deb` matching, notice
links, and the distinction between Python source and compiled extensions.
The `-EvidenceOnly -Offline` command above checks the actual locked artifacts,
not fixtures. A successful run is evidence verification, not release approval.
