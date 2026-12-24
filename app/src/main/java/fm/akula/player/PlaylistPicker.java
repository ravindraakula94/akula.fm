package fm.akula.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import androidx.activity.ComponentDialog;
import androidx.activity.OnBackPressedCallback;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import java.util.List;
import java.util.Set;

/** The sheet that adds a song to playlists or takes it out, opened from the song's More options. */
final class PlaylistPicker {
    /** The sheet's color at the top, fading to the app's background at the bottom. */
    private static final int TOP = 0xff253c38;
    private static final Interpolator FLY = new PathInterpolator(.35f, .1f, .25f, 1), POP = new PathInterpolator(.3f, 1.8f, .5f, 1);
    private final MainActivity app;
    private final Ui ui;
    private final PlaylistsPage page;
    private final StackCovers covers;
    private final Track song;
    private final int side, tallest;
    private final ComponentDialog dialog;
    private final Sheet sheet;
    /** The song's cover above the list, and the small one in the top bar when there's no room for that. */
    private final ImageView cover, chip;
    private final TextView brief, none, first, starts;
    private final LinearLayout bar, lead, fresh, prompt;
    private final ListView list;
    private EditText input;
    private Button create;
    private final Rows rows = new Rows();
    private final OnBackPressedCallback naming = new OnBackPressedCallback(false) {
        @Override public void handleOnBackPressed() { ask(false); }
    };
    private final Set<Long> holding;
    private List<Playlists.Entry> lists;
    private Bitmap art;
    private boolean busy, keyboard, shown, folded = true;
    private String added;

    PlaylistPicker(MainActivity app, Ui ui, PlaylistsPage page, StackCovers covers, Track song, List<Playlists.Entry> lists,
                   Set<Long> holding, Runnable closed) {
        this.app = app;
        this.ui = ui;
        this.page = page;
        this.covers = covers;
        this.song = song;
        this.lists = lists;
        this.holding = holding;
        View root = app.getWindow().getDecorView();
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
        Insets bars = insets == null ? Insets.NONE : insets.getInsets(
                WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
        boolean compact = ui.shortLandscape();
        int width = Math.max(1, Math.min(ui.dp(compact ? 660 : 500), root.getWidth() - bars.left - bars.right - ui.dp(16)));
        side = ui.dp(compact || width < ui.dp(320) ? 12 : 20);
        tallest = Math.round((root.getHeight() - bars.top - bars.bottom) * (compact ? 1 : .82f));
        dialog = new ComponentDialog(app);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle("Add to playlist");
        sheet = new Sheet();
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{TOP, Ui.BG});
        surface.setCornerRadius(ui.dp(24));
        sheet.setBackground(surface);

        bar = ui.row();
        bar.setMinimumHeight(ui.dp(56));
        bar.setPaddingRelative(side, ui.dp(4), ui.dp(8), 0);
        chip = cover(8);
        bar.addView(chip, size(40, 12));
        LinearLayout heading = ui.col();
        TextView eyebrow = ui.eyebrow("ADD TO PLAYLIST");
        eyebrow.setAccessibilityHeading(true);
        heading.addView(eyebrow);
        brief = title(song.title(), 15);
        ui.singleLine(brief);
        heading.addView(brief);
        ui.grow(bar, heading);
        bar.addView(ui.icon(Glyph.Mark.DOWN, "Close", 23, Ui.INK, Color.TRANSPARENT, dialog::dismiss), ui.dp(48), ui.dp(48));
        sheet.addView(bar);

        lead = ui.row();
        lead.setPaddingRelative(side, 0, side, ui.dp(14));
        // Room for the cover's shadow.
        lead.setClipToPadding(false);
        lead.setScreenReaderFocusable(true);
        cover = cover(12);
        cover.setElevation(ui.dp(6));
        lead.addView(cover, size(60, 18));
        LinearLayout credits = ui.col();
        TextView name = ui.text(song.title(), 21, Ui.INK);
        name.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        name.setLetterSpacing(-.01f);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        credits.addView(name);
        String artist = Library.credit(song.artist());
        if (!artist.isEmpty()) {
            TextView by = ui.text(artist, 15, Ui.SOFT);
            ui.singleLine(by);
            credits.addView(by);
        }
        ui.grow(lead, credits);
        sheet.addView(lead);

        fresh = new ButtonRow();
        fresh.setPaddingRelative(side, ui.dp(7), ui.dp(8), ui.dp(12));
        ImageView plus = ui.marker(Glyph.Mark.PLUS, 22, Ui.BG);
        plus.setBackground(ui.shape(Ui.MINT, 12));
        fresh.addView(plus, size(50, 12));
        prompt = ui.col();
        prompt.setPaddingRelative(ui.dp(16), 0, 0, 0);
        first = title("New playlist", 17);
        starts = ui.text("Starts with this song", 13, Ui.SOFT);
        prompt.addView(first);
        prompt.addView(starts);
        ui.grow(fresh, prompt);
        fresh.setOnClickListener(v -> { if (!busy) ask(true); });
        sheet.addView(fresh);
        View line = new View(app);
        line.setBackgroundColor(0x14ffffff);
        sheet.addView(line, Ui.MATCH, ui.dp(1));

        none = ui.text("No playlists yet. Start one with this song.", 15, Ui.SOFT);
        none.setPadding(side, ui.dp(18), side, ui.dp(24));
        sheet.addView(none);
        list = new FadingList();
        list.setAdapter(rows);
        sheet.addView(list, Ui.MATCH, Ui.WRAP);
        dialog.setContentView(sheet);
        fold(false);
        listed();
        dialog.getOnBackPressedDispatcher().addCallback(naming);
        ViewCompat.setOnApplyWindowInsetsListener(sheet, (v, now) -> {
            // Android moves a dialog above the keyboard only when its size changes, so leave out what's still covered.
            int covered = ViewCompat.getRootWindowInsets(v).getInsets(WindowInsetsCompat.Type.ime()).bottom;
            ViewGroup.MarginLayoutParams place = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
            if (place.bottomMargin != covered) {
                place.bottomMargin = covered;
                v.setLayoutParams(place);
            }
            // Back can reach the keyboard first. The name field goes away with it, so one press is enough.
            boolean open = now.isVisible(WindowInsetsCompat.Type.ime());
            if (keyboard && !open && naming.isEnabled() && !busy && v.hasWindowFocus()) ask(false);
            keyboard = open;
            return now;
        });
        dialog.setOnDismissListener(d -> {
            closed.run();
            announce();
        });
        Window window = dialog.getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, true);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.65f);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        window.setWindowAnimations(R.style.Sheet);
    }
    void show() {
        dialog.show();
        // The first frame comes sooner without these, and the sheet is still sliding in after it.
        sheet.getViewTreeObserver().registerFrameCommitCallback(() -> {
            shown = true;
            sheet.setClipToOutline(true);
            list.invalidate();
            loadCover();
        });
    }
    void close() { dialog.dismiss(); }
    /** Fills the covers again after songs or their covers may have changed. */
    void restack() {
        loadCover();
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i) instanceof Row row) row.restack();
    }
    private void loadCover() {
        page.cover(song, found -> {
            if (found == art) return;
            art = found;
            for (ImageView view : new ImageView[]{cover, chip}) {
                view.setImageBitmap(found);
                view.animate().alpha(1).setDuration(220);
            }
        });
    }
    /** Invisible until its picture is ready. */
    private ImageView cover(int radius) {
        ImageView view = ui.cover(radius);
        view.setAlpha(0f);
        return view;
    }
    private LinearLayout.LayoutParams size(int side, int end) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(ui.dp(side), ui.dp(side));
        size.setMarginEnd(ui.dp(end));
        return size;
    }
    private TextView title(String value, int sp) {
        TextView v = ui.text(value, sp, Ui.INK);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return v;
    }
    private void listed() {
        none.setVisibility(lists.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(lists.isEmpty() ? View.GONE : View.VISIBLE);
        rows.notifyDataSetChanged();
    }

    /** Swaps the New playlist button for a name field, or back. */
    private void ask(boolean name) {
        if (input == null) {
            if (!name) return;
            addField();
        }
        naming.setEnabled(name);
        prompt.setVisibility(name ? View.GONE : View.VISIBLE);
        input.setVisibility(name ? View.VISIBLE : View.GONE);
        create.setVisibility(name ? View.VISIBLE : View.GONE);
        fresh.setClickable(!name);
        fresh.setFocusable(!name);
        InputMethodManager ime = app.getSystemService(InputMethodManager.class);
        if (name) {
            input.setText("");
            input.requestFocus();
            ime.showSoftInput(input, 0);
        } else ime.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }
    /** Made on first use, because an editor takes as long to build as the rest of the sheet. */
    private void addField() {
        input = ui.field("Playlist name");
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setOnEditorActionListener((v, action, event) -> {
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN) create();
            return true;
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                boolean blank = TextUtils.getTrimmedLength(s) == 0;
                create.setEnabled(!blank);
                create.setAlpha(blank ? .38f : 1);
            }
        });
        ui.grow(fresh, input);
        create = ui.pill("Create", true, this::create);
        ui.pad(create, 16, 5);
        LinearLayout.LayoutParams beside = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
        beside.setMargins(ui.dp(8), 0, ui.dp(12), 0);
        fresh.addView(create, beside);
    }
    private void create() {
        String label = input.getText().toString().trim();
        if (busy || label.isEmpty()) return;
        busy = true;
        page.create(label, song, all -> {
            int at = 0;
            while (!all.get(at).name().equals(label)) at++;
            // Shown empty until the cover lands on it.
            Playlists.Entry made = all.get(at), empty = new Playlists.Entry(made.id(), label, 0);
            all.set(at, empty);
            lists = all;
            if (!dialog.isShowing()) { added(empty, made.count()); return; }
            boolean settling = keyboard;
            ask(false);
            listed();
            if (at <= list.getFirstVisiblePosition() || at >= list.getLastVisiblePosition()) list.setSelectionFromTop(at, list.getHeight() / 3);
            list.postDelayed(() -> added(empty, made.count()), settling ? 300 : 0);
        }, error -> {
            busy = false;
            input.setError(error);
        });
    }

    private void tap(Row row) {
        if (busy) return;
        busy = true;
        if (naming.isEnabled()) ask(false);
        Playlists.Entry entry = row.entry;
        boolean in = !holding.contains(entry.id());
        page.put(song, entry, in, count -> {
            if (in) added(entry, count);
            else {
                holding.remove(entry.id());
                update(entry, count);
                busy = false;
            }
        }, error -> {
            busy = false;
            app.message(error);
        });
    }
    /** The song is saved. Flies its cover onto the playlist, then closes. */
    private void added(Playlists.Entry entry, int count) {
        added = entry.name();
        if (!dialog.isShowing()) { announce(); return; }
        Row row = row(entry.id());
        Runnable done = () -> {
            holding.add(entry.id());
            update(entry, count);
            sheet.postDelayed(dialog::dismiss, 800);
        };
        if (row == null || !ValueAnimator.areAnimatorsEnabled()) done.run(); else fly(row, done);
    }
    private void announce() {
        if (added != null) app.message("Added to " + added);
        added = null;
    }
    private void update(Playlists.Entry entry, int count) {
        Playlists.Entry next = new Playlists.Entry(entry.id(), entry.name(), count);
        lists.set(lists.indexOf(entry), next);
        Row row = row(entry.id());
        if (row == null) return;
        row.bind(next);
        row.pop();
    }
    private Row row(long id) {
        for (int i = 0; i < list.getChildCount(); i++) if (list.getChildAt(i) instanceof Row row && row.entry.id() == id) return row;
        return null;
    }
    private void fly(Row row, Runnable done) {
        View from = folded ? chip : cover;
        int size = from.getWidth(), sleeve = ui.dp(50);
        Rect start = new Rect(), end = new Rect();
        sheet.offsetDescendantRectToMyCoords(from, start);
        // A stack of one, because it becomes a sleeve and draws faster than a tilted picture with a shadow.
        RecordStack ghost = new RecordStack(ui, (float) size / sleeve);
        ghost.expect(0, 1, art == null ? null : List.of(art));
        ghost.measure(0, 0);
        ghost.layout(start.left, start.top, start.left + ghost.getMeasuredWidth(), start.top + ghost.getMeasuredHeight());
        ghost.setPivotX(size / 2f);
        ghost.setPivotY(size / 2f);
        sheet.getOverlay().add(ghost);
        // A song without a cover goes under the ones that have one, so its sleeve fades as it arrives.
        boolean lands = art != null && (!covers.stock(art) || row.stack.covers().stream().allMatch(covers::stock));
        float last = (float) sleeve / size, middle = 1.02f * Math.max(1, last);
        ValueAnimator flight = ValueAnimator.ofFloat(0, 1).setDuration(520);
        flight.setInterpolator(FLY);
        flight.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue(), half = t < .5f ? 2 * t : 2 * t - 1;
            if (row.getParent() == list) {
                end.setEmpty();
                sheet.offsetDescendantRectToMyCoords(row.stack, end);
            }
            float x = end.left - start.left, y = end.top - start.top, center = (sleeve - size) / 2f, bendX = x + ui.dp(34), bendY = y * .55f;
            boolean rising = t < .5f;
            ghost.setTranslationX(rising ? mix(0, bendX, half) : mix(bendX, x + center, half));
            ghost.setTranslationY(rising ? mix(0, bendY, half) : mix(bendY, y + center, half));
            ghost.setRotation(rising ? mix(0, 5, half) : mix(5, 0, half));
            float scale = rising ? mix(1, middle, half) : mix(middle, last, half);
            ghost.setScaleX(scale);
            ghost.setScaleY(scale);
            if (rising) return;
            if (lands) row.stack.makeRoom(half); else ghost.setAlpha(1 - half);
        });
        flight.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                sheet.getOverlay().remove(ghost);
                if (lands) row.stack.land(art);
                done.run();
            }
        });
        // The first tilted frame can take a while to prepare. It's drawn before takeoff, so none of the flight is lost.
        ghost.setRotation(.01f);
        sheet.getViewTreeObserver().registerFrameCommitCallback(flight::start);
    }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }

    /** Moves the song into the top bar, leaving more room for the list. */
    private void fold(boolean on) {
        if (on == folded) return;
        folded = on;
        lead.setVisibility(on ? View.GONE : View.VISIBLE);
        starts.setVisibility(on ? View.GONE : View.VISIBLE);
        chip.setVisibility(on ? View.VISIBLE : View.GONE);
        brief.setVisibility(on ? View.VISIBLE : View.GONE);
    }
    private final class Sheet extends LinearLayout {
        /** The New playlist button's height with both lines. */
        private int button;
        Sheet() {
            super(app);
            setOrientation(VERTICAL);
        }
        @Override protected void onMeasure(int width, int height) {
            int free = MeasureSpec.getSize(height), any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            for (View part : new View[]{lead, fresh}) measureChild(part, width, any);
            if (!folded && !naming.isEnabled()) button = fresh.getMeasuredHeight();
            // Both lines of the New playlist button look like a row's. With a large font, each of a row's texts may take two.
            int row = Math.max(ui.dp(66), 2 * ui.dp(7) + (ui.largeType() ? 2 * (first.getLineHeight() + starts.getLineHeight()) + ui.dp(6)
                    : first.getMeasuredHeight() + starts.getMeasuredHeight()));
            // Two playlists should fit, or one next to the keyboard.
            int needed = ui.dp(56) + lead.getMeasuredHeight() + ui.dp(1)
                    + (naming.isEnabled() ? fresh.getMeasuredHeight() + row : button + 2 * row);
            fold(needed > free);
            for (View part : new View[]{bar, fresh}) measureChild(part, width, any);
            // The name field matters most, even next to a keyboard on a tiny screen.
            boolean titled = !naming.isEnabled() || bar.getMeasuredHeight() + fresh.getMeasuredHeight() <= free;
            if (titled != (bar.getVisibility() == VISIBLE)) bar.setVisibility(titled ? VISIBLE : GONE);
            int most = Math.min(free, Math.max(tallest, needed));
            int others = (titled ? bar.getMeasuredHeight() : 0) + (folded ? 0 : lead.getMeasuredHeight()) + fresh.getMeasuredHeight() + ui.dp(1);
            // Every row is as tall unless a large font wraps its texts, so the list needn't build them all to know its height.
            int all = row * lists.size() + list.getPaddingTop() + list.getPaddingBottom();
            list.getLayoutParams().height = ui.largeType() ? Ui.WRAP : Math.max(0, Math.min(all, most - others));
            super.onMeasure(width, MeasureSpec.makeMeasureSpec(most, MeasureSpec.AT_MOST));
        }
    }

    /** Fades into the sheet at its edges by painting over the rows, which is far quicker than Android's own fading edges. */
    private final class FadingList extends ListView {
        private final GradientDrawable top = new GradientDrawable(), bottom = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{Ui.BG, Ui.BG & 0xffffff});
        FadingList() {
            super(app);
            setPadding(0, ui.dp(6), 0, ui.dp(14));
            setClipToPadding(false);
            setVerticalScrollBarEnabled(false);
            setDivider(null);
            setItemsCanFocus(true);
        }
        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            super.onLayout(changed, l, t, r, b);
            int sheetColor = ColorUtils.blendARGB(TOP, Ui.BG, (float) t / sheet.getMeasuredHeight());
            top.setColors(new int[]{sheetColor, sheetColor & 0xffffff});
        }
        @Override protected void dispatchDraw(Canvas c) {
            super.dispatchDraw(c);
            int rows = getChildCount();
            if (rows == 0 || !shown) return;
            int above = getFirstVisiblePosition() > 0 ? getHeight() : getPaddingTop() - getChildAt(0).getTop();
            int below = getLastVisiblePosition() < getCount() - 1 ? getHeight() : getChildAt(rows - 1).getBottom() + getPaddingBottom() - getHeight();
            top.setBounds(0, 0, getWidth(), Math.min(ui.dp(14), above));
            bottom.setBounds(0, getHeight() - Math.min(ui.dp(40), below), getWidth(), getHeight());
            if (above > 0) top.draw(c);
            if (below > 0) bottom.draw(c);
        }
        @Override public boolean dispatchTouchEvent(MotionEvent event) { return busy || super.dispatchTouchEvent(event); }
    }
    private class ButtonRow extends LinearLayout {
        ButtonRow() {
            super(app);
            setGravity(Gravity.CENTER_VERTICAL);
            setBaselineAligned(false);
            setMinimumHeight(ui.dp(66));
            setFocusable(true);
            setBackground(ui.press(Color.TRANSPARENT, 0));
        }
        @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }
    }
    private final class Row extends ButtonRow {
        final RecordStack stack = new RecordStack(ui, 1);
        final TextView name = title("", 17), detail = ui.text("", 13, Ui.SOFT);
        final ImageView mark = ui.marker(Glyph.Mark.PLUS, 22, Ui.SOFT);
        Playlists.Entry entry;

        Row() {
            setPaddingRelative(side, ui.dp(7), ui.dp(8), ui.dp(7));
            addView(stack);
            LinearLayout names = ui.col();
            names.setPaddingRelative(ui.dp(12), 0, 0, 0);
            int lines = ui.largeType() ? 2 : 1;
            name.setMaxLines(lines); name.setEllipsize(TextUtils.TruncateAt.END);
            detail.setMaxLines(lines); detail.setEllipsize(TextUtils.TruncateAt.END);
            names.addView(name);
            names.addView(detail);
            ui.grow(this, names);
            addView(mark, ui.dp(48), ui.dp(48));
            setOnClickListener(v -> tap(this));
        }
        void bind(Playlists.Entry next) {
            entry = next;
            boolean in = holding.contains(entry.id());
            String tracks = PlaylistsPage.tracks(entry.count());
            name.setText(entry.name());
            detail.setText(in ? tracks + " \u00b7 has this song" : tracks);
            detail.setTextColor(in ? Ui.MINT : Ui.SOFT);
            ((Glyph) mark.getDrawable()).set(in ? Glyph.Mark.SAVED : Glyph.Mark.PLUS, in ? Ui.MINT : Ui.SOFT);
            setContentDescription(entry.name() + ", " + tracks);
            ViewCompat.setStateDescription(this, in ? "Has this song" : "Not in this playlist");
            restack();
        }
        void restack() { page.stack(stack, entry.id(), entry.count()); }
        void pop() {
            mark.animate().scaleX(1.35f).scaleY(1.35f).setInterpolator(POP).setDuration(160)
                    .withEndAction(() -> mark.animate().scaleX(1).scaleY(1).setDuration(250));
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,
                    holding.contains(entry.id()) ? "Take out" : "Add"));
        }
    }
    private final class Rows extends BaseAdapter {
        @Override public int getCount() { return lists.size(); }
        @Override public Playlists.Entry getItem(int pos) { return lists.get(pos); }
        @Override public long getItemId(int pos) { return getItem(pos).id(); }
        @Override public boolean hasStableIds() { return true; }
        @Override public View getView(int pos, View recycled, ViewGroup parent) {
            Row row = recycled == null ? new Row() : (Row) recycled;
            row.bind(getItem(pos));
            return row;
        }
    }
}
