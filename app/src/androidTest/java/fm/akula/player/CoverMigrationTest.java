package fm.akula.player;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.MediaStore;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class CoverMigrationTest {
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();

    @Test public void movesSavedCoverIntoM4aKeepingCreditsAndAudio() throws Exception { moves("pulse.m4a", "audio/mp4"); }
    @Test public void movesSavedCoverIntoOpusKeepingCreditsAndAudio() throws Exception { moves("silence.opus", "audio/ogg"); }

    private void moves(String asset, String mime) throws Exception {
        Uri song = publish(asset, mime);
        Library.Source source = null;
        try {
            Library.Scan raw = scan(song);
            Track track = raw.byUri().get(song.toString());
            source = raw.info(track).source();
            TrackCredits credits = new TrackCredits(ctx);
            credits.apply(raw);
            assertTrue(credits.saveAutomatic(track, raw.info(track), new RecordingMatcher.Match("itunes:" + System.nanoTime(),
                    "Credited Cover Song", "Credited Singer", Collections.singletonList("Credited Singer"), "Credited Album", "", "",
                    track.duration())));
            byte[] audio = samples(song), jpeg = jpeg();
            Artwork.remember(ctx, song, new Artwork.Cover(jpeg, 24, 24));

            int moved = CoverMigration.migrate(ctx, Collections::emptySet);

            assertArrayEquals("Moved " + moved, jpeg, picture(song));
            assertFalse(Artwork.coverFile(ctx, song).exists());
            assertEquals("done", marks().getString(mark(song), null));
            File journal = new File(ctx.getNoBackupFilesDir(), "cover-migration");
            for (String part : new String[]{".json", ".new", ".orig"})
                assertFalse(part, new File(journal, ContentUris.parseId(song) + part).exists());
            Library.Scan read = Library.read(ctx.getContentResolver(), true, null, new CancellationSignal());
            Track rewritten = read.byUri().get(song.toString());
            assertNotEquals(source, read.info(rewritten).source());
            assertEquals(read.info(rewritten).source(), scan(song).info(rewritten).source());
            assertEquals("Credited Cover Song", new TrackCredits(ctx).apply(read).byUri().get(song.toString()).title());
            assertArrayEquals(audio, samples(song));
        } finally { cleanUp(song, source); }
    }

    @Test public void launchMovesSavedCoverOnceThePlayerConnects() throws Exception {
        Uri song = publish("pulse.m4a", "audio/mp4");
        try {
            scan(song);
            Artwork.remember(ctx, song, new Artwork.Cover(jpeg(), 24, 24));
            // Another test may already have finished this process's one run.
            Field finished = CoverMigration.class.getDeclaredField("finished");
            finished.setAccessible(true);
            instr.runOnMainSync(() -> {
                try { finished.setBoolean(null, false); } catch (IllegalAccessException e) { throw new AssertionError(e); }
            });
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                long end = SystemClock.elapsedRealtime() + 30_000;
                while (Artwork.coverFile(ctx, song).exists() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(250);
                assertFalse("The saved cover wasn't moved after launch", Artwork.coverFile(ctx, song).exists());
                assertNotNull(picture(song));
            }
        } finally { cleanUp(song, null); }
    }

    @Test public void leavesQueuedSongsForALaterRun() throws Exception {
        Uri song = publish("pulse.m4a", "audio/mp4");
        try {
            scan(song);
            Artwork.remember(ctx, song, new Artwork.Cover(jpeg(), 24, 24));
            byte[] before = sha(song);

            CoverMigration.migrate(ctx, () -> Collections.singleton(song.toString()));

            assertTrue(Artwork.coverFile(ctx, song).isFile());
            assertNull(picture(song));
            assertArrayEquals(before, sha(song));
            assertFalse(marks().contains(mark(song)));
        } finally { cleanUp(song, null); }
    }

    @Test public void rewrittenSongsKeepTheirLookupResults() throws Exception {
        SharedPreferences ledger = ctx.getSharedPreferences("auto_library_v1", Context.MODE_PRIVATE);
        File lyrics = new File(ctx.getNoBackupFilesDir(), "song-lyrics-v1");
        Set<String> ledgerBefore = new HashSet<>(ledger.getAll().keySet()), lyricsBefore = listing(lyrics);
        String uri = "content://cover.fixture/" + System.nanoTime() + "/", path = "file:primary:Music/akula.fm/Fixture" + System.nanoTime();
        Track missed = new Track(Uri.parse(uri + 1), "Silent Orbit", "Meadow", "Silicate", 207000),
                sung = new Track(Uri.parse(uri + 2), "Lantern Road", "Maren", "Northbound", 233000);
        Library.Source missedBefore = new Library.Source(path + "1.opus", 1000, 120, "4:5:6"),
                sungBefore = new Library.Source(path + "2.m4a", 2000, 120, "4:5:6"),
                missedAfter = new Library.Source(path + "1.opus", 1400, 130, "4:5:9"),
                sungAfter = new Library.Source(path + "2.m4a", 2400, 130, "4:5:9");
        AtomicInteger lookups = new AtomicInteger(), reads = new AtomicInteger();
        try {
            assertEquals("Lantern light", lookUp(missed, missedBefore, sung, sungBefore, lookups, reads));
            AutoLibrary.restamp(ctx, missed, missedBefore, missedAfter, "", missed);
            AutoLibrary.restamp(ctx, sung, sungBefore, sungAfter, "itunes:7", sung);
            assertEquals("Lantern light", lookUp(missed, missedAfter, sung, sungAfter, lookups, reads));
            assertEquals("A recent miss isn't looked up again", 1, lookups.get());
            assertEquals("Saved lyrics aren't fetched again", 1, reads.get());
        } finally {
            SharedPreferences.Editor edit = ledger.edit();
            for (String key : ledger.getAll().keySet()) if (!ledgerBefore.contains(key)) edit.remove(key);
            edit.commit();
            for (String name : listing(lyrics)) if (!lyricsBefore.contains(name)) new File(lyrics, name).delete();
        }
    }

    /** One AutoLibrary pass over a song without a recording and one with; returns the lyrics shown for {@code sung}. */
    private String lookUp(Track missed, Library.Source missedSource, Track sung, Library.Source sungSource,
                          AtomicInteger lookups, AtomicInteger reads) throws Exception {
        Map<String,Track> byUri = new HashMap<>();
        Map<String,Library.Info> infos = new HashMap<>();
        byUri.put(missed.uri().toString(), missed);
        byUri.put(sung.uri().toString(), sung);
        infos.put(missed.uri().toString(), Library.local(missedSource, missed.artist(), "", false));
        infos.put(sung.uri().toString(), new Library.Info(sungSource, Collections.singletonList(sung.artist()), "", false, "itunes:7", ""));
        Library.Scan raw = new Library.Scan(Arrays.asList(missed, sung), byUri, "", infos);
        TrackCredits credits = new TrackCredits(ctx);
        CountDownLatch done = new CountDownLatch(1);
        AutoLibrary library = new AutoLibrary(ctx, credits, () -> {}, () -> {}, warning -> { if (warning.isEmpty()) done.countDown(); },
                (track, info) -> { lookups.incrementAndGet(); return null; },
                track -> { reads.incrementAndGet(); return new AutoLyrics.Text("Lantern light", "LRCLIB"); });
        try {
            Library.Scan resolved = credits.apply(raw);
            library.submit(raw, resolved);
            assertTrue(done.await(10, TimeUnit.SECONDS));
            AutoLyrics.Text text = library.lyrics(resolved.byUri().get(sung.uri().toString()), "itunes:7");
            return text == null ? null : text.body();
        } finally { library.close(); }
    }

    private static Set<String> listing(File directory) {
        String[] names = directory.list();
        return names == null ? new HashSet<>() : new HashSet<>(Arrays.asList(names));
    }

    private Uri publish(String asset, String mime) throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "AkulaCover" + UUID.randomUUID().toString().substring(0, 8)
                + asset.substring(asset.lastIndexOf('.')));
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/AkulaTest/");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri download = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        assertNotNull(download);
        boolean published = false;
        try {
            try (InputStream in = instr.getContext().getAssets().open("audio/" + asset);
                 OutputStream out = ctx.getContentResolver().openOutputStream(download)) {
                assertNotNull(out);
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
            }
            v.clear(); v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            assertEquals(1, ctx.getContentResolver().update(download, v, null, null));
            published = true;
            return ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentUris.parseId(download));
        } finally { if (!published) ctx.getContentResolver().delete(download, null, null); }
    }

    /** The song once MediaStore has indexed it, as the migration sees it. */
    private Library.Scan scan(Uri song) {
        long end = SystemClock.elapsedRealtime() + 15_000;
        while (true) {
            Library.Scan scan = Library.media(ctx.getContentResolver(), song, new CancellationSignal());
            Track track = scan.byUri().get(song.toString());
            if (track != null && track.duration() > 0) return scan;
            if (SystemClock.elapsedRealtime() > end) throw new AssertionError("MediaStore didn't index " + song);
            SystemClock.sleep(100);
        }
    }

    private void cleanUp(Uri song, Library.Source source) {
        ctx.getContentResolver().delete(song, null, null);
        Artwork.forget(ctx, song);
        marks().edit().remove(mark(song)).commit();
        if (source != null) ctx.getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE).edit().remove(source.key()).commit();
    }

    private SharedPreferences marks() { return ctx.getSharedPreferences(CoverMigration.PREFS, Context.MODE_PRIVATE); }
    private String mark(Uri song) { return Artwork.coverDirectory(ctx).getName() + ":" + ContentUris.parseId(song); }

    private static byte[] jpeg() {
        Bitmap image = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.rgb(200, 40, 90));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, out));
        return out.toByteArray();
    }

    private byte[] picture(Uri song) throws Exception {
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(ctx, song);
            return metadata.getEmbeddedPicture();
        }
    }

    private byte[] sha(Uri song) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = ctx.getContentResolver().openInputStream(song)) {
            assertNotNull(in);
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1; ) digest.update(buffer, 0, n);
        }
        return digest.digest();
    }

    /** Hashes every encoded audio packet and its timestamp, so a rewrite that re-encodes or shifts audio is caught. */
    private byte[] samples(Uri song) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        MediaExtractor stream = new MediaExtractor();
        try {
            stream.setDataSource(ctx, song, null);
            int audio = -1;
            for (int i = 0; i < stream.getTrackCount() && audio < 0; i++)
                if (stream.getTrackFormat(i).getString(MediaFormat.KEY_MIME).startsWith("audio/")) audio = i;
            assertTrue("No audio track", audio >= 0);
            stream.selectTrack(audio);
            int packets = 0;
            while (stream.getSampleSize() >= 0) {
                ByteBuffer packet = ByteBuffer.allocate(Math.toIntExact(stream.getSampleSize()));
                assertEquals(packet.capacity(), stream.readSampleData(packet, 0));
                digest.update(packet.array());
                digest.update(ByteBuffer.allocate(Long.BYTES).putLong(stream.getSampleTime()).array());
                packets++;
                if (!stream.advance()) break;
            }
            assertTrue("No encoded audio packets", packets > 0);
            return digest.digest();
        } finally { stream.release(); }
    }
}
