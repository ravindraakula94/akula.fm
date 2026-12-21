package fm.akula.player;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.InsetDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.net.ssl.HttpsURLConnection;

final class VideoResults extends BaseAdapter {
    private static final int MAX_IMAGE = 4 * 1024 * 1024;
    private final Ui ui;
    private final AudioPreview preview;
    private final DownloadQueue downloads;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final List<Future<?>> requests = new ArrayList<>();
    private final LruCache<String,Bitmap> cache = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String url, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private List<YouTube.Video> rows = Collections.emptyList();
    private int generation;

    VideoResults(Ui ui, AudioPreview preview, DownloadQueue downloads) {
        this.ui = ui;
        this.preview = preview;
        this.downloads = downloads;
    }
    void refresh(ListView list) {
        for (int i = 0; i < list.getChildCount(); i++) {
            if (list.getChildAt(i) instanceof Row row) row.refresh();
        }
    }
    void replace(List<YouTube.Video> next) {
        int ticket = ++generation;
        for (Future<?> request : requests) request.cancel(true);
        requests.clear();
        rows = next;
        notifyDataSetChanged();
        Set<String> seen = new HashSet<>();
        for (YouTube.Video video : rows) {
            String url = video.thumbnail();
            if (url.isEmpty() || cache.get(url) != null || !seen.add(url)) continue;
            requests.add(images.submit(() -> {
                try {
                    Bitmap bitmap = load(url);
                    main.post(() -> {
                        if (ticket != generation) return;
                        cache.put(url, bitmap);
                        notifyDataSetChanged();
                    });
                } catch (IOException e) {
                    if (!Thread.currentThread().isInterrupted()) Log.w("AkulaDiscover", "Thumbnail unavailable", e);
                }
            }));
        }
    }
    Bitmap cached(YouTube.Video video) { return cache.get(video.thumbnail()); }
    static Bitmap load(String url) throws IOException {
        byte[] image = fetch(url);
        Bitmap bitmap = BitmapFactory.decodeByteArray(image, 0, image.length);
        if (bitmap == null) throw new IOException("Unreadable thumbnail.");
        return bitmap;
    }
    /** Downloads an image of at most 4 MB over HTTPS without following redirects. */
    static byte[] fetch(String url) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            if (connection.getResponseCode() != 200) throw new IOException("Thumbnail HTTP " + connection.getResponseCode());
            if (connection.getContentLengthLong() > MAX_IMAGE) throw new IOException("Thumbnail too large.");
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream image = new ByteArrayOutputStream();
                byte[] buffer = new byte[16 * 1024];
                for (int n; (n = input.read(buffer)) != -1; ) {
                    if (image.size() + n > MAX_IMAGE) throw new IOException("Thumbnail too large.");
                    image.write(buffer, 0, n);
                }
                return image.toByteArray();
            }
        } finally { connection.disconnect(); }
    }
    @Override public int getCount() { return rows.size(); }
    @Override public YouTube.Video getItem(int index) { return rows.get(index); }
    @Override public long getItemId(int index) { return index; }
    @Override public View getView(int index, View recycled, ViewGroup parent) {
        Row row = recycled == null ? new Row() : (Row) recycled;
        YouTube.Video video = getItem(index);
        row.bind(video, cached(video));
        return row;
    }
    void close() {
        replace(Collections.emptyList());
        images.shutdownNow();
        cache.evictAll();
    }
    private ProgressBar spinner() {
        ProgressBar spinner = new ProgressBar(ui.ctx, null, android.R.attr.progressBarStyleSmall);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(Ui.BG));
        spinner.setBackground(ui.shape(Ui.MINT, 28));
        ui.pad(spinner, 11, 11);
        return spinner;
    }
    final class Row extends LinearLayout {
        final ImageView image;
        final ImageButton youtube;
        final TextView title, channel, views, length;
        final DownloadButton download;
        private Transport transport;
        private YouTube.Video video;
        private String previewAction;
        Row() {
            super(ui.ctx);
            setOrientation(VERTICAL);
            setFocusable(true);
            setBackground(ui.press(Color.TRANSPARENT, 12));
            setOnClickListener(v -> preview.toggle(video));
            ui.pad(this, 1, 8);
            LinearLayout summary = ui.row();
            addView(summary, Ui.MATCH, Ui.WRAP);
            image = new ImageView(ui.ctx);
            image.setBackground(ui.shape(Ui.PANEL, 12)); image.setClipToOutline(true);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int width = Math.min(140, Math.max(88, ui.ctx.getResources().getConfiguration().screenWidthDp / 3));
            FrameLayout frame = new FrameLayout(ui.ctx);
            frame.addView(image, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
            youtube = ui.icon(Glyph.Mark.OPEN_VIDEO, "Open on YouTube", 22, Ui.INK, Color.TRANSPARENT, this::openYouTube);
            // Keep the 30dp badge aligned with the duration label inside the 48dp tap target.
            youtube.setBackground(new InsetDrawable(ui.press(0xd9101718, 10),
                    ui.dp(13), ui.dp(5), ui.dp(5), ui.dp(13)));
            frame.addView(youtube, new FrameLayout.LayoutParams(ui.dp(48), ui.dp(48), Gravity.TOP | Gravity.END));
            length = ui.text("", 11, Ui.INK);
            length.setIncludeFontPadding(false);
            length.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            length.setBackground(ui.shape(0xd9101718, 6));
            length.setPadding(ui.dp(5), ui.dp(1), ui.dp(5), ui.dp(1));
            FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.END);
            corner.setMargins(0, 0, ui.dp(5), ui.dp(5));
            frame.addView(length, corner);
            int minHeight = ui.dp(48) + length.getLineHeight() + length.getPaddingTop() + length.getPaddingBottom() + corner.bottomMargin;
            summary.addView(frame, ui.dp(width), Math.max(ui.dp(width * 9 / 16), minHeight));
            LinearLayout text = ui.col();
            ui.pad(text, 12, 0);
            title = ui.text("", 17, Ui.INK);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            channel = ui.text("", 13, Ui.SOFT);
            ui.singleLine(channel);
            views = ui.text("", 13, Ui.SOFT);
            ui.singleLine(views);
            text.addView(title);
            ui.gap(text, 3);
            text.addView(channel);
            text.addView(views);
            ui.grow(summary, text);
            download = new DownloadButton(ui, downloads::save);
            summary.addView(download, ui.dp(48), ui.dp(48));
        }
        private void openYouTube() {
            Uri watch = Uri.parse("https://www.youtube.com/watch?v=" + Uri.encode(video.id()));
            try {
                ui.ctx.startActivity(new Intent(Intent.ACTION_VIEW, watch));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(ui.ctx, "No app can open YouTube.", Toast.LENGTH_SHORT).show();
            }
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, previewAction));
        }
        void bind(YouTube.Video video, Bitmap bitmap) {
            this.video = video;
            ui.iconState(youtube, Glyph.Mark.OPEN_VIDEO, "Open on YouTube " + video.title(), Ui.INK, true);
            title.setText(video.title()); channel.setText(video.channel());
            length.setText(video.length()); length.setVisibility(video.length().isEmpty() ? GONE : VISIBLE);
            views.setText(video.views()); views.setVisibility(video.views().isEmpty() ? GONE : VISIBLE);
            image.setScaleType(bitmap == null ? ImageView.ScaleType.CENTER : ImageView.ScaleType.CENTER_CROP);
            image.setImageBitmap(bitmap);
            refresh();
        }
        void refresh() {
            AudioPreview.State state = preview.state(video.id());
            boolean open = state != null;
            boolean loading = open && state.loading();
            download.bind(video, downloads.status(video.id()), loading);
            boolean pause = open && state.playing();
            previewAction = (loading ? "Loading preview " : pause ? "Pause preview " : "Play preview ") + video.title();
            if (open != (transport != null)) title.setTextColor(open ? Ui.MINT : Ui.INK);

            if (transport != null && (!open || !transport.video.equals(video))) {
                removeView(transport);
                transport = null;
            }
            if (!open) return;
            if (transport == null) {
                transport = new Transport(video);
                addView(transport, Ui.MATCH, Ui.WRAP);
            }
            transport.refresh(state, previewAction);
        }
    }

    private final class Transport extends LinearLayout implements SeekBar.OnSeekBarChangeListener {
        private final YouTube.Video video;
        private final ImageButton play, back, forward;
        private final ProgressBar loading;
        private final SeekBar position;
        private final TextView time;
        private boolean dragging;

        Transport(YouTube.Video video) {
            super(ui.ctx);
            this.video = video;
            setOrientation(VERTICAL);
            // A tap on the spinner or disabled slider must not fall through to the row's toggle.
            setClickable(true);
            setFocusable(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setPadding(0, ui.dp(8), 0, 0);
            String title = video.title();
            LinearLayout controls = ui.row();
            addView(controls, Ui.MATCH, Ui.WRAP);
            FrameLayout toggle = new FrameLayout(ui.ctx);
            play = ui.icon(Glyph.Mark.PLAY, "Play preview " + title, 29, Ui.BG, Ui.MINT, () -> preview.toggle(video));
            toggle.addView(play, Ui.MATCH, Ui.MATCH);
            loading = spinner();
            loading.setContentDescription("Loading preview " + title);
            toggle.addView(loading, Ui.MATCH, Ui.MATCH);
            controls.addView(toggle, ui.dp(54), ui.dp(54));
            back = ui.icon(Glyph.Mark.BACK_10, "Back 10 seconds " + title, 27, Ui.INK, Color.TRANSPARENT,
                    () -> preview.skip(video.id(), -10_000));
            forward = ui.icon(Glyph.Mark.FORWARD_10, "Forward 10 seconds " + title, 27, Ui.INK, Color.TRANSPARENT,
                    () -> preview.skip(video.id(), 10_000));
            controls.addView(back, ui.dp(48), ui.dp(48));
            position = new SeekBar(ui.ctx);
            position.setContentDescription("Preview position " + title);
            position.setMax(1000);
            position.setOnSeekBarChangeListener(this);
            controls.addView(position, new LayoutParams(0, ui.dp(48), 1));
            controls.addView(forward, ui.dp(48), ui.dp(48));
            controls.addView(ui.icon(Glyph.Mark.CLOSE, "Close preview " + title, 21, Ui.SOFT, Color.TRANSPARENT,
                    () -> preview.dismiss(video.id())), ui.dp(48), ui.dp(48));
            time = ui.text("", 14, Ui.INK);
            time.setGravity(Gravity.CENTER);
            time.setContentDescription("Preview time " + title);
            addView(time, Ui.MATCH, Ui.WRAP);
        }
        void refresh(AudioPreview.State state, String action) {
            boolean ready = !state.loading();
            play.setVisibility(ready ? VISIBLE : INVISIBLE);
            loading.setVisibility(ready ? INVISIBLE : VISIBLE);
            if (ready) ui.iconState(play, state.playing() ? Glyph.Mark.PAUSE : Glyph.Mark.PLAY, action, Ui.BG, true);
            back.setEnabled(ready);
            forward.setEnabled(ready);
            back.setAlpha(ready ? 1f : .38f);
            forward.setAlpha(ready ? 1f : .38f);
            if (!dragging) {
                long duration = state.duration();
                position.setEnabled(ready && duration > 0);
                position.setProgress(duration > 0 ? (int) (state.position() * position.getMax() / duration) : 0);
                showTime(state.position(), duration);
            }
        }
        private void showTime(long elapsed, long duration) {
            String total = duration > 0 ? Track.time(duration) : video.length().isEmpty() ? "--:--" : video.length();
            String label = Track.time(elapsed) + " / " + total;
            if (!label.contentEquals(time.getText())) time.setText(label);
        }
        private void scrub(int progress) {
            AudioPreview.State state = preview.state(video.id());
            if (state == null || state.loading() || state.duration() <= 0) return;
            long target = state.duration() * progress / position.getMax();
            showTime(target, state.duration());
            if (!dragging) preview.seek(video.id(), target);
        }
        @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
        @Override public void onStopTrackingTouch(SeekBar bar) {
            dragging = false;
            scrub(bar.getProgress());
        }
        @Override public void onProgressChanged(SeekBar bar, int progress, boolean user) {
            if (user) scrub(progress); // Keyboard and accessibility actions have no touch-up.
        }
    }
}
