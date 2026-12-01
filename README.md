# akula.fm

For a screen-by-screen inventory of the released app, see the [UI feature checklist](#ui-feature-checklist).

Building `assembleRelease` produces an unsigned APK; it does not publish
a GitHub release. The source-built Android Python and FFmpeg runtime ships
with its matching sources and notices. Release APKs are shrunk with R8 and
contain only the `arm64-v8a` runtime, for 64-bit ARM phones. Debug (Preview)
APKs are not shrunk and keep all four ABIs, so they also run on x86 emulators.

A local Android music player. Build the [native downloader](./native/README.md)
first (`bash native/build.sh` on an x86-64 Linux host or in WSL2). Then build
the APK with JDK 17, the Android 36 SDK, Python 3.11+ and the included Gradle
wrapper (`.\gradlew.bat :app:assembleDebug` on Windows). Gradle checks the
native payloads against the reviewed build lock before packaging.

The test APK is **akula.fm Preview** (`fm.akula.player.preview`). It
installs beside the stable player without replacing it or clearing its
playlists.

## UI feature checklist

These are **the app's current features**, not a roadmap. Tick a box to shortlist
that item for removal; an empty box does **not** mean the feature is missing.
Use the IDs to distinguish a shortcut from the feature it opens. For example,
`MINI-03` opens **Now Playing**, while `CARD-04` is the separate **Artwork / Lyrics**
switch inside it. They can be reviewed independently.

### Navigation and layout

- [ ] `NAV-01` Show the wave icon, **akula.fm** wordmark and **LOCAL PLAYER** header in the mint-and-charcoal theme when space permits.
- [ ] `NAV-02` Switch between **Library**, **Playlists** and **Discover** using labeled bottom tabs; highlight the selected tab.
- [ ] `NAV-03` Keep the mini-player above the tabs in portrait; place it beside them in short landscape layouts.
- [ ] `NAV-04` Hide the brand header and bottom dock while the keyboard is open to give the input and results more room.
- [ ] `NAV-05` Restore the selected tab, Library filter/group, open playlist and Discover query when Android recreates the screen.
- [ ] `NAV-06` Adapt to large text and short screens with scrolling content; in landscape Library, controls and results scroll separately.
- [ ] `NAV-07` Give screen readers labeled controls, headings, tab positions, playback states and a defined focus order. Support keyboard or accessibility actions on the seek bar.

### Library: audio access and folders

- [ ] `SRC-01` **Allow device audio** is a highlighted button centered on the first-open Library, with the "Allow audio access or choose a music folder to get started." message below it. It requests Android permission to browse device music. A selected folder and the app's own imports can still be used without broad access.
- [ ] `SRC-02` Offer **App settings** when Android will no longer show the audio permission prompt.
- [ ] `SRC-03` **Folders** opens **Music folders**, explains which locations Android indexes, and shows the current extra folder or **None**.
- [ ] `SRC-04` **Choose folder** opens Android's folder picker to add or replace one extra music folder, including its subfolders. The app keeps write access so songs found only in that folder can be deleted; for a folder chosen with read-only access in an earlier version, choose it again before deleting.
- [ ] `SRC-05` **Remove folder** stops using the extra folder without deleting its audio files.
- [ ] `SRC-06` **Refresh** rescans the library on demand.
- [ ] `SRC-07` Update the list on return to the app and as media changes while it is open. A song found through both the folder and Android's index appears only once.
- [ ] `SRC-08` **Removed recordings** in **Music folders** lists audio files hidden from the library and lets you add individual recordings or all of them back.
- [ ] `SRC-09` **Excluded folders** in **Music folders** lists the folders that hold songs, with song counts. Songs in a checked folder or its subfolders are left out of the library and automatic lookups and show as unavailable in playlists; the files stay on the device.
- [ ] `SRC-10` **Exclusion patterns** in **Music folders** adds or removes case-insensitive patterns, where `*` matches any text and `?` one character, such as `*ringtone*` or `*.amr`. Each pattern is checked against the file name, its path such as `Music/WhatsApp Audio/note.opus`, and the song title, and shows how many songs it excludes, updating as you type.

### Library: browsing and playback

- [ ] `LIB-01` **Songs** lists playable local tracks, including songs with no confirmed artist or album.
- [ ] `LIB-02` Show numbered song rows with title, artist (or **Artist not tagged**), album when known, and duration when available.
- [ ] `LIB-03` **Filter songs, artists or albums** narrows the current view as you type.
- [ ] `LIB-04` Tap a song to play it and use the current filtered list or open group as the playback queue.
- [ ] `LIB-05` **Artists** groups confirmed songs under each credited performer. Tap an artist to see their tracks.
- [ ] `LIB-06` **Albums** groups confirmed songs by release, including film soundtracks and compilations. Rows show the album credit and track count.
- [ ] `LIB-07` Return from an artist or album to its list with the in-page back button or Android Back.
- [ ] `LIB-08` Show track/artist/album counts, scanning status, permission or lookup warnings, and distinct empty, all-excluded, unconfirmed and no-match messages.
- [ ] `LIB-09` From a song's **More options**, choose **Remove from library** to hide unwanted recordings from Songs, Artists, Albums and automatic lookups without deleting the audio file.
- [ ] `LIB-10` From a song's **More options**, choose **Delete from device** and confirm to permanently delete its audio file. The song also leaves the play queue and every playlist. Android asks for approval first when this installation didn't save the file, for example songs from another app or from before a reinstall.
- [ ] `LIB-11` On an open artist or album, **Find more** switches to Discover and searches YouTube for that artist, or for the album name with its credit.
- [ ] `LIB-12` From a Library song's **More options**, open **Song details** to inspect lookup status and logs, pick a suggested Apple catalog candidate, search Apple's catalog with an editable query, edit Title/Artist/Album manually, restore file tags, retry automatic lookup, inspect lyrics logs, choose suggested/searched LRCLIB lyrics, clear manual lyrics, retry lyrics lookup, or generate YouTube thumbnail candidates by track title and embed a chosen cover directly into the audio file.

### Library: automatic song info

Automatic identification and online lyrics are **always on**; there is no setup card or settings. While the app is open, Apple receives recording search terms such as song title, artist and film, and LRCLIB receives a confirmed recording's title, artist, album and duration. Audio files, folder paths and playlists are never sent.

- [ ] `AUTO-01` **Automatic recording identification** checks existing and newly added songs against Apple's catalog while the app is open and saves lookup diagnostics and top candidates per track. Confirmed credits update Artists, Albums and the player; ambiguous songs stay in Songs until you pick a candidate, search Apple's catalog, or edit details manually in **Song details**. Manual choices and edits are respected and never overwrite audio files.
- [ ] `AUTO-02` **Lyrics** for confirmed recordings come from the file's embedded words when they are in Latin letters, otherwise from LRCLIB, saving lookup diagnostics and candidate matches per track. LRCLIB words with the recording's length come first; if there are none, words for another edit with the same title, artist and album are used. Credits count as the same artist when they share a name, because LRCLIB often spells long film-song credits differently. When automatic lookup misses or hits conflicting candidates, open **Song details** to inspect the lyrics log, preview and apply a suggested candidate, or run a relaxed **Search LRCLIB** query; manual lyrics choices are kept and never overwritten automatically.

### Playlists

- [ ] `LIST-01` Browse saved playlists by name with track counts. An empty collection shows **No playlists yet** and how to start.
- [ ] `LIST-02` **New playlist** creates a named playlist. The dialog reports empty or duplicate names.
- [ ] `LIST-03` Open a playlist to see its ordered tracks, or **No tracks yet** with instructions. Use **All playlists** or Android Back to return.
- [ ] `LIST-04` From a Library song's **More options**, choose **Add to [playlist]**; the app reports if the song is already there.
- [ ] `LIST-05` From that same song menu, **+ New playlist** creates a playlist with the selected song as its first entry.
- [ ] `LIST-06` Tap a playlist track to start playing the available tracks in playlist order.
- [ ] `LIST-07` Keep missing entries visible as **Unavailable track**, with a file/permissions hint and access to their options.
- [ ] `LIST-08` **Move up** or **Move down** reorders a track by one position; only valid directions are offered.
- [ ] `LIST-09` **Remove from playlist** removes one entry without deleting its audio.
- [ ] `LIST-10` A playlist's **More options** opens a delete confirmation; **Delete** removes the playlist, not its audio files.

### Mini-player and Now Playing

- [ ] `MINI-01` Show the current title, artist and a small cover across tabs. The small cover is hidden in some compact layouts.
- [ ] `MINI-02` Play or pause directly in the mini-player without opening the sheet.
- [ ] `MINI-03` Tap the song summary to expand **Now Playing**. With no song selected, show **Nothing playing** and disable the controls.
- [ ] `PLAY-01` Show the expanded listening sheet with cover, title, artist and album when known; collapse it with **Close now playing** without stopping the music.
- [ ] `PLAY-02` Show separate elapsed and total times as the song plays; show `--:--` when duration is unknown.
- [ ] `PLAY-03` Drag the playback-position slider to seek, with a time preview. Disable seeking for tracks that cannot seek.
- [ ] `PLAY-04` Use the main **Play / Pause** button; playing again after playback ends restarts it.
- [ ] `PLAY-05` Use **Previous track** and **Next track** when available.
- [ ] `PLAY-06` Toggle **Shuffle** and remember the choice for later playback sessions.
- [ ] `PLAY-07` Cycle **Repeat off → Repeat all → Repeat one** and remember the choice.
- [ ] `PLAY-08` Report player connection or file playback failures instead of leaving an unresponsive control without explanation.
- [ ] `PLAY-09` Use **Song details** in the expanded sheet header to inspect or edit artist, album, lyrics, or cover art for the currently playing library song without closing Now Playing or stopping playback.

### Artwork and inline lyrics on the player card

- [ ] `CARD-01` Display embedded album art from a local audio file in the mini-player and expanded sheet.
- [ ] `CARD-02` Write a Discover download's cover into the audio file (Opus, Vorbis, M4A, FLAC or MP3), using YouTube's sharpest thumbnail when available. The cover survives reinstalls and also shows on the lock screen and media notification; other files keep a private copy.
- [ ] `CARD-03` Show the illustrated record sleeve when the file has no embedded art and no private cover is kept for it.
- [ ] `CARD-04` Show **Artwork / Lyrics** on the expanded card only when usable words are ready for the confirmed recording. Otherwise show artwork without a switch.
- [ ] `CARD-05` Read scrollable plain lyrics and their source in place of the cover; switch back to artwork without interrupting playback. There is no karaoke highlighting.
- [ ] `CARD-06` Prefer original words in Latin letters for non-English recordings; label automatic romanization when used. Reuse saved lyrics locally on later plays.
- [ ] `CARD-07` Open the sheet on artwork and reset to artwork on a track change. Refreshing an unchanged lyric does not reset its reading position.
- [ ] `CARD-08` After an update, move covers that earlier versions kept only in private storage into their downloaded songs, keeping each song's details and saved lyrics without another lookup. A song in the play queue moves on a later launch; a file the app can't change keeps its private copy.

### Discover: search and downloads

- [ ] `DISC-01` Type a YouTube search and submit it with **Search** or the keyboard search action, with no API key setup.
- [ ] `DISC-02` Show searching status, result counts, no-result messages and search errors; flag empty input or a pasted link in the field.
- [ ] `DISC-03` Show each result's wide thumbnail, video title and channel; use a placeholder when the image is unavailable.
- [ ] `DISC-04` Tap anywhere on a result to see two actions: **Open YouTube** and **Download**. Neither is a standalone button on the result row.
- [ ] `DISC-05` **Open YouTube** hands the selected video to a compatible app or browser.
- [ ] `DISC-06` **Download** saves the best available audio inside the app, extracting it from video when needed. No format picker, second confirmation or separate downloader app is required.
- [ ] `DISC-07` Discover only searches. A pasted YouTube or web link isn't searched, opened or downloaded; the field asks for a song, artist or album instead.
- [ ] `DISC-08` Show download/extraction status, cancellation or failure, and a message if another download is already running.
- [ ] `DISC-09` On success, show the saved filename and `Music/akula.fm` destination, then refresh Library so the song can be played.

### Android playback surfaces

- [ ] `SYS-01` Continue playing when leaving the app or locking the phone.
- [ ] `SYS-02` Control playback through Android's media notification or lock screen; Android determines which media controls appear.
- [ ] `SYS-03` Return to the app from the system media notification.
- [ ] `SYS-04` Respond to audio-focus changes and pause when headphones are disconnected rather than unexpectedly playing through the speaker.

## Usage notes

### Player and Library

Now Playing uses a bottom sheet with artwork, a timeline, labeled transport
symbols, and a subtle **Song details** button in the header to inspect or edit
the current song's artist, album, lyrics, or cover live without stopping
playback; tap the mini-player to open it. Artwork is read locally
during playback. Files with no artwork use the illustrated sleeve.
Library and Playlists use numbered song rows with right-aligned durations.
The segmented Library filter switches between songs, artists, and albums;
the folder symbol opens **Music folders** and the refresh symbol rescans.
An open artist or album has **Find more**, which searches Discover for more
of their songs.

#### Covers

Songs saved from Discover carry the video's thumbnail inside the audio file,
so the cover survives reinstalling the app and also appears on the lock
screen and media notification. For any existing library song, open **Song
details** and use **Generate thumbnails** to search YouTube by track title
only, pick a thumbnail from the grid, and embed it directly into the audio
file without re-encoding (using container rewriting or the bundled FFmpeg
stream-copy fallback); Android asks for write approval first when this
installation didn't save the file. When a file can't hold a cover, the app keeps
it in its private storage instead, which uninstalling clears. Earlier versions
kept every Discover cover only in private storage. After an update, the app
moves those covers into their songs in the background, keeping each song's
details and lyrics; a song in the play queue moves on a later launch. Until a
cover has moved, uninstalling the app loses it; downloading the song again
restores it.

#### Removing, deleting and excluding songs

**Remove from library** hides one recording and leaves its file alone;
**Removed recordings** in **Music folders** brings it back. **Delete from
device** permanently deletes the file and takes the song out of the play queue
and every playlist. Android asks first when this installation didn't save the
file. **Excluded folders** and **Exclusion patterns** in **Music folders** hide
whole folders or matching names, such as ringtones or voice notes, without
touching the files. Removed and excluded songs show as **Unavailable track**
in playlists until you bring them back.

#### Song details and lyrics

Song details and lyrics are filled in automatically; see [automatic song info](#library-automatic-song-info).
To inspect why a song or its lyrics weren't matched automatically, open **Song details** from any Library song's **More options** or from the expanded **Now Playing** header:
- Pick one of the ranked Apple catalog candidates saved by the automatic lookup, or expand **Show lookup log** to see the queries tried and why a match was declined.
- Expand **Search Apple catalog** to run an on-demand catalog search with an editable query.
- Expand **Edit manually** to enter a custom Title, Artist, and Album when a track isn't in Apple's catalog, or choose **Use file tags** / **Retry auto-lookup** to revert or recheck.
- Under **Lyrics**, check the current status and preview, expand **Show lyrics log** to see embedded checks and LRCLIB query/rejection details, tap any suggested candidate to preview and apply it, expand **Search LRCLIB** for a relaxed on-demand search (with optional album), or choose **Retry lyrics lookup** / **Clear manual lyrics**.
- Under **Cover**, tap **Generate thumbnails** to search YouTube by track title only, inspect any search or embed logs if needed, and tap a thumbnail in the grid to embed it directly into the audio file while preserving saved credits and lyrics.

Credit and lyrics edits stay inside the app; only choosing a cover under **Cover** rewrites the audio file (losslessly, without re-encoding). Playlist membership never changes.
The Artists view lists separately credited performers. When Apple credits more
singers than the lookup can confirm, as film songs often do, the song is listed
under its lead singer and the full credit is still shown. Albums uses release credits to
keep compilations together and distinguish different artists' albums with
the same name. Untagged tracks stay in Songs; folder names are not treated
as album titles just because a file was stored there.

#### Testing song lookups

[Test-SongLookup.ps1](./scripts/Test-SongLookup.ps1) runs the app's own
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

### Discover

Search YouTube directly without an API key. Each result shows its thumbnail,
title, and channel. Tap a result, then **Download**. The app sends that video's
watch URL directly to the embedded downloader and saves its best accessible
audio in `Music/akula.fm`, with the video's sharpest thumbnail inside the file
as its cover. It does not inspect the description for a file link.
**Open YouTube** is the other result action. Discover only searches: it
doesn't accept pasted links.

Download prefers the highest-ranked available audio-only stream (bitrate,
then sample rate); if none is available it extracts the audio from a combined
video. It keeps the original codec when possible and uses the highest VBR
quality for a necessary lossy conversion. There is no format picker,
second prompt, or separate Seal installation. Only save videos you have
permission to download. Some videos or networks require sign-in, reject
automated requests, or offer no accessible audio. The app reports the error;
it does not use account cookies or unlock restricted content.

Tracks appear in `Music/akula.fm` and in Library. Keep the activity open
until saving finishes.

The Android device tests exercise a result tap through the real YouTube
extractor, best-audio selection and MediaStore using replayed network responses.
They also test the embedded downloader on a real HTTPS download of MDN's [CC0 video](https://github.com/mdn/interactive-examples/blob/c5005c107a373b57110db39469c1627456bc0a0e/live-examples/media/cc0-videos/friday.mp4),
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
two Python ZIPs. Every ABI in the APK must be complete. The [older prebuilt audit](./third-party/downloader/README.md)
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
