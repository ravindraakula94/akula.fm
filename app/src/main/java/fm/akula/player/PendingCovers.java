package fm.akula.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Log;
import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** One writer across activity recreation, playback transitions and Android write requests. */
final class PendingCovers {
    record Target(Track raw, Library.Info info) {
        Uri uri() { return raw.uri(); }
    }
    record Request(Target target, Artwork.Cover cover, String id) {
        Request(Target target, Artwork.Cover cover) { this(target, cover, UUID.randomUUID().toString()); }
    }

    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static volatile PendingCovers active;
    private static WeakReference<MainActivity> latest = new WeakReference<>(null);
    private final Context app;
    private final SharedPreferences prefs;
    private final PlaybackFiles playback;
    private final Map<Uri, Target> waiting = new HashMap<>();
    private final Map<Uri, Request> prompts = new HashMap<>();

    PendingCovers(Context context, PlaybackFiles playback) {
        app = context.getApplicationContext();
        prefs = preferences(app);
        this.playback = playback;
    }

    static PendingCovers attach(MainActivity activity) {
        latest = new WeakReference<>(activity);
        if (active == null) active = new PendingCovers(activity, PlaybackFiles.LIVE);
        return active;
    }

    static void detach(MainActivity activity) {
        if (latest.get() == activity) latest.clear();
    }

    static void retry() {
        PendingCovers edits = active;
        if (edits != null) WORK.execute(edits::drain);
    }

    void library(Library.Scan scan) {
        WORK.execute(() -> {
            playback.library(scan);
            recover(scan);
            drain();
        });
    }

    private static SharedPreferences preferences(Context app) {
        return app.getSharedPreferences("pending_covers_v1", Context.MODE_PRIVATE);
    }

    static boolean has(Context app, Uri uri) { return preferences(app).contains(uri.toString()); }

    static String problem(Context app, Uri uri) { return preferences(app).getString("error:" + uri, ""); }

    private static String scope(Context app, Uri uri) {
        if (!MediaStore.AUTHORITY.equals(uri.getAuthority())) return "local-";
        File collection = Artwork.coverDirectory(app);
        if (collection == null) throw new IllegalStateException("MediaStore collection unavailable.");
        return collection.getName() + "-";
    }

    private static String stamp(Target target) {
        Library.Source s = target.info.source();
        String identity = s.key() + "\n" + s.bytes() + ":" + s.modifiedSeconds() + ":" + s.revision();
        return UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)) + "-";
    }

    private static File file(Context app, String name) {
        return new File(app.getNoBackupFilesDir(), "pending-covers/" + name + ".jpg");
    }

    static File image(Context app, Uri uri) {
        String name = preferences(app).getString(uri.toString(), null);
        return name == null || !name.startsWith(scope(app, uri)) ? null : file(app, name);
    }

    // Publish the pointer after the new JPEG is durable, outside the legacy migration's numeric .jpg files.
    private void save(Target target, Artwork.Cover cover) throws IOException {
        Uri uri = target.uri();
        String old = prefs.getString(uri.toString(), null);
        String name = scope(app, uri) + stamp(target) + UUID.randomUUID();
        File path = file(app, name);
        Artwork.remember(path, cover);
        if (!path.isFile() || path.length() != cover.jpeg().length
                || !prefs.edit().putString(uri.toString(), name).remove("error:" + uri).commit())
            throw new IOException("Could not save pending cover.");
        if (old != null) file(app, old).delete();
    }

    void deleted(Uri uri) { WORK.execute(() -> forget(uri)); }

    void forget(Uri uri) {
        waiting.remove(uri);
        prompts.remove(uri);
        String old = prefs.getString(uri.toString(), null);
        if (old != null && prefs.edit().remove(uri.toString()).remove("error:" + uri).commit())
            file(app, old).delete();
    }

    void recover(Library.Scan scan) {
        for (String id : prefs.getAll().keySet()) {
            Track raw = scan.byUri().get(id);
            if (raw == null || !raw.uri().toString().equals(id) || !problem(app, raw.uri()).isEmpty()) continue;
            Target target = new Target(raw, scan.info(raw));
            waiting.put(raw.uri(), target);
        }
    }

    void drain() {
        for (Target target : new ArrayList<>(waiting.values())) {
            if (!playback.idle(target.uri())) continue;
            Request request = new Request(target, null);
            CoverEmbedder.Outcome result = apply(request, true);
            if (result.status() != CoverEmbedder.Status.DEFERRED) report(request, result, null);
        }
    }

    void submit(Request request, Consumer<CoverEmbedder.Outcome> callback) {
        WORK.execute(() -> report(request, apply(request, true), callback));
    }

    void consent(String id, String error, Consumer<CoverEmbedder.Outcome> callback) {
        WORK.execute(() -> {
            for (Request request : prompts.values()) {
                if (!request.id.equals(id)) continue;
                prompts.remove(request.target.uri());
                report(request, error == null ? apply(request, false) : failure(request.target, error), callback);
                return;
            }
        });
    }

    private void report(Request request, CoverEmbedder.Outcome result, Consumer<CoverEmbedder.Outcome> callback) {
        app.getMainExecutor().execute(() -> {
            MainActivity activity = latest.get();
            if (activity != null && !activity.isDestroyed()) activity.coverResult(request, result, callback);
            else if (result.status() == CoverEmbedder.Status.NEEDS_CONSENT)
                consent(request.id, "Android write permission is required. Retry in Song details.", callback);
            else if (callback != null) callback.accept(result);
        });
    }

    CoverEmbedder.Outcome apply(Request request, boolean prompt) {
        Target target = request.target;
        Uri uri = target.uri();
        prompts.remove(uri);
        waiting.remove(uri);
        try {
            if (request.cover != null && !playback.idle(uri)) return defer(target, request.cover, false);
            synchronized (CoverMigration.EDIT) {
                boolean deferred = has(app, uri);
                Artwork.Cover cover = request.cover;
                if (cover == null && !deferred) return failure(target, "The saved cover is unavailable.");
                if (deferred && cover != null && prompt) save(target, cover);
                if (deferred) {
                    String name = prefs.getString(uri.toString(), "");
                    String scope = scope(app, uri);
                    if (!name.startsWith(scope + stamp(target))) {
                        if (!name.startsWith(scope)) forget(uri);
                        return failure(target, "The audio file changed. Choose its cover again.");
                    }
                }
                if (!playback.idle(uri)) return defer(target, cover, deferred);
                CoverMigration.finishJournal(app, uri, playback);
                if (cover == null) {
                    File path = image(app, uri);
                    if (path == null) return failure(target, "The saved cover is unavailable.");
                    cover = Artwork.jpeg(Files.readAllBytes(path.toPath()));
                }
                if ((deferred || !prompt) && !CoverEmbedder.unchanged(app, uri, target.info.source()))
                    return failure(target, "The audio file changed. Choose its cover again.");
                CoverEmbedder.Outcome result = CoverEmbedder.embed(app, target.raw, target.info.source(), cover,
                        prompt, CoverEmbedder.ffmpegBinary(app), playback);
                if (result.status() == CoverEmbedder.Status.DEFERRED) return defer(target, cover, deferred);
                if (result.status() == CoverEmbedder.Status.EMBEDDED) {
                    restamp(target, result);
                    forget(uri);
                } else {
                    if (result.status() == CoverEmbedder.Status.NEEDS_CONSENT) prompts.put(uri, request);
                    if (deferred) problem(uri, result.message());
                }
                return result;
            }
        } catch (IOException | RuntimeException e) {
            Log.w("AkulaCoverEdit", "Could not save the cover for " + uri, e);
            return failure(target, "Could not save the cover. Check file access and try again.");
        }
    }

    private CoverEmbedder.Outcome defer(Target target, Artwork.Cover cover, boolean saved) throws IOException {
        if (!saved) save(target, cover);
        prefs.edit().remove("error:" + target.uri()).apply();
        waiting.put(target.uri(), target);
        return CoverEmbedder.deferred(target.info.source());
    }

    private void problem(Uri uri, String message) {
        if (!prefs.edit().putString("error:" + uri, message).commit())
            Log.w("AkulaCoverEdit", "Could not persist cover retry status for " + uri);
    }

    private CoverEmbedder.Outcome failure(Target target, String message) {
        if (has(app, target.uri())) problem(target.uri(), message);
        return new CoverEmbedder.Outcome(CoverEmbedder.Status.FAILED, message, null,
                target.info.source(), target.info.source(), Collections.singletonList(message));
    }

    private void restamp(Target target, CoverEmbedder.Outcome result) {
        if (result.before().equals(result.after())) return;
        try {
            TrackCredits credits = new TrackCredits(app);
            String key = target.uri().toString();
            Library.Scan shown = credits.apply(new Library.Scan(Collections.singletonList(target.raw),
                    Collections.singletonMap(key, target.raw), "", Collections.singletonMap(key, target.info)));
            credits.restamp(result.before(), result.after());
            Track track = shown.tracks().get(0);
            AutoLibrary.restamp(app, target.raw, result.before(), result.after(), shown.info(track).recordingId(), track);
        } catch (IOException | RuntimeException e) {
            Log.w("AkulaCoverEdit", "Could not restamp saved song information after cover edit", e);
        }
    }
}
