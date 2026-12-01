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
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;

final class AutoLibrary {
    interface Identifier { RecordingMatcher.Match find(Track track, Library.Info info) throws IOException, InterruptedException; }
    interface Reader { AutoLyrics.Text find(Track track) throws IOException, InterruptedException; }
    private record LibraryState(Library.Scan raw, Library.Scan resolved, long epoch) {}
    private record Entry(Track shown, Library.Source source, String id, AutoLyrics.Text text) {}
    private record Ticket(String key, String stamp, long after, int failures) {}
    /** Bump when RecordingMatcher or AutoLyrics rules change so songs they missed are looked up again. */
    private static final int RULES = 5;
    private static final String LEDGER = "auto_library_v1", LYRICS = "song-lyrics-v1";

    private final TrackCredits credits;
    private final Identifier identifier;
    private final Reader reader;
    private final SharedPreferences ledger;
    private final File directory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1);
    private final Runnable changed, lyricsChanged;
    private final Consumer<String> warnings;
    private final LruCache<String, Entry> visible = new LruCache<>(2 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Entry value) { return 64 + value.text.body().length() * 2; }
    };
    private LibraryState state;
    private boolean closed;
    private long epoch;
    private ScheduledFuture<?> pending;
    private String priority, requestedId;

    AutoLibrary(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged, Consumer<String> warnings) {
        this(ctx, credits, changed, lyricsChanged, warnings, RecordingMatcher::identify,
                t -> AutoLyrics.lookup(ctx.getApplicationContext(), t));
    }
    AutoLibrary(Context ctx, TrackCredits credits, Runnable changed, Runnable lyricsChanged, Consumer<String> warnings,
                Identifier identifier, Reader reader) {
        this.credits = credits; this.changed = changed; this.lyricsChanged = lyricsChanged; this.warnings = warnings;
        this.identifier = identifier; this.reader = reader;
        ledger = ctx.getApplicationContext().getSharedPreferences(LEDGER, Context.MODE_PRIVATE);
        directory = new File(ctx.getNoBackupFilesDir(), LYRICS);
        worker.setRemoveOnCancelPolicy(true);
    }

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
                try {
                    if (lyrics) {
                        AutoLyrics.Text text = reader.find(shown);
                        check(epochTicket);
                        if (!stillCurrent(snapshot, raw, info, id)) continue;
                        if (text != null) {
                            saveText(directory, key, stamp, text);
                            store(ticket, Long.MAX_VALUE, 0); display(snapshot, shown, id, text);
                        } else {
                            long until = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(7);
                            store(ticket, until, 0); next = Math.min(next, until);
                        }
                    } else {
                        if (!credits.automaticAllowed(raw, info)) continue;
                        RecordingMatcher.Match match = identifier.find(raw, info);
                        check(epochTicket);
                        if (!stillCurrent(snapshot, raw, info, "")) continue;
                        if (match != null) {
                            if (credits.saveAutomatic(raw, info, match)) post(epochTicket, changed);
                        } else {
                            long until = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30);
                            store(ticket, until, 0); next = Math.min(next, until);
                        }
                    }
                } catch (IOException | SecurityException e) {
                    check(epochTicket);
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
    private static AutoLyrics.Text readText(File directory, String key, String stamp) throws IOException {
        try (InputStream input = new AtomicFile(path(directory, key)).openRead()) {
            java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096]; int n;
            while ((n = input.read(buf)) != -1) {
                if (data.size() + n > 1024 * 1024) throw new IOException("Saved lyrics exceed the cache limit.");
                data.write(buf, 0, n);
            }
            JSONArray row = new JSONArray(new String(data.toByteArray(), StandardCharsets.UTF_8));
            return row.getString(0).equals(stamp) ? new AutoLyrics.Text(row.getString(1), row.getString(2)) : null;
        } catch (FileNotFoundException e) {
            if (path(directory, key).exists()) throw e;
            return null;
        } catch (JSONException e) { throw new IOException("Unreadable saved lyrics.", e); }
    }
    private static void saveText(File directory, String key, String stamp, AutoLyrics.Text text) throws IOException {
        Files.createDirectories(directory.toPath());
        AtomicFile file = new AtomicFile(path(directory, key));
        FileOutputStream out = file.startWrite();
        try {
            out.write(new JSONArray().put(stamp).put(text.body()).put(text.source()).toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (IOException e) { file.failWrite(out); throw e; }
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
            if (lookup.isEmpty()) continue;
            File directory = new File(ctx.getNoBackupFilesDir(), LYRICS);
            AutoLyrics.Text text = readText(directory, key, from);
            if (text != null) saveText(directory, key, to, text);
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
