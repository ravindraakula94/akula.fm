package fm.akula.player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore.Audio.Media;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class AudioDownload {
    static final String DIRECTORY = Environment.DIRECTORY_MUSIC + "/akula.fm/";

    interface Engine {
        void run(Context app, File work, List<String> request) throws IOException, InterruptedException;
    }
    interface CoverSource { Artwork.Cover fetch() throws IOException; }
    /** A published track and the cover found for it, which is inside the file when {@code embedded}. */
    record Saved(String name, Uri uri, Artwork.Cover cover, boolean embedded) {}

    static URI link(String input) {
        URI uri;
        try { uri = new URI(input.trim()); }
        catch (URISyntaxException e) { throw new IllegalArgumentException("Enter a valid HTTPS media link."); }
        String host = uri.getHost();
        if (host == null || uri.getUserInfo() != null || !"https".equalsIgnoreCase(uri.getScheme()))
            throw new IllegalArgumentException("Enter an HTTPS media link without embedded credentials.");
        YouTube.Video video = YouTube.fromLink(uri.toASCIIString());
        if (video != null) return URI.create(video.url());
        String domain = host.toLowerCase(Locale.ROOT).replaceFirst("\\.$", "");
        for (String service : new String[]{"youtube.com", "youtu.be", "youtube-nocookie.com"}) {
            if (domain.equals(service) || domain.endsWith("." + service))
                throw new IllegalArgumentException("Paste a link to one YouTube video, not a channel or playlist.");
        }
        return uri;
    }

    static Saved save(Context context, URI link, Engine engine, CoverSource source) throws IOException, InterruptedException {
        Context app = context.getApplicationContext();
        File work = Files.createTempDirectory(app.getCacheDir().toPath(), "audio-import-").toFile();
        try {
            List<String> request = new ArrayList<>(audioOptions());
            request.addAll(Arrays.asList("--no-playlist", "--no-progress", "--use-extractors", "youtube,generic", "--check-formats",
                    "--socket-timeout", "20", "--retries", "3", "--fragment-retries", "3",
                    "--extract-audio", "--audio-format", "best", "-o",
                    new File(work, "%(title).120B.%(ext)s").getAbsolutePath(), "--", link.toASCIIString()));
            engine.run(app, work, request);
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
            Artwork.Cover cover = null;
            boolean embedded = false;
            try { if (source != null) cover = source.fetch(); }
            catch (IOException | RuntimeException e) { Log.w("AkulaDownload", "Cover unavailable", e); }
            if (cover != null) {
                try { embedded = CoverTags.embed(files[0], cover.jpeg(), cover.width(), cover.height()); }
                catch (IOException | RuntimeException e) { Log.w("AkulaDownload", "Could not embed the cover", e); }
            }
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
            return publish(app.getContentResolver(), files[0], mime, cover, embedded);
        } finally {
            try { clean(work.toPath()); }
            catch (IOException e) { Log.w("AkulaDownload", "Could not clean temporary download files", e); }
        }
    }

    static List<String> audioOptions() {
        return Arrays.asList("-f", "bestaudio/best", "-S", "abr,asr", "--audio-quality", "0");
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

    private static Saved publish(ContentResolver resolver, File file, String mime, Artwork.Cover cover, boolean embedded)
            throws IOException, InterruptedException {
        ContentValues values = new ContentValues();
        values.put(Media.DISPLAY_NAME, file.getName());
        values.put(Media.MIME_TYPE, mime);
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
            return new Saved(displayName, track, cover, embedded);
        } finally {
            if (!published && resolver.delete(row, null, null) != 1)
                Log.w("AkulaDownload", "Could not remove the pending media entry");
        }
    }
}
