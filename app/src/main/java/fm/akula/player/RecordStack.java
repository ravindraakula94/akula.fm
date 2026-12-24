package fm.akula.player;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A playlist as a small stack of record sleeves: its newest covers, with older ones peeking out on the right. */
final class RecordStack extends View {
    static final int SLEEVES = 3;
    /** What a sleeve shows until its cover is read, and what the only sleeve of an empty playlist shows. */
    private static final Object BLANK = new Object(), EMPTY = new Object();
    /** How dark each 1dp step of a sleeve's shadow is, from the outside in. */
    private static final float[] SHADOW = {.016f, .026f, .05f, .077f, .095f, .088f};
    private final float unit;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint art = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Matrix fit = new Matrix();
    private final Glyph mark;
    private final ValueAnimator fading = ValueAnimator.ofFloat(0, 1).setDuration(220);
    private List<Object> sleeves = List.of(EMPTY), before = sleeves;
    private float fade = 1, room;
    private long playlist = -1;
    private volatile int ticket;

    RecordStack(Ui ui, float scale) {
        super(ui.ctx);
        unit = scale * getResources().getDisplayMetrics().density;
        mark = new Glyph(Math.round(24 * unit), Glyph.Mark.PLAYLIST, Ui.MINT);
        fading.addUpdateListener(a -> { fade = (float) a.getAnimatedValue(); invalidate(); });
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    /**
     * Points the stack at a playlist, showing the covers already {@code known} for it or else blank sleeves. Returns
     * the ticket for its covers, which the next call makes stale.
     */
    int expect(long next, int songs, List<Bitmap> known) {
        // The database can give a new playlist the ID of a deleted one, so what's known doesn't count for an empty one.
        if (songs == 0) change(List.of(), next == playlist);
        else if (next != playlist) change(known != null ? new ArrayList<>(known) : Collections.nCopies(Math.min(SLEEVES, songs), BLANK), false);
        playlist = next;
        return ++ticket;
    }
    /** Safe on any thread, so covers aren't read for a row that has moved on. */
    boolean wants(int ticket) { return this.ticket == ticket; }
    /** Gives up on covers that are still being read, for a row that no longer shows a playlist. */
    void release() {
        ticket++;
        playlist = -1;
    }
    void show(List<Bitmap> covers) { change(new ArrayList<>(covers), true); }
    List<Bitmap> covers() {
        List<Bitmap> covers = new ArrayList<>();
        for (Object sleeve : sleeves) if (sleeve instanceof Bitmap cover) covers.add(cover);
        return covers;
    }
    /** Slides the sleeves back by up to one place while a cover flies in. */
    void makeRoom(float amount) {
        room = amount;
        invalidate();
    }
    /** Puts a cover on top, exactly where it flew to. */
    void land(Bitmap cover) {
        List<Object> next = new ArrayList<>(sleeves);
        next.remove(EMPTY);
        next.add(0, cover);
        room = 0;
        change(next.subList(0, Math.min(SLEEVES, next.size())), false);
    }
    private void change(List<Object> next, boolean soft) {
        if (next.isEmpty()) next = List.of(EMPTY);
        if (next.equals(sleeves)) return;
        fading.cancel();
        before = sleeves;
        sleeves = next;
        fade = soft ? 0 : 1;
        if (soft) fading.start();
        invalidate();
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // The dark edge and shadow reach a little past the sleeves.
        ViewGroup row = (ViewGroup) getParent();
        row.setClipChildren(false);
        row.setClipToPadding(false);
    }
    @Override protected void onMeasure(int width, int height) {
        setMeasuredDimension(Math.round(66 * unit), Math.round(50 * unit));
    }
    @Override protected void onDraw(Canvas c) {
        for (int i = SLEEVES - 1; i >= 0; i--) {
            Object old = fade < 1 && i < before.size() ? before.get(i) : null, now = i < sleeves.size() ? sleeves.get(i) : null;
            // An empty playlist's sleeve stays where it is and gets covered.
            float place = now == EMPTY ? i : i + room, seen = Math.min(1, SLEEVES - place);
            if (old != null && old != now) sleeve(c, place, old, now == null ? seen * (1 - fade) : seen, true);
            if (now != null) sleeve(c, place, now, fade == 1 || old == now ? seen : seen * fade, old == null || old == now);
        }
    }
    /** {@code edged} is false for a cover that's fading in over the sleeve it replaces. */
    private void sleeve(Canvas c, float place, Object face, float alpha, boolean edged) {
        float x = 14 * place * unit, y = 3 * place * unit, size = (50 - 6 * place) * unit, corner = 9 * unit;
        if (edged) {
            // Plain shapes, because a blur makes the first frame that has one several times slower.
            for (int i = 0; i < SHADOW.length; i++) {
                float right = (SHADOW.length - i) * unit, above = right - 2 * unit, left = right - 4 * unit;
                pen.setColor(Color.argb(SHADOW[i] * alpha, 0, 0, 0));
                c.drawRoundRect(x - left, y - above, x + size + right, y + size + above, corner + above, corner + above, pen);
            }
            pen.setColor(Color.argb(.33f * alpha, 0, 0, 0));
            c.drawRoundRect(x - unit, y - unit, x + size + unit, y + size + unit, corner + unit, corner + unit, pen);
        }
        int seen = Math.round(255 * alpha);
        if (edged || !(face instanceof Bitmap)) {
            pen.setColor(face == EMPTY ? 0xff293f3b : 0xff243432);
            pen.setAlpha(seen);
            c.drawRoundRect(x, y, x + size, y + size, corner, corner, pen);
        }
        if (face == EMPTY) {
            int left = Math.round(x + (size - mark.getIntrinsicWidth()) / 2), top = Math.round(y + (size - mark.getIntrinsicHeight()) / 2);
            mark.setBounds(left, top, left + mark.getIntrinsicWidth(), top + mark.getIntrinsicHeight());
            mark.set(Glyph.Mark.PLAYLIST, seen << 24 | Ui.MINT & 0xffffff);
            mark.draw(c);
        } else if (face instanceof Bitmap cover) {
            BitmapShader shader = new BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            fit.setScale(size / cover.getWidth(), size / cover.getHeight());
            fit.postTranslate(x, y);
            shader.setLocalMatrix(fit);
            art.setShader(shader);
            art.setAlpha(seen);
            c.drawRoundRect(x, y, x + size, y + size, corner, corner, art);
        }
        if (place == 0) return;
        pen.setColor(Color.argb(.16f * place * alpha, 0, 0, 0));
        c.drawRoundRect(x, y, x + size, y + size, corner, corner, pen);
    }
}
