package fm.akula.player;

import android.content.Context;
import android.icu.text.Transliterator;
import android.net.Uri;
import android.util.Log;
import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class AutoLyrics {
    record Text(String body, String source) {}
    private record Candidate(Text text, boolean latin, boolean timed, double distance) {}
    private static final int RESPONSE_LIMIT = 2 * 1024 * 1024, TEXT_LIMIT = 96 * 1024;
    private static final String API = "https://lrclib.net/api/";
    private static final Pattern TIME = Pattern.compile("(?m)^(?:\\s*\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?\\])+[\\t ]*");
    private static final Pattern HEADER = Pattern.compile("(?im)^\\[(?:ar|al|ti|by|offset|length|re|ve):[^\\n]*]\\s*$");
    private static final Pattern MARKUP = Pattern.compile("(?i)<(?:html|script|iframe|div|p|br|img)(?:\\s|/?>)");
    private static final Pattern TRANSLATION = Pattern.compile("(?im)(?:^|\\[|\\()\\s*(?:English\\s+translation|translated\\s+(?:lyrics|into\\s+English))\\b");
    private static final Pattern NAMES = Pattern.compile("\\s*[,;&]\\s*|\\s+(?:and|feat(?:uring)?\\.?|ft\\.?)\\s+", Pattern.CASE_INSENSITIVE);
    private static long lastRequest;
    private AutoLyrics() {}

    static Text lookup(Context context, Track confirmed) throws IOException, InterruptedException {
        String local = "";
        IOException localFailure = null;
        try { local = clean(FileLyrics.read(context, confirmed.uri())); }
        catch (IOException e) {
            localFailure = e;
            Log.w("AkulaLyrics", "Embedded lyrics could not be read; checking the authorized online source.");
        }
        if (!local.isEmpty() && latin(local)) return new Text(local, "Embedded lyrics");
        Text localFallback = romanize(local, "Embedded lyrics");
        try {
            Text remote = online(confirmed);
            if (remote != null) return remote;
        } catch (IOException e) {
            if (localFallback == null) throw e;
            Log.w("AkulaLyrics", "Online lookup failed; using the embedded words.");
        }
        if (localFallback == null && localFailure != null) throw localFailure;
        return localFallback;
    }

    static Text online(Track song) throws IOException, InterruptedException {
        if (!field(song.title()) || !field(song.artist()) || !field(song.album())
                || Library.credit(song.artist()).isEmpty() || Library.albumName(song.album()).isEmpty()) return null;
        ArrayList<Candidate> found = new ArrayList<>();
        if (song.duration() > 0) {
            collect(found, exact(song, true), song);
            if (timedLatin(found)) return choose(found);
        }
        for (String title : spellings(song.title())) {
            for (boolean albumScoped : new boolean[]{true, false}) {
                slot();
                JSONArray rows = CatalogHttp.getArray(searchAddress(title, song.artist(), albumScoped ? song.album() : null), RESPONSE_LIMIT);
                for (int i = 0; i < Math.min(rows.length(), 30); i++) collect(found, rows.optJSONObject(i), song);
                if (timedLatin(found)) return choose(found);
            }
        }
        if (found.isEmpty()) collect(found, exact(song, false), song);
        return choose(found);
    }

    private static JSONObject exact(Track song, boolean withLength) throws IOException, InterruptedException {
        slot();
        return CatalogHttp.getOptional(exactAddress(song, withLength), RESPONSE_LIMIT);
    }

    static String exactAddress(Track song, boolean withLength) {
        Uri.Builder get = query("get", song.title(), song.artist()).appendQueryParameter("album_name", song.album());
        if (withLength) get.appendQueryParameter("duration", Long.toString(Math.round(song.duration() / 1000.0)));
        return get.build().toString();
    }

    static String searchAddress(String title, String artist, String album) {
        Uri.Builder search = query("search", title, artist);
        if (album != null) search.appendQueryParameter("album_name", album);
        return search.build().toString();
    }

    private static Uri.Builder query(String endpoint, String title, String artist) {
        return Uri.parse(API + endpoint).buildUpon().appendQueryParameter("track_name", title).appendQueryParameter("artist_name", artist);
    }
    private static boolean field(String v) {
        return v != null && !v.trim().isEmpty() && v.length() <= 260 && !v.contains("://") && !v.contains("\\")
                && !v.startsWith("/") && !v.matches("(?s).*\\p{Cntrl}.*");
    }
    private static synchronized void slot() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        long remaining = TimeUnit.SECONDS.toNanos(1) - (System.nanoTime() - lastRequest);
        if (lastRequest != 0 && remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining);
        lastRequest = System.nanoTime();
    }
    static List<String> spellings(String title) {
        Set<String> result = new LinkedHashSet<>();
        result.add(title);
        result.add(title.replaceAll("(?<=[a-z])(?=[A-Z])", " "));
        if (title.matches("[A-Za-z]{6,15}")) {
            int mid = title.length() / 2;
            for (int split : new int[]{mid, mid + 1, mid - 1}) if (split >= 3 && title.length() - split >= 3)
                result.add(title.substring(0, split) + " " + title.substring(split));
        }
        return new ArrayList<>(result);
    }
    private static String key(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD)
                .replaceAll("(?<=\\p{IsLatin})\\p{M}+", "").replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "");
    }
    private static String album(String s) {
        return key(s.replaceAll("(?i)\\s*\\((?:original\\s+)?(?:motion\\s+pictures?\\s+|film\\s+)?soundtrack\\)\\s*$|\\s*[-–]\\s*single\\s*$", ""));
    }
    private static String value(JSONObject obj, String name) { return obj.isNull(name) ? "" : obj.optString(name); }
    /** LRCLIB often spells a long credit differently ("Tanvi Shah, Bhargavi Pillai" for Apple's "Tanvi & Bhargavi"). */
    private static boolean sameArtist(String ours, String theirs) {
        if (key(ours).equals(key(theirs))) return true;
        Set<String> names = new HashSet<>();
        for (String name : NAMES.split(ours)) if (key(name).length() > 1) names.add(key(name));
        for (String name : NAMES.split(theirs)) if (names.contains(key(name))) return true;
        return false;
    }
    private static void collect(List<Candidate> found, JSONObject row, Track song) {
        Object type = row == null ? null : row.opt("lyricsType");
        if (row == null || row.optBoolean("instrumental") || row.optBoolean("isTranslation")
                || "translation".equalsIgnoreCase(String.valueOf(type)) || TRANSLATION.matcher(String.valueOf(type)).find()
                || !key(song.title()).equals(key(value(row, "trackName"))) || !sameArtist(song.artist(), value(row, "artistName"))
                || !album(song.album()).equals(album(value(row, "albumName")))) return;
        double duration = row.optDouble("duration", -1);
        boolean known = duration > 0 && song.duration() > 0;
        double distance = known ? Math.abs(duration - song.duration() / 1000.0) : Double.MAX_VALUE;
        String body = clean(value(row, "plainLyrics"));
        if (body.isEmpty()) body = clean(value(row, "syncedLyrics"));
        if (!body.isEmpty()) found.add(new Candidate(new Text(body, "LRCLIB"), latin(body), distance <= 2, distance));
    }
    static Text select(Track song, JSONArray rows) {
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) collect(candidates, rows.optJSONObject(i), song);
        return choose(candidates);
    }
    private static boolean timedLatin(List<Candidate> found) {
        for (Candidate c : found) if (c.timed && c.latin) return true;
        return false;
    }
    /** Words from a record of the same length win; another edit of the same title, artist and album is the fallback. */
    private static Text choose(List<Candidate> found) {
        for (boolean timed : new boolean[]{true, false})
            for (boolean latin : new boolean[]{true, false}) {
                if (found.stream().noneMatch(c -> c.timed == timed && c.latin == latin)) continue;
                Text text = best(found, timed, latin);
                return text == null || latin ? text : romanize(text.body(), text.source());
            }
        return null;
    }
    private static Text best(List<Candidate> candidates, boolean timed, boolean latin) {
        Candidate best = null;
        boolean conflict = false;
        for (Candidate c : candidates) {
            if (c.timed != timed || c.latin != latin) continue;
            if (best == null || c.distance < best.distance) { best = c; conflict = false; }
            else if (c.distance == best.distance && !key(c.text.body()).equals(key(best.text.body()))) conflict = true;
        }
        return best == null || conflict ? null : best.text;
    }
    private static String clean(String s) {
        if (s == null || s.length() > TEXT_LIMIT || MARKUP.matcher(s).find()) return "";
        String text = HEADER.matcher(TIME.matcher(s.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("")).replaceAll("")
                .replace("\u0000", "").trim();
        if (TRANSLATION.matcher(text).find() || text.codePoints().filter(Character::isLetter).limit(8).count() < 8) return "";
        return text;
    }
    private static boolean latin(String s) {
        return !s.isEmpty() && s.codePoints().filter(Character::isLetter).allMatch(c ->
                Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN);
    }
    private static Text romanize(String body, String source) {
        if (body.isEmpty()) return null;
        // Do not guess readings of characters with ambiguous pronunciations (e.g. Han script).
        if (!body.codePoints().filter(Character::isLetter).allMatch(c -> switch (Character.UnicodeScript.of(c)) {
            case LATIN, TELUGU, GURMUKHI, DEVANAGARI, TAMIL, KANNADA, MALAYALAM, BENGALI, GUJARATI, ORIYA -> true;
            default -> false;
        })) return null;
        String out = Transliterator.getInstance("Any-Latin").transliterate(body);
        return latin(out) ? new Text(out, source + " (automatic romanization)") : null;
    }
}
