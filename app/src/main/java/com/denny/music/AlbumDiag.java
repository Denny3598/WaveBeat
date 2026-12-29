package com.denny.music;

import android.content.Context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Diagnostik album terakhir dibuka (Denny, 2026-12-29):
 * supaya lagu album yang hilang di HP bisa dilihat detailnya
 * -- lagu server vs tampil, query penukaran video->audio,
 * kandidat yang ditemukan beserta skor dan alasan
 * diterima/ditolak, error HTTP/timeout/retry, dan cache.
 * Tanpa email/token/cookie: hanya status masuk/tidak.
 * Tersimpan persisten supaya tetap bisa dibuka di
 * Pengaturan -> DIAGNOSTIK -> Diagnostik album dan ikut
 * Salin laporan diagnostik.
 */
public final class AlbumDiag {

    private AlbumDiag() {}

    private static final String KEY = "__album_diag__";

    public static class Track {
        public String title = "", artist = "", album = "";
        public String videoId = "", type = "", durationRaw = "";
        public int durationSec = 0;
        public boolean video = false;
        public final List<String> lines = new ArrayList<>();
        public String outcome = "belum diproses";
    }

    private static class Session {
        long startedAt = System.currentTimeMillis();
        long finishedAt = 0;
        String title = "", artist = "", browseId = "", kind = "";
        boolean loggedIn = false;
        String hl = "", gl = "";
        boolean pageCacheHit = false;
        int serverCount = -1, shownCount = -1, dropped = 0;
        boolean incomplete = false;
        String error = "";
        final Map<String, Track> tracks = new LinkedHashMap<>();
    }

    private static Session session;
    private static String lastText = "";
    // Tangkap baris pencarian satu lagu (per thread penukaran)
    // supaya cache negatif bisa memutar ulang kandidat/alasan
    // pencarian terakhir, bukan hanya "hit negatif".
    private static final ThreadLocal<List<String>> CAPTURE =
            new ThreadLocal<>();

    public static void beginCapture() {
        CAPTURE.set(new ArrayList<>());
    }

    public static List<String> endCapture() {
        List<String> out = CAPTURE.get();
        CAPTURE.remove();
        return out == null ? new ArrayList<>() : out;
    }

    public static synchronized long sessionStartedAt() {
        return session == null ? 0 : session.startedAt;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String clean(String s) {
        String out = nz(s).replaceAll("[\\r\\n\\t]+", " ").trim();
        // Sanitasi rahasia: diagnostik tidak pernah memuat
        // cookie/token/email; jaring pengaman terakhir saja.
        out = out.replaceAll(
                "(?i)\\b(SAPISID|SID|HSID|SSID|APISID|"
                        + "__Secure-[A-Za-z0-9_-]+|poToken|token|"
                        + "access_token|refresh_token|password|"
                        + "secret|cookie|authorization|bearer)\\b"
                        + "\\s*[:=]\\s*[^\\s,;|&]+",
                "$1=<redacted>");
        out = out.replaceAll("[^@\\s]+@[^@\\s]+\\.[^@\\s]{2,}",
                "<redacted>");
        // Denny, 2026-12-29: baris diagnostik tidak dipotong.
        // Kandidat yang judul/albumnya panjang harus tetap
        // terbaca utuh di popup maupun salinan laporan.
        return out;
    }

    private static String trackKey(String videoId, String title) {
        return nz(videoId) + "|" + nz(title).toLowerCase(
                java.util.Locale.ROOT).trim();
    }

    public static synchronized void start(String kind, String title,
            String artist, String browseId, boolean loggedIn) {
        session = new Session();
        session.kind = clean(kind);
        session.title = clean(title);
        session.artist = clean(artist);
        session.browseId = clean(browseId);
        session.loggedIn = loggedIn;
        session.hl = ContentLocale.hl();
        session.gl = ContentLocale.gl();
    }

    public static synchronized void pageCacheHit(String kind,
            String title, String artist, String browseId,
            boolean loggedIn, List<Api.Item> shown) {
        start(kind, title, artist, browseId, loggedIn);
        session.pageCacheHit = true;
        session.serverCount = shown == null ? 0 : shown.size();
        session.shownCount = session.serverCount;
        if (shown != null) {
            for (Api.Item i : shown) addTrack(i, false);
        }
        finish(session.serverCount, session.shownCount, 0,
                false, "");
    }

    public static synchronized void setHeader(String title,
            String artist) {
        if (session == null) return;
        if (!nz(title).trim().isEmpty()) session.title = clean(title);
        if (!nz(artist).trim().isEmpty()) {
            session.artist = clean(artist);
        }
    }

    public static synchronized void addTrack(Api.Item i,
            boolean video) {
        if (session == null || i == null) return;
        String key = trackKey(i.videoId, i.title);
        if (session.tracks.containsKey(key)) return;
        Track t = new Track();
        t.title = clean(i.title);
        t.artist = clean(i.artist);
        t.album = clean(i.album);
        t.videoId = clean(i.videoId);
        t.type = clean(i.musicVideoType);
        t.durationRaw = clean(i.durationRaw);
        t.durationSec = i.durationSec;
        t.video = video;
        t.outcome = video ? "video, menunggu penukaran audio"
                : "audio, tampil apa adanya";
        session.tracks.put(key, t);
    }

    public static synchronized void addServerTracks(
            List<Api.Item> items,
            java.util.function.Predicate<Api.Item> isVideo) {
        if (session == null || items == null) return;
        session.serverCount = items.size();
        for (Api.Item i : items) {
            addTrack(i, isVideo != null && isVideo.test(i));
        }
    }

    private static Track find(String videoId, String title) {
        if (session == null) return null;
        Track t = session.tracks.get(trackKey(videoId, title));
        if (t != null) return t;
        // Judul bisa dibersihkan sebelum query; cocokkan
        // videoId saja bila unik.
        Track found = null;
        for (Track x : session.tracks.values()) {
            if (!nz(videoId).isEmpty()
                    && nz(videoId).equals(x.videoId)) {
                if (found != null) return null;
                found = x;
            }
        }
        return found;
    }

    /** Baris penukaran untuk satu lagu album aktif.
     *  Lagu di luar album terakhir dibuka diabaikan. */
    public static synchronized void swapLine(String videoId,
            String title, String line) {
        String cleaned = clean(line);
        List<String> cap = CAPTURE.get();
        if (cap != null && !cap.contains(cleaned)) {
            cap.add(cleaned);
        }
        Track t = find(videoId, title);
        if (t == null) return;
        // Semua baris kandidat/percobaan dicatat; batas jumlah
        // baris lama membuat kandidat jalur anonim hilang
        // diam-diam sesudah jalur akun memenuhi kuotanya.
        // Baris persis sama tidak diulang: percobaan kedua
        // dalam satu muatan yang kena cache negatif dulu
        // menulis baris hit negatif yang sama dua kali.
        if (!t.lines.contains(cleaned)) t.lines.add(cleaned);
    }

    public static synchronized void swapOutcome(String videoId,
            String title, String outcome) {
        Track t = find(videoId, title);
        if (t == null) return;
        t.outcome = clean(outcome);
    }

    public static synchronized boolean isActiveTrack(
            String videoId, String title) {
        return find(videoId, title) != null;
    }

    public static synchronized void finish(int serverCount,
            int shownCount, int dropped, boolean incomplete,
            String error) {
        if (session == null) return;
        if (serverCount >= 0) session.serverCount = serverCount;
        session.shownCount = shownCount;
        session.dropped = dropped;
        session.incomplete = incomplete;
        session.error = clean(error);
        session.finishedAt = System.currentTimeMillis();
        lastText = render(session);
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null) {
                NativeData.setRaw(ctx, KEY, lastText);
            }
        } catch (Throwable ignored) {}
    }

    private static String time(long ms) {
        if (ms <= 0) return "-";
        return new java.text.SimpleDateFormat(
                "d MMM yyyy HH:mm:ss z",
                new java.util.Locale("id"))
                .format(new java.util.Date(ms));
    }

    private static String render(Session s) {
        StringBuilder b = new StringBuilder();
        b.append("Album terakhir dibuka: ").append(s.title);
        if (!s.artist.isEmpty()) b.append(" — ").append(s.artist);
        b.append("\nJenis: ").append(s.kind.isEmpty()
                ? "album" : s.kind);
        b.append("\nbrowseId: ").append(s.browseId);
        b.append("\nAkun: ").append(s.loggedIn
                ? "masuk (tanpa email/token)" : "belum masuk");
        b.append("\nBahasa/wilayah konten: hl=").append(s.hl)
                .append(" gl=").append(s.gl);
        b.append("\nWaktu dibuka: ").append(time(s.startedAt));
        if (s.finishedAt > 0) {
            b.append("\nSelesai dimuat: ")
                    .append(time(s.finishedAt))
                    .append(" (")
                    .append(Math.max(0,
                            s.finishedAt - s.startedAt))
                    .append(" ms)");
        }
        b.append("\nCache halaman: ").append(s.pageCacheHit
                ? "hit (tanpa pencarian penukaran baru)"
                : "tidak hit");
        b.append("\nLagu dari server: ")
                .append(s.serverCount < 0 ? "?" : s.serverCount);
        b.append("\nLagu tampil: ")
                .append(s.shownCount < 0 ? "?" : s.shownCount);
        b.append("\nLagu hilang/dibuang: ").append(s.dropped);
        b.append("\nBelum lengkap: ")
                .append(s.incomplete ? "ya" : "tidak");
        if (!s.error.isEmpty()) {
            b.append("\nError halaman: ").append(s.error);
        }
        int n = 0;
        for (Track t : s.tracks.values()) {
            n++;
            b.append("\n\n").append(n).append(". ")
                    .append(t.title);
            if (!t.artist.isEmpty()) {
                b.append(" — ").append(t.artist);
            }
            b.append("\n   videoId: ").append(t.videoId);
            b.append("\n   jenis: ").append(t.type.isEmpty()
                    ? "(tidak ada dari server)" : t.type)
                    .append(t.video ? " [video]" : " [audio]");
            b.append("\n   durasi mentah: ")
                    .append(t.durationRaw.isEmpty()
                            ? "(tidak ada)" : t.durationRaw)
                    .append(" | terparse: ")
                    .append(t.durationSec).append(" dtk");
            if (!t.album.isEmpty()) {
                b.append("\n   album lagu: ").append(t.album);
            }
            for (String line : t.lines) {
                b.append("\n   ").append(line);
            }
            b.append("\n   hasil: ").append(t.outcome);
            // Tidak ada batas panjang teks di sini: album besar
            // tetap dirender sampai lagu terakhir. Batas aman
            // clipboard Binder ditangani saat menyalin, dengan
            // pemberitahuan jelas, bukan pemangkasan diam-diam.
        }
        if (s.tracks.isEmpty()) {
            b.append("\n\nBelum ada daftar lagu server "
                    + "yang tercatat.");
        }
        return b.toString();
    }

    public static synchronized String text(Context ctx) {
        if (session != null && session.finishedAt > 0) {
            return render(session);
        }
        if (!lastText.isEmpty()) return lastText;
        try {
            if (ctx != null) {
                String saved = NativeData.getRaw(ctx, KEY, "");
                if (saved != null && !saved.isEmpty()) {
                    lastText = saved;
                    return saved;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }
}
