package com.denny.music;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.graphics.Outline;
import android.graphics.Rect;
import android.os.Build;
import android.view.MotionEvent;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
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

    /** Warna aksen global (Pengaturan > Tampilan).
     *  Bawaan persis pink lama; refreshAccent() membaca
     *  pilihan tersimpan. Warna seekbar pemutar TIDAK
     *  memakai ini (konstanta sendiri di PlayerActivity),
     *  jadi mengganti aksen tidak mengubah seekbar. */
    public static volatile int ACCENT = 0xFFFA2D55;

    private static final int[] ACCENT_CHOICES = {
            0xFFFA2D55, 0xFF8B5CF6, 0xFF3B82F6,
            0xFF22C55E, 0xFFF97316, 0xFFEC4899};

    /** Terapkan pilihan warna aksen tersimpan ke ACCENT.
     *  Dipanggil tiap Activity saat dibuat + sesudah
     *  pilihan diganti di Pengaturan. */
    public static void refreshAccent(Context ctx) {
        try {
            int sel = ctx.getSharedPreferences(
                    SettingsActivity.PREFS, Context.MODE_PRIVATE)
                    .getInt("accent", 0);
            if (sel < 0 || sel >= ACCENT_CHOICES.length) sel = 0;
            ACCENT = ACCENT_CHOICES[sel];
        } catch (Throwable ignored) {}
    }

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
                muted = 0xFF6B6B70; // kontras teks redup terang >=4,5:1 di putih/surface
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

    // ---- animasi masuk/kembali halaman (Denny, Beta
    // v1.29.32): SEMUA halaman seperti subhalaman
    // Pengaturan -- halaman baru meluncur dari kanan
    // 320ms decelerate, halaman lama bergeser 25% ke
    // kiri dan meredup (alpha 0,55), kembali terbalik
    // persis. Kurangi animasi = tanpa animasi sama
    // sekali (sama seperti Pengaturan), bukan
    // dipersingkat. Rebuild/resume biasa tidak memanggil
    // helper ini, jadi tidak beranimasi.
    //
    // Animasi level KONTEN, bukan jendela: dock + mini
    // bar tetap diam di tempatnya (aturan v1.2.0) dan
    // morph pemutar tidak disentuh. Antar-activity
    // jendela halaman baru translusen + lapisan redup
    // (dim) di belakang kontennya, jadi halaman lama
    // terlihat meredup di sisi kiri selagi halaman baru
    // meluncur; halaman lama sendiri tidak bisa digeser
    // dari activity lain, redupnya yang meniru. Di dalam
    // satu activity (overlay tab) halaman lama benar-
    // benar bergeser 25% + meredup.
    public static final long PAGE_ANIM_MS = 320L;

    public static boolean pageAnimEnabled(Context ctx) {
        return !reduceAnimations(ctx);
    }

    /** Matikan animasi jendela sistem untuk halaman yang
     *  meluncur sendiri level konten (Beta v1.29.33).
     *  overridePendingTransition saja tidak cukup di
     *  Android 14+: sistem masih bisa meluncurkan
     *  jendelanya sendiri, jadi isi halaman bergerak dua
     *  kali (jendela + konten) sedangkan latarnya tertinggal
     *  sebagai bidang kosong berwarna di sisi kiri --
     *  persis video Denny di album Lemonade Mouth kuning.
     *  API 34+ memakai overrideActivityTransition untuk
     *  buka DAN tutup; di bawahnya cara lama. Dipanggil
     *  di onCreate (buka) dan finish (tutup) tiap halaman
     *  antar-activity: Detail, Pengaturan, Login, WebLogin.
     *  Pemutar tidak disentuh (morph-nya sendiri). */
    public static void noWindowTransition(Activity a) {
        if (a == null) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                a.overrideActivityTransition(
                        Activity.OVERRIDE_TRANSITION_OPEN, 0, 0);
                a.overrideActivityTransition(
                        Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0);
            } else {
                a.overridePendingTransition(0, 0);
            }
        } catch (Throwable ignored) {}
    }

    /** Snapshot halaman sebagai SATU bitmap yang meluncur
     *  menutupi halaman aslinya selama luncuran (Beta
     *  v1.29.35). Akar bidang merah/kuning kosong di video
     *  Denny: latar blur + gradasi halaman detail adalah
     *  lapisan kompositor terpisah dari isi scroll-nya
     *  (clipChildren=false, bgBlur diskala 1,18, backdrop
     *  frosted), dan lapisan hardware v1.29.33 hanya
     *  menangkap latarnya saja -- isi hilang, bidang
     *  berwarna tertinggal meluncur sendiri di atas grid.
     *  Bitmap tidak bisa terpisah: latar, cover, judul,
     *  daftar lagu, dan tombol meluncur sebagai satu
     *  gambar utuh persis seperti subhalaman Pengaturan.
     *  Halaman asli tetap meluncur di bawahnya dengan
     *  nilai yang sama (backdrop frosted dock tetap
     *  mengikuti), snapshot dibuang begitu mendarat /
     *  dibatalkan, jadi tampilan diam (lebur hero, video
     *  cover, clipChildren=false) persis seperti
     *  sebelumnya. Halaman yang belum ter-layout (root
     *  Pengaturan/overlay baru) atau induknya bukan
     *  FrameLayout tidak di-snapshot: halaman opak polos
     *  seperti itu sudah bersih tanpa snapshot. */
    private static class PageSnap {
        ImageView img;
        Bitmap bmp;
        void cleanup() {
            try {
                if (img != null
                        && img.getParent() instanceof ViewGroup) {
                    ((ViewGroup) img.getParent()).removeView(img);
                }
            } catch (Throwable ignored) {}
            img = null;
            if (bmp != null) {
                try { bmp.recycle(); } catch (Throwable ignored) {}
                bmp = null;
            }
        }
    }

    private static PageSnap pageSnapshot(Context ctx, View v,
                                         float startX,
                                         float startAlpha) {
        try {
            if (v == null
                    || !(v.getParent() instanceof FrameLayout)) {
                return null;
            }
            int w = v.getWidth(), h = v.getHeight();
            if (w <= 0 || h <= 0
                    || (long) w * h > 12000000L) return null;
            Bitmap bmp = Bitmap.createBitmap(w, h,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.clipRect(0, 0, w, h);
            v.draw(canvas);
            FrameLayout parent = (FrameLayout) v.getParent();
            ImageView img = new ImageView(ctx);
            img.setScaleType(ImageView.ScaleType.FIT_XY);
            img.setImageBitmap(bmp);
            img.setClickable(false);
            img.setFocusable(false);
            img.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            img.setTranslationX(startX);
            img.setAlpha(startAlpha);
            FrameLayout.LayoutParams lp =
                    new FrameLayout.LayoutParams(w, h);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = v.getLeft();
            lp.topMargin = v.getTop();
            parent.addView(img, parent.indexOfChild(v) + 1, lp);
            PageSnap snap = new PageSnap();
            snap.img = img;
            snap.bmp = bmp;
            return snap;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void pageSnapAnimate(PageSnap snap, float toX,
                                        Float toAlpha) {
        if (snap == null || snap.img == null) return;
        android.view.ViewPropertyAnimator a = snap.img.animate()
                .translationX(toX)
                .setDuration(PAGE_ANIM_MS)
                .setInterpolator(pageInterpolator());
        if (toAlpha != null) a.alpha(toAlpha);
        a.start();
    }

    /** Selama luncuran halaman dipotong persis di tepi
     *  halamannya: bgBlur yang diskala 1,18 dan isi
     *  clipChildren=false tidak boleh menjulur ke sisi
     *  kiri halaman yang sedang pergi/masuk (bidang
     *  berwarna tertinggal di atas halaman lama).
     *  Keadaan clip asli dipulihkan sesudahnya. */
    private static Runnable pageClipOn(View... views) {
        final java.util.ArrayList<Object[]> saved =
                new java.util.ArrayList<>();
        if (views != null) {
            for (View v : views) {
                if (v instanceof ViewGroup) {
                    ViewGroup g = (ViewGroup) v;
                    saved.add(new Object[]{g,
                            g.getClipChildren(),
                            g.getClipToPadding()});
                    g.setClipChildren(true);
                    g.setClipToPadding(true);
                }
            }
        }
        return () -> {
            for (Object[] s : saved) {
                ViewGroup g = (ViewGroup) s[0];
                g.setClipChildren((Boolean) s[1]);
                g.setClipToPadding((Boolean) s[2]);
            }
        };
    }

    private static View[] pageClipViews(View main,
                                        View... under) {
        java.util.ArrayList<View> out =
                new java.util.ArrayList<>();
        if (main != null) out.add(main);
        if (under != null) {
            for (View u : under) if (u != null) out.add(u);
        }
        return out.toArray(new View[0]);
    }

    /** Lapisan redup halaman lama (alpha 0,45 = halaman
     *  lama terlihat 0,55). Tidak menerima sentuhan. */
    public static View pageDim(Context ctx) {
        View dim = new View(ctx);
        dim.setBackgroundColor(0xFF000000);
        dim.setAlpha(0f);
        dim.setClickable(false);
        dim.setFocusable(false);
        dim.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return dim;
    }

    /** Penahan sentuhan transparan selama halaman
     *  meluncur masuk/keluar antar-activity: ketukan di
     *  tengah luncuran tidak membuka halaman lain /
     *  memutar lagu dari halaman yang sedang pergi. */
    public static View pageBlocker(Context ctx) {
        View blocker = new View(ctx);
        blocker.setClickable(true);
        blocker.setFocusable(false);
        blocker.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return blocker;
    }

    private static int pageWidth(Context ctx, View v) {
        int w = v == null ? 0 : v.getWidth();
        if (w <= 0 && ctx != null) {
            w = ctx.getResources().getDisplayMetrics()
                    .widthPixels;
        }
        return Math.max(1, w);
    }

    private static android.view.animation.Interpolator
            pageInterpolator() {
        return new android.view.animation
                .DecelerateInterpolator(1.6f);
    }

    /** Akhir animasi hanya jalan bila tidak dibatalkan
     *  animasi berikutnya (mis. kembali di tengah
     *  luncuran masuk membatalkan akhir masuknya). */
    private static void pageAnimEnd(View v,
                                    final Runnable end,
                                    final Runnable cleanup) {
        final boolean[] cancelled = {false};
        v.animate().setListener(
                new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationCancel(
                    android.animation.Animator a) {
                cancelled[0] = true;
            }
            @Override public void onAnimationEnd(
                    android.animation.Animator a) {
                v.animate().setListener(null);
                // Snapshot + clip dibuang walau dibatalkan:
                // animasi berikutnya memasangnya lagi
                // sesudah cancel ini, jadi tidak tertimpa.
                if (cleanup != null) cleanup.run();
                if (!cancelled[0] && end != null) end.run();
            }
        });
    }

    // Beta v1.29.36: SATU ValueAnimator mengemudi
    // snapshot + halaman asli + halaman lama + dim dari
    // fraksi yang sama, dan luncuran baru mulai sesudah
    // layout pertama (OnPreDraw) supaya snapshot MASUK
    // benar-benar terambil -- sebelumnya pageEnter
    // dipanggil sebelum layout (width 0), snapshot null,
    // halaman masuk utuh seketika tanpa meluncur, dan
    // dua ViewPropertyAnimator terpisah membuat tepi
    // snapshot/halaman bisa berpisah. Halaman lama juga
    // di-snapshot (anak-anak pageWrap di ExplorePages
    // tidak lagi bergeser sendiri-sendiri). Snapshot
    // memudar 90ms sesudah mendarat supaya isi yang
    // tiba selama luncuran (tahap hero artis/render)
    // terungkap sebagai crossfade, bukan pop.
    private static final WeakHashMap<View,
            android.animation.ValueAnimator> PAGE_ANIMS =
            new WeakHashMap<>();
    private static final WeakHashMap<View, Integer>
            PAGE_GEN = new WeakHashMap<>();

    private static int pageGenNext(View v) {
        Integer g = PAGE_GEN.get(v);
        int next = (g == null ? 0 : g) + 1;
        PAGE_GEN.put(v, next);
        return next;
    }

    public static void pageAnimCancel(View v) {
        if (v == null) return;
        pageGenNext(v);
        android.animation.ValueAnimator a =
                PAGE_ANIMS.remove(v);
        if (a != null) a.cancel();
        v.animate().cancel();
    }

    private static float lerp(float a, float b, float f) {
        return a + (b - a) * f;
    }

    /** mode: 0 masuk, 1 keluar, 2 kembali-tampil. */
    private static void pageAnim(final Context ctx,
            final View main, final View dim,
            final Runnable end, final View[] under,
            final int mode) {
        if (main == null) {
            if (end != null) end.run();
            return;
        }
        final int w = pageWidth(ctx, main);
        pageAnimCancel(main);
        if (dim != null) dim.animate().cancel();
        final java.util.ArrayList<View> unders =
                new java.util.ArrayList<>();
        if (under != null) {
            for (View u : under) {
                if (u != null && u != main
                        && !unders.contains(u)) {
                    unders.add(u);
                    u.animate().cancel();
                }
            }
        }
        final float mainFromX = mode == 0 ? w
                : mode == 2 ? -w * 0.25f
                : main.getTranslationX();
        final float mainToX = mode == 1 ? w : 0f;
        final float mainFromA = mode == 2 ? 0.55f
                : mode == 0 ? 1f : main.getAlpha();
        final float mainToA = 1f;
        final float dimFrom = dim == null ? 0f
                : mode == 0 ? 0f : dim.getAlpha();
        final float dimTo = mode == 0 ? 0.45f : 0f;
        final float[] underFromX = new float[unders.size()];
        final float[] underToX = new float[unders.size()];
        final float[] underFromA = new float[unders.size()];
        final float[] underToA = new float[unders.size()];
        for (int i = 0; i < unders.size(); i++) {
            View u = unders.get(i);
            underFromX[i] = mode == 0 ? u.getTranslationX()
                    : u.getTranslationX();
            underToX[i] = mode == 0 ? -w * 0.25f : 0f;
            underFromA[i] = u.getAlpha();
            underToA[i] = dim == null
                    ? (mode == 0 ? 0.55f : 1f)
                    : underFromA[i];
        }
        Runnable applyFinal = () -> {
            main.setTranslationX(mainToX);
            main.setAlpha(mainToA);
            if (dim != null) dim.setAlpha(dimTo);
            for (int i = 0; i < unders.size(); i++) {
                unders.get(i).setTranslationX(underToX[i]);
                unders.get(i).setAlpha(underToA[i]);
            }
        };
        if (!pageAnimEnabled(ctx)) {
            applyFinal.run();
            if (end != null) end.run();
            return;
        }
        // Keadaan awal dipasang sebelum frame pertama:
        // halaman masuk di luar kanan, tidak ada flash.
        main.setTranslationX(mainFromX);
        main.setAlpha(mainFromA);
        if (dim != null) dim.setAlpha(dimFrom);
        for (int i = 0; i < unders.size(); i++) {
            unders.get(i).setTranslationX(underFromX[i]);
            unders.get(i).setAlpha(underFromA[i]);
        }
        final int gen = pageGenNext(main);
        final boolean[] started = {false};
        Runnable start = () -> {
            if (started[0]) return;
            started[0] = true;
            Integer g = PAGE_GEN.get(main);
            if (g == null || g != gen) return;
            final Runnable unclip = pageClipOn(
                    pageClipViews(main,
                            unders.toArray(new View[0])));
            final java.util.ArrayList<PageSnap> snaps =
                    new java.util.ArrayList<>();
            final java.util.ArrayList<PageSnap> underSnaps =
                    new java.util.ArrayList<>();
            for (int i = 0; i < unders.size(); i++) {
                PageSnap sn = pageSnapshot(ctx,
                        unders.get(i), underFromX[i],
                        underFromA[i]);
                underSnaps.add(sn);
                if (sn != null) snaps.add(sn);
            }
            final PageSnap mainSnap = pageSnapshot(ctx,
                    main, mainFromX, mainFromA);
            if (mainSnap != null) snaps.add(mainSnap);
            final boolean[] cancelled = {false};
            android.animation.ValueAnimator anim =
                    android.animation.ValueAnimator
                            .ofFloat(0f, 1f);
            anim.setDuration(PAGE_ANIM_MS);
            anim.setInterpolator(pageInterpolator());
            anim.addUpdateListener(a -> {
                float f = (Float) a.getAnimatedValue();
                float mx = lerp(mainFromX, mainToX, f);
                float ma = lerp(mainFromA, mainToA, f);
                main.setTranslationX(mx);
                main.setAlpha(ma);
                if (mainSnap != null
                        && mainSnap.img != null) {
                    mainSnap.img.setTranslationX(mx);
                    mainSnap.img.setAlpha(ma);
                }
                if (dim != null) {
                    dim.setAlpha(lerp(dimFrom, dimTo, f));
                }
                for (int i = 0; i < unders.size(); i++) {
                    float ux = lerp(underFromX[i],
                            underToX[i], f);
                    float ua = lerp(underFromA[i],
                            underToA[i], f);
                    unders.get(i).setTranslationX(ux);
                    unders.get(i).setAlpha(ua);
                    PageSnap sn = underSnaps.get(i);
                    if (sn != null && sn.img != null) {
                        sn.img.setTranslationX(ux);
                        sn.img.setAlpha(ua);
                    }
                }
            });
            anim.addListener(new android.animation
                    .AnimatorListenerAdapter() {
                @Override public void onAnimationCancel(
                        android.animation.Animator a) {
                    cancelled[0] = true;
                }
                @Override public void onAnimationEnd(
                        android.animation.Animator a) {
                    PAGE_ANIMS.remove(main);
                    if (cancelled[0]) {
                        for (PageSnap sn : snaps) {
                            sn.cleanup();
                        }
                        unclip.run();
                        return;
                    }
                    applyFinal.run();
                    if (mode == 1 || snaps.isEmpty()) {
                        for (PageSnap sn : snaps) {
                            sn.cleanup();
                        }
                        unclip.run();
                        if (end != null) end.run();
                        return;
                    }
                    // Mendarat: snapshot memudar singkat
                    // mengungkap isi terbaru (tahap hero
                    // berikutnya) tanpa pop.
                    final int[] left = {snaps.size()};
                    for (PageSnap sn : snaps) {
                        if (sn.img == null) {
                            sn.cleanup();
                            if (--left[0] == 0) {
                                unclip.run();
                                if (end != null) end.run();
                            }
                            continue;
                        }
                        sn.img.animate().alpha(0f)
                                .setDuration(90L)
                                .withEndAction(() -> {
                                    sn.cleanup();
                                    if (--left[0] == 0) {
                                        unclip.run();
                                        if (end != null) {
                                            end.run();
                                        }
                                    }
                                }).start();
                    }
                }
            });
            PAGE_ANIMS.put(main, anim);
            anim.start();
        };
        // Tunggu layout pertama sebelum snapshot+start:
        // view masuk yang belum ter-layout (width 0)
        // dulu membuat snapshot null dan luncuran
        // tertelan. Halaman sudah di luar layar, jadi
        // menunggu satu pre-draw tidak menimbulkan flash.
        if (main.getWidth() > 0 && main.getHeight() > 0
                && mode != 0) {
            start.run();
            return;
        }
        try {
            android.view.ViewTreeObserver obs =
                    main.getViewTreeObserver();
            if (obs != null && obs.isAlive()) {
                obs.addOnPreDrawListener(
                        new android.view.ViewTreeObserver
                                .OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        try {
                            android.view.ViewTreeObserver o =
                                    main.getViewTreeObserver();
                            if (o != null && o.isAlive()) {
                                o.removeOnPreDrawListener(
                                        this);
                            }
                        } catch (Throwable ignored) {}
                        start.run();
                        return true;
                    }
                });
                // Jaring pengaman: pre-draw tidak datang
                // (view tidak pernah digambar) -> mulai
                // juga sesudah 120ms, jangan macet.
                main.postDelayed(() -> {
                    if (!started[0]) start.run();
                }, 120L);
                return;
            }
        } catch (Throwable ignored) {}
        main.post(start);
    }

    /** Halaman masuk: entering dari kanan penuh ke
     *  tempatnya; under bergeser 25% ke kiri dan
     *  meredup (alpha sendiri bila dim null, lapisan
     *  dim bila ada). */
    public static void pageEnter(Context ctx, View entering,
                                 View dim, Runnable end,
                                 View... under) {
        pageAnim(ctx, entering, dim, end, under, 0);
    }

    /** Halaman kembali: kebalikan persis pageEnter. */
    public static void pageExit(Context ctx, View exiting,
                                View dim, Runnable end,
                                View... under) {
        pageAnim(ctx, exiting, dim, end, under, 1);
    }

    /** Halaman lama kembali tampil dari geseran 25%
     *  kiri + alpha 0,55 ke tempatnya. */
    public static void pageReturn(Context ctx, View v,
                                  Runnable end) {
        pageAnim(ctx, v, null, end, null, 2);
    }

    /** Halaman lama dipulihkan seketika (overlay ditutup
     *  paksa: ganti akun/rebuild), tanpa animasi. */
    public static void pageUnderReset(View dim,
                                      View... under) {
        if (dim != null) {
            dim.animate().cancel();
            dim.setAlpha(0f);
        }
        if (under != null) {
            for (View u : under) {
                if (u == null) continue;
                pageAnimCancel(u);
                u.setTranslationX(0f);
                if (dim == null) u.setAlpha(1f);
            }
        }
    }

    /** Matikan sentuhan seluruh subtree (halaman yang
     *  sedang meluncur keluar tidak menelan ketukan). */
    public static void disableTouchRecursive(View v) {
        if (v == null) return;
        v.setClickable(false);
        v.setLongClickable(false);
        v.setFocusable(false);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                disableTouchRecursive(g.getChildAt(i));
            }
        }
    }

    public static P palette(boolean dark) { return new P(dark); }

    // ---- ripple sentuh (mock v1.21 #3, disetujui Denny) ----
    //
    // Ripple mengembang dari titik sentuh, terpotong mask
    // mengikuti bentuk elemen (radius sudutnya), memudar
    // saat jari dilepas; warna mengikuti aksen/tema.
    // Selalu dipasang sebagai FOREGROUND: background kustom
    // dan lapisan frosted/glass (backdrop blur + susu di
    // installFrosted, background liquidGlass/frostedBg)
    // tidak disentuh sama sekali, tata letak/warna lain
    // tetap. Ripple hanya hidup saat view pressed, jadi
    // view yang tidak bisa diklik tidak berubah tampilannya
    // dan perilaku klik/long-press/drag tidak berubah.
    // Warna diambil saat view dibangun (seperti ACCENT di
    // tempat lain); ganti aksen/tema membangun ulang view.

    /** Ripple aksen tema, terpotong radius elemen. */
    public static void ripple(View v, float radiusDp,
                              boolean dark) {
        rippleTint(v, radiusDp, ACCENT, dark);
    }

    /** Ripple warna dasar tertentu (mis. warna ikon tab),
     *  alpha mengikuti tema: lebih pekat di tema gelap
     *  supaya tetap terbaca di atas latar hitam/frosted. */
    public static void rippleTint(View v, float radiusDp,
                                  int baseColor, boolean dark) {
        int alpha = dark ? 0x42 : 0x30;
        rippleColor(v, radiusDp,
                (alpha << 24) | (baseColor & 0x00FFFFFF));
    }

    /** Ripple putih untuk permukaan berwarna/gradasi
     *  (tile suasana/radio, kartu statistik, tombol aksen);
     *  alpha sama seperti whiteRipple lama di
     *  TabsExploreRadio yang kini diseragamkan ke sini. */
    public static void rippleWhite(View v, float radiusDp) {
        rippleColor(v, radiusDp, 0x33FFFFFF);
    }

    /** Ripple netral tema untuk permukaan yang warna
     *  terpilihnya sudah aksen/monokrom (chip preset EQ,
     *  tombol monokrom): aksen di atas aksen tidak terbaca,
     *  jadi gelap di tema terang dan putih di tema gelap. */
    public static void rippleNeutral(View v, float radiusDp,
                                     boolean dark) {
        rippleColor(v, radiusDp,
                dark ? 0x33FFFFFF : 0x26000000);
    }

    /** Ripple warna ARGB persis (alpha sudah termasuk). */
    public static void rippleColor(View v, float radiusDp,
                                   int argb) {
        if (v == null) return;
        v.setForeground(rippleDrawable(v.getContext(),
                radiusDp, argb));
    }

    /** Ripple dengan inset: bentuk visual lebih kecil dari
     *  area sentuh view (tombol kaca atas 45dp di dalam
     *  wadah 48dp), ripple terpotong persis lingkaran
     *  visualnya, bukan wadahnya. */
    public static void rippleInset(View v, float radiusDp,
                                   boolean dark, float insetDp) {
        if (v == null) return;
        int inset = dp(v.getContext(), insetDp);
        int alpha = dark ? 0x42 : 0x30;
        Drawable d = rippleDrawable(v.getContext(), radiusDp,
                (alpha << 24) | (ACCENT & 0x00FFFFFF));
        v.setForeground(new InsetDrawable(d, inset));
    }

    private static RippleDrawable rippleDrawable(Context ctx,
                                                 float radiusDp,
                                                 int argb) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(ctx, radiusDp));
        // Konten null: hanya gelombang ripple di foreground,
        // background elemen tetap apa adanya.
        return new RippleDrawable(
                ColorStateList.valueOf(argb), null, mask);
    }

    /** Ripple hanya pada anak (cover kartu), bukan seluruh
     *  kartu: label di bawah cover tidak ikut tertint
     *  (mock kartu lagu). Keadaan pressed anak mengikuti
     *  induk (duplicateParentState) dan titik sentuh
     *  diteruskan ke foreground anak lewat listener yang
     *  TIDAK menelan event (return false), jadi klik,
     *  long-press, dan intercept scroll induk berjalan
     *  persis seperti sebelumnya. Induk tidak boleh punya
     *  OnTouchListener lain. */
    public static void rippleChild(final View parent,
                                   final View child,
                                   float radiusDp, boolean dark) {
        if (parent == null || child == null) return;
        ripple(child, radiusDp, dark);
        child.setDuplicateParentStateEnabled(true);
        parent.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN
                    || a == MotionEvent.ACTION_MOVE) {
                child.drawableHotspotChanged(
                        e.getX() - child.getLeft(),
                        e.getY() - child.getTop());
            }
            return false;
        });
    }

    /** Gerakkan ripple manual untuk permukaan yang touch
     *  listener-nya menelan event sehingga pressed tidak
     *  pernah terpasang framework (dock attachPillDrag,
     *  minibar swipe): hotspot dulu lalu pressed, persis
     *  urutan View.onTouchEvent. Perilaku sentuh lain
     *  tidak diubah. */
    public static void pressRipple(View v, float x, float y) {
        if (v == null || !v.isEnabled()) return;
        v.drawableHotspotChanged(x, y);
        v.setPressed(true);
    }

    /** Lepas ripple manual: gelombang memudar keluar. */
    public static void releaseRipple(View v) {
        if (v != null) v.setPressed(false);
    }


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
        // WeakReference: WeakHashMap tidak boleh ditahan
        // nilainya sendiri (value lama menyimpan bar+sources
        // kuat, entri tidak pernah ter-GC dan hierarki lama
        // + Activity tertahan tiap rebuild tema/bahasa).
        final java.lang.ref.WeakReference<View> barRef;
        final java.lang.ref.WeakReference<View>[] sourceRefs;
        final java.lang.ref.WeakReference<RoundImage> backdropRef;
        boolean dirty = true;
        boolean pending = false;
        boolean listenersOn = false;
        long lastAt = 0;
        int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;
        int lastW = -1, lastH = -1;
        Bitmap bmp;
        int[] px, tmp;
        final int[] barLoc = new int[2];
        final int[] srcLoc = new int[2];
        ViewTreeObserver.OnPreDrawListener preDraw;
        ViewTreeObserver.OnScrollChangedListener scrollChanged;
        View.OnAttachStateChangeListener attach;

        @SuppressWarnings("unchecked")
        Frosted(View bar, View[] sources, RoundImage backdrop) {
            this.barRef = new java.lang.ref.WeakReference<>(bar);
            this.sourceRefs = new java.lang.ref.WeakReference[sources.length];
            for (int i = 0; i < sources.length; i++) {
                this.sourceRefs[i] =
                        new java.lang.ref.WeakReference<>(sources[i]);
            }
            this.backdropRef =
                    new java.lang.ref.WeakReference<>(backdrop);
        }

        View bar() { return barRef.get(); }
    }

    private static final WeakHashMap<View, Frosted> FROSTED =
            new WeakHashMap<>();

    // Jeda minimum antar-snapshot saat scroll: backdrop
    // cukup menyusul ~11x/detik di balik lapisan susu;
    // snapshot terakhir selalu dijadwalkan (trailing)
    // supaya frame akhir tidak basi. Dulu 40ms + gambar
    // hierarki utuh = lag scroll minibar/bottom bar.
    private static final long FROSTED_MIN_MS = 90;
    private static final long FROSTED_STALE_MS = 4000;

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
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ViewGroup group = (ViewGroup) bar;
        group.addView(backdrop, 0, matchParent());
        group.addView(milky, 1, matchParent());
        final Frosted state = new Frosted(bar, sources, backdrop);
        synchronized (FROSTED) { FROSTED.put(bar, state); }
        state.preDraw = () -> {
            maybeSnapshotFrosted(state);
            return true;
        };
        // Scroll di mana pun dalam pohon (rak/daftar di
        // dalam tab) menandai backdrop kotor; dulu tanda
        // scroll hanya membaca anak langsung sumber, jadi
        // scroll daftar dalam tidak terdeteksi dan snapshot
        // stale 900ms menggambar ulang walau diam.
        state.scrollChanged = () -> {
            state.dirty = true;
            scheduleFrosted(state);
        };
        state.attach = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                // Bar yang sempat lepas lalu dipasang lagi
                // (halaman dipakai ulang) didaftarkan ulang.
                synchronized (FROSTED) {
                    if (!FROSTED.containsKey(v)) FROSTED.put(v, state);
                }
                if (!state.listenersOn) {
                    v.getViewTreeObserver()
                            .addOnPreDrawListener(state.preDraw);
                    v.getViewTreeObserver()
                            .addOnScrollChangedListener(
                                    state.scrollChanged);
                    state.listenersOn = true;
                }
                state.dirty = true;
                scheduleFrosted(state);
            }
            @Override public void onViewDetachedFromWindow(View v) {
                // Lepas listener + bitmap: bar lama dari
                // rebuild shell tidak menahan hierarki.
                try {
                    v.getViewTreeObserver()
                            .removeOnPreDrawListener(state.preDraw);
                    v.getViewTreeObserver()
                            .removeOnScrollChangedListener(
                                    state.scrollChanged);
                } catch (Throwable ignored) {}
                state.listenersOn = false;
                synchronized (FROSTED) { FROSTED.remove(v); }
                if (state.bmp != null) {
                    RoundImage bd = state.backdropRef.get();
                    if (bd != null) bd.setImageBitmap(null);
                    state.bmp.recycle();
                    state.bmp = null;
                    state.px = null;
                    state.tmp = null;
                }
            }
        };
        bar.getViewTreeObserver().addOnPreDrawListener(state.preDraw);
        bar.getViewTreeObserver()
                .addOnScrollChangedListener(state.scrollChanged);
        state.listenersOn = true;
        bar.addOnAttachStateChangeListener(state.attach);
        bar.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    if (r - l != orr - ol || b - t != ob - ot) {
                        state.dirty = true;
                        scheduleFrosted(state);
                    }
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
        scheduleFrosted(state);
    }

    /** Lepas semua bitmap snapshot (tekanan memori);
     *  backdrop digambar ulang saat frame berikutnya. */
    public static void trimFrosted() {
        synchronized (FROSTED) {
            for (Frosted state : FROSTED.values()) {
                if (state.bmp != null) {
                    RoundImage bd = state.backdropRef.get();
                    if (bd != null) bd.setImageBitmap(null);
                    state.bmp.recycle();
                    state.bmp = null;
                    state.px = null;
                    state.tmp = null;
                }
                state.dirty = true;
                state.lastAt = 0;
            }
        }
    }

    private static void scheduleFrosted(Frosted state) {
        View bar = state.bar();
        if (bar == null || state.pending) return;
        long wait = FROSTED_MIN_MS
                - (System.currentTimeMillis() - state.lastAt);
        if (wait <= 0) {
            bar.post(() -> snapshotFrosted(state));
            return;
        }
        // Trailing: permintaan di dalam jeda throttle tidak
        // dibuang, dijadwalkan tepat sesudah jeda habis.
        state.pending = true;
        bar.postDelayed(() -> {
            state.pending = false;
            snapshotFrosted(state);
        }, wait);
    }

    private static void maybeSnapshotFrosted(Frosted state) {
        View bar = state.bar();
        if (bar == null || bar.getVisibility() != View.VISIBLE
                || bar.getWidth() <= 0 || bar.getHeight() <= 0
                || !bar.isShown()
                || bar.getWindowVisibility() != View.VISIBLE) return;
        long now = System.currentTimeMillis();
        bar.getLocationOnScreen(state.barLoc);
        boolean moved = state.barLoc[0] != state.lastX
                || state.barLoc[1] != state.lastY
                || bar.getWidth() != state.lastW
                || bar.getHeight() != state.lastH;
        if (moved) state.dirty = true;
        // Isi bisa berubah tanpa scroll/layout (cover
        // selesai dimuat): segarkan jarang saja, bukan
        // ~1x/detik seperti dulu.
        boolean stale = state.bmp == null
                || now - state.lastAt > FROSTED_STALE_MS;
        if (!state.dirty && !stale) return;
        if (now - state.lastAt < FROSTED_MIN_MS) {
            scheduleFrosted(state);
            return;
        }
        snapshotFrosted(state);
    }

    private static void snapshotFrosted(Frosted state) {
        View bar = state.bar();
        if (bar == null || bar.getWidth() <= 0
                || bar.getHeight() <= 0
                || bar.getVisibility() != View.VISIBLE
                || !bar.isShown()) return;
        long now = System.currentTimeMillis();
        if (now - state.lastAt < FROSTED_MIN_MS
                && state.bmp != null) {
            scheduleFrosted(state);
            return;
        }
        bar.getLocationOnScreen(state.barLoc);
        try {
            float scale = 1f / 6f;
            int w = Math.max(2, Math.round(bar.getWidth() * scale));
            int h = Math.max(2, Math.round(bar.getHeight() * scale));
            if (state.bmp == null || state.bmp.isRecycled()
                    || state.bmp.getWidth() != w
                    || state.bmp.getHeight() != h) {
                if (state.bmp != null && !state.bmp.isRecycled()) {
                    state.bmp.recycle();
                }
                state.bmp = Bitmap.createBitmap(w, h,
                        Bitmap.Config.ARGB_8888);
                state.px = new int[w * h];
                state.tmp = new int[w * h];
            }
            Bitmap bmp = state.bmp;
            bmp.eraseColor(Color.TRANSPARENT);
            Canvas canvas = new Canvas(bmp);
            canvas.scale(scale, scale);
            // KUNCI anti-lag: clip ke kotak bar saja. Dulu
            // seluruh hierarki tab (semua rak/kartu/teks)
            // dirasterisasi tiap snapshot walau yang terlihat
            // di balik bar hanya strip kecil di bawah layar.
            canvas.clipRect(0, 0, bar.getWidth(), bar.getHeight());
            boolean drew = false;
            for (java.lang.ref.WeakReference<View> ref
                    : state.sourceRefs) {
                View src = ref.get();
                if (src == null || src.getVisibility() != View.VISIBLE
                        || src.getWidth() <= 0) continue;
                src.getLocationOnScreen(state.srcLoc);
                // Sumber yang tidak menimpa kotak bar dilewati.
                if (state.srcLoc[0] + src.getWidth() < state.barLoc[0]
                        || state.srcLoc[0] > state.barLoc[0]
                                + bar.getWidth()
                        || state.srcLoc[1] + src.getHeight()
                                < state.barLoc[1]
                        || state.srcLoc[1] > state.barLoc[1]
                                + bar.getHeight()) continue;
                int save = canvas.save();
                try {
                    canvas.translate(state.srcLoc[0] - state.barLoc[0],
                            state.srcLoc[1] - state.barLoc[1]);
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
            if (!drew) {
                // Tetap kotor: coba lagi frame berikutnya,
                // jangan mengaku segar.
                state.dirty = true;
                return;
            }
            boxBlur(state, bmp, 3);
            RoundImage backdrop = state.backdropRef.get();
            if (backdrop != null) backdrop.setImageBitmap(bmp);
            state.lastAt = now;
            state.dirty = false;
            state.lastX = state.barLoc[0];
            state.lastY = state.barLoc[1];
            state.lastW = bar.getWidth();
            state.lastH = bar.getHeight();
        } catch (Throwable ignored) {
            state.dirty = true;
            // Fallback: latar liquidGlass susu + lapisan susu
            // tetap tampil, tidak pernah crash karena kaca.
        }
    }

    /** Box blur sliding-window di bitmap kecil snapshot:
     *  O(w*h) bukan O(w*h*radius), array dipakai ulang,
     *  dua lintasan setara dua boxBlur lama. */
    private static void boxBlur(Frosted state, Bitmap bmp,
                                int radius) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        if (w <= 2 || h <= 2 || radius < 1) return;
        if (state.px == null || state.px.length < w * h) {
            state.px = new int[w * h];
            state.tmp = new int[w * h];
        }
        int[] px = state.px, tmp = state.tmp;
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 2; pass++) {
            // Horizontal px -> tmp
            for (int y = 0; y < h; y++) {
                int row = y * w;
                long a = 0, r = 0, g = 0, b = 0;
                for (int dx = -radius; dx <= radius; dx++) {
                    int c = px[row + Math.max(0,
                            Math.min(w - 1, dx))];
                    a += Color.alpha(c); r += Color.red(c);
                    g += Color.green(c); b += Color.blue(c);
                }
                int n = radius * 2 + 1;
                for (int x = 0; x < w; x++) {
                    tmp[row + x] = Color.argb((int) (a / n),
                            (int) (r / n), (int) (g / n),
                            (int) (b / n));
                    int out = px[row + Math.max(0, x - radius)];
                    int in = px[row + Math.min(w - 1,
                            x + radius + 1)];
                    a += Color.alpha(in) - Color.alpha(out);
                    r += Color.red(in) - Color.red(out);
                    g += Color.green(in) - Color.green(out);
                    b += Color.blue(in) - Color.blue(out);
                }
            }
            // Vertikal tmp -> px
            for (int x = 0; x < w; x++) {
                long a = 0, r = 0, g = 0, b = 0;
                for (int dy = -radius; dy <= radius; dy++) {
                    int c = tmp[Math.max(0,
                            Math.min(h - 1, dy)) * w + x];
                    a += Color.alpha(c); r += Color.red(c);
                    g += Color.green(c); b += Color.blue(c);
                }
                int n = radius * 2 + 1;
                for (int y = 0; y < h; y++) {
                    px[y * w + x] = Color.argb((int) (a / n),
                            (int) (r / n), (int) (g / n),
                            (int) (b / n));
                    int out = tmp[Math.max(0, y - radius) * w + x];
                    int in = tmp[Math.min(h - 1,
                            y + radius + 1) * w + x];
                    a += Color.alpha(in) - Color.alpha(out);
                    r += Color.red(in) - Color.red(out);
                    g += Color.green(in) - Color.green(out);
                    b += Color.blue(in) - Color.blue(out);
                }
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    // ---- aksesibilitas bersama ----

    /** Label + keadaan terpilih untuk TalkBack. Label
     *  melewati kamus bahasa aplikasi (dulu selalu
     *  Indonesia di semua bahasa); label yang memuat
     *  judul server tidak cocok kamus dan tampil apa
     *  adanya. */
    public static void a11y(View v, String label, Boolean selected) {
        if (v == null) return;
        if (label != null && !label.isEmpty()) {
            v.setContentDescription(Lang.t(v.getContext(), label));
        }
        if (selected != null) {
            v.setSelected(selected);
            if (Build.VERSION.SDK_INT >= 30) {
                v.setStateDescription(Lang.t(v.getContext(),
                        selected ? "Terpilih" : "Tidak terpilih"));
            }
        }
        v.setFocusable(true);
    }

    // Nilai WeakHashMap dibungkus WeakReference: delegate
    // menahan induk+anak, jadi nilai kuat menahan kuncinya
    // sendiri dan entri tidak pernah ter-GC. Induk menahan
    // grup kuat lewat setTouchDelegate selama hidup.
    private static final WeakHashMap<View,
            java.lang.ref.WeakReference<CompositeTouchDelegate>>
            TOUCH_GROUPS = new WeakHashMap<>();

    /** Perluas area sentuh ke minimal 48dp tanpa mengubah
     *  ukuran visual/geometri (TouchDelegate di induk).
     *  Satu sentuhan hanya diteruskan ke SATU target:
     *  yang rect-nya memuat titik dan pusatnya terdekat.
     *  Dulu semua delegate di-OR, jadi area play/next mini
     *  yang tumpang tindih menekan dua tombol sekaligus. */
    private static final class CompositeTouchDelegate extends TouchDelegate {
        private static final class Entry {
            final View target;
            final Rect bounds = new Rect();
            TouchDelegate delegate;
            Entry(View target) { this.target = target; }
        }
        private final java.util.List<Entry> entries =
                new java.util.ArrayList<>();
        CompositeTouchDelegate(View parent) { super(new Rect(), parent); }

        void put(View target, Rect rect) {
            for (Entry e : entries) {
                if (e.target == target) {
                    e.bounds.set(rect);
                    e.delegate = new TouchDelegate(
                            new Rect(rect), target);
                    return;
                }
            }
            Entry e = new Entry(target);
            e.bounds.set(rect);
            e.delegate = new TouchDelegate(new Rect(rect), target);
            entries.add(e);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            Entry best = null;
            float bestDist = Float.MAX_VALUE;
            for (Entry en : entries) {
                if (!en.bounds.contains((int) e.getX(),
                        (int) e.getY())) continue;
                float dx = e.getX() - en.bounds.centerX();
                float dy = e.getY() - en.bounds.centerY();
                float d = dx * dx + dy * dy;
                if (d < bestDist) { bestDist = d; best = en; }
            }
            if (best == null) return false;
            return best.delegate.onTouchEvent(e);
        }
    }

    public static void expandTouch(final View v) {
        if (v == null) return;
        // Rect dihitung ulang tiap layout berubah (dulu
        // rect basi sesudah morph/resize/rotasi).
        v.addOnLayoutChangeListener(
                (view, l, t, r, b, ol, ot, orr, ob) -> {
                    if (l != ol || t != ot || r != orr || b != ob) {
                        applyExpandTouch(v);
                    }
                });
        v.post(() -> applyExpandTouch(v));
    }

    private static void applyExpandTouch(final View v) {
        try {
            View parent = v.getParent() instanceof View
                    ? (View) v.getParent() : null;
            if (parent == null || v.getWidth() <= 0
                    || v.getHeight() <= 0) return;
            int min = dp(v.getContext(), 48);
            int extraX = Math.max(0, (min - v.getWidth()) / 2);
            int extraY = Math.max(0, (min - v.getHeight()) / 2);
            if (extraX == 0 && extraY == 0) return;
            Rect rect = new Rect(v.getLeft() - extraX,
                    v.getTop() - extraY,
                    v.getRight() + extraX,
                    v.getBottom() + extraY);
            // Jangan meluber keluar induk.
            rect.left = Math.max(0, rect.left);
            rect.top = Math.max(0, rect.top);
            if (parent.getWidth() > 0) {
                rect.right = Math.min(parent.getWidth(), rect.right);
            }
            if (parent.getHeight() > 0) {
                rect.bottom = Math.min(parent.getHeight(),
                        rect.bottom);
            }
            CompositeTouchDelegate group;
            synchronized (TOUCH_GROUPS) {
                java.lang.ref.WeakReference<CompositeTouchDelegate>
                        ref = TOUCH_GROUPS.get(parent);
                group = ref == null ? null : ref.get();
                if (group == null) {
                    group = new CompositeTouchDelegate(parent);
                    TOUCH_GROUPS.put(parent,
                            new java.lang.ref.WeakReference<>(group));
                }
            }
            group.put(v, rect);
            if (parent.getTouchDelegate() != group) {
                parent.setTouchDelegate(group);
            }
        } catch (Throwable ignored) {}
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

    // Animator oval yang sedang jalan per pill: seret/
    // ketuk baru membatalkan animator lama, dan aksi
    // akhir animator yang dibatalkan tidak dijalankan
    // (dulu callback akhir tetap pindah tab melawan
    // seretan terbaru).
    private static final WeakHashMap<View,
            android.animation.ValueAnimator> PILL_ANIMS =
            new WeakHashMap<>();

    public static void attachPillDrag(final Context ctx,
            final View holder, final View pill,
            final View[] items, final P palette,
            final PillDrag cb) {
        final float slop = dp(ctx, 8);
        final float[] downX = {0f};
        final float[] downY = {0f};
        final float[] startTx = {0f};
        final boolean[] dragging = {false};
        final int[] activePointer = {-1};
        final int[] hoverTab = {-1};
        // Ripple tab yang disentuh (mock #3): listener ini
        // menelan event, jadi pressed/hotspot item digerakkan
        // manual; seret oval tetap persis seperti sebelumnya.
        final View[] pressedItem = {null};
        holder.setOnTouchListener((v, e) -> {
            try {
                if (items[0] == null || items[0].getWidth() <= 0)
                    return false;
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        activePointer[0] = e.getPointerId(0);
                        downX[0] = e.getX();
                        downY[0] = e.getY();
                        startTx[0] = pill.getTranslationX();
                        dragging[0] = false;
                        hoverTab[0] = cb == null ? -1 : cb.currentTab();
                        int downTab = tabAtX(items, e.getX());
                        pressedItem[0] = items[downTab];
                        pressRipple(pressedItem[0],
                                e.getX() - offsetInX(pressedItem[0], holder),
                                e.getY() - offsetInY(pressedItem[0], holder));
                        cancelPillAnim(pill);
                        pill.animate().cancel();
                        return true;
                    }
                    case MotionEvent.ACTION_POINTER_DOWN:
                        // Jari kedua tidak merebut seretan.
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int idx = e.findPointerIndex(
                                activePointer[0]);
                        if (idx < 0) return true;
                        float x = e.getX(idx);
                        float dx = x - downX[0];
                        float dy = e.getY(idx) - downY[0];
                        if (!dragging[0]
                                && Math.abs(dy) > slop * 2
                                && Math.abs(dy) > Math.abs(dx) * 2) {
                            // Gerak tegak: bukan seret oval,
                            // jangan pindah tab saat lepas.
                            activePointer[0] = -1;
                            releaseRipple(pressedItem[0]);
                            pressedItem[0] = null;
                            return true;
                        }
                        if (!dragging[0] && Math.abs(dx) > slop) {
                            dragging[0] = true;
                            // Seret dimulai: ripple ketuk memudar,
                            // visual seret oval yang mengambil alih.
                            releaseRipple(pressedItem[0]);
                            pressedItem[0] = null;
                            pill.setBackground(liquidGlassPill(
                                    ctx, palette, true));
                            pill.animate().scaleX(1.14f).scaleY(1.14f)
                                    .setDuration(animMs(ctx, 160))
                                    .start();
                            if (v.getParent() != null) {
                                v.getParent()
                                        .requestDisallowInterceptTouchEvent(true);
                            }
                        }
                        if (dragging[0]) {
                            // Batas dari slot pertama/terakhir
                            // tanpa mengandaikan urutan kiri->
                            // kanan (RTL Arab slot terbalik).
                            float a = slotTx(items, pill, 0);
                            float b = slotTx(items, pill,
                                    items.length - 1);
                            float tx = Math.max(Math.min(a, b),
                                    Math.min(Math.max(a, b),
                                            startTx[0] + dx));
                            pill.setTranslationX(tx);
                            int hover = nearestTab(items, pill, tx);
                            if (cb != null && hover != hoverTab[0]) {
                                hoverTab[0] = hover;
                                cb.onHover(hover);
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_POINTER_UP: {
                        int idx = e.getActionIndex();
                        if (e.getPointerId(idx) == activePointer[0]) {
                            // Jari utama lepas di tengah seret:
                            // batalkan, oval pulang ke tab aktif.
                            activePointer[0] = -1;
                            dragging[0] = false;
                            releaseRipple(pressedItem[0]);
                            pressedItem[0] = null;
                            pill.setBackground(liquidGlassPill(
                                    ctx, palette, false));
                            pill.animate().scaleX(1f).scaleY(1f)
                                    .setDuration(animMs(ctx, 200))
                                    .start();
                            if (cb != null) {
                                animatePill(pill, slotTx(items, pill,
                                        cb.currentTab()), null);
                                cb.onHover(cb.currentTab());
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (activePointer[0] < 0) return true;
                        int idx = e.findPointerIndex(
                                activePointer[0]);
                        float x = idx >= 0 ? e.getX(idx) : downX[0];
                        activePointer[0] = -1;
                        releaseRipple(pressedItem[0]);
                        pressedItem[0] = null;
                        boolean wasDrag = dragging[0];
                        dragging[0] = false;
                        pill.setBackground(liquidGlassPill(
                                ctx, palette, false));
                        pill.animate().scaleX(1f).scaleY(1f)
                                .setDuration(animMs(ctx, 200)).start();
                        if (e.getActionMasked()
                                == MotionEvent.ACTION_CANCEL) {
                            if (cb != null) {
                                animatePill(pill, slotTx(items, pill,
                                        cb.currentTab()), null);
                                cb.onHover(cb.currentTab());
                            }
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

    /** Posisi anak relatif leluhur (jumlah left/top rantai
     *  induk), untuk hotspot ripple dock: item di dalam
     *  dockBar di dalam holder. */
    private static float offsetInX(View child, View ancestor) {
        float x = 0f;
        View cur = child;
        while (cur != null && cur != ancestor) {
            x += cur.getLeft();
            cur = cur.getParent() instanceof View
                    ? (View) cur.getParent() : null;
        }
        return x;
    }

    private static float offsetInY(View child, View ancestor) {
        float y = 0f;
        View cur = child;
        while (cur != null && cur != ancestor) {
            y += cur.getTop();
            cur = cur.getParent() instanceof View
                    ? (View) cur.getParent() : null;
        }
        return y;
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
        // Berdasarkan batas slot sebenarnya, aman RTL.
        int best = 0; float bestD = Float.MAX_VALUE;
        for (int i = 0; i < items.length; i++) {
            if (x >= items[i].getLeft() && x < items[i].getRight()) {
                return i;
            }
            float center = (items[i].getLeft()
                    + items[i].getRight()) / 2f;
            float d = Math.abs(center - x);
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    private static void cancelPillAnim(View pill) {
        android.animation.ValueAnimator old;
        synchronized (PILL_ANIMS) { old = PILL_ANIMS.remove(pill); }
        if (old != null) old.cancel();
    }

    private static void animatePill(View pill, float target,
                                    Runnable end) {
        cancelPillAnim(pill);
        android.animation.ValueAnimator anim =
                android.animation.ValueAnimator.ofFloat(
                        pill.getTranslationX(), target);
        anim.setDuration(animMs(pill.getContext(), 240));
        anim.setInterpolator(
                new android.view.animation.DecelerateInterpolator(1.6f));
        anim.addUpdateListener(a -> pill.setTranslationX(
                (Float) a.getAnimatedValue()));
        final boolean[] cancelled = {false};
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationCancel(
                    android.animation.Animator a) {
                cancelled[0] = true;
            }
            @Override public void onAnimationEnd(
                    android.animation.Animator a) {
                synchronized (PILL_ANIMS) {
                    if (PILL_ANIMS.get(pill) == anim) {
                        PILL_ANIMS.remove(pill);
                    }
                }
                if (!cancelled[0] && end != null) end.run();
            }
        });
        synchronized (PILL_ANIMS) { PILL_ANIMS.put(pill, anim); }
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
        // includeFontPadding=false memotong aksara Arab/
        // Hindi (tanda di atas/bawah garis); bahasa/isi
        // itu memakai padding font bawaan.
        String shown = tv.getText() == null ? ""
                : tv.getText().toString();
        tv.setIncludeFontPadding(needsFontPadding(ctx, shown));
        if (containsRtl(shown)) {
            tv.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        }
        return tv;
    }

    static boolean containsRtl(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x0590 && c <= 0x08FF)
                    || (c >= 0xFB1D && c <= 0xFDFF)
                    || (c >= 0xFE70 && c <= 0xFEFF)) return true;
        }
        return false;
    }

    private static boolean needsFontPadding(Context ctx,
                                            String s) {
        String code = Lang.code(ctx);
        if ("ar".equals(code) || "hi".equals(code)) return true;
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x0590 && c <= 0x08FF)
                    || (c >= 0x0900 && c <= 0x097F)) return true;
        }
        return false;
    }

    /** Lebar jendela aplikasi sekarang (split-screen/
     *  multi-window), bukan lebar layar fisik basi. */
    public static int windowWidth(Context ctx) {
        try {
            if (ctx instanceof android.app.Activity
                    && Build.VERSION.SDK_INT >= 30) {
                return ((android.app.Activity) ctx)
                        .getWindowManager()
                        .getCurrentWindowMetrics()
                        .getBounds().width();
            }
        } catch (Throwable ignored) {}
        return ctx.getResources().getDisplayMetrics().widthPixels;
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
        private final RectF clipRect = new RectF();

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
            clipRect.set(0, 0, getWidth(), getHeight());
            clip.addRoundRect(clipRect,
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
                CHART = 46, SMILE = 47,
                // Kartu Radio mock disetujui Denny 2026-12-30:
                // ikon beda tiap kartu, ukuran visual sama.
                SPARKLE = 48, TOP_SPARKLE = 49, MUSIC_NOTE = 50,
                CHILL_WAVES = 51, BOLT = 52,
                // v1.27.1 (Denny, poin 4): ikon Pengaturan
                // yang tadinya duplikat dibedakan, tetap flat
                // standar non-3D gaya yang sama (garis bulat
                // 24 grid / isi datar, putih di tile gradasi).
                LEAF = 53, WIFI = 54, AIRPLANE = 55,
                FONT_AA = 56, LANGUAGE = 57, CHAT = 58,
                HEADPHONE = 59, BUG = 60, SLOW_MOTION = 61,
                SPEEDOMETER = 62, DATABASE = 63, SHIELD = 64,
                ARCHIVE = 65, LAYERS = 66, LOGIN = 67,
                // v1.27.6: diagnostik cover bergerak +
                // barcode, ikon barcode flat standar.
                BARCODE = 68,
                // v1.29: video cover artis, ikon khusus
                // beda dari semua ikon Pengaturan lain
                // (orang + putar + busur gerak).
                ARTIST_MOTION = 69,
                // v1.29.6: diagnostik video cover artis,
                // bingkai video + orang + centang kecil;
                // beda dari ARTIST_MOTION/PERSON/BARCODE.
                ARTIST_DIAG = 70, FACEBOOK = 71, X_SOCIAL = 72,
                TELEGRAM = 73;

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

        public void setType(int t) {
            if (type != t) { type = t; invalidate(); }
        }
        public void setIconColor(int c) {
            if (color != c) { color = c; invalidate(); }
        }
        public void setFilled(boolean f) {
            if (filled != f) { filled = f; invalidate(); }
        }
        public void setStrokeUnits(float u) {
            if (strokeUnits != u) { strokeUnits = u; invalidate(); }
        }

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

        private final Path reusablePath = new Path();
        private void path(Canvas c, float[][] pts, boolean close, Paint p) {
            Path path = reusablePath;
            path.reset();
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
                case SPARKLE: {
                    // Kilau empat ujung + kilau kecil.
                    Path p = new Path();
                    p.moveTo(11, 3); p.quadTo(12.2f, 8.8f, 18, 10);
                    p.quadTo(12.2f, 11.2f, 11, 17);
                    p.quadTo(9.8f, 11.2f, 4, 10);
                    p.quadTo(9.8f, 8.8f, 11, 3); p.close();
                    c.drawPath(p, fill);
                    Path q = new Path();
                    q.moveTo(18.5f, 14.5f);
                    q.quadTo(19.1f, 17.4f, 22, 18);
                    q.quadTo(19.1f, 18.6f, 18.5f, 21.5f);
                    q.quadTo(17.9f, 18.6f, 15, 18);
                    q.quadTo(17.9f, 17.4f, 18.5f, 14.5f);
                    q.close();
                    c.drawPath(q, fill);
                    Path r = new Path();
                    r.moveTo(5, 16);
                    r.quadTo(5.4f, 18.1f, 7.5f, 18.5f);
                    r.quadTo(5.4f, 18.9f, 5, 21);
                    r.quadTo(4.6f, 18.9f, 2.5f, 18.5f);
                    r.quadTo(4.6f, 18.1f, 5, 16); r.close();
                    c.drawPath(r, fill);
                    break;
                }
                case TOP_SPARKLE: {
                    Path p = new Path();
                    p.moveTo(12, 2.8f);
                    p.quadTo(13.1f, 8.4f, 18.5f, 9.5f);
                    p.quadTo(13.1f, 10.6f, 12, 16.2f);
                    p.quadTo(10.9f, 10.6f, 5.5f, 9.5f);
                    p.quadTo(10.9f, 8.4f, 12, 2.8f); p.close();
                    c.drawPath(p, fill);
                    Path arc = new Path();
                    arc.moveTo(6, 18.5f);
                    arc.quadTo(12, 22.5f, 18, 18.5f);
                    c.drawPath(arc, stroke);
                    break;
                }
                case MUSIC_NOTE: {
                    // v1.27.6 lokal poin 4 (Denny): versi
                    // ramping v1.27.4 terlalu tipis dibanding
                    // ikon Radio lain (garis tetangga 2,4 unit
                    // = 3dp di kotak 30dp, tangkai nada cuma
                    // 1,15 = 1,44dp). Ditebalkan seimbang tanpa
                    // balik gemuk v1.27.3 (kepala 6x4,5, balok
                    // 3,2): tangkai 1,8 (=2,25dp, tetap di
                    // bawah garis tetangga karena tangkai
                    // ganda+balok+kepala), balok 2,65, kepala
                    // oval 5,3x3,85. Pusat kepala digeser ke
                    // dalam/atas (6,8/17,2, 17,575) supaya bbox
                    // siluet persis sama (x 3,69-20,31,
                    // y 4,2-20,23) dan posisi ikon tidak
                    // berubah. Tangkai berakhir di DALAM kepala
                    // (dasar 17,28 di atas pusat 17,575, tepi
                    // kanan 9,23/19,63 tidak melewati ujung
                    // kepala 9,32/19,72): tidak ada tonjolan/
                    // takik.
                    c.save();
                    c.rotate(-18, 6.8f, 17.575f);
                    c.drawOval(new RectF(4.15f, 15.65f, 9.45f, 19.5f),
                            fill);
                    c.restore();
                    c.save();
                    c.rotate(-18, 17.2f, 17.575f);
                    c.drawOval(new RectF(14.55f, 15.65f, 19.85f, 19.5f),
                            fill);
                    c.restore();
                    c.drawRect(7.43f, 4.2f, 9.23f, 17.28f, fill);
                    c.drawRect(17.83f, 4.2f, 19.63f, 17.28f, fill);
                    c.drawRect(7.43f, 4.2f, 19.63f, 6.85f, fill);
                    break;
                }
                case CHILL_WAVES: {
                    for (float y : new float[]{7f, 12f, 17f}) {
                        Path p = new Path();
                        p.moveTo(3.5f, y);
                        p.cubicTo(6.5f, y - 2.6f, 9, y + 2.6f,
                                12, y);
                        p.cubicTo(15, y - 2.6f, 17.5f, y + 2.6f,
                                20.5f, y);
                        c.drawPath(p, stroke);
                    }
                    break;
                }
                case BOLT:
                    path(c, new float[][]{{13.5f, 2.8f},
                            {6, 13.5f}, {11, 13.5f},
                            {9.5f, 21.2f}, {18, 10},
                            {12.8f, 10}}, true, fill);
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
                case FACEBOOK: {
                    // Huruf f Facebook flat.
                    Path p = new Path();
                    p.moveTo(15.5f, 21.5f); p.lineTo(15.5f, 13.2f);
                    p.lineTo(18.6f, 13.2f); p.lineTo(19.1f, 9.8f);
                    p.lineTo(15.5f, 9.8f); p.lineTo(15.5f, 7.8f);
                    p.cubicTo(15.5f, 6.7f, 15.9f, 6.2f, 17, 6.2f);
                    p.lineTo(19.2f, 6.2f); p.lineTo(19.2f, 3.2f);
                    p.lineTo(15.8f, 3.2f);
                    p.cubicTo(13, 3.2f, 11.7f, 4.7f, 11.7f, 7.6f);
                    p.lineTo(11.7f, 9.8f); p.lineTo(9.2f, 9.8f);
                    p.lineTo(9.2f, 13.2f); p.lineTo(11.7f, 13.2f);
                    p.lineTo(11.7f, 21.5f); p.close();
                    c.drawPath(p, fill);
                    break;
                }
                case X_SOCIAL: {
                    // Huruf X flat tebal.
                    Path p = new Path();
                    p.moveTo(4.5f, 3.5f); p.lineTo(8.2f, 3.5f);
                    p.lineTo(11.7f, 8.4f); p.lineTo(15.6f, 3.5f);
                    p.lineTo(19.5f, 3.5f); p.lineTo(13.8f, 10.7f);
                    p.lineTo(19.8f, 20.5f); p.lineTo(16.1f, 20.5f);
                    p.lineTo(12.2f, 14.7f); p.lineTo(8.1f, 20.5f);
                    p.lineTo(4.2f, 20.5f); p.lineTo(10.2f, 12.9f);
                    p.close(); c.drawPath(p, fill);
                    break;
                }
                case TELEGRAM: {
                    // Pesawat kertas Telegram flat.
                    Path p = new Path();
                    p.moveTo(21.5f, 3.5f); p.lineTo(2.8f, 10.6f);
                    p.lineTo(7.6f, 12.4f); p.lineTo(9.4f, 19.2f);
                    p.lineTo(12.4f, 15.4f); p.lineTo(17.2f, 19f);
                    p.lineTo(19.6f, 7.2f); p.lineTo(8.6f, 13.6f);
                    p.close(); c.drawPath(p, fill);
                    break;
                }
                case COPY:
                    c.drawRoundRect(new RectF(8.5f, 8.5f, 20, 20), 2.5f, 2.5f, stroke);
                    c.drawRoundRect(new RectF(4, 4, 15.5f, 15.5f), 2.5f, 2.5f, stroke);
                    break;
                case LEAF: {
                    // Daun hemat data: outline daun miring +
                    // tulang daun melengkung.
                    Path p = new Path();
                    p.moveTo(19.5f, 4.5f);
                    p.cubicTo(11, 4.8f, 5.2f, 9.5f, 4.8f, 18);
                    p.cubicTo(13.5f, 18.5f, 19, 13, 19.5f, 4.5f);
                    p.close();
                    c.drawPath(p, stroke);
                    Path vein = new Path();
                    vein.moveTo(5.5f, 18.5f);
                    vein.quadTo(9, 11, 17, 6.5f);
                    c.drawPath(vein, stroke);
                    break;
                }
                case WIFI: {
                    // Sinyal Wi-Fi: tiga busur sepusat + titik.
                    c.drawCircle(12, 18.8f, 1.6f, fill);
                    for (float r : new float[]{4.2f, 7.6f, 11f}) {
                        c.drawArc(new RectF(12 - r, 18.8f - r,
                                12 + r, 18.8f + r), -140, 100,
                                false, stroke);
                    }
                    break;
                }
                case AIRPLANE: {
                    // Pesawat mode offline: siluet flat standar
                    // menghadap atas, sayap + ekor.
                    Path p = new Path();
                    p.moveTo(21, 16); p.lineTo(21, 14);
                    p.lineTo(13, 9); p.lineTo(13, 4.8f);
                    p.quadTo(13, 2.8f, 11.5f, 2.8f);
                    p.quadTo(10, 2.8f, 10, 4.8f);
                    p.lineTo(10, 9); p.lineTo(2, 14);
                    p.lineTo(2, 16); p.lineTo(10, 13.5f);
                    p.lineTo(10, 19); p.lineTo(8, 20.5f);
                    p.lineTo(8, 22); p.lineTo(11.5f, 21);
                    p.lineTo(15, 22); p.lineTo(15, 20.5f);
                    p.lineTo(13, 19); p.lineTo(13, 13.5f);
                    p.close();
                    c.drawPath(p, fill);
                    break;
                }
                case FONT_AA: {
                    // Font lirik: A besar + a kecil (beda dari
                    // TEXT_A ukuran lirik yang A tunggal).
                    Path p = new Path();
                    p.moveTo(3.5f, 19); p.lineTo(8, 5);
                    p.lineTo(12.5f, 19);
                    p.moveTo(5.4f, 14.5f); p.lineTo(10.6f, 14.5f);
                    c.drawPath(p, stroke);
                    c.drawCircle(16.5f, 16, 3.1f, stroke);
                    path(c, new float[][]{{19.6f, 12.9f},
                            {19.6f, 19.1f}}, false, stroke);
                    break;
                }
                case LANGUAGE: {
                    // Romanisasi: glyph bahasa + A Latin
                    // (ikon terjemahan standar), beda dari
                    // GLOBE bahasa aplikasi dan FONT_AA.
                    Path p = new Path();
                    p.moveTo(4, 6.5f); p.lineTo(10, 6.5f);
                    p.moveTo(7, 4.5f); p.lineTo(7, 8.5f);
                    p.moveTo(7, 8); p.lineTo(4.5f, 11.5f);
                    p.moveTo(7, 8); p.lineTo(9.5f, 11.5f);
                    p.moveTo(12, 20); p.lineTo(16, 11.5f);
                    p.lineTo(20, 20);
                    p.moveTo(13.7f, 16.8f); p.lineTo(18.3f, 16.8f);
                    c.drawPath(p, stroke);
                    break;
                }
                case CHAT: {
                    // Bahasa konten: gelembung chat + ekor +
                    // tiga titik.
                    Path p = new Path();
                    p.moveTo(6.5f, 4); p.lineTo(17.5f, 4);
                    p.quadTo(20.5f, 4, 20.5f, 7);
                    p.lineTo(20.5f, 13.5f);
                    p.quadTo(20.5f, 16.5f, 17.5f, 16.5f);
                    p.lineTo(12, 16.5f); p.lineTo(7.5f, 20.5f);
                    p.lineTo(7.5f, 16.5f); p.lineTo(6.5f, 16.5f);
                    p.quadTo(3.5f, 16.5f, 3.5f, 13.5f);
                    p.lineTo(3.5f, 7);
                    p.quadTo(3.5f, 4, 6.5f, 4);
                    p.close();
                    c.drawPath(p, stroke);
                    c.drawCircle(8, 10.2f, 1.3f, fill);
                    c.drawCircle(12, 10.2f, 1.3f, fill);
                    c.drawCircle(16, 10.2f, 1.3f, fill);
                    break;
                }
                case HEADPHONE: {
                    // Diagnostik pemutaran: headphone flat,
                    // band busur + dua ear cup isi.
                    c.drawArc(new RectF(5, 4.8f, 19, 18.8f),
                            180, 180, false, stroke);
                    c.drawRoundRect(new RectF(3.4f, 12, 6.8f, 19.5f),
                            1.7f, 1.7f, fill);
                    c.drawRoundRect(new RectF(17.2f, 12, 20.6f, 19.5f),
                            1.7f, 1.7f, fill);
                    break;
                }
                case BUG: {
                    // Diagnostik aplikasi: bug standar --
                    // badan oval, kepala, antena, enam kaki.
                    Path p = new Path();
                    p.moveTo(10.5f, 4.8f); p.lineTo(8, 2.8f);
                    p.moveTo(13.5f, 4.8f); p.lineTo(16, 2.8f);
                    p.moveTo(8, 11); p.lineTo(4, 8.5f);
                    p.moveTo(7.6f, 14.5f); p.lineTo(3.8f, 14.5f);
                    p.moveTo(8.2f, 17.8f); p.lineTo(4.5f, 20);
                    p.moveTo(16, 11); p.lineTo(20, 8.5f);
                    p.moveTo(16.4f, 14.5f); p.lineTo(20.2f, 14.5f);
                    p.moveTo(15.8f, 17.8f); p.lineTo(19.5f, 20);
                    p.moveTo(12, 8.5f); p.lineTo(12, 20);
                    c.drawPath(p, stroke);
                    c.drawCircle(12, 6.8f, 2.6f, stroke);
                    c.drawOval(new RectF(7.5f, 8, 16.5f, 20), stroke);
                    break;
                }
                case SLOW_MOTION: {
                    // Kurangi animasi: lingkaran slow-motion,
                    // segitiga putar + titik frame di kiri
                    // (beda dari WAVE crossfade).
                    c.drawCircle(12, 12, 8.5f, stroke);
                    path(c, new float[][]{{10.5f, 8.5f},
                            {10.5f, 15.5f}, {16.5f, 12}}, true, fill);
                    c.drawCircle(6.4f, 8.8f, 0.9f, fill);
                    c.drawCircle(5.7f, 12, 0.9f, fill);
                    c.drawCircle(6.4f, 15.2f, 0.9f, fill);
                    break;
                }
                case SPEEDOMETER: {
                    // Kualitas unduhan: speedometer setengah
                    // lingkaran + jarum + tanda skala (beda
                    // dari BARS kualitas audio).
                    c.drawArc(new RectF(3.5f, 6.5f, 20.5f, 23.5f),
                            180, 180, false, stroke);
                    Path ticks = new Path();
                    ticks.moveTo(5.2f, 15); ticks.lineTo(4, 15);
                    ticks.moveTo(7.2f, 10.2f); ticks.lineTo(6.3f, 9.3f);
                    ticks.moveTo(12, 8.2f); ticks.lineTo(12, 7);
                    ticks.moveTo(16.8f, 10.2f); ticks.lineTo(17.7f, 9.3f);
                    ticks.moveTo(18.8f, 15); ticks.lineTo(20, 15);
                    ticks.moveTo(12, 15); ticks.lineTo(15.8f, 10.2f);
                    ticks.moveTo(6, 19.5f); ticks.lineTo(18, 19.5f);
                    c.drawPath(ticks, stroke);
                    c.drawCircle(12, 15, 1.7f, fill);
                    break;
                }
                case DATABASE: {
                    // Batas cache: silinder database standar.
                    c.drawOval(new RectF(5, 4, 19, 9.5f), stroke);
                    Path p = new Path();
                    p.moveTo(5, 6.75f); p.lineTo(5, 17.25f);
                    p.moveTo(19, 6.75f); p.lineTo(19, 17.25f);
                    c.drawPath(p, stroke);
                    c.drawArc(new RectF(5, 9.5f, 19, 15),
                            0, 180, false, stroke);
                    c.drawArc(new RectF(5, 14.5f, 19, 20),
                            0, 180, false, stroke);
                    break;
                }
                case SHIELD: {
                    // Kebijakan privasi: perisai + centang
                    // (beda dari KEY masuk pakai kode).
                    Path p = new Path();
                    p.moveTo(12, 3); p.lineTo(19, 5.5f);
                    p.lineTo(19, 11);
                    p.cubicTo(19, 16, 16, 19.5f, 12, 21);
                    p.cubicTo(8, 19.5f, 5, 16, 5, 11);
                    p.lineTo(5, 5.5f); p.close();
                    c.drawPath(p, stroke);
                    path(c, new float[][]{{9, 11.5f},
                            {11.2f, 13.8f}, {15, 9.8f}}, false, stroke);
                    break;
                }
                case ARCHIVE: {
                    // Cadangkan & pulihkan: kotak arsip,
                    // tutup + badan + gagang (beda dari COPY
                    // salin diagnostik).
                    c.drawRoundRect(new RectF(3.5f, 4.5f, 20.5f, 8.8f),
                            1.5f, 1.5f, stroke);
                    Path p = new Path();
                    p.moveTo(5.5f, 8.8f); p.lineTo(5.5f, 19.5f);
                    p.lineTo(18.5f, 19.5f); p.lineTo(18.5f, 8.8f);
                    p.moveTo(9.5f, 13); p.lineTo(14.5f, 13);
                    c.drawPath(p, stroke);
                    break;
                }
                case LAYERS: {
                    // Diagnostik playlist: tumpukan lapisan
                    // (LIST dipakai sumber lirik utama).
                    path(c, new float[][]{{12, 4}, {20.5f, 8.5f},
                            {12, 13}, {3.5f, 8.5f}}, true, stroke);
                    path(c, new float[][]{{4.5f, 13.5f}, {12, 17.5f},
                            {19.5f, 13.5f}}, false, stroke);
                    path(c, new float[][]{{4.5f, 17}, {12, 21},
                            {19.5f, 17}}, false, stroke);
                    break;
                }
                case BARCODE: {
                    // Diagnostik cover bergerak + barcode:
                    // garis barcode standar, lebar beda-beda,
                    // sejajar dalam kotak ikon yang sama.
                    float[][] bars = {
                            {4.5f, 1.6f}, {7.2f, 0.9f},
                            {9.2f, 2.2f}, {12.5f, 0.9f},
                            {14.5f, 1.5f}, {17.1f, 0.9f},
                            {19.1f, 1.8f}};
                    for (float[] b : bars) {
                        c.drawRect(new RectF(b[0], 5,
                                b[0] + b[1], 19), fill);
                    }
                    break;
                }
                case ARTIST_MOTION: {
                    // Orang (kepala+bahu) di kiri, lingkaran
                    // putar kecil kanan bawah, dua busur
                    // gerak di kanan atas. Beda dari PERSON,
                    // DISC cover album, dan SLOW_MOTION.
                    c.drawCircle(9, 8, 3.6f, stroke);
                    c.drawArc(new RectF(2.5f, 12.5f, 15.5f, 26),
                            180, 180, false, stroke);
                    c.drawArc(new RectF(14.5f, 3.5f, 21.5f, 10.5f),
                            -70, 110, false, stroke);
                    c.drawArc(new RectF(16.5f, 5.5f, 20.5f, 9.5f),
                            -70, 110, false, stroke);
                    // Segitiga putar dilubangi warna tile.
                    int save = c.saveLayer(11, 11, 23, 23, null);
                    c.drawCircle(17, 17, 4.6f, fill);
                    path(c, new float[][]{{15.6f, 14.6f},
                            {15.6f, 19.4f}, {19.8f, 17}},
                            true, clear);
                    c.restoreToCount(save);
                    break;
                }
                case ARTIST_DIAG: {
                    // Bingkai cover, kepala+bahu di dalam,
                    // centang kecil kanan bawah (diagnostik).
                    c.drawRoundRect(new RectF(3, 4.5f, 21, 19.5f),
                            2.5f, 2.5f, stroke);
                    c.drawCircle(10.5f, 10, 2.7f, stroke);
                    c.drawArc(new RectF(5.5f, 13.5f, 15.5f, 22),
                            180, 180, false, stroke);
                    path(c, new float[][]{{14.5f, 17.5f},
                            {16.3f, 19.3f}, {19.8f, 15.8f}},
                            false, stroke);
                    break;
                }
                case LOGIN: {
                    // Masuk dengan Google: panah masuk ke
                    // kurung pintu (PERSON dipakai diagnostik
                    // halaman artis).
                    Path p = new Path();
                    p.moveTo(10, 4); p.lineTo(19, 4);
                    p.lineTo(19, 20); p.lineTo(10, 20);
                    p.moveTo(3.5f, 12); p.lineTo(14, 12);
                    p.moveTo(10.5f, 8); p.lineTo(14.5f, 12);
                    p.lineTo(10.5f, 16);
                    c.drawPath(p, stroke);
                    break;
                }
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
    /** Diameter lingkaran header tab + Lihat Semua: sama
     *  persis tinggi kolom pencarian Cari (isi 36dp +
     *  padding pill 6+6dp = 48dp), permintaan Denny
     *  v1.24. Halaman detail/Pengaturan/pemutar tidak
     *  memakai ukuran ini. */
    public static final int TAB_HEADER_CIRCLE_DP = 48;

    public static FrameLayout topGlassCircle(Host host,
                                             int iconType,
                                             View.OnClickListener click) {
        return topGlassCircle(host, iconType, click, 45);
    }

    /** Varian diameter visual eksplisit untuk header tab
     *  dan Lihat Semua (48dp = tinggi kolom cari). Ikon
     *  diskala sebanding; wadah sentuh tidak pernah lebih
     *  kecil dari lingkaran visualnya. */
    public static FrameLayout topGlassCircle(Host host,
                                             int iconType,
                                             View.OnClickListener click,
                                             int diameterDp) {
        Context ctx = host.ctx();
        int touchDp = Math.max(48, diameterDp);
        int iconDp = Math.max(18,
                Math.round(diameterDp * 22f / 45f));
        FrameLayout b = new FrameLayout(ctx);
        View circle = new View(ctx);
        circle.setBackground(topGlass(ctx));
        b.addView(circle, centered(dp(ctx, diameterDp),
                dp(ctx, diameterDp)));
        IconView icon = new IconView(ctx, iconType);
        icon.setIconColor(0xFF111111);
        icon.setStrokeUnits(1.8f);
        b.addView(icon, centered(dp(ctx, iconDp), dp(ctx, iconDp)));
        b.setLayoutParams(new LinearLayout.LayoutParams(
                dp(ctx, touchDp), dp(ctx, touchDp)));
        a11y(b, iconLabel(iconType), null);
        if (click != null) {
            // Ripple terpotong lingkaran kaca visualnya,
            // bukan wadah sentuh; kaca frosted tidak berubah.
            rippleInset(b, 999, host.dark(),
                    (touchDp - diameterDp) / 2f);
            b.setOnClickListener(click);
        }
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
        if (click != null) {
            ripple(b, 999, host.dark());
            b.setOnClickListener(click);
        }
        return b;
    }

    /** Penanda judul/subjudul header yang tetap ikut
     *  scroll pergi, sementara tombol header menetap. */
    public static final String STICKY_SCROLL_AWAY_TAG =
            "wavebeat-sticky-scroll-away";

    /** Judul Beranda/Jelajahi/Radio: selain scroll pergi,
     *  mengecil, memudar, dan naik mengikuti scroll. */
    public static final String STICKY_ANIMATED_TITLE_TAG =
            "wavebeat-sticky-animated-title";

    private static class StickyHeaderBinding {
        final java.lang.ref.WeakReference<View> header;
        final List<java.lang.ref.WeakReference<View>> scrollAway =
                new ArrayList<>();

        StickyHeaderBinding(View header, List<View> away) {
            this.header = new java.lang.ref.WeakReference<>(header);
            for (View view : away) {
                scrollAway.add(
                        new java.lang.ref.WeakReference<>(view));
            }
        }
    }

    private static final WeakHashMap<ScrollView,
            List<StickyHeaderBinding>> STICKY_HEADERS =
            new WeakHashMap<>();
    private static final WeakHashMap<ScrollView,
            List<java.lang.ref.WeakReference<TopFadeColumn>>>
            TOP_FADES = new WeakHashMap<>();
    private static final WeakHashMap<ScrollView, Integer>
            TOP_FADE_SCROLL_Y = new WeakHashMap<>();

    private static void collectStickyScrollAway(View view,
                                                List<View> out) {
        if (STICKY_SCROLL_AWAY_TAG.equals(view.getTag())
                || STICKY_ANIMATED_TITLE_TAG.equals(view.getTag())) {
            out.add(view);
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectStickyScrollAway(group.getChildAt(i), out);
            }
        }
    }

    private static boolean isDescendantOf(View view, View ancestor) {
        View current = view;
        while (current != null) {
            if (current == ancestor) return true;
            current = current.getParent() instanceof View
                    ? (View) current.getParent() : null;
        }
        return false;
    }

    /**
     * ScrollView khusus halaman ber-header menetap.
     *
     * Akar goyang saat scroll cepat: dulu translasi header
     * diperbarui dari OnScrollChangedListener. Listener itu
     * dibagikan ViewTreeObserver sebelum frame digambar,
     * sedangkan posisi scroll fling baru maju di
     * computeScroll() saat frame yang sama digambar. Jadi
     * isi sudah pindah ke posisi baru, header masih memakai
     * posisi frame sebelumnya: telat satu frame, dan pada
     * fling cepat selisih per frame besar sehingga header
     * terlihat goyang/menyusul-nyusul.
     *
     * Perbaikannya arsitektural, bukan mengejar listener:
     * translasi disinkronkan di jalur scroll/gambar itu
     * sendiri. computeScroll() menyinkronkan tepat sesudah
     * posisi fling maju, onScrollChanged() saat jari
     * menggeser/program menggeser, dan dispatchDraw()
     * menyinkronkan sekali lagi sebelum anak digambar
     * dengan posisi scroll final frame itu. Header dan isi
     * selalu memakai scrollY yang sama pada frame yang
     * sama, jadi tidak ada frame yang headernya tertinggal.
     */
    public static class StickyScrollView extends ScrollView {
        public StickyScrollView(Context ctx) { super(ctx); }

        @Override
        public void computeScroll() {
            super.computeScroll();
            syncStickyHeaders(this);
        }

        @Override
        protected void onScrollChanged(int l, int t,
                                       int oldl, int oldt) {
            super.onScrollChanged(l, t, oldl, oldt);
            syncStickyHeaders(this);
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            syncStickyHeaders(this);
            super.dispatchDraw(canvas);
        }
    }

    /** Sinkronkan semua header menetap di scroll ini ke
     *  scrollY saat ini. Dipanggil StickyScrollView dari
     *  jalur scroll/gambar; aman dipanggil berulang karena
     *  nilai yang sama tidak dipasang ulang. */
    private static void syncStickyHeaders(ScrollView scroll) {
        if (scroll == null) return;
        // Akar overlap Cari v1.23: gradasi TopFadeColumn
        // digambar di dispatchDraw kolom, tetapi scroll
        // hanya menggeser RenderNode kolom yang sudah
        // terekam; tanpa invalidate, zona pudar tetap di
        // posisi scroll lama sementara isi naik ke header.
        // Invalidate tepat saat scrollY berubah, dari
        // jalur computeScroll/onScrollChanged yang sama
        // dengan sinkronisasi header, sebelum frame ini
        // digambar. dispatchDraw dengan y sama tidak
        // menginvalidate lagi (tidak ada loop gambar).
        int y = scroll.getScrollY();
        Integer lastY = TOP_FADE_SCROLL_Y.get(scroll);
        if (lastY == null || lastY.intValue() != y) {
            TOP_FADE_SCROLL_Y.put(scroll, y);
            List<java.lang.ref.WeakReference<TopFadeColumn>>
                    fades = TOP_FADES.get(scroll);
            if (fades != null) {
                for (int i = fades.size() - 1; i >= 0; i--) {
                    TopFadeColumn fade = fades.get(i).get();
                    if (fade == null) fades.remove(i);
                    else fade.invalidate();
                }
            }
        }
        List<StickyHeaderBinding> bindings =
                STICKY_HEADERS.get(scroll);
        if (bindings == null || bindings.isEmpty()) return;
        applyStickyHeaders(scroll, bindings);
    }

    private static void registerTopFade(TopFadeColumn fade) {
        View current = fade.getParent() instanceof View
                ? (View) fade.getParent() : null;
        while (current != null
                && !(current instanceof ScrollView)) {
            current = current.getParent() instanceof View
                    ? (View) current.getParent() : null;
        }
        if (!(current instanceof ScrollView)) return;
        ScrollView scroll = (ScrollView) current;
        List<java.lang.ref.WeakReference<TopFadeColumn>> fades =
                TOP_FADES.get(scroll);
        if (fades == null) {
            fades = new ArrayList<>();
            TOP_FADES.put(scroll, fades);
        }
        for (java.lang.ref.WeakReference<TopFadeColumn> ref
                : fades) {
            if (ref.get() == fade) return;
        }
        fades.add(new java.lang.ref.WeakReference<>(fade));
        TOP_FADE_SCROLL_Y.remove(scroll);
    }

    private static void unregisterTopFade(TopFadeColumn fade) {
        for (List<java.lang.ref.WeakReference<TopFadeColumn>>
                fades : TOP_FADES.values()) {
            for (int i = fades.size() - 1; i >= 0; i--) {
                if (fades.get(i).get() == fade) {
                    fades.remove(i);
                }
            }
        }
    }

    private static void setIfChanged(View view, float translationY,
                                     float alpha, float scale) {
        if (Math.abs(view.getTranslationY() - translationY) > 0.01f) {
            view.setTranslationY(translationY);
        }
        if (Math.abs(view.getAlpha() - alpha) > 0.001f) {
            view.setAlpha(alpha);
        }
        if (Math.abs(view.getScaleX() - scale) > 0.001f) {
            view.setScaleX(scale);
        }
        if (Math.abs(view.getScaleY() - scale) > 0.001f) {
            view.setScaleY(scale);
        }
    }

    private static void applyStickyHeaders(
            ScrollView scroll,
            List<StickyHeaderBinding> bindings) {
        if (scroll == null) return;
        int y = Math.max(0, scroll.getScrollY());
        for (int i = bindings.size() - 1; i >= 0; i--) {
            StickyHeaderBinding binding = bindings.get(i);
            View header = binding.header.get();
            if (header == null || !isDescendantOf(header, scroll)) {
                bindings.remove(i);
                continue;
            }
            if (Math.abs(header.getTranslationY() - y) > 0.01f) {
                header.setTranslationY(y);
            }
            for (java.lang.ref.WeakReference<View> ref
                    : binding.scrollAway) {
                View view = ref.get();
                if (view == null) continue;
                if (STICKY_ANIMATED_TITLE_TAG.equals(view.getTag())
                        && !reduceAnimations(view.getContext())) {
                    // Terikat langsung ke posisi scroll (bukan
                    // animasi berdurasi), jadi gerakannya halus
                    // mengikuti jari dan berbalik persis saat
                    // scroll ke atas. Logo+avatar tetap menetap.
                    float progress = Math.min(1f,
                            y / (float) Math.max(1,
                                    dp(view.getContext(), 56)));
                    float eased = progress * progress
                            * (3f - 2f * progress);
                    setIfChanged(view,
                            -y - eased * dp(view.getContext(), 14),
                            1f - eased, 1f - 0.18f * eased);
                } else {
                    setIfChanged(view, -y, 1f, 1f);
                }
            }
            if (header.getParent() instanceof ViewGroup) {
                ViewGroup parent = (ViewGroup) header.getParent();
                if (parent.getClipChildren()) {
                    parent.setClipChildren(false);
                }
                if (parent.getClipToPadding()) {
                    parent.setClipToPadding(false);
                }
            }
        }
    }

    private static void applyStickyHeaders(
            java.lang.ref.WeakReference<ScrollView> scrollRef,
            List<StickyHeaderBinding> bindings) {
        ScrollView scroll = scrollRef.get();
        if (scroll != null) applyStickyHeaders(scroll, bindings);
    }

    /**
     * Denny: tombol header halaman tab dan Lihat Semua
     * tetap terlihat mengikuti saat scroll ke bawah,
     * dengan tampilan persis seperti semula. Header
     * digeser sebesar scroll vertikal; judul/subjudul
     * berpenanda STICKY_SCROLL_AWAY_TAG digeser balik
     * sehingga tetap pergi bersama isi. Tombol aslinya
     * yang dipakai, jadi fungsi, ukuran, dan posisinya
     * tidak berubah dan tidak ada tombol duplikat.
     * Satu halaman boleh punya lebih dari satu header
     * menetap, misalnya kolom Cari dan tombol kembali
     * semua hasil pencarian di bawahnya.
     */
    public static void stickyHeaderButtons(View header) {
        if (header == null) return;
        ScrollView scroll = null;
        View current = header;
        while (current != null) {
            if (current instanceof ScrollView) {
                scroll = (ScrollView) current;
                break;
            }
            current = current.getParent() instanceof View
                    ? (View) current.getParent() : null;
        }
        if (scroll == null) return;
        final List<View> scrollAway = new ArrayList<>();
        collectStickyScrollAway(header, scrollAway);
        if (header instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) header;
            group.setClipChildren(false);
            group.setClipToPadding(false);
        }
        // Di atas isi yang scroll di bawahnya tanpa
        // mengubah urutan layout LinearLayout dan tanpa
        // bayangan baru: z tinggi, outline kosong.
        // Denny: logo/tombol melayang seperti tombol
        // halaman album, tanpa garis/bar putih di
        // belakangnya; wadah header wajib transparan.
        header.setBackground(null);
        header.setElevation(0f);
        header.setStateListAnimator(null);
        header.setTranslationZ(dp(header.getContext(), 32));
        header.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setEmpty();
            }
        });
        List<StickyHeaderBinding> bindings =
                STICKY_HEADERS.get(scroll);
        boolean register = bindings == null;
        if (register) {
            bindings = new ArrayList<>();
            STICKY_HEADERS.put(scroll, bindings);
        }
        for (int i = bindings.size() - 1; i >= 0; i--) {
            View bound = bindings.get(i).header.get();
            if (bound == null || bound == header
                    || !isDescendantOf(bound, scroll)) {
                bindings.remove(i);
            }
        }
        bindings.add(new StickyHeaderBinding(header, scrollAway));
        final java.lang.ref.WeakReference<ScrollView> scrollRef =
                new java.lang.ref.WeakReference<>(scroll);
        final List<StickyHeaderBinding> boundList = bindings;
        if (register
                && !(scroll instanceof StickyScrollView)) {
            // Cadangan saja bila suatu saat header dipasang
            // di ScrollView polos: tetap menetap, walau
            // sinkronisasi listener bisa telat satu frame.
            // Semua halaman ber-header menetap sekarang
            // memakai StickyScrollView, jadi jalur ini tidak
            // dipakai dan tidak ada lagi goyang satu frame.
            scroll.getViewTreeObserver()
                    .addOnScrollChangedListener(() ->
                            applyStickyHeaders(scrollRef, boundList));
        }
        applyStickyHeaders(scrollRef, boundList);
        header.post(() -> applyStickyHeaders(scrollRef, boundList));
    }

    /**
     * Kolom isi Cari: isi memudar sebelum mencapai header
     * menetap (mock wavebeat-cari-scroll-header.gif).
     * Baris yang naik mulai memudar sekitar 32dp sebelum
     * bawah tumpukan header menetap dan habis tepat di
     * bawahnya, jadi tidak ada baris yang terpotong keras
     * atau terbaca di celah samping pill cari/avatar.
     *
     * Memudarnya digambar sebagai gradasi warna latar
     * halaman di atas isi kolom ini saja, sesudah anak
     * digambar dan dengan scrollY final frame itu (jalur
     * dispatchDraw yang sama dengan sinkronisasi header),
     * jadi zona pudarnya tidak ikut goyang. Header cari
     * sendiri berada di luar kolom ini dan ber-z tinggi,
     * tidak ikut tertutup gradasi. Bila di dalam kolom ada
     * header menetap kedua (tombol kembali semua hasil
     * pencarian), zona pudar dihitung dari bawah header
     * itu dan bagian header yang menetap digambar ulang di
     * atas gradasi, sementara judulnya yang scroll pergi
     * tetap tertutup gradasi seperti isi lain.
     * Saat belum scroll tidak ada pudar sama sekali, dan
     * pudarnya masuk bertahap mengikuti scroll awal,
     * persis mock: judul di bawah pill tetap pekat saat
     * diam lalu memudar saat mendekati pill.
     */
    public static class TopFadeColumn extends LinearLayout {
        private final int fadeBg;
        private final int fadeLen;
        private final Paint fadePaint =
                new Paint(Paint.ANTI_ALIAS_FLAG);
        private LinearGradient fadeShader;
        private int shaderAlpha = -1;
        private final Matrix shaderMatrix = new Matrix();

        public TopFadeColumn(Context ctx, int bgColor) {
            super(ctx);
            setOrientation(VERTICAL);
            fadeBg = bgColor;
            fadeLen = dp(ctx, 32);
            setClipChildren(false);
            setClipToPadding(false);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            registerTopFade(this);
        }

        @Override
        protected void onDetachedFromWindow() {
            unregisterTopFade(this);
            super.onDetachedFromWindow();
        }

        @Override
        protected void dispatchDraw(Canvas canvas) {
            ScrollView scroll = null;
            View current = getParent() instanceof View
                    ? (View) getParent() : null;
            while (current != null) {
                if (current instanceof ScrollView) {
                    scroll = (ScrollView) current;
                    break;
                }
                current = current.getParent() instanceof View
                        ? (View) current.getParent() : null;
            }
            if (scroll == null || getWidth() <= 0) {
                super.dispatchDraw(canvas);
                return;
            }
            int y = Math.max(0, scroll.getScrollY());
            if (y <= 0) {
                super.dispatchDraw(canvas);
                return;
            }

            // Bawah tumpukan header menetap dalam koordinat
            // kolom ini. Tanpa header di dalam kolom, itu
            // bawah header cari: kolom mulai tepat di
            // bawahnya, jadi garisnya di local y = scrollY.
            int fadeComplete = y;
            List<View> stickyInside = new ArrayList<>();
            List<StickyHeaderBinding> bindings =
                    STICKY_HEADERS.get(scroll);
            if (bindings != null) {
                for (StickyHeaderBinding binding : bindings) {
                    View header = binding.header.get();
                    if (header == null || header == this
                            || !isDescendantOf(header, this)) {
                        continue;
                    }
                    stickyInside.add(header);
                    int bottom = offsetWithin(header, this, false)
                            + Math.round(header.getTranslationY())
                            + header.getHeight();
                    if (bottom > fadeComplete) {
                        fadeComplete = bottom;
                    }
                }
            }

            // Isi di zona header dipotong keras di garis
            // bawah header sebelum digambar, lalu gradasi
            // 32dp di bawah garis memudarkannya masuk.
            // Pemotongan ini jaminan strukturalnya: walau
            // gradasi gagal, tidak ada teks isi yang bisa
            // terbaca di belakang pill/avatar. Header
            // menetap di dalam kolom digambar ulang di
            // bawah sesudah potongan dilepas.
            int save = canvas.save();
            try {
                canvas.clipRect(0, fadeComplete, getWidth(),
                        Math.max(fadeComplete, getHeight()));
                super.dispatchDraw(canvas);
            } finally {
                canvas.restoreToCount(save);
            }
            int alpha = 255;
            int rgb = fadeBg & 0x00FFFFFF;
            // Zona di atas garis: isi sudah habis memudar,
            // ditutup warna latar supaya tidak terbaca di
            // celah samping/di belakang header menetap.
            fadePaint.setShader(null);
            fadePaint.setColor((alpha << 24) | rgb);
            canvas.drawRect(0, 0, getWidth(), fadeComplete,
                    fadePaint);
            // Zona pudar di bawah garis header.
            if (shaderAlpha != alpha) {
                fadeShader = new LinearGradient(0, 0, 0,
                        fadeLen, (alpha << 24) | rgb, rgb,
                        Shader.TileMode.CLAMP);
                shaderAlpha = alpha;
            }
            shaderMatrix.setTranslate(0, fadeComplete);
            fadeShader.setLocalMatrix(shaderMatrix);
            fadePaint.setShader(fadeShader);
            canvas.drawRect(0, fadeComplete, getWidth(),
                    fadeComplete + fadeLen, fadePaint);
            fadePaint.setShader(null);

            for (View header : stickyInside) {
                redrawStickyParts(canvas, header,
                        offsetWithin(header, this, true)
                                + header.getTranslationX(),
                        offsetWithin(header, this, false)
                                + header.getTranslationY());
            }
        }

        /** Offset layout view terhadap ancestor (tanpa
         *  translasi view itu sendiri). */
        private static int offsetWithin(View view, View ancestor,
                                        boolean horizontal) {
            int offset = 0;
            View current = view;
            while (current != null && current != ancestor) {
                offset += horizontal
                        ? current.getLeft() : current.getTop();
                current = current.getParent() instanceof View
                        ? (View) current.getParent() : null;
                // Translasi wadah antara ikut menggeser asal
                // tergambar header; translasi header sendiri
                // ditambahkan pemanggil.
                if (current != null && current != ancestor) {
                    offset += Math.round(horizontal
                            ? current.getTranslationX()
                            : current.getTranslationY());
                }
            }
            return offset;
        }

        private static boolean containsScrollAway(View view) {
            if (STICKY_SCROLL_AWAY_TAG.equals(view.getTag())
                    || STICKY_ANIMATED_TITLE_TAG.equals(
                            view.getTag())) {
                return true;
            }
            if (view instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) view;
                for (int i = 0; i < group.getChildCount(); i++) {
                    if (containsScrollAway(group.getChildAt(i))) {
                        return true;
                    }
                }
            }
            return false;
        }

        /**
         * Gambar ulang bagian header yang menetap (mis.
         * tombol kembali) di atas gradasi pudar, tanpa
         * judul scroll-away di dalamnya. offsetX/offsetY =
         * asal tergambar view ini dalam koordinat kolom.
         */
        private void redrawStickyParts(Canvas canvas, View view,
                                       float offsetX,
                                       float offsetY) {
            if (!(view instanceof ViewGroup)) {
                drawPartAt(canvas, view,
                        offsetX - view.getLeft()
                                - view.getTranslationX(),
                        offsetY - view.getTop()
                                - view.getTranslationY());
                return;
            }
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View child = group.getChildAt(i);
                if (child.getVisibility() != View.VISIBLE
                        || STICKY_SCROLL_AWAY_TAG.equals(
                                child.getTag())
                        || STICKY_ANIMATED_TITLE_TAG.equals(
                                child.getTag())) {
                    continue;
                }
                float childX = offsetX + child.getLeft()
                        + child.getTranslationX();
                float childY = offsetY + child.getTop()
                        + child.getTranslationY();
                if (child instanceof ViewGroup
                        && containsScrollAway(child)) {
                    redrawStickyParts(canvas, child,
                            childX, childY);
                } else {
                    drawPartAt(canvas, child,
                            childX - child.getLeft()
                                    - child.getTranslationX(),
                            childY - child.getTop()
                                    - child.getTranslationY());
                }
            }
        }

        /** Gambar satu bagian pada asal induknya. Di
         *  hardware canvas posisi node anak (left/top +
         *  translasi) diterapkan RenderNode, jadi canvas
         *  cukup digeser ke asal induk; di software canvas
         *  digeser sampai asal tergambar anak itu. */
        private void drawPartAt(Canvas canvas, View child,
                                float parentX, float parentY) {
            int save = canvas.save();
            try {
                if (canvas.isHardwareAccelerated()) {
                    canvas.translate(parentX, parentY);
                } else {
                    canvas.translate(
                            parentX + child.getLeft()
                                    + child.getTranslationX(),
                            parentY + child.getTop()
                                    + child.getTranslationY());
                }
                child.draw(canvas);
            } finally {
                canvas.restoreToCount(save);
            }
        }
    }

    /**
     * Header tab. Beranda/Jelajahi/Radio mengikuti mock
     * Denny: logo garis WaveBeat di kiri, judul tepat di
     * tengah layar, avatar di kanan. Saat scroll, sticky
     * menahan logo+avatar; judul berpenanda scroll-away
     * pergi bersama isi. Tab lain tetap judul kiri.
     */
    public static View header(Host host, String title, View extraRight) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        boolean logoHeader = extraRight == null && title != null
                && (title.equals("Beranda")
                || title.equals("Jelajahi")
                || title.equals("Radio"));
        if (logoHeader) {
            FrameLayout row = new FrameLayout(ctx);
            // Lingkaran 48dp (sama tinggi kolom cari);
            // padding vertikal dikurangi 4+4dp supaya
            // pusat lingkaran dan tinggi header persis
            // seperti sebelumnya, isi tidak bergeser.
            row.setPadding(dp(ctx, 20), host.insetTop() + dp(ctx, 10),
                    dp(ctx, 20), dp(ctx, 4));
            row.setOnApplyWindowInsetsListener((v, insets) -> {
                int top = insets.getSystemWindowInsetTop();
                if (top > 0) {
                    v.setPadding(v.getPaddingLeft(), top + dp(ctx, 10),
                            v.getPaddingRight(), v.getPaddingBottom());
                }
                return insets;
            });
            // Logo di dalam lingkaran frosted yang sama
            // dengan kaca tombol atas (topGlass), ukuran
            // lingkaran sama persis avatar dan tinggi
            // kolom cari (48dp), sejajar tengah vertikal
            // dengannya; garis logonya diskala sebanding
            // (31dp) supaya tetap ada napas di lingkaran.
            FrameLayout logoCircle = new FrameLayout(ctx);
            logoCircle.setBackground(topGlass(ctx));
            // Denny: logo diklik naik ke paling atas tab
            // yang sedang dibuka (Beranda/Jelajahi/Radio).
            ripple(logoCircle, 999, host.dark());
            a11y(logoCircle, "Kembali ke atas", null);
            logoCircle.setOnClickListener(v -> {
                View cur = v;
                while (cur != null
                        && !(cur instanceof ScrollView)) {
                    cur = cur.getParent() instanceof View
                            ? (View) cur.getParent() : null;
                }
                if (cur instanceof ScrollView) {
                    ScrollView sv = (ScrollView) cur;
                    if (reduceAnimations(ctx)) {
                        sv.scrollTo(0, 0);
                    } else {
                        sv.smoothScrollTo(0, 0);
                    }
                }
            });
            WaveBeatLogoView logo = new WaveBeatLogoView(ctx);
            logo.setBrandGradient(true);
            logo.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            logoCircle.addView(logo, centered(
                    dp(ctx, 31), dp(ctx, 31)));
            FrameLayout.LayoutParams logoLp = new FrameLayout.LayoutParams(
                    dp(ctx, TAB_HEADER_CIRCLE_DP),
                    dp(ctx, TAB_HEADER_CIRCLE_DP),
                    Gravity.LEFT | Gravity.CENTER_VERTICAL);
            row.addView(logoCircle, logoLp);
            TextView t = text(ctx, title, 32, true, p.text);
            t.setTag(STICKY_ANIMATED_TITLE_TAG);
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            if (Build.VERSION.SDK_INT >= 28) {
                t.setAccessibilityHeading(true);
            }
            // Judul dipusatkan terhadap lebar penuh header,
            // bukan sisa ruang antara logo dan avatar.
            FrameLayout.LayoutParams titleLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER);
            // Margin simetris supaya pusat judul = pusat layar.
            titleLp.leftMargin = dp(ctx, 72);
            titleLp.rightMargin = dp(ctx, 72);
            row.addView(t, titleLp);
            RoundImage avatar = new RoundImage(ctx, 999);
            avatar.setBackgroundColor(p.surface2);
            String photo = host.accountPhoto();
            if (photo != null && photo.startsWith("http")) {
                Img.load(avatar, photo, 96);
            }
            ripple(avatar, 999, host.dark());
            avatar.setOnClickListener(v -> host.avatarClicked());
            String accName = host.accountName();
            a11y(avatar, accName == null || accName.isEmpty()
                    ? "Akun dan Pengaturan"
                    : "Akun " + accName + ", buka Pengaturan", null);
            FrameLayout.LayoutParams avatarLp = new FrameLayout.LayoutParams(
                    dp(ctx, TAB_HEADER_CIRCLE_DP),
                    dp(ctx, TAB_HEADER_CIRCLE_DP),
                    Gravity.RIGHT | Gravity.CENTER_VERTICAL);
            row.addView(avatar, avatarLp);
            expandTouch(avatar);
            return row;
        }
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // Avatar/tombol 48dp sama tinggi kolom cari.
        // Baris ini sebelumnya sudah setinggi 48dp
        // (wadah tombol riwayat), jadi padding tetap
        // 14/8: pusat lingkaran dan posisi isi Perpus
        // tidak bergeser.
        row.setPadding(dp(ctx, 20), host.insetTop() + dp(ctx, 14),
                dp(ctx, 20), dp(ctx, 8));
        // Inset bisa tiba sesudah header dibangun (tab
        // awal): padding atas mengikuti inset sebenarnya
        // supaya judul tidak tertutup status bar.
        row.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            if (top > 0) {
                v.setPadding(v.getPaddingLeft(), top + dp(ctx, 14),
                        v.getPaddingRight(), v.getPaddingBottom());
            }
            return insets;
        });
        TextView t = text(ctx, title, 32, true, p.text);
        t.setTag(STICKY_SCROLL_AWAY_TAG);
        if (Build.VERSION.SDK_INT >= 28) {
            t.setAccessibilityHeading(true);
        }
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
        ripple(avatar, 999, host.dark());
        avatar.setOnClickListener(v -> host.avatarClicked());
        String accName = host.accountName();
        a11y(avatar, accName == null || accName.isEmpty()
                ? "Akun dan Pengaturan"
                : "Akun " + accName + ", buka Pengaturan", null);
        row.addView(avatar, new LinearLayout.LayoutParams(
                dp(ctx, TAB_HEADER_CIRCLE_DP),
                dp(ctx, TAB_HEADER_CIRCLE_DP)));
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
            ripple(btn, 999, host.dark());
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
            if (getVisibility() == View.VISIBLE && isAttachedToWindow()
                    && isShown()
                    && getWindowVisibility() == View.VISIBLE
                    && !reduceAnimations(getContext())) {
                postInvalidateDelayed(40);
            }
        }
    }

    static String fmtDur(int sec) {
        sec = Math.max(0, sec);
        int h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) {
            return h + ":" + (m < 10 ? "0" : "") + m
                    + ":" + (s < 10 ? "0" : "") + s;
        }
        return m + ":" + (s < 10 ? "0" : "") + s;
    }

    /** Artis tampilan lengkap (feat./artis kedua) bila
     *  parser menyediakannya; field artist tetap untuk
     *  pencocokan lirik/cover. */
    static String displayArtistOf(Api.Item item) {
        if (item == null) return "";
        String display = InnerTube.cleanDisplayArtistText(
                item.displayArtist == null ? ""
                        : item.displayArtist,
                item.artistId == null ? "" : item.artistId);
        if (!display.isEmpty()) return display;
        return InnerTube.cleanArtistText(
                item.artist == null ? "" : item.artist,
                item.artistId == null ? "" : item.artistId);
    }

    /** Penanda teks kecil: E eksplisit + posisi lanjut
     *  episode. Kosong bila tidak ada keduanya. */
    static String badgeSuffix(Api.Item item) {
        if (item == null) return "";
        StringBuilder b = new StringBuilder();
        if (item.explicit) b.append(" \u2022 E");
        if (item.playbackPositionSec > 0) {
            b.append(" \u2022 Lanjut ")
                    .append(fmtDur(item.playbackPositionSec));
        }
        return b.toString();
    }

    static String captionOf(Api.Item item) {
        if (item == null) return "";
        if (item.subtitle != null && !item.subtitle.isEmpty()) {
            String sub = item.subtitle;
            if ("song".equals(item.kind)
                    || "album".equals(item.kind)
                    || "single".equals(item.kind)
                    || "ep".equals(item.kind)) {
                sub = InnerTube.cleanDisplayArtistText(sub, "");
            }
            // Podcast: catatan feed RSS tidak pernah jadi
            // caption; nama channel/artis yang tampil.
            if ("podcast".equals(item.kind)
                    && sub.toLowerCase(java.util.Locale.ROOT)
                            .contains("rss")) {
                String ch = displayArtistOf(item);
                return (ch.isEmpty() ? "Podcast" : ch)
                        + badgeSuffix(item);
            }
            if (!sub.isEmpty()) return sub + badgeSuffix(item);
        }
        String artist = displayArtistOf(item);
        String base;
        switch (item.kind == null ? "" : item.kind) {
            case "song": base = artist.isEmpty() ? "Lagu" : "Lagu \u2022 " + artist; break;
            case "album": base = artist.isEmpty() ? "Album" : "Album \u2022 " + artist; break;
            case "artist": base = "Artis"; break;
            case "playlist": base = "Playlist"; break;
            case "podcast": base = "Podcast"; break;
            case "mix": base = artist.isEmpty() ? "Mix" : artist; break;
            default: base = artist; break;
        }
        return base + badgeSuffix(item);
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

    /** Kartu Album/Single/EP. Parser menormalisasi
     *  Single/EP jadi kind album; kind single/ep dan
     *  identitas halaman album dari cache/jalur lain
     *  tetap dikenali, playlist/podcast tidak ikut. */
    public static boolean isReleaseItem(Api.Item item) {
        if (item == null) return false;
        String kind = item.kind == null ? "" : item.kind;
        if ("album".equals(kind) || "single".equals(kind)
                || "ep".equals(kind)) return true;
        if ("MUSIC_PAGE_TYPE_ALBUM".equals(item.pageType)) {
            return true;
        }
        String browse = item.browseId == null ? "" : item.browseId;
        if (browse.startsWith("MPRE")) return true;
        String sub = item.subtitle == null ? "" : item.subtitle;
        String first = sub.split("\\s*[\\u2022\\u00b7|]\\s*")[0]
                .trim().toLowerCase(java.util.Locale.ROOT);
        return ("playlist".equals(kind) || kind.isEmpty())
                && (first.equals("album") || first.equals("single")
                        || first.equals("singel")
                        || first.equals("ep"));
    }

    /** Aksi tekan-lama yang bisa ditemukan TalkBack
     *  (menu lagu dari kartu/baris tanpa tombol titik).
     *  Menghormati longClickable saat aksi dijalankan,
     *  jadi kartu rak video yang long-press-nya dicabut
     *  tidak menawarkan menu lagu versi video. */
    static void addLongPressA11y(View v, String label) {
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(
                    View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                if (host.isLongClickable()) {
                    info.addAction(new android.view.accessibility
                            .AccessibilityNodeInfo.AccessibilityAction(
                            android.view.accessibility
                                    .AccessibilityNodeInfo.ACTION_LONG_CLICK,
                            Lang.t(host.getContext(), label)));
                }
            }
            @Override
            public boolean performAccessibilityAction(
                    View host, int action, android.os.Bundle args) {
                if (action == android.view.accessibility
                        .AccessibilityNodeInfo.ACTION_LONG_CLICK
                        && host.isLongClickable()) {
                    return host.performLongClick();
                }
                return super.performAccessibilityAction(
                        host, action, args);
            }
        });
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
        metaLp.setMarginStart(dp(ctx, 12));
        boolean current = PlayerService.currentSong() != null
                && item.videoId != null
                && item.videoId.equals(PlayerService.currentSong().videoId);
        TextView titleTv = oneLine(text(ctx, item.title, 15.5f,
                false, current ? ACCENT : p.text));
        // Tag untuk penanda aktif yang disegarkan tanpa
        // membangun ulang rak (Top songs artis).
        titleTv.setTag("wbSongTitle\u0001"
                + (item.videoId == null ? "" : item.videoId));
        meta.addView(titleTv);
        String subArtist = displayArtistOf(item);
        meta.addView(oneLine(text(ctx,
                subArtist.isEmpty() ? captionOf(item)
                        : subArtist + badgeSuffix(item),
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
            ripple(dots, 999, p.dark);
            dots.setOnClickListener(v -> host.songMenu(item.toSong()));
            expandTouch(dots);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    dp(ctx, paged ? 30 : 40), dp(ctx, 44));
            dlp.setMarginStart(dp(ctx, paged ? 2 : 4));
            row.addView(dots, dlp);
        }
        // Anak teks/cover tidak jadi fokus TalkBack
        // terpisah dari barisnya (label baris sudah
        // memuat judul+artis); tombol titik tetap fokus.
        cover.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        meta.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        // Ripple baris lagu terpotong membulat mengikuti
        // barisnya; titik tiga punya ripple lingkarannya
        // sendiri karena sentuhannya tidak sampai ke baris.
        ripple(row, 14, p.dark);
        row.setOnClickListener(v -> host.playItem(item, context));
        a11y(row, (current ? "Sedang diputar: " : "")
                + nzTitle(item)
                + (displayArtistOf(item).isEmpty()
                        ? "" : ", " + displayArtistOf(item))
                + (item.explicit ? ", eksplisit" : "")
                + (item.playbackPositionSec > 0
                        ? ", lanjut dari "
                                + fmtDur(item.playbackPositionSec)
                        : ""),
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
            addLongPressA11y(row, "Menu lagu");
        } else if (isReleaseItem(item)) {
            row.setOnLongClickListener(v -> {
                host.albumMenuLong(item);
                return true;
            });
            addLongPressA11y(row, "Menu album");
        }
        return row;
    }

    /** Large square (or round for artists) card, title+caption 1 line. */
    public static View itemCard(Host host, Api.Item item, boolean round,
                                int widthDp) {
        return itemCard(host, item, round, widthDp, false);
    }

    /**
     * menuDots=true hanya Dengarkan lagi (Denny
     * 2026-12-31: tahan lama di sana tidak bisa, jadi
     * titik tiga di samping judul): lagu membuka popup
     * lagu dari bawah, Album/Single/EP popup rilisan
     * dari bawah; tipe lain (playlist/mix/artis/podcast)
     * tanpa titik tiga, ketuk kartu tidak berubah.
     */
    public static View itemCard(Host host, Api.Item item, boolean round,
                                int widthDp, boolean menuDots) {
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
        // v1.29.4 (Denny: titik tiga Dengarkan lagi
        // tidak ada di HP): kartu lagu riwayat sering
        // membawa playlistId radio (RD...) sehingga
        // parser menandainya kind "mix", bukan "song",
        // dan syarat lama menyembunyikan titik tiganya
        // walau videoId lagu benihnya ada. Di rak ini
        // (menuDots) item bervideoId yang bukan rilisan/
        // artis/podcast adalah lagu yang ketuknya
        // memutar, jadi titik tiganya menu lagu.
        boolean songDots = menuDots && !round
                && item.videoId != null
                && !item.videoId.isEmpty()
                && !isReleaseItem(item)
                && !"artist".equals(item.kind)
                && !"podcast".equals(item.kind);
        boolean dots = songDots
                || (menuDots && !round && isReleaseItem(item));
        if (dots) {
            LinearLayout titleRow = new LinearLayout(ctx);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleRow.addView(title, tlp);
            FrameLayout dotBtn = new FrameLayout(ctx);
            IconView dotIcon = new IconView(ctx, IconView.DOTS);
            dotIcon.setIconColor(p.muted);
            dotBtn.addView(dotIcon, centered(dp(ctx, 20), dp(ctx, 20)));
            a11y(dotBtn, (songDots ? "Menu lagu "
                    : "Menu album ") + nzTitle(item), null);
            ripple(dotBtn, 999, p.dark);
            dotBtn.setOnClickListener(v -> {
                if (songDots) {
                    host.songMenu(item.toSong());
                } else {
                    SongMenu.showAlbum(host, item, false);
                }
            });
            expandTouch(dotBtn);
            titleRow.addView(dotBtn, new LinearLayout.LayoutParams(
                    dp(ctx, 32), dp(ctx, 32)));
            LinearLayout.LayoutParams rowLp =
                    new LinearLayout.LayoutParams(
                            w, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(ctx, 8);
            col.addView(titleRow, rowLp);
        } else {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    w, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(ctx, 8);
            if (round) title.setGravity(Gravity.CENTER);
            col.addView(title, tlp);
        }
        TextView cap = oneLine(text(ctx, captionOf(item), 13, false, p.muted));
        if (round) cap.setGravity(Gravity.CENTER);
        col.addView(cap, new LinearLayout.LayoutParams(
                w, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.setLayoutParams(new LinearLayout.LayoutParams(
                w, ViewGroup.LayoutParams.WRAP_CONTENT));
        coverWrap.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        title.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        cap.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // Ripple hanya di cover (radius cover), label di
        // bawahnya tidak ikut tertint seperti mock kartu.
        rippleChild(col, coverWrap, round ? 999 : 14, p.dark);
        col.setOnClickListener(v -> host.openItem(item));
        a11y(col, nzTitle(item) + ", " + captionOf(item)
                + (item.explicit ? ", eksplisit" : ""), null);
        // Tahan lama: lagu membuka menu lagu, Album/
        // Single/EP membuka menu rilisan sendiri (bukan
        // menu lagu rusak untuk item tanpa videoId).
        // Berlaku di semua rak/grid yang memakai kartu
        // ini, termasuk Dengarkan lagi (ketuknya tetap
        // langsung memutar di sana).
        if (isSongItem(item)) {
            col.setOnLongClickListener(v -> {
                host.songMenuLong(item.toSong());
                return true;
            });
            addLongPressA11y(col, "Menu lagu");
        } else if (isReleaseItem(item)) {
            col.setOnLongClickListener(v -> {
                host.albumMenuLong(item);
                return true;
            });
            addLongPressA11y(col, "Menu album");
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
                cardRows, null, 0, false);
    }

    public static View sectionView(Host host, Api.Section section,
                                   boolean cards, Runnable chevronClick,
                                   int cardRows, boolean playCards) {
        return sectionView(host, section, cards, chevronClick,
                cardRows, null, 0, playCards);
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
    /**
     * Tulisan Lihat Semua/Semua yang ripple merahnya
     * benar-benar melebar (Denny v1.24: sebelumnya
     * terlihat kepotong kotak). Akar: batas view hanya
     * setinggi 34dp dan padding kanan 0, jadi gelombang
     * ripple terpotong tepi kanan/atas/bawah view-nya
     * sendiri sebelum sempat melebar. Sekarang batas
     * view 48dp tinggi dengan padding simetris 16dp,
     * margin negatif mengembalikan posisi teks dan
     * tinggi baris persis seperti sebelumnya, dan induk
     * tidak memotong gambar yang meluber ke padding
     * halaman. Teks, ukuran, warna, klik tidak berubah.
     */
    public static void prepareSeeAll(TextView v, boolean dark) {
        Context ctx = v.getContext();
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setIncludeFontPadding(false);
        v.setPadding(dp(ctx, 16), 0, dp(ctx, 16), 0);
        ripple(v, 999, dark);
        v.post(() -> {
            View current = v.getParent() instanceof View
                    ? (View) v.getParent() : null;
            for (int i = 0; i < 3 && current != null; i++) {
                if (current instanceof ViewGroup) {
                    ViewGroup group = (ViewGroup) current;
                    group.setClipChildren(false);
                    group.setClipToPadding(false);
                }
                current = current.getParent() instanceof View
                        ? (View) current.getParent() : null;
            }
        });
    }

    /** Batas 48dp untuk ripple Lihat Semua; margin
     *  negatif menjaga baris judul tetap 34dp dan teks
     *  tetap di tepi kanan yang sama. */
    public static LinearLayout.LayoutParams seeAllLayoutParams(
            Context ctx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, 48));
        lp.topMargin = -dp(ctx, 7);
        lp.bottomMargin = -dp(ctx, 7);
        lp.rightMargin = -dp(ctx, 16);
        return lp;
    }

    public static View sectionChevron(Host host,
                                      Runnable click) {
        Context ctx = host.ctx();
        P p = palette(host.dark());
        TextView seeAll = text(ctx, "Lihat Semua", 16,
                false, p.text);
        prepareSeeAll(seeAll, p.dark);
        seeAll.setContentDescription(Lang.t(ctx, "Lihat Semua"));
        if (click != null) {
            seeAll.setOnClickListener(v -> click.run());
        }
        seeAll.setLayoutParams(seeAllLayoutParams(ctx));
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
        return sectionView(host, section, cards, chevronClick,
                cardRows, seeAllTextClick, frontLimit, false);
    }

    public static View sectionView(Host host, Api.Section section,
                                   boolean cards, Runnable chevronClick,
                                   int cardRows,
                                   Runnable seeAllTextClick,
                                   int frontLimit,
                                   boolean playCards) {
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
            if (Build.VERSION.SDK_INT >= 28) {
                titleTv.setAccessibilityHeading(true);
            }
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
                prepareSeeAll(seeAll, p.dark);
                a11y(seeAll, "Lihat semua " + nzTitle2(section), null);
                seeAll.setOnClickListener(
                        v -> seeAllTextClick.run());
                titleRow.addView(seeAll, seeAllLayoutParams(ctx));
            }
            head.addView(titleRow);
        } else {
            TextView plainTitle = oneLine(text(ctx, section.title,
                    22, true, p.text));
            if (Build.VERSION.SDK_INT >= 28) {
                plainTitle.setAccessibilityHeading(true);
            }
            head.addView(plainTitle);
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
                                "artist".equals(item.kind), 128,
                                playCards && !section.videoShelf);
                        if (section.videoShelf) {
                            card.setOnClickListener(v ->
                                    host.playVideoAsAudio(item));
                            // Tekan lama tidak boleh membuka
                            // menu lagu versi video (melewati
                            // tukar ke versi audio resmi);
                            // menu rilisan Album/Single/EP
                            // tetap aman dan dipertahankan.
                            if (!isReleaseItem(item)) {
                                card.setOnLongClickListener(null);
                                card.setLongClickable(false);
                            }
                        } else if (playCards) {
                            // Dengarkan lagi: ketuk kartu
                            // langsung memutar, bukan membuka
                            // halaman (yang bisa kosong).
                            final List<Api.Item> ctxItems = items;
                            card.setOnClickListener(v ->
                                    host.playItem(item, ctxItems));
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
                    if (i > 0) plp.setMarginStart(dp(ctx, 14));
                    row.addView(colPair, plp);
                }
            } else {
                int shown = 0;
                for (Api.Item item : items) {
                    shown++;
                    View card = itemCard(host, item,
                            "artist".equals(item.kind), 158,
                            playCards && !section.videoShelf);
                    if (section.videoShelf) {
                        card.setOnClickListener(v ->
                                host.playVideoAsAudio(item));
                        if (!isReleaseItem(item)) {
                            card.setOnLongClickListener(null);
                            card.setLongClickable(false);
                        }
                    } else if (playCards) {
                        final List<Api.Item> ctxItems = items;
                        card.setOnClickListener(v ->
                                host.playItem(item, ctxItems));
                    }
                    LinearLayout.LayoutParams clp =
                            (LinearLayout.LayoutParams)
                                    card.getLayoutParams();
                    if (shown > 1) clp.setMarginStart(dp(ctx, 14));
                    row.addView(card);
                }
            }
            hsv.addView(row);
            wrap.addView(hsv);
        }
        return wrap;
    }

    /** Segarkan warna judul baris lagu di bawah root
     *  mengikuti lagu yang sedang bunyi, tanpa membangun
     *  ulang rak/halaman (scroll + halaman geser Top
     *  songs tidak hilang saat lagu berganti). */
    public static void refreshSongRowMarkers(View root,
                                             boolean dark) {
        if (root == null) return;
        String cur = PlayerService.currentSong() == null
                ? "" : PlayerService.currentSong().videoId;
        refreshMarkersWalk(root, cur == null ? "" : cur,
                palette(dark).text);
    }

    private static void refreshMarkersWalk(View v, String cur,
                                           int normal) {
        Object tag = v.getTag();
        if (v instanceof TextView && tag instanceof String
                && ((String) tag).startsWith("wbSongTitle\u0001")) {
            String vid = ((String) tag).substring(
                    "wbSongTitle\u0001".length());
            ((TextView) v).setTextColor(
                    !cur.isEmpty() && cur.equals(vid)
                            ? ACCENT : normal);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                refreshMarkersWalk(g.getChildAt(i), cur, normal);
            }
        }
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
        int screenW = windowWidth(ctx);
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
            if (pg > 0) plp.setMarginStart(0);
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
            GradientDrawable dotOn = rounded(p.text, dp(ctx, 3));
            GradientDrawable dotOff = rounded(p.line, dp(ctx, 3));
            for (int i = 0; i < pageCount; i++) {
                View d = new View(ctx);
                d.setBackground(i == 0 ? dotOn : dotOff);
                LinearLayout.LayoutParams dlp =
                        new LinearLayout.LayoutParams(dp(ctx, 6), dp(ctx, 6));
                if (i > 0) dlp.setMarginStart(dp(ctx, 6));
                dots.addView(d, dlp);
                dotViews.add(d);
            }
            final int[] lastDotPage = {0};
            hsv.setOnScrollChangeListener((v, x, y, ox, oy) -> {
                int page = Math.round(
                        (float) Math.abs(x) / Math.max(1, pageW));
                page = Math.max(0, Math.min(pageCount - 1, page));
                if (page == lastDotPage[0]) return;
                lastDotPage[0] = page;
                for (int i = 0; i < dotViews.size(); i++) {
                    dotViews.get(i).setBackground(
                            i == page ? dotOn : dotOff);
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
        final int[] activePointer = {-1};
        scroll.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    activePointer[0] = e.getPointerId(0);
                    startY[0] = e.getRawY();
                    pulling[0] = scroll.getScrollY() <= 0;
                    return false;
                case MotionEvent.ACTION_POINTER_DOWN:
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    if (e.findPointerIndex(activePointer[0]) < 0) {
                        return false;
                    }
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
                case MotionEvent.ACTION_POINTER_UP: {
                    if (e.getPointerId(e.getActionIndex())
                            == activePointer[0]) {
                        pulling[0] = false;
                        activePointer[0] = -1;
                        if (!refreshing[0]) {
                            indicator.animate().alpha(0f)
                                    .translationY(-dp(ctx, 56))
                                    .setDuration(animMs(ctx, 220))
                                    .start();
                        }
                    }
                    return false;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = e.getRawY() - startY[0];
                    boolean trigger = e.getActionMasked()
                            == MotionEvent.ACTION_UP
                            && pulling[0] && !refreshing[0]
                            && scroll.getScrollY() <= 0 && dy > dp(ctx, 96);
                    activePointer[0] = -1;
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
