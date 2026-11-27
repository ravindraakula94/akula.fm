package fm.akula.player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.database.Cursor;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio.Media;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class Library {
    record Scan(List<Track> tracks, Map<String,Track> byUri, String warning) {}
    private static final Set<String> AUDIO_EXTENSIONS = new HashSet<>(java.util.Arrays.asList(
            "mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wave", "amr", "mid", "midi"));

    static Scan read(ContentResolver resolver, boolean mediaAllowed, Uri tree, CancellationSignal cancel) {
        List<Track> tracks = new ArrayList<>();
        Map<String,Track> paths = new HashMap<>(), byUri = new HashMap<>();
        List<String> errors = new ArrayList<>();
        try {
            readMedia(resolver, tracks, paths, mediaAllowed, cancel);
        } catch (SecurityException | IllegalStateException e) {
            errors.add("Couldn't read device audio: " + e.getMessage());
        }
        if (tree != null) {
            try {
                readFolder(resolver, tree, tracks, paths, byUri, cancel);
            } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
                errors.add("Couldn't read the selected folder. Choose it again. " + e.getMessage());
            }
        }
        tracks.sort(Comparator.comparing(Track::title, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Track::artist, String.CASE_INSENSITIVE_ORDER).thenComparing(t -> t.uri().toString()));
        for (Track track : tracks) byUri.put(track.uri().toString(), track);
        return new Scan(tracks, byUri, android.text.TextUtils.join("\n", errors));
    }

    private static void readMedia(ContentResolver r, List<Track> out, Map<String,Track> paths,
                                  boolean all, CancellationSignal cancel) {
        String[] cols = {Media._ID, Media.VOLUME_NAME, Media.DISPLAY_NAME, Media.TITLE, Media.ARTIST,
                Media.ALBUM, Media.DURATION, Media.RELATIVE_PATH};
        String selection = Media.IS_PENDING + "=0" + (all ? "" : " AND " + Media.RELATIVE_PATH + "=?");
        try (Cursor c = r.query(Media.EXTERNAL_CONTENT_URI, cols, selection, all ? null : new String[]{AudioDownload.DIRECTORY},
                null, cancel)) {
            if (c == null) throw new IllegalStateException("MediaStore is unavailable.");
            while (c.moveToNext()) {
                cancel.throwIfCanceled();
                String volume = c.getString(1);
                Uri uri = ContentUris.withAppendedId(Media.getContentUri(volume), c.getLong(0));
                String name = Track.text(c.getString(2), "Untitled");
                Track track = new Track(uri, Track.text(c.getString(3), name), Track.text(c.getString(4), "Unknown artist"),
                        Track.text(c.getString(5), "Unknown album"), c.getLong(6));
                out.add(track);
                String folder = c.getString(7);
                if (folder != null) {
                    String prefix = MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume) ? "primary" : volume;
                    paths.put(prefix.toLowerCase(Locale.ROOT) + ":" + ("/".equals(folder) ? "" : folder) + name, track);
                }
            }
        }
    }

    private static void readFolder(ContentResolver r, Uri tree, List<Track> out, Map<String,Track> paths,
                                   Map<String,Track> byUri, CancellationSignal cancel) {
        String[] cols = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE};
        ArrayDeque<String> pending = new ArrayDeque<>();
        Set<String> seen = new HashSet<>();
        pending.add(DocumentsContract.getTreeDocumentId(tree));
        while (!pending.isEmpty()) {
            cancel.throwIfCanceled();
            String dir = pending.removeFirst();
            if (!seen.add(dir)) continue;
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dir);
            try (Cursor c = r.query(children, cols, null, null, null, cancel)) {
                if (c == null) throw new IllegalStateException("Folder provider is unavailable.");
                while (c.moveToNext()) {
                    cancel.throwIfCanceled();
                    String id = c.getString(0), name = Track.text(c.getString(1), "Untitled"), mime = c.getString(2);
                    if (Document.MIME_TYPE_DIR.equals(mime)) {
                        pending.addLast(id);
                    } else if (isAudio(name, mime) && seen.add(id)) {
                        int colon = id.indexOf(':');
                        Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                        Track indexed = "com.android.externalstorage.documents".equals(tree.getAuthority()) && colon > 0
                                ? paths.get(id.substring(0, colon).toLowerCase(Locale.ROOT) + id.substring(colon)) : null;
                        if (indexed == null) out.add(new Track(document, name, "Unknown artist", "Folder audio", 0));
                        else byUri.put(document.toString(), indexed);
                    }
                }
            }
        }
    }

    private static boolean isAudio(String name, String mime) {
        int dot = name.lastIndexOf('.');
        return (mime != null && mime.startsWith("audio/")) ||
                (dot >= 0 && AUDIO_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT)));
    }
}
