package com.denny.music;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.View;
import android.view.animation.LinearInterpolator;

/**
 * WaveBeat opening animation (Denny, 2026-12-16): colourful
 * gradient like the app icon, the icon pops in with a bounce,
 * the "WaveBeat" name rises letter by letter, equalizer bars
 * dance underneath, confetti sparkles, then everything fades
 * into Beranda. Tap to skip. ~2.2 seconds.
 */
public class SplashView extends View {

    private static final long DURATION_MS = 2600;
    private static final String NAME = "WaveBeat";
    private static final int[] BAR_COLORS = {
            0xFFFFEB00, 0xFF50DCFF, 0xFF78FFAA, 0xFFFFFFFF,
            0xFF78FFAA, 0xFF50DCFF, 0xFFFFEB00};

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Bitmap icon;
    private float progress = 0f;
    private ValueAnimator animator;
    private Runnable onDone;
    private boolean finished = false;
    private LinearGradient gradient;
    private int gradW = 0, gradH = 0;

    public SplashView(Context ctx) {
        super(ctx);
        setClickable(true);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        Bitmap bmp = null;
        try {
            bmp = BitmapFactory.decodeResource(getResources(),
                    R.mipmap.ic_launcher);
        } catch (Throwable ignored) {}
        icon = bmp;
        setOnClickListener(v -> finish());
    }

    public void start(Runnable onDone) {
        this.onDone = onDone;
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(DURATION_MS);
        animator.setInterpolator(new LinearInterpolator());
        animator.addUpdateListener(a -> {
            progress = (Float) a.getAnimatedValue();
            invalidate();
            if (progress >= 1f) finish();
        });
        animator.start();
    }

    private void finish() {
        if (finished) return;
        finished = true;
        if (animator != null) animator.cancel();
        if (onDone != null) onDone.run();
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    /** Segment progress: 0 before start, 1 after end. */
    private float seg(float start, float end) {
        return clamp01((progress - start) / (end - start));
    }

    private static float easeOutBack(float t) {
        float c = 1.70158f;
        float u = t - 1f;
        return 1f + (c + 1f) * u * u * u + c * u * u;
    }

    private static float easeOutCubic(float t) {
        float u = 1f - t;
        return 1f - u * u * u;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w == 0 || h == 0) return;
        // Long, eased crossfade into Beranda (Denny asked for a
        // smooth, non-choppy handover like DJ Emps): the whole
        // splash lifts, scales slightly and fades over ~0.8s
        // while the home content scales up underneath.
        float exit = seg(0.70f, 1f);
        float exitE = exit * exit * (3f - 2f * exit);
        float fadeOut = 1f - exitE;
        int layerAlpha = (int) (255 * fadeOut);
        int save = canvas.saveLayerAlpha(0, 0, w, h, layerAlpha);

        // Gradient background, same family as the icon (cached:
        // rebuilding the shader every frame can drop frames).
        if (gradient == null || gradW != w || gradH != h) {
            gradient = new LinearGradient(0, 0, w, h,
                    new int[]{0xFFFF8A00, 0xFFEC4899, 0xFF7C3AED},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
            gradW = w; gradH = h;
        }
        paint.setShader(gradient);
        canvas.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        float cx = w / 2f;
        float iconSize = Math.min(w, h) * 0.34f;
        float iconCy = h * 0.40f;

        canvas.save();
        float lift = exitE * Ui.dp(getContext(), 46);
        float zoom = 1f + exitE * 0.06f;
        canvas.scale(zoom, zoom, cx, h / 2f);
        canvas.translate(0, -lift);
        drawConfetti(canvas, w, h);
        drawIcon(canvas, cx, iconCy, iconSize);
        drawName(canvas, cx, iconCy + iconSize * 0.72f);
        drawBars(canvas, cx, iconCy + iconSize * 0.72f + Ui.dp(getContext(), 54));
        canvas.restore();

        canvas.restoreToCount(save);
    }

    private void drawConfetti(Canvas canvas, int w, int h) {
        float in = seg(0.05f, 0.35f);
        if (in <= 0f) return;
        // Fixed pseudo-random confetti so it does not jitter.
        long seed = 1234567L;
        int[] colors = {0xFFFFEB00, 0xFF50DCFF, 0xFF78FFAA,
                0xFFFFFFFF, 0xFFFFAA3C};
        for (int i = 0; i < 42; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            float x = ((seed >>> 33) % 1000) / 1000f * w;
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            float y = ((seed >>> 33) % 1000) / 1000f * h;
            float r = Ui.dp(getContext(), 3 + (i % 4) * 1.6f);
            float twinkle = 0.55f + 0.45f * (float) Math.sin(
                    progress * Math.PI * 6 + i * 1.7);
            paint.setColor(colors[i % colors.length]);
            paint.setAlpha((int) (220 * in * twinkle));
            canvas.drawCircle(x, y, r, paint);
        }
        paint.setAlpha(255);
    }

    private void drawIcon(Canvas canvas, float cx, float cy, float size) {
        float t = seg(0.02f, 0.34f);
        if (t <= 0f || icon == null) return;
        float scale = Math.max(0f, easeOutBack(t));
        // Gentle breathing after landing.
        if (t >= 1f) {
            scale = 1f + 0.025f * (float) Math.sin(progress * Math.PI * 5);
        }
        float s = size * scale;
        float rise = (1f - easeOutCubic(t)) * Ui.dp(getContext(), 36);
        // Soft shadow.
        paint.setColor(0x55000000);
        canvas.drawRoundRect(new RectF(cx - s / 2f, cy - s / 2f + rise
                        + Ui.dp(getContext(), 10),
                cx + s / 2f, cy + s / 2f + rise + Ui.dp(getContext(), 10)),
                s * 0.22f, s * 0.22f, paint);
        paint.setAlpha((int) (255 * clamp01(t * 1.6f)));
        canvas.drawBitmap(icon, null,
                new RectF(cx - s / 2f, cy - s / 2f + rise,
                        cx + s / 2f, cy + s / 2f + rise), paint);
        paint.setAlpha(255);
    }

    private void drawName(Canvas canvas, float cx, float baseline) {
        paint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
        paint.setTextSize(Ui.dp(getContext(), 46));
        float total = paint.measureText(NAME);
        float x = cx - total / 2f;
        for (int i = 0; i < NAME.length(); i++) {
            String ch = NAME.substring(i, i + 1);
            float cw = paint.measureText(ch);
            float start = 0.26f + i * 0.045f;
            float t = seg(start, start + 0.22f);
            if (t > 0f) {
                float e = easeOutBack(t);
                float dy = (1f - e) * Ui.dp(getContext(), 34);
                // WaveBeat: "Wave" white, "Beat" yellow.
                paint.setColor(i < 4 ? Color.WHITE : 0xFFFFEB00);
                paint.setAlpha((int) (255 * clamp01(t * 1.8f)));
                canvas.save();
                float scale = 0.6f + 0.4f * e;
                canvas.scale(scale, scale, x + cw / 2f, baseline);
                canvas.drawText(ch, x, baseline + dy, paint);
                canvas.restore();
            }
            x += cw;
        }
        paint.setAlpha(255);
    }

    private void drawBars(Canvas canvas, float cx, float cy) {
        float in = seg(0.55f, 0.75f);
        if (in <= 0f) return;
        int n = BAR_COLORS.length;
        float barW = Ui.dp(getContext(), 9);
        float gap = Ui.dp(getContext(), 9);
        float totalW = n * barW + (n - 1) * gap;
        float x = cx - totalW / 2f;
        for (int i = 0; i < n; i++) {
            float dance = 0.45f + 0.55f * Math.abs((float) Math.sin(
                    progress * Math.PI * 7 + i * 0.9));
            float bh = Ui.dp(getContext(), 44) * dance * in;
            paint.setColor(BAR_COLORS[i]);
            paint.setAlpha((int) (255 * in));
            canvas.drawRoundRect(new RectF(x, cy - bh / 2f, x + barW,
                    cy + bh / 2f), barW / 2f, barW / 2f, paint);
            x += barW + gap;
        }
        paint.setAlpha(255);
    }
}
