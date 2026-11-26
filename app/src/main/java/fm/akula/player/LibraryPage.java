package fm.akula.player;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

final class LibraryPage {
    private final MainActivity app;
    private final Ui ui;
    private final Button[] filters = new Button[3];
    private final Button permission, back;
    private final TextView info;
    private final EditText search;
    private final ListView list;
    int mode;
    String group = "";
    private List<Track> tracks = Collections.emptyList();
    private String warning = "";
    private boolean scanning;

    LibraryPage(MainActivity app, Ui ui, LinearLayout page) {
        this.app = app;
        this.ui = ui;
        LinearLayout header = ui.row();
        ui.grow(header, ui.heading("Library"));
        header.addView(ui.button("Folders", app::folders));
        header.addView(ui.button("Refresh", app::refresh));
        page.addView(header);
        search = new EditText(app);
        search.setSingleLine();
        search.setHint("Filter songs, artists or albums");
        page.addView(search);
        LinearLayout modes = ui.row();
        String[] labels = {"Songs", "Artists", "Albums"};
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            filters[i] = ui.button(labels[i], () -> { mode = index; group = ""; render(); });
            ui.grow(modes, filters[i]);
        }
        page.addView(modes);
        back = ui.button("", this::back);
        page.addView(back);
        permission = ui.button("Allow device audio", app::requestAudio);
        page.addView(permission);
        info = ui.text("", 14, Ui.SOFT);
        ui.pad(info, 2, 6);
        page.addView(info);
        list = new ListView(app);
        ui.fill(page, list);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { render(); }
            public void afterTextChanged(Editable s) {}
        });
    }
    String query() { return search.getText().toString(); }
    void restore(int mode, String group, String query) {
        this.mode = mode;
        this.group = group;
        search.setText(query);
    }
    void update(List<Track> tracks, String warning, boolean scanning) {
        this.tracks = tracks;
        this.warning = warning;
        this.scanning = scanning;
        render();
    }
    void back() { group = ""; render(); }
    void render() {
        for (int i = 0; i < 3; i++) ui.active(filters[i], mode == i);
        String q = query().trim().toLowerCase(Locale.ROOT);
        boolean grouped = mode != 0 && group.isEmpty();
        back.setVisibility(group.isEmpty() ? View.GONE : View.VISIBLE);
        back.setText(app.getString(R.string.group_back, group));
        back.setContentDescription("Back to " + (mode == 1 ? "artists" : "albums"));
        permission.setVisibility(app.canReadAudio() ? View.GONE : View.VISIBLE);
        List<Ui.Row> rows = new ArrayList<>();
        if (grouped) {
            Map<String,Integer> groups = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (Track t : tracks) {
                String name = mode == 1 ? t.artist() : t.album();
                if (name.toLowerCase(Locale.ROOT).contains(q)) groups.merge(name, 1, Integer::sum);
            }
            groups.forEach((name, count) -> rows.add(new Ui.Row(name, count + (count == 1 ? " track" : " tracks"), () -> {
                group = name; search.setText(""); render();
            }, null)));
        } else {
            List<Track> queue = new ArrayList<>();
            for (Track t : tracks) {
                if (!group.isEmpty() && !group.equalsIgnoreCase(mode == 1 ? t.artist() : t.album())) continue;
                if (!q.isEmpty() && !(t.title() + "\n" + t.artist() + "\n" + t.album()).toLowerCase(Locale.ROOT).contains(q)) continue;
                queue.add(t);
                String detail = t.artist() + "  /  " + t.album() + (t.duration() > 0 ? "  /  " + Track.time(t.duration()) : "");
                rows.add(new Ui.Row(t.title(), detail, () -> app.player.play(queue, t), () -> app.playlists.addTrack(t)));
            }
        }
        String label;
        if (scanning) label = "Reading local audio...";
        else if (!warning.isEmpty()) label = warning;
        else if (tracks.isEmpty()) label = app.canReadAudio() ? "No audio yet. Add music to Music or Downloads, or choose a folder."
                : "Allow audio access or choose a music folder to get started.";
        else if (rows.isEmpty()) label = "No matches.";
        else label = rows.size() + (grouped ? mode == 1 ? " artists" : " albums" : rows.size() == 1 ? " track" : " tracks");
        info.setText(label);
        ui.rows(list, rows);
        app.syncBack();
    }
}
