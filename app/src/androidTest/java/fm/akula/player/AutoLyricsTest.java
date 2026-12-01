package fm.akula.player;

import static org.junit.Assert.*;
import java.net.URL;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class AutoLyricsTest {
    private static final Track SONG = new Track(null, "Silent Orbit", "Meadow", "Silicate", 207000);

    @Test public void prefersTheSameLengthButFallsBackToAnotherEditOfTheSameSong() throws Exception {
        JSONObject album = row("Meadow", 177, "Words from the album edit of this song");
        assertEquals("Words from the album edit of this song", AutoLyrics.select(SONG, rows(album)).body());
        JSONObject video = row("Meadow", 206, "Words from the video edit of this song");
        assertEquals("Words from the video edit of this song", AutoLyrics.select(SONG, rows(album, video)).body());
        assertNull(AutoLyrics.select(SONG, rows(row("Other Artist", 207, "Words from a different artist entirely"))));
    }

    @Test public void acceptsWordsWhoseCreditNamesTheSingersDifferently() throws Exception {
        Track film = new Track(null, "Silent Orbit", "Ari, Bex, Cato & Dov", "Silicate", 207000);
        assertEquals("Words for the full cast", AutoLyrics.select(film,
                rows(row("Ari, Bex, Cato Shah, Dov Pillai", 207, "Words for the full cast"))).body());
        assertEquals("Words for the lead singer", AutoLyrics.select(film, rows(row("Ari", 207, "Words for the lead singer"))).body());
        assertNull(AutoLyrics.select(film, rows(row("Cato Shah", 207, "Words with no singer in common"))));
    }

    @Test public void requestsOnlyLrclibAddressesTheNetworkPolicyAllows() throws Exception {
        assertTrue(CatalogHttp.allowed(new URL(AutoLyrics.exactAddress(SONG, true))));
        assertTrue(CatalogHttp.allowed(new URL(AutoLyrics.searchAddress("Silent Orbit", "Meadow", "Silicate"))));
    }

    private static JSONObject row(String artist, double seconds, String words) throws JSONException {
        return new JSONObject().put("trackName", "Silent Orbit").put("artistName", artist).put("albumName", "Silicate")
                .put("duration", seconds).put("plainLyrics", words);
    }

    private static JSONArray rows(JSONObject... rows) {
        JSONArray out = new JSONArray();
        for (JSONObject row : rows) out.put(row);
        return out;
    }
}
