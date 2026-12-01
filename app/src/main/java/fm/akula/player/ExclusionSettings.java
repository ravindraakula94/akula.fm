package fm.akula.player;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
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

    void addTo(LinearLayout body, Runnable closeFolders) {
        int folders = store.folders().size(), patterns = store.patterns().size();
        ui.gap(body, 8);
        body.addView(ui.pill(counted("Excluded folders", folders), false, () -> { closeFolders.run(); folders(); }),
                Ui.WRAP, Ui.WRAP);
        ui.gap(body, 8);
        body.addView(ui.pill(counted("Exclusion patterns", patterns), false, () -> { closeFolders.run(); patterns(); }),
                Ui.WRAP, Ui.WRAP);
    }

    private void folders() {
        List<Exclusions.Folder> choices = store.choices(app.rawScan());
        if (choices.isEmpty()) {
            new AlertDialog.Builder(app).setTitle("Excluded folders")
                    .setMessage("No folders with songs yet. Allow device audio or choose a folder first.")
                    .setNegativeButton("Close", null).show();
            return;
        }
        String[] labels = new String[choices.size()];
        boolean[] checked = new boolean[choices.size()];
        List<String> paths = new ArrayList<>(choices.size());
        for (int i = 0; i < labels.length; i++) {
            Exclusions.Folder folder = choices.get(i);
            labels[i] = folder.label() + "  \u00b7  " + songs(folder.songs());
            checked[i] = folder.excluded();
            paths.add(folder.path());
        }
        new AlertDialog.Builder(app).setTitle("Excluded folders")
                .setMultiChoiceItems(labels, checked, (d, which, on) -> {
                    int above = Exclusions.check(paths, checked, which, on);
                    ListView list = ((AlertDialog) d).getListView();
                    for (int i = 0; i < checked.length; i++) list.setItemChecked(i, checked[i]);
                    if (above >= 0) app.message("Uncheck " + choices.get(above).label() + " to include this folder.");
                })
                .setPositiveButton("Save", (d, w) -> {
                    List<String> chosen = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) chosen.add(paths.get(i));
                    if (store.setFolders(chosen)) app.exclusionsChanged("Excluded folders saved");
                })
                .setNegativeButton("Cancel", null).show();
    }

    private void patterns() {
        Library.Scan raw = app.rawScan();
        LinearLayout body = ui.col();
        ui.pad(body, 24, 12);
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
        ui.gap(body, 8);
        LinearLayout list = ui.col();
        body.addView(list);
        ScrollView scroll = new ScrollView(app);
        scroll.addView(body);
        Runnable[] show = new Runnable[1];
        show[0] = () -> {
            list.removeAllViews();
            List<String> saved = store.patterns();
            if (saved.isEmpty()) list.addView(ui.text("No patterns yet.", 14, Ui.SOFT));
            for (String pattern : saved) list.addView(row(pattern, raw, show[0]));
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
        AlertDialog dialog = new AlertDialog.Builder(app).setTitle("Exclusion patterns").setView(scroll)
                .setPositiveButton("Add", null).setNegativeButton("Close", null).show();
        Button add = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        add.setOnClickListener(v -> {
            String pattern = input.getText().toString().trim();
            if (pattern.isEmpty()) { input.setError("Enter a pattern."); return; }
            if (!store.addPattern(pattern)) { input.setError("Already added."); return; }
            input.setText("");
            show[0].run();
            app.exclusionsChanged("Added pattern " + pattern);
        });
        input.setOnEditorActionListener((v, action, event) -> action == EditorInfo.IME_ACTION_DONE && add.performClick());
    }

    private View row(String pattern, Library.Scan raw, Runnable changed) {
        LinearLayout row = ui.row();
        row.setMinimumHeight(ui.dp(56));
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
