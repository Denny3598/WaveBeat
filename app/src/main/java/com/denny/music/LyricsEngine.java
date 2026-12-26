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
    static volatile boolean lastFetchIncomplete = false; // v1.8.0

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
            lastFetchIncomplete = false;
            try {
                r = fetchSync(app, song);
            } catch (Throwable ignored) {}
            // v1.8.0: jangan timpa pilihan manual yang berubah
            // di tengah fetch; jangan cache hasil tidak lengkap.
            String prefNow = NativeData.lyricSource(app, vid);
            if (r != null && !lastFetchIncomplete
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
        }
    }

    /** Blocking fetch through the provider chain. Call off-main. */
    public static Result fetchSync(Context ctx, InnerTube.Song song) {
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
        for (String src : SOURCES) {
            fs.add(IO.submit(() -> {
                Result x = fetchSourceSync(ctx, song, src);
                if (usable(x)) all.put(src, x);
            }));
        }
        Result plainFallback = null;
        for (int i = 0; i < SOURCES.length; i++) {
            boolean timedOut = false;
            try {
                fs.get(i).get(12, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                timedOut = true;
            } catch (Exception ignored) {}
            Result x = all.get(SOURCES[i]);
            if (timedOut && x == null) {
                // v1.8.0: sumber atas timeout (bukan kosong
                // terbukti) -- hasil bawah tidak boleh
                // terkunci di CACHE, buka berikut coba lagi.
                lastFetchIncomplete = true;
            }
            if (usable(x)) {
                // v1.8.0: lirik synced (kata/baris) mengalahkan
                // plain dari sumber di atasnya; plain hanya
                // bila tidak ada synced sama sekali. Urutan
                // Denny tetap di antara yang synced.
                if (x.hasLines()) return x;
                if (plainFallback == null) plainFallback = x;
            }
        }
        return plainFallback;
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
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        IO.execute(() -> {
            java.util.Map<String, Result> out =
                    new java.util.LinkedHashMap<>();
            java.util.List<java.util.concurrent.Future<?>> fs =
                    new ArrayList<>();
            for (String src : SOURCES) {
                fs.add(IO.submit(() -> {
                    Result r = fetchSourceSync(app, song, src);
                    if (usable(r)) synchronized (out) { out.put(src, r); }
                }));
            }
            for (java.util.concurrent.Future<?> f : fs) {
                try { f.get(20, java.util.concurrent.TimeUnit.SECONDS); }
                catch (Exception ignored) {}
            }
            java.util.Map<String, Result> ordered =
                    new java.util.LinkedHashMap<>();
            for (String src : SOURCES)
                if (out.containsKey(src)) ordered.put(src, out.get(src));
            MAIN.post(() -> cb.onSources(ordered));
        });
    }

    public static Result fetchSourceSync(Context ctx, InnerTube.Song song,
                                         String source) {
        String key = (song == null ? "" : song.videoId) + "|" + source;
        Result c = SOURCE_CACHE.get(key);
        if (c != null) return c;
        Result r = null;
        try {
            switch (source) {
                case "lrc.red": r = providerLrcRed(song); break;
                case "Better Lyrics": r = providerBetterLyrics(song); break;
                case "LRCLIB": r = providerLrclib(song); break;
                case "LyricsPlus": r = providerLyricsPlus(song); break;
                case "UNISON": r = providerUnison(song); break;
                default: r = providerYtm(ctx, song); break;
            }
        } catch (Exception ignored) {}
        if (usable(r)) SOURCE_CACHE.put(key, r);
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
        String nt = normText(title), na = normText(artist);
        List<String> queries = new ArrayList<>();
        queries.add(title);
        if (!artist.isEmpty() && !artist.equalsIgnoreCase(title)) {
            queries.add(artist);
        }
        if (song.album != null && !song.album.trim().isEmpty()
                && !song.album.equalsIgnoreCase(title)) {
            queries.add(cleanTitle(song.album));
        }
        JSONObject hit = null;
        for (String q : queries) {
            if (hit != null) break;
            HttpResult r = http("GET",
                    "https://lrc.red/search.json?q=" + enc(q),
                    headers("User-Agent", "MusicDenny/1.0"), null);
            if (r.status != 200) continue;
            JSONArray hits = new JSONObject(r.body).optJSONArray("hits");
            if (hits == null) continue;
            for (int i = 0; i < hits.length() && hit == null; i++) {
                JSONObject x = hits.optJSONObject(i);
                if (x == null) continue;
                if (!normText(x.optString("title")).equals(nt)) continue;
                double dur = x.optDouble("duration");
                boolean durOk = durationMatches(dur, song);
                if (durOk && artistMatches(
                        normText(x.optString("artist")), na)) {
                    hit = x;
                }
            }
        }
        if (hit == null || hit.optString("isrc").isEmpty()) return null;
        String isrc = hit.optString("isrc");
        HttpResult t = http("GET", "https://lrc.red/s/" + isrc + ".ttml",
                headers("User-Agent", "MusicDenny/1.0"), null);
        if (t.status != 200) return null;
        List<Line> lines = parseTtml(t.body);
        if (!timingSane(lines, song)) return null;
        Result res = new Result();
        res.lines = lines;
        res.source = "lrc.red";
        res.sourceUrl = "https://lrc.red/s/" + isrc;
        return res;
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

    /** Judul ketat: persis ternormalisasi, atau frasa utuh
     *  satu sisi memuat sisi lain (mis. judul lagu memuat
     *  nama artis di depan). Judul beda tidak lolos. */
    private static boolean titleMatches(String hitTitle,
                                        InnerTube.Song song) {
        String hit = normText(cleanTitle(hitTitle));
        String want = normText(cleanTitle(song.title));
        if (hit.isEmpty() || want.isEmpty()) return false;
        if (hit.equals(want)) return true;
        return (" " + hit + " ").contains(" " + want + " ")
                || (" " + want + " ").contains(" " + hit + " ");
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
        if (!t.isEmpty() && !titleMatches(t, song)) return false;
        String a = firstNonEmpty(data, "artist", "artistName",
                "artist_name", "artists");
        if (!a.isEmpty() && !artistMatches(
                normText(cleanArtist(a)),
                normText(cleanArtist(song.artist)))) return false;
        double d = data.optDouble("duration", 0);
        if (d <= 0) d = data.optDouble("durationSec", 0);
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

    private static Result providerBetterLyrics(InnerTube.Song song) throws Exception {
        // v1.6.6 (terbukti NEON/A2O): parameter album membuat
        // query tidak ter-cache -> 401 "API key required",
        // padahal s+a+d yang sama mengembalikan TTML. Album
        // tidak dikirim lagi.
        StringBuilder qs = new StringBuilder()
                .append("s=").append(enc(cleanTitle(song.title)))
                .append("&a=").append(enc(cleanArtist(song.artist)));
        if (song.durationSec > 0) qs.append("&d=").append(song.durationSec);
        HttpResult r = http("GET",
                "https://lyrics-api.boidu.dev/getLyrics?" + qs,
                headers("User-Agent", "MusicDenny/1.0"), null);
        if (r.status != 200) return null;
        JSONObject data = new JSONObject(r.body);
        if (!metadataMatches(data, song)) return null;
        String ttml = data.optString("ttml");
        if (!ttml.isEmpty()) {
            List<Line> lines = parseTtml(ttml);
            if (timingSane(lines, song)) {
                Result res = new Result();
                res.lines = lines;
                res.source = "Better Lyrics";
                res.sourceUrl = "https://github.com/boidushya/better-lyrics";
                return res;
            }
        }
        return null;
    }

    private static Result providerLyricsPlus(InnerTube.Song song) throws Exception {
        // v1.6.6: coba variasi query berurutan -- album/durasi
        // yang tidak persis bisa membuat penyedia menjawab
        // tidak ketemu padahal liriknya ada.
        // Durasi diketahui: jangan pernah query tanpa durasi,
        // itu yang bisa menarik lirik judul sama lagu lain.
        String[][] variants = song.durationSec > 0
                ? new String[][]{
                        {song.album, String.valueOf(song.durationSec)},
                        {"", String.valueOf(song.durationSec)}}
                : new String[][]{{song.album, "0"}, {"", "0"}};
        HttpResult r = null;
        for (String[] v : variants) {
            StringBuilder qs = new StringBuilder()
                    .append("title=").append(enc(cleanTitle(song.title)))
                    .append("&artist=").append(enc(cleanArtist(song.artist)));
            if (v[0] != null && !v[0].isEmpty()) {
                qs.append("&album=").append(enc(v[0]));
            }
            int dur = Integer.parseInt(v[1]);
            if (dur > 0) qs.append("&duration=").append(dur);
            r = http("GET",
                    "https://lyricsplus.binimum.org/v2/lyrics/get?" + qs,
                    headers("User-Agent", "MusicDenny/1.0"), null);
            if (r.status == 200) break;
        }
        if (r == null || r.status != 200) return null;
        JSONObject body = new JSONObject(r.body);
        if (!metadataMatches(body, song)) return null;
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
        if (!timingSane(lines, song)) return null;
        Result res = new Result();
        res.lines = lines;
        res.source = "LyricsPlus";
        res.sourceUrl = "";
        return res;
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
        JSONObject data = null;
        if (r.status == 200) {
            try { data = new JSONObject(r.body); } catch (Exception ignored) {}
        }
        if (data != null && !metadataMatches(data, song)) data = null;
        if (data == null || (data.optString("syncedLyrics").isEmpty()
                && data.optString("plainLyrics").isEmpty())) {
            String sq = "track_name=" + enc(title) + "&artist_name=" + enc(artist);
            r = http("GET", "https://lrclib.net/api/search?" + sq, h, null);
            data = null;
            if (r.status == 200) {
                try {
                    JSONArray list = new JSONArray(r.body);
                    // v1.6.6: hasil search wajib judul persis +
                    // artis cocok (fleksibel) -- sebelumnya hasil
                    // synced pertama bisa lagu lain.
                    for (int i = 0; i < list.length() && data == null; i++) {
                        JSONObject x = list.optJSONObject(i);
                        if (x != null && !x.optString("syncedLyrics").isEmpty()
                                && normText(x.optString("trackName"))
                                        .equals(normText(title))
                                && artistMatches(normText(
                                        x.optString("artistName")),
                                        normText(artist))
                                && durationMatches(
                                    x.optDouble("duration"), song)) {
                            data = x;
                        }
                    }
                    for (int i = 0; i < list.length() && data == null; i++) {
                        JSONObject x = list.optJSONObject(i);
                        if (x != null && !x.optString("plainLyrics").isEmpty()
                                && normText(x.optString("trackName"))
                                        .equals(normText(title))
                                && artistMatches(normText(
                                        x.optString("artistName")),
                                        normText(artist))
                                && durationMatches(
                                    x.optDouble("duration"), song)) {
                            data = x;
                        }
                    }
                } catch (Exception ignored) {}
            }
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
        StringBuilder qs = new StringBuilder()
                .append("song=").append(enc(cleanTitle(song.title)))
                .append("&artist=").append(enc(cleanArtist(song.artist)));
        if (song.album != null && !song.album.trim().isEmpty()) {
            qs.append("&album=").append(enc(cleanTitle(song.album)));
        }
        if (song.durationSec > 0) {
            qs.append("&duration=").append(song.durationSec);
        }
        urls.add("https://unison.betterlyrics.org/lyrics?" + qs);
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
            if ("ttml".equals(format)) {
                res.lines = parseTtml(body);
            } else if ("lrc".equals(format)
                    || body.contains("[0") || body.contains("[1")) {
                res.lines = parseLrc(body);
            }
            if (res.lines != null && !timingSane(res.lines, song)) {
                continue;
            }
            if (!res.hasLines()) {
                if (!"plain".equals(format) && res.lines != null
                        && !res.lines.isEmpty()) continue;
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

    /** YouTube Music plain lyrics: next -> Lirik tab -> browse shelf. */
    private static Result providerYtm(Context ctx, InnerTube.Song song)
            throws Exception {
        if (song.videoId == null || song.videoId.isEmpty()) return null;
        JSONObject root = innertube(ctx, "next", new JSONObject()
                .put("videoId", song.videoId).put("isAudioOnly", true));
        if (root == null) return null;
        String browseId = "";
        List<JSONObject> tabs = new ArrayList<>();
        InnerTube.findAll(root, "tabRenderer", tabs);
        for (JSONObject t : tabs) {
            String title = InnerTube.runsText(t.optJSONObject("title"))
                    .toLowerCase();
            JSONObject endpoint = t.optJSONObject("endpoint");
            JSONObject be = endpoint == null ? null
                    : endpoint.optJSONObject("browseEndpoint");
            String bid = be == null ? "" : be.optString("browseId");
            if ((title.contains("lirik") || title.contains("lyrics"))
                    && !bid.isEmpty()) {
                browseId = bid;
            }
        }
        if (browseId.isEmpty()) return null;
        JSONObject page = innertube(ctx, "browse",
                new JSONObject().put("browseId", browseId));
        if (page == null) return null;
        List<JSONObject> shelves = new ArrayList<>();
        InnerTube.findAll(page, "musicDescriptionShelfRenderer", shelves);
        if (shelves.isEmpty()) return null;
        String text = InnerTube.runsText(shelves.get(0).optJSONObject("description"));
        String footer = InnerTube.runsText(shelves.get(0).optJSONObject("footer"));
        if (text.isEmpty()) return null;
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
        if (r.status != 200) return null;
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
    private static final Pattern TITLE_TAIL = Pattern.compile(
            "\\s*-\\s*(official|video|audio).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARTIST_TOPIC = Pattern.compile(
            "\\s*-\\s*Topic$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ARTIST_FEAT = Pattern.compile(
            "\\s*\\(feat\\.[^)]*\\)", Pattern.CASE_INSENSITIVE);

    public static String cleanTitle(String t) {
        if (t == null) return "";
        return TITLE_TAIL.matcher(TITLE_JUNK.matcher(t).replaceAll(""))
                .replaceAll("").trim();
    }

    public static String cleanArtist(String a) {
        if (a == null) return "";
        return ARTIST_FEAT.matcher(ARTIST_TOPIC.matcher(a).replaceAll(""))
                .replaceAll("").trim();
    }

    public static String normText(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s.toLowerCase(), Normalizer.Form.NFD)
                .replaceAll("[\\u0300-\\u036f]", "")
                .replaceAll("[^a-z0-9]+", " ").trim();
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

    /** HttpURLConnection with fail-fast timeouts (JS bridge waited 45s). */
    private static HttpResult http(String method, String url,
                                   Map<String, String> headers, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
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
            return new HttpResult(status, sb.toString());
        } catch (Exception e) {
            return new HttpResult(-1, "");
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
