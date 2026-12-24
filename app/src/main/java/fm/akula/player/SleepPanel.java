package fm.akula.player;

import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.InsetDrawable;
import android.os.SystemClock;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentDialog;
import androidx.activity.OnBackPressedCallback;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.media3.common.MediaItem;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * The sleep timer in Now Playing. A crescent in the header turns the seek bar into {@link SleepWave}, and the song's name
 * into when the music will stop. They take exactly the same room, so the sheet stays still.
 */
final class SleepPanel implements SleepWave.Keeper {
    private static final long MINUTE = SleepTimer.MINUTE, END = SleepTimer.END;
    private final SleepTimer timer = SleepTimer.LIVE;
    private final Ui ui;
    private final Function<MediaItem, String> title;
    private final AccessibilityManager reader;
    private final TextView heading, minutes, count, detail;
    private final Moon moon;
    final ImageButton crescent;
    private final List<View> playing = new ArrayList<>(), setting = new ArrayList<>();  // What each of the two modes shows.
    private final Paint night = new Paint();
    private final OnBackPressedCallback back = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() { open(false); }
    };
    private final Runnable leave;
    private ImageView cover;
    private View credits;
    private SleepWave wave;
    private ValueAnimator motion;
    private boolean open, touched;  // touched means that a finger has chosen a time since it opened.
    private float shown;
    private long picked;  // When a time was last chosen here, or 0.
    private String state = "Off";

    SleepPanel(Ui ui, ComponentDialog dialog, TextView heading, Function<MediaItem, String> title) {
        this.ui = ui;
        this.heading = heading;
        this.title = title;
        reader = ui.ctx.getSystemService(AccessibilityManager.class);
        dialog.getOnBackPressedDispatcher().addCallback(back);
        leave = () -> { if (!reader.isTouchExplorationEnabled()) open(false); };
        moon = new Moon(ui.dp(20), Ui.MINT);
        crescent = ui.icon(Glyph.Mark.MORE, "Sleep timer", 20, Ui.SOFT, Color.TRANSPARENT, () -> open(true));
        crescent.setImageDrawable(moon);
        ViewCompat.setAccessibilityDelegate(crescent, new AccessibilityDelegateCompat() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setStateDescription(timer.on() ? "On, " + spell(timer.minutes()) + " left" : "Off");
            }
        });
        minutes = ui.text("", 13, Ui.MINT);
        minutes.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        minutes.setFontFeatureSettings("tnum");
        minutes.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        minutes.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        minutes.setOnClickListener(v -> crescent.performClick());
        minutes.setFocusable(false);  // The crescent is enough for a keyboard.
        count = ui.text("", ui.shortLandscape() ? 22 : 27, Ui.INK);
        count.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        ui.singleLine(count);
        detail = ui.text("", 17, Ui.MINT);
        detail.setEllipsize(TextUtils.TruncateAt.END);
    }

    static String brief(int minutes) {
        int h = minutes / 60, m = minutes % 60;
        return h == 0 ? m + " min" : m == 0 ? h + " h" : h + " h " + m + " min";
    }
    static String spell(int minutes) {
        int h = minutes / 60, m = minutes % 60;
        String hours = h + (h == 1 ? " hour" : " hours"), rest = m + (m == 1 ? " minute" : " minutes");
        return h == 0 ? rest : m == 0 ? hours : hours + " " + rest;
    }

    /** The header's icons, starting with the crescent. While a time is being set, Done takes their place. */
    View icons(View... others) {
        LinearLayout icons = ui.row(), end = ui.row();
        icons.addView(minutes, 0, ui.dp(48));
        icons.addView(crescent, ui.dp(48), ui.dp(48));
        for (View other : others) icons.addView(other, ui.dp(48), ui.dp(48));
        Button done = ui.pill("Done", false, () -> open(false));
        done.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        done.setBackground(new InsetDrawable(ui.press(Ui.PANEL, 14), 0, ui.dp(6), 0, ui.dp(6)));
        ui.pad(done, 16, 0);
        end.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        end.addView(done);
        return over(icons, end);
    }
    /** Keeps room in the header for the longest time that fits, so nothing there moves when the minutes come, change or go. */
    void room(int free) {
        float words = Math.max(heading.getPaint().measureText("NOW PLAYING"), heading.getPaint().measureText("SLEEP TIMER"));
        int beside = ui.dp(11);  // From the edge of the crescent's button to 3dp before the crescent.
        int width = Math.min((int) Math.ceil(minutes.getPaint().measureText("1 h 59 min")),
                free - (int) Math.ceil(words) - 3 * ui.dp(48) - ui.dp(8) + beside);
        LinearLayout.LayoutParams size = (LinearLayout.LayoutParams) minutes.getLayoutParams();
        size.width = Math.max(0, width);
        size.setMarginEnd(width > 0 ? -beside : 0);
    }
    /** Shows what the timer will do in place of the song's name. */
    View words(View credits) {
        this.credits = credits;
        LinearLayout words = ui.col();
        words.setGravity(Gravity.BOTTOM);
        words.setScreenReaderFocusable(true);
        words.setAccessibilityPaneTitle("Sleep timer");
        words.addView(count);
        words.addView(detail);
        // With large type the second line needs to wrap, which a short song name alone wouldn't leave room for.
        if (ui.largeType()) credits.setMinimumHeight(tall(count) + tall(detail) + detail.getLineHeight());
        credits.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            if (open && b - t != oldB - oldT) v.post(this::describe);
        });
        return over(credits, words);
    }
    /** Turns {@code bar}, the seek bar with its times, into the wave. {@code side} is its space beside the content. */
    View wave(View bar, TextView time, int side) {
        wave = new SleepWave(ui, time, side, this);
        return over(bar, wave);
    }
    /** Turns to moonlight while a time is being set. */
    void cover(ImageView view) { cover = view; }

    /** Lays {@code top} over {@code base} at exactly its size, so switching between them can't move anything else. */
    private FrameLayout over(View base, View top) {
        FrameLayout box = new FrameLayout(ui.ctx) {
            @Override protected void onMeasure(int width, int height) {
                measureChildWithMargins(base, width, 0, height, 0);
                int w = base.getMeasuredWidth(), h = base.getMeasuredHeight();
                top.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
                setMeasuredDimension(w, h);
            }
        };
        box.setClipChildren(false);
        box.addView(base);
        box.addView(top);
        top.setVisibility(View.INVISIBLE);
        playing.add(base);
        setting.add(top);
        return box;
    }

    private void open(boolean set) {
        if (open == set) return;
        open = set;
        touched = false;
        picked = 0;
        back.setEnabled(set);
        wave.removeCallbacks(leave);
        heading.setMinimumHeight(heading.getHeight());
        heading.setText(set ? "SLEEP TIMER" : "NOW PLAYING");
        refresh();
        if (motion != null) motion.cancel();
        show(shown);
        View next = set ? wave : crescent;
        next.requestFocus();
        // On a small screen with large type the sheet scrolls, and the wave could be below its edge.
        if (set) wave.requestRectangleOnScreen(new Rect(0, 0, wave.getWidth(), wave.getHeight()));
        if (!ValueAnimator.areAnimatorsEnabled()) { show(set ? 1 : 0); return; }
        motion = ValueAnimator.ofFloat(shown, set ? 1 : 0);
        motion.setDuration(set ? 420 : 280);
        motion.setInterpolator(null);
        motion.addUpdateListener(a -> show((float) a.getAnimatedValue()));
        motion.start();
    }
    /**
     * {@code part} goes from 0 in Now Playing to 1 while setting. What's leaving is gone before the rest arrives. The
     * wave and Done stay on top until the end, so a second tap can't reach the seek bar or the down arrow under them.
     */
    private void show(float part) {
        shown = part;
        for (View view : playing) fade(view, 1 - 3 * part, !open || part < 1 / 3f);
        for (View view : setting) fade(view, view == wave ? 4 * part : 3 * part - 1, open || part > 0);
        wave.grow(part);
        if (part == 0) { cover.setLayerType(View.LAYER_TYPE_NONE, null); return; }
        night.setColorFilter(new ColorMatrixColorFilter(new float[]{
                1 - .60f * part, 0, 0, 0, 3 * part,
                0, 1 - .50f * part, 0, 0, 6 * part,
                0, 0, 1 - .34f * part, 0, 9 * part,
                0, 0, 0, 1, 0}));
        cover.setLayerType(View.LAYER_TYPE_HARDWARE, night);
    }
    private static void fade(View view, float alpha, boolean visible) {
        view.setAlpha(Math.max(0, Math.min(1, alpha)));
        view.setVisibility(visible ? View.VISIBLE : View.INVISIBLE);
    }
    void close() {
        back.remove();
        wave.removeCallbacks(leave);
        if (motion != null) motion.cancel();
    }

    /** Shows what the timer is doing now. Runs after every player event and once a minute. */
    void refresh() {
        boolean on = timer.on();
        String left = on ? brief(timer.minutes()) : "";
        moon.set(on, timer.spent());
        Ui.updateText(minutes, left);
        boolean fits = minutes.getPaint().measureText(left) <= minutes.getLayoutParams().width;
        minutes.setVisibility(on && fits ? View.VISIBLE : View.INVISIBLE);
        if (!open) return;
        if (!wave.held()) {
            long[] times = timer.times();
            wave.scale(times, timer.plan(END).left());
            // The chosen time stays under the moon for a minute, unless something else changed it. Then the minutes really left do.
            if (!on || SystemClock.elapsedRealtime() - picked > MINUTE || Arrays.binarySearch(times, wave.time()) < 0) picked = 0;
            if (picked == 0) wave.show(on ? timer.plan().left() : 0, on ? left : "Off");
        }
        describe();
    }
    private void describe() {
        boolean held = wave.held();
        long time = wave.time();
        if (held ? time == 0 : !timer.on()) {
            say("Off", "", "Tap a time or slide the moon");
            state = "Off";
            return;
        }
        SleepTimer.Plan plan = held ? timer.plan(time) : timer.plan();
        long end = held ? timer.clock() + plan.left() : timer.ends();
        int left = timer.minutes(end), songs = plan.songs();
        String chosen = !held && picked == 0 ? spell(left) : time == END ? "End" : spell((int) (time / MINUTE));
        String big = songs == 0 ? chosen : songs + (timer.looping() ? " play" : " song") + (songs == 1 ? "" : "s");
        String clock = DateFormat.getTimeFormat(ui.ctx).format(end);
        String song = plan.last() == null ? "" : (plan.cut() ? "during " : "after ") + title.apply(plan.last());
        say(big, timer.waiting() ? brief(left) + " of music" : "Ends at " + clock, song.isEmpty() ? "" : "  \u00b7  " + song);
        state = chosen + ". " + (songs == 0 ? "" : big + ", ")
                + (timer.waiting() ? spell(left) + " of music" : (songs == 0 ? "Ends at " : "ends at ") + clock)
                + (song.isEmpty() ? "" : ", " + song);
    }
    private void say(String big, String main, String soft) {
        Ui.updateText(count, big);
        SpannableStringBuilder line = new SpannableStringBuilder(main).append(soft);
        if (!soft.isEmpty())
            line.setSpan(new ForegroundColorSpan(Ui.SOFT), main.length(), line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        Ui.updateText(detail, line);
        // As many lines as the song's name left room for.
        int lines = 1 + Math.max(0, credits.getHeight() - tall(count) - tall(detail)) / detail.getLineHeight();
        if (detail.getMaxLines() != lines) detail.setMaxLines(lines);
    }
    /** The height of one line with the space Android leaves around it. */
    private static int tall(TextView view) {
        Paint.FontMetricsInt line = view.getPaint().getFontMetricsInt();
        return line.bottom - line.top;
    }

    @Override public void held(long time) {
        wave.removeCallbacks(leave);
        describe();
    }
    @Override public void chosen(long time, boolean finger) {
        picked = SystemClock.elapsedRealtime();
        touched |= finger;
        timer.start(time);
        refresh();
        if (finger) leaveSoon();
    }
    @Override public void cancelled() {
        refresh();
        if (touched) leaveSoon();
    }
    private void leaveSoon() {
        wave.postDelayed(leave, reader.getRecommendedTimeoutMillis(3000,
                AccessibilityManager.FLAG_CONTENT_TEXT | AccessibilityManager.FLAG_CONTENT_CONTROLS));
    }
    @Override public CharSequence state() { return state; }
}
