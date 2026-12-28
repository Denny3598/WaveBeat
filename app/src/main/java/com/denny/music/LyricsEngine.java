package com.denny.music;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Native port of the WebView lyrics stack (index.html, "lyrics"
 * section). Provider priority is Denny's order, unchanged:
 *   lrc.red -> Better Lyrics -> LRCLIB -> LyricsPlus -> UNISON -> YouTube Music
 * (note: LRCLIB before LyricsPlus, exactly like fetchLyrics() in JS).
 *
 * Parses TTML (word timings + ttm:agent singer left/right), LRC
 * (incl. <mm:ss.xx> word tags) and LyricsPlus JSON. Results are
 * cached per videoId (successes only, like the JS which refetches
 * after a miss) and concurrent fetches for the same song are merged.
 */
public final class LyricsEngine {

    public static class Word {
        public int startMs;
        public int endMs;
        public String text = "";
        public Word() {}
        public Word(int startMs, int endMs, String text) {
            this.startMs = startMs; this.endMs = endMs; this.text = text;
        }
    }

    public static class Line {
        public int startMs;
        public int endMs;
        public String text = "";
        /** 1 = singer one (left), 2 = singer two (right). */
        public int singer = 1;
        /** Word timings, or null when the provider has none. */
        public List<Word> words;
        // v1.2.9: backing vocal (TTML ttm:role="x-bg"), rendered
        // as the small line under the main line like the Music
        // space; never merged into the main text/words.
        public String backingText = "";
        public List<Word> backingWords;
        public int backingStartMs;
        public int backingEndMs;
        public boolean hasBacking() {
            return backingText != null && !backingText.trim().isEmpty();
        }
        /** Main line's own end (sweep), backing excluded. */
        public int mainEndMs() {
            int end = endMs;
            if (words != null && !words.isEmpty()) {
                // v1.8.0: end maksimum kata, bukan kata
                // terakhir (kata sustained bukan-terakhir
                // dulu terpotong).
                int w = 0;
                for (Word x : words) w = Math.max(w, x.endMs);
                if (w > startMs) end = Math.min(end > startMs ? end : w, w);
            }
            return end > startMs ? end : effectiveEndMs();
        }
        /** When singing actually stops (for interlude gaps). */
        public int effectiveEndMs() {
            int end = endMs;
            if (words != null && !words.isEmpty()) {
                int w = 0;
                for (Word x : words) w = Math.max(w, x.endMs);
                if (w > startMs) end = Math.min(end > startMs ? end : w, w);
            }
            if (backingEndMs > startMs) end = Math.max(end, backingEndMs);
            return end;
        }
    }

    public static class Result {
        /** Synced lines, or null for plain-only lyrics. */
        public List<Line> lines;
        public String plain;
        public String source = "";
        public String sourceUrl = "";
        public String footer = "";
        public boolean hasLines() { return lines != null && !lines.isEmpty(); }
    }

    public interface Callback { void onResult(Result result); }

    private static final ExecutorService IO = Executors.newCachedThreadPool();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Result> CACHE = new ConcurrentHashMap<>();
    private static final Map<String, List<Callback>> IN_FLIGHT = new HashMap<>();
    // Per-thread: fetch dua lagu bersamaan tidak boleh
    // saling menimpa flag "tidak lengkap" satu sama lain.
    private static final ThreadLocal<Boolean> FETCH_INCOMPLETE =
            new ThreadLocal<>();
    // Sumber yang gagal karena jaringan/server (429/5xx/
    // timeout/putus), BUKAN karena liriknya memang tidak
    // ada. Kegagalan tidak pernah di-cache sebagai
    // "tidak tersedia": picker menampilkannya sebagai
    // gagal dimuat yang bisa dicoba lagi.
    private static final Map<String, Boolean> SOURCE_ERROR =
            new ConcurrentHashMap<>();
    // Hasil probe picker di-cache (Denny, 2026-12-28:
    // picker tidak boleh menanya ulang semua sumber tiap
    // dibuka, apalagi di jaringan lambat). Kosong diingat
    // 5 menit saja (dulu 30 menit: Better Lyrics lagu
    // Problem tertulis tidak tersedia lama padahal
    // liriknya ada, hanya cara bertanyanya yang meleset
    // kunci cache), gagal jaringan 2 menit; ketuk
    // "coba lagi" di picker memaksa probe ulang yang gagal.
    private static final Map<String, Long> SOURCE_PROBE_AT =
            new ConcurrentHashMap<>();
    private static final long PROBE_EMPTY_TTL_MS = 5 * 60 * 1000L;
    private static final long PROBE_ERROR_TTL_MS = 2 * 60 * 1000L;
    private static final ThreadLocal<Boolean> HTTP_ERROR =
            new ThreadLocal<>();

    /** True bila probe terakhir sumber ini gagal jaringan/
     *  server/timeout, bukan kosong beneran. */
    public static boolean sourceHadError(String videoId, String source) {
        return Boolean.TRUE.equals(
                SOURCE_ERROR.get((videoId == null ? "" : videoId)
                        + "|" + source));
    }

    private LyricsEngine() {}

    /**
     * Fetch lyrics off the main thread; callback runs on the main
     * thread with the Result, or null when no provider has lyrics.
     * Context is used for the signed-in YouTube Music fallback.
     */
    public static void fetch(Context ctx, InnerTube.Song song, Callback cb) {
        if (song == null || cb == null) {
            if (cb != null) MAIN.post(() -> cb.onResult(null));
            return;
        }
        String vid = song.videoId == null ? "" : song.videoId;
        // v1.6.7: cache otomatis tidak boleh menimpa pilihan
        // sumber Denny untuk lagu ini.
        String pref = NativeData.lyricSource(ctx, vid);
        Result cached = CACHE.get(vid);
        if (cached != null && !pref.isEmpty()
                && !pref.equals(cached.source)) cached = null;
        if (cached != null) {
            final Result hit = cached;
            MAIN.post(() -> cb.onResult(hit));
            return;
        }
        synchronized (IN_FLIGHT) {
            List<Callback> waiting = IN_FLIGHT.get(vid);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            waiting = new ArrayList<>();
            waiting.add(cb);
            IN_FLIGHT.put(vid, waiting);
        }
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        IO.execute(() -> {
            Result r = null;
            boolean incomplete = false;
            try {
                r = fetchSync(app, song);
                incomplete = Boolean.TRUE.equals(FETCH_INCOMPLETE.get());
                // Semua sumber kosong TAPI ada yang gagal
                // jaringan/server: itu bukan "lirik tidak
                // ada", coba sekali lagi sebelum menyerah.
                if (r == null && anySourceError(vid)) {
                    try { Thread.sleep(1200); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    r = fetchSync(app, song);
                    incomplete = Boolean.TRUE.equals(
                            FETCH_INCOMPLETE.get());
                }
            } catch (Throwable ignored) {}
            // v1.8.0: jangan timpa pilihan manual yang berubah
            // di tengah fetch; jangan cache hasil tidak lengkap.
            String prefNow = NativeData.lyricSource(app, vid);
            if (r != null && !incomplete
                    && (prefNow.isEmpty() || prefNow.equals(r.source))) {
                CACHE.put(vid, r);
            }
            final List<Callback> cbs;
            synchronized (IN_FLIGHT) { cbs = IN_FLIGHT.remove(vid); }
            if (cbs != null) {
                final Result out = r;
                MAIN.post(() -> {
                    for (Callback c : cbs) {
                        try { c.onResult(out); } catch (Throwable ignored) {}
                    }
                });
            }
        });
    }

    /** Baru saja terbukti kosong (server menjawab tidak
     *  ada), bukan gagal jaringan. Hanya untuk melewati
     *  tanya-ulang sesaat di rantai otomatis; picker
     *  memakai TTL-nya sendiri yang lebih panjang. */
    private static boolean emptyProbedFresh(String key) {
        if (Boolean.TRUE.equals(SOURCE_ERROR.get(key))) return false;
        Long at = SOURCE_PROBE_AT.get(key);
        return at != null
                && System.currentTimeMillis() - at < 2 * 60 * 1000L;
    }

    private static boolean anySourceError(String vid) {
        for (String src : SOURCES) {
            if (sourceHadError(vid, src)) return true;
        }
        return false;
    }

    /** Fetch without a Context (YouTube Music fallback runs signed-out). */
    public static void fetch(InnerTube.Song song, Callback cb) {
        fetch(null, song, cb);
    }

    /** Cached result for a videoId, or null. */
    public static Result cached(String videoId) {
        return videoId == null ? null : CACHE.get(videoId);
    }

    /** Cache yang menghormati pilihan sumber per lagu. */
    public static Result cached(Context ctx, String videoId) {
        Result r = cached(videoId);
        if (r == null) return null;
        String pref = NativeData.lyricSource(ctx, videoId);
        return pref.isEmpty() || pref.equals(r.source) ? r : null;
    }

    /**
     * v1.6.7 (Denny): sumber lirik diingat setelah mini bar
     * ditutup dibuka lagi. Akar lama pilihan hanya disimpan
     * di PlayerActivity, CACHE tetap hasil otomatis, jadi
     * buka lagi balik ke awal. Sekarang pilihan dipersist
     * per lagu + CACHE diganti hasil pilihan itu.
     */
    public static void rememberSource(Context ctx, String videoId,
                                      String source, Result result) {
        if (videoId == null || videoId.isEmpty()) return;
        NativeData.setLyricSource(ctx, videoId, source);
        if (usable(result)) {
            CACHE.put(videoId, result);
            SOURCE_CACHE.put(videoId + "|" + source, result);
            SOURCE_ERROR.remove(videoId + "|" + source);
            SOURCE_PROBE_AT.remove(videoId + "|" + source);
        }
    }

    /** Blocking fetch through the provider chain. Call off-main. */
    public static Result fetchSync(Context ctx, InnerTube.Song song) {
        FETCH_INCOMPLETE.set(false);
        if (song == null) return null;
        Result r;
        // Pilihan sumber Denny untuk lagu ini didahulukan;
        // kalau sumber itu kini kosong, rantai otomatis jalan.
        String pref = NativeData.lyricSource(ctx, song.videoId);
        if (!pref.isEmpty()) {
            r = fetchSourceSync(ctx, song, pref);
            if (usable(r)) return r;
        }
        // v1.7.9 (Denny: sinkron kata per kata rusak di
        // v1.7.8): ranking balapan v1.7.8 bisa memilih sumber
        // di bawah urutan Denny yang timing-nya bergeser,
        // dan menunggu SEMUA sumber (s.d. 15 dtk) membuat
        // lirik telat. Sekarang sumber tetap ditanya
        // bersamaan (cepat), tapi pemenang = urutan ketat
        // Denny (lrc.red > Better Lyrics > LRCLIB >
        // LyricsPlus > UNISON > YouTube Music) seperti sebelum
        // v1.7.8; sumber bawah hanya dipakai bila yang di
        // atasnya kosong. Hasil sumber bawah yang sudah
        // terlanjur jalan tetap masuk SOURCE_CACHE.
        java.util.Map<String, Result> all =
                new java.util.concurrent.ConcurrentHashMap<>();
        java.util.List<java.util.concurrent.Future<?>> fs = new ArrayList<>();
        // 2026-12-28 audit: sumber yang baru saja (<2 mnt)
        // terbukti kosong (server menjawab, bukan gagal
        // jaringan) tidak ditanya ulang di rantai otomatis
        // -- dulu pass retry fetch() dan buka-ulang player
        // menembak ulang SEMUA varian sumber kosong,
        // berebut bandwidth jaringan lambat dengan sumber
        // yang gagal dan memang perlu dicoba lagi. Sumber
        // gagal jaringan TIDAK pernah dilewati di sini.
        boolean[] skippedEmpty = new boolean[SOURCES.length];
        String vid = song.videoId == null ? "" : song.videoId;
        for (int i = 0; i < SOURCES.length; i++) {
            String src = SOURCES[i];
            String key = vid + "|" + src;
            boolean cachedHit = SOURCE_CACHE.containsKey(key);
            if (!cachedHit && emptyProbedFresh(key)) {
                skippedEmpty[i] = true;
                fs.add(null);
                continue;
            }
            // YouTube Music ditunda (lihat loop di bawah):
            // payload next-nya 21-24 KB (terbukti live
            // 2026-12-28, tidak ter-gzip) hanya untuk lirik
            // plain prioritas terakhir; menembaknya bersamaan
            // di jaringan 2,91 KB/s mencuri bandwidth sumber
            // synced di atasnya. Picker tetap memprobe semua.
            if (i == SOURCES.length - 1 && !cachedHit) {
                fs.add(null);
                continue;
            }
            fs.add(IO.submit(() -> {
                Result x = fetchSourceSync(ctx, song, src);
                if (usable(x)) all.put(src, x);
            }));
        }
        // v1.10.0: tunggu dengan tenggat total 12 dtk, bukan
        // 12 dtk per sumber berurutan. Terbukti Better Lyrics
        // bisa menggantung >20 dtk saat kena rate-limit;
        // dulu itu menahan hasil LRCLIB/LyricsPlus yang sudah
        // datang dalam 1 dtk sampai layar terlihat "tidak
        // ada". Sekarang: urutan Denny tetap ketat, tapi bila
        // sumber atas belum menjawab setelah 5 dtk dan sumber
        // bawah sudah punya lirik synced, yang bawah dipakai
        // dulu (tidak dikunci di CACHE -- buka berikut sumber
        // atas dicoba lagi, hasil bawah tetap di SOURCE_CACHE).
        // 2026-12-28 (jaringan Denny teramati 2,91 KB/s):
        // bila pada 12 dtk BELUM ada hasil apa pun, tenggat
        // diperpanjang sampai 30 dtk sebelum menyerah --
        // file lirik puluhan KB di jaringan selambat itu
        // memang belum selesai, bukan tidak ada. Bila sudah
        // ada hasil bawah/plain, perilaku 12 dtk tidak
        // berubah supaya lirik tidak makin telat tampil.
        long startMs = System.currentTimeMillis();
        Result plainFallback = null;
        while (true) {
            long elapsed = System.currentTimeMillis() - startMs;
            // Jalankan YouTube Music hanya bila belum ada
            // hasil apa pun dari 5 sumber atas dan mereka
            // sudah selesai, atau sudah 10 dtk belum ada
            // hasil (jaringan lambat: plain YTM mulai
            // diunduh selagi sumber atas masih berjuang,
            // tenggat 30 dtk di bawah yang menampungnya).
            int last = SOURCES.length - 1;
            if (fs.get(last) == null && !skippedEmpty[last]) {
                boolean anyUsable = false;
                for (Result y : all.values()) {
                    if (usable(y)) { anyUsable = true; break; }
                }
                boolean topDone = true;
                for (int i = 0; i < last; i++) {
                    if (!skippedEmpty[i]
                            && (fs.get(i) == null
                                || !fs.get(i).isDone())) {
                        topDone = false;
                        break;
                    }
                }
                if (!anyUsable && (topDone || elapsed >= 10000)) {
                    String src = SOURCES[last];
                    fs.set(last, IO.submit(() -> {
                        Result x = fetchSourceSync(ctx, song, src);
                        if (usable(x)) all.put(src, x);
                    }));
                }
            }
            boolean pending = false;
            plainFallback = null;
            for (int i = 0; i < SOURCES.length; i++) {
                boolean done = skippedEmpty[i]
                        || (fs.get(i) != null && fs.get(i).isDone());
                if (!done) {
                    // Tinggal YTM yang belum jalan dan sudah
                    // ada plain dari sumber di atasnya: plain
                    // YTM tidak akan mengalahkan plain itu,
                    // jangan menunggu tenggat untuknya.
                    if (i == last && plainFallback != null) {
                        return plainFallback;
                    }
                    // Sumber atas masih jalan: cari synced
                    // terbaik di bawahnya yang sudah datang.
                    Result lower = null;
                    for (int j = i + 1; j < SOURCES.length; j++) {
                        Result y = all.get(SOURCES[j]);
                        if (usable(y) && y.hasLines()) { lower = y; break; }
                    }
                    if (lower != null && elapsed >= 5000) {
                        FETCH_INCOMPLETE.set(true);
                        return lower;
                    }
                    if (elapsed >= 12000) {
                        if (lower != null) {
                            FETCH_INCOMPLETE.set(true);
                            return lower;
                        }
                        // Plain di bawah sumber yang timeout
                        // tetap lebih baik daripada kosong.
                        for (int j = i + 1; j < SOURCES.length; j++) {
                            Result y = all.get(SOURCES[j]);
                            if (usable(y)) {
                                FETCH_INCOMPLETE.set(true);
                                return y;
                            }
                        }
                        if (plainFallback != null) {
                            FETCH_INCOMPLETE.set(true);
                            return plainFallback;
                        }
                        // Belum ada hasil apa pun: jaringan
                        // lambat diberi waktu sampai 30 dtk.
                        if (elapsed >= 30000) {
                            FETCH_INCOMPLETE.set(true);
                            return null;
                        }
                    }
                    pending = true;
                    break;
                }
                Result x = all.get(SOURCES[i]);
                if (usable(x)) {
                    // v1.8.0: lirik synced (kata/baris)
                    // mengalahkan plain dari sumber di
                    // atasnya; plain hanya bila tidak ada
                    // synced sama sekali. Urutan Denny tetap
                    // di antara yang synced.
                    if (x.hasLines()) return x;
                    if (plainFallback == null) plainFallback = x;
                }
            }
            if (!pending) return plainFallback;
            try { Thread.sleep(100); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return plainFallback;
            }
        }
    }


    public static final String[] SOURCES = {"lrc.red", "Better Lyrics",
            "LRCLIB", "LyricsPlus", "UNISON", "YouTube Music"};
    private static final Map<String, Result> SOURCE_CACHE =
            new ConcurrentHashMap<>();

    public interface SourcesCallback {
        void onSources(java.util.Map<String, Result> available);
    }

    /** Probe every provider in parallel (v1.4.5 source picker). */
    public static void fetchAllSources(Context ctx, InnerTube.Song song,
                                       SourcesCallback cb) {
        fetchAllSources(ctx, song, false, cb);
    }

    /**
     * Probe picker dengan cache hasil (2026-12-28): sumber
     * yang baru saja terbukti kosong/gagal tidak ditanya
     * ulang saat picker dibuka lagi; hanya ketuk "coba
     * lagi" (retryFailed) yang memaksa probe ulang sumber
     * yang gagal. Tenggat 15 dtk seperti sebelumnya bila
     * sudah ada sumber tersedia; bila belum ada satu pun
     * (jaringan lambat), diperpanjang sampai 35 dtk.
     */
    public static void fetchAllSources(Context ctx, InnerTube.Song song,
                                       boolean retryFailed,
                                       SourcesCallback cb) {
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        IO.execute(() -> {
            java.util.Map<String, Result> out =
                    new java.util.LinkedHashMap<>();
            java.util.List<java.util.concurrent.Future<?>> fs =
                    new ArrayList<>();
            String vid = song == null || song.videoId == null
                    ? "" : song.videoId;
            for (String src : SOURCES) {
                String key = vid + "|" + src;
                Result cached = SOURCE_CACHE.get(key);
                if (cached != null) {
                    synchronized (out) { out.put(src, cached); }
                    fs.add(null);
                    continue;
                }
                boolean failedBefore =
                        Boolean.TRUE.equals(SOURCE_ERROR.get(key));
                Long probedAt = SOURCE_PROBE_AT.get(key);
                long ttl = failedBefore
                        ? PROBE_ERROR_TTL_MS : PROBE_EMPTY_TTL_MS;
                boolean fresh = probedAt != null
                        && System.currentTimeMillis() - probedAt < ttl;
                if (fresh && !(retryFailed && failedBefore)) {
                    // Hasil probe terakhir masih berlaku:
                    // tidak menanya server lagi.
                    fs.add(null);
                    continue;
                }
                fs.add(IO.submit(() -> {
                    Result r = fetchSourceSync(app, song, src);
                    if (usable(r)) synchronized (out) { out.put(src, r); }
                }));
            }
            long startMs = System.currentTimeMillis();
            while (true) {
                boolean pending = false;
                for (java.util.concurrent.Future<?> f : fs) {
                    if (f != null && !f.isDone()) pending = true;
                }
                if (!pending) break;
                long elapsed = System.currentTimeMillis() - startMs;
                boolean anyAvailable;
                synchronized (out) { anyAvailable = !out.isEmpty(); }
                if (elapsed >= 15000 && anyAvailable) break;
                if (elapsed >= 35000) break;
                try { Thread.sleep(100); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            for (int i = 0; i < fs.size(); i++) {
                java.util.concurrent.Future<?> f = fs.get(i);
                // Belum menjawab sampai tenggat = gagal
                // dimuat (bisa dicoba lagi), bukan tidak
                // tersedia. Hasil telat yang akhirnya datang
                // tetap masuk SOURCE_CACHE dan membersihkan
                // tanda ini di fetchSourceSync.
                if (f != null && !f.isDone()) {
                    String key = vid + "|" + SOURCES[i];
                    SOURCE_ERROR.put(key, true);
                    SOURCE_PROBE_AT.put(key,
                            System.currentTimeMillis());
                }
            }
            java.util.Map<String, Result> ordered =
                    new java.util.LinkedHashMap<>();
            synchronized (out) {
                for (String src : SOURCES)
                    if (out.containsKey(src)) {
                        ordered.put(src, out.get(src));
                    }
            }
            MAIN.post(() -> cb.onSources(ordered));
        });
    }

    // Satu fetch per lagu+sumber pada satu waktu (audit
    // 2026-12-28): dulu tenggat fetchSync/picker yang
    // habis membiarkan fetch lama tetap jalan, lalu buka
    // ulang player/picker/retry menembak fetch KEDUA yang
    // sama persis -- di jaringan lambat keduanya berebut
    // bandwidth dan sama-sama tidak selesai. Sekarang
    // pemanggil berikutnya ikut menunggu fetch yang
    // sedang jalan itu.
    private static final Map<String,
            java.util.concurrent.Future<Result>> SOURCE_IN_FLIGHT =
            new ConcurrentHashMap<>();

    public static Result fetchSourceSync(Context ctx, InnerTube.Song song,
                                         String source) {
        String key = (song == null ? "" : song.videoId) + "|" + source;
        Result c = SOURCE_CACHE.get(key);
        if (c != null) {
            SOURCE_ERROR.remove(key);
            SOURCE_PROBE_AT.remove(key);
            return c;
        }
        java.util.concurrent.FutureTask<Result> mine =
                new java.util.concurrent.FutureTask<>(
                        () -> fetchSourceUncached(ctx, song, source, key));
        java.util.concurrent.Future<Result> running =
                SOURCE_IN_FLIGHT.putIfAbsent(key, mine);
        if (running == null) {
            running = mine;
            mine.run();
        }
        Result r = null;
        try {
            r = running.get();
        } catch (Exception ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } finally {
            if (running == mine) SOURCE_IN_FLIGHT.remove(key, mine);
        }
        // Thread yang ikut menunggu tidak melihat flag
        // HTTP_ERROR thread pemilik fetch; cerminkan dari
        // tanda error sumbernya supaya picker/retry tetap
        // membedakan gagal jaringan dari kosong beneran.
        if (!usable(r)
                && Boolean.TRUE.equals(SOURCE_ERROR.get(key))) {
            HTTP_ERROR.set(true);
        }
        return r;
    }

    private static Result fetchSourceUncached(Context ctx,
            InnerTube.Song song, String source, String key) {
        Result r = null;
        boolean failed = false;
        HTTP_ERROR.set(false);
        try {
            switch (source) {
                case "lrc.red": r = providerLrcRed(song); break;
                case "Better Lyrics": r = providerBetterLyrics(song); break;
                case "LRCLIB": r = providerLrclib(song); break;
                case "LyricsPlus": r = providerLyricsPlus(song); break;
                case "UNISON": r = providerUnison(song); break;
                default: r = providerYtm(ctx, song); break;
            }
        } catch (Exception ignored) { failed = true; }
        if (usable(r)) {
            SOURCE_CACHE.put(key, r);
            SOURCE_ERROR.remove(key);
            SOURCE_PROBE_AT.remove(key);
        } else if (failed || Boolean.TRUE.equals(HTTP_ERROR.get())) {
            SOURCE_ERROR.put(key, true);
            SOURCE_PROBE_AT.put(key, System.currentTimeMillis());
        } else {
            SOURCE_ERROR.remove(key);
            SOURCE_PROBE_AT.put(key, System.currentTimeMillis());
        }
        return r;
    }

    private static boolean usable(Result r) {
        return r != null && (r.hasLines()
                || (r.plain != null && !r.plain.trim().isEmpty()));
    }

    // ---- providers (faithful ports of the JS) --------------------------------

    /**
     * v1.6.6 (Denny: liriknya ada tapi tampil tidak tersedia,
     * NEON/A2O): akar lama hanya search q=judul -- NEON tidak
     * masuk 24 hasil pertama (Neon Trees dll), padahal lagunya
     * ada sebagai "NEON / A2O & A2O LITE". Sekarang cari juga
     * q=artis dan q=album, matching artis fleksibel (satu sisi
     * memuat sisi lain / token bersama), judul persis +
     * durasi dekat tetap wajib supaya tidak salah lagu.
     */
    private static Result providerLrcRed(InnerTube.Song song) throws Exception {
        String title = cleanTitle(song.title), artist = cleanArtist(song.artist);
        String na = normText(artist);
        List<String> queries = new ArrayList<>();
        queries.add(title);
        // v1.10.0: q="judul artis" mempersempit hasil judul
        // umum (terbukti Prince Ali/CLIK CLAK/Light Switch
        // langsung ketemu); q=judul saja tetap pertama.
        if (!artist.isEmpty() && !artist.equalsIgnoreCase(title)) {
            queries.add(title + " " + artist);
            queries.add(artist);
        }
        // Judul dwibahasa "뛰어(JUMP)": q judul penuh dan
        // q artis tidak menemukan apa-apa di lrc.red
        // (terbukti live 2026-12-28), q="JUMP" menemukan
        // BLACKPINK durasi persis. Tambah segmen kurung
        // (+artis) sebagai query; gerbang judul/artis/
        // durasi di bawah tetap ketat.
        String altSeg = altTitleSegment(title);
        if (!altSeg.isEmpty()
                && !altSeg.equalsIgnoreCase(title)) {
            // Query memakai segmen aslinya (kapitalisasi
            // tidak penting untuk search), bukan norm.
            String segRaw = bracketSegmentRaw(title);
            if (!segRaw.isEmpty()) {
                queries.add(segRaw);
                if (!artist.isEmpty()) {
                    queries.add(segRaw + " " + artist);
                }
            }
        }
        if (song.album != null && !song.album.trim().isEmpty()
                && !song.album.equalsIgnoreCase(title)) {
            queries.add(cleanTitle(song.album));
        }
        // v1.10.0: kumpulkan SEMUA kandidat lolos gerbang
        // ketat lalu pilih skor terbaik (album sama + durasi
        // terdekat), bukan yang pertama lewat -- versi live
        // berdurasi mirip tidak boleh menang dari studio.
        // Paginasi search.json memakai &after=<next>
        // (terbukti live: next="p24" -> &after=p24 halaman
        // berikut); dulu hanya 24 hasil pertama yang dilihat.
        JSONObject hit = null;
        int hitScore = Integer.MIN_VALUE;
        boolean hitArtistExact = false;
        double hitDurDiff = Double.MAX_VALUE;
        // Kandidat lolos gerbang lain sebagai cadangan:
        // TTML kandidat terbaik bisa 404/parse gagal
        // padahal versi album lain yang sama persis ada.
        java.util.List<JSONObject> candHits = new ArrayList<>();
        java.util.List<Integer> candScores = new ArrayList<>();
        int pagesLeft = 8;
        Map<String, String> cursors = new HashMap<>();
        for (int round = 0; round < 3 && pagesLeft > 0; round++) {
            for (String q : queries) {
                if (pagesLeft <= 0) break;
                // Halaman lanjutan hanya untuk q=judul dan
                // q=artis; q gabungan/album cukup halaman 1.
                if (round > 0 && !q.equals(title)
                        && !q.equals(artist)) continue;
                if (round > 0 && hit != null
                        && hitScore >= 100) break;
                String cursor = cursors.get(q);
                if (round > 0 && (cursor == null || cursor.isEmpty()
                        || "null".equals(cursor))) continue;
                String url = "https://lrc.red/search.json?q=" + enc(q)
                        + (round == 0 ? "" : "&after=" + enc(cursor));
                pagesLeft--;
                HttpResult r = http("GET", url,
                        headers("User-Agent", "MusicDenny/1.0"), null);
                if (r.status != 200) continue;
                JSONObject root = new JSONObject(r.body);
                cursors.put(q, root.optString("next"));
                JSONArray hits = root.optJSONArray("hits");
                if (hits == null) continue;
                for (int i = 0; i < hits.length(); i++) {
                    JSONObject x = hits.optJSONObject(i);
                    if (x == null) continue;
                    // Segmen kurung dibuang: "Prince Ali
                    // (『アラジン』より)" == "Prince Ali"
                    // (normText unicode kini mempertahankan
                    // huruf Jepang di dalam kurung itu).
                    if (!titleMatches(x.optString("title"), song)) {
                        continue;
                    }
                    double dur = x.optDouble("duration");
                    boolean albumOk = albumMatches(
                            x.optString("album"), song);
                    // Durasi longgar (<=15 dtk) hanya bila
                    // album persis sama: durasi video YTM
                    // bisa lebih panjang dari versi audio
                    // (intro), judul+artis+album tetap ketat.
                    boolean durOk = durationMatches(dur, song)
                            || (albumOk && song.durationSec > 0
                                && dur > 0 && Math.abs(dur
                                    - song.durationSec) <= 15);
                    if (!durOk) continue;
                    String hitArtist = normText(
                            cleanArtist(x.optString("artist")));
                    boolean artistOk = artistMatches(hitArtist, na)
                            // v1.10.0 (terbukti Teh Hijau):
                            // artis di lrc.red "トゥルス"
                            // (katakana Tulus) tidak akan
                            // pernah sama token dengan "tulus".
                            // Beda aksara diterima hanya bila
                            // judul persis + durasi dekat +
                            // album cocok, jadi lagu orang
                            // lain berjudul sama tidak lolos.
                            || (scriptMismatch(hitArtist, na)
                                && albumOk
                                && durationMatches(dur, song));
                    if (!artistOk) continue;
                    int score = (albumOk ? 100 : 0)
                            - (versionMismatch(
                                    x.optString("title"), song)
                                ? 150 : 0)
                            - (song.durationSec > 0 && dur > 0
                                ? (int) Math.abs(dur
                                    - song.durationSec) : 0);
                    if (score > hitScore) {
                        hitScore = score;
                        hit = x;
                        hitArtistExact = artistMatches(hitArtist, na);
                        hitDurDiff = song.durationSec > 0 && dur > 0
                                ? Math.abs(dur - song.durationSec)
                                : Double.MAX_VALUE;
                    }
                    String isrcX = x.optString("isrc");
                    if (!isrcX.isEmpty()) {
                        boolean dup = false;
                        for (JSONObject o : candHits) {
                            if (isrcX.equals(o.optString("isrc"))) {
                                dup = true; break;
                            }
                        }
                        if (!dup) {
                            candHits.add(x);
                            candScores.add(score);
                        }
                    }
                }
                // Album sama + durasi selisih <=3 dtk: sudah
                // pasti versi yang benar, berhenti mencari.
                if (hit != null && hitScore >= 97) break;
            }
            if (hit != null && hitScore >= 95) break;
            // Kandidat judul persis + artis persis + durasi
            // selisih <=2 dtk sudah pasti lagu yang benar
            // walau albumnya beda edisi (single vs EP,
            // terbukti Gnarly: album YTM "Gnarly", lrc.red
            // "BEAUTIFUL CHAOS - EP"). Dulu paginasi lanjut
            // sampai 8 halaman search mengejar album yang
            // tidak ada, membuang bandwidth jaringan lambat
            // sebelum TTML-nya sendiri diunduh.
            if (hit != null && hitArtistExact
                    && hitDurDiff <= 2) break;
        }
        if (hit == null || candHits.isEmpty()) return null;
        // Urut skor menurun, coba maks 3 kandidat terbaik.
        java.util.List<Integer> order = new ArrayList<>();
        for (int i = 0; i < candHits.size(); i++) order.add(i);
        Collections.sort(order,
                (a, b) -> candScores.get(b) - candScores.get(a));
        int tried = 0;
        for (int idx : order) {
            if (tried++ >= 3) break;
            String isrc = candHits.get(idx).optString("isrc");
            HttpResult t = http("GET",
                    "https://lrc.red/s/" + isrc + ".ttml",
                    headers("User-Agent", "MusicDenny/1.0"), null);
            if (t.status != 200) continue;
            List<Line> lines = parseTtml(t.body);
            if (!timingSane(lines, song)) continue;
            Result res = new Result();
            res.lines = lines;
            res.source = "lrc.red";
            res.sourceUrl = "https://lrc.red/s/" + isrc;
            return res;
        }
        return null;
    }

    /** Artis ketat: semua token berarti sisi pendek harus ada
     *  di sisi lain ("a2o" cocok "a2o a2o lite", "justice"
     *  cocok "justice connan mockasin"), bukan satu token
     *  umum saja yang bisa menarik lagu orang lain. */
    private static boolean artistMatches(String hitArtist, String want) {
        if (want.isEmpty() || hitArtist.isEmpty()) return want.isEmpty();
        if (hitArtist.equals(want)) return true;
        java.util.Set<String> hit = significantTokens(hitArtist);
        java.util.Set<String> req = significantTokens(want);
        if (hit.isEmpty() || req.isEmpty()) return false;
        return hit.containsAll(req) || req.containsAll(hit);
    }

    private static java.util.Set<String> significantTokens(String s) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String tok : s.split(" ")) {
            if (tok.length() < 2 || tok.equals("the")
                    || tok.equals("and") || tok.equals("feat")
                    || tok.equals("featuring") || tok.equals("topic")) {
                continue;
            }
            out.add(tok);
        }
        return out;
    }

    /** Judul ketat (v1.10.0 diperketat): persis
     *  ternormalisasi setelah segmen kurung dibuang, atau
     *  judul lagu YTM berawalan "Artis - ". Aturan lama
     *  frasa-memuat meloloskan judul beda seperti
     *  "Teh Hijau Dulu" untuk lagu "Teh Hijau" (keluhan
     *  Denny lirik beda judul) -- sekarang tidak lolos.
     *  "Prince Ali (『アラジン』より)" tetap lolos karena
     *  segmen kurungnya dibuang, "Light Switch (Acoustic)"
     *  lolos judulnya tapi tetap dijaga artis+durasi. */
    private static boolean titleMatches(String hitTitle,
                                        InnerTube.Song song) {
        String hit = normText(stripBracketed(cleanTitle(hitTitle)));
        String wantRaw = cleanTitle(song.title);
        String want = normText(stripBracketed(wantRaw));
        if (hit.isEmpty() || want.isEmpty()) return false;
        if (hit.equals(want)) return true;
        // "Tulus - Teh Hijau" (judul video) vs "Teh Hijau".
        String artist = normText(cleanArtist(song.artist));
        if (!artist.isEmpty()
                && want.equals(artist + " " + hit)) {
            return true;
        }
        // Judul dwibahasa (terbukti live 2026-12-28):
        // YTM "뛰어(JUMP)" -- UNISON/lrc.red menyimpan
        // judulnya "JUMP" saja, dan hasil UNISON yang
        // benar (lookup videoId, artis+album persis)
        // dulu ditolak gerbang ini. Segmen kurung yang
        // persis sama diterima sebagai judul alternatif,
        // kecuali segmen penanda versi (Acoustic/Live/
        // Remix/dll) yang bukan judul. Artis+durasi
        // tetap dijaga pemanggil, jadi judul beda lagu
        // tetap tidak lolos.
        String altWant = altTitleSegment(wantRaw);
        if (!altWant.isEmpty() && hit.equals(altWant)) return true;
        String altHit = altTitleSegment(cleanTitle(hitTitle));
        return !altHit.isEmpty() && want.equals(altHit);
    }

    /** Segmen kurung judul yang layak jadi judul
     *  alternatif ternormalisasi, atau "" bila tidak ada /
     *  hanya penanda versi. */
    private static String altTitleSegment(String title) {
        if (title == null) return "";
        Matcher m = Pattern.compile("[\\(\\[]([^)\\]]+)[\\)\\]]")
                .matcher(title);
        while (m.find()) {
            String seg = normText(m.group(1));
            if (seg.length() < 3) continue;
            if (seg.contains("acoustic") || seg.contains("live")
                    || seg.contains("remix")
                    || seg.contains("instrumental")
                    || seg.contains("karaoke")
                    || seg.contains("version")
                    || seg.contains("official")
                    || seg.contains("feat")
                    || seg.contains("sped")
                    || seg.contains("slowed")
                    || seg.equals("single") || seg.equals("ep")) {
                continue;
            }
            return seg;
        }
        return "";
    }

    /** Judul hasil berpenanda versi (Acoustic/Live/Remix/
     *  dll) yang tidak ada di judul lagu: versi lain,
     *  bukan versi yang diminta. Terbukti Light Switch:
     *  entri "(Acoustic)" albumnya terhitung cocok
     *  ("Light Switch (Acoustic) - Single") sehingga
     *  skornya mengalahkan versi studio. Diberi penalti
     *  besar di pemilihan kandidat, tapi tetap boleh
     *  jadi cadangan bila hanya itu yang ada. */
    private static boolean versionMismatch(String hitTitle,
                                           InnerTube.Song song) {
        if (hitTitle == null) return false;
        String want = normText(cleanTitle(song.title));
        Matcher m = Pattern.compile("[\\(\\[]([^)\\]]+)[\\)\\]]")
                .matcher(hitTitle);
        String[] marks = {"acoustic", "live", "remix",
                "instrumental", "karaoke", "sped", "slowed",
                "demo", "reprise"};
        while (m.find()) {
            String seg = normText(m.group(1));
            for (String mark : marks) {
                if (seg.contains(mark) && !want.contains(mark)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Isi segmen kurung judul-alternatif pertama apa
     *  adanya (penanda versi dilewati), atau "". */
    private static String bracketSegmentRaw(String s) {
        if (s == null) return "";
        Matcher m = Pattern.compile("[\\(\\[]([^)\\]]+)[\\)\\]]")
                .matcher(s);
        while (m.find()) {
            String seg = m.group(1).trim();
            if (!altTitleSegment("(" + seg + ")").isEmpty()) {
                return seg;
            }
        }
        return "";
    }

    /** Buang segmen (...) dan [...] beserta isinya. */
    private static String stripBracketed(String s) {
        if (s == null) return "";
        return s.replaceAll("\\([^)]*\\)", " ")
                .replaceAll("\\[[^\\]]*\\]", " ").trim();
    }

    /** Album cocok: persis ternormalisasi, atau satu sisi
     *  adalah sisi lain + ekor "single"/"ep" (album YTM
     *  "Teh Hijau" vs lrc.red "Teh Hijau - Single"). */
    private static boolean albumMatches(String hitAlbum,
                                        InnerTube.Song song) {
        if (song.album == null || song.album.trim().isEmpty()
                || hitAlbum == null || hitAlbum.trim().isEmpty()) {
            return false;
        }
        String hit = normText(stripBracketed(cleanTitle(hitAlbum)));
        String want = normText(stripBracketed(cleanTitle(song.album)));
        if (hit.isEmpty() || want.isEmpty()) return false;
        if (hit.equals(want)) return true;
        return hit.equals(want + " single")
                || hit.equals(want + " ep")
                || want.equals(hit + " single")
                || want.equals(hit + " ep");
    }

    /** Satu sisi aksara Latin, sisi lain bukan (katakana,
     *  Hangul, Han): token tidak akan pernah sama walau
     *  artisnya sama. Pemanggil wajib menambah penjaga
     *  judul persis + durasi + album. */
    private static boolean scriptMismatch(String a, String b) {
        return hasLatin(a) != hasLatin(b)
                && !a.trim().isEmpty() && !b.trim().isEmpty();
    }

    private static boolean hasLatin(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                return true;
            }
        }
        return false;
    }

    /** Artis pertama dari "A & B" / "A, B" / "A feat. B". */
    private static String firstArtist(String artist) {
        if (artist == null) return "";
        String a = cleanArtist(artist);
        String[] parts = a.split("\\s*(?:&|,|\\bfeat\\.?\\b"
                + "|\\bfeaturing\\b|\\bwith\\b)\\s*");
        return parts.length > 0 ? parts[0].trim() : a;
    }

    private static boolean durationMatches(double hitDur,
                                           InnerTube.Song song) {
        return song.durationSec <= 0 || hitDur <= 0
                || Math.abs(hitDur - song.durationSec) <= 4;
    }

    /** Validasi metadata hasil provider bila provider
     *  mengembalikan judul/artis/durasi. Bila field tidak
     *  ada, query persis judul+artis+durasi yang menjaga. */
    private static boolean metadataMatches(JSONObject data,
                                           InnerTube.Song song) {
        if (data == null) return false;
        String t = firstNonEmpty(data, "song", "title", "trackName",
                "track_name", "name");
        String a = firstNonEmpty(data, "artist", "artistName",
                "artist_name", "artists");
        double d = data.optDouble("duration", 0);
        if (d <= 0) d = data.optDouble("durationSec", 0);
        // v1.10.0: LyricsPlus menaruh judul/artis di objek
        // "metadata" bersarang -- dulu tidak pernah dicek,
        // jadi lirik beda judul bisa lolos dari provider
        // itu. Sumber QQ di LyricsPlus tidak membawa
        // judul/artis; query persis yang menjaga di sana.
        JSONObject meta = data.optJSONObject("metadata");
        if (meta != null) {
            if (t.isEmpty()) {
                t = firstNonEmpty(meta, "song", "title", "trackName",
                        "track_name", "name");
            }
            if (a.isEmpty()) {
                a = firstNonEmpty(meta, "artist", "artistName",
                        "artist_name", "artists");
            }
            if (d <= 0) d = meta.optDouble("duration", 0);
        }
        if (!t.isEmpty() && !titleMatches(t, song)) return false;
        if (!a.isEmpty()) {
            String hitArtist = normText(cleanArtist(a));
            String wantArtist = normText(cleanArtist(song.artist));
            boolean ok = artistMatches(hitArtist, wantArtist)
                    // Beda aksara (katakana Tulus) hanya bila
                    // judul terbukti persis dari metadata ini.
                    || (scriptMismatch(hitArtist, wantArtist)
                        && !t.isEmpty() && titleMatches(t, song));
            if (!ok) return false;
        }
        if (d > 10000) d = d / 1000.0; // milidetik
        return durationMatches(d, song);
    }

    private static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k);
            if (v != null && !v.trim().isEmpty()) return v;
        }
        return "";
    }

    /** Timing hasil tidak boleh jauh melewati durasi lagu:
     *  tanda kuat lirik lagu lain/versi lain. */
    private static boolean timingSane(List<Line> lines,
                                      InnerTube.Song song) {
        if (lines == null || lines.isEmpty()) return false;
        if (song.durationSec <= 0) return true;
        int lastEnd = 0;
        for (Line l : lines) lastEnd = Math.max(lastEnd,
                l.effectiveEndMs());
        return lastEnd <= (song.durationSec + 15) * 1000;
    }

    /**
     * Artis featuring dari judul "(feat. X)" / artis
     * "A feat. X", atau "". cleanTitle/cleanArtist
     * membuangnya, padahal kunci cache Better Lyrics
     * kadang memakai artis lengkapnya (terbukti live
     * 2026-12-28: "Left and Right" hanya 200 dengan
     * a="Charlie Puth & Jung Kook" + album, 401 dengan
     * a="Charlie Puth" saja; sebaliknya "Problem" hanya
     * 200 dengan a="Ariana Grande" saja). Jadi kedua
     * bentuk wajib ditanya.
     */
    private static String featuredArtist(InnerTube.Song song) {
        String[] srcs = {song.title, song.artist};
        Pattern pat = Pattern.compile(
                "\\b(?:feat\\.?|ft\\.?|featuring)\\s+"
                        + "([^\\)\\],]+)",
                Pattern.CASE_INSENSITIVE);
        for (String src : srcs) {
            if (src == null) continue;
            Matcher m = pat.matcher(src);
            if (m.find()) {
                String f = cleanArtist(m.group(1)).trim();
                if (!f.isEmpty()) return f;
            }
        }
        return "";
    }

    private static Result providerBetterLyrics(InnerTube.Song song) throws Exception {
        // API ini cache-first: tanpa API key hanya query
        // yang persis sama dengan kunci cache yang dijawab,
        // sisanya 401. Kunci cache memuat judul+artis+
        // album+durasi (docs.betterlyrics.org), dan bentuk
        // artisnya tidak konsisten antarlagu (lihat
        // featuredArtist). Urutan varian: bentuk artis
        // paling mungkin dulu (artis pertama, lalu
        // "pertama & featuring", "pertama, featuring",
        // artis lengkap), tiap bentuk dengan album lalu
        // tanpa album, durasi persis; sesudah itu judul
        // asli ber-feat, album tanpa embel/ber-"- Single",
        // durasi sekitar +-1..+-4 dtk (server menerima
        // jendela sempit di sekitar durasi tersimpan),
        // dan terakhir tanpa durasi. Validasi metadata
        // hasil tetap ketat; judul/artis query selalu
        // judul+artis lagu ini sendiri.
        String title = cleanTitle(song.title);
        String rawTitle = song.title == null ? ""
                : TITLE_JUNK.matcher(song.title).replaceAll("")
                        .trim();
        String artist = cleanArtist(song.artist);
        String first = firstArtist(artist);
        String feat = featuredArtist(song);
        List<String> artists = new ArrayList<>();
        artists.add(first);
        if (!feat.isEmpty()
                && !normText(feat).equals(normText(first))) {
            artists.add(first + " & " + feat);
            artists.add(first + ", " + feat);
        }
        if (!artist.equals(first)) artists.add(artist);
        String album = song.album == null ? "" : cleanTitle(song.album);
        // Album YTM sering berembel "(Original Motion
        // Picture Soundtrack)" / "- Single" dsb; kunci
        // cache bisa terdaftar tanpa/dengan embel itu.
        String bareAlbum = stripBracketed(album).trim();
        List<String> albums = new ArrayList<>();
        albums.add(album);
        if (!bareAlbum.isEmpty() && !bareAlbum.equals(album)) {
            albums.add(bareAlbum);
        }
        String noSingle = album.replaceAll(
                "(?i)\\s*-\\s*(single|ep)\\s*$", "").trim();
        if (!noSingle.isEmpty() && !albums.contains(noSingle)) {
            albums.add(noSingle);
        }
        if (!album.isEmpty()
                && !album.toLowerCase().endsWith("- single")) {
            albums.add(album + " - Single");
        }
        albums.add("");
        Result r = betterLyricsVariants(song, title, rawTitle,
                artists, albums, song.durationSec);
        if (r != null) return r;
        // Album/durasi lagu kosong (rak Beranda dsb tidak
        // selalu membawanya): kunci cache memuat keduanya,
        // jadi query tanpa album/durasi hampir selalu
        // meleset 401 walau liriknya ada. Lengkapi dari
        // pencarian YTM yang cocok persis judul+artis+
        // durasi, lalu tanya lagi dengan album/durasi itu.
        if (album.isEmpty() || song.durationSec <= 0) {
            InnerTube.Song found = findSongMetadata(song, first);
            if (found != null) {
                List<String> albums2 = new ArrayList<>();
                String fa = cleanTitle(found.album);
                if (!fa.isEmpty()) albums2.add(fa);
                String fb = stripBracketed(fa).trim();
                if (!fb.isEmpty() && !albums2.contains(fb)) {
                    albums2.add(fb);
                }
                albums2.add("");
                int dur = song.durationSec > 0
                        ? song.durationSec : found.durationSec;
                r = betterLyricsVariants(song, title, rawTitle,
                        artists, albums2, dur);
                if (r != null) return r;
            }
        }
        return null;
    }

    /** Metadata album/durasi lagu ini dari pencarian YTM:
     *  hanya hasil yang judulnya persis, artisnya cocok,
     *  dan durasinya dekat (bila durasi lagu diketahui). */
    private static InnerTube.Song findSongMetadata(
            InnerTube.Song song, String first) {
        try {
            String q = cleanTitle(song.title) + " " + first;
            for (Api.Section sec : Api.search(q)) {
                for (Api.Item it : sec.items) {
                    if (!"song".equals(it.kind)) continue;
                    if (!titleMatches(it.title, song)) continue;
                    String hitArtist = normText(
                            cleanArtist(it.artist));
                    String wantArtist = normText(
                            cleanArtist(song.artist));
                    if (!artistMatches(hitArtist, wantArtist)
                            && !artistMatches(hitArtist,
                                    normText(first))) {
                        continue;
                    }
                    if (song.durationSec > 0
                            && it.durationSec > 0
                            && Math.abs(it.durationSec
                                    - song.durationSec) > 4) {
                        continue;
                    }
                    if ((it.album == null || it.album.isEmpty())
                            && it.durationSec <= 0) {
                        continue;
                    }
                    return it.toSong();
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Result betterLyricsVariants(InnerTube.Song song,
            String title, String rawTitle, List<String> artists,
            List<String> albums, int durationSec) throws Exception {
        // {judul, artis, album, durasi ("" = tanpa durasi)}
        List<String[]> variants = new ArrayList<>();
        if (durationSec > 0) {
            String exact = String.valueOf(durationSec);
            for (String a : artists) {
                variants.add(new String[]{title, a,
                        albums.get(0), exact});
                variants.add(new String[]{title, a, "", exact});
            }
            // Varian sekunder hanya dua bentuk artis
            // pertama supaya lagu yang memang belum
            // ter-cache tidak membakar puluhan request
            // (rate limit + jaringan lambat).
            List<String> mainArtists = artists.subList(0,
                    Math.min(2, artists.size()));
            // Judul asli ber-feat + album lain.
            if (!rawTitle.isEmpty() && !rawTitle.equals(title)) {
                for (String a : mainArtists) {
                    variants.add(new String[]{rawTitle, a,
                            albums.get(0), exact});
                }
            }
            for (int i = 1; i < albums.size() - 1; i++) {
                for (String a : mainArtists) {
                    variants.add(new String[]{title, a,
                            albums.get(i), exact});
                }
            }
            int[] offsets = {-1, 1, -2, 2, -3, 3, -4, 4};
            for (int off : offsets) {
                int d = durationSec + off;
                if (d <= 0) continue;
                String ds = String.valueOf(d);
                variants.add(new String[]{title, artists.get(0),
                        albums.get(0), ds});
                variants.add(new String[]{title, artists.get(0),
                        "", ds});
                if (mainArtists.size() > 1) {
                    variants.add(new String[]{title,
                            mainArtists.get(1), albums.get(0), ds});
                }
            }
        }
        for (String a : artists) {
            variants.add(new String[]{title, a, albums.get(0), ""});
            variants.add(new String[]{title, a, "", ""});
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
            StringBuilder qs = new StringBuilder()
                    .append("s=").append(enc(v[0]))
                    .append("&a=").append(enc(v[1]));
            if (!v[2].isEmpty()) qs.append("&al=").append(enc(v[2]));
            if (!v[3].isEmpty()) {
                qs.append("&d=").append(v[3]);
            }
            if (!seen.add(qs.toString())) continue;
            HttpResult r = http("GET",
                    "https://lyrics-api.boidu.dev/getLyrics?" + qs,
                    headers("User-Agent", "MusicDenny/1.0"), null);
            if (r.status != 200) continue;
            JSONObject data = new JSONObject(r.body);
            if (!metadataMatches(data, song)) continue;
            String ttml = data.optString("ttml");
            if (ttml.isEmpty()) continue;
            List<Line> lines = parseTtml(ttml);
            if (!timingSane(lines, song)) continue;
            Result res = new Result();
            res.lines = lines;
            res.source = "Better Lyrics";
            res.sourceUrl = "https://github.com/boidushya/better-lyrics";
            return res;
        }
        return null;
    }

    private static Result providerLyricsPlus(InnerTube.Song song) throws Exception {
        // v1.6.6: coba variasi query berurutan -- album/durasi
        // yang tidak persis bisa membuat penyedia menjawab
        // tidak ketemu padahal liriknya ada.
        // v1.10.0: varian tanpa durasi jadi usaha terakhir
        // (durasi video YTM bisa beda jauh dari audio);
        // aman karena metadata bersarang kini divalidasi
        // ketat + timingSane. Varian yang hasil metadata-nya
        // tidak cocok dilewati ke varian berikut, bukan
        // langsung menyerah.
        String artist = cleanArtist(song.artist);
        String first = firstArtist(artist);
        String dur = String.valueOf(song.durationSec);
        List<String[]> variants = new ArrayList<>();
        variants.add(new String[]{artist, song.album, dur});
        variants.add(new String[]{artist, "", dur});
        if (!first.equals(artist)) {
            variants.add(new String[]{first, song.album, dur});
            variants.add(new String[]{first, "", dur});
        }
        variants.add(new String[]{artist, song.album, "0"});
        variants.add(new String[]{artist, "", "0"});
        if (!first.equals(artist)) {
            variants.add(new String[]{first, "", "0"});
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
        StringBuilder qs = new StringBuilder()
                .append("title=").append(enc(cleanTitle(song.title)))
                .append("&artist=").append(enc(v[0]));
        if (v[1] != null && !v[1].isEmpty()) {
            qs.append("&album=").append(enc(v[1]));
        }
        int d = Integer.parseInt(v[2]);
        if (d > 0) qs.append("&duration=").append(d);
        if (!seen.add(qs.toString())) continue;
        HttpResult r = http("GET",
                "https://lyricsplus.binimum.org/v2/lyrics/get?" + qs,
                headers("User-Agent", "MusicDenny/1.0"), null);
        if (r.status != 200) continue;
        JSONObject body = new JSONObject(r.body);
        if (!metadataMatches(body, song)) continue;
        JSONArray raw = body.optJSONArray("lyrics");
        if (raw == null || raw.length() == 0) continue;
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject l = raw.optJSONObject(i);
            if (l == null) continue;
            List<Word> words = new ArrayList<>();
            JSONArray syl = l.optJSONArray("syllabus");
            if (syl != null) {
                for (int j = 0; j < syl.length(); j++) {
                    JSONObject s = syl.optJSONObject(j);
                    if (s == null) continue;
                    String text = s.optString("text").trim();
                    if (!text.isEmpty()) {
                        words.add(new Word((int) s.optLong("time"), 0, text));
                    }
                }
            }
            Line line = new Line();
            line.startMs = (int) l.optLong("time");
            line.endMs = (int) (l.optLong("time") + l.optLong("duration"));
            line.text = l.optString("text");
            if (line.text.isEmpty()) line.text = joinWords(words);
            line.words = words.size() > 1 ? words : null;
            mergeSyllableWords(line);
            JSONObject el = l.optJSONObject("element");
            String singer = el == null ? "" : el.optString("singer");
            line.singer = (!singer.isEmpty() && !"v1".equals(singer)) ? 2 : 1;
            boolean bg = (el != null && (el.optBoolean("background")
                    || "x-bg".equals(el.optString("role"))))
                    || l.optBoolean("background");
            if (bg && !line.text.isEmpty()) {
                // Backing-only entry: attach under the previous line.
                line.backingText = stripParens(line.text);
                line.backingWords = line.words;
                line.backingStartMs = line.startMs;
                line.backingEndMs = line.endMs;
                line.text = "";
                line.words = null;
            }
            if (!line.text.isEmpty() || line.hasBacking()) lines.add(line);
        }
        sortLines(lines);
        attachBackingOnly(lines);
        fixEnds(lines);
        if (!timingSane(lines, song)) continue;
        Result res = new Result();
        res.lines = lines;
        res.source = "LyricsPlus";
        res.sourceUrl = "";
        return res;
        }
        return null;
    }

    private static Result providerLrclib(InnerTube.Song song) throws Exception {
        String title = cleanTitle(song.title), artist = cleanArtist(song.artist);
        StringBuilder qs = new StringBuilder()
                .append("track_name=").append(enc(title))
                .append("&artist_name=").append(enc(artist));
        if (song.album != null && !song.album.isEmpty()) {
            qs.append("&album_name=").append(enc(song.album));
        }
        if (song.durationSec > 0) qs.append("&duration=").append(song.durationSec);
        Map<String, String> h = headers("User-Agent",
                "MusicDenny/1.0 (aplikasi musik pribadi)");
        HttpResult r = http("GET", "https://lrclib.net/api/get?" + qs, h, null);
        int getStatus = r.status;
        JSONObject data = null;
        if (r.status == 200) {
            try { data = new JSONObject(r.body); } catch (Exception ignored) {}
        }
        if (data != null && !metadataMatches(data, song)) data = null;
        // v1.10.0: get yang hanya plain tidak mengunci --
        // search masih dicoba mencari yang synced. Synced
        // yang timing-nya tidak masuk akal (versi lain)
        // juga tidak mengunci: search bisa menemukan
        // entri durasi/album yang benar.
        boolean getSyncedOk = data != null
                && !data.optString("syncedLyrics").isEmpty()
                && timingSane(parseLrc(
                        data.optString("syncedLyrics")), song);
        // Search LRCLIB mengembalikan lirik penuh 20 hasil
        // sekaligus: 330-619 KB mentah / ~96 KB wire gzip
        // (terbukti live 2026-12-28) = >30 dtk sendiri di
        // jaringan Denny, sambil mencuri bandwidth sumber
        // lain. Bila get gagal jaringan/server (429/5xx/
        // timeout -- 429 terbukti terjadi untuk Teh Hijau),
        // search hampir pasti gagal juga atau mengunduh
        // raksasa itu; berhenti sebagai gagal dimuat
        // (HTTP_ERROR sudah terpasang, tidak di-cache
        // sebagai kosong) dan biarkan retry nanti.
        // Search hanya untuk get 200-tapi-plain/timing
        // tidak masuk akal dan get 404 beneran.
        if (!getSyncedOk && (getStatus == 200 || getStatus == 404)) {
            String sq = "track_name=" + enc(title) + "&artist_name=" + enc(artist);
            r = http("GET", "https://lrclib.net/api/search?" + sq, h, null);
            JSONObject plainData = data;
            data = null;
            if (r.status == 200) {
                try {
                    JSONArray list = new JSONArray(r.body);
                    // v1.6.6: hasil search wajib judul persis +
                    // artis cocok (fleksibel) -- sebelumnya hasil
                    // synced pertama bisa lagu lain.
                    // v1.10.0: dari yang lolos gerbang pilih
                    // skor terbaik (synced > plain, album sama,
                    // durasi terdekat). Terbukti Teh Hijau:
                    // entri durasi 211 muncul sebelum entri
                    // persis 213/album Teh Hijau; yang pertama
                    // lolos dulu menang dan timing-nya geser.
                    int bestScore = Integer.MIN_VALUE;
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject x = list.optJSONObject(i);
                        if (x == null) continue;
                        boolean synced = !x.optString(
                                "syncedLyrics").isEmpty();
                        if (!synced && x.optString(
                                "plainLyrics").isEmpty()) continue;
                        if (!titleMatches(
                                x.optString("trackName"), song)) {
                            continue;
                        }
                        boolean albumOk = albumMatches(
                                x.optString("albumName"), song);
                        double dur = x.optDouble("duration");
                        boolean durOk = durationMatches(dur, song)
                                || (albumOk && song.durationSec > 0
                                    && dur > 0 && Math.abs(dur
                                        - song.durationSec) <= 15);
                        if (!durOk) continue;
                        String hitArtist = normText(cleanArtist(
                                x.optString("artistName")));
                        boolean artistOk = artistMatches(
                                hitArtist, normText(artist))
                                || (scriptMismatch(hitArtist,
                                        normText(artist))
                                    && albumOk
                                    && durationMatches(dur, song));
                        if (!artistOk) continue;
                        int score = (synced ? 1000 : 0)
                                + (albumOk ? 100 : 0)
                                - (versionMismatch(
                                        x.optString("trackName"),
                                        song) ? 150 : 0)
                                - (song.durationSec > 0 && dur > 0
                                    ? (int) Math.abs(dur
                                        - song.durationSec) : 0);
                        if (score > bestScore) {
                            bestScore = score;
                            data = x;
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (data == null) data = plainData;
        }
        if (data == null) return null;
        if (!data.optString("syncedLyrics").isEmpty()) {
            List<Line> lines = parseLrc(data.optString("syncedLyrics"));
            if (timingSane(lines, song)) {
                Result res = new Result();
                res.lines = lines;
                res.source = "LRCLIB";
                res.sourceUrl = "https://lrclib.net";
                return res;
            }
        }
        if (!data.optString("plainLyrics").isEmpty()) {
            Result res = new Result();
            res.plain = data.optString("plainLyrics");
            res.source = "LRCLIB";
            res.sourceUrl = "https://lrclib.net";
            return res;
        }
        return null;
    }


    /**
     * UNISON (unison.betterlyrics.org): database publik lirik
     * sinkron komunitas, tanpa kunci. Lookup videoId dulu,
     * lalu song+artist+duration; hasil wajib lolos validasi
     * judul/artis/durasi ketat sebelum dipakai. Format
     * ttml/lrc/plain diparse parser yang sama. Kredit
     * pengirim ditampilkan di akhir lirik (syarat UNISON).
     */
    private static Result providerUnison(InnerTube.Song song)
            throws Exception {
        List<String> urls = new ArrayList<>();
        if (song.videoId != null && !song.videoId.isEmpty()) {
            urls.add("https://unison.betterlyrics.org/lyrics?v="
                    + enc(song.videoId));
        }
        // v1.10.0: album/durasi yang beda dari kiriman
        // komunitas bisa membuat lookup 404 padahal ada;
        // coba juga tanpa album dan artis pertama saja.
        // Hasil tetap wajib lolos metadataMatches ketat.
        String artist = cleanArtist(song.artist);
        // {artis, album, pakaiDurasi}: durasi kiriman
        // komunitas bisa beda beberapa detik dari YTM;
        // varian tanpa durasi jadi usaha terakhir dan
        // hasilnya tetap wajib lolos metadataMatches.
        String[][] variants = {
                {artist, song.album == null ? ""
                        : cleanTitle(song.album), "1"},
                {artist, "", "1"},
                {firstArtist(artist), "", "1"},
                {artist, "", "0"},
                {firstArtist(artist), "", "0"}};
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
            StringBuilder qs = new StringBuilder()
                    .append("song=").append(enc(cleanTitle(song.title)))
                    .append("&artist=").append(enc(v[0]));
            if (!v[1].trim().isEmpty()) {
                qs.append("&album=").append(enc(v[1]));
            }
            if ("1".equals(v[2]) && song.durationSec > 0) {
                qs.append("&duration=").append(song.durationSec);
            }
            String url = "https://unison.betterlyrics.org/lyrics?" + qs;
            if (seen.add(url)) urls.add(url);
        }
        // Judul dwibahasa: kiriman komunitas bisa terdaftar
        // di segmen kurungnya saja ("JUMP" untuk
        // "뛰어(JUMP)"); hasil tetap wajib lolos
        // metadataMatches ketat di bawah.
        String altSeg = bracketSegmentRaw(cleanTitle(song.title));
        if (!altSeg.isEmpty()
                && !altTitleSegment(cleanTitle(song.title)).isEmpty()) {
            String url = "https://unison.betterlyrics.org/lyrics?song="
                    + enc(altSeg) + "&artist=" + enc(artist);
            if (seen.add(url)) urls.add(url);
        }
        for (String url : urls) {
            HttpResult r = http("GET", url,
                    headers("User-Agent", "WaveBeat/1.0"), null);
            if (r.status != 200) continue;
            JSONObject root = new JSONObject(r.body);
            if (!root.optBoolean("success")) continue;
            JSONObject data = root.optJSONObject("data");
            if (data == null || !metadataMatches(data, song)) continue;
            String body = data.optString("lyrics");
            if (body.trim().isEmpty()) continue;
            String format = data.optString("format")
                    .toLowerCase(java.util.Locale.US);
            Result res = new Result();
            // Format kadang kosong: tebak dari isi (XML =
            // TTML, [mm:ss] = LRC), jangan tampilkan mentah.
            boolean looksTtml = body.trim().startsWith("<");
            boolean looksLrc = LRC_STAMP.matcher(body).find();
            if ("ttml".equals(format) || looksTtml) {
                res.lines = parseTtml(body);
            } else if ("lrc".equals(format) || looksLrc) {
                res.lines = parseLrc(body);
            }
            if (res.lines != null && !res.lines.isEmpty()
                    && !timingSane(res.lines, song)) {
                continue;
            }
            if (!res.hasLines()) {
                // v1.10.0: TTML/LRC yang gagal diparse tidak
                // boleh jatuh jadi plain mentah bertimestamp.
                if ("ttml".equals(format) || "lrc".equals(format)
                        || looksTtml || looksLrc) continue;
                res.lines = null;
                res.plain = body.trim();
            }
            res.source = "UNISON";
            String vid = data.optString("videoId");
            if (vid.isEmpty()) vid = song.videoId;
            res.sourceUrl = "https://unison.betterlyrics.org/song/"
                    + vid;
            JSONObject sub = data.optJSONObject("submitter");
            String by = sub == null ? "" : sub.optString("displayName");
            res.footer = "Lyrics from Unison"
                    + (by.isEmpty() ? "" : " \u00b7 submitted by " + by);
            return res;
        }
        return null;
    }

    /**
     * YouTube Music plain lyrics. Permintaan membawa sesi
     * login; bila sesi itu ditolak/kosong, dicoba ulang
     * sekali TANPA login (2026-12-28: tanpa login terbukti
     * tab Lirik ketemu, jadi sesi yang bermasalah tidak
     * boleh membuat sumber ini tampil tidak tersedia).
     */
    private static Result providerYtm(Context ctx, InnerTube.Song song)
            throws Exception {
        Result r = providerYtmOnce(ctx, song);
        if (usable(r) || ctx == null) return r;
        boolean hadAuth = false;
        try {
            String auth = Auth.authHeadersJson(ctx);
            hadAuth = auth != null && auth.length() > 2;
        } catch (Exception ignored) {}
        if (!hadAuth) return r;
        Result signedOut = providerYtmOnce(null, song);
        return usable(signedOut) ? signedOut : r;
    }

    // browseId tab Lirik per lagu: respons next 21-24 KB
    // (terbukti live 2026-12-28), browse-nya hanya ~3 KB.
    // Retry anonim setelah sesi ditolak dan probe ulang
    // tidak perlu mengunduh next lagi selama browseId-nya
    // sudah diketahui.
    private static final Map<String, String> YTM_BROWSE_ID =
            new ConcurrentHashMap<>();

    /** next -> Lirik tab -> browse shelf. */
    private static Result providerYtmOnce(Context ctx,
                                          InnerTube.Song song)
            throws Exception {
        if (song.videoId == null || song.videoId.isEmpty()) return null;
        String known = YTM_BROWSE_ID.get(song.videoId);
        if (known != null && !known.isEmpty()) {
            Result r = providerYtmBrowse(ctx, song, known);
            if (usable(r)) return r;
            // browseId basi/ditolak: buang dan jalan jalur
            // next penuh sekali di bawah.
            YTM_BROWSE_ID.remove(song.videoId, known);
        }
        JSONObject root = innertube(ctx, "next", new JSONObject()
                .put("videoId", song.videoId).put("isAudioOnly", true));
        if (root == null) return null;
        String browseId = "";
        List<JSONObject> tabs = new ArrayList<>();
        InnerTube.findAll(root, "tabRenderer", tabs);
        for (JSONObject t : tabs) {
            // v1.10.0 BUG BESAR: judul tab InnerTube adalah
            // string polos ("Lirik"), bukan objek {runs}.
            // Kode lama membaca optJSONObject("title") ->
            // null -> judul selalu kosong -> browseId tidak
            // pernah ketemu -> provider YouTube Music SELALU
            // kosong walau liriknya ada (terbukti live untuk
            // Teh Hijau & Light Switch: tab "Lirik" +
            // browse MPLYt_... berisi lirik Musixmatch).
            String title = t.optString("title");
            if (title.isEmpty()) {
                title = InnerTube.runsText(t.optJSONObject("title"));
            }
            title = title.toLowerCase(java.util.Locale.US);
            JSONObject endpoint = t.optJSONObject("endpoint");
            JSONObject be = endpoint == null ? null
                    : endpoint.optJSONObject("browseEndpoint");
            String bid = be == null ? "" : be.optString("browseId");
            String pageType = "";
            if (be != null) {
                JSONObject cfg = be.optJSONObject(
                        "browseEndpointContextSupportedConfigs");
                JSONObject musicCfg = cfg == null ? null
                        : cfg.optJSONObject(
                                "browseEndpointContextMusicConfig");
                if (musicCfg != null) {
                    pageType = musicCfg.optString("pageType");
                }
            }
            if (!bid.isEmpty()
                    && (title.contains("lirik")
                        || title.contains("lyrics")
                        || "MUSIC_PAGE_TYPE_TRACK_LYRICS"
                                .equals(pageType)
                        || bid.startsWith("MPLYt"))) {
                browseId = bid;
            }
        }
        if (browseId.isEmpty()) return null;
        YTM_BROWSE_ID.put(song.videoId, browseId);
        return providerYtmBrowse(ctx, song, browseId);
    }

    private static Result providerYtmBrowse(Context ctx,
            InnerTube.Song song, String browseId) throws Exception {
        JSONObject page = innertube(ctx, "browse",
                new JSONObject().put("browseId", browseId));
        if (page == null) return null;
        List<JSONObject> shelves = new ArrayList<>();
        InnerTube.findAll(page, "musicDescriptionShelfRenderer", shelves);
        if (shelves.isEmpty()) return null;
        // Shelf pertama bisa kosong (header); ambil shelf
        // pertama yang benar-benar berisi lirik.
        String text = "", footer = "";
        for (JSONObject shelf : shelves) {
            text = InnerTube.runsText(
                    shelf.optJSONObject("description"));
            if (!text.trim().isEmpty()) {
                footer = InnerTube.runsText(
                        shelf.optJSONObject("footer"));
                break;
            }
        }
        if (text.trim().isEmpty()) return null;
        Result res = new Result();
        res.plain = text;
        res.source = "YouTube Music";
        res.sourceUrl = "";
        res.footer = footer;
        return res;
    }

    /** WEB_REMIX InnerTube POST, same client/headers as the JS innertube(). */
    private static JSONObject innertube(Context ctx, String endpoint,
                                        JSONObject payload) throws Exception {
        JSONObject client = new JSONObject()
                .put("clientName", "WEB_REMIX")
                .put("clientVersion", "1.20250101.01.00")
                .put("hl", "id").put("gl", "ID").put("utcOffsetMinutes", 420);
        JSONObject body = new JSONObject()
                .put("context", new JSONObject().put("client", client));
        java.util.Iterator<String> it = payload.keys();
        while (it.hasNext()) {
            String k = it.next();
            body.put(k, payload.opt(k));
        }
        Map<String, String> h = new HashMap<>();
        h.put("Content-Type", "application/json");
        h.put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                + "AppleWebKit/537.36 (KHTML, like Gecko) "
                + "Chrome/141.0.0.0 Safari/537.36");
        h.put("Origin", "https://music.youtube.com");
        h.put("Referer", "https://music.youtube.com/");
        h.put("X-Origin", "https://music.youtube.com");
        h.put("X-YouTube-Client-Name", "67");
        h.put("X-YouTube-Client-Version", "1.20250101.01.00");
        h.put("Accept-Language", "id-ID,id;q=0.9,en;q=0.8");
        if (ctx != null) {
            try {
                JSONObject auth = new JSONObject(Auth.authHeadersJson(ctx));
                java.util.Iterator<String> ak = auth.keys();
                while (ak.hasNext()) {
                    String k = ak.next();
                    h.put(k, auth.optString(k));
                }
            } catch (Exception ignored) {}
        }
        HttpResult r = http("POST",
                "https://music.youtube.com/youtubei/v1/" + endpoint
                        + "?prettyPrint=false",
                h, body.toString());
        if (r.status != 200) {
            // Sesi ditolak (401/403) = gagal dimuat, bukan
            // lirik tidak ada; retry tanpa login di atas
            // yang menentukan hasil akhirnya.
            if (r.status == 401 || r.status == 403) {
                HTTP_ERROR.set(true);
            }
            return null;
        }
        return new JSONObject(r.body);
    }

    // ---- parsers ---------------------------------------------------------------

    private static final Pattern LRC_STAMP =
            Pattern.compile("\\[(\\d+):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern LRC_WORD =
            Pattern.compile("<(\\d+):(\\d{2})(?:[.:](\\d{1,3}))?>([^<]*)");

    public static List<Line> parseLrc(String text) {
        List<Line> lines = new ArrayList<>();
        if (text == null) return lines;
        for (String raw : text.split("\\r?\\n")) {
            Matcher stamps = LRC_STAMP.matcher(raw);
            List<Integer> times = new ArrayList<>();
            while (stamps.find()) times.add(stampMs(stamps));
            if (times.isEmpty()) continue;
            String rest = raw.replaceAll("\\[[^\\]]*\\]", "").trim();
            List<Word> words = new ArrayList<>();
            Matcher wm = LRC_WORD.matcher(rest);
            while (wm.find()) {
                String w = wm.group(4).trim();
                if (!w.isEmpty()) words.add(new Word(stampMs(wm), 0, w));
            }
            if (!words.isEmpty()) rest = joinWords(words);
            for (int t : times) {
                if (rest.isEmpty()) continue;
                Line line = new Line();
                line.startMs = t;
                // Word-tagged LRC: rest was rebuilt by joining the
                // timed fragments, which may be syllables; keep the
                // untagged text as ground truth when available.
                String untagged = raw.replaceAll("\\[[^\\]]*\\]", "")
                        .replaceAll("<[^>]*>", "").trim()
                        .replaceAll("\\s+", " ");
                line.text = untagged.isEmpty() ? rest : untagged;
                // Deep-copy words per stamp so end-fixing stays per line.
                if (!words.isEmpty()) {
                    line.words = new ArrayList<>();
                    for (Word w : words) {
                        line.words.add(new Word(w.startMs, 0, w.text));
                    }
                }
                line.singer = 1;
                mergeSyllableWords(line);
                lines.add(line);
            }
        }
        sortLines(lines);
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            l.endMs = i + 1 < lines.size() ? lines.get(i + 1).startMs
                    : l.startMs + 6000;
        }
        fixWordEnds(lines);
        return lines;
    }

    private static int stampMs(Matcher m) {
        int min = Integer.parseInt(m.group(1));
        int sec = Integer.parseInt(m.group(2));
        String frac = m.group(3);
        int ms = 0;
        if (frac != null && !frac.isEmpty()) {
            ms = Integer.parseInt((frac + "000").substring(0, 3));
        }
        return (min * 60 + sec) * 1000 + ms;
    }

    /**
     * TTML: agents in document order (first = singer 1, any other =
     * singer 2, like the JS), each {@code <p>} a line, each timed
     * {@code <span>} a word. Nested spans each become a word with
     * their full text, matching querySelectorAll("span") in JS.
     */
    public static List<Line> parseTtml(String text) {
        List<Line> lines = new ArrayList<>();
        if (text == null || text.isEmpty()) return lines;
        try {
            XmlPullParser x = Xml.newPullParser();
            x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            x.setInput(new StringReader(text));
            Map<String, Integer> agents = new HashMap<>();
            Line cur = null;
            StringBuilder lineText = null;
            StringBuilder backingText = null;
            List<Boolean> spanInBg = new ArrayList<>();
            // Stack of open timed spans inside the current <p>.
            List<Word> spanStack = new ArrayList<>();
            List<StringBuilder> spanText = new ArrayList<>();
            // v1.1.0: a timed span that contains timed children is a
            // word wrapper around syllables; only leaf spans carry
            // timings, otherwise words duplicate ("Prince A li").
            List<Boolean> spanHasTimedChild = new ArrayList<>();
            int pDepth = 0;
            int event = x.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                String name = x.getName();
                if (event == XmlPullParser.START_TAG && name != null) {
                    if ("agent".equals(name)) {
                        String id = attr(x, "id");
                        if (id != null && !id.isEmpty()
                                && !agents.containsKey(id)) {
                            agents.put(id, agents.size());
                        }
                    } else if ("p".equals(name)) {
                        if (pDepth == 0) {
                            cur = new Line();
                            cur.startMs = ttmlMs(attr(x, "begin"));
                            cur.endMs = ttmlMs(attr(x, "end"));
                            String agent = attr(x, "agent");
                            Integer idx = agent == null ? null : agents.get(agent);
                            cur.singer = (idx != null && idx > 0) ? 2 : 1;
                            cur.words = new ArrayList<>();
                            cur.backingWords = new ArrayList<>();
                            String pRole = attr(x, "role");
                            if (pRole != null && pRole.contains("x-bg")) {
                                // Whole <p> is backing: park its text
                                // in backingText via a fake bg span.
                                spanInBg.add(true);
                            }
                            lineText = new StringBuilder();
                            backingText = new StringBuilder();
                            spanStack.clear();
                            spanText.clear();
                            spanHasTimedChild.clear();
                            if (pRole != null && pRole.contains("x-bg")) {
                                spanStack.add(null);
                                spanText.add(null);
                                spanHasTimedChild.add(false);
                            } else {
                                spanInBg.clear();
                            }
                        }
                        pDepth++;
                    } else if ("span".equals(name) && cur != null) {
                        String role = attr(x, "role");
                        boolean inBg = (role != null && role.contains("x-bg"))
                                || (!spanInBg.isEmpty()
                                    && spanInBg.get(spanInBg.size() - 1));
                        spanInBg.add(inBg);
                        String begin = attr(x, "begin");
                        if (begin != null) {
                            if (!spanHasTimedChild.isEmpty()) {
                                spanHasTimedChild.set(
                                        spanHasTimedChild.size() - 1, true);
                            }
                            Word w = new Word(ttmlMs(begin),
                                    ttmlMs(attr(x, "end")), "");
                            spanStack.add(w);
                            spanText.add(new StringBuilder());
                        } else {
                            spanStack.add(null);
                            spanText.add(null);
                        }
                        spanHasTimedChild.add(false);
                    }
                } else if (event == XmlPullParser.TEXT && cur != null) {
                    String t = x.getText();
                    if (t != null) {
                        boolean inBg = !spanInBg.isEmpty()
                                && spanInBg.get(spanInBg.size() - 1);
                        if (inBg) {
                            if (backingText != null) backingText.append(t);
                        } else {
                            lineText.append(t);
                        }
                        for (StringBuilder sb : spanText) {
                            if (sb != null) sb.append(t);
                        }
                    }
                } else if (event == XmlPullParser.END_TAG && name != null) {
                    if ("span".equals(name) && cur != null
                            && !spanStack.isEmpty()) {
                        Word w = spanStack.remove(spanStack.size() - 1);
                        StringBuilder sb = spanText.remove(spanText.size() - 1);
                        boolean hasChild = !spanHasTimedChild.isEmpty()
                                && spanHasTimedChild.remove(
                                        spanHasTimedChild.size() - 1);
                        boolean inBg = !spanInBg.isEmpty()
                                && spanInBg.remove(spanInBg.size() - 1);
                        if (w != null && sb != null && !hasChild) {
                            w.text = sb.toString().trim();
                            if (!w.text.isEmpty()) {
                                if (inBg) cur.backingWords.add(w);
                                else cur.words.add(w);
                            }
                        }
                    } else if ("p".equals(name) && cur != null) {
                        pDepth--;
                        if (pDepth == 0) {
                            cur.text = lineText.toString()
                                    .replaceAll("\\s+", " ").trim();
                            cur.backingText = stripParens(backingText == null
                                    ? "" : backingText.toString()
                                            .replaceAll("\\s+", " ").trim());
                            mergeSyllableWords(cur);
                            mergeBackingWords(cur);
                            if (!cur.text.isEmpty() || cur.hasBacking()) {
                                if (cur.words != null && cur.words.isEmpty()) { // v1.8.0 satu kata tetap timed
                                    cur.words = null;
                                }
                                // JS gives t=0 when <p> has no begin;
                                // first word time is the sane start.
                                if (cur.startMs == 0 && cur.words != null) {
                                    cur.startMs = cur.words.get(0).startMs;
                                }
                                if (cur.endMs == 0) {
                                    cur.endMs = cur.startMs + 6000;
                                }
                                if (cur.backingWords != null
                                        && !cur.backingWords.isEmpty()) {
                                    cur.backingStartMs =
                                            cur.backingWords.get(0).startMs;
                                    cur.backingEndMs = cur.backingWords
                                            .get(cur.backingWords.size() - 1)
                                            .endMs;
                                } else if (cur.hasBacking()) {
                                    cur.backingStartMs = cur.startMs;
                                    cur.backingEndMs = cur.endMs;
                                    cur.backingWords = null;
                                } else {
                                    cur.backingWords = null;
                                }
                                lines.add(cur);
                            }
                            cur = null;
                            lineText = null;
                            backingText = null;
                            spanInBg.clear();
                        }
                    }
                }
                event = x.next();
            }
        } catch (Exception ignored) {
            // Malformed TTML: return whatever parsed so far (JS returns []).
            if (lines.isEmpty()) return lines;
        }
        sortLines(lines);
        attachBackingOnly(lines);
        fixWordEnds(lines);
        return lines;
    }

    /** "(Yeah!)" -> "Yeah!" (Music space shows backing bare). */
    static String stripParens(String t) {
        if (t == null) return "";
        String s = t.trim();
        if (s.length() >= 2 && s.startsWith("(") && s.endsWith(")")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    /**
     * A backing-only line (own <p role=x-bg> / LyricsPlus entry)
     * belongs under the line it overlaps, else the previous line
     * (next line when it is first). Merged lines are removed.
     */
    static void attachBackingOnly(List<Line> lines) {
        for (int i = lines.size() - 1; i >= 0; i--) {
            Line l = lines.get(i);
            if (l.text != null && !l.text.trim().isEmpty()) continue;
            if (!l.hasBacking()) { lines.remove(i); continue; }
            Line host = null;
            for (Line c : lines) {
                if (c == l || c.text == null || c.text.trim().isEmpty()) {
                    continue;
                }
                if (l.startMs >= c.startMs - 500
                        && l.startMs <= Math.max(c.endMs, c.startMs) + 500) {
                    host = c;
                    break;
                }
            }
            if (host == null && i > 0) host = lines.get(i - 1);
            if (host == null && lines.size() > 1) host = lines.get(i + 1);
            if (host != null && host != l && !host.hasBacking()) {
                host.backingText = l.backingText;
                host.backingWords = l.backingWords;
                host.backingStartMs = l.backingStartMs > 0
                        ? l.backingStartMs : l.startMs;
                host.backingEndMs = l.backingEndMs > 0
                        ? l.backingEndMs : l.endMs;
                lines.remove(i);
            } else if (host != null && host != l) {
                // Host already has backing: keep as its own line
                // with the backing promoted to main text.
                l.text = l.backingText;
                l.words = l.backingWords;
                l.backingText = "";
                l.backingWords = null;
            }
        }
    }

    /** Attribute by local name, namespace-agnostic (ttm:agent, xml:id...). */
    private static String attr(XmlPullParser x, String local) {
        for (int i = 0; i < x.getAttributeCount(); i++) {
            if (local.equals(x.getAttributeName(i))) {
                return x.getAttributeValue(i);
            }
        }
        return null;
    }

    /** TTML time: "12.34s", "01:23.45", "1:02:03.4" or bare seconds. */
    private static int ttmlMs(String v) {
        if (v == null || v.isEmpty()) return 0;
        try {
            v = v.trim();
            if (v.endsWith("s") && v.matches("\\d+(\\.\\d+)?s")) {
                return (int) Math.round(
                        Double.parseDouble(v.substring(0, v.length() - 1)) * 1000);
            }
            String[] p = v.split(":");
            if (p.length == 3) {
                return (int) Math.round((Double.parseDouble(p[0]) * 3600
                        + Double.parseDouble(p[1]) * 60
                        + Double.parseDouble(p[2])) * 1000);
            }
            if (p.length == 2) {
                return (int) Math.round((Double.parseDouble(p[0]) * 60
                        + Double.parseDouble(p[1])) * 1000);
            }
            return (int) Math.round(Double.parseDouble(v) * 1000);
        } catch (Exception e) {
            return 0;
        }
    }

    // ---- text helpers (ports of cleanTitle/cleanArtist/normText) ---------------

    private static final Pattern TITLE_JUNK = Pattern.compile(
            "\\s*[\\(\\[][^)\\]]*(official|video|audio|lyric|visualizer|mv)"
                    + "[^)\\]]*[\\)\\]]",
            Pattern.CASE_INSENSITIVE);
    // v1.10.0: "(feat. X)" di judul membuat query meleset
    // (terbukti lrc.red q="Left and Right (feat. Jung Kook)"
    // 0 hasil, LyricsPlus jatuh ke sumber QQ yang beda).
    private static final Pattern TITLE_FEAT = Pattern.compile(
            "\\s*[\\(\\[]\\s*(feat\\.?|ft\\.?|featuring)\\b[^)\\]]*[\\)\\]]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE_TAIL = Pattern.compile(
            "\\s*-\\s*(official|video|audio).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARTIST_TOPIC = Pattern.compile(
            "\\s*-\\s*Topic$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARTIST_FEAT = Pattern.compile(
            "\\s*[\\(\\[]\\s*(feat\\.?|ft\\.?|featuring)\\b[^)\\]]*[\\)\\]]"
                    + "|\\s+\\b(feat\\.?|ft\\.?|featuring)\\b.*$",
            Pattern.CASE_INSENSITIVE);

    public static String cleanTitle(String t) {
        if (t == null) return "";
        return TITLE_TAIL.matcher(TITLE_FEAT.matcher(
                TITLE_JUNK.matcher(t).replaceAll(""))
                .replaceAll("")).replaceAll("").trim();
    }

    public static String cleanArtist(String a) {
        if (a == null) return "";
        return ARTIST_FEAT.matcher(ARTIST_TOPIC.matcher(a).replaceAll(""))
                .replaceAll("").trim();
    }

    public static String normText(String s) {
        if (s == null) return "";
        // v1.10.0: unicode-aware seperti normWord -- pola
        // lama [^a-z0-9] menghapus judul/artis Hangul,
        // katakana, Han seluruhnya jadi string kosong,
        // sehingga matching-nya mustahil. Latin tidak
        // berubah (aksen tetap dilipat).
        String n = Normalizer.normalize(s.toLowerCase(), Normalizer.Form.NFD)
                .replaceAll("[\\u0300-\\u036f]", "")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        return n;
    }

    // ---- small utilities ---------------------------------------------------------

    private static void sortLines(List<Line> lines) {
        Collections.sort(lines, Comparator.comparingInt(l -> l.startMs));
    }

    /** LyricsPlus end fix, same rule as JS. */
    private static void fixEnds(List<Line> lines) {
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if (l.endMs <= l.startMs) {
                l.endMs = i + 1 < lines.size() ? lines.get(i + 1).startMs
                        : l.startMs + 6000;
            }
        }
        fixWordEnds(lines);
    }

    private static void fixWordEnds(List<Line> lines) {
        for (Line l : lines) {
            fixWordListEnds(l.words, l.endMs);
            fixWordListEnds(l.backingWords,
                    l.backingEndMs > 0 ? l.backingEndMs : l.endMs);
            if (l.backingWords != null && !l.backingWords.isEmpty()) {
                if (l.backingStartMs <= 0) {
                    l.backingStartMs = l.backingWords.get(0).startMs;
                }
                if (l.backingEndMs <= l.backingStartMs) {
                    l.backingEndMs =
                            l.backingWords.get(l.backingWords.size() - 1).endMs;
                }
            }
        }
    }

    private static void fixWordListEnds(List<Word> words, int lineEnd) {
        if (words == null) return;
        Collections.sort(words, Comparator.comparingInt(w -> w.startMs));
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            if (w.endMs <= w.startMs) {
                w.endMs = i + 1 < words.size()
                        ? words.get(i + 1).startMs : lineEnd;
            }
        }
    }

    /**
     * v1.1.0 (Denny: "Prince A li", "Shi ning", "prin cess"):
     * timed fragments are often SYLLABLES, not words — lrc.red TTML
     * for Prince Ali has &lt;span&gt;A&lt;/span&gt;&lt;span&gt;li&lt;/span&gt;
     * with no space between, and joining fragments with spaces
     * broke every such word. The line text is ground truth: walk
     * its whitespace tokens and consume fragments until their
     * concatenated letters match the token, producing one timed
     * Word per real word (start of first syllable, end of last).
     * Verified against the live Prince Ali TTML: 60/60 lines
     * align. If alignment fails, drop word timings for the line
     * (line sync only) rather than render broken words.
     */
    static void mergeSyllableWords(Line line) {
        if (line == null || line.words == null || line.words.isEmpty()
                || line.text == null || line.text.trim().isEmpty()) return;
        List<Word> frags = new ArrayList<>(line.words);
        Collections.sort(frags, Comparator.comparingInt(w -> w.startMs));
        String[] tokens = line.text.trim().split("\\s+");
        List<Word> merged = new ArrayList<>();
        int i = 0;
        for (String token : tokens) {
            String want = normWord(token);
            if (want.isEmpty()) continue; // punctuation-only token
            StringBuilder acc = new StringBuilder();
            Word first = null, last = null;
            while (i < frags.size() && !normWord(acc.toString()).equals(want)) {
                Word f = frags.get(i++);
                if (first == null) first = f;
                last = f;
                acc.append(f.text);
                if (normWord(acc.toString()).length() > want.length()) break;
            }
            if (first == null || !normWord(acc.toString()).equals(want)) {
                line.words = null; // cannot align: keep text rapih
                return;
            }
            merged.add(new Word(first.startMs,
                    Math.max(last.endMs, first.endMs), token));
        }
        if (i != frags.size() || merged.isEmpty()) {
            line.words = null;
            return;
        }
        line.words = merged;
    }

    private static void mergeBackingWords(Line line) {
        if (line == null || line.backingWords == null
                || line.backingWords.isEmpty()
                || !line.hasBacking()) return;
        // Backing words may carry the parentheses the display
        // text strips; normalise before syllable merging.
        for (Word w : line.backingWords) {
            w.text = w.text.replace("(", "").replace(")", "").trim();
        }
        line.backingWords.removeIf(w -> w.text.isEmpty());
        Line shim = new Line();
        shim.text = line.backingText;
        shim.words = line.backingWords;
        mergeSyllableWords(shim);
        line.backingWords = shim.words;
    }

    /**
     * Letters/digits only, lowercase, accents folded.
     * v1.6.3-beta: unicode-aware -- pola lama [^a-z0-9]
     * membuang semua huruf Korea/Jepang/dll, sehingga
     * mergeSyllableWords gagal menyelaraskan kata non-Latin
     * dan timing kata per baris dibuang (sweep + romanisasi
     * kata-per-kata tidak akan sinkron). Latin tidak berubah.
     */
    private static String normWord(String s) {
        if (s == null) return "";
        return Normalizer.normalize(s.toLowerCase(), Normalizer.Form.NFD)
                .replaceAll("[\\u0300-\\u036f]", "")
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static String joinWords(List<Word> words) {
        StringBuilder sb = new StringBuilder();
        for (Word w : words) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(w.text);
        }
        return sb.toString();
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    private static Map<String, String> headers(String... kv) {
        Map<String, String> h = new HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) h.put(kv[i], kv[i + 1]);
        return h;
    }

    private static class HttpResult {
        final int status;
        final String body;
        HttpResult(int s, String b) { status = s; body = b; }
    }

    /**
     * HttpURLConnection with fail-fast timeouts (JS bridge
     * waited 45s). v1.10.0: satu kali retry untuk gangguan
     * sesaat (429/502/503/504, koneksi putus) -- dulu satu
     * hiccup jaringan langsung membuat provider dianggap
     * tidak punya lirik. Timeout baca tidak di-retry
     * (server memang lambat; fetchSync sudah punya tenggat
     * dan hasil telat tetap masuk SOURCE_CACHE).
     */
    private static HttpResult http(String method, String url,
                                   Map<String, String> headers, String body) {
        HttpResult r = httpOnce(method, url, headers, body);
        if (r.status == 429 || r.status >= 500 || r.status < 0) {
            HTTP_ERROR.set(true);
        }
        // 429 tidak di-retry 500 ms kemudian: itu rate
        // limit (terbukti LRCLIB 2026-12-28), retry secepat
        // itu hanya memperpanjang limit dan membuang
        // bandwidth; HTTP_ERROR di atas membuatnya tampil
        // gagal dimuat dan pass retry fetch() yang mencoba
        // lagi belakangan.
        if (r.status == 502 || r.status == 503
                || r.status == 504 || r.status == -2) {
            try { Thread.sleep(500); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return r;
            }
            HttpResult retry = httpOnce(method, url, headers, body);
            if (retry.status == 429 || retry.status >= 500
                    || retry.status < 0) {
                HTTP_ERROR.set(true);
            }
            if (retry.status != -1 && retry.status != -2) return retry;
            if (r.status > 0) return r;
            return retry;
        }
        return r;
    }

    private static HttpResult httpOnce(String method, String url,
                                   Map<String, String> headers, String body) {
        HttpURLConnection c = null;
        boolean completed = false;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            // Jaringan lambat (teramati 2,91 KB/s): file
            // lirik puluhan KB butuh waktu; tenggat total
            // di fetchSync/picker yang membatasi tampilan,
            // hasil telat tetap masuk SOURCE_CACHE.
            c.setConnectTimeout(10000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            if (body != null && !"GET".equals(method)) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Length",
                        String.valueOf(bytes.length));
                try (OutputStream os = c.getOutputStream()) { os.write(bytes); }
            }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream()
                    : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192];
                    int n;
                    while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
                }
            }
            completed = true;
            return new HttpResult(status, sb.toString());
        } catch (java.net.SocketTimeoutException e) {
            return new HttpResult(-1, "");
        } catch (Exception e) {
            return new HttpResult(-2, "");
        } finally {
            // Respons dibaca sampai habis: JANGAN disconnect
            // -- itu membunuh koneksi keep-alive sehingga
            // tiap varian query membayar handshake TLS baru
            // (audit 2026-12-28; varian per sumber bisa 7x).
            // Disconnect hanya untuk koneksi yang gagal di
            // tengah jalan supaya tidak dipakai ulang.
            if (c != null && !completed) c.disconnect();
        }
    }
}
