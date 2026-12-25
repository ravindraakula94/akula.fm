package fm.akula.player;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Reads and edits one made-up song in Info. The suggestions are saved by the app's own lookup code, without the network. */
public class SongInfoTest {
    private static final String TITLE = "Slow Satellites", ARTIST = "The Quiet Orbit", ALBUM = "Satellite Summer",
            FIRST = "Slow satellites, blinking one by one\nLeave a little light on when you go\n\nI was only waiting for the sun",
            SECOND = "Slow satellites, counting down to none\nLeave a little noise on when you go\n\nI was only listening for the hum";
    private static final Pattern LYRICS_TAB = Pattern.compile("Lyrics, tab.*");
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();
    private final ContentResolver resolver = ctx.getContentResolver();
    private final UiDevice device = UiDevice.getInstance(instr);
    private final TrackDetailsDialog.Web live = TrackDetailsDialog.web;
    private final String file = "AkulaInfo" + UUID.randomUUID().toString().substring(0, 8);
    private Uri song;
    private Track raw;
    private Library.Info info;
    private RecordingMatcher.Candidate match, other;

    @Before public void setUp() throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        song = publish(file);
        await("Android didn't index the fixture", () -> {
            Library.Scan scan = scan();
            if (scan.tracks().isEmpty() || scan.tracks().get(0).duration() <= 0) return false;
            raw = scan.tracks().get(0);
            info = scan.info(raw);
            return true;
        });
        match = new RecordingMatcher.Candidate(901, 91, TITLE, ARTIST, ALBUM, "", "", raw.duration(), 8, "", "");
        other = new RecordingMatcher.Candidate(902, 92, TITLE, "Neon Marigold", "City of Small Hours", "", "", raw.duration() + 4000, 6, "", "");
        TrackDetailsDialog.web = new TrackDetailsDialog.Web() {
            @Override List<RecordingMatcher.Candidate> songs(String query) {
                return List.of(new RecordingMatcher.Candidate(903, 93, "Night Ferry", "Paper Harbour", "", "", "", raw.duration() + 13_000, 0, "", ""));
            }
            @Override RecordingMatcher.Match match(RecordingMatcher.Candidate song) { return matched(song); }
            @Override List<AutoLyrics.Option> lyrics(String title, String artist, String album, long duration) { return List.of(); }
        };
    }
    @After public void tearDown() {
        TrackDetailsDialog.web = live;
        new PendingCovers(ctx, PlaybackFiles.LIVE).forget(song);
        resolver.delete(song, null, null);
        SharedPreferences saved = ctx.getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE);
        if (info != null) saved.edit().remove(info.source().key()).commit();
    }

    @Test public void libraryMenuOpensInfoToReadAndBackGoesOneStepAtATime() throws Exception {
        recognise();
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            find(By.desc("More options for " + TITLE)).click();
            assertFalse(device.hasObject(By.text("Song details")));
            find(By.text("Info")).click();
            find(By.text("INFO"));
            find(By.text(FIRST));
            find(By.text("Lyrics from LRCLIB"));
            find(By.textStartsWith(ARTIST));
            find(By.text("Edit")).click();
            find(By.text("EDIT INFO"));
            find(By.text("Type it yourself")).click();
            find(By.text("Save"));
            device.pressBack();
            // The first press may only have closed the keyboard.
            if (device.wait(Until.findObject(By.text("Which song is this?")), 1500) == null) device.pressBack();
            find(By.text("Which song is this?"));
            find(By.text("EDIT INFO"));
            device.pressBack();
            find(By.text("INFO"));
            find(By.text("Edit"));
            device.pressBack();
            assertTrue("Back didn't close Info", device.wait(Until.gone(By.text("INFO")), 5000));
            find(By.desc("Folders"));
        }
    }

    @Test public void matchesApplyAtOnceAndTheFilesNameComesBack() throws Exception {
        lookUp(List.of(match, other));
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            open(file);
            find(By.text("Lyrics appear here once the song is recognised."));
            find(By.text("Which song is this?"));
            await("The button doesn't stand out", () -> onMain(app, a -> {
                View button = field(sheet(a), "button");
                return ((GradientDrawable) ((RippleDrawable) button.getBackground()).getDrawable(0)).getColor().getDefaultColor() == Ui.MINT;
            }));
            find(By.text("Which song is this?")).click();
            assertFalse(find(row(ARTIST + ".*Same length")).isChecked());
            find(row("Neon Marigold.*4 seconds longer")).click();
            awaitHeader(app, TITLE, "Neon Marigold", "City of Small Hours");
            find(row("Neon Marigold.*").checked(true));
            find(row(ARTIST + ".*")).click();
            awaitHeader(app, TITLE, ARTIST, ALBUM);
            find(row(ARTIST + ".*").checked(true));
            assertEquals(1, device.findObjects(By.clazz("android.widget.RadioButton").checked(true)).size());
            assertEquals("itunes:901", state().shownInfo().recordingId());

            find(By.text("Keep the file's name")).click();
            awaitHeader(app, file, "Artist not known");
            assertTrue(state().manualSkip());
            assertTrue("The sheet closed after a choice", device.hasObject(By.text("EDIT INFO")));
        }
    }

    @Test public void searchResultsJoinTheListAndATypedNameLeadsIt() throws Exception {
        lookUp(List.of(match));
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            open(file);
            find(By.text("Which song is this?")).click();
            find(By.text("Search")).click();
            find(By.clazz("android.widget.EditText"));
            device.waitForIdle();
            find(By.text("Search")).click();
            find(row("Paper Harbour, 13 seconds longer"));
            find(By.text("Type it yourself")).click();
            find(By.clazz("android.widget.EditText").text(file));
            assertTrue("The keyboard would cover Save", onMain(app, a -> {
                InfoSheet sheet = sheet(a);
                View window = sheet.getRootView(), save = field(sheet, "button");
                int keyboard = window.getHeight() / 3;
                ViewCompat.dispatchApplyWindowInsets(sheet, new WindowInsetsCompat.Builder()
                        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard)).build());
                window.measure(View.MeasureSpec.makeMeasureSpec(window.getWidth(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(window.getHeight(), View.MeasureSpec.EXACTLY));
                window.layout(0, 0, window.getWidth(), window.getHeight());
                Rect place = new Rect(0, 0, save.getWidth(), save.getHeight());
                ((ViewGroup) window).offsetDescendantRectToMyCoords(save, place);
                sheet.requestApplyInsets();
                return place.bottom <= window.getHeight() - keyboard;
            }));
            find(By.clazz("android.widget.EditText").text(file)).setText("Window Seat");
            find(By.text("Save")).click();
            awaitHeader(app, "Window Seat", "Artist not known");
            List<UiObject2> rows = device.findObjects(By.clazz("android.widget.RadioButton"));
            assertTrue(rows.get(0).getContentDescription(), rows.get(0).getContentDescription().endsWith("Typed by you"));
            await("The typed name wasn't ticked", () -> device.findObjects(By.clazz("android.widget.RadioButton")).get(0).isChecked());
            assertEquals(TrackCredits.ORIGIN_MANUAL_EDIT, state().origin());
            assertEquals("Window Seat", state().shown().title());
        }
    }

    @Test public void lookingAgainSaysSoUntilThatSongsLookupIsOver() throws Exception {
        lookUp(List.of(match));
        String busy = file + "Busy";
        CountDownLatch begun = new CountDownLatch(1), finish = new CountDownLatch(1), again = new CountDownLatch(1), answer = new CountDownLatch(1);
        TrackDetailsDialog.web = new TrackDetailsDialog.Web() {
            @Override RecordingMatcher.Report identify(Track track, Library.Info credit) throws InterruptedException {
                if (track.title().equals(busy)) {
                    begun.countDown();
                    finish.await();
                } else if (track.title().equals(file)) {
                    again.countDown();
                    answer.await();
                }
                return null;
            }
        };
        Uri second = publish(busy);
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            open(file);
            find(By.text("Which song is this?")).click();
            find(By.text("EDIT INFO"));
            assertTrue("The other song's lookup didn't start", begun.await(20, TimeUnit.SECONDS));
            find(By.desc("More")).click();
            find(By.text("Look it up again")).click();
            find(By.text("Looking it up..."));
            finish.countDown();
            assertTrue("This song wasn't looked up again", again.await(20, TimeUnit.SECONDS));
            SystemClock.sleep(500);
            assertTrue("Another song's lookup ended it", device.hasObject(By.text("Looking it up...")));
            answer.countDown();
            find(By.text("Nothing found for this file's name."));
            assertFalse(device.hasObject(By.text("Looking it up...")));
        } finally {
            finish.countDown();
            answer.countDown();
            resolver.delete(second, null, null);
        }
    }

    @Test public void lyricsAreReadInFullAfterChoosingOthers() throws Exception {
        recognise();
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            open(TITLE);
            find(By.text("Edit")).click();
            find(By.text("Lyrics")).click();
            find(By.text("Which lyrics fit?"));
            assertTrue(find(row("Slow satellites, blinking.*")).isChecked());
            find(row("Slow satellites, counting.*")).click();
            find(row("Slow satellites, counting.*").checked(true));
            find(By.text("Done")).click();
            find(By.text(SECOND));
            assertFalse(device.hasObject(By.text(FIRST)));
        }
    }

    @Test public void noLyricsStaysAfterReopeningUntilOthersAreChosen() throws Exception {
        recognise();
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            open(TITLE);
            find(By.text("Edit")).click();
            chooseLyrics("No lyrics");
            List<UiObject2> rows = device.findObjects(By.clazz("android.widget.RadioButton"));
            assertEquals("It comes last", "No lyrics", rows.get(rows.size() - 1).getContentDescription());
            assertEquals(1, device.findObjects(By.clazz("android.widget.RadioButton").checked(true)).size());
            find(By.text("Done")).click();
            find(By.text("No lyrics."));
            assertFalse(device.hasObject(By.text(FIRST)));
        }
        // Opening the app again also scans the files and starts the lookups again.
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            open(TITLE);
            find(By.text("No lyrics."));
            find(By.text("Edit")).click();
            find(By.desc(LYRICS_TAB)).click();
            assertTrue(find(By.clazz("android.widget.RadioButton").desc("No lyrics")).isChecked());
            chooseLyrics("[^,]+, Slow satellites, counting.*");
            find(By.text("Done")).click();
            find(By.text(SECOND));
        }
    }

    @Test public void noLyricsLeavesNowPlayingAtOnce() throws Exception {
        recognise();
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            playing(app, TITLE, () -> {
                find(By.text("Lyrics")).click();
                find(By.text(FIRST));
                find(By.desc("Edit info")).click();
                find(By.text("EDIT INFO"));
                chooseLyrics("No lyrics");
                doneInPlayer();
                assertTrue("The lyrics are still open", device.wait(Until.gone(By.text(FIRST)), 5000));
                assertFalse("There's nothing to switch to", device.hasObject(By.text("Lyrics")));

                find(By.desc("Edit info")).click();
                find(By.text("EDIT INFO"));
                chooseLyrics("[^,]+, Slow satellites, blinking.*");
                doneInPlayer();
                find(By.text("Lyrics")).click();
                find(By.text(FIRST));
            });
        }
    }
    private void chooseLyrics(String spoken) {
        BySelector choice = By.clazz("android.widget.RadioButton").desc(Pattern.compile(spoken));
        find(By.desc(LYRICS_TAB)).click();
        find(choice).click();
        find(choice.checked(true));
    }
    private void doneInPlayer() {
        find(By.text("Done")).click();
        assertTrue("Done didn't close Info", device.wait(Until.gone(By.text("EDIT INFO")), 5000));
        find(By.desc("Close now playing"));
    }

    @Test public void pencilInNowPlayingEditsWithoutTouchingPlayback() throws Exception {
        lookUp(List.of(match));
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            playing(app, file, () -> {
                find(By.desc("Edit info")).click();
                find(By.text("EDIT INFO"));
                assertFalse("Now Playing opens Info to edit, not to read", device.hasObject(By.text("INFO")));
                find(row(ARTIST + ".*")).click();
                awaitHeader(app, TITLE, ARTIST, ALBUM);
                doneInPlayer();
                find(By.text(TITLE));
                assertTrue("Playback stopped", onMain(app, a -> controller(a).getPlayWhenReady() && controller(a).getMediaItemCount() > 0));
            });
        }
    }
    private interface Steps { void run() throws Exception; }
    /** Plays the song on repeat while {@code steps} run in Now Playing. */
    private void playing(ActivityScenario<MainActivity> app, String title, Steps steps) throws Exception {
        int[] repeat = {Player.REPEAT_MODE_OFF};
        find(By.text(title)).click();
        try {
            await("The song didn't start", () -> onMain(app, a -> {
                MediaController player = controller(a);
                if (player == null || !player.isPlaying()) return false;
                repeat[0] = player.getRepeatMode();
                player.setRepeatMode(Player.REPEAT_MODE_ONE);
                return true;
            }));
            find(By.desc("Now playing")).click();
            steps.run();
        } finally {
            onMain(app, a -> {
                controller(a).setRepeatMode(repeat[0]);
                controller(a).stop();
                controller(a).clearMediaItems();
                return null;
            });
        }
    }

    @Test public void chosenCoverIsSavedAndTheEarlierOneCanBePutBack() throws Exception {
        Artwork.Cover before = cover(Color.BLUE), next = cover(Color.RED);
        assertEquals(CoverEmbedder.Status.EMBEDDED, CoverEmbedder.embed(ctx, raw, info.source(), before, false).status());
        TrackDetailsDialog.web = new TrackDetailsDialog.Web() {
            @Override ThumbnailPicker covers(Ui ui, Track track, ThumbnailPicker.Listener listener) {
                return new ThumbnailPicker(ui, track, query -> List.of(new YouTube.Video("night", "", "", "red")),
                        url -> next.jpeg(), (video, preview) -> next, listener);
            }
        };
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            open(file);
            find(By.text(Pattern.compile("Edit|Which song is this\\?"))).click();
            find(By.text("Cover")).click();
            assertTrue(find(By.desc("This song's cover")).isChecked());
            assertFalse(device.hasObject(By.desc("Cover 1")));
            find(By.text("Find covers on YouTube")).click();
            find(By.desc("Cover 1")).click();
            find(By.desc("Cover 1").checked(true));
            await("The new cover isn't in the file", () -> Arrays.equals(next.jpeg(), picture()));
            // The library reads the rewritten file again before it takes another choice.
            await("The earlier cover isn't back in the file", () -> {
                find(By.desc("This song's cover")).click();
                return Arrays.equals(before.jpeg(), picture());
            });
            find(By.desc("This song's cover").checked(true));
        }
    }

    private static RecordingMatcher.Match matched(RecordingMatcher.Candidate song) {
        return new RecordingMatcher.Match("itunes:" + song.trackId(), song.title(), song.artist(), List.of(song.artist()), song.album(), "", "",
                song.durationMs());
    }
    private Library.Scan scan() { return Library.media(resolver, song, new CancellationSignal()); }
    private TrackCredits.State state() throws Exception {
        TrackCredits saved = new TrackCredits(ctx);
        Library.Scan now = scan();
        return saved.state(saved.apply(now).tracks().get(0));
    }
    /** Saves the song's match with two lyrics, as if both had been found automatically. */
    private void recognise() throws Exception {
        TrackCredits credits = new TrackCredits(ctx);
        credits.save(credits.apply(scan()).tracks().get(0), matched(match));
        lookUp(List.of(match, other));
    }
    private void lookUp(List<RecordingMatcher.Candidate> songs) throws Exception {
        TrackCredits credits = new TrackCredits(ctx);
        Library.Scan now = scan();
        List<AutoLyrics.Option> words = Arrays.asList(
                new AutoLyrics.Option("lrclib:1", TITLE, ARTIST, ALBUM, raw.duration(), new AutoLyrics.Text(FIRST, "LRCLIB"), ""),
                new AutoLyrics.Option("lrclib:2", TITLE, ARTIST, "", raw.duration() + 13_000, new AutoLyrics.Text(SECOND, "LRCLIB"), ""));
        CountDownLatch done = new CountDownLatch(1);
        AutoLibrary lookups = AutoLibrary.withAllDiagnostics(ctx, credits, () -> {}, () -> {}, warning -> { if (warning.isEmpty()) done.countDown(); },
                (track, credit) -> new RecordingMatcher.Report(null, RecordingMatcher.STATUS_AMBIGUOUS, "Close", List.of(TITLE), List.of(), songs),
                track -> new AutoLyrics.Report(words.get(0).text(), AutoLyrics.STATUS_FOUND, "Found", List.of(), words));
        try {
            lookups.submit(now, credits.apply(now));
            assertTrue(done.await(10, TimeUnit.SECONDS));
        } finally { lookups.close(); }
    }

    private void open(String title) {
        find(By.desc("More options for " + title)).click();
        find(By.text("Info")).click();
        find(By.text("INFO"));
    }
    /** A choice whose full spoken text matches {@code rest} after any title. */
    private static BySelector row(String rest) {
        return By.clazz("android.widget.RadioButton").desc(Pattern.compile("[^,]+, " + rest));
    }
    private void awaitHeader(ActivityScenario<MainActivity> app, String title, String... by) throws Exception {
        await("The header doesn't show " + title + " by " + String.join(", ", by), () -> onMain(app, a -> {
            InfoSheet sheet = sheet(a);
            String credit = ((TextView) field(sheet, "whoBy")).getText().toString();
            return title.contentEquals(((TextView) field(sheet, "whoTitle")).getText()) && Arrays.stream(by).allMatch(credit::contains)
                    && !((TrackDetailsDialog) field(a, "info")).busy();
        }));
    }
    private UiObject2 find(BySelector selector) {
        UiObject2 object = device.wait(Until.findObject(selector), 10_000);
        assertNotNull("Not visible: " + selector, object);
        return object;
    }
    private void await(String failure, Callable<Boolean> condition) throws Exception {
        long end = SystemClock.elapsedRealtime() + 20_000;
        do {
            if (condition.call()) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < end);
        fail(failure);
    }
    private interface OnMain<T> { T run(MainActivity activity) throws Exception; }
    private <T> T onMain(ActivityScenario<MainActivity> app, OnMain<T> work) throws Exception {
        MainActivity[] activity = new MainActivity[1];
        app.onActivity(a -> activity[0] = a);
        FutureTask<T> result = new FutureTask<>(() -> work.run(activity[0]));
        instr.runOnMainSync(result);
        return result.get();
    }
    private static MediaController controller(MainActivity activity) { return field(activity.player, "controller"); }
    private static InfoSheet sheet(MainActivity activity) { return field(field(activity, "info"), "sheet"); }
    @SuppressWarnings("unchecked")
    private static <T> T field(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return (T) f.get(target);
        } catch (ReflectiveOperationException e) { throw new AssertionError("Missing field " + name, e); }
    }

    private byte[] picture() throws Exception {
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(ctx, song);
            return metadata.getEmbeddedPicture();
        } catch (RuntimeException beingWritten) { return null; }
    }
    private static Artwork.Cover cover(int color) {
        Bitmap bitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out));
        return new Artwork.Cover(out.toByteArray(), 640, 640);
    }
    private Uri publish(String name) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name + ".m4a");
        v.put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/AkulaTest/");
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri download = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        assertNotNull(download);
        try (InputStream in = instr.getContext().getAssets().open("audio/pulse.m4a"); OutputStream out = resolver.openOutputStream(download)) {
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
        }
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        assertEquals(1, resolver.update(download, v, null, null));
        return ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentUris.parseId(download));
    }
}
