package fm.akula.player;

import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/** The song's cover in Info. It fills one side of the sheet and fades into it, or shrinks to a thumbnail. */
final class InfoCover extends View {
    private static final int CLEAR = Ui.BG & 0xffffff;
    private final Ui ui;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG), shade = new Paint(Paint.ANTI_ALIAS_FLAG),
            shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Shader[] fades;
    private final RectF hero = new RectF(), thumb = new RectF(), box = new RectF();
    private final Matrix fit = new Matrix();
    private Bitmap art, before;
    private Shader artShader, beforeShader;
    private ValueAnimator motion;
    private float small, fade = 1, shown = 1;
    private int scroll;
    private boolean folded;

    /** {@code beside} puts the words on the cover's right instead of below it. */
    InfoCover(Ui ui, boolean beside) {
        super(ui.ctx);
        this.ui = ui;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        shadow.setColor(Ui.PANEL);
        // Two colours each: the emulator's graphics crash on a gradient with more stops.
        fades = new Shader[]{new LinearGradient(0, 0, 0, .22f, CLEAR | 0x99000000, CLEAR, Shader.TileMode.CLAMP),
                beside ? new LinearGradient(.55f, 0, 1, 0, CLEAR, Ui.BG, Shader.TileMode.CLAMP)
                        : new LinearGradient(0, .48f, 0, .96f, CLEAR, Ui.BG, Shader.TileMode.CLAMP)};
    }

    /** The app's own sleeve for a song without a cover, with its record clear of the title. Slow, so call it off the UI thread. */
    static Bitmap sleeve(int size) {
        Bitmap sleeve = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        CoverTile tile = new CoverTile(84, 62);
        tile.setBounds(0, 0, size, size);
        tile.draw(new Canvas(sleeve));
        return sleeve;
    }

    void show(Bitmap next) {
        if (next == art) return;
        before = art;
        beforeShader = artShader;
        art = next;
        art.setHasMipMap(true);
        artShader = new BitmapShader(art, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        if (motion != null) motion.cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) before = null;
        if (before == null && !isLaidOut() || !ValueAnimator.areAnimatorsEnabled()) { shown = 1; invalidate(); return; }
        motion = ValueAnimator.ofFloat(0, 1).setDuration(220);
        motion.addUpdateListener(a -> {
            shown = (float) a.getAnimatedValue();
            if (shown == 1) before = null;
            invalidate();
        });
        motion.start();
    }
    void place(int heroWidth, int heroHeight, int thumbLeft, int thumbTop, int thumbSize) {
        hero.set(0, 0, heroWidth, heroHeight);
        thumb.set(thumbLeft, thumbTop, thumbLeft + thumbSize, thumbTop + thumbSize);
        invalidate();
    }
    void scroll(int y) {
        if (scroll == y) return;
        scroll = y;
        invalidate();
    }
    /** Hides the thumbnail while the keyboard leaves no room for it. */
    void fold(boolean on) {
        if (folded == on) return;
        folded = on;
        invalidate();
    }
    /** {@code small} goes from 0, the full cover, to 1, the thumbnail. {@code fade} is how much it fades into the sheet. */
    void shrink(float small, float fade) {
        this.small = small;
        this.fade = fade;
        invalidate();
    }

    private static float mix(float a, float b, float t) { return a + (b - a) * t; }

    @Override protected void onDraw(Canvas c) {
        if (art == null || folded && small == 1) return;
        box.set(mix(hero.left, thumb.left, small), mix(hero.top - scroll, thumb.top, small),
                mix(hero.right, thumb.right, small), mix(hero.bottom - scroll, thumb.bottom, small));
        if (box.bottom <= 0) return;
        float radius = ui.dp(12) * small;
        if (small > 0) {
            shadow.setShadowLayer(ui.dp(8), 0, ui.dp(3), Math.round(0x77 * small) << 24);
            c.drawRoundRect(box, radius, radius, shadow);
        }
        if (before != null && shown < 1) picture(c, before, beforeShader, radius, 1);
        picture(c, art, artShader, radius, shown);
        if (fade == 0) return;
        fit.setScale(box.width(), box.height());
        fit.postTranslate(box.left, box.top);
        for (Shader gradient : fades) {
            gradient.setLocalMatrix(fit);
            shade.setShader(gradient);
            shade.setAlpha(Math.round(255 * fade));
            c.drawRoundRect(box, radius, radius, shade);
        }
    }
    /** Fills the box, cutting off what doesn't fit. */
    private void picture(Canvas c, Bitmap picture, Shader shader, float radius, float alpha) {
        float scale = Math.max(box.width() / picture.getWidth(), box.height() / picture.getHeight());
        fit.setScale(scale, scale);
        fit.postTranslate(box.centerX() - picture.getWidth() * scale / 2, box.centerY() - picture.getHeight() * scale / 2);
        shader.setLocalMatrix(fit);
        pen.setShader(shader);
        pen.setAlpha(Math.round(255 * alpha));
        c.drawRoundRect(box, radius, radius, pen);
    }
}
