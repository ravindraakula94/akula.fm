package fm.akula.player;

import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteException;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

final class PlaylistsPage {
    private static final String TAKEN = "A playlist with that name already exists.";
    private final MainActivity app;
    private final Ui ui;
    private final Playlists db;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ListView list;
    private final TextView title, status;
    private final ScrollView emptyScroll;
    private final TextView emptyTitle, emptyDetail;
    private final Button back, create;
    private Library.Scan scan = new Library.Scan(Collections.emptyList(), Collections.emptyMap(), "");
    private final StackCovers covers;
    private final RecordStack cover;
    private PlaylistPicker picker;
    long id = -1;
    String name = "";
    /** How many songs the opened playlist has, as far as we know before reading them. */
    private int size = RecordStack.SLEEVES;
    private int generation;

    PlaylistsPage(MainActivity app, Ui ui, LinearLayout page) {
        this.app = app;
        this.ui = ui;
        db = new Playlists(app.getApplicationContext());
        covers = new StackCovers(app, ui.dp(66));
        app.player.artwork.watch(song -> {
            covers.forget(song);
            restack();
        });
        page.addView(ui.eyebrow("YOUR COLLECTION"));
        LinearLayout header = ui.row();
        cover = new RecordStack(ui, ui.shortLandscape() ? 1 : 1.3f);
        LinearLayout.LayoutParams beside = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        beside.setMargins(0, ui.dp(4), ui.dp(14), ui.dp(4));
        header.addView(cover, beside);
        title = ui.heading("Playlists");
        title.setMaxLines(2); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ui.grow(header, title);
        create = ui.pill("New playlist", false, this::newList);
        header.addView(create);
        page.addView(header);
        ui.gap(page, 8);
        back = ui.pill("\u2039  All playlists", false, this::back);
        page.addView(back, Ui.WRAP, Ui.WRAP);
        status = ui.text("", 13, Ui.SOFT);
        page.addView(status);
        LinearLayout empty = ui.col();
        empty.setBackground(ui.shape(Ui.PANEL, 18)); empty.setGravity(Gravity.CENTER);
        ui.pad(empty, 20, 20);
        ImageView mark = ui.marker(Glyph.Mark.PLAYLIST, 28, Ui.MINT);
        mark.setBackground(ui.shape(0xff293f3b, 16));
        empty.addView(mark, ui.dp(52), ui.dp(52)); ui.gap(empty, 10);
        emptyTitle = ui.text("", 21, Ui.INK); emptyTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        emptyTitle.setGravity(Gravity.CENTER);
        empty.addView(emptyTitle); ui.gap(empty, 4);
        emptyDetail = ui.text("", 15, Ui.SOFT); emptyDetail.setGravity(Gravity.CENTER);
        empty.addView(emptyDetail);
        emptyScroll = new ScrollView(app);
        emptyScroll.addView(empty); emptyScroll.setVisibility(View.GONE);
        ui.fill(page, emptyScroll);
        list = new ListView(app);
        ui.fill(page, list);
    }
    void library(Library.Scan next) {
        boolean same = scan.byUri().equals(next.byUri());
        scan = next;
        if (same) return;
        if (id != -1) refresh();
        restack();
    }
    /** Fills the stacks on screen again after songs or covers may have changed. */
    private void restack() {
        if (id == -1) ui.restack(list); else stack(cover, id, size);
        if (picker != null) picker.restack();
    }
    /** Shows a playlist's newest covers on {@code view}: at once if they're in memory, otherwise as they're read. */
    void stack(RecordStack view, long list, int songs) {
        int ticket = view.expect(list, songs, covers.known(list));
        if (songs == 0) return;
        // Posted, so the names are on screen first and a row that's only being measured asks for nothing.
        view.post(() -> {
            Library.Scan known = scan;
            if (!view.wants(ticket) || !view.isShown() || known.byUri().isEmpty() || app.isDestroyed()) return;
            read(() -> view.wants(ticket) ? newest(list, known) : Collections.<StackCovers.Song>emptyList(),
                    found -> covers.fill(view, ticket, list, found), "Couldn't load playlists.");
        });
    }
    private List<StackCovers.Song> newest(long list, Library.Scan known) {
        List<String> stored = db.songs(list);
        Set<StackCovers.Song> songs = new LinkedHashSet<>();
        for (int i = stored.size() - 1; i >= 0 && songs.size() < StackCovers.SEARCH; i--) {
            Track song = known.byUri().get(stored.get(i));
            if (song != null) songs.add(StackCovers.Song.of(song, known));
        }
        return new ArrayList<>(songs);
    }
    void cover(Track song, Consumer<Bitmap> done) { covers.one(StackCovers.Song.of(song, scan), done); }
    private <T> void read(Supplier<T> action, Consumer<T> done, String constraintMessage) {
        read(action, done, constraintMessage, app::message);
    }
    private <T> void read(Supplier<T> action, Consumer<T> done, String constraintMessage, Consumer<String> failed) {
        io.execute(() -> {
            try {
                T value = action.get();
                app.runOnUiThread(() -> { if (!app.isDestroyed()) done.accept(value); });
            } catch (SQLiteConstraintException e) {
                app.runOnUiThread(() -> failed.accept(constraintMessage));
            } catch (SQLiteException | IllegalArgumentException e) {
                app.runOnUiThread(() -> failed.accept("Playlist error: " + e.getMessage()));
            }
        });
    }
    private void change(Runnable action, String constraintMessage, String success) {
        read(() -> { action.run(); return success; }, text -> {
            if (!text.isEmpty()) app.message(text);
            refresh();
        }, constraintMessage);
    }
    void refresh() {
        int ticket = ++generation;
        boolean all = id == -1;
        title.setText(all ? "Playlists" : name);
        back.setVisibility(all ? View.GONE : View.VISIBLE);
        emptyScroll.setPadding(0, all ? 0 : ui.dp(8), 0, 0);
        create.setVisibility(all ? View.VISIBLE : View.GONE);
        cover.setVisibility(all ? View.GONE : View.VISIBLE);
        if (all) cover.release(); else stack(cover, id, size);
        app.syncBack();
        if (all) {
            read(db::all, entries -> {
                if (ticket != generation) return;
                List<Ui.Row> rows = new ArrayList<>();
                for (Playlists.Entry entry : entries) {
                    rows.add(new Ui.Row(entry.name(), tracks(entry.count()), "", null, () -> {
                        id = entry.id(); name = entry.name(); size = entry.count(); refresh();
                    }, () -> delete(entry), view -> stack(view, entry.id(), entry.count())));
                }
                display(rows, true);
            }, "Couldn't load playlists.");
        } else {
            long current = id;
            read(() -> db.songs(current), uris -> {
                if (ticket != generation) return;
                if (size != uris.size()) {
                    size = uris.size();
                    stack(cover, current, size);
                }
                List<Track> queue = new ArrayList<>();
                List<Ui.Row> rows = new ArrayList<>();
                for (int i = 0; i < uris.size(); i++) {
                    String uri = uris.get(i);
                    int index = i;
                    Track t = scan.byUri().get(uri);
                    if (t != null) queue.add(t);
                    Runnable more = () -> options(current, uri, index, uris.size());
                    rows.add(new Ui.Row(t == null ? "Unavailable track" : t.title(),
                            t == null ? "Check the file and audio permissions" : t.artist(),
                            t != null && t.duration() > 0 ? Track.time(t.duration()) : "", null, () -> {
                        if (t == null) more.run(); else app.player.play(queue, t);
                    }, more));
                }
                display(rows, false);
            }, "Couldn't load this playlist.");
        }
    }
    private void display(List<Ui.Row> rows, boolean all) {
        emptyScroll.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        status.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        if (rows.isEmpty()) {
            emptyTitle.setText(all ? "No playlists yet" : "No tracks yet");
            emptyDetail.setText(all ? "Tap New playlist, then add songs from Library."
                    : "In Library, open a song's More options and choose Add to playlist.");
        } else {
            ui.status(status, rows.size() + (all ? " playlist" : " track") + (rows.size() == 1 ? "" : "s"), false);
        }
        ui.rows(list, rows);
    }
    void back() { id = -1; name = ""; refresh(); }
    void trackOptions(Track track, Runnable onDetails, Runnable onRemove, Runnable onDelete) {
        Ui.Card card = ui.menu("SONG", track.title(), Library.credit(track.artist()));
        card.option("Add to playlist", null, () -> pickPlaylist(track));
        if (onDetails != null) card.option("Song details", null, onDetails);
        if (onRemove != null) card.option("Remove from library", "The file stays on your device", onRemove);
        if (onDelete != null) card.option("Delete from device", "Permanently delete the audio file", onDelete);
        card.action("Cancel", false, null);
        card.show();
    }
    private void pickPlaylist(Track track) {
        List<String> uris = Library.addresses(scan.byUri(), track.uri());
        read(() -> new Choices(db.all(), db.holding(uris)), found -> {
            picker = new PlaylistPicker(app, ui, this, covers, track, found.lists(), found.holding(), () -> picker = null);
            picker.show();
        }, "Couldn't load playlists.");
    }
    private record Choices(List<Playlists.Entry> lists, Set<Long> holding) {}
    /** Adds a song to a playlist or takes it out, under every address it's known by, then hands over the new size. */
    void put(Track song, Playlists.Entry entry, boolean in, IntConsumer done, Consumer<String> failed) {
        List<String> uris = Library.addresses(scan.byUri(), song.uri());
        read(() -> in ? db.add(entry.id(), uris) : db.remove(entry.id(), uris), count -> {
            refresh();
            done.accept(count);
        }, "Couldn't update " + entry.name() + ".", failed);
    }
    /** Creates a playlist that starts with a song, then hands over all of them. */
    void create(String label, Track song, Consumer<List<Playlists.Entry>> done, Consumer<String> failed) {
        read(() -> {
            db.create(label, song.uri().toString());
            return db.all();
        }, entries -> {
            refresh();
            done.accept(entries);
        }, TAKEN, failed);
    }
    static String tracks(int count) { return count + (count == 1 ? " track" : " tracks"); }
    void removeEverywhere(List<String> uris) { change(() -> db.removeEverywhere(uris), "Couldn't update playlists.", ""); }
    private void newList() {
        Ui.Card card = ui.card("PLAYLISTS", "New playlist");
        EditText input = ui.field("Playlist name");
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        card.body.addView(input);
        card.action("Cancel", false, null);
        Button save = card.stay("Create", true, () -> {
            String label = input.getText().toString().trim();
            if (label.isEmpty()) { input.setError("Enter a name."); return; }
            read(() -> db.create(label), created -> {
                card.dialog.dismiss();
                app.message("Playlist created");
                refresh();
            }, TAKEN);
        });
        input.setOnEditorActionListener((v, action, event) -> action == EditorInfo.IME_ACTION_DONE && save.performClick());
        card.show();
    }
    private void options(long current, String uri, int index, int size) {
        List<String> choices = new ArrayList<>();
        if (index > 0) choices.add("Move up");
        if (index + 1 < size) choices.add("Move down");
        choices.add("Remove from playlist");
        Ui.Card card = ui.card("PLAYLIST", "Playlist track");
        for (String chosen : choices) {
            card.option(chosen, null, () -> change(() -> {
                if (chosen.equals("Remove from playlist")) db.remove(current, uri);
                else db.move(current, uri, chosen.equals("Move up") ? -1 : 1);
            }, "Couldn't update this playlist.", ""));
        }
        card.show();
    }
    private void delete(Playlists.Entry entry) {
        ui.confirm("PLAYLIST", "Delete " + entry.name() + "?",
                "Only the playlist will be removed. The audio files stay on your device.", "Delete",
                () -> change(() -> db.delete(entry.id()), "Couldn't delete playlist.", "Playlist deleted"));
    }
    void close() {
        if (picker != null) picker.close();
        covers.close();
        io.execute(db::close);
        io.shutdown();
    }
}
