# akula.fm

**Release status:** v0.2.0 uses source-built Android Python and FFmpeg, with
matching sources and notices. Building `assembleRelease` produces an unsigned
APK; it does not publish an update to the `v0.1.0` preview.

A local Android music player. Build the [native downloader](./native/README.md)
first (`bash native/build.sh` on an x86-64 Linux host or in WSL2). Then build
the APK with JDK 17, the Android 36 SDK, Python 3.11+ and the included Gradle
wrapper (`.\gradlew.bat :app:assembleDebug` on Windows). Gradle checks the
native payloads against the reviewed build lock before packaging.
In **Discover**, paste a direct HTTPS media link you have permission to
download, tap **Save audio from link**, then confirm. The app uses its own
pinned yt-dlp/FFmpeg runtime, not an installed copy of Seal. It tries the
best audio-only stream first; if only a combined video is available it
extracts the audio, keeping the source codec when possible. Finished tracks
appear in `Music/akula.fm` and in Library. Downloads require a readable
audio track, storage space and a working connection; keep the activity open
until the save finishes. YouTube links and API results remain open/share only.

The opt-in Android device test downloads MDN's [CC0 video fixture](https://github.com/mdn/interactive-examples/blob/c5005c107a373b57110db39469c1627456bc0a0e/live-examples/media/cc0-videos/friday.mp4)
over HTTPS, checks that only the original AAC track was saved, plays it, and
removes its test row. The offline device tests also check best-audio selection
and conversion to playable MP3 when the source audio cannot be copied to a
supported output. To run the full suite, including the HTTPS test, on a test emulator:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.authorizedMediaSmoke=true"
```

## License and corresponding source

The project's own code is licensed under the **GNU General Public License,
version 3 only** (`SPDX-License-Identifier: GPL-3.0-only`). See [LICENSE](./LICENSE).
Third-party code retains its own terms; see [third-party notices](./licenses/THIRD-PARTY.txt).
Every APK includes the collected license texts and notices under `assets/licenses/`.

For each public APK, attach the exact tagged app source, build scripts and
dependency sources to **the same GitHub Release**, accessible without a key
or payment. Keep these available as long as the APK is offered. The automatic
GitHub source archive alone does not contain the dependency sources.

**Downloader releases:** the [source build](./native/README.md) produces
`build/distributions/native-sources.zip`. It includes the sources, recipes
and notices for what we ship, not a wrapper around prebuilt binaries.
Run [the source preflight](./scripts/Test-ReleaseSources.ps1) on the actual
APK with `-Apk` and `-NativeSources` **before signing**. It checks the archive
and every packaged native file against the trusted checkout, including the
two Python ZIPs. The [older prebuilt audit](./third-party/downloader/README.md)
is historical evidence only and never satisfies this check. The project's
software license does not grant permission to download media.

## Signing a GitHub release (Windows)

1. **Once, on the publisher's trusted computer:** set `JAVA_HOME` to your JDK 17
   installation and `ANDROID_HOME` to the Android SDK. Create a dedicated Android
   signing key **outside** the repository. If a release key already exists,
   reuse it instead. Let `keytool` prompt for the password; don't put passwords
   in commands, Gradle files, chat or Git. Keep an encrypted, offline backup
   of the keystore and its password. Loss of the key prevents in-place updates.

   ```powershell
   $store = "$HOME\akula-fm-release.p12"
   $public = "$HOME\akula-fm-release.cer"
   & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -storetype PKCS12 -keystore $store -alias akula-fm -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=akula.fm"
   & "$env:JAVA_HOME\bin\keytool.exe" -exportcert -keystore $store -alias akula-fm -file $public
   Get-FileHash $public -Algorithm SHA256
   ```

   Keep this public certificate as the expected signer for **all** releases.
   Share its SHA-256 fingerprint through a trusted channel. Do not reuse a
   Windows Authenticode key or install the Android certificate as a trusted CA.

2. Bump **both** `versionCode` and `versionName` in [app/build.gradle](./app/build.gradle),
   commit all release inputs, and tag that commit `v<versionName>`.
   Install Android Build Tools 35.0.0. From a
   clean checkout of the tag, run:

   ```powershell
   .\scripts\New-Release.ps1 -KeyStore $store -PublicCertificate $public -NativeSources .\build\distributions\native-sources.zip
   ```

   The script builds an unsigned release APK, prompts for the keystore password
   through Android's `apksigner`, and verifies the signed APK against the
   expected certificate. It stages only public files in
   `build\distributions\v<versionName>`: the APK, public certificate, license,
   matching source ZIPs and `SHA256SUMS`. Review and attach **all** of them to
   the matching GitHub Release. Nothing is uploaded automatically.

3. Recipients can verify an APK without importing a certificate:

   ```powershell
   & "$env:ANDROID_HOME\build-tools\35.0.0\apksigner.bat" verify --verbose --print-certs ".\akula.fm-<version>.apk"
   Get-FileHash ".\akula.fm-<version>.apk" -Algorithm SHA256
   ```

   Compare the signer SHA-256 to the previously trusted fingerprint and the
   file hash to `SHA256SUMS`. The fingerprint identifies the signing key, not
   an independently verified publisher.

**Existing preview:** `v0.1.0` predates both the downloader and the bundled
license notices. Its companion ZIP should contain only the notices for that
preview, without replacing its APK or changing its checksum.

**Preview migration:** `v0.1.0` and the `v0.2.0-preview.1` phone-test build
used the debug signer. Android cannot install the stable release over either
preview. Record any playlists you want to recreate before uninstalling:
uninstalling clears local playlists and settings but leaves audio files in
shared storage. Future stable versions signed with the same release key can
update in place.
