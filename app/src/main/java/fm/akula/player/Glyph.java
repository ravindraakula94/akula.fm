package fm.akula.player;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

final class Glyph extends Drawable {
    enum Mark { PLAY, PAUSE, PREVIOUS, NEXT, BACK_10, FORWARD_10, SHUFFLE, REPEAT, REPEAT_ONE, DOWN,
        DOWNLOAD, DOWNLOAD_RING, QUEUED, SAVED, PLUS, HISTORY, CLOSE, SEARCH, FOLDER, REFRESH, MORE,
        FORWARD, ARTIST, ALBUM, PLAYLIST, LIBRARY, DISCOVER, WAVE, OPEN_VIDEO, EDIT }
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final int size;
    private Mark mark;
    private int color;

    Glyph(int size, Mark mark, int color) {
        this.size = size;
        this.mark = mark;
        this.color = color;
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeJoin(Paint.Join.ROUND);
        pen.setStrokeWidth(1.9f);
    }
    void set(Mark next, int ink) {
        if (mark == next && color == ink) return;
        mark = next;
        color = ink;
        invalidateSelf();
    }
    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override protected boolean onLevelChange(int level) {
        if (mark != Mark.DOWNLOAD_RING) return false;
        invalidateSelf();
        return true;
    }
    @Override public void setAlpha(int alpha) { pen.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { pen.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    private void line(Canvas c, float... xy) {
        path.rewind(); path.moveTo(xy[0], xy[1]);
        for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
        c.drawPath(path, pen);
    }
    private void play(Canvas c, float x, float y, float w, float h) {
        path.rewind(); path.moveTo(x, y); path.lineTo(x + w, y + h / 2);
        path.lineTo(x, y + h); path.close(); c.drawPath(path, pen);
    }
    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        int save = c.save();
        c.translate(b.left, b.top); c.scale(b.width() / 24f, b.height() / 24f);
        pen.setColor(color); pen.setStyle(Paint.Style.FILL);
        switch (mark) {
            case PLAY -> play(c, 6, 3.5f, 14.5f, 17);
            case OPEN_VIDEO -> {
                pen.setStyle(Paint.Style.STROKE);
                path.rewind(); path.moveTo(11, 5); path.lineTo(5, 5); path.quadTo(3, 5, 3, 7);
                path.lineTo(3, 19); path.quadTo(3, 21, 5, 21); path.lineTo(17, 21);
                path.quadTo(19, 21, 19, 19); path.lineTo(19, 13); c.drawPath(path, pen);
                line(c, 10, 14, 21, 3); line(c, 14, 3, 21, 3, 21, 10);
            }
            case PAUSE -> {
                c.drawRoundRect(5, 4, 10.1f, 20, 1, 1, pen);
                c.drawRoundRect(13.9f, 4, 19, 20, 1, 1, pen);
            }
            case PREVIOUS, NEXT -> {
                if (mark == Mark.PREVIOUS) c.scale(-1, 1, 12, 12);
                play(c, 3, 5, 12, 14); c.drawRoundRect(16, 5, 19, 19, 1, 1, pen);
            }
            case BACK_10, FORWARD_10 -> {
                pen.setStyle(Paint.Style.STROKE);
                int arrow = c.save();
                if (mark == Mark.FORWARD_10) c.scale(-1, 1, 12, 12);
                c.drawArc(3, 4, 21, 22, -90, 315, false, pen);
                line(c, 14.5f, 1.3f, 11.5f, 4, 14.5f, 6.7f);
                c.restoreToCount(arrow);
                pen.setStrokeWidth(1.5f);
                line(c, 7.5f, 11.5f, 9.3f, 10, 9.3f, 16.5f);
                c.drawRoundRect(12, 10, 16.5f, 16.5f, 2.2f, 2.2f, pen);
                pen.setStrokeWidth(1.9f);
            }
            case SHUFFLE -> {
                pen.setStyle(Paint.Style.STROKE);
                line(c, 2, 6, 5, 6, 8.5f, 9.5f); line(c, 14.5f, 15, 17, 18, 21, 18);
                line(c, 2, 18, 5, 18, 16, 6, 21, 6);
                line(c, 18.5f, 3.5f, 21, 6, 18.5f, 8.5f); line(c, 18.5f, 15.5f, 21, 18, 18.5f, 20.5f);
            }
            case REPEAT, REPEAT_ONE -> {
                pen.setStyle(Paint.Style.STROKE);
                path.rewind(); path.moveTo(3, 12); path.quadTo(3, 6, 8, 6); path.lineTo(20, 6); c.drawPath(path, pen);
                line(c, 17.5f, 3, 20.5f, 6, 17.5f, 9);
                path.rewind(); path.moveTo(21, 12); path.quadTo(21, 18, 16, 18); path.lineTo(4, 18); c.drawPath(path, pen);
                line(c, 6.5f, 15, 3.5f, 18, 6.5f, 21);
                if (mark == Mark.REPEAT_ONE) line(c, 10.5f, 11, 12.5f, 9.5f, 12.5f, 14.5f);
            }
            case DOWN -> { pen.setStyle(Paint.Style.STROKE); line(c, 5, 9, 12, 16, 19, 9); }
            case CLOSE -> {
                pen.setStyle(Paint.Style.STROKE);
                line(c, 5, 5, 19, 19); line(c, 19, 5, 5, 19);
            }
            case DOWNLOAD -> {
                pen.setStyle(Paint.Style.STROKE);
                float strokeWidth = pen.getStrokeWidth();
                pen.setStrokeWidth(2.2f);
                line(c, 12, 3, 12, 15); line(c, 6.5f, 9.5f, 12, 15, 17.5f, 9.5f);
                line(c, 5, 20, 19, 20);
                pen.setStrokeWidth(strokeWidth);
            }
            case DOWNLOAD_RING -> {
                pen.setStyle(Paint.Style.STROKE);
                pen.setAlpha(56);
                c.drawCircle(12, 12, 10.8f, pen);
                pen.setColor(color);
                c.drawArc(1.2f, 1.2f, 22.8f, 22.8f, -90, 360f * getLevel() / 10000, false, pen);
            }
            case QUEUED, HISTORY -> {
                pen.setStyle(Paint.Style.STROKE);
                if (mark == Mark.HISTORY) {
                    c.drawArc(3, 3, 21, 21, 180, 320, false, pen);
                    line(c, 1, 9, 3, 12, 6, 9);
                } else c.drawCircle(12, 12, 9, pen);
                line(c, 12, 7, 12, 12, 16, 14);
            }
            case SAVED -> {
                pen.setStyle(Paint.Style.STROKE);
                line(c, 4, 12, 10, 18, 20, 6);
            }
            case PLUS -> {
                pen.setStyle(Paint.Style.STROKE);
                line(c, 12, 5, 12, 19); line(c, 5, 12, 19, 12);
            }
            case SEARCH -> {
                pen.setStyle(Paint.Style.STROKE); c.drawCircle(10, 10, 6, pen); line(c, 14.5f, 14.5f, 20, 20);
            }
            case FOLDER -> {
                pen.setStyle(Paint.Style.STROKE);
                path.rewind(); path.moveTo(3, 8); path.quadTo(3, 6, 5, 6); path.lineTo(9, 6);
                path.lineTo(11, 8); path.lineTo(19, 8); path.quadTo(21, 8, 21, 10);
                path.lineTo(21, 17); path.quadTo(21, 19, 19, 19); path.lineTo(5, 19);
                path.quadTo(3, 19, 3, 17); path.close(); c.drawPath(path, pen);
            }
            case REFRESH -> {
                pen.setStyle(Paint.Style.STROKE); c.drawArc(4, 4, 20, 20, -45, 296, false, pen);
                line(c, 16, 8, 20, 8, 20, 4);
            }
            case MORE -> { for (int x = 5; x <= 19; x += 7) c.drawCircle(x, 12, 1.65f, pen); }
            case FORWARD -> { pen.setStyle(Paint.Style.STROKE); line(c, 9, 5, 16, 12, 9, 19); }
            case ARTIST -> {
                pen.setStyle(Paint.Style.STROKE); c.drawCircle(12, 8, 3.2f, pen);
                c.drawArc(4, 13, 20, 24, 195, 150, false, pen);
            }
            case ALBUM -> {
                pen.setStyle(Paint.Style.STROKE); c.drawCircle(12, 12, 8.5f, pen);
                c.drawCircle(12, 12, 2, pen); c.drawArc(6, 6, 18, 18, 195, 65, false, pen);
            }
            case PLAYLIST -> {
                pen.setStyle(Paint.Style.STROKE);
                line(c, 3, 5, 20, 5); line(c, 3, 10, 15, 10); line(c, 3, 15, 9, 15);
                pen.setStyle(Paint.Style.FILL); play(c, 13, 13, 7, 7);
            }
            case LIBRARY -> {
                pen.setStyle(Paint.Style.STROKE);
                c.drawRoundRect(3, 5, 7, 19, 1, 1, pen);
                line(c, 10.5f, 4, 10.5f, 19);
                line(c, 13.5f, 6, 17.5f, 5, 21, 18, 17, 19, 13.5f, 6);
            }
            case DISCOVER -> {
                pen.setStyle(Paint.Style.STROKE);
                c.drawCircle(12, 12, 9, pen);
                line(c, 16.5f, 7.5f, 13.5f, 13.5f, 7.5f, 16.5f, 10.5f, 10.5f, 16.5f, 7.5f);
            }
            case WAVE -> {
                pen.setStyle(Paint.Style.STROKE);
                line(c, 3, 10, 3, 14); line(c, 7.5f, 6, 7.5f, 18); line(c, 12, 3, 12, 21);
                line(c, 16.5f, 8, 16.5f, 16); line(c, 21, 10, 21, 14);
            }
            case EDIT -> {
                pen.setStyle(Paint.Style.STROKE);
                path.rewind(); path.moveTo(4, 20); path.lineTo(5.2f, 15.2f); path.lineTo(16, 4.4f);
                path.quadTo(17.2f, 3.4f, 18.4f, 4.4f); path.lineTo(19.6f, 5.6f);
                path.quadTo(20.6f, 6.8f, 19.6f, 8); path.lineTo(8.8f, 18.8f); path.close(); c.drawPath(path, pen);
                line(c, 13.6f, 6.8f, 17.2f, 10.4f);
            }
        }
        c.restoreToCount(save);
    }
}
