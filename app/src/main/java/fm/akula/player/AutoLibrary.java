package fm.akula.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.LruCache;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class AutoLibrary {
    interface Identifier { RecordingMatcher.Match find(Track track, Library.Info info) throws IOException, InterruptedException; }
    interface Diagnoser { RecordingMatcher.Report diagnose(Track track, Library.Info info) throws IOException, InterruptedException; }
    interface LyricsDiagnoser { AutoLyrics.Report diagnose(Track track) throws InterruptedException; }
    record SavedLyrics(AutoLyrics.Text text, boolean manual) {}
    private record LibraryState(Library.Scan raw, Library.Scan resolved, long epoch) {}
    private record Entry(Track shown, Library.Source source, String id, AutoLyrics.Text text) {}
    private record Ticket(String key, String stamp, long after, int failures) {}
    /** Bump when RecordingMatcher or AutoLyrics rules change so songs they missed are looked up again. */
    private static final int RULES = 6;
    private static final String LEDGER = "auto_library_v1", LYRICS = "song-lyrics-v1",
            REPORTS = "recording-reports-v1", LYRICS_REPORTS = "lyrics-reports-v1";

    private final TrackCredits credits;
    private final Diagnoser diagnoser;
    private final LyricsDiagnoser lyricsDiagnoser;
    private final SharedPreferences ledger;
    private final File directory, reportsDir, lyricsReportsDir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private final Runnable changed, lyricsChanged;
    private final Consumer<String> warnings;
    private volatile Runnable idle = () -> {};
    private final LruCache<String, Entry> visible = new LruCache<>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Entry value) { return 64 + value.text.body().length() * 2; }
    };
    private LibraryState state;
    private boolean closed;
    private long epoch;
    private ScheduledFuture<?> pending;
    private String priority, requestedId;

    interface Reader { AutoLyrics.Text find(Track track) throws IOException, InterruptedException; }

    AutoLibrary(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged, Consumer<String> warnings) {
        this(ctx, credits, changed, lyricsChanged, warnings, RecordingMatcher::diagnose,
                t -> AutoLyrics.diagnose(ctx.getApplicationContext(), t), true);
    }
    AutoLibrary(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged, Consumer<String> warnings,
                Reader reader) {
        this(ctx, credits, changed, lyricsChanged, warnings, RecordingMatcher::diagnose, wrap(reader), true);
    }
    AutoLibrary(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged, Consumer<String> warnings,
                Identifier identifier, Reader reader) {
        this(ctx, credits, changed, lyricsChanged, warnings, wrap(identifier), wrap(reader), true);
    }
    static AutoLibrary withDiagnostics(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged,
                                       Consumer<String> warnings, Diagnoser diagnoser, Reader reader) {
        return new AutoLibrary(ctx, credits, changed, lyricsChanged, warnings, diagnoser, wrap(reader), true);
    }
    static AutoLibrary withLyricsDiagnostics(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged,
                                             Consumer<String> warnings, LyricsDiagnoser lyricsDiagnoser) {
        return new AutoLibrary(ctx, credits, changed, lyricsChanged, warnings, RecordingMatcher::diagnose, lyricsDiagnoser, true);
    }
    static AutoLibrary withAllDiagnostics(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged,
                                          Consumer<String> warnings, Diagnoser diagnoser, LyricsDiagnoser lyricsDiagnoser) {
        return new AutoLibrary(ctx, credits, changed, lyricsChanged, warnings, diagnoser, lyricsDiagnoser, true);
    }
    private AutoLibrary(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged, Consumer<String> warnings,
                        Diagnoser diagnoser, LyricsDiagnoser lyricsDiagnoser, boolean ignored) {
        this.credits = credits; this.changed = changed; this.lyricsChanged = lyricsChanged; this.warnings = warnings;
        this.diagnoser = diagnoser; this.lyricsDiagnoser = lyricsDiagnoser;
        ledger = ctx.getApplicationContext().getSharedPreferences(LEDGER, Context.MODE_PRIVATE);
        directory = new File(ctx.getNoBackupFilesDir(), LYRICS);
        reportsDir = new File(ctx.getNoBackupFilesDir(), REPORTS);
        lyricsReportsDir = new File(ctx.getNoBackupFilesDir(), LYRICS_REPORTS);
        worker.setRemoveOnCancelPolicy(true);
    }
    private static Diagnoser wrap(Identifier identifier) {
        return (track, info) -> {
            RecordingMatcher.Match match = identifier.find(track, info);
            return match != null
                    ? new RecordingMatcher.Report(match, RecordingMatcher.STATUS_MATCHED, "Confirmed match",
                            Collections.emptyList(), Collections.singletonList("Confirmed: " + match.title()), Collections.emptyList())
                    : new RecordingMatcher.Report(null, RecordingMatcher.STATUS_NO_MATCH, "No automatic match",
                            Collections.emptyList(), Collections.singletonList("No automatic match."), Collections.emptyList());
        };
    }
    private static LyricsDiagnoser wrap(Reader reader) {
        return track -> {
            try {
                AutoLyrics.Text text = reader.find(track);
                return text != null
                        ? new AutoLyrics.Report(text, AutoLyrics.STATUS_FOUND, text.source(),
                                Collections.singletonList("Found: " + text.source()), Collections.emptyList())
                        : new AutoLyrics.Report(null, AutoLyrics.STATUS_NOT_FOUND, "No usable lyrics found",
                                Collections.singletonList("No usable lyrics found."), Collections.emptyList());
            } catch (IOException e) {
                String msg = Library.clean(e.getMessage());
                if (msg.isEmpty()) msg = "Lyrics lookup failed";
                return new AutoLyrics.Report(null, AutoLyrics.STATUS_ERROR, msg,
                        Collections.singletonList("Error: " + msg), Collections.emptyList());
            }
        };
    }

    /** Runs {@code idle} on the UI thread after each round of lookups, also when some of them failed. */
    void whenIdle(Runnable idle) { this.idle = idle; }

    synchronized void submit(Library.Scan raw, Library.Scan resolved) {
        if (closed) return;
        state = new LibraryState(raw, resolved, epoch);
        requestedId = null;
        schedule(0);
    }
    synchronized AutoLyrics.Text lyrics(Track track, String recordingId) {
        if (state == null || state.resolved.byUri().get(track.uri().toString()) != track || recordingId.isEmpty()) return null;
        String uri = track.uri().toString();
        boolean request = !uri.equals(priority) || !recordingId.equals(requestedId);
        priority = uri; requestedId = recordingId;
        Entry entry = visible.get(uri);
        if (entry != null && entry.shown.equals(track) && entry.id.equals(recordingId)
                && entry.source.equals(state.resolved.info(track).source())) return entry.text;
        if (entry != null) visible.remove(uri);
        if (request || entry != null) schedule(0);
        return null;
    }
    synchronized void retryRecording(Library.Source source) {
        if (source == null) return;
        String key = hash(source.key()) + ":recording";
        ledger.edit().remove(key).commit();
        if (!closed && state != null) schedule(0);
    }

    RecordingMatcher.Report report(Track raw, Library.Info rawInfo) {
        if (raw == null || rawInfo == null || rawInfo.source() == null) return null;
        return readReport(reportsDir, raw, rawInfo);
    }

    static RecordingMatcher.Report readReport(Context ctx, Track raw, Library.Info rawInfo) {
        if (ctx == null || raw == null || rawInfo == null || rawInfo.source() == null) return null;
        return readReport(new File(ctx.getNoBackupFilesDir(), REPORTS), raw, rawInfo);
    }

    AutoLyrics.Report lyricsReport(Track raw, Library.Source source, String recordingId, Track shown) {
        if (raw == null || source == null || shown == null || recordingId == null || recordingId.isEmpty()) return null;
        return readLyricsReport(lyricsReportsDir, hash(source.key()) + ":lyrics", stamp(raw, source, recordingId, shown));
    }

    SavedLyrics savedLyrics(Track raw, Library.Source source, String recordingId, Track shown) {
        if (raw == null || source == null || shown == null || recordingId == null || recordingId.isEmpty()) return null;
        try {
            return readSavedLyrics(directory, hash(source.key()) + ":lyrics", stamp(raw, source, recordingId, shown));
        } catch (IOException unreadable) {
            return null;
        }
    }

    AutoLyrics.Text currentLyrics(Track raw, Library.Source source, String recordingId, Track shown) {
        SavedLyrics saved = savedLyrics(raw, source, recordingId, shown);
        return saved == null ? null : saved.text();
    }

    /** Chosen by hand for a song that should show no lyrics. It's saved like any other choice. */
    static final AutoLyrics.Text NO_LYRICS = new AutoLyrics.Text("", "");

    synchronized void saveManualLyrics(Track raw, Library.Source source, String recordingId, Track shown,
                                       AutoLyrics.Text text) throws IOException {
        if (raw == null || source == null || shown == null || recordingId == null || recordingId.isEmpty()
                || text == null || text.body() == null || text.body().trim().isEmpty() && !text.equals(NO_LYRICS)) {
            throw new IOException("No valid lyrics to save.");
        }
        String key = hash(source.key()) + ":lyrics";
        String stamp = stamp(raw, source, recordingId, shown);
        saveText(directory, key, stamp, text, true);
        store(new Ticket(key, stamp, 0, 0), Long.MAX_VALUE, 0);
        if (state != null && shown.uri() != null) {
            String uri = shown.uri().toString();
            Track actual = state.resolved.byUri().get(uri);
            if (actual != null && state.resolved.info(actual).recordingId().equals(recordingId)) {
                visible.put(uri, new Entry(actual, state.resolved.info(actual).source(), recordingId, text));
            }
        }
        post(epoch, lyricsChanged);
    }

    synchronized void retryLyrics(Track raw, Library.Source source, String recordingId, Track shown) {
        if (source == null) return;
        String key = hash(source.key()) + ":lyrics";
        new AtomicFile(path(directory, key)).delete();
        ledger.edit().remove(key).commit();
        if (shown != null && shown.uri() != null) {
            String uri = shown.uri().toString();
            visible.remove(uri);
            if (state != null && state.resolved.byUri().containsKey(uri)) {
                priority = uri;
                requestedId = recordingId;
            }
        }
        post(epoch, lyricsChanged);
        if (!closed && state != null) schedule(0);
    }

    synchronized void pause() {
        epoch++; state = null; priority = null; requestedId = null; visible.evictAll();
        if (pending != null) { pending.cancel(true); pending = null; }
    }
    synchronized void close() { closed = true; pause(); worker.shutdownNow(); }
    private synchronized void schedule(long delayMs) {
        if (closed || state == null) return;
        if (pending != null && !pending.isDone()) {
            if (delayMs > 0 || pending.getDelay(TimeUnit.MILLISECONDS) <= 0) return;
            pending.cancel(false);
        }
        long ticket = epoch;
        pending = worker.schedule(() -> drain(ticket), delayMs, TimeUnit.MILLISECONDS);
    }
    private void drain(long epochTicket) {
        long next = Long.MAX_VALUE;
        boolean failed = false, appleDown = false, lyricsDown = false;
        LibraryState snapshot;
        String first;
        synchronized (this) {
            snapshot = state; first = priority;
            if (snapshot == null || snapshot.epoch != epochTicket) return;
        }
        try {
            List<Track> order = snapshot.raw.tracks();
            if (first != null && snapshot.raw.byUri().containsKey(first)) {
                Track selected = snapshot.raw.byUri().get(first);
                order = new ArrayList<>(order); order.remove(selected); order.add(0, selected);
            }
            for (Track raw : order) {
                check(epochTicket);
                Track shown = snapshot.resolved.byUri().get(raw.uri().toString());
                if (shown == null) continue;
                Library.Info info = snapshot.raw.info(raw);
                String id = snapshot.resolved.info(shown).recordingId();
                boolean lyrics = !id.isEmpty();
                String key = hash(info.source().key()) + (lyrics ? ":lyrics" : ":recording");
                String stamp = stamp(raw, info.source(), id, shown);
                Ticket ticket = readTicket(key, stamp);
                if (lyrics && ticket.after == Long.MAX_VALUE) {
                    if (needsText(shown, id, first)) {
                        AutoLyrics.Text saved = readText(directory, key, stamp);
                        if (saved != null) { display(snapshot, shown, id, saved); continue; }
                    } else continue;
                } else if (ticket.after > System.currentTimeMillis()) {
                    next = Math.min(next, ticket.after); continue;
                }
                if (lyrics ? lyricsDown : appleDown) continue;
                boolean reportSaved = false;
                try {
                    if (lyrics) {
                        SavedLyrics existing = readSavedLyrics(directory, key, stamp);
                        if (existing != null && existing.manual()) {
                            store(ticket, Long.MAX_VALUE, 0);
                            if (needsText(shown, id, first)) display(snapshot, shown, id, existing.text());
                            continue;
                        }
                        AutoLyrics.Report report = lyricsDiagnoser.diagnose(shown);
                        check(epochTicket);
                        if (!stillCurrent(snapshot, raw, info, id)) continue;
                        if (report == null) {
                            report = new AutoLyrics.Report(null, AutoLyrics.STATUS_NOT_FOUND, "No usable lyrics found",
                                    Collections.singletonList("No usable lyrics found."), Collections.emptyList());
                        }
                        if (report.failed()) {
                            try { saveLyricsReport(lyricsReportsDir, key, stamp, report); reportSaved = true; }
                            catch (IOException ignored) { /* Don't mask network backoff if disk write fails. */ }
                            throw new IOException(report.reason().isEmpty() ? "Lyrics lookup failed." : report.reason());
                        }
                        saveLyricsReport(lyricsReportsDir, key, stamp, report);
                        reportSaved = true;
                        SavedLyrics manualCheck = readSavedLyrics(directory, key, stamp);
                        if (manualCheck != null && manualCheck.manual()) {
                            store(ticket, Long.MAX_VALUE, 0);
                            display(snapshot, shown, id, manualCheck.text());
                            continue;
                        }
                        if (report.text() != null) {
                            saveText(directory, key, stamp, report.text(), false);
                            store(ticket, Long.MAX_VALUE, 0); display(snapshot, shown, id, report.text());
                        } else {
                            long until = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(7);
                            store(ticket, until, 0); next = Math.min(next, until);
                        }
                    } else {
                        if (!credits.automaticAllowed(raw, info)) continue;
                        RecordingMatcher.Report report = diagnoser.diagnose(raw, info);
                        check(epochTicket);
                        if (!stillCurrent(snapshot, raw, info, "")) continue;
                        if (report == null) {
                            report = new RecordingMatcher.Report(null, RecordingMatcher.STATUS_NO_MATCH, "No automatic match",
                                    Collections.emptyList(), Collections.singletonList("No automatic match."), Collections.emptyList());
                        }
                        if (RecordingMatcher.STATUS_ERROR.equals(report.status())) {
                            try { saveReport(reportsDir, key, stamp, report); reportSaved = true; }
                            catch (IOException ignored) { /* Don't mask network backoff if disk write fails. */ }
                            throw new IOException(report.reason().isEmpty() ? "Automatic lookup failed." : report.reason());
                        }
                        saveReport(reportsDir, key, stamp, report);
                        reportSaved = true;
                        if (report.match() != null) {
                            if (credits.saveAutomatic(raw, info, report.match())) post(epochTicket, changed);
                        } else {
                            long until = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30);
                            store(ticket, until, 0); next = Math.min(next, until);
                        }
                    }
                } catch (IOException | SecurityException e) {
                    check(epochTicket);
                    if (!reportSaved) {
                        String detail = Library.clean(e.getMessage());
                        if (lyrics) {
                            if (detail.isEmpty()) detail = "Lyrics lookup failed";
                            AutoLyrics.Report errorReport = new AutoLyrics.Report(null, AutoLyrics.STATUS_ERROR,
                                    detail, Collections.singletonList("Error: " + detail), Collections.emptyList());
                            try { saveLyricsReport(lyricsReportsDir, key, stamp, errorReport); }
                            catch (IOException ignored) { /* Keep backing off on network error even if saving diagnostics fails. */ }
                        } else {
                            if (detail.isEmpty()) detail = "Catalog lookup failed";
                            RecordingMatcher.Report errorReport = new RecordingMatcher.Report(null, RecordingMatcher.STATUS_ERROR,
                                    detail, Collections.emptyList(), Collections.singletonList("Error: " + detail), Collections.emptyList());
                            try { saveReport(reportsDir, key, stamp, errorReport); }
                            catch (IOException ignored) { /* Keep backing off on network error even if saving diagnostics fails. */ }
                        }
                    }
                    int count = Math.min(ticket.failures + 1, 8);
                    long until = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(Math.min(360, 1L << count));
                    store(ticket, until, count); next = Math.min(next, until);
                    // Don't hammer an unavailable provider once for every remaining file, but let the other one keep going.
                    if (lyrics) lyricsDown = true; else appleDown = true;
                    String message = lyrics ? "Lyrics lookup is unavailable. It will retry while the app is open."
                            : "Automatic lookup is unavailable. It will retry while the app is open.";
                    post(epochTicket, () -> warnings.accept(message));
                    failed = true;
                    if (appleDown && lyricsDown) break;
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalStateException storage) {
            next = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(5);
            post(epochTicket, () -> warnings.accept("Couldn't read or save local lookup results. Check free space and reopen Library."));
            failed = true;
        } finally {
            synchronized (this) {
                if (!closed && state != null && epoch == epochTicket) {
                    pending = null;
                    if (state != snapshot || !java.util.Objects.equals(priority, first)) schedule(0);
                    else if (next != Long.MAX_VALUE) schedule(Math.max(1000, next - System.currentTimeMillis()));
                    if (!failed) post(epochTicket, () -> warnings.accept(""));
                    post(epochTicket, idle);
                }
            }
        }
    }

    private synchronized boolean needsText(Track track, String id, String first) {
        String uri = track.uri().toString();
        Entry e = visible.get(uri);
        return (uri.equals(first) || visible.size() < visible.maxSize() / 2)
                && (e == null || !e.id.equals(id) || !e.shown.equals(track)
                || state == null || !e.source.equals(state.resolved.info(track).source()));
    }
    private synchronized boolean stillCurrent(LibraryState original, Track raw, Library.Info info, String id) {
        if (state == null || state.epoch != original.epoch) return false;
        String uri = raw.uri().toString();
        Track current = state.raw.byUri().get(uri), shown = state.resolved.byUri().get(uri);
        return raw.equals(current) && shown != null && state.raw.info(current).equals(info)
                && state.resolved.info(shown).recordingId().equals(id);
    }
    private synchronized void display(LibraryState snapshot, Track shown, String id, AutoLyrics.Text text) {
        if (state == null || state.epoch != snapshot.epoch) return;
        Track actual = state.resolved.byUri().get(shown.uri().toString());
        if (actual == null || !actual.equals(shown) || !state.resolved.info(actual).recordingId().equals(id)) return;
        visible.put(actual.uri().toString(), new Entry(actual, state.resolved.info(actual).source(), id, text));
        if (priority == null || priority.equals(actual.uri().toString())) post(snapshot.epoch, lyricsChanged);
    }
    private synchronized void check(long ticket) throws InterruptedException {
        if (closed || state == null || epoch != ticket || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
    private void post(long ticket, Runnable action) {
        main.post(() -> {
            synchronized (AutoLibrary.this) { if (state == null || ticket != epoch || closed) return; }
            action.run();
        });
    }
    private Ticket readTicket(String key, String stamp) throws IOException {
        String data = ledger.getString(key, null);
        if (data != null) {
            try {
                JSONArray row = new JSONArray(data);
                if (stamp.equals(row.getString(0))) {
                    long after = row.getLong(1);
                    // Saved lyrics stay valid; misses and failures saved under earlier rules are retried once.
                    if (after != Long.MAX_VALUE && row.optInt(3, 1) != RULES) return new Ticket(key, stamp, 0, 0);
                    return new Ticket(key, stamp, after, row.getInt(2));
                }
            } catch (JSONException e) { throw new IOException("Unreadable song lookup state.", e); }
        }
        return new Ticket(key, stamp, 0, 0);
    }
    private void store(Ticket t, long after, int failures) throws IOException {
        String value = new JSONArray().put(t.stamp).put(after).put(failures).put(RULES).toString();
        if (!ledger.edit().putString(t.key, value).commit()) throw new IOException("Couldn't save song lookup state.");
    }
    private static File path(File directory, String key) { return new File(directory, key.substring(0, key.indexOf(':')) + ".json"); }
    private static SavedLyrics readSavedLyrics(File directory, String key, String stamp) throws IOException {
        try (InputStream input = new AtomicFile(path(directory, key)).openRead()) {
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = input.read(buf)) != -1) {
                if (data.size() + n > 1024 * 1024) throw new IOException("Saved lyrics exceed the cache limit.");
                data.write(buf, 0, n);
            }
            JSONArray row = new JSONArray(new String(data.toByteArray(), StandardCharsets.UTF_8));
            return row.getString(0).equals(stamp)
                    ? new SavedLyrics(new AutoLyrics.Text(row.getString(1), row.getString(2)), row.optBoolean(3, false))
                    : null;
        } catch (FileNotFoundException e) {
            if (path(directory, key).exists()) throw e;
            return null;
        } catch (JSONException e) { throw new IOException("Unreadable saved lyrics.", e); }
    }
    private static AutoLyrics.Text readText(File directory, String key, String stamp) throws IOException {
        SavedLyrics saved = readSavedLyrics(directory, key, stamp);
        return saved == null ? null : saved.text();
    }
    private static void saveText(File directory, String key, String stamp, AutoLyrics.Text text, boolean manual) throws IOException {
        Files.createDirectories(directory.toPath());
        AtomicFile file = new AtomicFile(path(directory, key));
        FileOutputStream out = file.startWrite();
        try {
            out.write(new JSONArray().put(stamp).put(text.body()).put(text.source()).put(manual)
                    .toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException e) { file.failWrite(out); throw e; }
    }
    private static void saveLyricsReport(File directory, String key, String stamp, AutoLyrics.Report report) throws IOException {
        Files.createDirectories(directory.toPath());
        JSONObject json;
        try {
            json = new JSONObject().put("stamp", stamp).put("status", report.status()).put("reason", report.reason())
                    .put("log", new JSONArray(report.log()));
            if (report.text() != null) {
                json.put("text", new JSONObject().put("body", report.text().body()).put("source", report.text().source()));
            }
            JSONArray candidates = new JSONArray();
            for (AutoLyrics.Option o : report.candidates()) {
                JSONObject item = new JSONObject().put("id", o.id()).put("trackName", o.trackName())
                        .put("artistName", o.artistName()).put("albumName", o.albumName())
                        .put("durationMs", o.durationMs()).put("note", o.note());
                if (o.text() != null) {
                    item.put("body", o.text().body()).put("source", o.text().source());
                }
                candidates.put(item);
            }
            json.put("candidates", candidates);
        } catch (JSONException e) { throw new IOException("Couldn't format lyrics diagnostics.", e); }
        AtomicFile file = new AtomicFile(path(directory, key));
        FileOutputStream out = file.startWrite();
        try {
            out.write(json.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException e) { file.failWrite(out); throw e; }
    }
    private static AutoLyrics.Report readLyricsReport(File directory, String key, String expectedStamp) {
        File target = path(directory, key);
        if (!target.exists()) return null;
        try (InputStream input = new AtomicFile(target).openRead()) {
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = input.read(buf)) != -1) {
                if (data.size() + n > 2 * 1024 * 1024) return null;
                data.write(buf, 0, n);
            }
            JSONObject obj = new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
            if (!expectedStamp.equals(obj.optString("stamp"))) return null;
            AutoLyrics.Text text = null;
            JSONObject t = obj.optJSONObject("text");
            if (t != null) {
                String body = t.optString("body", "");
                if (!body.isEmpty()) text = new AutoLyrics.Text(body, t.optString("source", ""));
            }
            List<AutoLyrics.Option> candidates = new ArrayList<>();
            JSONArray rows = obj.optJSONArray("candidates");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject c = rows.optJSONObject(i);
                    if (c == null) continue;
                    String body = c.optString("body", "");
                    if (body.isEmpty()) continue;
                    candidates.add(new AutoLyrics.Option(c.optString("id"), c.optString("trackName"),
                            c.optString("artistName"), c.optString("albumName"), c.optLong("durationMs"),
                            new AutoLyrics.Text(body, c.optString("source")), c.optString("note")));
                }
            }
            return new AutoLyrics.Report(text, obj.optString("status", AutoLyrics.STATUS_NOT_FOUND),
                    obj.optString("reason"), strings(obj.optJSONArray("log")), candidates);
        } catch (IOException | JSONException unreadable) {
            return null;
        }
    }
    private static void saveReport(File directory, String key, String stamp, RecordingMatcher.Report report) throws IOException {
        Files.createDirectories(directory.toPath());
        JSONObject json;
        try {
            json = new JSONObject().put("stamp", stamp).put("status", report.status()).put("reason", report.reason())
                    .put("queries", new JSONArray(report.queries())).put("log", new JSONArray(report.log()));
            if (report.match() != null) {
                RecordingMatcher.Match m = report.match();
                json.put("match", new JSONObject().put("recordingId", m.recordingId()).put("title", m.title())
                        .put("artist", m.artist()).put("artists", new JSONArray(m.artists() == null ? Collections.emptyList() : m.artists()))
                        .put("album", m.album()).put("albumArtist", m.albumArtist())
                        .put("releaseGroupId", m.releaseGroupId()).put("durationMs", m.durationMs()));
            }
            JSONArray candidates = new JSONArray();
            for (RecordingMatcher.Candidate c : report.candidates()) {
                candidates.put(new JSONObject().put("trackId", c.trackId()).put("artistId", c.artistId())
                        .put("title", c.title()).put("artist", c.artist()).put("album", c.album())
                        .put("albumArtist", c.albumArtist()).put("film", c.film()).put("durationMs", c.durationMs())
                        .put("score", c.score()).put("note", c.note()).put("artworkUrl", c.artworkUrl()));
            }
            json.put("candidates", candidates);
        } catch (JSONException e) { throw new IOException("Couldn't format lookup diagnostics.", e); }
        AtomicFile file = new AtomicFile(path(directory, key));
        FileOutputStream out = file.startWrite();
        try {
            out.write(json.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException e) { file.failWrite(out); throw e; }
    }
    private static RecordingMatcher.Report readReport(File directory, Track raw, Library.Info rawInfo) {
        String key = hash(rawInfo.source().key()) + ":recording";
        String expectedStamp = stamp(raw, rawInfo.source(), "", raw);
        return readReport(directory, key, expectedStamp);
    }
    private static RecordingMatcher.Report readReport(File directory, String key, String expectedStamp) {
        File target = path(directory, key);
        if (!target.exists()) return null;
        try (InputStream input = new AtomicFile(target).openRead()) {
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = input.read(buf)) != -1) {
                if (data.size() + n > 512 * 1024) return null;
                data.write(buf, 0, n);
            }
            JSONObject obj = new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
            if (!expectedStamp.equals(obj.optString("stamp"))) return null;
            RecordingMatcher.Match match = null;
            JSONObject m = obj.optJSONObject("match");
            if (m != null) {
                match = new RecordingMatcher.Match(m.optString("recordingId"), m.optString("title"), m.optString("artist"),
                        strings(m.optJSONArray("artists")), m.optString("album"), m.optString("albumArtist"),
                        m.optString("releaseGroupId"), m.optLong("durationMs"));
            }
            List<RecordingMatcher.Candidate> candidates = new ArrayList<>();
            JSONArray rows = obj.optJSONArray("candidates");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject c = rows.optJSONObject(i);
                    if (c == null || c.optLong("trackId") <= 0) continue;
                    candidates.add(new RecordingMatcher.Candidate(c.optLong("trackId"), c.optLong("artistId"),
                            c.optString("title"), c.optString("artist"), c.optString("album"),
                            c.optString("albumArtist"), c.optString("film"), c.optLong("durationMs"),
                            c.optInt("score"), c.optString("note"), c.optString("artworkUrl")));
                }
            }
            return new RecordingMatcher.Report(match, obj.optString("status", RecordingMatcher.STATUS_NO_MATCH),
                    obj.optString("reason"), strings(obj.optJSONArray("queries")), strings(obj.optJSONArray("log")), candidates);
        } catch (IOException | JSONException unreadable) {
            return null;
        }
    }
    private static List<String> strings(JSONArray array) {
        if (array == null) return Collections.emptyList();
        List<String> out = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "");
            if (!value.isEmpty()) out.add(value);
        }
        return out;
    }
    private static String stamp(Track raw, Library.Source source, String id, Track shown) {
        // Keeps the trailing "true" so lyrics saved before lookups became always-on stay valid.
        return hash(raw.uri() + "\n" + source + "\n" + raw.title() + "\n" + raw.artist() + "\n" + raw.album()
                + "\n" + raw.duration() + (id.isEmpty() ? "" : "\n" + id + "\n" + shown.title() + "\n" + shown.artist() + "\n"
                + shown.album() + "\ntrue"));
    }

    /** Keeps lookup results when only the file's bytes changed (an embedded cover) and they were saved for {@code before}. */
    static void restamp(Context ctx, Track raw, Library.Source before, Library.Source after, String id, Track shown) throws IOException {
        if (before.equals(after) || !before.key().equals(after.key())) return;
        SharedPreferences ledger = ctx.getApplicationContext().getSharedPreferences(LEDGER, Context.MODE_PRIVATE);
        SharedPreferences.Editor edit = ledger.edit();
        boolean moved = false;
        for (String lookup : id.isEmpty() ? new String[]{""} : new String[]{"", id}) {
            String key = hash(before.key()) + (lookup.isEmpty() ? ":recording" : ":lyrics");
            String from = stamp(raw, before, lookup, shown), to = stamp(raw, after, lookup, shown);
            String data = ledger.getString(key, null);
            try {
                JSONArray row = data == null ? null : new JSONArray(data);
                if (row != null && from.equals(row.getString(0))) { edit.putString(key, row.put(0, to).toString()); moved = true; }
            } catch (JSONException e) { throw new IOException("Unreadable song lookup state.", e); }
            if (lookup.isEmpty()) {
                File reports = new File(ctx.getNoBackupFilesDir(), REPORTS);
                RecordingMatcher.Report savedReport = readReport(reports, key, from);
                if (savedReport != null) saveReport(reports, key, to, savedReport);
                continue;
            }
            File directory = new File(ctx.getNoBackupFilesDir(), LYRICS);
            SavedLyrics saved = readSavedLyrics(directory, key, from);
            if (saved != null) saveText(directory, key, to, saved.text(), saved.manual());
            File lyricsReports = new File(ctx.getNoBackupFilesDir(), LYRICS_REPORTS);
            AutoLyrics.Report savedLyricsReport = readLyricsReport(lyricsReports, key, from);
            if (savedLyricsReport != null) saveLyricsReport(lyricsReports, key, to, savedLyricsReport);
        }
        if (moved && !edit.commit()) throw new IOException("Couldn't save song lookup state.");
    }
    private static String hash(String s) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
}
