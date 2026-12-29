package com.denny.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.media.audiofx.BassBoost;
import android.media.audiofx.EnvironmentalReverb;
import android.media.audiofx.Equalizer;
import android.media.audiofx.LoudnessEnhancer;
import android.media.audiofx.Virtualizer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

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
    /** Hemat data: di data seluler streaming lebih ringan
     *  (lihat PlayerService), Wi-Fi normal. */
    public static final String KEY_DATA_SAVER = "dataSaver";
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

    /** Hemat data aktif di Pengaturan? */
    public static boolean isDataSaver(Context ctx) {
        try {
            return ctx != null
                    && prefs(ctx).getBoolean(KEY_DATA_SAVER, false);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Hemat data DAN sedang di data seluler (bukan Wi-Fi):
     *  hanya keadaan ini yang meringankan streaming/prefetch.
     *  Di Wi-Fi perilaku persis seperti hemat data mati. */
    public static boolean dataSaverOnMobile(Context ctx) {
        return isDataSaver(ctx) && Downloads.onMobileData(ctx);
    }

    /** Batas cache lagu dalam MB; 0 = otomatis (12 lagu). */
    public static int cacheLimitMb(Context ctx) {
        try {
            return Math.max(0, Math.min(10240,
                    prefs(ctx).getInt(KEY_CACHE_LIMIT_MB, 0)));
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
            if (raw != null && !raw.isEmpty()
                    && raw.length() <= 200) {
                String[] parts = raw.split(",");
                for (int i = 0; i < BAND_COUNT
                        && i < parts.length; i++) {
                    try {
                        out[i] = clampBand(Integer.parseInt(
                                parts[i].trim()));
                    } catch (Throwable ignored) {
                        out[i] = 0;
                    }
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
    private static int eqFailedSession = -1;
    private static final java.util.Set<String> failedEffects =
            new java.util.HashSet<>();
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
        if (sessionId <= 0) {
            // Jangan tinggalkan fxPlayer basi menunjuk
            // pemutar yang sesinya ditolak (mega3 perluasan).
            lastStatus = "sesi audio tidak tersedia";
            return false;
        }
        fxPlayer = mp;
        fxContext = ctx.getApplicationContext();
        return attachSession(ctx, sessionId);
    }

    public static synchronized boolean attachSession(Context ctx,
                                                     int sessionId) {
        if (ctx == null || sessionId <= 0) {
            lastStatus = "sesi audio tidak tersedia";
            return false;
        }
        migrateLegacyFxLocked(ctx);
        if (equalizer == null && eqFailedSession == sessionId) {
            // EQ memang tidak ada di sesi ini: jangan
            // bongkar-bangun efek lain tiap attach/resume
            // (mega4#9), cukup terapkan section lain.
            lastStatus = "equalizer tidak tersedia di "
                    + "perangkat ini";
            try { applyAllLocked(ctx, sessionId); }
            catch (Throwable ignored) {}
            return false;
        }
        if (equalizer == null || equalizerSession != sessionId) {
            releaseLocked();
            try {
                equalizer = new Equalizer(0, sessionId);
                equalizerSession = sessionId;
                eqFailedSession = -1;
                failedEffects.remove("equalizer");
            } catch (Throwable t) {
                equalizer = null;
                equalizerSession = sessionId;
                eqFailedSession = sessionId;
                failedEffects.add("equalizer");
                lastStatus = "equalizer tidak tersedia di "
                        + "perangkat ini";
                try { applyAllLocked(ctx, sessionId); }
                catch (Throwable ignored) {}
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
        if (equalizer != null) {
            // 9 band UI dipetakan (interpolasi log-frekuensi)
            // ke band perangkat, berapa pun jumlahnya.
            int[] bands9 = eq9Bands(ctx);
            short[] range = equalizer.getBandLevelRange();
            int lo = range != null && range.length > 0
                    ? range[0] : BAND_MIN_MB;
            int hi = range != null && range.length > 1
                    ? range[1] : BAND_MAX_MB;
            int n = (int) equalizer.getNumberOfBands();
            for (int i = 0; i < n; i++) {
              try {
                int hz = equalizer.getCenterFreq((short) i) / 1000;
                int level;
                if (hz <= BAND9_HZ[0]) {
                    level = bands9[0];
                } else if (hz >= BAND9_HZ[BAND9_COUNT - 1]) {
                    level = bands9[BAND9_COUNT - 1];
                } else {
                    int j = 0;
                    while (j < BAND9_COUNT - 2
                            && BAND9_HZ[j + 1] < hz) j++;
                    double f = (Math.log(hz) - Math.log(BAND9_HZ[j]))
                            / (Math.log(BAND9_HZ[j + 1])
                                    - Math.log(BAND9_HZ[j]));
                    level = (int) Math.round(bands9[j]
                            + (bands9[j + 1] - bands9[j]) * f);
                }
                level = Math.max(lo, Math.min(hi, level));
                equalizer.setBandLevel((short) i, (short) level);
              } catch (Throwable ignored) {
                // Satu band gagal tidak membatalkan
                // band/section lain (F63).
              }
            }
            try {
                equalizer.setEnabled(eqEnabled(ctx));
            } catch (Throwable ignored) {}
        }
        applyAllLocked(ctx, equalizerSession);
    }

    /** Lepas efek (pemutar dilepas/diganti). Aman dipanggil kapan saja. */
    public static synchronized void release() {
        releaseLocked();
        eqFailedSession = -1;
        fxPlayer = null;
    }

    private static void releaseLocked() {
        if (equalizer != null) {
            try { equalizer.setEnabled(false); } catch (Throwable ignored) {}
            try { equalizer.release(); } catch (Throwable ignored) {}
            equalizer = null;
        }
        equalizerSession = -1;
        releaseFxLockedKeepPlayer();
    }

    private static void releaseFxLockedKeepPlayer() {
        MediaPlayer keep = fxPlayer;
        releaseFxLocked();
        fxPlayer = keep;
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


    // ---- equalizer 9-band + section bawah (Denny, 2026-12-28) ---------------
    // Halaman Equalizer seperti foto/mock Denny: EQ 9-band,
    // Efek suara, Tempo & nada, Peningkat stereo, Reverb,
    // Audio 8D. Master = eqEnabled: mati -> semua buram dan
    // efeknya mati, HANYA Tempo & nada yang tetap aktif.
    // Efek ditempel ke sesi MediaPlayer yang sama seperti EQ
    // lama; jalur stream/route terkunci tidak diubah.

    public static final int BAND9_COUNT = 9;
    public static final String[] BAND9_LABELS = {
            "63", "125", "250", "500", "1K", "2K", "4K", "8K", "16K"};
    public static final int[] BAND9_HZ = {
            63, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    public static final String[] PRESET9_KEYS = {
            "balanced", "bassboost", "smooth", "dynamic",
            "trebleboost", "custom"};
    public static final String[] PRESET9_NAMES = {
            "Seimbang", "Bass boost", "Halus", "Dinamis",
            "Treble boost", "Kustom"};
    public static final int[][] PRESET9_BANDS = {
            {0, 0, 0, 0, 0, 0, 0, 0, 0},
            {700, 600, 400, 200, 0, 0, 0, 0, 0},
            {200, 150, 100, 0, -100, -100, 0, 100, 150},
            {500, 350, 150, -100, -200, -100, 150, 350, 500},
            {0, 0, 0, 0, 0, 200, 400, 600, 700},
            {0, 0, 0, 0, 0, 0, 0, 0, 0},
    };

    public static boolean fxBool(Context ctx, String key, boolean def) {
        try { return prefs(ctx).getBoolean(key, def); }
        catch (Throwable t) { return def; }
    }

    public static int fxInt(Context ctx, String key, int def) {
        try { return prefs(ctx).getInt(key, def); }
        catch (Throwable t) { return def; }
    }

    /** 9 level band UI; migrasi dari 5 band lama bila belum ada. */
    public static int[] eq9Bands(Context ctx) {
        int[] out = new int[BAND9_COUNT];
        try {
            String raw = prefs(ctx).getString("eq9Bands", "");
            if (raw != null && !raw.isEmpty()
                    && raw.length() <= 200) {
                String[] parts = raw.split(",");
                for (int i = 0; i < BAND9_COUNT
                        && i < parts.length; i++) {
                    try {
                        out[i] = clampBand(Integer.parseInt(
                                parts[i].trim()));
                    } catch (Throwable ignored) {
                        out[i] = 0;
                    }
                }
                return out;
            }
        } catch (Throwable ignored) {}
        int[] old = eqBands(ctx);
        for (int i = 0; i < BAND9_COUNT; i++) {
            float pos = i * (BAND_COUNT - 1f) / (BAND9_COUNT - 1f);
            int lo = (int) Math.floor(pos);
            int hi = Math.min(BAND_COUNT - 1, lo + 1);
            out[i] = Math.round(old[lo]
                    + (old[hi] - old[lo]) * (pos - lo));
        }
        return out;
    }

    public static String eq9Preset(Context ctx) {
        String key = null;
        try { key = prefs(ctx).getString("eq9Preset", null); }
        catch (Throwable ignored) {}
        if (key != null) {
            for (String k : PRESET9_KEYS) if (k.equals(key)) return k;
        }
        String old = eqPreset(ctx);
        if ("flat".equals(old)) return "balanced";
        if ("bass".equals(old)) return "bassboost";
        if ("treble".equals(old)) return "trebleboost";
        return "custom";
    }

    public static String eq9PresetLabel(Context ctx) {
        String key = eq9Preset(ctx);
        for (int i = 0; i < PRESET9_KEYS.length; i++) {
            if (PRESET9_KEYS[i].equals(key)) return PRESET9_NAMES[i];
        }
        return "Kustom";
    }

    public static void saveEq9(Context ctx, boolean enabled,
                               String preset, int[] bands) {
        try {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < BAND9_COUNT; i++) {
                if (i > 0) sb.append(',');
                sb.append(bands != null && i < bands.length
                        ? clampBand(bands[i]) : 0);
            }
            prefs(ctx).edit()
                    .putBoolean(KEY_EQ_ENABLED, enabled)
                    .putString("eq9Preset",
                            preset == null ? "custom" : preset)
                    .putString("eq9Bands", sb.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    // Efek hidup tambahan pada sesi yang sama.
    private static BassBoost bassBoost;
    private static Virtualizer virtualizer;
    private static LoudnessEnhancer loudness;
    private static EnvironmentalReverb reverb;
    private static MediaPlayer fxPlayer;
    private static Context fxContext;
    // P7: gain gabungan. PlayerService memiliki volume dasar
    // (crossfade/duck), AudioFx memiliki gain per kanal
    // (pan 8D + pelemahan sisi tunda Offset). Volume akhir
    // SELALU dasar x kanal; tidak ada yang menimpa yang lain.
    private static float baseVolume = 1f;
    private static float gainLeft = 1f;
    private static float gainRight = 1f;

    /** Volume dasar dari PlayerService (crossfade/duck). */
    public static synchronized void setBaseVolume(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return;
        baseVolume = Math.max(0f, Math.min(1f, v));
        applyChannelGainsLocked();
    }

    public static synchronized float baseVolume() {
        return baseVolume;
    }

    private static void applyChannelGainsLocked() {
        if (fxPlayer == null
                || Float.isNaN(baseVolume)
                || Float.isNaN(gainLeft)
                || Float.isNaN(gainRight)) return;
        try {
            fxPlayer.setVolume(
                    Math.max(0f, Math.min(1f, baseVolume * gainLeft)),
                    Math.max(0f, Math.min(1f,
                            baseVolume * gainRight)));
        } catch (Throwable ignored) {}
    }
    private static final Handler fxHandler =
            new Handler(Looper.getMainLooper());
    private static boolean panRunning = false;
    private static double panPhase = 0;
    private static long panLastMs = 0;
    private static int panGeneration = 0;
    private static Runnable panRunnable;

    private static <T extends android.media.audiofx.AudioEffect>
            T makeEffect(String name,
                    java.util.concurrent.Callable<T> c) {
        try {
            T e = c.call();
            if (e != null) failedEffects.remove(name);
            return e;
        } catch (Throwable t) {
            failedEffects.add(name);
            return null;
        }
    }

    /** Pengguna EQ 5-band lama (eqEnabled, belum ada
     *  kunci fx/eq9) tidak tiba-tiba mendapat semua
     *  efek ekstrem sesudah upgrade (sapuan7 E1):
     *  section baru ditulis netral sekali. Pengguna
     *  baru yang memilih sendiri di UI tidak disentuh. */
    private static void migrateLegacyFxLocked(Context ctx) {
        try {
            SharedPreferences pr = prefs(ctx);
            if (pr.contains("fxMigratedV121")) return;
            boolean legacy = pr.getBoolean(KEY_EQ_ENABLED, false)
                    && !pr.contains("eq9Bands")
                    && !pr.contains("fxSoundOn")
                    && !pr.contains("fxStereoOn")
                    && !pr.contains("fxReverbOn")
                    && !pr.contains("fx8dOn");
            SharedPreferences.Editor ed = pr.edit()
                    .putBoolean("fxMigratedV121", true);
            if (legacy) {
                ed.putBoolean("fxSoundOn", false)
                        .putBoolean("fxStereoOn", false)
                        .putBoolean("fxReverbOn", false)
                        .putBoolean("fx8dOn", false)
                        .putInt("fxBassBoost", 0)
                        .putInt("fxCrossfeed", 0)
                        .putInt("fxStereoWidth", 0)
                        .putInt("fxStereoOffset", 0)
                        .putBoolean("fxNormalize", false);
            }
            ed.apply();
        } catch (Throwable ignored) {}
    }

    /** Terapkan semua section ke sesi hidup. Dipanggil dari
     *  attachSession (jalur refresh yang sudah ada). */
    private static void applyAllLocked(Context ctx, int sessionId) {
        boolean master = eqEnabled(ctx);
        boolean soundFx = master && fxBool(ctx, "fxSoundOn", true);
        boolean stereo = master && fxBool(ctx, "fxStereoOn", true);
        boolean reverbOn = master && fxBool(ctx, "fxReverbOn", true);

        // Efek hanya dibuat bila section-nya hidup
        // (mega2); yang sudah ada dimatikan bila section
        // mati lewat setEnabled di bawah.
        if (bassBoost == null && soundFx) {
            bassBoost = makeEffect("bassBoost",
                    () -> new BassBoost(0, sessionId));
        }
        if (bassBoost != null) {
            try {
                int pct = Math.max(0, Math.min(100,
                        fxInt(ctx, "fxBassBoost", 100)));
                bassBoost.setStrength((short) (pct * 10));
                bassBoost.setEnabled(soundFx && pct > 0);
            } catch (Throwable ignored) {}
        }
        // Virtualizer HANYA pelebar stereo Android; ia tidak
        // bisa crossfeed (memadukan telinga = menyempitkan,
        // arah berlawanan) dan tidak bisa mono/delay/bass
        // tengah sungguhan. Pemetaan jujur (Audit34):
        //  - lebar 0 -> strength 0, efek mati (netral);
        //  - lebar negatif -> mati (penyempitan sungguhan
        //    tidak ada API sesi; lihat fxSupportStatus);
        //  - crossfeed MENYEMPITKAN lebar efektif (bukan
        //    menaikkan strength), diskala Head shadow
        //    (Hz rendah = lebih halus = lebih sedikit
        //    yang menyilang);
        //  - Bass tetap di tengah menyempitkan lebar efektif
        //    (bass tidak ikut melebar; pendekatan);
        //  - Audio mono mematikan pelebaran (pendekatan
        //    tersempit; campuran L+R sungguhan tidak bisa
        //    lewat setVolume/effect sesi);
        //  - lebar reverb hanya ikut bila jumlah reverb > 0,
        //    diskala jumlahnya (amount 0 = tanpa efek).
        if (virtualizer == null && (stereo || reverbOn)) {
            virtualizer = makeEffect("virtualizer",
                    () -> new Virtualizer(0, sessionId));
        }
        if (virtualizer != null) {
            try {
                int width = stereo ? Math.max(-100, Math.min(100,
                        fxInt(ctx, "fxStereoWidth", 50))) : 0;
                double effWidth = Math.max(0, width);
                if (soundFx) {
                    int crossfeed = Math.max(0, Math.min(100,
                            fxInt(ctx, "fxCrossfeed", 100)));
                    int headHz = Math.max(100, Math.min(2000,
                            fxInt(ctx, "fxHeadShadow", 700)));
                    double headFactor = 0.5
                            + 0.5 * (headHz - 100) / 1900.0;
                    effWidth *= 1.0 - (crossfeed / 100.0)
                            * 0.85 * headFactor;
                    if (fxBool(ctx, "fxMono", false)) {
                        effWidth = 0;
                    }
                }
                if (stereo && fxBool(ctx, "fxBassCentre", true)) {
                    effWidth *= 0.5;
                }
                int strength = (int) Math.round(effWidth * 10);
                if (reverbOn) {
                    int amount = Math.max(0, Math.min(100,
                            fxInt(ctx, "fxReverbAmount", 0)));
                    int revWidth = Math.max(0, Math.min(100,
                            fxInt(ctx, "fxReverbWidth", 100)));
                    if (amount > 0) {
                        strength = Math.max(strength,
                                amount * revWidth / 20);
                    }
                }
                strength = Math.max(0, Math.min(1000, strength));
                virtualizer.setStrength((short) strength);
                virtualizer.setEnabled(strength > 0);
            } catch (Throwable ignored) {}
        }
        // LoudnessEnhancer: volume boost + kompresi +
        // normalisasi (pendekatan gain). ReplayGain tidak
        // diterapkan: stream/unduhan tidak membawa tag
        // kekerasan yang bisa dibaca API sesi Android, jadi
        // statusnya "unsupported" untuk Pengaturan (lihat
        // fxSupportStatus), bukan sukses palsu.
        if (loudness == null && soundFx) {
            loudness = makeEffect("loudness",
                    () -> new LoudnessEnhancer(sessionId));
        }
        if (loudness != null) {
            try {
                int gainMb = 0;
                if (soundFx) {
                    gainMb += Math.max(0, Math.min(100,
                            fxInt(ctx, "fxVolumeBoost", 0))) * 12;
                    gainMb += Math.max(0, Math.min(100,
                            fxInt(ctx, "fxCompression", 0))) * 5;
                    if (fxBool(ctx, "fxNormalize", true)) {
                        gainMb += 300;
                    }
                }
                loudness.setTargetGain(Math.min(2000, gainMb));
                loudness.setEnabled(gainMb > 0);
            } catch (Throwable ignored) {}
        }
        // EnvironmentalReverb asli Android.
        if (reverb == null && reverbOn) {
            reverb = makeEffect("reverb",
                    () -> new EnvironmentalReverb(0, sessionId));
        }
        if (reverb != null) {
            try {
                int amount = Math.max(0, Math.min(100,
                        fxInt(ctx, "fxReverbAmount", 0)));
                int room = Math.max(0, Math.min(100,
                        fxInt(ctx, "fxReverbRoom", 50)));
                int damping = Math.max(0, Math.min(100,
                        fxInt(ctx, "fxReverbDamping", 50)));
                reverb.setRoomLevel((short) (-2000 + room * 15));
                reverb.setRoomHFLevel((short) (-1000
                        - damping * 20));
                reverb.setDecayTime(300 + room * 40);
                reverb.setDecayHFRatio((short) (1000
                        - damping * 8));
                reverb.setDensity((short) (amount * 10));
                reverb.setDiffusion((short) (amount * 10));
                reverb.setReverbLevel((short) (amount == 0
                        ? -9000 : -3000 + amount * 25));
                reverb.setEnabled(reverbOn && amount > 0);
            } catch (Throwable ignored) {}
        }
        applyTempoPitchLocked(ctx);
        updatePanLocked(ctx);
    }

    /** Kecepatan tempo pilihan (1 = normal), untuk
     *  MediaSession/lirik yang jujur mengikuti tempo. */
    public static float currentSpeed(Context ctx) {
        try {
            if (ctx == null
                    || !fxBool(ctx, "fxTempoOn", true)) {
                return 1f;
            }
            return Math.max(50, Math.min(150,
                    fxInt(ctx, "fxTempo", 100))) / 100f;
        } catch (Throwable t) {
            return 1f;
        }
    }

    /** Tempo & nada: tetap aktif walau master equalizer mati
     *  (Denny). PlaybackParams MediaPlayer yang sama. */
    private static void applyTempoPitchLocked(Context ctx) {
        if (fxPlayer == null) return;
        // setPlaybackParams speed>0 saat jeda memulai
        // bunyi sendiri (B1): terapkan hanya selagi
        // benar-benar bunyi; PlayerService attach ulang
        // di onPlaybackStarted sesudah start.
        try {
            if (!fxPlayer.isPlaying()) return;
        } catch (Throwable t) {
            return;
        }
        boolean on = fxBool(ctx, "fxTempoOn", true);
        float speed = on ? currentSpeed(ctx) : 1f;
        int semis = on ? Math.max(-6, Math.min(6,
                fxInt(ctx, "fxPitch", 0))) : 0;
        float pitch = (float) Math.pow(2.0, semis / 12.0);
        // Pitch tak didukung tidak membatalkan tempo
        // (mega PSFX#11): coba gabungan, lalu tempo saja,
        // lalu fallback longgar.
        if (tryPlaybackParams(speed, pitch, true)) return;
        if (pitch != 1f && tryPlaybackParams(speed, 1f, true)) {
            return;
        }
        tryPlaybackParams(speed, pitch, false);
    }

    private static boolean tryPlaybackParams(float speed,
            float pitch, boolean failMode) {
        try {
            PlaybackParams params = new PlaybackParams();
            params.setSpeed(speed);
            params.setPitch(pitch);
            if (failMode) {
                params.setAudioFallbackMode(
                        PlaybackParams
                                .AUDIO_FALLBACK_MODE_FAIL);
            }
            fxPlayer.setPlaybackParams(params);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Gain statis per kanal dari Offset/Tunda sisi kiri:
     *  delay sungguhan per kanal tidak ada API sesi Android,
     *  jadi sisi yang ditunda dilemahkan sedikit (isyarat
     *  level Haas) sebanding offset 0-10 ms. Pendekatan,
     *  dilabeli "approx" di fxSupportStatus. */
    private static float[] offsetGainsLocked(Context ctx) {
        float left = 1f, right = 1f;
        if (eqEnabled(ctx) && fxBool(ctx, "fxStereoOn", true)) {
            int offset = Math.max(0, Math.min(100,
                    fxInt(ctx, "fxStereoOffset", 30)));
            // Switch "Tunda sisi kiri" mati = tidak ada
            // pelemahan sisi mana pun (M3), bukan diam-diam
            // melemahkan sisi kanan.
            if (offset > 0
                    && fxBool(ctx, "fxDelayLeft", false)) {
                left = 1f - 0.35f * (offset / 100f);
            }
        }
        return new float[]{left, right};
    }

    /** Audio 8D: pan kiri-kanan bergerak sesuai pilihan
     *  Orbit/Bounce/Figure-8/Drift, kecepatan & kedalaman
     *  dari pengaturan. Gain pan DIKALIKAN dengan volume
     *  dasar crossfade/duck dan gain Offset (P7), tidak
     *  pernah menimpanya ke 1. */
    private static void updatePanLocked(final Context ctx) {
        fxContext = ctx.getApplicationContext();
        boolean on = eqEnabled(ctx)
                && fxBool(ctx, "fx8dOn", true)
                && fxPlayer != null;
        if (!on) {
            stopPanLocked();
            float[] og = offsetGainsLocked(ctx);
            gainLeft = og[0];
            gainRight = og[1];
            applyChannelGainsLocked();
            return;
        }
        if (panRunning) {
            // Pengaturan berubah selagi ticker jalan: ticker
            // membaca prefs tiap langkah, cukup terapkan
            // gain saat ini dengan dasar terbaru.
            applyChannelGainsLocked();
            return;
        }
        panRunning = true;
        panLastMs = System.currentTimeMillis();
        final int gen = ++panGeneration;
        panRunnable = new Runnable() {
            @Override public void run() {
                // Satu ticker saja: generasi lama gugur
                // (F64 race release/attach).
                if (!panRunning || gen != panGeneration
                        || fxPlayer == null) return;
                boolean playingNow = false;
                try { playingNow = fxPlayer.isPlaying(); }
                catch (Throwable ignored) {}
                if (!playingNow) {
                    // Jeda: fase tidak maju, ticker melambat
                    // (B10), gain tetap seperti terakhir.
                    panLastMs = System.currentTimeMillis();
                    fxHandler.postDelayed(this, 500);
                    return;
                }
                try {
                    Context c = fxContext != null ? fxContext : ctx;
                    if (!eqEnabled(c)
                            || !fxBool(c, "fx8dOn", true)) {
                        stopPanLocked();
                        float[] og = offsetGainsLocked(c);
                        gainLeft = og[0];
                        gainRight = og[1];
                        applyChannelGainsLocked();
                        return;
                    }
                    long now = System.currentTimeMillis();
                    int lapSec = Math.max(4, Math.min(30,
                            fxInt(c, "fx8dSpeed", 13)));
                    panPhase += (now - panLastMs) / 1000.0
                            / lapSec * Math.PI * 2;
                    panLastMs = now;
                    int mode = Math.max(0, Math.min(3,
                            fxInt(c, "fx8dMode", 2)));
                    double pan;
                    switch (mode) {
                        case 0: // Orbit
                            pan = Math.sin(panPhase);
                            break;
                        case 1: // Bounce kiri-kanan
                            pan = Math.sin(panPhase) >= 0
                                    ? Math.min(1, Math.sin(panPhase)
                                            * 1.6)
                                    : Math.max(-1, Math.sin(panPhase)
                                            * 1.6);
                            break;
                        case 3: // Drift mengembara
                            pan = 0.65 * Math.sin(panPhase * 0.7)
                                    + 0.35 * Math.sin(
                                            panPhase * 1.9 + 1.3);
                            break;
                        default: // Figure-8: lintasan menyilang,
                            // beda dari Orbit lingkaran (F62)
                            pan = Math.sin(panPhase)
                                    * (0.55 + 0.45
                                            * Math.cos(panPhase));
                            break;
                    }
                    double depth = Math.max(0, Math.min(100,
                            fxInt(c, "fx8dDepth", 85))) / 100.0;
                    float[] og = offsetGainsLocked(c);
                    gainLeft = og[0] * (float) (1 - depth
                            * Math.max(0, pan));
                    gainRight = og[1] * (float) (1 - depth
                            * Math.max(0, -pan));
                    applyChannelGainsLocked();
                } catch (Throwable ignored) {}
                if (panRunning && gen == panGeneration) {
                    fxHandler.postDelayed(this, 50);
                }
            }
        };
        fxHandler.post(panRunnable);
    }

    private static void stopPanLocked() {
        panRunning = false;
        panGeneration++;
        if (panRunnable != null) {
            fxHandler.removeCallbacks(panRunnable);
            panRunnable = null;
        }
    }

    // ---- status dukungan efek (P6, untuk Pengaturan) -----------------------
    // "ok" = efek Android sungguhan, "approx" = pendekatan
    // terdengar tapi bukan DSP persisnya, "unsupported" =
    // tidak bisa dilakukan API sesi Android untuk sumber ini,
    // "off" = mati/tidak relevan saat ini. Pengaturan WAJIB
    // menampilkan approx/unsupported apa adanya, bukan
    // mengklaim efeknya jalan penuh.

    public static String fxSupportStatus(Context ctx, String key) {
        if (ctx == null || key == null) return "off";
        boolean master = eqEnabled(ctx);
        boolean soundFx = master && fxBool(ctx, "fxSoundOn", true);
        boolean stereo = master && fxBool(ctx, "fxStereoOn", true);
        int width = fxInt(ctx, "fxStereoWidth", 50);
        // Efek yang gagal dibuat di perangkat dilaporkan
        // unsupported, bukan Aktif palsu (F63/H35).
        synchronized (AudioFx.class) {
            if (("fxBassBoost".equals(key)
                            && failedEffects.contains("bassBoost"))
                    || (("fxStereoWidth".equals(key)
                            || "fxCrossfeed".equals(key)
                            || "fxHeadShadow".equals(key)
                            || "fxMono".equals(key)
                            || "fxBassCentre".equals(key))
                            && failedEffects
                                    .contains("virtualizer"))
                    || (("fxVolumeBoost".equals(key)
                            || "fxCompression".equals(key)
                            || "fxNormalize".equals(key))
                            && failedEffects.contains("loudness"))
                    || (key.startsWith("fxReverb")
                            && failedEffects.contains("reverb"))
                    || ("equalizer".equals(key)
                            && failedEffects
                                    .contains("equalizer"))) {
                return "unsupported";
            }
        }
        switch (key) {
            case "fxReplayGain":
                // Tidak ada tag kekerasan di stream/unduhan
                // yang bisa dibaca; normalisasi adalah fitur
                // terpisah, bukan ReplayGain.
                return soundFx && fxBool(ctx, key, false)
                        ? "unsupported" : "off";
            case "fxMono":
                return soundFx && width > 0
                        && fxBool(ctx, key, false)
                        ? "approx" : "off";
            case "fxCrossfeed":
            case "fxHeadShadow":
                return soundFx && width > 0
                        && fxInt(ctx, "fxCrossfeed", 100) > 0
                        ? "approx" : "off";
            case "fxStereoOffset":
            case "fxDelayLeft":
                return stereo
                        && fxBool(ctx, "fxDelayLeft", false)
                        && fxInt(ctx, "fxStereoOffset", 30) > 0
                        ? "approx" : "off";
            case "fxBassCentre":
                return stereo && width > 0
                        && fxBool(ctx, key, true)
                        ? "approx" : "off";
            case "fxReverbWidth":
            case "fxReverbRoom":
            case "fxReverbDamping":
                return master
                        && fxBool(ctx, "fxReverbOn", true)
                        && fxInt(ctx, "fxReverbAmount", 0) > 0
                        ? "ok" : "off";
            case "fxStereoWidth":
                if (!stereo) return "off";
                return fxInt(ctx, key, 50) < 0 ? "approx" : "ok";
            default:
                return master ? "ok" : "off";
        }
    }

    /** Kunci efek aktif yang TIDAK bisa diterapkan sungguhan. */
    public static java.util.List<String> unsupportedFx(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String[] keys = {"fxReplayGain", "fxMono", "fxCrossfeed",
                "fxHeadShadow", "fxStereoOffset", "fxDelayLeft",
                "fxBassCentre", "fxStereoWidth"};
        for (String k : keys) {
            if ("unsupported".equals(fxSupportStatus(ctx, k))) {
                out.add(k);
            }
        }
        return out;
    }

    /** Kunci efek aktif yang hanya pendekatan (approx). */
    public static java.util.List<String> approximatedFx(Context ctx) {
        java.util.List<String> out = new java.util.ArrayList<>();
        String[] keys = {"fxReplayGain", "fxMono", "fxCrossfeed",
                "fxHeadShadow", "fxStereoOffset", "fxDelayLeft",
                "fxBassCentre", "fxStereoWidth"};
        for (String k : keys) {
            if ("approx".equals(fxSupportStatus(ctx, k))) {
                out.add(k);
            }
        }
        return out;
    }

    private static void releaseFxLocked() {
        stopPanLocked();
        // Volume dasar (duck/crossfade PlayerService)
        // TIDAK direset di sini: ganti sesi/EQ gagal
        // tidak boleh melonjakkan volume (mega2/mega6).
        // PlayerService menerapkannya ulang ke pemutar
        // baru; gain kanal kembali netral.
        gainLeft = 1f;
        gainRight = 1f;
        fxPlayer = null;
        android.media.audiofx.AudioEffect[] effects = {
                bassBoost, virtualizer, loudness, reverb};
        for (android.media.audiofx.AudioEffect e : effects) {
            if (e != null) {
                try { e.setEnabled(false); } catch (Throwable ignored) {}
                try { e.release(); } catch (Throwable ignored) {}
            }
        }
        bassBoost = null;
        virtualizer = null;
        loudness = null;
        reverb = null;
    }

    // ---- matematika murni (slider vertikal, bisa diuji) ----------------------

    /** Fraksi 0..1 dari bawah slider -> level millibel. */
    public static int levelFromFraction(float fraction) {
        if (Float.isNaN(fraction)) fraction = 0.5f;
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
