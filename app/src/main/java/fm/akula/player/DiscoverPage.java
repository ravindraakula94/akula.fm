package fm.akula.player;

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
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONException;
import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

final class DiscoverPage {
    private final MainActivity ctx;
    private final Ui ui;
    private final YouTube youtube;
    private final SharedPreferences prefs;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final ExecutorService downloads = Executors.newSingleThreadExecutor();
    private Future<?> request;
    private int generation;
    private VideoResults results;
    private EditText query;
    private TextView hint;
    private LinearLayout setup;
    private Button settings;
    private TextView downloadStatus;
    private boolean busy, closed;

    DiscoverPage(MainActivity ctx, Ui ui) {
        this(ctx, ui, new YouTube(ctx), ctx.getSharedPreferences("discover", Context.MODE_PRIVATE));
    }
    DiscoverPage(MainActivity ctx, Ui ui, YouTube youtube, SharedPreferences prefs) {
        this.ctx = ctx;
        this.ui = ui;
        this.youtube = youtube;
        this.prefs = prefs;
    }
    void build(LinearLayout page, String previous) {
        LinearLayout header = ui.row();
        ui.grow(header, ui.heading("Discover"));
        settings = ui.button("\u22ef", () -> keyDialog(false));
        settings.setContentDescription("Manage YouTube API key");
        header.addView(settings);
        page.addView(header);
        LinearLayout search = ui.row();
        query = new EditText(ctx);
        query.setSingleLine();
        query.setHint("Search YouTube or paste a media link");
        query.setText(previous);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH) { submit(); return true; }
            return false;
        });
        ui.grow(search, query);
        search.addView(ui.button("Search", this::submit));
        page.addView(search);
        setup = ui.col();
        ui.pad(setup, 8, 6);
        setup.setBackgroundColor(Ui.PANEL);
        setup.addView(ui.text("Set up YouTube search", 18, Ui.INK));
        setup.addView(ui.text(ctx.getString(R.string.discover_setup_steps), 14, Ui.SOFT));
        setup.addView(ui.button("Set up API key", () -> keyDialog(false)));
        page.addView(setup);
        downloadStatus = ui.text("", 14, Ui.SOFT);
        downloadStatus.setVisibility(View.GONE);
        page.addView(downloadStatus);
        hint = ui.text("", 14, Ui.SOFT);
        ui.pad(hint, 2, 6);
        page.addView(hint);
        ListView list = new ListView(ctx);
        results = new VideoResults(ui);
        list.setAdapter(results);
        list.setOnItemClickListener((parent, row, position, id) -> select(results.getItem(position)));
        ui.fill(page, list);
        reset();
    }
    String query() { return query == null ? "" : query.getText().toString(); }
    private boolean hasKey() { return !prefs.getString("apiKey", "").isEmpty(); }
    private void cancel() {
        generation++;
        if (request != null) request.cancel(true);
    }
    private boolean available() {
        if (busy) ctx.message("A download is already in progress.");
        return !busy;
    }
    private void confirmSave(URI link) {
        if (!available()) return;
        new AlertDialog.Builder(ctx).setTitle("Save audio?")
                .setMessage("Save the best available audio from " + link.getHost()
                        + " to Music/akula.fm. Only save media you have permission to download.")
                .setPositiveButton("Save audio", (d,w) -> startSave(link)).setNegativeButton("Cancel", null).show();
    }
    private void startSave(URI file) {
        if (!available()) return;
        busy = true;
        downloadStatus.setVisibility(View.VISIBLE);
        downloadStatus.setText(R.string.discover_downloading);
        downloads.execute(() -> {
            try {
                String name = AudioDownload.save(ctx, file);
                finishSave("Saved " + name + " to Music/akula.fm", true);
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
            downloadStatus.setText(text);
            if (saved) ctx.refresh();
        });
    }
    private void submit() {
        String q = query().trim();
        if (q.isEmpty()) { query.setError("Enter a search or a YouTube link."); return; }
        ctx.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(query.getWindowToken(), 0);
        YouTube.Video link = YouTube.fromLink(q);
        if (link != null) { select(link); return; }
        if (q.contains("://")) {
            try { confirmSave(AudioDownload.link(q)); }
            catch (IllegalArgumentException e) { query.setError(e.getMessage()); }
            return;
        }
        if (!hasKey()) { keyDialog(true); return; }
        cancel();
        int ticket = generation;
        String key = prefs.getString("apiKey", "");
        results.replace(Collections.emptyList());
        hint.setText(R.string.discover_searching);
        request = network.submit(() -> {
            try {
                List<YouTube.Video> found = youtube.search(key, q);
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
            if (closed || generation != ticket || ctx.isDestroyed()) return;
            results.replace(found);
            hint.setText(message);
        });
    }
    private void select(YouTube.Video video) {
        new AlertDialog.Builder(ctx).setTitle(video.title())
                .setItems(new String[]{"Open YouTube", "Download"}, (dialog, choice) -> {
                    if (choice == 0) open(video.url()); else download(video);
                }).show();
    }
    private void download(YouTube.Video video) {
        if (!available()) return;
        if (!hasKey()) {
            downloadStatus.setVisibility(View.VISIBLE);
            downloadStatus.setText(R.string.discover_key_needed);
            return;
        }
        busy = true;
        downloadStatus.setVisibility(View.VISIBLE);
        downloadStatus.setText(R.string.discover_finding_download);
        String key = prefs.getString("apiKey", "");
        downloads.execute(() -> {
            try {
                URI file = youtube.downloadFor(key, video);
                ctx.runOnUiThread(() -> {
                    if (closed || ctx.isDestroyed()) return;
                    busy = false;
                    if (file != null) startSave(file);
                    else downloadStatus.setText(R.string.discover_no_download);
                });
            } catch (IOException e) { finishSave("Couldn't check for a download: " + e.getMessage(), false); }
            catch (JSONException e) { finishSave("YouTube returned an unreadable video description.", false); }
        });
    }
    private void open(String url) {
        try { ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (ActivityNotFoundException e) { ctx.message("No app is available to open this link."); }
    }
    private void keyDialog(boolean searchAfterSave) {
        LinearLayout body = ui.col();
        ui.pad(body, 16, 6);
        body.addView(ui.text(ctx.getString(R.string.discover_setup_steps), 14, Ui.INK));
        body.addView(ui.button("Enable YouTube Data API v3", () ->
                open("https://console.cloud.google.com/apis/library/youtube.googleapis.com")));
        body.addView(ui.button("Open Google Cloud credentials", () ->
                open("https://console.cloud.google.com/apis/credentials")));
        body.addView(ui.text("Restrict the key to YouTube Data API v3 and Android apps. "
                + "Use package " + ctx.getPackageName() + " and the SHA-1 of this installed app:", 14, Ui.SOFT));
        try {
            String fingerprint = YouTube.signingFingerprint(ctx).replaceAll("..(?!$)", "$0:");
            body.addView(ui.text(fingerprint, 13, Ui.INK));
            body.addView(ui.button("Copy SHA-1", () -> {
                ctx.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Signing SHA-1", fingerprint));
                ctx.message("Public signing fingerprint copied.");
            }));
        } catch (IOException e) { body.addView(ui.text(e.getMessage(), 14, Ui.SOFT)); }
        EditText input = new EditText(ctx);
        input.setSingleLine();
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        input.setContentDescription("YouTube API key input");
        input.setHint(hasKey() ? "Enter a replacement key" : "YouTube Data API v3 key");
        body.addView(input, 1);
        body.setFocusableInTouchMode(true);
        body.requestFocus();
        body.addView(ui.text("Stored on this device. Only Google receives the key when looking up videos. "
                + "You can change or remove it later from Discover settings.", 13, Ui.SOFT));
        ScrollView scroll = new ScrollView(ctx);
        scroll.addView(body);
        AlertDialog.Builder dialog = new AlertDialog.Builder(ctx).setTitle("YouTube API key")
                .setView(scroll).setNegativeButton("Cancel", null).setPositiveButton("Save", null);
        if (hasKey()) dialog.setNeutralButton("Remove key", (d, w) -> { prefs.edit().remove("apiKey").apply(); reset(); });
        AlertDialog shown = dialog.show();
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String key = input.getText().toString().trim();
            if (!key.matches("[A-Za-z0-9_-]+")) { input.setError("Paste your API key without spaces or punctuation."); return; }
            prefs.edit().putString("apiKey", key).apply();
            shown.dismiss();
            reset();
            if (searchAfterSave) submit();
        });
    }
    private void reset() {
        cancel();
        results.replace(Collections.emptyList());
        setup.setVisibility(hasKey() ? View.GONE : View.VISIBLE);
        settings.setVisibility(hasKey() ? View.VISIBLE : View.GONE);
        hint.setText(hasKey() ? R.string.discover_ready : R.string.discover_direct_hint);
    }
    void close() { closed = true; cancel(); results.close(); network.shutdownNow(); downloads.shutdownNow(); }
}
