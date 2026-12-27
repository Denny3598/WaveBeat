package com.denny.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaPlayer;
import android.media.audiofx.Equalizer;

/**
 * Subset B (lokal, tanpa rilis): crossfade + equalizer +
 * mode offline + batas cache. Semua pengaturan disimpan di
 * SharedPreferences yang sama dengan Pengaturan
 * ({@link SettingsActivity#PREFS} = "wavebeat_settings")
 * supaya permukaan lain (Beranda/Perpus/pemutar, agen lain)
 * bisa membaca kunci yang sama tanpa dependensi baru:
 *
 *   "crossfadeSec"  int     0 = mati (default), selain itu
 *                           durasi fade-out/fade-in detik.
 *   "eqEnabled"     boolean default false.
 *   "eqPreset"      String  nama preset AudioFx.PRESET_NAMES
 *                           atau "custom" (default "flat").
 *   "eqBands"       String  5 level band millibel dipisah
 *                           koma, mis. "600,400,0,-100,-200"
 *                           (default semua 0). Di-clamp ke
 *                           rentang band perangkat saat dipakai.
 *   "offlineMode"   boolean default false. TRUE = hanya lagu
 *                           unduhan yang boleh diputar/ditampilkan;
 *                           permukaan daftar lain WAJIB membaca
 *                           kunci ini (atau isOfflineMode()) dan
 *                           menyembunyikan/menonaktifkan konten
 *                           jaringan. Di subset ini ditegakkan di
 *                           daftar Unduhan offline + Downloads
 *                           menolak unduhan baru saat aktif.
 *   "cacheLimitMb"  int     0 = otomatis (default, perilaku
 *                           lama: 12 lagu cache terbaru),
 *                           selain itu batas byte cache lagu
 *                           (cacheDir/hls file *_v4.*) dalam MB;
 *                           ditegakkan Downloads.trimSongCache().
 *
 * Equalizer memakai android.media.audiofx.Equalizer pada
 * audio session MediaPlayer yang sedang hidup (bukan sesi
 * global 0), jadi jalur stream/route terkunci tidak diubah
 * sama sekali -- hanya efek audio yang ditempel ke sesi.
 * Pembuatan efek bisa gagal di sebagian perangkat (efek
 * tidak tersedia / izin MODIFY_AUDIO_SETTINGS belum ada di
 * manifest): kegagalan ditangkap, status dicatat di
 * lastStatus(), dan pengaturan tetap tersimpan untuk
 * dicoba lagi pada pemutaran berikutnya. Tidak pernah
 * melempar ke pemanggil.
 */
public final class AudioFx {

    public static final String KEY_CROSSFADE_SEC = "crossfadeSec";
    public static final String KEY_EQ_ENABLED = "eqEnabled";
    public static final String KEY_EQ_PRESET = "eqPreset";
    public static final String KEY_EQ_BANDS = "eqBands";
    public static final String KEY_OFFLINE_MODE = "offlineMode";
    public static final String KEY_CACHE_LIMIT_MB = "cacheLimitMb";

    public static final int BAND_COUNT = 5;
    /** Batas slider UI (millibel); perangkat bisa lebih sempit. */
    public static final int BAND_MIN_MB = -1500;
    public static final int BAND_MAX_MB = 1500;

    public static final String PRESET_CUSTOM = "custom";
    public static final String[] PRESET_KEYS = {
            "flat", "bass", "treble", "vocal", "pop", "rock",
            "jazz", "electronic"};
    public static final String[] PRESET_NAMES = {
            "Flat", "Bass", "Treble", "Vokal", "Pop", "Rock",
            "Jazz", "Elektronik"};
    /** Level preset per band (millibel), urutan rendah->tinggi. */
    public static final int[][] PRESET_BANDS = {
            {0, 0, 0, 0, 0},              // Flat
            {600, 400, 0, -100, -200},    // Bass
            {-200, -100, 0, 400, 600},    // Treble
            {-200, 100, 500, 400, 0},     // Vokal
            {-100, 200, 400, 200, -100},  // Pop
            {500, 300, -100, 200, 500},   // Rock
            {400, 200, 0, 200, 400},      // Jazz
            {600, 300, 0, 300, 600},      // Elektronik
    };
    /** Label frekuensi cadangan bila sesi EQ belum ada. */
    public static final String[] DEFAULT_FREQ_LABELS = {
            "60 Hz", "230 Hz", "910 Hz", "3,6 kHz", "14 kHz"};

    private AudioFx() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(
                SettingsActivity.PREFS, Context.MODE_PRIVATE);
    }

    // ---- crossfade -----------------------------------------------------------

    /** Durasi crossfade pilihan pengguna, detik (0 = mati). */
    public static int crossfadeSec(Context ctx) {
        try {
            int s = prefs(ctx).getInt(KEY_CROSSFADE_SEC, 0);
            return Math.max(0, Math.min(12, s));
        } catch (Throwable t) {
            return 0;
        }
    }

    public static int crossfadeMs(Context ctx) {
        return crossfadeSec(ctx) * 1000;
    }

    // ---- mode offline / batas cache -----------------------------------------

    /** TRUE = hanya lagu unduhan (lihat kontrak kunci di atas). */
    public static boolean isOfflineMode(Context ctx) {
        try {
            return ctx != null
                    && prefs(ctx).getBoolean(KEY_OFFLINE_MODE, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Batas cache lagu dalam MB; 0 = otomatis (12 lagu). */
    public static int cacheLimitMb(Context ctx) {
        try {
            return Math.max(0,
                    prefs(ctx).getInt(KEY_CACHE_LIMIT_MB, 0));
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Batas cache lagu dalam byte; 0 = otomatis. */
    public static long cacheLimitBytes(Context ctx) {
        return cacheLimitMb(ctx) * 1024L * 1024L;
    }

    // ---- equalizer: pengaturan ----------------------------------------------

    public static boolean eqEnabled(Context ctx) {
        try {
            return prefs(ctx).getBoolean(KEY_EQ_ENABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static String eqPreset(Context ctx) {
        try {
            String s = prefs(ctx).getString(KEY_EQ_PRESET, "flat");
            return s == null || s.isEmpty() ? "flat" : s;
        } catch (Throwable t) {
            return "flat";
        }
    }

    /** Nama preset untuk ditampilkan ("Kustom" bila manual). */
    public static String eqPresetLabel(Context ctx) {
        String key = eqPreset(ctx);
        for (int i = 0; i < PRESET_KEYS.length; i++) {
            if (PRESET_KEYS[i].equals(key)) return PRESET_NAMES[i];
        }
        return "Kustom";
    }

    /** 5 level band tersimpan (millibel), selalu panjang 5. */
    public static int[] eqBands(Context ctx) {
        int[] out = new int[BAND_COUNT];
        try {
            String raw = prefs(ctx).getString(KEY_EQ_BANDS, "");
            if (raw != null && !raw.isEmpty()) {
                String[] parts = raw.split(",");
                for (int i = 0; i < BAND_COUNT
                        && i < parts.length; i++) {
                    out[i] = clampBand(
                            Integer.parseInt(parts[i].trim()));
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    public static void saveEq(Context ctx, boolean enabled,
                              String preset, int[] bands) {
        try {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < BAND_COUNT; i++) {
                if (i > 0) sb.append(',');
                sb.append(bands != null && i < bands.length
                        ? clampBand(bands[i]) : 0);
            }
            prefs(ctx).edit()
                    .putBoolean(KEY_EQ_ENABLED, enabled)
                    .putString(KEY_EQ_PRESET,
                            preset == null ? PRESET_CUSTOM : preset)
                    .putString(KEY_EQ_BANDS, sb.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    public static int clampBand(int millibels) {
        return Math.max(BAND_MIN_MB,
                Math.min(BAND_MAX_MB, millibels));
    }

    /** Indeks preset dari kuncinya, atau -1 (kustom/tidak dikenal). */
    public static int presetIndex(String key) {
        if (key != null) {
            for (int i = 0; i < PRESET_KEYS.length; i++) {
                if (PRESET_KEYS[i].equals(key)) return i;
            }
        }
        return -1;
    }

    // ---- equalizer: efek hidup pada sesi pemutar -----------------------------

    private static Equalizer equalizer;
    private static int equalizerSession = -1;
    private static volatile String lastStatus = "belum dicoba";

    /** Status percobaan terakhir: "ok" / alasan gagal singkat. */
    public static String lastStatus() {
        return lastStatus;
    }

    public static synchronized boolean isAttached() {
        return equalizer != null;
    }

    /**
     * Tempel/segarkan Equalizer pada sesi MediaPlayer ini dan
     * terapkan pengaturan tersimpan. Idempoten untuk sesi yang
     * sama (dipanggil ulang saat slider/preset/toggle berubah
     * dan saat onPrepared). Return true bila efek hidup.
     */
    public static synchronized boolean attach(Context ctx,
                                              MediaPlayer mp) {
        if (ctx == null || mp == null) {
            lastStatus = "tidak ada pemutar aktif";
            return false;
        }
        final int sessionId;
        try {
            sessionId = mp.getAudioSessionId();
        } catch (Throwable t) {
            lastStatus = "sesi audio tidak tersedia";
            return false;
        }
        return attachSession(ctx, sessionId);
    }

    public static synchronized boolean attachSession(Context ctx,
                                                     int sessionId) {
        if (ctx == null || sessionId <= 0) {
            lastStatus = "sesi audio tidak tersedia";
            return false;
        }
        if (equalizer == null || equalizerSession != sessionId) {
            releaseLocked();
            try {
                equalizer = new Equalizer(0, sessionId);
                equalizerSession = sessionId;
            } catch (Throwable t) {
                equalizer = null;
                equalizerSession = -1;
                lastStatus = "equalizer tidak tersedia di "
                        + "perangkat ini";
                return false;
            }
        }
        try {
            applyLocked(ctx);
            lastStatus = "ok";
            return true;
        } catch (Throwable t) {
            lastStatus = "equalizer gagal diterapkan";
            return false;
        }
    }

    private static void applyLocked(Context ctx) {
        if (equalizer == null) return;
        int[] bands = eqBands(ctx);
        short[] range = equalizer.getBandLevelRange();
        int lo = range != null && range.length > 0
                ? range[0] : BAND_MIN_MB;
        int hi = range != null && range.length > 1
                ? range[1] : BAND_MAX_MB;
        int n = Math.min(BAND_COUNT,
                (int) equalizer.getNumberOfBands());
        for (int i = 0; i < n; i++) {
            int level = Math.max(lo, Math.min(hi, bands[i]));
            equalizer.setBandLevel((short) i, (short) level);
        }
        equalizer.setEnabled(eqEnabled(ctx));
    }

    /** Lepas efek (pemutar dilepas/diganti). Aman dipanggil kapan saja. */
    public static synchronized void release() {
        releaseLocked();
    }

    private static void releaseLocked() {
        if (equalizer != null) {
            try { equalizer.setEnabled(false); } catch (Throwable ignored) {}
            try { equalizer.release(); } catch (Throwable ignored) {}
            equalizer = null;
        }
        equalizerSession = -1;
    }

    /**
     * Label frekuensi tengah 5 band: dari perangkat bila efek
     * sedang hidup, selain itu label cadangan standar.
     */
    public static synchronized String[] freqLabels() {
        String[] out = DEFAULT_FREQ_LABELS.clone();
        if (equalizer == null) return out;
        try {
            int n = Math.min(BAND_COUNT,
                    (int) equalizer.getNumberOfBands());
            for (int i = 0; i < n; i++) {
                int hz = equalizer.getCenterFreq((short) i) / 1000;
                if (hz <= 0) continue;
                out[i] = hz >= 1000
                        ? trimKhz(hz / 1000f) + " kHz"
                        : hz + " Hz";
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String trimKhz(float khz) {
        String s = String.format(java.util.Locale.US, "%.1f", khz);
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s.replace('.', ',');
    }

    // ---- matematika murni (slider vertikal, bisa diuji) ----------------------

    /** Fraksi 0..1 dari bawah slider -> level millibel. */
    public static int levelFromFraction(float fraction) {
        float f = Math.max(0f, Math.min(1f, fraction));
        int level = Math.round(BAND_MIN_MB
                + f * (BAND_MAX_MB - BAND_MIN_MB));
        // Langkah 50 millibel (0,5 dB) supaya terasa rapi.
        return clampBand(Math.round(level / 50f) * 50);
    }

    /** Level millibel -> fraksi 0..1 dari bawah slider. */
    public static float fractionFromLevel(int millibels) {
        int level = clampBand(millibels);
        return (level - BAND_MIN_MB)
                / (float) (BAND_MAX_MB - BAND_MIN_MB);
    }

    /** "+6 dB" / "0 dB" / "-1,5 dB" dari millibel. */
    public static String dbLabel(int millibels) {
        float db = clampBand(millibels) / 100f;
        String num = db == Math.round(db)
                ? String.valueOf(Math.round(db))
                : String.format(java.util.Locale.US, "%.1f", db)
                        .replace('.', ',');
        return (db > 0 ? "+" : "") + num + " dB";
    }
}
