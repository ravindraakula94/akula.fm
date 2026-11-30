package fm.akula.player;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageButton;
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
    private final AudioDownload.Engine engine;
    private final SharedPreferences prefs;
    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private final ExecutorService downloads = Executors.newSingleThreadExecutor();
    private Future<?> request;
    private int generation;
    private VideoResults results;
    private EditText query;
    private TextView hint;
    private ScrollView onboarding;
    private ImageButton settings;
    private ListView list;
    private TextView downloadStatus;
    private boolean busy, closed;

    DiscoverPage(MainActivity ctx, Ui ui) {
        this(ctx, ui, new YouTube(ctx), ctx.getSharedPreferences("discover", Context.MODE_PRIVATE), DownloaderRuntime::run);
    }
    DiscoverPage(MainActivity ctx, Ui ui, YouTube youtube, SharedPreferences prefs, AudioDownload.Engine engine) {
        this.ctx = ctx;
        this.ui = ui;
        this.youtube = youtube;
        this.engine = engine;
        this.prefs = prefs;
    }
    void build(LinearLayout page, String previous) {
        page.addView(ui.eyebrow("VIDEO SEARCH"));
        LinearLayout header = ui.row();
        ui.grow(header, ui.heading("Discover"));
        settings = ui.icon(Glyph.Mark.MORE, "Manage YouTube API key", 22, Ui.MINT, Color.TRANSPARENT, () -> keyDialog(false));
        header.addView(settings, ui.dp(48), ui.dp(48));
        page.addView(header);
        ui.gap(page, 8);
        LinearLayout search = ui.row();
        search.setBackground(ui.shape(Ui.PANEL, 16)); ui.pad(search, 4, 4);
        query = ui.field("Search or paste a link");
        query.setText(previous);
        query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        query.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH) { submit(); return true; }
            return false;
        });
        ui.grow(search, query);
        search.addView(ui.pill("Search", true, this::submit));
        page.addView(search);
        list = new ListView(ctx);
        LinearLayout preface = ui.col();
        ui.gap(preface, 12);
        LinearLayout setup = ui.col();
        ui.pad(setup, 18, 16);
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xff243d37, Ui.PANEL});
        surface.setCornerRadius(ui.dp(18)); setup.setBackground(surface);
        setup.addView(ui.eyebrow("ONE-TIME SETUP")); ui.gap(setup, 4);
        TextView setupTitle = ui.text("Set up YouTube search", 22, Ui.INK);
        setupTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD); setupTitle.setAccessibilityHeading(true);
        setup.addView(setupTitle); ui.gap(setup, 10);
        int[] steps = {R.string.discover_setup_project, R.string.discover_setup_enable, R.string.discover_setup_key};
        for (int i = 0; i < steps.length; i++) {
            LinearLayout step = ui.row();
            TextView number = ui.text(Integer.toString(i + 1), 12, Ui.MINT);
            number.setGravity(Gravity.CENTER); number.setBackground(ui.shape(0xff304c43, 14));
            int badge = Math.max(ui.dp(26), (int)Math.ceil(number.getLineHeight() * 1.25));
            step.addView(number, badge, badge);
            TextView copy = ui.text(ctx.getString(steps[i]), 15, Ui.INK); ui.pad(copy, 10, 3);
            ui.grow(step, copy); setup.addView(step); ui.gap(setup, 5);
        }
        ui.gap(setup, 4);
        setup.addView(ui.pill("Set up API key", true, () -> keyDialog(false)), Ui.WRAP, Ui.WRAP);
        preface.addView(setup);
        TextView direct = ui.text(ctx.getString(R.string.discover_direct_hint), 14, Ui.SOFT);
        ui.pad(direct, 3, 10); preface.addView(direct);
        downloadStatus = ui.text("", 14, Ui.SOFT);
        downloadStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        downloadStatus.setVisibility(View.GONE);
        page.addView(downloadStatus);
        hint = ui.text("", 14, Ui.SOFT);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ui.pad(hint, 3, 10); page.addView(hint);
        onboarding = new ScrollView(ctx); onboarding.addView(preface); ui.fill(page, onboarding);
        list.setDivider(null);
        list.setSelector(ui.press(Color.TRANSPARENT, 12));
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
                .setPositiveButton("Save audio", (d,w) -> startSave(link, null)).setNegativeButton("Cancel", null).show();
    }
    private void startSave(URI file, YouTube.Video video) {
        if (!available()) return;
        Bitmap thumbnail = video == null ? null : results.cached(video);
        busy = true;
        downloadStatus.setVisibility(View.VISIBLE);
        ui.status(downloadStatus, ctx.getString(R.string.discover_downloading), true);
        list.setSelection(0);
        downloads.execute(() -> {
            try {
                String name = AudioDownload.save(ctx, file, engine);
                finishSave("Saved " + name + " to Music/akula.fm", true);
                if (video != null) {
                    try {
                        Uri track = Artwork.remember(ctx.getApplicationContext(), name, video, thumbnail);
                        ctx.runOnUiThread(() -> { if (!closed && !ctx.isDestroyed()) ctx.player.artwork.saved(track); });
                    } catch (IOException | SecurityException | IllegalStateException | IllegalArgumentException e) {
                        android.util.Log.w("AkulaArtwork", "Audio saved; its optional thumbnail was unavailable", e);
                    }
                }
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
        list.setSelection(0);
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
                    if (choice == 0) open(video.url()); else startSave(URI.create(video.url()), video);
                }).show();
    }
    private void open(String url) {
        try { ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (ActivityNotFoundException e) { ctx.message("No app is available to open this link."); }
    }
    private void keyDialog(boolean searchAfterSave) {
        LinearLayout body = ui.col();
        ui.pad(body, 20, 10);
        body.addView(ui.text(ctx.getString(R.string.discover_setup_steps), 14, Ui.INK));
        ui.gap(body, 8);
        body.addView(ui.pill("Enable YouTube Data API v3", false, () ->
                open("https://console.cloud.google.com/apis/library/youtube.googleapis.com")));
        ui.gap(body, 4);
        body.addView(ui.pill("Open Google Cloud credentials", false, () ->
                open("https://console.cloud.google.com/apis/credentials")));
        ui.gap(body, 10);
        body.addView(ui.text("Restrict the key to YouTube Data API v3 and Android apps. "
                + "Use package " + ctx.getPackageName() + " and the SHA-1 of this installed app:", 14, Ui.SOFT));
        try {
            String fingerprint = YouTube.signingFingerprint(ctx).replaceAll("..(?!$)", "$0:");
            body.addView(ui.text(fingerprint, 13, Ui.INK));
            body.addView(ui.pill("Copy SHA-1", false, () -> {
                ctx.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Signing SHA-1", fingerprint));
                ctx.message("Public signing fingerprint copied.");
            }), Ui.WRAP, Ui.WRAP);
        } catch (IOException e) { body.addView(ui.text(e.getMessage(), 14, Ui.SOFT)); }
        EditText input = ui.field(hasKey() ? "Enter a replacement key" : "YouTube Data API v3 key");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        input.setSaveEnabled(false);
        input.setContentDescription("YouTube API key input");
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
        boolean ready = hasKey();
        onboarding.setVisibility(ready ? View.GONE : View.VISIBLE);
        settings.setVisibility(ready ? View.VISIBLE : View.GONE);
        hint.setText(R.string.discover_ready); hint.setVisibility(ready ? View.VISIBLE : View.GONE);
        list.setVisibility(ready ? View.VISIBLE : View.GONE);
        list.setSelection(0);
    }
    void close() { closed = true; cancel(); results.close(); network.shutdownNow(); downloads.shutdownNow(); }
}
