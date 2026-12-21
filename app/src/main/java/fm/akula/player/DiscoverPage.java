package fm.akula.player;

import android.graphics.Color;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONException;
import java.io.IOException;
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
    private DownloadQueue downloads;
    private Future<?> request;
    private int generation;
    private VideoResults results;
    private AudioPreview preview;
    private EditText query;
    private TextView hint;
    private ListView list;
    private boolean closed;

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
        list = new ListView(ctx);
        downloads = new DownloadQueue(ctx, ui, engine, video -> results.cached(video), () -> results.refresh(list));
        preview = new AudioPreview(ctx, downloads, () -> results.notifyDataSetChanged(), () -> results.refresh(list));
        results = new VideoResults(ui, preview, downloads);
        page.addView(ui.eyebrow("VIDEO SEARCH"));
        LinearLayout heading = ui.row();
        ui.grow(heading, ui.heading("Discover"));
        heading.addView(ui.icon(Glyph.Mark.HISTORY, "Recent downloads", 24, Ui.MINT, Color.TRANSPARENT,
                downloads::show), ui.dp(48), ui.dp(48));
        page.addView(heading);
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
        hint = ui.text(ctx.getString(R.string.discover_ready), 14, Ui.SOFT);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.pad(hint, 3, 10); page.addView(hint);
        list.setDivider(null);
        list.setSelector(ui.press(Color.TRANSPARENT, 12));
        list.setAdapter(results);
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
    private void submit() {
        String q = query().trim();
        if (q.isEmpty()) { query.setError("Enter a song, artist or album."); return; }
        if (looksLikeLink(q)) { query.setError("Links aren't supported. Search by song, artist or album."); return; }
        DownloaderRuntime.replenish(ctx.getApplicationContext());
        ctx.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        stopPreview();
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
    void stopPreview() { preview.stop(); }
    void close() { closed = true; cancel(); stopPreview(); downloads.close(); results.close(); network.shutdownNow(); }
}
