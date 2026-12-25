package fm.akula.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.InsetDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentDialog;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Info: a song's cover, credits and lyrics to read and, in the same sheet, the choices that change them. A choice applies
 * as soon as it's tapped. The sheet follows its song by address, because every change makes a new {@link Track}.
 */
final class TrackDetailsDialog {
    /** What this screen, and the lookups it shows, ask the network for. Tests answer instead. */
    static class Web {
        RecordingMatcher.Report identify(Track raw, Library.Info info) throws InterruptedException {
            return RecordingMatcher.diagnose(raw, info);
        }
        AutoLyrics.Report words(Context context, Track song) throws InterruptedException {
            return AutoLyrics.diagnose(context, song);
        }
        List<RecordingMatcher.Candidate> songs(String query) throws IOException, InterruptedException {
            return RecordingMatcher.search(query);
        }
        RecordingMatcher.Match match(RecordingMatcher.Candidate song) throws InterruptedException {
            return RecordingMatcher.resolve(song);
        }
        List<AutoLyrics.Option> lyrics(String title, String artist, String album, long duration) throws IOException, InterruptedException {
            return AutoLyrics.search(title, artist, album, duration);
        }
        ThumbnailPicker covers(Ui ui, Track song, ThumbnailPicker.Listener listener) {
            return new ThumbnailPicker(ui, song, listener);
        }
    }
    interface Saver { void save(Track raw) throws IOException, InterruptedException; }
    static Web web = new Web();

    final TrackCredits credits;
    private final MainActivity app;
    private final Ui ui;
    private final AutoLibrary lookups;
    /** Closing the sheet stops reads and searches. A choice that was tapped is still saved. */
    private final ExecutorService reads = Executors.newFixedThreadPool(2), saves = Executors.newSingleThreadExecutor();
    private final OnBackPressedCallback steps = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() { if (undo != null) back(); else edit(false); }
    };
    private ComponentDialog dialog;
    private InfoSheet sheet;
    private SongTab songs;
    private LyricsTab lyrics;
    private ThumbnailPicker covers;
    private int width, tab, place, loads;
    private boolean direct, editing, loaded, closed;
    /** What Back undoes first, and what the button at the bottom does instead of Done. */
    private Runnable undo, press;
    private String pressLabel;
    private boolean pressMain;

    private String uri;
    private TrackCredits.State state;
    private RecordingMatcher.Report report;
    private AutoLibrary.SavedLyrics saved;
    private AutoLyrics.Report lyricsReport;
    private Bitmap art;
    private Artwork.Cover original;
    private boolean coverWaits;
    private String coverProblem = "";
    /** The choice being saved, and the song as it will look. Empty and null when there's none. */
    private String saving = "";
    private Track preview;
    /** Set while the library hasn't read a file again after its cover changed. Until then choices would be saved for the old file. */
    private Library.Source rewritten;
    /** 2 while the library still has to drop the old choice, 1 while the new lookup is due. */
    private int retry;
    private boolean retryLyrics;

    TrackDetailsDialog(MainActivity app, Ui ui, TrackCredits credits, AutoLibrary lookups) {
        this.app = app;
        this.ui = ui;
        this.credits = credits;
        this.lookups = lookups;
    }

    /** {@code edit} starts with the choices. Leaving them then closes the sheet, which shows what it was opened over. */
    void show(Track song, boolean edit) {
        uri = song.uri().toString();
        state = credits.state(song);
        if (state == null) state = credits.state(app.trackFor(uri));
        if (state == null) {
            app.message("This song changed. Try opening Info again.");
            closed();
            return;
        }
        direct = edit;
        View root = app.getWindow().getDecorView();
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
        Insets bars = insets == null ? Insets.NONE : insets.getInsets(
                WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
        width = Math.max(1, Math.min(ui.dp(ui.shortLandscape() ? 660 : 500), root.getWidth() - bars.left - bars.right - ui.dp(16)));
        dialog = new ComponentDialog(app);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle("Info");
        sheet = new InfoSheet(ui, width, dialog::dismiss, this::press, this::choose);
        dialog.setContentView(sheet);
        dialog.getOnBackPressedDispatcher().addCallback(steps);
        dialog.setOnDismissListener(d -> closed());
        Window window = dialog.getWindow();
        // Android 16 doesn't always resize the window for the keyboard, so the sheet makes room for it by itself.
        // Android 10 can't tell how tall the keyboard is, but there the window does change.
        boolean resized = Build.VERSION.SDK_INT < 30;
        WindowCompat.setDecorFitsSystemWindows(window, resized);
        window.setSoftInputMode(resized ? WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE : WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        ViewCompat.setOnApplyWindowInsetsListener(sheet, (view, now) -> {
            ViewGroup.MarginLayoutParams place = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
            int keyboard = now.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            if (place.bottomMargin != keyboard) {
                place.bottomMargin = keyboard;
                view.requestLayout();
            }
            return now;
        });
        window.setBackgroundDrawable(new InsetDrawable(new ColorDrawable(Color.TRANSPARENT), 0, ui.dp(6), 0, 0));
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        window.setLayout(width, WindowManager.LayoutParams.MATCH_PARENT);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.65f);
        window.setWindowAnimations(R.style.InfoSheet);
        // Now Playing already shows this cover, so there's nothing to wait for.
        if (direct && app.player.artwork.current() != null) sheet.cover.show(app.player.artwork.current());
        // Asking for the lyrics also puts this song first in the background lookups.
        AutoLyrics.Text ready = app.lyricsFor(uri);
        if (ready != null) saved = new AutoLibrary.SavedLyrics(ready, false);
        load();
        loadCover();
        if (edit) edit(true); else render();
        dialog.show();
    }
    void close() { if (dialog != null) dialog.dismiss(); }
    private void closed() {
        closed = true;
        reads.shutdownNow();
        saves.shutdown();
        if (covers != null) covers.close();
        app.infoClosed(this);
    }

    TrackCredits.State state() { return state; }
    RecordingMatcher.Report report() { return report; }
    AutoLibrary.SavedLyrics lyrics() { return saved; }
    AutoLyrics.Report lyricsReport() { return lyricsReport; }
    /** False until what's saved about the song has been read. */
    boolean loaded() { return loaded; }
    /** The song as it looks now, with a choice that's still being saved. */
    Track shown() { return preview != null ? preview : state.shown(); }
    String words() { return saved == null || saved.text().body().trim().isEmpty() ? "" : saved.text().body(); }
    /** "No lyrics" was chosen for this song. */
    boolean silent() { return saved != null && words().isEmpty(); }
    String saving() { return saving; }
    boolean busy() { return !saving.isEmpty() || rewritten != null || covers != null && covers.busy(); }
    boolean lookingUp() {
        return preview == null && (retry > 0 || !state.hasOverride() && !state.manualSkip() && (report == null || report.match() != null));
    }
    boolean lookingForLyrics() {
        return state.hasOverride() && words().isEmpty() && !silent() && (retryLyrics || lyricsReport == null || lyricsReport.text() != null);
    }

    /** The library has applied the saved choices, or has read the files again. */
    void refresh() {
        TrackCredits.State next = credits.state(app.trackFor(uri));
        boolean last = !app.refreshing(); // Otherwise what was just saved may only be in the next round.
        if (next == null) {
            if (!last) return;
            app.message("This song is no longer in the library.");
            close();
            return;
        }
        if (!next.shown().equals(state.shown()) || !next.shownInfo().equals(state.shownInfo())) {
            // The old song's lyrics must not show under the new name while the right ones are read.
            saved = null;
            lyricsReport = null;
        }
        state = next;
        if (preview != null && (last || saving.equals(SongTab.key(next)))) {
            if (!saving.equals(SongTab.key(next))) app.message("This song changed. Try again.");
            saving = "";
            preview = null;
        }
        if (last || next.rawInfo().source().equals(rewritten)) rewritten = null;
        boolean open = !next.hasOverride() && !next.manualSkip();
        if (retry == 2 && open) retry = 1; else if (!open && (retry == 1 || last)) retry = 0;
        app.lyricsFor(uri);
        render();
        load();
    }
    void refreshLyrics() { load(); }
    /** The lookup of a song's recording or lyrics is over, whether it found something or not. */
    void lookedUp(String song, boolean words) {
        if (!song.equals(uri)) return;
        if (words) retryLyrics = false; else if (retry == 1) retry = 0;
        load();
    }

    /** Reads the song's suggestions and lyrics together, so that a screen never mixes those of two choices. */
    private void load() {
        TrackCredits.State now = state;
        int ticket = ++loads;
        read(() -> {
            Library.Source source = now.rawInfo().source();
            String id = now.shownInfo().recordingId();
            RecordingMatcher.Report songReport = lookups.report(now.raw(), now.rawInfo());
            AutoLibrary.SavedLyrics text = lookups.savedLyrics(now.raw(), source, id, now.shown());
            AutoLyrics.Report textReport = lookups.lyricsReport(now.raw(), source, id, now.shown());
            post(() -> {
                if (ticket != loads) return;
                report = songReport;
                saved = text;
                lyricsReport = textReport;
                loaded = true;
                render();
            });
        });
    }
    private void loadCover() {
        Uri song = state.raw().uri();
        read(() -> {
            Artwork.Cover full = Artwork.original(app, song);
            Bitmap picture = full == null ? null : picture(full);
            Bitmap shown = picture == null ? InfoCover.sleeve(Math.min(width, 1080)) : picture;
            post(() -> {
                art = shown;
                original = picture == null ? null : full;
                sheet.cover.show(art);
                if (covers != null) covers.own(art, original);
            });
        });
        refreshCover();
    }
    /** Sharp enough to fill the top of the sheet. */
    private Bitmap picture(Artwork.Cover cover) { return ThumbnailPicker.decodeDownsampled(cover.jpeg(), width * 3 / 4); }
    /** Reads whether the file still waits for its cover, and why it couldn't take it. */
    void refreshCover() {
        Uri song = state.raw().uri();
        read(() -> {
            boolean waits = PendingCovers.has(app, song);
            String problem = PendingCovers.problem(app, song);
            post(() -> {
                coverWaits = waits;
                coverProblem = problem;
                if (covers != null) covers.file(waits, problem);
            });
        });
    }
    Future<?> read(Runnable task) { return reads.submit(task); }
    void post(Runnable task) { app.runOnUiThread(() -> { if (!closed && !app.isDestroyed()) task.run(); }); }

    private void render() {
        if (closed) return;
        Track song = shown();
        sheet.song(song.title(), Library.credit(song.artist()), Library.albumName(song.album()),
                song.duration() > 0 ? Track.time(song.duration()) : "");
        if (!words().isEmpty()) {
            String source = saved.text().source();
            sheet.lyrics(words(), source.isEmpty() ? "" : "Lyrics from " + source.replace("Embedded lyrics", "the file"));
        } else if (loaded) {
            sheet.noLyrics(!state.hasOverride() ? "Lyrics appear here once the song is recognised."
                    : silent() ? "No lyrics." : lookingForLyrics() ? "Looking for lyrics..." : "No lyrics found.");
        }
        steps.setEnabled(undo != null || editing && !direct);
        boolean asks = Library.credit(song.artist()).isEmpty() || preview == null && !state.hasOverride() && !state.manualSkip()
                && report != null && !report.candidates().isEmpty();
        if (!editing) sheet.button(asks ? "Which song is this?" : "Edit", asks);
        else sheet.button(press == null ? "Done" : pressLabel, press == null || pressMain);
        if (songs == null) return;
        songs.render();
        lyrics.render();
        covers.song(song);
    }

    private void press() {
        if (!editing) edit(true);
        else if (press != null) press.run();
        else if (direct) close();
        else edit(false);
    }
    private void edit(boolean on) {
        if (undo != null) back();
        if (songs == null) build();
        editing = on;
        if (on) choose(0); else render();
        sheet.edit(on, sheet.isLaidOut());
        if (on) sheet.focus(songs.ask.text);
    }
    private void build() {
        songs = new SongTab(this, ui);
        lyrics = new LyricsTab(this, ui);
        covers = web.covers(ui, shown(), new ThumbnailPicker.Listener() {
            @Override public void onPickCover(YouTube.Video video, Artwork.Cover cover) { saveCover(cover); }
            @Override public void onTap(Bitmap shown) { sheet.cover.show(shown); }
            @Override public void onMissing(String why) {
                app.message(why);
                if (!closed && art != null) sheet.cover.show(art);
            }
            @Override public void onRetry() {
                covers.setBusy(true, "Saving the cover...");
                saveCover(null);
            }
            @Override public void onLog(String text) { log("Cover log", text); }
        });
        if (art != null) covers.own(art, original);
        covers.file(coverWaits, coverProblem);
    }
    private View view() { return tab == 0 ? songs.view : tab == 1 ? lyrics.view : covers.view(); }
    private void choose(int next) {
        if (undo != null) back();
        tab = next;
        sheet.tab(tab);
        sheet.content(view(), 0);
        render();
    }

    /** Gives the tab to {@code view} until Back, the tab's own button or {@link #back} brings its choices back. */
    void open(View view, String label, boolean main, Runnable action) {
        place = sheet.offset();
        press = action;
        pressLabel = label;
        pressMain = main;
        step(() -> sheet.content(view(), place));
        sheet.content(view, 0);
    }
    /** Lets Back undo something first. */
    void step(Runnable undo) {
        this.undo = undo;
        render();
    }
    boolean stepping() { return undo != null; }
    void back() {
        Runnable last = undo;
        undo = press = null;
        hideKeyboard();
        if (last != null) last.run();
        render();
        sheet.focus(tab == 0 ? songs.ask.text : tab == 1 ? lyrics.ask.text : covers.ask.text);
    }
    void top() { sheet.content(view(), 0); }
    void reveal(View first, View last) { sheet.reveal(first, last); }
    void type(EditText field) {
        field.requestFocus();
        app.getSystemService(InputMethodManager.class).showSoftInput(field, 0);
    }
    void hideKeyboard() {
        app.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(sheet.getWindowToken(), 0);
    }
    void log(String name, String text) {
        LinearLayout page = ui.col();
        AskLine heading = new AskLine(ui, name);
        page.addView(heading);
        TextView lines = ui.text(text, 13, Ui.SOFT);
        lines.setLineSpacing(0, 1.3f);
        page.addView(lines);
        open(page, "Close log", false, this::back);
        sheet.focus(heading.text);
    }

    /** Saves off the UI thread, even when the sheet closes meanwhile. If that fails, it says why and the old choice stays. */
    private void store(Saver saver, String failed, Runnable done) {
        Track raw = state.raw();
        saves.execute(() -> {
            String problem = null;
            try { saver.save(raw); }
            catch (InterruptedException e) { problem = failed; }
            catch (IOException | IllegalArgumentException e) { problem = e.getMessage() == null ? failed : e.getMessage(); }
            String error = problem;
            app.runOnUiThread(() -> {
                if (error == null) { done.run(); return; }
                app.message(error);
                saving = "";
                preview = null;
                retry = 0;
                retryLyrics = false;
                render();
            });
        });
    }
    /** Saves which song this is. The sheet shows it at once, and {@link #refresh} confirms it. */
    void save(String key, Track shown, Saver saver, String failed) {
        if (busy()) return;
        saving = key;
        preview = shown;
        retry = 0;
        render();
        store(saver, failed, app::refreshCredits);
    }
    void lookUpAgain() {
        if (busy()) return;
        TrackCredits.State now = state;
        boolean chosen = now.hasOverride() || now.manualSkip();
        retry = chosen ? 2 : 1;
        render();
        store(raw -> {
            if (chosen) credits.resetToAutomatic(raw);
            lookups.retryRecording(now.rawInfo().source());
        }, "Couldn't look this song up again.", app::refreshCredits);
    }
    void saveLyrics(String key, AutoLyrics.Text text) {
        if (busy()) return;
        TrackCredits.State now = state;
        saving = key;
        render();
        store(raw -> lookups.saveManualLyrics(raw, now.rawInfo().source(), now.shownInfo().recordingId(), now.shown(), text),
                "Couldn't save lyrics.", () -> {
            saving = "";
            retryLyrics = false;
            saved = new AutoLibrary.SavedLyrics(text, true);
            render();
        });
    }
    void lookUpLyricsAgain() {
        if (busy()) return;
        TrackCredits.State now = state;
        retryLyrics = true;
        saved = null;
        loads++;
        render();
        store(raw -> lookups.retryLyrics(raw, now.rawInfo().source(), now.shownInfo().recordingId(), now.shown()),
                "Couldn't look for lyrics again.", app::refreshCredits);
    }
    /** Saves {@code cover} into the song's file. Null tries again with one that is only saved in the app. */
    private void saveCover(Artwork.Cover cover) {
        Track raw = state.raw();
        if (closed) {
            if (!app.isDestroyed()) app.embedTrackCover(raw, cover, null);
            return;
        }
        saves.execute(() -> {
            Bitmap picture = cover == null ? null : picture(cover);
            app.runOnUiThread(() -> {
                if (app.isDestroyed()) return;
                if (picture != null && !closed) sheet.cover.show(picture);
                app.embedTrackCover(raw, cover, outcome -> coverSaved(cover, picture == null ? art : picture, outcome));
            });
        });
    }
    private void coverSaved(Artwork.Cover cover, Bitmap picture, CoverEmbedder.Outcome outcome) {
        if (closed) return;
        switch (outcome.status()) {
            case NEEDS_CONSENT -> covers.finish(outcome, false);
            case EMBEDDED, DEFERRED -> coverSaved(picture, outcome, true);
            // A cover that its file can't take may still be saved in the app.
            default -> read(() -> {
                Artwork.Cover now = Artwork.original(app, state.raw().uri());
                boolean has = cover != null && now != null && Arrays.equals(now.jpeg(), cover.jpeg());
                post(() -> coverSaved(picture, outcome, has));
            });
        }
    }
    private void coverSaved(Bitmap picture, CoverEmbedder.Outcome outcome, boolean has) {
        covers.finish(outcome, has);
        if (has) art = picture; else if (art != null) sheet.cover.show(art);
        if (outcome.status() == CoverEmbedder.Status.EMBEDDED) rewritten = outcome.after();
        refreshCover();
        render();
    }
}
