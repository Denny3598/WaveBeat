package com.denny.music;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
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
    private static volatile long lastCheckMs = 0;
    private static volatile boolean dialogShowing = false;
    private static volatile String dismissedVersion = "";

    private Updater() {
    }

    public static void checkOnce(Activity activity) {
        if (checkedThisLaunch || activity == null) return;
        checkedThisLaunch = true;
        check(activity);
    }

    /**
     * v1.1.9: re-check whenever the app returns to foreground,
     * even if a queue/song still exists (Denny: dialog only
     * appeared after the queue was cleared, because the process
     * stayed alive and checkOnce never ran again). Throttled;
     * a version dismissed with "Nanti saja" is not reshown in
     * this process.
     */
    public static void checkOnResume(Activity activity) {
        if (activity == null || dialogShowing) return;
        if (System.currentTimeMillis() - lastCheckMs < 60_000) return;
        check(activity);
    }

    private static void check(Activity activity) {
        lastCheckMs = System.currentTimeMillis();
        new Thread(() -> {
            try {
                JSONObject rel = fetchJson(LATEST_URL);
                if (rel == null) return;
                String tag = rel.optString("tag_name", "").trim();
                String latest = tag.startsWith("v") ? tag.substring(1) : tag;
                String current = currentVersion(activity);
                if (latest.isEmpty() || compareVersions(latest, current) <= 0
                        || latest.equals(dismissedVersion)) {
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
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(dark ? 0xF21C1C1E : 0xF7FFFFFF);
        cardBg.setCornerRadius(Ui.dp(activity, 32));
        cardBg.setStroke(Math.max(1, Ui.dp(activity, 1)), pal.line);
        card.setBackground(cardBg);

        // Title: WaveBeat, with the brand gradient on the text.
        TextView title = Ui.text(activity, "🎵 WaveBeat", 26, true, pal.text);
        title.setGravity(Gravity.CENTER);
        card.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        // Version right below the title.
        TextView version = Ui.text(activity,
                "Versi " + latest + " sudah tersedia  •  versi kamu " + current,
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
                "Siap diunduh 🎧", 13, false, pal.muted);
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
        TextView logTitle = Ui.text(activity, "Yang baru", 15, true, pal.text);
        LinearLayout.LayoutParams ltlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        ltlp.topMargin = Ui.dp(activity, 14);
        card.addView(logTitle, ltlp);
        String log = notes == null || notes.trim().isEmpty()
                ? "Perbaikan dan peningkatan untuk WaveBeat."
                : notes.trim();
        TextView logText = Ui.text(activity, log, 14, false, pal.muted);
        logText.setLineSpacing(0, 1.25f);
        ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.addView(logText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(activity, 6);
        scroll.setLayoutParams(slp);
        // Cap the changelog height; longer notes scroll inside.
        scroll.post(() -> {
            int max = Ui.dp(activity, 180);
            if (scroll.getHeight() > max) {
                scroll.getLayoutParams().height = max;
                scroll.requestLayout();
            }
        });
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
        TextView later = pillButton(activity, "Nanti saja", pal.text,
                Ui.rounded(pal.surface2, Ui.dp(activity, 999)));
        TextView update = pillButton(activity, "Update sekarang", Color.WHITE,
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
            int w = (int) (activity.getResources().getDisplayMetrics().widthPixels
                    * 0.88f);
            win.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        later.setOnClickListener(v -> { dismissedVersion = latest; dialog.dismiss(); });
        update.setOnClickListener(v -> {
            update.setEnabled(false);
            later.setEnabled(false);
            update.setAlpha(0.6f);
            later.setAlpha(0.6f);
            dialog.setCancelable(false);
            progressLabel.setText("Mengunduh update… 0%");
            downloadAndInstall(activity, apkUrl, apkName, dialog, bar,
                    progressLabel);
        });
        dialog.setOnDismissListener(d -> dialogShowing = false);
        dialogShowing = true;
        dialog.show();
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

    private static void downloadAndInstall(Activity activity, String apkUrl,
                                           String apkName, Dialog dialog,
                                           ProgressBar bar,
                                           TextView progressLabel) {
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
                    int lastPct = -1;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) (done * 100 / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                activity.runOnUiThread(() -> {
                                    bar.setProgress(pct);
                                    progressLabel.setText(
                                            "Mengunduh update… " + pct + "%");
                                });
                            }
                        }
                    }
                }
                final File apk = out;
                activity.runOnUiThread(() -> {
                    bar.setProgress(100);
                    progressLabel.setText("Selesai diunduh, memasang… 🎉");
                    dialog.dismiss();
                    install(activity, apk);
                });
            } catch (Throwable t) {
                activity.runOnUiThread(() -> {
                    dialog.dismiss();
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
