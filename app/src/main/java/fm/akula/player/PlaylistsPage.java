package fm.akula.player;

import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteException;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class PlaylistsPage {
    private final MainActivity app;
    private final Ui ui;
    private final Playlists db;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ListView list;
    private final TextView title, status;
    private final ScrollView emptyScroll;
    private final TextView emptyTitle, emptyDetail;
    private final Button back, create;
    private Map<String,Track> library = Collections.emptyMap();
    long id = -1;
    String name = "";
    private int generation;

    PlaylistsPage(MainActivity app, Ui ui, LinearLayout page) {
        this.app = app;
        this.ui = ui;
        db = new Playlists(app.getApplicationContext());
        page.addView(ui.eyebrow("YOUR COLLECTION"));
        LinearLayout header = ui.row();
        title = ui.heading("Playlists");
        title.setMaxLines(2); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ui.grow(header, title);
        create = ui.pill("New playlist", false, () -> newList(null));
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
    void library(Map<String,Track> library) {
        if (this.library.equals(library)) return;
        this.library = library;
        if (id != -1) refresh();
    }
    private <T> void read(Supplier<T> action, Consumer<T> done, String constraintMessage) {
        io.execute(() -> {
            try {
                T value = action.get();
                app.runOnUiThread(() -> { if (!app.isDestroyed()) done.accept(value); });
            } catch (SQLiteConstraintException e) {
                app.runOnUiThread(() -> app.message(constraintMessage));
            } catch (SQLiteException | IllegalArgumentException e) {
                app.runOnUiThread(() -> app.message("Playlist error: " + e.getMessage()));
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
        app.syncBack();
        if (all) {
            read(db::all, entries -> {
                if (ticket != generation) return;
                List<Ui.Row> rows = new ArrayList<>();
                for (Playlists.Entry entry : entries) {
                    rows.add(new Ui.Row(entry.name(), entry.count() + (entry.count() == 1 ? " track" : " tracks"),
                            "", Glyph.Mark.PLAYLIST, () -> {
                        id = entry.id(); name = entry.name(); refresh();
                    }, () -> delete(entry)));
                }
                display(rows, true);
            }, "Couldn't load playlists.");
        } else {
            long current = id;
            read(() -> db.songs(current), uris -> {
                if (ticket != generation) return;
                List<Track> queue = new ArrayList<>();
                List<Ui.Row> rows = new ArrayList<>();
                for (int i = 0; i < uris.size(); i++) {
                    String uri = uris.get(i);
                    int index = i;
                    Track t = library.get(uri);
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
                    : "In Library, open a song's More options and choose this playlist.");
        } else {
            ui.status(status, rows.size() + (all ? " playlist" : " track") + (rows.size() == 1 ? "" : "s"), false);
        }
        ui.rows(list, rows);
    }
    void back() { id = -1; name = ""; refresh(); }
    void trackOptions(Track track, Runnable onDetails, Runnable onRemove, Runnable onDelete) {
        read(db::all, entries -> {
            List<String> labels = new ArrayList<>();
            List<Runnable> actions = new ArrayList<>();
            for (Playlists.Entry dest : entries) {
                labels.add("Add to " + dest.name());
                actions.add(() -> change(() -> db.add(dest.id(), track.uri().toString()),
                        "Track is already in this playlist.", "Added to " + dest.name()));
            }
            labels.add("+ New playlist");
            actions.add(() -> newList(track));
            if (onDetails != null) {
                labels.add("Song details");
                actions.add(onDetails);
            }
            if (onRemove != null) {
                labels.add("Remove from library");
                actions.add(onRemove);
            }
            if (onDelete != null) {
                labels.add("Delete from device");
                actions.add(onDelete);
            }
            Ui.Card card = ui.menu("SONG", track.title(), Library.credit(track.artist()));
            for (int i = 0; i < labels.size(); i++) {
                String label = labels.get(i);
                card.option(label, switch (label) {
                    case "Remove from library" -> "The file stays on your device";
                    case "Delete from device" -> "Permanently delete the audio file";
                    default -> null;
                }, actions.get(i));
            }
            card.action("Cancel", false, null);
            card.show();
        }, "Couldn't load playlists.");
    }
    void removeEverywhere(List<String> uris) { change(() -> db.removeEverywhere(uris), "Couldn't update playlists.", ""); }
    private void newList(Track first) {
        Ui.Card card = ui.card("PLAYLISTS", "New playlist");
        EditText input = ui.field("Playlist name");
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        card.body.addView(input);
        card.action("Cancel", false, null);
        Button save = card.stay("Create", true, () -> {
            String label = input.getText().toString().trim();
            if (label.isEmpty()) { input.setError("Enter a name."); return; }
            read(() -> {
                long created = db.create(label);
                if (first != null) db.add(created, first.uri().toString());
                return created;
            }, created -> {
                card.dialog.dismiss();
                app.message(first == null ? "Playlist created" : "Added to " + label);
                refresh();
            }, "A playlist with that name already exists.");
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
    void close() { io.execute(db::close); io.shutdown(); }
}
