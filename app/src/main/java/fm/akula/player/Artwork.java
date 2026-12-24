package fm.akula.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio.Media;
import android.util.AtomicFile;
import android.util.Log;
import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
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
    private Consumer<Uri> watcher = uri -> {};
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
        if (!"content".equals(uri.getScheme()) && !"file".equals(uri.getScheme())) return;
        request = reads.submit(() -> {
            Bitmap ready;
            try { ready = read(app, uri, 0); }
            catch (IOException | RuntimeException e) {
                Log.w("AkulaArtwork", "Could not read the track cover", e);
                return;
            }
            app.getMainExecutor().execute(() -> {
                if (ticket != generation || closed || ready == null) return;
                cache.put(id, ready); current = ready; display.accept(ready);
            });
        });
    }
    /** Calls {@code watcher} on the UI thread after each change to a song's cover. */
    void watch(Consumer<Uri> watcher) { this.watcher = watcher; }
    void saved(Uri uri) {
        String id = uri.toString();
        cache.remove(id);
        if (selected.equals(id)) { selected = ""; select(id); }
        watcher.accept(uri);
    }
    /** The middle square of a song's cover, about {@code edge} pixels wide, or null if it has none. Opens files, so call it off the UI thread. */
    static Bitmap thumbnail(Context app, Uri uri, int edge) throws IOException {
        Bitmap art = read(app, uri, edge);
        if (art == null) return null;
        int side = Math.min(art.getWidth(), art.getHeight());
        Matrix fit = new Matrix();
        if (side > edge) fit.setScale((float) edge / side, (float) edge / side);
        return Bitmap.createBitmap(art, (art.getWidth() - side) / 2, (art.getHeight() - side) / 2, side, side, fit, true);
    }
    /** Reads a cover for the player, or one just large enough for a thumbnail when {@code edge} isn't 0. */
    private static Bitmap read(Context app, Uri uri, int edge) throws IOException {
        File pending = PendingCovers.image(app, uri);
        if (pending != null && pending.isFile()) {
            try {
                Bitmap art = decode(Files.readAllBytes(pending.toPath()), edge);
                if (art != null) return art;
            } catch (IOException e) {
                Log.i("AkulaArtwork", "Pending cover changed; checking saved artwork", e);
            }
        }
        File local = coverFile(app, uri);
        if (local != null && local.isFile()) {
            byte[] saved = new AtomicFile(local).readFully();
            Bitmap art = edge == 0 ? BitmapFactory.decodeByteArray(saved, 0, saved.length) : decode(saved, edge);
            if (art != null) return art;
            Log.w("AkulaArtwork", "Unreadable saved cover; checking embedded artwork");
        }
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(app, uri);
            return decode(metadata.getEmbeddedPicture(), edge);
        }
    }
    private static Bitmap decode(byte[] picture, int edge) {
        if (picture == null || picture.length == 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(picture, 0, picture.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null;
        opts.inSampleSize = 1;
        if (edge == 0) while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 768) opts.inSampleSize *= 2;
        // Only powers of two decode fast. A tenth too small looks the same as twice too large and takes a quarter of the memory.
        else while (Math.min(opts.outWidth, opts.outHeight) / (opts.inSampleSize * 2) >= edge * .9f) opts.inSampleSize *= 2;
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
        remember(path, cover);
    }
    static void remember(File path, Cover cover) throws IOException {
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
    /** The sharpest available cover for a video. Uses the network, so call it off the UI thread. */
    static Cover cover(YouTube.Video video, Bitmap listed) throws IOException {
        boolean known = video.id().matches("[A-Za-z0-9_-]{11}");
        for (String size : known ? new String[]{"maxresdefault", "hq720"} : new String[0]) {
            try {
                Cover cover = jpeg(VideoResults.fetch("https://i.ytimg.com/vi/" + video.id() + "/" + size + ".jpg"));
                if (cover.width() >= 480) return cover;
            } catch (IOException e) { Log.i("AkulaArtwork", "No " + size + " cover: " + e.getMessage()); }
        }
        if (listed != null) return encode(listed);
        if (!video.thumbnail().isEmpty()) return jpeg(VideoResults.fetch(video.thumbnail()));
        return known ? jpeg(VideoResults.fetch("https://i.ytimg.com/vi/" + video.id() + "/mqdefault.jpg")) : null;
    }
    /** Keeps JPEG bytes as they are and re-encodes other image formats. */
    static Cover jpeg(byte[] image) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("Unreadable cover image.");
        if ("image/jpeg".equals(bounds.outMimeType)) return new Cover(image, bounds.outWidth, bounds.outHeight);
        Bitmap bitmap = BitmapFactory.decodeByteArray(image, 0, image.length);
        if (bitmap == null) throw new IOException("Unreadable cover image.");
        try { return encode(bitmap); } finally { bitmap.recycle(); }
    }
    /** A song's cover just as it's saved, so that it can be put back later, or null. Opens files, so call it off the UI thread. */
    static Cover original(Context app, Uri track) {
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            for (File saved : new File[]{PendingCovers.image(app, track), coverFile(app, track)}) {
                if (saved == null || !saved.isFile()) continue;
                try { return jpeg(new AtomicFile(saved).readFully()); }
                catch (IOException e) { Log.i("AkulaArtwork", "Unreadable saved cover; checking the next one", e); }
            }
            metadata.setDataSource(app, track);
            byte[] picture = metadata.getEmbeddedPicture();
            return picture == null ? null : jpeg(picture);
        } catch (IOException | RuntimeException e) {
            Log.w("AkulaArtwork", "Could not read the track cover", e);
            return null;
        }
    }
    private static Cover encode(Bitmap bitmap) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)) throw new IOException("Could not encode the cover.");
        return new Cover(out.toByteArray(), bitmap.getWidth(), bitmap.getHeight());
    }
    void close() {
        closed = true; generation++;
        if (request != null) request.cancel(true);
        reads.shutdownNow(); cache.evictAll(); current = null;
    }
}
