package fm.akula.player;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import java.util.List;
import java.util.function.Consumer;

final class Ui {
    static final int BG = 0xff101718, PANEL = 0xff1c2929, SOFT = 0xffaac1b9, INK = 0xffedf8f2, MINT = 0xff79e2b9;
    static final int MATCH = -1, WRAP = -2;
    final Activity ctx;
    Ui(Activity ctx) { this.ctx = ctx; }

    int dp(int n) { return Math.round(n * ctx.getResources().getDisplayMetrics().density); }
    boolean shortLandscape() {
        Configuration c = ctx.getResources().getConfiguration();
        return c.screenWidthDp > c.screenHeightDp && c.screenHeightDp <= 500;
    }
    boolean largeType() { return ctx.getResources().getConfiguration().fontScale >= 1.3f; }
    GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius));
        return d;
    }
    RippleDrawable press(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x4079e2b9), shape(color, radius), shape(0xffffffff, radius));
    }
    ImageView cover(int radius) {
        ImageView v = new ImageView(ctx);
        v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        v.setBackground(shape(PANEL, radius)); v.setClipToOutline(true);
        v.setImageDrawable(new CoverTile());
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }
    ImageButton icon(Glyph.Mark mark, String label, int size, int ink, int fill, Runnable click) {
        ImageButton b = new ImageButton(ctx);
        b.setImageDrawable(new Glyph(dp(size), mark, ink));
        b.setScaleType(ImageView.ScaleType.CENTER); b.setPadding(0, 0, 0, 0);
        b.setMinimumWidth(dp(48)); b.setMinimumHeight(dp(48));
        b.setBackground(press(fill, 40)); b.setContentDescription(label); b.setTooltipText(label);
        b.setOnClickListener(v -> click.run());
        return b;
    }
    void iconState(ImageButton b, Glyph.Mark mark, String label, int color, boolean enabled) {
        ((Glyph)b.getDrawable()).set(mark, color);
        if (!label.contentEquals(b.getContentDescription())) { b.setContentDescription(label); b.setTooltipText(label); }
        b.setEnabled(enabled); b.setAlpha(enabled ? 1f : .38f);
    }
    void gap(LinearLayout col, int height) {
        View v = new View(ctx); v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        col.addView(v, 1, dp(height));
    }
    TextView eyebrow(String value) {
        TextView t = text(value, 12, MINT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL)); t.setLetterSpacing(.10f);
        return t;
    }
    LinearLayout col() {
        LinearLayout v = new LinearLayout(ctx);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }
    LinearLayout row() {
        LinearLayout v = new LinearLayout(ctx);
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setBaselineAligned(false);
        return v;
    }
    void pad(View v, int x, int y) { v.setPadding(dp(x), dp(y), dp(x), dp(y)); }
    void grow(LinearLayout row, View view) { row.addView(view, new LinearLayout.LayoutParams(0, WRAP, 1)); }
    void fill(LinearLayout col, View view) { col.addView(view, new LinearLayout.LayoutParams(MATCH, 0, 1)); }
    View pageViewport(LinearLayout page) {
        // Keep the list usable even when large type or the keyboard makes its header taller than the window.
        for (int i = 0; i < page.getChildCount(); i++) {
            View child = page.getChildAt(i);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) child.getLayoutParams();
            if (lp.weight > 0 && lp.height == 0) {
                lp.height = dp(120);
                child.setNestedScrollingEnabled(true);
            }
        }
        NestedScrollView viewport = new NestedScrollView(ctx);
        viewport.setFillViewport(true);
        viewport.addView(page, MATCH, WRAP);
        return viewport;
    }
    TextView text(String value, int sp, int color) {
        TextView v = new TextView(ctx);
        v.setText(value);
        v.setTextSize(sp);
        v.setTextColor(color);
        return v;
    }
    TextView heading(String value) {
        TextView v = text(value, shortLandscape() ? 26 : 32, INK);
        v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        v.setLetterSpacing(-.025f);
        v.setAccessibilityHeading(true);
        return v;
    }
    EditText field(String hint) {
        EditText field = new EditText(ctx);
        field.setSingleLine(); field.setHint(hint); field.setTextSize(16);
        field.setTextColor(INK); field.setHintTextColor(SOFT);
        GradientDrawable focus = shape(PANEL, 14); focus.setStroke(dp(1), MINT);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, focus);
        states.addState(new int[0], shape(PANEL, 14));
        field.setBackground(states); field.setMinHeight(dp(48)); pad(field, 14, 8);
        return field;
    }
    EditText searchField(String hint) {
        EditText field = field(hint);
        field.setCompoundDrawablesRelativeWithIntrinsicBounds(new Glyph(dp(19), Glyph.Mark.SEARCH, SOFT), null, null, null);
        field.setCompoundDrawablePadding(dp(9));
        return field;
    }
    Button pill(String label, boolean primary, Runnable action) {
        Button b = button(label, action);
        b.setBackgroundTintList(null); b.setStateListAnimator(null);
        b.setTextColor(primary ? BG : MINT); b.setBackground(press(primary ? MINT : PANEL, 14));
        pad(b, 14, 5);
        return b;
    }
    Button segment(String label, Runnable action) {
        Button b = button(label, action);
        b.setBackgroundTintList(null); b.setStateListAnimator(null);
        int[] selected = {android.R.attr.state_selected};
        StateListDrawable bg = new StateListDrawable();
        bg.addState(selected, press(MINT, 11)); bg.addState(new int[0], press(Color.TRANSPARENT, 11));
        b.setBackground(bg);
        b.setTextColor(new ColorStateList(new int[][]{selected, new int[0]}, new int[]{BG, SOFT}));
        return b;
    }
    void status(TextView v, String message, boolean notice) {
        v.setText(message);
        pad(v, notice ? 15 : 3, notice ? 15 : 9);
        v.setBackground(notice ? shape(PANEL, 14) : null);
    }
    Button button(String label, Runnable action) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setMinWidth(dp(48));
        b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        pad(b, 7, 2);
        b.setTextColor(INK);
        b.setBackgroundTintList(ColorStateList.valueOf(PANEL));
        b.setOnClickListener(v -> action.run());
        return b;
    }
    Button tab(String label, Glyph.Mark mark, int index, int count, Runnable action) {
        Button b = segment(label, action);
        b.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        b.setSingleLine(false);
        b.setLetterSpacing(0); b.setIncludeFontPadding(false);
        pad(b, 3, 4);
        StateListDrawable symbol = new StateListDrawable();
        symbol.addState(new int[]{android.R.attr.state_selected}, new Glyph(dp(20), mark, BG));
        symbol.addState(new int[0], new Glyph(dp(20), mark, SOFT));
        b.setCompoundDrawablesWithIntrinsicBounds(null, symbol, null, null);
        b.setCompoundDrawablePadding(dp(2));
        b.setContentDescription(label + ", tab " + (index + 1) + " of " + count);
        return b;
    }
    static void readAfter(View view, View previous) {
        if (previous.getId() == View.NO_ID) previous.setId(View.generateViewId());
        view.setAccessibilityTraversalAfter(previous.getId());
    }
    void singleLine(TextView v) { v.setSingleLine(); v.setEllipsize(TextUtils.TruncateAt.END); }
    static void updateText(TextView view, CharSequence value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }

    /** {@code stack} fills a record stack that takes the place of the number or badge. */
    record Row(String title, String detail, String duration, Glyph.Mark badge, Runnable tap, Runnable more, Consumer<RecordStack> stack) {
        Row(String title, String detail, String duration, Glyph.Mark badge, Runnable tap, Runnable more) {
            this(title, detail, duration, badge, tap, more, null);
        }
    }
    void rows(ListView list, List<Row> rows) {
        if (list.getAdapter() instanceof RowsAdapter adapter) adapter.replace(rows);
        else list.setAdapter(new RowsAdapter(list, rows));
    }
    /** Fills the stacks on screen again, in case their songs or covers changed. */
    void restack(ListView list) {
        if (list.getAdapter() instanceof RowsAdapter adapter) adapter.restack();
    }
    private final class RowsAdapter extends BaseAdapter {
        final ListView list;
        List<Row> data;
        private int textStart;
        RowsAdapter(ListView list, List<Row> data) { this.list = list; this.data = data; divide(); }
        void replace(List<Row> next) {
            boolean changed = next.size() != data.size();
            for (int i = 0; !changed && i < next.size(); i++) {
                Row a = data.get(i), b = next.get(i);
                changed = !a.title.equals(b.title) || !a.detail.equals(b.detail) || !a.duration.equals(b.duration)
                        || a.badge != b.badge || (a.more == null) != (b.more == null) || (a.stack == null) != (b.stack == null);
            }
            data = next;
            divide();
            if (changed) notifyDataSetChanged(); else restack();
        }
        /** Starts the divider where the text does: after a stack, or after a number or badge. */
        private void divide() {
            int start = dp(!data.isEmpty() && data.get(0).stack != null ? 78 : 43);
            if (start == textStart) return;
            textStart = start;
            list.setDivider(new InsetDrawable(new ColorDrawable(0xff293735), start, 0, dp(4), 0));
            list.setDividerHeight(dp(1));
        }
        void restack() {
            for (int i = 0; i < list.getChildCount(); i++) {
                int pos = list.getFirstVisiblePosition() + i;
                if (list.getChildAt(i) instanceof RowView v && pos < getCount() && getItem(pos).stack != null)
                    getItem(pos).stack.accept(v.stack());
            }
        }
        @Override public int getCount() { return data.size(); }
        @Override public Row getItem(int pos) { return data.get(pos); }
        @Override public long getItemId(int pos) { return pos; }
        private void dispatch(View row, boolean more) {
            int pos = list.getPositionForView(row);
            if (pos == ListView.INVALID_POSITION || pos >= getCount()) return;
            Runnable action = more ? getItem(pos).more : getItem(pos).tap;
            if (action != null) action.run();
        }
        @Override public View getView(int pos, View recycled, ViewGroup parent) {
            Row item = getItem(pos);
            RowView v = recycled == null ? new RowView(ctx) : (RowView) recycled;
            v.title.setText(item.title);
            v.detail.setText(item.detail);
            v.duration.setText(item.duration);
            v.duration.setVisibility(item.duration.isEmpty() ? View.GONE : View.VISIBLE);
            v.number.setVisibility(item.badge == null && item.stack == null ? View.VISIBLE : View.GONE);
            v.badge.setVisibility(item.badge == null ? View.GONE : View.VISIBLE);
            if (item.badge == null) v.number.setText(Integer.toString(pos + 1));
            else ((Glyph)v.badge.getDrawable()).set(item.badge, MINT);
            if (item.stack != null) item.stack.accept(v.stack());
            else if (v.stack != null) v.stack.release();
            if (v.stack != null) v.stack.setVisibility(item.stack == null ? View.GONE : View.VISIBLE);
            v.setContentDescription(item.title + ", " + item.detail + (item.duration.isEmpty() ? "" : ", " + item.duration));
            v.setOnClickListener(w -> dispatch(v, false));
            v.more.setVisibility(item.more == null ? View.GONE : View.VISIBLE);
            v.arrow.setVisibility(item.more == null ? View.VISIBLE : View.GONE);
            v.more.setContentDescription("More options for " + item.title);
            v.more.setOnClickListener(w -> dispatch(v, true));
            return v;
        }
    }
    private final class RowView extends LinearLayout {
        final TextView title, detail, number, duration;
        final ImageView badge, arrow;
        final ImageButton more;
        private RecordStack stack;
        RowView(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(64));
            setFocusable(true);
            setScreenReaderFocusable(true);
            setBackground(press(Color.TRANSPARENT, 12));
            number = text("", 13, SOFT);
            number.setGravity(Gravity.CENTER); number.setFontFeatureSettings("tnum");
            number.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(number, dp(34), WRAP);
            badge = marker(Glyph.Mark.ALBUM, 21, MINT); badge.setBackground(shape(PANEL, 10));
            addView(badge, dp(36), dp(36));
            LinearLayout names = col();
            pad(names, 9, 8);
            title = text("", 17, INK);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            detail = text("", 13, SOFT);
            title.setMaxLines(largeType() ? 2 : 1); title.setEllipsize(TextUtils.TruncateAt.END);
            detail.setMaxLines(largeType() ? 2 : 1); detail.setEllipsize(TextUtils.TruncateAt.END);
            names.addView(title);
            names.addView(detail);
            grow(this, names);
            duration = text("", 13, SOFT); duration.setFontFeatureSettings("tnum");
            addView(duration);
            more = icon(Glyph.Mark.MORE, "More options", 18, SOFT, Color.TRANSPARENT, () -> {});
            addView(more, dp(48), dp(48));
            arrow = marker(Glyph.Mark.FORWARD, 16, SOFT);
            addView(arrow, dp(48), dp(48));
        }
        /** Made on first use, since only playlists have one. */
        RecordStack stack() {
            if (stack == null) {
                stack = new RecordStack(Ui.this, 1);
                LayoutParams size = new LayoutParams(WRAP, WRAP);
                size.setMarginEnd(dp(3));
                addView(stack, 0, size);
            }
            return stack;
        }
    }
    ImageView marker(Glyph.Mark mark, int size, int color) {
        ImageView v = new ImageView(ctx);
        v.setImageDrawable(new Glyph(dp(size), mark, color)); v.setScaleType(ImageView.ScaleType.CENTER);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    LinearLayout block(int padding) {
        LinearLayout v = col();
        v.setBackground(shape(PANEL, 16));
        v.setClipToOutline(true);
        pad(v, padding, padding);
        return v;
    }
    LinearLayout pills(Button... pills) {
        boolean stack = largeType();
        LinearLayout v = stack ? col() : row();
        for (int i = 0; i < pills.length; i++) {
            LinearLayout.LayoutParams size = stack ? new LinearLayout.LayoutParams(MATCH, WRAP) : new LinearLayout.LayoutParams(0, WRAP, 1);
            if (i > 0 && stack) size.topMargin = dp(8);
            else if (i > 0) size.setMarginStart(dp(8));
            v.addView(pills[i], size);
        }
        return v;
    }
    void link(LinearLayout block, String title, String detail, Runnable action) {
        LinearLayout row = option(block, title, detail, action);
        row.setMinimumHeight(dp(60));
        row.setPaddingRelative(dp(16), dp(10), dp(8), dp(10));
        row.addView(marker(Glyph.Mark.FORWARD, 16, SOFT), dp(32), dp(32));
    }
    /** A tappable row in a {@link #block}, announced as a button, with an optional detail under its title. */
    LinearLayout option(LinearLayout block, String title, String detail, Runnable action) {
        rule(block);
        LinearLayout row = row();
        row.setBackground(press(Color.TRANSPARENT, 0));
        row.setMinimumHeight(dp(56));
        row.setPaddingRelative(dp(16), dp(10), dp(16), dp(10));
        row.setFocusable(true);
        row.setOnClickListener(v -> action.run());
        row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        LinearLayout names = col();
        TextView name = text(title, 16, INK);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        names.addView(name);
        if (detail != null && !detail.isEmpty()) names.addView(text(detail, 13, SOFT));
        grow(row, names);
        block.addView(row, MATCH, WRAP);
        return row;
    }
    /** A checkbox row in a {@link #block}, using Android's checkbox mark in mint. */
    CheckBox check(LinearLayout block, String label, boolean on) {
        rule(block);
        TypedArray theme = ctx.obtainStyledAttributes(new int[]{android.R.attr.listChoiceIndicatorMultiple});
        Drawable mark = theme.getDrawable(0);
        theme.recycle();
        CheckBox box = new CheckBox(ctx);
        box.setBackground(press(Color.TRANSPARENT, 0));
        box.setButtonDrawable(null);
        box.setCompoundDrawablesRelativeWithIntrinsicBounds(mark, null, null, null);
        box.setCompoundDrawableTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{MINT, SOFT}));
        box.setCompoundDrawablePadding(dp(10));
        box.setPaddingRelative(dp(9), dp(8), dp(16), dp(8));
        box.setMinHeight(dp(56));
        box.setText(label); box.setTextSize(15); box.setTextColor(INK);
        box.setChecked(on);
        block.addView(box, MATCH, WRAP);
        return box;
    }
    void rule(LinearLayout block) {
        if (block.getChildCount() == 0) return;
        View rule = new View(ctx);
        rule.setBackgroundColor(0xff293735);
        LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(MATCH, dp(1));
        line.setMarginStart(dp(16)); line.setMarginEnd(dp(16));
        block.addView(rule, line);
    }
    Card card(String eyebrow, String title) { return new Card(eyebrow, title); }
    /** A card about one song or video, whose long name gets a smaller heading and an optional line under it. */
    Card menu(String eyebrow, String title, String detail) {
        Card card = new Card(eyebrow, title);
        card.heading.setTextSize(20);
        card.heading.setMaxLines(3);
        card.heading.setEllipsize(TextUtils.TruncateAt.END);
        if (detail != null && !detail.isEmpty()) {
            TextView line = text(detail, 14, SOFT);
            singleLine(line);
            card.body.addView(line);
        }
        return card;
    }
    /** Asks before {@code action}, which runs after the card closes. */
    void confirm(String eyebrow, String title, String message, String label, Runnable action) {
        Card card = new Card(eyebrow, title);
        card.message(message);
        card.action("Cancel", false, null);
        card.action(label, true, action);
        card.show();
    }
    void notice(String eyebrow, String title, String message) {
        Card card = new Card(eyebrow, title);
        card.message(message);
        card.action("Close", false, null);
        card.show();
    }

    final class Card {
        final Dialog dialog = new Dialog(ctx);
        final TextView heading;
        final LinearLayout body = col();
        private final LinearLayout content = col(), actions = row();
        private LinearLayout options;

        private Card(String eyebrow, String title) {
            boolean compact = shortLandscape();
            int side = compact ? 16 : 20;
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setTitle(title);
            content.setPadding(dp(side), dp(compact ? 14 : 20), dp(side), dp(4));
            content.addView(eyebrow(eyebrow));
            heading = heading(title);
            heading.setTextSize(compact ? 22 : 26);
            content.addView(heading);
            gap(content, 6);
            content.addView(body, MATCH, WRAP);
            ScrollView scroll = new ScrollView(ctx);
            scroll.setVerticalFadingEdgeEnabled(true);
            scroll.setFadingEdgeLength(dp(24));
            scroll.addView(content, MATCH, WRAP);
            actions.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            actions.setPadding(dp(side), dp(8), dp(side), dp(compact ? 12 : 16));
            LinearLayout sheet = col();
            GradientDrawable surface = shape(BG, 24);
            surface.setStroke(dp(1), 0xff293735);
            sheet.setBackground(surface);
            sheet.setClipToOutline(true);
            sheet.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 1));
            sheet.addView(actions, MATCH, WRAP);
            dialog.setContentView(sheet);
        }
        Runnable closing(Runnable action) { return () -> { dialog.dismiss(); action.run(); }; }
        TextView message(String value) {
            TextView v = text(value, 15, SOFT);
            body.addView(v);
            return v;
        }
        /** Adds a row to the card's menu. Tapping it closes the card, then runs {@code action}. */
        LinearLayout option(String title, String detail, Runnable action) {
            if (options == null) {
                gap(body, body.getChildCount() > 0 ? 14 : 8);
                options = block(0);
                body.addView(options, MATCH, WRAP);
            }
            return Ui.this.option(options, title, detail, closing(action));
        }
        Button action(String label, boolean primary, Runnable action) {
            return add(pill(label, primary, action == null ? dialog::dismiss : closing(action)));
        }
        /** Adds a pill that leaves the card open, so a form can show an error or close itself. */
        Button stay(String label, boolean primary, Runnable action) { return add(pill(label, primary, action)); }
        private Button add(Button pill) {
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(WRAP, WRAP);
            if (actions.getChildCount() > 0) size.setMarginStart(dp(8));
            actions.addView(pill, size);
            return pill;
        }
        void show() {
            int count = actions.getChildCount();
            if (count == 0) {
                actions.setVisibility(View.GONE);
                content.setPadding(content.getPaddingLeft(), content.getPaddingTop(), content.getPaddingRight(),
                        dp(shortLandscape() ? 12 : 16));
            } else if (count > 1 && largeType() && !shortLandscape()) {
                // Stacked like Android's own dialog buttons: full width, main action on top.
                View[] pills = new View[count];
                for (int i = 0; i < count; i++) pills[i] = actions.getChildAt(count - 1 - i);
                actions.removeAllViews();
                actions.setOrientation(LinearLayout.VERTICAL);
                for (int i = 0; i < count; i++) {
                    LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(MATCH, WRAP);
                    if (i > 0) size.topMargin = dp(8);
                    actions.addView(pills[i], size);
                }
            }
            Window window = dialog.getWindow();
            WindowCompat.setDecorFitsSystemWindows(window, true);
            window.setBackgroundDrawable(new InsetDrawable(new ColorDrawable(Color.TRANSPARENT), 0, dp(16), 0, dp(16)));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(.65f);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            View root = ctx.getWindow().getDecorView();
            WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
            Insets bars = insets == null ? Insets.NONE : insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            int screen = root.getWidth() > 0 ? root.getWidth() : ctx.getResources().getDisplayMetrics().widthPixels;
            dialog.show();
            window.setLayout(Math.min(dp(shortLandscape() ? 560 : 440), screen - bars.left - bars.right - dp(32)),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }
}
