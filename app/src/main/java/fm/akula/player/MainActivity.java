package fm.akula.player;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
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
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends ComponentActivity {
    private static final int AUDIO_REQUEST = 10, FOLDER_REQUEST = 11;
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
    private boolean started, rescan, observing;
    private List<Track> tracks = Collections.emptyList();
    private String warning = "";
    private SharedPreferences prefs;
    private Ui ui;
    PlayerBar player;
    PlaylistsPage playlists;
    private LibraryPage library;
    private DiscoverPage discover;
    private final LinearLayout[] pages = new LinearLayout[3];
    private final Button[] tabs = new Button[3];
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
        ui = new Ui(this);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        LinearLayout root = ui.col();
        root.setBackgroundColor(Ui.BG);
        root.setFocusableInTouchMode(true);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout()
                    | WindowInsetsCompat.Type.ime());
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        LinearLayout brand = ui.row();
        ui.pad(brand, 16, 6);
        ui.grow(brand, ui.text("akula.fm", 19, Ui.MINT));
        TextView local = ui.text("LOCAL PLAYER", 12, Ui.SOFT);
        local.setLetterSpacing(.12f);
        brand.addView(local);
        root.addView(brand);
        FrameLayout content = new FrameLayout(this);
        ui.fill(root, content);
        for (int i = 0; i < pages.length; i++) {
            pages[i] = ui.col();
            ui.pad(pages[i], 12, 2);
            content.addView(pages[i], Ui.MATCH, Ui.MATCH);
        }
        player = new PlayerBar(this, ui);
        playlists = new PlaylistsPage(this, ui, pages[1]);
        library = new LibraryPage(this, ui, pages[0]);
        discover = new DiscoverPage(this, ui);
        discover.build(pages[2], state == null ? "" : state.getString("discover", ""));
        root.addView(player.view);
        LinearLayout nav = ui.row();
        String[] labels = {"Library", "Playlists", "Discover"};
        for (int i = 0; i < tabs.length; i++) {
            int n = i;
            tabs[i] = ui.button(labels[i], () -> show(n));
            ui.grow(nav, tabs[i]);
        }
        root.addView(nav);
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
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == n ? View.VISIBLE : View.GONE);
            ui.active(tabs[i], i == n);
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
        if (scan != null) { scan.cancel(); scan = null; }
        rescan = false;
        player.disconnect();
        super.onStop();
    }
    @Override protected void onDestroy() {
        discover.close();
        playlists.close();
        disk.shutdownNow();
        super.onDestroy();
    }
    private String permission() {
        return Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
    }
    boolean canReadAudio() { return checkSelfPermission(permission()) == PackageManager.PERMISSION_GRANTED; }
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
            Library.Scan result;
            try { result = Library.read(getContentResolver(), allowed, folder, task); }
            catch (OperationCanceledException e) { return; }
            main.post(() -> {
                if (!started || scan != task) return;
                scan = null;
                tracks = result.tracks();
                warning = result.warning();
                playlists.library(result.byUri());
                library.update(tracks, warning, false);
                if (rescan) { rescan = false; refresh(); }
            });
        });
    }
    void message(String text) { if (!isDestroyed()) Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
