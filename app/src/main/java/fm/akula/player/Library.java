package fm.akula.player;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.provider.MediaStore.Audio.Media;
import android.util.LruCache;
import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class Library {
    record Source(String key, long bytes, long modifiedSeconds, String revision) {}
    record Info(Source source, List<String> artists, String albumArtist, boolean compilation,
                String recordingId, String releaseGroupId) {
        Info {
            Map<String,String> distinct = new LinkedHashMap<>();
            for (String value : artists) {
                String name = credit(value);
                if (!name.isEmpty()) distinct.putIfAbsent(key(name), name);
            }
            artists = Collections.unmodifiableList(new ArrayList<>(distinct.values()));
            albumArtist = credit(albumArtist);
        }
        String albumCredit() {
            if (!albumArtist.isEmpty()) return albumArtist;
            if (compilation) return "Various Artists";
            return artists.isEmpty() ? "" : artists.get(0);
        }
    }
    record Scan(List<Track> tracks, Map<String,Track> byUri, String warning, Map<String,Info> credits) {
        Scan(List<Track> tracks, Map<String,Track> byUri, String warning) {
            this(tracks, byUri, warning, Collections.emptyMap());
        }
        Info info(Track track) {
            Info known = credits.get(track.uri().toString());
            return known != null ? known : local(defaultSource(track), track.artist(), "", false);
        }
    }
    record Tags(String title, String artist, String album, String albumArtist, boolean compilation, long duration) {}
    private record TagKey(Uri uri, Source source) {}
    private static final Tags NO_TAGS = new Tags("", "", "", "", false, 0);
    private static final LruCache<TagKey,Tags> EMBEDDED = new LruCache<>(1024);
    private static final Pattern SPACE = Pattern.compile("[\\p{javaWhitespace}\\p{Z}]+");
    private static final Pattern CREDIT_BREAK = Pattern.compile(";|\\s+(?:feat(?:uring)?\\.?|ft\\.?)\\s+", Pattern.CASE_INSENSITIVE);
    static final Comparator<Track> ORDER = Comparator.comparing(Track::title, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Track::artist, String.CASE_INSENSITIVE_ORDER).thenComparing(t -> t.uri().toString());
    private static final Set<String> AUDIO_EXTENSIONS = new HashSet<>(Arrays.asList(
            "mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wave", "amr", "mid", "midi"));

    static Scan read(ContentResolver resolver, boolean mediaAllowed, Uri tree, CancellationSignal cancel) {
        List<Track> tracks = new ArrayList<>();
        Map<String,Track> paths = new HashMap<>(), byUri = new HashMap<>();
        Map<String,Info> credits = new HashMap<>();
        List<String> errors = new ArrayList<>();
        try {
            readMedia(resolver, tracks, paths, credits, mediaAllowed, cancel);
        } catch (SecurityException | IllegalStateException | IllegalArgumentException e) {
            errors.add("Couldn't read device audio: " + e.getMessage());
        }
        if (tree != null) {
            try {
                readFolder(resolver, tree, tracks, paths, byUri, credits, cancel);
            } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
                errors.add("Couldn't read the selected folder. Choose it again. " + e.getMessage());
            }
        }
        tracks.sort(ORDER);
        for (Track track : tracks) byUri.put(track.uri().toString(), track);
        return new Scan(tracks, byUri, android.text.TextUtils.join("\n", errors), credits);
    }

    private static Cursor mediaRows(ContentResolver r, Uri from, String selection, String[] args, CancellationSignal cancel) {
        List<String> cols = new ArrayList<>(Arrays.asList(Media._ID, Media.VOLUME_NAME, Media.DISPLAY_NAME,
                Media.TITLE, Media.ARTIST, Media.ALBUM, Media.DURATION, Media.RELATIVE_PATH, Media.SIZE,
                Media.DATE_MODIFIED, Media.DATE_ADDED));
        String[] base = cols.toArray(new String[0]);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Collections.addAll(cols, Media.ALBUM_ARTIST, Media.COMPILATION, Media.GENERATION_ADDED, Media.GENERATION_MODIFIED);
            try { return r.query(from, cols.toArray(new String[0]), selection, args, null, cancel); }
            catch (IllegalArgumentException ignored) { /* Some providers expose only the Android 10 projection. */ }
        }
        return r.query(from, base, selection, args, null, cancel);
    }

    /** One MediaStore audio item exactly as {@link #read} sees it; the scan is empty if the item is gone or pending. */
    static Scan media(ContentResolver r, Uri item, CancellationSignal cancel) {
        List<Track> tracks = new ArrayList<>();
        Map<String,Info> credits = new HashMap<>();
        readMedia(r, mediaRows(r, item, Media.IS_PENDING + "=0", null, cancel), tracks, new HashMap<>(), credits, cancel);
        Map<String,Track> byUri = new HashMap<>();
        for (Track track : tracks) byUri.put(track.uri().toString(), track);
        return new Scan(tracks, byUri, "", credits);
    }

    private static void readMedia(ContentResolver r, List<Track> out, Map<String,Track> paths,
                                  Map<String,Info> credits, boolean all, CancellationSignal cancel) {
        String selection = Media.IS_PENDING + "=0" + (all ? "" : " AND " + Media.RELATIVE_PATH + "=?");
        String[] args = all ? null : new String[]{AudioDownload.DIRECTORY};
        readMedia(r, mediaRows(r, Media.EXTERNAL_CONTENT_URI, selection, args, cancel), out, paths, credits, cancel);
    }

    private static void readMedia(ContentResolver r, Cursor rows, List<Track> out, Map<String,Track> paths,
                                  Map<String,Info> credits, CancellationSignal cancel) {
        try (Cursor c = rows) {
            if (c == null) throw new IllegalStateException("MediaStore is unavailable.");
            int albumArtist = -1, compilation = -1, added = -1, changed = -1;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                albumArtist = c.getColumnIndex(Media.ALBUM_ARTIST); compilation = c.getColumnIndex(Media.COMPILATION);
                added = c.getColumnIndex(Media.GENERATION_ADDED); changed = c.getColumnIndex(Media.GENERATION_MODIFIED);
            }
            while (c.moveToNext()) {
                cancel.throwIfCanceled();
                String volume = c.getString(1);
                Uri uri = ContentUris.withAppendedId(Media.getContentUri(volume), c.getLong(0));
                String name = c.getString(2), folder = c.getString(7);
                String prefix = MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(volume) ? "primary" : volume;
                String path = name == null || folder == null ? null : prefix.toLowerCase(Locale.ROOT) + ":"
                        + ("/".equals(folder) || folder.isEmpty() ? "" : folder.endsWith("/") ? folder : folder + "/") + name;
                Source source = new Source(path == null ? uri.toString() : "file:" + path, number(c, 8), number(c, 9),
                        number(c, 10) + ":" + number(c, added) + ":" + number(c, changed));
                Tags index = new Tags(c.getString(3), c.getString(4), c.getString(5), string(c, albumArtist),
                        flag(string(c, compilation)), c.getLong(6));
                boolean folderAlbum = folderAlbum(folder, index.album);
                boolean needTags = folderAlbum || albumArtist < 0 || credit(index.artist).isEmpty() || albumName(index.album).isEmpty();
                Tags tags = needTags ? embedded(r, uri, source, cancel) : NO_TAGS;
                Track track = add(out, credits, uri, name, merge(index, tags, folderAlbum), source);
                if (path != null) paths.put(path, track);
            }
        }
    }

    private static void readFolder(ContentResolver r, Uri tree, List<Track> out, Map<String,Track> paths,
                                   Map<String,Track> byUri, Map<String,Info> credits, CancellationSignal cancel) {
        String[] cols = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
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
                int size = c.getColumnIndex(Document.COLUMN_SIZE), modified = c.getColumnIndex(Document.COLUMN_LAST_MODIFIED);
                while (c.moveToNext()) {
                    cancel.throwIfCanceled();
                    String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                    if (id == null || id.isEmpty()) continue;
                    if (Document.MIME_TYPE_DIR.equals(mime)) {
                        pending.addLast(id);
                    } else if (isAudio(name, mime) && seen.add(id)) {
                        int colon = id.indexOf(':');
                        Uri document = DocumentsContract.buildDocumentUriUsingTree(tree, id);
                        String path = "com.android.externalstorage.documents".equals(tree.getAuthority()) && colon > 0
                                ? id.substring(0, colon).toLowerCase(Locale.ROOT) + id.substring(colon) : null;
                        Track indexed = path == null ? null : paths.get(path);
                        if (indexed != null) byUri.put(document.toString(), indexed);
                        else {
                            long millis = number(c, modified);
                            Source source = new Source(path == null ? document.toString() : "file:" + path,
                                    number(c, size), millis > 0 ? millis / 1000 : -1, Long.toString(millis));
                            add(out, credits, document, name, embedded(r, document, source, cancel), source);
                        }
                    }
                }
            }
        }
    }

    private static long number(Cursor c, int i) { return i < 0 || c.isNull(i) ? -1 : c.getLong(i); }
    private static String string(Cursor c, int i) { return i < 0 ? "" : c.getString(i); }
    private static boolean flag(String value) { return "1".equals(value) || "true".equalsIgnoreCase(value) || "yes".equalsIgnoreCase(value); }

    static String clean(String value) {
        return value == null ? "" : SPACE.matcher(Normalizer.normalize(value.replace('\0', ' '), Normalizer.Form.NFC))
                .replaceAll(" ").trim();
    }
    static String key(String value) { return clean(value).toLowerCase(Locale.ROOT); }
    static String text(String value, String fallback) {
        String s = clean(value);
        return s.isEmpty() || "<unknown>".equalsIgnoreCase(s) ? fallback : s;
    }
    static String credit(String value) {
        String s = text(value == null ? "" : value.replace("\0", "; ").replace("\u001f", "; "), "");
        return s.equalsIgnoreCase("unknown") || s.equalsIgnoreCase("unknown artist") ? "" : s;
    }
    static String albumName(String value) {
        String s = text(value, "");
        return s.equalsIgnoreCase("unknown") || s.equalsIgnoreCase("unknown album") || s.equalsIgnoreCase("folder audio")
                ? "" : s;
    }
    static Source defaultSource(Track t) { return new Source(t.uri().toString(), -1, -1, ""); }
    static Info local(Source source, String artist, String albumArtist, boolean compilation) {
        String value = artist == null ? "" : clean(artist.replace('\0', ';').replace('\u001f', ';'));
        return new Info(source, Arrays.asList(CREDIT_BREAK.split(value)), albumArtist, compilation, "", "");
    }
    private static Track add(List<Track> out, Map<String,Info> credits, Uri uri, String name, Tags tags, Source source) {
        Track track = new Track(uri, text(tags.title, text(name, "Untitled")), credit(tags.artist), albumName(tags.album),
                Math.max(0, tags.duration));
        out.add(track);
        credits.put(uri.toString(), local(source, tags.artist, tags.albumArtist, tags.compilation));
        return track;
    }
    static boolean folderAlbum(String path, String album) {
        if (path == null || albumName(album).isEmpty()) return false;
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') end--;
        int start = path.lastIndexOf('/', end - 1) + 1;
        return key(album).equals(key(path.substring(start, end)));
    }
    static Tags merge(Tags index, Tags embedded, boolean folderAlbum) {
        // MediaStore may synthesize the parent directory as an album. Keep a folder-named album only if actually tagged.
        return new Tags(text(embedded.title, index.title), credit(embedded.artist).isEmpty() ? index.artist : embedded.artist,
                albumName(embedded.album).isEmpty() ? (folderAlbum ? "" : index.album) : embedded.album,
                credit(embedded.albumArtist).isEmpty() ? index.albumArtist : embedded.albumArtist,
                embedded.compilation || index.compilation, index.duration > 0 ? index.duration : embedded.duration);
    }

    static Tags embedded(ContentResolver resolver, Uri uri, Source source, CancellationSignal cancel) {
        boolean cacheable = source.bytes >= 0 && source.modifiedSeconds > 0;
        TagKey key = new TagKey(uri, source);
        Tags cached = cacheable ? EMBEDDED.get(key) : null;
        if (cached != null) return cached;
        try (AssetFileDescriptor fd = resolver.openAssetFileDescriptor(uri, "r", cancel);
             MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            if (fd == null) return NO_TAGS;
            if (fd.getDeclaredLength() < 0) metadata.setDataSource(fd.getFileDescriptor());
            else metadata.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getDeclaredLength());
            String duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long millis = 0;
            try { if (duration != null) millis = Long.parseLong(duration); } catch (NumberFormatException ignored) {}
            Tags result = new Tags(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                    flag(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPILATION)), millis);
            cancel.throwIfCanceled();
            if (cacheable) EMBEDDED.put(key, result);
            return result;
        } catch (IOException | RuntimeException unreadable) {
            cancel.throwIfCanceled();
            return NO_TAGS;
        }
    }

    record Group(String key, String name, String credit, List<Track> tracks) {}
    static List<Group> groups(Scan scan, boolean artists) {
        Map<String,Group> groups = new HashMap<>();
        Map<String,Set<String>> releases = new HashMap<>();
        if (!artists) for (Track t : scan.tracks) {
            Info info = scan.info(t);
            if (!info.recordingId.isEmpty() && !info.releaseGroupId.isEmpty() && !albumName(t.album()).isEmpty())
                releases.computeIfAbsent(albumKey(t, info), k -> new HashSet<>()).add(key(info.releaseGroupId));
        }
        for (Track t : scan.tracks) {
            Info info = scan.info(t);
            if (info.recordingId.isEmpty()) continue;
            if (artists) {
                for (String name : info.artists) {
                    String id = "artist:" + key(name);
                    groups.computeIfAbsent(id, k -> new Group(k, name, "", new ArrayList<>())).tracks.add(t);
                }
            } else {
                String name = albumName(t.album());
                if (name.isEmpty()) continue;
                String id = albumKey(t, info), release = key(info.releaseGroupId);
                Set<String> known = releases.get(id);
                if (release.isEmpty() && known != null && known.size() == 1) release = known.iterator().next();
                if (!release.isEmpty()) id = "release:" + release;
                groups.computeIfAbsent(id, k -> new Group(k, name, info.albumCredit(), new ArrayList<>())).tracks.add(t);
            }
        }
        List<Group> sorted = new ArrayList<>(groups.values());
        sorted.sort(Comparator.comparing(Group::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Group::credit, String.CASE_INSENSITIVE_ORDER).thenComparing(Group::key));
        return sorted;
    }
    private static String albumKey(Track t, Info info) { return "album:" + key(t.album()) + "\n" + key(info.albumCredit()); }

    private static boolean isAudio(String name, String mime) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return (mime != null && mime.startsWith("audio/")) ||
                (dot >= 0 && AUDIO_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT)));
    }
}
