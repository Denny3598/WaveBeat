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
        return fadeBottom(src, 1f);
    }

    /**
     * v1.5.7 (Denny, pemutar): fade selesai di endFraction
     * tinggi bitmap, bukan selalu di 100%. Di pemutar cover
     * diskala penuh lebar dan bagian bawah bitmap terpotong
     * view (stage lebih pendek dari lebar), jadi fade lama
     * belum transparan saat batas stage -- sisa alpha itu
     * yang terbaca sebagai garis batas horizontal di atas
     * judul. Player mengoper fraksi bitmap yang benar-benar
     * terlihat, fade mencapai transparan tepat di tepi bawah
     * view dan menyatu ke latar blur. Ekor fade juga lebih
     * rendah alphanya (melt lebih panjang/halus). Pemanggil
     * lama (detail, endFraction=1) memakai stop persis lama.
     */
    public static Bitmap fadeBottom(Bitmap src, float endFraction) {
        return fadeBottom(src, endFraction, false);
    }

    /** v1.7.7 (Denny): fade pendek -- solid sampai ~80%,
     *  meleleh hanya di ujung bawah (album + pemutar,
     *  seperti gambar Aladdin terakhir). */
    public static Bitmap fadeBottom(Bitmap src, float endFraction,
                                    boolean shortFade) {
        if (src == null || src.isRecycled()) return src;
        try {
            // v1.4.10 (Denny koreksi): yang pudar HANYA bawah.
            // Kiri/kanan/atas tegas penuh sampai tepi (feather
            // sisi/atas v1.4.2-v1.4.4 dibuang). Pinggiran hitam
            // dihilangkan dengan memotong border tipis cover
            // (2% tiap sisi) lalu diskala penuh, jadi tidak ada
            // garis hitam bawaan gambar di tepi.
            int w = src.getWidth(), h = src.getHeight();
            // v1.8.0: potongan border 2% lama lalu diskala
            // penuh = cover melar 4% horizontal / 2% vertikal,
            // tidak 1:1 utuh. Sekarang bitmap digambar apa
            // adanya tanpa crop/stretch; hanya alpha bawah
            // yang difade.
            Bitmap out = Bitmap.createBitmap(w, h,
                    Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawBitmap(src, 0, 0, null);
            Paint p = new Paint();
            p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            float end = Math.max(0.4f, Math.min(1f, endFraction));
            if (shortFade) {
                // v1.7.8 (Denny, seperti BitChord): fade panjang
                // 42% bawah cover, kurva smootherstep 17 stop --
                // kemiringan nol di kedua ujung, tidak ada garis
                // di titik fade mulai/selesai. Fade pendek 20%
                // v1.7.7 terbaca dipotong, kurang menyatu.
                int n = 19;
                int[] cols = new int[n];
                float[] stops = new float[n];
                float fadeStart = 0.58f * end;
                for (int i = 0; i < n; i++) {
                    float y = i / (float) (n - 1);
                    stops[i] = y;
                    float a;
                    if (y <= fadeStart) a = 1f;
                    else if (y >= end) a = 0f;
                    else {
                        float t = (y - fadeStart) / (end - fadeStart);
                        a = 1f - t * t * t * (t * (t * 6f - 15f) + 10f);
                    }
                    cols[i] = Color.argb(Math.round(a * 255f), 0, 0, 0);
                }
                p.setShader(new LinearGradient(0, 0, 0, h, cols, stops,
                        Shader.TileMode.CLAMP));
            } else if (end >= 0.999f) {
                // Stop lama persis (halaman detail tidak berubah).
                p.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{Color.BLACK, Color.BLACK, 0xE6000000,
                                0xB3000000, 0x80000000, 0x4D000000,
                                0x26000000, 0x0D000000, Color.TRANSPARENT},
                        new float[]{0f, 0.30f, 0.48f, 0.62f, 0.74f,
                                0.86f, 0.92f, 0.97f, 1f},
                        Shader.TileMode.CLAMP));
            } else {
                // Melt pemutar: solid s.d. ~32% dari end, lalu
                // alpha turun halus (ekor lebih tipis dari stop
                // lama) dan nol tepat di end; di bawah end tetap
                // transparan penuh, tidak ada sisa garis batas.
                p.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{Color.BLACK, Color.BLACK, 0xE6000000,
                                0xB8000000, 0x80000000, 0x4D000000,
                                0x26000000, 0x0D000000,
                                Color.TRANSPARENT, Color.TRANSPARENT},
                        new float[]{0f, 0.32f * end, 0.50f * end,
                                0.64f * end, 0.76f * end, 0.86f * end,
                                0.93f * end, 0.98f * end, end, 1f},
                        Shader.TileMode.CLAMP));
            }
            c.drawRect(0, 0, w, h, p);
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    public static Bitmap blurBg(Bitmap src) {
        return blurBg(src, 0.46f);
    }

    /** Small blurred version for dynamic backgrounds; call off-main.
     *  v1.7.9 seam ala BitChord: backdrop dibake per baris
     *  layar, warna di tepi bawah cover (seamFraction tinggi
     *  layar) = baris bawah cover apa adanya, di bawahnya
     *  cover dicerminkan. v1.7.8 menaruh baris itu di dasar
     *  bitmap = dasar layar, tidak menyatu di tepi cover. */
    public static Bitmap blurBg(Bitmap src, float seamFraction) {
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
            float seam = Math.max(0.15f, Math.min(0.8f, seamFraction));
            float r = Math.min(0.9f, seam);
            int[] srcPx = new int[size * size];
            blurred.getPixels(srcPx, 0, size, 0, 0, size, size);
            int[] botPx = new int[size];
            small.getPixels(botPx, 0, size, 0, size - 1, size, 1);
            int[] outPx = new int[size * size];
            for (int by = 0; by < size; by++) {
                float f = (by / (float) (size - 1) - 0.5f) * 1.18f + 0.5f;
                for (int bx = 0; bx < size; bx++) {
                    // v1.8.0: bitmap backdrop ditampilkan
                    // CENTER_CROP + overscale 1,18, jadi hanya
                    // tengahnya yang terlihat; x layar untuk
                    // piksel bitmap bx = .5+(bx-.5)*1,18/r.
                    // Rumus lama terbalik: tepi seam clamp
                    // streak, warna tidak sejajar cover.
                    float sx = 0.5f + (bx / (float) (size - 1) - 0.5f)
                            * 1.18f / Math.max(0.1f, r);
                    int ix = Math.max(0, Math.min(size - 1,
                            Math.round(sx * (size - 1))));
                    if (f <= seam) {
                        outPx[by * size + bx] = botPx[ix];
                    } else {
                        float coverF = 1f - (f - seam)
                                / Math.max(0.1f, 1f - seam) * 0.85f;
                        int iy = Math.max(0, Math.min(size - 1,
                                Math.round(coverF * (size - 1))));
                        // v1.8.0: blend baris bawah cover ->
                        // blur selama 8% layar di bawah seam,
                        // tidak ada garis diskontinu warna.
                        int bc = srcPx[iy * size + ix];
                        float bt = Math.min(1f,
                                (f - seam) / 0.08f);
                        int tc = botPx[ix];
                        outPx[by * size + bx] = Color.rgb(
                            Math.round(Color.red(tc)
                                + (Color.red(bc) - Color.red(tc)) * bt),
                            Math.round(Color.green(tc)
                                + (Color.green(bc) - Color.green(tc)) * bt),
                            Math.round(Color.blue(tc)
                                + (Color.blue(bc) - Color.blue(tc)) * bt));
                    }
                }
            }
            Bitmap seamed = Bitmap.createBitmap(size, size,
                    Bitmap.Config.ARGB_8888);
            seamed.setPixels(outPx, 0, size, 0, 0, size, size);
            if (small != blurred) small.recycle();
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint();
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(1.08f);
            android.graphics.ColorMatrix dim = new android.graphics.ColorMatrix(
                    new float[]{0.97f, 0, 0, 0, 0, 0, 0.97f, 0, 0, 0,
                            0, 0, 0.97f, 0, 0, 0, 0, 0, 1f, 0});
            cm.postConcat(dim);
            p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
            c.drawBitmap(seamed, 0, 0, p);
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
