package com.denny.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * v1.7.1 (Denny): Apple Music motion album artwork + artist logo,
 * the BitChord route. Display layer only; playback untouched.
 * Every failure falls back to the still cover / text name.
 *
 * Motion hardening (belum uji HP, bukan klaim final): identity is
 * strict (release title, type/edition and, when known, year must
 * match; track count scores but does not hard-reject, because
 * iTunes search, the Apple catalog and YouTube Music disagree by
 * a track on the same release, e.g. DRIP 10 vs 9). The search is
 * only for the exact release opened and is never broadened to a
 * neighbouring version: Denny's benchmark is Aladdin 2019, whose
 * page/player must show the 2019 album's video cover, not another
 * Aladdin version. Album-artist credit alone cannot reject the
 * exact release (soundtracks credit composers/Various Artists
 * while the song artist differs), so an artist mismatch is only
 * provisional until the catalog track list verifies the known
 * track title and, in the player, its artist on that release.
 * A catalog-verified release with no editorialVideo stops the
 * search: a different version's cover is never substituted.
 * Negative caching is split by cause. The motion cache key keeps
 * the raw release title (including Single/EP/edition words) and
 * full artist; motion5 negative entries are not reused because
 * the player path rejected every EP/Single candidate when the
 * stated type was unknown (BABYMONS7ER in the player), and a
 * catalog rejection was misclassified as definitive no-motion
 * for days. Only a catalog-verified exact release whose
 * editorialVideo is empty is definitive now.
 */
public final class AppleArt {

    public interface Callback { void onUrl(String url); }

    // Beta v1.29.27: antrean prioritas. Album yang sedang
    // dibuka (prioritas 0, paling baru dulu) mendahului
    // fallback exhaustive album lama (prioritas 2) dan
    // validasi ulang latar (prioritas 3) di pool cover,
    // barcode, pencarian, katalog, dan koordinator
    // kandidat. Tugas yang sudah berjalan tidak dipotong
    // di tengah HTTP, tetapi timeout pencarian dipendekkan
    // dan antrean berikutnya selalu foreground dulu.
    private static final int PRI_FOREGROUND = 0;
    private static final int PRI_NORMAL = 1;
    private static final int PRI_BACKGROUND = 2;
    private static final int PRI_REVALIDATE = 3;
    private static final ThreadLocal<Integer> WORK_PRIORITY =
            new ThreadLocal<>();
    private static final ThreadLocal<Long> WORK_SEQ =
            new ThreadLocal<>();
    // Beta v1.29.28: generasi hapus cache. Pekerjaan
    // lookup lama yang selesai sesudah cache dihapus
    // tidak boleh menulis ulang file/prefs/diagnostik
    // atau mengantarkan callback basi.
    private static final AtomicLong CACHE_GEN =
            new AtomicLong();
    private static final ThreadLocal<Long> WORK_GEN =
            new ThreadLocal<>();
    public static long cacheGeneration() {
        return CACHE_GEN.get();
    }
    private static long currentWorkGen() {
        Long g = WORK_GEN.get();
        return g == null ? CACHE_GEN.get() : g.longValue();
    }
    private static boolean staleWork() {
        Long g = WORK_GEN.get();
        return g != null && g.longValue() != CACHE_GEN.get();
    }
    private static final AtomicLong WORK_ORDER = new AtomicLong();

    private static int currentPriority() {
        Integer p = WORK_PRIORITY.get();
        return p == null ? PRI_NORMAL : p.intValue();
    }

    private static long currentWorkSeq() {
        Long seq = WORK_SEQ.get();
        return seq == null ? 0L : seq.longValue();
    }

    private static Runnable withWork(int priority, long seq,
                                     Runnable task) {
        long gen = currentWorkGen();
        return () -> {
            Integer oldP = WORK_PRIORITY.get();
            Long oldSeq = WORK_SEQ.get();
            Long oldGen = WORK_GEN.get();
            WORK_PRIORITY.set(priority);
            WORK_SEQ.set(seq);
            WORK_GEN.set(gen);
            try {
                task.run();
            } finally {
                if (oldP == null) WORK_PRIORITY.remove();
                else WORK_PRIORITY.set(oldP);
                if (oldSeq == null) WORK_SEQ.remove();
                else WORK_SEQ.set(oldSeq);
                if (oldGen == null) WORK_GEN.remove();
                else WORK_GEN.set(oldGen);
            }
        };
    }

    private static final class PriorityTask<T>
            extends FutureTask<T>
            implements Comparable<PriorityTask<?>> {
        final int priority;
        final long seq;
        final long order;

        PriorityTask(Callable<T> task, int priority, long seq) {
            super(task);
            this.priority = priority;
            this.seq = seq;
            this.order = WORK_ORDER.incrementAndGet();
        }

        PriorityTask(Runnable task, T result, int priority,
                     long seq) {
            super(task, result);
            this.priority = priority;
            this.seq = seq;
            this.order = WORK_ORDER.incrementAndGet();
        }

        @Override public int compareTo(PriorityTask<?> other) {
            if (priority != other.priority) {
                return Integer.compare(priority, other.priority);
            }
            if (seq != other.seq) {
                // Foreground/normal: permintaan paling baru
                // dulu. Latar: yang paling lama dulu supaya
                // fallback tidak kelaparan selamanya.
                return priority <= PRI_NORMAL
                        ? Long.compare(other.seq, seq)
                        : Long.compare(seq, other.seq);
            }
            return Long.compare(order, other.order);
        }
    }

    private static final class PriorityExecutor
            extends ThreadPoolExecutor {
        private final boolean cancelQueuedBackground;

        PriorityExecutor(int threads, String name) {
            this(threads, name, false);
        }

        PriorityExecutor(int threads, String name,
                         boolean cancelQueuedBackground) {
            super(threads, threads, 0L, TimeUnit.MILLISECONDS,
                    new PriorityBlockingQueue<Runnable>(),
                    (ThreadFactory) r -> {
                        Thread t = new Thread(r, name);
                        t.setDaemon(true);
                        return t;
                    });
            this.cancelQueuedBackground =
                    cancelQueuedBackground;
        }

        // Beta v1.29.30 barcode cepat: album foreground
        // tidak lagi antre di belakang fallback exhaustive
        // album lama yang belum jalan. Tugas latar yang
        // masih antre dibatalkan (future-nya ditangani
        // pemanggil batch/race/walk); yang sudah jalan
        // tidak dihentikan paksa.
        private void dropQueuedBackground(int priority) {
            if (!cancelQueuedBackground
                    || priority != PRI_FOREGROUND) return;
            for (Runnable r : getQueue()) {
                if (r instanceof PriorityTask
                        && ((PriorityTask<?>) r).priority
                                > PRI_NORMAL
                        && getQueue().remove(r)) {
                    ((PriorityTask<?>) r).cancel(false);
                }
            }
        }

        @Override public void execute(Runnable task) {
            execute(task, currentPriority(), currentWorkSeq());
        }

        void execute(Runnable task, int priority, long seq) {
            dropQueuedBackground(priority);
            if (task instanceof PriorityTask) {
                super.execute(task);
            } else {
                super.execute(new PriorityTask<Object>(
                        withWork(priority, seq, task), null,
                        priority, seq));
            }
        }

        @Override public <T> Future<T> submit(Callable<T> task) {
            return submit(task, currentPriority(),
                    currentWorkSeq());
        }

        <T> Future<T> submit(Callable<T> task, int priority,
                             long seq) {
            dropQueuedBackground(priority);
            long gen = currentWorkGen();
            PriorityTask<T> future = new PriorityTask<>(
                    () -> {
                        Integer oldP = WORK_PRIORITY.get();
                        Long oldSeq = WORK_SEQ.get();
                        Long oldGen = WORK_GEN.get();
                        WORK_PRIORITY.set(priority);
                        WORK_SEQ.set(seq);
                        WORK_GEN.set(gen);
                        try {
                            return task.call();
                        } finally {
                            if (oldP == null) {
                                WORK_PRIORITY.remove();
                            } else {
                                WORK_PRIORITY.set(oldP);
                            }
                            if (oldSeq == null) {
                                WORK_SEQ.remove();
                            } else {
                                WORK_SEQ.set(oldSeq);
                            }
                            if (oldGen == null) {
                                WORK_GEN.remove();
                            } else {
                                WORK_GEN.set(oldGen);
                            }
                        }
                    }, priority, seq);
            super.execute(future);
            return future;
        }
    }

    private static <T> Future<T> submitPriority(
            PriorityExecutor pool, int priority, long seq,
            Callable<T> task) {
        return pool.submit(task, priority, seq);
    }

    private static Future<?> submitPriority(
            PriorityExecutor pool, int priority, long seq,
            Runnable task) {
        return pool.submit(() -> {
            task.run();
            return null;
        }, priority, seq);
    }

    private static final PriorityExecutor IO =
            new PriorityExecutor(6, "apple-art");
    // Barcode UPC jalur sendiri: lookup katalog kecilnya
    // tidak lagi berebut thread cover bergerak. Per
    // rilisan tetap didedup INFO_INFLIGHT.
    private static final PriorityExecutor INFO_IO =
            new PriorityExecutor(5, "apple-release-info");
    // Pool bersama terbatas 3 untuk cek katalog per
    // storefront dan pencarian kandidat paralel
    // (konkurensi 6 pernah memicu 429). Token dipanaskan
    // di thread sendiri supaya scrape bundle tidak
    // menahan pencarian iTunes.
    private static final PriorityExecutor CATALOG_IO =
            new PriorityExecutor(3, "apple-catalog", true);
    private static final PriorityExecutor SEARCH_IO =
            new PriorityExecutor(3, "apple-search", true);
    // Pencarian katalog pool sendiri: tidak berebut race
    // iTunes, dan tidak menahan walk katalog verifikasi.
    private static final PriorityExecutor CATALOG_SEARCH_IO =
            new PriorityExecutor(3, "apple-catalog-search", true);
    // Koordinator job kandidat bersama cover+barcode:
    // jalur cepat dan fallback exhaustive adalah tugas
    // terpisah supaya fallback bisa turun prioritas.
    private static final PriorityExecutor CAND_IO =
            new PriorityExecutor(4, "apple-candidate");
    private static final ExecutorService TOKEN_IO =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "apple-token");
                t.setDaemon(true);
                return t;
            });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long NEG_MS = 7L * 24 * 3600 * 1000; // artist logo
    // v1.27.8: definitif (kandidat persis terverifikasi,
    // editorial kosong di semua storefront yang menjawab)
    // hanya 12 jam, bukan 3 hari: editorial bisa ditambah
    // katalog belakangan dan kunci 3 hari (WILD terkunci
    // 4316 menit) menahan pembuktian ulang terlalu lama.
    private static final long NEG_DEFINITIVE_MS = 12L * 3600 * 1000;
    private static final long NEG_NO_MATCH_MS = 30L * 60 * 1000;
    private static final long NEG_TRANSIENT_MS = 30L * 60 * 1000;
    private static final long MIN_MOTION_BYTES = 32768;
    private static final long MAX_MOTION_BYTES = 18L * 1024 * 1024;
    private static final int MAX_EDITORIAL_TRIES = 20;
    /** Beta v1.29.28: hapus cache benar-benar reset.
     *  Generasi naik dulu, job/in-flight lama dibatalkan
     *  dan callback-nya diabaikan, semua cache memori
     *  dan prefs AppleArt (indeks/prov/UPC/kandidat/
     *  logo/foto/diagnostik) dibuang, jadi halaman album
     *  dan pemutar mencari ulang dari nol. Token katalog
     *  dipertahankan. */
    public static void clearCaches(Context ctx) {
        CACHE_GEN.incrementAndGet();
        try {
            synchronized (CAND_JOBS) {
                for (CandJob job : CAND_JOBS.values()) {
                    job.cancelled = true;
                    job.fastDone.countDown();
                    job.fullDone.countDown();
                }
                CAND_JOBS.clear();
            }
            synchronized (INFLIGHT) { INFLIGHT.clear(); }
            synchronized (INFO_INFLIGHT) {
                INFO_INFLIGHT.clear();
            }
            synchronized (LOGO_INFLIGHT) {
                LOGO_INFLIGHT.clear();
            }
            synchronized (ARTIST_MOTION_INFLIGHT) {
                ARTIST_MOTION_INFLIGHT.clear();
            }
            synchronized (ARTIST_PHOTO_INFLIGHT) {
                ARTIST_PHOTO_INFLIGHT.clear();
            }
            synchronized (CATALOG_INFLIGHT) {
                for (CatalogFlight f
                        : CATALOG_INFLIGHT.values()) {
                    f.done.countDown();
                }
                CATALOG_INFLIGHT.clear();
            }
            synchronized (CAND_CACHE) {
                CAND_CACHE.clear(); CAND_CACHE_AT.clear();
            }
            synchronized (CAND_BY_RELEASE) {
                CAND_BY_RELEASE.clear();
                CAND_BY_RELEASE_AT.clear();
            }
            synchronized (CATALOG_CACHE) {
                CATALOG_CACHE.clear();
                CATALOG_CACHE_AT.clear();
            }
            synchronized (LOGO_MEMORY) { LOGO_MEMORY.clear(); }
            MOTION_REVALIDATED.clear();
            INFO_REVALIDATED.clear();
            synchronized (MOTION_DIAG_SINKS) {
                MOTION_DIAG_SINKS.clear();
            }
            synchronized (ACTIVE_DIAGS) {
                ACTIVE_DIAGS.clear();
                activeDiagTickerRunning = false;
            }
            MAIN.removeCallbacks(ACTIVE_DIAG_TICK);
            synchronized (MOTION_DIAG_SEQ_BY_KEY) {
                MOTION_DIAG_SEQ_BY_KEY.clear();
            }
            synchronized (PLAYER_MOTION_DIAG_SEQ_BY_KEY) {
                PLAYER_MOTION_DIAG_SEQ_BY_KEY.clear();
            }
            synchronized (INFO_DIAG_SEQ_BY_KEY) {
                INFO_DIAG_SEQ_BY_KEY.clear();
            }
            lastMotionDiag = "";
            lastPlayerMotionDiag = "";
            lastInfoDiag = "";
            prefs(ctx).edit().clear().apply();
        } catch (Throwable ignored) {}
    }

    // Beta v1.29.19/20: kunci lama dari hasil kosong,
    // tidak-cocok, sementara-gagal (query 429/jaringan,
    // mis. MAYHEM kandidat=1 query-gagal=2), kandidat
    // belum habis, token, parsial, atau unduhan editorial
    // gagal bukan bukti rilisan persis kosong. Abaikan
    // dan hapus supaya lookup langsung jalan lagi.
    // Hanya terverifikasi-kosong yang tetap dikunci.
    private static boolean clearStaleNoMatchLock(
            SharedPreferences p, String key) {
        String why = p.getString(key + ":negWhy", "");
        if (why == null) why = "";
        if (why.startsWith("tidak-cocok")
                || why.startsWith("sementara-gagal")
                || why.startsWith("kandidat-belum-habis")
                || why.startsWith("token-gagal")
                || why.startsWith("terverifikasi-parsial")
                || why.startsWith("editorial ketemu")
                || why.contains("kandidat=0")) {
            p.edit().remove(key + ":negAt")
                    .remove(key + ":negMs")
                    .remove(key + ":negWhy").apply();
            return true;
        }
        return false;
    }

    // fetchMotion outcomes, mapped to negative-cache durations above.
    private static final int ST_FOUND = 0;
    private static final int ST_DEFINITIVE = 1; // catalog OK, no editorial
    private static final int ST_NO_MATCH = 2;   // search OK, no candidate
    private static final int ST_SHORT = 3;      // candidates left untried
    private static final int ST_TRANSIENT = 4;  // network/token/rate limit
    private static final int ST_VERIFIED_PARTIAL = 5; // exact empty, extra store unknown
    // v1.27.4: token katalog gagal/ditolak. Ini BUKAN bukti
    // tentang rilisan, jadi tidak pernah menulis kunci
    // negatif motion/barcode; hanya throttle token yang jalan.
    private static final int ST_TOKEN_FAIL = 6;
    // Beta v1.29.27: jalur cepat mengembalikan hasil
    // sementara begitu kandidat layak terverifikasi atau
    // fase cepat selesai; fallback exhaustive lanjut di
    // latar dan callback dipanggil lagi bila ketemu.
    private static final int MODE_FAST = 1;
    private static final int MODE_FULL = 2;
    private static volatile Context appCtx = null;

    private static volatile String token = "";
    private static volatile long tokenUntil = 0;
    private static volatile long tokenFailAt = 0;
    // Beta v1.29.34: cooldown 429 per layanan.
    // Pekerjaan latar berhenti menembak selama
    // cooldown; foreground tetap boleh mencoba
    // sekali supaya album yang dibuka tidak ikut
    // terkunci fallback album lama.
    private static volatile long search429Until = 0;
    private static volatile long catalog429Until = 0;
    /** JWTs the catalog already rejected with 401/403. A refresh
     *  scrape must move to the next bundle JWT, not re-accept the
     *  same rejected one and fail every album again. */
    private static final Set<String> rejectedTokens =
            Collections.synchronizedSet(new HashSet<String>());

    /** In-flight motion lookups by canonical key, callbacks joined. */
    private static final Object MOTION_MIGRATION_LOCK = new Object();
    private static final Map<String, List<Callback>> INFLIGHT =
            new HashMap<>();

    private AppleArt() {}

    // v1.27.4 diagnostik tahap terakhir cover bergerak +
    // barcode: kandidat, query gagal, token ok/gagal (TANPA
    // nilai token), HTTP katalog per storefront, identitas
    // terverifikasi, editorial/UPC ada/kosong, unduhan, sisa
    // kunci negatif, gate. Hanya judul/artis rilisan yang
    // memang tampil di halaman.
    // v1.27.6 (Denny): diagnostik ini jadi baris sendiri di
    // Pengaturan -> DIAGNOSTIK dan disimpan persisten, supaya
    // sesudah membuka rilisan (mis. single Animal) lalu
    // aplikasi tertutup, bukti kandidat terverifikasi dan
    // sumbernya (cache persis/migrasi/indeks/unduhan baru)
    // masih bisa dibaca/disalin. Tidak ada token/URL
    // editorial/nilai rahasia yang dicatat.
    private static volatile String lastMotionDiag = "";
    // Beta v1.29.29: diagnostik cover pemutar slot
    // sendiri, digabung ke Diagnostik pemutaran;
    // diagnostik album+barcode tetap milik album.
    private static volatile String lastPlayerMotionDiag = "";
    private static volatile String lastInfoDiag = "";
    // Beta v1.29.22: diagnostik terikat album yang
    // dibuka. Setiap pembukaan foreground mengambil
    // nomor urut; lookup lama yang selesai belakangan
    // (mis. Snow White Mandarin keliling storefront)
    // tidak boleh menimpa diagnostik album yang dibuka
    // sesudahnya (Snow White Inggris). Placeholder
    // "sedang dicari" ditulis segera saat album dibuka,
    // jadi yang tersalin selalu album itu juga.
    private static final AtomicLong DIAG_SEQ =
            new AtomicLong();
    private static volatile long lastMotionDiagSeq = 0;
    private static volatile long lastPlayerMotionDiagSeq = 0;
    private static volatile long lastInfoDiagSeq = 0;
    private static final Map<String, Long>
            MOTION_DIAG_SEQ_BY_KEY = new HashMap<>();
    private static final Map<String, Long>
            INFO_DIAG_SEQ_BY_KEY = new HashMap<>();
    private static final Map<String, Long>
            PLAYER_MOTION_DIAG_SEQ_BY_KEY = new HashMap<>();
    private static final String DIAG_MOTION_KEY = "diagMotion1";
    private static final String DIAG_INFO_KEY = "diagInfo1";
    private static final String DIAG_PLAYER_MOTION_KEY =
            "diagPlayerMotion1";
    // v1.29.6: diagnostik video cover artis (video +
    // foto terpilih + latar), persisten per artis
    // terakhir. Tanpa token/URL editorial/foto.
    private static final String DIAG_ARTIST_NAME_KEY =
            "diagArtistName1";
    private static final String DIAG_ARTIST_VIDEO_KEY =
            "diagArtistVideo1";
    private static final String DIAG_ARTIST_PHOTO_KEY =
            "diagArtistPhoto1";
    private static final String DIAG_ARTIST_BG_KEY =
            "diagArtistBg1";
    // Sumber hit cache dicatat fungsi cache yang berjalan
    // sinkron di thread yang sama; ThreadLocal membuat
    // lookup cover dan barcode yang bersamaan tidak saling
    // menimpa keterangan sumbernya.
    private static final ThreadLocal<String> MOTION_CACHE_SOURCE =
            new ThreadLocal<>();
    private static final ThreadLocal<String> INFO_CACHE_SOURCE =
            new ThreadLocal<>();
    // Kunci file cache yang benar-benar dipakai (exact,
    // indeks, atau penemuan file lama), untuk cek bukti
    // asal (prov) file itu.
    private static final ThreadLocal<String> MOTION_CACHE_KEY =
            new ThreadLocal<>();
    // Validasi ulang file lama tanpa prov: sekali per
    // kunci per proses, supaya membuka halaman berulang
    // tidak menembak katalog terus-menerus.
    private static final Set<String> MOTION_REVALIDATED =
            Collections.synchronizedSet(new HashSet<String>());
    // Sama untuk cache barcode tanpa bukti asal v2.
    private static final Set<String> INFO_REVALIDATED =
            Collections.synchronizedSet(new HashSet<String>());

    public static String lastMotionDiag(Context ctx) {
        if (!lastMotionDiag.isEmpty()) return lastMotionDiag;
        try {
            lastMotionDiag = prefs(ctx).getString(
                    DIAG_MOTION_KEY, "");
        } catch (Throwable ignored) {}
        return lastMotionDiag;
    }

    public static String lastPlayerMotionDiag(Context ctx) {
        if (!lastPlayerMotionDiag.isEmpty()) {
            return lastPlayerMotionDiag;
        }
        try {
            lastPlayerMotionDiag = prefs(ctx).getString(
                    DIAG_PLAYER_MOTION_KEY, "");
        } catch (Throwable ignored) {}
        return lastPlayerMotionDiag;
    }

    public static String lastInfoDiag(Context ctx) {
        if (!lastInfoDiag.isEmpty()) return lastInfoDiag;
        try {
            lastInfoDiag = prefs(ctx).getString(
                    DIAG_INFO_KEY, "");
        } catch (Throwable ignored) {}
        return lastInfoDiag;
    }

    private static String diagTime(long at) {
        if (at <= 0) return "tidak diketahui";
        return new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss z", Locale.ROOT)
                .format(new java.util.Date(at));
    }

    private static String typeName(int type) {
        switch (type) {
            case TYPE_ALBUM: return "Album";
            case TYPE_SINGLE: return "Single";
            case TYPE_EP: return "EP";
            default: return "tidak tertulis";
        }
    }

    /** Jejak satu lookup; diisi collectCandidates/fetch*. */
    private static final class Diag {
        volatile int candCount = -1;
        volatile int failCount = -1;
        volatile String candSource = "belum dicari";
        volatile String queryFails = "";
        volatile String token = "belum diminta";
        final List<String> catalog = new ArrayList<>();
        volatile String verified = "belum";
        volatile String editorial = "belum dicek";
        volatile String upc = "belum dicek";
        volatile String download = "belum diunduh";
        volatile String source = "belum ada sumber";
        volatile String candidates = "";
        volatile String rejected = "";
        volatile String extra = "";
        // Beta v1.29.27: tahap berjalan + waktu mulai,
        // diperbarui selama lookup/fallback latar jalan
        // supaya diagnostik yang disalin di tengah jalan
        // menyebut macetnya di mana, bukan hanya
        // "sedang dicari" tanpa konteks.
        volatile String stage = "antre jalur cepat";
        volatile long startedAt = System.currentTimeMillis();
        volatile boolean incomplete = false;
        volatile boolean seedUsed = false;
        volatile boolean backgroundPending = false;
        volatile boolean record = true;
        volatile boolean player = false;
        volatile String videoId = "";
        volatile String albumId = "";
        // Beta v1.29.34: binding diagnostik per
        // pembukaan/lagu; lookup lama tidak boleh
        // menimpa slot pembukaan berikutnya walau
        // kunci albumnya sama.
        volatile long diagSeq = 0;
        volatile String diagKey = "";
        // Beta v1.29.30: rincian waktu per tahap barcode/
        // cover (ms sejak diminta), -1 = belum terjadi.
        volatile long candidateMs = -1;
        volatile long tokenMs = -1;
        volatile long catalogMs = -1;
        volatile long shownMs = -1;

        long elapsedMs() {
            return Math.max(0, System.currentTimeMillis()
                    - startedAt);
        }

        void copyStageFrom(Diag other) {
            if (other == null) return;
            candCount = other.candCount;
            failCount = other.failCount;
            candSource = other.candSource;
            queryFails = other.queryFails;
            token = other.token;
            synchronized (catalog) {
                catalog.clear();
                synchronized (other.catalog) {
                    catalog.addAll(other.catalog);
                }
            }
            verified = other.verified;
            editorial = other.editorial;
            upc = other.upc;
            download = other.download;
            source = other.source;
            candidates = other.candidates;
            rejected = other.rejected;
            extra = other.extra;
            stage = other.stage;
            startedAt = other.startedAt;
            incomplete = other.incomplete;
            seedUsed = other.seedUsed;
            backgroundPending = other.backgroundPending;
            candidateMs = other.candidateMs;
            tokenMs = other.tokenMs;
            catalogMs = other.catalogMs;
            shownMs = other.shownMs;
        }

        void copyIdentityFrom(Diag other) {
            if (other == null) return;
            record = other.record;
            player = other.player;
            videoId = other.videoId;
            albumId = other.albumId;
            diagSeq = other.diagSeq;
            diagKey = other.diagKey;
        }

        void setStage(String next) {
            if (next != null && !next.isEmpty()) stage = next;
        }

        void catalogAdd(String entry) {
            synchronized (catalog) {
                if (catalog.size() < 24) catalog.add(entry);
            }
        }

        String stageText() {
            StringBuilder sb = new StringBuilder();
            long elapsed = Math.max(0,
                    (System.currentTimeMillis() - startedAt)
                            / 1000);
            sb.append("tahap=").append(stage)
                    .append(" berjalan=").append(elapsed)
                    .append(" dtk");
            if (incomplete) sb.append(" belum-lengkap");
            if (seedUsed) sb.append(" kandidat-persisten");
            if (backgroundPending) {
                sb.append(" fallback-latar=jalan");
            }
            sb.append(" | kandidat=")
                    .append(candCount < 0 ? "?" : candCount)
                    .append(" (").append(candSource).append(")")
                    .append(" query-gagal=")
                    .append(failCount < 0 ? "?" : failCount);
            if (!queryFails.isEmpty()) {
                sb.append(" [").append(queryFails).append("]");
            }
            sb.append(" | token=").append(token)
                    .append(" | katalog=");
            List<String> catalogCopy;
            synchronized (catalog) {
                catalogCopy = new ArrayList<>(catalog);
            }
            if (catalogCopy.isEmpty()) sb.append("belum ada");
            else {
                for (int i = 0; i < catalogCopy.size(); i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(catalogCopy.get(i));
                }
            }
            sb.append(" | identitas-terverifikasi=")
                    .append(verified)
                    .append(" | editorial=").append(editorial)
                    .append(" | UPC=").append(upc)
                    .append(" | sumber=").append(source)
                    .append(" | unduhan=").append(download);
            if (!candidates.isEmpty()) {
                sb.append("\nKandidat lolos identitas: ")
                        .append(candidates);
            }
            if (!rejected.isEmpty()) {
                sb.append("\nKandidat dekat ditolak: ")
                        .append(rejected);
            }
            if (!extra.isEmpty()) sb.append("\nCatatan: ")
                    .append(extra);
            if (candidateMs >= 0 || tokenMs >= 0
                    || catalogMs >= 0 || shownMs >= 0) {
                sb.append("\nWaktu tahap: diminta=0ms");
                if (candidateMs >= 0) {
                    sb.append(" kandidat=").append(candidateMs)
                            .append("ms");
                }
                if (tokenMs >= 0) {
                    sb.append(" token=").append(tokenMs)
                            .append("ms");
                }
                if (catalogMs >= 0) {
                    sb.append(" katalog-pertama=")
                            .append(catalogMs).append("ms");
                }
                if (shownMs >= 0) {
                    sb.append(" tampil=").append(shownMs)
                            .append("ms");
                }
            }
            return sb.toString();
        }
    }

    private static String motionStatusName(int st) {
        switch (st) {
            case ST_FOUND: return "ketemu";
            case ST_DEFINITIVE: return "terverifikasi-kosong";
            case ST_NO_MATCH: return "tidak-cocok";
            case ST_SHORT: return "kandidat-belum-habis";
            case ST_VERIFIED_PARTIAL: return "terverifikasi-parsial";
            case ST_TOKEN_FAIL: return "token-gagal";
            default: return "sementara-gagal";
        }
    }

    private static long negRemainMin(Context ctx, String key) {
        SharedPreferences p = prefs(ctx);
        long negAt = p.getLong(key + ":negAt", 0);
        long negMs = p.getLong(key + ":negMs", 0);
        long remain = negAt > 0
                ? Math.max(0, negMs
                        - (System.currentTimeMillis() - negAt))
                : 0;
        return remain / 60000;
    }

    private static long beginMotionDiag(String key) {
        long seq = DIAG_SEQ.incrementAndGet();
        synchronized (MOTION_DIAG_SEQ_BY_KEY) {
            MOTION_DIAG_SEQ_BY_KEY.put(key, seq);
        }
        lastMotionDiagSeq = seq;
        return seq;
    }

    private static long beginPlayerMotionDiag(String key) {
        long seq = DIAG_SEQ.incrementAndGet();
        synchronized (PLAYER_MOTION_DIAG_SEQ_BY_KEY) {
            PLAYER_MOTION_DIAG_SEQ_BY_KEY.put(key, seq);
        }
        lastPlayerMotionDiagSeq = seq;
        return seq;
    }

    private static long beginInfoDiag(String key) {
        long seq = DIAG_SEQ.incrementAndGet();
        synchronized (INFO_DIAG_SEQ_BY_KEY) {
            INFO_DIAG_SEQ_BY_KEY.put(key, seq);
        }
        lastInfoDiagSeq = seq;
        return seq;
    }

    private static boolean motionDiagCurrent(String key) {
        if (key == null || key.isEmpty()) return true;
        synchronized (MOTION_DIAG_SEQ_BY_KEY) {
            Long seq = MOTION_DIAG_SEQ_BY_KEY.get(key);
            return seq == null
                    || seq.longValue() >= lastMotionDiagSeq;
        }
    }

    private static boolean playerMotionDiagCurrent(String key) {
        if (key == null || key.isEmpty()) return true;
        synchronized (PLAYER_MOTION_DIAG_SEQ_BY_KEY) {
            Long seq = PLAYER_MOTION_DIAG_SEQ_BY_KEY.get(key);
            return seq == null
                    || seq.longValue()
                            >= lastPlayerMotionDiagSeq;
        }
    }

    private static boolean infoDiagCurrent(String key) {
        if (key == null || key.isEmpty()) return true;
        synchronized (INFO_DIAG_SEQ_BY_KEY) {
            Long seq = INFO_DIAG_SEQ_BY_KEY.get(key);
            return seq == null
                    || seq.longValue() >= lastInfoDiagSeq;
        }
    }

    private static void recordMotionDiag(Context ctx, String key,
                                         ReleaseIdentity id,
                                         String outcome, Diag diag) {
        recordMotionDiagInternal(ctx, key, id, outcome, diag);
        if (key == null || key.isEmpty()) return;
        List<MotionDiagSink> sinks;
        synchronized (MOTION_DIAG_SINKS) {
            List<MotionDiagSink> live =
                    MOTION_DIAG_SINKS.get(key);
            if (live == null) return;
            sinks = new ArrayList<>(live);
        }
        for (MotionDiagSink sink : sinks) {
            if (sink.diag == diag || !sink.diag.record) {
                continue;
            }
            sink.diag.copyStageFrom(diag);
            recordMotionDiagInternal(ctx, key, sink.id,
                    outcome, sink.diag);
        }
    }

    private static void recordMotionDiagInternal(
            Context ctx, String key, ReleaseIdentity id,
            String outcome, Diag diag) {
        if (staleWork()) return;
        if (diag != null && !diag.record) return;
        boolean player = diag != null && diag.player;
        boolean current = diag != null && diag.diagSeq > 0
                ? diag.diagSeq == (player
                        ? lastPlayerMotionDiagSeq
                        : lastMotionDiagSeq)
                : (player ? playerMotionDiagCurrent(key)
                        : motionDiagCurrent(key));
        if (!current) {
            finishActiveDiag(diag);
            return;
        }
        if (!outcome.startsWith("sedang dicari")) {
            finishActiveDiag(diag, key, true, player);
        }
        try {
            String text = (player
                    ? "Cover bergerak pemutar: lagu="
                            + id.title + " | videoId="
                            + diag.videoId + " | album="
                            + id.album + " | albumId="
                            + diag.albumId + " | artis="
                            + id.artist
                    : "Cover bergerak: album="
                    + id.album + " | artis=" + id.artist
                    + " | lagu=" + id.title)
                    + " | tipe=" + typeName(id.type)
                    + " (" + id.type + ") tahun=" + id.year
                    + " jumlahLagu=" + id.trackCount
                    + " edisi=" + id.edition
                    + "\nWaktu: "
                    + diagTime(System.currentTimeMillis())
                    + "\nHasil: " + outcome
                    + "\nTahap: "
                    + (diag == null ? "-" : diag.stageText())
                    + " | sisa kunci negatif: "
                    + negRemainMin(ctx, key) + " menit"
                    + " | gate cover-bergerak-aktif: "
                    + SettingsActivity.coverMotionEnabled(ctx)
                    + " hemat-data-menahan-lookup: "
                    + motionBlockedByDataSaver(ctx);
            if (player) {
                lastPlayerMotionDiag = text;
                prefs(ctx).edit().putString(
                        DIAG_PLAYER_MOTION_KEY, text).apply();
            } else {
                lastMotionDiag = text;
                prefs(ctx).edit().putString(DIAG_MOTION_KEY,
                        text).apply();
            }
        } catch (Throwable ignored) {}
    }

    private static void recordInfoDiag(Context ctx, String key,
                                       ReleaseIdentity id,
                                       String outcome, Diag diag) {
        if (staleWork()) return;
        if (diag != null && !diag.record) return;
        boolean current = diag != null && diag.diagSeq > 0
                ? diag.diagSeq == lastInfoDiagSeq
                : infoDiagCurrent(key);
        if (!current) {
            finishActiveDiag(diag);
            return;
        }
        if (!outcome.startsWith("sedang dicari")) {
            finishActiveDiag(diag, key, false, false);
        }
        try {
            lastInfoDiag = "Barcode UPC: album="
                    + id.album + " | artis=" + id.artist
                    + " | lagu=" + id.title
                    + " | tipe=" + typeName(id.type)
                    + " (" + id.type + ") tahun=" + id.year
                    + " jumlahLagu=" + id.trackCount
                    + " edisi=" + id.edition
                    + "\nWaktu: "
                    + diagTime(System.currentTimeMillis())
                    + "\nHasil: " + outcome
                    + "\nTahap: "
                    + (diag == null ? "-" : diag.stageText())
                    + " | sisa kunci negatif: "
                    + negRemainMin(ctx, key) + " menit"
                    + " | gate: cover-bergerak/hemat-data tidak"
                    + " menahan barcode (JSON katalog kecil)";
            prefs(ctx).edit().putString(DIAG_INFO_KEY,
                    lastInfoDiag).apply();
        } catch (Throwable ignored) {}
    }

    // Beta v1.29.27: diagnostik aktif album foreground
    // ditulis ulang tiap detik selama jalur cepat /
    // fallback latar berjalan, dengan tahap dan waktu
    // berjalan terbaru. Album lama yang sudah diganti
    // album berikutnya berhenti ditulis (seq lama).
    private static final class ActiveDiag {
        final Context ctx;
        final String key;
        final ReleaseIdentity id;
        final Diag diag;
        final boolean motion;
        final boolean player;
        ActiveDiag(Context ctx, String key,
                   ReleaseIdentity id, Diag diag,
                   boolean motion) {
            this.ctx = ctx;
            this.key = key;
            this.id = id;
            this.diag = diag;
            this.motion = motion;
            this.player = diag != null && diag.player;
        }
    }

    private static final Map<Diag, ActiveDiag> ACTIVE_DIAGS =
            new HashMap<>();
    // Lookup kunci sama yang digabung album+layar
    // pemutar: tahap/final yang sama ditulis ke slot
    // masing-masing, tidak saling menimpa dan tidak
    // macet di placeholder (Beta v1.29.29).
    private static final class MotionDiagSink {
        final Diag diag;
        final ReleaseIdentity id;
        MotionDiagSink(Diag diag, ReleaseIdentity id) {
            this.diag = diag;
            this.id = id;
        }
    }
    private static final Map<String, List<MotionDiagSink>>
            MOTION_DIAG_SINKS = new HashMap<>();
    private static boolean activeDiagTickerRunning = false;
    private static final Runnable ACTIVE_DIAG_TICK = () -> {
        List<ActiveDiag> copy;
        synchronized (ACTIVE_DIAGS) {
            copy = new ArrayList<>(ACTIVE_DIAGS.values());
            if (copy.isEmpty()) {
                activeDiagTickerRunning = false;
                return;
            }
        }
        for (ActiveDiag a : copy) {
            boolean current = a.diag.diagSeq > 0
                    ? a.diag.diagSeq == (a.player
                            ? lastPlayerMotionDiagSeq
                            : a.motion
                                    ? lastMotionDiagSeq
                                    : lastInfoDiagSeq)
                    : a.player
                            ? playerMotionDiagCurrent(a.key)
                            : a.motion
                                    ? motionDiagCurrent(a.key)
                                    : infoDiagCurrent(a.key);
            if (!current) {
                finishActiveDiag(a.diag);
                continue;
            }
            String outcome = a.diag.backgroundPending
                    ? "sedang dicari (fallback latar)"
                    : "sedang dicari";
            if (a.motion) {
                recordMotionDiag(a.ctx, a.key, a.id,
                        outcome, a.diag);
            } else {
                recordInfoDiag(a.ctx, a.key, a.id,
                        outcome, a.diag);
            }
        }
        synchronized (ACTIVE_DIAGS) {
            if (ACTIVE_DIAGS.isEmpty()) {
                activeDiagTickerRunning = false;
                return;
            }
        }
        MAIN.postDelayed(AppleArt.ACTIVE_DIAG_TICK, 1000);
    };

    private static void beginActiveDiag(Context ctx, String key,
                                        ReleaseIdentity id,
                                        Diag diag,
                                        boolean motion) {
        if (ctx == null || diag == null || !diag.record) return;
        synchronized (ACTIVE_DIAGS) {
            ACTIVE_DIAGS.put(diag, new ActiveDiag(
                    ctx.getApplicationContext(), key, id,
                    diag, motion));
            if (!activeDiagTickerRunning) {
                activeDiagTickerRunning = true;
                MAIN.postDelayed(ACTIVE_DIAG_TICK, 1000);
            }
        }
    }

    private static void finishActiveDiag(Diag diag) {
        if (diag == null) return;
        synchronized (ACTIVE_DIAGS) {
            ACTIVE_DIAGS.remove(diag);
        }
    }

    private static void finishActiveDiag(Diag diag, String key,
                                         boolean motion,
                                         boolean player) {
        synchronized (ACTIVE_DIAGS) {
            if (diag != null) ACTIVE_DIAGS.remove(diag);
            Iterator<Map.Entry<Diag, ActiveDiag>> it =
                    ACTIVE_DIAGS.entrySet().iterator();
            while (it.hasNext()) {
                ActiveDiag a = it.next().getValue();
                if (a.motion == motion && a.player == player
                        && a.key != null && a.key.equals(key)) {
                    it.remove();
                }
            }
        }
    }

    /** Catat satu bagian diagnostik artis; artis baru
     *  menghapus bagian artis sebelumnya supaya video,
     *  foto, dan latar tidak tercampur antar-artis. */
    public static void recordArtistDiag(Context ctx,
                                        String artist,
                                        String part,
                                        String text) {
        if (staleWork()) return;
        if (ctx == null || artist == null
                || artist.trim().isEmpty() || part == null) {
            return;
        }
        try {
            SharedPreferences p = prefs(ctx);
            String prev = p.getString(
                    DIAG_ARTIST_NAME_KEY, "");
            SharedPreferences.Editor e = p.edit();
            if (!artist.trim().equals(prev)) {
                e.remove(DIAG_ARTIST_VIDEO_KEY)
                        .remove(DIAG_ARTIST_PHOTO_KEY)
                        .remove(DIAG_ARTIST_BG_KEY)
                        .putString(DIAG_ARTIST_NAME_KEY,
                                artist.trim());
            }
            String key = "video".equals(part)
                    ? DIAG_ARTIST_VIDEO_KEY
                    : "photo".equals(part)
                    ? DIAG_ARTIST_PHOTO_KEY
                    : DIAG_ARTIST_BG_KEY;
            e.putString(key, text == null ? "" : text).apply();
        } catch (Throwable ignored) {}
    }

    public static String lastArtistDiag(Context ctx) {
        try {
            SharedPreferences p = prefs(ctx);
            String artist = p.getString(
                    DIAG_ARTIST_NAME_KEY, "");
            if (artist == null || artist.isEmpty()) return "";
            StringBuilder b = new StringBuilder();
            b.append("Video cover artis: artis=")
                    .append(artist);
            String video = p.getString(
                    DIAG_ARTIST_VIDEO_KEY, "");
            String photo = p.getString(
                    DIAG_ARTIST_PHOTO_KEY, "");
            String bg = p.getString(DIAG_ARTIST_BG_KEY, "");
            if (video != null && !video.isEmpty()) {
                b.append("\n").append(video);
            }
            if (photo != null && !photo.isEmpty()) {
                b.append("\n").append(photo);
            }
            if (bg != null && !bg.isEmpty()) {
                b.append("\n").append(bg);
            }
            if (b.indexOf("\n") < 0) return "";
            return b.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String artistGateText(Context ctx) {
        return "toggle-video-artis="
                + SettingsActivity.artistMotionEnabled(ctx)
                + " kurangi-animasi="
                + SettingsActivity.reduceAnimationsEnabled(ctx)
                + " hemat-data="
                + SettingsActivity.dataSaverEnabled(ctx)
                + " hemat-data-menahan-lookup="
                + motionBlockedByDataSaver(ctx);
    }

    private static String proofText(Set<String> proof) {
        if (proof == null || proof.isEmpty()) {
            return "belum ada";
        }
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (String t : proof) {
            if (n >= 4) break;
            if (n > 0) b.append(", ");
            b.append(t);
            n++;
        }
        if (proof.size() > n) {
            b.append(" (+").append(proof.size() - n)
                    .append(" lagi)");
        }
        return b.toString();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences("apple_art", Context.MODE_PRIVATE);
    }

    // ---- normalization ---------------------------------------------------
    //
    // Two levels: normRaw keeps every word (exact-match tier), canon
    // additionally strips featured credits and edition/version noise
    // (deluxe, remaster, explicit, - Single, - EP, ...) so the same
    // release written differently still matches. Distinguishing words
    // (live, remix, acoustic, part 1/2, vol. 1) are KEPT: stripping
    // them could attach another release's cover. Exact candidates
    // always outscore canon-only candidates, so a deluxe/Taylor's
    // Version edition is only a fallback, never preferred over exact.
    // Non-Latin scripts survive (Hangul/kana/kanji artist and album
    // names used to normalize to "" and could never match).

    private static final Pattern BRACKET =
            Pattern.compile("\\([^)]*\\)|\\[[^\\]]*\\]");
    private static final Pattern BRACKET_VERSION = Pattern.compile(
            "\\b(feat\\.?|ft\\.?|featuring|deluxe|expanded|anniversary"
                    + "|remaster(?:ed)?|explicit|clean|bonus|edition"
                    + "|version|single|ep)\\b");
    private static final Pattern BRACKET_KEEP = Pattern.compile(
            "\\b(live|remix|acoustic|instrumental|karaoke|demo)\\b");
    private static final String FEAT_CLAUSE =
            "(?:\\s+(?:-\\s+)?(?:feat\\.?|ft\\.?|featuring)\\s+.+$"
                    + "|\\s+feat\\..+$)";
    private static final String DASH_VERSION =
            "\\s+-\\s+(?:single|ep|deluxe(?: edition)?"
                    + "|expanded(?: edition)?|anniversary(?: edition)?"
                    + "|special edition"
                    + "|bonus(?: track)?(?: edition| version)?"
                    + "|remaster(?:ed)?(?: \\d{4})?|explicit|clean"
                    + "|platinum edition|complete edition"
                    + "|standard edition|international version"
                    + "|album version|radio edit)$";

    private static String stripAccentsLower(String s) {
        // Hanya diakritik Latin yang dibuang; mark fonemik
        // Indic/Thai (vokal/tone) adalah identitas (B1).
        String n = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("[\\u0300-\\u036f\\u1ab0-\\u1aff"
                        + "\\u1dc0-\\u1dff\\u20d0-\\u20ff]", "");
        // Recompose so Hangul jamo become syllables again.
        return Normalizer.normalize(n, Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT)
                .replace('\u00a0', ' ')
                .replaceAll("[\"'’‘`]", "");
    }

    /** Remove bracketed feat/edition segments, keep the rest verbatim. */
    private static String stripBrackets(String s) {
        if (s.length() > 1000) s = s.substring(0, 1000);
        // Scan linear: regex kurung tak tertutup kuadratik
        // pada judul jahat "(a" berulang (B14).
        StringBuilder linear = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[') depth++;
            else if ((c == ')' || c == ']') && depth > 0) depth--;
            linear.append(c);
            if (depth > 20) return s;
        }
        Matcher m = BRACKET.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String seg = m.group();
            String inner = seg.substring(1, seg.length() - 1)
                    .toLowerCase(Locale.ROOT);
            if (inner.trim().matches("(19|20)\\d{2}")) {
                m.appendReplacement(sb, " ");
                continue;
            }
            // "[with Benj Pasek, ...]" on Aladdin 2019 is a
            // credit segment, not part of the release title;
            // keeping it made the exact 2019 album canon-differ
            // from the same title without the credit.
            boolean strip = (BRACKET_VERSION.matcher(inner).find()
                    || inner.trim().startsWith("with "))
                    && !BRACKET_KEEP.matcher(inner).find();
            m.appendReplacement(sb,
                    Matcher.quoteReplacement(strip ? " " : seg));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String stripTrailing(String s, boolean caseInsensitive) {
        String flags = caseInsensitive ? "(?i)" : "";
        for (int i = 0; i < 3; i++) {
            String next = s.replaceAll(flags + FEAT_CLAUSE, "")
                    .replaceAll(flags + DASH_VERSION, "").trim();
            if (next.equals(s)) break;
            s = next;
        }
        return s;
    }

    private static String punctToSpace(String s) {
        return s.replace("&", " and ").replace("\u200c", "")
                .replace("\u200d", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim()
                .replaceAll("\\s+", " ");
    }

    /** Strict form: accents/case/punctuation only, every word kept. */
    static String normRaw(String s) {
        if (s == null) return "";
        return punctToSpace(stripAccentsLower(s));
    }

    /** Canonical title/album form for identity matching and keys. */
    static String canonTitle(String s) {
        if (s == null) return "";
        String t = stripTrailing(stripBrackets(stripAccentsLower(s)),
                false);
        t = punctToSpace(t);
        t = (" " + t + " ").replace(" vol ", " volume ")
                .replace(" pt ", " part ").trim();
        if (t.startsWith("the ") && t.length() > 6) t = t.substring(4);
        // "Song Single" without the dash; never strip to empty.
        String noSuffix = t.replaceAll(" (single|ep)$", "");
        if (noSuffix.length() >= 2) t = noSuffix;
        return t.isEmpty() ? normRaw(s) : t;
    }

    /** Canonical artist form: featured credit dropped, collab kept. */
    static String canonArtist(String s) {
        if (s == null) return "";
        String t = stripBrackets(stripAccentsLower(s))
                .replaceAll(FEAT_CLAUSE, "");
        t = punctToSpace(t);
        // YouTube channel suffixes are not part of the artist name.
        String noSuffix = t.replaceAll(" (topic|vevo)$", "");
        if (noSuffix.length() >= 2) t = noSuffix;
        return t.isEmpty() ? normRaw(s) : t;
    }

    /** Legacy entry point (artist logo): canonical title form. */
    static String norm(String s) {
        return canonTitle(s);
    }

    /**
     * Lead artist as written: featured credit cut, then first name of
     * a collab list ("A, B & C" -> "A"). Only used as an extra query
     * term and a scored match tier, never as sole identity: the full
     * artist must still be compatible (see artistScore).
     */
    private static String firstArtistRaw(String artist) {
        if (artist == null) return "";
        String s = stripBrackets(artist)
                .replaceAll("(?i)" + FEAT_CLAUSE, "").trim();
        String[] parts = s.split("(?i)\\s*,\\s*|\\s*&\\s*|\\s+and\\s+"
                + "|\\s+x\\s+|\\s*×\\s*|\\s*\\+\\s*|\\s*;\\s*|\\s+/\\s+");
        for (String p : parts) {
            if (!p.trim().isEmpty()) return p.trim();
        }
        return s;
    }

    /** Artist as written minus featured credit, collab list kept. */
    private static String artistQueryTerm(String artist) {
        if (artist == null) return "";
        return stripBrackets(artist)
                .replaceAll("(?i)" + FEAT_CLAUSE, "")
                .replaceAll("\\s+", " ").trim();
    }

    /** Kredit paling khas untuk query judul persis:
     *  "Disney, Cast of Frozen 2 & Christophe Beck" ->
     *  Christophe Beck, bukan Disney yang generik.
     *  Hanya istilah pencarian; identitas tetap gerbang
     *  persis yang sama. */
    private static String distinctArtistRaw(String artist) {
        if (artist == null) return "";
        String s = stripBrackets(artist)
                .replaceAll("(?i)" + FEAT_CLAUSE, "").trim();
        String[] parts = s.split("(?i)\\s*,\\s*|\\s*&\\s*"
                + "|\\s+and\\s+|\\s+x\\s+|\\s*×\\s*"
                + "|\\s*\\+\\s*|\\s*;\\s*|\\s+/\\s+");
        String best = "";
        for (String partBox : parts) {
            String part = partBox.trim();
            if (part.isEmpty()) continue;
            String low = normRaw(part);
            if (low.equals("disney")
                    || isVariousCanon(low)
                    || castCore(low) != null
                    || low.startsWith("cast of ")
                    || low.startsWith("cast ")
                    || low.contains("soundtrack")
                    || low.equals("original cast")) {
                continue;
            }
            if (part.length() > best.length()) best = part;
        }
        return best.isEmpty() ? firstArtistRaw(artist) : best;
    }

    /** Search term: edition/feat noise removed, words/case kept. */
    private static String cleanTerm(String s) {
        if (s == null) return "";
        String t = stripTrailing(stripBrackets(s), true)
                .replaceAll("\\s+", " ").trim()
                .replaceAll("\\s+-$", "").trim();
        return t.isEmpty() ? s.trim() : t;
    }

    private static boolean hasNonAscii(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) > 127) return true;
        }
        return false;
    }

    /**
     * Title/track/album compatibility: 100 exact, 90 canonical,
     * 60 word-boundary prefix/suffix containment (YT "The ReVe
     * Festival 2022 - Feel My Rhythm" vs Apple "Feel My Rhythm"),
     * -1 otherwise. Containment needs a meaningful length so short
     * generic titles cannot swallow longer different ones.
     */
    private static int titleScore(String apple, String ours) {
        if (apple == null || ours == null) return -1;
        if (!normRaw(apple).isEmpty()
                && normRaw(apple).equals(normRaw(ours))) return 100;
        String a = canonTitle(apple), b = canonTitle(ours);
        if (a.isEmpty() || b.isEmpty()) return -1;
        if (a.equals(b)) return 90;
        String shorter = a.length() <= b.length() ? a : b;
        String longer = a.length() <= b.length() ? b : a;
        if ((shorter.length() >= 4
                || (shorter.length() >= 2 && hasNonAscii(shorter)))
                && (longer.startsWith(shorter + " ")
                        || longer.endsWith(" " + shorter))) {
            return 60;
        }
        return -1;
    }

    // v1.27.6: frasa soundtrack adalah deskriptor asal
    // rilisan, bukan identitas edisi. Distributor menulis
    // rilisan persis yang sama sebagai "Tangled (Original
    // Motion Picture Soundtrack)", "Tangled (Soundtrack
    // from the Motion Picture)" atau "Tangled" saja;
    // menolaknya sebelum editorialVideo/UPC dicek membuat
    // cover bergerak + barcode hilang. Normalisasi ini
    // hanya untuk identitas rilisan (releaseTitleScore,
    // editionMarkers, identityKey), bukan canonTitle umum:
    // judul lagu, logo artis, dan rilisan yang sudah tampil
    // tidak berubah. Judul yang isinya hanya deskriptor
    // itu sendiri tidak dikosongkan.
    // Beta v1.29.32 (Lemonade Mouth): daftar frasa persis
    // saja tidak cukup — "(Original TV Movie Soundtrack)"
    // tidak dikenal, skor judul jatuh ke containment 60
    // dan kandidat persis ditolak sebelum katalog. Kini
    // segmen kurung/dash/colon yang isinya HANYA kata asal
    // (original/tv/television/movie/motion/picture/film/
    // series/soundtrack/music/from/the/a/an/dll) adalah
    // deskriptor asal umum, bukan edisi, selama bentuknya
    // memang deskriptor (mengandung soundtrack, atau
    // from + karya layar, atau original + music/score).
    // Satu kata diskriminator saja di segmen yang sama
    // (bahasa, Deluxe, Live, Remix, nama versi seperti
    // Red/Taylor's, karaoke, dll) membuat segmen itu
    // bukan deskriptor murni: kata itu tetap identitas
    // edisi di editionMarkers dan sisa judulnya, jadi
    // kembaran bahasa/Deluxe/Live/Remix/versi bernama
    // tidak pernah disamakan dengan rilisan standar.
    // "Soundtrack Edition"/"Original Soundtrack Edition"
    // tetap edisi bernama (edition tidak dibuang), dan
    // "Original Version" tanpa soundtrack tetap versi.
    private static final String[] SOUNDTRACK_DESCRIPTORS = {
            "original motion picture soundtrack",
            "soundtrack from the motion picture",
            "motion picture soundtrack",
            "original soundtrack",
            "soundtrack version",
    };

    private static boolean isOriginWord(String w) {
        switch (w) {
            case "original": case "tv": case "television":
            case "movie": case "movies": case "motion":
            case "picture": case "pictures": case "film":
            case "films": case "series": case "soundtrack":
            case "ost": case "music": case "score":
            case "songs": case "song": case "from":
            case "the": case "a": case "an": case "of":
            case "and": case "inspired": case "by":
            case "for": case "album": case "game":
            case "anime": case "video":
            // Beta v1.29.34: platform asal adalah
            // deskriptor, bukan edisi ("Apple TV+
            // Original Soundtrack" vs "(Original
            // Soundtrack)" Mariah Carey). Platform
            // yang berlawanan tetap dibedakan
            // platformSets/releaseTitleScore.
            case "apple": case "netflix": case "disney":
            case "amazon": case "prime": case "hulu":
            case "hbo": case "max": case "peacock":
            case "paramount":
                return true;
            default:
                return false;
        }
    }

    /** Rentang kata asal [from,to) adalah deskriptor
     *  soundtrack/asal sungguhan, bukan sekadar kata asal
     *  lepas di judul utama ("The Movie", "Music"). */
    private static boolean originRunIsDescriptor(
            String[] words, int from, int to) {
        if (to - from < 1) return false;
        boolean soundtrack = false, fromWord = false;
        boolean original = false, music = false;
        boolean screen = false, motionPicture = false;
        for (int i = from; i < to; i++) {
            String w = words[i];
            if (w.equals("soundtrack") || w.equals("ost")) {
                soundtrack = true;
            }
            else if (w.equals("from")) fromWord = true;
            else if (w.equals("original")) original = true;
            else if (w.equals("music") || w.equals("score")) {
                music = true;
            } else if (w.equals("tv") || w.equals("television")
                    || w.equals("movie") || w.equals("movies")
                    || w.equals("film") || w.equals("films")
                    || w.equals("series")) {
                screen = true;
            }
            if (w.equals("motion") && i + 1 < to
                    && words[i + 1].equals("picture")) {
                motionPicture = true;
                screen = true;
            }
        }
        if (soundtrack) return true;
        if (to - from < 2) return false;
        boolean inspired = false, scoreWord = false;
        for (int i = from; i < to; i++) {
            if (words[i].equals("inspired")) inspired = true;
            if (words[i].equals("score")) scoreWord = true;
        }
        // "Film Score", "Music Inspired by the Film/
        // Series", "Songs Inspired by ..." juga asal.
        return (fromWord && (screen || music))
                || (original && music)
                || (motionPicture && music)
                || (scoreWord && screen)
                || (inspired && (music || screen));
    }

    /** Seluruh segmen (normRaw) hanya kata asal dan
     *  berbentuk deskriptor. "version" hanya boleh ikut
     *  sesudah soundtrack ("... Soundtrack Version");
     *  "edition" tidak pernah ikut. */
    private static boolean isOriginDescriptorSegment(
            String norm) {
        if (norm == null || norm.isEmpty()) return false;
        String[] words = norm.split(" ");
        int to = words.length;
        if (to > 1 && words[to - 1].equals("version")) {
            boolean soundtrack = false;
            for (int i = 0; i < to - 1; i++) {
                if (words[i].equals("soundtrack")) {
                    soundtrack = true;
                }
            }
            if (!soundtrack) return false;
            to--;
        }
        for (int i = 0; i < to; i++) {
            if (!isOriginWord(words[i])) return false;
        }
        return originRunIsDescriptor(words, 0, to);
    }

    private static boolean containsSoundtrackDescriptor(
            String canon) {
        if (canon == null || canon.isEmpty()) return false;
        String padded = " " + canon + " ";
        for (String phrase : SOUNDTRACK_DESCRIPTORS) {
            if (padded.contains(" " + phrase + " ")) return true;
        }
        String[] words = canon.split(" ");
        for (int i = 0; i < words.length; i++) {
            if (!isOriginWord(words[i])) continue;
            int j = i;
            while (j < words.length
                    && isOriginWord(words[j])) j++;
            if (originRunIsDescriptor(words, i, j)) {
                return true;
            }
            i = j - 1;
        }
        return false;
    }

    private static String stripSoundtrackPhrases(String canon) {
        String t = canon == null ? "" : canon;
        for (int i = 0; i < 4; i++) {
            String padded = " " + t + " ";
            String next = padded;
            for (String phrase : SOUNDTRACK_DESCRIPTORS) {
                next = next.replace(" " + phrase + " ", " ");
            }
            next = next.trim().replaceAll("\\s+", " ");
            // Beta v1.29.32: rentang kata asal umum yang
            // berbentuk deskriptor dibuang di mana pun
            // segmennya mendarat sesudah canon (akhir
            // judul kurung/dash, atau tengah sebelum
            // diskriminator seperti Deluxe/Live/bahasa
            // yang dipertahankan sebagai sisa). Rentang
            // maksimal saja: satu kata diskriminator di
            // dalamnya memutus rentang, jadi diskriminator
            // itu tidak ikut terbuang.
            if (!next.isEmpty()) {
                String[] words = next.split(" ");
                List<String> kept = new ArrayList<>();
                for (int w = 0; w < words.length; w++) {
                    if (!isOriginWord(words[w])) {
                        kept.add(words[w]);
                        continue;
                    }
                    int j = w;
                    while (j < words.length
                            && isOriginWord(words[j])) j++;
                    if (originRunIsDescriptor(words, w, j)) {
                        // "... Soundtrack Version" satu
                        // deskriptor; "edition" sesudahnya
                        // tetap edisi bernama.
                        if (j < words.length
                                && words[j].equals("version")) {
                            j++;
                        }
                        w = j - 1;
                    } else {
                        for (int k = w; k < j; k++) {
                            kept.add(words[k]);
                        }
                        w = j - 1;
                    }
                }
                StringBuilder joined = new StringBuilder();
                for (String word : kept) {
                    if (joined.length() > 0) {
                        joined.append(' ');
                    }
                    joined.append(word);
                }
                next = joined.toString();
            }
            if (next.equals(t)) break;
            t = next;
        }
        return t;
    }

    /** Platform yang disebut di segmen deskriptor
     *  judul. Satu sisi menyebut platform dan sisi
     *  lain tidak = deskriptor asal yang sama
     *  (Mariah); dua sisi menyebut platform berbeda
     *  = rilisan asal berbeda, tidak disamakan. */
    private static Set<String> platformSets(String raw) {
        Set<String> out = new HashSet<>();
        if (raw == null) return out;
        List<String> segments = new ArrayList<>();
        Matcher bm = BRACKET.matcher(raw);
        while (bm.find()) {
            String seg = bm.group();
            segments.add(seg.substring(1, seg.length() - 1));
        }
        String[] parts = BRACKET.matcher(raw)
                .replaceAll(" ").split("\\s+-\\s+|:\\s+");
        for (int i = 1; i < parts.length; i++) {
            segments.add(parts[i]);
        }
        for (String seg : segments) {
            for (String sub : seg.split("/", -1)) {
                String norm = normRaw(sub);
                if (!isOriginDescriptorSegment(norm)) {
                    continue;
                }
                String n = " " + norm + " ";
                if (n.contains(" apple ")) out.add("apple");
                if (n.contains(" netflix ")) {
                    out.add("netflix");
                }
                if (n.contains(" disney ")) {
                    out.add("disney");
                }
                if (n.contains(" amazon ")
                        || n.contains(" prime ")) {
                    out.add("amazon");
                }
                if (n.contains(" hulu ")) out.add("hulu");
                if (n.contains(" hbo ") || n.contains(" max ")) {
                    out.add("hbo-max");
                }
                if (n.contains(" peacock ")) {
                    out.add("peacock");
                }
                if (n.contains(" paramount ")) {
                    out.add("paramount");
                }
            }
        }
        return out;
    }

    private static boolean opposingPlatforms(
            String apple, String ours) {
        Set<String> a = platformSets(apple);
        Set<String> b = platformSets(ours);
        if (a.isEmpty() || b.isEmpty()) return false;
        for (String x : a) {
            if (b.contains(x)) return false;
        }
        return true;
    }

    /** Numeral sekuel: "Frozen II" = "Frozen 2",
     *  "Part II" = "Part 2"; angka berbeda tetap
     *  beda. Roman satu huruf hanya sesudah kata
     *  bagian (part/volume/chapter/book/act) supaya
     *  judul "V"/"X" tidak berubah jadi angka. */
    private static String normalizeSequelNumerals(
            String canon) {
        if (canon == null || canon.isEmpty()) return canon;
        String[] words = canon.split(" ");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < words.length; i++) {
            String w = words[i];
            String digit = null;
            if (i > 0) {
                switch (w) {
                    case "ii": digit = "2"; break;
                    case "iii": digit = "3"; break;
                    case "iv": digit = "4"; break;
                    case "vi": digit = "6"; break;
                    case "vii": digit = "7"; break;
                    case "viii": digit = "8"; break;
                    case "ix": digit = "9"; break;
                    case "xi": digit = "11"; break;
                    case "xii": digit = "12"; break;
                    case "v": case "x": {
                        String prev = words[i - 1];
                        if (prev.equals("part")
                                || prev.equals("volume")
                                || prev.equals("chapter")
                                || prev.equals("book")
                                || prev.equals("act")) {
                            digit = w.equals("v") ? "5" : "10";
                        }
                        break;
                    }
                    default: break;
                }
            }
            if (out.length() > 0) out.append(' ');
            out.append(digit == null ? w : digit);
        }
        return out.toString();
    }

    /** Frasa edisi di ekor tanpa kurung ("Album
     *  Deluxe Edition") bukan inti judul; markernya
     *  tetap di editionMarkers. */
    private static String stripTrailingEditionPhrase(
            String canon) {
        if (canon == null || canon.isEmpty()) return canon;
        String t = canon;
        for (int i = 0; i < 3; i++) {
            String next = t.replaceAll(
                    " (super deluxe|deluxe|expanded|extended"
                    + "|anniversary|limited|collectors"
                    + "|collector|ultimate|definitive|legacy"
                    + "|special|platinum|complete|standard"
                    + "|original|international|bonus)"
                    + "( edition| version)?$", "")
                    .replaceAll(
                    " (\\d{1,2}(st|nd|rd|th) anniversary)"
                    + "( edition| version)?$", "")
                    .replaceAll(
                    " ((19|20)\\d{2} )?remaster(ed)?"
                    + "( edition| version)?$", "")
                    .trim();
            if (next.equals(t) || next.isEmpty()) break;
            t = next;
        }
        return t.isEmpty() ? canon : t;
    }

    /** Inti judul rilisan sadar segmen: segmen kurung
     *  (termasuk sub-segmen slash) dan segmen dash/colon
     *  sesudah judul utama yang isinya hanya deskriptor
     *  asal dibuang sebelum canon, supaya judul inti yang
     *  kebetulan kata asal ("The Movie (Soundtrack)")
     *  tidak ikut terbuang rentang canon. Segmen berisi
     *  diskriminator dipertahankan utuh. */
    private static String releaseCoreTitle(String raw) {
        if (raw == null) return "";
        String t = raw;
        Matcher bm = BRACKET.matcher(t);
        StringBuffer sb = new StringBuffer();
        while (bm.find()) {
            String seg = bm.group();
            String inner = seg.substring(1, seg.length() - 1);
            List<String> kept = new ArrayList<>();
            for (String sub : inner.split("/", -1)) {
                if (!sub.trim().isEmpty()
                        && !isOriginDescriptorSegment(
                                normRaw(sub))) {
                    kept.add(sub.trim());
                }
            }
            String replacement = kept.isEmpty() ? " "
                    : seg.charAt(0)
                            + String.join("/", kept)
                            + seg.charAt(seg.length() - 1);
            bm.appendReplacement(sb,
                    Matcher.quoteReplacement(replacement));
        }
        bm.appendTail(sb);
        t = sb.toString();
        String[] parts = t.split("\\s+-\\s+|:\\s+", -1);
        if (parts.length > 1) {
            List<String> kept = new ArrayList<>();
            kept.add(parts[0]);
            for (int i = 1; i < parts.length; i++) {
                boolean descriptor = true;
                for (String sub : parts[i].split("/", -1)) {
                    if (!sub.trim().isEmpty()
                            && !isOriginDescriptorSegment(
                                    normRaw(sub))) {
                        descriptor = false;
                    }
                }
                if (!descriptor) kept.add(parts[i]);
            }
            t = String.join(" - ", kept);
        }
        String core = stripTrailingEditionPhrase(
                stripSoundtrackDescriptors(canonTitle(t)));
        core = normalizeSequelNumerals(core);
        return core.isEmpty()
                ? normalizeSequelNumerals(
                        stripTrailingEditionPhrase(
                                stripSoundtrackDescriptors(
                                        canonTitle(raw))))
                : core;
    }

    private static String stripSoundtrackDescriptors(
            String canon) {
        if (canon == null || canon.isEmpty()) return "";
        String t = stripSoundtrackPhrases(canon);
        while (t.endsWith(" soundtrack")
                && t.length() > " soundtrack".length()) {
            t = t.substring(0,
                    t.length() - " soundtrack".length()).trim();
        }
        // Judul yang hanya deskriptor ("Soundtrack",
        // "Original Soundtrack") adalah judul itu sendiri,
        // bukan deskriptor judul lain.
        return t.isEmpty() || t.equals("the") ? canon : t;
    }

    private static boolean hasSoundtrackDescriptorCanon(
            String canon) {
        return canon != null
                && (containsSoundtrackDescriptor(canon)
                        || canon.endsWith(" soundtrack"));
    }

    /** Frasa dasar bila seluruh judul adalah pengulangan
     *  persis frasa itu ("coklat stroberi coklat
     *  stroberi" -> "coklat stroberi"), selain itu "". */
    private static String repeatedPhraseBase(String stripped) {
        if (stripped == null || stripped.isEmpty()) return "";
        String[] words = stripped.split(" ");
        if (words.length < 2) return "";
        for (int baseLen = 1; baseLen <= words.length / 2;
                baseLen++) {
            if (words.length % baseLen != 0) continue;
            boolean repeated = true;
            for (int i = baseLen; i < words.length; i++) {
                if (!words[i].equals(words[i % baseLen])) {
                    repeated = false;
                    break;
                }
            }
            if (!repeated) continue;
            StringBuilder base = new StringBuilder();
            for (int i = 0; i < baseLen; i++) {
                if (base.length() > 0) base.append(' ');
                base.append(words[i]);
            }
            String out = base.toString();
            return out.length() >= 3 || hasNonAscii(out)
                    ? out : "";
        }
        return "";
    }

    /** Judul utama terulang di dalam kurung soundtrack:
     *  "Coklat Stroberi (Coklat Stroberi Original
     *  Soundtrack)" vs "Coklat Stroberi (Original
     *  Soundtrack)". Sesudah deskriptor dibuang sisi
     *  panjang adalah pengulangan persis judul sisi
     *  pendek. Hanya varian soundtrack; judul berulang
     *  biasa tanpa deskriptor bukan jalur ini. */
    private static boolean repeatedSoundtrackTitle(
            String apple, String ours) {
        if (apple == null || ours == null) return false;
        String aCanon = canonTitle(apple);
        String bCanon = canonTitle(ours);
        String a = stripSoundtrackDescriptors(aCanon);
        String b = stripSoundtrackDescriptors(bCanon);
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) {
            return false;
        }
        String aBase = repeatedPhraseBase(a);
        String bBase = repeatedPhraseBase(b);
        String aCore = aBase.isEmpty() ? a : aBase;
        String bCore = bBase.isEmpty() ? b : bBase;
        if (!aCore.equals(bCore)) return false;
        // Sisi yang terulang wajib membawa deskriptor
        // soundtrack, supaya album berjudul pengulangan
        // sungguhan tidak disamakan dengan judul pendek.
        return (!aBase.isEmpty()
                        && hasSoundtrackDescriptorCanon(aCanon))
                || (!bBase.isEmpty()
                        && hasSoundtrackDescriptorCanon(bCanon));
    }

    /**
     * Skor judul khusus identitas rilisan: 100 bentuk mentah
     * persis, 90 canon sama sesudah deskriptor soundtrack
     * dibuang dari kedua sisi, selain itu skor titleScore
     * biasa (60 containment tetap ditolak releaseScore).
     * Bentuk persis tetap menang atas varian deskriptor,
     * jadi kandidat yang sudah tampil tidak tergeser.
     * Judul utama terulang di kurung soundtrack juga 90,
     * tetapi releaseScore mewajibkan bukti persis penuh
     * (tipe/tahun/jumlah lagu/edisi + lagu katalog).
     */
    private static int releaseTitleScore(String apple,
                                         String ours) {
        if (apple == null || ours == null) return -1;
        if (!normRaw(apple).isEmpty()
                && normRaw(apple).equals(normRaw(ours))) {
            return 100;
        }
        if (opposingPlatforms(apple, ours)) return -1;
        String a = releaseCoreTitle(apple);
        String b = releaseCoreTitle(ours);
        if (!a.isEmpty() && a.equals(b)) return 90;
        if (repeatedSoundtrackTitle(apple, ours)) return 90;
        return titleScore(apple, ours);
    }

    /**
     * Artist compatibility, strict: -1 rejects the candidate outright
     * (a motion cover for the wrong artist is worse than a still one).
     * 100 exact canonical, 90 same collab members in any order,
     * 85 lead artist equals the other side's whole name (featured
     * credit on one side only), 70 same lead artist in two collabs,
     * 50 word-boundary name prefix ("Beyonce" / "Beyonce Knowles"),
     * 10 Various Artists (soundtracks; caller then demands an exact
     * title). No raw substring matching: "Ana" must not match
     * "Ananda".
     */
    /** Bentuk kredit kompilasi yang sama:
     *  Various Artists/Performers, V.A.,
     *  Soundtrack Artists. */
    private static boolean isVariousCanon(String canon) {
        return canon != null
                && (canon.equals("various artists")
                        || canon.equals("various artist")
                        || canon.equals("various")
                        || canon.equals("various performers")
                        || canon.equals("various performer")
                        || canon.equals("v a")
                        || canon.equals("va")
                        || canon.equals("soundtrack artists")
                        || canon.equals("soundtrack artist")
                        || canon.equals("all artists"));
    }

    private static Set<String> artistMembers(String artist) {
        Set<String> out = new HashSet<>();
        if (artist == null) return out;
        String clean = stripBrackets(artist)
                .replaceAll("(?i)" + FEAT_CLAUSE, "");
        for (String part : clean.split(
                "(?i)\\s*,\\s*|\\s*&\\s*|\\s+and\\s+"
                + "|\\s+x\\s+|\\s*×\\s*|\\s*\\+\\s*"
                + "|\\s*;\\s*|\\s+/\\s+")) {
            String member = canonArtist(part);
            if (member.length() >= 2
                    && !isVariousCanon(member)) {
                out.add(member);
            }
        }
        return out;
    }

    // Beta v1.29.31 (High School Musical): kredit cast
    // ditulis beda antar layanan untuk rilisan persis
    // yang sama — kita "High School Musical Cast &
    // Disney", Apple "The Cast of High School Musical"
    // — jadi artistScore -1, kandidat tidak pernah
    // dianggap lengkap/kuat (pencarian jalan terus
    // ~6 dtk) dan katalog menolaknya di semua
    // storefront. Bentuk cast dinormalisasi ke inti
    // karyanya: "X Cast", "Cast of X", "The Cast of X",
    // "X Original Cast", "Original Cast of X" (dan
    // "The Original Cast of X"). Inti wajib persis
    // sama: angka musim dan kata subjudul dipertahankan
    // ("high school musical 2" bukan "high school
    // musical", "frozen ii" bukan "frozen 2"), jadi
    // musim 1/2/3 tidak tertukar oleh normalisasi ini;
    // judul/tahun/jumlah lagu/bukti lagu katalog tetap
    // gerbang pemisahnya. Inti generik saja (Disney,
    // cast, original cast, broadway, studio, musical,
    // soundtrack, various) dan inti berisi kid/kids/
    // kidz (KIDZ BOP Kids pola Animal) bukan cast yang
    // bisa disamakan: Disney/cast generik saja tidak
    // pernah jadi bukti artis.
    private static String castCore(String canonMember) {
        if (canonMember == null) return null;
        String m = canonMember.trim();
        if (m.startsWith("the ")) m = m.substring(4).trim();
        String core = null;
        // Beta v1.29.34: "Cast Members of X",
        // "X Cast Members", "X Ensemble", dan
        // kualifikasi panggung/layar yang
        // membedakan ("Broadway Cast of X" inti
        // "x broadway", bukan "x" polos dan bukan
        // "x west end").
        String[] qualifiers = {"broadway", "west end",
                "studio", "film", "movie", "tv",
                "television", "original", "london",
                "new york"};
        for (String q : qualifiers) {
            if (m.startsWith(q + " cast of ")) {
                core = m.substring(
                        (q + " cast of ").length())
                        + " " + q;
                break;
            }
            if (m.startsWith(q + " ensemble of ")) {
                core = m.substring(
                        (q + " ensemble of ").length())
                        + " " + q;
                break;
            }
        }
        if (core == null && m.startsWith("cast members of ")) {
            core = m.substring("cast members of ".length());
        } else if (core == null
                && m.startsWith("original cast of ")) {
            core = m.substring("original cast of ".length());
        } else if (core == null && m.startsWith("cast of ")) {
            core = m.substring("cast of ".length());
        } else if (core == null
                && m.startsWith("ensemble of ")) {
            core = m.substring("ensemble of ".length());
        } else if (core == null
                && m.endsWith(" cast members")) {
            core = m.substring(0,
                    m.length() - " cast members".length());
        } else if (core == null
                && m.endsWith(" original cast")) {
            core = m.substring(0,
                    m.length() - " original cast".length());
        } else if (core == null && m.endsWith(" cast")) {
            core = m.substring(0, m.length() - " cast".length());
        } else if (core == null && m.endsWith(" ensemble")) {
            core = m.substring(0,
                    m.length() - " ensemble".length());
        }
        if (core == null) return null;
        core = core.trim();
        if (core.startsWith("the ")) {
            core = core.substring(4).trim();
        }
        if (core.length() < 2) return null;
        boolean hasLetter = false;
        for (int i = 0; i < core.length(); i++) {
            if (Character.isLetter(core.charAt(i))) {
                hasLetter = true;
                break;
            }
        }
        if (!hasLetter) return null;
        String padded = " " + core + " ";
        if (padded.contains(" cast ")
                || padded.contains(" kid ")
                || padded.contains(" kids ")
                || padded.contains(" kidz ")) {
            return null;
        }
        core = normalizeSequelNumerals(core);
        if (core.equals("ensemble")
                || core.equals("disney")
                || core.equals("various")
                || core.equals("various artists")
                || core.equals("original")
                || core.equals("studio")
                || core.equals("broadway")
                || core.equals("west end")
                || core.equals("film") || core.equals("movie")
                || core.equals("tv")
                || core.equals("television")
                || core.equals("soundtrack")
                || core.equals("musical")
                || core.equals("theatre")
                || core.equals("theater")) {
            return null;
        }
        return core;
    }

    /** Inti cast bersama kedua kredit, atau "" bila
     *  tidak ada anggota cast berinti persis sama. */
    private static String sharedCastCore(String apple,
                                         String ours) {
        Set<String> cores = new HashSet<>();
        for (String member : artistMembers(apple)) {
            String core = castCore(member);
            if (core != null) cores.add(core);
        }
        if (cores.isEmpty()) return "";
        for (String member : artistMembers(ours)) {
            String core = castCore(member);
            if (core != null && cores.contains(core)) {
                return core;
            }
        }
        return "";
    }

    /** Inti cast terikat judul album: inti album sama
     *  persis dengan inti cast, atau judul album adalah
     *  inti cast + kelanjutan (angka musim/subjudul di
     *  judul, mis. album "Descendants 2" kredit
     *  "Descendants Cast"). Sebaliknya inti cast yang
     *  lebih panjang dari judul (album "Frozen" kredit
     *  "Frozen 2 Cast") tidak terikat: itu cast sekuel,
     *  bukan cast album ini. */
    private static boolean castCoreBoundToAlbum(
            String core, String albumName) {
        if (core == null || core.isEmpty()
                || albumName == null || albumName.isEmpty()) {
            return false;
        }
        String albumCore = normalizeSequelNumerals(
                stripSoundtrackDescriptors(
                        canonTitle(albumName)));
        return albumCore.equals(core)
                || albumCore.startsWith(core + " ");
    }

    /** Skor artis dalam konteks rilisan yang dibuka:
     *  artistScore biasa, atau 80 bila kedua kredit
     *  cast berinti persis sama DAN inti itu terikat
     *  judul album kita/kandidat. Tanpa ikatan judul
     *  album cast tidak pernah menaikkan skor, jadi
     *  artistScore umum (logo/foto artis) tidak berubah
     *  dan cast karya lain tidak bisa meminjam cover/
     *  barcode album ini. Judul/tipe/edisi/tahun/
     *  jumlah lagu/rating dan bukti lagu katalog tetap
     *  wajib seperti sebelumnya. */
    /** Beta v1.29.36: romanisasi Korea beda spasi
     *  ("jung jaeil" vs "Jung Jae Il", "Kim Sungsoo"
     *  vs "Kim Sung Soo") adalah artis yang sama.
     *  Hanya kesetaraan penuh tanpa spasi (bukan
     *  awalan/substring), hanya konteks rilisan --
     *  canonArtist/kunci cache tidak berubah. */
    private static String compactArtist(String canon) {
        return canon == null ? ""
                : canon.replace(" ", "");
    }

    private static int artistScoreRelease(String apple,
                                          String appleAlbum,
                                          ReleaseIdentity id) {
        int as = artistScore(apple, id.artist);
        if (as >= 70) return as;
        String ca = compactArtist(canonArtist(apple));
        String cb = compactArtist(canonArtist(id.artist));
        if (ca.length() >= 5 && ca.equals(cb)) return 90;
        java.util.Set<String> ma = new java.util.HashSet<>();
        for (String m : artistMembers(apple)) {
            ma.add(compactArtist(m));
        }
        java.util.Set<String> mb = new java.util.HashSet<>();
        for (String m : artistMembers(id.artist)) {
            mb.add(compactArtist(m));
        }
        if (!ma.isEmpty() && !mb.isEmpty()
                && (mb.containsAll(ma)
                        || ma.containsAll(mb))) {
            return 80;
        }
        String core = sharedCastCore(apple, id.artist);
        if (core.isEmpty()) return as;
        if (castCoreBoundToAlbum(core, id.album)
                || castCoreBoundToAlbum(core, appleAlbum)) {
            return 80;
        }
        return as;
    }

    private static int artistScoreRelease(String apple,
                                          ReleaseIdentity id) {
        return artistScoreRelease(apple, "", id);
    }

    // Beta v1.29.32 (Lemonade Mouth): franchise sebagai
    // artis. YouTube Music mengkredit album soundtrack
    // dengan nama franchise-nya sendiri (album "Lemonade
    // Mouth", artis "Lemonade Mouth", 2011, 10 lagu),
    // Apple mengkredit pemerannya ("Bridgit Mendler,
    // Chris Brochu, Naomi Scott & Adam Hicks" pada
    // "Lemonade Mouth (Original TV Movie Soundtrack)").
    // Skor artis -1 dan artis lagu katalog pun nama
    // pemeran, jadi jalur provisional biasa (artis lagu
    // katalog cocok / anggota bersama) tidak pernah
    // membuktikannya. Bentuk ini HANYA provisional untuk
    // verifikasi katalog, dan hanya bila SEMUA identitas
    // lain persis: artis kita sama dengan inti judul
    // album kita DAN inti judul kandidat, skor judul
    // >=90 sesudah deskriptor asal, tipe sama persis,
    // edisi/bahasa sama persis, tahun persis sama,
    // jumlah lagu persis sama, rating tidak berbeda, dan
    // lagu yang diketahui benar-benar ditemukan di
    // katalog (catalogRejectReason, judul lagu >=90;
    // artis lagu katalog boleh nama pemeran). Di luar
    // itu bentuk franchise ditolak di releaseScore,
    // bukan dilonggarkan provisional umum: kembaran
    // 13 lagu, tahun/jumlah lagu selisih satu, tipe tak
    // tertulis, Deluxe/bahasa/karaoke, dan retry tanpa
    // bukti lagu tetap ditolak. Kredit anak/karaoke
    // (pola Animal/KIDZ BOP Kids) tidak pernah bentuk
    // ini, dan inti generik (Various/Disney/cast/
    // soundtrack) bukan franchise.
    private static String franchiseCore(
            String candName, String candArtist,
            ReleaseIdentity id) {
        if (id == null || id.album.isEmpty()
                || candName == null || candName.isEmpty()) {
            return "";
        }
        String core = id.franchiseCoreCache;
        if (core == null) {
            core = releaseCoreTitle(id.album);
            boolean generic = core.equals("various")
                    || core.equals("various artists")
                    || core.equals("disney")
                    || core.equals("cast")
                    || core.equals("original cast")
                    || core.equals("soundtrack")
                    || isOriginDescriptorSegment(core);
            boolean hasLetter = false;
            for (int i = 0; i < core.length(); i++) {
                if (Character.isLetter(core.charAt(i))) {
                    hasLetter = true;
                    break;
                }
            }
            if ((core.length() < 3 && !hasNonAscii(core))
                    || generic || !hasLetter
                    || !canonArtist(id.artist).equals(core)) {
                core = "";
            }
            id.franchiseCoreCache = core;
        }
        if (core.isEmpty()) return "";
        if (!releaseCoreTitle(candName).equals(core)) {
            return "";
        }
        // Kredit yang sudah cocok bukan provisional
        // franchise; jalur artis biasa yang menanganinya
        // tanpa gerbang persis tambahan ini.
        if (artistScoreRelease(candArtist, candName, id)
                >= 70) {
            return "";
        }
        // Kredit kidz/karaoke tetap bentuk franchise di
        // sini supaya releaseScore menolaknya outright;
        // franchiseArtistExact yang mengecualikannya,
        // bukan jalur provisional umum yang meminjamnya.
        return core;
    }

    private static boolean franchiseArtistExact(
            String candName, String candArtist,
            int candTrackCount, boolean candSingle,
            int candYear, int candExplicit,
            int titleScore, ReleaseIdentity id) {
        if (id == null || id.title.isEmpty()
                || titleScore < 90) {
            return false;
        }
        if (franchiseCore(candName, candArtist, id)
                .isEmpty()) {
            return false;
        }
        String candCanon = " " + canonArtist(candArtist)
                + " ";
        if (candCanon.contains(" kid ")
                || candCanon.contains(" kids ")
                || candCanon.contains(" kidz ")
                || candCanon.contains(" karaoke ")) {
            return false;
        }
        if (!id.edition.contains("karaoke")
                && editionMarkers(candName)
                        .contains("karaoke")) {
            return false;
        }
        if (id.type == TYPE_UNKNOWN
                || !typeCompatible(candName, candTrackCount,
                        candSingle, candYear, candExplicit,
                        titleScore, 70, id)) {
            return false;
        }
        if (!editionsEqual(editionMarkers(candName), id.edition)) {
            return false;
        }
        if (id.year <= 0 || candYear != id.year) {
            return false;
        }
        if (id.trackCount <= 0
                || candTrackCount != id.trackCount) {
            return false;
        }
        return !(id.explicitState >= 0 && candExplicit >= 0
                && candExplicit != id.explicitState);
    }

    /** Bentuk alias kredit untuk kunci cache persisten:
     *  anggota cast menjadi "cast:<inti>", anggota
     *  generik (Disney/Various) dibuang, anggota bernama
     *  dipertahankan terurut. "" bila tidak ada anggota
     *  cast (tidak ada alias). Alias hanya kunci
     *  tambahan dengan semua field identitas lain tetap
     *  persis di kuncinya; kandidat/UPC dari alias tetap
     *  dinilai ulang gerbang yang sama. */
    private static String artistAliasCanon(String artist) {
        if (artist == null) return "";
        List<String> parts = new ArrayList<>();
        boolean hasCast = false;
        for (String member : artistMembers(artist)) {
            String core = castCore(member);
            if (core != null) {
                parts.add("cast:" + core);
                hasCast = true;
            } else if (!member.equals("disney")
                    && !isVariousCanon(member)
                    && !member.equals("original cast")) {
                parts.add(member);
            }
        }
        if (!hasCast || parts.isEmpty()) return "";
        Collections.sort(parts);
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (out.length() > 0) out.append('+');
            out.append(part);
        }
        return out.toString();
    }

    private static int artistScore(String apple, String ours) {
        String a = canonArtist(apple), b = canonArtist(ours);
        if (a.isEmpty() || b.isEmpty()) return -1;
        if (isVariousCanon(a) || isVariousCanon(b)) {
            return 10;
        }
        if (a.equals(b)) return 100;
        // "The Beatles" = "Beatles" (kunci cache
        // tidak diubah, hanya skor artis).
        String aNoThe = a.startsWith("the ")
                && a.length() > 6 ? a.substring(4) : a;
        String bNoThe = b.startsWith("the ")
                && b.length() > 6 ? b.substring(4) : b;
        if (aNoThe.equals(bNoThe)) return 100;
        Set<String> ta = new HashSet<>(Arrays.asList(a.split(" ")));
        Set<String> tb = new HashSet<>(Arrays.asList(b.split(" ")));
        ta.remove("and");
        tb.remove("and");
        if (ta.size() >= 2 && ta.equals(tb)) return 90;
        // v1.27.9: kredit ramai soundtrack. YouTube Music
        // bisa menulis "Disney, Auli'i Cravalho & Dwayne
        // Johnson", Apple hanya "Auli'i Cravalho & Dwayne
        // Johnson" (Moana 2/Deluxe): anggota Apple adalah
        // subset persis kredit kita, tetapi firstArtist
        // beda (Disney vs Auli'i) sehingga dulu skor -1,
        // kandidat 0, lalu kunci negatif 2 jam. Subset
        // anggota persis (bukan substring/nama mirip)
        // skor 80; judul/tipe/edisi/tahun/jumlah lagu dan
        // bukti lagu katalog tetap wajib, artis lain
        // tanpa anggota sama (Animal KIDZ BOP) tetap -1.
        Set<String> ma = artistMembers(apple);
        Set<String> mb = artistMembers(ours);
        if (!ma.isEmpty() && !mb.isEmpty()
                && (mb.containsAll(ma) || ma.containsAll(mb))) {
            return 80;
        }
        String fa = canonArtist(firstArtistRaw(apple));
        String fb = canonArtist(firstArtistRaw(ours));
        if (!fa.isEmpty() && fa.equals(fb)
                && (fa.length() >= 2 || hasNonAscii(fa))) {
            return (a.equals(fa) || b.equals(fb)) ? 85 : 70;
        }
        String shorter = a.length() <= b.length() ? a : b;
        String longer = a.length() <= b.length() ? b : a;
        if (shorter.length() >= 3
                && longer.startsWith(shorter + " ")) return 50;
        // Inisial komposer ("J. Williams" vs "John
        // Williams"): hanya provisional 65, bukti
        // lagu katalog yang memutuskan; nama
        // belakang wajib persis dan panjang.
        String[] aw = aNoThe.split(" ");
        String[] bw = bNoThe.split(" ");
        if (aw.length == bw.length && aw.length >= 2) {
            boolean initialForm = false;
            boolean same = true;
            for (int i = 0; i < aw.length; i++) {
                if (aw[i].equals(bw[i])) continue;
                boolean aInit = aw[i].length() == 1
                        && bw[i].length() > 1
                        && bw[i].charAt(0) == aw[i].charAt(0);
                boolean bInit = bw[i].length() == 1
                        && aw[i].length() > 1
                        && aw[i].charAt(0) == bw[i].charAt(0);
                if (aInit || bInit) initialForm = true;
                else same = false;
            }
            String last = aw[aw.length - 1];
            if (same && initialForm && last.length() >= 3
                    && last.equals(bw[bw.length - 1])) {
                return 65;
            }
        }
        return -1;
    }

    // ---- release identity --------------------------------------------------
    //
    // Denny: cover bergerak pernah tidak sesuai judul Album/EP/Single.
    // Akarnya ada tiga: canonTitle membuang kata Single/EP/deluxe/dll,
    // kunci motion3 memakai hasil canon itu (Album, Single, EP dan
    // edisi lain bertitle sama berbagi satu file), dan kandidat
    // cadangan bertipe/edisi lain tetap dicoba bila rilisan persisnya
    // tidak punya editorialVideo. Identitas di bawah ini memisahkan
    // ketiganya; tidak cocok = cover diam, bukan cover rilisan lain.

    private static final int TYPE_UNKNOWN = 0;
    private static final int TYPE_ALBUM = 1;
    private static final int TYPE_SINGLE = 2;
    private static final int TYPE_EP = 3;

    private static final class ReleaseIdentity {
        String album = "", artist = "", title = "", meta = "";
        int type = TYPE_UNKNOWN;
        int year = 0;
        int trackCount = 0;
        Set<String> edition = new HashSet<>();
        boolean allowVariousNoTrack = false;
        // v1.29 kembaran explicit/clean: -1 tidak diketahui,
        // 0 clean, 1 explicit, dari rilisan yang dibuka
        // (flag item/lagu). Cover yang dibuka ikut sebagai
        // diskriminator cache supaya kembaran beda cover
        // tidak berbagi file/UPC.
        int explicitState = -1;
        String artwork = "";
        // Beta v1.29.32: memo inti franchise identitas
        // ini ("" = bukan bentuk franchise), dihitung
        // sekali walau dinilai untuk banyak kandidat.
        String franchiseCoreCache = null;
        // Beta v1.29.34: albumId MPRE rilisan yang
        // dibuka, kunci registry identitas terbukti.
        String albumId = "";
    }

    /** explicit/cleaned/notExplicit/contentRating -> -1/0/1. */
    private static int explicitStateOf(String s) {
        if (s == null) return -1;
        String v = s.trim().toLowerCase(Locale.ROOT);
        if (v.equals("explicit")) return 1;
        if (v.equals("clean") || v.equals("cleaned")
                || v.equals("notexplicit")) return 0;
        return -1;
    }

    /** Rating dari segmen judul "(Explicit
     *  Version)"/"(Clean)" bila flag belum ada. */
    private static int titleExplicitState(String name) {
        if (name == null) return -1;
        Matcher bm = BRACKET.matcher(name);
        while (bm.find()) {
            String seg = bm.group();
            String inner = normRaw(
                    seg.substring(1, seg.length() - 1));
            if (inner.equals("explicit")
                    || inner.equals("explicit version")
                    || inner.equals("explicit edition")) {
                return 1;
            }
            if (inner.equals("clean")
                    || inner.equals("clean version")
                    || inner.equals("clean edition")) {
                return 0;
            }
        }
        return -1;
    }

    private static int markerType(String name) {
        if (name == null) return TYPE_UNKNOWN;
        String n = " " + normRaw(name) + " ";
        if (Pattern.compile("\\b(single)\\b").matcher(n).find()
                && Pattern.compile("(?i)(-|\\(|\\[)\\s*single\\b")
                        .matcher(name).find()) return TYPE_SINGLE;
        if (Pattern.compile("(?i)(-|\\(|\\[)\\s*ep\\b")
                .matcher(name).find()) return TYPE_EP;
        return TYPE_UNKNOWN;
    }

    /**
     * Edition words only count inside a bracket/dash/colon segment
     * or as a trailing word, never as ordinary title words:
     * "Special" or "Live" inside a main title is not an edition,
     * and counting it rejected the exact release when the other
     * side wrote the title without that word. A named edition
     * phrase ("Best Weekend Ever Edition", "Taylor's Version")
     * keeps its full phrase, so it cannot pass as the standard
     * release. Explicit/clean are not edition identity; they are
     * rating twins of the same release (explicitBonus orders them).
     */
    // Beta v1.29.22: bahasa adalah identitas edisi.
    // "Mandarin Chinese Original Motion Picture
    // Soundtrack" dulu edisi=[] sama seperti versi
    // Inggris, jadi kandidat Inggris bisa lolos
    // containment judul untuk album Mandarin (dan
    // sebaliknya). Marker bahasa hanya dari segmen
    // kurung/dash/colon (atau sisa sesudah deskriptor
    // soundtrack dibuang), bukan kata bahasa di judul
    // utama. Mandarin Chinese dan Chinese Version
    // disamakan ke lang:chinese; English Version
    // lang:english (jalur International mengenalinya).
    private static final String[][] LANGUAGE_MARKERS = {
            {"brazilian portuguese", "lang:pt-br"},
            {"european portuguese", "lang:pt-pt"},
            {"portugues brasileiro", "lang:pt-br"},
            {"latin american spanish", "lang:es-latam"},
            {"castilian spanish", "lang:es-es"},
            {"mandarin chinese", "lang:chinese"},
            {"mandarin", "lang:chinese"},
            {"chinese", "lang:chinese"},
            {"cantonese", "lang:cantonese"},
            {"japanese", "lang:japanese"},
            {"korean", "lang:korean"},
            {"english", "lang:english"},
            {"french", "lang:french"},
            {"spanish", "lang:spanish"},
            {"espanol", "lang:spanish"},
            {"german", "lang:german"},
            {"portuguese", "lang:portuguese"},
            {"italian", "lang:italian"},
            {"dutch", "lang:dutch"},
            {"polish", "lang:polish"},
            {"hindi", "lang:hindi"},
            {"thai", "lang:thai"},
            {"vietnamese", "lang:vietnamese"},
            {"indonesian", "lang:indonesian"},
            {"bahasa indonesia", "lang:indonesian"},
            {"indonesia", "lang:indonesian"},
            {"deutsch", "lang:german"},
            {"francais", "lang:french"},
            {"nederlands", "lang:dutch"},
            {"portugues", "lang:portuguese"},
            {"italiano", "lang:italian"},
            {"turkce", "lang:turkish"},
            {"polski", "lang:polish"},
            {"malay", "lang:malay"},
            {"tagalog", "lang:tagalog"},
            {"filipino", "lang:tagalog"},
            {"arabic", "lang:arabic"},
            {"turkish", "lang:turkish"},
            {"russian", "lang:russian"},
            {"ukrainian", "lang:ukrainian"},
            {"czech", "lang:czech"},
            {"hungarian", "lang:hungarian"},
            {"romanian", "lang:romanian"},
            {"greek", "lang:greek"},
            {"hebrew", "lang:hebrew"},
            {"persian", "lang:persian"},
            {"farsi", "lang:persian"},
            {"urdu", "lang:urdu"},
            {"bengali", "lang:bengali"},
            {"tamil", "lang:tamil"},
            {"telugu", "lang:telugu"},
            {"marathi", "lang:marathi"},
            {"punjabi", "lang:punjabi"},
            {"kannada", "lang:kannada"},
            {"malayalam", "lang:malayalam"},
            {"gujarati", "lang:gujarati"},
            {"swedish", "lang:swedish"},
            {"norwegian", "lang:norwegian"},
            {"danish", "lang:danish"},
            {"finnish", "lang:finnish"},
            {"icelandic", "lang:icelandic"},
            {"croatian", "lang:croatian"},
            {"serbian", "lang:serbian"},
            {"bulgarian", "lang:bulgarian"},
            {"slovak", "lang:slovak"},
            {"slovenian", "lang:slovenian"},
            {"lithuanian", "lang:lithuanian"},
            {"latvian", "lang:latvian"},
            {"estonian", "lang:estonian"},
            {"catalan", "lang:catalan"},
            {"basque", "lang:basque"},
            {"galician", "lang:galician"},
            {"welsh", "lang:welsh"},
            {"irish", "lang:irish"},
            {"sinhala", "lang:sinhala"},
            {"nepali", "lang:nepali"},
            {"khmer", "lang:khmer"},
            {"lao", "lang:lao"},
            {"burmese", "lang:burmese"},
            {"mongolian", "lang:mongolian"},
            {"georgian", "lang:georgian"},
            {"armenian", "lang:armenian"},
            {"azerbaijani", "lang:azerbaijani"},
            {"kazakh", "lang:kazakh"},
            {"uzbek", "lang:uzbek"},
            {"swahili", "lang:swahili"},
            {"yoruba", "lang:yoruba"},
            {"igbo", "lang:igbo"},
            {"hausa", "lang:hausa"},
            {"amharic", "lang:amharic"},
    };

    private static void addLanguageMarkers(Set<String> out,
                                           String norm) {
        if (norm == null || norm.isEmpty()) return;
        String n = " " + norm + " ";
        boolean qualified = n.contains(
                        " brazilian portuguese ")
                || n.contains(" european portuguese ")
                || n.contains(" portugues brasileiro ")
                || n.contains(" latin american spanish ")
                || n.contains(" castilian spanish ")
                || n.contains(" mandarin chinese ");
        for (String[] lang : LANGUAGE_MARKERS) {
            if (qualified && (lang[1].equals(
                            "lang:portuguese")
                    || lang[1].equals("lang:spanish")
                    || lang[0].equals("chinese"))) {
                continue;
            }
            if (n.contains(" " + lang[0] + " ")) {
                // Beta v1.29.36: satu segmen bisa
                // memuat dua bahasa ("Chinese and
                // English Version") -- keduanya
                // identitas edisi.
                out.add(lang[1]);
            }
        }
    }

    /** Kesetaraan edisi dengan bentuk tertulis
     *  beda yang tidak membedakan rilisan:
     *  anniversary polos vs bernomor, remaster
     *  polos vs ber-tahun, portuguese polos vs
     *  pt-br/pt-pt, spanish polos vs es-latam/
     *  es-es. Bentuk berkualifikasi dua-duanya
     *  (10th vs 20th, 2011 vs 2023, pt-br vs
     *  pt-pt) tetap beda. */
    private static boolean editionsEqual(
            Set<String> a, Set<String> b) {
        if (a == null || b == null) return a == b;
        if (a.equals(b)) return true;
        Set<String> x = new HashSet<>(a);
        Set<String> y = new HashSet<>(b);
        String[][] families = {
                {"anniversary", "anniversary:"},
                {"remaster", "remaster:"},
                {"lang:portuguese", "lang:pt-"},
                {"lang:spanish", "lang:es-"},
        };
        for (String[] fam : families) {
            boolean xPlain = x.remove(fam[0]);
            boolean yPlain = y.remove(fam[0]);
            boolean xQual = false, yQual = false;
            for (String m : x) {
                if (m.startsWith(fam[1])) xQual = true;
            }
            for (String m : y) {
                if (m.startsWith(fam[1])) yQual = true;
            }
            if ((xPlain && yQual) || (yPlain && xQual)) {
                x.removeIf(m -> m.startsWith(fam[1]));
                y.removeIf(m -> m.startsWith(fam[1]));
            } else {
                if (xPlain) x.add(fam[0]);
                if (yPlain) y.add(fam[0]);
            }
        }
        return x.equals(y);
    }

    private static Set<String> editionMarkers(String name) {
        Set<String> out = new HashSet<>();
        if (name == null) return out;
        List<String> segments = new ArrayList<>();
        Matcher bm = BRACKET.matcher(name);
        while (bm.find()) {
            String seg = bm.group();
            segments.add(seg.substring(1, seg.length() - 1));
        }
        String noBrackets = BRACKET.matcher(name).replaceAll(" ");
        String[] parts = noBrackets.split("\\s+-\\s+|:\\s+");
        // parts[0] is the main title; only dash/colon suffixes
        // after it can carry an edition marker.
        for (int i = 1; i < parts.length; i++) segments.add(parts[i]);
        String[][] groups = {
                {"deluxe", "deluxe"}, {"expanded", "expanded"},
                {"extended", "extended"},
                {"limited", "limited"},
                {"collector", "collectors"},
                {"collectors", "collectors"},
                {"ultimate", "ultimate"},
                {"definitive", "definitive"},
                {"legacy", "legacy"},
                {"anniversary", "anniversary"},
                {"remaster", "remaster"}, {"remastered", "remaster"},
                {"bonus", "bonus"}, {"special", "special"},
                {"platinum", "platinum"}, {"complete", "complete"},
                {"standard", "standard"},
                {"international", "international"},
                {"live", "live"}, {"remix", "remix"},
                {"acoustic", "acoustic"},
                {"instrumental", "instrumental"},
                {"karaoke", "karaoke"}, {"demo", "demo"},
                {"acapella", "acapella"}, {"sped", "sped"},
                {"slowed", "slowed"}, {"nightcore", "nightcore"},
                {"orchestral", "orchestral"},
                {"stripped", "stripped"},
                {"unplugged", "unplugged"},
        };
        Set<String> genericEdition = new HashSet<>(Arrays.asList(
                "deluxe", "expanded", "extended",
                "anniversary", "special", "super",
                "platinum", "complete", "standard", "international",
                "bonus", "limited", "collector", "collectors",
                "ultimate", "definitive", "legacy", "edition",
                "version", "remaster", "remastered",
                // "soundtrack" generik hanya di samping kata
                // edisi generik lain ("Soundtrack Deluxe
                // Edition"); "Soundtrack Edition" saja tetap
                // bernama lewat pengecualian di bawah.
                "soundtrack"));
        // v1.27.6: segmen slash adalah beberapa deskriptor
        // dalam satu kurung, sama seperti kurung terpisah:
        // "(Original Motion Picture Soundtrack/Deluxe
        // Edition)" = deskriptor soundtrack + Deluxe saja
        // (Moana 2 Deluxe; edisi standar tetap beda karena
        // marker deluxe-nya), dan "(From \"...\"/Soundtrack
        // Version)" = asal soundtrack saja, bukan edisi
        // bernama (single Descendants; "(Red Version)" di
        // kurung sebelahnya tetap diskriminator). Slash di
        // judul utama tidak ikut: hanya segmen kurung/
        // dash/colon di atas yang dipecah.
        List<String> expanded = new ArrayList<>();
        for (String seg : segments) {
            for (String sub : seg.split("/", -1)) {
                if (!sub.trim().isEmpty()) expanded.add(sub);
            }
        }
        for (String seg : expanded) {
            String norm0 = normRaw(seg);
            if (norm0.isEmpty()) continue;
            // Asal soundtrack tanpa slash pemisah, mis.
            // "From X Soundtrack Version": keterangan asal,
            // bukan edisi; nama film di dalamnya (yang bisa
            // mengandung kata live/dll) bukan diskriminator.
            if (norm0.startsWith("from ")
                    && containsSoundtrackDescriptor(norm0)) {
                continue;
            }
            // Beta v1.29.32: segmen yang isinya hanya kata
            // asal deskriptor ("Original TV Movie
            // Soundtrack", "Music from the Television
            // Series", "Soundtrack Version") bukan
            // identitas edisi. Segmen yang juga memuat
            // bahasa/Deluxe/Live/Remix/nama versi tidak
            // lolos cek ini dan dinilai di bawah dari
            // sisanya, jadi diskriminator itu tetap edisi.
            if (isOriginDescriptorSegment(norm0)) continue;
            String norm = stripSoundtrackPhrases(norm0);
            if (norm.isEmpty()) continue;
            // "(Explicit Version)"/"(Clean)" adalah
            // rating, bukan edisi bernama; rating
            // dibedakan explicitState.
            if (norm.equals("explicit")
                    || norm.equals("clean")
                    || norm.equals("explicit version")
                    || norm.equals("clean version")
                    || norm.equals("explicit edition")
                    || norm.equals("clean edition")) {
                continue;
            }
            if (norm.equals("standard edition")
                    || norm.equals("original edition")
                    || norm.equals("standard version")) {
                out.add("standard");
                continue;
            }
            // Bahasa dari sisa sesudah deskriptor
            // soundtrack ("mandarin chinese") dan dari
            // frasa versi bahasa utuh ("chinese
            // version", "french version").
            addLanguageMarkers(out, norm);
            if (norm0.endsWith(" version")) {
                addLanguageMarkers(out, norm0);
            }
            if ((norm.equals("edition") && !norm0.equals(norm))
                    || norm0.equals("soundtrack edition")) {
                // "Original Soundtrack Edition" /
                // "Soundtrack Edition" adalah nama edisi,
                // bukan deskriptor + edisi generik: tetap
                // beda dari rilisan standar.
                out.add("named:" + norm0);
                continue;
            }
            // Sisa sesudah deskriptor dibuang yang seluruhnya
            // kata edisi generik (".../Deluxe Edition" tanpa
            // slash, "Soundtrack Deluxe Edition") dinilai
            // dari sisanya saja. Bila masih ada kata bernama
            // (Red, Taylor's, Japanese, Live), segmen dinilai
            // utuh seperti sebelumnya supaya diskriminator
            // itu tidak ikut terbuang bersama deskriptornya.
            boolean genericOnly = true;
            for (String w : norm.split(" ")) {
                if (!genericEdition.contains(w)
                        && !w.equals("soundtrack")
                        && !w.matches("\\d{4}")
                        && !w.matches("\\d{1,2}(st|nd|rd|th)")) {
                    genericOnly = false;
                    break;
                }
            }
            String judged = genericOnly ? norm : norm0;
            String n = " " + judged + " ";
            boolean superDeluxe =
                    n.contains(" super deluxe ");
            if (superDeluxe) out.add("superdeluxe");
            for (String[] g : groups) {
                if (superDeluxe && g[1].equals("deluxe")) {
                    continue;
                }
                if (n.contains(" " + g[0] + " ")) out.add(g[1]);
            }
            // Anniversary bernomor dan remaster
            // ber-tahun adalah identitasnya sendiri.
            Matcher ann = Pattern.compile(
                    "\\b(\\d{1,2})(st|nd|rd|th) anniversary\\b")
                    .matcher(judged);
            if (ann.find()) {
                out.remove("anniversary");
                out.add("anniversary:" + ann.group(1));
            }
            Matcher rem = Pattern.compile(
                    "\\b((?:19|20)\\d{2}) remaster(?:ed)?\\b"
                    + "|\\bremaster(?:ed)? ((?:19|20)\\d{2})\\b")
                    .matcher(judged);
            if (rem.find()) {
                out.remove("remaster");
                out.add("remaster:" + (rem.group(1) != null
                        ? rem.group(1) : rem.group(2)));
            }
            if (judged.endsWith(" edition")
                    || judged.endsWith(" version")) {
                String[] words = judged.split(" ");
                boolean named = false;
                for (String w : words) {
                    if (!genericEdition.contains(w)
                            && !w.matches("\\d{4}")
                            && !w.matches(
                                    "\\d{1,2}(st|nd|rd|th)")) {
                        named = true;
                    }
                }
                boolean languageNamed = false;
                for (String m : out) {
                    if (m.startsWith("lang:")) {
                        languageNamed = true;
                    }
                }
                if (named && !languageNamed) {
                    out.add("named:" + judged);
                }
                else if (judged.matches("version \\d+")) {
                    out.add("named:" + judged);
                }
                // "Deluxe Version" == "Deluxe Edition":
                // frasa edisi generik tidak menambah marker
                // version terpisah (B9).
            }
            // Beta v1.29.36: segmen kurung/dash yang
            // bukan deskriptor asal/feat/rating/tahun/
            // tipe adalah diskriminator bernama --
            // "(Red)", "(Edition 2)", "(2024 Version)",
            // "(Live at Wembley)" tidak boleh lolos
            // containment sebagai rilisan standar.
            boolean featSeg = judged.startsWith("feat ")
                    || judged.startsWith("ft ")
                    || judged.startsWith("featuring ")
                    || judged.startsWith("with ");
            boolean plainSeg = judged.matches("\\d{4}")
                    || judged.equals("single")
                    || judged.equals("ep")
                    || judged.equals("album");
            boolean hasLang = false;
            for (String m : out) {
                if (m.startsWith("lang:")) hasLang = true;
            }
            if (!featSeg && !plainSeg && !hasLang
                    && !judged.contains("anniversary")
                    && !judged.contains("remaster")) {
                boolean allGeneric = true;
                for (String w : judged.split(" ")) {
                    if (!genericEdition.contains(w)
                            && !w.equals("soundtrack")) {
                        allGeneric = false;
                        break;
                    }
                }
                boolean liveLike = judged.contains("live")
                        || judged.contains("remix")
                        || judged.contains("acoustic")
                        || judged.contains("instrumental")
                        || judged.contains("karaoke");
                if (!allGeneric
                        && (liveLike
                                || !judged.endsWith(" edition")
                                && !judged.endsWith(
                                        " version")
                                || judged.matches(
                                        ".*\\d.*"))) {
                    // Segmen bernama polos / live ber-
                    // venue / versi bernomor: nama
                    // penuhnya identitas. Frasa
                    // "<nama> Version/Edition" sudah
                    // ditangani named di atas.
                    boolean alreadyNamed = false;
                    for (String m : out) {
                        if (m.startsWith("named:")) {
                            alreadyNamed = true;
                        }
                    }
                    if (!alreadyNamed) {
                        out.add("named:" + judged);
                    }
                }
            }
        }
        // Ekor tanpa kurung/dash: "Album Deluxe",
        // "Album Deluxe Edition", "Album Super
        // Deluxe", "Album 10th Anniversary Edition",
        // "Album 2011 Remaster", "Album Limited
        // Edition" sama seperti bentuk kurungnya.
        String raw = normRaw(name);
        for (String[] g : groups) {
            if (raw.endsWith(" " + g[0])
                    && !raw.endsWith(" super deluxe")) {
                out.add(g[1]);
            }
        }
        String[] rawWords = raw.split(" ");
        if (rawWords.length >= 2) {
            int from = Math.max(0, rawWords.length - 4);
            StringBuilder tail = new StringBuilder();
            for (int i = from; i < rawWords.length; i++) {
                if (tail.length() > 0) tail.append(' ');
                tail.append(rawWords[i]);
            }
            String tailNorm = tail.toString();
            boolean tailEdition = tailNorm.endsWith(" edition")
                    || tailNorm.endsWith(" version")
                    || tailNorm.endsWith(" deluxe")
                    || tailNorm.endsWith(" expanded")
                    || tailNorm.endsWith(" extended")
                    || tailNorm.endsWith(" anniversary")
                    || tailNorm.endsWith(" remaster")
                    || tailNorm.endsWith(" remastered");
            if (tailEdition) {
                String n = " " + tailNorm + " ";
                boolean superDeluxe =
                        n.contains(" super deluxe ");
                if (superDeluxe) {
                    out.add("superdeluxe");
                    out.remove("deluxe");
                }
                for (String[] g : groups) {
                    if (superDeluxe
                            && g[1].equals("deluxe")) {
                        continue;
                    }
                    if (n.contains(" " + g[0] + " ")
                            && (tailNorm.endsWith(" edition")
                                    || tailNorm.endsWith(
                                            " version")
                                    || tailNorm.endsWith(
                                            " " + g[0]))) {
                        out.add(g[1]);
                    }
                }
                Matcher ann = Pattern.compile(
                        "\\b(\\d{1,2})(st|nd|rd|th)"
                        + " anniversary\\b").matcher(tailNorm);
                if (ann.find()) {
                    out.remove("anniversary");
                    out.add("anniversary:" + ann.group(1));
                }
                Matcher rem = Pattern.compile(
                        "\\b((?:19|20)\\d{2})"
                        + " remaster(?:ed)?\\b")
                        .matcher(tailNorm);
                if (rem.find()) {
                    out.remove("remaster");
                    out.add("remaster:" + rem.group(1));
                }
                if (tailNorm.endsWith("standard edition")
                        || tailNorm.endsWith(
                                "original edition")) {
                    out.add("standard");
                }
                // Beta v1.29.36: ekor tanpa kurung
                // "Album Mandarin Chinese Version" /
                // "Album Taylor's Version" sama seperti
                // bentuk kurungnya.
                if (tailNorm.endsWith(" version")
                        || tailNorm.endsWith(" edition")) {
                    int before = out.size();
                    addLanguageMarkers(out, tailNorm);
                    boolean langAdded = out.size() > before;
                    String[] tw = tailNorm.split(" ");
                    if (!langAdded && tw.length >= 2) {
                        String prev = tw[tw.length - 2];
                        boolean genericPrev =
                                genericEdition.contains(prev)
                                || prev.equals("soundtrack")
                                || prev.equals("explicit")
                                || prev.equals("clean")
                                || prev.equals("anniversary")
                                || prev.equals("remaster")
                                || prev.equals("remastered");
                        if (!genericPrev) {
                            String namedTail = prev + " "
                                    + tw[tw.length - 1];
                            if (prev.equals("s")
                                    && tw.length >= 3) {
                                namedTail = tw[tw.length - 3]
                                        + " s "
                                        + tw[tw.length - 1];
                            }
                            boolean already = false;
                            for (String m : out) {
                                if (m.startsWith("named:")) {
                                    already = true;
                                }
                            }
                            if (!already) {
                                out.add("named:"
                                        + namedTail);
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    private static ReleaseIdentity releaseIdentity(String album,
                                                   String artist,
                                                   String title,
                                                   String meta) {
        ReleaseIdentity id = new ReleaseIdentity();
        id.album = InnerTube.cleanAlbumText(
                album == null ? "" : album.trim(), "");
        id.artist = InnerTube.cleanArtistText(
                artist == null ? "" : artist.trim(), "");
        id.title = title == null ? "" : title.trim();
        id.meta = meta == null ? "" : meta.trim();
        id.type = markerType(id.album);
        if (id.type == TYPE_UNKNOWN) {
            // Meta tidak selalu mulai dengan tipe: bentuk
            // "EP • 2024", "BABYMONSTER • EP • 2024", dan
            // "2024 • EP • 7 lagu" semuanya harus terbaca.
            // Hanya segmen utuh yang dihitung, bukan kata
            // "album/ep/single" di tengah nama artis/judul.
            for (String seg : id.meta.split(
                    "\\u2022|\\u00b7|\\s+-\\s+|:")) {
                String t = normRaw(seg);
                if ("single".equals(t)) id.type = TYPE_SINGLE;
                else if ("ep".equals(t)) id.type = TYPE_EP;
                else if ("album".equals(t)) id.type = TYPE_ALBUM;
                if (id.type != TYPE_UNKNOWN) break;
            }
        }
        Matcher ym = Pattern.compile("\\b(19|20)\\d{2}\\b")
                .matcher(id.meta);
        if (ym.find()) id.year = Integer.parseInt(ym.group());
        Matcher cm = Pattern.compile(
                "(?i)\\b(\\d{1,3})\\s+(lagu|tracks?|songs?)\\b")
                .matcher(id.meta);
        if (cm.find()) id.trackCount = Integer.parseInt(cm.group(1));
        id.edition = editionMarkers(id.album);
        id.explicitState = titleExplicitState(id.album);
        return id;
    }

    private static int candidateType(String collectionName,
                                     int trackCount, boolean isSingle) {
        int marked = markerType(collectionName);
        if (marked != TYPE_UNKNOWN) return marked;
        if (isSingle || trackCount == 1) return TYPE_SINGLE;
        return TYPE_ALBUM;
    }

    /**
     * v1.27.6 poin 5 (WILD KATSEYE): layanan bisa beda
     * label untuk rilisan persis yang sama — YouTube Music
     * "Single • 2026 • 6 lagu", Apple "WILD - EP" 6 lagu
     * (SIS juga; pola SQUARE UP/KILL THIS LOVE). Label
     * Single dan EP hanya boleh saling diterima bila
     * semuanya membuktikan rilisan yang sama: kandidat
     * berpenanda eksplisit tipe lawannya (bukan album tak
     * bertanda), jumlah lagu kita >1 dan persis sama,
     * tahun persis sama, artis cocok (bukan provisional),
     * judul+edisi sudah lolos di releaseScore, dan judul
     * lagu diketahui supaya catalogMatches tetap wajib
     * membuktikan lagu itu ada di rilisan kandidat —
     * retry tanpa bukti lagu tidak memakai jalur ini.
     * Single 1 lagu asli vs EP setitle tetap ditolak
     * (jumlah beda), varian WILD 8-11 lagu tetap ditolak,
     * Album vs EP/Single tidak diubah.
     */
    private static boolean crossSingleEp(String appleName,
                                         int appleTrackCount,
                                         boolean appleSingle,
                                         int appleYear,
                                         int artistScore,
                                         ReleaseIdentity id) {
        if (id.title.isEmpty() || artistScore < 70) return false;
        if (id.trackCount <= 1
                || appleTrackCount != id.trackCount) {
            return false;
        }
        if (id.year <= 0 || appleYear != id.year) return false;
        int marked = markerType(appleName);
        if (id.type == TYPE_SINGLE) return marked == TYPE_EP;
        if (id.type == TYPE_EP) {
            return marked == TYPE_SINGLE || appleSingle;
        }
        return false;
    }

    /** Beta v1.29.36 (Squid Game): label tipe layanan
     *  bisa salah untuk rilisan panjang -- kita
     *  "Single • 2021 • 20 lagu", Apple Album 20 lagu
     *  judul/artis/tahun/edisi persis. Album vs
     *  Single/EP hanya diterima bila jumlah lagu
     *  identik >=8 (di bawah itu Single/EP vs Album
     *  bisa produk berbeda sungguhan), tahun persis,
     *  judul >=90, edisi sama, artis cocok, rating
     *  tidak beda, dan lagu diketahui untuk bukti
     *  katalog. Single asli 1 lagu setitle tetap
     *  ditolak jumlah lagu; musim/sekuel dibedakan
     *  judul inti + tahun. */
    private static boolean crossAlbumLabel(String appleName,
            int appleTrackCount, boolean appleSingle,
            int appleYear, int appleExplicit,
            int titleScore, int artistScore,
            ReleaseIdentity id) {
        if (id.title.isEmpty() || titleScore < 90
                || artistScore < 70) return false;
        int ct = candidateType(appleName, appleTrackCount,
                appleSingle);
        boolean oneAlbum = (ct == TYPE_ALBUM)
                != (id.type == TYPE_ALBUM);
        if (!oneAlbum || id.type == TYPE_UNKNOWN) {
            return false;
        }
        if (id.trackCount < 8
                || appleTrackCount != id.trackCount) {
            return false;
        }
        if (id.year <= 0 || appleYear != id.year) {
            return false;
        }
        if (id.explicitState >= 0 && appleExplicit >= 0
                && appleExplicit != id.explicitState) {
            return false;
        }
        return editionsEqual(editionMarkers(appleName),
                id.edition);
    }

    private static boolean typeCompatible(String appleName,
            int appleTrackCount, boolean appleSingle,
            int appleYear, int appleExplicit,
            int titleScore, int artistScore,
            ReleaseIdentity id) {
        int ct = candidateType(appleName, appleTrackCount,
                appleSingle);
        if (id.type == TYPE_UNKNOWN || ct == id.type) {
            return true;
        }
        boolean unmarkedEp = id.type == TYPE_EP
                && ct == TYPE_ALBUM
                && markerType(appleName) == TYPE_UNKNOWN
                && appleTrackCount > 1
                && appleTrackCount <= 7;
        return unmarkedEp
                || crossSingleEp(appleName, appleTrackCount,
                        appleSingle, appleYear,
                        artistScore, id)
                || crossAlbumLabel(appleName,
                        appleTrackCount, appleSingle,
                        appleYear, appleExplicit,
                        titleScore, artistScore, id);
    }

    /**
     * v1.29.19 (Coco): YouTube Music can carry the Deluxe
     * track listing under the plain title (Coco 53 tracks,
     * no "Deluxe" in our title; Apple names that exact
     * 53-track release Deluxe Edition, the plain release
     * has 38). A candidate whose ONLY extra edition
     * marker is "deluxe" is provisional only when title
     * score >=90, type is stated and identical, track
     * count is identical (>1), year is known both sides
     * within one year (Coco ours 2017, Deluxe 2018), and
     * a known track title lets catalogMatches prove that
     * song is on the candidate. Any other edition
     * difference (special/regional/language/anniversary,
     * or our title already naming an edition the
     * candidate lacks) stays rejected, and a no-track
     * retry never uses this path.
     */
    private static boolean deluxeSameListing(String appleName,
                                             int appleTrackCount,
                                             boolean appleSingle,
                                             int appleYear,
                                             int titleScore,
                                             ReleaseIdentity id) {
        if (id.title.isEmpty() || titleScore < 90) return false;
        Set<String> cand = editionMarkers(appleName);
        if (editionsEqual(cand, id.edition)) return false;
        Set<String> extra = new HashSet<>(cand);
        extra.removeAll(id.edition);
        Set<String> missing = new HashSet<>(id.edition);
        missing.removeAll(cand);
        if (!missing.isEmpty() || extra.size() != 1
                || !extra.contains("deluxe")) {
            return false;
        }
        if (id.type == TYPE_UNKNOWN
                || candidateType(appleName, appleTrackCount,
                        appleSingle) != id.type) {
            return false;
        }
        if (id.trackCount <= 1
                || appleTrackCount != id.trackCount) {
            return false;
        }
        return id.year > 0 && appleYear > 0
                && Math.abs(appleYear - id.year) <= 1;
    }


    /**
     * Beta v1.29.19 (Hunchback International): YouTube
     * Music names the plain English soundtrack
     * "International Version" while Apple lists the same
     * 16-track 1996 release with no edition marker (or
     * English Version). Only our sole "international"
     * marker may be absent on the candidate, and only
     * with title >=90, identical stated type, identical
     * track count (>1), identical year, and a known song
     * for catalogMatches proof. Language editions
     * (French/Polish/etc.) keep their named markers and
     * stay rejected.
     */
    private static boolean internationalSameListing(
            String appleName, int appleTrackCount,
            boolean appleSingle, int appleYear,
            int titleScore, ReleaseIdentity id) {
        if (id.title.isEmpty() || titleScore < 90) return false;
        if (!id.edition.equals(
                Collections.singleton("international"))) {
            return false;
        }
        Set<String> cand = editionMarkers(appleName);
        if (!cand.isEmpty()
                && !cand.equals(Collections.singleton(
                        "lang:english"))) {
            return false;
        }
        if (id.type == TYPE_UNKNOWN
                || candidateType(appleName, appleTrackCount,
                        appleSingle) != id.type) {
            return false;
        }
        return id.trackCount > 1
                && appleTrackCount == id.trackCount
                && id.year > 0 && appleYear == id.year;
    }

    /** Beta v1.29.34: "Standard/Original Edition"
     *  vs judul polos dan "Extended" vs "Expanded"
     *  hanya provisional dengan semua identitas
     *  lain persis (judul>=90, tipe, tahun, jumlah
     *  lagu >1, rating tidak beda, lagu diketahui
     *  untuk bukti katalog). Edisi lain tetap
     *  penanda yang membedakan. */
    private static boolean editionVariantSameListing(
            String appleName, int appleTrackCount,
            boolean appleSingle, int appleYear,
            int appleExplicit, int titleScore,
            ReleaseIdentity id) {
        if (id.title.isEmpty() || titleScore < 90) {
            return false;
        }
        Set<String> cand = editionMarkers(appleName);
        if (editionsEqual(cand, id.edition)) return false;
        Set<String> extra = new HashSet<>(cand);
        extra.removeAll(id.edition);
        Set<String> missing = new HashSet<>(id.edition);
        missing.removeAll(cand);
        boolean standardOnly =
                (extra.equals(Collections.singleton(
                                "standard"))
                        && missing.isEmpty())
                || (missing.equals(Collections.singleton(
                                "standard"))
                        && extra.isEmpty());
        boolean extendedExpanded =
                (extra.equals(Collections.singleton(
                                "extended"))
                        && missing.equals(
                                Collections.singleton(
                                        "expanded")))
                || (extra.equals(Collections.singleton(
                                "expanded"))
                        && missing.equals(
                                Collections.singleton(
                                        "extended")));
        if (!standardOnly && !extendedExpanded) {
            return false;
        }
        if (id.type == TYPE_UNKNOWN
                || candidateType(appleName, appleTrackCount,
                        appleSingle) != id.type) {
            return false;
        }
        if (id.explicitState >= 0 && appleExplicit >= 0
                && appleExplicit != id.explicitState) {
            return false;
        }
        return id.trackCount > 1
                && appleTrackCount == id.trackCount
                && id.year > 0 && appleYear == id.year;
    }

    /**
     * Beta v1.29.19 (Hunchback Studio Cast): services
     * disagree on the year of the identical release
     * (ours 2015, Apple 1999) while title, artist, type,
     * edition and track count are all exact. A year gap
     * >1 is provisional only then: title score 100,
     * artist >=70, identical stated type, identical
     * edition, identical track count (>1), and a known
     * song that catalogMatches must actually find (an
     * incomplete track page is not proof for this path).
     */
    private static boolean yearDiffSameListing(
            String appleName, String appleArtist,
            int appleTrackCount, boolean appleSingle,
            int appleYear, int titleScore,
            ReleaseIdentity id) {
        if (id.title.isEmpty() || titleScore < 100) return false;
        if (artistScoreRelease(appleArtist, appleName, id) < 70) {
            return false;
        }
        if (!editionsEqual(editionMarkers(appleName), id.edition)) {
            return false;
        }
        if (id.type == TYPE_UNKNOWN
                || candidateType(appleName, appleTrackCount,
                        appleSingle) != id.type) {
            return false;
        }
        return id.trackCount > 1
                && appleTrackCount == id.trackCount
                && id.year > 0 && appleYear > 0
                && Math.abs(appleYear - id.year) > 1;
    }

    /**
     * Strict release identity score, or -1 to reject. Title must be
     * exact or canon-equal (no prefix/suffix containment), type and
     * edition words must agree, and a known year must agree within
     * one year (storefront/timezone release dates straddle New
     * Year; different versions are years apart, e.g. Aladdin 1992
     * vs 2019). Track count only scores: search, catalog and
     * YouTube Music disagree by a track on the same release.
     *
     * Artist credit is the one provisional field. Soundtracks and
     * compilations credit composers or Various Artists while the
     * player knows the song artist (Prince Ali: Will Smith vs
     * Alan Menken et al.; Barbie: Dua Lipa vs Various Artists), so
     * rejecting on album artist alone left those exact releases
     * still. A mismatch therefore scores low and survives only
     * when a known track title lets catalogMatches verify that
     * track, and in the player its artist, on this release.
     *
     * When the type is not stated (the player knows album,
     * artist and song, but no Album/EP/Single meta), an
     * Album, EP or Single candidate may survive only with a
     * known track title for catalog verification; rejecting
     * every EP/Single there left BABYMONS7ER still in the
     * player although its exact EP has motion artwork.
     * fetchMotion refuses to guess when the best tier holds
     * more than one type. An EP
     * whose Apple name carries no "- EP" marker is classified
     * Album by default; that unmarked small collection is accepted
     * for a stated EP, while an explicitly marked EP/Single is
     * never accepted for a stated Album/Single of another type.
     * The one stated-type exception is crossSingleEp above:
     * a marked EP for a stated multi-track Single (or the
     * reverse) only with identical track count and year,
     * a matching artist, and a known track title for
     * catalog proof (WILD/SIS KATSEYE).
     */
    private static int releaseScore(String appleName, String appleArtist,
                                    int appleTrackCount, boolean appleSingle,
                                    int appleYear, ReleaseIdentity id) {
        return releaseScore(appleName, appleArtist, appleTrackCount,
                appleSingle, appleYear, -1, id);
    }

    private static int releaseScore(String appleName, String appleArtist,
                                    int appleTrackCount, boolean appleSingle,
                                    int appleYear, int appleExplicit,
                                    ReleaseIdentity id) {
        String ours = !id.album.isEmpty() ? id.album : id.title;
        // v1.27.6: deskriptor soundtrack dinormalisasi di
        // kedua sisi (releaseTitleScore), jadi "Aladdin",
        // "Aladdin (Original Motion Picture Soundtrack)"
        // dan "Tangled (Soundtrack from the Motion
        // Picture)" adalah judul rilisan yang sama; tipe,
        // edisi, tahun, dan bukti lagu katalog di bawah
        // tetap wajib dan tidak dilonggarkan.
        // v1.29: containment judul (60) hanya kandidat
        // provisional bila SEMUA identitas lain persis
        // (artis cocok, edisi sama, tipe sama, tahun sama,
        // jumlah lagu sama) dan judul lagu diketahui untuk
        // bukti katalog: 뛰어(JUMP) vs JUMP, In Your Area
        // pendek vs judul tour panjang, judul Jepang/Hanja
        // varian. Tanpa bukti lagu tetap ditolak, dan skor
        // 60 tidak pernah menggeser kandidat 90/100.
        int ts = releaseTitleScore(appleName, ours);
        int as = artistScoreRelease(appleArtist, appleName, id);
        // Kembaran explicit/clean: rating yang dibuka
        // diketahui dan kandidat ratingnya beda = rilisan
        // kembar lain, bukan rilisan ini (DEADLINE hitam
        // explicit vs pink clean, BORN PINK, ARIRANG).
        if (id.explicitState >= 0 && appleExplicit >= 0
                && appleExplicit != id.explicitState) {
            return -1;
        }
        // Beta v1.29.32: bentuk franchise-sebagai-artis
        // hanya provisional bila semua identitas lain
        // persis (franchiseArtistExact); bentuk yang
        // sama tetapi tahun/jumlah lagu/tipe/edisi
        // meleset, tanpa lagu diketahui, atau kredit
        // kidz/karaoke ditolak di sini dan tidak boleh
        // lolos lewat provisional umum, Deluxe polos,
        // International, atau tahun-beda di bawah.
        // Lagu diketahui tetap wajib ditemukan katalog.
        if (!franchiseCore(appleName, appleArtist, id)
                .isEmpty()
                && !franchiseArtistExact(appleName,
                        appleArtist, appleTrackCount,
                        appleSingle, appleYear,
                        appleExplicit, ts, id)) {
            return -1;
        }
        // v1.29.7 poin 3: judul soundtrack terulang
        // (Coklat Stroberi) hanya provisional seperti
        // containment: tipe, tahun, jumlah lagu, dan
        // edisi wajib persis sama dan judul lagu wajib
        // diketahui supaya catalogMatches membuktikan
        // lagu itu ada di rilisan kandidat. Artis kita
        // Various Artists vs kredit nama penyanyi di
        // katalog tetap provisional (skor 10) dan hanya
        // lolos lewat bukti lagu katalog itu; retry
        // tanpa bukti lagu tetap ditolak, edisi/tahun/
        // jumlah lagu tetangga tidak pernah dipinjam.
        if (ts >= 90 && repeatedSoundtrackTitle(appleName, ours)) {
            boolean repeatedProof = !id.title.isEmpty()
                    && editionsEqual(editionMarkers(appleName), id.edition)
                    && id.type != TYPE_UNKNOWN
                    && typeCompatible(appleName,
                            appleTrackCount, appleSingle,
                            appleYear, appleExplicit, ts, as,
                            id)
                    && id.year > 0 && appleYear == id.year
                    && id.trackCount > 0
                    && appleTrackCount == id.trackCount;
            if (!repeatedProof) return -1;
        }
        if (ts < 90) {
            int ct0 = candidateType(appleName, appleTrackCount,
                    appleSingle);
            boolean containmentProof = ts >= 60
                    && !id.title.isEmpty() && as >= 70
                    && editionsEqual(editionMarkers(appleName), id.edition)
                    && id.type != TYPE_UNKNOWN
                    && typeCompatible(appleName,
                            appleTrackCount, appleSingle,
                            appleYear, appleExplicit, ts, as,
                            id)
                    && id.year > 0
                    && (appleYear == 0 || appleYear == id.year)
                    && id.trackCount > 0
                    && appleTrackCount == id.trackCount;
            if (!containmentProof) return -1;
        }
        boolean artistProvisional = as < 70;
        if (artistProvisional && id.title.isEmpty()) {
            // Retry barcode Various Artists tanpa bukti lagu
            // hanya bila semua identitas lain persis:
            // judul penuh, artis Various Artists di kedua
            // sisi, tipe, tahun, dan jumlah lagu. Ini bukan
            // pelonggaran umum untuk artis provisional.
            String appleCanonArtist = canonArtist(appleArtist);
            String ourCanonArtist = canonArtist(id.artist);
            boolean bothVarious =
                    isVariousCanon(appleCanonArtist)
                    && isVariousCanon(ourCanonArtist);
            boolean strictVarious = id.allowVariousNoTrack
                    && bothVarious && ts >= 90
                    && id.type != TYPE_UNKNOWN
                    && typeCompatible(appleName,
                            appleTrackCount, appleSingle,
                            appleYear, appleExplicit, ts, as,
                            id)
                    && id.year > 0 && appleYear == id.year
                    && id.trackCount > 0
                    && appleTrackCount == id.trackCount;
            if (!strictVarious) return -1;
        }
        boolean deluxeListing = deluxeSameListing(appleName,
                appleTrackCount, appleSingle, appleYear, ts, id);
        boolean intlListing = internationalSameListing(
                appleName, appleTrackCount, appleSingle,
                appleYear, ts, id);
        boolean variantListing = editionVariantSameListing(
                appleName, appleTrackCount, appleSingle,
                appleYear, appleExplicit, ts, id);
        if (!editionsEqual(editionMarkers(appleName), id.edition)
                && !deluxeListing && !intlListing
                && !variantListing) return -1;
        int ct = candidateType(appleName, appleTrackCount, appleSingle);
        boolean crossType = false;
        if (id.type != TYPE_UNKNOWN) {
            crossType = ct != id.type && typeCompatible(
                    appleName, appleTrackCount, appleSingle,
                    appleYear, appleExplicit, ts, as, id);
            if (ct != id.type && !crossType) {
                return -1;
            }
        } else if (!id.album.isEmpty() && id.title.isEmpty()) {
            // Tanpa judul lagu tidak ada bukti katalog untuk
            // membedakan EP/Single dari Album setitle sama.
            if (ct != TYPE_ALBUM) return -1;
        }
        // v1.27.8: jumlah lagu hanya skor untuk selisih
        // satu lagu (DRIP 10 vs 9). Selisih >1 adalah
        // produk lain (WILD Single 6 lagu vs varian 1/8-11
        // lagu): kandidat seperti itu tidak boleh
        // terverifikasi sebagai rilisan persis, mengunci
        // definitif, atau menyumbang editorial/UPC.
        if (id.trackCount > 0 && appleTrackCount > 0
                && Math.abs(appleTrackCount - id.trackCount) > 1) {
            return -1;
        }
        boolean yearDiffListing = yearDiffSameListing(
                appleName, appleArtist, appleTrackCount,
                appleSingle, appleYear, ts, id);
        if (id.year > 0 && appleYear > 0
                && Math.abs(appleYear - id.year) > 1
                && !yearDiffListing) {
            return -1;
        }
        int score = ts * 10 + Math.max(as, 0);
        if (artistProvisional) score -= 30;
        // Kandidat label silang tidak pernah menggeser
        // kandidat bertipe persis yang sudah tampil.
        if (crossType) score -= 3;
        // Deluxe berjudul polos di sisi kita tidak pernah
        // menggeser kandidat beredisi persis.
        if (deluxeListing) score -= 4;
        if (intlListing) score -= 4;
        if (variantListing) score -= 4;
        if (yearDiffListing) score -= 4;
        if (id.type != TYPE_UNKNOWN) score += 5;
        if (id.year > 0 && appleYear == id.year) score += 6;
        else if (id.year > 0 && appleYear > 0) score -= 6;
        if (id.trackCount > 0 && appleTrackCount > 0) {
            int diff = Math.abs(appleTrackCount - id.trackCount);
            score += diff == 0 ? 6 : diff == 1 ? 2
                    : -Math.min(10, diff);
        }
        return score;
    }

    private static int releaseYear(String releaseDate) {
        if (releaseDate == null || releaseDate.length() < 4) return 0;
        try { return Integer.parseInt(releaseDate.substring(0, 4)); }
        catch (Throwable t) { return 0; }
    }

    // ---- HTTP --------------------------------------------------------------

    private static final class Http {
        final int code; // 0 = network failure / timeout
        final String body;
        Http(int code, String body) { this.code = code; this.body = body; }
    }

    private static Http getHttp(String url, String bearer, int maxBytes) {
        return getHttp(url, bearer, maxBytes, 10000, 15000);
    }

    private static Http getHttp(String url, String bearer, int maxBytes,
                                int connectMs, int readMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
            // v1.29.5 percepat muat: katalog JSON terkompresi
            // jauh lebih kecil di jaringan.
            c.setRequestProperty("Accept-Encoding", "gzip");
            if (bearer != null && !bearer.isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + bearer);
                c.setRequestProperty("Origin", "https://music.apple.com");
            }
            int code = c.getResponseCode();
            if (code != 200) return new Http(code, "");
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) {
                in = new GZIPInputStream(in);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            long deadline = System.currentTimeMillis() + 30000;
            while ((n = in.read(buf)) > 0) {
                if (System.currentTimeMillis() > deadline) {
                    in.close();
                    return new Http(0, "");
                }
                out.write(buf, 0, n);
                if (out.size() > maxBytes) {
                    in.close();
                    return new Http(0, "");
                }
            }
            in.close();
            return new Http(code, out.toString("UTF-8"));
        } catch (Throwable t) {
            if (c != null) c.disconnect();
            return new Http(0, "");
        }
        // Sukses: stream ditutup penuh tanpa disconnect
        // supaya koneksi dipakai ulang permintaan berikut
        // (v1.29.5 percepat muat).
    }

    /** One retry for network/5xx blips; never for 4xx (incl. 429). */
    private static Http getHttpRetry(String url, String bearer,
                                     int maxBytes) {
        Http h = getHttp(url, bearer, maxBytes);
        if (h.code == 0 || h.code >= 500) {
            try { Thread.sleep(400); } catch (Throwable ignored) {}
            h = getHttp(url, bearer, maxBytes);
        }
        return h;
    }

    /** Beta v1.29.26: panggilan katalog (album/search)
     *  timeout lebih pendek dan TIDAK diulang saat
     *  timeout/jaringan putus (kode 0): mengulang
     *  storefront lambat menggandakan waktu tunggu batch
     *  paralel, padahal storefront lain tetap dicek dan
     *  hasil parsial tidak dikunci negatif (buka
     *  berikutnya mencoba lagi). 5xx tetap diulang
     *  sekali; 4xx (termasuk 429) tidak pernah. */
    private static Http getHttpCatalog(String url, String bearer) {
        Http h = getHttp(url, bearer, 512 * 1024, 8000, 12000);
        if (h.code >= 500) {
            try { Thread.sleep(400); } catch (Throwable ignored) {}
            h = getHttp(url, bearer, 512 * 1024, 8000, 12000);
        }
        return h;
    }

    /** Beta v1.29.27: pencarian iTunes timeout pendek
     *  dan tidak diulang saat macet/jaringan putus.
     *  Query lain/storefront lain masih bisa menemukan
     *  kandidat; mengulang query macet hanya menahan
     *  jalur cepat dan fallback. 5xx diulang sekali. */
    private static Http getHttpSearch(String url) {
        Http h = getHttp(url, null, 1024 * 1024, 5000, 7000);
        if (h.code >= 500) {
            try { Thread.sleep(300); } catch (Throwable ignored) {}
            h = getHttp(url, null, 1024 * 1024, 5000, 7000);
        }
        return h;
    }

    private static String get(String url, String bearer, int maxBytes) {
        return getHttp(url, bearer, maxBytes).body;
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); }
        catch (Throwable t) { return s; }
    }

    // ---- motion album artwork -------------------------------------------

    /**
     * v1.7.2 (Denny): motion artwork as a LOCAL mp4 file.
     * Root cause v1.7.1 tidak bergerak di HP: editorialVideo is
     * HLS v7 fMP4 (EXT-X-MAP + byte ranges); Android MediaPlayer
     * (NuPlayer) cannot play that playlist, while BitChord uses
     * ExoPlayer. The variant playlist points at ONE fragmented
     * mp4 via byte ranges, so download init+segments (ranges)
     * concatenated to cache and play the file looped instead.
     * Callback receives the file path, or "" for still cover.
     *
     * Cache identity (motion13; motion12/11/10/9/8/7/6 positive
     * files migrated): raw release title (Single/EP/edition
     * words kept) + full artist + stated type/year/track-count.
     * Album, Single, EP and other editions with the same base title
     * therefore never share a file. The key moved from motion5 so
     * failed entries cached by the player EP/Single rejection and
     * the definitive misclassification do not keep exact releases
     * still after this fix.
     */
    public static void motionFile(Context ctx, String album,
                                  String artist, String title,
                                  Callback cb) {
        motionFile(ctx, album, artist, title, "", cb);
    }

    /**
     * True bila pref "dataSaver" aktif dan sedang di
     * data seluler (bukan Wi-Fi/ethernet).
     */
    public static boolean motionBlockedByDataSaver(Context ctx) {
        // Semantik sama persis streaming hemat data:
        // pref "dataSaver" aktif DAN di data seluler.
        // Wi-Fi/ethernet normal; tanpa jaringan file
        // cache yang sudah ada tetap boleh jalan.
        try {
            return AudioFx.dataSaverOnMobile(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void motionFile(Context ctx, String album,
                                  String artist, String title,
                                  String meta, Callback cb) {
        motionFile(ctx, album, artist, title, meta, -1, "", cb);
    }

    public static void motionFile(Context ctx, String album,
                                  String artist, String title,
                                  String meta, int explicitState,
                                  String artwork, Callback cb) {
        motionFile(ctx, album, artist, title, meta,
                explicitState, artwork, true, cb);
    }

    /** diagForeground=false untuk lookup latar:
     *  lookup tetap jalan, tetapi diagnostik album yang
     *  sedang dibuka tidak ditimpa. */
    public static void motionFile(Context ctx, String album,
                                  String artist, String title,
                                  String meta, int explicitState,
                                  String artwork,
                                  boolean diagForeground,
                                  Callback cb) {
        motionFileInternal(ctx, album, artist, title, meta,
                explicitState, artwork,
                diagForeground ? 1 : 0, "", "", cb);
    }

    /** Halaman album: diagnostik album+barcode, dan
     *  file terbukti diikat ke albumId rilisan ini
     *  supaya pemutar lagu apa pun dari album yang
     *  sama langsung ikut (Beta v1.29.29). */
    public static void motionFileForAlbum(
            Context ctx, String album, String artist,
            String title, String meta, int explicitState,
            String artwork, String albumId, Callback cb) {
        motionFileInternal(ctx, album, artist, title, meta,
                explicitState, artwork, 1, albumId, "", cb);
    }

    /** Pemutar: diagnostik sendiri yang digabung ke
     *  Diagnostik pemutaran, terikat lagu/videoId yang
     *  sedang diputar; tidak menimpa diagnostik album. */
    public static void motionFileForPlayer(
            Context ctx, String album, String artist,
            String title, String meta, int explicitState,
            String artwork, String albumId, String videoId,
            boolean foreground, Callback cb) {
        motionFileInternal(ctx, album, artist, title, meta,
                explicitState, artwork, 2, albumId,
                videoId, foreground, cb);
    }

    /** Hasil gerbang pemutar yang tidak sampai lookup
     *  (offline/file gagal diputar) tetap tercatat
     *  terikat videoId di Diagnostik pemutaran. */
    public static void recordPlayerMotionGate(
            Context ctx, String album, String artist,
            String title, int explicitState, String albumId,
            String videoId, String outcome) {
        ReleaseIdentity identity =
                releaseIdentity(album, artist, title, "");
        identity.explicitState = explicitState >= 0
                ? explicitState
                : identity.explicitState;
        Diag diag = new Diag();
        diag.player = true;
        diag.albumId = albumId == null ? "" : albumId.trim();
        diag.videoId = videoId == null ? "" : videoId.trim();
        diag.source = outcome;
        diag.download = "tidak diunduh";
        diag.setStage("selesai gerbang pemutar");
        String albumPart = album != null
                && !album.trim().isEmpty()
                ? normRaw(album) : normRaw(title);
        String key = "motion18:" + albumPart + "|"
                + canonArtist(artist) + "|" + identity.type
                + "|" + identity.year + "|"
                + identity.trackCount + "|"
                + identity.explicitState;
        diag.diagSeq = beginPlayerMotionDiag(
                key + "|" + diag.videoId);
        diag.diagKey = key + "|" + diag.videoId;
        recordMotionDiag(ctx, key, identity, outcome, diag);
    }

    private static void motionFileInternal(
            Context ctx, String album, String artist,
            String title, String meta, int explicitState,
            String artwork, int diagMode, String albumId,
            String videoId, Callback cb) {
        motionFileInternal(ctx, album, artist, title, meta,
                explicitState, artwork, diagMode, albumId,
                videoId, diagMode != 0, cb);
    }

    private static void motionFileInternal(
            Context ctx, String album, String artist,
            String title, String meta, int explicitState,
            String artwork, int diagMode, String albumId,
            String videoId, boolean foreground,
            Callback cb) {
        final boolean diagForeground = diagMode != 0;
        appCtx = ctx.getApplicationContext();
        warmTokenAsync();
        final ReleaseIdentity identity =
                releaseIdentity(album, artist, title, meta);
        identity.explicitState = explicitState >= 0
                ? explicitState
                : identity.explicitState;
        identity.artwork = artwork == null ? "" : artwork;
        final Diag diag = new Diag();
        diag.record = diagForeground;
        diag.player = diagMode == 2;
        diag.albumId = albumId == null ? "" : albumId.trim();
        diag.videoId = videoId == null ? "" : videoId.trim();
        identity.albumId = diag.albumId;
        diag.setStage("antre jalur cepat cover");
        final String albumPart = album != null && !album.trim().isEmpty()
                ? normRaw(album)
                : (title == null ? "" : normRaw(title));
        final String artistPart =
                canonArtist(artist == null ? "" : artist);
        if (albumPart.isEmpty() || artistPart.isEmpty()) {
            if (!albumPart.isEmpty()
                    && usableAlbumId(diag.albumId)
                    && SettingsActivity
                            .coverMotionEnabled(ctx)) {
                String provenKey = "motion18:" + albumPart
                        + "|" + artistPart + "|"
                        + identity.type + "|" + identity.year
                        + "|" + identity.trackCount + "|"
                        + identity.explicitState;
                String proven = albumIdMotionFile(ctx,
                        new File(ctx.getCacheDir(),
                                "apple_motion"),
                        diag.albumId, identity, provenKey);
                if (!proven.isEmpty()) {
                    diag.source = MOTION_CACHE_SOURCE.get();
                    diag.download = "file cache lokal"
                            + " (tidak unduh, "
                            + new File(proven).length()
                            + " byte)";
                    diag.setStage(
                            "selesai file terbukti albumId");
                    recordMotionDiag(ctx, provenKey,
                            identity, "file cache lokal",
                            diag);
                    deliver(cb, proven);
                    return;
                }
            }
            // Without a verifiable artist identity, never guess a cover.
            diag.source = "tidak dicari (identitas album/artis kosong)";
            diag.download = "tidak diunduh";
            diag.setStage("selesai identitas tidak lengkap");
            recordMotionDiag(ctx, "", identity,
                    "identitas tidak lengkap, cover tidak ditebak",
                    diag);
            deliver(cb, "");
            return;
        }
        // v1.27.9: kunci naik motion12 -> motion13
        // (negatif kandidat-kosong Moana 2 v1.27.8
        // tidak dibawa; positif persis dimigrasi).
        // Beta v1.27.7: WILD terkunci negatif definitif
        // 4316 menit dan Animal file cache-nya editorial
        // artis lain (prov v1 tanpa artis). Negatif
        // motion11 tidak dibawa, jadi WILD lookup ulang
        // sekali sesudah upgrade dan diagnostik membuktikan
        // kandidat persis + editorial ada/kosong. File
        // positif suffix persis sama dimigrasi supaya
        // cover benar yang sudah tampil tidak berubah,
        // tetapi prov v1/tanpa prov divalidasi ulang di
        // latar dengan gerbang artis baru: editorial
        // kosong terbukti = file dibuang (Animal),
        // editorial beda = diganti, sama = prov v2.
        // v1.29: kunci naik motion13 -> motion14 dengan
        // diskriminator rating kembaran explicit/clean;
        // negatif kandidat-0 lama tidak dibawa, file
        // positif lama hanya dimigrasi bila rating yang
        // dibuka tidak diketahui (rating diketahui =
        // lookup segar memilih kembaran yang benar).
        // v1.29.7 poin 3: motion14 -> motion15 (aturan
        // judul soundtrack terulang); negatif lama tidak
        // dibawa, file positif motion14 suffix+rating
        // persis sama dimigrasi supaya cover yang sudah
        // tampil tidak berubah.
        // Beta v1.29.22: motion15 -> motion16 (kembaran
        // Deluxe/bahasa + pencarian katalog); negatif
        // lama tidak dibawa, file positif motion15
        // suffix+rating persis sama dimigrasi dan
        // rilisan rawan kembaran divalidasi ulang.
        // Beta v1.29.32: motion16 -> motion17 (deskriptor
        // asal umum + franchise-sebagai-artis); negatif
        // motion16 tidak dibawa, jadi rilisan yang dulu
        // ditolak aturan lama (Lemonade Mouth) dicari
        // ulang sekali, file positif motion16 suffix+
        // rating persis sama dimigrasi supaya cover yang
        // sudah benar tidak berubah.
        final String key = "motion18:" + albumPart + "|" + artistPart
                + "|" + identity.type + "|" + identity.year
                + "|" + identity.trackCount + "|"
                + identity.explicitState;
        final long diagSeq = diagMode == 2
                ? beginPlayerMotionDiag(
                        key + "|" + diag.videoId)
                : diagForeground
                        ? beginMotionDiag(key) : 0L;
        diag.diagSeq = diagSeq;
        diag.diagKey = diagMode == 2
                ? key + "|" + diag.videoId : key;
        if (diagForeground) {
            diag.source = diagMode == 2
                    ? "sedang dicari untuk lagu pemutar ini"
                    : "sedang dicari untuk album"
                            + " yang dibuka ini";
            diag.download = "belum selesai";
            beginActiveDiag(ctx, key, identity, diag, true);
            recordMotionDiag(ctx, key, identity,
                    "sedang dicari", diag);
        }
        // Cover bergerak Mati di Pengaturan: cover diam
        // saja di pemutar + hero album (identitas rilisan
        // persis tidak berubah saat Aktif).
        if (!SettingsActivity.coverMotionEnabled(ctx)) {
            diag.source = "gate Cover bergerak mati";
            diag.download = "tidak diunduh (gate mati)";
            diag.setStage("selesai gate mati");
            recordMotionDiag(ctx, key, identity,
                    "gate cover bergerak mati", diag);
            deliver(cb, "");
            return;
        }
        // F61: file cache lokal tetap jalan saat hemat
        // data/offline; gate hanya untuk lookup/unduhan baru.
        try {
            File dir = new File(ctx.getCacheDir(), "apple_motion");
            MOTION_CACHE_SOURCE.remove();
            String cached = cachedOrMigratedMotion(ctx, dir, key);
            if (cached.isEmpty()) {
                cached = albumIdMotionFile(ctx, dir,
                        diag.albumId, identity, key);
            }
            if (cached.isEmpty()) {
                // Meta awal belum lengkap (tipe/tahun/jumlah
                // lagu belum tiba) mengubah kunci cache,
                // padahal file rilisan persis ini sudah ada
                // dari kunjungan/meta lengkap sebelumnya.
                // Indeks file terbukti menemukannya tanpa
                // melonggarkan exact-release/catalogMatches:
                // hanya entri album+artis persis sama yang
                // kompatibel dengan field yang sudah diketahui
                // dan tidak ambigu yang dipakai.
                cached = indexedMotionFile(ctx, dir, albumPart,
                        artistPart, identity, key);
            }
            if (!cached.isEmpty()) {
                String src = MOTION_CACHE_SOURCE.get();
                diag.source = src == null || src.isEmpty()
                        ? "file cache lokal" : src;
                diag.download = "file cache lokal (tidak unduh, "
                        + new File(cached).length() + " byte)";
                diag.setStage("selesai file cache lokal");
                recordMotionDiag(ctx, key, identity,
                        "file cache lokal", diag);
                // File lama tanpa bukti asal (diunduh
                // aturan identitas sebelum v1.27.7, mis.
                // Animal yang isinya cover rilisan lain)
                // tetap tampil sekarang supaya yang sudah
                // benar tidak berubah, tetapi divalidasi
                // ulang sekali di latar terhadap katalog
                // exact-release: editorial kosong definitif
                // = file dibuang; editorial beda = file
                // diganti unduhan kandidat terverifikasi;
                // sama = bukti asal dicatat dan tidak
                // dicek lagi. Hemat data menahan validasi
                // seperti lookup baru.
                String cacheKey = MOTION_CACHE_KEY.get();
                rememberMotionAlbumId(ctx, diag.albumId,
                        cacheKey == null || cacheKey.isEmpty()
                                ? key : cacheKey);
                if (!motionBlockedByDataSaver(ctx)) {
                    maybeRevalidateLegacyMotion(ctx,
                            cacheKey == null || cacheKey.isEmpty()
                                    ? key : cacheKey,
                            cached, identity, diag);
                }
                deliver(cb, cached);
                return;
            }
        } catch (Throwable ignored) {}
        // Hemat data menahan lookup/unduhan baru, bukan file
        // lokal: tugas IO di bawah tetap memeriksa file
        // existing (termasuk penemuan terbatas file lama
        // sebelum ada indeks) lalu berhenti sebelum jaringan.
        final boolean networkBlocked =
                motionBlockedByDataSaver(ctx);
        synchronized (MOTION_DIAG_SINKS) {
            List<MotionDiagSink> sinks =
                    MOTION_DIAG_SINKS.get(key);
            if (sinks == null) {
                sinks = new ArrayList<>();
                MOTION_DIAG_SINKS.put(key, sinks);
            }
            sinks.add(new MotionDiagSink(diag, identity));
        }
        synchronized (INFLIGHT) {
            List<Callback> waiting = INFLIGHT.get(key);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            List<Callback> first = new ArrayList<>();
            first.add(cb);
            INFLIGHT.put(key, first);
        }
        final Context app = ctx.getApplicationContext();
        final int priority = foreground
                ? PRI_FOREGROUND : PRI_NORMAL;
        IO.execute(() -> {
            MotionSyncResult result =
                    new MotionSyncResult("", false);
            try {
                result = motionFileSync(app, key, albumPart,
                        artistPart, identity, !networkBlocked,
                        MODE_FAST, diag);
            } catch (Throwable t) {
                diag.setStage("jalur cepat gagal, fallback latar");
                diag.extra = (diag.extra.isEmpty() ? ""
                        : diag.extra + "; ")
                        + "jalur cepat gagal: "
                        + t.getClass().getSimpleName();
                result = new MotionSyncResult("",
                        !networkBlocked);
            }
            boolean toBackground = result.path.isEmpty()
                    && result.needsBackground;
            List<Callback> waiting;
            synchronized (INFLIGHT) {
                List<Callback> live = INFLIGHT.get(key);
                waiting = live == null ? null
                        : new ArrayList<>(live);
                if (!toBackground) INFLIGHT.remove(key);
            }
            if (waiting != null) {
                for (Callback w : waiting) {
                    deliver(w, result.path);
                }
            }
            if (!(result.path.isEmpty()
                    && result.needsBackground
                    && waiting != null)) {
                synchronized (MOTION_DIAG_SINKS) {
                    MOTION_DIAG_SINKS.remove(key);
                }
            }
            if (result.path.isEmpty()
                    && result.needsBackground
                    && waiting != null) {
                // Hasil sementara sudah dikirim (cover diam
                // dulu). Fallback exhaustive lanjut prioritas
                // latar; callback yang sama dipanggil lagi
                // hanya bila cover akhirnya ketemu, jadi
                // halaman yang masih membuka album ini
                // langsung berubah tanpa dibuka ulang.
                diag.backgroundPending = true;
                diag.setStage("fallback exhaustive latar");
                recordMotionDiag(app, key, identity,
                        "sedang dicari (fallback latar)", diag);
                final List<Callback> bgWaiting = waiting;
                IO.execute(() -> {
                    try {
                        MotionSyncResult bg = motionFileSync(
                                app, key, albumPart, artistPart,
                                identity, true, MODE_FULL,
                                diag);
                        List<Callback> bgAll;
                        synchronized (INFLIGHT) {
                            List<Callback> live =
                                    INFLIGHT.remove(key);
                            bgAll = live == null ? bgWaiting
                                    : new ArrayList<>(live);
                        }
                        synchronized (MOTION_DIAG_SINKS) {
                            MOTION_DIAG_SINKS.remove(key);
                        }
                        if (!bg.path.isEmpty()) {
                            for (Callback w : bgAll) {
                                deliver(w, bg.path);
                            }
                        }
                    } catch (Throwable t) {
                        diag.backgroundPending = false;
                        diag.setStage("fallback latar gagal");
                        diag.extra = (diag.extra.isEmpty()
                                ? "" : diag.extra + "; ")
                                + "fallback latar gagal: "
                                + t.getClass().getSimpleName();
                        recordMotionDiag(app, key, identity,
                                "fallback latar gagal, negatif"
                                        + " tidak ditulis", diag);
                        synchronized (INFLIGHT) {
                            INFLIGHT.remove(key);
                        }
                        synchronized (MOTION_DIAG_SINKS) {
                            MOTION_DIAG_SINKS.remove(key);
                        }
                    }
                }, PRI_BACKGROUND, diagSeq);
            }
        }, priority, diagSeq);
    }

    // ---- barcode UPC + keterangan rilisan ------------------------------
    //
    // Denny menyetujui mock barcode di paling bawah halaman
    // Album/EP/Single (mock/wavebeat-barcode-album.png): kiri
    // tanggal rilis + hak cipta, kanan barcode UPC asli dengan
    // angka di bawahnya, tanpa tulisan Lossless. Nomornya dari
    // katalog Apple yang sama dengan cover bergerak dan hanya
    // dari rilisan yang ketemu persis sama (judul penuh, tahun,
    // artis/komposer, tipe, edisi — collectCandidates +
    // catalogMatches yang sama, tidak dilonggarkan). Tiap
    // rilisan kodenya beda; tidak ketemu persis = tidak tampil,
    // bukan barcode rilisan lain. Cover bergerak Mati tidak
    // mematikan barcode (fitur terpisah); hemat data menahan
    // lookup baru seperti cover, cache tetap tampil.

    public static final class ReleaseInfo {
        public final String upc;        // ternormalisasi 8/12/13 digit
        public final String copyright;  // "" bila katalog tidak memberi
        public final String releaseDate; // yyyy-MM-dd atau ""
        ReleaseInfo(String upc, String copyright, String releaseDate) {
            this.upc = upc == null ? "" : upc;
            this.copyright = copyright == null ? "" : copyright;
            this.releaseDate = releaseDate == null ? "" : releaseDate;
        }
    }

    public interface InfoCallback { void onInfo(ReleaseInfo info); }

    private static String infoCacheKey(ReleaseIdentity id,
                                       int rating) {
        return infoCacheKeyArtist(id, rating,
                canonArtist(id.artist));
    }

    private static String infoCacheKeyArtist(
            ReleaseIdentity id, int rating,
            String artistSegment) {
        String albumPart = id.album != null
                && !id.album.trim().isEmpty()
                ? normRaw(id.album) : normRaw(id.title);
        return "releaseinfo13:" + albumPart + "|"
                + artistSegment + "|" + id.type
                + "|" + id.year + "|" + id.trackCount
                + "|" + rating;
    }

    /** Beta v1.29.31: kunci alias barcode kredit cast,
     *  sama seperti alias kandidat persisten: album
     *  mentah+tipe+tahun+jumlah lagu+rating persis sama,
     *  hanya segmen artis dinormalisasi ke inti cast,
     *  jadi membuka album yang sama dengan bentuk kredit
     *  cast lain langsung kena cache UPC terverifikasi
     *  tanpa pencarian katalog lagi. Segmen alias
     *  berawalan "alias:"/"cast:" tidak bisa bertabrakan
     *  dengan canonArtist asli (titik dua dibuang
     *  normalisasi). UPC alias hanya pernah ditulis
     *  sesudah catalogRejectReason lolos. */
    private static List<String> infoAliasKeys(
            ReleaseIdentity id, int rating,
            String extraArtist) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String artist : new String[]{id.artist,
                extraArtist}) {
            if (artist == null || artist.isEmpty()) continue;
            String alias = artistAliasCanon(artist);
            if (alias.isEmpty()) continue;
            // Beta v1.29.36: alias penuh saja (anggota
            // bernama ikut); kunci cast-only membuang
            // anggota bernama dan bisa menyamakan
            // kredit berbeda berinti cast sama.
            keys.add(infoCacheKeyArtist(id, rating,
                    "alias:" + alias));
        }
        return new ArrayList<>(keys);
    }

    /** Beta v1.29.30 barcode cepat: respons katalog yang
     *  membuktikan cover bergerak memuat UPC/hak cipta/
     *  tanggal yang sama. Hasil terverifikasi itu langsung
     *  ditulis ke cache barcode dan diserahkan ke penunggu
     *  barcode kunci yang sama, jadi barcode tidak jalan
     *  storefront kedua untuk rilisan yang sama (dan
     *  sebaliknya jalur barcode mengisi cache yang sama).
     *  Identitas tidak dilonggarkan: hanya dipanggil
     *  sesudah catalogRejectReason lolos. Rating kandidat
     *  dicatat di prov; alias rating hanya ditulis bila
     *  rating yang dibuka belum diketahui tetapi rating
     *  kandidat terverifikasi diketahui. */
    /** Beta v1.29.34 registry identitas persisten
     *  per albumId: kandidat Apple terverifikasi +
     *  UPC + storefront sukses. Membuka lagi/
     *  restart langsung verifikasi satu kandidat
     *  itu (tetap dinilai ulang releaseScore +
     *  katalog) dan barcode dari UPC terbukti,
     *  tanpa pencarian dari nol. Rating kembaran
     *  dipisah kunci; albumId sendiri membedakan
     *  kembaran explicit/clean. */
    /** Identitas lengkap untuk bukti permanen:
     *  prefetch/retry tanpa lagu, tipe/tahun/jumlah
     *  lagu belum diketahui, atau rating kandidat
     *  dan kita sama-sama belum diketahui hanya
     *  boleh jadi seed, bukan registry/UPC/binding
     *  permanen yang tidak dinilai ulang. */
    private static boolean persistComplete(
            ReleaseIdentity id, Candidate cand) {
        return id != null && cand != null
                && !id.title.isEmpty()
                && id.type != TYPE_UNKNOWN
                && id.year > 0 && id.trackCount > 0
                && (cand.explicitState >= 0
                        || id.explicitState >= 0);
    }

    private static void rememberRegistry(
            ReleaseIdentity id, Candidate cand,
            JSONObject attrs, String store) {
        if (staleWork() || id == null || cand == null
                || !persistComplete(id, cand)
                || !usableAlbumId(id.albumId)) return;
        Context ctx = appCtx;
        if (ctx == null) return;
        try {
            JSONObject o = new JSONObject();
            o.put("candId", cand.id);
            o.put("name", cand.name);
            o.put("artist", cand.artist);
            o.put("trackCount", cand.trackCount);
            o.put("year", cand.year);
            o.put("type", cand.type);
            o.put("explicitState", cand.explicitState);
            o.put("store", store == null ? "" : store);
            o.put("at", System.currentTimeMillis());
            if (attrs != null) {
                String upc = normalizeUpc(
                        attrs.optString("upc"));
                if (!upc.isEmpty()) o.put("upc", upc);
                o.put("copyright",
                        attrs.optString("copyright").trim());
                o.put("releaseDate",
                        attrs.optString("releaseDate").trim());
            }
            int rating = cand.explicitState >= 0
                    ? cand.explicitState : id.explicitState;
            SharedPreferences.Editor ed = prefs(ctx).edit();
            ed.putString("registry1:" + id.albumId.trim()
                    + "|" + rating, o.toString());
            if (rating >= 0) {
                ed.putString("registry1:"
                        + id.albumId.trim() + "|-1",
                        o.toString());
            }
            ed.apply();
        } catch (Throwable ignored) {}
    }

    private static JSONObject readRegistry(
            ReleaseIdentity id) {
        if (id == null || !usableAlbumId(id.albumId)
                || appCtx == null) return null;
        try {
            SharedPreferences p = prefs(appCtx);
            String raw = "";
            if (id.explicitState >= 0) {
                raw = p.getString("registry1:"
                        + id.albumId.trim() + "|"
                        + id.explicitState, "");
            }
            if (raw == null || raw.isEmpty()) {
                raw = p.getString("registry1:"
                        + id.albumId.trim() + "|-1", "");
            }
            if (raw == null || raw.isEmpty()) return null;
            JSONObject o = new JSONObject(raw);
            long at = o.optLong("at");
            if (at <= 0 || System.currentTimeMillis() - at
                    > CAND_VERIFIED_PERSIST_MS) {
                return null;
            }
            int rating = o.optInt("explicitState", -1);
            if (id.explicitState >= 0 && rating
                    != id.explicitState) {
                // Entri rating belum diketahui tidak
                // melayani pembaca rating diketahui:
                // itu bisa kembaran explicit/clean lain.
                return null;
            }
            // Beta v1.29.36: registry divalidasi ulang
            // terhadap identitas yang dibuka, bukan
            // dipercaya dari albumId saja.
            String name = o.optString("name");
            String artist = o.optString("artist");
            if (!name.isEmpty()) {
                int ts = releaseTitleScore(name,
                        !id.album.isEmpty() ? id.album
                                : id.title);
                int tracks = o.optInt("trackCount");
                int year = o.optInt("year");
                int type = o.optInt("type");
                boolean artistOk = artistScoreRelease(
                        artist, name, id) >= 70
                        || !franchiseCore(name, artist, id)
                                .isEmpty()
                        || soundtrackSharedMember(artist,
                                id, name);
                if (ts < 90 || !artistOk
                        || !editionsEqual(
                                editionMarkers(name),
                                id.edition)
                        || (id.year > 0 && year > 0
                                && year != id.year)
                        || (id.trackCount > 0 && tracks > 0
                                && tracks != id.trackCount)
                        || (id.type != TYPE_UNKNOWN
                                && type != TYPE_UNKNOWN
                                && !typeCompatible(name,
                                        tracks,
                                        type == TYPE_SINGLE,
                                        year, rating, ts,
                                        artistScoreRelease(
                                                artist, name,
                                                id), id))) {
                    return null;
                }
            }
            return o;
        } catch (Throwable t) {
            return null;
        }
    }

    private static ReleaseInfo registryInfo(
            ReleaseIdentity id) {
        JSONObject o = readRegistry(id);
        if (o == null) return null;
        String upc = normalizeUpc(o.optString("upc"));
        if (upc.isEmpty()) return null;
        return new ReleaseInfo(upc,
                o.optString("copyright"),
                o.optString("releaseDate"));
    }

    private static void storeVerifiedInfo(ReleaseIdentity id,
                                          Candidate cand,
                                          JSONObject attrs,
                                          String upc) {
        if (staleWork() || cand == null || attrs == null
                || !persistComplete(id, cand)
                || upc == null || upc.isEmpty()) return;
        Context ctx = appCtx;
        if (ctx == null) return;
        try {
            ReleaseInfo info = new ReleaseInfo(upc,
                    attrs.optString("copyright").trim(),
                    attrs.optString("releaseDate").trim());
            String prov = "v3|id=" + cand.id
                    + "|nama=" + cand.name
                    + "|artis=" + cand.artist
                    + "|upc=" + upc
                    + "|rating=" + cand.explicitState
                    + "|candTipe=" + cand.type
                    + "|candTahun=" + cand.year
                    + "|candLagu=" + cand.trackCount;
            LinkedHashSet<String> keys = new LinkedHashSet<>();
            // Rating belum diketahui tidak berbagi
            // cache kembaran: UPC kandidat berating
            // diketahui hanya ditulis di kunci rating
            // kandidat itu, bukan kunci -1 yang bisa
            // dibaca kembaran lain.
            int writeRating = id.explicitState >= 0
                    ? id.explicitState
                    : cand.explicitState;
            keys.add(infoCacheKey(id, writeRating));
            keys.addAll(infoAliasKeys(id, writeRating,
                    cand.artist));
            SharedPreferences p = prefs(ctx);
            SharedPreferences.Editor ed = p.edit();
            long now = System.currentTimeMillis();
            for (String key : keys) {
                ed.putLong(key + ":at", now)
                        .putString(key + ":upc", info.upc)
                        .putString(key + ":copyright",
                                info.copyright)
                        .putString(key + ":releaseDate",
                                info.releaseDate)
                        .putString(key + ":prov", prov)
                        .remove(key + ":negAt")
                        .remove(key + ":negMs")
                        .remove(key + ":negWhy");
            }
            ed.apply();
            LinkedHashSet<String> deliverKeys =
                    new LinkedHashSet<>(keys);
            deliverKeys.add(infoCacheKey(id, -1));
            deliverKeys.addAll(infoAliasKeys(id, -1,
                    cand.artist));
            for (String key : deliverKeys) {
                List<InfoCallback> waiting;
                synchronized (INFO_INFLIGHT) {
                    waiting = INFO_INFLIGHT.remove(key);
                }
                if (waiting != null) {
                    for (InfoCallback w : waiting) {
                        deliverInfo(w, info);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static final Map<String, List<InfoCallback>> INFO_INFLIGHT =
            new HashMap<>();
    private static final long INFO_POS_MS = 30L * 24 * 3600 * 1000;
    // Beta v1.29.31: UPC prov v3 (terverifikasi katalog
    // rilisan persis ini) hidup 180 hari; UPC lama tanpa
    // prov v3 tetap 30 hari + validasi ulang seperti
    // sebelumnya, jadi barcode yang sudah benar tidak
    // dicari ulang tiap bulan.
    private static final long INFO_VERIFIED_POS_MS =
            180L * 24 * 3600 * 1000;

    public static void releaseInfo(Context ctx, String album,
                                   String artist, String firstTrack,
                                   String meta, InfoCallback cb) {
        releaseInfo(ctx, album, artist, firstTrack, meta, -1, "", cb);
    }

    public static void releaseInfo(Context ctx, String album,
                                   String artist, String firstTrack,
                                   String meta, int explicitState,
                                   String artwork, InfoCallback cb) {
        releaseInfo(ctx, album, artist, firstTrack, meta,
                explicitState, artwork, "", true, cb);
    }

    public static void releaseInfo(Context ctx, String album,
                                   String artist, String firstTrack,
                                   String meta, int explicitState,
                                   String artwork, String albumId,
                                   InfoCallback cb) {
        releaseInfo(ctx, album, artist, firstTrack, meta,
                explicitState, artwork, albumId, true, cb);
    }

    private static void releaseInfo(Context ctx, String album,
                                   String artist, String firstTrack,
                                   String meta, int explicitState,
                                   String artwork, String albumId,
                                   boolean recordDiag,
                                   InfoCallback cb) {
        appCtx = ctx.getApplicationContext();
        warmTokenAsync();
        final ReleaseIdentity identity =
                releaseIdentity(album, artist, firstTrack, meta);
        identity.albumId = albumId == null
                ? "" : albumId.trim();
        identity.explicitState = explicitState >= 0
                ? explicitState
                : identity.explicitState;
        identity.artwork = artwork == null ? "" : artwork;
        final Diag diag = new Diag();
        diag.record = recordDiag;
        diag.albumId = identity.albumId;
        diag.setStage("antre jalur cepat barcode");
        final String albumPart = album != null && !album.trim().isEmpty()
                ? normRaw(album)
                : (firstTrack == null ? "" : normRaw(firstTrack));
        final String artistPart =
                canonArtist(artist == null ? "" : artist);
        if (albumPart.isEmpty() || artistPart.isEmpty()) {
            diag.source = "tidak dicari (identitas album/artis kosong)";
            diag.download = "tidak diunduh";
            diag.setStage("selesai identitas tidak lengkap");
            recordInfoDiag(ctx, "", identity,
                    "identitas tidak lengkap, barcode tidak ditebak",
                    diag);
            deliverInfo(cb, null);
            return;
        }
        // v1.27.9: kunci naik releaseinfo7 ->
        // releaseinfo8, sama seperti motion13: negatif
        // lama tidak dibawa, UPC positif suffix persis
        // sama dimigrasi (barcode Animal/WILD yang sudah
        // keluar tidak berubah) tetapi tanpa prov v2
        // divalidasi ulang di latar dengan gerbang artis
        // baru, supaya UPC artis lain dari aturan lama
        // tidak menetap.
        // v1.29: releaseinfo8 -> releaseinfo9 + rating,
        // sama seperti motion14.
        // v1.29.7 poin 3: releaseinfo9 -> releaseinfo10,
        // sama seperti motion15; UPC positif lama
        // suffix+rating persis sama dimigrasi.
        // Beta v1.29.22: releaseinfo10 -> releaseinfo11,
        // sama seperti motion16; UPC positif lama
        // dimigrasi, rawan kembaran divalidasi ulang.
        // Beta v1.29.32: releaseinfo11 -> releaseinfo12,
        // sama seperti motion17; negatif lama tidak
        // dibawa, UPC positif lama dimigrasi.
        final String key = "releaseinfo13:" + albumPart + "|"
                + artistPart + "|" + identity.type + "|"
                + identity.year + "|" + identity.trackCount
                + "|" + identity.explicitState;
        final long diagSeq = recordDiag
                ? beginInfoDiag(key) : 0L;
        diag.diagSeq = diagSeq;
        diag.diagKey = key;
        diag.source = "sedang dicari untuk album"
                + " yang dibuka ini";
        diag.download = "belum selesai";
        if (recordDiag) {
            beginActiveDiag(ctx, key, identity, diag, false);
            recordInfoDiag(ctx, key, identity,
                    "sedang dicari", diag);
        }
        final Context app = ctx.getApplicationContext();
        INFO_CACHE_SOURCE.remove();
        ReleaseInfo cached = readInfoCacheForIdentity(
                app, key, identity);
        if (cached != null) {
            diag.upc = "ada (cache, " + cached.upc + ")";
            String src = INFO_CACHE_SOURCE.get();
            diag.source = src == null || src.isEmpty()
                    ? "cache barcode lokal" : src;
            diag.download = "tidak diunduh (cache)";
            diag.setStage("selesai cache barcode lokal");
            recordInfoDiag(app, key, identity,
                    "cache lokal", diag);
            maybeRevalidateInfo(app, key, cached, identity);
            deliverInfo(cb, cached);
            return;
        }
        ReleaseInfo registry = registryInfo(identity);
        if (registry != null) {
            diag.upc = "ada (registry albumId, "
                    + registry.upc + ")";
            diag.source = "UPC terbukti registry albumId";
            diag.download = "tidak diunduh (registry)";
            diag.setStage("selesai registry barcode");
            recordInfoDiag(app, key, identity,
                    "registry albumId", diag);
            deliverInfo(cb, registry);
            return;
        }
        // Barcode hanya JSON katalog kecil, bukan media:
        // hemat data tidak menahannya (cover bergerak
        // tetap ditahan). Menahannya membuat barcode
        // tidak pernah muncul di data seluler.
        synchronized (INFO_INFLIGHT) {
            List<InfoCallback> waiting = INFO_INFLIGHT.get(key);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            List<InfoCallback> first = new ArrayList<>();
            first.add(cb);
            INFO_INFLIGHT.put(key, first);
        }
        INFO_IO.execute(() -> {
            InfoSyncResult result =
                    new InfoSyncResult(null, false);
            try {
                result = releaseInfoSync(app, key, identity,
                        MODE_FAST, diag);
            } catch (Throwable t) {
                diag.setStage("jalur cepat gagal, fallback latar");
                diag.extra = (diag.extra.isEmpty() ? ""
                        : diag.extra + "; ")
                        + "jalur cepat gagal: "
                        + t.getClass().getSimpleName();
                result = new InfoSyncResult(null, true);
            }
            List<InfoCallback> waiting;
            synchronized (INFO_INFLIGHT) {
                waiting = INFO_INFLIGHT.remove(key);
            }
            if (waiting != null) {
                for (InfoCallback w : waiting) {
                    deliverInfo(w, result.info);
                }
            }
            if (result.info == null
                    && result.needsBackground
                    && waiting != null) {
                diag.backgroundPending = true;
                diag.setStage("fallback exhaustive latar");
                recordInfoDiag(app, key, identity,
                        "sedang dicari (fallback latar)", diag);
                final List<InfoCallback> bgWaiting = waiting;
                INFO_IO.execute(() -> {
                    try {
                        InfoSyncResult bg = releaseInfoSync(
                                app, key, identity, MODE_FULL,
                                diag);
                        if (bg.info != null) {
                            for (InfoCallback w : bgWaiting) {
                                deliverInfo(w, bg.info);
                            }
                        }
                    } catch (Throwable t) {
                        diag.backgroundPending = false;
                        diag.setStage("fallback latar gagal");
                        diag.extra = (diag.extra.isEmpty()
                                ? "" : diag.extra + "; ")
                                + "fallback latar gagal: "
                                + t.getClass().getSimpleName();
                        recordInfoDiag(app, key, identity,
                                "fallback latar gagal, negatif"
                                        + " tidak ditulis", diag);
                    }
                }, PRI_BACKGROUND, diagSeq);
            }
        }, PRI_FOREGROUND, diagSeq);
    }

    private static void deliverInfo(InfoCallback cb, ReleaseInfo info) {
        if (cb != null) MAIN.post(() -> {
            try { cb.onInfo(info); } catch (Throwable ignored) {}
        });
    }

    private static ReleaseInfo readInfoCache(Context app, String key) {
        try {
            SharedPreferences p = prefs(app);
            ReleaseInfo current = readInfoCacheKey(p, key);
            if (current != null) {
                INFO_CACHE_SOURCE.set(
                        "cache barcode kunci persis releaseinfo13"
                        + " (disimpan "
                        + diagTime(p.getLong(key + ":at", 0))
                        + ")");
                return current;
            }
            // Beta v1.29.30: alias rating. Cache yang
            // diverifikasi saat rating belum diketahui
            // ditulis juga di kunci rating kandidatnya;
            // sebaliknya kunci rating -1 hanya dipakai
            // untuk rating diketahui bila prov membuktikan
            // rating kandidat sama persis, jadi kembaran
            // explicit/clean tidak tertukar.
            if (key.startsWith("releaseinfo13:")
                    && !key.endsWith("|-1")) {
                String unknownKey = key.substring(0,
                        key.length() - 2) + "-1";
                ReleaseInfo alias =
                        readInfoCacheKey(p, unknownKey);
                if (alias != null) {
                    String prov = p.getString(
                            unknownKey + ":prov", "");
                    String want = "|rating="
                            + key.substring(key.length() - 1);
                    if (prov != null && prov.contains(want)) {
                        INFO_CACHE_SOURCE.set(
                                "cache barcode alias rating"
                                + " terverifikasi (disimpan "
                                + diagTime(p.getLong(
                                        unknownKey + ":at", 0))
                                + ")");
                        return alias;
                    }
                }
            }
            if (key.startsWith("releaseinfo13:")) {
                // Cache negatif lama sengaja tidak dibawa,
                // tetapi UPC positif dimigrasi hanya dengan
                // suffix identitas persis sama. v1.29.7:
                // releaseinfo9 suffix+rating persis sama
                // dulu (barcode yang sudah tampil tidak
                // berubah); rating tak diketahui lanjut ke
                // releaseinfo8..2 tanpa rating. Prov v2
                // ikut bila ada; tanpa prov, UPC
                // divalidasi ulang pemanggil.
                String fullSuffix = key.substring(
                        "releaseinfo13:".length());
                List<String> legacyKeys = new ArrayList<>();
                // Beta v1.29.34: releaseinfo12 -> 13,
                // sama seperti motion18.
                legacyKeys.add("releaseinfo12:" + fullSuffix);
                legacyKeys.add("releaseinfo11:" + fullSuffix);
                legacyKeys.add("releaseinfo10:" + fullSuffix);
                legacyKeys.add("releaseinfo9:" + fullSuffix);
                if (key.endsWith("|-1")) {
                    String suffix = fullSuffix.substring(
                            0, fullSuffix.length() - 3);
                    for (String prefix : new String[]{
                            "releaseinfo8:", "releaseinfo7:",
                            "releaseinfo6:", "releaseinfo5:",
                            "releaseinfo4:", "releaseinfo3:",
                            "releaseinfo2:"}) {
                        legacyKeys.add(prefix + suffix);
                    }
                }
                for (String legacyKey : legacyKeys) {
                    String prefix = legacyKey.substring(
                            0, legacyKey.indexOf(':') + 1);
                    ReleaseInfo legacy =
                            readInfoCacheKey(p, legacyKey);
                    if (legacy != null) {
                        long at = p.getLong(legacyKey + ":at", 0);
                        INFO_CACHE_SOURCE.set(
                                "cache barcode migrasi " + prefix
                                + " suffix identitas persis sama"
                                + " (disimpan " + diagTime(at)
                                + ")");
                        if (staleWork()) return legacy;
                        String legacyProv = p.getString(
                                legacyKey + ":prov", "");
                        SharedPreferences.Editor ed = p.edit()
                                .putLong(key + ":at", at)
                                .putString(key + ":upc", legacy.upc)
                                .putString(key + ":copyright",
                                        legacy.copyright)
                                .putString(key + ":releaseDate",
                                        legacy.releaseDate)
                                .remove(key + ":negAt")
                                .remove(key + ":negMs")
                                .remove(key + ":negWhy");
                        if (legacyProv != null
                                && (legacyProv.startsWith("v2|")
                                        || legacyProv.startsWith("v3|"))) {
                            ed.putString(key + ":prov",
                                    legacyProv);
                        }
                        ed.apply();
                        return legacy;
                    }
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** Cache barcode kunci persis + alias kredit cast
     *  identitas ini. Hit alias disalin ke kunci persis
     *  (dengan prov-nya) supaya validasi ulang dan
     *  pembacaan berikutnya memakai kunci persis. */
    private static ReleaseInfo readInfoCacheForIdentity(
            Context app, String key, ReleaseIdentity id) {
        ReleaseInfo exact = readInfoCache(app, key);
        if (exact != null || id == null) return exact;
        try {
            SharedPreferences p = prefs(app);
            List<String> aliasKeys = new ArrayList<>(
                    infoAliasKeys(id, id.explicitState, ""));
            if (id.explicitState >= 0) {
                // Alias rating belum diketahui hanya bila
                // prov membuktikan rating kandidat sama,
                // sama seperti alias rating kunci persis.
                for (String aliasKey : infoAliasKeys(id, -1,
                        "")) {
                    String prov = p.getString(
                            aliasKey + ":prov", "");
                    if (prov != null && prov.contains(
                            "|rating=" + id.explicitState)) {
                        aliasKeys.add(aliasKey);
                    }
                }
            }
            // Beta v1.29.32: alias positif releaseinfo11
            // ikut dimigrasi (negatifnya tidak dibaca di
            // sini), supaya barcode cast yang sudah benar
            // tidak hilang sesudah naik kunci.
            List<String> legacyAliasKeys = new ArrayList<>();
            for (String aliasKey : aliasKeys) {
                if (aliasKey.startsWith("releaseinfo13:")) {
                    String suffix = aliasKey.substring(
                            "releaseinfo13:".length());
                    legacyAliasKeys.add(
                            "releaseinfo12:" + suffix);
                    legacyAliasKeys.add(
                            "releaseinfo11:" + suffix);
                }
            }
            aliasKeys.addAll(legacyAliasKeys);
            for (String aliasKey : aliasKeys) {
                ReleaseInfo alias =
                        readInfoCacheKey(p, aliasKey);
                if (alias == null) continue;
                if (staleWork()) return alias;
                long at = p.getLong(aliasKey + ":at", 0);
                String prov = p.getString(
                        aliasKey + ":prov", "");
                SharedPreferences.Editor ed = p.edit()
                        .putLong(key + ":at", at)
                        .putString(key + ":upc", alias.upc)
                        .putString(key + ":copyright",
                                alias.copyright)
                        .putString(key + ":releaseDate",
                                alias.releaseDate)
                        .remove(key + ":negAt")
                        .remove(key + ":negMs")
                        .remove(key + ":negWhy");
                if (prov != null && prov.startsWith("v3|")) {
                    ed.putString(key + ":prov", prov);
                }
                ed.apply();
                INFO_CACHE_SOURCE.set(
                        "cache barcode alias kredit cast"
                        + " terverifikasi (disimpan "
                        + diagTime(at) + ")");
                return alias;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static ReleaseInfo readInfoCacheKey(
            SharedPreferences p, String key) {
        long at = p.getLong(key + ":at", 0);
        long age = System.currentTimeMillis() - at;
        if (at <= 0 || age > INFO_VERIFIED_POS_MS) {
            return null;
        }
        if (age > INFO_POS_MS) {
            String prov = p.getString(key + ":prov", "");
            if (prov == null || !prov.startsWith("v3|")) {
                return null;
            }
        }
        String upc = normalizeUpc(p.getString(key + ":upc", ""));
        if (upc.isEmpty()) return null;
        return new ReleaseInfo(upc,
                p.getString(key + ":copyright", ""),
                p.getString(key + ":releaseDate", ""));
    }

    private static final class MotionSyncResult {
        final String path;
        final boolean needsBackground;
        MotionSyncResult(String path, boolean needsBackground) {
            this.path = path == null ? "" : path;
            this.needsBackground = needsBackground;
        }
    }

    private static final class InfoSyncResult {
        final ReleaseInfo info;
        final boolean needsBackground;
        InfoSyncResult(ReleaseInfo info,
                       boolean needsBackground) {
            this.info = info;
            this.needsBackground = needsBackground;
        }
    }

    /**
     * v1.27.8: UPC cache lama tanpa prov v2 bisa berasal
     * dari kandidat artis lain yang dulu lolos judul lagu
     * saja (pola Animal di barcode). Validasi ulang
     * sekali per kunci per proses di latar: UPC kandidat
     * persis terverifikasi sama = prov v2 dicatat; beda =
     * cache diganti UPC persis; rilisan persis
     * terverifikasi UPC kosong definitif = cache lama
     * dibuang + negatif pendek. Token/jaringan/parsial/
     * no-match tidak membuang barcode yang sudah tampil.
     */
    private static void maybeRevalidateInfo(Context app, String key,
                                            ReleaseInfo cached,
                                            ReleaseIdentity identity) {
        try {
            String prov = prefs(app).getString(key + ":prov", "");
            // Prov v3 = aturan kembaran v1.29.22.
            // Prov v2 rilisan rawan kembaran divalidasi
            // ulang sekali (barcode Coco 2018).
            if (prov != null && (prov.startsWith("v3|")
                    || (prov.startsWith("v2|")
                            && !twinRisk(identity)))) return;
            if (!INFO_REVALIDATED.add(key)) return;
            IO.execute(() -> {
                try {
                    InfoResult r = fetchReleaseInfo(identity);
                    if (staleWork()) return;
                    SharedPreferences p = prefs(app);
                    if (r.info != null) {
                        boolean same = r.info.upc.equals(cached.upc);
                        p.edit().putLong(key + ":at",
                                        System.currentTimeMillis())
                                .putString(key + ":upc", r.info.upc)
                                .putString(key + ":copyright",
                                        r.info.copyright)
                                .putString(key + ":releaseDate",
                                        r.info.releaseDate)
                                .putString(key + ":prov",
                                        "v3|id=" + r.verifiedId
                                                + "|nama="
                                                + r.verifiedName
                                                + "|artis="
                                                + r.verifiedArtist
                                                + "|upc="
                                                + r.info.upc)
                                .remove(key + ":negAt")
                                .remove(key + ":negMs")
                                .remove(key + ":negWhy").apply();
                        if (r.diag != null) {
                            r.diag.source = same
                                    ? "validasi ulang barcode lama"
                                            + " tanpa prov v2: UPC"
                                            + " sama dengan kandidat"
                                            + " persis, prov dicatat"
                                    : "validasi ulang barcode lama"
                                            + " tanpa prov v2: UPC"
                                            + " beda, cache diganti"
                                            + " UPC kandidat persis";
                        }
                        recordInfoDiag(app, key, identity,
                                same ? "barcode lama terbukti benar"
                                        : "barcode lama salah diganti",
                                r.diag);
                    } else if (r.status == ST_DEFINITIVE) {
                        p.edit().remove(key + ":at")
                                .remove(key + ":upc")
                                .remove(key + ":copyright")
                                .remove(key + ":releaseDate")
                                .remove(key + ":prov")
                                .putLong(key + ":negAt",
                                        System.currentTimeMillis())
                                .putLong(key + ":negMs",
                                        NEG_TRANSIENT_MS)
                                .putString(key + ":negWhy",
                                        "terverifikasi-kosong:"
                                                + " kandidat persis"
                                                + " UPC kosong, cache"
                                                + " lama dibuang")
                                .apply();
                        if (r.diag != null) {
                            r.diag.source = "validasi ulang"
                                    + " barcode lama tanpa prov"
                                    + " v2: kandidat persis UPC"
                                    + " kosong, cache lama"
                                    + " dibuang";
                        }
                        recordInfoDiag(app, key, identity,
                                "barcode lama salah dibuang"
                                        + " (terverifikasi-kosong)",
                                r.diag);
                    } else if (r.diag != null) {
                        r.diag.source = "validasi ulang barcode"
                                + " lama tanpa prov v2: belum"
                                + " terbukti ("
                                + motionStatusName(r.status)
                                + "), cache dipertahankan";
                        recordInfoDiag(app, key, identity,
                                "validasi barcode lama belum"
                                        + " terbukti", r.diag);
                    }
                } catch (Throwable ignored) {}
            }, PRI_REVALIDATE, 0L);
        } catch (Throwable ignored) {}
    }

    private static int idRatingForProv(
            ReleaseIdentity identity, InfoResult r) {
        // Rating kandidat terverifikasi tidak dibawa
        // InfoResult; rating identitas yang dibuka adalah
        // rating yang gerbangnya lolos untuk kunci ini.
        return identity == null ? -1 : identity.explicitState;
    }

    private static InfoSyncResult releaseInfoSync(
            Context app, String key,
            ReleaseIdentity identity, int mode, Diag diag) {
        appCtx = app.getApplicationContext();
        if (mode == MODE_FULL) {
            diag.setStage("fallback exhaustive barcode");
        }
        INFO_CACHE_SOURCE.remove();
        ReleaseInfo cached = readInfoCacheForIdentity(
                app, key, identity);
        if (cached != null) {
            diag.upc = "ada (cache, " + cached.upc + ")";
            String src = INFO_CACHE_SOURCE.get();
            diag.source = src == null || src.isEmpty()
                    ? "cache barcode lokal" : src;
            diag.download = "tidak diunduh (cache)";
            diag.backgroundPending = false;
            diag.incomplete = false;
            diag.setStage("selesai cache barcode lokal");
            diag.shownMs = diag.elapsedMs();
            recordInfoDiag(app, key, identity,
                    "cache lokal", diag);
            maybeRevalidateInfo(app, key, cached, identity);
            return new InfoSyncResult(cached, false);
        }
        SharedPreferences p = prefs(app);
        clearStaleNoMatchLock(p, key);
        long negAt = p.getLong(key + ":negAt", 0);
        long negMs = p.getLong(key + ":negMs", 0);
        if (negAt > 0 && System.currentTimeMillis() - negAt < negMs) {
            String why = p.getString(key + ":negWhy", "");
            diag.source = "kunci negatif barcode (lookup tidak"
                    + " diulang sampai sisa habis)"
                    + (why == null || why.isEmpty()
                            ? "" : "; alasan=" + why);
            diag.download = "tidak diunduh";
            diag.backgroundPending = false;
            diag.setStage("selesai kunci negatif barcode");
            recordInfoDiag(app, key, identity,
                    "kunci negatif masih aktif", diag);
            return new InfoSyncResult(null, false);
        }
        InfoResult r = fetchReleaseInfo(identity, mode, diag);
        if (r.info == null) {
            // Cover bergerak bisa membuktikan rilisan yang
            // sama selagi barcode mencari: UPC bersama
            // sudah di cache, jangan retry/fallback lagi.
            INFO_CACHE_SOURCE.remove();
            ReleaseInfo shared = readInfoCacheForIdentity(
                    app, key, identity);
            if (shared != null) {
                diag.upc = "ada (cache bersama, "
                        + shared.upc + ")";
                diag.source = "UPC dari verifikasi katalog"
                        + " bersama cover bergerak";
                diag.download = "tidak diunduh (cache)";
                diag.backgroundPending = false;
                diag.incomplete = false;
                diag.shownMs = diag.elapsedMs();
                diag.setStage("selesai barcode cache bersama");
                recordInfoDiag(app, key, identity,
                        "ketemu (cache bersama)", diag);
                return new InfoSyncResult(shared, false);
            }
        }
        if (r.info == null && r.status == ST_NO_MATCH
                && !identity.title.isEmpty()
                && !identity.album.isEmpty()) {
            // Retry tanpa bukti lagu hanya untuk no-match
            // identitas. Transient/429/partial tidak diulang
            // menjadi burst katalog kedua.
            // Lagu pertama bisa beda nama di katalog
            // (intro/penamaan) sehingga bukti lagu gagal
            // padahal rilisannya persis. Coba sekali tanpa
            // bukti lagu: judul penuh + tipe + tahun +
            // artis tetap wajib cocok (artist provisional
            // ditolak releaseScore tanpa judul lagu), jadi
            // barcode rilisan tetangga tetap tidak bisa
            // masuk.
            ReleaseIdentity noTrack = new ReleaseIdentity();
            noTrack.album = identity.album;
            noTrack.artist = identity.artist;
            noTrack.title = "";
            noTrack.meta = identity.meta;
            noTrack.type = identity.type;
            noTrack.year = identity.year;
            noTrack.trackCount = identity.trackCount;
            noTrack.edition = identity.edition;
            noTrack.explicitState = identity.explicitState;
            noTrack.artwork = identity.artwork;
            noTrack.allowVariousNoTrack = true;
            Diag retryDiag = new Diag();
            retryDiag.startedAt = diag.startedAt;
            retryDiag.copyIdentityFrom(diag);
            retryDiag.setStage("retry barcode tanpa bukti lagu");
            diag.setStage("retry barcode tanpa bukti lagu");
            InfoResult retry = fetchReleaseInfo(
                    noTrack, mode, retryDiag);
            if (retry.info != null
                    || retry.status == ST_TOKEN_FAIL) {
                // Token gagal pada retry: jangan kunci
                // negatif dari hasil pertama; throttle
                // token saja, buka berikutnya mencoba lagi.
                if (retry.diag != null) {
                    retry.diag.extra = (retry.diag.extra.isEmpty() ? ""
                            : retry.diag.extra + "; ")
                            + "retry-tanpa-bukti-lagu dipakai";
                }
                r = retry;
            } else if (r.diag != null && retry.diag != null) {
                r.diag.extra = (r.diag.extra.isEmpty() ? ""
                        : r.diag.extra + "; ")
                        + "retry-tanpa-bukti-lagu: "
                        + motionStatusName(retry.status)
                        + " kandidat=" + retry.diag.candCount
                        + " query-gagal=" + retry.diag.failCount
                        + " token=" + retry.diag.token;
            }
        }
        if (r.info != null) {
            if (staleWork()) {
                return new InfoSyncResult(null, false);
            }
            p.edit().putLong(key + ":at", System.currentTimeMillis())
                    .putString(key + ":upc", r.info.upc)
                    .putString(key + ":copyright", r.info.copyright)
                    .putString(key + ":releaseDate", r.info.releaseDate)
                    .putString(key + ":prov",
                            "v3|id=" + r.verifiedId
                                    + "|nama=" + r.verifiedName
                                    + "|artis=" + r.verifiedArtist
                                    + "|upc=" + r.info.upc
                                    + "|rating="
                                    + idRatingForProv(identity, r))
                    .remove(key + ":negAt").remove(key + ":negMs")
                    .remove(key + ":negWhy")
                    .apply();
            if (r.diag != null) {
                r.diag.source = "lookup katalog baru, UPC dari"
                        + " kandidat terverifikasi";
                r.diag.backgroundPending = false;
                r.diag.incomplete = false;
                r.diag.setStage("selesai barcode ketemu");
            }
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.shownMs = r.diag.elapsedMs();
            }
            recordInfoDiag(app, key, identity,
                    "ketemu", r.diag);
            return new InfoSyncResult(r.info, false);
        }
        if (mode == MODE_FAST
                && r.status != ST_DEFINITIVE) {
            // Hasil jalur cepat belum final: jangan kunci
            // negatif, fallback exhaustive lanjut di latar
            // dan callback dipanggil lagi bila UPC ketemu.
            Diag outDiag = r.diag == null ? diag : r.diag;
            outDiag.backgroundPending = true;
            outDiag.setStage("fallback exhaustive barcode");
            outDiag.extra = (outDiag.extra.isEmpty() ? ""
                    : outDiag.extra + "; ")
                    + "jalur cepat: "
                    + motionStatusName(r.status)
                    + ", fallback latar lanjut";
            diag.backgroundPending = true;
            diag.incomplete = outDiag.incomplete;
            diag.seedUsed = outDiag.seedUsed;
            diag.setStage("fallback exhaustive barcode");
            recordInfoDiag(app, key, identity,
                    "sedang dicari (fallback latar)", outDiag);
            return new InfoSyncResult(null, true);
        }
        if (r.status == ST_TOKEN_FAIL) {
            // v1.27.4: kegagalan token bukan bukti rilisan;
            // negatif barcode TIDAK ditulis.
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai barcode " + motionStatusName(r.status));
            }
            recordInfoDiag(app, key, identity,
                    "token-gagal, negatif tidak ditulis"
                            + " (throttle token saja)", r.diag);
            return new InfoSyncResult(null, false);
        }
        if (r.status == ST_VERIFIED_PARTIAL) {
            // Rilisan persis terverifikasi di inti, UPC
            // kosong, storefront tambahan belum menjawab:
            // jangan kunci negatif.
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai barcode " + motionStatusName(r.status));
            }
            recordInfoDiag(app, key, identity,
                    "terverifikasi-parsial, negatif tidak"
                            + " ditulis", r.diag);
            return new InfoSyncResult(null, false);
        }
        // v1.29: kandidat 0 bukan bukti ketiadaan
        // (indeks pencarian bolong/varian judul), jadi
        // tidak dikunci negatif; buka berikutnya mencari
        // lagi lewat fallback. Anti-burst cukup dedup
        // in-flight + cache kandidat bersih.
        if (r.status == ST_NO_MATCH) {
            // Beta v1.29.19: tidak ada kandidat persis
            // terverifikasi (kandidat 0 atau semua ditolak
            // identitas/katalog) bukan bukti UPC kosong.
            // Jangan kunci; buka berikutnya mencari lagi
            // lewat jalur alternatif.
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai barcode " + motionStatusName(r.status));
            }
            recordInfoDiag(app, key, identity,
                    "tidak-cocok/kosong, negatif tidak ditulis",
                    r.diag);
            return new InfoSyncResult(null, false);
        }
        // Beta v1.29.20: sementara-gagal/kandidat-belum-
        // habis (429/jaringan/query gagal) tidak dikunci;
        // buka berikutnya mencari lagi. Hanya definitif
        // UPC kosong yang tetap pendek 30 menit.
        if (r.status == ST_TRANSIENT || r.status == ST_SHORT) {
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai barcode " + motionStatusName(r.status));
            }
            recordInfoDiag(app, key, identity,
                    motionStatusName(r.status)
                            + ", negatif tidak ditulis", r.diag);
            return new InfoSyncResult(null, false);
        }
        if (staleWork()) {
            return new InfoSyncResult(null, false);
        }
        long duration = NEG_TRANSIENT_MS;
        p.edit().putLong(key + ":negAt", System.currentTimeMillis())
                .putLong(key + ":negMs", duration)
                .putString(key + ":negWhy",
                        motionStatusName(r.status)
                                + (r.diag != null
                                        && !r.diag.extra.isEmpty()
                                        ? ": " + r.diag.extra
                                        : ""))
                .apply();
        diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai barcode " + motionStatusName(r.status));
            }
            recordInfoDiag(app, key, identity,
                motionStatusName(r.status), r.diag);
        return new InfoSyncResult(null, false);
    }

    /**
     * Normalisasi UPC katalog ke bentuk yang digambar:
     * GTIN-14 "00"+UPC-A menjadi 12 digit (The Golden Age:
     * 00602537276257 -> 602537276257, tampil "0 602537
     * 276257" seperti foto Denny), "0"+EAN-13 menjadi 13,
     * UPC-A 12, EAN-13 13, EAN-8 8. Digit pemeriksa wajib
     * cocok; nomor rusak/kosong = "" (barcode tidak tampil,
     * bukan barcode karangan).
     */
    static String normalizeUpc(String raw) {
        if (raw == null) return "";
        String d = raw.trim();
        for (int i = 0; i < d.length(); i++) {
            if (!Character.isDigit(d.charAt(i))) return "";
        }
        if (d.length() == 14 && d.startsWith("00")) d = d.substring(2);
        else if (d.length() == 14 && d.startsWith("0")) {
            d = d.substring(1);
        }
        if (d.length() != 8 && d.length() != 12 && d.length() != 13) {
            return "";
        }
        return checkDigitOk(d) ? d : "";
    }

    private static boolean checkDigitOk(String d) {
        int sum = 0;
        // Bobot dari kanan (sebelum digit pemeriksa): 3,1,3,1...
        for (int i = d.length() - 2, w = 3; i >= 0; i--, w = 4 - w) {
            sum += (d.charAt(i) - '0') * w;
        }
        int check = (10 - (sum % 10)) % 10;
        return check == d.charAt(d.length() - 1) - '0';
    }

    /** Angka di bawah barcode, pengelompokan seperti foto. */
    static String upcDisplay(String upc) {
        if (upc == null) return "";
        if (upc.length() == 12) {
            return "0 " + upc.substring(0, 6) + " "
                    + upc.substring(6);
        }
        if (upc.length() == 13) {
            return upc.substring(0, 1) + " " + upc.substring(1, 7)
                    + " " + upc.substring(7);
        }
        if (upc.length() == 8) {
            return upc.substring(0, 4) + " " + upc.substring(4);
        }
        return upc;
    }

    // Pola modul EAN: L/G untuk sisi kiri, R sisi kanan.
    private static final String[] EAN_L = {
            "0001101", "0011001", "0010011", "0111101", "0100011",
            "0110001", "0101111", "0111011", "0110111", "0001011"};
    private static final String[] EAN_G = {
            "0100111", "0110011", "0011011", "0100001", "0011101",
            "0111001", "0000101", "0010001", "0001001", "0010111"};
    private static final String[] EAN_R = {
            "1110010", "1100110", "1101100", "1000010", "1011100",
            "1001110", "1010000", "1000100", "1001000", "1110100"};
    private static final String[] EAN_PARITY = {
            "LLLLLL", "LLGLGG", "LLGGLG", "LLGGGL", "LGLLGG",
            "LGGLLG", "LGGGLL", "LGLGLG", "LGLGGL", "LGGLGL"};

    /**
     * Modul barcode ('1' = garis) digambar dari nomornya:
     * UPC-A digambar sebagai EAN-13 berawalan 0 (95 modul),
     * EAN-13 95 modul, EAN-8 67 modul. Nomor tidak sah = "".
     */
    static String barcodeModules(String upc) {
        String d = normalizeUpc(upc);
        if (d.isEmpty()) return "";
        if (d.length() == 12) d = "0" + d;
        StringBuilder out = new StringBuilder();
        if (d.length() == 13) {
            String parity = EAN_PARITY[d.charAt(0) - '0'];
            out.append("101");
            for (int i = 1; i <= 6; i++) {
                int digit = d.charAt(i) - '0';
                out.append(parity.charAt(i - 1) == 'L'
                        ? EAN_L[digit] : EAN_G[digit]);
            }
            out.append("01010");
            for (int i = 7; i <= 12; i++) {
                out.append(EAN_R[d.charAt(i) - '0']);
            }
            out.append("101");
        } else { // EAN-8
            out.append("101");
            for (int i = 0; i < 4; i++) {
                out.append(EAN_L[d.charAt(i) - '0']);
            }
            out.append("01010");
            for (int i = 4; i < 8; i++) {
                out.append(EAN_R[d.charAt(i) - '0']);
            }
            out.append("101");
        }
        return out.toString();
    }

    // ---- indeks file motion terbukti --------------------------------
    //
    // Nama file cache adalah hash kunci lengkap
    // (album|artis|tipe|tahun|jumlah lagu), jadi meta awal
    // yang belum lengkap menghasilkan kunci lain dan file
    // yang sudah ada tidak ketemu: video diam dulu, bergerak
    // sesudah meta lengkap, bergantian antar render. Indeks
    // ini mencatat kunci lengkap yang filenya terbukti ada
    // (unduhan katalog exact-release atau hit cache), per
    // album+artis persis. Lookup bermeta belum lengkap hanya
    // memakai entri yang kompatibel dengan field yang sudah
    // diketahui; bila lebih dari satu file berbeda cocok,
    // tidak ditebak (exact-release tidak dilonggarkan,
    // catalogMatches tetap satu-satunya jalan unduhan baru).

    private static String[] motionKeyParts(String key) {
        // Entri indeks lama motion6..11 tetap terbaca;
        // file positifnya dimigrasi, negatifnya tidak
        // pernah dibawa ke kunci motion12.
        if (key == null || !(key.startsWith("motion18:")
                || key.startsWith("motion17:")
                || key.startsWith("motion16:")
                || key.startsWith("motion15:")
                || key.startsWith("motion14:")
                || key.startsWith("motion13:")
                || key.startsWith("motion12:")
                || key.startsWith("motion11:")
                || key.startsWith("motion10:")
                || key.startsWith("motion9:")
                || key.startsWith("motion8:")
                || key.startsWith("motion7:")
                || key.startsWith("motion6:"))) {
            return null;
        }
        String[] parts = key.substring(key.indexOf(':') + 1)
                .split("\\|", -1);
        return parts.length == 5 || parts.length == 6
                ? parts : null;
    }

    private static int motionKeyInt(String s) {
        try { return Integer.parseInt(s); }
        catch (Throwable t) { return 0; }
    }

    /** Segmen indeks alias kredit cast (Beta v1.29.31),
     *  sama seperti alias barcode/kandidat: file cover
     *  terbukti album ini ketemu lagi walau dibuka
     *  dengan bentuk kredit cast lain. */
    private static List<String> motionAliasSegments(
            String... artists) {
        LinkedHashSet<String> segments = new LinkedHashSet<>();
        if (artists == null) return new ArrayList<>(segments);
        for (String artist : artists) {
            if (artist == null || artist.isEmpty()) continue;
            String alias = artistAliasCanon(artist);
            if (!alias.isEmpty()) {
                segments.add("alias:" + alias);
            }
            // Cast-only segment dibuang (v1.29.36):
            // alias penuh mempertahankan anggota
            // bernama di samping inti cast.
        }
        return new ArrayList<>(segments);
    }

    private static void rememberMotionFile(Context ctx,
                                           String key) {
        rememberMotionFile(ctx, key, new String[0]);
    }

    private static void rememberMotionFile(Context ctx,
                                           String key,
                                           String... artists) {
        if (staleWork()) return;
        String[] parts = motionKeyParts(key);
        if (parts == null || parts[0].isEmpty()
                || parts[1].isEmpty()) {
            return;
        }
        synchronized (MOTION_MIGRATION_LOCK) {
            try {
                SharedPreferences p = prefs(ctx);
                LinkedHashSet<String> segments =
                        new LinkedHashSet<>();
                segments.add(parts[1]);
                segments.addAll(motionAliasSegments(parts[1]));
                segments.addAll(motionAliasSegments(artists));
                for (String segment : segments) {
                    String indexKey = "motionIndex1:" + parts[0]
                            + "|" + segment;
                    String raw = p.getString(indexKey, "");
                    List<String> entries = new ArrayList<>();
                    if (raw != null && !raw.isEmpty()) {
                        for (String e : raw.split("\n")) {
                            if (!e.isEmpty()
                                    && !entries.contains(e)) {
                                entries.add(e);
                            }
                        }
                    }
                    if (entries.contains(key)) continue;
                    entries.add(key);
                    while (entries.size() > 16) {
                        entries.remove(0);
                    }
                    StringBuilder joined = new StringBuilder();
                    for (String e : entries) {
                        if (joined.length() > 0) {
                            joined.append('\n');
                        }
                        joined.append(e);
                    }
                    p.edit().putString(indexKey,
                            joined.toString()).apply();
                }
            } catch (Throwable ignored) {}
        }
    }

    // Beta v1.29.29: file terbukti halaman album
    // diikat ke albumId rilisan YouTube Music yang
    // sama. Pemutar sering membawa artis lagu (bukan
    // artis album: soundtrack/Various/featured),
    // jadi indeks album+artis persis melewatkannya;
    // albumId yang sama adalah rilisan yang sama,
    // bukan tebakan edisi tetangga.
    private static boolean usableAlbumId(String albumId) {
        return albumId != null
                && albumId.trim().startsWith("MPRE");
    }

    private static void rememberMotionAlbumId(
            Context ctx, String albumId, String key) {
        if (staleWork() || !usableAlbumId(albumId)
                || motionKeyParts(key) == null) {
            return;
        }
        try {
            String[] parts = motionKeyParts(key);
            int rating = parts != null && parts.length > 5
                    ? motionKeyInt(parts[5]) : -1;
            // Binding permanen hanya dari kunci
            // identitas lengkap (tipe/tahun/jumlah
            // lagu/rating diketahui).
            if (parts == null || parts.length <= 5
                    || motionKeyInt(parts[2]) == 0
                    || motionKeyInt(parts[3]) == 0
                    || motionKeyInt(parts[4]) == 0
                    || rating < 0) {
                return;
            }
            prefs(ctx).edit()
                    .putString("motionAlbumId1:"
                            + albumId.trim() + "|" + rating,
                            key)
                    .putString("motionAlbumId1:"
                            + albumId.trim(), key)
                    .apply();
        } catch (Throwable ignored) {}
    }

    private static File aliasMotionFile(
            File dir, File src, String exactKey) {
        try {
            if (src == null || exactKey == null
                    || exactKey.isEmpty()) return src;
            File dst = new File(dir,
                    sha256Hex(exactKey) + ".mp4");
            if (dst.getAbsolutePath().equals(
                    src.getAbsolutePath())) return src;
            if (validMp4(dst)) return dst;
            // Alias hard-link dulu: tidak menyalin
            // file utuh untuk kunci lain rilisan sama.
            try {
                if (dst.exists()) dst.delete();
                android.system.Os.link(
                        src.getAbsolutePath(),
                        dst.getAbsolutePath());
                if (validMp4(dst)) {
                    MOTION_CACHE_KEY.set(exactKey);
                    return dst;
                }
                dst.delete();
            } catch (Throwable ignored) {}
            java.io.FileInputStream in =
                    new java.io.FileInputStream(src);
            java.io.FileOutputStream out =
                    new java.io.FileOutputStream(dst);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            out.close();
            if (validMp4(dst)) {
                MOTION_CACHE_KEY.set(exactKey);
                return dst;
            }
            dst.delete();
        } catch (Throwable ignored) {}
        return src;
    }

    private static String albumIdMotionFile(
            Context ctx, File dir, String albumId,
            ReleaseIdentity identity, String exactKey) {
        if (staleWork() || !usableAlbumId(albumId)) {
            return "";
        }
        synchronized (MOTION_MIGRATION_LOCK) {
            try {
                SharedPreferences p = prefs(ctx);
                String entry = "";
                if (identity.explicitState >= 0) {
                    entry = p.getString("motionAlbumId1:"
                            + albumId.trim() + "|"
                            + identity.explicitState, "");
                }
                if (entry == null || entry.isEmpty()) {
                    entry = p.getString("motionAlbumId1:"
                            + albumId.trim(), "");
                }
                String[] parts = motionKeyParts(entry);
                if (parts == null) return "";
                int rating = parts.length > 5
                        ? motionKeyInt(parts[5]) : -1;
                // albumId yang sama adalah rilisan yang
                // sama; rating belum diketahui (-1) pada
                // entri lama tidak menolak lagu explicit,
                // rating berlawanan yang diketahui tetap
                // ditolak.
                if (identity.explicitState >= 0
                        && rating != identity.explicitState) {
                    return "";
                }
                // Fingerprint entri wajib cocok album
                // yang dibuka (albumId lagu pertama
                // bisa menunjuk edisi lain).
                if (!identity.album.isEmpty()
                        && releaseTitleScore(parts[0],
                                identity.album) < 90) {
                    return "";
                }
                if (!editionsEqual(editionMarkers(parts[0]),
                        identity.edition)) {
                    return "";
                }
                if (identity.year > 0
                        && motionKeyInt(parts[3]) > 0
                        && motionKeyInt(parts[3])
                                != identity.year) {
                    return "";
                }
                if (identity.trackCount > 0
                        && motionKeyInt(parts[4]) > 0
                        && motionKeyInt(parts[4])
                                != identity.trackCount) {
                    return "";
                }
                if (identity.type != TYPE_UNKNOWN
                        && motionKeyInt(parts[2])
                                != TYPE_UNKNOWN
                        && motionKeyInt(parts[2])
                                != identity.type
                        && !(identity.trackCount >= 8
                                && motionKeyInt(parts[4])
                                        == identity.trackCount)) {
                    return "";
                }
                File f = new File(dir,
                        sha256Hex(entry) + ".mp4");
                if (!validMp4(f)) return "";
                f = aliasMotionFile(dir, f, exactKey);
                MOTION_CACHE_KEY.set(entry);
                MOTION_CACHE_SOURCE.set(
                        "file terbukti halaman album"
                        + " (albumId sama, tipe="
                        + typeName(motionKeyInt(parts[2]))
                        + " tahun=" + parts[3]
                        + " jumlahLagu=" + parts[4]
                        + "); file tersimpan "
                        + diagTime(f.lastModified()));
                f.setLastModified(System.currentTimeMillis());
                p.edit().remove(exactKey + ":negAt")
                        .remove(exactKey + ":negMs")
                        .remove(exactKey + ":negWhy").apply();
                return f.getAbsolutePath();
            } catch (Throwable ignored) {
                return "";
            }
        }
    }

    /** Cek sinkron file terbukti saja (tanpa jaringan):
     *  pemutar yang tetap di depan memakai ini berkala
     *  supaya video yang baru dibuktikan halaman album
     *  di latar langsung ikut, tanpa lookup ulang. */
    public static String provenMotionFile(
            Context ctx, String album, String artist,
            String title, int explicitState,
            String albumId) {
        if (!SettingsActivity.coverMotionEnabled(ctx)) {
            return "";
        }
        try {
            ReleaseIdentity identity =
                    releaseIdentity(album, artist, title, "");
            identity.explicitState = explicitState >= 0
                ? explicitState
                : identity.explicitState;
            String albumPart = album != null
                    && !album.trim().isEmpty()
                    ? normRaw(album)
                    : normRaw(title == null ? "" : title);
            String artistPart =
                    canonArtist(artist == null ? "" : artist);
            if (albumPart.isEmpty()) return "";
            String key = "motion18:" + albumPart + "|"
                    + artistPart + "|" + identity.type + "|"
                    + identity.year + "|"
                    + identity.trackCount + "|"
                    + identity.explicitState;
            File dir = new File(ctx.getCacheDir(),
                    "apple_motion");
            MOTION_CACHE_SOURCE.remove();
            String cached = cachedOrMigratedMotion(
                    ctx, dir, key);
            if (cached.isEmpty()) {
                cached = albumIdMotionFile(ctx, dir,
                        albumId, identity, key);
            }
            if (cached.isEmpty()) {
                cached = indexedMotionFile(ctx, dir,
                        albumPart, artistPart, identity, key);
            }
            return cached;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean motionFieldCompatible(int known,
                                                 int entry) {
        return known == 0 || entry == 0 || known == entry;
    }

    private static String indexedMotionFile(
            Context ctx, File dir, String albumPart,
            String artistPart, ReleaseIdentity identity,
            String exactKey) {
        synchronized (MOTION_MIGRATION_LOCK) {
            try {
                SharedPreferences p = prefs(ctx);
                String indexKey = "motionIndex1:" + albumPart
                        + "|" + artistPart;
                // Beta v1.29.31: indeks alias kredit cast
                // dibaca bersama indeks persis; entri alias
                // tetap wajib album mentah sama dan field
                // tipe/tahun/jumlah lagu/rating kompatibel
                // di bawah, ambigu tetap tidak ditebak.
                LinkedHashMap<String, Boolean> indexed =
                        new LinkedHashMap<>();
                String raw = p.getString(indexKey, "");
                if (raw != null && !raw.isEmpty()) {
                    for (String e : raw.split("\n")) {
                        if (!e.isEmpty()) {
                            indexed.put(e, Boolean.FALSE);
                        }
                    }
                }
                for (String segment : motionAliasSegments(
                        identity.artist)) {
                    String aliasRaw = p.getString(
                            "motionIndex1:" + albumPart + "|"
                                    + segment, "");
                    if (aliasRaw == null
                            || aliasRaw.isEmpty()) {
                        continue;
                    }
                    for (String e : aliasRaw.split("\n")) {
                        if (!e.isEmpty()
                                && !indexed.containsKey(e)) {
                            indexed.put(e, Boolean.TRUE);
                        }
                    }
                }
                if (indexed.isEmpty()) return "";
                List<String> keep = new ArrayList<>();
                List<String> keepExact = new ArrayList<>();
                Set<String> compatible = new LinkedHashSet<>();
                Set<String> exactKnown = new LinkedHashSet<>();
                Set<String> exactKnownTypeYear =
                        new HashSet<>();
                Set<Integer> exactKnownRatings =
                        new HashSet<>();
                List<Integer> exactKnownCounts =
                        new ArrayList<>();
                int total = 0;
                int totalExact = 0;
                for (Map.Entry<String, Boolean> indexedEntry
                        : indexed.entrySet()) {
                    String entry = indexedEntry.getKey();
                    boolean aliasEntry =
                            indexedEntry.getValue();
                    total++;
                    if (!aliasEntry) totalExact++;
                    String[] parts = motionKeyParts(entry);
                    if (parts == null
                            || !parts[0].equals(albumPart)
                            || (!aliasEntry
                                    && !parts[1].equals(
                                            artistPart))) {
                        continue; // entri rusak, dibuang
                    }
                    File f = new File(dir,
                            sha256Hex(entry) + ".mp4");
                    if (!validMp4(f)) continue; // file hilang
                    if (!keep.contains(entry)) keep.add(entry);
                    if (!aliasEntry
                            && !keepExact.contains(entry)) {
                        keepExact.add(entry);
                    }
                    int type = motionKeyInt(parts[2]);
                    int year = motionKeyInt(parts[3]);
                    int count = motionKeyInt(parts[4]);
                    int rating = parts.length > 5
                            ? motionKeyInt(parts[5]) : -1;
                    // Kembaran rating diketahui tidak memakai
                    // file rating lain/legacy tanpa rating.
                    if (identity.explicitState >= 0
                            && rating != identity.explicitState) {
                        continue;
                    }
                    if (!motionFieldCompatible(
                                    identity.type, type)
                            || !motionFieldCompatible(
                                    identity.year, year)
                            || !motionFieldCompatible(
                                    identity.trackCount, count)) {
                        continue;
                    }
                    compatible.add(f.getAbsolutePath());
                    // Entri yang membuktikan semua field yang
                    // sudah diketahui (bukan sekadar kosong)
                    // menang atas entri bermeta kosong.
                    if ((identity.type == 0
                                    || type == identity.type)
                            && (identity.year == 0
                                    || year == identity.year)
                            && (identity.trackCount == 0
                                    || count
                                            == identity.trackCount)) {
                        exactKnown.add(f.getAbsolutePath());
                        exactKnownTypeYear.add(
                                type + "|" + year);
                        if (rating >= 0) {
                            exactKnownRatings.add(rating);
                        }
                        if (count > 0) {
                            exactKnownCounts.add(count);
                        }
                    }
                }
                if (keepExact.size() != totalExact) {
                    if (keepExact.isEmpty()) {
                        p.edit().remove(indexKey).apply();
                    } else {
                        StringBuilder joined =
                                new StringBuilder();
                        for (String e : keepExact) {
                            if (joined.length() > 0) {
                                joined.append('\n');
                            }
                            joined.append(e);
                        }
                        p.edit().putString(indexKey,
                                joined.toString()).apply();
                    }
                }
                // Beda jumlah lagu saja pada tipe+tahun
                // yang sama bukan rilisan lain (jumlah lagu
                // memang hanya skor di releaseScore, katalog
                // dan YTM bisa beda satu lagu): file mana
                // pun dari kelompok itu rilisan persis ini.
                // Beda tipe/tahun tetap ambigu, tidak ditebak.
                // Kembaran explicit/clean atau jumlah
                // lagu beda >1 di indeks tidak boleh
                // dipilih yang pertama: ambigu = tidak
                // ditebak, lookup katalog yang mutusin.
                boolean twinAmbiguous =
                        exactKnownRatings.size() > 1;
                if (!twinAmbiguous
                        && exactKnownCounts.size() > 1) {
                    int min = Collections.min(
                            exactKnownCounts);
                    int max = Collections.max(
                            exactKnownCounts);
                    twinAmbiguous = max - min > 1;
                }
                String chosen = !exactKnown.isEmpty()
                                && exactKnownTypeYear.size() == 1
                                && !twinAmbiguous
                        ? exactKnown.iterator().next()
                        : compatible.size() == 1
                                ? compatible.iterator().next()
                                : "";
                if (chosen.isEmpty()) return "";
                chosen = aliasMotionFile(dir,
                        new File(chosen), exactKey)
                        .getAbsolutePath();
                File chosenFile = new File(chosen);
                String chosenEntry = "";
                for (String entry : keep) {
                    File f = new File(dir,
                            sha256Hex(entry) + ".mp4");
                    if (f.getAbsolutePath().equals(chosen)) {
                        chosenEntry = entry;
                        break;
                    }
                }
                String[] cp = motionKeyParts(chosenEntry);
                MOTION_CACHE_KEY.set(chosenEntry);
                MOTION_CACHE_SOURCE.set(
                        "indeks file terbukti"
                        + (cp == null ? ""
                                : " (kunci "
                                        + chosenEntry.substring(0,
                                                chosenEntry
                                                        .indexOf(':'))
                                        + ", tipe="
                                        + typeName(motionKeyInt(
                                                cp[2]))
                                        + " tahun=" + cp[3]
                                        + " jumlahLagu=" + cp[4]
                                        + ")")
                        + "; file tersimpan "
                        + diagTime(chosenFile.lastModified()));
                chosenFile.setLastModified(
                        System.currentTimeMillis());
                // File positif menang atas negatif kunci
                // bermeta belum lengkap ini.
                p.edit().remove(exactKey + ":negAt")
                        .remove(exactKey + ":negMs").apply();
                return chosen;
            } catch (Throwable ignored) {
                return "";
            }
        }
    }

    /**
     * File existing dari sebelum indeks ada tidak punya
     * catatan kunci lengkapnya. Penemuan terbatas: hanya
     * kombinasi suffix yang kompatibel dengan field yang
     * sudah diketahui, dengan anggaran kandidat kecil supaya
     * thread IO tidak sibuk meng-hash puluhan ribu kunci.
     * Kombinasi di luar anggaran (mis. tahun+jumlah lagu
     * sama-sama belum diketahui) dilewati: indeks sesudah
     * kunjungan bermeta lengkap, atau lookup katalog
     * exact-release seperti sebelumnya, yang menanganinya.
     * Lebih dari satu file berbeda cocok = ambigu, tidak
     * ditebak. Kandidat yang ketemu dicatat ke indeks.
     */
    private static String discoverExistingMotionFile(
            Context ctx, File dir, String albumPart,
            String artistPart, ReleaseIdentity identity,
            String exactKey) {
        if (identity.type != 0 && identity.year != 0
                && identity.trackCount != 0) {
            return ""; // meta lengkap: kunci exact sudah dicek
        }
        List<Integer> types = new ArrayList<>();
        if (identity.type != 0) {
            types.add(identity.type);
            types.add(0);
        } else {
            types.add(TYPE_ALBUM);
            types.add(TYPE_SINGLE);
            types.add(TYPE_EP);
            types.add(0);
        }
        List<Integer> years = new ArrayList<>();
        if (identity.year != 0) {
            years.add(identity.year);
            years.add(0);
        } else {
            int maxYear = java.util.Calendar.getInstance()
                    .get(java.util.Calendar.YEAR) + 1;
            for (int y = maxYear; y >= 1900; y--) years.add(y);
            years.add(0);
        }
        List<Integer> counts = new ArrayList<>();
        if (identity.trackCount != 0) {
            counts.add(identity.trackCount);
            counts.add(0);
        } else {
            for (int c = 0; c <= 99; c++) counts.add(c);
        }
        if ((long) types.size() * years.size() * counts.size()
                > 900) {
            return "";
        }
        try {
            Set<String> fileNames = new HashSet<>();
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) fileNames.add(f.getName());
            }
            if (fileNames.isEmpty()) return "";
            Map<String, String> found =
                    new LinkedHashMap<>();
            Map<String, String> foundKey =
                    new LinkedHashMap<>();
            for (int type : types) {
                for (int year : years) {
                    for (int count : counts) {
                        String suffix = albumPart + "|"
                                + artistPart + "|" + type
                                + "|" + year + "|" + count;
                        String candidate = "motion18:" + suffix
                                + "|" + identity.explicitState;
                        if (candidate.equals(exactKey)) continue;
                        if (!fileNames.contains(
                                        sha256Hex(candidate)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion17:"
                                                        + suffix
                                                        + "|"
                                                        + identity
                                                                .explicitState)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion16:"
                                                        + suffix
                                                        + "|"
                                                        + identity
                                                                .explicitState)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion15:"
                                                        + suffix
                                                        + "|"
                                                        + identity
                                                                .explicitState)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion14:"
                                                        + suffix
                                                        + "|"
                                                        + identity
                                                                .explicitState)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion13:"
                                                        + suffix)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion12:"
                                                        + suffix)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion11:"
                                                        + suffix)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion10:"
                                                        + suffix)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion9:"
                                                        + suffix)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion8:"
                                                        + suffix)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion7:"
                                                        + suffix)
                                                + ".mp4")
                                && !fileNames.contains(
                                        sha256Hex("motion6:"
                                                        + suffix)
                                                + ".mp4")) {
                            continue;
                        }
                        String path = cachedOrMigratedMotion(
                                ctx, dir, candidate);
                        if (path.isEmpty()) continue;
                        rememberMotionFile(ctx, candidate);
                        found.put(path, type + "|" + year);
                        foundKey.put(path, candidate);
                        if (new HashSet<>(found.values())
                                .size() > 1) {
                            return ""; // beda tipe/tahun: ambigu
                        }
                    }
                }
            }
            if (found.isEmpty()) return "";
            MOTION_CACHE_KEY.set(foundKey.get(
                    found.keySet().iterator().next()));
            String inner = MOTION_CACHE_SOURCE.get();
            MOTION_CACHE_SOURCE.set(
                    "penemuan terbatas file lama suffix"
                    + " kompatibel"
                    + (inner == null || inner.isEmpty()
                            ? "" : "; " + inner));
            return found.keySet().iterator().next();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * v1.27.1: kunci motion7 membuang cache negatif lama,
     * tetapi nama file MP4 ikut berubah sehingga file
     * positif motion6 yang sudah terbukti bergerak yatim.
     * Migrasi hanya file positif dengan suffix identitas
     * persis sama (album/artis/tipe/tahun/jumlah lagu),
     * sebelum gate hemat data; negatif motion6 tidak
     * pernah dimigrasi. Exact-release tidak dilonggarkan.
     */
    private static String cachedOrMigratedMotion(
            Context ctx, File dir, String key) {
        synchronized (MOTION_MIGRATION_LOCK) {
            try {
                if (!dir.exists()) dir.mkdirs();
                File current = new File(dir,
                        sha256Hex(key) + ".mp4");
                if (validMp4(current)) {
                    MOTION_CACHE_KEY.set(key);
                    MOTION_CACHE_SOURCE.set(
                            "file cache kunci persis motion18"
                            + " (tersimpan "
                            + diagTime(current.lastModified())
                            + ", " + current.length()
                            + " byte)");
                    current.setLastModified(
                            System.currentTimeMillis());
                    rememberMotionFile(ctx, key);
                    return current.getAbsolutePath();
                }
                if (!key.startsWith("motion18:")) return "";
                // Beta v1.29.32: file positif motion16
                // suffix+rating persis sama dimigrasi dulu
                // (cover benar tidak berubah, negatif
                // motion16 tidak dibawa).
                // v1.29.7: file positif motion14 dengan
                // suffix+rating persis sama dimigrasi dulu
                // (cover yang sudah tampil tidak berubah,
                // negatif motion14 tidak dibawa). Rating
                // tak diketahui lanjut ke motion13..6 tanpa
                // rating seperti sebelumnya. Prov ikut
                // dimigrasi; prov v1/tanpa prov divalidasi
                // ulang pemanggil.
                String fullSuffix = key.substring(
                        "motion18:".length());
                List<String> legacyKeys = new ArrayList<>();
                // Beta v1.29.34: motion17 -> motion18
                // (platform/edisi/kredit umum); negatif
                // lama tidak dibawa, file positif
                // suffix+rating persis dimigrasi.
                legacyKeys.add("motion17:" + fullSuffix);
                legacyKeys.add("motion16:" + fullSuffix);
                legacyKeys.add("motion15:" + fullSuffix);
                legacyKeys.add("motion14:" + fullSuffix);
                if (key.endsWith("|-1")) {
                    String suffix = fullSuffix.substring(
                            0, fullSuffix.length() - 3);
                    for (String prefix : new String[]{
                            "motion13:", "motion12:",
                            "motion11:", "motion10:",
                            "motion9:", "motion8:",
                            "motion7:", "motion6:"}) {
                        legacyKeys.add(prefix + suffix);
                    }
                }
                File legacy = null;
                String legacyPrefix = "";
                String suffix = fullSuffix;
                for (String legacyKey : legacyKeys) {
                    File f = new File(dir,
                            sha256Hex(legacyKey) + ".mp4");
                    if (validMp4(f)) {
                        legacy = f;
                        legacyPrefix = legacyKey.substring(
                                0, legacyKey.indexOf(':') + 1);
                        suffix = legacyKey.substring(
                                legacyPrefix.length());
                        break;
                    }
                }
                if (legacy == null) return "";
                long legacyAt = legacy.lastModified();
                long legacyBytes = legacy.length();
                if (current.exists()) current.delete();
                boolean moved = legacy.renameTo(current);
                File chosen = moved && validMp4(current)
                        ? current : legacy;
                MOTION_CACHE_SOURCE.set(
                        "file cache migrasi " + legacyPrefix
                        + " suffix identitas persis sama"
                        + " (tersimpan " + diagTime(legacyAt)
                        + ", " + legacyBytes + " byte)");
                chosen.setLastModified(
                        System.currentTimeMillis());
                // Versi lama bisa sudah menulis negatif kunci lama
                // sesudah file yatim; file positif menang.
                // Bukti asal (prov) file lama ikut ke kunci
                // baru; tanpa prov, file divalidasi ulang
                // di latar oleh pemanggil.
                if (staleWork()) {
                    return chosen.getAbsolutePath();
                }
                SharedPreferences pp = prefs(ctx);
                String legacyProv = pp.getString(
                        legacyPrefix + suffix + ":prov", "");
                SharedPreferences.Editor ed = pp.edit()
                        .remove(key + ":negAt")
                        .remove(key + ":negMs");
                if (legacyProv != null && !legacyProv.isEmpty()) {
                    ed.putString(key + ":prov", legacyProv);
                }
                ed.apply();
                rememberMotionFile(ctx, key);
                return chosen.getAbsolutePath();
            } catch (Throwable ignored) {
                return "";
            }
        }
    }

    /** Hash SHA-256 penuh isi file (bukti asal cache). */
    private static String fileSha256(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) {
                sb.append(String.format(Locale.ROOT, "%02x", b));
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * v1.27.7 (Denny): file cache cover bergerak lama
     * tidak punya bukti asal. File yang diunduh aturan
     * identitas lama bisa berisi cover rilisan lain
     * (Animal) dan selama file itu ada lookup tidak
     * pernah jalan lagi. Validasi ulang sekali per kunci
     * per proses di latar, tanpa mengubah tampilan yang
     * sudah benar: katalog exact-release terverifikasi
     * editorial kosong definitif -> file dibuang dan
     * kunci negatif definitif ditulis; editorial ada ->
     * unduh ke file sementara dan bandingkan hash, sama
     * berarti file lama memang editorial rilisan ini
     * (bukti asal dicatat), beda berarti file diganti
     * unduhan kandidat terverifikasi. Token/jaringan/
     * parsial/no-match tidak membuang apa pun: file lama
     * tetap tampil dan validasi dicoba lagi proses
     * berikutnya. Exact-release tidak dilonggarkan:
     * fetchMotion yang sama, kandidat terverifikasi yang
     * sama.
     */
    private static void maybeRevalidateLegacyMotion(
            Context ctx, String cacheKey, String path,
            ReleaseIdentity identity, Diag origin) {
        // Identitas pemutar yang belum lengkap tidak
        // boleh menghapus file terbukti album lewat
        // validasi ulang (Beta v1.29.29).
        if (identity == null || identity.type == 0
                || identity.year == 0
                || identity.trackCount == 0) {
            return;
        }
        try {
            if (cacheKey == null || cacheKey.isEmpty()
                    || path == null || path.isEmpty()) return;
            String prov = prefs(ctx).getString(
                    cacheKey + ":prov", "");
            // Prov v2 memuat artis kandidat terverifikasi
            // (gerbang artis v1.27.8). Prov v1 hanya
            // id/nama/byte/hash: Animal KIDZ BOP tercatat
            // sah di v1, jadi v1 diperlakukan sama seperti
            // tanpa prov dan divalidasi ulang sekali.
            if (prov != null && (prov.startsWith("v3|")
                    || (prov.startsWith("v2|")
                            && !twinRisk(identity)))) return;
            if (!MOTION_REVALIDATED.add(cacheKey)) return;
            final Context app = ctx.getApplicationContext();
            final File file = new File(path);
            IO.execute(() -> {
                try {
                    revalidateLegacyMotion(app, cacheKey,
                            file, identity, origin);
                } catch (Throwable ignored) {}
            }, PRI_REVALIDATE, 0L);
        } catch (Throwable ignored) {}
    }

    private static void revalidateLegacyMotion(
            Context app, String cacheKey, File file,
            ReleaseIdentity identity, Diag origin) {
        if (!validMp4(file)) return;
        MotionResult r = fetchMotion(identity);
        if (staleWork()) return;
        if (r.diag != null) {
            if (origin == null) r.diag.record = false;
            else r.diag.copyIdentityFrom(origin);
        }
        SharedPreferences p = prefs(app);
        if (r.status == ST_DEFINITIVE) {
            // Rilisan persis terverifikasi tidak punya
            // editorial: file lama pasti bukan cover
            // rilisan ini. Buang + kunci definitif,
            // cover diam yang benar.
            long bytes = file.length();
            file.delete();
            p.edit().putLong(cacheKey + ":negAt",
                            System.currentTimeMillis())
                    .putLong(cacheKey + ":negMs",
                            NEG_DEFINITIVE_MS)
                    .putString(cacheKey + ":negWhy",
                            "terverifikasi-kosong: kandidat"
                                    + " persis editorial kosong,"
                                    + " file lama artis/versi"
                                    + " lain dibuang; negatif"
                                    + " 12 jam")
                    .remove(cacheKey + ":prov").apply();
            if (r.diag != null) {
                r.diag.source = "validasi ulang cache lama"
                        + " tanpa bukti asal (" + bytes
                        + " byte): katalog terverifikasi"
                        + " editorial kosong, file lama"
                        + " dibuang";
                r.diag.download = "file lama dibuang,"
                        + " tidak ada unduhan pengganti";
            }
            recordMotionDiag(app, cacheKey, identity,
                    "cache lama salah dibuang"
                            + " (terverifikasi-kosong)", r.diag);
            return;
        }
        if (r.status != ST_FOUND) {
            // Token/jaringan/parsial/no-match bukan bukti
            // file lama salah: jangan buang, jangan kunci.
            if (r.diag != null) {
                r.diag.source = "validasi ulang cache lama"
                        + " tanpa bukti asal: belum terbukti"
                        + " (" + motionStatusName(r.status)
                        + "), file lama dipertahankan";
            }
            recordMotionDiag(app, cacheKey, identity,
                    "validasi cache lama belum terbukti",
                    r.diag);
            return;
        }
        File tmp = new File(file.getParentFile(),
                file.getName() + ".reval");
        boolean ok = false;
        for (String url : r.urls) {
            if (downloadMotion(url, tmp)) { ok = true; break; }
        }
        if (!ok || !validMp4(tmp)) {
            tmp.delete();
            if (r.diag != null) {
                r.diag.source = "validasi ulang cache lama"
                        + " tanpa bukti asal: unduhan editorial"
                        + " pembanding gagal, file lama"
                        + " dipertahankan";
            }
            recordMotionDiag(app, cacheKey, identity,
                    "validasi cache lama unduhan gagal",
                    r.diag);
            return;
        }
        String oldHash = fileSha256(file);
        String newHash = fileSha256(tmp);
        boolean same = !oldHash.isEmpty()
                && oldHash.equals(newHash);
        if (same) {
            tmp.delete();
        } else {
            // Ganti atomik sebisa mungkin: file lama
            // dihapus hanya sesudah unduhan pengganti
            // terbukti valid.
            File bak = new File(file.getParentFile(),
                    file.getName() + ".bak");
            bak.delete();
            boolean movedOld = file.renameTo(bak);
            boolean movedNew = tmp.renameTo(file);
            if (!movedNew || !validMp4(file)) {
                file.delete();
                if (movedOld) bak.renameTo(file);
                tmp.delete();
                if (r.diag != null) {
                    r.diag.source = "validasi ulang cache"
                            + " lama: penggantian file gagal,"
                            + " file lama dipertahankan";
                }
                recordMotionDiag(app, cacheKey, identity,
                        "validasi cache lama gagal ganti",
                        r.diag);
                return;
            }
            bak.delete();
            file.setLastModified(System.currentTimeMillis());
        }
        p.edit().remove(cacheKey + ":negAt")
                .remove(cacheKey + ":negMs")
                .remove(cacheKey + ":negWhy")
                .putString(cacheKey + ":prov",
                        "v3|id=" + r.verifiedId
                                + "|nama=" + r.verifiedName
                                + "|artis=" + r.verifiedArtist
                                + "|byte=" + file.length()
                                + "|sha256=" + fileSha256(file))
                .apply();
        rememberMotionFile(app, cacheKey);
        if (r.diag != null) {
            r.diag.source = same
                    ? "validasi ulang cache lama tanpa bukti"
                            + " asal: hash sama dengan editorial"
                            + " kandidat terverifikasi, file"
                            + " dipertahankan + bukti asal dicatat"
                    : "validasi ulang cache lama tanpa bukti"
                            + " asal: hash beda, file diganti"
                            + " editorial kandidat terverifikasi";
            r.diag.download = same
                    ? "unduhan pembanding sama ("
                            + file.length() + " byte)"
                    : "file diganti (" + file.length()
                            + " byte)";
        }
        recordMotionDiag(app, cacheKey, identity,
                same ? "cache lama terbukti benar"
                        : "cache lama salah diganti", r.diag);
    }

    private static MotionSyncResult motionFileSync(
            Context app, String key, String albumPart,
            String artistPart, ReleaseIdentity identity,
            boolean allowNetwork, int mode, Diag diag) {
        appCtx = app.getApplicationContext();
        if (mode == MODE_FULL) {
            diag.setStage("fallback exhaustive cover");
        }
        File dir = new File(app.getCacheDir(), "apple_motion");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, sha256Hex(key) + ".mp4");
        MOTION_CACHE_SOURCE.remove();
        String cached = cachedOrMigratedMotion(app, dir, key);
        if (cached.isEmpty()) {
            cached = albumIdMotionFile(app, dir,
                    diag.albumId, identity, key);
        }
        if (cached.isEmpty()) {
            cached = indexedMotionFile(app, dir, albumPart,
                    artistPart, identity, key);
        }
        if (cached.isEmpty()) {
            // File dari sebelum indeks ada: penemuan
            // terbatas di thread IO ini (bukan main thread).
            cached = discoverExistingMotionFile(app, dir,
                    albumPart, artistPart, identity, key);
        }
        if (!cached.isEmpty()) {
            String src = MOTION_CACHE_SOURCE.get();
            diag.source = src == null || src.isEmpty()
                    ? "file cache lokal" : src;
            diag.download = "file cache lokal (tidak unduh, "
                    + new File(cached).length() + " byte)";
            diag.backgroundPending = false;
            diag.incomplete = false;
            diag.setStage("selesai file cache lokal");
            recordMotionDiag(app, key, identity,
                    "file cache lokal", diag);
            String ck = MOTION_CACHE_KEY.get();
            rememberMotionAlbumId(app, diag.albumId,
                    ck == null || ck.isEmpty() ? key : ck);
            if (allowNetwork) {
                maybeRevalidateLegacyMotion(app,
                        ck == null || ck.isEmpty() ? key : ck,
                        cached, identity, diag);
            }
            return new MotionSyncResult(cached, false);
        }
        if (!allowNetwork) {
            diag.source = "belum ada file lokal; lookup baru"
                    + " ditahan hemat data";
            diag.download = "ditahan hemat data";
            diag.backgroundPending = false;
            diag.setStage("selesai ditahan hemat data");
            recordMotionDiag(app, key, identity,
                    "ditahan hemat data, belum ada file lokal",
                    diag);
            return new MotionSyncResult("", false);
        }
        if (out.exists()) out.delete(); // partial/corrupt, refetch
        SharedPreferences p = prefs(app);
        clearStaleNoMatchLock(p, key);
        long negAt = p.getLong(key + ":negAt", 0);
        long negMs = p.getLong(key + ":negMs", 0);
        if (negAt > 0 && System.currentTimeMillis() - negAt < negMs) {
            String why = p.getString(key + ":negWhy", "");
            diag.source = "kunci negatif cover (lookup tidak"
                    + " diulang sampai sisa habis)"
                    + (why == null || why.isEmpty()
                            ? "" : "; alasan=" + why);
            diag.download = "tidak diunduh";
            diag.backgroundPending = false;
            diag.setStage("selesai kunci negatif cover");
            recordMotionDiag(app, key, identity,
                    "kunci negatif masih aktif", diag);
            return new MotionSyncResult("", false);
        }
        MotionResult r = fetchMotion(identity, mode, diag);
        if (r.status != ST_FOUND
                && r.status != ST_DEFINITIVE
                && r.status != ST_VERIFIED_PARTIAL
                && r.status != ST_TOKEN_FAIL
                && !identity.title.isEmpty()
                && !identity.album.isEmpty()) {
            // Lagu pertama bisa beda nama di katalog
            // (intro/penamaan) sehingga bukti lagu
            // gagal padahal rilisannya persis. Coba
            // sekali tanpa bukti lagu seperti barcode:
            // judul penuh + tipe + tahun + artis tetap
            // wajib cocok (artis provisional ditolak
            // releaseScore tanpa judul lagu), jadi
            // cover rilisan tetangga tetap tidak masuk.
            ReleaseIdentity noTrack = new ReleaseIdentity();
            noTrack.album = identity.album;
            noTrack.artist = identity.artist;
            noTrack.title = "";
            noTrack.meta = identity.meta;
            noTrack.type = identity.type;
            noTrack.year = identity.year;
            noTrack.trackCount = identity.trackCount;
            noTrack.edition = identity.edition;
            noTrack.explicitState = identity.explicitState;
            noTrack.artwork = identity.artwork;
            Diag retryDiag = new Diag();
            retryDiag.startedAt = diag.startedAt;
            retryDiag.copyIdentityFrom(diag);
            retryDiag.setStage("retry cover tanpa bukti lagu");
            diag.setStage("retry cover tanpa bukti lagu");
            MotionResult retry = fetchMotion(
                    noTrack, mode, retryDiag);
            if (retry.status == ST_FOUND
                    || retry.status == ST_VERIFIED_PARTIAL
                    || retry.status == ST_TOKEN_FAIL) {
                // Token gagal pada retry: jangan kunci
                // negatif dari hasil pertama.
                if (retry.diag != null) {
                    retry.diag.extra = (retry.diag.extra.isEmpty() ? ""
                            : retry.diag.extra + "; ")
                            + "retry-tanpa-bukti-lagu dipakai";
                }
                r = retry;
            } else if (r.diag != null && retry.diag != null) {
                r.diag.extra = (r.diag.extra.isEmpty() ? ""
                        : r.diag.extra + "; ")
                        + "retry-tanpa-bukti-lagu: "
                        + motionStatusName(retry.status)
                        + " kandidat=" + retry.diag.candCount
                        + " query-gagal=" + retry.diag.failCount
                        + " token=" + retry.diag.token;
            }
        }
        boolean downloaded = false;
        if (r.status == ST_FOUND) {
            diag.setStage("unduh editorial cover");
            if (r.diag != null) {
                r.diag.setStage("unduh editorial cover");
            }
            // Coba semua URL editorial rilisan persis ini
            // (persegi dulu, lalu tall) sebelum menyerah:
            // satu URL/varian gagal tidak boleh membuat
            // cover yang sebenarnya ada tetap diam.
            int tries = 0;
            for (String url : r.urls) {
                tries++;
                if (downloadMotion(url, out)) {
                    downloaded = true;
                    break;
                }
            }
            if (r.diag != null) {
                r.diag.download = downloaded
                        ? "berhasil (" + out.length()
                                + " byte, percobaan " + tries
                                + "/" + r.urls.size() + " URL)"
                        : "gagal semua " + r.urls.size()
                                + " URL editorial";
            }
        }
        if (downloaded && staleWork()) {
            // Cache dihapus selagi unduh: file lama
            // tidak menghidupkan cache lagi.
            out.delete();
            return new MotionSyncResult("", false);
        }
        if (downloaded) {
            // Bukti asal: file ini unduhan editorial
            // kandidat katalog terverifikasi exact-release
            // (id + nama + ukuran + hash file), jadi
            // validasi ulang file lama tidak menyentuhnya.
            p.edit().remove(key + ":negAt").remove(key + ":negMs")
                    .remove(key + ":negWhy")
                    .putString(key + ":prov",
                            "v3|id=" + r.verifiedId
                                    + "|nama=" + r.verifiedName
                                    + "|artis=" + r.verifiedArtist
                                    + "|byte=" + out.length()
                                    + "|sha256=" + fileSha256(out))
                    .apply();
            rememberMotionFile(app, key, identity.artist,
                    r.verifiedArtist);
            rememberMotionAlbumId(app,
                    diag.albumId.isEmpty() && r.diag != null
                            ? r.diag.albumId : diag.albumId,
                    key);
            pruneMotion(dir);
            if (r.diag != null) {
                r.diag.source = "unduhan baru editorial dari"
                        + " kandidat terverifikasi";
                r.diag.backgroundPending = false;
                r.diag.incomplete = false;
                r.diag.setStage("selesai cover ketemu");
            }
            diag.backgroundPending = false;
            recordMotionDiag(app, key, identity,
                    "ketemu", r.diag);
            return new MotionSyncResult(
                    out.getAbsolutePath(), false);
        }
        if (mode == MODE_FAST
                && r.status != ST_DEFINITIVE) {
            Diag outDiag = r.diag == null ? diag : r.diag;
            outDiag.backgroundPending = true;
            outDiag.setStage("fallback exhaustive cover");
            outDiag.extra = (outDiag.extra.isEmpty() ? ""
                    : outDiag.extra + "; ")
                    + "jalur cepat: "
                    + (r.status == ST_FOUND
                            ? "editorial ketemu, unduhan gagal"
                            : motionStatusName(r.status))
                    + ", fallback latar lanjut";
            diag.backgroundPending = true;
            diag.incomplete = outDiag.incomplete;
            diag.seedUsed = outDiag.seedUsed;
            diag.setStage("fallback exhaustive cover");
            recordMotionDiag(app, key, identity,
                    "sedang dicari (fallback latar)", outDiag);
            return new MotionSyncResult("", true);
        }
        if (r.status == ST_TOKEN_FAIL) {
            // v1.27.4: kegagalan token bukan bukti rilisan;
            // negatif cover TIDAK ditulis, hanya throttle
            // token yang menahan percobaan berikutnya.
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai cover " + motionStatusName(r.status));
            }
            recordMotionDiag(app, key, identity,
                    "token-gagal, negatif tidak ditulis"
                            + " (throttle token saja)", r.diag);
            return new MotionSyncResult("", false);
        }
        if (r.status == ST_VERIFIED_PARTIAL) {
            // Rilisan persis terverifikasi kosong di
            // storefront inti, storefront tambahan belum
            // menjawab: jangan kunci negatif; buka
            // berikutnya mencoba storefront tambahan lagi.
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai cover " + motionStatusName(r.status));
            }
            recordMotionDiag(app, key, identity,
                    "terverifikasi-parsial, negatif tidak"
                            + " ditulis", r.diag);
            return new MotionSyncResult("", false);
        }
        // v1.29: kandidat 0 bukan bukti ketiadaan, tidak
        // dikunci negatif (lihat barcode).
        if (r.status == ST_NO_MATCH) {
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai cover " + motionStatusName(r.status));
            }
            recordMotionDiag(app, key, identity,
                    "tidak-cocok/kosong, negatif tidak ditulis",
                    r.diag);
            return new MotionSyncResult("", false);
        }
        // Beta v1.29.20: sementara-gagal, kandidat-belum-
        // habis, dan unduhan editorial gagal tidak dikunci
        // negatif; buka berikutnya mencoba lagi. Hanya
        // terverifikasi-kosong definitif yang dikunci.
        if (r.status == ST_FOUND || r.status == ST_TRANSIENT
                || r.status == ST_SHORT) {
            diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai cover " + motionStatusName(r.status));
            }
            recordMotionDiag(app, key, identity,
                    (r.status == ST_FOUND
                            ? "editorial ketemu, unduhan gagal"
                            : motionStatusName(r.status))
                            + ", negatif tidak ditulis", r.diag);
            return new MotionSyncResult("", false);
        }
        // File bisa baru dibuktikan halaman album
        // selagi lookup ini jalan: cek lagi sebelum
        // menulis kunci negatif definitif.
        String provenNow = albumIdMotionFile(app, dir,
                diag.albumId, identity, key);
        if (provenNow.isEmpty()) {
            provenNow = indexedMotionFile(app, dir,
                    albumPart, artistPart, identity, key);
        }
        if (!provenNow.isEmpty()) {
            diag.source = MOTION_CACHE_SOURCE.get();
            diag.download = "file cache lokal (tidak unduh, "
                    + new File(provenNow).length() + " byte)";
            diag.backgroundPending = false;
            diag.setStage("selesai file terbukti album");
            recordMotionDiag(app, key, identity,
                    "file cache lokal", diag);
            return new MotionSyncResult(provenNow, false);
        }
        if (staleWork()) {
            return new MotionSyncResult("", false);
        }
        long duration = NEG_DEFINITIVE_MS;
        p.edit().putLong(key + ":negAt", System.currentTimeMillis())
                .putLong(key + ":negMs", duration)
                .putString(key + ":negWhy",
                        (r.status == ST_FOUND
                                ? "editorial ketemu, unduhan gagal"
                                : motionStatusName(r.status))
                                + (r.diag != null
                                        && !r.diag.extra.isEmpty()
                                        ? ": " + r.diag.extra
                                        : ""))
                .apply();
        diag.backgroundPending = false;
            if (r.diag != null) {
                r.diag.backgroundPending = false;
                r.diag.setStage("selesai cover " + motionStatusName(r.status));
            }
            recordMotionDiag(app, key, identity,
                r.status == ST_FOUND
                        ? "editorial ketemu, unduhan gagal"
                        : motionStatusName(r.status), r.diag);
        return new MotionSyncResult("", false);
    }

    private static String sha256Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16 && i < d.length; i++) {
                sb.append(String.format(Locale.ROOT, "%02x", d[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** Cached/downloaded file is a plausible mp4 (size + ftyp box). */
    private static boolean validMp4(File f) {
        if (f == null || f.length() < MIN_MOTION_BYTES) return false;
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] head = new byte[12];
            int n = in.read(head);
            return n >= 8 && head[4] == 'f' && head[5] == 't'
                    && head[6] == 'y' && head[7] == 'p';
        } catch (Throwable t) {
            return false;
        }
    }

    /** Player error: drop the cached file so next open retries. */
    public static void invalidateMotion(String path) {
        try {
            if (path != null && !path.isEmpty()) {
                new File(path).delete();
            }
        } catch (Throwable ignored) {}
    }

    private static void pruneMotion(File dir) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(),
                    b.lastModified()));
            long total = 0;
            for (File f : fs) total += f.length();
            int count = fs.length;
            for (File f : fs) {
                // Beta v1.29.34: file cover terbukti
                // disimpan lebih lama (48 file/192MB
                // cache yang bisa dihapus pengguna),
                // bukan 12 file yang cepat tergeser.
                if (count <= 48
                        && total <= 192L * 1024 * 1024) break;
                long len = f.length();
                if (f.delete()) { count--; total -= len; }
            }
        } catch (Throwable ignored) {}
    }

    /** Master m3u8 -> avc1 variants -> init+segment ranges -> file.
     *  Varian avc1 dicoba berurutan dari yang paling dekat
     *  720px: satu varian gagal diunduh tidak boleh membuat
     *  cover bergerak yang ada tetap diam. */
    private static boolean downloadMotion(String masterUrl, File out) {
        try {
            String path = masterUrl;
            int qi = path.indexOf('?');
            if (qi >= 0) path = path.substring(0, qi);
            if (path.toLowerCase(Locale.ROOT).endsWith(".mp4")) {
                return downloadDirect(masterUrl, out);
            }
            Http mh = getHttpRetry(masterUrl, null, 512 * 1024);
            if (mh.code != 200 || !mh.body.contains("#EXTM3U")) {
                return false;
            }
            if (!mh.body.contains("#EXT-X-STREAM-INF")) {
                // The editorial URL already is the variant playlist.
                return downloadVariant(masterUrl, mh.body, out);
            }
            for (String variant : pickVariants(mh.body, masterUrl)) {
                Http ph = getHttpRetry(variant, null, 512 * 1024);
                if (ph.code != 200 || !ph.body.contains("#EXTM3U")) {
                    continue;
                }
                if (downloadVariant(variant, ph.body, out)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Satu playlist varian -> file MP4 utuh, atau false. */
    private static boolean downloadVariant(String variant,
                                           String playlist,
                                           File out) {
        try {
            List<String[]> parts = new ArrayList<>();
            Map<String, Long> nextOffset = new HashMap<>();
            String pendingRange = "";
            for (String raw : playlist.split("\n")) {
                String line = raw.trim();
                if (line.startsWith("#EXT-X-MAP:")) {
                    String uri = attr(line, "URI");
                    if (!uri.isEmpty()) {
                        String abs = resolve(variant, uri);
                        parts.add(new String[]{abs, absolutizeRange(
                                attr(line, "BYTERANGE"), abs, nextOffset)});
                    }
                } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                    pendingRange = line.substring(17).trim();
                } else if (!line.isEmpty() && !line.startsWith("#")) {
                    String abs = resolve(variant, line);
                    parts.add(new String[]{abs, absolutizeRange(
                            pendingRange, abs, nextOffset)});
                    pendingRange = "";
                }
            }
            if (parts.isEmpty() || parts.size() > 2000) return false;
            File tmp = new File(out.getAbsolutePath() + ".tmp");
            // v1.29.5 percepat muat video cover: segmen
            // byte-range diunduh paralel 4 jalur lalu
            // ditulis berurutan persis seperti semula.
            // Hanya bila semua panjang range diketahui dan
            // totalnya di bawah batas (memori terbatas);
            // selain itu jalur berurutan lama. Isi file,
            // urutan, retry, dan validasi tidak berubah.
            long knownTotal = 0;
            boolean allKnown = parts.size() > 1;
            for (String[] part : parts) {
                int at = part[1] == null ? -1
                        : part[1].indexOf('@');
                if (at <= 0) { allKnown = false; break; }
                try {
                    knownTotal += Long.parseLong(
                            part[1].substring(0, at).trim());
                } catch (Throwable t) {
                    allKnown = false; break;
                }
                if (knownTotal > MAX_MOTION_BYTES) {
                    allKnown = false; break;
                }
            }
            long total = 0;
            if (allKnown) {
                ExecutorService segIo =
                        Executors.newFixedThreadPool(4, r -> {
                            Thread t = new Thread(r,
                                    "apple-seg");
                            t.setDaemon(true);
                            return t;
                        });
                try {
                    List<java.util.concurrent.Future<byte[]>>
                            futs = new ArrayList<>();
                    for (String[] part : parts) {
                        final String[] p = part;
                        futs.add(segIo.submit(() -> {
                            byte[] data = getRange(p[0], p[1]);
                            if (data.length == 0) {
                                try { Thread.sleep(300); }
                                catch (Throwable ignored) {}
                                data = getRange(p[0], p[1]);
                            }
                            return data;
                        }));
                    }
                    try (FileOutputStream fos =
                            new FileOutputStream(tmp)) {
                        for (java.util.concurrent.Future<byte[]>
                                f : futs) {
                            byte[] data = f.get(90,
                                    TimeUnit.SECONDS);
                            if (data == null
                                    || data.length == 0) {
                                tmp.delete();
                                return false;
                            }
                            fos.write(data);
                            total += data.length;
                            if (total > MAX_MOTION_BYTES) {
                                tmp.delete();
                                return false;
                            }
                        }
                    }
                } finally {
                    segIo.shutdownNow();
                }
            } else {
                try (FileOutputStream fos =
                        new FileOutputStream(tmp)) {
                    for (String[] part : parts) {
                        byte[] data = getRange(part[0], part[1]);
                        if (data.length == 0) {
                            try { Thread.sleep(300); }
                            catch (Throwable ignored) {}
                            data = getRange(part[0], part[1]);
                        }
                        if (data.length == 0) {
                            tmp.delete(); return false;
                        }
                        fos.write(data);
                        total += data.length;
                        if (total > MAX_MOTION_BYTES) {
                            tmp.delete();
                            return false;
                        }
                    }
                }
            }
            if (total < MIN_MOTION_BYTES || !validMp4(tmp)) {
                tmp.delete();
                return false;
            }
            if (out.exists()) out.delete();
            return tmp.renameTo(out);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * HLS byte ranges may omit the offset, meaning "continue where
     * the previous range of the same URI ended". Resolve that here;
     * ignoring it re-downloaded the whole file per segment.
     */
    private static String absolutizeRange(String range, String uri,
                                          Map<String, Long> nextOffset) {
        if (range == null || range.trim().isEmpty()) return "";
        try {
            String[] ab = range.trim().split("@");
            long len = Long.parseLong(ab[0].trim());
            long off = ab.length > 1
                    ? Long.parseLong(ab[1].trim())
                    : (nextOffset.containsKey(uri)
                            ? nextOffset.get(uri) : 0L);
            if (len <= 0 || off < 0 || len > MAX_MOTION_BYTES) return "";
            nextOffset.put(uri, off + len);
            return len + "@" + off;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Direct mp4 editorial URL (no playlist) streamed to cache. */
    private static boolean downloadDirect(String url, File out) {
        HttpURLConnection c = null;
        File tmp = new File(out.getAbsolutePath() + ".tmp");
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return false;
            long total = 0;
            try (InputStream in = c.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                    total += n;
                    if (total > MAX_MOTION_BYTES) {
                        tmp.delete();
                        return false;
                    }
                }
            }
            if (total < MIN_MOTION_BYTES || !validMp4(tmp)) {
                tmp.delete();
                return false;
            }
            if (out.exists()) out.delete();
            return tmp.renameTo(out);
        } catch (Throwable t) {
            tmp.delete();
            return false;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String attr(String line, String name) {
        Matcher m = Pattern.compile(name + "=\"([^\"]+)\"").matcher(line);
        if (m.find()) return m.group(1);
        m = Pattern.compile(name + "=([^,]+)").matcher(line);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String resolve(String base, String uri) {
        try { return new URL(new URL(base), uri).toString(); }
        catch (Throwable t) { return uri; }
    }

    /** avc1 only (HEVC not on every phone), widths near 720
     *  first; at most three variants are tried. */
    private static List<String> pickVariants(String master,
                                             String base) {
        List<String[]> scored = new ArrayList<>();
        String[] lines = master.split("\n");
        for (int i = 0; i < lines.length - 1; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
            String codecs = attr(line, "CODECS").toLowerCase(Locale.ROOT);
            // avc1/h264 atau tanpa CODECS; HEVC murni dilewati
            // karena tidak semua HP bisa memutarnya.
            if (!codecs.isEmpty() && !codecs.contains("avc1")
                    && !codecs.contains("h264")) continue;
            String uri = "";
            for (int j = i + 1; j < lines.length; j++) {
                String cand = lines[j].trim();
                if (cand.isEmpty() || cand.startsWith("#")) continue;
                uri = cand;
                break;
            }
            if (uri.isEmpty()) continue;
            int width = 0;
            Matcher m = Pattern.compile("RESOLUTION=(\\d+)x").matcher(line);
            if (m.find()) width = Integer.parseInt(m.group(1));
            int score = Math.abs(width - 720);
            if (width > 0 && width < 486) score += 400;
            if (width > 720) score += width - 720; // prefer <=720 file
            scored.add(new String[]{
                    String.valueOf(score), resolve(base, uri)});
        }
        Collections.sort(scored, (a, b) -> Integer.compare(
                Integer.parseInt(a[0]), Integer.parseInt(b[0])));
        List<String> out = new ArrayList<>();
        for (String[] e : scored) {
            if (!out.contains(e[1])) out.add(e[1]);
            if (out.size() >= 3) break;
        }
        return out;
    }

    private static byte[] getRange(String url, String range) {
        HttpURLConnection c = null;
        try {
            long wantLen = -1;
            long wantOff = 0;
            if (range != null && range.contains("@")) {
                String[] ab = range.split("@");
                wantLen = Long.parseLong(ab[0].trim());
                wantOff = Long.parseLong(ab[1].trim());
            }
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
            if (wantLen > 0) {
                c.setRequestProperty("Range", "bytes=" + wantOff + "-"
                        + (wantOff + wantLen - 1));
            }
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return new byte[0];
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            long deadline = System.currentTimeMillis() + 30000;
            while ((n = in.read(buf)) > 0) {
                if (System.currentTimeMillis() > deadline) {
                    in.close(); return new byte[0];
                }
                out.write(buf, 0, n);
                if (out.size() > MAX_MOTION_BYTES) {
                    in.close(); return new byte[0];
                }
            }
            in.close();
            byte[] data = out.toByteArray();
            if (wantLen > 0 && data.length > wantLen) {
                // Server ignored Range (200 with whole file): slice
                // the requested window instead of concatenating it all.
                long from = code == 200 ? wantOff : 0;
                if (from + wantLen > data.length) return new byte[0];
                return Arrays.copyOfRange(data, (int) from,
                        (int) (from + wantLen));
            }
            return data;
        } catch (Throwable t) {
            return new byte[0];
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void deliver(Callback cb, String url) {
        if (cb != null) MAIN.post(() -> {
            try { cb.onUrl(url == null ? "" : url); }
            catch (Throwable ignored) {}
        });
    }

    // ---- candidate search --------------------------------------------------

    private static final class MotionResult {
        final int status;
        final List<String> urls;
        Diag diag;
        // Kandidat katalog terverifikasi yang memberi
        // editorial ini (bukti asal file cache).
        long verifiedId = 0;
        String verifiedName = "";
        String verifiedArtist = "";
        MotionResult(int status, String url) {
            this.status = status;
            this.urls = url == null || url.isEmpty()
                    ? Collections.emptyList()
                    : Collections.singletonList(url);
        }
        MotionResult(int status, List<String> urls) {
            this.status = status;
            this.urls = urls == null
                    ? Collections.emptyList() : urls;
        }
    }

    private static final class Candidate {
        long id;
        int score;
        String name = "", artist = "";
        int trackCount = 0;
        int year = 0;
        int type = TYPE_UNKNOWN;
        int titleScore = 0;
        int explicitState = -1;
        String artwork = "";
        boolean verified = false;
    }

    // v1.27.3: kandidat yang sama dipakai cover bergerak
    // dan barcode (dulu collectCandidates jalan dua kali
    // dari nol = beban iTunes dobel, gampang 429). Hanya
    // hasil bersih (tanpa gagal, ada kandidat) yang
    // disimpan sebentar; hasil gagal tidak pernah dibagi.
    private static final Map<String, SearchState> CAND_CACHE =
            new LinkedHashMap<String, SearchState>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, SearchState> e) {
                    return size() > 24;
                }
            };
    private static final Map<String, Long> CAND_CACHE_AT =
            new HashMap<>();

    private static String candidateCacheKey(ReleaseIdentity id) {
        List<String> edition = new ArrayList<>(id.edition);
        Collections.sort(edition);
        return id.album + "|" + id.artist + "|" + id.title
                + "|" + id.type + "|" + id.year + "|"
                + id.trackCount + "|" + edition + "|"
                + id.allowVariousNoTrack + "|" + id.explicitState;
    }

    // v1.27.4 dedupe in-flight: cover bergerak (thread IO)
    // dan barcode (thread INFO_IO) yang membuka rilisan
    // yang sama bersamaan berbagi SATU collectCandidates,
    // bukan dua rentetan query iTunes yang saling memicu
    // 429. Penunggu menerima hasil yang sama persis
    // (termasuk hasil gagal; hasil gagal tetap tidak masuk
    // CAND_CACHE, jadi buka berikutnya mencari lagi).
    // Beta v1.29.19 percepat barcode: retry tanpa bukti
    // lagu memakai kandidat pencarian berbukti lagu yang
    // baru saja jalan untuk rilisan yang sama, bukan
    // mengulang seluruh pencarian storefront dari nol.
    private static final Map<String, SearchState>
            CAND_BY_RELEASE = new LinkedHashMap<String,
                    SearchState>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, SearchState> e) {
                    return size() > 24;
                }
            };
    private static final Map<String, Long> CAND_BY_RELEASE_AT =
            new HashMap<>();

    private static String releaseCacheKey(ReleaseIdentity id) {
        List<String> edition = new ArrayList<>(id.edition);
        Collections.sort(edition);
        return id.album + "|" + id.artist + "|" + id.type
                + "|" + id.year + "|" + id.trackCount + "|"
                + edition + "|" + id.explicitState;
    }

    /** Beta v1.29.27: satu job kandidat dibagi cover
     *  dan barcode. Fase cepat selesai/ditunggu lebih
     *  dulu; fase exhaustive job yang sama lanjut di
     *  latar tanpa mengulang query berhasil. */
    private static final class CandJob {
        final String key;
        final ReleaseIdentity identity;
        final SearchState state = new SearchState();
        final CountDownLatch fastDone = new CountDownLatch(1);
        final CountDownLatch fullDone = new CountDownLatch(1);
        volatile boolean cancelled = false;
        volatile boolean fastSubmitted = false;
        volatile boolean fullSubmitted = false;
        volatile boolean fastFinished = false;
        volatile boolean fullFinished = false;
        volatile boolean seedUsed = false;
        volatile String stage = "antre jalur cepat";
        volatile int priority = PRI_NORMAL;
        volatile long seq = 0;

        CandJob(String key, ReleaseIdentity identity) {
            this.key = key;
            this.identity = identity;
        }
    }

    private static final Map<String, CandJob> CAND_JOBS =
            new HashMap<>();

    /** Kandidat judul+artis persis sudah ketemu: berhenti
     *  mencari, jangan bakar kuota iTunes untuk query
     *  redundan yang bisa 429 dan mengunci hasil. */
    private static boolean hasExactCandidate(SearchState st,
                                             ReleaseIdentity id) {
        for (Candidate c : st.candidateList()) {
            // Jumlah lagu wajib kompatibel: Single 1 lagu
            // setitle+seartis bukan bukti rilisan 6 lagu
            // sudah ketemu; berhenti mencari di situ bisa
            // melewatkan kandidat persis 6 lagu (WILD).
            // Beta v1.29.32: kandidat franchise persis
            // (semua field persis, lagu diketahui untuk
            // bukti katalog) juga kandidat persis yang
            // menghentikan pencarian redundan, walau
            // judul deskriptor 90 dan artis cast -1.
            if (franchiseArtistExact(c.name, c.artist,
                    c.trackCount, c.type == TYPE_SINGLE,
                    c.year, c.explicitState,
                    c.titleScore, id)) {
                return true;
            }
            if (c.titleScore >= 100
                    && (id.explicitState < 0
                            || c.explicitState == id.explicitState)
                    && artistScoreRelease(c.artist, c.name, id) >= 70
                    && (id.trackCount == 0 || c.trackCount == 0
                            || Math.abs(c.trackCount
                                    - id.trackCount) <= 1)
                    && (id.type == TYPE_UNKNOWN
                            || c.type == id.type)
                    && (id.year == 0 || c.year == 0
                            || Math.abs(c.year - id.year) <= 1
                            || yearDiffSameListing(c.name,
                                    c.artist, c.trackCount,
                                    c.type == TYPE_SINGLE,
                                    c.year, c.titleScore, id))) {
                return true;
            }
        }
        return false;
    }

    private static final class SearchState {
        /** collectionId -> best candidate, first-seen order kept. */
        final LinkedHashMap<Long, Candidate> cands =
                new LinkedHashMap<>();
        volatile int failCount = 0;
        /** "ID:429, US:0" ringkas untuk diagnostik tahap. */
        final List<String> queryFails = new ArrayList<>();
        final List<String> rejected = new ArrayList<>();
        final List<Integer> rejectedRank = new ArrayList<>();
        final Set<String> rejectedSeen = new HashSet<>();
        // Beta v1.29.27: query yang sudah berhasil tidak
        // diulang fase exhaustive; query yang sedang jalan
        // tidak diduplikasi race/fallback. Set ini dibagi
        // state pecahan race yang sama.
        Set<String> queryOk = Collections.synchronizedSet(
                new HashSet<String>());
        Set<String> queryInflight = Collections.synchronizedSet(
                new HashSet<String>());
        volatile boolean incomplete = false;
        volatile boolean seedUsed = false;
        volatile String stage = "";

        SearchState part() {
            SearchState part = new SearchState();
            part.queryOk = queryOk;
            part.queryInflight = queryInflight;
            return part;
        }

        boolean claimQuery(String key) {
            synchronized (queryOk) {
                if (queryOk.contains(key)
                        || queryInflight.contains(key)) {
                    return false;
                }
                queryInflight.add(key);
                return true;
            }
        }

        void finishQuery(String key, boolean ok) {
            synchronized (queryOk) {
                queryInflight.remove(key);
                if (ok) queryOk.add(key);
            }
        }

        void add(Candidate cand) {
            if (cand == null || cand.id <= 0
                    || cand.score < 0) return;
            synchronized (this) {
                Candidate old = cands.get(cand.id);
                if (old == null || cand.score > old.score
                        || (cand.verified && !old.verified)) {
                    if (old != null && old.verified) {
                        cand.verified = true;
                    }
                    cands.put(cand.id, cand);
                }
            }
        }

        void addRejected(long id, int rank, String text) {
            String seenKey = id + "|" + text;
            synchronized (this) {
                if (id <= 0 || !rejectedSeen.add(seenKey)) {
                    return;
                }
                int at = 0;
                while (at < rejectedRank.size()
                        && rejectedRank.get(at) >= rank) at++;
                rejected.add(at, text);
                rejectedRank.add(at, rank);
                while (rejected.size() > 12) {
                    rejected.remove(rejected.size() - 1);
                    rejectedRank.remove(
                            rejectedRank.size() - 1);
                }
            }
        }

        boolean hasCandidates() {
            synchronized (this) { return !cands.isEmpty(); }
        }

        int candidateCount() {
            synchronized (this) { return cands.size(); }
        }

        List<Candidate> candidateList() {
            synchronized (this) {
                return new ArrayList<>(cands.values());
            }
        }

        SearchState snapshot() {
            SearchState out = new SearchState();
            synchronized (this) {
                out.cands.putAll(cands);
                out.failCount = failCount;
                out.queryFails.addAll(queryFails);
                out.rejected.addAll(rejected);
                out.rejectedRank.addAll(rejectedRank);
                out.rejectedSeen.addAll(rejectedSeen);
                out.incomplete = incomplete;
                out.seedUsed = seedUsed;
                out.stage = stage;
            }
            out.queryOk = queryOk;
            out.queryInflight = queryInflight;
            return out;
        }
    }

    private static String candidateText(Candidate cand) {
        return cand.name + " | " + cand.artist
                + " | tipe=" + typeName(cand.type)
                + " tahun=" + cand.year
                + " jumlahLagu=" + cand.trackCount
                + " id=" + cand.id
                + " skor=" + cand.score
                + " skorJudul=" + cand.titleScore
                + " rating=" + (cand.explicitState == 1
                        ? "explicit" : cand.explicitState == 0
                        ? "clean" : "-");
    }

    /** Alasan gerbang identitas menolak kandidat, dinilai
     *  dengan urutan pemeriksaan yang sama seperti
     *  releaseScore. Hanya untuk diagnostik; keputusan
     *  terima/tolak tetap releaseScore sendiri. */
    private static String rejectReason(String appleName,
                                       String appleArtist,
                                       int appleTrackCount,
                                       boolean appleSingle,
                                       int appleYear,
                                       int appleExplicit,
                                       ReleaseIdentity id) {
        String ours = !id.album.isEmpty() ? id.album : id.title;
        int ts = releaseTitleScore(appleName, ours);
        if (ts < 90) return "judul tidak cocok (skorJudul="
                + ts + ")";
        if (!franchiseCore(appleName, appleArtist, id)
                .isEmpty()
                && !franchiseArtistExact(appleName,
                        appleArtist, appleTrackCount,
                        appleSingle, appleYear, appleExplicit, ts, id)) {
            return "franchise-sebagai-artis tidak persis"
                    + " (tipe/tahun/jumlahLagu/edisi/rating"
                    + " wajib persis + lagu diketahui;"
                    + " kandidat tipe="
                    + typeName(candidateType(appleName,
                            appleTrackCount, appleSingle))
                    + " tahun=" + appleYear
                    + " jumlahLagu=" + appleTrackCount
                    + ", kita tipe=" + typeName(id.type)
                    + " tahun=" + id.year
                    + " jumlahLagu=" + id.trackCount + ")";
        }
        int as = artistScoreRelease(appleArtist, appleName, id);
        if (as < 70 && id.title.isEmpty()) {
            return "artis tidak cocok tanpa bukti lagu"
                    + " (skorArtis=" + as + ")";
        }
        Set<String> candEdition = editionMarkers(appleName);
        if (!editionsEqual(candEdition, id.edition)
                && !deluxeSameListing(appleName, appleTrackCount,
                        appleSingle, appleYear, ts, id)
                && !internationalSameListing(appleName,
                        appleTrackCount, appleSingle,
                        appleYear, ts, id)
                && !editionVariantSameListing(appleName,
                        appleTrackCount, appleSingle,
                        appleYear, appleExplicit, ts, id)) {
            return "edisi beda (kandidat=" + candEdition
                    + ", kita=" + id.edition + ")";
        }
        int ct = candidateType(appleName, appleTrackCount,
                appleSingle);
        if (id.type != TYPE_UNKNOWN && ct != id.type) {
            boolean unmarkedEp = id.type == TYPE_EP
                    && ct == TYPE_ALBUM
                    && markerType(appleName) == TYPE_UNKNOWN
                    && appleTrackCount > 1
                    && appleTrackCount <= 7;
            boolean crossType = crossSingleEp(appleName,
                    appleTrackCount, appleSingle, appleYear,
                    as, id);
            if (!unmarkedEp && !crossType) {
                return "tipe beda (kandidat="
                        + typeName(ct) + ", kita="
                        + typeName(id.type)
                        + ", jumlahLagu kandidat="
                        + appleTrackCount + " kita="
                        + id.trackCount + ")";
            }
        } else if (id.type == TYPE_UNKNOWN
                && !id.album.isEmpty() && id.title.isEmpty()
                && ct != TYPE_ALBUM) {
            return "tipe " + typeName(ct)
                    + " tanpa judul lagu untuk bukti katalog";
        }
        if (id.trackCount > 0 && appleTrackCount > 0
                && Math.abs(appleTrackCount
                        - id.trackCount) > 1) {
            return "jumlah lagu beda >1 (kandidat="
                    + appleTrackCount + ", kita="
                    + id.trackCount + ")";
        }
        if (id.year > 0 && appleYear > 0
                && Math.abs(appleYear - id.year) > 1
                && !yearDiffSameListing(appleName, appleArtist,
                        appleTrackCount, appleSingle,
                        appleYear, ts, id)) {
            return "tahun beda (kandidat=" + appleYear
                    + ", kita=" + id.year + ")";
        }
        return "identitas ditolak gerbang rilisan";
    }

    /** Beta v1.29.32: peringkat diagnostik kandidat
     *  ditolak yang adil. Dulu hanya skorJudul*10 +
     *  skorArtis, jadi single setitle/seartis (100/100)
     *  memenuhi 12 slot laporan dan kandidat album
     *  persis tahun/jumlah lagu/tipe (judul deskriptor
     *  60-90, artis cast provisional) terdorong keluar
     *  — diagnostik Lemonade Mouth tidak memperlihatkan
     *  kandidat persisnya sendiri. Kini tiap field
     *  identitas yang persis sama (tipe, tahun, jumlah
     *  lagu, edisi/bahasa, rating bila diketahui)
     *  berbobot lebih besar daripada selisih skor
     *  judul+artis maksimum, jadi kandidat persis
     *  selalu di atas single setitle yang tipe/jumlah
     *  lagunya beda; di dalam jumlah field persis yang
     *  sama urutan judul+artis lama dipertahankan.
     *  Field kita yang tidak diketahui tidak memberi
     *  bonus ke siapa pun; selisih satu tahun/lagu dan
     *  label silang Single/EP multi-lagu bonus parsial.
     *  Hanya urutan laporan; terima/tolak tetap
     *  releaseScore. */
    private static int rejectedRank(String appleName,
                                    String appleArtist,
                                    int appleTrackCount,
                                    boolean appleSingle,
                                    int appleYear,
                                    int appleExplicit,
                                    ReleaseIdentity id,
                                    int ts, int as) {
        int rank = ts * 10 + Math.max(as, 0);
        int ct = candidateType(appleName, appleTrackCount,
                appleSingle);
        if (id.type != TYPE_UNKNOWN) {
            if (ct == id.type) rank += 600;
            else if (appleTrackCount > 1
                    && ((id.type == TYPE_SINGLE
                            && ct == TYPE_EP)
                            || (id.type == TYPE_EP
                                    && ct == TYPE_SINGLE))) {
                rank += 200;
            }
        }
        if (id.year > 0) {
            if (appleYear == id.year) rank += 600;
            else if (appleYear > 0
                    && Math.abs(appleYear - id.year) == 1) {
                rank += 200;
            } else if (appleYear == 0) rank += 150;
        }
        if (id.trackCount > 0) {
            if (appleTrackCount == id.trackCount) {
                rank += 600;
            } else if (appleTrackCount > 0
                    && Math.abs(appleTrackCount
                            - id.trackCount) == 1) {
                rank += 200;
            } else if (appleTrackCount == 0) rank += 150;
        }
        if (editionsEqual(editionMarkers(appleName), id.edition)) {
            rank += 600;
        }
        if (id.explicitState >= 0) {
            if (appleExplicit == id.explicitState) {
                rank += 600;
            } else if (appleExplicit < 0) rank += 150;
        }
        return rank;
    }

    /** Small preference only inside one identity tier. */
    private static int explicitBonus(String explicitness) {
        // F47: explicit tidak lagi diutamakan atas clean.
        return 0;
    }

    private static Candidate candidateFrom(JSONObject r,
                                           ReleaseIdentity id,
                                           int extraScore,
                                           SearchState st) {
        return candidateFrom(r, id, extraScore, st, false);
    }

    private static Candidate candidateFrom(JSONObject r,
                                           ReleaseIdentity id,
                                           int extraScore,
                                           SearchState st,
                                           boolean yearUnknown) {
        Candidate cand = new Candidate();
        cand.id = r.optLong("collectionId");
        cand.name = r.optString("collectionName");
        cand.artist = r.optString("artistName");
        cand.trackCount = r.optInt("trackCount");
        // v1.29: hasil pencarian lagu membawa tanggal lagu,
        // bukan tanggal rilisan (Dead End - The Lost Edition
        // lagu 2023, rilisan 2026). Tahun kandidat dari
        // pencarian lagu tidak diketahui; katalog yang
        // membuktikan tahun rilisan di catalogMatches.
        cand.year = yearUnknown ? 0
                : releaseYear(r.optString("releaseDate"));
        cand.type = candidateType(cand.name, cand.trackCount,
                r.optBoolean("isSingle"));
        cand.explicitState = explicitStateOf(
                r.optString("collectionExplicitness"));
        if (cand.explicitState < 0) {
            cand.explicitState =
                    titleExplicitState(cand.name);
        }
        cand.artwork = r.optString("artworkUrl100");
        int score = releaseScore(cand.name, cand.artist,
                cand.trackCount, r.optBoolean("isSingle"),
                cand.year, cand.explicitState, id);
        if (score < 0) {
            if (st != null && cand.id > 0) {
                String ours = !id.album.isEmpty()
                        ? id.album : id.title;
                int ts = releaseTitleScore(cand.name, ours);
                int as = artistScoreRelease(cand.artist,
                        cand.name, id);
                // Hanya kandidat dekat: hasil pencarian
                // jauh yang memang bukan rilisan ini tidak
                // perlu memenuhi laporan.
                if (ts >= 60 || as >= 70) {
                    cand.titleScore = ts;
                    st.addRejected(cand.id,
                            rejectedRank(cand.name, cand.artist,
                                    cand.trackCount,
                                    r.optBoolean("isSingle"),
                                    cand.year,
                                    cand.explicitState, id,
                                    ts, as),
                            candidateText(cand)
                                    + " alasan="
                                    + rejectReason(cand.name,
                                            cand.artist,
                                            cand.trackCount,
                                            r.optBoolean(
                                                    "isSingle"),
                                            cand.year,
                                            cand.explicitState,
                                            id));
                }
            }
            return null;
        }
        // Tier judul kandidat memakai skor identitas rilisan
        // yang sama, supaya penjaga tipe ambigu melihat
        // varian deskriptor soundtrack sebagai tier yang
        // sama dengan bentuk persisnya.
        cand.titleScore = releaseTitleScore(cand.name,
                !id.album.isEmpty() ? id.album : id.title);
        cand.score = score + extraScore + explicitBonus(
                r.optString("collectionExplicitness"));
        return cand;
    }

    private static JSONArray itunesSearch(String term, String entity,
                                          String country,
                                          SearchState st) {
        String queryKey = "itunes|" + entity + "|" + country
                + "|" + term;
        if (!st.claimQuery(queryKey)) return new JSONArray();
        if (currentPriority() >= PRI_BACKGROUND
                && System.currentTimeMillis()
                        < search429Until) {
            st.finishQuery(queryKey, false);
            synchronized (st) {
                st.failCount++;
                if (st.queryFails.size() < 12) {
                    st.queryFails.add(
                            country + ":429-cooldown");
                }
            }
            return null;
        }
        Http h = getHttpSearch(
                "https://itunes.apple.com/search?term="
                        + enc(term) + "&entity=" + entity
                        + "&limit=100&country=" + country);
        if (h.code != 200) {
            if (h.code == 429) {
                search429Until = System.currentTimeMillis()
                        + 45000L;
            }
            st.finishQuery(queryKey, false);
            synchronized (st) {
                st.failCount++;
                if (st.queryFails.size() < 12) {
                    st.queryFails.add(country + ":" + h.code);
                }
            }
            return null;
        }
        try {
            JSONArray rs = new JSONObject(h.body)
                    .optJSONArray("results");
            if (rs == null) {
                st.finishQuery(queryKey, false);
                synchronized (st) {
                    st.failCount++;
                    if (st.queryFails.size() < 12) {
                        st.queryFails.add(
                                country + ":tanpa-results");
                    }
                }
            } else {
                st.finishQuery(queryKey, true);
            }
            return rs;
        } catch (Throwable t) {
            st.finishQuery(queryKey, false);
            synchronized (st) {
                st.failCount++;
                if (st.queryFails.size() < 12) {
                    st.queryFails.add(country + ":parse-gagal");
                }
            }
            return null;
        }
    }

    private static void searchAlbums(String term, String country,
                                     ReleaseIdentity id, SearchState st) {
        JSONArray rs = itunesSearch(term, "album", country, st);
        if (rs == null) return;
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r == null) continue;
            st.add(candidateFrom(r, id, 0, st));
        }
    }

    private static void searchSongs(String term, String country,
                                    ReleaseIdentity id, SearchState st) {
        JSONArray rs = itunesSearch(term, "song", country, st);
        if (rs == null) return;
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r == null) continue;
            // Track itself must be the same song, not a prefix/suffix
            // namesake, and its collection must pass the same strict
            // release identity as the album route. With no album
            // known, releaseScore compares the collection with the
            // track title, so a containing album/compilation cover
            // can no longer substitute for the Single/EP.
            int track = titleScore(r.optString("trackName"), id.title);
            // Containment lagu (60) lanjut ke candidateFrom:
            // gerbang rilisan persis + bukti katalog yang
            // memutuskan, bukan pencarian ini.
            if (track < 60) {
                int as = artistScoreRelease(
                        r.optString("artistName"),
                        r.optString("collectionName"), id);
                if (as >= 70) {
                    Candidate near = new Candidate();
                    near.id = r.optLong("collectionId");
                    near.name = r.optString("collectionName");
                    near.artist = r.optString("artistName");
                    near.trackCount = r.optInt("trackCount");
                    near.year = releaseYear(
                            r.optString("releaseDate"));
                    near.type = candidateType(near.name,
                            near.trackCount,
                            r.optBoolean("isSingle"));
                    near.titleScore = releaseTitleScore(near.name,
                            !id.album.isEmpty()
                                    ? id.album : id.title);
                    near.explicitState = explicitStateOf(
                            r.optString(
                                    "collectionExplicitness"));
                    st.addRejected(near.id,
                            rejectedRank(near.name, near.artist,
                                    near.trackCount,
                                    r.optBoolean("isSingle"),
                                    near.year,
                                    near.explicitState, id,
                                    near.titleScore, as),
                            candidateText(near)
                                    + " alasan=judul lagu hasil"
                                    + " pencarian tidak cocok"
                                    + " (lagu=\""
                                    + r.optString("trackName")
                                    + "\", skorLagu=" + track
                                    + ")");
                }
                continue;
            }
            st.add(candidateFrom(r, id, track == 100 ? 2 : 0, st,
                    true));
        }
    }

    private static List<String> dedupeTerms(String... terms) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String t : terms) {
            if (t != null && !t.trim().isEmpty()) set.add(t.trim());
        }
        return new ArrayList<>(set);
    }

    /**
     * Identity group of a candidate: same canon title, type,
     * edition and year. Explicit/clean and regional twins share a
     * group; another version (different year/edition/type) does
     * not. Track count is excluded: sources disagree by a track
     * on the same release.
     */
    private static String identityKey(Candidate cand,
                                      ReleaseIdentity id) {
        List<String> edition = new ArrayList<>(
                editionMarkers(cand.name));
        Collections.sort(edition);
        // Varian deskriptor soundtrack dari rilisan persis
        // yang sama satu grup identitas; tipe/edisi/tahun
        // tetap memisahkan versi tetangga. Kembaran label
        // Single/EP multi-lagu (poin 5) juga satu grup,
        // supaya kembaran terverifikasi tanpa editorial/UPC
        // tidak menutup kembaran label lain rilisan yang
        // sama; Single 1 lagu dan Album tetap grup sendiri.
        String typeGroup = (cand.type == TYPE_SINGLE
                || cand.type == TYPE_EP)
                && cand.trackCount > 1
                ? "single-ep" : String.valueOf(cand.type);
        // v1.27.8 (Animal): grup identitas WAJIB memuat
        // artis. Tanpa artis, Animal KATSEYE terverifikasi
        // editorial kosong lalu Animal KIDZ BOP Kids
        // setipe/setahun dianggap kembaran segrup dan
        // editorialnya diunduh sebagai pengganti. Artis
        // cocok (>=70, termasuk urutan kolab/lead) satu
        // grup dengan artis kita; Various Artists/
        // komposer soundtrack satu grup soundtrack;
        // artis lain yang tidak cocok grupnya sendiri,
        // jadi sesudah rilisan persis terverifikasi kosong
        // loop berhenti sebelum artis lain (cover diam,
        // bukan cover artis lain). Barcode sama.
        int as = artistScoreRelease(cand.artist, cand.name, id);
        // Pemutar (meta kosong): artis kita artis lagu,
        // kredit album soundtrack bisa komposer/Various
        // untuk rilisan persis yang sama, jadi kandidat
        // provisional satu grup dan bukti artis lagu di
        // catalogMatches yang menjaga. Halaman album
        // (meta ada): artis kita artis album, mismatch
        // bukan Various adalah artis lain, grup sendiri.
        // Beta v1.29.32: kandidat franchise persis satu
        // grup dengan kredit Various soundtrack rilisan
        // yang sama, jadi kembaran Various terverifikasi
        // kosong tidak menutup kandidat franchise (dan
        // sebaliknya) sebelum katalog membuktikannya;
        // artis lain tetap grup sendiri (Animal).
        String artistBucket = as >= 70
                ? "artis:" + canonArtist(id.artist)
                : franchiseArtistExact(cand.name,
                                cand.artist,
                                cand.trackCount,
                                cand.type == TYPE_SINGLE,
                                cand.year,
                                cand.explicitState,
                                cand.titleScore, id)
                        ? "artis:various-soundtrack"
                : id.meta.isEmpty()
                        ? "artis:soundtrack-provisional"
                : as == 10 ? "artis:various-soundtrack"
                : "artis-lain:" + canonArtist(cand.artist);
        // v1.29: rating yang dibuka diketahui memisahkan
        // grup kembaran explicit/clean, supaya kembaran
        // clean terverifikasi kosong tidak menutup explicit
        // (dan sebaliknya). Rating tak diketahui: grup lama.
        String ratingBucket = id.explicitState >= 0
                ? "|rating:" + cand.explicitState : "";
        String candCanon = canonTitle(cand.name);
        String candTitle = stripSoundtrackDescriptors(candCanon);
        String repeatedBase = repeatedPhraseBase(candTitle);
        if (!repeatedBase.isEmpty()
                && hasSoundtrackDescriptorCanon(candCanon)) {
            candTitle = repeatedBase;
        }
        return candTitle
                + "|" + typeGroup + "|" + edition + "|"
                + cand.year + "|" + artistBucket + ratingBucket;
    }

    /**
     * Collect strict-identity collection candidates, then verify
     * them against the catalog in score order. Query plan is
     * bounded and only ever searches the exact release opened.
     * A candidate the catalog rejects (wrong version: track or
     * track artist not on it) is skipped for the next candidate,
     * but once a release is catalog-verified and has no
     * editorialVideo, no different version is tried as substitute.
     */
    /**
     * Kandidat rilisan persis yang sama untuk cover bergerak
     * dan barcode UPC: pencarian hanya untuk rilisan yang
     * dibuka, tidak pernah diperluas ke versi tetangga.
     */
    private static void fillCandDiag(Diag diag, SearchState st,
                                     String source) {
        if (diag == null || st == null) return;
        diag.candCount = st.candidateCount();
        diag.failCount = st.failCount;
        diag.candSource = source;
        diag.incomplete = st.incomplete;
        diag.seedUsed = st.seedUsed;
        if (st.stage != null && !st.stage.isEmpty()) {
            diag.stage = st.stage;
        }
        List<String> failsCopy;
        List<String> rejectedCopy;
        synchronized (st) {
            failsCopy = new ArrayList<>(st.queryFails);
            rejectedCopy = new ArrayList<>(st.rejected);
        }
        StringBuilder sb = new StringBuilder();
        for (String f : failsCopy) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(f);
        }
        diag.queryFails = sb.toString();
        List<Candidate> ordered =
                st.candidateList();
        Collections.sort(ordered,
                (x, y) -> Integer.compare(y.score, x.score));
        StringBuilder cb = new StringBuilder();
        for (int i = 0; i < ordered.size() && i < 8; i++) {
            if (cb.length() > 0) cb.append(" ;; ");
            cb.append(candidateText(ordered.get(i)));
        }
        if (ordered.size() > 8) {
            cb.append(" ;; (+").append(ordered.size() - 8)
                    .append(" kandidat lain)");
        }
        diag.candidates = cb.toString();
        StringBuilder rb = new StringBuilder();
        for (String r : rejectedCopy) {
            if (rb.length() > 0) rb.append(" ;; ");
            rb.append(r);
        }
        diag.rejected = rb.toString();
    }

    private static SearchState collectCandidates(ReleaseIdentity id,
                                                 Diag diag) {
        return collectCandidates(id, diag, MODE_FULL);
    }

    private static SearchState collectCandidates(
            ReleaseIdentity id, Diag diag, int mode) {
        String cacheKey = candidateCacheKey(id);
        if (id.title.isEmpty() && !id.album.isEmpty()) {
            synchronized (CAND_BY_RELEASE) {
                String rk = releaseCacheKey(id);
                SearchState hit = CAND_BY_RELEASE.get(rk);
                Long at = CAND_BY_RELEASE_AT.get(rk);
                if (hit != null && at != null
                        && System.currentTimeMillis() - at
                                < 10L * 60 * 1000
                        && hit.hasCandidates()) {
                    // Dinilai ulang identitas no-track:
                    // kandidat provisional berbukti lagu
                    // tidak otomatis lolos retry ini.
                    SearchState snap = new SearchState();
                    for (Candidate c
                            : hit.snapshot()
                                    .candidateList()) {
                        Candidate copy = new Candidate();
                        copy.id = c.id;
                        copy.name = c.name;
                        copy.artist = c.artist;
                        copy.trackCount = c.trackCount;
                        copy.year = c.year;
                        copy.type = c.type;
                        copy.explicitState =
                                c.explicitState;
                        copy.artwork = c.artwork;
                        copy.verified = false;
                        copy.titleScore =
                                releaseTitleScore(copy.name,
                                        id.album);
                        copy.score = releaseScore(copy.name,
                                copy.artist,
                                copy.trackCount,
                                copy.type == TYPE_SINGLE,
                                copy.year,
                                copy.explicitState, id);
                        if (copy.score >= 0) snap.add(copy);
                    }
                    if (!snap.hasCandidates()) {
                        // Jatuh ke pencarian biasa di
                        // bawah, jangan kembalikan kosong.
                    } else {
                        snap.incomplete = false;
                        fillCandDiag(diag, snap,
                                "cache kandidat (retry"
                                        + " tanpa bukti lagu,"
                                        + " dinilai ulang)");
                        return snap;
                    }
                }
            }
        }
        synchronized (CAND_CACHE) {
            SearchState hit = CAND_CACHE.get(cacheKey);
            Long at = CAND_CACHE_AT.get(cacheKey);
            if (hit != null && at != null
                    && System.currentTimeMillis() - at
                            < 10L * 60 * 1000) {
                SearchState snap = hit.snapshot();
                snap.incomplete = false;
                fillCandDiag(diag, snap, "cache kandidat");
                return snap;
            }
        }
        // Beta v1.29.34: pencarian prefetch saat
        // kartu diketuk (meta belum lengkap, lagu
        // pertama belum diketahui) dipakai ulang:
        // kandidatnya dinilai ulang identitas
        // lengkap ini dan query yang sudah berhasil
        // tidak diulang. Bila seed belum kuat,
        // pencarian sendiri lanjut hanya untuk
        // istilah yang belum ditanya.
        SearchState compatibleSeed = null;
        CandJob compatibleJob = null;
        synchronized (CAND_JOBS) {
            for (CandJob other : CAND_JOBS.values()) {
                if (other.cancelled
                        || other.key.equals(cacheKey)) {
                    continue;
                }
                ReleaseIdentity o = other.identity;
                if (!normRaw(o.album).equals(
                                normRaw(id.album))
                        || !canonArtist(o.artist).equals(
                                canonArtist(id.artist))
                        || !editionsEqual(o.edition,
                                id.edition)) {
                    continue;
                }
                if ((o.type != TYPE_UNKNOWN
                                && id.type != TYPE_UNKNOWN
                                && o.type != id.type)
                        || (o.year > 0 && id.year > 0
                                && Math.abs(o.year - id.year)
                                        > 1)
                        || (o.trackCount > 0
                                && id.trackCount > 0
                                && Math.abs(o.trackCount
                                        - id.trackCount) > 1)
                        || (o.explicitState >= 0
                                && id.explicitState >= 0
                                && o.explicitState
                                        != id.explicitState)) {
                    continue;
                }
                compatibleJob = other;
                break;
            }
        }
        if (compatibleJob != null) {
            long waitUntil = System.currentTimeMillis()
                    + 3000L;
            while (true) {
                SearchState snap =
                        compatibleJob.state.snapshot();
                SearchState rescored = new SearchState();
                rescored.queryOk = snap.queryOk;
                rescored.queryInflight =
                        snap.queryInflight;
                for (Candidate c : snap.candidateList()) {
                    Candidate copy = new Candidate();
                    copy.id = c.id;
                    copy.name = c.name;
                    copy.artist = c.artist;
                    copy.trackCount = c.trackCount;
                    copy.year = c.year;
                    copy.type = c.type;
                    copy.explicitState = c.explicitState;
                    copy.artwork = c.artwork;
                    copy.verified = false; // verifikasi identitas lain tidak ikut
                    copy.titleScore = releaseTitleScore(
                            copy.name,
                            !id.album.isEmpty()
                                    ? id.album : id.title);
                    copy.score = releaseScore(copy.name,
                            copy.artist, copy.trackCount,
                            copy.type == TYPE_SINGLE,
                            copy.year, copy.explicitState,
                            id);
                    if (copy.score >= 0) rescored.add(copy);
                }
                compatibleSeed = rescored;
                if (hasFastVerifyCandidate(rescored, id)
                        || compatibleJob.fastFinished
                        || System.currentTimeMillis()
                                >= waitUntil) {
                    break;
                }
                try {
                    compatibleJob.fastDone.await(200,
                            TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (compatibleSeed != null
                    && hasFastVerifyCandidate(
                            compatibleSeed, id)) {
                compatibleSeed.incomplete =
                        !compatibleJob.fullFinished;
                compatibleSeed.stage =
                        "kandidat prefetch ketuk album";
                fillCandDiag(diag, compatibleSeed,
                        "kandidat prefetch ketuk album");
                return compatibleSeed;
            }
        }
        // Album foreground baru: fallback exhaustive
        // album lain berhenti supaya tidak memicu
        // 429 yang meracuni album ini.
        if (currentPriority() == PRI_FOREGROUND) {
            synchronized (CAND_JOBS) {
                for (CandJob other : CAND_JOBS.values()) {
                    if (other.fullSubmitted
                            && !other.fullFinished
                            && !normRaw(other.identity.album)
                                    .equals(normRaw(
                                            id.album))) {
                        other.cancelled = true;
                        other.fastDone.countDown();
                        other.fullDone.countDown();
                    }
                }
            }
        }
        CandJob job;
        synchronized (CAND_JOBS) {
            job = CAND_JOBS.get(cacheKey);
            if (job == null || job.cancelled
                    || job.fullFinished) {
                job = new CandJob(cacheKey, id);
                job.priority = currentPriority();
                job.seq = currentWorkSeq();
                CAND_JOBS.put(cacheKey, job);
            } else if (currentPriority() < job.priority) {
                job.priority = currentPriority();
                job.seq = currentWorkSeq();
            }
        }
        if (compatibleSeed != null
                && compatibleSeed.hasCandidates()) {
            job.state.queryOk = compatibleSeed.queryOk;
            job.state.queryInflight =
                    compatibleSeed.queryInflight;
            for (Candidate c
                    : compatibleSeed.candidateList()) {
                job.state.add(c);
            }
        }
        ensureCandidatePhases(job, mode);
        CountDownLatch latch = mode == MODE_FAST
                ? job.fastDone : job.fullDone;
        long deadline = System.currentTimeMillis()
                + (mode == MODE_FAST ? 8000L : 300000L);
        boolean finished = false;
        while (System.currentTimeMillis() < deadline) {
            if (diag != null) diag.setStage(job.stage);
            try {
                finished = latch.await(250,
                        TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            if (finished) break;
        }
        SearchState snap = job.state.snapshot();
        snap.incomplete = !job.fullFinished;
        snap.seedUsed = job.seedUsed || snap.seedUsed;
        snap.stage = job.stage;
        if (diag != null) {
            diag.setStage(job.stage);
            diag.seedUsed = snap.seedUsed;
        }
        if (diag != null && diag.candidateMs < 0) {
            diag.candidateMs = diag.elapsedMs();
        }
        fillCandDiag(diag, snap,
                snap.seedUsed && snap.hasCandidates()
                        ? "kandidat persisten + jalur cepat"
                : mode == MODE_FAST
                        ? "jalur cepat (judul persis + race)"
                        : "fallback lengkap latar");
        return snap;
    }

    private static void ensureCandidatePhases(
            CandJob job, int mode) {
        boolean submitFast = false;
        boolean submitFull = false;
        synchronized (job) {
            if (job.cancelled || job.fullFinished) return;
            if (!job.fastSubmitted) {
                job.fastSubmitted = true;
                submitFast = true;
            }
            if (mode == MODE_FULL && !job.fullSubmitted) {
                job.fullSubmitted = true;
                submitFull = true;
            }
        }
        final CandJob fJob = job;
        if (submitFast) {
            submitPriority(CAND_IO, job.priority, job.seq,
                    () -> {
                        try {
                            runCandidateFast(fJob);
                        } catch (Throwable t) {
                            synchronized (fJob.state) {
                                fJob.state.failCount++;
                            }
                        } finally {
                            fJob.fastFinished = true;
                            fJob.fastDone.countDown();
                            persistStrongCandidates(
                                    fJob.identity, fJob.state);
                        }
                    });
        }
        if (submitFull) {
            submitPriority(CAND_IO, PRI_BACKGROUND, job.seq,
                    () -> {
                        try {
                            // Exhaustive menunggu fase cepat
                            // job yang sama, lalu lanjut tanpa
                            // query berhasil diulang.
                            fJob.fastDone.await();
                            if (!fJob.cancelled) {
                                runCandidateFull(fJob);
                            }
                        } catch (Throwable t) {
                            synchronized (fJob.state) {
                                fJob.state.failCount++;
                            }
                        } finally {
                            fJob.fullFinished = true;
                            fJob.state.incomplete = false;
                            if (!fJob.cancelled) {
                                fJob.stage =
                                        "pencarian kandidat selesai";
                                fJob.state.stage = fJob.stage;
                            }
                            persistStrongCandidates(
                                    fJob.identity, fJob.state);
                            cacheCandidateResult(fJob);
                            synchronized (CAND_JOBS) {
                                if (CAND_JOBS.get(fJob.key)
                                        == fJob) {
                                    CAND_JOBS.remove(fJob.key);
                                }
                            }
                            fJob.fullDone.countDown();
                        }
                    });
        }
    }

    private static void cacheCandidateResult(CandJob job) {
        if (staleWork() || job.cancelled) return;
        ReleaseIdentity id = job.identity;
        SearchState st = job.state.snapshot();
        st.incomplete = false;
        if (!id.title.isEmpty() && st.hasCandidates()) {
            synchronized (CAND_BY_RELEASE) {
                String rk = releaseCacheKey(id);
                CAND_BY_RELEASE.put(rk, st);
                CAND_BY_RELEASE_AT.put(rk,
                        System.currentTimeMillis());
            }
        }
        if (st.failCount == 0 && st.hasCandidates()) {
            synchronized (CAND_CACHE) {
                CAND_CACHE.put(job.key, st);
                CAND_CACHE_AT.put(job.key,
                        System.currentTimeMillis());
            }
        }
    }

    private static boolean oursVarious(ReleaseIdentity id) {
        return isVariousCanon(canonArtist(id.artist));
    }

    /** Rilisan rawan kembaran: Various Artists,
     *  soundtrack, edisi bahasa, atau Deluxe. Cache
     *  positif aturan lama untuk rilisan ini divalidasi
     *  ulang sekali walau prov v2 (Coco barcode milik
     *  kembaran 2018, Snow White Mandarin vs Inggris). */
    private static boolean twinRisk(ReleaseIdentity id) {
        if (oursVarious(id)) return true;
        if (hasSoundtrackDescriptorCanon(
                canonTitle(id.album))) return true;
        // Beta v1.29.32: franchise-sebagai-artis rawan
        // kembaran (jumlah lagu/edisi tetangga berinti
        // sama); cache positif aturan lama divalidasi
        // ulang sekali, yang sudah benar tidak berubah.
        if (!id.album.isEmpty()
                && canonArtist(id.artist).equals(
                        releaseCoreTitle(id.album))) {
            return true;
        }
        for (String m : id.edition) {
            if (m.startsWith("lang:")
                    || m.equals("deluxe")
                    || m.equals("international")) {
                return true;
            }
        }
        return false;
    }

    // Beta v1.29.27: kandidat kuat/terverifikasi katalog
    // disimpan persisten. Membuka album lagi langsung
    // verifikasi katalog kandidat itu di jalur cepat,
    // tidak mengulang pencarian semua storefront dari
    // nol. Seed tetap dinilai ulang releaseScore dan
    // catalogMatches; kandidat lemah/kembaran tahun
    // selisih tidak pernah disimpan sebagai seed.
    private static final long CAND_PERSIST_MS =
            30L * 24 * 3600 * 1000;
    // Beta v1.29.31: kandidat yang sudah terverifikasi
    // katalog (dan UPC terverifikasi di bawah) adalah
    // fakta rilisan persis ini, bukan tebakan pencarian:
    // seed-nya boleh hidup 180 hari supaya membuka lagi
    // sesudah sebulan tetap langsung verifikasi katalog
    // satu kandidat, bukan pencarian dari nol. Seed
    // tetap dinilai ulang releaseScore + katalog tiap
    // dibuka; kandidat kuat belum terverifikasi tetap
    // 30 hari seperti sebelumnya.
    private static final long CAND_VERIFIED_PERSIST_MS =
            180L * 24 * 3600 * 1000;

    private static List<String> persistentCandidateKeys(
            ReleaseIdentity id) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        keys.add("cand1:" + sha256Hex(releaseCacheKey(id)));
        keys.add("cand1:" + sha256Hex(candidateCacheKey(id)));
        // Beta v1.29.31: alias kredit cast. Album yang
        // sama bisa dibuka dengan bentuk kredit lain
        // ("High School Musical Cast & Disney" vs "The
        // Cast of High School Musical"); kunci persis di
        // atas meleset dan pencarian jalan dari nol.
        // Alias mengikat album+tipe+tahun+jumlah lagu+
        // edisi+rating persis sama, hanya kreditnya yang
        // dinormalisasi ke inti cast; seed dari alias
        // tetap dinilai ulang releaseScore/katalog.
        String alias = artistAliasCanon(id.artist);
        if (!alias.isEmpty()) {
            List<String> edition = new ArrayList<>(id.edition);
            Collections.sort(edition);
            String suffix = "|" + id.type + "|" + id.year
                    + "|" + id.trackCount + "|" + edition
                    + "|" + id.explicitState;
            keys.add("cand1:" + sha256Hex("alias|"
                    + id.album + "|" + alias + suffix));
            for (String member : artistMembers(id.artist)) {
                String core = castCore(member);
                if (core != null) {
                    keys.add("cand1:" + sha256Hex(
                            "castonly|" + id.album
                                    + "|cast:" + core + suffix));
                }
            }
        }
        return new ArrayList<>(keys);
    }

    private static void persistCandidate(ReleaseIdentity id,
                                         Candidate cand,
                                         boolean verified) {
        if (staleWork()) return;
        Context ctx = appCtx;
        if (ctx == null || cand == null || cand.id <= 0) {
            return;
        }
        if (!verified && !strongCandidate(cand, id)) return;
        try {
            SharedPreferences p = prefs(ctx);
            for (String key : persistentCandidateKeys(id)) {
                LinkedHashMap<Long, JSONObject> byId =
                        new LinkedHashMap<>();
                String raw = p.getString(key, "");
                if (raw != null && !raw.isEmpty()) {
                    try {
                        JSONArray arr = new JSONObject(raw)
                                .optJSONArray("cands");
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject o =
                                        arr.optJSONObject(i);
                                if (o != null
                                        && o.optLong("id") > 0) {
                                    byId.put(o.optLong("id"), o);
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                JSONObject old = byId.get(cand.id);
                boolean wasVerified = old != null
                        && old.optBoolean("verified");
                JSONObject o = new JSONObject();
                o.put("id", cand.id);
                o.put("name", cand.name);
                o.put("artist", cand.artist);
                o.put("trackCount", cand.trackCount);
                o.put("year", cand.year);
                o.put("type", cand.type);
                o.put("explicitState", cand.explicitState);
                o.put("verified", verified || wasVerified
                        || cand.verified);
                byId.remove(cand.id);
                byId.put(cand.id, o);
                // Peringkat field persis: terverifikasi,
                // tahun/jumlah lagu/tipe/rating persis,
                // artis cocok; simpan 4 terbaik, bukan
                // 4 terakhir yang kebetulan masuk.
                List<JSONObject> values =
                        new ArrayList<>(byId.values());
                Collections.sort(values, (x, y) ->
                        Integer.compare(
                                persistRank(y, id),
                                persistRank(x, id)));
                JSONArray arr = new JSONArray();
                for (int i = 0;
                        i < values.size() && i < 4; i++) {
                    arr.put(values.get(i));
                }
                JSONObject root = new JSONObject();
                root.put("at", System.currentTimeMillis());
                root.put("cands", arr);
                p.edit().putString(key, root.toString()).apply();
            }
            cand.verified = cand.verified || verified;
        } catch (Throwable ignored) {}
    }

    private static int persistRank(JSONObject o,
                                   ReleaseIdentity id) {
        int rank = 0;
        if (o.optBoolean("verified")) rank += 1000;
        if (id.year > 0 && o.optInt("year") == id.year) {
            rank += 200;
        }
        if (id.trackCount > 0
                && o.optInt("trackCount") == id.trackCount) {
            rank += 200;
        }
        if (id.type != TYPE_UNKNOWN
                && o.optInt("type") == id.type) {
            rank += 100;
        }
        if (id.explicitState >= 0
                && o.optInt("explicitState", -1)
                        == id.explicitState) {
            rank += 100;
        }
        rank += Math.max(0, artistScoreRelease(
                o.optString("artist"), o.optString("name"),
                id));
        rank += releaseTitleScore(o.optString("name"),
                !id.album.isEmpty() ? id.album : id.title);
        return rank;
    }

    private static void persistStrongCandidates(
            ReleaseIdentity id, SearchState st) {
        for (Candidate cand : st.candidateList()) {
            if (cand.verified || strongCandidate(cand, id)) {
                persistCandidate(id, cand, cand.verified);
            }
        }
    }

    private static boolean loadPersistentCandidates(
            ReleaseIdentity id, SearchState st) {
        Context ctx = appCtx;
        if (ctx == null) return false;
        boolean seeded = false;
        JSONObject registry = readRegistry(id);
        if (registry != null) {
            Candidate cand = new Candidate();
            cand.id = registry.optLong("candId");
            cand.name = registry.optString("name");
            cand.artist = registry.optString("artist");
            cand.trackCount = registry.optInt("trackCount");
            cand.year = registry.optInt("year");
            cand.type = registry.optInt("type", TYPE_UNKNOWN);
            cand.explicitState =
                    registry.optInt("explicitState", -1);
            cand.verified = true;
            cand.titleScore = releaseTitleScore(cand.name,
                    !id.album.isEmpty() ? id.album : id.title);
            cand.score = releaseScore(cand.name, cand.artist,
                    cand.trackCount,
                    cand.type == TYPE_SINGLE, cand.year,
                    cand.explicitState, id);
            if (cand.id > 0 && cand.score >= 0) {
                st.add(cand);
                seeded = true;
            }
        }
        try {
            SharedPreferences p = prefs(ctx);
            for (String key : persistentCandidateKeys(id)) {
                String raw = p.getString(key, "");
                if (raw == null || raw.isEmpty()) continue;
                JSONObject root;
                try {
                    root = new JSONObject(raw);
                } catch (Throwable t) {
                    continue;
                }
                long at = root.optLong("at");
                long age = System.currentTimeMillis() - at;
                if (at <= 0 || age > CAND_VERIFIED_PERSIST_MS) {
                    if (!staleWork()) {
                        p.edit().remove(key).apply();
                    }
                    continue;
                }
                JSONArray arr = root.optJSONArray("cands");
                if (arr == null) continue;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    Candidate cand = new Candidate();
                    cand.id = o.optLong("id");
                    cand.name = o.optString("name");
                    cand.artist = o.optString("artist");
                    cand.trackCount = o.optInt("trackCount");
                    cand.year = o.optInt("year");
                    cand.type = o.optInt("type", TYPE_UNKNOWN);
                    cand.explicitState =
                            o.optInt("explicitState", -1);
                    cand.verified = o.optBoolean("verified");
                    if (!cand.verified && age > CAND_PERSIST_MS) {
                        continue;
                    }
                    cand.titleScore = releaseTitleScore(
                            cand.name,
                            !id.album.isEmpty()
                                    ? id.album : id.title);
                    cand.score = releaseScore(cand.name,
                            cand.artist, cand.trackCount,
                            cand.type == TYPE_SINGLE, cand.year,
                            cand.explicitState, id);
                    if (cand.score < 0) continue;
                    if (!cand.verified
                            && !strongCandidate(cand, id)) {
                        continue;
                    }
                    st.add(cand);
                    seeded = true;
                }
            }
        } catch (Throwable ignored) {}
        if (seeded) st.seedUsed = true;
        return seeded;
    }

    /** Kandidat kuat: identitas persis termasuk tahun
     *  persis bila diketahui. Kredit komposer/Various
     *  untuk soundtrack kita Various diterima kuat
     *  hanya dengan judul, tipe, jumlah lagu, edisi
     *  (atau Deluxe polos), tahun persis, dan lagu
     *  diketahui untuk bukti katalog (Coco 2017).
     *  Kembaran tahun selisih satu bukan kuat, jadi
     *  pencarian katalog tetap jalan mencarinya. */
    private static boolean strongCandidate(Candidate c,
                                           ReleaseIdentity id) {
        if (c.titleScore < 90) return false;
        // Beta v1.29.32: franchise persis adalah kandidat
        // kuat (seed persisten + verifikasi katalog jalur
        // cepat), rating cukup tidak berbeda — rating
        // kandidat belum diketahui tidak menghalangi,
        // katalog tetap membuktikan lagu yang diketahui.
        if (franchiseArtistExact(c.name, c.artist,
                c.trackCount, c.type == TYPE_SINGLE,
                c.year, c.explicitState, c.titleScore, id)) {
            return true;
        }
        if (id.explicitState >= 0
                && c.explicitState != id.explicitState) {
            return false;
        }
        if (id.trackCount > 0 && c.trackCount > 0
                && Math.abs(c.trackCount - id.trackCount) > 1) {
            return false;
        }
        if (id.type != TYPE_UNKNOWN && c.type != id.type
                && !typeCompatible(c.name, c.trackCount,
                        c.type == TYPE_SINGLE, c.year,
                        c.explicitState, c.titleScore,
                        artistScoreRelease(c.artist, c.name,
                                id), id)) {
            return false;
        }
        if (id.year > 0 && c.year > 0 && c.year != id.year) {
            return false;
        }
        if (artistScoreRelease(c.artist, c.name, id) >= 70) {
            return true;
        }
        return !id.title.isEmpty()
                && (oursVarious(id)
                        || hasSoundtrackDescriptorCanon(
                                canonTitle(id.album)))
                && id.trackCount > 1
                && (c.trackCount == id.trackCount
                        || (Math.abs(c.trackCount
                                - id.trackCount) <= 1
                                && soundtrackSharedMember(
                                        c.artist, id,
                                        c.name)))
                && (editionsEqual(editionMarkers(c.name), id.edition)
                        || deluxeSameListing(c.name,
                                c.trackCount,
                                c.type == TYPE_SINGLE,
                                c.year, c.titleScore, id)
                        || internationalSameListing(c.name,
                                c.trackCount,
                                c.type == TYPE_SINGLE,
                                c.year, c.titleScore, id));
    }

    private static boolean hasStrongCandidate(SearchState st,
                                              ReleaseIdentity id) {
        for (Candidate c : st.candidateList()) {
            if (strongCandidate(c, id)) return true;
        }
        return false;
    }

    /** Kandidat lengkap: judul/artis cocok dan rating
     *  kembaran terbukti bila rating yang dibuka diketahui.
     *  Kandidat bolong (containment, provisional, rating
     *  belum terbukti) tetap memicu fallback v1.29. */
    private static boolean hasCompleteCandidate(SearchState st,
                                                ReleaseIdentity id) {
        return hasCompleteCandidate(st, id, false);
    }

    private static boolean hasCompleteCandidate(SearchState st,
                                                ReleaseIdentity id,
                                                boolean exactYearOnly) {
        for (Candidate c : st.candidateList()) {
            if (strongCandidate(c, id)) return true;
            // Beta v1.29.31: kandidat yang sudah
            // terverifikasi katalog untuk identitas persis
            // ini (seed persisten / verifikasi jalur
            // cepat) adalah kandidat lengkap: membuka lagi
            // langsung verifikasi katalog kandidat itu,
            // tidak mengulang pencarian exhaustive, dan
            // fallback latar berhenti sesudah verifikasi
            // berhasil. Tahun/jumlah lagu wajib persis
            // bila diketahui, supaya kembaran tahun selisih
            // terverifikasi kosong (Coco 2018) tetap
            // memicu pencarian kembaran lebih persis.
            if (verifiedCompleteCandidate(c, id)) return true;
            // Beta v1.29.30: kandidat lengkap tahun persis
            // langsung diverifikasi tanpa menunggu;
            // kandidat tahun selisih tetap diberi jeda
            // singkat supaya kembaran tahun persis (Coco
            // 2017 vs 2018) sempat ketemu pencarian katalog.
            if (exactYearOnly && id.year > 0
                    && c.year != id.year) {
                continue;
            }
            if (c.titleScore >= 90
                    && artistScoreRelease(c.artist, c.name, id) >= 70
                    && (id.explicitState < 0
                            || c.explicitState == id.explicitState)
                    && (id.trackCount == 0 || c.trackCount == 0
                            || Math.abs(c.trackCount
                                    - id.trackCount) <= 1)
                    && (id.type == TYPE_UNKNOWN
                            || typeCompatible(c.name,
                                    c.trackCount,
                                    c.type == TYPE_SINGLE,
                                    c.year, c.explicitState,
                                    c.titleScore,
                                    artistScoreRelease(
                                            c.artist, c.name,
                                            id), id))
                    && (id.year == 0 || c.year == 0
                            || Math.abs(c.year - id.year) <= 1
                            // Beta v1.29.20: kandidat
                            // provisional yang sudah lolos
                            // gerbang (Deluxe polos,
                            // International, tahun beda
                            // catat) adalah kandidat lengkap:
                            // berhenti mencari semua
                            // storefront dan verifikasi
                            // katalognya, jangan bakar kuota
                            // sampai 429 lalu terkunci.
                            || deluxeSameListing(c.name,
                                    c.trackCount,
                                    c.type == TYPE_SINGLE,
                                    c.year, c.titleScore, id)
                            || internationalSameListing(c.name,
                                    c.trackCount,
                                    c.type == TYPE_SINGLE,
                                    c.year, c.titleScore, id)
                            || yearDiffSameListing(c.name,
                                    c.artist, c.trackCount,
                                    c.type == TYPE_SINGLE,
                                    c.year, c.titleScore, id))) {
                return true;
            }
        }
        return false;
    }

    private static boolean verifiedCompleteCandidate(
            Candidate c, ReleaseIdentity id) {
        return c.verified && c.titleScore >= 90
                && (id.explicitState < 0
                        || c.explicitState == id.explicitState)
                && (id.trackCount == 0
                        || c.trackCount == id.trackCount)
                && (id.type == TYPE_UNKNOWN
                        || typeCompatible(c.name, c.trackCount,
                                c.type == TYPE_SINGLE, c.year,
                                c.explicitState, c.titleScore,
                                artistScoreRelease(c.artist,
                                        c.name, id), id))
                && (id.year == 0 || c.year == id.year)
                && editionsEqual(editionMarkers(c.name), id.edition);
    }

    /** Beta v1.29.31 barcode/cover cepat semua album:
     *  kandidat provisional soundtrack/cast yang semua
     *  identitas lainnya persis (judul >=90, tipe sama,
     *  tahun persis, jumlah lagu persis >1, edisi sama
     *  atau Deluxe/International berjudul polos, rating
     *  sama bila diketahui, lagu diketahui) langsung
     *  diverifikasi katalog di jalur cepat, tidak
     *  menunggu pencarian exhaustive selesai dulu —
     *  menunggu itulah yang membuat barcode/cover
     *  "sedang dicari" berdetik-detik walau kandidat
     *  persisnya sudah ketemu di query pertama.
     *  Verifikasi katalog (bukti lagu/artis) tetap yang
     *  memutuskan; bila ditolak, fallback exhaustive
     *  latar tetap jalan mencari kandidat lain/kembaran
     *  lebih persis, jadi identitas tidak dilonggarkan. */
    private static boolean hasFastVerifyCandidate(
            SearchState st, ReleaseIdentity id) {
        if (hasStrongCandidate(st, id)
                || hasCompleteCandidate(st, id, true)) {
            return true;
        }
        if (id.title.isEmpty() || id.year <= 0
                || id.trackCount <= 1
                || id.type == TYPE_UNKNOWN) {
            return false;
        }
        for (Candidate c : st.candidateList()) {
            if (c.titleScore < 90 || c.year != id.year
                    || c.trackCount != id.trackCount) {
                continue;
            }
            if (id.explicitState >= 0
                    && c.explicitState != id.explicitState) {
                continue;
            }
            boolean typeOk = typeCompatible(c.name,
                    c.trackCount, c.type == TYPE_SINGLE,
                    c.year, c.explicitState, c.titleScore,
                    artistScoreRelease(c.artist, c.name, id),
                    id);
            if (!typeOk) continue;
            if (!editionsEqual(editionMarkers(c.name), id.edition)
                    && !deluxeSameListing(c.name,
                            c.trackCount,
                            c.type == TYPE_SINGLE, c.year,
                            c.titleScore, id)
                    && !internationalSameListing(c.name,
                            c.trackCount,
                            c.type == TYPE_SINGLE, c.year,
                            c.titleScore, id)) {
                continue;
            }
            boolean shape = oursVarious(id)
                    || franchiseArtistExact(c.name, c.artist,
                            c.trackCount,
                            c.type == TYPE_SINGLE, c.year,
                            c.explicitState, c.titleScore, id)
                    || hasSoundtrackDescriptorCanon(
                            canonTitle(id.album))
                    || hasSoundtrackDescriptorCanon(
                            canonTitle(c.name))
                    || !sharedCastCore(c.artist, id.artist)
                            .isEmpty()
                    || soundtrackSharedMember(c.artist, id,
                            c.name);
            if (!shape) {
                for (String member : artistMembers(c.artist)) {
                    if (castCore(member) != null) {
                        shape = true;
                        break;
                    }
                }
            }
            if (!shape) {
                for (String member : artistMembers(id.artist)) {
                    if (castCore(member) != null) {
                        shape = true;
                        break;
                    }
                }
            }
            if (shape) return true;
        }
        return false;
    }

    /** Storefront menurut skrip judul/artis: Hangul KR,
     *  kana JP, Han TW/HK. Hanya istilah pencarian; gerbang
     *  identitas tidak berubah. */
    private static List<String> scriptCountries(String text) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (text != null) {
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch >= '\uAC00' && ch <= '\uD7A3') out.add("KR");
                else if ((ch >= '\u3040' && ch <= '\u30FF')
                        || (ch >= '\u31F0' && ch <= '\u31FF')) {
                    out.add("JP");
                } else if (ch >= '\u4E00' && ch <= '\u9FFF') {
                    out.add("TW");
                    out.add("HK");
                }
            }
        }
        if (text != null) {
            String low = text.toLowerCase(Locale.ROOT);
            // Nama bahasa di judul (Snow White Mandarin
            // Chinese) menunjuk storefront bahasa itu,
            // walau judulnya sendiri huruf Latin.
            if (low.contains("mandarin")
                    || low.contains("chinese")) {
                out.add("TW"); out.add("HK");
                out.add("CN"); out.add("SG");
            }
            if (low.contains("korean")) out.add("KR");
            if (low.contains("japanese")) out.add("JP");
            if (low.contains("thai")) out.add("TH");
            if (low.contains("vietnamese")) out.add("VN");
            if (low.contains("hindi")) out.add("IN");
            if (low.contains("spanish")
                    || low.contains("espanol")
                    || low.contains("español")) {
                out.add("MX"); out.add("ES");
            }
            if (low.contains("french")) out.add("FR");
            if (low.contains("german")) out.add("DE");
            if (low.contains("portuguese")) {
                out.add("BR"); out.add("PT");
            }
            if (low.contains("indonesian")
                    || low.contains("bahasa")) out.add("ID");
            if (low.contains("malay")) out.add("MY");
            if (low.contains("tagalog")
                    || low.contains("filipino")) out.add("PH");
            if (low.contains("arabic")) {
                out.add("AE"); out.add("SA"); out.add("EG");
            }
            if (low.contains("turkish")) out.add("TR");
            if (low.contains("russian")) out.add("RU");
            if (low.contains("italian")) out.add("IT");
            if (low.contains("dutch")) out.add("NL");
            if (low.contains("polish")) out.add("PL");
        }
        return new ArrayList<>(out);
    }

    /** Semua storefront Apple Music (kode negara iTunes
     *  Search). Urutan: skrip/bahasa judul dulu (di
     *  pemanggil), lalu daftar ini; pencarian berhenti
     *  begitu kandidat lengkap ketemu. */
    private static final String[] ALL_STOREFRONTS = {
            "US", "ID", "GB", "JP", "KR", "TW", "HK", "CN",
            "SG", "MY", "TH", "PH", "VN", "IN", "AU", "CA",
            "DE", "FR", "NL", "BR", "MX", "ES", "IT", "TR",
            "AE", "SA", "EG", "ZA", "NG", "KE", "AR", "CL",
            "CO", "PE", "PL", "SE", "NO", "DK", "FI", "IE",
            "NZ", "CH", "AT", "BE", "PT", "GR", "CZ", "HU",
            "RO", "UA", "RU", "IL", "QA", "KW", "OM", "BH",
            "JO", "LB", "MA", "DZ", "TN", "GH", "TZ", "UG",
            "ZM", "ZW", "BW", "MU", "SN", "CI", "CM", "AO",
            "MZ", "MG", "ET", "LK", "BD", "PK", "NP", "MM",
            "KH", "LA", "BN", "FJ", "PG", "SB", "VU", "TO",
            "WS", "KI", "FM", "MH", "PW", "NR", "TV", "CK",
            "NU", "TK", "AS", "GU", "MP", "PR", "VI", "BS",
            "BB", "JM", "TT", "GY", "SR", "BZ", "GT", "HN",
            "SV", "NI", "CR", "PA", "DO", "HT", "CU", "EC",
            "BO", "PY", "UY", "VE", "GF", "MQ", "GP", "RE",
            "YT", "NC", "PF", "WF", "PM", "GL", "FO", "IS",
            "LU", "MC", "AD", "SM", "VA", "LI", "MT", "CY",
            "EE", "LV", "LT", "SK", "SI", "HR", "BA", "RS",
            "ME", "MK", "AL", "BG", "MD", "BY", "GE", "AM",
            "AZ", "KZ", "UZ", "KG", "TJ", "TM", "MN", "BT",
            "MV", "AF", "IQ", "YE", "PS", "LY", "SD", "SO",
            "ER", "DJ", "MR", "ML", "BF", "NE", "TD", "CF",
            "CG", "CD", "GA", "GQ", "ST", "CV", "GM", "GN",
            "GW", "LR", "SL", "TG", "BJ", "RW", "BI", "MW",
            "LS", "SZ", "NA", "KM", "SC", "SH", "FK", "GS",
            "AQ", "BV", "HM", "IO", "CX", "CC", "NF", "UM",
    };

    /** Pecahan judul untuk istilah pencarian saja:
     *  뛰어(JUMP) -> 뛰어, JUMP; judul tour panjang ->
     *  segmen dash/colon. Penerimaan tetap gerbang persis. */
    private static List<String> titleSearchVariants(String raw) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (raw == null) return new ArrayList<>(out);
        String[] parts = raw.split(
                "[\\(\\)\\[\\]\\-–—:：/]+");
        for (String p : parts) {
            String v = p.trim();
            if (v.length() >= 2 && !v.equals(raw.trim())) {
                out.add(v);
            }
        }
        return new ArrayList<>(out);
    }

    private static JSONArray itunesLookup(String query,
                                          String country,
                                          SearchState st) {
        String queryKey = "lookup|" + country + "|" + query;
        if (!st.claimQuery(queryKey)) return new JSONArray();
        Http h = getHttpSearch(
                "https://itunes.apple.com/lookup?" + query
                        + "&country=" + country);
        if (h.code != 200) {
            st.finishQuery(queryKey, false);
            synchronized (st) {
                st.failCount++;
                if (st.queryFails.size() < 12) {
                    st.queryFails.add(
                            country + ":lookup" + h.code);
                }
            }
            return null;
        }
        try {
            JSONArray rs = new JSONObject(h.body)
                    .optJSONArray("results");
            if (rs == null) {
                st.finishQuery(queryKey, false);
                synchronized (st) { st.failCount++; }
            } else {
                st.finishQuery(queryKey, true);
            }
            return rs;
        } catch (Throwable t) {
            st.finishQuery(queryKey, false);
            synchronized (st) { st.failCount++; }
            return null;
        }
    }

    /** v1.29 fallback diskografi artis: indeks pencarian
     *  album/lagu Apple bolong untuk sebagian rilisan
     *  (Dead End, DEADLINE hitam explicit, BLACKPINK EP
     *  lama, BTS lama) padahal rilisan ada di daftar artis.
     *  Artis wajib cocok >=70 (penjaga nama sama), semua
     *  rilisan lewat candidateFrom yang sama persis.
     *  Beta v1.29.26: lookup diskografi per artis x
     *  negara jalan paralel batch 3 (dulu berurutan,
     *  tiap respons limit=200 besar); gabung urutan asal,
     *  berhenti sesudah batch bila kandidat lengkap. */
    private static void artistLookupAlbums(ReleaseIdentity id,
                                           SearchState st) {
        artistLookupAlbums(id, st, () -> false);
    }

    private static void artistLookupAlbums(
            ReleaseIdentity id, SearchState st,
            java.util.function.BooleanSupplier cancelled) {
        String artistFirst = firstArtistRaw(id.artist);
        String artistFull = artistQueryTerm(id.artist);
        LinkedHashSet<String> countries = new LinkedHashSet<>(
                Arrays.asList("ID", "US"));
        countries.addAll(scriptCountries(id.album + " "
                + id.title + " " + id.artist));
        LinkedHashSet<Long> artistIds = new LinkedHashSet<>();
        for (String term : dedupeTerms(artistFull, artistFirst)) {
            for (String country : countries) {
                if (cancelled.getAsBoolean()) return;
                JSONArray rs = itunesSearch(term, "musicArtist",
                        country, st);
                if (rs == null) continue;
                for (int i = 0; i < rs.length(); i++) {
                    JSONObject r = rs.optJSONObject(i);
                    if (r == null) continue;
                    if (artistScoreRelease(
                            r.optString("artistName"), id)
                            < 70) continue;
                    long aid = r.optLong("artistId");
                    if (aid > 0) artistIds.add(aid);
                    if (artistIds.size() >= 3) break;
                }
                if (artistIds.size() >= 3
                        || hasCompleteCandidate(st, id)) break;
            }
            if (!artistIds.isEmpty()) break;
        }
        List<SearchTask> tasks = new ArrayList<>();
        for (Long aidBox : artistIds) {
            final long aid = aidBox;
            for (String countryBox : countries) {
                final String country = countryBox;
                tasks.add(part -> {
                    JSONArray rs = itunesLookup("id=" + aid
                            + "&entity=album&limit=200",
                            country, part);
                    if (rs != null) {
                        for (int i = 0; i < rs.length(); i++) {
                            JSONObject r = rs.optJSONObject(i);
                            if (r == null) continue;
                            if (!"collection".equals(
                                    r.optString("wrapperType"))) {
                                continue;
                            }
                            part.add(candidateFrom(r, id, 0, part));
                        }
                    }
                });
            }
        }
        runSearchBatches(st, tasks, 3,
                () -> hasCompleteCandidate(st, id)
                        || st.failCount >= 3,
                PRI_BACKGROUND, currentWorkSeq(), 0L,
                cancelled);
    }

    /** Gabung hasil pencarian paralel ke state job.
     *  Aman dipanggil race terlambat sesudah pemanggil
     *  jalur cepat sudah lanjut verifikasi katalog. */
    private static void mergeSearch(SearchState into,
                                    SearchState part) {
        if (part == null || part == into) return;
        for (Candidate c : part.candidateList()) into.add(c);
        List<String> fails;
        List<String> rejected;
        List<Integer> ranks;
        synchronized (part) {
            fails = new ArrayList<>(part.queryFails);
            rejected = new ArrayList<>(part.rejected);
            ranks = new ArrayList<>(part.rejectedRank);
        }
        synchronized (into) {
            into.failCount += part.failCount;
            for (String f : fails) {
                if (into.queryFails.size() < 12) {
                    into.queryFails.add(f);
                }
            }
        }
        for (int i = 0; i < rejected.size(); i++) {
            into.addRejected(
                    Math.abs((long) rejected.get(i)
                            .hashCode()) + 1L,
                    ranks.get(i), rejected.get(i));
        }
    }

    /** Beta v1.29.26: jalankan tugas pencarian kandidat
     *  paralel terbatas (batchSize <= 3, pool bersama
     *  SEARCH_IO) dan gabung hasilnya dalam urutan tugas
     *  asal, supaya urutan kandidat pertama-ketemu dan
     *  diagnostik query-gagal tidak berubah. Berhenti
     *  sesudah batch bila stopAfterBatch benar (kandidat
     *  persis/kuat/lengkap ketemu); tugas dalam batch
     *  yang sama mungkin sudah jalan, itu batas volume
     *  tambahannya. Gerbang identitas tiap tugas sama
     *  persis seperti jalur berurutan. */
    private interface SearchTask {
        void run(SearchState part);
    }

    private static void runSearchBatches(
            SearchState st, List<SearchTask> tasks,
            int batchSize,
            java.util.function.BooleanSupplier stopAfterBatch) {
        runSearchBatches(st, tasks, batchSize, stopAfterBatch,
                currentPriority(), currentWorkSeq(), 0L,
                () -> false);
    }

    private static void runSearchBatches(
            SearchState st, List<SearchTask> tasks,
            int batchSize,
            java.util.function.BooleanSupplier stopAfterBatch,
            int priority, long seq, long deadlineMs,
            java.util.function.BooleanSupplier cancelled) {
        for (int from = 0; from < tasks.size();
                from += batchSize) {
            if (cancelled.getAsBoolean()) return;
            int to = Math.min(tasks.size(), from + batchSize);
            List<Future<SearchState>> futures = new ArrayList<>();
            for (int i = from; i < to; i++) {
                final SearchTask task = tasks.get(i);
                futures.add(submitPriority(SEARCH_IO, priority,
                        seq, (Callable<SearchState>) () -> {
                    SearchState part = st.part();
                    task.run(part);
                    return part;
                }));
            }
            for (Future<SearchState> f : futures) {
                try {
                    long waitMs = deadlineMs > 0
                            ? Math.max(1L, deadlineMs
                                    - System.currentTimeMillis())
                            : 120000L;
                    mergeSearch(st, f.get(waitMs,
                            TimeUnit.MILLISECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    synchronized (st) { st.failCount++; }
                    return;
                } catch (Throwable t) {
                    synchronized (st) { st.failCount++; }
                    f.cancel(true);
                }
            }
            if (stopAfterBatch != null
                    && stopAfterBatch.getAsBoolean()) {
                return;
            }
        }
    }

    /** Beta v1.29.27 race jalur cepat: semua tugas
     *  dikirim sekaligus ke pool prioritas, hasil
     *  digabung urutan selesai. Berhenti menunggu
     *  begitu kandidat kuat/lengkap ketemu atau batas
     *  jalur cepat habis; tugas antre dibatalkan,
     *  tugas yang sudah jalan boleh menggabung hasil
     *  terlambat ke job yang sama untuk fallback. */
    private static void raceSearch(
            SearchState st, List<SearchTask> tasks,
            int priority, long seq, long deadlineMs,
            java.util.function.BooleanSupplier stop,
            java.util.function.BooleanSupplier cancelled) {
        // Beta v1.29.34 hedge: dua query pertama
        // langsung, berikutnya sesudah 350ms atau
        // ada yang selesai, maksimal 3 bersamaan;
        // tidak semua query ditembak sekaligus.
        List<Future<SearchState>> pending = new ArrayList<>();
        int nextTask = 0;
        long lastLaunch = 0L;
        while ((nextTask < tasks.size()
                        || !pending.isEmpty())
                && !stop.getAsBoolean()
                && !cancelled.getAsBoolean()) {
            while (nextTask < tasks.size()
                    && pending.size() < 3
                    && (nextTask < 2 || pending.isEmpty()
                            || System.currentTimeMillis()
                                    - lastLaunch >= 350L)
                    && !stop.getAsBoolean()
                    && !cancelled.getAsBoolean()) {
                final SearchTask task = tasks.get(nextTask++);
                lastLaunch = System.currentTimeMillis();
                pending.add(submitPriority(
                        SEARCH_IO, priority, seq,
                        (Callable<SearchState>) () -> {
                    SearchState part = st.part();
                    task.run(part);
                    mergeSearch(st, part);
                    return part;
                }));
            }
            if (pending.isEmpty()) break;
            long waitMs = deadlineMs > 0
                    ? deadlineMs - System.currentTimeMillis()
                    : 120000L;
            if (waitMs <= 0) break;
            boolean progressed = false;
            for (int i = pending.size() - 1; i >= 0; i--) {
                Future<SearchState> f = pending.get(i);
                if (f.isDone()) {
                    pending.remove(i);
                    progressed = true;
                    try { f.get(); }
                    catch (Throwable ignored) {}
                }
            }
            if (!progressed) {
                try { Thread.sleep(20); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        // Antre dibatalkan; yang sudah jalan tidak bisa
        // dihentikan aman dan hasil terlambatnya tetap
        // masuk job yang sama lewat mergeSearch di atas.
        for (Future<SearchState> f : pending) f.cancel(false);
    }

    /** Beta v1.29.22: indeks iTunes Search melewatkan
     *  kembaran Deluxe/bahasa (Coco Deluxe 2017 kredit
     *  komposer dan Snow White Mandarin tidak muncul di
     *  iTunes Search ID/US/TW/HK/SG, padahal ada di
     *  katalog Apple dan pencarian katalog amp-api
     *  menemukannya di US/ID). Pencarian katalog ini
     *  hanya istilah pencarian tambahan: kandidatnya
     *  lewat releaseScore dan bukti lagu katalog yang
     *  sama persis, edisi tetangga tetap ditolak.
     *  Jalan hanya bila belum ada kandidat kuat
     *  (tahun persis), sebelum keliling semua
     *  storefront membakar kuota sampai 429.
     *  Beta v1.29.26: pasangan storefront x istilah
     *  jalan paralel batch 3 (dulu berurutan sampai
     *  6 storefront x 2 istilah sebelum fase berikut),
     *  gabung urutan asal, berhenti sesudah batch bila
     *  kandidat kuat ketemu. Token ditolak di batch:
     *  refresh sekali (dedup antar-thread) lalu hanya
     *  tugas yang ditolak diulang. */
    private static final class CatalogSearchPart {
        final SearchState part;
        int code = 0;
        String store = "";
        String term = "";

        CatalogSearchPart() { this(new SearchState()); }

        CatalogSearchPart(SearchState shared) {
            part = shared == null
                    ? new SearchState() : shared.part();
        }
    }

    private static CatalogSearchPart catalogSearchOne(
            ReleaseIdentity id, String store, String term,
            String tok) {
        return catalogSearchOne(id, store, term, tok, null);
    }

    private static CatalogSearchPart catalogSearchOne(
            ReleaseIdentity id, String store, String term,
            String tok, SearchState shared) {
        CatalogSearchPart out = new CatalogSearchPart(shared);
        out.store = store;
        out.term = term;
        SearchState st = out.part;
        String queryKey = "catalog-search|" + store
                + "|" + term;
        if (!st.claimQuery(queryKey)) {
            out.code = 200;
            return out;
        }
        String url = "https://amp-api.music.apple.com"
                + "/v1/catalog/" + store
                + "/search?term=" + enc(term)
                + "&types=albums&limit=25";
        if (currentPriority() >= PRI_BACKGROUND
                && System.currentTimeMillis()
                        < catalog429Until) {
            out.code = 429;
            st.finishQuery(queryKey, false);
            st.failCount++;
            if (st.queryFails.size() < 12) {
                st.queryFails.add(
                        store + ":katalog429-cooldown");
            }
            return out;
        }
        Http h = getHttpCatalog(url, tok);
        out.code = h.code;
        if (h.code == 429) {
            catalog429Until = System.currentTimeMillis()
                    + 30000L;
        }
        if (h.code != 200) {
            st.finishQuery(queryKey, false);
            st.failCount++;
            if (st.queryFails.size() < 12) {
                st.queryFails.add(store + ":katalog" + h.code);
            }
            return out;
        }
        try {
            JSONObject results = new JSONObject(h.body)
                    .optJSONObject("results");
            JSONObject albums = results == null ? null
                    : results.optJSONObject("albums");
            JSONArray data = albums == null ? null
                    : albums.optJSONArray("data");
            if (data == null) {
                st.finishQuery(queryKey, true);
                return out;
            }
            for (int i = 0; i < data.length(); i++) {
                JSONObject item = data.optJSONObject(i);
                JSONObject attrs = item == null ? null
                        : item.optJSONObject("attributes");
                if (item == null || attrs == null) continue;
                Candidate cand = new Candidate();
                try {
                    cand.id = Long.parseLong(item.optString("id"));
                } catch (Throwable t) {
                    continue;
                }
                cand.name = attrs.optString("name");
                cand.artist = attrs.optString("artistName");
                cand.trackCount = attrs.optInt("trackCount");
                cand.year = releaseYear(
                        attrs.optString("releaseDate"));
                cand.type = candidateType(cand.name,
                        cand.trackCount,
                        attrs.optBoolean("isSingle"));
                cand.explicitState = explicitStateOf(
                        attrs.optString("contentRating"));
                if (cand.explicitState < 0) {
                    cand.explicitState =
                            titleExplicitState(cand.name);
                }
                JSONObject art = attrs.optJSONObject("artwork");
                cand.artwork = art == null ? ""
                        : art.optString("url");
                int score = releaseScore(cand.name, cand.artist,
                        cand.trackCount,
                        attrs.optBoolean("isSingle"), cand.year,
                        cand.explicitState, id);
                if (score < 0) {
                    String ours = !id.album.isEmpty()
                            ? id.album : id.title;
                    int ts = releaseTitleScore(cand.name, ours);
                    int as = artistScoreRelease(cand.artist,
                            cand.name, id);
                    if (ts >= 60 || as >= 70) {
                        cand.titleScore = ts;
                        int rank = rejectedRank(cand.name,
                                cand.artist, cand.trackCount,
                                attrs.optBoolean("isSingle"),
                                cand.year, cand.explicitState,
                                id, ts, as);
                        if (shared != null) {
                            shared.addRejected(cand.id,
                                    rank,
                                    candidateText(cand)
                                            + " alasan="
                                            + rejectReason(cand.name,
                                                    cand.artist,
                                                    cand.trackCount,
                                                    attrs.optBoolean(
                                                            "isSingle"),
                                                    cand.year,
                                                    cand.explicitState,
                                                    id)
                                            + " (pencarian katalog)");
                        }
                        st.addRejected(cand.id,
                                rank,
                                candidateText(cand)
                                        + " alasan="
                                        + rejectReason(cand.name,
                                                cand.artist,
                                                cand.trackCount,
                                                attrs.optBoolean(
                                                        "isSingle"),
                                                cand.year,
                                                cand.explicitState,
                                                id)
                                        + " (pencarian katalog)");
                    }
                    continue;
                }
                cand.titleScore = releaseTitleScore(cand.name,
                        !id.album.isEmpty() ? id.album : id.title);
                cand.score = score;
                st.add(cand);
                if (shared != null) shared.add(cand);
            }
            st.finishQuery(queryKey, true);
        } catch (Throwable t) {
            st.finishQuery(queryKey, false);
            st.failCount++;
            if (st.queryFails.size() < 12) {
                st.queryFails.add(store + ":katalog-parse-gagal");
            }
        }
        return out;
    }

    private static List<CatalogSearchPart> catalogSearchBatch(
            ReleaseIdentity id, List<String[]> jobs, String tok) {
        return catalogSearchBatch(id, jobs, tok, null,
                currentPriority(), currentWorkSeq(), 0L);
    }

    private static List<CatalogSearchPart> catalogSearchBatch(
            ReleaseIdentity id, List<String[]> jobs, String tok,
            SearchState shared, int priority, long seq,
            long deadlineMs) {
        List<Future<CatalogSearchPart>> futures = new ArrayList<>();
        for (String[] job : jobs) {
            final String store = job[0];
            final String term = job[1];
            // Pencarian katalog tidak berebut thread race
            // iTunes lagi: pool katalog sendiri.
            futures.add(submitPriority(CATALOG_SEARCH_IO, priority, seq,
                    (Callable<CatalogSearchPart>) () ->
                            catalogSearchOne(id, store, term,
                                    tok, shared)));
        }
        List<CatalogSearchPart> parts = new ArrayList<>();
        for (int i = 0; i < futures.size(); i++) {
            try {
                long waitMs = deadlineMs > 0
                        ? Math.max(1L, deadlineMs
                                - System.currentTimeMillis())
                        : 120000L;
                parts.add(futures.get(i).get(waitMs,
                        TimeUnit.MILLISECONDS));
            } catch (Throwable t) {
                if (t instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                futures.get(i).cancel(false);
                CatalogSearchPart failed =
                        new CatalogSearchPart(shared);
                failed.store = jobs.get(i)[0];
                failed.term = jobs.get(i)[1];
                failed.part.failCount++;
                parts.add(failed);
            }
        }
        return parts;
    }

    private static void catalogSearchAlbums(ReleaseIdentity id,
                                            SearchState st) {
        catalogSearchAlbums(id, st, () -> false,
                currentPriority(), currentWorkSeq(), 0L);
    }

    private static void catalogSearchAlbums(
            ReleaseIdentity id, SearchState st,
            java.util.function.BooleanSupplier stop,
            int priority, long seq, long deadlineMs) {
        if (stop.getAsBoolean()) return;
        String tok = appleToken(false, null);
        if (tok.isEmpty()) {
            synchronized (st) {
                st.failCount++;
                if (st.queryFails.size() < 12) {
                    st.queryFails.add("katalog:token-gagal");
                }
            }
            return;
        }
        LinkedHashSet<String> stores = new LinkedHashSet<>(
                Arrays.asList("us", "id"));
        for (String sc : scriptCountries(id.album + " "
                + id.title + " " + id.artist)) {
            stores.add(sc.toLowerCase(Locale.ROOT));
        }
        try {
            String gl = ContentLocale.gl();
            if (gl != null && gl.length() == 2) {
                stores.add(gl.toLowerCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        // Beta v1.29.27: judul persis istilah pertama,
        // lalu judul persis + kredit khas, lalu judul
        // bersih + artis penuh. Job istilah-dulu lintas
        // storefront, bukan storefront-dulu istilah lemah.
        List<String> terms = new ArrayList<>();
        if (!id.album.isEmpty()) {
            String raw = id.album.trim();
            terms = dedupeTerms(raw,
                    raw + " " + distinctArtistRaw(id.artist),
                    cleanTerm(id.album) + " "
                            + artistQueryTerm(id.artist));
        } else if (!id.title.isEmpty()) {
            terms = dedupeTerms(
                    cleanTerm(id.title) + " "
                            + distinctArtistRaw(id.artist),
                    cleanTerm(id.title) + " "
                            + artistQueryTerm(id.artist));
        }
        List<String> storeList = new ArrayList<>();
        for (String store : stores) {
            if (storeList.size() >= 6) break;
            storeList.add(store);
        }
        List<String[]> jobs = new ArrayList<>();
        for (String term : terms) {
            for (String store : storeList) {
                jobs.add(new String[]{store, term});
            }
        }
        boolean tokenRefreshed = false;
        for (int from = 0; from < jobs.size(); from += 3) {
            if (stop.getAsBoolean()
                    || hasFastVerifyCandidate(st, id)
                    || st.failCount >= 18) {
                return;
            }
            List<String[]> batch = jobs.subList(from,
                    Math.min(jobs.size(), from + 3));
            List<CatalogSearchPart> parts =
                    catalogSearchBatch(id, batch, tok, st,
                            priority, seq, deadlineMs);
            boolean anyReject = false;
            for (CatalogSearchPart part : parts) {
                if (part.code == 401 || part.code == 403) {
                    anyReject = true;
                }
            }
            if (anyReject && !tokenRefreshed) {
                tokenRefreshed = true;
                String fresh = refreshTokenAfterReject(tok, null);
                if (fresh.isEmpty()) {
                    for (CatalogSearchPart part : parts) {
                        if (part.code != 401 && part.code != 403) {
                            mergeSearch(st, part.part);
                        }
                    }
                    synchronized (st) {
                        st.failCount++;
                        if (st.queryFails.size() < 12) {
                            st.queryFails.add(
                                    "katalog:token-gagal");
                        }
                    }
                    return;
                }
                tok = fresh;
                List<String[]> retryJobs = new ArrayList<>();
                List<Integer> retryAt = new ArrayList<>();
                for (int i = 0; i < parts.size(); i++) {
                    if (parts.get(i).code == 401
                            || parts.get(i).code == 403) {
                        retryJobs.add(batch.get(i));
                        retryAt.add(i);
                    }
                }
                List<CatalogSearchPart> retried =
                        catalogSearchBatch(id, retryJobs, tok, st,
                                priority, seq, deadlineMs);
                for (int i = 0; i < retried.size(); i++) {
                    parts.set(retryAt.get(i), retried.get(i));
                }
            }
            for (CatalogSearchPart part : parts) {
                mergeSearch(st, part.part);
            }
            if (hasFastVerifyCandidate(st, id)
                    || st.failCount >= 18) {
                return;
            }
        }
    }

    /** Beta v1.29.27 jalur cepat semua album:
     *  kandidat persisten kuat/terverifikasi dulu,
     *  lalu race judul persis + kredit khas ID/US,
     *  judul bersih + artis penuh + tahun, lagu persis,
     *  dan pencarian katalog judul persis bersamaan.
     *  Token katalog dipanaskan bersamaan; iTunes tidak
     *  menunggu token. Berhenti menunggu begitu kandidat
     *  kuat ketemu, supaya verifikasi katalog langsung
     *  jalan tanpa fallback exhaustive. */
    private static void runCandidateFast(CandJob job) {
        ReleaseIdentity id = job.identity;
        SearchState st = job.state;
        warmTokenAsync();
        job.stage = "kandidat persisten";
        st.stage = job.stage;
        job.seedUsed = loadPersistentCandidates(id, st);
        st.seedUsed = job.seedUsed;
        if (job.cancelled
                || hasStrongCandidate(st, id)
                || hasCompleteCandidate(st, id)) {
            job.stage = job.seedUsed
                    ? "kandidat persisten ketemu"
                    : "jalur cepat selesai";
            st.stage = job.stage;
            return;
        }
        long started = System.currentTimeMillis();
        long deadline = started + 6500L;
        job.stage = "jalur cepat judul persis";
        st.stage = job.stage;
        String album = id.album;
        String title = id.title;
        boolean albumKnown = !album.isEmpty();
        boolean titleKnown = !title.isEmpty();
        String artistFull = artistQueryTerm(id.artist);
        String distinct = distinctArtistRaw(id.artist);
        List<SearchTask> tasks = new ArrayList<>();
        if (albumKnown) {
            String exact = album.trim() + " " + distinct;
            String cleanYear = cleanTerm(album) + " "
                    + artistFull
                    + (id.year > 0 ? " " + id.year : "");
            tasks.add(part -> searchAlbums(
                    exact, "ID", id, part));
            tasks.add(part -> searchAlbums(
                    exact, "US", id, part));
            tasks.add(part -> searchAlbums(
                    cleanYear, "ID", id, part));
            tasks.add(part -> searchAlbums(
                    cleanYear, "US", id, part));
            if (titleKnown) {
                String song = cleanTerm(title) + " " + distinct;
                tasks.add(part -> searchSongs(
                        song, "ID", id, part));
                tasks.add(part -> searchSongs(
                        song, "US", id, part));
            }
        } else if (titleKnown) {
            String exactSong = cleanTerm(title) + " " + distinct;
            String fullSong = cleanTerm(title) + " " + artistFull;
            tasks.add(part -> searchSongs(
                    exactSong, "ID", id, part));
            tasks.add(part -> searchSongs(
                    exactSong, "US", id, part));
            tasks.add(part -> searchSongs(
                    fullSong, "ID", id, part));
            tasks.add(part -> searchSongs(
                    fullSong, "US", id, part));
        }
        java.util.function.BooleanSupplier stop = () ->
                job.cancelled
                        || hasFastVerifyCandidate(st, id)
                        || (hasCompleteCandidate(st, id)
                                && System.currentTimeMillis()
                                        - started > 900L);
        Future<?> catalogFuture = submitPriority(
                CAND_IO, job.priority, job.seq, () -> {
            catalogSearchAlbums(id, st,
                    () -> job.cancelled
                            || hasFastVerifyCandidate(st, id)
                            || System.currentTimeMillis()
                                    > deadline,
                    job.priority, job.seq, deadline);
            return null;
        });
        raceSearch(st, tasks, job.priority, job.seq,
                deadline, stop, () -> job.cancelled);
        while (!catalogFuture.isDone()
                && !stop.getAsBoolean()
                && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(20); }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (!hasFastVerifyCandidate(st, id) && !job.cancelled
                && System.currentTimeMillis() < deadline) {
            LinkedHashSet<String> countries =
                    new LinkedHashSet<>(scriptCountries(
                            album + " " + title + " "
                                    + id.artist));
            try {
                String gl = ContentLocale.gl();
                if (gl != null && gl.length() == 2) {
                    countries.add(gl.toUpperCase(Locale.ROOT));
                }
            } catch (Throwable ignored) {}
            countries.remove("ID");
            countries.remove("US");
            if (!countries.isEmpty()) {
                job.stage = "jalur cepat storefront bahasa";
                st.stage = job.stage;
                String exact = albumKnown
                        ? album.trim() + " " + distinct
                        : cleanTerm(title) + " " + distinct;
                List<SearchTask> scriptTasks = new ArrayList<>();
                for (String countryBox : countries) {
                    final String country = countryBox;
                    scriptTasks.add(part -> {
                        if (albumKnown) {
                            searchAlbums(exact, country,
                                    id, part);
                        } else {
                            searchSongs(exact, country,
                                    id, part);
                        }
                    });
                }
                raceSearch(st, scriptTasks, job.priority,
                        job.seq, deadline, stop,
                        () -> job.cancelled);
            }
        }
        job.stage = hasFastVerifyCandidate(st, id)
                ? "kandidat kuat ketemu"
                : "jalur cepat selesai, fallback latar";
        st.stage = job.stage;
    }

    /** Beta v1.29.27 fallback exhaustive latar:
     *  cakupan lama dipertahankan (istilah generik,
     *  katalog, storefront tambahan, varian judul,
     *  diskografi artis, semua storefront), tetapi
     *  prioritas latar, query berhasil jalur cepat
     *  tidak diulang, dan berhenti antar fase/batch
     *  bila hasil sudah ketemu. Gerbang identitas
     *  persis tidak berubah. */
    private static void runCandidateFull(CandJob job) {
        ReleaseIdentity id = job.identity;
        SearchState st = job.state;
        if (job.cancelled) return;
        warmTokenAsync();
        String album = id.album;
        String title = id.title;
        boolean albumKnown = !album.isEmpty();
        boolean titleKnown = !title.isEmpty();
        String artistFull = artistQueryTerm(id.artist);
        String artistFirst = firstArtistRaw(id.artist);
        java.util.function.BooleanSupplier cancelled =
                () -> job.cancelled;
        job.stage = "fallback latar istilah inti";
        st.stage = job.stage;
        if (albumKnown) {
            String cleanAlbum = cleanTerm(album);
            List<String> terms = id.year > 0
                    ? dedupeTerms(
                            cleanAlbum + " " + artistFirst
                                    + " " + id.year,
                            cleanAlbum + " " + artistFull,
                            cleanAlbum + " " + artistFirst)
                    : dedupeTerms(
                            cleanAlbum + " " + artistFull,
                            cleanAlbum + " " + artistFirst);
            for (String termBox : terms) {
                if (job.cancelled
                        || hasExactCandidate(st, id)) break;
                final String term = termBox;
                runSearchBatches(st, Arrays.asList(
                        part -> searchAlbums(term, "ID", id, part),
                        part -> searchAlbums(term, "US", id, part)),
                        2, null, PRI_BACKGROUND, job.seq, 0L,
                        cancelled);
            }
            if (!job.cancelled && !st.hasCandidates()
                    && st.failCount < 3) {
                searchAlbums(terms.get(0), "GB", id, st);
                if (!st.hasCandidates()) {
                    runSearchBatches(st, Arrays.asList(
                            part -> searchAlbums(cleanAlbum,
                                    "ID", id, part),
                            part -> searchAlbums(cleanAlbum,
                                    "US", id, part),
                            part -> searchAlbums(cleanAlbum,
                                    "GB", id, part)),
                            3, null, PRI_BACKGROUND, job.seq,
                            0L, cancelled);
                }
                if (!st.hasCandidates()
                        && !cleanAlbum.equals(album.trim())) {
                    final String raw = album.trim() + " "
                            + artistFirst;
                    runSearchBatches(st, Arrays.asList(
                            part -> searchAlbums(raw, "ID", id, part),
                            part -> searchAlbums(raw, "US", id, part)),
                            2, null, PRI_BACKGROUND, job.seq,
                            0L, cancelled);
                }
            }
            if (!job.cancelled && titleKnown
                    && st.failCount < 3
                    && !hasExactCandidate(st, id)) {
                List<String> songTerms = dedupeTerms(
                        cleanTerm(title) + " " + artistFull,
                        cleanTerm(title) + " " + artistFirst);
                for (String termBox : songTerms) {
                    if (job.cancelled
                            || hasExactCandidate(st, id)) break;
                    final String term = termBox;
                    runSearchBatches(st, Arrays.asList(
                            part -> searchSongs(term, "ID", id, part),
                            part -> searchSongs(term, "US", id, part)),
                            2, null, PRI_BACKGROUND, job.seq,
                            0L, cancelled);
                }
                if (!st.hasCandidates()) {
                    searchSongs(songTerms.get(0), "GB", id, st);
                }
            }
        } else if (titleKnown) {
            String cleanTitle = cleanTerm(title);
            List<String> terms = dedupeTerms(
                    cleanTitle + " " + artistFull,
                    cleanTitle + " " + artistFirst);
            for (String termBox : terms) {
                if (job.cancelled
                        || hasExactCandidate(st, id)) break;
                final String term = termBox;
                runSearchBatches(st, Arrays.asList(
                        part -> searchSongs(term, "ID", id, part),
                        part -> searchSongs(term, "US", id, part)),
                        2, null, PRI_BACKGROUND, job.seq, 0L,
                        cancelled);
            }
            if (!job.cancelled && !st.hasCandidates()
                    && st.failCount < 3) {
                searchSongs(terms.get(0), "GB", id, st);
                if (!st.hasCandidates()) {
                    runSearchBatches(st, Arrays.asList(
                            part -> searchSongs(cleanTitle,
                                    "ID", id, part),
                            part -> searchSongs(cleanTitle,
                                    "US", id, part)),
                            2, null, PRI_BACKGROUND, job.seq,
                            0L, cancelled);
                }
            }
        }
        if (!job.cancelled && !hasStrongCandidate(st, id)
                && st.failCount < 18) {
            job.stage = "fallback latar pencarian katalog";
            st.stage = job.stage;
            catalogSearchAlbums(id, st, cancelled,
                    PRI_BACKGROUND, job.seq, 0L);
        }
        if (!job.cancelled && !hasCompleteCandidate(st, id)
                && st.failCount < 18) {
            job.stage = "fallback latar storefront tambahan";
            st.stage = job.stage;
            String gl = "";
            try { gl = ContentLocale.gl(); }
            catch (Throwable ignored) {}
            LinkedHashSet<String> extra = new LinkedHashSet<>(
                    Arrays.asList("JP", "KR", gl));
            extra.addAll(scriptCountries(album + " " + title
                    + " " + id.artist));
            extra.remove("ID"); extra.remove("US");
            extra.remove("GB"); extra.remove("");
            final String term = albumKnown
                    ? cleanTerm(album) + " " + artistFirst
                    : cleanTerm(title) + " " + artistFirst;
            List<SearchTask> tasks = new ArrayList<>();
            for (String countryBox : extra) {
                final String country = countryBox;
                tasks.add(part -> {
                    if (job.cancelled
                            || hasCompleteCandidate(st, id)) {
                        return;
                    }
                    if (albumKnown) {
                        searchAlbums(term, country, id, part);
                    } else {
                        searchSongs(term, country, id, part);
                    }
                });
            }
            runSearchBatches(st, tasks, 3,
                    () -> hasCompleteCandidate(st, id),
                    PRI_BACKGROUND, job.seq, 0L, cancelled);
        }
        if (!job.cancelled && !hasCompleteCandidate(st, id)
                && st.failCount < 18) {
            job.stage = "fallback latar varian judul";
            st.stage = job.stage;
            LinkedHashSet<String> countries =
                    new LinkedHashSet<>(Arrays.asList("ID", "US"));
            countries.addAll(scriptCountries(album + " " + title
                    + " " + id.artist));
            List<String> variants = titleSearchVariants(
                    albumKnown ? album : title);
            List<SearchTask> tasks = new ArrayList<>();
            int tried = 0;
            for (String variantBox : variants) {
                if (tried++ >= 4) break;
                final String variant = variantBox;
                for (String countryBox : countries) {
                    final String country = countryBox;
                    if (albumKnown) {
                        tasks.add(part -> {
                            if (!job.cancelled
                                    && !hasCompleteCandidate(
                                            st, id)) {
                                searchAlbums(
                                        variant + " " + artistFirst,
                                        country, id, part);
                            }
                        });
                    }
                    if (titleKnown) {
                        tasks.add(part -> {
                            if (!job.cancelled
                                    && !hasCompleteCandidate(
                                            st, id)) {
                                searchSongs(
                                        variant + " " + artistFirst,
                                        country, id, part);
                            }
                        });
                    }
                }
            }
            runSearchBatches(st, tasks, 3,
                    () -> hasCompleteCandidate(st, id)
                            || st.failCount >= 3,
                    PRI_BACKGROUND, job.seq, 0L, cancelled);
        }
        if (!job.cancelled && !hasCompleteCandidate(st, id)
                && st.failCount < 18) {
            job.stage = "fallback latar diskografi artis";
            st.stage = job.stage;
            artistLookupAlbums(id, st, cancelled);
        }
        if (!job.cancelled && !hasCompleteCandidate(st, id)
                && st.failCount < 18) {
            job.stage = "fallback latar semua storefront";
            st.stage = job.stage;
            LinkedHashSet<String> countries =
                    new LinkedHashSet<>(scriptCountries(
                            album + " " + title + " "
                                    + id.artist));
            try {
                String gl = ContentLocale.gl();
                if (gl != null && gl.length() == 2) {
                    countries.add(gl.toUpperCase(Locale.ROOT));
                }
            } catch (Throwable ignored) {}
            countries.addAll(Arrays.asList(ALL_STOREFRONTS));
            countries.remove("ID");
            countries.remove("US");
            countries.remove("GB");
            final String albumTerm = albumKnown
                    ? cleanTerm(album) + " " + artistFirst : "";
            final String albumOnly = albumKnown
                    ? cleanTerm(album) : "";
            final String songTerm = titleKnown
                    ? cleanTerm(title) + " " + artistFirst : "";
            List<String> orderedCountries =
                    new ArrayList<>(countries);
            List<Future<SearchState>> pending = new ArrayList<>();
            int submitted = 0;
            while ((submitted < orderedCountries.size()
                            || !pending.isEmpty())
                    && !job.cancelled
                    && !hasCompleteCandidate(st, id)
                    && st.failCount < 18) {
                while (pending.size() < 3
                        && submitted < orderedCountries.size()
                        && !job.cancelled) {
                    final String country =
                            orderedCountries.get(submitted++);
                    pending.add(submitPriority(
                            SEARCH_IO, PRI_BACKGROUND, job.seq,
                            (Callable<SearchState>) () -> {
                        SearchState part = st.part();
                        if (!job.cancelled && albumKnown
                                && !hasCompleteCandidate(st, id)) {
                            searchAlbums(albumTerm,
                                    country, id, part);
                        }
                        if (!job.cancelled
                                && !hasCompleteCandidate(part, id)
                                && !hasCompleteCandidate(st, id)
                                && titleKnown) {
                            searchSongs(songTerm,
                                    country, id, part);
                        }
                        if (!job.cancelled
                                && !part.hasCandidates()
                                && albumKnown
                                && !albumOnly.equals(albumTerm)) {
                            searchAlbums(albumOnly,
                                    country, id, part);
                        }
                        mergeSearch(st, part);
                        return part;
                    }));
                }
                if (pending.isEmpty()) break;
                boolean progressed = false;
                for (int i = pending.size() - 1; i >= 0; i--) {
                    Future<SearchState> f = pending.get(i);
                    if (f.isDone()) {
                        pending.remove(i);
                        progressed = true;
                        try { f.get(); }
                        catch (Throwable t) {
                            synchronized (st) {
                                st.failCount++;
                            }
                        }
                    }
                }
                if (!progressed) {
                    try { Thread.sleep(40); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        synchronized (st) { st.failCount++; }
                        break;
                    }
                }
            }
            for (Future<SearchState> f : pending) {
                f.cancel(false);
            }
        }
    }

    private static String verifiedText(Candidate cand,
                                       JSONObject attrs) {
        return attrs.optString("name") + " | "
                + attrs.optString("artistName")
                + " | tipe=" + typeName(cand.type)
                + " tahun="
                + releaseYear(attrs.optString("releaseDate"))
                + " jumlahLagu=" + attrs.optInt("trackCount")
                + " id=" + cand.id
                + " skor=" + cand.score
                + " skorJudul=" + cand.titleScore;
    }

    /** Beta v1.29.22: kembaran yang lebih persis boleh
     *  dicoba sesudah kembaran terverifikasi kosong.
     *  Coco 2018 Various Artists editorial kosong tidak
     *  boleh menutup Coco 2017 kredit komposer yang
     *  editorialnya ada. Syarat ketat: judul, tipe,
     *  edisi, jumlah lagu sama persis, lagu diketahui
     *  untuk bukti katalog, dan kandidat berikutnya
     *  strictly lebih dekat (tahun persis sedangkan
     *  yang terverifikasi tidak, atau artis cocok
     *  sedangkan yang terverifikasi provisional).
     *  Kandidat yang lebih jauh tidak pernah jadi
     *  pengganti (Animal artis lain tetap berhenti). */
    private static boolean closerTwin(Candidate verified,
                                      Candidate cand,
                                      ReleaseIdentity id) {
        if (verified == null || cand == null
                || verified.id == cand.id) return false;
        if (id.title.isEmpty() || id.trackCount <= 1) {
            return false;
        }
        if (verified.trackCount != id.trackCount
                || cand.trackCount != id.trackCount) {
            return false;
        }
        if (verified.type != cand.type
                || verified.titleScore < 90
                || cand.titleScore < 90) return false;
        if (!editionsEqual(editionMarkers(verified.name),
                editionMarkers(cand.name))) {
            return false;
        }
        if (id.explicitState >= 0
                && cand.explicitState != id.explicitState) {
            return false;
        }
        boolean yearCloser = id.year > 0
                && cand.year == id.year
                && verified.year != id.year;
        boolean artistCloser =
                artistScoreRelease(cand.artist, cand.name, id)
                        >= 70
                        && artistScoreRelease(verified.artist,
                                verified.name, id) < 70;
        return (yearCloser || artistCloser)
                && (oursVarious(id)
                        || hasSoundtrackDescriptorCanon(
                                canonTitle(id.album))
                        || artistCloser);
    }

    // ---- cek katalog per storefront (cover + barcode) ----
    //
    // Beta v1.29.26 akar lambat Frozen 2 Deluxe (46 lagu)
    // masih "sedang dicari": (1) cover bergerak dan
    // barcode membuka album yang sama bersamaan tetapi
    // masing-masing mengulang panggilan katalog yang
    // PERSIS sama (kandidat x storefront, include=tracks
    // 46 lagu) berurutan sampai ~14 storefront per
    // kandidat; (2) storefront dicek satu-satu, jadi
    // editorial/UPC kosong di US berarti 13 RTT lagi
    // sebelum selesai, dan kandidat kembaran berikutnya
    // mengulang semuanya. Sekarang: respons katalog
    // album yang sama didedup in-flight + di-cache 10
    // menit (hanya HTTP 200; 429/404/token tidak pernah
    // di-cache, aturan kunci negatif tidak berubah),
    // dan storefront dicek bertahap paralel terbatas 3
    // (storefront pertama sendiri supaya hit US yang
    // umum tetap 1 panggilan, lalu batch 3; konkurensi
    // 6 pernah memicu 429). Hasil batch diproses dalam
    // urutan storefront asal: diagnostik, gerbang
    // catalogRejectReason tiap storefront, berhenti
    // pada editorial/UPC terverifikasi pertama, batas
    // 36 panggilan, refresh token sekali, dan klasifikasi
    // definitif/parsial/transient sama persis seperti
    // jalur berurutan. Identitas exact-release tidak
    // dilonggarkan: respons yang dibagi tetap dinilai
    // ulang catalogRejectReason oleh tiap pemanggil
    // dengan identitasnya sendiri.
    private static final class CatalogSession {
        String tok;
        boolean tokenRefreshed = false;
        int calls = 0;
        CatalogSession(String tok) { this.tok = tok; }
    }

    private static final class CatalogWalk {
        boolean found = false;
        boolean successData = false;
        boolean notFound = false;
        boolean unknownStore = false;
        boolean transientFail = false;
        boolean tokenFail = false;
        boolean capHit = false;
        List<String> videos = Collections.emptyList();
        String upc = "";
        JSONObject attrs = null;
    }

    private static final class CatalogFlight {
        final CountDownLatch done = new CountDownLatch(1);
        volatile Http result;
    }

    private static final Map<String, CatalogFlight>
            CATALOG_INFLIGHT = new HashMap<>();
    private static final Map<String, Http> CATALOG_CACHE =
            new LinkedHashMap<String, Http>(16, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, Http> e) {
                    return size() > 24;
                }
            };
    private static final Map<String, Long> CATALOG_CACHE_AT =
            new HashMap<>();

    /** Satu panggilan katalog album per storefront x
     *  kandidat, dibagi cover+barcode+validasi ulang
     *  yang bersamaan. Penunggu menerima respons yang
     *  sama (termasuk 429/token-ditolak; pemanggil tetap
     *  menjalankan logika refresh/klasifikasinya). */
    private static Http fetchCatalogAlbum(String store,
                                          long candId,
                                          String tok) {
        String key = store + "|" + candId;
        synchronized (CATALOG_CACHE) {
            Http hit = CATALOG_CACHE.get(key);
            Long at = CATALOG_CACHE_AT.get(key);
            if (hit != null && at != null
                    && System.currentTimeMillis() - at
                            < 10L * 60 * 1000) {
                return hit;
            }
            if (hit != null) {
                CATALOG_CACHE.remove(key);
                CATALOG_CACHE_AT.remove(key);
            }
        }
        CatalogFlight flight;
        boolean owner;
        synchronized (CATALOG_INFLIGHT) {
            flight = CATALOG_INFLIGHT.get(key);
            if (flight == null) {
                flight = new CatalogFlight();
                CATALOG_INFLIGHT.put(key, flight);
                owner = true;
            } else {
                owner = false;
            }
        }
        String url = "https://amp-api.music.apple.com/v1/catalog/"
                + store + "/albums/" + candId
                + "?extend=editorialVideo&include=tracks";
        if (currentPriority() >= PRI_BACKGROUND
                && System.currentTimeMillis()
                        < catalog429Until) {
            return new Http(429, "");
        }
        if (!owner) {
            boolean finished = false;
            try {
                finished = flight.done.await(
                        120, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (finished && flight.result != null) {
                return flight.result;
            }
            // Pemilik macet/gagal total: ambil sendiri
            // daripada menggantung selamanya.
            return getHttpCatalog(url, tok);
        }
        try {
            Http h = getHttpCatalog(url, tok);
            if (h.code == 429) {
                catalog429Until =
                        System.currentTimeMillis() + 30000L;
            }
            if (h.code == 200 && !staleWork()) {
                synchronized (CATALOG_CACHE) {
                    CATALOG_CACHE.put(key, h);
                    CATALOG_CACHE_AT.put(key,
                            System.currentTimeMillis());
                }
            }
            flight.result = h;
            return h;
        } catch (Throwable t) {
            flight.result = new Http(0, "");
            return flight.result;
        } finally {
            synchronized (CATALOG_INFLIGHT) {
                if (CATALOG_INFLIGHT.get(key) == flight) {
                    CATALOG_INFLIGHT.remove(key);
                }
            }
            flight.done.countDown();
        }
    }

    /** Urutan storefront katalog: US/ID inti, skrip/bahasa
     *  judul, locale konten, lalu pasar besar lain.
     *  Editorial/UPC bisa hanya ada di storefront
     *  tambahan, jadi semua tetap dicek sebelum
     *  definitif kosong. */
    private static String[] catalogStores(ReleaseIdentity id) {
        LinkedHashSet<String> storeSet = new LinkedHashSet<>(
                Arrays.asList("us", "id"));
        for (String sc : scriptCountries(id.album + " "
                + id.title + " " + id.artist)) {
            storeSet.add(sc.toLowerCase(Locale.ROOT));
        }
        try {
            String gl = ContentLocale.gl();
            if (gl != null && gl.length() == 2) {
                storeSet.add(gl.toLowerCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        storeSet.addAll(Arrays.asList(
                "gb", "jp", "kr", "tw", "hk", "sg", "au",
                "ca", "de", "fr", "br", "mx"));
        return storeSet.toArray(new String[0]);
    }

    private static final class CatalogPending {
        final String store;
        final Future<Http> future;
        final String tok;
        CatalogPending(String store, Future<Http> future,
                       String tok) {
            this.store = store;
            this.future = future;
            this.tok = tok;
        }
    }

    /** Beta v1.29.27: storefront katalog di-hedge.
     *  Storefront pertama jalan; bila 1,5 detik belum
     *  selesai storefront berikut ikut jalan, maksimal
     *  3 bersamaan. Hasil diproses urutan selesai dan
     *  editorial/UPC terverifikasi pertama langsung
     *  dipakai. Storefront US yang macet tidak lagi
     *  menahan ID/GB. Batas 36 panggilan sesi, refresh
     *  token sekali, klasifikasi kosong/parsial/token
     *  sama seperti sebelumnya. */
    private static boolean catalogCacheFresh(String store,
                                             long candId) {
        String key = store + "|" + candId;
        synchronized (CATALOG_CACHE) {
            Http hit = CATALOG_CACHE.get(key);
            Long at = CATALOG_CACHE_AT.get(key);
            return hit != null && at != null
                    && System.currentTimeMillis() - at
                            < 10L * 60 * 1000;
        }
    }

    private static void rememberStorefront(
            long candId, String store) {
        if (staleWork() || candId <= 0 || store == null
                || store.isEmpty() || appCtx == null) {
            return;
        }
        try {
            prefs(appCtx).edit().putString(
                    "storeForCand1:" + candId, store).apply();
        } catch (Throwable ignored) {}
    }

    private static String rememberedStorefront(
            long candId) {
        if (candId <= 0 || appCtx == null) return "";
        try {
            String store = prefs(appCtx).getString(
                    "storeForCand1:" + candId, "");
            return store == null ? "" : store;
        } catch (Throwable t) {
            return "";
        }
    }

    private static CatalogWalk walkCatalog(
            ReleaseIdentity id, Candidate cand,
            boolean wantEditorial, CatalogSession session,
            Diag diag) {
        CatalogWalk w = new CatalogWalk();
        String[] baseStores = catalogStores(id);
        String remembered = rememberedStorefront(cand.id);
        String[] stores = baseStores;
        if (!remembered.isEmpty()) {
            LinkedHashSet<String> ordered =
                    new LinkedHashSet<>();
            ordered.add(remembered);
            ordered.addAll(Arrays.asList(baseStores));
            stores = ordered.toArray(new String[0]);
        }
        List<CatalogPending> pending = new ArrayList<>();
        int idx = 0;
        long lastLaunch = 0L;
        // Beta v1.29.31: penolakan identitas katalog yang
        // deterministik tidak diulang ke semua storefront.
        // Storefront prioritas (US/ID + skrip/bahasa judul
        // + locale konten, urutan catalogStores) adalah
        // yang identitas lokalnya bisa beda; bila semuanya
        // menolak kandidat ini dengan tanda tangan atribut
        // yang sama persis (nama/artis/jumlah lagu/tanggal/
        // rating + alasan sama) dan belum ada storefront
        // yang terverifikasi, storefront generik berikutnya
        // akan menolak dengan alasan yang sama — berhenti,
        // jangan bakar ~12 RTT lagi (pola HSM 6 dtk).
        // Bila tanda tangan beda antar storefront prioritas
        // (nama lokal) atau ada yang terverifikasi kosong
        // (editorial/UPC masih dicari), jalan terus seperti
        // sebelumnya; klasifikasi notFound tidak berubah
        // dan negatif definitif tidak ditulis dari sini.
        LinkedHashSet<String> priorityStores =
                new LinkedHashSet<>(Arrays.asList("us", "id"));
        for (String sc : scriptCountries(id.album + " "
                + id.title + " " + id.artist)) {
            priorityStores.add(sc.toLowerCase(Locale.ROOT));
        }
        try {
            String gl = ContentLocale.gl();
            if (gl != null && gl.length() == 2) {
                priorityStores.add(
                        gl.toLowerCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        Set<String> priorityRejected = new HashSet<>();
        Set<String> prioritySignatures = new HashSet<>();
        Map<String, Integer> rejectSignatures =
                new HashMap<>();
        while (idx < stores.length || !pending.isEmpty()) {
            boolean launch = false;
            // Beta v1.29.30: US+ID diluncurkan bersamaan
            // dan respons yang sudah di cache katalog
            // tidak kena jarak peluncuran sama sekali.
            // Beta v1.29.31: hedge berikutnya 400ms
            // (maksimal 3 bersamaan tetap, batas sesi 36
            // tetap), supaya storefront ketiga tidak
            // menunggu storefront lambat terlalu lama.
            if (idx < stores.length && session.calls < 36
                    && pending.size() < 3
                    && (pending.isEmpty() || idx < 2
                            || catalogCacheFresh(stores[idx],
                                    cand.id)
                            || System.currentTimeMillis()
                                    - lastLaunch >= 400L)) {
                launch = true;
            }
            if (launch) {
                final String store = stores[idx++];
                final String tokAtLaunch = session.tok;
                session.calls++;
                lastLaunch = System.currentTimeMillis();
                diag.setStage("cek katalog " + store
                        + " kandidat id=" + cand.id);
                pending.add(new CatalogPending(store,
                        submitPriority(CATALOG_IO,
                                currentPriority(),
                                currentWorkSeq(),
                                (Callable<Http>) () ->
                                        fetchCatalogAlbum(store,
                                                cand.id,
                                                tokAtLaunch)),
                        tokAtLaunch));
                continue;
            }
            if (pending.isEmpty()) {
                if (idx < stores.length) {
                    diag.catalogAdd(stores[idx]
                            + ":batas-katalog");
                    w.capHit = true;
                }
                return w;
            }
            boolean progressed = false;
            for (int i = pending.size() - 1; i >= 0; i--) {
                CatalogPending p = pending.get(i);
                if (!p.future.isDone()) continue;
                pending.remove(i);
                progressed = true;
                Http h;
                try {
                    h = p.future.get();
                } catch (Throwable t) {
                    if (t instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    h = new Http(0, "");
                }
                String store = p.store;
                if (diag.catalogMs < 0) {
                    diag.catalogMs = diag.elapsedMs();
                }
                diag.setStage("cek katalog " + store
                        + " kandidat id=" + cand.id);
                if (h.code == 401 || h.code == 403) {
                    if (!p.tok.equals(session.tok)) {
                        // Diluncurkan token lama sebelum
                        // refresh: ulangi storefront ini
                        // token segar, bukan token gagal.
                        if (session.calls >= 36) {
                            w.capHit = true;
                            return w;
                        }
                        final String fresh = session.tok;
                        session.calls++;
                        lastLaunch = System.currentTimeMillis();
                        pending.add(new CatalogPending(store,
                                submitPriority(CATALOG_IO,
                                        currentPriority(),
                                        currentWorkSeq(),
                                        (Callable<Http>) () ->
                                                fetchCatalogAlbum(
                                                        store,
                                                        cand.id,
                                                        fresh)),
                                fresh));
                        continue;
                    }
                    if (!session.tokenRefreshed) {
                        diag.catalogAdd(store + ":" + h.code
                                + "-token-ditolak,refresh");
                        session.tokenRefreshed = true;
                        diag.setStage(
                                "refresh token katalog");
                        String fresh = refreshTokenAfterReject(
                                session.tok, diag);
                        if (fresh.isEmpty()) {
                            w.tokenFail = true;
                            return w;
                        }
                        session.tok = fresh;
                        if (session.calls >= 36) {
                            w.capHit = true;
                            return w;
                        }
                        session.calls++;
                        lastLaunch = System.currentTimeMillis();
                        pending.add(new CatalogPending(store,
                                submitPriority(CATALOG_IO,
                                        currentPriority(),
                                        currentWorkSeq(),
                                        (Callable<Http>) () ->
                                                fetchCatalogAlbum(
                                                        store,
                                                        cand.id,
                                                        fresh)),
                                fresh));
                        continue;
                    }
                    diag.catalogAdd(store + ":" + h.code
                            + "-token-ditolak");
                    invalidateToken(session.tok);
                    w.tokenFail = true;
                    return w;
                }
                diag.catalogAdd(store + ":" + h.code);
                if (h.code == 429) {
                    w.unknownStore = true;
                    w.transientFail = true;
                    continue;
                }
                if (h.code == 200) {
                    try {
                        JSONArray data = new JSONObject(h.body)
                                .optJSONArray("data");
                        if (data == null || data.length() == 0) {
                            diag.catalogAdd(store + ":data-kosong");
                            w.notFound = true;
                            continue;
                        }
                        JSONObject albumObj =
                                data.optJSONObject(0);
                        JSONObject attrs = albumObj == null ? null
                                : albumObj.optJSONObject(
                                        "attributes");
                        String catalogReject = catalogRejectReason(
                                albumObj, attrs, id);
                        if (!catalogReject.isEmpty()) {
                            diag.catalogAdd(store
                                    + ":identitas-ditolak(id="
                                    + cand.id + " " + cand.name
                                    + ",alasan=" + catalogReject
                                    + ")");
                            w.notFound = true;
                            if (!w.successData && attrs != null
                                    && priorityStores.contains(
                                            store)) {
                                priorityRejected.add(store);
                                String signature =
                                        catalogReject + "|"
                                        + attrs.optString("name")
                                        + "|" + attrs.optString(
                                                "artistName")
                                        + "|" + attrs.optInt(
                                                "trackCount")
                                        + "|" + attrs.optString(
                                                "releaseDate")
                                        + "|" + attrs.optString(
                                                "contentRating")
                                        + "|" + attrs.optBoolean(
                                                "isSingle");
                                Integer seen =
                                        rejectSignatures.get(
                                                signature);
                                int count = seen == null
                                        ? 1 : seen + 1;
                                rejectSignatures.put(
                                        signature, count);
                                prioritySignatures.add(signature);
                                if (count >= 2
                                        && prioritySignatures
                                                .size() == 1
                                        && priorityRejected
                                                .containsAll(
                                                        priorityStores)) {
                                    diag.catalogAdd(store
                                            + ":identitas-ditolak"
                                            + "-deterministik,"
                                            + "berhenti-storefront"
                                            + "-generik");
                                    for (CatalogPending other
                                            : pending) {
                                        other.future
                                                .cancel(false);
                                    }
                                    return w;
                                }
                            }
                            continue;
                        }
                        w.successData = true;
                        cand.verified = true;
                        persistCandidate(id, cand, true);
                        rememberRegistry(id, cand, attrs,
                                store);
                        rememberStorefront(cand.id, store);
                        diag.verified = verifiedText(cand, attrs)
                                + " storefront=" + store;
                        List<String> videos = editorialUrls(attrs);
                        diag.editorial = videos.isEmpty()
                                ? "kosong (" + store + ")"
                                : wantEditorial
                                        ? "ada (" + store + ", "
                                                + videos.size()
                                                + " URL)"
                                        : "ada (" + store + ")";
                        String upc = normalizeUpc(
                                attrs.optString("upc"));
                        // UPC dari respons terverifikasi ini
                        // dibagi ke barcode seketika, walau
                        // yang meminta cover bergerak.
                        if (!upc.isEmpty()) {
                            storeVerifiedInfo(id, cand,
                                    attrs, upc);
                        }
                        diag.upc = upc.isEmpty()
                                ? "kosong (" + store + ")"
                                : "ada (" + store + ", "
                                        + upc + ")";
                        if (wantEditorial
                                ? !videos.isEmpty()
                                : !upc.isEmpty()) {
                            w.found = true;
                            w.videos = videos;
                            w.upc = upc;
                            w.attrs = attrs;
                            for (CatalogPending other : pending) {
                                other.future.cancel(false);
                            }
                            return w;
                        }
                    } catch (Throwable t) {
                        w.unknownStore = true;
                        w.transientFail = true;
                    }
                } else if (h.code == 404) {
                    w.notFound = true;
                } else {
                    w.unknownStore = true;
                    w.transientFail = true;
                }
            }
            if (!progressed) {
                try { Thread.sleep(20); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    w.unknownStore = true;
                    w.transientFail = true;
                    return w;
                }
            }
        }
        return w;
    }

    private static MotionResult fetchMotion(ReleaseIdentity id) {
        Diag diag = new Diag();
        diag.source = "lookup katalog baru (belum ada file lokal)";
        MotionResult r = fetchMotionInner(id, diag, MODE_FULL);
        r.diag = diag;
        return r;
    }

    private static MotionResult fetchMotion(
            ReleaseIdentity id, int mode, Diag diag) {
        MotionResult r = fetchMotionInner(id, diag, mode);
        r.diag = diag;
        return r;
    }

    private static MotionResult fetchMotionInner(
            ReleaseIdentity id, Diag diag, int mode) {
        diag.setStage(mode == MODE_FAST
                ? "jalur cepat kandidat"
                : "fallback latar kandidat");
        SearchState st = collectCandidates(id, diag, mode);
        boolean titleKnown = !id.title.isEmpty();
        if (!st.hasCandidates()) {
            diag.token = "belum diminta (tidak ada kandidat)";
            return new MotionResult(
                    st.incomplete || st.failCount > 0
                            ? ST_TRANSIENT : ST_NO_MATCH, "");
        }

        List<Candidate> ordered = st.candidateList();
        // Stable sort: equal scores keep first-seen (query) order.
        Collections.sort(ordered,
                (x, y) -> Integer.compare(y.score, x.score));
        // Near-tie window, used only for the ambiguous-type guard
        // below. Catalog verification itself walks the ordered
        // candidates: a wrong version that merely scores higher
        // (exact title, wrong year/track artist) is rejected by
        // catalogMatches and must not block the exact release
        // behind it, while a verified release with no motion
        // stops the walk before any different version.
        int bestTitle = 0;
        for (Candidate cand : ordered)
            bestTitle = Math.max(bestTitle, cand.titleScore);
        List<Candidate> tier = new ArrayList<>();
        for (Candidate cand : ordered) {
            // Selisih skor artis provisional tidak boleh
            // mengalahkan penjaga ambiguitas tipe (mega).
            if (cand.titleScore >= bestTitle) tier.add(cand);
        }
        boolean untried = ordered.size() > MAX_EDITORIAL_TRIES;
        if (untried) {
            ordered = ordered.subList(0, MAX_EDITORIAL_TRIES);
        }
        if (id.type == TYPE_UNKNOWN && titleKnown) {
            // Tipe tidak tertulis (pemutar) bisa berarti
            // Single, EP, atau Album setitle sama yang sama-
            // sama memuat lagu itu. Bila tier terbaik berisi
            // lebih dari satu tipe, jangan menebak: cover
            // diam lebih benar daripada cover tipe lain.
            // Satu tipe saja (mis. EP BABYMONS7ER) lolos dan
            // tetap wajib bukti lagu+artis di katalog.
            Set<Integer> types = new HashSet<>();
            for (Candidate cand : tier) types.add(cand.type);
            if (types.size() > 1) {
                diag.token = "belum diminta (tipe ambigu)";
                diag.extra = "tipe kandidat ambigu, tidak ditebak";
                return new MotionResult(
                        st.incomplete || st.failCount > 0
                                ? ST_TRANSIENT : ST_NO_MATCH,
                        "");
            }
        }

        diag.setStage("menunggu token katalog");
        String tok = appleToken(false, diag);
        if (!tok.isEmpty() && diag.tokenMs < 0) {
            diag.tokenMs = diag.elapsedMs();
        }
        if (tok.isEmpty()) {
            return new MotionResult(ST_TOKEN_FAIL, "");
        }

        // Kegagalan query pencarian redundan tidak boleh
        // membatalkan verifikasi katalog yang sudah
        // selesai; kandidat tetap wajib catalogMatches.
        boolean transientFail = false;
        CatalogSession session = new CatalogSession(tok);
        String verifiedKey = null;
        Candidate verifiedCand = null;
        boolean verifiedNoMotion = false;
        boolean verifiedComplete = false;
        boolean verifiedUnknown = false;
        for (Candidate cand : ordered) {
            if (verifiedKey != null
                    && !verifiedKey.equals(identityKey(cand, id))
                    && !closerTwin(verifiedCand, cand, id)) {
                // Exact release verified, no motion artwork:
                // never substitute another version's cover,
                // kecuali kembaran yang strictly lebih
                // persis (tahun/artis) di atas.
                break;
            }
            if (verifiedKey != null
                    && !verifiedKey.equals(identityKey(cand, id))) {
                diag.extra = (diag.extra.isEmpty() ? ""
                        : diag.extra + "; ")
                        + "kembaran terverifikasi kosong"
                        + " dilanjutkan ke kembaran lebih"
                        + " persis id=" + cand.id
                        + " tahun=" + cand.year;
                verifiedKey = null;
                verifiedCand = null;
                verifiedNoMotion = false;
                verifiedComplete = false;
                verifiedUnknown = false;
            }
            // Beta v1.29.26: storefront kandidat ini dicek
            // bertahap paralel + didedup dengan barcode
            // (walkCatalog); klasifikasi di bawah sama.
            CatalogWalk w = walkCatalog(id, cand, true,
                    session, diag);
            if (w.capHit) {
                return new MotionResult(
                        verifiedNoMotion || w.successData
                                ? ST_VERIFIED_PARTIAL
                                : ST_TRANSIENT, "");
            }
            if (w.tokenFail) {
                return new MotionResult(
                        verifiedNoMotion || w.successData
                                ? ST_VERIFIED_PARTIAL
                                : ST_TOKEN_FAIL, "");
            }
            if (w.found) {
                MotionResult found = new MotionResult(
                        ST_FOUND, w.videos);
                found.verifiedId = cand.id;
                found.verifiedName = cand.name;
                found.verifiedArtist = cand.artist;
                return found;
            }
            if (w.transientFail) transientFail = true;
            if (w.successData) {
                if (verifiedKey == null && diag.extra.isEmpty()) {
                    diag.extra = "kandidat persis terverifikasi"
                            + " editorial kosong: "
                            + candidateText(cand)
                            + " (artis cocok/bukti lagu katalog;"
                            + " artis lain tidak dicoba sebagai"
                            + " pengganti)";
                }
                verifiedKey = identityKey(cand, id);
                verifiedCand = cand;
                verifiedNoMotion = true;
                // Kembaran segrup yang storefront-nya belum
                // menjawab membatalkan definitif kembaran
                // pertama yang lengkap: editorial bisa ada
                // di storefront yang belum menjawab itu.
                if (w.unknownStore) verifiedUnknown = true;
                else verifiedComplete = true;
            }
            if (!w.successData && !w.notFound) {
                transientFail = true;
            }
        }

        if (!st.incomplete && verifiedComplete
                && !verifiedUnknown && !untried
                && st.failCount == 0) {
            if (diag.extra.isEmpty()) {
                diag.extra = "kandidat persis terverifikasi"
                        + " editorial kosong di semua"
                        + " storefront yang menjawab";
            }
            diag.extra += "; negatif pendek 12 jam"
                    + " (bukan kunci 3 hari), sesudah itu"
                    + " lookup diulang";
            return new MotionResult(ST_DEFINITIVE, "");
        }
        // v1.27.3: pencarian tidak lengkap (ada query
        // gagal/429) tidak boleh jadi kunci definitif
        // 3 hari / no-match 2 jam; turunkan ke parsial/
        // sementara supaya buka berikutnya mencoba lagi.
        if (verifiedNoMotion) {
            return new MotionResult(ST_VERIFIED_PARTIAL, "");
        }
        if (transientFail) return new MotionResult(ST_TRANSIENT, "");
        if (untried) return new MotionResult(ST_SHORT, "");
        // Semua kandidat ditolak katalog / 404 di semua
        // storefront: itu BUKAN bukti rilisan persis tidak
        // punya motion (identitas/metadata bisa saja yang
        // meleset), jadi jangan dikunci berhari-hari.
        return new MotionResult(
                st.incomplete || st.failCount > 0
                        ? ST_TRANSIENT : ST_NO_MATCH,
                "");
    }

    private static final class InfoResult {
        final int status;
        final ReleaseInfo info;
        Diag diag;
        long verifiedId = 0;
        String verifiedName = "";
        String verifiedArtist = "";
        InfoResult(int status, ReleaseInfo info) {
            this.status = status;
            this.info = info;
        }
    }

    /**
     * Barcode/keterangan hanya dari rilisan katalog yang
     * terverifikasi persis sama, dengan penjaga yang sama
     * seperti fetchMotion: kandidat berurutan skor, tipe
     * ambigu tanpa meta tidak ditebak, dan sesudah satu
     * identitas terverifikasi tidak ada versi lain yang
     * dicoba sebagai pengganti. Kembaran seidentitas
     * (explicit/clean/regional) boleh melengkapi UPC yang
     * kosong di kembaran pertama; UPC tidak sah diperlakukan
     * seperti kosong.
     */
    private static InfoResult fetchReleaseInfo(ReleaseIdentity id) {
        Diag diag = new Diag();
        diag.source = "lookup katalog baru (belum ada cache UPC)";
        InfoResult r = fetchReleaseInfoInner(id, diag, MODE_FULL);
        r.diag = diag;
        return r;
    }

    private static InfoResult fetchReleaseInfo(
            ReleaseIdentity id, int mode, Diag diag) {
        InfoResult r = fetchReleaseInfoInner(id, diag, mode);
        r.diag = diag;
        return r;
    }

    private static InfoResult fetchReleaseInfoInner(
            ReleaseIdentity id, Diag diag, int mode) {
        diag.setStage(mode == MODE_FAST
                ? "jalur cepat kandidat"
                : "fallback latar kandidat");
        SearchState st = collectCandidates(id, diag, mode);
        // Verifikasi bersama cover bisa sudah mengisi UPC
        // selagi kandidat dicari.
        if (appCtx != null) {
            INFO_CACHE_SOURCE.remove();
            ReleaseInfo shared = readInfoCacheForIdentity(
                    appCtx,
                    infoCacheKey(id, id.explicitState), id);
            if (shared != null) {
                diag.upc = "ada (cache bersama, "
                        + shared.upc + ")";
                diag.source = "UPC dari verifikasi katalog"
                        + " bersama cover bergerak";
                diag.shownMs = diag.elapsedMs();
                return new InfoResult(ST_FOUND, shared);
            }
        }
        if (!st.hasCandidates()) {
            diag.token = "belum diminta (tidak ada kandidat)";
            return new InfoResult(
                    st.incomplete || st.failCount > 0
                            ? ST_TRANSIENT : ST_NO_MATCH,
                    null);
        }
        List<Candidate> ordered = st.candidateList();
        Collections.sort(ordered,
                (x, y) -> Integer.compare(y.score, x.score));
        int bestTitle = 0;
        for (Candidate cand : ordered) {
            bestTitle = Math.max(bestTitle, cand.titleScore);
        }
        List<Candidate> tier = new ArrayList<>();
        for (Candidate cand : ordered) {
            if (cand.titleScore >= bestTitle) tier.add(cand);
        }
        if (ordered.size() > MAX_EDITORIAL_TRIES) {
            ordered = ordered.subList(0, MAX_EDITORIAL_TRIES);
        }
        if (id.type == TYPE_UNKNOWN && !id.title.isEmpty()) {
            Set<Integer> types = new HashSet<>();
            for (Candidate cand : tier) types.add(cand.type);
            if (types.size() > 1) {
                diag.token = "belum diminta (tipe ambigu)";
                diag.extra = "tipe kandidat ambigu, tidak ditebak";
                return new InfoResult(
                        st.incomplete || st.failCount > 0
                                ? ST_TRANSIENT : ST_NO_MATCH,
                        null);
            }
        }
        diag.setStage("menunggu token katalog");
        String tok = appleToken(false, diag);
        if (!tok.isEmpty() && diag.tokenMs < 0) {
            diag.tokenMs = diag.elapsedMs();
        }
        if (tok.isEmpty()) {
            return new InfoResult(ST_TOKEN_FAIL, null);
        }
        // Kegagalan query pencarian redundan tidak membatalkan
        // verifikasi katalog; kandidat tetap wajib
        // catalogMatches. Beta v1.29.26: storefront dicek
        // bertahap paralel + didedup dengan cover bergerak
        // (walkCatalog, rute extend=editorialVideo yang
        // sama); UPC terverifikasi di storefront mana pun
        // langsung dipakai, klasifikasi sama seperti dulu.
        boolean transientFail = false;
        CatalogSession session = new CatalogSession(tok);
        String verifiedKey = null;
        Candidate verifiedCand = null;
        boolean verifiedPartial = false;
        for (Candidate cand : ordered) {
            if (verifiedKey != null
                    && !verifiedKey.equals(identityKey(cand, id))
                    && !closerTwin(verifiedCand, cand, id)) {
                break;
            }
            if (verifiedKey != null
                    && !verifiedKey.equals(identityKey(cand, id))) {
                diag.extra = (diag.extra.isEmpty() ? ""
                        : diag.extra + "; ")
                        + "kembaran terverifikasi UPC kosong"
                        + " dilanjutkan ke kembaran lebih"
                        + " persis id=" + cand.id
                        + " tahun=" + cand.year;
                verifiedKey = null;
                verifiedCand = null;
                verifiedPartial = false;
            }
            CatalogWalk w = walkCatalog(id, cand, false,
                    session, diag);
            if (w.capHit) {
                return new InfoResult(
                        verifiedKey != null || w.successData
                                ? ST_VERIFIED_PARTIAL
                                : ST_TRANSIENT, null);
            }
            if (w.tokenFail) {
                return new InfoResult(
                        verifiedKey != null || w.successData
                                ? ST_VERIFIED_PARTIAL
                                : ST_TOKEN_FAIL, null);
            }
            if (w.found) {
                InfoResult found = new InfoResult(
                        ST_FOUND,
                        new ReleaseInfo(w.upc,
                                w.attrs.optString("copyright")
                                        .trim(),
                                w.attrs.optString("releaseDate")
                                        .trim()));
                found.verifiedId = cand.id;
                found.verifiedName = cand.name;
                found.verifiedArtist = cand.artist;
                return found;
            }
            if (w.transientFail) transientFail = true;
            if (w.successData) {
                verifiedKey = identityKey(cand, id);
                verifiedCand = cand;
                if (w.unknownStore) verifiedPartial = true;
            }
            if (!w.successData && !w.notFound) {
                transientFail = true;
            }
        }
        if (verifiedPartial) {
            return new InfoResult(ST_VERIFIED_PARTIAL, null);
        }
        if (!st.incomplete && verifiedKey != null
                && st.failCount == 0 && !transientFail) {
            // Rilisan persis terverifikasi, UPC kosong di
            // semua storefront yang menjawab: definitif
            // kosong (pemanggil tetap negatif pendek
            // 30 menit, katalog bisa melengkapi UPC).
            // UPC artis/versi lain tidak dicoba.
            if (diag.extra.isEmpty()) {
                diag.extra = "kandidat persis terverifikasi"
                        + " UPC kosong di semua storefront"
                        + " yang menjawab; UPC rilisan lain"
                        + " tidak dipakai";
            }
            return new InfoResult(ST_DEFINITIVE, null);
        }
        return new InfoResult(
                st.incomplete || transientFail
                        || verifiedKey != null
                        ? ST_TRANSIENT : ST_NO_MATCH, null);
    }

    /**
     * Re-validate the catalog object itself before trusting its
     * editorialVideo: iTunes search metadata alone is not proof the
     * collectionId still denotes the same release in this storefront.
     * Name/type/edition/year must pass the same strict identity.
     * When a track title is known, that track must be on the
     * release; in the player (no meta, id.artist is the song
     * artist) its artist must also match, which is what separates
     * Aladdin 2019 (Prince Ali by Will Smith) from Aladdin 1992
     * (Prince Ali by Robin Williams) when both albums carry the
     * same title and both have motion artwork. On the album page
     * (meta known, id.artist is the album artist) the first
     * track's artist may differ, so title presence plus the
     * strict year/type/edition identity is the evidence. An
     * incomplete returned track page is inconclusive, not proof
     * the track is absent.
     */
    /**
     * Bukti judul lagu saja: segmen "(From ...)" adalah
     * keterangan asal soundtrack, bukan bagian judul lagu
     * katalog ("Pink (From Barbie The Album)" vs "Pink").
     * Normalisasi ini tidak dipakai untuk judul rilisan,
     * jadi identitas Album/EP/Single tetap persis.
     */
    private static String trackProofTitle(String title) {
        if (title == null) return "";
        String t = title.replaceAll(
                "(?i)\\s*[\\(\\[]\\s*from\\b[^\\)\\]]*[\\)\\]]",
                " ");
        t = t.replaceAll("(?i)\\s+-\\s+from\\b.+$", " ");
        return t.replaceAll("\\s+", " ").trim();
    }


    /** Beta v1.29.21: see expanded note in
     *  catalogRejectReason. Catalog-stage only. */
    private static boolean expandedCatalog(JSONObject attrs,
                                           ReleaseIdentity id) {
        if (id.title.isEmpty() || id.trackCount <= 1) {
            return false;
        }
        int catalogTracks = attrs.optInt("trackCount");
        if (catalogTracks <= id.trackCount) return false;
        String name = attrs.optString("name");
        String ours = !id.album.isEmpty() ? id.album : id.title;
        if (releaseTitleScore(name, ours) < 90) return false;
        if (repeatedSoundtrackTitle(name, ours)) return false;
        // Beta v1.29.32: bentuk franchise wajib jumlah
        // lagu persis; katalog yang diperluas di tempat
        // bukan bukti untuk jalur franchise.
        if (!franchiseCore(name,
                attrs.optString("artistName"), id)
                .isEmpty()) {
            return false;
        }
        if (!editionsEqual(editionMarkers(name), id.edition)) {
            return false;
        }
        if (id.type == TYPE_UNKNOWN
                || candidateType(name, catalogTracks,
                        attrs.optBoolean("isSingle")) != id.type) {
            return false;
        }
        int catalogYear = releaseYear(
                attrs.optString("releaseDate"));
        if (id.year <= 0 || catalogYear <= 0
                || Math.abs(catalogYear - id.year) > 1) {
            return false;
        }
        int explicit = explicitStateOf(
                attrs.optString("contentRating"));
        if (id.explicitState >= 0 && explicit >= 0
                && explicit != id.explicitState) {
            return false;
        }
        boolean oursVarious =
                isVariousCanon(canonArtist(id.artist));
        return oursVarious
                || artistScoreRelease(
                        attrs.optString("artistName"),
                        attrs.optString("name"), id) >= 70;
    }

    /** Beta v1.29.21: diagnostik menyebut bidang katalog
     *  yang menolak, bukan hanya identitas-ditolak. */
    private static String catalogScoreRejectReason(
            JSONObject attrs, ReleaseIdentity id) {
        String name = attrs.optString("name");
        String ours = !id.album.isEmpty() ? id.album : id.title;
        StringBuilder out = new StringBuilder();
        int ts = releaseTitleScore(name, ours);
        if (ts < 90) out.append("judul-skor=").append(ts);
        int explicit = explicitStateOf(
                attrs.optString("contentRating"));
        if (id.explicitState >= 0 && explicit >= 0
                && explicit != id.explicitState) {
            if (out.length() > 0) out.append(";");
            out.append("rating-beda");
        }
        if (!editionsEqual(editionMarkers(name), id.edition)) {
            if (out.length() > 0) out.append(";");
            out.append("edisi-beda(katalog=")
                    .append(editionMarkers(name))
                    .append(",kita=").append(id.edition)
                    .append(")");
        }
        int catalogTracks = attrs.optInt("trackCount");
        int ct = candidateType(name, catalogTracks,
                attrs.optBoolean("isSingle"));
        if (id.type != TYPE_UNKNOWN && ct != id.type) {
            if (out.length() > 0) out.append(";");
            out.append("tipe-beda(katalog=").append(ct)
                    .append(",kita=").append(id.type).append(")");
        }
        if (id.trackCount > 0 && catalogTracks > 0
                && Math.abs(catalogTracks - id.trackCount) > 1) {
            if (out.length() > 0) out.append(";");
            out.append("jumlah-lagu-beda(katalog=")
                    .append(catalogTracks)
                    .append(",kita=").append(id.trackCount)
                    .append(")");
        }
        int catalogYear = releaseYear(
                attrs.optString("releaseDate"));
        if (id.year > 0 && catalogYear > 0
                && Math.abs(catalogYear - id.year) > 1) {
            if (out.length() > 0) out.append(";");
            out.append("tahun-beda(katalog=")
                    .append(catalogYear)
                    .append(",kita=").append(id.year).append(")");
        }
        if (artistScoreRelease(attrs.optString("artistName"),
                attrs.optString("name"), id) < 70
                && id.title.isEmpty()) {
            if (out.length() > 0) out.append(";");
            out.append("artis-tidak-cocok-tanpa-bukti-lagu");
        }
        if (!franchiseCore(attrs.optString("name"),
                attrs.optString("artistName"), id).isEmpty()
                && !franchiseArtistExact(
                        attrs.optString("name"),
                        attrs.optString("artistName"),
                        attrs.optInt("trackCount"),
                        attrs.optBoolean("isSingle"),
                        releaseYear(attrs.optString(
                                "releaseDate")),
                        explicitStateOf(attrs.optString(
                                "contentRating")),
                        ts, id)) {
            if (out.length() > 0) out.append(";");
            out.append("franchise-sebagai-artis-tidak-persis");
        }
        return out.length() > 0 ? out.toString()
                : "identitas-katalog-tidak-cocok";
    }

    // Beta v1.29.28 (Frozen 2 Deluxe): kredit
    // soundtrack ramai (Disney/Cast/komposer) hanya
    // berbagi satu anggota persis, Christophe Beck,
    // jadi artistScore -1 dan bukti artis lagu pertama
    // (Evan Rachel Wood vs kredit album) selalu gagal.
    // Anggota khas yang sama persis + bentuk
    // soundtrack/cast + lagu ditemukan persis di
    // katalog adalah bukti rilisan ini; judul/edisi/
    // tipe/tahun/jumlah lagu sudah lolos releaseScore.
    // Anggota generik (Disney/Various/Cast) tidak
    // dihitung, jadi Animal KIDZ BOP tetap ditolak.
    private static boolean soundtrackSharedMember(
            String catalogArtist, ReleaseIdentity id,
            String catalogName) {
        if (id.meta.isEmpty() || id.title.isEmpty()) {
            return false;
        }
        boolean shape = hasSoundtrackDescriptorCanon(
                        canonTitle(id.album))
                || hasSoundtrackDescriptorCanon(
                        canonTitle(catalogName));
        Set<String> ours = artistMembers(id.artist);
        Set<String> theirs = artistMembers(catalogArtist);
        // Spasi romanisasi tidak membedakan anggota.
        Set<String> theirsCompact = new HashSet<>();
        for (String m : theirs) {
            theirsCompact.add(compactArtist(m));
        }
        if (!shape) {
            for (String m : ours) {
                if (castCore(m) != null
                        || m.startsWith("cast of ")
                        || m.equals("original cast")) {
                    shape = true; break;
                }
            }
        }
        if (!shape) {
            for (String m : theirs) {
                if (castCore(m) != null
                        || m.startsWith("cast of ")
                        || m.equals("original cast")) {
                    shape = true; break;
                }
            }
        }
        if (!shape) return false;
        for (String m : ours) {
            if (!theirs.contains(m)
                    && !theirsCompact.contains(
                            compactArtist(m))) continue;
            if (m.equals("disney")
                    || m.equals("various artists")
                    || m.equals("various")
                    || castCore(m) != null
                    || m.startsWith("cast of ")
                    || m.startsWith("cast ")
                    || m.equals("original cast")
                    || m.contains("soundtrack")) continue;
            if (m.contains(" ") || hasNonAscii(m)) {
                return true;
            }
        }
        return false;
    }

    private static String catalogRejectReason(JSONObject albumObj,
                                          JSONObject attrs,
                                          ReleaseIdentity id) {
        if (albumObj == null || attrs == null) {
            return "katalog-kosong";
        }
        int score = releaseScore(attrs.optString("name"),
                attrs.optString("artistName"),
                attrs.optInt("trackCount"),
                attrs.optBoolean("isSingle"),
                releaseYear(attrs.optString("releaseDate")),
                explicitStateOf(attrs.optString("contentRating")),
                id);
        // Beta v1.29.21 (MAYHEM): kandidat sudah lolos
        // pencarian sebagai rilisan ini (13 vs 14 lagu),
        // lalu katalog ID yang sama ternyata sudah
        // diperluas di tempat (17 lagu), jadi selisih
        // jumlah lagu katalog >1 menolak sebelum bukti
        // lagu sempat dicek, berulang di semua storefront.
        // Album diperluas hanya diterima di tahap katalog
        // ini (ID sama dengan kandidat yang lolos
        // pencarian, bukan kandidat edisi lain di
        // pencarian): jumlah lagu katalog bertambah,
        // judul >=90, artis cocok/Various, tahun selisih
        // <=1, tipe dan edisi sama, rating tidak beda,
        // dan lagu wajib benar-benar ditemukan di katalog
        // di bawah (halaman tidak lengkap bukan bukti).
        boolean expanded = score < 0
                && expandedCatalog(attrs, id);
        if (score < 0 && !expanded) {
            return catalogScoreRejectReason(attrs, id);
        }
        // v1.27.8 (Animal): artis album yang tidak cocok
        // hanya provisional dan WAJIB dibuktikan artis
        // lagu di katalog, juga di halaman album (meta
        // ada). Dulu judul lagu yang sama saja cukup di
        // halaman album, jadi Animal KIDZ BOP Kids lolos
        // untuk Animal KATSEYE. Pengecualian hanya:
        // artis album cocok (>=70; lagu pertama boleh
        // artis lain), atau rilisan kita memang Various
        // Artists (kompilasi/soundtrack, artis lagu
        // memang beda-beda). Various di sisi katalog saja
        // dengan artis kita spesifik tetap wajib bukti
        // artis lagu.
        int albumArtist = artistScoreRelease(
                attrs.optString("artistName"),
                attrs.optString("name"), id);
        boolean oursVarious =
                isVariousCanon(canonArtist(id.artist));
        boolean theirsVarious = isVariousCanon(
                canonArtist(attrs.optString("artistName")));
        // Various kita saja bukan bukti: wajib
        // Various dua sisi, atau bentuk soundtrack
        // persis (di bawah, sesudah lagu ketemu),
        // bukan kredit karaoke/kids setitle.
        boolean albumArtistOk = albumArtist >= 70
                || (oursVarious && theirsVarious);
        if (id.title.isEmpty()) {
            return albumArtistOk ? ""
                    : "artis-album-tidak-cocok";
        }
        JSONObject rel = albumObj.optJSONObject("relationships");
        JSONObject tracks = rel == null ? null
                : rel.optJSONObject("tracks");
        JSONArray data = tracks == null ? null
                : tracks.optJSONArray("data");
        if (data == null || data.length() == 0) {
            return "lagu-katalog-kosong";
        }
        boolean titleFound = false;
        for (int i = 0; i < data.length(); i++) {
            JSONObject track = data.optJSONObject(i);
            JSONObject ta = track == null ? null
                    : track.optJSONObject("attributes");
            if (ta == null) continue;
            int trackTitle = titleScore(
                    trackProofTitle(ta.optString("name")),
                    trackProofTitle(id.title));
            // v1.29: judul lagu containment (JUMP vs
            // 뛰어(JUMP)) hanya bukti bila identitas
            // rilisan katalog sudah lolos gerbang persis
            // di atas dan artis album cocok.
            int trackArtistEarly = artistScoreRelease(
                    ta.optString("artistName"),
                    attrs.optString("name"), id);
            if (trackTitle < 90 && !(trackTitle >= 60
                    && albumArtistOk
                    && trackArtistEarly >= 70)) continue;
            titleFound = true;
            if (albumArtistOk) return "";
            if (trackTitle >= 90 && oursVarious
                    && (hasSoundtrackDescriptorCanon(
                                canonTitle(id.album))
                            || hasSoundtrackDescriptorCanon(
                                canonTitle(attrs
                                        .optString("name"))))
                    && !canonArtist(attrs
                            .optString("artistName"))
                            .contains("kidz")
                    && !canonArtist(attrs
                            .optString("artistName"))
                            .contains("karaoke")
                    && releaseTitleScore(
                            attrs.optString("name"),
                            !id.album.isEmpty() ? id.album
                                    : id.title) >= 90
                    && editionsEqual(editionMarkers(
                            attrs.optString("name")),
                            id.edition)
                    && (id.year <= 0 || releaseYear(attrs
                            .optString("releaseDate"))
                            == id.year)
                    && (id.trackCount <= 0
                            || attrs.optInt("trackCount")
                                    == id.trackCount)) {
                return "";
            }
            // Beta v1.29.32: franchise persis + lagu yang
            // diketahui benar-benar ditemukan di katalog
            // (judul lagu >=90) adalah buktinya; artis
            // lagu katalog nama pemeran tidak menolak
            // rilisan persis ini. Semua field katalog
            // dinilai ulang persis di sini (nama/artis/
            // tipe/edisi/tahun/jumlah lagu/rating), jadi
            // kembaran 13 lagu/karaoke/bahasa/Deluxe yang
            // memuat lagu yang sama tetap ditolak.
            if (trackTitle >= 90 && franchiseArtistExact(
                    attrs.optString("name"),
                    attrs.optString("artistName"),
                    attrs.optInt("trackCount"),
                    attrs.optBoolean("isSingle"),
                    releaseYear(attrs.optString(
                            "releaseDate")),
                    explicitStateOf(attrs.optString(
                            "contentRating")),
                    releaseTitleScore(
                            attrs.optString("name"),
                            !id.album.isEmpty()
                                    ? id.album : id.title),
                    id)) {
                return "";
            }
            if (trackTitle >= 90 && soundtrackSharedMember(
                    attrs.optString("artistName"), id,
                    attrs.optString("name"))) {
                return "";
            }
            int trackArtist = artistScoreRelease(
                    ta.optString("artistName"),
                    attrs.optString("name"), id);
            if (trackArtist >= 70) return "";
            // v1.27.3: mononim vs nama penuh (Halle vs
            // Halle Bailey) — judul album persis + judul
            // lagu persis + artis awalan kata adalah bukti
            // rilisan persis ini, bukan tetangga.
            String ours = !id.album.isEmpty()
                    ? id.album : id.title;
            if (trackArtist == 50
                    && releaseTitleScore(attrs.optString("name"),
                            ours) >= 90
                    && titleScore(
                            trackProofTitle(ta.optString("name")),
                            trackProofTitle(id.title)) >= 90) {
                return "";
            }
        }
        if (titleFound) {
            return "lagu-ketemu-artis-tidak-cocok";
        }
        // Jalur Deluxe berjudul polos (Coco) wajib bukti
        // lagu yang benar-benar ditemukan; halaman lagu
        // tidak lengkap bukan bukti untuk jalur itu.
        if (!editionsEqual(
                editionMarkers(attrs.optString("name")),
                id.edition)) {
            return "edisi-katalog-beda";
        }
        // Jalur tahun-beda (Studio Cast) juga wajib bukti
        // lagu yang benar-benar ditemukan.
        int catalogYear = releaseYear(
                attrs.optString("releaseDate"));
        if (id.year > 0 && catalogYear > 0
                && Math.abs(catalogYear - id.year) > 1) {
            return "tahun-katalog-beda(katalog=" + catalogYear
                    + ",kita=" + id.year + ")";
        }
        // Album diperluas wajib bukti lagu ditemukan;
        // halaman tidak lengkap bukan bukti untuk jalur ini.
        if (expanded) {
            return "lagu-tidak-ditemukan-di-katalog-diperluas"
                    + "(halaman=" + data.length() + "/"
                    + attrs.optInt("trackCount") + ")";
        }
        // Halaman lagu tidak lengkap hanya meyakinkan
        // bila artis album sudah cocok; untuk artis
        // provisional itu bukan bukti apa pun.
        int catalogTracks = attrs.optInt("trackCount");
        if (albumArtistOk && catalogTracks > 0
                && data.length() < catalogTracks
                && releaseTitleScore(
                        attrs.optString("name"),
                        !id.album.isEmpty() ? id.album
                                : id.title) >= 90
                && editionsEqual(editionMarkers(
                        attrs.optString("name")),
                        id.edition)
                && (id.year <= 0 || catalogYear == id.year)
                && (id.trackCount <= 0
                        || catalogTracks == id.trackCount)
                && (id.explicitState < 0
                        || explicitStateOf(attrs.optString(
                                "contentRating"))
                                == id.explicitState)) {
            return "";
        }
        return "lagu-tidak-ditemukan-di-katalog(halaman="
                + data.length() + "/" + catalogTracks
                + ",artisAlbumCocok=" + albumArtistOk + ")";
    }

    /**
     * Every editorialVideo key is considered, square artwork first
     * (known square keys, then any key naming square), tall and any
     * other motion key only as fallback. All distinct URLs of the
     * verified exact release are returned so one failed download
     * can fall back to the next key of the same release, never to
     * another version. The old fixed 4-key list missed releases
     * whose square video sits under a newer key.
     */
    private static List<String> editorialUrls(JSONObject attrs) {
        List<String> out = new ArrayList<>();
        if (attrs == null) return out;
        JSONObject ev = attrs.optJSONObject("editorialVideo");
        if (ev == null) return out;
        List<String> keys = new ArrayList<>();
        Iterator<String> it = ev.keys();
        while (it.hasNext()) keys.add(it.next());
        Collections.sort(keys, (x, y) -> {
            int rx = editorialKeyRank(x), ry = editorialKeyRank(y);
            return rx != ry ? Integer.compare(rx, ry) : x.compareTo(y);
        });
        for (String k : keys) {
            String video = videoUrl(ev.opt(k));
            if (video.startsWith("https://") && isAppleHost(video)
                    && !out.contains(video)) {
                out.add(video);
            }
        }
        return out;
    }

    private static boolean isAppleHost(String url) {
        try {
            URL u = new URL(url);
            if (!"https".equals(u.getProtocol())) return false;
            String h = u.getHost().toLowerCase(Locale.ROOT);
            return h.endsWith(".apple.com") || h.equals("apple.com")
                    || h.endsWith(".mzstatic.com");
        } catch (Throwable t) { return false; }
    }
    private static int editorialKeyRank(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        if (k.equals("motiondetailsquare")) return 0;
        if (k.equals("motionsquarevideo1x1")) return 1;
        if (k.contains("square")) return 2;
        if (k.equals("motiondetailtall")) return 3;
        if (k.equals("motiontallvideo3x4")) return 4;
        if (k.contains("tall")) return 5;
        if (k.contains("motion") || k.contains("video")) return 6;
        return 7;
    }

    private static String videoUrl(Object v) {
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            String video = o.optString("video");
            if (video.startsWith("https://")) return video;
            String nested = videoUrl(o.opt("video"));
            if (!nested.isEmpty()) return nested;
            String url = o.optString("url");
            return url.startsWith("https://") ? url : "";
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) {
                String video = videoUrl(a.opt(i));
                if (!video.isEmpty()) return video;
            }
        }
        if (v instanceof String && ((String) v).startsWith("https://")) {
            return (String) v;
        }
        return "";
    }

    /**
     * Anonymous web-player token scraped from music.apple.com bundle.
     * Cached until the JWT's own exp (minus margin) when readable;
     * a failed scrape is throttled in-process so a broken bundle or
     * dead network does not re-download megabytes per album.
     *
     * v1.27.4 akar token kosong: halaman /us/browse kini
     * 2.589.559 byte, melewati batas tampung getHttp 2 MiB,
     * sehingga respons dibuang utuh, aset JS tidak pernah
     * ketemu, token kosong, dan fetchMotion/fetchReleaseInfo
     * mengunci negatif rilisan 30 menit. Sekarang HTML dan
     * bundle JS dibaca STREAMING dengan jendela geser kecil:
     * tidak ada tampungan penuh dan tidak ada batas ukuran
     * yang membuang respons, jadi halaman/bundle yang
     * membesar lagi tetap terbaca. Kegagalan token hanya
     * men-throttle token (tokenFailAt), tidak pernah menulis
     * negatif rilisan (ST_TOKEN_FAIL di pemanggil).
     * Diag hanya mencatat ok/gagal + tahap, TANPA nilai token.
     */
    private static final class StreamScan {
        int code = 0;
        long bytes = 0;
        boolean stoppedEarly = false;
        final LinkedHashSet<String> found = new LinkedHashSet<>();
    }

    /**
     * Baca URL sebagai aliran, ekstrak grup regex 1 dari
     * jendela geser (chunk 16 KiB + ekor 8 KiB supaya pola
     * yang terpotong di batas chunk tetap utuh). Memori
     * tetap kecil berapa pun ukuran respons; satu-satunya
     * batas adalah deadline waktu. stopWhen (boleh null)
     * dipanggil sekali per nilai baru; true menghentikan
     * aliran lebih awal (JWT diterima). Byte didekode
     * ISO-8859-1 (1 byte = 1 char) supaya pola ASCII aset
     * JS/JWT utuh di tengah konten UTF-8 apa pun.
     */
    private static StreamScan streamScan(
            String url, Pattern pattern, int maxFound,
            long deadlineMs,
            java.util.function.Predicate<String> stopWhen) {
        StreamScan scan = new StreamScan();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
            c.setRequestProperty("Accept-Encoding", "gzip");
            scan.code = c.getResponseCode();
            if (scan.code != 200) return scan;
            InputStream in = c.getInputStream();
            if ("gzip".equalsIgnoreCase(c.getContentEncoding())) {
                in = new GZIPInputStream(in);
            }
            byte[] buf = new byte[16384];
            StringBuilder window = new StringBuilder(32768);
            // Nilai yang sudah dilihat (termasuk yang tidak
            // masuk found karena cap) tidak dicek ulang tiap
            // jendela bergeser.
            Set<String> seen = new HashSet<>();
            int n;
            while ((n = in.read(buf)) > 0) {
                scan.bytes += n;
                window.append(new String(buf, 0, n,
                        "ISO-8859-1"));
                Matcher m = pattern.matcher(window);
                while (m.find()) {
                    String value = m.group(1);
                    if (value == null || seen.contains(value)) {
                        continue;
                    }
                    if (seen.size() < 1024) seen.add(value);
                    if (scan.found.size() < maxFound) {
                        scan.found.add(value);
                    }
                    if (stopWhen != null && stopWhen.test(value)) {
                        scan.stoppedEarly = true;
                        in.close();
                        return scan;
                    }
                }
                if (window.length() > 16384) {
                    window.delete(0, window.length() - 8192);
                }
                if (System.currentTimeMillis() > deadlineMs) {
                    scan.code = 0;
                    break;
                }
            }
            in.close();
            return scan;
        } catch (Throwable t) {
            scan.code = 0;
            return scan;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** v1.29.5 percepat muat: panaskan token katalog
     *  sejak app dibuka (jalur streaming yang sama,
     *  terkunci), supaya halaman artis/album pertama
     *  tidak menunggu token dulu. Hemat data seluler
     *  dan cover bergerak+video artis mati = tidak
     *  memanaskan. Kegagalan hanya throttle token
     *  seperti biasa, tidak mengunci rilisan. */
    public static void prefetchToken(Context ctx) {
        try {
            final Context app = ctx.getApplicationContext();
            appCtx = app;
            // Beta v1.29.30: token dipanaskan juga untuk
            // barcode sejak aplikasi dibuka/album diketuk,
            // walau cover bergerak/video artis mati dan
            // hemat data menyala (barcode JSON katalog
            // kecil dan memang tidak ditahan hemat data).
            // Mode offline tetap tidak memakai jaringan.
            if (AudioFx.isOfflineMode(app)) return;
            warmTokenAsync();
        } catch (Throwable ignored) {}
    }

    /** Beta v1.29.34: album diketuk -> lookup
     *  cover+barcode mulai bersamaan halaman
     *  dimuat, bukan sesudah daftar lagu tampil.
     *  Diagnostik album tidak ditimpa prefetch;
     *  hasil terbukti masuk cache/registry dan
     *  pencarian kandidatnya dipakai ulang
     *  collectCandidates identitas lengkap. */
    public static void prefetchRelease(Context ctx,
            String album, String artist, String meta,
            int explicitState, String artwork,
            String albumId) {
        try {
            if (album == null || album.trim().isEmpty()
                    || artist == null
                    || artist.trim().isEmpty()
                    || AudioFx.isOfflineMode(ctx)) {
                return;
            }
            prefetchToken(ctx);
            motionFileInternal(ctx, album, artist, "", meta,
                    explicitState, artwork, 0, albumId,
                    "", true, path -> {});
            releaseInfo(ctx, album, artist, "", meta,
                    explicitState, artwork, albumId, false,
                    info -> {});
        } catch (Throwable ignored) {}
    }

    /** Album ditutup: fallback exhaustive-nya
     *  berhenti antar fase/batch supaya tidak
     *  membakar kuota/429 album berikutnya.
     *  Kandidat yang sudah ketemu tetap di cache
     *  persisten/registry. */
    public static void cancelAlbumBackground(
            String album, String artist) {
        if (album == null || album.trim().isEmpty()) return;
        String albumNorm = normRaw(album);
        synchronized (CAND_JOBS) {
            for (CandJob job : CAND_JOBS.values()) {
                if (job.fullSubmitted && !job.fullFinished
                        && normRaw(job.identity.album)
                                .equals(albumNorm)) {
                    job.cancelled = true;
                    job.fastDone.countDown();
                    job.fullDone.countDown();
                }
            }
        }
    }

    /** Beta v1.29.26: panaskan token bersamaan pencarian
     *  kandidat. Peek tanpa kunci (field volatile) supaya
     *  tidak ikut menunggu scrape yang sedang jalan;
     *  appleToken sendiri tetap terkunci dan throttle
     *  kegagalan token tidak berubah. */
    private static void warmTokenAsync() {
        if (!token.isEmpty()
                && System.currentTimeMillis() < tokenUntil) {
            return;
        }
        TOKEN_IO.execute(() -> {
            try { appleToken(false, null); }
            catch (Throwable ignored) {}
        });
    }

    /** Beta v1.29.26: refresh sesudah token ditolak,
     *  didedup antar cover/barcode/pencarian katalog yang
     *  bersamaan: yang kedua memakai token hasil refresh
     *  yang pertama, bukan scrape bundle sekali lagi.
     *  Token yang ditolak tetap diingat supaya scrape
     *  berikutnya pindah ke JWT bundle berikutnya. */
    private static synchronized String refreshTokenAfterReject(
            String used, Diag diag) {
        if (used != null && !used.isEmpty()) {
            rejectedTokens.add(used);
        }
        if (!token.isEmpty() && !token.equals(used)
                && System.currentTimeMillis() < tokenUntil) {
            if (diag != null) diag.token = "ok (refresh bersama)";
            return token;
        }
        return appleToken(true, diag);
    }

    private static synchronized String appleToken(
            boolean forceRefresh, Diag diag) {
        long now = System.currentTimeMillis();
        if (token.isEmpty() && appCtx != null) {
            // Token katalog publik bertahan restart
            // (prefs terpisah, tidak ikut hapus
            // cache); nilai token tidak pernah
            // masuk diagnostik.
            try {
                SharedPreferences tp = appCtx
                        .getSharedPreferences(
                                "apple_art_token",
                                Context.MODE_PRIVATE);
                String saved = tp.getString("token", "");
                long savedUntil = tp.getLong("until", 0);
                if (saved != null && !saved.isEmpty()
                        && savedUntil > now
                        && !rejectedTokens.contains(saved)) {
                    token = saved;
                    tokenUntil = savedUntil;
                }
            } catch (Throwable ignored) {}
        }
        if (!forceRefresh && !token.isEmpty() && now < tokenUntil) {
            if (diag != null) diag.token = "ok (cache)";
            return token;
        }
        if (forceRefresh) {
            token = "";
            tokenUntil = 0;
        } else if (now - tokenFailAt < 10L * 60 * 1000
                && tokenFailAt > 0) {
            if (diag != null) {
                diag.token = "gagal (throttle token, sisa "
                        + Math.max(1, (10L * 60 * 1000
                                - (now - tokenFailAt)) / 60000)
                        + " menit)";
            }
            return "";
        }
        long deadline = System.currentTimeMillis() + 90000;
        // Only the JS bundle route is proven; a JWT embedded in the
        // HTML itself may belong to another service.
        StreamScan html = streamScan(
                "https://music.apple.com/us/browse",
                Pattern.compile("(?:src|href)=\""
                        + "(/assets/[^\"]+\\.js(?:\\?[^\"]*)?)\""),
                32, deadline, null);
        // Aset yang sudah ketemu tetap dipakai walau aliran
        // HTML terputus/deadline sesudahnya.
        if (html.found.isEmpty()) {
            tokenFailAt = System.currentTimeMillis();
            if (diag != null) {
                diag.token = "gagal (stream HTML http="
                        + html.code + " byte=" + html.bytes
                        + " asetJS=" + html.found.size() + ")";
            }
            return "";
        }
        Pattern jwt = Pattern.compile(
                "(eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+"
                        + "\\.[A-Za-z0-9_-]+)");
        int tried = 0;
        StringBuilder jsStages = new StringBuilder();
        for (String asset : html.found) {
            if (++tried > 8) break;
            StreamScan js = streamScan(
                    "https://music.apple.com" + asset, jwt, 64,
                    deadline, candidate -> acceptToken(candidate));
            if (jsStages.length() > 0) jsStages.append(", ");
            jsStages.append("http=").append(js.code)
                    .append(" byte=").append(js.bytes)
                    .append(" jwt=").append(js.found.size());
            if (js.stoppedEarly && !token.isEmpty()) {
                if (diag != null) {
                    diag.token = "ok (stream HTML byte="
                            + html.bytes + " asetJS="
                            + html.found.size() + "; JS "
                            + jsStages + ")";
                }
                return token;
            }
        }
        tokenFailAt = System.currentTimeMillis();
        if (diag != null) {
            diag.token = "gagal (stream HTML byte=" + html.bytes
                    + " asetJS=" + html.found.size() + "; JS "
                    + jsStages + "; JWT tidak diterima)";
        }
        return "";
    }

    /** Token ditolak katalog sesudah refresh: buang + throttle. */
    private static synchronized void invalidateToken(String used) {
        if (used != null && !used.isEmpty()) {
            rejectedTokens.add(used);
            try {
                if (appCtx != null) {
                    SharedPreferences tp = appCtx
                            .getSharedPreferences(
                                    "apple_art_token",
                                    Context.MODE_PRIVATE);
                    if (used.equals(
                            tp.getString("token", ""))) {
                        tp.edit().clear().apply();
                    }
                }
            } catch (Throwable ignored) {}
            if (used.equals(token)) {
                token = "";
                tokenUntil = 0;
            }
        }
        tokenFailAt = System.currentTimeMillis();
    }

    /** Store a scraped JWT only if it looks like a real bearer token. */
    private static boolean acceptToken(String candidate) {
        if (rejectedTokens.contains(candidate)) return false;
        String[] parts = candidate.split("\\.");
        if (parts.length != 3 || parts[0].length() < 10
                || parts[1].length() < 20 || parts[2].length() < 20) {
            return false;
        }
        long until = System.currentTimeMillis() + 12L * 3600 * 1000;
        try {
            String payload = parts[1].replace('-', '+').replace('_', '/');
            while (payload.length() % 4 != 0) payload += "=";
            JSONObject claims = new JSONObject(new String(
                    Base64.decode(payload, Base64.DEFAULT), "UTF-8"));
            long exp = claims.optLong("exp");
            if (exp <= 0) return false;
            if (claims.optString("iss").isEmpty()
                    && claims.optString("aud").isEmpty()) return false;
            until = exp * 1000L - 5L * 60 * 1000;
        } catch (Throwable t) { return false; }
        if (until <= System.currentTimeMillis()) return false;
        try {
            if (appCtx != null) {
                appCtx.getSharedPreferences(
                        "apple_art_token",
                        Context.MODE_PRIVATE).edit()
                        .putString("token", candidate)
                        .putLong("until", until).apply();
            }
        } catch (Throwable ignored) {}
        token = candidate;
        tokenUntil = until;
        tokenFailAt = 0;
        return true;
    }

    // ---- artist logo ------------------------------------------------------
    // Signature halaman artis. Akar telat masuk (Denny):
    // kunci cache lama memuat hash SELURUH daftar judul,
    // jadi daftar lagu awal vs akhir beda = cache miss +
    // unduh ulang; inflight tidak digabung; tidak ada
    // cache memori; negara dicoba serial US dulu; artis
    // persis terverifikasi tanpa logo tetap dicoba ke
    // negara lain; gagal sementara dikunci 24 jam.
    // Sekarang: kunci nama artis + bukti judul terverifikasi
    // (tumpang tindih satu judul cukup), cache memori +
    // prefs, callback inflight digabung, prefetch paralel
    // sejak header artis tiba, bitmap dimuat sebelum
    // callback, negara konten dulu, berhenti pada artis
    // terverifikasi tanpa logo, negatif sementara pendek.
    // Nama artis persis + bukti judul tetap wajib: artis
    // senama tidak pernah tertukar signature-nya.

    private static final class LogoEntry {
        String url = "";
        long artistId;
        long at;
        long negMs;
        boolean definitive;
        final Set<String> titles = new HashSet<>();
    }

    private static final Map<String, LogoEntry> LOGO_MEMORY =
            new LinkedHashMap<String, LogoEntry>(
                    32, 0.75f, true) {
                @Override protected boolean removeEldestEntry(
                        Map.Entry<String, LogoEntry> eldest) {
                    return size() > 64;
                }
            };
    private static final Map<String, List<Callback>> LOGO_INFLIGHT =
            new HashMap<>();
    private static final long LOGO_POS_MS =
            30L * 24 * 3600 * 1000;

    private static Set<String> normTitles(List<String> titles) {
        Set<String> out = new HashSet<>();
        if (titles != null) {
            for (String t : titles) {
                String n = norm(t == null ? "" : t);
                if (!n.isEmpty()) out.add(n);
            }
        }
        return out;
    }

    private static boolean logoFresh(LogoEntry e) {
        if (e == null) return false;
        long age = System.currentTimeMillis() - e.at;
        if (!e.url.isEmpty()) return age < LOGO_POS_MS;
        return e.negMs > 0 && age < e.negMs;
    }

    /** Entri boleh dipakai tanpa jaringan untuk judul ini:
     *  tanpa judul pembuktian, atau bukti tersimpan
     *  tumpang tindih. Belum terverifikasi + ada judul =
     *  harus dibuktikan dulu (satu lookup), bukan ditebak. */
    private static boolean logoUsable(LogoEntry e,
                                      Set<String> wanted) {
        if (!logoFresh(e)) return false;
        if (wanted.isEmpty()) return true;
        for (String t : wanted) {
            if (e.titles.contains(t)) return true;
        }
        return false;
    }

    private static LogoEntry loadLogoEntry(Context ctx,
                                           String nameKey) {
        synchronized (LOGO_MEMORY) {
            LogoEntry hit = LOGO_MEMORY.get(nameKey);
            if (hit != null) return hit;
        }
        try {
            SharedPreferences p = prefs(ctx);
            String key = "logo3:" + nameKey;
            if (!p.contains(key)) return null;
            LogoEntry e = new LogoEntry();
            e.url = p.getString(key, "");
            if (e.url == null) e.url = "";
            e.at = p.getLong(key + ":at", 0);
            e.negMs = p.getLong(key + ":negMs", 0);
            e.artistId = p.getLong(key + ":artistId", 0);
            e.definitive = p.getBoolean(key + ":def", false);
            String titles = p.getString(key + ":titles", "");
            if (titles != null) {
                for (String t : titles.split("\n")) {
                    if (!t.isEmpty()) e.titles.add(t);
                }
            }
            synchronized (LOGO_MEMORY) {
                LOGO_MEMORY.put(nameKey, e);
            }
            return e;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void saveLogoEntry(Context ctx, String nameKey,
                                      LogoEntry e) {
        if (staleWork()) return;
        synchronized (LOGO_MEMORY) {
            LOGO_MEMORY.put(nameKey, e);
        }
        try {
            String key = "logo3:" + nameKey;
            StringBuilder titles = new StringBuilder();
            int n = 0;
            for (String t : e.titles) {
                if (n++ >= 60) break;
                if (titles.length() > 0) titles.append('\n');
                titles.append(t);
            }
            prefs(ctx).edit()
                    .putString(key, e.url)
                    .putLong(key + ":at", e.at)
                    .putLong(key + ":negMs", e.negMs)
                    .putLong(key + ":artistId", e.artistId)
                    .putBoolean(key + ":def", e.definitive)
                    .putString(key + ":titles",
                            titles.toString())
                    .apply();
        } catch (Throwable ignored) {}
    }

    /** URL signature dari cache saja (sinkron, tanpa
     *  jaringan) supaya render pertama langsung signature
     *  bila bitmapnya juga sudah di memori Img. Kosong =
     *  belum terbukti untuk judul ini; jalur async yang
     *  membuktikan, nama biasa tampil dulu. */
    public static String cachedArtistLogoUrl(
            Context ctx, String name, List<String> knownTitles) {
        try {
            LogoEntry e = loadLogoEntry(ctx, norm(name));
            if (e != null && !e.url.isEmpty()
                    && logoUsable(e, normTitles(knownTitles))) {
                return e.url;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /** Prefetch tanpa menahan pemanggil: dipanggil Api
     *  begitu header artis + judul lagu tiba, paralel
     *  dengan continuation/swap/Top songs. */
    public static void prefetchArtistLogo(
            Context ctx, String name, List<String> knownTitles) {
        if (ctx == null || name == null || name.isEmpty()) return;
        artistLogo(ctx, name, knownTitles, url -> {});
    }

    public static void artistLogo(Context ctx, String name,
                                  List<String> knownTitles,
                                  Callback cb) {
        if (cb == null) return;
        final Context app = ctx.getApplicationContext();
        final String nameKey = norm(name == null ? "" : name);
        final Set<String> wanted = normTitles(knownTitles);
        if (nameKey.isEmpty()) {
            deliver(cb, "");
            return;
        }
        // Cache memori/prefs yang sudah terbukti: bitmap
        // dimuat dulu, callback sesudahnya siap tampil.
        LogoEntry cached = loadLogoEntry(app, nameKey);
        if (cached != null && logoUsable(cached, wanted)) {
            deliverLogoReady(cached.url, cb);
            return;
        }
        synchronized (LOGO_INFLIGHT) {
            List<Callback> waiting = LOGO_INFLIGHT.get(nameKey);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            List<Callback> first = new ArrayList<>();
            first.add(cb);
            LOGO_INFLIGHT.put(nameKey, first);
        }
        IO.execute(() -> {
            String url = "";
            try {
                url = resolveLogo(app, name, nameKey, wanted);
            } catch (Throwable ignored) {}
            List<Callback> waiting;
            synchronized (LOGO_INFLIGHT) {
                waiting = LOGO_INFLIGHT.remove(nameKey);
            }
            if (waiting == null) return;
            if (url.isEmpty()) {
                for (Callback w : waiting) deliver(w, "");
            } else {
                final String urlF = url;
                // Bitmap siap sebelum callback: halaman
                // memasang signature sekali, tanpa jeda
                // unduh gambar sesudah URL tiba.
                Img.load(urlF, 1000, bmp -> {
                    for (Callback w : waiting) {
                        deliver(w, urlF);
                    }
                });
            }
        });
    }

    private static void deliverLogoReady(String url, Callback cb) {
        if (url == null || url.isEmpty()) {
            deliver(cb, "");
            return;
        }
        if (Img.peek(url) != null) {
            deliver(cb, url);
            return;
        }
        Img.load(url, 1000, bmp -> deliver(cb, url));
    }

    private static String resolveLogo(Context ctx, String name,
                                      String nameKey,
                                      Set<String> wanted) {
        LogoEntry e = loadLogoEntry(ctx, nameKey);
        if (e != null && logoFresh(e)) {
            if (logoUsable(e, wanted)) return e.url;
            // Ada bukti judul baru yang belum tumpang
            // tindih: buktikan artis tersimpan memang
            // artis ini dengan satu lookup judul.
            if (e.artistId > 0 && !wanted.isEmpty()) {
                Shares sh = sharesTitles(e.artistId, wanted);
                if (sh.ok && sh.matched) {
                    e.titles.addAll(sh.appleTitles);
                    saveLogoEntry(ctx, nameKey, e);
                    return e.url;
                }
                if (!sh.ok) {
                    // Jaringan gagal membuktikan: jangan
                    // buang cache baik, tapi jangan tampilkan
                    // yang belum terbukti untuk judul ini.
                    return "";
                }
                // Terbukti artis senama lain: cari ulang.
            } else if (e.artistId <= 0 && !wanted.isEmpty()
                    && e.titles.isEmpty()) {
                // Entri lama tanpa bukti: cari ulang dengan
                // judul pembuktian.
            } else {
                return e.url;
            }
        }
        LogoEntry fetched = fetchLogo(name, wanted);
        fetched.at = System.currentTimeMillis();
        // Kegagalan sementara tidak menimpa signature baik
        // yang masih segar untuk bukti judul lain.
        if (fetched.url.isEmpty() && !fetched.definitive
                && e != null && !e.url.isEmpty()
                && logoFresh(e)) {
            return "";
        }
        saveLogoEntry(ctx, nameKey, fetched);
        return fetched.url;
    }

    private static final class Shares {
        boolean ok;
        boolean matched;
        final Set<String> appleTitles = new HashSet<>();
    }

    private static Shares sharesTitles(long artistId,
                                       Set<String> wanted) {
        Shares out = new Shares();
        String body = get("https://itunes.apple.com/lookup?id="
                + artistId + "&entity=song&limit=50",
                null, 512 * 1024);
        if (body == null || body.isEmpty()) return out;
        try {
            JSONArray rs = new JSONObject(body)
                    .optJSONArray("results");
            if (rs == null) return out;
            out.ok = true;
            for (int i = 0; i < rs.length(); i++) {
                JSONObject r = rs.optJSONObject(i);
                if (r == null) continue;
                String tn = norm(r.optString("trackName"));
                String cn = norm(r.optString("collectionName"));
                if (!tn.isEmpty()) out.appleTitles.add(tn);
                if (!cn.isEmpty()) out.appleTitles.add(cn);
            }
            for (String t : wanted) {
                if (out.appleTitles.contains(t)) {
                    out.matched = true;
                    break;
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static LogoEntry fetchLogo(String name,
                                       Set<String> wanted) {
        LogoEntry out = new LogoEntry();
        out.negMs = NEG_NO_MATCH_MS;
        // Negara konten pengguna dulu (signature artis
        // lokal paling mungkin ada di katalognya), lalu
        // katalog besar; dulu US selalu pertama dan gl
        // paling belakang.
        LinkedHashSet<String> countries = new LinkedHashSet<>();
        try {
            String gl = ContentLocale.gl();
            if (gl != null && gl.length() == 2) {
                countries.add(gl.toUpperCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        countries.addAll(Arrays.asList(
                "US", "ID", "JP", "KR", "GB"));
        boolean transientFail = false;
        for (String country : countries) {
            String body = get(
                    "https://itunes.apple.com/search?term="
                            + enc(name)
                            + "&entity=musicArtist&limit=25"
                            + "&country=" + country,
                    null, 256 * 1024);
            if (body == null || body.isEmpty()) {
                transientFail = true;
                continue;
            }
            JSONArray rs;
            try {
                rs = new JSONObject(body).optJSONArray("results");
            } catch (Throwable t) {
                transientFail = true;
                continue;
            }
            if (rs == null) {
                transientFail = true;
                continue;
            }
            for (int i = 0; i < rs.length(); i++) {
                JSONObject r = rs.optJSONObject(i);
                if (r == null) continue;
                if (!norm(r.optString("artistName"))
                        .equals(norm(name))) {
                    continue;
                }
                long artistId = r.optLong("artistId");
                String link = r.optString("artistLinkUrl");
                if (link.isEmpty() || !isAppleHost(link)) {
                    continue;
                }
                Set<String> proof = new HashSet<>();
                boolean verified = wanted.isEmpty();
                if (!wanted.isEmpty()) {
                    Shares sh = sharesTitles(artistId, wanted);
                    if (!sh.ok) {
                        transientFail = true;
                        continue;
                    }
                    if (!sh.matched) continue;
                    verified = true;
                    proof.addAll(sh.appleTitles);
                }
                String html = get(link, null, 4 * 1024 * 1024);
                if (html == null || html.isEmpty()) {
                    transientFail = true;
                    continue;
                }
                Matcher m = Pattern.compile(
                        "\"artistLogo\":\\{\"dictionary\":\\{[^}]*\"url\":\"([^\"]+)\"")
                        .matcher(html);
                if (m.find()) {
                    String logo = m.group(1)
                            .replace("\\/", "/")
                            .replace("{w}x{h}{c}.{f}",
                                    "1000x256bb.png");
                    if (isAppleHost(logo)) {
                        out.url = logo;
                        out.artistId = artistId;
                        out.negMs = 0;
                        out.titles.addAll(proof);
                        return out;
                    }
                }
                if (verified && !wanted.isEmpty()) {
                    // Artis persis + judul terbukti, halaman
                    // katalognya memang tanpa signature:
                    // berhenti, jangan coba negara lain
                    // berulang-ulang. Nama biasa tetap tampil.
                    out.artistId = artistId;
                    out.titles.addAll(proof);
                    out.definitive = true;
                    // Logo artis tetap 3 hari seperti
                    // sebelumnya; NEG_DEFINITIVE_MS 12 jam
                    // khusus cover bergerak v1.27.8.
                    out.negMs = 3L * 24 * 3600 * 1000;
                    return out;
                }
            }
        }
        // Gagal jaringan/token: kunci sebentar saja,
        // signature tidak hilang 24 jam karena sekali
        // koneksi putus. Pencarian tuntas tanpa hasil
        // memakai NEG_NO_MATCH_MS di atas.
        if (transientFail) out.negMs = NEG_TRANSIENT_MS;
        return out;
    }

    // ---- v1.29 video cover artis -------------------------------------
    // Editorial artist motion Apple (motionArtistSquare1x1
    // dst) hanya untuk artis persis terbukti: nama persis +
    // bukti judul lagu/album yang tumpang tindih, sama
    // seperti signature (penjaga BTS senama). Toggle
    // Pengaturan terpisah dari Cover bergerak album;
    // Kurangi animasi mematikan; hemat data menahan
    // lookup/unduhan baru, file cache tetap jalan. Tidak
    // ada editorial = foto diam, signature/melt/Putar
    // tidak berubah.

    private static final Map<String, List<Callback>>
            ARTIST_MOTION_INFLIGHT = new HashMap<>();

    public static void artistMotionFile(Context ctx, String name,
                                        List<String> knownTitles,
                                        Callback cb) {
        if (cb == null) return;
        final Context app = ctx.getApplicationContext();
        final String nameKey = norm(name == null ? "" : name);
        final Set<String> wanted = normTitles(knownTitles);
        if (nameKey.isEmpty() || wanted.isEmpty()
                || !SettingsActivity.artistMotionEnabled(app)
                || SettingsActivity.reduceAnimationsEnabled(app)) {
            recordArtistDiag(app, name, "video",
                    "Video: hasil=tidak dicari | alasan="
                    + (nameKey.isEmpty() ? "nama kosong"
                    : wanted.isEmpty()
                    ? "tidak ada judul bukti dari halaman"
                    : !SettingsActivity.artistMotionEnabled(app)
                    ? "toggle video artis mati"
                    : "kurangi animasi aktif")
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            deliver(cb, "");
            return;
        }
        final String key = "artistMotion1:" + nameKey;
        try {
            SharedPreferences p = prefs(app);
            long artistId = p.getLong(key + ":artistId", 0);
            String titles = p.getString(key + ":titles", "");
            boolean proof = wanted.isEmpty();
            if (!proof && titles != null) {
                for (String t : titles.split("\n")) {
                    if (wanted.contains(t)) { proof = true; break; }
                }
            }
            File dir = new File(app.getCacheDir(), "apple_motion");
            File cached = new File(dir, sha256Hex(key + "|"
                    + artistId) + ".mp4");
            if (artistId > 0 && proof && validMp4(cached)) {
                cached.setLastModified(System.currentTimeMillis());
                recordArtistDiag(app, name, "video",
                        "Video: hasil=tampil dari cache"
                        + " | kandidat-artis-id=" + artistId
                        + " | bukti-judul-cache=cocok"
                        + " | editorial=ada (file cache valid, "
                        + cached.length() + " byte)"
                        + " | unduhan=tidak perlu"
                        + " | " + artistGateText(app)
                        + " | waktu="
                        + diagTime(System.currentTimeMillis()));
                deliver(cb, cached.getAbsolutePath());
                return;
            }
            long negAt = p.getLong(key + ":negAt", 0);
            long negMs = p.getLong(key + ":negMs", 0);
            if (negAt > 0
                    && System.currentTimeMillis() - negAt < negMs) {
                recordArtistDiag(app, name, "video",
                        "Video: hasil=foto diam | alasan="
                        + "editorial terverifikasi kosong, "
                        + "kunci negatif sisa "
                        + ((negMs - (System.currentTimeMillis()
                        - negAt)) / 60000) + " menit"
                        + " | " + artistGateText(app)
                        + " | waktu="
                        + diagTime(System.currentTimeMillis()));
                deliver(cb, "");
                return;
            }
        } catch (Throwable ignored) {}
        if (motionBlockedByDataSaver(app)) {
            recordArtistDiag(app, name, "video",
                    "Video: hasil=tidak dicari | alasan="
                    + "hemat data di data seluler menahan "
                    + "lookup/unduhan baru"
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            deliver(cb, "");
            return;
        }
        synchronized (ARTIST_MOTION_INFLIGHT) {
            List<Callback> waiting =
                    ARTIST_MOTION_INFLIGHT.get(key);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            List<Callback> first = new ArrayList<>();
            first.add(cb);
            ARTIST_MOTION_INFLIGHT.put(key, first);
        }
        IO.execute(() -> {
            String path = "";
            try {
                path = fetchArtistMotion(app, name, nameKey, key,
                        wanted);
            } catch (Throwable ignored) {}
            List<Callback> waiting;
            synchronized (ARTIST_MOTION_INFLIGHT) {
                waiting = ARTIST_MOTION_INFLIGHT.remove(key);
            }
            if (waiting != null) {
                for (Callback w : waiting) deliver(w, path);
            }
        });
    }

    private static String fetchArtistMotion(Context app, String name,
                                            String nameKey,
                                            String key,
                                            Set<String> wanted) {
        // Artis persis: entri signature terbukti dulu,
        // lalu pencarian nama persis + bukti judul.
        LinkedHashSet<Long> artistIds = new LinkedHashSet<>();
        Set<String> proofTitles = new HashSet<>();
        StringBuilder diagCand = new StringBuilder();
        StringBuilder diagStores = new StringBuilder();
        String diagSource = "pencarian nama persis";
        LogoEntry logo = loadLogoEntry(app, nameKey);
        if (logo != null && logo.artistId > 0
                && logoUsable(logo, wanted)) {
            artistIds.add(logo.artistId);
            proofTitles.addAll(logo.titles);
            diagSource = "entri signature terbukti";
        }
        boolean transientFail = false;
        if (artistIds.isEmpty()) {
            LinkedHashSet<String> countries =
                    new LinkedHashSet<>();
            try {
                String gl = ContentLocale.gl();
                if (gl != null && gl.length() == 2) {
                    countries.add(gl.toUpperCase(Locale.ROOT));
                }
            } catch (Throwable ignored) {}
            countries.addAll(Arrays.asList(
                    "US", "ID", "KR", "JP", "GB"));
            countries.addAll(scriptCountries(name));
            for (String country : countries) {
                String body = get("https://itunes.apple.com/search"
                        + "?term=" + enc(name)
                        + "&entity=musicArtist&limit=25&country="
                        + country, null, 256 * 1024);
                if (body == null || body.isEmpty()) {
                    transientFail = true;
                    continue;
                }
                JSONArray rs;
                try {
                    rs = new JSONObject(body)
                            .optJSONArray("results");
                } catch (Throwable t) {
                    transientFail = true;
                    continue;
                }
                if (rs == null) { transientFail = true; continue; }
                for (int i = 0; i < rs.length(); i++) {
                    JSONObject r = rs.optJSONObject(i);
                    if (r == null || !normRaw(r.optString("artistName"))
                            .equals(normRaw(name))) continue;
                    long aid = r.optLong("artistId");
                    if (aid <= 0 || artistIds.contains(aid)) continue;
                    if (!wanted.isEmpty()) {
                        Shares sh = sharesTitles(aid, wanted);
                        if (!sh.ok) { transientFail = true; continue; }
                        if (!sh.matched) continue;
                        proofTitles.addAll(sh.appleTitles);
                    }
                    artistIds.add(aid);
                    if (diagCand.length() > 0) {
                        diagCand.append(", ");
                    }
                    diagCand.append(aid).append("@")
                            .append(country);
                }
                if (!artistIds.isEmpty()) break;
            }
        }
        if (artistIds.isEmpty()) {
            // Kandidat 0 bukan bukti ketiadaan: tanpa kunci
            // negatif, buka berikutnya mencoba lagi.
            recordArtistDiag(app, name, "video",
                    "Video: hasil=foto diam | alasan="
                    + (transientFail
                    ? "pencarian kandidat gagal sementara"
                    : "tidak ada kandidat nama persis "
                    + "dengan bukti judul")
                    + " | kandidat=0 | bukti-judul="
                    + proofText(proofTitles)
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            return "";
        }
        if (diagCand.length() == 0) {
            diagCand.append(artistIds);
        }
        Diag diag = new Diag();
        String tok = appleToken(false, diag);
        if (tok.isEmpty()) {
            recordArtistDiag(app, name, "video",
                    "Video: hasil=foto diam | alasan="
                    + "token katalog gagal"
                    + " | kandidat=" + diagCand
                    + " (" + diagSource + ")"
                    + " | bukti-judul=" + proofText(proofTitles)
                    + " | token=" + diag.token
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            return "";
        }
        LinkedHashSet<String> stores = new LinkedHashSet<>(
                Arrays.asList("us", "id", "kr", "jp", "gb"));
        try {
            String gl = ContentLocale.gl();
            if (gl != null && gl.length() == 2) {
                stores.add(gl.toLowerCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        boolean verifiedEmpty = false;
        boolean unknownStore = transientFail;
        for (Long aid : artistIds) {
            for (String store : stores) {
                String url = "https://amp-api.music.apple.com"
                        + "/v1/catalog/" + store + "/artists/"
                        + aid + "?extend=editorialVideo";
                Http h = getHttpRetry(url, tok, 512 * 1024);
                if (diagStores.length() > 0) {
                    diagStores.append(", ");
                }
                diagStores.append(store).append("=")
                        .append(h.code);
                if (h.code == 429 || h.code == 0 || h.code >= 500) {
                    unknownStore = true;
                    continue;
                }
                if (h.code != 200) {
                    if (h.code != 404) unknownStore = true;
                    continue;
                }
                try {
                    JSONArray data = new JSONObject(h.body)
                            .optJSONArray("data");
                    JSONObject obj = data == null
                            || data.length() == 0 ? null
                            : data.optJSONObject(0);
                    JSONObject attrs = obj == null ? null
                            : obj.optJSONObject("attributes");
                    if (attrs == null) { unknownStore = true; continue; }
                    // Nama katalog wajib persis sama.
                    if (!normRaw(attrs.optString("name"))
                            .equals(normRaw(name))) continue;
                    List<String> videos = editorialUrls(attrs);
                    if (videos.isEmpty()) {
                        verifiedEmpty = true;
                        diagStores.append("(editorial-kosong)");
                        continue;
                    }
                    diagStores.append("(editorial-ada:")
                            .append(videos.size()).append(")");
                    File dir = new File(app.getCacheDir(),
                            "apple_motion");
                    if (!dir.exists()) dir.mkdirs();
                    File out = new File(dir, sha256Hex(key + "|"
                            + aid) + ".mp4");
                    for (String video : videos) {
                        if (downloadMotion(video, out)
                                && validMp4(out)) {
                            if (staleWork()) {
                                out.delete();
                                return "";
                            }
                            StringBuilder titles =
                                    new StringBuilder();
                            int n = 0;
                            for (String t : proofTitles) {
                                if (n++ >= 60) break;
                                if (titles.length() > 0) {
                                    titles.append('\n');
                                }
                                titles.append(t);
                            }
                            prefs(app).edit()
                                    .putLong(key + ":artistId", aid)
                                    .putString(key + ":titles",
                                            titles.toString())
                                    .remove(key + ":negAt")
                                    .remove(key + ":negMs")
                                    .apply();
                            pruneMotion(dir);
                            recordArtistDiag(app, name,
                                    "video",
                                    "Video: hasil=tampil"
                                    + " | kandidat=" + diagCand
                                    + " (" + diagSource + ")"
                                    + " | artis-terpilih-id="
                                    + aid
                                    + " | bukti-judul="
                                    + proofText(proofTitles)
                                    + " | storefront="
                                    + diagStores
                                    + " | editorial=ada"
                                    + " | unduhan=baru berhasil ("
                                    + out.length() + " byte)"
                                    + " | cache=tersimpan"
                                    + " | " + artistGateText(app)
                                    + " | waktu=" + diagTime(
                                    System.currentTimeMillis()));
                            return out.getAbsolutePath();
                        }
                    }
                    unknownStore = true;
                } catch (Throwable t) {
                    unknownStore = true;
                }
            }
        }
        if (verifiedEmpty && !unknownStore
                && !staleWork()) {
            prefs(app).edit()
                    .putLong(key + ":negAt",
                            System.currentTimeMillis())
                    .putLong(key + ":negMs", NEG_DEFINITIVE_MS)
                    .apply();
        }
        recordArtistDiag(app, name, "video",
                "Video: hasil=foto diam | alasan="
                + (verifiedEmpty && !unknownStore
                ? "editorial terverifikasi kosong di "
                + "semua storefront yang menjawab"
                : "editorial/unduhan belum terbukti "
                + "(gagal sementara, dicoba lagi nanti)")
                + " | kandidat=" + diagCand
                + " (" + diagSource + ")"
                + " | bukti-judul=" + proofText(proofTitles)
                + " | storefront=" + diagStores
                + " | editorial="
                + (verifiedEmpty ? "kosong" : "belum terbukti")
                + " | unduhan=tidak ada file valid"
                + " | " + artistGateText(app)
                + " | waktu="
                + diagTime(System.currentTimeMillis()));
        return "";
    }


    // ---- v1.29.4 foto cover artis Apple ------------------------------
    // Denny: foto artis punya dua sumber. Foto Apple
    // (attributes.artwork, endpoint yang sama dengan
    // video artis) dipakai dulu bila artis persis
    // terbukti; tidak ada/gagal = foto YouTube Music
    // seperti semula. Ini foto diam: tetap tampil
    // walau toggle video artis mati / kurangi animasi.
    // Penjaga identitas sama persis logo/video: nama
    // persis + bukti judul tumpang tindih, dan nama
    // yang huruf besar-kecilnya persis sama didahulukan
    // (duplikat "Katseye" juga lolos bukti judul tapi
    // fotonya beda; yang menang harus "KATSEYE").

    private static final Map<String, List<Callback>>
            ARTIST_PHOTO_INFLIGHT = new HashMap<>();

    /** URL foto Apple terbaru dari cache persisten,
     *  sinkron dan tanpa menunggu judul bukti halaman
     *  tiba. Entri ini hanya pernah disimpan sesudah
     *  nama persis + bukti judul cocok, jadi aman
     *  dipakai sebagai seed frame pertama; jalur
     *  artistPhotoUrl tetap memvalidasi/menyegarkan
     *  sesudah lagu halaman tampil. */
    public static String cachedArtistPhotoUrl(
            Context ctx, String name) {
        try {
            String nameKey = norm(name == null ? "" : name);
            if (nameKey.isEmpty()) return "";
            SharedPreferences p = prefs(ctx);
            String key = "artistPhoto1:" + nameKey;
            String url = p.getString(key + ":url", "");
            String titles = p.getString(key + ":titles", "");
            if (url != null && !url.isEmpty()
                    && titles != null && !titles.trim().isEmpty()
                    && isAppleHost(url)) {
                return url;
            }
        } catch (Throwable ignored) {}
        return "";
    }

    public static void artistPhotoUrl(Context ctx, String name,
                                        List<String> knownTitles,
                                        Callback cb) {
        if (cb == null) return;
        final Context app = ctx.getApplicationContext();
        final String nameKey = norm(name == null ? "" : name);
        final Set<String> wanted = normTitles(knownTitles);
        if (nameKey.isEmpty() || wanted.isEmpty()) {
            recordArtistDiag(app, name, "photo",
                    "Foto: terpilih=YouTube Music | alasan="
                    + (nameKey.isEmpty() ? "nama kosong"
                    : "tidak ada judul bukti dari halaman")
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            deliver(cb, "");
            return;
        }
        final String key = "artistPhoto1:" + nameKey;
        String cachedUrl = "";
        try {
            SharedPreferences p = prefs(app);
            String url = p.getString(key + ":url", "");
            String titles = p.getString(key + ":titles", "");
            long at = p.getLong(key + ":at", 0);
            boolean proof = false;
            if (titles != null) {
                for (String t : titles.split("\n")) {
                    if (wanted.contains(t)) { proof = true; break; }
                }
            }
            if (url != null && !url.isEmpty() && proof
                    && isAppleHost(url)) {
                cachedUrl = url;
                if (System.currentTimeMillis() - at
                        < 7L * 24 * 3600 * 1000) {
                    recordArtistDiag(app, name, "photo",
                            "Foto: terpilih=Apple Music"
                            + " | sumber=cache (umur "
                            + ((System.currentTimeMillis() - at)
                            / 3600000) + " jam)"
                            + " | bukti-judul-cache=cocok"
                            + " | " + artistGateText(app)
                            + " | waktu=" + diagTime(
                            System.currentTimeMillis()));
                    deliver(cb, url);
                    return;
                }
            }
            long negAt = p.getLong(key + ":negAt", 0);
            long negMs = p.getLong(key + ":negMs", 0);
            if (cachedUrl.isEmpty() && negAt > 0
                    && System.currentTimeMillis() - negAt < negMs) {
                recordArtistDiag(app, name, "photo",
                        "Foto: terpilih=YouTube Music"
                        + " | alasan=artwork Apple "
                        + "terverifikasi kosong, kunci negatif "
                        + "sisa " + ((negMs
                        - (System.currentTimeMillis() - negAt))
                        / 60000) + " menit"
                        + " | " + artistGateText(app)
                        + " | waktu=" + diagTime(
                        System.currentTimeMillis()));
                deliver(cb, "");
                return;
            }
        } catch (Throwable ignored) {}
        if (motionBlockedByDataSaver(app)) {
            recordArtistDiag(app, name, "photo",
                    "Foto: terpilih="
                    + (cachedUrl.isEmpty()
                    ? "YouTube Music" : "Apple Music")
                    + " | alasan=hemat data menahan lookup "
                    + "baru"
                    + (cachedUrl.isEmpty() ? ""
                    : ", cache Apple lama dipakai")
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            deliver(cb, cachedUrl);
            return;
        }
        synchronized (ARTIST_PHOTO_INFLIGHT) {
            List<Callback> waiting =
                    ARTIST_PHOTO_INFLIGHT.get(key);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            List<Callback> first = new ArrayList<>();
            first.add(cb);
            ARTIST_PHOTO_INFLIGHT.put(key, first);
        }
        final String fallback = cachedUrl;
        IO.execute(() -> {
            String url = "";
            try {
                url = fetchArtistPhoto(app, name, key, wanted);
            } catch (Throwable ignored) {}
            if (url.isEmpty()) url = fallback;
            List<Callback> waiting;
            synchronized (ARTIST_PHOTO_INFLIGHT) {
                waiting = ARTIST_PHOTO_INFLIGHT.remove(key);
            }
            if (waiting != null) {
                for (Callback w : waiting) deliver(w, url);
            }
        });
    }

    private static String fetchArtistPhoto(Context app, String name,
                                            String key,
                                            Set<String> wanted) {
        // Kandidat: [artistId, caseExact(1/0)] + bukti judul.
        LinkedHashMap<Long, Boolean> candidates =
                new LinkedHashMap<>();
        Map<Long, Set<String>> proofById = new HashMap<>();
        LinkedHashSet<String> countries = new LinkedHashSet<>();
        try {
            String gl = ContentLocale.gl();
            if (gl != null && gl.length() == 2) {
                countries.add(gl.toUpperCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        countries.addAll(Arrays.asList(
                "US", "ID", "KR", "JP", "GB"));
        countries.addAll(scriptCountries(name));
        boolean transientFail = false;
        boolean caseExactFound = false;
        StringBuilder diagCand = new StringBuilder();
        StringBuilder diagStores = new StringBuilder();
        for (String country : countries) {
            if (caseExactFound) break;
            String body = get("https://itunes.apple.com/search"
                    + "?term=" + enc(name)
                    + "&entity=musicArtist&limit=25&country="
                    + country, null, 256 * 1024);
            if (body == null || body.isEmpty()) {
                transientFail = true;
                continue;
            }
            JSONArray rs;
            try {
                rs = new JSONObject(body).optJSONArray("results");
            } catch (Throwable t) {
                transientFail = true;
                continue;
            }
            if (rs == null) { transientFail = true; continue; }
            for (int i = 0; i < rs.length(); i++) {
                JSONObject r = rs.optJSONObject(i);
                if (r == null) continue;
                String artistName = r.optString("artistName");
                if (!normRaw(artistName).equals(normRaw(name))) {
                    continue;
                }
                long aid = r.optLong("artistId");
                if (aid <= 0 || candidates.containsKey(aid)) {
                    continue;
                }
                Shares sh = sharesTitles(aid, wanted);
                if (!sh.ok) { transientFail = true; continue; }
                if (!sh.matched) continue;
                boolean caseExact = artistName.trim()
                        .equals(name.trim());
                candidates.put(aid, caseExact);
                proofById.put(aid, new HashSet<>(sh.appleTitles));
                if (diagCand.length() > 0) {
                    diagCand.append(", ");
                }
                diagCand.append(aid).append("@").append(country)
                        .append(caseExact
                        ? "(huruf-persis)" : "(huruf-beda)");
                if (caseExact) caseExactFound = true;
            }
        }
        if (candidates.isEmpty()) {
            // Kandidat 0 bukan bukti ketiadaan (pencarian
            // Apple berlubang): tanpa kunci negatif.
            recordArtistDiag(app, name, "photo",
                    "Foto: terpilih=YouTube Music | alasan="
                    + (transientFail
                    ? "pencarian kandidat gagal sementara"
                    : "tidak ada kandidat nama persis "
                    + "dengan bukti judul")
                    + " | kandidat=0"
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            return "";
        }
        // Huruf persis dulu, baru kandidat terbukti lain.
        List<Long> ordered = new ArrayList<>();
        for (Map.Entry<Long, Boolean> e : candidates.entrySet()) {
            if (Boolean.TRUE.equals(e.getValue())) {
                ordered.add(e.getKey());
            }
        }
        for (Map.Entry<Long, Boolean> e : candidates.entrySet()) {
            if (!Boolean.TRUE.equals(e.getValue())) {
                ordered.add(e.getKey());
            }
        }
        Diag diag = new Diag();
        String tok = appleToken(false, diag);
        if (tok.isEmpty()) {
            recordArtistDiag(app, name, "photo",
                    "Foto: terpilih=YouTube Music | alasan="
                    + "token katalog gagal"
                    + " | kandidat=" + diagCand
                    + " | token=" + diag.token
                    + " | " + artistGateText(app)
                    + " | waktu="
                    + diagTime(System.currentTimeMillis()));
            return "";
        }
        LinkedHashSet<String> stores = new LinkedHashSet<>();
        try {
            String gl = ContentLocale.gl();
            if (gl != null && gl.length() == 2) {
                stores.add(gl.toLowerCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        stores.addAll(Arrays.asList("id", "us", "kr", "jp", "gb"));
        boolean verifiedEmpty = false;
        boolean unknownStore = transientFail;
        for (Long aid : ordered) {
            for (String store : stores) {
                String url = "https://amp-api.music.apple.com"
                        + "/v1/catalog/" + store + "/artists/"
                        + aid + "?extend=editorialVideo";
                Http h = getHttpRetry(url, tok, 512 * 1024);
                if (diagStores.length() > 0) {
                    diagStores.append(", ");
                }
                diagStores.append(store).append("=")
                        .append(h.code);
                if (h.code == 429 || h.code == 0 || h.code >= 500) {
                    unknownStore = true;
                    continue;
                }
                if (h.code != 200) {
                    if (h.code != 404) unknownStore = true;
                    continue;
                }
                try {
                    JSONArray data = new JSONObject(h.body)
                            .optJSONArray("data");
                    JSONObject obj = data == null
                            || data.length() == 0 ? null
                            : data.optJSONObject(0);
                    JSONObject attrs = obj == null ? null
                            : obj.optJSONObject("attributes");
                    if (attrs == null) {
                        unknownStore = true;
                        continue;
                    }
                    if (!normRaw(attrs.optString("name"))
                            .equals(normRaw(name))) continue;
                    JSONObject art = attrs.optJSONObject("artwork");
                    String template = art == null ? ""
                            : art.optString("url");
                    if (template.isEmpty()) {
                        verifiedEmpty = true;
                        diagStores.append("(artwork-kosong)");
                        continue;
                    }
                    diagStores.append("(artwork-ada)");
                    String photo = template
                            .replace("{w}x{h}", "1200x1200")
                            .replace("{w}", "1200")
                            .replace("{h}", "1200")
                            .replace("{c}", "bb")
                            .replace("{f}", "jpg");
                    if (!isAppleHost(photo)) continue;
                    StringBuilder titles = new StringBuilder();
                    Set<String> proof = proofById.get(aid);
                    int n = 0;
                    if (proof != null) {
                        for (String t : proof) {
                            if (n++ >= 60) break;
                            if (titles.length() > 0) {
                                titles.append('\n');
                            }
                            titles.append(t);
                        }
                    }
                    if (staleWork()) return "";
                    prefs(app).edit()
                            .putString(key + ":url", photo)
                            .putLong(key + ":artistId", aid)
                            .putString(key + ":titles",
                                    titles.toString())
                            .putLong(key + ":at",
                                    System.currentTimeMillis())
                            .remove(key + ":negAt")
                            .remove(key + ":negMs")
                            .apply();
                    recordArtistDiag(app, name, "photo",
                            "Foto: terpilih=Apple Music"
                            + " | kandidat=" + diagCand
                            + " | artis-terpilih-id=" + aid
                            + " | bukti-judul="
                            + proofText(proof)
                            + " | storefront=" + diagStores
                            + " | artwork=ada"
                            + " | cache=tersimpan 7 hari"
                            + " | " + artistGateText(app)
                            + " | waktu=" + diagTime(
                            System.currentTimeMillis()));
                    return photo;
                } catch (Throwable t) {
                    unknownStore = true;
                }
            }
        }
        if (verifiedEmpty && !unknownStore
                && !staleWork()) {
            prefs(app).edit()
                    .putLong(key + ":negAt",
                            System.currentTimeMillis())
                    .putLong(key + ":negMs", NEG_DEFINITIVE_MS)
                    .apply();
        }
        recordArtistDiag(app, name, "photo",
                "Foto: terpilih=YouTube Music | alasan="
                + (verifiedEmpty && !unknownStore
                ? "artwork Apple terverifikasi kosong"
                : "artwork belum terbukti (gagal "
                + "sementara, dicoba lagi nanti)")
                + " | kandidat=" + diagCand
                + " | storefront=" + diagStores
                + " | artwork="
                + (verifiedEmpty ? "kosong" : "belum terbukti")
                + " | " + artistGateText(app)
                + " | waktu="
                + diagTime(System.currentTimeMillis()));
        return "";
    }

}
