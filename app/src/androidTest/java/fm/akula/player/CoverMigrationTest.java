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
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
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
import java.util.concurrent.atomic.AtomicReference;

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

    @Test public void pendingChoiceSurvivesRestartAndWaitsForAllReaders() throws Exception {
        Uri song = publish("pulse.m4a", "audio/mp4");
        PlaybackFiles files = new PlaybackFiles(() -> {});
        PendingCovers edits = new PendingCovers(ctx, files);
        Library.Source source = null;
        try {
            Library.Scan raw = scan(song);
            Track track = raw.byUri().get(song.toString());
            source = raw.info(track).source();
            TrackCredits credits = new TrackCredits(ctx);
            credits.apply(raw);
            credits.saveManual(track, "Kept title", "Kept artist", "Kept album");
            PendingCovers.Target target = new PendingCovers.Target(track, raw.info(track));
            byte[] before = sha(song), audio = samples(song);
            Artwork.Cover first = new Artwork.Cover(jpeg(), 24, 24);
            Artwork.remember(ctx, song, first);
            assertEquals("Unknown player state must defer", CoverEmbedder.Status.DEFERRED,
                    edits.apply(new PendingCovers.Request(target, first), true).status());
            File old = PendingCovers.image(ctx, song);
            assertArrayEquals(first.jpeg(), Files.readAllBytes(old.toPath()));
            files.current(song);
            Artwork.Cover last = new Artwork.Cover(jpeg(Color.BLUE), 24, 24);
            assertEquals(CoverEmbedder.Status.DEFERRED, edits.apply(new PendingCovers.Request(target, last), true).status());
            assertFalse(old.exists());
            CoverMigration.migrate(ctx, Collections::emptySet);
            assertArrayEquals(last.jpeg(), Files.readAllBytes(PendingCovers.image(ctx, song).toPath()));
            assertArrayEquals(before, sha(song));

            PendingCovers restarted = new PendingCovers(ctx, files);
            restarted.recover(raw);
            restarted.drain();
            files.retain(song);
            files.retain(song);
            files.current(null);
            files.release(song);
            restarted.drain();
            assertArrayEquals("A preloaded period or closing loader still owns the file", before, sha(song));
            files.release(song);
            restarted.drain();
            assertArrayEquals(last.jpeg(), picture(song));
            assertFalse(PendingCovers.has(ctx, song));
            assertFalse(Artwork.coverFile(ctx, song).exists());
            assertArrayEquals(audio, samples(song));
            assertEquals("Kept title", new TrackCredits(ctx).apply(scan(song)).byUri().get(song.toString()).title());
        } finally {
            edits.forget(song);
            cleanUp(song, source);
        }
    }

    @Test public void changedFileIsNotOverwrittenAndSavedCoverCanBeRetried() throws Exception {
        File file = new File(ctx.getCacheDir(), UUID.randomUUID() + ".m4a");
        Uri uri = Uri.fromFile(file);
        PlaybackFiles files = new PlaybackFiles(() -> {});
        PendingCovers edits = new PendingCovers(ctx, files);
        try (InputStream in = instr.getContext().getAssets().open("audio/pulse.m4a")) {
            Files.copy(in, file.toPath());
            Track track = new Track(uri, "File", "", "", 0);
            long modified = file.lastModified();
            Library.Source source = new Library.Source(uri.toString(), file.length(), modified / 1000, Long.toString(modified));
            PendingCovers.Target target = new PendingCovers.Target(track, Library.local(source, "", "", false));
            byte[] chosen = jpeg(), original = Files.readAllBytes(file.toPath());
            files.current(uri);
            assertEquals(CoverEmbedder.Status.DEFERRED, edits.apply(new PendingCovers.Request(target,
                    new Artwork.Cover(chosen, 24, 24)), true).status());
            byte[] replacement = {3, 2, 1};
            Files.write(file.toPath(), replacement);
            files.current(null);
            edits.drain();
            assertArrayEquals(replacement, Files.readAllBytes(file.toPath()));
            assertFalse(PendingCovers.problem(ctx, uri).isEmpty());
            assertArrayEquals(chosen, Files.readAllBytes(PendingCovers.image(ctx, uri).toPath()));
            Files.write(file.toPath(), original);
            assertTrue(file.setLastModified(modified));
            edits.drain();
            assertArrayEquals("Don't retry an error on every event", original, Files.readAllBytes(file.toPath()));
            assertEquals(CoverEmbedder.Status.EMBEDDED, edits.apply(new PendingCovers.Request(target, null), true).status());
            assertArrayEquals(chosen, picture(uri));
            assertFalse(PendingCovers.has(ctx, uri));
        } finally {
            edits.forget(uri);
            file.delete();
        }
    }

    @Test public void lateAliasReaderBlocksWriteBackButIdleSongEmbedsNormally() throws Exception {
        Uri song = publish("pulse.m4a", "audio/mp4");
        try {
            Library.Scan raw = scan(song);
            Track track = raw.byUri().get(song.toString());
            Uri folder = Uri.parse("content://com.android.externalstorage.documents/tree/primary/document/primary%3Asong");
            PlaybackFiles files = new PlaybackFiles(() -> {});
            files.library(new Library.Scan(raw.tracks(), Collections.singletonMap(folder.toString(), track), ""));
            files.current(Uri.parse("content://media/external_primary/audio/media/0"));
            PendingCovers.Target target = new PendingCovers.Target(track, raw.info(track));
            Artwork.Cover chosen = new Artwork.Cover(jpeg(), 24, 24);
            byte[] before = sha(song);
            assertTrue(files.idle(song));
            files.retain(folder);
            CoverEmbedder.Outcome late = CoverEmbedder.embed(ctx, track, target.info().source(), chosen,
                    false, null, files);
            assertEquals(CoverEmbedder.Status.DEFERRED, late.status());
            assertArrayEquals(before, sha(song));
            files.release(folder);
            PendingCovers edits = new PendingCovers(ctx, files);
            assertEquals(CoverEmbedder.Status.EMBEDDED, edits.apply(new PendingCovers.Request(target, chosen), true).status());
            assertArrayEquals(chosen.jpeg(), picture(song));
            assertFalse(PendingCovers.has(ctx, song));
        } finally { cleanUp(song, null); }
    }

    @androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
    @Test public void coverSelectionLeavesActivePlaybackAdvancing() throws Exception {
        Uri song = publish("pulse.m4a", "audio/mp4");
        PlaybackFiles files = new PlaybackFiles(() -> {});
        files.current(null); // Only the real Media3 reader protects this song.
        PendingCovers edits = new PendingCovers(ctx, files);
        AtomicReference<ExoPlayer> player = new AtomicReference<>();
        CountDownLatch playing = new CountDownLatch(1);
        try {
            Library.Scan raw = scan(song);
            Track track = raw.byUri().get(song.toString());
            byte[] before = sha(song);
            Artwork.Cover chosen = new Artwork.Cover(jpeg(), 24, 24);
            instr.runOnMainSync(() -> {
                ExoPlayer p = new ExoPlayer.Builder(ctx).setMediaSourceFactory(files.sources(ctx)).build();
                player.set(p);
                p.addListener(new Player.Listener() {
                    @Override public void onIsPlayingChanged(boolean active) { if (active) playing.countDown(); }
                });
                p.setVolume(0);
                p.setMediaItem(MediaItem.fromUri(song));
                p.prepare();
                p.play();
            });
            assertTrue("Playback did not start", playing.await(10, TimeUnit.SECONDS));
            PendingCovers.Target target = new PendingCovers.Target(track, raw.info(track));
            assertEquals(CoverEmbedder.Status.DEFERRED, edits.apply(new PendingCovers.Request(target, chosen), true).status());
            assertArrayEquals(before, sha(song));
            CountDownLatch advanced = new CountDownLatch(1);
            instr.runOnMainSync(() -> {
                ExoPlayer p = player.get();
                p.createMessage((type, payload) -> advanced.countDown()).setPosition(p.getCurrentPosition() + 300).send();
            });
            assertTrue("Playback stalled after cover selection", advanced.await(5, TimeUnit.SECONDS));
        } finally {
            if (player.get() != null) instr.runOnMainSync(player.get()::release);
            edits.forget(song);
            cleanUp(song, null);
        }
    }

    @Test public void pausedPlayerShowsPrivateCoverThenEmbedsOnRelease() throws Exception {
        Uri song = publish("pulse.m4a", "audio/mp4");
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            byte[] original = sha(song), chosen = jpeg(Color.BLUE);
            AtomicReference<Track> track = new AtomicReference<>();
            long deadline = SystemClock.elapsedRealtime() + 15_000;
            while (track.get() == null && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity(a -> {
                    if (a.player.queued() != null) track.set(a.trackFor(song.toString()));
                });
                SystemClock.sleep(50);
            }
            assertNotNull(track.get());
            scenario.onActivity(a -> {
                a.player.play(Collections.singletonList(track.get()), track.get());
                a.player.pauseForPreview();
            });
            while (PlaybackFiles.LIVE.idle(song) && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
            assertFalse(PlaybackFiles.LIVE.idle(song));
            AtomicReference<CoverEmbedder.Outcome> saved = new AtomicReference<>();
            scenario.onActivity(a -> a.embedTrackCover(track.get(), new Artwork.Cover(chosen, 24, 24), saved::set));
            AtomicReference<Bitmap> displayed = new AtomicReference<>();
            while (displayed.get() == null && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity(a -> displayed.set(a.player.artwork.current()));
                SystemClock.sleep(50);
            }
            assertNotNull(saved.get());
            assertEquals(CoverEmbedder.Status.DEFERRED, saved.get().status());
            assertNotNull(displayed.get());
            assertTrue(Color.blue(displayed.get().getPixel(0, 0)) > 240);
            assertArrayEquals(original, sha(song));
            scenario.onActivity(a -> a.player.remove(song.toString()));
            deadline = SystemClock.elapsedRealtime() + 20_000;
            while (PendingCovers.has(ctx, song) && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
            assertFalse(PendingCovers.has(ctx, song));
            assertArrayEquals(chosen, picture(song));
        } finally {
            new PendingCovers(ctx, PlaybackFiles.LIVE).forget(song);
            cleanUp(song, null);
        }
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

    private static byte[] jpeg() { return jpeg(Color.rgb(200, 40, 90)); }
    private static byte[] jpeg(int color) {
        Bitmap image = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
        image.eraseColor(color);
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
