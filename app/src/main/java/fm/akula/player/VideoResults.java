package fm.akula.player;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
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
    private static Bitmap load(String url) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            if (connection.getResponseCode() != 200) throw new IOException("Thumbnail HTTP " + connection.getResponseCode());
            try (InputStream input = connection.getInputStream()) {
                Bitmap bitmap = BitmapFactory.decodeStream(input);
                if (bitmap == null) throw new IOException("Unreadable thumbnail.");
                return bitmap;
            }
        } finally { connection.disconnect(); }
    }
    @Override public int getCount() { return rows.size(); }
    @Override public YouTube.Video getItem(int index) { return rows.get(index); }
    @Override public long getItemId(int index) { return index; }
    @Override public View getView(int index, View recycled, ViewGroup parent) {
        Row row = recycled == null ? new Row() : (Row) recycled;
        YouTube.Video video = getItem(index);
        row.title.setText(video.title());
        row.channel.setText(ui.ctx.getString(R.string.discover_channel, video.channel()));
        Bitmap bitmap = video.thumbnail().isEmpty() ? null : cache.get(video.thumbnail());
        if (bitmap == null) {
            row.image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            row.image.setImageResource(android.R.drawable.ic_menu_gallery);
        } else {
            row.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            row.image.setImageBitmap(bitmap);
        }
        return row;
    }
    void close() {
        replace(Collections.emptyList());
        images.shutdownNow();
        cache.evictAll();
    }
    private final class Row extends LinearLayout {
        final ImageView image;
        final TextView title, channel;
        Row() {
            super(ui.ctx);
            setGravity(android.view.Gravity.CENTER_VERTICAL);
            ui.pad(this, 0, 5);
            image = new ImageView(ui.ctx);
            image.setBackgroundColor(Ui.PANEL);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(image, ui.dp(96), ui.dp(54));
            LinearLayout text = ui.col();
            ui.pad(text, 8, 0);
            title = ui.text("", 16, Ui.INK);
            title.setMaxLines(2);
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            channel = ui.text("", 13, Ui.SOFT);
            ui.singleLine(channel);
            text.addView(title);
            text.addView(channel);
            ui.grow(this, text);
        }
    }
}
