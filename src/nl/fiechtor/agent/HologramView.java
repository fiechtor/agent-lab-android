package nl.fiechtor.agent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import java.util.Random;

// The full voice screen's background: a fountain of light over a rippling pool, after the
// Algorithm's voice in Silo. It rises with whatever is being heard or said.
final class HologramView extends View {
    // Asked once a frame for how loud it is now (0..1) and the colour of the state.
    interface Source { float level(); int tint(); }

    // Where the pool lies, as a share of the height.
    static final float FLOOR = 0.70f;
    // The blue of the light, on a dark and on a light screen.
    static int blue(boolean night) { return night ? 0xff4f9dff : 0xff1f5fbf; }

    private static final int STREAKS = 150, RINGS = 5, POINTS = 72;
    private final Source source;
    // Light adds up on a dark screen; on a light one it is drawn as ink.
    private final boolean night;
    // Whether to draw the arcs of the room behind.
    private final boolean arcs;
    private final int body, core;
    private final Paint soft = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG),
        line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Bitmap streak, blob;
    private final Path path = new Path();
    private final RectF box = new RectF();
    // Per streak: where it stands, how wide, how fast it flickers and where in its cycle.
    private final float[][] streaks = new float[STREAKS][4];
    private final float[] heights = new float[STREAKS];
    private final float density;
    private float level, phase;
    private long last;

    HologramView(Context context, Source source, boolean night, boolean arcs) {
        super(context);
        this.source = source;
        this.night = night;
        this.arcs = arcs;
        body = blue(night);
        core = night ? 0xffcfe8ff : 0xff0d3f94;
        density = context.getResources().getDisplayMetrics().density;
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeCap(Paint.Cap.ROUND);
        if (night) {
            PorterDuffXfermode add = new PorterDuffXfermode(PorterDuff.Mode.ADD);
            soft.setXfermode(add);
            line.setXfermode(add);
        }
        // Soft edged shapes, stretched to size when drawn: a streak fades upwards, a blob outwards.
        int bw = 32, bh = 128;
        int[] pixels = new int[bw * bh];
        for (int y = 0; y < bh; y++) {
            float up = 1f - y / (bh - 1f);
            float fade = (float) (Math.pow(1f - up, 0.8) * Math.min(1f, y / (bh - 1f) * 1.2f + 0.02f));
            if (up < 0.04f) fade *= up / 0.04f;
            for (int x = 0; x < bw; x++) {
                float dx = (x - (bw - 1) / 2f) / (bw / 2f);
                pixels[y * bw + x] = (int) (255 * fade * Math.exp(-5 * dx * dx)) << 24;
            }
        }
        streak = Bitmap.createBitmap(pixels, bw, bh, Bitmap.Config.ARGB_8888).extractAlpha();
        int r = 64;
        pixels = new int[r * r];
        for (int y = 0; y < r; y++)
            for (int x = 0; x < r; x++) {
                float dx = (x - (r - 1) / 2f) / (r / 2f), dy = (y - (r - 1) / 2f) / (r / 2f);
                float d = Math.max(0f, 1f - (float) Math.sqrt(dx * dx + dy * dy));
                pixels[y * r + x] = (int) (255 * d * d) << 24;
            }
        blob = Bitmap.createBitmap(pixels, r, r, Bitmap.Config.ARGB_8888).extractAlpha();
        Random random = new Random(7);
        for (float[] s : streaks) {
            // Crowded in the middle, thinning out towards the rim.
            s[0] = (float) Math.max(-1, Math.min(1, random.nextGaussian() * 0.38));
            s[1] = random.nextFloat();
            s[2] = random.nextFloat();
            s[3] = random.nextFloat() * 6.283f;
        }
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private void draw(Canvas canvas, Bitmap shape, float cx, float top, float w, float bottom, int color, float alpha) {
        soft.setColor(color);
        soft.setAlpha((int) (255 * Math.max(0f, Math.min(1f, alpha))));
        box.set(cx - w / 2, top, cx + w / 2, bottom);
        canvas.drawBitmap(shape, null, box, soft);
    }

    private void stroke(Canvas canvas, float width, int color, float alpha) {
        line.setStrokeWidth(width);
        line.setColor(color);
        line.setAlpha((int) (255 * Math.max(0f, Math.min(1f, alpha))));
        canvas.drawPath(path, line);
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        // With animations off in the phone's settings the light stands still.
        boolean moving = android.os.Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        long now = SystemClock.uptimeMillis();
        float dt = last == 0 ? 0 : Math.min(0.05f, (now - last) / 1000f);
        last = now;

        float target = Math.max(0f, Math.min(1f, source.level()));
        // Quick to rise with a syllable, slow to fall back.
        level += (target - level) * Math.min(1f, dt * (target > level ? 16f : 5f));
        if (moving) phase += dt * (1f + 2.2f * level);

        float cx = w / 2f, floor = h * FLOOR, radius = w * 0.47f, tall = h * 0.48f;

        if (arcs) room(canvas, w, h);

        // The haze the fountain stands in.
        draw(canvas, blob, cx, floor - tall * (0.35f + 0.7f * level), w * 0.8f, floor + tall * 0.2f, body, 0.30f + 0.25f * level);
        draw(canvas, blob, cx, floor - h * 0.035f, radius * 2.5f, floor + h * 0.045f, body, 0.75f);

        // Mist around the column, wider where it leaves the pool.
        for (int i = -3; i <= 3; i++) {
            float mist = (float) Math.exp(-0.25f * i * i), sway = (float) Math.sin(phase * 0.9f + i * 1.7f);
            draw(canvas, streak, cx + i * w * 0.062f, floor - tall * mist * (0.18f + (0.55f + 0.12f * sway) * level),
                w * 0.2f, floor, body, 0.16f + 0.1f * level);
        }

        // The pool: flat rings with a restless crest, running outwards.
        for (int ring = 0; ring < RINGS; ring++) {
            float spread = ((ring + phase * 0.22f) % RINGS) / RINGS;
            float rx = radius * (0.25f + 0.8f * spread), ry = rx * 0.11f;
            path.reset();
            for (int i = 0; i <= POINTS; i++) {
                double a = 6.283185 * i / POINTS;
                float crest = (float) (Math.sin(a * 13 + phase * 3 + ring) * Math.sin(a * 7 - phase * 2 + ring * 2));
                float x = cx + rx * (float) Math.cos(a);
                float y = floor + ry * (float) Math.sin(a) - Math.max(0f, crest) * density * (4 + 16 * level) * (1 - spread);
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            stroke(canvas, density * 4, body, 0.30f * (1 - spread));
            stroke(canvas, density * 1.1f, core, 0.55f * (1 - spread));
        }

        // The column: a low wide skirt and, when there is something to say, a tall centre.
        for (int i = 0; i < STREAKS; i++) {
            float[] s = streaks[i];
            float from = Math.abs(s[0]);
            float shape = 0.24f * (float) Math.exp(-2f * from) + 0.76f * (float) Math.exp(-9f * from * from);
            float flicker = 0.5f + 0.5f * (float) (Math.sin(phase * (2.5f + 4f * s[2]) + s[3])
                * Math.sin(phase * (1.1f + 2f * s[1]) + s[3] * 2.7f));
            float goal = tall * shape * (0.07f + 0.93f * level) * (0.2f + 0.8f * flicker * flicker + 0.35f * s[1] * s[1])
                + density * 3 * s[2];
            heights[i] += (goal - heights[i]) * (dt == 0 ? 1f : Math.min(1f, dt * 13f));
            float x = cx + s[0] * radius * 0.92f;
            // Each stands a little before or behind the middle of the pool.
            float foot = floor + (s[1] - 0.5f) * radius * 0.14f * (1 - from);
            float thick = density * (2.5f + 9f * s[2] * s[2]);
            draw(canvas, streak, x, foot - heights[i], thick * 2.2f, foot, body, 0.26f + 0.24f * flicker);
            if (i % 3 == 0) draw(canvas, streak, x, foot - heights[i] * 0.92f, thick * 0.6f, foot, core, 0.2f + 0.5f * flicker);
            // Drops of light thrown off the tops.
            if (i % 7 == 0) {
                float rise = (phase * (0.35f + 0.4f * s[2]) + s[1]) % 1f;
                float y = foot - heights[i] * (0.6f + 0.7f * rise);
                float dot = density * (3 + 5 * s[2]);
                draw(canvas, blob, x, y - dot, dot, y + dot, core, (0.25f + 0.75f * level) * (1 - rise));
            }
        }
        draw(canvas, blob, cx, floor - h * 0.02f, radius * (0.7f + 0.5f * level), floor + h * 0.02f, core, 0.2f + 0.3f * level);

        if (moving) postInvalidateOnAnimation();
        else postInvalidateDelayed(250);
    }

    // Arcs of light across the back, with a slack wave hanging under each.
    private void room(Canvas canvas, int w, int h) {
        for (int i = 0; i < 3; i++) {
            float y = h * (0.40f + 0.085f * i), sag = h * (0.026f - 0.006f * i);
            path.reset();
            path.moveTo(-w * 0.02f, y - sag);
            path.quadTo(w * 0.24f, y + sag * 0.45f, w * 0.49f, y + sag * 0.5f);
            path.moveTo(w * 0.51f, y + sag * 0.5f);
            path.quadTo(w * 0.76f, y + sag * 0.45f, w * 1.02f, y - sag);
            stroke(canvas, density * 6, body, 0.10f);
            stroke(canvas, density * 1.3f, core, 0.28f - 0.06f * i);
            path.reset();
            for (int p = 0; p <= POINTS; p++) {
                float x = p / (float) POINTS, edge = 2 * x - 1;
                float wave = (float) Math.sin(x * (17 - 2 * i) + phase * (0.5f + 0.2f * i) + i * 2) * (float) Math.sin(x * 5 + i);
                float py = y + h * 0.04f - sag * edge * edge + wave * h * (0.005f + 0.006f * level);
                if (p == 0) path.moveTo(0, py); else path.lineTo(w * x, py);
            }
            stroke(canvas, density, core, 0.13f);
        }
    }
}
