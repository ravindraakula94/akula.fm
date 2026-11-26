package fm.akula.player;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.Intent;
import android.database.sqlite.SQLiteConstraintException;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

public class DataTest {
    @Test public void playlistOrderAndMembershipSurviveReopen() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String file = "test-" + UUID.randomUUID() + ".db";
        try {
            long id;
            try (Playlists db = new Playlists(ctx, file)) {
                id = db.create("  Trip  ");
                db.add(id, "a"); db.add(id, "b"); db.add(id, "c");
                try { db.add(id, "a"); fail("duplicate song accepted"); } catch (SQLiteConstraintException expected) {}
                db.remove(id, "a"); db.move(id, "c", -1); db.add(id, "d");
            }
            try (Playlists db = new Playlists(ctx, file)) {
                assertEquals(Arrays.asList("c","b","d"), db.songs(id));
                assertEquals("Trip", db.all().get(0).name());
                assertEquals(3, db.all().get(0).count());
                db.delete(id);
                assertTrue(db.songs(id).isEmpty());
            }
        } finally { ctx.deleteDatabase(file); }
    }
    @Test public void discoverySharesCanonicalLinksNotTrackingParametersOrOtherHosts() throws Exception {
        List<YouTube.Video> rows = YouTube.parse("{\"items\":[{\"id\":{\"videoId\":\"abc12345_-X\"},"
                + "\"snippet\":{\"title\":\"A &amp; B\",\"channelTitle\":\"Studio\"}}]}");
        assertEquals("A & B", rows.get(0).title());
        YouTube.Video pasted = YouTube.fromLink("https://youtu.be/abc12345_-X?si=example");
        assertNotNull(pasted);
        Intent share = YouTube.share(rows.get(0));
        assertEquals(Intent.ACTION_SEND, share.getAction());
        assertEquals("text/plain", share.getType());
        assertEquals("https://www.youtube.com/watch?v=abc12345_-X", share.getStringExtra(Intent.EXTRA_TEXT));
        assertEquals(share.getStringExtra(Intent.EXTRA_TEXT), pasted.url());
        assertNull(YouTube.fromLink("https://youtube.com.example/watch?v=abc12345_-X"));
        assertNull(YouTube.fromLink("https://youtube.com/watch?v=invalid"));
        assertEquals("a & b", YouTube.searchPage("a & b").getQueryParameter("search_query"));
        assertTrue(YouTube.errorMessage(403, "{\"reason\":\"quotaExceeded\"}").contains("quota"));
    }
}
