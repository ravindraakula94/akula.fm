package fm.akula.player;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONException;
import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class DiscoverPage {
    private final MainActivity ctx;
    private final Ui ui;
    private final YouTube youtube;
    private final AudioDownload.Engine engine;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final ExecutorService downloads = Executors.newSingleThreadExecutor();
    private Future<?> request;
    private int generation;
    private VideoResults results;
    private EditText query;
    private TextView hint;
    private ListView list;
    private TextView downloadStatus;
    private boolean busy, closed;

    DiscoverPage(MainActivity ctx, Ui ui) {
        this(ctx, ui, new YouTube(), DownloaderRuntime::run);
    }
    DiscoverPage(MainActivity ctx, Ui ui, YouTube youtube, AudioDownload.Engine engine) {
        this.ctx = ctx;
        this.ui = ui;
        this.youtube = youtube;
        this.engine = engine;
    }
    void build(LinearLayout page, String previous) {
        page.addView(ui.eyebrow("VIDEO SEARCH"));
        page.addView(ui.heading("Discover"));
        ui.gap(page, 8);
        LinearLayout search = ui.row();
        search.setBackground(ui.shape(Ui.PANEL, 16)); ui.pad(search, 4, 4);
        query = ui.field("Song, artist or album");
        query.setText(previous);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH) { submit(); return true; }
            return false;
        });
        ui.grow(search, query);
        LinearLayout.LayoutParams searchParams = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        searchParams.setMarginStart(ui.dp(4));
        search.addView(ui.pill("Search", true, this::submit), searchParams);
        page.addView(search);
        downloadStatus = ui.text("", 14, Ui.SOFT);
        downloadStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        downloadStatus.setVisibility(View.GONE);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        statusParams.topMargin = ui.dp(8);
        page.addView(downloadStatus, statusParams);
        hint = ui.text(ctx.getString(R.string.discover_ready), 14, Ui.SOFT);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.pad(hint, 3, 10); page.addView(hint);
        list = new ListView(ctx);
        list.setDivider(null);
        list.setSelector(ui.press(Color.TRANSPARENT, 12));
        results = new VideoResults(ui);
        list.setAdapter(results);
        list.setOnItemClickListener((parent, row, position, id) -> select(results.getItem(position)));
        ui.fill(page, list);
    }
    String query() { return query == null ? "" : query.getText().toString(); }
    void search(String q) {
        query.setText(q);
        query.setSelection(query.length());
        submit();
    }
    private void cancel() {
        generation++;
        if (request != null) request.cancel(true);
    }
    private boolean available() {
        if (busy) ctx.message("A download is already in progress.");
        return !busy;
    }
    private void startSave(URI file, YouTube.Video video) {
        if (!available()) return;
        Bitmap thumbnail = results.cached(video);
        busy = true;
        downloadStatus.setVisibility(View.VISIBLE);
        ui.status(downloadStatus, ctx.getString(R.string.discover_downloading), true);
        list.setSelection(0);
        downloads.execute(() -> {
            try {
                AudioDownload.Saved saved = AudioDownload.save(ctx, file, engine, () -> Artwork.cover(video, thumbnail));
                if (!saved.embedded() && saved.cover() != null) {
                    try { Artwork.remember(ctx.getApplicationContext(), saved.uri(), saved.cover()); }
                    catch (IOException | RuntimeException e) {
                        android.util.Log.w("AkulaArtwork", "Audio saved; its cover could not be kept", e);
                    }
                }
                finishSave("Saved " + saved.name() + " to Music/akula.fm", true);
                ctx.runOnUiThread(() -> { if (!closed && !ctx.isDestroyed()) ctx.player.artwork.saved(saved.uri()); });
            } catch (IOException | SecurityException | IllegalStateException e) {
                finishSave("Save failed: " + e.getMessage(), false);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                finishSave("Download cancelled.", false);
            }
        });
    }
    private void finishSave(String text, boolean saved) {
        ctx.runOnUiThread(() -> {
            if (closed || ctx.isDestroyed()) return;
            busy = false;
            ui.status(downloadStatus, text, true);
            if (saved) ctx.refresh();
        });
    }
    private void submit() {
        String q = query().trim();
        if (q.isEmpty()) { query.setError("Enter a song, artist or album."); return; }
        if (looksLikeLink(q)) { query.setError("Links aren't supported. Search by song, artist or album."); return; }
        ctx.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        cancel();
        int ticket = generation;
        results.replace(Collections.emptyList());
        hint.setText(R.string.discover_searching);
        list.setSelection(0);
        request = network.submit(() -> {
            try {
                List<YouTube.Video> found = youtube.search(q);
                deliver(ticket, found, found.isEmpty() ? "No videos found." : found.size() + " results from YouTube");
            } catch (IOException e) {
                deliver(ticket, Collections.emptyList(), "Search unavailable: " + e.getMessage());
            } catch (JSONException e) {
                deliver(ticket, Collections.emptyList(), "YouTube returned an unreadable search response.");
            }
        });
    }
    private void deliver(int ticket, List<YouTube.Video> found, String message) {
        ctx.runOnUiThread(() -> {
            if (closed || generation != ticket || ctx.isDestroyed()) return;
            results.replace(found);
            hint.setText(message);
        });
    }
    /** Discover only searches, so a pasted web or YouTube address gets a hint instead of a search for its text. */
    static boolean looksLikeLink(String q) {
        String s = q.trim().toLowerCase(Locale.ROOT);
        return s.contains("://") || s.startsWith("www.")
                || s.matches("(?s)([a-z0-9-]+\\.)*(youtube\\.com|youtu\\.be|youtube-nocookie\\.com)([/?#].*)?");
    }
    private void select(YouTube.Video video) {
        Ui.Card card = ui.menu("YOUTUBE VIDEO", video.title(), video.channel());
        card.option("Open YouTube", "Watch it in the YouTube app or your browser", () -> open(video.url()));
        card.option("Download", "Save its best available audio to Music/akula.fm",
                () -> startSave(URI.create(video.url()), video));
        card.show();
    }
    private void open(String url) {
        try { ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (ActivityNotFoundException e) { ctx.message("No app is available to open this link."); }
    }
    void close() { closed = true; cancel(); results.close(); network.shutdownNow(); downloads.shutdownNow(); }
}
