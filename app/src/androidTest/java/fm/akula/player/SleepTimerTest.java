package fm.akula.player;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.format.DateFormat;
import android.view.View;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import androidx.activity.ComponentDialog;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaController;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import org.junit.Test;

public class SleepTimerTest {
    private static final long MINUTE = SleepTimer.MINUTE, END = SleepTimer.END;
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
            SystemClock.sleep(40);
        } while (SystemClock.elapsedRealtime() < end);
        fail(description);
    }
    private UiObject2 find(BySelector selector) {
        UiObject2 object = device.wait(Until.findObject(selector), 10_000);
        assertNotNull("Not visible: " + selector, object);
        return object;
    }

    /** A song that's never opened, so its length comes from the library. A length of 0 is unknown. */
    private static MediaItem song(String title, int seconds) {
        return new MediaItem.Builder().setMediaId(title).setUri("file:///" + title).setMediaMetadata(new MediaMetadata.Builder()
                .setTitle(title).setDurationMs(seconds == 0 ? null : seconds * 1000L).build()).build();
    }
    private static MediaItem[] songs(int... seconds) {
        MediaItem[] queue = new MediaItem[seconds.length];
        for (int i = 0; i < queue.length; i++) queue[i] = song("Song " + (i + 1), seconds[i]);
        return queue;
    }
    private interface Check { void run(ExoPlayer player, SleepTimer timer); }
    /** Runs each step in its own turn, because the timer reacts to a change after the player has reported it. */
    private void queue(MediaItem[] songs, Check... steps) throws Exception {
        ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
        SleepTimer timer = new SleepTimer();
        try {
            onMain(() -> { timer.attach(player); player.setMediaItems(List.of(songs)); return null; });
            for (Check step : steps) {
                instr.waitForIdleSync();
                onMain(() -> { step.run(player, timer); return null; });
            }
        } finally { onMain(() -> { timer.detach(); player.release(); return null; }); }
    }
    private static void assertPlan(int songs, String last, long seconds, boolean cut, SleepTimer.Plan plan) {
        assertEquals(songs, plan.songs());
        assertEquals(last, plan.last() == null ? null : plan.last().mediaMetadata.title);
        assertEquals(seconds * 1000, plan.left());
        assertEquals(cut, plan.cut());
    }
    private static long[] minutes(int... minutes) { return Arrays.stream(minutes).mapToLong(m -> m < 0 ? END : m * MINUTE).toArray(); }

    @Test public void theSongPlayingWhenTheTimeIsUpIsTheLast() throws Exception {
        MediaItem[] evening = songs(154, 261, 245, 252, 253, 311, 292, 212, 233);
        evening[7] = song("Window Seat", 212);
        queue(evening, (player, timer) -> assertPlan(8, "Window Seat", 33 * 60, false, timer.plan(30 * MINUTE)));
        queue(songs(29 * 60 + 54, 240), (player, timer) -> {
            assertPlan(1, "Song 1", 29 * 60 + 54, false, timer.plan(30 * MINUTE));
            assertPlan(2, "Song 2", 33 * 60 + 54, false, timer.plan(31 * MINUTE));
        });
        queue(songs(29 * 60 + 29, 240), (player, timer) -> assertPlan(2, "Song 2", 33 * 60 + 29, false, timer.plan(30 * MINUTE)));
    }

    @Test public void aSongThatGoesOnForOverFiveMinutesMoreIsCutOnTime() throws Exception {
        for (int late : new int[]{299, 300}) queue(songs(30 * 60 + late), (player, timer) ->
                assertPlan(1, "Song 1", 30 * 60 + late, false, timer.plan(30 * MINUTE)));
        queue(songs(30 * 60 + 301), (player, timer) -> assertPlan(1, "Song 1", 30 * 60, true, timer.plan(30 * MINUTE)));
        queue(songs(240, 240, 3600, 240), (player, timer) -> assertPlan(3, "Song 3", 30 * 60, true, timer.plan(30 * MINUTE)));
        queue(songs(240, 0, 240), (player, timer) -> {
            assertPlan(1, "Song 1", 240, false, timer.plan(4 * MINUTE));
            assertPlan(0, null, 30 * 60, true, timer.plan(30 * MINUTE));
        });
    }

    @Test public void theScaleStopsWhereTheMusicDoes() throws Exception {
        int[] forty = new int[10];
        Arrays.fill(forty, 240);
        queue(songs(forty), (player, timer) -> {
            assertArrayEquals(minutes(0, 5, 10, 15, 20, 25, 30, 35, -1), timer.times());
            assertPlan(10, "Song 10", 40 * 60, false, timer.plan(END));
            player.setRepeatMode(Player.REPEAT_MODE_ALL);
            assertArrayEquals(minutes(0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, 55, 60, 70, 80, 90, 100, 110, 120), timer.times());
            assertPlan(30, "Song 10", 120 * 60, false, timer.plan(120 * MINUTE));
            assertFalse(timer.looping());
            player.setRepeatMode(Player.REPEAT_MODE_ONE);
            assertPlan(8, "Song 1", 32 * 60, false, timer.plan(30 * MINUTE));
            assertTrue(timer.looping());
        });
        queue(songs(240), (player, timer) -> assertArrayEquals(minutes(0, -1), timer.times()));
        queue(songs(3600), (player, timer) ->
                assertArrayEquals(minutes(0, 5, 10, 15, 20, 25, 30, 35, 40, 45, 50, -1), timer.times()));
    }

    @Test public void theEndStaysTheEndOfTheQueueButNeverBecomesEndless() throws Exception {
        queue(songs(240, 3600), (player, timer) -> {
            player.seekTo(1, 50 * MINUTE);
            timer.start(END);
            assertPlan(1, "Song 2", 10 * 60, false, timer.plan());
            player.seekTo(1, 20 * MINUTE);
        }, (player, timer) -> {
            assertPlan(1, "Song 2", 40 * 60, false, timer.plan());
            player.seekTo(0, 0);
        }, (player, timer) -> {
            assertPlan(2, "Song 2", 64 * 60, false, timer.plan());
            player.setRepeatMode(Player.REPEAT_MODE_ALL);
        }, (player, timer) -> {
            assertPlan(2, "Song 2", 64 * 60, false, timer.plan());
            player.setRepeatMode(Player.REPEAT_MODE_OFF);
            player.setMediaItems(List.of(songs(3000, 3000, 3000, 3000)));
        }, (player, timer) -> assertPlan(2, "Song 2", 64 * 60, true, timer.plan()));
    }

    @Test public void minutesChangeOnlyWithThePhonesClock() {
        long[] now = {30_000_000 * MINUTE + 20_000};
        SleepTimer timer = new SleepTimer() { @Override long now() { return now[0]; } };
        long end = now[0] + 33 * MINUTE;
        assertEquals(33, timer.minutes(end));
        now[0] += 39_999;
        assertEquals(33, timer.minutes(end));
        now[0]++;
        assertEquals(32, timer.minutes(end));
        now[0] = end - 1;
        assertEquals(1, timer.minutes(end));
    }

    /** Plays short silent songs on a plain player that has a timer of its own. */
    private final class Rig implements AutoCloseable {
        final List<File> files = new ArrayList<>();
        final List<Float> volumes = new CopyOnWriteArrayList<>();
        volatile long later;            // Moves the timer's clock on.
        volatile float whenPaused = -1;
        ExoPlayer player;
        SleepTimer timer;

        Rig(int... seconds) throws Exception {
            for (int s : seconds) {
                File file = File.createTempFile("akula-sleep-", ".wav", ctx.getCacheDir());
                files.add(file);
                try (OutputStream out = new FileOutputStream(file)) { silence(out, s); }
            }
            onMain(() -> {
                player = new ExoPlayer.Builder(ctx).build();
                timer = new SleepTimer() { @Override long now() { return super.now() + later; } };
                timer.attach(player);
                player.addListener(new Player.Listener() {
                    @Override public void onVolumeChanged(float volume) { volumes.add(volume); }
                    @Override public void onIsPlayingChanged(boolean playing) { if (!playing) whenPaused = player.getVolume(); }
                });
                for (int i = 0; i < seconds.length; i++)
                    player.addMediaItem(song("Song " + (i + 1), seconds[i]).buildUpon().setUri(Uri.fromFile(files.get(i))).build());
                player.prepare();
                player.play();
                return null;
            });
            playing();
        }
        void playing() throws Exception { await("The music didn't play", () -> onMain(player::isPlaying)); }
        void stopped() throws Exception {
            await("The music didn't stop", () -> onMain(() -> !player.getPlayWhenReady()));
            assertFalse(onMain(timer::on));
        }
        void start(long time) throws Exception { onMain(() -> { timer.start(time); return null; }); }
        long position() throws Exception { return onMain(player::getCurrentPosition); }
        @Override public void close() throws Exception {
            onMain(() -> { timer.detach(); player.release(); return null; });
            for (File file : files) assertTrue(file.delete());
        }
    }

    @Test public void thePromisedSongPlaysToItsEndAndTheNextPlayIsAtFullVolume() throws Exception {
        try (Rig rig = new Rig(3, 3, 3)) {
            rig.start(4000);
            assertPlan(2, "Song 2", rig.timer);
            await("The first song didn't end", () -> onMain(() -> rig.player.getCurrentMediaItemIndex() == 1));
            assertPlan(1, "Song 2", rig.timer);
            rig.stopped();
            assertEquals("Stopped in another song", 1, (int) onMain(rig.player::getCurrentMediaItemIndex));
            assertTrue("Cut the song short", rig.position() >= onMain(rig.player::getDuration) - 50);
            assertTrue("Went below 40%: " + rig.volumes, rig.volumes.stream().allMatch(v -> v >= .4f));
            assertEquals(.4f, rig.whenPaused, .02f);
            onMain(() -> { rig.player.play(); return null; });
            await("The next song didn't start", () -> onMain(() -> rig.player.isPlaying() && rig.player.getCurrentMediaItemIndex() == 2));
            assertEquals(1f, onMain(rig.player::getVolume), 0);
        }
    }
    private void assertPlan(int songs, String last, SleepTimer timer) throws Exception {
        SleepTimer.Plan plan = onMain(timer::plan);
        assertEquals(songs + " songs until " + last, plan.songs() + " songs until " + plan.last().mediaMetadata.title);
    }

    @Test public void aLongSongFadesToSilenceOnTimeAndGoesOnFromThere() throws Exception {
        try (Rig rig = new Rig(310)) {
            long from = rig.position();
            rig.start(3000);
            assertTrue(onMain(rig.timer::plan).cut());
            rig.stopped();
            long at = rig.position();
            assertEquals("Stopped at the wrong time", from + 3000, at, 500);
            assertEquals("Paused while it could still be heard", 0, rig.whenPaused, .02f);
            assertTrue("Came back with the pause: " + rig.volumes, rig.volumes.get(rig.volumes.size() - 1) < .02f);
            await("The volume didn't come back", () -> onMain(rig.player::getVolume) == 1);
            // The player corrects its position by a few milliseconds after a pause.
            assertEquals("Moved while paused", at, rig.position(), 100);
            onMain(() -> { rig.player.play(); return null; });
            rig.playing();
            long next = rig.position();
            assertTrue("Went on from " + next + " instead of " + at, next > at - 100 && next < at + 2000);
        }
    }

    @Test public void skippingWhenTheTimeIsUpAllowsOneMoreSongOrFiveMinutes() throws Exception {
        try (Rig rig = new Rig(5, 3, 310)) {
            rig.start(1000);
            onMain(() -> { rig.player.seekToNext(); return null; });
            await("Didn't skip", () -> onMain(() -> rig.player.isPlaying() && rig.player.getCurrentMediaItemIndex() == 1));
            assertPlan(1, "Song 2", rig.timer);
            rig.stopped();
            assertEquals(1, (int) onMain(rig.player::getCurrentMediaItemIndex));
            onMain(() -> { rig.player.play(); return null; });
            await("The long song didn't start", () -> onMain(() -> rig.player.isPlaying() && rig.player.getCurrentMediaItemIndex() == 2));
            rig.start(1000);
            onMain(() -> { rig.player.seekTo(2000); return null; });
            rig.playing();
            SleepTimer.Plan plan = onMain(rig.timer::plan);
            assertTrue("Would play for " + plan.left(), plan.cut() && plan.left() > 5 * MINUTE - 5000 && plan.left() <= 5 * MINUTE);
        }
    }

    @Test public void aPauseMakesItWaitForHalfAnHour() throws Exception {
        try (Rig rig = new Rig(310)) {
            rig.start(2 * MINUTE);
            long first = onMain(rig.timer::plan).left();
            SystemClock.sleep(600);
            onMain(() -> { rig.player.pause(); return null; });
            await("Didn't pause", () -> onMain(rig.timer::waiting));
            long left = onMain(rig.timer::plan).left();
            int minutes = onMain(rig.timer::minutes);
            assertTrue("Time didn't run while playing", left < first - 300);
            SystemClock.sleep(600);
            rig.later = 29 * MINUTE;
            assertTrue(onMain(rig.timer::on));
            assertEquals(left, onMain(rig.timer::plan).left(), 50);
            assertEquals(minutes, (int) onMain(rig.timer::minutes));
            rig.later = 31 * MINUTE;
            assertFalse(onMain(rig.timer::on));
        }
    }

    @Test public void nowPlayingTurnsIntoTheTimerAndBackWithoutMoving() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        String title = "AkulaSleep" + UUID.randomUUID().toString().substring(0, 8) + " and a name on two lines";
        Uri song = publish(title, 240);
        int[] repeat = {-1};
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            await("The song or the player isn't ready", () -> {
                app.onActivity(a -> {
                    MediaController controller = field(a.player, "controller");
                    Track track = a.trackFor(song.toString());
                    if (controller == null || track == null) return;
                    repeat[0] = controller.getRepeatMode();
                    controller.setRepeatMode(Player.REPEAT_MODE_ALL);
                    a.player.play(List.of(track), track);
                });
                return repeat[0] >= 0;
            });
            try {
                find(By.desc("Pause"));
                find(By.desc("Now playing")).click();
                find(By.desc("Repeat all"));
                int height = height(app);
                assertEquals("Off", state(app, "crescent"));
                find(By.desc("Sleep timer")).click();
                find(By.text("SLEEP TIMER"));
                find(By.text("Tap a time or slide the moon"));
                assertEquals("Off", state(app, "wave"));
                assertEquals("The sheet moved", height, height(app));

                // The lowest part of a label is right above the play button. A screen reader reads out what's chosen there.
                instr.getUiAutomation().executeAndWaitForEvent(() -> tap(app, 3), e ->
                        "Stop the music after".equals(String.valueOf(e.getContentDescription()))
                                && (e.getContentChangeTypes() & AccessibilityEvent.CONTENT_CHANGE_TYPE_STATE_DESCRIPTION) != 0, 15_000);
                find(By.text("8 plays"));
                String ends = "Ends at " + DateFormat.getTimeFormat(ctx).format(onMain(SleepTimer.LIVE::ends));
                find(By.text(ends + "  \u00b7  after " + title));
                assertEquals("30 minutes. 8 plays, e" + ends.substring(1) + ", after " + title, state(app, "wave"));
                assertEquals("The sheet moved", height, height(app));
                SystemClock.sleep(6000);
                assertTrue("It closed by itself", device.hasObject(By.text("SLEEP TIMER")));
                find(By.text("Done")).click();
                find(By.text("NOW PLAYING"));
                find(By.desc("Pause"));
                assertEquals("The sheet moved", height, height(app));
                int left = onMain(SleepTimer.LIVE::minutes);
                assertEquals("On, " + left + " minutes left", state(app, "crescent"));
                app.onActivity(a -> {
                    TextView minutes = field(field(a.player, "sleep"), "minutes"), mini = field(a.player, "miniSleep");
                    assertEquals(left + " min", minutes.getText().toString());
                    assertEquals(View.VISIBLE, minutes.getVisibility());
                    assertEquals(left + " min", mini.getText().toString());
                });

                find(By.desc("Sleep timer")).click();
                find(By.text("SLEEP TIMER"));
                app.onActivity(a -> {
                    View wave = field(field(a.player, "sleep"), "wave");
                    assertTrue(wave.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
                });
                assertTrue(state(app, "wave"), state(app, "wave").startsWith("35 minutes. 9 plays"));
                tap(app, 0);
                find(By.text("Off"));
                find(By.text("Done")).click();
                find(By.text("NOW PLAYING"));
                assertEquals("Off", state(app, "crescent"));

                // Back closes this first, and Now Playing only after that.
                find(By.desc("Sleep timer")).click();
                find(By.text("SLEEP TIMER"));
                device.pressBack();
                find(By.text("NOW PLAYING"));
                device.pressBack();
                await("Back didn't close Now Playing", () -> !device.hasObject(By.text("NOW PLAYING")));
                assertTrue(device.hasObject(By.desc("Now playing")));
            } finally {
                app.onActivity(a -> {
                    SleepTimer.LIVE.start(0);
                    MediaController controller = field(a.player, "controller");
                    controller.setRepeatMode(repeat[0]);
                    controller.stop();
                    controller.clearMediaItems();
                });
            }
        } finally { ctx.getContentResolver().delete(song, null, null); }
    }
    private int height(ActivityScenario<MainActivity> app) {
        int[] height = new int[1];
        app.onActivity(a -> height[0] = ((ComponentDialog) field(a.player, "dialog")).getWindow().getDecorView().getHeight());
        assertTrue(height[0] > 0);
        return height[0];
    }
    private String state(ActivityScenario<MainActivity> app, String view) {
        String[] state = new String[1];
        app.onActivity(a -> {
            View control = field(field(a.player, "sleep"), view);
            state[0] = String.valueOf(control.createAccessibilityNodeInfo().getStateDescription());
        });
        return state[0];
    }
    /** Taps the lower edge of a mark, counted from Off. */
    private void tap(ActivityScenario<MainActivity> app, int mark) {
        int[] at = new int[2];
        app.onActivity(a -> {
            View wave = field(field(a.player, "sleep"), "wave");
            wave.getLocationOnScreen(at);
            float from = field(wave, "from"), to = field(wave, "to");
            at[0] += Math.round(from + (to - from) * mark / 7);
            at[1] += wave.getHeight() - 4;
        });
        assertTrue(device.click(at[0], at[1]));
    }

    private static void silence(OutputStream out, int seconds) throws Exception {
        int bytes = 8_000 * 2 * seconds;
        out.write(ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".getBytes(StandardCharsets.US_ASCII))
                .putInt(36 + bytes).put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short) 1)
                .putShort((short) 1).putInt(8000).putInt(16000).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(bytes).array());
        out.write(new byte[bytes]);
    }
    private Uri publish(String title, int seconds) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, title + ".wav");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/wav");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/AkulaTest/");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        assertNotNull(uri);
        try (OutputStream out = ctx.getContentResolver().openOutputStream(uri)) { silence(out, seconds); }
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        assertEquals(1, ctx.getContentResolver().update(uri, v, null, null));
        return ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentUris.parseId(uri));
    }
    @SuppressWarnings("unchecked") private static <T> T field(Object target, String name) {
        try {
            Class<?> type = target.getClass();
            Field f = type.getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(target);
        } catch (ReflectiveOperationException e) { throw new AssertionError("Missing field " + name, e); }
    }
}
