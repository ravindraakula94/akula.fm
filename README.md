# akula.fm

akula.fm is a free music player for Android. It plays the songs saved on your
phone, shows their covers and lyrics, and keeps your playlists. Its
**Discover** tab searches YouTube by song, artist or album. Preview the
audio in place or save it straight into your library.

There are no ads, accounts or analytics. akula.fm is a personal,
non-commercial project, released under the GPL.

<p align="center">
  <img src="docs/screenshots/library.png" width="260" alt="The Library tab showing a list of songs with their artists and albums">
  <img src="docs/screenshots/now-playing.png" width="260" alt="Now Playing with a large cover and playback controls">
  <img src="docs/screenshots/discover.png" width="260" alt="Discover search results, each with a thumbnail, video length and view count">
</p>

## Contents

- [Install](#install)
- [Quick start](#quick-start)
- [How to use](#how-to-use)
- [Tips and troubleshooting](#tips-and-troubleshooting)
- [Privacy](#privacy)
- [Responsible use](#responsible-use)
- [License and source](#license-and-source)
- [For developers](#for-developers)

## Install

### What you need

- A phone with Android 10 or later.
- A phone that runs 64-bit apps. Most recent phones do. Phones that only run
  32-bit apps aren't supported; [version 0.5.0](https://github.com/ravindraakula94/akula.fm/releases/tag/v0.5.0)
  still works on those.

### Install the app

1. On your phone, open the [latest release](https://github.com/ravindraakula94/akula.fm/releases/latest).
2. Under **Assets**, tap `akula.fm-<version>.apk` to download it.
3. Open the downloaded file. If Android asks, let your browser or files app
   install unknown apps. Then go back and tap **Install**.
4. Open **akula.fm** from your apps.

The exact wording of Android's prompts differs between phones. Google Play
Protect may also show a warning for apps that don't come from Google Play.

### Check the download (optional)

Each release includes a `SHA256SUMS` file with the SHA-256 hash of every file.
The app is signed with the project's release key. Its certificate's SHA-256
fingerprint is:

```text
dbaa922129b0dd981d8423ffe58375169e488e2b795b2911036664fffdd0d3f5
```

To check the file hash and the signature on a computer, follow step 3 of
[Signing a GitHub release](docs/DEVELOPMENT.md#signing-a-github-release-windows).

### Update or uninstall

- **To update**, download the new APK and install it over the old one. Your
  playlists, settings and song fixes stay.
- **Uninstalling** deletes everything akula.fm keeps inside the app:
  - your playlists
  - song details you fixed and lyrics you chose
  - your extra music folder, excluded folders and exclusion patterns
  - your list of removed songs, so they show up again
  - covers stored only in the app, including pending cover changes
  - your shuffle and repeat settings
- Your audio files stay on your phone, including the songs you saved with
  Discover in `Music/akula.fm`. Covers saved inside the audio files stay too.
  After you reinstall, akula.fm looks up song details and lyrics again.
- akula.fm doesn't back up its data to your Google account or copy it to a
  new phone.

## Quick start

1. Open akula.fm. On the **Library** tab, tap **Allow device audio**, then
   allow access when Android asks.
2. Your music appears under **Songs**. Tap a song to play it.
3. Tap the mini-player at the bottom to open **Now Playing**.
4. To start a playlist, tap **•••** next to a song, choose **Add to playlist** and
   tap **New playlist**.
5. To find new music, open **Discover**, search for a song, artist or album,
   tap a result to listen, then tap its download arrow to save it.

## How to use

### Browse your library

| First open | Songs |
| :---: | :---: |
| <img src="docs/screenshots/first-run.png" width="260" alt="The first-open Library with the Allow device audio button"> | <img src="docs/screenshots/library.png" width="260" alt="The Songs list with a filter box and the Songs, Artists and Albums buttons"> |
| **Albums** | **An album** |
| <img src="docs/screenshots/albums.png" width="260" alt="The Albums view listing albums with their artists and track counts"> | <img src="docs/screenshots/album.png" width="260" alt="An open album with its tracks and the Find more button"> |

- The first time you open akula.fm, tap **Allow device audio** so it can read
  the music on your phone. If you'd rather not, tap the folder icon
  (**Folders**) and choose a music folder instead.
- Use **Songs**, **Artists** and **Albums** to change how your music is grouped.
- Type in the **Filter songs, artists or albums** box to narrow the list.
- Tap an artist or album to see its songs. To go back, tap the **‹** button at
  the top, or use Android's Back.
- On an artist or album page, **Find more** searches **Discover** for more of
  their music.
- Library updates automatically when songs change and when you return to the app.
- When you add a lot of music, the songs are listed right away. Missing artists
  and albums fill in while **Reading local audio...** shows. akula.fm reads
  each file only once, so a large library still opens quickly.
- **Artists** and **Albums** only show songs that akula.fm has identified.
  Other songs stay under **Songs**. See
  [Fix a song's details, lyrics or cover](#fix-a-songs-details-lyrics-or-cover).

### Play music and read lyrics

| Now Playing | Lyrics |
| :---: | :---: |
| <img src="docs/screenshots/now-playing.png" width="260" alt="Now Playing with the cover, seek bar and playback controls"> | <img src="docs/screenshots/lyrics.png" width="260" alt="Now Playing showing the song's lyrics in place of the cover"> |

- Tap a song to play it. The list you're looking at becomes your queue.
- The mini-player at the bottom shows what's playing. Tap its play button to
  pause or resume, or tap the song to open **Now Playing**.
- In **Now Playing**, drag the slider to move through the song. Use
  **Previous track**, play/pause and **Next track**.
- Tap **Shuffle** to shuffle. Tap the repeat button to switch between
  **Repeat off**, **Repeat all** and **Repeat one**. akula.fm remembers both.
- When lyrics are ready, an **Artwork** / **Lyrics** switch appears. Tap
  **Lyrics** to read them in place of the cover. Lyrics are plain text, so
  they don't highlight along with the song.
- Tap the down arrow (**Close now playing**) to go back. The music keeps playing.
- Music keeps playing when you leave the app or lock your phone. You can
  control it from the notification or the lock screen. It pauses when you
  unplug your headphones.

### Set a sleep timer

<p align="center">
  <img src="docs/screenshots/sleep-timer.png" width="260" alt="The sleep timer in Now Playing, with the moon at 30 minutes on the wave: 8 songs, ends at 8:35 AM">
</p>

1. In **Now Playing**, tap the crescent at the top.
2. Tap a time under the wave, or slide the moon to one in between. You'll see
   how many songs will play, when the music stops and which song it ends with.
3. Tap **Done** or use Android's Back to go back.

Good to know:

- The song that's playing when the time is up plays to its end, and gets
  quieter in its last minute. If it would go on for more than five minutes, as
  a long mix can, the music fades out and stops right on time instead.
- The minutes left show beside the crescent and in the mini-player.
- Pausing the music makes the timer wait. After 30 minutes it's forgotten.
- With repeat off, **End** stands for the end of a queue that lasts less than
  two hours.
- To cancel it, tap the crescent and then **Off**. A timer runs only once.

### Song options

<p align="center">
  <img src="docs/screenshots/song-menu.png" width="260" alt="A song's options: add to playlist, info, remove from library and delete from device">
</p>

Tap **•••** (**More options**) next to any song in **Library** to see its options:

| Option | What it does |
| --- | --- |
| **Add to playlist** | Adds the song to your playlists or a new one, or takes it out again. |
| **Info** | Shows the song's cover, details and complete lyrics, and lets you change them. |
| **Remove from library** | Hides the song. The file stays on your device. |
| **Delete from device** | Permanently deletes the audio file. |

### Make playlists

| Playlists | Add to playlist |
| :---: | :---: |
| <img src="docs/screenshots/playlists.png" width="260" alt="The Playlists tab, where each playlist has a small stack of covers and its track count"> | <img src="docs/screenshots/add-to-playlist.png" width="260" alt="Adding a song: New playlist at the top, then all playlists, with a tick on the one that has the song"> |

1. Open the **Playlists** tab and tap **New playlist**. Type a name and tap **Create**.
2. To add a song, go to **Library**, tap **•••** next to the song and choose
   **Add to playlist**. Tap a playlist in the list, or tap **New playlist** to
   name one that starts with this song. A tick shows which playlists already
   have the song. Tap one of those to take it out.
3. Tap a playlist to open it. Tap a song to play the playlist from that song.

Each playlist shows a small stack of covers from its newest songs.

You can also:

- Tap **•••** next to a song in a playlist to **Move up**, **Move down** or
  **Remove from playlist**.
- Tap **•••** next to a playlist, then **Delete**, to delete the playlist. Its
  songs stay on your device.
- Tap **All playlists**, or use Back, to return to your list of playlists.

If a song's file is missing, removed or hidden, the playlist shows
**Unavailable track** until the song is back.

### Find and save music with Discover

1. Open the **Discover** tab.
2. Type a song, artist or album and tap **Search**.
3. Each result shows the video's thumbnail and length, its title, its channel
   and how many views it has.
4. Tap a result to preview its audio. The play button spins while it buffers.
   Drag the slider or skip 10 seconds either way. The times below the slider
   show your position and the song's length. Open more results to compare
   them: each remembers its position and only one plays. To open the video
   instead, tap the top-right icon on the thumbnail. Android opens the link
   in your default app or asks you to choose one.
5. Tap a download arrow to save a song to `Music/akula.fm`. You can queue
   several songs without previewing them first. A clock means queued. A ring
   replaces the arrow as the audio arrives, and a checkmark means the song
   is in **Library**. If you delete the song, the arrow comes back so you can
   download it again.
6. Tap the history icon beside **Discover** to see **Recent downloads**.
   It shows the queue, saved filenames and errors, even after another search.
   Tap the retry arrow to try a failed song again. **Clear finished** removes
   history entries, not music files or pending downloads.

Good to know:

- You don't need a YouTube account or any setup.
- Opening Discover prepares the built-in downloader in the background.
  This step stays on your phone and doesn't fetch any songs.
- Discover doesn't accept links. Search by song, artist or album instead.
- Playback starts as soon as there's enough playable audio. Some formats
  need the complete file first. Seeking ahead of the download can pause
  playback while it catches up. An open preview continues loading the full
  song into temporary storage. Saving reuses that transfer, even mid-song.
- Previews pause your library music without replacing the play queue.
  **X** closes one preview. A new search, leaving Discover, backgrounding
  the app or resuming library playback closes all previews.
- Keep akula.fm open until the download finishes. Rotating your phone or
  closing the app stops the download.

### Fix a song's details, lyrics or cover

| Info | Edit |
| :---: | :---: |
| <img src="docs/screenshots/info.png" width="260" alt="A song's Info with its cover, artist, album, length and lyrics"> | <img src="docs/screenshots/edit-info.png" width="260" alt="Editing a song's Info, with the Song, Lyrics and Cover tabs and a list of choices"> |

akula.fm identifies your songs by itself using Apple's music catalog, and finds
lyrics on LRCLIB. It does this while the app is open. **Info** shows what it
found: the song's cover, title, artist, album and length, with the complete
lyrics below. To open it, tap **•••** next to a song and choose **Info**.

When something is wrong or missing, tap **Edit**. If akula.fm needs your help,
the button says **Which song is this?** instead. From **Now Playing**, the
pencil at the top (**Edit info**) takes you straight there.

You change things by tapping a choice. It's saved right away and shows at the
top, and you can tap another one if it doesn't fit. Tap **Done** when you're
finished.

#### Song

- Tap the match that fits. Each one shows how its length compares with your
  file, such as **Same length** or **13 s shorter**.
- To find other songs, tap **Search**, change the words if you like, and tap
  **Search** again. The results join the list.
- Or tap **Type it yourself**, enter the title, artist and album, and tap
  **Save**. Separate several artists with `,` or `&`.
- **Keep the file's name** goes back to the details saved in the file.
- **•••** has **Look it up again** and the **Lookup log**.

#### Lyrics

- Lyrics need a recognised song first.
- Tap the lyrics that fit. Each choice shows its first two lines; tap **Done**
  to read all of them.
- Or tap **Search** and search with your own title, artist and album.
- If a song shouldn't show lyrics, tap **No lyrics** at the end of the list. It
  stays that way until you pick other lyrics.
- **•••** has **Look them up again**, which also undoes your choice, and the
  **Lookup log**.

#### Cover

- Tap **Find covers on YouTube** to look for thumbnails that match the song's
  title. Nothing is sent to YouTube before that.
- Tap a cover to use it. The song's earlier cover stays first in the list, so
  you can put it back until you close **Info**.
- If the player is using the file, you'll see the new cover right away without
  interrupting playback. akula.fm remembers your latest choice, even if you
  close the app, and writes it to the file when the player releases it. Android
  may ask you to allow the change for files that akula.fm didn't save.

Your fixes to details and lyrics are saved in akula.fm only; your audio files
don't change. Once a cover is saved inside the audio file, it stays if you
reinstall the app. The sound itself isn't changed.

### Choose music folders and hide songs

<p align="center">
  <img src="docs/screenshots/folders.png" width="260" alt="The Music folders card with the extra folder, excluded folders, exclusion patterns and removed recordings">
</p>

Tap the folder icon (**Folders**) at the top of **Library** to open **Music folders**.

- **Extra folder**: with audio access, akula.fm reads the audio Android has
  found on your phone, such as your Music and Download folders. If some songs
  don't show up, tap **Choose folder** and choose the subfolder they're saved
  in. akula.fm reads that folder and its subfolders. You can choose one extra
  folder. **Remove folder** stops using it; its files stay.
- **Excluded folders**: tick the folders whose songs you want to hide, then
  tap **Save**. Each folder shows how many songs it holds.
- **Exclusion patterns**: type a pattern such as `*ringtone*` and tap **Add**.
  `*` matches any text and `?` matches one character. Patterns are checked
  against file names, folder paths and song titles, and capital letters don't
  matter. Each pattern shows how many songs it hides.
- **Removed recordings**: the songs you removed from your library. Tap
  **Add back** next to a song, or **Add all back**.

Hidden songs stay on your phone. In playlists they show as **Unavailable track**.

### Remove or delete songs

Both options are in a song's **More options**; see [Song options](#song-options).

- **Remove from library** hides the song from **Songs**, **Artists** and
  **Albums**. The file stays on your device. To bring the song back, open
  **Folders**, then **Removed recordings**, and tap **Add back**.
- **Delete from device** permanently deletes the audio file. Tap **Delete** to
  confirm. The song also leaves your queue and all your playlists. If akula.fm
  didn't save the file itself, for example because it came from another app or
  you've reinstalled akula.fm since, Android asks you to approve.

To hide many songs at once, such as ringtones or voice notes, use
[exclusions](#choose-music-folders-and-hide-songs).

## Tips and troubleshooting

### Some songs don't show up

- Check that akula.fm has audio access. If Android won't ask again, akula.fm
  shows **Audio access** with an **App settings** button. Tap it and allow
  music and audio access.
- In **Music folders**, check **Excluded folders**, **Exclusion patterns** and
  **Removed recordings**.
- If the songs are in a folder akula.fm doesn't see, choose it as your
  **Extra folder**. Choose the subfolder they're saved in.

### Ringtones or voice notes show up

With audio access, akula.fm shows all the audio Android has found, which can
include ringtones and voice notes. Hide them with an exclusion pattern such as
`*ringtone*`, or exclude their folder.

### A song is missing from Artists or Albums

**Artists** and **Albums** only list songs akula.fm has identified. It does
this while the app is open, so give it a little time. If a song still isn't
there, open its **Info**, tap **Edit** and pick a match, or type the details
yourself.

### A song has the wrong artist or album

Open the song's **Info** and tap **Edit**. Pick another match, search Apple's
catalog, or type the details yourself. **Lookup log**, behind **•••**, shows
what akula.fm searched for and why it turned down a match.

### A song has no cover

Songs without a cover show a drawn record sleeve. To add a cover, open the
song's **Info**, tap **Edit**, then **Cover** and **Find covers on YouTube**.
Covers can be saved inside most MP3, M4A, FLAC, Opus and Ogg files. For other
formats, akula.fm tells you the file can't hold a cover.

### Lyrics aren't found

- Lyrics need a recognised song first. Pick it in **Info**.
- Then open the **Lyrics** tab and tap **Search**. Try clearing the album or
  shortening the title.
- Not every song has lyrics on LRCLIB.
- **Lookup log**, behind **•••**, shows what akula.fm tried.
- akula.fm prefers lyrics in Latin letters. For songs written in other
  scripts, it may convert the words automatically. The lyrics' source then
  says "(automatic romanization)".

### Discover says search is unavailable

YouTube sometimes limits how often you can search. If you see "Search
unavailable: YouTube is temporarily rate-limiting searches. Try again in a
moment.", wait a little and search again. If YouTube rejects the search,
try again later.

### A download fails

| Message | What to do |
| --- | --- |
| YouTube requires sign-in or verification for this video. Nothing was saved. | akula.fm doesn't sign in to YouTube, so it can't save this video. Try another result. |
| No accessible audio format was offered for this link. | YouTube didn't offer audio that akula.fm can save. Try another result. |
| Download interrupted. Tap retry. | Open **Recent downloads** and tap the retry arrow. |
| Save failed: … | The rest of the message says what went wrong. Try again. |

If you rotate your phone or close akula.fm during a download, the download
stops. You can retry it in **Recent downloads**.

### Android won't install the app

- Your phone may only run 32-bit apps. Current releases need a phone that runs
  64-bit apps; [version 0.5.0](https://github.com/ravindraakula94/akula.fm/releases/tag/v0.5.0)
  still works on 32-bit phones.
- If you have an early test version (0.1.0 or 0.2.0-preview.1), uninstall it
  first. Those were signed with a different key. Uninstalling deletes your
  playlists, so note down any you want to make again.
- Google Play Protect may warn about apps that don't come from Google Play. To
  make sure your download is genuine, [check the download](#check-the-download-optional).

### What's akula.fm Preview?

akula.fm Preview is a separate app for private test builds. It installs beside
the regular app and keeps its own playlists and settings. Unless you're
helping to test, install the regular app from the
[latest release](https://github.com/ravindraakula94/akula.fm/releases/latest).

## Privacy

akula.fm has no accounts, ads or analytics. Covers are read from your files,
so showing them never goes online. akula.fm contacts these services:

| Service | When | What it sends |
| --- | --- | --- |
| YouTube | When you search in **Discover**, tap **Find more**, preview or download a result, or tap **Find covers on YouTube**. Thumbnails load from YouTube too. | Your search words, or the artist's or album's name for **Find more**. For **Find covers on YouTube**, the song's title. For previews and downloads, the video's address. |
| Apple's music catalog (`itunes.apple.com`) | Automatically while akula.fm is open, to identify songs it hasn't checked yet, and when you search or pick a match under **Song** in **Info** | Search words made from a song's title and, sometimes, its album, artist or film. When you search, the words you type. |
| LRCLIB (`lrclib.net`) | Automatically while akula.fm is open, to find lyrics for identified songs (the song that's playing or open in **Info** goes first), and when you search under **Lyrics** in **Info** | A song's title, artist, album and length |

- The automatic lookups are always on. They only run while akula.fm is on
  screen. There's no setting to turn them off.
- akula.fm never sends your audio files, folder names or playlists.
- Requests to Apple and LRCLIB identify akula.fm and link to this project.
- Downloads don't sign in to YouTube or use cookies.
- The queue and up to 20 recent outcomes are kept on the phone. Preview-only
  plays do not appear in that history.
- Like any website, these services can see your IP address.
- akula.fm's data stays on your phone. It isn't included in Android backups or
  copied to a new phone.

## Responsible use

Discover can save audio from YouTube. Please use it responsibly:

- Only preview or download audio you have the right to download, such as your own uploads
  or music its owner lets you save.
- Respect [YouTube's Terms of Service](https://www.youtube.com/t/terms). They
  don't allow downloading content unless YouTube expressly authorizes it, or
  you have prior written permission from YouTube and, where needed, the rights
  holders.
- akula.fm doesn't sign in, use cookies or get around restrictions. Videos
  that need sign-in or verification can't be saved.
- akula.fm's GPL license covers its code only. It doesn't give you any rights
  to music or videos.

## License and source

akula.fm's own code is licensed under the
[GNU General Public License, version 3 only](LICENSE). Third-party parts keep
their own licenses; see the [third-party notices](licenses/THIRD-PARTY.txt).
Every APK includes these license texts and notices. Each GitHub release also
includes the matching source code, including the sources of the bundled
downloader and other dependencies. For the full details, see
[License and corresponding source](docs/DEVELOPMENT.md#license-and-corresponding-source).

## For developers

Building, testing and releasing akula.fm are covered in
[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md). The
[UI feature checklist](docs/UI-CHECKLIST.md) lists every current feature,
screen by screen. The native downloader has its own
[build guide](native/README.md).
