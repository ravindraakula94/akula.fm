package fm.akula.player;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Recording choices stay in this app; the media and playlist URIs never change. */
final class TrackCredits {
    private final SharedPreferences prefs;
    private volatile Map<String,Item> current = Collections.emptyMap();
    private boolean scanned;
    private record Item(Track raw, Library.Info original, Track shown, Library.Info info, long recordingDuration) {}

    TrackCredits(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE);
    }

    synchronized Library.Scan apply(Library.Scan raw) throws IOException {
        Map<String,Item> next = new HashMap<>();
        Map<String,Library.Info> credits = new HashMap<>();
        Map<String,Track> byUri = new HashMap<>(raw.byUri());
        List<Track> tracks = new ArrayList<>(raw.tracks().size());
        boolean damaged = false;
        for (Track t : raw.tracks()) {
            String uri = t.uri().toString();
            Library.Info info = raw.info(t);
            Item item = new Item(t, info, t, info, 0);
            try {
                String json = prefs.getString(info.source().key(), null);
                if (json != null) {
                    JSONObject saved = new JSONObject(json);
                    if (matches(saved, t, info) && !saved.optBoolean("manualSkip")) item = corrected(t, info, saved);
                }
            } catch (ClassCastException | JSONException invalid) {
                damaged = true;
            } catch (IllegalStateException unavailable) {
                throw new IOException("Saved song information is unavailable.", unavailable);
            }
            Item previous = current.get(uri);
            if (item.equals(previous)) item = previous;
            next.put(uri, item);
            tracks.add(item.shown);
            byUri.put(uri, item.shown);
            credits.put(uri, item.info);
        }
        raw.byUri().forEach((alias, t) -> {
            Item item = next.get(t.uri().toString());
            if (item != null) byUri.put(alias, item.shown);
        });
        tracks.sort(Library.ORDER);
        current = next;
        scanned = true;
        String warning = raw.warning();
        if (damaged) warning += (warning.isEmpty() ? "" : "\n") + "A saved song correction couldn't be read.";
        return new Library.Scan(tracks, byUri, warning, credits);
    }

    String recordingId(Track track) {
        Item item = current.get(track.uri().toString());
        return item != null && item.shown == track ? item.info.recordingId() : "";
    }
    long recordingDuration(Track track) {
        Item item = current.get(track.uri().toString());
        return item != null && item.shown == track ? item.recordingDuration : 0;
    }

    synchronized void save(Track track, RecordingMatcher.Match match) throws IOException {
        write(selection(track), match, "manual");
    }

    synchronized boolean automaticAllowed(Track raw, Library.Info observed) throws IOException {
        Item item = current.get(raw.uri().toString());
        if (item == null || !item.raw.equals(raw) || !item.original.equals(observed) || !item.info.recordingId().isEmpty()) return false;
        // A manual save/restore can land after the worker started, but before its next scan.
        try {
            String saved = prefs.getString(observed.source().key(), null);
            return saved == null || !matches(new JSONObject(saved), raw, observed);
        } catch (JSONException | ClassCastException e) {
            throw new IOException("Can't verify the existing recording choice; it was not replaced.", e);
        }
    }

    synchronized boolean saveAutomatic(Track raw, Library.Info observed, RecordingMatcher.Match match) throws IOException {
        if (!automaticAllowed(raw, observed)) return false;
        write(current.get(raw.uri().toString()), match, "automatic");
        return true;
    }

    private static JSONObject stamp(Item item) throws JSONException {
        Library.Source source = item.original.source();
        return new JSONObject().put("uri", item.raw.uri().toString()).put("bytes", source.bytes())
                .put("modified", source.modifiedSeconds()).put("revision", source.revision())
                .put("rawTags", rawTags(item.raw, item.original)).put("length", item.raw.duration());
    }

    private void write(Item item, RecordingMatcher.Match match, String origin) throws IOException {
        String id = Library.clean(match.recordingId());
        if (id.isEmpty()) throw new IOException("This match has no recording ID.");
        try {
            JSONObject saved = stamp(item).put("origin", origin).put("id", id).put("title", match.title())
                    .put("artist", match.artist()).put("artists", new JSONArray(match.artists() == null ? Collections.emptyList() : match.artists()))
                    .put("album", match.album()).put("albumArtist", match.albumArtist())
                    .put("releaseGroup", match.releaseGroupId()).put("duration", match.durationMs());
            if (!prefs.edit().putString(item.original.source().key(), saved.toString()).commit())
                throw new IOException("Couldn't save this song correction.");
        } catch (JSONException invalid) {
            throw new IOException("Couldn't save this recording match.", invalid);
        }
    }

    synchronized void clear(Track track) throws IOException {
        Item item = selection(track);
        try {
            if (!prefs.edit().putString(item.original.source().key(), stamp(item).put("manualSkip", true).toString()).commit())
                throw new IOException("Couldn't clear this song correction.");
        } catch (JSONException e) { throw new IOException("Couldn't preserve your choice to use file details.", e); }
    }

    /** Keeps a saved choice when only the file's bytes changed (an embedded cover), if it was made for {@code before}. */
    synchronized void restamp(Library.Source before, Library.Source after) throws IOException {
        if (before.equals(after) || !before.key().equals(after.key())) return;
        try {
            String json = prefs.getString(before.key(), null);
            if (json == null) return;
            JSONObject saved = new JSONObject(json);
            if (saved.getLong("bytes") != before.bytes() || saved.getLong("modified") != before.modifiedSeconds()
                    || !saved.getString("revision").equals(before.revision())) return;
            saved.put("bytes", after.bytes()).put("modified", after.modifiedSeconds()).put("revision", after.revision());
            if (!prefs.edit().putString(after.key(), saved.toString()).commit()) throw new IOException("Couldn't keep this song correction.");
        } catch (ClassCastException | JSONException unreadable) {
            // apply() already ignores an unreadable entry, so there's nothing to keep.
        }
    }

    private Item selection(Track t) throws IOException {
        Item item = current.get(t.uri().toString());
        if (item != null) {
            if (item.shown != t && item.raw != t) throw new IOException("This track changed. Reopen its song information.");
            return item;
        }
        throw new IOException(scanned ? "This track is no longer in the library." : "Refresh the library before saving a match.");
    }

    private static String rawTags(Track t, Library.Info info) {
        return Library.key(t.title()) + "\n" + Library.key(t.artist()) + "\n" + Library.key(t.album())
                + "\n" + Library.key(info.albumArtist()) + "\n" + t.duration();
    }

    private static boolean matches(JSONObject saved, Track raw, Library.Info info) throws JSONException {
        Library.Source source = info.source();
        long bytes = saved.getLong("bytes"), modified = saved.getLong("modified");
        if (bytes >= 0 && source.bytes() >= 0 && bytes != source.bytes()
                || modified > 0 && source.modifiedSeconds() > 0 && modified != source.modifiedSeconds()) return false;
        String uri = saved.getString("uri");
        if (uri.equals(raw.uri().toString()))
            return saved.getString("revision").equals(source.revision()) && saved.getString("rawTags").equals(rawTags(raw, info));
        // A SAF document can become indexed. Only bridge representations of the very same physical file.
        if (uri.startsWith("content://media/") && "media".equals(raw.uri().getAuthority())) return false;
        long length = saved.getLong("length");
        return source.key().startsWith("file:") && bytes >= 0 && bytes == source.bytes()
                && modified > 0 && modified == source.modifiedSeconds()
                && (length <= 0 || raw.duration() <= 0 || Math.abs(length - raw.duration()) <= 1000);
    }

    private static Item corrected(Track t, Library.Info original, JSONObject saved) throws JSONException {
        String id = saved.getString("id");
        if (id.isEmpty()) throw new JSONException("No recording ID");
        String artist = Library.credit(saved.optString("artist")), album = Library.albumName(saved.optString("album"));
        List<String> names = new ArrayList<>();
        JSONArray people = saved.getJSONArray("artists");
        for (int i = 0; i < people.length(); i++) {
            String name = Library.credit(people.getString(i));
            if (!name.isEmpty()) names.add(name);
        }
        if (artist.isEmpty() && !names.isEmpty()) artist = String.join("; ", names);
        if (names.isEmpty() && !artist.isEmpty()) names = Library.local(original.source(), artist, "", false).artists();
        String owner = album.isEmpty() ? "" : Library.credit(saved.optString("albumArtist"));
        Library.Info info = new Library.Info(original.source(), names, owner, false,
                id, album.isEmpty() ? "" : Library.clean(saved.optString("releaseGroup")));
        Track shown = new Track(t.uri(), Library.text(saved.optString("title"), t.title()),
                artist.isEmpty() ? "Unknown artist" : artist, album.isEmpty() ? "Unknown album" : album,
                t.duration() > 0 ? t.duration() : Math.max(0, saved.optLong("duration")));
        return new Item(t, original, shown, info, Math.max(0, saved.optLong("duration")));
    }
}
