package fm.akula.player;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.ContentValues;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.Direction;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Test;
import org.junit.Assume;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public class DeviceTest {
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();
    private final UiDevice device = UiDevice.getInstance(instr);

    private <T> T onMain(Callable<T> work) throws Exception {
        FutureTask<T> result = new FutureTask<>(work);
        instr.runOnMainSync(result);
        return result.get();
    }
    private void await(String description, Callable<Boolean> condition) throws Exception {
        long end = SystemClock.elapsedRealtime() + 15_000;
        do {
            if (condition.call()) return;
            SystemClock.sleep(80);
        } while (SystemClock.elapsedRealtime() < end);
        fail(description);
    }
    private UiObject2 find(BySelector selector) {
        UiObject2 object = device.wait(Until.findObject(selector), 10000);
        assertNotNull("Not visible: " + selector, object);
        return object;
    }
    private static void copy(InputStream in, OutputStream out) throws java.io.IOException {
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
    }
    private void runFixtureFfmpeg(File work, String... args) throws Exception {
        File log = new File(work, "fixture.log");
        List<String> command = new ArrayList<>(Arrays.asList(
                new File(ctx.getApplicationInfo().nativeLibraryDir, "libffmpeg.so").getAbsolutePath(),
                "-nostdin", "-loglevel", "error"));
        command.addAll(Arrays.asList(args));
        Process ffmpeg = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start();
        try {
            assertTrue("Timed out preparing media fixture", ffmpeg.waitFor(20, TimeUnit.SECONDS));
            assertEquals(new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8), 0, ffmpeg.exitValue());
        } finally { ffmpeg.destroy(); }
    }
    private static byte[] aacSamples(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        MediaExtractor stream = new MediaExtractor();
        try {
            stream.setDataSource(file.getAbsolutePath());
            assertEquals(1, stream.getTrackCount());
            assertEquals("audio/mp4a-latm", stream.getTrackFormat(0).getString(MediaFormat.KEY_MIME));
            stream.selectTrack(0);
            int packets = 0;
            while (stream.getSampleSize() >= 0) {
                ByteBuffer packet = ByteBuffer.allocate(Math.toIntExact(stream.getSampleSize()));
                assertEquals(packet.capacity(), stream.readSampleData(packet, 0));
                digest.update(packet.array());
                packets++;
                if (!stream.advance()) break;
            }
            assertTrue("No encoded AAC packets", packets > 0);
            return digest.digest();
        } finally { stream.release(); }
    }
    @Test public void sourceBuiltToolsTranscodePcmWhenThereIsNoCopyMapping() throws Exception {
        File work = Files.createTempDirectory(ctx.getCacheDir().toPath(), "pcm-conversion-").toFile();
        try {
            File pcm = new File(work, "original.wav");
            try (InputStream in = instr.getContext().getAssets().open("audio/pulse.wav")) {
                Files.copy(in, pcm.toPath());
            }
            File container = new File(work, "pcm.mkv");
            runFixtureFfmpeg(work, "-i", pcm.getAbsolutePath(), "-map", "0:a:0", "-c:a", "copy", container.getAbsolutePath());
            JSONObject info = new JSONObject().put("id", "pcm").put("title", "pcm")
                    .put("extractor", "generic").put("extractor_key", "Generic")
                    .put("webpage_url", "https://example.invalid/pcm").put("url", Uri.fromFile(container).toString())
                    .put("ext", "mkv").put("vcodec", "none").put("acodec", "pcm_s16le");
            File metadata = new File(work, "fixture.json");
            Files.write(metadata.toPath(), info.toString().getBytes(StandardCharsets.UTF_8));
            List<String> options = new ArrayList<>(AudioDownload.audioOptions());
            // The local source is a test fixture, not an accepted URL in the application.
            options.addAll(Arrays.asList("--enable-file-urls", "--load-info-json", metadata.getAbsolutePath(),
                    "--no-simulate", "--extract-audio", "--audio-format", "best", "--output",
                    new File(work, "converted.%(ext)s").getAbsolutePath()));
            DownloaderRuntime.run(ctx, work, options);
            File mp3 = new File(work, "converted.mp3");
            MediaExtractor stream = new MediaExtractor();
            try {
                stream.setDataSource(mp3.getAbsolutePath());
                assertEquals(1, stream.getTrackCount());
                assertEquals("audio/mpeg", stream.getTrackFormat(0).getString(MediaFormat.KEY_MIME));
            } finally { stream.release(); }
            ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
            try { assertDecodes(player, Uri.fromFile(mp3), "source-built MP3 conversion"); }
            finally { onMain(() -> { player.release(); return null; }); }
        } finally { AudioDownload.clean(work.toPath()); }
    }
    @Test public void authorizedHttpsVideoSavesPlayableAudioWithoutExternalDownloader() throws Exception {
        Assume.assumeTrue("Opt in to the public CC0 network fixture with authorizedMediaSmoke=true",
                "true".equals(InstrumentationRegistry.getArguments().getString("authorizedMediaSmoke")));
        String url = "https://raw.githubusercontent.com/mdn/interactive-examples/c5005c107a373b57110db39469c1627456bc0a0e/"
                + "live-examples/media/cc0-videos/friday.mp4";
        Uri saved = null;
        try {
            String name = AudioDownload.save(ctx, URI.create(url), DownloaderRuntime::run, null).name();
            Uri media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            try (Cursor c = ctx.getContentResolver().query(media, new String[]{"_id","is_pending","_size"},
                    "relative_path=? AND _display_name=?", new String[]{AudioDownload.DIRECTORY, name}, null)) {
                assertNotNull(c); assertTrue(c.moveToFirst());
                saved = ContentUris.withAppendedId(media, c.getLong(0));
                assertEquals(0, c.getInt(1)); assertTrue(c.getLong(2) > 0);
            }
            MediaExtractor tracks = new MediaExtractor();
            try {
                tracks.setDataSource(ctx, saved, null);
                assertEquals("Expected just the original AAC audio, no video", 1, tracks.getTrackCount());
                assertEquals("audio/mp4a-latm", tracks.getTrackFormat(0).getString(MediaFormat.KEY_MIME));
            } finally { tracks.release(); }
            ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
            try { assertDecodes(player, saved, name); }
            finally { onMain(() -> { player.release(); return null; }); }
            long mediaId = ContentUris.parseId(saved);
            Library.Scan ownImports = Library.read(ctx.getContentResolver(), false, null, new CancellationSignal());
            assertTrue("Import missing from the library without broad audio access", ownImports.tracks().stream()
                    .anyMatch(t -> ContentUris.parseId(t.uri()) == mediaId));
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                find(By.text("Library")).click();
                find(By.textStartsWith("friday"));
            }
            Log.i("AkulaDeviceTest", "Imported CC0 video as playable audio: " + name);
        } finally { if (saved != null) ctx.getContentResolver().delete(saved, null, null); }
    }
    @Test public void commonFormatsProduceDecodedAudioOnDevice() throws Exception {
        ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
        try {
            for (String asset : new String[]{"pulse.mp3","pulse.m4a","pulse.aac","pulse.flac","pulse.wav","silence.opus"}) {
                File tmp = File.createTempFile("akula-format-", asset, ctx.getCacheDir());
                try {
                    try (InputStream in = instr.getContext().getAssets().open("audio/" + asset);
                         OutputStream out = new FileOutputStream(tmp)) { copy(in, out); }
                    assertDecodes(player, Uri.fromFile(tmp), asset);
                } finally { assertTrue(tmp.delete()); }
            }
        } finally { onMain(() -> { player.release(); return null; }); }
    }
    @Test public void decodesSystemOggVorbisWhereProvided() throws Exception {
        Uri base = MediaStore.Audio.Media.INTERNAL_CONTENT_URI;
        Uri vorbis = null;
        try (Cursor c = ctx.getContentResolver().query(base, new String[]{"_id"}, "mime_type=? AND duration>1000",
                new String[]{"audio/ogg"}, null)) {
            assertNotNull(c);
            while (c.moveToNext() && vorbis == null) {
                Uri uri = ContentUris.withAppendedId(base, c.getLong(0));
                try (InputStream in = ctx.getContentResolver().openInputStream(uri)) {
                    byte[] header = new byte[128];
                    if (in != null && in.read(header) > 0 && new String(header, StandardCharsets.ISO_8859_1).contains("vorbis"))
                        vorbis = uri;
                }
            }
        }
        Assume.assumeNotNull(vorbis);
        ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
        try { assertDecodes(player, vorbis, "Ogg/Vorbis"); }
        finally { onMain(() -> { player.release(); return null; }); }
    }
    private void assertDecodes(ExoPlayer player, Uri file, String name) throws Exception {
        onMain(() -> {
            player.setVolume(0);
            player.setMediaItem(MediaItem.fromUri(file));
            player.prepare();
            player.play();
            return null;
        });
        await("No decoded output from " + name, () -> onMain(() -> {
            if (player.getPlayerError() != null) throw new AssertionError(name, player.getPlayerError());
            return player.getAudioDecoderCounters() != null && player.getAudioDecoderCounters().renderedOutputBufferCount > 0
                    && player.getCurrentPosition() > 100;
        }));
        Log.i("AkulaDeviceTest", "Decoded " + name);
    }

    @Test public void downloadAppearsThenPlaylistPlaysBehindSettingsAndLockScreen() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String title = "AkulaJourney" + UUID.randomUUID().toString().substring(0, 8);
        String name = "Mix " + title;
        Uri download = null;
        MediaController transport = null;
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.desc("Folders"));
            assertFalse(device.hasObject(By.desc("Refresh")));
            download = publishWave(title);
            find(By.desc("More options for " + title)).click();
            find(By.text("Add to playlist")).click();
            find(By.text("New playlist")).click();
            find(By.clazz("android.widget.EditText")).setText(name);
            find(By.text("Create")).click();
            // The picker shows the song landing in the new playlist, then closes itself.
            assertTrue(device.wait(Until.gone(By.text("ADD TO PLAYLIST")), 10_000));
            find(By.text("Playlists")).click();
            find(By.text(name)).click();
            find(By.text(title)).click();
            await("Foreground media notification missing", () -> notificationController() != null);
            transport = notificationController();
            final MediaController control = transport;
            await("Playlist didn't start playing", () -> playing(control));
            find(By.desc("Now playing")).click();
            UiObject2 shuffle = find(By.descStartsWith("Shuffle "));
            String oldShuffle = shuffle.getContentDescription();
            shuffle.click();
            find(By.desc(oldShuffle.equals("Shuffle off") ? "Shuffle on" : "Shuffle off"));
            UiObject2 repeat = find(By.descStartsWith("Repeat "));
            String oldRepeat = repeat.getContentDescription();
            repeat.click();
            find(By.desc(oldRepeat.equals("Repeat off") ? "Repeat all" : oldRepeat.equals("Repeat all") ? "Repeat one" : "Repeat off"));
            find(By.desc("Close now playing")).click();
            ctx.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            find(By.pkg("com.android.settings").depth(0));
            assertTrue("Playback paused behind Settings", playing(control));
            device.sleep();
            await("Screen did not turn off", () -> !ctx.getSystemService(PowerManager.class).isInteractive());
            assertTrue("Playback stopped on lock", playing(control));
            SystemClock.sleep(1100);
            control.getTransportControls().pause();
            await("Lock-screen transport didn't pause", () -> control.getPlaybackState().getState() == PlaybackState.STATE_PAUSED);
            long paused = control.getPlaybackState().getPosition();
            control.getTransportControls().play();
            await("Lock-screen transport didn't resume", () -> playing(control));
            SystemClock.sleep(1200);
            control.getTransportControls().pause();
            await("Playback did not advance with the screen off", () -> control.getPlaybackState().getState() == PlaybackState.STATE_PAUSED
                    && control.getPlaybackState().getPosition() >= paused + 500);
        } finally {
            if (transport != null) transport.getTransportControls().stop();
            device.wakeUp();
            device.executeShellCommand("wm dismiss-keyguard");
            if (download != null) ctx.getContentResolver().delete(download, null, null);
            try (Playlists db = new Playlists(ctx)) {
                for (Playlists.Entry entry : db.all()) if (entry.name().equals(name)) db.delete(entry.id());
            }
        }
    }
    private boolean playing(MediaController c) {
        return c.getPlaybackState() != null && c.getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
    }
    @Test public void songMenuHasOneAddToPlaylistRowAndLeavingItsPickerChangesNothing() throws Exception {
        withSong((title, track, db) -> {
            db.add(db.create(title + " b"), track);
            db.create(title + " C");
            db.create(title + " A");
            List<Playlists.Entry> before = db.all();
            find(By.desc("More options for " + title)).click();
            find(By.text("Delete from device"));
            assertEquals(1, device.findObjects(By.textContains("Add to")).size());
            assertFalse("The song menu still lists playlists", device.hasObject(By.textStartsWith(title + " ")));
            assertFalse(device.hasObject(By.textContains("New playlist")));
            find(By.text("Add to playlist")).click();
            find(By.text(title + " C"));
            assertEquals(List.of(title + " A", title + " b", title + " C"), device.findObjects(By.textStartsWith(title + " "))
                    .stream().map(UiObject2::getText).collect(Collectors.toList()));
            find(By.desc("Close")).click();
            assertTrue(device.wait(Until.gone(By.text("ADD TO PLAYLIST")), 5000));
            openPicker(title);
            Rect heading = find(By.text("ADD TO PLAYLIST")).getVisibleBounds();
            device.click(heading.left, heading.top - 2 * heading.height() - 40);
            assertTrue("A tap outside didn't close the picker", device.wait(Until.gone(By.text("ADD TO PLAYLIST")), 5000));
            openPicker(title);
            device.pressBack();
            assertTrue(device.wait(Until.gone(By.text("ADD TO PLAYLIST")), 5000));
            assertEquals(before, db.all());
        });
    }
    @Test public void pickerTicksAPlaylistThatHasTheSongAndTakesItOutAgain() throws Exception {
        withSong((title, track, db) -> {
            long list = db.create(title + " mix");
            db.add(list, "content://gone/1");
            db.add(list, track);
            openPicker(title);
            find(By.text("2 tracks \u00b7 has this song"));
            assertRow(title + " mix, 2 tracks", "Has this song", "Take out");
            find(By.text(title + " mix")).click();
            find(By.text("1 track"));
            assertRow(title + " mix, 1 track", "Not in this playlist", "Add");
            assertEquals(List.of("content://gone/1"), db.songs(list));
            assertTrue("The picker closed", device.hasObject(By.text("ADD TO PLAYLIST")));
        });
    }
    @Test public void pickerAddsOnceToTheChosenPlaylistInAListTooLongToFit() throws Exception {
        withSong((title, track, db) -> {
            for (int i = 0; i < 200; i++) db.create(title + String.format(Locale.ROOT, " %03d", i));
            openPicker(title);
            int built = onMain(() -> WindowInspector.getGlobalWindowViews().stream().mapToInt(root -> countShown(root,
                    v -> v instanceof TextView label && label.getText().toString().startsWith(title + " "))).sum());
            assertTrue("Opening the picker built " + built + " of 200 rows", built > 0 && built < 50);
            String choice = title + " 037";
            assertNotNull("Couldn't scroll to " + choice,
                    find(By.scrollable(true)).scrollUntil(Direction.DOWN, Until.findObject(By.text(choice))));
            assertTrue("New playlist scrolled away", device.hasObject(By.text("New playlist")));
            runForMessage(() -> {
                instr.runOnMainSync(() -> {
                    View row = described(choice + ", 0 tracks");
                    row.performClick();
                    row.performClick();
                });
                find(By.text("1 track \u00b7 has this song"));
            }, "Added to " + choice);
            assertTrue(device.wait(Until.gone(By.text("ADD TO PLAYLIST")), 5000));
            assertEquals(List.of(choice), playlistsWith(track, db));
        });
    }
    @Test public void pickerShowsAnErrorWhenTheSongCannotBeSaved() throws Exception {
        withSong((title, track, db) -> {
            long list = db.create(title + " mix");
            openPicker(title);
            UiObject2 row = find(By.text(title + " mix"));
            db.delete(list);
            runForMessage(row::click, "Couldn't update " + title + " mix.");
            assertRow(title + " mix, 0 tracks", "Not in this playlist", "Add");
        });
    }
    @Test public void pickerNamesANewPlaylistThatStartsWithTheSong() throws Exception {
        withSong((title, track, db) -> {
            for (int i = 0; i < 30; i++) db.create(title + String.format(Locale.ROOT, " %02d", i));
            openPicker(title);
            find(By.text("New playlist")).click();
            assertFalse("A blank name can be created", find(By.text("Create")).isEnabled());
            find(By.hint("Playlist name")).setText("   ");
            assertFalse("A blank name can be created", find(By.text("Create")).isEnabled());
            find(By.hint("Playlist name")).setText((title + " 07").toUpperCase(Locale.ROOT));
            find(By.text("Create").enabled(true)).click();
            await("No error for a name that's taken", () -> onMain(() ->
                    "A playlist with that name already exists.".contentEquals(String.valueOf(nameField().getError()))));
            assertEquals((title + " 07").toUpperCase(Locale.ROOT), onMain(() -> nameField().getText().toString()));
            device.pressBack();
            find(By.text("New playlist"));
            assertFalse(device.hasObject(By.text("Create")));

            find(By.text("New playlist")).click();
            String name = title + " 15 b";
            find(By.hint("Playlist name")).setText("  " + name + " ");
            runForMessage(() -> {
                instr.runOnMainSync(() -> nameField().onEditorAction(EditorInfo.IME_ACTION_DONE));
                find(By.text("1 track \u00b7 has this song"));
                assertTrue("The new playlist isn't in view", device.hasObject(By.text(name)));
            }, "Added to " + name);
            assertEquals(List.of(name), playlistsWith(track, db));
        });
    }
    @Test public void pickerTreatsEveryAddressOfASongAsThatSong() throws Exception {
        withSong((title, track, db) -> {
            String older = "content://com.android.externalstorage.documents/tree/old/document/" + title;
            long both = db.create(title + " both"), none = db.create(title + " none");
            db.add(both, older);
            db.add(both, track);
            await("The library was never read", () -> onMain(() -> {
                Library.Scan scan = current.get().rawScan();
                return scan != null && scan.byUri().containsKey(track);
            }));
            // Android can still report the new song, and the scan that follows would drop the older address.
            SystemClock.sleep(2000);
            instr.runOnMainSync(() -> {
                MainActivity a = current.get();
                Library.Scan scan = a.rawScan();
                Map<String,Track> known = new HashMap<>(scan.byUri());
                known.put(older, scan.byUri().get(track));
                a.playlists.library(new Library.Scan(scan.tracks(), known, "", scan.credits()));
            });
            openPicker(title);
            find(By.text("2 tracks \u00b7 has this song"));
            find(By.text(title + " both")).click();
            await("Not every address was taken out", () -> db.songs(both).isEmpty());
            db.add(none, older);
            runForMessage(find(By.text(title + " none"))::click, "Added to " + title + " none");
            assertEquals("The song is there twice", List.of(older), db.songs(none));
        });
    }
    @Test public void stackShowsTheNewestCoversAndFollowsEveryChange() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String title = "AkulaStack" + UUID.randomUUID().toString().substring(0, 8);
        int[] colors = {Color.RED, 0, Color.GREEN, Color.BLUE, 0, Color.YELLOW};
        List<Uri> songs = new ArrayList<>();
        try (Playlists db = new Playlists(ctx)) {
            for (int i = 0; i < colors.length; i++) {
                songs.add(ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                        ContentUris.parseId(publishWave(title + " " + i))));
                if (colors[i] != 0) Artwork.remember(ctx, songs.get(i), cover(colors[i]));
            }
            Uri newest = songs.get(5);
            long list = db.create(title);
            db.add(list, "content://gone/1");
            for (int i = 0; i < 5; i++) db.add(list, songs.get(i).toString());
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                find(By.text("Playlists")).click();
                awaitStack(title, Color.BLUE, Color.GREEN, Color.RED);

                activity.onActivity(a -> a.playlists.trackOptions(a.trackFor(newest.toString()), null, null, null));
                find(By.text("Add to playlist")).click();
                find(By.text("ADD TO PLAYLIST"));
                await("The song's own cover isn't shown", () -> onMain(() -> {
                    View picture = shown(v -> v.getClass() == ImageView.class);
                    Bitmap drawn = Bitmap.createBitmap(picture.getWidth(), picture.getHeight(), Bitmap.Config.ARGB_8888);
                    picture.draw(new Canvas(drawn));
                    return picture.getAlpha() == 1 && near(Color.YELLOW, drawn);
                }));
                instr.runOnMainSync(() -> described(title + ", 6 tracks").performClick());
                assertTrue(device.wait(Until.gone(By.text("ADD TO PLAYLIST")), 10_000));
                awaitStack(title, Color.YELLOW, Color.BLUE, Color.GREEN);

                Artwork.remember(ctx, newest, cover(Color.MAGENTA));
                activity.onActivity(a -> a.player.artwork.saved(newest));
                awaitStack(title, Color.MAGENTA, Color.BLUE, Color.GREEN);

                find(By.text(title)).click();
                find(By.textContains("All playlists"));
                awaitStack(title, Color.MAGENTA, Color.BLUE, Color.GREEN);
                activity.onActivity(a -> a.playlists.removeEverywhere(List.of(newest.toString())));
                awaitStack(title, Color.BLUE, Color.GREEN, Color.RED);
                find(By.desc("More options for " + title + " 3")).click();
                find(By.text("Move up")).click();
                find(By.desc("More options for " + title + " 3")).click();
                find(By.text("Move up")).click();
                awaitStack(title, Color.GREEN, Color.BLUE, Color.RED);
                find(By.textContains("All playlists")).click();
                find(By.text("New playlist"));
                awaitStack(title, Color.GREEN, Color.BLUE, Color.RED);
            } finally { db.delete(list); }
        } finally {
            for (Uri song : songs) {
                Artwork.forget(ctx, song);
                ctx.getContentResolver().delete(song, null, null);
            }
        }
    }
    @Test public void smallCoversAreKeptForLaterLaunchesUntilTheFileChanges() throws Exception {
        Uri uri = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), 987_654_321_000L);
        File kept = new File(ctx.getCacheDir(), "stack-covers/" + UUID.nameUUIDFromBytes(uri.toString().getBytes(StandardCharsets.UTF_8)));
        StackCovers.Song song = new StackCovers.Song(uri, "first version"), changed = new StackCovers.Song(uri, "second version");
        try {
            Artwork.remember(ctx, uri, cover(Color.RED));
            assertTrue(near(Color.RED, coverIn(new StackCovers(ctx, 90), song)));
            await("No small copy was kept", kept::exists);
            Artwork.forget(ctx, uri);
            assertTrue("A later launch opened the song again", near(Color.RED, coverIn(new StackCovers(ctx, 90), song)));
            StackCovers covers = new StackCovers(ctx, 90);
            assertTrue("A changed file kept its old cover", covers.stock(coverIn(covers, changed)));
        } finally {
            Artwork.forget(ctx, uri);
            kept.delete();
        }
    }
    private Bitmap coverIn(StackCovers covers, StackCovers.Song song) throws Exception {
        AtomicReference<Bitmap> found = new AtomicReference<>();
        try {
            onMain(() -> { covers.one(song, found::set); return null; });
            await("The cover was never handed over", () -> found.get() != null);
            return found.get();
        } finally { covers.close(); }
    }
    private static Artwork.Cover cover(int color) {
        Bitmap image = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888);
        image.eraseColor(color);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 95, out));
        return new Artwork.Cover(out.toByteArray(), 160, 90);
    }
    private static boolean near(int color, Bitmap cover) {
        int seen = cover.getPixel(cover.getWidth() / 2, cover.getHeight() / 2);
        return cover.getWidth() == cover.getHeight() && Math.abs(Color.red(seen) - Color.red(color)) < 24
                && Math.abs(Color.green(seen) - Color.green(color)) < 24 && Math.abs(Color.blue(seen) - Color.blue(color)) < 24;
    }
    /** Waits until the stack beside this name shows covers in these colors, from the top down. */
    private void awaitStack(String name, int... colors) throws Exception {
        await("The stack beside " + name + " never showed the right covers", () -> onMain(() -> {
            View label = shown(v -> v instanceof TextView text && name.contentEquals(text.getText()));
            RecordStack stack = null;
            for (View v = label; v != null && stack == null; v = v.getParent() instanceof View parent ? parent : null) stack = firstView(v, RecordStack.class);
            if (stack == null || !stack.isShown() || stack.covers().size() != colors.length) return false;
            for (int i = 0; i < colors.length; i++) if (!near(colors[i], stack.covers().get(i))) return false;
            return true;
        }));
    }
    /** The first match in the newest window that has one, so a sheet comes before the page behind it. */
    private static View shown(Predicate<View> matches) {
        List<View> roots = WindowInspector.getGlobalWindowViews();
        for (int i = roots.size() - 1; i >= 0; i--) {
            View found = shown(roots.get(i), matches);
            if (found != null) return found;
        }
        return null;
    }
    private static View shown(View view, Predicate<View> matches) {
        if (!view.isShown()) return null;
        if (matches.test(view)) return view;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = shown(group.getChildAt(i), matches);
                if (found != null) return found;
            }
        return null;
    }
    private static View described(String description) {
        View view = shown(v -> v.getContentDescription() != null && description.contentEquals(v.getContentDescription()));
        assertNotNull("Nothing is described as " + description, view);
        return view;
    }
    private static EditText nameField() {
        return (EditText) shown(v -> v instanceof EditText field && "Playlist name".contentEquals(String.valueOf(field.getHint())));
    }
    private void assertRow(String description, String state, String action) throws Exception {
        onMain(() -> {
            View row = described(description);
            assertEquals(state, String.valueOf(ViewCompat.getStateDescription(row)));
            AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
            assertEquals("android.widget.Button", String.valueOf(info.getClassName()));
            assertEquals(action, info.getActionList().stream().filter(a -> a.getId() == AccessibilityNodeInfo.ACTION_CLICK)
                    .map(a -> String.valueOf(a.getLabel())).findFirst().orElse(null));
            return null;
        });
    }
    private final AtomicReference<MainActivity> current = new AtomicReference<>();
    private interface SongTest { void run(String title, String track, Playlists db) throws Exception; }
    /** Runs a test with one new song in Library, then deletes the song and every playlist named after it. */
    private void withSong(SongTest test) throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String title = "AkulaPick" + UUID.randomUUID().toString().substring(0, 8);
        Uri download = publishWave(title);
        String track = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentUris.parseId(download)).toString();
        try (Playlists db = new Playlists(ctx)) {
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                activity.onActivity(current::set);
                test.run(title, track, db);
            } finally {
                for (Playlists.Entry entry : db.all()) if (entry.name().startsWith(title)) db.delete(entry.id());
            }
        } finally { ctx.getContentResolver().delete(download, null, null); }
    }
    private void openPicker(String title) {
        find(By.desc("More options for " + title)).click();
        find(By.text("Add to playlist")).click();
        find(By.text("ADD TO PLAYLIST"));
    }
    private void runForMessage(Runnable action, String message) throws Exception {
        instr.getUiAutomation().executeAndWaitForEvent(action, event ->
                event.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
                        && event.getText().toString().contains(message), 10_000);
    }
    private static List<String> playlistsWith(String track, Playlists db) {
        return db.all().stream().filter(entry -> db.songs(entry.id()).contains(track)).map(Playlists.Entry::name)
                .collect(Collectors.toList());
    }
    @Test public void pastedLinkIsRejectedWhileRowsPreviewAndOnlyIconsDownload() throws Exception {
        YouTube.Video first = new YouTube.Video("piano", "Fixture piano", "Fixture channel", "");
        YouTube.Video second = new YouTube.Video("drums", "Fixture drums", "Fixture channel", "");
        AtomicInteger apiCalls = new AtomicInteger();
        YouTube api = new YouTube() {
            @Override List<Video> search(String query) throws java.io.IOException {
                apiCalls.incrementAndGet();
                if (!"piano & drums".equals(query)) throw new java.io.IOException("Searched for " + query);
                return Arrays.asList(first, second);
            }
        };
        List<String> downloads = new CopyOnWriteArrayList<>();
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<DiscoverPage> screen = new AtomicReference<>();
        AtomicReference<LinearLayout> root = new AtomicReference<>();
        List<Intent> opened = new CopyOnWriteArrayList<>();
        Instrumentation.ActivityMonitor browser = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_CHOOSER.equals(intent.getAction()) && !Intent.ACTION_VIEW.equals(intent.getAction())) return null;
                opened.add(intent);
                return new Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null);
            }
        };
        String name = "AkulaPreview" + UUID.randomUUID();
        Uri wave = publishWave(name);
        String previous = resetDownloads();
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            instr.addMonitor(browser);
            try {
                activity.onActivity(a -> {
                    Ui ui = new Ui(a); LinearLayout container = ui.col();
                    DiscoverPage page = new DiscoverPage(a, ui, api, (app, work, options, progress) -> {
                        downloads.add(options.get(options.size() - 1));
                        if (!release.await(30, TimeUnit.SECONDS)) throw new java.io.IOException("Timed out waiting for test.");
                        try (InputStream in = app.getContentResolver().openInputStream(wave)) {
                            Files.copy(in, work.toPath().resolve(name + ".wav"));
                        }
                    });
                    screen.set(page); root.set(container); page.build(container, ""); showDiscover(a, container);
                });
                assertFalse(device.hasObject(By.text("Open YouTube")));
                find(By.clazz("android.widget.EditText")).setText("https://youtu.be/" + first.id() + "?si=example");
                find(By.text("Search")).click();
                String rejected = "Links aren't supported. Search by song, artist or album.";
                await("Pasted link wasn't rejected", () -> onMain(() -> rejected.contentEquals(
                        String.valueOf(firstView(root.get(), EditText.class).getError()))));
                assertFalse(device.hasObject(By.text("Open YouTube")));
                assertFalse(device.hasObject(By.text("Download")));
                assertFalse(device.hasObject(By.descStartsWith("Download ")));
                assertFalse(device.hasObject(By.textContains("Save audio")));
                assertEquals(0, apiCalls.get());

                find(By.clazz("android.widget.EditText")).setText("piano & drums");
                find(By.text("Search")).click();
                find(By.desc("Open on YouTube " + first.title())).click();
                await("YouTube icon did not open the video link", () -> !opened.isEmpty());
                Intent target = opened.remove(0);
                assertEquals(Intent.ACTION_VIEW, target.getAction());
                assertEquals(first.url(), target.getDataString());
                assertNull(target.getPackage());
                assertNull(target.getComponent());
                find(By.desc("Download " + first.title()));
                assertFalse(device.hasObject(By.descStartsWith("Loading preview ")));
                assertTrue("YouTube icon started a transfer", downloads.isEmpty());

                find(By.text(second.title())).click();
                find(By.desc("Loading preview Fixture drums"));
                activity.onActivity(a -> {
                    ListView list = firstView(root.get(), ListView.class);
                    Predicate<View> spinner = v -> v instanceof ProgressBar bar && bar.isIndeterminate();
                    assertEquals(1, countShown(list, spinner));
                    assertEquals(1, countShown(list.getChildAt(1 - list.getFirstVisiblePosition()), spinner));
                });
                release.countDown();
                await("Preview did not play the fixture", () -> onMain(() -> {
                    SeekBar bar = firstView(root.get(), SeekBar.class);
                    return bar != null && bar.isEnabled() && bar.getProgress() > 0;
                }));
                find(By.desc("Pause preview Fixture drums")).click();
                find(By.desc("Preview position Fixture drums")).click();
                await("Could not seek while paused", () -> onMain(() ->
                        firstView(root.get(), SeekBar.class).getProgress() >= 450));
                awaitDrumsTime(root.get(), 45);
                int start = onMain(() -> firstView(root.get(), SeekBar.class).getProgress());
                find(By.desc("Forward 10 seconds Fixture drums")).click();
                await("Did not advance ten seconds", () -> onMain(() ->
                        Math.abs(firstView(root.get(), SeekBar.class).getProgress() - start - 111) < 3));
                awaitDrumsTime(root.get(), 55);
                find(By.desc("Back 10 seconds Fixture drums")).click();
                await("Did not move back ten seconds", () -> onMain(() ->
                        Math.abs(firstView(root.get(), SeekBar.class).getProgress() - start) < 3));
                awaitDrumsTime(root.get(), 45);
                find(By.text(first.title())).click();
                find(By.desc("Pause preview Fixture piano"));
                int paused = onMain(() -> {
                    ListView list = firstView(root.get(), ListView.class);
                    return firstView(list.getChildAt(1), SeekBar.class).getProgress();
                });
                assertEquals("Switching to piano moved the drums playhead", start, paused, 3);
                find(By.desc("Play preview Fixture drums")).click();
                find(By.desc("Pause preview Fixture drums")).click();
                find(By.desc("Play preview Fixture piano"));
                find(By.desc("Close preview Fixture piano")).click();
                int resumed = onMain(() -> firstView(root.get(), SeekBar.class).getProgress());
                assertTrue("Drums restarted at " + resumed + " instead of " + start, resumed >= start - 3);
                find(By.desc("Recent downloads")).click();
                find(By.text("No recent downloads."));
                find(By.text("Close")).click();
                find(By.desc("Download " + second.title())).click();
                find(By.desc("Saved Fixture drums"));
                find(By.desc("Close preview Fixture drums")).click();
                assertEquals("A ready preview must not transfer again", Arrays.asList(second.url(), first.url()), downloads);
                assertTrue("Discover launched an unexpected external viewer: " + opened, opened.isEmpty());
                assertEquals(1, apiCalls.get());
            } finally {
                release.countDown();
                instr.removeMonitor(browser);
                activity.onActivity(a -> { if (screen.get() != null) screen.get().close(); });
            }
        } finally {
            restoreDownloads(previous);
            ctx.getContentResolver().delete(wave, null, null);
            ctx.getContentResolver().delete(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    "relative_path=? AND _display_name LIKE ?", new String[]{AudioDownload.DIRECTORY, name + "%"});
        }
    }
    private static int countShown(View view, Predicate<View> matches) {
        if (view == null || !view.isShown()) return 0;
        int count = matches.test(view) ? 1 : 0;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) count += countShown(group.getChildAt(i), matches);
        return count;
    }
    private static boolean showsTime(View row, int seconds) {
        String time = Track.time(seconds * 1000L);
        return countShown(row, v -> v instanceof TextView label && label.getText().toString().contains(time)) > 0;
    }
    private void awaitDrumsTime(View root, int seconds) throws Exception {
        await("Expected drums near " + Track.time(seconds * 1000L) + " of 1:30", () -> onMain(() -> {
            ListView list = firstView(root, ListView.class);
            View row = list.getChildAt(1 - list.getFirstVisiblePosition());
            return showsTime(row, 90) && (showsTime(row, seconds) || showsTime(row, seconds - 1) || showsTime(row, seconds + 1));
        }));
    }
    private static int initialAudioBytes(File track, long untilUs) throws Exception {
        // In this fast-start fixture the AAC samples occupy the tail of the file.
        int prefix = Math.toIntExact(track.length());
        MediaExtractor media = new MediaExtractor();
        try {
            media.setDataSource(track.getPath());
            media.selectTrack(0);
            // AAC encoder priming can give the first packet a negative timestamp.
            while (media.getSampleSize() >= 0) {
                if (media.getSampleTime() >= untilUs) prefix -= Math.toIntExact(media.getSampleSize());
                if (!media.advance()) break;
            }
        } finally { media.release(); }
        return prefix;
    }
    @Test public void previewPlaysBeforeTransferFinishesAndSavesTheSameAudio() throws Exception {
        YouTube.Video video = new YouTube.Video("slow", "Slow recording", "", "");
        String name = "AkulaPartial" + UUID.randomUUID() + ".m4a";
        File fixture = Files.createTempDirectory(ctx.getCacheDir().toPath(), "early-play-").toFile();
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger transfers = new AtomicInteger();
        AtomicLong firstBytes = new AtomicLong();
        AtomicReference<DiscoverPage> page = new AtomicReference<>();
        AtomicReference<LinearLayout> root = new AtomicReference<>();
        String previous = resetDownloads();
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            File original = new File(fixture, "pulse.m4a"), track = new File(fixture, name);
            try (InputStream in = instr.getContext().getAssets().open("audio/pulse.m4a")) {
                Files.copy(in, original.toPath());
            }
            runFixtureFfmpeg(fixture, "-stream_loop", "5", "-i", original.getPath(), "-ac", "1",
                    "-ar", "16000", "-c:a", "aac", "-b:a", "32k", "-movflags", "+faststart", track.getPath());
            byte[] audio = Files.readAllBytes(track.toPath());
            int split = initialAudioBytes(track, 750_000);
            assertTrue("Unexpected prefix: " + split + " of " + audio.length, split > 0 && split < 8192);
            try {
                activity.onActivity(a -> {
                    Ui ui = new Ui(a);
                    YouTube search = new YouTube() {
                        @Override List<Video> search(String q) { return List.of(video); }
                    };
                    page.set(new DiscoverPage(a, ui, search, (app, work, options, progress) -> {
                        transfers.incrementAndGet();
                        File part = new File(work, name + ".part");
                        try (OutputStream out = new FileOutputStream(part)) {
                            out.write(audio, 0, split);
                            firstBytes.set(SystemClock.elapsedRealtime());
                            progress.accept(-1);
                            if (!release.await(45, TimeUnit.SECONDS)) throw new java.io.IOException("Preview stalled");
                            out.write(audio, split, audio.length - split);
                        }
                        Files.move(part.toPath(), new File(work, name).toPath());
                        progress.accept(1000);
                    }));
                    root.set(ui.col());
                    page.get().build(root.get(), "");
                    showDiscover(a, root.get());
                    page.get().search("slow");
                });
                find(By.text(video.title())).click();
                await("Playhead did not advance with sub-second audio and no transfer total", () -> onMain(() -> {
                    SeekBar bar = firstView(root.get(), SeekBar.class);
                    return bar != null && bar.getProgress() > 0;
                }));
                long startup = SystemClock.elapsedRealtime() - firstBytes.get();
                Log.i("AkulaDeviceTest", "Preview advanced " + startup + " ms after " + split + " bytes arrived");
                assertTrue("Preview startup took " + startup + " ms after first bytes", startup < 5000);
                find(By.desc("Download " + video.title())).click();
                find(By.desc("Downloading " + video.title()));
                release.countDown();
                find(By.desc("Saved " + video.title()));
                assertTrue(onMain(() -> firstView(firstView(root.get(), DownloadButton.class), ImageView.class).isShown()));
                await("Playback stopped at the temporary end of the file", () -> onMain(() ->
                        firstView(root.get(), SeekBar.class).getProgress() > 300));
                assertEquals("Saving the playing preview started another transfer", 1, transfers.get());
                try (Cursor c = ctx.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        new String[]{"_size"}, "relative_path=? AND _display_name=?",
                        new String[]{AudioDownload.DIRECTORY, name}, null)) {
                    assertNotNull(c);
                    assertTrue(c.moveToFirst());
                    assertEquals(audio.length, c.getLong(0));
                }
            } finally {
                release.countDown();
                activity.onActivity(a -> { if (page.get() != null) page.get().close(); });
            }
        } finally {
            restoreDownloads(previous);
            ctx.getContentResolver().delete(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    "relative_path=? AND _display_name=?", new String[]{AudioDownload.DIRECTORY, name});
            AudioDownload.clean(fixture.toPath());
        }
    }
    @Test public void discoverQueuesShowsRealProgressAndRetriesFromHistory() throws Exception {
        String previous = resetDownloads();
        YouTube.Video first = new YouTube.Video("one", "First transfer", "", "");
        YouTube.Video second = new YouTube.Video("two", "Second transfer", "", "");
        CountDownLatch report = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> calls = new CopyOnWriteArrayList<>();
        AtomicReference<DiscoverPage> page = new AtomicReference<>();
        AtomicReference<LinearLayout> root = new AtomicReference<>();
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            try {
                activity.onActivity(a -> {
                    Ui ui = new Ui(a);
                    YouTube search = new YouTube() {
                        @Override List<Video> search(String q) {
                            return q.equals("both") ? List.of(first, second) : List.of();
                        }
                    };
                    page.set(new DiscoverPage(a, ui, search, (app, work, options, progress) -> {
                        String url = options.get(options.size() - 1);
                        calls.add(url);
                        if (!report.await(45, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture timeout");
                        progress.accept(375);
                        if (!release.await(60, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture timeout");
                        throw new java.io.IOException("Fixture offline");
                    }));
                    root.set(ui.col());
                    page.get().build(root.get(), "");
                    showDiscover(a, root.get());
                    page.get().search("both");
                });
                find(By.text("First transfer")).click();
                find(By.desc("Loading preview First transfer"));
                find(By.desc("Download First transfer")).click();
                find(By.desc("Downloading First transfer"));
                activity.onActivity(a -> {
                    View row = firstView(root.get(), ListView.class).getChildAt(0);
                    assertEquals("One spinner for a shared preview and download", 1,
                            countShown(row, v -> v instanceof ProgressBar bar && bar.isIndeterminate()));
                    DownloadButton button = firstView(row, DownloadButton.class);
                    ProgressBar ring = firstView(button, ProgressBar.class);
                    assertTrue(ring.isShown() && !ring.isIndeterminate());
                    assertEquals(0, ring.getProgress());
                    assertFalse(firstView(button, ImageView.class).isShown());
                });
                find(By.desc("Close preview First transfer")).click();
                await("Closing the preview should move the spinner to the active download", () -> onMain(() ->
                        firstView(firstView(root.get(), DownloadButton.class), ProgressBar.class).isIndeterminate()));
                onMain(() -> {
                    DownloadButton button = firstView(root.get(), DownloadButton.class);
                    ProgressBar ring = firstView(button, ProgressBar.class);
                    assertTrue(ring.isShown() && ring.isIndeterminate());
                    assertFalse("Download arrow overlaps spinner", firstView(button, ImageView.class).isShown());
                    return null;
                });
                find(By.text("First transfer")).click();
                find(By.desc("Loading preview First transfer"));
                assertEquals(1, (int) onMain(() -> countShown(firstView(root.get(), ListView.class).getChildAt(0),
                        v -> v instanceof ProgressBar bar && bar.isIndeterminate())));
                report.countDown();
                await("Expected ring filled to 37.5%", () -> onMain(() -> {
                    DownloadButton button = firstView(root.get(), DownloadButton.class);
                    ProgressBar ring = firstView(button, ProgressBar.class);
                    return ring.isShown() && !ring.isIndeterminate() && ring.getProgressDrawable().getLevel() == 3750
                            && !firstView(button, ImageView.class).isShown();
                }));
                find(By.desc("Download Second transfer")).click();
                find(By.desc("Queued Second transfer"));
                assertEquals("A save during loading must share the preview transfer", List.of(first.url()), calls);
                assertFalse(device.hasObject(By.textContains("Downloading and extracting")));
                assertFalse(device.hasObject(By.textContains("%")));
                activity.onActivity(a -> page.get().search("other"));
                find(By.text("No videos found."));
                find(By.desc("Recent downloads")).click();
                find(By.text("Recent downloads"));
                find(By.text("Queued"));
                release.countDown();
                find(By.desc("Retry Second transfer"));
                find(By.text("Save failed: Fixture offline"));
                find(By.desc("Retry First transfer")).click();
                await("Retry did not use original result", () -> calls.size() == 3);
                assertEquals(List.of(first.url(), second.url(), first.url()), calls);
                find(By.desc("Retry First transfer"));
                find(By.text("Close")).click();
                activity.onActivity(a -> page.get().close());
                page.set(null);
                activity.recreate();
                find(By.text("Discover")).click();
                find(By.desc("Recent downloads")).click();
                find(By.desc("Retry Second transfer"));
                find(By.text("Clear finished")).click();
                find(By.text("No recent downloads."));
            } finally {
                report.countDown();
                release.countDown();
                activity.onActivity(a -> { if (page.get() != null) page.get().close(); });
            }
        } finally { restoreDownloads(previous); }
    }
    @Test public void deletedDownloadCanBePreviewedAndSavedAgain() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        YouTube.Video video = new YouTube.Video("again", "Deleted recording", "", "");
        String name = "AkulaAgain" + UUID.randomUUID() + ".m4a", where = "relative_path=? AND _display_name=?";
        String[] file = {AudioDownload.DIRECTORY, name};
        Uri media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        AtomicInteger transfers = new AtomicInteger();
        String previous = resetDownloads();
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            activity.onActivity(a -> {
                Ui ui = new Ui(a);
                YouTube search = new YouTube() {
                    @Override List<Video> search(String q) { return List.of(video); }
                };
                a.discover.close();
                a.discover = new DiscoverPage(a, ui, search, (app, work, options, progress) -> {
                    transfers.incrementAndGet();
                    try (InputStream in = instr.getContext().getAssets().open("audio/pulse.m4a")) {
                        Files.copy(in, new File(work, name).toPath());
                    }
                });
                LinearLayout root = ui.col();
                a.discover.build(root, "");
                showDiscover(a, root);
                a.discover.search("again");
            });
            find(By.desc("Download " + video.title())).click();
            find(By.desc("Saved " + video.title()));
            assertEquals(1, ctx.getContentResolver().delete(media, where, file));

            find(By.desc("Download " + video.title()));
            find(By.text(video.title())).click();
            // The fixture is short, so playback may already have finished.
            find(By.desc(Pattern.compile("(Play|Pause) preview " + video.title())));
            find(By.desc("Download " + video.title())).click();
            find(By.desc("Saved " + video.title()));
            assertEquals("The preview and the second save should share one new transfer", 2, transfers.get());
            try (Cursor c = ctx.getContentResolver().query(media, new String[]{"_id"}, where, file, null)) {
                assertEquals(1, c.getCount());
            }
        } finally {
            restoreDownloads(previous);
            ctx.getContentResolver().delete(media, where, file);
        }
    }
    private static void showDiscover(MainActivity activity, LinearLayout container) {
        // The test page replaces MainActivity's root, including its system-bar inset handler.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(container, (view, insets) -> {
            var bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()
                    | androidx.core.view.WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        activity.setContentView(container);
    }
    private String resetDownloads() {
        var prefs = ctx.getSharedPreferences(DownloadQueue.PREFS, Context.MODE_PRIVATE);
        String previous = prefs.getString("recent", null);
        prefs.edit().remove("recent").commit();
        return previous;
    }
    private void restoreDownloads(String previous) {
        ctx.getSharedPreferences(DownloadQueue.PREFS, Context.MODE_PRIVATE).edit().putString("recent", previous).commit();
    }
    private static <T extends View> T firstView(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = firstView(group.getChildAt(i), type);
                if (child != null) return child;
            }
        return null;
    }
    @Test public void songsAppearWhileTheirFilesAreReadAndARelaunchDoesNotReadThemAgain() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String title = "AkulaLoad" + UUID.randomUUID().toString().substring(0, 8);
        Uri download = publishWave(title);
        TagCache running = Library.tagCache;
        CountDownLatch release = new CountDownLatch(1);
        List<Library.Source> opened = new CopyOnWriteArrayList<>();
        try {
            Library.tagCache = coldTags(source -> {
                opened.add(source);
                try { assertTrue(release.await(45, TimeUnit.SECONDS)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            Library.Source song;
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                find(By.desc("More options for " + title)).click();
                find(By.text("Song details")).click();
                assertNull("Details opened before the file's own tags were known",
                        device.wait(Until.findObject(By.text("SONG DETAILS")), 2000));
                find(By.text("Reading local audio..."));
                find(By.desc("More options for " + title)).click();
                find(By.text("Remove from library")).click();
                release.countDown();
                song = awaitSource(activity, title);
                assertTrue("The fixture never needed its file opened", opened.contains(song));
                await("The song was removed by its media ID, which Android can give to another song",
                        () -> new HiddenTracks(ctx).restore(song.key()));
                await("Tags weren't kept for the next launch", () -> {
                    TagCache saved = new TagCache();
                    saved.open(new File(ctx.getCacheDir(), "embedded-tags"));
                    return saved.get(song) != null;
                });
            }
            opened.clear();
            Library.tagCache = coldTags(opened::add);
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                find(By.desc("More options for " + title));
                assertEquals(song, awaitSource(activity, title));
                assertFalse("The relaunch opened the same file again", opened.contains(song));
            }
        } finally {
            release.countDown();
            Library.tagCache = running;
            ctx.getContentResolver().delete(download, null, null);
        }
    }
    /** Starts without tags in memory, as a new process does, and reports each file whose tags had to be read. */
    private static TagCache coldTags(Consumer<Library.Source> opened) {
        return new TagCache() {
            @Override void put(Library.Source source, Library.Tags tags) {
                opened.accept(source);
                super.put(source, tags);
            }
        };
    }
    private Library.Source awaitSource(ActivityScenario<MainActivity> activity, String title) throws Exception {
        AtomicReference<Library.Scan> scan = new AtomicReference<>();
        await("Library didn't finish loading", () -> {
            activity.onActivity(a -> scan.set(a.rawScan()));
            return scan.get() != null;
        });
        return scan.get().info(scan.get().tracks().stream().filter(t -> t.title().startsWith(title)).findFirst().get()).source();
    }
    @Test public void selectedDownloadFolderResolvesBeforeAndAfterMediaIndexing() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String title = "AkulaFolder" + UUID.randomUUID().toString().substring(0, 8);
        Uri download = publishWave(title);
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.desc("Folders")).click();
            find(By.text("Choose folder")).click();
            find(By.text("AkulaTest")).click();
            find(By.text(Pattern.compile("Use this folder", Pattern.CASE_INSENSITIVE))).click();
            find(By.res("android", "button1")).click();
            await("Folder grant did not persist", () -> ctx.getContentResolver().getPersistedUriPermissions().stream()
                    .anyMatch(p -> p.isReadPermission() && DocumentsContract.getTreeDocumentId(p.getUri()).equals("primary:Download/AkulaTest")));
            Uri tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Download/AkulaTest");
            Library.Scan folderOnly = Library.read(ctx.getContentResolver(), false, tree, new CancellationSignal());
            assertEquals("", folderOnly.warning());
            Track file = folderOnly.tracks().stream().filter(t -> t.title().equals(title + ".wav")).findFirst().get();
            Library.Scan both = Library.read(ctx.getContentResolver(), true, tree, new CancellationSignal());
            assertEquals("", both.warning());
            assertEquals(1, both.tracks().stream().filter(t -> t.title().startsWith(title)).count());
            assertEquals("media", both.byUri().get(file.uri().toString()).uri().getAuthority());
            find(By.desc("Folders")).click();
            find(By.text(Pattern.compile("Remove folder", Pattern.CASE_INSENSITIVE))).click();
        } finally { ctx.getContentResolver().delete(download, null, null); }
    }
    @Test public void removedRecordingIsHiddenFromLibraryAndRestoredFromFolders() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        ctx.getSharedPreferences(HiddenTracks.PREFS, Context.MODE_PRIVATE).edit().clear().commit();
        String title = "AkulaHide" + UUID.randomUUID().toString().substring(0, 8);
        Uri download = publishWave(title);
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.text(title));
            find(By.desc("More options for " + title)).click();
            find(By.text("Remove from library")).click();
            await("Removed recording still appears in Library", () -> !device.hasObject(By.text(title)));
            activity.recreate();
            find(By.desc("Folders"));
            SystemClock.sleep(500);
            assertFalse("Removed recording reappeared after recreate", device.hasObject(By.text(title)));
            find(By.desc("Folders")).click();
            find(By.text("Removed recordings (1)")).click();
            find(By.text("Removed recordings"));
            find(By.text(title)).click();
            find(By.desc("More options for " + title));
            find(By.desc("Folders")).click();
            find(By.text("Removed recordings")).click();
            find(By.textContains("No removed recordings"));
            find(By.text(Pattern.compile("Close", Pattern.CASE_INSENSITIVE))).click();
        } finally {
            ctx.getContentResolver().delete(download, null, null);
            ctx.getSharedPreferences(HiddenTracks.PREFS, Context.MODE_PRIVATE).edit().clear().commit();
        }
    }
    @Test public void artistAndAlbumPagesFindMoreInDiscover() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String title = "AkulaFind" + tag, artist = "Akula Finder " + tag, album = "Akula Album " + tag;
        Uri download = publishWave(title);
        String key = null;
        try {
            TrackCredits store = new TrackCredits(ctx);
            Library.Scan raw = Library.read(ctx.getContentResolver(), true, null, new CancellationSignal());
            Track track = store.apply(raw).tracks().stream().filter(t -> t.title().startsWith(title)).findFirst().get();
            key = raw.info(track).source().key();
            store.save(track, new RecordingMatcher.Match(UUID.randomUUID().toString(), title, artist,
                    Arrays.asList(artist), album, artist, UUID.randomUUID().toString(), 90_000));
            String albumQuery = Library.groups(store.apply(raw), false).stream().filter(g -> g.name().equals(album))
                    .map(g -> (g.name() + " " + g.credit()).trim()).findFirst().get();
            try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                find(By.text("Artists")).click();
                find(By.clazz("android.widget.EditText")).setText(artist);
                find(By.clazz("android.widget.TextView").text(artist)).click();
                find(By.desc("Find more by " + artist + " in Discover")).click();
                find(By.clazz("android.widget.EditText").text(artist));
                assertNotNull(device.wait(Until.findObject(By.text("Discover").selected(true)), 10000));
                await("Find more did not start a Discover search",
                        () -> !device.hasObject(By.text(ctx.getString(R.string.discover_ready))));
                find(By.text("Library")).click();
                find(By.desc("Find more by " + artist + " in Discover"));
                find(By.text("Albums")).click();
                find(By.clazz("android.widget.EditText")).setText(album);
                find(By.clazz("android.widget.TextView").text(album)).click();
                find(By.desc("Find more from " + album + " in Discover")).click();
                find(By.clazz("android.widget.EditText").text(albumQuery));
                find(By.text("Library")).click();
                find(By.desc("Back to albums")).click();
                await("Find more stayed visible on the album list",
                        () -> !device.hasObject(By.desc("Find more from " + album + " in Discover")));
            }
        } finally {
            ctx.getContentResolver().delete(download, null, null);
            if (key != null) ctx.getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE).edit().remove(key).commit();
        }
    }
    @Test public void discoverIsReadyWithoutApiKeySetup() throws Exception {
        File code = new File(ctx.getCodeCacheDir(), "downloader");
        File installing = new File(ctx.getCodeCacheDir(), "downloader.installing");
        boolean cold = !code.exists() && !installing.exists();
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            UiObject2 discover = find(By.text("Discover"));
            if (cold) assertFalse("Library launch prepared Discover", code.exists() || installing.exists());
            discover.click();
            find(By.clazz("android.widget.EditText"));
            find(By.text(ctx.getString(R.string.discover_ready)));
            assertFalse(device.hasObject(By.text("Set up YouTube search")));
            assertFalse(device.hasObject(By.desc("Manage YouTube API key")));
            activity.recreate();
            find(By.text(ctx.getString(R.string.discover_ready)));
            assertFalse(device.hasObject(By.text("Set up YouTube search")));
            File cache = new File(code, "yt_dlp/extractor/youtube/__pycache__");
            await("Discover did not compile the YouTube extractor before a search", () -> {
                File[] files = cache.listFiles((dir, name) -> name.startsWith("_video.") && name.endsWith(".pyc"));
                return files != null && files.length > 0 && files[0].length() > 0;
            });
        }
    }
    private File watchFixture(File fixture) throws Exception {
        File module = new File(fixture, "plugins/test/yt_dlp_plugins/extractor");
        Files.createDirectories(module.toPath());
        for (String asset : new String[]{"watch/replay.py", "audio/pulse.m4a"}) {
            try (InputStream in = instr.getContext().getAssets().open(asset)) {
                Files.copy(in, new File(module, new File(asset).getName()).toPath());
            }
        }
        File high = new File(module, "pulse.m4a"), low = new File(module, "low.m4a");
        runFixtureFfmpeg(fixture, "-i", high.getAbsolutePath(), "-c:a", "aac", "-b:a", "48k", low.getAbsolutePath());
        return module;
    }
    @Test public void previewStartsTheSelectedAudioWithoutAnExtraMediaRequest() throws Exception {
        File fixture = Files.createTempDirectory(ctx.getCacheDir().toPath(), "watch-preview-").toFile();
        try {
            File module = watchFixture(fixture);
            AudioDownload.Engine replay = (app, work, options, progress) -> {
                List<String> request = new ArrayList<>(List.of("--plugin-dirs", new File(fixture, "plugins").getPath()));
                request.addAll(options);
                DownloaderRuntime.run(app, work, request, progress);
            };
            File requests = new File(module, "media-requests");
            for (int pass = 1; pass <= 2; pass++) {
                Files.deleteIfExists(requests.toPath());
                AtomicLong firstProgress = new AtomicLong();
                long start = SystemClock.elapsedRealtime();
                try (AudioDownload.Prepared audio = AudioDownload.prepare(ctx,
                        URI.create("https://www.youtube.com/watch?v=AkulaTest_0"), replay, null,
                        value -> firstProgress.compareAndSet(0, SystemClock.elapsedRealtime()), null, true)) {
                    assertArrayEquals(aacSamples(new File(module, "pulse.m4a")), aacSamples(audio.file()));
                    assertEquals(List.of("/140.m4a"), Files.readAllLines(requests.toPath()));
                    assertTrue(firstProgress.get() >= start);
                    Log.i("AkulaDeviceTest", "Offline extractor to first progress: "
                            + (firstProgress.get() - start) + " ms (pass " + pass + ")");
                }
            }
        } finally { AudioDownload.clean(fixture.toPath()); }
    }
    @Test public void searchResultDownloadsBestAudioFromItsWatchUrlInOneTap() throws Exception {
        Assume.assumeTrue("Opt in to the public thumbnail fixture with authorizedMediaSmoke=true",
                "true".equals(InstrumentationRegistry.getArguments().getString("authorizedMediaSmoke")));
        String id = "AkulaTest_0";
        String watch = "https://www.youtube.com/watch?v=" + id;
        AtomicInteger apiCalls = new AtomicInteger(), downloads = new AtomicInteger();
        File fixture = Files.createTempDirectory(ctx.getCacheDir().toPath(), "watch-formats-").toFile();
        AtomicReference<DiscoverPage> screen = new AtomicReference<>();
        AtomicReference<ListView> list = new AtomicReference<>();
        Uri saved = null;
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            File plugins = new File(fixture, "plugins");
            File module = watchFixture(fixture);
            File high = new File(module, "pulse.m4a"), low = new File(module, "low.m4a");
            assertFalse(Arrays.equals(aacSamples(high), aacSamples(low)));
            List<Integer> progress = new CopyOnWriteArrayList<>();
            String previous = resetDownloads();
            try {
                activity.onActivity(a -> {
                    Ui ui = new Ui(a); LinearLayout container = ui.col();
                    YouTube api = new YouTube() {
                        @Override String postInnerTube(String query) throws java.io.IOException {
                            apiCalls.incrementAndGet();
                            if ("piano & drums".equals(query)) {
                                return "{\"contents\":[{\"videoRenderer\":{\"videoId\":\"" + id + "\","
                                        + "\"title\":{\"runs\":[{\"text\":\"Fixture result\"}]},"
                                        + "\"ownerText\":{\"runs\":[{\"text\":\"Fixture channel\"}]},"
                                        + "\"thumbnail\":{\"thumbnails\":[{\"url\":"
                                        + "\"https://i.ytimg.com/vi/aqz-KE-bpKQ/mqdefault.jpg\",\"width\":320}]}}},"
                                        + "{\"videoRenderer\":{\"videoId\":\"abc12345_-X\","
                                        + "\"title\":{\"simpleText\":\"Another result\"},"
                                        + "\"ownerText\":{\"simpleText\":\"Fixture channel\"}}}]}";
                            }
                            throw new java.io.IOException("Download must not fetch a second search response.");
                        }
                    };
                    DiscoverPage page = new DiscoverPage(a, ui, api, (app, work, options, update) -> {
                        downloads.incrementAndGet();
                        if (!watch.equals(options.get(options.size() - 1)))
                            throw new java.io.IOException("Did not receive the selected video's canonical URL.");
                        // Replay only HTTP responses. The normal watch URL, extractor, format selection and save all run.
                        List<String> replay = new ArrayList<>(Arrays.asList("--plugin-dirs", plugins.getAbsolutePath()));
                        replay.addAll(options);
                        DownloaderRuntime.run(app, work, replay, value -> { progress.add(value); update.accept(value); });
                    });
                    screen.set(page); page.build(container, ""); showDiscover(a, container);
                    list.set((ListView) container.getChildAt(container.getChildCount() - 1));
                });
                find(By.clazz("android.widget.EditText")).setText("piano & drums");
                find(By.text("Search")).click();
                find(By.text("Fixture result"));
                await("Returned thumbnail was not decoded and bound to the row", () -> onMain(() -> {
                    ImageView image = firstView(list.get().getChildAt(0), ImageView.class);
                    return image != null && image.getScaleType() == ImageView.ScaleType.CENTER_CROP;
                }));
                find(By.clazz("android.widget.EditText")).setText("a different search");
                find(By.desc("Download Fixture result")).click();
                UiObject2 result = device.wait(Until.findObject(By.desc("Saved Fixture result")), 120000);
                assertNotNull("File download did not finish", result);
                assertEquals(1, apiCalls.get());
                assertEquals(1, downloads.get());
                find(By.desc("Recent downloads")).click();
                String name = find(By.textStartsWith("Saved: ")).getText().substring("Saved: ".length());
                find(By.text("Close")).click();
                Uri media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                try (Cursor c = ctx.getContentResolver().query(media, new String[]{"_id", "_size"},
                        "relative_path=? AND _display_name=?", new String[]{AudioDownload.DIRECTORY, name}, null)) {
                    assertNotNull(c); assertTrue(c.moveToFirst());
                    saved = ContentUris.withAppendedId(media, c.getLong(0));
                    assertTrue(c.getLong(1) > 0);
                }
                assertTrue("Missing byte progress: " + progress, progress.stream().anyMatch(v -> v > 0 && v < 1000));
                File actual = new File(fixture, "saved.m4a");
                try (InputStream in = ctx.getContentResolver().openInputStream(saved)) {
                    assertNotNull(in);
                    Files.copy(in, actual.toPath());
                }
                assertArrayEquals("Expected the original encoded samples from the higher-quality stream",
                        aacSamples(high), aacSamples(actual));
                byte[] cover;
                try (android.media.MediaMetadataRetriever metadata = new android.media.MediaMetadataRetriever()) {
                    metadata.setDataSource(actual.getAbsolutePath());
                    cover = metadata.getEmbeddedPicture();
                }
                assertNotNull("Expected the listed thumbnail inside the saved file", cover);
                android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                android.graphics.BitmapFactory.decodeByteArray(cover, 0, cover.length, bounds);
                android.graphics.Bitmap listed = onMain(() -> {
                    VideoResults rows = (VideoResults) list.get().getAdapter();
                    return rows.cached(rows.getItem(0));
                });
                assertNotNull(listed);
                assertEquals("image/jpeg", bounds.outMimeType);
                assertEquals(listed.getWidth() + "x" + listed.getHeight(), bounds.outWidth + "x" + bounds.outHeight);
                File kept = Artwork.coverFile(ctx, ContentUris.withAppendedId(
                        MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentUris.parseId(saved)));
                assertTrue("An embedded cover needs no private copy", kept == null || !kept.exists());
                ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
                try { assertDecodes(player, saved, "selected watch-result audio"); }
                finally { onMain(() -> { player.release(); return null; }); }
            } finally {
                activity.onActivity(a -> { if (screen.get() != null) screen.get().close(); });
                restoreDownloads(previous);
            }
        } finally {
            if (saved != null) ctx.getContentResolver().delete(saved, null, null);
            AudioDownload.clean(fixture.toPath());
        }
    }
    @Test public void livePublicWatchLinkPreparesAudioPreview() throws Exception {
        Assume.assumeTrue("Opt in to a real Blender Foundation YouTube preview with liveYoutubeSmoke=true",
                "true".equals(InstrumentationRegistry.getArguments().getString("liveYoutubeSmoke")));
        try (AudioDownload.Prepared audio = AudioDownload.prepare(ctx, URI.create("https://www.youtube.com/watch?v=aqz-KE-bpKQ"),
                DownloaderRuntime::run, null, ignored -> {}, null, true)) {
            ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
            try { assertDecodes(player, Uri.fromFile(audio.file()), "live public audio preview"); }
            finally { onMain(() -> { player.release(); return null; }); }
        } catch (java.io.IOException e) {
            Log.i("AkulaDeviceTest", "Live preview outcome: " + e.getMessage());
            Assume.assumeFalse("YouTube explicitly denied an unauthenticated preview on this test network",
                    "YouTube requires sign-in or verification for this video. Nothing was saved.".equals(e.getMessage()));
            throw e;
        }
    }
    @Test public void livePublicWatchLinkSavesPlayableAudioWithoutSearchKey() throws Exception {
        Assume.assumeTrue("Opt in to a real Blender Foundation YouTube download with liveYoutubeSmoke=true",
                "true".equals(InstrumentationRegistry.getArguments().getString("liveYoutubeSmoke")));
        Uri saved = null;
        try {
            AudioDownload.Saved result;
            try {
                result = AudioDownload.save(ctx, URI.create("https://www.youtube.com/watch?v=aqz-KE-bpKQ"), DownloaderRuntime::run, null);
            } catch (java.io.IOException e) {
                Log.i("AkulaDeviceTest", "Live Blender watch-link outcome: " + e.getMessage());
                Assume.assumeFalse("YouTube explicitly denied an unauthenticated download on this test network",
                        "YouTube requires sign-in or verification for this video. Nothing was saved.".equals(e.getMessage()));
                throw e;
            }
            String name = result.name();
            Log.i("AkulaDeviceTest", "Live Blender watch-link outcome: saved " + name);
            Uri media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            try (Cursor c = ctx.getContentResolver().query(media, new String[]{"_id", "_size"},
                    "relative_path=? AND _display_name=?", new String[]{AudioDownload.DIRECTORY, name}, null)) {
                assertNotNull(c); assertTrue(c.moveToFirst());
                saved = ContentUris.withAppendedId(media, c.getLong(0)); assertTrue(c.getLong(1) > 0);
            }
            MediaExtractor tracks = new MediaExtractor();
            try {
                tracks.setDataSource(ctx, saved, null);
                assertEquals(1, tracks.getTrackCount());
                assertTrue(tracks.getTrackFormat(0).getString(MediaFormat.KEY_MIME).startsWith("audio/"));
            } finally { tracks.release(); }
            ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
            try { assertDecodes(player, saved, name); }
            finally { onMain(() -> { player.release(); return null; }); }
        } finally { if (saved != null) ctx.getContentResolver().delete(saved, null, null); }
    }
    private MediaController notificationController() {
        for (StatusBarNotification entry : ctx.getSystemService(NotificationManager.class).getActiveNotifications()) {
            MediaSession.Token token = entry.getNotification().extras.getParcelable(Notification.EXTRA_MEDIA_SESSION);
            if (token != null) return new MediaController(ctx, token);
        }
        return null;
    }
    private Uri publishWave(String title) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, title + ".wav");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/AkulaTest/");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        assertNotNull(uri);
        boolean published = false;
        try {
            int bytes = 8_000 * 2 * 90;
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
