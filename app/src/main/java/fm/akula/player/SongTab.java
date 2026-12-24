package fm.akula.player;

import android.text.TextUtils;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import fm.akula.player.ChoiceList.Choice;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Which song is this? The app's suggestions, songs from a search, names typed by hand and the file's own name. */
final class SongTab extends InfoTab {
    private static final String FILE = "file";
    /** What was current without being suggested, oldest first, and what searches found. Both stay until the sheet closes. */
    private final Map<String, Choice> own = new LinkedHashMap<>(), found = new LinkedHashMap<>();

    SongTab(TrackDetailsDialog info, Ui ui) {
        super(info, ui, "Which song is this?", "Look it up again");
        pills();
    }
    private void pills() {
        stopSearch();
        say("");
        below(ui.pills(ui.pill("Search", false, this::search), ui.pill("Type it yourself", false, this::type)));
    }

    /** Names a state's choice, or is empty while the song still needs one. */
    static String key(TrackCredits.State state) {
        if (state.manualSkip()) return FILE;
        return TrackCredits.ORIGIN_MANUAL_EDIT.equals(state.origin()) ? typedKey(state.shown()) : state.shownInfo().recordingId();
    }
    private static String typedKey(Track song) {
        return "typed:" + song.title() + "\n" + Library.credit(song.artist()) + "\n" + Library.albumName(song.album());
    }

    @Override void render() {
        if (!info.loaded()) return;
        TrackCredits.State state = info.state();
        RecordingMatcher.Report report = info.report();
        String chosen = key(state);
        Map<String, Choice> others = new LinkedHashMap<>(), rows = new LinkedHashMap<>();
        if (report != null) for (RecordingMatcher.Candidate song : report.candidates()) others.put(id(song), suggestion(song));
        boolean settled = !others.isEmpty() || !chosen.isEmpty();
        found.forEach(others::putIfAbsent);
        if (!chosen.isEmpty() && !FILE.equals(chosen) && !others.containsKey(chosen)) own.putIfAbsent(chosen, current(state));
        List<Choice> newest = new ArrayList<>(own.values());
        Collections.reverse(newest);
        newest.forEach(choice -> rows.put(choice.key(), choice));
        others.forEach(rows::putIfAbsent);
        Track raw = state.raw();
        rows.put(FILE, new Choice(FILE, "Keep the file's name", raw.title(), "",
                () -> info.save(FILE, raw, info.credits::clear, "Couldn't go back to the file's name.")));
        show(new ArrayList<>(rows.values()), chosen);
        ask.say(info.lookingUp() ? "Looking it up..." : "");
        if (info.stepping()) return; // The search field has its own note.
        say(settled || info.lookingUp() ? "" : report != null && RecordingMatcher.STATUS_ERROR.equals(report.status())
                ? "Couldn't look this song up. It will retry while the app is open." : "Nothing found for this file's name.");
    }

    private static String id(RecordingMatcher.Candidate song) { return "itunes:" + song.trackId(); }
    private static String detail(String artist, String album) {
        String by = artist.isEmpty() ? "Artist not known" : artist;
        return album.isEmpty() ? by : by + "  \u00b7  " + album;
    }
    private Choice suggestion(RecordingMatcher.Candidate song) {
        String id = id(song), album = song.displayAlbum();
        Track raw = info.state().raw(), shown = new Track(raw.uri(), song.title(), song.artist(), album,
                raw.duration() > 0 ? raw.duration() : song.durationMs());
        return new Choice(id, song.title(), detail(song.artist(), album), ChoiceList.length(raw.duration(), song.durationMs()),
                () -> info.save(id, shown, now -> info.credits.save(now, TrackDetailsDialog.web.match(song)), "Couldn't save this match."));
    }
    private Choice typed(Track song) {
        String artist = Library.credit(song.artist()), album = Library.albumName(song.album()), key = typedKey(song);
        return new Choice(key, song.title(), detail(artist, album), "Typed by you",
                () -> info.save(key, song, now -> info.credits.saveManual(now, song.title(), artist, album), "Couldn't save this name."));
    }
    /** The song's choice when it isn't in the list yet, so that it can be chosen again after another one. */
    private Choice current(TrackCredits.State state) {
        Track song = state.shown();
        if (TrackCredits.ORIGIN_MANUAL_EDIT.equals(state.origin())) return typed(song);
        Library.Info credit = state.shownInfo();
        String artist = Library.credit(song.artist()), album = Library.albumName(song.album());
        RecordingMatcher.Match match = new RecordingMatcher.Match(credit.recordingId(), song.title(), artist, credit.artists(), album,
                credit.albumArtist(), credit.releaseGroupId(), state.recordingDuration());
        return new Choice(credit.recordingId(), song.title(), detail(artist, album),
                ChoiceList.length(state.raw().duration(), state.recordingDuration()),
                () -> info.save(credit.recordingId(), song, now -> info.credits.save(now, match), "Couldn't save this match."));
    }

    private void search() {
        TrackCredits.State state = info.state();
        EditText field = InfoForm.field(ui, "Song title or artist", RecordingMatcher.suggestedQuery(state.raw(), state.rawInfo()));
        Runnable run = () -> search(field);
        InfoForm.action(field, EditorInfo.IME_ACTION_SEARCH, run);
        Button go = ui.pill("Search", true, run);
        LinearLayout bar = ui.largeType() ? ui.col() : ui.row();
        if (ui.largeType()) {
            bar.addView(field, Ui.MATCH, Ui.WRAP);
            ui.gap(bar, 8);
            bar.addView(go, Ui.MATCH, Ui.WRAP);
        } else {
            ui.grow(bar, field);
            LinearLayout.LayoutParams beside = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
            beside.setMarginStart(ui.dp(8));
            bar.addView(go, beside);
        }
        say("");
        below(bar);
        info.step(this::pills);
        info.type(field);
    }
    private void search(EditText field) {
        String query = Library.clean(field.getText().toString());
        if (query.isEmpty()) { field.setError("Enter a song title or artist."); return; }
        field.setError(null);
        find(() -> TrackDetailsDialog.web.songs(query), note, songs -> {
            List<String> added = new ArrayList<>();
            for (RecordingMatcher.Candidate song : songs) {
                if (listed(id(song)) || added.contains(id(song))) continue;
                found.put(id(song), suggestion(song));
                added.add(id(song));
            }
            if (added.isEmpty()) {
                say(songs.isEmpty() ? "No songs found. Try other words." : "Those songs are already in the list.");
                return;
            }
            info.back();
            reveal(added);
        });
    }

    private void type() {
        InfoForm[] form = new InfoForm[1];
        Runnable save = () -> type(form[0]);
        form[0] = new InfoForm(ui, "Type it yourself", info.shown(), "Separate several with , or &", "Album or film",
                EditorInfo.IME_ACTION_DONE, save);
        TextView kept = ui.text("Saved in akula.fm only. Audio files are not modified.", 13, Ui.SOFT);
        kept.setPadding(0, ui.dp(12), 0, 0);
        form[0].view.addView(kept);
        info.open(form[0].view, "Save", true, save);
        info.type(form[0].title);
    }
    private void type(InfoForm form) {
        String title = Library.clean(form.title.getText().toString()), artist = Library.credit(form.artist.getText().toString()),
                album = Library.albumName(form.album.getText().toString());
        if (title.isEmpty() && artist.isEmpty() && album.isEmpty()) {
            form.title.setError("Enter a title, artist, or album.");
            return;
        }
        Track raw = info.state().raw();
        Choice choice = typed(new Track(raw.uri(), title.isEmpty() ? Library.clean(raw.title()) : title, artist, album, raw.duration()));
        own.remove(choice.key());
        own.put(choice.key(), choice);
        info.back();
        info.top();
        choice.pick().run();
    }

    @Override void lookUpAgain() { info.lookUpAgain(); }
    @Override String log() {
        RecordingMatcher.Report report = info.report();
        if (report == null) return "This song hasn't been looked up yet.";
        return "Result: " + (report.reason().isEmpty() ? report.status() : report.reason())
                + "\nQueries: " + (report.queries().isEmpty() ? "None" : TextUtils.join(", ", report.queries()))
                + (report.log().isEmpty() ? "" : "\n\n" + TextUtils.join("\n", report.log()));
    }
}
