package com.denny.music;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Minimal InnerTube (YouTube Music, no login) + generic HTTP helper. */
public class InnerTube {

    /** Session cookie when signed in ("" when signed out). Set by the app. */
    public static volatile String authCookie = "";

    /** Application context for auth headers (set by MusicApp). */
    public static volatile android.content.Context appContext;

    /**
     * POST a WEB_REMIX InnerTube call (browse/search/next/playlist-edit)
     * exactly like the old JS innertube(): client context merged in,
     * sign-in headers when available. Returns parsed JSON or null.
     * Blocking; call off-main. Never throws.
     */
    public static JSONObject postYtm(String endpoint, JSONObject payload) {
        try {
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20250101.01.00", "hl", "id", "gl", "ID",
                    "utcOffsetMinutes", 420);
            JSONObject body = new JSONObject();
            body.put("context", obj("client", client));
            if (payload != null) {
                Iterator<String> it = payload.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if ("context".equals(k)) continue;
                    body.put(k, payload.get(k));
                }
                // Caller may inject visitorData via payload.__visitorData.
                String vd = payload.optString("__visitorData");
                if (!vd.isEmpty()) client.put("visitorData", vd);
                body.remove("__visitorData");
            }
            JSONObject headers = obj(
                    "Content-Type", "application/json",
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/141.0.0.0 Safari/537.36",
                    "Origin", "https://music.youtube.com",
                    "Referer", "https://music.youtube.com/",
                    "X-Origin", "https://music.youtube.com",
                    "X-YouTube-Client-Name", "67",
                    "X-YouTube-Client-Version", "1.20250101.01.00",
                    "Accept-Language", "id-ID,id;q=0.9,en;q=0.8");
            try {
                if (appContext != null) {
                    JSONObject auth = new JSONObject(
                            Auth.authHeadersJson(appContext));
                    Iterator<String> it = auth.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        headers.put(k, auth.get(k));
                    }
                } else if (authCookie != null && !authCookie.isEmpty()) {
                    headers.put("Cookie", authCookie);
                    String auth = sapisidHashAuth();
                    if (!auth.isEmpty()) {
                        headers.put("Authorization", auth);
                        headers.put("X-Goog-AuthUser", "0");
                    }
                }
            } catch (Throwable ignored) {}
            HttpResult r = http("POST",
                    "https://music.youtube.com/youtubei/v1/" + endpoint
                            + "?prettyPrint=false",
                    headers, body.toString(), 5000, 12000);
            if (r.status != 200) return null;
            return new JSONObject(r.body);
        } catch (Throwable t) {
            return null;
        }
    }

    public static class HttpResult {
        public int status;
        public String body;
        HttpResult(int s, String b) { status = s; body = b; }
    }

    public static HttpResult http(String method, String url, JSONObject headers, String body) {
        return http(method, url, headers, body, 15000, 30000);
    }

    /** Same as http() but with caller-chosen fail-fast timeouts. */
    public static HttpResult http(String method, String url, JSONObject headers,
                                  String body, int connectMs, int readMs) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setInstanceFollowRedirects(true);
            if (headers != null) {
                Iterator<String> it = headers.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    c.setRequestProperty(k, headers.optString(k));
                }
            }
            if (body != null && !"GET".equals(method)) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Length", String.valueOf(bytes.length));
                try (OutputStream os = c.getOutputStream()) { os.write(bytes); }
            }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192];
                    int n;
                    while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
                }
            }
            return new HttpResult(status, sb.toString());
        } catch (Exception e) {
            return new HttpResult(-1, e.toString());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    // ---- stream URL resolution -------------------------------------------------
    // Player clients tried in order until one returns a direct audio URL.
    // (Verified live from the build VM; see project notes.)
    private static class Client {
        String name, version, ua, clientId;
        JSONObject extra;
        Client(String n, String v, String ua, String id, JSONObject extra) {
            name = n; version = v; this.ua = ua; clientId = id; this.extra = extra;
        }
    }

    private static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (Exception ignored) {}
        return o;
    }

    private static List<Client> clients() {
        List<Client> list = new ArrayList<>();
        list.add(new Client("IOS", "20.10.4",
                "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "5",
                obj("deviceMake", "Apple", "deviceModel", "iPhone16,2",
                    "osName", "iPhone", "osVersion", "18.3.2.22D82")));
        list.add(new Client("ANDROID", "20.10.38",
                "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                "3",
                obj("osName", "Android", "osVersion", "14", "androidSdkVersion", 34)));
        list.add(new Client("ANDROID_VR", "1.65.10",
                "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                "28",
                obj("deviceMake", "Oculus", "deviceModel", "Quest 3",
                    "osName", "Android", "osVersion", "12L", "androidSdkVersion", 32)));
        list.add(new Client("ANDROID_MUSIC", "7.27.52",
                "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 14) gzip",
                "21",
                obj("osName", "Android", "osVersion", "14", "androidSdkVersion", 34)));
        list.add(new Client("IOS_MUSIC", "7.27.52",
                "com.google.ios.youtubemusic/7.27.52 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "26",
                obj("deviceMake", "Apple", "deviceModel", "iPhone16,2",
                    "osName", "iPhone", "osVersion", "18.3.2.22D82")));
        list.add(new Client("TVHTML5_SIMPLY_EMBEDDED_PLAYER", "2.0",
                "Mozilla/5.0 (PlayStation; PlayStation 4/12.00) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.4 Safari/605.1.15",
                "85",
                obj()));
        return list;
    }

    public static class Stream {
        public String url;
        public String mime;
        public long expiresAtMs;
        public int itag;
        public String clientName = "";
        public String userAgent = "";
        public long contentLength = -1;
    }

    private static volatile String visitorData = "";
    private static volatile long visitorDataAtMs = 0;
    private static final Object visitorDataLock = new Object();

    /** Cached visitorData without any network call ("" if none yet). */
    private static String cachedVisitorData() {
        return System.currentTimeMillis() - visitorDataAtMs < 6 * 3600 * 1000L
                ? visitorData : "";
    }

    /**
     * Fresh visitorData from a WEB_REMIX browse; unlocks ANDROID_VR.
     * v1.0.8: only fetched on the slow fallback wave, never before the
     * first player call (it cost a whole extra sequential round trip,
     * ~0.7s measured from the build VM, before every song).
     * force=true bypasses the 6h cache (but not more than once a minute)
     * for the case where the cached value itself is what gets refused.
     */
    private static String fetchVisitorData(boolean force) {
        synchronized (visitorDataLock) {
            long age = System.currentTimeMillis() - visitorDataAtMs;
            if (!visitorData.isEmpty() && age < 6 * 3600 * 1000L
                    && (!force || age < 60 * 1000L)) {
                return visitorData;
            }
            return fetchVisitorDataLocked();
        }
    }

    private static String fetchVisitorDataLocked() {
        try {
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20241202.01.00", "hl", "id", "gl", "ID",
                    "utcOffsetMinutes", 420);
            JSONObject payload = obj("context", obj("client", client),
                    "browseId", "FEmusic_home");
            JSONObject headers = obj("Content-Type", "application/json",
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/131.0.0.0 Safari/537.36",
                    "Origin", "https://music.youtube.com",
                    "Referer", "https://music.youtube.com/");
            HttpResult r = http("POST",
                    "https://music.youtube.com/youtubei/v1/browse?prettyPrint=false",
                    headers, payload.toString(), 4000, 6000);
            if (r.status == 200) {
                JSONObject rc = new JSONObject(r.body)
                        .optJSONObject("responseContext");
                if (rc != null) {
                    visitorData = rc.optString("visitorData");
                    if (!visitorData.isEmpty()) {
                        visitorDataAtMs = System.currentTimeMillis();
                    }
                }
            }
        } catch (Exception ignored) {}
        return visitorData;
    }

    /** SAPISIDHASH Authorization for the cookie session, or "" if none. */
    private static String sapisidHashAuth() {
        try {
            if (authCookie == null || authCookie.isEmpty()) return "";
            String sapisid = "", secure3p = "", secure1p = "";
            for (String part : authCookie.split(";")) {
                String t = part.trim();
                int eq = t.indexOf('=');
                if (eq <= 0) continue;
                String name = t.substring(0, eq).trim();
                String value = t.substring(eq + 1).trim();
                if (value.isEmpty()) continue;
                if (name.equals("SAPISID")) sapisid = value;
                else if (name.equals("__Secure-3PAPISID")) secure3p = value;
                else if (name.equals("__Secure-1PAPISID")) secure1p = value;
            }
            String sid = !sapisid.isEmpty() ? sapisid
                    : !secure3p.isEmpty() ? secure3p : secure1p;
            if (sid.isEmpty()) return "";
            long ts = System.currentTimeMillis() / 1000;
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest((ts + " " + sid + " https://www.youtube.com")
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format("%02x", b));
            return "SAPISIDHASH " + ts + "_" + hex;
        } catch (Exception e) { return ""; }
    }

    private static int formatScore(JSONObject f) {
        String mime = f.optString("mimeType");
        int itag = f.optInt("itag");
        int score = f.optInt("bitrate") / 1000;
        if (itag == 140) score += 100000;            // m4a 128k: most compatible
        else if (mime.startsWith("audio/") && mime.contains("mp4a")) score += 50000;
        else if (itag == 251) score += 10000;        // opus fallback
        else if (mime.startsWith("audio/")) score += 5000;
        // muxed (video+audio) formats score lowest: last resort only
        return score;
    }

    // ---- fast parallel stream resolution (v1.0.8) -----------------------------
    // Denny's Prince Ali spun at 0:00 for a long time. The old chain was
    // fully sequential and, even on success, waited for TWO clients plus a
    // visitorData browse before playing: browse (~0.7s) + IOS (~0.6s) +
    // ANDROID (~0.8s) measured from the build VM, worse on the phone, and
    // that is before MediaPlayer even starts preparing. Now the fastest
    // clients race in parallel, playback starts from the first success
    // (plus a short grace window to collect fallback candidates from the
    // others), and every call fails fast instead of hanging up to 30s.
    //
    // Wave 1 (raced): IOS, ANDROID, ANDROID_VR, ANDROID_MUSIC. From the VM
    // all but ANDROID_MUSIC answer OK unauthenticated (ANDROID_MUSIC says
    // LOGIN_REQUIRED signed-out, but with Denny's cookie it is a real
    // candidate, and racing it costs nothing when it refuses fast).
    // Wave 2 (only if wave 1 produced nothing): IOS_MUSIC, TV embedded,
    // and ANDROID_VR again with a freshly fetched visitorData.
    private static final int PLAYER_CONNECT_MS = 3000;
    private static final int PLAYER_READ_MS = 5000;
    private static final long WAVE_DEADLINE_MS = 4000;
    private static final long SUCCESS_GRACE_MS = 250;
    /** Max extra wait for MUSIC clients after any success (v1.1.0). */
    private static final long MUSIC_WAIT_CAP_MS = 1100;
    /** Cap tried candidates: each prepare can hang seconds on 4G. */
    static final int MAX_CANDIDATES = 6;

    private static final ExecutorService CLIENT_POOL =
            Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "innertube-client");
                t.setDaemon(true);
                return t;
            });

    private static class ClientResult {
        Client client;
        int preference;                 // index in clients(): lower = preferred
        long finishedAtMs;
        final List<Stream> audio = new ArrayList<>(); // best first, max 3
        Stream hls;                     // last-resort manifest, may be null
        boolean ok() { return !audio.isEmpty() || hls != null; }
    }

    /**
     * Ordered stream candidates for videoId across player clients.
     * First entry is the fastest client's best format; the rest are
     * fallbacks (other clients' best, then alternates, HLS last).
     * Blocking; call off-main.
     */
    public static List<Stream> resolveStreamCandidates(String videoId) {
        return resolveStreamCandidates(videoId, true);
    }

    /**
     * useAuth=false resolves without the sign-in cookie. Denny's v1.0.6
     * bug (2026-12-16): every album song failed with "tidak bisa
     * diputar" while signed in, yet the same tracks resolve fine
     * unauthenticated (verified from the build VM: IOS/ANDROID OK,
     * itag 140 range GET 206 for the Aladdin 2019 album). A stale or
     * client-mismatched cookie can make every player client refuse,
     * so callers must be able to retry the whole chain signed-out
     * before giving up on the song.
     */
    public static List<Stream> resolveStreamCandidates(String videoId,
                                                       boolean useAuth) {
        return resolveStreamCandidates(videoId, useAuth, false);
    }

    /**
     * quick=true (preload): wave 1 only, so a background pre-resolve
     * can never spend 15s+ in wave 2 / visitorData while the real
     * song waits behind it in the dedupe map.
     */
    public static List<Stream> resolveStreamCandidates(String videoId,
                                                       boolean useAuth,
                                                       boolean quick) {
        List<Client> all = clients();
        String vd = cachedVisitorData(); // never block wave 1 on a browse
        List<Client> wave1 = new ArrayList<>();
        // v1.0.10: when signed in, IOS_MUSIC races in wave 1 too.
        // Before, it only ran in wave 2 if every wave-1 client
        // failed, so authenticated MUSIC-client URLs were never
        // fetched while a signed-out URL won prepare — and signed-out
        // googlevideo URLs are cut off part-way through the song
        // (403 beyond ~1MiB in the 2026-12-16 VM probe; Denny heard
        // every song stop at about half and skip to the next).
        String[] wave1Names = useAuth
                ? new String[]{"ANDROID_MUSIC", "IOS_MUSIC", "IOS",
                        "ANDROID", "ANDROID_VR"}
                : new String[]{"IOS", "ANDROID", "ANDROID_VR",
                        "ANDROID_MUSIC"};
        for (String name : wave1Names) {
            Client c = byName(all, name);
            if (c != null) wave1.add(c);
        }
        List<ClientResult> results = raceWave(wave1, all, videoId, useAuth, vd);
        if (!anyOk(results) && !quick) {
            // Slow path only now: fresh visitorData can unlock ANDROID_VR
            // when the plain clients are refused (bot check / gate).
            // Fetch it in parallel with the wave-2 race, not before it.
            Future<String> vdFuture =
                    CLIENT_POOL.submit(() -> fetchVisitorData(true));
            List<Client> wave2 = new ArrayList<>();
            Client iosMusic = byName(all, "IOS_MUSIC");
            if (iosMusic != null) wave2.add(iosMusic);
            Client tv = byName(all, "TVHTML5_SIMPLY_EMBEDDED_PLAYER");
            if (tv != null) wave2.add(tv);
            results.addAll(raceWave(wave2, all, videoId, useAuth, vd));
            String freshVd = vd;
            if (!anyOk(results)) {
                try {
                    String fetched = vdFuture.get(6, TimeUnit.SECONDS);
                    if (fetched != null) freshVd = fetched;
                } catch (Exception ignored) {}
            }
            if (!anyOk(results) && !freshVd.isEmpty() && !freshVd.equals(vd)) {
                Client vr = byName(all, "ANDROID_VR");
                if (vr != null) {
                    List<Client> retry = new ArrayList<>();
                    retry.add(vr);
                    results.addAll(raceWave(retry, all, videoId, useAuth, freshVd));
                }
            }
        }
        return mergeCandidates(results, useAuth);
    }

    private static Client byName(List<Client> all, String name) {
        for (Client c : all) if (c.name.equals(name)) return c;
        return null;
    }

    private static boolean anyOk(List<ClientResult> results) {
        for (ClientResult r : results) if (r.ok()) return true;
        return false;
    }

    /**
     * Race one wave of clients in parallel. Returns as soon as one client
     * succeeded and a short grace window for the others has passed, when
     * every client answered, or at the wave deadline — whichever is first.
     * Losers still in flight are abandoned (their short read timeout ends
     * them on pool threads; results are discarded).
     */
    private static List<ClientResult> raceWave(List<Client> wave, List<Client> all,
                                               String videoId, boolean useAuth,
                                               String vd) {
        List<ClientResult> results = new ArrayList<>();
        if (wave.isEmpty()) return results;
        ExecutorCompletionService<ClientResult> ecs =
                new ExecutorCompletionService<>(CLIENT_POOL);
        for (Client cl : wave) {
            final int pref = all.indexOf(cl);
            ecs.submit(() -> resolveOneClient(cl, pref, videoId, useAuth, vd));
        }
        long start = System.currentTimeMillis();
        long firstSuccessAt = -1;
        // v1.1.0: v1.0.10 waited for BOTH MUSIC clients before the
        // grace countdown even started, so one slow/hanging MUSIC
        // client held every song start (and every skip) at the
        // spinner until the wave deadline — Denny's "macet-macet"
        // video. Cap the wait: once ANY client succeeded, MUSIC
        // clients get at most MUSIC_WAIT_CAP_MS more to answer;
        // their URLs still win preference when they arrive in time,
        // and the chunk pool + refresh covers the rest.
        long anySuccessAt = -1;
        int remaining = wave.size();
        // v1.0.10: signed-in races must not end on the first
        // signed-out success + grace before the authenticated
        // MUSIC clients answer — their URLs are the full-length
        // ones. Grace countdown starts once a MUSIC client has
        // answered (success or refusal) or all have.
        int musicRemaining = 0;
        if (useAuth) {
            for (Client cl : wave) {
                if (cl.name != null && cl.name.contains("MUSIC")) {
                    musicRemaining++;
                }
            }
        }
        boolean anySuccess = false;
        while (remaining > 0) {
            long limit = start + WAVE_DEADLINE_MS;
            if (anySuccessAt > 0) {
                limit = Math.min(limit, anySuccessAt + MUSIC_WAIT_CAP_MS);
            }
            if (firstSuccessAt > 0) {
                limit = Math.min(limit, firstSuccessAt + SUCCESS_GRACE_MS);
            }
            long wait = limit - System.currentTimeMillis();
            if (wait <= 0) break;
            try {
                Future<ClientResult> f = ecs.poll(wait, TimeUnit.MILLISECONDS);
                if (f == null) break;
                remaining--;
                ClientResult r = f.get();
                if (r != null) {
                    results.add(r);
                    if (r.ok()) {
                        anySuccess = true;
                        if (anySuccessAt < 0) {
                            anySuccessAt = System.currentTimeMillis();
                        }
                    }
                    if (r.client != null && r.client.name != null
                            && r.client.name.contains("MUSIC")
                            && musicRemaining > 0) {
                        musicRemaining--;
                    }
                    if (firstSuccessAt < 0 && anySuccess
                            && musicRemaining == 0) {
                        firstSuccessAt = System.currentTimeMillis();
                    }
                }
            } catch (Exception e) {
                break;
            }
        }
        return results;
    }

    /** One player call for one client; empty result on any refusal. */
    private static ClientResult resolveOneClient(Client cl, int preference,
                                                 String videoId, boolean useAuth,
                                                 String vd) {
        ClientResult out = new ClientResult();
        out.client = cl;
        out.preference = preference;
        try {
            JSONObject client = obj(
                    "clientName", cl.name,
                    "clientVersion", cl.version,
                    "hl", "id", "gl", "ID",
                    "utcOffsetMinutes", 420);
            Iterator<String> it = cl.extra.keys();
            while (it.hasNext()) { String k = it.next(); client.put(k, cl.extra.get(k)); }
            if (vd != null && !vd.isEmpty()) client.put("visitorData", vd);
            JSONObject payload = obj(
                    "context", obj("client", client),
                    "videoId", videoId,
                    "playbackContext", obj("contentPlaybackContext",
                            obj("html5Preference", "HTML5_PREF_WANTS")),
                    "racyCheckOk", true,
                    "contentCheckOk", true);
            JSONObject headers = obj(
                    "Content-Type", "application/json",
                    "User-Agent", cl.ua,
                    "X-YouTube-Client-Name", cl.clientId,
                    "X-YouTube-Client-Version", cl.version,
                    "Origin", "https://www.youtube.com",
                    "X-Origin", "https://www.youtube.com");
            // Web cookie only to MUSIC clients: sending it to the
            // native IOS/ANDROID/VR clients made them refuse
            // (v1.0.6 album-songs-all-fail pattern). Proven clients
            // resolve signed-out in the same wave, so one wave now
            // yields both paths instead of serial auth->unauth.
            boolean musicClient = cl.name != null && cl.name.contains("MUSIC");
            if (useAuth && musicClient
                    && authCookie != null && !authCookie.isEmpty()) {
                headers.put("Cookie", authCookie);
                String auth = sapisidHashAuth();
                if (!auth.isEmpty()) {
                    headers.put("Authorization", auth);
                    headers.put("X-Goog-AuthUser", "0");
                }
            }
            HttpResult r = http("POST",
                    "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                    headers, payload.toString(),
                    PLAYER_CONNECT_MS, PLAYER_READ_MS);
            if (r.status == 200) {
                JSONObject root = new JSONObject(r.body);
                JSONObject playability = root.optJSONObject("playabilityStatus");
                JSONObject sd = root.optJSONObject("streamingData");
                if (playability != null
                        && "OK".equals(playability.optString("status"))
                        && sd != null) {
                    long expSec = sd.optLong("expiresInSeconds", 18000);
                    long expiresAt = System.currentTimeMillis()
                            + Math.max(600, expSec - 600) * 1000L;
                    List<JSONObject> formats = new ArrayList<>();
                    JSONArray adaptive = sd.optJSONArray("adaptiveFormats");
                    if (adaptive != null) {
                        for (int i = 0; i < adaptive.length(); i++) {
                            JSONObject f = adaptive.optJSONObject(i);
                            if (f != null && f.has("url")
                                    && f.optString("mimeType").startsWith("audio/")) {
                                formats.add(f);
                            }
                        }
                    }
                    JSONArray muxed = sd.optJSONArray("formats");
                    if (muxed != null) {
                        for (int i = 0; i < muxed.length(); i++) {
                            JSONObject f = muxed.optJSONObject(i);
                            if (f != null && f.has("url")) formats.add(f);
                        }
                    }
                    formats.sort(Comparator.comparingInt(
                            (JSONObject f) -> formatScore(f)).reversed());
                    for (JSONObject f : formats) {
                        if (out.audio.size() >= 3) break; // best few per client
                        String url = f.optString("url");
                        if (url.isEmpty()) continue;
                        Stream st = new Stream();
                        st.url = url;
                        st.mime = f.optString("mimeType");
                        st.itag = f.optInt("itag");
                        try {
                            st.contentLength = Long.parseLong(
                                    f.optString("contentLength", "-1"));
                        } catch (Exception ignored) {}
                        st.clientName = cl.name;
                        st.userAgent = cl.ua;
                        st.expiresAtMs = expiresAt;
                        out.audio.add(st);
                    }
                    String hls = sd.optString("hlsManifestUrl");
                    if (!hls.isEmpty()) {
                        Stream st = new Stream();
                        st.url = hls;
                        st.mime = "application/x-mpegURL";
                        st.clientName = cl.name;
                        st.userAgent = cl.ua;
                        st.expiresAtMs = expiresAt;
                        out.hls = st;
                    }
                }
            }
        } catch (Exception ignored) {}
        out.finishedAtMs = System.currentTimeMillis();
        return out;
    }

    private static List<Stream> mergeCandidates(List<ClientResult> results,
                                                boolean preferMusic) {
        List<ClientResult> ok = new ArrayList<>();
        for (ClientResult r : results) if (r.ok()) ok.add(r);
        if (ok.isEmpty()) return new ArrayList<>();
        // Proven clients first (IOS, ANDROID, ANDROID_VR — preference
        // order), NOT merely fastest: ANDROID_MUSIC/IOS_MUSIC can win
        // the race with cookie-bound URLs that then hang in
        // MediaPlayer prepare for the full watchdog, which is exactly
        // the long spinner Denny saw. Race is parallel, so preference
        // order costs no extra resolve time.
        List<ClientResult> ordered = new ArrayList<>(ok);
        // v1.0.10: signed-in resolves prefer MUSIC-client URLs first
        // (authenticated, full-length); signed-out order unchanged.
        ordered.sort(Comparator.comparingInt(r -> {
            int pref = r.preference;
            if (preferMusic && r.client != null
                    && r.client.name != null
                    && r.client.name.contains("MUSIC")) {
                pref -= 100;
            }
            return pref;
        }));
        List<List<Stream>> perClient = new ArrayList<>();
        List<Stream> hlsList = new ArrayList<>();
        for (ClientResult r : ordered) {
            perClient.add(r.audio);
            if (r.hls != null) hlsList.add(r.hls);
        }
        return orderCandidates(perClient, hlsList);
    }

    /**
     * Pure candidate ordering (unit-testable): round-robin by per-client
     * rank across clients in the given order (each client's best first,
     * then second choices, ...), duplicate URLs dropped, HLS manifests
     * last. First entry is therefore the first client's best format.
     */
    static List<Stream> orderCandidates(List<List<Stream>> perClient,
                                        List<Stream> hlsList) {
        List<Stream> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int maxRank = 0;
        for (List<Stream> l : perClient) maxRank = Math.max(maxRank, l.size());
        for (int rank = 0; rank < maxRank; rank++) {
            for (List<Stream> l : perClient) {
                if (rank < l.size()) {
                    Stream st = l.get(rank);
                    if (st != null && st.url != null && !st.url.isEmpty()
                            && seen.add(st.url)) {
                        out.add(st);
                    }
                }
            }
        }
        if (hlsList != null) {
            for (Stream st : hlsList) {
                if (st != null && st.url != null && !st.url.isEmpty()
                        && seen.add(st.url)) {
                    out.add(st);
                }
            }
        }
        if (out.size() > MAX_CANDIDATES) {
            return new ArrayList<>(out.subList(0, MAX_CANDIDATES));
        }
        return out;
    }

    /** First candidate only (kept for simple callers). Blocking. */
    public static Stream resolveStream(String videoId) {
        List<Stream> list = resolveStreamCandidates(videoId);
        return list.isEmpty() ? null : list.get(0);
    }

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase()
                .replaceAll("[^a-z0-9]+", " ").trim();
    }

    /**
     * Another upload of the same song (same title + artist, similar
     * duration) when the original cannot be played at all. Null if no
     * convincing match. Blocking; call off-main.
     */
    public static Song searchAlternate(String title, String artist,
                                       String excludeVideoId, int durationSec) {
        Song s = searchAlternate(title, artist, excludeVideoId, durationSec, true);
        if (s == null) {
            s = searchAlternate(title, artist, excludeVideoId, durationSec, false);
        }
        return s;
    }

    private static Song searchAlternate(String title, String artist,
                                        String excludeVideoId, int durationSec,
                                        boolean useAuth) {
        try {
            String cleanTitle = title == null ? "" : title
                    .replaceAll("(?i)\\s*[\\(\\[][^\\)\\]]*(official|video|audio|lyric|visualizer|mv)[^\\)\\]]*[\\)\\]]", "")
                    .trim();
            String cleanArtist = artist == null ? ""
                    : artist.replaceAll("(?i)\\s*-\\s*Topic$", "").trim();
            String query = (cleanArtist + " " + cleanTitle).trim();
            if (query.isEmpty()) return null;
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20250101.01.00", "hl", "id", "gl", "ID",
                    "utcOffsetMinutes", 420);
            JSONObject payload = obj("context", obj("client", client),
                    "query", query,
                    "params", "EgWKAQIIAWoMEA4QChADEAQQCRAF"); // songs filter
            JSONObject headers = obj("Content-Type", "application/json",
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/141.0.0.0 Safari/537.36",
                    "Origin", "https://music.youtube.com",
                    "Referer", "https://music.youtube.com/");
            if (useAuth && authCookie != null && !authCookie.isEmpty()) {
                headers.put("Cookie", authCookie);
            }
            HttpResult r = http("POST",
                    "https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
                    headers, payload.toString(), 4000, 7000);
            if (r.status != 200) return null;
            JSONObject root = new JSONObject(r.body);
            List<JSONObject> items = new ArrayList<>();
            findAll(root, "musicResponsiveListItemRenderer", items);
            String nt = norm(cleanTitle), na = norm(cleanArtist);
            Song best = null;
            int bestScore = -1;
            for (JSONObject it : items) {
                Song s = parseSearchSong(it);
                if (s == null || s.videoId.isEmpty()
                        || s.videoId.equals(excludeVideoId)) continue;
                String st2 = norm(s.title), sa = norm(s.artist);
                int score = 0;
                if (st2.equals(nt)) score += 100;
                else if (st2.contains(nt) || nt.contains(st2)) score += 55;
                else continue;
                if (!na.isEmpty() && (sa.equals(na) || sa.contains(na)
                        || na.contains(sa))) score += 60;
                else if (!na.isEmpty() && !sa.isEmpty()) score -= 50; // cover/karaoke
                if (durationSec > 0 && s.durationSec > 0) {
                    int diff = Math.abs(s.durationSec - durationSec);
                    if (diff <= 3) score += 40;
                    else if (diff <= 8) score += 25;
                    else if (diff <= 20) score += 8;
                    else score -= 30;
                }
                if (score > bestScore) { bestScore = score; best = s; }
            }
            return bestScore >= 100 ? best : null;
        } catch (Exception e) { return null; }
    }

    private static Song parseSearchSong(JSONObject it) {
        try {
            Song s = new Song();
            JSONObject pid = it.optJSONObject("playlistItemData");
            if (pid != null) s.videoId = pid.optString("videoId");
            JSONArray cols = it.optJSONArray("flexColumns");
            if (cols == null || cols.length() == 0) return null;
            JSONObject c0 = cols.optJSONObject(0);
            if (c0 != null) {
                JSONObject col = c0.optJSONObject(
                        "musicResponsiveListItemFlexColumnRenderer");
                if (col != null) s.title = runsText(col.optJSONObject("text"));
            }
            if (cols.length() > 1) {
                JSONObject c1 = cols.optJSONObject(1);
                JSONObject col = c1 == null ? null : c1.optJSONObject(
                        "musicResponsiveListItemFlexColumnRenderer");
                JSONObject text = col == null ? null : col.optJSONObject("text");
                JSONArray runs = text == null ? null : text.optJSONArray("runs");
                if (runs != null) {
                    List<String> parts = new ArrayList<>();
                    for (int i = 0; i < runs.length(); i++) {
                        JSONObject run = runs.optJSONObject(i);
                        if (run == null) continue;
                        String t = run.optString("text").trim();
                        if (!t.isEmpty() && !t.equals("\u2022")) parts.add(t);
                        JSONObject nav = run.optJSONObject("navigationEndpoint");
                        if (nav != null && s.videoId.isEmpty()) {
                            JSONObject we = nav.optJSONObject("watchEndpoint");
                            if (we != null) s.videoId = we.optString("videoId");
                        }
                    }
                    for (String part : parts) {
                        if (part.matches("\\d+[.:]\\d{2}([.:]\\d{2})?")) {
                            s.durationSec = parseDuration(part);
                        } else if (s.artist.isEmpty()
                                && !part.matches("(?i)lagu|video|album|single|ep")
                                && !part.matches("\\d{4}")) {
                            s.artist = part;
                        } else if (s.album.isEmpty()
                                && !part.matches("(?i)lagu|video|single|ep")
                                && !part.matches("\\d{4}")) {
                            s.album = part;
                        }
                    }
                }
            }
            s.thumbnail = bestThumb(it.optJSONObject("thumbnail"));
            return s.title.isEmpty() ? null : s;
        } catch (Exception e) { return null; }
    }

    // ---- radio queue (InnerTube next, WEB_REMIX) -------------------------------
    public static class Song {
        public String videoId = "", title = "", artist = "", artistId = "",
                album = "", albumId = "", thumbnail = "";
        public int durationSec = 0;
        public JSONObject toJson() {
            return obj("videoId", videoId, "title", title, "artist", artist,
                    "artistId", artistId, "album", album, "albumId", albumId,
                    "thumbnail", thumbnail, "durationSec", durationSec);
        }
        public static Song fromJson(JSONObject o) {
            Song s = new Song();
            if (o == null) return s;
            s.videoId = o.optString("videoId");
            s.title = o.optString("title");
            s.artist = o.optString("artist");
            s.artistId = o.optString("artistId");
            s.album = o.optString("album");
            s.albumId = o.optString("albumId");
            s.thumbnail = o.optString("thumbnail");
            s.durationSec = o.optInt("durationSec");
            return s;
        }
    }

    /** Radio/automix queue starting from a song. Blocking; call off-main. */
    public static List<Song> radioQueue(String videoId) {
        List<Song> out = new ArrayList<>();
        try {
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20241202.01.00", "hl", "id", "gl", "ID",
                    "utcOffsetMinutes", 420);
            JSONObject payload = obj(
                    "context", obj("client", client),
                    "videoId", videoId,
                    "playlistId", "RDAMVM" + videoId,
                    "isAudioOnly", true,
                    "params", "wAEB",
                    "tunerSettingValue", "AUTOMIX_SETTING_NORMAL");
            JSONObject headers = obj(
                    "Content-Type", "application/json",
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                    "Origin", "https://music.youtube.com",
                    "Referer", "https://music.youtube.com/");
            HttpResult r = http("POST",
                    "https://music.youtube.com/youtubei/v1/next?prettyPrint=false",
                    headers, payload.toString(), 5000, 10000);
            if (r.status != 200) return out;
            JSONObject root = new JSONObject(r.body);
            List<JSONObject> panels = new ArrayList<>();
            findAll(root, "playlistPanelVideoRenderer", panels);
            for (JSONObject p : panels) {
                Song s = parsePanelVideo(p);
                if (s != null && !s.videoId.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static Song parsePanelVideo(JSONObject p) {
        try {
            Song s = new Song();
            s.videoId = p.optString("videoId");
            s.title = runsText(p.optJSONObject("title"));
            // longBylineText runs: artist • album • year (with browse endpoints)
            JSONObject byline = p.optJSONObject("longBylineText");
            if (byline != null) {
                JSONArray runs = byline.optJSONArray("runs");
                if (runs != null) {
                    for (int i = 0; i < runs.length(); i++) {
                        JSONObject run = runs.optJSONObject(i);
                        if (run == null) continue;
                        String text = run.optString("text").trim();
                        JSONObject nav = run.optJSONObject("navigationEndpoint");
                        String browseId = "";
                        String pageType = "";
                        if (nav != null) {
                            JSONObject be = nav.optJSONObject("browseEndpoint");
                            if (be != null) {
                                browseId = be.optString("browseId");
                                JSONObject cfg = be.optJSONObject(
                                        "browseEndpointContextSupportedConfigs");
                                if (cfg != null) {
                                    JSONObject mcfg = cfg.optJSONObject(
                                            "browseEndpointContextMusicConfig");
                                    if (mcfg != null) pageType = mcfg.optString("pageType");
                                }
                            }
                        }
                        if ("MUSIC_PAGE_TYPE_ARTIST".equals(pageType) && s.artist.isEmpty()) {
                            s.artist = text; s.artistId = browseId;
                        } else if ("MUSIC_PAGE_TYPE_ALBUM".equals(pageType) && s.album.isEmpty()) {
                            s.album = text; s.albumId = browseId;
                        }
                    }
                    if (s.artist.isEmpty() && runs.length() > 0) {
                        s.artist = runs.optJSONObject(0).optString("text").trim();
                    }
                }
            }
            String len = runsText(p.optJSONObject("lengthText"));
            s.durationSec = parseDuration(len);
            s.thumbnail = bestThumb(p.optJSONObject("thumbnail"));
            return s;
        } catch (Exception e) { return null; }
    }

    public static String runsText(JSONObject o) {
        if (o == null) return "";
        if (o.has("simpleText")) return o.optString("simpleText");
        JSONArray runs = o.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(r.optString("text"));
        }
        return sb.toString();
    }

    public static String bestThumb(JSONObject thumbObj) {
        if (thumbObj == null) return "";
        JSONArray thumbs = null;
        JSONObject mt = thumbObj.optJSONObject("musicThumbnailRenderer");
        if (mt != null) {
            JSONObject t = mt.optJSONObject("thumbnail");
            if (t != null) thumbs = t.optJSONArray("thumbnails");
        }
        if (thumbs == null) thumbs = thumbObj.optJSONArray("thumbnails");
        if (thumbs == null || thumbs.length() == 0) return "";
        JSONObject last = thumbs.optJSONObject(thumbs.length() - 1);
        return last == null ? "" : last.optString("url");
    }

    public static int parseDuration(String s) {
        if (s == null) return 0;
        String[] parts = s.trim().split("[.:]");
        try {
            if (parts.length == 2) return Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]);
            if (parts.length == 3) return Integer.parseInt(parts[0]) * 3600
                    + Integer.parseInt(parts[1]) * 60 + Integer.parseInt(parts[2]);
        } catch (Exception ignored) {}
        return 0;
    }

    static void findAll(Object node, String key, List<JSONObject> out) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject hit = o.optJSONObject(key);
            if (hit != null) out.add(hit);
            Iterator<String> it = o.keys();
            while (it.hasNext()) findAll(o.opt(it.next()), key, out);
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) findAll(a.opt(i), key, out);
        }
    }
}
