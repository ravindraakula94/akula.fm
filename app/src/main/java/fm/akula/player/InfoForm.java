package fm.akula.player;

import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Title, artist and album fields that take over a tab of the Info sheet. */
final class InfoForm {
    final LinearLayout view;
    final EditText title, artist, album;
    private final Ui ui;

    /** {@code last} is the keyboard's action in the last field, which runs {@code submit} like the sheet's button. */
    InfoForm(Ui ui, String heading, Track song, String artistHint, String albumHint, int last, Runnable submit) {
        this.ui = ui;
        view = ui.col();
        view.addView(new AskLine(ui, heading));
        title = add("Title", "Song title", song.title());
        artist = add("Artist", artistHint, Library.credit(song.artist()));
        album = add("Album", albumHint, Library.albumName(song.album()));
        for (EditText field : new EditText[]{title, artist}) field.setImeOptions(field.getImeOptions() | EditorInfo.IME_ACTION_NEXT);
        action(album, last, submit);
    }
    private EditText add(String name, String hint, String value) {
        TextView label = ui.text(name, 13, Ui.SOFT);
        label.setPadding(0, ui.dp(view.getChildCount() > 1 ? 12 : 0), 0, ui.dp(4));
        view.addView(label);
        EditText field = field(ui, hint, value);
        label.setLabelFor(field.getId());
        view.addView(field, Ui.MATCH, Ui.WRAP);
        return field;
    }

    static EditText field(Ui ui, String hint, String value) {
        EditText field = ui.field(hint);
        field.setId(EditText.generateViewId());
        GradientDrawable focus = ui.shape(Ui.PANEL, 14), rest = ui.shape(Ui.PANEL, 14);
        focus.setStroke(ui.dp(1), Ui.MINT);
        rest.setStroke(ui.dp(1), 0xff3a4f4c);
        StateListDrawable look = new StateListDrawable();
        look.addState(new int[]{android.R.attr.state_focused}, focus);
        look.addState(new int[0], rest);
        field.setBackground(look);
        field.setImeOptions(EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        field.setText(value);
        field.setSelection(field.length());
        return field;
    }
    static void action(EditText field, int action, Runnable run) {
        field.setImeOptions(field.getImeOptions() | action);
        field.setOnEditorActionListener((v, got, event) -> {
            if (got != action && got != EditorInfo.IME_NULL) return false;
            // A hardware Enter key reports both its press and its release.
            if (event == null || event.getAction() == android.view.KeyEvent.ACTION_DOWN) run.run();
            return true;
        });
    }
}
