package com.denny.music;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.security.MessageDigest;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * In-app updates from GitHub Releases (Denny, 2026-12-16):
 * WaveBeat checks the public Denny3598/WaveBeat repository for
 * the latest release, and if its tag (vX.Y.Z) is newer than the
 * installed versionName, offers to download the APK asset and
 * hand it to the system installer. Silent when offline or when
 * already up to date; at most once per launch.
 */
public final class Updater {

    // v1.8.7: tanpa api.github.com (kuota 60/jam/IP bikin
    // dialog diam). Redirect releases/latest -> tag.
    private static final String LATEST_URL =
            "https://github.com/Denny3598/WaveBeat/releases/latest";
    private static volatile boolean inFlight = false;
    private static boolean checkedThisLaunch = false;
    private static volatile long lastCheckMs = 0;
    private static volatile boolean dialogShowing = false;
    private static volatile String dismissedVersion = "";
    private static volatile boolean downloadCancelled = false;
    private static volatile HttpURLConnection downloadConn;
    private static volatile boolean pendingResumeTried = false;

    private static String tr(Activity a, String id) {
        return Lang.t(a, id);
    }

    private Updater() {
    }

    public static void checkOnce(Activity activity) {
        if (checkedThisLaunch || activity == null) return;
        checkedThisLaunch = true;
        check(activity);
    }

    /**
     * v1.6.0 (Denny): dialog update harus muncul saat aplikasi
     * dibuka setelah dihapus dari recent apps. Hapus recent
     * tidak selalu membunuh proses (layanan pemutar masih
     * hidup), jadi penjaga sekali-per-proses di atas membuat
     * cek tidak pernah jalan lagi. Cold start = MainActivity
     * dibuat baru tanpa savedInstanceState; di titik itu cek
     * selalu jalan lagi dan penolakan versi sebelumnya di
     * proses yang sama tidak menahannya. Resume dari recent
     * tanpa hapus tidak membuat activity baru, jadi dialog
     * tidak muncul setiap saat.
     */
    public static void checkColdStart(Activity activity) {
        if (activity == null || dialogShowing) return;
        checkedThisLaunch = true;
        dismissedVersion = "";
        check(activity);
    }

    /**
     * v1.5.7 (Denny): dialog pembaruan hanya keluar saat
     * aplikasi baru dibuka (checkOnce), jangan setiap saat.
     * Resume tidak lagi mengecek.
     */
    public static void checkOnResume(Activity activity) {
        // Sengaja kosong.
    }

    /** Manual check from Settings: always reports the result. */
    public static void checkManual(Activity activity) {
        if (activity == null) return;
        dismissedVersion = ""; // manual abaikan Nanti saja
        pendingResumeTried = false;
        if (resumePendingInstall(activity)) return;
        check(activity, true);
    }

    /**
     * APK yang sudah terunduh + tervalidasi dipakai ulang
     * sesudah izin pasang diberikan (kembali dari Pengaturan
     * sistem / buka lagi aplikasi): tidak unduh ulang.
     * Mengembalikan true bila installer dibuka.
     */
    public static boolean resumePendingInstall(Activity activity) {
        if (activity == null || dialogShowing
                || pendingResumeTried) return false;
        try {
            SharedPreferences prefs = activity
                    .getSharedPreferences(SettingsActivity.PREFS,
                            Activity.MODE_PRIVATE);
            String version = prefs.getString(
                    "updaterPendingVersion", "");
            String name = prefs.getString(
                    "updaterPendingApk", "");
            if (version == null || version.isEmpty()
                    || name == null || name.isEmpty()) return false;
            if (Build.VERSION.SDK_INT >= 26
                    && !activity.getPackageManager()
                            .canRequestPackageInstalls()) {
                return false;
            }
            File apk = pendingApkFile(activity, name);
            if (apk == null || !apk.isFile()
                    || !validateApk(activity, apk, version)) {
                clearPending(activity);
                return false;
            }
            pendingResumeTried = true;
            install(activity, apk);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static File pendingApkFile(Activity activity,
                                       String name) {
        // Hanya nama file polos di cache/updates.
        if (name.contains("/") || name.contains("\\")
                || !name.matches("WaveBeat-v[0-9]+(\\.[0-9]+)*\\.apk")) {
            return null;
        }
        return new File(new File(activity.getCacheDir(),
                "updates"), name);
    }

    private static void savePending(Activity activity,
                                    String version, File apk) {
        try {
            activity.getSharedPreferences(SettingsActivity.PREFS,
                    Activity.MODE_PRIVATE).edit()
                    .putString("updaterPendingVersion", version)
                    .putString("updaterPendingApk", apk.getName())
                    .apply();
        } catch (Throwable ignored) {}
    }

    private static void clearPending(Activity activity) {
        try {
            activity.getSharedPreferences(SettingsActivity.PREFS,
                    Activity.MODE_PRIVATE).edit()
                    .remove("updaterPendingVersion")
                    .remove("updaterPendingApk").apply();
        } catch (Throwable ignored) {}
    }
    private static void reportManual(Activity a, boolean manual, String msg) {
        if (!manual) return;
        a.runOnUiThread(() -> android.widget.Toast.makeText(a, msg,
                android.widget.Toast.LENGTH_LONG).show());
    }

    private static void check(Activity activity) {
        check(activity, false);
    }

    private static void check(Activity activity, boolean manual) {
        if (inFlight || dialogShowing) {
            reportManual(activity, manual, tr(activity, "Cek pembaruan sedang berjalan…"));
            return;
        }
        inFlight = true;
        lastCheckMs = System.currentTimeMillis();
        new Thread(() -> {
            try {
                HttpURLConnection conn = open(LATEST_URL);
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                String loc = conn.getHeaderField("Location");
                if ((code != 301 && code != 302 && code != 307 && code != 308)
                        || loc == null) {
                    reportManual(activity, manual,
                            tr(activity, "Cek pembaruan gagal")
                                    + " (HTTP " + code + ")");
                    return;
                }
                String tag = loc.substring(loc.lastIndexOf('/') + 1).trim();
                if (!tag.matches("v[0-9]+(\\.[0-9]+){1,3}")) {
                    reportManual(activity, manual,
                            tr(activity, "Cek pembaruan gagal"));
                    return;
                }
                String latest = tag.substring(1);
                String current = currentVersion(activity);
                if (latest.isEmpty() || compareVersions(latest, current) <= 0
                        || (!manual && latest.equals(dismissedVersion))) {
                    reportManual(activity, manual,
                            tr(activity, "Sudah versi terbaru")
                                    + " (v" + current + ")");
                    return;
                }
                String apkName = "WaveBeat-v" + latest + ".apk";
                String apkUrl = "https://github.com/Denny3598/WaveBeat"
                        + "/releases/download/v" + latest + "/" + apkName;
                // Denny 2026-12-28: changelog tiap update harus
                // berubah sesuai kerja, jangan itu-itu saja.
                // Akarnya notes di-hardcode di sini sejak lama.
                // Sekarang diambil dari description Release versi
                // itu sendiri (atom GitHub, tanpa kuota API).
                String notes = fetchReleaseNotes(tag);
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) {
                        reportManual(activity, manual,
                                tr(activity, "Pembaruan tersedia")
                                        + " v" + latest);
                        return;
                    }
                    showUpdateDialog(activity, current, latest, notes,
                            apkUrl, apkName);
                });
            } catch (Throwable t) {
                reportManual(activity, manual,
                        tr(activity, "Cek pembaruan gagal"));
            } finally {
                inFlight = false;
            }
        }, "wavebeat-updater").start();
    }


    /** Changelog asli Release tag ini dari atom GitHub. */
    private static String fetchReleaseNotes(String tag) {
        try {
            HttpURLConnection conn = open(
                    "https://github.com/Denny3598/WaveBeat/releases.atom");
            conn.setInstanceFollowRedirects(true);
            if (conn.getResponseCode() != 200) return "";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(),
                            StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 262144) break;
                }
            }
            String feed = sb.toString();
            int idAt = feed.indexOf("/" + tag + "</id>");
            if (idAt < 0) return "";
            int c0 = feed.indexOf("<content", idAt);
            int c1 = c0 < 0 ? -1 : feed.indexOf("</content>", c0);
            if (c0 < 0 || c1 < 0) return "";
            int gt = feed.indexOf('>', c0);
            String html = feed.substring(gt + 1, c1);
            // Atom meng-escape HTML; kembalikan lalu buang tag.
            html = html.replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\"").replace("&#39;", "'")
                    .replace("&amp;", "&");
            html = html.replaceAll("(?is)<h2>.*?</h2>", "");
            html = html.replaceAll("(?i)<br\\s*/?>", "\n");
            html = html.replaceAll("(?i)</p>", "\n");
            html = html.replaceAll("<[^>]+>", "");
            StringBuilder out = new StringBuilder();
            for (String raw : html.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (line.toLowerCase(java.util.Locale.ROOT)
                        .startsWith("full changelog")) continue;
                if (out.length() > 0) out.append("\n");
                out.append(line);
            }
            return out.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * Rounded update dialog (Denny, 2026-12-17): "WaveBeat" title
     * on top, version below it, a thin divider, the download
     * progress bar, then the changelog. The same dialog stays
     * open while downloading and its progress bar fills up.
     */
    private static void showUpdateDialog(Activity activity, String current,
                                         String latest, String notes,
                                         String apkUrl, String apkName) {
        boolean dark = "dark".equals(NativeData.theme(activity));
        Ui.P pal = Ui.palette(dark);

        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(activity, 24);
        card.setPadding(pad, Ui.dp(activity, 22), pad, Ui.dp(activity, 20));
        // Latar frosted transparan sama semua popup lain
        // (Denny, 2026-12-28): SongMenu.frostedBg persis
        // popup Kualitas audio, radius kartu dialog tetap.
        GradientDrawable cardBg = SongMenu.frostedBg(activity, dark);
        cardBg.setCornerRadius(Ui.dp(activity, 32));
        card.setBackground(cardBg);

        // Logo garis gradasi oranye -> pink -> ungu di atas
        // judul, simbol musik dihilangkan (mock Denny
        // 2026-12-28).
        Ui.WaveBeatLogoView logo = new Ui.WaveBeatLogoView(activity);
        logo.setBrandGradient(true);
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(
                Ui.dp(activity, 96), Ui.dp(activity, 64));
        logoLp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(logo, logoLp);
        TextView title = Ui.text(activity, "WaveBeat", 26, true, pal.text);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = Ui.dp(activity, 6);
        card.addView(title, titleLp);
        // Version right below the title.
        TextView version = Ui.text(activity,
                tr(activity, "Versi") + " " + latest + " "
                        + tr(activity, "sudah tersedia")
                        + "  \u2022  "
                        + tr(activity, "versi kamu") + " " + current,
                14, false, pal.muted);
        version.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = Ui.dp(activity, 4);
        card.addView(version, vlp);

        // Thin divider.
        View divider = new View(activity);
        divider.setBackgroundColor(dark ? 0x33FFFFFF : 0x1F000000);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(activity, 1)));
        dlp.topMargin = Ui.dp(activity, 16);
        dlp.bottomMargin = Ui.dp(activity, 16);
        card.addView(divider, dlp);

        // Download progress bar (rounded, brand gradient) + label.
        ProgressBar bar = new ProgressBar(activity, null,
                android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(0);
        GradientDrawable track = new GradientDrawable();
        track.setColor(dark ? 0xFF2A2A2E : 0xFFE9E9EE);
        track.setCornerRadius(Ui.dp(activity, 6));
        GradientDrawable fillShape = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFFF9500, 0xFFFA2D55, 0xFFAF52DE});
        fillShape.setCornerRadius(Ui.dp(activity, 6));
        ClipDrawable fill = new ClipDrawable(fillShape, Gravity.LEFT,
                ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, fill});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        bar.setProgressDrawable(layers);
        card.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(activity, 10)));
        TextView progressLabel = Ui.text(activity,
                tr(activity, "Siap diunduh") + " 🎧", 13, false, pal.muted);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = Ui.dp(activity, 8);
        card.addView(progressLabel, plp);

        // Thin divider below the progress bar (Denny, 2026-12-17).
        View divider2 = new View(activity);
        divider2.setBackgroundColor(dark ? 0x33FFFFFF : 0x1F000000);
        LinearLayout.LayoutParams d2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(activity, 1)));
        d2lp.topMargin = Ui.dp(activity, 16);
        card.addView(divider2, d2lp);

        // Changelog below the divider, scrollable when long.
        TextView logTitle = Ui.text(activity, tr(activity, "Yang baru"), 15, true, pal.text);
        LinearLayout.LayoutParams ltlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ltlp.topMargin = Ui.dp(activity, 14);
        card.addView(logTitle, ltlp);
        String log = notes == null || notes.trim().isEmpty()
                ? tr(activity, "Perbaikan dan peningkatan untuk WaveBeat.")
                : prettifyChangelog(activity, notes.trim());
        TextView logText = Ui.text(activity, log, 14, false, pal.muted);
        logText.setLineSpacing(0, 1.25f);
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(logText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // v1.5.7 (Denny): dialog rasio 3:4, tidak terlalu
        // lebar/panjang -- changelog mengisi sisa ruang dan
        // scroll di dalam, tombol tetap di bawah.
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.topMargin = Ui.dp(activity, 6);
        scroll.setLayoutParams(slp);
        card.addView(scroll);

        // Buttons: Nanti saja (soft pill) + Update sekarang
        // (gradient), equal size side by side (Denny v1.2.0:
        // samaratakan lebar & tinggi, sejajar).
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(activity, 20);
        TextView later = pillButton(activity, tr(activity, "Nanti saja"), pal.text,
                Ui.rounded(pal.surface2, Ui.dp(activity, 999)));
        TextView update = pillButton(activity, tr(activity, "Update sekarang"), Color.WHITE,
                gradientPill(activity));
        int btnH = Ui.dp(activity, 48);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                0, btnH, 1f);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                0, btnH, 1f);
        ulp.leftMargin = Ui.dp(activity, 10);
        row.addView(later, llp);
        row.addView(update, ulp);
        card.addView(row, rlp);

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(card);
        dialog.setCancelable(true);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(
                    Color.TRANSPARENT));
            android.util.DisplayMetrics dm =
                    activity.getResources().getDisplayMetrics();
            int w = Math.min((int) (dm.widthPixels * 0.82f),
                    Ui.dp(activity, 340));
            // Sedikit lebih tinggi dari 3:4 lama untuk ruang
            // logo di atas judul, seperti mock.
            int h = Math.min(w * 3 / 2,
                    (int) (dm.heightPixels * 0.82f));
            win.setLayout(w, h);
            // Dim + blur belakang sama popup frosted lain.
            win.setDimAmount(0.34f);
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (Build.VERSION.SDK_INT >= 31) {
                win.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                win.getAttributes().setBlurBehindRadius(
                        Ui.dp(activity, 28));
            }
        }
        final boolean[] downloading = {false};
        later.setOnClickListener(v -> {
            if (downloading[0]) {
                // Batal unduhan: putus koneksi, file parsial
                // dihapus di thread unduhan, dialog tutup.
                downloadCancelled = true;
                HttpURLConnection c = downloadConn;
                if (c != null) c.disconnect();
                dialog.dismiss();
            } else {
                dismissedVersion = latest;
                dialog.dismiss();
            }
        });
        dialog.setOnCancelListener(d -> {
            if (downloading[0]) {
                downloadCancelled = true;
                HttpURLConnection c = downloadConn;
                if (c != null) c.disconnect();
            }
        });
        update.setOnClickListener(v -> {
            // APK versi ini sudah terunduh + sah? Pakai ulang.
            File cached = pendingApkFile(activity, apkName);
            if (cached != null && cached.isFile()
                    && validateApk(activity, cached, latest)) {
                savePending(activity, latest, cached);
                dialog.dismiss();
                install(activity, cached);
                return;
            }
            downloading[0] = true;
            downloadCancelled = false;
            update.setEnabled(false);
            update.setAlpha(0.6f);
            later.setText(tr(activity, "Batal"));
            dialog.setCancelable(true);
            progressLabel.setText(
                    tr(activity, "Mengunduh update…") + " 0%");
            downloadAndInstall(activity, apkUrl, apkName, latest,
                    dialog, bar, progressLabel);
        });
        dialog.setOnDismissListener(d -> dialogShowing = false);
        dialogShowing = true;
        try { dialog.show(); } catch (Throwable t) { dialogShowing = false; }
    }

    /** Changelog disebutkan saja, tanpa link (Denny v1.5.7). */
    private static String stripLinks(String text) {
        if (text == null) return "";
        String out = text;
        // [teks](url) -> teks
        out = out.replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1");
        // bare URLs removed
        out = out.replaceAll("https?://\\S+", "");
        out = out.replaceAll("www\\.\\S+", "");
        // tidy leftover empty brackets / double spaces / blank lines
        out = out.replaceAll("\\(\\s*\\)", "");
        out = out.replaceAll("[ \t]{2,}", " ");
        out = out.replaceAll("\n{3,}", "\n\n");
        return out.trim();
    }

    /**
     * Changelog disebutkan apa saja dengan ikon lucu (emoji),
     * tanpa link (Denny v1.5.7).
     */
    private static String prettifyChangelog(Activity activity, String text) {
        String clean = stripLinks(text == null ? "" : text);
        String[] cycle = {"\u2728", "\uD83C\uDFB5", "\uD83C\uDF0A",
                "\u2B50", "\uD83D\uDC96", "\uD83C\uDF88"};
        StringBuilder out = new StringBuilder();
        int n = 0;
        for (String raw : clean.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            String low = line.toLowerCase(java.util.Locale.ROOT);
            if (low.startsWith("#") || low.startsWith("full changelog")
                    || low.startsWith("what's changed")
                    || low.startsWith("new contributors")) {
                continue;
            }
            line = line.replaceAll("^[-*\u2022]\\s*", "");
            line = line.replaceAll("^\\d+[.)]\\s*", "");
            if (line.isEmpty()) continue;
            String icon;
            if (low.contains("pengaturan") || low.contains("setting")) {
                icon = "\u2699\uFE0F";
            } else if (low.contains("cover") || low.contains("sampul")) {
                icon = "\uD83D\uDDBC\uFE0F";
            } else if (low.contains("blur")) {
                icon = "\uD83C\uDF2B\uFE0F";
            } else if (low.contains("mini")) {
                icon = "\uD83C\uDFA7";
            } else if (low.contains("splash") || low.contains("animasi")) {
                icon = "\uD83C\uDFAC";
            } else if (low.contains("loading") || low.contains("cache")
                    && low.contains("beranda")) {
                icon = "\u26A1";
            } else if (low.contains("prince")) {
                icon = "\uD83D\uDC51";
            } else if (low.contains("lirik")) {
                icon = "\uD83C\uDFA4";
            } else if (low.contains("bahasa")) {
                icon = "\uD83C\uDF10";
            } else if (low.contains("about")) {
                icon = "\u2139\uFE0F";
            } else if (low.contains("pembaruan") || low.contains("update")) {
                icon = "\uD83D\uDD04";
            } else if (low.contains("transparan")) {
                icon = "\uD83E\uDEE7";
            } else if (low.contains("akun")) {
                icon = "\uD83D\uDC64";
            } else if (low.contains("tema")) {
                icon = "\uD83C\uDF19";
            } else if (low.contains("hapus cache")) {
                icon = "\uD83D\uDDD1\uFE0F";
            } else {
                icon = cycle[n % cycle.length];
            }
            n++;
            if (out.length() > 0) out.append("\n");
            // Keep an emoji the notes already start with.
            int first = line.codePointAt(0);
            boolean hasEmoji = first > 0x2500;
            out.append(hasEmoji ? line : icon + " " + line);
        }
        return out.length() == 0
                ? "\u2728 " + tr(activity, "Perbaikan dan peningkatan untuk WaveBeat.")
                : out.toString();
    }

    private static TextView pillButton(Activity activity, String label,
                                       int textColor,
                                       android.graphics.drawable.Drawable bg) {
        TextView b = Ui.text(activity, label, 15, true, textColor);
        b.setGravity(Gravity.CENTER);
        b.setPadding(Ui.dp(activity, 20), Ui.dp(activity, 12),
                Ui.dp(activity, 20), Ui.dp(activity, 12));
        b.setBackground(bg);
        b.setClickable(true);
        return b;
    }

    private static GradientDrawable gradientPill(Activity activity) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFFFF9500, 0xFFFA2D55, 0xFFAF52DE});
        g.setCornerRadius(Ui.dp(activity, 999));
        return g;
    }

    /**
     * Alert kecil berlatar frosted sama semua popup lain
     * (Denny, 2026-12-28) -- menggantikan AlertDialog
     * sistem yang latarnya beda sendiri. Tombol pill sama
     * dialog pembaruan.
     */
    private static void showFrostedAlert(Activity activity, String title,
                                         String message,
                                         String positiveLabel,
                                         Runnable positiveAction,
                                         String negativeLabel) {
        boolean dark = "dark".equals(NativeData.theme(activity));
        Ui.P pal = Ui.palette(dark);
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(activity, 24);
        card.setPadding(pad, Ui.dp(activity, 22), pad, Ui.dp(activity, 20));
        GradientDrawable cardBg = SongMenu.frostedBg(activity, dark);
        cardBg.setCornerRadius(Ui.dp(activity, 28));
        card.setBackground(cardBg);
        TextView t = Ui.text(activity, title, 19, true, pal.text);
        card.addView(t);
        TextView m = Ui.text(activity, message, 15, false, pal.muted);
        m.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dp(activity, 8);
        card.addView(m, mlp);
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(activity, 20);
        card.addView(row, rlp);
        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(card);
        int btnH = Ui.dp(activity, 48);
        if (negativeLabel != null) {
            TextView neg = pillButton(activity, negativeLabel, pal.text,
                    Ui.rounded(pal.surface2, Ui.dp(activity, 999)));
            neg.setOnClickListener(v -> dialog.dismiss());
            row.addView(neg, new LinearLayout.LayoutParams(0, btnH, 1f));
        }
        TextView pos = pillButton(activity, positiveLabel, Color.WHITE,
                gradientPill(activity));
        pos.setOnClickListener(v -> {
            dialog.dismiss();
            if (positiveAction != null) positiveAction.run();
        });
        LinearLayout.LayoutParams plp2 =
                new LinearLayout.LayoutParams(0, btnH, 1f);
        if (negativeLabel != null) plp2.leftMargin = Ui.dp(activity, 10);
        row.addView(pos, plp2);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            Color.TRANSPARENT));
            android.util.DisplayMetrics dm =
                    activity.getResources().getDisplayMetrics();
            win.setLayout(Math.min((int) (dm.widthPixels * 0.82f),
                    Ui.dp(activity, 340)),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            win.setDimAmount(0.34f);
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            if (Build.VERSION.SDK_INT >= 31) {
                win.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
                win.getAttributes().setBlurBehindRadius(
                        Ui.dp(activity, 28));
            }
        }
        try { dialog.show(); } catch (Throwable ignored) {}
    }

    private static void downloadAndInstall(Activity activity,
                                           String apkUrl,
                                           String apkName,
                                           String latest,
                                           Dialog dialog,
                                           ProgressBar bar,
                                           TextView progressLabel) {
        new Thread(() -> {
            File part = null;
            try {
                File dir = new File(activity.getCacheDir(),
                        "updates");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, apkName);
                part = new File(dir, apkName + ".part");
                HttpURLConnection conn = open(apkUrl);
                downloadConn = conn;
                int code = conn.getResponseCode();
                if (code != 200) {
                    throw new Exception("http " + code);
                }
                String type = conn.getContentType();
                if (type != null && !type.isEmpty()
                        && !type.contains("octet-stream")
                        && !type.contains("android.package-archive")
                        && !type.contains("application/zip")) {
                    throw new Exception("bad type");
                }
                long total = conn.getContentLengthLong();
                if (total <= 0 || total > 200L * 1024 * 1024) {
                    throw new Exception("bad length");
                }
                long done = 0;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos =
                             new FileOutputStream(part)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    int lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        if (downloadCancelled) {
                            throw new Exception("cancelled");
                        }
                        fos.write(buf, 0, n);
                        done += n;
                        if (done > total) {
                            throw new Exception("too many bytes");
                        }
                        int pct = (int) (done * 100 / total);
                        if (pct != lastPct) {
                            lastPct = pct;
                            final int shown = pct;
                            activity.runOnUiThread(() -> {
                                bar.setProgress(shown);
                                progressLabel.setText(tr(activity,
                                        "Mengunduh update…")
                                        + " " + shown + "%");
                            });
                        }
                    }
                    fos.flush();
                } finally {
                    downloadConn = null;
                }
                if (downloadCancelled) {
                    throw new Exception("cancelled");
                }
                // Byte harus persis Content-Length: parsial/
                // rusak tidak pernah sampai installer.
                if (done != total || part.length() != total) {
                    throw new Exception("partial");
                }
                if (out.exists()) out.delete();
                if (!part.renameTo(out)) {
                    throw new Exception("rename");
                }
                part = null;
                if (!validateApk(activity, out, latest)) {
                    out.delete();
                    clearPending(activity);
                    throw new Exception("invalid apk");
                }
                savePending(activity, latest, out);
                final File apk = out;
                activity.runOnUiThread(() -> {
                    bar.setProgress(100);
                    progressLabel.setText(tr(activity,
                            "Selesai diunduh, memasang…")
                            + " 🎉");
                    dialog.dismiss();
                    install(activity, apk);
                });
            } catch (Throwable t) {
                if (part != null) {
                    try { part.delete(); } catch (Throwable ignored) {}
                }
                if (downloadCancelled) return;
                activity.runOnUiThread(() -> {
                    dialog.dismiss();
                    showFrostedAlert(activity,
                            tr(activity, "Update gagal diunduh"),
                            tr(activity, "Coba lagi nanti ya, Denny. Periksa koneksi internet kamu."),
                            tr(activity, "Oke"), null, null);
                });
            }
        }, "wavebeat-download").start();
    }

    /**
     * APK sah hanya bila: paket sama, versionName persis
     * versi rilis, versionCode lebih baru dari terpasang,
     * dan tanda tangan sama dengan aplikasi terpasang.
     */
    private static boolean validateApk(Activity activity, File apk,
                                       String latest) {
        try {
            if (apk == null || !apk.isFile() || apk.length() <= 0) {
                return false;
            }
            PackageManager pm = activity.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo archive = pm.getPackageArchiveInfo(
                    apk.getAbsolutePath(), flags);
            if (archive == null
                    || !activity.getPackageName()
                            .equals(archive.packageName)
                    || !latest.equals(archive.versionName)) {
                return false;
            }
            PackageInfo installed = pm.getPackageInfo(
                    activity.getPackageName(), flags);
            long archiveCode = Build.VERSION.SDK_INT >= 28
                    ? archive.getLongVersionCode()
                    : archive.versionCode;
            long installedCode = Build.VERSION.SDK_INT >= 28
                    ? installed.getLongVersionCode()
                    : installed.versionCode;
            if (archiveCode <= installedCode) return false;
            java.util.Set<String> a = signatureDigests(archive);
            java.util.Set<String> b = signatureDigests(installed);
            return !a.isEmpty() && a.equals(b);
        } catch (Throwable t) {
            return false;
        }
    }

    private static java.util.Set<String> signatureDigests(
            PackageInfo info) {
        java.util.Set<String> out = new java.util.HashSet<>();
        try {
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28
                    && info.signingInfo != null) {
                sigs = info.signingInfo
                        .getApkContentsSigners();
            } else {
                sigs = info.signatures;
            }
            if (sigs == null) return out;
            for (Signature sig : sigs) {
                byte[] digest = MessageDigest
                        .getInstance("SHA-256")
                        .digest(sig.toByteArray());
                StringBuilder sb = new StringBuilder();
                for (byte by : digest) {
                    sb.append(String.format(
                            java.util.Locale.US, "%02x", by));
                }
                out.add(sb.toString());
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void install(Activity activity, File apk) {
        // Android 8+: the app needs the user's one-time permission
        // to install packages before the installer will open.
        // APK tetap disimpan sebagai pending: kembali dari
        // Pengaturan sistem langsung memasang file yang sama
        // (resumePendingInstall), tanpa unduh ulang.
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager()
                        .canRequestPackageInstalls()) {
            showFrostedAlert(activity,
                    tr(activity, "Izinkan pasang update"),
                    tr(activity, "Sekali saja ya: izinkan WaveBeat memasang update, lalu kembali ke sini dan update langsung dipasang tanpa unduh ulang."),
                    tr(activity, "Buka pengaturan"), () -> {
                        try {
                            Intent i = new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:"
                                            + activity
                                                    .getPackageName()));
                            activity.startActivity(i);
                        } catch (Throwable ignored) {
                        }
                    }, tr(activity, "Nanti saja"));
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(ApkProvider.uriFor(apk),
                    "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Throwable t) {
            showFrostedAlert(activity,
                    tr(activity, "Installer tidak bisa dibuka"),
                    tr(activity, "File update sudah terunduh, tapi installer tidak bisa dibuka. Coba lagi nanti ya."),
                    tr(activity, "Oke"), null, null);
        }
    }

    private static String currentVersion(Activity activity) {
        try {
            PackageInfo pi = activity.getPackageManager()
                    .getPackageInfo(activity.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Throwable t) {
            return "0";
        }
    }

    /** Compare dotted numeric versions: >0 if a is newer than b. */
    static int compareVersions(String a, String b) {
        String[] pa = a.split("[^0-9]+");
        String[] pb = b.split("[^0-9]+");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length && !pa[i].isEmpty()
                    ? Integer.parseInt(pa[i]) : 0;
            int vb = i < pb.length && !pb[i].isEmpty()
                    ? Integer.parseInt(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "WaveBeat-Android");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        return conn;
    }

    private static JSONObject fetchJson(String url) {
        try {
            HttpURLConnection conn = open(url);
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(
                    conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            return new JSONObject(sb.toString());
        } catch (Throwable t) {
            return null;
        }
    }
}
