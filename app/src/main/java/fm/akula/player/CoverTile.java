package fm.akula.player;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/** Original record-sleeve artwork for tracks without a cover. */
final class CoverTile extends Drawable {
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader ground = new LinearGradient(0, 0, 120, 115,
            new int[]{0xff458579, 0xff254e49, Ui.BG}, null, Shader.TileMode.CLAMP);
    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        int save = c.save();
        c.translate(b.left, b.top); c.scale(b.width() / 120f, b.height() / 120f);
        c.clipRect(0, 0, 120, 120);
        pen.setStyle(Paint.Style.FILL); pen.setShader(ground);
        c.drawRect(0, 0, 120, 120, pen); pen.setShader(null);
        pen.setStyle(Paint.Style.STROKE); pen.setStrokeWidth(.63f); pen.setColor(0x8097d5c6);
        for (int r = 19; r < 142; r += 5) c.drawCircle(94, 88, r, pen);
        pen.setStyle(Paint.Style.FILL); pen.setColor(Ui.MINT); c.drawCircle(94, 88, 12, pen);
        pen.setColor(Ui.PANEL); c.drawCircle(94, 88, 2.4f, pen);
        c.restoreToCount(save);
    }
    @Override public void setAlpha(int alpha) { pen.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { pen.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
