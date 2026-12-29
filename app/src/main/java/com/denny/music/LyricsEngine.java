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
import java.io.ByteArrayOutputStream;
import java.util.zip.GZIPInputStream;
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
    // User-Agent beridentitas + link proyek (syarat docs
    // lrc.red/LRCLIB; tanpa link klien bisa kena limit lebih
    // ketat/blokir IP). Tanpa email pribadi.
    private static final String UA =
            "WaveBeat/1.10.9 (https://github.com/Denny3598/WaveBeat)";
    // Sumber yang sedang ditanya thread ini, untuk cooldown
    // 429/503 per sumber (Retry-After wajib dihormati).
    private static final ThreadLocal<String> CURRENT_SOURCE =
            new ThreadLocal<>();
    private static final Map<String, Long> SOURCE_COOLDOWN_UNTIL =
            new ConcurrentHashMap<>();

    /** Tandai gagal jaringan/server (bukan kosong beneran). */
    private static void markHttpError() {
        HTTP_ERROR.set(true);
    }

    /** 429/503: berhenti menanya sumber ini sekarang juga;
     *  varian berikutnya hanya memperpanjang limit. */
    private static boolean rateLimited(int status) {
        return status == 429 || status == 503;
    }

    /** Timeout/putus/5xx: loop varian harus berhenti,
     *  bukan mengunduh varian berikutnya berurutan dan
     *  mencuri bandwidth sumber lain (audit 2026-12-28). */
    private static boolean transportFailed(int status) {
        return status < 0 || status >= 500;
    }

    private static boolean sourceCoolingDown(String source) {
        Long until = SOURCE_COOLDOWN_UNTIL.get(source);
        return until != null && System.currentTimeMillis() < until;
    }

    /** Sidik metadata lagu: hasil kosong untuk metadata lama
     *  (album kosong/durasi 0) tidak boleh mengunci probe
     *  setelah metadata membaik. */
    private static String metadataKey(InnerTube.Song song) {
        if (song == null) return "";
        return normText(cleanTitle(song.title)) + "|"
                + normText(cleanArtist(song.artist)) + "|"
                + normText(cleanTitle(song.album == null
                        ? "" : song.album)) + "|"
                + song.durationSec;
    }

    private static String sourceKey(InnerTube.Song song, String source) {
        String vid = song == null || song.videoId == null
                ? "" : song.videoId;
        return vid + "|" + source + "|" + metadataKey(song);
    }

    private static String errorKey(String videoId, String source) {
        return (videoId == null ? "" : videoId) + "|" + source;
    }

    /** Pilihan efektif: per lagu menang, lalu sumber utama
     *  Pengaturan, lalu otomatis (urutan Denny). */
    private static String effectivePref(Context ctx, String videoId) {
        // Pilihan per lagu dibaca dari NativeData. Jangan
        // memanggil effectivePref sendiri di sini: rekursi
        // tanpa henti itu yang membuat StackOverflowError
        // dan crash saat pemutar dibuka (v1.11.0).
        String pref = NativeData.lyricSource(ctx, videoId);
        for (String src : SOURCES) {
            if (src.equals(pref)) return pref;
        }
        String main = NativeData.mainLyricSource(ctx);
        for (String src : SOURCES) {
            if (src.equals(main)) return main;
        }
        return "";
    }

    /** Bentuk artis yang layak ditanya, paling mungkin dulu:
     *  artis pertama, "pertama & featuring", "pertama,
     *  featuring", artis lengkap. Katalog tidak konsisten
     *  antarlagu soal bentuk mana yang terdaftar. */
    private static List<String> artistForms(InnerTube.Song song) {
        String artist = cleanArtist(song.artist);
        String first = firstArtist(artist);
        String feat = featuredArtist(song);
        List<String> out = new ArrayList<>();
        if (!first.isEmpty()) out.add(first);
        if (!feat.isEmpty()
                && !normText(feat).equals(normText(first))) {
            out.add(first + " & " + feat);
            out.add(first + ", " + feat);
        }
        if (!artist.isEmpty() && !out.contains(artist)) {
            out.add(artist);
        }
        if (out.isEmpty()) out.add(artist);
        return out;
    }

    /** Judul bersih + segmen kurung dwibahasa ("JUMP" untuk
     *  "뛰어(JUMP)"): beberapa katalog hanya mendaftarkan
     *  segmen Latinnya, judul penuh justru menarik lagu lain. */
    private static List<String> titleForms(InnerTube.Song song) {
        String title = cleanTitle(song.title);
        List<String> out = new ArrayList<>();
        if (!title.isEmpty()) out.add(title);
        String seg = bracketSegmentRaw(title);
        if (!seg.isEmpty() && !altTitleSegment(title).isEmpty()
                && !out.contains(seg)) {
            out.add(seg);
        }
        if (out.isEmpty()) out.add(title);
        return out;
    }

    /** Petunjuk album: album lagu, judul (single dinamai
     *  seperti lagunya), lalu tanpa album. */
    private static List<String> albumHints(InnerTube.Song song) {
        List<String> out = new ArrayList<>();
        String album = song.album == null
                ? "" : cleanTitle(song.album);
        if (!album.isEmpty()) out.add(album);
        String bare = stripBracketed(album).trim();
        if (!bare.isEmpty() && !out.contains(bare)) out.add(bare);
        String noSingle = album.replaceAll(
                "(?i)\\s*-\\s*(single|ep)\\s*$", "").trim();
        if (!noSingle.isEmpty() && !out.contains(noSingle)) {
            out.add(noSingle);
        }
        String title = cleanTitle(song.title);
        if (!title.isEmpty() && !out.contains(title)) out.add(title);
        String seg = bracketSegmentRaw(title);
        if (!seg.isEmpty() && !altTitleSegment(title).isEmpty()
                && !out.contains(seg)) {
            out.add(seg);
        }
        if (!album.isEmpty()
                && !album.toLowerCase(java.util.Locale.US)
                        .endsWith("- single")) {
            out.add(album + " - Single");
        }
        if (!album.isEmpty()
                && !album.toLowerCase(java.util.Locale.US)
                        .endsWith("- ep")) {
            out.add(album + " - EP");
        }
        out.add("");
        return out;
    }

    /** True bila probe terakhir sumber ini gagal jaringan/
     *  server/timeout, bukan kosong beneran. */
    public static boolean sourceHadError(String videoId, String source) {
        return Boolean.TRUE.equals(
                SOURCE_ERROR.get((videoId == null ? "" : videoId)
                        + "|" + source));
    }

    private LyricsEngine() {}

    // ---- Diagnostik lirik lagu terakhir (Pengaturan) ----
    private static volatile String lastLyricDiag = "";

    /** Ringkasan hasil tiap layanan lirik untuk lagu
     *  terakhir: berhasil / gagal dimuat / tidak ada /
     *  belum ditanya, plus sumber yang akhirnya dipakai.
     *  Tanpa email/token/data akun. */
    public static String lyricDiagnostics(Context ctx) {
        if (!lastLyricDiag.isEmpty()) return lastLyricDiag;
        try {
            if (ctx != null) {
                String saved = NativeData.getRaw(ctx,
                        "__lyric_diag__", "");
                if (saved != null && !saved.isEmpty()) {
                    lastLyricDiag = saved;
                    return saved;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static void recordLyricDiagnostics(
            Context ctx, InnerTube.Song song, Result used) {
        try {
            if (song == null) return;
            String vid = song.videoId == null ? "" : song.videoId;
            StringBuilder sb = new StringBuilder();
            sb.append(song.title == null ? "" : song.title);
            if (song.artist != null && !song.artist.isEmpty()) {
                sb.append(" — ").append(song.artist);
            }
            sb.append("\n");
            for (String src : SOURCES) {
                String key = sourceKey(song, src);
                Result hit = SOURCE_CACHE.get(key);
                if (hit == null) {
                    hit = SOURCE_CACHE.get(vid + "|" + src);
                }
                String state;
                if (usable(hit)) {
                    state = hit.hasLines()
                            ? "berhasil (sinkron)"
                            : "berhasil (teks biasa)";
                } else if (sourceHadError(vid, src)) {
                    state = "gagal dimuat (jaringan/server)";
                } else if (SOURCE_PROBE_AT.containsKey(key)) {
                    state = "tidak ada liriknya";
                } else {
                    state = "belum ditanya";
                }
                sb.append("• ").append(src).append(": ")
                        .append(state).append("\n");
            }
            sb.append("Dipakai: ").append(usable(used)
                    ? used.source : "tidak ada");
            lastLyricDiag = sb.toString();
            if (ctx != null) {
                NativeData.setRaw(ctx, "__lyric_diag__",
                        lastLyricDiag);
            }
        } catch (Throwable ignored) {}
    }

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
        String pref = effectivePref(ctx, vid);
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
            String prefNow = effectivePref(app, vid);
            if (r != null && !incomplete
                    && (prefNow.isEmpty() || prefNow.equals(r.source))) {
                CACHE.put(vid, r);
            }
            recordLyricDiagnostics(app, song, r);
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
            // Hasil telat ke layar: tenggat rantai bisa habis
            // selagi sumber atas masih mengunduh; dulu hasil
            // telat masuk SOURCE_CACHE tapi player yang
            // terbuka tidak pernah tahu. Ikut menunggu fetch
            // yang masih jalan sekali lagi dan kirim callback
            // kedua hanya bila hasilnya benar-benar lebih
            // baik (kosong -> ada, plain -> synced, atau
            // sumber lebih atas urutan Denny).
            boolean anyInFlight = false;
            for (String src : SOURCES) {
                if (SOURCE_IN_FLIGHT.containsKey(
                        sourceKey(song, src))) {
                    anyInFlight = true;
                    break;
                }
            }
            if (cbs != null && (r == null || incomplete)
                    && anyInFlight) {
                try {
                    Result late = fetchSync(app, song);
                    boolean lateIncomplete = Boolean.TRUE.equals(
                            FETCH_INCOMPLETE.get());
                    if (usable(late) && betterThan(late, r)) {
                        recordLyricDiagnostics(app, song, late);
                        String prefLate = effectivePref(app, vid);
                        if (!lateIncomplete
                                && (prefLate.isEmpty()
                                    || prefLate.equals(late.source))) {
                            CACHE.put(vid, late);
                        }
                        MAIN.post(() -> {
                            for (Callback c : cbs) {
                                try { c.onResult(late); }
                                catch (Throwable ignored) {}
                            }
                        });
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private static boolean betterThan(Result a, Result b) {
        if (!usable(a)) return false;
        if (!usable(b)) return true;
        if (a.hasLines() != b.hasLines()) return a.hasLines();
        int ia = java.util.Arrays.asList(SOURCES).indexOf(a.source);
        int ib = java.util.Arrays.asList(SOURCES).indexOf(b.source);
        return ia >= 0 && (ib < 0 || ia < ib);
    }

    /** Baru saja terbukti kosong (server menjawab tidak
     *  ada), bukan gagal jaringan. Hanya untuk melewati
     *  tanya-ulang sesaat di rantai otomatis; picker
     *  memakai TTL-nya sendiri yang lebih panjang. */
    private static boolean emptyProbedFresh(
            InnerTube.Song song, String source) {
        // Audit v1.20-21 ROOT: SOURCE_ERROR dikunci
        // errorKey (vid|sumber), SOURCE_PROBE_AT dikunci
        // sourceKey (vid|sumber|metadata). Versi lama
        // memeriksa SOURCE_ERROR dengan sourceKey, tidak
        // pernah kena, jadi sumber yang gagal jaringan
        // diperlakukan "baru terbukti kosong" dan dilewati
        // rantai otomatis = terkunci kosong. Sekarang
        // error diperiksa dengan kuncinya sendiri:
        // gagal jaringan TIDAK pernah empty-locked.
        String vid = song == null || song.videoId == null
                ? "" : song.videoId;
        if (Boolean.TRUE.equals(
                SOURCE_ERROR.get(errorKey(vid, source)))) {
            return false;
        }
        Long at = SOURCE_PROBE_AT.get(sourceKey(song, source));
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
        String pref = effectivePref(ctx, videoId);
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
            String prefix = videoId + "|" + source;
            for (String k : new ArrayList<>(SOURCE_PROBE_AT.keySet())) {
                if (k.equals(prefix) || k.startsWith(prefix + "|")) {
                    SOURCE_PROBE_AT.remove(k);
                }
            }
        }
    }

    /** Blocking fetch through the provider chain. Call off-main. */
    public static Result fetchSync(Context ctx, InnerTube.Song song) {
        FETCH_INCOMPLETE.set(false);
        if (song == null) return null;
        Result r;
        // Pilihan sumber Denny untuk lagu ini didahulukan;
        // kalau sumber itu kini kosong, rantai otomatis jalan.
        String pref = effectivePref(ctx, song.videoId);
        if (!pref.isEmpty()) {
            // Sumber pilihan tetap didahulukan, tapi tidak
            // boleh menahan seluruh rantai tanpa tenggat:
            // bila 6 dtk belum menjawab, rantai urutan Denny
            // jalan (fetch pilihan tetap lanjut dan masuk
            // SOURCE_CACHE; hasil rantai tidak dikunci).
            java.util.concurrent.Future<Result> prefFuture =
                    IO.submit(() -> fetchSourceSync(ctx, song, pref));
            try {
                r = prefFuture.get(6,
                        java.util.concurrent.TimeUnit.SECONDS);
                if (usable(r)) return r;
            } catch (java.util.concurrent.TimeoutException e) {
                FETCH_INCOMPLETE.set(true);
            } catch (Exception ignored) {
                if (ignored instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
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
            String key = sourceKey(song, src);
            boolean cachedHit = SOURCE_CACHE.containsKey(key)
                    || SOURCE_CACHE.containsKey(vid + "|" + src);
            if (!cachedHit && emptyProbedFresh(song, src)) {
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
        fetchAllSources(ctx, song, retryFailed, "", cb);
    }

    public static void fetchAllSources(Context ctx, InnerTube.Song song,
                                       boolean retryFailed,
                                       String retrySource,
                                       SourcesCallback cb) {
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        IO.execute(() -> {
            java.util.Map<String, Result> out =
                    new java.util.LinkedHashMap<>();
            java.util.List<java.util.concurrent.Future<?>> fs =
                    new ArrayList<>();
            String vid = song == null || song.videoId == null
                    ? "" : song.videoId;
            // Maks 3 probe bersamaan sesuai urutan Denny:
            // enam sumber paralel di jaringan lambat saling
            // mencuri bandwidth dan tidak ada yang selesai
            // sebelum tenggat picker.
            java.util.concurrent.Semaphore gate =
                    new java.util.concurrent.Semaphore(3, true);
            for (String src : SOURCES) {
                String key = sourceKey(song, src);
                String errKey = errorKey(vid, src);
                Result cached = SOURCE_CACHE.get(key);
                if (cached == null) cached = SOURCE_CACHE.get(errKey);
                if (cached != null) {
                    synchronized (out) { out.put(src, cached); }
                    fs.add(null);
                    continue;
                }
                boolean failedBefore =
                        Boolean.TRUE.equals(SOURCE_ERROR.get(errKey));
                Long probedAt = SOURCE_PROBE_AT.get(key);
                long ttl = failedBefore
                        ? PROBE_ERROR_TTL_MS : PROBE_EMPTY_TTL_MS;
                boolean fresh = probedAt != null
                        && System.currentTimeMillis() - probedAt < ttl;
                boolean force = (retryFailed && failedBefore)
                        || src.equals(retrySource)
                        || SOURCE_IN_FLIGHT.containsKey(key);
                if (fresh && !force) {
                    // Hasil probe terakhir masih berlaku:
                    // tidak menanya server lagi.
                    fs.add(null);
                    continue;
                }
                fs.add(IO.submit(() -> {
                    boolean acquired = false;
                    try {
                        gate.acquire();
                        acquired = true;
                        Result r = fetchSourceSync(app, song, src);
                        if (usable(r)) {
                            synchronized (out) { out.put(src, r); }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        if (acquired) gate.release();
                    }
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
                    // Hanya tanda gagal untuk tampilan; JANGAN
                    // tulis probe-time: fetch-nya masih jalan,
                    // buka picker lagi harus ikut menunggu
                    // fetch itu, bukan dikunci TTL gagal.
                    SOURCE_ERROR.put(errorKey(vid, SOURCES[i]), true);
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
        String vid = song == null || song.videoId == null
                ? "" : song.videoId;
        String key = sourceKey(song, source);
        String errKey = errorKey(vid, source);
        Result c = SOURCE_CACHE.get(key);
        if (c == null) c = SOURCE_CACHE.get(errKey);
        if (c != null) {
            SOURCE_ERROR.remove(errKey);
            SOURCE_PROBE_AT.remove(key);
            return c;
        }
        java.util.concurrent.FutureTask<Result> mine =
                new java.util.concurrent.FutureTask<>(
                        () -> fetchSourceUncached(ctx, song, source,
                                key, errKey));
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
                && Boolean.TRUE.equals(SOURCE_ERROR.get(errKey))) {
            HTTP_ERROR.set(true);
        }
        return r;
    }

    private static Result fetchSourceUncached(Context ctx,
            InnerTube.Song song, String source, String key,
            String errKey) {
        Result r = null;
        boolean failed = false;
        HTTP_ERROR.set(false);
        CURRENT_SOURCE.set(source);
        try {
            if (sourceCoolingDown(source)) {
                // Retry-After server belum lewat: jangan
                // menanya lagi, tampilkan gagal dimuat.
                markHttpError();
                SOURCE_ERROR.put(errKey, true);
                return null;
            }
            // Metadata album/durasi kosong membuat kunci
            // cache beberapa provider meleset walau lirik
            // ada. Lengkapi sekali (satu pencarian lagu,
            // di-dedupe antarprovider) untuk provider
            // berbasis metadata. UNISON lookup videoId dan
            // YouTube Music tidak ditahan pelengkapan ini.
            InnerTube.Song ask = song;
            if (!"UNISON".equals(source)
                    && !"YouTube Music".equals(source)) {
                ask = enrichSong(song);
            }
            switch (source) {
                case "lrc.red": r = providerLrcRed(ask); break;
                case "Better Lyrics": r = providerBetterLyrics(ask); break;
                case "LRCLIB": r = providerLrclib(ask); break;
                case "LyricsPlus": r = providerLyricsPlus(ask); break;
                case "UNISON": r = providerUnison(song); break;
                default: r = providerYtm(ctx, song); break;
            }
        } catch (Exception ignored) { failed = true; }
        finally { CURRENT_SOURCE.remove(); }
        if (usable(r)) {
            SOURCE_CACHE.put(key, r);
            SOURCE_CACHE.put(errKey, r);
            SOURCE_ERROR.remove(errKey);
            SOURCE_PROBE_AT.remove(key);
        } else if (failed || Boolean.TRUE.equals(HTTP_ERROR.get())) {
            SOURCE_ERROR.put(errKey, true);
            SOURCE_PROBE_AT.put(key, System.currentTimeMillis());
        } else {
            SOURCE_ERROR.remove(errKey);
            SOURCE_PROBE_AT.put(key, System.currentTimeMillis());
        }
        return r;
    }

    // ---- pelengkapan metadata album/durasi ---------------------------
    private static final Map<String, Object[]> ENRICH_CACHE =
            new ConcurrentHashMap<>();
    private static final Map<String,
            java.util.concurrent.Future<InnerTube.Song>>
            ENRICH_IN_FLIGHT = new ConcurrentHashMap<>();

    private static InnerTube.Song copySong(InnerTube.Song s) {
        InnerTube.Song c = new InnerTube.Song();
        if (s == null) return c;
        c.videoId = s.videoId; c.title = s.title; c.artist = s.artist;
        c.artistId = s.artistId; c.album = s.album;
        c.albumId = s.albumId; c.thumbnail = s.thumbnail;
        c.durationSec = s.durationSec;
        c.musicVideoType = s.musicVideoType;
        return c;
    }

    /** Isi album/durasi yang kosong dari pencarian lagu YTM
     *  (satu request, bukan enam grup Api.search). Hasil
     *  pencarian wajib videoId sama, atau judul persis +
     *  artis cocok + durasi dekat; judul/artis lagu tidak
     *  pernah diganti. Gagal melengkapi bukan kegagalan
     *  sumber: provider tetap ditanya metadata aslinya. */
    private static InnerTube.Song enrichSong(InnerTube.Song song) {
        if (song == null) return null;
        boolean needAlbum = song.album == null
                || song.album.trim().isEmpty();
        if (!needAlbum && song.durationSec > 0) return song;
        String key = (song.videoId == null ? "" : song.videoId)
                + "|" + metadataKey(song);
        Object[] hit = ENRICH_CACHE.get(key);
        if (hit != null
                && System.currentTimeMillis() < (Long) hit[1]) {
            return (InnerTube.Song) hit[0];
        }
        java.util.concurrent.FutureTask<InnerTube.Song> mine =
                new java.util.concurrent.FutureTask<>(
                        () -> enrichSongUncached(song, key));
        java.util.concurrent.Future<InnerTube.Song> running =
                ENRICH_IN_FLIGHT.putIfAbsent(key, mine);
        if (running == null) {
            running = mine;
            mine.run();
        }
        try {
            InnerTube.Song out = running.get();
            return out == null ? song : out;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return song;
        } finally {
            if (running == mine) ENRICH_IN_FLIGHT.remove(key, mine);
        }
    }

    private static InnerTube.Song enrichSongUncached(
            InnerTube.Song song, String key) {
        InnerTube.Song out = copySong(song);
        boolean filled = false;
        try {
            String first = firstArtist(cleanArtist(song.artist));
            String q = cleanTitle(song.title)
                    + (first.isEmpty() ? "" : " " + first);
            Api.Item best = null;
            for (Api.Item it : Api.searchSongsOnly(q)) {
                if (it == null) continue;
                boolean sameVideo = song.videoId != null
                        && !song.videoId.isEmpty()
                        && song.videoId.equals(it.videoId);
                if (!sameVideo) {
                    if (!titleMatches(it.title, song)) continue;
                    String hitArtist = normText(cleanArtist(it.artist));
                    String wantArtist = normText(
                            cleanArtist(song.artist));
                    if (!artistMatches(hitArtist, wantArtist)
                            && !artistMatches(hitArtist,
                                    normText(first))) {
                        continue;
                    }
                    if (song.durationSec > 0 && it.durationSec > 0
                            && Math.abs(it.durationSec
                                    - song.durationSec) > 4) {
                        continue;
                    }
                }
                if ((it.album == null || it.album.isEmpty())
                        && it.durationSec <= 0) continue;
                best = it;
                if (sameVideo) break;
            }
            if (best != null) {
                if ((out.album == null || out.album.trim().isEmpty())
                        && best.album != null
                        && !best.album.trim().isEmpty()) {
                    out.album = best.album;
                    out.albumId = best.albumId;
                    filled = true;
                }
                if (out.durationSec <= 0 && best.durationSec > 0) {
                    out.durationSec = best.durationSec;
                    filled = true;
                }
                if ((out.artist == null || out.artist.trim().isEmpty())
                        && best.artist != null
                        && !best.artist.trim().isEmpty()) {
                    out.artist = best.artist;
                    filled = true;
                }
            }
        } catch (Throwable ignored) {}
        // Ketemu: simpan lama. Tidak ketemu: 5 menit saja
        // (bisa jadi jaringan yang gagal, bukan metadata
        // yang memang tidak ada).
        long ttl = filled ? 6 * 60 * 60 * 1000L : 5 * 60 * 1000L;
        ENRICH_CACHE.put(key, new Object[]{out,
                System.currentTimeMillis() + ttl});
        return out;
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
    private static class LrcEval {
        JSONObject hit;
        int hitScore = Integer.MIN_VALUE;
        boolean hitArtistExact;
        double hitDurDiff = Double.MAX_VALUE;
        List<JSONObject> candHits = new ArrayList<>();
        List<Integer> candScores = new ArrayList<>();
    }

    /** Nilai semua hit lrc.red yang sudah terkumpul dengan
     *  gerbang ketat yang sama untuk match/search. Beda
     *  aksara artis (katakana Tulus) diterima bila album
     *  cocok + durasi dekat, ATAU judul persis + durasi
     *  selisih <=2 dtk dan kandidat judul+durasi itu
     *  satu-satunya di antara hit yang terlihat -- album
     *  kosong/beda edisi tidak lagi membuang lagu yang
     *  benar, lagu orang lain berjudul sama tetap tertahan
     *  oleh keunikan + durasi persis itu. */
    private static LrcEval evaluateLrcHits(List<JSONObject> hits,
                                           InnerTube.Song song) {
        LrcEval ev = new LrcEval();
        String na = normText(cleanArtist(song.artist));
        int titleDurCount = 0;
        for (JSONObject x : hits) {
            if (!titleMatches(x.optString("title"), song)) continue;
            double dur = x.optDouble("duration");
            if (song.durationSec > 0 && dur > 0
                    && Math.abs(dur - song.durationSec) <= 4) {
                titleDurCount++;
            }
        }
        for (JSONObject x : hits) {
            if (!titleMatches(x.optString("title"), song)) continue;
            double dur = x.optDouble("duration");
            boolean albumOk = albumMatches(x.optString("album"), song);
            boolean durOk = durationMatches(dur, song)
                    || (albumOk && song.durationSec > 0 && dur > 0
                        && Math.abs(dur - song.durationSec) <= 15);
            if (!durOk) continue;
            double durDiff = song.durationSec > 0 && dur > 0
                    ? Math.abs(dur - song.durationSec)
                    : Double.MAX_VALUE;
            String hitArtist = normText(cleanArtist(
                    x.optString("artist")));
            boolean exact = artistMatches(hitArtist, na);
            boolean script = !exact
                    && scriptMismatch(hitArtist, na)
                    && ((albumOk && durationMatches(dur, song))
                        || (durDiff <= 2 && titleDurCount == 1));
            if (!exact && !script) continue;
            int score = (albumOk ? 100 : 0)
                    - (versionMismatch(x.optString("title"), song)
                        ? 150 : 0)
                    - (script ? 10 : 0)
                    - (durDiff == Double.MAX_VALUE
                        ? 0 : (int) durDiff);
            ev.candHits.add(x);
            ev.candScores.add(score);
            if (score > ev.hitScore) {
                ev.hitScore = score;
                ev.hit = x;
                ev.hitArtistExact = exact;
                ev.hitDurDiff = durDiff;
            }
        }
        return ev;
    }

    private static boolean lrcExactEnough(LrcEval ev) {
        return ev.hit != null && (ev.hitScore >= 97
                || (ev.hitArtistExact && ev.hitDurDiff <= 2)
                || (ev.hitScore >= 87 && ev.hitDurDiff <= 2));
    }

    private static Result providerLrcRed(InnerTube.Song song)
            throws Exception {
        // /match.json dulu (dipakai Music space; respons
        // kecil ter-gzip, terbukti live 2026-12-28: Problem
        // exact di hit pertama, Teh Hijau satu-satunya hit
        // dengan petunjuk album=judul, JUMP exact walau
        // judul dwibahasa). Search lama q=judul membuang
        // banyak halaman untuk judul umum dan Teh Hijau
        // q="Teh Hijau Tulus" malah 0 hit. Bila match tidak
        // memberi kandidat lolos gerbang, search.json jadi
        // cadangan dengan urutan judul+artis lebih dulu.
        List<JSONObject> allHits = new ArrayList<>();
        java.util.Set<String> seenHit = new java.util.HashSet<>();
        LrcEval ev = new LrcEval();

        List<String> titles = titleForms(song);
        List<String> artists = artistForms(song);
        List<String> albums = albumHints(song);
        String firstAlbum = albums.isEmpty() ? "" : albums.get(0);
        String titleAlbum = cleanTitle(song.title);
        // {judul, artis, album} paling mungkin dulu.
        List<String[]> matchQueries = new ArrayList<>();
        for (String a : artists) {
            matchQueries.add(new String[]{titles.get(0), a, firstAlbum});
        }
        matchQueries.add(new String[]{titles.get(0), artists.get(0),
                titleAlbum});
        if (titles.size() > 1) {
            matchQueries.add(new String[]{titles.get(1), artists.get(0),
                    firstAlbum});
            matchQueries.add(new String[]{titles.get(1), artists.get(0),
                    ""});
        }
        matchQueries.add(new String[]{titles.get(0), artists.get(0), ""});
        for (String a : artists) {
            matchQueries.add(new String[]{titles.get(0), a, titleAlbum});
            matchQueries.add(new String[]{titles.get(0), a, ""});
            if (titles.size() > 1) {
                matchQueries.add(new String[]{titles.get(1), a,
                        firstAlbum});
                matchQueries.add(new String[]{titles.get(1), a, ""});
            }
        }
        for (String al : albums) {
            matchQueries.add(new String[]{titles.get(0), artists.get(0),
                    al});
        }
        java.util.Set<String> seenQuery = new java.util.HashSet<>();
        for (String[] q : matchQueries) {
            StringBuilder qs = new StringBuilder()
                    .append("title=").append(enc(q[0]))
                    .append("&artist=").append(enc(q[1]));
            if (!q[2].isEmpty()) qs.append("&album=").append(enc(q[2]));
            if (song.durationSec > 0) {
                qs.append("&duration=").append(song.durationSec);
            }
            if (!seenQuery.add(qs.toString())) continue;
            HttpResult r = http("GET",
                    "https://lrc.red/match.json?" + qs,
                    headers("User-Agent", UA), null);
            if (rateLimited(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return null;
            }
            if (r.status != 200) {
                markHttpError();
                continue;
            }
            try {
                JSONArray hits = new JSONObject(r.body)
                        .optJSONArray("hits");
                if (hits != null) {
                    for (int i = 0; i < hits.length(); i++) {
                        JSONObject x = hits.optJSONObject(i);
                        if (x == null) continue;
                        String k = x.optString("isrc");
                        if (k.isEmpty()) {
                            k = x.optString("title") + "|"
                                    + x.optString("artist") + "|"
                                    + x.optString("album") + "|"
                                    + x.optDouble("duration");
                        }
                        if (seenHit.add(k)) allHits.add(x);
                    }
                }
            } catch (Exception e) {
                markHttpError();
                continue;
            }
            ev = evaluateLrcHits(allHits, song);
            if (lrcExactEnough(ev)) break;
        }

        if (!lrcExactEnough(ev)) {
            String title = titles.get(0);
            String artist = cleanArtist(song.artist);
            List<String> queries = new ArrayList<>();
            if (!artist.isEmpty()) queries.add(title + " " + artist);
            if (titles.size() > 1 && !artist.isEmpty()) {
                queries.add(titles.get(1) + " " + artist);
            }
            queries.add(title);
            if (titles.size() > 1) queries.add(titles.get(1));
            if (!artist.isEmpty()) queries.add(artist);
            if (song.album != null && !song.album.trim().isEmpty()) {
                queries.add(cleanTitle(song.album));
            }
            java.util.Set<String> seenQ = new java.util.HashSet<>();
            queries.removeIf(q -> !seenQ.add(q));
            Map<String, String> cursors = new HashMap<>();
            int pagesLeft = 8;
            // Paginasi hanya bila belum ada kandidat sama
            // sekali; kandidat yang sudah lolos gerbang
            // tidak perlu dikejar halamannya.
            for (int round = 0; round < 3 && pagesLeft > 0
                    && !lrcExactEnough(ev); round++) {
                if (round > 0 && ev.hit != null) break;
                for (String q : queries) {
                    if (pagesLeft <= 0 || lrcExactEnough(ev)) break;
                    if (round > 0 && !q.equals(title)
                            && !q.equals(artist)
                            && !(titles.size() > 1
                                && q.equals(titles.get(1)))) {
                        continue;
                    }
                    String cursor = cursors.get(q);
                    if (round > 0 && (cursor == null
                            || cursor.isEmpty()
                            || "null".equals(cursor))) continue;
                    String url = "https://lrc.red/search.json?q="
                            + enc(q) + (round == 0 ? ""
                                    : "&after=" + enc(cursor));
                    pagesLeft--;
                    HttpResult r = http("GET", url,
                            headers("User-Agent", UA), null);
                    if (rateLimited(r.status)
                            || transportFailed(r.status)) {
                        markHttpError();
                        return null;
                    }
                    if (r.status != 200) {
                        markHttpError();
                        continue;
                    }
                    try {
                        JSONObject root = new JSONObject(r.body);
                        cursors.put(q, root.optString("next"));
                        JSONArray hits = root.optJSONArray("hits");
                        if (hits != null) {
                            for (int i = 0; i < hits.length(); i++) {
                                JSONObject x = hits.optJSONObject(i);
                                if (x == null) continue;
                                String k = x.optString("isrc");
                                if (k.isEmpty()) {
                                    k = x.optString("title") + "|"
                                            + x.optString("artist")
                                            + "|" + x.optString("album")
                                            + "|" + x.optDouble(
                                                    "duration");
                                }
                                if (seenHit.add(k)) allHits.add(x);
                            }
                        }
                    } catch (Exception e) {
                        markHttpError();
                        continue;
                    }
                    ev = evaluateLrcHits(allHits, song);
                    if (lrcExactEnough(ev)) break;
                    // Kandidat lolos gerbang sudah ada di
                    // putaran pertama: cukup satu query
                    // tambahan untuk pembanding, bukan semua.
                    if (round == 0 && ev.hit != null
                            && queries.indexOf(q) >= 1) break;
                }
            }
        }
        if (ev.hit == null || ev.candHits.isEmpty()) return null;
        java.util.List<Integer> order = new ArrayList<>();
        for (int i = 0; i < ev.candHits.size(); i++) order.add(i);
        final LrcEval sortedEv = ev;
        Collections.sort(order, (a, b) ->
                sortedEv.candScores.get(b)
                        - sortedEv.candScores.get(a));
        int tried = 0;
        for (int idx : order) {
            if (tried++ >= 3) break;
            String isrc = ev.candHits.get(idx).optString("isrc");
            if (isrc.isEmpty()) continue;
            HttpResult t = http("GET",
                    "https://lrc.red/s/" + isrc + ".ttml",
                    headers("User-Agent", UA), null);
            if (rateLimited(t.status)
                    || transportFailed(t.status)) {
                markHttpError();
                return null;
            }
            if (t.status == 200) {
                List<Line> lines = parseTtml(t.body);
                if (timingSane(lines, song)) {
                    Result res = new Result();
                    res.lines = lines;
                    res.source = "lrc.red";
                    res.sourceUrl = "https://lrc.red/s/" + isrc;
                    return res;
                }
            }
            // Kandidat terbukti ada tapi TTML gagal/timing
            // tidak masuk akal: coba .lrc kandidat yang sama
            // sebelum menyerah (sinkron baris lebih baik
            // daripada tertulis tidak tersedia).
            HttpResult l = http("GET",
                    "https://lrc.red/s/" + isrc + ".lrc",
                    headers("User-Agent", UA), null);
            if (rateLimited(l.status)
                    || transportFailed(l.status)) {
                markHttpError();
                return null;
            }
            if (l.status == 200) {
                List<Line> lines = parseLrc(l.body);
                if (timingSane(lines, song)) {
                    Result res = new Result();
                    res.lines = lines;
                    res.source = "lrc.red";
                    res.sourceUrl = "https://lrc.red/s/" + isrc;
                    return res;
                }
            }
            // Search membuktikan lagunya ada; file liriknya
            // gagal diambil = gagal dimuat, bukan kosong.
            markHttpError();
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
                    || seg.contains("acapella")
                    || seg.contains("a capella")
                    || seg.contains("mixed")
                    || seg.contains("dj mix")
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
                "demo", "reprise", "acapella", "a capella",
                "mixed", "dj mix"};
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
                + "|\\bfeaturing\\b|\\bwith\\b|\\band\\b"
                + "|\\s[x×]\\s)\\s*");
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
            if (d <= 0) {
                d = parseDurationText(firstNonEmpty(meta,
                        "totalDuration", "durationText"));
            }
        }
        if (d <= 0) {
            d = parseDurationText(firstNonEmpty(data,
                    "totalDuration", "durationText"));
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
        if (durationMatches(d, song)) return true;
        // Durasi video bisa beda 5-15 dtk dari audio; sama
        // seperti kandidat search, kelonggaran itu hanya
        // bila judul+artis terbukti persis DAN album cocok.
        String alb = firstNonEmpty(data, "album", "albumName",
                "album_name");
        if (alb.isEmpty() && meta != null) {
            alb = firstNonEmpty(meta, "album", "albumName",
                    "album_name");
        }
        return !t.isEmpty() && titleMatches(t, song)
                && albumMatches(alb, song)
                && song.durationSec > 0 && d > 0
                && Math.abs(d - song.durationSec) <= 15;
    }

    /** "3:13.993" / "1:02:03" -> detik, 0 bila tidak terbaca. */
    private static double parseDurationText(String v) {
        if (v == null || v.trim().isEmpty()) return 0;
        try {
            String[] p = v.trim().split(":");
            double sec = 0;
            for (String part : p) {
                sec = sec * 60 + Double.parseDouble(part);
            }
            return sec;
        } catch (Exception e) {
            return 0;
        }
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
                "\\b(?:feat\\.?|ft\\.?|featuring|with)\\s+"
                        + "([^\\)\\]]+)",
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

    private static Result providerBetterLyrics(InnerTube.Song song)
            throws Exception {
        // Cache-first tanpa API key: hanya query yang persis
        // kunci cache dijawab, sisanya 401 (bukan bukti lirik
        // tidak ada). Kunci memuat judul+artis+album+durasi
        // dan bentuk artis/album tidak konsisten antarlagu:
        // Problem hanya artis pertama, Left and Right hanya
        // "Charlie Puth & Jung Kook"+album, JUMP judul segmen
        // "JUMP"/album "JUMP" (terbukti live 2026-12-28).
        // Metadata album/durasi kosong sudah dilengkapi
        // enrichSong sebelum provider ini. videoId ikut
        // dikirim sesuai docs untuk revalidasi cache.
        // Sesudah varian utama exact, endpoint QQ Better
        // Lyrics dicoba exact saja: cache-nya terpisah dan
        // kadang ada saat endpoint utama 401 (QQ Problem/
        // Left/Prince Ali/JUMP/Dark Horse 200 live). Hasil
        // QQ wajib lolos metadata ti/ar/al+SaveTime ketat.
        // Kugou tidak dipakai: tanpa metadata.
        List<String> titles = titleForms(song);
        String title = titles.get(0);
        String seg = titles.size() > 1 ? titles.get(1) : "";
        String rawTitle = song.title == null ? ""
                : TITLE_JUNK.matcher(song.title).replaceAll("").trim();
        List<String> artists = artistForms(song);
        List<String> albums = albumHints(song);
        String album0 = albums.isEmpty() ? "" : albums.get(0);
        String titleHint = title;
        List<String> mainArtists = artists.subList(0,
                Math.min(2, artists.size()));

        // {endpoint, judul, artis, album, durasi}
        List<String[]> variants = new ArrayList<>();
        String exact = song.durationSec > 0
                ? String.valueOf(song.durationSec) : "";
        if (!exact.isEmpty()) {
            for (String a : artists) {
                variants.add(new String[]{"getLyrics", title, a,
                        album0, exact});
                variants.add(new String[]{"getLyrics", title, a,
                        "", exact});
            }
            for (String a : mainArtists) {
                variants.add(new String[]{"getLyrics", title, a,
                        titleHint, exact});
                if (!seg.isEmpty()) {
                    variants.add(new String[]{"getLyrics", title, a,
                            seg, exact});
                }
            }
            if (!seg.isEmpty()) {
                variants.add(new String[]{"getLyrics", seg,
                        artists.get(0), album0, exact});
                variants.add(new String[]{"getLyrics", seg,
                        artists.get(0), seg, exact});
                variants.add(new String[]{"getLyrics", seg,
                        artists.get(0), "", exact});
            }
            // QQ exact sebelum varian sekunder utama.
            for (String a : mainArtists) {
                variants.add(new String[]{"qq/getLyrics", title, a,
                        album0, exact});
                variants.add(new String[]{"qq/getLyrics", title, a,
                        titleHint, exact});
            }
            if (!seg.isEmpty()) {
                variants.add(new String[]{"qq/getLyrics", seg,
                        artists.get(0), seg, exact});
                variants.add(new String[]{"qq/getLyrics", seg,
                        artists.get(0), album0, exact});
            }
            if (!rawTitle.isEmpty() && !rawTitle.equals(title)) {
                for (String a : mainArtists) {
                    variants.add(new String[]{"getLyrics", rawTitle,
                            a, album0, exact});
                }
            }
            for (String al : albums) {
                for (String a : mainArtists) {
                    variants.add(new String[]{"getLyrics", title, a,
                            al, exact});
                }
            }
            // Server menoleransi ±2 dtk dari durasi
            // tersimpan; offset ±2/±3/±4 album utama untuk
            // dua bentuk artis utama cukup menutup selisih
            // metadata 1-6 dtk tanpa ledakan varian.
            int[] offsets = {-2, 2, -3, 3, -4, 4};
            for (int off : offsets) {
                int d = song.durationSec + off;
                if (d <= 0) continue;
                String ds = String.valueOf(d);
                for (String a : mainArtists) {
                    variants.add(new String[]{"getLyrics", title,
                            a, album0, ds});
                }
                if (off == -2 || off == 2) {
                    variants.add(new String[]{"getLyrics", title,
                            artists.get(0), titleHint, ds});
                    variants.add(new String[]{"getLyrics", title,
                            artists.get(0), "", ds});
                }
            }
        }
        for (String a : mainArtists) {
            variants.add(new String[]{"getLyrics", title, a,
                    album0, ""});
            variants.add(new String[]{"getLyrics", title, a,
                    "", ""});
        }
        if (!seg.isEmpty()) {
            variants.add(new String[]{"getLyrics", seg,
                    artists.get(0), seg, ""});
        }

        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
            StringBuilder qs = new StringBuilder()
                    .append("s=").append(enc(v[1]))
                    .append("&a=").append(enc(v[2]));
            if (!v[3].isEmpty()) qs.append("&al=").append(enc(v[3]));
            if (!v[4].isEmpty()) qs.append("&d=").append(v[4]);
            if (song.videoId != null && !song.videoId.isEmpty()) {
                qs.append("&videoId=").append(enc(song.videoId));
            }
            String url = "https://lyrics-api.boidu.dev/" + v[0]
                    + "?" + qs;
            if (!seen.add(url)) continue;
            HttpResult r = http("GET", url,
                    headers("User-Agent", UA), null);
            if (rateLimited(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return null;
            }
            if (r.status == 401 || r.status == 404) continue;
            if (r.status != 200) {
                markHttpError();
                continue;
            }
            JSONObject data;
            try {
                data = new JSONObject(r.body);
            } catch (Exception e) {
                markHttpError();
                continue;
            }
            Result res = null;
            if (v[0].startsWith("qq/")) {
                res = parseBetterQq(data.optString("lyrics"), song);
            } else {
                if (!metadataMatches(data, song)) continue;
                String ttml = data.optString("ttml");
                if (ttml.isEmpty()) continue;
                List<Line> lines = parseTtml(ttml);
                if (!timingSane(lines, song)) continue;
                res = new Result();
                res.lines = lines;
            }
            if (res == null || !res.hasLines()) continue;
            res.source = "Better Lyrics";
            res.sourceUrl =
                    "https://github.com/boidushya/better-lyrics";
            return res;
        }
        return null;
    }

    /** QRC QQ Music dari endpoint Better Lyrics: metadata
     *  [ti:]/[ar:]/[al:] + SaveTime wajib cocok ketat;
     *  baris [mulai,durasi]kata(offset,durasi)... offset
     *  kata relatif awal baris. Baris kredit dibuang. */
    private static Result parseBetterQq(String body,
                                        InnerTube.Song song) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            String content = body;
            Matcher cm = Pattern.compile(
                    "LyricContent=\"([^\"]*)\"").matcher(body);
            if (cm.find()) {
                content = cm.group(1)
                        .replace("&quot;", "\"")
                        .replace("&apos;", "'")
                        .replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&amp;", "&");
            }
            String ti = "", ar = "", al = "";
            Matcher mm = Pattern.compile(
                    "\\[(ti|ar|al):([^\\]]*)\\]").matcher(content);
            while (mm.find()) {
                if ("ti".equals(mm.group(1))) ti = mm.group(2).trim();
                if ("ar".equals(mm.group(1))) ar = mm.group(2).trim();
                if ("al".equals(mm.group(1))) al = mm.group(2).trim();
            }
            double saveTime = 0;
            Matcher sm = Pattern.compile("SaveTime=\"(\\d+)\"")
                    .matcher(body);
            if (sm.find()) saveTime = Double.parseDouble(sm.group(1));
            if (!ti.isEmpty() && !titleMatches(ti, song)) return null;
            if (!ar.isEmpty()) {
                String hitArtist = normText(cleanArtist(
                        ar.replace("/", " ")));
                String wantArtist = normText(cleanArtist(song.artist));
                boolean ok = artistMatches(hitArtist, wantArtist)
                        || (scriptMismatch(hitArtist, wantArtist)
                            && !ti.isEmpty()
                            && titleMatches(ti, song));
                if (!ok) return null;
            }
            if (saveTime > 0 && song.durationSec > 0) {
                double diff = Math.abs(saveTime - song.durationSec);
                boolean albumOk = albumMatches(al, song);
                if (diff > 4 && !(albumOk && diff <= 15)) return null;
            }
            List<Line> lines = new ArrayList<>();
            Pattern linePat = Pattern.compile(
                    "^\\[(\\d+),(\\d+)\\](.*)$");
            Pattern wordPat = Pattern.compile(
                    "([^(]+)\\((\\d+),(\\d+)\\)");
            for (String raw : content.split("\\r?\\n")) {
                Matcher lm = linePat.matcher(raw.trim());
                if (!lm.find()) continue;
                int start = Integer.parseInt(lm.group(1));
                int dur = Integer.parseInt(lm.group(2));
                String rest = lm.group(3);
                List<Word> words = new ArrayList<>();
                StringBuilder text = new StringBuilder();
                Matcher wm = wordPat.matcher(rest);
                while (wm.find()) {
                    String w = wm.group(1);
                    int off = Integer.parseInt(wm.group(2));
                    int wd = Integer.parseInt(wm.group(3));
                    text.append(w);
                    String wt = w.trim();
                    if (!wt.isEmpty()) {
                        words.add(new Word(start + off,
                                start + off + wd, wt));
                    }
                }
                String lineText = text.toString()
                        .replaceAll("\\s+", " ").trim();
                if (lineText.isEmpty()) continue;
                if (isCreditLine(lineText, song)) continue;
                Line line = new Line();
                line.startMs = start;
                line.endMs = start + Math.max(dur, 1);
                line.text = lineText;
                line.words = words.isEmpty() ? null : words;
                line.singer = 1;
                mergeSyllableWords(line);
                lines.add(line);
            }
            sortLines(lines);
            fixEnds(lines);
            if (!timingSane(lines, song)) return null;
            Result res = new Result();
            res.lines = lines;
            return res;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isCreditLine(String text,
                                        InnerTube.Song song) {
        String n = normText(text);
        String title = normText(cleanTitle(song.title));
        String artist = normText(cleanArtist(song.artist));
        if (n.equals(title)) return true;
        if (!title.isEmpty() && !artist.isEmpty()
                && (n.equals(title + " " + artist)
                    || n.equals(artist + " " + title))) {
            return true;
        }
        String low = text.toLowerCase(java.util.Locale.US);
        return low.startsWith("lyrics by")
                || low.startsWith("composed by")
                || low.startsWith("written by")
                || low.startsWith("produced by")
                || text.startsWith("作词")
                || text.startsWith("作曲")
                || text.startsWith("编曲")
                || text.startsWith("制作人");
    }

    private static Result providerLyricsPlus(InnerTube.Song song)
            throws Exception {
        // Host binimum yang benar (host lama Music space
        // mati). Judul dwibahasa wajib segmennya juga:
        // "뛰어(JUMP)" menarik artis lain "Ridge" dan ditolak
        // metadata, "JUMP" memberi Apple BLACKPINK exact
        // (terbukti live 2026-12-28). source=apple,... membuat
        // metadata judul/artis/durasi ikut terkirim sehingga
        // validasi ketat bisa bekerja; tanpa itu QQ sering
        // tanpa metadata. forceReload hanya usaha terakhir.
        List<String> titles = titleForms(song);
        List<String> artists = artistForms(song);
        List<String> albums = albumHints(song);
        String album0 = albums.isEmpty() ? "" : albums.get(0);
        String dur = song.durationSec > 0
                ? String.valueOf(song.durationSec) : "0";
        // {judul, artis, album, durasi, forceReload}
        List<String[]> variants = new ArrayList<>();
        String title = titles.get(0);
        String seg = titles.size() > 1 ? titles.get(1) : "";
        variants.add(new String[]{title, artists.get(0), album0,
                dur, ""});
        if (artists.size() > 1) {
            variants.add(new String[]{title,
                    artists.get(artists.size() - 1), album0, dur, ""});
        }
        if (!seg.isEmpty()) {
            variants.add(new String[]{seg, artists.get(0), album0,
                    dur, ""});
            variants.add(new String[]{seg, artists.get(0), "",
                    dur, ""});
        }
        // Sensitivitas durasi ±1 dtk terbukti (Problem
        // duration=193 memberi remix yang ditolak timing,
        // 194 memberi versi benar): coba ±1/±2 sebelum
        // varian tanpa durasi.
        if (song.durationSec > 0) {
            int[] offs = {1, -1, 2, -2};
            for (int off : offs) {
                int d = song.durationSec + off;
                if (d <= 0) continue;
                variants.add(new String[]{title, artists.get(0),
                        album0, String.valueOf(d), ""});
                if (!seg.isEmpty()) {
                    variants.add(new String[]{seg, artists.get(0),
                            "", String.valueOf(d), ""});
                }
            }
        }
        variants.add(new String[]{title, artists.get(0), "",
                dur, ""});
        for (String a : artists) {
            variants.add(new String[]{title, a, album0, dur, ""});
            variants.add(new String[]{title, a, "", dur, ""});
        }
        variants.add(new String[]{title, artists.get(0), title,
                dur, ""});
        if (!seg.isEmpty()) {
            variants.add(new String[]{seg, artists.get(0), seg,
                    dur, ""});
        }
        // Tanpa durasi: durasi video bisa beda jauh audio.
        variants.add(new String[]{title, artists.get(0), album0,
                "0", ""});
        if (!seg.isEmpty()) {
            variants.add(new String[]{seg, artists.get(0), "",
                    "0", ""});
        }
        variants.add(new String[]{title, artists.get(0), "",
                "0", ""});
        // Cache basi/salah metadata: satu forceReload exact.
        variants.add(new String[]{title, artists.get(0), album0,
                dur, "1"});
        if (!seg.isEmpty()) {
            variants.add(new String[]{seg, artists.get(0), "",
                    dur, "1"});
        }

        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
            StringBuilder qs = new StringBuilder()
                    .append("title=").append(enc(v[0]))
                    .append("&artist=").append(enc(v[1]))
                    .append("&source=").append(enc(
                            "apple,lyricsplus,musixmatch-word,"
                                    + "qq,deezer,musixmatch"));
            if (!v[2].isEmpty()) qs.append("&album=").append(enc(v[2]));
            int d = Integer.parseInt(v[3]);
            if (d > 0) qs.append("&duration=").append(d);
            if ("1".equals(v[4])) qs.append("&forceReload=true");
            if (!seen.add(qs.toString())) continue;
            HttpResult r = http("GET",
                    "https://lyricsplus.binimum.org/v2/lyrics/get?"
                            + qs,
                    headers("User-Agent", UA), null);
            if (rateLimited(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return null;
            }
            if (r.status == 404) continue;
            if (r.status != 200) {
                markHttpError();
                continue;
            }
            JSONObject body;
            try {
                body = new JSONObject(r.body);
            } catch (Exception e) {
                markHttpError();
                continue;
            }
            if (!metadataMatches(body, song)) continue;
            Result res = parseLyricsPlus(body, song);
            if (res != null) return res;
        }
        return null;
    }

    private static Result parseLyricsPlus(JSONObject body,
                                          InnerTube.Song song) {
        JSONArray raw = body.optJSONArray("lyrics");
        if (raw == null || raw.length() == 0) return null;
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
                        words.add(new Word((int) s.optLong("time"),
                                0, text));
                    }
                }
            }
            Line line = new Line();
            line.startMs = (int) l.optLong("time");
            line.endMs = (int) (l.optLong("time")
                    + l.optLong("duration"));
            line.text = l.optString("text");
            if (line.text.isEmpty()) line.text = joinWords(words);
            line.words = words.size() > 1 ? words : null;
            mergeSyllableWords(line);
            JSONObject el = l.optJSONObject("element");
            String singer = el == null ? "" : el.optString("singer");
            line.singer = (!singer.isEmpty()
                    && !"v1".equals(singer)) ? 2 : 1;
            boolean bg = (el != null && (el.optBoolean("background")
                    || "x-bg".equals(el.optString("role"))))
                    || l.optBoolean("background");
            if (bg && !line.text.isEmpty()) {
                line.backingText = stripParens(line.text);
                line.backingWords = line.words;
                line.backingStartMs = line.startMs;
                line.backingEndMs = line.endMs;
                line.text = "";
                line.words = null;
            }
            if (!line.text.isEmpty() || line.hasBacking()) {
                lines.add(line);
            }
        }
        sortLines(lines);
        attachBackingOnly(lines);
        fixEnds(lines);
        if (!timingSane(lines, song)) return null;
        Result res = new Result();
        res.lines = lines;
        res.source = "LyricsPlus";
        res.sourceUrl = "";
        return res;
    }

    private static Result lrclibResult(JSONObject data,
                                       InnerTube.Song song,
                                       boolean allowPlain) {
        if (data == null || !metadataMatches(data, song)) return null;
        if (!data.optString("syncedLyrics").isEmpty()) {
            List<Line> lines = parseLrc(
                    data.optString("syncedLyrics"));
            if (timingSane(lines, song)) {
                Result res = new Result();
                res.lines = lines;
                res.source = "LRCLIB";
                res.sourceUrl = "https://lrclib.net";
                return res;
            }
        }
        if (allowPlain
                && !data.optString("plainLyrics").isEmpty()) {
            Result res = new Result();
            res.plain = data.optString("plainLyrics");
            res.source = "LRCLIB";
            res.sourceUrl = "https://lrclib.net";
            return res;
        }
        return null;
    }

    private static Result providerLrclib(InnerTube.Song song)
            throws Exception {
        // /api/get lama hanya satu query album+durasi persis:
        // album beda edisi/durasi meleset >2 dtk langsung 404
        // walau lirik ada (Problem album "Problem - Single"
        // 404, tanpa album 200; terbukti live 2026-12-28).
        // Sekarang varian get murah dulu, lalu search v2
        // ringan (metadata saja ~4,7 KB) + get/{id} pemenang;
        // search v1 raksasa 119 KB wire tidak dipakai lagi.
        // 429 dihormati: berhenti, Retry-After dicatat http().
        Map<String, String> h = headers("User-Agent", UA);
        List<String> titles = titleForms(song);
        List<String> artists = artistForms(song);
        String album0 = song.album == null
                ? "" : cleanTitle(song.album);
        String dur = song.durationSec > 0
                ? String.valueOf(song.durationSec) : "";
        // {judul, artis, album, durasi}
        List<String[]> variants = new ArrayList<>();
        variants.add(new String[]{titles.get(0),
                artists.get(artists.size() - 1), album0, dur});
        variants.add(new String[]{titles.get(0), artists.get(0),
                "", dur});
        for (String a : artists) {
            variants.add(new String[]{titles.get(0), a, "", dur});
            variants.add(new String[]{titles.get(0), a, album0, dur});
        }
        if (titles.size() > 1) {
            variants.add(new String[]{titles.get(1), artists.get(0),
                    "", dur});
            variants.add(new String[]{titles.get(1), artists.get(0),
                    titles.get(1), dur});
        }
        variants.add(new String[]{titles.get(0), artists.get(0),
                album0, ""});
        variants.add(new String[]{titles.get(0), artists.get(0),
                "", ""});

        Result plainFallback = null;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
            StringBuilder qs = new StringBuilder()
                    .append("track_name=").append(enc(v[0]))
                    .append("&artist_name=").append(enc(v[1]));
            if (!v[2].isEmpty()) {
                qs.append("&album_name=").append(enc(v[2]));
            }
            if (!v[3].isEmpty()) qs.append("&duration=").append(v[3]);
            if (!seen.add(qs.toString())) continue;
            HttpResult r = http("GET",
                    "https://lrclib.net/api/get?" + qs, h, null);
            if (rateLimited(r.status)) return plainFallback;
            if (r.status == 404) continue;
            if (r.status != 200) {
                markHttpError();
                return plainFallback;
            }
            JSONObject data;
            try {
                data = new JSONObject(r.body);
            } catch (Exception e) {
                markHttpError();
                continue;
            }
            Result synced = lrclibResult(data, song, false);
            if (synced != null) return synced;
            if (plainFallback == null) {
                plainFallback = lrclibResult(data, song, true);
            }
        }

        // Search v2: kandidat metadata saja, saring ketat,
        // ambil maks 3 record pemenang via get/{id}.
        List<String> searchQueries = new ArrayList<>();
        searchQueries.add("track_name=" + enc(titles.get(0))
                + "&artist_name=" + enc(artists.get(0)));
        if (titles.size() > 1) {
            searchQueries.add("track_name=" + enc(titles.get(1))
                    + "&artist_name=" + enc(artists.get(0)));
        }
        searchQueries.add("q=" + enc(titles.get(0) + " "
                + artists.get(0)));
        java.util.Set<String> seenSearch = new java.util.HashSet<>();
        for (String sq : searchQueries) {
            if (!seenSearch.add(sq)) continue;
            HttpResult r = http("GET",
                    "https://lrclib.net/api/v2/search?" + sq, h, null);
            if (rateLimited(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return plainFallback;
            }
            if (r.status == 404) continue;
            if (r.status != 200) {
                markHttpError();
                continue;
            }
            JSONArray list;
            try {
                list = new JSONArray(r.body);
            } catch (Exception e) {
                markHttpError();
                continue;
            }
            // Hitung keunikan judul+durasi untuk beda aksara.
            int titleDurCount = 0;
            for (int i = 0; i < list.length(); i++) {
                JSONObject x = list.optJSONObject(i);
                if (x == null) continue;
                if (!titleMatches(x.optString("trackName"), song)) {
                    continue;
                }
                double d = x.optDouble("duration");
                if (song.durationSec > 0 && d > 0
                        && Math.abs(d - song.durationSec) <= 4) {
                    titleDurCount++;
                }
            }
            List<JSONObject> cands = new ArrayList<>();
            List<Integer> scores = new ArrayList<>();
            String wantArtist = normText(cleanArtist(song.artist));
            for (int i = 0; i < list.length(); i++) {
                JSONObject x = list.optJSONObject(i);
                if (x == null || x.optBoolean("instrumental")) {
                    continue;
                }
                boolean synced = x.optBoolean("hasSyncedLyrics");
                boolean plain = x.optBoolean("hasPlainLyrics");
                if (!synced && !plain) continue;
                if (!titleMatches(x.optString("trackName"), song)) {
                    continue;
                }
                boolean albumOk = albumMatches(
                        x.optString("albumName"), song);
                double d = x.optDouble("duration");
                double durDiff = song.durationSec > 0 && d > 0
                        ? Math.abs(d - song.durationSec)
                        : Double.MAX_VALUE;
                boolean durOk = durationMatches(d, song)
                        || (albumOk && durDiff <= 15);
                if (!durOk) continue;
                String hitArtist = normText(cleanArtist(
                        x.optString("artistName")));
                boolean exact = artistMatches(hitArtist, wantArtist);
                boolean script = !exact
                        && scriptMismatch(hitArtist, wantArtist)
                        && ((albumOk && durationMatches(d, song))
                            || (durDiff <= 2
                                && titleDurCount == 1));
                if (!exact && !script) continue;
                int score = (synced ? 1000 : 0)
                        + (x.optBoolean("hasWordSync") ? 50 : 0)
                        + (albumOk ? 100 : 0)
                        - (versionMismatch(
                                x.optString("trackName"), song)
                            ? 150 : 0)
                        - (script ? 10 : 0)
                        - (durDiff == Double.MAX_VALUE
                            ? 0 : (int) durDiff);
                cands.add(x);
                scores.add(score);
            }
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < cands.size(); i++) order.add(i);
            Collections.sort(order,
                    (a, b) -> scores.get(b) - scores.get(a));
            int tried = 0;
            for (int idx : order) {
                if (tried++ >= 3) break;
                long id = cands.get(idx).optLong("id");
                if (id <= 0) continue;
                HttpResult gr = http("GET",
                        "https://lrclib.net/api/get/" + id, h, null);
                if (rateLimited(gr.status)
                        || transportFailed(gr.status)) {
                    markHttpError();
                    return plainFallback;
                }
                if (gr.status == 404) continue;
                if (gr.status != 200) {
                    markHttpError();
                    continue;
                }
                JSONObject data;
                try {
                    data = new JSONObject(gr.body);
                } catch (Exception e) {
                    markHttpError();
                    continue;
                }
                Result synced = lrclibResult(data, song, false);
                if (synced != null) return synced;
                if (plainFallback == null) {
                    plainFallback = lrclibResult(data, song, true);
                }
            }
            if (!cands.isEmpty()) break;
        }
        return plainFallback;
    }

    /**
     * UNISON (unison.betterlyrics.org): database publik lirik
     * sinkron komunitas, tanpa kunci. Lookup videoId dulu,
     * lalu song+artist+duration; hasil wajib lolos validasi
     * judul/artis/durasi ketat sebelum dipakai. Format
     * ttml/lrc/plain diparse parser yang sama. Kredit
     * pengirim ditampilkan di akhir lirik (syarat UNISON).
     */
    private static Result parseUnisonData(JSONObject data,
                                          InnerTube.Song song) {
        if (data == null || !metadataMatches(data, song)) return null;
        String body = data.optString("lyrics");
        if (body.trim().isEmpty()) return null;
        String format = data.optString("format")
                .toLowerCase(java.util.Locale.US);
        Result res = new Result();
        boolean looksTtml = body.trim().startsWith("<");
        boolean looksLrc = LRC_STAMP.matcher(body).find();
        if ("ttml".equals(format) || looksTtml) {
            res.lines = parseTtml(body);
        } else if ("lrc".equals(format) || looksLrc) {
            res.lines = parseLrc(body);
        }
        if (res.lines != null && !res.lines.isEmpty()
                && !timingSane(res.lines, song)) {
            return null;
        }
        if (!res.hasLines()) {
            if ("ttml".equals(format) || "lrc".equals(format)
                    || looksTtml || looksLrc) return null;
            res.lines = null;
            res.plain = body.trim();
        }
        res.source = "UNISON";
        String vid = data.optString("videoId");
        if (vid.isEmpty()) vid = song.videoId;
        res.sourceUrl = "https://unison.betterlyrics.org/song/" + vid;
        JSONObject sub = data.optJSONObject("submitter");
        String by = sub == null ? "" : sub.optString("displayName");
        res.footer = "Lyrics from Unison"
                + (by.isEmpty() ? "" : " \u00b7 submitted by " + by);
        return res;
    }

    /** Ambil satu URL UNISON; null = lanjut varian berikut. */
    private static Result unisonFetch(String url,
                                      InnerTube.Song song)
            throws Exception {
        HttpResult r = http("GET", url,
                headers("User-Agent", UA), null);
        if (rateLimited(r.status)
                || transportFailed(r.status)) {
            markHttpError();
            throw new IllegalStateException("rate limited");
        }
        if (r.status == 404) return null;
        if (r.status != 200) {
            markHttpError();
            return null;
        }
        JSONObject root;
        try {
            root = new JSONObject(r.body);
        } catch (Exception e) {
            markHttpError();
            return null;
        }
        if (!root.optBoolean("success")) return null;
        return parseUnisonData(root.optJSONObject("data"), song);
    }

    private static Result providerUnison(InnerTube.Song song)
            throws Exception {
        // Lookup videoId dulu (paling pasti), tanpa ditahan
        // pelengkapan metadata. Bila hasilnya plain/gagal
        // validasi, variants videoId bisa memuat versi
        // synced lain. Sesudah itu metadata dilengkapi lalu
        // varian song+artist (artis cukup berbagi satu nama
        // kredit menurut docs: artis pertama lebih dulu,
        // tanpa album/durasi lebih awal), exact search, dan
        // q search ketat sebagai cadangan terakhir. Yang
        // memang tidak ada (Problem/Left/Prince Ali probe
        // 2026-12-28) tetap tidak tersedia.
        Result plainFallback = null;
        try {
            if (song.videoId != null && !song.videoId.isEmpty()) {
                Result r = unisonFetch(
                        "https://unison.betterlyrics.org/lyrics?v="
                                + enc(song.videoId), song);
                if (r != null && r.hasLines()) return r;
                if (r != null) plainFallback = r;
                // Variants: daftar versi untuk videoId ini.
                HttpResult vr = http("GET",
                        "https://unison.betterlyrics.org/lyrics/"
                                + "variants/" + enc(song.videoId),
                        headers("User-Agent", UA), null);
                if (rateLimited(vr.status)
                        || transportFailed(vr.status)) {
                    markHttpError();
                    return plainFallback;
                }
                if (vr.status == 200) {
                    try {
                        JSONObject root = new JSONObject(vr.body);
                        JSONArray arr = root.optJSONArray("data");
                        if (arr == null) {
                            arr = root.optJSONArray("variants");
                        }
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject data = arr.optJSONObject(i);
                                if (data == null) continue;
                                // Entri bisa membungkus data.
                                JSONObject inner =
                                        data.optJSONObject("data");
                                Result cand = parseUnisonData(
                                        inner != null ? inner : data,
                                        song);
                                if (cand != null
                                        && cand.hasLines()) {
                                    return cand;
                                }
                                if (cand != null
                                        && plainFallback == null) {
                                    plainFallback = cand;
                                }
                            }
                        }
                    } catch (Exception e) {
                        markHttpError();
                    }
                } else if (vr.status != 404) {
                    markHttpError();
                }
            }

            InnerTube.Song ask = enrichSong(song);
            List<String> titles = titleForms(ask);
            List<String> artists = artistForms(ask);
            String album0 = ask.album == null
                    ? "" : cleanTitle(ask.album);
            // {judul, artis, album, pakaiDurasi}
            List<String[]> variants = new ArrayList<>();
            variants.add(new String[]{titles.get(0), artists.get(0),
                    "", "1"});
            variants.add(new String[]{titles.get(0), artists.get(0),
                    album0, "1"});
            variants.add(new String[]{titles.get(0), artists.get(0),
                    "", "0"});
            for (String a : artists) {
                variants.add(new String[]{titles.get(0), a, "", "1"});
                variants.add(new String[]{titles.get(0), a, "", "0"});
            }
            if (titles.size() > 1) {
                variants.add(new String[]{titles.get(1),
                        artists.get(0), "", "1"});
                variants.add(new String[]{titles.get(1),
                        artists.get(0), "", "0"});
            }
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String[] v : variants) {
                StringBuilder qs = new StringBuilder()
                        .append("song=").append(enc(v[0]))
                        .append("&artist=").append(enc(v[1]));
                if (!v[2].trim().isEmpty()) {
                    qs.append("&album=").append(enc(v[2]));
                }
                if ("1".equals(v[3]) && ask.durationSec > 0) {
                    qs.append("&duration=").append(ask.durationSec);
                }
                String url = "https://unison.betterlyrics.org/"
                        + "lyrics?" + qs;
                if (!seen.add(url)) continue;
                Result r = unisonFetch(url, ask);
                if (r != null && r.hasLines()) return r;
                if (r != null && plainFallback == null) {
                    plainFallback = r;
                }
            }

            // Exact search song+artist: record penuh, bisa
            // memuat versi synced yang lookup tunggal lewatkan.
            String exactUrl = "https://unison.betterlyrics.org/"
                    + "lyrics/search?song=" + enc(titles.get(0))
                    + "&artist=" + enc(artists.get(0));
            Result exact = unisonSearch(exactUrl, ask, true);
            if (exact != null && exact.hasLines()) return exact;
            if (exact != null && plainFallback == null) {
                plainFallback = exact;
            }
            if (titles.size() > 1) {
                String segUrl = "https://unison.betterlyrics.org/"
                        + "lyrics/search?song=" + enc(titles.get(1))
                        + "&artist=" + enc(artists.get(0));
                Result segRes = unisonSearch(segUrl, ask, true);
                if (segRes != null && segRes.hasLines()) return segRes;
                if (segRes != null && plainFallback == null) {
                    plainFallback = segRes;
                }
            }
            // q search: kandidat metadata ringan, saring
            // ketat judul/artis/durasi sebelum ambil record.
            String qUrl = "https://unison.betterlyrics.org/"
                    + "lyrics/search?q=" + enc(titles.get(0) + " "
                            + artists.get(0)) + "&limit=5";
            Result qRes = unisonSearch(qUrl, ask, false);
            if (qRes != null && qRes.hasLines()) return qRes;
            if (qRes != null && plainFallback == null) {
                plainFallback = qRes;
            }
        } catch (IllegalStateException rate) {
            return plainFallback;
        }
        return plainFallback;
    }

    /** Search UNISON: exact=true record penuh di respons;
     *  exact=false kandidat ringan lalu fetch per videoId. */
    private static Result unisonSearch(String url,
                                       InnerTube.Song song,
                                       boolean exact)
            throws Exception {
        HttpResult r = http("GET", url,
                headers("User-Agent", UA), null);
        if (rateLimited(r.status)
                || transportFailed(r.status)) {
            markHttpError();
            throw new IllegalStateException("rate limited");
        }
        if (r.status == 404) return null;
        if (r.status != 200) {
            markHttpError();
            return null;
        }
        JSONArray arr = null;
        try {
            Object parsed = new org.json.JSONTokener(r.body)
                    .nextValue();
            if (parsed instanceof JSONArray) {
                arr = (JSONArray) parsed;
            } else if (parsed instanceof JSONObject) {
                JSONObject root = (JSONObject) parsed;
                arr = root.optJSONArray("data");
                if (arr == null) arr = root.optJSONArray("results");
                if (arr == null) arr = root.optJSONArray("lyrics");
            }
        } catch (Exception e) {
            markHttpError();
            return null;
        }
        if (arr == null) return null;
        Result plain = null;
        int fetched = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject data = arr.optJSONObject(i);
            if (data == null) continue;
            JSONObject inner = data.optJSONObject("data");
            if (inner != null) data = inner;
            if (exact || !data.optString("lyrics").trim().isEmpty()) {
                Result cand = parseUnisonData(data, song);
                if (cand != null && cand.hasLines()) return cand;
                if (cand != null && plain == null) plain = cand;
                continue;
            }
            // Kandidat ringan: gerbang ketat dulu.
            String t = firstNonEmpty(data, "song", "title",
                    "trackName", "name");
            String a = firstNonEmpty(data, "artist", "artistName",
                    "artists");
            double d = data.optDouble("duration", 0);
            if (d > 10000) d = d / 1000.0;
            if (!t.isEmpty() && !titleMatches(t, song)) continue;
            if (!a.isEmpty()) {
                String hitArtist = normText(cleanArtist(
                        a.replace("/", " ")));
                String wantArtist = normText(
                        cleanArtist(song.artist));
                boolean ok = artistMatches(hitArtist, wantArtist)
                        || (scriptMismatch(hitArtist, wantArtist)
                            && !t.isEmpty()
                            && titleMatches(t, song)
                            && durationMatches(d, song));
                if (!ok) continue;
            }
            if (!durationMatches(d, song)) continue;
            String vid = data.optString("videoId");
            String id = data.optString("id");
            String fetchUrl = !vid.isEmpty()
                    ? "https://unison.betterlyrics.org/lyrics?v="
                            + enc(vid)
                    : !id.isEmpty()
                            ? "https://unison.betterlyrics.org/"
                                    + "lyrics/" + enc(id)
                            : "";
            if (fetchUrl.isEmpty() || fetched++ >= 3) continue;
            Result cand = unisonFetch(fetchUrl, song);
            if (cand != null && cand.hasLines()) return cand;
            if (cand != null && plain == null) plain = cand;
        }
        return plain;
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
        if (!ytmHasAuth(ctx)) return r;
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
    private static final Map<String, String> YTM_BROWSE_PARAMS =
            new ConcurrentHashMap<>();

    private static boolean ytmHasAuth(Context ctx) {
        if (ctx == null) return false;
        try {
            String auth = Auth.authHeadersJson(ctx);
            return auth != null && auth.length() > 2;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** next -> Lirik tab -> browse shelf. */
    private static Result providerYtmOnce(Context ctx,
                                          InnerTube.Song song)
            throws Exception {
        if (song.videoId == null || song.videoId.isEmpty()) return null;
        String known = YTM_BROWSE_ID.get(song.videoId);
        if ((known == null || known.isEmpty()) && ctx != null) {
            String saved = NativeData.ytmLyricsBrowse(
                    ctx, song.videoId);
            if (!saved.isEmpty()) {
                String[] parts = saved.split("\t", 2);
                known = parts[0];
                YTM_BROWSE_ID.put(song.videoId, known);
                if (parts.length > 1 && !parts[1].isEmpty()) {
                    YTM_BROWSE_PARAMS.put(song.videoId, parts[1]);
                }
            }
        }
        if (known != null && !known.isEmpty()) {
            Result r = providerYtmBrowse(ctx, song, known);
            if (usable(r)) return r;
            if (ytmHasAuth(ctx)) {
                // Sesi login yang menolak browse ini: jangan
                // buang browseId dan jangan unduh next lagi
                // dengan sesi yang sama -- retry tanpa login
                // di providerYtm memakai browseId yang sama.
                return null;
            }
            // Tanpa login pun gagal: browseId basi, buang
            // dan jalan jalur next penuh sekali di bawah.
            YTM_BROWSE_ID.remove(song.videoId, known);
            YTM_BROWSE_PARAMS.remove(song.videoId);
            NativeData.setYtmLyricsBrowse(ctx, song.videoId,
                    "", "");
        }
        JSONObject root = innertube(ctx, "next", new JSONObject()
                .put("videoId", song.videoId).put("isAudioOnly", true));
        if (root == null) return null;
        String browseId = "";
        String browseParams = "";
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
                browseParams = be.optString("params");
            }
        }
        if (browseId.isEmpty()) return null;
        YTM_BROWSE_ID.put(song.videoId, browseId);
        if (!browseParams.isEmpty()) {
            YTM_BROWSE_PARAMS.put(song.videoId, browseParams);
        } else {
            YTM_BROWSE_PARAMS.remove(song.videoId);
        }
        NativeData.setYtmLyricsBrowse(ctx, song.videoId,
                browseId, browseParams);
        return providerYtmBrowse(ctx, song, browseId);
    }

    private static Result providerYtmBrowse(Context ctx,
            InnerTube.Song song, String browseId) throws Exception {
        JSONObject payload = new JSONObject()
                .put("browseId", browseId);
        String params = YTM_BROWSE_PARAMS.get(song.videoId);
        if (params != null && !params.isEmpty()) {
            payload.put("params", params);
        }
        JSONObject page = innertube(ctx, "browse", payload);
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
                .put("hl", ContentLocale.hl()).put("gl", ContentLocale.gl()).put("utcOffsetMinutes", 420);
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
        h.put("Accept-Language", ContentLocale.hl() + "-"
                + ContentLocale.gl() + "," + ContentLocale.hl()
                + ";q=0.9,en;q=0.8");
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
            // Semua non-200 InnerTube (sesi ditolak, 400,
            // 404 endpoint, 429, 5xx) = gagal dimuat, bukan
            // lirik tidak ada; retry tanpa login di atas
            // yang menentukan hasil akhirnya.
            markHttpError();
            return null;
        }
        try {
            return new JSONObject(r.body);
        } catch (Exception e) {
            markHttpError();
            return null;
        }
    }

    // ---- parsers ---------------------------------------------------------------

    private static final Pattern LRC_STAMP =
            Pattern.compile("\\[(\\d+):(\\d{2})(?:[.:](\\d{1,3}))?\\]");
    private static final Pattern LRC_WORD =
            Pattern.compile("<(\\d+):(\\d{2})(?:[.:](\\d{1,3}))?>([^<]*)");
    private static final Pattern LRC_OFFSET =
            Pattern.compile("(?i)\\[offset:\\s*([+-]?\\d+)\\s*\\]");

    public static List<Line> parseLrc(String text) {
        List<Line> lines = new ArrayList<>();
        if (text == null) return lines;
        // Audit v1.20-24: tag [offset:+/-ms] dulu dibuang.
        // Konvensi LRC: waktu efektif = tag - offset
        // (+500 = lirik tampil 500ms LEBIH AWAL, -500 =
        // lebih lambat), dijepit >= 0. Tag terakhir menang
        // dan berlaku untuk semua baris/kata.
        int offsetMs = 0;
        Matcher om = LRC_OFFSET.matcher(text);
        while (om.find()) {
            try { offsetMs = Integer.parseInt(om.group(1)); }
            catch (NumberFormatException ignored) {}
        }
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
            int firstStamp = times.get(0);
            for (int t : times) {
                if (rest.isEmpty()) continue;
                Line line = new Line();
                line.startMs = Math.max(0, t - offsetMs);
                // Word-tagged LRC: rest was rebuilt by joining the
                // timed fragments, which may be syllables; keep the
                // untagged text as ground truth when available.
                String untagged = raw.replaceAll("\\[[^\\]]*\\]", "")
                        .replaceAll("<[^>]*>", "").trim()
                        .replaceAll("\\s+", " ");
                line.text = untagged.isEmpty() ? rest : untagged;
                // Deep-copy words per stamp so end-fixing stays
                // per line. Audit v1.20-24: chorus berulang
                // [00:10][01:10] dengan tag kata <00:10.x>
                // dulu menyalin timing kata apa adanya untuk
                // pengulangan kedua (kata menyala di waktu
                // chorus pertama). Geser timing kata sebesar
                // selisih stamp pengulangan ini dari stamp
                // pertama, lalu terapkan offset yang sama.
                if (!words.isEmpty()) {
                    int shift = t - firstStamp;
                    line.words = new ArrayList<>();
                    for (Word w : words) {
                        line.words.add(new Word(
                                Math.max(0,
                                        w.startMs + shift - offsetMs),
                                0, w.text));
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
        final long retryAfterMs;
        HttpResult(int s, String b) { this(s, b, 0); }
        HttpResult(int s, String b, long retryAfterMs) {
            status = s; body = b; this.retryAfterMs = retryAfterMs;
        }
    }

    private static long parseRetryAfter(String v) {
        if (v == null || v.trim().isEmpty()) return 0;
        v = v.trim();
        try {
            return Math.max(0, Long.parseLong(v)) * 1000L;
        } catch (Exception ignored) {}
        try {
            java.text.SimpleDateFormat f = new java.text.SimpleDateFormat(
                    "EEE, dd MMM yyyy HH:mm:ss zzz",
                    java.util.Locale.US);
            f.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
            return Math.max(0,
                    f.parse(v).getTime() - System.currentTimeMillis());
        } catch (Exception ignored) {
            return 0;
        }
    }

    private static void noteRateLimit(HttpResult r) {
        if (!rateLimited(r.status)) return;
        String src = CURRENT_SOURCE.get();
        if (src == null || src.isEmpty()) return;
        long wait = r.retryAfterMs > 0 ? r.retryAfterMs
                : r.status == 429 ? 30000L : 10000L;
        SOURCE_COOLDOWN_UNTIL.put(src,
                System.currentTimeMillis() + wait);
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
        if (r.status == 408 || r.status == 425
                || r.status == 429 || r.status >= 500
                || r.status < 0) {
            HTTP_ERROR.set(true);
        }
        noteRateLimit(r);
        // 429 tidak di-retry 500 ms kemudian: itu rate
        // limit (terbukti LRCLIB 2026-12-28), retry secepat
        // itu hanya memperpanjang limit dan membuang
        // bandwidth; HTTP_ERROR di atas membuatnya tampil
        // gagal dimuat dan pass retry fetch() yang mencoba
        // lagi belakangan.
        if ((r.status == 502 || r.status == 504
                || r.status == -2
                || (r.status == 503 && r.retryAfterMs <= 1000))) {
            try { Thread.sleep(500); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return r;
            }
            HttpResult retry = httpOnce(method, url, headers, body);
            if (retry.status == 408 || retry.status == 425
                    || retry.status == 429 || retry.status >= 500
                    || retry.status < 0) {
                HTTP_ERROR.set(true);
            }
            noteRateLimit(retry);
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
            c.setRequestProperty("Accept-Encoding", "gzip");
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
            long retryAfter = parseRetryAfter(
                    c.getHeaderField("Retry-After"));
            InputStream in = status >= 400 ? c.getErrorStream()
                    : c.getInputStream();
            String text = "";
            if (in != null) {
                String enc = c.getHeaderField("Content-Encoding");
                InputStream bodyIn = enc != null
                        && enc.toLowerCase(java.util.Locale.US)
                                .contains("gzip")
                        ? new GZIPInputStream(in) : in;
                try (InputStream bin = bodyIn;
                     ByteArrayOutputStream bos =
                             new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = bin.read(buf)) > 0) {
                        bos.write(buf, 0, n);
                    }
                    text = new String(bos.toByteArray(),
                            StandardCharsets.UTF_8);
                }
            }
            completed = true;
            return new HttpResult(status, text, retryAfter);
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
