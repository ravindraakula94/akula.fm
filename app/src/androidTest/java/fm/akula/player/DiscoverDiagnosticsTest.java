package fm.akula.player;

import static fm.akula.player.DiscoverDiagnostics.Event.*;
import static org.junit.Assert.*;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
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
        assertEquals(2, report.getInt("schema"));
        assertEquals(app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName, report.getString("appVersion"));
        assertEquals(Build.VERSION.SDK_INT, report.getInt("sdk"));
        JSONArray traces = report.getJSONArray("traces");
        assertEquals(20, traces.length());
        long firstId = traces.getJSONObject(0).getLong("id");
        for (int i = 0; i < traces.length(); i++) {
            JSONObject trace = traces.getJSONObject(i);
            assertEquals(4, trace.length());
            assertEquals(firstId + i, trace.getLong("id"));
            assertEquals(0, trace.getJSONArray("steps").length());
            assertEquals(0, trace.getLong("droppedSteps"));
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

    @Test public void repeatedStepsKeepCompletionOrderAndElapsedTimeFromTap() throws Exception {
        long tap = SystemClock.elapsedRealtime() - 500;
        DiscoverDiagnostics.Trace trace = DiscoverDiagnostics.start(PREVIEW_TAP, tap);
        trace.mark(HTTP_POOL_READY);
        trace.step("AKULA_STEP:PLAYER_API:NEW:125");
        trace.step("AKULA_STEP:PLAYER_API:REUSED:0");
        trace.step("AKULA_STEP:JAVASCRIPT:NONE:17");
        trace.step("AKULA_STEP:JAVASCRIPT_CPU:NONE:12");
        long observed = SystemClock.elapsedRealtime() - tap;

        JSONObject exported = latestTrace();
        assertEquals("HTTP_POOL_READY", exported.getJSONArray("events").getJSONObject(1).getString("event"));
        JSONArray steps = exported.getJSONArray("steps");
        assertEquals(4, steps.length());
        String[] kinds = {"PLAYER_API", "PLAYER_API", "JAVASCRIPT", "JAVASCRIPT_CPU"};
        String[] connections = {"NEW", "REUSED", "NONE", "NONE"};
        int[] durations = {125, 0, 17, 12};
        long previous = 500;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            assertEquals(4, step.length());
            assertEquals(kinds[i], step.getString("kind"));
            assertEquals(connections[i], step.getString("connection"));
            assertEquals(durations[i], step.getInt("durationMs"));
            long ms = step.getLong("ms");
            assertTrue(ms >= previous && ms <= observed);
            previous = ms;
        }
    }

    @Test public void malformedStepsNeverExportIdentifiersOrInterruptValidTimings() throws Exception {
        DiscoverDiagnostics.Trace trace = DiscoverDiagnostics.start(DOWNLOAD_TAP);
        trace.step(null);
        trace.step("private AKULA_STEP:MEDIA:NEW:1");
        trace.step("AKULA_STEP:private:NEW:1");
        trace.step("AKULA_STEP:MEDIA:private:1");
        trace.step("AKULA_STEP:MEDIA:NEW:1:https://private.example");
        trace.step("AKULA_STEP:MEDIA:NEW:1\nprivate");
        trace.step("AKULA_STEP:MEDIA:NEW:");
        trace.step("AKULA_STEP:MEDIA:NEW:-1");
        trace.step("AKULA_STEP:MEDIA:NEW:+1");
        trace.step("AKULA_STEP:MEDIA:NEW:1.5");
        trace.step("AKULA_STEP:MEDIA:NONE:1");
        trace.step("AKULA_STEP:JAVASCRIPT:UNKNOWN:1");
        trace.step("AKULA_STEP:JAVASCRIPT_CPU:NEW:1");
        trace.step("AKULA_STEP:JAVASCRIPT_CPU:NONE:1:WATCH_PAGE");
        trace.step("AKULA_STEP:HTTP_BODY:NONE:1:private");
        trace.step("AKULA_STEP:WATCH_DETAILS:UNKNOWN:99999999999999999999999");

        JSONObject exported = latestTrace();
        assertFalse(exported.toString().contains("private"));
        assertEquals(0, exported.getLong("droppedSteps"));
        JSONArray steps = exported.getJSONArray("steps");
        assertEquals(1, steps.length());
        assertEquals(86_400_000, steps.getJSONObject(0).getInt("durationMs"));
    }

    @Test public void stepLimitCountsOnlyValidOverflowAndKeepsEarliestSteps() throws Exception {
        DiscoverDiagnostics.Trace trace = DiscoverDiagnostics.start(DOWNLOAD_TAP);
        for (int i = 0; i < 66; i++) trace.step("AKULA_STEP:MEDIA:REUSED:" + i);
        trace.step("AKULA_STEP:MEDIA:REUSED:invalid");

        JSONObject exported = latestTrace();
        assertEquals(2, exported.getLong("droppedSteps"));
        JSONArray steps = exported.getJSONArray("steps");
        assertEquals(64, steps.length());
        for (int i = 0; i < steps.length(); i++) assertEquals(i, steps.getJSONObject(i).getInt("durationMs"));
    }

    private static JSONObject latestTrace() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        JSONArray traces = new JSONObject(DiscoverDiagnostics.json(app)).getJSONArray("traces");
        return traces.getJSONObject(traces.length() - 1);
    }
}
