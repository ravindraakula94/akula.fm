package fm.akula.player;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio.Media;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.AtomicFile;
import android.util.Log;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Moves covers that earlier versions kept only in private storage into the downloaded songs, so they survive a
 * reinstall. Each rewrite is journaled: the original bytes stay in no-backup storage until MediaStore indexes the result.
 */
final class CoverMigration {
    static final String PREFS = "cover_migration_v1";
    private static final String TAG = "AkulaArtwork";
    private static final Uri AUDIO = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    private static final Pattern COVER = Pattern.compile("([0-9]{1,18})\\.jpg"),
            JOURNAL = Pattern.compile("([0-9]{1,18})\\.(json|tmp|new|orig)");
    /** MediaStore reads the library's raw tags from these, so a rewrite must keep every one. */
    private static final int[] KEPT = {MediaMetadataRetriever.METADATA_KEY_DURATION, MediaMetadataRetriever.METADATA_KEY_TITLE,
            MediaMetadataRetriever.METADATA_KEY_ARTIST, MediaMetadataRetriever.METADATA_KEY_ALBUM,
            MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST, MediaMetadataRetriever.METADATA_KEY_COMPILATION};
    private static final int GONE = 0, WAIT = 1, READY = 2;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object RUN = new Object();
    static final Object EDIT = new Object();
    // Main thread only.
    private static WeakReference<MainActivity> latest = new WeakReference<>(null);
    private static boolean running, finished;

    private record Result(int embedded, boolean complete) {}
    private record Content(long length, String sha256) {}

    private final Context app;
    private final ContentResolver resolver;
    private final SharedPreferences prefs;
    private final TrackCredits credits;
    private final File journal;
    private final String collection;
    private final Callable<Set<String>> queued;
    private final Consumer<Uri> changed;
    private final CancellationSignal cancel = new CancellationSignal();
    private int embedded;
    private boolean stopped;

    private CoverMigration(Context app, String collection, Callable<Set<String>> queued, Consumer<Uri> changed) {
        this.app = app; this.collection = collection; this.queued = queued; this.changed = changed;
        resolver = app.getContentResolver();
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        credits = new TrackCredits(app);
        journal = new File(app.getNoBackupFilesDir(), "cover-migration");
    }

    /** Main thread. Starts or resumes the one-time move while {@code activity} can tell which songs are queued. */
    static void start(MainActivity activity) {
        latest = new WeakReference<>(activity);
        if (running || finished) return;
        running = true;
        Context app = activity.getApplicationContext();
        new Thread(() -> {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            Result result = new Result(0, true);
            try {
                result = run(app, CoverMigration::queuedOnMain, uri -> MAIN.post(() -> {
                    MainActivity a = usable();
                    if (a != null) a.player.artwork.saved(uri);
                }));
            } catch (RuntimeException e) {
                Log.w(TAG, "Saved covers couldn't be moved into their songs", e);
            } finally {
                Result done = result;
                MAIN.post(() -> {
                    running = false;
                    finished = done.complete;
                    PendingCovers.retry();
                    MainActivity a = usable();
                    if (done.embedded > 0 && a != null) a.refresh();
                });
            }
        }, "akula-cover-migration").start();
    }

    /** Moves every saved cover it can, synchronously and off the main thread; returns how many songs gained one. */
    static int migrate(Context context, Callable<Set<String>> queued) {
        return run(context.getApplicationContext(), queued, uri -> {}).embedded;
    }

    private static Result run(Context app, Callable<Set<String>> queued, Consumer<Uri> changed) {
        synchronized (RUN) {
            File covers = Artwork.coverDirectory(app);
            if (covers == null) return new Result(0, true);
            CoverMigration job = new CoverMigration(app, covers.getName(), queued, changed);
            job.recover();
            if (!job.stopped) job.move(covers);
            return new Result(job.embedded, !job.stopped);
        }
    }

    /** The play queue, waiting for the player to connect; null when it's still unknown, which stops the run. */
    private static Set<String> queuedOnMain() throws Exception {
        long end = SystemClock.elapsedRealtime() + 15_000;
        while (true) {
            FutureTask<Set<String>> task = new FutureTask<>(() -> {
                MainActivity a = usable();
                if (a == null) throw new IllegalStateException("The app closed.");
                return a.player.queued();
            });
            MAIN.post(task);
            Set<String> ids;
            try { ids = task.get(5, TimeUnit.SECONDS); }
            finally { task.cancel(false); }
            // On a cold start the library is usually published before the player connects.
            if (ids != null || SystemClock.elapsedRealtime() > end) return ids;
            SystemClock.sleep(250);
        }
    }

    private static MainActivity usable() {
        MainActivity a = latest.get();
        return a == null || a.isFinishing() || a.isDestroyed() ? null : a;
    }

    private void recover() {
        for (long id : ids(journal, JOURNAL)) {
            try { synchronized (EDIT) { recover(id); } }
            catch (IOException | RuntimeException e) { Log.w(TAG, "Couldn't finish moving the cover into song " + id, e); }
            if (stopped) return;
        }
    }

    private void recover(long id) throws IOException {
        Uri uri = ContentUris.withAppendedId(AUDIO, id);
        Library.Source old = load(id);
        if (old == null) { clean(id); return; }
        int state = state(uri);
        if (state == GONE) clean(id);
        if (state != READY) return;
        File orig = file(id, ".orig"), next = file(id, ".new");
        Content now = content(resolver.openInputStream(uri));
        if (next.isFile() && now.equals(content(new FileInputStream(next)))) { finish(id, uri, old, next.length()); return; }
        if (now.equals(content(new FileInputStream(orig)))) {
            // A crashed restore may already have moved saved details to the restored file's stamp.
            Library.Source current = settle(uri, old, null, orig.length());
            if (!current.equals(old)) save(id, old = current);
        } else if (idle(uri)) old = restore(id, uri, old);
        else return;
        embed(id, uri, old);
    }

    private void move(File covers) {
        for (long id : ids(covers, COVER)) {
            try { synchronized (EDIT) { move(id); } }
            catch (IOException | RuntimeException e) { Log.w(TAG, "Couldn't move the saved cover into song " + id, e); }
            if (stopped) return;
        }
    }

    private void move(long id) throws IOException {
        Uri uri = ContentUris.withAppendedId(AUDIO, id);
        if (prefs.contains(key(id)) || file(id, ".json").exists() || PendingCovers.has(app, uri)) return;
        int state = state(uri);
        if (state == GONE) Artwork.forget(app, uri);
        if (state != READY || !idle(uri)) return;
        if (picture(uri) != null) {
            Artwork.forget(app, uri);
            mark(id, "done");
            changed.accept(uri);
            return;
        }
        Library.Source old = source(Library.media(resolver, uri, cancel));
        if (old == null) return;
        try {
            Files.createDirectories(journal.toPath());
            try (InputStream in = resolver.openInputStream(uri); FileOutputStream out = new FileOutputStream(file(id, ".orig"))) {
                if (in == null) throw new FileNotFoundException("Song " + id + " is unavailable.");
                copy(in, out);
                out.getFD().sync();
            }
            save(id, old);
        } catch (IOException | RuntimeException e) { clean(id); throw e; }
        embed(id, uri, old);
    }

    /** Builds, checks and writes back the song journaled for {@code id}, whose file still holds the original bytes. */
    private void embed(long id, Uri uri, Library.Source old) throws IOException {
        File orig = file(id, ".orig"), next = file(id, ".new"), cover = Artwork.coverFile(app, uri);
        boolean built;
        try {
            Files.deleteIfExists(next.toPath());
            if (cover == null || !cover.isFile()) { clean(id); return; }
            byte[] jpeg = new AtomicFile(cover).readFully();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
            built = bounds.outWidth > 0 && bounds.outHeight > 0 && built(orig, next, jpeg, bounds.outWidth, bounds.outHeight);
        } catch (IOException | RuntimeException e) { clean(id); throw e; }
        if (!built) {
            Log.i(TAG, "Song " + id + " can't carry its cover; keeping the private copy");
            clean(id); mark(id, "unsupported");
            return;
        }
        if (!idle(uri) || PendingCovers.has(app, uri) || !PlaybackFiles.LIVE.beginWrite(uri)) { clean(id); return; }
        try { write(uri, next); }
        catch (SecurityException notOwned) {
            Log.i(TAG, "Song " + id + " belongs to another app; keeping the private cover");
            clean(id); mark(id, "unsupported");
            return;
        } catch (IOException | RuntimeException e) {
            try { restoreWhileWriting(id, uri, old); clean(id); }
            catch (IOException | RuntimeException again) { e.addSuppressed(again); }
            throw e;
        } finally {
            PlaybackFiles.LIVE.endWrite();
        }
        finish(id, uri, old, next.length());
    }

    /** Whether {@code next} is {@code orig} carrying this cover, with everything MediaStore reads left as it was. */
    private static boolean built(File orig, File next, byte[] jpeg, int width, int height) throws IOException {
        try {
            if (!CoverTags.write(orig, next, jpeg, width, height)) return false;
        } catch (RuntimeException malformed) {
            Log.w(TAG, "Couldn't add a cover to " + orig.getName(), malformed);
            return false;
        }
        try (MediaMetadataRetriever before = new MediaMetadataRetriever(); MediaMetadataRetriever after = new MediaMetadataRetriever()) {
            before.setDataSource(orig.getPath());
            after.setDataSource(next.getPath());
            if (before.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION) == null) return false;
            for (int key : KEPT) if (!Objects.equals(before.extractMetadata(key), after.extractMetadata(key))) return false;
            return Arrays.equals(jpeg, after.getEmbeddedPicture());
        } catch (RuntimeException unreadable) { return false; }
    }

    private void finish(long id, Uri uri, Library.Source old, long length) throws IOException {
        settle(uri, old, old, length);
        Artwork.forget(app, uri);
        clean(id);
        mark(id, "done");
        embedded++;
        changed.accept(uri);
    }

    private Library.Source restore(long id, Uri uri, Library.Source old) throws IOException {
        if (!PlaybackFiles.LIVE.beginWrite(uri)) throw new IOException("Song is still in use.");
        try { return restoreWhileWriting(id, uri, old); }
        finally { PlaybackFiles.LIVE.endWrite(); }
    }

    private Library.Source restoreWhileWriting(long id, Uri uri, Library.Source old) throws IOException {
        File orig = file(id, ".orig");
        Library.Source prior = source(Library.media(resolver, uri, cancel));
        write(uri, orig);
        Library.Source now = settle(uri, old, prior, orig.length());
        save(id, now);
        return now;
    }

    /** Waits for MediaStore to index the write that replaced {@code prior}, then moves saved song details to the new stamp. */
    private Library.Source settle(Uri uri, Library.Source old, Library.Source prior, long length) throws IOException {
        long end = SystemClock.elapsedRealtime() + 10_000;
        Library.Scan scan;
        while (true) {
            scan = Library.media(resolver, uri, cancel);
            Library.Source now = source(scan);
            if (now != null && now.bytes() == length && !now.equals(prior)) break;
            if (SystemClock.elapsedRealtime() > end) { Log.w(TAG, "MediaStore hasn't indexed rewritten song " + uri); break; }
            SystemClock.sleep(200);
        }
        Library.Source now = source(scan);
        if (now == null || now.equals(old)) return old;
        credits.restamp(old, now);
        try {
            Library.Scan shown = credits.apply(scan);
            Track raw = scan.tracks().get(0), track = shown.tracks().get(0);
            AutoLibrary.restamp(app, raw, old, now, shown.info(track).recordingId(), track);
        } catch (IOException | RuntimeException e) { Log.w(TAG, "Lookups for a rewritten song will run again", e); }
        return now;
    }

    private void write(Uri uri, File source) throws IOException {
        try (InputStream in = new FileInputStream(source)) {
            ParcelFileDescriptor fd = resolver.openFileDescriptor(uri, "wt");
            if (fd == null) throw new FileNotFoundException("The song is unavailable.");
            try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                copy(in, out);
                out.getChannel().truncate(source.length());
                out.getFD().sync();
            }
        }
    }

    /** GONE only when the song is certainly deleted: without audio access, another app's song is just invisible. */
    @SuppressWarnings("deprecation")
    private int state(Uri uri) {
        Cursor rows;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bundle args = new Bundle();
            args.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
            args.putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE);
            rows = resolver.query(uri, new String[]{Media.IS_PENDING, Media.IS_TRASHED}, args, null);
        } else rows = resolver.query(MediaStore.setIncludePending(uri), new String[]{Media.IS_PENDING}, null, null, null);
        try (Cursor c = rows) {
            if (c == null) throw new IllegalStateException("MediaStore is unavailable.");
            if (!c.moveToFirst()) return canReadAudio() ? GONE : WAIT;
            for (int i = 0; i < c.getColumnCount(); i++) if (c.getInt(i) != 0) return WAIT;
            return READY;
        }
    }

    private boolean canReadAudio() {
        return app.checkSelfPermission(Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** Whether the song is out of the play queue. A queue that can't be read stops the run until the next start. */
    private boolean idle(Uri uri) {
        Set<String> ids;
        try { ids = queued.call(); } catch (Exception unavailable) { ids = null; }
        if (ids == null) stopped = true;
        return ids != null && !ids.contains(uri.toString());
    }

    private byte[] picture(Uri uri) throws IOException {
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(app, uri);
            return metadata.getEmbeddedPicture();
        }
    }

    private static Library.Source source(Library.Scan scan) {
        return scan.tracks().isEmpty() ? null : scan.info(scan.tracks().get(0)).source();
    }

    /** The journaled stamp of the original song, or null if there's no usable journal for this MediaStore collection. */
    private Library.Source load(long id) throws IOException {
        File entry = file(id, ".json");
        if (!entry.isFile() || !file(id, ".orig").isFile()) return null;
        try {
            JSONObject saved = new JSONObject(new String(Files.readAllBytes(entry.toPath()), StandardCharsets.UTF_8));
            if (!collection.equals(saved.getString("collection"))) return null;
            return new Library.Source(saved.getString("key"), saved.getLong("bytes"), saved.getLong("modified"), saved.getString("revision"));
        } catch (JSONException unreadable) { return null; }
    }

    /** Written only once the original is safely copied, so an entry always has its original. */
    private void save(long id, Library.Source source) throws IOException {
        File temp = file(id, ".tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(new JSONObject().put("collection", collection).put("key", source.key()).put("bytes", source.bytes())
                    .put("modified", source.modifiedSeconds()).put("revision", source.revision()).toString()
                    .getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (JSONException e) { throw new IOException("Couldn't journal song " + id, e); }
        Files.move(temp.toPath(), file(id, ".json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        // The song is rewritten next, so the entry and its original must survive a power loss too.
        try {
            FileDescriptor directory = Os.open(journal.getPath(), OsConstants.O_RDONLY, 0);
            try { Os.fsync(directory); } finally { Os.close(directory); }
        } catch (ErrnoException e) { throw new IOException("Couldn't journal song " + id, e); }
    }

    private void clean(long id) {
        for (String part : new String[]{".json", ".tmp", ".new", ".orig"}) file(id, part).delete();
    }

    private File file(long id, String part) { return new File(journal, id + part); }
    /** A crashed migration must never replay an older backup over a new user edit. Caller holds EDIT. */
    static void finishJournal(Context app, Uri uri, PlaybackFiles playback) throws IOException {
        if (!uri.toString().startsWith(AUDIO + "/")) return;
        File entry = new File(app.getNoBackupFilesDir(), "cover-migration/" + uri.getLastPathSegment() + ".json");
        if (!entry.isFile()) return;
        File collection = Artwork.coverDirectory(app);
        if (collection == null) throw new IOException("MediaStore is unavailable.");
        CoverMigration job = new CoverMigration(app, collection.getName(),
                () -> playback.idle(uri) ? Collections.emptySet() : Collections.singleton(uri.toString()), changed -> {});
        job.recover(ContentUris.parseId(uri));
        if (entry.isFile()) throw new IOException("The previous cover move is unfinished.");
    }
    private String key(long id) { return collection + ":" + id; }
    private void mark(long id, String state) throws IOException {
        if (!prefs.edit().putString(key(id), state).commit()) throw new IOException("Couldn't save cover move progress.");
    }

    private static Set<Long> ids(File directory, Pattern names) {
        Set<Long> ids = new TreeSet<>();
        String[] list = directory.list();
        if (list != null) for (String name : list) {
            Matcher m = names.matcher(name);
            if (m.matches()) ids.add(Long.parseLong(m.group(1)));
        }
        return ids;
    }

    private static Content content(InputStream input) throws IOException {
        if (input == null) throw new FileNotFoundException("The song is unavailable.");
        try (InputStream in = input) {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[64 * 1024];
            long length = 0;
            for (int n; (n = in.read(buffer)) != -1; length += n) sha.update(buffer, 0, n);
            return new Content(length, Base64.getEncoder().encodeToString(sha.digest()));
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
    }
}
