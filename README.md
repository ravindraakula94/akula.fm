# akula.fm

For a screen-by-screen inventory of the released app, see the [UI feature checklist](#ui-feature-checklist).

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

## UI feature checklist

These are **shipped features in v0.5.0**, not a roadmap. Tick a box to shortlist
that item for removal; an empty box does **not** mean the feature is missing.
Use the IDs to distinguish a shortcut from the feature it opens. For example,
`PLAY-09` is the **Song info & lyrics** button in Now Playing, `LIB-09` opens
the same dialog from Library, and `CARD-04` is the separate **Artwork / Lyrics**
switch. They can be reviewed independently.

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
- [ ] `SRC-04` **Choose folder** opens Android's folder picker to add or replace one extra music folder, including its subfolders.
- [ ] `SRC-05` **Remove folder** stops using the extra folder without deleting its audio files.
- [ ] `SRC-06` **Refresh** rescans the library on demand.
- [ ] `SRC-07` Update the list on return to the app and as media changes while it is open. A song found through both the folder and Android's index appears only once.

### Library: browsing and playback

- [ ] `LIB-01` **Songs** lists playable local tracks, including songs with no confirmed artist or album.
- [ ] `LIB-02` Show numbered song rows with title, artist (or **Artist not tagged**), album when known, and duration when available.
- [ ] `LIB-03` **Filter songs, artists or albums** narrows the current view as you type.
- [ ] `LIB-04` Tap a song to play it and use the current filtered list or open group as the playback queue.
- [ ] `LIB-05` **Artists** groups confirmed songs under each credited performer. Tap an artist to see their tracks.
- [ ] `LIB-06` **Albums** groups confirmed songs by release, including film soundtracks and compilations. Rows show the album credit and track count.
- [ ] `LIB-07` Return from an artist or album to its list with the in-page back button or Android Back.
- [ ] `LIB-08` Show track/artist/album counts, scanning status, permission or lookup warnings, and distinct empty, unconfirmed and no-match messages.
- [ ] `LIB-09` Open **Song info & lyrics** for a song from its **More options** menu, without playing it. The same menu also offers the playlist actions `LIST-04` and `LIST-05`.

### Library: automatic song info

Automatic identification and online lyrics are **on by default**; there is no setup card. A choice saved earlier is kept.

- [ ] `AUTO-01` Reopen **Automatic song info settings** from the Library header at any time. The dialog explains what is sent and offers **Save** or **Cancel**.
- [ ] `AUTO-02` **Automatically identify recordings** (on by default) checks existing and newly added songs against Apple's catalog while the app is open. Confirmed credits update Artists, Albums and the player; ambiguous songs stay in Songs. Existing manual choices are respected.
- [ ] `AUTO-03` **Fetch online lyrics I have permission to save and display** (on by default) separately enables LRCLIB for confirmed recordings. It requires identification to be on, not a YouTube key. With identification on but online lyrics off, embedded lyrics can still appear on the card.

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
- [ ] `PLAY-09` Open the separate **Song info & lyrics** dialog for the currently playing track. This is not the inline lyrics reader below.

### Artwork and inline lyrics on the player card

- [ ] `CARD-01` Display embedded album art from a local audio file in the mini-player and expanded sheet.
- [ ] `CARD-02` Remember a downloaded video's thumbnail when available and use it as that track's cover during offline playback.
- [ ] `CARD-03` Show the illustrated record sleeve when neither a saved thumbnail nor embedded art is available.
- [ ] `CARD-04` Show **Artwork / Lyrics** on the expanded card only when usable words are ready for the confirmed recording. Otherwise show artwork without a switch.
- [ ] `CARD-05` Read scrollable plain lyrics and their source in place of the cover; switch back to artwork without interrupting playback. There is no karaoke highlighting.
- [ ] `CARD-06` Prefer original words in Latin letters for non-English recordings; label automatic romanization when used. Reuse saved lyrics locally on later plays.
- [ ] `CARD-07` Open the sheet on artwork and reset to artwork on a track change. Refreshing an unchanged lyric does not reset its reading position.

### Manual Song info & lyrics dialog

This dialog has two entry points (`LIB-09`, `PLAY-09`). Its manual searches
are separate from both automatic identification (`AUTO-02`) and the inline reader (`CARD-04`).

- [ ] `INFO-01` Show title, artist, album and available duration with an **On device**, **Apple Music match** or **MusicBrainz match** label.
- [ ] `INFO-02` **Find recording / Change recording** opens a manual MusicBrainz search with an editable song title and optional artist.
- [ ] `INFO-03` Compare search results by recording, artist, release and duration; edit the search or return to the song when there is no match.
- [ ] `INFO-04` **Use this recording** confirms a local override for Library, Playlists and Now Playing without modifying the audio file.
- [ ] `INFO-05` Open the matched recording on **Apple Music** or **MusicBrainz**, depending on its source.
- [ ] `INFO-06` **Use original file details** offers **Restore file details** or **Keep match**. Restoring leaves the file out of automatic matching until it changes; the user can still match it manually.
- [ ] `INFO-07` **Lyrics** opens a separate lookup menu, even when the playing card has no inline lyrics.
- [ ] `INFO-08` **Read lyrics from file** shows supported embedded lyrics offline as selectable text, or explains that no supported tag was found.
- [ ] `INFO-09` **Find lyrics on Wikisource** searches an editable title and lets the user choose a historical edition or revise the search.
- [ ] `INFO-10` Read an eligible public-domain edition in the dialog with line breaks and attribution; **Open source edition** opens the original page.
- [ ] `INFO-11` **Find linked lyrics pages** lists external lyrics sites for a MusicBrainz-matched recording. Unmatched or Apple-matched songs instead offer **Find recording**.
- [ ] `INFO-12` Show waiting, no-result and error states for manual lookups, with a way back; **Close** dismisses the dialog.

### Discover: YouTube key setup

- [ ] `KEY-01` With no saved key, show a one-time setup card with three Google Cloud steps and a reminder that pasting a media link needs no key.
- [ ] `KEY-02` **Set up API key** opens the key dialog. Submitting a text search without a key also opens it and resumes that search after saving.
- [ ] `KEY-03` **Enable YouTube Data API v3** and **Open Google Cloud credentials** open the corresponding Google Cloud pages.
- [ ] `KEY-04` Show the installed app's package name and signing fingerprint for Android key restrictions; **Copy SHA-1** copies the public fingerprint.
- [ ] `KEY-05` Enter a key in a masked field, validate it, and **Save** it on this device. A saved key hides the onboarding card and survives updates.
- [ ] `KEY-06` **Manage YouTube API key** in the Discover header lets the user replace or **Remove key**; removal brings onboarding back.

### Discover: search and downloads

- [ ] `DISC-01` Type a music-video search and submit it with **Search** or the keyboard search action.
- [ ] `DISC-02` Show searching status, result counts, no-result messages and search errors; flag empty input or invalid links in the field.
- [ ] `DISC-03` Show each result's wide thumbnail, video title and channel; use a placeholder when the image is unavailable.
- [ ] `DISC-04` Tap anywhere on a result to see two actions: **Open YouTube** and **Download**. Neither is a standalone button on the result row.
- [ ] `DISC-05` **Open YouTube** hands the selected video to a compatible app or browser.
- [ ] `DISC-06` **Download** saves the best available audio inside the app, extracting it from video when needed. No format picker, second confirmation or separate downloader app is required for a YouTube result.
- [ ] `DISC-07` Paste a single YouTube video link without an API key to get the same **Open YouTube / Download** choices.
- [ ] `DISC-08` Paste a direct HTTPS media-file link without a key. Unlike a YouTube result, it shows **Save audio?** with the source host, destination and **Save audio / Cancel**.
- [ ] `DISC-09` Show download/extraction status, cancellation or failure, and a message if another download is already running.
- [ ] `DISC-10` On success, show the saved filename and `Music/akula.fm` destination, then refresh Library so the song can be played.

### Android playback surfaces

- [ ] `SYS-01` Continue playing when leaving the app or locking the phone.
- [ ] `SYS-02` Control playback through Android's media notification or lock screen; Android determines which media controls appear.
- [ ] `SYS-03` Return to the app from the system media notification.
- [ ] `SYS-04` Respond to audio-focus changes and pause when headphones are disconnected rather than unexpectedly playing through the speaker.

## Usage notes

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

These manual lookups do not need a YouTube key. They send the title, artist,
or public recording/edition identifier needed for the action you select.
Automatic song identification and online lyrics are on by default and can be changed from the Library header's [automatic song info settings](#library-automatic-song-info).
No audio files are uploaded by these lookups.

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
