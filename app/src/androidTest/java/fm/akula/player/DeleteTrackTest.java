package fm.akula.player;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.MediaStore;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import org.junit.Test;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

public class DeleteTrackTest {
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();
    private final UiDevice device = UiDevice.getInstance(instr);

    @Test public void deleteFromDeviceRemovesFilePlaylistRowAndLibrarySong() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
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
                    find(By.desc("Library, tab 1 of 3")).click();
                    find(By.clazz("android.widget.EditText")).setText(title);
                    find(By.desc("More options for " + title)).click();
                    find(By.text("Delete from device")).click();
                    find(By.text("Delete from device?"));
                    find(By.res("android", "button1")).click();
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
