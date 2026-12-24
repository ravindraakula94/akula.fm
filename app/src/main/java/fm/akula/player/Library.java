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
import java.util.function.Consumer;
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
    /** A song as Android lists it. {@code tags} stays null while its file still has to be opened for them. */
    private static final class Found {
        final Uri uri;
        final String name;
        final Source source;
        final Tags index;
        final boolean folderAlbum;
        Tags tags;

        Found(Uri uri, String name, Source source, Tags index, boolean folderAlbum, boolean needTags) {
            this.uri = uri;
            this.name = name;
            this.source = source;
            this.index = index;
            this.folderAlbum = folderAlbum;
            tags = needTags ? tagCache.get(source) : NO_TAGS;
        }
    }
    private static final Tags NO_TAGS = new Tags("", "", "", "", false, 0);
    /** Shared with cover edits, which read the same files. Tests replace it to start without any known tags. */
    static TagCache tagCache = new TagCache();
    private static final Pattern SPACE = Pattern.compile("[\\p{javaWhitespace}\\p{Z}]+");
    private static final Pattern CREDIT_BREAK = Pattern.compile(";|\\s+(?:feat(?:uring)?\\.?|ft\\.?)\\s+", Pattern.CASE_INSENSITIVE);
    static final Comparator<Track> ORDER = Comparator.comparing(Track::title, String.CASE_INSENSITIVE_ORDER)
            .thenComparing(Track::artist, String.CASE_INSENSITIVE_ORDER).thenComparing(t -> t.uri().toString());
    private static final Set<String> AUDIO_EXTENSIONS = new HashSet<>(Arrays.asList(
            "mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "wave", "amr", "mid", "midi"));

    static Scan read(ContentResolver resolver, boolean mediaAllowed, Uri tree, CancellationSignal cancel) {
        return read(resolver, mediaAllowed, tree, cancel, null);
    }

    /** If files must be opened for their tags, {@code listed} first gets every song with what's known without them. */
    static Scan read(ContentResolver resolver, boolean mediaAllowed, Uri tree, CancellationSignal cancel, Consumer<Scan> listed) {
        List<Found> files = new ArrayList<>();
        Map<String,Uri> paths = new HashMap<>(), aliases = new HashMap<>();
        List<String> errors = new ArrayList<>();
        try {
            listMedia(resolver, files, paths, mediaAllowed, cancel);
        } catch (SecurityException | IllegalStateException | IllegalArgumentException e) {
            errors.add("Couldn't read device audio: " + e.getMessage());
        }
        if (tree != null) {
            try {
                listFolder(resolver, tree, files, paths, aliases, cancel);
            } catch (SecurityException | IllegalArgumentException | IllegalStateException e) {
                errors.add("Couldn't read the selected folder. Choose it again. " + e.getMessage());
            }
        }
        String warning = android.text.TextUtils.join("\n", errors);
        Set<Source> sources = new HashSet<>();
        boolean unopened = false;
        for (Found file : files) {
            sources.add(file.source);
            unopened |= file.tags == null;
        }
        if (unopened && listed != null) listed.accept(scan(files, aliases, warning));
        openTags(resolver, files, cancel);
        if (errors.isEmpty()) tagCache.retain(sources);
        return scan(files, aliases, warning);
    }

    private static void openTags(ContentResolver r, List<Found> files, CancellationSignal cancel) {
        for (Found file : files) if (file.tags == null) file.tags = embedded(r, file.uri, file.source, cancel);
    }

    private static Scan scan(List<Found> files, Map<String,Uri> aliases, String warning) {
        List<Track> tracks = new ArrayList<>(files.size());
        Map<String,Track> byUri = new HashMap<>();
        Map<String,Info> credits = new HashMap<>();
        for (Found file : files) {
            Tags tags = merge(file.index, file.tags == null ? NO_TAGS : file.tags, file.folderAlbum);
            Track track = new Track(file.uri, text(tags.title, text(file.name, "Untitled")), credit(tags.artist),
                    albumName(tags.album), Math.max(0, tags.duration));
            tracks.add(track);
            byUri.put(file.uri.toString(), track);
            credits.put(file.uri.toString(), local(file.source, tags.artist, tags.albumArtist, tags.compilation));
        }
        aliases.forEach((document, uri) -> byUri.put(document, byUri.get(uri.toString())));
        tracks.sort(ORDER);
        return new Scan(tracks, byUri, warning, credits);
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
        List<Found> files = new ArrayList<>();
        listMedia(mediaRows(r, item, Media.IS_PENDING + "=0", null, cancel), files, new HashMap<>(), cancel);
        openTags(r, files, cancel);
        return scan(files, Collections.emptyMap(), "");
    }

    private static void listMedia(ContentResolver r, List<Found> out, Map<String,Uri> paths, boolean all, CancellationSignal cancel) {
        String selection = Media.IS_PENDING + "=0" + (all ? "" : " AND " + Media.RELATIVE_PATH + "=?");
        String[] args = all ? null : new String[]{AudioDownload.DIRECTORY};
        listMedia(mediaRows(r, Media.EXTERNAL_CONTENT_URI, selection, args, cancel), out, paths, cancel);
    }

    private static void listMedia(Cursor rows, List<Found> out, Map<String,Uri> paths, CancellationSignal cancel) {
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
                out.add(new Found(uri, name, source, index, folderAlbum, needTags));
                if (path != null) paths.put(path, uri);
            }
        }
    }

    private static void listFolder(ContentResolver r, Uri tree, List<Found> out, Map<String,Uri> paths,
                                   Map<String,Uri> aliases, CancellationSignal cancel) {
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
                        Uri indexed = path == null ? null : paths.get(path);
                        if (indexed != null) aliases.put(document.toString(), indexed);
                        else {
                            long millis = number(c, modified);
                            Source source = new Source(path == null ? document.toString() : "file:" + path,
                                    number(c, size), millis > 0 ? millis / 1000 : -1, Long.toString(millis));
                            out.add(new Found(document, name, source, NO_TAGS, false, true));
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
        if (value == null) return "";
        String s = Normalizer.normalize(value.replace('\0', ' '), Normalizer.Form.NFC);
        return spaced(s) ? s : SPACE.matcher(s).replaceAll(" ").trim();
    }
    /** Whether single spaces already separate the words, as in nearly every name. Large libraries can't afford a regex for each. */
    private static boolean spaced(String s) {
        char previous = ' ';
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' ? previous == ' ' : c < ' ' || Character.isWhitespace(c) || Character.isSpaceChar(c)) return false;
            previous = c;
        }
        return previous != ' ' || s.isEmpty();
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
    /** A song's own address, then any others that lead to it, such as ones from the extra folder. */
    static ArrayList<String> addresses(Map<String,Track> byUri, Uri song) {
        ArrayList<String> uris = new ArrayList<>(List.of(song.toString()));
        for (Map.Entry<String,Track> entry : byUri.entrySet())
            if (entry.getValue().uri().equals(song) && !uris.contains(entry.getKey())) uris.add(entry.getKey());
        return uris;
    }
    static Info local(Source source, String artist, String albumArtist, boolean compilation) {
        String value = artist == null ? "" : clean(artist.replace('\0', ';').replace('\u001f', ';'));
        return new Info(source, Arrays.asList(CREDIT_BREAK.split(value)), albumArtist, compilation, "", "");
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

    /** Opens a file for its tags and keeps them until the file changes. */
    static Tags embedded(ContentResolver resolver, Uri uri, Source source, CancellationSignal cancel) {
        try (AssetFileDescriptor fd = resolver.openAssetFileDescriptor(uri, "r", cancel);
             MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            if (fd == null) return NO_TAGS;
            if (fd.getDeclaredLength() < 0) metadata.setDataSource(fd.getFileDescriptor());
            else metadata.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getDeclaredLength());
            long millis = 0;
            try { millis = Long.parseLong(tag(metadata, MediaMetadataRetriever.METADATA_KEY_DURATION)); } catch (NumberFormatException ignored) {}
            Tags result = new Tags(tag(metadata, MediaMetadataRetriever.METADATA_KEY_TITLE),
                    tag(metadata, MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    tag(metadata, MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    tag(metadata, MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                    flag(tag(metadata, MediaMetadataRetriever.METADATA_KEY_COMPILATION)), millis);
            cancel.throwIfCanceled();
            // Without a size and time, there's no telling when the file changes.
            if (source.bytes >= 0 && source.modifiedSeconds > 0) tagCache.put(source, result);
            return result;
        } catch (IOException | RuntimeException unreadable) {
            cancel.throwIfCanceled();
            return NO_TAGS;
        }
    }
    private static String tag(MediaMetadataRetriever metadata, int key) {
        String value = metadata.extractMetadata(key);
        return value == null ? "" : value;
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
