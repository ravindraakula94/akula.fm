package fm.akula.player;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tracks removed from the Library view stay in app preferences; the audio files on device are never deleted. */
final class HiddenTracks {
    static final String PREFS = "hidden_tracks_v1";

    record Entry(String key, String title, String detail, String uri, long removedAt) {}

    private static final Comparator<Entry> ORDER = (a, b) -> {
        int time = Long.compare(b.removedAt, a.removedAt);
        return time != 0 ? time : Library.key(a.title).compareTo(Library.key(b.title));
    };

    private final SharedPreferences prefs;

    HiddenTracks(Context context) { this(context, PREFS); }

    HiddenTracks(Context context, String name) {
        prefs = context.getApplicationContext().getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    static String keyFor(Track track, Library.Info info) {
        String key = info == null || info.source() == null ? "" : Library.clean(info.source().key());
        return key.isEmpty() ? track.uri().toString() : key;
    }

    static String pathLabel(String sourceKey) {
        if (sourceKey == null || !sourceKey.startsWith("file:")) return "";
        int colon = sourceKey.indexOf(':', 5);
        if (colon < 0 || colon + 1 >= sourceKey.length()) return "";
        return sourceKey.substring(colon + 1);
    }

    static String detailFor(Track track, Library.Info info) {
        String path = pathLabel(keyFor(track, info));
        if (!path.isEmpty()) return path;
        String artist = Library.credit(track.artist());
        String album = Library.albumName(track.album());
        if (!artist.isEmpty() && !album.isEmpty()) return artist + "  \u00b7  " + album;
        return !artist.isEmpty() ? artist : album;
    }

    synchronized String hide(Track track, Library.Info info) {
        String key = keyFor(track, info);
        String title = Library.text(track.title(), "Untitled");
        String detail = detailFor(track, info);
        try {
            JSONObject saved = new JSONObject()
                    .put("title", title)
                    .put("detail", detail)
                    .put("uri", track.uri().toString())
                    .put("removedAt", System.currentTimeMillis());
            prefs.edit().putString(key, saved.toString()).apply();
        } catch (JSONException ignored) {
            prefs.edit().putString(key, "{}").apply();
        }
        return key;
    }

    synchronized boolean restore(String key) {
        if (key == null || !prefs.contains(key)) return false;
        prefs.edit().remove(key).apply();
        return true;
    }

    synchronized int restoreAll() {
        int total = prefs.getAll().size();
        if (total > 0) prefs.edit().clear().apply();
        return total;
    }

    synchronized int count() { return prefs.getAll().size(); }

    synchronized boolean isHidden(Track track, Library.Info info) {
        return prefs.contains(keyFor(track, info)) || prefs.contains(track.uri().toString());
    }

    synchronized Library.Scan filter(Library.Scan raw) {
        Map<String,?> stored = prefs.getAll();
        if (stored.isEmpty()) return raw;
        Set<String> hidden = stored.keySet();
        List<Track> tracks = new ArrayList<>(raw.tracks().size());
        Map<String,Track> byUri = new HashMap<>();
        Map<String,Library.Info> credits = new HashMap<>();
        Set<String> kept = new HashSet<>();
        for (Track track : raw.tracks()) {
            Library.Info info = raw.info(track);
            String uri = track.uri().toString();
            if (hidden.contains(keyFor(track, info)) || hidden.contains(uri)) continue;
            tracks.add(track);
            byUri.put(uri, track);
            credits.put(uri, info);
            kept.add(uri);
        }
        raw.byUri().forEach((alias, track) -> {
            if (kept.contains(track.uri().toString())) byUri.put(alias, track);
        });
        return new Library.Scan(tracks, byUri, raw.warning(), credits);
    }

    synchronized List<Entry> entries(Library.Scan raw) {
        Map<String,?> stored = prefs.getAll();
        if (stored.isEmpty()) return new ArrayList<>();
        Map<String,Track> live = new HashMap<>();
        if (raw != null) {
            for (Track track : raw.tracks()) {
                Library.Info info = raw.info(track);
                live.put(keyFor(track, info), track);
                live.putIfAbsent(track.uri().toString(), track);
            }
        }
        List<Entry> out = new ArrayList<>(stored.size());
        for (Map.Entry<String,?> item : stored.entrySet()) {
            String key = item.getKey();
            String title = "", detail = "", uri = "";
            long removedAt = 0;
            if (item.getValue() instanceof String json) {
                try {
                    JSONObject saved = new JSONObject(json);
                    title = Library.clean(saved.optString("title"));
                    detail = Library.clean(saved.optString("detail"));
                    uri = Library.clean(saved.optString("uri"));
                    removedAt = saved.optLong("removedAt", 0);
                } catch (JSONException ignored) {}
            }
            Track current = live.get(key);
            if (current != null) {
                if (title.isEmpty()) title = Library.text(current.title(), "Untitled");
                if (detail.isEmpty()) detail = detailFor(current, raw.info(current));
                if (uri.isEmpty()) uri = current.uri().toString();
            }
            String path = pathLabel(key);
            if (detail.isEmpty() && !path.isEmpty()) detail = path;
            if (title.isEmpty()) {
                int slash = path.lastIndexOf('/');
                title = slash >= 0 && slash + 1 < path.length() ? path.substring(slash + 1)
                        : !path.isEmpty() ? path : "Removed recording";
            }
            out.add(new Entry(key, title, detail, uri, removedAt));
        }
        out.sort(ORDER);
        return out;
    }
}
