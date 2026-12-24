package fm.akula.player;

import android.graphics.Color;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class LibraryPage {
    private final MainActivity app;
    private final Ui ui;
    private final Button[] filters = new Button[3];
    private final Button permission, back, findMore, allowDevice;
    private final LinearLayout welcome, groupBar;
    private final TextView info;
    private final EditText search;
    private final ListView list;
    int mode;
    String group = "";
    private Library.Scan scan = new Library.Scan(Collections.emptyList(), Collections.emptyMap(), "");
    private List<Library.Group> artistGroups, albumGroups;
    private Library.Group shown;
    private boolean scanning, loaded;

    LibraryPage(MainActivity app, Ui ui, LinearLayout page) {
        this.app = app;
        this.ui = ui;
        boolean split = ui.shortLandscape();
        LinearLayout controls = page;
        if (split) {
            page.setOrientation(LinearLayout.HORIZONTAL);
            ScrollView scroll = new ScrollView(app);
            controls = ui.col();
            controls.setPaddingRelative(0, 0, ui.dp(10), 0);
            scroll.addView(controls, Ui.MATCH, Ui.WRAP);
            page.addView(scroll, new LinearLayout.LayoutParams(0, Ui.MATCH, .43f));
        }
        controls.addView(ui.eyebrow("ON DEVICE"));
        LinearLayout header = ui.row();
        ui.grow(header, ui.heading("Library"));
        header.addView(ui.icon(Glyph.Mark.FOLDER, "Folders", 22, Ui.MINT, Color.TRANSPARENT, app::folders), ui.dp(48), ui.dp(48));
        controls.addView(header);
        ui.gap(controls, 8);
        search = ui.searchField("Filter songs, artists or albums");
        controls.addView(search);
        ui.gap(controls, 10);
        LinearLayout modes = ui.row();
        modes.setBackground(ui.shape(Ui.PANEL, 14)); ui.pad(modes, 3, 3);
        String[] labels = {"Songs", "Artists", "Albums"};
        for (int i = 0; i < labels.length; i++) {
            int index = i;
            filters[i] = ui.segment(labels[i], () -> { mode = index; group = ""; render(); });
            ui.grow(modes, filters[i]);
        }
        controls.addView(modes);
        groupBar = ui.row();
        // The holder lets the back pill wrap its label yet ellipsize long names before "Find more".
        LinearLayout backHolder = ui.row();
        back = ui.pill("", false, this::back);
        back.setMaxLines(1);
        back.setEllipsize(TextUtils.TruncateAt.END);
        backHolder.addView(back, Ui.WRAP, Ui.WRAP);
        ui.grow(groupBar, backHolder);
        findMore = ui.pill("Find more", false, this::findMore);
        LinearLayout.LayoutParams findParams = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        findParams.setMarginStart(ui.dp(8));
        groupBar.addView(findMore, findParams);
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        barParams.topMargin = ui.dp(8);
        controls.addView(groupBar, barParams);
        permission = ui.pill("Allow device audio", false, app::requestAudio);
        LinearLayout.LayoutParams permissionParams = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        permissionParams.topMargin = ui.dp(8);
        controls.addView(permission, permissionParams);
        info = ui.text("", 13, Ui.SOFT);
        controls.addView(info);
        list = new ListView(app);
        list.setNestedScrollingEnabled(true);
        welcome = ui.col();
        welcome.setGravity(Gravity.CENTER);
        ui.pad(welcome, 24, 24);
        allowDevice = ui.pill("Allow device audio", true, app::requestAudio);
        allowDevice.setTextSize(18);
        allowDevice.setMinHeight(ui.dp(56));
        ui.pad(allowDevice, 32, 12);
        welcome.addView(allowDevice, Ui.WRAP, Ui.WRAP);
        ui.gap(welcome, 16);
        TextView start = ui.text("Allow audio access or choose a music folder to get started.", 15, Ui.SOFT);
        start.setGravity(Gravity.CENTER);
        welcome.addView(start);
        welcome.setVisibility(View.GONE);
        FrameLayout results = new FrameLayout(app);
        results.addView(list, Ui.MATCH, Ui.MATCH);
        results.addView(welcome, Ui.MATCH, Ui.MATCH);
        if (split) {
            list.setContentDescription("Library results");
            page.addView(results, new LinearLayout.LayoutParams(0, Ui.MATCH, .57f));
        } else ui.fill(page, results);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { render(); }
            public void afterTextChanged(Editable s) {}
        });
    }
    String query() { return search.getText().toString(); }
    void restore(int mode, String group, String query) {
        this.mode = mode >= 0 && mode < filters.length ? mode : 0;
        this.group = this.mode == 0 || group == null ? "" : group;
        search.setText(query);
    }
    void update(List<Track> tracks, String warning, boolean scanning) {
        update(new Library.Scan(tracks, Collections.emptyMap(), warning), scanning);
    }
    void update(Library.Scan scan, boolean scanning) {
        this.scan = scan;
        this.scanning = scanning;
        loaded = !scanning;
        artistGroups = albumGroups = null;
        render();
    }
    void back() { group = ""; render(); }
    private void findMore() {
        Library.Group g = shown;
        if (g == null) return;
        app.discover(mode == 1 ? g.name() : (g.name() + " " + g.credit()).trim());
    }
    private List<Library.Group> groups() {
        if (mode == 0) return Collections.emptyList();
        if (mode == 1) {
            if (artistGroups == null) artistGroups = Library.groups(scan, true);
            return artistGroups;
        }
        if (albumGroups == null) albumGroups = Library.groups(scan, false);
        return albumGroups;
    }
    void render() {
        for (int i = 0; i < filters.length; i++) filters[i].setSelected(mode == i);
        String q = Library.key(query());
        List<Library.Group> groups = groups();
        Library.Group selected = null;
        if (!group.isEmpty()) {
            for (Library.Group g : groups) if (group.equals(g.key())) { selected = g; break; }
            if (selected == null && loaded) group = "";
        }
        boolean grouped = mode != 0 && group.isEmpty();
        shown = selected;
        groupBar.setVisibility(group.isEmpty() ? View.GONE : View.VISIBLE);
        back.setText(app.getString(R.string.group_back, selected != null ? selected.name() : mode == 1 ? "Artists" : "Albums"));
        back.setContentDescription("Back to " + (mode == 1 ? "artists" : "albums"));
        findMore.setVisibility(selected == null ? View.GONE : View.VISIBLE);
        if (selected != null) findMore.setContentDescription("Find more " + (mode == 1 ? "by " : "from ") + selected.name() + " in Discover");
        boolean welcoming = !app.canReadAudio() && scan.tracks().isEmpty() && scan.warning().isEmpty() && app.hiddenCount() == 0
                && app.excludedCount() == 0;
        welcome.setVisibility(welcoming ? View.VISIBLE : View.GONE);
        list.setVisibility(welcoming ? View.GONE : View.VISIBLE);
        info.setVisibility(welcoming ? View.GONE : View.VISIBLE);
        permission.setVisibility(app.canReadAudio() || welcoming ? View.GONE : View.VISIBLE);
        List<Ui.Row> rows = new ArrayList<>();
        if (grouped) {
            for (Library.Group g : groups) {
                if (!q.isEmpty() && !Library.key(g.name()).contains(q) && !Library.key(g.credit()).contains(q)) continue;
                int count = g.tracks().size();
                String detail = (g.credit().isEmpty() ? "" : g.credit() + "  \u00b7  ") + count + (count == 1 ? " track" : " tracks");
                rows.add(new Ui.Row(g.name(), detail, "", mode == 1 ? Glyph.Mark.ARTIST : Glyph.Mark.ALBUM, () -> {
                    group = g.key();
                    if (query().isEmpty()) render(); else search.setText("");
                }, null));
            }
        } else {
            // While songs are still loading, a restored group may not be known yet.
            List<Track> songs = selected != null ? selected.tracks() : group.isEmpty() ? scan.tracks() : Collections.emptyList();
            List<Track> queue = new ArrayList<>();
            for (Track t : songs) {
                if (!q.isEmpty() && !matches(t, q)) continue;
                queue.add(t);
                String artist = Library.credit(t.artist()), album = Library.albumName(t.album());
                String detail = (artist.isEmpty() ? "Artist not tagged" : artist) + (album.isEmpty() ? "" : "  \u00b7  " + album);
                rows.add(new Ui.Row(t.title(), detail, t.duration() > 0 ? Track.time(t.duration()) : "", null,
                        () -> app.player.play(queue, t),
                        () -> app.playlists.trackOptions(t, () -> app.songDetails(t), () -> app.hideTrack(t, scan.info(t)), () -> app.deleteTrack(t))));
            }
        }
        String label;
        if (scanning) label = "Reading local audio...";
        else if (!scan.warning().isEmpty()) label = scan.warning();
        else if (scan.tracks().isEmpty()) label = app.excludedCount() > 0
                ? (app.hiddenCount() > 0 ? "All songs are excluded or removed." : "All songs are excluded.") + " Open Folders to change this."
                : app.hiddenCount() > 0 ? "All tracks are hidden. Open Folders to view removed recordings."
                : app.canReadAudio() ? "No audio yet. Add music to Music or Downloads, or choose a folder."
                : "Allow audio access or choose a music folder to get started.";
        else if (grouped && rows.isEmpty() && q.isEmpty()) label = "Only confirmed recordings appear here. Unmatched tracks stay in Songs.";
        else if (rows.isEmpty()) label = "No matches. Try another name or clear the filter.";
        else label = rows.size() + (grouped ? mode == 1 ? " artist" : " album" : " track") + (rows.size() == 1 ? "" : "s");
        String warning = app.lookupWarning();
        if (!warning.isEmpty()) label += "\n" + warning;
        boolean notice = rows.isEmpty() || !scan.warning().isEmpty() || !warning.isEmpty();
        ui.status(info, label, notice);
        LinearLayout.LayoutParams infoParams = (LinearLayout.LayoutParams) info.getLayoutParams();
        int infoTop = notice ? ui.dp(8) : 0;
        if (infoParams.topMargin != infoTop) { infoParams.topMargin = infoTop; info.setLayoutParams(infoParams); }
        ui.rows(list, rows);
        app.syncBack();
    }

    private boolean matches(Track t, String q) {
        if (Library.key(t.title()).contains(q) || Library.key(t.artist()).contains(q) || Library.key(t.album()).contains(q)) return true;
        Library.Info credits = scan.info(t);
        if (Library.key(credits.albumArtist()).contains(q)) return true;
        for (String name : credits.artists()) if (Library.key(name).contains(q)) return true;
        return false;
    }
}
