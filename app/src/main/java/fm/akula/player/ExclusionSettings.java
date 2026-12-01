package fm.akula.player;

import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The Excluded folders and Exclusion patterns dialogs opened from Music folders. */
final class ExclusionSettings {
    private final MainActivity app;
    private final Ui ui;
    private final Exclusions store;

    ExclusionSettings(MainActivity app, Ui ui, Exclusions store) {
        this.app = app;
        this.ui = ui;
        this.store = store;
    }

    void addTo(LinearLayout block, Runnable closeFolders) {
        int folders = store.folders().size(), patterns = store.patterns().size();
        ui.link(block, counted("Excluded folders", folders), "Hide songs in folders you pick",
                () -> { closeFolders.run(); folders(); });
        ui.link(block, counted("Exclusion patterns", patterns), "Hide songs by name, like *ringtone*",
                () -> { closeFolders.run(); patterns(); });
    }

    private void folders() {
        List<Exclusions.Folder> choices = store.choices(app.rawScan());
        if (choices.isEmpty()) {
            ui.notice("LIBRARY", "Excluded folders", "No folders with songs yet. Allow device audio or choose a folder first.");
            return;
        }
        boolean[] checked = new boolean[choices.size()];
        List<String> paths = new ArrayList<>(choices.size());
        Ui.Card card = ui.card("LIBRARY", "Excluded folders");
        ui.gap(card.body, 8);
        LinearLayout list = ui.block(0);
        CheckBox[] boxes = new CheckBox[choices.size()];
        for (int i = 0; i < boxes.length; i++) {
            Exclusions.Folder folder = choices.get(i);
            checked[i] = folder.excluded();
            paths.add(folder.path());
            boxes[i] = ui.check(list, folder.label() + "  \u00b7  " + songs(folder.songs()), checked[i]);
            int which = i;
            boxes[i].setOnClickListener(v -> {
                boolean on = boxes[which].isChecked();
                checked[which] = on;
                int above = Exclusions.check(paths, checked, which, on);
                for (int j = 0; j < boxes.length; j++) boxes[j].setChecked(checked[j]);
                if (above >= 0) app.message("Uncheck " + choices.get(above).label() + " to include this folder.");
            });
        }
        card.body.addView(list, Ui.MATCH, Ui.WRAP);
        card.action("Cancel", false, null);
        card.action("Save", true, () -> {
            List<String> chosen = new ArrayList<>();
            for (int i = 0; i < checked.length; i++) if (checked[i]) chosen.add(paths.get(i));
            if (store.setFolders(chosen)) app.exclusionsChanged("Excluded folders saved");
        });
        card.show();
    }

    private void patterns() {
        Library.Scan raw = app.rawScan();
        Ui.Card card = ui.card("LIBRARY", "Exclusion patterns");
        LinearLayout body = card.body;
        body.addView(ui.text("Use * for any text and ? for one character, like *ringtone* or *.amr", 14, Ui.SOFT));
        ui.gap(body, 12);
        EditText input = ui.field("New pattern");
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        body.addView(input);
        TextView preview = ui.text("", 13, Ui.SOFT);
        preview.setPadding(ui.dp(4), ui.dp(6), ui.dp(4), 0);
        preview.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        preview.setVisibility(View.GONE);
        body.addView(preview);
        ui.gap(body, 14);
        LinearLayout list = ui.block(0);
        body.addView(list, Ui.MATCH, Ui.WRAP);
        Runnable[] show = new Runnable[1];
        show[0] = () -> {
            list.removeAllViews();
            List<String> saved = store.patterns();
            if (saved.isEmpty()) {
                TextView none = ui.text("No patterns yet.", 14, Ui.SOFT);
                ui.pad(none, 16, 16);
                list.addView(none);
            }
            for (String pattern : saved) {
                ui.rule(list);
                list.addView(row(pattern, raw, show[0]));
            }
        };
        show[0].run();
        Runnable recount = () -> {
            String typed = input.getText().toString().trim();
            preview.setText(typed.isEmpty() ? "" : excludes(raw, typed));
            preview.setVisibility(typed.isEmpty() ? View.GONE : View.VISIBLE);
        };
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { preview.removeCallbacks(recount); preview.postDelayed(recount, 150); }
        });
        card.action("Close", false, null);
        Button add = card.stay("Add", true, () -> {
            String pattern = input.getText().toString().trim();
            if (pattern.isEmpty()) { input.setError("Enter a pattern."); return; }
            if (!store.addPattern(pattern)) { input.setError("Already added."); return; }
            input.setText("");
            show[0].run();
            app.exclusionsChanged("Added pattern " + pattern);
        });
        input.setOnEditorActionListener((v, action, event) -> action == EditorInfo.IME_ACTION_DONE && add.performClick());
        card.show();
    }

    private View row(String pattern, Library.Scan raw, Runnable changed) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(56));
        row.setPaddingRelative(ui.dp(16), ui.dp(8), ui.dp(8), ui.dp(8));
        LinearLayout text = ui.col();
        TextView name = ui.text(pattern, 15, Ui.INK);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        ui.singleLine(name);
        text.addView(name);
        text.addView(ui.text(excludes(raw, pattern), 13, Ui.SOFT));
        ui.grow(row, text);
        Button remove = ui.pill("Remove", false, () -> {
            if (!store.removePattern(pattern)) return;
            changed.run();
            app.exclusionsChanged("Removed pattern " + pattern);
        });
        remove.setBackground(ui.press(Ui.BG, 14));
        remove.setContentDescription("Remove " + pattern);
        row.addView(remove, Ui.WRAP, Ui.WRAP);
        return row;
    }

    private static String excludes(Library.Scan raw, String pattern) {
        int n = Exclusions.count(raw, Exclusions.rules(Collections.emptyList(), Collections.singletonList(pattern)));
        return "Excludes " + songs(n);
    }
    private static String songs(int n) { return n + (n == 1 ? " song" : " songs"); }
    private static String counted(String label, int n) { return n > 0 ? label + " (" + n + ")" : label; }
}
