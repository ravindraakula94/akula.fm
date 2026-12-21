package fm.akula.player;

import static org.junit.Assert.*;
import android.animation.ValueAnimator;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

public class CoverEmbedderTest {
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();
    private File work;

    @Before public void setUp() throws Exception {
        work = Files.createTempDirectory(ctx.getCacheDir().toPath(), "cover-embedder-").toFile();
    }

    @After public void tearDown() throws Exception {
        if (work != null && work.exists()) AudioDownload.clean(work.toPath());
    }

    @Test public void searchQueryUsesOnlyTitleAndStripsExtensionsAndVideoId() {
        Track plain = new Track(Uri.parse("file:///a.mp3"), "Midnight City", "M83", "Hurry Up", 243_000);
        assertEquals("Midnight City", CoverEmbedder.searchQuery(plain));

        Track withExt = new Track(Uri.parse("file:///b.opus"), "Midnight City.opus", "Wrong Artist", "Wrong Album", 1000);
        assertEquals("Midnight City", CoverEmbedder.searchQuery(withExt));

        Track withIdAndExt = new Track(Uri.parse("file:///c.m4a"),
                "  Midnight   City [dX3k_QDnzHE].M4A ", "Some Artist", "Some Album", 1000);
        assertEquals("Midnight City", CoverEmbedder.searchQuery(withIdAndExt));

        Track withIdOnly = new Track(Uri.parse("file:///d.mp3"), "Midnight City [dX3k_QDnzHE]", "Artist", "Album", 1000);
        assertEquals("Midnight City", CoverEmbedder.searchQuery(withIdOnly));

        Track keepsNonVideoBrackets = new Track(Uri.parse("file:///e.flac"),
                "Midnight City [Live 2024].flac", "Artist", "Album", 1000);
        assertEquals("Midnight City [Live 2024]", CoverEmbedder.searchQuery(keepsNonVideoBrackets));

        assertEquals("", CoverEmbedder.searchQuery((Track) null));
        assertEquals("", CoverEmbedder.searchQuery("   "));
    }

    @Test public void embedsLosslesslyIntoSupportedFileFormatsPreservingMetadataAndAudio() throws Exception {
        Artwork.Cover cover = cover(128, 96, Color.rgb(32, 160, 120));
        List<File> files = Arrays.asList(
                asset("pulse.m4a"),
                asset("pulse.mp3"),
                asset("pulse.flac"),
                asset("silence.opus"));
        for (File file : files) {
            Tags beforeTags = readTags(file);
            byte[] beforeSamples = samples(file);
            Track track = new Track(Uri.fromFile(file), file.getName(), "", "", 0);
            Library.Source beforeSource = new Library.Source("file:" + file.getAbsolutePath(),
                    file.length(), file.lastModified() / 1000, Long.toString(file.lastModified()));

            CoverEmbedder.Outcome outcome = CoverEmbedder.embed(ctx, track, beforeSource, cover, false);

            assertEquals(file.getName() + ": " + outcome.log(), CoverEmbedder.Status.EMBEDDED, outcome.status());
            assertNotNull(outcome.after());
            assertEquals(file.length(), outcome.after().bytes());
            Tags afterTags = readTags(file);
            assertArrayEquals(file.getName(), cover.jpeg(), afterTags.picture());
            assertEquals(file.getName(), beforeTags.duration(), afterTags.duration());
            assertEquals(file.getName(), beforeTags.title(), afterTags.title());
            assertEquals(file.getName(), beforeTags.artist(), afterTags.artist());
            assertEquals(file.getName(), beforeTags.album(), afterTags.album());
            assertArrayEquals("Encoded audio changed in " + file.getName(), beforeSamples, samples(file));
        }
        File editDir = new File(ctx.getNoBackupFilesDir(), "cover-edit");
        String[] leftovers = editDir.list();
        assertTrue("Leftover temp files: " + Arrays.toString(leftovers), leftovers == null || leftovers.length == 0);
    }

    @Test public void embedsIntoMediaStoreItemSettlesSourceAndForgetsPrivateCover() throws Exception {
        Uri song = publish("pulse.m4a", "audio/mp4");
        try {
            Library.Scan scan = awaitMediaStore(song);
            Track track = scan.byUri().get(song.toString());
            assertNotNull(track);
            Library.Source before = scan.info(track).source();
            byte[] beforeAudio = samples(song);
            Artwork.Cover oldPrivate = cover(32, 32, Color.BLUE);
            Artwork.remember(ctx, song, oldPrivate);
            assertTrue(Artwork.coverFile(ctx, song).isFile());

            Artwork.Cover chosen = cover(96, 96, Color.rgb(210, 60, 80));
            CoverEmbedder.Outcome outcome = CoverEmbedder.embed(ctx, track, before, chosen, false);

            assertEquals(outcome.log().toString(), CoverEmbedder.Status.EMBEDDED, outcome.status());
            assertNotEquals(before, outcome.after());
            assertFalse("Private cover should be removed after embedding", Artwork.coverFile(ctx, song).exists());
            assertArrayEquals(chosen.jpeg(), picture(song));
            assertArrayEquals(beforeAudio, samples(song));
        } finally {
            ctx.getContentResolver().delete(song, null, null);
            Artwork.forget(ctx, song);
        }
    }

    @Test public void ffmpegFallbackEmbedsIntoUntaggedMp3AndUnavailableFfmpegReturnsUnsupported() throws Exception {
        byte[] mp3 = Files.readAllBytes(asset("pulse.mp3").toPath());
        int id3Size = 10 + (((mp3[6] & 0x7f) << 21) | ((mp3[7] & 0x7f) << 14) | ((mp3[8] & 0x7f) << 7) | (mp3[9] & 0x7f));
        byte[] rawFrames = Arrays.copyOfRange(mp3, id3Size, mp3.length);
        File untaggedNoFfmpeg = new File(work, "untagged-no-ffmpeg.mp3");
        Files.write(untaggedNoFfmpeg.toPath(), rawFrames);

        Artwork.Cover cover = cover(96, 64, Color.rgb(200, 120, 40));
        assertFalse("CoverTags should skip untagged MP3",
                CoverTags.write(untaggedNoFfmpeg, new File(work, "ignored.mp3"), cover.jpeg(), cover.width(), cover.height()));

        Track noFfmpegTrack = new Track(Uri.fromFile(untaggedNoFfmpeg), "Untagged", "", "", 0);
        CoverEmbedder.Outcome withoutFfmpeg = CoverEmbedder.embed(
                ctx, noFfmpegTrack, Library.defaultSource(noFfmpegTrack), cover, false, null);
        assertEquals(CoverEmbedder.Status.UNSUPPORTED, withoutFfmpeg.status());
        assertFalse(withoutFfmpeg.log().isEmpty());
        assertArrayEquals("Original file must remain untouched", rawFrames, Files.readAllBytes(untaggedNoFfmpeg.toPath()));

        File ffmpeg = CoverEmbedder.ffmpegBinary(ctx);
        Assume.assumeNotNull("libffmpeg.so is not present in this test environment", ffmpeg);

        File untaggedWithFfmpeg = new File(work, "untagged-ffmpeg.mp3");
        Files.write(untaggedWithFfmpeg.toPath(), rawFrames);
        Tags beforeTags = readTags(untaggedWithFfmpeg);
        Track withFfmpegTrack = new Track(Uri.fromFile(untaggedWithFfmpeg), "Untagged", "", "", 0);

        CoverEmbedder.Outcome withFfmpeg = CoverEmbedder.embed(
                ctx, withFfmpegTrack, Library.defaultSource(withFfmpegTrack), cover, false, ffmpeg);

        assertEquals(withFfmpeg.log().toString(), CoverEmbedder.Status.EMBEDDED, withFfmpeg.status());
        Tags afterTags = readTags(untaggedWithFfmpeg);
        assertNotNull("Embedded picture should be present", afterTags.picture());
        assertTrue(afterTags.picture().length > 0);
        assertEquals(beforeTags.duration(), afterTags.duration());
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(afterTags.picture(), 0, afterTags.picture().length, bounds);
        assertEquals(cover.width(), bounds.outWidth);
        assertEquals(cover.height(), bounds.outHeight);
    }

    @Test public void unsupportedFormatsReturnUnsupportedAndLeaveOriginalUntouched() throws Exception {
        Artwork.Cover cover = cover(64, 64, Color.GREEN);
        File wav = asset("pulse.wav");
        File noise = new File(work, "noise.bin");
        byte[] randomBytes = new byte[4096];
        new Random(17).nextBytes(randomBytes);
        Files.write(noise.toPath(), randomBytes);

        for (File file : Arrays.asList(wav, noise)) {
            byte[] before = Files.readAllBytes(file.toPath());
            Track track = new Track(Uri.fromFile(file), file.getName(), "", "", 0);
            CoverEmbedder.Outcome outcome = CoverEmbedder.embed(ctx, track, Library.defaultSource(track), cover, false);
            assertEquals(file.getName() + ": " + outcome.log(), CoverEmbedder.Status.UNSUPPORTED, outcome.status());
            assertFalse("Log should explain why file was unsupported", outcome.log().isEmpty());
            assertArrayEquals("Unsupported file must not be modified", before, Files.readAllBytes(file.toPath()));
        }
    }

    @Test public void thumbnailPickerSearchesByTitleOnlyAndRendersJustThumbnailTiles() throws Exception {
        byte[] tileBytes = cover(160, 90, Color.rgb(90, 180, 220)).jpeg();
        AtomicReference<String> searchedQuery = new AtomicReference<>();
        CountDownLatch pickedLatch = new CountDownLatch(1);
        AtomicReference<Artwork.Cover> pickedCover = new AtomicReference<>();
        List<YouTube.Video> fakeResults = Arrays.asList(
                new YouTube.Video("abcDEF_1234", "Hidden Video Title 1", "Hidden Channel 1", "https://i.ytimg.com/vi/abcDEF_1234/mqdefault.jpg"),
                new YouTube.Video("xyzUVW_5678", "Hidden Video Title 2", "Hidden Channel 2", "https://i.ytimg.com/vi/xyzUVW_5678/mqdefault.jpg"));
        Track track = new Track(Uri.parse("file:///track.opus"),
                "Neon Skyline [abcDEF_1234].opus", "Secret Artist Name", "Secret Album Name", 180_000);

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            AtomicReference<ThumbnailPicker> holder = new AtomicReference<>();
            scenario.onActivity(activity -> {
                ThumbnailPicker picker = new ThumbnailPicker(new Ui(activity), track,
                        query -> {
                            searchedQuery.set(query);
                            return fakeResults;
                        },
                        url -> tileBytes,
                        (video, preview) -> new Artwork.Cover(tileBytes, 160, 90),
                        (video, cover) -> {
                            pickedCover.set(cover);
                            pickedLatch.countDown();
                        });
                holder.set(picker);
                Button generate = findButton(picker.view(), "Generate thumbnails");
                assertNotNull("Generate thumbnails button must exist", generate);
                generate.performClick();
            });

            long deadline = SystemClock.elapsedRealtime() + 5_000;
            AtomicReference<View> firstTile = new AtomicReference<>();
            while (firstTile.get() == null && SystemClock.elapsedRealtime() < deadline) {
                scenario.onActivity(activity -> {
                    View tile = findByContentDescription(holder.get().view(), "Thumbnail candidate 1");
                    if (tile != null) firstTile.set(tile);
                });
                if (firstTile.get() == null) SystemClock.sleep(50);
            }

            assertEquals("Neon Skyline", searchedQuery.get());
            assertNotNull("First thumbnail candidate tile should render", firstTile.get());
            scenario.onActivity(activity -> {
                View root = holder.get().view();
                assertNotNull(findByContentDescription(root, "Thumbnail candidate 2"));
                assertNull("Grid must not display video titles", findTextContaining(root, "Hidden Video Title"));
                assertNull("Grid must not display channel names", findTextContaining(root, "Hidden Channel"));
                firstTile.get().performClick();
            });

            assertTrue("Tapping thumbnail should deliver cover to listener", pickedLatch.await(5, TimeUnit.SECONDS));
            assertNotNull(pickedCover.get());
            assertArrayEquals(tileBytes, pickedCover.get().jpeg());
            scenario.onActivity(activity -> holder.get().close());
        }
    }

    @Test public void thumbnailPickerRevealsFirstTwoLoadedTilesOncePerGeneration() throws Exception {
        byte[] image = cover(160, 90, Color.BLUE).jpeg();
        Track track = new Track(Uri.parse("file:///song.mp3"), "Song", "", "", 1000);
        List<YouTube.Video> results = Arrays.asList(
                new YouTube.Video("a", "", "", "first"),
                new YouTube.Video("b", "", "", ""),
                new YouTube.Video("c", "", "", ""),
                new YouTube.Video("d", "", "", "second"),
                new YouTube.Video("e", "", "", "last"));
        CountDownLatch second = new CountDownLatch(1), last = new CountDownLatch(1);
        AtomicReference<ThumbnailPicker> holder = new AtomicReference<>();
        AtomicReference<ScrollView> viewport = new AtomicReference<>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                Ui ui = new Ui(activity);
                ThumbnailPicker picker = new ThumbnailPicker(ui, track, query -> results, url -> {
                    try {
                        if ("second".equals(url)) second.await();
                        if ("last".equals(url)) last.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                    return image;
                }, (video, preview) -> null, (video, cover) -> {});
                holder.set(picker);
                LinearLayout body = ui.col();
                ui.gap(body, 210);
                body.addView(picker.view(), Ui.MATCH, Ui.WRAP);
                ui.gap(body, 240);
                ScrollView scroll = new ScrollView(activity);
                scroll.setVerticalFadingEdgeEnabled(false);
                viewport.set(scroll);
                scroll.addView(body, Ui.MATCH, Ui.WRAP);
                activity.addContentView(scroll, new ViewGroup.LayoutParams(ui.dp(220), ui.dp(270)));
                picker.generate();
            });
            ThumbnailPicker picker = holder.get();
            ScrollView scroll = viewport.get();
            try {
                awaitOnMain("First image did not load", () -> thumbnailLoaded(picker.view(), 1));
                scenario.onActivity(activity -> assertEquals("Do not reveal placeholders", 0, scroll.getScrollY()));
                second.countDown();
                BooleanSupplier pairRevealed = () -> {
                    View tile = findByContentDescription(picker.view(), "Thumbnail candidate 4");
                    if (tile == null) return false;
                    Rect bounds = new Rect();
                    tile.getDrawingRect(bounds);
                    scroll.offsetDescendantRectToMyCoords(tile, bounds);
                    return scroll.getScrollY() > 0 && bounds.bottom == scroll.getScrollY() + scroll.getHeight();
                };
                awaitOnMain("First pair was not revealed before the last result", pairRevealed);
                scenario.onActivity(activity -> {
                    Button generate = findButton(picker.view(), "Generate thumbnails");
                    Rect bounds = new Rect();
                    generate.getDrawingRect(bounds);
                    scroll.offsetDescendantRectToMyCoords(generate, bounds);
                    assertTrue("Keep Generate in view", bounds.top >= scroll.getScrollY());
                    scroll.scrollTo(0, 0);
                });
                last.countDown();
                awaitOnMain("Last image did not load", () -> thumbnailLoaded(picker.view(), 5));
                scenario.onActivity(activity -> {
                    assertEquals("Later results must not undo a manual scroll", 0, scroll.getScrollY());
                    picker.generate();
                });
                awaitOnMain("Cached results were not revealed", pairRevealed);
            } finally {
                scenario.onActivity(activity -> picker.close());
            }
        }
    }

    @Test public void thumbnailRevealScrollsGraduallyAndYieldsToManualMovement() {
        AtomicReference<ScrollView> viewport = new AtomicReference<>();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                ScrollView scroll = new ScrollView(activity);
                scroll.setPadding(0, 10, 0, 10);
                View content = new View(activity);
                content.setMinimumHeight(600);
                scroll.addView(content, Ui.MATCH, Ui.WRAP);
                activity.addContentView(scroll, new ViewGroup.LayoutParams(200, 200));
                viewport.set(scroll);
            });
            ScrollView scroll = viewport.get();
            awaitOnMain("Scroll view was not laid out", () -> scroll.isShown() && scroll.isLaidOut());
            scenario.onActivity(activity -> {
                assertNull(ThumbnailPicker.scrollToReveal(scroll, new Rect(0, 10, 100, 190)));
                Rect target = new Rect(0, 190, 100, 290);
                ValueAnimator motion = ThumbnailPicker.scrollToReveal(scroll, target);
                if (ValueAnimator.areAnimatorsEnabled()) {
                    // Drive frames on the main thread without depending on device frame rate.
                    assertNotNull(motion);
                    assertEquals(0, scroll.getScrollY());
                    motion.setCurrentFraction(0.5f);
                    assertTrue(scroll.getScrollY() > 0 && scroll.getScrollY() < 100);
                    scroll.scrollTo(0, 0);
                    motion.setCurrentFraction(0.75f);
                    assertFalse(motion.isStarted());
                    assertEquals("Manual scroll must win", 0, scroll.getScrollY());
                    scroll.setSmoothScrollingEnabled(false);
                    assertNull(ThumbnailPicker.scrollToReveal(scroll, target));
                }
                assertEquals("Reveal just to the padded edge", 100, scroll.getScrollY());
            });
        }
    }

    private boolean thumbnailLoaded(View root, int number) {
        ViewGroup tile = (ViewGroup) findByContentDescription(root, "Thumbnail candidate " + number);
        return tile != null && ((ImageView) tile.getChildAt(0)).getDrawable() instanceof BitmapDrawable;
    }

    private void awaitOnMain(String failure, BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        boolean[] done = {false};
        do {
            instr.runOnMainSync(() -> done[0] = condition.getAsBoolean());
            if (done[0]) {
                instr.waitForIdleSync();
                return;
            }
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail(failure);
    }

    @Test public void thumbnailPickerRecordsSearchAndImageFailureLogs() throws Exception {
        Track track = new Track(Uri.parse("file:///fail.mp3"), "Broken Signal.mp3", "Artist", "Album", 1000);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            AtomicReference<ThumbnailPicker> holder = new AtomicReference<>();
            scenario.onActivity(activity -> {
                ThumbnailPicker picker = new ThumbnailPicker(new Ui(activity), track,
                        query -> { throw new IOException("Simulated network timeout"); },
                        url -> { throw new IOException("Unused"); },
                        (video, preview) -> null,
                        (video, cover) -> {});
                holder.set(picker);
                picker.generate();
            });

            long deadline = SystemClock.elapsedRealtime() + 5_000;
            List<String> captured = Collections.emptyList();
            while (captured.isEmpty() && SystemClock.elapsedRealtime() < deadline) {
                AtomicReference<List<String>> snapshot = new AtomicReference<>(Collections.emptyList());
                scenario.onActivity(activity -> snapshot.set(holder.get().logs()));
                captured = snapshot.get();
                if (captured.isEmpty()) SystemClock.sleep(50);
            }
            assertFalse("Expected failure log to be captured", captured.isEmpty());
            assertTrue(captured.get(0).contains("Simulated network timeout"));
            scenario.onActivity(activity -> holder.get().close());
        }
    }

    private record Tags(String duration, String title, String artist, String album, byte[] picture) {}

    private static Tags readTags(File file) throws Exception {
        try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(file.getAbsolutePath());
            return new Tags(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION),
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    retriever.getEmbeddedPicture());
        }
    }

    private byte[] picture(Uri song) throws Exception {
        try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(ctx, song);
            return retriever.getEmbeddedPicture();
        }
    }

    private static Artwork.Cover cover(int width, int height, int color) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out));
        bitmap.recycle();
        return new Artwork.Cover(out.toByteArray(), width, height);
    }

    private File asset(String name) throws Exception {
        File file = new File(work, name);
        try (InputStream in = instr.getContext().getAssets().open("audio/" + name)) {
            Files.copy(in, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }

    private Uri publish(String asset, String mime) throws Exception {
        instr.getUiAutomation().grantRuntimePermission(ctx.getPackageName(), Build.VERSION.SDK_INT >= 33
                ? "android.permission.READ_MEDIA_AUDIO" : "android.permission.READ_EXTERNAL_STORAGE");
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, "AkulaEmbed" + UUID.randomUUID().toString().substring(0, 8)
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
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            assertEquals(1, ctx.getContentResolver().update(download, v, null, null));
            published = true;
            return ContentUris.withAppendedId(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    ContentUris.parseId(download));
        } finally {
            if (!published) ctx.getContentResolver().delete(download, null, null);
        }
    }

    private Library.Scan awaitMediaStore(Uri song) {
        long deadline = SystemClock.elapsedRealtime() + 15_000;
        while (true) {
            Library.Scan scan = Library.media(ctx.getContentResolver(), song, new CancellationSignal());
            Track track = scan.byUri().get(song.toString());
            if (track != null && track.duration() > 0) return scan;
            if (SystemClock.elapsedRealtime() > deadline) throw new AssertionError("MediaStore did not index " + song);
            SystemClock.sleep(100);
        }
    }

    private static byte[] samples(File file) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            return hashAudioTrack(extractor);
        } finally { extractor.release(); }
    }

    private byte[] samples(Uri uri) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(ctx, uri, null);
            return hashAudioTrack(extractor);
        } finally { extractor.release(); }
    }

    private static byte[] hashAudioTrack(MediaExtractor extractor) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        int audioTrack = -1;
        for (int i = 0; i < extractor.getTrackCount() && audioTrack < 0; i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) audioTrack = i;
        }
        assertTrue("No audio track found", audioTrack >= 0);
        extractor.selectTrack(audioTrack);
        int packets = 0;
        while (extractor.getSampleSize() >= 0) {
            ByteBuffer packet = ByteBuffer.allocate(Math.toIntExact(extractor.getSampleSize()));
            assertEquals(packet.capacity(), extractor.readSampleData(packet, 0));
            digest.update(packet.array());
            digest.update(ByteBuffer.allocate(Long.BYTES).putLong(extractor.getSampleTime()).array());
            packets++;
            if (!extractor.advance()) break;
        }
        assertTrue("No encoded audio packets found", packets > 0);
        return digest.digest();
    }

    private static Button findButton(View root, String text) {
        if (root instanceof Button button && button.getText() != null && text.contentEquals(button.getText())) return button;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = findButton(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View findByContentDescription(View root, String desc) {
        if (root.getContentDescription() != null && desc.contentEquals(root.getContentDescription())) return root;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findByContentDescription(group.getChildAt(i), desc);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static TextView findTextContaining(View root, String needle) {
        if (root instanceof TextView tv && tv.getText() != null && tv.getText().toString().contains(needle)) return tv;
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findTextContaining(group.getChildAt(i), needle);
                if (found != null) return found;
            }
        }
        return null;
    }
}
