package fm.akula.player;

import static fm.akula.player.DiscoverDiagnostics.Event.*;
import static org.junit.Assert.*;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

public class DiscoverDiagnosticsTest {
    @Test public void exportKeepsOnlyLatestTwentyTracesAndFirstOccurrenceOfEachMilestone() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DiscoverDiagnostics.start(PREVIEW_TAP);
        for (int i = 0; i < 19; i++) DiscoverDiagnostics.start(DOWNLOAD_TAP);
        DiscoverDiagnostics.Trace active = DiscoverDiagnostics.start(RETRY_TAP);
        active.mark(QUEUED);
        active.mark(METADATA_READY);
        active.mark(QUEUED);

        File file = new File(app.getFilesDir(), "diagnostics-" + UUID.randomUUID() + ".json");
        JSONObject report;
        try {
            DiscoverDiagnostics.write(app, Uri.fromFile(file));
            active.mark(FORMAT_SELECTED);
            report = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } finally { Files.deleteIfExists(file.toPath()); }

        assertEquals(4, report.length());
        assertEquals(1, report.getInt("schema"));
        assertEquals(app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName, report.getString("appVersion"));
        assertEquals(Build.VERSION.SDK_INT, report.getInt("sdk"));
        JSONArray traces = report.getJSONArray("traces");
        assertEquals(20, traces.length());
        long firstId = traces.getJSONObject(0).getLong("id");
        for (int i = 0; i < traces.length(); i++) {
            JSONObject trace = traces.getJSONObject(i);
            assertEquals(2, trace.length());
            assertEquals(firstId + i, trace.getLong("id"));
            JSONArray events = trace.getJSONArray("events");
            String[] expected = i < 19 ? new String[]{"DOWNLOAD_TAP"} : new String[]{"RETRY_TAP", "QUEUED", "METADATA_READY"};
            assertEquals(expected.length, events.length());
            long previous = 0;
            for (int j = 0; j < events.length(); j++) {
                JSONObject mark = events.getJSONObject(j);
                assertEquals(2, mark.length());
                assertEquals(expected[j], mark.getString("event"));
                long ms = mark.getLong("ms");
                if (j == 0) assertEquals(0, ms);
                assertTrue(ms >= previous);
                previous = ms;
            }
        }
    }
}
