package fm.akula.player;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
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

/** Folders and name patterns kept out of the Library view; the audio files on device are never touched. */
final class Exclusions {
    static final String PREFS = "exclusions_v1";
    private static final String FOLDERS = "excludedFolders", PATTERNS = "excludedPatterns";

    record Folder(String path, String label, int songs, boolean excluded) {}

    /** Folded folder entries and compiled patterns. */
    record Rules(List<String> folders, List<Pattern> patterns) {
        boolean isEmpty() { return folders.isEmpty() && patterns.isEmpty(); }
        boolean excludes(Track track, Library.Info info) { return excludes(path(track, info), track.title()); }
        boolean excludes(String path, String title) {
            String file = nfc(path), name = nfc(title);
            if (!file.isEmpty() && !folders.isEmpty()) {
                String folded = file.toLowerCase(Locale.ROOT);
                for (String folder : folders) if (folded.startsWith(folder)) return true;
            }
            for (Pattern pattern : patterns) if (matches(pattern, file, name)) return true;
            return false;
        }
    }

    private final SharedPreferences prefs;
    private volatile int excluded;

    Exclusions(Context context) { this(context, PREFS); }

    Exclusions(Context context, String name) {
        prefs = context.getApplicationContext().getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    /** A volume-qualified path like primary:Music/WhatsApp Audio/x.opus, or "" when the source isn't a known file. */
    static String path(Track track, Library.Info info) {
        String key = info == null || info.source() == null ? "" : info.source().key();
        return key.startsWith("file:") ? key.substring(5) : "";
    }

    /** The folder holding a path, ending in "/", or just "volume:" at the root; "" without a path. */
    static String folder(String path) {
        int end = Math.max(path.lastIndexOf('/'), path.indexOf(':'));
        return end < 0 ? "" : path.substring(0, end + 1);
    }

    /** Entries end in "/" so Music/Rec/ never covers Music/Records/. A bare "volume:" covers the whole volume. */
    static String folderEntry(String folder) {
        String value = folder == null ? "" : folder;
        boolean root = value.indexOf('/') < 0 && value.indexOf(':') == value.length() - 1;
        return value.isEmpty() || root || value.endsWith("/") ? value : value + "/";
    }

    /** Whether an entry covers a folder, itself included, by the same prefix rule as matching. */
    static boolean covers(String entry, String folder) {
        String outer = fold(folderEntry(entry));
        return !outer.isEmpty() && fold(folderEntry(folder)).startsWith(outer);
    }

    /** The folders as entries, without duplicates or any folder that another one covers, in their first order. */
    static List<String> topmost(Collection<String> folders) {
        Map<String,String> entries = new LinkedHashMap<>();
        for (String folder : folders) {
            String entry = folderEntry(folder);
            if (!entry.isEmpty()) entries.putIfAbsent(fold(entry), entry);
        }
        List<String> out = new ArrayList<>(entries.size());
        entries.forEach((key, entry) -> {
            boolean inner = false;
            for (String outer : entries.keySet()) inner |= !outer.equals(key) && key.startsWith(outer);
            if (!inner) out.add(entry);
        });
        return out;
    }

    /**
     * Checks or unchecks folders[i] together with every listed folder it covers. A folder can't be unchecked while a
     * folder above it is checked: it stays checked and the index of the outermost such folder comes back, otherwise -1.
     */
    static int check(List<String> folders, boolean[] checked, int i, boolean on) {
        String folder = folders.get(i);
        int above = -1;
        if (!on) for (int j = 0; j < folders.size(); j++) {
            String outer = folders.get(j);
            if (checked[j] && covers(outer, folder) && !covers(folder, outer) && (above < 0 || covers(outer, folders.get(above))))
                above = j;
        }
        if (above >= 0) checked[i] = true;
        else for (int j = 0; j < folders.size(); j++) if (covers(folder, folders.get(j))) checked[j] = on;
        return above;
    }

    static String label(String folder) {
        String value = folder.regionMatches(true, 0, "primary:", 0, 8) ? folder.substring(8) : folder;
        if (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value.isEmpty() ? "Internal storage" : value;
    }

    /** A full, case-insensitive match where * is any text and ? is one character; everything else is literal. */
    static Pattern wildcard(String glob) {
        String[] parts = nfc(glob).trim().split("\\*+", -1);
        StringBuilder regex = new StringBuilder(literal(parts[0]));
        // The first fit of each middle part is always a safe choice for globs, so atomic groups skip the
        // backtracking that makes patterns like *a*a*a*a*b hang on long names.
        for (int i = 1; i < parts.length - 1; i++) regex.append("(?>.*?").append(literal(parts[i])).append(')');
        if (parts.length > 1) regex.append(".*").append(literal(parts[parts.length - 1]));
        return Pattern.compile(regex.toString(), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);
    }

    /** Quotes a star-free part of a pattern, turning each ? into one character. */
    private static String literal(String part) {
        StringBuilder out = new StringBuilder();
        for (int start = 0, i = 0; i <= part.length(); i++) {
            if (i < part.length() && part.charAt(i) != '?') continue;
            if (i > start) out.append(Pattern.quote(part.substring(start, i)));
            if (i < part.length()) out.append('.');
            start = i + 1;
        }
        return out.toString();
    }

    /** Tries the file name, the path without and with its volume, then the title. */
    static boolean matches(Pattern pattern, String path, String title) {
        if (!path.isEmpty()) {
            int colon = path.indexOf(':');
            String inVolume = path.substring(colon + 1), name = path.substring(Math.max(colon, path.lastIndexOf('/')) + 1);
            if (pattern.matcher(name).matches() || pattern.matcher(inVolume).matches() || pattern.matcher(path).matches())
                return true;
        }
        return !title.isEmpty() && pattern.matcher(title).matches();
    }

    static Rules rules(Collection<String> folders, Collection<String> patterns) {
        List<String> entries = new ArrayList<>();
        for (String folder : folders) {
            String entry = folderEntry(folder);
            if (!entry.isEmpty()) entries.add(fold(entry));
        }
        List<Pattern> compiled = new ArrayList<>();
        for (String pattern : patterns) if (pattern != null && !pattern.trim().isEmpty()) compiled.add(wildcard(pattern));
        return new Rules(Collections.unmodifiableList(entries), Collections.unmodifiableList(compiled));
    }

    /** Songs in a scan that the rules leave out. */
    static int count(Library.Scan raw, Rules rules) {
        int n = 0;
        if (raw != null && !rules.isEmpty()) for (Track track : raw.tracks()) if (rules.excludes(track, raw.info(track))) n++;
        return n;
    }

    synchronized List<String> folders() { return read(FOLDERS); }
    synchronized List<String> patterns() { return read(PATTERNS); }
    synchronized Rules rules() { return rules(folders(), patterns()); }

    /** Saves only the topmost of the folders, since each covers its subfolders, and reports whether that changed anything. */
    synchronized boolean setFolders(Collection<String> folders) {
        List<String> next = topmost(folders);
        Set<String> before = new HashSet<>(), after = new HashSet<>();
        for (String folder : folders()) before.add(fold(folderEntry(folder)));
        for (String folder : next) after.add(fold(folder));
        if (before.equals(after)) return false;
        write(FOLDERS, next);
        return true;
    }

    synchronized boolean addPattern(String pattern) {
        String value = pattern == null ? "" : pattern.trim();
        List<String> saved = patterns();
        if (value.isEmpty()) return false;
        for (String old : saved) if (fold(old).equals(fold(value))) return false;
        saved.add(value);
        write(PATTERNS, saved);
        return true;
    }

    synchronized boolean removePattern(String pattern) {
        List<String> saved = patterns();
        if (!saved.remove(pattern)) return false;
        write(PATTERNS, saved);
        return true;
    }

    /** Songs left out of the last scan given to {@link #filter}. */
    int excluded() { return excluded; }

    /** Drops excluded songs and their aliases, the same way HiddenTracks drops removed recordings. */
    Library.Scan filter(Library.Scan raw) {
        Rules rules = rules();
        if (rules.isEmpty()) { excluded = 0; return raw; }
        List<Track> tracks = new ArrayList<>(raw.tracks().size());
        Map<String,Track> byUri = new HashMap<>();
        Map<String,Library.Info> credits = new HashMap<>();
        Set<String> kept = new HashSet<>();
        for (Track track : raw.tracks()) {
            Library.Info info = raw.info(track);
            if (rules.excludes(track, info)) continue;
            String uri = track.uri().toString();
            tracks.add(track);
            byUri.put(uri, track);
            credits.put(uri, info);
            kept.add(uri);
        }
        raw.byUri().forEach((alias, track) -> {
            if (kept.contains(track.uri().toString())) byUri.put(alias, track);
        });
        excluded = raw.tracks().size() - tracks.size();
        return new Library.Scan(tracks, byUri, raw.warning(), credits);
    }

    /** Folders holding songs in the scan, with counts, plus saved folders that are empty now. Saved folders and their
     *  subfolders count as excluded. */
    List<Folder> choices(Library.Scan raw) {
        Map<String,String> paths = new HashMap<>();
        Map<String,Integer> songs = new HashMap<>();
        if (raw != null) for (Track track : raw.tracks()) {
            String folder = folder(path(track, raw.info(track)));
            if (folder.isEmpty()) continue;
            String key = fold(folder);
            paths.putIfAbsent(key, folder);
            songs.merge(key, 1, Integer::sum);
        }
        List<String> saved = folders();
        for (String folder : saved) paths.putIfAbsent(fold(folder), folder);
        List<Folder> out = new ArrayList<>(paths.size());
        paths.forEach((key, folder) -> {
            boolean excluded = false;
            for (String entry : saved) excluded |= covers(entry, folder);
            out.add(new Folder(folder, label(folder), songs.getOrDefault(key, 0), excluded));
        });
        out.sort(Comparator.comparing(Folder::label, String.CASE_INSENSITIVE_ORDER).thenComparing(Folder::path));
        return out;
    }

    private List<String> read(String key) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray saved = new JSONArray(prefs.getString(key, "[]"));
            for (int i = 0; i < saved.length(); i++) {
                String value = saved.optString(i, "");
                if (!value.isEmpty() && !out.contains(value)) out.add(value);
            }
        } catch (JSONException | ClassCastException ignored) {}
        return out;
    }

    private void write(String key, List<String> values) {
        prefs.edit().putString(key, new JSONArray(values).toString()).apply();
    }

    private static String nfc(String value) { return value == null ? "" : Normalizer.normalize(value, Normalizer.Form.NFC); }
    static String fold(String value) { return nfc(value).toLowerCase(Locale.ROOT); }
}
