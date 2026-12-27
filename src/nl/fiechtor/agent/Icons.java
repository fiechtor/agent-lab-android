package nl.fiechtor.agent;

import android.graphics.*;
import android.graphics.drawable.Drawable;

// The few line icons the Settings screens use, drawn on a 24x24 grid.
final class Icons extends Drawable {
    static final int BACK = 0, CLOSE = 1, SAVE = 2, PENCIL = 3, INFO = 4, CHEVRON = 5;
    private final int icon, size;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    Icons(int icon, int color, int size) {
        this.icon = icon; this.size = size;
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }
    private void line(float... p) {
        path.moveTo(p[0], p[1]);
        for (int i = 2; i + 1 < p.length; i += 2) path.lineTo(p[i], p[i + 1]);
    }
    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        c.save();
        c.translate(b.left, b.top);
        c.scale(b.width() / 24f, b.height() / 24f);
        path.reset();
        switch (icon) {
            case BACK: line(15, 5, 8, 12, 15, 19); break;
            case CLOSE: line(6, 6, 18, 18); line(18, 6, 6, 18); break;
            case SAVE:
                line(4, 4, 16, 4, 20, 8, 20, 20, 4, 20, 4, 4);
                line(8, 4, 8, 9, 15, 9, 15, 4);
                line(7, 20, 7, 14, 17, 14, 17, 20);
                break;
            case PENCIL: line(4, 20, 5, 15, 16, 4, 20, 8, 9, 19, 4, 20); line(14, 6, 18, 10); break;
            case INFO:
                c.drawCircle(12, 12, 9, paint);
                line(12, 11, 12, 16); line(12, 8, 12, 8.1f);
                break;
            default: line(9, 5, 16, 12, 9, 19);
        }
        c.drawPath(path, paint);
        c.restore();
    }
    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
