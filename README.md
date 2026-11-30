# akula.fm

Building `assembleRelease` produces an unsigned APK; it does not publish
a GitHub release. The source-built Android Python and FFmpeg runtime ships
with its matching sources and notices.

A local Android music player. Build the [native downloader](./native/README.md)
first (`bash native/build.sh` on an x86-64 Linux host or in WSL2). Then build
the APK with JDK 17, the Android 36 SDK, Python 3.11+ and the included Gradle
wrapper (`.\gradlew.bat :app:assembleDebug` on Windows). Gradle checks the
native payloads against the reviewed build lock before packaging.

The test APK is **akula.fm Preview** (`fm.akula.player.preview`). It
installs beside the stable player without replacing it or clearing its
playlists. The two apps have separate settings, so set up the preview's key
once and use the package name and signing SHA-1 displayed in that app.

### Visual previews

The v0.4.0 UI previews update **akula.fm Preview** in place. The palette and
playback behavior are unchanged. Now Playing uses a bottom sheet with artwork,
a timeline, and labeled transport symbols; tap the mini-player to open it.
The mini-player and listening sheet display embedded covers and remember the
thumbnail of newly saved videos when available. They read artwork locally
during playback. Older files with no artwork use the illustrated sleeve.
Library and Playlists use numbered song rows with right-aligned durations.
The segmented Library filter switches between songs, artists, and albums;
the folder and refresh symbols keep the same actions as before.
Discover presents its one-time setup in three steps. Results pair wide
thumbnails with the title and channel; tap a row for **Open YouTube** or
**Download**. Pasting a video link still works without a search key.

#### Song info & lyrics (Preview 5)

Open **Song info & lyrics** from Now Playing or from a Library song's **More
options**. Choose **Find recording**, edit the suggested title and artist,
and compare releases and durations before selecting **Use this recording**.
The [MusicBrainz](https://musicbrainz.org/doc/MusicBrainz_API) match is saved
locally and can be removed with **Use original file details**. It changes how
the app groups and displays the track, not the audio file or playlist membership.
MusicBrainz's [core metadata is CC0](https://musicbrainz.org/doc/About/Data_License).
The Artists view lists separately credited performers. Albums uses release credits to
keep compilations together and distinguish different artists' albums with
the same name. Untagged tracks stay in Songs; folder names are not treated
as album titles just because a file was stored there.

**Lyrics** can read text already in the file's ID3 or Vorbis lyrics tags
without a network request, or look up an edition on [English Wikisource](https://en.wikisource.org/).
Available public-domain verses are displayed in the app with their source.
Choose an edition: a historical text is not necessarily the wording of a particular
recording. For a matched song, **Find linked lyrics pages** can open sources
catalogued by MusicBrainz. Not every song has a text or a linked page.

Neither lookup requires a YouTube key. Scanning and playback do not send your
library to these providers: only the title/artist, title, or public recording/edition identifier
needed for the lookup you select is sent. No audio files are uploaded.

### Discover

On first use, select **Set up API key**. For the app's Google Cloud project,
enable **YouTube Data API v3**, then open **APIs & Services → Credentials**
and create an API key. Restrict it to **YouTube Data API v3** and **Android
apps**, using the package name and SHA-1 shown for your installed build.
Paste and save the key once. It stays on this device; existing keys
survive updates. Use Discover's settings menu to replace or remove it.

Search for music videos. Each result shows its thumbnail, title, and channel.
Tap a result, then **Download**. The app sends that video's watch URL directly
to the embedded downloader and saves its best accessible audio in
`Music/akula.fm`. It does not inspect the description for a file link.
**Open YouTube** is the other result action. Pasting a single YouTube video
link works the same way, even without a search API key.

Download prefers the highest-ranked available audio-only stream (bitrate,
then sample rate); if none is available it extracts the audio from a combined
video. It keeps the original codec when possible and uses the highest VBR
quality for a necessary lossy conversion. There is no format picker,
second prompt, or separate Seal installation. Only save videos you have
permission to download. Some videos or networks require sign-in, reject
automated requests, or offer no accessible audio. The app reports the error;
it does not use account cookies or unlock restricted content.

You can also paste a direct HTTPS media link you have permission to download
and tap **Search**; this works without an API key. The local yt-dlp/FFmpeg
runtime extracts audio when needed and preserves the codec when possible.
Tracks appear in `Music/akula.fm` and in Library. Keep the activity open
until saving finishes.

The Android device tests exercise a result tap through the real YouTube
extractor, best-audio selection and MediaStore using replayed network responses.
They also test a real HTTPS import of MDN's [CC0 video](https://github.com/mdn/interactive-examples/blob/c5005c107a373b57110db39469c1627456bc0a0e/live-examples/media/cc0-videos/friday.mp4),
MP3 fallback and playback. The separate live watch-link test uses the Blender
Foundation's [Big Buck Bunny](https://peach.blender.org/about/) and reports a
skip rather than a successful download if YouTube requires sign-in on the
test network. To opt in to both live checks on a test emulator:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.authorizedMediaSmoke=true" "-Pandroid.testInstrumentationRunnerArguments.liveYoutubeSmoke=true"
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

   To use newer release tooling for an existing tag, pass `-SourceRoot` with
   a separate clean checkout of that tag, with its matching native build inputs
   under `build/source-runtime`. The APK and source archive are built from the
   tagged checkout; verified files are delivered under the tooling checkout's
   `build/distributions`. No tag needs to move. The script refuses to overwrite
   an existing release directory and delivers `SHA256SUMS` last. If delivery
   fails, it reports where it kept the already-verified signed APK.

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
