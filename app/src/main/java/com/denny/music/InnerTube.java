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

    // ---- sesi kedaluwarsa (audit v1.20 #3) -----------------------------
    // Hanya jalur konten WEB_REMIX (postYtm) yang memberi sinyal ini.
    // Client playback, params 2AMB, dan konteks hl=id/gl=ID pemutaran
    // TIDAK disentuh: kegagalan resolve lagu tidak pernah menandai
    // sesi mati, dan sinyal ini tidak mengubah permintaan playback.

    /** Hasil satu panggilan konten: sukses/gagal dibedakan jujur. */
    public static class YtmResult {
        public JSONObject json = null;
        public int status = -1;
        public boolean ok = false;
        /** Sesi login ditolak server (401/UNAUTHENTICATED) padahal
         *  kredensial terkirim: UI harus menawarkan masuk ulang,
         *  bukan menampilkan kosong. */
        public boolean authExpired = false;
        /** "" | auth | network | server | rate | client | invalid */
        public String errorKind = "";
    }

    public interface SessionListener {
        void onSessionExpired();
    }

    private static volatile boolean sessionExpired = false;
    private static volatile long sessionExpiredAtMs = 0;
    private static volatile int authGeneration = 0;
    private static volatile SessionListener sessionListener = null;

    public static void setSessionListener(SessionListener l) {
        sessionListener = l;
    }

    public static boolean isSessionExpired() { return sessionExpired; }

    public static long sessionExpiredAtMs() { return sessionExpiredAtMs; }

    /** Naik tiap transisi kedaluwarsa/pulih: guard hasil async lama. */
    public static int authGeneration() { return authGeneration; }

    /** Dipanggil sesudah login ulang berhasil (domain akun). */
    public static void clearSessionExpired() {
        if (!sessionExpired) return;
        sessionExpired = false;
        authGeneration++;
    }

    private static void noteSessionExpired() {
        boolean was = sessionExpired;
        sessionExpired = true;
        sessionExpiredAtMs = System.currentTimeMillis();
        if (!was) {
            authGeneration++;
            SessionListener l = sessionListener;
            if (l != null) {
                try { l.onSessionExpired(); } catch (Throwable ignored) {}
            }
        }
    }

    private static String jsonErrorStatus(JSONObject root) {
        try {
            JSONObject err = root == null ? null
                    : root.optJSONObject("error");
            if (err == null) return "";
            String st = err.optString("status");
            if (!st.isEmpty()) return st;
            int code = err.optInt("code", 0);
            return code == 401 ? "UNAUTHENTICATED"
                    : code == 403 ? "PERMISSION_DENIED" : "";
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * POST a WEB_REMIX InnerTube call (browse/search/next/playlist-edit)
     * exactly like the old JS innertube(): client context merged in,
     * sign-in headers when available. Returns parsed JSON or null.
     * Blocking; call off-main. Never throws.
     */
    static int utcOffsetMinutes() {
        return java.util.TimeZone.getDefault()
                .getOffset(System.currentTimeMillis()) / 60000;
    }

    public static JSONObject postYtm(String endpoint, JSONObject payload) {
        YtmResult r = postYtmResult(endpoint, payload);
        return r.ok ? r.json : null;
    }

    /**
     * Sama persis postYtm (permintaan tidak berubah), tapi hasil
     * membedakan gagal auth/jaringan/server dari respons kosong
     * yang sah. Pemanggil yang menampilkan data harus memakai
     * ini supaya kegagalan tidak tampil sebagai "tidak ada isi"
     * dan hasil sebagian tidak di-cache sebagai final.
     */
    public static YtmResult postYtmResult(String endpoint,
                                          JSONObject payload) {
        YtmResult out = new YtmResult();
        boolean authSent = false;
        long authGenAtStart = Auth.generation();
        try {
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20250101.01.00",
                    "hl", ContentLocale.hl(), "gl", ContentLocale.gl(),
                    "utcOffsetMinutes", utcOffsetMinutes());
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
                    "Accept-Language", ContentLocale.hl() + "-" + ContentLocale.gl()
                            + "," + ContentLocale.hl() + ";q=0.9,en;q=0.8");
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
            authSent = headers.has("Cookie")
                    || headers.has("Authorization");
            HttpResult r = http("POST",
                    "https://music.youtube.com/youtubei/v1/" + endpoint
                            + "?prettyPrint=false",
                    headers, body.toString(), 5000, 12000);
            out.status = r.status;
            JSONObject root = null;
            if (r.body != null && !r.body.trim().isEmpty()) {
                try { root = new JSONObject(r.body); }
                catch (Throwable ignored) {}
            }
            String errStatus = jsonErrorStatus(root);
            boolean unauthenticated = r.status == 401
                    || "UNAUTHENTICATED".equals(errStatus);
            if (unauthenticated) {
                out.errorKind = "auth";
                // Hanya sesi yang benar-benar terkirim yang bisa
                // kedaluwarsa; anonim 401 bukan sesi mati.
                out.authExpired = authSent;
                // Respons basi akun lama tidak menandai sesi
                // baru kedaluwarsa (tambahan D7).
                if (authSent && Auth.generation() == authGenAtStart) {
                    noteSessionExpired();
                }
                return out;
            }
            if (r.status == 200 && root != null
                    && errStatus.isEmpty()) {
                out.ok = true;
                out.json = root;
                // Permintaan terautentikasi yang berhasil lagi
                // berarti sesi pulih (mis. sesudah login ulang).
                if (authSent && sessionExpired
                        && Auth.generation() == authGenAtStart) {
                    clearSessionExpired();
                }
                return out;
            }
            if (r.status < 0) out.errorKind = "network";
            else if (r.status == 429) out.errorKind = "rate";
            else if (r.status >= 500) out.errorKind = "server";
            else if (r.status == 200) out.errorKind = "invalid";
            else out.errorKind = "client";
            // 403 PERMISSION_DENIED dengan sesi terkirim pada
            // endpoint akun juga tanda sesi dicabut; pada konten
            // publik 403 bisa berarti lain, jadi hanya ditandai
            // bila status error-nya eksplisit di atas (401).
            return out;
        } catch (Throwable t) {
            out.errorKind = "network";
            return out;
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
        boolean reusable = false;
        try {
            boolean authHeaders = headers != null
                    && (headers.has("Cookie")
                    || headers.has("Authorization"));
            java.net.URL parsed = new java.net.URL(url);
            String host = parsed.getHost() == null ? ""
                    : parsed.getHost().toLowerCase(java.util.Locale.ROOT);
            boolean googleHost = host.equals("youtube.com")
                    || host.endsWith(".youtube.com")
                    || host.equals("google.com")
                    || host.endsWith(".google.com")
                    || host.endsWith(".googlevideo.com")
                    || host.endsWith(".googleapis.com");
            // Kredensial hanya ke https host Google/YouTube,
            // dan redirect tidak diikuti supaya cookie/token
            // tidak bocor ke host tujuan redirect (G28).
            if (authHeaders && (!"https".equalsIgnoreCase(
                    parsed.getProtocol()) || !googleHost)) {
                return new HttpResult(-1, "host auth ditolak");
            }
            c = (HttpURLConnection) parsed.openConnection();
            c.setRequestMethod(method);
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setInstanceFollowRedirects(!authHeaders);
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
            long expected = c.getContentLengthLong();
            InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
            StringBuilder sb = new StringBuilder();
            long deadline = System.currentTimeMillis()
                    + connectMs + readMs + 5000L;
            if (in != null) {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    char[] buf = new char[8192];
                    int n;
                    while ((n = r.read(buf)) > 0) {
                        if (sb.length() + n > 20 * 1024 * 1024
                                || System.currentTimeMillis() > deadline) {
                            return new HttpResult(-1, "body/deadline");
                        }
                        sb.append(buf, 0, n);
                    }
                }
            }
            // Body terpotong bersih = jaringan, bukan invalid (F30).
            if (expected > 0 && status < 400
                    && sb.toString().getBytes(StandardCharsets.UTF_8).length
                            < expected
                    && c.getContentEncoding() == null) {
                return new HttpResult(-1, "body terpotong");
            }
            // Body terbaca habis + stream tertutup: koneksi
            // TLS dibiarkan hidup untuk permintaan berikutnya
            // (browse/search/continuation/swap beruntun tidak
            // handshake ulang tiap kali). Disconnect hanya
            // untuk gagal/terpotong/deadline di atas.
            reusable = true;
            return new HttpResult(status, sb.toString());
        } catch (Exception e) {
            return new HttpResult(-1, e.toString());
        } finally {
            if (c != null && !reusable) c.disconnect();
        }
    }

    // ---- stream URL resolution -------------------------------------------------
    // Player clients tried in order until one returns a direct audio URL.
    // (Verified live from the build VM; see project notes.)
    private static class Client {
        String name, version, ua, clientId;
        JSONObject extra;
        // v1.1.3 auth variant: "" = legacy auto, "cookie" =
        // SAPISIDHASH cookie only (InnerTune style for MUSIC),
        // "bearer" = OAuth bearer only, clean headers (yt-dlp /
        // ytmusicapi style: no Origin/X-Goog-AuthUser mixing).
        // Denny's v1.1.2 diag: ANDROID_MUSIC/IOS_MUSIC = HTTP 400
        // with bearer+Origin+X-Goog-AuthUser, while the same
        // request shape signed-out answers LOGIN_REQUIRED from
        // the VM — so the 400 is the auth/header combination,
        // and each combination now races as its own variant.
        String variant = "";
        String wireName = null; // v1.5.6 WEB_SAFARI -> wire "WEB"
        Client variantOf(String v) {
            Client c = new Client(name, version, ua, clientId, extra);
            c.variant = v;
            c.wireName = wireName;
            return c;
        }
        String wire() { return wireName == null ? name : wireName; }
        String label() {
            return variant == null || variant.isEmpty()
                    ? name : name + "(" + variant + ")";
        }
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
        // v1.1.2: VR 1.65.10 + visitorData answered OK in the VM
        // probe (1.60.19 was LOGIN_REQUIRED for music ATV) and its
        // URLs served a full non-music video past 90% with no pot=;
        // music ATV still walled from the datacenter VM, so VR is
        // preferred over IOS/ANDROID but below bearer MUSIC.
        list.add(new Client("ANDROID_VR", "1.65.10",
                "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
                "28",
                obj("deviceMake", "Oculus", "deviceModel", "Quest 3",
                    "osName", "Android", "osVersion", "12L", "androidSdkVersion", 32)));
        list.add(new Client("ANDROID_MUSIC", "8.39.42",
                "com.google.android.apps.youtube.music/8.39.42 (Linux; U; Android 14) gzip",
                "21",
                obj("osName", "Android", "osVersion", "14", "androidSdkVersion", 34)));
        list.add(new Client("IOS_MUSIC", "7.27.52",
                "com.google.ios.youtubemusic/7.27.52 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                "26",
                obj("deviceMake", "Apple", "deviceModel", "iPhone16,2",
                    "osName", "iPhone", "osVersion", "18.3.2.22D82")));
        // v1.1.2: WEB_REMIX player with Denny's cookie session
        // (the web client accepts SAPISIDHASH; native MUSIC
        // clients may ignore it) and TVHTML5 with the bearer
        // token. Only direct-url formats are used; signatureCipher
        // formats are skipped as before, status shows in diag.
        list.add(new Client("WEB_REMIX", "1.20250101.01.00",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/141.0.0.0 Safari/537.36",
                "67",
                obj()));
        // v1.2.2: VISIONOS (yt-dlp/NewPipe) direct URLs, no
        // po_token; VM probe 2026-12-17: MAe325dOhlo OK and
        // range 50%/90% = 206 signed-out (ANDROID_VR walled
        // 403 at 36% on Denny's phone even with pot=, because a
        // WEB BotGuard token never crosses to DroidGuard).
        list.add(new Client("VISIONOS", "1.02",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) "
                        + "AppleWebKit/605.1.15 (KHTML, like Gecko) "
                        + "Version/26.0 Safari/605.1.15",
                "101",
                obj("deviceMake", "Apple",
                    "deviceModel", "RealityDevice17,1",
                    "osName", "visionOS",
                    "osVersion", "26.5.23O471")));
        // v1.2.2: WEB/MWEB honour the WEB BotGuard GVS token.
        list.add(new Client("WEB", "2.20250101.01.00",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/141.0.0.0 Safari/537.36",
                "1", obj()));
        list.add(new Client("MWEB", "2.20250101.01.00",
                "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like "
                        + "Mac OS X) AppleWebKit/605.1.15 "
                        + "(KHTML, like Gecko) Version/17.0 "
                        + "Mobile/15E148 Safari/604.1",
                "2", obj()));
        // v1.5.6 (Prince Ali): yt-dlp web_safari -- Safari web
        // client is the one web shape that returns HLS formats.
        // Hunt-only for no-HLS songs, cookie+pot on Denny's phone.
        Client safari = new Client("WEB_SAFARI", "2.20250101.01.00",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) "
                        + "AppleWebKit/605.1.15 (KHTML, like Gecko) "
                        + "Version/17.4 Safari/605.1.15",
                "1",
                obj("osName", "Macintosh", "osVersion", "10_15_7",
                    "browserName", "Safari", "browserVersion", "17.4"));
        safari.wireName = "WEB";
        list.add(safari);
        list.add(new Client("TVHTML5", "7.20250101.00.00",
                "Mozilla/5.0 (SMART-TV; Linux; Tizen 6.0) "
                        + "AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Version/6.0 TV Safari/537.36",
                "7",
                obj()));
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
        public String clientLabel = "";
        public String userAgent = "";
        public long contentLength = -1;
        // v1.1.1 diagnostics / pool policy (never the URL itself):
        // hasPot = URL carries a poToken (pot=) parameter;
        // authenticatedMusic = MUSIC-client URL fetched WITH the
        // sign-in cookie/bearer actually sent; isHls = manifest.
        public boolean hasPot = false;
        public boolean authenticatedMusic = false;
        public boolean isHls = false;
        // v1.1.2: fetched with the device-code OAuth bearer token
        // (native MUSIC/TV auth) rather than the web cookie.
        public boolean bearerAuth = false;
        public String videoId = ""; // v1.5.1 chunk re-resolve
    }

    static boolean isMusicClient(String name) {
        return name != null && name.contains("MUSIC");
    }

    /** Authenticated candidate worth waiting/injecting late. */
    private static boolean isAuthVariant(Client c) {
        // v1.2.6: VISIONOS is the proven full-length path; the
        // race must wait for it instead of closing on fast IOS
        // (Denny v1.2.5: VISIONOS telat, fallback IOS 403 byte0).
        // v1.5.0: alternate resolve waits for EVERY wave-1
        // client (incl. ANDROID_VR), not just auth variants:
        // Denny v1.4.10 Prince Ali alt BEHX72PKmkk found but
        // tanpaHLS, pool IOS progressive walled 403 at 30%.
        if (resolvingAlternate && c != null) return true;
        return c != null && ("VISIONOS".equals(c.name)
                || (c.variant != null
                        && c.variant.contains("pot"))
                || isMusicClient(c.name)
                || "WEB_REMIX".equals(c.name)
                || c.name.startsWith("TVHTML5"));
    }

    /** True only if a real authenticated MUSIC URL is in the list. */
    public static boolean hasAuthenticatedMusic(List<Stream> list) {
        if (list == null) return false;
        for (Stream st : list) {
            if (st != null && st.authenticatedMusic
                    && isMusicClient(st.clientName)) return true;
        }
        return false;
    }

    private static boolean urlHasPot(String url) {
        if (url == null) return false;
        int frag = url.indexOf('#');
        String u = frag >= 0 ? url.substring(0, frag) : url;
        int q = u.indexOf('?');
        if (q < 0) return false;
        for (String part : u.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            String k = eq >= 0 ? part.substring(0, eq) : part;
            try {
                k = java.net.URLDecoder.decode(k, "UTF-8");
            } catch (Exception ignored) {}
            if ("pot".equals(k) && eq >= 0
                    && part.length() > eq + 1) return true;
        }
        return false;
    }

    // ---- v1.1.1 resolve diagnostics ------------------------------------
    // Compact, secret-free summary of the last resolve + first
    // preview-wall 403, shown in MainActivity's account sheet so
    // Denny can screenshot exactly what the phone/account did.
    // Client names, statuses, flags and byte offsets only: never
    // cookies, tokens or stream URLs.
    public interface LateMusicListener {
        /** Returns true if injected into the live chunk pool. */
        boolean onLateMusic(String videoId, List<Stream> streams);
    }

    public static volatile LateMusicListener lateMusicListener;

    private static final Object DIAG_LOCK = new Object();
    private static String diagVideoId = "";
    private static String diagClients = "belum ada";
    private static String diagPool = "-";
    private static String diagPrimary = "-";
    private static String diagLate = "";
    private static String diag403 = "belum ada";
    private static String diag403VideoId = "";
    private static boolean diagUseAuth = false;
    private static boolean diagAuthSent = false;
    private static boolean diagMusicUrl = false;
    private static boolean diagHlsMusic = false;
    private static boolean diagPrimaryPot = false;
    private static boolean diagBearer = false;
    private static volatile String currentPot = "";
    private static volatile String currentPotGvs = "";
    private static volatile String diagHlsDl = "belum ada";
    private static volatile String diagPlayerErr = "belum ada";
    private static volatile int diagPotPlayerLen = 0;
    private static volatile int diagPotGvsLen = 0;
    private static volatile String diagPotBinding = "-";

    // v1.29.26: snapshot kegagalan pemutaran terakhir.
    // Diag di atas selalu milik lagu TERAKHIR yang di-resolve/
    // diputar, jadi lagu yang gagal lalu otomatis lanjut ke
    // lagu berikutnya (mis. Your Idol) hilang dari diagnostik:
    // resolve lagu berikutnya menimpa diagVideoId/klien dan
    // loadAndPlay mengosongkan lastError. Snapshot ini dibekukan
    // PlayerService.failSkip SEBELUM pindah lagu, tidak ditimpa
    // lagu berikutnya yang berhasil, dan disimpan ke prefs
    // supaya tetap ada sesudah aplikasi ditutup/dibuka lagi.
    // Isinya sama kelasnya dengan diagSummary (judul/artis/
    // videoId publik, status klien, eror): tanpa cookie, token,
    // atau URL stream.
    private static final String PREF_LAST_FAILURE_DIAG =
            "lastPlaybackFailureDiag";
    private static String lastFailureSnapshot = "";
    private static boolean lastFailureLoaded = false;

    /** Satu resolve yang tercatat, untuk snapshot kegagalan:
     *  percobaan login lalu anonim (dan asal sebelum swap/
     *  alternatif) tidak saling menimpa sebelum dibekukan. */
    private static class DiagResolve {
        final String videoId;
        final String text;
        DiagResolve(String videoId, String text) {
            this.videoId = videoId;
            this.text = text;
        }
    }
    private static final java.util.ArrayDeque<DiagResolve>
            diagResolveHistory = new java.util.ArrayDeque<>();

    public static String diagSummary() {
        synchronized (DIAG_LOCK) {
            String current = currentDiagLocked();
            String failure = lastFailureSnapshotLocked();
            if (failure.isEmpty()) return current;
            // Snapshot kegagalan selalu ikut, walau diag di
            // atas sudah milik lagu berikutnya yang berhasil:
            // itulah bukti lagu yang gagal sebelum auto-lanjut.
            return current
                    + "\n\n--- Kegagalan pemutaran terakhir "
                    + "(tersimpan, tidak tertimpa lagu "
                    + "berikutnya) ---\n" + failure;
        }
    }

    /** Diag lagu terakhir yang di-resolve/diputar. DIAG_LOCK. */
    private static String currentDiagLocked() {
        if (diagVideoId.isEmpty() && diagPrimary.equals("-")) {
            return "Belum ada lagu diputar.";
        }
        StringBuilder b = new StringBuilder();
        b.append("Video: ").append(diagVideoId.isEmpty()
                ? "-" : diagVideoId).append('\n');
        b.append("Login dipakai: ").append(diagUseAuth ? "ya" : "tidak")
                .append(" | auth terkirim ke MUSIC: ")
                .append(diagAuthSent ? "ya" : "tidak").append('\n');
        b.append("poToken: ").append(PoToken.lastStatus)
                .append(" | player(videoId)=")
                .append(diagPotPlayerLen)
                .append(" gvs(").append(diagPotBinding)
                .append(")=").append(diagPotGvsLen)
                .append('\n');
        b.append("Cookie ada: ").append(cookieNamesPresent())
                .append('\n');
        b.append("Klien: ").append(diagClients).append('\n');
        b.append("Pool: ").append(diagPool).append('\n');
        b.append("Utama: ").append(diagPrimary)
                .append(" | pot=: ")
                .append(diagPrimaryPot ? "ada" : "tidak ada")
                .append('\n');
        b.append("Bearer login kode: ")
                .append(diagBearer ? "ada" : "tidak ada")
                .append(" | ");
        b.append("URL MUSIC login: ")
                .append(diagMusicUrl ? "ada" : "tidak ada")
                .append(" | HLS MUSIC login: ")
                .append(diagHlsMusic ? "ada" : "tidak ada");
        if (!diagLate.isEmpty()) {
            b.append('\n').append("MUSIC telat: ").append(diagLate);
        }
        b.append('\n').append("403 pertama: ").append(diag403);
        b.append('\n').append("Unduh HLS: ").append(diagHlsDl);
        b.append('\n').append("Eror player: ")
                .append(diagPlayerErr);
        return b.toString();
    }

    private static void recordResolve(String videoId, boolean useAuth,
                                      List<String> attempted,
                                      List<ClientResult> results,
                                      List<Stream> merged) {
        synchronized (DIAG_LOCK) {
            if (!videoId.equals(diag403VideoId)) {
                diag403 = "belum ada";
                diag403VideoId = "";
            }
            diagVideoId = videoId;
            diagUseAuth = useAuth;
            diagHlsDl = "belum ada";
            diagPlayerErr = "belum ada";
            diagLate = "";
            diagAuthSent = false;
            diagHlsMusic = false;
            StringBuilder b = new StringBuilder();
            java.util.Set<String> seen = new HashSet<>();
            for (String name : attempted) {
                if (!seen.add(name)) continue;
                ClientResult found = null;
                for (ClientResult r : results) {
                    if (r.client != null && name.equals(r.client.label())) {
                        found = r;
                        break;
                    }
                }
                if (b.length() > 0) b.append(", ");
                // v1.5.7 diag: ALT entries carry their own
                // outcome (ALT:tidak-ketemu / ALT:id+HLS);
                // appending "=telat" misread as a client.
                if (name.startsWith("ALT:")) {
                    b.append(name);
                    continue;
                }
                b.append(name).append('=');
                if (found == null) {
                    b.append("telat/tidak menjawab");
                } else {
                    // Shorten the two repeated reasons so the
                    // whole client list fits one screenshot.
                    b.append(found.statusDetail
                            .replace("Video ini tidak tersedia",
                                    "tidak tersedia")
                            .replace("Halaman perlu dimuat ulang.",
                                    "muat ulang")
                            .replace("Request contains an invalid"
                                    + " argument.", "argumen invalid"));
                    if (found.hlsPresent) b.append("+HLS");
                    if (found.audio.isEmpty()) {
                        b.append("(0 fmt)");
                    } else {
                        b.append("(");
                        for (int i = 0; i < found.audio.size();
                                i++) {
                            if (i > 0) b.append("/");
                            b.append(found.audio.get(i).itag);
                        }
                        b.append(")");
                    }
                }
            }
            for (ClientResult r : results) {
                if (r.authSent) diagAuthSent = true;
                if (r.authSent && r.hlsPresent
                        && r.client != null
                        && isMusicClient(r.client.name)) {
                    diagHlsMusic = true;
                }
            }
            diagClients = b.length() == 0 ? "belum ada" : b.toString();
            StringBuilder pb = new StringBuilder();
            if (merged != null) for (Stream st : merged) {
                if (pb.length() > 0) pb.append(", ");
                // v1.5.7 diag: variant label, not just client
                // name (pool IOS/140 x4 said nothing).
                pb.append(st.clientLabel != null
                                && !st.clientLabel.isEmpty()
                                ? st.clientLabel : st.clientName)
                        .append("/")
                        .append(st.isHls ? "HLS" : String.valueOf(st.itag));
            }
            diagPool = pb.length() == 0 ? "-" : pb.toString();
            diagBearer = false;
            for (ClientResult r : results) if (r.bearerSent) diagBearer = true;
            diagMusicUrl = hasAuthenticatedMusic(merged);
            if (merged != null && !merged.isEmpty()) {
                Stream first = merged.get(0);
                diagPrimary = first.clientLabel != null
                        && !first.clientLabel.isEmpty()
                        ? first.clientLabel
                        : first.clientName == null
                        || first.clientName.isEmpty()
                        ? "-" : first.clientName;
                diagPrimaryPot = first.hasPot;
            } else {
                diagPrimary = "-";
                diagPrimaryPot = false;
            }
            // v1.29.26: simpan resolve ini di riwayat kecil
            // supaya snapshot kegagalan bisa memuat SEMUA
            // percobaan lagu yang gagal (login lalu anonim,
            // asal lalu alternatif), bukan hanya resolve
            // terakhir yang kebetulan masih menempel di diag.
            String time = new java.text.SimpleDateFormat(
                    "HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date());
            diagResolveHistory.addLast(new DiagResolve(videoId,
                    "[" + time + "] videoId: " + videoId
                            + " | login dipakai: "
                            + (useAuth ? "ya" : "tidak")
                            + "\n  Klien: " + diagClients
                            + "\n  Pool: " + diagPool
                            + "\n  Utama: " + diagPrimary));
            while (diagResolveHistory.size() > 8) {
                diagResolveHistory.removeFirst();
            }
        }
    }

    /** Playback actually started with this stream (cache hits too). */
    public static void notePlaybackStart(String videoId, Stream stream,
                                         List<Stream> candidates,
                                         boolean candidatesUsedAuth) {
        if (stream == null) return;
        synchronized (DIAG_LOCK) {
            if (!videoId.equals(diagVideoId)) {
                // Started from preload/cache: no fresh client race
                // to report for this song, say so honestly.
                diagVideoId = videoId;
                diagHlsDl = "belum ada";
                diagPlayerErr = "belum ada";
                diagClients = "dari cache/preload";
                diagUseAuth = candidatesUsedAuth;
                diagAuthSent = hasAuthenticatedMusic(candidates);
                diagHlsMusic = false;
                if (candidates != null) {
                    for (Stream st : candidates) {
                        if (st != null && st.isHls
                                && st.authenticatedMusic) {
                            diagHlsMusic = true;
                        }
                    }
                }
                diagLate = "";
                if (!videoId.equals(diag403VideoId)) {
                    diag403 = "belum ada";
                    diag403VideoId = "";
                }
            }
            diagPrimary = stream.clientLabel != null
                    && !stream.clientLabel.isEmpty()
                    ? stream.clientLabel
                    : stream.clientName == null
                    || stream.clientName.isEmpty()
                    ? "-" : stream.clientName;
            diagPrimaryPot = stream.hasPot;
            diagMusicUrl = hasAuthenticatedMusic(candidates);
        }
    }

    /** First preview-wall refusal for a song; later ones are noise. */
    public static void noteChunk403(String videoId, long offset,
                                    long length, String clientName,
                                    boolean authenticatedMusic,
                                    String kind) {
        synchronized (DIAG_LOCK) {
            if (videoId != null && videoId.equals(diag403VideoId)
                    && !"belum ada".equals(diag403)) return;
            diag403VideoId = videoId == null ? "" : videoId;
            long pct = length > 0 ? offset * 100 / length : -1;
            diag403 = kind + " di byte " + offset
                    + (pct >= 0 ? " (" + pct + "%)" : "")
                    + ", klien " + (clientName == null
                            || clientName.isEmpty() ? "-" : clientName)
                    // v1.5.7 diag: flag also covers pot
                    // variants (IOS(pot) read as MUSIC login).
                    + (authenticatedMusic ? " (auth/pot)"
                            : " (tanpa auth/pot)");
        }
    }

    /** v1.2.5 HLS segment download progress for diagnostics. */
    public static void noteHlsDownload(String detail) {
        diagHlsDl = detail == null ? "-" : detail;
    }

    /** v1.2.5 MediaPlayer error codes for diagnostics. */
    public static void notePlayerError(int what, int extra) {
        diagPlayerErr = "what=" + what + " extra=" + extra;
    }

    private static void noteLateMusic(String videoId, String detail) {
        synchronized (DIAG_LOCK) {
            if (videoId.equals(diagVideoId) || diagVideoId.isEmpty()) {
                diagLate = detail;
                if (detail.contains("OK")) diagMusicUrl = true;
            }
        }
    }

    /** Snapshot tersimpan (prefs) dimuat sekali. DIAG_LOCK. */
    private static String lastFailureSnapshotLocked() {
        if (!lastFailureLoaded) {
            lastFailureLoaded = true;
            try {
                if (appContext != null) {
                    String saved = appContext
                            .getSharedPreferences(
                                    SettingsActivity.PREFS,
                                    android.content.Context
                                            .MODE_PRIVATE)
                            .getString(PREF_LAST_FAILURE_DIAG, "");
                    if (saved != null) {
                        lastFailureSnapshot = saved;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return lastFailureSnapshot == null
                ? "" : lastFailureSnapshot;
    }

    private static String diagSongLine(String label, Song s) {
        String artist = s.displayArtist != null
                && !s.displayArtist.isEmpty()
                ? s.displayArtist : s.artist;
        StringBuilder b = new StringBuilder();
        b.append(label).append(": ")
                .append(s.title == null || s.title.isEmpty()
                        ? "-" : s.title)
                .append(" — ")
                .append(artist == null || artist.isEmpty()
                        ? "-" : artist)
                .append('\n');
        b.append("videoId: ")
                .append(s.videoId == null || s.videoId.isEmpty()
                        ? "-" : s.videoId);
        if (s.album != null && !s.album.isEmpty()) {
            b.append(" | album: ").append(s.album);
        }
        b.append(" | durasi: ").append(s.durationSec)
                .append(" dtk");
        b.append(" | tipe: ")
                .append(s.musicVideoType == null
                        || s.musicVideoType.isEmpty()
                        ? "-" : s.musicVideoType);
        b.append(" | swap audio pending: ")
                .append(s.audioSwapPending ? "ya" : "tidak");
        b.append(" | explicit: ")
                .append(s.explicit ? "ya" : "tidak");
        return b.toString();
    }

    /**
     * Bekukan diagnostik lagu yang baru saja gagal total,
     * SEBELUM antrean lanjut ke lagu berikutnya (v1.29.26,
     * Your Idol): sesudah auto-lanjut, diag biasa sudah milik
     * lagu berikutnya dan eror lagu gagal terhapus, jadi tanpa
     * snapshot ini penyebabnya tidak bisa dibaca lagi di
     * Pengaturan > Diagnostik > Diagnostik pemutaran.
     *
     * origin = lagu asal sebelum swap audio/alternatif (boleh
     * null/sama): videoId asalnya ikut disimpan, dan hasil
     * klien kedua videoId diambil dari riwayat resolve.
     * Hasil klien lagu LAIN tidak pernah ditempelkan sebagai
     * bukti lagu ini: bila lagu gagal tidak pernah di-resolve
     * (mis. gagal di gerbang swap audio sebelum resolve
     * stream), itu ditulis apa adanya.
     */
    public static void capturePlaybackFailure(Song failed,
                                              Song origin,
                                              String error) {
        Song song = failed != null ? failed : origin;
        if (song == null) return;
        if (origin != null && origin.videoId != null
                && origin.videoId.equals(song.videoId)) {
            origin = null;
        }
        synchronized (DIAG_LOCK) {
            StringBuilder b = new StringBuilder();
            b.append("Waktu gagal: ")
                    .append(new java.text.SimpleDateFormat(
                            "yyyy-MM-dd HH:mm:ss z",
                            java.util.Locale.US)
                            .format(new java.util.Date()))
                    .append('\n');
            b.append(diagSongLine("Lagu gagal", song))
                    .append('\n');
            if (origin != null) {
                b.append(diagSongLine(
                        "Asal sebelum swap/alternatif", origin))
                        .append('\n');
            }
            b.append("Eror: ")
                    .append(error == null || error.isEmpty()
                            ? "-" : error.replace('\n', ' '))
                    .append('\n');
            java.util.List<DiagResolve> matches =
                    new ArrayList<>();
            for (DiagResolve r : diagResolveHistory) {
                if (r.videoId.equals(song.videoId)
                        || (origin != null
                                && r.videoId.equals(
                                        origin.videoId))) {
                    matches.add(r);
                }
            }
            if (matches.isEmpty()) {
                b.append("Hasil klien: tidak ada resolve "
                        + "stream untuk videoId ini di sesi "
                        + "ini (gagal sebelum resolve, dari "
                        + "cache/preload/unduhan, atau resolve "
                        + "sesi sebelumnya)");
            } else {
                b.append("Hasil klien (")
                        .append(matches.size())
                        .append(" resolve terakhir lagu ini):");
                int from = Math.max(0, matches.size() - 4);
                for (int i = from; i < matches.size(); i++) {
                    b.append('\n').append(matches.get(i).text);
                }
            }
            boolean diagIsThisSong =
                    song.videoId != null
                            && (song.videoId.equals(diagVideoId)
                                    || (origin != null
                                            && origin.videoId
                                                    .equals(
                                                            diagVideoId)));
            if (diagIsThisSong) {
                // 403/HLS/eror player hanya ditempel bila
                // diag terakhir memang milik lagu ini.
                b.append("\nKeadaan terakhir lagu ini: "
                        + "klien ").append(diagClients)
                        .append(" | pool ").append(diagPool)
                        .append(" | utama ").append(diagPrimary)
                        .append("\n403 pertama: ").append(diag403)
                        .append(" | unduh HLS: ")
                        .append(diagHlsDl)
                        .append(" | eror player: ")
                        .append(diagPlayerErr);
                if (!diagLate.isEmpty()) {
                    b.append(" | MUSIC telat: ")
                            .append(diagLate);
                }
            } else if (!diagVideoId.isEmpty()) {
                b.append("\nDiag klien terakhir milik "
                        + "videoId lain (")
                        .append(diagVideoId)
                        .append("), tidak dipakai sebagai "
                                + "bukti lagu ini.");
            }
            lastFailureSnapshot = b.toString();
            lastFailureLoaded = true;
        }
        // Tulis prefs di luar DIAG_LOCK (apply asinkron).
        try {
            if (appContext != null) {
                appContext.getSharedPreferences(
                                SettingsActivity.PREFS,
                                android.content.Context
                                        .MODE_PRIVATE)
                        .edit()
                        .putString(PREF_LAST_FAILURE_DIAG,
                                lastFailureSnapshot)
                        .apply();
            }
        } catch (Throwable ignored) {}
    }

    private static volatile String visitorData = "";
    private static volatile long visitorDataAtMs = 0;
    private static final Object visitorDataLock = new Object();

    /** Cached visitorData without any network call ("" if none yet). */
    private static String cachedVisitorData() {
        return visitorData != null && !visitorData.isEmpty()
                && !"null".equals(visitorData)
                && System.currentTimeMillis() - visitorDataAtMs < 6 * 3600 * 1000L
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
    /** Warm the visitorData cache at app start (unlocks ANDROID_VR). */
    public static void prefetchVisitorData() {
        CLIENT_POOL.execute(() -> fetchVisitorData(false));
    }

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
                    String fresh = rc.optString("visitorData");
                    // Nilai baik tidak ditimpa kosong/"null" (H16).
                    if (fresh != null && fresh.length() >= 8
                            && !"null".equals(fresh)) {
                        visitorData = fresh;
                        visitorDataAtMs = System.currentTimeMillis();
                    }
                }
            }
        } catch (Exception ignored) {}
        return visitorData;
    }

    /**
     * SAPISIDHASH Authorization for the cookie session, or "" if none.
     * v1.1.1: the hash input origin MUST match the request origin.
     * Auth.authHeadersJson hashes https://music.youtube.com (the
     * YouTube Music web session Denny logged into); this helper used
     * to hash https://www.youtube.com while the player request also
     * went to www, so MUSIC clients never saw a music-origin
     * authenticated request. Default is now the music origin, which
     * is also correct for postYtm's music.youtube.com endpoint.
     */
    /** Named-cookie hash auth, e.g. SAPISID3PHASH. "" if absent. */
    private static String hashAuth(String cookie, String cookieName,
                                   String scheme, String origin) {
        try {
            for (String part : cookie.split(";")) {
                String t = part.trim();
                int eq = t.indexOf('=');
                if (eq <= 0) continue;
                if (!t.substring(0, eq).trim().equals(cookieName)) {
                    continue;
                }
                String sid = t.substring(eq + 1).trim();
                if (sid.isEmpty()) return "";
                long ts = System.currentTimeMillis() / 1000;
                MessageDigest md = MessageDigest.getInstance("SHA-1");
                byte[] digest = md.digest(
                        (ts + " " + sid + " " + origin)
                                .getBytes(StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder();
                for (byte b : digest) {
                    hex.append(String.format("%02x", b));
                }
                return scheme + " " + ts + "_" + hex;
            }
        } catch (Exception ignored) {}
        return "";
    }

    /** v1.1.6: modern combined header, all available schemes. */
    private static String combinedHashAuth(String cookie, String origin) {
        StringBuilder b = new StringBuilder();
        String[][] schemes = {{"SAPISID","SAPISIDHASH"},
            {"__Secure-1PAPISID","SAPISID1PHASH"},
            {"__Secure-3PAPISID","SAPISID3PHASH"}};
        for (String[] sc : schemes) {
            String h = hashAuth(cookie, sc[0], sc[1], origin);
            if (!h.isEmpty()) {
                if (b.length() > 0) b.append(' ');
                b.append(h);
            }
        }
        return b.toString();
    }

    private static String cookieNamesPresent() {
        if (authCookie == null || authCookie.isEmpty()) return "tidak ada";
        String[] want = {"SAPISID","__Secure-1PAPISID",
            "__Secure-3PAPISID","SID","HSID","SSID","APISID",
            "__Secure-1PSID","__Secure-3PSID"};
        StringBuilder b = new StringBuilder();
        for (String w : want) {
            if (!Auth.cookieValue(authCookie, w).isEmpty()) {
                if (b.length() > 0) b.append(',');
                b.append(w);
            }
        }
        return b.length() == 0 ? "tidak ada yg dikenal" : b.toString();
    }

    private static String sapisidHashAuth() {
        return sapisidHashAuth("https://music.youtube.com");
    }

    private static String sapisidHashAuth(String origin) {
        // Skema per cookie benar (mega#5); origin pemanggil
        // tetap dihormati lewat combinedHashAuth di bawah.
        try {
            if (authCookie == null || authCookie.isEmpty()) return "";
            if ("https://music.youtube.com".equals(origin)) {
                return Auth.combinedHashAuth(authCookie);
            }
            StringBuilder b = new StringBuilder();
            String[][] schemes = {{"SAPISID", "SAPISIDHASH"},
                    {"__Secure-1PAPISID", "SAPISID1PHASH"},
                    {"__Secure-3PAPISID", "SAPISID3PHASH"}};
            for (String[] sc : schemes) {
                String h = hashAuth(authCookie, sc[0], sc[1], origin);
                if (!h.isEmpty()) {
                    if (b.length() > 0) b.append(' ');
                    b.append(h);
                }
            }
            return b.toString();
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
    private static final int PLAYER_READ_MS = 8000;
    private static final long WAVE_DEADLINE_MS = 6000;
    private static final long SUCCESS_GRACE_MS = 250;
    /**
     * Max extra wait for MUSIC clients after any success before the
     * race closes (v1.1.0). v1.1.1: MUSIC answers after this cap are
     * injected into the live pool/cache instead of discarded; see
     * raceWave for the tradeoff vs waiting for the full deadline.
     */
    private static final long MUSIC_WAIT_CAP_MS = 2500;
    /** Cap tried candidates: each prepare can hang seconds on 4G. */
    static final int MAX_CANDIDATES = 6;

    private static volatile boolean resolvingAlternate = false;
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
        // v1.1.1 diagnostics: statusDetail is e.g. OK, LOGIN_REQUIRED,
        // HTTP 403, error jaringan. No URLs/tokens ever recorded.
        String statusDetail = "tidak menjawab";
        boolean hlsPresent = false;
        boolean authSent = false;
        boolean bearerSent = false;
        String title="", author=""; int durationSec=0;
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
        List<String> attempted = new ArrayList<>();
        String vd = cachedVisitorData();
        if (vd.isEmpty() && !quick) {
            // v1.1.2: ANDROID_VR needs visitorData (VM probe:
            // LOGIN_REQUIRED without, OK with). Prefetched at app
            // start; this bounded fetch only runs when that missed.
            vd = fetchVisitorData(false);
        }
        // v1.1.6: mint BotGuard poToken bound to videoId (cached
        // minter in hidden WebView; first mint slower). Bounded.
        currentPot = "";
        currentPotGvs = "";
        if (!quick && appContext != null) {
            // Player token is content-bound (videoId); the GVS
            // token appended to stream URLs is session-bound
            // (visitorData). Minter is cached, second mint fast.
            currentPot = PoToken.mint(appContext, videoId, 12000);
            // v1.2.2 audit: GVS token binds to the 11-char
            // visitor ID inside visitorData (yt-dlp
            // bind_to_visitor_id), NOT the full blob we minted
            // against before; and a WEB token is only honoured
            // by WEB-family clients (never ANDROID_VR/IOS).
            String visitorId = visitorIdOf(vd);
            diagPotBinding = visitorId.isEmpty()
                    ? "visitorData" : "visitorId";
            if (!currentPot.isEmpty() && !vd.isEmpty()) {
                currentPotGvs = PoToken.mint(appContext,
                        visitorId.isEmpty() ? vd : visitorId, 4000);
            }
            if (currentPotGvs.isEmpty()) currentPotGvs = currentPot;
            diagPotPlayerLen = currentPot.length();
            diagPotGvsLen = currentPotGvs.length();
        }
        List<Client> wave1 = new ArrayList<>();
        // v1.0.10: when signed in, IOS_MUSIC races in wave 1 too.
        // Before, it only ran in wave 2 if every wave-1 client
        // failed, so authenticated MUSIC-client URLs were never
        // fetched while a signed-out URL won prepare — and signed-out
        // googlevideo URLs are cut off part-way through the song
        // (403 beyond ~1MiB in the 2026-12-16 VM probe; Denny heard
        // every song stop at about half and skip to the next).
        if (useAuth) {
            // v1.1.3: race auth variants (see Client.variant).
            // Cookie MUSIC (InnerTune), clean-bearer MUSIC/TV
            // (yt-dlp), bearer WEB_REMIX (ytmusicapi OAuth),
            // plus signed-out VR/IOS/ANDROID fallbacks.
            // v1.1.4 bisect race: v1.1.3 diag showed ALL auth
            // variants HTTP 400 INVALID_ARGUMENT while signed-out
            // VR/IOS/ANDROID (same context) were OK. Common factor
            // vs working browse (postYtm): player auth requests
            // carried anonymous visitorData (fetchVisitorDataLocked
            // sends NO auth headers) in context + X-Goog-Visitor-Id,
            // plus playbackContext/utcOffset. ytmusicapi notes OAuth
            // tokens are rejected 400 since 2025-08-29; cookie is
            // the working auth. Each variant drops one suspect and
            // is labelled in diagnostics so Denny's screenshot
            // identifies the winner:
            //  cookie-web   WEB_REMIX exact postYtm shape (browse
            //               works with cookie; player may too)
            //  cookie-novis MUSIC cookie, no visitorData/header
            //  cookie-min   minimal context, no playback/utc/extra
            //  cookie-3p    SAPISID3PHASH (__Secure-3PAPISID)
            //  bearer-novis bearer without visitorData
            // v1.1.6: SAPISIDHASH alone = 400 on MUSIC, 3P alone
            // = LOGIN_REQUIRED (shape accepted, auth unrecognized);
            // try combined 1P+3P(+SAPISIDHASH) modern header.
            String[][] spec = {
                    // v1.2.6 (BitChord/ByteBeat research): few
                    // proven clients, not 17 parallel on 4G.
                    // ANDROID_MUSIC 8.39.42 plain = BitChord's
                    // first client, bypasses po_token wall.
                    {"VISIONOS", ""},
                    {"ANDROID_MUSIC", "plain"},
                    {"ANDROID_MUSIC", "cookie-combined"},
                    {"WEB_REMIX", "cookie-web-pot"},
                    {"ANDROID_VR", ""},
                    {"IOS", "pot"}};
            for (String[] sp : spec) {
                Client base = byName(all, sp[0]);
                if (base == null) continue;
                Client c = sp[1].isEmpty() ? base : base.variantOf(sp[1]);
                wave1.add(c);
                attempted.add(c.label());
            }
        } else {
            String[][] spec2 = {{"VISIONOS",""},
                    {"ANDROID_MUSIC","plain"},
                    {"WEB_REMIX","cookie-web-pot"},
                    {"ANDROID_VR",""},{"IOS","pot"}};
            for (String[] sp : spec2) {
                Client base = byName(all, sp[0]);
                if (base == null) continue;
                Client c = sp[1].isEmpty() ? base : base.variantOf(sp[1]);
                wave1.add(c); attempted.add(c.label());
            }
        }
        List<ClientResult> results = raceWave(wave1, all, videoId, useAuth, vd);
        // v1.3.4 HLS hunt: Denny v1.3.3 Prince Ali
        // (toMGNHMrP94) VISIONOS UNPLAYABLE, IOS(pot)=OK
        // WITHOUT +HLS, pool IOS/140,139,251 walled 403 at
        // 30%. Same song in v1.2.7 IOS(pot)=OK+HLS and HLS
        // downloaded 41/41. VM probe 2026-12-17: IOS plain,
        // IOS+visitorData, ANDROID, WEB, MWEB all answer
        // without hlsManifestUrl for this song right now, so
        // manifest presence is server-side intermittent
        // (poToken/session dependent), not a parsing bug:
        // hlsPresent is set straight from streamingData.
        // When wave 1 yields only walled progressive (no
        // HLS anywhere), hunt the manifest on other clients
        // + one IOS(pot) retry BEFORE playing progressive.
        // All hunt results are collected (no early race
        // close), and mergeCandidates already puts any HLS
        // first / HLS-only, so a found manifest can never
        // be buried behind progressive again.
        if (anyOk(results) && !anyHls(results)) {
            // v1.5.0: hunt covers ALL clients, incl. VISIONOS,
            // ANDROID_MUSIC and WEB_REMIX(pot) which wave 1 may
            // have closed before hearing from. VM probe
            // 2026-12-17 BEHX72PKmkk + toMGNHMrP94: no client
            // returns hlsManifestUrl signed-out right now
            // (VISIONOS/VR/WEB/MWEB/WEB_REMIX UNPLAYABLE,
            // IOS/ANDROID OK progressive only, MUSIC/TV
            // LOGIN_REQUIRED, TV embedded 403) — manifest
            // presence is server-intermittent, so for the
            // alternate we also retry IOS(pot)/IOS(plain)
            // once more below before giving up on HLS.
            String[][] hunt = {
                    // v1.5.8 Prince Ali: params PLAYER_PARAMS
                    // lama ANDROID_TESTSUITE ("2AMB", yt-dlp)
                    // belum pernah dicoba di klien lain. Probe
                    // VM 2026-12-18 signed-out toMGNHMrP94,
                    // 5x konsisten: IOS+2AMB OK+HLS, range
                    // 90%/ujung 206, unduh penuh itag140
                    // 3.394.946/3.394.946 byte; ANDROID+2AMB
                    // OK progressive full 206. Tanpa params
                    // URL kena dinding 403 di 1MiB. Hanya di
                    // hunt no-HLS ini, lagu ber-HLS tak disentuh.
                    {"IOS", "plain-params-hls"},
                    {"ANDROID", "plain-params-hls"},
                    {"VISIONOS", "plain-hls"},
                    {"IOS", "plain-hls"},
                    {"IOS", "pot-hls"},
                    {"IOS_MUSIC", "plain-hls"},
                    {"ANDROID_MUSIC", "plain-hls"},
                    {"ANDROID", "plain-hls"},
                    {"ANDROID_VR", "plain-hls"},
                    {"WEB_REMIX", "cookie-web-pot-hls"},
                    {"TVHTML5", "plain-hls"},
                    {"TVHTML5_SIMPLY_EMBEDDED_PLAYER", "plain-hls"},
                    {"WEB", "plain-hls"},
                    {"MWEB", "plain-hls"},
                    // v1.5.6 Prince Ali tuntas: jalur belum dicoba
                    {"WEB_SAFARI", "cookie-web-pot-hls"},
                    {"WEB", "cookie-web-pot-hls"},
                    {"MWEB", "cookie-web-pot-hls"},
                    {"ANDROID", "pot-hls"},
                    {"ANDROID_VR", "pot-hls"},
                    // v1.5.7 Prince Ali, jalur belum dicoba
                    // (screenshot v1.5.6: hanya IOS/ANDROID OK
                    // progressive, 403 byte 1048576/30%):
                    // TV embedded tanpa thirdParty.embedUrl
                    // = HTTP 403 PERMISSION_DENIED; bentuk
                    // yt-dlp tv_embedded mewajibkan field itu.
                    {"TVHTML5_SIMPLY_EMBEDDED_PLAYER",
                            "plain-embed-hls"},
                    // WEB/WEB_SAFARI cookie+pot selama ini
                    // request ke www tapi SAPISIDHASH di-hash
                    // untuk origin music (Auth.ORIGIN) +
                    // visitorData anonim ikut karena pot;
                    // bentuk benar: hash www, tanpa vd anonim.
                    {"WEB_SAFARI", "cookie-web-pot-novis-www-hls"},
                    {"WEB", "cookie-web-pot-novis-www-hls"},
                    // WEB_REMIX cookie+pot tanpa vd anonim
                    // (cookie-web tanpa pot dan cookie-web-pot
                    // dengan vd dua-duanya UNPLAYABLE).
                    {"WEB_REMIX", "cookie-web-pot-novis-hls"},
                    // MUSIC plain=LOGIN_REQUIRED, auth=400;
                    // plain+pot tanpa auth belum dicoba.
                    {"ANDROID_MUSIC", "plain-pot-hls"},
                    {"IOS_MUSIC", "plain-pot-hls"},
                    {"VISIONOS", "pot-hls"}};
            List<Future<ClientResult>> huntFutures =
                    new ArrayList<>();
            final String huntVd = vd;
            for (String[] sp : hunt) {
                Client base = byName(all, sp[0]);
                if (base == null) continue;
                final Client c = base.variantOf(sp[1]);
                attempted.add(c.label());
                final int pref = all.indexOf(base);
                huntFutures.add(CLIENT_POOL.submit(() ->
                        resolveOneClient(c, pref, videoId,
                                useAuth, huntVd)));
            }
            for (Future<ClientResult> f : huntFutures) {
                try {
                    ClientResult r = f.get(
                            PLAYER_CONNECT_MS + PLAYER_READ_MS + 4000,
                            TimeUnit.MILLISECONDS);
                    if (r != null) results.add(r);
                } catch (Exception ignored) {}
            }
            // v1.5.0 alternate-only second hunt round: IOS is
            // the client that has actually returned +HLS for
            // Prince Ali on Denny's phone (v1.2.7, 41/41
            // segments) and manifest presence flips between
            // requests, so retry IOS(pot)+IOS(plain)+VISIONOS
            // once before accepting walled progressive.
            if (resolvingAlternate && !anyHls(results)) {
                String[][] retry = {
                        {"IOS", "pot-hls2"},
                        {"IOS", "plain-hls2"},
                        {"VISIONOS", "plain-hls2"},
                        {"ANDROID_VR", "plain-hls2"}};
                List<Future<ClientResult>> retryFutures =
                        new ArrayList<>();
                for (String[] sp : retry) {
                    Client base = byName(all, sp[0]);
                    if (base == null) continue;
                    final Client c = base.variantOf(sp[1]);
                    attempted.add(c.label());
                    final int pref = all.indexOf(base);
                    retryFutures.add(CLIENT_POOL.submit(() ->
                            resolveOneClient(c, pref, videoId,
                                    useAuth, huntVd)));
                }
                for (Future<ClientResult> f : retryFutures) {
                    try {
                        ClientResult r = f.get(
                                PLAYER_CONNECT_MS + PLAYER_READ_MS
                                        + 4000,
                                TimeUnit.MILLISECONDS);
                        if (r != null) results.add(r);
                    } catch (Exception ignored) {}
                }
            }
        }
        // v1.5.4 fresh-session hunt, ONLY for no-HLS songs
        // (Prince Ali): Denny v1.5.3 ALT tidak-ketemu, pool IOS
        // progressive, 403 at 30%. VM probe 2026-12-18 both
        // toMGNHMrP94 + BEHX72PKmkk, all clients signed-out:
        // only IOS 20.10.4+visitorData OK (no HLS, wall past
        // ~1MiB); newest client versions are WORSE (IOS 21.26.4
        // OK but 0 direct URLs, ANDROID 21.26.364 LOGIN_REQUIRED,
        // WEB_REMIX 1.20260707 UNPLAYABLE, VISIONOS 1.02 still
        // UNPLAYABLE for this song, ANDROID_MUSIC 7.27.52
        // LOGIN_REQUIRED) so client versions stay. Remaining
        // lever on Denny's phone: a brand-new visitorData with
        // poTokens minted bound to THAT visitorId (cached vd is
        // up to 6h old), tried on IOS/IOS_MUSIC pot, ANDROID_MUSIC
        // bearer, WEB_REMIX cookie+pot, VISIONOS/VR plain.
        // Isolated to no-HLS songs; fallback pool unchanged.
        if (!quick && anyOk(results) && !anyHls(results)) {
            try {
                String freshVd = fetchVisitorData(true);
                if (freshVd != null && !freshVd.isEmpty()
                        && appContext != null) {
                    String freshPot = PoToken.mint(appContext,
                            videoId, 12000);
                    String freshVisitorId = visitorIdOf(freshVd);
                    String freshGvs = freshPot.isEmpty() ? ""
                            : PoToken.mint(appContext,
                                    freshVisitorId.isEmpty()
                                            ? freshVd
                                            : freshVisitorId, 4000);
                    if (!freshPot.isEmpty()) {
                        currentPot = freshPot;
                        currentPotGvs = freshGvs.isEmpty()
                                ? freshPot : freshGvs;
                        diagPotPlayerLen = currentPot.length();
                        diagPotGvsLen = currentPotGvs.length();
                        diagPotBinding = "fresh-visitorId";
                    }
                    // v1.5.7: varian fresh lama terbukti cacat
                    // di screenshot v1.5.6 (IOS_MUSIC pot-fresh
                    // dan ANDROID_MUSIC bearer-fresh = HTTP 400:
                    // auth + visitorData anonim, faktor yang
                    // sama sejak v1.1.4; WEB_SAFARI fresh salah
                    // origin hash). Diganti bentuk novis+pot /
                    // hash-www yang belum dicoba, bukan diulang.
                    String[][] fresh = {
                            {"IOS", "pot-fresh"},
                            {"IOS_MUSIC", "bearer-pot-novis-fresh"},
                            {"ANDROID_MUSIC",
                                    "bearer-pot-novis-fresh"},
                            {"WEB_REMIX", "cookie-web-pot-fresh"},
                            {"VISIONOS", "plain-fresh"},
                            {"ANDROID_VR", "plain-fresh"},
                            {"WEB_SAFARI",
                                    "cookie-web-pot-novis-www-fresh"}};
                    List<Future<ClientResult>> freshFutures =
                            new ArrayList<>();
                    for (String[] sp : fresh) {
                        Client base = byName(all, sp[0]);
                        if (base == null) continue;
                        final Client c = base.variantOf(sp[1]);
                        attempted.add(c.label());
                        final int pref = all.indexOf(base);
                        final String fvd = freshVd;
                        freshFutures.add(CLIENT_POOL.submit(() ->
                                resolveOneClient(c, pref, videoId,
                                        useAuth, fvd)));
                    }
                    for (Future<ClientResult> f : freshFutures) {
                        try {
                            ClientResult r = f.get(
                                    PLAYER_CONNECT_MS
                                            + PLAYER_READ_MS + 4000,
                                    TimeUnit.MILLISECONDS);
                            if (r != null) results.add(r);
                        } catch (Exception ignored) {}
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (!anyOk(results) && !quick) {
            // Slow path only now: fresh visitorData can unlock ANDROID_VR
            // when the plain clients are refused (bot check / gate).
            // Fetch it in parallel with the wave-2 race, not before it.
            Future<String> vdFuture =
                    CLIENT_POOL.submit(() -> fetchVisitorData(true));
            List<Client> wave2 = new ArrayList<>();
            Client iosMusic = byName(all, "IOS_MUSIC");
            if (iosMusic != null) { wave2.add(iosMusic); attempted.add("IOS_MUSIC"); }
            Client tv = byName(all, "TVHTML5_SIMPLY_EMBEDDED_PLAYER");
            if (tv != null) {
                wave2.add(tv);
                attempted.add("TVHTML5_SIMPLY_EMBEDDED_PLAYER");
            }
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
                    attempted.add("ANDROID_VR");
                    results.addAll(raceWave(retry, all, videoId, useAuth, freshVd));
                }
            }
        }
        // v1.4.4: ALT fallback never triggered/logged for Prince
        // Ali (diag v1.4.3: progressive pool, 403 30%, no ALT).
        // Causes: searchAlternate single best with score>=100
        // (exact title 100 - artist mismatch 50 + duration 40
        // = 90, rejected), only one candidate tried, and ALT
        // logged only on success. Now: try up to 3 alternates,
        // log every outcome in attempted (shows in Klien diag).
        if (!quick && anyOk(results) && !anyHls(results)
                && !resolvingAlternate) {
            String t = "", a = ""; int dur = 0;
            for (ClientResult r : results) {
                if (!r.title.isEmpty()) {
                    t = r.title; a = r.author; dur = r.durationSec;
                    break;
                }
            }
            if (t.isEmpty()) {
                attempted.add("ALT:tanpa-judul");
            } else {
                List<Song> alts = searchAlternates(t, a, videoId, dur);
                if (alts.isEmpty()) attempted.add("ALT:tidak-ketemu");
                for (Song alt : alts) {
                    if (alt == null || alt.videoId.isEmpty()
                            || alt.videoId.equals(videoId)) continue;
                    resolvingAlternate = true;
                    try {
                        List<Stream> altStreams =
                                resolveStreamCandidates(
                                        alt.videoId, useAuth, false);
                        boolean altHls = false;
                        for (Stream st : altStreams) {
                            if (st.isHls) altHls = true;
                        }
                        attempted.add("ALT:" + alt.videoId
                                + (altHls ? "+HLS" : "-tanpaHLS"));
                        if (altHls) {
                            recordResolve(videoId, useAuth,
                                    attempted, results, altStreams);
                            return altStreams;
                        }
                    } finally { resolvingAlternate = false; }
                }
            }
        }
        List<Stream> merged = mergeCandidates(results, useAuth);
        // Preload (quick) resolves the NEXT song in the background;
        // recording it would overwrite the current song's summary
        // before Denny can screenshot a stall. notePlaybackStart
        // covers the cache-hit start instead.
        if (!quick) {
            recordResolve(videoId, useAuth, attempted, results, merged);
        }
        return merged;
    }

    private static Client byName(List<Client> all, String name) {
        for (Client c : all) if (c.name.equals(name)) return c;
        return null;
    }

    private static boolean anyOk(List<ClientResult> results) {
        for (ClientResult r : results) if (r.ok()) return true;
        return false;
    }

    private static boolean anyHls(List<ClientResult> results) {
        for (ClientResult r : results) if (r.hls != null) return true;
        return false;
    }

    /**
     * Race one wave of clients in parallel. Returns as soon as one client
     * succeeded and a short grace window for the others has passed, when
     * every client answered, or at the wave deadline — whichever is first.
     *
     * v1.1.1 late-MUSIC injection (chosen over waiting for MUSIC up to
     * the full wave deadline): waiting would hold every song start at
     * the spinner for up to WAVE_DEADLINE_MS whenever a MUSIC client
     * is slow on 4G, which is exactly the "macet-macet" Denny reported
     * in v1.1.0. Instead playback starts from the first success (MUSIC
     * still gets MUSIC_WAIT_CAP_MS to win preference), and a MUSIC
     * client that answers after the race has closed is NOT discarded:
     * a watcher thread hands its URLs to lateMusicListener, which
     * injects them at the front of the live chunk pool and into the
     * cache. The preview wall is ~60s into a song, so a MUSIC answer
     * a few seconds late still arrives long before it is needed.
     * Tradeoff: if the MUSIC format's itag/length does not match the
     * playing pool, injection into the live pool is refused and only
     * the cache is upgraded (the next resolve/refresh then starts
     * from MUSIC). Signed-out races never wait for or inject MUSIC,
     * so signed-out playback speed is unchanged.
     */
    private static List<ClientResult> raceWave(List<Client> wave, List<Client> all,
                                               String videoId, boolean useAuth,
                                               String vd) {
        List<ClientResult> results = new ArrayList<>();
        if (wave.isEmpty()) return results;
        List<Future<ClientResult>> futures = new ArrayList<>();
        for (Client cl : wave) {
            int pref = all.indexOf(cl);
            if (pref < 0) {
                Client base = byName(all, cl.name);
                pref = base == null ? 99 : all.indexOf(base);
            }
            final int prefFinal = pref;
            futures.add(CLIENT_POOL.submit(
                    () -> resolveOneClient(cl, prefFinal, videoId, useAuth, vd)));
        }
        long start = System.currentTimeMillis();
        long firstSuccessAt = -1;
        long anySuccessAt = -1;
        boolean anySuccess = false;
        boolean[] collected = new boolean[wave.size()];
        int remaining = wave.size();
        while (remaining > 0) {
            int musicRemaining = 0;
            if (useAuth) {
                for (int i = 0; i < wave.size(); i++) {
                    if (!collected[i] && isAuthVariant(wave.get(i))) {
                        musicRemaining++;
                    }
                }
            }
            if (firstSuccessAt < 0 && anySuccess && musicRemaining == 0) {
                firstSuccessAt = System.currentTimeMillis();
            }
            long limit = start + WAVE_DEADLINE_MS;
            if (anySuccessAt > 0) {
                limit = Math.min(limit, anySuccessAt + MUSIC_WAIT_CAP_MS);
            }
            if (firstSuccessAt > 0) {
                limit = Math.min(limit, firstSuccessAt + SUCCESS_GRACE_MS);
            }
            if (System.currentTimeMillis() >= limit) break;
            boolean progressed = false;
            for (int i = 0; i < wave.size(); i++) {
                if (collected[i] || !futures.get(i).isDone()) continue;
                collected[i] = true;
                remaining--;
                progressed = true;
                try {
                    ClientResult r = futures.get(i).get();
                    if (r != null) {
                        results.add(r);
                        if (r.ok()) {
                            anySuccess = true;
                            if (anySuccessAt < 0) {
                                anySuccessAt = System.currentTimeMillis();
                            }
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (remaining == 0) break;
            if (!progressed) {
                try { Thread.sleep(15); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        // Watch late MUSIC answers instead of discarding them.
        if (useAuth) {
            for (int i = 0; i < wave.size(); i++) {
                if (collected[i] || !isAuthVariant(wave.get(i))) {
                    continue;
                }
                final Future<ClientResult> late = futures.get(i);
                final String clientName = wave.get(i).label();
                CLIENT_POOL.execute(() -> {
                    try {
                        // Generous: a bearer-token refresh inside
                        // Auth can block a MUSIC client well past
                        // the player timeouts, and a MUSIC answer
                        // even ~20s late still beats the wall.
                        ClientResult r = late.get(
                                PLAYER_CONNECT_MS + PLAYER_READ_MS + 15000,
                                TimeUnit.MILLISECONDS);
                        if (r == null) return;
                        if (!r.ok()) {
                            noteLateMusic(videoId, clientName + "="
                                    + r.statusDetail);
                            return;
                        }
                        List<Stream> streams = new ArrayList<>(r.audio);
                        if (r.hls != null) streams.add(r.hls);
                        boolean injectedLive = false;
                        LateMusicListener listener = lateMusicListener;
                        if (listener != null) {
                            try {
                                injectedLive = listener.onLateMusic(
                                        videoId, streams);
                            } catch (Throwable ignored) {}
                        }
                        noteLateMusic(videoId, clientName + "=OK"
                                + (injectedLive
                                        ? ", masuk pool lagu berjalan"
                                        : ", masuk cache saja"));
                    } catch (Exception ignored) {
                        noteLateMusic(videoId,
                                clientName + "=tidak menjawab");
                    }
                });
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
            String var = cl.variant == null ? "" : cl.variant;
            boolean noVis = var.contains("novis") || var.contains("min")
                    || var.contains("web") || var.contains("3p")
                    || var.contains("combined") || var.contains("1p");
            boolean potVariant = var.contains("pot");
            // v1.5.7: varian pot+novis eksplisit tetap tanpa
            // visitorData anonim (auth+vd anonim = 400 /
            // UNPLAYABLE sejak v1.1.4); varian pot lama
            // perilakunya tidak berubah.
            if (potVariant && !var.contains("novis")) noVis = false;
            boolean minimal = var.contains("min");
            boolean webShape = var.contains("web")
                    || (("WEB_REMIX".equals(cl.name)
                        || "WEB".equals(cl.name)
                        || "MWEB".equals(cl.name))
                        && var.startsWith("cookie"));
            JSONObject client = minimal
                    ? obj("clientName", cl.wire(),
                            "clientVersion", cl.version,
                            "hl", "id", "gl", "ID")
                    : obj("clientName", cl.wire(),
                            "clientVersion", cl.version,
                            "hl", "id", "gl", "ID",
                            "utcOffsetMinutes", 420);
            if (!minimal) {
                Iterator<String> it = cl.extra.keys();
                while (it.hasNext()) { String k = it.next(); client.put(k, cl.extra.get(k)); }
            }
            if (!noVis && vd != null && !vd.isEmpty()) {
                client.put("visitorData", vd);
            }
            JSONObject context = obj("client", client);
            if (var.contains("embed")) {
                // v1.5.7 tv_embedded (yt-dlp): tanpa
                // thirdParty.embedUrl player menjawab
                // HTTP 403 PERMISSION_DENIED (v1.5.6 diag).
                context.put("thirdParty",
                        obj("embedUrl", "https://www.youtube.com"));
            }
            if (webShape) {
                // ytmusicapi context shape: user + request.useSsl
                context.put("user", obj());
                context.put("request", obj("useSsl", true));
            }
            JSONObject payload = obj(
                    "context", context,
                    "videoId", videoId,
                    "racyCheckOk", true,
                    "contentCheckOk", true);
            if (potVariant && !currentPot.isEmpty()) {
                payload.put("serviceIntegrityDimensions",
                        obj("poToken", currentPot));
            }
            // v1.5.8: varian params (hunt no-HLS saja) --
            // bentuk persis probe VM yang memberi HLS +
            // unduh penuh untuk Prince Ali.
            if (var.contains("params")) {
                payload.put("params", "2AMB");
            }
            if (!minimal && !webShape) {
                payload.put("playbackContext",
                        obj("contentPlaybackContext",
                                obj("html5Preference",
                                        "HTML5_PREF_WANTS")));
            }
            // v1.1.1 auth route: MUSIC clients are YouTube Music
            // clients and Denny's session is a music.youtube.com web
            // session (Auth.ORIGIN; Auth.authHeadersJson hashes that
            // origin, verified in Auth.java). Their player request
            // therefore goes to music.youtube.com with matching
            // Origin/Referer/X-Origin and SAPISIDHASH for that
            // origin. Before, it went to www.youtube.com with a www
            // hash, so the authenticated MUSIC route was never
            // actually exercised as a Music request. Signed-out
            // clients (IOS/ANDROID/VR/TV) are unchanged on www.
            // Scope is player/stream resolve only: browse/search
            // (postYtm) already used music.youtube.com + Auth helper
            // and are untouched.
            boolean musicClient = isMusicClient(cl.name);
            boolean webRemix = "WEB_REMIX".equals(cl.name)
                    || "WEB".equals(cl.name)
                    || "WEB_SAFARI".equals(cl.name)
                    || "MWEB".equals(cl.name);
            boolean tvClient = cl.name != null
                    && cl.name.startsWith("TVHTML5");
            boolean bearerVariant = var.startsWith("bearer");
            boolean cookieVariant = var.startsWith("cookie");
            boolean hash3p = var.contains("3p");
            boolean hash1p = var.contains("1p");
            boolean hashCombined = var.contains("combined");
            // Clean-bearer native/TV goes to www without web
            // Origin headers (yt-dlp OAuth shape); bearer
            // WEB_REMIX stays on music origin (ytmusicapi).
            String origin = (musicClient
                    || "WEB_REMIX".equals(cl.name))
                    && !(bearerVariant && musicClient)
                    ? "https://music.youtube.com"
                    : "https://www.youtube.com";
            JSONObject headers = obj(
                    "Content-Type", "application/json",
                    "User-Agent", cl.ua,
                    "X-YouTube-Client-Name", cl.clientId,
                    "X-YouTube-Client-Version", cl.version);
            if (!bearerVariant || webRemix) {
                headers.put("Origin", origin);
                headers.put("Referer", origin + "/");
                headers.put("X-Origin", origin);
            }
            if (!noVis && vd != null && !vd.isEmpty()) {
                headers.put("X-Goog-Visitor-Id", vd);
            }
            // Web cookie only to MUSIC clients: sending it to the
            // native IOS/ANDROID/VR clients made them refuse
            // (v1.0.6 album-songs-all-fail pattern). Proven clients
            // resolve signed-out in the same wave, so one wave now
            // yields both paths instead of serial auth->unauth.
            // Prefer Auth.authHeadersJson (cookie+SAPISIDHASH for
            // the music origin, or Bearer for device-code login);
            // fall back to the cookie copy + music-origin hash when
            // there is no app context.
            if (useAuth && !var.contains("plain") && (musicClient || webRemix || tvClient)) {
                // v1.1.2: native MUSIC/TV clients authenticate with
                // the OAuth bearer token (device-code login) when
                // Denny has one — SAPISIDHASH cookie auth is a web
                // mechanism they may ignore, which is the likely
                // reason v1.1.1 still walled on his phone. WEB_REMIX
                // is the web client and takes the cookie. Cookie
                // remains the fallback for MUSIC without bearer.
                try {
                    if (appContext != null && !cookieVariant
                            && (musicClient || tvClient || webRemix)) {
                        JSONObject bearer = new JSONObject(
                                Auth.bearerHeadersJson(appContext));
                        Iterator<String> bit = bearer.keys();
                        while (bit.hasNext()) {
                            String k = bit.next();
                            headers.put(k, bearer.get(k));
                        }
                        if (bearerVariant) {
                            headers.remove("X-Goog-AuthUser");
                            if (!webRemix) headers.remove("X-Origin");
                        }
                        out.bearerSent = headers.has("Authorization");
                    }
                    if ((hashCombined || hash1p) && authCookie != null
                            && !authCookie.isEmpty()) {
                        String h = hashCombined
                                ? combinedHashAuth(authCookie, origin)
                                : hashAuth(authCookie,
                                    "__Secure-1PAPISID",
                                    "SAPISID1PHASH", origin);
                        if (!h.isEmpty()) {
                            headers.put("Cookie", authCookie);
                            headers.put("Authorization", h);
                            headers.put("X-Goog-AuthUser", "0");
                        }
                    }
                    if (hash3p && authCookie != null
                            && !authCookie.isEmpty()) {
                        // SAPISID3PHASH scheme for the
                        // __Secure-3PAPISID cookie (ytmusicapi
                        // browser auth requires 3PAPISID).
                        String h = hashAuth(authCookie,
                                "__Secure-3PAPISID", "SAPISID3PHASH",
                                origin);
                        if (h.isEmpty()) {
                            h = hashAuth(authCookie,
                                    "__Secure-1PAPISID",
                                    "SAPISID1PHASH", origin);
                        }
                        if (!h.isEmpty()) {
                            headers.put("Cookie", authCookie);
                            headers.put("Authorization", h);
                            headers.put("X-Goog-AuthUser", "0");
                        }
                    }
                    if (var.contains("www") && authCookie != null
                            && !authCookie.isEmpty()) {
                        // v1.5.7 WEB/WEB_SAFARI ke www: hash
                        // harus untuk origin www, bukan music
                        // (Auth.authHeadersJson meng-hash
                        // Auth.ORIGIN=music + X-Origin music,
                        // tidak cocok dengan request www).
                        String h = sapisidHashAuth(
                                "https://www.youtube.com");
                        if (!h.isEmpty()) {
                            headers.put("Cookie", authCookie);
                            headers.put("Authorization", h);
                            headers.put("X-Goog-AuthUser", "0");
                        }
                    }
                    if (appContext != null && !out.bearerSent
                            && !bearerVariant && !hash3p
                            && !hash1p && !hashCombined
                            && !var.contains("www")
                            && (musicClient || webRemix)) {
                        JSONObject auth = new JSONObject(
                                Auth.authHeadersJson(appContext));
                        Iterator<String> ait = auth.keys();
                        while (ait.hasNext()) {
                            String k = ait.next();
                            headers.put(k, auth.get(k));
                        }
                    }
                } catch (Throwable ignored) {}
                if (!bearerVariant
                        && !headers.has("Cookie")
                        && !headers.has("Authorization")
                        && authCookie != null && !authCookie.isEmpty()) {
                    headers.put("Cookie", authCookie);
                    String auth = sapisidHashAuth(
                            "https://music.youtube.com");
                    if (!auth.isEmpty()) {
                        headers.put("Authorization", auth);
                        headers.put("X-Goog-AuthUser", "0");
                    }
                }
                out.authSent = headers.has("Cookie")
                        || headers.has("Authorization");
                if (out.bearerSent) out.authSent = true;
            }
            HttpResult r = http("POST",
                    origin + "/youtubei/v1/player?prettyPrint=false",
                    headers, payload.toString(),
                    PLAYER_CONNECT_MS, PLAYER_READ_MS);
            if (r.status != 200) {
                out.statusDetail = r.status < 0
                        ? "error jaringan" : "HTTP " + r.status;
                // v1.1.3: error code/message snippet (no secrets:
                // Google error bodies carry status + reason only)
                // so a 400 says WHY in Denny's screenshot.
                try {
                    JSONObject err = new JSONObject(r.body)
                            .optJSONObject("error");
                    if (err != null) {
                        String detail = err.optString("status");
                        String msg = err.optString("message");
                        if (msg.length() > 70) {
                            msg = msg.substring(0, 70);
                        }
                        if (!detail.isEmpty()) {
                            out.statusDetail += " " + detail;
                        }
                        if (!msg.isEmpty()) {
                            out.statusDetail += ": " + msg;
                        }
                    }
                } catch (Exception ignored) {}
            }
            if (r.status == 200) {
                JSONObject root = new JSONObject(r.body);
                JSONObject playability = root.optJSONObject("playabilityStatus");
                JSONObject sd = root.optJSONObject("streamingData");
                JSONObject vd2 = root.optJSONObject("videoDetails");
                if (vd2 != null) {
                    out.title = vd2.optString("title");
                    out.author = vd2.optString("author");
                    try { out.durationSec = Integer.parseInt(
                            vd2.optString("lengthSeconds","0")); }
                    catch (Exception ignored) {}
                }
                String playStatus = playability == null ? ""
                        : playability.optString("status");
                out.statusDetail = playStatus.isEmpty()
                        ? "tanpa status" : playStatus;
                if (playability != null && !"OK".equals(playStatus)) {
                    String reason = playability.optString("reason");
                    if (reason.isEmpty()) {
                        JSONObject es = playability.optJSONObject(
                                "errorScreen");
                        if (es != null) reason = es.toString();
                    }
                    if (!reason.isEmpty()) {
                        if (reason.length() > 80) {
                            reason = reason.substring(0, 80);
                        }
                        out.statusDetail += ": " + reason;
                    }
                }
                if (sd != null
                        && !sd.optString("hlsManifestUrl").isEmpty()) {
                    out.hlsPresent = true;
                }
                if (playability != null
                        && "OK".equals(playStatus)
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
                        if (potVariant && !currentPotGvs.isEmpty()) {
                            url = stripQueryParam(url, "pot");
                            url += (url.contains("?") ? "&" : "?")
                                    + "pot=" + currentPotGvs;
                        }
                        Stream st = new Stream();
                        st.url = url;
                        st.mime = f.optString("mimeType");
                        st.itag = f.optInt("itag");
                        try {
                            st.contentLength = Long.parseLong(
                                    f.optString("contentLength", "-1"));
                        } catch (Exception ignored) {}
                        st.videoId = videoId;
                        st.clientName = cl.name;
                        st.clientLabel = cl.label();
                        st.userAgent = cl.ua;
                        st.expiresAtMs = expiresAt;
                        st.hasPot = urlHasPot(url);
                        st.authenticatedMusic = ((musicClient || tvClient
                                || webRemix) && out.authSent)
                                || (potVariant && !currentPot.isEmpty());
                        st.bearerAuth = out.bearerSent;
                        out.audio.add(st);
                    }
                    // v1.1.1 HLS: presence in an authenticated MUSIC
                    // response is recorded (diagHlsMusic / +HLS in
                    // the client list) and the manifest is kept as a
                    // guaranteed last candidate (orderCandidates
                    // reserves its slot). It is NOT preferred over
                    // adaptive audio: MediaPlayer HLS would bypass
                    // the chunk pool/fail-fast, segment requests do
                    // not carry our cookie headers, and variant
                    // bandwidth/seek behaviour is unproven on
                    // Denny's phone. If diagnostics show HLS MUSIC
                    // login = ada while audio still walls, promoting
                    // it is the next tested step.
                    String hls = sd.optString("hlsManifestUrl");
                    if (!hls.isEmpty() && potVariant
                            && !currentPotGvs.isEmpty()
                            && !urlHasPot(hls)) {
                        hls += (hls.contains("?") ? "&" : "?")
                                + "pot=" + currentPotGvs;
                    }
                    if (!hls.isEmpty()) {
                        Stream st = new Stream();
                        st.url = hls;
                        st.mime = "application/x-mpegURL";
                        st.videoId = videoId;
                        st.clientName = cl.name;
                        st.clientLabel = cl.label();
                        st.userAgent = cl.ua;
                        st.expiresAtMs = expiresAt;
                        st.hasPot = urlHasPot(hls);
                        st.authenticatedMusic = (musicClient || tvClient
                                || webRemix) && out.authSent;
                        st.bearerAuth = out.bearerSent;
                        st.isHls = true;
                        if ("VISIONOS".equals(cl.name)) {
                            String audioPl = hlsAudioPlaylist(hls, cl.ua);
                            if (!audioPl.isEmpty()) st.url = audioPl;
                        }
                        out.hls = st;
                    }
                    if (out.audio.isEmpty() && out.hls == null) {
                        out.statusDetail = "OK tapi tanpa format";
                    }
                }
            }
        } catch (Exception e) {
            if ("tidak menjawab".equals(out.statusDetail)) {
                out.statusDetail = "error";
            }
        }
        out.finishedAtMs = System.currentTimeMillis();
        return out;
    }

    /** 11-char visitor ID = first protobuf field of visitorData. */
    static String visitorIdOf(String vd) {
        try {
            if (vd == null || vd.isEmpty()) return "";
            String u = java.net.URLDecoder.decode(vd, "UTF-8");
            byte[] raw = android.util.Base64.decode(u,
                    android.util.Base64.URL_SAFE
                            | android.util.Base64.NO_WRAP);
            if (raw.length > 2 && raw[0] == 0x0A) {
                // Panjang protobuf = varint, bisa >127 (mega3#1).
                long len = 0;
                int shift = 0;
                int idx = 1;
                while (idx < raw.length && idx <= 5) {
                    int b = raw[idx++] & 0xFF;
                    len |= (long) (b & 0x7F) << shift;
                    if ((b & 0x80) == 0) break;
                    shift += 7;
                }
                if (len > 0 && len <= raw.length - idx) {
                    return new String(raw, idx, (int) len,
                            StandardCharsets.UTF_8);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    static String stripQueryParam(String url, String key) {
        if (url == null) return "";
        int frag = url.indexOf('#');
        String fragment = frag >= 0 ? url.substring(frag) : "";
        String u = frag >= 0 ? url.substring(0, frag) : url;
        int q = u.indexOf('?');
        if (q < 0) return url;
        StringBuilder out = new StringBuilder(u.substring(0, q));
        boolean first = true;
        for (String part : u.substring(q + 1).split("&")) {
            if (part.isEmpty()) continue;
            int eq = part.indexOf('=');
            String k = eq >= 0 ? part.substring(0, eq) : part;
            try {
                k = java.net.URLDecoder.decode(k, "UTF-8");
            } catch (Exception ignored) {}
            if (k.equals(key)) continue;
            out.append(first ? '?' : '&').append(part);
            first = false;
        }
        return out.toString() + fragment;
    }

    /** Highest audio-only playlist URI from an HLS master. */
    private static String hlsAudioPlaylist(String masterUrl, String ua) {
        try {
            JSONObject headers = obj("User-Agent", ua);
            HttpResult r = http("GET", masterUrl, headers, null,
                    4000, 6000);
            if (r.status != 200 || r.body == null) return "";
            String best = "";
            int bestGroup = -1;
            for (String line : r.body.split("\n")) {
                if (!line.contains("TYPE=AUDIO")) continue;
                int u = line.indexOf("URI=\"");
                if (u < 0) continue;
                int e = line.indexOf('"', u + 5);
                if (e < 0) continue;
                String uri = line.substring(u + 5, e);
                int g = line.indexOf("GROUP-ID=\"");
                int group = 0;
                if (g >= 0) {
                    int ge = line.indexOf('"', g + 10);
                    try { group = Integer.parseInt(
                            line.substring(g + 10, ge)); }
                    catch (Exception ignored) {}
                }
                if (group >= bestGroup) { bestGroup = group; best = uri; }
            }
            return best;
        } catch (Throwable t) { return ""; }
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
        // v1.1.2 preference (VM probe 2026-12-16): bearer MUSIC
        // (native auth, expected full-length) > ANDROID_VR (full
        // past 90% for non-music, no pot=) > IOS/ANDROID (proven
        // to wall at ~30% for music) > cookie MUSIC/WEB_REMIX/TV.
        ordered.sort(Comparator.comparingInt(r -> {
            String n = r.client == null ? "" : r.client.name;
            boolean bearer = false;
            for (Stream st : r.audio) if (st.bearerAuth) bearer = true;
            if (r.hls != null && r.hls.bearerAuth) bearer = true;
            boolean auth = false;
            for (Stream st : r.audio) if (st.authenticatedMusic) auth = true;
            if (r.hls != null && r.hls.authenticatedMusic) auth = true;
            boolean pot = false;
            for (Stream st : r.audio) if (st.hasPot) pot = true;
            if ("VISIONOS".equals(n)) return 0;
            if (auth && isMusicClient(n)) return 1;
            if (pot && ("WEB_REMIX".equals(n) || "WEB".equals(n)
                    || "WEB_SAFARI".equals(n)
                    || "MWEB".equals(n))) return 2;
            if (auth && ("WEB_REMIX".equals(n)
                    || (n != null && n.startsWith("TVHTML5")))) return 3;
            if ("IOS".equals(n)) return 4;
            if ("ANDROID_VR".equals(n)) return 5;
            if ("ANDROID".equals(n)) return 6;
            if (isMusicClient(n)) return 7;
            if ("WEB_REMIX".equals(n)) return 8;
            if (n != null && n.startsWith("TVHTML5")) return 9;
            return 10 + r.preference;
        }));
        // v1.2.4: VISIONOS OK -> pool ONLY VISIONOS, HLS first.
        // Denny v1.2.3 diag: Utama VISIONOS but 403 client IOS:
        // round-robin mixed IOS URLs into chunk pool and they
        // walled at 36%. VM full-download proof 2026-12-17:
        // VISIONOS HLS audio playlist MAe325dOhlo 35/35 segments
        // downloaded 100% (itag234, 2864509 bytes); progressive
        // VISIONOS URLs 403 at 50% from VM. So HLS is primary.
        for (ClientResult r : ordered) {
            if (r.client != null && "VISIONOS".equals(r.client.name)
                    && r.hls != null) {
                // v1.2.5: HLS only, no progressive VISIONOS in
                // the pool (they wall; mixing them back in was
                // the mid-song stall). Segments are downloaded
                // by PlayerService and played from a local file.
                // v1.2.7: VM proof vOfyxPRunFM HLS playlists
                // 404 (both 233/234) but VISIONOS progressive
                // downloaded COMPLETE 2.644.674 byte. So HLS
                // first, VISIONOS progressive as download-to-
                // file fallback (never streamed/pooled).
                List<Stream> only = new ArrayList<>();
                only.add(r.hls);
                only.addAll(r.audio);
                return only;
            }
        }
        List<List<Stream>> perClient = new ArrayList<>();
        // v1.2.6: any HLS present -> pool HLS only, never fall
        // back to walled IOS/VR progressive in same pool.
        List<Stream> hlsOnly = new ArrayList<>();
        java.util.Set<String> hlsSeen = new HashSet<>();
        for (ClientResult r : ordered) if (r.hls != null
                && hlsSeen.add(r.hls.url)) hlsOnly.add(r.hls);
        if (!hlsOnly.isEmpty()) {
            for (ClientResult r : ordered) {
                String n = r.client == null ? "" : r.client.name;
                String lb = r.client == null ? "" : r.client.label();
                // v1.5.8: progressive params terbukti full di
                // VM; ikutkan sebagai fallback unduh-ke-file
                // setelah HLS supaya segmen gagal tidak jatuh
                // ke pool berdinding. Hanya varian hunt params.
                if ("VISIONOS".equals(n) || "ANDROID_MUSIC".equals(n)
                        || lb.contains("params"))
                    hlsOnly.addAll(r.audio);
            }
            return hlsOnly;
        }
        // v1.5.7 no-HLS hunt pool: screenshot v1.5.6 pool =
        // IOS/140 x4 + ANDROID/140 x2; URL duplikat klien+itag
        // yang sama menghabisi cap 6 sehingga klien/format
        // lain (termasuk jalur hunt baru) tidak pernah masuk
        // pool, padahal URL segar IOS tetap 403 di offset
        // yang sama. Hanya bila hunt no-HLS jalan (label
        // -hls/-fresh): simpan satu URL per klien+itag,
        // urutan/preference dan primary tidak berubah.
        boolean huntRan = false;
        for (ClientResult r : ordered) {
            String lb = r.client == null ? "" : r.client.label();
            if (lb.contains("-hls") || lb.contains("-fresh")) {
                huntRan = true;
                break;
            }
        }
        if (huntRan) {
            java.util.Set<String> seenFmt = new HashSet<>();
            for (ClientResult r : ordered) {
                List<Stream> kept = new ArrayList<>();
                for (Stream st : r.audio) {
                    if (seenFmt.add(st.clientName + "|"
                            + st.itag)) kept.add(st);
                }
                r.audio.clear();
                r.audio.addAll(kept);
            }
        }
        List<Stream> hlsList = new ArrayList<>();
        for (ClientResult r : ordered) {
            perClient.add(r.audio);
            if (r.hls != null) hlsList.add(r.hls);
        }
        // Authenticated MUSIC manifest before any signed-out one.
        hlsList.sort(Comparator.comparingInt(
                (Stream st) -> st.authenticatedMusic ? 0 : 1));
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
        Stream bestHls = null;
        if (hlsList != null) {
            for (Stream st : hlsList) {
                if (st != null && st.url != null && !st.url.isEmpty()
                        && !seen.contains(st.url)) {
                    bestHls = st;
                    break;
                }
            }
        }
        // v1.1.1: reserve the last slot for the best HLS manifest.
        // Before, six audio candidates truncated it away entirely,
        // so the last-resort manifest was often unreachable.
        int audioCap = bestHls == null
                ? MAX_CANDIDATES : MAX_CANDIDATES - 1;
        if (out.size() > audioCap) {
            out = new ArrayList<>(out.subList(0, audioCap));
        }
        if (bestHls != null) out.add(bestHls);
        return out;
    }

    /** First candidate only (kept for simple callers). Blocking. */
    public static Stream resolveStream(String videoId) {
        List<Stream> list = resolveStreamCandidates(videoId);
        return list.isEmpty() ? null : list.get(0);
    }

    /** musicVideoType terdekat (BFS), menu/navigation diabaikan
     *  supaya tipe menu bersarang tidak mengalahkan endpoint
     *  lagu itu sendiri (sapuan8 E1). */
    static String musicVideoTypeOf(Object node) {
        java.util.ArrayDeque<Object> queue = new java.util.ArrayDeque<>();
        java.util.ArrayDeque<Integer> depths = new java.util.ArrayDeque<>();
        if (node != null) { queue.add(node); depths.add(0); }
        int visited = 0;
        while (!queue.isEmpty() && visited++ < 4000) {
            Object cur = queue.poll();
            int depth = depths.poll();
            if (depth > 12) continue;
            if (cur instanceof JSONObject) {
                JSONObject o = (JSONObject) cur;
                String t = o.optString("musicVideoType");
                if (!t.isEmpty()) return t;
                Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (k.contains("menu") || k.contains("Menu")
                            || "navigationEndpoint".equals(k)
                            || "contextMenu".equals(k)) continue;
                    Object v = o.opt(k);
                    if (v instanceof JSONObject
                            || v instanceof JSONArray) {
                        queue.add(v); depths.add(depth + 1);
                    }
                }
            } else if (cur instanceof JSONArray) {
                JSONArray a = (JSONArray) cur;
                for (int i = 0; i < a.length(); i++) {
                    Object v = a.opt(i);
                    if (v instanceof JSONObject
                            || v instanceof JSONArray) {
                        queue.add(v); depths.add(depth + 1);
                    }
                }
            }
        }
        return "";
    }

    // ---- audio-version swap (v1.1.2, Denny: audio saja) -----------------
    private static class SwapEntry {
        Song song; long atMs;
        List<String> diagLines = new ArrayList<>();
        SwapEntry(Song s) { song = s; atMs = System.currentTimeMillis(); }
        SwapEntry(Song s, List<String> lines) {
            song = s; atMs = System.currentTimeMillis();
            if (lines != null) diagLines = new ArrayList<>(lines);
        }
    }

    /** Coba lagi / pull-to-refresh halaman detail: cache
     *  negatif penukaran dibuang supaya pencarian benar-benar
     *  diulang, bukan dikunci hasil kosong sebelumnya. Cache
     *  positif tetap (lagu yang sudah ketemu tidak dicari
     *  ulang). */
    public static void clearNegativeSwapCache() {
        AUDIO_SWAP_CACHE.entrySet().removeIf(
                e -> e.getValue() == null
                        || e.getValue().song == null);
    }
    private static final java.util.concurrent.ConcurrentHashMap<String, SwapEntry>
            AUDIO_SWAP_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Object>
            AUDIO_SWAP_LOCKS = new java.util.concurrent.ConcurrentHashMap<>();

    static Song copySong(Song s) {
        if (s == null) return null;
        Song c = new Song();
        c.videoId = s.videoId; c.title = s.title; c.artist = s.artist;
        c.artistId = s.artistId; c.album = s.album; c.albumId = s.albumId;
        c.thumbnail = s.thumbnail; c.durationSec = s.durationSec;
        c.durationRaw = s.durationRaw;
        c.musicVideoType = s.musicVideoType;
        c.audioSwapPending = s.audioSwapPending;
        c.explicit = s.explicit;
        c.displayArtist = s.displayArtist;
        c.playbackPositionSec = s.playbackPositionSec;
        return cleanSongMetadata(c);
    }

    // ---- teks jumlah pemutaran bukan metadata lagu -----------------
    // Album iqro' Raim Laode dan single TOO LATE Putri Ariani
    // (diagnostik Denny 2026-12-29): kolom kedua baris album
    // adalah jumlah pemutaran ("44 jt pemutaran",
    // "1,6 jt pemutaran"), bukan artis. Parser lama mengambil
    // bagian subtitle pertama sebagai artis, fallback artis
    // album tidak jalan, lalu kandidat audio persis ditolak
    // sebagai artis beda. Detektor ini dipakai bersama parser
    // Api, kandidat swap, radio, cache, dan data tersimpan:
    // teks hitungan dalam bahasa konten mana pun tidak pernah
    // menjadi artis/album. Nama yang tertaut endpoint artis/
    // album (id ada) tetap dipercaya struktural.
    private static final String PLAY_COUNT_NUMBER =
            "\\p{Nd}+(?:[.,'\\u00a0\\u202f ]\\p{Nd}+)*";
    private static final String PLAY_COUNT_MAGNITUDE =
            "(?:rb|ribu|jt|juta|miliar|milyar|k|thousand|"
            + "thousands|m|mn|mln|million|millions|b|bn|"
            + "billion|billions|mil|millones|mill\\u00f3n|"
            + "milh\\u00f5es|milh\\u00e3o|mille|mila|"
            + "millionen|milliarde|milliarden|mio|mrd|"
            + "milioni|milione|miljoen|"
            + "ngh\\u00ecn|tri\\u1ec7u|t\\u1ef7|"
            + "\\u0e1e\\u0e31\\u0e19|\\u0e2b\\u0e21\\u0e37\\u0e48\\u0e19|"
            + "\\u0e41\\u0e2a\\u0e19|\\u0e25\\u0e49\\u0e32\\u0e19|"
            + "\\u0442\\u044b\\u0441\\u044f\\u0447|\\u0442\\u044b\\u0441|"
            + "\\u043c\\u0438\\u043b\\u043b\\u0438\\u043e\\u043d|"
            + "\\u043c\\u043b\\u043d|\\u043c\\u0438\\u043b\\u043b\\u0438\\u0430\\u0440\\u0434|"
            + "\\u043c\\u043b\\u0440\\u0434|bin|milyon|milyar|"
            + "\\u0905\\u0930\\u092c|\\u0915\\u0930\\u094b\\u0921\\u093c|"
            + "\\u0932\\u093e\\u0916|\\u0939\\u091c\\u093c\\u093e\\u0930|"
            + "\\u0623\\u0644\\u0641|\\u0645\\u0644\\u064a\\u0648\\u0646|"
            + "\\u0645\\u0644\\u064a\\u0627\\u0631|"
            + "\\u5343|\\u4e07|\\u4e07|\\u5104|\\u4ebf|"
            + "\\ucc9c|\\ub9cc|\\uc5b5)";
    private static final String PLAY_COUNT_NOUN =
            "(?:pemutaran|kali diputar|kali ditonton|"
            + "kali didengar|kali didengarkan|tontonan|"
            + "penayangan|dimainkan|diputar|ditonton|"
            + "pendengar bulanan|pendengar|plays|play|"
            + "views|view|streams|stream|listens|"
            + "monthly listeners|listeners|"
            + "times played|times viewed|times streamed|"
            + "reproducciones|visualizaciones|"
            + "reprodu\\u00e7\\u00f5es|visualiza\\u00e7\\u00f5es|"
            + "ouvintes mensais|oyentes mensuales|"
            + "\\u00e9coutes|lectures|vues|auditeurs mensuels|"
            + "aufrufe|wiedergaben|streams|"
            + "monatliche h\\u00f6rer|riproduzioni|"
            + "visualizzazioni|ascoltatori mensili|"
            + "weergaven|afspeelacties|maandelijkse luisteraars|"
            + "\\u043f\\u0440\\u043e\\u0441\\u043c\\u043e\\u0442\\u0440\\u043e\\u0432|"
            + "\\u043f\\u0440\\u043e\\u0441\\u043c\\u043e\\u0442\\u0440\\u0430|"
            + "\\u043f\\u0440\\u043e\\u0441\\u043b\\u0443\\u0448\\u0438\\u0432\\u0430\\u043d\\u0438\\u0439|"
            + "\\u0441\\u043b\\u0443\\u0448\\u0430\\u0442\\u0435\\u043b\\u0435\\u0439 \\u0432 \\u043c\\u0435\\u0441\\u044f\\u0446|"
            + "g\\u00f6r\\u00fcnt\\u00fclenme|dinlenme|"
            + "ayl\\u0131k dinleyici|"
            + "l\\u01b0\\u1ee3t ph\\u00e1t|l\\u01b0\\u1ee3t xem|"
            + "l\\u01b0\\u1ee3t nghe|ng\\u01b0\\u1eddi nghe h\\u00e0ng th\\u00e1ng|"
            + "\\u0e01\\u0e32\\u0e23\\u0e40\\u0e25\\u0e48\\u0e19|"
            + "\\u0e22\\u0e2d\\u0e14\\u0e14\\u0e39|"
            + "\\u0e1c\\u0e39\\u0e49\\u0e1f\\u0e31\\u0e07\\u0e23\\u0e32\\u0e22\\u0e40\\u0e14\\u0e37\\u0e2d\\u0e19|"
            + "\\u0e04\\u0e23\\u0e31\\u0e49\\u0e07|"
            + "\\u092a\\u094d\\u0932\\u0947|\\u0935\\u094d\\u092f\\u0942\\u091c\\u093c|"
            + "\\u0935\\u094d\\u092f\\u0942|\\u092c\\u093e\\u0930 \\u0926\\u0947\\u0916\\u093e \\u0917\\u092f\\u093e|"
            + "\\u092c\\u093e\\u0930 \\u0938\\u0941\\u0928\\u093e \\u0917\\u092f\\u093e|"
            + "\\u092e\\u093e\\u0938\\u093f\\u0915 \\u0936\\u094d\\u0930\\u094b\\u0924\\u093e|"
            + "\\u0645\\u0634\\u0627\\u0647\\u062f\\u0629|\\u0645\\u0634\\u0627\\u0647\\u062f\\u0627\\u062a|"
            + "\\u0645\\u0631\\u0627\\u062a \\u0627\\u0644\\u062a\\u0634\\u063a\\u064a\\u0644|"
            + "\\u0627\\u0644\\u062a\\u0634\\u063a\\u064a\\u0644|\\u0627\\u0633\\u062a\\u0645\\u0627\\u0639|"
            + "\\u0645\\u0633\\u062a\\u0645\\u0639 \\u0634\\u0647\\u0631\\u064a\\u064b\\u0627|"
            + "\\u0645\\u0633\\u062a\\u0645\\u0639 \\u0634\\u0647\\u0631\\u064a\\u0627|"
            + "\\uc870\\ud68c\\uc218|\\uc7ac\\uc0dd\\uc218|\\uc7ac\\uc0dd|"
            + "\\uc2a4\\ud2b8\\ub9ac\\ubc0d|\\uc6d4\\uac04 \\uccad\\ucde8\\uc790|"
            + "\\u518d\\u751f\\u56de\\u6570|\\u8996\\u8074\\u56de\\u6570|"
            + "\\u518d\\u751f|\\u8996\\u8074|\\u6708\\u9593\\u30ea\\u30b9\\u30ca\\u30fc|"
            + "\\u64ad\\u653e\\u91cf|\\u89c2\\u770b\\u6b21\\u6570|"
            + "\\u89c0\\u770b\\u6b21\\u6578|\\u64ad\\u653e|\\u89c2\\u770b|\\u89c0\\u770b|"
            + "\\u6bcf\\u6708\\u542c\\u4f17|\\u6bcf\\u6708\\u807d\\u773e)";
    private static final java.util.regex.Pattern PLAY_COUNT_RE =
            java.util.regex.Pattern.compile(
                    "^(?:(?:jumlah )?(?:pemutaran|tontonan|"
                    + "penayangan|plays?|views?|streams?|"
                    + "reproducciones|visualizaciones|"
                    + "reprodu\\u00e7\\u00f5es|visualiza\\u00e7\\u00f5es|"
                    + "\\u00e9coutes|lectures|vues|aufrufe|"
                    + "wiedergaben|riproduzioni|visualizzazioni|"
                    + "weergaven|"
                    + "\\u043f\\u0440\\u043e\\u0441\\u043c\\u043e\\u0442\\u0440\\u044b|"
                    + "\\u043f\\u0440\\u043e\\u0441\\u043b\\u0443\\u0448\\u0438\\u0432\\u0430\\u043d\\u0438\\u044f|"
                    + "g\\u00f6r\\u00fcnt\\u00fclenme|dinlenme|"
                    + "l\\u01b0\\u1ee3t ph\\u00e1t|l\\u01b0\\u1ee3t xem|"
                    + "\\u0e01\\u0e32\\u0e23\\u0e40\\u0e25\\u0e48\\u0e19|"
                    + "\\u0e22\\u0e2d\\u0e14\\u0e14\\u0e39|"
                    + "\\uc870\\ud68c\\uc218|\\uc7ac\\uc0dd\\uc218|"
                    + "\\u518d\\u751f\\u56de\\u6570|\\u8996\\u8074\\u56de\\u6570|"
                    + "\\u64ad\\u653e\\u91cf|\\u89c2\\u770b\\u6b21\\u6570|"
                    + "\\u89c0\\u770b\\u6b21\\u6578)"
                    + "\\s*[:\\-]?\\s*)?"
                    + PLAY_COUNT_NUMBER
                    + "\\s*" + PLAY_COUNT_MAGNITUDE + "?\\.?"
                    + "\\s*(?:de\\s+|di\\s+|of\\s+|d['\\u2019]\\s*)?"
                    + PLAY_COUNT_NOUN
                    + "(?:\\s*(?:kali|times|\\u56de|\\u6b21|\\ud68c))?$",
                    java.util.regex.Pattern.CASE_INSENSITIVE
                            | java.util.regex.Pattern.UNICODE_CASE);
    private static final java.util.regex.Pattern PLAY_COUNT_VERB_RE =
            java.util.regex.Pattern.compile(
                    "^(?:diputar|ditonton|didengar|didengarkan|"
                    + "dimainkan|played|viewed|streamed|"
                    + "reproducido|reproduzido|\\u00e9cout\\u00e9|"
                    + "\\u518d\\u751f|\\u8996\\u8074|\\u64ad\\u653e|"
                    + "\\u89c2\\u770b|\\u89c0\\u770b|\\uc7ac\\uc0dd|\\uc870\\ud68c)"
                    + "\\s*[:\\-]?\\s*"
                    + PLAY_COUNT_NUMBER
                    + "\\s*" + PLAY_COUNT_MAGNITUDE + "?\\.?"
                    + "\\s*(?:kali|times|\\u56de|\\u6b21|\\ud68c)?$",
                    java.util.regex.Pattern.CASE_INSENSITIVE
                            | java.util.regex.Pattern.UNICODE_CASE);
    private static final java.util.regex.Pattern PLAY_COUNT_CJK_RE =
            java.util.regex.Pattern.compile(
                    "^" + PLAY_COUNT_NUMBER
                    + "\\s*" + PLAY_COUNT_MAGNITUDE + "?"
                    + "\\s*(?:\\u56de|\\u6b21|\\ud68c)"
                    + "(?:\\s*(?:\\u518d\\u751f|\\u8996\\u8074|"
                    + "\\u64ad\\u653e|\\u89c2\\u770b|\\u89c0\\u770b|"
                    + "\\uc7ac\\uc0dd|\\uc870\\ud68c))?$",
                    java.util.regex.Pattern.CASE_INSENSITIVE
                            | java.util.regex.Pattern.UNICODE_CASE);

    /** Teks ini jumlah pemutaran/views/streams, bukan nama? */
    public static boolean isPlayCountText(String raw) {
        if (raw == null) return false;
        String t = raw.replace('\u00a0', ' ')
                .replace('\u202f', ' ')
                .replaceAll("^[\\(\\[\\{\\s]+", "")
                .replaceAll("[\\)\\]\\}\\s]+$", "")
                .replaceAll("\\s+", " ").trim();
        if (t.isEmpty() || t.length() > 90) return false;
        boolean hasDigit = false;
        for (int i = 0; i < t.length(); i++) {
            if (Character.isDigit(t.charAt(i))) {
                hasDigit = true;
                break;
            }
        }
        if (!hasDigit) return false;
        return PLAY_COUNT_RE.matcher(t).matches()
                || PLAY_COUNT_VERB_RE.matcher(t).matches()
                || PLAY_COUNT_CJK_RE.matcher(t).matches();
    }

    /** Teks hanya tanda baca/simbol, tanpa huruf/angka. */
    public static boolean isPunctuationOnlyText(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        if (t.isEmpty()) return false;
        for (int i = 0; i < t.length();) {
            int cp = t.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) return false;
            i += Character.charCount(cp);
        }
        return true;
    }

    /** Pemisah artis gabungan yang bocor sebagai run sendiri. */
    public static boolean isArtistJoinerText(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        return t.matches("[&,+/\\\\|\\u2022\\u00b7\\-\\u2013\\u2014:;]+")
                || t.equalsIgnoreCase("feat.")
                || t.equalsIgnoreCase("feat")
                || t.equalsIgnoreCase("ft.")
                || t.equalsIgnoreCase("ft")
                || t.equalsIgnoreCase("featuring")
                || t.equalsIgnoreCase("with")
                || t.equalsIgnoreCase("x");
    }

    /** Segmen diawali pemisah artis: "& Arijit Singh". */
    public static boolean startsWithArtistJoiner(String raw) {
        if (raw == null) return false;
        String t = raw.trim();
        return t.matches("(?i)^([&,+/\\\\|\\u2022\\u00b7]|"
                + "feat\\.?|ft\\.?|featuring|with)\\s+\\S.*$");
    }

    private static boolean invalidMetadataText(String text,
            String id) {
        if (text.isEmpty() || isArtistJoinerText(text)) {
            return true;
        }
        boolean noId = id == null || id.trim().isEmpty();
        return noId && (isPlayCountText(text)
                || isPunctuationOnlyText(text));
    }

    /** Nama artis bersih; id endpoint membuktikan nama asli. */
    public static String cleanArtistText(String artist,
            String artistId) {
        String a = artist == null ? "" : artist.trim();
        // "&" / "," adalah pemisah artis gabungan yang
        // bocor dari parser, bukan nama artis. Album/artis
        // tanda-baca-saja tanpa id juga tidak sah.
        if (invalidMetadataText(a, artistId)) return "";
        return a;
    }

    /** Nama album bersih; id endpoint membuktikan nama asli. */
    public static String cleanAlbumText(String album,
            String albumId) {
        String a = album == null ? "" : album.trim();
        // Ae Dil v1.22.4: album lagu terbaca "&" / ","
        // dari artis gabungan, sehingga album asal salah
        // dan kandidat From berhenti di skor 115. Kosongkan
        // supaya fallback judul halaman album berjalan.
        if (invalidMetadataText(a, albumId)) return "";
        return a;
    }

    /** Artis tampilan: segmen hitungan dibuang, nama lain utuh. */
    public static String cleanDisplayArtistText(String display,
            String artistId) {
        String d = display == null ? "" : display.trim();
        if (d.isEmpty() || isArtistJoinerText(d)) return "";
        if (artistId != null && !artistId.trim().isEmpty()
                && !isPunctuationOnlyText(d)) {
            return d;
        }
        if (isPlayCountText(d)
                || isPunctuationOnlyText(d)) return "";
        String[] parts = d.split("\\s*[\\u2022\\u00b7|]\\s*");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            String p = part.trim()
                    .replaceAll("^[&,+/\\\\\\s]+", "")
                    .replaceAll("[&,+/\\\\\\s]+$", "")
                    .trim();
            if (p.isEmpty() || isPlayCountText(p)
                    || isArtistJoinerText(p)
                    || isPunctuationOnlyText(p)) continue;
            if (out.length() > 0) out.append(", ");
            out.append(p);
        }
        return out.toString();
    }

    private static Song cleanSongMetadata(Song s) {
        if (s == null) return null;
        s.artist = cleanArtistText(s.artist, s.artistId);
        s.album = cleanAlbumText(s.album, s.albumId);
        s.displayArtist = cleanDisplayArtistText(
                s.displayArtist, s.artistId);
        if (s.displayArtist.isEmpty()) {
            s.displayArtist = s.artist;
        }
        return s;
    }

    private static class SwapOutcome {
        Song song = null;
        boolean searchOk = false;
        boolean timedOut = false;
    }

    /** Sisa anggaran swap; <=0 berarti berhenti sekarang. */
    private static long swapRemainingMs(long deadlineMs) {
        return deadlineMs - System.currentTimeMillis();
    }

    public static Song searchAudioVersion(String title, String artist,
                                          String album, String excludeVideoId,
                                          int durationSec) {
        return searchAudioVersion(title, artist, album,
                excludeVideoId, durationSec, "", "", 12000L);
    }

    /**
     * Swap dengan id metadata asal + anggaran waktu total.
     * Batas ini mencakup jalur akun, anonim, retry, dan query
     * varian sekaligus: timeout tidak lagi beruntun sampai
     * 20,6 dtk untuk satu lagu (TOO LATE, diagnostik Denny
     * 2026-12-29). Halaman album memberi anggaran lebih pendek
     * dan lagu tetap tampil pending; ketuk putar/download
     * memberi anggaran lebih panjang. Kandidat persis yang
     * lolos di jalur pertama langsung kembali, tanpa anonim
     * atau varian.
     */
    public static final int SWAP_ACCOUNT_ONLY = 1;
    public static final int SWAP_FULL = 2;

    public static Song searchAudioVersion(String title, String artist,
                                          String album, String excludeVideoId,
                                          int durationSec,
                                          String artistId, String albumId,
                                          long budgetMs) {
        return searchAudioVersion(title, artist, album,
                excludeVideoId, durationSec, artistId, albumId,
                budgetMs, SWAP_FULL);
    }

    public static Song searchAudioVersion(String title, String artist,
                                          String album, String excludeVideoId,
                                          int durationSec,
                                          String artistId, String albumId,
                                          long budgetMs, int mode) {
        long budget = Math.max(1000L,
                Math.min(30000L, budgetMs));
        long deadlineMs = System.currentTimeMillis() + budget;
        // Jumlah pemutaran bukan artis/album, kecuali id
        // endpoint membuktikan nama aslinya memang begitu.
        artist = cleanArtistText(artist, artistId);
        album = cleanAlbumText(album, albumId);
        // Kunci memuat exclude/durasi/bahasa-wilayah (mega#8/A6);
        // metadata hasil cache utuh, bukan rekonstruksi asal.
        String key = norm(title) + "|" + norm(artist) + "|" + norm(album)
                + "|" + (excludeVideoId == null ? "" : excludeVideoId)
                + "|" + (durationSec > 0 ? durationSec / 5 : 0)
                + "|" + ContentLocale.hl() + "-" + ContentLocale.gl();
        if (norm(title).isEmpty()) return null;
        Object lock = AUDIO_SWAP_LOCKS.computeIfAbsent(key, k -> new Object());
        List<String> outcomeDiagLines = new ArrayList<>();
        synchronized (lock) {
            SwapEntry cached = AUDIO_SWAP_CACHE.get(key);
            if (cached != null) {
                long age = System.currentTimeMillis() - cached.atMs;
                if (cached.song != null && age < 6 * 3600 * 1000L) {
                    AlbumDiag.swapLine(excludeVideoId, title,
                            "cache penukaran: hit positif (umur "
                                    + age / 1000 + " dtk) -> "
                                    + cached.song.videoId);
                    AlbumDiag.swapOutcome(excludeVideoId, title,
                            "ditukar dari cache ke audio "
                                    + cached.song.videoId);
                    return copySong(cached.song);
                }
                // Negatif sangat pendek (15 dtk): dulu 10
                // menit mengunci album -- Denny membuka ulang
                // Barbie sesudah ~52 dtk dan WATATI/Barbie
                // Dreams tetap hilang tanpa pencarian baru,
                // kandidatnya pun tak terlihat. Coba lagi /
                // pull-to-refresh membuang cache negatif ini
                // (clearNegativeSwapCache dari DetailActivity).
                if (cached.song == null && age < 15 * 1000L) {
                    // Duplikat dalam pemuatan album yang sama
                    // (retry Api membuang cache negatif dulu,
                    // tapi panggilan ganda lain bisa tiba di
                    // sini): hasil pencarian pertama di sesi
                    // ini yang berlaku, hit negatif tidak
                    // menimpa baris/hasil diagnostiknya.
                    if (AlbumDiag.sessionStartedAt() > 0
                            && cached.atMs
                                    >= AlbumDiag
                                            .sessionStartedAt()) {
                        return null;
                    }
                    AlbumDiag.swapLine(excludeVideoId, title,
                            "cache penukaran: hit negatif (umur "
                                    + age / 1000
                                    + " dtk), pencarian tidak diulang");
                    // Kandidat/alasan pencarian terakhir tetap
                    // ditampilkan (kecuali pencarian itu terjadi
                    // di sesi album ini juga -- barisnya sudah
                    // ada, tidak digandakan).
                    if (cached.atMs
                            < AlbumDiag.sessionStartedAt()) {
                        AlbumDiag.swapLine(excludeVideoId, title,
                                "kandidat/alasan pencarian "
                                        + "terakhir:");
                        for (String line : cached.diagLines) {
                            AlbumDiag.swapLine(excludeVideoId,
                                    title, "  [terakhir] " + line);
                        }
                    }
                    AlbumDiag.swapOutcome(excludeVideoId, title,
                            "tampil belum tertukar: cache "
                                    + "negatif penukaran");
                    return null;
                }
            }
            if (AUDIO_SWAP_CACHE.size() > 500) AUDIO_SWAP_CACHE.clear();
            AlbumDiag.swapLine(excludeVideoId, title,
                    "cache penukaran: tidak hit");
            AlbumDiag.beginCapture();
            SwapOutcome outcome = new SwapOutcome();
            try {
                outcome = searchAudioVersionUncached(
                        title, artist, album, excludeVideoId,
                        durationSec, artistId, albumId,
                        deadlineMs, mode);
            } finally {
                outcomeDiagLines = AlbumDiag.endCapture();
            }
            Song found = outcome.song;
            // Gagal jaringan/429 tidak di-cache sebagai kosong.
            // Status ok per panggilan (bukan variabel bersama:
            // 8 penukaran paralel dulu bisa saling menimpa
            // statusnya dan mengunci kegagalan sebagai kosong).
            // Pass akun saja tidak boleh mengunci negatif:
            // pass anonim latar belakang harus tetap bisa
            // mencari sesudahnya.
            if (found != null || (mode == SWAP_FULL
                    && outcome.searchOk)) {
                AUDIO_SWAP_CACHE.put(key, new SwapEntry(
                        copySong(found), outcomeDiagLines));
            }
            AlbumDiag.swapOutcome(excludeVideoId, title,
                    found != null
                            ? "ditukar ke audio " + found.videoId
                                    + " (" + found.title + " — "
                                    + found.artist + ")"
                            : outcome.timedOut
                                ? "tampil belum tertukar: batas "
                                        + "waktu swap tercapai"
                                : "tampil belum tertukar: versi "
                                        + "audio belum ketemu");
            return found;
        }
    }

    private static SwapOutcome searchAudioVersionUncached(
            String title, String artist, String album,
            String excludeVideoId, int durationSec,
            String artistId, String albumId,
            long deadlineMs, int mode) {
        SwapOutcome out = new SwapOutcome();
        try {
            String cleanTitle = title == null ? "" : title
                    .replaceAll("(?i)\\s*[\\(\\[][^\\]\\)]*(official|video|audio|lyric|visualizer|mv)[^\\]\\)]*[\\)\\]]", "")
                    .trim();
            String cleanArtist = cleanArtistText(artist, artistId)
                    .replaceAll("(?i)\\s*-\\s*Topic$", "").trim();
            album = cleanAlbumText(album, albumId);
            String query = (cleanArtist + " " + cleanTitle).trim();
            AlbumDiag.swapLine(excludeVideoId, title,
                    "query swap: \"" + query + "\" | album asal: \""
                            + album
                            + "\" | durasi asal: " + durationSec
                            + " dtk | batas swap: "
                            + Math.max(0, swapRemainingMs(
                                    deadlineMs)) / 1000
                            + " dtk | hl/gl: " + ContentLocale.hl()
                            + "/" + ContentLocale.gl());
            if (query.isEmpty() || norm(cleanTitle).isEmpty()) {
                AlbumDiag.swapLine(excludeVideoId, title,
                        "query kosong, pencarian dibatalkan");
                return out;
            }
            // Perbedaan HP vs probe anonim: di HP yang masuk
            // akun, pencarian lama hanya mengirim Cookie tanpa
            // Authorization SAPISIDHASH/header klien, jadi
            // hasilnya bisa beda dari probe anonim yang 6/6.
            // Sekarang: coba terautentikasi dengan header yang
            // benar (sama seperti browse), lalu bila tidak ada
            // kandidat lolos, coba anonim persis seperti probe.
            // Ambang/skor tidak dilonggarkan di kedua jalur.
            boolean hasAuth = false;
            try {
                if (appContext != null) {
                    JSONObject a = new JSONObject(
                            Auth.authHeadersJson(appContext));
                    hasAuth = a.has("Cookie")
                            || a.has("Authorization");
                }
            } catch (Throwable ignored) {}
            if (!hasAuth && authCookie != null
                    && !authCookie.isEmpty()) {
                hasAuth = true;
            }
            boolean[] modes = hasAuth
                    ? (mode == SWAP_ACCOUNT_ONLY
                            ? new boolean[]{true}
                            : new boolean[]{true, false})
                    : new boolean[]{false};
            for (boolean useAuth : modes) {
                if (swapRemainingMs(deadlineMs) < 700) {
                    out.timedOut = true;
                    AlbumDiag.swapLine(excludeVideoId, title,
                            "batas waktu swap tercapai sebelum "
                                    + "jalur "
                                    + (useAuth ? "akun" : "anonim")
                                    + "; lagu tetap tampil");
                    break;
                }
                SwapOutcome one = searchAudioOnce(query, cleanTitle,
                        cleanArtist, album, excludeVideoId,
                        durationSec, useAuth, title, deadlineMs);
                out.searchOk = out.searchOk || one.searchOk;
                out.timedOut = out.timedOut || one.timedOut;
                if (one.song != null) {
                    out.song = one.song;
                    return out;
                }
                if (useAuth && modes.length > 1
                        && swapRemainingMs(deadlineMs) >= 700) {
                    AlbumDiag.swapLine(excludeVideoId, title,
                            "jalur akun tidak menghasilkan "
                                    + "kandidat lolos; mencoba "
                                    + "jalur anonim");
                }
            }
            // Kandidat audio resmi bisa tidak masuk 20 hasil
            // pertama query persis (judul feat/with, album
            // Various Artists): coba varian query inti --
            // tanpa kredit feat/with, dan dengan nama album --
            // Pass akun: varian juga akun. Pass penuh:
            // varian anonim sesudah exact akun+anonim.
            // Skor tidak dilonggarkan.
            if (out.searchOk) {
                String coreTitle = stripFeatCreditRaw(cleanTitle);
                java.util.LinkedHashSet<String> variants =
                        new java.util.LinkedHashSet<>();
                if (!coreTitle.isEmpty()
                        && !coreTitle.equalsIgnoreCase(cleanTitle)) {
                    variants.add((cleanArtist + " " + coreTitle)
                            .trim());
                }
                if (album != null && !album.trim().isEmpty()) {
                    variants.add((cleanArtist + " " + coreTitle
                            + " " + album.trim()).trim());
                    variants.add((coreTitle + " " + album.trim())
                            .trim());
                }
                variants.remove(query);
                for (String variant : variants) {
                    if (variant.isEmpty()) continue;
                    if (swapRemainingMs(deadlineMs) < 700) {
                        out.timedOut = true;
                        AlbumDiag.swapLine(excludeVideoId, title,
                                "batas waktu swap tercapai; "
                                        + "query varian dilewati, "
                                        + "lagu tetap tampil");
                        break;
                    }
                    AlbumDiag.swapLine(excludeVideoId, title,
                            "query varian: \"" + variant + "\"");
                    SwapOutcome one = searchAudioOnce(variant,
                            cleanTitle, cleanArtist, album,
                            excludeVideoId, durationSec,
                            mode == SWAP_ACCOUNT_ONLY && hasAuth,
                            title, deadlineMs);
                    out.searchOk = out.searchOk || one.searchOk;
                    out.timedOut = out.timedOut || one.timedOut;
                    if (one.song != null) {
                        out.song = one.song;
                        return out;
                    }
                }
            }
            return out;
        } catch (Exception e) {
            AlbumDiag.swapLine(excludeVideoId, title,
                    "pengecualian pencarian: "
                            + e.getClass().getSimpleName());
            return out;
        }
    }

    /** Judul tanpa kredit feat/with di kurung/ekor:
     *  "WATATI (feat. Aldo Ranks)" -> "WATATI". */
    private static String stripFeatCreditRaw(String title) {
        if (title == null) return "";
        String out = title.replaceAll(
                "(?i)\\s*[\\(\\[]\\s*(feat\\.?|ft\\.?|featuring|with)"
                        + "\\b[^\\)\\]]*[\\)\\]]", "")
                .replaceAll("(?i)\\s+(feat\\.?|ft\\.?|featuring)"
                        + "\\s+.*$", "")
                .trim();
        return out.isEmpty() ? title.trim() : out;
    }

    static class SwapScore {
        int score = -1;
        int diff = Integer.MAX_VALUE;
        String reject = "";
        String artistClean = "";
        boolean titleExact = false;
        boolean albumProofExact = false;
        boolean artistOk = false;
        boolean artistFieldIsAlbum = false;
    }

    /**
     * Penilaian satu kandidat swap, dipisah dari HTTP supaya
     * harness lokal menguji logika skor yang sama persis
     * dengan yang jalan di HP (bukan salinan bentuk kandidat
     * yang ditebak, akar harness v1.22.3 yang salah).
     */
    static SwapScore evaluateSwapCandidate(String cleanTitle,
            String cleanArtist, String album,
            String excludeVideoId, int durationSec, Song s) {
        SwapScore out = new SwapScore();
        String nt = norm(cleanTitle), na = norm(cleanArtist);
        String nal = norm(album);
        if (s == null || s.videoId.isEmpty()
                || s.videoId.equals(excludeVideoId)) {
            out.reject = (s == null
                    ? "tidak terparse"
                    : s.videoId.isEmpty()
                        ? "videoId kosong"
                        : "videoId sama dengan lagu asal");
            return out;
        }
        if (!s.musicVideoType.isEmpty()
                && !"MUSIC_VIDEO_TYPE_ATV".equals(s.musicVideoType)) {
            out.reject = ("bukan audio (video)");
            return out;
        }
        // ATV only: unknown/other types are not audio proof.
        if (!"MUSIC_VIDEO_TYPE_ATV".equals(s.musicVideoType)) {
            out.reject = ("jenis tidak membuktikan audio");
            return out;
        }
        String st2 = norm(s.title);
        // Artis gabungan tertaut (displayArtist)
        // ikut membuktikan kredit feat/with; field
        // artist tetap artis utama kandidat.
        String sa = norm((s.artist == null ? "" : s.artist)
                + " " + (s.displayArtist == null
                        ? "" : s.displayArtist));
        // Bukti soundtrack: kandidat audio resmi sering
        // berjudul "<lagu> (From \"<film>\")" dan albumnya
        // single berjudul sama, sedangkan album asal
        // "<film> (Original Motion Picture Soundtrack)".
        // Dulu akhiran From membuat judul hanya subset
        // (55) dan album single tak dapat bonus, jadi
        // kandidat benar Pritam berhenti di 115 < 140
        // (diagnostik HP Denny v1.22.1, durasi asal OMV
        // memang tidak ada). From yang nama filmnya
        // persis album asal tanpa suffix soundtrack kini
        // bukti album kuat dan judul intinya dinilai
        // exact; From film lain tidak dihitung.
        String nalFilm = filmCore(nal);
        String sal0 = norm(s.album);
        // Urutan segmen tidak tetap di server:
        // "WATATI [From Barbie The Album] (feat. Aldo
        // Ranks)", "(feat. Aldo Ranks) [From ...]",
        // From tanpa kurung, dan tanda kutip (hilang
        // saat normalisasi) semuanya bentuk yang sama.
        // Diagnostik v1.22.3 membuktikan bentuk pertama:
        // ekor sesudah "from" memuat kredit feat, jadi
        // perbandingan film utuh gagal dan judul inti
        // tidak terpotong (55+60+20=135). Segmen From
        // kini dibuang di posisi mana pun sambil
        // mempertahankan kredit feat/with sesudahnya;
        // album kandidat single "<lagu> [From <album>]"
        // juga bukti From yang sama.
        boolean[] fromTitle = {false};
        boolean[] fromCandAlbum = {false};
        String titleCore = stripFromSegment(st2, nal,
                nalFilm, fromTitle);
        stripFromSegment(sal0, nal, nalFilm,
                fromCandAlbum);
        boolean fromAlbum = fromTitle[0]
                || fromCandAlbum[0];
        String ntCore = stripFromSegment(nt, nal,
                nalFilm, new boolean[1]);
        // Label rilis + awalan "<artis> -" di judul
        // kandidat bukan bagian judul lagu.
        titleCore = stripReleaseLabels(titleCore);
        ntCore = stripReleaseLabels(ntCore);
        String saPre = sa.replaceAll(" topic$", "").trim();
        if (!saPre.isEmpty()
                && titleCore.startsWith(saPre + " ")
                && titleCore.length() > saPre.length() + 1) {
            String stripped = titleCore.substring(
                    saPre.length() + 1).trim();
            // Hanya bila hasilnya memang judul asal;
            // "BTS Cypher" nama artisnya bagian judul.
            if (stripped.equals(ntCore)
                    || stripped.equals(
                            featOnlySplit(ntCore)[0])) {
                titleCore = stripped;
            }
        }
        int score = 0;
        if (st2.isEmpty() || nt.isEmpty()) {
            out.reject = ("judul kosong");
            return out;
        }
        // Kredit feat/with boleh berpindah tempat:
        // asal "WATATI (feat. Aldo Ranks)" artis
        // KAROL G, kandidat audio resmi "WATATI
        // [From Barbie The Album]" artis gabungan
        // KAROL G & Aldo Ranks. Dulu itu hanya subset
        // 55 + artis 60 + album 20 = 135 < 140 dan
        // lagunya hilang di semua album Various
        // Artists sejenis. Inti exact + nama kredit
        // terbukti di sisi lain = exact 100.
        String candPool = sa + " " + sal0 + " " + st2;
        String origPool = na + " " + nal + " " + nt;
        // Artis dinilai lebih dulu: judul dwibahasa di
        // bawah hanya exact bila artisnya memang sama,
        // bukan sekadar judulnya mirip.
        String saClean = sa.replaceAll(" topic$", "").trim();
        boolean artistOk = !na.isEmpty() && !saClean.isEmpty()
                && (saClean.equals(na)
                || tokenSubset(saClean, na)
                || tokenSubset(na, saClean));
        // Judul dwibahasa: asal "사랑인가 봐 Love, Maybe"
        // artis MeloMance, kandidat audio resmi hanya
        // "Love, Maybe" artis sama di album OST lain.
        // Dulu itu subset 55 + artis 60 = 115 < 140 dan
        // lagunya hilang. Satu bagian judul yang utuh
        // (bagian aksara/bahasa lain dibuang seluruhnya,
        // bukan dipotong di tengah) + artis sama kini
        // exact 100; aturan umumnya di
        // bilingualTitleExact, semua bahasa/aksara.
        boolean titleExact = titleCoreExact(titleCore,
                ntCore, candPool, origPool)
                || (artistOk && bilingualTitleExact(
                        titleCore, ntCore, s.title,
                        cleanTitle, candPool, origPool));
        if (titleExact) score += 100;
        else if (tokenSubset(featSplit(titleCore)[0],
                        featSplit(ntCore)[0])
                || tokenSubset(featSplit(ntCore)[0],
                        featSplit(titleCore)[0])) {
            score += 55;
        } else if ((hasNonLatin(s.title)
                        != hasNonLatin(cleanTitle))
                && norm(s.album).equals(nal)
                && !nal.isEmpty()
                && durationSec > 0
                && s.durationSec > 0
                && Math.abs(s.durationSec
                        - durationSec) <= 3) {
            // Judul aksara lain vs transliterasi:
            // album persis + durasi persis yang
            // membuktikan; artis tetap digerbang di
            // bawah. Tanpa durasi diketahui tidak
            // dipakai.
            score += 55;
        } else {
            out.reject = ("judul tidak cocok");
            return out;
        }
        // Varian lain (Reprise/Instrumental/Unplugged/
        // live/remix/dll) bukan rekaman yang sama,
        // kecuali lagu asalnya sendiri varian itu.
        // Tanpa ini "Bulleya (Reprise)" mengalahkan
        // "Bulleya" asli karena albumnya Deluxe.
        boolean wrongVariant = false;
        String variantWord = "";
        for (String vw : new String[]{"reprise",
                "instrumental", "unplugged", "live",
                "remix", "karaoke", "acoustic", "sped",
                "slowed", "nightcore", "cover", "demo",
                "mix", "trending", "explicit",
                "clean"}) {
            if (tokenSubset(vw, titleCore)
                    && !tokenSubset(vw, ntCore)) {
                wrongVariant = true;
                variantWord = vw;
                break;
            }
        }
        if (wrongVariant) {
            out.reject = ("varian lain (" + variantWord
                    + "), skor judul " + score);
            return out;
        }
        boolean albumExact = !nal.isEmpty()
                && sal0.equals(nal);
        // Bentuk subtitle kandidat ambigu sesudah
        // kolom jumlah pemutaran: [pemutaran, album]
        // terbaca artis=album/album kosong, atau
        // [pemutaran, album, artis] terbaca tertukar.
        // Judul exact + field artis persis album asal
        // adalah bukti album, bukan artis beda.
        String candArtistOnly = norm(s.artist == null
                ? "" : s.artist).replaceAll(" topic$", "").trim();
        String candDisplayOnly = norm(s.displayArtist == null
                ? "" : s.displayArtist)
                .replaceAll(" topic$", "").trim();
        boolean artistFieldIsAlbum = titleExact
                && sal0.isEmpty()
                && !nal.isEmpty()
                && (candArtistOnly.equals(nal)
                        || candDisplayOnly.equals(nal))
                && (candArtistOnly.isEmpty()
                        || candArtistOnly.equals(nal))
                && (candDisplayOnly.isEmpty()
                        || candDisplayOnly.equals(nal))
                && !na.equals(nal);
        boolean swappedArtistAlbum = titleExact
                && !na.isEmpty()
                && (candArtistOnly.equals(nal)
                        || candDisplayOnly.equals(nal))
                && sal0.equals(na);
        if (swappedArtistAlbum) artistOk = true;
        boolean albumProofExact = albumExact
                || artistFieldIsAlbum
                || swappedArtistAlbum;
        out.titleExact = titleExact;
        out.albumProofExact = albumProofExact;
        out.artistOk = artistOk;
        out.artistFieldIsAlbum = artistFieldIsAlbum;
        out.artistClean = saClean;
        int durDiff = (durationSec > 0
                && s.durationSec > 0)
                ? Math.abs(s.durationSec - durationSec)
                : Integer.MAX_VALUE;
        // From persis + judul inti exact adalah bukti
        // album kuat. Untuk artis cocok, durasi asal
        // OMV yang tidak ada (0) tidak menghukum:
        // exact 100 + artis 60 + From 40 lolos tanpa
        // bonus durasi. Untuk artis beda (penyanyi vs
        // komposer) bukti From saja belum cukup bila
        // durasi tak diketahui — film bernama sama
        // versi lain (Aladdin 1992 vs 2019) bisa ikut
        // lolos — jadi tetap perlu durasi dekat yang
        // diketahui.
        boolean fromProof = fromAlbum && titleExact
                && durDiff <= 8;
        // Album Various Artists: artis asal/kandidat
        // "Various Artists" bukan identitas lagu;
        // judul exact + album persis/From persis
        // yang membuktikan, artis asli kandidat
        // tidak ditolak sebagai artis beda.
        boolean vaProof = titleExact
                && (albumProofExact || fromAlbum)
                && (isVariousArtists(na)
                        || isVariousArtists(saClean)
                        || tokenSubset("various artists",
                                saClean)
                        || tokenSubset("artis beragam",
                                saClean)
                        || tokenSubset("berbagai artis",
                                saClean));
        if (!na.isEmpty() && !saClean.isEmpty()
                && !artistOk && !artistFieldIsAlbum
                && !fromProof && !vaProof) {
            out.reject = ("artis beda tanpa bukti "
                    + "soundtrack, skor judul " + score);
            return out;
        }
        if (!na.isEmpty() && saClean.isEmpty()
                && !albumProofExact && !fromProof
                && !vaProof) {
            out.reject = ("artis kandidat kosong dan "
                    + "album tidak persis, skor judul "
                    + score);
            return out;
        }
        if (na.isEmpty() && !albumProofExact
                && !fromProof && !vaProof) {
            out.reject = ("tanpa artis asal dan album "
                    + "tidak persis, skor judul " + score);
            return out;
        }
        if (artistOk) {
            score += 60;
            if (sa.endsWith(" topic")) score += 15;
        } else if (fromProof || vaProof) {
            score += 60;
        }
        if (!nal.isEmpty()
                && (!s.album.isEmpty()
                        || artistFieldIsAlbum)) {
            // From "<film>" persis = bonus album penuh,
            // sama seperti album kandidat persis asal;
            // tidak dihitung ganda.
            if (albumProofExact
                    || (fromAlbum && titleExact)) score += 40;
            else if (tokenSubset(sal0, nal)
                    || tokenSubset(nal, sal0)) score += 20;
        }
        int diff = Integer.MAX_VALUE;
        if (durationSec > 0 && s.durationSec > 0) {
            diff = Math.abs(s.durationSec - durationSec);
            if (diff <= 3) score += 40;
            else if (diff <= 8) score += 25;
            else if (diff <= 20) score += 8;
            else score -= 30;
        }
            out.score = score;
            out.diff = diff;
            out.titleExact = titleExact;
            out.albumProofExact = albumProofExact;
            out.artistOk = artistOk;
            out.artistFieldIsAlbum = artistFieldIsAlbum;
            out.artistClean = saClean;
            return out;
    }

    private static SwapOutcome searchAudioOnce(String query,
            String cleanTitle, String cleanArtist, String album,
            String excludeVideoId, int durationSec,
            boolean useAuth, String diagTitle,
            long deadlineMs) {
        SwapOutcome out = new SwapOutcome();
        String mode = useAuth ? "akun" : "anonim";
        try {
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20250101.01.00",
                    "hl", ContentLocale.hl(), "gl", ContentLocale.gl(),
                    "utcOffsetMinutes", utcOffsetMinutes());
            JSONObject payload = obj("context", obj("client", client),
                    "query", query,
                    "params", "EgWKAQIIAWoMEA4QChADEAQQCRAF"); // songs
            JSONObject headers = obj("Content-Type", "application/json",
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/141.0.0.0 Safari/537.36",
                    "Origin", "https://music.youtube.com",
                    "Referer", "https://music.youtube.com/",
                    "X-Origin", "https://music.youtube.com",
                    "X-YouTube-Client-Name", "67",
                    "X-YouTube-Client-Version", "1.20250101.01.00",
                    "Accept-Language", ContentLocale.hl() + "-"
                            + ContentLocale.gl() + ","
                            + ContentLocale.hl()
                            + ";q=0.9,en;q=0.8");
            if (useAuth) {
                boolean put = false;
                try {
                    if (appContext != null) {
                        JSONObject auth = new JSONObject(
                                Auth.authHeadersJson(appContext));
                        java.util.Iterator<String> it = auth.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            headers.put(k, auth.get(k));
                            put = true;
                        }
                    }
                } catch (Throwable ignored) {}
                if (!put && authCookie != null
                        && !authCookie.isEmpty()) {
                    headers.put("Cookie", authCookie);
                    String auth = sapisidHashAuth();
                    if (!auth.isEmpty()) {
                        headers.put("Authorization", auth);
                        headers.put("X-Goog-AuthUser", "0");
                    }
                }
            }
            HttpResult r = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                long remaining = swapRemainingMs(deadlineMs);
                if (remaining < 700) {
                    out.timedOut = true;
                    AlbumDiag.swapLine(excludeVideoId, diagTitle,
                            "batas waktu swap tercapai sebelum "
                                    + "pencarian " + mode
                                    + "; lagu tetap tampil");
                    return out;
                }
                // Connect + read tidak boleh melewati
                // anggaran total lagu ini.
                int connectMs = (int) Math.max(500,
                        Math.min(2500, remaining / 2));
                int readMs = (int) Math.max(500,
                        Math.min(4500,
                                remaining - connectMs));
                long t0 = System.currentTimeMillis();
                r = http("POST",
                        "https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
                        headers, payload.toString(),
                        connectMs, readMs);
                long ms = System.currentTimeMillis() - t0;
                AlbumDiag.swapLine(excludeVideoId, diagTitle,
                        "pencarian " + mode + " percobaan "
                                + (attempt + 1) + ": HTTP "
                                + r.status + " dalam " + ms + " ms"
                                + (r.status < 0
                                    ? " (" + diagHttpError(r.body)
                                        + ")" : ""));
                if (r.status == 200) break;
                // 429/timeout sesaat dicoba sekali lagi;
                // status lain langsung ke jalur berikutnya.
                if ((r.status == 429 || r.status < 0)
                        && attempt == 0
                        && swapRemainingMs(deadlineMs) > 3500) {
                    AlbumDiag.swapLine(excludeVideoId, diagTitle,
                            "retry sesudah jeda singkat ("
                                    + (r.status == 429
                                        ? "rate-limit" : "jaringan")
                                    + ")");
                    try { Thread.sleep(Math.min(700,
                            Math.max(0, swapRemainingMs(
                                    deadlineMs) - 3000))); }
                    catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    continue;
                }
                break;
            }
            if (r == null || r.status != 200) {
                if (swapRemainingMs(deadlineMs) < 700) {
                    out.timedOut = true;
                }
                return out;
            }
            JSONObject root = new JSONObject(r.body);
            out.searchOk = true;
            List<JSONObject> items = new ArrayList<>();
            findAll(root, "musicResponsiveListItemRenderer", items);
            AlbumDiag.swapLine(excludeVideoId, diagTitle,
                    "kandidat dari server (" + mode + "): "
                            + items.size());
            String nt = norm(cleanTitle), na = norm(cleanArtist);
            String nal = norm(album);
            Song best = null;
            int bestScore = -1;
            int bestDiff = Integer.MAX_VALUE;
            for (JSONObject it : items) {
                Song s = parseSearchSong(it);
                StringBuilder cand = new StringBuilder();
                if (s != null) {
                    String candArtist = s.displayArtist != null
                            && !s.displayArtist.isEmpty()
                            ? s.displayArtist : s.artist;
                    cand.append("kandidat [").append(mode)
                            .append("] \"").append(s.title)
                            .append("\" — ").append(candArtist)
                            .append(" | album \"").append(s.album)
                            .append("\" | durasi mentah ")
                            .append(s.durationRaw.isEmpty()
                                    ? "(tidak ada)" : s.durationRaw)
                            .append(" terparse ")
                            .append(s.durationSec)
                            .append(" dtk | jenis ")
                            .append(s.musicVideoType.isEmpty()
                                    ? "(tidak ada)"
                                    : s.musicVideoType)
                            .append(" | ").append(s.videoId);
                }
                // Semua kandidat dicatat internal; render
                // diagnostik yang meringkasnya. Batas 24 lama
                // bisa menyembunyikan kandidat terbaik bila
                // server mengembalikan lebih banyak hasil.
                SwapScore evaluated = evaluateSwapCandidate(
                        cleanTitle, cleanArtist, album,
                        excludeVideoId, durationSec, s);
                if (!evaluated.reject.isEmpty()) {
                    if (s != null) {
                        AlbumDiag.swapLine(excludeVideoId,
                                diagTitle, cand
                                        + " -> ditolak: "
                                        + evaluated.reject);
                    }
                    continue;
                }
                int score = evaluated.score;
                int diff = evaluated.diff;
                boolean titleExact = evaluated.titleExact;
                boolean albumProofExact =
                        evaluated.albumProofExact;
                boolean artistOk = evaluated.artistOk;
                boolean artistFieldIsAlbum =
                        evaluated.artistFieldIsAlbum;
                String saClean = evaluated.artistClean;
                AlbumDiag.swapLine(excludeVideoId, diagTitle,
                        cand + " -> skor " + score
                                + (score >= 140
                                    ? " (lolos ambang 140)"
                                    : " (di bawah ambang 140)"));
                // Seri skor: durasi paling persis menang, bukan
                // urutan hasil search (v1.7.2 DRIP).
                if (score > bestScore
                        || (score == bestScore && diff < bestDiff)) {
                    bestScore = score;
                    bestDiff = diff;
                    best = s;
                }
                // Judul + album persis (dan artis cocok atau
                // artis asal/kandidat memang kosong sesudah
                // teks pemutaran dibuang) adalah bukti cukup:
                // langsung lolos dari jalur ini, tanpa menunggu
                // kandidat lain, jalur anonim, atau varian.
                // iqro'/TOO LATE: kandidat persis Raim Laode /
                // Putri Ariani tidak lagi ditolak artis beda.
                boolean exactProof = titleExact
                        && albumProofExact
                        && (artistOk || na.isEmpty()
                                || saClean.isEmpty()
                                || artistFieldIsAlbum)
                        && score >= 140;
                if (exactProof || score >= 240) {
                    bestScore = score;
                    bestDiff = diff;
                    best = s;
                    break;
                }
            }
            AlbumDiag.swapLine(excludeVideoId, diagTitle,
                    "skor terbaik (" + mode + "): "
                            + (best == null ? "tidak ada kandidat"
                                    : bestScore + " untuk "
                                        + best.videoId));
            if (bestScore >= 140) out.song = best;
            return out;
        } catch (Exception e) {
            AlbumDiag.swapLine(excludeVideoId, diagTitle,
                    "pengecualian pencarian " + mode + ": "
                            + e.getClass().getSimpleName());
            return out;
        }
    }

    private static String diagHttpError(String body) {
        String b = body == null ? "" : body;
        if (b.contains("SocketTimeout")) return "timeout";
        if (b.contains("UnknownHost")) return "DNS/gagal host";
        if (b.contains("ConnectException")) return "gagal konek";
        if (b.contains("SSL")) return "SSL";
        return b.length() > 80 ? b.substring(0, 80) : b;
    }


    private static String norm(String s) {
        if (s == null) return "";
        // Unicode: judul non-Latin tidak kosong (H1/mega4);
        // diakritik dilipat, aksara lain dipertahankan.
        String n = java.text.Normalizer.normalize(s,
                java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{Mn}+", "")
                .toLowerCase(java.util.Locale.ROOT);
        // Kelas tanda baca yang sama di semua album:
        // apostrof hilang ("don't" = "dont"), & = and
        // ("Earth, Wind & Fire" = "... and Fire").
        n = n.replace("&", " and ")
                .replaceAll("['\u2019\u02bc`]", "");
        n = n.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
        if (n.isEmpty()) return n;
        // Kanonik token: pt=part, ft/featuring=feat,
        // vol=volume, angka Romawi sesudah part/volume,
        // dan deret digit tunggal digabung ("1 2 3"="123",
        // "24 7"="247" dari "24/7").
        String[] toks = n.split(" ");
        StringBuilder out = new StringBuilder();
        String prev = "";
        for (String t : toks) {
            if (t.equals("pt")) t = "part";
            else if (t.equals("ft") || t.equals("featuring")) {
                t = "feat";
            } else if (t.equals("vol")) t = "volume";
            if (prev.equals("part") || prev.equals("volume")) {
                String r = romanValue(t);
                if (!r.isEmpty()) t = r;
            }
            boolean digit = t.matches("\\d+");
            boolean prevDigit = prev.matches("\\d+");
            if (out.length() > 0 && !(digit && prevDigit)) {
                out.append(' ');
            }
            out.append(t);
            prev = t;
        }
        return out.toString();
    }

    private static String romanValue(String t) {
        switch (t) {
            case "i": return "1";
            case "ii": return "2";
            case "iii": return "3";
            case "iv": return "4";
            case "v": return "5";
            case "vi": return "6";
            case "vii": return "7";
            case "viii": return "8";
            case "ix": return "9";
            case "x": return "10";
            default: return "";
        }
    }

    /** Buang segmen "from <film/album>" dari judul/album
     *  ternormalisasi di posisi mana pun, mempertahankan
     *  segmen sesudahnya (kredit feat/with, varian, label):
     *  "watati from barbie the album feat aldo ranks" ->
     *  "watati feat aldo ranks"; "watati feat aldo ranks
     *  from barbie the album" -> sama. proof[0] hanya true
     *  bila nama sesudah From persis inti album asal
     *  (nalFilm); album generik ("the album") boleh dibuang
     *  sebagai segmen persis nama album, tapi bukan bukti.
     *  Judul yang memang memuat kata from ("escape from
     *  la") tidak disentuh kecuali segmennya persis album
     *  asal. */
    private static String stripFromSegment(String src,
            String nal, String nalFilm, boolean[] proof) {
        if (src == null || src.isEmpty()) return "";
        // Batas segmen sesudah nama film: kredit, varian,
        // dan label rilis. Nama film sendiri dicoba utuh
        // dulu dan pada tiap batas, jadi film yang namanya
        // memuat kata batas tetap bisa cocok persis.
        String[] bounds = {" feat ", " with ", " reprise ",
                " instrumental ", " unplugged ", " live ",
                " remix ", " karaoke ", " acoustic ",
                " sped ", " slowed ", " nightcore ",
                " cover ", " demo ", " mix ", " trending ",
                " explicit ", " clean ", " official ",
                " lyric ", " lyrics ", " visualizer ",
                " remaster ", " remastered ", " version ",
                " audio ", " video "};
        int searchFrom = 0;
        while (searchFrom < src.length()) {
            int fi;
            int tailStart;
            if (searchFrom == 0 && src.startsWith("from ")) {
                fi = 0;
                tailStart = 5;
            } else {
                fi = src.indexOf(" from ", searchFrom);
                if (fi < 0) break;
                tailStart = fi + 6;
            }
            String tail = src.substring(tailStart).trim();
            // Kandidat segmen: ekor utuh + ekor sebelum
            // tiap kata batas (yang terpanjang dicoba dulu
            // supaya sisa segmen tidak tertinggal).
            java.util.List<Integer> cuts =
                    new java.util.ArrayList<>();
            cuts.add(tail.length());
            for (String b : bounds) {
                int bi = tail.indexOf(b);
                while (bi > 0) {
                    cuts.add(bi);
                    bi = tail.indexOf(b, bi + 1);
                }
            }
            // Varian/label di ujung tanpa kata sesudahnya.
            for (String b : bounds) {
                String endWord = b.trim();
                if (tail.endsWith(" " + endWord)) {
                    cuts.add(tail.length()
                            - endWord.length() - 1);
                }
            }
            cuts.sort(java.util.Collections.reverseOrder());
            for (int cut : cuts) {
                if (cut <= 0) continue;
                String segment = tail.substring(0, cut).trim();
                String segmentFilm = filmCore(segment);
                boolean filmMatch = !nalFilm.isEmpty()
                        && (segmentFilm.equals(nalFilm)
                        // From nama pendek soundtrack panjang
                        // ("From Spider-Man Across the
                        // Spider-Verse" vs album "... Soundtrack
                        // From and Inspired by..."): subset
                        // dua arah hanya bila sisi pendeknya
                        // >=2 kata, supaya "From LA"/"From
                        // Frozen" tidak jadi bukti album lain.
                        || (segmentFilm.contains(" ")
                                && tokenSubset(segmentFilm,
                                        nalFilm))
                        || (nalFilm.contains(" ")
                                && tokenSubset(nalFilm,
                                        segmentFilm)));
                boolean albumMatch = !nal.isEmpty()
                        && segment.equals(nal);
                if (!filmMatch && !albumMatch) continue;
                if (filmMatch && proof != null) proof[0] = true;
                String prefix = src.substring(0, fi).trim();
                String rest = tail.substring(cut).trim();
                String out = (prefix + " " + rest)
                        .replaceAll("\\s+", " ").trim();
                return out;
            }
            searchFrom = tailStart;
        }
        return src;
    }

    /** Inti nama film/album: suffix soundtrack/edisi dan
     *  frasa "the motion picture"/"the album" dibuang,
     *  jadi "(From The Motion Picture \"Barbie\")" dan
     *  album "Barbie The Album" bertemu di "barbie", dan
     *  Ae Dil tetap "ae dil hai mushkil". Album generik
     *  "The Album" sendiri menjadi kosong (tanpa bukti). */
    private static String filmCore(String n) {
        String out = stripSoundtrackSuffix(n == null ? "" : n);
        out = out.replaceAll(
                "\\b(the )?(original )?(motion picture|movie)\\b",
                " ").replaceAll("\\s+", " ").trim();
        if (out.endsWith(" the album")) {
            out = out.substring(0,
                    out.length() - " the album".length()).trim();
        }
        if (out.startsWith("the ")) out = out.substring(4).trim();
        if (out.equals("the album") || out.equals("album")) {
            return "";
        }
        return out;
    }

    /** Pisah kredit feat/with ternormalisasi:
     *  "watati feat aldo ranks" -> ["watati","aldo ranks"];
     *  tanpa kredit -> [judul, ""]. "with" hanya bila ada
     *  kata sebelum dan sesudahnya. */
    private static String[] featSplit(String n) {
        if (n == null) return new String[]{"", ""};
        for (String marker : new String[]{" feat ", " with "}) {
            // "feat" didahulukan: "Boy With Luv (feat. Halsey)"
            // with-nya bagian judul, bukan kredit.
            int i = n.indexOf(marker);
            if (i > 0 && i + marker.length() < n.length()) {
                return new String[]{
                        n.substring(0, i).trim(),
                        n.substring(i + marker.length()).trim()};
            }
        }
        return new String[]{n, ""};
    }

    /** Judul inti exact sesudah kredit feat/with dan label
     *  official-audio dibuang, dengan syarat nama kredit
     *  yang dibuang terbukti ada di sisi lain (artis/judul/
     *  album kandidat atau asal) -- "Dance With Me" tidak
     *  menjadi exact melawan "Dance" artis lain. */
    private static String[] featOnlySplit(String n) {
        int i = n == null ? -1 : n.indexOf(" feat ");
        if (i > 0 && i + 6 < n.length()) {
            return new String[]{n.substring(0, i).trim(),
                    n.substring(i + 6).trim()};
        }
        return new String[]{n == null ? "" : n, ""};
    }

    private static boolean titleCoreExact(String candTitle,
            String origTitle, String candPool, String origPool) {
        // Kredit feat didahulukan dan sisi lain tidak ikut
        // dipotong di "with": "Boy With Luv (feat. Halsey)"
        // vs kandidat "Boy With Luv" harus exact, with-nya
        // bagian judul. Tanpa feat di kedua sisi, barulah
        // kredit with ("Barbie World with Aqua") dipisah.
        String[] c = featOnlySplit(candTitle);
        String[] o = featOnlySplit(origTitle);
        if (c[1].isEmpty() && o[1].isEmpty()) {
            c = featSplit(candTitle);
            o = featSplit(origTitle);
        }
        if (!c[0].equals(o[0]) || c[0].isEmpty()) return false;
        String oTail = o[1].replaceAll("\\bmore\\b", " ")
                .replaceAll("\\s+", " ").trim();
        String cTail = c[1].replaceAll("\\bmore\\b", " ")
                .replaceAll("\\s+", " ").trim();
        if (!oTail.isEmpty() && !oTail.equals(cTail)
                && !tokenSubset(oTail, candPool)) return false;
        if (!cTail.isEmpty() && !cTail.equals(oTail)
                && !tokenSubset(cTail, origPool)) return false;
        return true;
    }

    /** Kata varian/kualifikasi: segmen berisi kata ini
     *  bukan judul alternatif bahasa lain, melainkan
     *  rekaman lain (Instrumental/Live/Part 2/dll). */
    private static final String[] QUALIFIER_WORDS = {
            "reprise", "instrumental", "unplugged", "live",
            "remix", "karaoke", "acoustic", "sped",
            "slowed", "nightcore", "cover", "demo", "mix",
            "trending", "explicit", "clean", "part",
            "volume", "chapter", "episode", "version",
            "edition", "original"};

    /**
     * Judul dwibahasa exact, umum untuk semua bahasa dan
     * aksara. Satu sisi boleh hanya memuat satu bagian
     * judul yang utuh dari sisi lain yang dwibahasa
     * ("사랑인가 봐 Love, Maybe" vs "Love, Maybe", atau
     * sebaliknya), atau kedua sisi dwibahasa dengan
     * bagian yang sama persis walau urutannya tertukar.
     * Bagian ditentukan dua cara yang saling melengkapi:
     * run aksara Unicode (Hangul/Latin, kana/Latin,
     * Arab/Latin, Kiril/Latin, dst) dan segmen pemisah
     * kuat di judul mentah (kurung/slash/pipe, untuk
     * dwibahasa seaksara seperti "Amor Eterno (Eternal
     * Love)"). Potongan di tengah bagian ("Love" saja,
     * "사랑인가" saja, melintasi batas "봐 Love") bukan
     * bagian utuh dan tidak exact. Pemanggil wajib
     * menggerbang artis sama; varian lain tetap ditolak
     * pemeriksaan varian dan kualifikasi di sini.
     */
    private static boolean bilingualTitleExact(
            String candTitle, String origTitle,
            String candRaw, String origRaw,
            String candPool, String origPool) {
        String[] c = featOnlySplit(candTitle);
        String[] o = featOnlySplit(origTitle);
        if (c[1].isEmpty() && o[1].isEmpty()) {
            c = featSplit(candTitle);
            o = featSplit(origTitle);
        }
        if (c[0].isEmpty() || o[0].isEmpty()
                || c[0].equals(o[0])) {
            return false;
        }
        String oTail = o[1].replaceAll("\\bmore\\b", " ")
                .replaceAll("\\s+", " ").trim();
        String cTail = c[1].replaceAll("\\bmore\\b", " ")
                .replaceAll("\\s+", " ").trim();
        if (!oTail.isEmpty() && !oTail.equals(cTail)
                && !tokenSubset(oTail, candPool)) return false;
        if (!cTail.isEmpty() && !cTail.equals(oTail)
                && !tokenSubset(cTail, origPool)) return false;
        java.util.List<java.util.List<String>> candSegs =
                titlePartSegmentations(c[0], candRaw);
        java.util.List<java.util.List<String>> origSegs =
                titlePartSegmentations(o[0], origRaw);
        if (meaningfulTitlePart(c[0])) {
            for (java.util.List<String> seg : origSegs) {
                if (seg.contains(c[0])) return true;
            }
        }
        if (meaningfulTitlePart(o[0])) {
            for (java.util.List<String> seg : candSegs) {
                if (seg.contains(o[0])) return true;
            }
        }
        for (java.util.List<String> cs : candSegs) {
            for (java.util.List<String> os : origSegs) {
                java.util.List<String> a =
                        new ArrayList<>(cs);
                java.util.List<String> b =
                        new ArrayList<>(os);
                java.util.Collections.sort(a);
                java.util.Collections.sort(b);
                if (a.equals(b)) return true;
            }
        }
        return false;
    }

    /** Bagian judul cukup berarti untuk membuktikan:
     *  minimal dua huruf, jadi "A (사랑)" vs "A" tidak
     *  exact hanya dari satu huruf. */
    private static boolean meaningfulTitlePart(String part) {
        int letters = 0;
        for (int i = 0; i < part.length();) {
            int cp = part.codePointAt(i);
            if (Character.isLetter(cp)) letters++;
            i += Character.charCount(cp);
        }
        return letters >= 2;
    }

    /** Segmentasi bagian judul yang sah: cara aksara dari
     *  judul inti ternormalisasi dan cara pemisah dari
     *  judul mentah. Segmentasi yang memuat bagian
     *  kualifikasi murni ("part 2", "instrumental")
     *  dibuang: sisi itu rekaman berkualifikasi, bukan
     *  dwibahasa polos. */
    private static java.util.List<java.util.List<String>>
            titlePartSegmentations(String core, String raw) {
        java.util.List<java.util.List<String>> out =
                new ArrayList<>();
        java.util.List<String> byScript =
                scriptTitleParts(core);
        if (validTitleParts(byScript)) out.add(byScript);
        java.util.List<String> bySeparator =
                separatorTitleParts(raw);
        if (validTitleParts(bySeparator)
                && !out.contains(bySeparator)) {
            out.add(bySeparator);
        }
        return out;
    }

    private static boolean validTitleParts(
            java.util.List<String> parts) {
        if (parts == null || parts.size() < 2) return false;
        for (String part : parts) {
            if (part.isEmpty() || qualifierOnlyPart(part)) {
                return false;
            }
        }
        return true;
    }

    /** Bagian yang isinya hanya kata kualifikasi/angka:
     *  "part 2", "instrumental", "live version". */
    private static boolean qualifierOnlyPart(String part) {
        boolean qualifier = false;
        for (String token : part.split(" ")) {
            if (token.matches("\\d+")) continue;
            boolean known = false;
            for (String q : QUALIFIER_WORDS) {
                if (q.equals(token)) { known = true; break; }
            }
            if (!known) return false;
            qualifier = true;
        }
        return qualifier;
    }

    /** Bagian judul menurut run aksara Unicode: token
     *  beraksara sama/serumpun menyatu, batas aksara
     *  lain memisah. Han serumpun dengan kana/Hangul/
     *  Bopomofo (kanji/hanja dalam judul Jepang/Korea
     *  tidak memecah bagiannya); angka netral menempel
     *  ke bagian sebelumnya. Token campuran tanpa spasi
     *  ("뛰어jump" sesudah normalisasi, "夜に駆けるracing")
     *  dipecah di batas aksara tak serumpun. */
    private static java.util.List<String> scriptTitleParts(
            String core) {
        java.util.List<String> unitText = new ArrayList<>();
        java.util.List<java.util.Set<
                Character.UnicodeScript>> unitScripts =
                new ArrayList<>();
        for (String token : core.split(" ")) {
            if (token.isEmpty()) continue;
            StringBuilder run = new StringBuilder();
            java.util.Set<Character.UnicodeScript> scripts =
                    new HashSet<>();
            for (int i = 0; i < token.length();) {
                int cp = token.codePointAt(i);
                Character.UnicodeScript script =
                        letterScript(cp);
                if (script != null && !scripts.isEmpty()
                        && !scripts.contains(script)
                        && !compatibleWithAny(script,
                                scripts)) {
                    unitText.add(run.toString());
                    unitScripts.add(scripts);
                    run = new StringBuilder();
                    scripts = new HashSet<>();
                }
                run.appendCodePoint(cp);
                if (script != null) scripts.add(script);
                i += Character.charCount(cp);
            }
            if (run.length() > 0) {
                unitText.add(run.toString());
                unitScripts.add(scripts);
            }
        }
        java.util.List<String> parts = new ArrayList<>();
        java.util.Set<Character.UnicodeScript> partScripts =
                null;
        for (int i = 0; i < unitText.size(); i++) {
            java.util.Set<Character.UnicodeScript> scripts =
                    unitScripts.get(i);
            boolean merge = partScripts != null
                    && (scripts.isEmpty()
                            || partScripts.isEmpty()
                            || !java.util.Collections.disjoint(
                                    scripts, partScripts)
                            || compatibleSets(scripts,
                                    partScripts));
            if (merge) {
                int last = parts.size() - 1;
                parts.set(last,
                        parts.get(last) + " " + unitText.get(i));
                partScripts.addAll(scripts);
            } else {
                parts.add(unitText.get(i));
                partScripts = new HashSet<>(scripts);
            }
        }
        return parts;
    }

    private static Character.UnicodeScript letterScript(
            int cp) {
        if (!Character.isLetter(cp)) return null;
        Character.UnicodeScript script =
                Character.UnicodeScript.of(cp);
        if (script == Character.UnicodeScript.COMMON
                || script == Character.UnicodeScript.INHERITED
                || script == Character.UnicodeScript.UNKNOWN) {
            return null;
        }
        return script;
    }

    private static boolean compatibleWithAny(
            Character.UnicodeScript script,
            java.util.Set<Character.UnicodeScript> scripts) {
        for (Character.UnicodeScript other : scripts) {
            if (compatibleScripts(script, other)) {
                return true;
            }
        }
        return false;
    }

    private static boolean compatibleSets(
            java.util.Set<Character.UnicodeScript> a,
            java.util.Set<Character.UnicodeScript> b) {
        for (Character.UnicodeScript script : a) {
            if (compatibleWithAny(script, b)) return true;
        }
        return false;
    }

    /** Aksara yang lazim bercampur dalam satu bahasa:
     *  Han dengan kana/Hangul/Bopomofo, hiragana dengan
     *  katakana. Aksara lain hanya serumpun dengan
     *  dirinya, jadi batasnya batas bahasa. */
    private static boolean compatibleScripts(
            Character.UnicodeScript a,
            Character.UnicodeScript b) {
        if (a == b) return true;
        Character.UnicodeScript han =
                Character.UnicodeScript.HAN;
        if (a == han || b == han) {
            Character.UnicodeScript other = a == han ? b : a;
            return other == Character.UnicodeScript.HIRAGANA
                    || other == Character.UnicodeScript.KATAKANA
                    || other == Character.UnicodeScript.HANGUL
                    || other == Character.UnicodeScript.BOPOMOFO;
        }
        return (a == Character.UnicodeScript.HIRAGANA
                        && b == Character.UnicodeScript.KATAKANA)
                || (a == Character.UnicodeScript.KATAKANA
                        && b == Character.UnicodeScript.HIRAGANA);
    }

    /** Bagian judul menurut pemisah kuat judul mentah:
     *  kurung (termasuk kurung lebar CJK), slash, pipe,
     *  tilde. Dash/titik dua tidak dipakai: itu penanda
     *  subjudul, bukan judul alternatif. Segmen kredit
     *  feat, From, label rilis, dan konteks OST dibuang;
     *  segmen berisi kata kualifikasi membatalkan cara
     *  ini ("Love, Maybe (Instrumental)" bukan
     *  dwibahasa), cara aksara tetap dinilai terpisah. */
    private static java.util.List<String>
            separatorTitleParts(String raw) {
        java.util.List<String> parts = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return parts;
        String split = raw.replaceAll(
                "[\\(\\)\\[\\]\\{\\}<>\\uFF08\\uFF09"
                        + "\\u3010\\u3011\\u300C\\u300D"
                        + "\\u300E\\u300F/\\|~\\uFF5E]",
                "\n");
        for (String segment : split.split("\n")) {
            String n = norm(segment);
            if (n.isEmpty()) continue;
            if (n.startsWith("feat ") || n.equals("feat")
                    || n.startsWith("from ")
                    || n.equals("from")) {
                continue;
            }
            String[] tokens = n.split(" ");
            String last = tokens[tokens.length - 1];
            if (last.equals("ost")
                    || last.equals("soundtrack")) {
                continue;
            }
            boolean labelOnly = true;
            for (String token : tokens) {
                if (!token.matches("\\d+")
                        && !java.util.Arrays.asList("official",
                                "audio", "video", "lyric",
                                "lyrics", "only")
                                .contains(token)
                        && !token.equals("visualizer")
                        && !token.equals("remaster")
                        && !token.equals("remastered")) {
                    labelOnly = false;
                    break;
                }
            }
            if (labelOnly) continue;
            for (String token : tokens) {
                for (String q : QUALIFIER_WORDS) {
                    if (q.equals(token)) {
                        return new ArrayList<>();
                    }
                }
            }
            String part = featOnlySplit(
                    stripReleaseLabels(n))[0].trim();
            if (!part.isEmpty()) parts.add(part);
        }
        return parts;
    }

    /** Label rilis di judul kandidat bukan bagian lagu:
     *  official audio/video, lyric video, visualizer,
     *  audio only, remaster(ed) (+tahunnya). */
    private static String stripReleaseLabels(String n) {
        if (n == null) return "";
        String out = " " + n + " ";
        for (String phrase : new String[]{
                " official music video ", " official video ",
                " official audio ", " lyric video ",
                " lyrics video ", " visualizer ",
                " audio only ", " remastered ", " remaster ",
                " version "}) {
            out = out.replace(phrase, " ");
        }
        out = out.replaceAll("\\s+", " ").trim();
        // Tahun remaster di ekor sesudah label dibuang.
        out = out.replaceAll("\\s+(19|20)\\d{2}$", "").trim();
        return out.isEmpty() ? n : out;
    }

    private static boolean isVariousArtists(String na) {
        return na.equals("various artists")
                || na.equals("various artist")
                || na.equals("artis beragam")
                || na.equals("berbagai artis")
                || na.equals("va");
    }

    private static boolean hasNonLatin(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch > 0x024F && Character.isLetter(ch)) {
                return true;
            }
        }
        return false;
    }

    /** Semua token a ada sebagai kata utuh di b (B4). */
    private static boolean tokenSubset(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return false;
        }
        java.util.Set<String> bt = new HashSet<>(
                java.util.Arrays.asList(b.split(" ")));
        for (String t : a.split(" ")) {
            if (!t.isEmpty() && !bt.contains(t)) return false;
        }
        return true;
    }

    /** Nama film/album inti: buang suffix soundtrack/edisi
     *  di ujung nama ternormalisasi, berulang bila bertumpuk
     *  ("... Soundtrack Deluxe Edition"). */
    private static String stripSoundtrackSuffix(String n) {
        if (n == null) return "";
        String out = n.trim();
        String[] suffixes = {
                "original motion picture soundtrack",
                "motion picture soundtrack",
                "original soundtrack", "soundtrack",
                "original motion picture score",
                "motion picture score", "original score",
                "deluxe edition", "expanded edition",
                "special edition", "remastered"};
        boolean changed = true;
        while (changed && !out.isEmpty()) {
            changed = false;
            for (String suf : suffixes) {
                if (out.equals(suf)) { out = ""; changed = true; }
                else if (out.endsWith(" " + suf)) {
                    out = out.substring(0,
                            out.length() - suf.length() - 1)
                            .trim();
                    changed = true;
                }
            }
        }
        return out;
    }

    /**
     * Another upload of the same song (same title + artist, similar
     * duration) when the original cannot be played at all. Null if no
     * convincing match. Blocking; call off-main.
     */
    public static Song searchAlternate(String title, String artist,
                                       String excludeVideoId, int durationSec) {
        long deadlineMs = System.currentTimeMillis() + 20000L;
        Song s = searchAlternate(title, artist, excludeVideoId,
                durationSec, true, deadlineMs);
        if (s == null
                && swapRemainingMs(deadlineMs) >= 700) {
            s = searchAlternate(title, artist, excludeVideoId,
                    durationSec, false, deadlineMs);
        }
        return s;
    }

    /** Up to 3 alternate uploads, best first (v1.4.4). */
    public static List<Song> searchAlternates(String title, String artist,
                                              String excludeVideoId,
                                              int durationSec) {
        List<Song> out = new ArrayList<>();
        long deadlineMs = System.currentTimeMillis() + 20000L;
        for (boolean auth : new boolean[]{true, false}) {
            if (swapRemainingMs(deadlineMs) < 700) break;
            for (Song s : searchAlternateList(title, artist,
                    excludeVideoId, durationSec, auth,
                    deadlineMs)) {
                boolean dup = false;
                for (Song o : out) if (o.videoId.equals(s.videoId)) dup = true;
                if (!dup && out.size() < 3) out.add(s);
            }
            // v1.5.4: always try both auth+unauth (Denny v1.5.3
            // ALT tidak-ketemu after v1.5.0 found BEHX72PKmkk;
            // search results flip between sessions).
        }
        return out;
    }

    private static Song searchAlternate(String title, String artist,
                                        String excludeVideoId, int durationSec,
                                        boolean useAuth,
                                        long deadlineMs) {
        List<Song> l = searchAlternateList(title, artist,
                excludeVideoId, durationSec, useAuth, deadlineMs);
        return l.isEmpty() ? null : l.get(0);
    }

    private static List<Song> searchAlternateList(String title, String artist,
                                        String excludeVideoId, int durationSec,
                                        boolean useAuth,
                                        long deadlineMs) {
        try {
            String cleanTitle = title == null ? "" : title
                    .replaceAll("(?i)\\s*[\\(\\[][^\\)\\]]*(official|video|audio|lyric|visualizer|mv)[^\\)\\]]*[\\)\\]]", "")
                    .trim();
            String cleanArtist = cleanArtistText(artist, "")
                    .replaceAll("(?i)\\s*-\\s*Topic$", "").trim();
            String query = (cleanArtist + " " + cleanTitle).trim();
            if (query.isEmpty()) return new ArrayList<>();
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20250101.01.00",
                    "hl", ContentLocale.hl(), "gl", ContentLocale.gl(),
                    "utcOffsetMinutes", utcOffsetMinutes());
            JSONObject headers = obj("Content-Type", "application/json",
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) "
                            + "Chrome/141.0.0.0 Safari/537.36",
                    "Origin", "https://music.youtube.com",
                    "Referer", "https://music.youtube.com/");
            if (useAuth && authCookie != null && !authCookie.isEmpty()) {
                headers.put("Cookie", authCookie);
            }
            // v1.4.9: Prince Ali (toMGNHMrP94, 3:30) has NO other
            // ATV -- songs-filter search returns only itself, so
            // ALT:tidak-ketemu. The same recording exists as the
            // official OMV "Will Smith - Prince Ali (From
            // \"Aladdin\"/Audio Only)" (BEHX72PKmkk, 3:31,
            // DisneyMusicVEVO), visible only in unfiltered search.
            // Search both: songs filter + unfiltered.
            List<JSONObject> items = new ArrayList<>();
            String[] paramsList = {
                    "EgWKAQIIAWoMEA4QChADEAQQCRAF", ""};
            for (String params : paramsList) {
                long remaining = swapRemainingMs(deadlineMs);
                if (remaining < 700) break;
                JSONObject payload = obj("context",
                        obj("client", client), "query", query);
                if (!params.isEmpty()) payload.put("params", params);
                int connectMs = (int) Math.max(500,
                        Math.min(2500, remaining / 2));
                int readMs = (int) Math.max(500,
                        Math.min(4500,
                                remaining - connectMs));
                HttpResult r = http("POST",
                        "https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
                        headers, payload.toString(),
                        connectMs, readMs);
                if (r.status != 200) continue;
                findAll(new JSONObject(r.body),
                        "musicResponsiveListItemRenderer", items);
            }
            if (items.isEmpty()) return new ArrayList<>();
            String nt = norm(cleanTitle), na = norm(cleanArtist);
            // v1.4.6: alt ymE2GgbOIsk entered for Prince Ali with
            // same title+artist but a DIFFERENT recording (Denny).
            // Strict gate, no score: exact title, exact artist
            // (Topic stripped), duration known and within 2s,
            // official audio only (ATV / "- Topic" channel), album
            // present, and no live/cover/remix/etc variant unless
            // the original itself is that variant. Unsure = no alt.
            if (nt.isEmpty() || na.isEmpty() || durationSec <= 0) {
                return new ArrayList<>();
            }
            String[] variantWords = {"live", "cover", "remix",
                    "reprise", "karaoke", "instrumental", "acoustic",
                    "unplugged", "demo", "sped", "slowed", "nightcore",
                    "remaster", "version", "edit", "tribute", "parody"};
            List<Song> scored = new ArrayList<>();
            List<Integer> scores = new ArrayList<>();
            java.util.Set<String> seenAlt = new HashSet<>();
            for (JSONObject it : items) {
                Song s = parseSearchSong(it);
                if (s == null || s.videoId.isEmpty()
                        || s.videoId.equals(excludeVideoId)
                        || !seenAlt.add(s.videoId)) continue;
                String st2 = norm(s.title.replaceAll(
                        "(?i)\\s*[\\(\\[][^\\)\\]]*(official|video|audio|lyric|visualizer|mv)[^\\)\\]]*[\\)\\]]",
                        ""));
                String sa = norm(s.artist);
                boolean topic = sa.endsWith(" topic");
                String saClean = topic
                        ? sa.substring(0, sa.length() - 6).trim() : sa;
                boolean atv = "MUSIC_VIDEO_TYPE_ATV"
                        .equals(s.musicVideoType);
                // Official OMV audio-only upload of the same
                // recording: "<Artist> - <Title> (From .../Audio
                // Only)", artist field exact, duration +-2s.
                boolean omvAudio = "MUSIC_VIDEO_TYPE_OMV"
                        .equals(s.musicVideoType)
                        && norm(s.title).contains(" audio only")
                        && (st2.equals(nt)
                            || st2.equals(na + " " + nt));
                if (!st2.equals(nt) && !omvAudio) continue;
                // v1.5.4: official OMV channel may be the label
                // (DisneyMusicVEVO) while title carries the artist
                // ("Will Smith - Prince Ali .../Audio Only").
                if (!saClean.equals(na) && !(omvAudio
                        && norm(s.title).startsWith(na + " "))) {
                    continue;
                }
                if (s.durationSec <= 0
                        || Math.abs(s.durationSec - durationSec) > 2) {
                    continue;
                }
                if (!atv && !topic && !omvAudio) continue;
                if (!omvAudio && (s.album == null
                        || s.album.trim().isEmpty())) continue;
                String hay = " " + norm(s.title) + " "
                        + norm(s.album) + " ";
                String orig = " " + nt + " ";
                boolean variant = false;
                for (String w : variantWords) {
                    if (hay.contains(" " + w + " ")
                            && !orig.contains(" " + w + " ")) {
                        variant = true; break;
                    }
                }
                if (variant) continue;
                int score = 100 - Math.abs(s.durationSec - durationSec)
                        + (atv ? 10 : 0) + (topic ? 5 : 0);
                scored.add(s); scores.add(score);
            }
            List<Song> out = new ArrayList<>();
            while (!scored.isEmpty() && out.size() < 3) {
                int bi = 0;
                for (int i = 1; i < scores.size(); i++)
                    if (scores.get(i) > scores.get(bi)) bi = i;
                out.add(scored.remove(bi)); scores.remove(bi);
            }
            return out;
        } catch (Exception e) { return new ArrayList<>(); }
    }

    private static Song parseSearchSong(JSONObject it) {
        try {
            Song s = new Song();
            JSONObject pid = it.optJSONObject("playlistItemData");
            if (pid != null) s.videoId = pid.optString("videoId");
            JSONArray cols = it.optJSONArray("flexColumns");
            if (cols == null || cols.length() == 0) return null;

            // Judul = kolom berisi pertama. Semua kolom
            // sesudahnya diperiksa, bukan hanya kolom kedua:
            // baris album bisa berbentuk judul | jumlah
            // pemutaran | artis/album, dan kandidat pencarian
            // bisa memisah artis dan album ke kolom sendiri.
            int titleCol = -1;
            for (int i = 0; i < cols.length(); i++) {
                JSONObject c = cols.optJSONObject(i);
                JSONObject col = c == null ? null : c.optJSONObject(
                        "musicResponsiveListItemFlexColumnRenderer");
                String text = col == null ? ""
                        : runsText(col.optJSONObject("text")).trim();
                if (!text.isEmpty()) {
                    titleCol = i;
                    s.title = text;
                    break;
                }
            }
            if (titleCol < 0) return null;

            List<String> parts = new ArrayList<>();
            List<String> partPageTypes = new ArrayList<>();
            List<String> partBrowseIds = new ArrayList<>();
            for (int ci = titleCol + 1; ci < cols.length(); ci++) {
                JSONObject c = cols.optJSONObject(ci);
                JSONObject col = c == null ? null : c.optJSONObject(
                        "musicResponsiveListItemFlexColumnRenderer");
                JSONObject textObj = col == null ? null
                        : col.optJSONObject("text");
                if (textObj == null) continue;
                JSONArray runs = textObj.optJSONArray("runs");
                if (runs == null) {
                    String plain = runsText(textObj).trim();
                    for (String part : plain.split(
                            "\\s*[\\u2022\\u00b7|]\\s*")) {
                        if (!part.trim().isEmpty()) {
                            parts.add(part.trim());
                            partPageTypes.add("");
                            partBrowseIds.add("");
                        }
                    }
                    continue;
                }
                for (int i = 0; i < runs.length(); i++) {
                    JSONObject run = runs.optJSONObject(i);
                    if (run == null) continue;
                    String t = run.optString("text").trim();
                    JSONObject nav = run.optJSONObject(
                            "navigationEndpoint");
                    String browseId = "";
                    String pageType = "";
                    if (nav != null) {
                        JSONObject we = nav.optJSONObject(
                                "watchEndpoint");
                        if (we != null && s.videoId.isEmpty()) {
                            s.videoId = we.optString("videoId");
                        }
                        JSONObject be = nav.optJSONObject(
                                "browseEndpoint");
                        if (be != null) {
                            browseId = be.optString("browseId");
                            JSONObject cfg = be.optJSONObject(
                                    "browseEndpointContextSupportedConfigs");
                            if (cfg != null) {
                                JSONObject mcfg = cfg.optJSONObject(
                                        "browseEndpointContextMusicConfig");
                                if (mcfg != null) {
                                    pageType = mcfg.optString(
                                            "pageType");
                                }
                            }
                        }
                    }
                    if (t.isEmpty() || t.equals("\u2022")
                            || t.equals("\u00b7")
                            || t.equals("|")) continue;
                    if (browseId.isEmpty()) {
                        for (String part : t.split(
                                "\\s*[\\u2022\\u00b7|]\\s*")) {
                            if (!part.trim().isEmpty()) {
                                parts.add(part.trim());
                                partPageTypes.add("");
                                partBrowseIds.add("");
                            }
                        }
                    } else {
                        parts.add(t);
                        partPageTypes.add(pageType);
                        partBrowseIds.add(browseId);
                    }
                }
            }

            List<String> artistRuns = new ArrayList<>();
            for (int pi = 0; pi < parts.size(); pi++) {
                String part = parts.get(pi);
                String pageType = partPageTypes.get(pi);
                String browseId = partBrowseIds.get(pi);
                boolean last = pi == parts.size() - 1;
                // Durasi locale Indonesia memakai titik
                // ("5.49"), bukan titik dua; regex lama
                // v1.9-v1.20 menerima keduanya. Parser
                // v1.21 hanya titik dua sehingga durasi
                // kandidat hilang, bonus durasi swap
                // lenyap, dan lagu album ikut hilang.
                if (part.matches(
                        "\\d+([.:])\\d{2}(\\1\\d{2})?")) {
                    if (s.durationSec == 0) {
                        s.durationSec = parseDuration(part);
                        s.durationRaw = part;
                    }
                    continue;
                }
                if (pi <= 1 && s.artist.isEmpty()
                        && s.album.isEmpty()
                        && part.matches(
                                "(?i)lagu|video|album|single|ep|song")) {
                    // label tipe hanya sebelum artis/album;
                    // album bernama "1989"/"Album" sesudah
                    // artis tidak dibuang (mega#10).
                    continue;
                }
                // Jumlah pemutaran/views bukan artis/album,
                // kecuali run-nya tertaut endpoint artis/
                // album yang membuktikan nama asli.
                if (pageType.isEmpty() && isPlayCountText(part)) {
                    continue;
                }
                if ("MUSIC_PAGE_TYPE_ARTIST".equals(pageType)) {
                    if (isArtistJoinerText(part)
                            || isPunctuationOnlyText(part)) {
                        continue;
                    }
                    if (!artistRuns.contains(part)) {
                        artistRuns.add(part);
                    }
                    if (s.artist.isEmpty()) {
                        s.artist = part;
                        s.artistId = browseId;
                    } else if (s.album.isEmpty()
                            && (isArtistJoinerText(
                                    s.artist.substring(
                                            s.artist.lastIndexOf(' ')
                                                    + 1))
                                || artistRuns.size() > 1)
                            && !s.artist.contains(part)) {
                        // Run artis kedua sesudah "&" / ","
                        // tetap artis gabungan, bukan album.
                        s.artist += " " + part;
                    }
                    continue;
                }
                if ("MUSIC_PAGE_TYPE_ALBUM".equals(pageType)) {
                    if (s.album.isEmpty()
                            && !isArtistJoinerText(part)
                            && !isPunctuationOnlyText(part)) {
                        s.album = part;
                        s.albumId = browseId;
                    }
                    continue;
                }
                if (isPunctuationOnlyText(part)
                        && !isArtistJoinerText(part)) {
                    continue;
                }
                if ((isArtistJoinerText(part)
                        || startsWithArtistJoiner(part))
                        && !s.artist.isEmpty() && s.album.isEmpty()) {
                    // Artis gabungan: pemisah bisa menempel
                    // di run berikutnya ("& Aldo Ranks"),
                    // bukan run sendiri; tanpa ini artis
                    // kedua terbaca sebagai album.
                    s.artist += " " + part;
                } else if (isArtistJoinerText(part)
                        || startsWithArtistJoiner(part)) {
                    // Pemisah tanpa artis sebelumnya dibuang,
                    // tidak menjadi artis/album tanda baca.
                    continue;
                } else if (s.artist.isEmpty()) {
                    s.artist = part;
                } else if (!s.artist.isEmpty()
                        && (s.artist.endsWith(" &")
                        || s.artist.endsWith(" ,")
                        || s.artist.toLowerCase(
                                java.util.Locale.ROOT)
                                .endsWith(" feat.")
                        || s.artist.toLowerCase(
                                java.util.Locale.ROOT)
                                .endsWith(" ft.")
                        || s.artist.toLowerCase(
                                java.util.Locale.ROOT)
                                .endsWith(" featuring"))
                        && s.album.isEmpty()) {
                    s.artist += " " + part;
                } else if (s.album.isEmpty()
                        && !(part.matches("\\d{4}") && last)) {
                    s.album = part;
                }
            }

            JSONArray fixed = it.optJSONArray("fixedColumns");
            if (fixed != null && s.durationSec == 0) {
                for (int i = 0; i < fixed.length(); i++) {
                    JSONObject c = fixed.optJSONObject(i);
                    JSONObject rend = c == null ? null
                            : c.optJSONObject(
                                    "musicResponsiveListItemFixedColumnRenderer");
                    String t = rend == null ? ""
                            : runsText(rend.optJSONObject(
                                    "text")).trim();
                    int dur = parseDuration(t);
                    if (dur > 0) {
                        s.durationSec = dur;
                        s.durationRaw = t;
                        break;
                    }
                }
            }
            if (!artistRuns.isEmpty()) {
                StringBuilder display = new StringBuilder();
                for (String a : artistRuns) {
                    if (display.length() > 0) {
                        display.append(", ");
                    }
                    display.append(a);
                }
                s.displayArtist = display.toString();
            } else {
                s.displayArtist = s.artist;
            }
            s.thumbnail = bestThumb(it.optJSONObject("thumbnail"));
            s.musicVideoType = musicVideoTypeOf(it);
            cleanSongMetadata(s);
            return s.title.isEmpty() ? null : s;
        } catch (Exception e) { return null; }
    }

    // ---- radio queue (InnerTube next, WEB_REMIX) -------------------------------
    public static class Song {
        public String videoId = "", title = "", artist = "", artistId = "",
                album = "", albumId = "", thumbnail = "";
        // Beta v1.29.29: identitas rilisan album ikut
        // antrean supaya cover pemutar tidak menebak
        // tipe/tahun/jumlah lagu dari lagu saja.
        public String albumArtist = "", albumMeta = "";
        public int durationSec = 0;
        public String durationRaw = "";
        public String musicVideoType = "";
        // Tampilan/resume saja (F45/G36/F48): tidak ikut
        // pencocokan lirik/cover/kandidat playback.
        public boolean explicit = false;
        /** Baris album tampil, swap audio wajib diulang
         *  sebelum lagu ini boleh bunyi/diunduh. */
        public boolean audioSwapPending = false;
        public String displayArtist = "";
        public int playbackPositionSec = 0;
        public JSONObject toJson() {
            // Data lama yang artis/albumnya jumlah
            // pemutaran tidak ditulis ulang ke antrean,
            // favorit, riwayat, atau unduhan.
            return obj("videoId", videoId, "title", title,
                    "artist", cleanArtistText(artist, artistId),
                    "artistId", artistId,
                    "album", cleanAlbumText(album, albumId),
                    "albumId", albumId,
                    "albumArtist", albumArtist,
                    "albumMeta", albumMeta,
                    "thumbnail", thumbnail, "durationSec", durationSec,
                    "musicVideoType", musicVideoType,
                    "explicit", explicit,
                    "audioSwapPending", audioSwapPending,
                    "displayArtist", cleanDisplayArtistText(
                            displayArtist, artistId),
                    "playbackPositionSec",
                    Math.max(0, playbackPositionSec));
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
            s.albumArtist = o.optString("albumArtist");
            s.albumMeta = o.optString("albumMeta");
            s.thumbnail = o.optString("thumbnail");
            s.durationSec = o.optInt("durationSec");
            s.musicVideoType = o.optString("musicVideoType");
            s.explicit = o.optBoolean("explicit");
            s.audioSwapPending = o.optBoolean(
                    "audioSwapPending");
            s.displayArtist = o.optString("displayArtist");
            s.playbackPositionSec = Math.max(0,
                    o.optInt("playbackPositionSec"));
            if (s.musicVideoType.isEmpty()) {
                String sub = o.optString("subtitle");
                if (sub.startsWith("Video")) {
                    s.musicVideoType = "MUSIC_VIDEO_TYPE_OMV";
                }
            }
            return cleanSongMetadata(s);
        }
    }

    /** Radio/automix queue starting from a song. Blocking; call off-main. */
    public static List<Song> radioQueue(String videoId) {
        List<Song> out = new ArrayList<>();
        try {
            JSONObject client = obj("clientName", "WEB_REMIX",
                    "clientVersion", "1.20241202.01.00",
                    "hl", ContentLocale.hl(), "gl", ContentLocale.gl(),
                    "utcOffsetMinutes", utcOffsetMinutes());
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
            try {
                if (appContext != null) {
                    JSONObject auth = new JSONObject(
                            Auth.authHeadersJson(appContext));
                    Iterator<String> ait = auth.keys();
                    while (ait.hasNext()) {
                        String k = ait.next();
                        headers.put(k, auth.get(k));
                    }
                }
            } catch (Throwable ignored) {}
            HttpResult r = http("POST",
                    "https://music.youtube.com/youtubei/v1/next?prettyPrint=false",
                    headers, payload.toString(), 5000, 10000);
            if (r.status != 200) return out;
            JSONObject root = new JSONObject(r.body);
            List<JSONObject> panels = new ArrayList<>();
            findAll(root, "playlistPanelVideoRenderer", panels);
            java.util.Set<String> seenRadio = new HashSet<>();
            for (JSONObject p : panels) {
                Song s = parsePanelVideo(p);
                // Audio-only queue: known non-ATV videos never queue.
                if (s != null && !s.videoId.isEmpty()
                        && seenRadio.add(s.videoId)
                        && (s.musicVideoType.isEmpty()
                                || "MUSIC_VIDEO_TYPE_ATV"
                                        .equals(s.musicVideoType))) {
                    out.add(s);
                    if (out.size() >= 50) break;
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    private static Song parsePanelVideo(JSONObject p) {
        try {
            Song s = new Song();
            s.videoId = p.optString("videoId");
            s.title = runsText(p.optJSONObject("title"));
            // longBylineText runs: artist • album • year
            // (with browse endpoints). Jumlah pemutaran bisa
            // muncul sebagai bagian byline dan tidak boleh
            // menjadi artis/album; run tertaut endpoint
            // artis/album adalah bukti struktural.
            List<String> artistRuns = new ArrayList<>();
            List<String> plainParts = new ArrayList<>();
            for (String key : new String[]{
                    "longBylineText", "shortBylineText"}) {
                JSONObject byline = p.optJSONObject(key);
                if (byline == null) continue;
                JSONArray runs = byline.optJSONArray("runs");
                if (runs == null) {
                    String plain = runsText(byline).trim();
                    for (String part : plain.split(
                            "\\s*[\\u2022\\u00b7|]\\s*")) {
                        if (!part.trim().isEmpty()) {
                            plainParts.add(part.trim());
                        }
                    }
                    continue;
                }
                for (int i = 0; i < runs.length(); i++) {
                    JSONObject run = runs.optJSONObject(i);
                    if (run == null) continue;
                    String text = run.optString("text").trim();
                    if (text.isEmpty() || text.equals("\u2022")
                            || text.equals("\u00b7")
                            || text.equals("|")) continue;
                    JSONObject nav = run.optJSONObject(
                            "navigationEndpoint");
                    String browseId = "";
                    String pageType = "";
                    if (nav != null) {
                        JSONObject be = nav.optJSONObject(
                                "browseEndpoint");
                        if (be != null) {
                            browseId = be.optString("browseId");
                            JSONObject cfg = be.optJSONObject(
                                    "browseEndpointContextSupportedConfigs");
                            if (cfg != null) {
                                JSONObject mcfg = cfg.optJSONObject(
                                        "browseEndpointContextMusicConfig");
                                if (mcfg != null) {
                                    pageType = mcfg.optString(
                                            "pageType");
                                }
                            }
                        }
                    }
                    if ("MUSIC_PAGE_TYPE_ARTIST".equals(pageType)) {
                        if (isArtistJoinerText(text)
                                || isPunctuationOnlyText(text)) {
                            continue;
                        }
                        if (!artistRuns.contains(text)) {
                            artistRuns.add(text);
                        }
                        if (s.artist.isEmpty()) {
                            s.artist = text;
                            s.artistId = browseId;
                        }
                    } else if ("MUSIC_PAGE_TYPE_ALBUM"
                            .equals(pageType)) {
                        if (s.album.isEmpty()
                                && !isArtistJoinerText(text)
                                && !isPunctuationOnlyText(text)) {
                            s.album = text;
                            s.albumId = browseId;
                        }
                    } else if (browseId.isEmpty()) {
                        for (String part : text.split(
                                "\\s*[\\u2022\\u00b7|]\\s*")) {
                            if (!part.trim().isEmpty()) {
                                plainParts.add(part.trim());
                            }
                        }
                    }
                }
                if (!s.artist.isEmpty() && !s.album.isEmpty()) {
                    break;
                }
            }
            boolean nextIsCoArtist = false;
            for (String part : plainParts) {
                if (isPlayCountText(part)
                        || isPunctuationOnlyText(part)
                        || part.matches("\\d{4}")
                        || parseDuration(part) > 0
                        || part.matches(
                                "(?i)lagu|video|album|single|ep|song")) {
                    if (isArtistJoinerText(part)) {
                        nextIsCoArtist = true;
                    }
                    continue;
                }
                if (isArtistJoinerText(part)) {
                    nextIsCoArtist = true;
                    continue;
                }
                if (startsWithArtistJoiner(part)
                        || nextIsCoArtist
                        || artistRuns.contains(part)) {
                    nextIsCoArtist = false;
                    continue;
                }
                if (s.artist.isEmpty()) {
                    s.artist = part;
                } else if (s.album.isEmpty()
                        && !part.equals(s.artist)) {
                    s.album = part;
                    break;
                }
            }
            if (!artistRuns.isEmpty()) {
                StringBuilder display = new StringBuilder();
                for (String a : artistRuns) {
                    if (display.length() > 0) {
                        display.append(", ");
                    }
                    display.append(a);
                }
                s.displayArtist = display.toString();
            } else {
                s.displayArtist = s.artist;
            }
            String len = runsText(p.optJSONObject("lengthText"));
            s.durationSec = parseDuration(len);
            if (s.durationSec > 0) s.durationRaw = len.trim();
            s.thumbnail = bestThumb(p.optJSONObject("thumbnail"));
            s.musicVideoType = musicVideoTypeOf(p);
            return cleanSongMetadata(s);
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
        for (int i = thumbs.length() - 1; i >= 0; i--) {
            JSONObject t = thumbs.optJSONObject(i);
            String url = t == null ? "" : t.optString("url");
            if (url.startsWith("https://")) return url;
        }
        return "";
    }

    public static int parseDuration(String s) {
        if (s == null) return 0;
        String t = s.trim();
        // "5:49" dan format Indonesia "5.49" sama-sama durasi;
        // pemisah harus konsisten, "3.45.5"/detik >=60 tetap
        // ditolak di bawah.
        if (!t.matches("\\d+([.:])\\d{2}(\\1\\d{2})?")) return 0;
        String[] parts = t.split("[.:]");
        try {
            long total;
            if (parts.length == 2) {
                int sec = Integer.parseInt(parts[1]);
                if (sec >= 60) return 0;
                total = Long.parseLong(parts[0]) * 60 + sec;
            } else {
                int min = Integer.parseInt(parts[1]);
                int sec = Integer.parseInt(parts[2]);
                if (min >= 60 || sec >= 60) return 0;
                total = Long.parseLong(parts[0]) * 3600
                        + min * 60L + sec;
            }
            return total > 0 && total <= 12 * 3600 ? (int) total : 0;
        } catch (Exception ignored) { return 0; }
    }

    static void findAll(Object node, String key, List<JSONObject> out) {
        findAll(node, key, out, 0);
    }

    private static void findAll(Object node, String key,
                                List<JSONObject> out, int depth) {
        if (depth > 64 || out.size() > 2000) return;
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject hit = o.optJSONObject(key);
            if (hit != null) out.add(hit);
            Iterator<String> it = o.keys();
            while (it.hasNext()) findAll(o.opt(it.next()), key, out, depth + 1);
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                findAll(a.opt(i), key, out, depth + 1);
            }
        }
    }
}
