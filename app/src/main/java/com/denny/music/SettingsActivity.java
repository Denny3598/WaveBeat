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
    private int page = PAGE_MAIN;

    @Override
    public void onBackPressed() {
        if (page != PAGE_MAIN) {
            build();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Unduhan bisa selesai/terhapus selagi halaman daftar
        // terbuka (mis. kembali dari pemutar): segarkan daftar.
        if (page == PAGE_DOWNLOADS) showDownloadsPage();
        // Kembali dari izin "pasang aplikasi": pakai APK
        // pembaruan yang sudah terunduh, jangan unduh ulang.
        Updater.resumePendingInstall(this);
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
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        dark = "dark".equals(NativeData.theme(this));
        langCode = Lang.code(this);
        p = Ui.palette(dark);
        setupWindow();
        build();
        // Arah mode offline: langsung ke daftar Unduhan.
        if (getIntent() != null && "downloads".equals(
                getIntent().getStringExtra("page"))) {
            showDownloadsPage();
        }
    }

    private void setupWindow() {
        Window w = getWindow();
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

    private JSONObject account() {
        try {
            String raw = NativeData.accountJson(this);
            if (raw != null && raw.startsWith("{")) return new JSONObject(raw);
        } catch (Throwable ignored) {}
        return null;
    }

    private void build() {
        page = PAGE_MAIN;
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(dark ? p.bg : 0xFFF5F5F7);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 18), insetTop() + Ui.dp(this, 10),
                Ui.dp(this, 18), Ui.dp(this, 44));
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, Ui.matchParent());

        // Header: back circle, title centre, spacer.
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout back = circleBtn(Ui.IconView.CHEVRON_LEFT);
        back.setOnClickListener(v -> finish());
        head.addView(back, new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        TextView title = Ui.text(this, t("Pengaturan", "Settings"),
                25, true, p.text);
        title.setGravity(Gravity.CENTER);
        head.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(new View(this), new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        col.addView(head);

        col.addView(profileCard(), topLp(18));

        // ---- TAMPILAN ----
        col.addView(sectionLabel(t("TAMPILAN", "APPEARANCE")));
        LinearLayout g1 = group();
        g1.addView(switchRowCompact(Ui.IconView.MOON, 0xFF7C3AED, 0xFF2563EB,
                t("Tema gelap", "Dark theme"),
                dark ? t("Gelap", "Dark") : t("Terang", "Light"),
                dark, on -> {
                    NativeData.setRaw(this, NativeData.KEY_THEME,
                            JSONObject.quote(on ? "dark" : "light"));
                    recreate();
                }));
        g1.addView(divider());
        g1.addView(accentRowCompact(Ui.IconView.PALETTE, 0xFFEC4899, 0xFFF97316,
                t("Warna aksen", "Accent colour"),
                t("Warna aplikasi", "App colour"),
                "", this::pickAccent));
        g1.addView(divider());
        g1.addView(logoValueRowCompact(0xFFF97316, 0xFF8B5CF6,
                t("Ikon aplikasi", "App icon"),
                t("Background ikon layar utama",
                        "Home-screen icon background"),
                t(AppIcons.currentLabel(this), AppIcons.currentLabel(this)), this::showAppIconsPage));
        g1.addView(divider());
        g1.addView(switchRowCompact(Ui.IconView.DISC, 0xFFEC4899, 0xFF8B5CF6,
                t("Cover bergerak", "Animated cover"),
                t("Cover bergerak di pemutar",
                        "Moving cover in the player"),
                coverMotionEnabled(this), on ->
                        prefs.edit().putBoolean("coverMotion", on)
                                .apply()));
        g1.addView(divider());
        g1.addView(valueRowCompact(Ui.IconView.HOME, 0xFFFA2D55, 0xFFF97316,
                t("Tab awal", "Start tab"),
                t("Saat aplikasi dibuka",
                        "When the app opens"),
                startTabLabel(), this::pickStartTab));
        g1.addView(divider());
        g1.addView(switchRowCompact(Ui.IconView.WAVE, 0xFF0EA5E9, 0xFF22C55E,
                t("Kurangi animasi", "Reduce animations"),
                t("Animasi lebih ringan",
                        "Lighter animations"),
                prefs.getBoolean("reduceAnimations", false), on ->
                        prefs.edit()
                                .putBoolean("reduceAnimations", on)
                                .apply()));
        col.addView(g1);

        // ---- BAHASA ----
        col.addView(sectionLabel(t("BAHASA", "LANGUAGE")));
        LinearLayout gLang = group();
        gLang.addView(valueRowCompact(Ui.IconView.GLOBE, 0xFF0EA5E9, 0xFF2563EB,
                t("Bahasa aplikasi", "App language"),
                t("Tampilan WaveBeat", "WaveBeat display"),
                Lang.NAMES[Lang.indexOf(langCode)],
                this::pickLanguage));
        gLang.addView(divider());
        gLang.addView(valueRowCompact(Ui.IconView.MIC, 0xFF7C3AED, 0xFFEC4899,
                t("Bahasa konten", "Content language"),
                t("Isi YouTube Music", "YouTube Music content"),
                contentLanguageLabel(), this::pickContentLanguage));
        gLang.addView(divider());
        gLang.addView(valueRowCompact(Ui.IconView.EXPLORE, 0xFF22C55E, 0xFF0EA5E9,
                t("Wilayah konten", "Content region"),
                t("Negara konten", "Content country"),
                contentRegionLabel(), this::pickContentRegion));
        gLang.addView(divider());
        gLang.addView(valueRowCompact(Ui.IconView.TEXT_A, 0xFFF59E0B, 0xFFEF4444,
                t("Romanisasi lirik", "Lyrics romanisation"),
                t("Latin di bawah lirik",
                        "Latin under the lyrics"),
                romanisationLabel(), this::pickRomanisation));
        col.addView(gLang);

        // ---- PEMUTARAN ----
        col.addView(sectionLabel(t("PEMUTARAN", "PLAYBACK")));
        LinearLayout g2 = group();
        g2.addView(valueRow(Ui.IconView.BARS, 0xFF2563EB, 0xFF06B6D4,
                t("Kualitas audio", "Audio quality"),
                t("Kualitas streaming lagu", "Song streaming quality"),
                qualityLabel(), this::pickQuality));
        g2.addView(divider());
        g2.addView(switchRow(Ui.IconView.RADIO, 0xFF0EA5E9, 0xFF22C55E,
                t("Mode hemat data", "Data saver"),
                t("Data seluler kualitas rendah, Wi-Fi normal",
                        "Low quality on mobile data, normal on Wi-Fi"),
                dataSaverEnabled(this), on -> prefs.edit()
                        .putBoolean("dataSaver", on).apply()));
        g2.addView(divider());
        g2.addView(switchRow(Ui.IconView.SUN, 0xFFF59E0B, 0xFFF97316,
                t("Layar selalu nyala", "Keep screen on"),
                t("Cegah layar mati saat memutar",
                        "Prevent the screen turning off while playing"),
                prefs.getBoolean("keepScreen", true), on ->
                        prefs.edit().putBoolean("keepScreen", on).apply()));
        g2.addView(divider());
        g2.addView(switchRow(Ui.IconView.AUTOPLAY, 0xFF22C55E, 0xFF16A34A,
                t("Putar otomatis", "Autoplay"),
                t("Lanjutkan lagu sejenis", "Continue with similar songs"),
                PlayerService.autoplay, on -> {
                    PlayerService.autoplay = on;
                    prefs.edit().putBoolean("autoplay", on).apply();
                }));
        g2.addView(divider());
        g2.addView(valueRow(Ui.IconView.WAVE, 0xFF4F46E5, 0xFF06B6D4,
                t("Crossfade", "Crossfade"),
                t("Lagu memudar halus saat berganti",
                        "Songs fade smoothly between tracks"),
                crossfadeLabel(), this::pickCrossfade));
        g2.addView(divider());
        g2.addView(valueRow(Ui.IconView.SORT, 0xFF111111, 0xFF4B4B4F,
                t("Equalizer", "Equalizer"),
                t("Atur bass, vokal, dan treble",
                        "Adjust bass, vocals, and treble"),
                AudioFx.eqEnabled(this)
                        ? t(AudioFx.eq9PresetLabel(this),
                                AudioFx.eq9PresetLabel(this))
                        : t("Mati", "Off"),
                this::showEqualizerPage));
        g2.addView(divider());
        g2.addView(valueRow(Ui.IconView.MOON, 0xFF334155, 0xFF7C3AED,
                t("Timer tidur bawaan", "Default sleep timer"),
                t("Otomatis saat mulai memutar",
                        "Applied automatically when playback starts"),
                sleepDefaultLabel(), this::pickSleepDefault));
        col.addView(g2);

        // ---- LIRIK ----
        col.addView(sectionLabel(t("LIRIK", "LYRICS")));
        LinearLayout g3 = group();
        g3.addView(valueRow(Ui.IconView.MIC, 0xFF7C3AED, 0xFFA855F7,
                t("Sumber lirik utama", "Main lyrics source"),
                t("Diprioritaskan saat memutar",
                        "Prioritised while playing"),
                prefs.getString("lyricSource", t("Otomatis", "Automatic")),
                this::pickLyricSource));
        g3.addView(divider());
        g3.addView(valueRow(Ui.IconView.TEXT_A, 0xFF0D9488, 0xFF22C55E,
                t("Ukuran lirik", "Lyrics size"),
                t("Atur besar teks lirik", "Set lyrics text size"),
                lyricSizeLabel(), this::pickLyricSize));
        g3.addView(divider());
        g3.addView(valueRow(Ui.IconView.TEXT_A, 0xFFEC4899, 0xFFF43F5E,
                t("Font lirik", "Lyrics font"),
                t("Font teks lirik di pemutar",
                        "Lyrics text font in the player"),
                lyricFontLabel(), this::pickLyricFont));
        col.addView(g3);

        // ---- UNDUHAN & CACHE ----
        col.addView(sectionLabel(t("UNDUHAN & CACHE", "DOWNLOADS & CACHE")));
        LinearLayout g4 = group();
        // Pindai unduhan/cache di latar belakang: membuka
        // Pengaturan tidak boleh macet di thread utama.
        View downloadsRow = valueRow(Ui.IconView.DOWNLOAD,
                0xFF2563EB, 0xFF06B6D4,
                t("Unduhan offline", "Offline downloads"),
                t("Lagu tersimpan di perangkat ini",
                        "Songs saved on this device"),
                "\u2026", this::showDownloadsPage);
        g4.addView(downloadsRow);
        asyncRowValue(downloadsRow, () -> {
            java.util.List<InnerTube.Song> downloaded =
                    Downloads.list(this);
            return downloaded.isEmpty()
                    ? t("Belum ada", "None yet")
                    : downloaded.size() + " " + t("lagu", "songs")
                            + " \u2022 " + Downloads.formatBytes(
                                    Downloads.totalBytes(this));
        });
        g4.addView(divider());
        g4.addView(valueRow(Ui.IconView.BARS, 0xFF0D9488, 0xFF2563EB,
                t("Kualitas unduhan", "Download quality"),
                t("Kualitas lagu yang diunduh",
                        "Quality of downloaded songs"),
                downloadQualityLabel(), this::pickDownloadQuality));
        g4.addView(divider());
        g4.addView(switchRow(Ui.IconView.RADIO, 0xFF0EA5E9, 0xFF22C55E,
                t("Unduh hanya lewat Wi-Fi",
                        "Download only on Wi-Fi"),
                t("Hemat kuota data seluler",
                        "Save mobile data"),
                wifiOnlyDownloads(this), on -> prefs.edit()
                        .putBoolean("wifiOnlyDownloads", on).apply()));
        g4.addView(divider());
        g4.addView(switchRow(Ui.IconView.RADIO, 0xFF334155, 0xFF64748B,
                t("Mode offline", "Offline mode"),
                t("Hanya lagu unduhan yang diputar",
                        "Only downloaded songs play"),
                AudioFx.isOfflineMode(this), on -> {
                    prefs.edit()
                            .putBoolean(AudioFx.KEY_OFFLINE_MODE, on)
                            .apply();
                    toast(on
                            ? t("Mode offline aktif: hanya lagu "
                                            + "unduhan",
                                    "Offline mode on: downloads only")
                            : t("Mode offline mati",
                                    "Offline mode off"));
                }));
        g4.addView(divider());
        g4.addView(valueRow(Ui.IconView.DISC, 0xFF475569, 0xFF94A3B8,
                t("Batas cache", "Cache limit"),
                t("Cache lagu streaming maksimum",
                        "Maximum streaming song cache"),
                cacheLimitLabel(), this::pickCacheLimit));
        g4.addView(divider());
        View clearCacheRow = valueRow(Ui.IconView.TRASH,
                0xFFEF4444, 0xFFEC4899,
                t("Hapus cache", "Clear cache"),
                "\u2026",
                t("Hapus", "Clear"), this::confirmClearCache);
        g4.addView(clearCacheRow);
        asyncRowSubtitle(clearCacheRow, this::cacheSizeLabel);
        col.addView(g4);

        // ---- AKUN ----
        col.addView(sectionLabel(t("AKUN", "ACCOUNT")));
        LinearLayout g5 = group();
        boolean loggedIn = Auth.isLoggedIn(this);
        if (!loggedIn) {
            g5.addView(valueRow(Ui.IconView.PERSON, 0xFF2563EB, 0xFF06B6D4,
                    t("Masuk dengan Google", "Sign in with Google"),
                    t("Login resmi Google di aplikasi ini",
                            "Official Google sign-in in this app"),
                    "", () -> startActivityForResult(
                            new Intent(this, WebLoginActivity.class), 42)));
            g5.addView(divider());
            g5.addView(valueRow(Ui.IconView.KEY, 0xFF7C3AED, 0xFFEC4899,
                    t("Masuk pakai kode", "Sign in with a code"),
                    t("Cara lain masuk akun", "Another way to sign in"),
                    "", () -> startActivityForResult(
                            new Intent(this, LoginActivity.class), 42)));
        } else {
            boolean fullActive = Auth.hasBearer(this);
            g5.addView(valueRow(Ui.IconView.PLAY, 0xFF22C55E, 0xFF16A34A,
                    t("Putar full", "Full playback"),
                    fullActive
                            ? t("Login kode sudah aktif",
                                    "Code sign-in is active")
                            : t("Aktifkan sekali pakai kode",
                                    "Activate once with a code"),
                    fullActive ? t("Aktif", "Active") : "",
                    fullActive
                            ? () -> toast(t("Putar full sudah aktif",
                                    "Full playback is already active"))
                            : () -> startActivityForResult(
                                    new Intent(this,
                                            LoginActivity.class), 42)));
            g5.addView(divider());
            g5.addView(valueRow(Ui.IconView.POWER, 0xFFEF4444, 0xFFF97316,
                    t("Keluar dari akun", "Sign out"),
                    t("Keluar dari YouTube Music di aplikasi ini",
                            "Sign out of YouTube Music in this app"),
                    "", this::confirmLogout));
        }
        col.addView(g5);

        // ---- TENTANG ----
        col.addView(sectionLabel(t("TENTANG", "ABOUT")));
        LinearLayout g6 = group();
        g6.addView(logoValueRow(0xFF2563EB, 0xFF7C3AED,
                t("Versi WaveBeat", "WaveBeat version"),
                t("Aplikasi pemutar musik", "Music player app"),
                "v" + versionName(), this::showAbout));
        g6.addView(divider());
        g6.addView(valueRow(Ui.IconView.REFRESH, 0xFF22C55E, 0xFF14B8A6,
                t("Cek pembaruan", "Check for updates"),
                t("Periksa versi terbaru WaveBeat",
                        "Check for the latest WaveBeat version"),
                "", () -> {
                    toast(t("Mengecek pembaruan\u2026",
                            "Checking for updates\u2026"));
                    Updater.checkManual(this);
                }));
        g6.addView(divider());
        g6.addView(valueRow(Ui.IconView.KEY, 0xFF0EA5E9, 0xFF22C55E,
                t("Kebijakan privasi", "Privacy policy"),
                t("Data yang dipakai WaveBeat",
                        "Data WaveBeat uses"),
                "", this::showPrivacy));
        g6.addView(divider());
        g6.addView(valueRow(Ui.IconView.INFO, 0xFF64748B, 0xFF0EA5E9,
                t("Lisensi sumber terbuka", "Open-source licences"),
                t("Font dan layanan yang dipakai",
                        "Fonts and services used"),
                "", this::showLicences));
        g6.addView(divider());
        g6.addView(valueRow(Ui.IconView.SHARE, 0xFFEC4899, 0xFFF97316,
                t("Bagikan WaveBeat", "Share WaveBeat"),
                t("Kirim tautan unduhan ke teman",
                        "Send the download link to friends"),
                "", this::shareWaveBeat));
        g6.addView(divider());
        g6.addView(valueRow(Ui.IconView.COPY, 0xFF7C3AED, 0xFF2563EB,
                t("Cadangkan & pulihkan pengaturan",
                        "Back up & restore settings"),
                t("Simpan atau muat file pengaturan",
                        "Save or load a settings file"),
                "", this::showBackupRestore));
        col.addView(g6);

        // ---- DIAGNOSTIK ----
        col.addView(sectionLabel(t("DIAGNOSTIK", "DIAGNOSTICS")));
        LinearLayout g7 = group();
        g7.addView(valueRow(Ui.IconView.WRENCH, 0xFF64748B, 0xFF334155,
                t("Diagnostik pemutaran lagu",
                        "Song playback diagnostics"),
                t("Catatan putar terakhir", "Last playback log"),
                "", this::showDiagnostics));
        g7.addView(divider());
        g7.addView(valueRow(Ui.IconView.MIC, 0xFFEC4899, 0xFF7C3AED,
                t("Diagnostik lirik", "Lyrics diagnostics"),
                t("Hasil layanan lirik lagu terakhir",
                        "Last song lyric service results"),
                "", this::showLyricDiagnostics));
        g7.addView(divider());
        g7.addView(valueRow(Ui.IconView.WRENCH, 0xFFEF4444, 0xFFF97316,
                t("Diagnostik aplikasi", "App diagnostics"),
                t("Catatan crash terakhir dan penyebabnya",
                        "Last crash log and its cause"),
                "", this::showAppDiagnostics));
        g7.addView(divider());
        g7.addView(valueRow(Ui.IconView.COPY, 0xFF22C55E, 0xFF0EA5E9,
                t("Salin laporan diagnostik",
                        "Copy diagnostics report"),
                t("Satu teks untuk dikirim ke pengembang",
                        "One text to send to the developer"),
                "", this::copyDiagnosticsReport));
        col.addView(g7);

        // Tulisan paling bawah Pengaturan ("WaveBeat /
        // Dibuat dengan hati...") dihapus (Denny,
        // 2026-12-28): di About sudah ada.

        setContentView(root);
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
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(dark ? p.surface : 0xFFFFFFFF);
        bg.setStroke(Math.max(1, Ui.dp(this, 1)), p.line);
        b.setBackground(bg);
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

        Ui.RoundImage avatar = new Ui.RoundImage(this, 999);
        avatar.setBackgroundColor(p.surface2);
        if (photo.startsWith("http")) Img.load(avatar, photo, 160);
        card.addView(avatar, new LinearLayout.LayoutParams(
                Ui.dp(this, 64), Ui.dp(this, 64)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 16);
        // Nama lebih kecil (18) supaya tidak terpotong.
        meta.addView(Ui.oneLine(Ui.text(this,
                loggedIn && !name.isEmpty() ? name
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
            card.setOnClickListener(v -> startActivityForResult(
                    new Intent(this, WebLoginActivity.class), 42));
        }
        return card;
    }

    private static boolean looksEmail(String s) {
        return s != null && s.trim().matches(
                "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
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
                if (found.isEmpty() && root != null) {
                    java.util.List<String> hits = new java.util.ArrayList<>();
                    collectEmails(root, hits);
                    found = pickEmail(hits);
                }
            } catch (Throwable ignored) {}
            final String email = found;
            Ui.main(() -> {
                if (isFinishing() || isDestroyed()) return;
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
        View v = new View(this);
        v.setBackgroundColor(p.line);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1)));
        lp.leftMargin = Ui.dp(this, 76);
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

    // compact hanya untuk TAMPILAN + BAHASA (Denny): baris
    // lebih ringkas seperti bagian lain, teks membungkus
    // penuh (tidak terpotong), bagian lain tidak berubah.
    private LinearLayout rowBase(int iconType, int colorFrom, int colorTo,
                                 String label, String sub, boolean logo,
                                 boolean compact) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 16),
                Ui.dp(this, compact ? 9 : 13),
                Ui.dp(this, 16), Ui.dp(this, compact ? 9 : 13));

        // v1.5.8 (Denny): ikon flat biasa seperti mockup /
        // ikon kualitas audio, bukan emoji 3D; glyph putih
        // di tile gradasi warna aksen yang sama.
        FrameLayout iconBox = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{colorFrom, colorTo});
        bg.setCornerRadius(Ui.dp(this, 13));
        iconBox.setBackground(bg);
        if (logo) {
            // Garis logo persis ikon aplikasi (11 garis
            // Ui.WaveBeatLogoView); latar tile gradasi baris
            // tidak diubah.
            iconBox.addView(new Ui.WaveBeatLogoView(this),
                    Ui.centered(Ui.dp(this, compact ? 30 : 34),
                            Ui.dp(this, compact ? 20 : 23)));
        } else {
            Ui.IconView icon = new Ui.IconView(this, iconType);
            icon.setIconColor(0xFFFFFFFF);
            icon.setStrokeUnits(2.2f);
            iconBox.addView(icon, Ui.centered(
                    Ui.dp(this, compact ? 23 : 26),
                    Ui.dp(this, compact ? 23 : 26)));
        }
        int iconSize = compact ? 40 : 44;
        row.addView(iconBox, new LinearLayout.LayoutParams(
                Ui.dp(this, iconSize), Ui.dp(this, iconSize)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, compact ? 12 : 14);
        // Judul + subjudul membungkus (tidak terpotong
        // "…") di semua bahasa; nilai kanan dibatasi
        // lebarnya di valueRowTail supaya tidak menekan.
        TextView labelTv = Ui.text(this, label,
                compact ? 16 : 17, false, p.text);
        labelTv.setMaxLines(2);
        labelTv.setEllipsize(null);
        meta.addView(labelTv);
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.text(this, sub,
                    compact ? 12.5f : 13.5f, false, p.muted);
            s.setMaxLines(compact ? 2 : 3);
            s.setEllipsize(null);
            s.setTag("rowSubtitle");
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = Ui.dp(this, 2);
            meta.addView(s, sLp);
        }
        row.addView(meta, metaLp);
        return row;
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
                            dark ? 0xFF636366 : 0xFFAEAEB2}));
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
                    compact ? 14 : 15, false,
                    t("Hapus", "Clear").equals(value) ? Ui.ACCENT : p.muted);
            if (compact) {
                // Nilai panjang (mis. "Ikuti bahasa aplikasi",
                // "Otomatis dari lokasi (Indonesia)") membungkus
                // maks 2 baris, tidak terpotong "...".
                v.setMaxLines(2);
                v.setEllipsize(null);
            } else {
                Ui.oneLine(v);
            }
            v.setTag("rowValue");
            v.setGravity(Gravity.END);
            v.setMaxWidth(Ui.dp(this, compact ? 118 : 132));
            LinearLayout.LayoutParams vLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            vLp.leftMargin = Ui.dp(this, 8);
            v.setLayoutParams(vLp);
            row.addView(v);
        }
        TextView chev = Ui.text(this, " \u203A", 22, false, p.muted);
        row.addView(chev);
        if (fn != null) row.setOnClickListener(v -> fn.run());
        return row;
    }


    /** Warna aksen: warna persis kode lama, urutan sama. */
    private static final int[] ACCENT_COLORS = {
            0xFFF43F5E, 0xFF8B5CF6, 0xFF3B82F6,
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
        return SongMenu.showPopup(this, 0, panel, true);
    }

    private TextView popupTitle(String title) {
        TextView tv = Ui.text(this, title, 18, true, p.text);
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
                Ui.IconView ck = new Ui.IconView(this, Ui.IconView.CHECK);
                ck.setIconColor(0xFF30D158);
                ck.setStrokeUnits(2.6f);
                row.addView(ck, new LinearLayout.LayoutParams(
                        Ui.dp(this, 20), Ui.dp(this, 20)));
            }
            row.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                fn.accept(which);
            });
            panel.addView(row);
        }
        dlg[0] = frostedPanel(panel);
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
     * label, terpilih ber-ring warna itu + centang putih +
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

                // Ring luar (hanya terpilih) + lingkaran warna
                // + centang putih di tengahnya.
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
                if (sel) {
                    Ui.IconView ck = new Ui.IconView(this,
                            Ui.IconView.CHECK);
                    ck.setIconColor(0xFFFFFFFF);
                    ck.setStrokeUnits(3f);
                    ring.addView(ck, Ui.centered(
                            Ui.dp(this, 32), Ui.dp(this, 32)));
                }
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
                cell.setOnClickListener(v -> {
                    if (dlg[0] != null) dlg[0].dismiss();
                    prefs.edit().putInt("accent", which).apply();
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

    private String crossfadeLabel() {
        int sec = AudioFx.crossfadeSec(this);
        return sec <= 0 ? t("Mati", "Off")
                : sec + " " + t("detik", "seconds");
    }

    private void pickCrossfade() {
        final int[] options = {0, 2, 4, 6, 8, 10};
        String[] labels = new String[options.length];
        int checked = 0;
        for (int i = 0; i < options.length; i++) {
            labels[i] = options[i] == 0
                    ? t("Mati", "Off")
                    : options[i] + " " + t("detik", "seconds");
            if (options[i] == AudioFx.crossfadeSec(this)) checked = i;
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
                    if (deleted > 0) {
                        toast(t("Cache dipangkas sesuai batas",
                                "Cache trimmed to the limit"));
                    }
                    recreate();
                });
            });
        });
    }

    private void pickLyricSource() {
        String[] labels = {t("Otomatis", "Automatic"), "lrc.red",
                "Better Lyrics", "LRCLIB", "LyricsPlus", "UNISON",
                "YouTube Music"};
        String cur = prefs.getString("lyricSource", labels[0]);
        int checked = 0;
        for (int i = 0; i < labels.length; i++) {
            if (labels[i].equals(cur)) checked = i;
        }
        pick(t("Sumber lirik utama", "Main lyrics source"), labels, checked,
                which -> {
                    prefs.edit().putString("lyricSource", labels[which])
                            .apply();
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
        lineActive.setTypeface(Ui.font(this, 800));
        final TextView lineNext = Ui.text(this,
                t("Baris lirik berikutnya", "Next lyric line"),
                26 * scales[selected[0]] * 0.72f, true, p.muted);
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
            chip.setOnClickListener(v -> {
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
        done.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
            recreate();
        });
        panel.addView(done);
        dlg[0] = frostedPanel(panel);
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

    private final java.util.HashMap<String, Typeface> lyricTypefaces =
            new java.util.HashMap<>();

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
            // Nama dalam font itu; terpilih lebih tebal lagi.
            Typeface nameTf = lyricTypeface(name, true);
            nameTv.setTypeface(sel && i == 0
                    ? Ui.font(this, 800)
                    : sel ? Typeface.create(nameTf, Typeface.BOLD)
                    : nameTf);
            meta.addView(nameTv);
            TextView sample = Ui.oneLine(Ui.text(this,
                    t("Bernyanyi bersama di bawah bintang",
                            "Singing together under the stars"),
                    14.5f, false, p.muted));
            sample.setTypeface(lyricTypeface(name, false));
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
                Ui.IconView ck = new Ui.IconView(this,
                        Ui.IconView.CHECK);
                ck.setIconColor(0xFF30D158);
                ck.setStrokeUnits(2.8f);
                row.addView(ck, new LinearLayout.LayoutParams(
                        Ui.dp(this, 22), Ui.dp(this, 22)));
            }
            row.setOnClickListener(v -> {
                if (dlg[0] != null) dlg[0].dismiss();
                prefs.edit().putString("lyric_font", name).apply();
                recreate();
            });
            panel.addView(row);
        }
        dlg[0] = frostedPanel(panel);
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
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(dark ? p.bg : 0xFFF5F5F7);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 18), insetTop() + Ui.dp(this, 10),
                Ui.dp(this, 18), Ui.dp(this, 44));
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, Ui.matchParent());

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout back = circleBtn(Ui.IconView.CHEVRON_LEFT);
        back.setOnClickListener(v -> build());
        head.addView(back, new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        LinearLayout headMeta = new LinearLayout(this);
        headMeta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams headMetaLp =
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        headMetaLp.leftMargin = Ui.dp(this, 14);
        headMeta.addView(Ui.oneLine(Ui.text(this,
                t("Ikon aplikasi", "App icon"), 24, true, p.text)));
        headMeta.addView(Ui.oneLine(Ui.text(this,
                t("Pengaturan", "Settings"), 14, false, p.muted)));
        head.addView(headMeta, headMetaLp);
        col.addView(head);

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

            for (int i = 0; i < section.options.length; i += 3) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rowLp =
                        new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT);
                rowLp.topMargin = Ui.dp(this, i == 0 ? 14 : 16);
                for (int j = 0; j < 3; j++) {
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
        setContentView(root);
    }

    /** Satu sel ikon persis mock: garis opsi (outline
     *  membulat) mengelilingi ikon + label, ikon dikecilkan
     *  supaya garisnya kelihatan; aktif pink tebal + label
     *  tebal, tidak aktif garis tipis + label redup. */
    private View appIconCell(AppIcons.Option option, boolean selected) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setContentDescription(t(option.label, option.label));
        cell.setPadding(Ui.dp(this, 6), Ui.dp(this, 12),
                Ui.dp(this, 6), Ui.dp(this, 10));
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
        img.setImageResource(option.iconRes);
        img.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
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
            if (option.key.equals(AppIcons.currentKey(this))) return;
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
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(dark ? p.bg : 0xFFF5F5F7);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 18), insetTop() + Ui.dp(this, 10),
                Ui.dp(this, 18), Ui.dp(this, 44));
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, Ui.matchParent());

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout back = circleBtn(Ui.IconView.CHEVRON_LEFT);
        back.setOnClickListener(v -> build());
        head.addView(back, new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        TextView titleTv = Ui.text(this, title, 25, true, p.text);
        titleTv.setGravity(Gravity.CENTER);
        head.addView(titleTv, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(new View(this), new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        col.addView(head);
        setContentView(root);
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

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(dark ? p.bg : 0xFFF5F5F7);
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(this, 18), insetTop() + Ui.dp(this, 10),
                Ui.dp(this, 18), Ui.dp(this, 44));
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, Ui.matchParent());
        FrameLayout back = circleBtn(Ui.IconView.CHEVRON_LEFT);
        back.setOnClickListener(v -> build());
        col.addView(back, new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42)));
        TextView pageTitle = Ui.text(this,
                t("Equalizer", "Equalizer"), 32, true, p.text);
        LinearLayout.LayoutParams ptLp = topLp(10);
        col.addView(pageTitle, ptLp);
        // Jujur soal dukungan: sebagian kontrol di bawah
        // belum punya API efek Android di sesi pemutar dan
        // hanya tersimpan, tidak mengubah suara.
        TextView eqNote = Ui.text(this, t(
                "Sebagian efek memakai efek bawaan Android. "
                        + "Yang bertanda belum didukung hanya "
                        + "tersimpan dan belum mengubah suara.",
                "Some effects use built-in Android effects. "
                        + "Ones marked not supported are only "
                        + "saved and do not change the sound yet."),
                13, false, p.muted);
        col.addView(eqNote, topLp(6));
        setContentView(root);

        final java.util.List<View> dimCards =
                new java.util.ArrayList<>();
        final Runnable[] applyDim = new Runnable[1];

        // ---- master Mati/Aktif ----
        LinearLayout masterCard = group();
        LinearLayout masterRow = new LinearLayout(this);
        masterRow.setOrientation(LinearLayout.HORIZONTAL);
        masterRow.setGravity(Gravity.CENTER_VERTICAL);
        masterRow.setPadding(Ui.dp(this, 20), Ui.dp(this, 14),
                Ui.dp(this, 16), Ui.dp(this, 14));
        final TextView masterLabel = Ui.text(this,
                enabled[0] ? t("Aktif", "On") : t("Mati", "Off"),
                17, true, p.muted);
        masterRow.addView(masterLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        masterCard.addView(masterRow);
        col.addView(masterCard, topLp(14));

        // ---- kartu EQ 9-band ----
        LinearLayout eqCard = group();
        LinearLayout eqInner = new LinearLayout(this);
        eqInner.setOrientation(LinearLayout.VERTICAL);
        eqInner.setPadding(Ui.dp(this, 18), Ui.dp(this, 16),
                Ui.dp(this, 18), Ui.dp(this, 18));
        eqCard.addView(eqInner);
        col.addView(eqCard, topLp(14));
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
        boxBg.setColor(dark ? p.surface2 : 0xFFF5F5F7);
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
            sliders[band] = slider;
            column.addView(slider, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Ui.dp(this, 170)));
            TextView freq = Ui.text(this,
                    AudioFx.BAND9_LABELS[band], 11.5f, false,
                    p.muted);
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
        eqHead.addView(eqCircleBtn("+", v -> {
            preset[0] = "custom";
            saveEq.run();
            Toast.makeText(this, t("Preset kustom disimpan",
                    "Custom preset saved"), Toast.LENGTH_SHORT)
                    .show();
        }));
        eqHead.addView(eqCircleBtn("\u2193", v -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("WaveBeat EQ",
                                eqExportJson(bands, preset[0])));
                Toast.makeText(this, t("Pengaturan equalizer "
                                + "disalin",
                        "Equalizer settings copied"),
                        Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {}
        }));
        eqHead.addView(eqCircleBtn("\u2191", v -> {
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
                preset[0] = "custom";
                saveEq.run();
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
        }));

        // ---- section bawah ----
        // Efek suara
        LinearLayout soundBody = new LinearLayout(this);
        soundBody.setOrientation(LinearLayout.VERTICAL);
        soundBody.addView(fxSliderRow(0xFFF43F5E, "\u2248",
                t("Bass boost", "Bass boost"),
                t("Menambah hentakan di nada rendah.",
                        "Adds punch to the low end."),
                "fxBassBoost", 100, 0, 100,
                v -> v + "%"));
        soundBody.addView(fxSubLabel(t("SPASIAL", "SPATIAL")));
        soundBody.addView(fxSliderRow(0xFF0D9488, "\u25CE",
                t("Crossfeed", "Crossfeed"),
                t("Menyempitkan lebar stereo.",
                        "Narrows the stereo width."),
                "fxCrossfeed", 100, 0, 100, v -> v + "%"));
        soundBody.addView(fxSliderRow(0xFF0D9488, "\u25CE",
                t("Head shadow", "Head shadow"),
                t("Pendekatan level: menyempitkan sisi.",
                        "Level approximation: narrows the side."),
                "fxHeadShadow", 700, 100, 2000, v -> v + " Hz"));
        soundBody.addView(fxSubLabel(
                t("KEKERASAN SUARA", "LOUDNESS")));
        soundBody.addView(fxSliderRow(0xFFF97316, "\u266A",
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
        soundBody.addView(fxSwitchRow(0xFF3B82F6, "\u2758",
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
        LinearLayout soundCard = fxSectionCard(
                t("Efek suara", "Sound effects"),
                t("Melampaui bar-bar EQ", "Go beyond the bars"),
                "fxSoundOn", true, soundBody);
        col.addView(soundCard, topLp(14));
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
                chip.setOnClickListener(v -> {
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
                        tempoValueLabels[1].setText(String.valueOf(
                                tempoValues[which][1]));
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
        tempoBody.addView(fxSliderRowRaw(0xFF8B5CF6, "\u2248",
                t("Nada", "Pitch"),
                t("Lebih tinggi/rendah, kecepatan tetap sama.",
                        "Higher or lower, the speed stays the same."),
                "fxPitch", 0, -6, 6,
                v -> String.valueOf(v), tempoSliders,
                tempoValueLabels, 1, () -> {
                    prefs.edit().putInt("fxTempoPreset", 0).apply();
                    refreshTempoChips.run();
                }));
        refreshTempoChips.run();
        LinearLayout tempoCard = fxSectionCard(
                t("Tempo & nada", "Tempo and pitch"),
                t("Putar lagu lebih cepat/lambat, dan geser "
                                + "nadanya",
                        "Play songs faster or slower, and shift "
                                + "their key"),
                "fxTempoOn", true, tempoBody);
        col.addView(tempoCard, topLp(14));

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
        stereoBody.addView(fxSliderRow(0xFF0D9488, "\u21C4",
                t("Offset", "Offset"),
                t("Pendekatan level sisi tunda.",
                        "Delayed-side level approximation."),
                "fxStereoOffset", 30, 0, 100,
                v -> (v / 10) + "," + (v % 10) + " ms"));
        stereoBody.addView(fxSwitchRow(0xFFF59E0B, "\u21C4",
                t("Tunda sisi kiri", "Delay the left side"),
                t("Pendekatan level, bukan tunda asli.",
                        "Level approximation, not a true delay."),
                "fxDelayLeft", false));
        stereoBody.addView(fxSwitchRow(0xFFF43F5E, "\u2248",
                t("Bass tetap di tengah",
                        "Keep the bass centred"),
                t("Pendekatan: lebar efektif dipotong.",
                        "Approximation: effective width reduced."),
                "fxBassCentre", true));
        LinearLayout stereoCard = fxSectionCard(
                t("Peningkat stereo", "Stereo enhancer"),
                t("Suara lebih lebar & lega. Terbaik dengan "
                                + "headphone.",
                        "Wider, roomier sound. Best with "
                                + "headphones."),
                "fxStereoOn", true, stereoBody);
        col.addView(stereoCard, topLp(14));
        dimCards.add(stereoCard);

        // Reverb
        LinearLayout reverbBody = new LinearLayout(this);
        reverbBody.setOrientation(LinearLayout.VERTICAL);
        reverbBody.addView(fxSliderRow(0xFF3B82F6, "\u25CE",
                t("Jumlah", "Amount"),
                t("Seberapa banyak reverb yang terdengar.",
                        "How much reverb you hear."),
                "fxReverbAmount", 0, 0, 100,
                v -> v == 0 ? t("Mati", "Off") : v + "%"));
        reverbBody.addView(fxSliderRow(0xFF0D9488, "\u2194",
                t("Ukuran ruangan", "Room size"),
                t("Kecil dan rapat, atau besar dan panjang.",
                        "Small and tight, or big and long."),
                "fxReverbRoom", 50, 0, 100, v -> v + "%"));
        reverbBody.addView(fxSliderRow(0xFF22C55E, "\u2248",
                t("Damping", "Damping"),
                t("Makin tinggi = makin gelap; makin rendah = "
                                + "makin cerah.",
                        "Higher = darker; lower = brighter."),
                "fxReverbDamping", 50, 0, 100, v -> v + "%"));
        reverbBody.addView(fxSliderRow(0xFFF59E0B, "\u21C4",
                t("Lebar stereo", "Stereo width"),
                t("Dari tengah sampai menyebar lebar.",
                        "From centered to spread wide."),
                "fxReverbWidth", 100, 0, 100, v -> v + "%"));
        LinearLayout reverbCard = fxSectionCard(t("Reverb", "Reverb"),
                t("Mau terasa seperti di konser?",
                        "Wanna feel like you're in a concert?"),
                "fxReverbOn", true, reverbBody);
        col.addView(reverbCard, topLp(14));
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
            miniDiagrams.add(mini);
            row.addView(mini, new LinearLayout.LayoutParams(
                    Ui.dp(this, 74), Ui.dp(this, 44)));
            row.setOnClickListener(v -> {
                prefs.edit().putInt("fx8dMode", mode).apply();
                diagram.setMode(mode);
                style8dRadios(radioDots, mode);
                PlayerService.refreshAudioFx();
            });
            d8Body.addView(row);
            if (i < modes.length - 1) d8Body.addView(fxDivider());
        }
        style8dRadios(radioDots, prefs.getInt("fx8dMode", 2));
        d8Body.addView(fxSliderRowCb(0xFF8B5CF6, "\u25D4",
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
        d8Body.addView(fxSliderRowCb(0xFF0D9488, "\u2194",
                t("Kedalaman", "Depth"),
                t("Seberapa jauh ke sisi. Terbaik dengan "
                                + "crossfeed dan peningkat stereo "
                                + "mati.",
                        "How far it goes to the sides."),
                "fx8dDepth", 85, 0, 100, v -> v + "%",
                v -> diagram.setDepth(v)));
        LinearLayout d8Card = fxSectionCard(
                t("Audio 8D", "8D audio"),
                t("Suara mengelilingi kepalamu. Pakai headphone.",
                        "The sound circles around your head. "
                                + "Use headphones."),
                "fx8dOn", true, d8Body);
        col.addView(d8Card, topLp(14));
        dimCards.add(d8Card);

        // Master switch + buram saat mati (Tempo & nada tetap
        // aktif berwarna penuh).
        applyDim[0] = () -> {
            masterLabel.setText(enabled[0]
                    ? t("Aktif", "On") : t("Mati", "Off"));
            masterLabel.setTextColor(enabled[0] ? p.text : p.muted);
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
        masterRow.addView(coloredSwitch(enabled[0], on -> {
            enabled[0] = on;
            saveEq.run();
            applyDim[0].run();
        }));
        presetLabel.setText(t(AudioFx.eq9PresetLabel(this), AudioFx.eq9PresetLabel(this)));
        for (int i = 0; i < chips.length; i++) {
            styleEqChip(chips[i],
                    AudioFx.PRESET9_KEYS[i].equals(preset[0]));
        }
        applyDim[0].run();
    }

    private String tempoLabel(int pct) {
        return (pct / 100) + "," + String.format(
                java.util.Locale.US, "%02d", pct % 100) + "\u00D7";
    }

    private String eqExportJson(int[] bands, String preset) {
        try {
            JSONObject o = new JSONObject();
            o.put("app", "WaveBeat");
            o.put("preset", preset);
            JSONArray arr = new JSONArray();
            for (int b : bands) arr.put(b);
            o.put("bands", arr);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    private FrameLayout eqCircleBtn(String glyph,
                                    View.OnClickListener click) {
        FrameLayout b = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(dark ? p.surface2 : 0xFFF5F5F7);
        b.setBackground(bg);
        TextView tv = Ui.text(this, glyph, 17, true, p.text);
        tv.setGravity(Gravity.CENTER);
        b.addView(tv, Ui.centered(Ui.dp(this, 42), Ui.dp(this, 42)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                Ui.dp(this, 42), Ui.dp(this, 42));
        lp.leftMargin = Ui.dp(this, 8);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    /** Chip preset EQ/tempo: terpilih aksen pink seperti mock. */
    private void styleEqChip(TextView chip, boolean selected) {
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
        meta.addView(Ui.oneLine(Ui.text(this, title, 19, true,
                p.text)));
        if (sub != null && !sub.isEmpty()) {
            meta.addView(Ui.text(this, sub, 13.5f, false, p.muted));
        }
        head.addView(meta, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        boolean on = prefs.getBoolean(key, def);
        body.setVisibility(on ? View.VISIBLE : View.GONE);
        head.addView(coloredSwitch(on, checked -> {
            prefs.edit().putBoolean(key, checked).apply();
            animateFxBody(body, checked);
            PlayerService.refreshAudioFx();
        }));
        inner.addView(head);
        inner.addView(body);
        return card;
    }

    private void animateFxBody(final LinearLayout body,
                               boolean open) {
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
            anim.setDuration(320);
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
                            body.getLayoutParams().height =
                                    ViewGroup.LayoutParams
                                            .WRAP_CONTENT;
                            body.setAlpha(1f);
                            body.requestLayout();
                        }
                    });
            anim.start();
        } else {
            final int start = body.getHeight();
            android.animation.ValueAnimator anim =
                    android.animation.ValueAnimator.ofInt(start, 0);
            anim.setDuration(260);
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
                            body.setVisibility(View.GONE);
                            body.getLayoutParams().height =
                                    ViewGroup.LayoutParams
                                            .WRAP_CONTENT;
                            body.setAlpha(1f);
                            body.requestLayout();
                        }
                    });
            anim.start();
        }
    }

    private interface FxLabel { String of(int v); }
    private interface FxValue { void of(int v); }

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
        TextView g = Ui.text(this, glyph, 17, true, 0xFFFFFFFF);
        g.setGravity(Gravity.CENTER);
        circle.addView(g, Ui.centered(Ui.dp(this, 40),
                Ui.dp(this, 40)));
        row.addView(circle, new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 40)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 14);
        meta.addView(Ui.oneLine(Ui.text(this, title, 16.5f, true,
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
        FxSliderView slider = new FxSliderView(
                (cur - min) / (float) (max - min), fraction -> {
                    int v = Math.round(min + fraction * (max - min));
                    prefs.edit().putInt(key, v).apply();
                    val[0].setText(label.of(v));
                    if (extra != null) extra.of(v);
                    PlayerService.refreshAudioFx();
                });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 30));
        slp.leftMargin = Ui.dp(this, 54);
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
        FxSliderView slider = new FxSliderView(
                (cur - min) / (float) (max - min), fraction -> {
                    int v = Math.round(min + fraction * (max - min));
                    prefs.edit().putInt(key, v).apply();
                    val[0].setText(label.of(v));
                    if (extra != null) extra.run();
                    PlayerService.refreshAudioFx();
                });
        slidersOut[idx] = slider;
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 30));
        slp.leftMargin = Ui.dp(this, 54);
        slp.topMargin = Ui.dp(this, 2);
        wrap.addView(slider, slp);
        return wrap;
    }

    private View fxSwitchRow(int color, String glyph, String title,
                             String sub, String key, boolean def) {
        LinearLayout wrap = fxRowBase(color, glyph, title, sub, null);
        LinearLayout row = (LinearLayout) wrap.getChildAt(0);
        row.addView(coloredSwitch(prefs.getBoolean(key, def),
                on -> {
                    prefs.edit().putBoolean(key, on).apply();
                    PlayerService.refreshAudioFx();
                }));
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

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            float cy = getHeight() / 2f;
            float left = Ui.dp(getContext(), 8);
            float right = getWidth() - Ui.dp(getContext(), 8);
            float x = left + fraction * (right - left);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(dark ? 0xFF3A3A3C : 0xFFE3E3E8);
            canvas.drawRoundRect(new android.graphics.RectF(
                    left, cy - Ui.dp(getContext(), 2.5f), right,
                    cy + Ui.dp(getContext(), 2.5f)),
                    Ui.dp(getContext(), 3), Ui.dp(getContext(), 3),
                    paint);
            paint.setColor(Ui.ACCENT);
            canvas.drawRoundRect(new android.graphics.RectF(
                    left, cy - Ui.dp(getContext(), 2.5f), x,
                    cy + Ui.dp(getContext(), 2.5f)),
                    Ui.dp(getContext(), 3), Ui.dp(getContext(), 3),
                    paint);
            canvas.drawCircle(x, cy, Ui.dp(getContext(), 8), paint);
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
                    float left = Ui.dp(getContext(), 8);
                    float right = getWidth() - Ui.dp(getContext(), 8);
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
                case 3: // Drift
                    // Frekuensi bulat (periodik 2pi): rumus
                    // lama 0,7/1,9/1,1/2,3 tidak periodik,
                    // jadi setelah satu putaran titik keluar
                    // dari garis yang digambar (terbukti di
                    // video Denny). |x|<=1, |y|<=0,8.
                    x = 0.65 * Math.sin(t)
                            + 0.35 * Math.sin(2 * t + 1.3);
                    y = 0.55 * Math.sin(2 * t + 0.6)
                            + 0.25 * Math.cos(3 * t);
                    break;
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
            double amp = 0.35 + 0.65 * (depth / 100.0);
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
            if (mode != 1) path.close();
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
            if (running) {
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
            if (running && isShown()) {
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
            paint.setColor(dark ? 0xFF3A3A3C : 0xFFE3E3E8);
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
            paint.setColor(dark ? 0xFFAEAEB2 : 0xFF8E8E93);
            canvas.drawCircle(cx, thumbY, Ui.dp(getContext(), 10),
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

    private void showDownloadsPage() {
        page = PAGE_DOWNLOADS;
        final java.util.List<InnerTube.Song> songs =
                Downloads.list(this);
        java.util.Collections.reverse(songs); // terbaru di atas
        LinearLayout col = subPage(
                t("Unduhan offline", "Offline downloads"));

        TextView summary = Ui.text(this, songs.isEmpty()
                ? t("Belum ada lagu tersimpan di perangkat ini",
                        "No songs saved on this device yet")
                : songs.size() + " " + t("lagu", "songs")
                        + " \u2022 " + Downloads.formatBytes(
                                Downloads.totalBytes(this))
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
            java.io.File file = Downloads.fileFor(this, song.videoId);
            String sub = (song.artist == null ? "" : song.artist)
                    + (song.durationSec > 0
                            ? " \u2022 " + durationLabel(
                                    song.durationSec)
                            : "")
                    + (file != null
                            ? " \u2022 " + Downloads.formatBytes(
                                    file.length())
                            : "");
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
                    t("Hapus unduhan", "Delete download"));
            trashBtn.setOnClickListener(v -> confirmDeleteDownload(song));
            row.addView(trashBtn, new LinearLayout.LayoutParams(
                    Ui.dp(this, 42), Ui.dp(this, 42)));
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
    }

    private static String durationLabel(int durationSec) {
        int m = durationSec / 60;
        int s = durationSec % 60;
        return m + ":" + (s < 10 ? "0" : "") + s;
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
                && song.videoId.equals(current.videoId)
                && PlayerService.playing;
        confirm(t("Hapus unduhan?", "Delete download?"),
                (song.title == null ? "" : song.title)
                        + t(" dihapus dari perangkat. Lagu tetap "
                                        + "bisa diputar lewat streaming "
                                        + "dan diunduh lagi nanti.",
                                " will be removed from this device. "
                                        + "It can still stream and be "
                                        + "downloaded again later.")
                        + (playingThis
                                ? t(" Lagu ini sedang diputar.",
                                        " This song is now playing.")
                                : ""),
                t("Hapus", "Delete"), () -> {
                    Downloads.delete(this, song.videoId);
                    toast(t("Unduhan dihapus", "Download deleted"));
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
        long mb = dirSize(getCacheDir()) / (1024 * 1024);
        return mb + " MB " + t("tersimpan", "stored");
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
        cancel.setPadding(0, Ui.dp(this, 13), 0, Ui.dp(this, 13));
        cancel.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
        });
        btns.addView(cancel, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView ok = Ui.text(this, positive, 16, true, 0xFFFF453A);
        ok.setGravity(Gravity.CENTER);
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
                            toast(r.failedFiles > 0
                                    ? t("Cache dihapus sebagian: "
                                            + r.deletedFiles
                                            + " berkas, "
                                            + r.failedFiles
                                            + " gagal",
                                            "Cache partly cleared: "
                                            + r.deletedFiles
                                            + " files, "
                                            + r.failedFiles
                                            + " failed")
                                    : t("Cache dihapus ("
                                            + r.deletedFiles
                                            + " berkas)",
                                            "Cache cleared ("
                                            + r.deletedFiles
                                            + " files)"));
                            recreate();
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
                    Auth.clear(this);
                    InnerTube.authCookie = "";
                    try {
                        CookieManager.getInstance().removeAllCookies(null);
                        CookieManager.getInstance().flush();
                    } catch (Throwable ignored) {}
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

    /**
     * About rame seperti contoh yang disetujui Denny
     * (2026-12-18): latar pastel gradasi + confetti, ikon
     * aplikasi gradasi, pill versi, fitur berikon lucu,
     * baris sosmed berlogo yang bisa diklik/salin, tombol
     * gradasi penutup. Versi dari versionName(), tidak
     * hardcode.
     */
    private void showAbout() {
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
        close.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
        });
        top.addView(close, new LinearLayout.LayoutParams(
                Ui.dp(this, 34), Ui.dp(this, 34)));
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
                12, true, 0xFFEC4899);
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
        pillRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView pill = Ui.text(this, "  v" + versionName() + "  ",
                13, true, 0xFFFFFFFF);
        GradientDrawable pillBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF8B5CF6, 0xFFEC4899});
        pillBg.setCornerRadius(Ui.dp(this, 999));
        pill.setBackground(pillBg);
        pill.setPadding(Ui.dp(this, 10), Ui.dp(this, 4),
                Ui.dp(this, 10), Ui.dp(this, 4));
        pillRow.addView(pill);
        TextView halo = Ui.text(this,
                "  " + t("Halo, Sobat Musik!", "Hello, Music Friend!")
                        + " \uD83D\uDC4B\uD83C\uDFA7",
                15, true, 0xFF111111);
        pillRow.addView(halo);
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
             t("Jutaan lagu siap menemani harimu",
               "Millions of songs for your day")},
            {"\uD83D\uDD0A", "0xFFFCE7F3",
             t("Audio Jernih & Berkualitas", "Clear, Quality Audio"),
             t("Suara jernih, beat terasa mantap",
               "Clear sound, beats that hit")},
            {"\u26A1", "0xFFE0F2FE",
             t("Ringan & Super Cepat", "Light & Super Fast"),
             t("Buka aplikasi langsung keluar, tanpa loading",
               "Opens instantly, no loading")},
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
        col.addView(aboutSocialRow(Ui.IconView.GITHUB, 0xFF111111,
                "GitHub", "Denny3598",
                "https://github.com/Denny3598"), topLp(9));
        col.addView(aboutSocialRow(Ui.IconView.THREADS, 0xFF111111,
                "Threads", "@its.denny1998",
                "https://www.threads.net/@its.denny1998"), topLp(9));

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
        cta.setOnClickListener(v -> {
            if (dlg[0] != null) dlg[0].dismiss();
        });
        LinearLayout.LayoutParams ctaLp = topLp(24);
        cta.setLayoutParams(ctaLp);
        col.addView(cta);

        TextView foot = Ui.text(this,
                t("Dibuat dengan \u2764\uFE0F di Indonesia",
                        "Made with \u2764\uFE0F in Indonesia")
                        + "\n\u00A9 2026 WaveBeat \u2022 "
                        + t("Versi", "Version") + " " + versionName()
                        + " \uD83C\uDF0A",
                12.5f, false, 0xFF71717A);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = topLp(16);
        foot.setLayoutParams(footLp);
        col.addView(foot);

        dlg[0] = new AlertDialog.Builder(this).setView(frame).create();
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
            int w = (int) (getResources().getDisplayMetrics().widthPixels
                    * 0.92f);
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
        meta.addView(Ui.oneLine(Ui.text(this, title, 15.5f, true,
                0xFF111111)));
        meta.addView(Ui.oneLine(Ui.text(this, sub, 13, false,
                0xFF52525B)));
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
        copyBtn.setOnClickListener(v -> {
            try {
                android.content.ClipboardManager cm =
                        (android.content.ClipboardManager)
                                getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText(name, handle));
                toast(t("Disalin: ", "Copied: ") + handle);
            } catch (Throwable ignored) {}
        });
        row.addView(copyBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 36), Ui.dp(this, 36)));
        TextView chev = Ui.text(this, "\u203A", 22, false, 0xFFA1A1AA);
        row.addView(chev);
        row.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse(url)));
            } catch (Throwable t) {
                toast(url);
            }
        });
        return row;
    }


    // ---- Bahasa konten / wilayah / romanisasi ----

    private String contentLanguageLabel() {
        String choice = ContentLocale.languageChoice(this);
        if (ContentLocale.AUTO.equals(choice)) {
            // Izin ditolak/belum ada: jujur tampilkan fallback
            // yang benar-benar dipakai (bahasa aplikasi).
            if (!ContentLocale.hasLocationPermission(this)) {
                return t("Otomatis (izin lokasi mati)",
                        "Automatic (location off)") + ": "
                        + Lang.NAMES[Lang.indexOf(langCode)];
            }
            String country = ContentLocale.autoCountry(this);
            if (country.isEmpty()) {
                return t("Otomatis dari lokasi",
                        "Automatic from location") + ": "
                        + Lang.NAMES[Lang.indexOf(langCode)];
            }
            String label = t("Otomatis dari lokasi",
                    "Automatic from location") + " ("
                    + Lang.NAMES[Lang.indexOf(
                            ContentLocale.languageForCountry(
                                    country))] + ")";
            return ContentLocale.autoCountryStale(this)
                    ? label + " \u2022 " + t("data lama",
                            "old data") : label;
        }
        if (ContentLocale.FOLLOW.equals(choice)) {
            return t("Ikuti bahasa aplikasi",
                    "Follow app language");
        }
        return Lang.NAMES[Lang.indexOf(choice)];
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
        String[] labels =
                new String[ContentLocale.COUNTRIES.length + 1];
        for (int i = 0; i < ContentLocale.COUNTRIES.length; i++) {
            labels[i] = ContentLocale.countryName(
                    this, ContentLocale.COUNTRIES[i]);
        }
        labels[labels.length - 1] = t("Otomatis dari lokasi",
                "Automatic from location");
        String choice = ContentLocale.regionChoice(this);
        int checked = labels.length - 1;
        for (int i = 0; i < ContentLocale.COUNTRIES.length; i++) {
            if (ContentLocale.COUNTRIES[i].equals(choice)) {
                checked = i;
                break;
            }
        }
        pick(t("Wilayah konten", "Content region"), labels,
                checked, which -> {
                    String value = which == labels.length - 1
                            ? ContentLocale.AUTO
                            : ContentLocale.COUNTRIES[which];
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
                            + "bahasa dan negara konten",
                    "Approximate location is only for content "
                            + "language and country"));
            if (Build.VERSION.SDK_INT >= 23) {
                requestPermissions(new String[]{
                        android.Manifest.permission
                                .ACCESS_COARSE_LOCATION}, 77);
            }
        } else {
            ContentLocale.refreshFromLocation(this, () -> {
                if (!isFinishing() && !isDestroyed()) recreate();
            });
        }
        recreate();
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
                ContentLocale.refreshFromLocation(this, () -> {
                    if (!isFinishing() && !isDestroyed()) {
                        recreate();
                    }
                });
            } else {
                toast(t("Tanpa izin lokasi, bahasa dan negara "
                                + "konten tetap pilihan manual",
                        "Without location permission, content "
                                + "language and country stay manual"));
                recreate();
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
                    // Berlaku juga untuk lagu yang sedang
                    // jalan; memilih Mati tidak membatalkan
                    // timer manual dari popup pemutar.
                    if (minutes > 0) {
                        try {
                            startService(new Intent(this,
                                    PlayerService.class)
                                    .setAction(PlayerService
                                            .ACTION_SLEEP_TIMER)
                                    .putExtra("minutes", minutes));
                        } catch (Throwable ignored) {}
                    }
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
                t("WaveBeat memakai akun YouTube Music yang kamu hubungkan untuk Beranda, playlist, suka, dan riwayatmu.",
                        "WaveBeat uses the YouTube Music account you connect for your Home, playlists, likes, and history.")
                + "\n\n" + t("Sesi login tersimpan di HP ini dan hanya dikirim ke YouTube Music.",
                        "Your sign-in session stays on this phone and is only sent to YouTube Music.")
                + "\n\n" + t("Izin lokasi perkiraan hanya diminta bila bahasa atau wilayah konten diatur Otomatis dari lokasi, hanya untuk menentukan negara konten.",
                        "Approximate location is only requested when content language or region is set to Automatic from location, only to work out the content country.")
                + "\n\n" + t("WaveBeat tidak melacak lokasimu terus-menerus di latar belakang dan tidak menyimpan koordinatmu.",
                        "WaveBeat does not track your location continuously in the background and does not store your coordinates.")
                + "\n\n" + t("Unduhan, cache, favorit, dan pengaturan tersimpan di HP ini.",
                        "Downloads, cache, favourites, and settings are stored on this phone.")
                + "\n\n" + t("Laporan diagnostik yang kamu salin tidak berisi email, lokasi, token, atau data akun.",
                        "The diagnostics report you copy contains no email, location, tokens, or account data.")
                + "\n\n" + t("Lirik diambil dari layanan lirik pihak ketiga; cover bergerak dari Apple Music.",
                        "Lyrics come from third-party lyric services; animated covers come from Apple Music.");
        showTextPanel(t("Kebijakan privasi", "Privacy policy"),
                body);
    }

    private void showLicences() {
        String body =
                t("WaveBeat tidak membundel pustaka kode pihak ketiga; aplikasi dibangun dengan API Android bawaan.",
                        "WaveBeat bundles no third-party code libraries; it is built with built-in Android APIs.")
                + "\n\n" + t("Font yang dipakai berlisensi SIL Open Font License 1.1:",
                        "Fonts used are under the SIL Open Font License 1.1:")
                + "\nPlus Jakarta Sans, Poppins, Inter, Montserrat, Nunito, Quicksand, Oswald, Lora, Playfair Display, Caveat, Pacifico, JetBrains Mono."
                + "\n\n" + t("Layanan konten dan lirik:",
                        "Content and lyric services:")
                + "\nYouTube Music, Apple Music, lrc.red, Better Lyrics, LRCLIB, LyricsPlus, UNISON."
                + "\n\n" + t("Nama dan merek layanan di atas milik pemiliknya masing-masing.",
                        "The service names and brands above belong to their respective owners.");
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
                            i.putExtra(Intent.EXTRA_TITLE,
                                    "wavebeat-pengaturan.json");
                            startActivityForResult(i, 71);
                        } else {
                            Intent i = new Intent(
                                    Intent.ACTION_OPEN_DOCUMENT);
                            i.addCategory(
                                    Intent.CATEGORY_OPENABLE);
                            i.setType("application/json");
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
            case "coverMotion": case "reduceAnimations":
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
                return stringOneOf(type, value, new String[]{
                        "Otomatis", "lrc.red", "Better Lyrics",
                        "LRCLIB", "LyricsPlus", "UNISON",
                        "YouTube Music"});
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
        String[] parts = ((String) value).split(",", -1);
        if (parts.length != count) return false;
        for (String part : parts) {
            try {
                int v = Integer.parseInt(part.trim());
                if (v < AudioFx.BAND_MIN_MB
                        || v > AudioFx.BAND_MAX_MB) return false;
            } catch (Throwable t) {
                return false;
            }
        }
        return true;
    }

    private String backupJson() throws Exception {
        JSONObject settings = new JSONObject();
        for (java.util.Map.Entry<String, ?> e
                : prefs.getAll().entrySet()) {
            Object v = e.getValue();
            String type = v instanceof Boolean ? "bool"
                    : v instanceof Integer ? "int"
                    : v instanceof String ? "string" : "";
            // Hanya kunci eksplisit dengan nilai sah yang
            // ditulis; yang lain tidak ikut sama sekali.
            if (type.isEmpty() || !backupValueValid(
                    e.getKey(), type, v)) continue;
            settings.put(e.getKey(), new JSONObject()
                    .put("type", type).put("value", v));
        }
        JSONObject root = new JSONObject();
        root.put("app", "WaveBeat");
        root.put("version", 1);
        root.put("theme", dark ? "dark" : "light");
        root.put("settings", settings);
        return root.toString(2);
    }

    private void writeBackup(android.net.Uri uri) {
        Ui.io(() -> {
            boolean ok = false;
            try (java.io.OutputStream out = getContentResolver()
                    .openOutputStream(uri, "wt")) {
                if (out != null) {
                    out.write(backupJson().getBytes(
                            java.nio.charset.StandardCharsets.UTF_8));
                    out.flush();
                    ok = true;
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

    private void readBackup(android.net.Uri uri) {
        Ui.io(() -> {
            boolean ok = false;
            String theme = null;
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
                JSONObject root = new JSONObject(new String(
                        bos.toByteArray(),
                        java.nio.charset.StandardCharsets.UTF_8));
                // Struktur persis: app/version/theme/settings,
                // tanpa kunci asing.
                if (root.length() != 4
                        || !"WaveBeat".equals(root.get("app"))
                        || !(root.get("version") instanceof Number)
                        || ((Number) root.get("version"))
                                .doubleValue() != 1.0) {
                    throw new Exception("bad file");
                }
                Object themeObj = root.get("theme");
                if (!"dark".equals(themeObj)
                        && !"light".equals(themeObj)) {
                    throw new Exception("bad theme");
                }
                theme = (String) themeObj;
                JSONObject settings =
                        root.optJSONObject("settings");
                if (settings == null) throw new Exception("bad");
                // Validasi SEMUA dulu sebelum menulis apa pun:
                // satu kunci/tipe/rentang salah = tolak utuh,
                // pengaturan lama tidak berubah sama sekali.
                java.util.Map<String, Object> parsed =
                        new java.util.LinkedHashMap<>();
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
                        throw new Exception("bad value");
                    }
                    parsed.put(key, value);
                }
                SharedPreferences.Editor ed = prefs.edit();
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
                if (!ed.commit()) throw new Exception("commit");
                ok = true;
            } catch (Throwable t) {
                ok = false;
            }
            final boolean done = ok;
            final String restoredTheme = theme;
            Ui.main(() -> {
                if (!done) {
                    toast(t("File cadangan tidak valid",
                            "Invalid backup file"));
                    return;
                }
                boolean applied = true;
                // Tema: terapkan lalu verifikasi terbaca.
                NativeData.setRaw(this, NativeData.KEY_THEME,
                        JSONObject.quote(restoredTheme));
                if (!restoredTheme.equals(
                        NativeData.theme(this))) {
                    applied = false;
                }
                // Ikon launcher benar-benar diganti.
                if (!AppIcons.apply(this, AppIcons.find(
                        AppIcons.currentKey(this)))) {
                    applied = false;
                }
                // Bahasa/wilayah: cache konten dibuang; mode
                // otomatis dicek lokasinya bila izin ada,
                // bila tidak label menunjukkan fallback.
                Api.clearContentCaches(this);
                prefs.edit().putInt("contentVersion",
                        prefs.getInt("contentVersion", 0) + 1)
                        .apply();
                if (ContentLocale.usesAuto(this)
                        && ContentLocale
                                .hasLocationPermission(this)) {
                    ContentLocale.refreshFromLocation(this,
                            () -> {
                                if (!isFinishing()
                                        && !isDestroyed()) {
                                    recreate();
                                }
                            });
                }
                // Romanisasi, autoplay, equalizer/efek.
                romanisationMode(this);
                PlayerService.autoplay = savedAutoplay(this);
                PlayerService.refreshAudioFx();
                langCode = Lang.code(this);
                toast(applied
                        ? t("Pengaturan dipulihkan",
                                "Settings restored")
                        : t("Pengaturan dipulihkan sebagian, "
                                        + "ada yang gagal diterapkan",
                                "Settings partly restored, "
                                        + "some could not be applied"));
                recreate();
            });
        });
    }

    /**
     * Sanitasi diagnostik sebelum ditampilkan/disalin:
     * token/cookie/bearer/poToken, email, query URL, dan
     * string acak panjang (fragmen token) diganti
     * <redacted>; stack trace dipangkas ke pengecualian +
     * 15 frame pertama supaya tidak membocorkan isi pesan
     * error yang panjang.
     */
    private String sanitizeDiagnostics(String raw) {
        if (raw == null) return "";
        String out = raw;
        out = out.replaceAll(
                "(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+",
                "$1<redacted>");
        out = out.replaceAll(
                "(?i)\\b(SAPISID|SAPISIDHASH|SID|HSID|SSID|"
                        + "APISID|__Secure-[A-Za-z0-9_-]+|"
                        + "poToken|pot|token|cookie|authorization|"
                        + "auth)\\b\\s*[:=]\\s*[^\\s,;|]+",
                "$1=<redacted>");
        out = out.replaceAll(
                "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}",
                "<redacted>");
        out = out.replaceAll("(https?://[^\\s?]+)\\?[^\\s]*",
                "$1?<redacted>");
        // Fragmen token: rangkaian base64/hex panjang.
        out = out.replaceAll("[A-Za-z0-9_+/=-]{32,}",
                "<redacted>");
        String[] lines = out.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int frames = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("at ")
                    || trimmed.startsWith("Caused by:")) {
                frames++;
                if (frames > 15) continue;
            }
            if (sb.length() > 0) sb.append("\n");
            sb.append(line.length() > 300
                    ? line.substring(0, 300) + "…" : line);
        }
        if (frames > 15) {
            sb.append("\n").append(t("… (stack trace dipangkas)",
                    "… (stack trace trimmed)"));
        }
        return sb.toString();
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

    private void copyDiagnosticsReport() {
        String report = "WaveBeat v" + versionName()
                + "\n" + t("Perangkat", "Device") + ": "
                + Build.MANUFACTURER + " " + Build.MODEL
                + " (Android " + Build.VERSION.RELEASE + ")"
                + "\n\n" + t("Diagnostik pemutaran lagu",
                        "Song playback diagnostics") + ":\n"
                + InnerTube.diagSummary()
                + "\n\n" + t("Diagnostik aplikasi",
                        "App diagnostics") + ":\n"
                + MusicApp.appDiagnostics(this)
                + "\n\n" + t("Diagnostik lirik",
                        "Lyrics diagnostics") + ":\n"
                + lyricDiagText();
        report = sanitizeDiagnostics(report);
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager)
                            getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData
                        .newPlainText("WaveBeat", report));
            }
            toast(t("Laporan diagnostik disalin",
                    "Diagnostics report copied"));
        } catch (Throwable ignored) {
            toast(t("Salin gagal", "Copy failed"));
        }
    }

    private void showDiagnostics() {
        TextView tv = Ui.text(this,
                t("Diagnostik pemutaran lagu:\n",
                        "Song playback diagnostics:\n")
                        + sanitizeDiagnostics(
                                InnerTube.diagSummary()),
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
        Toast.makeText(this, Lang.t(this, msg), Toast.LENGTH_SHORT).show();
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
            recreate();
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
