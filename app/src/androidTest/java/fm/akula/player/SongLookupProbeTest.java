package fm.akula.player;

import android.app.Instrumentation;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Base64;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;

/** Opt-in live lookups of real video titles. Run scripts\Test-SongLookup.ps1 rather than this class directly. */
public class SongLookupProbeTest {
    // Same response limit and request spacing as RecordingMatcher's own Apple requests.
    private static final int APPLE_BYTES = 512 * 1024;
    private static final long APPLE_GAP_MS = 3100;
    private static final int CANDIDATES = 5;
    private record Request(String kind, String term, long ms, long waitMs, String error) {}

    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private long nextApple;

    @Test public void lookUpSuppliedTitles() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        String titles = args.getString("songLookupTitles");
        Assume.assumeTrue("Run scripts\\Test-SongLookup.ps1 to look up your own titles", titles != null && !titles.isEmpty());
        boolean lyrics = !"false".equals(args.getString("songLookupLyrics"));
        for (String line : new String(Base64.decode(titles, Base64.DEFAULT), StandardCharsets.UTF_8).split("\n")) {
            String[] field = line.split("\t", 4);
            if (field.length < 4) continue;
            int n = Integer.parseInt(field[0]);
            emit(new JSONObject().put("event", "start").put("n", n));
            emit(lookUp(n, Long.parseLong(field[1]), field[2], field[3], lyrics));
        }
    }

    private JSONObject lookUp(int n, long ms, String artist, String title, boolean lyrics)
            throws JSONException, InterruptedException {
        // A downloaded file as Library reads it: tags only, no album, and the file's own length.
        Track raw = new Track(Uri.parse("content://fm.akula.player.probe/" + n), Library.text(title, "Untitled"),
                Library.credit(artist), "", Math.max(0, ms));
        Library.Info hints = Library.local(Library.defaultSource(raw), artist, "", false);
        List<Request> requests = new ArrayList<>();
        Map<Long,JSONObject> songs = new LinkedHashMap<>();
        JSONObject out = new JSONObject().put("event", "result").put("n", n);
        long started = SystemClock.elapsedRealtime();
        RecordingMatcher.Match match = null;
        try {
            match = RecordingMatcher.identify(raw, hints, url -> apple(url, requests, songs));
            out.put("outcome", match != null ? "match" : requests.isEmpty() ? "not-searched" : "no-match");
        } catch (IOException e) {
            out.put("outcome", "error").put("error", String.valueOf(e.getMessage()));
        }
        out.put("totalMs", SystemClock.elapsedRealtime() - started);
        JSONArray calls = new JSONArray();
        for (Request r : requests)
            calls.put(new JSONObject().put("kind", r.kind).put("term", r.term).put("ms", r.ms).put("waitMs", r.waitMs)
                    .put("error", r.error));
        out.put("requests", calls).put("candidates", candidates(songs)).put("listed", listed(title, songs));
        if (match != null) {
            out.put("match", new JSONObject().put("id", match.recordingId()).put("title", match.title())
                    .put("artist", match.artist()).put("album", match.album()).put("albumArtist", match.albumArtist())
                    .put("ms", match.durationMs()));
            if (lyrics) out.put("lyrics", lyrics(shown(raw, match)));
        }
        return out;
    }

    private JSONObject apple(String url, List<Request> requests, Map<Long,JSONObject> songs)
            throws IOException, InterruptedException {
        long wait = Math.max(0, nextApple - SystemClock.elapsedRealtime());
        if (wait > 0) Thread.sleep(wait);
        long start = SystemClock.elapsedRealtime();
        String error = "";
        try {
            JSONObject json = CatalogHttp.get(url, APPLE_BYTES);
            JSONArray rows = json == null ? null : json.optJSONArray("results");
            if (rows != null && url.contains("entity=song")) for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && "song".equals(row.optString("kind")) && row.optLong("trackId") > 0)
                    songs.putIfAbsent(row.optLong("trackId"), row);
            }
            return json;
        } catch (IOException e) {
            error = String.valueOf(e.getMessage());
            throw e;
        } finally {
            long end = SystemClock.elapsedRealtime();
            nextApple = end + APPLE_GAP_MS;
            requests.add(new Request(kind(url), term(url), end - start, wait, error));
        }
    }

    private static String kind(String url) {
        return url.contains("/lookup?") ? "artist lookup" : url.contains("entity=musicArtist") ? "artist check" : "song search";
    }

    private static String term(String url) {
        int at = url.indexOf("&term=");
        if (at < 0) return url.contains("&id=") ? url.substring(url.indexOf("&id=") + 4) : "";
        try { return URLDecoder.decode(url.substring(at + 6), "UTF-8"); }
        catch (UnsupportedEncodingException e) { throw new AssertionError(e); }
    }

    private static JSONArray candidates(Map<Long,JSONObject> songs) throws JSONException {
        JSONArray out = new JSONArray();
        for (JSONObject row : songs.values()) {
            if (out.length() == CANDIDATES) break;
            out.put(new JSONObject().put("title", row.optString("trackName")).put("artist", row.optString("artistName"))
                    .put("album", row.optString("collectionName")).put("ms", row.optLong("trackTimeMillis"))
                    .put("genre", row.optString("primaryGenreName")));
        }
        return out;
    }

    /** Whether Apple returned any song whose name appears in the video title, matched or not. */
    private static boolean listed(String title, Map<Long,JSONObject> songs) {
        String haystack = letters(title);
        for (JSONObject row : songs.values()) {
            String name = letters(row.optString("trackName").replaceAll("\\s*[(\\[][^)\\]]*[)\\]]", "").replaceAll("\\s+-\\s+.*$", ""));
            if (name.length() >= 4 && haystack.contains(name)) return true;
        }
        return false;
    }

    private static String letters(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "");
    }

    /** Mirrors the track MainActivity.lyricQuery sends LRCLIB for a saved match: Apple's length wins. */
    private static Track shown(Track raw, RecordingMatcher.Match m) {
        String artist = Library.credit(m.artist()), album = Library.albumName(m.album());
        if (artist.isEmpty() && m.artists() != null && !m.artists().isEmpty()) artist = String.join("; ", m.artists());
        return new Track(raw.uri(), Library.text(m.title(), raw.title()), artist.isEmpty() ? "Unknown artist" : artist,
                album.isEmpty() ? "Unknown album" : album, m.durationMs() > 0 ? m.durationMs() : Math.max(0, raw.duration()));
    }

    private static JSONObject lyrics(Track shown) throws JSONException, InterruptedException {
        JSONObject out = new JSONObject();
        long start = SystemClock.elapsedRealtime();
        try {
            AutoLyrics.Text text = AutoLyrics.online(shown);
            out.put("outcome", text == null ? "none" : "found");
            if (text != null) out.put("source", text.source()).put("preview", firstLine(text.body()));
        } catch (IOException e) {
            out.put("outcome", "error").put("error", String.valueOf(e.getMessage()));
        }
        return out.put("ms", SystemClock.elapsedRealtime() - start);
    }

    private static String firstLine(String body) {
        for (String line : body.split("\n")) {
            String s = line.trim();
            if (!s.isEmpty()) return s.length() > 70 ? s.substring(0, 70) + "…" : s;
        }
        return "";
    }

    private void emit(JSONObject event) {
        Bundle status = new Bundle();
        // `am instrument -w` prints stream text as it arrives; the script reads one JSON event per line.
        status.putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nPROBE " + event + "\n");
        instrumentation.sendStatus(2, status);
    }
}
