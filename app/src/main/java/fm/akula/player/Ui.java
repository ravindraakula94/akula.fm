package fm.akula.player;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.List;

final class Ui {
    static final int BG = 0xff101718, PANEL = 0xff1c2929, SOFT = 0xffaac1b9, INK = 0xffedf8f2, MINT = 0xff79e2b9;
    static final int MATCH = -1, WRAP = -2;
    final Activity ctx;
    Ui(Activity ctx) { this.ctx = ctx; }

    int dp(int n) { return Math.round(n * ctx.getResources().getDisplayMetrics().density); }
    LinearLayout col() {
        LinearLayout v = new LinearLayout(ctx);
        v.setOrientation(LinearLayout.VERTICAL);
        return v;
    }
    LinearLayout row() {
        LinearLayout v = new LinearLayout(ctx);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }
    void pad(View v, int x, int y) { v.setPadding(dp(x), dp(y), dp(x), dp(y)); }
    void grow(LinearLayout row, View view) { row.addView(view, new LinearLayout.LayoutParams(0, WRAP, 1)); }
    void fill(LinearLayout col, View view) { col.addView(view, new LinearLayout.LayoutParams(MATCH, 0, 1)); }
    TextView text(String value, int sp, int color) {
        TextView v = new TextView(ctx);
        v.setText(value);
        v.setTextSize(sp);
        v.setTextColor(color);
        return v;
    }
    TextView heading(String value) {
        TextView v = text(value, 26, INK);
        v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return v;
    }
    Button button(String label, Runnable action) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(48));
        pad(b, 7, 2);
        b.setTextColor(INK);
        b.setBackgroundTintList(ColorStateList.valueOf(PANEL));
        b.setOnClickListener(v -> action.run());
        return b;
    }
    void active(Button b, boolean on) {
        b.setTextColor(on ? BG : INK);
        b.setBackgroundTintList(ColorStateList.valueOf(on ? MINT : PANEL));
        b.setSelected(on);
    }
    void singleLine(TextView v) { v.setSingleLine(); v.setEllipsize(TextUtils.TruncateAt.END); }

    record Row(String title, String detail, Runnable tap, Runnable more) {}
    void rows(ListView list, List<Row> rows) {
        if (list.getAdapter() instanceof RowsAdapter adapter) adapter.replace(rows);
        else list.setAdapter(new RowsAdapter(list, rows));
    }
    private final class RowsAdapter extends BaseAdapter {
        final ListView list;
        List<Row> data;
        RowsAdapter(ListView list, List<Row> data) { this.list = list; this.data = data; }
        void replace(List<Row> next) {
            boolean changed = next.size() != data.size();
            for (int i = 0; !changed && i < next.size(); i++) {
                Row a = data.get(i), b = next.get(i);
                changed = !a.title.equals(b.title) || !a.detail.equals(b.detail) || (a.more == null) != (b.more == null);
            }
            data = next;
            if (changed) notifyDataSetChanged();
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
            v.setOnClickListener(w -> dispatch(v, false));
            v.more.setVisibility(item.more == null ? View.GONE : View.VISIBLE);
            v.more.setContentDescription("More options for " + item.title);
            v.more.setOnClickListener(w -> dispatch(v, true));
            return v;
        }
    }
    private final class RowView extends LinearLayout {
        final TextView title, detail;
        final Button more;
        RowView(Context context) {
            super(context);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(62));
            setFocusable(true);
            LinearLayout names = col();
            pad(names, 4, 6);
            title = text("", 17, INK);
            detail = text("", 13, SOFT);
            singleLine(title);
            singleLine(detail);
            names.addView(title);
            names.addView(detail);
            grow(this, names);
            more = button("\u22ef", () -> {});
            addView(more, dp(48), WRAP);
        }
    }
}
