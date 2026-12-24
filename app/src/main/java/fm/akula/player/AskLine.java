package fm.akula.player;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

/** The question above a tab's choices. It also tells what the app is doing, and keeps what's rarely needed behind •••. */
final class AskLine extends LinearLayout {
    final TextView text;
    private final Ui ui;
    private final String question;
    private final ImageButton more;
    private final LinearLayout menu;
    private final PopupWindow popup;

    AskLine(Ui ui, String question) {
        super(ui.ctx);
        this.ui = ui;
        this.question = question;
        setGravity(Gravity.CENTER_VERTICAL);
        setMinimumHeight(ui.dp(48));
        // The dots line up with the choices below, so their button reaches past them.
        LayoutParams size = new LayoutParams(Ui.MATCH, Ui.WRAP);
        size.setMarginEnd(-ui.dp(10));
        setLayoutParams(size);
        text = ui.text(question, 15, Ui.SOFT);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        text.setAccessibilityHeading(true);
        text.setPaddingRelative(0, 0, ui.dp(10), 0);
        ui.grow(this, text);
        menu = ui.col();
        menu.setBackground(ui.shape(0xff2a3b3b, 14));
        menu.setClipToOutline(true);
        popup = new PopupWindow(menu, Ui.WRAP, Ui.WRAP, true);
        popup.setBackgroundDrawable(ui.shape(0xff2a3b3b, 14));
        popup.setElevation(ui.dp(10));
        more = ui.icon(Glyph.Mark.MORE, "More", 20, Ui.SOFT, Color.TRANSPARENT, this::open);
        more.setVisibility(View.GONE);
        addView(more, ui.dp(48), ui.dp(48));
    }

    /** Adds a row to the ••• menu and shows its button. */
    void item(String label, Runnable action) {
        Button row = ui.pill(label, false, () -> { popup.dismiss(); action.run(); });
        row.setTextSize(15);
        row.setTextColor(Ui.INK);
        row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        row.setBackground(ui.press(Color.TRANSPARENT, 0));
        ui.pad(row, 18, 6);
        menu.addView(row, Ui.MATCH, Ui.WRAP);
        menu(true);
    }
    /** Shows or hides the ••• button. */
    void menu(boolean on) { more.setVisibility(on ? View.VISIBLE : View.GONE); }

    /** Shows what's going on in place of the question, or the question again when {@code status} is empty. */
    void say(String status) { Ui.updateText(text, status.isEmpty() ? question : status); }

    private void open() {
        // It can only end where the choices end once its width is known.
        menu.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED);
        popup.setWidth(menu.getMeasuredWidth());
        popup.showAsDropDown(more, -ui.dp(10), -ui.dp(4), Gravity.END);
    }

    @Override protected void onDetachedFromWindow() {
        popup.dismiss();
        super.onDetachedFromWindow();
    }
}
