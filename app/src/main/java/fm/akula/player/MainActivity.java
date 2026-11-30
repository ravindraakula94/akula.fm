package fm.akula.player;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.OperationCanceledException;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends ComponentActivity {
    private static final int AUDIO_REQUEST = 10, FOLDER_REQUEST = 11;
    private static final String[] DESTINATIONS = {"Library", "Playlists", "Discover"};
    private static final String CREDIT_WARNING = "Couldn't read saved song details. Showing the original file details.";
    private static final int LOOKUP_OFF = 1, LOOKUP_CREDITS = 2, LOOKUP_WITH_LYRICS = 3;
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
    private LibraryPage library;
    private DiscoverPage discover;
    private TrackCredits credits;
    private AutoLibrary autoLibrary;
    private Library.Scan lastRawScan;
    private final Runnable republishCredits = this::applyLastScan;
    private boolean creditsDirty;
    private int lookupMode;
    private String lookupWarning = "";
    private SongInfo songInfo;
    private final View[] screens = new View[DESTINATIONS.length];
    private final Button[] tabs = new Button[DESTINATIONS.length];
    private int tab;
    private final OnBackPressedCallback backCallback = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() {
            if (tab == 0) library.back(); else playlists.back();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getOnBackPressedDispatcher().addCallback(this, backCallback);
        prefs = getSharedPreferences("library", MODE_PRIVATE);
        lookupMode = prefs.getInt("autoLookupMode", 0);
        ui = new Ui(this);
        credits = new TrackCredits(this);
        autoLibrary = new AutoLibrary(this, credits, this::creditsChanged, this::lyricsChanged, this::lookupFailed,
                RecordingMatcher::identify, (track, online) -> AutoLyrics.lookup(getApplicationContext(), lyricQuery(track), online));
        songInfo = new SongInfo(this, ui, credits);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        boolean compact = ui.shortLandscape();
        LinearLayout root = ui.col();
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
        FrameLayout content = new FrameLayout(this);
        ui.fill(root, content);
        LinearLayout[] pages = new LinearLayout[screens.length];
        for (int i = 0; i < pages.length; i++) {
            pages[i] = ui.col();
            ui.pad(pages[i], compact ? 12 : 16, compact ? 2 : 4);
        }
        player = new PlayerBar(this, ui);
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
        }
        show(state == null ? 0 : state.getInt("tab"));
        root.requestFocus();
    }
    private void show(int n) {
        View focus = getCurrentFocus();
        if (focus != null) getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
        tab = n;
        for (int i = 0; i < screens.length; i++) {
            screens[i].setVisibility(i == n ? View.VISIBLE : View.GONE);
            tabs[i].setSelected(i == n);
        }
        if (n == 0) library.render();
        if (n == 1) playlists.refresh();
        syncBack();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("tab", tab);
        state.putInt("mode", library.mode);
        state.putString("group", library.group);
        state.putString("filter", library.query());
        state.putLong("playlist", playlists.id);
        state.putString("playlistName", playlists.name);
        state.putString("discover", discover.query());
    }
    void syncBack() {
        if (library != null && playlists != null)
            backCallback.setEnabled((tab == 0 && !library.group.isEmpty()) || (tab == 1 && playlists.id != -1));
    }

    @Override protected void onStart() { super.onStart(); started = true; player.connect(); }
    @Override protected void onResume() { super.onResume(); observe(); refresh(); }
    @Override protected void onStop() {
        started = false;
        unobserve();
        main.removeCallbacks(debouncedScan);
        main.removeCallbacks(folderPoll);
        main.removeCallbacks(republishCredits);
        creditsDirty = false;
        autoLibrary.pause();
        if (scan != null) { scan.cancel(); scan = null; }
        rescan = false;
        player.disconnect();
        super.onStop();
    }
    @Override protected void onDestroy() {
        autoLibrary.close();
        songInfo.close();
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
    boolean lookupNotConfigured() { return lookupMode == 0; }
    boolean identificationEnabled() { return lookupMode == LOOKUP_CREDITS || lookupMode == LOOKUP_WITH_LYRICS; }
    String lookupWarning() { return lookupWarning; }

    void lookupSettings() {
        LinearLayout form = ui.col(); ui.pad(form, 20, 10);
        form.addView(ui.text("Identify new songs and check the existing library while the app is open. "
                + "Apple receives recording search terms such as song title, artist and film. "
                + "MusicBrainz is used only if you choose a manual search. "
                + "Audio files, folder paths, playlists and your YouTube key are never sent.", 15, Ui.INK));
        CheckBox identify = new CheckBox(this);
        identify.setText("Automatically identify recordings"); identify.setTextColor(Ui.INK);
        identify.setChecked(lookupNotConfigured() || identificationEnabled());
        form.addView(identify); ui.gap(form, 6);
        CheckBox lyrics = new CheckBox(this);
        lyrics.setText("Fetch online lyrics I have permission to save and display"); lyrics.setTextColor(Ui.INK);
        lyrics.setChecked(lookupMode == LOOKUP_WITH_LYRICS); lyrics.setEnabled(identify.isChecked());
        form.addView(lyrics);
        form.addView(ui.text("Embedded lyrics need no lyrics service. If enabled, LRCLIB also receives the "
                + "confirmed title, artist, album and duration. Available sing-along text is stored in this app.", 14, Ui.SOFT));
        identify.setOnCheckedChangeListener((button, checked) -> {
            lyrics.setEnabled(checked);
            if (!checked) lyrics.setChecked(false);
        });
        ScrollView scroll = new ScrollView(this); scroll.addView(form);
        new AlertDialog.Builder(this).setTitle("Automatic song info").setView(scroll).setNegativeButton("Cancel", null)
                .setPositiveButton("Save", (d, w) -> {
                    int next = !identify.isChecked() ? LOOKUP_OFF : lyrics.isChecked() ? LOOKUP_WITH_LYRICS : LOOKUP_CREDITS;
                    if (next != lookupMode) {
                        autoLibrary.pause();
                        lookupMode = next;
                        prefs.edit().putInt("autoLookupMode", next).apply();
                        player.refreshLyrics();
                    }
                    lookupWarning = "";
                    library.render(); refresh();
                }).show();
    }

    private void lookupFailed(String text) {
        if (!started || !identificationEnabled() || text.equals(lookupWarning)) return;
        lookupWarning = text;
        library.render();
    }
    private void lyricsChanged() {
        if (started && player != null) player.refreshLyrics();
    }
    AutoLyrics.Text lyricsFor(String mediaId) {
        Track track = trackFor(mediaId);
        if (!identificationEnabled() || track == null) return null;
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
        disk.execute(() -> applyCredits(task, raw));
    }
    void requestAudio() {
        if (prefs.getBoolean("askedAudio", false) && !shouldShowRequestPermissionRationale(permission()) && !canReadAudio()) {
            new AlertDialog.Builder(this).setTitle("Audio access")
                    .setMessage("Allow music and audio in app permissions, or use Folders to grant access to one folder.")
                    .setPositiveButton("App settings", (d,w) -> startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null)))).setNegativeButton("Cancel", null).show();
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
        String name = selected == null ? "None" : DocumentsContract.getTreeDocumentId(selected);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Music folders")
                .setMessage("Music and Downloads are read automatically when Android indexes audio. "
                        + "For other audio, select the subfolder where your downloads are saved (for example Download/Seal)."
                        + "\n\nExtra folder: " + name + "\n\nOnly import media you have permission to download.")
                .setPositiveButton("Choose folder", (d,w) -> chooseFolder()).setNegativeButton("Close", null);
        if (selected != null) dialog.setNeutralButton("Remove folder", (d,w) -> setFolder(null));
        dialog.show();
    }
    private void chooseFolder() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        pick.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        pick.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(
                "com.android.externalstorage.documents", "primary:Download"));
        try { startActivityForResult(pick, FOLDER_REQUEST); }
        catch (ActivityNotFoundException e) { message("No system folder picker is available."); }
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != FOLDER_REQUEST || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) { message("This folder didn't grant lasting read access. Choose a different folder."); return; }
        setFolder(uri);
    }
    private void setFolder(Uri uri) {
        Uri old = tree();
        prefs.edit().putString("tree", uri == null ? "" : uri.toString()).apply();
        if (old != null && !old.equals(uri)) {
            try { getContentResolver().releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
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
        if (tracks.isEmpty()) library.update(tracks, warning, true);
        disk.execute(() -> {
            Library.Scan raw;
            try {
                raw = Library.read(getContentResolver(), allowed, folder, task);
                task.throwIfCanceled();
            } catch (OperationCanceledException e) { return; }
            applyCredits(task, raw);
        });
    }
    private void applyCredits(CancellationSignal task, Library.Scan raw) {
        if (task.isCanceled()) return;
        try { publish(task, raw, credits.apply(raw), false); }
        catch (IOException e) {
            String notice = raw.warning().isEmpty() ? CREDIT_WARNING : raw.warning() + "\n" + CREDIT_WARNING;
            publish(task, raw, new Library.Scan(raw.tracks(), raw.byUri(), notice, raw.credits()), true);
        }
    }
    private void publish(CancellationSignal task, Library.Scan raw, Library.Scan result, boolean failedCredits) {
        main.post(() -> {
            if (!started || scan != task) return;
            scan = null;
            lastRawScan = raw;
            tracks = result.tracks();
            byUri = result.byUri();
            warning = result.warning();
            playlists.library(byUri);
            library.update(result, false);
            player.refreshMetadata();
            if (!failedCredits && identificationEnabled()) autoLibrary.submit(raw, result, lookupMode == LOOKUP_WITH_LYRICS);
            if (failedCredits && !creditReadFailed) message(CREDIT_WARNING);
            creditReadFailed = failedCredits;
            if (rescan) { rescan = false; creditsDirty = false; refresh(); }
            else if (creditsDirty) { creditsDirty = false; creditsChanged(); }
        });
    }
    Track trackFor(String mediaId) { return mediaId == null ? null : byUri.get(mediaId); }
    void songInfo(String mediaId) {
        Track track = trackFor(mediaId);
        if (track == null) message("This track isn't in the library. Refresh Library or check audio access.");
        else songInfo.show(track);
    }
    void message(String text) { if (!isDestroyed()) Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
