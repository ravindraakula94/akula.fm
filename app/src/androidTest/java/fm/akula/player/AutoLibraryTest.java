package fm.akula.player;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Collections;
import java.util.HashSet;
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
