package fm.akula.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.net.Uri;
import android.util.Log;
import android.util.LruCache;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Reads the covers that record stacks show, off the UI thread. Opening an audio file for its cover takes a while, so
 * recent covers stay in memory and a small copy of each is kept in the app's cache for later launches.
 */
final class StackCovers {
    /** How many of a playlist's newest songs to look through for ones that have a cover. */
    static final int SEARCH = 12;
    /** One version of a song's file. The version is empty when there's no telling whether the file changed. */
    record Song(Uri uri, String version) {
        static Song of(Track track, Library.Scan scan) {
            Library.Source file = scan.info(track).source();
            boolean known = file.bytes() >= 0 && file.modifiedSeconds() > 0;
            return new Song(track.uri(), known ? file.key() + ":" + file.bytes() + ":" + file.modifiedSeconds() + ":" + file.revision() : "");
        }
    }
    private final Context app;
    private final int edge;
    private final File folder;
    // Two at a time, and nothing more once closed.
    private final ThreadPoolExecutor reads = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
            new ThreadPoolExecutor.DiscardPolicy());
    private final LruCache<Song, Bitmap> cache = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(Song song, Bitmap cover) { return cover.getByteCount(); }
    };
    private final Set<Song> bare = ConcurrentHashMap.newKeySet();
    /** The songs last shown for each playlist, with null for the app's own sleeve. */
    private final Map<Long, List<Song>> shown = new HashMap<>();
    private volatile int changes;
    private volatile Bitmap tile;

    /** The largest sleeve, in an opened playlist's header, is about {@code edge} pixels wide. */
    StackCovers(Context context, int edge) {
        app = context.getApplicationContext();
        this.edge = edge;
        folder = new File(app.getCacheDir(), "stack-covers");
    }
    /** The covers last shown for a playlist, or null unless they're all still in memory. */
    List<Bitmap> known(long playlist) {
        List<Song> songs = shown.get(playlist);
        if (songs == null) return null;
        List<Bitmap> covers = new ArrayList<>();
        for (Song song : songs) {
            Bitmap cover = song == null ? tile : cache.get(song);
            if (cover == null) return null;
            covers.add(cover);
        }
        return covers;
    }
    /**
     * Fills a stack from a playlist's songs, given newest first. Songs with a cover go on top, and the app's own sleeve
     * stands in for the rest. Stops as soon as the stack no longer wants this ticket.
     */
    void fill(RecordStack stack, int ticket, long playlist, List<Song> songs) {
        reads.execute(() -> {
            List<Song> chosen = new ArrayList<>();
            List<Bitmap> covers = new ArrayList<>();
            List<Runnable> later = new ArrayList<>();
            for (Song song : songs) {
                if (covers.size() == RecordStack.SLEEVES) break;
                if (!stack.wants(ticket)) return;
                Bitmap cover = read(song, later);
                if (cover == null) continue;
                chosen.add(song);
                covers.add(cover);
            }
            while (covers.size() < Math.min(RecordStack.SLEEVES, songs.size())) {
                chosen.add(null);
                covers.add(tile());
            }
            app.getMainExecutor().execute(() -> {
                if (!stack.wants(ticket)) return;
                shown.put(playlist, chosen);
                stack.show(covers);
            });
            later.forEach(Runnable::run);
        });
    }
    /** Hands over one song's cover, or the app's own sleeve: at once if it's in memory, otherwise when it's been read. */
    void one(Song song, Consumer<Bitmap> done) {
        Bitmap ready = cache.get(song);
        if (ready != null) { done.accept(ready); return; }
        reads.execute(() -> {
            List<Runnable> later = new ArrayList<>();
            Bitmap cover = read(song, later), sleeve = cover == null ? tile() : cover;
            app.getMainExecutor().execute(() -> done.accept(sleeve));
            later.forEach(Runnable::run);
        });
    }
    /** Whether this is the app's own sleeve rather than a song's cover. */
    boolean stock(Bitmap cover) { return cover == tile; }
    /** Reads a song's cover again next time, because it has a new one. */
    void forget(Uri uri) {
        changes++;
        for (Song song : cache.snapshot().keySet()) if (song.uri().equals(uri)) cache.remove(song);
        bare.removeIf(song -> song.uri().equals(uri));
        file(uri).delete();
    }
    /** Work that can wait until the cover is on screen goes to {@code later}. */
    private Bitmap read(Song song, List<Runnable> later) {
        Bitmap cover = cache.get(song);
        if (cover != null || bare.contains(song)) return cover;
        int before = changes;
        byte[] kept = kept(song);
        if (kept != null && kept.length > 0) cover = BitmapFactory.decodeByteArray(kept, 0, kept.length);
        if (kept == null || kept.length > 0 && cover == null) {
            try {
                Bitmap read = cover = Artwork.thumbnail(app, song.uri(), edge);
                later.add(() -> { if (before == changes) keep(song, read); });
            } catch (IOException | RuntimeException e) {
                // Not kept as a song without a cover, so the next launch tries again.
                Log.w("AkulaArtwork", "Couldn't read a song's cover", e);
            }
        }
        // A cover that changed meanwhile has already been asked for again.
        if (before != changes) return cover;
        if (cover == null) bare.add(song); else cache.put(song, cover);
        return cover;
    }
    /** One file for each song, so a new version replaces the old one. */
    private File file(Uri uri) {
        return new File(folder, UUID.nameUUIDFromBytes(uri.toString().getBytes(StandardCharsets.UTF_8)).toString());
    }
    private String stamp(Song song) { return edge + " " + song.version(); }
    /** The kept copy of this version's cover, empty if the song has none, or null if it hasn't been read before. */
    private byte[] kept(Song song) {
        if (song.version().isEmpty()) return null;
        File file = file(song.uri());
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            if (!in.readUTF().equals(stamp(song))) return null;
            int size = in.readInt();
            if (size < 0 || size > file.length()) throw new IOException("Damaged file");
            byte[] image = new byte[size];
            in.readFully(image);
            return image;
        } catch (FileNotFoundException e) {
            return null;
        } catch (IOException e) {
            Log.w("AkulaArtwork", "Couldn't read a kept cover; opening the song instead", e);
            return null;
        }
    }
    private void keep(Song song, Bitmap cover) {
        if (song.version().isEmpty()) return;
        ByteArrayOutputStream image = new ByteArrayOutputStream();
        if (cover != null) cover.compress(Bitmap.CompressFormat.JPEG, 90, image);
        File temp = null;
        try {
            folder.mkdirs();
            temp = File.createTempFile("new", null, folder);
            try (DataOutputStream out = new DataOutputStream(new FileOutputStream(temp))) {
                out.writeUTF(stamp(song));
                out.writeInt(image.size());
                image.writeTo(out);
            }
            if (temp.renameTo(file(song.uri()))) temp = null;
        } catch (IOException e) {
            Log.w("AkulaArtwork", "Couldn't keep a small cover", e);
        } finally { if (temp != null) temp.delete(); }
    }
    private synchronized Bitmap tile() {
        if (tile == null) {
            Bitmap drawn = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888);
            CoverTile art = new CoverTile();
            art.setBounds(0, 0, edge, edge);
            art.draw(new Canvas(drawn));
            tile = drawn;
        }
        return tile;
    }
    void close() {
        reads.shutdownNow();
        cache.evictAll();
    }
}
