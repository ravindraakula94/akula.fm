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
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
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
            find(By.text("Refresh"));
            download = publishWave(title);
            find(By.desc("More options for " + title)).click();
            find(By.text("+ New playlist")).click();
            find(By.clazz("android.widget.EditText")).setText(name);
            find(By.res("android", "button1")).click();
            find(By.text("Playlists")).click();
            find(By.text(name)).click();
            find(By.text(title)).click();
            await("Foreground media notification missing", () -> notificationController() != null);
            transport = notificationController();
            final MediaController control = transport;
            await("Playlist didn't start playing", () -> playing(control));
            find(By.desc("Now playing")).click();
            UiObject2 shuffle = find(By.textStartsWith("Shuffle "));
            String oldShuffle = shuffle.getText();
            shuffle.click();
            find(By.text(oldShuffle.equals("Shuffle off") ? "Shuffle on" : "Shuffle off"));
            UiObject2 repeat = find(By.textStartsWith("Repeat "));
            String oldRepeat = repeat.getText();
            repeat.click();
            find(By.text(oldRepeat.equals("Repeat off") ? "Repeat all" : oldRepeat.equals("Repeat all") ? "Repeat one" : "Repeat off"));
            find(By.res("android", "button1")).click();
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
    @Test public void pastedVideoHandsCanonicalUrlToAnotherAppThroughSharesheet() {
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.text("Discover")).click();
            find(By.clazz("android.widget.EditText")).setText("https://youtu.be/abc12345_-X?si=example");
            find(By.text("Search")).click();
            find(By.text("https://www.youtube.com/watch?v=abc12345_-X"));
            find(By.text(Pattern.compile("Share link", Pattern.CASE_INSENSITIVE))).click();
            find(By.text("Akula test receiver")).click();
            find(By.text("text/plain\nhttps://www.youtube.com/watch?v=abc12345_-X"));
            device.pressBack();
        }
    }
    @Test public void selectedDownloadFolderResolvesBeforeAndAfterMediaIndexing() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String title = "AkulaFolder" + UUID.randomUUID().toString().substring(0, 8);
        Uri download = publishWave(title);
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.text("Folders")).click();
            find(By.res("android", "button1")).click();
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
            find(By.text("Folders")).click();
            find(By.text(Pattern.compile("Remove folder", Pattern.CASE_INSENSITIVE))).click();
        } finally { ctx.getContentResolver().delete(download, null, null); }
    }
    @Test public void searchWithoutAKeyOpensTheEncodedYouTubeQuery() throws Exception {
        Assume.assumeTrue(ctx.getSharedPreferences("discover", Context.MODE_PRIVATE).getString("apiKey", "").isEmpty());
        AtomicReference<Uri> opened = new AtomicReference<>();
        Instrumentation.ActivityMonitor browser = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (!Intent.ACTION_VIEW.equals(intent.getAction())) return null;
                opened.set(intent.getData());
                return new Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null);
            }
        };
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            find(By.text("Discover")).click();
            find(By.clazz("android.widget.EditText")).setText("piano & drums");
            instr.addMonitor(browser);
            try {
                find(By.text("Search")).click();
                await("YouTube search did not open", () -> opened.get() != null);
                assertEquals("https", opened.get().getScheme());
                assertEquals("www.youtube.com", opened.get().getHost());
                assertEquals("/results", opened.get().getPath());
                assertEquals("piano & drums", opened.get().getQueryParameter("search_query"));
            } finally { instr.removeMonitor(browser); }
        }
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
