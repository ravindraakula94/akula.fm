package fm.akula.player;

import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import java.util.List;

/** Choices with round marks, of which one can be ticked. Tapping another one is all it takes to choose it. */
final class ChoiceList extends LinearLayout {
    static final String SAME = "Same length";
    /** {@code note} ends the title's line. {@code detail} may have two lines. */
    record Choice(String key, String title, String detail, String note, Runnable pick) {}
    private final Ui ui;
    private final Paint line = new Paint();

    ChoiceList(Ui ui) {
        super(ui.ctx);
        this.ui = ui;
        setOrientation(VERTICAL);
        setBackground(ui.shape(Ui.PANEL, 16));
        setClipToOutline(true);
        line.setColor(0xff293735);
    }

    /** How long another version is next to the song: "Same length", "13 s shorter" or "2 min longer". */
    static String length(long song, long other) {
        if (song <= 0 || other <= 0) return "";
        long off = Math.round((other - song) / 1000.0), by = Math.abs(off);
        if (by <= 2) return SAME;
        return (by < 60 ? by + " s" : Math.round(by / 60.0) + " min") + (off < 0 ? " shorter" : " longer");
    }

    /** Rows stay in place where they can, so scrolling and screen readers don't lose theirs. */
    void show(List<Choice> choices, String chosen, String saving) {
        while (getChildCount() > choices.size()) removeViewAt(getChildCount() - 1);
        while (getChildCount() < choices.size()) addView(new Row(), Ui.MATCH, Ui.WRAP);
        for (int i = 0; i < choices.size(); i++) {
            Choice choice = choices.get(i);
            ((Row) getChildAt(i)).bind(choice, choice.key.equals(chosen), choice.key.equals(saving));
        }
        setVisibility(choices.isEmpty() ? GONE : VISIBLE);
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        for (int i = 1; i < getChildCount(); i++) {
            Row row = (Row) getChildAt(i);
            if (row.on || ((Row) getChildAt(i - 1)).on) continue;
            canvas.drawRect(ui.dp(52), row.getTop(), getWidth() - ui.dp(14), row.getTop() + ui.dp(1), line);
        }
    }

    private final class Row extends LinearLayout {
        private final TextView title, note, detail, second;
        private final Mark mark = new Mark(ui);
        private final ProgressBar ring = ring(ui);
        private Choice choice;
        private boolean on;

        Row() {
            super(ui.ctx);
            setGravity(Gravity.CENTER_VERTICAL);
            setBaselineAligned(false);
            setMinimumHeight(ui.dp(64));
            setPadding(ui.dp(16), ui.dp(10), ui.dp(14), ui.dp(10));
            setFocusable(true);
            setScreenReaderFocusable(true);
            setBackground(surface(false));
            setOnClickListener(v -> { if (!on) choice.pick.run(); });
            FrameLayout place = new FrameLayout(ui.ctx);
            place.addView(mark);
            place.addView(ring);
            LayoutParams round = new LayoutParams(ui.dp(22), ui.dp(22));
            round.setMarginEnd(ui.dp(14));
            addView(place, round);
            title = text(16, Ui.INK, 2);
            title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            note = text(13, Ui.SOFT, 1);
            detail = text(13, Ui.SOFT, 2);
            second = text(13, Ui.SOFT, 1);
            second.setPadding(0, ui.dp(1), 0, 0);
            LinearLayout words = ui.col(), top = new LinearLayout(ui.ctx);
            ui.grow(top, title);
            words.addView(top);
            words.addView(detail);
            words.addView(second);
            // Large type leaves no room for the note next to the title.
            if (ui.largeType()) words.addView(note);
            else {
                note.setPaddingRelative(ui.dp(8), 0, 0, 0);
                top.addView(note);
            }
            ui.grow(this, words);
        }
        private TextView text(int sp, int color, int lines) {
            TextView view = ui.text("", sp, color);
            view.setMaxLines(lines);
            view.setEllipsize(TextUtils.TruncateAt.END);
            return view;
        }

        void bind(Choice next, boolean chosen, boolean saving) {
            choice = next;
            String[] lines = next.detail.split("\n", 2);
            Ui.updateText(title, next.title);
            Ui.updateText(note, next.note);
            note.setTextColor(SAME.equals(next.note) ? Ui.MINT : Ui.SOFT);
            note.setVisibility(next.note.isEmpty() ? GONE : VISIBLE);
            Ui.updateText(detail, lines[0]);
            detail.setMaxLines(lines.length > 1 ? 1 : 2);
            detail.setPadding(0, lines.length > 1 ? ui.dp(2) : 0, 0, 0);
            detail.setVisibility(lines[0].isEmpty() ? GONE : VISIBLE);
            Ui.updateText(second, lines.length > 1 ? lines[1] : "");
            second.setVisibility(lines.length > 1 ? VISIBLE : GONE);
            mark.setVisibility(saving ? INVISIBLE : VISIBLE);
            ring.setVisibility(saving ? VISIBLE : INVISIBLE);
            if (on != chosen) {
                on = chosen;
                setBackground(surface(on));
                mark.set(on, isShown());
            }
            setContentDescription(spoken(next));
            ViewCompat.setStateDescription(this, saving ? "Saving" : on ? "Selected" : "Not selected");
        }
        private String spoken(Choice choice) {
            StringBuilder all = new StringBuilder(choice.title);
            String time = choice.note.replaceFirst("^1 min ", "1 minute ").replace(" min ", " minutes ").replace(" s ", " seconds ");
            for (String part : new String[]{choice.detail.replace("  \u00b7  ", ", ").replace("\n", ", "), time})
                if (!part.isEmpty()) all.append(", ").append(part);
            return all.toString();
        }
        private Drawable surface(boolean chosen) {
            GradientDrawable card = null;
            if (chosen) {
                card = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xff2a433e, 0xff21332f});
                card.setCornerRadius(ui.dp(16));
                card.setStroke(Math.round(ui.dp(3) / 2f), 0xff4d9680);
            }
            return new RippleDrawable(ColorStateList.valueOf(0x2679e2b9), card, ui.shape(Color.WHITE, chosen ? 16 : 0));
        }
        @Override public CharSequence getAccessibilityClassName() { return RadioButton.class.getName(); }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setCheckable(true);
            info.setChecked(on);
        }
    }

    static ProgressBar ring(Ui ui) {
        ProgressBar ring = new ProgressBar(ui.ctx);
        ring.setIndeterminateTintList(ColorStateList.valueOf(Ui.MINT));
        ring.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return ring;
    }

    /** An empty circle, or a mint one with a tick. */
    static final class Mark extends View {
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path tick = new Path();
        private boolean on;

        Mark(Ui ui) {
            super(ui.ctx);
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setStrokeJoin(Paint.Join.ROUND);
            tick.moveTo(6.7f, 11); tick.lineTo(9.9f, 14.2f); tick.lineTo(15.3f, 7.8f);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        void set(boolean next, boolean pop) {
            if (on == next) return;
            on = next;
            invalidate();
            if (!on || !pop || !ValueAnimator.areAnimatorsEnabled()) return;
            setScaleX(.6f);
            setScaleY(.6f);
            animate().scaleX(1).scaleY(1).setDuration(240).setInterpolator(new OvershootInterpolator(2.4f));
        }
        @Override protected void onDraw(Canvas c) {
            c.scale(getWidth() / 22f, getHeight() / 22f);
            pen.setStyle(on ? Paint.Style.FILL : Paint.Style.STROKE);
            pen.setStrokeWidth(1.8f);
            pen.setColor(on ? Ui.MINT : Ui.SOFT);
            c.drawCircle(11, 11, on ? 11 : 10.1f, pen);
            if (!on) return;
            pen.setStyle(Paint.Style.STROKE);
            pen.setStrokeWidth(2);
            pen.setColor(Ui.BG);
            c.drawPath(tick, pen);
        }
    }
}
