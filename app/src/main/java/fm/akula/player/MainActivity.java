package fm.akula.player;

import android.Manifest;
import android.app.RecoverableSecurityException;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.OperationCanceledException;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.Lifecycle;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class MainActivity extends ComponentActivity {
    private static final int AUDIO_REQUEST = 10, FOLDER_REQUEST = 11, DELETE_REQUEST = 12, COVER_WRITE_REQUEST = 13;
    private static final String[] DESTINATIONS = {"Library", "Playlists", "Discover"};
    private static final String CREDIT_WARNING = "Couldn't read saved song details. Showing the original file details.";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService disk = Executors.newSingleThreadExecutor();
    private final ContentObserver observer = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) {
            main.removeCallbacks(debouncedScan);
            main.postDelayed(debouncedScan, 500);
        }
    };
    private final Runnable debouncedScan = this::refresh;
    private final Runnable folderPoll = new Runnable() {
        @Override public void run() {
            if (started && tree() != null) {
                refresh();
                main.postDelayed(this, 30_000);
            }
        }
    };
    private CancellationSignal scan;
    private boolean started, rescan, observing, creditReadFailed;
    private List<Track> tracks = Collections.emptyList();
    private Map<String, Track> byUri = Collections.emptyMap();
    private String warning = "";
    private SharedPreferences prefs;
    private Ui ui;
    PlayerBar player;
    PlaylistsPage playlists;
    DiscoverPage discover;
    private LibraryPage library;
    private HiddenTracks hidden;
    private Exclusions exclusions;
    private TrackCredits credits;
    private AutoLibrary autoLibrary;
    private Library.Scan lastRawScan;
    private final Runnable republishCredits = this::applyLastScan;
    private boolean creditsDirty;
    private String lookupWarning = "";
    private LinearLayout root;
    private FrameLayout content;
    private final LinearLayout[] pages = new LinearLayout[DESTINATIONS.length];
    private final View[] screens = new View[DESTINATIONS.length];
    private final Button[] tabs = new Button[DESTINATIONS.length];
    private int tab;
    /** A confirmed delete; {@code uris} starts with the track URI, then any folder URIs that alias it. */
    private record Deletion(Uri uri, String title, ArrayList<String> uris) {}
    private Deletion pendingDelete;
    private PendingCovers covers;
    private String pendingCover;
    private Consumer<CoverEmbedder.Outcome> coverCallback;
    private TrackDetailsDialog info;
    /** The song whose recording or lyrics are being looked up. */
    private record Lookup(String uri, boolean lyrics) {}
    private Lookup lookup;
    private final OnBackPressedCallback backCallback = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() {
            if (tab == 0) library.back(); else playlists.back();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getOnBackPressedDispatcher().addCallback(this, backCallback);
        prefs = getSharedPreferences("library", MODE_PRIVATE);
        covers = PendingCovers.attach(this);
        ui = new Ui(this);
        hidden = new HiddenTracks(this);
        exclusions = new Exclusions(this);
        credits = new TrackCredits(this);
        autoLibrary = AutoLibrary.withAllDiagnostics(this, credits, this::creditsChanged, this::lyricsChanged, this::lookupFailed,
                (track, info) -> { looking(track, false); return TrackDetailsDialog.web.identify(track, info); },
                track -> { looking(track, true); return TrackDetailsDialog.web.words(getApplicationContext(), lyricQuery(track)); });
        autoLibrary.whenIdle(() -> nextLookup(null));
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        boolean compact = ui.shortLandscape();
        root = ui.col();
        root.setBackgroundColor(Ui.BG);
        root.setFocusableInTouchMode(true);
        LinearLayout brand = ui.row();
        ui.pad(brand, 16, 6);
        brand.addView(ui.marker(Glyph.Mark.WAVE, 22, Ui.MINT), ui.dp(26), Ui.WRAP);
        TextView wordmark = ui.text("akula.fm", 20, Ui.INK);
        wordmark.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        ui.pad(wordmark, 8, 0);
        ui.grow(brand, wordmark);
        TextView local = ui.text("LOCAL PLAYER", 12, Ui.SOFT);
        local.setLetterSpacing(.12f);
        brand.addView(local);
        brand.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        root.addView(brand);
        content = new FrameLayout(this);
        ui.fill(root, content);
        for (int i = 0; i < pages.length; i++) {
            pages[i] = ui.col();
            ui.pad(pages[i], compact ? 12 : 16, compact ? 2 : 4);
        }
        player = new PlayerBar(this, ui);
        player.onDetails(track -> info(track, true));
        playlists = new PlaylistsPage(this, ui, pages[1]);
        library = new LibraryPage(this, ui, pages[0]);
        discover = new DiscoverPage(this, ui);
        discover.build(pages[2], state == null ? "" : state.getString("discover", ""));
        for (int i = 0; i < screens.length; i++) {
            screens[i] = i == 0 && compact ? pages[i] : ui.pageViewport(pages[i]);
            screens[i].setVisibility(View.GONE);
            screens[i].setAccessibilityPaneTitle(DESTINATIONS[i]);
            content.addView(screens[i], Ui.MATCH, Ui.MATCH);
        }
        LinearLayout dock = compact ? ui.row() : ui.col();
        ui.pad(dock, compact ? 6 : 8, compact ? 2 : 4);
        LinearLayout nav = ui.row();
        nav.setBackground(ui.shape(Ui.PANEL, 16));
        ui.pad(nav, 3, 3);
        Glyph.Mark[] marks = {Glyph.Mark.LIBRARY, Glyph.Mark.PLAYLIST, Glyph.Mark.DISCOVER};
        for (int i = 0; i < tabs.length; i++) {
            int n = i;
            tabs[i] = ui.tab(DESTINATIONS[i], marks[i], i, tabs.length, () -> show(n));
            if (i > 0) Ui.readAfter(tabs[i], tabs[i - 1]);
            ui.grow(nav, tabs[i]);
        }
        player.beforeNavigation(tabs[0]);
        LinearLayout.LayoutParams mini = new LinearLayout.LayoutParams(compact ? 0 : Ui.MATCH, Ui.WRAP, compact ? 2 : 0);
        if (compact) mini.setMarginEnd(ui.dp(6)); else mini.bottomMargin = ui.dp(4);
        dock.addView(player.view, mini);
        dock.addView(nav, new LinearLayout.LayoutParams(compact ? 0 : Ui.MATCH, Ui.WRAP, compact ? 3 : 0));
        root.addView(dock);
        boolean showBrand = !compact && getResources().getConfiguration().screenHeightDp >= (ui.largeType() ? 650 : 500);
        brand.setVisibility(showBrand ? View.VISIBLE : View.GONE);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
                    | WindowInsetsCompat.Type.ime());
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            boolean typing = insets.isVisible(WindowInsetsCompat.Type.ime());
            brand.setVisibility(showBrand && !typing ? View.VISIBLE : View.GONE);
            dock.setVisibility(typing ? View.GONE : View.VISIBLE);
            return WindowInsetsCompat.CONSUMED;
        });
        setContentView(root);
        if (state != null) {
            library.restore(state.getInt("mode"), state.getString("group", ""), state.getString("filter", ""));
            playlists.id = state.getLong("playlist", -1);
            playlists.name = state.getString("playlistName", "");
            pendingCover = state.getString("coverRequest");
            ArrayList<String> uris = state.getStringArrayList("deleteUris");
            if (uris != null && !uris.isEmpty())
                pendingDelete = new Deletion(Uri.parse(uris.get(0)), state.getString("deleteTitle", ""), uris);
        }
        show(state == null ? 0 : state.getInt("tab"));
        root.requestFocus();
    }
    private void show(int n) {
        if (tab == 2 && n != 2) stopPreview();
        if (tab != n && root.isAttachedToWindow()) {
            // A touch that began on the outgoing page must not finish on its hidden editor.
            long now = SystemClock.uptimeMillis();
            MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
            try { content.dispatchTouchEvent(cancel); }
            finally { cancel.recycle(); }
            // Hiding the IME alone leaves its previous input connection active.
            if (screens[tab].hasFocus() || getCurrentFocus() == null) root.requestFocus();
        }
        View focus = getCurrentFocus();
        if (focus != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
        tab = n;
        for (int i = 0; i < screens.length; i++) {
            pages[i].setDescendantFocusability(i == n
                    ? ViewGroup.FOCUS_BEFORE_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            screens[i].setVisibility(i == n ? View.VISIBLE : View.GONE);
            tabs[i].setSelected(i == n);
        }
        if (n == 0) library.render();
        if (n == 1) playlists.refresh();
        if (n == 2) DownloaderRuntime.warmUp(getApplicationContext());
        syncBack();
    }
    /** Opens Discover and searches for more songs by a library artist or from an album. */
    void discover(String q) {
        discover.search(q);
        show(2);
    }
    void stopPreview() { discover.stopPreview(); }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
        state.putInt("mode", library.mode);
        state.putString("group", library.group);
        state.putString("filter", library.query());
        state.putLong("playlist", playlists.id);
        state.putString("playlistName", playlists.name);
        state.putString("discover", discover.query());
        state.putString("coverRequest", pendingCover);
        if (pendingDelete != null) {
            state.putStringArrayList("deleteUris", pendingDelete.uris());
            state.putString("deleteTitle", pendingDelete.title());
        }
    }
    void syncBack() {
        if (library != null && playlists != null)
            backCallback.setEnabled((tab == 0 && !library.group.isEmpty()) || (tab == 1 && playlists.id != -1));
    }

    @Override protected void onStart() { super.onStart(); started = true; player.connect(); }
    @Override protected void onResume() { super.onResume(); observe(); refresh(); }
    @Override protected void onStop() {
        started = false;
        stopPreview();
        unobserve();
        main.removeCallbacks(debouncedScan);
        main.removeCallbacks(folderPoll);
        main.removeCallbacks(republishCredits);
        creditsDirty = false;
        autoLibrary.pause();
        lookup = null;
        if (scan != null) { scan.cancel(); scan = null; }
        rescan = false;
        player.disconnect();
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (info != null) info.close();
        PendingCovers.detach(this);
        autoLibrary.close();
        discover.close();
        player.artwork.close();
        playlists.close();
        disk.shutdownNow();
        super.onDestroy();
    }
    private String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
    }
    boolean canReadAudio() { return checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED; }
    String lookupWarning() { return lookupWarning; }

    private void lookupFailed(String text) {
        if (!started || text.equals(lookupWarning)) return;
        lookupWarning = text;
        library.render();
    }
    private void looking(Track track, boolean lyrics) {
        Lookup next = new Lookup(track.uri().toString(), lyrics);
        main.post(() -> nextLookup(next));
    }
    /** What the last lookup found has been saved once the next one starts, or none is left. */
    private void nextLookup(Lookup next) {
        Lookup last = lookup;
        lookup = started ? next : null;
        if (last != null && started && info != null) info.lookedUp(last.uri, last.lyrics);
    }
    private void lyricsChanged() {
        if (started && player != null) player.refreshLyrics();
        if (started && info != null) info.refreshLyrics();
    }
    AutoLyrics.Text lyricsFor(String mediaId) {
        Track track = trackFor(mediaId);
        if (track == null) return null;
        String id = credits.recordingId(track);
        return id.isEmpty() ? null : autoLibrary.lyrics(track, id);
    }
    private Track lyricQuery(Track track) {
        long ms = credits.recordingDuration(track);
        return ms <= 0 || ms == track.duration() ? track : new Track(track.uri(), track.title(), track.artist(), track.album(), ms);
    }
    private void creditsChanged() {
        if (!started) return;
        if (!main.hasCallbacks(republishCredits)) main.postDelayed(republishCredits, 180);
    }
    private void applyLastScan() {
        if (!started || lastRawScan == null) return;
        if (scan != null) { creditsDirty = true; return; }
        Library.Scan raw = lastRawScan;
        CancellationSignal task = new CancellationSignal();
        scan = task;
        disk.execute(() -> applyCredits(task, raw, true));
    }
    void requestAudio() {
        if (prefs.getBoolean("askedAudio", false) && !shouldShowRequestPermissionRationale(permission()) && !canReadAudio()) {
            ui.confirm("LIBRARY", "Audio access",
                    "Allow music and audio in app permissions, or use Folders to grant access to one folder.", "App settings",
                    () -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null))));
            return;
        }
        prefs.edit().putBoolean("askedAudio", true).apply();
        requestPermissions(new String[]{permission()}, AUDIO_REQUEST);
    }
    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != AUDIO_REQUEST) return;
        if (!canReadAudio()) message("Device audio access not granted. You can still choose a folder.");
        observe();
        refresh();
    }
    private Uri tree() {
        String uri = prefs.getString("tree", "");
        return uri.isEmpty() ? null : Uri.parse(uri);
    }
    void folders() {
        Uri selected = tree();
        int removed = hiddenCount();
        Ui.Card card = ui.card("LIBRARY", "Music folders");
        LinearLayout body = card.body;
        body.addView(ui.text("Music and Downloads are read automatically when Android indexes audio.", 14, Ui.SOFT));
        ui.gap(body, 16);
        LinearLayout folder = ui.block(16);
        LinearLayout current = ui.row();
        current.setScreenReaderFocusable(true);
        ImageView badge = ui.marker(Glyph.Mark.FOLDER, 22, Ui.MINT);
        badge.setBackground(ui.shape(Ui.BG, 12));
        current.addView(badge, ui.dp(44), ui.dp(44));
        LinearLayout names = ui.col();
        names.setPaddingRelative(ui.dp(12), 0, 0, 0);
        names.addView(ui.text("Extra folder", 13, Ui.SOFT));
        TextView name = ui.text(selected == null ? "None" : Exclusions.label(DocumentsContract.getTreeDocumentId(selected)), 17, Ui.INK);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        names.addView(name);
        ui.grow(current, names);
        folder.addView(current);
        ui.gap(folder, 12);
        folder.addView(ui.text("If some songs don't show up, choose the subfolder they're saved in.",
                13, Ui.SOFT));
        ui.gap(folder, 14);
        Button choose = ui.pill("Choose folder", true, card.closing(this::chooseFolder));
        if (selected == null) folder.addView(ui.pills(choose));
        else {
            Button remove = ui.pill("Remove folder", false, card.closing(() -> setFolder(null)));
            remove.setBackground(ui.press(Ui.BG, 14));
            folder.addView(ui.pills(choose, remove));
        }
        body.addView(folder);
        ui.gap(body, 8);
        LinearLayout hiding = ui.block(0);
        new ExclusionSettings(this, ui, exclusions).addTo(hiding, card.dialog::dismiss);
        ui.link(hiding, removed > 0 ? "Removed recordings (" + removed + ")" : "Removed recordings",
                "Add back songs you removed", card.closing(this::removedRecordings));
        body.addView(hiding);
        ui.gap(body, 12);
        body.addView(ui.text("Only import media you have permission to download.", 13, Ui.SOFT));
        card.action("Close", false, null);
        card.show();
    }
    int hiddenCount() { return hidden == null ? 0 : hidden.count(); }
    int excludedCount() { return exclusions == null ? 0 : exclusions.excluded(); }
    Library.Scan rawScan() { return lastRawScan; }
    void exclusionsChanged(String note) {
        if (lastRawScan != null) applyLastScan(); else refresh();
        message(note);
    }
    void songDetails(Track track) { info(track, false); }
    private void info(Track track, boolean edit) {
        // Edits are matched to the file's own tags, so wait until the first load has read them.
        if (lastRawScan == null || !lastRawScan.byUri().containsKey(track.uri().toString())) {
            message("Still reading this song. Try again in a moment.");
            return;
        }
        if (info != null) return;
        info = new TrackDetailsDialog(this, ui, credits, autoLibrary);
        info.show(track, edit);
    }
    void infoClosed(TrackDetailsDialog closed) {
        if (info != closed) return;
        info = null;
        player.refreshLyrics();
    }
    /** Whether saved choices are still being applied, or the library read again. */
    boolean refreshing() { return scan != null || main.hasCallbacks(republishCredits); }
    void embedTrackCover(Track track, Artwork.Cover cover, Consumer<CoverEmbedder.Outcome> callback) {
        if (track == null || (cover == null && !PendingCovers.has(this, track.uri()))) {
            CoverEmbedder.Outcome failed = new CoverEmbedder.Outcome(
                    CoverEmbedder.Status.FAILED, "Could not embed cover: missing track or image.",
                    null, null, null, Collections.singletonList("Missing track or cover data."));
            if (callback != null) callback.accept(failed);
            message(failed.message());
            return;
        }
        String uriKey = track.uri().toString();
        Library.Scan rawScan = lastRawScan;
        Track rawTrack = rawScan == null ? null : rawScan.byUri().get(uriKey);
        Library.Info info = rawTrack == null ? null : rawScan.info(rawTrack);
        TrackCredits.State state = credits.state(track);
        if (rawTrack == null && state != null) {
            rawTrack = state.raw();
            info = state.rawInfo();
        }
        if (rawTrack == null || info == null) {
            CoverEmbedder.Outcome failed = new CoverEmbedder.Outcome(
                    CoverEmbedder.Status.FAILED, "Track metadata is unavailable. Try again in a moment.",
                    null, null, null, Collections.singletonList("Track not found in latest library scan."));
            if (callback != null) callback.accept(failed);
            message(failed.message());
            return;
        }
        covers.submit(new PendingCovers.Request(new PendingCovers.Target(rawTrack, info), cover), callback);
    }
    void coverResult(PendingCovers.Request request, CoverEmbedder.Outcome outcome,
                     Consumer<CoverEmbedder.Outcome> callback) {
        if (callback != null) callback.accept(outcome);
        if (outcome.status() == CoverEmbedder.Status.NEEDS_CONSENT && outcome.consent() != null) {
            if (pendingCover == null && getLifecycle().getCurrentState() == Lifecycle.State.RESUMED) {
                pendingCover = request.id();
                coverCallback = callback;
                try {
                    startIntentSenderForResult(outcome.consent(), COVER_WRITE_REQUEST, null, 0, 0, 0);
                    return;
                } catch (IntentSender.SendIntentException | RuntimeException e) {
                    pendingCover = null;
                    coverCallback = null;
                    covers.consent(request.id(), "Could not request permission to update this audio file.", callback);
                    return;
                }
            }
            covers.consent(request.id(), "Android write permission is required. Retry in Info.", callback);
            return;
        }
        if (outcome.status() == CoverEmbedder.Status.EMBEDDED || PendingCovers.has(this, request.target().uri()))
            player.artwork.saved(request.target().uri());
        if (outcome.status() == CoverEmbedder.Status.EMBEDDED) refresh();
        if (info != null && callback == null) info.refreshCover();
        // Info shows by itself that the cover it just saved is there.
        boolean shown = info != null && callback != null && (outcome.status() == CoverEmbedder.Status.EMBEDDED
                || outcome.status() == CoverEmbedder.Status.DEFERRED);
        if (started && !shown) message(outcome.message());
    }
    void refreshCredits() {
        if (lastRawScan != null) applyLastScan(); else refresh();
    }
    void hideTrack(Track track, Library.Info info) {
        hidden.hide(track, info);
        if (lastRawScan != null) applyLastScan(); else refresh();
        message("Removed from library. Restore it in Folders.");
    }
    void deleteTrack(Track track) {
        ui.confirm("SONG", "Delete from device?", track.title() + " will be permanently deleted from this device.", "Delete", () -> {
            Deletion request = new Deletion(track.uri(), track.title(), Library.addresses(byUri, track.uri()));
            disk.execute(() -> deleteFile(request, true));
        });
    }
    /** Runs on {@code disk}. {@code ask} allows one system prompt for media the app didn't save itself. */
    private void deleteFile(Deletion request, boolean ask) {
        Uri uri = request.uri();
        boolean media = MediaStore.AUTHORITY.equals(uri.getAuthority()), done;
        IntentSender consent = null;
        try {
            done = media ? getContentResolver().delete(uri, null, null) > 0 || gone(uri)
                    : DocumentsContract.deleteDocument(getContentResolver(), uri);
        } catch (FileNotFoundException e) {
            done = true;
        } catch (SecurityException e) {
            done = media && gone(uri);
            if (!done && media && ask) consent = consent(uri, e);
        } catch (RuntimeException e) {
            done = false;
        }
        if (done) {
            covers.deleted(uri);
            Artwork.forget(this, uri);
        }
        boolean deleted = done;
        IntentSender sender = consent;
        String failure = !media && checkCallingOrSelfUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                != PackageManager.PERMISSION_GRANTED ? "Choose the folder again to allow deleting." : "Couldn't delete " + request.title() + ".";
        main.post(() -> {
            if (isDestroyed()) return;
            if (deleted) cleanUp(request);
            else if (sender != null) prompt(request, sender);
            else message(failure);
        });
    }
    private IntentSender consent(Uri uri, SecurityException e) {
        try {
            if (Build.VERSION.SDK_INT >= 30)
                return MediaStore.createDeleteRequest(getContentResolver(), Collections.singletonList(uri)).getIntentSender();
            return e instanceof RecoverableSecurityException r ? r.getUserAction().getActionIntent().getIntentSender() : null;
        } catch (RuntimeException failed) { return null; }
    }
    /** MediaStore reports a missing row as a SecurityException, so check whether it's already gone. */
    boolean gone(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{MediaStore.Audio.Media._ID}, null, null, null)) {
            return c != null && c.getCount() == 0;
        } catch (RuntimeException e) { return false; }
    }
    private void prompt(Deletion request, IntentSender sender) {
        pendingDelete = request;
        try { startIntentSenderForResult(sender, DELETE_REQUEST, null, 0, 0, 0); }
        catch (IntentSender.SendIntentException e) {
            pendingDelete = null;
            message("Couldn't delete " + request.title() + ".");
        }
    }
    private void cleanUp(Deletion request) {
        player.remove(request.uri().toString());
        playlists.removeEverywhere(request.uris());
        message("Deleted " + request.title());
        refresh();
    }
    private void removedRecordings() {
        List<HiddenTracks.Entry> removed = hidden.entries(lastRawScan);
        if (removed.isEmpty()) {
            ui.notice("LIBRARY", "Removed recordings",
                    "No removed recordings. Open More options on any song in Library to remove recordings from your songs list. Audio files stay on your device.");
            return;
        }
        Ui.Card card = ui.card("LIBRARY", "Removed recordings");
        for (HiddenTracks.Entry entry : removed) {
            LinearLayout row = card.option(entry.title(), entry.detail(), () -> restoreTrack(entry));
            TextView action = ui.text("Add back", 13, Ui.MINT);
            action.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            action.setPadding(ui.dp(12), 0, 0, 0);
            row.addView(action);
        }
        card.action("Close", false, null);
        card.action("Add all back", true, this::restoreAllTracks);
        card.show();
    }
    private void restoreTrack(HiddenTracks.Entry entry) {
        if (!hidden.restore(entry.key())) return;
        if (lastRawScan != null) applyLastScan(); else refresh();
        message("Added back: " + entry.title());
    }
    private void restoreAllTracks() {
        if (hidden.restoreAll() == 0) return;
        if (lastRawScan != null) applyLastScan(); else refresh();
        message("Added all removed recordings back to library.");
    }
    private void chooseFolder() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        pick.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        pick.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:Download"));
        try { startActivityForResult(pick, FOLDER_REQUEST); }
        catch (ActivityNotFoundException e) { message("No system folder picker is available."); }
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == COVER_WRITE_REQUEST) {
            if (pendingCover != null) covers.consent(pendingCover,
                    result == RESULT_OK ? null : "Permission to update this audio file was not granted.", coverCallback);
            pendingCover = null;
            coverCallback = null;
            return;
        }
        if (code == DELETE_REQUEST) {
            Deletion request = pendingDelete;
            pendingDelete = null;
            if (request != null && result == RESULT_OK) disk.execute(() -> deleteFile(request, false));
            return;
        }
        if (code != FOLDER_REQUEST || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        int read = Intent.FLAG_GRANT_READ_URI_PERMISSION, modes = data.getFlags() & (read | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            // Keep write access so Delete from device works in this folder; fall back to read if write can't be kept.
            try { getContentResolver().takePersistableUriPermission(uri, modes | read); }
            catch (SecurityException e) { getContentResolver().takePersistableUriPermission(uri, read); }
        } catch (SecurityException e) { message("This folder didn't grant lasting read access. Choose a different folder."); return; }
        setFolder(uri);
    }
    private void setFolder(Uri uri) {
        Uri old = tree();
        prefs.edit().putString("tree", uri == null ? "" : uri.toString()).apply();
        if (old != null && !old.equals(uri)) {
            try { getContentResolver().releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); }
            catch (SecurityException e) { message("The old folder permission was already unavailable."); }
        }
        observe();
        refresh();
    }
    private void unobserve() {
        if (observing) getContentResolver().unregisterContentObserver(observer);
        observing = false;
    }
    private void observe() {
        unobserve();
        main.removeCallbacks(folderPoll);
        if (!started) return;
        if (canReadAudio()) {
            getContentResolver().registerContentObserver(Uri.parse("content://media"), true, observer);
            observing = true;
        }
        Uri folder = tree();
        if (folder != null) {
            try {
                getContentResolver().registerContentObserver(DocumentsContract.buildChildDocumentsUriUsingTree(
                        folder, DocumentsContract.getTreeDocumentId(folder)), true, observer);
                observing = true;
            } catch (SecurityException e) { message("Folder access was revoked. Choose the folder again."); }
            main.postDelayed(folderPoll, 30_000);
        }
    }
    void refresh() {
        if (!started) return;
        if (scan != null) { rescan = true; return; }
        CancellationSignal task = new CancellationSignal();
        scan = task;
        boolean allowed = canReadAudio();
        Uri folder = tree();
        boolean blank = tracks.isEmpty();
        if (blank) library.update(tracks, warning, true);
        disk.execute(() -> {
            try {
                Library.tagCache.open(new File(getCacheDir(), "embedded-tags"));
                // Opening many new files can take minutes. Don't keep an empty page waiting for it.
                Library.Scan raw = Library.read(getContentResolver(), allowed, folder, task,
                        blank ? listed -> applyCredits(task, listed, false) : null);
                task.throwIfCanceled();
                applyCredits(task, raw, true);
            } catch (OperationCanceledException e) {
                // The next scan continues from the tags saved below.
            } finally { Library.tagCache.save(); }
        });
    }
    /** A scan is incomplete until the files that need it have been opened for their tags. */
    private void applyCredits(CancellationSignal task, Library.Scan raw, boolean complete) {
        if (task.isCanceled()) return;
        Library.Scan visible = hidden.filter(exclusions.filter(raw));
        try { publish(task, raw, visible, credits.apply(visible), complete, false); }
        catch (IOException e) {
            String notice = visible.warning().isEmpty() ? CREDIT_WARNING : visible.warning() + "\n" + CREDIT_WARNING;
            publish(task, raw, visible, new Library.Scan(visible.tracks(), visible.byUri(), notice, visible.credits()), complete, true);
        }
    }
    private void publish(CancellationSignal task, Library.Scan raw, Library.Scan visible, Library.Scan result,
                         boolean complete, boolean failedCredits) {
        main.post(() -> {
            if (!started || scan != task) return;
            tracks = result.tracks();
            byUri = result.byUri();
            warning = result.warning();
            playlists.library(result);
            discover.library(raw);
            library.update(result, !complete);
            player.refreshMetadata();
            if (!complete) return;
            scan = null;
            lastRawScan = raw;
            if (!failedCredits) autoLibrary.submit(visible, result);
            if (!failedCredits) {
                covers.library(raw);
                CoverMigration.start(this);
            }
            if (failedCredits && !creditReadFailed) message(CREDIT_WARNING);
            creditReadFailed = failedCredits;
            if (rescan) { rescan = false; creditsDirty = false; refresh(); }
            else if (creditsDirty) { creditsDirty = false; creditsChanged(); }
            if (info != null) info.refresh();
        });
    }
    Track trackFor(String mediaId) { return mediaId == null ? null : byUri.get(mediaId); }
    void message(String text) { if (!isDestroyed()) Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
