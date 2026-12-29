package com.denny.music;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.graphics.Rect;
import android.os.Build;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;

/**
 * Shared native UI tokens + components (see NATIVE-SPEC-v1.0.9.md).
 * One visual language for every tab: warm white / near-black,
 * accent pink, rounded cards, big titles, glass circles.
 */
public final class Ui {

    private Ui() {}

    public static final int ACCENT = 0xFFFA2D55;

    public static class P {
        public final boolean dark;
        public final int bg, surface, surface2, text, muted, line, glass, dockBg;

        P(boolean dark) {
            this.dark = dark;
            if (dark) {
                bg = 0xFF0B0B0D;
                surface = 0xFF1C1C1E;
                surface2 = 0xFF2A2A2E;
                text = 0xFFF5F5F7;
                muted = 0xFF98989F;
                line = 0x24FFFFFF;
                glass = 0x2EFFFFFF;
                dockBg = 0x592C2C2E; // v1.7.3 liquid glass
            } else {
                bg = 0xFFFFFFFF;
                surface = 0xFFF5F5F7;
                surface2 = 0xFFE9E9EE;
                text = 0xFF1D1D1F;
                muted = 0xFF86868B;
                line = 0x1A000000;
                glass = 0x14FFFFFF;
                dockBg = 0x59FFFFFF; // v1.7.3 liquid glass
            }
        }
    }

    /** Warna ikon bottom bar (Denny, mock Warna-warni):
     *  Beranda pink, Jelajahi oranye, Radio ungu,
     *  Perpus teal, Cari biru. Dipakai Main + Detail +
     *  lingkaran menyusut supaya selalu sama. */
    public static int tabColor(int tab) {
        switch (tab) {
            case 0: return 0xFFFA2D55;
            case 1: return 0xFFFF9500;
            case 2: return 0xFFAF52DE;
            case 3: return 0xFF00B4AA;
            default: return 0xFF007AFF;
        }
    }

    /** Kurangi animasi (Pengaturan > Tampilan): animasi
     *  perpindahan tab/oval/halaman dipersingkat jauh,
     *  tata letak akhir sama persis. Pemutar tidak
     *  diubah geometri/animasi buka-tutupnya. */
    public static boolean reduceAnimations(Context ctx) {
        try {
            return ctx.getSharedPreferences(
                    SettingsActivity.PREFS, Context.MODE_PRIVATE)
                    .getBoolean("reduceAnimations", false);
        } catch (Throwable ignored) { return false; }
    }

    public static long animMs(Context ctx, long normalMs) {
        return reduceAnimations(ctx)
                ? Math.min(normalMs, 60L) : normalMs;
    }

    public static P palette(boolean dark) { return new P(dark); }

    /** Minibar/bottom bar (termasuk menyusut) memakai kaca
     *  frosted yang sama persis dengan tombol atas
     *  (topGlass): isi abu terang 0x8CE6E6E6 + tepi putih
     *  0xE6FFFFFF, bukan gradasi putih pekat lama yang
     *  terbaca abu solid. Isi di belakang tetap tembus
     *  sebagai bayangan lembut di halaman terang maupun
     *  gelap; geometri/posisi bar tidak berubah. */
    public static GradientDrawable liquidGlass(Context ctx, P p,
                                               boolean oval) {
        GradientDrawable bg = new GradientDrawable();
        if (oval) bg.setShape(GradientDrawable.OVAL);
        else bg.setCornerRadius(dp(ctx, 999));
        // Fallback bila snapshot backdrop gagal: susu
        // pekat + tepi terang seperti mock, bukan abu
        // bening yang membuat isi belakang terbaca tajam.
        bg.setColor(p.dark ? 0xD92C2C2E : 0xD9FFFFFF);
        bg.setStroke(Math.max(1, dp(ctx, 1)),
                p.dark ? 0x66FFFFFF : 0xF2FFFFFF);
        return bg;
    }

    // ---- frosted sungguhan: backdrop blur + susu + tepi terang ----
    //
    // Akar masalah screenshot Denny: liquidGlass hanya warna
    // tembus, jadi teks/cover di belakang minibar/bottom bar
    // terbaca tajam menembus kaca. Mock yang benar: isi
    // belakang meleleh blur, permukaan susu terang, tepi
    // putih terang. Views tidak punya backdrop-blur bawaan
    // (RenderEffect memburamkan view itu sendiri, termasuk
    // ikon/teksnya), jadi backdrop di-snapshot dari view
    // konten di belakang bar, diperkecil + di-box-blur,
    // lalu ditutup lapisan susu. Geometri/posisi bar tidak
    // berubah sama sekali: dua lapisan disisipkan di dalam
    // bar, di bawah isi bar yang sudah ada.

    private static class Frosted {
        final View bar;
        final View[] sources;
        final RoundImage backdrop;
        boolean dirty = true;
        long lastAt = 0;
        int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;
        int lastW = -1, lastH = -1;
        long lastScrollSig = Long.MIN_VALUE;

        Frosted(View bar, View[] sources, RoundImage backdrop) {
            this.bar = bar;
            this.sources = sources;
            this.backdrop = backdrop;
        }
    }

    private static final WeakHashMap<View, Frosted> FROSTED =
            new WeakHashMap<>();

    /** Pasang kaca frosted sungguhan ke bar (mini/bottom/
     *  lingkaran menyusut). sources = view konten tepat di
     *  belakang bar, urut bawah ke atas, TIDAK termasuk bar
     *  itu sendiri. Aman dipanggil sekali per bar. */
    public static void installFrosted(View bar, boolean dark,
                                      View... sources) {
        if (!(bar instanceof ViewGroup) || sources == null
                || sources.length == 0) return;
        synchronized (FROSTED) {
            if (FROSTED.containsKey(bar)) return;
        }
        Context ctx = bar.getContext();
        RoundImage backdrop = new RoundImage(ctx, 999);
        backdrop.setScaleType(ImageView.ScaleType.FIT_XY);
        backdrop.setClickable(false);
        backdrop.setFocusable(false);
        backdrop.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        View milky = new View(ctx);
        GradientDrawable milk = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                dark ? new int[]{0xB82C2C2E, 0xA61C1C1E}
                     : new int[]{0xCCFFFFFF, 0xA6FFFFFF});
        milk.setCornerRadius(dp(ctx, 999));
        milk.setStroke(Math.max(1, dp(ctx, 1)),
                dark ? 0x73FFFFFF : 0xF2FFFFFF);
        milky.setBackground(milk);
        milky.setClickable(false);
        milky.setFocusable(false);
        milky.setImportantForAccessibility(
                2);
        ViewGroup group = (ViewGroup) bar;
        group.addView(backdrop, 0, matchParent());
        group.addView(milky, 1, matchParent());
        final Frosted state = new Frosted(bar, sources, backdrop);
        synchronized (FROSTED) { FROSTED.put(bar, state); }
        bar.getViewTreeObserver().addOnPreDrawListener(() -> {
            maybeSnapshotFrosted(state);
            return true;
        });
        bar.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    state.dirty = true;
                });
        bar.post(() -> snapshotFrosted(state));
    }

    /** Tandai backdrop bar kotor (tab/akun/isi berganti). */
    public static void refreshFrosted(View bar) {
        if (bar == null) return;
        Frosted state;
        synchronized (FROSTED) { state = FROSTED.get(bar); }
        if (state == null) return;
        state.dirty = true;
        bar.post(() -> snapshotFrosted(state));
    }

    private static long scrollSig(View[] sources) {
        long sig = 0;
        for (View src : sources) {
            if (src == null) continue;
            sig = sig * 31 + src.getScrollX();
            sig = sig * 31 + src.getScrollY();
            if (src instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) src;
                sig = sig * 31 + g.getChildCount();
                for (int i = 0; i < g.getChildCount(); i++) {
                    View c = g.getChildAt(i);
                    sig = sig * 31 + c.getScrollX();
                    sig = sig * 31 + c.getScrollY();
                    sig = sig * 31 + c.getVisibility();
                }
            }
        }
        return sig;
    }

    private static void maybeSnapshotFrosted(Frosted state) {
        View bar = state.bar;
        if (bar.getVisibility() != View.VISIBLE
                || bar.getWidth() <= 0 || bar.getHeight() <= 0
                || !bar.isShown()) return;
        long now = System.currentTimeMillis();
        if (now - state.lastAt < 40) return;
        int[] loc = new int[2];
        bar.getLocationOnScreen(loc);
        long sig = scrollSig(state.sources);
        boolean moved = loc[0] != state.lastX || loc[1] != state.lastY
                || bar.getWidth() != state.lastW
                || bar.getHeight() != state.lastH
                || sig != state.lastScrollSig;
        // Isi bisa berubah tanpa scroll/layout (cover selesai
        // dimuat): segarkan paling sering ~1x/detik saat ada
        // frame yang digambar, supaya tidak basi selamanya.
        boolean stale = now - state.lastAt > 900;
        if (state.dirty || moved || stale) snapshotFrosted(state);
    }

    private static void snapshotFrosted(Frosted state) {
        View bar = state.bar;
        if (bar.getWidth() <= 0 || bar.getHeight() <= 0) return;
        state.lastAt = System.currentTimeMillis();
        state.dirty = false;
        int[] barLoc = new int[2];
        bar.getLocationOnScreen(barLoc);
        state.lastX = barLoc[0];
        state.lastY = barLoc[1];
        state.lastW = bar.getWidth();
        state.lastH = bar.getHeight();
        state.lastScrollSig = scrollSig(state.sources);
        try {
            float scale = 1f / 6f;
            int w = Math.max(2, Math.round(bar.getWidth() * scale));
            int h = Math.max(2, Math.round(bar.getHeight() * scale));
            Bitmap bmp = Bitmap.createBitmap(w, h,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.scale(scale, scale);
            boolean drew = false;
            for (View src : state.sources) {
                if (src == null || src.getVisibility() != View.VISIBLE
                        || src.getWidth() <= 0) continue;
                int[] srcLoc = new int[2];
                src.getLocationOnScreen(srcLoc);
                int save = canvas.save();
                try {
                    canvas.translate(srcLoc[0] - barLoc[0],
                            srcLoc[1] - barLoc[1]);
                    src.draw(canvas);
                    drew = true;
                } catch (Throwable ignored) {
                    // Mis. TextureView cover bergerak tidak bisa
                    // di-snapshot software: sumber lain tetap
                    // digambar, lapisan susu jadi fallback.
                } finally {
                    canvas.restoreToCount(save);
                }
            }
            if (!drew) return;
            boxBlur(bmp, 3);
            boxBlur(bmp, 3);
            state.backdrop.setImageBitmap(bmp);
        } catch (Throwable ignored) {
            // Fallback: latar liquidGlass susu + lapisan susu
            // tetap tampil, tidak pernah crash karena kaca.
        }
    }

    /** Box blur sederhana di bitmap kecil snapshot. */
    private static void boxBlur(Bitmap bmp, int radius) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 2 || h <= 2 || radius < 1) return;
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                long a = 0, r = 0, g = 0, b = 0;
                int n = 0;
                for (int dx = -radius; dx <= radius; dx++) {
                    int xx = Math.max(0, Math.min(w - 1, x + dx));
                    int c = px[y * w + xx];
                    a += Color.alpha(c);
                    r += Color.red(c);
                    g += Color.green(c);
                    b += Color.blue(c);
                    n++;
                }
                tmp[y * w + x] = Color.argb((int) (a / n),
                        (int) (r / n), (int) (g / n), (int) (b / n));
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                long a = 0, r = 0, g = 0, b = 0;
                int n = 0;
                for (int dy = -radius; dy <= radius; dy++) {
                    int yy = Math.max(0, Math.min(h - 1, y + dy));
                    int c = tmp[yy * w + x];
                    a += Color.alpha(c);
                    r += Color.red(c);
                    g += Color.green(c);
                    b += Color.blue(c);
                    n++;
                }
                px[y * w + x] = Color.argb((int) (a / n),
                        (int) (r / n), (int) (g / n), (int) (b / n));
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    // ---- aksesibilitas bersama ----

    /** Label + keadaan terpilih untuk TalkBack. */
    public static void a11y(View v, String label, Boolean selected) {
        if (v == null) return;
        if (label != null && !label.isEmpty()) {
            v.setContentDescription(label);
        }
        if (selected != null) {
            v.setSelected(selected);
            if (Build.VERSION.SDK_INT >= 30) {
                v.setStateDescription(selected
                        ? "Terpilih" : "Tidak terpilih");
            }
        }
        v.setFocusable(true);
    }

    private static final WeakHashMap<View, Object> TOUCH_GROUPS =
            new WeakHashMap<>();

    /** Perluas area sentuh ke minimal 48dp tanpa mengubah
     *  ukuran visual/geometri (TouchDelegate di induk;
     *  TouchDelegateGroup API 29+ untuk banyak tombol
     *  kecil dalam satu induk). */
    private static final class CompositeTouchDelegate extends TouchDelegate {
        private final java.util.List<TouchDelegate> delegates = new java.util.ArrayList<>();
        CompositeTouchDelegate(View parent) { super(new Rect(), parent); }
        void add(TouchDelegate d) { if (!delegates.contains(d)) delegates.add(d); }
        @Override public boolean onTouchEvent(android.view.MotionEvent e) {
            boolean handled = false;
            for (TouchDelegate d : new java.util.ArrayList<>(delegates)) {
                android.view.MotionEvent copy = android.view.MotionEvent.obtain(e);
                try { handled |= d.onTouchEvent(copy); } finally { copy.recycle(); }
            }
            return handled;
        }
    }

    public static void expandTouch(final View v) {
        if (v == null) return;
        v.post(() -> {
            try {
                View parent = v.getParent() instanceof View
                        ? (View) v.getParent() : null;
                if (parent == null || v.getWidth() <= 0) return;
                int min = dp(v.getContext(), 48);
                int extraX = Math.max(0, (min - v.getWidth()) / 2);
                int extraY = Math.max(0, (min - v.getHeight()) / 2);
                if (extraX == 0 && extraY == 0) return;
                Rect rect = new Rect(v.getLeft() - extraX,
                        v.getTop() - extraY,
                        v.getRight() + extraX,
                        v.getBottom() + extraY);
                TouchDelegate delegate = new TouchDelegate(rect, v);
                Object old = TOUCH_GROUPS.get(parent);
                CompositeTouchDelegate group = old instanceof CompositeTouchDelegate
                        ? (CompositeTouchDelegate) old
                        : new CompositeTouchDelegate(parent);
                group.add(delegate);
                TOUCH_GROUPS.put(parent, group);
                parent.setTouchDelegate(group);
            } catch (Throwable ignored) {}
        });
    }

    /** Bendera belum-lengkap dari Api bila domain data
     *  menambahkannya (field incomplete/partial/failed di
     *  Section/Detail): dibaca reflektif supaya UI ini
     *  tetap terkompilasi dengan Api yang sekarang, dan
     *  langsung menghormati benderanya begitu ada. */
    public static boolean incompleteFlag(Object o) {
        if (o == null) return false;
        for (String name : new String[]{"incomplete", "partial",
                "failed"}) {
            try {
                java.lang.reflect.Field f =
                        o.getClass().getField(name);
                if (f.getType() == boolean.class
                        && f.getBoolean(o)) return true;
            } catch (Throwable ignored) {}
        }
        return false;
    }

    /** Oval tab aktif di atas kaca frosted: isian putih
     *  sangat tipis + tepi yang terbaca di kedua tema,
     *  supaya oval aktif tetap kelihatan tanpa menutupi
     *  ikon warna-warni dan labelnya. */
    public static GradientDrawable liquidGlassPill(Context ctx, P p,
                                                   boolean dragging) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(ctx, 999));
        bg.setColor(dragging ? 0x59FFFFFF : 0x33FFFFFF);
        bg.setStroke(Math.max(1, dp(ctx, 1)),
                p.dark ? 0xB3FFFFFF : 0x40000000);
        return bg;
    }

    /** Ikon/teks status+navigation bar mengikuti tema:
     *  tema gelap ikon putih, tema terang ikon hitam.
     *  Akar bug lama: tema menyatakan windowLightStatusBar
     *  =true dan kode hanya membalik flag deprecated
     *  SYSTEM_UI_FLAG_LIGHT_*; di Android/XOS baru flag itu
     *  tidak lagi mengalahkan tema, jadi ikon tetap hitam
     *  di atas latar hitam. Sekarang appearance dipasang
     *  lewat WindowInsetsController (API 30+) DAN flag
     *  deprecated untuk API lama. Bar tetap transparan,
     *  layout/inset tidak berubah. lightIcons=true berarti
     *  ikon terang (putih) di atas latar gelap/foto. */
    public static void applySystemBars(android.view.Window w,
                                       boolean lightIcons) {
        try {
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            View decor = w.getDecorView();
            int flags = decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                flags = lightIcons
                        ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                        : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                flags = lightIcons
                        ? flags
                            & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                        : flags
                            | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            decor.setSystemUiVisibility(flags);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.view.WindowInsetsController c =
                        w.getInsetsController();
                if (c != null) {
                    int appearance = lightIcons ? 0
                            : android.view.WindowInsetsController
                                    .APPEARANCE_LIGHT_STATUS_BARS
                              | android.view.WindowInsetsController
                                    .APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(appearance,
                            android.view.WindowInsetsController
                                    .APPEARANCE_LIGHT_STATUS_BARS
                            | android.view.WindowInsetsController
                                    .APPEARANCE_LIGHT_NAVIGATION_BARS);
                }
            }
        } catch (Throwable ignored) {}
    }

    /** v1.7.4 (Denny): fade cover bergerak HARUS menyatu.
     *  Akar garis kasar v1.7.3: overlay gradasi berakhir warna
     *  solid tepat di tepi bawah video, sedangkan latar di
     *  bawahnya gradasi blur beda warna -> garis keras.
     *  Sekarang overlay memanjang MELEWATI tepi bawah cover:
     *  alpha naik smoothstep panjang sampai solid tepat di
     *  tepi (edgeFraction, garis video tertutup penuh), lalu
     *  alpha turun lagi smoothstep sampai nol di bawahnya,
     *  jadi warna meleleh ke latar blur tanpa batas. */
    public static android.graphics.drawable.Drawable meltFade(
            final int base, final float edgeFraction) {
        return meltFade(base, edgeFraction, 0.58f);
    }

    /** startFraction: fraksi tinggi cover tempat melt mulai
     *  (pemutar tetap 0,58; halaman Album/EP/Single 0,92
     *  supaya cover bergerak jelas sampai tulisan bawahnya
     *  lewat, lalu meleleh hanya di ujung bawah). */
    public static android.graphics.drawable.Drawable meltFade(
            final int base, final float edgeFraction,
            final float startFraction) {
        final int n = 33;
        final int[] colors = new int[n];
        final float[] stops = new float[n];
        float edge = Math.max(0.3f, Math.min(0.9f, edgeFraction));
        float start = edge * Math.max(0f,
                Math.min(0.98f, startFraction));
        for (int i = 0; i < n; i++) {
            float y = i / (float) (n - 1);
            stops[i] = y;
            float a;
            if (y <= edge) {
                float t = Math.max(0f, Math.min(1f,
                        (y - start) / (edge - start)));
                // v1.8.1: fallback warna rata harus 100% di
                // tepi -- maks 62% v1.8.0 menyisakan 38%
                // gambar video yang putus keras di tepi cover
                // (garis di screenshot Denny). Jalur utama
                // sekarang backdropMelt (bitmap backdrop).
                a = t * t * t * (t * (t * 6f - 15f) + 10f);
            } else {
                float t = Math.max(0f, Math.min(1f,
                        (y - edge) / (1f - edge)));
                a = 1f - t * t * t * (t * (t * 6f - 15f) + 10f);
            }
            colors[i] = Color.argb(Math.round(a * 255f),
                    Color.red(base), Color.green(base), Color.blue(base));
        }
        return new android.graphics.drawable.Drawable() {
            private final Paint paint = new Paint();
            @Override public void draw(Canvas canvas) {
                android.graphics.Rect b = getBounds();
                paint.setShader(new android.graphics.LinearGradient(
                        0, b.top, 0, b.bottom, colors, stops,
                        android.graphics.Shader.TileMode.CLAMP));
                canvas.drawRect(b, paint);
            }
            @Override public void setAlpha(int a) { paint.setAlpha(a); }
            @Override public void setColorFilter(
                    android.graphics.ColorFilter cf) {
                paint.setColorFilter(cf);
            }
            @Override public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    public interface PillDrag {
        int currentTab();
        void onHover(int tab);
        void onTab(int tab);
    }

    /** v1.7.4 (Denny): oval bottom bar bisa diseret kiri-kanan
     *  drag-drop seperti BitChord -- mengikuti jari, membesar
     *  sedikit + kaca lebih terang saat diseret, lepas pindah
     *  tab tujuan dengan animasi mulus. Tap biasa tetap jalan
     *  (langsung, tanpa delay). Holder menangani sentuhan;
     *  item tab tidak clickable sendiri. */
    /** v1.8.1 (Denny, seperti foto BitChord): fade cover
     *  BERGERAK yang benar-benar menyatu. Akar garis v1.8.0:
     *  TextureView video opaque, overlay warna rata maks 62%
     *  di tepi menyisakan 38% gambar yang terpotong keras di
     *  batas bawah cover. BitChord mem-mask alpha artwork-nya
     *  sendiri sampai 0 di tepi. Ekuivalen persis di Views:
     *  overlay = bitmap backdrop blur ITU SENDIRI (+ shade
     *  yang sama di atasnya), alpha smootherstep 0 di 58%
     *  cover -> 100% tepat di tepi, lalu turun lagi di ekor
     *  bawah tepi (di bawahnya backdrop yang sama persis,
     *  jadi tidak ada sambungan). Bitmap dipetakan sama
     *  seperti bg ImageView: CENTER_CROP persegi ke layar +
     *  overscale 1,18 dari tengah. */
    public static android.graphics.drawable.Drawable backdropMelt(
            final android.graphics.Bitmap bg, final float edgeFraction,
            final int screenW, final int screenH,
            final int[] shadeColors) {
        return backdropMelt(bg, edgeFraction, screenW, screenH,
                shadeColors, 0.58f);
    }

    public static android.graphics.drawable.Drawable backdropMelt(
            final android.graphics.Bitmap bg, final float edgeFraction,
            final int screenW, final int screenH,
            final int[] shadeColors, final float startFraction) {
        final int n = 33;
        final int[] mask = new int[n];
        final float[] stops = new float[n];
        float edge = Math.max(0.3f, Math.min(0.95f, edgeFraction));
        float start = edge * Math.max(0f,
                Math.min(0.98f, startFraction));
        for (int i = 0; i < n; i++) {
            float y = i / (float) (n - 1);
            stops[i] = y;
            float a;
            if (y <= edge) {
                float t = Math.max(0f, Math.min(1f,
                        (y - start) / (edge - start)));
                a = t * t * t * (t * (t * 6f - 15f) + 10f);
            } else {
                float t = Math.max(0f, Math.min(1f,
                        (y - edge) / (1f - edge)));
                a = 1f - t * t * t * (t * (t * 6f - 15f) + 10f);
            }
            mask[i] = Color.argb(Math.round(a * 255f), 0, 0, 0);
        }
        return new android.graphics.drawable.Drawable() {
            private final Paint paint = new Paint(
                    Paint.FILTER_BITMAP_FLAG);
            private final Paint maskPaint = new Paint();
            @Override public void draw(Canvas canvas) {
                android.graphics.Rect b = getBounds();
                if (bg == null || bg.isRecycled()
                        || b.width() <= 0 || b.height() <= 0) return;
                int save = canvas.saveLayer(
                        new RectF(b), null);
                float size = Math.max(screenW, screenH) * 1.18f;
                RectF dst = new RectF(
                        b.left + (screenW - size) / 2f,
                        b.top + (screenH - size) / 2f,
                        b.left + (screenW + size) / 2f,
                        b.top + (screenH + size) / 2f);
                canvas.drawBitmap(bg, null, dst, paint);
                if (shadeColors != null) {
                    Paint sp = new Paint();
                    sp.setShader(new android.graphics.LinearGradient(
                            0, b.top, 0, b.top + screenH,
                            shadeColors, null,
                            android.graphics.Shader.TileMode.CLAMP));
                    canvas.drawRect(b.left, b.top,
                            b.right, b.top + screenH, sp);
                }
                maskPaint.setShader(
                        new android.graphics.LinearGradient(
                                0, b.top, 0, b.bottom, mask, stops,
                                android.graphics.Shader.TileMode.CLAMP));
                maskPaint.setXfermode(new PorterDuffXfermode(
                        PorterDuff.Mode.DST_IN));
                canvas.drawRect(b, maskPaint);
                canvas.restoreToCount(save);
            }
            @Override public void setAlpha(int a) {
                paint.setAlpha(a);
            }
            @Override public void setColorFilter(
                    android.graphics.ColorFilter cf) {
                paint.setColorFilter(cf);
            }
            @Override public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    public static void attachPillDrag(final Context ctx,
            final View holder, final View pill,
            final View[] items, final P palette,
            final PillDrag cb) {
        final float slop = dp(ctx, 8);
        final float[] downX = {0f};
        final float[] startTx = {0f};
        final boolean[] dragging = {false};
        holder.setOnTouchListener((v, e) -> {
            try {
                if (items[0] == null || items[0].getWidth() <= 0)
                    return false;
                float x = e.getX();
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX[0] = x;
                        startTx[0] = pill.getTranslationX();
                        dragging[0] = false;
                        pill.animate().cancel();
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = x - downX[0];
                        if (!dragging[0] && Math.abs(dx) > slop) {
                            dragging[0] = true;
                            pill.setBackground(liquidGlassPill(
                                    ctx, palette, true));
                            pill.animate().scaleX(1.14f).scaleY(1.14f)
                                    .setDuration(160).start();
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (dragging[0]) {
                            float min = slotTx(items, pill, 0);
                            float max = slotTx(items, pill,
                                    items.length - 1);
                            float tx = Math.max(min, Math.min(max,
                                    startTx[0] + dx));
                            pill.setTranslationX(tx);
                            if (cb != null) cb.onHover(
                                    nearestTab(items, pill, tx));
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        boolean wasDrag = dragging[0];
                        dragging[0] = false;
                        pill.setBackground(liquidGlassPill(
                                ctx, palette, false));
                        pill.animate().scaleX(1f).scaleY(1f)
                                .setDuration(200).start();
                        if (e.getActionMasked()
                                == MotionEvent.ACTION_CANCEL) {
                            animatePill(pill, slotTx(items, pill,
                                    cb.currentTab()), null);
                            if (cb != null) cb.onHover(cb.currentTab());
                            return true;
                        }
                        if (!wasDrag) {
                            int tab = tabAtX(items, x);
                            if (cb != null) cb.onTab(tab);
                            return true;
                        }
                        final int tab = nearestTab(items, pill,
                                pill.getTranslationX());
                        animatePill(pill, slotTx(items, pill, tab),
                                () -> { if (cb != null) cb.onTab(tab); });
                        return true;
                    }
                    default:
                        return false;
                }
            } catch (Throwable t) { return false; }
        });
    }

    private static float slotTx(View[] items, View pill, int tab) {
        View item = items[tab];
        return item.getLeft() + (item.getWidth() - pill.getWidth()) / 2f;
    }

    private static int nearestTab(View[] items, View pill, float tx) {
        int best = 0; float bestD = Float.MAX_VALUE;
        for (int i = 0; i < items.length; i++) {
            float d = Math.abs(slotTx(items, pill, i) - tx);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private static int tabAtX(View[] items, float x) {
        for (int i = 0; i < items.length; i++) {
            if (x < items[i].getRight()) return i;
        }
        return items.length - 1;
    }

    private static void animatePill(View pill, float target,
                                    Runnable end) {
        android.animation.ValueAnimator anim =
                android.animation.ValueAnimator.ofFloat(
                        pill.getTranslationX(), target);
        anim.setDuration(240);
        anim.setInterpolator(
                new android.view.animation.DecelerateInterpolator(1.6f));
        anim.addUpdateListener(a -> pill.setTranslationX(
                (Float) a.getAnimatedValue()));
        if (end != null) anim.addListener(
                new android.animation.AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(
                            android.animation.Animator a) { end.run(); }
                });
        anim.start();
    }

    // 8 thread: muatan tab/halaman bersamaan (Beranda + prefetch
    // + Perpus 5 rak) tidak lagi antre di 4 thread.
    private static final ExecutorService IO = Executors.newFixedThreadPool(8, r -> {
        Thread t = new Thread(r, "ui-io");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Run blocking work off-main; exceptions are swallowed. */
    public static void io(Runnable r) {
        IO.execute(() -> {
            try { r.run(); } catch (Throwable ignored) {}
        });
    }

    public static void main(Runnable r) {
        MAIN.post(() -> {
            try { r.run(); } catch (Throwable ignored) {}
        });
    }

    public static int dp(Context ctx, float v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }

    // v1.2.9 (Denny): Plus Jakarta Sans embedded app-wide
    // (OFL, assets/fonts/, .b64 sources in assets-src/).
    private static Typeface fontRegular, fontBold, fontExtraBold;

    /** weight: 400 regular, 700 bold, 800 extra-bold. */
    public static synchronized Typeface font(Context ctx, int weight) {
        try {
            if (weight >= 800) {
                if (fontExtraBold == null) fontExtraBold =
                        Typeface.createFromAsset(ctx.getAssets(),
                                "fonts/PlusJakartaSans-ExtraBold.ttf");
                return fontExtraBold;
            }
            if (weight >= 600) {
                if (fontBold == null) fontBold =
                        Typeface.createFromAsset(ctx.getAssets(),
                                "fonts/PlusJakartaSans-Bold.ttf");
                return fontBold;
            }
            if (fontRegular == null) fontRegular =
                    Typeface.createFromAsset(ctx.getAssets(),
                            "fonts/PlusJakartaSans-Regular.ttf");
            return fontRegular;
        } catch (Throwable t) {
            return Typeface.create("sans-serif",
                    weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    public static TextView text(Context ctx, String s, float sp, boolean bold,
                                int color) {
        TextView tv = new TextView(ctx);
        tv.setText(s == null ? "" : Lang.t(ctx, s)); // v1.7.6 bahasa semua tempat
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(font(ctx, bold ? 700 : 400));
        tv.setIncludeFontPadding(false);
        return tv;
    }

    public static TextView oneLine(TextView tv) {
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        return tv;
    }

    public static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    public static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
    }

    public static FrameLayout.LayoutParams centered(int w, int h) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
        lp.gravity = Gravity.CENTER;
        return lp;
    }

    /** Rounded-corner image with a placeholder background. */
    public static class RoundImage extends ImageView {
        private float radius = 0f;
        private final Path clip = new Path();

        public RoundImage(Context ctx, float radiusDp) {
            super(ctx);
            radius = dp(ctx, radiusDp);
            setScaleType(ScaleType.CENTER_CROP);
        }

        public void setRadiusDp(float r) {
            radius = dp(getContext(), r);
            invalidate();
        }

        @Override
        public void draw(Canvas canvas) {
            if (radius <= 0.5f || getWidth() <= 0 || getHeight() <= 0) {
                super.draw(canvas);
                return;
            }
            clip.reset();
            clip.addRoundRect(new RectF(0, 0, getWidth(), getHeight()),
                    radius, radius, Path.Direction.CW);
            int save = canvas.save();
            try {
                canvas.clipPath(clip);
                super.draw(canvas);
            } catch (Throwable ignored) {
            } finally {
                canvas.restoreToCount(save);
            }
        }
    }

    /** Hand-drawn line icons, one style across the app. */
    public static class IconView extends View {
        public static final int HOME = 1, EXPLORE = 2, RADIO = 3, LIBRARY = 4,
                SEARCH = 5, DOTS = 6, CLOCK = 7, CHEVRON_LEFT = 8, PLAY = 9,
                PAUSE = 10, NEXT = 11, STAR = 12, X = 13, SORT = 14,
                CHECK = 15, PLUS = 16, WAVE = 17, HEART = 18, LIST = 19,
                SHARE = 20, PERSON = 21, DISC = 22,
                // v1.5.8 ikon setting flat (Denny: jangan 3D,
                // ikon biasa seperti kualitas audio/mockup)
                MOON = 23, PALETTE = 24, BARS = 25, PHONE_SUN = 26,
                SHUFFLE = 27, MIC = 28, TEXT_A = 29, TRASH = 30,
                REFRESH = 31, GLOBE = 32, INFO = 33, POWER = 34,
                KEY = 35, WRENCH = 36, TIKTOK = 37, INSTAGRAM = 38,
                GITHUB = 39, THREADS = 40, COPY = 41,
                // v1.5.9 (Denny): glyph setting yang bersih --
                // SUN/AUTOPLAY khusus Pengaturan supaya SHUFFLE
                // pemutar yang sudah disetujui tidak berubah.
                SUN = 42, AUTOPLAY = 43,
                // v1.7.5 (Denny): unduh offline.
                DOWNLOAD = 44, NEXT2 = 45,
                // Kartu Eksplorasi Beranda (Denny, 2026-12-28).
                CHART = 46, SMILE = 47;

        private int type;
        private int color = Color.BLACK;
        private boolean filled = false;
        private float strokeUnits = 1.9f;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        // Lubang palet: menghapus isi layer ikon saja, warna
        // tile gradasi di belakangnya tembus jadi titik warna.
        private final Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);

        public IconView(Context ctx, int type) {
            super(ctx);
            this.type = type;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            clear.setStyle(Paint.Style.FILL);
            clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        }

        public void setType(int t) { type = t; invalidate(); }
        public void setIconColor(int c) { color = c; invalidate(); }
        public void setFilled(boolean f) { filled = f; invalidate(); }
        public void setStrokeUnits(float u) { strokeUnits = u; invalidate(); }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (getWidth() <= 0 || getHeight() <= 0) return;
            float scale = Math.min(getWidth(), getHeight()) / 24f;
            canvas.save();
            canvas.translate((getWidth() - 24 * scale) / 2f,
                    (getHeight() - 24 * scale) / 2f);
            canvas.scale(scale, scale);
            stroke.setColor(color);
            stroke.setStrokeWidth(strokeUnits);
            fill.setColor(color);
            try {
                drawIcon(canvas);
            } catch (Throwable ignored) {}
            canvas.restore();
        }

        private void path(Canvas c, float[][] pts, boolean close, Paint p) {
            Path path = new Path();
            path.moveTo(pts[0][0], pts[0][1]);
            for (int i = 1; i < pts.length; i++) path.lineTo(pts[i][0], pts[i][1]);
            if (close) path.close();
            c.drawPath(path, p);
        }

        private void drawIcon(Canvas c) {
            switch (type) {
                case HOME: {
                    Path p = new Path();
                    p.moveTo(4, 11); p.lineTo(12, 4); p.lineTo(20, 11);
                    p.moveTo(6, 9.5f); p.lineTo(6, 20); p.lineTo(18, 20);
                    p.lineTo(18, 9.5f);
                    c.drawPath(p, filled ? fill : stroke);
                    break;
                }
                case EXPLORE:
                    c.drawCircle(12, 12, 8.5f, stroke);
                    path(c, new float[][]{{15.5f, 8.5f}, {13.5f, 13.5f},
                            {8.5f, 15.5f}, {10.5f, 10.5f}}, true, fill);
                    break;
                case CHART:
                    path(c, new float[][]{{3.5f, 17.5f}, {9, 11},
                            {13, 14}, {20.5f, 5.5f}}, false, stroke);
                    path(c, new float[][]{{15, 5.5f}, {20.5f, 5.5f},
                            {20.5f, 11}}, false, stroke);
                    break;
                case SMILE:
                    c.drawCircle(12, 12, 8.5f, stroke);
                    c.drawCircle(8.8f, 10, 1.15f, fill);
                    c.drawCircle(15.2f, 10, 1.15f, fill);
                    c.drawArc(new RectF(7.5f, 8.5f, 16.5f, 16.5f),
                            25, 130, false, stroke);
                    break;
                case RADIO:
                    c.drawCircle(12, 12, 2.2f, stroke);
                    c.drawArc(new RectF(5.6f, 5.6f, 18.4f, 18.4f), 135, 90, false, stroke);
                    c.drawArc(new RectF(5.6f, 5.6f, 18.4f, 18.4f), -45, 90, false, stroke);
                    c.drawArc(new RectF(2, 2, 22, 22), 135, 90, false, stroke);
                    c.drawArc(new RectF(2, 2, 22, 22), -45, 90, false, stroke);
                    break;
                case LIBRARY: {
                    Path p = new Path();
                    p.moveTo(5, 4); p.lineTo(5, 20);
                    p.moveTo(10, 4); p.lineTo(10, 20);
                    p.moveTo(14.5f, 4.8f); p.lineTo(18.5f, 19.2f);
                    c.drawPath(p, stroke);
                    break;
                }
                case SEARCH:
                    c.drawCircle(10.5f, 10.5f, 6.5f, stroke);
                    path(c, new float[][]{{15.5f, 15.5f}, {20.5f, 20.5f}}, false, stroke);
                    break;
                case DOTS:
                    c.drawCircle(12, 5, 1.7f, fill);
                    c.drawCircle(12, 12, 1.7f, fill);
                    c.drawCircle(12, 19, 1.7f, fill);
                    break;
                case DOWNLOAD: {
                    Path p = new Path();
                    p.moveTo(12, 3.5f); p.lineTo(12, 15);
                    p.moveTo(6.5f, 10); p.lineTo(12, 15.5f);
                    p.lineTo(17.5f, 10);
                    p.moveTo(4.5f, 17.5f); p.lineTo(4.5f, 20.5f);
                    p.lineTo(19.5f, 20.5f); p.lineTo(19.5f, 17.5f);
                    c.drawPath(p, stroke);
                    break;
                }
                case CLOCK:
                    c.drawCircle(12, 12, 8.5f, stroke);
                    path(c, new float[][]{{12, 7.5f}, {12, 12}, {15.5f, 14}}, false, stroke);
                    break;
                case CHEVRON_LEFT:
                    path(c, new float[][]{{14.5f, 5}, {8, 12}, {14.5f, 19}}, false, stroke);
                    break;
                case PLAY:
                    path(c, new float[][]{{8, 5}, {8, 19}, {19, 12}}, true, fill);
                    break;
                case PAUSE:
                    c.drawRoundRect(new RectF(6.5f, 5, 10.5f, 19), 1.4f, 1.4f, fill);
                    c.drawRoundRect(new RectF(13.5f, 5, 17.5f, 19), 1.4f, 1.4f, fill);
                    break;
                case NEXT:
                    path(c, new float[][]{{6, 6}, {6, 18}, {15, 12}}, true, fill);
                    path(c, new float[][]{{17.5f, 6}, {17.5f, 18}}, false, stroke);
                    break;
                case NEXT2: // sama next pemutar: dua segitiga
                    path(c, new float[][]{{3.5f, 6}, {3.5f, 18}, {12, 12}}, true, fill);
                    path(c, new float[][]{{12, 6}, {12, 18}, {20.5f, 12}}, true, fill);
                    break;
                case STAR: {
                    float[][] pts = {{12, 4.2f}, {14.3f, 9.1f}, {19.7f, 9.8f},
                            {15.7f, 13.5f}, {16.7f, 18.8f}, {12, 16.2f},
                            {7.3f, 18.8f}, {8.3f, 13.5f}, {4.3f, 9.8f}, {9.7f, 9.1f}};
                    path(c, pts, true, filled ? fill : stroke);
                    break;
                }
                case X:
                    path(c, new float[][]{{6, 6}, {18, 18}}, false, stroke);
                    path(c, new float[][]{{18, 6}, {6, 18}}, false, stroke);
                    break;
                case SORT: {
                    Path p = new Path();
                    p.moveTo(7, 5); p.lineTo(7, 19);
                    p.moveTo(4, 15.5f); p.lineTo(7, 19); p.lineTo(10, 15.5f);
                    p.moveTo(13, 7); p.lineTo(20, 7);
                    p.moveTo(13, 12); p.lineTo(18, 12);
                    p.moveTo(13, 17); p.lineTo(16, 17);
                    c.drawPath(p, stroke);
                    break;
                }
                case CHECK:
                    path(c, new float[][]{{5, 12.5f}, {10, 17.5f}, {19, 6.5f}}, false, stroke);
                    break;
                case PLUS:
                    path(c, new float[][]{{12, 5}, {12, 19}}, false, stroke);
                    path(c, new float[][]{{5, 12}, {19, 12}}, false, stroke);
                    break;
                case WAVE: {
                    // Radio tile wave: unchanged from the approved design.
                    Path p = new Path();
                    p.moveTo(2, 12);
                    p.lineTo(6, 12); p.lineTo(8.5f, 6); p.lineTo(11.5f, 18);
                    p.lineTo(14, 9); p.lineTo(15.8f, 12); p.lineTo(22, 12);
                    c.drawPath(p, stroke);
                    break;
                }
                case HEART: {
                    Path p = new Path();
                    p.moveTo(12, 20);
                    p.cubicTo(5, 15.5f, 3.5f, 11.5f, 3.5f, 8.6f);
                    p.cubicTo(3.5f, 6, 5.4f, 4.2f, 7.8f, 4.2f);
                    p.cubicTo(9.6f, 4.2f, 11.2f, 5.2f, 12, 6.6f);
                    p.cubicTo(12.8f, 5.2f, 14.4f, 4.2f, 16.2f, 4.2f);
                    p.cubicTo(18.6f, 4.2f, 20.5f, 6, 20.5f, 8.6f);
                    p.cubicTo(20.5f, 11.5f, 19, 15.5f, 12, 20);
                    p.close();
                    c.drawPath(p, filled ? fill : stroke);
                    break;
                }
                case LIST: {
                    Path p = new Path();
                    for (float y : new float[]{6.2f, 12f, 17.8f}) {
                        p.moveTo(9, y); p.lineTo(20.5f, y);
                        c.drawCircle(4.7f, y, 1.5f, fill);
                    }
                    c.drawPath(p, stroke);
                    break;
                }
                case SHARE: {
                    Path p = new Path();
                    p.moveTo(12, 15); p.lineTo(12, 4);
                    p.moveTo(8, 7.5f); p.lineTo(12, 3.5f); p.lineTo(16, 7.5f);
                    p.moveTo(5, 12.5f); p.lineTo(5, 19.5f);
                    p.quadTo(5, 21, 6.5f, 21); p.lineTo(17.5f, 21);
                    p.quadTo(19, 21, 19, 19.5f); p.lineTo(19, 12.5f);
                    c.drawPath(p, stroke);
                    break;
                }
                case PERSON:
                    c.drawCircle(12, 8, 4, stroke);
                    c.drawArc(new RectF(4.5f, 13, 19.5f, 28), 180, 180, false, stroke);
                    break;
                case DISC:
                    c.drawRoundRect(new RectF(3.5f, 3.5f, 20.5f, 20.5f), 3, 3, stroke);
                    c.drawCircle(12, 12, 3.4f, stroke);
                    break;

                case MOON: {
                    // Bulan sabit flat: lingkaran besar dikurangi
                    // lingkaran geser (arcTo lama hasilnya rusak).
                    Path outer = new Path();
                    outer.addCircle(11.5f, 12.5f, 8.2f, Path.Direction.CW);
                    Path cut = new Path();
                    cut.addCircle(16.2f, 8f, 6.9f, Path.Direction.CW);
                    outer.op(cut, Path.Op.DIFFERENCE);
                    c.drawPath(outer, fill);
                    break;
                }
                case PALETTE: {
                    // Palet flat penuh seperti BARS: cakram isi,
                    // titik cat + lubang jempol dilubangi (CLEAR
                    // di layer sendiri) jadi warna tile tembus.
                    int save = c.saveLayer(2, 2, 22, 22, null);
                    c.drawCircle(12, 12, 8.6f, fill);
                    c.drawCircle(8.2f, 9f, 1.7f, clear);
                    c.drawCircle(12.6f, 7.4f, 1.7f, clear);
                    c.drawCircle(16f, 10.6f, 1.7f, clear);
                    c.drawCircle(15.2f, 15.8f, 2.1f, clear);
                    c.restoreToCount(save);
                    break;
                }
                case BARS: {
                    // Equalizer: acuan Denny "seperti ikon
                    // kualitas audio" di mockup.
                    float[] hs = {7, 13, 17, 11, 15};
                    for (int i = 0; i < 5; i++) {
                        float x = 4.2f + i * 3.9f;
                        float top = 12 - hs[i] / 2f;
                        c.drawRoundRect(new RectF(x, top, x + 2.3f,
                                top + hs[i]), 1.15f, 1.15f, fill);
                    }
                    break;
                }
                case PHONE_SUN:
                case SUN: {
                    // Layar selalu nyala: matahari flat bersih
                    // (ponsel+sempit lama sinarnya menabrak tepi).
                    c.drawCircle(12, 12, 4f, fill);
                    stroke.setStrokeWidth(2.4f);
                    for (int i = 0; i < 8; i++) {
                        double a = Math.toRadians(i * 45);
                        float cos = (float) Math.cos(a);
                        float sin = (float) Math.sin(a);
                        c.drawLine(12 + 6f * cos, 12 + 6f * sin,
                                12 + 8.6f * cos, 12 + 8.6f * sin, stroke);
                    }
                    stroke.setStrokeWidth(strokeUnits);
                    break;
                }
                case AUTOPLAY: {
                    // Putar otomatis: dua panah silang garis lurus
                    // + celah di persilangan (SHUFFLE pemutar
                    // tidak diubah).
                    path(c, new float[][]{{3.8f, 6.5f}, {7.5f, 6.5f},
                            {16.5f, 17.5f}, {20.2f, 17.5f}}, false, stroke);
                    path(c, new float[][]{{16.9f, 14.2f}, {20.2f, 17.5f},
                            {16.9f, 20.8f}}, false, stroke);
                    path(c, new float[][]{{3.8f, 17.5f}, {7.5f, 17.5f},
                            {10.2f, 14.8f}}, false, stroke);
                    path(c, new float[][]{{13.8f, 9.2f}, {16.5f, 6.5f},
                            {20.2f, 6.5f}}, false, stroke);
                    path(c, new float[][]{{16.9f, 3.2f}, {20.2f, 6.5f},
                            {16.9f, 9.8f}}, false, stroke);
                    break;
                }
                case SHUFFLE: {
                    Path p = new Path();
                    p.moveTo(4, 7); p.lineTo(8.5f, 7);
                    p.cubicTo(13, 7, 13, 17, 17.5f, 17); p.lineTo(20, 17);
                    p.moveTo(4, 17); p.lineTo(8.5f, 17);
                    p.cubicTo(11, 17, 12, 14.5f, 13.4f, 12.4f);
                    p.moveTo(15.6f, 9.6f);
                    p.cubicTo(16.6f, 8.2f, 17.8f, 7, 20, 7);
                    c.drawPath(p, stroke);
                    path(c, new float[][]{{17.2f, 4.4f}, {20.2f, 7}, {17.2f, 9.6f}}, false, stroke);
                    path(c, new float[][]{{17.2f, 14.4f}, {20.2f, 17}, {17.2f, 19.6f}}, false, stroke);
                    break;
                }
                case MIC:
                    c.drawRoundRect(new RectF(9, 3, 15, 14), 3, 3, fill);
                    c.drawArc(new RectF(5.5f, 7, 18.5f, 18), 0, 180, false, stroke);
                    path(c, new float[][]{{12, 18}, {12, 21}}, false, stroke);
                    path(c, new float[][]{{8.5f, 21}, {15.5f, 21}}, false, stroke);
                    break;
                case TEXT_A: {
                    Path p = new Path();
                    p.moveTo(5, 20); p.lineTo(12, 4); p.lineTo(19, 20);
                    p.moveTo(7.8f, 14.5f); p.lineTo(16.2f, 14.5f);
                    c.drawPath(p, stroke);
                    break;
                }
                case TRASH: {
                    Path p = new Path();
                    p.moveTo(4, 6.5f); p.lineTo(20, 6.5f);
                    p.moveTo(9.5f, 6.5f); p.lineTo(9.5f, 4.2f);
                    p.lineTo(14.5f, 4.2f); p.lineTo(14.5f, 6.5f);
                    p.moveTo(6, 6.5f); p.lineTo(7, 20); p.lineTo(17, 20);
                    p.lineTo(18, 6.5f);
                    p.moveTo(10, 10); p.lineTo(10.4f, 16.5f);
                    p.moveTo(14, 10); p.lineTo(13.6f, 16.5f);
                    c.drawPath(p, stroke);
                    break;
                }
                case REFRESH: {
                    // Busur + mata panah menyatu di ujung busur
                    // (mata panah lama lepas dari busurnya).
                    c.drawArc(new RectF(3.7f, 3.7f, 20.3f, 20.3f),
                            19, 296, false, stroke);
                    path(c, new float[][]{{17.9f, 6.1f}, {22.1f, 10.2f}},
                            false, stroke);
                    path(c, new float[][]{{22.1f, 4.6f}, {22.1f, 10.2f},
                            {16.6f, 10.2f}}, false, stroke);
                    break;
                }
                case GLOBE:
                    c.drawCircle(12, 12, 8.5f, stroke);
                    c.drawArc(new RectF(8, 3.5f, 16, 20.5f), 90, 180, false, stroke);
                    c.drawArc(new RectF(8, 3.5f, 16, 20.5f), -90, 180, false, stroke);
                    // Garis lintang berhenti di dalam lingkaran,
                    // ujung bulatnya tidak menembus tepi.
                    path(c, new float[][]{{4.9f, 9.5f}, {19.1f, 9.5f}}, false, stroke);
                    path(c, new float[][]{{4.9f, 14.5f}, {19.1f, 14.5f}}, false, stroke);
                    break;
                case INFO:
                    c.drawCircle(12, 12, 8.5f, stroke);
                    c.drawCircle(12, 8, 1.5f, fill);
                    path(c, new float[][]{{12, 11.5f}, {12, 16.5f}}, false, stroke);
                    break;
                case POWER:
                    c.drawArc(new RectF(5, 5.5f, 19, 19.5f),
                            -55, 290, false, stroke);
                    path(c, new float[][]{{12, 3.5f}, {12, 11}}, false, stroke);
                    break;
                case KEY:
                    c.drawCircle(8.5f, 15.5f, 4.8f, stroke);
                    path(c, new float[][]{{12, 12}, {20, 4}}, false, stroke);
                    path(c, new float[][]{{16.8f, 7.2f}, {19.4f, 9.8f}}, false, stroke);
                    path(c, new float[][]{{14.2f, 9.8f}, {16.2f, 11.8f}}, false, stroke);
                    break;
                case WRENCH: {
                    // Kunci pas flat: rahang busur tebal terbuka
                    // ke kanan-atas + gagang garis tebal bulat
                    // (path arcTo isi lama hasilnya rusak).
                    stroke.setStrokeWidth(3.8f);
                    c.drawArc(new RectF(9.8f, 2.8f, 21.2f, 14.2f),
                            10, 270, false, stroke);
                    stroke.setStrokeWidth(4.4f);
                    c.drawLine(13f, 11f, 4.8f, 19.2f, stroke);
                    stroke.setStrokeWidth(strokeUnits);
                    break;
                }
                case TIKTOK: {
                    // Not musik flat (logo sosmed About).
                    Path p = new Path();
                    p.moveTo(14.5f, 3.5f);
                    p.cubicTo(14.8f, 6.5f, 16.8f, 8.2f, 20, 8.4f);
                    p.lineTo(20, 11.4f);
                    p.cubicTo(17.8f, 11.3f, 16, 10.6f, 14.5f, 9.6f);
                    p.lineTo(14.5f, 16.2f);
                    p.cubicTo(14.5f, 19.4f, 12.2f, 21.5f, 9.3f, 21.5f);
                    p.cubicTo(6.2f, 21.5f, 4, 19.2f, 4, 16.3f);
                    p.cubicTo(4, 13.3f, 6.4f, 11, 9.5f, 11);
                    p.cubicTo(10.1f, 11, 10.7f, 11.1f, 11.2f, 11.3f);
                    p.lineTo(11.2f, 14.4f);
                    p.cubicTo(10.7f, 14.1f, 10.1f, 13.9f, 9.5f, 13.9f);
                    p.cubicTo(8.1f, 13.9f, 7, 15, 7, 16.3f);
                    p.cubicTo(7, 17.6f, 8, 18.6f, 9.3f, 18.6f);
                    p.cubicTo(10.7f, 18.6f, 11.5f, 17.6f, 11.5f, 16.2f);
                    p.lineTo(11.5f, 3.5f);
                    p.close();
                    c.drawPath(p, fill);
                    break;
                }
                case INSTAGRAM:
                    c.drawRoundRect(new RectF(3.5f, 3.5f, 20.5f, 20.5f),
                            5, 5, stroke);
                    c.drawCircle(12, 12, 4.2f, stroke);
                    c.drawCircle(17.3f, 6.7f, 1.4f, fill);
                    break;
                case GITHUB: {
                    // Siluet kepala kucing flat.
                    Path p = new Path();
                    p.moveTo(6.2f, 4.5f); p.lineTo(9.8f, 6.2f);
                    p.cubicTo(11.2f, 5.8f, 12.8f, 5.8f, 14.2f, 6.2f);
                    p.lineTo(17.8f, 4.5f); p.lineTo(18.1f, 9);
                    p.cubicTo(19.2f, 10.4f, 19.7f, 12, 19.7f, 13.6f);
                    p.cubicTo(19.7f, 17.8f, 16.3f, 20.8f, 12, 20.8f);
                    p.cubicTo(7.7f, 20.8f, 4.3f, 17.8f, 4.3f, 13.6f);
                    p.cubicTo(4.3f, 12, 4.8f, 10.4f, 5.9f, 9);
                    p.close();
                    c.drawPath(p, fill);
                    break;
                }
                case THREADS:
                    c.drawCircle(12, 12, 8.5f, stroke);
                    c.drawArc(new RectF(8, 8, 16, 16), 90, 270, false, stroke);
                    path(c, new float[][]{{16, 8.6f}, {16, 14.8f}}, false, stroke);
                    c.drawCircle(12, 12, 1.3f, fill);
                    break;
                case COPY:
                    c.drawRoundRect(new RectF(8.5f, 8.5f, 20, 20), 2.5f, 2.5f, stroke);
                    c.drawRoundRect(new RectF(4, 4, 15.5f, 15.5f), 2.5f, 2.5f, stroke);
                    break;
                default:
                    break;
            }
        }
    }

    /**
     * Logo WaveBeat (Denny, 2026-12-28): garis-garis yang
     * ada di ikon aplikasi -- 11 garis kuning -> putih ->
     * cyan dengan tinggi persis pola ikon Default (diukur
     * dari gambar ikon 512px). Ini logo aplikasi
     * selanjutnya; pakai view ini setiap Denny minta
     * menambahkan logo, bukan ikon BARS generik.
     */
    public static class WaveBeatLogoView extends View {
        // Tinggi tiap garis relatif garis tengah (223px).
        private static final float[] HEIGHTS = {
                46f / 223f, 80f / 223f, 129f / 223f, 185f / 223f,
                119f / 223f, 1f, 122f / 223f, 186f / 223f,
                126f / 223f, 80f / 223f, 46f / 223f};
        // Warna tiap garis dari ikon Default.
        private static final int[] COLORS = {
                0xFFFFE424, 0xFFFFE729, 0xFFFEE92B, 0xFFFEFED3,
                0xFFFBFBF6, 0xFFFFFFFF, 0xFFD9F5FD, 0xFF84EBFE,
                0xFF35D6FE, 0xFF20BFF9, 0xFF23B2F8};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean brandGradient;

        public WaveBeatLogoView(Context ctx) {
            super(ctx);
            paint.setStyle(Paint.Style.FILL);
        }

        /**
         * Varian gradasi oranye -> pink -> ungu (Denny,
         * 2026-12-28, dialog pembaruan): garis yang sama,
         * warnanya gradasi merek supaya terbaca di latar
         * terang maupun gelap. Default tetap warna ikon.
         */
        public void setBrandGradient(boolean on) {
            brandGradient = on;
            invalidate();
        }

        private int barColor(int i) {
            if (!brandGradient) return COLORS[i];
            float t = i / (float) (HEIGHTS.length - 1);
            int from = t < 0.5f ? 0xFFFF9500 : 0xFFFA2D55;
            int to = t < 0.5f ? 0xFFFA2D55 : 0xFFAF52DE;
            float u = t < 0.5f ? t * 2f : (t - 0.5f) * 2f;
            int r = Math.round(((from >> 16) & 0xFF)
                    + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * u);
            int g = Math.round(((from >> 8) & 0xFF)
                    + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * u);
            int b = Math.round((from & 0xFF)
                    + ((to & 0xFF) - (from & 0xFF)) * u);
            return 0xFF000000 | (r << 16) | (g << 8) | b;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            // Kotak garis di ikon: 338x223px.
            float drawW = Math.min(w, h * (338f / 223f));
            float drawH = drawW * (223f / 338f);
            float left = (w - drawW) / 2f;
            float cy = h / 2f;
            // Lebar garis 19px, jarak antar pusat 31,5px.
            float barW = drawW * (19f / 338f);
            float pitch = drawW * (31.5f / 338f);
            for (int i = 0; i < HEIGHTS.length; i++) {
                float bh = Math.max(barW, drawH * HEIGHTS[i]);
                float x = left + i * pitch;
                paint.setColor(barColor(i));
                canvas.drawRoundRect(new RectF(x, cy - bh / 2f,
                        x + barW, cy + bh / 2f),
                        barW / 2f, barW / 2f, paint);
            }
        }
    }

    /** Kaca tombol acak album persis: oval putih sangat
     *  transparan + tepi putih tipis. Hanya acak/+ baris
     *  Putar dan kartu rilisan terbaru; tombol atas
     *  memakai topGlass yang lebih frosted. */
    public static GradientDrawable shuffleGlass(Context ctx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x1AFFFFFF);
        bg.setStroke(Math.max(1, dp(ctx, 1)), 0x66FFFFFF);
        return bg;
    }

    /** Kaca tombol ATAS saja (Denny, foto referensi):
     *  frosted abu-abu terang jauh lebih pekat daripada
     *  kaca acak yang bening, jadi lingkaran dan ikon
     *  hitamnya jelas di atas cover hitam maupun terang.
     *  Di atas hitam isinya terbaca abu ~125 dengan tepi
     *  putih terang, persis mock yang disetujui Denny. */
    public static GradientDrawable topGlass(Context ctx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x8CE6E6E6);
        bg.setStroke(Math.max(1, dp(ctx, 1)), 0xE6FFFFFF);
        return bg;
    }

    /** Tombol atas kembali/berbagi/sortir/+ header: visual
     *  45dp seperti mock disetujui (100px/907px, ~11% lebar,
     *  sebelumnya 56dp kebesaran), area sentuh 48dp.
     *  Ikon selalu hitam karena kacanya terang frosted,
     *  termasuk tema gelap. Acak/+ baris Putar TIDAK
     *  memakai ini: tetap 56dp kaca bening seperti acak. */
    public static FrameLayout topGlassCircle(Host host,
                                             int iconType,
                                             View.OnClickListener click) {
        Context ctx = host.ctx();
        FrameLayout b = new FrameLayout(ctx);
        View circle = new View(ctx);
        circle.setBackground(topGlass(ctx));
        b.addView(circle, centered(dp(ctx, 45), dp(ctx, 45)));
        IconView icon = new IconView(ctx, iconType);
        icon.setIconColor(0xFF111111);
        icon.setStrokeUnits(1.8f);
        b.addView(icon, centered(dp(ctx, 22), dp(ctx, 22)));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                dp(ctx, 48), dp(ctx, 48)));
        a11y(b, iconLabel(iconType), null);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    /** Nama tombol ikon-saja untuk TalkBack. */
    public static String iconLabel(int iconType) {
        switch (iconType) {
            case IconView.CHEVRON_LEFT: return "Kembali";
            case IconView.SORT: return "Urutkan";
            case IconView.SHARE: return "Bagikan";
            case IconView.PLUS: return "Tambah";
            case IconView.CLOCK: return "Riwayat";
            case IconView.SEARCH: return "Cari";
            case IconView.HOME: return "Beranda";
            case IconView.EXPLORE: return "Jelajahi";
            case IconView.RADIO: return "Radio";
            case IconView.LIBRARY: return "Perpus";
            case IconView.DOTS: return "Menu lagu";
            case IconView.PLAY: return "Putar";
            case IconView.PAUSE: return "Jeda";
            case IconView.NEXT:
            case IconView.NEXT2: return "Lagu berikutnya";
            case IconView.STAR: return "Favorit";
            case IconView.X: return "Tutup";
            case IconView.CHECK: return "Terpilih";
            case IconView.DOWNLOAD: return "Unduh";
            case IconView.PERSON: return "Akun";
            case IconView.TRASH: return "Hapus";
            default: return "Tombol";
        }
    }

    /** Glass circle button (back / sort / history style). */
    public static FrameLayout glassCircle(Host host, int iconType,
                                          View.OnClickListener click) {
        return glassCircle(host, iconType, click, 48);
    }

    public static FrameLayout glassCircle(Host host, int iconType,
                                          View.OnClickListener click,
                                          int sizeDp) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        FrameLayout b = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(p.dark ? 0x2EFFFFFF : 0x14000000);
        bg.setStroke(Math.max(1, dp(ctx, 1)), p.line);
        b.setBackground(bg);
        IconView icon = new IconView(ctx, iconType);
        icon.setIconColor(p.text);
        icon.setStrokeUnits(1.8f);
        // Denny: tombol kembali/sortir playlist sebesar
        // foto contohnya (60dp, ikon ikut membesar).
        int iconDp = Math.round(sizeDp * 0.5f);
        b.addView(icon, centered(dp(ctx, iconDp), dp(ctx, iconDp)));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                dp(ctx, sizeDp), dp(ctx, sizeDp)));
        a11y(b, iconLabel(iconType), null);
        expandTouch(b);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    /** Big title left + optional extra view + avatar right. */
    public static View header(Host host, String title, View extraRight) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 20), host.insetTop() + dp(ctx, 14),
                dp(ctx, 20), dp(ctx, 8));
        TextView t = text(ctx, title, 32, true, p.text);
        row.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (extraRight != null) {
            row.addView(extraRight);
            View spacer = new View(ctx);
            row.addView(spacer, new LinearLayout.LayoutParams(dp(ctx, 12), 1));
        }
        RoundImage avatar = new RoundImage(ctx, 999);
        avatar.setBackgroundColor(p.surface2);
        String photo = host.accountPhoto();
        if (photo != null && photo.startsWith("http")) {
            Img.load(avatar, photo, 96);
        }
        avatar.setOnClickListener(v -> host.avatarClicked());
        String accName = host.accountName();
        a11y(avatar, accName == null || accName.isEmpty()
                ? "Akun dan Pengaturan"
                : "Akun " + accName + ", buka Pengaturan", null);
        row.addView(avatar, new LinearLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40)));
        expandTouch(avatar);
        return row;
    }

    public static View loading(Host host, String label) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(ctx, 24), dp(ctx, 48), dp(ctx, 24), dp(ctx, 48));
        Spinner spinner = new Spinner(ctx, p.muted);
        col.addView(spinner, new LinearLayout.LayoutParams(dp(ctx, 26), dp(ctx, 26)));
        TextView t = text(ctx, label == null ? "Memuat…" : label, 15, false, p.muted);
        t.setAccessibilityLiveRegion(
                View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 14);
        col.addView(t, lp);
        return col;
    }

    public static View empty(Host host, String label, Runnable retry) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(dp(ctx, 24), dp(ctx, 48), dp(ctx, 24), dp(ctx, 48));
        TextView t = text(ctx, label == null ? "Tidak ada isi." : label,
                15, false, p.muted);
        t.setGravity(Gravity.CENTER);
        col.addView(t);
        if (retry != null) {
            TextView btn = text(ctx, "Coba lagi", 15, true, ACCENT);
            btn.setPadding(dp(ctx, 18), dp(ctx, 12), dp(ctx, 18), dp(ctx, 12));
            btn.setMinHeight(dp(ctx, 48));
            btn.setGravity(Gravity.CENTER);
            a11y(btn, "Coba lagi", null);
            btn.setOnClickListener(v -> retry.run());
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(ctx, 10);
            col.addView(btn, lp);
        }
        return col;
    }

    public static class Spinner extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public Spinner(Context ctx, int color) {
            super(ctx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (getWidth() <= 0 || getHeight() <= 0) return;
            float d = getResources().getDisplayMetrics().density;
            paint.setStrokeWidth(2.2f * d);
            float inset = 3f * d;
            RectF rect = new RectF(inset, inset,
                    getWidth() - inset, getHeight() - inset);
            float rot = (System.currentTimeMillis() % 800) / 800f * 360f;
            canvas.drawArc(rect, rot, 265, false, paint);
            if (getVisibility() == View.VISIBLE && isAttachedToWindow()) {
                postInvalidateDelayed(30);
            }
        }
    }

    static String fmtDur(int sec) {
        sec = Math.max(0, sec);
        int m = sec / 60, s = sec % 60;
        return m + ":" + (s < 10 ? "0" : "") + s;
    }

    static String captionOf(Api.Item item) {
        if (item == null) return "";
        if (item.subtitle != null && !item.subtitle.isEmpty()) return item.subtitle;
        String artist = item.artist == null ? "" : item.artist;
        switch (item.kind == null ? "" : item.kind) {
            case "song": return artist.isEmpty() ? "Lagu" : "Lagu • " + artist;
            case "album": return artist.isEmpty() ? "Album" : "Album • " + artist;
            case "artist": return "Artis";
            case "playlist": return "Playlist";
            case "podcast": return "Podcast";
            case "mix": return artist.isEmpty() ? "Mix" : artist;
            default: return artist;
        }
    }

    static String nzTitle2(Api.Section section) {
        return section == null || section.title == null
                ? "" : section.title;
    }

    static String nzTitle(Api.Item item) {
        return item == null || item.title == null ? "" : item.title;
    }

    /** Item benar-benar lagu yang bisa dibuka menu lagunya. */
    public static boolean isSongItem(Api.Item item) {
        return item != null && "song".equals(item.kind)
                && item.videoId != null && !item.videoId.isEmpty();
    }

    /** Song row: cover, title/artist, duration, three-dot with edge gap. */
    public static View songRow(Host host, Api.Item item,
                               List<Api.Item> context, boolean showDots) {
        return songRow(host, item, context, showDots, false);
    }

    /**
     * paged=true: row inside a swipeable Beranda page. v1.0.10: the
     * three-dot sat ~68dp from the next page's peeking cover (page
     * margin + row paddings stacked up) — Denny asked for a much
     * tighter gap. Paged rows drop the right padding and use a
     * narrower dot button so the dots sit close to the peek, while
     * normal list rows keep their comfortable edge gap.
     */
    public static View songRow(Host host, Api.Item item,
                               List<Api.Item> context, boolean showDots,
                               boolean paged) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 20), dp(ctx, 6),
                dp(ctx, paged ? 0 : 20), dp(ctx, 6));
        RoundImage cover = new RoundImage(ctx, 8);
        cover.setBackgroundColor(p.surface2);
        Img.load(cover, item.thumbnail, 120);
        row.addView(cover, new LinearLayout.LayoutParams(dp(ctx, 50), dp(ctx, 50)));
        LinearLayout meta = new LinearLayout(ctx);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = dp(ctx, 12);
        boolean current = PlayerService.currentSong() != null
                && item.videoId != null
                && item.videoId.equals(PlayerService.currentSong().videoId);
        meta.addView(oneLine(text(ctx, item.title, 15.5f, false,
                current ? ACCENT : p.text)));
        meta.addView(oneLine(text(ctx,
                item.artist == null || item.artist.isEmpty()
                        ? captionOf(item) : item.artist,
                13.5f, false, p.muted)));
        row.addView(meta, metaLp);
        if (item.durationSec > 0) {
            TextView dur = text(ctx, fmtDur(item.durationSec), 13, false, p.muted);
            row.addView(dur);
        }
        if (showDots) {
            FrameLayout dots = new FrameLayout(ctx);
            IconView icon = new IconView(ctx, IconView.DOTS);
            icon.setIconColor(p.muted);
            dots.addView(icon, centered(dp(ctx, 20), dp(ctx, 20)));
            a11y(dots, "Menu lagu " + nzTitle(item), null);
            dots.setOnClickListener(v -> host.songMenu(item.toSong()));
            expandTouch(dots);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    dp(ctx, paged ? 30 : 40), dp(ctx, 44));
            dlp.leftMargin = dp(ctx, paged ? 2 : 4);
            row.addView(dots, dlp);
        }
        row.setOnClickListener(v -> host.playItem(item, context));
        a11y(row, nzTitle(item)
                + (item.artist == null || item.artist.isEmpty()
                        ? "" : ", " + item.artist),
                current ? Boolean.TRUE : null);
        // v1.7.0 (Denny): rows that already have a three-dot open
        // the pop-up from the dots only, no long-press. Long-press
        // pop-up stays only where there is no three-dot, and
        // only for a real song (bukan album/artis/playlist).
        if (!showDots && isSongItem(item)) {
            row.setOnLongClickListener(v -> {
                host.songMenuLong(item.toSong());
                return true;
            });
        }
        return row;
    }

    /** Large square (or round for artists) card, title+caption 1 line. */
    public static View itemCard(Host host, Api.Item item, boolean round,
                                int widthDp) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        int w = dp(ctx, widthDp);
        FrameLayout coverWrap = new FrameLayout(ctx);
        RoundImage cover = new RoundImage(ctx, round ? 999 : 14);
        cover.setBackgroundColor(p.surface2);
        Img.load(cover, item.thumbnail, Math.max(160, widthDp * 2));
        coverWrap.addView(cover, new FrameLayout.LayoutParams(w, w));
        // Denny: tombol play kecil di kartu Beranda dihilangkan;
        // ketuk kartu tetap membuka halamannya seperti biasa.
        col.addView(coverWrap, new LinearLayout.LayoutParams(w, w));
        TextView title = oneLine(text(ctx, item.title, 15, false, p.text));
        title.setTypeface(font(ctx, 700));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                w, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(ctx, 8);
        if (round) title.setGravity(Gravity.CENTER);
        col.addView(title, tlp);
        TextView cap = oneLine(text(ctx, captionOf(item), 13, false, p.muted));
        if (round) cap.setGravity(Gravity.CENTER);
        col.addView(cap, new LinearLayout.LayoutParams(
                w, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.setLayoutParams(new LinearLayout.LayoutParams(
                w, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.setOnClickListener(v -> host.openItem(item));
        a11y(col, nzTitle(item) + ", " + captionOf(item), null);
        // v1.3.0 (Denny): cards without a three-dot can be
        // long-pressed for the same pop-up -- lagu saja.
        // Album/EP/single/artis/playlist/podcast tidak lagi
        // membuka menu lagu rusak (Putar/Favorit untuk item
        // tanpa videoId); ketuk biasa membuka halamannya.
        if (isSongItem(item)) {
            col.setOnLongClickListener(v -> {
                host.songMenuLong(item.toSong());
                return true;
            });
        }
        return col;
    }

    /**
     * Section: header (title + optional subtitle) + content.
     * cards=true -> horizontal card shelf; otherwise song sections use
     * paged 4-row pages with next-page peek + dots, mixed sections use
     * a card shelf.
     */
    public static View sectionView(Host host, Api.Section section,
                                   boolean cards) {
        return sectionView(host, section, cards, null, 1);
    }

    /**
     * chevronClick != null: tulisan "Lihat Semua" 16sp
     * seperti aksi section di tab Perpus, di ujung kanan
     * dan sejajar tengah judul section; klik membuka
     * halaman semua kartu. Simbol \u203a lama terasa
     * kebesaran di HP Denny. cardRows=2: kartu 2 baris
     * geser samping (Album & single Rilis baru).
     */
    public static View sectionView(Host host, Api.Section section,
                                   boolean cards, Runnable chevronClick,
                                   int cardRows) {
        return sectionView(host, section, cards, chevronClick,
                cardRows, null, 0);
    }

    /**
     * Aksi section "Lihat Semua": tulisan 16sp normal
     * warna teks tema, persis ukuran/gaya aksi section
     * di tab Perpus, di ujung kanan judul dan sejajar
     * tengahnya. Satu komponen untuk Beranda, Rilis
     * baru, dan Cari; perilaku klik tidak berubah.
     * Nama metode lama dipertahankan supaya pemanggil
     * dan perilaku kliknya tidak berubah.
     */
    public static View sectionChevron(Host host,
                                      Runnable click) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        TextView seeAll = text(ctx, "Lihat Semua", 16,
                false, p.text);
        seeAll.setGravity(Gravity.CENTER_VERTICAL);
        seeAll.setIncludeFontPadding(false);
        seeAll.setPadding(dp(ctx, 12), dp(ctx, 4), 0, dp(ctx, 4));
        seeAll.setContentDescription("Lihat Semua");
        if (click != null) {
            seeAll.setOnClickListener(v -> click.run());
        }
        seeAll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 34)));
        expandTouch(seeAll);
        return seeAll;
    }

    /**
     * seeAllTextClick != null: tulisan "Lihat semua" di ujung
     * kanan judul section (halaman artis, Denny: jangan
     * simbol). frontLimit > 0: yang tampil di depan dibatasi
     * sebanyak itu, sisanya lewat Lihat semua.
     */
    public static View sectionView(Host host, Api.Section section,
                                   boolean cards, Runnable chevronClick,
                                   int cardRows,
                                   Runnable seeAllTextClick,
                                   int frontLimit) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wrapLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wrapLp.topMargin = dp(ctx, 26);
        wrap.setLayoutParams(wrapLp);

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(ctx, 20), 0, dp(ctx, 20), dp(ctx, 12));
        if (chevronClick != null || seeAllTextClick != null) {
            LinearLayout titleRow = new LinearLayout(ctx);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            TextView titleTv = oneLine(text(ctx, section.title, 22,
                    true, p.text));
            titleTv.setGravity(Gravity.CENTER_VERTICAL);
            titleTv.setIncludeFontPadding(false);
            titleRow.addView(titleTv, new LinearLayout.LayoutParams(0,
                    dp(ctx, 34), 1f));
            if (chevronClick != null) {
                titleRow.addView(sectionChevron(host, chevronClick));
            } else {
                // Halaman artis: tulisan Lihat semua di ujung
                // judul section, sejajar tengah judulnya.
                TextView seeAll = text(ctx, "Lihat semua", 16,
                        false, ACCENT);
                seeAll.setGravity(Gravity.CENTER_VERTICAL);
                seeAll.setIncludeFontPadding(false);
                seeAll.setPadding(dp(ctx, 16), 0, 0, 0);
                a11y(seeAll, "Lihat semua " + nzTitle2(section), null);
                seeAll.setOnClickListener(
                        v -> seeAllTextClick.run());
                expandTouch(seeAll);
                titleRow.addView(seeAll,
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                dp(ctx, 34)));
            }
            head.addView(titleRow);
        } else {
            head.addView(oneLine(text(ctx, section.title, 22, true,
                    p.text)));
        }
        if (section.subtitle != null && !section.subtitle.isEmpty()) {
            head.addView(oneLine(text(ctx, section.subtitle, 13, true, p.muted)));
        }
        wrap.addView(head);

        List<Api.Item> items = section.items == null
                ? new ArrayList<>() : section.items;
        if (frontLimit > 0 && items.size() > frontLimit) {
            items = new ArrayList<>(items.subList(0, frontLimit));
        }
        long songs = 0;
        for (Api.Item i : items) if (isSongItem(i)) songs++;
        // Rak campuran: item bukan lagu tidak boleh dibuang
        // diam-diam oleh rak lagu paged; tampilkan semua
        // sebagai kartu yang bisa digeser.
        boolean songShelf = !cards && songs == items.size()
                && !items.isEmpty();
        if (songShelf) {
            wrap.addView(pagedSongs(host, items));
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(ctx, 20), 0, dp(ctx, 20), dp(ctx, 2));
            if (cardRows >= 2) {
                // 2 baris kartu geser samping, kartu berikut
                // mengintip di tepi kanan kedua baris.
                // Semua kartu terjangkau dengan geser samping;
                // tidak lagi berhenti di 24 tanpa jalan lanjut.
                int cap = items.size();
                for (int i = 0; i < cap; i += 2) {
                    LinearLayout colPair = new LinearLayout(ctx);
                    colPair.setOrientation(LinearLayout.VERTICAL);
                    for (int r = 0; r < 2 && i + r < cap; r++) {
                        Api.Item item = items.get(i + r);
                        View card = itemCard(host, item,
                                "artist".equals(item.kind), 128);
                        if (section.videoShelf) {
                            card.setOnClickListener(v ->
                                    host.playVideoAsAudio(item));
                        }
                        LinearLayout.LayoutParams clp =
                                (LinearLayout.LayoutParams)
                                        card.getLayoutParams();
                        if (r > 0) clp.topMargin = dp(ctx, 16);
                        colPair.addView(card);
                    }
                    LinearLayout.LayoutParams plp =
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    if (i > 0) plp.leftMargin = dp(ctx, 14);
                    row.addView(colPair, plp);
                }
            } else {
                int shown = 0;
                for (Api.Item item : items) {
                    shown++;
                    View card = itemCard(host, item,
                            "artist".equals(item.kind), 158);
                    if (section.videoShelf) {
                        card.setOnClickListener(v ->
                                host.playVideoAsAudio(item));
                    }
                    LinearLayout.LayoutParams clp =
                            (LinearLayout.LayoutParams)
                                    card.getLayoutParams();
                    if (shown > 1) clp.leftMargin = dp(ctx, 14);
                    row.addView(card);
                }
            }
            hsv.addView(row);
            wrap.addView(hsv);
        }
        return wrap;
    }

    /** 4 rows per page, swipe sideways, next covers peek at right edge. */
    public static View pagedSongs(Host host, List<Api.Item> items) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        // Semua item tampil: lagu sebagai baris lagu, item
        // lain (album/artis/playlist) sebagai baris yang
        // membuka halamannya -- tidak dibuang dari rak
        // campuran. Konteks antrean tetap lagu saja.
        List<Api.Item> songs = items;
        List<Api.Item> queue = new ArrayList<>();
        for (Api.Item i : items) if (isSongItem(i)) queue.add(i);
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout pages = new LinearLayout(ctx);
        pages.setOrientation(LinearLayout.HORIZONTAL);
        pages.setPadding(0, 0, dp(ctx, 20), 0);
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        // v1.0.10: wider page (was screen-64) so the row's three-dot
        // sits close to the next page's peeking cover (~26dp of cover
        // visible at the right edge, dot-to-peek gap roughly halved).
        int pageW = screenW - dp(ctx, 46); // peek of next page covers
        int rowsPerPage = 4;
        int pageCount = (songs.size() + rowsPerPage - 1) / rowsPerPage;
        for (int pg = 0; pg < pageCount; pg++) {
            LinearLayout page = new LinearLayout(ctx);
            page.setOrientation(LinearLayout.VERTICAL);
            for (int r = 0; r < rowsPerPage; r++) {
                int idx = pg * rowsPerPage + r;
                if (idx >= songs.size()) break;
                Api.Item rowItem = songs.get(idx);
                View rowView = songRow(host, rowItem, queue, true, true);
                if (!isSongItem(rowItem)) {
                    rowView.setOnClickListener(
                            v -> host.openItem(rowItem));
                }
                page.addView(rowView);
            }
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    pageW, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (pg > 0) plp.leftMargin = 0;
            pages.addView(page, plp);
        }
        hsv.addView(pages);
        wrap.addView(hsv);
        if (pageCount > 1) {
            LinearLayout dots = new LinearLayout(ctx);
            dots.setOrientation(LinearLayout.HORIZONTAL);
            dots.setGravity(Gravity.CENTER);
            dots.setPadding(0, dp(ctx, 8), 0, 0);
            List<View> dotViews = new ArrayList<>();
            for (int i = 0; i < pageCount; i++) {
                View d = new View(ctx);
                d.setBackground(rounded(i == 0 ? p.text : p.line, dp(ctx, 3)));
                LinearLayout.LayoutParams dlp =
                        new LinearLayout.LayoutParams(dp(ctx, 6), dp(ctx, 6));
                if (i > 0) dlp.leftMargin = dp(ctx, 6);
                dots.addView(d, dlp);
                dotViews.add(d);
            }
            hsv.setOnScrollChangeListener((v, x, y, ox, oy) -> {
                int page = Math.round((float) x / Math.max(1, pageW));
                page = Math.max(0, Math.min(pageCount - 1, page));
                for (int i = 0; i < dotViews.size(); i++) {
                    dotViews.get(i).setBackground(
                            rounded(i == page ? p.text : p.line, dp(ctx, 3)));
                }
            });
            wrap.addView(dots);
        }
        return wrap;
    }

    /**
     * Pull-to-refresh for a ScrollView: glass circle indicator that
     * follows the pull, spins while refreshing. Scroll must be at top.
     */
    public static void pullRefresh(Host host, ScrollView scroll,
                                   Runnable onRefresh) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        FrameLayout parent = scroll.getParent() instanceof FrameLayout
                ? (FrameLayout) scroll.getParent() : null;
        if (parent == null) return;
        FrameLayout indicator = new FrameLayout(ctx);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(p.surface);
        bg.setStroke(Math.max(1, dp(ctx, 1)), p.line);
        indicator.setBackground(bg);
        indicator.setElevation(dp(ctx, 6));
        Spinner spinner = new Spinner(ctx, p.muted);
        indicator.addView(spinner, centered(dp(ctx, 20), dp(ctx, 20)));
        FrameLayout.LayoutParams ilp =
                new FrameLayout.LayoutParams(dp(ctx, 40), dp(ctx, 40));
        ilp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        ilp.topMargin = host.insetTop() + dp(ctx, 8);
        indicator.setLayoutParams(ilp);
        indicator.setAlpha(0f);
        indicator.setTranslationY(-dp(ctx, 56));
        parent.addView(indicator);

        final float[] startY = {0f};
        final boolean[] pulling = {false};
        final boolean[] refreshing = {false};
        scroll.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startY[0] = e.getRawY();
                    pulling[0] = scroll.getScrollY() <= 0;
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (!pulling[0] || refreshing[0] || scroll.getScrollY() > 0) {
                        return false;
                    }
                    float dy = e.getRawY() - startY[0];
                    if (dy > dp(ctx, 12)) {
                        float pull = Math.min(dp(ctx, 84), dy * 0.55f);
                        indicator.setAlpha(Math.min(1f, pull / dp(ctx, 56)));
                        indicator.setTranslationY(-dp(ctx, 56) + pull);
                        return true;
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = e.getRawY() - startY[0];
                    boolean trigger = pulling[0] && !refreshing[0]
                            && scroll.getScrollY() <= 0 && dy > dp(ctx, 96);
                    pulling[0] = false;
                    if (trigger) {
                        refreshing[0] = true;
                        indicator.animate().alpha(1f)
                                .translationY(dp(ctx, 12)).setDuration(180).start();
                        try { onRefresh.run(); } catch (Throwable ignored) {}
                        indicator.postDelayed(() -> {
                            refreshing[0] = false;
                            indicator.animate().alpha(0f)
                                    .translationY(-dp(ctx, 56))
                                    .setDuration(260).start();
                        }, 1400);
                    } else {
                        indicator.animate().alpha(0f)
                                .translationY(-dp(ctx, 56)).setDuration(220).start();
                    }
                    return trigger;
                }
                default:
                    return false;
            }
        });
    }
}
