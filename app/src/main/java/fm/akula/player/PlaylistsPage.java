package fm.akula.player;

import android.app.AlertDialog;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteException;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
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
    private final Button back, create;
    private Map<String,Track> library = Collections.emptyMap();
    long id = -1;
    String name = "";
    private int generation;

    PlaylistsPage(MainActivity app, Ui ui, LinearLayout page) {
        this.app = app;
        this.ui = ui;
        db = new Playlists(app.getApplicationContext());
        LinearLayout header = ui.row();
        title = ui.heading("Playlists");
        ui.singleLine(title);
        ui.grow(header, title);
        create = ui.button("New playlist", () -> newList(null));
        header.addView(create);
        page.addView(header);
        back = ui.button("\u2039  All playlists", this::back);
        page.addView(back);
        status = ui.text("", 14, Ui.SOFT);
        ui.pad(status, 2, 6);
        page.addView(status);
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
                    rows.add(new Ui.Row(entry.name(), entry.count() + (entry.count() == 1 ? " track" : " tracks"), () -> {
                        id = entry.id(); name = entry.name(); refresh();
                    }, () -> delete(entry)));
                }
                status.setText(rows.isEmpty() ? "Create a playlist, then add tracks from Library." : "Your saved playlists");
                ui.rows(list, rows);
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
                            t == null ? "Check the file and audio permissions" : t.artist(), () -> {
                        if (t == null) more.run(); else app.player.play(queue, t);
                    }, more));
                }
                status.setText(rows.isEmpty() ? "Use a track's more button in Library to add it here." : "Tap a track to play this playlist.");
                ui.rows(list, rows);
            }, "Couldn't load this playlist.");
        }
    }
    void back() { id = -1; name = ""; refresh(); }
    void addTrack(Track track) {
        read(db::all, entries -> {
            String[] choices = new String[entries.size() + 1];
            for (int i = 0; i < entries.size(); i++) choices[i] = entries.get(i).name();
            choices[entries.size()] = "+ New playlist";
            new AlertDialog.Builder(app).setTitle("Add to playlist").setItems(choices, (d, which) -> {
                if (which == entries.size()) { newList(track); return; }
                Playlists.Entry dest = entries.get(which);
                change(() -> db.add(dest.id(), track.uri().toString()), "Track is already in this playlist.", "Added to " + dest.name());
            }).setNegativeButton("Cancel", null).show();
        }, "Couldn't load playlists.");
    }
    private void newList(Track first) {
        EditText input = new EditText(app);
        input.setSingleLine();
        input.setHint("Playlist name");
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle("New playlist").setView(input)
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
