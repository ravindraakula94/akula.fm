package fm.akula.player;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.junit.Test;

public class AutoLibraryTest {
    @Test public void looksUpSongsMissedUnderEarlierRulesOnceMore() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences ledger = context.getSharedPreferences("auto_library_v1", Context.MODE_PRIVATE);
        SharedPreferences saved = context.getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE);
        Set<String> ledgerBefore = new HashSet<>(ledger.getAll().keySet()), savedBefore = new HashSet<>(saved.getAll().keySet());
        Track track = new Track(Uri.parse("content://auto.fixture/" + System.nanoTime()), "Silent Orbit", "Meadow", "Silicate", 207000);
        String uri = track.uri().toString();
        Library.Info info = Library.local(new Library.Source(uri, 1000, 120, ""), track.artist(), "", false);
        Library.Scan raw = new Library.Scan(Collections.singletonList(track), Collections.singletonMap(uri, track), "",
                Collections.singletonMap(uri, info));
        AtomicInteger lookups = new AtomicInteger();
        try {
            pass(context, raw, lookups);
            assertEquals(1, lookups.get());
            pass(context, raw, lookups);
            assertEquals("A recent miss waits before the next lookup", 1, lookups.get());
            for (Map.Entry<String,?> row : ledger.getAll().entrySet()) {
                if (ledgerBefore.contains(row.getKey())) continue;
                JSONArray older = new JSONArray((String) row.getValue());
                older.remove(3);
                assertTrue(ledger.edit().putString(row.getKey(), older.toString()).commit());
            }
            pass(context, raw, lookups);
            assertEquals("A miss saved under earlier rules is looked up again", 2, lookups.get());
            pass(context, raw, lookups);
            assertEquals(2, lookups.get());
        } finally {
            forgetNew(ledger, ledgerBefore);
            forgetNew(saved, savedBefore);
        }
    }

    @Test public void keepsLookingUpSongsWhileLyricsAreUnavailable() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences ledger = context.getSharedPreferences("auto_library_v1", Context.MODE_PRIVATE);
        SharedPreferences saved = context.getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE);
        Set<String> ledgerBefore = new HashSet<>(ledger.getAll().keySet()), savedBefore = new HashSet<>(saved.getAll().keySet());
        String base = "content://auto.fixture/" + System.nanoTime() + "/";
        List<Track> tracks = Arrays.asList(new Track(Uri.parse(base + 1), "Lantern Road", "Maren", "Northbound", 233000),
                new Track(Uri.parse(base + 2), "Grey Harbor", "Iona", "A Film", 182000),
                new Track(Uri.parse(base + 3), "Silent Orbit", "Meadow", "Silicate", 207000));
        Map<String,Track> byUri = new HashMap<>();
        Map<String,Library.Info> infos = new HashMap<>();
        for (int i = 0; i < tracks.size(); i++) {
            Track t = tracks.get(i);
            String uri = t.uri().toString();
            byUri.put(uri, t);
            infos.put(uri, new Library.Info(new Library.Source(uri, 1000, 120, ""), Collections.singletonList(t.artist()), "",
                    false, i < 2 ? "itunes:" + (i + 1) : "", ""));
        }
        Library.Scan raw = new Library.Scan(tracks, byUri, "", infos);
        AtomicInteger reads = new AtomicInteger();
        CountDownLatch looked = new CountDownLatch(1), warned = new CountDownLatch(1);
        List<String> warnings = Collections.synchronizedList(new ArrayList<>());
        TrackCredits credits = new TrackCredits(context);
        AutoLibrary library = new AutoLibrary(context, credits, () -> {}, () -> {},
                warning -> { warnings.add(warning); if (warning.startsWith("Lyrics")) warned.countDown(); },
                (track, info) -> { looked.countDown(); return null; },
                track -> { reads.incrementAndGet(); throw new IOException("LRCLIB is offline"); });
        try {
            library.submit(raw, credits.apply(raw));
            assertTrue("Apple lookups continue after LRCLIB fails", looked.await(10, TimeUnit.SECONDS));
            assertEquals("A failing provider is not asked again for every remaining song", 1, reads.get());
            assertTrue(warned.await(10, TimeUnit.SECONDS));
            assertEquals(Collections.singletonList("Lyrics lookup is unavailable. It will retry while the app is open."), warnings);
        } finally {
            library.close();
            forgetNew(ledger, ledgerBefore);
            forgetNew(saved, savedBefore);
        }
    }

    @Test public void persistsReportsAcrossOutcomesInvalidatesOnFileChangeAndRetries() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences ledger = context.getSharedPreferences("auto_library_v1", Context.MODE_PRIVATE);
        SharedPreferences saved = context.getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE);
        File reportsDir = new File(context.getNoBackupFilesDir(), "recording-reports-v1");
        Set<String> ledgerBefore = new HashSet<>(ledger.getAll().keySet()), savedBefore = new HashSet<>(saved.getAll().keySet());
        Set<String> reportsBefore = listing(reportsDir);
        Track track = new Track(Uri.parse("content://auto.fixture/report/" + System.nanoTime()), "Signal Lake", "", "", 201150);
        String uri = track.uri().toString();
        Library.Source source = new Library.Source("file:primary:Music/signal-" + System.nanoTime() + ".mp3", 1000, 120, "1");
        Library.Info info = Library.local(source, "", "", false);
        Library.Scan raw = new Library.Scan(Collections.singletonList(track), Collections.singletonMap(uri, track), "",
                Collections.singletonMap(uri, info));
        RecordingMatcher.Candidate c1 = new RecordingMatcher.Candidate(201, 21, "Signal Lake", "Amber", "Sunlines", "", "",
                201000, 8, "Close candidate", "");
        RecordingMatcher.Candidate c2 = new RecordingMatcher.Candidate(202, 22, "Signal Lake", "Grey", "Signal Lake - Single", "", "",
                201400, 8, "Close candidate", "");
        AtomicInteger calls = new AtomicInteger();
        try {
            // 1. Ambiguous miss persists candidates, queries, and log.
            TrackCredits credits = new TrackCredits(context);
            CountDownLatch missDone = new CountDownLatch(1);
            AutoLibrary missLib = AutoLibrary.withDiagnostics(context, credits, () -> {}, () -> {},
                    w -> { if (w.isEmpty()) missDone.countDown(); },
                    (t, i) -> {
                        calls.incrementAndGet();
                        return new RecordingMatcher.Report(null, RecordingMatcher.STATUS_AMBIGUOUS, "Multiple close candidates",
                                Collections.singletonList("signal lake"), Arrays.asList("Query \"signal lake\": 2 results", "Declined: Multiple close candidates"),
                                Arrays.asList(c1, c2));
                    }, t -> null);
            try {
                missLib.submit(raw, credits.apply(raw));
                assertTrue(missDone.await(10, TimeUnit.SECONDS));
                RecordingMatcher.Report stored = missLib.report(track, info);
                assertNotNull(stored);
                assertEquals(RecordingMatcher.STATUS_AMBIGUOUS, stored.status());
                assertEquals("Multiple close candidates", stored.reason());
                assertEquals(2, stored.candidates().size());
                assertEquals(201L, stored.candidates().get(0).trackId());
                Library.Info changedInfo = Library.local(new Library.Source(source.key(), 1001, 121, "2"), "", "", false);
                assertNull("Report is stamped to the file revision", missLib.report(track, changedInfo));
                // Clearing the ticket via retryRecording forces an immediate re-lookup.
                missLib.retryRecording(source);
            } finally { missLib.close(); }

            // 2. Network error persists error report and emits warning.
            CountDownLatch errWarn = new CountDownLatch(1);
            AutoLibrary errLib = AutoLibrary.withDiagnostics(context, credits, () -> {}, () -> {},
                    w -> { if (w.startsWith("Automatic lookup")) errWarn.countDown(); },
                    (t, i) -> {
                        calls.incrementAndGet();
                        return new RecordingMatcher.Report(null, RecordingMatcher.STATUS_ERROR, "offline",
                                Collections.singletonList("signal lake"), Collections.singletonList("Error: offline"),
                                Collections.emptyList());
                    }, t -> null);
            try {
                errLib.submit(raw, credits.apply(raw));
                assertTrue(errWarn.await(10, TimeUnit.SECONDS));
                RecordingMatcher.Report errReport = errLib.report(track, info);
                assertNotNull(errReport);
                assertEquals(RecordingMatcher.STATUS_ERROR, errReport.status());
                assertEquals("offline", errReport.reason());
                errLib.retryRecording(source);
            } finally { errLib.close(); }

            // 3. Auto-match persists confirmed report and updates TrackCredits.
            RecordingMatcher.Match match = new RecordingMatcher.Match("itunes:201", "Signal Lake", "Amber",
                    Collections.singletonList("Amber"), "Sunlines", "", "", 201000);
            CountDownLatch matchSaved = new CountDownLatch(1);
            AutoLibrary matchLib = AutoLibrary.withDiagnostics(context, credits, matchSaved::countDown, () -> {},
                    w -> {},
                    (t, i) -> {
                        calls.incrementAndGet();
                        return new RecordingMatcher.Report(match, RecordingMatcher.STATUS_MATCHED, "Confirmed match",
                                Collections.singletonList("signal lake"), Collections.singletonList("Confirmed: Signal Lake"),
                                Collections.singletonList(c1));
                    }, t -> null);
            try {
                matchLib.submit(raw, credits.apply(raw));
                assertTrue(matchSaved.await(10, TimeUnit.SECONDS));
                RecordingMatcher.Report okReport = matchLib.report(track, info);
                assertNotNull(okReport);
                assertEquals(RecordingMatcher.STATUS_MATCHED, okReport.status());
                assertNotNull(okReport.match());
                assertEquals("itunes:201", okReport.match().recordingId());
            } finally { matchLib.close(); }
            assertEquals(3, calls.get());
        } finally {
            forgetNew(ledger, ledgerBefore);
            forgetNew(saved, savedBefore);
            for (String name : listing(reportsDir)) if (!reportsBefore.contains(name)) new File(reportsDir, name).delete();
        }
    }

    @Test public void persistsLyricsReportsHandlesManualPicksRetryAndRestamp() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences ledger = context.getSharedPreferences("auto_library_v1", Context.MODE_PRIVATE);
        SharedPreferences saved = context.getSharedPreferences("track_credits_v1", Context.MODE_PRIVATE);
        File lyricsDir = new File(context.getNoBackupFilesDir(), "song-lyrics-v1");
        File lyricsReportsDir = new File(context.getNoBackupFilesDir(), "lyrics-reports-v1");
        Set<String> ledgerBefore = new HashSet<>(ledger.getAll().keySet()), savedBefore = new HashSet<>(saved.getAll().keySet());
        Set<String> lyricsBefore = listing(lyricsDir), reportsBefore = listing(lyricsReportsDir);

        Track track = new Track(Uri.parse("content://auto.fixture/lyrics/" + System.nanoTime()),
                "Silent Orbit", "Meadow", "Silicate", 207000);
        String uri = track.uri().toString();
        String recordingId = "itunes:9001";
        Library.Source source = new Library.Source("file:primary:Music/orbit-" + System.nanoTime() + ".mp3", 2048, 120, "1");
        Library.Info info = new Library.Info(source, Collections.singletonList("Meadow"), "", false, recordingId, "rel:1");
        Library.Scan scan = new Library.Scan(Collections.singletonList(track), Collections.singletonMap(uri, track), "",
                Collections.singletonMap(uri, info));
        AutoLyrics.Text firstWords = new AutoLyrics.Text("First competing lyrics body for orbit", "LRCLIB");
        AutoLyrics.Text secondWords = new AutoLyrics.Text("Second competing lyrics body for orbit", "LRCLIB");
        AutoLyrics.Option opt1 = new AutoLyrics.Option("lrclib:1", "Silent Orbit", "Meadow", "Silicate", 207000, firstWords, "Competing match · Exact length");
        AutoLyrics.Option opt2 = new AutoLyrics.Option("lrclib:2", "Silent Orbit", "Meadow", "Silicate", 207000, secondWords, "Competing match · Exact length");
        TrackCredits credits = new TrackCredits(context);

        try {
            // 1. Ambiguous lyrics lookup persists report & candidates without saving lyrics text.
            CountDownLatch ambDone = new CountDownLatch(1);
            AutoLibrary ambLib = AutoLibrary.withAllDiagnostics(context, credits, () -> {}, () -> {},
                    w -> { if (w.isEmpty()) ambDone.countDown(); },
                    (t, i) -> null,
                    t -> new AutoLyrics.Report(null, AutoLyrics.STATUS_AMBIGUOUS, "Multiple conflicting LRCLIB candidates",
                            Arrays.asList("GET /api/get: no record", "Conflict: 2 candidates"), Arrays.asList(opt1, opt2)));
            try {
                ambLib.submit(scan, scan);
                assertTrue(ambDone.await(10, TimeUnit.SECONDS));
                AutoLyrics.Report stored = ambLib.lyricsReport(track, source, recordingId, track);
                assertNotNull(stored);
                assertEquals(AutoLyrics.STATUS_AMBIGUOUS, stored.status());
                assertEquals(2, stored.candidates().size());
                assertEquals("lrclib:1", stored.candidates().get(0).id());
                assertNull(ambLib.currentLyrics(track, source, recordingId, track));
                ambLib.retryLyrics(track, source, recordingId, track);
            } finally { ambLib.close(); }

            // 2. Lyrics error persists error report and emits backoff warning.
            CountDownLatch errWarn = new CountDownLatch(1);
            AutoLibrary errLib = AutoLibrary.withAllDiagnostics(context, credits, () -> {}, () -> {},
                    w -> { if (w.startsWith("Lyrics lookup")) errWarn.countDown(); },
                    (t, i) -> null,
                    t -> new AutoLyrics.Report(null, AutoLyrics.STATUS_ERROR, "lrclib.net returned HTTP 503.",
                            Collections.singletonList("LRCLIB error: lrclib.net returned HTTP 503."), Collections.emptyList()));
            try {
                errLib.submit(scan, scan);
                assertTrue(errWarn.await(10, TimeUnit.SECONDS));
                AutoLyrics.Report errReport = errLib.lyricsReport(track, source, recordingId, track);
                assertNotNull(errReport);
                assertEquals(AutoLyrics.STATUS_ERROR, errReport.status());
                assertTrue(errReport.failed());
                assertEquals("lrclib.net returned HTTP 503.", errReport.reason());
                errLib.retryLyrics(track, source, recordingId, track);
            } finally { errLib.close(); }

            // 3. Found lyrics persists report & text; manual lyrics override is never overwritten by auto lookup; retryLyrics clears it.
            AutoLyrics.Text autoWords = new AutoLyrics.Text("Automatic matched lyrics from LRCLIB", "LRCLIB");
            AutoLyrics.Option autoOpt = new AutoLyrics.Option("lrclib:9", "Silent Orbit", "Meadow", "Silicate", 207000, autoWords, "Exact length");
            AtomicInteger autoCalls = new AtomicInteger();
            CountDownLatch foundLyrics = new CountDownLatch(1);
            AutoLibrary okLib = AutoLibrary.withAllDiagnostics(context, credits, () -> {}, foundLyrics::countDown,
                    w -> {},
                    (t, i) -> null,
                    t -> {
                        autoCalls.incrementAndGet();
                        return new AutoLyrics.Report(autoWords, AutoLyrics.STATUS_FOUND, "Matched from LRCLIB",
                                Collections.singletonList("Matched from LRCLIB."), Collections.singletonList(autoOpt));
                    });
            try {
                okLib.submit(scan, scan);
                assertTrue(foundLyrics.await(10, TimeUnit.SECONDS));
                AutoLyrics.Report okReport = okLib.lyricsReport(track, source, recordingId, track);
                assertNotNull(okReport);
                assertEquals(AutoLyrics.STATUS_FOUND, okReport.status());
                AutoLibrary.SavedLyrics autoSaved = okLib.savedLyrics(track, source, recordingId, track);
                assertNotNull(autoSaved);
                assertFalse(autoSaved.manual());
                assertEquals(autoWords.body(), autoSaved.text().body());

                // Save manual lyrics and verify automatic pass does not overwrite even if ledger ticket is removed.
                AutoLyrics.Text manualWords = new AutoLyrics.Text("User chosen manual lyrics body here", "LRCLIB");
                okLib.saveManualLyrics(track, source, recordingId, track, manualWords);
                AutoLibrary.SavedLyrics manualSaved = okLib.savedLyrics(track, source, recordingId, track);
                assertNotNull(manualSaved);
                assertTrue(manualSaved.manual());
                assertEquals(manualWords.body(), manualSaved.text().body());
                assertEquals(manualWords.body(), okLib.lyrics(track, recordingId).body());

                // Remove the ledger ticket to simulate a rules bump / fresh pass; manual lyrics must stay untouched.
                for (String k : new ArrayList<>(ledger.getAll().keySet())) {
                    if (!ledgerBefore.contains(k) && k.endsWith(":lyrics")) ledger.edit().remove(k).commit();
                }
                int callsBefore = autoCalls.get();
                okLib.submit(scan, scan);
                Thread.sleep(300);
                assertEquals("Manual lyrics must not trigger automatic overwrite", callsBefore, autoCalls.get());
                assertEquals(manualWords.body(), okLib.currentLyrics(track, source, recordingId, track).body());

                // restamp preserves both manual lyrics flag and lyrics-reports-v1 across file byte changes.
                Library.Source afterCover = new Library.Source(source.key(), 4096, 125, "2");
                AutoLibrary.restamp(context, track, source, afterCover, recordingId, track);
                AutoLibrary.SavedLyrics restamped = okLib.savedLyrics(track, afterCover, recordingId, track);
                assertNotNull(restamped);
                assertTrue(restamped.manual());
                assertEquals(manualWords.body(), restamped.text().body());
                AutoLyrics.Report restampedReport = okLib.lyricsReport(track, afterCover, recordingId, track);
                assertNotNull(restampedReport);
                assertEquals(AutoLyrics.STATUS_FOUND, restampedReport.status());

                // retryLyrics clears saved manual lyrics and re-runs automatic lookup.
                okLib.retryLyrics(track, source, recordingId, track);
                long deadline = System.currentTimeMillis() + 10_000;
                AutoLibrary.SavedLyrics afterRetry = null;
                while (System.currentTimeMillis() < deadline) {
                    AutoLibrary.SavedLyrics candidate = okLib.savedLyrics(track, source, recordingId, track);
                    if (autoCalls.get() > callsBefore && candidate != null && !candidate.manual()) {
                        afterRetry = candidate;
                        break;
                    }
                    Thread.sleep(50);
                }
                assertTrue("retryLyrics should re-run automatic lyrics lookup", autoCalls.get() > callsBefore);
                assertNotNull(afterRetry);
                assertFalse(afterRetry.manual());
                assertEquals(autoWords.body(), afterRetry.text().body());
            } finally { okLib.close(); }
        } finally {
            forgetNew(ledger, ledgerBefore);
            forgetNew(saved, savedBefore);
            for (String name : listing(lyricsDir)) if (!lyricsBefore.contains(name)) new File(lyricsDir, name).delete();
            for (String name : listing(lyricsReportsDir)) if (!reportsBefore.contains(name)) new File(lyricsReportsDir, name).delete();
        }
    }

    @Test public void noLyricsStaysUntilOtherLyricsAreChosen() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        SharedPreferences ledger = context.getSharedPreferences("auto_library_v1", Context.MODE_PRIVATE);
        File lyricsDir = new File(context.getNoBackupFilesDir(), "song-lyrics-v1");
        File lyricsReportsDir = new File(context.getNoBackupFilesDir(), "lyrics-reports-v1");
        Set<String> ledgerBefore = new HashSet<>(ledger.getAll().keySet());
        Set<String> lyricsBefore = listing(lyricsDir), reportsBefore = listing(lyricsReportsDir);
        Track track = new Track(Uri.parse("content://auto.fixture/silence/" + System.nanoTime()), "Quiet Room", "Meadow", "Silicate", 207000);
        String uri = track.uri().toString(), recordingId = "itunes:9002";
        Library.Source source = new Library.Source("file:primary:Music/quiet-" + System.nanoTime() + ".mp3", 2048, 120, "1");
        Library.Source withCover = new Library.Source(source.key(), 4096, 125, "2");
        Library.Scan scan = new Library.Scan(Collections.singletonList(track), Collections.singletonMap(uri, track), "",
                Collections.singletonMap(uri, new Library.Info(source, Collections.singletonList("Meadow"), "", false, recordingId, "rel:2")));
        AutoLyrics.Text words = new AutoLyrics.Text("Words that a lookup finds", "LRCLIB");
        AtomicInteger lookups = new AtomicInteger();
        AutoLibrary library = null;
        try {
            for (int opening = 1; opening <= 2; opening++) {
                CountDownLatch done = new CountDownLatch(1);
                library = AutoLibrary.withAllDiagnostics(context, new TrackCredits(context), () -> {}, () -> {},
                        w -> { if (w.isEmpty()) done.countDown(); }, (t, i) -> null, t -> {
                            lookups.incrementAndGet();
                            return new AutoLyrics.Report(words, AutoLyrics.STATUS_FOUND, "Found", Collections.emptyList(), Collections.emptyList());
                        });
                library.submit(scan, scan);
                assertTrue(done.await(10, TimeUnit.SECONDS));
                assertEquals("A lookup must not bring lyrics back", 1, lookups.get());
                if (opening == 2) break;
                AutoLibrary first = library;
                assertThrows(IOException.class, () -> first.saveManualLyrics(track, source, recordingId, track, new AutoLyrics.Text(" ", "LRCLIB")));
                library.saveManualLyrics(track, source, recordingId, track, AutoLibrary.NO_LYRICS);
                assertEquals("", library.lyrics(track, recordingId).body());
                library.close();
                // The app opens again, and new rules make it look everything up once more.
                for (String key : new ArrayList<>(ledger.getAll().keySet())) if (!ledgerBefore.contains(key)) ledger.edit().remove(key).commit();
            }
            AutoLibrary.SavedLyrics kept = new AutoLibrary.SavedLyrics(AutoLibrary.NO_LYRICS, true);
            assertEquals(kept, library.savedLyrics(track, source, recordingId, track));
            AutoLibrary.restamp(context, track, source, withCover, recordingId, track);
            assertEquals("A new cover in the file loses the choice", kept, library.savedLyrics(track, withCover, recordingId, track));
            library.saveManualLyrics(track, withCover, recordingId, track, words);
            assertEquals(words, library.savedLyrics(track, withCover, recordingId, track).text());

            library.saveManualLyrics(track, source, recordingId, track, AutoLibrary.NO_LYRICS);
            library.retryLyrics(track, source, recordingId, track);
            AutoLibrary.SavedLyrics found = new AutoLibrary.SavedLyrics(words, false);
            for (int i = 0; i < 200 && !found.equals(library.savedLyrics(track, source, recordingId, track)); i++) Thread.sleep(50);
            assertEquals("Looking again must clear the choice", found, library.savedLyrics(track, source, recordingId, track));
        } finally {
            if (library != null) library.close();
            forgetNew(ledger, ledgerBefore);
            for (String name : listing(lyricsDir)) if (!lyricsBefore.contains(name)) new File(lyricsDir, name).delete();
            for (String name : listing(lyricsReportsDir)) if (!reportsBefore.contains(name)) new File(lyricsReportsDir, name).delete();
        }
    }

    private static Set<String> listing(File dir) {
        String[] names = dir.list();
        return names == null ? new HashSet<>() : new HashSet<>(Arrays.asList(names));
    }

    private static void pass(Context context, Library.Scan raw, AtomicInteger lookups) throws Exception {
        TrackCredits credits = new TrackCredits(context);
        CountDownLatch done = new CountDownLatch(1);
        AutoLibrary library = new AutoLibrary(context, credits, () -> {}, () -> {},
                warning -> { if (warning.isEmpty()) done.countDown(); },
                (track, info) -> { lookups.incrementAndGet(); return null; }, track -> null);
        try {
            library.submit(raw, credits.apply(raw));
            assertTrue(done.await(10, TimeUnit.SECONDS));
        } finally { library.close(); }
    }

    private static void forgetNew(SharedPreferences prefs, Set<String> before) {
        SharedPreferences.Editor edit = prefs.edit();
        for (String key : prefs.getAll().keySet()) if (!before.contains(key)) edit.remove(key);
        edit.commit();
    }
}
