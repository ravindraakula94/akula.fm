# Developing akula.fm

akula.fm is a local Android music player. This page is for people who build,
test or publish it. To learn how to use the app, see the [README](../README.md).
Run the commands below from the repository root.

- [Build](#build)
- [UI feature checklist](#ui-feature-checklist)
- [Detailed usage notes](#detailed-usage-notes)
- [Tests](#tests)
- [License and corresponding source](#license-and-corresponding-source)
- [Signing a GitHub release (Windows)](#signing-a-github-release-windows)

## Build

Build the [native downloader](../native/README.md)
first (`bash native/build.sh` on an x86-64 Linux host or in WSL2). Then build
the APK with JDK 17, the Android 36 SDK, Python 3.11+ and the included Gradle
wrapper (`.\gradlew.bat :app:assembleDebug` on Windows). Gradle checks the
native payloads against the reviewed build lock before packaging.

Building `assembleRelease` produces an unsigned APK; it does not publish
a GitHub release. The source-built Android Python and FFmpeg runtime ships
with its matching sources and notices. Release APKs are shrunk with R8 and
contain only the `arm64-v8a` runtime, for 64-bit ARM phones. Debug (Preview)
APKs are not shrunk and keep all four ABIs, so they also run on x86 emulators.

The test APK is **akula.fm Preview** (`fm.akula.player.preview`). It
installs beside the stable player without replacing it or clearing its
playlists. Debug builds add `.preview` to the application ID and a
`-preview.N` suffix to the version name; both are set in
[app/build.gradle](../app/build.gradle).

Gradle tasks defined in [app/build.gradle](../app/build.gradle):

- `checkDownloader` runs `native/bundle.py check` against `build/source-runtime`.
  Every task that merges assets or native libraries depends on it, so no
  variant packages unchecked native inputs.
- `prepareLicenseAssets` collects [LICENSE](../LICENSE) and the
  [licenses](../licenses/) folder into the APK's `assets/licenses/`; `preBuild`
  depends on it.
- `releaseDependencySources` writes `app/build/distributions/dependency-sources.zip`
  with the source JARs of the release runtime dependencies.

### Private Preview drafts (Windows)

After building and testing the debug APK, run the first command to prepare
`build\distributions\v<versionName>\akula.fm-<versionName>.apk` locally.
The script reads Gradle's debug metadata and reuses an existing copy only
if it matches the built APK.

```powershell
.\scripts\New-Preview.ps1
.\scripts\New-Preview.ps1 -Upload -Notes 'Private phone test.'
```

Only `-Upload` uses the authenticated GitHub CLI. It attaches **only the APK**
to a draft prerelease in this repository, never marked latest. Keep it a
draft; public releases require the [corresponding source](#license-and-corresponding-source).

## UI feature checklist

The screen-by-screen inventory of the app's current features, with IDs such as
`SRC-08` and `LIB-09`, is in [UI-CHECKLIST.md](UI-CHECKLIST.md).

## Detailed usage notes

These notes describe how features behave in more detail than the
[README](../README.md).

### Player and Library

Now Playing uses a bottom sheet with artwork, a timeline, labeled transport
symbols, and a subtle **Song details** button in the header to inspect or edit
the current song's artist, album, lyrics, or cover live without stopping
playback; tap the mini-player to open it. Artwork is read locally
during playback. Files with no artwork use the illustrated sleeve.
Library and Playlists use numbered song rows with right-aligned durations.
The segmented Library filter switches between songs, artists, and albums;
the folder symbol opens **Music folders**. Library rescans automatically
when the app resumes or Android reports a change.
An open artist or album has **Find more**, which searches Discover for more
of their songs.

### Covers

Songs saved from Discover carry the video's thumbnail inside the audio file,
so the cover survives reinstalling the app and also appears on the lock
screen and media notification. For any existing library song, open **Song
details** and use **Generate thumbnails** to search YouTube by track title
only and pick a thumbnail from the grid. If the player is using the song,
show the chosen cover immediately but defer writing the audio file until
the player releases it. Keep only the latest pending choice across restarts.
Embedding preserves the audio without re-encoding (using container rewriting
or the bundled FFmpeg stream-copy fallback). Android may require write
approval for a file this installation didn't save.

When a Discover download can't hold a cover, the app keeps it in private
storage, which uninstalling clears. **Generate thumbnails** reports that
the file's format can't carry an embedded cover. Earlier versions kept
every Discover cover only in private storage. After an update, the app
moves those covers into their songs in the background, keeping each song's
details and lyrics; a song in the play queue moves on a later launch. Until a
cover has moved, uninstalling the app loses it; downloading the song again
restores it.

### Removing, deleting and excluding songs

**Remove from library** hides one recording and leaves its file alone;
**Removed recordings** in **Music folders** brings it back. **Delete from
device** permanently deletes the file and takes the song out of the play queue
and every playlist. Android asks first when this installation didn't save the
file. **Excluded folders** and **Exclusion patterns** in **Music folders** hide
whole folders or matching names, such as ringtones or voice notes, without
touching the files. Removed and excluded songs show as **Unavailable track**
in playlists until you bring them back.

### Song details and lyrics

Song details and lyrics are filled in automatically; see [automatic song info](UI-CHECKLIST.md#library-automatic-song-info).
To inspect why a song or its lyrics weren't matched automatically, open **Song details** from any Library song's **More options** or from the expanded **Now Playing** header:
- Pick one of the ranked Apple catalog candidates saved by the automatic lookup, or expand **Show lookup log** to see the queries tried and why a match was declined.
- Expand **Search Apple catalog** to run an on-demand catalog search with an editable query.
- Expand **Edit manually** to enter a custom Title, Artist, and Album when a track isn't in Apple's catalog, or choose **Use file tags** / **Retry auto-lookup** to revert or recheck.
- Under **Lyrics**, check the current status and preview, expand **Show lyrics log** to see embedded checks and LRCLIB query/rejection details, tap any suggested candidate to preview and apply it, expand **Search LRCLIB** for a relaxed on-demand search (with optional album), or choose **Retry lyrics lookup** / **Clear manual lyrics**.
- Under **Cover**, tap **Generate thumbnails** to search YouTube by track title only, inspect any search or embed logs if needed, and tap a thumbnail in the grid to [change the cover](#covers) while preserving saved credits and lyrics.

Credit and lyrics edits stay inside the app; only choosing a cover under **Cover** rewrites the audio file (losslessly, without re-encoding). Playlist membership never changes.
The Artists view lists separately credited performers. When Apple credits more
singers than the lookup can confirm, as film songs often do, the song is listed
under its lead singer and the full credit is still shown. Albums uses release credits to
keep compilations together and distinguish different artists' albums with
the same name. Untagged tracks stay in Songs; folder names are not treated
as album titles just because a file was stored there.

### Discover

Search YouTube directly without an API key. Each result shows its thumbnail
with the video's length, then its title, channel and view count. The icon at
the top right of the thumbnail sends the watch link directly to Android
with `ACTION_VIEW`, respecting the user's default app.
Tap elsewhere on the result to expand play/pause, ten-second skips, a slider
with elapsed and total time, and close. Only the play button spins while loading.
Open tiles retain separate positions and share one foreground player, separate
from the library queue. Closing a tile releases its temporary file unless a
save needs it. Leaving Discover, starting a new search, backgrounding the app
or resuming local playback closes all tiles.

Media3 reads growing M4A and WebM files from the same transfer as a save.
The reader opens on the first available bytes, even without a known total.
Preview playback starts as soon as Media3 can decode audio, without a minimum
startup buffer. The normal recovery buffer still applies after a stall.
Previews use yt-dlp's default format checks instead of forcing a separate
test request for every selection. They also skip the extra watch-details
request when the page lacks optional initial data, not the player requests.
Direct saves still check the selected format and retain the metadata fallback.
While the selected preview waits for data, Media3 can be built on the next
idle UI turn. Audio focus and pausing library playback wait for a source.
The reader waits at the current end of the file until more bytes arrive or
the transfer ends. Its open descriptor stays valid across renames and remuxes.
Other formats and files with late indexes may need the full download; playback
does not have to wait for cover retrieval or tagging.

When Discover becomes visible (including **Find more** or restoring the tab),
a background worker prepares the bundled Python and yt-dlp modules in
Android's private code cache. Building the hidden page does nothing. Android
can clear the cache, including on upgrades. It holds no media or responses.

Discover starts one normal-priority waiting Python process to import the extractors locally
without a URL or network request. In parallel it initializes Android's trust
store. Each actual transfer reads fresh roots and has its own working directory
and logs. A waiting process accepts exactly one JSON argument list on stdin,
runs the normal CLI and exits. A concurrent transfer or one without a standby
can still launch on demand. While Discover is visible, a search or a finished
transfer prepares the next process. Leaving Discover, backgrounding the app
or 60 seconds idle releases the standby, not an active save.

Both transfer paths use [discover.py](../app/src/main/assets/discover.py).
yt-dlp's Requests handler pools connections with urllib3 within one transfer.
It can reuse a live connection to the same origin after consuming a response.
It does not share connections, cookies or player data across jobs. The CLI
uses `no-certifi` so its verifying TLS context loads the per-job Android
trust roots via `SSL_CERT_FILE`, rather than a separate CA bundle.

Tap an arrow to queue a save. A pending or ready preview is reused, so saving
a ready song requires only local publication to MediaStore. Other transfers
run in queue order. The ring replaces the arrow and uses reported bytes and
the total or estimated total. With no total it spins, except when play is
already spinning in the same tile; then the ring stays empty. Only a successful
publication changes it to a checkmark. **Recent downloads** shows unfinished
requests and the last 20 outcomes, including errors and retry actions.
The app sends that video's
watch URL directly to the embedded downloader and saves its best accessible
audio in `Music/akula.fm`, with the video's sharpest thumbnail inside the file
as its cover. It does not inspect the description for a file link.
Discover's search field doesn't accept pasted links.

Download prefers the highest-ranked available audio-only stream (bitrate,
then sample rate); if none is available it extracts the audio from a combined
video. It keeps the original codec when possible and uses the highest VBR
quality for a necessary lossy conversion. There is no format picker,
second prompt, or separate Seal installation. Only save videos you have
permission to download. Some videos or networks require sign-in, reject
automated requests, or offer no accessible audio. The app reports the error;
it does not use account cookies or unlock restricted content.

Tracks appear in `Music/akula.fm` and in Library. Keep the activity open
until saving finishes. Destroying the activity, for example when the screen
rotates, interrupts unfinished transfers. Recent downloads offers retry
instead of restarting transfers automatically.

### Discover timings

Use **Recent downloads → Export diagnostics** after reproducing a delay.
The Android local document picker saves a snapshot, not an ongoing log.
Opening the picker can stop a preview, so wait for playback or failure first.
No report is sent automatically. The latest 20 attempts live in memory only;
activity recreation keeps them, process death clears them. Schema 2 contains
`appVersion`, `sdk` and `traces`. Each trace has a process-local `id` and
ordered `events` with an enum `event` and elapsed `ms` since the initiating
action. Only the first occurrence of each milestone is recorded. A shared
transfer includes both actions, so measure from the relevant tap. Never add
user input, media identifiers, URLs, paths, raw output or exception text.

`steps` keeps the first 64 measured operations per trace, **including repeats**.
`droppedSteps` counts excess operations. Each step records a fixed `kind`,
`connection`, `durationMs` measured by the worker and `ms` when Android
observed the result. Use `durationMs` rather than subtracting nearby
events. Concurrent operations can overlap; do not sum them as elapsed time.

- `HTTP_POOL_READY` means the pooled handler is registered, not that a socket
  has already been reused. `HTTP_POOL_UNAVAILABLE` means the expected handler
  was missing. Check `NEW` versus `REUSED` on subsequent HTTP steps.
- `WATCH_PAGE`, `WATCH_DETAILS`, `PLAYER_API`, `PLAYER_SCRIPT`, `MANIFEST`,
  `MEDIA` and `OTHER_HTTP` measure individual attempts through response headers
  or failure, including connection setup where needed. `HTTP_BODY` separately
  times whole-body reads including decompression, not streamed media chunks.
  Its optional `resource` uses the same fixed request categories, so a body
  can be identified even when other requests are in progress.
- `JAVASCRIPT` measures elapsed time waiting for the QuickJS script subprocess.
  Compare it with `JAVASCRIPT_CPU` (user plus system CPU time), **not** their
  sum. The CPU counter includes the lifetime of children reaped during the
  wait, including startup and any overlapping child that exited, so it can
  exceed elapsed time. Similar values point to CPU work; a much smaller CPU
  value can indicate scheduling or I/O, not necessarily a deliberate wait.
  `JAVASCRIPT_CPU_UNAVAILABLE`
  means the worker could not read the CPU counters. These steps and `HTTP_BODY`
  have `connection: NONE`. No script, request content or response data goes
  into the report.

- `WORKER_STARTED`, `MODULES_READY` and `TRUST_READY` separate queueing,
  warmup/cache work and certificate preparation. `PROCESS_DISPATCHED` means
  arguments went to an existing process, not that imports had completed.
  `PROCESS_STARTED` means an on-demand launch.
- `EXTRACTOR_READY` is the first YouTube extraction message. `WATCH_PAGE_REQUEST`,
  `PLAYER_API_REQUEST`, `PLAYER_SCRIPT_REQUEST`, `JAVASCRIPT_STARTED` and
  `MANIFEST_REQUEST` mark the first matching progress message when present.
  They identify work starting, not individual response times. Gaps can include
  other requests, retries, scheduling or local processing.
- `METADATA_READY` and `FORMAT_SELECTED` bracket selection and any format checks.
  `FIRST_BYTES` is positive reported progress, not packet arrival. CLI output
  is sampled about every 25 ms until the first progress report, then every
  100 ms. Nearby steps may have the same timestamp.
- `STREAM_READY` means a local file is readable. `PLAYING` is Media3's
  playing state, not a measurement of sound at the speaker. `TRANSFER_FINISHED`
  marks entry into post-processing. `PREPARED` includes any artwork work;
  `SAVED` means MediaStore publication succeeded.

## Tests

### Android device tests

The instrumented tests are in
[app/src/androidTest](../app/src/androidTest/java/fm/akula/player/). Run them
on a connected emulator or device with
`.\gradlew.bat :app:connectedDebugAndroidTest`.

The Android device tests exercise inline playback, timing, seeking, the
thumbnail link and saving with less than a second of audio available and
no reported transfer size. Replayed network
responses test preview stream selection and the
download button through the real YouTube extractor, best-audio selection and
MediaStore.
`previewStartsTheSelectedAudioWithoutAnExtraMediaRequest` logs time to first
progress for two independent on-demand transfers. Compare with
`discoverReplenishesThePreloadedInterpreterForAnotherTransfer` for two
single-use processes prepared by Discover. Match the cache state on both runs:
`discoverIsReadyWithoutApiKeySetup` opens Discover without searching, recreates
the activity and checks for compiled extractor code. These local replays
measure startup, not live service latency. For tap-to-play measurements, run
`previewFromResultReachesPlaybackWithOfflineExtractor` in a fresh app process.
It logs three independent transfers, including the first player initialization.
Compare `PREVIEW_TAP` to `PLAYING`, not to `FIRST_BYTES`. The opt-in live
preview test logs its own stage timings; a verification skip is not a playback.
`previewAndDownloadReuseConnectionsWithinButNotAcrossTransfers` runs the
packaged client against a loopback HTTP/1.1 server. It checks client ports
against the reported socket reuse and times a local JavaScript expression.

The tests also exercise the embedded downloader on a real HTTPS download of MDN's [CC0 video](https://github.com/mdn/interactive-examples/blob/c5005c107a373b57110db39469c1627456bc0a0e/live-examples/media/cc0-videos/friday.mp4),
MP3 fallback and playback. The separate live preview and download tests use
the Blender Foundation's [Big Buck Bunny](https://peach.blender.org/about/)
and report a skip if YouTube requires sign-in on the test network. To opt in
to the live checks on a test emulator:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.authorizedMediaSmoke=true" "-Pandroid.testInstrumentationRunnerArguments.liveYoutubeSmoke=true"
```

### Testing song lookups

[Test-SongLookup.ps1](../scripts/Test-SongLookup.ps1) runs the app's own
recording matcher and LRCLIB lyrics lookup on YouTube links or video titles
you supply:

```powershell
.\scripts\Test-SongLookup.ps1                                        # paste, then press Enter on an empty line
.\scripts\Test-SongLookup.ps1 -Path .\scripts\song-lookup-sample.txt # one per line; # starts a comment
.\scripts\Test-SongLookup.ps1 "[4:28] Kesariya - Brahmastra artist=Arijit Singh"
```

Links are resolved on your computer to the video's title, channel and length.
For a typed title, start with the video length as `[m:ss]`; without it, only
an artist or film named in the title can confirm a match, and a title that
runs on past the song's name ("Kabhi Kabhi Aditi Zindagi") needs both. Add `artist=Name`
when Library shows an artist for the file. The script builds and installs the
debug build, then uses a running emulator, starts one, or uses the device
given by `-Serial`; this restarts akula.fm Preview on that device. It makes
the app's Apple catalog requests, spaced 3.1 seconds apart, then looks up
LRCLIB lyrics for each match. Each title shows the match or Apple's top
results, request timings and the lyrics result. The summary estimates the
background time for 100 songs, and a CSV report is saved in
`build\song-lookup`. `-NoLyrics` skips LRCLIB; `-SkipBuild` reuses the
installed build.

### Release and native tests

- [Test-ReleaseFiles.ps1](../scripts/Test-ReleaseFiles.ps1) tests the release
  delivery helpers in [ReleaseFiles.ps1](../scripts/ReleaseFiles.ps1) that
  [New-Release.ps1](../scripts/New-Release.ps1) uses: a locked directory, no
  overwrite, a checksum failure and cleanup.
- [Test-ReleaseSources.ps1](../scripts/Test-ReleaseSources.ps1) is the source
  preflight described under
  [License and corresponding source](#license-and-corresponding-source).
- [native/test_bundle.py](../native/test_bundle.py) and
  [third-party/downloader/test_collector.py](../third-party/downloader/test_collector.py)
  are Python `unittest` suites for the native bundle checks and the
  downloader source collector.

## License and corresponding source

The project's own code is licensed under the **GNU General Public License,
version 3 only** (`SPDX-License-Identifier: GPL-3.0-only`). See [LICENSE](../LICENSE).
Third-party code retains its own terms; see [third-party notices](../licenses/THIRD-PARTY.txt).
Every APK includes the collected license texts and notices under `assets/licenses/`.

For each public APK, attach the exact tagged app source, build scripts and
dependency sources to **the same GitHub Release**, accessible without a key
or payment. Keep these available as long as the APK is offered. The automatic
GitHub source archive alone does not contain the dependency sources.

**Downloader releases:** the [source build](../native/README.md) produces
`build/distributions/native-sources.zip`. It includes the sources, recipes
and notices for what we ship, not a wrapper around prebuilt binaries.
Run [the source preflight](../scripts/Test-ReleaseSources.ps1) on the actual
APK with `-Apk` and `-NativeSources` **before signing**. It checks the archive
and every packaged native file against the trusted checkout, including the
two Python ZIPs. Every ABI in the APK must be complete. The [older prebuilt audit](../third-party/downloader/README.md)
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

2. Bump **both** `versionCode` and `versionName` in [app/build.gradle](../app/build.gradle),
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
   an independently verified publisher. The stable release key's fingerprint
   is listed in the README under
   [Check the download](../README.md#check-the-download-optional).

**Existing preview:** `v0.1.0` predates both the downloader and the bundled
license notices. Its companion ZIP should contain only the notices for that
preview, without replacing its APK or changing its checksum.

**Preview migration:** `v0.1.0` and the `v0.2.0-preview.1` phone-test build
used the debug signer. Android cannot install the stable release over either
preview. Record any playlists you want to recreate before uninstalling:
uninstalling clears local playlists and settings but leaves audio files in
shared storage. Future stable versions signed with the same release key can
update in place.
