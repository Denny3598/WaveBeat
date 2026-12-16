package com.denny.music;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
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

    private static final String LATEST_URL =
            "https://api.github.com/repos/Denny3598/WaveBeat/releases/latest";
    private static boolean checkedThisLaunch = false;

    private Updater() {
    }

    public static void checkOnce(Activity activity) {
        if (checkedThisLaunch || activity == null) return;
        checkedThisLaunch = true;
        new Thread(() -> {
            try {
                JSONObject rel = fetchJson(LATEST_URL);
                if (rel == null) return;
                String tag = rel.optString("tag_name", "").trim();
                String latest = tag.startsWith("v") ? tag.substring(1) : tag;
                String current = currentVersion(activity);
                if (latest.isEmpty() || compareVersions(latest, current) <= 0) {
                    return;
                }
                String notes = rel.optString("body", "").trim();
                String apkUrl = null;
                String apkName = "WaveBeat-v" + latest + ".apk";
                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String name = a.optString("name", "");
                        if (name.toLowerCase().endsWith(".apk")) {
                            apkUrl = a.optString("browser_download_url", null);
                            apkName = name;
                            break;
                        }
                    }
                }
                if (apkUrl == null || apkUrl.isEmpty()) return;
                final String fLatest = latest;
                final String fNotes = notes;
                final String fUrl = apkUrl;
                final String fName = apkName;
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing()) return;
                    showUpdateDialog(activity, current, fLatest, fNotes,
                            fUrl, fName);
                });
            } catch (Throwable ignored) {
                // Offline / no release yet: stay silent.
            }
        }, "wavebeat-updater").start();
    }

    private static void showUpdateDialog(Activity activity, String current,
                                         String latest, String notes,
                                         String apkUrl, String apkName) {
        StringBuilder msg = new StringBuilder();
        msg.append("WaveBeat versi ").append(latest)
                .append(" sudah tersedia!\n")
                .append("Versi kamu sekarang: ").append(current).append("\n");
        if (!notes.isEmpty()) {
            String trimmed = notes.length() > 600
                    ? notes.substring(0, 600) + "…" : notes;
            msg.append("\n").append(trimmed).append("\n");
        }
        msg.append("\nUnduh dan pasang sekarang?");
        new AlertDialog.Builder(activity)
                .setTitle("🎵 Ada update WaveBeat!")
                .setMessage(msg.toString())
                .setPositiveButton("Update sekarang",
                        (d, w) -> downloadAndInstall(activity, apkUrl, apkName))
                .setNegativeButton("Nanti saja", null)
                .show();
    }

    private static void downloadAndInstall(Activity activity, String apkUrl,
                                           String apkName) {
        ProgressDialog progress = new ProgressDialog(activity);
        progress.setTitle("Mengunduh update…");
        progress.setMessage("WaveBeat sedang diunduh, tunggu sebentar ya 🎧");
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setMax(100);
        progress.setCancelable(false);
        progress.show();
        new Thread(() -> {
            File out = null;
            try {
                File dir = new File(activity.getCacheDir(), "updates");
                if (!dir.exists()) dir.mkdirs();
                out = new File(dir, apkName);
                HttpURLConnection conn = open(apkUrl);
                int total = conn.getContentLength();
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[64 * 1024];
                    long done = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) (done * 100 / total);
                            activity.runOnUiThread(() -> progress.setProgress(pct));
                        }
                    }
                }
                final File apk = out;
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    install(activity, apk);
                });
            } catch (Throwable t) {
                activity.runOnUiThread(() -> {
                    progress.dismiss();
                    new AlertDialog.Builder(activity)
                            .setTitle("Update gagal diunduh")
                            .setMessage("Coba lagi nanti ya, Denny. "
                                    + "Periksa koneksi internet kamu.")
                            .setPositiveButton("Oke", null)
                            .show();
                });
            }
        }, "wavebeat-download").start();
    }

    private static void install(Activity activity, File apk) {
        // Android 8+: the app needs the user's one-time permission
        // to install packages before the installer will open.
        if (Build.VERSION.SDK_INT >= 26
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(activity)
                    .setTitle("Izinkan pasang update")
                    .setMessage("Sekali saja ya: izinkan WaveBeat memasang "
                            + "update, lalu kembali ke sini dan ketuk "
                            + "\"Update sekarang\" lagi.")
                    .setPositiveButton("Buka pengaturan", (d, w) -> {
                        try {
                            Intent i = new Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName()));
                            activity.startActivity(i);
                        } catch (Throwable ignored) {
                        }
                    })
                    .setNegativeButton("Nanti saja", null)
                    .show();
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
            new AlertDialog.Builder(activity)
                    .setTitle("Installer tidak bisa dibuka")
                    .setMessage("File update sudah terunduh, tapi installer "
                            + "tidak bisa dibuka. Coba lagi nanti ya.")
                    .setPositiveButton("Oke", null)
                    .show();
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
