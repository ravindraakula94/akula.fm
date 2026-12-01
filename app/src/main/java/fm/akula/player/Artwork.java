package fm.akula.player;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio.Media;
import android.util.AtomicFile;
import android.util.Log;
import android.util.LruCache;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** Looks up local covers off the UI thread. Playback never makes a network request. */
final class Artwork {
    private static final Uri IMPORTS = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    private final Context app;
    private final Consumer<Bitmap> display;
    private final ExecutorService reads = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> cache = new LruCache<>(6 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private String selected = "";
    private boolean closed;
    private int generation;
    private Future<?> request;
    private Bitmap current;

    Artwork(Context ctx, Consumer<Bitmap> display) {
        app = ctx.getApplicationContext();
        this.display = display;
    }
    Bitmap current() { return current; }
    void select(String id) {
        if (closed || id.equals(selected)) return;
        selected = id;
        int ticket = ++generation;
        if (request != null) request.cancel(true);
        current = cache.get(id);
        display.accept(current);
        if (id.isEmpty() || current != null) return;
        Uri uri = Uri.parse(id);
        if (!"content".equals(uri.getScheme())) return;
        request = reads.submit(() -> {
            Bitmap ready = read(uri);
            app.getMainExecutor().execute(() -> {
                if (ticket != generation || closed || ready == null) return;
                cache.put(id, ready); current = ready; display.accept(ready);
            });
        });
    }
    void saved(Uri uri) {
        String id = uri.toString();
        cache.remove(id);
        if (selected.equals(id)) { selected = ""; select(id); }
    }
    private Bitmap read(Uri uri) {
        try {
            File local = coverFile(app, uri);
            if (local != null && local.isFile()) {
                try (InputStream input = new AtomicFile(local).openRead()) {
                    Bitmap art = BitmapFactory.decodeStream(input);
                    if (art != null) return art;
                }
                Log.w("AkulaArtwork", "Unreadable saved cover; checking embedded artwork");
            }
            try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
                metadata.setDataSource(app, uri);
                return decode(metadata.getEmbeddedPicture());
            }
        } catch (IOException | SecurityException | IllegalArgumentException | IllegalStateException e) {
            Log.w("AkulaArtwork", "Could not read the track cover", e);
            return null;
        }
    }
    private static Bitmap decode(byte[] picture) {
        if (picture == null || picture.length == 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(picture, 0, picture.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
        opts.inSampleSize = 1;
        while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 768) opts.inSampleSize *= 2;
        opts.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(picture, 0, picture.length, opts);
    }
    /** A JPEG cover and its pixel size. */
    record Cover(byte[] jpeg, int width, int height) {}

    /** Private covers for the current MediaStore collection, or null when MediaStore has no version. */
    static File coverDirectory(Context app) {
        String version = MediaStore.getVersion(app);
        if (version == null) return null;
        // After a MediaStore database rebuild an old numeric ID may belong to a different song.
        String collection = UUID.nameUUIDFromBytes(version.getBytes(StandardCharsets.UTF_8)).toString();
        return new File(app.getNoBackupFilesDir(), "covers/" + collection);
    }
    static File coverFile(Context app, Uri track) {
        if (!track.toString().startsWith(IMPORTS + "/")) return null;
        String id = track.getLastPathSegment();
        if (id == null || !id.matches("[0-9]+")) return null;
        File directory = coverDirectory(app);
        return directory == null ? null : new File(directory, id + ".jpg");
    }
    /** Keeps a private copy of the cover for a track whose file could not carry it. */
    static void remember(Context ctx, Uri track, Cover cover) throws IOException {
        File path = coverFile(ctx, track);
        if (path == null) throw new IOException("Unable to identify artwork for saved media.");
        Files.createDirectories(path.getParentFile().toPath());
        AtomicFile atomic = new AtomicFile(path);
        FileOutputStream out = atomic.startWrite();
        try {
            out.write(cover.jpeg());
            atomic.finishWrite(out);
        } catch (IOException e) { atomic.failWrite(out); throw e; }
    }
    static void forget(Context ctx, Uri track) {
        File path = coverFile(ctx, track);
        if (path != null) new AtomicFile(path).delete();
    }
    static Uri remember(Context ctx, String fileName, YouTube.Video video, Bitmap cached) throws IOException {
        Uri track;
        try (Cursor c = ctx.getContentResolver().query(IMPORTS, new String[]{Media._ID},
                Media.RELATIVE_PATH + "=? AND " + Media.DISPLAY_NAME + "=? AND " + Media.IS_PENDING + "=0",
                new String[]{AudioDownload.DIRECTORY,fileName}, null)) {
            if (c == null || !c.moveToFirst()) throw new FileNotFoundException("Saved track is no longer available.");
            track = ContentUris.withAppendedId(IMPORTS, c.getLong(0));
        }
        Bitmap image = cached != null ? cached : VideoResults.load(video.thumbnail().isEmpty()
                ? "https://i.ytimg.com/vi/" + video.id() + "/mqdefault.jpg" : video.thumbnail());
        File path = coverFile(ctx, track);
        if (path == null) throw new IOException("Unable to identify artwork for saved media.");
        Files.createDirectories(path.getParentFile().toPath());
        AtomicFile atomic = new AtomicFile(path);
        FileOutputStream out = atomic.startWrite();
        try {
            if (!image.compress(Bitmap.CompressFormat.JPEG, 88, out)) throw new IOException("Could not encode the video thumbnail.");
            atomic.finishWrite(out);
        } catch (IOException e) { atomic.failWrite(out); throw e; }
        return track;
    }
    void close() {
        closed = true; generation++;
        if (request != null) request.cancel(true);
        reads.shutdownNow(); cache.evictAll(); current = null;
    }
}
