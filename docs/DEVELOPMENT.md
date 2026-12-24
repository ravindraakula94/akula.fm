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

Number previews from 1 again after a release such as 0.8.0 to 0.9.0, and
otherwise add 1 each time. `-Upload` refuses any other number.

## UI feature checklist

The screen-by-screen inventory of the app's current features, with IDs such as
`SRC-08` and `LIB-09`, is in [UI-CHECKLIST.md](UI-CHECKLIST.md).

## Detailed usage notes

These notes describe how features behave in more detail than the
[README](../README.md).

### Player and Library

Now Playing uses a bottom sheet with artwork, a timeline, labeled transport
symbols, and a pencil (**Edit info**) in the header to edit the current song's
name, lyrics or cover without stopping playback; tap the mini-player to open it.
Artwork is read locally during playback. Files with no artwork use the
illustrated sleeve.
Library and Playlists use numbered song rows with right-aligned durations.
The segmented Library filter switches between songs, artists, and albums;
the folder symbol opens **Music folders**. Library rescans automatically
when the app resumes or Android reports a change.
An open artist or album has **Find more**, which searches Discover for more
of their songs.

A scan lists songs from Android's media index. When the index has no artist or
album, or an album that's only the folder's name, the scan opens the file for
its own tags. That includes every Discover download and every file found only in
the extra folder. Opening a file takes far longer than listing it, so
[TagCache](../app/src/main/java/fm/akula/player/TagCache.java) keeps each file
version's tags in the app's private cache, and later launches open only new or
changed files. If nothing is on screen yet and some files still need opening,
Library shows the listed songs first and fills in the tags when the scan
finishes. **Info** waits for that, because corrections are matched to a
file's own tags. Clearing the app's cache only means reading the files once more.

### Sleep timer

[SleepTimer](../app/src/main/java/fm/akula/player/SleepTimer.java) belongs to
the service's player and is never saved. It follows the queue in playing order
to find the song that's playing when the chosen time is up. The player knows a
song's length only after opening it, so every queued item carries the library's.
If that song ends within five minutes, the player stops on its last sample
(`setPauseAtEndOfMediaItems`) and the last minute goes down to 40% volume. If it
would take longer, or its length is unknown, the timer fades to silence and
pauses right on time. A skip, a seek or another change to the queue works this
out again from the time left. A song that ends by itself never does. While
music plays, one delayed call waits for the last minute, which then changes the
player's own volume four times a second. While the music is paused the timer
waits, and after 30 minutes it's forgotten.

### Covers

Songs saved from Discover carry the video's thumbnail inside the audio file,
so the cover survives reinstalling the app and also appears on the lock
screen and media notification. For any existing library song, open the
**Cover** tab in **Info** and use **Find covers on YouTube** to search by track
title only and pick a thumbnail from the grid. If the player is using the song,
show the chosen cover immediately but defer writing the audio file until
the player releases it. Keep only the latest pending choice across restarts.
Embedding preserves the audio without re-encoding (using container rewriting
or the bundled FFmpeg stream-copy fallback). Android may require write
approval for a file this installation didn't save.

When a Discover download can't hold a cover, the app keeps it in private
storage, which uninstalling clears. The **Cover** tab in **Info** says when
the file's format can't carry an embedded cover. Earlier versions kept
every Discover cover only in private storage. After an update, the app
moves those covers into their songs in the background, keeping each song's
details and lyrics; a song in the play queue moves on a later launch. Until a
cover has moved, uninstalling the app loses it; downloading the song again
restores it.

A playlist's stack shows the covers of its newest songs, looking through at
most 12 for ones that have a cover. "Newest" follows the playlist's order, so
moving a song can change the stack. Covers are read only for playlists on
screen. Opening an audio file for its cover takes far longer than showing it,
so [StackCovers](../app/src/main/java/fm/akula/player/StackCovers.java) keeps a
small copy of each in the app's private cache with the file's version. Clearing
the app's cache only means reading the covers once more.

### Removing, deleting and excluding songs

**Remove from library** hides one recording and leaves its file alone;
**Removed recordings** in **Music folders** brings it back. **Delete from
device** permanently deletes the file and takes the song out of the play queue
and every playlist. Android asks first when this installation didn't save the
file. **Excluded folders** and **Exclusion patterns** in **Music folders** hide
whole folders or matching names, such as ringtones or voice notes, without
touching the files. Removed and excluded songs show as **Unavailable track**
in playlists until you bring them back.

### Info

Song details and lyrics are filled in automatically; see [automatic song info](UI-CHECKLIST.md#library-automatic-song-info).
**Info** opens from a Library song's **More options** to read: the cover, credits and complete lyrics scroll together. **Edit** turns the same sheet into three tabs. When the artist isn't known, or suggestions wait for a choice, that button asks **Which song is this?** instead. The pencil in **Now Playing** (**Edit info**) opens the tabs directly, and closing them returns there. A choice applies as soon as it's tapped, and the sheet stays open to show the result:
- **Song** lists the current choice, the ranked Apple catalog candidates saved by the automatic lookup, and **Keep the file's name**. **Search** runs an on-demand catalog search whose results join the list. **Type it yourself** takes a custom title, artist and album. **Look it up again** and **Lookup log** (the queries tried and why a match was declined) are behind **•••**.
- **Lyrics** lists the words in use, the candidates saved by the lookup and **No lyrics**, which is saved like any other manual choice. **Search** runs a relaxed LRCLIB search with an optional album. **Look them up again**, which also clears a manual choice, and **Lookup log** (embedded checks and LRCLIB queries and rejections) are behind **•••**.
- **Cover** shows the song's own cover, then YouTube thumbnails found by track title only after **Find covers on YouTube** is tapped. Tap one to [change the cover](#covers) while preserving saved credits and lyrics. The earlier cover stays in memory until the sheet closes, so it can be put back. A log appears behind **•••** only when there is one.

[TrackDetailsDialog](../app/src/main/java/fm/akula/player/TrackDetailsDialog.java) follows its song by address, because every saved choice makes a new `Track`. It hears about new credits and lyrics through the same callbacks as Library and Now Playing. Closing it cancels lookups and searches, but a choice that was already tapped is still saved.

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
test request for every selection. Direct saves still check the selected format.
The reader waits at the current end of the file until more bytes arrive or
the transfer ends. Its open descriptor stays valid across renames and remuxes.
Other formats and files with late indexes may need the full download; playback
does not have to wait for cover retrieval or tagging.

The first time Discover becomes visible (including **Find more** or restoring
the tab), a background worker prepares the bundled Python and yt-dlp modules
in Android's private code cache. Building the hidden page does nothing. On a
cold cache, a short-lived Python process imports the extractors locally without
a URL or network request. The worker is shared across activity recreation;
later launches reuse compiled modules. An immediate transfer can take over
the imports or wait off the UI thread for imports already underway. If warmup
fails, the transfer still prepares the runtime on demand. Android clears the
code cache on app or system upgrades. Each transfer has its own working
directory, logs and fresh Android trust roots; the code cache contains no
media or network responses.

Tap an arrow to queue a save. A pending or ready preview is reused, so saving
a ready song requires only local publication to MediaStore. Other transfers
run in queue order. The ring replaces the arrow and uses reported bytes and
the total or estimated total. With no total it spins, except when play is
already spinning in the same tile; then the ring stays empty. Only a successful
publication changes it to a checkmark. **Recent downloads** shows unfinished
requests and the last 20 outcomes, including errors and retry actions.
After each library scan, the app forgets saves whose file is gone, whether it
was deleted here or in another app. The arrow returns, and a preview or save
fetches the song again instead of opening the missing file.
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
progress for two independent transfers in the same process. Run it directly
with an empty cache for a cold baseline. To measure the first preview after
warmup, start with an empty cache and first run `discoverIsReadyWithoutApiKeySetup`.
That test opens Discover without searching, recreates the activity and checks
for compiled YouTube extractor code.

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
   set the debug suffix back to `-preview.1` if the first or second number changed,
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
