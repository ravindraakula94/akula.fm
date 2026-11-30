package fm.akula.player;

import static org.junit.Assert.*;
import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class MusicBrainzTest {
    private static final String FIRST = "10000000-0000-4000-8000-000000000001";
    private static final String SECOND = "10000000-0000-4000-8000-000000000002";
    private static final String GROUP_A = "20000000-0000-4000-8000-000000000001";
    private static final String GROUP_B = "20000000-0000-4000-8000-000000000002";
    private static final String GROUP_C = "20000000-0000-4000-8000-000000000003";
    private static final String GROUP_D = "20000000-0000-4000-8000-000000000004";
    private static final String PERFORMANCE = "a3005666-a872-32c3-ad06-98af558e99b0";
    private static final String LYRICS = "e38e65aa-75e0-42ba-ace0-072aeb91a538";

    @Test public void quotesSearchTerms() {
        assertEquals("recording:\"A \\\"OR\\\" \\\\ B\\*\" AND artist:\"C \\& D\"",
                MusicBrainz.searchQuery(" A \"OR\" \\ B* ", "C & D"));
        assertEquals("recording:\"Solo\"", MusicBrainz.searchQuery("Solo", " "));
        assertEquals("artist:\"Solo\"", MusicBrainz.searchQuery(null, "Solo"));
    }

    @Test public void preservesCreditJoinPhrases() throws Exception {
        JSONObject data = new JSONObject("""
                {"recordings":[{"id":"10000000-0000-4000-8000-000000000001","title":"Test song","length":125000,
                 "artist-credit":[{"name":"A & B","artist":{"name":"Canonical name"},"joinphrase":" (feat. "},
                                  {"artist":{"name":"C"},"joinphrase":")"}],
                 "releases":[{"title":"Test album","artist-credit":[{"name":"Various Artists"}]}]}]}
                """);
        MusicBrainz.Match row = MusicBrainz.parseMatches(data).get(0);
        assertEquals("A & B (feat. C)", row.artist());
        assertEquals(Arrays.asList("A & B", "C"), row.artists());
        assertEquals("Various Artists", row.albumArtist());
        assertEquals(125000L, row.durationMs());
    }

    @Test public void keepsSameTitledRecordingsAndGroups() throws Exception {
        JSONArray editions = new JSONArray()
                .put(release("Unofficial edition", GROUP_A, "Bootleg", "1997", false))
                .put(release("Anthology", GROUP_C, "Official", "1998", true))
                .put(release("Same album", GROUP_B, "Official", "2005", false))
                .put(release("Same album", GROUP_A, "Official", "2000", false))
                .put(release("Same album", GROUP_A, "Official", "2001", false))
                .put(release("Bootleg", GROUP_D, "Bootleg", "1996", false));
        JSONArray records = new JSONArray().put(recording(FIRST, 100, editions))
                .put(recording("bad/id", 100, editions))
                .put(recording(SECOND, 98, new JSONArray().put(release("Same album", GROUP_A, "Official", "2000", false))));
        List<MusicBrainz.Match> rows = MusicBrainz.parseMatches(new JSONObject().put("recordings", records));
        assertEquals(4, rows.size());
        assertEquals("Same album", rows.get(0).album());
        assertEquals(FIRST, rows.get(0).recordingId());
        assertEquals(GROUP_A, rows.get(0).releaseGroupId());
        assertEquals(GROUP_B, rows.get(1).releaseGroupId());
        assertEquals(GROUP_C, rows.get(2).releaseGroupId());
        assertEquals(SECOND, rows.get(3).recordingId());
        assertEquals(GROUP_A, rows.get(3).releaseGroupId());
    }

    @Test public void returnsOnlyCuratedWorkLyrics() throws Exception {
        String valid = "https://lyrics.example/work";
        JSONArray links = new JSONArray().put(url(LYRICS, valid)).put(url(LYRICS, valid))
                .put(url(FIRST, "https://lyrics.example/mislabeled"))
                .put(url(LYRICS, "http://lyrics.example/cleartext"))
                .put(url(LYRICS, "https://name@lyrics.example/userinfo"))
                .put(url(LYRICS, "https://lyrics.example/bad path"))
                .put(url(LYRICS, "https://lyrics.example/ended").put("ended", true));
        JSONArray relations = new JSONArray().put(url(LYRICS, "https://lyrics.example/recording"))
                .put(work(SECOND, new JSONArray().put(url(LYRICS, "https://lyrics.example/unperformed"))))
                .put(work(PERFORMANCE, links));
        assertEquals(Collections.singletonList(Uri.parse(valid)),
                MusicBrainz.parseLyricsLinks(new JSONObject().put("id", FIRST).put("relations", relations)));
    }

    private static JSONObject recording(String id, int score, JSONArray releases) throws JSONException {
        return new JSONObject().put("id", id).put("score", score).put("title", "Same song").put("releases", releases);
    }

    private static JSONObject release(String title, String groupId, String status, String date, boolean compilation)
            throws JSONException {
        JSONObject group = new JSONObject().put("id", groupId).put("primary-type", "Album");
        if (compilation) group.put("secondary-types", new JSONArray().put("Compilation"));
        return new JSONObject().put("title", title).put("status", status).put("date", date).put("release-group", group);
    }

    private static JSONObject url(String typeId, String resource) throws JSONException {
        return new JSONObject().put("type-id", typeId).put("type", "lyrics").put("target-type", "url")
                .put("url", new JSONObject().put("resource", resource));
    }

    private static JSONObject work(String typeId, JSONArray links) throws JSONException {
        return new JSONObject().put("type-id", typeId).put("target-type", "work")
                .put("work", new JSONObject().put("id", "30000000-0000-4000-8000-000000000001").put("relations", links));
    }
}
