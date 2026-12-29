package nl.fiechtor.agent;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;

// The full voice screen's background: a smooth equalizer, after the Algorithm's voice in Silo.
// Rounded bars mirrored about a centre line, tallest in the middle, that swell with whatever is
// being heard or said.
final class EqualizerView extends View {
    // Asked once a frame for how loud it is now (0..1) and the colour of the state.
    interface Source { float level(); int tint(); }

    private static final int BARS = 41;
    private final Source source;
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG), halo = new Paint(Paint.ANTI_ALIAS_FLAG), back = new Paint();
    private final float[] heights = new float[BARS];
    private final float density;
    private LinearGradient glow;
    private int shaded, tint, height;
    private float level, phase;
    private long last;

    EqualizerView(Context context, Source source) {
        super(context);
        this.source = source;
        density = context.getResources().getDisplayMetrics().density;
        bar.setStrokeCap(Paint.Cap.ROUND);
        halo.setStrokeCap(Paint.Cap.ROUND);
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
        // With animations off in the phone's settings the bars stand still.
        boolean moving = android.os.Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled();
        long now = SystemClock.uptimeMillis();
        float dt = last == 0 ? 0 : Math.min(0.05f, (now - last) / 1000f);
        last = now;

        float target = Math.max(0f, Math.min(1f, source.level()));
        // Quick to rise with a syllable, slow to settle.
        level += (target - level) * Math.min(1f, dt * (target > level ? 18f : 6f));
        if (moving) phase += dt * (1.6f + 4f * level);
        tint = tint == 0 ? source.tint() : mix(tint, source.tint(), Math.min(1f, dt * 6f));

        if (tint != shaded || h != height) {
            shaded = tint; height = h;
            glow = new LinearGradient(0, 0, 0, h, new int[]{alpha(tint, 0), alpha(tint, 0x18), alpha(tint, 0)},
                new float[]{0.3f, 0.58f, 0.86f}, Shader.TileMode.CLAMP);
            back.setShader(glow);
        }
        canvas.drawRect(0, 0, w, h, back);

        float centre = h * 0.58f, side = 24 * density, step = (w - 2 * side) / (BARS - 1);
        float thick = Math.min(step * 0.52f, 5 * density);
        bar.setStrokeWidth(thick);
        halo.setStrokeWidth(thick * 2.4f);
        for (int i = 0; i < BARS; i++) {
            float x = i / (float) (BARS - 1), from = 2 * x - 1;
            // A bell across the width, rippled by waves that travel out from the middle.
            float bell = (float) Math.exp(-3.2 * from * from);
            float ripple = 0.58f + 0.27f * (float) Math.sin(Math.abs(from) * 11 - phase * 2.1f)
                + 0.15f * (float) Math.sin(x * 23 + phase * 1.3f);
            float goal = bell * ripple * h * (0.012f + 0.17f * level);
            // Each bar eases towards its goal, which keeps the motion fluid.
            heights[i] += (goal - heights[i]) * (dt == 0 ? 1f : Math.min(1f, dt * 14f));
            float half = heights[i], cx = side + i * step;
            int strength = (int) (0x50 + 0xaf * Math.min(1f, 0.35f + bell * (0.4f + level)));
            halo.setColor(alpha(tint, (int) (0x22 * level * bell) + 0x08));
            canvas.drawLine(cx, centre - half, cx, centre + half, halo);
            bar.setColor(alpha(tint, strength));
            canvas.drawLine(cx, centre - half, cx, centre + half, bar);
        }
        if (moving) postInvalidateOnAnimation();
        else postInvalidateDelayed(250);
    }
}
