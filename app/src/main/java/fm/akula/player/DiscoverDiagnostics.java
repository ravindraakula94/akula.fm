package fm.akula.player;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import androidx.annotation.Keep;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;

/** Process-local timings only. Never attach media, user input or exception details to a trace. */
final class DiscoverDiagnostics {
    private static final int KEEP = 20;
    private static final ArrayDeque<Trace> recent = new ArrayDeque<>();
    private static long nextId;

    private DiscoverDiagnostics() {}

    @Keep enum Event {
        PREVIEW_TAP, DOWNLOAD_TAP, RETRY_TAP, QUEUED, WORKER_STARTED, WARMUP_WAIT, WARMUP_READY,
        MODULES_CACHED, MODULES_COLD, MODULES_READY, ARCHIVE_FALLBACK, TRUST_READY, PROCESS_STARTED, PROCESS_DISPATCHED,
        EXTRACTOR_READY, METADATA_READY, FORMAT_SELECTED, FIRST_BYTES, TRANSFER_FINISHED, PROCESS_FINISHED,
        STREAM_READY, FILE_READY, COVER_FETCHED, COVER_EMBEDDED, PREPARED, REUSED_PREVIEW, REUSED_DOWNLOAD, REUSED_SAVED,
        PLAYER_PREPARING, PLAYER_READY, PLAYING, PLAYER_ERROR, PREVIEW_CLOSED, PUBLISH_STARTED, SAVED,
        VERIFICATION_REQUIRED, NO_AUDIO_FORMAT, FAILED, CANCELLED
    }

    static final class Trace {
        private final long id;
        private final long started;
        private final Map<Event, Long> events = new LinkedHashMap<>();

        private Trace(long id, Event initial, long started) {
            this.id = id;
            this.started = started;
            events.put(initial, 0L);
        }

        synchronized void mark(Event event) {
            events.putIfAbsent(event, SystemClock.elapsedRealtime() - started);
        }

        private synchronized JSONObject snapshot() throws JSONException {
            JSONArray marks = new JSONArray();
            for (Map.Entry<Event, Long> mark : events.entrySet())
                marks.put(new JSONObject().put("event", mark.getKey().name()).put("ms", mark.getValue()));
            return new JSONObject().put("id", id).put("events", marks);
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
        return new JSONObject().put("schema", 1).put("appVersion", version == null ? "unknown" : version)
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
