package fm.akula.player;

import android.content.Context;
import android.icu.text.Transliterator;
import android.net.Uri;
import android.util.Log;
import java.io.IOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

final class AutoLyrics {
    static final String STATUS_FOUND = "found";
    static final String STATUS_AMBIGUOUS = "ambiguous";
    static final String STATUS_NOT_FOUND = "not_found";
    static final String STATUS_SKIPPED = "skipped";
    static final String STATUS_ERROR = "error";

    @FunctionalInterface
    interface Source {
        Object fetch(String address) throws IOException, InterruptedException;
    }

    record Text(String body, String source) {}
    record Option(String id, String trackName, String artistName, String albumName, long durationMs, Text text, String note) {
        Option {
            id = id == null ? "" : id;
            trackName = trackName == null ? "" : trackName;
            artistName = artistName == null ? "" : artistName;
            albumName = albumName == null ? "" : albumName;
            durationMs = Math.max(0, durationMs);
            note = note == null ? "" : note;
        }

        String preview() {
            if (text == null || text.body() == null || text.body().isEmpty()) return "";
            StringBuilder out = new StringBuilder();
            int lines = 0;
            boolean truncated = false;
            for (String raw : text.body().split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (lines == 3) { truncated = true; break; }
                if (out.length() > 0) out.append('\n');
                int remaining = 180 - out.length();
                if (remaining <= 0) { truncated = true; break; }
                if (line.length() > remaining) {
                    out.append(line, 0, Math.max(1, remaining - 1)).append('…');
                    return out.toString();
                }
                out.append(line);
                lines++;
            }
            if (truncated && out.length() < 180) out.append(" …");
            return out.toString();
        }
    }
    record Report(Text text, String status, String reason, List<String> log, List<Option> candidates) {
        Report {
            status = status == null ? STATUS_NOT_FOUND : status;
            reason = reason == null ? "" : reason;
            log = log == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(log));
            candidates = candidates == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(candidates));
        }
        boolean failed() { return STATUS_ERROR.equals(status); }
    }

    private record Candidate(Text text, boolean latin, boolean timed, double distance) {}
    private record Cleaned(String body, String problem) {}
    private record Selection(Text text, boolean conflict, boolean timed, boolean latin, double distance, int conflictCount) {}
    private record DraftOption(String id, String trackName, String artistName, String albumName, long durationMs,
                               Text text, boolean romanized, int tier, boolean latin, boolean timed, double distance,
                               boolean titleMatch, boolean artistMatch, boolean albumMatch) {}

    private static final int RESPONSE_LIMIT = 2 * 1024 * 1024, TEXT_LIMIT = 96 * 1024, MAX_CANDIDATES = 10;
    private static final String API = "https://lrclib.net/api/";
    private static final Pattern TIME = Pattern.compile("(?m)^(?:\\s*\\[\\d{1,3}:\\d{2}(?:[.:]\\d{1,3})?\\])+[\\t ]*");
    private static final Pattern HEADER = Pattern.compile("(?im)^\\[(?:ar|al|ti|by|offset|length|re|ve):[^\\n]*]\\s*$");
    private static final Pattern MARKUP = Pattern.compile("(?i)<(?:html|script|iframe|div|p|br|img)(?:\\s|/?>)");
    private static final Pattern TRANSLATION = Pattern.compile("(?im)(?:^|\\[|\\()\\s*(?:English\\s+translation|translated\\s+(?:lyrics|into\\s+English))\\b");
    private static final Pattern NAMES = Pattern.compile("\\s*[,;&]\\s*|\\s+(?:and|feat(?:uring)?\\.?|ft\\.?)\\s+", Pattern.CASE_INSENSITIVE);
    private static final Source LIVE = address -> {
        slot();
        return address.startsWith(API + "search")
                ? CatalogHttp.getArray(address, RESPONSE_LIMIT)
                : CatalogHttp.getOptional(address, RESPONSE_LIMIT);
    };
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

    static Report diagnose(Context context, Track confirmed) throws InterruptedException {
        List<String> log = new ArrayList<>();
        if (confirmed == null) {
            log.add("Skipped: no song metadata available.");
            return new Report(null, STATUS_SKIPPED, "Missing song metadata for lyrics lookup", log, Collections.emptyList());
        }
        String local = "";
        IOException localFailure = null;
        if (context != null && confirmed.uri() != null) {
            try {
                Cleaned cleaned = cleanDetailed(FileLyrics.read(context, confirmed.uri()));
                local = cleaned.body;
                if (local.isEmpty()) {
                    log.add("empty lyrics".equals(cleaned.problem)
                            ? "Embedded: none."
                            : "Embedded: rejected (" + cleaned.problem + ").");
                }
            } catch (IOException e) {
                localFailure = e;
                log.add("Embedded: could not read (" + errorText(e) + ").");
                Log.w("AkulaLyrics", "Embedded lyrics could not be read; checking the authorized online source.");
            }
        } else {
            log.add("Embedded: skipped (no local file URI).");
        }
        if (!local.isEmpty() && latin(local)) {
            Text embedded = new Text(local, "Embedded lyrics");
            log.add("Embedded: found Latin lyrics.");
            Option opt = new Option("embedded", confirmed.title(), confirmed.artist(), confirmed.album(),
                    confirmed.duration(), embedded, "Embedded");
            return new Report(embedded, STATUS_FOUND, "Embedded lyrics", log, Collections.singletonList(opt));
        }
        Text localFallback = romanize(local, "Embedded lyrics");
        if (!local.isEmpty()) {
            log.add(localFallback != null
                    ? "Embedded: found non-Latin lyrics (romanized fallback ready); checking LRCLIB."
                    : "Embedded: rejected (unsupported script).");
        }
        Option fallbackOption = localFallback == null ? null
                : new Option("embedded", confirmed.title(), confirmed.artist(), confirmed.album(),
                confirmed.duration(), localFallback, "Embedded · Automatic romanization");
        IOException[] onlineFailure = new IOException[1];
        Report remote = inspectOnline(confirmed, LIVE, log, onlineFailure);
        if (remote.text() != null) {
            return new Report(remote.text(), remote.status(), remote.reason(), log,
                    mergeOptions(remote.candidates(), fallbackOption, false));
        }
        if (localFallback != null) {
            if (onlineFailure[0] != null) {
                Log.w("AkulaLyrics", "Online lookup failed; using the embedded words.");
                log.add("Using romanized embedded lyrics after LRCLIB error.");
            } else {
                log.add("Using romanized embedded lyrics.");
            }
            return new Report(localFallback, STATUS_FOUND, "Embedded lyrics (automatic romanization)", log,
                    mergeOptions(remote.candidates(), fallbackOption, true));
        }
        if (onlineFailure[0] != null) return remote;
        if (localFailure != null) {
            return new Report(null, STATUS_ERROR, errorText(localFailure), log, remote.candidates());
        }
        return remote;
    }

    static Text online(Track song) throws IOException, InterruptedException {
        IOException[] failure = new IOException[1];
        Report report = inspectOnline(song, LIVE, new ArrayList<>(), failure);
        if (failure[0] != null) throw failure[0];
        return report.text();
    }

    static Report diagnoseOnline(Track song) throws InterruptedException {
        return diagnoseOnline(song, LIVE);
    }

    static Report diagnoseOnline(Track song, Source source) throws InterruptedException {
        return inspectOnline(song, source, new ArrayList<>(), new IOException[1]);
    }

    private static Report inspectOnline(Track song, Source source, List<String> log, IOException[] failure)
            throws InterruptedException {
        String skipReason = skipReason(song);
        if (skipReason != null) {
            log.add("Skipped LRCLIB: " + skipReason + ".");
            return new Report(null, STATUS_SKIPPED, skipReason, log, Collections.emptyList());
        }
        ArrayList<Candidate> found = new ArrayList<>();
        ArrayList<DraftOption> pool = new ArrayList<>();
        Map<String, Integer> rejections = new LinkedHashMap<>();
        try {
            boolean stop = false;
            if (song.duration() > 0) {
                JSONObject row = fetchExact(source, exactAddress(song, true));
                log.add("GET /api/get (" + Math.round(song.duration() / 1000.0) + "s): " + (row == null ? "no record" : "1 row"));
                collect(found, pool, rejections, row, song);
                if (timedLatin(found)) stop = true;
            }
            if (!stop) {
                outer:
                for (String title : spellings(song.title())) {
                    for (boolean albumScoped : new boolean[]{true, false}) {
                        JSONArray rows = fetchSearch(source, searchAddress(title, song.artist(), albumScoped ? song.album() : null));
                        int checked = Math.min(rows.length(), 30);
                        log.add("GET /api/search (\"" + title + "\"" + (albumScoped ? ", album \"" + song.album() + "\"" : ", any album")
                                + "): " + rows.length() + (rows.length() == 1 ? " row" : " rows")
                                + (rows.length() > checked ? " (checked first " + checked + ")" : ""));
                        for (int i = 0; i < checked; i++) collect(found, pool, rejections, rows.optJSONObject(i), song);
                        if (timedLatin(found)) break outer;
                    }
                }
            }
            if (found.isEmpty()) {
                JSONObject row = fetchExact(source, exactAddress(song, false));
                log.add("GET /api/get (without duration): " + (row == null ? "no record" : "1 row"));
                collect(found, pool, rejections, row, song);
            }
        } catch (IOException e) {
            failure[0] = e;
            String message = errorText(e);
            appendRejections(log, rejections);
            log.add("LRCLIB error: " + message);
            List<Option> partial = buildOptions(pool, new Selection(null, false, false, false, Double.MAX_VALUE, 0), song.duration());
            return new Report(null, STATUS_ERROR, message, log, partial);
        }

        Selection selection = chooseDetailed(found);
        appendRejections(log, rejections);
        List<Option> candidates = buildOptions(pool, selection, song.duration());

        if (selection.text != null) {
            boolean romanized = !selection.latin;
            String reason = romanized ? "Matched from LRCLIB (automatic romanization)" : "Matched from LRCLIB";
            log.add(reason + (selection.timed ? " (duration match)." : " (alternate edit)."));
            return new Report(selection.text, STATUS_FOUND, reason, log, candidates);
        }
        if (selection.conflict && hasCompetingCandidate(pool, selection)) {
            String delta = selection.distance == Double.MAX_VALUE
                    ? "unknown duration"
                    : Math.round(selection.distance) + "s difference";
            log.add("Conflict: " + selection.conflictCount + " LRCLIB candidates tied at " + delta + " with different lyrics.");
            return new Report(null, STATUS_AMBIGUOUS, "Multiple conflicting LRCLIB candidates", log, candidates);
        }
        if (!candidates.isEmpty()) {
            log.add("Retained " + candidates.size() + " near-match candidate(s) for manual selection.");
            String reason = hasAlbumOrTitleNearMiss(pool)
                    ? "Found near matches with different album or title"
                    : "Found near matches with different artist";
            return new Report(null, STATUS_NOT_FOUND, reason, log, candidates);
        }
        log.add("No usable lyrics found on LRCLIB.");
        return new Report(null, STATUS_NOT_FOUND, "No usable lyrics found on LRCLIB", log, Collections.emptyList());
    }

    static List<Option> search(String title, String artist, String album, long trackDurationMs)
            throws IOException, InterruptedException {
        return search(title, artist, album, trackDurationMs, LIVE);
    }

    static List<Option> search(String title, String artist, String album, long trackDurationMs, Source source)
            throws IOException, InterruptedException {
        String cleanTitle = title == null ? "" : Library.clean(title);
        String cleanArtist = artist == null ? "" : Library.credit(artist);
        String cleanAlbum = album == null ? "" : Library.albumName(album);
        if (!field(cleanTitle) || (!cleanArtist.isEmpty() && !field(cleanArtist))) return Collections.emptyList();
        if (!cleanAlbum.isEmpty() && !field(cleanAlbum)) cleanAlbum = "";

        List<DraftOption> pool = new ArrayList<>();
        Set<String> seenBodies = new HashSet<>();
        if (!cleanAlbum.isEmpty()) {
            collectRelaxed(pool, seenBodies, fetchSearch(source, searchAddress(cleanTitle, cleanArtist, cleanAlbum)),
                    cleanTitle, cleanArtist, cleanAlbum, trackDurationMs);
            if (seenBodies.size() < 5) {
                collectRelaxed(pool, seenBodies, fetchSearch(source, searchAddress(cleanTitle, cleanArtist, null)),
                        cleanTitle, cleanArtist, cleanAlbum, trackDurationMs);
            }
        } else {
            collectRelaxed(pool, seenBodies, fetchSearch(source, searchAddress(cleanTitle, cleanArtist, null)),
                    cleanTitle, cleanArtist, cleanAlbum, trackDurationMs);
        }
        if (!cleanArtist.isEmpty() && seenBodies.isEmpty()) {
            collectRelaxed(pool, seenBodies, fetchSearch(source, searchAddress(cleanTitle, null, null)),
                    cleanTitle, cleanArtist, cleanAlbum, trackDurationMs);
        }
        return buildRelaxedOptions(pool, cleanArtist, cleanAlbum, trackDurationMs);
    }

    private static JSONObject fetchExact(Source source, String address) throws IOException, InterruptedException {
        Object response = source.fetch(address);
        return response instanceof JSONObject obj ? obj : null;
    }

    private static JSONArray fetchSearch(Source source, String address) throws IOException, InterruptedException {
        Object response = source.fetch(address);
        return response instanceof JSONArray arr ? arr : new JSONArray();
    }

    static String exactAddress(Track song, boolean withLength) {
        Uri.Builder get = Uri.parse(API + "get").buildUpon()
                .appendQueryParameter("track_name", song.title())
                .appendQueryParameter("artist_name", song.artist())
                .appendQueryParameter("album_name", song.album());
        if (withLength) get.appendQueryParameter("duration", Long.toString(Math.round(song.duration() / 1000.0)));
        return get.build().toString();
    }

    static String searchAddress(String title, String artist, String album) {
        Uri.Builder search = Uri.parse(API + "search").buildUpon().appendQueryParameter("track_name", title);
        if (artist != null && !artist.isEmpty()) search.appendQueryParameter("artist_name", artist);
        if (album != null && !album.isEmpty()) search.appendQueryParameter("album_name", album);
        return search.build().toString();
    }

    private static String skipReason(Track song) {
        if (song == null) return "Missing song metadata for lyrics lookup";
        boolean badTitle = !field(song.title());
        boolean missingArtist = !field(song.artist()) || Library.credit(song.artist()).isEmpty();
        boolean missingAlbum = !field(song.album()) || Library.albumName(song.album()).isEmpty();
        if (!badTitle && !missingArtist && !missingAlbum) return null;
        if (badTitle) return "Missing or invalid title for lyrics lookup";
        if (missingArtist && missingAlbum) return "Missing artist and album for lyrics lookup";
        return missingArtist ? "Missing artist for lyrics lookup" : "Missing album for lyrics lookup";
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
        return s == null ? "" : Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD)
                .replaceAll("(?<=\\p{IsLatin})\\p{M}+", "").replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "");
    }
    private static String album(String s) {
        return key(s == null ? "" : s.replaceAll("(?i)\\s*\\((?:original\\s+)?(?:motion\\s+pictures?\\s+|film\\s+)?soundtrack\\)\\s*$|\\s*[-–]\\s*single\\s*$", ""));
    }
    private static String value(JSONObject obj, String name) { return obj.isNull(name) ? "" : obj.optString(name); }
    /** LRCLIB often spells a long credit differently ("Tanvi Shah, Bhargavi Pillai" for Apple's "Tanvi & Bhargavi"). */
    private static boolean sameArtist(String ours, String theirs) {
        if (key(ours).isEmpty() || key(theirs).isEmpty()) return false;
        if (key(ours).equals(key(theirs))) return true;
        Set<String> names = new HashSet<>();
        for (String name : NAMES.split(ours)) if (key(name).length() > 1) names.add(key(name));
        for (String name : NAMES.split(theirs)) if (names.contains(key(name))) return true;
        return false;
    }
    private static boolean similarTitle(String a, String b) {
        String ka = key(a), kb = key(b);
        if (ka.isEmpty() || kb.isEmpty()) return false;
        if (ka.equals(kb)) return true;
        int shorter = Math.min(ka.length(), kb.length());
        if (shorter >= 3 && (ka.contains(kb) || kb.contains(ka))) return true;
        Set<String> wa = words(a), wb = words(b);
        if (wa.isEmpty() || wb.isEmpty()) return false;
        int shared = 0;
        for (String w : wa) if (wb.contains(w)) shared++;
        return shared > 0 && shared * 2 >= Math.min(wa.size(), wb.size());
    }
    private static Set<String> words(String s) {
        Set<String> out = new HashSet<>();
        if (s == null) return out;
        for (String part : s.split("[^\\p{L}\\p{N}]+")) {
            String k = key(part);
            if (k.length() >= 3) out.add(k);
        }
        return out;
    }

    private static Cleaned extractLyrics(JSONObject row) {
        Cleaned plain = cleanDetailed(value(row, "plainLyrics"));
        if (!plain.body.isEmpty()) return plain;
        Cleaned synced = cleanDetailed(value(row, "syncedLyrics"));
        if (!synced.body.isEmpty()) return synced;
        return !"empty lyrics".equals(plain.problem) ? plain : synced;
    }

    private static String rowContentRejection(JSONObject row) {
        if (row == null) return "empty row";
        if (row.optBoolean("instrumental")) return "instrumental";
        Object type = row.opt("lyricsType");
        if (row.optBoolean("isTranslation") || "translation".equalsIgnoreCase(String.valueOf(type))
                || TRANSLATION.matcher(String.valueOf(type)).find()) return "translation";
        return null;
    }

    private static void collect(List<Candidate> found, List<DraftOption> pool, Map<String, Integer> rejections,
                                JSONObject row, Track song) {
        if (row == null) return;
        String contentReject = rowContentRejection(row);
        if (contentReject != null) {
            if (rejections != null) rejections.merge(contentReject, 1, Integer::sum);
            return;
        }
        String trackName = value(row, "trackName");
        String artistName = value(row, "artistName");
        String albumName = value(row, "albumName");
        boolean titleMatch = key(song.title()).equals(key(trackName));
        boolean artistMatch = sameArtist(song.artist(), artistName);
        boolean albumMatch = album(song.album()).equals(album(albumName));

        Cleaned extracted = extractLyrics(row);
        if (extracted.body.isEmpty()) {
            if (rejections != null) rejections.merge(extracted.problem, 1, Integer::sum);
            return;
        }
        double duration = row.optDouble("duration", -1);
        long durationMs = duration > 0 ? Math.round(duration * 1000.0) : 0;
        boolean known = duration > 0 && song.duration() > 0;
        double distance = known ? Math.abs(duration - song.duration() / 1000.0) : Double.MAX_VALUE;
        boolean timed = distance <= 2;
        boolean isLatin = latin(extracted.body);

        if (titleMatch && artistMatch && albumMatch) {
            found.add(new Candidate(new Text(extracted.body, "LRCLIB"), isLatin, timed, distance));
            if (pool != null || rejections != null) {
                Text usable = isLatin ? new Text(extracted.body, "LRCLIB") : romanize(extracted.body, "LRCLIB");
                if (usable == null) {
                    if (rejections != null) rejections.merge("unsupported script", 1, Integer::sum);
                } else if (pool != null) {
                    pool.add(new DraftOption(optionId(row, trackName, artistName, albumName, durationMs, usable.body()),
                            trackName, artistName, albumName, durationMs, usable, !isLatin, 0, isLatin, timed, distance,
                            true, true, true));
                }
            }
            return;
        }

        if (rejections != null) {
            if (!artistMatch) rejections.merge("artist mismatch", 1, Integer::sum);
            else if (!titleMatch) rejections.merge("title mismatch", 1, Integer::sum);
            else rejections.merge("album mismatch", 1, Integer::sum);
        }
        if (pool == null) return;

        int tier;
        if (titleMatch && artistMatch) tier = 1;
        else if (artistMatch && albumMatch) tier = 2;
        else if (artistMatch && similarTitle(song.title(), trackName)) tier = 3;
        else if (titleMatch && albumMatch) tier = 4;
        else return;

        Text usable = isLatin ? new Text(extracted.body, "LRCLIB") : romanize(extracted.body, "LRCLIB");
        if (usable == null) {
            if (rejections != null) rejections.merge("unsupported script", 1, Integer::sum);
            return;
        }
        pool.add(new DraftOption(optionId(row, trackName, artistName, albumName, durationMs, usable.body()),
                trackName, artistName, albumName, durationMs, usable, !isLatin, tier, isLatin, timed, distance,
                titleMatch, artistMatch, albumMatch));
    }

    private static void collectRelaxed(List<DraftOption> pool, Set<String> seenBodies, JSONArray rows,
                                       String queryTitle, String queryArtist, String queryAlbum, long trackDurationMs) {
        int count = Math.min(rows.length(), 30);
        for (int i = 0; i < count; i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || rowContentRejection(row) != null) continue;
            Cleaned extracted = extractLyrics(row);
            if (extracted.body.isEmpty()) continue;
            boolean isLatin = latin(extracted.body);
            Text usable = isLatin ? new Text(extracted.body, "LRCLIB") : romanize(extracted.body, "LRCLIB");
            if (usable == null) continue;

            String trackName = value(row, "trackName");
            String artistName = value(row, "artistName");
            String albumName = value(row, "albumName");
            double duration = row.optDouble("duration", -1);
            long durationMs = duration > 0 ? Math.round(duration * 1000.0) : 0;
            boolean known = duration > 0 && trackDurationMs > 0;
            double distance = known ? Math.abs(duration - trackDurationMs / 1000.0) : Double.MAX_VALUE;
            boolean timed = distance <= 2;

            boolean titleExact = key(queryTitle).equals(key(trackName));
            boolean titleSimilar = titleExact || similarTitle(queryTitle, trackName);
            boolean artistMatch = queryArtist.isEmpty() || sameArtist(queryArtist, artistName);
            boolean albumMatch = queryAlbum.isEmpty() || album(queryAlbum).equals(album(albumName));

            int tier;
            if (titleExact && artistMatch && albumMatch) tier = 0;
            else if (titleExact && artistMatch) tier = 1;
            else if (titleSimilar && artistMatch) tier = 2;
            else if (titleExact) tier = 3;
            else if (titleSimilar) tier = 4;
            else tier = 5;

            seenBodies.add(key(usable.body()));
            pool.add(new DraftOption(optionId(row, trackName, artistName, albumName, durationMs, usable.body()),
                    trackName, artistName, albumName, durationMs, usable, !isLatin, tier, isLatin, timed, distance,
                    titleExact, artistMatch, albumMatch));
        }
    }

    static Text select(Track song, JSONArray rows) {
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) collect(candidates, null, null, rows.optJSONObject(i), song);
        return chooseDetailed(candidates).text;
    }

    private static boolean timedLatin(List<Candidate> found) {
        for (Candidate c : found) if (c.timed && c.latin) return true;
        return false;
    }

    /** Words from a record of the same length win; another edit of the same title, artist and album is the fallback. */
    private static Selection chooseDetailed(List<Candidate> found) {
        for (boolean timed : new boolean[]{true, false}) {
            for (boolean latin : new boolean[]{true, false}) {
                if (found.stream().noneMatch(c -> c.timed == timed && c.latin == latin)) continue;
                Candidate best = null;
                Set<String> tiedBodies = new HashSet<>();
                for (Candidate c : found) {
                    if (c.timed != timed || c.latin != latin) continue;
                    if (best == null || c.distance < best.distance) {
                        best = c;
                        tiedBodies.clear();
                        tiedBodies.add(key(c.text.body()));
                    } else if (c.distance == best.distance) {
                        tiedBodies.add(key(c.text.body()));
                    }
                }
                if (best == null) return new Selection(null, false, timed, latin, Double.MAX_VALUE, 0);
                if (tiedBodies.size() > 1) {
                    return new Selection(null, true, timed, latin, best.distance, tiedBodies.size());
                }
                if (latin) return new Selection(best.text, false, timed, true, best.distance, 1);
                Text romanized = romanize(best.text.body(), best.text.source());
                return new Selection(romanized, false, timed, false, best.distance, 1);
            }
        }
        return new Selection(null, false, false, false, Double.MAX_VALUE, 0);
    }

    private static boolean isCompeting(DraftOption d, Selection sel) {
        return sel.conflict && d.tier == 0 && d.timed == sel.timed && d.latin == sel.latin && d.distance == sel.distance;
    }

    private static boolean hasCompetingCandidate(List<DraftOption> pool, Selection sel) {
        for (DraftOption d : pool) if (isCompeting(d, sel)) return true;
        return false;
    }

    private static boolean hasAlbumOrTitleNearMiss(List<DraftOption> pool) {
        for (DraftOption d : pool) if (d.tier >= 1 && d.tier <= 3) return true;
        return false;
    }

    private static List<Option> buildOptions(List<DraftOption> pool, Selection sel, long songDurationMs) {
        if (pool.isEmpty()) return Collections.emptyList();
        String chosenBody = sel.text == null ? "" : key(sel.text.body());
        List<DraftOption> sorted = new ArrayList<>(pool);
        sorted.sort(Comparator
                .comparingInt((DraftOption d) -> {
                    if (isCompeting(d, sel)) return -2;
                    if (!chosenBody.isEmpty() && d.tier == 0 && key(d.text.body()).equals(chosenBody)) return -1;
                    return d.tier;
                })
                .thenComparing((DraftOption d) -> !d.timed)
                .thenComparing((DraftOption d) -> !d.latin)
                .thenComparingDouble(d -> d.distance));
        List<Option> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (DraftOption d : sorted) {
            if (!seen.add(key(d.text.body()))) continue;
            boolean competing = isCompeting(d, sel);
            String note = describeOption(competing, d.titleMatch, d.artistMatch, d.albumMatch,
                    d.durationMs, songDurationMs, d.romanized, "LRCLIB match");
            result.add(new Option(d.id, d.trackName, d.artistName, d.albumName, d.durationMs, d.text, note));
            if (result.size() >= MAX_CANDIDATES) break;
        }
        return Collections.unmodifiableList(result);
    }

    private static List<Option> buildRelaxedOptions(List<DraftOption> pool, String queryArtist, String queryAlbum,
                                                    long trackDurationMs) {
        if (pool.isEmpty()) return Collections.emptyList();
        List<DraftOption> sorted = new ArrayList<>(pool);
        sorted.sort(Comparator
                .comparingInt((DraftOption d) -> d.tier)
                .thenComparing((DraftOption d) -> !d.timed)
                .thenComparing((DraftOption d) -> !d.latin)
                .thenComparingDouble(d -> d.distance));
        List<Option> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (DraftOption d : sorted) {
            if (!seen.add(key(d.text.body()))) continue;
            boolean showArtistDiff = !queryArtist.isEmpty() && !d.artistMatch;
            boolean showAlbumDiff = !queryAlbum.isEmpty() && !d.albumMatch;
            String note = describeOption(false, d.titleMatch, !showArtistDiff, !showAlbumDiff,
                    d.durationMs, trackDurationMs, d.romanized, "LRCLIB search");
            result.add(new Option(d.id, d.trackName, d.artistName, d.albumName, d.durationMs, d.text, note));
            if (result.size() >= MAX_CANDIDATES) break;
        }
        return Collections.unmodifiableList(result);
    }

    private static String describeOption(boolean competing, boolean titleMatch, boolean artistMatch, boolean albumMatch,
                                         long optionDurationMs, long songDurationMs, boolean romanized, String fallback) {
        List<String> parts = new ArrayList<>();
        if (competing) parts.add("Competing match");
        else if (!titleMatch && !albumMatch) parts.add("Different title and album");
        else if (!albumMatch) parts.add("Different album");
        else if (!titleMatch) parts.add("Different title");
        else if (!artistMatch) parts.add("Different artist");
        if (songDurationMs > 0 && optionDurationMs > 0) {
            long deltaSec = Math.round(Math.abs(optionDurationMs - songDurationMs) / 1000.0);
            parts.add(deltaSec <= 2 ? "Exact length" : "Off by " + deltaSec + "s");
        }
        if (romanized) parts.add("Automatic romanization");
        return parts.isEmpty() ? fallback : String.join(" · ", parts);
    }

    private static List<Option> mergeOptions(List<Option> base, Option extra, boolean extraFirst) {
        if (extra == null) return base;
        List<Option> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (extraFirst && seen.add(key(extra.text().body()))) out.add(extra);
        for (Option opt : base) {
            if (out.size() >= MAX_CANDIDATES) break;
            if (seen.add(key(opt.text().body()))) out.add(opt);
        }
        if (!extraFirst && out.size() < MAX_CANDIDATES && seen.add(key(extra.text().body()))) out.add(extra);
        return Collections.unmodifiableList(out);
    }

    private static void appendRejections(List<String> log, Map<String, Integer> rejections) {
        if (rejections.isEmpty()) return;
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : rejections.entrySet()) {
            parts.add(entry.getValue() + " " + entry.getKey());
        }
        log.add("Rejected for auto-match: " + String.join(", ", parts) + ".");
    }

    private static String optionId(JSONObject row, String trackName, String artistName, String albumName,
                                   long durationMs, String body) {
        if (row != null && row.has("id") && !row.isNull("id")) {
            String raw = row.optString("id", "").trim();
            if (!raw.isEmpty()) return "lrclib:" + raw;
        }
        String fingerprint = key(trackName) + "|" + key(artistName) + "|" + key(albumName)
                + "|" + (durationMs / 1000) + "|" + key(body).hashCode();
        return "lrclib:" + Integer.toHexString(fingerprint.hashCode());
    }

    private static String errorText(IOException e) {
        String msg = e.getMessage();
        return msg == null || msg.trim().isEmpty() ? e.getClass().getSimpleName() : msg.trim();
    }

    private static Cleaned cleanDetailed(String s) {
        if (s == null) return new Cleaned("", "empty lyrics");
        if (s.length() > TEXT_LIMIT) return new Cleaned("", "lyrics too long");
        if (s.trim().isEmpty()) return new Cleaned("", "empty lyrics");
        if (MARKUP.matcher(s).find()) return new Cleaned("", "markup");
        String text = HEADER.matcher(TIME.matcher(s.replace("\r\n", "\n").replace('\r', '\n')).replaceAll("")).replaceAll("")
                .replace("\u0000", "").trim();
        if (TRANSLATION.matcher(text).find()) return new Cleaned("", "translation");
        if (text.codePoints().filter(Character::isLetter).limit(8).count() < 8) return new Cleaned("", "too short");
        return new Cleaned(text, "");
    }
    private static String clean(String s) {
        return cleanDetailed(s).body;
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
