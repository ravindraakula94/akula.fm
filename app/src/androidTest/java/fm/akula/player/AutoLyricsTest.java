package fm.akula.player;

import static org.junit.Assert.*;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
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
        assertTrue(CatalogHttp.allowed(new URL(AutoLyrics.searchAddress("Silent Orbit", "", null))));
    }

    @Test public void diagnoseOnlineReportsExactMatchAndOptionPreview() throws Exception {
        String lyrics = "\nLine one of the silent orbit\n\nLine two across the silver sky\nLine three drifting softly home\nLine four beyond the horizon";
        JSONObject hit = row("Silent Orbit", "Meadow", "Silicate", 207, lyrics).put("id", 42);
        AutoLyrics.Report report = AutoLyrics.diagnoseOnline(SONG, address -> {
            assertTrue(CatalogHttp.allowed(new URL(address)));
            return address.contains("/api/get") ? hit : new JSONArray();
        });
        assertEquals(AutoLyrics.STATUS_FOUND, report.status());
        assertFalse(report.failed());
        assertNotNull(report.text());
        assertEquals("LRCLIB", report.text().source());
        assertEquals(1, report.candidates().size());
        AutoLyrics.Option option = report.candidates().get(0);
        assertEquals("lrclib:42", option.id());
        assertTrue(option.note().contains("Exact length"));
        String preview = option.preview();
        assertTrue(preview.contains("Line one of the silent orbit"));
        assertTrue(preview.contains("Line three drifting softly home"));
        assertFalse(preview.contains("Line four beyond the horizon"));
        assertTrue(joined(report.log()).contains("/api/get"));
    }

    @Test public void diagnoseOnlineFlagsConflictingEqualDistanceCandidatesAsAmbiguous() throws Exception {
        JSONObject first = row("Silent Orbit", "Meadow", "Silicate", 207, "First competing version of the lyrics here").put("id", 101);
        JSONObject second = row("Silent Orbit", "Meadow", "Silicate", 207, "Second competing version with different words").put("id", 102);
        AutoLyrics.Report report = AutoLyrics.diagnoseOnline(SONG, address -> {
            if (address.contains("/api/get")) return null;
            return rows(first, second);
        });
        assertNull(report.text());
        assertEquals(AutoLyrics.STATUS_AMBIGUOUS, report.status());
        assertEquals(2, report.candidates().size());
        for (AutoLyrics.Option option : report.candidates()) {
            assertTrue(option.note().contains("Competing match"));
        }
        assertTrue(joined(report.log()).toLowerCase().contains("conflict"));
    }

    @Test public void diagnoseOnlineRetainsNearMissAlbumMismatchForManualSelection() throws Exception {
        JSONObject deluxe = row("Silent Orbit", "Meadow", "Silicate Deluxe Edition", 212,
                "Words from the deluxe edition release of Silent Orbit").put("id", 205);
        AutoLyrics.Report report = AutoLyrics.diagnoseOnline(SONG, address -> {
            if (address.contains("/api/get")) return null;
            return address.contains("album_name=") ? new JSONArray() : rows(deluxe);
        });
        assertNull(report.text());
        assertEquals(AutoLyrics.STATUS_NOT_FOUND, report.status());
        assertTrue(report.reason().toLowerCase().contains("album"));
        assertEquals(1, report.candidates().size());
        AutoLyrics.Option candidate = report.candidates().get(0);
        assertEquals("Silicate Deluxe Edition", candidate.albumName());
        assertTrue(candidate.note().contains("Different album"));
        assertTrue(candidate.note().contains("Off by 5s"));
        assertTrue(joined(report.log()).contains("album mismatch"));
    }

    @Test public void diagnoseOnlineLogsRejectionReasonsForInstrumentalTranslationAndUnsupportedScript() throws Exception {
        JSONObject instrumental = row("Silent Orbit", "Meadow", "Silicate", 207, "Instrumental track placeholder words")
                .put("instrumental", true);
        JSONObject translation = row("Silent Orbit", "Meadow", "Silicate", 207, "[English translation]\nTranslated lyrics line one")
                .put("isTranslation", true);
        JSONObject han = row("Silent Orbit", "Meadow", "Silicate", 207, "这是中文歌词用来测试不支持的文字系统");
        AutoLyrics.Report report = AutoLyrics.diagnoseOnline(SONG, address -> {
            if (address.contains("/api/get")) return null;
            return address.contains("album_name=") ? rows(instrumental, translation, han) : new JSONArray();
        });
        assertNull(report.text());
        assertEquals(AutoLyrics.STATUS_NOT_FOUND, report.status());
        assertTrue(report.candidates().isEmpty());
        String log = joined(report.log());
        assertTrue(log.contains("instrumental"));
        assertTrue(log.contains("translation"));
        assertTrue(log.contains("unsupported script"));
    }

    @Test public void diagnoseOnlineSkipsWhenMetadataIsMissing() throws Exception {
        Track missingAlbum = new Track(null, "Silent Orbit", "Meadow", "", 207000);
        List<String> calls = new ArrayList<>();
        AutoLyrics.Report report = AutoLyrics.diagnoseOnline(missingAlbum, address -> {
            calls.add(address);
            return null;
        });
        assertNull(report.text());
        assertEquals(AutoLyrics.STATUS_SKIPPED, report.status());
        assertTrue(calls.isEmpty());
        assertTrue(report.candidates().isEmpty());
        assertTrue(report.reason().toLowerCase().contains("album"));
    }

    @Test public void diagnoseOnlineCapturesNetworkErrors() throws Exception {
        AutoLyrics.Report report = AutoLyrics.diagnoseOnline(SONG, address -> {
            throw new IOException("lrclib.net returned HTTP 503.");
        });
        assertNull(report.text());
        assertEquals(AutoLyrics.STATUS_ERROR, report.status());
        assertTrue(report.failed());
        assertTrue(report.reason().contains("HTTP 503"));
        assertTrue(joined(report.log()).contains("HTTP 503"));
    }

    @Test public void relaxedSearchReturnsNearMatchesFiltersInvalidRowsAndRespectsAllowList() throws Exception {
        List<String> requested = new ArrayList<>();
        JSONObject diffAlbum = row("Silent Orbit", "Meadow", "Silicate (Bonus Disc)", 207,
                "Words from the bonus disc version of Silent Orbit").put("id", 301);
        JSONObject diffTitle = row("Silent Orbit (Acoustic)", "Meadow", "Live Sessions", 215,
                "Acoustic live lyrics for Silent Orbit tonight").put("id", 302);
        JSONObject duplicate = row("Silent Orbit", "Meadow", "Another Compilation", 207,
                "Words from the bonus disc version of Silent Orbit").put("id", 303);
        JSONObject instrumental = row("Silent Orbit", "Meadow", "Silicate", 207, "Instrumental words").put("instrumental", true);
        JSONObject translation = row("Silent Orbit", "Meadow", "Silicate", 207,
                "English translation: translated words here");
        JSONObject markup = row("Silent Orbit", "Meadow", "Silicate", 207, "<div>Not real lyrics markup here</div>");
        JSONObject han = row("Silent Orbit", "Meadow", "Silicate", 207, "这是中文歌词测试应该被过滤掉");

        List<AutoLyrics.Option> results = AutoLyrics.search("Silent Orbit", "Meadow", "Silicate", 207000, address -> {
            requested.add(address);
            assertTrue(CatalogHttp.allowed(new URL(address)));
            if (address.contains("album_name=")) return rows(instrumental, translation, markup, han);
            return rows(diffTitle, diffAlbum, duplicate);
        });

        assertEquals(2, requested.size());
        assertEquals(2, results.size());
        // Exact-title match should rank ahead of different-title match, and duplicate body should be collapsed.
        assertEquals("lrclib:301", results.get(0).id());
        assertTrue(results.get(0).note().contains("Different album"));
        assertTrue(results.get(0).note().contains("Exact length"));
        assertEquals("lrclib:302", results.get(1).id());
        assertTrue(results.get(1).note().contains("Different title"));
        assertTrue(results.get(1).note().contains("Off by 8s"));
    }

    @Test public void relaxedSearchWorksWithoutArtistAndRespectsAllowList() throws Exception {
        List<String> requested = new ArrayList<>();
        JSONObject match = row("Silent Orbit", "Meadow", "Silicate", 207,
                "Synced lyrics returned when searching by title only");
        List<AutoLyrics.Option> results = AutoLyrics.search("Silent Orbit", "", "", 207000, address -> {
            requested.add(address);
            assertTrue(CatalogHttp.allowed(new URL(address)));
            return rows(match);
        });
        assertEquals(1, requested.size());
        assertFalse(requested.get(0).contains("artist_name="));
        assertFalse(requested.get(0).contains("album_name="));
        assertEquals(1, results.size());
        assertEquals("Synced lyrics returned when searching by title only", results.get(0).text().body());
    }

    private static JSONObject row(String artist, double seconds, String words) throws JSONException {
        return row("Silent Orbit", artist, "Silicate", seconds, words);
    }

    private static JSONObject row(String title, String artist, String album, double seconds, String words) throws JSONException {
        return new JSONObject().put("trackName", title).put("artistName", artist).put("albumName", album)
                .put("duration", seconds).put("plainLyrics", words);
    }

    private static JSONArray rows(JSONObject... rows) {
        JSONArray out = new JSONArray();
        for (JSONObject row : rows) out.put(row);
        return out;
    }

    private static String joined(List<String> lines) {
        return String.join("\n", lines);
    }
}
