# UI feature checklist

A screen-by-screen inventory of akula.fm's features. To learn how to use them,
see the [README](../README.md). For build and release notes, see
[DEVELOPMENT.md](DEVELOPMENT.md).

These are **the app's current features**, not a roadmap. Tick a box to shortlist
that item for removal; an empty box does **not** mean the feature is missing.
Use the IDs to distinguish a shortcut from the feature it opens. For example,
`MINI-03` opens **Now Playing**, while `CARD-04` is the separate **Artwork / Lyrics**
switch inside it. They can be reviewed independently.

## Navigation and layout

- [ ] `NAV-01` Show the wave icon, **akula.fm** wordmark and **LOCAL PLAYER** header in the mint-and-charcoal theme when space permits.
- [ ] `NAV-02` Switch between **Library**, **Playlists** and **Discover** using labeled bottom tabs; highlight the selected tab.
- [ ] `NAV-03` Keep the mini-player above the tabs in portrait; place it beside them in short landscape layouts.
- [ ] `NAV-04` Hide the brand header and bottom dock while the keyboard is open to give the input and results more room.
- [ ] `NAV-05` Restore the selected tab, Library filter/group, open playlist and Discover query when Android recreates the screen.
- [ ] `NAV-06` Adapt to large text and short screens with scrolling content; in landscape Library, controls and results scroll separately.
- [ ] `NAV-07` Give screen readers labeled controls, headings, tab positions, playback states and a defined focus order. Support keyboard or accessibility actions on the seek bar.
- [ ] `NAV-08` Type a Library filter, dismiss the keyboard, switch to Discover and immediately tap its search field. The first keystroke belongs to Discover. Switching back or rotating the device must keep the two queries separate.

## Library: audio access and folders

- [ ] `SRC-01` **Allow device audio** is a highlighted button centered on the first-open Library, with the "Allow audio access or choose a music folder to get started." message below it. It requests Android permission to browse device music. A selected folder and the app's own imports can still be used without broad access.
- [ ] `SRC-02` Offer **App settings** when Android will no longer show the audio permission prompt.
- [ ] `SRC-03` **Folders** opens **Music folders**, explains which locations Android indexes, and shows the current extra folder or **None**.
- [ ] `SRC-04` **Choose folder** opens Android's folder picker to add or replace one extra music folder, including its subfolders. The app keeps write access so songs found only in that folder can be deleted; for a folder chosen with read-only access in an earlier version, choose it again before deleting.
- [ ] `SRC-05` **Remove folder** stops using the extra folder without deleting its audio files.
- [ ] `SRC-06` The Library header shows **Folders** without a manual refresh button.
- [ ] `SRC-07` Update the list on return to the app and as media changes while it is open. A song found through both the folder and Android's index appears only once.
- [ ] `SRC-08` **Removed recordings** in **Music folders** lists audio files hidden from the library and lets you add individual recordings or all of them back.
- [ ] `SRC-09` **Excluded folders** in **Music folders** lists the folders that hold songs, with song counts. Songs in a checked folder or its subfolders are left out of the library and automatic lookups and show as unavailable in playlists; the files stay on the device.
- [ ] `SRC-10` **Exclusion patterns** in **Music folders** adds or removes case-insensitive patterns, where `*` matches any text and `?` one character, such as `*ringtone*` or `*.amr`. Each pattern is checked against the file name, its path such as `Music/WhatsApp Audio/note.opus`, and the song title, and shows how many songs it excludes, updating as you type.
- [ ] `SRC-11` List songs without waiting for their files to be read. On a first load, songs can be browsed and played while **Reading local audio...** shows and file tags fill in. Later launches read only new or changed files.

## Library: browsing and playback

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
- [ ] `LIB-12` From a Library song's **More options**, open **Info** to read the song's cover, title, artist, album, length and complete lyrics, which scroll together and name their source at the end. **Edit** changes them in the same sheet; it says **Which song is this?** in mint when the artist isn't known or suggestions are waiting. Android Back goes one step at a time: form, choices, reading, closed.
- [ ] `LIB-13` Under **Song** in **Info**, tap a suggested match, a result of an Apple catalog **Search**, a name from **Type it yourself**, or **Keep the file's name**. Each choice applies at once and shows at the top; length notes compare it with the file. **•••** has **Look it up again**, which says **Looking it up...** until that song's lookup is over, and the **Lookup log**.
- [ ] `LIB-14` Under **Lyrics** in **Info**, tap the words that fit from the suggestions or an LRCLIB **Search**; each shows its first two lines. **No lyrics**, the last choice, hides them for this song in **Info** and **Now Playing** and stays until other words are tapped. **•••** has **Look them up again**, which also clears a manual choice, and the **Lookup log**.
- [ ] `LIB-15` Under **Cover** in **Info**, tap **Find covers on YouTube** to search by track title only, then a cover to embed it in the audio file. The song's earlier cover stays first and can be put back until the sheet closes. A cover that is only saved in the app offers **Try again**.

## Library: automatic song info

Automatic identification and online lyrics are **always on**; there is no setup card or settings. While the app is open, Apple receives recording search terms such as song title, artist and film, and LRCLIB receives a confirmed recording's title, artist, album and duration. Audio files, folder paths and playlists are never sent.

- [ ] `AUTO-01` **Automatic recording identification** checks existing and newly added songs against Apple's catalog while the app is open and saves lookup diagnostics and top candidates per track. Confirmed credits update Artists, Albums and the player; ambiguous songs stay in Songs until you pick a match, search Apple's catalog, or type the details in **Info**. Manual choices and edits are respected and never overwrite audio files.
- [ ] `AUTO-02` **Lyrics** for confirmed recordings come from the file's embedded words when they are in Latin letters, otherwise from LRCLIB, saving lookup diagnostics and candidate matches per track. LRCLIB words with the recording's length come first; if there are none, words for another edit with the same title, artist and album are used. Credits count as the same artist when they share a name, because LRCLIB often spells long film-song credits differently. When automatic lookup misses or hits conflicting candidates, open the **Lyrics** tab in **Info** to read the lookup log, tap a suggested candidate, or run a relaxed LRCLIB **Search**; manual lyrics choices are kept and never overwritten automatically.

## Playlists

- [ ] `LIST-01` Browse saved playlists by name with track counts and a small stack of their newest covers, which fade in after the names. A playlist with one or two songs shows as many sleeves, and an empty one shows the playlist symbol. Songs without a cover are used only when there aren't enough covers. The stack follows every song added, removed, moved or deleted, and every new cover. An empty collection shows **No playlists yet** and how to start.
- [ ] `LIST-02` **New playlist** creates a named playlist. The dialog reports empty or duplicate names.
- [ ] `LIST-03` Open a playlist to see its stack of covers beside its name and its ordered tracks, or **No tracks yet** with instructions. Use **All playlists** or Android Back to return.
- [ ] `LIST-04` From a Library song's **More options**, **Add to playlist** opens a sheet with every playlist, its stack and its track count, in the same order as this tab. It opens as quickly with hundreds of playlists as with a few. Tap a playlist to add the song: its cover flies onto the stack, the count goes up and the sheet closes with **Added to [playlist]**. A tick and **has this song** mark playlists that already have it; tap one to take the song out and stay in the sheet. The down arrow, a tap outside or Android Back closes the sheet without changing anything.
- [ ] `LIST-05` In that sheet, **New playlist** stays in view above the list, even when there are none yet. It turns into a name field with the keyboard open. **Create** or the keyboard's Done key makes a playlist with the selected song as its first entry. A name that's taken shows an error and keeps what was typed. Android Back returns to the list first.
- [ ] `LIST-06` Tap a playlist track to start playing the available tracks in playlist order.
- [ ] `LIST-07` Keep missing entries visible as **Unavailable track**, with a file/permissions hint and access to their options.
- [ ] `LIST-08` **Move up** or **Move down** reorders a track by one position; only valid directions are offered.
- [ ] `LIST-09` **Remove from playlist** removes one entry without deleting its audio.
- [ ] `LIST-10` A playlist's **More options** opens a delete confirmation; **Delete** removes the playlist, not its audio files.

## Mini-player and Now Playing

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
- [ ] `PLAY-09` Tap the pencil (**Edit info**) in the expanded sheet header to open **Info** at its choices for the playing library song. **Done**, Back or the arrow returns to Now Playing, which kept playing and shows the changes.

## Sleep timer

- [ ] `SLEEP-01` Tap the crescent in the Now Playing header to turn the seek bar into a wave with times under it, from **Off** to **2 h**. The sheet doesn't move, the cover turns to moonlight, and nothing is set by opening it.
- [ ] `SLEEP-02` Tap near a time to pick it, or slide the moon to every 5 minutes up to an hour and every 10 beyond. The timer starts when the finger lifts. A tap just above the play button picks a time and doesn't pause.
- [ ] `SLEEP-03` Show how many songs will play, when the music stops and the song it ends with. With **Repeat one**, count plays. While paused, show minutes of music instead of a clock time.
- [ ] `SLEEP-04` Stop at the end of the song that's playing when the time is up, with its last minute going down to 40% volume. If it would end more than five minutes later, or its length is unknown, fade to silence and stop right on time. The next play is at full volume and goes on from there.
- [ ] `SLEEP-05` With repeat off, end the scale where the queue does with **End**, leaving out the times that would play to the end of its last song. **End** stays the end of the queue after seeking or skipping back. If repeat is turned on, the music still stops with the same song.
- [ ] `SLEEP-06` Return to Now Playing with **Done** or Android Back, and never by itself. TalkBack starts at the wave and reads out each time that's set. On a small screen the wave scrolls into view.
- [ ] `SLEEP-07` Count down in whole minutes beside the crescent, which wanes, and in the mini-player. Leave the minutes out where there's no room.
- [ ] `SLEEP-08` Wait while the music is paused, and forget the timer after 30 minutes. After a skip, a seek or a change to the queue, work out the stop again from the time left; in the last minute, allow the new song or five more minutes.

## Artwork and inline lyrics on the player card

- [ ] `CARD-01` Display embedded album art from a local audio file in the mini-player and expanded sheet.
- [ ] `CARD-02` Write a Discover download's cover into the audio file (Opus, Vorbis, M4A, FLAC or MP3), using YouTube's sharpest thumbnail when available. The cover survives reinstalls and also shows on the lock screen and media notification; other files keep a private copy.
- [ ] `CARD-03` Show the illustrated record sleeve when the file has no embedded art and no private cover is kept for it.
- [ ] `CARD-04` Show **Artwork / Lyrics** on the expanded card only when usable words are ready for the confirmed recording. Otherwise show artwork without a switch.
- [ ] `CARD-05` Read scrollable plain lyrics and their source in place of the cover; switch back to artwork without interrupting playback. There is no karaoke highlighting.
- [ ] `CARD-06` Prefer original words in Latin letters for non-English recordings; label automatic romanization when used. Reuse saved lyrics locally on later plays.
- [ ] `CARD-07` Open the sheet on artwork and reset to artwork on a track change. Refreshing an unchanged lyric does not reset its reading position.
- [ ] `CARD-08` After an update, move covers that earlier versions kept only in private storage into their downloaded songs, keeping each song's details and saved lyrics without another lookup. A song in the play queue moves on a later launch; a file the app can't change keeps its private copy.

- [ ] `CARD-09` In **Info**, **Find covers on YouTube** scrolls smoothly just far enough to reveal the first two loaded covers, or the only cover if just one loads. If they're already visible, the sheet stays put. Later results must not interrupt manual scrolling.
- [ ] `CARD-10` Change the current song's cover without interrupting playback or restarting a paused track. Show the latest selection immediately, retain it across app restarts, and embed it once the player releases the song.

## Discover: search, audio previews and downloads

- [ ] `DISC-01` Type a YouTube search and submit it with **Search** or the keyboard search action, with no API key setup.
- [ ] `DISC-02` Show searching status, result counts, no-result messages and search errors; flag empty input or a pasted link in the field.
- [ ] `DISC-03` Show each result's wide thumbnail with the video's length, then its title, channel and view count; use a placeholder when the image is unavailable. The top-right thumbnail icon opens the video in Android's default app without forcing a chooser or starting a preview or download.
- [ ] `DISC-04` Open multiple previews below their own results. Show one spinner on play while buffering. Start playback of progressive audio before the download finishes. Elapsed and total time update when playing, dragging the slider or skipping ten seconds either way. Switching pauses the first and preserves each position.
- [ ] `DISC-05` Preview pauses local playback without replacing the queue. Close, leave Discover, background the app, search again or resume local music to stop the preview.
- [ ] `DISC-06` Queue saves with the independent arrow. Replace it with a clock, proportional ring, checkmark or retry icon through scrolling and in Recent downloads. Never show the arrow under the ring. With no total, spin on the download unless play is already spinning in that tile. Check this when opening and closing an active download's preview. No percentage, banner or status line. Reuse preview work without a second transfer. After a saved song is deleted, in akula.fm or another app, bring the arrow back and let it be previewed and saved again.
- [ ] `DISC-07` Discover only searches. A pasted YouTube or web link isn't searched, opened or downloaded; the field asks for a song, artist or album instead.
- [ ] `DISC-08` Open **Recent downloads** beside Discover to view active and queued work, saved filenames and failures after another search. Retry failed or interrupted saves. Clear finished entries without deleting tracks or cancelling pending work. Entries for deleted songs disappear.
- [ ] `DISC-09` On success, refresh Library so the song saved to `Music/akula.fm` can be played.

## Android playback surfaces

- [ ] `SYS-01` Continue playing when leaving the app or locking the phone.
- [ ] `SYS-02` Control playback through Android's media notification or lock screen; Android determines which media controls appear.
- [ ] `SYS-03` Return to the app from the system media notification.
- [ ] `SYS-04` Respond to audio-focus changes and pause when headphones are disconnected rather than unexpectedly playing through the speaker.
