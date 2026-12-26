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
        g1.addView(switchRow(Ui.IconView.MOON, 0xFF7C3AED, 0xFF2563EB,
                t("Tema gelap", "Dark theme"),
                dark ? t("Gelap", "Dark") : t("Terang", "Light"),
                dark, on -> {
                    NativeData.setRaw(this, NativeData.KEY_THEME,
                            JSONObject.quote(on ? "dark" : "light"));
                    recreate();
                }));
        g1.addView(divider());
        g1.addView(accentRow(Ui.IconView.PALETTE, 0xFFEC4899, 0xFFF97316,
                t("Warna aksen", "Accent colour"),
                t("Sesuaikan warna aplikasi", "Match the app colour"),
                "", this::pickAccent));
        g1.addView(divider());
        g1.addView(valueRow(Ui.IconView.GLOBE, 0xFF0EA5E9, 0xFF2563EB,
                t("Bahasa aplikasi", "App language"),
                t("Bahasa tampilan WaveBeat", "WaveBeat display language"),
                Lang.NAMES[Lang.indexOf(langCode)], this::pickLanguage));
        col.addView(g1);

        // ---- PEMUTARAN ----
        col.addView(sectionLabel(t("PEMUTARAN", "PLAYBACK")));
        LinearLayout g2 = group();
        g2.addView(valueRow(Ui.IconView.BARS, 0xFF2563EB, 0xFF06B6D4,
                t("Kualitas audio", "Audio quality"),
                t("Streaming & unduhan", "Streaming & downloads"),
                qualityLabel(), this::pickQuality));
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
        col.addView(g3);

        // ---- UNDUHAN & CACHE ----
        col.addView(sectionLabel(t("UNDUHAN & CACHE", "DOWNLOADS & CACHE")));
        LinearLayout g4 = group();
        g4.addView(valueRow(Ui.IconView.TRASH, 0xFFEF4444, 0xFFEC4899,
                t("Hapus cache", "Clear cache"),
                cacheSizeLabel(),
                t("Hapus", "Clear"), this::confirmClearCache));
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
            if (!Auth.hasBearer(this)) {
                g5.addView(valueRow(Ui.IconView.PLAY, 0xFF22C55E, 0xFF16A34A,
                        t("Aktifkan putar full (login pakai kode)",
                                "Enable full playback (code sign-in)"),
                        t("Sekali saja, akun tetap masuk",
                                "One time only, account stays signed in"),
                        "", () -> startActivityForResult(
                                new Intent(this, LoginActivity.class), 42)));
                g5.addView(divider());
            }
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
        g6.addView(valueRow(Ui.IconView.BARS, 0xFF2563EB, 0xFF7C3AED,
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
        g6.addView(valueRow(Ui.IconView.WRENCH, 0xFF64748B, 0xFF334155,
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
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 16), Ui.dp(this, 13),
                Ui.dp(this, 16), Ui.dp(this, 13));

        // v1.5.8 (Denny): ikon flat biasa seperti mockup /
        // ikon kualitas audio, bukan emoji 3D; glyph putih
        // di tile gradasi warna aksen yang sama.
        FrameLayout iconBox = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{colorFrom, colorTo});
        bg.setCornerRadius(Ui.dp(this, 13));
        iconBox.setBackground(bg);
        Ui.IconView icon = new Ui.IconView(this, iconType);
        icon.setIconColor(0xFFFFFFFF);
        icon.setStrokeUnits(2.2f);
        iconBox.addView(icon, Ui.centered(Ui.dp(this, 26), Ui.dp(this, 26)));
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

    private View switchRow(int iconType, int colorFrom, int colorTo,
                           String label, String sub, boolean on, BoolFn fn) {
        LinearLayout row = rowBase(iconType, colorFrom, colorTo, label, sub);
        Switch sw = new Switch(this);
        // Switch ON merah-pink seperti mockup.
        try {
            sw.setThumbTintList(android.content.res.ColorStateList
                    .valueOf(0xFFFFFFFF));
            sw.setTrackTintList(new android.content.res.ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{0xFFF43F5E, dark ? 0xFF3A3A3C : 0xFFD1D1D6}));
        } catch (Throwable ignored) {}
        sw.setChecked(on);
        sw.setOnCheckedChangeListener((b, checked) -> fn.run(checked));
        row.addView(sw);
        row.setOnClickListener(v -> sw.setChecked(!sw.isChecked()));
        return row;
    }

    private View valueRow(int iconType, int colorFrom, int colorTo,
                          String label, String sub, String value, Runnable fn) {
        LinearLayout row = rowBase(iconType, colorFrom, colorTo, label, sub);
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


    /** Baris Warna aksen: titik-titik warna seperti mockup. */
    private View accentRow(int iconType, int colorFrom, int colorTo,
                           String label, String sub, String value,
                           Runnable fn) {
        LinearLayout row = rowBase(iconType, colorFrom, colorTo, label, sub);
        int[] dots = {0xFFF43F5E, 0xFF8B5CF6, 0xFF3B82F6,
                0xFF22C55E, 0xFFF97316, 0xFFEC4899};
        int sel = Math.min(prefs.getInt("accent", 0), dots.length - 1);
        LinearLayout dotRow = new LinearLayout(this);
        dotRow.setOrientation(LinearLayout.HORIZONTAL);
        dotRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < dots.length; i++) {
            FrameLayout d = new FrameLayout(this);
            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            bg.setColor(dots[i]);
            if (i == sel) {
                bg.setStroke(Math.max(1, Ui.dp(this, 2)), 0xFFFFFFFF);
            }
            d.setBackground(bg);
            if (i == sel) {
                Ui.IconView ck = new Ui.IconView(this, Ui.IconView.CHECK);
                ck.setIconColor(0xFFFFFFFF);
                ck.setStrokeUnits(2.6f);
                d.addView(ck, Ui.centered(Ui.dp(this, 12), Ui.dp(this, 12)));
            }
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 20), Ui.dp(this, 20));
            if (i > 0) dlp.leftMargin = Ui.dp(this, 5);
            dotRow.addView(d, dlp);
        }
        row.addView(dotRow);
        TextView chev = Ui.text(this, " \u203A", 22, false, p.muted);
        row.addView(chev);
        if (fn != null) row.setOnClickListener(v -> fn.run());
        return row;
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

    private void pickAccent() {
        String[] labels = {
                t("Merah muda", "Pink"), t("Ungu", "Purple"),
                t("Biru", "Blue"), t("Hijau", "Green"),
                t("Oranye", "Orange"), t("Pink terang", "Bright pink")};
        pick(t("Warna aksen", "Accent colour"), labels,
                prefs.getInt("accent", 0), which -> {
                    prefs.edit().putInt("accent", which).apply();
                    toast(t("Warna aksen disimpan", "Accent colour saved"));
                    recreate();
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
                        File[] kids = getCacheDir().listFiles();
                        if (kids != null) for (File k : kids) deleteRec(k);
                        Ui.main(() -> {
                            toast(t("Cache dihapus", "Cache cleared"));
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
        GradientDrawable bgGrad = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFFFF1F2, 0xFFF5F3FF, 0xFFEFF6FF});
        bgGrad.setCornerRadius(Ui.dp(this, 28));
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

        // Ikon aplikasi gradasi + nama + tagline.
        FrameLayout logo = new FrameLayout(this);
        GradientDrawable logoBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xFFF97316, 0xFFEC4899, 0xFF8B5CF6});
        logoBg.setCornerRadius(Ui.dp(this, 24));
        logo.setBackground(logoBg);
        Ui.IconView bars = new Ui.IconView(this, Ui.IconView.BARS);
        bars.setIconColor(0xFFFFFFFF);
        logo.addView(bars, Ui.centered(Ui.dp(this, 52), Ui.dp(this, 52)));
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 84), Ui.dp(this, 84));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        logoLp.topMargin = Ui.dp(this, 10);
        col.addView(logo, logoLp);

        TextView name = Ui.text(this, "WaveBeat", 30, true, 0xFF111111);
        name.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams nameLp = topLp(12);
        name.setLayoutParams(nameLp);
        col.addView(name);
        TextView tagline = Ui.text(this, "MUSIC FOR EVERY MOOD",
                12, true, 0xFFEC4899);
        tagline.setGravity(Gravity.CENTER);
        tagline.setLetterSpacing(0.18f);
        col.addView(tagline);

        TextView aboutTitle = Ui.text(this, "About WaveBeat",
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
            dlg[0].getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            Color.TRANSPARENT));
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

    private void showDiagnostics() {
        TextView tv = Ui.text(this,
                t("Diagnostik putar terakhir:\n", "Last playback diagnostics:\n")
                        + InnerTube.diagSummary(),
                12.5f, false, p.text);
        tv.setTextIsSelectable(true);
        int pad = Ui.dp(this, 20);
        tv.setPadding(pad, pad, pad, pad);
        LinearLayout panel = SongMenu.newPanel(this, p);
        panel.addView(popupTitle(t("Diagnostik", "Diagnostics")));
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
