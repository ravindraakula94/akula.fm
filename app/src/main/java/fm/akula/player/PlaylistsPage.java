package fm.akula.player;

import android.app.AlertDialog;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteException;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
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
    void trackOptions(Track track, Runnable onRemove, Runnable onDelete) {
        read(db::all, entries -> {
            int extra = 1 + (onRemove == null ? 0 : 1) + (onDelete == null ? 0 : 1);
            String[] choices = new String[entries.size() + extra];
            for (int i = 0; i < entries.size(); i++) choices[i] = "Add to " + entries.get(i).name();
            int createIndex = entries.size();
            int removeIndex = onRemove == null ? -1 : createIndex + 1, deleteIndex = onDelete == null ? -1 : choices.length - 1;
            choices[createIndex] = "+ New playlist";
            if (onRemove != null) choices[removeIndex] = "Remove from library";
            if (onDelete != null) choices[deleteIndex] = "Delete from device";
            new AlertDialog.Builder(app).setTitle(track.title()).setItems(choices, (d, which) -> {
                if (which == createIndex) { newList(track); return; }
                if (which == removeIndex) { onRemove.run(); return; }
                if (which == deleteIndex) { onDelete.run(); return; }
                Playlists.Entry dest = entries.get(which);
                change(() -> db.add(dest.id(), track.uri().toString()), "Track is already in this playlist.", "Added to " + dest.name());
            }).setNegativeButton("Cancel", null).show();
        }, "Couldn't load playlists.");
    }
    void removeEverywhere(List<String> uris) { change(() -> db.removeEverywhere(uris), "Couldn't update playlists.", ""); }
    private void newList(Track first) {
        EditText input = ui.field("Playlist name");
        LinearLayout form = ui.col(); ui.pad(form, 20, 8); form.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle("New playlist").setView(form)
                .setPositiveButton("Create", null).setNegativeButton("Cancel", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String label = input.getText().toString().trim();
            if (label.isEmpty()) { input.setError("Enter a name."); return; }
            read(() -> {
                long created = db.create(label);
                if (first != null) db.add(created, first.uri().toString());
                return created;
            }, created -> {
                dialog.dismiss();
                app.message(first == null ? "Playlist created" : "Added to " + label);
                refresh();
            }, "A playlist with that name already exists.");
        });
    }
    private void options(long current, String uri, int index, int size) {
        List<String> choices = new ArrayList<>();
        if (index > 0) choices.add("Move up");
        if (index + 1 < size) choices.add("Move down");
        choices.add("Remove from playlist");
        new AlertDialog.Builder(app).setTitle("Playlist track").setItems(choices.toArray(new String[0]), (d, i) -> {
            String chosen = choices.get(i);
            change(() -> {
                if (chosen.equals("Remove from playlist")) db.remove(current, uri);
                else db.move(current, uri, chosen.equals("Move up") ? -1 : 1);
            }, "Couldn't update this playlist.", "");
        }).show();
    }
    private void delete(Playlists.Entry entry) {
        new AlertDialog.Builder(app).setTitle("Delete " + entry.name() + "?")
                .setMessage("Only the playlist will be removed. The audio files stay on your device.")
                .setNegativeButton("Cancel", null).setPositiveButton("Delete", (d,w) ->
                        change(() -> db.delete(entry.id()), "Couldn't delete playlist.", "Playlist deleted")).show();
    }
    void close() { io.execute(db::close); io.shutdown(); }
}
