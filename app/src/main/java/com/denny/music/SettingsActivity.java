package com.denny.music;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * Halaman Pengaturan (Denny, 2026-12-18): seperti mockup yang
 * disetujui -- kartu profil (nama YouTube terhubung, email di
 * bawahnya), kelompok Tampilan / Pemutaran / Lirik / Unduhan &
 * Cache / Tentang, ikon warna-warni. Klik avatar di mana pun
 * masuk ke sini; tema, keluar akun, dan diagnostik ada di dalam.
 * Ketuk baris Versi WaveBeat membuka dialog About (tidak ada
 * baris About terpisah). Pilihan bahasa aplikasi ada.
 */
public class SettingsActivity extends Activity {

    public static final String PREFS = "wavebeat_settings";

    private boolean dark;
    private String langCode = "id";
    private Ui.P p;
    private SharedPreferences prefs;

    // Subset B: sub-halaman di dalam activity yang sama
    // (manifest tidak diubah): Equalizer monokrom dan daftar
    // Unduhan offline. Tombol kembali sistem kembali ke
    // Pengaturan utama dulu, bukan keluar aplikasi.
    private static final int PAGE_MAIN = 0;
    private static final int PAGE_EQUALIZER = 1;
    private static final int PAGE_DOWNLOADS = 2;
    private static final int PAGE_APP_ICONS = 3;
    private static final int PAGE_TAMPILAN = 4;
    private static final int PAGE_BAHASA = 5;
    private static final int PAGE_PEMUTARAN = 6;
    private static final int PAGE_LIRIK = 7;
    private static final int PAGE_UNDUHAN = 8;
    private static final int PAGE_AKUN = 9;
    private static final int PAGE_TENTANG = 10;
    private static final int PAGE_DIAGNOSTIK = 11;
    private int page = PAGE_MAIN;
    private int displayedPage = -1;
    private View currentRoot;
    private int navAnimDir = 0; // 1 maju, -1 kembali, 0 tanpa animasi
    // Masuk/keluar activity beranimasi sama seperti
    // subhalaman (Beta v1.29.32); recreate/resume tidak.
    private boolean pageEnterPending = false;
    private boolean pageClosing = false;
    // Gambar halaman lama antar-activity (Beta
    // v1.29.37): bergeser 25% + meredup di belakang
    // Pengaturan, kembali persis saat keluar.
    private android.widget.ImageView pageUnderImg;
    private View pageUnderDim;
    private ScrollView currentScroll;
    // Denny, 2026-12-29: Pengaturan yang dibuka dari awal
    // selalu scroll 0; membuka pilihan/halaman turunan lalu
    // kembali mempertahankan posisi halaman sebelumnya.
    // Posisi disimpan per halaman selama activity ini hidup
    // dan lewat Bundle saat recreate (tema/bahasa/font/
    // aksen/login/backup), bukan persisten antar bukaan.
    private final int[] pageScrollY = new int[16];
    private ScrollView pendingScroll;
    private int pendingScrollPage = -1;
    private int pendingScrollY = 0;
    private boolean resumedOnce = false;
    private android.app.Dialog activeDialog;
    private long lastUpdateCheckMs = 0;
    private final java.util.List<Fx8dView> diagrams =
            new java.util.ArrayList<>();
    // Penyegar tampilan baris efek per kunci pref (slider/
    // switch section Equalizer), diisi ulang tiap halaman
    // Equalizer dibangun; dipakai tombol reset section
    // supaya baris ikut kembali ke bawaan tanpa rebuild
    // halaman (scroll/fokus/diagram tidak lompat).
    private final java.util.Map<String, Runnable>
            fxRowRefreshers = new java.util.HashMap<>();
    private static final java.util.Set<String> emailAttempted =
            java.util.Collections.synchronizedSet(
                    new java.util.HashSet<>());

    @Override
    public void onBackPressed() {
        if (page != PAGE_MAIN) {
            navAnimDir = -1;
            build();
        } else {
            closePage();
        }
    }

    /** Kembali dari Pengaturan utama: halaman meluncur
     *  keluar ke kanan, halaman lama di belakang kembali
     *  terang. Kurangi animasi = langsung selesai. */
    private void closePage() {
        if (pageClosing) return;
        if (!Ui.pageAnimEnabled(this) || currentRoot == null) {
            finish();
            return;
        }
        pageClosing = true;
        getWindow().setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        Color.TRANSPARENT));
        View old = currentRoot;
        if (old.getParent() instanceof ViewGroup) {
            ((ViewGroup) old.getParent()).removeView(old);
        }
        FrameLayout stage = new FrameLayout(this);
        View dim = pageUnderDim != null
                ? pageUnderDim : Ui.pageDim(this);
        if (dim.getParent() instanceof ViewGroup) {
            ((ViewGroup) dim.getParent()).removeView(dim);
        }
        // Redup mengikuti posisi luncuran saat ini
        // (kembali di tengah luncuran masuk tidak lompat).
        dim.setAlpha(0.45f * Math.max(0f, Math.min(1f,
                1f - old.getTranslationX() / Math.max(1,
                        getResources().getDisplayMetrics()
                                .widthPixels))));
        View underView = pageUnderImg != null
                && pageUnderImg.getParent() instanceof View
                ? (View) pageUnderImg.getParent()
                : pageUnderImg;
        if (underView != null) {
            if (underView.getParent()
                    instanceof ViewGroup) {
                ((ViewGroup) underView.getParent())
                        .removeView(underView);
            }
            stage.addView(underView, Ui.matchParent());
        }
        stage.addView(dim, Ui.matchParent());
        stage.addView(old, Ui.matchParent());
        stage.addView(Ui.pageBlocker(this), Ui.matchParent());
        setContentView(stage);
        View under = pageUnderImg != null
                && pageUnderImg.getParent() instanceof View
                ? (View) pageUnderImg.getParent()
                : pageUnderImg;
        Ui.pageExitActivity(this, old, dim, this::finish,
                under);
    }

    @Override
    public void finish() {
        // Transisi sistem dimatikan SEBELUM finish
        // (Beta v1.29.38 jahitan akhir).
        Ui.noWindowTransition(this);
        super.finish();
    }

    @Override
    public void startActivityForResult(Intent intent,
                                       int requestCode) {
        super.startActivityForResult(intent, requestCode);
        // Halaman login meluncur masuk sendiri (level
        // konten); pemilih dokumen (71/72) tetap animasi
        // sistem.
        if (requestCode == 42) overridePendingTransition(0, 0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (resumedOnce) {
            // Nilai yang bisa basi saat kembali (akun, ikon,
            // unduhan, EQ) disegarkan, scroll dipertahankan.
            if (page == PAGE_DOWNLOADS) {
                showDownloadsPage();
            } else if (page == PAGE_APP_ICONS) {
                showAppIconsPage();
            } else if (page == PAGE_EQUALIZER) {
                showEqualizerPage();
            } else if (page >= PAGE_TAMPILAN) {
                showCategory(page);
            } else {
                build();
            }
        }
        resumedOnce = true;
        for (Fx8dView d : diagrams) d.setRunning(true);
        // Kembali dari izin "pasang aplikasi": pakai APK
        // pembaruan yang sudah terunduh, jangan unduh ulang.
        Updater.resumePendingInstall(this);
    }

    @Override
    protected void onPause() {
        if (!pageClosing) Ui.capturePageUnder(this);
        super.onPause();
        for (Fx8dView d : diagrams) d.setRunning(false);
        if (pageClosing && !isFinishing()) finish();
    }

    @Override
    protected void onDestroy() {
        if (activeDialog != null && activeDialog.isShowing()) {
            try { activeDialog.dismiss(); }
            catch (Throwable ignored) {}
        }
        diagrams.clear();
        Ui.recyclePageUnder(pageUnderImg);
        pageUnderImg = null;
        super.onDestroy();
    }

    /** Simpan posisi halaman yang sedang tampil sebelum
     *  diganti halaman turunan/refresh/recreate. Bila
     *  pemulihan scroll belum sempat jalan, posisi tujuan
     *  yang dipertahankan, bukan 0 sesaat. */
    private void captureCurrentScroll() {
        if (currentScroll == null || displayedPage < 0
                || displayedPage >= pageScrollY.length) {
            return;
        }
        pageScrollY[displayedPage] =
                pendingScroll == currentScroll
                        && pendingScrollPage == displayedPage
                        ? pendingScrollY
                        : currentScroll.getScrollY();
    }

    private void restorePageScroll(ScrollView scroll,
                                   int forPage) {
        if (scroll == null || forPage < 0
                || forPage >= pageScrollY.length) {
            return;
        }
        final int y = Math.max(0, pageScrollY[forPage]);
        if (y == 0) {
            if (pendingScroll == scroll) {
                pendingScroll = null;
                pendingScrollPage = -1;
                pendingScrollY = 0;
            }
            return;
        }
        pendingScroll = scroll;
        pendingScrollPage = forPage;
        pendingScrollY = y;
        scroll.post(() -> {
            if (currentScroll != scroll
                    || displayedPage != forPage) {
                return;
            }
            scroll.scrollTo(0, y);
            if (pendingScroll == scroll) {
                pendingScroll = null;
                pendingScrollPage = -1;
                pendingScrollY = 0;
            }
        });
    }

    /** recreate aman: simpan scroll, jangan setelah
     *  finishing/destroyed. */
    private void safeRecreate() {
        if (isFinishing() || isDestroyed()) return;
        captureCurrentScroll();
        recreate();
    }

    @Override
    public void recreate() {
        captureCurrentScroll();
        super.recreate();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        captureCurrentScroll();
        outState.putInt("settingsPage",
                displayedPage >= 0 ? displayedPage : page);
        outState.putIntArray("settingsScrollY",
                pageScrollY.clone());
        super.onSaveInstanceState(outState);
    }

    private String t(String id, String english) {
        // v1.7.6 (Denny): bahasa dibanyakin -- selain id/en,
        // teks Pengaturan ikut kamus Lang; yang belum ada di
        // kamus jatuh ke English, bukan campur Indonesia.
        if ("id".equals(langCode)) return id;
        if ("en".equals(langCode)) return english;
        String tr = Lang.t(this, id);
        return tr.equals(id) ? english : tr;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.noWindowTransition(this);
        Ui.refreshAccent(this);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        dark = NativeData.isDark(this);
        langCode = Lang.code(this);
        p = Ui.palette(dark);
        pageEnterPending = savedInstanceState == null
                && Ui.pageAnimEnabled(this);
        setupWindow();
        if (savedInstanceState != null) {
            // Recreate/restore activity yang sama (pilihan
            // tema, bahasa, font, aksen, login, backup):
            // halaman dan scroll sebelumnya dipertahankan.
            int[] saved = savedInstanceState
                    .getIntArray("settingsScrollY");
            if (saved != null) {
                System.arraycopy(saved, 0, pageScrollY, 0,
                        Math.min(saved.length,
                                pageScrollY.length));
            }
            page = savedInstanceState.getInt("settingsPage",
                    PAGE_MAIN);
            if (page == PAGE_DOWNLOADS) {
                showDownloadsPage();
            } else if (page == PAGE_APP_ICONS) {
                showAppIconsPage();
            } else if (page == PAGE_EQUALIZER) {
                showEqualizerPage();
            } else if (page >= PAGE_TAMPILAN) {
                showCategory(page);
            } else {
                build();
            }
        } else if (getIntent() != null && "downloads".equals(
                getIntent().getStringExtra("page"))) {
            // Arah mode offline: langsung ke daftar Unduhan;
            // kembali ke Pengaturan utama tetap dari atas.
            showDownloadsPage();
        } else {
            // Dibuka dari awal: selalu scroll 0.
            build();
        }
    }

    private void setupWindow() {
        Window w = getWindow();
        // Transparan hanya selagi halaman meluncur masuk;
        // sesudahnya opak lagi (recreate tidak mengedipkan
        // halaman lama).
        w.setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        pageEnterPending ? Color.TRANSPARENT
                                : (dark ? p.bg : 0xFFF5F5F7)));
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        // Tema gelap: ikon status bar putih; terang: hitam.
        Ui.applySystemBars(w, dark);
    }

    private int insetTop() {
        try {
            int id = getResources().getIdentifier(
                    "status_bar_height", "dimen", "android");
            return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Kerangka halaman: inset nyata (status/nav/cutout),
     *  lebar konten dibatasi di layar lebar, scroll
     *  dipulihkan sesudah recreate. Mengembalikan kolom. */
    private LinearLayout pageRoot() {
        // Halaman lama (utama/turunan) menyimpan posisinya;
        // halaman tujuan memulihkan posisinya sendiri.
        captureCurrentScroll();
        final int forPage = page;
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(dark ? p.bg : 0xFFF5F5F7);
        ScrollView scroll = new Ui.StickyScrollView(this);
        currentScroll = scroll;
        displayedPage = forPage;
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 18), insetTop() + Ui.dp(this, 10),
                Ui.dp(this, 18), Ui.dp(this, 44));
        int screenW = getResources().getDisplayMetrics()
                .widthPixels;
        int colW = Math.min(screenW, Ui.dp(this, 680));
        ScrollView.LayoutParams colLp = new ScrollView.LayoutParams(
                colW, ViewGroup.LayoutParams.WRAP_CONTENT);
        colLp.gravity = Gravity.CENTER_HORIZONTAL;
        scroll.addView(col, colLp);
        root.addView(scroll, Ui.matchParent());
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = insets.getSystemWindowInsetTop();
            int bottom = insets.getSystemWindowInsetBottom();
            int left = insets.getSystemWindowInsetLeft();
            int right = insets.getSystemWindowInsetRight();
            col.setPadding(Ui.dp(this, 18) + left,
                    top + Ui.dp(this, 10),
                    Ui.dp(this, 18) + right,
                    bottom + Ui.dp(this, 44));
            return insets;
        });
        // Denny (2027-01-01): buka halaman Pengaturan
        // beranimasi seperti mock GIF -- halaman baru
        // meluncur dari kanan, halaman lama bergeser
        // sedikit ke kiri dan meredup; kembali terbalik.
        // Rebuild biasa (tema/bahasa/resume) tanpa animasi.
        View oldRoot = currentRoot;
        int dir = navAnimDir; navAnimDir = 0;
        currentRoot = root;
        if (dir != 0 && oldRoot != null && oldRoot != root
                && Ui.pageAnimEnabled(this)) {
            if (oldRoot.getParent() instanceof ViewGroup)
                ((ViewGroup) oldRoot.getParent()).removeView(oldRoot);
            FrameLayout stage = new FrameLayout(this);
            stage.setBackgroundColor(dark ? p.bg : 0xFFF5F5F7);
            Runnable end = () -> {
                if (currentRoot == root) {
                    if (root.getParent() instanceof ViewGroup)
                        ((ViewGroup) root.getParent()).removeView(root);
                    setContentView(root);
                    getWindow().setBackgroundDrawable(
                            new android.graphics.drawable
                                    .ColorDrawable(dark ? p.bg
                                            : 0xFFF5F5F7));
                }
            };
            if (dir > 0) {
                stage.addView(oldRoot, Ui.matchParent());
                stage.addView(root, Ui.matchParent());
                setContentView(stage);
                Ui.pageEnter(this, root, null, end, oldRoot);
            } else {
                // Kembali terbalik persis (Beta v1.29.32):
                // subhalaman meluncur keluar ke kanan,
                // halaman utama kembali dari geseran 25%
                // kiri + alpha 0,55 di bawahnya.
                int w = getResources().getDisplayMetrics()
                        .widthPixels;
                root.setTranslationX(-w * 0.25f);
                root.setAlpha(0.55f);
                stage.addView(root, Ui.matchParent());
                stage.addView(oldRoot, Ui.matchParent());
                setContentView(stage);
                Ui.pageExit(this, oldRoot, null, end, root);
            }
        } else if (pageEnterPending && oldRoot == null) {
            // Masuk Pengaturan dari halaman lain: sama
            // seperti masuk subhalaman, halaman lama di
            // belakang jendela translusen meredup.
            pageEnterPending = false;
            FrameLayout stage = new FrameLayout(this);
            View dim = Ui.pageDim(this);
            pageUnderDim = dim;
            // Beta v1.29.38: luncuran mulai sekarang,
            // wadah halaman lama bergeser sejak frame
            // pertama; gambar PixelCopy yang tiba
            // belakangan masuk ke wadah yang sama.
            FrameLayout underHolder = Ui.pageUnderHolder(this);
            stage.addView(underHolder, Ui.matchParent());
            stage.addView(dim, Ui.matchParent());
            stage.addView(root, Ui.matchParent());
            View enterBlocker = Ui.pageBlocker(this);
            stage.addView(enterBlocker, Ui.matchParent());
            root.setTranslationX(getResources()
                    .getDisplayMetrics().widthPixels);
            setContentView(stage);
            Ui.takePageUnder(bmp -> {
                if (bmp == null) return;
                if (isFinishing()) {
                    bmp.recycle();
                    return;
                }
                pageUnderImg = Ui.pageUnderImage(this,
                        bmp, 0, 0);
                underHolder.addView(pageUnderImg,
                        Ui.matchParent());
            });
            Ui.pageEnter(this, root, dim, () -> {
                enterBlocker.setVisibility(View.GONE);
                if (currentRoot == root && !pageClosing) {
                    // Wadah + redup tetap di belakang root
                    // untuk luncuran kembali; root tidak
                    // dipindah keluar stage (memindah
                    // membuang wadah halaman lama).
                    getWindow().setBackgroundDrawable(
                            new android.graphics.drawable
                                    .ColorDrawable(
                                            dark ? p.bg
                                            : 0xFFF5F5F7));
                }
            }, underHolder);
        } else {
            setContentView(root);
        }
        // Membuka (lagi) subhalaman dari daftar kategori
        // selalu mulai dari atas; refresh/recreate di
        // halaman yang sama tetap memulihkan posisinya.
        if (dir > 0 && forPage != PAGE_MAIN
                && forPage >= 0 && forPage < pageScrollY.length) {
            pageScrollY[forPage] = 0;
            scroll.scrollTo(0, 0);
        }
        restorePageScroll(scroll, forPage);
        return col;
    }

    private JSONObject account() {
        try {
            String raw = NativeData.accountJson(this);
            if (raw != null && raw.startsWith("{")) return new JSONObject(raw);
        } catch (Throwable ignored) {}
        return null;
    }

    private void build() {
        page = PAGE_MAIN;
        diagrams.clear();
        LinearLayout col = pageRoot();
        TextView title = Ui.text(this, t("Pengaturan", "Settings"), 28, true, p.text);
        title.setGravity(Gravity.CENTER);
        col.addView(title);
        col.addView(profileWithUpdateCard(), topLp(20));
        LinearLayout cats = group();
        cats.setLayoutParams(topLp(18));
        Object[][] rows = {
            {Ui.IconView.PALETTE, 0xFF7C3AED, 0xFF2563EB, t("Tampilan","Appearance"), t("Tema, warna aksen, ikon aplikasi","Theme, accent colour, app icon"), PAGE_TAMPILAN},
            {Ui.IconView.GLOBE, 0xFF0EA5E9, 0xFF2563EB, t("Bahasa","Language"), t("Bahasa aplikasi, konten, wilayah","App language, content, region"), PAGE_BAHASA},
            {Ui.IconView.PLAY, 0xFFF97316, 0xFFEF4444, t("Pemutaran","Playback"), t("Kualitas audio, crossfade, timer","Audio quality, crossfade, timer"), PAGE_PEMUTARAN},
            {Ui.IconView.SORT, 0xFF111111, 0xFF4B4B4F, t("Equalizer","Equalizer"), t("Bass, vokal, treble, dan efek suara","Bass, vocals, treble, and sound effects"), PAGE_EQUALIZER},
            {Ui.IconView.MIC, 0xFFEC4899, 0xFF7C3AED, t("Lirik","Lyrics"), t("Sumber, ukuran, dan font lirik","Lyrics source, size, and font"), PAGE_LIRIK},
            {Ui.IconView.DOWNLOAD, 0xFF0EA5E9, 0xFF2563EB, t("Unduhan & Cache","Downloads & Cache"), t("Unduhan offline dan batas cache","Offline downloads and cache limit"), PAGE_UNDUHAN},
            {Ui.IconView.PERSON, 0xFF22C55E, 0xFF16A34A, t("Akun","Account"), t("Login dan putar full","Sign-in and full playback"), PAGE_AKUN},
            {Ui.IconView.INFO, 0xFF0EA5E9, 0xFF64748B, t("Tentang","About"), t("Versi, privasi, dan info WaveBeat","Version, privacy, and WaveBeat info"), PAGE_TENTANG},
            {Ui.IconView.BUG, 0xFFF97316, 0xFFEF4444, t("Diagnostik","Diagnostics"), t("Catatan pemutaran dan halaman","Playback and page logs"), PAGE_DIAGNOSTIK},
        };
        for (int i = 0; i < rows.length; i++) {
            Object[] r = rows[i];
            final int target = (Integer) r[5];
            cats.addView(valueRow((Integer) r[0], (Integer) r[1], (Integer) r[2],
                    (String) r[3], (String) r[4], "",
                    () -> { navAnimDir = 1; if (target == PAGE_EQUALIZER) showEqualizerPage(); else showCategory(target); }));
            if (i < rows.length - 1) cats.addView(divider());
        }
        col.addView(cats);
        TextView foot = Ui.text(this,
                t("Dibuat dengan \u2764\uFE0F di Indonesia", "Made with \u2764\uFE0F in Indonesia")
                + "\n\u00A9 " + java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
                + " WaveBeat \u2022 " + t("Versi","Version") + " " + versionName()
                + " " + versionChannel() + " \uD83C\uDF0A",
                13, false, p.muted);
        foot.setGravity(Gravity.CENTER);
        col.addView(foot, topLp(22));
    }

    private void showCategory(int target) {
        page = target;
        buildCategoryBody();
    }

    private String categoryTitle() {
        switch (page) {
            case PAGE_TAMPILAN: return t("Tampilan","Appearance");
            case PAGE_BAHASA: return t("Bahasa","Language");
            case PAGE_PEMUTARAN: return t("Pemutaran","Playback");
            case PAGE_LIRIK: return t("Lirik","Lyrics");
            case PAGE_UNDUHAN: return t("Unduhan & Cache","Downloads & Cache");
            case PAGE_AKUN: return t("Akun","Account");
            case PAGE_TENTANG: return t("Tentang","About");
            default: return t("Diagnostik","Diagnostics");
        }
    }
    private String categorySubtitle() {
        switch (page) {
            case PAGE_TAMPILAN: return t("Tema, warna, ikon, dan cover WaveBeat.","Theme, colour, icon, and WaveBeat covers.");
            case PAGE_BAHASA: return t("Bahasa aplikasi, konten, dan wilayah.","App language, content, and region.");
            case PAGE_PEMUTARAN: return t("Kualitas, crossfade, dan timer tidur.","Quality, crossfade, and sleep timer.");
            case PAGE_LIRIK: return t("Sumber, ukuran, dan font lirik.","Lyrics source, size, and font.");
            case PAGE_UNDUHAN: return t("Unduhan offline dan batas cache.","Offline downloads and cache limit.");
            case PAGE_AKUN: return t("Login dan putar full.","Sign-in and full playback.");
            case PAGE_TENTANG: return t("Versi dan info WaveBeat.","Version and WaveBeat info.");
            default: return t("Catatan pemutaran dan halaman.","Playback and page logs.");
        }
    }
    private void categoryHeader(LinearLayout col) {
        // Denny (2027-01-02): tombol kembali di setiap
        // halaman Pengaturan dihilangkan, kembali pakai
        // sistem. Judul langsung di atas.
        TextView title = Ui.text(this, titleCaseWords(categoryTitle()), 32, true, p.text);
        title.setIncludeFontPadding(true);
        title.setPadding(0, Ui.dp(this,4), 0, Ui.dp(this,2));
        col.addView(title, topLp(6));
        TextView sub = Ui.text(this, categorySubtitle(), 14.5f, false, p.muted);
        sub.setIncludeFontPadding(true);
        col.addView(sub, topLp(2));
        View hero = categoryHero();
        if (hero != null) col.addView(hero, topLp(20));
    }

    // ---- komponen visual subhalaman (mock disetujui) ----
    // Hero pastel di tengah + kartu putih berjarak lega.
    // Ikon baris lama tidak diubah; pilihan yang dulu popup
    // kini kartu inline, tetapi pref/aksi persis sama.

    private class HeroDecorView extends View {
        HeroDecorView() { super(SettingsActivity.this); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            super.onDraw(c);
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            float w = getWidth(), h = getHeight();
            paint.setColor(dark ? 0x14FFFFFF : 0x33FFFFFF);
            c.drawCircle(w * 0.08f, h * 0.05f, w * 0.30f, paint);
            c.drawCircle(w * 0.96f, h * 0.95f, w * 0.34f, paint);
            int[] dots = {0xFFFA2D55, 0xFFF59E0B, 0xFF3B82F6, 0xFF8B5CF6};
            float[][] pos = {{0.14f,0.20f},{0.21f,0.34f},{0.86f,0.20f},{0.79f,0.34f}};
            for (int i = 0; i < dots.length; i++) {
                paint.setColor(dots[i]);
                c.drawCircle(w * pos[i][0], h * pos[i][1], Ui.dp(SettingsActivity.this, i % 2 == 0 ? 5 : 4), paint);
            }
        }
    }

    private class StorageRingView extends View {
        private final float fraction;
        StorageRingView(float fraction) {
            super(SettingsActivity.this);
            this.fraction = Math.max(0.02f, Math.min(1f, fraction));
        }
        @Override protected void onDraw(android.graphics.Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight();
            float stroke = Ui.dp(SettingsActivity.this, 17);
            android.graphics.RectF r = new android.graphics.RectF(
                    stroke / 2f + 2, stroke / 2f + 2, w - stroke / 2f - 2, h - stroke / 2f - 2);
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            paint.setColor(dark ? 0xFF3A3A3C : 0xFFD8DEE9);
            c.drawArc(r, 0, 360, false, paint);
            paint.setColor(0xFFFA2D55);
            c.drawArc(r, -90, 360 * fraction, false, paint);
        }
    }

    private class PhonePreviewView extends View {
        private final String mode;
        PhonePreviewView(String mode) { super(SettingsActivity.this); this.mode = mode; }
        @Override protected void onDraw(android.graphics.Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight();
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            float rad = Ui.dp(SettingsActivity.this, 18);
            boolean lightSide = !"dark".equals(mode);
            boolean darkSide = !"light".equals(mode);
            // Badan ponsel: Sistem separuh terang separuh gelap.
            paint.setColor(0xFFFFFFFF);
            c.drawRoundRect(new android.graphics.RectF(1, 1, w - 1, h - 1), rad, rad, paint);
            if (darkSide) {
                paint.setColor(0xFF111116);
                float left = "system".equals(mode) ? w / 2f : 1;
                c.save();
                c.clipRect(left, 0, w, h);
                c.drawRoundRect(new android.graphics.RectF(1, 1, w - 1, h - 1), rad, rad, paint);
                c.restore();
            }
            float pad = w * 0.12f;
            // Garis judul + kotak-kotak kecil.
            paint.setColor(lightSide ? 0xFF111116 : 0xFFFFFFFF);
            c.drawRoundRect(new android.graphics.RectF(pad, h * 0.09f, w * 0.48f, h * 0.09f + Ui.dp(SettingsActivity.this,5)),
                    Ui.dp(SettingsActivity.this,3), Ui.dp(SettingsActivity.this,3), paint);
            int[] tile = {0xFFFA2D55, 0xFFE5E7EB, 0xFF3A3A3C, 0xFF3A3A3C};
            float tw = (w - pad * 2 - Ui.dp(SettingsActivity.this,12)) / 4f;
            for (int i = 0; i < 4; i++) {
                paint.setColor(tile[i]);
                float x = pad + i * (tw + Ui.dp(SettingsActivity.this,4));
                c.drawRoundRect(new android.graphics.RectF(x, h * 0.20f, x + tw, h * 0.20f + tw),
                        Ui.dp(SettingsActivity.this,5), Ui.dp(SettingsActivity.this,5), paint);
            }
            paint.setColor(darkSide && !"system".equals(mode) ? 0xFF3A3A3C : 0xFF111116);
            c.drawRoundRect(new android.graphics.RectF(pad, h * 0.36f, w * 0.62f, h * 0.36f + Ui.dp(SettingsActivity.this,5)),
                    Ui.dp(SettingsActivity.this,3), Ui.dp(SettingsActivity.this,3), paint);
            // Kartu besar pink + kartu netral.
            float cw = (w - pad * 2 - Ui.dp(SettingsActivity.this,8)) / 2f;
            paint.setColor(0xFFFA2D55);
            c.drawRoundRect(new android.graphics.RectF(pad, h * 0.46f, pad + cw, h * 0.68f),
                    Ui.dp(SettingsActivity.this,9), Ui.dp(SettingsActivity.this,9), paint);
            paint.setColor("dark".equals(mode) ? 0xFF2C2C30 : "system".equals(mode) ? 0xFF2C2C30 : 0xFFE5E7EB);
            c.drawRoundRect(new android.graphics.RectF(pad + cw + Ui.dp(SettingsActivity.this,8), h * 0.46f, w - pad, h * 0.68f),
                    Ui.dp(SettingsActivity.this,9), Ui.dp(SettingsActivity.this,9), paint);
            // Minibar + titik tab.
            paint.setColor("light".equals(mode) ? 0xFFFCE7F3 : 0xFF1F1F23);
            c.drawRoundRect(new android.graphics.RectF(pad, h * 0.74f, w - pad, h * 0.74f + Ui.dp(SettingsActivity.this,17)),
                    Ui.dp(SettingsActivity.this,9), Ui.dp(SettingsActivity.this,9), paint);
            paint.setColor(0xFFFA2D55);
            c.drawCircle(pad + Ui.dp(SettingsActivity.this,10), h * 0.74f + Ui.dp(SettingsActivity.this,8.5f),
                    Ui.dp(SettingsActivity.this,4), paint);
            paint.setColor("light".equals(mode) ? 0xFF111116 : 0xFFFFFFFF);
            android.graphics.Path play = new android.graphics.Path();
            float px = w - pad - Ui.dp(SettingsActivity.this,14), py = h * 0.74f + Ui.dp(SettingsActivity.this,4);
            play.moveTo(px, py); play.lineTo(px, py + Ui.dp(SettingsActivity.this,9));
            play.lineTo(px + Ui.dp(SettingsActivity.this,8), py + Ui.dp(SettingsActivity.this,4.5f));
            play.close(); c.drawPath(play, paint);
            for (int i = 0; i < 4; i++) {
                paint.setColor(i == 0 ? 0xFFFA2D55 : 0xFF9CA3AF);
                c.drawCircle(pad + Ui.dp(SettingsActivity.this,7) + i * ((w - pad * 2 - Ui.dp(SettingsActivity.this,14)) / 3f),
                        h * 0.92f, Ui.dp(SettingsActivity.this,3.5f), paint);
            }
            // Bingkai ponsel.
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1, Ui.dp(SettingsActivity.this,1)));
            paint.setColor(dark ? 0xFF3A3A3C : 0xFFD1D5DB);
            c.drawRoundRect(new android.graphics.RectF(1, 1, w - 1, h - 1), rad, rad, paint);
        }
    }

    private TextView heroPill(String text, int color) {
        TextView pill = Ui.text(this, text, 13.5f, true, 0xFFFFFFFF);
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setIncludeFontPadding(true);
        pill.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(Ui.dp(this, 999));
        pill.setBackground(bg);
        pill.setPadding(Ui.dp(this,14), Ui.dp(this,6), Ui.dp(this,14), Ui.dp(this,6));
        return pill;
    }

    private FrameLayout heroIconCircle(int iconType, int c1, int c2, int sizeDp) {
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        bg.setShape(GradientDrawable.OVAL);
        circle.setBackground(bg);
        circle.setElevation(Ui.dp(this, 3));
        Ui.IconView icon = new Ui.IconView(this, iconType);
        icon.setIconColor(0xFFFFFFFF); icon.setStrokeUnits(2.2f);
        int iconDp = Math.round(sizeDp * 0.5f);
        circle.addView(icon, Ui.centered(Ui.dp(this,iconDp), Ui.dp(this,iconDp)));
        circle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        return circle;
    }

    private View heroShell(int light1, int light2, int dark1, int dark2,
                           View center, int centerW, int centerH,
                           String big, String pillText, int pillColor) {
        FrameLayout hero = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                dark ? new int[]{dark1, dark2} : new int[]{light1, light2});
        bg.setCornerRadius(Ui.dp(this, 28));
        hero.setBackground(bg);
        hero.setClipToOutline(true);
        hero.addView(new HeroDecorView(), Ui.matchParent());
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(Ui.dp(this,22), Ui.dp(this,26), Ui.dp(this,22), Ui.dp(this,24));
        if (center != null) {
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    Ui.dp(this,centerW), Ui.dp(this,centerH));
            clp.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(center, clp);
        }
        if (big != null && !big.isEmpty()) {
            TextView b = Ui.text(this, titleCaseWords(big), 23, true, p.text);
            b.setGravity(Gravity.CENTER);
            b.setIncludeFontPadding(true);
            LinearLayout.LayoutParams blp = topLp(16);
            blp.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(b, blp);
        }
        if (pillText != null && !pillText.isEmpty()) {
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.gravity = Gravity.CENTER_HORIZONTAL;
            plp.topMargin = Ui.dp(this, 10);
            col.addView(heroPill(pillText, pillColor), plp);
        }
        hero.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return hero;
    }

    private View categoryHero() {
        switch (page) {
            case PAGE_BAHASA: {
                String greet = t("Halo, Sobat Musik!", "Hello, Music Friend!");
                return heroShell(0xFFE0F2FE, 0xFFFCE7F3, 0xFF172554, 0xFF3B1230,
                        heroIconCircle(Ui.IconView.GLOBE, 0xFF0EA5E9, 0xFF2563EB, 84), 84, 84,
                        greet,
                        t("Bahasa aplikasi", "App language") + " \u2022 "
                                + Lang.NAMES[Math.max(0, Lang.indexOf(langCode))],
                        0xFFFA2D55);
            }
            case PAGE_PEMUTARAN: {
                Ui.WaveBeatLogoView bars = new Ui.WaveBeatLogoView(this);
                bars.setBrandGradient(true);
                String q = qualityLabel();
                String note = t("Rendah","Low").equals(q) ? t("Hemat data","Data saver")
                        : t("Sedang","Medium").equals(q) ? t("Seimbang","Balanced")
                        : t("Jernih","Clear");
                return heroShell(0xFFE0F2FE, 0xFFFCE7F3, 0xFF172554, 0xFF3B1230,
                        bars, 168, 78,
                        t("Kualitas", "Quality") + " " + q, note, 0xFFFA2D55);
            }
            case PAGE_LIRIK: {
                LinearLayout lines = new LinearLayout(this);
                lines.setOrientation(LinearLayout.VERTICAL);
                lines.setGravity(Gravity.CENTER_HORIZONTAL);
                TextView l1 = Ui.text(this, t("Bernyanyi bersama","Singing together"), 24, true,
                        dark ? 0xFFFFFFFF : 0xFFFFFFFF);
                l1.setGravity(Gravity.CENTER); l1.setIncludeFontPadding(true);
                l1.setTypeface(lyricTypeface(lyricFont(), true));
                TextView l2 = Ui.text(this, t("di bawah bintang","under the stars"), 24, true, 0xFFFBCFE8);
                l2.setGravity(Gravity.CENTER); l2.setIncludeFontPadding(true);
                l2.setTypeface(lyricTypeface(lyricFont(), true));
                TextView l3 = Ui.text(this, t("bernyanyi bersama di bawah bintang",
                        "singing together under the stars"), 13.5f, false, 0xE6FFFFFF);
                l3.setGravity(Gravity.CENTER); l3.setIncludeFontPadding(true);
                lines.addView(l1); lines.addView(l2, topLp(2)); lines.addView(l3, topLp(10));
                // Hero lirik gelap ungu di kedua tema seperti mock.
                FrameLayout hero = new FrameLayout(this);
                GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{0xFF3B0764, 0xFF9D174D});
                bg.setCornerRadius(Ui.dp(this,28)); hero.setBackground(bg); hero.setClipToOutline(true);
                hero.addView(new HeroDecorView(), Ui.matchParent());
                LinearLayout col = new LinearLayout(this);
                col.setOrientation(LinearLayout.VERTICAL);
                col.setGravity(Gravity.CENTER_HORIZONTAL);
                col.setPadding(Ui.dp(this,22), Ui.dp(this,28), Ui.dp(this,22), Ui.dp(this,24));
                col.addView(lines);
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                plp.gravity = Gravity.CENTER_HORIZONTAL; plp.topMargin = Ui.dp(this,16);
                col.addView(heroPill(t("Pratinjau langsung","Live preview"), 0xFFFA2D55), plp);
                hero.addView(col, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return hero;
            }
            case PAGE_UNDUHAN: {
                long bytes = 0;
                try {
                    java.io.File[] fs = Downloads.dir(this).listFiles();
                    if (fs != null) for (java.io.File f : fs) bytes += f.length();
                } catch (Throwable ignored) {}
                bytes += dirSize(getCacheDir());
                int limitMb = AudioFx.cacheLimitMb(this);
                float frac = limitMb > 0
                        ? bytes / (float) (limitMb * 1048576L)
                        : bytes / (2f * 1073741824f);
                FrameLayout ringWrap = new FrameLayout(this);
                ringWrap.addView(new StorageRingView(frac), Ui.matchParent());
                LinearLayout ringMeta = new LinearLayout(this);
                ringMeta.setOrientation(LinearLayout.VERTICAL);
                ringMeta.setGravity(Gravity.CENTER);
                TextView used = Ui.text(this, Downloads.formatBytes(bytes), 25, true, p.text);
                used.setGravity(Gravity.CENTER); used.setIncludeFontPadding(true);
                TextView usedSub = Ui.text(this, t("terpakai","used"), 13.5f, false, p.muted);
                usedSub.setGravity(Gravity.CENTER);
                ringMeta.addView(used); ringMeta.addView(usedSub);
                ringWrap.addView(ringMeta, Ui.centered(Ui.dp(this,130), Ui.dp(this,80)));
                return heroShell(0xFFCCFBF1, 0xFFECFDF5, 0xFF042F2E, 0xFF052E22,
                        ringWrap, 150, 150, null,
                        t("Unduhan + cache","Downloads + cache"), 0xFFFA2D55);
            }
            case PAGE_AKUN: {
                JSONObject acc = account();
                boolean logged = Auth.isLoggedIn(this);
                String name = acc == null ? "" : acc.optString("name");
                String handle = acc == null ? "" : acc.optString("handle");
                String photo = acc == null ? "" : acc.optString("photo");
                FrameLayout avatarWrap = new FrameLayout(this);
                Ui.RoundImage avatar = new Ui.RoundImage(this, 999);
                GradientDrawable abg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                        new int[]{0xFFEC4899, 0xFF8B5CF6});
                abg.setShape(GradientDrawable.OVAL);
                avatar.setBackground(abg);
                boolean hasPhoto = logged && photo.startsWith("http");
                if (hasPhoto) Img.load(avatar, photo, 220);
                avatarWrap.addView(avatar, Ui.matchParent());
                if (!hasPhoto) {
                    Ui.WaveBeatLogoView logo = new Ui.WaveBeatLogoView(this);
                    avatarWrap.addView(logo, Ui.centered(Ui.dp(this,52), Ui.dp(this,34)));
                }
                String big = logged && !name.trim().isEmpty() ? name
                        : t("Belum masuk","Not signed in");
                String pill = logged
                        ? (Auth.hasBearer(this)
                                ? t("Sudah masuk \u2022 Putar full aktif","Signed in \u2022 Full playback on")
                                : t("Sudah masuk","Signed in"))
                        : t("Masuk supaya Beranda jadi personal","Sign in for a personal Home");
                View hero = heroShell(0xFFFCE7F3, 0xFFE0F2FE, 0xFF3B1230, 0xFF172554,
                        avatarWrap, 96, 96, big, pill, logged ? 0xFF16A34A : 0xFFFA2D55);
                if (logged && !handle.trim().isEmpty() && !looksEmail(handle)) {
                    // Sisipkan @handle di antara nama dan pill.
                    FrameLayout frame = (FrameLayout) hero;
                    LinearLayout col = (LinearLayout) frame.getChildAt(1);
                    TextView h = Ui.text(this, handle.startsWith("@") ? handle : "@" + handle,
                            14.5f, false, p.muted);
                    h.setGravity(Gravity.CENTER);
                    LinearLayout.LayoutParams hlp = topLp(3);
                    hlp.gravity = Gravity.CENTER_HORIZONTAL;
                    col.addView(h, col.getChildCount() - 1, hlp);
                }
                return hero;
            }
            case PAGE_DIAGNOSTIK:
                return heroShell(0xFFCCFBF1, 0xFFE0F2FE, 0xFF042F2E, 0xFF172554,
                        heroIconCircle(Ui.IconView.CHECK, 0xFF22C55E, 0xFF0D9488, 84), 84, 84,
                        t("Siap diperiksa","Ready to check"),
                        t("Tanpa token dan alamat pribadi","No tokens or private addresses"),
                        0xFF16A34A);
            default: return null;
        }
    }

    /** Judul Pengaturan: tiap kata diawali huruf besar
     *  (Denny), nama khas seperti YouTube/WaveBeat/8D utuh. */
    static String titleCaseWords(String title) {
        if (title == null || title.isEmpty()) return title;
        StringBuilder out = new StringBuilder(title.length());
        boolean wordStart = true;
        for (int i = 0; i < title.length(); i++) {
            char ch = title.charAt(i);
            if (Character.isLetter(ch)) {
                out.append(wordStart ? Character.toUpperCase(ch) : ch);
                wordStart = false;
            } else {
                out.append(ch);
                if (ch == ' ' || ch == '-' || ch == '/' || ch == '(') wordStart = true;
            }
        }
        return out.toString();
    }

    /** Kepala kartu section: judul + keterangan, sejajar isi. */
    private void cardHeader(LinearLayout card, String title, String sub) {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(Ui.dp(this,18), Ui.dp(this,17), Ui.dp(this,18), Ui.dp(this,4));
        TextView t = Ui.text(this, titleCaseWords(title), 19, true, p.text);
        t.setIncludeFontPadding(true);
        head.addView(t);
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub, 13.5f, false, p.muted);
            s.setIncludeFontPadding(true);
            head.addView(s, topLp(3));
        }
        card.addView(head);
    }

    private TextView cardSubLabel(String text) {
        TextView t = Ui.text(this, titleCaseWords(text), 16, true, p.text);
        t.setIncludeFontPadding(true);
        t.setPadding(Ui.dp(this,18), Ui.dp(this,16), Ui.dp(this,18), 0);
        return t;
    }

    /** Grid pilihan inline seperti mock: terpilih pink muda
     *  berbingkai aksen, tanpa centang. */
    private View choiceGrid(String[] labels, String[] subs, int selected,
                            int cols, java.util.function.IntConsumer onPick) {
        return choiceGrid(labels, subs, selected, cols, onPick, null);
    }

    private View choiceGrid(String[] labels, String[] subs, int selected,
                            int cols, java.util.function.IntConsumer onPick,
                            String[] typefaceNames) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(Ui.dp(this,18), Ui.dp(this,12), Ui.dp(this,18), Ui.dp(this,18));
        for (int start = 0; start < labels.length; start += cols) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < cols; c++) {
                int idx = start + c;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) lp.leftMargin = Ui.dp(this,10);
                if (idx >= labels.length) { row.addView(new View(this), lp); continue; }
                final int which = idx;
                boolean sel = idx == selected;
                FrameLayout cellWrap = new FrameLayout(this);
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);
                cell.setPadding(Ui.dp(this,6), Ui.dp(this,11), Ui.dp(this,6), Ui.dp(this,11));
                cell.setMinimumHeight(Ui.dp(this, subs != null && subs[idx] != null
                        && !subs[idx].isEmpty() ? 64 : 54));
                GradientDrawable bg = new GradientDrawable();
                bg.setCornerRadius(Ui.dp(this,16));
                bg.setColor(sel ? (dark ? 0x33FA2D55 : 0xFFFFF1F2)
                        : (dark ? p.surface2 : 0xFFF5F5F7));
                if (sel) bg.setStroke(Ui.dp(this,2), 0xFFFA2D55);
                cell.setBackground(bg);
                TextView label = Ui.text(this, titleCaseWords(labels[idx]), 14.5f, true, p.text);
                label.setGravity(Gravity.CENTER);
                label.setMaxLines(2);
                label.setEllipsize(null);
                label.setIncludeFontPadding(true);
                label.setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1,
                        android.util.TypedValue.COMPLEX_UNIT_SP);
                cell.addView(label, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView sub = null;
                if (subs != null && subs[idx] != null && !subs[idx].isEmpty()) {
                    sub = Ui.text(this, subs[idx], 12, false, p.muted);
                    sub.setGravity(Gravity.CENTER);
                    sub.setMaxLines(2);
                    sub.setIncludeFontPadding(true);
                    cell.addView(sub, topLp(2));
                }
                if (typefaceNames != null && typefaceNames[idx] != null) {
                    final TextView labelF = label;
                    final TextView subF = sub;
                    final String fontName = typefaceNames[idx];
                    Ui.io(() -> {
                        Typeface tf = lyricTypeface(fontName, true);
                        Typeface tf2 = lyricTypeface(fontName, false);
                        Ui.main(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            labelF.setTypeface(tf);
                            if (subF != null) subF.setTypeface(tf2);
                        });
                    });
                }
                cellWrap.addView(cell, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                cellWrap.setContentDescription(labels[idx]);
                cellWrap.setSelected(sel);
                cellWrap.setFocusable(true);
                if (Build.VERSION.SDK_INT >= 30) {
                    cellWrap.setStateDescription(sel
                            ? t("Terpilih","Selected") : t("Tidak terpilih","Not selected"));
                }
                Ui.ripple(cellWrap, 16, dark);
                cellWrap.setOnClickListener(v -> { if (which != selected) onPick.accept(which); });
                row.addView(cellWrap, lp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (start > 0) rlp.topMargin = Ui.dp(this,10);
            wrap.addView(row, rlp);
        }
        return wrap;
    }

    /** Slider inline (crossfade/ukuran lirik/batas cache):
     *  judul + nilai kanan, slider aksen, label ujung. */
    private View inlineSlider(String title, String value, float fraction,
                              String minLabel, String maxLabel,
                              java.util.function.Consumer<Float> onChange,
                              TextView[] valueOut) {
        return inlineSlider(title, value, fraction, minLabel, maxLabel,
                onChange, valueOut, null);
    }

    private View inlineSlider(String title, String value, float fraction,
                              String minLabel, String maxLabel,
                              java.util.function.Consumer<Float> onChange,
                              TextView[] valueOut,
                              java.util.function.Function<Float,Float> snapper) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(Ui.dp(this,18), Ui.dp(this,14), Ui.dp(this,18), Ui.dp(this,16));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = Ui.text(this, titleCaseWords(title), 16.5f, true, p.text);
        t.setIncludeFontPadding(true);
        head.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = Ui.text(this, value, 14.5f, true, 0xFFFA2D55);
        v.setGravity(Gravity.END);
        head.addView(v);
        if (valueOut != null) valueOut[0] = v;
        wrap.addView(head);
        final FxSliderView[] sliderRef = new FxSliderView[1];
        FxSliderView slider = new FxSliderView(fraction, f -> {
            float snapped = snapper == null ? f : snapper.apply(f);
            if (sliderRef[0] != null) sliderRef[0].setFraction(snapped);
            onChange.accept(snapped);
        });
        sliderRef[0] = slider;
        slider.setContentDescription(title);
        slider.setA11yRange(0, 100, Math.round(fraction * 100), pct -> pct + "%");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this,36));
        slp.topMargin = Ui.dp(this,4);
        wrap.addView(slider, slp);
        LinearLayout ends = new LinearLayout(this);
        ends.setOrientation(LinearLayout.HORIZONTAL);
        TextView mn = Ui.text(this, minLabel, 12.5f, false, p.muted);
        ends.addView(mn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView mx = Ui.text(this, maxLabel, 12.5f, false, p.muted);
        mx.setGravity(Gravity.END);
        ends.addView(mx);
        wrap.addView(ends);
        return wrap;
    }

    private View profileWithUpdateCard() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(cardBg());
        wrap.setClipToOutline(true);
        View prof = profileCard();
        prof.setBackground(null);
        wrap.addView(prof);
        // Garis di atas tombol dihilangkan (Denny
        // 2027-01-01); tombol otomatis naik.
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this,16),Ui.dp(this,4),Ui.dp(this,16),Ui.dp(this,16));
        // Perbarui hijau muda + What's new krem seperti mock:
        // dua tombol besar berdampingan, ikon di kiri tulisan.
        // Spinner titik hanya sesudah diklik, di samping
        // tulisan, tidak menimpanya; tanpa toast.
        LinearLayout upd = new LinearLayout(this);
        upd.setOrientation(LinearLayout.HORIZONTAL);
        upd.setGravity(Gravity.CENTER);
        upd.setPadding(Ui.dp(this,8),Ui.dp(this,15),Ui.dp(this,8),Ui.dp(this,15));
        GradientDrawable updBtnBg = new GradientDrawable();
        updBtnBg.setColor(dark ? 0xFF14532D : 0xFFDCFCE7);
        updBtnBg.setCornerRadius(Ui.dp(this,18));
        upd.setBackground(updBtnBg);
        upd.setElevation(0);
        // Ikon+tulisan satu grup wrap_content di tengah
        // tombol (Denny 2027-01-01); teks tidak lagi
        // weight=1 yang mendorong grup ke kiri. Lebar
        // maksimum teks dibatasi sisa tombol sesudah
        // layout supaya autosize bekerja dan "Sudah
        // terbaru" tidak kepotong.
        LinearLayout updInner = new LinearLayout(this);
        updInner.setOrientation(LinearLayout.HORIZONTAL);
        updInner.setGravity(Gravity.CENTER_VERTICAL);
        Ui.IconView updGlyph = new Ui.IconView(this, Ui.IconView.DOWNLOAD);
        updGlyph.setIconColor(dark ? 0xFF86EFAC : 0xFF16A34A);
        updGlyph.setStrokeUnits(2.4f);
        updInner.addView(updGlyph, new LinearLayout.LayoutParams(Ui.dp(this,23),Ui.dp(this,23)));
        final TextView updText = Ui.text(this, t("Perbarui","Update"), 14.5f, true, dark ? 0xFFBBF7D0 : 0xFF15803D);
        updText.setSingleLine(true);
        updText.setEllipsize(null);
        updText.setAutoSizeTextTypeUniformWithConfiguration(9,15,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        LinearLayout.LayoutParams utlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        utlp.leftMargin = Ui.dp(this,6);
        updInner.addView(updText, utlp);
        upd.addView(updInner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        upd.addOnLayoutChangeListener((v,l,t2,r,b,ol,ot,orr,ob) -> {
            int max = (r-l) - Ui.dp(this,16) - Ui.dp(this,23) - Ui.dp(this,6);
            if (max > 0 && updText.getMaxWidth() != max) updText.setMaxWidth(max);
        });
        upd.setContentDescription(t("Perbarui","Update"));
        upd.setFocusable(true);
        Ui.ripple(upd, 18, dark);
        final boolean[] checking = {false};
        upd.setOnClickListener(v -> {
            if (checking[0]) return;
            checking[0] = true;
            Updater.checkManual(this, new Updater.ManualCallback() {
                public void onUpToDate() {
                    checking[0]=false;
                    updText.setText(t("Sudah terbaru","Up to date"));
                }
                public void onFinished() {
                    checking[0]=false;
                    updText.setText(t("Perbarui","Update"));
                }
            });
        });
        row.addView(upd, new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f));
        LinearLayout whats = new LinearLayout(this);
        whats.setOrientation(LinearLayout.HORIZONTAL);
        whats.setGravity(Gravity.CENTER);
        whats.setPadding(Ui.dp(this,8),Ui.dp(this,15),Ui.dp(this,8),Ui.dp(this,15));
        GradientDrawable whatsBtnBg = new GradientDrawable();
        whatsBtnBg.setColor(dark ? 0xFF451A03 : 0xFFFEF3C7);
        whatsBtnBg.setCornerRadius(Ui.dp(this,18));
        whats.setBackground(whatsBtnBg);
        whats.setElevation(0);
        LinearLayout whatsInner = new LinearLayout(this);
        whatsInner.setOrientation(LinearLayout.HORIZONTAL);
        whatsInner.setGravity(Gravity.CENTER_VERTICAL);
        Ui.IconView whatsGlyph = new Ui.IconView(this, Ui.IconView.SPARKLE);
        whatsGlyph.setIconColor(dark ? 0xFFFCD34D : 0xFFB45309);
        whatsGlyph.setStrokeUnits(2.4f);
        whatsInner.addView(whatsGlyph, new LinearLayout.LayoutParams(Ui.dp(this,23),Ui.dp(this,23)));
        TextView whatsText = Ui.text(this, "What's new", 16, true, dark ? 0xFFFDE68A : 0xFFB45309);
        whatsText.setSingleLine(true);
        whatsText.setAutoSizeTextTypeUniformWithConfiguration(9,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        LinearLayout.LayoutParams wtlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT);
        wtlp.leftMargin = Ui.dp(this,8);
        whatsInner.addView(whatsText, wtlp);
        whats.addView(whatsInner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,ViewGroup.LayoutParams.WRAP_CONTENT));
        whats.addOnLayoutChangeListener((v,l,t2,r,b,ol,ot,orr,ob) -> {
            int max = (r-l) - Ui.dp(this,16) - Ui.dp(this,23) - Ui.dp(this,8);
            if (max > 0 && whatsText.getMaxWidth() != max) whatsText.setMaxWidth(max);
        });
        whats.setFocusable(true);
        whats.setContentDescription("What's new");
        Ui.ripple(whats, 18, dark);
        whats.setOnClickListener(v -> showWhatsNew());
        LinearLayout.LayoutParams whatsLp = new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f);
        whatsLp.leftMargin = Ui.dp(this,12);
        row.addView(whats, whatsLp);
        wrap.addView(row);
        return wrap;
    }
    private void showWhatsNew() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this,22),Ui.dp(this,20),Ui.dp(this,22),Ui.dp(this,20));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            new int[]{dark?0xFF1F2937:0xFFFFF1F2, dark?0xFF111827:0xFFEFF6FF});
        bg.setCornerRadius(Ui.dp(this,28));
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(bg);
        scroll.setClipToOutline(true);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(col, new ScrollView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Ui.WaveBeatLogoView logo = new Ui.WaveBeatLogoView(this);
        logo.setBrandGradient(true);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(Ui.dp(this,132),Ui.dp(this,84));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(logo, llp);
        TextView title = Ui.text(this,"What's new",26,true,p.text);
        title.setGravity(Gravity.CENTER);
        col.addView(title, topLp(10));
        TextView pill = Ui.text(this,"v"+versionName()+" "+versionChannelPill(),13,true,0xFFFFFFFF);
        pill.setSingleLine(true); pill.setIncludeFontPadding(false); pill.setGravity(Gravity.CENTER);
        GradientDrawable pb = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xFF8B5CF6,0xFFEC4899});
        pb.setCornerRadius(Ui.dp(this,999)); pill.setBackground(pb);
        pill.setPadding(Ui.dp(this,10),Ui.dp(this,4),Ui.dp(this,10),Ui.dp(this,4));
        LinearLayout pillRow = new LinearLayout(this); pillRow.setGravity(Gravity.CENTER); pillRow.addView(pill);
        col.addView(pillRow, topLp(10));
        String[][] points = {
            {"\uD83C\uDFAC", t("Bottom dan Minibar Tetap yang Sama","Bottom Bar and Minibar Stay the Same"), t("Masuk halaman album, artis, playlist, dan podcast sekarang bottom bar dan minibar-nya tetap yang sama dan diam di tempatnya, bukan bottom bar dan minibar baru yang ikut meluncur dan bertumpuk. Area bottom/minibar dikeluarkan dari luncuran halaman: gambar halaman lama dipotong di atasnya dan bottom halaman baru baru tampil sesudah halaman mendarat di posisi yang persis sama. Animasi halamannya sendiri tetap sama banget seperti mock Pengaturan, Kurangi animasi tetap tanpa animasi.", "Opening an album, artist, playlist, or podcast page now keeps the same bottom bar and minibar still in place, instead of a new bottom bar and minibar sliding in and overlapping. The bottom/minibar area is excluded from the page slide: the old page picture is cropped above it and the new page bottom only appears after the page lands in exactly the same position. The page animation itself stays exactly like the Settings mock, and reduce animation still means no animation.")},
            {"\uD83C\uDFAC", t("Jahitan Animasi Album Dibenerin","Album Animation Seam Fixed"), t("Buka album sekarang meluncur dari frame pertama seperti mock, halaman lama langsung ikut bergeser dan meredup tanpa diam terang dulu, dan pas kembali bidang berwarna tidak muncul lagi sesudah Perpustakaan tampil penuh. Berlaku semua halaman antar-activity: album, artis, playlist, podcast, Pengaturan, dan login; dock dan minibar tetap diam, Kurangi animasi tetap tanpa animasi.", "Opening an album now slides from the first frame like the mock, the old page shifts and dims right away instead of staying bright first, and on return the coloured field no longer reappears after the Library is fully shown. This applies to every cross-activity page: albums, artists, playlists, podcasts, Settings, and login; the dock and minibar stay still, and reduce animation still means no animation.")},
            {"\u2B05\uFE0F", t("Tombol Kembali Pengaturan Dihilangkan","Settings Back Button Removed"), t("Semua halaman Pengaturan tidak lagi punya tombol kembali di atas, karena kembali sudah bisa pakai sistem. Judul halaman langsung di atas tanpa jarak kosong bekas tombol.", "Every Settings page no longer has a back button at the top, because going back already works with the system. Page titles sit right at the top with no empty gap left by the button.")},
            {"\uD83C\uDFAC", t("Animasi Halaman Sama Banget Seperti Pengaturan","Page Animation Exactly Like Settings"), t("Masuk halaman baru meluncur dari kanan, halaman lama ikut bergeser ke kiri dan meredup, kembali terbalik persis, sama banget seperti mock Pengaturan untuk semua halaman: album, artis, playlist, podcast, Lihat semua, Pengaturan, dan login. Latar dan isi tidak lagi berpisah jadi bidang berwarna kosong, dock dan minibar tetap diam, Kurangi animasi tetap tanpa animasi.","A new page slides in from the right, the old page shifts left and dims, and going back reverses it exactly, just like the Settings mock on every page: albums, artists, playlists, podcasts, see-all pages, Settings, and login. Background and content no longer separate into an empty coloured field, the dock and minibar stay still, and reduce animation still means no animation.")},
            {"\uD83C\uDFAC", t("Animasi Halaman Benar-Benar Bersih","Page Animation Truly Clean"), t("Masuk dan kembali semua halaman kini meluncur sebagai satu gambar utuh seperti Pengaturan, tanpa bidang berwarna kosong tertinggal, isi hilang duluan, atau halaman bertumpuk. Berlaku album, artis, playlist, podcast, Lihat semua, Pengaturan, dan login; dock dan minibar tetap diam.","Entering and leaving every page now slides as one whole picture like Settings, with no empty coloured field left behind, content vanishing first, or overlapping pages. This applies to albums, artists, playlists, podcasts, see-all pages, Settings, and login; the dock and minibar stay still.")},
            {"\uD83E\uDD91", t("Squid Game 1-3 Dikenali","Squid Game 1-3 Recognised"), t("Cover bergerak dan barcode Squid Game 1, 2, dan 3 kini dikenali walau nama artisnya beda spasi dan label tipenya tertulis Single untuk album 20 lagu. Musim, tahun, jumlah lagu, dan lagunya tetap dibedakan, jadi tidak tertukar ke musim sebelah atau Single aslinya.","Animated cover and barcode for Squid Game 1, 2, and 3 are now recognised even though the artist name spacing differs and the type label says Single for a 20-track album. Season, year, track count, and songs still distinguish them, so they never swap to a neighbouring season or the real single.")},
            {"\uD83D\uDEE1\uFE0F", t("Cover dan Barcode Tidak Salah Ambil","Cover and Barcode Never Take the Wrong Release"), t("Hasil yang identitasnya belum lengkap tidak lagi menjadi bukti permanen, registry dan file terbukti divalidasi ulang terhadap rilisan yang dibuka, dan edisi atau bahasa di ekor judul menjadi pembeda. Yang sudah benar tidak berubah.","Results with incomplete identity no longer become permanent proof, the registry and proven files are revalidated against the opened release, and editions or languages at the end of a title now distinguish releases. What was already correct does not change.")},
            {"\uD83C\uDFAC", t("Animasi Kembali Bersih Seperti Pengaturan","Back Animation Clean Like Settings"), t("Latar merah atau berwarna album tidak lagi tertinggal sebagai bidang kosong di atas grid selagi isi halaman sudah pergi. Halaman yang meluncur masuk dan kembali kini digambar sebagai satu gambar utuh, latar blur, gradasi, cover, judul, daftar lagu, dan tombol bersama, dipotong persis di tepi halaman. Berlaku untuk album, artis, playlist, podcast, Lihat semua, Pengaturan, dan login; Kurangi animasi tetap tanpa animasi, dock dan minibar tetap diam, dan urutan hero artis serta animasi pemutar tidak diubah.","An album's red or coloured background no longer stays behind as an empty field over the grid while the page content is already gone. Pages sliding in and back are now drawn as one whole picture, blur background, gradient, cover, title, tracklist, and buttons together, clipped exactly at the page edge. This applies to albums, artists, playlists, podcasts, see-all pages, Settings, and login; reduce animation still means no animation, the dock and minibar stay still, and the artist hero order and player animation are unchanged.")},
            {"\uD83C\uDFAC", t("Cover dan Barcode Semua Pola Dikenali","Cover and Barcode Recognise Every Pattern"), t("Deskriptor platform seperti Apple TV+, Netflix, Disney+, Amazon/Prime Video, Hulu, HBO/Max, Peacock, dan Paramount+ Original Soundtrack, juga OST, Film Score, Soundtrack Album, Video Game/Anime Soundtrack, dan Music Inspired by Film/Series kini dikenali umum; platform yang berlawanan tetap dibedakan, dan bahasa, Deluxe, Live, Remix, serta nama versi tetap penanda edisi.","Platform descriptors such as Apple TV+, Netflix, Disney+, Amazon/Prime Video, Hulu, HBO/Max, Peacock, and Paramount+ Original Soundtrack, plus OST, Film Score, Soundtrack Album, Video Game/Anime Soundtrack, and Music Inspired by Film/Series are now recognised generally; opposing platforms stay distinct, and language, Deluxe, Live, Remix, and named versions remain edition markers.")},
            {"\uD83D\uDCBF", t("Edisi Tertulis Beda Dikenali","Differently Written Editions Recognised"), t("Album Deluxe Edition tanpa kurung sama dengan bentuk kurungnya, Extended dan Expanded serta Standard/Original Edition hanya diterima dengan tipe, tahun, jumlah lagu, rating, dan lagu katalog persis, Super Deluxe dan Limited/Collector/Ultimate/Definitive/Legacy tetap edisi sendiri, Anniversary bernomor dan Remaster ber-tahun dibedakan, dan Explicit/Clean Version dibaca sebagai rating kembaran.","Unbracketed Album Deluxe Edition matches its bracketed form, Extended versus Expanded and Standard/Original Edition are accepted only with exact type, year, track count, rating, and catalogue song, Super Deluxe and Limited/Collector/Ultimate/Definitive/Legacy stay their own editions, numbered Anniversary and dated Remaster are distinguished, and Explicit/Clean Version is read as the twin rating.")},
            {"\uD83C\uDFAD", t("Kredit Artis Semua Bentuk","Artist Credits in Every Form"), t("Various Performers, V.A., dan Soundtrack Artists sama dengan Various Artists; Cast Members of, Ensemble, dan Broadway/West End/Studio/Film Cast dikenali dengan kualifikasinya tetap membedakan; The Beatles sama dengan Beatles, inisial komposer hanya provisional dengan bukti lagu, Frozen II sama dengan Frozen 2 dan Part II sama dengan Part 2 sedangkan angka berbeda ditolak, dan bahasa bertambah termasuk Brazilian versus European Portuguese serta Mandarin versus Cantonese tetap beda.","Various Performers, V.A., and Soundtrack Artists match Various Artists; Cast Members of, Ensemble, and Broadway/West End/Studio/Film Cast are recognised with qualifiers still distinguishing them; The Beatles matches Beatles, composer initials are only provisional with song proof, Frozen II matches Frozen 2 and Part II matches Part 2 while different numbers are rejected, and more languages are recognised including Brazilian versus European Portuguese with Mandarin versus Cantonese staying distinct.")},
            {"\u26A1", t("Cover dan Barcode Mulai Saat Diketuk","Cover and Barcode Start on Tap"), t("Lookup cover bergerak dan barcode mulai bersamaan halaman album dimuat sejak kartu diketuk, barcode diminta bersama cover bukan sesudah daftar lagu, identitas Apple terverifikasi disimpan per album supaya dibuka lagi atau aplikasi restart langsung ketemu, file cover terbukti disimpan lebih lama dan aliasnya tidak menyalin file utuh, verifikasi cover dan barcode saling mengisi, fallback album yang ditutup berhenti dan cooldown 429 menjaga album berikutnya, token katalog bertahan restart, query cepat di-hedge, dan storefront yang berhasil diingat.","Animated-cover and barcode lookup starts while the album page loads from the card tap, the barcode is requested with the cover instead of after the tracklist, verified Apple identity is kept per album so reopening or restarting finds it right away, proven cover files are kept longer and aliases do not copy the whole file, cover and barcode verification fill each other, a closed album's fallback stops and a 429 cooldown protects the next album, the catalogue token survives restart, fast queries are hedged, and the successful storefront is remembered.")},
            {"\uD83E\uDDF9", t("Cache dan Diagnostik Terikat Benar","Cache and Diagnostics Bound Correctly"), t("Hapus cache tidak bisa dihidupkan lagi lookup lama, indeks file terbukti tidak memilih kembaran explicit/clean atau jumlah lagu beda yang pertama, UPC terbukti terindeks per album, kandidat persisten diperingkat field persisnya, dan diagnostik cover pemutar terikat lagu yang sedang diputar tidak tertimpa lookup lama.","Clearing cache cannot be resurrected by old lookups, the proven-file index never picks the first explicit/clean or different-track-count twin, proven UPCs are indexed per album, persistent candidates are ranked by exact fields, and player cover diagnostics stay bound to the currently playing song instead of being overwritten by an old lookup.")},
            {"\uD83C\uDFAC", t("Animasi Halaman Bersih Seperti Pengaturan","Page Animation Clean Like Settings"), t("Animasi masuk dan kembali semua halaman dibenerin: latar dan isi halaman kini meluncur sebagai satu kesatuan bersih seperti di Pengaturan, tidak ada lagi bidang kosong berwarna tertinggal di sisi kiri dan halaman di bawahnya tidak bertumpuk. Berlaku untuk album, artis, playlist, podcast, Lihat semua, Pengaturan, dan login; Kurangi animasi tetap dihormati dan animasi pemutar tidak diganti.","Enter and back animation on every page is fixed: the page background and content now slide as one clean unit like in Settings, with no empty coloured field left behind on the left and no overlap with the page underneath. This applies to albums, artists, playlists, podcasts, see-all pages, Settings, and login; reduce animation is still respected and the player animation is unchanged.")},
            {"\uD83C\uDFAC", t("Animasi Masuk dan Kembali Semua Halaman","Enter and Back Animation on Every Page"), t("Membuka halaman dan kembali kini meluncur halus seperti di Pengaturan, untuk semua halaman. Kurangi animasi tetap dihormati.","Opening a page and going back now slide smoothly like in Settings, on every page. Reduce animation is still respected.")},
            {"\uD83C\uDF4B", t("Soundtrack TV dan Franchise Dikenali","TV Soundtracks and Franchises Recognised"), t("Album seperti Lemonade Mouth kini dikenali walau judulnya memakai Original TV Movie Soundtrack dan artisnya nama filmnya sedangkan Apple mengkredit pemerannya. Judul, tahun, jumlah lagu, edisi, dan lagu di katalog tetap harus persis, jadi kembaran lain tetap ditolak dan cover serta barcode keluar cepat.","Albums like Lemonade Mouth are now recognised even when the title says Original TV Movie Soundtrack and the artist is the film name while Apple credits the cast. Title, year, track count, edition, and the catalogue song must still match exactly, so other twins stay rejected and cover and barcode appear quickly.")},
            {"\uD83C\uDFAD", t("Kredit Cast Dikenali Semua Pola","Cast Credits Recognised in Every Pattern"), t("Album cast seperti High School Musical 1, 2, dan 3 kini dikenali walau urutan kreditnya beda, misalnya High School Musical Cast dan The Cast of High School Musical. Musim, tahun, jumlah lagu, dan lagunya tetap dibedakan, jadi cover dan barcode tidak tertukar ke musim sebelah.","Cast albums like High School Musical 1, 2, and 3 are now recognised even when the credit order differs, such as High School Musical Cast and The Cast of High School Musical. Season, year, track count, and songs still distinguish them, so cover and barcode never swap to a neighbouring season.")},
            {"\u26A1", t("Barcode Langsung Keluar","Barcode Appears Right Away"), t("Barcode semua album dibuat seperti membuka di Apple Music: hasil verifikasi yang sudah terbukti disimpan dan dipakai lagi, kandidat yang sama tidak dicek berulang ke banyak storefront, dan album yang dibuka didahulukan. Identitas rilisan persis tidak dilonggarkan.","Every album barcode is made to feel like opening in Apple Music: proven verification results are kept and reused, the same candidate is not rechecked across many storefronts, and the opened album goes first. Exact-release identity is not loosened.")},
            {"\uD83D\uDCF8", t("Hapus Cache Artis Memuat Lagi","Artist Cache Clear Loads Again"), t("Sesudah cache dihapus, halaman artis memuat lagi foto terbaru dan video cover-nya. Urutannya tetap sama: foto lama HD dulu dengan latar seperti biasa, lalu foto terbaru, lalu video, tanpa latar putih.","After clearing cache, artist pages load the latest photo and video cover again. The order stays the same: old HD photo first with the usual background, then the latest photo, then video, with no white background.")},
            {"\ud83c\udff7\ufe0f", t("Barcode Keluar Lebih Cepat","Barcode Appears Faster"), t("Barcode tidak lagi menunggu jalur jaringan penuh: UPC dari verifikasi katalog cover bergerak langsung dibagi ke barcode, kandidat lengkap tahun persis langsung diverifikasi, storefront katalog US dan ID dicek bersamaan, album yang dibuka didahulukan dari fallback album lama, dan token katalog dipanaskan sejak aplikasi dibuka atau album diketuk walau cover bergerak mati. Identitas rilisan persis tidak dilonggarkan.","The barcode no longer waits for a full network path: the UPC from the moving-cover catalog verification is shared straight to the barcode, a complete exact-year candidate is verified immediately, the US and ID catalog storefronts are checked together, the opened album goes ahead of old-album fallback, and the catalog token is warmed from app open or album tap even when moving cover is off. Exact-release identity is not loosened.")},
            {"\u23ED\uFE0F", t("Lagu Selanjutnya Dimuat di Latar","Next Song Loads in the Background"), t("Selagi lagu sekarang bunyi, lagu selanjutnya dimuat duluan di latar belakang: cover-nya disiapkan, stream-nya di-resolve, dan file audionya diunduh ke cache, termasuk lagu yang masih harus ditukar ke versi audio. Jadi pas pindah lagu selanjutnya tidak lama memuat. Hemat data di seluler dan mode offline tetap tidak memakai jaringan untuk ini.","While the current song plays, the next song loads ahead in the background: its cover is prepared, its stream is resolved, and its audio file is downloaded to cache, including songs that still need swapping to the audio version. So switching to the next song no longer takes long to load. Data saver on mobile and offline mode still use no network for this.")},
            {"\uD83E\uDE7A", t("Diagnostik Cover Pemutar di Pemutaran","Player Cover Diagnostics in Playback"), t("Diagnostik cover bergerak pemutar kini digabung ke Diagnostik pemutaran dan terikat lagu yang diputar; diagnostik cover dan barcode tetap milik halaman album. Video cover pemutar juga ikut file terbukti album yang sama walau artis lagunya beda dari artis album, dan langsung ikut bila album membuktikannya selagi pemutar terbuka.","Player animated-cover diagnostics are now merged into Playback diagnostics and bound to the playing song; cover and barcode diagnostics remain the album page's. The player video cover also follows the same album's proven file even when the song artist differs from the album artist, and joins right away if the album proves it while the player is open.")},
            {"\uD83C\uDFA1", t("Frozen 2 Deluxe Dikenali","Frozen 2 Deluxe Recognised"), t("Soundtrack kredit ramai yang berbagi anggota persis, seperti Christophe Beck di Frozen 2, diterima untuk cover bergerak dan barcode bila judul, edisi, tahun, jumlah lagu, dan lagunya terbukti sama.","Crowded-credit soundtracks sharing an exact member, like Christophe Beck on Frozen 2, are accepted for animated cover and barcode when title, edition, year, track count, and song are proven identical.")},
            {"\uD83E\uDDF9", t("Hapus Cache Mencari Ulang","Clearing Cache Searches Again"), t("Sesudah cache dihapus, video cover, barcode, logo, dan foto artis mencari ulang dari nol; lookup lama yang belum selesai tidak menulis ulang cache yang baru dihapus.","After clearing cache, animated covers, barcodes, logos, and artist photos search again from scratch; unfinished old lookups cannot rewrite the just-cleared cache.")},
            {"\uD83C\uDFAC", t("Video Cover Pemutar Ikut Album","Player Video Cover Follows the Album"), t("Kembali ke pemutar tanpa video cover kini mencoba lagi, memakai file yang sudah terbukti di halaman album bila ada.","Returning to the player without a video cover now retries, using the file already proven on the album page when there is one.")},
            {"\u26A1", t("Cover dan Barcode Lebih Cepat","Faster Cover and Barcode"), t("Semua album kini jalur cepat dulu: judul persis dicari bersamaan di beberapa storefront, kandidat kuat langsung diverifikasi tanpa menunggu pencarian semua storefront, pencarian lengkap lanjut di latar dan cover/barcode muncul sendiri bila ketemu, album yang dibuka didahulukan, dan kandidat yang sudah terbukti disimpan supaya dibuka lagi langsung ketemu. Diagnostik kini menyebut tahap dan waktu berjalannya.","Every album now takes a fast path first: the exact title is searched across storefronts at once, a strong candidate is verified without waiting for the all-storefront search, the full search continues in the background and the cover/barcode appears on its own when found, the open album goes first, and proven candidates are kept so reopening finds them right away. Diagnostics now name the current stage and elapsed time.")},
            {"\uD83C\uDFA4", t("Lirik Soundtrack Ketemu di Semua Sumber","Soundtrack Lyrics Found Across Sources"), t("Lagu soundtrack dengan kredit inisial dan album metadata salah kini ketemu di lrc.red, Better Lyrics, LyricsPlus, Musixmatch, dan Genius; semua delapan sumber tetap ditanya.","Soundtrack songs with initial credits and wrong album metadata are now found on lrc.red, Better Lyrics, LyricsPlus, Musixmatch, and Genius; all eight sources are still asked.")},
            {"\uD83E\uDE7A", t("Diagnostik Lagu yang Gagal Diputar","Failed Song Diagnostics Kept"), t("Lagu yang gagal diputar lalu otomatis berganti kini diagnostiknya tersimpan dan tidak tertimpa lagu berikutnya, supaya sebabnya bisa dicek.","A song that fails to play and auto-advances now keeps its diagnostic, not overwritten by the next song, so the cause can be checked.")},
            {"\uD83C\uDFA4", t("Semua Sumber Lirik Ditanya","All Lyrics Sources Asked"), t("Delapan sumber lirik kini ditanya semua untuk tiap lagu, termasuk Musixmatch, Genius, dan YouTube Music, walau sumber atas atau cache sudah menang; diagnostik menunggu semua selesai.","All eight lyrics sources are now asked for every song, including Musixmatch, Genius, and YouTube Music, even when a higher source or the cache already won; diagnostics wait for all of them.")},
            {"\uD83C\uDFB5", t("Musixmatch dan Genius Berhasil","Musixmatch and Genius Work"), t("Musixmatch pindah ke jalur appmobile yang memberi token asli, dan Genius tidak lagi gagal 403: pencarian lagu dan embed liriknya dipakai, dengan jalur cadangan bila Genius menolak request langsung.","Musixmatch moved to the appmobile route that gives a real token, and Genius no longer fails with 403: its song search and lyrics embed are used, with a fallback route when Genius refuses direct requests.")},
            {"\uD83D\uDCF8", t("Urutan Foto Halaman Artis","Artist Page Photo Order"), t("Halaman artis dibuka dengan foto lama versi HD dan latar seperti biasa, lalu berganti foto terbaru, lalu langsung video cover bila ada dan latar mengikuti video.","Artist pages open with the old photo in HD and the usual background, then switch to the latest photo, then straight to the video cover when there is one, with the background following the video.")},
            {"\uD83D\uDCF8", t("Halaman Artis Langsung Terbaru","Artist Page Opens With the Latest"), t("Foto, signature, dan latar artis terbaru langsung tampil sejak halaman dibuka, tidak putih dan tidak memakai thumbnail lama yang buram dulu.","The latest artist photo, signature, and background appear as soon as the page opens, with no white background or old blurry thumbnail first.")},
            {"\uD83C\uDFAC", t("Kembaran Deluxe dan Bahasa Dikenali","Deluxe and Language Twins Recognised"), t("Coco Deluxe tahun persis dan Snow White Mandarin kini ketemu di katalog Apple; cover dan barcode dari rilisan yang benar, bukan kembarannya.","The exact-year Coco Deluxe and Mandarin Snow White are now found in the Apple catalogue; cover and barcode come from the right release, not its twin.")},
            {"\uD83D\uDD0D", t("Diagnostik Sesuai Album yang Dibuka","Diagnostics Match the Open Album"), t("Diagnostik cover dan barcode terikat album yang dibuka, tidak tertimpa lookup album lain.","Cover and barcode diagnostics are bound to the open album and are not overwritten by another album's lookup.")},
            {"\uD83D\uDCBF", t("Album Diperluas Dikenali","Expanded Albums Recognised"), t("Album yang isinya bertambah di tempat yang sama diterima bila judul, artis, tahun, dan lagunya terbukti sama.","An album expanded in place is accepted when title, artist, year, and song are proven identical.")},
            {"\uD83D\uDD13", t("Kunci Sementara Dibersihkan","Temporary Locks Cleared"), t("Cover dan barcode yang gagal sementara karena jaringan tidak lagi dikunci; dibuka lagi langsung dicari ulang.","Covers and barcodes that failed temporarily due to the network are no longer locked; reopening searches again right away.")},
            {"\uD83C\uDF0D", t("Edisi International dan Tahun Beda Dikenali","International Editions and Year Differences Recognised"), t("Soundtrack International dan rilisan yang tahunnya beda catat diterima bila judul, jumlah lagu, dan lagunya terbukti sama persis.","International soundtracks and releases with a differently recorded year are accepted when title, track count, and song are proven identical.")},
            {"\uD83D\uDCBF", t("Edisi Deluxe Dikenali","Deluxe Editions Recognised"), t("Album Deluxe yang judulnya polos diterima bila jumlah lagu sama persis dan lagunya terbukti ada di rilisan itu.","A Deluxe album under a plain title is accepted when the track count matches exactly and the song is proven on that release.")},
            {"\uD83D\uDD0D", t("Cover dan Barcode Dicari Lagi","Cover and Barcode Searched Again"), t("Album yang kandidatnya kosong tidak lagi dikunci; dicari lagi di semua storefront dan barcode dimuat lebih cepat.","Albums with no candidate are no longer locked; they are searched again across all storefronts and barcodes load faster.")},
            {"\uD83C\uDF10", t("Judul Bahasa lengkap","Full Language titles"), t("Bahasa Aplikasi, Bahasa Konten, Wilayah Konten, dan Romanisasi Lirik; semua judul Pengaturan tiap kata huruf besar.","App Language, Content Language, Content Region, and Lyrics Romanisation; every Settings title capitalises each word.")},
            {"\uD83C\uDFA7", t("Jalur Drift Audio 8D baru","New 8D audio Drift path"), t("Jalur Drift terbuka melengkung mengelilingi kepala, di diagram besar dan mini.","The Drift path is an open curve around the head, in the big and mini diagrams.")},
            {"\uD83C\uDF08", t("Logo dan kartu Tentang baru","New logo and About card"), t("Logo gelombang oranye-ungu di Tentang dan What's new, kartu Tentang kini putih.","Orange-purple wave logo in About and What's new; the About card is now white.")},
            {"\uD83C\uDF10", t("Bahasa dan Wilayah terpisah","Language and Region split"), t("Kartu Bahasa dan Wilayah kini sendiri-sendiri di halaman Bahasa.","Language and Region now have their own cards on the Language page.")},
            {"\uD83C\uDFA4", t("Sumber lirik bertambah","More lyrics sources"), t("Musixmatch dan Genius ditambahkan di belakang sumber yang sudah ada.","Musixmatch and Genius added behind the existing sources.")},
            {"\uD83C\uDF9B\uFE0F", t("Pengaturan baru","New Settings"), t("Kategori rapi dengan halaman visual, Equalizer punya halaman sendiri.","Tidy categories with visual pages; Equalizer has its own page.")},
            {"\uD83C\uDF10", t("Tema dan aksen langsung","Theme and accent inline"), t("Sistem, Terang, Gelap dan warna aksen tanpa popup.","System, Light, Dark and accent colours without popups.")},
            {"\u2728", t("Perbarui dan What's new","Update and What's new"), t("Tombol besar di kartu profil, tanpa bayangan dan tanpa garis.","Big buttons on the profile card, no shadow, no divider.")},
            {"\uD83C\uDF9A\uFE0F", t("Equalizer lebih pas","Better Equalizer"), t("Pill jadi tombol aktif, tombol kecil lebih pas, slider tidak kepotong.","The pill is the power button; smaller buttons; sliders unclipped.")},
            {"\uD83D\uDC99", t("Ikuti Kami bertambah","More ways to follow"), t("Facebook, X, dan Telegram ditambahkan, kini kartu sendiri.","Facebook, X, and Telegram added, now its own card.")},
            {"\uD83C\uDFAC", t("Animasi halaman","Page animation"), t("Membuka halaman Pengaturan meluncur halus.","Opening Settings pages slides smoothly.")},
            {"\uD83D\uDCF8", t("Foto artis terbaru","Latest artist photo"), t("Foto terbaru tetap tampil dan halaman artis tidak berkedip putih.","The latest photo stays and artist pages no longer flicker white.")},
        };
        for (String[] pt : points) {
            TextView h = Ui.text(this,pt[0]+"  "+titleCaseWords(pt[1]),16,true,p.text);
            col.addView(h, topLp(16));
            col.addView(Ui.text(this,pt[2],14,false,p.muted), topLp(4));
        }
        AlertDialog dlg = new AlertDialog.Builder(this).setView(scroll).create();
        dlg.setCanceledOnTouchOutside(true);
        dlg.setCancelable(true);
        activeDialog = dlg;
        if (dlg.getWindow()!=null) {
            dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT));
            dlg.getWindow().setDimAmount(0.34f);
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dlg.show();
        if (dlg.getWindow()!=null) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            // Pas di tengah dengan margin kiri-kanan seperti popup
            // sebelumnya, bukan melebar penuh ke tepi layar.
            int width = Math.min(dm.widthPixels - Ui.dp(this,48), Ui.dp(this,420));
            int maxH = (int)(dm.heightPixels * 0.82f);
            scroll.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int height = Math.min(scroll.getMeasuredHeight(), maxH);
            dlg.getWindow().setGravity(Gravity.CENTER);
            dlg.getWindow().setLayout(width, height);
        }
    }
    private View themeCard() {
        LinearLayout card = group();
        cardHeader(card, t("Tema","Theme"),
                t("Terang, gelap, atau ikuti HP","Light, dark, or follow your phone"));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this,18), Ui.dp(this,10), Ui.dp(this,18), Ui.dp(this,18));
        String[][] modes = {{"system",t("Sistem","System")},{"light",t("Terang","Light")},{"dark",t("Gelap","Dark")}};
        String cur = NativeData.theme(this);
        for (int i=0;i<modes.length;i++) {
            final String mode = modes[i][0];
            boolean sel = mode.equals(cur);
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout phoneWrap = new FrameLayout(this);
            if (sel) {
                GradientDrawable ring = new GradientDrawable();
                ring.setCornerRadius(Ui.dp(this,21));
                ring.setColor(Color.TRANSPARENT);
                ring.setStroke(Ui.dp(this,3), 0xFFFA2D55);
                phoneWrap.setBackground(ring);
                phoneWrap.setElevation(Ui.dp(this,4));
            }
            PhonePreviewView phone = new PhonePreviewView(mode);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            int inset = Ui.dp(this, sel ? 4 : 1);
            plp.leftMargin = inset; plp.rightMargin = inset;
            plp.topMargin = inset; plp.bottomMargin = inset;
            phoneWrap.addView(phone, plp);
            cell.addView(phoneWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this,178)));
            TextView label = Ui.text(this, modes[i][1], 15, sel, sel ? p.text : p.muted);
            label.setGravity(Gravity.CENTER);
            label.setIncludeFontPadding(true);
            cell.addView(label, topLp(10));
            FrameLayout radio = new FrameLayout(this);
            GradientDrawable rbg = new GradientDrawable();
            rbg.setShape(GradientDrawable.OVAL);
            if (sel) rbg.setColor(0xFFFA2D55);
            else { rbg.setColor(Color.TRANSPARENT); rbg.setStroke(Math.max(1,Ui.dp(this,2)), dark ? 0xFF48484A : 0xFFD1D1D6); }
            radio.setBackground(rbg);
            if (sel) {
                View dot = new View(this);
                GradientDrawable dbg = new GradientDrawable();
                dbg.setShape(GradientDrawable.OVAL); dbg.setColor(0xFFFFFFFF);
                dot.setBackground(dbg);
                radio.addView(dot, Ui.centered(Ui.dp(this,10), Ui.dp(this,10)));
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(Ui.dp(this,26), Ui.dp(this,26));
            rlp.gravity = Gravity.CENTER_HORIZONTAL; rlp.topMargin = Ui.dp(this,8);
            cell.addView(radio, rlp);
            cell.setContentDescription(modes[i][1]);
            cell.setSelected(sel);
            cell.setFocusable(true);
            Ui.ripple(cell, 18, dark);
            cell.setOnClickListener(v -> {
                if (mode.equals(NativeData.theme(this))) return;
                NativeData.setRaw(this, NativeData.KEY_THEME, JSONObject.quote(mode));
                recreate();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f);
            if (i>0) lp.leftMargin = Ui.dp(this,14);
            row.addView(cell, lp);
        }
        card.addView(row);
        return card;
    }
    private View accentCard() {
        LinearLayout card = group();
        cardHeader(card, t("Warna aksen","Accent colour"),
                t("Warna tombol dan sorotan","Button and highlight colour"));
        // Dua baris 3+3 supaya nama warna lega.
        String[] labels = accentLabels();
        int sel = accentSelected();
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(Ui.dp(this,18), Ui.dp(this, r == 0 ? 12 : 4),
                    Ui.dp(this,18), Ui.dp(this, r == 0 ? 2 : 16));
            for (int c = 0; c < 3; c++) {
                int i = r * 3 + c;
                if (i >= ACCENT_COLORS.length || i >= labels.length) {
                    row.addView(new View(this), new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    continue;
                }
                final int which = i;
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                FrameLayout ring = new FrameLayout(this);
                GradientDrawable rbg = new GradientDrawable();
                rbg.setShape(GradientDrawable.OVAL);
                rbg.setColor(Color.TRANSPARENT);
                if (i==sel) rbg.setStroke(Ui.dp(this,3), p.text);
                ring.setBackground(rbg);
                View circle = new View(this);
                GradientDrawable cb = new GradientDrawable();
                cb.setShape(GradientDrawable.OVAL);
                cb.setColor(ACCENT_COLORS[i]);
                circle.setBackground(cb);
                ring.addView(circle, Ui.centered(Ui.dp(this,52),Ui.dp(this,52)));
                cell.addView(ring, new LinearLayout.LayoutParams(Ui.dp(this,62),Ui.dp(this,62)));
                TextView label = Ui.text(this,labels[i],12.5f,i==sel,i==sel?p.text:p.muted);
                label.setGravity(Gravity.CENTER);
                label.setMaxLines(2);
                label.setEllipsize(null);
                label.setIncludeFontPadding(true);
                LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                llp.topMargin = Ui.dp(this,6);
                cell.addView(label, llp);
                cell.setContentDescription(labels[i]);
                cell.setSelected(i==sel);
                cell.setFocusable(true);
                Ui.ripple(cell, 16, dark);
                cell.setOnClickListener(v -> {
                    if (which == accentSelected()) return;
                    prefs.edit().putInt("accent", which).apply();
                    Ui.refreshAccent(this);
                    recreate();
                });
                row.addView(cell, new LinearLayout.LayoutParams(0,ViewGroup.LayoutParams.WRAP_CONTENT,1f));
            }
            card.addView(row);
        }
        return card;
    }
    private View aboutContentCard() {
        // Seluruh isi About lama, tanpa CTA dan tanpa footer.
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(this,20),Ui.dp(this,20),Ui.dp(this,20),Ui.dp(this,22));
        // Kartu putih seperti kartu lain (Denny, 2027-01-01);
        // emoji kiri atas dihilangkan.
        card.setBackground(cardBg());
        card.setElevation(Ui.dp(this,2));
        card.setClipToOutline(true);
        Ui.WaveBeatLogoView logo = new Ui.WaveBeatLogoView(this);
        logo.setBrandGradient(true);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(Ui.dp(this,132),Ui.dp(this,84));
        llp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(logo, llp);
        TextView name = Ui.text(this,"WaveBeat",30,true,p.text);
        name.setGravity(Gravity.CENTER);
        card.addView(name, topLp(10));
        TextView tag = Ui.text(this,t("MUSIK UNTUK SEMUA SUASANA","MUSIC FOR EVERY MOOD"),12,true,0xFFBE185D);
        tag.setGravity(Gravity.CENTER); tag.setLetterSpacing(0.18f);
        card.addView(tag, topLp(4));
        // Pill versi di tengah di bawah logo/tagline.
        TextView pill = Ui.text(this,"v"+versionName()+" "+versionChannelPill(),13,true,0xFFFFFFFF);
        pill.setSingleLine(true); pill.setIncludeFontPadding(false);
        pill.setGravity(Gravity.CENTER);
        GradientDrawable pb = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,new int[]{0xFF8B5CF6,0xFFEC4899});
        pb.setCornerRadius(Ui.dp(this,999)); pill.setBackground(pb);
        pill.setPadding(Ui.dp(this,13),Ui.dp(this,6),Ui.dp(this,13),Ui.dp(this,6));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.CENTER_HORIZONTAL; pillLp.topMargin = Ui.dp(this,12);
        card.addView(pill, pillLp);
        // Tentang/Halo/deskripsi/Kenapa/Ikuti Kami di tengah;
        // daftar Kenapa dan Ikuti Kami tetap sama persis.
        TextView aboutHead = Ui.text(this,t("Tentang WaveBeat","About WaveBeat"),20,true,p.text);
        aboutHead.setGravity(Gravity.CENTER); aboutHead.setIncludeFontPadding(true);
        card.addView(aboutHead, topLp(20));
        // Headphone di kiri Halo, tangan melambai di kanan.
        TextView halo = Ui.text(this,"\uD83C\uDFA7 "+t("Halo, Sobat Musik!","Hello, Music Friend!")+" \uD83D\uDC4B",15.5f,true,p.text);
        halo.setGravity(Gravity.CENTER);
        halo.setSingleLine(true);
        halo.setMaxLines(1);
        halo.setEllipsize(null);
        halo.setIncludeFontPadding(true);
        halo.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        card.addView(halo, topLp(8));
        TextView desc = Ui.text(this,t(
            "WaveBeat adalah teman setiamu untuk mendengarkan musik, membuat playlist, dan menikmati beat favoritmu kapan saja, di mana saja. \uD83C\uDFB6\u2728",
            "WaveBeat is your loyal friend for listening to music, making playlists, and enjoying your favourite beats anytime, anywhere. \uD83C\uDFB6\u2728"),
            14.5f,false,p.muted);
        desc.setGravity(Gravity.CENTER); desc.setIncludeFontPadding(true);
        card.addView(desc, topLp(10));
        TextView whyHead = Ui.text(this,t("Kenapa WaveBeat?","Why WaveBeat?"),17,true,p.text);
        whyHead.setGravity(Gravity.CENTER); whyHead.setIncludeFontPadding(true);
        card.addView(whyHead, topLp(20));
        String[][] feats = {
            {"\uD83C\uDFA7","0xFFEDE9FE",t("Musik Tanpa Batas","Unlimited Music"),t("Katalog YouTube Music siap menemani harimu","The YouTube Music catalogue for your day")},
            {"\uD83D\uDD0A","0xFFFCE7F3",t("Audio Jernih & Berkualitas","Clear, Quality Audio"),t("Kualitas mengikuti sumber dan koneksimu","Quality follows the source and your connection")},
            {"\u26A1","0xFFE0F2FE",t("Ringan & Cepat","Light & Fast"),t("Buka aplikasi langsung siap dipakai","Opens ready to use")},
            {"\uD83C\uDFA8","0xFFDCFCE7",t("Tampilan Kekinian","Modern Look"),t("Warna-warni, animasi halus, lirik kata demi kata","Colourful, smooth animations, word-by-word lyrics")},
            {"\uD83D\uDC96","0xFFFFEDD5",t("Gratis & Selalu Update","Free & Always Updated"),t("Pembaruan langsung dari dalam aplikasi","Updates right inside the app")},
        };
        for (String[] f : feats) card.addView(aboutFeatureRow(f[0],(int)Long.parseLong(f[1].substring(2),16),f[2],f[3]), topLp(9));
        return card;
    }

    // Ikuti Kami kartu putih terpisah di bawah kartu Tentang
    // (mock disetujui Denny 2027-01-01); urutan selang-seling
    // hitam-warna tetap, daftar sama persis.
    private View followCard() {
        LinearLayout card = group();
        card.setPadding(Ui.dp(this,16),Ui.dp(this,18),Ui.dp(this,16),Ui.dp(this,18));
        TextView followHead = Ui.text(this,t("Ikuti Kami","Follow Us"),17,true,p.text);
        followHead.setGravity(Gravity.CENTER); followHead.setIncludeFontPadding(true);
        card.addView(followHead);
        card.addView(aboutSocialRow(Ui.IconView.TIKTOK,0xFF111111,"TikTok","@dennydamara98","https://www.tiktok.com/@dennydamara98"), topLp(12));
        card.addView(aboutSocialRow(Ui.IconView.INSTAGRAM,0xFFEC4899,"Instagram","@its.denny1998","https://www.instagram.com/its.denny1998"), topLp(9));
        card.addView(aboutSocialRow(Ui.IconView.THREADS,0xFF111111,"Threads","@its.denny1998","https://www.threads.net/@its.denny1998"), topLp(9));
        card.addView(aboutSocialRow(Ui.IconView.FACEBOOK,0xFF1877F2,"Facebook","Denny Damara","https://www.facebook.com/share/1QVGii9gqK/"), topLp(9));
        card.addView(aboutSocialRow(Ui.IconView.X_SOCIAL,0xFF111111,"X","@Dennydamara3598","https://x.com/Dennydamara3598"), topLp(9));
        card.addView(aboutSocialRow(Ui.IconView.TELEGRAM,0xFF229ED9,"Telegram","@wavebeatmusic","https://t.me/wavebeatmusic"), topLp(9));
        card.addView(aboutSocialRow(Ui.IconView.GITHUB,0xFF111111,"GitHub","Denny3598","https://github.com/Denny3598"), topLp(9));
        return card;
    }

    private void buildCategoryBody() {
        diagrams.clear();
        LinearLayout col = pageRoot();
        categoryHeader(col);

        if (page == PAGE_TAMPILAN) {
            col.addView(themeCard(), topLp(20));
            col.addView(accentCard(), topLp(18));
            LinearLayout g1 = group();
            cardHeader(g1, t("Ikon & cover","Icon & cover"),
                    t("Yang terlihat di layar utama dan pemutar","On the home screen and player"));
            g1.addView(logoValueRowCompact(0xFFF97316, 0xFF8B5CF6,
                    t("Ikon aplikasi", "App icon"),
                    t("Ikon WaveBeat di layar utama", "WaveBeat icon on the home screen"),
                    AppIcons.currentLabel(this),
                    () -> { navAnimDir = 1; showAppIconsPage(); }));
            g1.addView(divider(true));
            g1.addView(switchRowCompact(Ui.IconView.DISC, 0xFFEC4899, 0xFF8B5CF6,
                    t("Cover bergerak", "Animated cover"),
                    t("Di pemutar dan halaman album", "In the player and on album pages"),
                    coverMotionEnabled(this), on ->
                            prefs.edit().putBoolean("coverMotion", on).apply()));
            g1.addView(divider(true));
            g1.addView(switchRowCompact(Ui.IconView.ARTIST_MOTION, 0xFF06B6D4, 0xFFEC4899,
                    t("Video cover artis", "Artist video cover"),
                    t("Video cover di halaman artis", "Video cover on artist pages"),
                    artistMotionEnabled(this), on ->
                            prefs.edit().putBoolean("artistMotion", on).apply()));
            col.addView(g1, topLp(18));
            LinearLayout gUmum = group();
            cardHeader(gUmum, t("Umum","General"),
                    t("Saat aplikasi dibuka dan bergerak","When the app opens and moves"));
            gUmum.addView(valueRowCompact(Ui.IconView.HOME, 0xFFFA2D55, 0xFFF97316,
                    t("Tab awal", "Start tab"),
                    t("Saat aplikasi dibuka", "When the app opens"),
                    startTabLabel(), this::pickStartTab));
            gUmum.addView(divider(true));
            gUmum.addView(switchRowCompact(Ui.IconView.SLOW_MOTION, 0xFF0EA5E9, 0xFF22C55E,
                    t("Kurangi animasi", "Reduce animations"),
                    t("Animasi lebih ringan", "Lighter animations"),
                    prefs.getBoolean("reduceAnimations", false), on ->
                            prefs.edit().putBoolean("reduceAnimations", on).apply()));
            col.addView(gUmum, topLp(18));
        }

        if (page == PAGE_BAHASA) {
            LinearLayout gLang = group();
            cardHeader(gLang, t("Bahasa aplikasi","App language"),
                    t("Pilih langsung, tanpa popup","Choose right here, no popup"));
            String[] codes = new String[Lang.CODES.length];
            for (int i = 0; i < codes.length; i++) codes[i] = Lang.CODES[i].toUpperCase(java.util.Locale.ROOT);
            gLang.addView(choiceGrid(Lang.NAMES, codes, Lang.indexOf(langCode), 3, which -> {
                prefs.edit().putString("language", Lang.CODES[which]).apply();
                recreate();
            }));
            col.addView(gLang, topLp(18));

            LinearLayout gContent = group();
            cardHeader(gContent, t("Bahasa konten","Content language"),
                    t("Bahasa isi YouTube Music","YouTube Music content language"));
            TextView clNote = Ui.text(this, contentLanguageLabel(), 13, false, p.muted);
            clNote.setPadding(Ui.dp(this,18), Ui.dp(this,3), Ui.dp(this,18), 0);
            gContent.addView(clNote);
            String[] clLabels = new String[Lang.NAMES.length + 2];
            clLabels[0] = t("Ikuti aplikasi","Follow app");
            System.arraycopy(Lang.NAMES, 0, clLabels, 1, Lang.NAMES.length);
            clLabels[clLabels.length - 1] = t("Otomatis lokasi","Auto location");
            String clChoice = ContentLocale.languageChoice(this);
            int clSel = ContentLocale.AUTO.equals(clChoice) ? clLabels.length - 1
                    : ContentLocale.FOLLOW.equals(clChoice) ? 0
                    : Lang.indexOf(clChoice) + 1;
            gContent.addView(choiceGrid(clLabels, null, clSel, 3, which -> {
                String value = which == 0 ? ContentLocale.FOLLOW
                        : which == clLabels.length - 1 ? ContentLocale.AUTO
                        : Lang.CODES[which - 1];
                prefs.edit().putString("contentLanguage", value).apply();
                contentLocaleChanged(ContentLocale.AUTO.equals(value));
            }));
            col.addView(gContent, topLp(18));

            LinearLayout gRegion = group();
            cardHeader(gRegion, t("Wilayah konten","Content region"),
                    t("Negara isi YouTube Music","YouTube Music content country"));
            TextView crNote = Ui.text(this, contentRegionLabel(), 13, false, p.muted);
            crNote.setPadding(Ui.dp(this,18), Ui.dp(this,3), Ui.dp(this,18), 0);
            gRegion.addView(crNote);
            final String[] countries = ContentLocale.countriesSorted(this);
            String[] crLabels = new String[countries.length + 1];
            for (int i = 0; i < countries.length; i++) crLabels[i] = ContentLocale.countryName(this, countries[i]);
            crLabels[crLabels.length - 1] = t("Otomatis lokasi","Auto location");
            String crChoice = ContentLocale.regionChoice(this);
            int crSel = crLabels.length - 1;
            for (int i = 0; i < countries.length; i++) if (countries[i].equals(crChoice)) { crSel = i; break; }
            gRegion.addView(choiceGrid(crLabels, null, crSel, 3, which -> {
                String value = which == crLabels.length - 1 ? ContentLocale.AUTO : countries[which];
                prefs.edit().putString("contentRegion", value).apply();
                contentLocaleChanged(ContentLocale.AUTO.equals(value));
            }));
            col.addView(gRegion, topLp(18));

            LinearLayout gRom = group();
            cardHeader(gRom, t("Romanisasi lirik","Lyrics romanisation"),
                    t("Latin di bawah lirik non-Latin","Latin under non-Latin lyrics"));
            String romMode = romanisationMode(this);
            int romSel = "always".equals(romMode) ? 1 : "hide".equals(romMode) ? 2 : 0;
            gRom.addView(choiceGrid(
                    new String[]{t("Otomatis","Automatic"), t("Selalu","Always"), t("Sembunyikan","Hide")},
                    null, romSel, 3, which -> {
                        prefs.edit().putString("romanisation",
                                which == 1 ? "always" : which == 2 ? "hide" : "auto").apply();
                        romanisationMode(this);
                        recreate();
                    }));
            col.addView(gRom, topLp(18));
        }

        if (page == PAGE_PEMUTARAN) {
            LinearLayout gQ = group();
            cardHeader(gQ, t("Kualitas audio","Audio quality"),
                    t("Pilih langsung di sini","Choose right here"));
            String q = prefs.getString("quality", "high");
            int qSel = "low".equals(q) ? 0 : "medium".equals(q) ? 1 : 2;
            gQ.addView(choiceGrid(
                    new String[]{t("Rendah","Low"), t("Sedang","Medium"), t("Tinggi","High")},
                    new String[]{t("Hemat","Saver"), t("Seimbang","Balanced"), t("Jernih","Clear")},
                    qSel, 3, which -> {
                        prefs.edit().putString("quality",
                                which == 0 ? "low" : which == 1 ? "medium" : "high").apply();
                        recreate();
                    }));
            gQ.addView(divider(true));
            gQ.addView(switchRow(Ui.IconView.LEAF, 0xFF0EA5E9, 0xFF22C55E,
                    t("Mode hemat data", "Data saver"),
                    t("Hemat kuota data seluler", "Save mobile data"),
                    dataSaverEnabled(this), on -> prefs.edit().putBoolean("dataSaver", on).apply()));
            col.addView(gQ, topLp(18));

            LinearLayout gPlay = group();
            cardHeader(gPlay, t("Saat memutar","While playing"),
                    t("Perilaku selama lagu berjalan","Behaviour while a song plays"));
            gPlay.addView(switchRow(Ui.IconView.SUN, 0xFFF59E0B, 0xFFF97316,
                    t("Layar selalu nyala", "Keep screen on"),
                    t("Cegah layar mati saat memutar", "Prevent the screen turning off while playing"),
                    prefs.getBoolean("keepScreen", true), on ->
                            prefs.edit().putBoolean("keepScreen", on).apply()));
            gPlay.addView(divider());
            gPlay.addView(switchRow(Ui.IconView.AUTOPLAY, 0xFF22C55E, 0xFF16A34A,
                    t("Putar otomatis", "Autoplay"),
                    t("Lanjutkan lagu sejenis", "Continue with similar songs"),
                    PlayerService.autoplay, on ->
                            PlayerService.setModes(PlayerService.shuffle, PlayerService.repeat, on)));
            gPlay.addView(divider());
            final int[] crossSec = {AudioFx.crossfadeSec(this)};
            final TextView[] crossVal = new TextView[1];
            gPlay.addView(inlineSlider(t("Crossfade","Crossfade"), crossfadeLabel(),
                    crossSec[0] / 12f, t("Mati","Off"), "12 " + t("detik","seconds"),
                    fraction -> {
                        int sec = Math.round(fraction * 6f) * 2;
                        if (sec == crossSec[0]) return;
                        crossSec[0] = sec;
                        prefs.edit().putInt(AudioFx.KEY_CROSSFADE_SEC, sec).apply();
                        if (crossVal[0] != null) crossVal[0].setText(crossfadeLabel());
                    }, crossVal, f -> Math.round(f * 6f) / 6f));
            TextView crossNote = Ui.text(this,
                    t("Lagu memudar halus saat berganti alami; lewati manual tetap langsung.",
                      "Songs fade on natural change; manual skip stays instant."),
                    12.5f, false, p.muted);
            crossNote.setPadding(Ui.dp(this,18), 0, Ui.dp(this,18), Ui.dp(this,16));
            gPlay.addView(crossNote);
            col.addView(gPlay, topLp(18));

            LinearLayout gTimer = group();
            cardHeader(gTimer, t("Timer tidur bawaan","Default sleep timer"),
                    t("Otomatis saat mulai memutar","Applied automatically when playback starts"));
            final int[] timerOpts = {0, 5, 15, 30, 45, 60};
            String[] timerLabels = new String[timerOpts.length];
            int timerSel = 0;
            for (int i = 0; i < timerOpts.length; i++) {
                timerLabels[i] = timerOpts[i] == 0 ? t("Mati","Off")
                        : timerOpts[i] + " " + t("mnt","min");
                if (timerOpts[i] == sleepDefaultMinutes(this)) timerSel = i;
            }
            gTimer.addView(choiceGrid(timerLabels, null, timerSel, 3, which -> {
                int minutes = timerOpts[which];
                prefs.edit().putInt("sleepDefault", minutes).apply();
                toast(minutes > 0
                        ? t("Timer tidur bawaan berlaku saat mulai memutar berikutnya",
                            "Default sleep timer applies when playback next starts")
                        : t("Timer tidur bawaan mati", "Default sleep timer off"));
                recreate();
            }));
            col.addView(gTimer, topLp(18));
        }

        if (page == PAGE_LIRIK) {
            LinearLayout gSrc = group();
            cardHeader(gSrc, t("Sumber lirik utama","Main lyrics source"),
                    t("Urutan layanan yang diutamakan","Preferred service order"));
            String[] srcLabels = {t("Otomatis","Automatic"), "lrc.red", "Better Lyrics",
                    "LRCLIB", "LyricsPlus", "UNISON", "Musixmatch", "Genius", "YouTube Music"};
            String[] srcSubs = {t("Semua","All"), null, null, null, null, null, null, null, null};
            String curSrc = lyricSourceCanonical();
            int srcSel = 0;
            for (int i = 0; i < LYRIC_SOURCES.length; i++) if (LYRIC_SOURCES[i].equals(curSrc)) srcSel = i;
            gSrc.addView(choiceGrid(srcLabels, srcSubs, srcSel, 3, which -> {
                prefs.edit().putString("lyricSource", LYRIC_SOURCES[which]).apply();
                recreate();
            }));
            col.addView(gSrc, topLp(18));

            LinearLayout gSize = group();
            cardHeader(gSize, t("Ukuran lirik","Lyrics size"),
                    t("Geser dan lihat contohnya","Slide and see the preview"));
            final String[] sizeKeys = {"small", "medium", "large"};
            final float[] sizeScales = {0.85f, 1f, 1.15f};
            String curSize = prefs.getString("lyricSize", "medium");
            final int[] sizeSel = {"small".equals(curSize) ? 0 : "large".equals(curSize) ? 2 : 1};
            final TextView preview = Ui.text(this,
                    t("Bernyanyi bersama di bawah bintang","Singing together under the stars"),
                    21 * sizeScales[sizeSel[0]], true, p.text);
            preview.setGravity(Gravity.CENTER);
            preview.setIncludeFontPadding(true);
            preview.setTypeface(lyricTypeface(lyricFont(), true));
            preview.setPadding(Ui.dp(this,18), Ui.dp(this,14), Ui.dp(this,18), 0);
            gSize.addView(preview);
            final TextView[] sizeVal = new TextView[1];
            String[] sizeLabels = {t("Kecil","Small"), t("Sedang","Medium"), t("Besar","Large")};
            gSize.addView(inlineSlider(t("Ukuran","Size"), sizeLabels[sizeSel[0]],
                    sizeSel[0] / 2f, t("Kecil","Small"), t("Besar","Large"),
                    fraction -> {
                        int idx = Math.max(0, Math.min(2, Math.round(fraction * 2f)));
                        if (idx == sizeSel[0]) return;
                        sizeSel[0] = idx;
                        prefs.edit().putString("lyricSize", sizeKeys[idx]).apply();
                        preview.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,
                                21 * sizeScales[idx]);
                        if (sizeVal[0] != null) sizeVal[0].setText(sizeLabels[idx]);
                    }, sizeVal, f -> Math.round(f * 2f) / 2f));
            gSize.addView(divider(true));
            gSize.addView(cardSubLabel(t("Font lirik","Lyrics font")));
            String curFont = lyricFont();
            int fontSel = 0;
            String[] fontLabels = new String[LYRIC_FONTS.length];
            String[] fontSubs = new String[LYRIC_FONTS.length];
            for (int i = 0; i < LYRIC_FONTS.length; i++) {
                fontLabels[i] = i == 0 ? "Jakarta" : LYRIC_FONTS[i];
                fontSubs[i] = "Aa";
                if (LYRIC_FONTS[i].equals(curFont)) fontSel = i;
            }
            gSize.addView(choiceGrid(fontLabels, fontSubs, fontSel, 3, which -> {
                prefs.edit().putString("lyric_font", LYRIC_FONTS[which]).apply();
                recreate();
            }, LYRIC_FONTS));
            col.addView(gSize, topLp(18));
        }

        if (page == PAGE_UNDUHAN) {
            LinearLayout gDl = group();
            cardHeader(gDl, t("Unduhan","Downloads"),
                    t("Lagu yang disimpan di HP","Songs saved on this phone"));
            View downloadsRow = valueRow(Ui.IconView.DOWNLOAD, 0xFF2563EB, 0xFF06B6D4,
                    t("Unduhan offline", "Offline downloads"),
                    t("Lihat dan kelola lagu tersimpan", "View and manage saved songs"),
                    "\u2026",
                    () -> { navAnimDir = 1; showDownloadsPage(); });
            gDl.addView(downloadsRow);
            asyncRowValue(downloadsRow, () -> {
                java.util.List<InnerTube.Song> downloaded = Downloads.list(this);
                return downloaded.isEmpty() ? t("Belum ada", "None yet")
                        : downloaded.size() + " " + t("lagu", downloaded.size() == 1 ? "song" : "songs");
            });
            gDl.addView(divider());
            gDl.addView(cardSubLabel(t("Kualitas unduhan","Download quality")));
            String dq = downloadQuality(this);
            int dqSel = "low".equals(dq) ? 0 : "medium".equals(dq) ? 1 : 2;
            gDl.addView(choiceGrid(
                    new String[]{t("Rendah","Low"), t("Sedang","Medium"), t("Tinggi","High")},
                    null, dqSel, 3, which -> {
                        prefs.edit().putString("downloadQuality",
                                which == 0 ? "low" : which == 1 ? "medium" : "high").apply();
                        recreate();
                    }));
            gDl.addView(divider());
            gDl.addView(switchRow(Ui.IconView.WIFI, 0xFF0EA5E9, 0xFF22C55E,
                    t("Unduh hanya lewat Wi-Fi", "Download only on Wi-Fi"),
                    t("Hemat data seluler", "Save mobile data"),
                    wifiOnlyDownloads(this), on -> prefs.edit().putBoolean("wifiOnlyDownloads", on).apply()));
            col.addView(gDl, topLp(18));

            LinearLayout gCache = group();
            cardHeader(gCache, t("Cache","Cache"),
                    t("Penyimpanan sementara WaveBeat","WaveBeat temporary storage"));
            final int[] cacheOpts = {0, 100, 250, 500, 1024};
            String[] cacheLabels = {t("Otomatis","Automatic"), "100 MB", "250 MB", "500 MB", "1 GB"};
            final int[] cacheSel = {0};
            for (int i = 0; i < cacheOpts.length; i++) if (cacheOpts[i] == AudioFx.cacheLimitMb(this)) cacheSel[0] = i;
            final TextView[] cacheVal = new TextView[1];
            final Runnable[] trimLater = new Runnable[1];
            gCache.addView(inlineSlider(t("Batas cache","Cache limit"), cacheLabels[cacheSel[0]],
                    cacheSel[0] / (float) (cacheOpts.length - 1),
                    t("Otomatis","Automatic"), "1 GB",
                    fraction -> {
                        int idx = Math.max(0, Math.min(cacheOpts.length - 1,
                                Math.round(fraction * (cacheOpts.length - 1))));
                        if (idx == cacheSel[0]) return;
                        cacheSel[0] = idx;
                        prefs.edit().putInt(AudioFx.KEY_CACHE_LIMIT_MB, cacheOpts[idx]).apply();
                        if (cacheVal[0] != null) cacheVal[0].setText(cacheLabels[idx]);
                        // Tegakkan sesudah geseran berhenti, bukan tiap langkah.
                        if (trimLater[0] != null && currentScroll != null) {
                            currentScroll.removeCallbacks(trimLater[0]);
                        }
                        trimLater[0] = () -> Ui.io(() -> {
                            int deleted = Downloads.trimSongCache(SettingsActivity.this, null, null);
                            Ui.main(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                if (deleted > 0) toast(t("Cache dipangkas sesuai batas",
                                        "Cache trimmed to the limit"));
                            });
                        });
                        if (currentScroll != null) currentScroll.postDelayed(trimLater[0], 800);
                    }, cacheVal, f -> Math.round(f * 4f) / 4f));
            TextView cacheNote = Ui.text(this,
                    t("Otomatis: 12 lagu terbaru. Cover dan file pembaruan di luar batas ini.",
                      "Automatic: 12 newest songs. Covers and update files are outside this limit."),
                    12.5f, false, p.muted);
            cacheNote.setPadding(Ui.dp(this,18), 0, Ui.dp(this,18), Ui.dp(this,14));
            gCache.addView(cacheNote);
            gCache.addView(divider());
            gCache.addView(switchRow(Ui.IconView.AIRPLANE, 0xFF334155, 0xFF64748B,
                    t("Mode offline", "Offline mode"),
                    t("Hanya lagu unduhan", "Only downloaded songs"),
                    AudioFx.isOfflineMode(this), on -> {
                        prefs.edit().putBoolean(AudioFx.KEY_OFFLINE_MODE, on).apply();
                        if (on) Downloads.cancelDownloads();
                        toast(on
                                ? t("Mode offline aktif: hanya lagu unduhan, unduhan berjalan dihentikan",
                                    "Offline mode on: downloads only, running downloads stopped")
                                : t("Mode offline mati", "Offline mode off"));
                    }));
            gCache.addView(divider());
            View clearCacheRow = valueRow(Ui.IconView.TRASH, 0xFFEF4444, 0xFFEC4899,
                    t("Hapus cache", "Clear cache"),
                    "\u2026", t("Hapus", "Clear"), this::confirmClearCache);
            gCache.addView(clearCacheRow);
            asyncRowSubtitle(clearCacheRow, this::cacheSizeLabel);
            col.addView(gCache, topLp(18));
        }

        if (page == PAGE_AKUN) {
            boolean loggedIn = Auth.isLoggedIn(this);
            LinearLayout g5 = group();
            cardHeader(g5, t("Akun YouTube Music","YouTube Music account"),
                    t("Lagu diputar penuh dari akunmu","Songs play in full from your account"));
            if (loggedIn) {
                boolean fullActive = Auth.hasBearer(this);
                g5.addView(valueRow(Ui.IconView.PLAY, 0xFF22C55E, 0xFF16A34A,
                        t("Putar full", "Full playback"),
                        t("Audio resmi versi lengkap", "Official full-length audio"),
                        fullActive ? t("Aktif", "Active") : "",
                        () -> startActivityForResult(new Intent(this, LoginActivity.class), 42)));
                g5.addView(divider());
                g5.addView(valueRow(Ui.IconView.LOGIN, 0xFF2563EB, 0xFF06B6D4,
                        t("Masuk dengan Google", "Sign in with Google"),
                        t("Akun yang terhubung", "Connected account"),
                        t("Terhubung", "Connected"),
                        () -> startActivityForResult(new Intent(this, WebLoginActivity.class), 42)));
                g5.addView(divider());
                g5.addView(valueRow(Ui.IconView.KEY, 0xFF7C3AED, 0xFFEC4899,
                        t("Masuk pakai kode", "Sign in with a code"),
                        t("Cara masuk alternatif", "Alternative sign-in"),
                        "", () -> startActivityForResult(new Intent(this, LoginActivity.class), 42)));
            } else {
                g5.addView(valueRow(Ui.IconView.LOGIN, 0xFF2563EB, 0xFF06B6D4,
                        t("Masuk dengan Google", "Sign in with Google"),
                        t("Login resmi Google di aplikasi ini", "Official Google sign-in in this app"),
                        "", () -> startActivityForResult(new Intent(this, WebLoginActivity.class), 42)));
                g5.addView(divider());
                g5.addView(valueRow(Ui.IconView.KEY, 0xFF7C3AED, 0xFFEC4899,
                        t("Masuk pakai kode", "Sign in with a code"),
                        t("Cara masuk alternatif", "Alternative sign-in"),
                        "", () -> startActivityForResult(new Intent(this, LoginActivity.class), 42)));
            }
            col.addView(g5, topLp(18));
            if (loggedIn) {
                LinearLayout gSesi = group();
                cardHeader(gSesi, t("Sesi akun","Account session"),
                        t("Keluar dari WaveBeat di HP ini","Sign out of WaveBeat on this phone"));
                gSesi.addView(valueRow(Ui.IconView.POWER, 0xFFEF4444, 0xFFF97316,
                        t("Keluar dari akun", "Sign out"),
                        t("Login lagi kapan saja", "Sign in again anytime"),
                        "", this::confirmLogout));
                col.addView(gSesi, topLp(18));
            }
        }

        if (page == PAGE_TENTANG) {
            col.addView(aboutContentCard(), topLp(20));
            col.addView(followCard(), topLp(18));
            LinearLayout gPriv = group();
            cardHeader(gPriv, t("Privasi & lisensi","Privacy & licences"),
                    t("Dokumen resmi WaveBeat","Official WaveBeat documents"));
            gPriv.addView(valueRow(Ui.IconView.SHIELD, 0xFF0EA5E9, 0xFF22C55E,
                    t("Kebijakan privasi", "Privacy policy"),
                    t("Data yang dipakai WaveBeat", "Data WaveBeat uses"),
                    "", this::showPrivacy));
            gPriv.addView(divider());
            gPriv.addView(valueRow(Ui.IconView.INFO, 0xFF64748B, 0xFF0EA5E9,
                    t("Lisensi sumber terbuka", "Open-source licences"),
                    t("Pustaka yang digunakan", "Libraries used"),
                    "", this::showLicences));
            col.addView(gPriv, topLp(18));
            LinearLayout gOther = group();
            cardHeader(gOther, t("Lainnya","More"),
                    t("Bagikan dan simpan pengaturanmu","Share and save your settings"));
            gOther.addView(valueRow(Ui.IconView.SHARE, 0xFFEC4899, 0xFFF97316,
                    t("Bagikan WaveBeat", "Share WaveBeat"),
                    t("Kirim ke temanmu", "Send it to friends"),
                    "", this::shareWaveBeat));
            gOther.addView(divider());
            gOther.addView(valueRow(Ui.IconView.ARCHIVE, 0xFF7C3AED, 0xFF2563EB,
                    t("Cadangkan & pulihkan", "Back up & restore"),
                    t("Simpan atau muat pengaturan", "Save or load settings"),
                    "", this::showBackupRestore));
            col.addView(gOther, topLp(18));
        }

        if (page == PAGE_DIAGNOSTIK) {
            String salin = t("Salin", "Copy");
            LinearLayout g7 = group();
            g7.addView(valueRow(Ui.IconView.HEADPHONE, 0xFF64748B, 0xFF334155,
                    t("Diagnostik pemutaran", "Playback diagnostics"),
                    t("Lagu dan antrean", "Song and queue"),
                    salin, this::showDiagnostics));
            g7.addView(divider());
            g7.addView(valueRow(Ui.IconView.MIC, 0xFFEC4899, 0xFF7C3AED,
                    t("Diagnostik lirik", "Lyrics diagnostics"),
                    t("Sumber dan sinkronisasi", "Source and sync"),
                    salin, this::showLyricDiagnostics));
            g7.addView(divider());
            g7.addView(valueRow(Ui.IconView.LIST, 0xFFEC4899, 0xFF0EA5E9,
                    t("Diagnostik lirik album", "Album lyrics diagnostics"),
                    t("Lirik setiap lagu", "Lyrics for every song"),
                    salin, this::showAlbumLyricDiagnostics));
            col.addView(g7, topLp(18));
            g7 = group();
            g7.addView(valueRow(Ui.IconView.DISC, 0xFF0EA5E9, 0xFF7C3AED,
                    t("Diagnostik album", "Album diagnostics"),
                    t("Lagu dan cover album", "Album songs and cover"),
                    salin, this::showAlbumDiagnostics));
            g7.addView(divider());
            g7.addView(valueRow(Ui.IconView.LAYERS, 0xFF22C55E, 0xFF0EA5E9,
                    t("Diagnostik playlist", "Playlist diagnostics"),
                    t("Isi dan urutan playlist", "Playlist contents and order"),
                    salin, this::showPlaylistDiagnostics));
            g7.addView(divider());
            g7.addView(valueRow(Ui.IconView.PERSON, 0xFFF59E0B, 0xFFEF4444,
                    t("Diagnostik halaman artis", "Artist page diagnostics"),
                    t("Lagu dan bagian artis", "Artist songs and sections"),
                    salin, this::showArtistDiagnostics));
            g7.addView(divider());
            g7.addView(valueRow(Ui.IconView.ARTIST_DIAG, 0xFF7C3AED, 0xFFEC4899,
                    t("Diagnostik video cover artis", "Artist video cover diagnostics"),
                    t("Foto, video, dan latar", "Photo, video, and background"),
                    salin, this::showArtistCoverDiagnostics));
            g7.addView(divider());
            g7.addView(valueRow(Ui.IconView.BARCODE, 0xFF111827, 0xFF475569,
                    t("Cover bergerak + barcode", "Animated cover + barcode"),
                    t("Cover dan kode rilisan", "Cover and release code"),
                    salin, this::showCoverBarcodeDiagnostics));
            col.addView(g7, topLp(18));
            g7 = group();
            g7.addView(valueRow(Ui.IconView.BUG, 0xFFEF4444, 0xFFF97316,
                    t("Diagnostik aplikasi", "App diagnostics"),
                    t("Versi dan keadaan aplikasi", "App version and state"),
                    salin, this::showAppDiagnostics));
            col.addView(g7, topLp(18));
            TextView copyAll = Ui.text(this,
                    t("Salin semua diagnostik", "Copy all diagnostics"), 16.5f, true, 0xFFFFFFFF);
            copyAll.setGravity(Gravity.CENTER);
            copyAll.setIncludeFontPadding(true);
            GradientDrawable copyBg = new GradientDrawable();
            copyBg.setColor(0xFFFA2D55); copyBg.setCornerRadius(Ui.dp(this,999));
            copyAll.setBackground(copyBg);
            copyAll.setPadding(Ui.dp(this,18), Ui.dp(this,17), Ui.dp(this,18), Ui.dp(this,17));
            copyAll.setFocusable(true);
            Ui.ripple(copyAll, 999, dark);
            copyAll.setOnClickListener(v -> showCopyDiagnosticsChoice());
            col.addView(copyAll, topLp(20));
        }
    }

    private LinearLayout.LayoutParams topLp(int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topDp);
        return lp;
    }

    private FrameLayout circleBtn(int iconType) {
        FrameLayout b = new FrameLayout(this);
        if (iconType == Ui.IconView.CHEVRON_LEFT) {
            b.setContentDescription(t("Kembali", "Back"));
            b.setFocusable(true);
        }
        Ui.expandTouch(b);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(dark ? p.surface : 0xFFFFFFFF);
        bg.setStroke(Math.max(1, Ui.dp(this, 1)), p.line);
        b.setBackground(bg);
        Ui.ripple(b, 999, dark);
        Ui.IconView icon = new Ui.IconView(this, iconType);
        icon.setIconColor(p.text);
        icon.setStrokeUnits(2f);
        b.addView(icon, Ui.centered(Ui.dp(this, 20), Ui.dp(this, 20)));
        return b;
    }

    private View profileCard() {
        JSONObject acc = account();
        boolean loggedIn = Auth.isLoggedIn(this);
        String name = acc == null ? "" : acc.optString("name");
        String handle = acc == null ? "" : acc.optString("handle");
        String photo = acc == null ? "" : acc.optString("photo");
        // Subjudul = email terhubung, bukan @username (Denny).
        // Cache akun hanya punya name/handle/photo: MainActivity
        // mengisi handle dari email bila ada, kalau tidak dari
        // channelHandle -- jadi email dicari lagi di bawah.
        String email = acc == null ? "" : acc.optString("email");
        if (!looksEmail(email)) email = looksEmail(handle) ? handle : "";

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 16));
        card.setBackground(cardBg());
        card.setElevation(Ui.dp(this, 2));

        FrameLayout avatarWrap = new FrameLayout(this);
        Ui.RoundImage avatar = new Ui.RoundImage(this, 999);
        avatar.setBackgroundColor(p.surface2);
        // Foto akun lama tidak tampil setelah keluar.
        boolean hasPhoto = loggedIn && photo.startsWith("http");
        if (hasPhoto) Img.load(avatar, photo, 160);
        avatarWrap.addView(avatar, new FrameLayout.LayoutParams(
                Ui.dp(this, 64), Ui.dp(this, 64)));
        if (!hasPhoto && loggedIn && !name.trim().isEmpty()) {
            TextView initial = Ui.text(this,
                    firstGrapheme(name), 26, true, p.muted);
            initial.setGravity(Gravity.CENTER);
            avatarWrap.addView(initial,
                    Ui.centered(Ui.dp(this, 64), Ui.dp(this, 64)));
        }
        card.addView(avatarWrap, new LinearLayout.LayoutParams(
                Ui.dp(this, 64), Ui.dp(this, 64)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 16);
        // Nama lebih kecil (18) supaya tidak terpotong.
        meta.addView(Ui.oneLine(Ui.text(this,
                loggedIn
                        ? (!name.trim().isEmpty() ? name
                                : !handle.trim().isEmpty()
                                        && !looksEmail(handle)
                                                ? handle
                                                : t("Akun YouTube Music",
                                                        "YouTube Music account"))
                        : t("Belum masuk", "Not signed in"),
                18, true, p.text)));
        TextView sub = Ui.oneLine(Ui.text(this,
                !loggedIn ? t("Masuk supaya Beranda jadi personal",
                                "Sign in for a personal Home")
                        : !email.isEmpty() ? email
                        : t("Akun terhubung", "Connected account"),
                14, false, p.muted));
        if (loggedIn && email.isEmpty()) fetchProfileEmail(sub, handle);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 3);
        meta.addView(sub, subLp);
        card.addView(meta, metaLp);

        // v1.5.8 (Denny): panah sebelah nama profil
        // dihilangkan, kartu tidak bisa diklik saat masuk.
        if (!loggedIn) {
            Ui.ripple(card, 24, dark);
            card.setOnClickListener(v -> startActivityForResult(
                    new Intent(this, WebLoginActivity.class), 42));
        }
        return card;
    }

    private static String firstGrapheme(String s) {
        String t = s == null ? "" : s.trim();
        if (t.isEmpty()) return "?";
        java.text.BreakIterator it =
                java.text.BreakIterator.getCharacterInstance();
        it.setText(t);
        int end = it.next();
        return (end > 0 ? t.substring(0, end)
                : t.substring(0, 1))
                .toUpperCase(java.util.Locale.ROOT);
    }

    private static boolean looksEmail(String s) {
        if (s == null) return false;
        String v = s.trim();
        // Apostrof dan domain internasional sah diterima.
        return v.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]{2,}")
                && v.indexOf('@') == v.lastIndexOf('@');
    }

    /**
     * Email akun terhubung tidak tersimpan terpisah (cache akun
     * cuma name/handle/photo, handle bisa @username untuk akun
     * brand), jadi ambil dari account_menu yang sama seperti
     * MainActivity: field email header dulu, lalu cari string
     * berbentuk email di seluruh respons. Ketemu -> tampilkan +
     * simpan ke cache akun; tidak ketemu/gagal -> handle lama.
     */
    private void fetchProfileEmail(TextView sub, String fallback) {
        JSONObject acc0 = account();
        final String accountStamp = acc0 == null ? ""
                : acc0.optString("name") + "|"
                        + acc0.optString("photo") + "|"
                        + acc0.optString("handle");
        // Gagal/tidak ketemu tidak diulang tiap build.
        if (!emailAttempted.add(accountStamp)) {
            if (fallback != null && !fallback.isEmpty()) {
                sub.setText(fallback);
            }
            return;
        }
        Ui.io(() -> {
            String found = "";
            try {
                if (InnerTube.authCookie == null
                        || InnerTube.authCookie.isEmpty()) {
                    InnerTube.authCookie = Auth.cookie(this);
                }
                JSONObject root = InnerTube.postYtm(
                        "account/account_menu", new JSONObject());
                JSONObject head = root == null ? null
                        : findObject(root, "activeAccountHeaderRenderer");
                if (head != null) {
                    String e = runsText(head.optJSONObject("email"));
                    if (looksEmail(e)) found = e.trim();
                }
                if (found.isEmpty() && head != null) {
                    // Hanya header akun aktif; jangan panen
                    // email akun lain dari pemilih akun.
                    java.util.List<String> hits =
                            new java.util.ArrayList<>();
                    collectEmails(head, hits);
                    found = pickEmail(hits);
                }
            } catch (Throwable ignored) {}
            final String email = found;
            Ui.main(() -> {
                if (isFinishing() || isDestroyed()) return;
                // Akun berganti selama fetch: email lama
                // tidak ditulis ke akun baru.
                JSONObject accNow = account();
                String stampNow = accNow == null ? ""
                        : accNow.optString("name") + "|"
                                + accNow.optString("photo") + "|"
                                + accNow.optString("handle");
                if (!accountStamp.equals(stampNow)) return;
                if (!email.isEmpty()) {
                    sub.setText(email);
                    try {
                        JSONObject acc = account();
                        if (acc != null) {
                            acc.put("email", email);
                            NativeData.setRaw(this,
                                    NativeData.KEY_ACCOUNT, acc.toString());
                        }
                    } catch (Throwable ignored) {}
                } else if (fallback != null && !fallback.isEmpty()) {
                    sub.setText(fallback);
                }
            });
        });
    }

    /** Email pribadi didahulukan; alamat layanan Google dilewati. */
    private static String pickEmail(java.util.List<String> hits) {
        String first = "";
        for (String h : hits) {
            String low = h.toLowerCase(java.util.Locale.US);
            if (low.endsWith("@gmail.com")
                    || low.endsWith("@googlemail.com")) return h;
            if (first.isEmpty()
                    && !low.endsWith("@youtube.com")
                    && !low.endsWith("@google.com")
                    && !low.contains("plusgoogle.com")
                    && !low.contains("gtempaccount.com")) {
                first = h;
            }
        }
        return first;
    }

    private static void collectEmails(Object node,
                                      java.util.List<String> out) {
        if (out.size() >= 24) return;
        try {
            if (node instanceof JSONObject) {
                JSONObject o = (JSONObject) node;
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) collectEmails(o.opt(it.next()), out);
            } else if (node instanceof JSONArray) {
                JSONArray a = (JSONArray) node;
                for (int i = 0; i < a.length(); i++) {
                    collectEmails(a.opt(i), out);
                }
            } else if (node instanceof String) {
                String s = ((String) node).trim();
                if (looksEmail(s) && !out.contains(s)) out.add(s);
            }
        } catch (Throwable ignored) {}
    }

    private static JSONObject findObject(Object node, String key) {
        try {
            if (node instanceof JSONObject) {
                JSONObject o = (JSONObject) node;
                if (o.optJSONObject(key) != null) return o.optJSONObject(key);
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    JSONObject found = findObject(o.opt(it.next()), key);
                    if (found != null) return found;
                }
            } else if (node instanceof JSONArray) {
                JSONArray a = (JSONArray) node;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject found = findObject(a.opt(i), key);
                    if (found != null) return found;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String runsText(JSONObject o) {
        if (o == null) return "";
        String simple = o.optString("simpleText");
        if (!simple.isEmpty()) return simple;
        StringBuilder sb = new StringBuilder();
        JSONArray runs = o.optJSONArray("runs");
        if (runs != null) {
            for (int i = 0; i < runs.length(); i++) {
                JSONObject r = runs.optJSONObject(i);
                if (r != null) sb.append(r.optString("text"));
            }
        }
        return sb.toString();
    }

    private GradientDrawable cardBg() {
        GradientDrawable g = new GradientDrawable();
        g.setColor(dark ? p.surface : 0xFFFFFFFF);
        g.setCornerRadius(Ui.dp(this, 24));
        g.setStroke(Math.max(1, Ui.dp(this, 1)), p.line);
        return g;
    }

    private TextView sectionLabel(String s) {
        TextView tv = Ui.text(this, s, 13, true, p.muted);
        if (Build.VERSION.SDK_INT >= 28) {
            tv.setAccessibilityHeading(true);
        }
        LinearLayout.LayoutParams lp = topLp(26);
        lp.leftMargin = Ui.dp(this, 6);
        lp.bottomMargin = Ui.dp(this, 8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout group() {
        LinearLayout g = new LinearLayout(this);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(cardBg());
        g.setElevation(Ui.dp(this, 2));
        g.setClipToOutline(true);
        return g;
    }

    private View divider() {
        return divider(false);
    }

    /** Indent sejajar teks semua section: 16+42+13=71. */
    private View divider(boolean compact) {
        View v = new View(this);
        v.setBackgroundColor(p.line);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1)));
        lp.leftMargin = Ui.dp(this, 71);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout rowBase(int iconType, int colorFrom, int colorTo,
                                 String label, String sub) {
        return rowBase(iconType, colorFrom, colorTo, label, sub,
                false, false);
    }

    private LinearLayout rowBase(int iconType, int colorFrom, int colorTo,
                                 String label, String sub, boolean logo) {
        return rowBase(iconType, colorFrom, colorTo, label, sub,
                logo, false);
    }

    // Semua section sama di tengah (mock disetujui Denny
    // 2026-12-29): padding vertikal 11dp — sedikit lebih
    // lega dari ringkas lama (9dp), tidak selonggar lama
    // (13dp); ikon 42dp, teks di tengah kedua ukuran lama.
    // Parameter compact dipertahankan di pemanggil lama
    // tetapi tidak lagi membedakan tampilan.
    private LinearLayout rowBase(int iconType, int colorFrom, int colorTo,
                                 String label, String sub, boolean logo,
                                 boolean compact) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 16),
                Ui.dp(this, 11),
                Ui.dp(this, 16), Ui.dp(this, 11));

        // v1.5.8 (Denny): ikon flat biasa seperti mockup /
        // ikon kualitas audio, bukan emoji 3D; glyph putih
        // di tile gradasi warna aksen yang sama.
        FrameLayout iconBox = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{darken(colorFrom), darken(colorTo)});
        bg.setCornerRadius(Ui.dp(this, 13));
        iconBox.setBackground(bg);
        if (logo) {
            // Garis logo persis ikon aplikasi (11 garis
            // Ui.WaveBeatLogoView); latar tile gradasi baris
            // tidak diubah.
            iconBox.addView(new Ui.WaveBeatLogoView(this),
                    Ui.centered(Ui.dp(this, 32),
                            Ui.dp(this, 22)));
        } else {
            Ui.IconView icon = new Ui.IconView(this, iconType);
            icon.setIconColor(0xFFFFFFFF);
            icon.setStrokeUnits(2.2f);
            iconBox.addView(icon, Ui.centered(
                    Ui.dp(this, 25),
                    Ui.dp(this, 25)));
        }
        int iconSize = 42;
        row.addView(iconBox, new LinearLayout.LayoutParams(
                Ui.dp(this, iconSize), Ui.dp(this, iconSize)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 13);
        // Judul + subjudul membungkus (tidak terpotong
        // "…") di semua bahasa; nilai kanan dibatasi
        // lebarnya di valueRowTail supaya tidak menekan.
        TextView labelTv = Ui.text(this, titleCaseWords(label),
                16.5f, false, p.text);
        labelTv.setMaxLines(2);
        labelTv.setEllipsize(null);
        meta.addView(labelTv);
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub,
                    13f, false, p.muted);
            s.setMaxLines(3);
            s.setEllipsize(null);
            s.setTag("rowSubtitle");
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = Ui.dp(this, 2);
            meta.addView(s, sLp);
        }
        row.addView(meta, metaLp);
        // Ripple seluruh baris Pengaturan (mock #3):
        // persegi mengikuti baris di dalam kartu grup,
        // sudut luar terpotong outline grup (radius 24,
        // clipToOutline). Baris tanpa klik tidak pernah
        // pressed, jadi tampilannya tidak berubah.
        Ui.ripple(row, 0, dark);
        row.setContentDescription(label
                + (sub == null || sub.isEmpty()
                        ? "" : ", " + sub));
        return row;
    }

    /** Gelapkan warna tile sedikit supaya glyph putih
     *  terbaca (kontras), hue tetap. */
    private static int darken(int color) {
        int r = (int) (Color.red(color) * 0.82f);
        int g = (int) (Color.green(color) * 0.82f);
        int b = (int) (Color.blue(color) * 0.82f);
        return Color.rgb(r, g, b);
    }

    private interface BoolFn { void run(boolean on); }

    /** Switch berwarna (ON merah-pink seperti mockup). */
    private Switch coloredSwitch(boolean on, BoolFn fn) {
        Switch sw = new Switch(this);
        try {
            // Keadaan mati lebih kelihatan (Denny): track
            // mati lebih gelap/tegas, ukuran baris sama.
            sw.setThumbTintList(new android.content.res.ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{0xFFFFFFFF,
                            dark ? 0xFFE5E5EA : 0xFFFFFFFF}));
            sw.setTrackTintList(new android.content.res.ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{0xFFF43F5E,
                            dark ? 0xFF636366 : 0xFF8E8E93}));
        } catch (Throwable ignored) {}
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, checked) -> fn.run(checked));
        return sw;
    }

    private View switchRow(int iconType, int colorFrom, int colorTo,
                           String label, String sub, boolean on, BoolFn fn) {
        return switchRow(iconType, colorFrom, colorTo, label, sub,
                on, fn, false);
    }

    private View switchRowCompact(int iconType, int colorFrom,
                                  int colorTo, String label,
                                  String sub, boolean on, BoolFn fn) {
        return switchRow(iconType, colorFrom, colorTo, label, sub,
                on, fn, true);
    }

    private View switchRow(int iconType, int colorFrom, int colorTo,
                           String label, String sub, boolean on,
                           BoolFn fn, boolean compact) {
        LinearLayout row = rowBase(iconType, colorFrom, colorTo,
                label, sub, false, compact);
        Switch sw = coloredSwitch(on, fn);
        sw.setContentDescription(label);
        row.addView(sw);
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        return row;
    }

    private View valueRow(int iconType, int colorFrom, int colorTo,
                          String label, String sub, String value, Runnable fn) {
        return valueRowTail(
                rowBase(iconType, colorFrom, colorTo, label, sub),
                value, fn, false);
    }

    private View valueRowCompact(int iconType, int colorFrom,
                                 int colorTo, String label,
                                 String sub, String value,
                                 Runnable fn) {
        return valueRowTail(rowBase(iconType, colorFrom, colorTo,
                label, sub, false, true), value, fn, true);
    }

    /** Baris nilai dengan garis logo WaveBeat di tile-nya. */
    private View logoValueRow(int colorFrom, int colorTo,
                              String label, String sub, String value,
                              Runnable fn) {
        return valueRowTail(
                rowBase(0, colorFrom, colorTo, label, sub, true),
                value, fn, false);
    }

    private View logoValueRowCompact(int colorFrom, int colorTo,
                                     String label, String sub,
                                     String value, Runnable fn) {
        return valueRowTail(rowBase(0, colorFrom, colorTo, label,
                sub, true, true), value, fn, true);
    }

    private View valueRowTail(LinearLayout row, String value,
                              Runnable fn, boolean compact) {
        if (value != null && !value.isEmpty()) {
            TextView v = Ui.text(this, value,
                    14.5f, false,
                    t("Hapus", "Clear").equals(value) ? Ui.ACCENT : p.muted);
            // Nilai panjang (mis. "Ikuti bahasa aplikasi",
            // "Otomatis dari lokasi (Indonesia)") membungkus
            // maks 2 baris di semua section, tidak terpotong.
            v.setMaxLines(2);
            v.setEllipsize(null);
            v.setTag("rowValue");
            v.setGravity(Gravity.END);
            v.setMaxWidth(Ui.dp(this, 125));
            LinearLayout.LayoutParams vLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            vLp.leftMargin = Ui.dp(this, 8);
            v.setLayoutParams(vLp);
            row.addView(v);
        }
        TextView chev = Ui.text(this, " \u203A", 22, false, p.muted);
        chev.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(chev);
        if (value != null && !value.isEmpty()) {
            CharSequence base = row.getContentDescription();
            row.setContentDescription(
                    (base == null ? "" : base + ", ") + value);
        }
        if (fn != null) row.setOnClickListener(v -> fn.run());
        return row;
    }


    /** Warna aksen: warna persis kode lama, urutan sama. */
    private static final int[] ACCENT_COLORS = {
            0xFFFA2D55, 0xFF8B5CF6, 0xFF3B82F6,
            0xFF22C55E, 0xFFF97316, 0xFFEC4899};

    private String[] accentLabels() {
        return new String[]{
                t("Merah muda", "Pink"), t("Ungu", "Purple"),
                t("Biru", "Blue"), t("Hijau", "Green"),
                t("Oranye", "Orange"), t("Pink terang", "Bright pink")};
    }

    private int accentSelected() {
        int sel = prefs.getInt("accent", 0);
        return sel < 0 || sel >= ACCENT_COLORS.length ? 0 : sel;
    }

    /** Baris Warna aksen: nama warna saja (Denny), tanpa
     *  lingkaran warna; lingkaran hanya di popup-nya. */
    private View accentRowCompact(int iconType, int colorFrom,
                                  int colorTo, String label,
                                  String sub, String value,
                                  Runnable fn) {
        return valueRowCompact(iconType, colorFrom, colorTo,
                label, sub, accentLabels()[accentSelected()], fn);
    }

    // Nilai/subjudul baris yang dihitung di latar belakang
    // (pindai cache/unduhan tidak di thread utama).
    private interface TextSupplier { String get(); }

    private TextView findTagged(View root, String tag) {
        if (tag.equals(root.getTag())
                && root instanceof TextView) {
            return (TextView) root;
        }
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                TextView found = findTagged(g.getChildAt(i), tag);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void asyncRowValue(View row, TextSupplier supplier) {
        TextView target = findTagged(row, "rowValue");
        if (target == null) return;
        Ui.io(() -> {
            String text;
            try { text = supplier.get(); }
            catch (Throwable t) { text = ""; }
            final String done = text;
            Ui.main(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    target.setText(done);
                }
            });
        });
    }

    private void asyncRowSubtitle(View row, TextSupplier supplier) {
        TextView target = findTagged(row, "rowSubtitle");
        if (target == null) return;
        Ui.io(() -> {
            String text;
            try { text = supplier.get(); }
            catch (Throwable t) { text = ""; }
            final String done = text;
            Ui.main(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    target.setText(done);
                }
            });
        });
    }

    // ---- pickers ------------------------------------------------------------

    // v1.6.6: semua popup frosted transparan melayang tengah.
    private android.app.Dialog frostedPanel(LinearLayout panel) {
        activeDialog = SongMenu.showPopup(this, 0, panel, true);
        return activeDialog;
    }

    /** Gulir popup ke baris terpilih saat dibuka. */
    private void scrollPopupTo(android.app.Dialog dlg,
                               LinearLayout panel, int childIndex) {
        if (dlg == null || childIndex < 0
                || childIndex >= panel.getChildCount()) return;
        View row = panel.getChildAt(childIndex);
        panel.post(() -> {
            View parent = panel.getParent() instanceof View
                    ? (View) panel.getParent() : null;
            if (parent instanceof ScrollView) {
                ((ScrollView) parent).scrollTo(0,
                        Math.max(0, row.getTop() - Ui.dp(this, 48)));
            }
        });
    }

    private TextView popupTitle(String title) {
        TextView tv = Ui.text(this, titleCaseWords(title), 18, true, p.text);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dp(this, 16), Ui.dp(this, 16),
                Ui.dp(this, 16), Ui.dp(this, 8));
        return tv;
    }

    private void pick(String title, String[] labels, int checked,
                      java.util.function.IntConsumer fn) {
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(title));
        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        for (int i = 0; i < labels.length; i++) {
            final int which = i;
            if (i > 0) panel.addView(SongMenu.divider(this, p));
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
                    Ui.dp(this, 16), Ui.dp(this, 14));
            TextView tv = Ui.text(this, labels[i], 16.5f,
                    i == checked, p.text);
            row.addView(tv, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (i == checked) {
                GradientDrawable selBg = new GradientDrawable();
                selBg.setColor(dark ? 0x33FA2D55 : 0xFFFFF1F2);
                selBg.setCornerRadius(Ui.dp(this, 14));
                row.setBackground(selBg);
            }
            row.setContentDescription(labels[i]);
            row.setSelected(i == checked);
            if (Build.VERSION.SDK_INT >= 30) {
                row.setStateDescription(i == checked
                        ? t("Terpilih", "Selected")
                        : t("Tidak terpilih", "Not selected"));
            }
            row.setFocusable(true);
            Ui.ripple(row, 18, dark);
            row.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                // Pilihan sama: tidak menerapkan ulang
                // (tidak hapus cache/izin/timer/recreate).
                if (which != checked) fn.accept(which);
            });
            panel.addView(row);
        }
        dlg[0] = frostedPanel(panel);
        // Panel: judul + (divider+row)*; baris terpilih
        // kira-kira indeks 1 + checked*2.
        if (checked > 0) {
            scrollPopupTo(dlg[0], panel, 1 + checked * 2);
        }
    }

    private void pickLanguage() {
        pick(t("Bahasa aplikasi", "App language"),
                Lang.NAMES, Lang.indexOf(langCode), which -> {
                    prefs.edit().putString("language",
                            Lang.CODES[which]).apply();
                    recreate();
                });
    }

    /**
     * Popup Warna aksen persis mock: lingkaran warna 3x2 +
     * label, terpilih ber-ring warna itu +
     * label tebal, pratinjau kecil (tombol putar + bar) di
     * bawah. Latar frosted sama popup Kualitas audio
     * (SongMenu.newPanel + frostedPanel). Warna/urutan/pref
     * "accent" persis kode lama.
     */
    private void pickAccent() {
        final String[] labels = accentLabels();
        final int selected = accentSelected();
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Warna aksen", "Accent colour")));
        final android.app.Dialog[] dlg = new android.app.Dialog[1];

        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, r == 0 ? 10 : 4),
                    Ui.dp(this, 10), Ui.dp(this, 6));
            for (int c = 0; c < 3; c++) {
                final int which = r * 3 + c;
                final boolean sel = which == selected;
                LinearLayout cell = new LinearLayout(this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setContentDescription(labels[which]);
                cell.setSelected(sel);
                cell.setFocusable(true);
                if (Build.VERSION.SDK_INT >= 30) {
                    cell.setStateDescription(sel
                            ? t("Terpilih", "Selected")
                            : t("Tidak terpilih",
                                    "Not selected"));
                }

                // Ring luar (hanya terpilih) + lingkaran warna.
                FrameLayout ring = new FrameLayout(this);
                GradientDrawable ringBg = new GradientDrawable();
                ringBg.setShape(GradientDrawable.OVAL);
                ringBg.setColor(Color.TRANSPARENT);
                if (sel) {
                    ringBg.setStroke(Ui.dp(this, 3),
                            ACCENT_COLORS[which]);
                }
                ring.setBackground(ringBg);
                View circle = new View(this);
                GradientDrawable circleBg = new GradientDrawable();
                circleBg.setShape(GradientDrawable.OVAL);
                circleBg.setColor(ACCENT_COLORS[which]);
                circle.setBackground(circleBg);
                ring.addView(circle, Ui.centered(
                        Ui.dp(this, 68), Ui.dp(this, 68)));
                cell.addView(ring, new LinearLayout.LayoutParams(
                        Ui.dp(this, 78), Ui.dp(this, 78)));

                TextView label = Ui.oneLine(Ui.text(this, labels[which],
                        15, sel, p.text));
                label.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams labelLp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                labelLp.topMargin = Ui.dp(this, 7);
                cell.addView(label, labelLp);
                Ui.ripple(cell, 18, dark);
                cell.setOnClickListener(v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    if (which == selected) return;
                    prefs.edit().putInt("accent", which).apply();
                    Ui.refreshAccent(this);
                    toast(t("Warna aksen disimpan",
                            "Accent colour saved"));
                    recreate();
                });
                row.addView(cell, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            panel.addView(row);
        }

        // Pratinjau kecil: tombol putar + bar warna terpilih.
        View div = SongMenu.divider(this, p);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1)));
        divLp.leftMargin = Ui.dp(this, 16);
        divLp.rightMargin = Ui.dp(this, 16);
        divLp.topMargin = Ui.dp(this, 8);
        div.setLayoutParams(divLp);
        panel.addView(div);

        final int accent = ACCENT_COLORS[selected];
        LinearLayout preview = new LinearLayout(this);
        preview.setOrientation(LinearLayout.HORIZONTAL);
        preview.setGravity(Gravity.CENTER_VERTICAL);
        preview.setPadding(Ui.dp(this, 16), Ui.dp(this, 14),
                Ui.dp(this, 16), Ui.dp(this, 16));
        FrameLayout play = new FrameLayout(this);
        GradientDrawable playBg = new GradientDrawable();
        playBg.setShape(GradientDrawable.OVAL);
        playBg.setColor(accent);
        play.setBackground(playBg);
        Ui.IconView playIcon = new Ui.IconView(this, Ui.IconView.PLAY);
        playIcon.setIconColor(0xFFFFFFFF);
        playIcon.setFilled(true);
        play.addView(playIcon, Ui.centered(
                Ui.dp(this, 16), Ui.dp(this, 16)));
        preview.addView(play, new LinearLayout.LayoutParams(
                Ui.dp(this, 38), Ui.dp(this, 38)));

        LinearLayout barCol = new LinearLayout(this);
        barCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams barColLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        barColLp.leftMargin = Ui.dp(this, 14);
        final int trackColor = dark ? 0xFF3A3A3C : 0xFF111111;
        View bar = new View(this) {
            @Override
            protected void onDraw(android.graphics.Canvas canvas) {
                super.onDraw(canvas);
                float w = getWidth(), h = getHeight();
                if (w <= 0 || h <= 0) return;
                android.graphics.Paint paint =
                        new android.graphics.Paint(
                                android.graphics.Paint.ANTI_ALIAS_FLAG);
                paint.setColor(trackColor);
                canvas.drawRoundRect(new android.graphics.RectF(
                        0, 0, w, h), h / 2f, h / 2f, paint);
                paint.setColor(accent);
                canvas.drawRoundRect(new android.graphics.RectF(
                        0, 0, w * 0.45f, h), h / 2f, h / 2f, paint);
            }
        };
        barCol.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 6)));
        TextView previewLabel = Ui.text(this,
                t("Pratinjau warna aksen", "Accent colour preview"),
                13, false, p.muted);
        LinearLayout.LayoutParams previewLabelLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        previewLabelLp.topMargin = Ui.dp(this, 7);
        barCol.addView(previewLabel, previewLabelLp);
        preview.addView(barCol, barColLp);
        panel.addView(preview);

        dlg[0] = frostedPanel(panel);
    }

    private String qualityLabel() {
        switch (prefs.getString("quality", "high")) {
            case "low": return t("Rendah", "Low");
            case "medium": return t("Sedang", "Medium");
            default: return t("Tinggi", "High");
        }
    }

    private void pickQuality() {
        String[] labels = {t("Rendah (hemat data)", "Low (data saver)"),
                t("Sedang", "Medium"), t("Tinggi", "High")};
        String q = prefs.getString("quality", "high");
        int checked = "low".equals(q) ? 0 : "medium".equals(q) ? 1 : 2;
        pick(t("Kualitas audio", "Audio quality"), labels, checked, which -> {
            prefs.edit().putString("quality",
                    which == 0 ? "low" : which == 1 ? "medium" : "high")
                    .apply();
            recreate();
        });
    }

    private String secondsLabel(int sec) {
        return sec + " " + t("detik",
                sec == 1 ? "second" : "seconds");
    }

    private String crossfadeLabel() {
        int sec = AudioFx.crossfadeSec(this);
        return sec <= 0 ? t("Mati", "Off") : secondsLabel(sec);
    }

    private void pickCrossfade() {
        // Nilai ganjil hasil restore (0-12) tetap tampil
        // sebagai pilihan, tidak ditandai Mati.
        java.util.List<Integer> opts = new java.util.ArrayList<>(
                java.util.Arrays.asList(0, 2, 4, 6, 8, 10));
        int cur = AudioFx.crossfadeSec(this);
        if (!opts.contains(cur)) {
            opts.add(cur);
            java.util.Collections.sort(opts);
        }
        final int[] options = new int[opts.size()];
        for (int i = 0; i < opts.size(); i++) {
            options[i] = opts.get(i);
        }
        String[] labels = new String[options.length];
        int checked = 0;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i] == 0
                    ? t("Mati", "Off") : secondsLabel(options[i]);
            if (options[i] == cur) checked = i;
        }
        pick(t("Crossfade", "Crossfade"), labels, checked, which -> {
            prefs.edit()
                    .putInt(AudioFx.KEY_CROSSFADE_SEC, options[which])
                    .apply();
            recreate();
        });
    }

    private String cacheLimitLabel() {
        int mb = AudioFx.cacheLimitMb(this);
        if (mb <= 0) return t("Otomatis", "Automatic");
        return mb >= 1024 ? (mb / 1024) + " GB" : mb + " MB";
    }

    private void pickCacheLimit() {
        final int[] options = {0, 100, 250, 500, 1024};
        String[] labels = {
                t("Otomatis (12 lagu terbaru)",
                        "Automatic (12 newest songs)"),
                "100 MB", "250 MB", "500 MB", "1 GB"};
        int checked = 0;
        for (int i = 0; i < options.length; i++) {
            if (options[i] == AudioFx.cacheLimitMb(this)) checked = i;
        }
        pick(t("Batas cache", "Cache limit"), labels, checked, which -> {
            prefs.edit()
                    .putInt(AudioFx.KEY_CACHE_LIMIT_MB, options[which])
                    .apply();
            // Tegakkan sekarang juga, bukan menunggu lagu
            // berikut selesai di-cache.
            Ui.io(() -> {
                int deleted = Downloads.trimSongCache(
                        SettingsActivity.this, null, null);
                Ui.main(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (deleted > 0) {
                        toast(t("Cache dipangkas sesuai batas",
                                "Cache trimmed to the limit"));
                    }
                    safeRecreate();
                });
            });
        });
    }

    private static final String[] LYRIC_SOURCES = {
            "Otomatis", "lrc.red", "Better Lyrics", "LRCLIB",
            "LyricsPlus", "UNISON", "Musixmatch", "Genius",
            "YouTube Music"};

    /** Nilai tersimpan kanonis (tidak bergantung bahasa
     *  UI); label lama bahasa lain tetap dikenali. */
    private String lyricSourceCanonical() {
        String cur = prefs.getString("lyricSource", "Otomatis");
        if (NativeData.isAutomaticLabel(cur)) return "Otomatis";
        for (String src : LYRIC_SOURCES) {
            if (src.equals(cur)) return cur;
        }
        return "Otomatis";
    }

    private String lyricSourceLabel() {
        String cur = lyricSourceCanonical();
        return "Otomatis".equals(cur)
                ? t("Otomatis", "Automatic") : cur;
    }

    private void pickLyricSource() {
        String[] labels = {t("Otomatis", "Automatic"), "lrc.red",
                "Better Lyrics", "LRCLIB", "LyricsPlus", "UNISON",
                "Musixmatch", "Genius", "YouTube Music"};
        String cur = lyricSourceCanonical();
        int checked = 0;
        for (int i = 0; i < LYRIC_SOURCES.length; i++) {
            if (LYRIC_SOURCES[i].equals(cur)) checked = i;
        }
        pick(t("Sumber lirik utama", "Main lyrics source"), labels, checked,
                which -> {
                    prefs.edit().putString("lyricSource",
                            LYRIC_SOURCES[which]).apply();
                    recreate();
                });
    }

    private String lyricSizeLabel() {
        switch (prefs.getString("lyricSize", "medium")) {
            case "small": return t("Kecil", "Small");
            case "large": return t("Besar", "Large");
            default: return t("Sedang", "Medium");
        }
    }

    /**
     * Ukuran lirik: ketuk baris langsung menampilkan PREVIEW
     * (Denny) -- contoh baris lirik pada skala persis pemutar
     * (26sp x 0,85/1/1,15, baris aktif tebal, baris berikut
     * redup) yang berubah seketika saat pilihan diketuk,
     * bukan daftar pilihan buta. Ikon flat standar saja.
     */
    private void pickLyricSize() {
        final String[] keys = {"small", "medium", "large"};
        final String[] labels = {t("Kecil", "Small"),
                t("Sedang", "Medium"), t("Besar", "Large")};
        final float[] scales = {0.85f, 1f, 1.15f};
        String cur = prefs.getString("lyricSize", "medium");
        final int[] selected = {"small".equals(cur) ? 0
                : "large".equals(cur) ? 2 : 1};

        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Ukuran lirik", "Lyrics size")));

        // Kartu preview sederhana: latar netral, teks lirik
        // contoh tiga baris seperti di pemutar.
        LinearLayout preview = new LinearLayout(this);
        preview.setOrientation(LinearLayout.VERTICAL);
        preview.setGravity(Gravity.CENTER_VERTICAL);
        preview.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 18));
        GradientDrawable previewBg = new GradientDrawable();
        previewBg.setColor(dark ? p.surface2 : 0xFFF5F5F7);
        previewBg.setCornerRadius(Ui.dp(this, 20));
        preview.setBackground(previewBg);
        final TextView linePrev = Ui.text(this,
                t("Baris lirik sebelumnya", "Previous lyric line"),
                26 * scales[selected[0]] * 0.72f, true, p.muted);
        final TextView lineActive = Ui.text(this,
                t("Ini contoh lirik lagu", "This is a lyric preview"),
                26 * scales[selected[0]], true, p.text);
        // Preview memakai font lirik terpilih seperti
        // halaman lirik sebenarnya.
        linePrev.setTypeface(lyricTypeface(lyricFont(), true));
        lineActive.setTypeface(lyricTypeface(lyricFont(), true));
        final TextView lineNext = Ui.text(this,
                t("Baris lirik berikutnya", "Next lyric line"),
                26 * scales[selected[0]] * 0.72f, true, p.muted);
        lineNext.setTypeface(lyricTypeface(lyricFont(), true));
        preview.addView(linePrev);
        LinearLayout.LayoutParams activeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        activeLp.topMargin = Ui.dp(this, 8);
        activeLp.bottomMargin = Ui.dp(this, 8);
        preview.addView(lineActive, activeLp);
        preview.addView(lineNext);
        LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        previewLp.leftMargin = Ui.dp(this, 8);
        previewLp.rightMargin = Ui.dp(this, 8);
        panel.addView(preview, previewLp);

        // Pilihan Kecil/Sedang/Besar: chip flat, terpilih
        // terisi warna teks (monokrom), preview ikut berubah.
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(Ui.dp(this, 8), Ui.dp(this, 14),
                Ui.dp(this, 8), Ui.dp(this, 4));
        final TextView[] chipViews = new TextView[keys.length];
        for (int i = 0; i < keys.length; i++) {
            final int which = i;
            TextView chip = Ui.text(this, labels[i], 15,
                    i == selected[0], p.text);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, Ui.dp(this, 11), 0, Ui.dp(this, 11));
            chip.setContentDescription(labels[i]);
            chip.setSelected(i == selected[0]);
            chip.setFocusable(true);
            Ui.ripple(chip, 999, dark);
            chip.setOnClickListener(v -> {
                if (selected[0] == which) return;
                selected[0] = which;
                prefs.edit().putString("lyricSize", keys[which])
                        .apply();
                float scale = scales[which];
                lineActive.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        26 * scale);
                linePrev.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        26 * scale * 0.72f);
                lineNext.setTextSize(
                        android.util.TypedValue.COMPLEX_UNIT_SP,
                        26 * scale * 0.72f);
                for (int j = 0; j < chipViews.length; j++) {
                    styleMonoChip(chipViews[j], j == which);
                    chipViews[j].setSelected(j == which);
                    if (Build.VERSION.SDK_INT >= 30) {
                        chipViews[j].setStateDescription(
                                j == which
                                        ? t("Terpilih", "Selected")
                                        : t("Tidak terpilih",
                                                "Not selected"));
                    }
                }
            });
            chipViews[i] = chip;
            styleMonoChip(chip, i == selected[0]);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) chipLp.leftMargin = Ui.dp(this, 8);
            chips.addView(chip, chipLp);
        }
        panel.addView(chips);

        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        TextView done = Ui.text(this, t("Selesai", "Done"),
                16, true, p.text);
        done.setGravity(Gravity.CENTER);
        done.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        Ui.ripple(done, 999, dark);
        done.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
        });
        panel.addView(done);
        dlg[0] = frostedPanel(panel);
        // Label baris segar walau dialog ditutup tanpa
        // "Selesai" (ketuk luar/Back).
        if (dlg[0] != null) {
            dlg[0].setOnDismissListener(d -> safeRecreate());
        }
    }

    /** Chip pilihan monokrom: terpilih terisi hitam/putih. */
    private void styleMonoChip(TextView chip, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(this, 999));
        if (selected) {
            bg.setColor(dark ? 0xFFF5F5F7 : 0xFF111111);
            chip.setTextColor(dark ? 0xFF111111 : 0xFFFFFFFF);
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(Math.max(1, Ui.dp(this, 1)),
                    dark ? 0xFF3A3A3C : 0xFFD1D1D6);
            chip.setTextColor(p.text);
        }
        chip.setBackground(bg);
    }

    // ---- font lirik ---------------------------------------------------------

    /** 12 font lirik persis mock; nilai pref "lyric_font"
     *  adalah nama font ini (prefs wavebeat_settings yang
     *  sama dengan lyricSource/lyricSize). File di
     *  assets/fonts/<NamaTanpaSpasi>-Regular.ttf dan
     *  -Bold.ttf (Pacifico hanya Regular), .b64 di
     *  assets-src/ pola Plus Jakarta Sans. */
    private static final String[] LYRIC_FONTS = {
            "Plus Jakarta Sans", "Poppins", "Inter", "Montserrat",
            "Nunito", "Quicksand", "Oswald", "Lora",
            "Playfair Display", "Caveat", "Pacifico",
            "JetBrains Mono"};

    private String lyricFont() {
        String cur = prefs.getString("lyric_font", LYRIC_FONTS[0]);
        for (String f : LYRIC_FONTS) if (f.equals(cur)) return cur;
        return LYRIC_FONTS[0];
    }

    private String lyricFontLabel() {
        String cur = lyricFont();
        return LYRIC_FONTS[0].equals(cur)
                ? t("Default", "Default") : cur;
    }

    private static final java.util.HashMap<String, Typeface>
            lyricTypefaces = new java.util.HashMap<>();

    /** Typeface font lirik dari assets/fonts/, seperti
     *  Ui.font memuat Plus Jakarta Sans. */
    private Typeface lyricTypeface(String name, boolean bold) {
        if (LYRIC_FONTS[0].equals(name)) {
            return Ui.font(this, bold ? 700 : 400);
        }
        // Pacifico hanya punya Regular: tebal dibuat sintetis.
        boolean synthBold = bold && "Pacifico".equals(name);
        String file = "fonts/" + name.replace(" ", "")
                + (bold && !synthBold ? "-Bold.ttf" : "-Regular.ttf");
        Typeface tf = lyricTypefaces.get(file);
        if (tf == null) {
            try {
                tf = Typeface.createFromAsset(getAssets(), file);
            } catch (Throwable t) {
                tf = Ui.font(this, bold ? 700 : 400);
            }
            lyricTypefaces.put(file, tf);
        }
        return synthBold ? Typeface.create(tf, Typeface.BOLD) : tf;
    }

    /**
     * Popup Font lirik persis mock: latar transparan frosted
     * sama popup Kualitas audio (SongMenu.newPanel +
     * frostedPanel), nama font dalam font itu sendiri +
     * contoh "Bernyanyi bersama di bawah bintang" di bawahnya,
     * terpilih tebal + centang hijau.
     */
    private void pickLyricFont() {
        final String current = lyricFont();
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Font lirik", "Lyrics font")));
        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        for (int i = 0; i < LYRIC_FONTS.length; i++) {
            final String name = LYRIC_FONTS[i];
            final boolean sel = name.equals(current);
            if (i > 0) panel.addView(SongMenu.divider(this, p));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 16), Ui.dp(this, 9),
                    Ui.dp(this, 16), Ui.dp(this, 9));
            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.VERTICAL);
            TextView nameTv = Ui.oneLine(Ui.text(this,
                    i == 0 ? name + " \u00B7 "
                            + t("Default", "Default") : name,
                    16.5f, true, p.text));
            meta.addView(nameTv);
            TextView sample = Ui.oneLine(Ui.text(this,
                    t("Bernyanyi bersama di bawah bintang",
                            "Singing together under the stars"),
                    14.5f, false, p.muted));
            // Decode TTF di latar belakang, bukan 21 berkas
            // sinkron di thread utama; cache statis bersama.
            final boolean selFinal = sel;
            final int idxFinal = i;
            Ui.io(() -> {
                Typeface nameTf = lyricTypeface(name, true);
                Typeface sampleTf = lyricTypeface(name, false);
                Ui.main(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    nameTv.setTypeface(selFinal && idxFinal == 0
                            ? Ui.font(this, 800)
                            : selFinal
                                    ? Typeface.create(nameTf,
                                            Typeface.BOLD)
                                    : nameTf);
                    sample.setTypeface(sampleTf);
                });
            });
            // Font script naik/turunnya tinggi: jangan sampai
            // kepotong padding font yang dimatikan Ui.text.
            if ("Caveat".equals(name) || "Pacifico".equals(name)) {
                nameTv.setIncludeFontPadding(true);
                sample.setIncludeFontPadding(true);
            }
            LinearLayout.LayoutParams sampleLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            sampleLp.topMargin = Ui.dp(this, 2);
            meta.addView(sample, sampleLp);
            row.addView(meta, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (sel) {
                GradientDrawable selBg = new GradientDrawable();
                selBg.setColor(dark ? 0x33FA2D55 : 0xFFFFF1F2);
                selBg.setCornerRadius(Ui.dp(this, 14));
                row.setBackground(selBg);
            }
            row.setContentDescription(name);
            row.setSelected(sel);
            row.setFocusable(true);
            Ui.ripple(row, 18, dark);
            if (Build.VERSION.SDK_INT >= 30) {
                row.setStateDescription(sel
                        ? t("Terpilih", "Selected")
                        : t("Tidak terpilih", "Not selected"));
            }
            row.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                if (name.equals(current)) return;
                prefs.edit().putString("lyric_font", name).apply();
                recreate();
            });
            panel.addView(row);
        }
        dlg[0] = frostedPanel(panel);
        int selIdx = 0;
        for (int i = 0; i < LYRIC_FONTS.length; i++) {
            if (LYRIC_FONTS[i].equals(current)) selIdx = i;
        }
        if (selIdx > 0) {
            scrollPopupTo(dlg[0], panel, 1 + selIdx * 2);
        }
    }

    /**
     * Halaman Ikon aplikasi (Denny, 2026-12-28) persis mock
     * yang disetujui: header kembali + judul/subjudul kiri,
     * kartu Style / Background berwarna / Simple polos /
     * Musim, ikon 3 kolom, pilihan aktif berborder pink dan
     * label tebal. Ketuk ikon mengganti ikon launcher
     * (activity-alias, lihat AppIcons).
     */
    private void showAppIconsPage() {
        page = PAGE_APP_ICONS;
        diagrams.clear();
        LinearLayout col = pageRoot();

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        // Tanpa tombol kembali (Denny, 2027-01-02).
        LinearLayout headMeta = new LinearLayout(this);
        headMeta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams headMetaLp =
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        headMetaLp.leftMargin = 0;
        headMeta.addView(Ui.oneLine(Ui.text(this,
                titleCaseWords(t("Ikon aplikasi", "App icon")), 24, true, p.text)));
        headMeta.addView(Ui.oneLine(Ui.text(this,
                t("Pengaturan", "Settings"), 14, false, p.muted)));
        headMeta.setTag(Ui.STICKY_SCROLL_AWAY_TAG);
        head.addView(headMeta, headMetaLp);
        col.addView(head);
        Ui.stickyHeaderButtons(head);

        String current = AppIcons.currentKey(this);
        boolean first = true;
        for (AppIcons.Section section : AppIcons.SECTIONS) {
            LinearLayout card = group();
            LinearLayout inner = new LinearLayout(this);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setPadding(Ui.dp(this, 18), Ui.dp(this, 18),
                    Ui.dp(this, 18), Ui.dp(this, 18));
            card.addView(inner);
            inner.addView(Ui.text(this, t(section.title, section.title),
                    21, true, p.text));
            TextView sub = Ui.text(this,
                    t(section.subtitleId, section.subtitleEn),
                    13.5f, false, p.muted);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = Ui.dp(this, 2);
            inner.addView(sub, subLp);

            int iconCols = getResources().getDisplayMetrics()
                    .widthPixels >= Ui.dp(this, 840) ? 5
                    : getResources().getDisplayMetrics()
                            .widthPixels >= Ui.dp(this, 600)
                            ? 4 : 3;
            for (int i = 0; i < section.options.length;
                    i += iconCols) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rowLp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.topMargin = Ui.dp(this, i == 0 ? 14 : 16);
                for (int j = 0; j < iconCols; j++) {
                    int idx = i + j;
                    View cell = idx < section.options.length
                            ? appIconCell(section.options[idx],
                                    section.options[idx].key
                                            .equals(current))
                            : new View(this);
                    LinearLayout.LayoutParams cellLp =
                            new LinearLayout.LayoutParams(0,
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    1f);
                    if (j > 0) cellLp.leftMargin = Ui.dp(this, 14);
                    row.addView(cell, cellLp);
                }
                inner.addView(row, rowLp);
            }
            col.addView(card, topLp(first ? 18 : 16));
            first = false;
        }
    }

    /** Satu sel ikon persis mock: garis opsi (outline
     *  membulat) mengelilingi ikon + label, ikon dikecilkan
     *  supaya garisnya kelihatan; aktif pink tebal + label
     *  tebal, tidak aktif garis tipis + label redup. */
    private static final java.util.HashMap<Integer,
            android.graphics.Bitmap> iconBitmapCache =
            new java.util.HashMap<>();

    private View appIconCell(AppIcons.Option option, boolean selected) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setContentDescription(t(option.label, option.label));
        cell.setSelected(selected);
        cell.setFocusable(true);
        if (Build.VERSION.SDK_INT >= 30) {
            cell.setStateDescription(selected
                    ? t("Terpilih", "Selected")
                    : t("Tidak terpilih", "Not selected"));
        }
        cell.setPadding(Ui.dp(this, 6), Ui.dp(this, 12),
                Ui.dp(this, 6), Ui.dp(this, 10));
        Ui.ripple(cell, 18, dark);
        GradientDrawable outline = new GradientDrawable();
        outline.setColor(Color.TRANSPARENT);
        outline.setCornerRadius(Ui.dp(this, 18));
        outline.setStroke(Ui.dp(this, selected ? 3 : 1),
                selected ? 0xFFEC4899 : p.line);
        cell.setBackground(outline);

        // Ikon persegi mengikuti lebar kolom dikurangi
        // inset sel, jadi outline selalu kelihatan di layar
        // berapa pun (sebelumnya ikon tetap 88dp memenuhi/
        // melebihi kolom dan garisnya tertutup).
        FrameLayout frame = new FrameLayout(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int w = android.view.View.MeasureSpec
                        .getSize(widthSpec);
                super.onMeasure(widthSpec,
                        android.view.View.MeasureSpec.makeMeasureSpec(
                                w, android.view.View.MeasureSpec
                                        .EXACTLY));
            }
        };
        android.widget.ImageView img =
                new android.widget.ImageView(this);
        img.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
        // Decode PNG di latar belakang (39 ikon tidak
        // sinkron di thread utama), cache bersama.
        android.graphics.Bitmap cached =
                iconBitmapCache.get(option.iconRes);
        if (cached != null) {
            img.setImageBitmap(cached);
        } else {
            Ui.io(() -> {
                try {
                    android.graphics.BitmapFactory.Options o =
                            new android.graphics
                                    .BitmapFactory.Options();
                    o.inSampleSize = 2;
                    android.graphics.Bitmap bmp =
                            android.graphics.BitmapFactory
                                    .decodeResource(
                                            getResources(),
                                            option.iconRes, o);
                    if (bmp != null) {
                        iconBitmapCache.put(option.iconRes, bmp);
                        Ui.main(() -> {
                            if (!isFinishing()
                                    && !isDestroyed()) {
                                img.setImageBitmap(bmp);
                            }
                        });
                    }
                } catch (Throwable ignored) {}
            });
        }
        frame.addView(img, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams frameLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        frameLp.leftMargin = Ui.dp(this, 9);
        frameLp.rightMargin = Ui.dp(this, 9);
        cell.addView(frame, frameLp);

        TextView label = Ui.oneLine(Ui.text(this,
                t(option.label, option.label),
                13, selected, selected ? p.text : p.muted));
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = Ui.dp(this, 8);
        cell.addView(label, labelLp);

        cell.setOnClickListener(v -> {
            if (option.key.equals(AppIcons.currentKey(this))) {
                toast(t("Ikon ini sudah dipakai",
                        "This icon is already in use"));
                return;
            }
            if (AppIcons.apply(this, option)) {
                toast(t("Ikon aplikasi diganti: ",
                        "App icon changed: ")
                        + t(option.label, option.label) + ". "
                        + t("Ikon di layar utama bisa butuh "
                                        + "beberapa saat untuk berubah",
                                "The home-screen icon may take "
                                        + "a moment to change"));
                showAppIconsPage();
            } else {
                toast(t("Ikon aplikasi gagal diganti",
                        "Could not change the app icon"));
            }
        });
        return cell;
    }

    // ---- sub-halaman subset B: Equalizer + Unduhan offline ------------------
    // Sederhana, ikon flat standar (Ui.IconView), tanpa 3D/
    // emoji. Equalizer monokrom penuh (hitam/putih/abu);
    // satu-satunya warna adalah switch ON merah-pink.

    /** Kerangka sub-halaman: header kembali + judul tengah. */
    private LinearLayout subPage(String title) {
        diagrams.clear();
        LinearLayout col = pageRoot();

        // Tanpa tombol kembali (Denny, 2027-01-02):
        // judul tengah langsung, kembali pakai sistem.
        TextView titleTv = Ui.text(this, titleCaseWords(title), 25, true, p.text);
        titleTv.setGravity(Gravity.CENTER);
        col.addView(titleTv, topLp(6));
        return col;
    }

    // Halaman Equalizer seperti foto/mock Denny (2026-12-28):
    // master Mati/Aktif, EQ 9-band, lalu section bawah Efek
    // suara, Tempo & nada, Peningkat stereo, Reverb, Audio 8D.
    // Dinyalakan -> section terbuka dengan animasi. Master
    // mati -> semua buram, hanya Tempo & nada tetap aktif.
    private void showEqualizerPage() {
        page = PAGE_EQUALIZER;
        PlayerService.refreshAudioFx();
        final int[] bands = AudioFx.eq9Bands(this);
        final boolean[] enabled = {AudioFx.eqEnabled(this)};
        final String[] preset = {AudioFx.eq9Preset(this)};

        diagrams.clear();
        fxRowRefreshers.clear();
        LinearLayout col = pageRoot();
        // Tanpa tombol kembali (Denny, 2027-01-02).
        TextView pageTitle = Ui.text(this,
                t("Equalizer", "Equalizer"), 32, true, p.text);
        pageTitle.setIncludeFontPadding(true);
        pageTitle.setPadding(0, Ui.dp(this,4), 0, Ui.dp(this,2));
        col.addView(pageTitle, topLp(6));
        TextView eqSub = Ui.text(this,
                t("Bass, vokal, treble, dan efek suara.",
                  "Bass, vocals, treble, and sound effects."),
                14.5f, false, p.muted);
        eqSub.setIncludeFontPadding(true);
        col.addView(eqSub, topLp(2));
        // Hero Equalizer ungu gelap seperti mock: bar
        // warna-warni di tengah, nama + pill keadaan.
        FrameLayout eqHero = new FrameLayout(this);
        GradientDrawable eqHeroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF2E1065, 0xFF6D28D9});
        eqHeroBg.setCornerRadius(Ui.dp(this,28));
        eqHero.setBackground(eqHeroBg); eqHero.setClipToOutline(true);
        eqHero.addView(new HeroDecorView(), Ui.matchParent());
        LinearLayout eqHeroCol = new LinearLayout(this);
        eqHeroCol.setOrientation(LinearLayout.VERTICAL);
        eqHeroCol.setGravity(Gravity.CENTER_HORIZONTAL);
        eqHeroCol.setPadding(Ui.dp(this,22), Ui.dp(this,24), Ui.dp(this,22), Ui.dp(this,22));
        Ui.WaveBeatLogoView eqBars = new Ui.WaveBeatLogoView(this);
        eqBars.setBrandGradient(true);
        LinearLayout.LayoutParams eqBarsLp = new LinearLayout.LayoutParams(
                Ui.dp(this,190), Ui.dp(this,86));
        eqBarsLp.gravity = Gravity.CENTER_HORIZONTAL;
        eqHeroCol.addView(eqBars, eqBarsLp);
        TextView eqHeroTitle = Ui.text(this,
                t("Suara WaveBeat","WaveBeat Sound"), 22, true, 0xFFFFFFFF);
        eqHeroTitle.setGravity(Gravity.CENTER);
        eqHeroTitle.setIncludeFontPadding(true);
        LinearLayout.LayoutParams eqHtLp = topLp(14);
        eqHtLp.gravity = Gravity.CENTER_HORIZONTAL;
        eqHeroCol.addView(eqHeroTitle, eqHtLp);
        LinearLayout.LayoutParams eqPillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        eqPillLp.gravity = Gravity.CENTER_HORIZONTAL;
        eqPillLp.topMargin = Ui.dp(this,10);
        // Pill keadaan sekaligus tombol aktif/nonaktif
        // master: aktif merah muda terang, mati abu gelap.
        final TextView eqPill = heroPill(t("Equalizer","Equalizer") + " \u2022 "
                + (enabled[0] ? t("Aktif","On") : t("Mati","Off")),
                enabled[0] ? 0xFFFA2D55 : 0xFF52525B);
        eqPill.setClickable(true);
        eqPill.setFocusable(true);
        eqPill.setContentDescription(t("Equalizer dan efek suara",
                "Equalizer and sound effects"));
        eqHeroCol.addView(eqPill, eqPillLp);
        eqHero.addView(eqHeroCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        col.addView(eqHero, topLp(20));
        // Jujur soal dukungan: sebagian kontrol di bawah
        // belum punya API efek Android di sesi pemutar dan
        // hanya tersimpan, tidak mengubah suara.
        String eqStatus = AudioFx.fxSupportStatus(this,
                "equalizer");
        TextView eqNote = Ui.text(this, t(
                "Sebagian efek memakai efek bawaan Android; "
                        + "yang hanya pendekatan disebut di "
                        + "keterangannya. Tempo & nada tetap "
                        + "aktif walau master mati.",
                "Some effects use built-in Android effects; "
                        + "approximations say so in their "
                        + "description. Tempo & pitch stay on "
                        + "even when the master is off.")
                + ("unsupported".equals(eqStatus)
                        ? " " + t("Equalizer tidak didukung "
                                        + "perangkat ini saat ini.",
                                "The equalizer is not supported "
                                        + "on this device right now.")
                        : ""),
                13, false, p.muted);
        col.addView(eqNote, topLp(14));

        final java.util.List<View> dimCards =
                new java.util.ArrayList<>();
        final Runnable[] applyDim = new Runnable[1];

        // Master hanya pill di hero; kartu toggle lama
        // dihilangkan (Denny).
        // ---- kartu EQ 9-band ----
        LinearLayout eqCard = group();
        LinearLayout eqInner = new LinearLayout(this);
        eqInner.setOrientation(LinearLayout.VERTICAL);
        eqInner.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 18));
        eqCard.addView(eqInner);
        col.addView(eqCard, topLp(18));
        dimCards.add(eqCard);

        LinearLayout eqHead = new LinearLayout(this);
        eqHead.setOrientation(LinearLayout.HORIZONTAL);
        eqHead.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout eqMeta = new LinearLayout(this);
        eqMeta.setOrientation(LinearLayout.VERTICAL);
        eqMeta.addView(Ui.oneLine(Ui.text(this, "EQ 9-band",
                19, true, p.text)));
        final TextView presetLabel = Ui.oneLine(Ui.text(this, "",
                14, false, p.muted));
        eqMeta.addView(presetLabel);
        eqHead.addView(eqMeta, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        eqInner.addView(eqHead);

        // Slider 9 band di kotak abu membulat seperti mock.
        LinearLayout sliderBox = new LinearLayout(this);
        sliderBox.setOrientation(LinearLayout.HORIZONTAL);
        sliderBox.setPadding(Ui.dp(this, 10), Ui.dp(this, 14),
                Ui.dp(this, 10), Ui.dp(this, 10));
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColors(new int[]{0xFF2E1065,0xFF7C3AED}); boxBg.setOrientation(GradientDrawable.Orientation.TL_BR);
        boxBg.setCornerRadius(Ui.dp(this, 18));
        sliderBox.setBackground(boxBg);
        final EqSliderView[] sliders =
                new EqSliderView[AudioFx.BAND9_COUNT];
        final TextView[][] chipHolder = new TextView[1][];
        final Runnable saveEq = () -> {
            AudioFx.saveEq9(this, enabled[0], preset[0], bands);
            PlayerService.refreshAudioFx();
            presetLabel.setText(t(AudioFx.eq9PresetLabel(this), AudioFx.eq9PresetLabel(this)));
            if (chipHolder[0] != null) {
                for (int i = 0; i < chipHolder[0].length; i++) {
                    styleEqChip(chipHolder[0][i],
                            AudioFx.PRESET9_KEYS[i].equals(preset[0]));
                }
            }
        };
        for (int i = 0; i < AudioFx.BAND9_COUNT; i++) {
            final int band = i;
            LinearLayout column = new LinearLayout(this);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setGravity(Gravity.CENTER_HORIZONTAL);
            EqSliderView slider = new EqSliderView(bands[band],
                    level -> {
                        bands[band] = level;
                        preset[0] = "custom";
                        saveEq.run();
                    });
            slider.setContentDescription(
                    AudioFx.BAND9_LABELS[band]);
            slider.setBandLabel(AudioFx.BAND9_LABELS[band]); slider.thumbColor = new int[]{0xFFF97316,0xFFFA2D55,0xFFEC4899,0xFF8B5CF6,0xFFF97316,0xFF8B5CF6,0xFFEC4899,0xFF06B6D4,0xFFF97316}[band];
            sliders[band] = slider;
            column.addView(slider, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dp(this, 170)));
            TextView freq = Ui.text(this,
                    AudioFx.BAND9_LABELS[band], 11.5f, false,
                    0xE6FFFFFF);
            freq.setGravity(Gravity.CENTER);
            column.addView(freq);
            sliderBox.addView(column, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        eqInner.addView(sliderBox, topLp(14));

        // Chip preset 3 kolom x 2 baris seperti mock.
        final TextView[] chips =
                new TextView[AudioFx.PRESET9_KEYS.length];
        chipHolder[0] = chips;
        for (int r = 0; r < 2; r++) {
            LinearLayout chipRow = new LinearLayout(this);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                final int which = r * 3 + c;
                TextView chip = Ui.text(this,
                        t(AudioFx.PRESET9_NAMES[which],
                                AudioFx.PRESET9_NAMES[which]),
                        14.5f, true, p.text);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(Ui.dp(this, 6), Ui.dp(this, 13),
                        Ui.dp(this, 6), Ui.dp(this, 13));
                // Chip terpilih berlatar aksen: ripple netral
                // tema supaya tetap terbaca di kedua keadaan.
                Ui.rippleNeutral(chip, 14, dark);
                chip.setOnClickListener(v -> {
                    if (!"custom".equals(
                            AudioFx.PRESET9_KEYS[which])) {
                        System.arraycopy(
                                AudioFx.PRESET9_BANDS[which], 0,
                                bands, 0, AudioFx.BAND9_COUNT);
                        for (int b = 0; b < AudioFx.BAND9_COUNT;
                                b++) {
                            sliders[b].setLevel(bands[b]);
                        }
                    }
                    preset[0] = AudioFx.PRESET9_KEYS[which];
                    saveEq.run();
                });
                chips[which] = chip;
                LinearLayout.LayoutParams clp =
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                1f);
                if (c > 0) clp.leftMargin = Ui.dp(this, 10);
                chipRow.addView(chip, clp);
            }
            eqInner.addView(chipRow, topLp(r == 0 ? 14 : 10));
        }

        // Tombol + / unduh / unggah di kepala kartu EQ:
        // + simpan kustom, unduh salin pengaturan, unggah
        // tempel pengaturan dari papan klip.
        eqHead.addView(eqCircleBtn("+",
                t("Simpan preset kustom", "Save custom preset"),
                v -> {
            preset[0] = "custom";
            saveEq.run();
            Toast.makeText(this, t("Preset kustom disimpan",
                    "Custom preset saved"), Toast.LENGTH_SHORT)
                    .show();
        }, true));
        eqHead.addView(eqCircleBtn("\u2193",
                t("Salin semua pengaturan equalizer",
                        "Copy all equalizer settings"),
                v -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                if (cm == null) throw new Exception("no clip");
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("WaveBeat EQ",
                                eqExportJson(bands, preset[0])));
                Toast.makeText(this, t("Semua pengaturan "
                                + "equalizer disalin",
                        "All equalizer settings copied"),
                        Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
                Toast.makeText(this, t("Salin gagal",
                        "Copy failed"), Toast.LENGTH_SHORT).show();
            }
        }, true));
        eqHead.addView(eqCircleBtn("\u2191",
                t("Tempel pengaturan equalizer",
                        "Paste equalizer settings"),
                v -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                CharSequence text = cm.getPrimaryClip() == null
                        || cm.getPrimaryClip().getItemCount() == 0
                        ? null : cm.getPrimaryClip().getItemAt(0)
                                .getText();
                JSONObject o = new JSONObject(
                        text == null ? "" : text.toString());
                JSONArray arr = o.optJSONArray("bands");
                // Validasi ketat: tepat 9 angka bulat dalam
                // rentang; selain itu tolak, jangan setengah.
                if (!"WaveBeat".equals(o.optString("app"))
                        || arr == null
                        || arr.length() != AudioFx.BAND9_COUNT) {
                    throw new Exception("bad eq");
                }
                int[] parsed = new int[AudioFx.BAND9_COUNT];
                for (int i = 0; i < AudioFx.BAND9_COUNT; i++) {
                    Object bandValue = arr.get(i);
                    if (!(bandValue instanceof Number)
                            || ((Number) bandValue).doubleValue()
                                    != Math.floor(((Number) bandValue)
                                            .doubleValue())
                            || ((Number) bandValue).intValue()
                                    < AudioFx.BAND_MIN_MB
                            || ((Number) bandValue).intValue()
                                    > AudioFx.BAND_MAX_MB) {
                        throw new Exception("bad band");
                    }
                    parsed[i] = ((Number) bandValue).intValue();
                }
                System.arraycopy(parsed, 0, bands, 0,
                        AudioFx.BAND9_COUNT);
                for (int i = 0; i < AudioFx.BAND9_COUNT; i++) {
                    sliders[i].setLevel(bands[i]);
                }
                // Preset hasil ekspor diimpor sebagai preset
                // itu, bukan selalu Kustom.
                String importedPreset = o.optString("preset",
                        "custom");
                boolean presetKnown = "custom".equals(
                        importedPreset);
                for (String k : AudioFx.PRESET9_KEYS) {
                    if (k.equals(importedPreset)) {
                        presetKnown = true;
                    }
                }
                preset[0] = presetKnown ? importedPreset
                        : "custom";
                // Pengaturan fx lengkap bila ada (format
                // lama bands-saja tetap diterima).
                JSONObject fx = o.optJSONObject("fx");
                if (fx != null) {
                    SharedPreferences.Editor ed = prefs.edit();
                    java.util.Iterator<String> fxKeys =
                            fx.keys();
                    while (fxKeys.hasNext()) {
                        String k = fxKeys.next();
                        Object fv = fx.opt(k);
                        String type = fv instanceof Boolean
                                ? "bool" : fv instanceof Number
                                        ? "int" : "";
                        if (!type.isEmpty()
                                && backupValueValid(k, type, fv)) {
                            if (fv instanceof Boolean) {
                                ed.putBoolean(k, (Boolean) fv);
                            } else {
                                ed.putInt(k,
                                        ((Number) fv).intValue());
                            }
                        }
                    }
                    ed.apply();
                    enabled[0] = AudioFx.eqEnabled(this);
                }
                saveEq.run();
                if (fx != null) showEqualizerPage();
                Toast.makeText(this, t("Pengaturan equalizer "
                                + "ditempel",
                        "Equalizer settings pasted"),
                        Toast.LENGTH_SHORT).show();
            } catch (Throwable t2) {
                Toast.makeText(this, t("Tidak ada pengaturan "
                                + "equalizer di papan klip",
                        "No equalizer settings on the clipboard"),
                        Toast.LENGTH_SHORT).show();
            }
        }, true));

        // ---- section bawah ----
        // Efek suara
        LinearLayout soundBody = new LinearLayout(this);
        soundBody.setOrientation(LinearLayout.VERTICAL);
        soundBody.addView(fxSliderRow(0xFFF43F5E, "\u2248",
                t("Bass boost", "Bass boost"),
                t("Menambah hentakan di nada rendah.",
                        "Adds punch to the low end."),
                "fxBassBoost", 100, 0, 100,
                pct -> pct + "%"));
        soundBody.addView(fxNote(t(
                "Crossfeed, head shadow, mono, dan bass "
                        + "tengah berpengaruh saat Lebar stereo "
                        + "di atas 0.",
                "Crossfeed, head shadow, mono, and centred "
                        + "bass apply while stereo Width is "
                        + "above 0.")));
        soundBody.addView(fxSubLabel(t("SPASIAL", "SPATIAL")));
        soundBody.addView(fxSliderRow(0xFF0D9488, "\u21C4",
                t("Crossfeed", "Crossfeed"),
                t("Menyempitkan lebar stereo.",
                        "Narrows the stereo width."),
                "fxCrossfeed", 100, 0, 100, pct -> pct + "%"));
        soundBody.addView(fxSliderRow(0xFF0D9488, "\u25D0",
                t("Head shadow", "Head shadow"),
                t("Pendekatan level: menyempitkan sisi.",
                        "Level approximation: narrows the side."),
                "fxHeadShadow", 700, 100, 2000, v -> v + " Hz"));
        soundBody.addView(fxSubLabel(
                t("KEKERASAN SUARA", "LOUDNESS")));
        soundBody.addView(fxSliderRow(0xFFF97316, "\u266B",
                t("Volume boost", "Volume boost"),
                t("Keluaran lebih keras; level tinggi bisa "
                                + "distorsi.",
                        "Louder output; high levels may distort."),
                "fxVolumeBoost", 0, 0, 100,
                v -> v == 0 ? t("Mati", "Off") : v + "%"));
        soundBody.addView(fxSliderRow(0xFFF97316, "\u2195",
                t("Kompresi", "Compression"),
                t("Pendekatan gain, bukan kompresi asli.",
                        "Gain approximation, not real compression."),
                "fxCompression", 0, 0, 100,
                v -> v == 0 ? t("Mati", "Off") : v + "%"));
        soundBody.addView(fxSwitchRow(0xFF3B82F6, "\u2261",
                t("Normalisasi audio", "Normalize audio"),
                t("Pendekatan gain tetap, bukan normalisasi asli.",
                        "Fixed-gain approximation, not real normalisation."),
                "fxNormalize", true));
        soundBody.addView(fxSwitchRow(0xFF3B82F6, "\u2696",
                t("ReplayGain", "ReplayGain"),
                t("Belum didukung: hanya tersimpan.",
                        "Not supported yet: only saved."),
                "fxReplayGain", false));
        soundBody.addView(fxSubLabel(t("KELUARAN", "OUTPUT")));
        soundBody.addView(fxSwitchRow(0xFF8B5CF6, "\u25CE",
                t("Audio mono", "Mono audio"),
                t("Pendekatan: pelebaran dimatikan.",
                        "Approximation: widening disabled."),
                "fxMono", false));
        FrameLayout resetSound = fxResetBtn(
                t("Reset Efek suara ke bawaan",
                        "Reset sound effects to defaults"),
                () -> resetFxSection(new Object[][]{
                        {"fxBassBoost", 100},
                        {"fxCrossfeed", 100},
                        {"fxHeadShadow", 700},
                        {"fxVolumeBoost", 0},
                        {"fxCompression", 0},
                        {"fxNormalize", true},
                        {"fxReplayGain", false},
                        {"fxMono", false}}, null));
        LinearLayout soundCard = fxSectionCard(
                t("Efek suara", "Sound effects"),
                t("Melampaui bar-bar EQ", "Go beyond the bars"),
                "fxSoundOn", true, soundBody, resetSound);
        col.addView(soundCard, topLp(18));
        dimCards.add(soundCard);

        // Tempo & nada (tetap aktif saat master mati)
        LinearLayout tempoBody = new LinearLayout(this);
        tempoBody.setOrientation(LinearLayout.VERTICAL);
        final String[] tempoPresets = {"Kustom", "Slowed", "Slower",
                "Vaporwave", "Sped up", "Nightcore"};
        final int[][] tempoValues = {{100, 0}, {85, -2}, {75, -4},
                {80, -3}, {125, 2}, {135, 4}};
        final TextView[] tempoChips = new TextView[6];
        final FxSliderView[] tempoSliders = new FxSliderView[2];
        final TextView[] tempoValueLabels = new TextView[2];
        final Runnable refreshTempoChips = () -> {
            int cur = prefs.getInt("fxTempoPreset", 0);
            for (int i = 0; i < tempoChips.length; i++) {
                if (tempoChips[i] != null) {
                    styleEqChip(tempoChips[i], i == cur);
                }
            }
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout chipRow = new LinearLayout(this);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 3; c++) {
                final int which = r * 3 + c;
                TextView chip = Ui.text(this,
                        t(tempoPresets[which], tempoPresets[which]),
                        14.5f, true, p.text);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(Ui.dp(this, 6), Ui.dp(this, 13),
                        Ui.dp(this, 6), Ui.dp(this, 13));
                Ui.rippleNeutral(chip, 14, dark);
                chip.setOnClickListener(v -> {
                    if (which == 0) {
                        // Kustom = nilai slider saat ini,
                        // bukan reset ke 100/0.
                        prefs.edit()
                                .putInt("fxTempoPreset", 0)
                                .apply();
                        refreshTempoChips.run();
                        return;
                    }
                    prefs.edit()
                            .putInt("fxTempoPreset", which)
                            .putInt("fxTempo", tempoValues[which][0])
                            .putInt("fxPitch", tempoValues[which][1])
                            .apply();
                    if (tempoSliders[0] != null) {
                        tempoSliders[0].setFraction(
                                (tempoValues[which][0] - 50) / 100f);
                        tempoValueLabels[0].setText(
                                tempoLabel(tempoValues[which][0]));
                    }
                    if (tempoSliders[1] != null) {
                        tempoSliders[1].setFraction(
                                (tempoValues[which][1] + 6) / 12f);
                        tempoValueLabels[1].setText(
                                pitchLabel(tempoValues[which][1]));
                    }
                    refreshTempoChips.run();
                    PlayerService.refreshAudioFx();
                });
                tempoChips[which] = chip;
                LinearLayout.LayoutParams clp =
                        new LinearLayout.LayoutParams(0,
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                1f);
                if (c > 0) clp.leftMargin = Ui.dp(this, 10);
                chipRow.addView(chip, clp);
            }
            tempoBody.addView(chipRow, topLp(r == 0 ? 4 : 10));
        }
        tempoBody.addView(fxSliderRowRaw(0xFFF97316, "\u25D4",
                t("Tempo", "Tempo"),
                t("Lebih cepat/lambat, nada tetap sama.",
                        "Faster or slower, the key stays the same."),
                "fxTempo", 100, 50, 150,
                v -> tempoLabel(v), tempoSliders, tempoValueLabels,
                0, () -> {
                    prefs.edit().putInt("fxTempoPreset", 0).apply();
                    refreshTempoChips.run();
                }));
        tempoBody.addView(fxSliderRowRaw(0xFF8B5CF6, "\u266F",
                t("Nada", "Pitch"),
                t("Lebih tinggi/rendah, kecepatan tetap sama.",
                        "Higher or lower, the speed stays the same."),
                "fxPitch", 0, -6, 6,
                v -> pitchLabel(v), tempoSliders,
                tempoValueLabels, 1, () -> {
                    prefs.edit().putInt("fxTempoPreset", 0).apply();
                    refreshTempoChips.run();
                }));
        refreshTempoChips.run();
        // Mock yang disetujui Denny: tombol bulat panah
        // melingkar di kiri saklar. Sekali klik hanya
        // mengembalikan Tempo 1,00x dan Nada 0 (preset
        // menjadi Kustom); saklar dan pengaturan lain
        // tidak diubah.
        FrameLayout resetTempo = eqCircleBtn("\u21BB",
                t("Reset Tempo & nada ke bawaan",
                        "Reset tempo and pitch to defaults"),
                v -> {
                    prefs.edit()
                            .putInt("fxTempoPreset", 0)
                            .putInt("fxTempo", 100)
                            .putInt("fxPitch", 0)
                            .apply();
                    if (tempoSliders[0] != null) {
                        tempoSliders[0].setFraction(0.5f);
                        tempoValueLabels[0].setText(
                                tempoLabel(100));
                    }
                    if (tempoSliders[1] != null) {
                        tempoSliders[1].setFraction(0.5f);
                        tempoValueLabels[1].setText(
                                pitchLabel(0));
                    }
                    refreshTempoChips.run();
                    PlayerService.refreshAudioFx();
                });
        ((LinearLayout.LayoutParams) resetTempo
                .getLayoutParams()).rightMargin = Ui.dp(this, 10);
        LinearLayout tempoCard = fxSectionCard(
                t("Tempo & nada", "Tempo and pitch"),
                t("Putar lagu lebih cepat/lambat, dan geser "
                                + "nadanya",
                        "Play songs faster or slower, and shift "
                                + "their key"),
                "fxTempoOn", true, tempoBody, resetTempo);
        col.addView(tempoCard, topLp(18));

        // Peningkat stereo
        LinearLayout stereoBody = new LinearLayout(this);
        stereoBody.setOrientation(LinearLayout.VERTICAL);
        stereoBody.addView(fxSliderRow(0xFF8B5CF6, "\u2194",
                t("Lebar", "Width"),
                t("Membuat sisi kiri dan kanan terasa lebih jauh "
                                + "terpisah.",
                        "Makes the left and right sides stand "
                                + "further apart."),
                "fxStereoWidth", 50, -100, 100,
                v -> (v > 0 ? "+" : "") + v + "%"));
        stereoBody.addView(fxSliderRow(0xFF0D9488, "\u27F7",
                t("Offset", "Offset"),
                t("Pendekatan level sisi tunda.",
                        "Delayed-side level approximation."),
                "fxStereoOffset", 30, 0, 100,
                v -> (v / 10) + "," + (v % 10) + " ms"));
        stereoBody.addView(fxSwitchRow(0xFFF59E0B, "\u25C1",
                t("Lemahkan sisi kiri", "Weaken the left side"),
                t("Mati berarti sisi kanan yang dilemahkan. "
                                + "Pendekatan level, bukan tunda "
                                + "asli.",
                        "Off means the right side is weakened. "
                                + "Level approximation, not a "
                                + "true delay."),
                "fxDelayLeft", false));
        stereoBody.addView(fxSwitchRow(0xFFF43F5E, "\u25CF",
                t("Bass tetap di tengah",
                        "Keep the bass centred"),
                t("Pendekatan: lebar efektif dipotong.",
                        "Approximation: effective width reduced."),
                "fxBassCentre", true));
        FrameLayout resetStereo = fxResetBtn(
                t("Reset Peningkat stereo ke bawaan",
                        "Reset stereo enhancer to defaults"),
                () -> resetFxSection(new Object[][]{
                        {"fxStereoWidth", 50},
                        {"fxStereoOffset", 30},
                        {"fxDelayLeft", false},
                        {"fxBassCentre", true}}, null));
        LinearLayout stereoCard = fxSectionCard(
                t("Peningkat stereo", "Stereo enhancer"),
                t("Suara lebih lebar & lega. Terbaik dengan "
                                + "headphone.",
                        "Wider, roomier sound. Best with "
                                + "headphones."),
                "fxStereoOn", true, stereoBody, resetStereo);
        col.addView(stereoCard, topLp(18));
        dimCards.add(stereoCard);

        // Reverb
        LinearLayout reverbBody = new LinearLayout(this);
        reverbBody.setOrientation(LinearLayout.VERTICAL);
        reverbBody.addView(fxNote(t(
                "Ukuran ruangan, damping, dan lebar stereo "
                        + "berpengaruh saat Jumlah di atas 0.",
                "Room size, damping, and stereo width apply "
                        + "while Amount is above 0.")));
        reverbBody.addView(fxSliderRow(0xFF3B82F6, "\u2726",
                t("Jumlah", "Amount"),
                t("Seberapa banyak reverb yang terdengar.",
                        "How much reverb you hear."),
                "fxReverbAmount", 0, 0, 100,
                v -> v == 0 ? t("Mati", "Off") : v + "%"));
        reverbBody.addView(fxSliderRow(0xFF0D9488, "\u2302",
                t("Ukuran ruangan", "Room size"),
                t("Kecil dan rapat, atau besar dan panjang.",
                        "Small and tight, or big and long."),
                "fxReverbRoom", 50, 0, 100, pct -> pct + "%"));
        reverbBody.addView(fxSliderRow(0xFF22C55E, "\u25D1",
                t("Damping", "Damping"),
                t("Makin tinggi = makin gelap; makin rendah = "
                                + "makin cerah.",
                        "Higher = darker; lower = brighter."),
                "fxReverbDamping", 50, 0, 100, pct -> pct + "%"));
        reverbBody.addView(fxSliderRow(0xFFF59E0B, "\u2922",
                t("Lebar stereo", "Stereo width"),
                t("Dari tengah sampai menyebar lebar.",
                        "From centered to spread wide."),
                "fxReverbWidth", 100, 0, 100, pct -> pct + "%"));
        FrameLayout resetReverb = fxResetBtn(
                t("Reset Reverb ke bawaan",
                        "Reset reverb to defaults"),
                () -> resetFxSection(new Object[][]{
                        {"fxReverbAmount", 0},
                        {"fxReverbRoom", 50},
                        {"fxReverbDamping", 50},
                        {"fxReverbWidth", 100}}, null));
        LinearLayout reverbCard = fxSectionCard(t("Reverb", "Reverb"),
                t("Mau terasa seperti di konser?",
                        "Wanna feel like you're in a concert?"),
                "fxReverbOn", true, reverbBody, resetReverb);
        col.addView(reverbCard, topLp(18));
        dimCards.add(reverbCard);

        // Audio 8D
        LinearLayout d8Body = new LinearLayout(this);
        d8Body.setOrientation(LinearLayout.VERTICAL);
        final Fx8dView[] diagramHolder = new Fx8dView[1];
        final Fx8dView diagram = new Fx8dView(true);
        diagramHolder[0] = diagram;
        diagram.setMode(prefs.getInt("fx8dMode", 2));
        diagram.setSpeedSec(prefs.getInt("fx8dSpeed", 13));
        diagram.setDepth(prefs.getInt("fx8dDepth", 85));
        diagrams.add(diagram);
        d8Body.addView(diagram, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Ui.dp(this, 190)));
        final String[][] modes = {
                {"Orbit", "Satu lingkaran penuh mengelilingimu",
                        "A full circle around you"},
                {"Bounce", "Kiri dan kanan, bolak-balik",
                        "Left and right, side to side"},
                {"Figure-8", "Berayun di depan dan belakang juga",
                        "Swings in front and behind too"},
                {"Drift", "Jalur lambat yang mengembara",
                        "A slow, wandering path"}};
        final View[] radioDots = new View[4];
        final java.util.List<Fx8dView> miniDiagrams =
                new java.util.ArrayList<>();
        for (int i = 0; i < modes.length; i++) {
            final int mode = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 4), Ui.dp(this, 13),
                    Ui.dp(this, 4), Ui.dp(this, 13));
            FrameLayout radio = new FrameLayout(this);
            radioDots[i] = radio;
            row.addView(radio, new LinearLayout.LayoutParams(
                    Ui.dp(this, 26), Ui.dp(this, 26)));
            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams metaLp =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            metaLp.leftMargin = Ui.dp(this, 14);
            meta.addView(Ui.oneLine(Ui.text(this, modes[i][0],
                    17, true, p.text)));
            meta.addView(Ui.text(this,
                    t(modes[i][1], modes[i][2]), 13.5f, false,
                    p.muted));
            row.addView(meta, metaLp);
            Fx8dView mini = new Fx8dView(false);
            mini.setMode(mode);
            mini.setSpeedSec(prefs.getInt("fx8dSpeed", 13));
            mini.setDepth(prefs.getInt("fx8dDepth", 85));
            miniDiagrams.add(mini);
            diagrams.add(mini);
            row.addView(mini, new LinearLayout.LayoutParams(
                    Ui.dp(this, 74), Ui.dp(this, 44)));
            row.setContentDescription(modes[i][0] + ", "
                    + t(modes[i][1], modes[i][2]));
            row.setFocusable(true);
            Ui.ripple(row, 12, dark);
            row.setOnClickListener(v -> {
                prefs.edit().putInt("fx8dMode", mode).apply();
                diagram.setMode(mode);
                style8dRadios(radioDots, mode);
                for (int j = 0; j < radioDots.length; j++) {
                    View parent = (View) radioDots[j]
                            .getParent();
                    if (parent != null) {
                        parent.setSelected(j == mode);
                        if (Build.VERSION.SDK_INT >= 30) {
                            parent.setStateDescription(
                                    j == mode
                                            ? t("Terpilih",
                                                    "Selected")
                                            : t("Tidak terpilih",
                                                    "Not selected"));
                        }
                    }
                }
                PlayerService.refreshAudioFx();
            });
            d8Body.addView(row);
            if (i < modes.length - 1) d8Body.addView(fxDivider());
        }
        style8dRadios(radioDots, prefs.getInt("fx8dMode", 2));
        d8Body.addView(fxSliderRowCb(0xFF8B5CF6, "\u00BB",
                t("Kecepatan", "Speed"),
                t("Seberapa cepat mengelilingi.",
                        "How fast it goes around."),
                "fx8dSpeed", 13, 4, 30,
                v -> v + " " + t("dtk/putaran", "s a lap"),
                v -> {
                    diagram.setSpeedSec(v);
                    for (Fx8dView mini : miniDiagrams) {
                        mini.setSpeedSec(v);
                    }
                }));
        d8Body.addView(fxSliderRowCb(0xFF0D9488, "\u21E3",
                t("Kedalaman", "Depth"),
                t("Seberapa jauh ke sisi. Terbaik dengan "
                                + "crossfeed dan peningkat stereo "
                                + "mati.",
                        "How far it goes to the sides."),
                "fx8dDepth", 85, 0, 100, pct -> pct + "%",
                v -> {
                    diagram.setDepth(v);
                    for (Fx8dView mini : miniDiagrams) {
                        mini.setDepth(v);
                    }
                }));
        FrameLayout reset8d = fxResetBtn(
                t("Reset Audio 8D ke bawaan",
                        "Reset 8D audio to defaults"),
                () -> resetFxSection(new Object[][]{
                        {"fx8dMode", 2},
                        {"fx8dSpeed", 13},
                        {"fx8dDepth", 85}}, () -> {
                    // Mode bukan baris slider/switch: diagram
                    // besar + radio pilihan disegarkan di
                    // sini (kecepatan/kedalaman lewat
                    // penyegar barisnya, yang juga menggerakkan
                    // diagram besar + mini).
                    diagram.setMode(2);
                    style8dRadios(radioDots, 2);
                    for (int j = 0; j < radioDots.length; j++) {
                        View parent = (View) radioDots[j]
                                .getParent();
                        if (parent != null) {
                            parent.setSelected(j == 2);
                            if (Build.VERSION.SDK_INT >= 30) {
                                parent.setStateDescription(
                                        j == 2
                                                ? t("Terpilih",
                                                        "Selected")
                                                : t("Tidak terpilih",
                                                        "Not selected"));
                            }
                        }
                    }
                }));
        LinearLayout d8Card = fxSectionCard(
                t("Audio 8D", "8D audio"),
                t("Suara mengelilingi kepalamu. Pakai headphone.",
                        "The sound circles around your head. "
                                + "Use headphones."),
                "fx8dOn", true, d8Body, reset8d);
        col.addView(d8Card, topLp(18));
        dimCards.add(d8Card);

        // Master switch + buram saat mati (Tempo & nada tetap
        // aktif berwarna penuh).
        applyDim[0] = () -> {
            eqPill.setText(t("Equalizer","Equalizer") + " \u2022 "
                    + (enabled[0] ? t("Aktif","On") : t("Mati","Off")));
            GradientDrawable eqPillBg = new GradientDrawable();
            eqPillBg.setColor(enabled[0] ? 0xFFFA2D55 : 0xFF52525B);
            eqPillBg.setCornerRadius(Ui.dp(this, 999));
            eqPill.setBackground(eqPillBg);
            eqPill.setSelected(enabled[0]);
            for (View card : dimCards) {
                card.setAlpha(enabled[0] ? 1f : 0.45f);
                setEnabledRecursive(card, enabled[0]);
            }
            if (diagramHolder[0] != null) {
                diagramHolder[0].setRunning(enabled[0]);
            }
            for (Fx8dView mini : miniDiagrams) {
                mini.setRunning(enabled[0]);
            }
        };
        final Switch masterSwitch = coloredSwitch(enabled[0],
                on -> {
                    enabled[0] = on;
                    saveEq.run();
                    applyDim[0].run();
                });
        masterSwitch.setContentDescription(
                t("Equalizer dan efek suara",
                        "Equalizer and sound effects"));
        // Saklar tidak ditampilkan; pill hero yang menekannya.
        eqPill.setOnClickListener(v ->
                masterSwitch.setChecked(!masterSwitch.isChecked()));
        presetLabel.setText(t(AudioFx.eq9PresetLabel(this), AudioFx.eq9PresetLabel(this)));
        for (int i = 0; i < chips.length; i++) {
            styleEqChip(chips[i],
                    AudioFx.PRESET9_KEYS[i].equals(preset[0]));
        }
        applyDim[0].run();
    }

    private String pitchLabel(int semitones) {
        return (semitones > 0 ? "+" : "") + semitones + " "
                + t("semitone", semitones == 1 || semitones == -1
                        ? "semitone" : "semitones");
    }

    private String tempoLabel(int pct) {
        return (pct / 100) + "," + String.format(
                java.util.Locale.US, "%02d", pct % 100) + "\u00D7";
    }

    /** Ekspor SEMUA pengaturan EQ: master, band, preset,
     *  section efek, tempo/nada, 8D. */
    private String eqExportJson(int[] bands, String preset) {
        try {
            JSONObject o = new JSONObject();
            o.put("app", "WaveBeat");
            o.put("kind", "eq-full");
            o.put("preset", preset);
            JSONArray arr = new JSONArray();
            for (int b : bands) arr.put(b);
            o.put("bands", arr);
            JSONObject fx = new JSONObject();
            String[] boolKeys = {"eqEnabled", "fxSoundOn",
                    "fxTempoOn", "fxStereoOn", "fxReverbOn",
                    "fx8dOn", "fxNormalize", "fxReplayGain",
                    "fxMono", "fxDelayLeft", "fxBassCentre"};
            for (String k : boolKeys) {
                if (prefs.contains(k)) {
                    fx.put(k, prefs.getBoolean(k, false));
                }
            }
            String[] intKeys = {"fxBassBoost", "fxCrossfeed",
                    "fxHeadShadow", "fxVolumeBoost",
                    "fxCompression", "fxTempo", "fxPitch",
                    "fxTempoPreset", "fxStereoWidth",
                    "fxStereoOffset", "fxReverbAmount",
                    "fxReverbRoom", "fxReverbDamping",
                    "fxReverbWidth", "fx8dMode", "fx8dSpeed",
                    "fx8dDepth"};
            for (String k : intKeys) {
                if (prefs.contains(k)) {
                    fx.put(k, prefs.getInt(k, 0));
                }
            }
            o.put("fx", fx);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    private FrameLayout eqCircleBtn(String glyph, String label,
                                    View.OnClickListener click) {
        return eqCircleBtn(glyph, label, click, false);
    }

    /** Semua tombol bulat EQ (reset/default section dan
     *  +/unduh/unggah kepala EQ): glyph digambar
     *  FxGlyphView 24sp dan batas tintanya dipusatkan
     *  persis tengah tombol 46dp, tidak turun karena
     *  metrik font TextView. */
    private FrameLayout eqCircleBtn(String glyph, String label,
                                    View.OnClickListener click,
                                    boolean bigGlyph) {
        FrameLayout b = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(dark ? p.surface2 : 0xFFF5F5F7);
        b.setBackground(bg);
        int btnDp = bigGlyph ? 27 : 31;
        b.addView(new FxGlyphView(glyph, p.text, bigGlyph ? 13 : 15, bigGlyph ? 13 : 15),
                Ui.centered(Ui.dp(this, btnDp), Ui.dp(this, btnDp)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, btnDp), Ui.dp(this, btnDp));
        lp.leftMargin = Ui.dp(this, bigGlyph ? 6 : 8);
        b.setLayoutParams(lp);
        b.setContentDescription(label);
        b.setFocusable(true);
        Ui.ripple(b, 999, dark);
        Ui.expandTouch(b);
        b.setOnClickListener(click);
        return b;
    }

    /** Tombol reset section: persis tombol reset Tempo &
     *  nada yang sudah ada (bulat 42dp, glyph panah
     *  melingkar, margin kiri 8dp dari eqCircleBtn +
     *  kanan 10dp), ditaruh fxSectionCard di sebelah kiri
     *  saklar section. */
    private FrameLayout fxResetBtn(String label, Runnable reset) {
        FrameLayout b = eqCircleBtn("\u21BB", label,
                v -> reset.run());
        ((LinearLayout.LayoutParams) b
                .getLayoutParams()).rightMargin = Ui.dp(this, 10);
        return b;
    }

    /** Sekali tekan: semua pengaturan isi section kembali
     *  ke bawaan (nilai yang sama dengan bawaan barisnya
     *  dan BACKUP_DEFAULTS), tersimpan, tampilan baris
     *  disegarkan di tempat, lalu efek diterapkan ulang
     *  seperti saat diubah manual. Sama seperti reset
     *  Tempo & nada, saklar section-nya sendiri TIDAK
     *  diubah: reset saat section mati hanya mengembalikan
     *  nilainya, badan tetap tertutup dan efeknya baru
     *  terdengar saat section dinyalakan lagi. */
    private void resetFxSection(Object[][] defaults,
                                Runnable extraUi) {
        SharedPreferences.Editor ed = prefs.edit();
        for (Object[] d : defaults) {
            if (d[1] instanceof Boolean) {
                ed.putBoolean((String) d[0], (Boolean) d[1]);
            } else {
                ed.putInt((String) d[0], (Integer) d[1]);
            }
        }
        ed.apply();
        for (Object[] d : defaults) {
            Runnable refresh = fxRowRefreshers.get((String) d[0]);
            if (refresh != null) refresh.run();
        }
        if (extraUi != null) extraUi.run();
        PlayerService.refreshAudioFx();
    }

    /** Chip preset EQ/tempo: terpilih aksen pink seperti mock. */
    private void styleEqChip(TextView chip, boolean selected) {
        chip.setSelected(selected);
        chip.setFocusable(true);
        if (Build.VERSION.SDK_INT >= 30) {
            chip.setStateDescription(selected
                    ? t("Terpilih", "Selected")
                    : t("Tidak terpilih", "Not selected"));
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(this, 14));
        if (selected) {
            bg.setColor(Ui.ACCENT);
            chip.setTextColor(0xFFFFFFFF);
        } else {
            bg.setColor(dark ? p.surface2 : 0xFFF5F5F7);
            chip.setTextColor(p.text);
        }
        chip.setBackground(bg);
    }

    private void setEnabledRecursive(View v, boolean on) {
        v.setEnabled(on);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                setEnabledRecursive(g.getChildAt(i), on);
            }
        }
    }

    private View fxDivider() {
        View v = new View(this);
        v.setBackgroundColor(p.line);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1))));
        return v;
    }

    private TextView fxNote(String s) {
        TextView tv = Ui.text(this, s, 12.5f, false, p.muted);
        LinearLayout.LayoutParams lp = topLp(10);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView fxSubLabel(String s) {
        TextView tv = Ui.text(this, s, 12.5f, true, p.muted);
        LinearLayout.LayoutParams lp = topLp(18);
        lp.bottomMargin = Ui.dp(this, 2);
        tv.setLayoutParams(lp);
        return tv;
    }

    /** Kartu section: kepala judul+sub+switch, badan terbuka
     *  dengan animasi saat dinyalakan, tertutup saat mati. */
    private LinearLayout fxSectionCard(String title, String sub,
                                       String key, boolean def,
                                       LinearLayout body) {
        return fxSectionCard(title, sub, key, def, body, null);
    }

    private LinearLayout fxSectionCard(String title, String sub,
                                       String key, boolean def,
                                       LinearLayout body,
                                       View headerAction) {
        LinearLayout card = group();
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 16));
        card.addView(inner);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.addView(Ui.oneLine(Ui.text(this, titleCaseWords(title), 19, true,
                p.text)));
        if (sub != null && !sub.isEmpty()) {
            meta.addView(Ui.text(this, sub, 13.5f, false, p.muted));
        }
        head.addView(meta, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        boolean on = prefs.getBoolean(key, def);
        body.setVisibility(on ? View.VISIBLE : View.GONE);
        final Switch sectionSwitch = coloredSwitch(on,
                checked -> {
                    prefs.edit().putBoolean(key, checked).apply();
                    animateFxBody(body, checked);
                    PlayerService.refreshAudioFx();
                });
        sectionSwitch.setContentDescription(title);
        if (headerAction != null) head.addView(headerAction);
        head.addView(sectionSwitch);
        Ui.ripple(head, 12, dark);
        head.setOnClickListener(v -> sectionSwitch
                .setChecked(!sectionSwitch.isChecked()));
        inner.addView(head);
        inner.addView(body);
        return card;
    }

    private final java.util.Map<View,
            android.animation.ValueAnimator> fxAnims =
            new java.util.HashMap<>();

    private void animateFxBody(final LinearLayout body,
                               boolean open) {
        // Toggle cepat: animasi lama dibatalkan, keadaan
        // akhir selalu mengikuti switch terakhir (badan
        // tidak tertinggal GONE saat switch ON).
        android.animation.ValueAnimator prev = fxAnims.remove(body);
        if (prev != null) prev.cancel();
        if (Ui.reduceAnimations(this)) {
            body.setVisibility(open ? View.VISIBLE : View.GONE);
            body.getLayoutParams().height =
                    ViewGroup.LayoutParams.WRAP_CONTENT;
            body.setAlpha(1f);
            body.requestLayout();
            return;
        }
        if (open) {
            body.setVisibility(View.VISIBLE);
            body.measure(
                    View.MeasureSpec.makeMeasureSpec(
                            Math.max(1, body.getWidth() > 0
                                    ? body.getWidth()
                                    : getResources()
                                            .getDisplayMetrics()
                                            .widthPixels),
                            View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0,
                            View.MeasureSpec.UNSPECIFIED));
            final int target = body.getMeasuredHeight();
            body.getLayoutParams().height = 0;
            body.setAlpha(0f);
            body.requestLayout();
            android.animation.ValueAnimator anim =
                    android.animation.ValueAnimator.ofInt(0, target);
            anim.setDuration(Ui.animMs(this, 320));
            anim.setInterpolator(
                    new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                body.getLayoutParams().height =
                        (Integer) a.getAnimatedValue();
                body.setAlpha(Math.min(1f,
                        a.getAnimatedFraction() * 1.4f));
                body.requestLayout();
            });
            anim.addListener(
                    new android.animation.AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(
                                android.animation.Animator a) {
                            fxAnims.remove(body);
                            body.setVisibility(View.VISIBLE);
                            body.getLayoutParams().height =
                                    ViewGroup.LayoutParams
                                            .WRAP_CONTENT;
                            body.setAlpha(1f);
                            body.requestLayout();
                        }
                    });
            fxAnims.put(body, anim);
            anim.start();
        } else {
            final int start = body.getHeight();
            android.animation.ValueAnimator anim =
                    android.animation.ValueAnimator.ofInt(start, 0);
            anim.setDuration(Ui.animMs(this, 260));
            anim.setInterpolator(
                    new android.view.animation.DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                body.getLayoutParams().height =
                        (Integer) a.getAnimatedValue();
                body.setAlpha(1f - a.getAnimatedFraction());
                body.requestLayout();
            });
            anim.addListener(
                    new android.animation.AnimatorListenerAdapter() {
                        @Override
                        public void onAnimationEnd(
                                android.animation.Animator a) {
                            fxAnims.remove(body);
                            body.setVisibility(View.GONE);
                            body.getLayoutParams().height =
                                    ViewGroup.LayoutParams
                                            .WRAP_CONTENT;
                            body.setAlpha(1f);
                            body.requestLayout();
                        }
                    });
            fxAnims.put(body, anim);
            anim.start();
        }
    }

    private interface FxLabel { String of(int v); }
    private interface FxValue { void of(int v); }

    /** Glyph putih di lingkaran warna baris efek.
     *  Digambar sendiri, bukan TextView: gravity TextView
     *  memusatkan kotak baris font (ascent/descent/baseline
     *  font fallback simbol), bukan tinta glyph-nya, jadi
     *  simbol seperti \u2248/\u25CE/\u266A tampak rada turun
     *  dari tengah lingkaran. Di sini batas tinta glyph
     *  (getTextBounds) dipusatkan persis vertikal+horizontal
     *  terhadap lingkaran, apa pun metrik font-nya. */
    private class FxGlyphView extends View {
        private final String glyph;
        private final float inkDp;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Rect bounds =
                new android.graphics.Rect();

        FxGlyphView(String glyph) {
            // Glyph putih lingkaran warna diperbesar:
            // 24sp di lingkaran 46dp, tinta tepat di tengah.
            this(glyph, 0xFFFFFFFF, 24);
        }

        FxGlyphView(String glyph, int color, float sp) {
            this(glyph, color, sp, 23);
        }

        FxGlyphView(String glyph, int color, float sp, float inkDp) {
            super(SettingsActivity.this);
            this.glyph = glyph;
            this.inkDp = inkDp;
            paint.setColor(color);
            paint.setTypeface(Ui.font(
                    SettingsActivity.this, 700));
            paint.setTextSize(android.util.TypedValue
                    .applyDimension(
                            android.util.TypedValue
                                    .COMPLEX_UNIT_SP, sp,
                            getResources()
                                    .getDisplayMetrics()));
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            paint.getTextBounds(glyph, 0, glyph.length(),
                    bounds);
            // Samakan besar tinta semua glyph (◎ kecil,
            // ↕ besar, I tinggi): skala sisi terpanjang
            // tinta ke 23dp yang sama, pusatkan persis.
            float inkW = Math.max(1f, bounds.width());
            float inkH = Math.max(1f, bounds.height());
            float scale = Ui.dp(getContext(), (int) inkDp)
                    / Math.max(inkW, inkH);
            canvas.save();
            canvas.scale(scale, scale, getWidth() / 2f,
                    getHeight() / 2f);
            float x = getWidth() / 2f
                    - (bounds.left + bounds.right) / 2f;
            float y = getHeight() / 2f
                    - (bounds.top + bounds.bottom) / 2f;
            canvas.drawText(glyph, x, y, paint);
            canvas.restore();
        }
    }

    private LinearLayout fxRowBase(int color, String glyph,
                                   String title, String sub,
                                   TextView[] valueOut) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        circle.setBackground(bg);
        circle.addView(new FxGlyphView(glyph),
                Ui.centered(Ui.dp(this, 46), Ui.dp(this, 46)));
        circle.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        row.addView(circle, new LinearLayout.LayoutParams(
                Ui.dp(this, 46), Ui.dp(this, 46)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 14);
        meta.addView(Ui.oneLine(Ui.text(this, titleCaseWords(title), 16.5f, true,
                p.text)));
        if (sub != null && !sub.isEmpty()) {
            meta.addView(Ui.text(this, sub, 13, false, p.muted));
        }
        row.addView(meta, metaLp);
        if (valueOut != null) {
            TextView val = Ui.text(this, "", 13.5f, true,
                    Ui.ACCENT);
            val.setGravity(Gravity.CENTER);
            val.setPadding(Ui.dp(this, 10), Ui.dp(this, 4),
                    Ui.dp(this, 10), Ui.dp(this, 4));
            GradientDrawable vbg = new GradientDrawable();
            vbg.setCornerRadius(Ui.dp(this, 999));
            vbg.setColor(dark ? 0x33FA2D55 : 0x1AFA2D55);
            val.setBackground(vbg);
            valueOut[0] = val;
            row.addView(val);
        }
        wrap.addView(row);
        wrap.setLayoutParams(topLp(16));
        return wrap;
    }

    private View fxSliderRow(int color, String glyph, String title,
                             String sub, String key, int def,
                             int min, int max, FxLabel label) {
        return fxSliderRowCb(color, glyph, title, sub, key, def,
                min, max, label, null);
    }

    private View fxSliderRowCb(int color, String glyph,
                               String title, String sub, String key,
                               int def, int min, int max,
                               FxLabel label, FxValue extra) {
        TextView[] val = new TextView[1];
        LinearLayout wrap = fxRowBase(color, glyph, title, sub, val);
        int cur = Math.max(min, Math.min(max,
                prefs.getInt(key, def)));
        val[0].setText(label.of(cur));
        final long[] lastWrite = {0};
        FxSliderView slider = new FxSliderView(
                (cur - min) / (float) (max - min), fraction -> {
                    int v = Math.round(min + fraction * (max - min));
                    val[0].setText(label.of(v));
                    if (extra != null) extra.of(v);
                    // Tulis pref + refresh efek di-throttle,
                    // bukan tiap pixel gerakan.
                    long now = System.currentTimeMillis();
                    if (now - lastWrite[0] >= 120
                            || fraction <= 0f || fraction >= 1f) {
                        lastWrite[0] = now;
                        prefs.edit().putInt(key, v).apply();
                        PlayerService.refreshAudioFx();
                    }
                });
        slider.setContentDescription(title);
        slider.setA11yRange(min, max, cur,
                v -> label.of(v));
        // Penyegar untuk reset section: baca ulang pref
        // (sudah ditulis reset), geser slider + label nilai
        // + callback ekstra (diagram 8D) tanpa menulis
        // ulang pref/refresh audio (reset melakukannya
        // sekali di akhir). setFraction tidak memicu
        // onChange slider.
        fxRowRefreshers.put(key, () -> {
            int v = Math.max(min, Math.min(max,
                    prefs.getInt(key, def)));
            slider.setFraction((v - min) / (float) (max - min));
            val[0].setText(label.of(v));
            if (extra != null) extra.of(v);
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 30));
        slp.leftMargin = Ui.dp(this, 60);
        slp.topMargin = Ui.dp(this, 2);
        wrap.addView(slider, slp);
        return wrap;
    }

    private View fxSliderRowRaw(int color, String glyph,
                                String title, String sub, String key,
                                int def, int min, int max,
                                FxLabel label,
                                FxSliderView[] slidersOut,
                                TextView[] labelsOut, int idx,
                                Runnable extra) {
        TextView[] val = new TextView[1];
        LinearLayout wrap = fxRowBase(color, glyph, title, sub, val);
        int cur = Math.max(min, Math.min(max,
                prefs.getInt(key, def)));
        val[0].setText(label.of(cur));
        labelsOut[idx] = val[0];
        final long[] lastWriteRaw = {0};
        FxSliderView slider = new FxSliderView(
                (cur - min) / (float) (max - min), fraction -> {
                    int v = Math.round(min + fraction * (max - min));
                    val[0].setText(label.of(v));
                    if (extra != null) extra.run();
                    long now = System.currentTimeMillis();
                    if (now - lastWriteRaw[0] >= 120
                            || fraction <= 0f || fraction >= 1f) {
                        lastWriteRaw[0] = now;
                        prefs.edit().putInt(key, v).apply();
                        PlayerService.refreshAudioFx();
                    }
                });
        slider.setContentDescription(title);
        slider.setA11yRange(min, max, cur, v -> label.of(v));
        slidersOut[idx] = slider;
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 30));
        slp.leftMargin = Ui.dp(this, 60);
        slp.topMargin = Ui.dp(this, 2);
        wrap.addView(slider, slp);
        return wrap;
    }

    private View fxSwitchRow(int color, String glyph, String title,
                             String sub, String key, boolean def) {
        LinearLayout wrap = fxRowBase(color, glyph, title, sub, null);
        LinearLayout row = (LinearLayout) wrap.getChildAt(0);
        final BoolFn onToggle = on -> {
            prefs.edit().putBoolean(key, on).apply();
            PlayerService.refreshAudioFx();
        };
        final Switch sw = coloredSwitch(
                prefs.getBoolean(key, def), onToggle);
        // Penyegar untuk reset section: samakan posisi
        // switch dengan pref yang sudah ditulis reset,
        // tanpa memicu listener (tidak menulis ulang/
        // refresh audio per switch; reset melakukannya
        // sekali di akhir).
        fxRowRefreshers.put(key, () -> {
            sw.setOnCheckedChangeListener(null);
            sw.setChecked(prefs.getBoolean(key, def));
            sw.setOnCheckedChangeListener(
                    (b, checked) -> onToggle.run(checked));
        });
        sw.setContentDescription(title);
        row.addView(sw);
        Ui.ripple(row, 12, dark);
        row.setOnClickListener(v ->
                sw.setChecked(!sw.isChecked()));
        return wrap;
    }

    private void style8dRadios(View[] dots, int selected) {
        for (int i = 0; i < dots.length; i++) {
            FrameLayout f = (FrameLayout) dots[i];
            f.removeAllViews();
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            if (i == selected) {
                bg.setColor(Ui.ACCENT);
                f.setBackground(bg);
                View dot = new View(this);
                GradientDrawable dbg = new GradientDrawable();
                dbg.setShape(GradientDrawable.OVAL);
                dbg.setColor(0xFFFFFFFF);
                dot.setBackground(dbg);
                f.addView(dot, Ui.centered(Ui.dp(this, 10),
                        Ui.dp(this, 10)));
            } else {
                bg.setColor(Color.TRANSPARENT);
                bg.setStroke(Math.max(1, Ui.dp(this, 2)),
                        dark ? 0xFF3A3A3C : 0xFFD1D1D6);
                f.setBackground(bg);
            }
        }
    }

    /** Slider mendatar aksen pink seperti mock. */
    private class FxSliderView extends View {
        private float fraction;
        private final java.util.function.Consumer<Float> onChange;
        private int a11yMin = 0, a11yMax = 100;
        private FxLabel a11yLabel;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG);

        FxSliderView(float initial,
                     java.util.function.Consumer<Float> onChange) {
            super(SettingsActivity.this);
            this.fraction = Math.max(0f, Math.min(1f, initial));
            this.onChange = onChange;
        }

        void setFraction(float f) {
            fraction = Math.max(0f, Math.min(1f, f));
            invalidate();
        }

        void setA11yRange(int min, int max, int cur,
                          FxLabel label) {
            a11yMin = min;
            a11yMax = max;
            a11yLabel = label;
            setFocusable(true);
        }

        private int a11yValue() {
            return Math.round(a11yMin
                    + fraction * (a11yMax - a11yMin));
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(
                android.view.accessibility
                        .AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.SeekBar");
            if (a11yLabel != null) {
                info.setRangeInfo(android.view.accessibility
                        .AccessibilityNodeInfo.RangeInfo.obtain(
                        android.view.accessibility
                                .AccessibilityNodeInfo.RangeInfo
                                .RANGE_TYPE_INT,
                        a11yMin, a11yMax, a11yValue()));
                CharSequence desc = getContentDescription();
                info.setContentDescription(
                        (desc == null ? "" : desc + ", ")
                                + a11yLabel.of(a11yValue()));
            }
            info.addAction(android.view.accessibility
                    .AccessibilityNodeInfo.AccessibilityAction
                    .ACTION_SCROLL_FORWARD);
            info.addAction(android.view.accessibility
                    .AccessibilityNodeInfo.AccessibilityAction
                    .ACTION_SCROLL_BACKWARD);
        }

        @Override
        public boolean performAccessibilityAction(int action,
                android.os.Bundle args) {
            float step = 1f / Math.max(1, a11yMax - a11yMin);
            if (action == android.view.accessibility
                    .AccessibilityNodeInfo
                    .ACTION_SCROLL_FORWARD) {
                setFraction(Math.min(1f, fraction + step));
                onChange.accept(fraction);
                return true;
            }
            if (action == android.view.accessibility
                    .AccessibilityNodeInfo
                    .ACTION_SCROLL_BACKWARD) {
                setFraction(Math.max(0f, fraction - step));
                onChange.accept(fraction);
                return true;
            }
            return super.performAccessibilityAction(action, args);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float cy = getHeight() / 2f;
            // Bulatan lebih kecil (8dp), ruang ujung 10dp
            // > radius: utuh kedua ujung. Bar rounded penuh.
            float left = Ui.dp(getContext(), 10);
            float right = getWidth() - Ui.dp(getContext(), 10);
            float x = left + fraction * (right - left);
            float trackR = Ui.dp(getContext(), 2.5f);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(dark ? 0xFF636366 : 0xFFC7C7CC);
            canvas.drawRoundRect(new android.graphics.RectF(
                    left, cy - trackR, right, cy + trackR),
                    trackR, trackR, paint);
            paint.setColor(Ui.ACCENT);
            if (x > left) {
                canvas.drawRoundRect(new android.graphics.RectF(
                        left, cy - trackR,
                        Math.max(x, left + trackR * 2), cy + trackR),
                        trackR, trackR, paint);
            }
            canvas.drawCircle(x, cy, Ui.dp(getContext(), 8), paint);
            paint.setColor(dark ? 0xFF1C1C1E : 0xFFFFFFFF);
            canvas.drawCircle(x, cy, Ui.dp(getContext(), 5.5f), paint);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            if (!isEnabled()) return false;
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                case android.view.MotionEvent.ACTION_MOVE: {
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(
                                true);
                    }
                    float left = Ui.dp(getContext(), 10);
                    float right = getWidth() - Ui.dp(getContext(), 10);
                    float f = right <= left ? 0f
                            : (event.getX() - left) / (right - left);
                    f = Math.max(0f, Math.min(1f, f));
                    if (f != fraction) {
                        fraction = f;
                        invalidate();
                        onChange.accept(f);
                    }
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(
                                false);
                    }
                    // Nilai akhir selalu ditulis.
                    onChange.accept(fraction);
                    performClick();
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }
    }

    /**
     * Diagram Audio 8D: titik ungu bergerak di jalurnya
     * sesuai pilihan (Orbit elips, Bounce garis kiri-kanan,
     * Figure-8, Drift jalur mengembara), seperti foto Denny.
     */
    private class Fx8dView extends View {
        // Denny 2026-12-28: titik mini-diagram pilihan
        // (Orbit/Bounce/Figure-8/Drift) juga bergerak
        // mengikuti garisnya, bukan diam di satu titik;
        // diagram besar dan mini sama-sama beranimasi,
        // bedanya hanya ukuran titik/kepala.
        private final boolean big;
        private boolean running = true;
        private int mode = 2;
        private int speedSec = 13;
        private int depth = 85;
        private double phase = 0;
        private long lastMs = 0;
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG);

        Fx8dView(boolean big) {
            super(SettingsActivity.this);
            this.big = big;
        }

        void setMode(int m) {
            mode = m;
            if (!big) {
                // Fase awal mini berbeda per pilihan supaya
                // titiknya langsung terlihat di jalurnya.
                phase = m == 0 ? 0 : m == 1 ? Math.PI / 2
                        : m == 3 ? 2.2 : Math.PI / 2;
                lastMs = 0;
            }
            invalidate();
        }
        void setRunning(boolean r) {
            running = r;
            lastMs = 0;
            invalidate();
        }
        void setSpeedSec(int s) { speedSec = Math.max(4, s); }
        void setDepth(int d) { depth = d; invalidate(); }

        private float[] pointAt(double t, float cx, float cy,
                                float rx, float ry) {
            double x, y;
            switch (mode) {
                case 0: // Orbit
                    x = Math.sin(t);
                    y = -Math.cos(t) * 0.62;
                    break;
                case 1: // Bounce
                    x = Math.sin(t);
                    y = 0;
                    break;
                case 3: { // Drift: kurva terbuka persis foto/
                    // mock Denny — celah di kiri atas, meruncing
                    // di kiri, menyapu ke ujung bawah, naik
                    // cekung di kanan ke titik ungu kanan atas.
                    // Titik berjalan di kurva yang sama lalu
                    // kembali ke awal; audio tidak berubah.
                    double u = ((t / (Math.PI * 2)) % 1 + 1) % 1;
                    double[][] seg = {
                        {-0.38,-0.60, -0.72,-0.48, -0.98,-0.25, -1.00,0.02},
                        {-1.00,0.02, -0.82,0.38, -0.35,0.72, 0.10,1.00},
                        {0.10,1.00, -0.02,0.62, 0.28,0.34, 0.62,-0.05},
                        {0.62,-0.05, 0.88,-0.34, 0.82,-0.68, 0.45,-0.84}};
                    int si = Math.min(3, (int) (u * 4));
                    double v = u * 4 - si, w = 1 - v;
                    double[] g = seg[si];
                    x = w*w*w*g[0] + 3*w*w*v*g[2]
                            + 3*w*v*v*g[4] + v*v*v*g[6];
                    y = w*w*w*g[1] + 3*w*w*v*g[3]
                            + 3*w*v*v*g[5] + v*v*v*g[7];
                    break;
                }
                default: // Figure-8 (lemniskat)
                    // Faktor x lama 1,35 membuat garis
                    // dimentokkan ke pinggir dan titik
                    // kepotong di tepi (foto Denny);
                    // sekarang |x|<=1 seperti mode lain.
                    double s = Math.sin(t), c = Math.cos(t);
                    double den = 1 + s * s;
                    x = c / den;
                    y = s * c / den * 1.5;
                    break;
            }
            // Kedalaman 0% = titik di tengah (audio tanpa
            // pan), bukan tetap bergerak jauh.
            double amp = depth / 100.0;
            return new float[]{(float) (cx + x * rx * amp),
                    (float) (cy + y * ry)};
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            // Garis jangan dimentokkan ke pinggir: sisakan
            // ruang selebar halo titik + 4dp di semua sisi
            // supaya titik tidak pernah kepotong tepi.
            float halo = Ui.dp(getContext(), big ? 15 : 8);
            float rx = Math.min(getWidth() * 0.40f,
                    cx - halo - Ui.dp(getContext(), 4));
            float ry = Math.min(getHeight() * 0.40f,
                    cy - halo - Ui.dp(getContext(), 4));
            rx = Math.max(rx, Ui.dp(getContext(), 8));
            ry = Math.max(ry, Ui.dp(getContext(), 6));
            // Jalur.
            android.graphics.Path path = new android.graphics.Path();
            for (int i = 0; i <= 180; i++) {
                float[] pt = pointAt(i / 180.0 * Math.PI * 2,
                        cx, cy, rx, ry);
                if (i == 0) path.moveTo(pt[0], pt[1]);
                else path.lineTo(pt[0], pt[1]);
            }
            if (mode != 1 && mode != 3) path.close();
            paint.setStyle(android.graphics.Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f,
                    Ui.dp(getContext(), 1.2f)));
            paint.setColor(dark ? 0xFF3A3A3C : 0xFFD8D8DE);
            canvas.drawPath(path, paint);
            // Kepala di tengah.
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(dark ? 0xFF3A3A3C : 0xFFE3E3E8);
            float headR = Math.min(getWidth(), getHeight())
                    * (big ? 0.13f : 0.20f);
            canvas.drawCircle(cx, cy, headR, paint);
            canvas.drawCircle(cx - headR, cy, headR * 0.32f, paint);
            canvas.drawCircle(cx + headR, cy, headR * 0.32f, paint);
            android.graphics.Path nose = new android.graphics.Path();
            nose.moveTo(cx - headR * 0.35f, cy - headR * 0.85f);
            nose.lineTo(cx + headR * 0.35f, cy - headR * 0.85f);
            nose.lineTo(cx, cy - headR * 1.35f);
            nose.close();
            canvas.drawPath(nose, paint);
            // Titik ungu bergerak mengikuti garisnya
            // (diagram besar dan mini-diagram pilihan).
            // Kurangi animasi: diagram diam.
            boolean animate = running
                    && !Ui.reduceAnimations(getContext());
            if (animate) {
                long now = System.currentTimeMillis();
                if (lastMs > 0 && isShown()) {
                    phase += (now - lastMs) / 1000.0 / speedSec
                            * Math.PI * 2;
                }
                lastMs = now;
            }
            double t = phase;
            float[] dot = pointAt(t, cx, cy, rx, ry);
            paint.setColor(0x338B5CF6);
            canvas.drawCircle(dot[0], dot[1],
                    halo, paint);
            paint.setColor(0xFF8B5CF6);
            canvas.drawCircle(dot[0], dot[1],
                    Ui.dp(getContext(), big ? 8 : 5), paint);
            if (animate && isShown()) {
                postInvalidateDelayed(33);
            }
        }
    }

    /**
     * Slider vertikal satu band equalizer: rel abu, titik abu
     * seperti mock. Sentuh/seret untuk mengubah.
     */
    private class EqSliderView extends View {
        private int level;
        private final java.util.function.IntConsumer onLevel;
        private String bandLabel = ""; int thumbColor = 0xFFFA2D55;

        void setBandLabel(String label) {
            bandLabel = label;
            setFocusable(true);
        }

        @Override
        public void onInitializeAccessibilityNodeInfo(
                android.view.accessibility
                        .AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(info);
            info.setClassName("android.widget.SeekBar");
            info.setRangeInfo(android.view.accessibility
                    .AccessibilityNodeInfo.RangeInfo.obtain(
                    android.view.accessibility
                            .AccessibilityNodeInfo.RangeInfo
                            .RANGE_TYPE_INT,
                    AudioFx.BAND_MIN_MB, AudioFx.BAND_MAX_MB,
                    level));
            info.setContentDescription(bandLabel + ", "
                    + String.format(java.util.Locale.US,
                            "%+.1f dB", level / 100.0));
            info.addAction(android.view.accessibility
                    .AccessibilityNodeInfo.AccessibilityAction
                    .ACTION_SCROLL_FORWARD);
            info.addAction(android.view.accessibility
                    .AccessibilityNodeInfo.AccessibilityAction
                    .ACTION_SCROLL_BACKWARD);
        }

        @Override
        public boolean performAccessibilityAction(int action,
                android.os.Bundle args) {
            if (action == android.view.accessibility
                    .AccessibilityNodeInfo
                    .ACTION_SCROLL_FORWARD) {
                level = AudioFx.clampBand(level + 100);
                invalidate();
                onLevel.accept(level);
                return true;
            }
            if (action == android.view.accessibility
                    .AccessibilityNodeInfo
                    .ACTION_SCROLL_BACKWARD) {
                level = AudioFx.clampBand(level - 100);
                invalidate();
                onLevel.accept(level);
                return true;
            }
            return super.performAccessibilityAction(action, args);
        }
        private final android.graphics.Paint paint =
                new android.graphics.Paint(
                        android.graphics.Paint.ANTI_ALIAS_FLAG);

        EqSliderView(int initialLevel,
                     java.util.function.IntConsumer onLevel) {
            super(SettingsActivity.this);
            this.level = AudioFx.clampBand(initialLevel);
            this.onLevel = onLevel;
        }

        void setLevel(int newLevel) {
            level = AudioFx.clampBand(newLevel);
            invalidate();
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float top = Ui.dp(getContext(), 12);
            float bottom = getHeight() - Ui.dp(getContext(), 12);
            float fraction = AudioFx.fractionFromLevel(level);
            float thumbY = bottom - fraction * (bottom - top);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(0xCCFFFFFF);
            canvas.drawRoundRect(new android.graphics.RectF(
                    cx - Ui.dp(getContext(), 2), top,
                    cx + Ui.dp(getContext(), 2), bottom),
                    Ui.dp(getContext(), 2), Ui.dp(getContext(), 2),
                    paint);
            // Tanda 0 dB putus-putus di tengah.
            paint.setColor(dark ? 0xFF636366 : 0xFFC7C7CC);
            float midY = (top + bottom) / 2f;
            for (float x = cx - Ui.dp(getContext(), 14);
                    x < cx + Ui.dp(getContext(), 14);
                    x += Ui.dp(getContext(), 6)) {
                canvas.drawCircle(x, midY, Ui.dp(getContext(), 1),
                        paint);
            }
            paint.setColor(thumbColor);
            canvas.drawCircle(cx, thumbY, Ui.dp(getContext(), 8),
                    paint);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent event) {
            if (!isEnabled()) return false;
            switch (event.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                case android.view.MotionEvent.ACTION_MOVE: {
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(
                                true);
                    }
                    float top = Ui.dp(getContext(), 12);
                    float bottom = getHeight()
                            - Ui.dp(getContext(), 12);
                    float fraction = bottom <= top ? 0.5f
                            : 1f - (event.getY() - top)
                                    / (bottom - top);
                    int newLevel = AudioFx.levelFromFraction(fraction);
                    if (newLevel != level) {
                        level = newLevel;
                        invalidate();
                        onLevel.accept(level);
                    }
                    return true;
                }
                case android.view.MotionEvent.ACTION_UP:
                case android.view.MotionEvent.ACTION_CANCEL:
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(
                                false);
                    }
                    onLevel.accept(level);
                    performClick();
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }
    }

    private int downloadsGen = 0;

    private void showDownloadsPage() {
        page = PAGE_DOWNLOADS;
        LinearLayout col = subPage(
                t("Unduhan offline", "Offline downloads"));
        TextView loading = Ui.text(this,
                t("Memuat unduhan\u2026", "Loading downloads\u2026"),
                14, false, p.muted);
        loading.setGravity(Gravity.CENTER);
        col.addView(loading, topLp(20));
        final int myGen = ++downloadsGen;
        // Pindai file/metadata di latar belakang.
        Ui.io(() -> {
            java.util.List<InnerTube.Song> list =
                    Downloads.list(this);
            // Urutan unduh dipertahankan: unduhan album/
            // playlist tidak terbalik di daftar dan
            // Putar semua.
            long total = Downloads.totalBytes(this);
            java.util.List<InnerTube.Song> missing =
                    Downloads.missingDownloads(this);
            java.util.Map<String, Long> sizes =
                    new java.util.HashMap<>();
            for (InnerTube.Song song : list) {
                java.io.File f = Downloads.fileFor(
                        this, song.videoId);
                sizes.put(song.videoId,
                        f == null ? -1L : f.length());
            }
            Ui.main(() -> {
                if (myGen != downloadsGen
                        || page != PAGE_DOWNLOADS
                        || isFinishing() || isDestroyed()) {
                    return;
                }
                renderDownloads(col, list, total, missing,
                        sizes);
            });
        });
    }

    private void renderDownloads(LinearLayout col,
            final java.util.List<InnerTube.Song> songs,
            long totalBytes,
            java.util.List<InnerTube.Song> missing,
            java.util.Map<String, Long> sizes) {
        // Buang indikator loading, isi ulang isi halaman
        // sesudah header (indeks 0).
        while (col.getChildCount() > 1) {
            col.removeViewAt(1);
        }

        TextView summary = Ui.text(this, songs.isEmpty()
                ? t("Belum ada lagu tersimpan di perangkat ini",
                        "No songs saved on this device yet")
                : songs.size() + " "
                        + t("lagu", songs.size() == 1
                                ? "song" : "songs")
                        + " \u2022 " + Downloads.formatBytes(
                                totalBytes)
                        + (AudioFx.isOfflineMode(this)
                                ? " \u2022 " + t("mode offline aktif",
                                        "offline mode on")
                                : ""),
                14, false, p.muted);
        LinearLayout.LayoutParams summaryLp = topLp(14);
        summaryLp.leftMargin = Ui.dp(this, 6);
        col.addView(summary, summaryLp);

        if (songs.isEmpty()) {
            LinearLayout card = group();
            LinearLayout inner = new LinearLayout(this);
            inner.setOrientation(LinearLayout.VERTICAL);
            inner.setGravity(Gravity.CENTER_HORIZONTAL);
            inner.setPadding(Ui.dp(this, 24), Ui.dp(this, 32),
                    Ui.dp(this, 24), Ui.dp(this, 32));
            FrameLayout iconCircle = new FrameLayout(this);
            GradientDrawable circleBg = new GradientDrawable();
            circleBg.setShape(GradientDrawable.OVAL);
            circleBg.setColor(p.surface2);
            iconCircle.setBackground(circleBg);
            Ui.IconView dl = new Ui.IconView(this, Ui.IconView.DOWNLOAD);
            dl.setIconColor(p.muted);
            dl.setStrokeUnits(2f);
            iconCircle.addView(dl,
                    Ui.centered(Ui.dp(this, 30), Ui.dp(this, 30)));
            inner.addView(iconCircle, new LinearLayout.LayoutParams(
                    Ui.dp(this, 68), Ui.dp(this, 68)));
            TextView emptyTitle = Ui.text(this,
                    t("Belum ada unduhan", "No downloads yet"),
                    18, true, p.text);
            emptyTitle.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams emptyTitleLp = topLp(16);
            inner.addView(emptyTitle, emptyTitleLp);
            TextView emptySub = Ui.text(this,
                    t("Unduh lagu dari menu titik tiga pada lagu, "
                                    + "lalu lagu tersimpan muncul di "
                                    + "sini dan bisa diputar tanpa "
                                    + "internet.",
                            "Download a song from its three-dot menu; "
                                    + "saved songs appear here and "
                                    + "play without internet."),
                    14, false, p.muted);
            emptySub.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams emptySubLp = topLp(8);
            inner.addView(emptySub, emptySubLp);
            card.addView(inner);
            col.addView(card, topLp(14));
            restorePageScroll(currentScroll, PAGE_DOWNLOADS);
            return;
        }

        // Putar semua: pill flat monokrom, ikon play standar.
        LinearLayout playAll = new LinearLayout(this);
        playAll.setOrientation(LinearLayout.HORIZONTAL);
        playAll.setGravity(Gravity.CENTER);
        playAll.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        GradientDrawable playAllBg = new GradientDrawable();
        playAllBg.setCornerRadius(Ui.dp(this, 999));
        playAllBg.setColor(dark ? 0xFFF5F5F7 : 0xFF111111);
        playAll.setBackground(playAllBg);
        Ui.IconView playIcon = new Ui.IconView(this, Ui.IconView.PLAY);
        playIcon.setIconColor(dark ? 0xFF111111 : 0xFFFFFFFF);
        playAll.addView(playIcon, new LinearLayout.LayoutParams(
                Ui.dp(this, 20), Ui.dp(this, 20)));
        TextView playAllText = Ui.text(this,
                "  " + t("Putar semua", "Play all"), 16, true,
                dark ? 0xFF111111 : 0xFFFFFFFF);
        playAll.addView(playAllText);
        Ui.rippleNeutral(playAll, 999, !dark);
        playAll.setOnClickListener(v -> playDownloads(songs, 0));
        col.addView(playAll, topLp(14));

        LinearLayout listCard = group();
        for (int i = 0; i < songs.size(); i++) {
            final int index = i;
            final InnerTube.Song song = songs.get(i);
            if (i > 0) listCard.addView(divider());
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 10),
                    Ui.dp(this, 10), Ui.dp(this, 10));
            Ui.RoundImage cover = new Ui.RoundImage(this, 10);
            cover.setBackgroundColor(p.surface2);
            // Mode offline: jangan sentuh jaringan hanya
            // untuk sampul; placeholder flat saja.
            if (!AudioFx.isOfflineMode(this)
                    && song.thumbnail != null
                    && song.thumbnail.startsWith("http")) {
                Img.load(cover, song.thumbnail, 160);
            }
            row.addView(cover, new LinearLayout.LayoutParams(
                    Ui.dp(this, 52), Ui.dp(this, 52)));
            LinearLayout meta = new LinearLayout(this);
            meta.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams metaLp =
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            metaLp.leftMargin = Ui.dp(this, 13);
            meta.addView(Ui.oneLine(Ui.text(this,
                    song.title == null || song.title.isEmpty()
                            ? t("Tanpa judul", "Untitled")
                            : song.title,
                    16, true, p.text)));
            Long size = sizes.get(song.videoId);
            String sub = InnerTube.cleanDisplayArtistText(
                    song.displayArtist == null
                            || song.displayArtist.isEmpty()
                            ? (song.artist == null ? ""
                                    : song.artist)
                            : song.displayArtist,
                    song.artistId == null ? ""
                            : song.artistId)
                    + (song.durationSec > 0
                            ? " \u2022 " + durationLabel(
                                    song.durationSec)
                            : "")
                    + (size != null && size >= 0
                            ? " \u2022 " + Downloads.formatBytes(
                                    size)
                            : " \u2022 " + t("file hilang",
                                    "file missing"));
            TextView subTv = Ui.oneLine(Ui.text(this, sub,
                    13.5f, false, p.muted));
            LinearLayout.LayoutParams subLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            subLp.topMargin = Ui.dp(this, 3);
            meta.addView(subTv, subLp);
            row.addView(meta, metaLp);
            FrameLayout trashBtn = new FrameLayout(this);
            Ui.IconView trash = new Ui.IconView(this, Ui.IconView.TRASH);
            trash.setIconColor(p.muted);
            trash.setStrokeUnits(1.9f);
            trashBtn.addView(trash,
                    Ui.centered(Ui.dp(this, 21), Ui.dp(this, 21)));
            trashBtn.setContentDescription(
                    t("Hapus unduhan", "Delete download") + " "
                            + (song.title == null ? ""
                                    : song.title));
            trashBtn.setFocusable(true);
            Ui.ripple(trashBtn, 999, dark);
            Ui.expandTouch(trashBtn);
            trashBtn.setOnClickListener(v -> confirmDeleteDownload(song));
            row.addView(trashBtn, new LinearLayout.LayoutParams(
                    Ui.dp(this, 42), Ui.dp(this, 42)));
            row.setContentDescription(
                    (song.title == null ? "" : song.title)
                            + ", " + sub + ". "
                            + t("Ketuk untuk memutar",
                                    "Tap to play"));
            Ui.ripple(row, 0, dark);
            row.setOnClickListener(v -> playDownloads(songs, index));
            listCard.addView(row);
        }
        col.addView(listCard, topLp(14));

        TextView note = Ui.text(this,
                t("Ketuk lagu untuk memutar unduhan dari lagu itu. "
                                + "File tersimpan di perangkat dan "
                                + "tetap bisa diputar tanpa internet.",
                        "Tap a song to play downloads from there. "
                                + "Files stay on this device and "
                                + "play without internet."),
                13.5f, false, p.muted);
        note.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams noteLp = topLp(16);
        noteLp.leftMargin = Ui.dp(this, 12);
        noteLp.rightMargin = Ui.dp(this, 12);
        col.addView(note, noteLp);
        if (missing != null && !missing.isEmpty()) {
            TextView miss = Ui.text(this,
                    missing.size() + " " + t(
                            "unduhan tercatat tapi filenya "
                                    + "hilang; unduh lagi dari "
                                    + "menu lagu",
                            "downloads are recorded but their "
                                    + "files are missing; download "
                                    + "again from the song menu"),
                    13.5f, false, p.muted);
            miss.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams missLp = topLp(10);
            missLp.leftMargin = Ui.dp(this, 12);
            missLp.rightMargin = Ui.dp(this, 12);
            col.addView(miss, missLp);
        }
        // Daftar dimuat async: pulihkan lagi sesudah isi
        // penuh ada, bukan saat halaman masih "Memuat".
        restorePageScroll(currentScroll, PAGE_DOWNLOADS);
    }

    private static String durationLabel(int durationSec) {
        int h = durationSec / 3600;
        int m = (durationSec % 3600) / 60;
        int s = durationSec % 60;
        return h > 0
                ? h + ":" + (m < 10 ? "0" : "") + m
                        + ":" + (s < 10 ? "0" : "") + s
                : m + ":" + (s < 10 ? "0" : "") + s;
    }

    /** Putar antrean unduhan offline mulai dari indeks ini. */
    private void playDownloads(java.util.List<InnerTube.Song> songs,
                               int index) {
        if (songs == null || songs.isEmpty()) return;
        try {
            JSONArray queue = new JSONArray();
            for (InnerTube.Song s : songs) queue.put(s.toJson());
            Intent intent = new Intent(this, PlayerService.class)
                    .setAction(PlayerService.ACTION_PLAY_QUEUE)
                    .putExtra("queue", queue.toString())
                    .putExtra("index",
                            Math.max(0, Math.min(index,
                                    songs.size() - 1)));
            if (Build.VERSION.SDK_INT >= 26) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
            toast(t("Memutar unduhan offline",
                    "Playing offline downloads"));
            startActivity(new Intent(this, PlayerActivity.class));
        } catch (Throwable t) {
            toast(t("Lagu gagal diputar", "Could not play the song"));
        }
    }

    private void confirmDeleteDownload(final InnerTube.Song song) {
        InnerTube.Song current = PlayerService.currentSong();
        boolean playingThis = current != null
                && song.videoId.equals(current.videoId);
        confirm(t("Hapus unduhan?", "Delete download?"),
                (song.title == null ? "" : song.title)
                        + t(" dihapus dari perangkat. Lagu tetap "
                                        + "bisa diputar lewat streaming "
                                        + "dan diunduh lagi nanti.",
                                " will be removed from this device. "
                                        + "It can still stream and be "
                                        + "downloaded again later.")
                        + (playingThis
                                ? t(" Lagu ini sedang diputar "
                                                + "atau dijeda.",
                                        " This song is playing "
                                                + "or paused.")
                                : ""),
                t("Hapus", "Delete"), () -> {
                    Downloads.delete(this, song.videoId);
                    toast(Downloads.isDownloaded(
                            this, song.videoId)
                            ? t("Unduhan gagal dihapus",
                                    "Could not delete download")
                            : t("Unduhan dihapus",
                                    "Download deleted"));
                    showDownloadsPage();
                });
    }

    // ---- cache / account / about / diagnostics ------------------------------

    private long dirSize(File f) {
        if (f == null || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += dirSize(k);
        return total;
    }

    private String cacheSizeLabel() {
        return Downloads.formatBytes(dirSize(getCacheDir()))
                + " " + t("tersimpan", "stored");
    }

    private void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        try { f.delete(); } catch (Throwable ignored) {}
    }

    private void confirm(String title, String message,
                         String positive, Runnable action) {
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(title));
        TextView msg = Ui.text(this, message, 15, false, p.muted);
        msg.setGravity(Gravity.CENTER);
        msg.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20),
                Ui.dp(this, 14));
        panel.addView(msg);
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12),
                Ui.dp(this, 12));
        final android.app.Dialog[] dlg = new android.app.Dialog[1];
        TextView cancel = Ui.text(this, t("Batal", "Cancel"),
                16, true, p.muted);
        cancel.setGravity(Gravity.CENTER);
        cancel.setMinHeight(Ui.dp(this, 48));
        cancel.setContentDescription(t("Batal", "Cancel"));
        cancel.setFocusable(true);
        Ui.ripple(cancel, 999, dark);
        cancel.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        cancel.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
        });
        btns.addView(cancel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ok = Ui.text(this, positive, 16, true, 0xFFFF453A);
        ok.setGravity(Gravity.CENTER);
        ok.setMinHeight(Ui.dp(this, 48));
        ok.setContentDescription(positive);
        ok.setFocusable(true);
        Ui.ripple(ok, 999, dark);
        ok.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        ok.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
            action.run();
        });
        btns.addView(ok, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        panel.addView(btns);
        dlg[0] = frostedPanel(panel);
    }

    private void confirmClearCache() {
        confirm(t("Hapus cache?", "Clear cache?"),
                t("Cache lagu & gambar dihapus. "
                        + "Lagu berikutnya dimuat ulang dari awal.",
                        "Song & image cache will be deleted. "
                                + "The next song loads from scratch."),
                t("Hapus", "Clear"), () -> {
                    Ui.io(() -> {
                        Downloads.ClearResult r =
                                Downloads.clearCache(this);
                        Ui.main(() -> {
                            if (isFinishing()
                                    || isDestroyed()) return;
                            // Cache memori gambar/konten ikut
                            // dibersihkan.
                            try { Img.clearMemoryCache(); }
                            catch (Throwable ignored) {}
                            try {
                                Api.clearContentCaches(this);
                            } catch (Throwable ignored) {}
                            String filesWord = r.deletedFiles == 1
                                    ? "file" : "files";
                            toast(r.failedFiles > 0
                                    || r.protectedFiles > 0
                                    ? t("Cache dihapus sebagian: "
                                            + r.deletedFiles
                                            + " berkas, "
                                            + (r.failedFiles
                                                    + r.protectedFiles)
                                            + " berkas terproteksi/"
                                            + "gagal",
                                            "Cache partly cleared: "
                                            + r.deletedFiles
                                            + " files, "
                                            + (r.failedFiles
                                                    + r.protectedFiles)
                                            + " protected/failed")
                                    : t("Cache dihapus ("
                                            + r.deletedFiles
                                            + " berkas)",
                                            "Cache cleared ("
                                            + r.deletedFiles + " "
                                            + filesWord + ")"));
                            int y = currentScroll == null ? 0
                                    : currentScroll.getScrollY();
                            build();
                            if (currentScroll != null && y > 0) {
                                final ScrollView sv =
                                        currentScroll;
                                sv.post(() -> sv.scrollTo(0, y));
                            }
                        });
                    });
                });
    }

    private void confirmLogout() {
        confirm(t("Keluar dari akun?", "Sign out?"),
                t("Kamu keluar dari YouTube Music "
                                + "di aplikasi ini.",
                        "You will sign out of YouTube Music in this app."),
                t("Keluar", "Sign out"), () -> {
                    try { PlayerService.stopForLogout(); }
                    catch (Throwable ignored) {}
                    Auth.clear(this);
                    InnerTube.authCookie = "";
                    try {
                        CookieManager.getInstance().removeAllCookies(null);
                        CookieManager.getInstance().flush();
                    } catch (Throwable ignored) {}
                    try {
                        android.webkit.WebStorage.getInstance()
                                .deleteAllData();
                    } catch (Throwable ignored) {}
                    // Cache konten akun lama dibuang; foto/
                    // email lama tidak tertinggal.
                    try { Api.clearContentCaches(this); }
                    catch (Throwable ignored) {}
                    try { Img.clearMemoryCache(); }
                    catch (Throwable ignored) {}
                    emailAttempted.clear();
                    NativeData.setRaw(this, NativeData.KEY_ACCOUNT, "null");
                    toast(t("Sudah keluar dari akun", "Signed out"));
                    Intent i = new Intent(this, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    startActivity(i);
                    finish();
                });
    }

    private String versionName() {
        try {
            return getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    // Denny (2027-01-01): About shows the channel from the
    // version form alone — trailing number (x.y.z) is Beta,
    // normal version (x.y) is Stable. Nothing else changes.
    private String versionChannel() {
        String v = versionName();
        int dots = 0;
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) == '.') dots++;
        }
        return dots >= 2 ? "Beta" : "Stable";
    }
    // Pill di Tentang/What's new huruf besar semua
    // (Denny 2027-01-01); footer tetap Beta/Stable.
    private String versionChannelPill() {
        return versionChannel().toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * About rame seperti contoh yang disetujui Denny
     * (2026-12-18): latar pastel gradasi + confetti, ikon
     * aplikasi gradasi, pill versi, fitur berikon lucu,
     * baris sosmed berlogo yang bisa diklik/salin, tombol
     * gradasi penutup. Versi dari versionName(), tidak
     * hardcode.
     */
    private boolean aboutShowing = false;

    private void showAbout() {
        if (aboutShowing) return;
        aboutShowing = true;
        final AlertDialog[] dlg = new AlertDialog[1];
        // Bingkai luar tetap: gradasi + sudut bulat + clip
        // outline di sini, isi yang scroll di dalamnya --
        // sudut tidak ikut bergeser/hilang saat di-scroll
        // (sebelumnya latar nempel di isi yang bergerak).
        FrameLayout frame = new FrameLayout(this);
        // Latar transparan frosted sama popup Kualitas audio
        // (alpha 0xDB seperti SongMenu.frostedBg + blur
        // belakang di bawah), gradasi pastelnya tetap.
        GradientDrawable bgGrad = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xDBFFF1F2, 0xDBF5F3FF, 0xDBEFF6FF});
        bgGrad.setCornerRadius(Ui.dp(this, 28));
        bgGrad.setStroke(Math.max(1, Ui.dp(this, 1)), 0x1F000000);
        frame.setBackground(bgGrad);
        frame.setClipToOutline(true);
        frame.setClipChildren(true);
        final float cornerPx = Ui.dp(this, 28);
        frame.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view,
                                   android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(),
                        view.getHeight(), cornerPx);
            }
        });
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        // Clip sudut bulat dari frame induk (clipToOutline di
        // atas); ScrollView tanpa latar tidak diberi outline.
        scroll.setClipChildren(true);
        scroll.setClipToPadding(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 22), Ui.dp(this, 18),
                Ui.dp(this, 22), Ui.dp(this, 20));
        scroll.addView(col);
        frame.addView(scroll, Ui.matchParent());

        // Baris atas: confetti + tombol X.
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView confetti = Ui.text(this,
                "\uD83C\uDFB5 \u2728 \uD83C\uDFB6 \uD83D\uDCAB",
                15, false, p.muted);
        top.addView(confetti, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout close = new FrameLayout(this);
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.OVAL);
        closeBg.setColor(0xFFFFFFFF);
        close.setBackground(closeBg);
        Ui.IconView x = new Ui.IconView(this, Ui.IconView.X);
        x.setIconColor(0xFF111111);
        x.setStrokeUnits(2.2f);
        close.addView(x, Ui.centered(Ui.dp(this, 16), Ui.dp(this, 16)));
        close.setContentDescription(t("Tutup", "Close"));
        close.setFocusable(true);
        Ui.rippleColor(close, 999, 0x26000000);
        Ui.expandTouch(close);
        close.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
        });
        top.addView(close, new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        col.addView(top);

        // Logo garis-garis dari ikon aplikasi (Denny,
        // 2026-12-28: logo aplikasi selanjutnya) + nama +
        // tagline. Bukan lagi tile gradasi + ikon generik.
        Ui.WaveBeatLogoView logo = new Ui.WaveBeatLogoView(this);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 132), Ui.dp(this, 84));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        logoLp.topMargin = Ui.dp(this, 10);
        col.addView(logo, logoLp);

        TextView name = Ui.text(this, "WaveBeat", 30, true, 0xFF111111);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nameLp = topLp(12);
        name.setLayoutParams(nameLp);
        col.addView(name);
        TextView tagline = Ui.text(this,
                t("MUSIK UNTUK SEMUA SUASANA",
                        "MUSIC FOR EVERY MOOD"),
                12, true, 0xFFBE185D);
        tagline.setGravity(Gravity.CENTER);
        tagline.setLetterSpacing(0.18f);
        col.addView(tagline);

        TextView aboutTitle = Ui.text(this,
                t("Tentang WaveBeat", "About WaveBeat"),
                20, true, 0xFF111111);
        LinearLayout.LayoutParams atLp = topLp(20);
        aboutTitle.setLayoutParams(atLp);
        col.addView(aboutTitle);

        LinearLayout pillRow = new LinearLayout(this);
        pillRow.setOrientation(LinearLayout.HORIZONTAL);
        pillRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView pill = Ui.text(this, "v" + versionName()
                        + " " + versionChannelPill(),
                13, true, 0xFFFFFFFF);
        pill.setSingleLine(true); pill.setIncludeFontPadding(false);
        pill.setGravity(Gravity.CENTER);
        GradientDrawable pillBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF8B5CF6, 0xFFEC4899});
        pillBg.setCornerRadius(Ui.dp(this, 999));
        pill.setBackground(pillBg);
        pill.setPadding(Ui.dp(this, 13), Ui.dp(this, 6),
                Ui.dp(this, 13), Ui.dp(this, 6));
        pillRow.addView(pill);
        TextView halo = Ui.text(this,
                t("Halo, Sobat Musik!", "Hello, Music Friend!")
                        + " \uD83D\uDC4B\uD83C\uDFA7",
                15.5f, true, 0xFF111111);
        halo.setSingleLine(true); halo.setMaxLines(1);
        halo.setEllipsize(null); halo.setIncludeFontPadding(true);
        halo.setAutoSizeTextTypeUniformWithConfiguration(11,16,1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        LinearLayout.LayoutParams haloLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        haloLp.leftMargin = Ui.dp(this,12);
        pillRow.addView(halo, haloLp);
        LinearLayout.LayoutParams prLp = topLp(10);
        pillRow.setLayoutParams(prLp);
        col.addView(pillRow);

        TextView desc = Ui.text(this, t(
                "WaveBeat adalah teman setiamu untuk mendengarkan "
                        + "musik, membuat playlist, dan menikmati beat "
                        + "favoritmu kapan saja, di mana saja. "
                        + "\uD83C\uDFB6\u2728",
                "WaveBeat is your loyal friend for listening to "
                        + "music, making playlists, and enjoying your "
                        + "favourite beats anytime, anywhere. "
                        + "\uD83C\uDFB6\u2728"),
                14.5f, false, 0xFF3F3F46);
        LinearLayout.LayoutParams descLp = topLp(10);
        desc.setLayoutParams(descLp);
        col.addView(desc);

        TextView why = Ui.text(this,
                t("Kenapa WaveBeat?", "Why WaveBeat?"),
                17, true, 0xFF111111);
        LinearLayout.LayoutParams whyLp = topLp(20);
        why.setLayoutParams(whyLp);
        col.addView(why);

        String[][] feats = {
            {"\uD83C\uDFA7", "0xFFEDE9FE",
             t("Musik Tanpa Batas", "Unlimited Music"),
             t("Katalog YouTube Music siap menemani harimu",
               "The YouTube Music catalogue for your day")},
            {"\uD83D\uDD0A", "0xFFFCE7F3",
             t("Audio Jernih & Berkualitas", "Clear, Quality Audio"),
             t("Kualitas mengikuti sumber dan koneksimu",
               "Quality follows the source and your connection")},
            {"\u26A1", "0xFFE0F2FE",
             t("Ringan & Cepat", "Light & Fast"),
             t("Buka aplikasi langsung siap dipakai",
               "Opens ready to use")},
            {"\uD83C\uDFA8", "0xFFDCFCE7",
             t("Tampilan Kekinian", "Modern Look"),
             t("Warna-warni, animasi halus, lirik kata demi kata",
               "Colourful, smooth animations, word-by-word lyrics")},
            {"\uD83D\uDC96", "0xFFFFEDD5",
             t("Gratis & Selalu Update", "Free & Always Updated"),
             t("Pembaruan langsung dari dalam aplikasi",
               "Updates right inside the app")},
        };
        for (String[] f : feats) {
            col.addView(aboutFeatureRow(f[0],
                    (int) Long.parseLong(f[1].substring(2), 16),
                    f[2], f[3]), topLp(9));
        }

        TextView follow = Ui.text(this,
                t("Ikuti Kami", "Follow Us"), 17, true, 0xFF111111);
        LinearLayout.LayoutParams folLp = topLp(22);
        follow.setLayoutParams(folLp);
        col.addView(follow);

        col.addView(aboutSocialRow(Ui.IconView.TIKTOK, 0xFF111111,
                "TikTok", "@dennydamara98",
                "https://www.tiktok.com/@dennydamara98"), topLp(9));
        col.addView(aboutSocialRow(Ui.IconView.INSTAGRAM, 0xFFEC4899,
                "Instagram", "@its.denny1998",
                "https://www.instagram.com/its.denny1998"), topLp(9));
        col.addView(aboutSocialRow(Ui.IconView.THREADS, 0xFF111111,
                "Threads", "@its.denny1998",
                "https://www.threads.net/@its.denny1998"), topLp(9));
        col.addView(aboutSocialRow(Ui.IconView.FACEBOOK, 0xFF1877F2,
                "Facebook", "Denny Damara",
                "https://www.facebook.com/share/1QVGii9gqK/"), topLp(9));
        col.addView(aboutSocialRow(Ui.IconView.X_SOCIAL, 0xFF111111,
                "X", "@Dennydamara3598",
                "https://x.com/Dennydamara3598"), topLp(9));
        col.addView(aboutSocialRow(Ui.IconView.TELEGRAM, 0xFF229ED9,
                "Telegram", "@wavebeatmusic",
                "https://t.me/wavebeatmusic"), topLp(9));
        col.addView(aboutSocialRow(Ui.IconView.GITHUB, 0xFF111111,
                "GitHub", "Denny3598",
                "https://github.com/Denny3598"), topLp(9));

        TextView cta = Ui.text(this, t(
                "Mantap! Mulai Dengerin \uD83C\uDFB6",
                "Great! Start Listening \uD83C\uDFB6"),
                16, true, 0xFFFFFFFF);
        cta.setGravity(Gravity.CENTER);
        GradientDrawable ctaBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF8B5CF6, 0xFFEC4899, 0xFFF97316});
        ctaBg.setCornerRadius(Ui.dp(this, 999));
        cta.setBackground(ctaBg);
        cta.setPadding(Ui.dp(this, 18), Ui.dp(this, 14),
                Ui.dp(this, 18), Ui.dp(this, 14));
        cta.setContentDescription(t(
                "Mulai dengarkan, kembali ke Beranda",
                "Start listening, back to Home"));
        cta.setFocusable(true);
        Ui.rippleWhite(cta, 999);
        cta.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
            // CTA benar-benar menuju Beranda untuk mulai
            // mendengarkan, bukan hanya menutup dialog.
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
            finish();
        });
        LinearLayout.LayoutParams ctaLp = topLp(24);
        cta.setLayoutParams(ctaLp);
        col.addView(cta);

        TextView foot = Ui.text(this,
                t("Dibuat dengan \u2764\uFE0F di Indonesia",
                        "Made with \u2764\uFE0F in Indonesia")
                        + "\n\u00A9 "
                        + java.util.Calendar.getInstance()
                                .get(java.util.Calendar.YEAR)
                        + " WaveBeat \u2022 "
                        + t("Versi", "Version") + " " + versionName()
                        + " " + versionChannel()
                        + " \uD83C\uDF0A",
                12.5f, false, 0xFF52525B);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = topLp(16);
        foot.setLayoutParams(footLp);
        col.addView(foot);

        dlg[0] = new AlertDialog.Builder(this).setView(frame).create();
        activeDialog = dlg[0];
        dlg[0].setOnDismissListener(d -> aboutShowing = false);
        if (dlg[0].getWindow() != null) {
            Window w = dlg[0].getWindow();
            w.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            Color.TRANSPARENT));
            // Dim + blur belakang persis popup frosted lain
            // (SongMenu.showPopup center).
            w.setDimAmount(0.34f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (Build.VERSION.SDK_INT >= 31) {
                w.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                w.getAttributes().setBlurBehindRadius(Ui.dp(this, 28));
            }
        }
        dlg[0].show();
        if (dlg[0].getWindow() != null) {
            int w = Math.min(Ui.dp(this, 560),
                    (int) (getResources().getDisplayMetrics()
                            .widthPixels * 0.92f));
            int h = (int) (getResources().getDisplayMetrics().heightPixels
                    * 0.88f);
            dlg[0].getWindow().setLayout(w, h);
        }
    }

    private View aboutFeatureRow(String emoji, int pastel,
                                 String title, String sub) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 11),
                Ui.dp(this, 14), Ui.dp(this, 11));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(pastel);
        bg.setCornerRadius(Ui.dp(this, 18));
        row.setBackground(bg);
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable cBg = new GradientDrawable();
        cBg.setShape(GradientDrawable.OVAL);
        cBg.setColor(0xFFFFFFFF);
        circle.setBackground(cBg);
        TextView e = Ui.text(this, emoji, 19, false, 0xFF111111);
        e.setGravity(Gravity.CENTER);
        circle.addView(e, Ui.centered(Ui.dp(this, 40), Ui.dp(this, 40)));
        row.addView(circle, new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 40)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 12);
        TextView titleTv = Ui.text(this, title, 15.5f, true,
                0xFF111111);
        titleTv.setMaxLines(2);
        meta.addView(titleTv);
        TextView subTv = Ui.text(this, sub, 13, false,
                0xFF52525B);
        subTv.setMaxLines(3);
        meta.addView(subTv);
        row.addView(meta, metaLp);
        return row;
    }

    private View aboutSocialRow(int iconType, int iconColor,
                                String name, String handle, String url) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 11),
                Ui.dp(this, 14), Ui.dp(this, 11));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(Ui.dp(this, 18));
        row.setBackground(bg);
        Ui.IconView icon = new Ui.IconView(this, iconType);
        icon.setIconColor(iconColor);
        icon.setStrokeUnits(2f);
        row.addView(icon, new LinearLayout.LayoutParams(
                Ui.dp(this, 28), Ui.dp(this, 28)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 12);
        meta.addView(Ui.oneLine(Ui.text(this, name, 15.5f, true,
                0xFF111111)));
        meta.addView(Ui.oneLine(Ui.text(this, handle, 13, false,
                0xFF71717A)));
        row.addView(meta, metaLp);
        Ui.IconView copy = new Ui.IconView(this, Ui.IconView.COPY);
        copy.setIconColor(0xFFA1A1AA);
        copy.setStrokeUnits(1.9f);
        FrameLayout copyBtn = new FrameLayout(this);
        copyBtn.addView(copy, Ui.centered(Ui.dp(this, 20), Ui.dp(this, 20)));
        copyBtn.setContentDescription(
                t("Salin", "Copy") + " " + name + " " + handle);
        copyBtn.setFocusable(true);
        Ui.ripple(copyBtn, 999, false);
        Ui.expandTouch(copyBtn);
        copyBtn.setOnClickListener(v -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                if (cm == null) throw new Exception("no clip");
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText(name, handle));
                toast(t("Disalin: ", "Copied: ") + handle);
            } catch (Throwable ignored) {
                toast(t("Salin gagal", "Copy failed"));
            }
        });
        row.addView(copyBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        TextView chev = Ui.text(this, "\u203A", 22, false, 0xFFA1A1AA);
        row.addView(chev);
        row.setContentDescription(name + " " + handle);
        row.setFocusable(true);
        // Kartu Tentang selalu terang: ripple aksen terang.
        Ui.ripple(row, 18, false);
        row.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse(url)));
            } catch (Throwable t) {
                toast(t("Tautan tidak bisa dibuka: ",
                        "Could not open link: ") + url);
            }
        });
        return row;
    }


    // ---- Bahasa konten / wilayah / romanisasi ----

    /** Nama bahasa aman untuk kode di luar Lang.CODES
     *  (th/vi/de/fr/dll dari negara otomatis). */
    private String langName(String code) {
        int idx = Lang.indexOf(code);
        if (idx >= 0) return Lang.NAMES[idx];
        try {
            String name = new java.util.Locale(code)
                    .getDisplayLanguage(
                            new java.util.Locale(langCode));
            return name == null || name.isEmpty() ? code : name;
        } catch (Throwable t) {
            return code;
        }
    }

    private String contentLanguageLabel() {
        String choice = ContentLocale.languageChoice(this);
        String fallbackNote = ContentLocale
                .contentHlFallsBack(this)
                ? " (" + t("konten Bahasa Indonesia",
                        "Indonesian content") + ")" : "";
        if (ContentLocale.AUTO.equals(choice)) {
            // Izin ditolak/belum ada: jujur tampilkan fallback
            // yang benar-benar dipakai (bahasa aplikasi).
            if (!ContentLocale.hasLocationPermission(this)) {
                return t("Otomatis (izin lokasi mati)",
                        "Automatic (location off)") + ": "
                        + langName(langCode) + fallbackNote;
            }
            String country = ContentLocale.autoCountry(this);
            if (country.isEmpty()) {
                return t("Otomatis dari lokasi",
                        "Automatic from location") + ": "
                        + langName(langCode) + fallbackNote;
            }
            // Bahasa yang benar-benar dipakai hl(), termasuk
            // negara yang jatuh ke bahasa lain.
            String label = t("Otomatis dari lokasi",
                    "Automatic from location") + " ("
                    + langName(ContentLocale.hl()) + ")";
            return ContentLocale.autoCountryStale(this)
                    ? label + " \u2022 " + t("data lama",
                            "old data") : label;
        }
        if (ContentLocale.FOLLOW.equals(choice)) {
            return t("Ikuti bahasa aplikasi",
                    "Follow app language") + fallbackNote;
        }
        return langName(choice) + fallbackNote;
    }

    private void pickContentLanguage() {
        String[] labels = new String[Lang.NAMES.length + 2];
        labels[0] = t("Ikuti bahasa aplikasi",
                "Follow app language");
        System.arraycopy(Lang.NAMES, 0, labels, 1,
                Lang.NAMES.length);
        labels[labels.length - 1] = t("Otomatis dari lokasi",
                "Automatic from location");
        String choice = ContentLocale.languageChoice(this);
        int checked = ContentLocale.AUTO.equals(choice)
                ? labels.length - 1
                : ContentLocale.FOLLOW.equals(choice) ? 0
                : Lang.indexOf(choice) + 1;
        pick(t("Bahasa konten", "Content language"), labels,
                checked, which -> {
                    String value = which == 0
                            ? ContentLocale.FOLLOW
                            : which == labels.length - 1
                                    ? ContentLocale.AUTO
                                    : Lang.CODES[which - 1];
                    prefs.edit().putString("contentLanguage", value)
                            .apply();
                    contentLocaleChanged(
                            ContentLocale.AUTO.equals(value));
                });
    }

    private String contentRegionLabel() {
        String choice = ContentLocale.regionChoice(this);
        if (ContentLocale.AUTO.equals(choice)) {
            if (!ContentLocale.hasLocationPermission(this)) {
                return t("Otomatis (izin lokasi mati)",
                        "Automatic (location off)") + ": "
                        + ContentLocale.countryName(this, "ID");
            }
            String country = ContentLocale.autoCountry(this);
            if (country.isEmpty()) {
                return t("Otomatis dari lokasi",
                        "Automatic from location") + ": "
                        + ContentLocale.countryName(this, "ID");
            }
            String label = t("Otomatis dari lokasi",
                    "Automatic from location") + " ("
                    + ContentLocale.countryName(this, country)
                    + ")";
            return ContentLocale.autoCountryStale(this)
                    ? label + " \u2022 " + t("data lama",
                            "old data") : label;
        }
        return ContentLocale.countryName(this, choice);
    }

    private void pickContentRegion() {
        final String[] countries =
                ContentLocale.countriesSorted(this);
        String[] labels = new String[countries.length + 1];
        for (int i = 0; i < countries.length; i++) {
            labels[i] = ContentLocale.countryName(
                    this, countries[i]);
        }
        labels[labels.length - 1] = t("Otomatis dari lokasi",
                "Automatic from location");
        String choice = ContentLocale.regionChoice(this);
        int checked = labels.length - 1;
        for (int i = 0; i < countries.length; i++) {
            if (countries[i].equals(choice)) {
                checked = i;
                break;
            }
        }
        pick(t("Wilayah konten", "Content region"), labels,
                checked, which -> {
                    String value = which == labels.length - 1
                            ? ContentLocale.AUTO
                            : countries[which];
                    prefs.edit().putString("contentRegion", value)
                            .apply();
                    contentLocaleChanged(
                            ContentLocale.AUTO.equals(value));
                });
    }

    /**
     * Bahasa/wilayah konten berubah: cache konten lama
     * dibuang, tab utama dimuat ulang saat kembali, dan
     * mode otomatis meminta izin lokasi perkiraan sekali
     * (hanya untuk negara konten; bahasa aplikasi tidak
     * pernah berubah karena lokasi).
     */
    private void contentLocaleChanged(boolean autoChosen) {
        Api.clearContentCaches(this);
        prefs.edit().putInt("contentVersion",
                prefs.getInt("contentVersion", 0) + 1).apply();
        if (autoChosen
                && !ContentLocale.hasLocationPermission(this)) {
            toast(t("Izin lokasi perkiraan hanya untuk "
                            + "bahasa dan negara konten. Bahasa "
                            + "aplikasi tidak berubah karena lokasi",
                    "Approximate location is only for content "
                            + "language and country. The app "
                            + "language never changes from "
                            + "location"));
            if (Build.VERSION.SDK_INT >= 23) {
                // Jangan recreate sebelum hasil izin jelas:
                // recreate membatalkan permintaan izin.
                requestPermissions(new String[]{
                        android.Manifest.permission
                                .ACCESS_COARSE_LOCATION}, 77);
                return;
            }
        }
        if (autoChosen) {
            ContentLocale.refreshFromLocation(this, () ->
                    safeRecreate());
        } else {
            safeRecreate();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions,
                grantResults);
        if (requestCode == 77) {
            boolean granted = grantResults.length > 0
                    && grantResults[0]
                            == android.content.pm.PackageManager
                                    .PERMISSION_GRANTED;
            if (granted) {
                ContentLocale.refreshFromLocation(this, () ->
                        safeRecreate());
            } else {
                toast(t("Tanpa izin lokasi, dipakai fallback "
                                + "yang tampil di baris bahasa/"
                                + "wilayah konten",
                        "Without location permission, the "
                                + "fallback shown on the content "
                                + "language/region rows is used"));
                safeRecreate();
            }
        }
    }

    private String romanisationLabel() {
        switch (romanisationMode(this)) {
            case "always":
                return t("Selalu tampil", "Always show");
            case "hide":
                return t("Sembunyikan", "Hide");
            default:
                return t("Otomatis", "Automatic");
        }
    }

    private void pickRomanisation() {
        String[] labels = {t("Otomatis", "Automatic"),
                t("Selalu tampil", "Always show"),
                t("Sembunyikan", "Hide")};
        String mode = romanisationMode(this);
        int checked = "always".equals(mode) ? 1
                : "hide".equals(mode) ? 2 : 0;
        pick(t("Romanisasi lirik", "Lyrics romanisation"),
                labels, checked, which -> {
                    prefs.edit().putString("romanisation",
                            which == 1 ? "always"
                                    : which == 2 ? "hide" : "auto")
                            .apply();
                    romanisationMode(this);
                    recreate();
                });
    }

    // ---- Tab awal / timer tidur bawaan / kualitas unduhan ----

    private String[] startTabLabels() {
        return new String[]{t("Beranda", "Home"),
                t("Jelajahi", "Explore"), t("Radio", "Radio"),
                t("Perpus", "Library"), t("Cari", "Search")};
    }

    private String startTabLabel() {
        int tab = Math.max(0, Math.min(4,
                prefs.getInt("startTab", 0)));
        return startTabLabels()[tab];
    }

    private void pickStartTab() {
        int checked = Math.max(0, Math.min(4,
                prefs.getInt("startTab", 0)));
        pick(t("Tab awal", "Start tab"), startTabLabels(),
                checked, which -> {
                    prefs.edit().putInt("startTab", which).apply();
                    recreate();
                });
    }

    private String sleepDefaultLabel() {
        int m = sleepDefaultMinutes(this);
        return m <= 0 ? t("Mati", "Off")
                : m + " " + t("menit", "minutes");
    }

    private void pickSleepDefault() {
        final int[] options = {0, 5, 15, 30, 45, 60};
        String[] labels = new String[options.length];
        int checked = 0;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i] == 0 ? t("Mati", "Off")
                    : options[i] + " " + t("menit", "minutes");
            if (options[i] == sleepDefaultMinutes(this)) {
                checked = i;
            }
        }
        pick(t("Timer tidur bawaan", "Default sleep timer"),
                labels, checked, which -> {
                    int minutes = options[which];
                    prefs.edit().putInt("sleepDefault", minutes)
                            .apply();
                    // Timer bawaan mulai menghitung saat
                    // mulai memutar berikutnya, bukan sejak
                    // dipilih (jeda/belum ada lagu tidak
                    // menghabiskan waktunya). Memilih Mati
                    // tidak membatalkan timer manual.
                    toast(minutes > 0
                            ? t("Timer tidur bawaan berlaku "
                                            + "saat mulai memutar "
                                            + "berikutnya",
                                    "Default sleep timer applies "
                                            + "when playback next "
                                            + "starts")
                            : t("Timer tidur bawaan mati",
                                    "Default sleep timer off"));
                    recreate();
                });
    }

    private String downloadQualityLabel() {
        switch (downloadQuality(this)) {
            case "low": return t("Rendah", "Low");
            case "medium": return t("Sedang", "Medium");
            default: return t("Tinggi", "High");
        }
    }

    private void pickDownloadQuality() {
        String[] labels = {t("Rendah (hemat data)",
                        "Low (data saver)"),
                t("Sedang", "Medium"), t("Tinggi", "High")};
        String q = downloadQuality(this);
        int checked = "low".equals(q) ? 0
                : "medium".equals(q) ? 1 : 2;
        pick(t("Kualitas unduhan", "Download quality"), labels,
                checked, which -> {
                    prefs.edit().putString("downloadQuality",
                            which == 0 ? "low"
                                    : which == 1 ? "medium" : "high")
                            .apply();
                    recreate();
                });
    }

    // ---- Tentang: privasi / lisensi / bagikan ----

    private void showTextPanel(String title, String body) {
        TextView tv = Ui.text(this, body, 14.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, Ui.dp(this, 6), pad, pad);
        tv.setLineSpacing(0, 1.25f);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(title));
        panel.addView(tv);
        frostedPanel(panel);
    }

    private void showPrivacy() {
        String body =
                t("Akun dan sesi",
                        "Account and session")
                + "\n" + t("WaveBeat memakai akun YouTube Music yang kamu hubungkan untuk Beranda, playlist, suka, riwayat, dan perubahan playlist. Sesi login (cookie/token) tersimpan di HP ini dan dikirim ke layanan Google/YouTube Music saat memuat konten, serta ke host stream yang diberikan server (mis. googlevideo) saat lagu diputar atau diunduh. Login bisa lewat halaman login Google di aplikasi (WebView) atau kode perangkat Google (OAuth).",
                        "WaveBeat uses the YouTube Music account you connect for Home, playlists, likes, history, and playlist changes. Your sign-in session (cookies/tokens) is stored on this phone and sent to Google/YouTube Music services when loading content, and to the stream hosts the server provides (e.g. googlevideo) when songs play or download. Sign-in uses Google's sign-in page in the app (WebView) or a Google device code (OAuth).")
                + "\n\n" + t("Pencarian dan pemutaran",
                        "Search and playback")
                + "\n" + t("Kata pencarianmu dikirim ke YouTube Music. Judul, artis, album, durasi, dan ID lagu dikirim ke layanan yang dibutuhkan untuk memutar lagu, mengambil cover, dan mencari lirik.",
                        "Your search words are sent to YouTube Music. Song title, artist, album, duration, and ID are sent to the services needed to play the song, fetch covers, and find lyrics.")
                + "\n\n" + t("Lirik dan cover",
                        "Lyrics and covers")
                + "\n" + t("Lirik diambil dari layanan pihak ketiga: lrc.red, Better Lyrics, LRCLIB, LyricsPlus, UNISON, Musixmatch, Genius, dan YouTube Music. Layanan itu menerima metadata lagu (judul/artis/album/durasi/ID, dan ISRC bila tersedia) untuk mencocokkan lirik. Bila Genius menolak request langsung, pencarian Genius diulang lewat Google Translate. Cover dan cover bergerak bisa dicari dari Apple Music/Apple dengan judul, artis, dan album lagu.",
                        "Lyrics come from third-party services: lrc.red, Better Lyrics, LRCLIB, LyricsPlus, UNISON, Musixmatch, Genius, and YouTube Music. Those services receive song metadata (title/artist/album/duration/ID, and ISRC when available) to match lyrics. When Genius refuses direct requests, the Genius search is repeated through Google Translate. Covers and animated covers may be looked up from Apple Music/Apple using the song title, artist, and album.")
                + "\n\n" + t("Pembaruan aplikasi",
                        "App updates")
                + "\n" + t("Cek pembaruan dan unduhan APK baru memakai GitHub (repositori WaveBeat).",
                        "Update checks and new APK downloads use GitHub (the WaveBeat repository).")
                + "\n\n" + t("Lokasi",
                        "Location")
                + "\n" + t("Izin lokasi perkiraan hanya diminta bila bahasa atau wilayah konten diatur Otomatis dari lokasi, hanya untuk menentukan negara konten. Layanan lokasi/geocoder sistem bisa menerima koordinat perkiraan untuk menentukan negara itu. WaveBeat menyimpan negara hasil dan waktu penentuannya, bukan koordinatmu, dan tidak melacak lokasi terus-menerus di latar belakang. Bahasa aplikasi tidak pernah berubah karena lokasi.",
                        "Approximate location is only requested when content language or region is set to Automatic from location, only to work out the content country. The system location/geocoder service may receive approximate coordinates to determine that country. WaveBeat stores the resulting country and when it was determined, not your coordinates, and does not track location continuously in the background. The app language never changes from location.")
                + "\n\n" + t("Data di perangkat",
                        "Data on this device")
                + "\n" + t("Favorit di HP ini, riwayat, statistik dengar, terbaru dibuka, unduhan, cache, dan pengaturan tersimpan di HP ini. Playlist dan suka akun tetap berada di akun Google/YouTube Music kamu. Cadangan otomatis Android (bila aktif) dapat menyertakan pengaturan WaveBeat, tetapi sesi login, akun, unduhan, dan catatan crash dikecualikan dari cadangan itu. File cadangan pengaturan yang kamu ekspor adalah file pilihanmu dan bisa kamu bagikan ke aplikasi lain; isinya pengaturan saja, tanpa token, email, atau lokasi.",
                        "Favourites on this phone, history, listening statistics, recently opened, downloads, cache, and settings are stored on this phone. Account playlists and likes stay in your Google/YouTube Music account. Android Auto Backup (when on) may include WaveBeat settings, but sign-in session, account, downloads, and crash logs are excluded from it. A settings backup file you export is a file you choose and can share to other apps; it contains settings only, no tokens, email, or location.")
                + "\n\n" + t("Diagnostik",
                        "Diagnostics")
                + "\n" + t("Laporan diagnostik yang kamu salin berisi versi aplikasi, model perangkat, versi Android, status layanan, serta judul/artis dan hasil layanan lirik lagu terakhir. Token, cookie, kata sandi, email, dan lokasi disamarkan sebelum disalin. Laporan hanya terkirim bila kamu sendiri menempelkannya ke aplikasi lain.",
                        "The diagnostics report you copy contains the app version, device model, Android version, service status, and the last song's title/artist and lyric service results. Tokens, cookies, passwords, email, and location are redacted before copying. The report is only sent if you paste it into another app yourself.");
        showTextPanel(t("Kebijakan privasi", "Privacy policy"),
                body);
    }

    private void showLicences() {
        String body =
                t("WaveBeat dibuat oleh Denny Damara dan bukan aplikasi resmi YouTube, Google, atau Apple. Nama dan merek layanan di bawah milik pemiliknya masing-masing.",
                        "WaveBeat is made by Denny Damara and is not an official YouTube, Google, or Apple app. The service names and brands below belong to their respective owners.")
                + "\n\n" + t("WaveBeat tidak membundel pustaka kode pihak ketiga; aplikasi dibangun dengan API Android bawaan.",
                        "WaveBeat bundles no third-party code libraries; it is built with built-in Android APIs.")
                + "\n\n" + t("Font yang dipakai berlisensi SIL Open Font License 1.1 (teks lisensi lengkap tersedia dari penerbit font masing-masing):",
                        "Fonts used are under the SIL Open Font License 1.1 (full licence texts are available from each font publisher):")
                + "\nPlus Jakarta Sans, Poppins, Inter, Montserrat, Nunito, Quicksand, Oswald, Lora, Playfair Display, Caveat, Pacifico, JetBrains Mono."
                + "\n\n" + t("Layanan konten, lirik, cover, dan pembaruan yang dipakai:",
                        "Content, lyric, cover, and update services used:")
                + "\nYouTube Music / Google, Apple Music / Apple, lrc.red, Better Lyrics, LRCLIB, LyricsPlus, UNISON, Musixmatch, Genius, GitHub.";
        showTextPanel(t("Lisensi sumber terbuka",
                "Open-source licences"), body);
    }

    private void shareWaveBeat() {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_SUBJECT, "WaveBeat");
            send.putExtra(Intent.EXTRA_TEXT,
                    "WaveBeat 🎵🌊\nhttps://github.com/Denny3598/"
                            + "WaveBeat/releases/latest");
            startActivity(Intent.createChooser(send,
                    t("Bagikan WaveBeat", "Share WaveBeat")));
        } catch (Throwable ignored) {
            toast(t("Bagikan tidak tersedia",
                    "Sharing unavailable"));
        }
    }

    // ---- Cadangkan & pulihkan pengaturan ----

    private void showBackupRestore() {
        String[] labels = {
                t("Cadangkan pengaturan", "Back up settings"),
                t("Pulihkan pengaturan", "Restore settings")};
        pick(t("Cadangkan & pulihkan pengaturan",
                "Back up & restore settings"), labels, -1,
                which -> {
                    try {
                        if (which == 0) {
                            Intent i = new Intent(
                                    Intent.ACTION_CREATE_DOCUMENT);
                            i.addCategory(
                                    Intent.CATEGORY_OPENABLE);
                            i.setType("application/json");
                            String date = new java.text
                                    .SimpleDateFormat("yyyy-MM-dd",
                                            java.util.Locale.US)
                                    .format(new java.util.Date());
                            i.putExtra(Intent.EXTRA_TITLE,
                                    "wavebeat-pengaturan-" + date
                                            + ".json");
                            startActivityForResult(i, 71);
                        } else {
                            Intent i = new Intent(
                                    Intent.ACTION_OPEN_DOCUMENT);
                            i.addCategory(
                                    Intent.CATEGORY_OPENABLE);
                            // File dari WhatsApp/Drive sering
                            // ber-MIME lain; terima umum.
                            i.setType("*/*");
                            i.putExtra(Intent.EXTRA_MIME_TYPES,
                                    new String[]{
                                            "application/json",
                                            "text/plain",
                                            "application/octet-stream"});
                            startActivityForResult(i, 72);
                        }
                    } catch (Throwable ignored) {
                        toast(t("File tidak bisa dibuka",
                                "Could not open the file"));
                    }
                });
    }

    /**
     * Spesifikasi eksplisit kunci cadangan: tipe + nilai/
     * rentang yang sah. Tanpa akun, unduhan, token, lokasi
     * (contentAutoCountry tidak ikut), atau rahasia.
     * Kunci di luar daftar ini membuat file DITOLAK utuh
     * (bukan diabaikan diam-diam), begitu juga tipe/rentang
     * yang salah, supaya cadangan rusak tidak setengah
     * diterapkan lalu dilaporkan sukses.
     */
    private static boolean backupValueValid(String key,
                                            String type,
                                            Object value) {
        if (key == null || type == null || value == null) {
            return false;
        }
        switch (key) {
            case "coverMotion": case "artistMotion":
            case "reduceAnimations":
            case "wifiOnlyDownloads": case "dataSaver":
            case "keepScreen": case "autoplay":
            case "offlineMode": case "eqEnabled":
            case "fxSoundOn": case "fxTempoOn":
            case "fxStereoOn": case "fxReverbOn":
            case "fx8dOn": case "fxNormalize":
            case "fxReplayGain": case "fxMono":
            case "fxDelayLeft": case "fxBassCentre":
                return "bool".equals(type)
                        && value instanceof Boolean;
            case "accent":
                return intIn(type, value, 0, 5);
            case "startTab":
                return intIn(type, value, 0, 4);
            case "sleepDefault":
                return intOneOf(type, value,
                        new int[]{0, 5, 15, 30, 45, 60});
            case "crossfadeSec":
                return intIn(type, value, 0, 12);
            case "cacheLimitMb":
                return intOneOf(type, value,
                        new int[]{0, 100, 250, 500, 1024});
            case "fxBassBoost": case "fxCrossfeed":
            case "fxVolumeBoost": case "fxCompression":
            case "fxStereoOffset": case "fxReverbAmount":
            case "fxReverbRoom": case "fxReverbDamping":
            case "fxReverbWidth": case "fx8dDepth":
                return intIn(type, value, 0, 100);
            case "fxHeadShadow":
                return intIn(type, value, 100, 2000);
            case "fxTempo":
                return intIn(type, value, 50, 150);
            case "fxPitch":
                return intIn(type, value, -6, 6);
            case "fxTempoPreset":
                return intIn(type, value, 0, 5);
            case "fxStereoWidth":
                return intIn(type, value, -100, 100);
            case "fx8dMode":
                return intIn(type, value, 0, 3);
            case "fx8dSpeed":
                return intIn(type, value, 4, 30);
            case "appIcon":
                return "string".equals(type)
                        && value instanceof String
                        && AppIcons.find((String) value).key
                                .equals(value);
            case "language":
                return "string".equals(type)
                        && value instanceof String
                        && Lang.indexOf((String) value) >= 0
                        && Lang.CODES[Lang.indexOf(
                                (String) value)].equals(value);
            case "contentLanguage":
                return "string".equals(type)
                        && value instanceof String
                        && (ContentLocale.FOLLOW.equals(value)
                                || ContentLocale.AUTO.equals(value)
                                || Lang.CODES[Lang.indexOf(
                                        (String) value)]
                                        .equals(value));
            case "contentRegion": {
                if (!"string".equals(type)
                        || !(value instanceof String)) return false;
                if (ContentLocale.AUTO.equals(value)) return true;
                for (String c : ContentLocale.COUNTRIES) {
                    if (c.equals(value)) return true;
                }
                return false;
            }
            case "romanisation":
                return stringOneOf(type, value,
                        new String[]{"auto", "always", "hide"});
            case "quality": case "downloadQuality":
                return stringOneOf(type, value,
                        new String[]{"low", "medium", "high"});
            case "lyricSource":
                if (!"string".equals(type)
                        || !(value instanceof String)) return false;
                if (NativeData.isAutomaticLabel((String) value)) {
                    return true;
                }
                return stringOneOf(type, value, new String[]{
                        "lrc.red", "Better Lyrics",
                        "LRCLIB", "LyricsPlus", "UNISON",
                        "Musixmatch", "Genius", "YouTube Music"});
            case "lyricSize":
                return stringOneOf(type, value,
                        new String[]{"small", "medium", "large"});
            case "lyric_font": {
                if (!"string".equals(type)
                        || !(value instanceof String)) return false;
                for (String f : LYRIC_FONTS) {
                    if (f.equals(value)) return true;
                }
                return false;
            }
            case "eqPreset": {
                if (!"string".equals(type)
                        || !(value instanceof String)) return false;
                if ("custom".equals(value)) return true;
                for (String k : AudioFx.PRESET_KEYS) {
                    if (k.equals(value)) return true;
                }
                return false;
            }
            case "eq9Preset": {
                if (!"string".equals(type)
                        || !(value instanceof String)) return false;
                for (String k : AudioFx.PRESET9_KEYS) {
                    if (k.equals(value)) return true;
                }
                return false;
            }
            case "eqBands":
                return bandsValid(type, value,
                        AudioFx.BAND_COUNT);
            case "eq9Bands":
                return bandsValid(type, value,
                        AudioFx.BAND9_COUNT);
            default:
                return false;
        }
    }

    private static boolean intIn(String type, Object value,
                                 int min, int max) {
        if (!"int".equals(type)
                || !(value instanceof Number)) return false;
        double d = ((Number) value).doubleValue();
        return d == Math.floor(d) && d >= min && d <= max;
    }

    private static boolean intOneOf(String type, Object value,
                                    int[] allowed) {
        if (!"int".equals(type)
                || !(value instanceof Number)) return false;
        double d = ((Number) value).doubleValue();
        if (d != Math.floor(d)) return false;
        for (int a : allowed) if (d == a) return true;
        return false;
    }

    private static boolean stringOneOf(String type, Object value,
                                       String[] allowed) {
        if (!"string".equals(type)
                || !(value instanceof String)) return false;
        for (String a : allowed) if (a.equals(value)) return true;
        return false;
    }

    private static boolean bandsValid(String type, Object value,
                                      int count) {
        if (!"string".equals(type)
                || !(value instanceof String)) return false;
        String raw = (String) value;
        // Bentuk kanonis saja: digit ASCII, tanda minus,
        // koma; tanpa spasi/plus/digit non-ASCII, panjang
        // dibatasi.
        if (raw.length() > count * 7) return false;
        String[] parts = raw.split(",", -1);
        if (parts.length != count) return false;
        for (String part : parts) {
            if (!part.matches("-?(0|[1-9][0-9]{0,4})")) {
                return false;
            }
            int v = Integer.parseInt(part);
            if (v < AudioFx.BAND_MIN_MB
                    || v > AudioFx.BAND_MAX_MB) return false;
        }
        return true;
    }

    /** Kunci yang dikelola cadangan beserta nilai bawaan:
     *  restore menghapus/mengembalikan kunci yang absen,
     *  bukan hanya merge. */
    private static final Object[][] BACKUP_DEFAULTS = {
            {"coverMotion", true}, {"artistMotion", true},
            {"reduceAnimations", false},
            {"wifiOnlyDownloads", false}, {"dataSaver", false},
            {"keepScreen", true}, {"autoplay", true},
            {"offlineMode", false}, {"eqEnabled", false},
            {"fxSoundOn", true}, {"fxTempoOn", true},
            {"fxStereoOn", true}, {"fxReverbOn", true},
            {"fx8dOn", true}, {"fxNormalize", true},
            {"fxReplayGain", false}, {"fxMono", false},
            {"fxDelayLeft", false}, {"fxBassCentre", true},
            {"accent", 0}, {"startTab", 0},
            {"sleepDefault", 0}, {"crossfadeSec", 0},
            {"cacheLimitMb", 0}, {"fxBassBoost", 100},
            {"fxCrossfeed", 100}, {"fxVolumeBoost", 0},
            {"fxCompression", 0}, {"fxStereoOffset", 30},
            {"fxReverbAmount", 0}, {"fxReverbRoom", 50},
            {"fxReverbDamping", 50}, {"fxReverbWidth", 100},
            {"fx8dDepth", 85}, {"fxHeadShadow", 700},
            {"fxTempo", 100}, {"fxPitch", 0},
            {"fxTempoPreset", 0}, {"fxStereoWidth", 50},
            {"fx8dMode", 2}, {"fx8dSpeed", 13},
            {"language", "id"}, {"contentLanguage", "follow"},
            {"contentRegion", "ID"}, {"romanisation", "auto"},
            {"quality", "high"}, {"downloadQuality", "high"},
            {"lyricSource", "Otomatis"},
            {"lyricSize", "medium"},
            {"lyric_font", "Plus Jakarta Sans"},
    };

    private String backupJson() throws Exception {
        JSONObject settings = new JSONObject();
        // Semua kunci terkelola ditulis eksplisit (nilai
        // saat ini atau bawaan) supaya restore benar-benar
        // memulihkan keadaan, bukan merge.
        for (Object[] def : BACKUP_DEFAULTS) {
            String key = (String) def[0];
            Object v = prefs.getAll().containsKey(key)
                    ? prefs.getAll().get(key) : def[1];
            String type = v instanceof Boolean ? "bool"
                    : v instanceof Integer ? "int" : "string";
            if ("lyricSource".equals(key)
                    && NativeData.isAutomaticLabel(
                            String.valueOf(v))) {
                v = "Otomatis";
            }
            if (!backupValueValid(key, type, v)) v = def[1];
            settings.put(key, new JSONObject()
                    .put("type", type).put("value", v));
        }
        for (java.util.Map.Entry<String, ?> e
                : prefs.getAll().entrySet()) {
            if (settings.has(e.getKey())) continue;
            Object v = e.getValue();
            String type = v instanceof Boolean ? "bool"
                    : v instanceof Integer ? "int"
                    : v instanceof String ? "string" : "";
            if (type.isEmpty() || !backupValueValid(
                    e.getKey(), type, v)) continue;
            settings.put(e.getKey(), new JSONObject()
                    .put("type", type).put("value", v));
        }
        // Preset + bands yang mustahil di UI dinormalisasi
        // ke Kustom, tidak ditampilkan sebagai preset lain.
        normalizePresetBands(settings, "eq9Preset", "eq9Bands",
                AudioFx.PRESET9_KEYS, AudioFx.PRESET9_BANDS);
        JSONObject root = new JSONObject();
        root.put("app", "WaveBeat");
        root.put("version", 1);
        root.put("theme", NativeData.theme(this));
        root.put("settings", settings);
        root.put("exportedAt", System.currentTimeMillis());
        root.put("appVersion", versionName());
        return root.toString(2);
    }

    private static void normalizePresetBands(
            JSONObject settings, String presetKey,
            String bandsKey, String[] presetKeys,
            int[][] presetBands) {
        try {
            JSONObject preset = settings.optJSONObject(presetKey);
            JSONObject bands = settings.optJSONObject(bandsKey);
            if (preset == null || bands == null) return;
            String name = preset.optString("value");
            if ("custom".equals(name)) return;
            int idx = -1;
            for (int i = 0; i < presetKeys.length; i++) {
                if (presetKeys[i].equals(name)) idx = i;
            }
            if (idx < 0 || idx >= presetBands.length) return;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < presetBands[idx].length; i++) {
                if (i > 0) sb.append(",");
                sb.append(presetBands[idx][i]);
            }
            if (!sb.toString().equals(
                    bands.optString("value"))) {
                preset.put("value", "custom");
            }
        } catch (Throwable ignored) {}
    }

    private void writeBackup(android.net.Uri uri) {
        Ui.io(() -> {
            boolean ok = false;
            try {
                // JSON dibuat utuh dulu sebelum berkas tujuan
                // dipotong.
                byte[] bytes = backupJson().getBytes(
                        java.nio.charset.StandardCharsets.UTF_8);
                try (java.io.OutputStream out =
                        getContentResolver()
                                .openOutputStream(uri, "wt")) {
                    if (out != null) {
                        out.write(bytes);
                        out.flush();
                        if (out instanceof java.io
                                .FileOutputStream) {
                            ((java.io.FileOutputStream) out)
                                    .getFD().sync();
                        }
                        ok = true;
                    }
                }
            } catch (Throwable ignored) {
                ok = false;
            }
            final boolean done = ok;
            Ui.main(() -> toast(done
                    ? t("Pengaturan dicadangkan",
                            "Settings backed up")
                    : t("Cadangan gagal", "Backup failed")));
        });
    }

    /** Pemeriksaan teks JSON ketat: kunci duplikat,
     *  sampah sesudah objek akar, komentar, dan kutip
     *  tunggal ditolak (org.json terlalu longgar). */
    private static boolean strictJsonText(String text) {
        if (text == null) return false;
        String t = text.trim();
        if (!t.startsWith("{") || !t.endsWith("}")) return false;
        java.util.Deque<java.util.Set<String>> stack =
                new java.util.ArrayDeque<>();
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        String lastString = null;
        boolean expectKey = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '\'') return false;
            if (c == '/' && i + 1 < t.length()
                    && (t.charAt(i + 1) == '/'
                            || t.charAt(i + 1) == '*')) {
                return false;
            }
            if (c == '"') {
                int j = i + 1;
                StringBuilder sb = new StringBuilder();
                boolean esc = false;
                while (j < t.length()) {
                    char d = t.charAt(j);
                    if (esc) {
                        sb.append(d);
                        esc = false;
                    } else if (d == '\\') {
                        esc = true;
                    } else if (d == '"') {
                        break;
                    } else {
                        sb.append(d);
                    }
                    j++;
                }
                lastString = sb.toString();
                inString = true;
                i = j - 1;
                continue;
            }
            if (c == '{') {
                depth++;
                stack.push(new java.util.HashSet<>());
                expectKey = true;
            } else if (c == '}') {
                depth--;
                if (depth < 0) return false;
                if (!stack.isEmpty()) stack.pop();
                if (depth == 0 && i != t.length() - 1) {
                    return false; // sampah sesudah akar
                }
            } else if (c == ':' && expectKey) {
                if (lastString == null || stack.isEmpty()) {
                    return false;
                }
                if (!stack.peek().add(lastString)) {
                    return false; // kunci duplikat
                }
                expectKey = false;
            } else if (c == ',') {
                expectKey = depth > 0;
            }
        }
        return depth == 0 && !inString;
    }

    private void readBackup(android.net.Uri uri) {
        Ui.io(() -> {
            String theme = null;
            java.util.Map<String, Object> parsed = null;
            long exportedAt = 0;
            String exportedVersion = "";
            try {
                java.io.ByteArrayOutputStream bos =
                        new java.io.ByteArrayOutputStream();
                try (java.io.InputStream in = getContentResolver()
                        .openInputStream(uri)) {
                    if (in == null) throw new Exception("no stream");
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                        if (bos.size() > 512 * 1024) {
                            throw new Exception("too big");
                        }
                    }
                }
                byte[] raw = bos.toByteArray();
                String text;
                if (raw.length >= 2
                        && (raw[0] & 0xFF) == 0xFF
                        && (raw[1] & 0xFF) == 0xFE) {
                    text = new String(raw,
                            java.nio.charset.StandardCharsets
                                    .UTF_16LE);
                } else if (raw.length >= 2
                        && (raw[0] & 0xFF) == 0xFE
                        && (raw[1] & 0xFF) == 0xFF) {
                    text = new String(raw,
                            java.nio.charset.StandardCharsets
                                    .UTF_16BE);
                } else {
                    text = new String(raw,
                            java.nio.charset.StandardCharsets.UTF_8);
                }
                if (text.startsWith("\uFEFF")) {
                    text = text.substring(1);
                }
                if (!strictJsonText(text)) {
                    throw new Exception("not strict json");
                }
                JSONObject root = new JSONObject(text);
                // Struktur: app/version/theme/settings, plus
                // metadata ekspor opsional. Kunci asing lain
                // ditolak dengan pesan yang bisa ditindaklanjuti.
                java.util.Set<String> allowedRoot =
                        new java.util.HashSet<>(
                                java.util.Arrays.asList("app",
                                        "version", "theme",
                                        "settings", "exportedAt",
                                        "appVersion"));
                java.util.Iterator<String> rootKeys = root.keys();
                while (rootKeys.hasNext()) {
                    if (!allowedRoot.contains(rootKeys.next())) {
                        throw new Exception("unknown root key");
                    }
                }
                Object versionObj = root.get("version");
                if (!"WaveBeat".equals(root.get("app"))
                        || !(versionObj instanceof Number)
                        || ((Number) versionObj).doubleValue()
                                != Math.floor(((Number) versionObj)
                                        .doubleValue())
                        || ((Number) versionObj).intValue() != 1) {
                    throw new Exception("bad file");
                }
                Object themeObj = root.get("theme");
                if (!"dark".equals(themeObj)
                        && !"light".equals(themeObj)
                        && !"system".equals(themeObj)) {
                    throw new Exception("bad theme");
                }
                theme = (String) themeObj;
                exportedAt = root.optLong("exportedAt", 0);
                exportedVersion = root.optString("appVersion",
                        "");
                JSONObject settings =
                        root.optJSONObject("settings");
                if (settings == null) throw new Exception("bad");
                // Validasi SEMUA dulu sebelum menulis apa pun.
                parsed = new java.util.LinkedHashMap<>();
                java.util.Iterator<String> keys = settings.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    JSONObject item = settings.optJSONObject(key);
                    if (item == null || item.length() != 2
                            || !item.has("type")
                            || !item.has("value")) {
                        throw new Exception("bad item");
                    }
                    Object typeObj = item.get("type");
                    Object value = item.get("value");
                    if (!(typeObj instanceof String)
                            || !backupValueValid(key,
                                    (String) typeObj, value)) {
                        throw new Exception("bad value " + key);
                    }
                    if ("lyricSource".equals(key)
                            && NativeData.isAutomaticLabel(
                                    String.valueOf(value))) {
                        value = "Otomatis";
                    }
                    parsed.put(key, value);
                }
                // Preset+bands mustahil UI ditolak.
                checkPresetBands(parsed, "eq9Preset", "eq9Bands",
                        AudioFx.PRESET9_KEYS,
                        AudioFx.PRESET9_BANDS);
            } catch (Throwable t) {
                parsed = null;
            }
            final java.util.Map<String, Object> ready = parsed;
            final String restoredTheme = theme;
            final long exportedAtFinal = exportedAt;
            final String exportedVersionFinal = exportedVersion;
            Ui.main(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (ready == null) {
                    toast(t("File cadangan tidak valid. "
                                    + "Pengaturan tidak berubah",
                            "Invalid backup file. Settings "
                                    + "were not changed"));
                    return;
                }
                // Pratinjau umur/versi sebelum menimpa.
                String when = exportedAtFinal > 0
                        ? new java.text.SimpleDateFormat(
                                "d MMM yyyy HH:mm",
                                new java.util.Locale(langCode))
                                .format(new java.util.Date(
                                        exportedAtFinal))
                        : t("tanggal tidak tercatat",
                                "date not recorded");
                String ver = exportedVersionFinal.isEmpty()
                        ? "" : " \u00b7 WaveBeat v"
                                + exportedVersionFinal;
                confirm(t("Pulihkan pengaturan?",
                                "Restore settings?"),
                        t("Cadangan dari ", "Backup from ")
                                + when + ver + ". "
                                + t("Pengaturan sekarang akan "
                                                + "diganti isi "
                                                + "cadangan ini.",
                                        "Current settings will be "
                                                + "replaced by this "
                                                + "backup."),
                        t("Pulihkan", "Restore"),
                        () -> applyBackup(ready, restoredTheme));
            });
        });
    }

    private static void checkPresetBands(
            java.util.Map<String, Object> parsed,
            String presetKey, String bandsKey,
            String[] presetKeys, int[][] presetBands)
            throws Exception {
        Object preset = parsed.get(presetKey);
        Object bands = parsed.get(bandsKey);
        if (!(preset instanceof String)
                || !(bands instanceof String)) return;
        if ("custom".equals(preset)) return;
        int idx = -1;
        for (int i = 0; i < presetKeys.length; i++) {
            if (presetKeys[i].equals(preset)) idx = i;
        }
        if (idx < 0 || idx >= presetBands.length) return;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < presetBands[idx].length; i++) {
            if (i > 0) sb.append(",");
            sb.append(presetBands[idx][i]);
        }
        if (!sb.toString().equals(bands)) {
            throw new Exception("preset/bands mismatch");
        }
    }

    private void applyBackup(
            java.util.Map<String, Object> parsed,
            String restoredTheme) {
        String oldContentLanguage =
                ContentLocale.languageChoice(this);
        String oldContentRegion =
                ContentLocale.regionChoice(this);
        SharedPreferences.Editor ed = prefs.edit();
        // Kunci terkelola yang absen di cadangan kembali
        // ke bawaan (restore penuh, bukan merge).
        for (Object[] def : BACKUP_DEFAULTS) {
            String key = (String) def[0];
            if (!parsed.containsKey(key)) {
                Object v = def[1];
                if (v instanceof Boolean) {
                    ed.putBoolean(key, (Boolean) v);
                } else if (v instanceof Integer) {
                    ed.putInt(key, (Integer) v);
                } else {
                    ed.putString(key, String.valueOf(v));
                }
            }
        }
        for (java.util.Map.Entry<String, Object> e
                : parsed.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Boolean) {
                ed.putBoolean(e.getKey(), (Boolean) v);
            } else if (v instanceof Number) {
                ed.putInt(e.getKey(),
                        ((Number) v).intValue());
            } else {
                ed.putString(e.getKey(), (String) v);
            }
        }
        if (!ed.commit()) {
            toast(t("Pengaturan gagal dipulihkan",
                    "Settings could not be restored"));
            return;
        }
        boolean applied = true;
        NativeData.setRaw(this, NativeData.KEY_THEME,
                JSONObject.quote(restoredTheme));
        if (!restoredTheme.equals(NativeData.theme(this))) {
            applied = false;
        }
        if (!AppIcons.apply(this, AppIcons.find(
                AppIcons.currentKey(this)))) {
            applied = false;
        }
        // Cache konten hanya dibuang bila bahasa/wilayah
        // benar-benar berubah.
        boolean localeChanged = !oldContentLanguage.equals(
                ContentLocale.languageChoice(this))
                || !oldContentRegion.equals(
                        ContentLocale.regionChoice(this));
        if (localeChanged) {
            Api.clearContentCaches(this);
            prefs.edit().putInt("contentVersion",
                    prefs.getInt("contentVersion", 0) + 1)
                    .apply();
            if (ContentLocale.usesAuto(this)
                    && ContentLocale.hasLocationPermission(this)) {
                ContentLocale.refreshFromLocation(this, () ->
                        safeRecreate());
            }
        }
        romanisationMode(this);
        PlayerService.setModes(PlayerService.shuffle,
                PlayerService.repeat, savedAutoplay(this));
        PlayerService.refreshAudioFx();
        langCode = Lang.code(this);
        toast(applied
                ? t("Pengaturan dipulihkan",
                        "Settings restored")
                : t("Pengaturan dipulihkan sebagian, "
                                + "ada yang gagal diterapkan",
                        "Settings partly restored, "
                                + "some could not be applied"));
        safeRecreate();
    }

    /**
     * Sanitasi diagnostik sebelum ditampilkan/disalin:
     * token/cookie/bearer/poToken, email, query URL, dan
     * string acak panjang (fragmen token) diganti
     * <redacted>. Di luar redaksi rahasia itu, tidak ada
     * pemotongan baris, stack trace, atau panjang laporan
     * (Denny, 2026-12-29).
     */
    private static String sanitizeDiagnostics(String raw) {
        if (raw == null) return "";
        String out = raw;
        // Header cookie/authorization utuh (semua cookie,
        // bukan hanya yang pertama).
        out = out.replaceAll(
                "(?im)^(cookie|set-cookie|authorization)\\s*:.*$",
                "$1: <redacted>");
        out = out.replaceAll(
                "(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+",
                "$1<redacted>");
        out = out.replaceAll(
                "(?i)\\b(SAPISID|SAPISIDHASH|SID|HSID|SSID|"
                        + "APISID|__Secure-[A-Za-z0-9_-]+|"
                        + "poToken|pot|token|access_token|"
                        + "refresh_token|id_token|client_secret|"
                        + "api[_-]?key|password|passwd|secret|"
                        + "cookie|authorization|auth)\\b"
                        + "\\s*[:=]\\s*[^\\s,;|&]+",
                "$1=<redacted>");
        // Fragment URL berisi token.
        out = out.replaceAll(
                "(?i)#([^\\s]*?(access_token|id_token|token)"
                        + "[^\\s]*)",
                "#<redacted>");
        // JWT, termasuk segmen pendek.
        out = out.replaceAll(
                "eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+"
                        + "\\.[A-Za-z0-9_-]+",
                "<redacted>");
        // videoId adalah ID publik lagu dan memang
        // dibutuhkan diagnostik album; bukan rahasia.
        // Koordinat lokasi.
        out = out.replaceAll(
                "(?i)\\b(lat|latitude|lng|lon|longitude)\\b"
                        + "\\s*[:=]\\s*-?[0-9]+(\\.[0-9]+)?",
                "$1=<redacted>");
        out = out.replaceAll(
                "[^@\\s]+@[^@\\s]+\\.[^@\\s]{2,}",
                "<redacted>");
        out = out.replaceAll("(https?://[^\\s?#]+)"
                        + "(\\?[^\\s#]*)?(#[^\\s]*)?",
                "$1");
        // ID publik berlabel diagnostik (browseId/
        // playlistId/params/videoId) adalah bukti yang
        // memang harus terbaca, bukan rahasia: lindungi
        // dari redaksi generik string panjang di bawah.
        // Token/cookie/email di atas tetap diredaksi.
        java.util.List<String> protectedIds =
                new java.util.ArrayList<>();
        java.util.regex.Matcher idm = java.util.regex.Pattern
                .compile("(?i)\\b(browseId|playlistId|params"
                        + "|videoId)(\\s*[:=]\\s*)"
                        + "([A-Za-z0-9_+/=%-]{32,})")
                .matcher(out);
        StringBuffer idBuf = new StringBuffer();
        while (idm.find()) {
            protectedIds.add(idm.group(3));
            idm.appendReplacement(idBuf,
                    java.util.regex.Matcher.quoteReplacement(
                            idm.group(1) + idm.group(2)
                                    + "\u0001"
                                    + (protectedIds.size() - 1)
                                    + "\u0002"));
        }
        idm.appendTail(idBuf);
        out = idBuf.toString();
        // Fragmen token: rangkaian base64/hex panjang.
        out = out.replaceAll("[A-Za-z0-9_+/=-]{32,}",
                "<redacted>");
        for (int i = 0; i < protectedIds.size(); i++) {
            out = out.replace("\u0001" + i + "\u0002",
                    protectedIds.get(i));
        }
        return out;
    }

    // ---- Diagnostik lirik + salin laporan ----

    private String lyricDiagText() {
        String raw = LyricsEngine.lyricDiagnostics(this);
        if (raw == null || raw.isEmpty()) {
            return t("Belum ada lagu yang liriknya dimuat.",
                    "No song lyrics have loaded yet.");
        }
        return sanitizeDiagnostics(raw
                .replace("berhasil (sinkron)",
                        t("berhasil (sinkron)",
                                "succeeded (synced)"))
                .replace("berhasil (teks biasa)",
                        t("berhasil (teks biasa)",
                                "succeeded (plain text)"))
                .replace("gagal dimuat (jaringan/server)",
                        t("gagal dimuat (jaringan/server)",
                                "failed to load (network/server)"))
                .replace("tidak ada liriknya",
                        t("tidak ada liriknya", "no lyrics"))
                .replace("belum ditanya",
                        t("belum ditanya", "not asked yet"))
                .replace("Dipakai: ",
                        t("Dipakai: ", "Used: "))
                .replace("tidak ada",
                        t("tidak ada", "none")));
    }

    private void showLyricDiagnostics() {
        showTextPanel(t("Diagnostik lirik",
                "Lyrics diagnostics"), lyricDiagText());
    }

    private String albumLyricDiagText() {
        String raw = LyricsEngine.albumLyricDiagnostics(this);
        if (raw == null || raw.isEmpty()) {
            return t("Belum ada album yang dibuka. Buka album dulu, lalu kembali ke sini.",
                    "No album opened yet. Open an album first, then come back here.");
        }
        return sanitizeDiagnostics(raw);
    }

    /** Diagnostik lirik album (Denny, v1.27.7): membuka
     *  panel ini memeriksa lirik semua lagu album
     *  terakhir dibuka sekaligus (berurutan, hanya saat
     *  dibuka, tidak mengganggu pemutaran); teks panel
     *  diperbarui tiap lagu selesai. Laporan akhir
     *  tersimpan persisten untuk disalin sendiri/Semua. */
    private void showAlbumLyricDiagnostics() {
        java.util.List<InnerTube.Song> songs =
                AlbumDiag.lastAlbumSongs(this);
        TextView tv = Ui.text(this, songs.isEmpty()
                ? albumLyricDiagText()
                : t("Memeriksa lirik semua lagu album…",
                        "Checking lyrics for every album song…"),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(
                t("Diagnostik lirik album",
                        "Album lyrics diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
        if (!songs.isEmpty()) {
            LyricsEngine.probeAlbumLyrics(this,
                    AlbumDiag.lastAlbumTitle(this),
                    AlbumDiag.lastAlbumArtist(this), songs,
                    (text, done) -> {
                        if (isFinishing() || isDestroyed()) return;
                        tv.setText(sanitizeDiagnostics(text));
                    });
        }
    }

    private String albumDiagText() {
        String raw = AlbumDiag.text(this);
        if (raw == null || raw.isEmpty()) {
            return t("Belum ada album yang dibuka.",
                    "No album has been opened yet.");
        }
        return sanitizeDiagnostics(raw);
    }

    /** Diagnostik cover bergerak + barcode (Denny,
     *  v1.27.6): rilisan terakhir yang dicek, kandidat
     *  lolos/ditolak beserta alasannya, kandidat
     *  terverifikasi katalog, dan sumbernya (cache kunci
     *  persis/migrasi/indeks/penemuan file lama/unduhan
     *  baru; UPC cache persis/migrasi/lookup baru).
     *  Tersimpan persisten di AppleArt, jadi tetap bisa
     *  dibuka/disalin sesudah aplikasi tertutup. */
    private String coverBarcodeDiagText() {
        String motion = AppleArt.lastMotionDiag(this);
        String info = AppleArt.lastInfoDiag(this);
        StringBuilder b = new StringBuilder();
        if (motion != null && !motion.isEmpty()) {
            b.append(motion);
        }
        if (info != null && !info.isEmpty()) {
            if (b.length() > 0) b.append("\n\n");
            b.append(info);
        }
        if (b.length() == 0) {
            return t("Belum ada cover bergerak atau barcode yang dicek.",
                    "No animated cover or barcode has been checked yet.");
        }
        return sanitizeDiagnostics(b.toString());
    }

    /** Beta v1.29.29: cover bergerak pemutar digabung
     *  ke Diagnostik pemutaran (terikat lagu/videoId
     *  yang diputar); diagnostik cover+barcode di
     *  bawah tetap milik halaman album. */
    private String playerMotionDiagText() {
        String raw = AppleArt.lastPlayerMotionDiag(this);
        if (raw == null || raw.isEmpty()) {
            return t("Belum ada cover bergerak pemutar"
                            + " yang dicek. Putar lagu dan"
                            + " buka pemutar dulu.",
                    "No player animated cover has been"
                            + " checked yet. Play a song and"
                            + " open the player first.");
        }
        return sanitizeDiagnostics(raw);
    }

    private String playbackDiagText() {
        return dataSourcesText()
                + "\n\n--- "
                + t("Cover bergerak pemutar",
                        "Player animated cover")
                + " ---\n" + playerMotionDiagText()
                + "\n\n"
                + sanitizeDiagnostics(
                        InnerTube.diagSummary());
    }

    private void showCoverBarcodeDiagnostics() {
        TextView tv = Ui.text(this, coverBarcodeDiagText(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(
                t("Diagnostik cover bergerak + barcode",
                        "Animated cover + barcode diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
    }

    private String playlistDiagText() {
        String raw = AlbumDiag.playlistText(this);
        if (raw == null || raw.isEmpty()) {
            return t("Belum ada playlist yang dibuka.",
                    "No playlist has been opened yet.");
        }
        return sanitizeDiagnostics(raw);
    }

    private String artistDiagText() {
        String raw = AlbumDiag.artistText(this);
        if (raw == null || raw.isEmpty()) {
            return t("Belum ada halaman artis yang dibuka.",
                    "No artist page has been opened yet.");
        }
        return sanitizeDiagnostics(raw);
    }

    private void showArtistDiagnostics() {
        TextView tv = Ui.text(this, artistDiagText(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Diagnostik halaman artis",
                "Artist page diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
    }

    private String artistCoverDiagText() {
        String raw = AppleArt.lastArtistDiag(this);
        if (raw == null || raw.isEmpty()) {
            return t("Belum ada halaman artis yang dicek video cover-nya.",
                    "No artist page video cover has been checked yet.");
        }
        return sanitizeDiagnostics(raw);
    }

    private void showArtistCoverDiagnostics() {
        TextView tv = Ui.text(this, artistCoverDiagText(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(
                t("Diagnostik video cover artis",
                        "Artist video cover diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
    }

    private void showPlaylistDiagnostics() {
        TextView tv = Ui.text(this, playlistDiagText(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Diagnostik playlist",
                "Playlist diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
    }

    private void showAlbumDiagnostics() {
        TextView tv = Ui.text(this, albumDiagText(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Diagnostik album",
                "Album diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
    }

    /**
     * Salin laporan diagnostik (Denny, 2026-12-29): klik
     * barisnya tidak langsung menyalin semua. Popup pilihan
     * rounded/frosted yang sama dengan picker Pengaturan
     * lain (SongMenu.newPanel + frostedPanel lewat pick)
     * menawarkan tiap diagnostik sendiri-sendiri, plus
     * Semua untuk laporan lengkap seperti sebelumnya.
     * checked -1: tidak ada pilihan yang ditandai, karena
     * ini aksi salin, bukan pengaturan tersimpan.
     */
    private void showCopyDiagnosticsChoice() {
        String[] labels = {
                t("Diagnostik pemutaran lagu",
                        "Song playback diagnostics"),
                t("Diagnostik lirik", "Lyrics diagnostics"),
                t("Diagnostik aplikasi", "App diagnostics"),
                t("Diagnostik album", "Album diagnostics"),
                t("Diagnostik playlist",
                        "Playlist diagnostics"),
                t("Diagnostik halaman artis",
                        "Artist page diagnostics"),
                t("Diagnostik cover bergerak + barcode",
                        "Animated cover + barcode diagnostics"),
                t("Diagnostik lirik album",
                        "Album lyrics diagnostics"),
                t("Diagnostik video cover artis",
                        "Artist video cover diagnostics"),
                t("Semua", "All")};
        pick(t("Salin laporan diagnostik",
                        "Copy diagnostics report"),
                labels, -1, this::copyDiagnosticsReport);
    }

    /** Satu bagian laporan: 0 pemutaran lagu, 1 lirik,
     *  2 aplikasi, 3 album, 4 playlist, 5 artis,
     *  6 cover bergerak + barcode, 7 lirik album,
     *  8 video cover artis. */
    private String diagnosticsSection(int which) {
        return diagnosticsSection(which, false);
    }

    private String diagnosticsSection(int which,
                                      boolean compactApp) {
        switch (which) {
            case 0:
                return t("Diagnostik pemutaran lagu",
                        "Song playback diagnostics") + ":\n"
                        + playbackDiagText();
            case 1:
                return t("Diagnostik lirik",
                        "Lyrics diagnostics") + ":\n"
                        + lyricDiagText();
            case 2:
                return t("Diagnostik aplikasi",
                        "App diagnostics") + ":\n"
                        + (compactApp
                                ? MusicApp
                                        .appDiagnosticsCompact(
                                                this)
                                : MusicApp.appDiagnostics(
                                        this));
            case 3:
                return t("Diagnostik album",
                        "Album diagnostics") + ":\n"
                        + albumDiagText();
            case 5:
                return t("Diagnostik halaman artis",
                        "Artist page diagnostics") + ":\n"
                        + artistDiagText();
            case 6:
                return t("Diagnostik cover bergerak + barcode",
                        "Animated cover + barcode diagnostics")
                        + ":\n" + coverBarcodeDiagText();
            case 7:
                return t("Diagnostik lirik album",
                        "Album lyrics diagnostics")
                        + ":\n" + albumLyricDiagText();
            case 8:
                return t("Diagnostik video cover artis",
                        "Artist video cover diagnostics")
                        + ":\n" + artistCoverDiagText();
            default:
                return t("Diagnostik playlist",
                        "Playlist diagnostics") + ":\n"
                        + playlistDiagText();
        }
    }

    /**
     * Menyalin bagian terpilih (0-8) dengan header
     * versi/tanggal/perangkat, atau laporan lengkap
     * (9 = Semua). Semua menaruh playlist + album di depan
     * dan aplikasi bentuk ringkas di belakang, supaya
     * bukti album tidak terpotong saat ditempel ke chat;
     * stack trace lengkap tetap di Diagnostik aplikasi
     * terpisah.
     */
    private void copyDiagnosticsReport(int which) {
        String madeAt = new java.text.SimpleDateFormat(
                "d MMM yyyy HH:mm z",
                new java.util.Locale(langCode))
                .format(new java.util.Date());
        String header = "WaveBeat v" + versionName()
                + "\n" + t("Dibuat", "Created") + ": " + madeAt
                + "\n" + t("Perangkat", "Device") + ": "
                + Build.MANUFACTURER + " " + Build.MODEL
                + " (Android " + Build.VERSION.RELEASE + ")";
        String report = header + "\n\n" + (which == 9
                ? diagnosticsSection(4) + "\n\n"
                        + diagnosticsSection(3) + "\n\n"
                        + diagnosticsSection(6) + "\n\n"
                        + diagnosticsSection(8) + "\n\n"
                        + diagnosticsSection(5) + "\n\n"
                        + diagnosticsSection(0) + "\n\n"
                        + diagnosticsSection(1) + "\n\n"
                        + diagnosticsSection(7) + "\n\n"
                        + diagnosticsSection(2, true)
                : diagnosticsSection(which));
        report = sanitizeDiagnostics(report);
        // Satu-satunya batas yang tersisa adalah batas aman
        // Binder clipboard: buffer transaksi Android sekitar
        // 1 MB dipakai bersama, dan teks ClipData dikirim
        // sebagai UTF-16 (2 byte per karakter). 400.000
        // karakter (~800 KB) menyisakan ruang untuk overhead
        // dan transaksi lain. Laporan biasa jauh di bawah
        // ini dan disalin utuh; bila batas tercapai, beri
        // tahu jelas dan jangan memotong diam-diam.
        final int maxClipboardChars = 400000;
        if (report.length() > maxClipboardChars) {
            toast(t("Laporan terlalu panjang untuk papan klip "
                            + "HP ini. Salin per bagian saja",
                    "Report is too long for this phone's "
                            + "clipboard. Copy one section "
                            + "at a time")
                    + " (" + report.length() + "/"
                    + maxClipboardChars + ")");
            return;
        }
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
            if (cm == null) throw new Exception("no clip");
            cm.setPrimaryClip(android.content.ClipData
                    .newPlainText("WaveBeat", report));
            toast(t("Laporan diagnostik disalin",
                    "Diagnostics report copied"));
        } catch (Throwable e) {
            boolean tooLarge = false;
            for (Throwable x = e; x != null; x = x.getCause()) {
                if (x instanceof android.os
                        .TransactionTooLargeException) {
                    tooLarge = true;
                    break;
                }
            }
            toast(tooLarge
                    ? t("Laporan terlalu panjang untuk papan klip "
                                    + "HP ini. Salin per bagian saja",
                            "Report is too long for this phone's "
                                    + "clipboard. Copy one section "
                                    + "at a time")
                    : t("Salin gagal", "Copy failed"));
        }
    }

    /** Sumber data saat ini untuk diagnostik: tanpa
     *  email/token/cookie/lokasi persis. */
    private String dataSourcesText() {
        StringBuilder b = new StringBuilder();
        b.append(t("Konten", "Content"))
                .append(": YouTube Music (InnerTube) hl=")
                .append(ContentLocale.hl())
                .append(" gl=").append(ContentLocale.gl())
                .append("\n");
        b.append(t("Akun", "Account")).append(": ")
                .append(Auth.isLoggedIn(this)
                        ? t("masuk", "signed in")
                        : t("belum masuk", "not signed in"))
                .append("\n");
        b.append(t("Sumber lirik utama",
                        "Main lyrics source"))
                .append(": ").append(lyricSourceLabel())
                .append("\n");
        b.append(t("Mode offline", "Offline mode"))
                .append(": ")
                .append(AudioFx.isOfflineMode(this)
                        ? t("aktif", "on") : t("mati", "off"))
                .append(" | ")
                .append(t("Hemat data", "Data saver"))
                .append(": ")
                .append(dataSaverEnabled(this)
                        ? t("aktif", "on") : t("mati", "off"))
                .append("\n");
        String err = PlayerService.lastError == null
                ? "" : PlayerService.lastError;
        b.append(t("Eror pemutaran terakhir",
                        "Last playback error"))
                .append(": ")
                .append(err.isEmpty()
                        ? t("tidak ada", "none") : err);
        return sanitizeDiagnostics(b.toString());
    }

    private void showDiagnostics() {
        TextView tv = Ui.text(this, playbackDiagText(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Diagnostik pemutaran lagu",
                "Song playback diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
    }

    /** Diagnostik aplikasi terpisah dari diagnostik
     *  pemutaran lagu: crash terakhir tetap tersimpan
     *  sesudah toast ringkasnya tampil, jadi penyebabnya
     *  bisa dibuka lagi di sini dan disalin. */
    private void showAppDiagnostics() {
        TextView tv = Ui.text(this,
                sanitizeDiagnostics(MusicApp.appDiagnostics(this)),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Diagnostik aplikasi",
                "App diagnostics")));
        panel.addView(tv);
        frostedPanel(panel);
    }

    private void toast(String msg) {
        String text = Lang.t(this, msg);
        int duration = text != null
                && (text.length() > 60 || text.contains("\n"))
                ? Toast.LENGTH_LONG : Toast.LENGTH_SHORT;
        Toast.makeText(this, text, duration).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
                                    Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 71 && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            writeBackup(data.getData());
            return;
        }
        if (requestCode == 72 && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            readBackup(data.getData());
            return;
        }
        if (requestCode == 42) {
            if (resultCode == RESULT_OK && Auth.isLoggedIn(this)) {
                InnerTube.authCookie = Auth.cookie(this);
                toast(t("Berhasil masuk ke YouTube Music",
                        "Signed in to YouTube Music"));
            }
            safeRecreate();
        }
    }

    /** Saved autoplay preference, applied at app start. */
    public static boolean savedAutoplay(android.content.Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getBoolean("autoplay", true);
        } catch (Throwable t) {
            return true;
        }
    }

    // ---- pilihan Pengaturan yang dibaca bagian lain ----

    private static android.content.SharedPreferences sp(
            android.content.Context ctx) {
        return ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    /** Cover bergerak (Tampilan), bawaan Aktif. */
    public static boolean coverMotionEnabled(
            android.content.Context ctx) {
        try { return sp(ctx).getBoolean("coverMotion", true); }
        catch (Throwable t) { return true; }
    }

    /** Video cover artis (Tampilan), bawaan Aktif,
     *  terpisah dari Cover bergerak album. */
    public static boolean artistMotionEnabled(
            android.content.Context ctx) {
        try { return sp(ctx).getBoolean("artistMotion", true); }
        catch (Throwable t) { return true; }
    }

    public static boolean reduceAnimationsEnabled(
            android.content.Context ctx) {
        try {
            return sp(ctx).getBoolean("reduceAnimations", false);
        } catch (Throwable t) { return false; }
    }

    /** Kualitas unduhan terpisah dari kualitas streaming. */
    public static String downloadQuality(
            android.content.Context ctx) {
        try {
            String q = sp(ctx).getString("downloadQuality", "high");
            return "low".equals(q) || "medium".equals(q)
                    ? q : "high";
        } catch (Throwable t) { return "high"; }
    }

    /** Mode hemat data: PlayerService membaca kunci ini
     *  langsung ("dataSaver", bawaan mati). */
    public static boolean dataSaverEnabled(
            android.content.Context ctx) {
        try { return sp(ctx).getBoolean("dataSaver", false); }
        catch (Throwable t) { return false; }
    }

    public static boolean wifiOnlyDownloads(
            android.content.Context ctx) {
        try { return sp(ctx).getBoolean("wifiOnlyDownloads", false); }
        catch (Throwable t) { return false; }
    }

    /** Timer tidur bawaan (menit), 0 = Mati. */
    public static int sleepDefaultMinutes(
            android.content.Context ctx) {
        try {
            int m = sp(ctx).getInt("sleepDefault", 0);
            return m == 5 || m == 15 || m == 30 || m == 45
                    || m == 60 ? m : 0;
        } catch (Throwable t) { return 0; }
    }

    /** Romanisasi lirik: "auto" / "always" / "hide".
     *  Sekalian menyinkronkan Romanizer supaya halaman
     *  lirik + preview pemutar konsisten. */
    public static String romanisationMode(
            android.content.Context ctx) {
        String mode = "auto";
        try {
            String v = sp(ctx).getString("romanisation", "auto");
            if ("always".equals(v) || "hide".equals(v)) mode = v;
        } catch (Throwable ignored) {}
        Romanizer.setMode("always".equals(mode) ? 1
                : "hide".equals(mode) ? 2 : 0);
        return mode;
    }

    public static boolean savedKeepScreen(android.content.Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getBoolean("keepScreen", true);
        } catch (Throwable t) {
            return true;
        }
    }

}
