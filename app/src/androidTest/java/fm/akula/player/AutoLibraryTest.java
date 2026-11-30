package fm.akula.player;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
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
