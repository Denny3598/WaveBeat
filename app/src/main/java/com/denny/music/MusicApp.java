package com.denny.music;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Application entry: installs a lightweight crash recorder so the
 * next launch can show Denny (and us) what actually crashed, instead
 * of guessing without logcat. The crash itself is never swallowed:
 * after recording, the previous handler runs as usual.
 *
 * The short toast is shown once per crash, but the full record is
 * kept for Pengaturan -> Diagnostik aplikasi until a newer crash
 * replaces it.
 */
public class MusicApp extends Application {

    private static final String PREFS = "crash_log";
    private static final String KEY = "last_crash";
    private static final String KEY_SHOWN = "last_crash_shown_at";

    @Override
    public void onCreate() {
        super.onCreate();
        InnerTube.appContext = getApplicationContext();
        Img.init(this);
        InnerTube.prefetchVisitorData();
        AppleArt.prefetchToken(this);
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter sw = new StringWriter();
                error.printStackTrace(new PrintWriter(sw));
                // Stack trace disimpan utuh (sesudah sanitasi);
                // batas 6000 karakter lama memotongnya diam-diam.
                String trace = sanitize(sw.toString());
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY, System.currentTimeMillis() + "\n"
                                + thread.getName() + "\n" + trace)
                        .remove(KEY_SHOWN)
                        .commit();
            } catch (Throwable ignored) {}
            if (previous != null) {
                previous.uncaughtException(thread, error);
            } else {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    /**
     * Audit v1.20-37: sanitasi diagnostik di sumbernya.
     * Pesan exception bisa memuat fragmen token (mis.
     * PoToken), cookie, header Authorization, query URL
     * bertoken, atau email; semuanya diredaksi sebelum
     * disimpan/ditampilkan/disalin. Nama kelas/metode dan
     * baris stack trace tetap utuh.
     */
    public static String sanitize(String text) {
        if (text == null || text.isEmpty()) return text == null ? "" : text;
        String out = text;
        out = out.replaceAll(
                "(?i)(bearer|sapishash|authorization|cookie|"
                        + "po[_-]?token|access[_-]?token|"
                        + "refresh[_-]?token|id[_-]?token|"
                        + "sapisid|apisid|__secure-[13]papisid|"
                        + "visitor[_-]?data|password|secret)"
                        + "\\s*[:=]?\\s*\\S+",
                "$1=[diredaksi]");
        out = out.replaceAll(
                "(https?://[^\\s?]+)\\?[^\\s]+",
                "$1?[diredaksi]");
        out = out.replaceAll(
                "[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}",
                "[email diredaksi]");
        // Token panjang base64/hex tanpa spasi.
        out = out.replaceAll(
                "[A-Za-z0-9_\\-]{40,}", "[token diredaksi]");
        out = out.replaceAll(
                "eyJ[A-Za-z0-9_\\-]{4,}\\.[A-Za-z0-9_\\-]{4,}"
                        + "(\\.[A-Za-z0-9_\\-]*)?",
                "[token diredaksi]");
        out = out.replaceAll(
                "(?i)(access_token|refresh_token|id_token|token|"
                        + "code|key|sig|signature)=[^\\s&#]+",
                "$1=[diredaksi]");
        out = out.replaceAll(
                "(?i)(SAPISID|APISID|HSID|SSID|SID|LOGIN_INFO)"
                        + "=[^;\\s]+", "$1=[diredaksi]");
        return out;
    }

    /**
     * Short human summary of the last recorded crash, or null.
     * Shown once per crash; the full record stays available in
     * Diagnostik aplikasi.
     */
    public static String consumeLastCrashSummary(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
            String raw = p.getString(KEY, null);
            if (raw == null || raw.isEmpty()) return null;
            String[] lines = sanitize(raw).split("\n");
            String stamp = lines.length > 0 ? lines[0].trim() : "";
            if (stamp.equals(p.getString(KEY_SHOWN, ""))) return null;
            p.edit().putString(KEY_SHOWN, stamp).apply();
            StringBuilder sb = new StringBuilder();
            // lines[0]=time, lines[1]=thread, lines[2]=exception, then frames.
            if (lines.length > 2) sb.append(lines[2].trim());
            for (int i = 3; i < lines.length && sb.length() < 220; i++) {
                String l = lines[i].trim();
                if (l.contains("com.denny.music")) {
                    sb.append("\n").append(l);
                    break;
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Full app diagnostics for Pengaturan -> Diagnostik aplikasi:
     * app/device identity plus the last crash, its likely cause
     * (exception + first WaveBeat frame) and the recorded trace.
     */
    public static String appDiagnostics(Context ctx) {
        return appDiagnostics(ctx, true);
    }

    /** Bentuk ringkas untuk salinan "Semua": identitas,
     *  waktu/thread crash, penyebab, dan frame WaveBeat
     *  pertama. Stack trace lengkap tetap tersedia di
     *  Diagnostik aplikasi terpisah, supaya laporan Semua
     *  tidak terpotong saat ditempel ke chat. */
    public static String appDiagnosticsCompact(Context ctx) {
        return appDiagnostics(ctx, false);
    }

    private static String appDiagnostics(Context ctx,
                                         boolean fullTrace) {
        StringBuilder sb = new StringBuilder();
        sb.append("WaveBeat");
        try {
            PackageInfo info = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            sb.append(" v").append(info.versionName)
                    .append(" (").append(info.versionCode).append(")");
        } catch (Throwable ignored) {}
        sb.append("\nAndroid ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")")
                .append("\nPerangkat: ").append(Build.MANUFACTURER)
                .append(" ").append(Build.MODEL).append("\n\n");
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
            String raw = p.getString(KEY, null);
            if (raw == null || raw.isEmpty()) {
                sb.append("Belum ada crash yang tercatat.");
                return sb.toString();
            }
            String[] lines = sanitize(raw).split("\n", 3);
            long at = 0;
            try { at = Long.parseLong(lines[0].trim()); }
            catch (Throwable ignored) {}
            sb.append("Crash terakhir");
            if (at > 0) {
                SimpleDateFormat fmt = new SimpleDateFormat(
                    "dd MMM yyyy HH:mm:ss z",
                    new Locale(Lang.code(ctx)));
            sb.append(": ").append(fmt.format(new Date(at)));
            }
            if (lines.length > 1 && !lines[1].trim().isEmpty()) {
                sb.append("\nThread: ").append(lines[1].trim());
            }
            String trace = lines.length > 2 ? lines[2] : "";
            String[] traceLines = trace.split("\n");
            String exception = traceLines.length > 0
                    ? traceLines[0].trim() : "";
            String firstAppFrame = "";
            for (String line : traceLines) {
                String l = line.trim();
                if (l.contains("com.denny.music")) {
                    firstAppFrame = l;
                    break;
                }
            }
            sb.append("\n\nPenyebab:\n").append(exception);
            if (!firstAppFrame.isEmpty()) {
                sb.append("\n").append(firstAppFrame);
            }
            if (fullTrace) {
                sb.append("\n\nCatatan lengkap:\n")
                        .append(trace);
            } else {
                sb.append("\nStack trace lengkap ada di "
                        + "Diagnostik aplikasi terpisah.");
            }
            return sb.toString();
        } catch (Throwable t) {
            sb.append("Catatan crash tidak bisa dibaca.");
            return sb.toString();
        }
    }
}
