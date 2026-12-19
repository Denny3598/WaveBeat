package com.denny.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.7.1 (Denny): Apple Music motion album artwork + artist logo,
 * the BitChord route. Display layer only; playback untouched.
 * Every failure falls back to the still cover / text name.
 */
public final class AppleArt {

    public interface Callback { void onUrl(String url); }

    private static final ExecutorService IO = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "apple-art");
        t.setDaemon(true);
        return t;
    });
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long NEG_MS = 7L * 24 * 3600 * 1000;
    private static String token = "";
    private static long tokenAt = 0;

    private AppleArt() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences("apple_art", Context.MODE_PRIVATE);
    }

    static String norm(String s) {
        if (s == null) return "";
        s = Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        s = s.toLowerCase(Locale.ROOT)
                .replaceAll("[\"'’‘]", "")
                .replaceAll("\\s*-\\s*(single|ep)$", "")
                .replaceAll("[^a-z0-9]+", " ").trim();
        return s;
    }

    private static String get(String url, String bearer, int maxBytes) {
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
            if (c.getResponseCode() != 200) return "";
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > maxBytes) break;
            }
            in.close();
            return out.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        } finally {
            if (c != null) c.disconnect();
        }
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
     */
    public static void motionFile(Context ctx, String album,
                                  String artist, String title,
                                  Callback cb) {
        final String key = "motion2:" + norm(album) + "|" + norm(artist)
                + "|" + norm(title);
        IO.execute(() -> {
            String path = "";
            try {
                File dir = new File(ctx.getApplicationContext()
                        .getCacheDir(), "apple_motion");
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir,
                        Integer.toHexString(key.hashCode()) + ".mp4");
                if (out.length() > 100000) {
                    path = out.getAbsolutePath();
                } else {
                    SharedPreferences p = prefs(ctx);
                    long negAt = p.getLong(key + ":neg", 0);
                    if (System.currentTimeMillis() - negAt
                            < 24L * 3600 * 1000 && negAt > 0) {
                        deliver(cb, "");
                        return;
                    }
                    String m3u8 = fetchMotion(album, artist, title);
                    if (!m3u8.isEmpty() && downloadMotion(m3u8, out)) {
                        path = out.getAbsolutePath();
                        pruneMotion(dir);
                    } else {
                        p.edit().putLong(key + ":neg",
                                System.currentTimeMillis()).apply();
                    }
                }
            } catch (Throwable ignored) {}
            deliver(cb, path);
        });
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
            java.util.Arrays.sort(fs,
                    (a, b) -> Long.compare(a.lastModified(),
                            b.lastModified()));
            for (int i = 0; i < fs.length - 12; i++) fs[i].delete();
        } catch (Throwable ignored) {}
    }

    /** Master m3u8 -> avc1 variant -> init+segment ranges -> file. */
    private static boolean downloadMotion(String masterUrl, File out) {
        try {
            String master = get(masterUrl, null, 512 * 1024);
            if (!master.contains("#EXTM3U")) return false;
            String variant = pickVariant(master, masterUrl);
            if (variant.isEmpty()) return false;
            String playlist = get(variant, null, 512 * 1024);
            if (!playlist.contains("#EXTM3U")) return false;
            java.util.List<String[]> parts = new java.util.ArrayList<>();
            String pendingRange = "";
            for (String raw : playlist.split("\\n")) {
                String line = raw.trim();
                if (line.startsWith("#EXT-X-MAP:")) {
                    String uri = attr(line, "URI");
                    if (!uri.isEmpty()) {
                        parts.add(new String[]{resolve(variant, uri),
                                attr(line, "BYTERANGE")});
                    }
                } else if (line.startsWith("#EXT-X-BYTERANGE:")) {
                    pendingRange = line.substring(17).trim();
                } else if (!line.isEmpty() && !line.startsWith("#")) {
                    parts.add(new String[]{resolve(variant, line),
                            pendingRange});
                    pendingRange = "";
                }
            }
            if (parts.isEmpty()) return false;
            File tmp = new File(out.getAbsolutePath() + ".tmp");
            long total = 0;
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                for (String[] part : parts) {
                    byte[] data = getRange(part[0], part[1]);
                    if (data.length == 0) { tmp.delete(); return false; }
                    fos.write(data);
                    total += data.length;
                    if (total > 14L * 1024 * 1024) {
                        tmp.delete();
                        return false;
                    }
                }
            }
            if (total < 100000) { tmp.delete(); return false; }
            if (out.exists()) out.delete();
            return tmp.renameTo(out);
        } catch (Throwable t) {
            return false;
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
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36");
            if (range != null && range.contains("@")) {
                String[] ab = range.split("@");
                long len = Long.parseLong(ab[0].trim());
                long off = Long.parseLong(ab[1].trim());
                c.setRequestProperty("Range",
                        "bytes=" + off + "-" + (off + len - 1));
            }
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return new byte[0];
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toByteArray();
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

    private static boolean artistMatches(String apple, String artist) {
        String a = norm(apple), b = norm(artist);
        if (a.isEmpty() || b.isEmpty()) return false;
        return a.equals(b) || a.contains(b) || b.contains(a)
                || "various artists".equals(a);
    }

    private static String fetchMotion(String album, String artist,
                                      String title) {
        long collectionId = 0;
        if (album != null && !album.trim().isEmpty()) {
            String body = get("https://itunes.apple.com/search?term="
                    + enc(album + " " + artist)
                    + "&entity=album&limit=10&country=ID", null, 512 * 1024);
            collectionId = matchAlbum(body, album, artist);
        }
        if (collectionId == 0 && title != null && !title.trim().isEmpty()) {
            String body = get("https://itunes.apple.com/search?term="
                    + enc(title + " " + artist)
                    + "&entity=song&limit=10&country=ID", null, 512 * 1024);
            try {
                JSONArray rs = new JSONObject(body).optJSONArray("results");
                if (rs != null) {
                    for (int i = 0; i < rs.length(); i++) {
                        JSONObject r = rs.optJSONObject(i);
                        if (r == null) continue;
                        if (norm(r.optString("trackName")).equals(norm(title))
                                && artistMatches(r.optString("artistName"), artist)) {
                            collectionId = r.optLong("collectionId");
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (collectionId == 0) return "";
        String tok = appleToken();
        if (tok.isEmpty()) return "";
        for (String store : new String[]{"id", "us"}) {
            String body = get("https://amp-api.music.apple.com/v1/catalog/"
                    + store + "/albums/" + collectionId
                    + "?extend=editorialVideo", tok, 512 * 1024);
            try {
                JSONArray data = new JSONObject(body).optJSONArray("data");
                if (data == null || data.length() == 0) continue;
                JSONObject ev = data.optJSONObject(0)
                        .optJSONObject("attributes")
                        .optJSONObject("editorialVideo");
                if (ev == null) continue;
                for (String k : new String[]{"motionDetailSquare",
                        "motionSquareVideo1x1", "motionDetailTall",
                        "motionTallVideo3x4"}) {
                    JSONObject v = ev.optJSONObject(k);
                    if (v != null) {
                        String video = v.optString("video");
                        if (video.startsWith("https://")) return video;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return "";
    }

    private static long matchAlbum(String body, String album, String artist) {
        try {
            JSONArray rs = new JSONObject(body).optJSONArray("results");
            if (rs == null) return 0;
            for (int i = 0; i < rs.length(); i++) {
                JSONObject r = rs.optJSONObject(i);
                if (r == null) continue;
                String cn = norm(r.optString("collectionName"));
                String an = norm(album);
                // v1.7.2: YT "Feel My Rhythm" vs Apple "The ReVe
                // Festival 2022 - Feel My Rhythm" - containment with
                // strict artist, never title alone.
                boolean titleOk = cn.equals(an)
                        || (an.length() >= 4 && cn.endsWith(" " + an))
                        || (cn.length() >= 4 && an.endsWith(" " + cn));
                if (titleOk
                        && artistMatches(r.optString("artistName"), artist)) {
                    return r.optLong("collectionId");
                }
            }
        } catch (Throwable ignored) {}
        return 0;
    }

    /** Anonymous web-player token scraped from music.apple.com bundle. */
    private static synchronized String appleToken() {
        if (!token.isEmpty()
                && System.currentTimeMillis() - tokenAt < 12L * 3600 * 1000) {
            return token;
        }
        String html = get("https://music.apple.com/us/browse", null,
                2 * 1024 * 1024);
        Matcher sm = Pattern.compile("src=\"(/assets/[^\"]+\\.js)\"")
                .matcher(html);
        while (sm.find()) {
            String js = get("https://music.apple.com" + sm.group(1), null,
                    8 * 1024 * 1024);
            Matcher tm = Pattern.compile(
                    "eyJ[A-Za-z0-9_-]+\\.eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
                    .matcher(js);
            if (tm.find()) {
                token = tm.group();
                tokenAt = System.currentTimeMillis();
                return token;
            }
        }
        return "";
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
            java.util.Set<String> apple = new java.util.HashSet<>();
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
