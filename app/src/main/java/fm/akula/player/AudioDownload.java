package fm.akula.player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore.Audio.Media;
import android.util.Log;
import fm.akula.player.DiscoverDiagnostics.Event;
import fm.akula.player.DiscoverDiagnostics.Trace;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

final class AudioDownload {
    static final String DIRECTORY = Environment.DIRECTORY_MUSIC + "/akula.fm/";

    interface Engine {
        void run(Context app, File work, List<String> options, IntConsumer progress, Trace trace)
                throws IOException, InterruptedException;
    }
    interface CoverSource { Artwork.Cover fetch() throws IOException; }
    /** A published track and the cover found for it, which is inside the file when {@code embedded}. */
    record Saved(String name, Uri uri, Artwork.Cover cover, boolean embedded) {}

    /** Owns the private playback file until closed, even after publication. */
    static final class Prepared implements AutoCloseable {
        private final File file;
        private final String mime;
        private final Artwork.Cover cover;
        private final boolean embedded;
        private final PreviewStream stream;

        private Prepared(File file, String mime, Artwork.Cover cover, boolean embedded, PreviewStream stream) {
            this.file = file;
            this.mime = mime;
            this.cover = cover;
            this.embedded = embedded;
            this.stream = stream;
        }

        File file() { return file; }

        @Override public void close() {
            if (stream != null) stream.close();
            discard(file.getParentFile());
        }
    }

    static Saved save(Context context, URI link, Engine engine, CoverSource source) throws IOException, InterruptedException {
        Trace trace = DiscoverDiagnostics.start(Event.DOWNLOAD_TAP);
        try (Prepared prepared = prepare(context, link, engine, source, ignored -> {}, null, false, trace)) {
            return publish(context, prepared);
        }
    }

    static Prepared prepare(Context context, URI link, Engine engine, CoverSource source, IntConsumer progress,
                            PreviewStream stream, boolean preview, Trace trace) throws IOException, InterruptedException {
        Context app = context.getApplicationContext();
        File work = Files.createTempDirectory(app.getCacheDir().toPath(), "audio-import-").toFile();
        boolean ready = false;
        try {
            List<String> request = new ArrayList<>(audioOptions());
            // Previews need player data, not a separate request for missing watch-page details.
            if (preview) request.addAll(List.of("--extractor-args", "youtube:player_skip=initial_data"));
            else request.add("--check-formats");
            request.addAll(Arrays.asList("--no-playlist", "--use-extractors", "youtube,generic",
                    "--socket-timeout", "20", "--retries", "3", "--fragment-retries", "3",
                    "--extract-audio", "--audio-format", "best", "-o",
                    new File(work, "%(title).120B.%(ext)s").getAbsolutePath(), "--", link.toASCIIString()));
            engine.run(app, work, request, value -> {
                if (stream != null) stream.progress(work);
                progress.accept(value);
            }, trace);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
            // Keep only the output, not the unpacked runtime, archives or logs, during playback.
            File[] directories = work.listFiles(File::isDirectory);
            if (directories == null) throw new IOException("Could not read the download directory.");
            for (File directory : directories) clean(directory.toPath());
            File[] files = work.listFiles(File::isFile);
            if (files == null || files.length != 1 || files[0].length() == 0)
                throw new IOException("The link did not produce a single audio file.");
            String name = files[0].getName();
            String ext = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            String mime = switch (ext) {
                case "m4a", "m4b", "alac" -> "audio/mp4";
                case "aac" -> "audio/aac";
                case "mp3" -> "audio/mpeg";
                case "flac" -> "audio/flac";
                case "opus", "ogg", "vorbis" -> "audio/ogg";
                case "wav" -> "audio/wav";
                default -> throw new IOException("The extractor did not return a supported audio file.");
            };
            trace.mark(Event.FILE_READY);
            if (stream != null) stream.finish(files[0]);
            Artwork.Cover cover = null;
            boolean embedded = false;
            try { if (source != null) cover = source.fetch(); }
            catch (IOException | RuntimeException e) { Log.w("AkulaDownload", "Cover unavailable", e); }
            if (cover != null) {
                trace.mark(Event.COVER_FETCHED);
                try { embedded = CoverTags.embed(files[0], cover.jpeg(), cover.width(), cover.height()); }
                catch (IOException | RuntimeException e) { Log.w("AkulaDownload", "Could not embed the cover", e); }
                if (embedded) trace.mark(Event.COVER_EMBEDDED);
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
            Prepared prepared = new Prepared(files[0], mime, cover, embedded, stream);
            trace.mark(Event.PREPARED);
            ready = true;
            return prepared;
        } finally {
            if (!ready) {
                if (stream != null) stream.close();
                discard(work);
            }
        }
    }

    static List<String> audioOptions() {
        return Arrays.asList("-f", "bestaudio/best", "-S", "abr,asr", "--audio-quality", "0");
    }

    static void discard(File work) {
        try { if (work.exists()) clean(work.toPath()); }
        catch (IOException | RuntimeException e) { Log.w("AkulaDownload", "Could not clean temporary download files", e); }
    }

    static void clean(Path work) throws IOException {
        Files.walkFileTree(work, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static Saved publish(Context context, Prepared prepared) throws IOException, InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
        ContentResolver resolver = context.getApplicationContext().getContentResolver();
        File file = prepared.file();
        ContentValues values = new ContentValues();
        values.put(Media.DISPLAY_NAME, file.getName());
        values.put(Media.MIME_TYPE, prepared.mime);
        values.put(Media.RELATIVE_PATH, DIRECTORY);
        values.put(Media.IS_PENDING, 1);
        Uri collection = Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Uri row = resolver.insert(collection, values);
        if (row == null) throw new IOException("Android could not create the music file.");
        boolean published = false;
        try {
            Uri track = ContentUris.withAppendedId(collection, ContentUris.parseId(row));
            try (OutputStream out = resolver.openOutputStream(row)) {
                if (out == null) throw new IOException("Android could not open the music file for writing.");
                Files.copy(file.toPath(), out);
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
            String displayName;
            try (android.database.Cursor c = resolver.query(row, new String[]{Media.DISPLAY_NAME}, null, null, null)) {
                if (c == null || !c.moveToFirst()) throw new IOException("Android could not identify the saved music file.");
                displayName = c.getString(0);
            }
            values.clear();
            values.put(Media.IS_PENDING, 0);
            if (resolver.update(row, values, null, null) != 1) throw new IOException("Android could not publish the music file.");
            published = true;
            return new Saved(displayName, track, prepared.cover, prepared.embedded);
        } finally {
            if (!published && resolver.delete(row, null, null) != 1)
                Log.w("AkulaDownload", "Could not remove the pending media entry");
        }
    }
}
