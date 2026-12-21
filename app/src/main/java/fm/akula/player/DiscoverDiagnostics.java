package fm.akula.player;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import androidx.annotation.Keep;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Process-local timings only. Never attach media, user input or exception details to a trace. */
final class DiscoverDiagnostics {
    private static final int KEEP = 20;
    private static final int MAX_STEPS = 64;
    private static final int MAX_DURATION_MS = 86_400_000;
    private static final String STEP_PREFIX = "AKULA_STEP:";
    private static final String HTTP_KIND = "WATCH_PAGE|PLAYER_API|PLAYER_SCRIPT|WATCH_DETAILS|MANIFEST|MEDIA|OTHER_HTTP";
    private static final Pattern STEP = Pattern.compile(STEP_PREFIX
            + "(" + HTTP_KIND + "|JAVASCRIPT|JAVASCRIPT_CPU|HTTP_BODY)"
            + ":(NEW|REUSED|UNKNOWN|NONE):([0-9]+)(?::(" + HTTP_KIND + "))?");
    private static final ArrayDeque<Trace> recent = new ArrayDeque<>();
    private static long nextId;

    private DiscoverDiagnostics() {}

    @Keep enum Event {
        PREVIEW_TAP, DOWNLOAD_TAP, RETRY_TAP, QUEUED, WORKER_STARTED, WARMUP_WAIT, WARMUP_READY,
        MODULES_CACHED, MODULES_COLD, MODULES_READY, ARCHIVE_FALLBACK, TRUST_READY, PROCESS_STARTED, PROCESS_DISPATCHED,
        HTTP_POOL_READY, HTTP_POOL_UNAVAILABLE, EXTRACTOR_READY, WATCH_PAGE_REQUEST, PLAYER_API_REQUEST,
        PLAYER_SCRIPT_REQUEST, JAVASCRIPT_STARTED, JAVASCRIPT_CPU_UNAVAILABLE,
        MANIFEST_REQUEST, METADATA_READY, FORMAT_SELECTED, FIRST_BYTES, TRANSFER_FINISHED, PROCESS_FINISHED,
        STREAM_READY, FILE_READY, COVER_FETCHED, COVER_EMBEDDED, PREPARED, REUSED_PREVIEW, REUSED_DOWNLOAD, REUSED_SAVED,
        PLAYER_PREPARING, PLAYER_READY, PLAYING, PLAYER_ERROR, PREVIEW_CLOSED, PUBLISH_STARTED, SAVED,
        VERIFICATION_REQUIRED, NO_AUDIO_FORMAT, FAILED, CANCELLED
    }

    private static final class Step {
        final String kind, connection, resource;
        final int durationMs;
        final long ms;

        Step(String kind, String connection, int durationMs, long ms, String resource) {
            this.kind = kind;
            this.connection = connection;
            this.durationMs = durationMs;
            this.ms = ms;
            this.resource = resource;
        }
    }

    static final class Trace {
        private final long id;
        private final long started;
        private final Map<Event, Long> events = new LinkedHashMap<>();
        private final ArrayList<Step> steps = new ArrayList<>();
        private long droppedSteps;

        private Trace(long id, Event initial, long started) {
            this.id = id;
            this.started = started;
            events.put(initial, 0L);
        }

        synchronized void mark(Event event) {
            events.putIfAbsent(event, SystemClock.elapsedRealtime() - started);
        }

        synchronized void step(String line) {
            if (line == null || !line.startsWith(STEP_PREFIX)) return;
            long ms = SystemClock.elapsedRealtime() - started;
            Matcher match = STEP.matcher(line);
            if (!match.matches() || !validConnection(match.group(1), match.group(2))
                    || (match.group(4) != null && !"HTTP_BODY".equals(match.group(1)))) {
                Log.w("DiscoverDiagnostics", "Ignoring malformed timing step.");
                return;
            }
            if (steps.size() == MAX_STEPS) {
                droppedSteps++;
                return;
            }
            // Saturate while parsing so even an arbitrarily long decimal cannot overflow.
            int durationMs = 0;
            for (int i = match.start(3); i < match.end(3) && durationMs < MAX_DURATION_MS; i++)
                durationMs = Math.min(MAX_DURATION_MS, durationMs * 10 + (line.charAt(i) - '0'));
            steps.add(new Step(match.group(1), match.group(2), durationMs, ms, match.group(4)));
        }

        private static boolean validConnection(String kind, String connection) {
            boolean requiresNone = "JAVASCRIPT".equals(kind) || "JAVASCRIPT_CPU".equals(kind) || "HTTP_BODY".equals(kind);
            return requiresNone == "NONE".equals(connection);
        }

        private synchronized JSONObject snapshot() throws JSONException {
            JSONArray marks = new JSONArray();
            for (Map.Entry<Event, Long> mark : events.entrySet())
                marks.put(new JSONObject().put("event", mark.getKey().name()).put("ms", mark.getValue()));
            JSONArray measurements = new JSONArray();
            for (Step step : steps)
                measurements.put(new JSONObject().put("kind", step.kind).put("connection", step.connection)
                        .put("durationMs", step.durationMs).put("ms", step.ms).put("resource", step.resource));
            return new JSONObject().put("id", id).put("events", marks)
                    .put("steps", measurements).put("droppedSteps", droppedSteps);
        }
    }

    static Trace start(Event initial) {
        return start(initial, SystemClock.elapsedRealtime());
    }

    static synchronized Trace start(Event initial, long started) {
        Trace trace = new Trace(++nextId, initial, started);
        if (recent.size() == KEEP) recent.removeFirst();
        recent.addLast(trace);
        return trace;
    }

    static synchronized boolean hasTraces() { return !recent.isEmpty(); }

    static String json(Context app) throws JSONException, IOException {
        Trace[] history;
        synchronized (DiscoverDiagnostics.class) { history = recent.toArray(new Trace[0]); }
        JSONArray traces = new JSONArray();
        for (Trace trace : history) traces.put(trace.snapshot());
        String version;
        try { version = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName; }
        catch (PackageManager.NameNotFoundException e) { throw new IOException("Cannot read app version.", e); }
        return new JSONObject().put("schema", 2).put("appVersion", version == null ? "unknown" : version)
                .put("sdk", Build.VERSION.SDK_INT).put("traces", traces).toString(2);
    }

    static void write(Context app, Uri destination) throws IOException, JSONException {
        byte[] report = json(app).getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = app.getContentResolver().openOutputStream(destination, "wt")) {
            if (out == null) throw new IOException();
            out.write(report);
        }
    }
}
