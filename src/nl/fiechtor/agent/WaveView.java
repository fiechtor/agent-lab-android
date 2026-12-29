package nl.fiechtor.agent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import java.util.Random;

// The full voice screen's background: translucent ribbons and drifting sparks, after the
// PS3 home screen. They swell and speed up with whatever is being heard or said.
final class WaveView extends View {
    private static final int RIBBONS = 5, SPARKS = 70, POINTS = 48;
    private final HologramView.Source source;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), edge = new Paint(Paint.ANTI_ALIAS_FLAG),
        spark = new Paint(Paint.ANTI_ALIAS_FLAG), back = new Paint();
    private final Path ribbon = new Path(), crest = new Path();
    private final float[][] sparks = new float[SPARKS][4];
    private final float[] top = new float[POINTS + 1], bottom = new float[POINTS + 1];
    private final float density;
    // Where the ribbons run, as a share of the height.
    private final float middle;
    private LinearGradient fade, glow;
    private int shaded, tint, width, height;
    private float level, phase;
    private long last;

    WaveView(Context context, HologramView.Source source, float middle) {
        super(context);
        this.source = source;
        this.middle = middle;
        density = context.getResources().getDisplayMetrics().density;
        edge.setStyle(Paint.Style.STROKE);
        edge.setStrokeWidth(density);
        Random random = new Random(3);
        for (float[] s : sparks) for (int i = 0; i < s.length; i++) s[i] = random.nextFloat();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private static int alpha(int color, int alpha) { return (color & 0xffffff) | (alpha << 24); }

    private static int mix(int from, int to, float t) {
        int out = 0;
        for (int shift = 0; shift <= 24; shift += 8) {
            int a = (from >>> shift) & 0xff, b = (to >>> shift) & 0xff;
            // Rounded away from the start, so that the target is reached.
            int d = b - a;
            out |= (a + (d > 0 ? (int) Math.ceil(d * t) : (int) Math.floor(d * t))) << shift;
        }
        return out;
    }

    @Override protected void onDraw(Canvas canvas) {
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        // With animations off in the phone's settings the waves stand still.
        boolean moving = android.os.Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        long now = SystemClock.uptimeMillis();
        float dt = last == 0 ? 0 : Math.min(0.05f, (now - last) / 1000f);
        last = now;

        float target = Math.max(0f, Math.min(1f, source.level()));
        // Quick to rise with a syllable, slow to settle.
        level += (target - level) * Math.min(1f, dt * (target > level ? 18f : 5f));
        if (moving) phase += dt * (0.55f + 2.2f * level);
        tint = tint == 0 ? source.tint() : mix(tint, source.tint(), Math.min(1f, dt * 6f));

        if (tint != shaded || w != width || h != height) {
            shaded = tint; width = w; height = h;
            fade = new LinearGradient(0, 0, w, 0, new int[]{alpha(tint, 0x20), tint, alpha(tint, 0x20)},
                null, Shader.TileMode.CLAMP);
            glow = new LinearGradient(0, 0, 0, h, new int[]{alpha(tint, 0), alpha(tint, 0x26), alpha(tint, 0)},
                new float[]{0.2f, 0.62f, 1f}, Shader.TileMode.CLAMP);
            fill.setShader(fade);
            edge.setShader(fade);
            back.setShader(glow);
        }
        canvas.drawRect(0, 0, w, h, back);

        float centre = h * middle;
        float swing = h * (0.035f + 0.13f * level);
        for (int r = 0; r < RIBBONS; r++) {
            float offset = r * 1.35f, depth = 1f - r * 0.13f;
            for (int i = 0; i <= POINTS; i++) {
                float x = i / (float) POINTS;
                float y = centre + swing * depth * (float) (0.65 * Math.sin(x * (3.6 + r * 0.5) + phase * (1 + r * 0.17) + offset)
                    + 0.35 * Math.sin(x * (8.1 - r * 0.6) - phase * 1.4 + offset * 2));
                float thick = h * (0.008f + 0.05f * depth * (0.5f + 0.5f * (float) Math.sin(x * 4.3 + phase * 0.7 + offset * 1.7)))
                    * (1f + level);
                top[i] = y - thick / 2;
                bottom[i] = y + thick / 2;
            }
            ribbon.reset();
            crest.reset();
            ribbon.moveTo(0, top[0]);
            crest.moveTo(0, top[0]);
            for (int i = 1; i <= POINTS; i++) {
                float x = w * i / (float) POINTS;
                ribbon.lineTo(x, top[i]);
                crest.lineTo(x, top[i]);
            }
            for (int i = POINTS; i >= 0; i--) ribbon.lineTo(w * i / (float) POINTS, bottom[i]);
            ribbon.close();
            fill.setAlpha(0x16 + (int) (0x1c * level));
            canvas.drawPath(ribbon, fill);
            edge.setAlpha(0x38 + (int) (0x60 * level * depth));
            canvas.drawPath(crest, edge);
        }

        for (float[] s : sparks) {
            float x = (s[0] + phase * (0.006f + 0.02f * s[2])) % 1f;
            float y = centre + (s[1] - 0.5f) * h * (0.22f + 0.2f * level)
                + swing * 0.6f * (float) Math.sin(x * 5 + phase + s[3] * 6);
            float twinkle = 0.5f + 0.5f * (float) Math.sin(phase * (2 + 3 * s[3]) + s[2] * 20);
            spark.setColor(alpha(tint, (int) ((0x28 + 0x90 * level) * twinkle)));
            canvas.drawCircle(x * w, y, density * (0.6f + 1.4f * s[2]), spark);
        }
        if (moving) postInvalidateOnAnimation();
        else postInvalidateDelayed(250);
    }
}
