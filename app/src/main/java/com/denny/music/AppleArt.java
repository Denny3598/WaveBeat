package com.denny.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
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

    public static void motionUrl(Context ctx, String album, String artist,
                                 String title, Callback cb) {
        final String key = "motion:" + norm(album) + "|" + norm(artist)
                + "|" + norm(title);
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
                    url = fetchMotion(album, artist, title);
                    p.edit().putString(key, url)
                            .putLong(key + ":at", System.currentTimeMillis())
                            .apply();
                }
            } catch (Throwable ignored) {}
            deliver(cb, url);
        });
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
                if (ev == null) return "";
                for (String k : new String[]{"motionDetailSquare",
                        "motionSquareVideo1x1", "motionDetailTall",
                        "motionTallVideo3x4"}) {
                    JSONObject v = ev.optJSONObject(k);
                    if (v != null) {
                        String video = v.optString("video");
                        if (video.startsWith("https://")) return video;
                    }
                }
                return "";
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
                if (norm(r.optString("collectionName")).equals(norm(album))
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
