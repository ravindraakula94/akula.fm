package fm.akula.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONException;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class DiscoverPage {
    private final MainActivity ctx;
    private final Ui ui;
    private final SharedPreferences prefs;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final ExecutorService downloads = Executors.newSingleThreadExecutor();
    private Future<?> request;
    private int generation;
    private List<YouTube.Video> results = Collections.emptyList();
    private String status = "";
    private EditText query;
    private TextView hint;
    private Button save;
    private TextView downloadStatus;
    private ListView list;

    DiscoverPage(MainActivity ctx, Ui ui) {
        this.ctx = ctx;
        this.ui = ui;
        prefs = ctx.getSharedPreferences("discover", Context.MODE_PRIVATE);
    }
    void build(LinearLayout page, String previous) {
        page.addView(ui.heading("Discover"));
        query = new EditText(ctx);
        query.setSingleLine();
        query.setHint("Search YouTube or paste a media link");
        query.setText(previous);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH) { submit(); return true; }
            return false;
        });
        page.addView(query);
        LinearLayout actions = ui.row();
        ui.grow(actions, ui.button("Search", this::submit));
        ui.grow(actions, ui.button("Open YouTube", this::web));
        ui.grow(actions, ui.button("API key", this::keyDialog));
        page.addView(actions);
        save = ui.button("Save audio from link", this::confirmSave);
        page.addView(save);
        downloadStatus = ui.text("", 14, Ui.SOFT);
        downloadStatus.setVisibility(View.GONE);
        page.addView(downloadStatus);
        hint = ui.text("", 14, Ui.SOFT);
        ui.pad(hint, 2, 6);
        page.addView(hint);
        list = new ListView(ctx);
        ui.fill(page, list);
        render();
    }
    String query() { return query == null ? "" : query.getText().toString(); }
    private void render() {
        hint.setText(!status.isEmpty() ? status : hasKey()
                ? "Search YouTube for music videos. Select a result to open, copy or share its link."
                : "Without a key, Search opens YouTube. Paste a video link here to share it, or add an API key for in-app results.");
        List<Ui.Row> rows = new ArrayList<>();
        for (YouTube.Video video : results)
            rows.add(new Ui.Row(video.title(), video.channel() + "  /  YouTube", () -> select(video), null));
        ui.rows(list, rows);
    }
    private boolean hasKey() { return !prefs.getString("apiKey", "").isEmpty(); }
    private void cancel() {
        generation++;
        if (request != null) request.cancel(true);
    }
    private void confirmSave() {
        if (!save.isEnabled()) return;
        URI link;
        try { link = AudioDownload.link(query()); }
        catch (IllegalArgumentException e) { query.setError(e.getMessage()); return; }
        new AlertDialog.Builder(ctx).setTitle("Save audio?")
                .setMessage("Save the best available audio from " + link.getHost()
                        + " to Music/akula.fm. Only save media you have permission to download.")
                .setPositiveButton("Save audio", (d,w) -> {
                    save.setEnabled(false);
                    downloadStatus.setVisibility(View.VISIBLE);
                    downloadStatus.setText("Downloading and extracting audio...");
                    downloads.execute(() -> {
                        try {
                            String name = AudioDownload.save(ctx, link);
                            finishSave("Saved " + name + " to Music/akula.fm", true);
                        } catch (IOException | SecurityException | IllegalStateException e) {
                            finishSave("Save failed: " + e.getMessage(), false);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            finishSave("Download cancelled.", false);
                        }
                    });
                }).setNegativeButton("Cancel", null).show();
    }
    private void finishSave(String text, boolean saved) {
        ctx.runOnUiThread(() -> {
            if (ctx.isDestroyed()) return;
            downloadStatus.setText(text);
            save.setEnabled(true);
            if (saved) ctx.refresh();
        });
    }
    private void submit() {
        String q = query().trim();
        if (q.isEmpty()) { query.setError("Enter a search or a YouTube link."); return; }
        ctx.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        YouTube.Video link = YouTube.fromLink(q);
        if (link != null) { select(link); return; }
        if (q.startsWith("https://") || q.startsWith("http://")) {
            confirmSave(); return;
        }
        if (!hasKey()) { web(); return; }
        cancel();
        int ticket = generation;
        String key = prefs.getString("apiKey", "");
        results = Collections.emptyList();
        status = "Searching YouTube...";
        render();
        request = network.submit(() -> {
            try {
                List<YouTube.Video> found = YouTube.search(ctx, key, q);
                deliver(ticket, found, found.isEmpty() ? "No music videos found." : found.size() + " results from YouTube");
            } catch (IOException e) {
                deliver(ticket, Collections.emptyList(), "Search unavailable: " + e.getMessage());
            } catch (JSONException e) {
                deliver(ticket, Collections.emptyList(), "YouTube returned an unreadable search response.");
            }
        });
    }
    private void deliver(int ticket, List<YouTube.Video> found, String message) {
        ctx.runOnUiThread(() -> {
            if (generation != ticket || ctx.isDestroyed()) return;
            results = found;
            status = message;
            render();
        });
    }
    private void web() {
        String q = query().trim();
        launch(new Intent(Intent.ACTION_VIEW, q.isEmpty() ? Uri.parse("https://www.youtube.com/") : YouTube.searchPage(q)),
                "Install YouTube or a web browser to open the search.");
    }
    private void select(YouTube.Video video) {
        new AlertDialog.Builder(ctx).setTitle(video.title()).setMessage(video.url())
                .setPositiveButton("Share link", (d, w) -> launch(Intent.createChooser(YouTube.share(video), "Share video link"),
                        "No sharing app is available. Use Copy link instead."))
                .setNeutralButton("Copy link", (d, w) -> {
                    ctx.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("YouTube", video.url()));
                    Toast.makeText(ctx, "Video link copied", Toast.LENGTH_SHORT).show();
                }).setNegativeButton("Open video", (d, w) -> launch(new Intent(Intent.ACTION_VIEW, Uri.parse(video.url())),
                        "Install YouTube or a web browser to open the video.")).show();
    }
    private void launch(Intent intent, String missing) {
        try { ctx.startActivity(intent); }
        catch (ActivityNotFoundException e) { Toast.makeText(ctx, missing, Toast.LENGTH_LONG).show(); }
    }
    private void keyDialog() {
        EditText input = new EditText(ctx);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setHint(hasKey() ? "Enter a replacement key" : "YouTube Data API v3 key");
        AlertDialog.Builder dialog = new AlertDialog.Builder(ctx).setTitle("YouTube API key")
                .setMessage("Optional. Stored privately on this device and sent only to Google when you search. "
                        + "Search terms also go to YouTube. Local playback never needs a key.")
                .setView(input).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    String key = input.getText().toString().trim();
                    if (key.isEmpty()) { Toast.makeText(ctx, "No key entered; settings unchanged.", Toast.LENGTH_SHORT).show(); return; }
                    if (!key.matches("[A-Za-z0-9_-]+")) {
                        Toast.makeText(ctx, "Paste only the API key, without spaces or punctuation.", Toast.LENGTH_LONG).show();
                        return;
                    }
                    prefs.edit().putString("apiKey", key).apply();
                    reset();
                });
        if (hasKey()) dialog.setNeutralButton("Remove key", (d, w) -> { prefs.edit().remove("apiKey").apply(); reset(); });
        dialog.show();
    }
    private void reset() { cancel(); results = Collections.emptyList(); status = ""; render(); }
    void close() { cancel(); network.shutdownNow(); downloads.shutdownNow(); }
}
