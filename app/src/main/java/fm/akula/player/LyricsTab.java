package fm.akula.player;

import android.text.TextUtils;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;
import fm.akula.player.ChoiceList.Choice;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Which lyrics fit? The words in use, the app's other suggestions and what a search finds. */
final class LyricsTab extends InfoTab {
    private static final String PICK_FIRST = "Pick the song first, then its lyrics show up here.", NONE = "none";
    /** Keyed by the words themselves, because saved lyrics don't tell where in the list they came from. */
    private final Map<String, Choice> rows = new LinkedHashMap<>();
    private TrackCredits.State song;

    LyricsTab(TrackDetailsDialog info, Ui ui) {
        super(info, ui, "Which lyrics fit?", "Look them up again");
    }
    private void pills() {
        stopSearch();
        below(ui.pills(ui.pill("Search", false, this::search)));
    }

    @Override void render() {
        if (!info.loaded()) return;
        TrackCredits.State state = info.state();
        boolean known = state.hasOverride();
        if (song == null || !song.shown().equals(state.shown()) || !song.shownInfo().equals(state.shownInfo())) {
            // Lyrics belong to one recording, so another song starts a new list.
            rows.clear();
            song = state;
            if (known) pills(); else below();
        }
        ask.menu(known);
        AutoLyrics.Report report = info.lyricsReport();
        String chosen = info.words();
        if (known) {
            Map<String, Choice> suggested = new LinkedHashMap<>();
            if (report != null) for (AutoLyrics.Option option : report.candidates()) suggested.put(option.text().body(), choice(option));
            if (!chosen.isEmpty() && !rows.containsKey(chosen)) {
                // The words in use come first. Choosing others later leaves the order alone.
                Map<String, Choice> rest = new LinkedHashMap<>(rows);
                rows.clear();
                rows.put(chosen, suggested.getOrDefault(chosen, current(state)));
                rest.forEach(rows::putIfAbsent);
            }
            suggested.forEach(rows::putIfAbsent);
        }
        List<Choice> choices = new ArrayList<>(rows.values());
        if (!rows.isEmpty() || info.silent())
            choices.add(new Choice(NONE, "No lyrics", "", "", () -> info.saveLyrics(NONE, AutoLibrary.NO_LYRICS)));
        show(choices, info.silent() ? NONE : chosen);
        boolean looking = known && info.lookingForLyrics();
        ask.say(!known ? PICK_FIRST : looking ? "Looking for lyrics..." : choices.isEmpty() ? "No lyrics found." : "");
        say(known && !looking && choices.isEmpty() && report != null && report.failed()
                ? "Couldn't look for lyrics. It will retry while the app is open." : "");
    }

    private static String firstLines(String text) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.trim().isEmpty()) lines.add(line.trim());
            if (lines.size() == 2) break;
        }
        return String.join("\n", lines);
    }
    private Choice choice(AutoLyrics.Option option) {
        TrackCredits.State state = info.state();
        long length = state.recordingDuration() > 0 ? state.recordingDuration() : state.shown().duration();
        return choice(option.trackName().isEmpty() ? state.shown().title() : option.trackName(), option.text(),
                "embedded".equals(option.id()) ? "From the file" : ChoiceList.length(length, option.durationMs()));
    }
    private Choice current(TrackCredits.State state) {
        AutoLyrics.Text text = info.lyrics().text();
        return choice(state.shown().title(), text, text.source().startsWith("Embedded") ? "From the file" : "");
    }
    private Choice choice(String title, AutoLyrics.Text text, String note) {
        return new Choice(text.body(), title, firstLines(text.body()), note, () -> info.saveLyrics(text.body(), text));
    }

    private void search() {
        InfoForm[] form = new InfoForm[1];
        TextView note = InfoTab.note(ui);
        Runnable run = () -> search(form[0], note);
        form[0] = new InfoForm(ui, "Search for lyrics", info.shown(), "Optional", "Leave empty to search wider",
                EditorInfo.IME_ACTION_SEARCH, run);
        form[0].view.addView(note);
        info.open(form[0].view, "Search", true, run);
        info.type(form[0].title);
    }
    private void search(InfoForm form, TextView note) {
        String title = Library.clean(form.title.getText().toString()), artist = Library.clean(form.artist.getText().toString()),
                album = Library.clean(form.album.getText().toString());
        if (title.isEmpty()) { form.title.setError("Enter a song title."); return; }
        form.title.setError(null);
        TrackCredits.State state = info.state();
        long length = state.recordingDuration() > 0 ? state.recordingDuration() : state.shown().duration();
        find(() -> TrackDetailsDialog.web.lyrics(title, artist, album, length), note, options -> {
            List<String> added = new ArrayList<>();
            for (AutoLyrics.Option option : options)
                if (rows.putIfAbsent(option.text().body(), choice(option)) == null) added.add(option.text().body());
            if (added.isEmpty()) {
                say(note, options.isEmpty() ? "No lyrics found. Try without the album, or a shorter title." : "Those lyrics are already in the list.");
                return;
            }
            info.back();
            reveal(added);
        });
    }

    @Override void lookUpAgain() { info.lookUpLyricsAgain(); }
    @Override String log() {
        AutoLyrics.Report report = info.lyricsReport();
        if (report == null) return "Lyrics haven't been looked up for this song yet.";
        return "Result: " + (report.reason().isEmpty() ? report.status() : report.reason())
                + (report.log().isEmpty() ? "" : "\n\n" + TextUtils.join("\n", report.log()));
    }
}
