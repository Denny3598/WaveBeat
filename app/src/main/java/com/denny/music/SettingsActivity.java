package com.denny.music;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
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

import org.json.JSONObject;

import java.io.File;

/**
 * Halaman Pengaturan (Denny, 2026-12-18): seperti mockup yang
 * disetujui -- kartu profil (nama YouTube terhubung, email di
 * bawahnya), kelompok Tampilan / Pemutaran / Lirik / Unduhan &
 * Cache / Tentang, ikon warna-warni. Klik avatar di mana pun
 * masuk ke sini; tema, keluar akun, dan diagnostik ada di dalam.
 * About di bawah Cek pembaruan. Pilihan bahasa aplikasi ada.
 */
public class SettingsActivity extends Activity {

    public static final String PREFS = "wavebeat_settings";

    private boolean dark;
    private boolean en;
    private Ui.P p;
    private SharedPreferences prefs;

    private String t(String id, String english) {
        return en ? english : id;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        dark = "dark".equals(NativeData.theme(this));
        en = "en".equals(prefs.getString("language", "id"));
        p = Ui.palette(dark);
        setupWindow();
        build();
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
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        View decor = w.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (Build.VERSION.SDK_INT >= 23) {
            flags = dark ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    : flags | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        }
        if (Build.VERSION.SDK_INT >= 26) {
            flags = dark ? flags & ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                    : flags | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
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
        g1.addView(switchRow("\u263E", 0xFF6D28D9,
                t("Tema gelap", "Dark theme"),
                dark ? t("Gelap", "Dark") : t("Terang", "Light"),
                dark, on -> {
                    NativeData.setRaw(this, NativeData.KEY_THEME,
                            JSONObject.quote(on ? "dark" : "light"));
                    recreate();
                }));
        g1.addView(divider());
        g1.addView(valueRow("\uD83C\uDFA8", 0xFFEC4899,
                t("Warna aksen", "Accent colour"),
                t("Sesuaikan warna aplikasi", "Match the app colour"),
                "", this::pickAccent));
        g1.addView(divider());
        g1.addView(valueRow("\uD83C\uDF10", 0xFF0EA5E9,
                t("Bahasa aplikasi", "App language"),
                t("Bahasa tampilan WaveBeat", "WaveBeat display language"),
                en ? "English" : "Indonesia", this::pickLanguage));
        col.addView(g1);

        // ---- PEMUTARAN ----
        col.addView(sectionLabel(t("PEMUTARAN", "PLAYBACK")));
        LinearLayout g2 = group();
        g2.addView(valueRow("\u224B", 0xFF2563EB,
                t("Kualitas audio", "Audio quality"),
                t("Streaming & unduhan", "Streaming & downloads"),
                qualityLabel(), this::pickQuality));
        g2.addView(divider());
        g2.addView(switchRow("\u2600", 0xFFF97316,
                t("Layar selalu nyala", "Keep screen on"),
                t("Cegah layar mati saat memutar",
                        "Prevent the screen turning off while playing"),
                prefs.getBoolean("keepScreen", true), on ->
                        prefs.edit().putBoolean("keepScreen", on).apply()));
        g2.addView(divider());
        g2.addView(switchRow("\u21C4", 0xFF22C55E,
                t("Putar otomatis", "Autoplay"),
                t("Lanjutkan lagu sejenis", "Continue with similar songs"),
                PlayerService.autoplay, on -> {
                    PlayerService.autoplay = on;
                    prefs.edit().putBoolean("autoplay", on).apply();
                }));
        col.addView(g2);

        // ---- LIRIK ----
        col.addView(sectionLabel(t("LIRIK", "LYRICS")));
        LinearLayout g3 = group();
        g3.addView(valueRow("\uD83C\uDFA4", 0xFF7C3AED,
                t("Sumber lirik utama", "Main lyrics source"),
                t("Diprioritaskan saat memutar",
                        "Prioritised while playing"),
                prefs.getString("lyricSource", t("Otomatis", "Automatic")),
                this::pickLyricSource));
        g3.addView(divider());
        g3.addView(valueRow("A", 0xFF0D9488,
                t("Ukuran lirik", "Lyrics size"),
                t("Atur besar teks lirik", "Set lyrics text size"),
                lyricSizeLabel(), this::pickLyricSize));
        col.addView(g3);

        // ---- UNDUHAN & CACHE ----
        col.addView(sectionLabel(t("UNDUHAN & CACHE", "DOWNLOADS & CACHE")));
        LinearLayout g4 = group();
        g4.addView(valueRow("\uD83D\uDDD1", 0xFFEF4444,
                t("Hapus cache", "Clear cache"),
                cacheSizeLabel(),
                t("Hapus", "Clear"), this::confirmClearCache));
        col.addView(g4);

        // ---- AKUN ----
        col.addView(sectionLabel(t("AKUN", "ACCOUNT")));
        LinearLayout g5 = group();
        boolean loggedIn = Auth.isLoggedIn(this);
        if (!loggedIn) {
            g5.addView(valueRow("\uD83D\uDC64", 0xFF2563EB,
                    t("Masuk dengan Google", "Sign in with Google"),
                    t("Login resmi Google di aplikasi ini",
                            "Official Google sign-in in this app"),
                    "", () -> startActivityForResult(
                            new Intent(this, WebLoginActivity.class), 42)));
            g5.addView(divider());
            g5.addView(valueRow("\uD83D\uDD22", 0xFF7C3AED,
                    t("Masuk pakai kode", "Sign in with a code"),
                    t("Cara lain masuk akun", "Another way to sign in"),
                    "", () -> startActivityForResult(
                            new Intent(this, LoginActivity.class), 42)));
        } else {
            if (!Auth.hasBearer(this)) {
                g5.addView(valueRow("\u25B6", 0xFF22C55E,
                        t("Aktifkan putar full (login pakai kode)",
                                "Enable full playback (code sign-in)"),
                        t("Sekali saja, akun tetap masuk",
                                "One time only, account stays signed in"),
                        "", () -> startActivityForResult(
                                new Intent(this, LoginActivity.class), 42)));
                g5.addView(divider());
            }
            g5.addView(valueRow("\u23FB", 0xFFEF4444,
                    t("Keluar dari akun", "Sign out"),
                    t("Keluar dari YouTube Music di aplikasi ini",
                            "Sign out of YouTube Music in this app"),
                    "", this::confirmLogout));
        }
        col.addView(g5);

        // ---- TENTANG ----
        col.addView(sectionLabel(t("TENTANG", "ABOUT")));
        LinearLayout g6 = group();
        g6.addView(valueRow("\u224B", 0xFF2563EB,
                t("Versi WaveBeat", "WaveBeat version"),
                t("Aplikasi pemutar musik", "Music player app"),
                "v" + versionName(), this::showAbout));
        g6.addView(divider());
        g6.addView(valueRow("\u21BB", 0xFF22C55E,
                t("Cek pembaruan", "Check for updates"),
                t("Periksa versi terbaru WaveBeat",
                        "Check for the latest WaveBeat version"),
                "", () -> {
                    toast(t("Mengecek pembaruan\u2026",
                            "Checking for updates\u2026"));
                    Updater.checkManual(this);
                }));
        g6.addView(divider());
        // About tepat di bawah Cek pembaruan (Denny).
        g6.addView(valueRow("\u2139", 0xFF0EA5E9,
                "About",
                t("Tentang WaveBeat & pembuatnya",
                        "About WaveBeat & its maker"),
                "", this::showAbout));
        g6.addView(divider());
        g6.addView(valueRow("\uD83D\uDD27", 0xFF64748B,
                t("Diagnostik", "Diagnostics"),
                t("Catatan putar terakhir", "Last playback log"),
                "", this::showDiagnostics));
        col.addView(g6);

        TextView foot = Ui.text(this,
                "\uD83C\uDF0A WaveBeat\n"
                        + t("Dibuat dengan \u2764 untuk pendengar musik",
                                "Made with \u2764 for music listeners"),
                13, false, p.muted);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = topLp(26);
        foot.setLayoutParams(footLp);
        col.addView(foot);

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
        meta.addView(Ui.oneLine(Ui.text(this,
                loggedIn && !name.isEmpty() ? name
                        : t("Belum masuk", "Not signed in"),
                21, true, p.text)));
        TextView sub = Ui.oneLine(Ui.text(this,
                loggedIn && !handle.isEmpty() ? handle
                        : t("Masuk supaya Beranda jadi personal",
                                "Sign in for a personal Home"),
                15, false, p.muted));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 3);
        meta.addView(sub, subLp);
        card.addView(meta, metaLp);

        TextView chev = Ui.text(this, "\u203A", 26, false, p.muted);
        card.addView(chev);
        if (!loggedIn) {
            card.setOnClickListener(v -> startActivityForResult(
                    new Intent(this, WebLoginActivity.class), 42));
        }
        return card;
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

    private LinearLayout rowBase(String glyph, int color,
                                 String label, String sub) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 13),
                Ui.dp(this, 16), Ui.dp(this, 13));

        FrameLayout iconBox = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(Ui.dp(this, 13));
        iconBox.setBackground(bg);
        TextView g = Ui.text(this, glyph, glyph.length() > 1 ? 20 : 22,
                true, 0xFFFFFFFF);
        g.setGravity(Gravity.CENTER);
        iconBox.addView(g, Ui.centered(Ui.dp(this, 44), Ui.dp(this, 44)));
        row.addView(iconBox, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));

        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 14);
        meta.addView(Ui.oneLine(Ui.text(this, label, 17, false, p.text)));
        if (sub != null && !sub.isEmpty()) {
            TextView s = Ui.oneLine(Ui.text(this, sub, 13.5f, false, p.muted));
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

    private View switchRow(String glyph, int color, String label,
                           String sub, boolean on, BoolFn fn) {
        LinearLayout row = rowBase(glyph, color, label, sub);
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, checked) -> fn.run(checked));
        row.addView(sw);
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        return row;
    }

    private View valueRow(String glyph, int color, String label,
                          String sub, String value, Runnable fn) {
        LinearLayout row = rowBase(glyph, color, label, sub);
        if (value != null && !value.isEmpty()) {
            TextView v = Ui.oneLine(Ui.text(this, value, 15, false,
                    t("Hapus", "Clear").equals(value) ? Ui.ACCENT : p.muted));
            v.setGravity(Gravity.END);
            row.addView(v);
        }
        TextView chev = Ui.text(this, " \u203A", 22, false, p.muted);
        row.addView(chev);
        if (fn != null) row.setOnClickListener(v -> fn.run());
        return row;
    }

    // ---- pickers ------------------------------------------------------------

    private void pick(String title, String[] labels, int checked,
                      java.util.function.IntConsumer fn) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    fn.accept(which);
                })
                .setNegativeButton(t("Batal", "Cancel"), null)
                .show();
    }

    private void pickLanguage() {
        pick(t("Bahasa aplikasi", "App language"),
                new String[]{"Indonesia", "English"}, en ? 1 : 0, which -> {
                    prefs.edit().putString("language",
                            which == 1 ? "en" : "id").apply();
                    recreate();
                });
    }

    private void pickAccent() {
        String[] labels = {
                "\uD83D\uDD34 " + t("Merah muda", "Pink"),
                "\uD83D\uDFE3 " + t("Ungu", "Purple"),
                "\uD83D\uDD35 " + t("Biru", "Blue"),
                "\uD83D\uDFE2 " + t("Hijau", "Green"),
                "\uD83D\uDFE0 " + t("Oranye", "Orange")};
        pick(t("Warna aksen", "Accent colour"), labels,
                prefs.getInt("accent", 0), which -> {
                    prefs.edit().putInt("accent", which).apply();
                    toast(t("Warna aksen disimpan", "Accent colour saved"));
                });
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

    private void pickLyricSource() {
        String[] labels = {t("Otomatis", "Automatic"), "lrc.red",
                "Better Lyrics", "LRCLIB", "LyricsPlus", "YouTube Music"};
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

    private void pickLyricSize() {
        String[] labels = {t("Kecil", "Small"), t("Sedang", "Medium"),
                t("Besar", "Large")};
        String cur = prefs.getString("lyricSize", "medium");
        int checked = "small".equals(cur) ? 0 : "large".equals(cur) ? 2 : 1;
        pick(t("Ukuran lirik", "Lyrics size"), labels, checked, which -> {
            prefs.edit().putString("lyricSize",
                    which == 0 ? "small" : which == 2 ? "large" : "medium")
                    .apply();
            recreate();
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

    private void confirmClearCache() {
        new AlertDialog.Builder(this)
                .setTitle(t("Hapus cache?", "Clear cache?"))
                .setMessage(t("Cache lagu & gambar dihapus. "
                                + "Lagu berikutnya dimuat ulang dari awal.",
                        "Song & image cache will be deleted. "
                                + "The next song loads from scratch."))
                .setPositiveButton(t("Hapus", "Clear"), (d, w) -> {
                    Ui.io(() -> {
                        File[] kids = getCacheDir().listFiles();
                        if (kids != null) for (File k : kids) deleteRec(k);
                        Ui.main(() -> {
                            toast(t("Cache dihapus", "Cache cleared"));
                            recreate();
                        });
                    });
                })
                .setNegativeButton(t("Batal", "Cancel"), null)
                .show();
    }

    private void confirmLogout() {
        new AlertDialog.Builder(this)
                .setTitle(t("Keluar dari akun?", "Sign out?"))
                .setMessage(t("Kamu keluar dari YouTube Music "
                                + "di aplikasi ini.",
                        "You will sign out of YouTube Music in this app."))
                .setPositiveButton(t("Keluar", "Sign out"), (d, w) -> {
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
                })
                .setNegativeButton(t("Batal", "Cancel"), null)
                .show();
    }

    private String versionName() {
        try {
            return getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    private void showAbout() {
        String msg = "WaveBeat v" + versionName() + "\n\n"
                + t("Pemutar musik warna-warni bertenaga YouTube Music, "
                        + "dengan lirik sinkron kata demi kata, animasi "
                        + "halus, dan pembaruan di dalam aplikasi.",
                        "A colourful music player powered by YouTube Music, "
                                + "with word-by-word synced lyrics, smooth "
                                + "animations, and in-app updates.")
                + "\n\n" + t("Dibuat oleh", "Made by") + " Denny Damara\n"
                + "TikTok @dennydamara98\n"
                + "Instagram @its.denny1998\n"
                + "GitHub Denny3598";
        new AlertDialog.Builder(this)
                .setTitle("About WaveBeat")
                .setMessage(msg)
                .setPositiveButton(t("Tutup", "Close"), null)
                .show();
    }

    private void showDiagnostics() {
        TextView tv = Ui.text(this,
                t("Diagnostik putar terakhir:\n", "Last playback diagnostics:\n")
                        + InnerTube.diagSummary(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this)
                .setTitle(t("Diagnostik", "Diagnostics"))
                .setView(sv)
                .setPositiveButton(t("Tutup", "Close"), null)
                .show();
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode,
                                    Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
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

    public static boolean savedKeepScreen(android.content.Context ctx) {
        try {
            return ctx.getSharedPreferences(PREFS, MODE_PRIVATE)
                    .getBoolean("keepScreen", true);
        } catch (Throwable t) {
            return true;
        }
    }

}
