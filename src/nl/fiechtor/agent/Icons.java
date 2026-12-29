package nl.fiechtor.agent;

import android.graphics.*;
import android.graphics.drawable.Drawable;

// The app's line icons, drawn on a 24x24 grid.
final class Icons extends Drawable {
    static final int BACK = 0, CLOSE = 1, SAVE = 2, PENCIL = 3, INFO = 4, CHEVRON = 5,
        USER = 6, SERVER = 7, MIC = 8, ROUTE = 9, WRENCH = 10, CHAT = 11, FOLDER = 12,
        PLUS = 13, HISTORY = 14, SETTINGS = 15, SEND = 16, STOP = 17, ATTACH = 18, TRASH = 19;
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
    private void box(float left, float top, float right, float bottom, float radius) {
        path.addRoundRect(new RectF(left, top, right, bottom), radius, radius, Path.Direction.CW);
    }
    private void circle(float x, float y, float radius) { path.addCircle(x, y, radius, Path.Direction.CW); }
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
            case INFO: circle(12, 12, 9); line(12, 11, 12, 16); line(12, 8, 12, 8.1f); break;
            case USER:
                circle(12, 8, 4);
                path.moveTo(4, 21); path.cubicTo(4, 13, 20, 13, 20, 21);
                break;
            case SERVER:
                box(3, 4, 21, 11, 2); box(3, 13, 21, 20, 2);
                line(7, 7.5f, 7.1f, 7.5f); line(7, 16.5f, 7.1f, 16.5f);
                break;
            case MIC:
                box(9, 3, 15, 15, 3);
                path.moveTo(5, 11); path.cubicTo(5, 20, 19, 20, 19, 11);
                line(12, 18, 12, 21);
                break;
            case ROUTE:
                circle(6, 18, 2.5f); circle(18, 6, 2.5f);
                path.moveTo(8.5f, 18); path.cubicTo(19, 18, 5, 6, 15.5f, 6);
                break;
            case WRENCH:
                line(14.5f, 6, 17, 3.5f);
                path.moveTo(17, 3.5f); path.cubicTo(11, 2, 8, 8, 10.5f, 11);
                line(10.5f, 11, 3.5f, 18, 6, 20.5f, 13, 13.5f);
                path.cubicTo(16, 16, 22, 13, 20.5f, 7);
                line(20.5f, 7, 18, 9.5f, 14.5f, 9.5f, 14.5f, 6);
                break;
            case CHAT: line(4, 4, 20, 4, 20, 16, 9, 16, 4, 20, 4, 4); break;
            case FOLDER: line(3, 6, 9, 6, 11, 8.5f, 21, 8.5f, 21, 19, 3, 19, 3, 6); break;
            case PLUS: line(12, 5, 12, 19); line(5, 12, 19, 12); break;
            case HISTORY: circle(12, 12, 9); line(12, 7, 12, 12, 16, 14); break;
            case SETTINGS:
                line(4, 7, 11, 7); line(17, 7, 20, 7); circle(14, 7, 2.5f);
                line(4, 17, 7, 17); line(13, 17, 20, 17); circle(10, 17, 2.5f);
                break;
            case SEND: line(12, 20, 12, 5); line(6, 11, 12, 5, 18, 11); break;
            case STOP: box(7, 7, 17, 17, 1.5f); break;
            case TRASH:
                line(4, 7, 20, 7); line(9, 7, 9, 4, 15, 4, 15, 7);
                line(6, 7, 7, 20, 17, 20, 18, 7); line(10, 11, 10, 16); line(14, 11, 14, 16);
                break;
            case ATTACH:
                path.moveTo(19, 11); path.lineTo(11.5f, 18.5f);
                path.cubicTo(6, 24, 0, 17, 5.5f, 12);
                path.lineTo(13, 4.5f);
                path.cubicTo(17, 1, 22, 6, 18, 9.5f);
                path.lineTo(10.5f, 17);
                path.cubicTo(8.5f, 19, 6, 16, 8, 14.5f);
                path.lineTo(14.5f, 8);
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
