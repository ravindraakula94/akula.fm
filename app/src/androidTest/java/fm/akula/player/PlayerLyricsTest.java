package fm.akula.player;

import static org.junit.Assert.*;

import android.app.Dialog;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class PlayerLyricsTest {
    @Test public void refreshKeepsReadingPositionAndReturningToArtKeepsTheSleeve() {
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            app.onActivity(activity -> {
                Ui ui = new Ui(activity);
                ImageView art = ui.cover(18);
                Drawable sleeve = art.getDrawable();
                PlayerBar.CoverPanel panel = new PlayerBar.CoverPanel(ui, art, ui.dp(300), () -> {});
                LinearLayout body = ui.col();
                body.addView(panel.modes);
                body.addView(art, ui.dp(180), ui.dp(180));
                body.addView(panel.reader, Ui.MATCH, ui.dp(140));
                String lines = String.join("\n", Collections.nCopies(40, "Original test line."));
                panel.bind("one", new AutoLyrics.Text(lines, "Test source"));
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.GONE, panel.reader.getVisibility());
                panel.lyricsMode.performClick();
                assertEquals(lines, panel.verse.getText().toString());
                assertEquals("Test source", panel.source.getText().toString());
                int width = ui.dp(300);
                body.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                body.layout(0, 0, width, body.getMeasuredHeight());
                panel.reader.scrollTo(0, ui.dp(70));
                assertTrue(panel.reader.getScrollY() > 0);
                int position = panel.reader.getScrollY();
                panel.bind("one", new AutoLyrics.Text(lines, "Test source"));
                assertTrue(panel.lyricsMode.isSelected());
                assertEquals(position, panel.reader.getScrollY());
                panel.bind("one", new AutoLyrics.Text(lines, "Updated source"));
                assertTrue(panel.lyricsMode.isSelected());
                assertEquals(position, panel.reader.getScrollY());
                assertEquals("Updated source", panel.source.getText().toString());
                panel.artMode.performClick();
                panel.bind("one", new AutoLyrics.Text(lines, "Updated source"));
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.VISIBLE, art.getVisibility());
                assertSame(sleeve, art.getDrawable());
            });
        }
    }

    @Test public void skipDuringClickAndUnavailableResultsCannotShowOldWords() {
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            app.onActivity(activity -> {
                Ui ui = new Ui(activity);
                AtomicReference<Runnable> refresh = new AtomicReference<>(() -> {});
                PlayerBar.CoverPanel panel = new PlayerBar.CoverPanel(ui, ui.cover(18), ui.dp(300),
                        () -> refresh.get().run());
                AutoLyrics.Text first = new AutoLyrics.Text("First fixture", "First source");
                AutoLyrics.Text second = new AutoLyrics.Text("Second fixture", "Second source");
                panel.bind("one", first);
                assertEquals(View.VISIBLE, panel.modes.getVisibility());
                refresh.set(() -> panel.bind("two", second));
                panel.lyricsMode.performClick();
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.GONE, panel.reader.getVisibility());
                panel.lyricsMode.performClick();
                assertTrue(panel.lyricsMode.isSelected());
                assertEquals(second.body(), panel.verse.getText().toString());
                refresh.set(() -> {});
                panel.bind("one", first);
                assertTrue(panel.artMode.isSelected());
                panel.lyricsMode.performClick();
                panel.bind("one", null);
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.GONE, panel.reader.getVisibility());
                assertEquals(View.GONE, panel.modes.getVisibility());
                assertEquals("", panel.verse.getText().toString());
                assertEquals("", panel.source.getText().toString());
                panel.bind("two", new AutoLyrics.Text(" \n ", "Test source"));
                assertEquals(View.GONE, panel.modes.getVisibility());
                panel.bind("two", second);
                panel.lyricsMode.performClick();
                panel.bind(null, null);
                assertEquals(View.GONE, panel.modes.getVisibility());
                assertEquals(View.GONE, panel.reader.getVisibility());
            });
        }
    }

    @Test public void nowPlayingSongDetailsOpensWithoutClosingSheetOrStoppingPlayback() throws Exception {
        Instrumentation instr = InstrumentationRegistry.getInstrumentation();
        Context ctx = instr.getTargetContext();
        UiDevice device = UiDevice.getInstance(instr);
        Uri song = publishAudio(instr, ctx);
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            int[] savedRepeat = {Player.REPEAT_MODE_OFF};
            boolean[] restoreRepeat = {false};
            try {
                // Wait for MediaStore scan and MediaController connection.
                AtomicReference<Track> loaded = new AtomicReference<>();
                long deadline = SystemClock.elapsedRealtime() + 15_000;
                while (SystemClock.elapsedRealtime() < deadline) {
                    AtomicBoolean ready = new AtomicBoolean();
                    app.onActivity(activity -> {
                        Track t = activity.trackFor(song.toString());
                        MediaController controller = field(activity.player, "controller");
                        if (t != null && controller != null && controller.isConnected()) {
                            loaded.set(t);
                            savedRepeat[0] = controller.getRepeatMode();
                            restoreRepeat[0] = true;
                            controller.setRepeatMode(Player.REPEAT_MODE_ALL);
                            activity.player.play(Collections.singletonList(t), t);
                            ready.set(true);
                        }
                    });
                    if (ready.get()) break;
                    SystemClock.sleep(100);
                }
                assertNotNull("Library track or player controller did not become ready", loaded.get());

                // Wait for playback to start.
                deadline = SystemClock.elapsedRealtime() + 10_000;
                AtomicBoolean playing = new AtomicBoolean();
                while (SystemClock.elapsedRealtime() < deadline) {
                    app.onActivity(activity -> {
                        MediaController controller = field(activity.player, "controller");
                        if (controller != null && controller.isPlaying()) playing.set(true);
                    });
                    if (playing.get()) break;
                    SystemClock.sleep(100);
                }
                assertTrue("Track did not start playing", playing.get());

                // Open expanded Now Playing sheet via mini-player.
                UiObject2 mini = device.wait(Until.findObject(By.desc("Now playing")), 5000);
                assertNotNull("Mini-player not found", mini);
                mini.click();

                // Verify Song details button is visible, enabled, and clickable in header.
                UiObject2 detailsBtn = device.wait(Until.findObject(By.desc("Song details")), 5000);
                assertNotNull("Song details button not visible in Now Playing header", detailsBtn);
                assertTrue("Song details button should be enabled", detailsBtn.isEnabled());
                app.onActivity(activity -> {
                    ImageButton btn = field(activity.player, "details");
                    assertNotNull(btn);
                    assertEquals(View.VISIBLE, btn.getVisibility());
                    assertTrue(btn.isEnabled());
                });

                // Tap Song details -> Song details dialog opens while Now Playing stays open and playing.
                detailsBtn.click();
                UiObject2 detailsHeader = device.wait(Until.findObject(By.text("SONG DETAILS")), 5000);
                assertNotNull("Song details dialog did not open", detailsHeader);

                app.onActivity(activity -> {
                    Dialog nowPlaying = field(activity.player, "dialog");
                    MediaController controller = field(activity.player, "controller");
                    assertNotNull("Now Playing dialog should remain open", nowPlaying);
                    assertTrue("Now Playing dialog should still be showing", nowPlaying.isShowing());
                    assertNotNull(controller);
                    assertTrue("Playback should not stop when opening Song details",
                            controller.isPlaying() || controller.getPlayWhenReady());
                });

                // Dismiss Song details -> Now Playing is still open and playing.
                UiObject2 closeDetails = device.wait(Until.findObject(By.text("Close")), 5000);
                assertNotNull("Close button on Song details dialog not found", closeDetails);
                closeDetails.click();
                assertNotNull("Now Playing should remain visible after closing Song details",
                        device.wait(Until.findObject(By.desc("Close now playing")), 5000));
                app.onActivity(activity -> {
                    MediaController controller = field(activity.player, "controller");
                    assertNotNull(controller);
                    assertTrue("Playback should still be active after closing Song details",
                            controller.isPlaying() || controller.getPlayWhenReady());
                });
            } finally {
                app.onActivity(activity -> {
                    MediaController controller = field(activity.player, "controller");
                    if (controller != null && controller.isConnected()) {
                        if (restoreRepeat[0]) controller.setRepeatMode(savedRepeat[0]);
                        controller.stop();
                        controller.clearMediaItems();
                    }
                });
            }
        } finally {
            ctx.getContentResolver().delete(song, null, null);
        }
    }

    private static Uri publishAudio(Instrumentation instr, Context ctx) throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "AkulaNowPlaying" + UUID.randomUUID().toString().substring(0, 8) + ".m4a");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/AkulaTest/");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri download = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        assertNotNull(download);
        boolean published = false;
        try {
            try (InputStream in = instr.getContext().getAssets().open("audio/pulse.m4a");
                 OutputStream out = ctx.getContentResolver().openOutputStream(download)) {
                assertNotNull(out);
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            assertEquals(1, ctx.getContentResolver().update(download, v, null, null));
            published = true;
            return ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentUris.parseId(download));
        } finally {
            if (!published) ctx.getContentResolver().delete(download, null, null);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Missing field " + name, e);
        }
    }
}
