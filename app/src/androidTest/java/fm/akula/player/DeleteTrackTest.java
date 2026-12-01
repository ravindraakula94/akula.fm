package fm.akula.player;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Assume;
import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public class DeleteTrackTest {
    // Shell commands split on whitespace with no quoting, so test file names have no spaces.
    private static final String DIR = "/sdcard/Download/AkulaTest/";
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();
    private final UiDevice device = UiDevice.getInstance(instr);

    @Test public void deleteFromDeviceRemovesFilePlaylistRowAndLibrarySong() throws Exception {
        grantAudio();
        String title = "AkulaDelete" + UUID.randomUUID().toString().substring(0, 8), name = "Mix " + title;
        // The test runs as the app, so the app owns this file and Android doesn't ask before deleting it.
        Uri download = publishWave(title);
        String track = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                ContentUris.parseId(download)).toString();
        try (Playlists db = new Playlists(ctx)) {
            try {
                long list = db.create(name);
                db.add(list, track);
                try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                    requestDelete(title);
                    await("Deleted file is still in MediaStore", () -> !exists(download));
                    await("Deleted song is still in the playlist", () -> !db.songs(list).contains(track));
                    await("Deleted song is still in Library", () -> !device.hasObject(By.desc("More options for " + title)));
                }
            } finally {
                if (exists(download)) ctx.getContentResolver().delete(download, null, null);
                for (Playlists.Entry entry : db.all()) if (entry.name().equals(name)) db.delete(entry.id());
            }
        }
    }
    @Test public void deleteFromDeviceAsksAndroidBeforeDeletingASongTheAppDoesNotOwn() throws Exception {
        String title = "AkulaShell" + UUID.randomUUID().toString().substring(0, 8), name = "Mix " + title;
        try (Playlists db = new Playlists(ctx)) {
            try {
                String track = shellCopy(title);
                long list = db.create(name);
                db.add(list, track);
                try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                    requestDelete(title);
                    answer(consentButton(true));
                    await("Deleted file is still in MediaStore", () -> !exists(Uri.parse(track)) && audioRow(title) == null);
                    await("Deleted file is still on the device", () -> shell("ls " + DIR + title + ".wav").isEmpty());
                    await("Deleted song is still in the playlist", () -> !db.songs(list).contains(track));
                    await("Deleted song is still in Library", () -> !device.hasObject(By.desc("More options for " + title)));
                }
            } finally { removeShellCopy(title, db, name); }
        }
    }
    @Test public void denyingAndroidsPromptKeepsTheSongFileAndPlaylistRow() throws Exception {
        String title = "AkulaKeep" + UUID.randomUUID().toString().substring(0, 8), name = "Mix " + title;
        try (Playlists db = new Playlists(ctx)) {
            try {
                String track = shellCopy(title);
                long list = db.create(name);
                db.add(list, track);
                try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
                    requestDelete(title);
                    answer(consentButton(false));
                    SystemClock.sleep(2_000); // Leave time for any wrong cleanup before checking that none happened.
                    assertTrue("Denying still removed the MediaStore row", exists(Uri.parse(track)));
                    assertFalse("Denying still deleted the file", shell("ls " + DIR + title + ".wav").isEmpty());
                    assertTrue("Denying still removed the playlist row", db.songs(list).contains(track));
                    find(By.desc("More options for " + title));
                }
            } finally { removeShellCopy(title, db, name); }
        }
    }
    @Test public void removeEverywhereDropsSongAndFolderAliasFromEveryPlaylist() {
        String file = "test-" + UUID.randomUUID() + ".db";
        String media = "content://media/external_primary/audio/media/7";
        String folder = "content://com.android.externalstorage.documents/tree/primary%3ADownload/document/primary%3ADownload%2Fa.wav";
        try (Playlists db = new Playlists(ctx, file)) {
            long a = db.create("A"), b = db.create("B");
            db.add(a, "x"); db.add(a, media); db.add(a, "y");
            db.add(b, folder); db.add(b, "z"); db.add(b, media);
            db.removeEverywhere(List.of(media, folder));
            assertEquals(List.of("x", "y"), db.songs(a));
            assertEquals(List.of("z"), db.songs(b));
            db.add(a, media); db.move(a, media, -1);
            assertEquals(List.of("x", media, "y"), db.songs(a));
        } finally { ctx.deleteDatabase(file); }
    }

    private void grantAudio() {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
    }
    /** Filters Library to the song, picks Delete from device, and confirms in the app's own dialog. */
    private void requestDelete(String title) {
        find(By.desc("Library, tab 1 of 3")).click();
        find(By.clazz("android.widget.EditText")).setText(title);
        find(By.desc("More options for " + title)).click();
        find(By.text("Delete from device")).click();
        find(By.text("Delete from device?"));
        find(By.res("android", "button1")).click();
    }
    /** Finds Allow or Deny on Android's prompt. Wording varies by version, so fall back to similar text or the dialog's button ids. */
    private UiObject2 consentButton(boolean approve) {
        UiObject2 exact = device.wait(Until.findObject(By.enabled(true)
                .text(Pattern.compile(approve ? "^Allow$" : "^Deny$", Pattern.CASE_INSENSITIVE))), 15_000);
        if (exact != null) return exact;
        Pattern yes = Pattern.compile("(?is).*\\b(allow|delete|ok)\\b.*"), no = Pattern.compile("(?is).*\\b(deny|cancel|don.?t|not)\\b.*");
        // The prompt is never the app's own UI, so skip the app's windows.
        for (UiObject2 button : device.findObjects(By.clickable(true).enabled(true).text(Pattern.compile("(?s).+")))) {
            String text = button.getText();
            if (!ctx.getPackageName().equals(button.getApplicationPackage())
                    && (approve ? yes.matcher(text).matches() && !no.matcher(text).matches() : no.matcher(text).matches())) return button;
        }
        for (UiObject2 button : device.findObjects(By.res("android", approve ? "button1" : "button2").enabled(true)))
            if (!ctx.getPackageName().equals(button.getApplicationPackage())) return button;
        return null;
    }
    private void answer(UiObject2 button) {
        assertNotNull("Android didn't ask before deleting a song the app doesn't own", button);
        String pkg = button.getApplicationPackage(), text = button.getText();
        button.click();
        assertTrue("Android's prompt didn't close", device.wait(Until.gone(By.pkg(pkg).text(text)), 10_000));
    }
    /** Copies a new song as the shell so another package owns it, like songs downloaded before a reinstall. Returns its Library uri. */
    private String shellCopy(String title) throws Exception {
        grantAudio();
        String source = "AkulaSource" + UUID.randomUUID().toString().substring(0, 8);
        Uri published = publishWave(source);
        try { shell("cp " + DIR + source + ".wav " + DIR + title + ".wav"); }
        finally { ctx.getContentResolver().delete(published, null, null); }
        Assume.assumeFalse("The shell couldn't copy a file into Download on this device", shell("ls " + DIR + title + ".wav").isEmpty());
        scan(title);
        long end = SystemClock.elapsedRealtime() + 15_000;
        Row row;
        while ((row = audioRow(title)) == null && SystemClock.elapsedRealtime() < end) SystemClock.sleep(200);
        Assume.assumeTrue("MediaStore didn't index the shell's copy on this device", row != null);
        Assume.assumeFalse("The app owns the shell's copy, so Android wouldn't ask", ctx.getPackageName().equals(row.owner()));
        return row.uri();
    }
    private void removeShellCopy(String title, Playlists db, String name) throws Exception {
        shell("rm -f " + DIR + title + ".wav");
        scan(title);
        for (Playlists.Entry entry : db.all()) if (entry.name().equals(name)) db.delete(entry.id());
    }
    /**
     * Ask MediaStore to scan the path: Android 10 doesn't index files the shell adds or removes, and later versions keep
     * the shell's new files pending, so hidden from the app, until they are scanned.
     */
    private void scan(String title) throws IOException, InterruptedException {
        String path = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "AkulaTest/" + title + ".wav").getPath();
        if (Build.VERSION.SDK_INT >= 30) {
            shell("content call --uri content://media --method scan_file --arg " + path);
            return;
        }
        CountDownLatch done = new CountDownLatch(1);
        MediaScannerConnection.scanFile(ctx, new String[]{path}, null, (scanned, uri) -> done.countDown());
        done.await(10, TimeUnit.SECONDS);
    }
    /** Reads stdout to the end, so the command has finished when this returns. */
    private String shell(String command) throws IOException { return device.executeShellCommand(command).trim(); }
    private record Row(String uri, String owner) {}
    private Row audioRow(String title) {
        String[] cols = {MediaStore.Audio.Media._ID, MediaStore.Audio.Media.VOLUME_NAME, MediaStore.Audio.Media.OWNER_PACKAGE_NAME};
        try (Cursor c = ctx.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                MediaStore.Audio.Media.DISPLAY_NAME + "=?", new String[]{title + ".wav"}, null)) {
            if (c == null || !c.moveToFirst()) return null;
            return new Row(ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(c.getString(1)), c.getLong(0)).toString(),
                    c.getString(2));
        }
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
    private boolean exists(Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, new String[]{MediaStore.MediaColumns._ID}, null, null, null)) {
            return c != null && c.getCount() > 0;
        }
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
