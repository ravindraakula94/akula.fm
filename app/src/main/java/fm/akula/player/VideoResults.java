package fm.akula.player;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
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
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService images = Executors.newFixedThreadPool(2);
    private final List<Future<?>> requests = new ArrayList<>();
    private final LruCache<String,Bitmap> cache = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String url, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private List<YouTube.Video> rows = Collections.emptyList();
    private int generation;

    VideoResults(Ui ui) { this.ui = ui; }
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
        Row row = recycled == null ? new Row(ui) : (Row) recycled;
        YouTube.Video video = getItem(index);
        row.bind(video.title(), video.channel(), video.length(), video.views(), cached(video));
        return row;
    }
    void close() {
        replace(Collections.emptyList());
        images.shutdownNow();
        cache.evictAll();
    }
    static final class Row extends LinearLayout {
        final ImageView image;
        final TextView title, channel, views, length;
        private final Glyph placeholder;
        Row(Ui ui) {
            super(ui.ctx);
            setGravity(android.view.Gravity.CENTER_VERTICAL);
            ui.pad(this, 1, 8);
            image = new ImageView(ui.ctx);
            image.setBackground(ui.shape(Ui.PANEL, 12)); image.setClipToOutline(true);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            placeholder = new Glyph(ui.dp(23), Glyph.Mark.PLAY, Ui.SOFT);
            int width = Math.min(140, Math.max(88, ui.ctx.getResources().getConfiguration().screenWidthDp / 3));
            FrameLayout frame = new FrameLayout(ui.ctx);
            frame.addView(image, new FrameLayout.LayoutParams(Ui.MATCH, Ui.MATCH));
            length = ui.text("", 11, Ui.INK);
            length.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            length.setBackground(ui.shape(0xd9101718, 6));
            length.setPadding(ui.dp(5), ui.dp(1), ui.dp(5), ui.dp(1));
            FrameLayout.LayoutParams corner = new FrameLayout.LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.END);
            corner.setMargins(0, 0, ui.dp(5), ui.dp(5));
            frame.addView(length, corner);
            addView(frame, ui.dp(width), ui.dp(width * 9 / 16));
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
            ui.grow(this, text);
            addView(ui.marker(Glyph.Mark.FORWARD, 15, Ui.SOFT), ui.dp(20), ui.dp(32));
        }
        void bind(String name, String by, String time, String seen, Bitmap bitmap) {
            title.setText(name); channel.setText(by);
            length.setText(time); length.setVisibility(time.isEmpty() ? GONE : VISIBLE);
            views.setText(seen); views.setVisibility(seen.isEmpty() ? GONE : VISIBLE);
            image.setScaleType(bitmap == null ? ImageView.ScaleType.CENTER : ImageView.ScaleType.CENTER_CROP);
            if (bitmap == null) image.setImageDrawable(placeholder); else image.setImageBitmap(bitmap);
        }
    }
}
