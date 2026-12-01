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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Test;
import org.junit.Assume;
import org.json.JSONObject;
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
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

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
            find(By.desc("Refresh"));
            download = publishWave(title);
            find(By.desc("More options for " + title)).click();
            find(By.text("+ New playlist")).click();
            find(By.clazz("android.widget.EditText")).setText(name);
            find(By.text("Create")).click();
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
    @Test public void pastedLinkIsRejectedWhileSearchResultsOpenTheirCanonicalWatchUrl() throws Exception {
        String id = "abc12345_-X";
        AtomicInteger apiCalls = new AtomicInteger();
        AtomicReference<DiscoverPage> screen = new AtomicReference<>();
        AtomicReference<LinearLayout> root = new AtomicReference<>();
        AtomicReference<Uri> opened = new AtomicReference<>();
        Instrumentation.ActivityMonitor browser = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_VIEW.equals(intent.getAction())) return null;
                opened.set(intent.getData());
                return new Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null);
            }
        };
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            try {
                activity.onActivity(a -> {
                    Ui ui = new Ui(a); LinearLayout container = ui.col();
                    YouTube api = new YouTube() {
                        @Override String postInnerTube(String query) throws java.io.IOException {
                            apiCalls.incrementAndGet();
                            if (!"piano & drums".equals(query)) throw new java.io.IOException("Searched for " + query);
                            return "{\"contents\":[{\"videoRenderer\":{\"videoId\":\"" + id + "\","
                                    + "\"title\":{\"simpleText\":\"Fixture result\"},"
                                    + "\"ownerText\":{\"simpleText\":\"Fixture channel\"}}}]}";
                        }
                    };
                    DiscoverPage page = new DiscoverPage(a, ui, api, (app, work, options) -> {
                        throw new java.io.IOException("Nothing should download.");
                    });
                    screen.set(page); root.set(container); page.build(container, ""); a.setContentView(container);
                });
                assertFalse(device.hasObject(By.text("Open YouTube")));
                find(By.clazz("android.widget.EditText")).setText("https://youtu.be/" + id + "?si=example");
                find(By.text("Search")).click();
                String rejected = "Links aren't supported. Search by song, artist or album.";
                await("Pasted link wasn't rejected", () -> onMain(() -> rejected.contentEquals(
                        String.valueOf(firstField(root.get()).getError()))));
                SystemClock.sleep(500);
                assertFalse(device.hasObject(By.text("Open YouTube")));
                assertFalse(device.hasObject(By.text("Download")));
                assertFalse(device.hasObject(By.textContains("Save audio")));
                assertEquals(0, apiCalls.get());

                find(By.clazz("android.widget.EditText")).setText("piano & drums");
                find(By.text("Search")).click();
                find(By.text("Fixture result")).click();
                UiObject2 menu = find(By.clazz("android.widget.ScrollView").hasDescendant(By.text("YOUTUBE VIDEO")));
                assertNotNull(menu.findObject(By.text("Fixture result")));
                assertNotNull(menu.findObject(By.text("Fixture channel")));
                assertNotNull(menu.findObject(By.text("Download")));
                assertFalse(device.hasObject(By.text("Share link")));
                assertFalse(device.hasObject(By.text("Copy link")));
                instr.addMonitor(browser);
                try {
                    menu.findObject(By.text("Open YouTube")).click();
                    await("YouTube did not open", () -> opened.get() != null);
                    assertEquals("https://www.youtube.com/watch?v=" + id, opened.get().toString());
                } finally { instr.removeMonitor(browser); }
                assertEquals(1, apiCalls.get());
            } finally { activity.onActivity(a -> { if (screen.get() != null) screen.get().close(); }); }
        }
    }
    private static android.widget.EditText firstField(android.view.View view) {
        if (view instanceof android.widget.EditText field) return field;
        if (view instanceof android.view.ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.EditText field = firstField(group.getChildAt(i));
                if (field != null) return field;
            }
        return null;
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
    @Test public void discoverIsReadyWithoutApiKeySetup() {
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.text("Discover")).click();
            find(By.clazz("android.widget.EditText"));
            find(By.text(ctx.getString(R.string.discover_ready)));
            assertFalse(device.hasObject(By.text("Set up YouTube search")));
            assertFalse(device.hasObject(By.desc("Manage YouTube API key")));
            activity.recreate();
            find(By.text(ctx.getString(R.string.discover_ready)));
            assertFalse(device.hasObject(By.text("Set up YouTube search")));
        }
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
            File module = new File(plugins, "test/yt_dlp_plugins/extractor");
            Files.createDirectories(module.toPath());
            for (String asset : new String[]{"watch/replay.py", "audio/pulse.m4a"}) {
                try (InputStream in = instr.getContext().getAssets().open(asset)) {
                    Files.copy(in, new File(module, new File(asset).getName()).toPath());
                }
            }
            File high = new File(module, "pulse.m4a"), low = new File(module, "low.m4a");
            runFixtureFfmpeg(fixture, "-i", high.getAbsolutePath(), "-c:a", "aac", "-b:a", "48k", low.getAbsolutePath());
            assertFalse(Arrays.equals(aacSamples(high), aacSamples(low)));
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
                    DiscoverPage page = new DiscoverPage(a, ui, api, (app, work, options) -> {
                        downloads.incrementAndGet();
                        if (!watch.equals(options.get(options.size() - 1)))
                            throw new java.io.IOException("Did not receive the selected video's canonical URL.");
                        // Replay only HTTP responses. The normal watch URL, extractor, format selection and save all run.
                        List<String> replay = new ArrayList<>(Arrays.asList("--plugin-dirs", plugins.getAbsolutePath()));
                        replay.addAll(options);
                        DownloaderRuntime.run(app, work, replay);
                    });
                    screen.set(page); page.build(container, ""); a.setContentView(container);
                    list.set((ListView) container.getChildAt(container.getChildCount() - 1));
                });
                find(By.clazz("android.widget.EditText")).setText("piano & drums");
                find(By.text("Search")).click();
                find(By.text("Fixture result"));
                await("Returned thumbnail was not decoded and bound to the row", () -> onMain(() -> {
                    LinearLayout row = (LinearLayout) list.get().getChildAt(0);
                    return row != null && ((ImageView) row.getChildAt(0)).getScaleType() == ImageView.ScaleType.CENTER_CROP;
                }));
                find(By.clazz("android.widget.EditText")).setText("a different search");
                find(By.text("Fixture result")).click();
                find(By.text("Open YouTube"));
                find(By.text("Download")).click();
                UiObject2 result = device.wait(Until.findObject(By.text(Pattern.compile("(Saved |Save failed:).*"))), 120000);
                assertNotNull("File download did not finish", result);
                assertEquals(1, apiCalls.get());
                assertEquals(1, downloads.get());
                String status = result.getText();
                assertTrue(status, status.startsWith("Saved ") && status.endsWith(" to Music/akula.fm"));
                String name = status.substring(6, status.length() - " to Music/akula.fm".length());
                Uri media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                try (Cursor c = ctx.getContentResolver().query(media, new String[]{"_id", "_size"},
                        "relative_path=? AND _display_name=?", new String[]{AudioDownload.DIRECTORY, name}, null)) {
                    assertNotNull(c); assertTrue(c.moveToFirst());
                    saved = ContentUris.withAppendedId(media, c.getLong(0));
                    assertTrue(c.getLong(1) > 0);
                }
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
            } finally { activity.onActivity(a -> { if (screen.get() != null) screen.get().close(); }); }
        } finally {
            if (saved != null) ctx.getContentResolver().delete(saved, null, null);
            AudioDownload.clean(fixture.toPath());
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
