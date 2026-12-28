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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.7.1 (Denny): Apple Music motion album artwork + artist logo,
 * the BitChord route. Display layer only; playback untouched.
 * Every failure falls back to the still cover / text name.
 *
 * Motion hardening (belum uji HP, bukan klaim final): identity stays
 * strict (artist must match, title/track must match), but matching is
 * no longer single-shot. Many collection candidates are collected from
 * several iTunes queries/countries, scored, and each is tried for
 * editorialVideo (every key, square first). Negative caching is split
 * by cause: only a successful catalog answer without editorialVideo
 * for every tried candidate is "definitively no motion" (days);
 * search no-match is a day; network/token/download failures retry in
 * minutes instead of being buried for 24h. Player and album page
 * share one canonical key: album|first-artist (title only when the
 * album is unknown), so a motion file found on one surface is reused
 * on the other.
 */
public final class AppleArt {

    public interface Callback { void onUrl(String url); }

    private static final ExecutorService IO = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "apple-art");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long NEG_MS = 7L * 24 * 3600 * 1000; // artist logo
    private static final long NEG_DEFINITIVE_MS = 3L * 24 * 3600 * 1000;
    private static final long NEG_NO_MATCH_MS = 24L * 3600 * 1000;
    private static final long NEG_TRANSIENT_MS = 30L * 60 * 1000;
    private static final long MIN_MOTION_BYTES = 32768;
    private static final long MAX_MOTION_BYTES = 18L * 1024 * 1024;
    private static final int MAX_EDITORIAL_TRIES = 6;

    // fetchMotion outcomes, mapped to negative-cache durations above.
    private static final int ST_FOUND = 0;
    private static final int ST_DEFINITIVE = 1; // catalog OK, no editorial
    private static final int ST_NO_MATCH = 2;   // search OK, no candidate
    private static final int ST_SHORT = 3;      // candidates left untried
    private static final int ST_TRANSIENT = 4;  // network/token/rate limit

    private static String token = "";
    private static long tokenUntil = 0;
    private static long tokenFailAt = 0;

    /** In-flight motion lookups by canonical key, callbacks joined. */
    private static final Map<String, List<Callback>> INFLIGHT =
            new HashMap<>();

    private AppleArt() {}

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
            "\\s+(?:-\\s+)?(?:feat\\.?|ft\\.?|featuring)\\s+.+$";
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
        String n = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        // Recompose so Hangul jamo become syllables again.
        return Normalizer.normalize(n, Normalizer.Form.NFC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\"'’‘`]", "");
    }

    /** Remove bracketed feat/edition segments, keep the rest verbatim. */
    private static String stripBrackets(String s) {
        Matcher m = BRACKET.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String seg = m.group();
            String inner = seg.substring(1, seg.length() - 1)
                    .toLowerCase(Locale.ROOT);
            boolean strip = BRACKET_VERSION.matcher(inner).find()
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
        return s.replace("&", " and ")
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
    private static int artistScore(String apple, String ours) {
        String a = canonArtist(apple), b = canonArtist(ours);
        if (a.isEmpty() || b.isEmpty()) return -1;
        if ("various artists".equals(a) || "various".equals(a)
                || "various artists".equals(b) || "various".equals(b)) {
            return 10;
        }
        if (a.equals(b)) return 100;
        Set<String> ta = new HashSet<>(Arrays.asList(a.split(" ")));
        Set<String> tb = new HashSet<>(Arrays.asList(b.split(" ")));
        ta.remove("and");
        tb.remove("and");
        if (ta.size() >= 2 && ta.equals(tb)) return 90;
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
        return -1;
    }

    // ---- HTTP --------------------------------------------------------------

    private static final class Http {
        final int code; // 0 = network failure / timeout
        final String body;
        Http(int code, String body) { this.code = code; this.body = body; }
    }

    private static Http getHttp(String url, String bearer, int maxBytes) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
            if (bearer != null && !bearer.isEmpty()) {
                c.setRequestProperty("Authorization", "Bearer " + bearer);
                c.setRequestProperty("Origin", "https://music.apple.com");
            }
            int code = c.getResponseCode();
            if (code != 200) return new Http(code, "");
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > maxBytes) break;
            }
            in.close();
            return new Http(code, out.toString("UTF-8"));
        } catch (Throwable t) {
            return new Http(0, "");
        } finally {
            if (c != null) c.disconnect();
        }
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
     * Canonical identity: album|lead-artist, with the track title
     * standing in only when no album is known. Player (album+title)
     * and album page (album only) therefore share cache file and
     * negative cache instead of missing each other's result.
     */
    public static void motionFile(Context ctx, String album,
                                  String artist, String title,
                                  Callback cb) {
        final String albumPart = album != null && !album.trim().isEmpty()
                ? canonTitle(album)
                : (title == null ? "" : canonTitle(title));
        final String artistPart =
                canonArtist(firstArtistRaw(artist == null ? "" : artist));
        if (albumPart.isEmpty() || artistPart.isEmpty()) {
            // Without a verifiable artist identity, never guess a cover.
            deliver(cb, "");
            return;
        }
        final String key = "motion3:" + albumPart + "|" + artistPart;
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
        IO.execute(() -> {
            String path = "";
            try {
                path = motionFileSync(app, key, album, artist, title);
            } catch (Throwable ignored) {}
            List<Callback> waiting;
            synchronized (INFLIGHT) {
                waiting = INFLIGHT.remove(key);
            }
            if (waiting != null) {
                for (Callback w : waiting) deliver(w, path);
            }
        });
    }

    private static String motionFileSync(Context app, String key,
                                         String album, String artist,
                                         String title) {
        File dir = new File(app.getCacheDir(), "apple_motion");
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, sha256Hex(key) + ".mp4");
        if (validMp4(out)) {
            out.setLastModified(System.currentTimeMillis()); // LRU touch
            return out.getAbsolutePath();
        }
        if (out.exists()) out.delete(); // partial/corrupt, refetch
        SharedPreferences p = prefs(app);
        long negAt = p.getLong(key + ":negAt", 0);
        long negMs = p.getLong(key + ":negMs", 0);
        if (negAt > 0 && System.currentTimeMillis() - negAt < negMs) {
            return "";
        }
        MotionResult r = fetchMotion(album, artist, title);
        if (r.status == ST_FOUND && downloadMotion(r.url, out)) {
            p.edit().remove(key + ":negAt").remove(key + ":negMs")
                    .apply();
            pruneMotion(dir);
            return out.getAbsolutePath();
        }
        long duration;
        if (r.status == ST_FOUND) {
            duration = NEG_TRANSIENT_MS; // download failed, retry soon
        } else if (r.status == ST_DEFINITIVE) {
            duration = NEG_DEFINITIVE_MS;
        } else if (r.status == ST_TRANSIENT) {
            duration = NEG_TRANSIENT_MS;
        } else {
            duration = NEG_NO_MATCH_MS;
        }
        p.edit().putLong(key + ":negAt", System.currentTimeMillis())
                .putLong(key + ":negMs", duration).apply();
        return "";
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
            if (fs == null || fs.length <= 12) return;
            Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(),
                    b.lastModified()));
            for (int i = 0; i < fs.length - 12; i++) fs[i].delete();
        } catch (Throwable ignored) {}
    }

    /** Master m3u8 -> avc1 variant -> init+segment ranges -> file. */
    private static boolean downloadMotion(String masterUrl, File out) {
        try {
            if (masterUrl.contains(".mp4")
                    && !masterUrl.contains(".m3u8")) {
                return downloadDirect(masterUrl, out);
            }
            Http mh = getHttpRetry(masterUrl, null, 512 * 1024);
            if (mh.code != 200 || !mh.body.contains("#EXTM3U")) {
                return false;
            }
            String variant;
            String playlist;
            if (mh.body.contains("#EXT-X-STREAM-INF")) {
                variant = pickVariant(mh.body, masterUrl);
                if (variant.isEmpty()) return false;
                Http ph = getHttpRetry(variant, null, 512 * 1024);
                if (ph.code != 200 || !ph.body.contains("#EXTM3U")) {
                    return false;
                }
                playlist = ph.body;
            } else {
                // The editorial URL already is the variant playlist.
                variant = masterUrl;
                playlist = mh.body;
            }
            List<String[]> parts = new ArrayList<>();
            Map<String, Long> nextOffset = new HashMap<>();
            String pendingRange = "";
            for (String raw : playlist.split("\\n")) {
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
            if (parts.isEmpty()) return false;
            File tmp = new File(out.getAbsolutePath() + ".tmp");
            long total = 0;
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                for (String[] part : parts) {
                    byte[] data = getRange(part[0], part[1]);
                    if (data.length == 0) {
                        try { Thread.sleep(300); }
                        catch (Throwable ignored) {}
                        data = getRange(part[0], part[1]);
                    }
                    if (data.length == 0) { tmp.delete(); return false; }
                    fos.write(data);
                    total += data.length;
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

    /** avc1 only (HEVC not on every phone), width near 720. */
    private static String pickVariant(String master, String base) {
        String best = "";
        int bestScore = Integer.MAX_VALUE;
        String[] lines = master.split("\\n");
        for (int i = 0; i < lines.length - 1; i++) {
            String line = lines[i].trim();
            if (!line.startsWith("#EXT-X-STREAM-INF:")) continue;
            if (!line.contains("avc1")) continue;
            String uri = lines[i + 1].trim();
            if (uri.isEmpty() || uri.startsWith("#")) continue;
            int width = 0;
            Matcher m = Pattern.compile("RESOLUTION=(\\d+)x").matcher(line);
            if (m.find()) width = Integer.parseInt(m.group(1));
            int score = Math.abs(width - 720);
            if (width > 0 && width < 486) score += 400;
            if (width > 720) score += width - 720; // prefer <=720 file
            if (score < bestScore) {
                bestScore = score;
                best = resolve(base, uri);
            }
        }
        return best;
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
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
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
        final String url;
        MotionResult(int status, String url) {
            this.status = status;
            this.url = url;
        }
    }

    private static final class SearchState {
        /** collectionId -> best identity score, first-seen order kept. */
        final LinkedHashMap<Long, Integer> cands = new LinkedHashMap<>();
        int failCount = 0;

        void add(long id, int score) {
            if (id <= 0) return;
            Integer old = cands.get(id);
            if (old == null || score > old) cands.put(id, score);
        }
    }

    private static boolean singleMarker(String collectionName) {
        return collectionName != null && Pattern.compile(
                "(?i)(-|\\(|\\[)\\s*(single|ep)\\b")
                .matcher(collectionName).find();
    }

    /**
     * Edition preference among identity-equal candidates: explicit
     * over cleaned, standard over deluxe/remaster/anniversary (those
     * stay as fallbacks), and single/EP editions only preferred when
     * the known album itself is a single/EP or the track title.
     */
    private static int editionBonus(String collectionName,
                                    String explicitness, String album,
                                    String title) {
        int bonus = 0;
        String c = collectionName == null ? ""
                : collectionName.toLowerCase(Locale.ROOT);
        String a = album == null ? ""
                : album.toLowerCase(Locale.ROOT);
        if ("explicit".equals(explicitness)) bonus += 2;
        else if ("cleaned".equals(explicitness)) bonus -= 1;
        if (c.contains("deluxe") && !a.contains("deluxe")) bonus -= 3;
        if (c.contains("remaster") && !a.contains("remaster")) bonus -= 2;
        if (c.contains("anniversary") && !a.contains("anniversary")) {
            bonus -= 2;
        }
        boolean wantSingle = album == null || album.trim().isEmpty()
                || singleMarker(album)
                || (title != null && !title.trim().isEmpty()
                        && canonTitle(album).equals(canonTitle(title)));
        if (singleMarker(collectionName)) bonus += wantSingle ? 4 : -4;
        return bonus;
    }

    private static JSONArray itunesSearch(String term, String entity,
                                          String country,
                                          SearchState st) {
        Http h = getHttpRetry("https://itunes.apple.com/search?term="
                + enc(term) + "&entity=" + entity
                + "&limit=25&country=" + country, null, 512 * 1024);
        if (h.code != 200) {
            st.failCount++;
            return null;
        }
        try {
            JSONArray rs = new JSONObject(h.body).optJSONArray("results");
            if (rs == null) st.failCount++;
            return rs;
        } catch (Throwable t) {
            st.failCount++;
            return null;
        }
    }

    private static void searchAlbums(String term, String country,
                                     String album, String artist,
                                     String title, SearchState st) {
        JSONArray rs = itunesSearch(term, "album", country, st);
        if (rs == null) return;
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r == null) continue;
            int ts = titleScore(r.optString("collectionName"), album);
            int as = artistScore(r.optString("artistName"), artist);
            if (ts < 60 || as < 0) continue;
            if (as <= 50 && ts < 90) continue; // weak artist, exact title
            st.add(r.optLong("collectionId"), ts * 2 + as + editionBonus(
                    r.optString("collectionName"),
                    r.optString("collectionExplicitness"), album, title));
        }
    }

    private static void searchSongs(String term, String country,
                                    String album, String artist,
                                    String title, SearchState st) {
        JSONArray rs = itunesSearch(term, "song", country, st);
        if (rs == null) return;
        boolean albumKnown = album != null && !album.trim().isEmpty();
        for (int i = 0; i < rs.length(); i++) {
            JSONObject r = rs.optJSONObject(i);
            if (r == null) continue;
            int track = titleScore(r.optString("trackName"), title);
            int as = artistScore(r.optString("artistName"), artist);
            if (track < 60 || as < 0) continue;
            if (as <= 50 && track < 90) continue;
            String coll = r.optString("collectionName");
            int collPart;
            if (albumKnown) {
                // Song route must land on the known album (or its
                // single/EP edition), never a compilation cover.
                int cs = titleScore(coll, album);
                if (cs < 60) continue;
                collPart = cs;
            } else {
                // Unknown album: the single/EP named after the track
                // is the identity to prefer; the containing album is
                // only a later fallback.
                collPart = canonTitle(coll).equals(canonTitle(title))
                        ? 40 : 0;
            }
            st.add(r.optLong("collectionId"), track * 2 + as + collPart
                    + editionBonus(coll,
                            r.optString("collectionExplicitness"),
                            album, title));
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
     * Collect scored collection candidates, then try each for
     * editorialVideo. Query plan (bounded, fallbacks only while no
     * candidate has matched and searches are not failing wholesale):
     * album queries x ID/US, then GB + album-alone + raw album, then
     * the song route; with no album, song queries x ID/US, then GB +
     * title-alone. limit=25 (was 10, ID only): the matching edition
     * was often ranked below the cut or absent from the ID store.
     */
    private static MotionResult fetchMotion(String album, String artist,
                                            String title) {
        SearchState st = new SearchState();
        boolean albumKnown = album != null && !album.trim().isEmpty();
        boolean titleKnown = title != null && !title.trim().isEmpty();
        String artistFull = artistQueryTerm(artist);
        String artistFirst = firstArtistRaw(artist);

        if (albumKnown) {
            String cleanAlbum = cleanTerm(album);
            List<String> terms = dedupeTerms(
                    cleanAlbum + " " + artistFull,
                    cleanAlbum + " " + artistFirst);
            for (String term : terms) {
                searchAlbums(term, "ID", album, artist, title, st);
                searchAlbums(term, "US", album, artist, title, st);
            }
            if (st.cands.isEmpty() && st.failCount < 3) {
                searchAlbums(terms.get(0), "GB", album, artist, title, st);
                if (st.cands.isEmpty()) {
                    for (String country : new String[]{"ID", "US", "GB"}) {
                        searchAlbums(cleanAlbum, country, album, artist,
                                title, st);
                    }
                }
                if (st.cands.isEmpty() && !cleanAlbum.equals(album.trim())) {
                    String raw = album.trim() + " " + artistFirst;
                    searchAlbums(raw, "ID", album, artist, title, st);
                    searchAlbums(raw, "US", album, artist, title, st);
                }
            }
            if (st.cands.isEmpty() && titleKnown && st.failCount < 3) {
                String term = cleanTerm(title) + " " + artistFull;
                for (String country : new String[]{"ID", "US", "GB"}) {
                    searchSongs(term, country, album, artist, title, st);
                }
            }
        } else if (titleKnown) {
            String cleanTitle = cleanTerm(title);
            List<String> terms = dedupeTerms(
                    cleanTitle + " " + artistFull,
                    cleanTitle + " " + artistFirst);
            for (String term : terms) {
                searchSongs(term, "ID", album, artist, title, st);
                searchSongs(term, "US", album, artist, title, st);
            }
            if (st.cands.isEmpty() && st.failCount < 3) {
                searchSongs(terms.get(0), "GB", album, artist, title, st);
                if (st.cands.isEmpty()) {
                    searchSongs(cleanTitle, "ID", album, artist, title, st);
                    searchSongs(cleanTitle, "US", album, artist, title, st);
                }
            }
        }

        if (st.cands.isEmpty()) {
            return new MotionResult(
                    st.failCount > 0 ? ST_TRANSIENT : ST_NO_MATCH, "");
        }

        List<Map.Entry<Long, Integer>> ordered =
                new ArrayList<>(st.cands.entrySet());
        // Stable sort: equal scores keep first-seen (query) order.
        Collections.sort(ordered,
                (x, y) -> Integer.compare(y.getValue(), x.getValue()));
        boolean untried = ordered.size() > MAX_EDITORIAL_TRIES;
        if (untried) {
            ordered = ordered.subList(0, MAX_EDITORIAL_TRIES);
        }

        String tok = appleToken(false);
        if (tok.isEmpty()) return new MotionResult(ST_TRANSIENT, "");

        boolean transientFail = st.failCount > 0;
        boolean tokenRefreshed = false;
        int catalogFails = 0;
        for (Map.Entry<Long, Integer> cand : ordered) {
            boolean successData = false;
            boolean notFound = false;
            // US first (fullest editorial catalog), then ID; GB only
            // when neither storefront knows the collection at all.
            String[] stores = {"us", "id", "gb"};
            for (int s = 0; s < stores.length; s++) {
                if (s == 2 && successData) break;
                String url = "https://amp-api.music.apple.com/v1/catalog/"
                        + stores[s] + "/albums/" + cand.getKey()
                        + "?extend=editorialVideo";
                Http h = getHttpRetry(url, tok, 512 * 1024);
                if ((h.code == 401 || h.code == 403) && !tokenRefreshed) {
                    // Cached web token expired/revoked: scrape a fresh
                    // one and retry this request once, instead of
                    // negative-caching every album for a day.
                    tokenRefreshed = true;
                    tok = appleToken(true);
                    if (tok.isEmpty()) {
                        return new MotionResult(ST_TRANSIENT, "");
                    }
                    h = getHttpRetry(url, tok, 512 * 1024);
                }
                if (h.code == 429) {
                    return new MotionResult(ST_TRANSIENT, "");
                }
                if (h.code == 200) {
                    try {
                        JSONArray data = new JSONObject(h.body)
                                .optJSONArray("data");
                        if (data == null || data.length() == 0) {
                            notFound = true;
                            continue;
                        }
                        successData = true;
                        JSONObject attrs = data.optJSONObject(0)
                                .optJSONObject("attributes");
                        String video = editorialUrl(attrs);
                        if (!video.isEmpty()) {
                            return new MotionResult(ST_FOUND, video);
                        }
                    } catch (Throwable t) {
                        transientFail = true;
                        if (++catalogFails >= 2) {
                            return new MotionResult(ST_TRANSIENT, "");
                        }
                    }
                } else if (h.code == 404) {
                    notFound = true;
                } else {
                    transientFail = true;
                    if (++catalogFails >= 2) {
                        return new MotionResult(ST_TRANSIENT, "");
                    }
                }
            }
            if (!successData && !notFound) transientFail = true;
        }

        if (transientFail) return new MotionResult(ST_TRANSIENT, "");
        if (untried) return new MotionResult(ST_SHORT, "");
        // Every candidate was answered by the catalog (or is absent
        // from us/id/gb) and none carries editorialVideo: this is
        // the only outcome cached for days.
        return new MotionResult(ST_DEFINITIVE, "");
    }

    /**
     * Every editorialVideo key is considered, square artwork first
     * (known square keys, then any key naming square), tall and any
     * other motion key only as fallback. The old fixed 4-key list
     * missed releases whose square video sits under a newer key.
     */
    private static String editorialUrl(JSONObject attrs) {
        if (attrs == null) return "";
        JSONObject ev = attrs.optJSONObject("editorialVideo");
        if (ev == null) return "";
        List<String> keys = new ArrayList<>();
        Iterator<String> it = ev.keys();
        while (it.hasNext()) keys.add(it.next());
        Collections.sort(keys, (x, y) -> {
            int rx = editorialKeyRank(x), ry = editorialKeyRank(y);
            return rx != ry ? Integer.compare(rx, ry) : x.compareTo(y);
        });
        for (String k : keys) {
            String video = videoUrl(ev.opt(k));
            if (video.startsWith("https://")) return video;
        }
        return "";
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
     */
    private static synchronized String appleToken(boolean forceRefresh) {
        long now = System.currentTimeMillis();
        if (!forceRefresh && !token.isEmpty() && now < tokenUntil) {
            return token;
        }
        if (forceRefresh) {
            token = "";
            tokenUntil = 0;
        } else if (now - tokenFailAt < 10L * 60 * 1000
                && tokenFailAt > 0) {
            return "";
        }
        Pattern jwt = Pattern.compile(
                "eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
        String html = get("https://music.apple.com/us/browse", null,
                2 * 1024 * 1024);
        // Only the JS bundle route is proven; a JWT embedded in the
        // HTML itself may belong to another service.
        LinkedHashSet<String> assets = new LinkedHashSet<>();
        for (String attrName : new String[]{"src", "href"}) {
            Matcher sm = Pattern.compile(
                    attrName + "=\"(/assets/[^\"]+\\.js)\"").matcher(html);
            while (sm.find()) assets.add(sm.group(1));
        }
        int tried = 0;
        for (String asset : assets) {
            if (++tried > 8) break;
            String js = get("https://music.apple.com" + asset, null,
                    8 * 1024 * 1024);
            Matcher tm = jwt.matcher(js);
            while (tm.find()) {
                if (acceptToken(tm.group())) return token;
            }
        }
        tokenFailAt = System.currentTimeMillis();
        return "";
    }

    /** Store a scraped JWT only if it looks like a real bearer token. */
    private static boolean acceptToken(String candidate) {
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
            if (exp > 0) until = exp * 1000L - 5L * 60 * 1000;
        } catch (Throwable ignored) {}
        if (until <= System.currentTimeMillis()) return false;
        token = candidate;
        tokenUntil = until;
        tokenFailAt = 0;
        return true;
    }

    // ---- artist logo ------------------------------------------------------

    public static void artistLogo(Context ctx, String name,
                                  List<String> knownTitles, Callback cb) {
        final String key = "logo:" + norm(name);
        IO.execute(() -> {
            String url = "";
            try {
                SharedPreferences p = prefs(ctx);
                String cached = p.getString(key, null);
                if (cached != null) {
                    if (!cached.isEmpty()) url = cached;
                    else if (System.currentTimeMillis()
                            - p.getLong(key + ":at", 0) < NEG_MS) {
                        deliver(cb, "");
                        return;
                    }
                }
                if (url.isEmpty()) {
                    url = fetchLogo(name, knownTitles);
                    p.edit().putString(key, url)
                            .putLong(key + ":at", System.currentTimeMillis())
                            .apply();
                }
            } catch (Throwable ignored) {}
            deliver(cb, url);
        });
    }

    private static String fetchLogo(String name, List<String> knownTitles) {
        String body = get("https://itunes.apple.com/search?term="
                + enc(name) + "&entity=musicArtist&limit=5", null,
                256 * 1024);
        try {
            JSONArray rs = new JSONObject(body).optJSONArray("results");
            if (rs == null) return "";
            for (int i = 0; i < rs.length(); i++) {
                JSONObject r = rs.optJSONObject(i);
                if (r == null) continue;
                if (!norm(r.optString("artistName")).equals(norm(name))) {
                    continue;
                }
                long artistId = r.optLong("artistId");
                String link = r.optString("artistLinkUrl");
                if (link.isEmpty()) continue;
                if (knownTitles != null && !knownTitles.isEmpty()
                        && !sharesTitles(artistId, knownTitles)) {
                    continue;
                }
                String html = get(link, null, 4 * 1024 * 1024);
                Matcher m = Pattern.compile(
                        "\"artistLogo\":\\{\"dictionary\":\\{[^}]*\"url\":\"([^\"]+)\"")
                        .matcher(html);
                if (m.find()) {
                    return m.group(1).replace("\\/", "/")
                            .replace("{w}x{h}{c}.{f}", "1000x256bb.png");
                }
                return "";
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static boolean sharesTitles(long artistId,
                                        List<String> knownTitles) {
        String body = get("https://itunes.apple.com/lookup?id=" + artistId
                + "&entity=song&limit=50", null, 512 * 1024);
        try {
            JSONArray rs = new JSONObject(body).optJSONArray("results");
            if (rs == null) return false;
            Set<String> apple = new HashSet<>();
            for (int i = 0; i < rs.length(); i++) {
                JSONObject r = rs.optJSONObject(i);
                if (r != null) apple.add(norm(r.optString("trackName")));
                if (r != null) apple.add(norm(r.optString("collectionName")));
            }
            for (String t : knownTitles) {
                if (apple.contains(norm(t))) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
