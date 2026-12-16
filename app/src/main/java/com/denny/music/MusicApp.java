package com.denny.music;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Application entry: installs a lightweight crash recorder so the
 * next launch can show Denny (and us) what actually crashed, instead
 * of guessing without logcat. The crash itself is never swallowed:
 * after recording, the previous handler runs as usual.
 */
public class MusicApp extends Application {

    private static final String PREFS = "crash_log";
    private static final String KEY = "last_crash";

    @Override
    public void onCreate() {
        super.onCreate();
        InnerTube.appContext = getApplicationContext();
        InnerTube.prefetchVisitorData();
        final Thread.UncaughtExceptionHandler previous =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                StringWriter sw = new StringWriter();
                error.printStackTrace(new PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 6000) trace = trace.substring(0, 6000);
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(KEY, System.currentTimeMillis() + "\n"
                                + thread.getName() + "\n" + trace)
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

    /** Short human summary of the last recorded crash, or null. Clears it. */
    public static String consumeLastCrashSummary(Context ctx) {
        try {
            SharedPreferences p = ctx.getSharedPreferences(PREFS, MODE_PRIVATE);
            String raw = p.getString(KEY, null);
            if (raw == null || raw.isEmpty()) return null;
            p.edit().remove(KEY).apply();
            String[] lines = raw.split("\n");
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
}
