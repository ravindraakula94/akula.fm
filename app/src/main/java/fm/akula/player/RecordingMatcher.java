package fm.akula.player;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Identifies catalogue recordings, not audio fingerprints. Uncorroborated titles stay local. */
final class RecordingMatcher {
    private static final String STORE = "https://itunes.apple.com/";
    private static final int SONG_LIMIT = 50, ARTIST_LIMIT = 12, MAX_BYTES = 512 * 1024;
    private static final ReentrantLock GATE = new ReentrantLock(true);
    private static long nextRequest = System.nanoTime();

    @FunctionalInterface interface Catalog {
        JSONObject get(String url) throws IOException, InterruptedException;
    }

    private static final Pattern LOCATION = pattern("(?:[a-z][a-z0-9+.-]*://|\\b(?:https?|file|content|ftp|mailto|data):"
            + "|www\\.|%[0-9a-f]{2}|\\S+@\\S+|\\b[\\p{L}\\d-]+\\.(?:com|net|org|io|in|fm|co|me|app|dev)\\b)");
    private static final Pattern EXT = pattern("\\.(?:mp3|m4[ab]|flac|aac|ogg|oga|opus|wav|wave|wma|webm|mp4)$");
    private static final Pattern DOWNLOAD_ID = Pattern.compile("\\s*\\[[A-Za-z0-9_-]{11}\\]\\s*$");
    private static final Pattern NUMBER = pattern("^\\s*(?:\\d{1,3}\\s*[.)_-]\\s*|0\\d\\s+)(?=\\p{L})");
    private static final Pattern GENERIC = pattern("(?:untitled|unknown(?: title)?|(?:audio|song|track|music|recording|download)"
            + "(?:\\s*\\d+)?|\\d+)");
    private static final Pattern NOISE = pattern("[\\[(]\\s*(?:audio|video|lyrics?|hd)\\s*[\\])]"
            + "|\\b(?:(?:(?:official|full|hd|4k|lyric(?:al|s)?|music)\\s+)+"
            + "(?:video(?:\\s+song)?|audio(?:\\s+song)?)|official\\s+(?:lyrics?|visuali[sz]er)|"
            + "(?:video|full|lyrical)\\s+song|(?:320|256|192|128)\\s*kbps|(?:2160|1080|720)p|4k)\\b");
    private static final Pattern FROM = pattern("[\\[(]\\s*from\\s+[\"'“‘]?([^\\])\"'”’]{1,110})[\"'”’]?\\s*[\\])]");
    private static final Pattern FEATURE = pattern("(?:[\\[(]\\s*|\\s+)(?:feat(?:uring)?|ft)\\.?\\s+([^\\]()]{1,110})[\\])]?");
    private static final Pattern OST = pattern("(?:\\s*[\\[(\\-–—:]\\s*|\\s+)(?:original\\s+)?"
            + "(?:(?:motion\\s+pictures?|film|movie|television|series|game)\\s+)?(?:sound\\s*track|ost)"
            + "(?:\\s+(?:album|recording))?\\s*[\\])]?(?:\\s*[-–—]\\s*(?:ep|single))?\\s*$");
    private static final Pattern SINGLE = pattern("\\s*[-–—]\\s*(?:single|ep)$");
    private static final Pattern EDITION = pattern("\\b(?:deluxe|extended edition|anniversary|expanded|bonus tracks?)\\b");
    private static final Pattern COMPILATION = pattern("\\b(?:hits?|superhits?|highlights|antholog(?:y|ies)|"
            + "best of|greatest|essentials|collection|playlist|compilation|tribute|workout|top\\s+\\d+)\\b");
    private static final Pattern LANGUAGE = pattern("\\b(?:telugu|tamil|hindi|kannada|malayalam|marathi|bengali|"
            + "punjabi|gujarati|odia|assamese|urdu|english|spanish|portuguese|korean|japanese|french|german|italian)\\b");
    private static final String MODES = "remix|unplugged|acoustic|karaoke|cover|instrumental|reprise|live|demo|"
            + "remaster(?:ed)?|radio edit|extended mix|club mix|sped[ -]?up|slowed(?: down)?|lo[ -]?fi|"
            + "male version|female version|duet version|piano version|a cappella|dubbed";
    private static final Pattern MODE = pattern("\\b(?:" + MODES + ")\\b");
    private static final Pattern TAIL_MODE = pattern("\\s+(?:" + MODES + ")(?:\\s+(?:song|mix|version))?$");
    private static final Pattern BRACKETS = Pattern.compile("[\\[(]([^\\[\\]()]{0,150})[\\])]");
    private static final Pattern JOIN = pattern("\\s+&\\s+|,\\s*|;\\s*|\\s+(?:feat(?:uring)?\\.?|ft\\.?|x)\\s+");
    private static final Pattern PIPES = Pattern.compile("[|｜]");
    private static final Pattern DASH = Pattern.compile("\\s+[-–—]\\s+");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{M}\\p{N}]+");
    private static final Pattern MOVIE_NOISE = pattern("\\s+(?:(?:movie|film|video)\\s+)?(?:songs?|movie|film)$");

    private RecordingMatcher() {}
    private static Pattern pattern(String regex) { return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE); }

    static MusicBrainz.Match identify(Track raw, Library.Info hints) throws IOException, InterruptedException {
        return identify(raw, hints, RecordingMatcher::get);
    }

    static MusicBrainz.Match identify(Track raw, Library.Info hints, Catalog catalog) throws IOException, InterruptedException {
        interrupted();
        Local local = new Local(raw, hints);
        Map<Long,Song> found = new LinkedHashMap<>();
        for (String term : local.queries()) {
            interrupted();
            JSONArray rows = results(catalog.get(STORE + "search?country=in&media=music&entity=song&limit=" + SONG_LIMIT
                    + "&term=" + encode(term)), SONG_LIMIT);
            for (int i = 0; i < rows.length(); i++) {
                Song song = song(rows.optJSONObject(i));
                if (song != null) found.put(song.id, song);
            }
            interrupted();
            Song winner = select(local, found.values());
            if (winner == null) continue;
            Credit credit = new Directory(catalog).credits(winner);
            if (credit == null) return null;
            interrupted();
            return new MusicBrainz.Match("itunes:" + winner.id, winner.name, credit.display, credit.names,
                    winner.film.isEmpty() ? winner.album : winner.film, winner.owner, "", winner.ms);
        }
        return null;
    }

    private static JSONObject get(String url) throws IOException, InterruptedException {
        // The Search API allows approximately 20 calls/minute, across all tracks and directory lookups.
        GATE.lockInterruptibly();
        try {
            long wait = nextRequest - System.nanoTime();
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
            try { return CatalogHttp.get(url, MAX_BYTES); }
            finally { nextRequest = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3100); }
        } finally { GATE.unlock(); }
    }

    private static void interrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Recording lookup cancelled");
    }

    private static String encode(String text) throws IOException { return URLEncoder.encode(text, "UTF-8"); }

    private static JSONArray results(JSONObject json, int limit) throws IOException {
        JSONArray rows = json == null ? null : json.optJSONArray("results");
        if (rows == null || json.optInt("resultCount", -1) != rows.length() || rows.length() > limit)
            throw new IOException("Apple returned an invalid music catalogue response.");
        for (int i = 0; i < rows.length(); i++)
            if (rows.optJSONObject(i) == null) throw new IOException("Apple returned an invalid catalogue entry.");
        return rows;
    }

    private static String text(JSONObject obj, String key) {
        return obj != null && obj.opt(key) instanceof String s && s.length() <= 384 ? Library.clean(s) : "";
    }

    private static String key(String s) {
        return NON_WORD.matcher(Normalizer.normalize(s, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)).replaceAll(" ").trim();
    }

    private static String artistKey(String s) { return Library.key(s).replace('’', '\''); }

    private static Set<String> terms(Pattern p, String s) {
        Set<String> result = new LinkedHashSet<>();
        Matcher m = p.matcher(s);
        while (m.find()) result.add(key(m.group()));
        return result;
    }

    private static String stripped(String value) {
        return Library.clean(value.replaceAll("^[\\s|:–—-]+|[\\s|:–—-]+$", ""));
    }

    private static String safe(String value) {
        if (value == null || value.length() > 384 || LOCATION.matcher(value).find()
                || value.indexOf('/') >= 0 || value.indexOf('\\') >= 0 || value.indexOf(':') >= 0) return "";
        return Library.clean(value);
    }

    private static String fileTitle(String value) {
        if (value == null || value.length() > 4096 || LOCATION.matcher(value).find()) return "";
        int cut = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (cut >= 0 && !EXT.matcher(value).find()) return "";
        String s = safe(value.substring(cut + 1).replaceAll(":\\s+", " - "));
        s = DOWNLOAD_ID.matcher(EXT.matcher(s).replaceFirst("")).replaceFirst("");
        s = NUMBER.matcher(s.replace('_', ' ')).replaceFirst("");
        return GENERIC.matcher(key(s)).matches() ? "" : s;
    }

    private record Title(String base, String film, String feature, Set<String> modes, Set<String> versions) {}

    private static Title title(String input) {
        String s = NOISE.matcher(input).replaceAll(" ");
        Matcher from = FROM.matcher(s);
        String film = from.find() ? stripped(from.group(1)) : "";
        s = from.replaceAll(" ");
        Matcher feat = FEATURE.matcher(s);
        String feature = feat.find() ? stripped(feat.group(1)) : "";
        s = feat.replaceAll(" ");
        Set<String> modes = terms(MODE, s);
        Set<String> versions = new LinkedHashSet<>();
        Matcher bracket = BRACKETS.matcher(s);
        StringBuffer out = new StringBuffer();
        while (bracket.find()) {
            String part = bracket.group(1);
            boolean version = MODE.matcher(part).find();
            if (version) {
                String name = key(MODE.matcher(part).replaceAll(" ")).replaceAll("\\b(?:mix|version|song)\\b", "").trim();
                if (!name.isEmpty()) versions.add(name);
            }
            String replace = version || LANGUAGE.matcher(part).find() || part.trim().isEmpty()
                    ? " " : bracket.group();
            bracket.appendReplacement(out, Matcher.quoteReplacement(replace));
        }
        s = bracket.appendTail(out).toString();
        s = TAIL_MODE.matcher(s.trim()).replaceFirst("");
        // Only remove terminal language designations, not words inside the actual song name.
        String base = key(s);
        for (String language : terms(LANGUAGE, s))
            if (base.endsWith(" " + language)) base = base.substring(0, base.length() - language.length() - 1);
        return new Title(base, film, feature, modes, versions);
    }

    private static String film(String album) {
        Matcher m = OST.matcher(album);
        return m.find() ? stripped(album.substring(0, m.start())) : "";
    }

    private static String albumKey(String album) {
        String film = film(album);
        String base = film.isEmpty() ? SINGLE.matcher(album).replaceFirst("") : film;
        Matcher m = BRACKETS.matcher(base);
        StringBuffer out = new StringBuffer();
        while (m.find()) m.appendReplacement(out, Matcher.quoteReplacement(
                LANGUAGE.matcher(m.group(1)).matches() ? " " : m.group()));
        return key(m.appendTail(out).toString());
    }

    private static boolean sameTitle(String a, String b) {
        return !a.isEmpty() && (a.equals(b) || a.length() >= 6 && b.length() >= 6
                && a.replace(" ", "").equals(b.replace(" ", "")));
    }

    private static Set<String> releaseModes(String album) {
        Set<String> result = new LinkedHashSet<>();
        String s = key(album);
        Matcher qualifier = BRACKETS.matcher(album);
        while (qualifier.find()) result.addAll(terms(MODE, qualifier.group(1)));
        if (s.matches(".*\\b(?:live (?:at|from|in)|in concert)\\b.*")) result.add("live");
        if (s.matches(".*\\bremixes\\b.*")) result.add("remix");
        if (s.matches(".*\\bkaraoke\\b.*")) result.add("karaoke");
        return result;
    }

    private static final class Local {
        final List<Title> titles = new ArrayList<>();
        final Set<String> context = new LinkedHashSet<>(), performers = new LinkedHashSet<>(), films = new LinkedHashSet<>();
        final Set<String> languages = new LinkedHashSet<>(), modes = new LinkedHashSet<>();
        final String album;
        final long ms;
        final boolean video;

        Local(Track raw, Library.Info hints) {
            ms = raw.duration();
            album = safe(Library.albumName(raw.album()));
            addName(performers, safe(Library.credit(raw.artist())));
            if (hints != null) for (String credit : hints.artists()) addName(performers, safe(credit));
            String basename = "";
            if (hints != null && hints.source() != null) {
                String path = hints.source().key();
                if (path != null && path.startsWith("file:") && path.length() <= 4096) {
                    int volume = path.indexOf(':', 5);
                    if (volume >= 5 && !path.contains("://") && path.indexOf('%') < 0 && path.indexOf('?') < 0) {
                        int cut = Math.max(volume, Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\')));
                        String leaf = path.substring(cut + 1);
                        if (EXT.matcher(leaf).find()) basename = fileTitle(leaf);
                    }
                }
            }
            String display = fileTitle(raw.title());
            if (display.isEmpty()) display = basename;
            List<String> lead = lead(display);
            for (String piece : lead) {
                Title title = title(piece);
                if (title.base.isEmpty() || title.base.length() > 110 || GENERIC.matcher(title.base).matches()) continue;
                if (!titles.contains(title)) titles.add(title);
            }
            collect(display);
            // A filename can corroborate an embedded title; an unrelated filename cannot replace it.
            if (!basename.equals(display) && lead(basename).stream().map(RecordingMatcher::title)
                    .anyMatch(b -> titles.stream().anyMatch(a -> sameTitle(a.base, b.base)))) collect(basename);
            languages.addAll(terms(LANGUAGE, album));
            modes.addAll(releaseModes(album));
            video = NOISE.matcher(display).find();
        }

        private List<String> lead(String display) {
            if (display.isEmpty()) return Collections.emptyList();
            String first = PIPES.split(display, 2)[0].trim();
            List<String> values = new ArrayList<>();
            String[] sides = DASH.split(first, 3);
            if (sides.length == 2) {
                // Artist – Title and Title – Film are both common. Never accept a side by its position alone.
                if (performers.contains(key(sides[0])) || !album.isEmpty() && albumKey(album).equals(key(sides[0]))) {
                    values.add(sides[1]); values.add(sides[0]);
                } else {
                    values.add(sides[0]); values.add(sides[1]);
                }
            }
            values.add(first);
            return values;
        }

        private void collect(String display) {
            if (display.isEmpty()) return;
            languages.addAll(terms(LANGUAGE, display));
            modes.addAll(terms(MODE, FROM.matcher(display).replaceAll(" ")));
            Matcher from = FROM.matcher(display);
            while (from.find()) addName(films, from.group(1));
            for (String column : PIPES.split(display, 9)) for (String segment : DASH.split(column, 4)) {
                String s = NOISE.matcher(segment).replaceAll(" ");
                s = LANGUAGE.matcher(s).replaceAll(" ").replaceAll("[()\\[\\]]", " ");
                addName(context, MOVIE_NOISE.matcher(stripped(s)).replaceFirst(""));
            }
        }

        List<String> queries() {
            if (titles.isEmpty() || languages.size() > 1 || films.size() > 1) return Collections.emptyList();
            String first = titles.get(0).base;
            Set<String> queries = new LinkedHashSet<>();
            if (titles.size() > 1) {
                // Search the complete display first: both sides may be part of a hyphenated title.
                addTerm(queries, titles.get(titles.size() - 1).base);
                String next = titles.get(1).base;
                addTerm(queries, performers.contains(first) || albumKey(album).equals(first) ? next : first);
            } else {
                addTerm(queries, first);
                String clue = !films.isEmpty() ? films.iterator().next() : !album.isEmpty() ? albumKey(album)
                        : performers.isEmpty() ? "" : performers.iterator().next();
                if (!clue.isEmpty() && !sameTitle(first, clue)) addTerm(queries, first + " " + clue);
            }
            return new ArrayList<>(queries);
        }

        private static void addTerm(Set<String> out, String term) {
            if (term.length() >= 2 && term.length() <= 140 && !GENERIC.matcher(term).matches()) out.add(term);
        }
        private static void addName(Set<String> out, String name) {
            String normalized = key(name);
            if (!normalized.isEmpty()) out.add(normalized);
        }
    }

    private record Song(long id, long artistId, String name, Title title, String artist, String album,
                        String owner, String film, long ms, Set<String> languages, int releaseRank) {}

    private static Song song(JSONObject row) throws IOException {
        if (text(row, "wrapperType").isEmpty() || "track".equals(text(row, "wrapperType")) && text(row, "kind").isEmpty())
            throw new IOException("Apple returned an unidentified catalogue entry.");
        if (!"track".equals(text(row, "wrapperType")) || !"song".equals(text(row, "kind"))) return null;
        long id = row.optLong("trackId"), artistId = row.optLong("artistId");
        String name = text(row, "trackName"), artist = text(row, "artistName"), album = text(row, "collectionName");
        if (id <= 0 || artistId <= 0 || name.isEmpty() || artist.isEmpty() || album.isEmpty()
                || key(artist).equals("various artists")) return null;
        Title title = title(name);
        String owner = text(row, "collectionArtistName"), film = film(album);
        boolean single = row.optInt("trackCount") == 1 || album.toLowerCase(Locale.ROOT).endsWith(" - single");
        if (!film.isEmpty()) {
            // OST singles often bill writers/composers together with the singers. Require the film album's
            // distinct track and collection credits rather than subtracting a presumed composer's name.
            if (single || owner.isEmpty() || listed(owner, artist) || listed(artist, owner)) return null;
        } else if (!title.film.isEmpty() || COMPILATION.matcher(album).find() || key(owner).equals("various artists")) {
            return null;
        }
        String genre = text(row, "primaryGenreName");
        Set<String> languages = terms(LANGUAGE, name);
        if (languages.isEmpty()) languages = terms(LANGUAGE, genre);
        if (languages.isEmpty()) languages = terms(LANGUAGE, album);
        title.modes.addAll(releaseModes(album));
        if (key(genre).equals("karaoke")) title.modes.add("karaoke");
        if ("cleaned".equals(text(row, "trackExplicitness"))) title.modes.add("clean");
        int rank = (single ? 2 : 0) + (EDITION.matcher(album).find() ? 4 : 0);
        return new Song(id, artistId, name, title, artist, album, owner, film,
                Math.max(0, row.optLong("trackTimeMillis")), languages, rank);
    }

    private record Clues(boolean artist, boolean album) {}
    private record Rated(Song song, int score, boolean eligible, Clues clues) {}

    private static Clues clues(Local local, Song s, Title match) {
        String artistKey = key(s.artist), release = albumKey(s.album);
        boolean artist = !sameTitle(match.base, artistKey)
                && (local.performers.contains(artistKey) || local.context.contains(artistKey));
        boolean album = !release.isEmpty() && (!local.films.isEmpty() || !sameTitle(match.base, release)
                && (release.equals(albumKey(local.album)) || local.context.contains(release)));
        return new Clues(artist, album);
    }

    private static Title matchingTitle(Local local, Song s) {
        if (!local.modes.equals(s.title.modes) || !local.languages.isEmpty() && !s.languages.equals(local.languages)
                || !local.films.isEmpty() && !local.films.contains(albumKey(s.film))) return null;
        for (Title t : local.titles)
            if (sameTitle(t.base, s.title.base) && artistKey(t.feature).equals(artistKey(s.title.feature))
                    && t.versions.equals(s.title.versions)) return t;
        return null;
    }

    private static Rated rate(Local local, Song s, Title match, Clues clues) {
        boolean clue = clues.artist || clues.album;
        boolean timed = local.ms > 0 && s.ms > 0;
        long delta = timed ? Math.abs(local.ms - s.ms) : Long.MAX_VALUE;
        boolean tight = delta <= 2300;
        if (local.ms > 0 && !timed && !(clues.album && clues.artist)) return null;
        if (timed && delta > (local.video && clue ? 15000 : 6500)) return null;
        if (local.titles.size() > 1 && match != local.titles.get(local.titles.size() - 1) && !clue) return null;
        boolean eligible = (tight && local.ms >= 30000 || clue)
                && (match.base.length() >= 4 || clue && tight);
        // A near-exact length separates namesakes several seconds away, not two encodes within ~2s.
        int timing = delta <= 700 ? 8 : tight ? 6 : delta <= 4300 ? 4 : delta <= 6500 ? 2 : 0;
        int attribution = (clues.artist ? 7 : 0) + (clues.album ? 8 : 0);
        if (clues.artist && clues.album && key(s.artist).equals(albumKey(s.album))) attribution = 8;
        return new Rated(s, attribution + timing, eligible, clues);
    }

    private static boolean equivalent(Song a, Song b) {
        if (a.id == b.id) return true;
        return a.artistId == b.artistId && artistKey(a.artist).equals(artistKey(b.artist)) && sameTitle(a.title.base, b.title.base)
                && a.title.modes.equals(b.title.modes) && a.title.versions.equals(b.title.versions)
                && artistKey(a.title.feature).equals(artistKey(b.title.feature))
                && albumKey(a.film).equals(albumKey(b.film)) && a.languages.equals(b.languages)
                && a.ms > 0 && b.ms > 0 && Math.abs(a.ms - b.ms) <= 500;
    }

    private static Song select(Local local, Iterable<Song> songs) {
        List<Rated> rows = new ArrayList<>();
        boolean knownAlbum = false, knownArtist = false;
        for (Song s : songs) {
            Title match = matchingTitle(local, s);
            if (match == null) continue;
            Clues clues = clues(local, s, match);
            knownAlbum |= clues.album;
            knownArtist |= clues.artist;
            Rated row = rate(local, s, match, clues);
            if (row != null) rows.add(row);
        }
        // Source quality breaks ties between editions, never between different recordings or performers.
        rows.sort(Comparator.comparingInt(Rated::score).reversed().thenComparingInt(r -> r.song.releaseRank)
                .thenComparingLong(r -> r.song.id));
        if (rows.isEmpty() || !rows.get(0).eligible) return null;
        Rated best = rows.get(0);
        if (knownAlbum && !best.clues.album || knownArtist && !best.clues.artist) return null;
        for (Rated r : rows) {
            if (best.score - r.score >= 4) break;
            if (!equivalent(best.song, r.song)) return null;
            if (r.score == best.score && r.song.releaseRank == best.song.releaseRank
                    && (!albumKey(r.song.album).equals(albumKey(best.song.album))
                    || !key(r.song.owner).equals(key(best.song.owner)))) return null;
        }
        return best.song;
    }

    private static boolean listed(String name, String display) {
        String needle = artistKey(name);
        if (needle.isEmpty()) return false;
        if (artistKey(display).equals(needle)) return true;
        for (String part : JOIN.split(display)) if (artistKey(part).equals(needle)) return true;
        return false;
    }

    private record Credit(String display, List<String> names) {}

    /** The track artist field is a display string. Its punctuation alone cannot distinguish a band from a duet. */
    private static final class Directory {
        final Catalog catalog;
        final Map<String,Boolean> verified = new HashMap<>();
        int calls;
        Directory(Catalog catalog) { this.catalog = catalog; }

        Credit credits(Song song) throws IOException, InterruptedException {
            List<String> names = new ArrayList<>();
            if (!JOIN.matcher(song.artist).find()) names.add(song.artist);
            else {
                JSONArray rows = read("lookup?country=in&id=" + song.artistId, 1);
                String primary = "";
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row.optLong("artistId") == song.artistId && "artist".equals(text(row, "wrapperType")))
                        primary = text(row, "artistName");
                }
                if (primary.isEmpty()) return null;
                if (artistKey(primary).equals(artistKey(song.artist))) names.add(song.artist);
                else {
                    Matcher join = JOIN.matcher(song.artist);
                    String rest = "";
                    while (join.find()) if (artistKey(song.artist.substring(0, join.start())).equals(artistKey(primary))) {
                        names.add(song.artist.substring(0, join.start()).trim());
                        rest = song.artist.substring(join.end()).trim();
                        break;
                    }
                    if (!appendVerified(rest, names)) return null;
                }
            }
            String feat = song.title.feature;
            int before = names.size();
            if (!feat.isEmpty() && !listed(feat, song.artist) && !appendVerified(feat, names)) return null;
            String display = song.artist;
            if (names.size() > before) display += " feat. " + String.join(" & ", names.subList(before, names.size()));
            if (!song.film.isEmpty()) for (String member : names)
                if (listed(member, song.owner)) return null;
            return new Credit(display, Collections.unmodifiableList(names));
        }

        private boolean appendVerified(String credit, List<String> names) throws IOException, InterruptedException {
            if (credit.isEmpty() || credit.length() > 110 || safe(credit).isEmpty()) return false;
            String[] parts = JOIN.split(credit, -1);
            if (parts.length > 2 || calls >= 5 && !verified.containsKey(artistKey(credit))) return false;
            if (parts.length == 1) {
                if (!artist(credit)) return false;
                if (names.stream().noneMatch(n -> artistKey(n).equals(artistKey(credit)))) names.add(credit);
                return true;
            }
            // A directory entry for the whole joined credit may itself be a band. If the track did not
            // provide its ID, do not manufacture a member list or choose between competing segmentations.
            if (artist(credit)) return false;
            for (String part : parts) if (!appendVerified(part.trim(), names)) return false;
            return true;
        }

        private boolean artist(String name) throws IOException, InterruptedException {
            String normalized = artistKey(name);
            if (normalized.isEmpty() || calls >= 5 && !verified.containsKey(normalized)) return false;
            if (verified.containsKey(normalized)) return verified.get(normalized);
            JSONArray rows = read("search?country=in&media=music&entity=musicArtist&attribute=artistTerm&limit="
                    + ARTIST_LIMIT + "&term=" + encode(key(normalized)), ARTIST_LIMIT);
            boolean present = false;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if ("artist".equals(text(row, "wrapperType")) && row.optLong("artistId") > 0
                        && artistKey(text(row, "artistName")).equals(normalized)) present = true;
            }
            verified.put(normalized, present);
            return present;
        }

        private JSONArray read(String endpoint, int limit) throws IOException, InterruptedException {
            interrupted();
            calls++;
            return results(catalog.get(STORE + endpoint), limit);
        }
    }
}
