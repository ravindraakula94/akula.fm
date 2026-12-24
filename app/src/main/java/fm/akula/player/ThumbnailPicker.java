package fm.akula.player;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewParent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import org.json.JSONException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The covers to choose from in Info: the song's own first, then thumbnails that a YouTube search for its title finds.
 * Nothing is sent to YouTube until that search is tapped.
 */
final class ThumbnailPicker {
    private static final int MAX_CANDIDATES = 12;
    private static final int THUMBNAIL_MAX_DIM = 360;
    private static final String OWN = "own";

    interface Search {
        List<YouTube.Video> search(String query) throws IOException, JSONException;
    }

    interface ImageFetcher {
        byte[] fetch(String url) throws IOException;
    }

    interface CoverFetcher {
        Artwork.Cover fetch(YouTube.Video video, Bitmap preview) throws IOException;
    }

    interface Listener {
        /** {@code video} is null when the cover is one the song had before. */
        void onPickCover(YouTube.Video video, Artwork.Cover cover);
        /** A cover was tapped, and this is how the grid shows it. */
        default void onTap(Bitmap shown) {}
        /** The tapped cover couldn't be downloaded. */
        default void onMissing(String why) {}
        default void onRetry() {}
        default void onLog(String text) {}
    }

    /** A cover the song has had since the sheet opened. {@code full} is null for the sleeve of a song without one. */
    private record Kept(String id, Bitmap picture, Artwork.Cover full) {}

    private final Ui ui;
    private final Search search;
    private final ImageFetcher imageFetcher;
    private final CoverFetcher coverFetcher;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService control = Executors.newSingleThreadExecutor();
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final List<Future<?>> imageTasks = new ArrayList<>();
    private final LruCache<String, Bitmap> cache = new LruCache<>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private final List<String> logLines = new ArrayList<>();
    private final Map<String, TileView> tilesById = new HashMap<>();
    private final List<TileView> firstResults = new ArrayList<>(2);
    private final List<Kept> kept = new ArrayList<>();

    private final LinearLayout root;
    final AskLine ask;
    private final LinearLayout appOnly;
    private final TextView problem;
    private final LinearLayout grid;
    private final Button findButton;

    private Track track;
    private Future<?> activeTask;
    private List<YouTube.Video> candidates = Collections.emptyList();
    private String selectedId = "", savingId = "";
    private Artwork.Cover chosen, saving;
    private int generation;
    private int pendingImages;
    private int revealStartY;
    private ValueAnimator revealScroll;
    private boolean busy, waiting;
    private boolean closed;

    ThumbnailPicker(Ui ui, Track track, Listener listener) {
        this(ui, track, new YouTube()::search, VideoResults::fetch, Artwork::cover, listener);
    }

    ThumbnailPicker(Ui ui, Track track, Search search, ImageFetcher imageFetcher,
                    CoverFetcher coverFetcher, Listener listener) {
        this.ui = ui;
        this.track = track;
        this.search = search;
        this.imageFetcher = imageFetcher;
        this.coverFetcher = coverFetcher;
        this.listener = listener;

        root = ui.col();
        ask = new AskLine(ui, "Which cover?");
        ask.item("Cover log", () -> listener.onLog("\u2022 " + String.join("\n\u2022 ", logLines)));
        ask.menu(false);
        root.addView(ask);

        appOnly = ui.block(14);
        problem = ui.text("", 14, Ui.SOFT);
        appOnly.addView(problem);
        ui.gap(appOnly, 10);
        Button retry = ui.pill("Try again", false, () -> { if (!busy) listener.onRetry(); });
        retry.setBackground(ui.press(Ui.BG, 14));
        appOnly.addView(retry, Ui.MATCH, Ui.WRAP);
        appOnly.setVisibility(View.GONE);
        LinearLayout.LayoutParams noticeLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        noticeLp.bottomMargin = ui.dp(12);
        root.addView(appOnly, noticeLp);

        grid = ui.col();
        grid.setClipChildren(false);
        grid.setVisibility(View.GONE);
        // The ring around the chosen cover reaches past its picture, so the pictures line up with everything else.
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        gridLp.setMargins(-ring(), -ring(), -ring(), -ring());
        root.addView(grid, gridLp);
        // The rings also reach into the question's line, which would make a screen reader start with the covers.
        grid.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        Ui.readAfter(grid, ask.text);

        findButton = ui.pill("Find covers on YouTube", false, this::generate);
        LinearLayout.LayoutParams findLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        findLp.topMargin = ui.dp(12);
        root.addView(findButton, findLp);
    }

    View view() { return root; }

    List<String> logs() { return Collections.unmodifiableList(new ArrayList<>(logLines)); }

    boolean busy() { return busy; }

    private int ring() { return Math.round(ui.dp(5) / 2f); }

    static int columnCount(int screenWidthDp) { return screenWidthDp >= 520 ? 3 : 2; }

    /** Puts the cover the song has now first in the grid. {@code full} is null when it's only the app's sleeve. */
    void own(Bitmap picture, Artwork.Cover full) {
        kept.clear();
        kept.add(new Kept(OWN, picture, full));
        if (selectedId.isEmpty()) selectedId = OWN;
        tilesById.remove(OWN);
        renderGrid();
    }

    /** The search uses the song's title, so another title can find other covers. */
    void song(Track next) {
        String before = CoverEmbedder.searchQuery(track);
        track = next;
        if (!before.equals(CoverEmbedder.searchQuery(next))) findButton.setVisibility(View.VISIBLE);
    }

    /** Tells whether the file still has to get its cover, and why it couldn't, if it couldn't. */
    void file(boolean waiting, String why) {
        this.waiting = waiting && why.isEmpty();
        problem.setText("Saved in the app only. " + why.replaceFirst(" Retry in (?:Song details|Info)\\.$", ""));
        appOnly.setVisibility(why.isEmpty() ? View.GONE : View.VISIBLE);
        if (!busy) setStatus("");
    }

    /** Decodes raw image bytes into a memory-bounded thumbnail bitmap. */
    static Bitmap decodeDownsampled(byte[] bytes, int maxDim) {
        if (bytes == null || bytes.length == 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
        int sample = 1;
        int largest = Math.max(opts.outWidth, opts.outHeight);
        while (largest / (sample * 2) >= maxDim) sample *= 2;
        opts.inSampleSize = sample;
        opts.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    /** Searches YouTube with ONLY the song's cleaned title. */
    void generate() {
        if (closed || busy) return;
        String query = CoverEmbedder.searchQuery(track);
        cancel();
        logLines.clear();
        renderLogs();
        // The song has this one now, so it stays while the other results make room for new ones.
        for (YouTube.Video video : candidates) if (video.id().equals(selectedId) && chosen != null)
            kept.add(new Kept(video.id(), cached(video), chosen));
        candidates = Collections.emptyList();
        renderGrid();
        if (query.isEmpty()) {
            addLog("Track has no title to search for thumbnails.");
            setStatus("This song has no title to search for.");
            return;
        }
        int ticket = generation;
        // Let removing the previous grid clamp the scroll position before watching for user movement.
        if (root.isAttachedToWindow()) {
            OneShotPreDrawListener.add(root, () -> {
                if (ticket != generation) return;
                ScrollView scroll = scrollParent();
                if (scroll != null) revealStartY = scroll.getScrollY();
            });
        }
        findButton.setEnabled(false);
        findButton.setAlpha(.5f);
        setStatus("Looking for covers...");
        activeTask = control.submit(() -> {
            try {
                List<YouTube.Video> found = search.search(query);
                List<YouTube.Video> trimmed = found == null ? Collections.emptyList()
                        : found.subList(0, Math.min(found.size(), MAX_CANDIDATES));
                main.post(() -> {
                    if (closed || ticket != generation) return;
                    candidates = new ArrayList<>(trimmed);
                    candidates.removeIf(video -> kept.stream().anyMatch(own -> own.id.equals(video.id())));
                    renderGrid();
                    if (candidates.isEmpty()) {
                        addLog("YouTube returned no thumbnail candidates for \"" + query + "\".");
                        setStatus("No covers found.");
                    } else {
                        findButton.setVisibility(View.GONE);
                        setStatus("");
                        loadThumbnails(ticket, candidates);
                    }
                });
            } catch (IOException | JSONException | RuntimeException e) {
                String reason = e.getMessage() == null || e.getMessage().trim().isEmpty()
                        ? e.getClass().getSimpleName() : e.getMessage().trim();
                main.post(() -> {
                    if (closed || ticket != generation) return;
                    updateInteractivity();
                    addLog("Thumbnail search failed: " + reason);
                    setStatus("Couldn't search for covers. Try again.");
                });
            }
        });
    }

    /** Ignores taps while a cover is saved. {@code status} takes the question's place, unless it's empty. */
    void setBusy(boolean active, String status) {
        busy = active;
        updateInteractivity();
        setStatus(status);
    }

    /** {@code has} tells whether the song has the tapped cover now, even if only inside the app. */
    void finish(CoverEmbedder.Outcome outcome, boolean has) {
        if (closed || outcome == null) return;
        appendLogs(outcome.log());
        if (outcome.status() == CoverEmbedder.Status.NEEDS_CONSENT) {
            setBusy(true, "Waiting for Android's permission...");
            return;
        }
        if (has && !savingId.isEmpty()) {
            selectedId = savingId;
            chosen = saving;
            // The app can't take a cover out of a file again, so the sleeve is no longer a choice.
            kept.removeIf(own -> own.full == null);
        }
        savingId = "";
        saving = null;
        setBusy(false, has || outcome.status() == CoverEmbedder.Status.EMBEDDED ? ""
                : outcome.status() == CoverEmbedder.Status.UNSUPPORTED ? "This kind of file can't hold a cover." : outcome.message());
        renderGrid();
    }

    void appendLogs(List<String> lines) {
        if (lines == null || lines.isEmpty()) return;
        for (String line : lines) {
            if (line != null && !line.trim().isEmpty()) logLines.add(line.trim());
        }
        renderLogs();
    }

    /** Cancels in-flight searches and image loading. */
    void cancel() {
        generation++;
        firstResults.clear();
        if (revealScroll != null) {
            revealScroll.cancel();
            revealScroll = null;
        }
        // A cover that was tapped is still saved after the sheet closes.
        if (activeTask != null && savingId.isEmpty()) {
            activeTask.cancel(true);
            activeTask = null;
        }
        for (Future<?> task : imageTasks) task.cancel(true);
        imageTasks.clear();
    }

    /** Permanently releases executors and cached bitmaps when the host dialog closes. */
    void close() {
        closed = true;
        cancel();
        if (savingId.isEmpty()) control.shutdownNow(); else control.shutdown();
        images.shutdownNow();
        cache.evictAll();
    }

    private void loadThumbnails(int ticket, List<YouTube.Video> videos) {
        pendingImages = videos.size();
        for (int i = 0; i < videos.size(); i++) {
            final int index = i;
            final YouTube.Video video = videos.get(i);
            final String url = video.thumbnail();
            if (url == null || url.isEmpty()) {
                addLog("Thumbnail " + (index + 1) + ": missing thumbnail URL.");
                finishThumbnail(ticket, video, null);
                continue;
            }
            Bitmap existing = cache.get(url);
            if (existing != null) {
                finishThumbnail(ticket, video, existing);
                continue;
            }
            imageTasks.add(images.submit(() -> {
                try {
                    byte[] raw = imageFetcher.fetch(url);
                    Bitmap bitmap = decodeDownsampled(raw, THUMBNAIL_MAX_DIM);
                    if (bitmap == null) throw new IOException("Unreadable thumbnail image.");
                    main.post(() -> {
                        if (closed || ticket != generation) return;
                        cache.put(url, bitmap);
                        finishThumbnail(ticket, video, bitmap);
                    });
                } catch (IOException | RuntimeException e) {
                    if (Thread.currentThread().isInterrupted()) return;
                    String reason = e.getMessage() == null || e.getMessage().trim().isEmpty()
                            ? e.getClass().getSimpleName() : e.getMessage().trim();
                    main.post(() -> {
                        if (closed || ticket != generation) return;
                        addLog("Thumbnail " + (index + 1) + ": " + reason);
                        finishThumbnail(ticket, video, null);
                    });
                }
            }));
        }
    }

    private void finishThumbnail(int ticket, YouTube.Video video, Bitmap bitmap) {
        pendingImages--;
        TileView tile = tilesById.get(video.id());
        boolean loaded = tile != null && bitmap != null;
        if (loaded) tile.setBitmap(bitmap);
        if (firstResults.size() == 2) return;
        if (loaded && !firstResults.contains(tile)) firstResults.add(tile);
        if (firstResults.isEmpty() || (firstResults.size() < 2 && pendingImages > 0)) return;
        if (!grid.isAttachedToWindow()) return;

        // Cached images can arrive before the new rows have been measured.
        OneShotPreDrawListener.add(firstResults.get(0), () -> {
            if (closed || ticket != generation || !grid.isShown()) return;
            ScrollView scroll = scrollParent();
            if (scroll == null || scroll.getScrollY() != revealStartY) return;
            Rect target = new Rect(), bounds = new Rect();
            for (TileView result : firstResults) {
                result.getDrawingRect(bounds);
                scroll.offsetDescendantRectToMyCoords(result, bounds);
                target.union(bounds);
            }
            target.bottom += scroll.getVerticalFadingEdgeLength();
            revealScroll = scrollToReveal(scroll, target);
        });
    }

    private ScrollView scrollParent() {
        for (ViewParent parent = root.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollView scroll) return scroll;
        }
        return null;
    }

    static ValueAnimator scrollToReveal(ScrollView scroll, Rect target) {
        int start = scroll.getScrollY();
        int top = start + scroll.getPaddingTop();
        int bottom = start + scroll.getHeight() - scroll.getPaddingBottom();
        int dy;
        if (target.bottom > bottom && target.top > top) {
            dy = Math.min(target.bottom - bottom, target.top - top);
        } else if (target.top < top && target.bottom < bottom) {
            dy = Math.max(target.top - top, target.bottom - bottom);
        } else {
            return null;
        }
        if (!ValueAnimator.areAnimatorsEnabled() || !scroll.isSmoothScrollingEnabled()) {
            scroll.scrollBy(0, dy);
            return null;
        }

        // ScrollView.smoothScrollBy can jump instead when requests arrive close together.
        ValueAnimator motion = ValueAnimator.ofInt(start, start + dy);
        motion.setDuration(320);
        motion.setInterpolator(new DecelerateInterpolator());
        motion.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            private int expectedY = start;

            @Override public void onAnimationUpdate(ValueAnimator animation) {
                // Yield to touch, keyboard and accessibility scrolling without replacing host listeners.
                if (!scroll.isShown() || scroll.getScrollY() != expectedY) {
                    animation.cancel();
                    return;
                }
                expectedY = (int) animation.getAnimatedValue();
                scroll.scrollTo(scroll.getScrollX(), expectedY);
            }
        });
        motion.start();
        return motion;
    }

    private Bitmap cached(YouTube.Video video) {
        String url = video.thumbnail();
        return url == null || url.isEmpty() ? null : cache.get(url);
    }

    private void pick(String id, Bitmap shown) {
        savingId = id;
        tilesById.get(id).setSaving(true);
        setBusy(true, "Saving the cover...");
        if (shown != null) listener.onTap(shown);
    }

    private void selectCandidate(YouTube.Video video) {
        if (closed || busy || video.id().equals(selectedId)) return;
        final Bitmap preview = cached(video);
        if (activeTask != null) activeTask.cancel(true);
        pick(video.id(), preview);
        activeTask = control.submit(() -> {
            try {
                Artwork.Cover cover = coverFetcher.fetch(video, preview);
                if (cover == null || cover.jpeg() == null || cover.jpeg().length == 0) {
                    throw new IOException("No cover image was available for this thumbnail.");
                }
                main.post(() -> {
                    saving = cover;
                    listener.onPickCover(video, cover);
                });
            } catch (IOException | RuntimeException e) {
                String reason = e.getMessage() == null || e.getMessage().trim().isEmpty()
                        ? e.getClass().getSimpleName() : e.getMessage().trim();
                main.post(() -> {
                    addLog("Cover download failed: " + reason);
                    savingId = "";
                    setBusy(false, "");
                    renderGrid();
                    listener.onMissing("Couldn't download this cover. Try again.");
                });
            }
        });
    }

    private void putBack(Kept cover) {
        if (closed || busy || cover.full == null || cover.id.equals(selectedId)) return;
        pick(cover.id, cover.picture);
        saving = cover.full;
        listener.onPickCover(null, cover.full);
    }

    /** Tiles that are still wanted keep their pictures, which the cache may have dropped by now. */
    private void renderGrid() {
        for (int i = 0; i < grid.getChildCount(); i++) ((LinearLayout) grid.getChildAt(i)).removeAllViews();
        grid.removeAllViews();
        Map<String, TileView> before = new HashMap<>(tilesById);
        tilesById.clear();
        List<TileView> tiles = new ArrayList<>();
        for (Kept cover : kept) {
            TileView tile = before.get(cover.id);
            if (tile == null) {
                tile = new TileView(!cover.id.equals(OWN) ? "Chosen cover" : cover.full == null ? "No cover" : "This song's cover");
                tile.setBitmap(cover.picture);
            }
            tile.setOnClickListener(v -> putBack(cover));
            tilesById.put(cover.id, tile);
            tiles.add(tile);
        }
        for (int i = 0; i < candidates.size(); i++) {
            YouTube.Video video = candidates.get(i);
            TileView tile = before.get(video.id());
            if (tile == null) tile = new TileView("Cover " + (i + 1) + (video.title().isEmpty() ? "" : ", " + video.title()));
            tile.setOnClickListener(v -> selectCandidate(video));
            tilesById.put(video.id(), tile);
            tiles.add(tile);
        }
        tilesById.forEach((id, tile) -> {
            tile.setChosen(id.equals(selectedId));
            tile.setSaving(id.equals(savingId));
        });
        updateInteractivity();
        grid.setVisibility(tiles.isEmpty() ? View.GONE : View.VISIBLE);
        int columns = columnCount(ui.ctx.getResources().getConfiguration().screenWidthDp), gap = ui.dp(10) - 2 * ring();
        for (int from = 0; from < tiles.size(); from += columns) {
            LinearLayout row = new LinearLayout(ui.ctx);
            row.setBaselineAligned(false);
            for (int col = 0; col < columns; col++) {
                View cell = from + col < tiles.size() ? tiles.get(from + col) : new View(ui.ctx);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.WRAP, 1f);
                if (col > 0) lp.setMarginStart(gap);
                row.addView(cell, lp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
            if (from > 0) rowLp.topMargin = gap;
            grid.addView(row, rowLp);
        }
    }

    private void updateInteractivity() {
        findButton.setEnabled(!busy);
        findButton.setAlpha(busy ? 0.5f : 1f);
    }

    private void setStatus(String message) {
        ask.say(message.isEmpty() && waiting ? "The file updates after this song stops playing." : message);
    }

    private void addLog(String line) {
        if (line == null || line.trim().isEmpty()) return;
        logLines.add(line.trim());
        renderLogs();
    }

    private void renderLogs() { ask.menu(!logLines.isEmpty()); }

    /** A square picture. The chosen one has a mint ring around it and a tick. */
    private final class TileView extends FrameLayout {
        private final ImageView image;
        private final ChoiceList.Mark tick = new ChoiceList.Mark(ui);
        private final View spinner = ChoiceList.ring(ui);
        private boolean on;

        TileView(String name) {
            super(ui.ctx);
            setFocusable(true);
            setScreenReaderFocusable(true);
            setContentDescription(name);
            int edge = ring();
            image = new ImageView(ui.ctx);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            image.setBackground(ui.shape(Ui.PANEL, 14));
            image.setClipToOutline(true);
            LayoutParams inside = new LayoutParams(Ui.MATCH, Ui.MATCH);
            inside.setMargins(edge, edge, edge, edge);
            addView(image, inside);
            LayoutParams corner = new LayoutParams(ui.dp(22), ui.dp(22), Gravity.TOP | Gravity.END);
            corner.setMargins(0, edge + ui.dp(9), edge + ui.dp(9), 0);
            addView(tick, corner);
            addView(spinner, new LayoutParams(ui.dp(34), ui.dp(34), Gravity.CENTER));
            setForeground(new InsetDrawable(ui.press(Color.TRANSPARENT, 14), edge));
            tick.setVisibility(INVISIBLE);
            setBitmap(null);
        }

        void setBitmap(Bitmap bitmap) {
            image.setScaleType(bitmap == null ? ImageView.ScaleType.CENTER : ImageView.ScaleType.CENTER_CROP);
            if (bitmap == null) image.setImageDrawable(new Glyph(ui.dp(20), Glyph.Mark.DISCOVER, Ui.SOFT));
            else image.setImageBitmap(bitmap);
        }

        void setChosen(boolean chosen) {
            on = chosen;
            tick.setVisibility(on ? VISIBLE : INVISIBLE);
            tick.set(on, false);
            GradientDrawable around = null;
            if (on) {
                around = ui.shape(Color.TRANSPARENT, 17);
                around.setStroke(ring(), Ui.MINT);
            }
            setBackground(around);
            ViewCompat.setStateDescription(this, on ? "Selected" : "Not selected");
        }

        void setSaving(boolean saving) {
            spinner.setVisibility(saving ? VISIBLE : INVISIBLE);
            image.setAlpha(saving ? .45f : 1);
            if (saving) ViewCompat.setStateDescription(this, "Saving");
        }

        @Override public CharSequence getAccessibilityClassName() { return RadioButton.class.getName(); }

        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setCheckable(true);
            info.setChecked(on);
        }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int size = MeasureSpec.makeMeasureSpec(Math.max(ui.dp(48), MeasureSpec.getSize(widthSpec)), MeasureSpec.EXACTLY);
            super.onMeasure(size, size);
        }
    }
}
