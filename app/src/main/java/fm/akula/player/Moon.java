package fm.akula.player;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** The sleep timer's crescent. It's an outline while the timer is off, and filled while it's on, waning as time passes. */
final class Moon extends Drawable {
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int size, light;
    private boolean lit;
    private float spent;

    Moon(int size, int light) {
        this.size = size;
        this.light = light;
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
        shape();
    }
    /** {@code used} runs from 0 for a thick moon to 1 for a thin one. */
    void set(boolean on, float used) {
        if (lit == on && Math.abs(spent - used) < .01f) return;
        lit = on;
        spent = used;
        shape();
        invalidateSelf();
    }
    /** A circle with a bite out of its upper right, on the same 24-unit grid as {@link Glyph}. */
    private void shape() {
        double outer = 8.7, bite = lit ? 7.5 + .8 * spent : 7.4, away = lit ? 5.9 - 3.9 * spent : 5.5, turn = -42;
        double x = 11.3, y = 12.7, bx = x + away * Math.cos(Math.toRadians(turn)), by = y + away * Math.sin(Math.toRadians(turn));
        float a = (float) Math.toDegrees(Math.acos((outer * outer + away * away - bite * bite) / (2 * outer * away)));
        float b = (float) Math.toDegrees(Math.acos((bite * bite + away * away - outer * outer) / (2 * bite * away)));
        path.rewind();
        path.arcTo((float) (x - outer), (float) (y - outer), (float) (x + outer), (float) (y + outer),
                (float) turn + a, 360 - 2 * a, true);
        path.arcTo((float) (bx - bite), (float) (by - bite), (float) (bx + bite), (float) (by + bite),
                (float) turn + 180 + b, -2 * b, false);
        path.close();
    }
    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        int save = c.save();
        c.translate(b.left, b.top);
        c.scale(b.width() / 24f, b.height() / 24f);
        pen.setStyle(lit ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
        pen.setStrokeWidth(lit ? .9f : 1.9f);
        pen.setColor(lit ? light : Ui.SOFT);
        c.drawPath(path, pen);
        c.restoreToCount(save);
    }
    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
