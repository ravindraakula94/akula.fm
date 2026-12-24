package fm.akula.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.net.Uri;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;

/** Main-thread owner of the work shared by preview tiles and explicit saves. */
final class DownloadQueue {
    static final String PREFS = "discover_downloads";
    private static final int KEEP = 20;
    enum State { QUEUED, ACTIVE, SAVED, FAILED }
    record Status(State state, int progress) {}

    private static final class Job {
        final YouTube.Video video;
        State state;
        String detail = "";
        int progress = -1;
        int generation;
        Future<?> task;
        Consumer<Uri> preview;
        PreviewStream stream;
        AudioDownload.Prepared audio;
        Uri saved;

        Job(YouTube.Video video) { this.video = video; }
        boolean pending() { return state == State.QUEUED || state == State.ACTIVE; }
    }

    private final Map<String, Job> jobs = new LinkedHashMap<>();
    private final ExecutorService transfers = Executors.newFixedThreadPool(2);
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final MainActivity ctx;
    private final Ui ui;
    private final AudioDownload.Engine engine;
    private final Function<YouTube.Video, Bitmap> thumbnail;
    private final Runnable refresh;
    private final SharedPreferences prefs;
    private final Map<Job, DownloadButton> buttons = new LinkedHashMap<>();
    private Ui.Card history;
    private boolean closed;

    DownloadQueue(MainActivity ctx, Ui ui, AudioDownload.Engine engine,
                  Function<YouTube.Video, Bitmap> thumbnail, Runnable refresh) {
        this.ctx = ctx;
        this.ui = ui;
        this.engine = engine;
        this.thumbnail = thumbnail;
        this.refresh = refresh;
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        restore();
    }

    Status status(String id) {
        Job job = jobs.get(id);
        return job == null || job.state == null ? null : new Status(job.state, job.progress);
    }

    void preview(YouTube.Video video, Consumer<Uri> ready) {
        Job job = jobs.computeIfAbsent(video.id(), key -> new Job(video));
        job.preview = ready;
        if (job.saved != null) ready.accept(job.saved);
        else if (job.audio != null) ready.accept(Uri.fromFile(job.audio.file()));
        else if (job.stream != null) ready.accept(job.stream.uri());
        else if (!job.pending()) prepare(job);
    }

    @OptIn(markerClass = UnstableApi.class)
    void setPreviewSource(ExoPlayer player, Uri uri, long position) {
        for (Job job : jobs.values()) {
            if (job.stream == null || !job.stream.uri().equals(uri)) continue;
            if (job.audio == null) player.setMediaSource(job.stream.source(), position);
            else player.setMediaItem(MediaItem.fromUri(Uri.fromFile(job.audio.file())), position);
            return;
        }
        player.setMediaItem(MediaItem.fromUri(uri), position);
    }

    void save(YouTube.Video video) {
        Job job = jobs.computeIfAbsent(video.id(), key -> new Job(video));
        if (job.pending() || job.state == State.SAVED) return;
        jobs.remove(video.id());
        jobs.put(video.id(), job);
        job.detail = "";
        if (job.audio != null || job.task != null) {
            // Promote the existing preview, even if it is still being fetched.
            job.state = State.ACTIVE;
            if (job.audio != null) publish(job);
        } else {
            job.state = State.QUEUED;
            next();
        }
        changed();
    }

    private void next() {
        if (closed) return;
        Job first = null;
        for (Job job : jobs.values()) {
            if (job.state == State.ACTIVE) return;
            if (first == null && job.state == State.QUEUED) first = job;
        }
        if (first == null) return;
        first.state = State.ACTIVE;
        prepare(first);
    }

    private void prepare(Job job) {
        Bitmap listed = thumbnail.apply(job.video);
        boolean preview = job.preview != null;
        job.progress = -1;
        int ticket = ++job.generation;
        PreviewStream stream = new PreviewStream(source -> ctx.runOnUiThread(() -> {
            if (closed || ticket != job.generation) return;
            job.stream = source;
            if (job.preview != null) job.preview.accept(source.uri());
        }));
        job.task = transfers.submit(() -> {
            try {
                AudioDownload.Prepared audio = AudioDownload.prepare(ctx, URI.create(job.video.url()), engine,
                        () -> Artwork.cover(job.video, listed), value -> ctx.runOnUiThread(() -> {
                            if (ticket == job.generation) progress(job, value);
                        }), stream, preview);
                ctx.runOnUiThread(() -> {
                    if (closed || ticket != job.generation) { audio.close(); return; }
                    job.task = null;
                    job.audio = audio;
                    if (job.preview != null && job.stream == null) job.preview.accept(Uri.fromFile(audio.file()));
                    if (job.state == State.ACTIVE) publish(job);
                });
            } catch (IOException | SecurityException | IllegalStateException e) {
                ctx.runOnUiThread(() -> {
                    if (closed || ticket != job.generation) return;
                    job.task = null;
                    job.stream = null;
                    if (job.state == State.ACTIVE) failed(job, e.getMessage());
                    else ctx.message("Preview unavailable: " + e.getMessage());
                    if (job.preview != null) job.preview.accept(null);
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void progress(Job job, int value) {
        if (closed || job.task == null || value == job.progress) return;
        job.progress = value;
        if (job.state != State.ACTIVE) return;
        refresh.run();
        DownloadButton button = buttons.get(job);
        if (button != null) button.bind(job.video, status(job.video.id()), false);
    }

    private void publish(Job job) {
        job.progress = 1000;
        AudioDownload.Prepared audio = job.audio;
        job.task = files.submit(() -> {
            try {
                AudioDownload.Saved saved = AudioDownload.publish(ctx, audio);
                if (!saved.embedded() && saved.cover() != null) {
                    try { Artwork.remember(ctx.getApplicationContext(), saved.uri(), saved.cover()); }
                    catch (IOException | RuntimeException e) {
                        Log.w("AkulaArtwork", "Audio saved; its cover could not be kept", e);
                    }
                }
                ctx.runOnUiThread(() -> {
                    if (closed) return;
                    job.saved = saved.uri();
                    job.state = State.SAVED;
                    job.detail = saved.name();
                    finish(job);
                    ctx.player.artwork.saved(saved.uri());
                    ctx.refresh();
                });
            } catch (IOException | SecurityException | IllegalStateException e) {
                ctx.runOnUiThread(() -> { if (!closed) failed(job, e.getMessage()); });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void failed(Job job, String error) {
        job.state = State.FAILED;
        job.detail = "Save failed: " + error;
        ctx.message(job.detail);
        finish(job);
    }

    private void finish(Job job) {
        job.task = null;
        if (job.preview == null) release(job.video.id());
        next();
        changed();
    }

    void release(String id) {
        Job job = jobs.get(id);
        if (job == null) return;
        job.preview = null;
        if (job.pending()) return;
        job.stream = null;
        if (job.task != null) { job.generation++; job.task.cancel(true); job.task = null; }
        if (job.audio != null) { files.execute(job.audio::close); job.audio = null; }
        if (job.state == null) jobs.remove(id);
    }

    private void changed() {
        List<Job> finished = new ArrayList<>();
        for (Job job : jobs.values()) if (job.state != null && !job.pending()) finished.add(job);
        for (int i = 0; i < finished.size() - KEEP; i++) forget(finished.get(i));
        persist();
        refresh.run();
        if (history != null) render();
    }

    private void forget(Job job) {
        job.state = null;
        job.saved = null;
        if (job.preview == null) jobs.remove(job.video.id());
    }

    /** Forgets saves whose file is gone, so the song can be previewed and downloaded again. */
    void library(Library.Scan scan) {
        for (Job job : jobs.values()) {
            Uri saved = job.saved;
            if (saved == null || scan.byUri().containsKey(saved.toString())) continue;
            // The scan may have failed or started before this save, so ask MediaStore.
            files.execute(() -> {
                if (!ctx.gone(saved)) return;
                ctx.runOnUiThread(() -> {
                    if (closed || !saved.equals(job.saved)) return;
                    forget(job);
                    if (job.preview != null && job.audio == null) job.preview.accept(null);
                    changed();
                });
            });
        }
    }

    void show() {
        history = ui.card("DISCOVER", "Recent downloads");
        history.stay("Clear finished", false, () -> {
            for (Job job : new ArrayList<>(jobs.values())) if (!job.pending()) forget(job);
            changed();
        });
        history.action("Close", true, null);
        history.dialog.setOnDismissListener(dialog -> { history = null; buttons.clear(); });
        render();
        history.show();
    }

    private void render() {
        buttons.clear();
        history.body.removeAllViews();
        LinearLayout block = ui.block(8);
        List<Job> finished = new ArrayList<>();
        for (Job job : jobs.values()) {
            if (job.pending()) row(block, job);
            else if (job.state != null) finished.add(job);
        }
        Collections.reverse(finished);
        for (Job job : finished) row(block, job);
        if (buttons.isEmpty()) history.message("No recent downloads.");
        else history.body.addView(block);
    }

    private void row(LinearLayout block, Job job) {
        ui.rule(block);
        LinearLayout row = ui.row(), names = ui.col();
        ui.pad(names, 6, 10);
        TextView title = ui.text(job.video.title(), 16, Ui.INK);
        title.setMaxLines(2);
        names.addView(title);
        String label = switch (job.state) {
            case QUEUED -> "Queued";
            case ACTIVE -> "Downloading";
            case SAVED -> "Saved: " + job.detail;
            case FAILED -> job.detail;
        };
        names.addView(ui.text(label, 13, Ui.SOFT));
        ui.grow(row, names);
        DownloadButton button = new DownloadButton(ui, this::save);
        button.bind(job.video, status(job.video.id()), false);
        buttons.put(job, button);
        row.addView(button, ui.dp(48), ui.dp(48));
        block.addView(row);
    }

    private void persist() {
        JSONArray entries = new JSONArray();
        try {
            for (Job job : jobs.values()) {
                if (job.state == null) continue;
                entries.put(new JSONObject().put("id", job.video.id()).put("title", job.video.title())
                        .put("channel", job.video.channel()).put("thumbnail", job.video.thumbnail())
                        .put("state", job.state.name()).put("detail", job.detail)
                        .put("uri", job.saved == null ? "" : job.saved.toString()));
            }
            prefs.edit().putString("recent", entries.toString()).apply();
        } catch (JSONException e) { Log.e("AkulaDownload", "Could not store download history", e); }
    }

    private void restore() {
        try {
            JSONArray entries = new JSONArray(prefs.getString("recent", "[]"));
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                Job job = new Job(new YouTube.Video(entry.getString("id"), entry.getString("title"),
                        entry.getString("channel"), entry.getString("thumbnail")));
                job.state = State.valueOf(entry.getString("state"));
                job.detail = entry.getString("detail");
                if (job.pending()) {
                    job.state = State.FAILED;
                    job.detail = "Download interrupted. Tap retry.";
                }
                if (job.state == State.SAVED) job.saved = Uri.parse(entry.getString("uri"));
                jobs.put(job.video.id(), job);
            }
        } catch (JSONException | IllegalArgumentException e) {
            Log.e("AkulaDownload", "Could not read download history", e);
            ctx.message("Some recent downloads could not be restored.");
        }
    }

    void close() {
        closed = true;
        if (history != null) history.dialog.dismiss();
        transfers.shutdownNow();
        for (Job job : jobs.values()) {
            if (job.task != null) job.task.cancel(true);
            if (job.audio != null) files.execute(job.audio::close);
        }
        files.shutdown();
    }
}
