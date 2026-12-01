package fm.akula.player;

import static org.junit.Assert.*;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class RecordingMatcherTest {
    private static final String OST = " (Original Motion Pictures Soundtrack)";

    @Test public void choosesOriginalFilmLanguageAndVerifiedSingersNotSingleComposerOrUploader() throws Exception {
        JSONObject album = song(75, 12, "Monsoon Arc", "North & West & Kaia Vël", "Ember Gate" + OST, 213700)
                .put("collectionArtistName", "Talon Dee").put("primaryGenreName", "Telugu");
        JSONObject single = song(40, 12, "Monsoon Arc (From \"Ember Gate\")", "North & West, Kaia Vël & Talon Dee",
                "Monsoon Arc (From \"Ember Gate\") - Single", 213700);
        JSONObject hits = song(41, 12, "Monsoon Arc (From \"Ember Gate\")", "North & West & Kaia Vël",
                "Summer Superhits", 213700).put("collectionArtistName", "Various Artists");
        JSONObject dub = song(42, 33, "Monsoon Arc", "Else", "Ember Gate" + OST, 213700)
                .put("collectionArtistName", "Talon Dee").put("primaryGenreName", "Tamil");
        JSONObject otherFilm = song(43, 21, "Monsoon Arc", "Kaia Vël", "Other Film" + OST, 213700)
                .put("collectionArtistName", "Else").put("primaryGenreName", "Telugu");
        Track file = new Track(null, "01 - Monsoon_Arc Full Video Song (Telugu) | Ember Gate Songs.m4a",
                "Royal Upload Channel", "", 214000);
        for (boolean reverse : new boolean[]{true, false}) {
            Fixture f = new Fixture(single, hits, dub, otherFilm, album);
            if (reverse) Collections.reverse(f.songs);
            f.directory.add(artist(12, "North & West"));
            f.directory.add(artist(21, "Kaia Vël"));
            RecordingMatcher.Match m = identify(file, null, f);
            assertNotNull(m);
            assertEquals("itunes:75", m.recordingId());
            assertEquals("Ember Gate", m.album());
            assertEquals("Talon Dee", m.albumArtist());
            assertEquals("North & West & Kaia Vël", m.artist());
            assertEquals(Arrays.asList("North & West", "Kaia Vël"), m.artists());
            assertEquals(213700, m.durationMs());
            assertEquals(Arrays.asList("monsoon arc", "id:12", "kaia vël"), f.queries);
        }
    }

    @Test public void competingRecordingsNeedIndependentEvidenceRegardlessOfReleaseOrder() throws Exception {
        JSONObject a = song(1, 21, "Signal Lake", "Amber", "Sunlines", 201000);
        JSONObject b = song(2, 22, "Signal Lake", "Grey", "Signal Lake - Single", 201400);
        assertNull(identify(track("Signal Lake", "", "", 201150), null, new Fixture(a, b)));
        assertNull(identify(track("Signal Lake", "", "", 201150), null, new Fixture(b, a)));
        assertNull(identify(track("Signal Lake", "", "", 0), null, new Fixture(a)));
        assertNull(identify(track("Signal Lake", "Amber", "", 20000), null, new Fixture(a)));
        assertEquals("itunes:2", identify(track("Signal Lake", "Grey", "", 201150), null, new Fixture(a, b)).recordingId());
        b.put("trackTimeMillis", 302000);
        assertNull(identify(track("Signal Lake", "Grey", "", 201150), null, new Fixture(a, b)));
    }

    @Test public void groupsEquivalentEditionsButDoesNotGuessBetweenOriginalAlbums() throws Exception {
        JSONObject album = song(25, 3, "Grey Harbor", "Iona", "Linden", 182500);
        JSONObject duplicate = song(23, 3, "Grey Harbor", "Iona", "Linden", 182500);
        JSONObject deluxe = song(21, 3, "Grey Harbor", "Iona", "Linden (Deluxe)", 182500);
        JSONObject hits = song(20, 3, "Grey Harbor", "Iona", "The Essential Hits", 182500);
        JSONObject single = song(19, 3, "Grey Harbor", "Iona", "Grey Harbor - Single", 182500);
        Track file = track("Grey Harbor", "", "", 182400);
        Fixture releases = new Fixture(single, hits, deluxe, album, duplicate);
        RecordingMatcher.Match m = identify(file, null, releases);
        assertEquals("itunes:23", m.recordingId());
        assertEquals("Linden", m.album());
        releases.songs.add(song(30, 3, "Grey Harbor", "Iona", "Second Album", 182500));
        assertNull(identify(file, null, releases));
        assertEquals("Linden", identify(track("Grey Harbor", "", "Linden", 182400), null, releases).album());
        assertNull(identify(file, null, new Fixture(hits)));
        RecordingMatcher.Match fromFilm = identify(file, null, new Fixture(song(32, 3, "Grey Harbor (From \"A Film\")",
                "Iona", "Grey Harbor (From \"A Film\") - Single", 182500)));
        assertEquals("itunes:32", fromFilm.recordingId());
        assertEquals("A Film", fromFilm.album());
        Fixture film = new Fixture(song(33, 9, "Grey Harbor (From \"A Film\")", "Iona & Score",
                "Grey Harbor (From \"A Film\") - Single", 182500), song(34, 3, "Grey Harbor", "Iona", "A Film" + OST, 183900));
        assertEquals("itunes:34", identify(file, null, film).recordingId());
    }

    @Test public void preciseDurationSeparatesMoreDistantNamesakesButNotCloseRivalRecordings() throws Exception {
        Track bare = track("Turquoise", "", "", 204100);
        Fixture f = new Fixture(song(40, 4, "Turquoise", "Cobalt", "Islands (Extended Edition)", 204080),
                song(41, 5, "Turquoise", "Halo", "Halo - EP", 209250),
                song(42, 6, "Turquoise", "Fir", "Lines", 200700),
                song(43, 4, "Turquoise (feat. River)", "Cobalt", "Islands", 205600),
                song(44, 4, "Turquoise", "Cobalt", "Islands", 204080));
        assertEquals("itunes:44", identify(bare, null, f).recordingId());
        f.songs.add(song(45, 7, "Turquoise", "Drift", "Drift", 205300));
        assertNull(identify(bare, null, f));
        assertEquals("itunes:44", identify(track("Turquoise", "Cobalt", "Islands", 204100), null, f).recordingId());
    }

    @Test public void distinguishesNamedVersionsAndAuthoritativeFeaturedCredits() throws Exception {
        JSONObject plain = song(91, 4, "Paper Tide", "Far Shore", "Basalt", 185000);
        JSONObject first = song(92, 4, "Paper Tide (Tern Remix)", "Far Shore", "Basalt", 185100);
        JSONObject other = song(93, 4, "Paper Tide (Wren Remix)", "Far Shore", "Basalt", 185200);
        JSONObject feat = song(94, 4, "Paper Tide (feat. Luïsa)", "Far Shore", "Basalt", 185300);
        JSONObject live = song(95, 4, "Paper Tide", "Far Shore", "Live at the Mill", 185010);
        Fixture f = new Fixture(first, other, feat, live, plain);
        f.directory.add(artist(71, "Luïsa"));
        assertEquals("itunes:91", identify(track("Paper Tide", "", "", 185000), null, f).recordingId());
        assertEquals("itunes:93", identify(track("Paper Tide (Wren Remix)", "", "", 185000), null, f).recordingId());
        assertNull(identify(track("Paper Tide (Remix)", "", "", 185000), null, f));
        RecordingMatcher.Match m = identify(track("Paper Tide (feat. Luïsa)", "", "", 185000), null, f);
        assertEquals("itunes:94", m.recordingId());
        assertEquals("Far Shore feat. Luïsa", m.artist());
        assertEquals(Arrays.asList("Far Shore", "Luïsa"), m.artists());
        f.directory.clear();
        m = identify(track("Paper Tide (feat. Luïsa)", "", "", 185000), null, f);
        assertEquals("itunes:94", m.recordingId());
        assertEquals("An unverified featured artist is not credited", "Far Shore", m.artist());
        assertEquals(Collections.singletonList("Far Shore"), m.artists());
    }

    @Test public void neverSplitsAGroupOrAssignsAnUnverifiedCollaborator() throws Exception {
        JSONObject group = song(61, 6, "Chrome Lark", "Glass, Tin & Clay", "Woodland", 179100);
        Fixture f = new Fixture(group);
        f.directory.add(artist(6, "Glass, Tin & Clay"));
        assertEquals(Collections.singletonList("Glass, Tin & Clay"),
                identify(track("Chrome Lark", "", "", 179100), null, f).artists());
        group.put("artistName", "Glass, Tin & Clay & Unlisted");
        RecordingMatcher.Match m = identify(track("Chrome Lark", "", "", 179100), null, f);
        assertEquals("itunes:61", m.recordingId());
        assertEquals("Glass, Tin & Clay & Unlisted", m.artist());
        assertEquals(Collections.singletonList("Glass, Tin & Clay"), m.artists());
    }

    @Test public void keepsAFilmSongWhoseCreditNamesMoreSingersThanCanBeVerified() throws Exception {
        String singers = "Ari, Bex, Cato, Dov, Eir, Fen & Gil";
        Fixture f = new Fixture(song(181, 81, "Moon Dance", singers, "Tidewater" + OST, 265000));
        f.directory.add(artist(81, "Ari"));
        // The title names the film, its actors and its composer, but none of the singers.
        Track video = track("Lyrical: Moon Dance | Tidewater | Kian Ross, Lia Moor | Oskar Vale", "", "", 282000);
        RecordingMatcher.Match m = identify(video, null, f);
        assertEquals("itunes:181", m.recordingId());
        assertEquals(singers, m.artist());
        assertEquals(Collections.singletonList("Ari"), m.artists());
        assertEquals(Arrays.asList("moon dance", "id:81"), f.queries);
        f.directory.clear();
        assertEquals("Without a lead artist the credit stays whole", Collections.singletonList(singers),
                identify(video, null, f).artists());
    }

    @Test public void acceptsFilmAlbumCreditsThatAlsoNameTheComposer() throws Exception {
        JSONObject film = song(62, 7, "Chrome Lark", "Aster & Miro", "After Rain" + OST, 179100)
                .put("collectionArtistName", "Miro & Leda");
        Fixture f = new Fixture(film);
        f.directory.add(artist(7, "Aster"));
        f.directory.add(artist(8, "Miro"));
        RecordingMatcher.Match m = identify(track("Chrome Lark", "", "", 179100), null, f);
        assertEquals("itunes:62", m.recordingId());
        assertEquals(Arrays.asList("Aster", "Miro"), m.artists());
        assertEquals("Miro & Leda", m.albumArtist());
        film.remove("collectionArtistName");
        assertEquals("itunes:62", identify(track("Chrome Lark", "", "", 179100), null, f).recordingId());
        film.put("trackCount", 1);
        assertEquals("itunes:62", identify(track("Chrome Lark", "", "", 179100), null, f).recordingId());
    }

    @Test public void allowsAMinuteOfIntroOrOutroOnlyWithAnArtistOrAlbumClue() throws Exception {
        Fixture f = new Fixture(song(76, 80, "Silent Orbit", "Meadow", "Silicate", 177000));
        assertEquals("itunes:76", identify(track("Meadow - Silent Orbit (Official Video)", "", "", 236000), null, f).recordingId());
        assertNull(identify(track("Meadow - Silent Orbit (Official Video)", "", "", 238000), null, f));
        assertEquals("itunes:76", identify(track("Meadow - Silent Orbit", "", "", 207000), null, f).recordingId());
        assertNull(identify(track("Silent Orbit", "", "", 207000), null, f));
    }

    @Test public void readsTheSongOutOfUploadLabelsAndQuotesButKeepsRealTitleWords() throws Exception {
        Fixture f = new Fixture(song(101, 31, "Dynamite", "BTS", "BE", 199100));
        assertEquals("itunes:101", identify(track("BTS (방탄소년단) 'Dynamite' Official MV", "", "", 224000), null, f).recordingId());
        assertEquals(Collections.singletonList("dynamite bts"), f.queries);
        assertNull(identify(track("'Dynamite' Official MV", "", "", 224000), null, f));
        f = new Fixture(song(102, 32, "Velvet Rain", "Sona", "Monsoon" + OST, 241000),
                song(103, 33, "The Winter Song", "Ash", "Frost", 190000), song(104, 34, "The Winter", "Elm", "Thaw", 190000));
        assertEquals("itunes:102", identify(track("Velvet Rain with Lyrics | Monsoon", "", "", 241500), null, f).recordingId());
        assertEquals("itunes:102", identify(track("Velvet Rain (Official MV) (Prod. by Kade)", "", "", 241500), null, f).recordingId());
        assertEquals("itunes:103", identify(track("The Winter Song", "", "", 190000), null, f).recordingId());
        f = new Fixture(song(105, 35, "Slow Tide", "Lumo & Kade", "Harbor", 229400));
        f.directory.add(artist(35, "Lumo"));
        f.directory.add(artist(36, "Kade"));
        assertEquals("itunes:105", identify(track("Lumo - Slow Tide ft. Kade", "", "", 282000), null, f).recordingId());
    }

    @Test public void matchesSoundtrackTitlesThatAddTheFilmOrASecondHook() throws Exception {
        JSONObject ost = song(121, 51, "Desert Bell - Halo Night", "Ravi & Dhanu", "Mirage" + OST, 280000);
        JSONObject single = song(122, 52, "Desert Bell - Halo Night (From \"Mirage\")", "Ravi, Dhanu & Kiran",
                "Desert Bell - Halo Night (From \"Mirage\") - Single", 280000).put("trackCount", 1);
        Fixture f = new Fixture(single, ost);
        f.directory.add(artist(51, "Ravi"));
        f.directory.add(artist(53, "Dhanu"));
        RecordingMatcher.Match m = identify(track("Desert Bell Video | Mirage | Dhanu", "", "", 300000), null, f);
        assertEquals("itunes:121", m.recordingId());
        assertEquals("Mirage", m.album());
        assertEquals("itunes:121", identify(track("Mirage Desert Bell", "", "", 281000), null, f).recordingId());
        JSONObject hindi = song(123, 54, "Saffron Sky", "Arjun", "Rangrez" + OST, 200000).put("primaryGenreName", "Bollywood");
        assertEquals("itunes:123", identify(track("Saffron Sky (Hindi) | Rangrez", "", "", 200500), null,
                new Fixture(hindi)).recordingId());
    }

    @Test public void prefersTheEarliestReleaseOfOneRecordingOnlyWhenAppleDatesIt() throws Exception {
        JSONObject first = song(111, 41, "Lantern Road", "Maren", "Northbound", 233700)
                .put("releaseDate", "2017-01-06T08:00:00Z").put("collectionId", 900);
        JSONObject later = song(110, 41, "Lantern Road", "Maren", "Second Pressing", 233700)
                .put("releaseDate", "2017-01-06T12:00:00Z").put("collectionId", 800);
        Track file = track("Lantern Road", "", "", 233000);
        assertEquals("itunes:111", identify(file, null, new Fixture(later, first)).recordingId());
        first.put("releaseDate", "2017-01-06T12:00:00Z");
        assertEquals("itunes:110", identify(file, null, new Fixture(later, first)).recordingId());
        later.remove("collectionId");
        assertNull(identify(file, null, new Fixture(later, first)));
    }

    @Test public void treatsFullerOrShorterAppleCreditsOfOneRecordingAsOneSong() throws Exception {
        JSONObject album = song(141, 71, "Moon Ferry", "Oru & Pela", "Tidewater" + OST, 250000)
                .put("collectionArtistName", "Oru & Quill").put("collectionId", 500);
        JSONObject ep = song(142, 71, "Moon Ferry", "Oru, Pela & Quill", "Tidewater" + OST + " - EP", 250000)
                .put("collectionArtistName", "Oru").put("collectionId", 700);
        Fixture f = new Fixture(ep, album);
        f.directory.add(artist(71, "Oru"));
        f.directory.add(artist(72, "Pela"));
        assertEquals("itunes:141", identify(track("Moon Ferry - Full Audio | Tidewater | Pela", "", "", 262000), null, f).recordingId());

        // The same single again under one of its singers, listed with a lower track ID on the same day.
        JSONObject again = song(161, 83, "Gold Lane", "Cato", "Gold Lane - Single", 254413)
                .put("releaseDate", "2020-09-18T12:00:00Z").put("collectionId", 1600);
        JSONObject full = song(162, 81, "Gold Lane", "Ari, Bex, Cato & Dov", "Gold Lane - Single", 254400)
                .put("releaseDate", "2020-09-18T12:00:00Z").put("collectionId", 1500);
        f = new Fixture(again, full);
        f.directory.add(artist(81, "Ari"));
        f.directory.add(artist(82, "Bex"));
        f.directory.add(artist(83, "Cato"));
        f.directory.add(artist(84, "Dov"));
        Track video = track("GOLD LANE - ARI | CATO | DOV (Official Music Video)", "", "", 268000);
        RecordingMatcher.Match m = identify(video, null, f);
        assertEquals("itunes:162", m.recordingId());
        assertEquals("Ari, Bex, Cato & Dov", m.artist());
        assertEquals(Arrays.asList("Ari", "Bex", "Cato", "Dov"), m.artists());
        f.directory.add(artist(85, "Cato & Dov"));
        m = identify(video, null, f);
        assertEquals("itunes:162", m.recordingId());
        assertEquals("Ari, Bex, Cato & Dov", m.artist());
        assertEquals("A duo at the end of the credit is not split into members", Collections.singletonList("Ari"), m.artists());
        f.directory.remove(f.directory.size() - 1);
        again.put("releaseDate", "2021-01-01T00:00:00Z");
        assertNull(identify(video, null, f));
    }

    @Test public void acceptsATitleThatRunsOnIntoTheLyricOnlyWithTwoConfirmations() throws Exception {
        Fixture f = new Fixture(song(171, 91, "Rain Letter", "Ivo Saar", "Paper Moon" + OST, 219000));
        // An official lyric video: film and singer named, with an 18 s intro.
        assertEquals("itunes:171", identify(track("Lyrical: Rain Letter Zindagi | Paper Moon | Ivo Saar", "", "", 237000),
                null, f).recordingId());
        assertEquals(Collections.singletonList("rain letter zindagi"), f.queries);
        assertEquals("itunes:171", identify(track("Rain Letter Zindagi | Ivo Saar", "", "", 220000), null, f).recordingId());
        assertNull("The singer alone", identify(track("Rain Letter Zindagi | Ivo Saar", "", "", 237000), null, f));
        assertNull("The length alone", identify(track("Rain Letter Zindagi", "", "", 219000), null, f));
        assertNull(identify(track("Rain Letter Sad Version | Paper Moon | Ivo Saar", "", "", 237000), null, f));
        assertNull(identify(track("Rain Letter 2 | Paper Moon | Ivo Saar", "", "", 237000), null, f));
        f = new Fixture(song(172, 91, "Rain", "Ivo Saar", "Paper Moon" + OST, 219000));
        assertNull("A one-word name", identify(track("Rain Letter Zindagi | Paper Moon | Ivo Saar", "", "", 237000), null, f));
    }

    @Test public void usesOnlyACorroboratingBasenameAndNeverQueriesPathsOrLinks() throws Exception {
        Library.Info hints = new Library.Info(new Library.Source(
                "file:primary:Private Family/Uploads/Meadow - Silent Orbit (Official Video) [a1b2c3d4e5f].m4a",
                100, 1, ""), Collections.emptyList(), "", false, "", "");
        Fixture f = new Fixture(song(76, 80, "Silent Orbit", "Meadow", "Silicate", 177000));
        assertEquals("itunes:76", identify(track("Track 02", "", "", 177000), hints, f).recordingId());
        assertEquals(Collections.singletonList("meadow silent orbit"), f.queries);
        f.queries.clear();
        assertNull(identify(track("Different Song", "", "", 177000), hints, f));
        assertEquals(Collections.singletonList("different song"), f.queries);
        f.queries.clear();
        assertNull(identify(track("https://private.example/audio/secret.m4a", "", "", 177000), null, f));
        assertNull(identify(track("content%3A%2F%2Fprivate%2Fsecret", "", "", 177000), null, f));
        assertTrue(f.queries.isEmpty());
    }

    @Test public void shortLocalTagsAndSelfTitledReleasesAreNotIndependentTitleEvidence() throws Exception {
        Fixture f = new Fixture(song(82, 9, "So", "Cedar", "So - Single", 80000));
        assertNull(identify(track("So", "", "So", 80000), null, f));
        assertEquals("itunes:82", identify(track("So", "Cedar", "", 80000), null, f).recordingId());
        assertNull(identify(track("So", "Cedar", "", 0), null, f));
        f = new Fixture(song(83, 9, "Cedar", "Cedar", "Cedar", 0));
        assertNull(identify(track("Cedar", "Cedar", "Cedar", 0), null, f));
        f = new Fixture(song(84, 9, "Video Games", "Cedar", "August", 170000),
                song(85, 10, "Games", "Lime", "July", 170000));
        assertEquals("itunes:84", identify(track("Video Games", "", "", 170000), null, f).recordingId());
        assertEquals("video games", f.queries.get(0));
    }

    @Test public void emptyResultsAreUnresolvedButTransportAndProtocolFailuresPropagate() throws Exception {
        Track track = track("Scarlet Strand", "", "", 178000);
        assertNull(identify(track, null, new Fixture()));
        try {
            RecordingMatcher.identify(track, null, url -> { throw new IOException("offline"); });
            fail();
        } catch (IOException expected) { assertEquals("offline", expected.getMessage()); }
        try {
            RecordingMatcher.identify(track, null, url -> new JSONObject());
            fail();
        } catch (IOException expected) { assertTrue(expected.getMessage().contains("catalogue")); }
        try {
            RecordingMatcher.identify(track, null, url -> { throw new InterruptedException("cancelled"); });
            fail();
        } catch (InterruptedException expected) { assertEquals("cancelled", expected.getMessage()); }
    }

    @Test public void diagnosesConfirmedAmbiguousUnmatchedAndFailedLookups() throws Exception {
        JSONObject a = song(201, 21, "Signal Lake", "Amber", "Sunlines", 201000)
                .put("artworkUrl100", "https://is1-ssl.mzstatic.com/image/thumb/a.jpg");
        JSONObject b = song(202, 22, "Signal Lake", "Grey", "Signal Lake - Single", 201400);

        RecordingMatcher.Report confirmed = RecordingMatcher.diagnose(track("Signal Lake", "Amber", "", 201050), null, new Fixture(a, b));
        assertEquals(RecordingMatcher.STATUS_MATCHED, confirmed.status());
        assertNotNull(confirmed.match());
        assertEquals("itunes:201", confirmed.match().recordingId());
        assertEquals(Collections.singletonList("signal lake"), confirmed.queries());
        assertFalse(confirmed.log().isEmpty());
        assertFalse(confirmed.candidates().isEmpty());
        assertEquals(201L, confirmed.candidates().get(0).trackId());
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/a.jpg", confirmed.candidates().get(0).artworkUrl());

        RecordingMatcher.Report ambiguous = RecordingMatcher.diagnose(track("Signal Lake", "", "", 201150), null, new Fixture(a, b));
        assertEquals(RecordingMatcher.STATUS_AMBIGUOUS, ambiguous.status());
        assertNull(ambiguous.match());
        assertTrue(ambiguous.reason().toLowerCase().contains("close"));
        assertEquals(2, ambiguous.candidates().size());

        RecordingMatcher.Report needsClue = RecordingMatcher.diagnose(track("Signal Lake", "", "", 0), null, new Fixture(a));
        assertEquals(RecordingMatcher.STATUS_NO_MATCH, needsClue.status());
        assertNull(needsClue.match());
        assertTrue(needsClue.reason().toLowerCase().contains("clue"));
        assertEquals(1, needsClue.candidates().size());

        RecordingMatcher.Report badLength = RecordingMatcher.diagnose(track("Signal Lake", "", "", 260000), null, new Fixture(a));
        assertEquals(RecordingMatcher.STATUS_NO_MATCH, badLength.status());
        assertNull(badLength.match());
        assertTrue(badLength.reason().toLowerCase().contains("duration"));
        assertEquals(1, badLength.candidates().size());

        RecordingMatcher.Report error = RecordingMatcher.diagnose(track("Signal Lake", "", "", 201000), null,
                url -> { throw new IOException("offline"); });
        assertEquals(RecordingMatcher.STATUS_ERROR, error.status());
        assertNull(error.match());
        assertEquals("offline", error.reason());
        assertEquals(Collections.singletonList("signal lake"), error.queries());
        assertTrue(error.log().stream().anyMatch(line -> line.contains("offline")));
    }

    @Test public void searchesCatalogAndResolvesCandidateCreditsWithFallback() throws Exception {
        JSONObject compilation = song(301, 41, "Monsoon Arc", "North & West & Kaia", "Summer Superhits", 213000)
                .put("collectionArtistName", "Various Artists")
                .put("artworkUrl100", "https://is1-ssl.mzstatic.com/image/thumb/comp.jpg");
        JSONObject duplicate = song(301, 41, "Monsoon Arc", "North & West & Kaia", "Summer Superhits", 213000);
        JSONObject soundtrack = song(302, 42, "Desert Bell", "Ravi & Dhanu", "Mirage" + OST, 280000)
                .put("collectionArtistName", "Score Team");
        Fixture f = new Fixture(compilation, duplicate, soundtrack);
        f.directory.add(artist(42, "Ravi"));
        f.directory.add(artist(43, "Dhanu"));

        List<RecordingMatcher.Candidate> found = RecordingMatcher.search("Monsoon", f);
        assertEquals(2, found.size());
        assertEquals(301L, found.get(0).trackId());
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/comp.jpg", found.get(0).artworkUrl());
        assertEquals("Mirage", found.get(1).displayAlbum());

        RecordingMatcher.Match resolved = RecordingMatcher.resolve(found.get(1), f);
        assertEquals("itunes:302", resolved.recordingId());
        assertEquals("Mirage", resolved.album());
        assertEquals("Score Team", resolved.albumArtist());
        assertEquals(Arrays.asList("Ravi", "Dhanu"), resolved.artists());

        RecordingMatcher.Match fallback = RecordingMatcher.resolve(found.get(1), url -> { throw new IOException("timeout"); });
        assertEquals("itunes:302", fallback.recordingId());
        assertEquals("Ravi & Dhanu", fallback.artist());
        assertEquals(Collections.singletonList("Ravi & Dhanu"), fallback.artists());
    }

    private static Track track(String title, String artist, String album, long ms) {
        return new Track(null, title, artist, album, ms);
    }

    private static JSONObject song(long id, long performerId, String name, String performer, String album, int ms)
            throws JSONException {
        return new JSONObject().put("wrapperType", "track").put("kind", "song").put("trackId", id)
                .put("artistId", performerId).put("trackName", name).put("artistName", performer)
                .put("collectionName", album).put("trackTimeMillis", ms);
    }

    private static JSONObject artist(long id, String name) throws JSONException {
        return new JSONObject().put("wrapperType", "artist").put("artistId", id).put("artistName", name);
    }

    private static RecordingMatcher.Match identify(Track raw, Library.Info hints, Fixture f) throws Exception {
        return RecordingMatcher.identify(raw, hints, f);
    }

    private static final class Fixture implements RecordingMatcher.Catalog {
        final List<JSONObject> songs = new ArrayList<>(), directory = new ArrayList<>();
        final List<String> queries = new ArrayList<>();
        Fixture(JSONObject... songs) { this.songs.addAll(Arrays.asList(songs)); }

        @Override public JSONObject get(String url) throws IOException {
            URI uri = URI.create(url);
            assertEquals("https", uri.getScheme());
            assertEquals("itunes.apple.com", uri.getHost());
            JSONArray result = new JSONArray();
            if (uri.getPath().equals("/lookup")) {
                long id = Long.parseLong(url.substring(url.indexOf("&id=") + 4));
                queries.add("id:" + id);
                for (JSONObject entry : directory) if (entry.optLong("artistId") == id) result.put(entry);
            } else {
                assertEquals("/search", uri.getPath());
                String term = URLDecoder.decode(url.substring(url.indexOf("&term=") + 6), "UTF-8");
                queries.add(term);
                for (JSONObject entry : url.contains("&entity=song&") ? songs : directory) result.put(entry);
            }
            try { return new JSONObject().put("resultCount", result.length()).put("results", result); }
            catch (JSONException e) { throw new IOException(e); }
        }
    }
}
