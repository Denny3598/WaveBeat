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
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

/**
 * Shared bitmap loading for the native UI: bounded download size,
 * downsampling by max dimension, byte-bounded LRU cache, and every
 * failure (including OOM) degrades to "no image" instead of a crash.
 */
public final class Img {

    public interface Callback { void onBitmap(Bitmap bmp); }

    private static final ExecutorService IO = Executors.newFixedThreadPool(6, r -> {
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
    /** Unduhan sama yang sedang jalan: callback menunggu
     *  hasil yang sama, bukan mengunduh dobel (cover yang
     *  sama muncul di banyak rak sekaligus). */
    private static final Map<String, List<Callback>> IN_FLIGHT =
            new ConcurrentHashMap<>();
    /** Kegagalan URL diingat sebentar (mega3): rebind rak
     *  tidak mengunduh ulang cover gagal tiap gambar ulang,
     *  tapi kegagalan jaringan tidak dikunci selamanya. */
    private static final Map<String, Long> NEGATIVE =
            new ConcurrentHashMap<>();
    private static final long NEGATIVE_MS = 5L * 60 * 1000;
    /** Cache disk cover (A1): cold start tidak mengunduh
     *  ulang ratusan cover; dibatasi byte, ikut Hapus cache
     *  lewat Downloads.clearCache (cacheDir/img). */
    private static volatile Context appCtx;
    private static final long DISK_MAX_BYTES = 48L * 1024 * 1024;
    public static void init(Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
    }
    public static void clearMemoryCache() {
        synchronized (CACHE) { CACHE.clear(); cacheBytes = 0; }
        NEGATIVE.clear();
    }
    private static String cacheKey(String url, int targetPx) {
        int bucket = targetPx <= 160 ? 160 : targetPx <= 320 ? 320
                : targetPx <= 640 ? 640 : 1280;
        return bucket + "|" + url;
    }

    private Img() {}

    public static String thumb(String url, int size) {
        if (url == null || url.isEmpty()) return "";
        // H13: pola ukuran hanya di parameter ukuran yang
        // dikenal (=w..-h.. di akhir/sebelum -/&), bukan di
        // tengah signature/token URL.
        return url.replaceAll("=w\\d+-h\\d+(?=$|[-&?])",
                        "=w" + size + "-h" + size)
                .replaceAll("/w\\d+-h\\d+(?=-)",
                        "/w" + size + "-h" + size);
    }

    /** Load into an ImageView; stale results for a reused view are dropped. */
    public static void load(final ImageView view, String url, int targetPx) {
        if (view == null) return;
        final String u = thumb(url, targetPx);
        Object oldTag = view.getTag();
        view.setTag(u);
        if (u.isEmpty()) {
            view.setImageBitmap(null);
            return;
        }
        // Cache hit langsung dipasang sinkron: tidak ada kedip
        // kosong satu frame saat halaman digambar ulang.
        synchronized (CACHE) {
            Bitmap hit = CACHE.get(cacheKey(u, targetPx));
            if (hit == null) hit = CACHE.get(u);
            if (hit != null && !hit.isRecycled()
                    && Math.max(hit.getWidth(), hit.getHeight())
                            >= Math.min(targetPx, 320)) {
                view.setImageBitmap(hit);
                return;
            }
        }
        // G5: cover lagu lama tidak tertinggal selagi cover
        // baru dimuat/gagal; hanya kosongkan bila URL ganti.
        if (oldTag != null && !u.equals(oldTag)) {
            view.setImageBitmap(null);
        }
        load(u, targetPx, bmp -> {
            if (bmp != null && u.equals(view.getTag())) view.setImageBitmap(bmp);
        });
    }

    /** Cache hit sinkron tanpa unduh (cover pemutar yang
     *  sudah ada harus tampil sebelum morph buka). */
    public static Bitmap peek(String url) {
        if (url == null || url.isEmpty()) return null;
        synchronized (CACHE) {
            Bitmap best = null;
            for (Map.Entry<String, Bitmap> e : CACHE.entrySet()) {
                String k = e.getKey();
                if (k.equals(url) || k.endsWith("|" + url)) {
                    Bitmap b = e.getValue();
                    if (b != null && !b.isRecycled() && (best == null
                            || b.getWidth() > best.getWidth())) best = b;
                }
            }
            return best;
        }
    }

    /** Cache memori/disk sinkron tanpa jaringan: hero
     *  artis terbaru harus sudah tampil pada frame
     *  pertama, bukan menunggu callback async lalu
     *  latar putih/foto thumbnail lama buram dulu.
     *  Hanya file disk yang sudah ada yang didekode. */
    public static Bitmap peekDisk(String url, int targetPx) {
        if (url == null || url.isEmpty()) return null;
        Bitmap hit = peek(url);
        if (hit == null) hit = peek(thumb(url, targetPx));
        if (hit != null && !hit.isRecycled()
                && Math.max(hit.getWidth(), hit.getHeight())
                        >= Math.min(targetPx, 320)) {
            return hit;
        }
        String[] candidates = {thumb(url, targetPx), url};
        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            byte[] bytes = readDisk(diskFile(candidate, targetPx));
            if (bytes == null) continue;
            try {
                BitmapFactory.Options bounds =
                        new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.length, bounds);
                int maxDim = Math.max(
                        bounds.outWidth, bounds.outHeight);
                if (maxDim <= 0) continue;
                int sample = 1;
                while (maxDim / (sample * 2)
                        >= Math.max(48, targetPx)) {
                    sample *= 2;
                }
                BitmapFactory.Options opts =
                        new BitmapFactory.Options();
                opts.inSampleSize = sample;
                Bitmap bmp = BitmapFactory.decodeByteArray(
                        bytes, 0, bytes.length, opts);
                bmp = applyExifOrientation(bytes, bmp);
                if (bmp != null && !bmp.isRecycled()) {
                    putCache(cacheKey(candidate, targetPx), bmp);
                    return bmp;
                }
            } catch (Throwable ignored) {}
        }
        return hit != null && !hit.isRecycled() ? hit : null;
    }

    /** Muat melewati negative cache: untuk hero yang
     *  gagal saat jaringan bermasalah lalu halaman
     *  akhirnya tampil; kegagalan lama tidak boleh
     *  menahan latar dinamis ber menit-menit. */
    public static void loadFresh(String url, int targetPx,
                                 Callback cb) {
        if (url != null && !url.isEmpty()) {
            NEGATIVE.remove(cacheKey(url, targetPx));
        }
        load(url, targetPx, cb);
    }

    public static void load(final String url, final int targetPx,
                            final Callback cb) {
        if (url == null || url.isEmpty() || cb == null) {
            if (cb != null) MAIN.post(() -> safe(cb, null));
            return;
        }
        final String key = cacheKey(url, targetPx);
        synchronized (CACHE) {
            Bitmap hit = CACHE.get(key);
            if (hit != null && !hit.isRecycled()) {
                MAIN.post(() -> safe(cb, hit));
                return;
            }
        }
        Long negAt = NEGATIVE.get(key);
        if (negAt != null && System.currentTimeMillis() - negAt
                < NEGATIVE_MS) {
            MAIN.post(() -> safe(cb, null));
            return;
        }
        synchronized (IN_FLIGHT) {
            List<Callback> waiters = IN_FLIGHT.get(key);
            if (waiters != null) {
                waiters.add(cb);
                return;
            }
            List<Callback> first = new ArrayList<>();
            first.add(cb);
            IN_FLIGHT.put(key, first);
        }
        IO.execute(() -> {
            Bitmap bmp = null;
            try {
                bmp = download(url, targetPx);
            } catch (Throwable ignored) {}
            if (bmp != null) { putCache(key, bmp); NEGATIVE.remove(key); }
            else NEGATIVE.put(key, System.currentTimeMillis());
            final Bitmap out = bmp;
            List<Callback> waiters;
            synchronized (IN_FLIGHT) {
                waiters = IN_FLIGHT.remove(key);
            }
            if (waiters != null) {
                for (Callback w : waiters) {
                    MAIN.post(() -> safe(w, out));
                }
            }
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

    private static File diskFile(String url, int targetPx) {
        Context ctx = appCtx;
        if (ctx == null) return null;
        try {
            java.security.MessageDigest d =
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] h = d.digest(cacheKey(url, targetPx)
                    .getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16; i++)
                sb.append(String.format(java.util.Locale.US,
                        "%02x", h[i]));
            File dir = new File(ctx.getCacheDir(), "img");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            return new File(dir, sb.toString() + ".bin");
        } catch (Throwable t) { return null; }
    }
    private static byte[] readDisk(File f) {
        if (f == null || !f.isFile() || f.length() <= 0
                || f.length() > MAX_BYTES) return null;
        try (InputStream in = new FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            //noinspection ResultOfMethodCallIgnored
            f.setLastModified(System.currentTimeMillis());
            return out.toByteArray();
        } catch (Throwable t) { return null; }
    }
    private static void writeDisk(File f, byte[] bytes) {
        if (f == null || bytes == null) return;
        try {
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes); out.flush();
                try { out.getFD().sync(); } catch (Throwable ignored) {}
            }
            if (f.exists()) f.delete();
            if (!tmp.renameTo(f)) tmp.delete();
            // Prune LRU byte.
            File[] fs = f.getParentFile().listFiles();
            if (fs != null) {
                long total = 0;
                for (File x : fs) total += x.length();
                java.util.Arrays.sort(fs, (a, b) ->
                        Long.compare(a.lastModified(), b.lastModified()));
                for (File x : fs) {
                    if (total <= DISK_MAX_BYTES) break;
                    if (x.equals(f)) continue;
                    long len = x.length();
                    if (x.delete()) total -= len;
                }
            }
        } catch (Throwable ignored) {}
    }
    private static Bitmap download(String url, int targetPx) {
        HttpURLConnection c = null;
        boolean ok = false;
        try {
            File disk = diskFile(url, targetPx);
            byte[] bytes = readDisk(disk);
            if (bytes == null) {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(9000);
            c.setRequestProperty("User-Agent", "MusicDenny/1.0");
            int code = c.getResponseCode();
            if (code != 200) return null;
            long deadline = System.currentTimeMillis() + 20000;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    if (System.currentTimeMillis() > deadline)
                        return null; // slow-drip F29
                    total += n;
                    if (total > MAX_BYTES) return null;
                    out.write(buf, 0, n);
                }
                bytes = out.toByteArray();
            }
            writeDisk(disk, bytes);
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
            Bitmap bmp = BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.length, opts);
            bmp = applyExifOrientation(bytes, bmp);
            // Stream sudah dibaca habis + ditutup: koneksi
            // dibiarkan hidup untuk dipakai ulang (keep-alive),
            // disconnect hanya saat gagal/terlalu besar.
            ok = bmp != null;
            return bmp;
        } catch (Throwable t) {
            return null;
        } finally {
            if (!ok && c != null) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * Cover diam halaman Album/EP/Single saja (Denny):
     * cover tetap utuh sampai 92% tingginya (tulisan di
     * bawah cover seperti DEADLINE di ~82-94% hero sudah
     * lewat), lalu cover itu sendiri meleleh
     * smootherstep di 8% terbawah. Cover bergerak
     * memakai melt 92% yang sama lewat overlay hero.
     * Latar belakang tidak naik menutupi separuh cover
     * dan tulisan di cover tidak tenggelam; tanpa
     * penggelapan buatan dan tanpa garis keras. Fade
     * pemutar/artis/cover bergerak tidak memakai ini.
     */
    public static Bitmap fadeBottomAlbumStill(Bitmap src) {
        if (src == null || src.isRecycled()) return src;
        try {
            int w = src.getWidth(), h = src.getHeight();
            Bitmap out = Bitmap.createBitmap(w, h,
                    Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            c.drawBitmap(src, 0, 0, null);
            Paint p = new Paint();
            p.setXfermode(new PorterDuffXfermode(
                    PorterDuff.Mode.DST_IN));
            int n = 19;
            int[] cols = new int[n];
            float[] stops = new float[n];
            float fadeStart = 0.92f;
            for (int i = 0; i < n; i++) {
                float y = i / (float) (n - 1);
                stops[i] = y;
                float a;
                if (y <= fadeStart) a = 1f;
                else if (y >= 1f) a = 0f;
                else {
                    float t = (y - fadeStart) / (1f - fadeStart);
                    a = 1f - t * t * t
                            * (t * (t * 6f - 15f) + 10f);
                }
                cols[i] = Color.argb(
                        Math.round(a * 255f), 0, 0, 0);
            }
            p.setShader(new LinearGradient(0, 0, 0, h,
                    cols, stops, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            return out;
        } catch (Throwable t) {
            return src;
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
        return blurBg(src, seamFraction, 1.08f, 0.97f);
    }

    /** saturation/dim: halaman detail album/playlist/
     *  podcast memakai saturasi lebih tinggi tanpa dim
     *  (mock v1.27.5) supaya warna cover rame tetap hidup
     *  sesudah blur merata-ratakan warnanya. */
    public static Bitmap blurBg(Bitmap src, float seamFraction,
                                float saturation, float dimScale) {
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
            // v1.8.1 ROOT bergaris: seam bake lama mengisi
            // semua baris di atas seam dengan SATU baris bawah
            // cover per kolom (botPx[ix] konstan vertikal) =
            // garis-garis vertikal di latar lirik/antrean dan
            // di bawah hero album/artis/subscribe/podcast.
            // BitChord menaruh backdrop MULAI di seam (di atas
            // seam tertutup cover); backdrop kita full-screen
            // dan terekspos saat cover menyusut/hero selesai.
            // Sekarang backdrop = blur halus apa adanya;
            // penyatuan tepi dari fade alpha cover 42% +
            // overlay backdropMelt (bitmap yang sama persis)
            // untuk cover bergerak.
            Bitmap seamed = blurred;
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Paint p = new Paint();
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(saturation);
            android.graphics.ColorMatrix dim = new android.graphics.ColorMatrix(
                    new float[]{dimScale, 0, 0, 0, 0, 0, dimScale, 0, 0, 0,
                            0, 0, dimScale, 0, 0, 0, 0, 0, 1f, 0});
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
                int r = 0, g = 0, b = 0, a = 0, n = 0;
                for (int k = -radius; k <= radius; k++) {
                    int xx = Math.max(0, Math.min(w - 1, x + k));
                    int c = px[row + xx];
                    int ca = Color.alpha(c);
                    // Premultiplied: transparan tidak jadi hitam.
                    r += Color.red(c) * ca / 255;
                    g += Color.green(c) * ca / 255;
                    b += Color.blue(c) * ca / 255;
                    a += ca; n++;
                }
                tmp[row + x] = a == 0 ? Color.TRANSPARENT
                        : Color.argb(a / n,
                                Math.min(255, r * 255 / Math.max(1, a)),
                                Math.min(255, g * 255 / Math.max(1, a)),
                                Math.min(255, b * 255 / Math.max(1, a)));
            }
        }
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int r = 0, g = 0, b = 0, a = 0, n = 0;
                for (int k = -radius; k <= radius; k++) {
                    int yy = Math.max(0, Math.min(h - 1, y + k));
                    int c = tmp[yy * w + x];
                    int ca = Color.alpha(c);
                    r += Color.red(c) * ca / 255;
                    g += Color.green(c) * ca / 255;
                    b += Color.blue(c) * ca / 255;
                    a += ca; n++;
                }
                out[y * w + x] = a == 0 ? Color.TRANSPARENT
                        : Color.argb(a / n,
                                Math.min(255, r * 255 / Math.max(1, a)),
                                Math.min(255, g * 255 / Math.max(1, a)),
                                Math.min(255, b * 255 / Math.max(1, a)));
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(out, 0, w, 0, 0, w, h);
        return bmp;
    }

    /** Orientasi EXIF JPEG (mega): foto miring diputar/
     *  dicerminkan sesuai tag, bukan tampil apa adanya. */
    private static Bitmap applyExifOrientation(byte[] bytes,
                                               Bitmap bmp) {
        if (bmp == null || bytes == null || bytes.length < 2
                || (bytes[0] & 0xff) != 0xff
                || (bytes[1] & 0xff) != 0xd8) return bmp;
        try {
            ExifInterface ex = new ExifInterface(
                    new ByteArrayInputStream(bytes));
            int o = ex.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            Matrix m = new Matrix();
            switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    m.postRotate(90); break;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    m.postRotate(180); break;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    m.postRotate(270); break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                    m.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                    m.postScale(1, -1); break;
                case ExifInterface.ORIENTATION_TRANSPOSE:
                    m.postRotate(90); m.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_TRANSVERSE:
                    m.postRotate(270); m.postScale(-1, 1); break;
                default: return bmp;
            }
            Bitmap out = Bitmap.createBitmap(bmp, 0, 0,
                    bmp.getWidth(), bmp.getHeight(), m, true);
            if (out != bmp) bmp.recycle();
            return out;
        } catch (Throwable t) { return bmp; }
    }
}
