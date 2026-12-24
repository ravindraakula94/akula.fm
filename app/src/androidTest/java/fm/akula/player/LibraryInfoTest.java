package fm.akula.player;

import static org.junit.Assert.*;
import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class LibraryInfoTest {
    private static Context context() { return InstrumentationRegistry.getInstrumentation().getTargetContext(); }

    @Test public void browsesCompilationsAndSeparateCreditsWithoutInventingArtistsOrAlbums() {
        List<Track> tracks = new ArrayList<>();
        Map<String,Library.Info> credits = new HashMap<>();
        add(tracks, credits, "Earth, Wind & Fire; Guest  Voice; guest\u00a0voice", " Night   Light ", "Various Artists", false);
        add(tracks, credits, "Guest Voice feat. Sol", "night light", "", true);
        add(tracks, credits, "Sol", "Night Light", "Sol", false);
        add(tracks, credits, "<UNKNOWN>", "Folder audio", "Album Artist Only", false);
        add(tracks, credits, "  Unknown artist ", "Unknown album", "", false);
        int confirmedCount = tracks.size();
        add(tracks, credits, "Unverified Singer", "Night Light", "Various Artists", false);
        Library.Scan localOnly = new Library.Scan(tracks, Collections.emptyMap(), "", credits);
        assertTrue("Local artist tags are not confirmed credits", Library.groups(localOnly, true).isEmpty());
        assertTrue("Local album tags are not confirmed releases", Library.groups(localOnly, false).isEmpty());

        Map<String,Library.Info> mixed = new HashMap<>(credits);
        for (int i = 0; i < confirmedCount; i++) {
            Track track = tracks.get(i);
            Library.Info info = localOnly.info(track);
            mixed.put(track.uri().toString(), new Library.Info(info.source(), info.artists(), info.albumArtist(),
                    info.compilation(), "itunes:" + (70000 + i), ""));
        }
        Library.Scan scan = new Library.Scan(tracks, Collections.emptyMap(), "", mixed);
        List<Library.Group> artists = Library.groups(scan, true), albums = Library.groups(scan, false);
        assertEquals(3, artists.size());
        assertEquals("Earth, Wind & Fire", artists.get(0).name());
        assertEquals(Collections.singletonList(tracks.get(0)), artists.get(0).tracks());
        assertEquals("Guest Voice", artists.get(1).name());
        assertEquals(Arrays.asList(tracks.get(0), tracks.get(1)), artists.get(1).tracks());
        assertEquals("Sol", artists.get(2).name());
        assertEquals(Arrays.asList(tracks.get(1), tracks.get(2)), artists.get(2).tracks());
        assertEquals(2, albums.size());
        assertEquals("Sol", albums.get(0).credit());
        assertEquals(Collections.singletonList(tracks.get(2)), albums.get(0).tracks());
        assertEquals("Various Artists", albums.get(1).credit());
        assertEquals(Arrays.asList(tracks.get(0), tracks.get(1)), albums.get(1).tracks());
        assertNotEquals(albums.get(0).key(), albums.get(1).key());
    }

    private static void add(List<Track> tracks, Map<String,Library.Info> credits, String artist, String album,
                            String owner, boolean compilation) {
        Uri uri = Uri.parse("content://library.fixture/" + tracks.size());
        Track t = new Track(uri, "Track " + tracks.size(), artist, album, 1000);
        tracks.add(t);
        credits.put(uri.toString(), Library.local(Library.defaultSource(t), artist, owner, compilation));
    }

    @Test public void usesEmbeddedTagsAndRejectsAnUntaggedMediaStoreFolderAlbum() throws Exception {
        File file = new File(context().getFilesDir(), "library-fixture-" + UUID.randomUUID() + ".mp3");
        try {
            writeTaggedAudio(file);
            Uri uri = Uri.fromFile(file);
            Library.Tags tags = Library.embedded(context().getContentResolver(), uri,
                    new Library.Source(uri.toString(), file.length(), 0, ""), new CancellationSignal());
            assertEquals("Embedded title", tags.title());
            assertEquals("Guest artist", tags.artist());
            assertEquals("Tag Folder", tags.album());
            assertEquals("Release artist", tags.albumArtist());
            assertTrue(tags.duration() > 0);
            Library.Tags guessed = new Library.Tags("filename", "<unknown>", "Tag Folder", "", false, 0);
            boolean folderAlbum = Library.folderAlbum("Music/tag  folder/", guessed.album());
            assertTrue(folderAlbum);
            assertEquals("Tag Folder", Library.merge(guessed, tags, folderAlbum).album());
            assertEquals("", Library.merge(guessed, new Library.Tags("", "", "", "", false, 0), folderAlbum).album());
        } finally { if (file.exists()) assertTrue(file.delete()); }
    }

    @Test public void savedTagsOutliveTheProcessButNotAChangedDeletedOrDamagedFile() throws Exception {
        File file = new File(context().getCacheDir(), "tags-" + UUID.randomUUID());
        Library.Source song = new Library.Source("file:primary:Music/a.opus", 10, 20, "1:1:1");
        Library.Source edited = new Library.Source(song.key(), 11, 21, "1:1:2");
        Library.Source kept = new Library.Source("file:primary:Music/b.mp3", 30, 40, "2:2:2");
        Library.Source odd = new Library.Source("file:primary:Music/c.mp3", 50, 60, "3:3:3");
        Library.Tags tags = new Library.Tags("\u0c05\u0c32 \ud83c\udfb5", "Singer", "Album", "Owner", true, 210_000);
        Library.Tags none = new Library.Tags("", "", "", "", false, 0);
        try {
            TagCache first = new TagCache();
            first.open(file);
            first.put(song, tags);
            first.put(kept, none);
            first.put(odd, new Library.Tags("x".repeat(70_000), "", "", "", false, 0));
            first.save();

            TagCache second = new TagCache();
            second.open(file);
            assertEquals(tags, second.get(song));
            assertEquals(none, second.get(kept));
            assertNull(second.get(edited));
            assertNull(second.get(odd));
            second.retain(Collections.singleton(kept));
            second.save();

            TagCache third = new TagCache();
            third.open(file);
            assertNull("A deleted song's tags were kept", third.get(song));
            assertEquals(none, third.get(kept));

            byte[] saved = Files.readAllBytes(file.toPath());
            Files.write(file.toPath(), Arrays.copyOf(saved, saved.length - 1));
            TagCache damaged = new TagCache();
            damaged.open(file);
            assertNull(damaged.get(kept));
        } finally { file.delete(); }
    }

    private static void writeTaggedAudio(File file) throws IOException {
        ByteArrayOutputStream frames = new ByteArrayOutputStream();
        DataOutputStream tags = new DataOutputStream(frames);
        String[][] fields = {{"TIT2","Embedded title"}, {"TPE1","Guest artist"}, {"TALB","Tag Folder"}, {"TPE2","Release artist"}};
        for (String[] field : fields) {
            byte[] value = field[1].getBytes(StandardCharsets.ISO_8859_1);
            tags.writeBytes(field[0]); tags.writeInt(value.length + 1); tags.writeShort(0);
            tags.writeByte(0); tags.write(value);
        }
        try (DataInputStream sample = new DataInputStream(InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("audio/pulse.mp3")); DataOutputStream out = new DataOutputStream(new FileOutputStream(file))) {
            byte[] header = new byte[10]; sample.readFully(header);
            assertEquals("ID3", new String(header, 0, 3, StandardCharsets.US_ASCII));
            int oldSize = 0;
            for (int i = 6; i < 10; i++) oldSize = (oldSize << 7) | (header[i] & 127);
            sample.readFully(new byte[oldSize]);
            out.writeBytes("ID3"); out.writeByte(3); out.writeShort(0);
            for (int shift = 21; shift >= 0; shift -= 7) out.writeByte((frames.size() >>> shift) & 127);
            frames.writeTo(out);
            byte[] buffer = new byte[4096]; int n;
            while ((n = sample.read(buffer)) != -1) out.write(buffer, 0, n);
        }
    }

    @Test public void correctionSurvivesIndexingPreservesAliasesAndRejectsReplacement() throws Exception {
        String file = "file:test-volume:" + UUID.randomUUID();
        Uri doc = Uri.parse("content://com.android.externalstorage.documents/document/fixture");
        Uri media = Uri.parse("content://media/external_primary/audio/media/999");
        Track before = new Track(doc, "uncertain.mp3", "", "", 45_000);
        Track indexed = new Track(media, "uncertain", "", "", 45_000);
        Library.Scan unindexed = single(before, file, 1000, "120000", doc);
        Library.Scan indexedScan = single(indexed, file, 1000, "7:1:2", doc);
        TrackCredits store = new TrackCredits(context());
        String id = "ad0efba7-4e8d-4ec3-9204-4137aac78760", group = "12c75ad3-1769-4c80-b751-f80f52cc7ba6";
        try {
            Track source = store.apply(unindexed).tracks().get(0);
            store.save(source, new RecordingMatcher.Match(id, "Verified", "Artist A & Band, Inc.", Arrays.asList("Artist A","Band, Inc."),
                    "The Album", "Various Artists", group, 46_000));
            TrackCredits reopened = new TrackCredits(context());
            Library.Scan corrected = reopened.apply(indexedScan);
            assertEquals(1, corrected.tracks().size());
            Track shown = corrected.tracks().get(0);
            assertSame(shown, corrected.byUri().get(media.toString()));
            assertSame(shown, corrected.byUri().get(doc.toString()));
            assertEquals(media.toString(), shown.item().mediaId);
            assertEquals(45_000, shown.duration());
            assertEquals("Verified", shown.title());
            assertEquals("uncertain", indexed.title());
            assertEquals(id, reopened.recordingId(shown));
            assertEquals("Artist A", Library.groups(corrected, true).get(0).name());
            assertEquals("Band, Inc.", Library.groups(corrected, true).get(1).name());
            assertEquals("Various Artists", Library.groups(corrected, false).get(0).credit());
            assertEquals(group, corrected.info(shown).releaseGroupId());
            Library.Scan replaced = reopened.apply(single(indexed, file, 1001, "7:1:3", doc));
            assertEquals("uncertain", replaced.tracks().get(0).title());
            assertEquals("", reopened.recordingId(replaced.tracks().get(0)));
            try { reopened.clear(shown); fail("A stale selection should not clear the new file's choice"); }
            catch (IOException expected) { assertNotNull(expected.getMessage()); }
            reopened.clear(reopened.apply(indexedScan).tracks().get(0));
            assertEquals("uncertain", new TrackCredits(context()).apply(indexedScan).tracks().get(0).title());
        } finally { context().getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE).edit().remove(file).commit(); }
    }

    @Test public void manualEditsAppearInGroupsBlockAutomaticLookupSurviveRestampAndCanReset() throws Exception {
        String key = "file:test-volume:manual-" + UUID.randomUUID() + ".mp3";
        Uri uri = Uri.parse("content://media/external_primary/audio/media/888");
        Track raw = new Track(uri, "Raw Title", "", "", 180_000);
        Library.Source before = new Library.Source(key, 2000, 120, "1:1:1");
        Library.Source after = new Library.Source(key, 2400, 130, "1:1:2");
        Library.Scan scanBefore = single(raw, key, before.bytes(), before.revision(), uri);
        Library.Scan scanAfter = new Library.Scan(Collections.singletonList(raw),
                Collections.singletonMap(uri.toString(), raw), "",
                Collections.singletonMap(uri.toString(), Library.local(after, "", "", false)));
        TrackCredits store = new TrackCredits(context());
        try {
            Track shown = store.apply(scanBefore).tracks().get(0);
            try { store.saveManual(shown, "  ", "", ""); fail("Empty manual edit should be rejected"); }
            catch (IOException expected) { assertNotNull(expected.getMessage()); }

            store.saveManual(shown, "Custom Song", "Singer A, Singer B & singer a", "Custom Album");
            Library.Scan edited = store.apply(scanBefore);
            Track updated = edited.tracks().get(0);
            assertEquals("Custom Song", updated.title());
            assertEquals("Singer A, Singer B & singer a", updated.artist());
            assertEquals("Custom Album", updated.album());
            String manualId = store.recordingId(updated);
            assertTrue(manualId.startsWith("manual:"));
            TrackCredits.State st = store.state(updated);
            assertNotNull(st);
            assertTrue(st.hasOverride());
            assertEquals(TrackCredits.ORIGIN_MANUAL_EDIT, st.origin());
            assertFalse(st.manualSkip());
            assertFalse(store.automaticAllowed(raw, scanBefore.info(raw)));

            List<Library.Group> artists = Library.groups(edited, true), albums = Library.groups(edited, false);
            assertEquals(2, artists.size());
            assertEquals("Singer A", artists.get(0).name());
            assertEquals("Singer B", artists.get(1).name());
            assertEquals(1, albums.size());
            assertEquals("Custom Album", albums.get(0).name());

            // Blank title falls back to raw track title and changes synthetic ID so lyrics stamp refreshes.
            store.saveManual(updated, "", "Solo Artist", "");
            Track second = store.apply(scanBefore).tracks().get(0);
            assertEquals("Raw Title", second.title());
            assertEquals("Solo Artist", second.artist());
            assertNotEquals(manualId, store.recordingId(second));

            // Manual edit survives restamp when only file bytes change.
            store.restamp(before, after);
            Library.Scan afterRestamp = new TrackCredits(context()).apply(scanAfter);
            assertEquals("Solo Artist", afterRestamp.tracks().get(0).artist());

            // clear() switches to file tags and keeps automatic lookup disabled.
            TrackCredits fresh = new TrackCredits(context());
            Track restampedTrack = fresh.apply(scanAfter).tracks().get(0);
            fresh.clear(restampedTrack);
            Track skipped = fresh.apply(scanAfter).tracks().get(0);
            assertEquals("Raw Title", skipped.title());
            assertTrue(fresh.state(skipped).manualSkip());
            assertFalse(fresh.automaticAllowed(raw, scanAfter.info(raw)));

            // resetToAutomatic() clears manualSkip and allows automatic lookup again.
            fresh.resetToAutomatic(skipped);
            Track reset = fresh.apply(scanAfter).tracks().get(0);
            assertFalse(fresh.state(reset).manualSkip());
            assertFalse(fresh.state(reset).hasOverride());
            assertTrue(fresh.automaticAllowed(raw, scanAfter.info(raw)));
        } finally {
            context().getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE).edit().remove(key).commit();
        }
    }

    private static Library.Scan single(Track track, String key, long bytes, String revision, Uri alias) {
        Map<String,Track> byUri = new HashMap<>();
        byUri.put(track.uri().toString(), track);
        byUri.put(alias.toString(), track);
        Library.Info info = Library.local(new Library.Source(key, bytes, 120, revision), track.artist(), "", false);
        return new Library.Scan(Collections.singletonList(track), byUri, "", Collections.singletonMap(track.uri().toString(), info));
    }

    @Test public void hiddenTracksFilterAliasesPersistAndRestore() {
        String prefsName = "hidden_tracks_test_" + UUID.randomUUID();
        String hiddenKey = "file:primary:Recordings/Voice 001.m4a";
        String keptKey = "file:primary:Music/Keep.mp3";
        Uri media = Uri.parse("content://media/external_primary/audio/media/501");
        Uri doc = Uri.parse("content://com.android.externalstorage.documents/document/primary%3ARecordings%2FVoice%20001.m4a");
        Uri keepUri = Uri.parse("content://media/external_primary/audio/media/502");
        Track recording = new Track(media, "Voice 001", "", "", 12_000);
        Track safRecording = new Track(doc, "Voice 001.m4a", "", "", 12_000);
        Track kept = new Track(keepUri, "Keep", "Artist", "Album", 180_000);
        Map<String,Track> byUri = new HashMap<>();
        byUri.put(media.toString(), recording);
        byUri.put(doc.toString(), recording);
        byUri.put(keepUri.toString(), kept);
        Map<String,Library.Info> credits = new HashMap<>();
        Library.Info recInfo = Library.local(new Library.Source(hiddenKey, 4096, 100, "1"), "", "", false);
        Library.Info keepInfo = Library.local(new Library.Source(keptKey, 8192, 100, "2"), "Artist", "", false);
        credits.put(media.toString(), recInfo);
        credits.put(keepUri.toString(), keepInfo);
        Library.Scan scan = new Library.Scan(Arrays.asList(recording, kept), byUri, "", credits);
        Library.Scan folderOnly = single(safRecording, hiddenKey, 4096, "1", doc);
        try {
            HiddenTracks store = new HiddenTracks(context(), prefsName);
            assertEquals(hiddenKey, store.hide(recording, recInfo));
            assertEquals(1, store.count());
            HiddenTracks reopened = new HiddenTracks(context(), prefsName);
            Library.Scan filtered = reopened.filter(scan);
            assertEquals(1, filtered.tracks().size());
            assertEquals("Keep", filtered.tracks().get(0).title());
            assertFalse(filtered.byUri().containsKey(media.toString()));
            assertFalse(filtered.byUri().containsKey(doc.toString()));
            assertSame(kept, filtered.byUri().get(keepUri.toString()));
            assertTrue(reopened.filter(folderOnly).tracks().isEmpty());
            List<HiddenTracks.Entry> removed = reopened.entries(scan);
            assertEquals(1, removed.size());
            assertEquals("Voice 001", removed.get(0).title());
            assertEquals("Recordings/Voice 001.m4a", removed.get(0).detail());
            assertTrue(reopened.restore(hiddenKey));
            assertEquals(0, reopened.count());
            assertEquals(2, reopened.filter(scan).tracks().size());
            reopened.hide(recording, recInfo);
            reopened.hide(kept, keepInfo);
            assertEquals(2, reopened.restoreAll());
            assertEquals(0, reopened.count());
        } finally {
            context().getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit();
        }
    }
}
