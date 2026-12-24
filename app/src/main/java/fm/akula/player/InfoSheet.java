package fm.akula.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import java.util.function.IntConsumer;

/**
 * The surface of the Info sheet. To read, the cover fills the top and the song's words follow. To edit, the same cover
 * shrinks to a thumbnail beside the song's name, with tabs and their choices below. The sheet keeps its place and size.
 */
final class InfoSheet extends FrameLayout {
    /** Between artist, album and length. Where the line wraps, the dot stays at its end. */
    private static final String DOT = "\u00a0\u00a0\u00b7\u00a0 ";
    private static final Interpolator EASE = new PathInterpolator(.3f, .75f, .2f, 1);
    private static final int CLEAR = Ui.BG & 0xffffff, LENGTH = 430;
    private static final String[] TABS = {"Song", "Lyrics", "Cover"};
    final InfoCover cover;
    private final Ui ui;
    private final boolean beside;
    private final int side;
    private final GradientDrawable glow, circle, fill;
    private final LayerDrawable back;
    private final ScrollView read, pane;
    private final FrameLayout edit, base;
    private final LinearLayout page, who, tabs;
    private final View veil;
    private final TextView label, name, title, by, words, source, whoTitle, whoBy;
    private final ImageButton close;
    private final Button button;
    private ValueAnimator motion, paint;
    private boolean editing, solid, folded, strong;
    private int full, turn;

    InfoSheet(Ui ui, int width, Runnable onClose, Runnable onPress, IntConsumer onTab) {
        super(ui.ctx);
        this.ui = ui;
        beside = ui.shortLandscape() && width >= ui.dp(440);
        side = ui.dp(width < ui.dp(320) ? 12 : 20);
        glow = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xff253c38, Ui.BG});
        glow.setAlpha(0);
        back = new LayerDrawable(new Drawable[]{ui.shape(Ui.BG, 24), glow});
        setBackground(back);
        setClipToOutline(true);
        GradientDrawable edge = ui.shape(Color.TRANSPARENT, 24);
        edge.setStroke(ui.dp(1), 0xff293735);
        setForeground(edge);
        cover = new InfoCover(ui, beside);
        addView(cover, Ui.MATCH, Ui.MATCH);

        page = ui.col();
        title = ui.text("", 29, Ui.INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setLetterSpacing(-.02f);
        title.setAccessibilityHeading(true);
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        if (beside) first.setMarginEnd(ui.dp(40));
        page.addView(title, first);
        by = ui.text("", 16, Ui.SOFT);
        by.setPadding(0, ui.dp(4), 0, 0);
        page.addView(by);
        words = ui.text("", 17, Ui.INK);
        page.addView(words);
        source = ui.text("", 13, Ui.SOFT);
        source.setPadding(0, ui.dp(20), 0, 0);
        page.addView(source);
        read = new ScrollView(ui.ctx);
        read.setVerticalScrollBarEnabled(false);
        read.setDefaultFocusHighlightEnabled(false);
        read.addView(page, Ui.MATCH, Ui.WRAP);
        read.setOnScrollChangeListener((v, x, y, oldX, oldY) -> scrolled());
        addView(read);

        edit = new FrameLayout(ui.ctx);
        who = ui.col();
        who.setGravity(beside ? Gravity.TOP : Gravity.CENTER_VERTICAL);
        whoTitle = ui.text("", 19, Ui.INK);
        whoTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        whoTitle.setEllipsize(TextUtils.TruncateAt.END);
        whoTitle.setMaxLines(2);
        whoTitle.setAccessibilityHeading(true);
        who.addView(whoTitle);
        whoBy = ui.text("", 14, Ui.SOFT);
        whoBy.setMaxLines(ui.largeType() ? 2 : 1);
        whoBy.setEllipsize(TextUtils.TruncateAt.END);
        who.addView(whoBy);
        edit.addView(who);
        tabs = ui.row();
        tabs.setBackground(ui.shape(Ui.PANEL, 14));
        ui.pad(tabs, 3, 3);
        for (int i = 0; i < TABS.length; i++) {
            int n = i;
            Button tab = ui.segment(TABS[i], () -> onTab.accept(n));
            tab.setContentDescription(TABS[i] + ", tab " + (i + 1) + " of " + TABS.length);
            tab.setMaxLines(1);
            tab.setAutoSizeTextTypeUniformWithConfiguration(9, 14, 1, TypedValue.COMPLEX_UNIT_SP);
            StateListDrawable look = (StateListDrawable) tab.getBackground();
            look.setEnterFadeDuration(160);
            look.setExitFadeDuration(160);
            tabs.addView(tab, new LinearLayout.LayoutParams(0, Ui.MATCH, 1));
        }
        edit.addView(tabs);
        pane = new ScrollView(ui.ctx) {
            // The mask is 26dp at the bottom and 10dp under the tabs.
            @Override protected float getTopFadingEdgeStrength() { return Math.min(.4f, super.getTopFadingEdgeStrength()); }
        };
        pane.setVerticalScrollBarEnabled(false);
        pane.setDefaultFocusHighlightEnabled(false);
        pane.setVerticalFadingEdgeEnabled(true);
        pane.setFadingEdgeLength(ui.dp(26));
        edit.addView(pane);
        edit.setVisibility(INVISIBLE);
        addView(edit, Ui.MATCH, Ui.MATCH);

        base = new FrameLayout(ui.ctx);
        base.setBackground(strip(false, ui.dp(31)));
        base.setPadding(side, ui.dp(26), side, ui.dp(16));
        button = ui.pill("Edit", false, onPress);
        button.setTextSize(15);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        fill = (GradientDrawable) ((RippleDrawable) button.getBackground()).getDrawable(0);
        base.addView(button, Ui.MATCH, Ui.WRAP);
        addView(base);

        veil = new View(ui.ctx);
        veil.setBackground(strip(true, ui.dp(8)));
        veil.forceHasOverlappingRendering(false);
        veil.setAlpha(0);
        addView(veil);
        label = ui.eyebrow("INFO");
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setAccessibilityHeading(true);
        ui.singleLine(label);
        addView(label);
        name = ui.text("", 17, Ui.INK);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        name.setAlpha(0);
        ui.singleLine(name);
        addView(name);
        circle = ui.shape(0x80101718, 19);
        close = ui.icon(Glyph.Mark.DOWN, "Close info", 22, Ui.INK, Color.TRANSPARENT, onClose);
        close.setBackground(new RippleDrawable(ColorStateList.valueOf(0x4079e2b9), new InsetDrawable(circle, ui.dp(5)),
                new InsetDrawable(ui.shape(Color.WHITE, 19), ui.dp(5))));
        addView(close);
        // The bar is drawn over the rest, but it's read first and the button last.
        for (View part : new View[]{read, edit, base}) part.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        Ui.readAfter(close, label);
        Ui.readAfter(read, close);
        Ui.readAfter(edit, close);
        Ui.readAfter(base, read);
        ViewCompat.setAccessibilityPaneTitle(this, "Info");
    }
    /** A solid strip whose lower or upper end fades out. In two parts, because the emulator's graphics crash on a gradient with more stops. */
    private static Drawable strip(boolean down, int fade) {
        LayerDrawable strip = new LayerDrawable(new Drawable[]{new ColorDrawable(Ui.BG), new GradientDrawable(
                down ? GradientDrawable.Orientation.TOP_BOTTOM : GradientDrawable.Orientation.BOTTOM_TOP, new int[]{Ui.BG, CLEAR})});
        strip.setLayerInset(0, 0, down ? 0 : fade, 0, down ? fade : 0);
        strip.setLayerHeight(1, fade);
        strip.setLayerGravity(1, down ? Gravity.BOTTOM : Gravity.TOP);
        return strip;
    }
    /** The light of the editing view ends halfway down. */
    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        back.setLayerInset(1, 0, 0, 0, h / 2);
    }

    void song(String song, String artist, String album, String length) {
        Ui.updateText(title, song);
        Ui.updateText(name, song);
        Ui.updateText(whoTitle, song);
        credit(by, artist, album, length);
        credit(whoBy, artist, album, "");
    }
    private static void credit(TextView view, String artist, String album, String length) {
        SpannableStringBuilder line = new SpannableStringBuilder(artist.isEmpty() ? "Artist not known" : artist);
        if (!artist.isEmpty()) line.setSpan(new ForegroundColorSpan(Ui.MINT), 0, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        for (String part : new String[]{album, length}) if (!part.isEmpty()) line.append(DOT).append(part);
        view.setText(line);
        view.setContentDescription(line.toString().replace(DOT, ", "));
    }
    void lyrics(String text, String from) {
        words.setTextSize(17);
        words.setTextColor(Ui.INK);
        words.setPadding(0, ui.dp(25), 0, 0);
        words.setLineSpacing(0, 1.345f);
        Ui.updateText(words, text);
        Ui.updateText(source, from);
        source.setVisibility(from.isEmpty() ? GONE : VISIBLE);
    }
    /** One soft line where the lyrics would be. */
    void noLyrics(String why) {
        words.setTextSize(15);
        words.setTextColor(Ui.SOFT);
        words.setPadding(0, ui.dp(23), 0, 0);
        words.setLineSpacing(0, 1.15f);
        Ui.updateText(words, why);
        source.setVisibility(GONE);
    }
    /** {@code main} makes the button mint. */
    void button(String text, boolean main) {
        Ui.updateText(button, text);
        if (strong == main) return;
        strong = main;
        button.setTextColor(main ? Ui.BG : Ui.MINT);
        if (paint != null) paint.cancel();
        int from = main ? Ui.PANEL : Ui.MINT, to = main ? Ui.MINT : Ui.PANEL;
        if (!isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) { fill.setColor(to); return; }
        paint = ValueAnimator.ofArgb(from, to).setDuration(250);
        paint.addUpdateListener(a -> fill.setColor((int) a.getAnimatedValue()));
        paint.start();
    }
    void tab(int chosen) {
        for (int i = 0; i < tabs.getChildCount(); i++) tabs.getChildAt(i).setSelected(i == chosen);
    }
    /** Fills the space under the tabs, scrolled to {@code y}. */
    void content(View view, int y) {
        ViewGroup.LayoutParams size = new ViewGroup.LayoutParams(Ui.MATCH, Ui.WRAP);
        view.setPadding(beside ? ui.dp(8) : side, ui.dp(6), side, ui.dp(22));
        if (view instanceof ViewGroup group) group.setClipToPadding(false);
        pane.removeAllViews();
        pane.addView(view, size);
        pane.scrollTo(0, 0);
        if (y > 0) OneShotPreDrawListener.add(pane, () -> pane.scrollTo(0, y));
    }
    int offset() { return pane.getScrollY(); }
    /** Scrolls just far enough to show the rows from {@code first} to {@code last}, or as many as fit. */
    void reveal(View first, View last) {
        OneShotPreDrawListener.add(pane, () -> {
            if (!first.isShown() || !last.isShown()) return;
            Rect rows = new Rect(0, 0, 1, 0), end = new Rect(0, 0, 1, last.getHeight());
            pane.offsetDescendantRectToMyCoords(first, rows);
            pane.offsetDescendantRectToMyCoords(last, end);
            rows.bottom = end.bottom + ui.dp(26);
            ThumbnailPicker.scrollToReveal(pane, rows);
        });
    }
    /** Moves a screen reader to {@code view} once it's on screen. */
    void focus(View view) {
        post(() -> view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null));
    }

    void edit(boolean on, boolean animate) {
        if (motion != null) motion.end();
        if (editing == on) return;
        editing = on;
        label.setText(on ? "EDIT INFO" : "INFO");
        ViewCompat.setAccessibilityPaneTitle(this, on ? "Edit info" : "Info");
        Ui.readAfter(base, on ? edit : read);
        read.setVisibility(VISIBLE);
        edit.setVisibility(VISIBLE);
        if (!on) read.scrollTo(0, 0);
        scrolled();
        if (!animate || !ValueAnimator.areAnimatorsEnabled()) { move(LENGTH); return; }
        motion = ValueAnimator.ofFloat(0, LENGTH).setDuration(LENGTH);
        motion.setInterpolator(null);
        motion.addUpdateListener(a -> move((float) a.getAnimatedValue()));
        motion.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) { motion = null; }
        });
        motion.start();
    }
    /** What leaves is gone before the rest has arrived. {@code ms} runs from 0 to {@link #LENGTH}. */
    private void move(float ms) {
        float size = EASE.getInterpolation(part(ms, 0, 400)), fade = part(ms, 0, 300), light = part(ms, 0, 350);
        cover.shrink(editing ? size : 1 - size, editing ? 1 - fade : fade);
        glow.setAlpha(Math.round(255 * (editing ? light : 1 - light)));
        read.setAlpha(editing ? 1 - part(ms, 0, 200) : part(ms, 60, 200));
        edit.setAlpha(editing ? part(ms, 80, 220) : 1 - part(ms, 0, 200));
        float rise = EASE.getInterpolation(editing ? part(ms, 80, 350) : part(ms, 0, 350));
        edit.setTranslationY(ui.dp(16) * (editing ? 1 - rise : rise));
        if (ms == LENGTH) (editing ? read : edit).setVisibility(INVISIBLE);
    }
    private static float part(float ms, float from, float length) { return Math.max(0, Math.min(1, (ms - from) / length)); }

    /** The cover scrolls away with the words. Once the title has gone under the top bar, the bar names the song. */
    private void scrolled() {
        int y = read.getScrollY();
        cover.scroll(beside ? 0 : y);
        boolean over = !editing && y > turn;
        circle.setAlpha(editing || over ? 0 : 255);
        if (solid == over) return;
        solid = over;
        for (View view : new View[]{veil, name}) view.animate().alpha(over ? 1 : 0).setDuration(editing ? 0 : 180);
        if (!beside) label.animate().alpha(over ? 0 : 1).setDuration(editing ? 0 : 180);
    }

    // A tap that lands while the two views change places could hit either.
    @Override public boolean onInterceptTouchEvent(MotionEvent event) { return motion != null || super.onInterceptTouchEvent(event); }
    @Override public boolean onTouchEvent(MotionEvent event) { return motion != null || super.onTouchEvent(event); }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec), h = MeasureSpec.getSize(heightSpec);
        full = Math.max(full, h);
        boolean typing = h < full * 4 / 5; // The keyboard has the rest.
        int bar = ui.dp(beside ? 62 : 56), thumb = ui.dp(70), top = ui.dp(60), tab = ui.dp(54);
        int left = beside ? w * 42 / 100 : 0, column = w - left, foot = tall(base, beside ? left : w);
        int hero = beside ? full : Math.min(w * 352 / 376, full * 352 / 746), start = beside ? ui.dp(10) : hero - ui.dp(75);
        turn = beside ? start : start - ui.dp(48);
        page.setPadding(beside ? ui.dp(8) : side, start, side, beside ? ui.dp(24) : foot + ui.dp(14));

        int nameLeft = beside ? side : side + thumb + ui.dp(16), nameTop = beside ? top + thumb + ui.dp(12) : top;
        int nameWidth = (beside ? left : w) - nameLeft - side, credit = tall(whoBy, nameWidth) + ui.dp(6);
        // Two lines of choices matter more than a long title.
        int spare = h - foot - nameTop - credit - (beside ? 0 : ui.dp(10 + 170) + tab);
        int lines = Math.max(1, Math.min(beside ? 3 : 2, spare / whoTitle.getLineHeight()));
        if (whoTitle.getMaxLines() != lines) whoTitle.setMaxLines(lines);
        int names = Math.max(beside ? 0 : thumb, tall(who, nameWidth));
        int paneTop = beside ? tab + ui.dp(8) : top + names + ui.dp(22) + tab, paneEnd = beside ? h : h - foot + ui.dp(12);
        folded = typing && (beside || paneEnd - paneTop < ui.dp(170));
        // In landscape only the arrow is left above the field, so the field may use the rest of that space.
        if (folded) paneTop = beside ? 0 : bar;
        who.setVisibility(folded ? INVISIBLE : VISIBLE);
        tabs.setVisibility(folded ? INVISIBLE : VISIBLE);
        cover.fold(folded);
        cover.place(beside ? left : w, hero, side, top, thumb);

        put(read, left, 0, column, h);
        put(who, nameLeft, nameTop, nameWidth, names);
        put(tabs, beside ? left + ui.dp(8) : side, beside ? ui.dp(4) : top + names + ui.dp(16), beside ? column - ui.dp(72) : w - 2 * side, tab);
        put(pane, left, paneTop, folded && beside ? column - bar : column, paneEnd - paneTop);
        put(base, 0, h - foot, beside ? left : w, foot);
        put(veil, left, 0, column, bar);
        put(label, side, 0, (beside ? left : w - bar) - side, bar);
        put(name, beside ? left + ui.dp(8) : side, 0, column - bar - (beside ? ui.dp(8) : side), bar);
        put(close, w - bar + (bar - ui.dp(56)) / 2, (bar - ui.dp(48)) / 2, ui.dp(48), ui.dp(48));
        super.onMeasure(widthSpec, heightSpec);
    }
    private static int tall(View view, int width) {
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        return view.getMeasuredHeight();
    }
    private static void put(View view, int x, int y, int width, int height) {
        LayoutParams at = (LayoutParams) view.getLayoutParams();
        at.leftMargin = x;
        at.topMargin = y;
        at.width = width;
        at.height = Math.max(0, height);
    }
}
