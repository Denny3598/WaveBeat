package com.denny.music;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared bitmap loading for the native UI: bounded download size,
 * downsampling by max dimension, byte-bounded LRU cache, and every
 * failure (including OOM) degrades to "no image" instead of a crash.
 */
public final class Img {

    public interface Callback { void onBitmap(Bitmap bmp); }

    private static final ExecutorService IO = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "img-io");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int MAX_BYTES = 3 * 1024 * 1024;
    private static final long CACHE_MAX_BYTES = 24L * 1024 * 1024;
    private static final Map<String, Bitmap> CACHE =
            new LinkedHashMap<>(64, 0.75f, true);
    private static long cacheBytes = 0;

    private Img() {}

    public static String thumb(String url, int size) {
        if (url == null || url.isEmpty()) return "";
        return url.replaceAll("=w\\d+-h\\d+", "=w" + size + "-h" + size)
                .replaceAll("/w\\d+-h\\d+-", "/w" + size + "-h" + size + "-");
    }

    /** Load into an ImageView; stale results for a reused view are dropped. */
    public static void load(final ImageView view, String url, int targetPx) {
        if (view == null) return;
        final String u = thumb(url, targetPx);
        view.setTag(u);
        if (u.isEmpty()) {
            view.setImageBitmap(null);
            return;
        }
        load(u, targetPx, bmp -> {
            if (bmp != null && u.equals(view.getTag())) view.setImageBitmap(bmp);
        });
    }

    public static void load(final String url, final int targetPx,
                            final Callback cb) {
        if (url == null || url.isEmpty() || cb == null) {
            if (cb != null) MAIN.post(() -> safe(cb, null));
            return;
        }
        synchronized (CACHE) {
            Bitmap hit = CACHE.get(url);
            if (hit != null && !hit.isRecycled()) {
                MAIN.post(() -> safe(cb, hit));
                return;
            }
        }
        IO.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = download(url, targetPx);
            } catch (Throwable ignored) {}
            if (bmp != null) putCache(url, bmp);
            final Bitmap out = bmp;
            MAIN.post(() -> safe(cb, out));
        });
    }

    private static void safe(Callback cb, Bitmap bmp) {
        try { cb.onBitmap(bmp); } catch (Throwable ignored) {}
    }

    private static void putCache(String url, Bitmap bmp) {
        synchronized (CACHE) {
            Bitmap old = CACHE.put(url, bmp);
            if (old != null) cacheBytes -= byteCount(old);
            cacheBytes += byteCount(bmp);
            Iterator<Map.Entry<String, Bitmap>> it = CACHE.entrySet().iterator();
            while (cacheBytes > CACHE_MAX_BYTES && it.hasNext()) {
                Map.Entry<String, Bitmap> e = it.next();
                if (e.getValue() == bmp) continue;
                cacheBytes -= byteCount(e.getValue());
                it.remove();
            }
        }
    }

    private static long byteCount(Bitmap b) {
        try { return b.getByteCount(); } catch (Throwable t) { return 0; }
    }

    private static Bitmap download(String url, int targetPx) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(9000);
            c.setRequestProperty("User-Agent", "MusicDenny/1.0");
            byte[] bytes;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > MAX_BYTES) return null;
                    out.write(buf, 0, n);
                }
                bytes = out.toByteArray();
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            if (maxDim <= 0) return null;
            int sample = 1;
            while (maxDim / (sample * 2) >= Math.max(48, targetPx)) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
        }
    }

    /**
     * Bottom alpha fade baked into a copy, null-safe. v1.0.10: long
     * soft melt like Denny's Jamila reference — solid to ~52%, then a
     * gradual multi-stop fade to fully transparent at the bottom edge
     * so the cover dissolves into the blurred dynamic background with
     * no visible boundary line (was 76% -> 99.5%, which still read as
     * a cut edge over a pale background).
     */
    public static Bitmap fadeBottom(Bitmap src) {
        if (src == null || src.isRecycled()) return src;
        try {
            Bitmap out = Bitmap.createBitmap(src.getWidth(), src.getHeight(),
                    Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawBitmap(src, 0, 0, null);
            Paint p = new Paint();
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            p.setShader(new LinearGradient(0, 0, 0, src.getHeight(),
                    // v1.3.0 (Denny): longer, smoother melt so
                    // the cover edge blends into the background
                    // with no visible step (masih kasar).
                    new int[]{Color.BLACK, Color.BLACK, 0xE6000000,
                            0xB3000000, 0x80000000, 0x4D000000,
                            0x26000000, 0x0D000000, Color.TRANSPARENT},
                    new float[]{0f, 0.30f, 0.48f, 0.62f, 0.74f,
                            0.86f, 0.92f, 0.97f, 1f},
                    Shader.TileMode.CLAMP));
            c.drawRect(0, 0, src.getWidth(), src.getHeight(), p);
            // v1.4.4 (Denny): pinggiran hitam masih kelihatan,
            // feather jauh lebih lebar (30% sisi, 26% atas).
            // v1.4.2: pinggiran hitam cover tidak
            // kelihatan — feather kiri/kanan/atas juga,
            // panjang dan multi-stop, supaya semua tepi
            // meleleh ke latar blur.
            Paint e = new Paint();
            e.setXfermode(new PorterDuffXfermode(
                    PorterDuff.Mode.DST_OUT));
            int w = src.getWidth(), h = src.getHeight();
            int[] stops = {0xFF000000, 0xB3000000, 0x66000000,
                    0x26000000, 0x00000000};
            float[] pos = {0f, 0.35f, 0.65f, 0.88f, 1f};
            e.setShader(new LinearGradient(0, 0, w * 0.30f, 0,
                    stops, pos, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w * 0.30f, h, e);
            e.setShader(new LinearGradient(w, 0, w * 0.70f, 0,
                    stops, pos, Shader.TileMode.CLAMP));
            c.drawRect(w * 0.70f, 0, w, h, e);
            e.setShader(new LinearGradient(0, 0, 0, h * 0.26f,
                    stops, pos, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.26f, e);
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    /** Small blurred version for dynamic backgrounds; call off-main. */
    public static Bitmap blurBg(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        try {
            int size = 64;
            int side = Math.min(src.getWidth(), src.getHeight());
            if (side <= 0) return null;
            Bitmap cropped = Bitmap.createBitmap(src,
                    (src.getWidth() - side) / 2, (src.getHeight() - side) / 2,
                    side, side);
            Bitmap small = Bitmap.createScaledBitmap(cropped, size, size, true);
            if (cropped != src && cropped != small) cropped.recycle();
            Bitmap blurred = boxBlur(boxBlur(small, 7), 7);
            if (small != blurred) small.recycle();
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint();
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(1.12f);
            android.graphics.ColorMatrix dim = new android.graphics.ColorMatrix(
                    new float[]{0.94f, 0, 0, 0, 0, 0, 0.94f, 0, 0, 0,
                            0, 0, 0.94f, 0, 0, 0, 0, 0, 1f, 0});
            cm.postConcat(dim);
            p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
            c.drawBitmap(blurred, 0, 0, p);
            if (blurred != out) blurred.recycle();
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap boxBlur(Bitmap src, int radius) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int k = -radius; k <= radius; k++) {
                    int xx = Math.max(0, Math.min(w - 1, x + k));
                    int c = px[row + xx];
                    r += Color.red(c); g += Color.green(c); b += Color.blue(c);
                    n++;
                }
                tmp[row + x] = Color.rgb(r / n, g / n, b / n);
            }
        }
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, n = 0;
                for (int k = -radius; k <= radius; k++) {
                    int yy = Math.max(0, Math.min(h - 1, y + k));
                    int c = tmp[yy * w + x];
                    r += Color.red(c); g += Color.green(c); b += Color.blue(c);
                    n++;
                }
                out[y * w + x] = Color.rgb(r / n, g / n, b / n);
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(out, 0, w, 0, 0, w, h);
        return bmp;
    }
}
