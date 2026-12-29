package com.denny.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebStorage;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * YouTube Music sign-in, two ways:
 *
 * 1. Main path (since v1.0.2), exactly like Denny's ByteBeat app: a WebView
 *    opens Google's ServiceLogin page with the phone's real WebView
 *    user-agent cleaned of its WebView markers ("; wv", "Version/4.0").
 *    v1.0.0 used a fake desktop UA and Google blocked it ("browser or app
 *    may not be secure"); ByteBeat's cleaned real UA is what Denny asked
 *    to copy. Sign-in is done when the music.youtube.com cookie carries
 *    SAPISID; authenticated InnerTube requests then send that cookie plus
 *    an Authorization: SAPISIDHASH header, like ByteBeat's InnerTubeClient.
 *
 * 2. Fallback (v1.0.1): OAuth 2.0 device-code flow (YouTube TV style) —
 *    the user approves a short code on google.com/device in the phone's
 *    browser and this app polls for tokens, sent as Authorization: Bearer.
 *
 * Cookie session wins when both exist. Session data lives only in the
 * WebView cookie store + private app storage.
 */
public class Auth {
    private static final String PREFS = "auth";
    private static final String KEY_COOKIE = "cookie";
    private static final String KEY_ACCESS = "access_token";
    private static final String KEY_REFRESH = "refresh_token";
    private static final String KEY_EXPIRES = "expires_at_ms";
    public static final String ORIGIN = "https://music.youtube.com";

    // Audit v1.20 (1+2): generasi sesi. Setiap keluar/masuk/
    // sesi dicabut menaikkan generasi, jadi hasil async akun
    // lama (fetchAccount dsb. di pemanggil) bisa dibuang
    // dengan membandingkan generasi saat mulai vs selesai.
    private static final AtomicLong GENERATION = new AtomicLong(0);
    private static final List<Runnable> LISTENERS =
            new CopyOnWriteArrayList<>();
    // removeAllCookies itu async: selama clear belum
    // terverifikasi (atau baru saja keluar), cookie lama
    // TIDAK boleh dipakai lagi walau masih ada di store.
    private static volatile boolean cookieClearPending = false;
    private static volatile boolean loggedOutLatch = false;

    public static long generation() { return GENERATION.get(); }

    /** Dipanggil tiap sesi berganti (keluar/masuk/dicabut).
     *  Thread pemanggil tidak dijamin main. */
    public static void addSessionListener(Runnable r) {
        if (r != null && !LISTENERS.contains(r)) LISTENERS.add(r);
    }

    public static void removeSessionListener(Runnable r) {
        LISTENERS.remove(r);
    }

    private static void bumpGeneration() {
        GENERATION.incrementAndGet();
        for (Runnable r : LISTENERS) {
            try { r.run(); } catch (Throwable ignored) {}
        }
    }

    public static boolean isCookieClearPending() {
        return cookieClearPending;
    }

    public interface ClearCallback { void onCleared(boolean verified); }

    // Public YouTube TV OAuth client (the one ytmusicapi / YouTube.js use
    // for the device flow). Not a personal credential.
    private static final String CLIENT_ID =
            "861556708454-d6dlm3lh05idd8npek18k6be8ba3oc68.apps.googleusercontent.com";
    private static final String CLIENT_SECRET = "SboVhoG9s0rNafixCSGGKXAT";
    private static final String SCOPE = "https://www.googleapis.com/auth/youtube";
    private static final String DEVICE_CODE_URL =
            "https://www.youtube.com/o/oauth2/device/code";
    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";

    // ---- stored session -----------------------------------------------------

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- WebView cookie session (ByteBeat way) ------------------------------

    // Used only when the phone's user-agent has no "Chrome/" in it.
    private static final String FALLBACK_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/129.0.0.0 Mobile Safari/537.36";

    /**
     * Strips the WebView markers from the platform user-agent, exactly like
     * ByteBeat's loginUserAgent: Google often refuses sign-in when it sees
     * "; wv" or "Version/4.0" (the "couldn't sign you in" page). The real
     * Chrome version and phone model stay, so it does not look like a fake
     * browser.
     */
    public static String loginUserAgent(String platformUserAgent) {
        String stripped = platformUserAgent == null ? null
                : platformUserAgent
                        .replace("; wv", "")
                        .replace("Version/4.0", "")
                        .replace("  ", " ")
                        .trim();
        return stripped != null && stripped.contains("Chrome/")
                ? stripped : FALLBACK_USER_AGENT;
    }

    /** Live WebView cookie for music.youtube.com, or null. */
    public static String liveCookie() {
        try {
            return CookieManager.getInstance().getCookie(ORIGIN);
        } catch (Exception e) {
            return null;
        }
    }

    /** Nilai cookie bernama persis (bukan substring, H29). */
    static String cookieValue(String cookie, String name) {
        if (cookie == null) return "";
        for (String part : cookie.split(";")) {
            String t = part.trim();
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            if (t.substring(0, eq).trim().equals(name)) {
                return t.substring(eq + 1).trim();
            }
        }
        return "";
    }

    public static boolean isCookieLoggedIn() {
        String cookies = liveCookie();
        return !cookieValue(cookies, "SAPISID").isEmpty()
                || !cookieValue(cookies, "__Secure-3PAPISID").isEmpty()
                || !cookieValue(cookies, "__Secure-1PAPISID").isEmpty();
    }

    /** SAPISIDHASH/1PHASH/3PHASH masing-masing skema benar (mega#5). */
    static String combinedHashAuth(String cookie) {
        String[][] schemes = {{"SAPISID", "SAPISIDHASH"},
                {"__Secure-1PAPISID", "SAPISID1PHASH"},
                {"__Secure-3PAPISID", "SAPISID3PHASH"}};
        StringBuilder b = new StringBuilder();
        long ts = System.currentTimeMillis() / 1000;
        for (String[] sc : schemes) {
            String sid = cookieValue(cookie, sc[0]);
            if (sid.isEmpty()) continue;
            try {
                String hash = sha1(ts + " " + sid + " " + ORIGIN);
                if (b.length() > 0) b.append(' ');
                b.append(sc[1]).append(' ').append(ts)
                        .append('_').append(hash);
            } catch (Exception ignored) {}
        }
        return b.toString();
    }

    /**
     * The cookie session to authenticate with: the live WebView cookie when
     * it carries SAPISID, else the copy saved in private storage at login.
     * "" when there is no cookie session.
     */
    public static String cookie(Context ctx) {
        // Baru keluar / clear belum selesai: cookie lama di
        // WebView store tidak boleh menghidupkan akun lama.
        if (cookieClearPending || loggedOutLatch) return "";
        String saved = prefs(ctx).getString(KEY_COOKIE, "");
        boolean hasSaved = saved != null && !sapisid(saved).isEmpty();
        String live = liveCookie();
        if (live != null && !sapisid(live).isEmpty()) {
            // Live-only tanpa salinan tersimpan dan tanpa
            // token kode = sisa logout yang penghapusannya
            // belum tuntas (mis. proses mati di tengah).
            // Sesi web sah selalu menyimpan salinan saat
            // login; sesi kode punya refresh token.
            String refresh = prefs(ctx).getString(KEY_REFRESH, "");
            if (!hasSaved
                    && (refresh == null || refresh.isEmpty())) {
                return "";
            }
            return live;
        }
        return hasSaved ? saved : "";
    }

    /** Cookie SAPISID lama masih di store padahal sesi
     *  tersimpan sudah kosong (sisa logout). */
    public static boolean hasStaleLiveCookie(Context ctx) {
        if (!isCookieLoggedIn()) return false;
        String saved = prefs(ctx).getString(KEY_COOKIE, "");
        if (saved != null && !sapisid(saved).isEmpty()) return false;
        String refresh = prefs(ctx).getString(KEY_REFRESH, "");
        return refresh == null || refresh.isEmpty();
    }

    /** Nilai SAPISID live saat ini ("" bila tidak ada).
     *  Untuk membedakan cookie lama vs hasil login baru;
     *  jangan dicatat ke log/diagnostik. */
    public static String liveSapisid() {
        return sapisid(liveCookie());
    }

    /** Saves a copy of the live cookie session in private app storage. */
    public static void saveCookieSession(Context ctx) {
        // Hanya dipanggil WebLogin sesudah cookie terbukti baru/
        // kembali ke Music, jadi ini login sah walau clear lama
        // belum terverifikasi; latch dibuka di sini supaya tidak
        // macet selamanya (mega#6).
        String live = liveCookie();
        if (live != null && !sapisid(live).isEmpty()) {
            cookieClearPending = false;
            String before = prefs(ctx).getString(KEY_COOKIE, "");
            prefs(ctx).edit().putString(KEY_COOKIE, live).apply();
            loggedOutLatch = false;
            try { InnerTube.authCookie = live; }
            catch (Throwable ignored) {}
            if (!live.equals(before)) bumpGeneration();
        }
    }

    public static boolean isLoggedIn(Context ctx) {
        if (!cookie(ctx).isEmpty()) return true;
        String refresh = prefs(ctx).getString(KEY_REFRESH, "");
        return refresh != null && !refresh.isEmpty();
    }

    /**
     * Logout: drop tokens, the saved cookie copy, and all
     * WebView cookies. Prefs di-commit sinkron dan cookie
     * lama langsung tidak bisa dipakai (latch) selagi
     * removeAllCookies yang async berjalan; generasi naik
     * supaya hasil async akun lama dibuang pemanggil.
     */
    public static void clear(Context ctx) {
        loggedOutLatch = true;
        cookieClearPending = true;
        prefs(ctx).edit()
                .remove(KEY_COOKIE)
                .remove(KEY_ACCESS)
                .remove(KEY_REFRESH)
                .remove(KEY_EXPIRES)
                .commit();
        try { InnerTube.authCookie = ""; }
        catch (Throwable ignored) {}
        bumpGeneration();
        try { WebStorage.getInstance().deleteAllData(); }
        catch (Throwable ignored) {}
        clearCookiesVerified(null);
    }

    /**
     * Hapus semua cookie WebView dan TUNGGU terverifikasi
     * SAPISID benar-benar hilang (retry terbatas), baru
     * callback dipanggil di main thread. Dipakai layar
     * login sebelum memuat halaman Google supaya akun lama
     * tidak terdeteksi sebagai login baru. Callback tetap
     * dipanggil (verified=false) bila cookie membandel;
     * pemanggil wajib tetap menolak cookie lama itu.
     */
    public static void clearCookiesVerified(ClearCallback cb) {
        cookieClearPending = true;
        java.util.concurrent.atomic.AtomicBoolean done =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        ClearCallback once = verified -> {
            if (!done.compareAndSet(false, true)) return;
            if (verified) cookieClearPending = false;
            // Belum terverifikasi: pending tetap menyala supaya
            // cookie lama tidak dipakai; login baru yang sah
            // membukanya di saveCookieSession.
            if (cb != null) cb.onCleared(verified);
        };
        // Watchdog: callback removeAllCookies yang tidak pernah
        // datang tidak boleh memacetkan login selamanya.
        new Handler(Looper.getMainLooper()).postDelayed(
                () -> once.onCleared(!isCookieLoggedIn()), 4000);
        clearCookiesAttempt(once, 0);
    }

    private static void clearCookiesAttempt(
            ClearCallback cb, int attempt) {
        Handler main = new Handler(Looper.getMainLooper());
        try {
            CookieManager manager = CookieManager.getInstance();
            manager.removeAllCookies(removed -> {
                try { manager.flush(); } catch (Exception ignored) {}
                main.post(() -> {
                    if (!isCookieLoggedIn()) {
                        cb.onCleared(true);
                    } else if (attempt < 4) {
                        main.postDelayed(() ->
                                clearCookiesAttempt(cb, attempt + 1),
                                300);
                    } else {
                        cb.onCleared(false);
                    }
                });
            });
            manager.flush();
        } catch (Exception e) {
            main.post(() -> cb.onCleared(false));
        }
    }

    /** Drops only the device-code tokens (revoked refresh token). */
    private static void clearTokens(Context ctx) {
        prefs(ctx).edit()
                .remove(KEY_ACCESS)
                .remove(KEY_REFRESH)
                .remove(KEY_EXPIRES)
                .apply();
        bumpGeneration();
    }

    private static void saveTokens(Context ctx, JSONObject token) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        String access = token.optString("access_token");
        if (!access.isEmpty()) e.putString(KEY_ACCESS, access);
        String refresh = token.optString("refresh_token");
        if (!refresh.isEmpty()) e.putString(KEY_REFRESH, refresh);
        long expiresIn = token.optLong("expires_in", 3600);
        // Clamp: expires_in raksasa/negatif tidak overflow (H28).
        expiresIn = Math.max(120, Math.min(86400, expiresIn));
        e.putLong(KEY_EXPIRES,
                System.currentTimeMillis() + (expiresIn - 60) * 1000L);
        e.apply();
    }

    // ---- device-code flow ---------------------------------------------------

    public static class DeviceCode {
        public String deviceCode = "";
        public String userCode = "";
        public String verificationUrl = "https://www.google.com/device";
        public int intervalSec = 5;
        public int expiresInSec = 1800;
    }

    /** Asks Google for a device code. Blocking; call off-main. Null on failure. */
    public static DeviceCode requestDeviceCode() {
        try {
            String body = "client_id=" + enc(CLIENT_ID)
                    + "&scope=" + enc(SCOPE);
            HttpResult r = formPost(DEVICE_CODE_URL, body);
            if (r.status != 200) return null;
            JSONObject o = new JSONObject(r.body);
            DeviceCode d = new DeviceCode();
            d.deviceCode = o.optString("device_code");
            d.userCode = o.optString("user_code");
            // Hanya alamat resmi Google (mega3 perluasan:
            // verification_url_complete membawa kode ke history;
            // pakai verification_url polos bila ada).
            String url = o.optString("verification_url");
            if (url.isEmpty()) url = o.optString("verification_url_complete");
            if (isOfficialDeviceUrl(url)) d.verificationUrl = url;
            d.intervalSec = Math.max(3,
                    Math.min(60, o.optInt("interval", 5)));
            d.expiresInSec = Math.max(60,
                    Math.min(3600, o.optInt("expires_in", 1800)));
            return d.deviceCode.isEmpty() || d.userCode.isEmpty() ? null : d;
        } catch (Exception e) {
            return null;
        }
    }

    /** https + host Google resmi saja untuk halaman kode. */
    public static boolean isOfficialDeviceUrl(String url) {
        try {
            java.net.URL u = new java.net.URL(url);
            String h = u.getHost().toLowerCase(java.util.Locale.ROOT);
            return "https".equalsIgnoreCase(u.getProtocol())
                    && (h.equals("google.com")
                    || h.equals("www.google.com")
                    || h.equals("accounts.google.com"));
        } catch (Exception e) { return false; }
    }

    public enum PollResult { PENDING, SLOW_DOWN, SUCCESS, DENIED, EXPIRED, ERROR }

    /**
     * One token poll for a device code. On SUCCESS the tokens are saved.
     * Blocking; call off-main.
     */
    public static PollResult pollToken(Context ctx, String deviceCode) {
        return pollToken(ctx, deviceCode, -1);
    }

    /** expectedGen >= 0: hasil basi sesudah layar ditutup/keluar
     *  akun tidak boleh menyimpan sesi (tambahan D5). */
    public static PollResult pollToken(Context ctx, String deviceCode,
                                       long expectedGen) {
        try {
            String body = "client_id=" + enc(CLIENT_ID)
                    + "&client_secret=" + enc(CLIENT_SECRET)
                    + "&device_code=" + enc(deviceCode)
                    + "&grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code");
            HttpResult r = formPost(TOKEN_URL, body);
            JSONObject o = new JSONObject(r.body);
            if (r.status == 200 && !o.optString("access_token").isEmpty()) {
                // Sukses tanpa refresh token = sesi palsu yang
                // mati sejam lagi (mega2); jangan simpan.
                if (o.optString("refresh_token").isEmpty()) {
                    return PollResult.ERROR;
                }
                if (expectedGen >= 0 && generation() != expectedGen) {
                    return PollResult.ERROR;
                }
                saveTokens(ctx, o);
                loggedOutLatch = false;
                bumpGeneration();
                // v1.1.2 dual session: KEEP the cookie session too.
                // Browse/library use the cookie (SAPISIDHASH, like
                // ByteBeat); the player MUSIC clients use this
                // bearer token, which is what native YouTube Music
                // clients actually authenticate with — the cookie
                // alone left songs walled at ~30% on Denny's phone.
                return PollResult.SUCCESS;
            }
            String error = o.optString("error");
            if ("authorization_pending".equals(error)) return PollResult.PENDING;
            if ("slow_down".equals(error)) return PollResult.SLOW_DOWN;
            if ("access_denied".equals(error)) return PollResult.DENIED;
            if ("expired_token".equals(error)) return PollResult.EXPIRED;
            return PollResult.ERROR;
        } catch (Exception e) {
            return PollResult.ERROR;
        }
    }

    /**
     * Refreshes the access token if it is expired (or about to). Returns
     * true when a usable access token is stored afterwards. A rejected
     * refresh token (revoked) clears the session; a network failure keeps
     * it so the user is not logged out by a flaky connection.
     * Blocking; call off-main.
     */
    private static volatile long lastRefreshFailAtMs = 0;
    private static volatile boolean refreshInFlight = false;

    public static boolean ensureFreshToken(Context ctx) {
        String refresh;
        synchronized (Auth.class) {
            SharedPreferences p = prefs(ctx);
            refresh = p.getString(KEY_REFRESH, "");
            if (refresh == null || refresh.isEmpty()) return false;
            String access = p.getString(KEY_ACCESS, "");
            long expires = p.getLong(KEY_EXPIRES, 0);
            if (access != null && !access.isEmpty()
                    && System.currentTimeMillis() < expires) {
                return true;
            }
            // Backoff: refresh gagal tidak diulang tiap request.
            if (System.currentTimeMillis() - lastRefreshFailAtMs < 30000) {
                return access != null && !access.isEmpty();
            }
            if (refreshInFlight) {
                // Tunggu pemilik refresh, jangan HTTP dobel.
                long waitUntil = System.currentTimeMillis() + 16000;
                while (refreshInFlight
                        && System.currentTimeMillis() < waitUntil) {
                    try { Auth.class.wait(250); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                String a2 = prefs(ctx).getString(KEY_ACCESS, "");
                return a2 != null && !a2.isEmpty()
                        && System.currentTimeMillis()
                                < prefs(ctx).getLong(KEY_EXPIRES, 0);
            }
            refreshInFlight = true;
        }
        long genAtStart = generation();
        try {
            String body = "client_id=" + enc(CLIENT_ID)
                    + "&client_secret=" + enc(CLIENT_SECRET)
                    + "&refresh_token=" + enc(refresh)
                    + "&grant_type=refresh_token";
            // HTTP di luar lock kelas (mega#7).
            HttpResult r = formPost(TOKEN_URL, body);
            JSONObject o = new JSONObject(r.body);
            synchronized (Auth.class) {
                // Logout/login ulang selama HTTP: hasil lama
                // tidak boleh menghidupkan sesi (G15).
                String nowRefresh = prefs(ctx).getString(KEY_REFRESH, "");
                if (generation() != genAtStart
                        || !refresh.equals(nowRefresh)) {
                    return false;
                }
                if (r.status == 200
                        && !o.optString("access_token").isEmpty()) {
                    saveTokens(ctx, o);
                    return true;
                }
                lastRefreshFailAtMs = System.currentTimeMillis();
                if ("invalid_grant".equals(o.optString("error"))) {
                    clearTokens(ctx);
                }
                return false;
            }
        } catch (Exception e) {
            lastRefreshFailAtMs = System.currentTimeMillis();
            String access = prefs(ctx).getString(KEY_ACCESS, "");
            return access != null && !access.isEmpty();
        } finally {
            synchronized (Auth.class) {
                refreshInFlight = false;
                Auth.class.notifyAll();
            }
        }
    }

    /** True when a device-code OAuth session exists (refresh token). */
    public static boolean hasBearer(Context ctx) {
        try {
            String refresh = prefs(ctx).getString(KEY_REFRESH, "");
            return refresh != null && !refresh.isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Bearer headers only (device-code OAuth), "{}" when none.
     * Used for native MUSIC/TV player clients; browse keeps the
     * cookie-first authHeadersJson below.
     */
    public static String bearerHeadersJson(Context ctx) {
        try {
            if (!ensureFreshToken(ctx)) return "{}";
            String access = prefs(ctx).getString(KEY_ACCESS, "");
            if (access == null || access.isEmpty()) return "{}";
            JSONObject o = new JSONObject();
            o.put("Authorization", "Bearer " + access);
            o.put("X-Goog-AuthUser", "0");
            o.put("X-Origin", ORIGIN);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    // ---- headers for InnerTube ----------------------------------------------

    /**
     * Headers for authenticated InnerTube calls, as JSON. "{}" when signed
     * out. Cookie session first (SAPISIDHASH, like ByteBeat's
     * InnerTubeClient); bearer token when signed in with the code instead.
     */
    public static String authHeadersJson(Context ctx) {
        try {
            JSONObject o = new JSONObject();
            String cookie = cookie(ctx);
            String sid = sapisid(cookie);
            boolean cookieDead = false;
            try { cookieDead = InnerTube.isSessionExpired() && hasBearer(ctx); }
            catch (Throwable ignored) {}
            if (!sid.isEmpty() && !cookieDead) {
                o.put("Cookie", cookie);
                o.put("Authorization", combinedHashAuth(cookie));
                o.put("X-Goog-AuthUser", "0");
                o.put("X-Origin", ORIGIN);
                return o.toString();
            }
            if (ensureFreshToken(ctx)) {
                String access = prefs(ctx).getString(KEY_ACCESS, "");
                if (access != null && !access.isEmpty()) {
                    o.put("Authorization", "Bearer " + access);
                    o.put("X-Goog-AuthUser", "0");
                    o.put("X-Origin", ORIGIN);
                    return o.toString();
                }
            }
            return "{}";
        } catch (Exception e) {
            return "{}";
        }
    }

    /** SAPISID value from a cookie string, ByteBeat's preference order. */
    private static String sapisid(String cookie) {
        if (cookie == null) return "";
        String sapisid = "", secure3p = "", secure1p = "";
        for (String part : cookie.split(";")) {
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
        if (!sapisid.isEmpty()) return sapisid;
        if (!secure3p.isEmpty()) return secure3p;
        return secure1p;
    }

    private static String sha1(String input) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    // ---- tiny form POST ------------------------------------------------------

    private static class HttpResult {
        int status; String body;
        HttpResult(int s, String b) { status = s; body = b; }
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s, "UTF-8");
    }

    private static HttpResult formPost(String url, String body) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Length", String.valueOf(bytes.length));
            try (OutputStream os = c.getOutputStream()) { os.write(bytes); }
            int status = c.getResponseCode();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            if (in != null) {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    char[] buf = new char[4096];
                    int n;
                    long deadline = System.currentTimeMillis() + 20000;
                    while ((n = r.read(buf)) > 0) {
                        if (sb.length() + n > 65536
                                || System.currentTimeMillis() > deadline) {
                            throw new java.io.IOException("body");
                        }
                        sb.append(buf, 0, n);
                    }
                }
            }
            return new HttpResult(status, sb.toString());
        } finally {
            c.disconnect();
        }
    }
}
