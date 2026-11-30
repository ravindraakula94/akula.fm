package fm.akula.player;

import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

final class MusicBrainz {
    private static final String RECORDINGS = "https://musicbrainz.org/ws/2/recording/";
    private static final String PERFORMANCE = "a3005666-a872-32c3-ad06-98af558e99b0";
    private static final String WORK_LYRICS = "e38e65aa-75e0-42ba-ace0-072aeb91a538";
    private static final Pattern MBID = Pattern.compile("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
    private static final int SEARCH_LIMIT = 16, MAX_MATCHES = 12, MAX_ALBUMS_PER_RECORDING = 3, MAX_LINKS = 8;
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final ReentrantLock REQUEST_GATE = new ReentrantLock(true);
    private static long nextRequest = System.nanoTime();

    private MusicBrainz() {}

    record Match(String recordingId, String title, String artist, List<String> artists, String album,
                 String albumArtist, String releaseGroupId, long durationMs) {}

    static List<Match> search(String title, String artist) throws IOException, InterruptedException {
        Uri endpoint = Uri.parse(RECORDINGS).buildUpon()
                .appendQueryParameter("query", searchQuery(title, artist))
                .appendQueryParameter("limit", Integer.toString(SEARCH_LIMIT))
                .appendQueryParameter("fmt", "json").build();
        return parseMatches(get(endpoint.toString()));
    }

    static String searchQuery(String title, String artist) {
        String t = phrase(title), a = phrase(artist);
        if (t.isEmpty() && a.isEmpty()) throw new IllegalArgumentException("Enter a recording title or artist.");
        if (t.isEmpty()) return "artist:" + a;
        return "recording:" + t + (a.isEmpty() ? "" : " AND artist:" + a);
    }

    private static String phrase(String input) {
        String value = input == null ? "" : input.trim();
        if (value.isEmpty()) return "";
        if (value.length() > 512) throw new IllegalArgumentException("MusicBrainz search terms must be 512 characters or fewer.");
        StringBuilder quoted = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ("+-&|!(){}[]^\"~*?:\\/".indexOf(c) >= 0) quoted.append('\\');
            quoted.append(Character.isISOControl(c) ? ' ' : c);
        }
        return quoted.append('"').toString();
    }

    private record Credit(String display, List<String> names) {}
    private record Option(Match match, int score, int status, int kind, String date) {}
    private record AlbumKey(String groupId, String title, String artist) {}

    private static Credit credit(JSONObject owner) {
        JSONArray parts = owner == null ? null : owner.optJSONArray("artist-credit");
        StringBuilder display = new StringBuilder();
        List<String> names = new ArrayList<>();
        for (int i = 0; parts != null && i < parts.length(); i++) {
            JSONObject part = parts.optJSONObject(i);
            if (part == null) continue;
            String name = string(part, "name").trim();
            if (name.isEmpty()) name = string(part.optJSONObject("artist"), "name").trim();
            if (name.isEmpty()) continue;
            names.add(name);
            display.append(name).append(string(part, "joinphrase"));
        }
        return new Credit(display.toString(), Collections.unmodifiableList(names));
    }

    static List<Match> parseMatches(JSONObject response) throws IOException {
        JSONArray recordings = array(response, "recordings");
        List<Option> options = new ArrayList<>();
        for (int i = 0; i < recordings.length(); i++) {
            JSONObject recording = recordings.optJSONObject(i);
            String id = mbid(string(recording, "id")), title = string(recording, "title").trim();
            if (id.isEmpty() || title.isEmpty()) continue;
            Credit credit = credit(recording);
            long duration = Math.max(0, recording.optLong("length", 0));
            int score = recording.optInt("score");
            JSONArray releases = recording.optJSONArray("releases");
            int before = options.size();
            for (int j = 0; releases != null && j < releases.length(); j++) {
                JSONObject release = releases.optJSONObject(j);
                if (release == null) continue;
                JSONObject group = release.optJSONObject("release-group");
                String album = string(release, "title").trim();
                if (album.isEmpty()) album = string(group, "title").trim();
                if (album.isEmpty()) continue;
                String albumArtist = credit(release).display();
                if (albumArtist.isEmpty()) albumArtist = credit(group).display();
                String date = string(release, "date");
                Match match = new Match(id, title, credit.display(), credit.names(), album, albumArtist,
                        mbid(string(group, "id")), duration);
                options.add(new Option(match, score, statusRank(string(release, "status")), kindRank(group),
                        date.isEmpty() ? "\uffff" : date));
            }
            if (options.size() == before) {
                options.add(new Option(new Match(id, title, credit.display(), credit.names(), "", "", "", duration),
                        score, 1, 4, "\uffff"));
            }
        }

        // Keep provider relevance first; within a score prefer official studio releases and earlier editions.
        options.sort(Comparator.comparingInt(Option::score).reversed().thenComparingInt(Option::status)
                .thenComparingInt(Option::kind).thenComparing(Option::date));
        Map<String, Set<AlbumKey>> chosen = new HashMap<>();
        List<Match> matches = new ArrayList<>();
        for (Option option : options) {
            Match match = option.match();
            Set<AlbumKey> albums = chosen.computeIfAbsent(match.recordingId(), ignored -> new HashSet<>());
            if (albums.size() >= MAX_ALBUMS_PER_RECORDING) continue;
            String groupId = match.releaseGroupId();
            AlbumKey album = groupId.isEmpty() ? new AlbumKey("", match.album(), match.albumArtist())
                    : new AlbumKey(groupId, "", "");
            if (albums.add(album)) matches.add(match);
            if (matches.size() == MAX_MATCHES) break;
        }
        return matches;
    }

    private static int statusRank(String status) {
        if ("Official".equalsIgnoreCase(status)) return 0;
        return "Bootleg".equalsIgnoreCase(status) ? 2 : 1;
    }

    private static int kindRank(JSONObject group) {
        JSONArray secondary = group == null ? null : group.optJSONArray("secondary-types");
        for (int i = 0; secondary != null && i < secondary.length(); i++) {
            String type = secondary.optString(i);
            if ("Compilation".equals(type) || "Live".equals(type) || "Remix".equals(type)) return 3;
        }
        return switch (string(group, "primary-type")) {
            case "Album" -> 0;
            case "Single", "EP" -> 1;
            default -> 2;
        };
    }

    static List<Uri> lyricsLinks(String recordingId) throws IOException, InterruptedException {
        String id = mbid(recordingId);
        if (id.isEmpty()) throw new IllegalArgumentException("Invalid MusicBrainz recording ID.");
        return parseLyricsLinks(get(RECORDINGS + id + "?inc=work-rels+work-level-rels+url-rels&fmt=json"));
    }

    static List<Uri> parseLyricsLinks(JSONObject recording) throws IOException {
        JSONArray relations = array(recording, "relations");
        Set<URI> links = new LinkedHashSet<>();
        for (int i = 0; i < relations.length() && links.size() < MAX_LINKS; i++) {
            JSONObject performance = relations.optJSONObject(i);
            if (!edge(performance, "work", PERFORMANCE)) continue;
            JSONObject work = performance.optJSONObject("work");
            if (mbid(string(work, "id")).isEmpty()) continue;
            JSONArray related = work.optJSONArray("relations");
            if (related == null) continue;
            for (int j = 0; j < related.length() && links.size() < MAX_LINKS; j++) {
                JSONObject link = related.optJSONObject(j);
                if (!edge(link, "url", WORK_LYRICS) || link.optBoolean("ended")) continue;
                try {
                    URI uri = new URI(string(link.optJSONObject("url"), "resource"));
                    if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                            && uri.getRawUserInfo() == null && uri.getPort() <= 65535) links.add(uri);
                } catch (URISyntaxException ignored) { /* Not a usable external link. */ }
            }
        }
        List<Uri> result = new ArrayList<>(links.size());
        for (URI link : links) result.add(Uri.parse(link.toASCIIString()).normalizeScheme());
        return result;
    }

    private static boolean edge(JSONObject relation, String target, String typeId) {
        return target.equals(string(relation, "target-type")) && typeId.equalsIgnoreCase(string(relation, "type-id"));
    }

    private static String mbid(String value) {
        return value != null && MBID.matcher(value).matches() ? value.toLowerCase(Locale.ROOT) : "";
    }

    private static String string(JSONObject object, String field) {
        Object value = object == null ? null : object.opt(field);
        return value instanceof String text ? text : "";
    }

    private static JSONArray array(JSONObject object, String field) throws IOException {
        JSONArray value = object.optJSONArray(field);
        if (value == null) throw new IOException("MusicBrainz response is missing the " + field + " list.");
        return value;
    }

    private static JSONObject get(String endpoint) throws IOException, InterruptedException {
        REQUEST_GATE.lockInterruptibly();
        try {
            long delay;
            while ((delay = nextRequest - System.nanoTime()) > 0) TimeUnit.NANOSECONDS.sleep(delay);
            try {
                JSONObject response = CatalogHttp.get(endpoint, MAX_BYTES);
                if (response.has("error")) {
                    String message = string(response, "error").trim();
                    throw new IOException("MusicBrainz reported an error" + (message.isEmpty() ? "." : ": "
                            + message.substring(0, Math.min(256, message.length()))));
                }
                return response;
            } finally {
                // Space even failed requests, across callers, without a timer or background worker.
                nextRequest = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            }
        } finally { REQUEST_GATE.unlock(); }
    }
}
