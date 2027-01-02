package com.denny.music;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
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
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Native port of the WebView lyrics stack (index.html, "lyrics"
 * section). Provider priority is Denny's order, unchanged:
 *   lrc.red -> Better Lyrics -> LRCLIB -> LyricsPlus -> UNISON
 *   -> Musixmatch -> Genius -> YouTube Music (dua terakhir
 *   sebelum YTM ditambah Beta v1.29.16; urutan lama utuh)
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
        /** TTML ttm:agent id mentah (penentuan singer sesudah parse). */
        public String agentId = "";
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
        /** Waktu hasil ini disimpan (cache plain lama boleh
         *  di-upgrade ke synced; 0 = baru). */
        public long cachedAtMs = 0;
        /** Cache persisten dari versi aturan pencocokan
         *  lama (sebelum stempel v1.27.7): hasil ini boleh
         *  jadi cadangan, tetapi layanan di atasnya wajib
         *  ditanya ulang sekali (mis. LRCLIB menang di
         *  v1.27.5 karena lrc.red ditolak gerbang lama,
         *  lalu cache sinkron itu mengunci selamanya). */
        public boolean staleRuleCache = false;
        public boolean hasLines() { return lines != null && !lines.isEmpty(); }
    }

    public interface Callback { void onResult(Result result); }

    // Pool berbatas, bukan cached tak terbatas. Inti =
    // maks supaya enam sumber + picker benar-benar jalan
    // bersamaan, tidak antre di belakang sedikit thread.
    private static final ExecutorService IO = new ThreadPoolExecutor(
            32, 32, 60L, TimeUnit.SECONDS,
            new LinkedBlockingQueue<Runnable>(256),
            r -> {
                Thread t = new Thread(r, "wavebeat-lyrics");
                t.setDaemon(true);
                return t;
            },
            (r, exec) -> {
                // Antrean penuh tidak boleh melempar ke main
                // thread / membatalkan callback.
                Thread t = new Thread(r, "wavebeat-lyrics-overflow");
                t.setDaemon(true);
                t.start();
            });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<String, Result> CACHE = new ConcurrentHashMap<>();
    // Sidik metadata pemilik entri CACHE (H17): videoId sama
    // tetapi metadata terkoreksi tidak mewarisi hasil lama.
    private static final Map<String, String> CACHE_META =
            new ConcurrentHashMap<>();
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
    private static final ThreadLocal<Long> SOURCE_DEADLINE =
            new ThreadLocal<>();
    private static final Map<String, Long> SOURCE_COOLDOWN_UNTIL =
            new ConcurrentHashMap<>();
    // v1.27.8: stempel versi aturan pencocokan lirik di
    // cache persisten (naik 2->3: artis soundtrack
    // ter-lokal + penolakan film/edisi lain, supaya hasil
    // salah Tulou Tagaloa / sumber bawah We're Back yang
    // tersimpan aturan 2 divalidasi ulang). Beta v1.29.26
    // naik 3->4: inisial artis ("B. Midler" = Bette
    // Midler), album soundtrack turunan segmen versi
    // judul, dan LyricsPlus tanpa metadata kini bisa
    // ketemu -- cache LRCLIB lama lagu seperti One Way
    // or Another (Hocus Pocus 2 Version) tidak boleh
    // mengunci lrc.red yang sekarang lolos. Entri tanpa
    // stempel ini divalidasi ulang sekali: rantai
    // layanan ditanya lagi, hasil lama hanya cadangan
    // bila rantai gagal/kosong. Naikkan angka ini setiap
    // aturan pencocokan berubah supaya cache lama tidak
    // mengunci hasil yang sekarang sudah bisa ketemu.
    private static final int LYRIC_RULE_VERSION = 4;
    // Validasi ulang cache lama yang gagal/tidak lengkap
    // tidak diulang tiap putar: jeda per lagu per proses.
    private static final Map<String, Long> RULE_REVALIDATE_AT =
            new ConcurrentHashMap<>();
    private static final long RULE_REVALIDATE_COOLDOWN_MS =
            30 * 60 * 1000L;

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
    /** 403: berhenti menanya sumber ini (mega#1); varian
     *  berikutnya hanya mengulang penolakan yang sama. */
    private static boolean forbidden(int status) {
        return status == 403;
    }

    private static boolean transportFailed(int status) {
        return status < 0 || status >= 500;
    }

    private static boolean sourceCoolingDown(String source) {
        Long until = SOURCE_COOLDOWN_UNTIL.get(source);
        return until != null && System.currentTimeMillis() < until;
    }

    /** Kunci lagu: videoId kosong tidak berbagi satu kunci
     *  untuk semua lagu (H17); pakai sidik metadata. */
    private static String songKey(InnerTube.Song song) {
        String vid = song == null || song.videoId == null
                ? "" : song.videoId.trim();
        return vid.isEmpty() ? "m|" + metadataKey(song) : vid;
    }

    /** Batasi ukuran cache proses (C7): buang entri sembarang
     *  selain yang baru ditulis bila melewati batas. */
    private static <K, V> void trimMap(Map<K, V> map, int cap,
                                       K keep) {
        if (map.size() <= cap) return;
        for (K k : new ArrayList<>(map.keySet())) {
            if (map.size() <= cap) break;
            if (keep == null || !keep.equals(k)) map.remove(k);
        }
    }

    private static void putCache(String key, InnerTube.Song song,
                                 Result r) {
        if (key == null || !usable(r)) return;
        CACHE.put(key, r);
        if (song != null) CACHE_META.put(key, metadataKey(song));
        CACHE_AT.put(key, r.cachedAtMs > 0 ? r.cachedAtMs
                : System.currentTimeMillis());
        trimMap(CACHE, 64, key);
        trimMap(CACHE_META, 64, key);
        trimMap(CACHE_AT, 64, key);
    }

    /** Offline sungguhan (C3): tanpa jaringan aktif jangan
     *  memprobe provider. Gagal membaca keadaan = anggap
     *  online supaya perilaku lama tidak berubah. */
    private static boolean isOffline(Context ctx) {
        if (ctx == null) return false;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network n = cm.getActiveNetwork();
            if (n == null) return true;
            NetworkCapabilities cap = cm.getNetworkCapabilities(n);
            return cap == null
                    || !cap.hasCapability(
                            NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** optString JSON null menjadi "null" (H2): saring di sini. */
    private static String jsonStr(JSONObject o, String key) {
        if (o == null || o.isNull(key)) return "";
        String v = o.optString(key);
        return v == null || "null".equals(v) ? "" : v;
    }

    /** Bersihkan teks tampilan dari provider (footer UNISON):
     *  buang kontrol/bidi/newline, batasi panjang. */
    private static String sanitizeDisplay(String v) {
        if (v == null) return "";
        String out = v.replaceAll(
                "[\\u0000-\\u001F\\u007F\\u200B-\\u200F"
                        + "\\u202A-\\u202E\\u2066-\\u2069\\uFEFF]",
                " ").replaceAll("\\s+", " ").trim();
        return out.length() > 60 ? out.substring(0, 60).trim() : out;
    }

    /** Entitas HTML umum + numerik untuk LRC/plain/QQ/TTML. */
    static String decodeEntities(String v) {
        if (v == null || v.indexOf('&') < 0) return v == null ? "" : v;
        String out = v;
        Matcher m = Pattern.compile(
                "&#(x[0-9a-fA-F]+|\\d+);").matcher(out);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(out, last, m.start());
            try {
                String g = m.group(1);
                int cp = g.startsWith("x")
                        ? Integer.parseInt(g.substring(1), 16)
                        : Integer.parseInt(g);
                if (cp > 0 && cp <= 0x10FFFF
                        && !(cp >= 0xD800 && cp <= 0xDFFF)) {
                    sb.appendCodePoint(cp);
                }
            } catch (Exception ignored) {}
            last = m.end();
        }
        sb.append(out, last, out.length());
        out = sb.toString();
        return out.replace("&nbsp;", " ")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&rsquo;", "\u2019")
                .replace("&lsquo;", "\u2018")
                .replace("&rdquo;", "\u201D")
                .replace("&ldquo;", "\u201C")
                .replace("&hellip;", "\u2026")
                .replace("&mdash;", "\u2014")
                .replace("&ndash;", "\u2013")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    /** Hapus semua cache lirik proses (hook Hapus cache, C7).
     *  Cache persisten ikut dibuang bila konteks diberikan. */
    public static void clearCaches(Context ctx) {
        CACHE.clear();
        CACHE_META.clear();
        CACHE_AT.clear();
        SOURCE_CACHE.clear();
        SOURCE_CACHE_META.clear();
        SOURCE_CACHE_AT.clear();
        SOURCE_ERROR.clear();
        SOURCE_PROBE_AT.clear();
        ENRICH_CACHE.clear();
        YTM_BROWSE_ID.clear();
        YTM_BROWSE_PARAMS.clear();
        if (ctx != null) {
            try { NativeData.setRaw(ctx, "__lyric_cache__", ""); }
            catch (Throwable ignored) {}
            // browseId tab Lirik persisten ikut dibuang:
            // id basi tidak boleh mengunci YTM sesudah
            // pengguna menghapus cache.
            try { NativeData.clearYtmLyricsBrowse(ctx); }
            catch (Throwable ignored) {}
        }
    }

    /** Sidik metadata lagu: hasil kosong untuk metadata lama
     *  (album kosong/durasi 0) tidak boleh mengunci probe
     *  setelah metadata membaik. */
    private static String metadataKey(InnerTube.Song song) {
        if (song == null) return "";
        return normText(cleanTitle(song.title)) + "|"
                + normText(cleanArtist(song.artist)) + "|"
                + normText(cleanTitle(cleanAlbum(song))) + "|"
                + song.durationSec;
    }

    private static String sourceKey(InnerTube.Song song, String source) {
        return songKey(song) + "|" + source + "|" + metadataKey(song);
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
        if (!feat.isEmpty() && first.isEmpty()) out.add(feat);
        if (!feat.isEmpty() && !first.isEmpty()
                && !normText(feat).equals(normText(first))) {
            out.add(first + " & " + feat);
            out.add(first + ", " + feat);
        }
        if (!artist.isEmpty() && !out.contains(artist)) {
            out.add(artist);
        }
        // Duo non-featuring: katalog tidak konsisten
        // "A & B" vs "A, B" (kunci cache Better Lyrics
        // persis bentuknya), jadi bentuk pasangannya
        // ikut ditanya sesudah bentuk aslinya.
        if (artist.contains(" & ")) {
            String comma = artist.replace(" & ", ", ");
            if (!out.contains(comma)) out.add(comma);
        } else if (artist.contains(", ")) {
            String amp = artist.replace(", ", " & ");
            if (!out.contains(amp)) out.add(amp);
        }
        if (out.isEmpty()) out.add(artist);
        return out;
    }

    /** Bentuk query tanpa apostrof untuk lrc.red saja:
     *  terbukti live 2026-12-31 match artist "Auli'i
     *  Cravalho" 0 hit, "Auli i Cravalho" (apostrof ->
     *  spasi) ketemu; search "Were Back" (apostrof
     *  dibuang) ketemu, "We're Back" tidak di halaman
     *  pertama. Termasuk okina Hawai'i (ʻ/ʼ). Sengaja
     *  TIDAK masuk titleForms/artistForms bersama:
     *  bentuk itu dipakai Better/LRCLIB/LyricsPlus/
     *  UNISON juga dan akan melipatgandakan query
     *  semua provider; gerbang judul/artis/durasi
     *  tetap yang menentukan kandidat lolos. */
    private static String apostropheForm(String s, boolean space) {
        if (s == null) return "";
        String out = s.replaceAll(
                "['\u2018\u2019\u02BB\u02BC`´]",
                space ? " " : "")
                .replaceAll("\\s+", " ").trim();
        return out.isEmpty() ? s : out;
    }

    /** Judul tanpa penanda remaster ("(Remastered 2011)",
     *  "- 2011 Remaster"): rekaman yang sama, tapi kunci
     *  cache Better Lyrics memakai judul bersihnya
     *  (terbukti live 2026-12-30: "Bohemian Rhapsody
     *  (Remastered 2011)" 401, judul bersih 200). Hanya
     *  remaster yang dibuang; Live/Acoustic/Remix/
     *  Explicit adalah versi lain dan tidak dibuang.
     *  "" bila tidak ada penanda remaster. */
    private static String remasterCleanTitle(InnerTube.Song song) {
        String title = cleanTitle(song.title);
        String out = title.replaceAll(
                "(?i)\\s*[\\(\\[][^)\\]]*\\bremaster(?:ed)?\\b"
                        + "[^)\\]]*[\\)\\]]", "")
                .replaceAll("(?i)\\s*-\\s*(?:\\d{4}\\s+)?"
                        + "remaster(?:ed)?(?:\\s+\\d{4})?\\s*$", "")
                .replaceAll("(?i)\\s*[\\(\\[]\\s*(?:single|ep)"
                        + "\\s*[\\)\\]]\\s*$", "")
                .replaceAll("(?i)\\s*-\\s*(?:single|ep)\\s*$", "")
                .trim();
        return out.isEmpty() || out.equals(title) ? "" : out;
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

    /** Album soundtrack turunan segmen judul: "(Hocus
     *  Pocus 2 Version)" -> film "Hocus Pocus 2", album
     *  "Hocus Pocus 2 (Original Soundtrack)" dst;
     *  "(From \"Moana 2\")" -> "Moana 2 (...)". Metadata
     *  album lagu bisa salah total (One Way or Another:
     *  album tertulis nama penyanyi pendamping "Kathy
     *  Najimy", durasi 0) padahal kunci cache Better
     *  Lyrics hanya menjawab album soundtrack aslinya
     *  (terbukti live v1.29.26: album salah/tanpa album/
     *  album=judul semua 401, album soundtrack + durasi
     *  147 = 200). Segmen bahasa/versi murni ("Japanese
     *  Version", "Acoustic Version") bukan nama film. */
    private static List<String> derivedSoundtrackAlbums(
            InnerTube.Song song) {
        List<String> out = new ArrayList<>();
        if (song == null) return out;
        String title = cleanTitle(song.title);
        Matcher m = Pattern.compile("[\\(\\[]([^)\\]]+)[\\)\\]]")
                .matcher(title);
        while (m.find()) {
            String seg = m.group(1).trim();
            String film = "";
            Matcher from = Pattern.compile(
                    "(?i)^from\\s+[\"\u201C]([^\"\u201D]{2,60})"
                            + "[\"\u201D].*$").matcher(seg);
            if (from.matches()) {
                film = from.group(1).trim();
            } else {
                String core = seg.replaceAll(
                        "(?i)\\s+(?:soundtrack\\s+)?version\\s*$",
                        "").trim();
                if (!core.equals(seg) && !core.isEmpty()) {
                    String coreNorm = normText(core);
                    boolean stop = coreNorm.isEmpty()
                            || languageTokensIn(coreNorm)
                                    .size() == coreNorm
                                            .split(" ").length;
                    for (String mark : HARD_VERSION_MARKS) {
                        if (coreNorm.equals(mark)) stop = true;
                    }
                    if (coreNorm.equals("original")
                            || coreNorm.equals("album")
                            || coreNorm.equals("single")
                            || coreNorm.equals("ep")
                            || coreNorm.equals("deluxe")
                            || coreNorm.equals("explicit")
                            || coreNorm.equals("clean")) {
                        stop = true;
                    }
                    if (!stop) film = core;
                }
            }
            if (film.isEmpty()) continue;
            String[] forms = {
                    film + " (Original Soundtrack)",
                    film + " (Original Motion Picture"
                            + " Soundtrack)",
                    film + " [Soundtrack]",
                    film};
            for (String f : forms) {
                if (!out.contains(f)) out.add(f);
            }
        }
        return out;
    }

    /** True bila album lagu tidak cocok dengan album
     *  soundtrack turunan judulnya: metadata album
     *  dicurigai salah (nama orang lain, album lain),
     *  pelengkapan metadata wajib jalan walau album
     *  terisi dan durasi diketahui. */
    private static boolean albumSuspect(InnerTube.Song song) {
        List<String> derived = derivedSoundtrackAlbums(song);
        if (derived.isEmpty()) return false;
        String want = normText(stripBracketed(
                dashTailClean(cleanTitle(cleanAlbum(song)))));
        for (String d : derived) {
            if (normText(stripBracketed(
                    dashTailClean(cleanTitle(d)))).equals(want)) {
                return false;
            }
        }
        return true;
    }

    /** Petunjuk album: album lagu, album soundtrack
     *  turunan segmen judul, judul (single dinamai
     *  seperti lagunya), lalu tanpa album. */
    private static List<String> albumHints(InnerTube.Song song) {
        List<String> out = new ArrayList<>();
        String album = cleanTitle(cleanAlbum(song));
        if (!album.isEmpty()) out.add(album);
        String bare = stripBracketed(album).trim();
        if (!bare.isEmpty() && !out.contains(bare)) out.add(bare);
        String noSingle = album.replaceAll(
                "(?i)\\s*-\\s*(single|ep)\\s*$", "").trim();
        if (!noSingle.isEmpty() && !out.contains(noSingle)) {
            out.add(noSingle);
        }
        for (String d : derivedSoundtrackAlbums(song)) {
            if (!out.contains(d)) out.add(d);
        }
        String title = cleanTitle(song.title);
        if (!title.isEmpty() && !out.contains(title)) out.add(title);
        String seg = bracketSegmentRaw(title);
        if (!seg.isEmpty() && !altTitleSegment(title).isEmpty()
                && !out.contains(seg)) {
            out.add(seg);
        }
        String albumLow = album.toLowerCase(java.util.Locale.US);
        boolean hasTypeTail = albumLow.endsWith("- single")
                || albumLow.endsWith("- ep");
        if (!album.isEmpty() && !hasTypeTail) {
            if (!out.contains(album + " - Single")) {
                out.add(album + " - Single");
            }
            if (!out.contains(album + " - EP")) {
                out.add(album + " - EP");
            }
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
    // v1.27.7 (Denny): sedetail diagnostik cover bergerak:
    // per layanan ada kandidat, alasan penolakan, HTTP,
    // dan cache/probe-nya, bukan hanya berhasil/tidak ada.
    private static volatile String lastLyricDiag = "";
    private static volatile String lastFetchKey = "";
    // Beta v1.29.25 (Denny: semua sumber harus ditanya):
    // probe latar semua sumber per lagu yang sedang
    // berjalan, supaya diagnostik menyebut "sedang
    // ditanya" (bukan "belum ditanya") dan tidak ada
    // probe ganda untuk lagu yang sama.
    private static final java.util.Set<String>
            ALL_SOURCES_PROBE_PENDING =
            java.util.Collections.newSetFromMap(
                    new ConcurrentHashMap<String, Boolean>());

    private static final class SourceDiag {
        final String source;
        final long startedAt = System.currentTimeMillis();
        final List<String> http = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        SourceDiag(String source) { this.source = source; }
    }

    private static final ThreadLocal<SourceDiag> CURRENT_DIAG =
            new ThreadLocal<>();
    // Detail probe terakhir per lagu+sumber (kunci
    // sourceKey), untuk Diagnostik lirik dan Diagnostik
    // lirik album. Tanpa token/email/lokasi: URL dicatat
    // host+path saja, query dibuang.
    private static final Map<String, String> SOURCE_DIAG =
            new ConcurrentHashMap<>();

    private static void diagEvent(String text) {
        SourceDiag d = CURRENT_DIAG.get();
        if (d == null || text == null || text.isEmpty()) return;
        synchronized (d) {
            if (d.events.size() >= 48) return;
            if (!d.events.isEmpty()
                    && d.events.get(d.events.size() - 1)
                            .equals(text)) return;
            d.events.add(text);
        }
    }

    private static void diagHttp(String method, String url,
                                 int status) {
        SourceDiag d = CURRENT_DIAG.get();
        if (d == null) return;
        String clean = url == null ? "" : url;
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int h = clean.indexOf('#');
        if (h >= 0) clean = clean.substring(0, h);
        synchronized (d) {
            if (d.http.size() < 40) {
                d.http.add(method + " " + clean + " -> "
                        + status);
            }
        }
    }

    private static String diagAge(long at) {
        if (at <= 0) return "tidak diketahui";
        long sec = Math.max(0,
                (System.currentTimeMillis() - at) / 1000);
        if (sec < 60) return sec + " dtk lalu";
        if (sec < 3600) return (sec / 60) + " mnt lalu";
        if (sec < 86400) return (sec / 3600) + " jam lalu";
        return (sec / 86400) + " hari lalu";
    }

    private static boolean hasWordTiming(Result r) {
        if (r == null || r.lines == null) return false;
        for (Line l : r.lines) {
            if (l.words != null && !l.words.isEmpty()) return true;
            if (l.backingWords != null
                    && !l.backingWords.isEmpty()) return true;
        }
        return false;
    }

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
            // Hasil telat lagu lama tidak menimpa diagnostik
            // lagu yang sedang dibuka.
            if (!lastFetchKey.isEmpty()
                    && !lastFetchKey.equals(songKey(song))) return;
            String vid = song.videoId == null ? "" : song.videoId;
            StringBuilder sb = new StringBuilder();
            sb.append(sanitizeDisplay(song.title));
            String diagArtist = InnerTube.cleanArtistText(
                    song.artist == null ? "" : song.artist,
                    song.artistId);
            if (!diagArtist.isEmpty()) {
                sb.append(" — ").append(sanitizeDisplay(diagArtist));
            }
            sb.append("\n");
            sb.append("Album: ")
                    .append(sanitizeDisplay(cleanAlbum(song)))
                    .append(" | durasi: ").append(song.durationSec)
                    .append(" dtk | videoId: ").append(vid)
                    .append("\n");
            sb.append("Waktu: ").append(new java.text.SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss z", java.util.Locale.ROOT)
                    .format(new java.util.Date())).append("\n");
            Result persistent = loadPersistent(ctx, song);
            sb.append("Cache persisten: ");
            if (usable(persistent)) {
                sb.append("sumber=").append(persistent.source)
                        .append(" aturan=")
                        .append(persistent.staleRuleCache
                                ? "lama (divalidasi ulang)"
                                : "baru")
                        .append(" disimpan ")
                        .append(diagAge(persistent.cachedAtMs));
            } else {
                sb.append("tidak ada");
            }
            Result proc = CACHE.get(songKey(song));
            sb.append(" | cache proses: ")
                    .append(usable(proc) ? proc.source : "tidak ada")
                    .append("\n");
            for (String src : SOURCES) {
                String key = sourceKey(song, src);
                Result hit = sourceCacheHit(song, src);
                String state;
                if (usable(hit)) {
                    state = hit.hasLines()
                            ? "berhasil (sinkron)"
                            : "berhasil (teks biasa)";
                } else if (sourceHadError(vid, src)) {
                    state = "gagal dimuat (jaringan/server)";
                } else if (SOURCE_IN_FLIGHT.containsKey(key)
                        || allSourcesProbePending(song)) {
                    state = "sedang ditanya";
                } else if (SOURCE_PROBE_AT.containsKey(key)) {
                    state = "tidak ada liriknya";
                } else {
                    state = "belum ditanya";
                }
                sb.append("• ").append(src).append(": ")
                        .append(state);
                if (usable(hit)) {
                    sb.append(" | baris=")
                            .append(hit.hasLines()
                                    ? hit.lines.size() : 0)
                            .append(" kata-per-kata=")
                            .append(hasWordTiming(hit)
                                    ? "ada" : "tidak");
                }
                Long probeAt = SOURCE_PROBE_AT.get(key);
                if (probeAt != null) {
                    long ttl = sourceHadError(vid, src)
                            ? PROBE_ERROR_TTL_MS
                            : PROBE_EMPTY_TTL_MS;
                    long remain = ttl
                            - (System.currentTimeMillis() - probeAt);
                    sb.append(" | probe ").append(diagAge(probeAt))
                            .append(" sisa TTL ")
                            .append(Math.max(0, remain / 1000))
                            .append(" dtk");
                }
                Long cool = SOURCE_COOLDOWN_UNTIL.get(src);
                if (cool != null
                        && cool > System.currentTimeMillis()) {
                    sb.append(" | cooldown ")
                            .append((cool
                                    - System.currentTimeMillis())
                                    / 1000)
                            .append(" dtk");
                }
                sb.append("\n");
                String detail = SOURCE_DIAG.get(key);
                if (detail != null && !detail.isEmpty()) {
                    for (String line : detail.split("\n")) {
                        sb.append("  ").append(line).append("\n");
                    }
                }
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
        String key = songKey(song);
        lastFetchKey = key;
        // v1.6.7: cache otomatis tidak boleh menimpa pilihan
        // sumber Denny untuk lagu ini.
        String pref = effectivePref(ctx, vid);
        Result cached = CACHE.get(key);
        String cachedMeta = CACHE_META.get(key);
        if (cached != null && cachedMeta != null
                && !cachedMeta.equals(metadataKey(song))) {
            cached = null;
        }
        if (cached != null && !pref.isEmpty()
                && !pref.equals(cached.source)) cached = null;
        if (cached == null) {
            cached = loadPersistent(ctx, song);
            if (cached != null && !pref.isEmpty()
                    && !pref.equals(cached.source)) cached = null;
            if (cached != null) putCache(key, song, cached);
        }
        // Plain lama (mis. YTM) tidak boleh mengunci synced
        // selamanya: sesudah 30 menit probe ulang, plain
        // lama tetap jadi cadangan bila probe gagal/kosong.
        // v1.27.7: cache persisten aturan lama juga begitu,
        // termasuk yang sinkron: Beyond Moana 2 tersimpan
        // LRCLIB dari v1.27.5 (lrc.red ditolak gerbang
        // soundtrack lama) dan fetch langsung
        // mengembalikannya selamanya, jadi lrc.red tidak
        // pernah ditanya ulang sesudah diperbaiki di
        // v1.27.6. Sekarang rantai ditanya sekali lagi,
        // hasil lama hanya cadangan; hasil rantai lengkap
        // distempel aturan baru dan tidak divalidasi lagi.
        Result plainStale = null;
        if (cached != null && cached.staleRuleCache) {
            Long reAt = RULE_REVALIDATE_AT.get(key);
            boolean cooling = reAt != null
                    && System.currentTimeMillis() - reAt
                            < RULE_REVALIDATE_COOLDOWN_MS;
            if (!cooling) {
                plainStale = cached;
                cached = null;
                RULE_REVALIDATE_AT.put(key,
                        System.currentTimeMillis());
            }
        }
        if (cached != null && !cached.hasLines()) {
            Long at = CACHE_AT.get(key);
            long cachedAt = at != null ? at : cached.cachedAtMs;
            if (cachedAt > 0 && System.currentTimeMillis()
                    - cachedAt > 30 * 60 * 1000L) {
                plainStale = cached;
                cached = null;
            }
        }
        if (cached == null && isOffline(ctx)) {
            // C3: offline jangan memprobe delapan provider.
            // Diagnostik tetap ditulis untuk lagu ini
            // (sumber belum ditanya karena offline), bukan
            // sisa laporan lagu sebelumnya.
            final Result off = plainStale;
            recordLyricDiagnostics(ctx, song, off);
            MAIN.post(() -> cb.onResult(off));
            return;
        }
        if (cached != null) {
            final Result hit = cached;
            // Beta v1.29.25: cache hit tidak boleh membuat
            // sumber lain "belum ditanya". Semua sumber
            // tetap ditanya di latar (cache/probe segar
            // dihormati, yang sedang jalan di-joini);
            // tampilan cache tidak menunggu mereka.
            ensureAllSourcesProbed(ctx, song, hit);
            // Diagnostik ikut diperbarui dari cache, bukan
            // sisa laporan lama sebelum update (Beyond:
            // laporan lama bilang lrc.red tidak ada padahal
            // yang jalan cache LRCLIB aturan lama).
            recordLyricDiagnostics(ctx, song, hit);
            MAIN.post(() -> cb.onResult(hit));
            return;
        }
        synchronized (IN_FLIGHT) {
            List<Callback> waiting = IN_FLIGHT.get(key);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            waiting = new ArrayList<>();
            waiting.add(cb);
            IN_FLIGHT.put(key, waiting);
        }
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        final Result stalePlain = plainStale;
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
            boolean staleFallbackUsed = false;
            if (stalePlain != null && (!usable(r)
                    || (!r.hasLines()
                        && !betterThan(r, stalePlain, pref))
                    || (incomplete
                        && !betterThan(r, stalePlain, pref)))) {
                // Rantai gagal/kosong/tidak lengkap dan
                // tidak lebih baik: cadangan lama dipakai,
                // tetapi TIDAK distempel aturan baru
                // (staleRuleCache tetap), jadi validasi
                // dicoba lagi sesudah jeda/proses berikut.
                r = stalePlain;
                incomplete = false;
                staleFallbackUsed = true;
            } else if (stalePlain != null && usable(r)
                    && !incomplete) {
                // Rantai lengkap menjawab: hasil ini yang
                // berlaku sekarang (sumber atas ketemu,
                // atau memang hanya sumber ini yang ada).
                // Rantai tidak lengkap yang lebih baik tidak
                // distempel: belum tersimpan persisten, jadi
                // validasi berikutnya tetap jalan sesudah
                // jeda, bukan langsung mengunci.
                r.staleRuleCache = false;
                RULE_REVALIDATE_AT.remove(key);
            }
            // v1.8.0: jangan timpa pilihan manual yang berubah
            // di tengah fetch; jangan cache hasil tidak lengkap.
            String prefNow = effectivePref(app, vid);
            if (r != null && !incomplete
                    && !higherSourceFailed(song, r, prefNow)
                    && (prefNow.isEmpty() || prefNow.equals(r.source))) {
                putCache(key, song, r);
                savePersistent(app, song, r);
            }
            ensureAllSourcesProbed(app, song, r);
            recordLyricDiagnostics(app, song, r);
            final List<Callback> cbs;
            synchronized (IN_FLIGHT) { cbs = IN_FLIGHT.remove(key); }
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
            if (cbs != null && (r == null || incomplete
                    || staleFallbackUsed) && anyInFlight) {
                try {
                    Result late = fetchSync(app, song);
                    boolean lateIncomplete = Boolean.TRUE.equals(
                            FETCH_INCOMPLETE.get());
                    String prefLate0 = effectivePref(app, vid);
                    if (usable(late)
                            && betterThan(late, r, prefLate0)) {
                        late.staleRuleCache = false;
                        RULE_REVALIDATE_AT.remove(key);
                        ensureAllSourcesProbed(app, song, late);
                        recordLyricDiagnostics(app, song, late);
                        String prefLate = prefLate0;
                        if (!lateIncomplete
                                && !higherSourceFailed(
                                        song, late, prefLate)
                                && (prefLate.isEmpty()
                                    || prefLate.equals(late.source))) {
                            putCache(key, song, late);
                            savePersistent(app, song, late);
                        }
                        MAIN.post(() -> {
                            for (Callback c : cbs) {
                                try { c.onResult(late); }
                                catch (Throwable ignored) {}
                            }
                        });
                    } else if (usable(late) && !lateIncomplete
                            && !higherSourceFailed(
                                    song, late, prefLate0)
                            && betterThan(late, CACHE.get(key),
                                    prefLate0)) {
                        putCache(key, song, late);
                        savePersistent(app, song, late);
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private static boolean betterThan(Result a, Result b) {
        return betterThan(a, b, "");
    }

    /** C2: hasil telat dari sumber pilihan eksplisit selalu
     *  menang atas hasil rantai, walau plain vs synced. */
    private static boolean betterThan(Result a, Result b,
                                      String pref) {
        if (!usable(a)) return false;
        if (pref != null && !pref.isEmpty()
                && pref.equals(a.source)
                && (b == null || !pref.equals(b.source))) {
            return true;
        }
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

    /** Sumber di atas hasil ini gagal jaringan: hasil
     *  bawah boleh ditampilkan, tetapi tidak boleh
     *  dikunci cache persisten/proses seolah sumber atas
     *  memang kosong (My Wish For You: lrc.red/LyricsPlus
     *  gagal jaringan, hasil bawah terstempel aturan baru
     *  dan sumber atas tidak pernah ditanya lagi).
     *  Buka berikutnya rantai ditanya lagi; hasil bawah
     *  tetap ada di SOURCE_CACHE jadi murah. Pilihan
     *  eksplisit Denny tidak diganggu. */
    private static boolean higherSourceFailed(
            InnerTube.Song song, Result r, String pref) {
        if (!usable(r) || song == null) return false;
        if (pref != null && pref.equals(r.source)) return false;
        String vid = song.videoId == null ? "" : song.videoId;
        for (String src : SOURCES) {
            if (src.equals(r.source)) return false;
            if (sourceHadError(vid, src)) return true;
        }
        return false;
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
        boolean known = false;
        for (String src : SOURCES) {
            if (src.equals(source)) known = true;
        }
        if (!known) return;
        if (usable(result) && !source.equals(result.source)) return;
        NativeData.setLyricSource(ctx, videoId, source);
        if (usable(result)) {
            CACHE.put(videoId, result);
            CACHE_META.remove(videoId);
            trimMap(CACHE, 64, videoId);
            CACHE_AT.put(videoId, System.currentTimeMillis());
            SOURCE_CACHE.put(videoId + "|" + source, result);
            SOURCE_CACHE_META.remove(videoId + "|" + source);
            SOURCE_CACHE_AT.put(videoId + "|" + source,
                    System.currentTimeMillis());
            trimMap(SOURCE_CACHE, 128, videoId + "|" + source);
            SOURCE_ERROR.remove(videoId + "|" + source);
            String prefix = videoId + "|" + source;
            for (String k : new ArrayList<>(SOURCE_PROBE_AT.keySet())) {
                if (k.equals(prefix) || k.startsWith(prefix + "|")) {
                    SOURCE_PROBE_AT.remove(k);
                }
            }
        }
    }

    // ---- cache persisten lirik (C3) -------------------------------
    // Maks 20 lagu / ±512 KB di NativeData; kunci videoId +
    // sidik metadata, jadi metadata terkoreksi tidak mewarisi
    // lirik lama. Hanya hasil usable yang disimpan.

    private static JSONObject wordJson(Word w) throws Exception {
        return new JSONObject().put("s", w.startMs)
                .put("e", w.endMs).put("t", w.text);
    }

    private static List<Word> wordsFromJson(JSONArray arr) {
        if (arr == null || arr.length() == 0) return null;
        List<Word> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            out.add(new Word(o.optInt("s"), o.optInt("e"),
                    jsonStr(o, "t")));
        }
        return out.isEmpty() ? null : out;
    }

    private static synchronized void savePersistent(
            Context ctx, InnerTube.Song song, Result r) {
        if (ctx == null || song == null || !usable(r)
                || song.videoId == null || song.videoId.isEmpty()) {
            return;
        }
        try {
            JSONObject root;
            String raw = NativeData.getRaw(ctx, "__lyric_cache__", "");
            try {
                root = raw == null || raw.isEmpty()
                        ? new JSONObject() : new JSONObject(raw);
            } catch (Exception e) {
                root = new JSONObject();
            }
            JSONObject existing = root.optJSONObject(song.videoId);
            if (existing != null && !r.hasLines()
                    && metadataKey(song).equals(
                            jsonStr(existing, "meta"))
                    && existing.optJSONArray("lines") != null
                    && existing.optJSONArray("lines").length() > 0) {
                return;
            }
            JSONObject entry = new JSONObject();
            entry.put("meta", metadataKey(song));
            entry.put("rule", r.staleRuleCache ? 0
                    : LYRIC_RULE_VERSION);
            entry.put("source", r.source);
            entry.put("url", r.sourceUrl);
            entry.put("footer", r.footer);
            entry.put("at", System.currentTimeMillis());
            if (r.hasLines()) {
                JSONArray lines = new JSONArray();
                for (Line l : r.lines) {
                    JSONObject o = new JSONObject();
                    o.put("s", l.startMs).put("e", l.endMs)
                            .put("t", l.text).put("g", l.singer)
                            .put("bt", l.backingText)
                            .put("bs", l.backingStartMs)
                            .put("be", l.backingEndMs);
                    if (l.words != null) {
                        JSONArray ws = new JSONArray();
                        for (Word w : l.words) ws.put(wordJson(w));
                        o.put("w", ws);
                    }
                    if (l.backingWords != null) {
                        JSONArray ws = new JSONArray();
                        for (Word w : l.backingWords) {
                            ws.put(wordJson(w));
                        }
                        o.put("bw", ws);
                    }
                    lines.put(o);
                }
                entry.put("lines", lines);
            } else {
                entry.put("plain", r.plain);
            }
            root.put(song.videoId, entry);
            // Pangkas tertua sampai 20 lagu / 512 KB.
            while (root.length() > 20
                    || root.toString().length() > 512 * 1024) {
                String oldest = null;
                long oldestAt = Long.MAX_VALUE;
                java.util.Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (k.equals(song.videoId)) continue;
                    long at = root.optJSONObject(k) == null ? 0
                            : root.optJSONObject(k).optLong("at");
                    if (at < oldestAt) { oldestAt = at; oldest = k; }
                }
                if (oldest == null) break;
                root.remove(oldest);
            }
            if (root.toString().length() <= 512 * 1024) {
                NativeData.setRaw(ctx, "__lyric_cache__",
                        root.toString());
            }
        } catch (Throwable ignored) {}
    }

    private static Result loadPersistent(Context ctx,
                                         InnerTube.Song song) {
        if (ctx == null || song == null || song.videoId == null
                || song.videoId.isEmpty()) return null;
        try {
            String raw = NativeData.getRaw(ctx, "__lyric_cache__", "");
            if (raw == null || raw.isEmpty()) return null;
            JSONObject entry = new JSONObject(raw)
                    .optJSONObject(song.videoId);
            if (entry == null) return null;
            if (!metadataKey(song).equals(jsonStr(entry, "meta"))) {
                return null;
            }
            Result r = new Result();
            r.source = jsonStr(entry, "source");
            r.sourceUrl = jsonStr(entry, "url");
            r.footer = jsonStr(entry, "footer");
            r.cachedAtMs = entry.optLong("at");
            r.staleRuleCache = entry.optInt("rule", 0)
                    != LYRIC_RULE_VERSION;
            JSONArray lines = entry.optJSONArray("lines");
            if (lines != null && lines.length() > 0) {
                r.lines = new ArrayList<>();
                for (int i = 0; i < lines.length(); i++) {
                    JSONObject o = lines.optJSONObject(i);
                    if (o == null) continue;
                    Line l = new Line();
                    l.startMs = o.optInt("s");
                    l.endMs = o.optInt("e");
                    l.text = jsonStr(o, "t");
                    l.singer = o.optInt("g", 1) == 2 ? 2 : 1;
                    l.backingText = jsonStr(o, "bt");
                    l.backingStartMs = o.optInt("bs");
                    l.backingEndMs = o.optInt("be");
                    l.words = wordsFromJson(o.optJSONArray("w"));
                    l.backingWords =
                            wordsFromJson(o.optJSONArray("bw"));
                    r.lines.add(l);
                }
                if (r.lines.isEmpty()) return null;
            } else {
                r.plain = jsonStr(entry, "plain");
                if (r.plain.trim().isEmpty()) return null;
            }
            return usable(r) ? r : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Blocking fetch through the provider chain. Call off-main. */
    public static Result fetchSync(Context ctx, InnerTube.Song song) {
        FETCH_INCOMPLETE.set(false);
        if (song == null) return null;
        if (isOffline(ctx)) {
            Result hit = CACHE.get(songKey(song));
            if (usable(hit)) return hit;
            return loadPersistent(ctx, song);
        }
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
                r = prefFuture.get(3,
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
                    || SOURCE_CACHE.containsKey(songKey(song) + "|" + src);
            if (!cachedHit && emptyProbedFresh(song, src)) {
                skippedEmpty[i] = true;
                fs.add(null);
                continue;
            }
            // Beta v1.29.25 (Denny): YouTube Music juga
            // ditanya sejak awal bersama semua sumber,
            // tidak ditunda sampai sumber atas kosong.
            // Urutan pemenang tidak berubah; hasil plain
            // YTM tetap prioritas terakhir.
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
            int last = SOURCES.length - 1;
            boolean pending = false;
            plainFallback = null;
            for (int i = 0; i < SOURCES.length; i++) {
                boolean done = skippedEmpty[i]
                        || (fs.get(i) != null && fs.get(i).isDone());
                if (!done) {
                    // Tinggal YTM yang belum selesai dan sudah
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
                    if (lower != null && elapsed >= 3000) {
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
            "LRCLIB", "LyricsPlus", "UNISON", "Musixmatch",
            "Genius", "YouTube Music"};
    private static final Map<String, Result> SOURCE_CACHE =
            new ConcurrentHashMap<>();
    // Sidik metadata + waktu tiap entri SOURCE_CACHE:
    // kunci errKey (vid|sumber) tidak boleh melewati
    // metadata terkoreksi, dan plain lama boleh di-upgrade.
    private static final Map<String, String> SOURCE_CACHE_META =
            new ConcurrentHashMap<>();
    private static final Map<String, Long> SOURCE_CACHE_AT =
            new ConcurrentHashMap<>();
    private static final Map<String, Long> CACHE_AT =
            new ConcurrentHashMap<>();

    /** Entri SOURCE_CACHE yang masih sah untuk metadata
     *  lagu ini (meta kosong = pilihan eksplisit Denny). */
    private static Result sourceCacheHit(InnerTube.Song song,
                                         String source) {
        String key = sourceKey(song, source);
        Result c = SOURCE_CACHE.get(key);
        if (c != null) return c;
        String vid = song == null || song.videoId == null
                ? "" : song.videoId;
        String errKey = vid.isEmpty()
                ? songKey(song) + "|" + source
                : errorKey(vid, source);
        c = SOURCE_CACHE.get(errKey);
        if (c == null) return null;
        String meta = SOURCE_CACHE_META.get(errKey);
        if (meta != null && !meta.equals(metadataKey(song))) {
            return null;
        }
        return c;
    }

    private static boolean plainCacheStale(String cacheKey,
                                           Result r) {
        if (r == null || r.hasLines()) return false;
        Long at = SOURCE_CACHE_AT.get(cacheKey);
        long t = at != null ? at : r.cachedAtMs;
        return t > 0 && System.currentTimeMillis() - t
                > 30 * 60 * 1000L;
    }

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
        if (song != null) lastFetchKey = songKey(song);
        fetchAllSources(ctx, song, retryFailed, retrySource,
                false, cb, null);
    }

    /**
     * Beta v1.29.25 (Denny): semua sumber wajib ditanya
     * untuk lagu yang diputar, termasuk bila hasil cache
     * atau sumber atas sudah menang lebih dulu. Probe
     * berjalan di latar dan meng-joini fetch yang sudah
     * jalan (fetchSourceSync dedupe per lagu+sumber),
     * menghormati cache hasil dan probe kosong/gagal
     * yang masih segar; diagnostik ditulis ulang saat
     * semua sumber selesai menjawab.
     */
    /** Hasil terbaik yang sudah diketahui untuk lagu ini:
     *  hasil terpakai/cache, ditingkatkan hasil probe
     *  sumber yang lebih baik (probe latar yang menemukan
     *  lrc.red tidak boleh tertimpa diagnostik "Dipakai:
     *  LRCLIB" dari cache lama). */
    private static Result bestKnownResult(
            Context ctx, InnerTube.Song song, Result used) {
        // Pilihan sumber eksplisit Denny tetap yang
        // "dipakai" walau probe menemukan sumber lain.
        String pref = effectivePref(ctx,
                song == null ? "" : song.videoId);
        if (!pref.isEmpty()) {
            if (usable(used) && pref.equals(used.source)) {
                return used;
            }
            Result prefHit = sourceCacheHit(song, pref);
            if (usable(prefHit)) return prefHit;
        }
        Result best = usable(used) ? used
                : CACHE.get(songKey(song));
        for (String src : SOURCES) {
            Result hit = sourceCacheHit(song, src);
            if (usable(hit) && betterThan(hit, best)) {
                best = hit;
            }
        }
        return best;
    }

    private static boolean allSourcesProbePending(
            InnerTube.Song song) {
        String prefix = songKey(song) + "|";
        for (String k : ALL_SOURCES_PROBE_PENDING) {
            if (k.startsWith(prefix)) return true;
        }
        return false;
    }

    private static void ensureAllSourcesProbed(
            Context ctx, InnerTube.Song song, Result used) {
        if (song == null || isOffline(ctx)) return;
        // Dedupe per lagu + metadata: probe yang jalan
        // dengan metadata lama (album salah/durasi 0)
        // tidak boleh memblokir probe metadata terkoreksi
        // untuk videoId yang sama.
        final String key = songKey(song) + "|"
                + metadataKey(song);
        if (!ALL_SOURCES_PROBE_PENDING.add(key)) return;
        final Context app = ctx == null ? null
                : ctx.getApplicationContext();
        try {
            fetchAllSources(app, song, false, "", false,
                    available -> {},
                    () -> {
                        ALL_SOURCES_PROBE_PENDING.remove(key);
                        recordLyricDiagnostics(app, song,
                                bestKnownResult(app, song,
                                        used));
                    });
        } catch (Throwable ignored) {
            ALL_SOURCES_PROBE_PENDING.remove(key);
        }
    }

    private static void fetchAllSources(Context ctx,
                                       InnerTube.Song song,
                                       boolean retryFailed,
                                       String retrySource,
                                       boolean forceEmptyProbe,
                                       SourcesCallback cb,
                                       Runnable onAllDone) {
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        IO.execute(() -> {
          // onAllDone (probe latar semua sumber) wajib
          // jalan walau badan probe melempar: tanpa ini
          // tanda pending tidak pernah dibersihkan dan
          // lagu itu tidak pernah diprobe lagi seproses.
          try {
            java.util.Map<String, Result> out =
                    new java.util.LinkedHashMap<>();
            java.util.List<java.util.concurrent.Future<?>> fs =
                    new ArrayList<>();
            String vid = song == null || song.videoId == null
                    ? "" : song.videoId;
            // Beta v1.29.25 (Denny: tanya semua): delapan
            // sumber mulai bersamaan, tidak ada yang antre
            // di belakang permit sampai tenggat picker.
            java.util.concurrent.Semaphore gate =
                    new java.util.concurrent.Semaphore(
                            SOURCES.length, true);
            java.util.Set<String> started =
                    java.util.Collections.synchronizedSet(
                            new java.util.HashSet<String>());
            boolean offline = isOffline(app);
            for (String src : SOURCES) {
                String key = sourceKey(song, src);
                String errKey = errorKey(vid, src);
                Result cached = sourceCacheHit(song, src);
                if (cached != null && plainCacheStale(
                        SOURCE_CACHE.containsKey(key) ? key : errKey,
                        cached)) {
                    cached = null;
                }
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
                // mega#9: retry satu baris hanya memprobe
                // baris itu, bukan semua yang gagal.
                boolean force = (!retrySource.isEmpty()
                        ? src.equals(retrySource)
                        : (retryFailed && failedBefore))
                        // Diagnostik lirik album: hasil kosong
                        // segar DAN gagal jaringan tetap
                        // ditanya ulang (tujuan diagnostik
                        // membuktikan sekarang; gagal jaringan
                        // bukan kosong), cache hasil usable
                        // dan cooldown 429/503 tetap dihormati.
                        || (forceEmptyProbe
                            && !sourceCoolingDown(src))
                        || SOURCE_IN_FLIGHT.containsKey(key);
                if ((fresh && !force) || offline) {
                    // Hasil probe terakhir masih berlaku /
                    // offline: tidak menanya server lagi.
                    fs.add(null);
                    continue;
                }
                final boolean joiner =
                        SOURCE_IN_FLIGHT.containsKey(key);
                fs.add(IO.submit(() -> {
                    boolean acquired = false;
                    try {
                        // mega3#3: penunggu in-flight tidak
                        // memegang permit; permit hanya untuk
                        // probe yang benar-benar mulai.
                        if (!joiner) {
                            gate.acquire();
                            acquired = true;
                        }
                        started.add(src);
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
                // Probe latar semua sumber + diagnostik
                // album menunggu semua sumber benar-benar
                // selesai, bukan berhenti saat sumber
                // pertama menang. Tenggat sumber 40 dtk
                // mulai SESUDAH pelengkapan metadata (s.d.
                // 8 dtk) dan unduhan berjalan dapat tenggang
                // 15 dtk, jadi probe latar menunggu 70 dtk:
                // 45 dtk lama memutus penantian selagi
                // sumber masih ditanya dan diagnostik akhir
                // tertulis "sedang ditanya" tanpa pembaruan.
                // Diagnostik album tetap 45 dtk (latch-nya).
                boolean waitAll = forceEmptyProbe
                        || onAllDone != null;
                if (waitAll) {
                    long waitMs = onAllDone != null
                            && !forceEmptyProbe ? 70000 : 45000;
                    if (elapsed >= waitMs) break;
                } else {
                    if (elapsed >= 8000 && anyAvailable) break;
                    if (elapsed >= 18000) break;
                }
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
                if (f != null && !f.isDone()
                        && started.contains(SOURCES[i])) {
                    // C7: yang masih antre permit belum pernah
                    // ditanya, bukan gagal. Hanya tanda gagal
                    // untuk tampilan; JANGAN
                    // tulis probe-time: fetch-nya masih jalan,
                    // buka picker lagi harus ikut menunggu
                    // fetch itu, bukan dikunci TTL gagal.
                    SOURCE_ERROR.put(errorKey(vid, SOURCES[i]), true);
                }
            }
            // mega#8: hasil probe picker meng-upgrade CACHE
            // bila lebih baik / sumber pilihan eksplisit.
            if (song != null) {
                String pref = effectivePref(app, vid);
                Result best = null;
                synchronized (out) {
                    if (!pref.isEmpty()) best = out.get(pref);
                    if (best == null) {
                        for (String src : SOURCES) {
                            Result cand = out.get(src);
                            if (usable(cand)
                                    && betterThan(cand, best)) {
                                best = cand;
                            }
                        }
                    }
                }
                String key2 = songKey(song);
                if (usable(best)
                        && !higherSourceFailed(song, best, pref)
                        && (pref.isEmpty()
                            || pref.equals(best.source))
                        && betterThan(best, CACHE.get(key2), pref)) {
                    putCache(key2, song, best);
                    savePersistent(app, song, best);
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
            MAIN.post(() -> {
                try { cb.onSources(ordered); }
                catch (Throwable ignored) {}
            });
            // Hasil telat picker: sumber yang baru menjawab
            // sesudah tenggat tampilan dikirim sekali lagi
            // supaya barisnya berubah tersedia tanpa Denny
            // harus membuka picker ulang. Callback UI aman
            // dipanggil dua kali (baris dibangun ulang,
            // lagu berganti dijaga di PlayerActivity).
            boolean anyPending = false;
            for (java.util.concurrent.Future<?> f : fs) {
                if (f != null && !f.isDone()) anyPending = true;
            }
            if (anyPending && !forceEmptyProbe
                    && onAllDone == null) {
                java.util.Set<String> before =
                        new java.util.HashSet<>(ordered.keySet());
                long lateDeadline = System.currentTimeMillis()
                        + 20000;
                while (System.currentTimeMillis() < lateDeadline) {
                    boolean pending = false;
                    for (java.util.concurrent.Future<?> f : fs) {
                        if (f != null && !f.isDone()) pending = true;
                    }
                    if (!pending) break;
                    try { Thread.sleep(150); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                java.util.Map<String, Result> ordered2 =
                        new java.util.LinkedHashMap<>();
                synchronized (out) {
                    for (String src : SOURCES)
                        if (out.containsKey(src)) {
                            ordered2.put(src, out.get(src));
                        }
                }
                if (!ordered2.keySet().equals(before)) {
                    MAIN.post(() -> {
                        try { cb.onSources(ordered2); }
                        catch (Throwable ignored) {}
                    });
                }
            }
            // Beta v1.29.25: diagnostik lagu terakhir
            // ditulis ulang sesudah SEMUA sumber selesai
            // (bukan snapshot saat sumber atas menang),
            // kecuali probe album yang memang per lagu.
            if (!forceEmptyProbe && song != null) {
                String pref = effectivePref(app, vid);
                Result best = null;
                synchronized (out) {
                    if (!pref.isEmpty()) best = out.get(pref);
                    if (best == null) {
                        for (String src : SOURCES) {
                            Result cand = out.get(src);
                            if (usable(cand)
                                    && betterThan(cand, best)) {
                                best = cand;
                            }
                        }
                    }
                }
                if (!usable(best)) {
                    best = CACHE.get(songKey(song));
                }
                recordLyricDiagnostics(app, song, best);
            }
          } catch (Throwable ignored) {
          } finally {
            if (onAllDone != null) {
                try { onAllDone.run(); }
                catch (Throwable ignored) {}
            }
          }
        });
    }

    // ---- Diagnostik lirik album (Denny, v1.27.7) ----
    // Buka album, lalu Pengaturan -> DIAGNOSTIK ->
    // Diagnostik lirik album memeriksa lirik semua lagu
    // album itu sekaligus, per lagu per layanan, supaya
    // pola umum (mis. hampir semua lagu Moana 2 lrc.red
    // tidak keluar) kelihatan dari satu laporan tanpa
    // memutar lagu satu-satu. Hanya jalan saat
    // diagnostik dibuka; lagu diperiksa berurutan
    // (layanan per lagu paralel seperti picker) supaya
    // tidak membanjiri jaringan/pemutaran. Hasil usable
    // tetap masuk cache seperti picker, jadi lagu yang
    // ketemu lrc.red langsung ter-upgrade.

    public interface AlbumDiagCallback {
        void onProgress(String text, boolean done);
    }

    private static volatile String lastAlbumLyricDiag = "";

    public static String albumLyricDiagnostics(Context ctx) {
        if (!lastAlbumLyricDiag.isEmpty()) {
            return compactAlbumLyricDiag(lastAlbumLyricDiag);
        }
        try {
            if (ctx != null) {
                String saved = NativeData.getRaw(ctx,
                        "__lyric_album_diag__", "");
                if (saved != null && !saved.isEmpty()) {
                    lastAlbumLyricDiag = saved;
                    return compactAlbumLyricDiag(saved);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    // ---- Diagnostik lirik album ringkas (v1.27.8) ----
    // Laporan lama menulis detail penuh tiap lagu x tiap
    // layanan: album Moana 2 (16 lagu) terpotong saat
    // ditempel ke chat di lagu ke-7. Sekarang satu baris
    // per lagu (hasil tiap layanan + yang dipakai),
    // ringkasan hitungan, dan detail alasan HANYA untuk
    // lagu bermasalah (lrc.red tidak sinkron -- gagal
    // jaringan/ditolak/kosong/plain -- atau tidak ada
    // sumber sinkron sama sekali), dibatasi jumlah lagu
    // + panjang supaya album 50 lagu tetap muat disalin
    // sendiri maupun di Semua. Legenda di kepala laporan.
    private static final String[] ALBUM_DIAG_ABBR = {
            "lrc", "Bet", "LR", "LP", "UNI", "MXM",
            "Gen", "YTM"};
    private static final int ALBUM_DIAG_DETAIL_TRACKS = 8;
    private static final int ALBUM_DIAG_DETAIL_CHARS = 5200;

    private static final class AlbumTrackDiag {
        int number;
        String title = "";
        int durationSec;
        // Per layanan: S sinkron, P plain, X gagal
        // jaringan, - kosong, ? belum ditanya.
        final char[] state = new char[SOURCES.length];
        final boolean[] word = new boolean[SOURCES.length];
        final int[] lines = new int[SOURCES.length];
        String used = "";
        boolean problem;
        final List<String> detail = new ArrayList<>();
    }

    private static String diagCap(String s, int max) {
        String out = s == null ? "" : s.replaceAll("\\s+", " ")
                .trim();
        return out.length() <= max ? out
                : out.substring(0, Math.max(0, max - 1)).trim()
                        + "…";
    }

    /** Alasan ringkas satu layanan dari detail probe:
     *  kandidat ditolak + alasan, hit terkumpul, status
     *  HTTP gagal. Maks beberapa baris pendek. */
    private static List<String> albumDiagReasons(
            InnerTube.Song song, String src, int maxLines) {
        List<String> out = new ArrayList<>();
        String detail = SOURCE_DIAG.get(sourceKey(song, src));
        if (detail == null || detail.isEmpty()) return out;
        List<String> rejected = new ArrayList<>();
        List<String> other = new ArrayList<>();
        for (String line : detail.split("\n")) {
            String t = line.trim();
            if (t.contains("ditolak")) rejected.add(t);
            else if (t.startsWith("hit terkumpul")
                    || t.startsWith("kandidat lolos")
                    || t.startsWith("metadata ditanya")) {
                other.add(t);
            } else if (t.startsWith("http:")) {
                // Hanya status gagalnya, bukan semua URL.
                java.util.Set<String> bad =
                        new java.util.LinkedHashSet<>();
                for (String part : t.split(";")) {
                    String p = part.trim();
                    int arrow = p.lastIndexOf("->");
                    if (arrow < 0) continue;
                    String st = p.substring(arrow + 2).trim();
                    if (!st.equals("200") && !st.equals("404")) {
                        String host = p.replaceFirst(
                                "^http:\\s*", "")
                                .replaceFirst("^GET\\s+", "");
                        int slash = host.indexOf('/', 8);
                        if (slash > 0) {
                            host = host.substring(0, slash);
                        }
                        bad.add(host + "->" + st);
                    }
                }
                if (!bad.isEmpty()) {
                    other.add("http gagal: "
                            + String.join(", ", bad));
                }
            }
        }
        for (String r : rejected) {
            if (out.size() >= maxLines) break;
            out.add(diagCap(r, 210));
        }
        for (String o : other) {
            if (out.size() >= maxLines) break;
            out.add(diagCap(o, 170));
        }
        return out;
    }

    private static AlbumTrackDiag albumTrackDiag(
            int number, InnerTube.Song song,
            java.util.Map<String, Result> available) {
        AlbumTrackDiag d = new AlbumTrackDiag();
        d.number = number;
        d.title = sanitizeDisplay(song.title);
        d.durationSec = song.durationSec;
        String vid = song.videoId == null ? "" : song.videoId;
        boolean anySynced = false;
        for (int j = 0; j < SOURCES.length; j++) {
            String src = SOURCES[j];
            Result hit = available == null ? null
                    : available.get(src);
            if (!usable(hit)) hit = sourceCacheHit(song, src);
            if (usable(hit) && hit.hasLines()) {
                d.state[j] = 'S';
                d.lines[j] = hit.lines.size();
                d.word[j] = hasWordTiming(hit);
                anySynced = true;
                if (d.used.isEmpty()) d.used = src;
            } else if (usable(hit)) {
                d.state[j] = 'P';
                if (d.used.isEmpty()) d.used = src;
            } else if (sourceHadError(vid, src)) {
                d.state[j] = 'X';
            } else if (SOURCE_PROBE_AT.containsKey(
                    sourceKey(song, src))) {
                d.state[j] = '-';
            } else {
                d.state[j] = '?';
            }
        }
        // Dipakai = sinkron pertama urutan Denny; plain
        // hanya bila tidak ada sinkron (sama seperti
        // rantai otomatis).
        d.used = "";
        for (int j = 0; j < SOURCES.length; j++) {
            if (d.state[j] == 'S') {
                d.used = SOURCES[j];
                break;
            }
        }
        if (d.used.isEmpty()) {
            for (int j = 0; j < SOURCES.length; j++) {
                if (d.state[j] == 'P') {
                    d.used = SOURCES[j];
                    break;
                }
            }
        }
        d.problem = d.state[0] != 'S' || !anySynced;
        if (d.problem) {
            // lrc.red paling penting: alasan penolakan/
            // jaringan lengkap-ish. Layanan lain hanya
            // bila gagal jaringan atau tidak ada sinkron.
            for (String r : albumDiagReasons(
                    song, SOURCES[0], 4)) {
                d.detail.add("lrc: " + r);
            }
            for (int j = 1; j < SOURCES.length
                    && d.detail.size() < 6; j++) {
                if (d.state[j] != 'X' && anySynced) continue;
                for (String r : albumDiagReasons(
                        song, SOURCES[j], 1)) {
                    d.detail.add(ALBUM_DIAG_ABBR[j] + ": " + r);
                    break;
                }
            }
        }
        return d;
    }

    private static String albumTrackLine(AlbumTrackDiag d) {
        StringBuilder sb = new StringBuilder();
        sb.append(d.number).append(d.problem ? "! " : ". ")
                .append(diagCap(d.title, 52));
        if (d.durationSec > 0) {
            sb.append(" (").append(d.durationSec).append("d)");
        }
        for (int j = 0; j < SOURCES.length; j++) {
            sb.append(' ').append(ALBUM_DIAG_ABBR[j]).append(':');
            switch (d.state[j]) {
                case 'S':
                    sb.append('✓').append(d.lines[j]);
                    if (d.word[j]) sb.append('k');
                    break;
                case 'P': sb.append('p'); break;
                case 'X': sb.append('✗'); break;
                case '-': sb.append('–'); break;
                default: sb.append('?'); break;
            }
        }
        sb.append(" →").append(d.used.isEmpty()
                ? "tidak ada" : d.used);
        return sb.toString();
    }

    private static String renderAlbumLyricReport(
            String header, List<AlbumTrackDiag> tracks,
            int total, boolean done) {
        StringBuilder sb = new StringBuilder(header);
        sb.append("\nLegenda: ✓<baris>k=sinkron kata-per-kata"
                + " p=plain ✗=gagal jaringan –=kosong"
                + " ?=belum; !=bermasalah (lrc tidak sinkron"
                + " / tanpa sinkron)");
        if (done) {
            int[] synced = new int[SOURCES.length];
            int[] failed = new int[SOURCES.length];
            int problems = 0, noSynced = 0;
            java.util.Map<String, Integer> usedCount =
                    new java.util.LinkedHashMap<>();
            for (AlbumTrackDiag d : tracks) {
                boolean anySynced = false;
                for (int j = 0; j < SOURCES.length; j++) {
                    if (d.state[j] == 'S') {
                        synced[j]++;
                        anySynced = true;
                    }
                    if (d.state[j] == 'X') failed[j]++;
                }
                if (d.problem) problems++;
                if (!anySynced) noSynced++;
                String u = d.used.isEmpty()
                        ? "tidak ada" : d.used;
                usedCount.put(u,
                        usedCount.getOrDefault(u, 0) + 1);
            }
            sb.append("\nRingkasan sinkron:");
            for (int j = 0; j < SOURCES.length; j++) {
                sb.append(' ').append(ALBUM_DIAG_ABBR[j])
                        .append(' ').append(synced[j])
                        .append('/').append(total);
                if (failed[j] > 0) {
                    sb.append("(✗").append(failed[j])
                            .append(')');
                }
            }
            sb.append(" | bermasalah ").append(problems)
                    .append(" | tanpa sinkron ").append(noSynced)
                    .append(" | dipakai:");
            for (java.util.Map.Entry<String, Integer> e
                    : usedCount.entrySet()) {
                sb.append(' ').append(e.getKey()).append(' ')
                        .append(e.getValue()).append(',');
            }
            if (sb.charAt(sb.length() - 1) == ',') {
                sb.setLength(sb.length() - 1);
            }
        }
        for (AlbumTrackDiag d : tracks) {
            sb.append('\n').append(albumTrackLine(d));
        }
        if (!done) {
            sb.append("\nMemeriksa lagu ").append(tracks.size())
                    .append('/').append(total).append('…');
            return sb.toString();
        }
        List<AlbumTrackDiag> problems = new ArrayList<>();
        for (AlbumTrackDiag d : tracks) {
            if (d.problem) problems.add(d);
        }
        if (!problems.isEmpty()) {
            sb.append("\nDetail bermasalah (")
                    .append(problems.size()).append("):");
            int shown = 0;
            int budget = ALBUM_DIAG_DETAIL_CHARS;
            for (AlbumTrackDiag d : problems) {
                if (shown >= ALBUM_DIAG_DETAIL_TRACKS
                        || budget <= 0) break;
                StringBuilder one = new StringBuilder();
                one.append('\n').append(d.number).append(". ")
                        .append(diagCap(d.title, 52))
                        .append(" lrc=").append(d.state[0] == 'X'
                                ? "gagal jaringan"
                                : d.state[0] == '-'
                                        ? "kosong/ditolak"
                                        : d.state[0] == 'P'
                                                ? "plain saja"
                                                : "belum")
                        .append(" →").append(d.used.isEmpty()
                                ? "tidak ada" : d.used);
                if (d.detail.isEmpty()) {
                    one.append("\n  (tidak ada alasan tercatat;"
                            + " probe ulang diagnostik ini)");
                }
                for (String line : d.detail) {
                    one.append("\n  ").append(line);
                }
                if (one.length() > budget && shown > 0) break;
                sb.append(one);
                budget -= one.length();
                shown++;
            }
            if (problems.size() > shown) {
                sb.append("\nDetail ").append(
                        problems.size() - shown)
                        .append(" lagu bermasalah lain"
                                + " diringkas (lihat baris !"
                                + " di atas; periksa lagu itu"
                                + " di Diagnostik lirik)");
            }
        }
        return sb.toString();
    }

    /** Laporan tersimpan format lama (detail penuh tiap
     *  lagu) diringkas saat dibaca supaya salinan lama
     *  tidak tetap terpotong di chat. Format baru sudah
     *  ringkas dan dikembalikan apa adanya. */
    private static String compactAlbumLyricDiag(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        if (!raw.contains("\n  • lrc.red:")
                && raw.length() <= 12000) {
            return raw;
        }
        try {
            String[] lines = raw.split("\n");
            StringBuilder header = new StringBuilder();
            List<AlbumTrackDiag> tracks = new ArrayList<>();
            AlbumTrackDiag cur = null;
            int curSrc = -1;
            for (String line : lines) {
                java.util.regex.Matcher hm =
                        java.util.regex.Pattern.compile(
                                "^(\\d+)\\. (.+?)(?: — .*)?"
                                        + " \\| durasi=(\\d+) dtk$")
                                .matcher(line.trim());
                if (hm.matches()) {
                    cur = new AlbumTrackDiag();
                    cur.number = Integer.parseInt(hm.group(1));
                    cur.title = hm.group(2).trim();
                    cur.durationSec =
                            Integer.parseInt(hm.group(3));
                    java.util.Arrays.fill(cur.state, '?');
                    tracks.add(cur);
                    curSrc = -1;
                    continue;
                }
                if (cur == null) {
                    if (!line.trim().isEmpty()
                            && header.length() < 400
                            && !line.startsWith(
                                    "Ringkasan ketemu")) {
                        if (header.length() > 0) {
                            header.append('\n');
                        }
                        header.append(diagCap(line, 200));
                    }
                    continue;
                }
                String t = line.trim();
                boolean matchedSrc = false;
                for (int j = 0; j < SOURCES.length; j++) {
                    if (t.startsWith("• " + SOURCES[j] + ":")) {
                        curSrc = j;
                        matchedSrc = true;
                        if (t.contains("berhasil (sinkron)")) {
                            cur.state[j] = 'S';
                            java.util.regex.Matcher lm =
                                    java.util.regex.Pattern
                                            .compile("baris=(\\d+)")
                                            .matcher(t);
                            if (lm.find()) {
                                cur.lines[j] = Integer
                                        .parseInt(lm.group(1));
                            }
                            cur.word[j] = t.contains(
                                    "kata-per-kata=ada");
                        } else if (t.contains(
                                "berhasil (teks biasa)")) {
                            cur.state[j] = 'P';
                        } else if (t.contains("gagal dimuat")) {
                            cur.state[j] = 'X';
                        } else if (t.contains(
                                "tidak ada liriknya")) {
                            cur.state[j] = '-';
                        }
                        break;
                    }
                }
                if (matchedSrc) continue;
                if (t.startsWith("Dipakai:")) {
                    String u = t.substring(8).trim();
                    cur.used = "tidak ada".equals(u) ? "" : u;
                    curSrc = -1;
                    continue;
                }
                if (curSrc == 0 && t.contains("ditolak")
                        && cur.detail.size() < 4) {
                    cur.detail.add("lrc: " + diagCap(t, 210));
                } else if (curSrc > 0 && t.contains("ditolak")
                        && cur.detail.size() < 6) {
                    cur.detail.add(ALBUM_DIAG_ABBR[curSrc]
                            + ": " + diagCap(t, 170));
                }
            }
            if (tracks.isEmpty()) {
                return raw.length() <= 12000 ? raw
                        : raw.substring(0, 12000);
            }
            for (AlbumTrackDiag d : tracks) {
                boolean anySynced = false;
                for (char st : d.state) {
                    if (st == 'S') anySynced = true;
                }
                d.problem = d.state[0] != 'S' || !anySynced;
                if (!d.problem) d.detail.clear();
            }
            return renderAlbumLyricReport(
                    header.toString(), tracks, tracks.size(),
                    true);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    /**
     * Periksa semua lagu album berurutan. Callback di
     * main thread tiap lagu selesai (teks laporan
     * sementara) dan sekali di akhir (done=true, laporan
     * tersimpan persisten untuk disalin sendiri/Semua).
     * Lagu bermasalah yang layanannya gagal jaringan
     * (lrc.red/LyricsPlus) dicoba sekali lagi di tempat
     * (terbatas per album) -- gagal jaringan tidak
     * di-cache sebagai kosong.
     */
    public static void probeAlbumLyrics(Context ctx,
            String albumTitle, String albumArtist,
            java.util.List<InnerTube.Song> songs,
            AlbumDiagCallback cb) {
        final Context app = ctx == null ? null
                : ctx.getApplicationContext();
        final java.util.List<InnerTube.Song> list = songs == null
                ? new ArrayList<>() : new ArrayList<>(songs);
        IO.execute(() -> {
            StringBuilder header = new StringBuilder();
            header.append("Album: ")
                    .append(sanitizeDisplay(albumTitle));
            if (albumArtist != null
                    && !albumArtist.trim().isEmpty()) {
                header.append(" — ").append(
                        sanitizeDisplay(albumArtist));
            }
            header.append("\nLagu: ").append(list.size())
                    .append(" | Waktu: ")
                    .append(new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss z",
                            java.util.Locale.ROOT)
                            .format(new java.util.Date()));
            List<AlbumTrackDiag> tracks = new ArrayList<>();
            int[] retryBudget = {16};
            for (int i = 0; i < list.size(); i++) {
                InnerTube.Song song = list.get(i);
                java.util.concurrent.CountDownLatch latch =
                        new java.util.concurrent.CountDownLatch(1);
                java.util.Map<String, Result>[] box =
                        new java.util.Map[1];
                fetchAllSources(app, song, false, "", true,
                        available -> {
                            box[0] = available;
                            latch.countDown();
                        }, null);
                try {
                    latch.await(45,
                            java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                AlbumTrackDiag d = albumTrackDiag(
                        i + 1, song, box[0]);
                // Retry jaringan sekali untuk lagu
                // bermasalah: gabung fetch telat yang masih
                // jalan dulu, lalu satu fetch baru bila
                // masih gagal. Cooldown 429/503 dihormati
                // fetchSourceSync sendiri.
                if (d.problem && retryBudget[0] > 0) {
                    boolean anySynced = false;
                    for (char st : d.state) {
                        if (st == 'S') anySynced = true;
                    }
                    for (int j : new int[]{0, 3}) {
                        if (d.state[j] != 'X'
                                || retryBudget[0] <= 0) {
                            continue;
                        }
                        if (j == 3 && anySynced
                                && d.state[0] == 'S') {
                            continue;
                        }
                        retryBudget[0]--;
                        try {
                            if (!SOURCE_IN_FLIGHT.containsKey(
                                    sourceKey(song,
                                            SOURCES[j]))) {
                                Thread.sleep(800);
                            }
                            Result r = fetchSourceSync(
                                    app, song, SOURCES[j]);
                            if (usable(r) && box[0] != null) {
                                box[0].put(SOURCES[j], r);
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        } catch (Throwable ignored) {}
                    }
                    d = albumTrackDiag(i + 1, song, box[0]);
                }
                tracks.add(d);
                final String snapshot = renderAlbumLyricReport(
                        header.toString(), tracks, list.size(),
                        false);
                if (cb != null) {
                    MAIN.post(() -> {
                        try { cb.onProgress(snapshot, false); }
                        catch (Throwable ignored) {}
                    });
                }
            }
            lastAlbumLyricDiag = renderAlbumLyricReport(
                    header.toString(), tracks, list.size(), true);
            try {
                if (app != null) {
                    NativeData.setRaw(app,
                            "__lyric_album_diag__",
                            lastAlbumLyricDiag);
                }
            } catch (Throwable ignored) {}
            if (cb != null) {
                final String doneText = lastAlbumLyricDiag;
                MAIN.post(() -> {
                    try { cb.onProgress(doneText, true); }
                    catch (Throwable ignored) {}
                });
            }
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
        String errKey = vid.isEmpty()
                ? songKey(song) + "|" + source
                : errorKey(vid, source);
        Result c = sourceCacheHit(song, source);
        Result plainStale = null;
        if (c != null) {
            String hitKey = SOURCE_CACHE.containsKey(key)
                    ? key : errKey;
            if (plainCacheStale(hitKey, c)) {
                plainStale = c;
            } else {
                SOURCE_ERROR.remove(errKey);
                SOURCE_PROBE_AT.remove(key);
                if (!SOURCE_DIAG.containsKey(key)) {
                    Long at = SOURCE_CACHE_AT.get(hitKey);
                    SOURCE_DIAG.put(key,
                            "cache sumber hit (umur "
                                    + diagAge(at == null ? 0 : at)
                                    + ", "
                                    + (c.hasLines()
                                            ? "sinkron" : "plain")
                                    + "), server tidak ditanya");
                    trimMap(SOURCE_DIAG, 256, key);
                }
                return c;
            }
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
        if (!usable(r) && plainStale != null) {
            SOURCE_ERROR.remove(errKey);
            return plainStale;
        }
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
        SourceDiag diag = new SourceDiag(source);
        CURRENT_DIAG.set(diag);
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
            // Pelengkapan TIDAK memakan anggaran provider:
            // deadline 40 dtk baru mulai sesudahnya.
            InnerTube.Song ask = song;
            if (!"UNISON".equals(source)
                    && !"YouTube Music".equals(source)) {
                ask = enrichSong(song);
            }
            if (ask != null && (ask != song
                    || !cleanAlbum(ask).equals(cleanAlbum(song))
                    || ask.durationSec != song.durationSec)) {
                diagEvent("metadata ditanya: album=\""
                        + sanitizeDisplay(cleanAlbum(ask))
                        + "\" durasi=" + ask.durationSec
                        + " dtk (asli album=\""
                        + sanitizeDisplay(cleanAlbum(song))
                        + "\" durasi=" + song.durationSec + ")");
            }
            // 40 dtk: TTML lrc.red ~33 KB TANPA gzip; di
            // jaringan 2,91 KB/s itu 11 dtk sendiri sesudah
            // query match, deadline 20 dtk lama memutusnya
            // di tengah walau sedang mengalir. Tenggat
            // tampilan fetchSync/picker tidak berubah;
            // hasil telat tetap masuk SOURCE_CACHE.
            SOURCE_DEADLINE.set(System.currentTimeMillis() + 40000);
            switch (source) {
                case "lrc.red": r = providerLrcRed(ask); break;
                case "Better Lyrics": r = providerBetterLyrics(ask); break;
                case "LRCLIB": r = providerLrclib(ask); break;
                case "LyricsPlus": r = providerLyricsPlus(ask); break;
                case "UNISON": r = providerUnison(song); break;
                case "Musixmatch": r = providerMusixmatch(ask); break;
                case "Genius": r = providerGenius(ask); break;
                default: r = providerYtm(ctx, song); break;
            }
        } catch (Exception ignored) { failed = true; }
        finally {
            CURRENT_SOURCE.remove();
            SOURCE_DEADLINE.remove();
            // Detail probe ini disimpan untuk diagnostik:
            // HTTP (host+path+status, tanpa query), kandidat
            // dan alasan penolakan dari gerbang provider.
            try {
                StringBuilder db = new StringBuilder();
                db.append("probe ").append(diagAge(diag.startedAt))
                        .append(", hasil=")
                        .append(usable(r)
                                ? (r.hasLines()
                                        ? "sinkron " + r.lines.size()
                                                + " baris"
                                        : "plain")
                                : failed || Boolean.TRUE.equals(
                                        HTTP_ERROR.get())
                                        ? "gagal jaringan/server"
                                        : "kosong");
                if (!diag.http.isEmpty()) {
                    db.append("\nhttp: ");
                    for (int i = 0; i < diag.http.size(); i++) {
                        if (i > 0) db.append("; ");
                        db.append(diag.http.get(i));
                    }
                }
                for (String e : diag.events) {
                    db.append("\n").append(e);
                }
                SOURCE_DIAG.put(key, db.toString());
                trimMap(SOURCE_DIAG, 256, key);
            } catch (Throwable ignored2) {}
            CURRENT_DIAG.remove();
        }
        if (usable(r)) {
            SOURCE_CACHE.put(key, r);
            SOURCE_CACHE.put(errKey, r);
            String meta = metadataKey(song);
            SOURCE_CACHE_META.put(key, meta);
            SOURCE_CACHE_META.put(errKey, meta);
            long now = System.currentTimeMillis();
            SOURCE_CACHE_AT.put(key, now);
            SOURCE_CACHE_AT.put(errKey, now);
            trimMap(SOURCE_CACHE, 128, key);
            trimMap(SOURCE_CACHE_META, 128, key);
            trimMap(SOURCE_CACHE_AT, 128, key);
            SOURCE_ERROR.remove(errKey);
            SOURCE_PROBE_AT.remove(key);
        } else if (failed || Boolean.TRUE.equals(HTTP_ERROR.get())) {
            SOURCE_ERROR.put(errKey, true);
            SOURCE_PROBE_AT.put(key, System.currentTimeMillis());
        } else {
            SOURCE_ERROR.remove(errKey);
            SOURCE_PROBE_AT.put(key, System.currentTimeMillis());
        }
        trimMap(SOURCE_ERROR, 256, errKey);
        trimMap(SOURCE_PROBE_AT, 256, key);
        // Hasil telat (sesudah tenggat probe latar/picker)
        // ikut memperbarui diagnostik lagu terakhir:
        // tanpa ini laporan tetap "sedang ditanya"/
        // "gagal dimuat" padahal sumbernya sudah menjawab.
        // Lagu lama tidak menimpa lagu yang sedang dibuka
        // (penjaga lastFetchKey di recordLyricDiagnostics).
        try {
            if (song != null
                    && songKey(song).equals(lastFetchKey)) {
                recordLyricDiagnostics(ctx, song,
                        bestKnownResult(ctx, song, r));
            }
        } catch (Throwable ignored) {}
        return r;
    }

    // ---- pelengkapan metadata album/durasi ---------------------------
    private static final Map<String, Object[]> ENRICH_CACHE =
            new ConcurrentHashMap<>();
    private static final Map<String,
            java.util.concurrent.Future<InnerTube.Song>>
            ENRICH_IN_FLIGHT = new ConcurrentHashMap<>();

    private static InnerTube.Song copySong(InnerTube.Song s) {
        if (s == null) return new InnerTube.Song();
        // copySong InnerTube membersihkan artis/album jumlah
        // pemutaran dan mempertahankan displayArtist/pending.
        return InnerTube.copySong(s);
    }

    private static String cleanAlbum(InnerTube.Song song) {
        if (song == null) return "";
        return InnerTube.cleanAlbumText(
                song.album == null ? "" : song.album,
                song.albumId);
    }

    /** Isi album/durasi yang kosong dari pencarian lagu YTM
     *  (satu request, bukan enam grup Api.search). Hasil
     *  pencarian wajib videoId sama, atau judul persis +
     *  artis cocok + durasi dekat; judul/artis lagu tidak
     *  pernah diganti. Gagal melengkapi bukan kegagalan
     *  sumber: provider tetap ditanya metadata aslinya. */
    /**
     * v1.27 (Denny): lengkapi album lagu yang masuk
     * pemutar tanpa album (mis. Dengarkan lagi langsung
     * main) supaya video cover exact-release bisa
     * dicari. Ketat: hanya kandidat videoId sama, atau
     * judul persis + artis cocok + durasi dekat yang
     * albumnya TUNGGAL di antara kandidat ketat itu.
     * Album ambigu (Single vs Album vs kompilasi)
     * tidak ditebak. Blocking: panggil di luar main.
     * Return salinan lagu (album terisi bila terbukti),
     * atau lagu asal bila tidak terbukti.
     */
    public static InnerTube.Song enrichAlbumStrict(
            InnerTube.Song song) {
        if (song == null || !cleanAlbum(song).isEmpty()) {
            return song;
        }
        try {
            String first = firstArtist(cleanArtist(song.artist));
            String q = cleanTitle(song.title)
                    + (first.isEmpty() ? "" : " " + first);
            java.util.Map<String, Api.Item> byAlbum =
                    new java.util.LinkedHashMap<>();
            Api.Item sameVideo = null;
            for (Api.Item it : Api.searchSongsOnly(q)) {
                if (it == null) continue;
                String hitAlbum = InnerTube.cleanAlbumText(
                        it.album == null ? "" : it.album,
                        it.albumId);
                if (hitAlbum.isEmpty()) continue;
                boolean same = song.videoId != null
                        && !song.videoId.isEmpty()
                        && song.videoId.equals(it.videoId);
                if (!same) {
                    if (!titleMatches(it.title, song)) continue;
                    String hitArtist = normText(
                            cleanArtist(it.artist));
                    String wantArtist = normText(
                            cleanArtist(song.artist));
                    if (!wantArtist.isEmpty()
                            && !artistMatches(hitArtist, wantArtist)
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
                }
                if (same && sameVideo == null) sameVideo = it;
                byAlbum.putIfAbsent(
                        normText(hitAlbum), it);
            }
            Api.Item best = sameVideo != null ? sameVideo
                    : byAlbum.size() == 1
                            ? byAlbum.values().iterator().next()
                            : null;
            if (best == null) return song;
            InnerTube.Song out = copySong(song);
            out.album = InnerTube.cleanAlbumText(
                    best.album == null ? "" : best.album,
                    best.albumId);
            out.albumId = best.albumId;
            if (out.durationSec <= 0 && best.durationSec > 0) {
                out.durationSec = best.durationSec;
            }
            return out;
        } catch (Throwable t) {
            return song;
        }
    }

    private static InnerTube.Song enrichSong(InnerTube.Song song) {
        if (song == null) return null;
        boolean needAlbum = cleanAlbum(song).isEmpty();
        // Album terisi tapi dicurigai salah (tidak cocok
        // album soundtrack turunan judul, mis. tertulis
        // nama penyanyi pendamping) tetap dilengkapi:
        // kunci cache provider memakai album itu persis.
        if (!needAlbum && song.durationSec > 0
                && !albumSuspect(song)) return song;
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
            IO.execute(mine);
        }
        try {
            // Pelengkapan lambat tidak menahan provider:
            // 8 dtk cukup, sisanya jalan di latar dan
            // masuk ENRICH_CACHE untuk probe berikutnya.
            InnerTube.Song out = running.get(8,
                    java.util.concurrent.TimeUnit.SECONDS);
            return out == null ? song : out;
        } catch (java.util.concurrent.TimeoutException e) {
            return song;
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return song;
        } finally {
            if (running.isDone()) {
                ENRICH_IN_FLIGHT.remove(key, running);
            }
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
            boolean bestSameVideo = false;
            int bestScore = Integer.MIN_VALUE;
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
                    if (!wantArtist.isEmpty()
                            && !artistMatches(hitArtist, wantArtist)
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
                String hitAlbum = InnerTube.cleanAlbumText(
                        it.album == null ? "" : it.album,
                        it.albumId);
                String hitArtist = InnerTube.cleanArtistText(
                        it.artist == null ? "" : it.artist,
                        it.artistId);
                if (hitAlbum.isEmpty()
                        && it.durationSec <= 0) continue;
                // mega#2: kandidat TERBAIK, bukan terakhir.
                int score = (sameVideo ? 10000 : 0)
                        + (!hitAlbum.isEmpty() ? 100 : 0)
                        + (it.durationSec > 0 ? 50 : 0)
                        - (song.durationSec > 0
                            && it.durationSec > 0
                            ? Math.abs(it.durationSec
                                    - song.durationSec) : 0);
                if (score > bestScore) {
                    bestScore = score;
                    best = it;
                    bestSameVideo = sameVideo;
                }
                if (sameVideo && bestScore >= 10150) break;
            }
            if (best != null) {
                String bestAlbum = InnerTube.cleanAlbumText(
                        best.album == null ? "" : best.album,
                        best.albumId);
                String bestArtist = InnerTube.cleanArtistText(
                        best.artist == null ? "" : best.artist,
                        best.artistId);
                // Album salah tidak hanya diisi bila
                // kosong: kandidat videoId SAMA membuktikan
                // album trek ini, dan kandidat judul+artis+
                // durasi lolos yang albumnya album
                // soundtrack turunan judul membuktikan album
                // aslinya -- keduanya menimpa album metadata
                // yang salah (mis. nama penyanyi pendamping
                // tertulis sebagai album). Album lain dari
                // kandidat bukan-video-sama tidak menimpa.
                boolean albumProven = bestSameVideo
                        || albumMatches(bestAlbum, song);
                if (!bestAlbum.isEmpty()
                        && (cleanAlbum(out).isEmpty()
                            || (albumProven
                                && !normText(bestAlbum).equals(
                                        normText(
                                                cleanAlbum(out)))))) {
                    out.album = bestAlbum;
                    out.albumId = best.albumId;
                    filled = true;
                }
                if (out.durationSec <= 0 && best.durationSec > 0) {
                    out.durationSec = best.durationSec;
                    filled = true;
                }
                if (InnerTube.cleanArtistText(
                                out.artist == null ? ""
                                        : out.artist,
                                out.artistId).isEmpty()
                        && !bestArtist.isEmpty()) {
                    out.artist = bestArtist;
                    out.artistId = best.artistId;
                    filled = true;
                }
            }
        } catch (Throwable ignored) {}
        // Ketemu lengkap: simpan lama. Isian parsial hanya
        // 30 menit (mega#2). Tidak ketemu: 5 menit saja.
        // Album masih dicurigai salah = belum lengkap,
        // jangan dikunci 6 jam dengan album rusak itu.
        boolean complete = !cleanAlbum(out).isEmpty()
                && out.durationSec > 0 && !albumSuspect(out);
        long ttl = complete ? 6 * 60 * 60 * 1000L
                : filled ? 30 * 60 * 1000L : 5 * 60 * 1000L;
        ENRICH_CACHE.put(key, new Object[]{out,
                System.currentTimeMillis() + ttl});
        trimMap(ENRICH_CACHE, 64, key);
        return out;
    }

    private static boolean usable(Result r) {
        return r != null && (r.hasLines()
                || (r.plain != null && !r.plain.trim().isEmpty()
                    && !"null".equals(r.plain.trim())));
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
        boolean hitScript;
        boolean hitAlbumOk;
        double hitDurDiff = Double.MAX_VALUE;
        List<JSONObject> candHits = new ArrayList<>();
        List<Integer> candScores = new ArrayList<>();
        // Diagnostik: kandidat judul-cocok yang ditolak
        // gerbang + alasannya (maks 12).
        List<String> rejected = new ArrayList<>();
        int titleMismatch = 0;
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
    private static String lrcCandText(JSONObject x) {
        return "judul=\"" + jsonStr(x, "title")
                + "\" artis=\"" + jsonStr(x, "artist")
                + "\" album=\"" + jsonStr(x, "album")
                + "\" durasi=" + x.optDouble("duration")
                + " isrc=" + jsonStr(x, "isrc");
    }

    private static LrcEval evaluateLrcHits(List<JSONObject> hits,
                                           InnerTube.Song song) {
        LrcEval ev = new LrcEval();
        String na = normText(cleanArtist(song.artist));
        int titleDurCount = 0;
        int titleAlbumCount = 0;
        int exactAlbumDurCount = 0;
        for (JSONObject x : hits) {
            if (!titleMatches(jsonStr(x, "title"), song)) continue;
            // Edisi bahasa/versi/film lain bukan pesaing
            // keunikan: kandidat Inggris tidak boleh
            // terhalang duplikat Rusia/Jepang/Vaiana
            // berjudul + durasi sama (Moana 2, live).
            double dur0 = x.optDouble("duration");
            double diff0 = song.durationSec > 0 && dur0 > 0
                    ? Math.abs(dur0 - song.durationSec)
                    : Double.MAX_VALUE;
            boolean rescued0 = rescuedLanguageAlbum(
                    jsonStr(x, "title"), jsonStr(x, "album"),
                    jsonStr(x, "artist"),
                    normText(cleanArtist(jsonStr(x, "artist"))),
                    na, diff0,
                    song.durationSec <= 0 || dur0 <= 0, song);
            if (versionMismatch(jsonStr(x, "title"), song)
                    || (versionMismatchAlbum(
                            jsonStr(x, "album"), song)
                        && !rescued0)
                    || wrongSoundtrackCandidate(
                            jsonStr(x, "title"),
                            jsonStr(x, "album"), song)) {
                continue;
            }
            double dur = dur0;
            if (song.durationSec > 0 && dur > 0
                    && Math.abs(dur - song.durationSec) <= 4) {
                titleDurCount++;
            }
            if (albumMatches(jsonStr(x, "album"), song)
                    || rescued0) {
                titleAlbumCount++;
                double diff = song.durationSec > 0 && dur > 0
                        ? Math.abs(dur - song.durationSec)
                        : Double.MAX_VALUE;
                if (baseTitleExact(jsonStr(x, "title"), song)
                        && (diff <= 5
                            || song.durationSec <= 0
                            || dur <= 0)) {
                    exactAlbumDurCount++;
                }
            }
        }
        for (JSONObject x : hits) {
            if (!titleMatches(jsonStr(x, "title"), song)) {
                ev.titleMismatch++;
                continue;
            }
            double dur = x.optDouble("duration");
            double durDiff = song.durationSec > 0 && dur > 0
                    ? Math.abs(dur - song.durationSec)
                    : Double.MAX_VALUE;
            String hitArtist = normText(cleanArtist(
                    jsonStr(x, "artist")));
            boolean exact = artistMatches(hitArtist, na);
            boolean rescuedAlbum = rescuedLanguageAlbum(
                    jsonStr(x, "title"), jsonStr(x, "album"),
                    jsonStr(x, "artist"), hitArtist, na,
                    durDiff,
                    song.durationSec <= 0 || dur <= 0, song);
            boolean albumOk = albumMatches(
                    jsonStr(x, "album"), song) || rescuedAlbum
                    || soundtrackSingleAlbumOk(
                            jsonStr(x, "title"),
                            jsonStr(x, "album"), song);
            // Film/edisi soundtrack lain (Vaiana Moana 1
            // untuk Tulou Tagaloa Moana 2) ditolak walau
            // artis Latinnya persis; versi/bahasa lain
            // juga tidak jadi kandidat sama sekali.
            boolean wrongFilm = wrongSoundtrackCandidate(
                    jsonStr(x, "title"), jsonStr(x, "album"),
                    song);
            if (wrongFilm
                    || versionMismatch(jsonStr(x, "title"), song)
                    || (versionMismatchAlbum(
                            jsonStr(x, "album"), song)
                        && !rescuedAlbum)) {
                if (ev.rejected.size() < 12) {
                    ev.rejected.add(lrcCandText(x)
                            + (wrongFilm
                                    ? " alasan=film/edisi"
                                            + " soundtrack lain"
                                    : " alasan=versi/edisi"
                                            + " bahasa lain"));
                }
                continue;
            }
            // Durasi video vs audio beda 5-15 dtk, album
            // kosong/beda: judul+artis persis dan bukan
            // versi lain tetap diterima (skor durDiff di
            // bawah membuat kandidat durasi persis tetap
            // menang bila ada).
            boolean durOk = durationMatches(dur, song)
                    || (albumOk && durDiff <= 15)
                    || (exact && durDiff <= 15);
            if (!durOk) {
                if (ev.rejected.size() < 12) {
                    ev.rejected.add(lrcCandText(x)
                            + " alasan=durasi tidak cocok (lagu "
                            + song.durationSec + " dtk)");
                }
                continue;
            }
            // Beda aksara: album persis + durasi <=15 dtk
            // (Sepatu: hit 219,3 vs lagu 215, album Gajah,
            // artis katakana -- dulu gugur di ambang 4).
            // Durasi hilang hanya bila kandidat judul+album
            // itu satu-satunya, tetangga tidak ikut lolos.
            boolean script = !exact
                    && scriptMismatch(hitArtist, na)
                    && ((albumOk && durDiff <= 15)
                        || (albumOk && dur <= 0
                            && titleAlbumCount == 1)
                        || (durDiff <= 2 && titleDurCount == 1));
            // Campuran aksara (Moana 2: nama pertama
            // ter-lokal Jepang/Cina, ansambel Latin
            // tetap): scriptMismatch murni gagal karena
            // kedua sisi punya Latin, artistMatches
            // gagal karena token ter-lokal tidak sama.
            // Diterima hanya judul dasar persis + album
            // cocok (albumMatches menolak edisi bahasa
            // eksplisit) + durasi dekat <=5 dtk +
            // mayoritas token Latin ansambel hasil cocok.
            if (!script && !exact && albumOk && durDiff <= 5
                    && baseTitleExact(jsonStr(x, "title"), song)
                    && mixedScriptArtistMatches(hitArtist, na)) {
                script = true;
            }
            // Artis ter-lokal tanpa token Latin bersama
            // (v1.27.8): metadata lagu hanya artis pertama
            // (Auli'i Cravalho / Olivia Foa'i) sedangkan
            // kandidat menulisnya katakana + ansambel
            // Latin (We're Back, What Could Be Better,
            // Tulou Tagaloa, My Wish For You -- dulu semua
            // "artis tidak cocok" walau album filmnya
            // persis), atau durasi lagu tidak diketahui
            // sehingga ambang <=5 dtk di atas tidak pernah
            // terpenuhi. Identitasnya tetap ketat: judul
            // dasar persis + album film yang sama (dasar
            // sama, bukan edisi bahasa eksplisit, bukan
            // film lain) + durasi <=5 dtk, atau durasi
            // tidak diketahui DAN kandidat album-persis
            // itu satu-satunya. Bukti artisnya nama
            // ter-lokal aksara non-Latin; tanpa itu hanya
            // album deskriptor Inggris + kandidat unik.
            if (!script && !exact && albumOk
                    && baseTitleExact(jsonStr(x, "title"), song)
                    && ((localizedArtistEvidence(hitArtist, na)
                            && (durDiff <= 15
                                || song.durationSec <= 0
                                || dur <= 0))
                        || (exactAlbumDurCount == 1
                            && durDiff <= 5
                            && englishSoundtrackAlbum(
                                    jsonStr(x, "album"))))) {
                script = true;
            }
            if (!exact && !script) {
                if (ev.rejected.size() < 12) {
                    ev.rejected.add(lrcCandText(x)
                            + " alasan=artis tidak cocok");
                }
                continue;
            }
            // Album film persis mengalahkan artis persis
            // di album lain/kompilasi: penalti aksara
            // kecil saja (dulu -1000 membuat kandidat
            // ter-lokal album persis selalu kalah dari
            // kandidat artis persis film/album lain).
            int score = (albumOk ? 100 : 0)
                    + (exact ? 50 : 0)
                    - (script ? 30 : 0)
                    - (durDiff == Double.MAX_VALUE
                        ? 0 : (int) Math.min(40, durDiff));
            ev.candHits.add(x);
            ev.candScores.add(score);
            if (score > ev.hitScore) {
                ev.hitScore = score;
                ev.hit = x;
                ev.hitArtistExact = exact;
                ev.hitScript = script;
                ev.hitAlbumOk = albumOk;
                ev.hitDurDiff = durDiff;
            }
        }
        return ev;
    }

    private static boolean lrcExactEnough(LrcEval ev) {
        // Kandidat beda aksara album+durasi dekat sudah
        // cukup pasti: jangan bakar query/halaman lagi.
        if (ev.hit != null && ev.hitScript && ev.hitAlbumOk
                && ev.hitDurDiff <= 5) {
            return true;
        }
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
        // {judul, artis, album, pakaiDurasi} paling mungkin
        // dulu; petunjuk album diselang-seling (bukan semua
        // di ekor terpotong batas), satu query tanpa durasi
        // untuk durasi video yang beda jauh dari audio.
        List<String[]> matchQueries = new ArrayList<>();
        matchQueries.add(new String[]{titles.get(0), artists.get(0),
                firstAlbum, "1"});
        matchQueries.add(new String[]{titles.get(0), artists.get(0),
                titleAlbum, "1"});
        // Apostrof: pasangan judul+artis spasi lalu
        // dibuang, tepat sesudah query utama supaya
        // tidak terpotong batas 16 (dedupe di bawah
        // membuang yang sama dengan aslinya).
        for (boolean space : new boolean[]{true, false}) {
            String t2 = apostropheForm(titles.get(0), space);
            String a2 = apostropheForm(artists.get(0), space);
            if (!t2.equals(titles.get(0))
                    || !a2.equals(artists.get(0))) {
                matchQueries.add(new String[]{t2, a2,
                        firstAlbum, "1"});
            }
        }
        String cleanTitle2 = remasterCleanTitle(song);
        if (!cleanTitle2.isEmpty()) {
            matchQueries.add(new String[]{cleanTitle2,
                    artists.get(0), firstAlbum, "1"});
            matchQueries.add(new String[]{cleanTitle2,
                    artists.get(0), "", "1"});
        }
        if (titles.size() > 1) {
            matchQueries.add(new String[]{titles.get(1),
                    artists.get(0), firstAlbum, "1"});
            matchQueries.add(new String[]{titles.get(1),
                    artists.get(0), "", "1"});
        }
        matchQueries.add(new String[]{titles.get(0), artists.get(0),
                "", "1"});
        matchQueries.add(new String[]{titles.get(0), artists.get(0),
                firstAlbum, "0"});
        int interleave = Math.max(artists.size(), albums.size());
        for (int i = 0; i < interleave; i++) {
            if (i < albums.size()) {
                matchQueries.add(new String[]{titles.get(0),
                        artists.get(0), albums.get(i), "1"});
            }
            if (i < artists.size()) {
                matchQueries.add(new String[]{titles.get(0),
                        artists.get(i), firstAlbum, "1"});
                // Bentuk artis lain (ansambel penuh)
                // berapostrof: varian spasi/dibuang
                // cukup dengan album utama, terbatas.
                if (i > 0) {
                    for (boolean space
                            : new boolean[]{true, false}) {
                        String t2 = apostropheForm(
                                titles.get(0), space);
                        String a2 = apostropheForm(
                                artists.get(i), space);
                        if (!t2.equals(titles.get(0))
                                || !a2.equals(artists.get(i))) {
                            matchQueries.add(new String[]{t2,
                                    a2, firstAlbum, "1"});
                        }
                    }
                }
                matchQueries.add(new String[]{titles.get(0),
                        artists.get(i), titleAlbum, "1"});
                matchQueries.add(new String[]{titles.get(0),
                        artists.get(i), "", "1"});
                if (titles.size() > 1) {
                    matchQueries.add(new String[]{titles.get(1),
                            artists.get(i), firstAlbum, "1"});
                    matchQueries.add(new String[]{titles.get(1),
                            artists.get(i), "", "1"});
                }
            }
        }
        // Dedupe SEBELUM batas, supaya duplikat tidak
        // memakan slot query yang berbeda.
        java.util.Set<String> seenMatch = new java.util.HashSet<>();
        matchQueries.removeIf(q -> !seenMatch.add(
                q[0] + "|" + q[1] + "|" + q[2] + "|" + q[3]));
        if (matchQueries.size() > 16) {
            matchQueries = new ArrayList<>(
                    matchQueries.subList(0, 16));
        }
        java.util.Set<String> seenQuery = new java.util.HashSet<>();
        boolean lrcStopped = false;
        boolean matchTransportFailed = false;
        for (String[] q : matchQueries) {
            StringBuilder qs = new StringBuilder()
                    .append("title=").append(enc(q[0]))
                    .append("&artist=").append(enc(q[1]));
            if (!q[2].isEmpty()) qs.append("&album=").append(enc(q[2]));
            if (song.durationSec > 0 && "1".equals(q[3])) {
                qs.append("&duration=").append(song.durationSec);
            }
            if (!seenQuery.add(qs.toString())) continue;
            HttpResult r = httpRetryTransient("GET",
                    "https://lrc.red/match.json?" + qs,
                    headers("User-Agent", UA), null);
            if (rateLimited(r.status) || forbidden(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                // Berhenti bertanya, tapi kandidat yang
                // sudah terkumpul tetap dinilai di bawah:
                // dulu return null membuangnya dan sumber
                // tercatat gagal walau jawabannya sudah ada.
                // 429/403 berhenti total; gagal transport
                // masih boleh search terbatas di bawah.
                if (rateLimited(r.status)
                        || forbidden(r.status)) {
                    lrcStopped = true;
                } else {
                    matchTransportFailed = true;
                }
                break;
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
                        String k = jsonStr(x, "isrc") + "|"
                                + jsonStr(x, "title") + "|"
                                + jsonStr(x, "artist") + "|"
                                + jsonStr(x, "album") + "|"
                                + x.optDouble("duration");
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

        if (!lrcExactEnough(ev) && !lrcStopped) {
            String title = titles.get(0);
            String artist = cleanArtist(song.artist);
            List<String> queries = new ArrayList<>();
            if (!artist.isEmpty()) queries.add(title + " " + artist);
            // Search apostrof dibuang terbukti ketemu
            // ("Were Back", "Beyond Aulii Cravalho"),
            // bentuk spasi sesudahnya; dedupe membuang
            // yang sama, batas halaman tetap 10.
            for (boolean space : new boolean[]{false, true}) {
                String t2 = apostropheForm(title, space);
                String a2 = apostropheForm(artist, space);
                if (!artist.isEmpty()
                        && (!t2.equals(title)
                            || !a2.equals(artist))) {
                    queries.add(t2 + " " + a2);
                }
            }
            String cleanQ = remasterCleanTitle(song);
            if (!cleanQ.isEmpty() && !artist.isEmpty()) {
                queries.add(cleanQ + " " + artist);
            }
            if (titles.size() > 1 && !artist.isEmpty()) {
                queries.add(titles.get(1) + " " + artist);
            }
            queries.add(title);
            // Album metadata bisa berisi nama penyanyi
            // pendamping ("Kathy Najimy"): judul+album
            // memunculkan kandidat persis yang judul+artis
            // utama tidak munculkan (artis katalog berinisial
            // "B. Midler, ..., Kathy Najimy", terbukti live
            // v1.29.26). Judul dasar + nama film segmen versi
            // ("One Way or Another Hocus Pocus 2") juga.
            // Gerbang judul/artis/durasi tetap menentukan.
            if (song.album != null
                    && !cleanAlbum(song).trim().isEmpty()) {
                queries.add(title + " "
                        + cleanTitle(cleanAlbum(song)));
            }
            for (String d : derivedSoundtrackAlbums(song)) {
                String film = stripBracketed(d).trim();
                if (!film.isEmpty()) {
                    queries.add(stripBracketed(title).trim()
                            + " " + film);
                }
                break;
            }
            queries.add(apostropheForm(title, false));
            if (!cleanQ.isEmpty()) queries.add(cleanQ);
            if (titles.size() > 1) queries.add(titles.get(1));
            if (!artist.isEmpty()) {
                queries.add(artist);
                queries.add(apostropheForm(artist, false));
            }
            if (song.album != null && !song.album.trim().isEmpty()) {
                queries.add(cleanTitle(cleanAlbum(song)));
            }
            queries.add(apostropheForm(title, true));
            if (!artist.isEmpty()) {
                queries.add(apostropheForm(artist, true));
            }
            java.util.Set<String> seenQ = new java.util.HashSet<>();
            queries.removeIf(q -> !seenQ.add(q));
            Map<String, String> cursors = new HashMap<>();
            int pagesLeft = matchTransportFailed ? 3 : 10;
            // Putaran 0 semua query; sesudah itu ikuti kursor
            // query judul+artis (paling spesifik) sampai
            // exactEnough/halaman habis -- kandidat apa pun
            // yang sudah ada tidak menghentikan paginasi,
            // kandidat yang lebih persis bisa di halaman
            // berikutnya.
            for (int round = 0; round < 6 && pagesLeft > 0
                    && !lrcExactEnough(ev); round++) {
                for (String q : queries) {
                    if (pagesLeft <= 0 || lrcExactEnough(ev)) break;
                    boolean specific = q.equals(title + " " + artist)
                            || q.equals(apostropheForm(title, false)
                                    + " " + apostropheForm(
                                            artist, false))
                            || q.equals(apostropheForm(title, true)
                                    + " " + apostropheForm(
                                            artist, true))
                            || (titles.size() > 1 && q.equals(
                                    titles.get(1) + " " + artist))
                            || (!cleanQ.isEmpty() && q.equals(
                                    cleanQ + " " + artist));
                    if (round > 0 && !specific) continue;
                    String cursor = cursors.get(q);
                    if (round > 0 && (cursor == null
                            || cursor.isEmpty()
                            || "null".equals(cursor))) continue;
                    String url = "https://lrc.red/search.json?q="
                            + enc(q) + (round == 0 ? ""
                                    : "&after=" + enc(cursor));
                    pagesLeft--;
                    HttpResult r = httpRetryTransient("GET", url,
                            headers("User-Agent", UA), null);
                    if (rateLimited(r.status)
                            || forbidden(r.status)
                            || transportFailed(r.status)) {
                        markHttpError();
                        // Sama seperti match: nilai kandidat
                        // yang sudah terkumpul, jangan buang.
                        pagesLeft = 0;
                        break;
                    }
                    if (r.status != 200) {
                        markHttpError();
                        continue;
                    }
                    try {
                        JSONObject root = new JSONObject(r.body);
                        cursors.put(q, jsonStr(root, "next"));
                        JSONArray hits = root.optJSONArray("hits");
                        if (hits != null) {
                            for (int i = 0; i < hits.length(); i++) {
                                JSONObject x = hits.optJSONObject(i);
                                if (x == null) continue;
                                String k = jsonStr(x, "isrc")
                                        + "|" + jsonStr(x, "title")
                                        + "|" + jsonStr(x, "artist")
                                        + "|" + jsonStr(x, "album")
                                        + "|" + x.optDouble(
                                                "duration");
                                if (seenHit.add(k)) allHits.add(x);
                            }
                        }
                    } catch (Exception e) {
                        markHttpError();
                        continue;
                    }
                    ev = evaluateLrcHits(allHits, song);
                }
            }
        }
        diagEvent("hit terkumpul=" + allHits.size()
                + " judul-tidak-cocok=" + ev.titleMismatch
                + " kandidat-lolos=" + ev.candHits.size());
        for (int i = 0; i < ev.candHits.size() && i < 8; i++) {
            diagEvent("kandidat lolos: "
                    + lrcCandText(ev.candHits.get(i))
                    + " skor=" + ev.candScores.get(i));
        }
        for (String rej : ev.rejected) {
            diagEvent("kandidat ditolak: " + rej);
        }
        if (ev.hit == null || ev.candHits.isEmpty()) return null;
        java.util.List<Integer> order = new ArrayList<>();
        for (int i = 0; i < ev.candHits.size(); i++) order.add(i);
        final LrcEval sortedEv = ev;
        Collections.sort(order, (a, b) ->
                sortedEv.candScores.get(b)
                        - sortedEv.candScores.get(a));
        int tried = 0;
        int transportFails = 0;
        Result plainFallback = null;
        java.util.Set<String> triedIsrc = new java.util.HashSet<>();
        for (int idx : order) {
            if (tried >= 6) break;
            String isrc = jsonStr(ev.candHits.get(idx), "isrc");
            if (isrc.isEmpty() || !triedIsrc.add(isrc)) continue;
            tried++;
            HttpResult t = http("GET",
                    "https://lrc.red/s/" + enc(isrc) + ".ttml",
                    headers("User-Agent", UA), null);
            if (rateLimited(t.status)) {
                markHttpError();
                return plainFallback;
            }
            if (transportFailed(t.status)) {
                markHttpError();
                // Satu ISRC timeout bukan bukti semua
                // kandidat gagal: coba kandidat berikut,
                // terbatas supaya jaringan mati tidak
                // membakar semua kandidat.
                if (++transportFails >= 2) {
                    return plainFallback;
                }
                continue;
            }
            if (t.status == 200) {
                List<Line> lines = filterCreditLines(
                        parseTtml(t.body), song);
                diagEvent("ISRC " + isrc + " TTML baris="
                        + lines.size() + " timingSane="
                        + timingSane(lines, song));
                if (timingSane(lines, song)) {
                    Result res = new Result();
                    res.lines = lines;
                    res.source = "lrc.red";
                    res.sourceUrl = "https://lrc.red/s/" + enc(isrc);
                    return res;
                }
                if (plainFallback == null) {
                    String plain = plainFromLines(lines);
                    if (!plain.isEmpty()) {
                        plainFallback = new Result();
                        plainFallback.plain = plain;
                        plainFallback.source = "lrc.red";
                        plainFallback.sourceUrl =
                                "https://lrc.red/s/" + enc(isrc);
                    }
                }
            }
            // 403/404/gagal TTML: coba .lrc kandidat yang
            // sama, lalu kandidat berikutnya (429 di atas
            // yang berhenti total).
            HttpResult l = http("GET",
                    "https://lrc.red/s/" + enc(isrc) + ".lrc",
                    headers("User-Agent", UA), null);
            if (rateLimited(l.status)) {
                markHttpError();
                return plainFallback;
            }
            if (transportFailed(l.status)) {
                markHttpError();
                if (++transportFails >= 2) {
                    return plainFallback;
                }
                continue;
            }
            if (l.status == 200) {
                List<Line> lines = filterCreditLines(
                        parseLrc(l.body), song);
                diagEvent("ISRC " + isrc + " LRC baris="
                        + lines.size() + " timingSane="
                        + timingSane(lines, song));
                if (timingSane(lines, song)) {
                    Result res = new Result();
                    res.lines = lines;
                    res.source = "lrc.red";
                    res.sourceUrl = "https://lrc.red/s/" + enc(isrc);
                    return res;
                }
                if (plainFallback == null) {
                    String plain = plainFromLines(lines);
                    if (!plain.isEmpty()) {
                        plainFallback = new Result();
                        plainFallback.plain = plain;
                        plainFallback.source = "lrc.red";
                        plainFallback.sourceUrl =
                                "https://lrc.red/s/" + enc(isrc);
                    }
                }
            }
            markHttpError();
        }
        return plainFallback;
    }

    /** Artis ketat: semua token berarti sisi pendek harus ada
     *  di sisi lain ("a2o" cocok "a2o a2o lite", "justice"
     *  cocok "justice connan mockasin"), bukan satu token
     *  umum saja yang bisa menarik lagu orang lain. */
    private static boolean artistMatches(String hitArtist, String want) {
        if (want.isEmpty() || hitArtist.isEmpty()) return false;
        if (hitArtist.equals(want)) return true;
        java.util.Set<String> hit = significantTokens(hitArtist);
        java.util.Set<String> req = significantTokens(want);
        if (hit.isEmpty() || req.isEmpty()) return false;
        if (hit.containsAll(req) || req.containsAll(hit)) {
            return true;
        }
        // Kredit inisial: katalog menulis "B. Midler,
        // Sarah Jessica Parker, Kathy Najimy" untuk lagu
        // Bette Midler (One Way or Another Hocus Pocus 2,
        // terbukti live v1.29.26) -- token "bette" tidak
        // pernah ada di sisi kandidat, jadi gerbang lama
        // menolak kandidat persisnya di semua provider.
        // Inisial satu huruf boleh mewakili nama depan
        // yang berawalan huruf itu, asal semua token sisi
        // pendek terwakili dan minimal satu token penuh
        // (>=3 huruf, mis. nama belakang) cocok persis:
        // inisial saja tidak pernah cukup.
        return initialArtistCovers(want, hitArtist)
                || initialArtistCovers(hitArtist, want);
    }

    /** Semua token sisi pendek terwakili di sisi panjang:
     *  persis, atau inisial satu huruf untuk token yang
     *  berawalan huruf itu. Wajib ada token penuh cocok. */
    private static boolean initialArtistCovers(
            String shortSide, String longSide) {
        List<String> longs = new ArrayList<>(
                java.util.Arrays.asList(longSide.split(" ")));
        boolean exactFull = false;
        boolean anyInitial = false;
        for (String tok : shortSide.split(" ")) {
            if (tok.isEmpty() || tok.equals("the")
                    || tok.equals("and") || tok.equals("feat")
                    || tok.equals("featuring")
                    || tok.equals("topic")) {
                continue;
            }
            int found = -1;
            boolean initial = false;
            for (int i = 0; i < longs.size(); i++) {
                String other = longs.get(i);
                if (other.equals(tok)) {
                    found = i;
                    initial = false;
                    break;
                }
                if (found < 0 && ((tok.length() == 1
                        && other.startsWith(tok))
                        || (other.length() == 1
                                && tok.startsWith(other)))) {
                    found = i;
                    initial = true;
                }
            }
            if (found < 0) return false;
            longs.remove(found);
            if (initial) {
                anyInitial = true;
            } else if (tok.length() >= 3) {
                exactFull = true;
            }
        }
        return anyInitial && exactFull;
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

    /** Judul dasar persis (segmen kurung dibuang dua
     *  sisi), lebih ketat dari titleMatches yang juga
     *  menerima segmen alternatif/awalan artis. */
    private static boolean baseTitleExact(String hitTitle,
                                          InnerTube.Song song) {
        String hit = normText(stripBracketed(
                dashTailClean(cleanTitle(hitTitle))));
        String want = normText(stripBracketed(
                dashTailClean(cleanTitle(song.title))));
        return !hit.isEmpty() && hit.equals(want);
    }

    /** Huruf aksara non-Latin sungguhan (katakana, Han,
     *  Hangul, Arab, Kiril...). Huruf Latin berdiakritik
     *  (ā di Hualālai) dan okina Hawai'i (ʻ, aksara
     *  COMMON) BUKAN beda aksara -- dulu keduanya
     *  terhitung non-Latin sehingga jalur campuran
     *  Moana 2 gagal hanya karena nama artisnya. */
    private static boolean hasNonLatinLetter(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 128 || !Character.isLetter(cp)) continue;
            Character.UnicodeScript script =
                    Character.UnicodeScript.of(cp);
            if (script != Character.UnicodeScript.LATIN
                    && script != Character.UnicodeScript.COMMON
                    && script
                            != Character.UnicodeScript.INHERITED) {
                return true;
            }
        }
        return false;
    }

    /** Deskriptor soundtrack (Inggris + setempat):
     *  "Original Motion Picture Soundtrack", "Trilha
     *  Sonora Original" (Portugis), "Banda Sonora",
     *  "Bande Originale française", "Colonna Sonora",
     *  "Deutscher Original Film-Soundtrack", "Muzyka
     *  z filmu", "Originalt Norsk Soundtrack". */
    private static boolean soundtrackDescriptor(String raw) {
        String n = " " + normText(cleanTitle(
                raw == null ? "" : raw)) + " ";
        return n.contains(" soundtrack ")
                || n.contains(" trilha sonora ")
                || n.contains(" banda sonora ")
                || n.contains(" bande originale ")
                || n.contains(" colonna sonora ")
                || n.contains(" muzyka z filmu ")
                || n.contains(" original film ")
                || n.contains(" motion picture ");
    }

    private static String albumBaseNorm(String raw) {
        return normText(stripBracketed(
                dashTailClean(cleanTitle(
                        raw == null ? "" : raw))));
    }

    /** Film di segmen judul: From "Moana 2"/Soundtrack,
     *  De "Vaiana 2", aus "Vaiana 2", z filmu "Vaiana 2".
     *  "" bila tidak ada kutipan Latin. */
    private static String filmBaseFromTitle(String hitTitle) {
        if (hitTitle == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[\"\u201C\u201D]([^\"\u201C\u201D]{2,60})"
                        + "[\"\u201C\u201D]")
                .matcher(hitTitle);
        while (m.find()) {
            String film = normText(m.group(1));
            if (!film.isEmpty() && hasLatin(film)) return film;
        }
        return "";
    }

    /** Kandidat soundtrack film/edisi LAIN dari album
     *  lagu: Tulou Tagaloa Moana 2 dijawab Vaiana
     *  (Moana 1, Prancis/Norwegia, artis Latin persis)
     *  karena gerbang lama hanya memeriksa edisi bahasa
     *  bila dasar albumnya sama. Sekarang: album lagu
     *  soundtrack + album kandidat soundtrack berdasar
     *  beda (termasuk sekuel Moana vs Moana 2, Descendants
     *  vs Descendants 2, judul film setempat Vaiana/
     *  Oceania 2) atau film di judul kandidat beda =
     *  ditolak, walau artis/judul/durasi mirip. Single
     *  berjudul lagu dan edisi Deluxe album yang sama
     *  bukan film lain. Deskriptor setempat album yang
     *  sama (Trilha Sonora) tetap album yang sama:
     *  dasarnya yang dibandingkan, bukan bahasanya. */
    private static boolean wrongSoundtrackCandidate(
            String hitTitle, String hitAlbum,
            InnerTube.Song song) {
        if (song == null) return false;
        String wantAlbum = cleanAlbum(song);
        if (!soundtrackDescriptor(wantAlbum)
                && !soundtrackDescriptor(song.title)) {
            return false;
        }
        String wantBase = albumBaseNorm(wantAlbum);
        if (wantBase.isEmpty()) return false;
        String film = filmBaseFromTitle(hitTitle);
        if (!film.isEmpty() && !film.equals(wantBase)
                && (soundtrackDescriptor(hitTitle)
                    || soundtrackDescriptor(hitAlbum))) {
            return true;
        }
        if (hitAlbum == null || hitAlbum.trim().isEmpty()
                || !soundtrackDescriptor(hitAlbum)) {
            return false;
        }
        String hitBase = albumBaseNorm(hitAlbum);
        if (hitBase.isEmpty() || hitBase.equals(wantBase)) {
            return false;
        }
        String songTitleBase = normText(stripBracketed(
                dashTailClean(cleanTitle(song.title))));
        if (hitBase.equals(songTitleBase)
                || hitBase.equals(songTitleBase + " single")
                || hitBase.equals(songTitleBase + " ep")) {
            return false;
        }
        if (hitBase.startsWith(wantBase + " ")) {
            String rest = hitBase.substring(
                    wantBase.length() + 1);
            String first = rest.split(" ")[0];
            // Moana -> Moana 2 / Descendants -> 2 adalah
            // sekuel lain; Moana 2 Deluxe edisi sama.
            return first.matches("\\d+|ii|iii|iv|v|vi");
        }
        return true;
    }

    /** Bukti artis ter-lokal: nama di satu sisi ditulis
     *  aksara non-Latin (アウリイ・クラヴァーリョ untuk
     *  Auli'i Cravalho, オリビア・フォアイ untuk Olivia
     *  Foa'i) -- token Latin ansambel bisa tidak ada
     *  sama sekali bila metadata lagu hanya artis pertama.
     *  Pemanggil wajib judul dasar persis + album film
     *  yang sama + durasi dekat/unik + bukan edisi bahasa
     *  eksplisit, jadi dub bahasa lain (album Japanese/
     *  Korean/Arabic..., judul terjemahan, film Vaiana)
     *  tetap tertahan gerbang itu. */
    private static boolean localizedArtistEvidence(
            String hitArtist, String want) {
        return hasNonLatinLetter(hitArtist)
                || hasNonLatinLetter(want);
    }

    /** Album kandidat deskriptor Inggris persis
     *  ("Original Motion Picture Soundtrack" dsb):
     *  identitas film+judul+durasi unik di album itu
     *  cukup walau artisnya ansambel Latin saja. Album
     *  deskriptor setempat (Trilha/Banda Sonora) tidak
     *  ikut jalur ini -- di sana wajib bukti ter-lokal
     *  di atas, supaya dub setempat berjudul sama tidak
     *  lolos hanya karena unik. */
    private static boolean englishSoundtrackAlbum(String raw) {
        String n = " " + normText(cleanTitle(
                raw == null ? "" : raw)) + " ";
        return n.contains(" original motion picture soundtrack ")
                || n.contains(" original soundtrack ")
                || n.contains(" motion picture soundtrack ")
                || n.contains(" original tv movie soundtrack ");
    }

    /** Artis campuran aksara: satu sisi nama ter-lokal
     *  (Jepang/Cina/dll) + ansambel Latin, sisi lain
     *  Latin. Mayoritas token Latin sisi campuran
     *  harus cocok ke sisi Latin, minimal 2 token.
     *  Pemanggil wajib judul persis + album + durasi. */
    /** Bahasa eksplisit di nama album kandidat. */
    private static java.util.Set<String> albumLanguageTokens(
            String hitAlbum) {
        return languageTokensIn(
                normText(cleanTitle(
                        hitAlbum == null ? "" : hitAlbum)));
    }

    /** Bahasa yang disiratkan aksara nama artis kandidat:
     *  katakana=Jepang, Hangul=Korea, Han=Cina, Arab,
     *  Kiril, Thai, Devanagari, Ibrani, Yunani. */
    private static java.util.Set<String> artistScriptLanguages(
            String rawArtist) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (rawArtist == null) return out;
        for (int i = 0; i < rawArtist.length();) {
            int cp = rawArtist.codePointAt(i);
            i += Character.charCount(cp);
            Character.UnicodeBlock block =
                    Character.UnicodeBlock.of(cp);
            if (block == null) continue;
            String b = block.toString();
            if (b.contains("KATAKANA") || b.contains("HIRAGANA")) {
                out.add("japanese");
            } else if (b.contains("HANGUL")) {
                out.add("korean");
            } else if (b.contains("CJK")) {
                out.add("chinese");
                out.add("mandarin");
                out.add("cantonese");
            } else if (b.contains("ARABIC")) {
                out.add("arabic");
            } else if (b.contains("CYRILLIC")) {
                out.add("russian");
                out.add("ukrainian");
                out.add("bulgarian");
                out.add("serbian");
            } else if (b.contains("THAI")) {
                out.add("thai");
            } else if (b.contains("DEVANAGARI")) {
                out.add("hindi");
            } else if (b.contains("HEBREW")) {
                out.add("hebrew");
            } else if (b.contains("GREEK")) {
                out.add("greek");
            }
        }
        return out;
    }

    /** Ketidakcocokan album hanya karena token bahasa
     *  di deskriptornya ("Frozen 2 (Japanese Original
     *  Motion Picture Soundtrack)", "Encanto (Trilha
     *  Sonora Original em Português)"), bukan remix/
     *  live/versi lain. Rekaman aslinya sering tetap
     *  terdaftar di album edisi bahasa itu (Into the
     *  Unknown artis Idina Menzel persis di album
     *  Jepang; Dos Oruguitas artis katakana Sebastián
     *  Yatra di album Portugis). Penyelamatan di
     *  pemanggil wajib artis persis, atau artis
     *  ter-lokal yang aksaranya BUKAN bahasa album itu
     *  (katakana di album Portugis = katalog ter-lokal;
     *  Han di album Mandarin = penyanyi dub). */
    private static boolean albumMismatchIsLanguageOnly(
            String hitAlbum, InnerTube.Song song) {
        if (hitAlbum == null || song == null
                || !versionMismatchAlbum(hitAlbum, song)) {
            return false;
        }
        boolean anyLanguage = false;
        for (String seg : versionSegments(hitAlbum)) {
            java.util.Set<String> langs =
                    languageTokensIn(seg);
            if (!langs.isEmpty()) anyLanguage = true;
            String rest = seg;
            for (String lang : langs) {
                rest = (" " + rest + " ")
                        .replace(" " + lang + " ", " ");
            }
            rest = rest.replaceAll(
                    "\\b(original|motion|picture|film|movie"
                            + "|soundtrack|version|edition"
                            + "|trilha|sonora|banda|bande"
                            + "|colonna|em|en|du|de|the)\\b",
                    " ").replaceAll("\\s+", " ").trim();
            if (!rest.isEmpty()
                    && segmentVersionMismatch(rest,
                            normText(cleanTitle(song.title))
                                    + " " + normText(cleanTitle(
                                            cleanAlbum(song))),
                            languageEditionTokens(
                                    cleanTitle(song.title)
                                            + " " + cleanTitle(
                                                    cleanAlbum(
                                                            song))))) {
                return false;
            }
        }
        return anyLanguage;
    }

    /** Album edisi bahasa yang rekamannya terbukti asli:
     *  dasar album + judul dasar persis + durasi dekat/
     *  tidak diketahui + artis persis, atau artis
     *  ter-lokal beraksara bukan bahasa albumnya. */
    private static boolean rescuedLanguageAlbum(
            String hitTitle, String hitAlbum,
            String rawHitArtist, String hitArtistNorm,
            String wantArtistNorm, double durDiff,
            boolean durUnknown, InnerTube.Song song) {
        if (!albumMismatchIsLanguageOnly(hitAlbum, song)
                || !baseTitleExact(hitTitle, song)
                || !(durDiff <= 5 || durUnknown)) {
            return false;
        }
        if (artistMatches(hitArtistNorm, wantArtistNorm)) {
            return true;
        }
        if (!localizedArtistEvidence(
                hitArtistNorm, wantArtistNorm)) {
            return false;
        }
        java.util.Set<String> scriptLangs =
                artistScriptLanguages(rawHitArtist);
        for (String lang : albumLanguageTokens(hitAlbum)) {
            if (scriptLangs.contains(lang)) return false;
        }
        return true;
    }

    /** Single soundtrack: album berdasar judul lagu
     *  ("Beyond (From \"Moana 2\") - Single") dan film
     *  di judul kandidat sama dengan album lagu. */
    private static boolean soundtrackSingleAlbumOk(
            String hitTitle, String hitAlbum,
            InnerTube.Song song) {
        if (song == null) return false;
        String wantBase = albumBaseNorm(cleanAlbum(song));
        if (wantBase.isEmpty()
                || !filmBaseFromTitle(hitTitle)
                        .equals(wantBase)) {
            return false;
        }
        String hitBase = albumBaseNorm(hitAlbum);
        String titleBase = normText(stripBracketed(
                dashTailClean(cleanTitle(song.title))));
        return hitBase.equals(titleBase)
                || hitBase.equals(titleBase + " single")
                || hitBase.equals(titleBase + " ep");
    }

    private static boolean mixedScriptArtistMatches(
            String hitArtist, String want) {
        if (hasLatin(want) && !hasNonLatinLetter(want)
                && hasLatin(hitArtist)
                && hasNonLatinLetter(hitArtist)) {
            java.util.Set<String> wantTok =
                    significantTokens(want);
            java.util.Set<String> hitLatin =
                    new java.util.HashSet<>();
            for (String tok : significantTokens(hitArtist)) {
                if (hasLatin(tok) && !hasNonLatinLetter(tok)) {
                    hitLatin.add(tok);
                }
            }
            int matched = 0;
            for (String tok : hitLatin) {
                if (wantTok.contains(tok)) matched++;
            }
            return matched >= 2
                    && matched * 2 > hitLatin.size();
        }
        // Cermin: artis lagu yang campuran, katalog Latin.
        if (hasLatin(hitArtist) && !hasNonLatinLetter(hitArtist)
                && hasLatin(want) && hasNonLatinLetter(want)) {
            return mixedScriptArtistMatches(want, hitArtist);
        }
        return false;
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
    /** Buang ekor " - Remaster(ed) [tahun]" / " - Single" /
     *  " - EP" dari judul: rekaman yang sama, katalog
     *  tidak konsisten menuliskannya. Ekor versi lain
     *  (Live/Remix/...) TIDAK dibuang di sini. */
    private static String dashTailClean(String t) {
        if (t == null) return "";
        String out = t.trim();
        for (int i = 0; i < 3; i++) {
            String next = out.replaceAll(
                    "(?i)\\s*-\\s*(?:\\d{4}\\s+)?"
                            + "remaster(?:ed)?(?:\\s+\\d{4})?\\s*$",
                    "").replaceAll(
                    "(?i)\\s*-\\s*(?:single|ep)\\s*$", "")
                    .trim();
            if (next.equals(out)) break;
            out = next;
        }
        return out;
    }

    private static boolean titleMatches(String hitTitle,
                                        InnerTube.Song song) {
        String hit = normText(stripBracketed(
                dashTailClean(cleanTitle(hitTitle))));
        String wantRaw = dashTailClean(cleanTitle(song.title));
        String want = normText(stripBracketed(wantRaw));
        if (hit.isEmpty() || want.isEmpty()) return false;
        if (hit.equals(want)) return true;
        // "Tulus - Teh Hijau" (judul video) vs "Teh Hijau".
        String artist = normText(cleanArtist(song.artist));
        if (!artist.isEmpty()
                && (want.equals(artist + " " + hit)
                    // mega#4: judul provider "Artis - Judul".
                    || hit.equals(artist + " " + want))) {
            return true;
        }
        // "AC/DC" vs "ACDC", "P!nk" ternormalisasi "p nk".
        if (hit.replace(" ", "").equals(want.replace(" ", ""))) {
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
    private static final String[] VERSION_MARKS = {
            "acoustic", "live", "remix", "instrumental", "karaoke",
            "version", "official", "feat", "featuring", "sped",
            "slowed", "acapella", "a capella", "mixed", "dj mix",
            "remastered", "remaster", "cover", "deluxe", "explicit",
            "radio edit", "nightcore", "demo", "reprise", "edit",
            "reverb", "8d", "mono", "stereo", "single", "ep",
            "bonus track", "extended", "clean", "dirty"};

    /** Segmen hanya penanda versi (boleh + tahun/angka)? */
    private static boolean isVersionSegment(String seg) {
        if (seg == null || seg.isEmpty()) return false;
        // "(Hocus Pocus 2 Version)"/"(Acoustic Version)":
        // segmen berakhiran penanda versi keras adalah
        // penanda versi, BUKAN judul alternatif -- dulu
        // "Hocus Pocus 2 Version" masuk titleForms sebagai
        // judul kedua dan membuang varian query semua
        // provider untuk lagu yang bukan berjudul itu.
        for (String mark : HARD_VERSION_MARKS) {
            if (seg.endsWith(" " + mark)) return true;
        }
        for (String mark : VERSION_MARKS) {
            if (seg.equals(mark)
                    || seg.startsWith(mark + " ")
                    || seg.endsWith(" " + mark)) {
                String rest = seg.replace(mark, " ").trim();
                boolean onlyYear = true;
                for (String tok : rest.split(" ")) {
                    if (!tok.isEmpty()
                            && !tok.matches("\\d{2,4}")) {
                        onlyYear = false;
                        break;
                    }
                }
                if (onlyYear) return true;
            }
        }
        return false;
    }

    private static String altTitleSegment(String title) {
        if (title == null) return "";
        Matcher m = Pattern.compile("[\\(\\[]([^)\\]]+)[\\)\\]]")
                .matcher(title);
        while (m.find()) {
            String seg = normText(m.group(1));
            if (seg.length() < 3) continue;
            if (isVersionSegment(seg)) continue;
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
    // Penanda versi keras: rekaman/liriknya memang beda.
    // Remaster/Single/EP/Deluxe/Mono/Stereo/feat bukan.
    private static final String[] HARD_VERSION_MARKS = {
            "remix", "remixes", "remixed", "version", "live",
            "acoustic", "instrumental", "karaoke", "a capella",
            "acapella", "sped up", "slowed", "nightcore", "demo",
            "cover", "radio edit", "extended", "dj mix",
            "reverb", "8d", "explicit", "clean version",
            "japanese version", "english version", "korean version"};

    // Bahasa edisi eksplisit (Disney dkk): "Japanese
    // Soundtrack Version", album "(Russian Original
    // Motion Picture Soundtrack)", "(Hindi)". Token
    // ternormalisasi; nama asli setempat ikut supaya
    // deskriptor non-Inggris tidak lolos terstrip.
    private static final String[] LANGUAGE_MARKS = {
            "japanese", "korean", "chinese", "mandarin",
            "cantonese", "hindi", "tamil", "telugu",
            "malayalam", "kannada", "bengali", "marathi",
            "punjabi", "gujarati", "urdu", "russian",
            "ukrainian", "spanish", "castilian", "portuguese",
            "brazilian", "french", "german", "italian",
            "dutch", "polish", "turkish", "arabic", "hebrew",
            "greek", "swedish", "norwegian", "danish",
            "finnish", "czech", "hungarian", "romanian",
            "bulgarian", "croatian", "serbian", "slovak",
            "slovenian", "estonian", "latvian", "lithuanian",
            "indonesian", "malay", "thai", "vietnamese",
            "tagalog", "filipino", "persian", "farsi",
            "english", "maori", "hawaiian", "samoan",
            "tahitian", "francais", "deutsch", "espanol",
            "portugues", "italiano", "nederlands", "polski",
            "turkce", "norsk", "dansk", "svenska", "suomi",
            "magyar", "romana", "hrvatski", "srpski",
            // Bentuk setempat di deskriptor soundtrack:
            // "Bande Originale française", "en Castellano",
            // "Deutscher Original Film-Soundtrack",
            // "Originele Nederlandstalige/Vlaamse",
            // "Originalt Norsk", "Svenskt", "Suomalainen".
            "francaise", "castellano", "deutscher",
            "deutsche", "nederlandstalige", "vlaamse",
            "originalt", "svenskt", "suomalainen",
            "alkuperainen", "portuguesa", "brasileira",
            "italiana", "espanola", "georgian"};

    private static java.util.Set<String> languageTokensIn(
            String norm) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (norm == null || norm.isEmpty()) return out;
        java.util.Set<String> toks = new java.util.HashSet<>(
                java.util.Arrays.asList(norm.split(" ")));
        for (String lang : LANGUAGE_MARKS) {
            if (toks.contains(lang)) out.add(lang);
        }
        return out;
    }

    /** Bahasa yang dinyatakan segmen edisi teks ini:
     *  segmen berisi soundtrack/version/edition/dub,
     *  atau segmen yang isinya hanya bahasa (+kata
     *  edisi). Judul biasa ber kata bahasa ("Russian
     *  Roulette") bukan edisi dan tidak masuk. */
    private static java.util.Set<String> languageEditionTokens(
            String raw) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String seg : versionSegments(raw)) {
            java.util.Set<String> langs = languageTokensIn(seg);
            if (langs.isEmpty()) continue;
            boolean editionWord = seg.contains("soundtrack")
                    || seg.contains("version")
                    || seg.contains("edition")
                    || seg.contains("dubbed")
                    || seg.contains(" dub");
            if (!editionWord) {
                String rest = seg;
                for (String lang : langs) {
                    rest = (" " + rest + " ")
                            .replace(" " + lang + " ", " ");
                }
                rest = rest.replaceAll(
                        "\\b(original|motion|picture|film|movie"
                                + "|single|ep|the)\\b", " ")
                        .replaceAll("\\s+", " ").trim();
                editionWord = rest.isEmpty();
            }
            if (editionWord) out.addAll(langs);
        }
        return out;
    }

    /** Segmen kurung + ekor dash sebuah judul/album. */
    private static java.util.List<String> versionSegments(
            String raw) {
        java.util.List<String> segs = new ArrayList<>();
        if (raw == null) return segs;
        Matcher m = Pattern.compile("[\\(\\[]([^)\\]]+)[\\)\\]]")
                .matcher(raw);
        while (m.find()) segs.add(normText(m.group(1)));
        int dash = raw.lastIndexOf(" - ");
        if (dash >= 0) {
            segs.add(normText(raw.substring(dash + 3)));
        }
        return segs;
    }

    /** Segmen ini penanda versi keras yang tidak ada di
     *  teks lagu (judul+album)? "Dave Aude Remix",
     *  "Japanese Version", "[A Capella]" tertangkap;
     *  "(feat. X)", "(Remastered 2011)", "- Single" tidak.
     *  Deskriptor soundtrack BUKAN versi lain: kata
     *  "version" di [From "Moana 2"/Soundtrack Version]
     *  / (Soundtrack Version) dulu menolak 12/16 trek
     *  Moana 2 yang benar (dan Disney lain). Frasa itu
     *  dibuang lalu sisa segmen tetap diperiksa keras
     *  (Remix/Live/dll di segmen sama tetap tertolak),
     *  dan bahasa eksplisit di segmen soundtrack
     *  ("Japanese/Korean/Russian Soundtrack Version")
     *  tetap versi bahasa lain kecuali lagu sendiri
     *  menyatakan edisi bahasa yang sama. */
    private static boolean segmentVersionMismatch(
            String seg, String wantNorm,
            java.util.Set<String> wantLangEdition) {
        if (seg == null || seg.isEmpty()) return false;
        if (seg.startsWith("feat ") || seg.startsWith("ft ")
                || seg.startsWith("featuring ")) {
            return false;
        }
        if ((" " + seg + " ").contains(" soundtrack ")) {
            for (String lang : languageTokensIn(seg)) {
                if (!wantLangEdition.contains(lang)) return true;
            }
            seg = seg.replace("soundtrack version", " ")
                    .replaceAll("\\s+", " ").trim();
            if (seg.isEmpty()) return false;
        } else {
            // Segmen hanya bahasa ("(Japanese)",
            // "(Hindi)") = edisi bahasa eksplisit.
            java.util.Set<String> langs = languageTokensIn(seg);
            if (!langs.isEmpty()) {
                String rest = seg;
                for (String lang : langs) {
                    rest = (" " + rest + " ")
                            .replace(" " + lang + " ", " ");
                }
                if (rest.trim().isEmpty()) {
                    for (String lang : langs) {
                        if (!wantLangEdition.contains(lang)) {
                            return true;
                        }
                    }
                    return false;
                }
            }
        }
        String bare = seg.replaceAll("\\bremaster(?:ed)?\\b", " ")
                .replaceAll("\\d{2,4}", " ")
                .replaceAll("\\s+", " ").trim();
        if (bare.isEmpty() || bare.equals("single")
                || bare.equals("ep") || bare.equals("album version")
                || bare.equals("original version")
                || bare.equals("deluxe")
                || bare.equals("deluxe edition")) {
            return false;
        }
        for (String mark : HARD_VERSION_MARKS) {
            boolean inSeg = (" " + seg + " ")
                    .contains(" " + mark + " ");
            if (inSeg && !(" " + wantNorm + " ")
                    .contains(" " + mark + " ")) {
                return true;
            }
        }
        return false;
    }

    private static boolean versionMismatch(String hitTitle,
                                           InnerTube.Song song) {
        if (hitTitle == null || song == null) return false;
        String want = normText(cleanTitle(song.title)) + " "
                + normText(cleanTitle(cleanAlbum(song)));
        java.util.Set<String> wantLang = languageEditionTokens(
                cleanTitle(song.title) + " "
                        + cleanTitle(cleanAlbum(song)));
        for (String seg : versionSegments(hitTitle)) {
            if (segmentVersionMismatch(seg, want, wantLang)) {
                return true;
            }
        }
        // Sebaliknya: lagu yang diminta versi keras
        // (mis. "... (Remix)") tidak boleh dijawab versi
        // bersihnya.
        String hitNorm = normText(cleanTitle(hitTitle));
        java.util.Set<String> hitLang =
                languageEditionTokens(hitTitle);
        for (String seg : versionSegments(
                cleanTitle(song.title))) {
            if (segmentVersionMismatch(seg, hitNorm, hitLang)) {
                return true;
            }
        }
        return false;
    }

    /** Penanda versi di nama album hasil ("Problem (The
     *  Remixes)", "My Everything (Japanese Version)")
     *  yang tidak ada di album/judul lagu. Hanya bila
     *  dasar albumnya memang album/judul lagu ini,
     *  supaya album kompilasi lain tidak ikut tertolak. */
    private static boolean versionMismatchAlbum(String hitAlbum,
                                                InnerTube.Song song) {
        if (hitAlbum == null || hitAlbum.trim().isEmpty()
                || song == null) return false;
        String base = normText(stripBracketed(
                dashTailClean(cleanTitle(hitAlbum))));
        String wantAlbum = normText(stripBracketed(
                dashTailClean(cleanTitle(cleanAlbum(song)))));
        String wantTitle = normText(stripBracketed(
                dashTailClean(cleanTitle(song.title))));
        if (!base.equals(wantAlbum) && !base.equals(wantTitle)) {
            return false;
        }
        String want = normText(cleanTitle(song.title)) + " "
                + normText(cleanTitle(cleanAlbum(song)));
        java.util.Set<String> wantLang = languageEditionTokens(
                cleanTitle(song.title) + " "
                        + cleanTitle(cleanAlbum(song)));
        for (String seg : versionSegments(hitAlbum)) {
            // Edisi bahasa album eksplisit ("(Russian
            // Original Motion Picture Soundtrack)",
            // "(Hindi)") tidak boleh terstrip jadi album
            // yang sama dengan edisi Inggris.
            for (String lang : languageTokensIn(seg)) {
                if (!wantLang.contains(lang)) return true;
            }
            if (segmentVersionMismatch(seg, want, wantLang)) {
                return true;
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
        if (hitAlbum == null || hitAlbum.trim().isEmpty()) {
            return false;
        }
        String hit = normText(stripBracketed(
                dashTailClean(cleanTitle(hitAlbum))));
        String want = normText(stripBracketed(
                dashTailClean(cleanTitle(cleanAlbum(song)))));
        // Album metadata kosong tetap bisa cocok lewat
        // album soundtrack turunan judul di bawah.
        if (hit.isEmpty()) return false;
        // Penanda bahasa eksplisit di album hasil tidak
        // boleh hilang terstrip kurung: "Moana 2
        // (Russian Original Motion Picture Soundtrack)"
        // bukan album yang sama dengan edisi Inggris,
        // terutama di jalur beda/campuran aksara yang
        // bersandar pada album cocok. Bahasa yang memang
        // bagian nama dasar album lagu ("French
        // Dispatch") atau edisi bahasa lagu sendiri
        // tetap boleh.
        java.util.Set<String> wantLang = languageEditionTokens(
                cleanTitle(cleanAlbum(song)));
        java.util.Set<String> wantBaseTok =
                new java.util.HashSet<>(
                        java.util.Arrays.asList(want.split(" ")));
        for (String lang : languageTokensIn(
                normText(cleanTitle(hitAlbum)))) {
            if (!wantLang.contains(lang)
                    && !wantBaseTok.contains(lang)) {
                return false;
            }
        }
        if (hit.equals(want)) return true;
        if (hit.equals(want + " single")
                || hit.equals(want + " ep")
                || want.equals(hit + " single")
                || want.equals(hit + " ep")) {
            return true;
        }
        // Album soundtrack turunan segmen judul adalah
        // album lagu ini walau metadata albumnya salah
        // ("Kathy Najimy" vs kandidat "Hocus Pocus 2
        // (Original Soundtrack)"): tanpa ini kandidat
        // persis kalah skor / jalur aksara tidak lolos
        // hanya karena album metadata rusak. Bahasa
        // eksplisit di album hasil sudah ditolak di atas.
        for (String d : derivedSoundtrackAlbums(song)) {
            String dn = normText(stripBracketed(
                    dashTailClean(cleanTitle(d))));
            if (hit.equals(dn)
                    || hit.equals(dn + " single")
                    || hit.equals(dn + " ep")) {
                return true;
            }
        }
        return false;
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
        // H18: metadata hilang bukan bukti cocok. Query
        // persis saja tidak cukup bila provider tidak
        // mengembalikan judul maupun artis sama sekali.
        if (t.isEmpty() && a.isEmpty()) {
            diagEvent("kandidat ditolak: metadata judul+artis"
                    + " kosong");
            return false;
        }
        if (!t.isEmpty() && !titleMatches(t, song)) {
            diagEvent("kandidat ditolak: judul=\"" + t
                    + "\" artis=\"" + a + "\" alasan=judul"
                    + " tidak cocok");
            return false;
        }
        // Versi lain (Remix/A Capella/Japanese Version/...)
        // ditolak di semua cabang, termasuk durasi tidak
        // diketahui/dekat: Problem album single memberi
        // "[A Capella]" berdurasi mirip (terbukti live).
        if (!t.isEmpty() && versionMismatch(t, song)) {
            diagEvent("kandidat ditolak: judul=\"" + t
                    + "\" artis=\"" + a + "\" alasan=versi lain");
            return false;
        }
        String albEarly = firstNonEmpty(data, "album", "albumName",
                "album_name");
        if (albEarly.isEmpty() && meta != null) {
            albEarly = firstNonEmpty(meta, "album", "albumName",
                    "album_name");
        }
        double dEarly = normalizeDuration(d, song);
        double durDiffEarly = song.durationSec > 0 && dEarly > 0
                ? Math.abs(dEarly - song.durationSec)
                : Double.MAX_VALUE;
        boolean rescuedAlbum = !t.isEmpty()
                && rescuedLanguageAlbum(t, albEarly, a,
                        normText(cleanArtist(a)),
                        normText(cleanArtist(song.artist)),
                        durDiffEarly,
                        song.durationSec <= 0 || dEarly <= 0,
                        song);
        boolean albumOkEarly = albumMatches(albEarly, song)
                || rescuedAlbum
                || soundtrackSingleAlbumOk(t, albEarly, song);
        if (versionMismatchAlbum(albEarly, song)
                && !rescuedAlbum) {
            diagEvent("kandidat ditolak: judul=\"" + t
                    + "\" album=\"" + albEarly
                    + "\" alasan=edisi album lain");
            return false;
        }
        // Film soundtrack lain (Vaiana Moana 1 untuk
        // lagu Moana 2) ditolak di gerbang bersama ini
        // juga, bukan hanya lrc.red: artis Latin persis
        // di film lain bukan lagu ini.
        if (wrongSoundtrackCandidate(t, albEarly, song)) {
            diagEvent("kandidat ditolak: judul=\"" + t
                    + "\" album=\"" + albEarly
                    + "\" alasan=film/edisi soundtrack lain");
            return false;
        }
        if (!a.isEmpty()) {
            String hitArtist = normText(cleanArtist(a));
            String wantArtist = normText(cleanArtist(song.artist));
            double dNorm = normalizeDuration(d, song);
            double durDiff = song.durationSec > 0 && dNorm > 0
                    ? Math.abs(dNorm - song.durationSec)
                    : Double.MAX_VALUE;
            boolean ok = artistMatches(hitArtist, wantArtist)
                    // Beda aksara (katakana Tulus) hanya bila
                    // judul terbukti persis dari metadata ini.
                    || (scriptMismatch(hitArtist, wantArtist)
                        && !t.isEmpty() && titleMatches(t, song))
                    // Artis soundtrack ter-lokal campuran
                    // (nama katakana + ansambel Latin,
                    // metadata lagu hanya artis pertama):
                    // judul dasar persis + album film yang
                    // sama + durasi dekat/tidak diketahui.
                    // Edisi bahasa/film lain sudah ditolak
                    // di atas.
                    || (!t.isEmpty()
                        && baseTitleExact(t, song)
                        && albumOkEarly
                        && localizedArtistEvidence(
                                hitArtist, wantArtist)
                        && (durDiff <= 15
                            || song.durationSec <= 0
                            || dNorm <= 0));
            if (!ok) {
                diagEvent("kandidat ditolak: judul=\"" + t
                        + "\" artis=\"" + a
                        + "\" alasan=artis tidak cocok");
                return false;
            }
        }
        d = normalizeDuration(d, song);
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
        if (!t.isEmpty() && titleMatches(t, song)
                && (albumMatches(alb, song) || rescuedAlbum)
                && song.durationSec > 0 && d > 0
                && Math.abs(d - song.durationSec) <= 15) {
            return true;
        }
        // Durasi video vs audio beda 5-15 dtk dan album
        // kosong/beda edisi (lagu dari video, katalog
        // audio): judul+artis dua-duanya terbukti persis
        // dari metadata ini dan bukan penanda versi lain
        // (Live/Acoustic/Remix tetap tertahan) -- itu
        // lagu yang sama, bukan lagu lain. Beda aksara
        // tidak ikut longgar di sini (tetap wajib album).
        boolean durOk = !t.isEmpty() && !a.isEmpty()
                && titleMatches(t, song)
                && artistMatches(normText(cleanArtist(a)),
                        normText(cleanArtist(song.artist)))
                && !versionMismatch(t, song)
                && song.durationSec > 0 && d > 0
                && Math.abs(d - song.durationSec) <= 15;
        if (!durOk) {
            diagEvent("kandidat ditolak: judul=\"" + t
                    + "\" artis=\"" + a + "\" durasi=" + d
                    + " alasan=durasi tidak cocok (lagu "
                    + song.durationSec + " dtk)");
        }
        return durOk;
    }

    /** Durasi provider detik vs milidetik (H18): putuskan
     *  dari kedekatan ke durasi lagu, bukan ambang 10000
     *  yang salah untuk lagu/podcast >2,7 jam. Nilai tak
     *  masuk akal (negatif/NaN/Infinity) menjadi 0. */
    private static double normalizeDuration(double d,
                                            InnerTube.Song song) {
        if (Double.isNaN(d) || Double.isInfinite(d) || d <= 0) {
            return 0;
        }
        if (song != null && song.durationSec > 0) {
            double asSec = Math.abs(d - song.durationSec);
            double asMs = Math.abs(d / 1000.0 - song.durationSec);
            if (asMs < asSec && d > 1000) return d / 1000.0;
            return d;
        }
        return d > 6 * 3600 ? d / 1000.0 : d;
    }

    /** "3:13.993" / "1:02:03" -> detik, 0 bila tidak terbaca. */
    private static double parseDurationText(String v) {
        if (v == null || v.trim().isEmpty()) return 0;
        try {
            String[] p = v.trim().split(":");
            if (p.length > 3) return 0;
            double sec = 0;
            for (int i = 0; i < p.length; i++) {
                double part = Double.parseDouble(p[i]);
                if (Double.isNaN(part) || Double.isInfinite(part)
                        || part < 0
                        || (i > 0 && part >= 60)) return 0;
                sec = sec * 60 + part;
            }
            return sec;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String firstNonEmpty(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = jsonStr(o, k);
            if (v != null && !v.trim().isEmpty()) return v;
        }
        return "";
    }

    /** Timing hasil tidak boleh jauh melewati durasi lagu:
     *  tanda kuat lirik lagu lain/versi lain. */
    private static boolean timingSane(List<Line> lines,
                                      InnerTube.Song song) {
        if (lines == null || lines.isEmpty()) return false;
        // Sanitasi dulu: satu kata/baris rusak atau outlier
        // jauh tidak membuang seluruh file yang identitasnya
        // sudah lolos gerbang. Daftar ini hasil parse segar,
        // aman diubah di tempat.
        int durMs = song != null && song.durationSec > 0
                ? song.durationSec * 1000 : 0;
        java.util.List<Line> kept = new ArrayList<>();
        int droppedOutlier = 0;
        for (Line l : lines) {
            if (l.startMs < 0) continue;
            if (durMs > 0 && l.startMs > durMs + 15000) {
                droppedOutlier++;
                continue;
            }
            if (l.endMs < l.startMs) l.endMs = l.startMs;
            if (durMs > 0 && l.endMs > durMs + 15000) {
                l.endMs = durMs + 15000;
            }
            l.words = saneWords(l.words, durMs);
            l.backingWords = saneWords(l.backingWords, durMs);
            if (l.backingEndMs > 0 && durMs > 0
                    && l.backingEndMs > durMs + 15000) {
                l.backingEndMs = durMs + 15000;
            }
            kept.add(l);
        }
        // Outlier mayoritas = timing memang lagu/versi lain.
        if (kept.isEmpty()
                || droppedOutlier > Math.max(2, kept.size() / 4)) {
            return false;
        }
        lines.clear();
        lines.addAll(kept);
        int lastEnd = 0;
        int firstStart = Integer.MAX_VALUE;
        java.util.Set<Integer> starts = new java.util.HashSet<>();
        int textLines = 0;
        for (Line l : lines) {
            if (l.text != null && !l.text.trim().isEmpty()) {
                textLines++;
            }
            starts.add(l.startMs);
            firstStart = Math.min(firstStart, l.startMs);
            lastEnd = Math.max(lastEnd, l.effectiveEndMs());
        }
        if (textLines == 0) return false;
        if (lines.size() > 2 && starts.size() < 3) return false;
        if (durMs <= 0) return true;
        if (firstStart > durMs) return false;
        // TTML parsial (H19): lirik berhenti di <35% lagu
        // panjang hampir pasti terpotong, bukan outro.
        if (song.durationSec > 90 && lines.size() > 4
                && lastEnd < durMs * 0.35) return false;
        return true;
    }

    /** Buang kata rusak (negatif/akhir<awal/jauh melewati
     *  durasi), jepit akhir kata yang kelewat jauh. */
    private static List<Word> saneWords(List<Word> words,
                                        int durMs) {
        if (words == null || words.isEmpty()) return words;
        java.util.List<Word> out = new ArrayList<>();
        for (Word w : words) {
            if (w.startMs < 0 || w.endMs < w.startMs) continue;
            if (durMs > 0 && w.startMs > durMs + 15000) continue;
            if (durMs > 0 && w.endMs > durMs + 15000) {
                w.endMs = durMs + 15000;
            }
            out.add(w);
        }
        return out.isEmpty() ? null : out;
    }

    /** Teks biasa dari baris bertiming (cadangan bila
     *  timing-nya tidak masuk akal tapi identitas lagu
     *  sudah terbukti dari metadata pencarian). */
    private static String plainFromLines(List<Line> lines) {
        if (lines == null) return "";
        StringBuilder sb = new StringBuilder();
        for (Line l : lines) {
            String t = l.text == null ? "" : l.text.trim();
            if (t.isEmpty()) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(t);
        }
        return sb.toString().trim();
    }

    private static boolean resultHasWords(Result r) {
        if (r == null || r.lines == null) return false;
        for (Line l : r.lines) {
            if (l.words != null && !l.words.isEmpty()) return true;
        }
        return false;
    }

    /** Buang baris kredit murni (mega#16) dari hasil semua
     *  sumber; judul/artis sama hanya di baris pertama (A6:
     *  chorus berjudul sama tidak ikut terhapus). */
    private static List<Line> filterCreditLines(List<Line> lines,
                                                InnerTube.Song song) {
        if (lines == null) return lines;
        List<Line> out = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if (l.text != null && isCreditLine(l.text, song, i == 0)
                    && !l.hasBacking()) {
                continue;
            }
            out.add(l);
        }
        return out.isEmpty() ? lines : out;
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
        // B6: "with" biasa di judul ("With or Without You")
        // bukan featuring; "with" hanya di dalam kurung atau
        // sesudah pemisah. feat/ft/featuring tetap bebas.
        Pattern pat = Pattern.compile(
                "\\b(?:feat\\.?|ft\\.?|featuring)\\s+"
                        + "([^\\)\\]]+)",
                Pattern.CASE_INSENSITIVE);
        Pattern withPat = Pattern.compile(
                "[\\(\\[,\\-]\\s*with\\s+([^\\)\\]]+)",
                Pattern.CASE_INSENSITIVE);
        String[] srcs = {song.title, song.artist};
        for (String src : srcs) {
            if (src == null) continue;
            Matcher m = pat.matcher(src);
            if (m.find()) {
                String f = cleanArtist(m.group(1)).trim();
                if (!f.isEmpty()) return f;
            }
            Matcher wm = withPat.matcher(src);
            if (wm.find()) {
                String f = cleanArtist(wm.group(1)).trim();
                if (!f.isEmpty()) return f;
            }
        }
        return "";
    }

    /** Durasi total dari atribut dur elemen body TTML
     *  ("3:32.879" / "212.879s"), 0 bila tidak ada. */
    private static double ttmlBodyDurSec(String ttml) {
        if (ttml == null) return 0;
        Matcher m = Pattern.compile(
                "<body[^>]*\\bdur=\"([^\"]+)\"").matcher(ttml);
        if (!m.find()) return 0;
        String v = m.group(1).trim();
        if (v.endsWith("s")) {
            try {
                return Double.parseDouble(
                        v.substring(0, v.length() - 1));
            } catch (Exception e) {
                return 0;
            }
        }
        return parseDurationText(v);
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
            // Judul remaster: kunci cache memakai judul
            // bersihnya (401 vs 200 terbukti live).
            String clean = remasterCleanTitle(song);
            if (!clean.isEmpty()) {
                for (String a : mainArtists) {
                    variants.add(new String[]{"getLyrics", clean,
                            a, album0, exact});
                    variants.add(new String[]{"getLyrics", clean,
                            a, "", exact});
                }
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
            // Offset durasi SEBELUM ekspansi petunjuk album:
            // dulu offset di ekor dan terpotong batas 44.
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
            // Petunjuk album diselang-seling antarartis.
            for (String al : albums) {
                for (String a : mainArtists) {
                    variants.add(new String[]{"getLyrics", title, a,
                            al, exact});
                }
            }
        }
        // Tanpa durasi server tidak pernah menjawab (401
        // terbukti live): varian tanpa durasi tidak ditanya.
        // Dedupe sebelum batas: duplikat tidak memakan slot.
        java.util.Set<String> seenVariant =
                new java.util.HashSet<>();
        variants.removeIf(v -> !seenVariant.add(
                v[0] + "|" + v[1] + "|" + v[2] + "|" + v[3]
                        + "|" + v[4]));
        if (variants.size() > 44) {
            variants = new ArrayList<>(variants.subList(0, 44));
        }
        if (variants.isEmpty()) {
            // Durasi tidak diketahui (pelengkapan metadata
            // gagal): kunci cache Better Lyrics tidak bisa
            // ditanya sama sekali. Itu BUKAN bukti lirik
            // tidak ada, jadi dicatat gagal dimuat (bisa
            // dicoba lagi sesudah metadata membaik), bukan
            // kosong yang terkunci TTL probe kosong.
            diagEvent("durasi tidak diketahui, kunci cache"
                    + " Better Lyrics tidak bisa ditanya");
            markHttpError();
            return null;
        }
        Result plainFallbackBetter = null;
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
            if (rateLimited(r.status) || forbidden(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                if (plainFallbackBetter != null) {
                    plainFallbackBetter.source = "Better Lyrics";
                    plainFallbackBetter.sourceUrl =
                            "https://github.com/boidushya/"
                                    + "better-lyrics";
                    return plainFallbackBetter;
                }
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
                res = parseBetterQq(jsonStr(data, "lyrics"), song);
            } else {
                String ttml = jsonStr(data, "ttml");
                if (ttml.isEmpty()) continue;
                // AKAR (2026-12-30): respons endpoint utama
                // hanya {"ttml":...} tanpa judul/artis
                // (terbukti live Problem/Teh Hijau/Sepatu/
                // Prince Ali), jadi metadataMatches selalu
                // menolaknya dan Better Lyrics praktis mati
                // walau liriknya ada. Bila metadata memang
                // dikirim, tetap divalidasi ketat; bila
                // tidak, yang menjaga adalah kunci cache
                // itu sendiri -- server hanya menjawab
                // query judul+artis+album+durasi yang
                // persis terdaftar (durasi meleset 10 dtk
                // atau tanpa durasi = 401, terbukti live)
                // -- ditambah durasi TTML dan timingSane.
                String mt = firstNonEmpty(data, "song", "title",
                        "trackName", "track_name", "name");
                String ma = firstNonEmpty(data, "artist",
                        "artistName", "artist_name", "artists");
                if (!mt.isEmpty() || !ma.isEmpty()) {
                    if (!metadataMatches(data, song)) continue;
                } else if (v[4].isEmpty()) {
                    continue;
                }
                // TTML terpotong (tanpa penutup) ditolak.
                if (!ttml.contains("</tt>")) continue;
                double ttmlDur = ttmlBodyDurSec(ttml);
                boolean exactDurVariant = v[4].equals(
                        String.valueOf(song.durationSec));
                if (ttmlDur > 0 && song.durationSec > 0
                        && Math.abs(ttmlDur - song.durationSec)
                                > 8) {
                    continue;
                }
                // Tanpa durasi body, hanya varian durasi
                // persis yang cukup bukti (offset tidak).
                if (ttmlDur <= 0 && mt.isEmpty() && ma.isEmpty()
                        && !exactDurVariant) {
                    continue;
                }
                List<Line> lines = filterCreditLines(
                        parseTtml(ttml), song);
                if (!timingSane(lines, song)) continue;
                // Parsial: baris terakhir jauh sebelum durasi
                // body/lagu = terpotong, bukan outro panjang
                // (ambang longgar 50% supaya outro asli lolos).
                if (song.durationSec > 90 && lines.size() > 4) {
                    int lastEnd = 0;
                    for (Line ln : lines) {
                        lastEnd = Math.max(lastEnd,
                                ln.effectiveEndMs());
                    }
                    double refDur = ttmlDur > 0 ? ttmlDur
                            : song.durationSec;
                    if (lastEnd < refDur * 500) continue;
                }
                res = new Result();
                res.lines = lines;
            }
            if (res == null || !usable(res)) continue;
            // Plain QQ hanya cadangan: varian berikutnya
            // masih bisa memberi synced dari sumber sama.
            if (!res.hasLines()) {
                if (plainFallbackBetter == null) {
                    plainFallbackBetter = res;
                }
                continue;
            }
            res.source = "Better Lyrics";
            res.sourceUrl =
                    "https://github.com/boidushya/better-lyrics";
            return res;
        }
        if (plainFallbackBetter != null) {
            plainFallbackBetter.source = "Better Lyrics";
            plainFallbackBetter.sourceUrl =
                    "https://github.com/boidushya/better-lyrics";
            return plainFallbackBetter;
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
            int lc = body.indexOf("LyricContent=\"");
            if (lc >= 0) {
                int from = lc + "LyricContent=\"".length();
                int to = body.lastIndexOf('"');
                if (to > from) {
                    content = body.substring(from, to)
                            .replace("\\\"", "\"")
                            .replace("\\n", "\n")
                            .replace("\\r", "\r");
                }
            }
            content = decodeEntities(content)
                    .replace("\uFEFF", "");
            String ti = "", ar = "", al = "";
            double saveTime = 0;
            Matcher sm = Pattern.compile("SaveTime=\"(\\d+)\"")
                    .matcher(body);
            if (sm.find()) saveTime = Double.parseDouble(sm.group(1));
            String[] rawLines = content.split(
                    "\\r\\n|\\n|\\r|\\u2028|\\u2029");
            Pattern linePat = Pattern.compile(
                    "^\\[(\\d+),(\\d+)\\](.*)$");
            Pattern metaPat = Pattern.compile(
                    "^\\[(ti|ar|al):([^\\]]*)\\]\\s*$");
            // A8: metadata hanya di header sebelum baris QRC
            // pertama; [ti:Fake] di tengah lirik adalah teks.
            boolean header = true;
            for (String raw : rawLines) {
                String t = raw.trim();
                if (linePat.matcher(t).find()) header = false;
                if (!header) break;
                Matcher mm = metaPat.matcher(t);
                if (mm.find()) {
                    if ("ti".equals(mm.group(1))) {
                        ti = mm.group(2).trim();
                    } else if ("ar".equals(mm.group(1))) {
                        ar = mm.group(2).trim();
                    } else {
                        al = mm.group(2).trim();
                    }
                }
            }
            if (!ti.isEmpty() && !titleMatches(ti, song)) return null;
            if (!ti.isEmpty() && versionMismatch(ti, song)) {
                return null;
            }
            if (versionMismatchAlbum(al, song)) return null;
            boolean arOk = false;
            if (!ar.isEmpty()) {
                String hitArtist = normText(cleanArtist(
                        ar.replace("/", " ")));
                String wantArtist = normText(cleanArtist(song.artist));
                arOk = artistMatches(hitArtist, wantArtist)
                        || (scriptMismatch(hitArtist, wantArtist)
                            && !ti.isEmpty()
                            && titleMatches(ti, song));
                if (!arOk) return null;
            }
            // Lantai identitas QQ: ti+ar dua-duanya wajib,
            // kecuali SaveTime kuat (selisih <=4 dtk) +
            // satu identitas terbukti. Plain dan synced
            // sama ketatnya.
            boolean tiOk = !ti.isEmpty() && titleMatches(ti, song);
            boolean strongSave = saveTime > 0
                    && song.durationSec > 0
                    && Math.abs(saveTime - song.durationSec) <= 4;
            if (!(tiOk && arOk)
                    && !(strongSave && (tiOk || arOk))) {
                return null;
            }
            if (saveTime > 0 && song.durationSec > 0) {
                double diff = Math.abs(saveTime - song.durationSec);
                boolean albumOk = albumMatches(al, song);
                if (diff > 4 && !(albumOk && diff <= 15)) return null;
            }
            List<Line> lines = new ArrayList<>();
            List<String> plainLines = new ArrayList<>();
            Pattern wordPat = Pattern.compile(
                    "\\((\\d+),(\\d+)\\)");
            for (String raw : rawLines) {
                String trimmed = raw.trim();
                Matcher lm = linePat.matcher(trimmed);
                if (!lm.find()) {
                    if (!trimmed.isEmpty()
                            && !metaPat.matcher(trimmed).find()
                            && !trimmed.startsWith("[offset:")
                            && !trimmed.startsWith("<?xml")) {
                        plainLines.add(decodeEntities(trimmed));
                    }
                    continue;
                }
                long startL = Long.parseLong(lm.group(1));
                long durL = Long.parseLong(lm.group(2));
                if (startL < 0 || startL > 6L * 3600 * 1000
                        || durL < 0 || durL > 3600L * 1000) {
                    continue;
                }
                int start = (int) startL;
                int dur = (int) durL;
                String rest = lm.group(3);
                List<Word> words = new ArrayList<>();
                StringBuilder text = new StringBuilder();
                Matcher wm = wordPat.matcher(rest);
                int last = 0;
                boolean anyWord = false;
                while (wm.find()) {
                    String w = rest.substring(last, wm.start());
                    long off = Long.parseLong(wm.group(1));
                    long wd = Long.parseLong(wm.group(2));
                    text.append(w);
                    String wt = w.trim();
                    if (!wt.isEmpty() && off <= 3600L * 1000
                            && wd <= 3600L * 1000) {
                        words.add(new Word(
                                (int) (start + off),
                                (int) (start + off + wd), wt));
                        anyWord = true;
                    }
                    last = wm.end();
                }
                // A3: segmen tak bertiming di ekor tetap teks.
                String tail = rest.substring(last);
                if (!tail.trim().isEmpty()) text.append(tail);
                String lineText = text.toString()
                        .replaceAll("\\s+", " ").trim();
                if (lineText.isEmpty()) continue;
                if (isCreditLine(lineText, song, lines.isEmpty())) {
                    continue;
                }
                Line line = new Line();
                line.startMs = start;
                line.endMs = start + Math.max(dur, 1);
                line.text = lineText;
                line.words = anyWord ? words : null;
                line.singer = 1;
                mergeSyllableWords(line);
                lines.add(line);
            }
            if (lines.isEmpty()) {
                // P5: QQ plain tanpa QRC tetap lirik.
                StringBuilder plain = new StringBuilder();
                for (String pl : plainLines) {
                    if (isCreditLine(pl, song,
                            plain.length() == 0)) continue;
                    if (plain.length() > 0) plain.append("\n");
                    plain.append(pl);
                }
                if (plain.toString().trim().isEmpty()) return null;
                Result res = new Result();
                res.plain = plain.toString().trim();
                return res;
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
        return isCreditLine(text, song, true);
    }

    private static boolean isCreditLine(String text,
                                        InnerTube.Song song,
                                        boolean firstLine) {
        if (text == null) return false;
        String n = normText(text);
        if (firstLine && song != null) {
            String title = normText(cleanTitle(song.title));
            String artist = normText(cleanArtist(song.artist));
            if (!title.isEmpty() && n.equals(title)) return true;
            if (!title.isEmpty() && !artist.isEmpty()
                    && (n.equals(title + " " + artist)
                        || n.equals(artist + " " + title))) {
                return true;
            }
        }
        String low = text.trim().toLowerCase(java.util.Locale.US);
        if (low.matches("^(lyrics?|composed|written|produced|"
                + "arranged|music|words) by[:\\s].{0,60}$")) {
            return true;
        }
        return text.trim().matches(
                "^(作词|作曲|编曲|制作人|演唱|原唱|填词|谱曲)"
                        + "\\s*[:：].{0,60}$");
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
        // Petunjuk album diselang-seling (bukan hanya [0]
        // lalu tanpa album): Problem album single memberi
        // A Capella, tanpa album memberi Word yang benar.
        List<String[]> variants = new ArrayList<>();
        String title = titles.get(0);
        String seg = titles.size() > 1 ? titles.get(1) : "";
        variants.add(new String[]{title, artists.get(0), album0,
                dur, ""});
        variants.add(new String[]{title, artists.get(0), "",
                dur, ""});
        if (albums.size() > 1) {
            variants.add(new String[]{title, artists.get(0),
                    albums.get(1), dur, ""});
        }
        String clean = remasterCleanTitle(song);
        if (!clean.isEmpty()) {
            variants.add(new String[]{clean, artists.get(0),
                    album0, dur, ""});
            variants.add(new String[]{clean, artists.get(0),
                    "", dur, ""});
        }
        if (artists.size() > 1) {
            variants.add(new String[]{title,
                    artists.get(artists.size() - 1), album0, dur, ""});
            variants.add(new String[]{title,
                    artists.get(artists.size() - 1), "", dur, ""});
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
        // varian tanpa durasi, diselang petunjuk album.
        if (song.durationSec > 0) {
            int[] offs = {1, -1, 2, -2};
            for (int i = 0; i < offs.length; i++) {
                int d = song.durationSec + offs[i];
                if (d <= 0) continue;
                variants.add(new String[]{title, artists.get(0),
                        album0, String.valueOf(d), ""});
                if (i + 2 < albums.size()) {
                    variants.add(new String[]{title, artists.get(0),
                            albums.get(i + 2), dur, ""});
                }
                if (!seg.isEmpty()) {
                    variants.add(new String[]{seg, artists.get(0),
                            "", String.valueOf(d), ""});
                }
            }
        }
        for (String a : artists) {
            variants.add(new String[]{title, a, album0, dur, ""});
            variants.add(new String[]{title, a, "", dur, ""});
        }
        for (String al : albums) {
            variants.add(new String[]{title, artists.get(0),
                    al, dur, ""});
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
        java.util.Set<String> seenVariant =
                new java.util.HashSet<>();
        variants.removeIf(v -> !seenVariant.add(
                v[0] + "|" + v[1] + "|" + v[2] + "|" + v[3]
                        + "|" + v[4]));
        if (variants.size() > 26) {
            variants = new ArrayList<>(variants.subList(0, 26));
        }
        Result lineFallback = null;
        int extraAfterFallback = 0;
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
            HttpResult r = httpRetryTransient("GET",
                    "https://lyricsplus.binimum.org/v2/lyrics/get?"
                            + qs,
                    headers("User-Agent", UA), null);
            if (lineFallback != null && ++extraAfterFallback > 8) {
                break;
            }
            if (rateLimited(r.status) || forbidden(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return lineFallback;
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
            Result res = parseLyricsPlus(body, song);
            if (res == null) continue;
            boolean metaOk = lyricsPlusNoMetadataOk(body, res, v,
                            title, artists.get(0), song)
                    || metadataMatches(body, song);
            if (!metaOk
                    && !lyricsPlusLongDurationOk(body, res, song)) {
                continue;
            }
            // Word menang atas Line: hasil tanpa timing kata
            // disimpan cadangan, varian berikutnya (terbatas)
            // masih bisa memberi Word dari sumber sama.
            if (resultHasWords(res)) return res;
            if (lineFallback == null) lineFallback = res;
        }
        return lineFallback;
    }

    /** LyricsPlus sumber Deezer menjawab lirik sinkron
     *  TANPA judul/artis/album di metadata (hanya source/
     *  songWriters/songParts/licence), jadi gerbang
     *  metadata kosong menolak lirik yang benar (One Way
     *  or Another Hocus Pocus 2: 50 baris kata-per-kata,
     *  terbukti live v1.29.26; kontrol artis ngawur 404,
     *  query Blondie dijawab metadata Apple Blondie yang
     *  tetap ditolak gerbang biasa). Hasil tanpa metadata
     *  hanya diterima bila query-nya persis judul penuh
     *  (termasuk segmen versi) + artis pertama -- server
     *  yang mencocokkan identitas itu -- DAN timing-nya
     *  utuh terhadap durasi lagu, atau terhadap durasi
     *  metadata (totalDuration/songParts) bila durasi
     *  lagu tidak diketahui. Varian judul terpotong/
     *  artis lain tidak ikut longgar. */
    private static boolean lyricsPlusNoMetadataOk(
            JSONObject body, Result res, String[] variant,
            String exactTitle, String firstArtist,
            InnerTube.Song song) {
        try {
            if (res == null || !res.hasLines()
                    || variant == null || variant.length < 2
                    || !exactTitle.equals(variant[0])
                    || !firstArtist.equals(variant[1])) {
                return false;
            }
            JSONObject meta = body.optJSONObject("metadata");
            if (meta == null) return false;
            String t = firstNonEmpty(meta, "title", "song",
                    "trackName", "name");
            String a = firstNonEmpty(meta, "artist",
                    "artistName", "artists");
            if (!t.isEmpty() || !a.isEmpty()) return false;
            int first = Integer.MAX_VALUE;
            int last = 0;
            for (Line l : res.lines) {
                first = Math.min(first, l.startMs);
                last = Math.max(last, l.effectiveEndMs());
            }
            if (last <= 0 || first == Integer.MAX_VALUE) {
                return false;
            }
            double refDur = song != null && song.durationSec > 0
                    ? song.durationSec : 0;
            if (refDur <= 0) {
                refDur = parseDurationText(firstNonEmpty(meta,
                        "totalDuration", "durationText"));
            }
            if (refDur <= 0) {
                JSONArray parts = meta.optJSONArray("songParts");
                if (parts != null) {
                    for (int i = 0; i < parts.length(); i++) {
                        JSONObject p = parts.optJSONObject(i);
                        if (p == null) continue;
                        double end = (p.optLong("time", 0)
                                + p.optLong("duration", 0))
                                / 1000.0;
                        if (end > refDur) refDur = end;
                    }
                }
            }
            if (refDur <= 0) return false;
            boolean ok = first < refDur * 500
                    && last > refDur * 500
                    && last < (refDur + 15) * 1000;
            if (ok) {
                diagEvent("LyricsPlus tanpa metadata judul/"
                        + "artis diterima: query judul persis"
                        + " + artis pertama, timing utuh"
                        + " terhadap durasi " + refDur + " dtk");
            }
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    /** Durasi metadata beda >15 dtk dari lagu (video vs
     *  audio) hanya diterima bila judul+artis+album persis,
     *  bersih versi dua arah, dan timing body membuktikan
     *  rekaman itu utuh terhadap durasi metadatanya --
     *  bukan versi bergeser yang kebetulan sejudul. */
    private static boolean lyricsPlusLongDurationOk(
            JSONObject body, Result res, InnerTube.Song song) {
        try {
            JSONObject meta = body.optJSONObject("metadata");
            if (meta == null || res == null || !res.hasLines()) {
                return false;
            }
            String t = firstNonEmpty(meta, "title", "song",
                    "trackName", "name");
            String a = firstNonEmpty(meta, "artist", "artistName",
                    "artists");
            String alb = firstNonEmpty(meta, "album", "albumName");
            double d = parseDurationText(firstNonEmpty(meta,
                    "totalDuration", "durationText"));
            if (d <= 0) d = meta.optDouble("duration", 0);
            d = normalizeDuration(d, song);
            if (t.isEmpty() || a.isEmpty() || d <= 0
                    || song.durationSec <= 0) return false;
            double diff = Math.abs(d - song.durationSec);
            if (diff <= 15 || diff > 45) return false;
            if (!titleMatches(t, song)
                    || versionMismatch(t, song)
                    || versionMismatchAlbum(alb, song)) {
                return false;
            }
            if (!artistMatches(normText(cleanArtist(a)),
                    normText(cleanArtist(song.artist)))) {
                return false;
            }
            if (!albumMatches(alb, song)) return false;
            int first = Integer.MAX_VALUE;
            int last = 0;
            for (Line l : res.lines) {
                first = Math.min(first, l.startMs);
                last = Math.max(last, l.effectiveEndMs());
            }
            // Timing utuh terhadap durasi rekaman metadata:
            // mulai wajar, berakhir mendekati tapi tidak
            // jauh melewati durasi itu.
            return first < d * 500
                    && last > d * 500
                    && last < (d + 15) * 1000;
        } catch (Exception e) {
            return false;
        }
    }

    private static int clampMs(long v) {
        if (v < 0) return -1;
        if (v > 6L * 3600 * 1000) return -1;
        return (int) v;
    }

    private static Result parseLyricsPlus(JSONObject body,
                                          InnerTube.Song song) {
        JSONArray raw = body.optJSONArray("lyrics");
        if (raw == null || raw.length() == 0) return null;
        // Singer: v1 = singer 1 bila ada; selain itu penyanyi
        // pertama yang muncul = 1, berikutnya = 2 (H21).
        java.util.Map<String, Integer> singerMap = new HashMap<>();
        boolean hasV1 = false;
        for (int i = 0; i < raw.length(); i++) {
            JSONObject l = raw.optJSONObject(i);
            JSONObject el = l == null ? null
                    : l.optJSONObject("element");
            String sg = el == null ? "" : jsonStr(el, "singer");
            if ("v1".equals(sg)) hasV1 = true;
        }
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < raw.length(); i++) {
            JSONObject l = raw.optJSONObject(i);
            if (l == null) continue;
            int start = clampMs(l.optLong("time", -1));
            if (start < 0) continue;
            long durL = l.optLong("duration", 0);
            int end = durL > 0 && durL <= 3600L * 1000
                    ? start + (int) durL : start;
            List<Word> words = new ArrayList<>();
            JSONArray syl = l.optJSONArray("syllabus");
            if (syl != null) {
                for (int j = 0; j < syl.length(); j++) {
                    JSONObject sy = syl.optJSONObject(j);
                    if (sy == null) continue;
                    String text = decodeEntities(
                            jsonStr(sy, "text")).trim();
                    int wt = clampMs(sy.optLong("time", -1));
                    if (!text.isEmpty() && wt >= 0) {
                        long wd = sy.optLong("duration", 0);
                        words.add(new Word(wt,
                                wd > 0 && wd <= 3600L * 1000
                                        ? wt + (int) wd : 0,
                                text));
                    }
                }
            }
            Line line = new Line();
            line.startMs = start;
            line.endMs = end;
            line.text = decodeEntities(jsonStr(l, "text"))
                    .replaceAll("\\s+", " ").trim();
            if (line.text.isEmpty()) line.text = joinWords(words);
            line.words = words.isEmpty() ? null : words;
            mergeSyllableWords(line);
            JSONObject el = l.optJSONObject("element");
            String singer = el == null ? "" : jsonStr(el, "singer");
            if (singer.isEmpty()) {
                line.singer = 1;
            } else if (hasV1) {
                line.singer = "v1".equals(singer) ? 1 : 2;
            } else {
                Integer mapped = singerMap.get(singer);
                if (mapped == null) {
                    mapped = singerMap.isEmpty() ? 1 : 2;
                    singerMap.put(singer, mapped);
                }
                line.singer = mapped;
            }
            boolean bg = (el != null && (el.optBoolean("background")
                    || "x-bg".equals(jsonStr(el, "role"))))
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
        lines = filterCreditLines(lines, song);
        sortLines(lines);
        attachBackingOnly(lines);
        fixEnds(lines);
        if (song != null && !timingSane(lines, song)) return null;
        if (lines.isEmpty()) return null;
        Result res = new Result();
        res.lines = lines;
        res.source = "LyricsPlus";
        res.sourceUrl = "";
        return res;
    }

    private static Result lrclibResult(JSONObject data,
                                       InnerTube.Song song,
                                       boolean allowPlain) {
        if (data == null || data.optBoolean("instrumental")) {
            return null;
        }
        if (!metadataMatches(data, song)) return null;
        // P4: timing kata asli dari lyricsfile bila ada;
        // hanya dipakai bila benar-benar memuat kata timed.
        String lyricsFile = jsonStr(data, "lyricsfile");
        if (lyricsFile.isEmpty()) {
            lyricsFile = jsonStr(data, "lyricsFile");
        }
        if (!lyricsFile.trim().isEmpty()) {
            List<Line> wordLines = parseLyricsFileYaml(
                    lyricsFile, song);
            if (wordLines == null) {
                wordLines = parseWordSyncFile(lyricsFile);
            }
            wordLines = filterCreditLines(wordLines, song);
            boolean hasWords = false;
            if (wordLines != null) {
                for (Line l : wordLines) {
                    if (l.words != null && !l.words.isEmpty()) {
                        hasWords = true;
                        break;
                    }
                }
            }
            if (hasWords && timingSane(wordLines, song)) {
                Result res = new Result();
                res.lines = wordLines;
                res.source = "LRCLIB";
                res.sourceUrl = "https://lrclib.net";
                return res;
            }
        }
        if (!jsonStr(data, "syncedLyrics").isEmpty()) {
            List<Line> lines = filterCreditLines(parseLrc(
                    jsonStr(data, "syncedLyrics")), song);
            if (timingSane(lines, song)) {
                Result res = new Result();
                res.lines = lines;
                res.source = "LRCLIB";
                res.sourceUrl = "https://lrclib.net";
                return res;
            }
        }
        if (allowPlain
                && !jsonStr(data, "plainLyrics").isEmpty()) {
            Result res = new Result();
            res.plain = decodeEntities(
                    jsonStr(data, "plainLyrics")).trim();
            if (res.plain.isEmpty()
                    || "null".equals(res.plain)) return null;
            res.source = "LRCLIB";
            res.sourceUrl = "https://lrclib.net";
            return res;
        }
        return null;
    }

    /** Skalar YAML subset lyricsfile LRCLIB: '...' ('' =
     *  kutip), "..." (escape umum), atau polos. */
    private static String yamlScalar(String v) {
        if (v == null) return "";
        String t = v.trim();
        if (t.length() >= 2 && t.startsWith("'")
                && t.endsWith("'")) {
            return t.substring(1, t.length() - 1)
                    .replace("''", "'");
        }
        if (t.length() >= 2 && t.startsWith("\"")
                && t.endsWith("\"")) {
            return t.substring(1, t.length() - 1)
                    .replace("\\\"", "\"")
                    .replace("\\\\", "\\")
                    .replace("\\n", "\n")
                    .replace("\\t", "\t");
        }
        return t;
    }

    /**
     * lyricsfile LRCLIB (terbukti live Problem): YAML
     * version/metadata{title,artist,album,duration_ms}/
     * lines[- text,start_ms,end_ms,words[- text,start_ms]].
     * Metadata tertanam divalidasi ketat; tidak cocok =
     * null (pemanggil jatuh ke syncedLyrics record yang
     * sudah lolos metadata luar). Bukan YAML = null.
     */
    private static List<Line> parseLyricsFileYaml(String body,
                                                  InnerTube.Song song) {
        if (body == null) return null;
        String t = body.trim();
        if (!t.startsWith("version:") && !t.contains("\nlines:")) {
            return null;
        }
        try {
            String mTitle = "", mArtist = "", mAlbum = "";
            long mDurMs = 0;
            boolean inMeta = false;
            boolean inLines = false;
            boolean inWords = false;
            List<Line> lines = new ArrayList<>();
            Line cur = null;
            Word curWord = null;
            for (String raw : body.split("\r\n|\n|\r")) {
                if (raw.trim().isEmpty()) continue;
                int indent = 0;
                while (indent < raw.length()
                        && raw.charAt(indent) == ' ') indent++;
                String line = raw.trim();
                if (indent == 0 && (line.startsWith("metadata:")
                        || line.startsWith("lines:")
                        || line.startsWith("plain:")
                        || line.startsWith("version:"))) {
                    inMeta = line.startsWith("metadata:");
                    inLines = line.startsWith("lines:");
                    inWords = false;
                    if (line.startsWith("plain:")) break;
                    continue;
                }
                if (inMeta && indent == 2) {
                    int colon = line.indexOf(':');
                    if (colon < 0) continue;
                    String k = line.substring(0, colon).trim();
                    String v = yamlScalar(line.substring(colon + 1));
                    if (k.equals("title")) mTitle = v;
                    else if (k.equals("artist")) mArtist = v;
                    else if (k.equals("album")) mAlbum = v;
                    else if (k.equals("duration_ms")) {
                        try {
                            mDurMs = Long.parseLong(v.trim());
                        } catch (Exception ignored) {}
                    } else if (k.equals("instrumental")
                            && v.equals("true")) {
                        return null;
                    }
                    continue;
                }
                if (!inLines) continue;
                if (line.startsWith("- text:")) {
                    String text = yamlScalar(
                            line.substring("- text:".length()));
                    if (indent == 0 || (cur == null && !inWords)
                            || indent < 2) {
                        cur = new Line();
                        cur.text = decodeEntities(text).trim();
                        cur.words = new ArrayList<>();
                        lines.add(cur);
                        inWords = false;
                        curWord = null;
                    } else if (inWords && cur != null) {
                        curWord = new Word(0, 0,
                                decodeEntities(text).trim());
                        if (!curWord.text.isEmpty()) {
                            cur.words.add(curWord);
                        } else {
                            curWord = null;
                        }
                    } else {
                        cur = new Line();
                        cur.text = decodeEntities(text).trim();
                        cur.words = new ArrayList<>();
                        lines.add(cur);
                        inWords = false;
                        curWord = null;
                    }
                    continue;
                }
                if (line.startsWith("words:")) {
                    inWords = true;
                    continue;
                }
                int colon = line.indexOf(':');
                if (colon < 0) continue;
                String k = line.substring(0, colon).trim();
                String v = yamlScalar(line.substring(colon + 1));
                long ms = -1;
                try { ms = Long.parseLong(v.trim()); }
                catch (Exception ignored) {}
                if (inWords && curWord != null
                        && k.equals("start_ms") && ms >= 0) {
                    curWord.startMs = (int) Math.min(ms,
                            6L * 3600 * 1000);
                } else if (inWords && curWord != null
                        && k.equals("end_ms") && ms >= 0) {
                    curWord.endMs = (int) Math.min(ms,
                            6L * 3600 * 1000);
                } else if (!inWords && cur != null
                        && k.equals("start_ms") && ms >= 0) {
                    cur.startMs = (int) Math.min(ms,
                            6L * 3600 * 1000);
                } else if (!inWords && cur != null
                        && k.equals("end_ms") && ms >= 0) {
                    cur.endMs = (int) Math.min(ms,
                            6L * 3600 * 1000);
                }
            }
            if (lines.isEmpty()) return null;
            // Metadata tertanam wajib cocok bila ada.
            if (!mTitle.isEmpty()
                    && (!titleMatches(mTitle, song)
                        || versionMismatch(mTitle, song))) {
                return null;
            }
            if (versionMismatchAlbum(mAlbum, song)) return null;
            if (!mArtist.isEmpty()) {
                String hitArtist = normText(cleanArtist(mArtist));
                String wantArtist = normText(
                        cleanArtist(song.artist));
                boolean ok = artistMatches(hitArtist, wantArtist)
                        || (scriptMismatch(hitArtist, wantArtist)
                            && !mTitle.isEmpty()
                            && titleMatches(mTitle, song));
                if (!ok) return null;
            }
            if (mDurMs > 0 && song.durationSec > 0
                    && Math.abs(mDurMs / 1000.0
                            - song.durationSec) > 15) {
                return null;
            }
            for (Line l : lines) {
                if (l.words != null && !l.words.isEmpty()) {
                    for (int i = 0; i < l.words.size(); i++) {
                        Word w = l.words.get(i);
                        if (w.endMs <= w.startMs) {
                            int next = i + 1 < l.words.size()
                                    ? l.words.get(i + 1).startMs
                                    : l.endMs;
                            w.endMs = Math.max(next,
                                    w.startMs + 1);
                        }
                    }
                    mergeSyllableWords(l);
                } else {
                    l.words = null;
                }
            }
            sortLines(lines);
            fixEnds(lines);
            return lines;
        } catch (Exception e) {
            return null;
        }
    }

    /** Berkas timing kata (TTML / LRC enhanced / JSON baris)
     *  dari provider; null bila bentuknya tidak dikenali. */
    private static List<Line> parseWordSyncFile(String body) {
        if (body == null) return null;
        String t = body.trim();
        try {
            if (t.startsWith("<")) return parseTtml(t);
            if (t.startsWith("{")) {
                JSONObject o = new JSONObject(t);
                JSONArray arr = o.optJSONArray("lyrics");
                if (arr == null) arr = o.optJSONArray("lines");
                if (arr != null) {
                    JSONObject wrap = new JSONObject()
                            .put("lyrics", arr);
                    Result r = parseLyricsPlus(wrap, null);
                    return r == null ? null : r.lines;
                }
                return null;
            }
            if (t.startsWith("[{")) {
                JSONArray arr = new JSONArray(t);
                JSONObject wrap = new JSONObject()
                        .put("lyrics", arr);
                Result r = parseLyricsPlus(wrap, null);
                return r == null ? null : r.lines;
            }
            return parseLrc(t);
        } catch (Exception e) {
            return null;
        }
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
                ? "" : cleanTitle(cleanAlbum(song));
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
        String clean = remasterCleanTitle(song);
        if (!clean.isEmpty()) {
            variants.add(new String[]{clean, artists.get(0),
                    "", dur});
            variants.add(new String[]{clean, artists.get(0),
                    album0, dur});
        }
        variants.add(new String[]{titles.get(0), artists.get(0),
                album0, ""});
        variants.add(new String[]{titles.get(0), artists.get(0),
                "", ""});

        java.util.Set<String> seenVariant =
                new java.util.HashSet<>();
        variants.removeIf(v -> !seenVariant.add(
                v[0] + "|" + v[1] + "|" + v[2] + "|" + v[3]));
        if (variants.size() > 14) {
            variants = new ArrayList<>(variants.subList(0, 14));
        }
        Result plainFallback = null;
        Result syncedFallback = null;
        int extraAfterSynced = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
            if (syncedFallback != null
                    && ++extraAfterSynced > 4) break;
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
            if (rateLimited(r.status) || forbidden(r.status)) {
                markHttpError();
                return syncedFallback != null
                        ? syncedFallback : plainFallback;
            }
            if (r.status == 404) continue;
            if (r.status != 200) {
                markHttpError();
                return syncedFallback != null
                        ? syncedFallback : plainFallback;
            }
            JSONObject data;
            try {
                data = new JSONObject(r.body);
            } catch (Exception e) {
                markHttpError();
                continue;
            }
            Result synced = lrclibResult(data, song, false);
            if (synced != null) {
                double d = normalizeDuration(
                        data.optDouble("duration", 0), song);
                double diff = song.durationSec > 0 && d > 0
                        ? Math.abs(d - song.durationSec) : 0;
                boolean wordLikely = data.optBoolean("hasWordSync")
                        || data.optBoolean("hasLyricsfile");
                // Line-only padahal word record mungkin ada,
                // atau durasi beda 5-15: simpan cadangan,
                // cari yang word/durasi lebih dekat (terbatas).
                if ((!resultHasWords(synced) && wordLikely)
                        || (diff > 4 && diff <= 15)) {
                    if (syncedFallback == null) {
                        syncedFallback = synced;
                    }
                    continue;
                }
                return synced;
            }
            if (plainFallback == null) {
                plainFallback = lrclibResult(data, song, true);
            }
        }
        if (syncedFallback != null && resultHasWords(syncedFallback)) {
            return syncedFallback;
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
            if (rateLimited(r.status) || forbidden(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return syncedFallback != null
                        ? syncedFallback : plainFallback;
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
                if (!titleMatches(jsonStr(x, "trackName"), song)) {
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
                if (!titleMatches(jsonStr(x, "trackName"), song)) {
                    continue;
                }
                double d = x.optDouble("duration");
                double durDiff = song.durationSec > 0 && d > 0
                        ? Math.abs(d - song.durationSec)
                        : Double.MAX_VALUE;
                String hitArtist = normText(cleanArtist(
                        jsonStr(x, "artistName")));
                boolean rescuedAlbum = rescuedLanguageAlbum(
                        jsonStr(x, "trackName"),
                        jsonStr(x, "albumName"),
                        jsonStr(x, "artistName"), hitArtist,
                        wantArtist, durDiff,
                        song.durationSec <= 0 || d <= 0, song);
                if (versionMismatch(jsonStr(x, "trackName"), song)
                        || (versionMismatchAlbum(
                                jsonStr(x, "albumName"), song)
                            && !rescuedAlbum)
                        || wrongSoundtrackCandidate(
                                jsonStr(x, "trackName"),
                                jsonStr(x, "albumName"), song)) {
                    continue;
                }
                boolean albumOk = albumMatches(
                        jsonStr(x, "albumName"), song)
                        || rescuedAlbum
                        || soundtrackSingleAlbumOk(
                                jsonStr(x, "trackName"),
                                jsonStr(x, "albumName"), song);
                boolean exact = artistMatches(hitArtist, wantArtist);
                // Sama seperti lrc.red: durasi video vs
                // audio 5-15 dtk, judul+artis persis dan
                // bukan versi lain tetap diterima; skor
                // durDiff menjaga kandidat persis menang.
                boolean durOk = durationMatches(d, song)
                        || (albumOk && durDiff <= 15)
                        || (exact && durDiff <= 15);
                if (!durOk) continue;
                boolean script = !exact
                        && scriptMismatch(hitArtist, wantArtist)
                        && ((albumOk && durationMatches(d, song))
                            || (durDiff <= 2
                                && titleDurCount == 1));
                // Sama seperti lrc.red: artis soundtrack
                // ter-lokal campuran + album film persis.
                if (!script && !exact && albumOk
                        && baseTitleExact(
                                jsonStr(x, "trackName"), song)
                        && localizedArtistEvidence(
                                hitArtist, wantArtist)
                        && (durDiff <= 15
                            || song.durationSec <= 0
                            || d <= 0)) {
                    script = true;
                }
                if (!exact && !script) continue;
                int score = (synced ? 1000 : 0)
                        + (x.optBoolean("hasWordSync") ? 50 : 0)
                        + (albumOk ? 100 : 0)
                        + (exact ? 50 : 0)
                        - (script ? 30 : 0)
                        - (durDiff == Double.MAX_VALUE
                            ? 0 : (int) Math.min(40, durDiff));
                cands.add(x);
                scores.add(score);
            }
            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < cands.size(); i++) order.add(i);
            Collections.sort(order,
                    (a, b) -> scores.get(b) - scores.get(a));
            int tried = 0;
            for (int idx : order) {
                if (tried >= 4) break;
                long id = cands.get(idx).optLong("id");
                if (id <= 0) continue;
                tried++;
                HttpResult gr = http("GET",
                        "https://lrclib.net/api/get/" + id, h, null);
                if (rateLimited(gr.status) || forbidden(gr.status)
                        || transportFailed(gr.status)) {
                    markHttpError();
                    return syncedFallback != null
                            ? syncedFallback : plainFallback;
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
                if (synced != null) {
                    double d = normalizeDuration(
                            data.optDouble("duration", 0), song);
                    double diff = song.durationSec > 0 && d > 0
                            ? Math.abs(d - song.durationSec) : 0;
                    boolean wordLikely =
                            data.optBoolean("hasWordSync")
                                    || data.optBoolean(
                                            "hasLyricsfile");
                    if ((!resultHasWords(synced) && wordLikely)
                            || (diff > 4 && diff <= 15)) {
                        if (syncedFallback == null) {
                            syncedFallback = synced;
                        }
                        continue;
                    }
                    return synced;
                }
                if (plainFallback == null) {
                    plainFallback = lrclibResult(data, song, true);
                }
            }
            if (syncedFallback != null) return syncedFallback;
            // mega#5: kandidat ada tetapi semua gagal
            // diambil/timing: query berikutnya tetap dicoba.
        }
        return syncedFallback != null
                ? syncedFallback : plainFallback;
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
        if (data == null || data.optBoolean("hidden")) return null;
        if (!metadataMatches(data, song)) return null;
        String body = jsonStr(data, "lyrics");
        if (body.trim().isEmpty()) return null;
        String format = jsonStr(data, "format")
                .toLowerCase(java.util.Locale.US).trim();
        Result res = new Result();
        // A5: format dari server otoritatif. Plain yang
        // diawali "<3" atau memuat "[00:10]" kutipan tetap
        // plain utuh, tidak ditebak jadi TTML/LRC.
        boolean declaredPlain = format.equals("plain")
                || format.equals("text") || format.equals("txt");
        boolean declaredTtml = format.equals("ttml");
        boolean declaredLrc = format.equals("lrc");
        String trimmed = body.trim();
        boolean looksTtml = trimmed.startsWith("<")
                && (trimmed.contains("<tt")
                    || trimmed.contains("<p ")
                    || trimmed.contains("<p>"));
        int stampLines = 0;
        int totalLines = 0;
        for (String ln : body.split("\\r\\n|\\n|\\r")) {
            if (ln.trim().isEmpty()) continue;
            totalLines++;
            if (ln.trim().startsWith("[")
                    && LRC_STAMP.matcher(ln.trim()).lookingAt()) {
                stampLines++;
            }
        }
        boolean looksLrc = stampLines >= 2
                || (stampLines == 1 && totalLines <= 2);
        if (!declaredPlain && (declaredTtml || looksTtml)) {
            res.lines = filterCreditLines(parseTtml(body), song);
        } else if (!declaredPlain && (declaredLrc || looksLrc)) {
            res.lines = filterCreditLines(parseLrc(body), song);
        }
        if (res.lines != null && !res.lines.isEmpty()
                && !timingSane(res.lines, song)) {
            return null;
        }
        // Timing bergeser video: lirik pertama mulai sangat
        // telat padahal durasi diketahui (intro asli selama
        // itu jarang; ambang longgar 60 dtk/30% durasi).
        if (res.hasLines() && song.durationSec > 90) {
            int first = Integer.MAX_VALUE;
            for (Line l : res.lines) {
                first = Math.min(first, l.startMs);
            }
            if (first > Math.max(60000,
                    song.durationSec * 300)) {
                return null;
            }
        }
        if (!res.hasLines()) {
            if (declaredTtml || declaredLrc) return null;
            if (!declaredPlain && (looksTtml || looksLrc)) {
                return null;
            }
            res.lines = null;
            res.plain = decodeEntities(body).trim();
            if (res.plain.isEmpty()) return null;
        }
        res.source = "UNISON";
        String vid = jsonStr(data, "videoId");
        if (vid.isEmpty()) vid = song.videoId == null
                ? "" : song.videoId;
        try {
            res.sourceUrl = "https://unison.betterlyrics.org/song/"
                    + enc(vid);
        } catch (Exception e) {
            res.sourceUrl = "https://unison.betterlyrics.org";
        }
        JSONObject sub = data.optJSONObject("submitter");
        String by = sanitizeDisplay(
                sub == null ? "" : jsonStr(sub, "displayName"));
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
        if (rateLimited(r.status) || forbidden(r.status)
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
                if (rateLimited(vr.status)) {
                    markHttpError();
                    return plainFallback;
                }
                if (forbidden(vr.status)
                        || transportFailed(vr.status)) {
                    // Error variants bukan akhir: metadata
                    // di bawah tetap dicoba (kecuali 429).
                    markHttpError();
                }
                if (vr.status == 200) {
                    try {
                        JSONObject root = new JSONObject(vr.body);
                        JSONArray arr = root.optJSONArray("data");
                        if (arr == null) {
                            arr = root.optJSONArray("variants");
                        }
                        if (arr != null) {
                            sortUnisonRecords(arr);
                            java.util.Set<String> seenRec =
                                    new java.util.HashSet<>();
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject data = arr.optJSONObject(i);
                                if (data == null) continue;
                                JSONObject inner0 =
                                        data.optJSONObject("data");
                                JSONObject rec = inner0 != null
                                        ? inner0 : data;
                                String recKey = rec.optLong("id")
                                        + "|" + jsonStr(rec, "format")
                                        + "|" + jsonStr(rec, "lyrics")
                                                .hashCode();
                                if (!seenRec.add(recKey)) continue;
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
            boolean plainFromVideo = plainFallback != null;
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
            String clean = remasterCleanTitle(ask);
            if (!clean.isEmpty()) {
                variants.add(new String[]{clean, artists.get(0),
                        "", "1"});
                variants.add(new String[]{clean, artists.get(0),
                        "", "0"});
            }
            // Judul dasar tanpa segmen versi untuk penemuan
            // record (metadata record tetap wajib lolos
            // gerbang judul/versi penuh).
            String unisonBase = stripBracketed(
                    titles.get(0)).trim();
            if (!unisonBase.isEmpty()
                    && !unisonBase.equals(titles.get(0))) {
                variants.add(new String[]{unisonBase,
                        artists.get(0), "", "1"});
                variants.add(new String[]{unisonBase,
                        artists.get(0), "", "0"});
            }
            java.util.Set<String> seenVariant =
                    new java.util.HashSet<>();
            variants.removeIf(v -> !seenVariant.add(
                    v[0] + "|" + v[1] + "|" + v[2] + "|" + v[3]));
            if (variants.size() > 12) {
                variants = new ArrayList<>(
                        variants.subList(0, 12));
            }
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String[] v : variants) {
                // Plain dari videoId sudah ada: varian
                // metadata hampir pasti mengulang plain yang
                // sama; exact search di bawah yang bisa
                // memberi synced (Teh Hijau richsync).
                if (plainFromVideo) break;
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
        if (rateLimited(r.status) || forbidden(r.status)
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
        sortUnisonRecords(arr);
        Result plain = null;
        int fetched = 0;
        java.util.Set<String> seenRec = new java.util.HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject data = arr.optJSONObject(i);
            if (data == null) continue;
            JSONObject inner = data.optJSONObject("data");
            if (inner != null) data = inner;
            if (data.optBoolean("hidden")) continue;
            String recKey = data.optLong("id") + "|"
                    + jsonStr(data, "videoId") + "|"
                    + jsonStr(data, "format") + "|"
                    + jsonStr(data, "lyrics").hashCode();
            if (!seenRec.add(recKey)) continue;
            if (exact || !jsonStr(data, "lyrics").trim().isEmpty()) {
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
            d = normalizeDuration(d, song);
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
            // Gerbang durasi q selaras provider lain:
            // judul+artis persis + beda <=15 dtk + bersih
            // versi diterima, bukan hanya <=4.
            boolean durOk = durationMatches(d, song)
                    || (song.durationSec > 0 && d > 0
                        && Math.abs(d - song.durationSec) <= 15
                        && !t.isEmpty() && titleMatches(t, song)
                        && !versionMismatch(t, song));
            if (!durOk) continue;
            if (!t.isEmpty() && versionMismatch(t, song)) continue;
            String vid = jsonStr(data, "videoId");
            String id = jsonStr(data, "id");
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

    /** Urutkan record UNISON: synced (richsync>linesync)
     *  sebelum plain, skor efektif lebih tinggi dulu,
     *  hidden paling belakang (ditolak parser). */
    private static void sortUnisonRecords(JSONArray arr) {
        try {
            java.util.List<JSONObject> list = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) list.add(o);
            }
            Collections.sort(list, (a, b) -> {
                JSONObject ra = a.optJSONObject("data") != null
                        ? a.optJSONObject("data") : a;
                JSONObject rb = b.optJSONObject("data") != null
                        ? b.optJSONObject("data") : b;
                int sa = unisonSyncRank(ra);
                int sb = unisonSyncRank(rb);
                if (sa != sb) return sb - sa;
                double ea = ra.optDouble("effectiveScore",
                        ra.optDouble("score", 0));
                double eb = rb.optDouble("effectiveScore",
                        rb.optDouble("score", 0));
                return Double.compare(eb, ea);
            });
            for (int i = 0; i < list.size(); i++) {
                arr.put(i, list.get(i));
            }
        } catch (Exception ignored) {}
    }

    private static int unisonSyncRank(JSONObject data) {
        if (data.optBoolean("hidden")) return -1;
        String sync = jsonStr(data, "syncType")
                .toLowerCase(java.util.Locale.US);
        String format = jsonStr(data, "format")
                .toLowerCase(java.util.Locale.US);
        if (sync.contains("rich") || format.equals("ttml")) return 3;
        if (sync.contains("line") || format.equals("lrc")) return 2;
        if (sync.contains("plain") || format.equals("plain")) {
            return 0;
        }
        return 1;
    }

    // ---- Musixmatch + Genius (Beta v1.29.16, Denny) ----
    // Dua sumber baru DI BELAKANG urutan lama dan DI ATAS
    // YouTube Music: lrc.red -> Better Lyrics -> LRCLIB ->
    // LyricsPlus -> UNISON -> Musixmatch -> Genius ->
    // YouTube Music. Urutan lama tidak digeser; keduanya
    // hanya menjawab bila sumber di atasnya kosong, dan
    // kegagalan keduanya tidak mengganggu sumber lama.
    // Gerbang judul/artis/durasi/versi sama ketatnya
    // (metadataMatches) supaya lagu lain tidak lolos.

    private static volatile String mxmToken = "";
    private static volatile long mxmTokenAt = 0;

    /** Token Musixmatch gratis (tanpa kunci akun).
     *  Beta v1.29.25: host desktop lama
     *  (apic-desktop + web-desktop-app-v1.0) kini memberi
     *  user_token semua-nol dan macro-nya menjawab lagu
     *  acak (terbukti live: SaWaDiKa/Negoro Angin/Disease
     *  semua dijawab NOKIA-Drake), jadi gerbang metadata
     *  menolak semuanya dan Musixmatch selalu kosong.
     *  Jalur appmobile (apic-appmobile + mac-ios-v2.0)
     *  memberi token asli dan kandidat persis untuk
     *  ketiga lagu itu. Token di-cache 10 menit, dibuang
     *  bila server menolak (401/captcha/renew). */
    private static String musixmatchToken(boolean force)
            throws Exception {
        long now = System.currentTimeMillis();
        if (!force && !mxmToken.isEmpty()
                && now - mxmTokenAt < 10 * 60 * 1000L) {
            return mxmToken;
        }
        String rand = Long.toString(now, 36)
                + Integer.toString(
                        (int) (Math.random() * 1_000_000), 36);
        HttpResult r = http("GET",
                "https://apic-appmobile.musixmatch.com/ws/1.1/"
                        + "token.get?app_id=mac-ios-v2.0&t="
                        + rand,
                headers("User-Agent",
                        "Musixmatch/7.9.5 (iPhone; iOS 17.0)",
                        "Accept", "application/json"), null);
        if (r.status != 200) {
            if (rateLimited(r.status) || forbidden(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
            }
            return "";
        }
        try {
            JSONObject root = new JSONObject(r.body);
            JSONObject msg = root.optJSONObject("message");
            JSONObject head = msg == null ? null
                    : msg.optJSONObject("header");
            int code = head == null ? 0
                    : head.optInt("status_code", 0);
            JSONObject body = msg == null ? null
                    : msg.optJSONObject("body");
            String tok = body == null ? ""
                    : jsonStr(body, "user_token");
            // Token semua-nol = token placeholder host
            // desktop lama, bukan sesi asli: jangan dipakai.
            boolean zeroToken = !tok.isEmpty()
                    && tok.replace("0", "").isEmpty();
            if (code == 200 && !tok.isEmpty() && !zeroToken) {
                mxmToken = tok;
                mxmTokenAt = now;
                return tok;
            }
            if (code == 401 || code == 429 || code >= 500
                    || zeroToken) {
                markHttpError();
            }
        } catch (Exception e) {
            markHttpError();
        }
        return "";
    }

    private static JSONObject mxmMacroCall(JSONObject macro,
                                           String name) {
        if (macro == null) return null;
        JSONObject msg = macro.optJSONObject("message");
        JSONObject body = msg == null ? null
                : msg.optJSONObject("body");
        JSONObject calls = body == null ? null
                : body.optJSONObject("macro_calls");
        JSONObject call = calls == null ? null
                : calls.optJSONObject(name);
        JSONObject cmsg = call == null ? null
                : call.optJSONObject("message");
        return cmsg == null ? null : cmsg.optJSONObject("body");
    }

    private static int mxmMacroStatus(JSONObject macro,
                                      String name) {
        if (macro == null) return 0;
        JSONObject msg = macro.optJSONObject("message");
        JSONObject body = msg == null ? null
                : msg.optJSONObject("body");
        JSONObject calls = body == null ? null
                : body.optJSONObject("macro_calls");
        JSONObject call = calls == null ? null
                : calls.optJSONObject(name);
        JSONObject cmsg = call == null ? null
                : call.optJSONObject("message");
        JSONObject head = cmsg == null ? null
                : cmsg.optJSONObject("header");
        return head == null ? 0 : head.optInt("status_code", 0);
    }

    /** Musixmatch: macro.subtitles.get (subtitle LRC sinkron
     *  baris) + matcher.track.get untuk validasi metadata.
     *  Plain lyrics_body hanya cadangan dan ditolak bila
     *  terpotong penanda lisensi Musixmatch (30%): lirik
     *  separuh lebih buruk daripada plain Genius/YTM. */
    private static Result providerMusixmatch(InnerTube.Song song)
            throws Exception {
        List<String> titles = titleForms(song);
        List<String> artists = artistForms(song);
        String album = cleanTitle(cleanAlbum(song));
        Result plainFallback = null;
        // Varian murah: artis pertama, lalu bentuk penuh.
        // {judul, artis, pakaiAlbum}: album metadata bisa
        // salah total (nama penyanyi pendamping), jadi
        // varian tanpa q_album wajib ada; judul dasar
        // tanpa segmen versi membantu matcher menemukan
        // treknya (matcher mengembalikan judul penuhnya,
        // gerbang metadata tetap menolak versi lain).
        List<String[]> variants = new ArrayList<>();
        variants.add(new String[]{titles.get(0), artists.get(0),
                "1"});
        if (!album.isEmpty()) {
            variants.add(new String[]{titles.get(0),
                    artists.get(0), "0"});
        }
        String baseTitle = stripBracketed(titles.get(0)).trim();
        if (!baseTitle.isEmpty()
                && !baseTitle.equals(titles.get(0))) {
            variants.add(new String[]{baseTitle, artists.get(0),
                    "0"});
        }
        if (artists.size() > 1) {
            variants.add(new String[]{titles.get(0),
                    artists.get(artists.size() - 1), "1"});
        }
        if (titles.size() > 1) {
            variants.add(new String[]{titles.get(1), artists.get(0),
                    "1"});
        }
        String clean = remasterCleanTitle(song);
        if (!clean.isEmpty()) {
            variants.add(new String[]{clean, artists.get(0), "1"});
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String[] v : variants) {
            if (!seen.add(v[0] + "|" + v[1] + "|" + v[2])) continue;
            String token = musixmatchToken(false);
            if (token.isEmpty()) return plainFallback;
            StringBuilder url = new StringBuilder(
                    "https://apic-appmobile.musixmatch.com/ws/1.1/"
                    + "macro.subtitles.get?format=json"
                    + "&namespace=lyrics_richsynched"
                    + "&subtitle_format=lrc"
                    + "&app_id=mac-ios-v2.0"
                    + "&usertoken=").append(enc(token))
                    .append("&q_track=").append(enc(v[0]))
                    .append("&q_artist=").append(enc(v[1]));
            if (!album.isEmpty() && "1".equals(v[2])) {
                url.append("&q_album=").append(enc(album));
            }
            if (song.durationSec > 0) {
                url.append("&q_duration=").append(song.durationSec)
                        .append("&f_subtitle_length=")
                        .append(song.durationSec)
                        .append("&f_subtitle_length_max_deviation=40");
            }
            HttpResult r = http("GET", url.toString(),
                    headers("User-Agent",
                            "Musixmatch/7.9.5 (iPhone; iOS 17.0)",
                            "Accept", "application/json",
                            "Cookie", "x-mxm-token-guid=" + token),
                    null);
            if (rateLimited(r.status) || forbidden(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return plainFallback;
            }
            if (r.status == 404) continue;
            if (r.status != 200) {
                markHttpError();
                return plainFallback;
            }
            JSONObject macro;
            try {
                macro = new JSONObject(r.body);
            } catch (Exception e) {
                markHttpError();
                continue;
            }
            JSONObject msg = macro.optJSONObject("message");
            JSONObject head = msg == null ? null
                    : msg.optJSONObject("header");
            int code = head == null ? 0
                    : head.optInt("status_code", 0);
            String hint = head == null ? ""
                    : jsonStr(head, "hint");
            if (code == 401 || "captcha".equals(hint)
                    || "renew".equals(hint)) {
                // Token kedaluwarsa/ditolak: buang, tandai
                // gagal dimuat (bukan kosong), berhenti.
                mxmToken = "";
                mxmTokenAt = 0;
                markHttpError();
                return plainFallback;
            }
            if (code == 404) continue;
            if (code != 200) {
                if (code == 429 || code >= 500) markHttpError();
                continue;
            }
            // Validasi metadata dari matcher.track.get.
            JSONObject trackBody = mxmMacroCall(macro,
                    "matcher.track.get");
            JSONObject track = trackBody == null ? null
                    : trackBody.optJSONObject("track");
            if (track == null) continue;
            JSONObject meta = new JSONObject();
            meta.put("title", jsonStr(track, "track_name"));
            meta.put("artist", jsonStr(track, "artist_name"));
            meta.put("album", jsonStr(track, "album_name"));
            double len = track.optDouble("track_length", 0);
            if (len > 0) meta.put("duration", len);
            if (!metadataMatches(meta, song)) {
                diagEvent("kandidat Musixmatch ditolak: judul=\""
                        + sanitizeDisplay(jsonStr(track,
                                "track_name"))
                        + "\" artis=\""
                        + sanitizeDisplay(jsonStr(track,
                                "artist_name")) + "\"");
                continue;
            }
            String shareUrl = jsonStr(track, "track_share_url");
            // Subtitle LRC sinkron lebih dulu.
            JSONObject subBody = mxmMacroCall(macro,
                    "track.subtitles.get");
            JSONArray subList = subBody == null ? null
                    : subBody.optJSONArray("subtitle_list");
            if (subList != null) {
                for (int i = 0; i < subList.length(); i++) {
                    JSONObject item = subList.optJSONObject(i);
                    JSONObject sub = item == null ? null
                            : item.optJSONObject("subtitle");
                    if (sub == null) continue;
                    String bodyText = jsonStr(sub, "subtitle_body");
                    if (bodyText.trim().isEmpty()) continue;
                    List<Line> lines = filterCreditLines(
                            parseLrc(bodyText), song);
                    if (lines == null || lines.isEmpty()
                            || !timingSane(lines, song)) {
                        continue;
                    }
                    Result res = new Result();
                    res.lines = lines;
                    res.plain = plainFromLines(lines);
                    res.source = "Musixmatch";
                    res.sourceUrl = shareUrl;
                    res.footer = "Lyrics from Musixmatch";
                    return res;
                }
            }
            // Plain cadangan (utuh saja).
            if (plainFallback == null) {
                JSONObject lyrBody = mxmMacroCall(macro,
                        "track.lyrics.get");
                JSONObject lyr = lyrBody == null ? null
                        : lyrBody.optJSONObject("lyrics");
                String plain = lyr == null ? ""
                        : jsonStr(lyr, "lyrics_body");
                String low = plain.toLowerCase(
                        java.util.Locale.US);
                boolean truncated = low.contains(
                        "this lyrics is not for commercial use")
                        || low.contains("*******")
                        || (lyr != null
                            && lyr.optInt("restricted", 0) == 1);
                plain = decodeEntities(plain).trim();
                if (!truncated && plain.length() >= 40) {
                    Result res = new Result();
                    res.plain = plain;
                    res.source = "Musixmatch";
                    res.sourceUrl = shareUrl;
                    res.footer = "Lyrics from Musixmatch";
                    plainFallback = res;
                }
            }
        }
        return plainFallback;
    }

    /** Genius tanpa kunci akun.
     *  Beta v1.29.25: endpoint lama api/search/multi
     *  selalu 403 anti-bot (terbukti di HP Denny dan
     *  live: Negoro Angin, SaWaDiKa, Dilhaara, Disease
     *  semuanya 403 padahal Genius punya lagunya).
     *  Jalur baru: api/search/song (pencarian lagu situs
     *  Genius) lalu lirik plain dari embed.js lagu itu
     *  (kecil, ~3-16 KB, bukan halaman ~450 KB).
     *  Request langsung dicoba dulu; bila Genius menolak
     *  (403/429/putus), request yang sama diulang lewat
     *  genius-com.translate.goog (Google Translate,
     *  _x_tr_tl=en supaya teks tidak diterjemahkan),
     *  yang terbukti menjawab 200 untuk keempat lagu
     *  itu dan kosong bersih untuk lagu tidak ada.
     *  Kandidat tetap wajib judul+artis cocok ketat dan
     *  versi lain ditolak. */
    private static HttpResult geniusGet(String url,
                                        Map<String, String> h) {
        HttpResult r = http("GET", url, h, null);
        if (r.status == 200 || r.status == 404) return r;
        if (!forbidden(r.status) && !rateLimited(r.status)
                && !transportFailed(r.status)) return r;
        // Genius menolak request langsung: ulang lewat
        // Google Translate. Kegagalan langsung tadi bukan
        // kegagalan sumber bila jalur ini menjawab.
        String path = url.startsWith("https://genius.com")
                ? url.substring("https://genius.com".length())
                : url;
        String sep = path.contains("?") ? "&" : "?";
        String via = "https://genius-com.translate.goog" + path
                + sep + "_x_tr_sl=auto&_x_tr_tl=en&_x_tr_hl=en";
        HttpResult r2 = http("GET", via, h, null);
        if (r2.status == 200 || r2.status == 404) {
            HTTP_ERROR.set(false);
            SOURCE_COOLDOWN_UNTIL.remove("Genius");
            diagEvent("Genius langsung ditolak (" + r.status
                    + "), jalur Google Translate menjawab "
                    + r2.status);
            return r2;
        }
        return r2.status > 0 ? r2 : r;
    }

    private static Result providerGenius(InnerTube.Song song)
            throws Exception {
        List<String> titles = titleForms(song);
        List<String> artists = artistForms(song);
        if (titles.get(0).trim().isEmpty()
                || artists.get(0).trim().isEmpty()) {
            return null;
        }
        Map<String, String> h = headers(
                "User-Agent", "Mozilla/5.0 (Macintosh; "
                        + "Intel Mac OS X 10_15_7) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/141.0.0.0 Safari/537.36",
                "Accept", "application/json, text/javascript, "
                        + "text/html;q=0.9",
                "Accept-Language", "en-US,en;q=0.9",
                "Referer", "https://genius.com/");
        List<String> queries = new ArrayList<>();
        queries.add(titles.get(0) + " " + artists.get(0));
        // Judul dasar tanpa segmen versi: pencarian Genius
        // mengembalikan halaman versi penuhnya (terbukti
        // live v1.29.26), gerbang judul/versi tetap ketat.
        String geniusBase = stripBracketed(titles.get(0)).trim();
        if (!geniusBase.isEmpty()
                && !geniusBase.equals(titles.get(0))) {
            queries.add(geniusBase + " " + artists.get(0));
        }
        if (titles.size() > 1) {
            queries.add(titles.get(1) + " " + artists.get(0));
        }
        java.util.Set<String> triedUrls = new java.util.HashSet<>();
        for (String q : queries) {
            HttpResult r = geniusGet(
                    "https://genius.com/api/search/song"
                            + "?per_page=5&q=" + enc(q), h);
            if (rateLimited(r.status) || forbidden(r.status)
                    || transportFailed(r.status)) {
                markHttpError();
                return null;
            }
            if (r.status == 404) continue;
            if (r.status != 200) {
                markHttpError();
                return null;
            }
            JSONObject root;
            try {
                root = new JSONObject(r.body);
            } catch (Exception e) {
                // HTML captcha menyamar 200: gagal dimuat.
                markHttpError();
                return null;
            }
            JSONObject resp = root.optJSONObject("response");
            if (resp == null) continue;
            List<JSONObject> hits = new ArrayList<>();
            JSONArray sections = resp.optJSONArray("sections");
            if (sections != null) {
                for (int si = 0; si < sections.length(); si++) {
                    JSONObject sec = sections.optJSONObject(si);
                    if (sec == null) continue;
                    if (!"song".equals(jsonStr(sec, "type"))) {
                        continue;
                    }
                    JSONArray hs = sec.optJSONArray("hits");
                    if (hs == null) continue;
                    for (int hi = 0; hi < hs.length(); hi++) {
                        JSONObject hit = hs.optJSONObject(hi);
                        JSONObject result = hit == null ? null
                                : hit.optJSONObject("result");
                        if (result != null) hits.add(result);
                    }
                }
            }
            JSONArray topHits = resp.optJSONArray("hits");
            if (topHits != null) {
                for (int hi = 0; hi < topHits.length(); hi++) {
                    JSONObject hit = topHits.optJSONObject(hi);
                    JSONObject result = hit == null ? null
                            : hit.optJSONObject("result");
                    if (result != null) hits.add(result);
                }
            }
            for (JSONObject result : hits) {
                String hitTitle = firstNonEmpty(result,
                        "title", "title_with_featured");
                JSONObject pa = result.optJSONObject(
                        "primary_artist");
                String hitArtist = pa == null ? ""
                        : jsonStr(pa, "name");
                if (hitArtist.isEmpty()) {
                    hitArtist = jsonStr(result,
                            "artist_names");
                }
                if (hitArtist.isEmpty()) {
                    hitArtist = jsonStr(result,
                            "primary_artist_names");
                }
                String url = jsonStr(result, "url");
                if (url.isEmpty()) {
                    String path = jsonStr(result, "path");
                    if (!path.isEmpty()) {
                        url = "https://genius.com" + path;
                    }
                }
                if (url.isEmpty()
                        || !url.startsWith("https://genius.com/")
                        || !triedUrls.add(url)) {
                    continue;
                }
                // Gerbang ketat tanpa durasi: judul dan
                // artis dua-duanya wajib cocok, versi
                // lain (termasuk terjemahan Genius) ditolak.
                if (!titleMatches(hitTitle, song)
                        || versionMismatch(hitTitle, song)) {
                    diagEvent("kandidat Genius ditolak: judul=\""
                            + sanitizeDisplay(hitTitle)
                            + "\" artis=\""
                            + sanitizeDisplay(hitArtist) + "\"");
                    continue;
                }
                String hitA = normText(cleanArtist(hitArtist));
                String wantA = normText(
                        cleanArtist(song.artist));
                String firstA = normText(
                        firstArtist(cleanArtist(song.artist)));
                if (!artistMatches(hitA, wantA)
                        && !artistMatches(hitA, firstA)) {
                    diagEvent("kandidat Genius ditolak artis: \""
                            + sanitizeDisplay(hitArtist) + "\"");
                    continue;
                }
                long songId = result.optLong("id", 0);
                Result res = geniusPage(url, songId, h, song);
                if (res != null) return res;
            }
        }
        return null;
    }

    private static Result geniusPage(String url, long songId,
                                     Map<String, String> h,
                                     InnerTube.Song song) {
        // Embed dulu: JS kecil berisi lirik plain utuh.
        if (songId > 0) {
            HttpResult e = geniusGet(
                    "https://genius.com/songs/" + songId
                            + "/embed.js", h);
            if (e.status == 200 && e.body != null) {
                String plain = extractGeniusEmbedLyrics(e.body);
                if (plain != null
                        && plain.trim().length() >= 40) {
                    Result res = new Result();
                    res.plain = plain.trim();
                    res.source = "Genius";
                    res.sourceUrl = url;
                    res.footer = "Lyrics from Genius";
                    return res;
                }
            } else if (rateLimited(e.status)
                    || forbidden(e.status)
                    || transportFailed(e.status)) {
                markHttpError();
                return null;
            }
        }
        HttpResult r = geniusGet(url, h);
        if (rateLimited(r.status) || forbidden(r.status)
                || transportFailed(r.status)) {
            markHttpError();
            return null;
        }
        if (r.status != 200 || r.body == null) {
            if (r.status != 404) markHttpError();
            return null;
        }
        String plain = extractGeniusLyrics(r.body);
        if (plain == null || plain.trim().length() < 40) {
            return null;
        }
        Result res = new Result();
        res.plain = plain.trim();
        res.source = "Genius";
        res.sourceUrl = url;
        res.footer = "Lyrics from Genius";
        return res;
    }

    /** Lirik dari embed.js Genius:
     *  document.write(JSON.parse('"...html..."')) --
     *  string JS-nya didekode, JSON string-nya diparse,
     *  lalu <p> di rg_embed_body diambil teksnya. */
    private static String extractGeniusEmbedLyrics(String js) {
        if (js == null) return null;
        try {
            String marker = "JSON.parse('";
            int idx = js.indexOf(marker);
            if (idx < 0) return null;
            int start = idx + marker.length();
            StringBuilder raw = new StringBuilder();
            boolean esc = false;
            for (int i = start; i < js.length(); i++) {
                char c = js.charAt(i);
                if (esc) {
                    raw.append('\\').append(c);
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == '\'') {
                    break;
                } else {
                    raw.append(c);
                }
            }
            // raw = isi string JS (escape masih utuh):
            // dekode escape JS dulu (\" \\ \n \/ \'),
            // hasilnya string JSON yang diparse JSONArray.
            StringBuilder decoded = new StringBuilder();
            String rawStr = raw.toString();
            for (int i = 0; i < rawStr.length(); i++) {
                char c = rawStr.charAt(i);
                if (c == '\\' && i + 1 < rawStr.length()) {
                    char n = rawStr.charAt(++i);
                    switch (n) {
                        case 'n': decoded.append('\n'); break;
                        case 'r': decoded.append('\r'); break;
                        case 't': decoded.append('\t'); break;
                        case 'b': decoded.append('\b'); break;
                        case 'f': decoded.append('\f'); break;
                        default: decoded.append(n); break;
                    }
                } else {
                    decoded.append(c);
                }
            }
            JSONArray arr = new JSONArray(
                    "[" + decoded.toString() + "]");
            String html = arr.optString(0, "");
            int body = html.indexOf("rg_embed_body");
            if (body < 0) return null;
            int pStart = html.indexOf("<p>", body);
            int pEnd = pStart < 0 ? -1
                    : html.indexOf("</p>", pStart);
            if (pStart < 0 || pEnd < 0) return null;
            String chunk = html.substring(pStart + 3, pEnd);
            chunk = chunk.replaceAll("(?i)<br\\s*/?>", "\n");
            chunk = chunk.replaceAll("<[^>]+>", "");
            chunk = decodeEntities(chunk);
            StringBuilder clean = new StringBuilder();
            int blank = 0;
            for (String ln : chunk.split("\n")) {
                String t = ln.replaceAll("[ \\t\\u00A0]+", " ")
                        .trim();
                if (t.isEmpty()) {
                    if (++blank > 1) continue;
                } else {
                    blank = 0;
                }
                if (clean.length() > 0) clean.append("\n");
                clean.append(t);
            }
            String plain = clean.toString().trim();
            return plain.isEmpty() ? null : plain;
        } catch (Exception e) {
            return null;
        }
    }

    /** Ambil teks semua data-lyrics-container: <br> jadi
     *  baris baru, tag lain dibuang, entitas didekode.
     *  Header "[Verse 1]" dsb dipertahankan seperti plain
     *  sumber lain. Kontainer bersarang ditangani dengan
     *  memindai sampai penutup seimbang sederhana: ambil
     *  potongan antar awal kontainer berikutnya. */
    private static String extractGeniusLyrics(String html) {
        if (html == null) return null;
        String marker = "data-lyrics-container=\"true\"";
        int idx = html.indexOf(marker);
        if (idx < 0) return null;
        StringBuilder out = new StringBuilder();
        while (idx >= 0) {
            int start = html.indexOf('>', idx);
            if (start < 0) break;
            start++;
            int next = html.indexOf(marker, start);
            // Akhir kontainer: sebelum kontainer berikut,
            // atau penanda akhir lirik halaman Genius.
            int end = next >= 0 ? html.lastIndexOf("<div", next)
                    : html.length();
            if (next < 0) {
                int foot = html.indexOf("Lyrics__Footer", start);
                if (foot > start) {
                    end = html.lastIndexOf("<div", foot);
                    if (end < start) end = foot;
                }
            }
            if (end < start) end = next >= 0 ? next : html.length();
            String chunk = html.substring(start, end);
            chunk = chunk.replaceAll("(?i)<br\\s*/?>", "\n");
            chunk = chunk.replaceAll("(?i)</(p|div)>", "\n");
            chunk = chunk.replaceAll("<[^>]+>", "");
            chunk = decodeEntities(chunk);
            // Rapikan spasi per baris, buang baris kosong
            // beruntun lebih dari satu.
            StringBuilder clean = new StringBuilder();
            int blank = 0;
            for (String ln : chunk.split("\n")) {
                String t = ln.replaceAll("[ \\t\\u00A0]+", " ")
                        .trim();
                if (t.isEmpty()) {
                    if (++blank > 1) continue;
                } else {
                    blank = 0;
                }
                if (clean.length() > 0) clean.append("\n");
                clean.append(t);
            }
            String text = clean.toString().trim();
            if (!text.isEmpty()) {
                if (out.length() > 0) out.append("\n");
                out.append(text);
            }
            idx = next;
        }
        String plain = out.toString().trim();
        return plain.isEmpty() ? null : plain;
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
        // Klasifikasi error direset antar percobaan: hasil
        // anonim yang menentukan gagal vs kosong beneran.
        HTTP_ERROR.set(false);
        Result signedOut = providerYtmOnce(null, song);
        if (usable(signedOut)) {
            HTTP_ERROR.set(false);
            return signedOut;
        }
        return signedOut;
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
        // 200 berisi error (bot/sesi) bukan kosong beneran.
        if (root.optJSONObject("error") != null) {
            markHttpError();
            return null;
        }
        String browseId = "";
        String browseParams = "";
        String looseId = "";
        String looseParams = "";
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
            String title = jsonStr(t, "title");
            if (title.isEmpty()) {
                title = InnerTube.runsText(t.optJSONObject("title"));
            }
            title = title.toLowerCase(java.util.Locale.US);
            JSONObject endpoint = t.optJSONObject("endpoint");
            JSONObject be = endpoint == null ? null
                    : endpoint.optJSONObject("browseEndpoint");
            String bid = be == null ? "" : jsonStr(be, "browseId");
            String pageType = "";
            if (be != null) {
                JSONObject cfg = be.optJSONObject(
                        "browseEndpointContextSupportedConfigs");
                JSONObject musicCfg = cfg == null ? null
                        : cfg.optJSONObject(
                                "browseEndpointContextMusicConfig");
                if (musicCfg != null) {
                    pageType = jsonStr(musicCfg, "pageType");
                }
            }
            boolean exactTab = "MUSIC_PAGE_TYPE_TRACK_LYRICS"
                    .equals(pageType)
                    || title.equals("lirik")
                    || title.equals("lyrics");
            boolean looseTab = title.contains("lirik")
                    || title.contains("lyrics")
                    || bid.startsWith("MPLYt");
            // Tab persis menang atas tab longgar berapa pun
            // urutannya di respons.
            if (!bid.isEmpty() && exactTab
                    && browseId.isEmpty()) {
                browseId = bid;
                browseParams = jsonStr(be, "params");
            } else if (!bid.isEmpty() && looseTab
                    && looseId.isEmpty()) {
                looseId = bid;
                looseParams = jsonStr(be, "params");
            }
        }
        if (browseId.isEmpty()) {
            browseId = looseId;
            browseParams = looseParams;
        }
        if (browseId.isEmpty()) {
            // Tanpa tab sama sekali = respons bot/rusak
            // (gagal dimuat); ada tab tapi tanpa Lirik =
            // kosong beneran.
            if (tabs.isEmpty()) markHttpError();
            return null;
        }
        // mega#7: browseId hanya disimpan persisten sesudah
        // browse terbukti berisi lirik; id salah tidak
        // mengunci YTM kosong selamanya.
        YTM_BROWSE_PARAMS.put(song.videoId, browseParams);
        Result browsed = providerYtmBrowse(ctx, song, browseId);
        if (usable(browsed)) {
            YTM_BROWSE_ID.put(song.videoId, browseId);
            trimMap(YTM_BROWSE_ID, 128, song.videoId);
            trimMap(YTM_BROWSE_PARAMS, 128, song.videoId);
            NativeData.setYtmLyricsBrowse(ctx, song.videoId,
                    browseId, browseParams);
        } else {
            YTM_BROWSE_PARAMS.remove(song.videoId);
        }
        return browsed;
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
        if (page.optJSONObject("error") != null) {
            markHttpError();
            return null;
        }
        List<JSONObject> shelves = new ArrayList<>();
        InnerTube.findAll(page, "musicDescriptionShelfRenderer", shelves);
        if (shelves.isEmpty()) return null;
        // Shelf lirik: utamakan footer sumber lirik
        // (Musixmatch/Sumber), lalu teks multi-baris
        // terpanjang; shelf deskripsi album tidak menang
        // hanya karena pertama (mega#7).
        String text = "", footer = "";
        int bestScore = Integer.MIN_VALUE;
        for (JSONObject shelf : shelves) {
            String t = InnerTube.runsText(
                    shelf.optJSONObject("description"));
            if (t == null || t.trim().isEmpty()) continue;
            String f = InnerTube.runsText(
                    shelf.optJSONObject("footer"));
            String flow = f == null ? ""
                    : f.toLowerCase(java.util.Locale.US);
            int nl = 0;
            for (int i = 0; i < t.length(); i++) {
                if (t.charAt(i) == '\n') nl++;
            }
            boolean lyricFooter = flow.contains("musixmatch")
                    || flow.contains("lyrics");
            // Minimum: shelf deskripsi pendek satu baris
            // bukan lirik, kecuali footer sumber lirik.
            if (!lyricFooter && nl < 1
                    && t.trim().length() < 80) continue;
            if (t.trim().length() < 20 && nl < 2) continue;
            int score = Math.min(t.trim().length(), 2000)
                    + nl * 50;
            if (flow.contains("musixmatch")) score += 800;
            else if (lyricFooter) score += 400;
            else if (flow.contains("sumber")
                    || flow.contains("source")) score += 150;
            if (score > bestScore) {
                bestScore = score;
                text = t;
                footer = f == null ? "" : f;
            }
        }
        if (text.trim().isEmpty()) return null;
        Result res = new Result();
        res.plain = decodeEntities(text).trim();
        if (res.plain.isEmpty() || "null".equals(res.plain)) {
            return null;
        }
        res.source = "YouTube Music";
        res.sourceUrl = "";
        res.footer = sanitizeDisplay(footer);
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
                    h.put(k, jsonStr(auth, k));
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
            Pattern.compile("\\[(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,4}))?\\]");
    private static final Pattern LRC_WORD =
            Pattern.compile("<(\\d{1,4}):(\\d{2})(?:[.:](\\d{1,4}))?>([^<]*)");
    private static final Pattern LRC_OFFSET =
            Pattern.compile("(?i)\\[offset:\\s*([+-]?\\d+)\\s*\\]");

    public static List<Line> parseLrc(String text) {
        List<Line> lines = new ArrayList<>();
        if (text == null) return lines;
        String body = decodeEntities(text.replace("\uFEFF", ""));
        String[] rawLines = body.split(
                "\\r\\n|\\n|\\r|\\u2028|\\u2029");
        // Offset hanya dari header sebelum baris bertiming
        // pertama (A8); konvensi: efektif = tag - offset.
        int offsetMs = 0;
        for (String raw : rawLines) {
            if (LRC_STAMP.matcher(raw).find()) break;
            Matcher om = LRC_OFFSET.matcher(raw);
            if (om.find()) {
                try {
                    long v = Long.parseLong(om.group(1));
                    offsetMs = (int) Math.max(-60000,
                            Math.min(60000, v));
                } catch (NumberFormatException ignored) {}
            }
        }
        List<Integer> endMarkers = new ArrayList<>();
        Pattern metaTag = Pattern.compile(
                "(?i)\\[(ti|ar|al|by|offset|length|re|ve|"
                        + "au|id|hash|sign)\\s*:[^\\]]*\\]");
        Pattern duet = Pattern.compile(
                "^(?:\\[(M|F)\\]|(M|F|Male|Female|A|B)\\s*[:：])"
                        + "\\s*(.*)$", Pattern.CASE_INSENSITIVE);
        for (String raw0 : rawLines) {
            String raw = raw0;
            Matcher stamps = LRC_STAMP.matcher(raw);
            List<Integer> times = new ArrayList<>();
            while (stamps.find()) {
                int t = stampMs(stamps);
                if (t >= 0) times.add(t);
            }
            if (times.isEmpty()) continue;
            String rest = metaTag.matcher(
                    LRC_STAMP.matcher(raw).replaceAll(""))
                    .replaceAll("").trim();
            List<Word> words = new ArrayList<>();
            Matcher wm = LRC_WORD.matcher(rest);
            while (wm.find()) {
                int wt = stampMs(wm);
                String w = wm.group(4).trim();
                if (!w.isEmpty() && wt >= 0) {
                    words.add(new Word(wt, 0, w));
                }
            }
            String untagged = rest.replaceAll("<[^>]*>", "")
                    .replaceAll("\\s+", " ").trim();
            if (untagged.isEmpty()) {
                // C6: stamp kosong = penanda akhir bait.
                for (int t : times) {
                    endMarkers.add(Math.max(0, t - offsetMs));
                }
                continue;
            }
            int singer = 1;
            Matcher dm = duet.matcher(untagged);
            if (dm.find()) {
                String who = dm.group(1) != null
                        ? dm.group(1) : dm.group(2);
                String wl = who.toLowerCase(java.util.Locale.US);
                singer = (wl.equals("f") || wl.equals("female")
                        || wl.equals("b")) ? 2 : 1;
                untagged = dm.group(3).trim();
                if (untagged.isEmpty()) continue;
            }
            // A7: jangkar kata = stamp terdekat kata pertama.
            int anchor = times.get(0);
            if (!words.isEmpty()) {
                int bestDiff = Integer.MAX_VALUE;
                for (int t : times) {
                    int diff = Math.abs(t - words.get(0).startMs);
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        anchor = t;
                    }
                }
            }
            for (int t : times) {
                Line line = new Line();
                line.startMs = Math.max(0, t - offsetMs);
                line.text = untagged;
                if (!words.isEmpty()) {
                    int shift = t - anchor;
                    line.words = new ArrayList<>();
                    for (Word w : words) {
                        line.words.add(new Word(
                                Math.max(0,
                                        w.startMs + shift - offsetMs),
                                0, w.text));
                    }
                }
                line.singer = singer;
                mergeSyllableWords(line);
                lines.add(line);
            }
        }
        sortLines(lines);
        // Akhir baris: stamp berikutnya yang lebih besar
        // (dwibahasa stamp sama tidak durasi nol), dibatasi
        // penanda akhir bait bila lebih dulu.
        Collections.sort(endMarkers);
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            int end = l.startMs + 6000;
            for (int j = i + 1; j < lines.size(); j++) {
                if (lines.get(j).startMs > l.startMs) {
                    end = lines.get(j).startMs;
                    break;
                }
            }
            for (int marker : endMarkers) {
                if (marker > l.startMs && marker < end) {
                    end = marker;
                    break;
                }
            }
            l.endMs = Math.max(end, l.startMs + 1);
        }
        fixWordEnds(lines);
        return lines;
    }

    /** Stamp LRC ke ms; -1 bila detik >=60 / overflow (H20). */
    private static int stampMs(Matcher m) {
        try {
            long min = Long.parseLong(m.group(1));
            long sec = Long.parseLong(m.group(2));
            if (sec >= 60 || min > 360) return -1;
            String frac = m.group(3);
            int ms = 0;
            if (frac != null && !frac.isEmpty()) {
                if (frac.length() == 4) {
                    ms = (Integer.parseInt(frac) + 5) / 10;
                } else {
                    ms = Integer.parseInt(
                            (frac + "000").substring(0, 3));
                }
            }
            long total = (min * 60 + sec) * 1000 + ms;
            return total > 6L * 3600 * 1000 ? -1 : (int) total;
        } catch (Exception e) {
            return -1;
        }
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
        // A9: entitas HTML + & telanjang tidak boleh
        // membunuh dokumen XML.
        String body = text.replace("\uFEFF", "")
                .replace("&nbsp;", " ")
                .replace("&rsquo;", "\u2019")
                .replace("&lsquo;", "\u2018")
                .replace("&rdquo;", "\u201D")
                .replace("&ldquo;", "\u201C")
                .replace("&hellip;", "\u2026")
                .replace("&mdash;", "\u2014")
                .replace("&ndash;", "\u2013");
        body = body.replaceAll(
                "&(?!(amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)",
                "&amp;");
        try {
            XmlPullParser x = Xml.newPullParser();
            x.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            x.setInput(new StringReader(body));
            Line cur = null;
            boolean curBeginPresent = false;
            int curBegin = 0;
            StringBuilder lineText = null;
            StringBuilder backingText = null;
            // Stack span: bg / excluded (x-translation/x-roman)
            List<Boolean> spanInBg = new ArrayList<>();
            List<Boolean> spanExcluded = new ArrayList<>();
            List<Word> spanStack = new ArrayList<>();
            List<StringBuilder> spanText = new ArrayList<>();
            List<Boolean> spanHasTimedChild = new ArrayList<>();
            List<Integer> divBegins = new ArrayList<>();
            int pDepth = 0;
            int event = x.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                String name = x.getName();
                if (event == XmlPullParser.START_TAG && name != null) {
                    if ("div".equals(name)) {
                        int db = ttmlMs(attr(x, "begin"),
                                divBegins.isEmpty() ? 0
                                        : divBegins.get(
                                                divBegins.size() - 1));
                        divBegins.add(Math.max(0, db));
                    } else if ("p".equals(name)) {
                        if (pDepth == 0) {
                            cur = new Line();
                            String beginAttr = attr(x, "begin");
                            curBeginPresent = beginAttr != null;
                            int parent = divBegins.isEmpty() ? 0
                                    : divBegins.get(
                                            divBegins.size() - 1);
                            curBegin = Math.max(0,
                                    ttmlMs(beginAttr, parent));
                            cur.startMs = curBegin;
                            String endAttr = attr(x, "end");
                            String durAttr = attr(x, "dur");
                            if (endAttr != null) {
                                cur.endMs = Math.max(0,
                                        ttmlMs(endAttr, parent));
                            } else if (durAttr != null) {
                                cur.endMs = curBegin + Math.max(0,
                                        ttmlMs(durAttr, 0));
                            }
                            String agent = attr(x, "agent");
                            cur.agentId = agent == null ? "" : agent;
                            cur.words = new ArrayList<>();
                            cur.backingWords = new ArrayList<>();
                            lineText = new StringBuilder();
                            backingText = new StringBuilder();
                            spanStack.clear();
                            spanText.clear();
                            spanHasTimedChild.clear();
                            spanInBg.clear();
                            spanExcluded.clear();
                            String pRole = attr(x, "role");
                            if (pRole != null
                                    && pRole.contains("x-bg")) {
                                spanInBg.add(true);
                                spanExcluded.add(false);
                                spanStack.add(null);
                                spanText.add(null);
                                spanHasTimedChild.add(false);
                            }
                        }
                        pDepth++;
                    } else if ("br".equals(name) && cur != null) {
                        // A1: <br/> pemisah kata, bukan penyatu.
                        boolean inBg = !spanInBg.isEmpty()
                                && spanInBg.get(spanInBg.size() - 1);
                        boolean excluded = !spanExcluded.isEmpty()
                                && spanExcluded.get(
                                        spanExcluded.size() - 1);
                        if (!excluded) {
                            if (inBg) backingText.append(' ');
                            else lineText.append(' ');
                            for (int i = 0; i < spanText.size(); i++) {
                                if (spanText.get(i) != null
                                        && spanInBg.get(i) == inBg
                                        && !spanExcluded.get(i)) {
                                    spanText.get(i).append(' ');
                                }
                            }
                        }
                    } else if ("span".equals(name) && cur != null) {
                        String role = attr(x, "role");
                        boolean parentBg = !spanInBg.isEmpty()
                                && spanInBg.get(spanInBg.size() - 1);
                        boolean parentEx = !spanExcluded.isEmpty()
                                && spanExcluded.get(
                                        spanExcluded.size() - 1);
                        boolean inBg = parentBg || (role != null
                                && role.contains("x-bg"));
                        boolean excluded = parentEx || (role != null
                                && (role.contains("x-translation")
                                    || role.contains("x-roman")));
                        spanInBg.add(inBg);
                        spanExcluded.add(excluded);
                        String spanAgent = attr(x, "agent");
                        if (spanAgent != null && !spanAgent.isEmpty()
                                && (cur.agentId == null
                                    || cur.agentId.isEmpty())
                                && !excluded && !inBg) {
                            cur.agentId = spanAgent;
                        }
                        String begin = attr(x, "begin");
                        if (begin != null && !excluded) {
                            if (!spanHasTimedChild.isEmpty()) {
                                spanHasTimedChild.set(
                                        spanHasTimedChild.size() - 1,
                                        true);
                            }
                            int wBegin = Math.max(0,
                                    ttmlMs(begin, curBegin));
                            String wEndAttr = attr(x, "end");
                            String wDurAttr = attr(x, "dur");
                            int wEnd = 0;
                            if (wEndAttr != null) {
                                wEnd = Math.max(0,
                                        ttmlMs(wEndAttr, curBegin));
                            } else if (wDurAttr != null) {
                                wEnd = wBegin + Math.max(0,
                                        ttmlMs(wDurAttr, 0));
                            }
                            spanStack.add(new Word(wBegin, wEnd, ""));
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
                        boolean excluded = !spanExcluded.isEmpty()
                                && spanExcluded.get(
                                        spanExcluded.size() - 1);
                        if (!excluded) {
                            if (inBg) backingText.append(t);
                            else lineText.append(t);
                            // sapuan7#11: teks hanya ke leluhur
                            // segolongan (bg/main), bukan semua.
                            for (int i = 0; i < spanText.size(); i++) {
                                if (spanText.get(i) != null
                                        && spanInBg.get(i) == inBg
                                        && !spanExcluded.get(i)) {
                                    spanText.get(i).append(t);
                                }
                            }
                        }
                    }
                } else if (event == XmlPullParser.END_TAG
                        && name != null) {
                    if ("div".equals(name)) {
                        if (!divBegins.isEmpty()) {
                            divBegins.remove(divBegins.size() - 1);
                        }
                    } else if ("span".equals(name) && cur != null
                            && !spanStack.isEmpty()) {
                        Word w = spanStack.remove(
                                spanStack.size() - 1);
                        StringBuilder sb = spanText.remove(
                                spanText.size() - 1);
                        boolean hasChild = !spanHasTimedChild.isEmpty()
                                && spanHasTimedChild.remove(
                                        spanHasTimedChild.size() - 1);
                        boolean inBg = !spanInBg.isEmpty()
                                && spanInBg.remove(
                                        spanInBg.size() - 1);
                        if (!spanExcluded.isEmpty()) {
                            spanExcluded.remove(
                                    spanExcluded.size() - 1);
                        }
                        if (w != null && sb != null && !hasChild) {
                            w.text = sb.toString()
                                    .replaceAll("\\s+", " ").trim();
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
                            cur.backingText = stripParens(
                                    backingText.toString()
                                            .replaceAll("\\s+", " ")
                                            .trim());
                            mergeSyllableWords(cur);
                            mergeBackingWords(cur);
                            if (!cur.text.isEmpty()
                                    || cur.hasBacking()) {
                                if (cur.words != null
                                        && cur.words.isEmpty()) {
                                    cur.words = null;
                                }
                                // A10: begin="0s" eksplisit tidak
                                // ditimpa kata pertama.
                                if (!curBeginPresent
                                        && cur.words != null
                                        && !cur.words.isEmpty()) {
                                    cur.startMs =
                                            cur.words.get(0).startMs;
                                }
                                if (cur.backingWords != null
                                        && !cur.backingWords.isEmpty()) {
                                    int bs = Integer.MAX_VALUE;
                                    int be = 0;
                                    for (Word bw : cur.backingWords) {
                                        bs = Math.min(bs, bw.startMs);
                                        be = Math.max(be, bw.endMs);
                                    }
                                    cur.backingStartMs = bs;
                                    cur.backingEndMs = be;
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
                            spanExcluded.clear();
                        }
                    }
                }
                event = x.next();
            }
        } catch (Exception ignored) {
            if (lines.isEmpty()) return lines;
        }
        // Singer (sapuan7#7): v1 = utama bila ada; selain itu
        // agent tersering = utama, bukan urutan deklarasi.
        String mainAgent = "";
        java.util.Map<String, Integer> counts = new HashMap<>();
        for (Line l : lines) {
            if (l.agentId != null && !l.agentId.isEmpty()) {
                Integer c = counts.get(l.agentId);
                counts.put(l.agentId, c == null ? 1 : c + 1);
            }
        }
        if (counts.containsKey("v1")) {
            mainAgent = "v1";
        } else {
            int best = -1;
            for (Line l : lines) {
                if (l.agentId == null || l.agentId.isEmpty()) {
                    continue;
                }
                int c = counts.get(l.agentId);
                if (c > best) {
                    best = c;
                    mainAgent = l.agentId;
                }
            }
        }
        for (Line l : lines) {
            l.singer = (l.agentId == null || l.agentId.isEmpty()
                    || l.agentId.equals(mainAgent)) ? 1 : 2;
        }
        sortLines(lines);
        attachBackingOnly(lines);
        fixEnds(lines);
        fixWordEnds(lines);
        // Backing end maksimum sesudah fix kata (sapuan7#5).
        for (Line l : lines) {
            if (l.backingWords != null
                    && !l.backingWords.isEmpty()) {
                int be = l.backingEndMs;
                for (Word bw : l.backingWords) {
                    be = Math.max(be, bw.endMs);
                }
                l.backingEndMs = be;
            }
        }
        return lines;
    }

    /** "(Yeah!)" -> "Yeah!" (Music space shows backing bare). */
    static String stripParens(String t) {
        if (t == null) return "";
        String str = t.trim();
        // "(Yeah) (oh)" -> "Yeah oh"
        if (str.matches("(\\([^()]*\\)\\s*)+")
                || str.matches("(\\[[^\\[\\]]*\\]\\s*)+")) {
            return str.replaceAll("[()\\[\\]]", " ")
                    .replaceAll("\\s+", " ").trim();
        }
        while (str.length() >= 2
                && ((str.startsWith("(") && str.endsWith(")"))
                    || (str.startsWith("[") && str.endsWith("]")))) {
            char open = str.charAt(0);
            char close = open == '(' ? ')' : ']';
            int depth = 0;
            boolean wraps = true;
            for (int i = 0; i < str.length(); i++) {
                char c = str.charAt(i);
                if (c == open) depth++;
                else if (c == close) depth--;
                if (depth == 0 && i < str.length() - 1) {
                    wraps = false;
                    break;
                }
            }
            if (!wraps || depth != 0) break;
            str = str.substring(1, str.length() - 1).trim();
        }
        return str;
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
            int lEnd = Math.max(l.endMs, l.startMs);
            Line host = null;
            int bestOverlap = Integer.MIN_VALUE;
            int bestDist = Integer.MAX_VALUE;
            for (Line c : lines) {
                if (c == l || c.text == null
                        || c.text.trim().isEmpty()) {
                    continue;
                }
                int cEnd = Math.max(c.endMs, c.startMs);
                int overlap = Math.min(lEnd, cEnd)
                        - Math.max(l.startMs, c.startMs);
                int dist = Math.abs(c.startMs - l.startMs);
                if (overlap > bestOverlap
                        || (overlap == bestOverlap
                            && dist < bestDist)) {
                    bestOverlap = overlap;
                    bestDist = dist;
                    host = c;
                }
            }
            // Fallback hanya host dekat (<=15 dtk); backing
            // jauh tidak ditempel ke baris masa depan.
            if (host != null && bestOverlap < -500
                    && bestDist > 15000) {
                host = null;
            }
            if (host != null && !host.hasBacking()) {
                host.backingText = l.backingText;
                host.backingWords = l.backingWords;
                host.backingStartMs = l.backingStartMs > 0
                        ? l.backingStartMs : l.startMs;
                host.backingEndMs = l.backingEndMs > 0
                        ? l.backingEndMs : l.endMs;
                lines.remove(i);
            } else if (host != null) {
                // Host sudah punya backing: gabung teksnya
                // bila beda, jangan hilang.
                if (!host.backingText.contains(l.backingText)) {
                    host.backingText = host.backingText
                            + " / " + l.backingText;
                    host.backingEndMs = Math.max(
                            host.backingEndMs,
                            l.backingEndMs > 0
                                    ? l.backingEndMs : l.endMs);
                }
                lines.remove(i);
            } else {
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

    /** TTML time: "12.34s", "500ms", "2m", "01:23.45",
     *  "1:02:03.4", frame "00:00:10:12" (30fps), relatif
     *  "+5s" terhadap parent, atau detik polos (T7). */
    private static int ttmlMs(String v) {
        return ttmlMs(v, 0);
    }

    private static int ttmlMs(String v, int parentMs) {
        if (v == null || v.trim().isEmpty()) return 0;
        try {
            String t = v.trim();
            boolean relative = t.startsWith("+");
            if (relative) t = t.substring(1);
            double ms;
            if (t.matches("\\d+(\\.\\d+)?ms")) {
                ms = Double.parseDouble(
                        t.substring(0, t.length() - 2));
            } else if (t.matches("\\d+(\\.\\d+)?s")) {
                ms = Double.parseDouble(
                        t.substring(0, t.length() - 1)) * 1000;
            } else if (t.matches("\\d+(\\.\\d+)?m")) {
                ms = Double.parseDouble(
                        t.substring(0, t.length() - 1)) * 60000;
            } else if (t.matches("\\d+(\\.\\d+)?h")) {
                ms = Double.parseDouble(
                        t.substring(0, t.length() - 1)) * 3600000;
            } else if (t.matches("\\d+(\\.\\d+)?f")) {
                ms = Double.parseDouble(
                        t.substring(0, t.length() - 1))
                        * 1000.0 / 30.0;
            } else {
                String[] parts = t.split(":");
                if (parts.length == 4) {
                    ms = (Double.parseDouble(parts[0]) * 3600
                            + Double.parseDouble(parts[1]) * 60
                            + Double.parseDouble(parts[2])
                            + Double.parseDouble(parts[3]) / 30.0)
                            * 1000;
                } else if (parts.length == 3) {
                    ms = (Double.parseDouble(parts[0]) * 3600
                            + Double.parseDouble(parts[1]) * 60
                            + Double.parseDouble(parts[2])) * 1000;
                } else if (parts.length == 2) {
                    ms = (Double.parseDouble(parts[0]) * 60
                            + Double.parseDouble(parts[1])) * 1000;
                } else if (parts.length == 1) {
                    ms = Double.parseDouble(parts[0]) * 1000;
                } else {
                    return 0;
                }
            }
            if (Double.isNaN(ms) || Double.isInfinite(ms)
                    || ms < 0 || ms > 6.0 * 3600 * 1000) {
                return 0;
            }
            long total = Math.round(ms)
                    + (relative ? parentMs : 0);
            return total > 6L * 3600 * 1000 ? 0 : (int) total;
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

    private static String cleanSpaces(String t) {
        return t == null ? "" : t.replace("\uFEFF", "")
                .replace("\u200B", "")
                .replaceAll("[\\u00A0\\u2000-\\u200A"
                        + "\\u202F\\u205F\\u3000]", " ");
    }

    public static String cleanTitle(String t) {
        if (t == null) return "";
        return TITLE_TAIL.matcher(TITLE_FEAT.matcher(
                TITLE_JUNK.matcher(cleanSpaces(t)).replaceAll(""))
                .replaceAll("")).replaceAll("").trim();
    }

    public static String cleanArtist(String a) {
        if (a == null) return "";
        if (InnerTube.isPlayCountText(a)) return "";
        return ARTIST_FEAT.matcher(
                ARTIST_TOPIC.matcher(cleanSpaces(a)).replaceAll(""))
                .replaceAll("").trim();
    }

    private static String foldSpecial(String s) {
        return s.replace("æ", "ae").replace("Æ", "ae")
                .replace("ß", "ss").replace("ẞ", "ss")
                .replace("ø", "o").replace("Ø", "o")
                .replace("đ", "d").replace("Đ", "d")
                .replace("ł", "l").replace("Ł", "l")
                .replace("þ", "th").replace("Þ", "th")
                .replace("ı", "i").replace("œ", "oe")
                .replace("Œ", "oe");
    }

    public static String normText(String s) {
        if (s == null) return "";
        // B1/B2: NFKC (fullwidth/ligatur/NBSP), tanda
        // fonemik Indic/Thai (\p{M}) dan ZWNJ dipertahankan,
        // diakritik Latin tetap dilipat.
        String n = Normalizer.normalize(
                foldSpecial(cleanSpaces(s))
                        .toLowerCase(java.util.Locale.ROOT),
                Normalizer.Form.NFKC);
        n = Normalizer.normalize(n, Normalizer.Form.NFD)
                .replaceAll("[\\u0300-\\u036f]", "")
                .replaceAll("[^\\p{L}\\p{N}\\p{M}\\p{So}"
                        + "\\u200C\\u200D]+", " ")
                .trim();
        return n.replaceAll("\\s+", " ");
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
                int end = l.startMs + 6000;
                for (int j = i + 1; j < lines.size(); j++) {
                    if (lines.get(j).startMs > l.startMs) {
                        end = lines.get(j).startMs;
                        break;
                    }
                }
                l.endMs = end;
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
                int bs = Integer.MAX_VALUE;
                int be = 0;
                for (Word bw : l.backingWords) {
                    bs = Math.min(bs, bw.startMs);
                    be = Math.max(be, bw.endMs);
                }
                if (l.backingStartMs <= 0) l.backingStartMs = bs;
                l.backingEndMs = Math.max(l.backingEndMs, be);
            }
        }
    }

    private static void fixWordListEnds(List<Word> words, int lineEnd) {
        if (words == null) return;
        // Urutan teks dipertahankan (sapuan7#4); akhir kata
        // dari kata berikutnya yang mulai sesudahnya.
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            if (w.endMs <= w.startMs) {
                int end = lineEnd;
                for (int j = i + 1; j < words.size(); j++) {
                    if (words.get(j).startMs > w.startMs) {
                        end = words.get(j).startMs;
                        break;
                    }
                }
                w.endMs = Math.max(end, w.startMs + 1);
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
        String[] tokens = line.text.trim().split("\\s+");
        List<Word> merged = tryMergeTokens(frags, tokens);
        if (merged == null) {
            List<Word> sorted = new ArrayList<>(frags);
            Collections.sort(sorted,
                    Comparator.comparingInt(w -> w.startMs));
            if (!sorted.equals(frags)) {
                merged = tryMergeTokens(sorted, tokens);
            }
        }
        if (merged != null) {
            line.words = merged;
            return;
        }
        // A2: fragmen frasa ("hello brave"+"new world") yang
        // gabungannya persis teks baris dipertahankan sebagai
        // unit frasa bertiming asli; tidak dipecah karangan.
        StringBuilder fragNorm = new StringBuilder();
        for (Word f : frags) fragNorm.append(normWord(f.text));
        if (fragNorm.toString().equals(normWord(line.text))) {
            line.words = frags;
            return;
        }
        line.words = null;
    }

    private static List<Word> tryMergeTokens(List<Word> frags,
                                             String[] tokens) {
        List<Word> merged = new ArrayList<>();
        int i = 0;
        for (String token : tokens) {
            String want = normWord(token);
            if (want.isEmpty()) continue;
            StringBuilder acc = new StringBuilder();
            Word first = null;
            int maxEnd = 0;
            while (i < frags.size() && acc.length() < want.length()) {
                Word f = frags.get(i++);
                if (first == null) first = f;
                maxEnd = Math.max(maxEnd, f.endMs);
                acc.append(normWord(f.text));
                if (acc.length() > want.length()) break;
            }
            if (first == null || !acc.toString().equals(want)) {
                return null;
            }
            merged.add(new Word(first.startMs,
                    Math.max(maxEnd, first.endMs), token));
        }
        if (i != frags.size() || merged.isEmpty()) return null;
        return merged;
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
        String n = Normalizer.normalize(
                foldSpecial(cleanSpaces(s))
                        .toLowerCase(java.util.Locale.ROOT),
                Normalizer.Form.NFKC);
        return Normalizer.normalize(n, Normalizer.Form.NFD)
                .replaceAll("[\\u0300-\\u036f]", "")
                .replaceAll("[^\\p{L}\\p{N}\\p{M}"
                        + "\\u200C\\u200D]", "");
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
            long sec = Long.parseLong(v);
            return Math.min(Math.max(0, sec), 3600) * 1000L;
        } catch (Exception ignored) {}
        String[] fmts = {
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy"};
        for (String fmt : fmts) {
            try {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat(
                                fmt, java.util.Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
                f.setLenient(false);
                long wait = f.parse(v).getTime()
                        - System.currentTimeMillis();
                return Math.min(Math.max(0, wait), 3600_000L);
            } catch (Exception ignored) {}
        }
        return 0;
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
    /** Satu retry untuk request kecil (match/search
     *  lrc.red, get LyricsPlus) yang timeout/500: dulu
     *  satu hiccup langsung menggagalkan seluruh sumber
     *  (My Wish For You lrc.red+LyricsPlus gagal
     *  jaringan padahal kandidatnya ada). 429/503/403
     *  tidak di-retry (cooldown/penolakan), file besar
     *  TTML/LRC tidak lewat sini (unduhan hampir selesai
     *  di jaringan lambat tidak diulang). */
    private static HttpResult httpRetryTransient(
            String method, String url,
            Map<String, String> headers, String body) {
        HttpResult r = http(method, url, headers, body);
        if (r.status != -1 && r.status != 500) return r;
        Long dl = SOURCE_DEADLINE.get();
        if (dl != null
                && System.currentTimeMillis() + 3000 >= dl) {
            return r;
        }
        try { Thread.sleep(700); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return r;
        }
        HttpResult retry = http(method, url, headers, body);
        return retry.status == 200 || r.status != 200
                ? retry : r;
    }

    private static HttpResult http(String method, String url,
                                   Map<String, String> headers, String body) {
        Long deadline = SOURCE_DEADLINE.get();
        if (deadline != null
                && System.currentTimeMillis() > deadline) {
            HTTP_ERROR.set(true);
            diagHttp(method, url, -2);
            return new HttpResult(-2, "");
        }
        HttpResult r = httpOnce(method, url, headers, body);
        diagHttp(method, url, r.status);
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
        // 503 tidak di-retry seketika: cooldown/Retry-After
        // yang baru dicatat wajib dihormati (mega#6).
        Long dl2 = SOURCE_DEADLINE.get();
        boolean retryInBudget = dl2 == null
                || System.currentTimeMillis() + 2000 < dl2;
        if (retryInBudget && (r.status == 502 || r.status == 504
                || r.status == -2)) {
            try { Thread.sleep(500); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return r;
            }
            HttpResult retry = httpOnce(method, url, headers, body);
            diagHttp(method, url, retry.status);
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
            c.setConnectTimeout(6000);
            c.setReadTimeout(12000);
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
                    long deadline = System.currentTimeMillis()
                            + 35000;
                    Long srcDeadline = SOURCE_DEADLINE.get();
                    if (srcDeadline != null) {
                        // Body menghormati deadline sumber
                        // (+15 dtk tenggang unduhan yang
                        // sudah berjalan di jaringan lambat).
                        deadline = Math.min(deadline,
                                srcDeadline + 15000);
                    }
                    while ((n = bin.read(buf)) > 0) {
                        if (bos.size() + n > 4 * 1024 * 1024
                                || System.currentTimeMillis()
                                        > deadline) {
                            // -1 (timeout), bukan -2:
                            // http() me-retry -2 dengan
                            // mengunduh ulang dari awal --
                            // di jaringan lambat file yang
                            // hampir selesai tidak boleh
                            // diulang. Kelebihan ukuran juga
                            // tidak akan berubah di-retry.
                            return new HttpResult(-1, "");
                        }
                        bos.write(buf, 0, n);
                    }
                    java.nio.charset.Charset cs =
                            StandardCharsets.UTF_8;
                    String ctype = c.getHeaderField("Content-Type");
                    if (ctype != null) {
                        Matcher cm = Pattern.compile(
                                "(?i)charset=([A-Za-z0-9._-]+)")
                                .matcher(ctype);
                        if (cm.find()) {
                            try {
                                cs = java.nio.charset.Charset
                                        .forName(cm.group(1));
                            } catch (Exception ignored) {}
                        }
                    }
                    text = new String(bos.toByteArray(), cs);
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
