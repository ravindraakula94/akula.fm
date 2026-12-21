package fm.akula.player;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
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
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.OneShotPreDrawListener;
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
 * Embeddable Song Details section that searches YouTube by track title only and renders
 * just the candidate thumbnails in a clean grid so the user can pick one to embed.
 */
final class ThumbnailPicker {
    private static final int MAX_CANDIDATES = 12;
    private static final int THUMBNAIL_MAX_DIM = 360;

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
        void onPickCover(YouTube.Video video, Artwork.Cover cover);
    }

    private final Ui ui;
    private final Track track;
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

    private final LinearLayout root;
    private final Button generateButton;
    private final TextView statusView;
    private final LinearLayout grid;
    private final TextView logToggle;
    private final TextView logBody;

    private Future<?> activeTask;
    private List<YouTube.Video> candidates = Collections.emptyList();
    private String selectedId = "";
    private int generation;
    private int pendingImages;
    private int revealStartY;
    private ValueAnimator revealScroll;
    private boolean busy;
    private boolean logExpanded;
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
        generateButton = ui.pill("Generate thumbnails", false, this::generate);
        root.addView(generateButton, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));

        statusView = ui.text("", 13, Ui.SOFT);
        statusView.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusView.setVisibility(View.GONE);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        statusLp.topMargin = ui.dp(6);
        root.addView(statusView, statusLp);

        grid = ui.col();
        grid.setVisibility(View.GONE);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        gridLp.topMargin = ui.dp(8);
        root.addView(grid, gridLp);

        logToggle = ui.text("", 13, Ui.SOFT);
        logToggle.setMinimumHeight(ui.dp(48));
        logToggle.setGravity(Gravity.CENTER_VERTICAL);
        logToggle.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), ui.dp(6));
        logToggle.setBackground(ui.press(Color.TRANSPARENT, 10));
        logToggle.setFocusable(true);
        logToggle.setVisibility(View.GONE);
        logToggle.setAccessibilityDelegate(buttonDelegate());
        logToggle.setOnClickListener(v -> {
            logExpanded = !logExpanded;
            renderLogs();
        });
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        toggleLp.topMargin = ui.dp(4);
        root.addView(logToggle, toggleLp);

        logBody = ui.text("", 12, Ui.SOFT);
        logBody.setTypeface(Typeface.MONOSPACE);
        logBody.setBackground(ui.shape(Ui.PANEL, 12));
        ui.pad(logBody, 12, 10);
        logBody.setVisibility(View.GONE);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        logLp.topMargin = ui.dp(4);
        root.addView(logBody, logLp);
    }

    View view() { return root; }

    List<String> logs() { return Collections.unmodifiableList(new ArrayList<>(logLines)); }

    static int columnCount(int screenWidthDp) { return screenWidthDp >= 520 ? 3 : 2; }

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

    /** Triggers a YouTube search using ONLY the track's cleaned title. */
    void generate() {
        if (closed || busy) return;
        String query = CoverEmbedder.searchQuery(track);
        cancel();
        logLines.clear();
        logExpanded = false;
        renderLogs();
        selectedId = "";
        candidates = Collections.emptyList();
        renderGrid();
        if (query.isEmpty()) {
            addLog("Track has no title to search for thumbnails.");
            setStatus("Track has no title to search.");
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
        setStatus("Searching thumbnails\u2026");
        activeTask = control.submit(() -> {
            try {
                List<YouTube.Video> found = search.search(query);
                List<YouTube.Video> trimmed = found == null ? Collections.emptyList()
                        : found.subList(0, Math.min(found.size(), MAX_CANDIDATES));
                main.post(() -> {
                    if (closed || ticket != generation) return;
                    candidates = new ArrayList<>(trimmed);
                    renderGrid();
                    if (candidates.isEmpty()) {
                        addLog("YouTube returned no thumbnail candidates for \"" + query + "\".");
                        setStatus("No thumbnails found.");
                    } else {
                        setStatus("Tap a thumbnail to embed as cover.");
                        loadThumbnails(ticket, candidates);
                    }
                });
            } catch (IOException | JSONException | RuntimeException e) {
                String reason = e.getMessage() == null || e.getMessage().trim().isEmpty()
                        ? e.getClass().getSimpleName() : e.getMessage().trim();
                main.post(() -> {
                    if (closed || ticket != generation) return;
                    addLog("Thumbnail search failed: " + reason);
                    setStatus("Thumbnail search failed.");
                });
            }
        });
    }

    /** Updates busy/status state from the host after embedding or permission prompts. */
    void setBusy(boolean active, String statusMessage) {
        busy = active;
        updateInteractivity();
        if (statusMessage != null) setStatus(statusMessage);
    }

    /** Applies the result of {@link CoverEmbedder#embed} to status, busy state, and diagnostic logs. */
    void finishEmbed(CoverEmbedder.Outcome outcome) {
        if (closed || outcome == null) return;
        appendLogs(outcome.log());
        if (outcome.status() == CoverEmbedder.Status.NEEDS_CONSENT) {
            busy = true;
            updateInteractivity();
            setStatus(outcome.message().isEmpty() ? "Waiting for Android write permission\u2026" : outcome.message());
            return;
        }
        busy = false;
        updateInteractivity();
        setStatus(outcome.message());
    }

    void appendLogs(List<String> lines) {
        if (lines == null || lines.isEmpty()) return;
        for (String line : lines) {
            if (line != null && !line.trim().isEmpty()) logLines.add(line.trim());
        }
        renderLogs();
    }

    /** Cancels in-flight search, image loading, and cover fetch tasks. */
    void cancel() {
        generation++;
        firstResults.clear();
        if (revealScroll != null) {
            revealScroll.cancel();
            revealScroll = null;
        }
        if (activeTask != null) {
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
        control.shutdownNow();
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

    private void selectCandidate(YouTube.Video video) {
        if (closed || busy) return;
        selectedId = video.id();
        updateSelectionBorders();
        busy = true;
        updateInteractivity();
        setStatus("Embedding cover\u2026");

        final int ticket = generation;
        final Bitmap preview = video.thumbnail() == null || video.thumbnail().isEmpty()
                ? null : cache.get(video.thumbnail());
        if (activeTask != null) activeTask.cancel(true);
        activeTask = control.submit(() -> {
            try {
                Artwork.Cover cover = coverFetcher.fetch(video, preview);
                if (cover == null || cover.jpeg() == null || cover.jpeg().length == 0) {
                    throw new IOException("No cover image was available for this thumbnail.");
                }
                main.post(() -> {
                    if (closed || ticket != generation) return;
                    if (listener != null) listener.onPickCover(video, cover);
                    else {
                        busy = false;
                        updateInteractivity();
                    }
                });
            } catch (IOException | RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) return;
                String reason = e.getMessage() == null || e.getMessage().trim().isEmpty()
                        ? e.getClass().getSimpleName() : e.getMessage().trim();
                main.post(() -> {
                    if (closed || ticket != generation) return;
                    busy = false;
                    updateInteractivity();
                    addLog("Cover download failed: " + reason);
                    setStatus("Could not download cover image.");
                });
            }
        });
    }

    private void renderGrid() {
        grid.removeAllViews();
        tilesById.clear();
        if (candidates.isEmpty()) {
            grid.setVisibility(View.GONE);
            return;
        }
        grid.setVisibility(View.VISIBLE);
        int columns = columnCount(ui.ctx.getResources().getConfiguration().screenWidthDp);
        int gap = ui.dp(8);
        for (int rowStart = 0; rowStart < candidates.size(); rowStart += columns) {
            LinearLayout row = new LinearLayout(ui.ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            for (int col = 0; col < columns; col++) {
                int index = rowStart + col;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.WRAP, 1f);
                if (col > 0) lp.setMarginStart(gap);
                if (index < candidates.size()) {
                    YouTube.Video video = candidates.get(index);
                    TileView tile = new TileView(index);
                    tile.setSelectedState(video.id().equals(selectedId));
                    tile.setEnabled(!busy);
                    tile.setOnClickListener(v -> selectCandidate(video));
                    tilesById.put(video.id(), tile);
                    row.addView(tile, lp);
                } else {
                    View spacer = new View(ui.ctx);
                    spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    row.addView(spacer, lp);
                }
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
            if (rowStart > 0) rowLp.topMargin = gap;
            grid.addView(row, rowLp);
        }
    }

    private void updateSelectionBorders() {
        for (Map.Entry<String, TileView> entry : tilesById.entrySet()) {
            entry.getValue().setSelectedState(entry.getKey().equals(selectedId));
        }
    }

    private void updateInteractivity() {
        generateButton.setEnabled(!busy);
        generateButton.setAlpha(busy ? 0.5f : 1f);
        for (TileView tile : tilesById.values()) {
            tile.setEnabled(!busy);
            tile.setAlpha(busy ? 0.72f : 1f);
        }
    }

    private void setStatus(String message) {
        boolean empty = message == null || message.isEmpty();
        statusView.setVisibility(empty ? View.GONE : View.VISIBLE);
        statusView.setText(empty ? "" : message);
    }

    private void addLog(String line) {
        if (line == null || line.trim().isEmpty()) return;
        logLines.add(line.trim());
        renderLogs();
    }

    private void renderLogs() {
        if (logLines.isEmpty()) {
            logToggle.setVisibility(View.GONE);
            logBody.setVisibility(View.GONE);
            return;
        }
        logToggle.setVisibility(View.VISIBLE);
        logToggle.setText((logExpanded ? "Hide log (" : "Show log (") + logLines.size() + ")");
        if (logExpanded) {
            logBody.setVisibility(View.VISIBLE);
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < logLines.size(); i++) {
                if (i > 0) out.append('\n');
                out.append("\u2022 ").append(logLines.get(i));
            }
            logBody.setText(out.toString());
        } else {
            logBody.setVisibility(View.GONE);
        }
    }

    private static View.AccessibilityDelegate buttonDelegate() {
        return new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        };
    }

    /** Crisp 16:9 rounded thumbnail tile with no text labels, 48dp+ touch target, and subtle selection border. */
    private final class TileView extends FrameLayout {
        private final ImageView image;
        private final View border;
        private final Glyph placeholder;
        private final int minTouch;

        TileView(int index) {
            super(ui.ctx);
            minTouch = ui.dp(48);
            setMinimumWidth(minTouch);
            setMinimumHeight(minTouch);
            setClickable(true);
            setFocusable(true);
            setBackground(ui.shape(Ui.PANEL, 10));
            setClipToOutline(true);
            setForeground(ui.press(Color.TRANSPARENT, 10));
            setContentDescription("Thumbnail candidate " + (index + 1));
            setAccessibilityDelegate(buttonDelegate());

            image = new ImageView(ui.ctx);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            image.setScaleType(ImageView.ScaleType.CENTER);
            placeholder = new Glyph(ui.dp(20), Glyph.Mark.DISCOVER, Ui.SOFT);
            image.setImageDrawable(placeholder);
            addView(image, new LayoutParams(Ui.MATCH, Ui.MATCH));

            border = new View(ui.ctx);
            border.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(border, new LayoutParams(Ui.MATCH, Ui.MATCH));
            setSelectedState(false);
        }

        void setBitmap(Bitmap bitmap) {
            if (bitmap == null) {
                image.setScaleType(ImageView.ScaleType.CENTER);
                image.setImageDrawable(placeholder);
            } else {
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setImageBitmap(bitmap);
            }
        }

        void setSelectedState(boolean selected) {
            setSelected(selected);
            GradientDrawable stroke = new GradientDrawable();
            stroke.setColor(Color.TRANSPARENT);
            stroke.setCornerRadius(ui.dp(10));
            stroke.setStroke(ui.dp(selected ? 2 : 1), selected ? Ui.MINT : 0x40293735);
            border.setBackground(stroke);
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int width = MeasureSpec.getSize(widthMeasureSpec);
            int targetWidth = Math.max(minTouch, width);
            int targetHeight = Math.max(minTouch, Math.round(targetWidth * 9f / 16f));
            super.onMeasure(
                    MeasureSpec.makeMeasureSpec(targetWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(targetHeight, MeasureSpec.EXACTLY));
        }
    }
}
