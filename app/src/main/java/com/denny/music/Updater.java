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
    // MainActivity pertama di proses ini sudah dibuat.
    // Membedakan restore sesudah proses mati (cold start
    // sungguhan, savedInstanceState terisi) dari recreate
    // di proses yang sama (rotasi/restore activity).
    private static boolean mainCreatedThisProcess = false;
    // Activity cold-start terbaru yang menunggu hasil cek
    // yang sedang berjalan dari activity sebelumnya
    // (hapus recent lalu buka lagi selagi cek belum
    // selesai): hasil dialihkan ke sini, bukan dibuang
    // bersama activity lama yang sudah mati.
    private static volatile java.lang.ref.WeakReference<Activity>
            awaitingActivity;
    private static volatile int checkGen = 0;
    private static volatile int awaitingGen = -1;
    // Hasil cek "ada update" yang belum bisa ditampilkan
    // (activity mati / belum fokus / aplikasi di latar):
    // disampaikan ke cold start / resume berikutnya,
    // bukan hilang diam-diam. Kedaluwarsa 15 menit
    // supaya resume lama tidak memunculkan dialog basi;
    // cold start sesudah itu mengecek ulang dari awal.
    private static volatile String pendingLatest;
    private static volatile String pendingNotes;
    private static volatile String pendingApkUrl;
    private static volatile String pendingApkName;
    private static volatile long pendingAtMs = 0;
    private static final android.os.Handler MAIN_HANDLER =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static volatile boolean dialogShowing = false;
    private static volatile String dismissedVersion = "";
    private static volatile boolean downloadCancelled = false;
    private static volatile HttpURLConnection downloadConn;
    private static volatile boolean pendingResumeTried = false;
    private static final java.util.concurrent.atomic.AtomicInteger
            DOWNLOAD_GEN = new java.util.concurrent.atomic.AtomicInteger();
    private static java.lang.ref.WeakReference<Activity>
            dialogActivity;
    private static boolean dialogAlive() {
        if (!dialogShowing) return false;
        Activity a = dialogActivity == null ? null
                : dialogActivity.get();
        if (a == null || a.isFinishing() || a.isDestroyed()) {
            dialogShowing = false;
            dialogActivity = null;
            return false;
        }
        return true;
    }
    /** Hapus APK update lama, simpan pending saja (F39). */
    public static void pruneOldApks(Activity activity) {
        pruneOldApks((android.content.Context) activity);
    }
    public static void pruneOldApks(android.content.Context ctx) {
        try {
            String keep = ctx.getSharedPreferences(
                    SettingsActivity.PREFS, Activity.MODE_PRIVATE)
                    .getString("updaterPendingApk", "");
            File dir = new File(ctx.getCacheDir(), "updates");
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long now = System.currentTimeMillis();
            for (File f : fs) {
                if (f.getName().equals(keep)) continue;
                if (f.getName().endsWith(".part")
                        && now - f.lastModified() < 3600000) continue;
                f.delete();
            }
        } catch (Throwable ignored) {}
    }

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
     * cek tidak pernah jalan lagi. Resume dari recent tanpa
     * hapus tidak membuat activity baru, jadi dialog tidak
     * muncul setiap saat.
     *
     * v1.27.4 (Denny): dialog tetap tidak keluar sesudah
     * hapus recent lalu buka lagi. Akarnya throttle 5 menit
     * (G47) di sini: proses yang selamat dari hapus recent
     * membawa lastCheckMs cek sebelumnya, jadi buka lagi
     * dalam 5 menit langsung ditolak sebelum mengecek --
     * persis pola tes hapus-lalu-buka-lagi. Throttle waktu
     * dihapus: batasnya sekarang pembuatan MainActivity
     * itu sendiri. MainActivity baru tanpa keadaan
     * tersimpan = peluncuran baru (hapus recent / buka
     * sesudah keluar), selalu cek dan "Nanti saja" lama
     * tidak menahan. MainActivity pertama di proses baru
     * dengan keadaan tersimpan = proses mati lalu dipulih
     * sistem, juga cold start sungguhan, selalu cek.
     * Recreate berkeadaan-tersimpan di proses yang sama
     * (rotasi di luar configChanges, activity dipulih dari
     * tumpukan) bukan peluncuran baru: tidak cek lagi,
     * dialog tidak berulang.
     */
    public static void checkColdStart(Activity activity,
                                      boolean restored) {
        if (activity == null) return;
        boolean firstInProcess = !mainCreatedThisProcess;
        mainCreatedThisProcess = true;
        if (restored && !firstInProcess) return;
        if (dialogAlive()) return;
        checkedThisLaunch = true;
        dismissedVersion = "";
        // Hasil cek sebelumnya yang tertunda (activity lama
        // mati/belum fokus) ditampilkan di sini; bila sudah
        // kedaluwarsa deliverPendingUpdate membuangnya dan
        // cek segar di bawah yang jalan.
        if (deliverPendingUpdate(activity)) return;
        if (inFlight) {
            // Cek dari peluncuran sebelumnya masih berjalan:
            // jangan mulai cek kedua, alihkan hasilnya ke
            // activity baru ini (activity lama sudah mati
            // sesudah hapus recent).
            awaitingGen = checkGen;
            awaitingActivity =
                    new java.lang.ref.WeakReference<>(activity);
            return;
        }
        check(activity);
    }

    /**
     * Sampaikan hasil cek cold-start yang tertunda karena
     * activity saat itu mati, belum dapat fokus jendela,
     * atau aplikasi sedang di latar. Ini BUKAN cek baru:
     * resume biasa tidak pernah mengecek, hanya menerima
     * hasil yang memang sudah ditemukan. Mengembalikan
     * true bila ada hasil tertunda yang masih berlaku
     * (sudah ditampilkan, atau sedang menunggu fokus).
     */
    public static boolean deliverPendingUpdate(Activity activity) {
        String latest = pendingLatest;
        if (latest == null || activity == null) return false;
        if (System.currentTimeMillis() - pendingAtMs
                > 15L * 60 * 1000
                || latest.equals(dismissedVersion)
                || compareVersions(latest,
                        currentVersion(activity)) <= 0) {
            clearPendingUpdate();
            return false;
        }
        if (dialogAlive() || activity.isFinishing()
                || activity.isDestroyed()) return true;
        if (!activity.hasWindowFocus()) {
            // onResume berjalan sebelum fokus jendela
            // didapat, dan izin notifikasi bisa menahan
            // fokus sesaat: tunggu fokus, jangan buang.
            schedulePendingRetry(activity, 0);
            return true;
        }
        String notes = pendingNotes;
        String apkUrl = pendingApkUrl;
        String apkName = pendingApkName;
        clearPendingUpdate();
        showUpdateDialog(activity, currentVersion(activity),
                latest, notes, apkUrl, apkName);
        return true;
    }

    /** Activity penerima hasil cek gen ini: cold start
     *  terbaru yang menunggu, bila masih hidup; selain itu
     *  activity asal cek. */
    private static Activity awaitingTarget(int gen,
                                           Activity fallback) {
        if (awaitingGen == gen && awaitingActivity != null) {
            Activity a = awaitingActivity.get();
            if (a != null && !a.isFinishing() && !a.isDestroyed()) {
                return a;
            }
            if (a != null && (fallback.isFinishing()
                    || fallback.isDestroyed())) return a;
        }
        return fallback;
    }

    private static void clearAwaiting(int gen) {
        if (awaitingGen == gen) {
            awaitingActivity = null;
            awaitingGen = -1;
        }
    }

    private static void clearPendingUpdate() {
        pendingLatest = null;
        pendingNotes = null;
        pendingApkUrl = null;
        pendingApkName = null;
        pendingAtMs = 0;
    }

    /** Tunggu fokus jendela sampai ~30 detik; sesudah itu
     *  hasil tetap tertunda untuk resume/cold start
     *  berikutnya (belum kedaluwarsa 15 menit). */
    private static void schedulePendingRetry(Activity activity,
                                             int attempt) {
        if (attempt >= 75) return;
        final java.lang.ref.WeakReference<Activity> ref =
                new java.lang.ref.WeakReference<>(activity);
        MAIN_HANDLER.postDelayed(() -> {
            if (pendingLatest == null || dialogAlive()) return;
            Activity a = ref.get();
            if (a == null || a.isFinishing() || a.isDestroyed()) {
                return;
            }
            if (a.hasWindowFocus()) deliverPendingUpdate(a);
            else schedulePendingRetry(a, attempt + 1);
        }, 400);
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
    public interface ManualCallback {
        void onUpToDate();
        void onFinished();
    }
    private static volatile ManualCallback manualCallback;
    public static void checkManual(Activity activity,
                                   ManualCallback cb) {
        manualCallback = cb;
        checkManual(activity);
    }
    public static void checkManual(Activity activity) {
        if (activity == null) return;
        dismissedVersion = ""; // manual abaikan Nanti saja
        pendingResumeTried = false;
        // Hasil tertunda lama digantikan cek segar ini,
        // supaya dialog yang sama tidak keluar dua kali.
        clearPendingUpdate();
        // F65: pending lama tidak mengalahkan rilis lebih
        // baru; cek latest dulu, pending setara dipakai di
        // dalam check().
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
            if (apk == null || !apk.isFile()) {
                clearPending(activity);
                return false;
            }
            pendingResumeTried = true;
            // Validasi parse+digest di luar main thread (mega).
            new Thread(() -> {
                boolean ok = validateApk(activity, apk, version);
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing()
                            || activity.isDestroyed()) return;
                    if (ok) install(activity, apk);
                    else clearPending(activity);
                });
            }, "wavebeat-validate").start();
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
        ManualCallback cb = manualCallback;
        if (cb != null) {
            manualCallback = null;
            a.runOnUiThread(() -> {
                if (msg != null && (msg.contains("terbaru")
                        || msg.toLowerCase().contains("up to date")
                        || msg.toLowerCase().contains("latest"))) {
                    cb.onUpToDate();
                } else {
                    cb.onFinished();
                }
            });
            return;
        }
        a.runOnUiThread(() -> android.widget.Toast.makeText(a, msg,
                android.widget.Toast.LENGTH_LONG).show());
    }

    private static void check(Activity activity) {
        check(activity, false);
    }

    private static void check(Activity activity, boolean manual) {
        // Aturan Denny (2026-12-31): versi bnerin angka
        // belakang adalah WaveBeat Beta terpisah
        // (com.denny.music.beta) yang hanya dikirim lewat
        // chat; versi update tanpa angka belakang yang
        // naik GitHub stabil. Beta tidak mengecek GitHub:
        // APK stabil paketnya beda dan tidak boleh
        // ditawarkan sebagai update beta.
        if (activity != null
                && activity.getPackageName() != null
                && activity.getPackageName().endsWith(".beta")) {
            reportManual(activity, manual,
                    "WaveBeat Beta: update lewat chat");
            return;
        }
        if (inFlight || dialogAlive()) {
            reportManual(activity, manual, tr(activity, "Cek pembaruan sedang berjalan…"));
            return;
        }
        inFlight = true;
        final int gen = ++checkGen;
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = open(LATEST_URL);
                conn.setInstanceFollowRedirects(false);
                int code = conn.getResponseCode();
                String loc = conn.getHeaderField("Location");
                if ((code != 301 && code != 302 && code != 307 && code != 308)
                        || loc == null) {
                    clearAwaiting(gen);
                    reportManual(activity, manual,
                            tr(activity, "Cek pembaruan gagal")
                                    + " (HTTP " + code + ")");
                    return;
                }
                String tag = loc.substring(loc.lastIndexOf('/') + 1).trim();
                // H26: query/trailing slash/URL-encoded.
                int q = tag.indexOf('?');
                if (q >= 0) tag = tag.substring(0, q);
                while (tag.endsWith("/")) tag = tag.substring(0, tag.length() - 1);
                try { tag = java.net.URLDecoder.decode(tag, "UTF-8"); }
                catch (Throwable ignored) {}
                if (!tag.matches("v[0-9]{1,9}(\\.[0-9]{1,9}){1,3}")) {
                    clearAwaiting(gen);
                    reportManual(activity, manual,
                            tr(activity, "Cek pembaruan gagal"));
                    return;
                }
                String latest = tag.substring(1);
                String current = currentVersion(activity);
                if (latest.isEmpty() || compareVersions(latest, current) <= 0
                        || (!manual && latest.equals(dismissedVersion))) {
                    clearAwaiting(gen);
                    reportManual(activity, manual,
                            tr(activity, "Sudah versi terbaru")
                                    + " (v" + current + ")");
                    return;
                }
                // Pending setara latest: pakai file itu;
                // pending lebih lama dibuang (F65).
                try {
                    SharedPreferences pp = activity
                            .getSharedPreferences(
                                    SettingsActivity.PREFS,
                                    Activity.MODE_PRIVATE);
                    String pendV = pp.getString(
                            "updaterPendingVersion", "");
                    if (pendV != null && !pendV.isEmpty()
                            && compareVersions(pendV, latest) < 0) {
                        clearPending(activity);
                        pruneOldApks(activity);
                    } else if (latest.equals(pendV)
                            && !awaitingTarget(gen, activity)
                                    .isFinishing()
                            && !awaitingTarget(gen, activity)
                                    .isDestroyed()
                            && resumePendingInstall(
                                    awaitingTarget(gen, activity))) {
                        clearAwaiting(gen);
                        return;
                    }
                    String badV = pp.getString(
                            "updaterBadVersion", "");
                    if (latest.equals(badV) && !manual) {
                        clearAwaiting(gen);
                        return;
                    }
                } catch (Throwable ignored) {}
                String apkName = "WaveBeat-v" + latest + ".apk";
                String apkUrl = "https://github.com/Denny3598/WaveBeat"
                        + "/releases/download/v" + latest + "/" + apkName;
                // Denny 2026-12-28: changelog tiap update harus
                // berubah sesuai kerja, jangan itu-itu saja.
                // Akarnya notes di-hardcode di sini sejak lama.
                // Sekarang diambil dari description Release versi
                // itu sendiri (atom GitHub, tanpa kuota API).
                String notes = fetchReleaseNotes(tag);
                MAIN_HANDLER.post(() -> {
                    // Activity cold-start terbaru yang
                    // menunggu cek ini menang atas activity
                    // asal (yang bisa sudah mati sesudah
                    // hapus recent).
                    Activity target = awaitingTarget(gen, activity);
                    clearAwaiting(gen);
                    if (dialogAlive()) return;
                    if (!manual && latest.equals(dismissedVersion)) {
                        return;
                    }
                    if (target.isFinishing() || target.isDestroyed()
                            || !target.hasWindowFocus()) {
                        // Dulu hasil dibuang diam-diam di
                        // sini (fokus belum didapat / activity
                        // mati / aplikasi di latar) dan tidak
                        // ada cek ulang sampai cold start
                        // berikutnya yang pun ditahan throttle.
                        // Sekarang ditunda: disampaikan saat
                        // fokus kembali, resume, atau cold
                        // start berikutnya.
                        pendingLatest = latest;
                        pendingNotes = notes;
                        pendingApkUrl = apkUrl;
                        pendingApkName = apkName;
                        pendingAtMs = System.currentTimeMillis();
                        if (!target.isFinishing()
                                && !target.isDestroyed()) {
                            schedulePendingRetry(target, 0);
                        }
                        reportManual(target, manual,
                                tr(target, "Pembaruan tersedia")
                                        + " v" + latest);
                        return;
                    }
                    clearPendingUpdate();
                    ManualCallback cb2 = manualCallback;
                    manualCallback = null;
                    if (cb2 != null) cb2.onFinished();
                    showUpdateDialog(target, current, latest, notes,
                            apkUrl, apkName);
                });
            } catch (Throwable t) {
                clearAwaiting(gen);
                reportManual(activity, manual,
                        tr(activity, "Cek pembaruan gagal"));
            } finally {
                if (conn != null) conn.disconnect();
                inFlight = false;
            }
        }, "wavebeat-updater").start();
    }


    /** Changelog asli Release tag ini dari atom GitHub. */
    private static String fetchReleaseNotes(String tag) {
        HttpURLConnection conn = null;
        try {
            conn = open(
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
        } finally {
            if (conn != null) conn.disconnect();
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
        boolean dark = NativeData.isDark(activity);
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
        // Label unduhan di kiri, persentase di pinggir
        // kanan bawah bar progress (mock Denny 2026-12-30).
        LinearLayout progressRow = new LinearLayout(activity);
        progressRow.setOrientation(LinearLayout.HORIZONTAL);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView progressLabel = Ui.text(activity,
                tr(activity, "Siap diunduh") + " 🎧", 13, false, pal.muted);
        progressLabel.setSingleLine(true);
        progressLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        progressRow.addView(progressLabel,
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView percentLabel = Ui.text(activity, "", 13, false, pal.muted);
        percentLabel.setGravity(Gravity.END);
        percentLabel.setSingleLine(true);
        LinearLayout.LayoutParams pctLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pctLp.leftMargin = Ui.dp(activity, 12);
        progressRow.addView(percentLabel, pctLp);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = Ui.dp(activity, 8);
        card.addView(progressRow, plp);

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
                downloadCancelled = true;
                DOWNLOAD_GEN.incrementAndGet();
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
                DOWNLOAD_GEN.incrementAndGet();
                HttpURLConnection c = downloadConn;
                if (c != null) c.disconnect();
            }
        });
        update.setOnClickListener(v -> {
            File cached = pendingApkFile(activity, apkName);
            if (cached != null && cached.isFile()) {
                update.setEnabled(false);
                new Thread(() -> {
                    boolean ok = validateApk(activity, cached, latest);
                    activity.runOnUiThread(() -> {
                        if (ok) {
                            savePending(activity, latest, cached);
                            dialog.dismiss();
                            install(activity, cached);
                        } else {
                            cached.delete();
                            update.setEnabled(true);
                            update.performClick();
                        }
                    });
                }, "wavebeat-validate").start();
                return;
            }
            downloading[0] = true;
            downloadCancelled = false;
            DOWNLOAD_GEN.incrementAndGet();
            update.setEnabled(false);
            update.setAlpha(0.6f);
            later.setText(tr(activity, "Batal"));
            dialog.setCancelable(true);
            progressLabel.setText(tr(activity, "Mengunduh update…"));
            percentLabel.setText("0%");
            downloadAndInstall(activity, apkUrl, apkName, latest,
                    dialog, bar, progressLabel, percentLabel);
        });
        dialog.setOnDismissListener(d -> {
            dialogShowing = false;
            dialogActivity = null;
        });
        dialogShowing = true;
        dialogActivity = new java.lang.ref.WeakReference<>(activity);
        try { dialog.show(); } catch (Throwable t) {
            dialogShowing = false; dialogActivity = null;
        }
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
        boolean dark = NativeData.isDark(activity);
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
                                           TextView progressLabel,
                                           TextView percentLabel) {
        final int gen = DOWNLOAD_GEN.get();
        new Thread(() -> {
            File part = null;
            HttpURLConnection conn = null;
            try {
                File dir = new File(activity.getCacheDir(), "updates");
                if (!dir.exists()) dir.mkdirs();
                pruneOldApks(activity);
                File out = new File(dir, apkName);
                // .part unik per generasi (D6): thread lama
                // yang dibatalkan tidak menulis berkas sama.
                // Resume memakai .part generasi sebelumnya
                // yang paling baru untuk versi ini.
                part = new File(dir, apkName + ".part");
                long resumeFrom = part.isFile() ? part.length() : 0;
                if (resumeFrom > 200L * 1024 * 1024) {
                    part.delete(); resumeFrom = 0;
                }
                conn = open(apkUrl);
                if (resumeFrom > 0) conn.setRequestProperty(
                        "Range", "bytes=" + resumeFrom + "-");
                downloadConn = conn;
                int code = conn.getResponseCode();
                if (code != 200 && code != 206) {
                    throw new Exception("http " + code);
                }
                String type = conn.getContentType();
                if (type != null && !type.isEmpty()
                        && !type.contains("octet-stream")
                        && !type.contains("android.package-archive")
                        && !type.contains("application/zip")) {
                    throw new Exception("bad type");
                }
                long total;
                boolean append = false;
                if (code == 206 && resumeFrom > 0) {
                    String cr = conn.getHeaderField("Content-Range");
                    long crTotal = -1;
                    if (cr != null && cr.contains("/")) {
                        try { crTotal = Long.parseLong(
                                cr.substring(cr.lastIndexOf('/') + 1)
                                        .trim()); }
                        catch (Throwable ignored) {}
                    }
                    if (cr == null || !cr.contains(
                            "bytes " + resumeFrom + "-")
                            || crTotal <= resumeFrom) {
                        throw new Exception("bad range");
                    }
                    total = crTotal;
                    append = true;
                } else {
                    total = conn.getContentLengthLong();
                    resumeFrom = 0;
                }
                if (total <= 0 || total > 200L * 1024 * 1024) {
                    throw new Exception("bad length");
                }
                if (dir.getUsableSpace() > 0
                        && dir.getUsableSpace() < total - resumeFrom) {
                    throw new Exception("no space");
                }
                long done = resumeFrom;
                long deadline = System.currentTimeMillis()
                        + 10L * 60 * 1000;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos =
                             new FileOutputStream(part, append)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    int lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        if (downloadCancelled
                                || gen != DOWNLOAD_GEN.get()) {
                            throw new Exception("cancelled");
                        }
                        if (System.currentTimeMillis() > deadline) {
                            throw new Exception("timeout");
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
                                        "Mengunduh update…"));
                                percentLabel.setText(shown + "%");
                            });
                        }
                    }
                    fos.flush();
                    try { fos.getFD().sync(); }
                    catch (Throwable ignored) {}
                } finally {
                    downloadConn = null;
                    if (conn != null) conn.disconnect();
                }
                // Batal sesudah transfer selesai tetap batal
                // (mega3): cek lagi sebelum rename/install.
                if (downloadCancelled || gen != DOWNLOAD_GEN.get()) {
                    throw new Exception("cancelled");
                }
                if (done != total || part.length() != total) {
                    throw new Exception("partial");
                }
                if (out.exists()) out.delete();
                if (!part.renameTo(out)) {
                    throw new Exception("rename");
                }
                part = null;
                if (downloadCancelled || gen != DOWNLOAD_GEN.get()) {
                    return;
                }
                if (!validateApk(activity, out, latest)) {
                    out.delete();
                    clearPending(activity);
                    // Rilis rusak deterministik tidak diunduh
                    // ulang otomatis selamanya (mega).
                    try {
                        activity.getSharedPreferences(
                                SettingsActivity.PREFS,
                                Activity.MODE_PRIVATE).edit()
                                .putString("updaterBadVersion", latest)
                                .apply();
                    } catch (Throwable ignored) {}
                    throw new Exception("invalid apk");
                }
                savePending(activity, latest, out);
                final File apk = out;
                activity.runOnUiThread(() -> {
                    if (downloadCancelled
                            || gen != DOWNLOAD_GEN.get()) return;
                    bar.setProgress(100);
                    progressLabel.setText(tr(activity,
                            "Selesai diunduh, memasang…")
                            + " 🎉");
                    percentLabel.setText("100%");
                    dialog.dismiss();
                    install(activity, apk);
                });
            } catch (Throwable t) {
                // .part dipertahankan untuk resume; hanya
                // batal eksplisit yang membuangnya.
                if (downloadCancelled || gen != DOWNLOAD_GEN.get()) {
                    if (part != null) {
                        try { part.delete(); }
                        catch (Throwable ignored) {}
                    }
                    return;
                }
                String msg = "no space".equals(t.getMessage())
                        ? "Ruang penyimpanan tidak cukup untuk update."
                        : "Coba lagi nanti ya. Periksa koneksi internet kamu.";
                activity.runOnUiThread(() -> {
                    dialog.dismiss();
                    showFrostedAlert(activity,
                            tr(activity, "Update gagal diunduh"),
                            tr(activity, msg),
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
                        } catch (Throwable t) {
                            try {
                                Intent fallback = new Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:"
                                                + activity.getPackageName()));
                                activity.startActivity(fallback);
                            } catch (Throwable t2) {
                                android.widget.Toast.makeText(activity,
                                        tr(activity, "Pengaturan tidak bisa dibuka"),
                                        android.widget.Toast.LENGTH_LONG).show();
                            }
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
            long va = i < pa.length && !pa[i].isEmpty()
                    ? Math.min(999999999L, Long.parseLong(pa[i])) : 0;
            long vb = i < pb.length && !pb[i].isEmpty()
                    ? Math.min(999999999L, Long.parseLong(pb[i])) : 0;
            if (va != vb) return va > vb ? 1 : -1;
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
        HttpURLConnection conn = null;
        try {
            conn = open(url);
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
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
