# akula.fm

Building `assembleRelease` produces an unsigned APK; it does not publish
a GitHub release. The source-built Android Python and FFmpeg runtime ships
with its matching sources and notices.

A local Android music player. Build the [native downloader](./native/README.md)
first (`bash native/build.sh` on an x86-64 Linux host or in WSL2). Then build
the APK with JDK 17, the Android 36 SDK, Python 3.11+ and the included Gradle
wrapper (`.\gradlew.bat :app:assembleDebug` on Windows). Gradle checks the
native payloads against the reviewed build lock before packaging.

The v0.3.0 test APK is **akula.fm Preview** (`fm.akula.player.preview`). It
installs beside the stable player without replacing it or clearing its
playlists. The two apps have separate settings, so set up the preview's key
once and use the package name and signing SHA-1 displayed in that app.

### Discover

On first use, select **Set up API key**. For the app's Google Cloud project,
enable **YouTube Data API v3**, then open **APIs & Services → Credentials**
and create an API key. Restrict it to **YouTube Data API v3** and **Android
apps**, using the package name and SHA-1 shown for your installed build.
Paste and save the key once. It stays on this device; existing keys
survive updates. Use Discover's settings menu to replace or remove it.

Search for music videos. Each result shows its thumbnail, title, and channel.
Tap a result or paste a YouTube video link for two actions: **Open YouTube**
or **Download**. Download checks that specific video's full description for
a creator-offered external file, such as `Download: https://media.example/track.m4a`.
If present, the embedded downloader saves its best available audio immediately:
no other app, format picker, or extra confirmation. If no such file is
listed, the app reports it as unavailable without prompting for more input.
It does **not** extract the YouTube-hosted playback stream. The
[YouTube API policies](https://developers.google.com/youtube/terms/developer-policies)
restrict downloading and separating audio from those streams.

You can also paste a direct HTTPS media link you have permission to download
and tap **Search**; this works without an API key. The local yt-dlp/FFmpeg
runtime extracts audio when needed and preserves the codec when possible.
Tracks appear in `Music/akula.fm` and in Library. Keep the activity open
until saving finishes.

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
