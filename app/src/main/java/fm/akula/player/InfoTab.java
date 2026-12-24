package fm.akula.player;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** The Song and Lyrics tabs of Info: a question, the choices that answer it, and ways to find more below them. */
abstract class InfoTab {
    interface Query<T> { List<T> run() throws IOException, InterruptedException; }
    final TrackDetailsDialog info;
    final Ui ui;
    final LinearLayout view;
    final AskLine ask;
    final TextView note;
    private final ChoiceList list;
    private final LinearLayout below;
    private List<ChoiceList.Choice> rows = new ArrayList<>();
    private Future<?> search;
    private int searches;

    InfoTab(TrackDetailsDialog info, Ui ui, String question, String again) {
        this.info = info;
        this.ui = ui;
        view = ui.col();
        ask = new AskLine(ui, question);
        ask.item(again, this::lookUpAgain);
        ask.item("Lookup log", () -> info.log("Lookup log", log()));
        view.addView(ask);
        list = new ChoiceList(ui);
        view.addView(list);
        below = ui.col();
        below.setPadding(0, ui.dp(12), 0, 0);
        view.addView(below);
        note = note(ui);
        view.addView(note);
    }
    /** A soft line that only takes room while it says something. */
    static TextView note(Ui ui) {
        TextView note = ui.text("", 13, Ui.SOFT);
        note.setPadding(0, ui.dp(10), 0, 0);
        note.setVisibility(View.GONE);
        note.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return note;
    }
    static void say(TextView note, String text) {
        Ui.updateText(note, text);
        note.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** Shows what the app knows now. */
    abstract void render();
    abstract void lookUpAgain();
    abstract String log();

    void say(String text) { say(note, text); }
    void show(List<ChoiceList.Choice> choices, String chosen) {
        rows = choices;
        list.show(choices, chosen, info.saving());
        list.setAlpha(info.busy() && choices.stream().noneMatch(c -> c.key().equals(info.saving())) ? .5f : 1);
    }
    boolean listed(String key) { return rows.stream().anyMatch(c -> c.key().equals(key)); }
    void below(View... views) {
        below.removeAllViews();
        for (View part : views) below.addView(part, Ui.MATCH, Ui.WRAP);
        below.setVisibility(views.length == 0 ? View.GONE : View.VISIBLE);
    }

    /** Runs {@code query} off the UI thread. A new search, or closing the sheet, cancels it. */
    <T> void find(Query<T> query, TextView note, Consumer<List<T>> found) {
        if (search != null) search.cancel(true);
        int ticket = ++searches;
        say(note, "Searching...");
        info.hideKeyboard();
        search = info.read(() -> {
            try {
                List<T> results = query.run();
                info.post(() -> { if (ticket == searches) found.accept(results); });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                String problem = Library.clean(e.getMessage());
                info.post(() -> { if (ticket == searches) say(note, problem.isEmpty() ? "Search failed. Try again." : problem); });
            }
        });
    }
    void stopSearch() {
        searches++;
        if (search != null) search.cancel(true);
    }
    /** Scrolls to rows that a search has just added. */
    void reveal(List<String> added) {
        View first = null, last = null;
        for (int i = 0; i < rows.size(); i++) {
            if (!added.contains(rows.get(i).key())) continue;
            if (first == null) first = list.getChildAt(i);
            last = list.getChildAt(i);
        }
        if (first == null) return;
        info.reveal(first, last);
    }
}
