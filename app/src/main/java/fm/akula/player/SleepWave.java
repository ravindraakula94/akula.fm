package fm.akula.player;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.InsetDrawable;
import android.os.Bundle;
import android.text.TextPaint;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.RangeInfoCompat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The sleep timer's slider. The wave in the app's logo repeats, a little lower each time, until it lies flat at the moon,
 * where the music stops. The times are underneath, and a tap picks the nearest one.
 */
final class SleepWave extends View {
    interface Keeper {
        /** A finger holds the moon at {@code time}. Nothing is set yet. */
        void held(long time);
        void chosen(long time, boolean finger);
        void cancelled();
        /** The time under the moon and what it means, for a screen reader. */
        CharSequence state();
    }
    private record Label(String text, float x, float half, boolean chosen) {}

    private static final long MINUTE = SleepTimer.MINUTE, END = SleepTimer.END;
    private static final int[] MARKS = {0, 5, 15, 30, 45, 60, 90, 120};
    private static final float[] LOGO = {.34f, .72f, 1, .56f, .3f};
    private static final int DUSK = 0xff42846f, DOT = 0xff485c57, MOONLIGHT = 0xffe2fdf2;

    private final Keeper keeper;
    private final TextView under;
    private final float dp, side;
    private final int slop;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG), glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint plain, strong;
    private final Moon moon;
    private final List<Label> labels = new ArrayList<>();
    private long[] times = {0, END}, marks = times;
    private long length = MINUTE, time;     // How long the music lasts, which is where End is, and the time under the moon.
    private String name = "Off";
    private float from, to, place, target;  // Where the first and last marks are, and where the moon is and is going, from 0 to 1.
    private float grown = 1, down;
    private boolean held, sliding;
    private ValueAnimator motion;

    /** The labels share the size and baseline of {@code under}, the elapsed time. {@code side} is the space beside the content. */
    SleepWave(Ui ui, TextView under, int side, Keeper keeper) {
        super(ui.ctx);
        this.keeper = keeper;
        this.under = under;
        this.side = side;
        dp = ui.ctx.getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(ui.ctx).getScaledTouchSlop();
        plain = new TextPaint(under.getPaint());
        plain.setColor(Ui.SOFT);
        strong = new TextPaint(plain);
        strong.setColor(Ui.INK);
        strong.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        moon = new Moon(ui.dp(33), MOONLIGHT);
        moon.setBounds(-moon.getIntrinsicWidth() / 2, -moon.getIntrinsicHeight() / 2,
                moon.getIntrinsicWidth() / 2, moon.getIntrinsicHeight() / 2);
        // One colour for every 5dp. The light is gone before the last one, because some GPUs leave specks where a gradient ends.
        int[] light = new int[9];
        for (int i = 0; i < light.length - 2; i++)
            light[i] = ColorUtils.setAlphaComponent(Ui.MINT, (int) Math.round(87 * Math.exp(-Math.pow(i / 3.05, 2))));
        glow.setShader(new RadialGradient(0, 0, 40 * dp, light, null, Shader.TileMode.CLAMP));
        setFocusable(true);
        setBackground(new InsetDrawable(ui.press(Color.TRANSPARENT, 14), side - ui.dp(8), 0, side - ui.dp(8), ui.dp(2)));
        setContentDescription("Stop the music after");
        ViewCompat.setAccessibilityDelegate(this, new AccessibilityDelegateCompat() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(SeekBar.class.getName());
                info.setRequestInitialAccessibilityFocus(true);
                // Read out when asked for, and not each time a minute passes.
                info.setStateDescription(keeper.state());
                info.setRangeInfo(new RangeInfoCompat(RangeInfoCompat.RANGE_TYPE_INT, 0, times.length - 1,
                        Arrays.binarySearch(times, nearest(target, times))));
                if (next(true) >= 0) info.addAction(AccessibilityActionCompat.ACTION_SCROLL_FORWARD);
                if (next(false) >= 0) info.addAction(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD);
                info.addAction(AccessibilityActionCompat.ACTION_SET_PROGRESS);
            }
            @Override public boolean performAccessibilityAction(View host, int action, Bundle args) {
                if (action == AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD) return step(next(true));
                if (action == AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD) return step(next(false));
                if (action == AccessibilityActionCompat.ACTION_SET_PROGRESS.getId() && args != null)
                    return step(Math.round(args.getFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE)));
                return super.performAccessibilityAction(host, action, args);
            }
        });
    }

    boolean held() { return held; }
    long time() { return time; }

    /** Every time that can be picked, and how long the music lasts if the last one is the end. */
    void scale(long[] next, long music) {
        length = music;
        if (Arrays.equals(times, next)) return;
        times = next;
        marks = Arrays.stream(times).filter(t -> t == END || Arrays.binarySearch(MARKS, (int) (t / MINUTE)) >= 0).toArray();
        move(time, name, 0);
    }
    /** Shows a time without choosing it. */
    void show(long next, String label) {
        if (!label.equals(name) || Math.abs(spot(next) - target) > .01f) move(next, label, 280);
        else time = next;
    }
    /** Lets the wave rise out of a line of dots, first on the left, as {@code part} goes from 0 to 1. */
    void grow(float part) {
        grown = part;
        invalidate();
    }

    /** A time with its unit, as it's written under the moon. */
    static String name(long time) {
        return time == 0 ? "Off" : time == END ? "End" : time == 90 * MINUTE ? "1\u00bd h" : SleepPanel.brief((int) (time / MINUTE));
    }
    /** After the first one, marks under an hour leave out their unit. */
    private static String mark(long time) {
        return time > 5 * MINUTE && time < 60 * MINUTE ? name(time).replace(" min", "") : name(time);
    }
    /** How far along a time is, from 0 at Off to 1 at the last mark. The marks are evenly spaced. */
    private float spot(long time) {
        int i = 1;
        while (i < marks.length - 1 && time > marks[i]) i++;
        long start = marks[i - 1], stop = marks[i] == END ? Math.max(start + 1, length) : marks[i];
        return (i - 1 + Math.max(0, Math.min(1, (time - start) / (float) (stop - start)))) / (marks.length - 1);
    }
    private float x(float spot) { return from + spot * (to - from); }
    private long nearest(float spot, long[] among) {
        long found = 0;
        float least = Float.MAX_VALUE;
        for (long t : among) {
            float away = Math.abs(spot(t) - spot);
            if (away < least) { least = away; found = t; }
        }
        return found;
    }

    private void move(long next, String label, int millis) {
        time = next;
        name = label;
        target = spot(next);
        arrange();
        if (motion != null) motion.cancel();
        if (millis == 0 || !isShown() || !ValueAnimator.areAnimatorsEnabled()) place = target;
        else {
            motion = ValueAnimator.ofFloat(place, target);
            motion.setDuration(millis);
            motion.setInterpolator(new DecelerateInterpolator(1.5f));
            motion.addUpdateListener(a -> { place = (float) a.getAnimatedValue(); invalidate(); });
            motion.start();
        }
        invalidate();
    }
    /** Places the chosen time first, then both ends, then the rest. A label that would touch another one is left out. */
    private void arrange() {
        labels.clear();
        if (getWidth() == 0) return;
        int last = marks.length - 1;
        from = side + plain.measureText("Off") / 2;
        to = getWidth() - side - plain.measureText(mark(marks[last])) / 2;
        place(name, target, true);
        place(mark(0), 0, false);
        place(mark(marks[last]), 1, false);
        for (int i = 1; i < last; i++) place(mark(marks[i]), i / (float) last, false);
    }
    private void place(String text, float spot, boolean chosen) {
        float half = (chosen ? strong : plain).measureText(text) / 2;
        float x = Math.max(side + half, Math.min(getWidth() - side - half, x(spot)));
        for (Label other : labels) if (Math.abs(other.x - x) < other.half + half + 4 * dp) return;
        labels.add(new Label(text, x, half, chosen));
    }
    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) { arrange(); }

    private static float ease(float t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }
    @Override protected void onDraw(Canvas c) {
        float half = 1.78f * dp, axis = 24 * dp, moonX = x(place), width = getWidth() - 2 * side - 2 * half;
        int gaps = Math.max(1, Math.round(width / (8.13f * dp)));
        for (int i = 0; i <= gaps; i++) {
            float along = i / (float) gaps, x = side + half + along * width, away = x - moonX;
            // The crescent opens to the right, so it needs less room there.
            if (away > -18.9f * dp && away < 15.3f * dp) continue;
            float wide = half, tall = half;
            if (away > 0) {
                wide = tall = .82f * half;
                pen.setColor(DOT);
            } else {
                float tired = (x - side) / (moonX - side);
                double swell = LOGO[i % LOGO.length] * Math.pow(1 - Math.pow(tired, 1.7), 1.05) * ease(1.6f * grown - .6f * along);
                tall = Math.max(half, (float) (22.2 * dp * swell));
                pen.setColor(ColorUtils.blendARGB(Ui.MINT, DUSK, ease((tired - .2f) / .8f)));
            }
            c.drawRoundRect(x - wide, axis - tall, x + wide, axis + tall, wide, wide, pen);
        }
        int save = c.save();
        c.translate(moonX, axis);
        // It lights up on its way from Off to the first mark.
        glow.setAlpha(Math.round(255 * ease(place * (marks.length - 1))));
        c.drawCircle(0, 0, 40 * dp, glow);
        moon.set(target > 0, 0);
        moon.draw(c);
        c.restoreToCount(save);
        float baseline = ((View) under.getParent()).getTop() + under.getTop() + under.getBaseline();
        for (Label label : labels) c.drawText(label.text, label.x - label.half, baseline, label.chosen ? strong : plain);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                down = x;
                held = true;
                sliding = false;
                // Where the sheet scrolls, this could still turn out to be a scroll.
                if (scrolls()) keeper.held(time); else pick(x);
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!sliding && Math.abs(x - down) > slop) {
                    sliding = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if (sliding) pick(x);
            }
            case MotionEvent.ACTION_UP -> {
                pick(x);
                held = false;
                choose(true);
                performClick();
            }
            case MotionEvent.ACTION_CANCEL -> {
                held = false;
                keeper.cancelled();
            }
        }
        return true;
    }
    @Override public boolean performClick() { return super.performClick(); }
    /** A tap picks from the marks, so they're large targets. Sliding also stops in between. */
    private void pick(float x) {
        long next = nearest((x - from) / (to - from), sliding ? times : marks);
        if (next != time) {
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            move(next, name(next), sliding ? 90 : 280);
        }
        keeper.held(next);
    }
    private void choose(boolean finger) {
        keeper.chosen(time, finger);
        // A screen reader reads this out when it changes.
        ViewCompat.setStateDescription(this, keeper.state());
    }
    private boolean scrolls() {
        for (ViewParent p = getParent(); p instanceof View v; p = v.getParent())
            if (v.canScrollVertically(1) || v.canScrollVertically(-1)) return true;
        return false;
    }

    /** The stop on either side of the moon, which can be between two, or -1. */
    private int next(boolean later) {
        int i = Arrays.binarySearch(times, time == END ? END : Math.round(time / (double) MINUTE) * MINUTE);
        int next = later ? (i < 0 ? -i - 1 : i + 1) : (i < 0 ? -i - 2 : i - 1);
        return next < times.length ? next : -1;
    }
    /** One step from a keyboard or a screen reader, which sets the timer at once. */
    private boolean step(int i) {
        if (i < 0 || i >= times.length || times[i] == time) return false;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        move(times[i], name(times[i]), 280);
        choose(false);
        return true;
    }
    @Override public boolean onKeyDown(int key, KeyEvent e) {
        boolean later = key == KeyEvent.KEYCODE_DPAD_RIGHT;
        return (later || key == KeyEvent.KEYCODE_DPAD_LEFT) && step(next(later)) || super.onKeyDown(key, e);
    }
}
