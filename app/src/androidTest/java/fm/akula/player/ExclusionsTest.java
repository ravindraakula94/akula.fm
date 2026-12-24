package fm.akula.player;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.MediaStore;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.Direction;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Test;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;

public class ExclusionsTest {
    private static final BySelector FOLDERS_DIALOG = By.clazz("android.widget.ScrollView")
            .hasDescendant(By.textStartsWith("Music and Downloads are read automatically"));
    private static final BySelector CHOICES = By.clazz("android.widget.ScrollView").hasDescendant(By.checkable(true));
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();
    private final UiDevice device = UiDevice.getInstance(instr);

    @Test public void foldersCoverSubfoldersAndPatternsMatchNamePathOrTitle() {
        Exclusions.Rules folders = Exclusions.rules(Arrays.asList("primary:Music/Rec/", "primary:Music/WhatsApp Audio"),
                Collections.emptyList());
        assertTrue(folders.excludes("primary:Music/Rec/memo.m4a", "memo"));
        assertTrue(folders.excludes("primary:Music/Rec/2024/Old/memo.m4a", "memo"));
        assertTrue(folders.excludes("PRIMARY:music/REC/Memo.M4A", "Memo"));
        assertTrue(folders.excludes("primary:Music/WhatsApp Audio/AUD-001.opus", "AUD-001"));
        assertFalse(folders.excludes("primary:Music/Records/song.mp3", "song"));
        assertFalse(folders.excludes("primary:Music/Rec.mp3", "Rec"));
        assertFalse(folders.excludes("primary:Music/WhatsApp Audio Backup/AUD-001.opus", "AUD-001"));
        assertFalse(folders.excludes("1a2b-3c4d:Music/Rec/memo.m4a", "memo"));
        assertFalse(folders.excludes("", "Rec"));
        assertTrue(Exclusions.rules(Collections.singletonList("primary:"), Collections.emptyList()).excludes("primary:a/b.mp3", "b"));

        Exclusions.Rules patterns = Exclusions.rules(Collections.emptyList(), Arrays.asList(
                "*RINGTONE*", " *.amr ", "Call ????", "Music/Voice/*", "primary:Download/*.opus", "a+b (1)*", "caf\u00e9*"));
        assertTrue(patterns.excludes("primary:Notifications/My ringtone.mp3", "Bell"));
        assertTrue(patterns.excludes("", "Ringtone remix"));
        assertTrue(patterns.excludes("primary:Recordings/memo.AMR", "memo"));
        assertTrue(patterns.excludes("primary:Recordings/rec.m4a", "Call 0412"));
        assertTrue(patterns.excludes("1a2b-3c4d:Music/Voice/note.mp3", "note"));
        assertTrue(patterns.excludes("primary:Download/clip.opus", "clip"));
        assertTrue(patterns.excludes("primary:Music/A+B (1).mp3", "Song"));
        assertTrue(patterns.excludes("primary:Music/CAFE\u0301 del Mar.mp3", "Song"));
        assertFalse(patterns.excludes("primary:Recordings/rec.m4a", "Call 041"));
        assertFalse(patterns.excludes("primary:Recordings/rec.m4a", "Call 04123"));
        assertFalse(patterns.excludes("1a2b-3c4d:Download/clip.opus", "clip"));
        assertFalse(patterns.excludes("primary:Music/AAB (1).mp3", "Song"));
        assertFalse(patterns.excludes("primary:Music/memo_amr", "memo"));
        assertFalse(patterns.excludes("primary:Music/Voices/note.mp3", "note"));
        assertFalse(patterns.excludes("primary:Music/Song.mp3", "Song"));
        assertFalse(Exclusions.rules(Collections.emptyList(), Collections.singletonList("ringtone"))
                .excludes("primary:Media/my ringtone.mp3", "my ringtone"));
        String many = String.join("", Collections.nCopies(200, "a"));
        assertFalse(Exclusions.rules(Collections.emptyList(), Collections.singletonList("*a*a*a*a*a*a*a*a*b"))
                .excludes("primary:" + many + "/" + many + ".mp3", many));

        assertEquals("primary:Music/Rec/", Exclusions.folder("primary:Music/Rec/memo.m4a"));
        assertEquals("primary:", Exclusions.folder("primary:memo.m4a"));
        assertEquals("", Exclusions.folder(""));
        assertEquals("Music/Rec", Exclusions.label("primary:Music/Rec/"));
        assertEquals("1a2b-3c4d:Music", Exclusions.label("1a2b-3c4d:Music/"));
        assertEquals("Internal storage", Exclusions.label("primary:"));
    }

    @Test public void checkedFoldersCoverTheirSubfoldersAndOnlyTheTopmostAreSaved() {
        assertTrue(Exclusions.covers("primary:Music", "primary:Music/akula.fm/2024/"));
        assertTrue(Exclusions.covers("primary:Music/", "primary:Music"));
        assertFalse(Exclusions.covers("primary:Music/akula.fm/", "primary:Music/"));
        assertFalse(Exclusions.covers("primary:Music/Rec/", "primary:Music/Records/"));
        assertFalse(Exclusions.covers("primary:Music/Rec", "primary:Music/Rec.mp3/"));
        assertTrue(Exclusions.covers("PRIMARY:music/rec", "primary:Music/Rec/Old/"));
        assertTrue(Exclusions.covers("primary:", "primary:Music/"));
        assertTrue(Exclusions.covers("primary:", "primary:"));
        assertFalse(Exclusions.covers("primary:", "1a2b-3c4d:Music/"));
        assertFalse(Exclusions.covers("primary:Music/", "primary:"));
        assertFalse(Exclusions.covers("", "primary:Music/"));

        assertEquals(Arrays.asList("primary:Music/Rec/", "primary:Music/Records/"), Exclusions.topmost(Arrays.asList(
                "primary:Music/Rec/2024", "primary:Music/Rec", "primary:Music/Records/", "primary:Music/Records/Live/")));
        assertEquals(Collections.singletonList("primary:Music/"), Exclusions.topmost(Arrays.asList(
                "primary:Music/", "PRIMARY:music/AKULA.fm/", "primary:MUSIC")));
        assertEquals(Arrays.asList("primary:", "1a2b-3c4d:Music/"), Exclusions.topmost(Arrays.asList(
                "primary:Music/", "primary:", "1a2b-3c4d:Music/", "primary:Download/Seal/", "")));

        List<String> listed = Arrays.asList("primary:Music/", "primary:Music/akula.fm/", "primary:Music/akula.fm/2024/",
                "primary:Music/Records/", "primary:Musical/");
        boolean[] checked = new boolean[listed.size()];
        assertEquals(-1, Exclusions.check(listed, checked, 1, true));
        assertArrayEquals(new boolean[]{false, true, true, false, false}, checked);
        assertEquals(-1, Exclusions.check(listed, checked, 0, true));
        assertArrayEquals(new boolean[]{true, true, true, true, false}, checked);
        checked[2] = false; // The dialog's list unticks a row before its listener runs.
        assertEquals(0, Exclusions.check(listed, checked, 2, false));
        assertArrayEquals(new boolean[]{true, true, true, true, false}, checked);
        checked[0] = false;
        assertEquals(-1, Exclusions.check(listed, checked, 0, false));
        assertArrayEquals(new boolean[listed.size()], checked);
        assertEquals(-1, Exclusions.check(listed, checked, 2, true));
        checked[2] = false;
        assertEquals(-1, Exclusions.check(listed, checked, 2, false));
        assertArrayEquals(new boolean[listed.size()], checked);
    }

    @Test public void savedRulesFilterSongsAndAliasesLikeRemovedRecordings() {
        String name = "exclusions_test_" + UUID.randomUUID(), hiddenName = "hidden_tracks_test_" + UUID.randomUUID();
        Uri voice = Uri.parse("content://media/external_primary/audio/media/601");
        Uri voiceDoc = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2FRec%2FVoice%20001.m4a");
        Uri keep = Uri.parse("content://media/external_primary/audio/media/603");
        List<Track> tracks = Arrays.asList(new Track(voice, "Voice 001", "", "", 12_000),
                new Track(Uri.parse("content://media/external_primary/audio/media/602"), "Bell", "", "", 3_000),
                new Track(keep, "Keep", "Artist", "Album", 180_000),
                new Track(Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload%2FChime.amr"),
                        "Chime.amr", "", "", 2_000));
        String[] keys = {"file:primary:Music/Rec/Voice 001.m4a", "file:primary:Notifications/Bell.ogg",
                "file:primary:Music/Records/Keep.mp3", "file:primary:Download/Chime.amr"};
        Map<String,Track> byUri = new HashMap<>();
        Map<String,Library.Info> credits = new HashMap<>();
        for (int i = 0; i < tracks.size(); i++) {
            Track t = tracks.get(i);
            byUri.put(t.uri().toString(), t);
            credits.put(t.uri().toString(), Library.local(new Library.Source(keys[i], 1000 + i, 100, "1"), t.artist(), "", false));
        }
        byUri.put(voiceDoc.toString(), tracks.get(0));
        Library.Scan raw = new Library.Scan(tracks, byUri, "Folder note", credits);
        try {
            Exclusions store = new Exclusions(ctx, name);
            assertSame(raw, store.filter(raw));
            assertEquals(0, store.excluded());
            assertTrue(store.setFolders(Arrays.asList("primary:Music/Rec", "primary:Old/Gone/", "PRIMARY:music/rec/")));
            assertFalse(store.setFolders(Arrays.asList("primary:Old/Gone", "primary:Music/Rec/2024/", "primary:Music/Rec/")));
            assertTrue(store.addPattern("  *.AMR "));
            assertFalse(store.addPattern("*.amr"));
            assertFalse(store.addPattern("   "));
            assertTrue(store.addPattern("bell"));

            Exclusions reopened = new Exclusions(ctx, name);
            assertEquals(Arrays.asList("primary:Music/Rec/", "primary:Old/Gone/"), reopened.folders());
            assertEquals(Arrays.asList("*.AMR", "bell"), reopened.patterns());
            Library.Scan filtered = reopened.filter(raw);
            assertEquals(Collections.singletonList(tracks.get(2)), filtered.tracks());
            assertEquals(3, reopened.excluded());
            assertEquals("Folder note", filtered.warning());
            assertFalse(filtered.byUri().containsKey(voiceDoc.toString()));
            assertSame(tracks.get(2), filtered.byUri().get(keep.toString()));
            HiddenTracks hidden = new HiddenTracks(ctx, hiddenName);
            for (Track t : Arrays.asList(tracks.get(0), tracks.get(1), tracks.get(3))) hidden.hide(t, raw.info(t));
            Library.Scan removed = hidden.filter(raw);
            assertEquals(removed.tracks(), filtered.tracks());
            assertEquals(removed.byUri(), filtered.byUri());
            assertEquals(removed.credits(), filtered.credits());

            assertEquals(Arrays.asList(new Exclusions.Folder("primary:Download/", "Download", 1, false),
                    new Exclusions.Folder("primary:Music/Rec/", "Music/Rec", 1, true),
                    new Exclusions.Folder("primary:Music/Records/", "Music/Records", 1, false),
                    new Exclusions.Folder("primary:Notifications/", "Notifications", 1, false),
                    new Exclusions.Folder("primary:Old/Gone/", "Old/Gone", 0, true)), reopened.choices(raw));

            assertTrue(reopened.removePattern("bell"));
            assertFalse(reopened.removePattern("bell"));
            assertTrue(reopened.setFolders(Collections.emptyList()));
            Library.Scan restored = reopened.filter(raw);
            assertEquals(tracks.subList(0, 3), restored.tracks());
            assertEquals(1, reopened.excluded());
            assertSame(tracks.get(0), restored.byUri().get(voiceDoc.toString()));
        } finally {
            ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
            ctx.getSharedPreferences(hiddenName, Context.MODE_PRIVATE).edit().clear().commit();
        }
    }

    @Test public void mediaStoreSongsInExcludedFoldersOrMatchingPatternsLeaveTheScan() throws Exception {
        grantAudio();
        String id = "AkulaEx" + UUID.randomUUID().toString().substring(0, 8);
        String folder = "Download/AkulaTest/" + id + "/", sibling = "Download/AkulaTest/" + id + "x/";
        String name = "exclusions_test_" + UUID.randomUUID(), hiddenName = "hidden_tracks_test_" + UUID.randomUUID();
        String a = "primary:" + folder + id + "A.wav", b = "primary:" + folder + "Sub/" + id + "B.wav";
        String c = "primary:" + sibling + id + "C.wav", ring = "primary:" + sibling + id + "Ring.wav";
        List<Uri> files = new ArrayList<>();
        try {
            files.add(publishWave(folder, id + "A"));
            files.add(publishWave(folder + "Sub/", id + "B"));
            files.add(publishWave(sibling, id + "C"));
            files.add(publishWave(sibling, id + "Ring"));
            Library.Scan raw = Library.read(ctx.getContentResolver(), true, null, new CancellationSignal());
            assertEquals("", raw.warning());
            Map<String,Track> mine = new HashMap<>();
            for (Track t : raw.tracks()) {
                String path = Exclusions.path(t, raw.info(t));
                if (path.contains(id)) mine.put(path, t);
            }
            assertEquals(new HashSet<>(Arrays.asList(a, b, c, ring)), mine.keySet());

            Exclusions store = new Exclusions(ctx, name);
            assertTrue(store.setFolders(Collections.singletonList("primary:" + folder)));
            assertTrue(store.addPattern(sibling + "*r?NG.WAV"));
            Library.Scan filtered = store.filter(raw);
            Set<Track> dropped = new HashSet<>(raw.tracks());
            dropped.removeAll(filtered.tracks());
            assertEquals(new HashSet<>(Arrays.asList(mine.get(a), mine.get(b), mine.get(ring))), dropped);
            assertEquals(3, store.excluded());
            assertSame(mine.get(c), filtered.byUri().get(mine.get(c).uri().toString()));
            for (Track t : dropped) assertFalse(filtered.byUri().containsKey(t.uri().toString()));
            HiddenTracks hidden = new HiddenTracks(ctx, hiddenName);
            for (Track t : dropped) hidden.hide(t, raw.info(t));
            Library.Scan removed = hidden.filter(raw);
            assertEquals(removed.tracks(), filtered.tracks());
            assertEquals(removed.byUri(), filtered.byUri());

            List<Exclusions.Folder> choices = store.choices(raw);
            assertTrue(choices.contains(new Exclusions.Folder("primary:" + folder, "Download/AkulaTest/" + id, 1, true)));
            assertTrue(choices.contains(new Exclusions.Folder("primary:" + folder + "Sub/", folder + "Sub", 1, true)));
            assertTrue(choices.contains(new Exclusions.Folder("primary:" + sibling, "Download/AkulaTest/" + id + "x", 2, false)));
        } finally {
            for (Uri uri : files) ctx.getContentResolver().delete(uri, null, null);
            ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
            ctx.getSharedPreferences(hiddenName, Context.MODE_PRIVATE).edit().clear().commit();
        }
    }

    @Test public void excludedFolderChosenInFoldersLeavesLibraryUntilUnchecked() throws Exception {
        grantAudio();
        clearSettings();
        String title = "AkulaExFolder" + UUID.randomUUID().toString().substring(0, 8);
        String folder = "Download/AkulaTest/" + title + "/";
        BySelector row = By.desc("More options for " + title), subRow = By.desc("More options for " + title + "Sub");
        String choice = "Download/AkulaTest/" + title + "  \u00b7  1 song", subChoice = folder + "Sub  \u00b7  1 song";
        List<Uri> files = new ArrayList<>();
        try {
            files.add(publishWave(folder, title));
            files.add(publishWave(folder + "Sub/", title + "Sub"));
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                find(By.clazz("android.widget.EditText")).setText(title);
                find(row);
                find(subRow);
                find(By.desc("Folders")).click();
                scrollTo(FOLDERS_DIALOG, By.text("Excluded folders")).click();
                scrollTo(CHOICES, By.text(choice)).click();
                scrollTo(CHOICES, By.text(subChoice).checked(true)).click();
                device.waitForIdle();
                assertTrue("Subfolder unchecked while its folder is checked", device.hasObject(By.text(subChoice).checked(true)));
                find(By.text("Save")).click();
                // The card hides the songs as well, so wait until Library is back.
                find(By.desc("Folders"));
                await("Songs in the excluded folder still appear in Library", () -> !device.hasObject(row) && !device.hasObject(subRow));
                assertEquals(Collections.singletonList("primary:" + folder), new Exclusions(ctx).folders());
                find(By.desc("Folders")).click();
                scrollTo(FOLDERS_DIALOG, By.text("Excluded folders (1)")).click();
                scrollTo(CHOICES, By.text(subChoice).checked(true));
                scrollTo(CHOICES, By.text(choice).checked(true)).click();
                scrollTo(CHOICES, By.text(subChoice).checked(false));
                find(By.text("Save")).click();
                find(row);
                find(subRow);
                assertTrue(new Exclusions(ctx).folders().isEmpty());
            }
        } finally {
            for (Uri uri : files) ctx.getContentResolver().delete(uri, null, null);
            clearSettings();
        }
    }

    @Test public void exclusionPatternCountsSongsWhileTypingAndHidesThem() throws Exception {
        grantAudio();
        clearSettings();
        String title = "AkulaExPattern" + UUID.randomUUID().toString().substring(0, 8);
        String pattern = title.toLowerCase(Locale.ROOT) + ".w?v";
        BySelector row = By.desc("More options for " + title);
        Uri song = publishWave("Download/AkulaTest/", title);
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.clazz("android.widget.EditText")).setText(title);
            find(row);
            find(By.desc("Folders")).click();
            scrollTo(FOLDERS_DIALOG, By.text("Exclusion patterns")).click();
            find(By.text("No patterns yet."));
            find(By.textStartsWith("Use * for any text")).getParent().findObject(By.clazz("android.widget.EditText")).setText(pattern);
            find(By.text("Excludes 1 song"));
            find(By.text("Add")).click();
            find(By.text(pattern));
            find(By.text("Close")).click();
            await("Song matching the pattern still appears in Library", () -> !device.hasObject(row));
            assertEquals(Collections.singletonList(pattern), new Exclusions(ctx).patterns());
            find(By.desc("Folders")).click();
            scrollTo(FOLDERS_DIALOG, By.text("Exclusion patterns (1)")).click();
            find(By.desc("Remove " + pattern)).click();
            find(By.text("No patterns yet."));
            find(By.text("Close")).click();
            find(row);
            assertTrue(new Exclusions(ctx).patterns().isEmpty());
        } finally {
            ctx.getContentResolver().delete(song, null, null);
            clearSettings();
        }
    }

    private void grantAudio() {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
    }
    private void clearSettings() {
        ctx.getSharedPreferences(Exclusions.PREFS, Context.MODE_PRIVATE).edit().clear().commit();
    }
    private UiObject2 find(BySelector selector) {
        UiObject2 object = device.wait(Until.findObject(selector), 10000);
        assertNotNull("Not visible: " + selector, object);
        return object;
    }
    /** The pills sit low in the scrolling Folders dialog and folder rows may sit above or below the view, so scroll both ways. */
    private UiObject2 scrollTo(BySelector container, BySelector selector) {
        UiObject2 found = device.wait(Until.findObject(selector), 5000);
        UiObject2 list = found != null ? null : device.findObject(container);
        for (Direction way : new Direction[]{Direction.DOWN, Direction.UP})
            for (boolean more = true; found == null && list != null && more; found = device.findObject(selector))
                more = list.scroll(way, 0.8f);
        assertNotNull("Not visible: " + selector, found);
        return found;
    }
    private void await(String description, Callable<Boolean> condition) throws Exception {
        long end = SystemClock.elapsedRealtime() + 15_000;
        do {
            if (condition.call()) return;
            SystemClock.sleep(80);
        } while (SystemClock.elapsedRealtime() < end);
        fail(description);
    }
    private Uri publishWave(String folder, String title) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, title + ".wav");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        assertNotNull(uri);
        boolean published = false;
        try {
            int bytes = 8_000 * 2 * 3;
            ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
            header.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + bytes)
                    .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short)1)
                    .putShort((short)1).putInt(8000).putInt(16000).putShort((short)2).putShort((short)16)
                    .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes);
            try (OutputStream out = ctx.getContentResolver().openOutputStream(uri)) {
                assertNotNull(out);
                out.write(header.array());
                out.write(new byte[bytes]);
            }
            v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            assertEquals(1, ctx.getContentResolver().update(uri, v, null, null));
            published = true;
            return uri;
        } finally { if (!published) ctx.getContentResolver().delete(uri, null, null); }
    }
}
