package com.denny.music;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final String PL_KEY = "__playlist_diag__";
    private static final String MIX_KEY = "__mix_card_diag__";
    private static final String ART_KEY = "__artist_diag__";

    public static class Track {
        public String title = "", artist = "", album = "";
        public String videoId = "", type = "", durationRaw = "";
        public int durationSec = 0;
        public boolean video = false;
        public String artistPlayCountRaw = "";
        public String albumPlayCountRaw = "";
        public final List<String> lines = new ArrayList<>();
        public String outcome = "belum diproses";
    }

    private static class Session {
        long startedAt = System.currentTimeMillis();
        long finishedAt = 0;
        String title = "", artist = "", browseId = "", kind = "";
        String playlistId = "", params = "";
        int pending = 0;
        final List<String> stages = new ArrayList<>();
        String artistPlayCountRaw = "";
        boolean loggedIn = false;
        String hl = "", gl = "";
        boolean pageCacheHit = false;
        int serverCount = -1, shownCount = -1, dropped = 0;
        boolean incomplete = false;
        String error = "";
        final Map<String, Track> tracks = new LinkedHashMap<>();
    }

    private static Session session;
    private static Session plSession;
    private static Session artSession;
    private static String lastText = "";
    private static String lastPlaylistText = "";
    private static String lastMixCardText = "";
    private static String lastArtistText = "";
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
        long a = session == null ? 0 : session.startedAt;
        long b = plSession == null ? 0 : plSession.startedAt;
        return Math.max(a, b);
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
        session.artistPlayCountRaw =
                InnerTube.isPlayCountText(artist)
                        ? clean(artist) : "";
        session.artist = clean(
                InnerTube.cleanArtistText(artist, ""));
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
            if (InnerTube.isPlayCountText(artist)) {
                if (session.artist.isEmpty()) {
                    session.artistPlayCountRaw = clean(artist);
                }
            } else {
                session.artist = clean(artist);
                session.artistPlayCountRaw = "";
            }
        }
    }

    public static synchronized void addTrack(Api.Item i,
            boolean video) {
        addTrackTo(session, i, video);
    }

    private static void addTrackTo(Session target, Api.Item i,
            boolean video) {
        if (target == null || i == null) return;
        String key = trackKey(i.videoId, i.title);
        if (target.tracks.containsKey(key)) return;
        Track t = new Track();
        t.title = clean(i.title);
        t.artistPlayCountRaw =
                InnerTube.isPlayCountText(i.artist)
                        && nz(i.artistId).isEmpty()
                        ? clean(i.artist) : "";
        t.albumPlayCountRaw =
                InnerTube.isPlayCountText(i.album)
                        && nz(i.albumId).isEmpty()
                        ? clean(i.album) : "";
        t.artist = clean(InnerTube.cleanArtistText(
                i.artist, i.artistId));
        t.album = clean(InnerTube.cleanAlbumText(
                i.album, i.albumId));
        t.videoId = clean(i.videoId);
        t.type = clean(i.musicVideoType);
        t.durationRaw = clean(i.durationRaw);
        t.durationSec = i.durationSec;
        t.video = video;
        t.outcome = i.audioSwapPending
                ? "tampil belum tertukar: dari cache halaman"
                : video ? "video, menunggu penukaran audio"
                : "audio, tampil apa adanya";
        target.tracks.put(key, t);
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


    // ---- Diagnostik playlist/mix (Denny, 2026-12-29) ----
    // Sesi terpisah dari album: playlist/mix terakhir
    // dibuka (atau diputar langsung), identitas kartu
    // utuh (judul/kind/browseId/playlistId/params),
    // tahap gugur parse/continuation/video/dedupe/
    // gabung/detail, server vs tampil vs hilang/pending,
    // dan kandidat/skor/alasan lagu bermasalah dari
    // penukaran yang sama seperti album. Tanpa
    // email/token/cookie: hanya status masuk/tidak.

    /** Mulai sesi playlist; token = startedAt untuk
     *  memastikan finish latar belakang tidak menimpa
     *  sesi playlist yang lebih baru. */
    public static synchronized long startPlaylist(String kind,
            String title, String artist, String browseId,
            String playlistId, String params,
            boolean loggedIn) {
        plSession = new Session();
        plSession.kind = clean(kind);
        plSession.title = clean(title);
        plSession.artist = clean(
                InnerTube.cleanArtistText(artist, ""));
        plSession.browseId = clean(browseId);
        plSession.playlistId = clean(playlistId);
        plSession.params = clean(params);
        plSession.loggedIn = loggedIn;
        plSession.hl = ContentLocale.hl();
        plSession.gl = ContentLocale.gl();
        return plSession.startedAt;
    }

    public static synchronized void setPlaylistHeader(
            long token, String title, String artist,
            String browseId, String playlistId,
            String params) {
        if (plSession == null
                || (token != 0
                    && plSession.startedAt != token)) return;
        if (!nz(title).trim().isEmpty()) {
            plSession.title = clean(title);
        }
        if (!nz(artist).trim().isEmpty()
                && !InnerTube.isPlayCountText(artist)) {
            plSession.artist = clean(artist);
        }
        if (!nz(browseId).trim().isEmpty()) {
            plSession.browseId = clean(browseId);
        }
        if (!nz(playlistId).trim().isEmpty()) {
            plSession.playlistId = clean(playlistId);
        }
        if (!nz(params).trim().isEmpty()) {
            plSession.params = clean(params);
        }
    }

    /** Satu baris tahap (parse/continuation/video/
     *  dedupe/gabung/detail). Baris persis sama yang
     *  berurutan tidak diulang. */
    public static synchronized void playlistStage(long token,
            String line) {
        if (plSession == null
                || (token != 0
                    && plSession.startedAt != token)) return;
        String cleaned = clean(line);
        if (cleaned.isEmpty()) return;
        int n = plSession.stages.size();
        if (n == 0 || !plSession.stages.get(n - 1)
                .equals(cleaned)) {
            plSession.stages.add(cleaned);
        }
    }

    public static synchronized void addPlaylistServerTracks(
            long token, List<Api.Item> items,
            java.util.function.Predicate<Api.Item> isVideo) {
        if (plSession == null
                || (token != 0
                    && plSession.startedAt != token)
                || items == null) return;
        plSession.serverCount = items.size();
        for (Api.Item i : items) {
            addTrackTo(plSession, i,
                    isVideo != null && isVideo.test(i));
        }
    }

    public static synchronized void playlistPageCacheHit(
            String kind, String title, String artist,
            String browseId, String playlistId,
            String params, boolean loggedIn,
            List<Api.Item> shown, int pending) {
        long token = startPlaylist(kind, title, artist,
                browseId, playlistId, params, loggedIn);
        plSession.pageCacheHit = true;
        plSession.serverCount = shown == null ? 0 : shown.size();
        if (shown != null) {
            for (Api.Item i : shown) {
                addTrackTo(plSession, i, i.audioSwapPending);
            }
        }
        playlistStage(token, "detail: cache halaman hit, "
                + "tidak ada muatan/penukaran baru yang "
                + "dicatat; buka lagi sesudah cache lewat "
                + "atau tarik untuk memuat ulang");
        playlistFinish(token, plSession.serverCount,
                plSession.serverCount, 0, pending, false, "");
    }

    public static synchronized void playlistFinish(long token,
            int serverCount, int shownCount, int dropped,
            int pending, boolean incomplete, String error) {
        if (plSession == null
                || (token != 0
                    && plSession.startedAt != token)) return;
        if (serverCount >= 0) plSession.serverCount = serverCount;
        plSession.shownCount = shownCount;
        plSession.dropped = dropped;
        plSession.pending = Math.max(0, pending);
        plSession.incomplete = incomplete;
        plSession.error = clean(error);
        plSession.finishedAt = System.currentTimeMillis();
        lastPlaylistText = render(plSession, true);
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null) {
                NativeData.setRaw(ctx, PL_KEY,
                        lastPlaylistText);
            }
        } catch (Throwable ignored) {}
    }

    /** Laporan kartu mix Radio terakhir dirakit: membuktikan
     *  kartu Mix Anda/mood yang gugur di parse/dedupe/
     *  gabung perpustakaan walau kartunya tidak pernah
     *  bisa diketuk untuk membuka detail playlist. */
    public static synchronized void mixCardReport(String text) {
        String cleaned = clean(text);
        if (cleaned.isEmpty()) return;
        // clean() meratakan baris baru; laporan kartu
        // dibangun per baris oleh pemanggil lewat
        // mixCardLines, jadi di sini hanya jaring rahasia
        // per baris yang dipertahankan.
        StringBuilder b = new StringBuilder();
        for (String line : nz(text).split("\\n")) {
            if (b.length() > 0) b.append("\n");
            b.append(clean(line));
        }
        lastMixCardText = b.toString();
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null) {
                NativeData.setRaw(ctx, MIX_KEY,
                        lastMixCardText);
            }
        } catch (Throwable ignored) {}
    }

    // ---- Diagnostik halaman artis (Denny, 2026-12-30) ----
    // Sesi terpisah: artis terakhir dibuka, tahap
    // browse/parse/continuation/Top songs/penukaran,
    // section + jumlah isi, incomplete/errorKind.
    // Tanpa email/token/cookie: hanya status masuk.

    public static synchronized long startArtist(String title,
            String browseId, String params, boolean loggedIn) {
        artSession = new Session();
        artSession.kind = "artist";
        artSession.title = clean(title);
        artSession.browseId = clean(browseId);
        artSession.params = clean(params);
        artSession.loggedIn = loggedIn;
        artSession.hl = ContentLocale.hl();
        artSession.gl = ContentLocale.gl();
        return artSession.startedAt;
    }

    public static synchronized void artistStage(long token,
            String line) {
        if (artSession == null
                || (token != 0
                    && artSession.startedAt != token)) return;
        String cleaned = clean(line);
        if (cleaned.isEmpty()) return;
        int n = artSession.stages.size();
        if (n == 0 || !artSession.stages.get(n - 1)
                .equals(cleaned)) {
            artSession.stages.add(cleaned);
        }
    }

    public static synchronized void artistFinish(long token,
            String title, int songs, int shelves,
            int dropped, int pending, boolean incomplete,
            boolean failed, String error) {
        if (artSession == null
                || (token != 0
                    && artSession.startedAt != token)) return;
        if (!nz(title).trim().isEmpty()) {
            artSession.title = clean(title);
        }
        artSession.serverCount = songs;
        artSession.shownCount = shelves;
        artSession.dropped = dropped;
        artSession.pending = Math.max(0, pending);
        artSession.incomplete = incomplete;
        artSession.error = clean(
                (failed ? "gagal" : "")
                + (!nz(error).isEmpty()
                        ? (failed ? ": " : "") + error : ""));
        artSession.finishedAt = System.currentTimeMillis();
        lastArtistText = renderArtist(artSession);
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null) {
                NativeData.setRaw(ctx, ART_KEY, lastArtistText);
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void artistPageCacheHit(
            String title, String browseId, boolean loggedIn,
            int songs, int shelves, boolean incomplete,
            String error) {
        long token = startArtist(title, browseId, "", loggedIn);
        artSession.pageCacheHit = true;
        artistStage(token, "detail: cache halaman hit, "
                + "tidak ada muatan baru yang dicatat; "
                + "buka lagi sesudah cache lewat atau "
                + "tarik untuk memuat ulang");
        artistFinish(token, title, songs, shelves, 0, 0,
                incomplete, false, error);
    }

    private static String renderArtist(Session s) {
        StringBuilder b = new StringBuilder();
        b.append("Artis terakhir dibuka: ")
                .append(cap(s.title, 180));
        b.append("\nJenis: artist | browseId: ")
                .append(s.browseId.isEmpty()
                        ? "(kosong)" : s.browseId)
                .append(" | params: ")
                .append(s.params.isEmpty()
                        ? "(kosong)" : cap(s.params, 200))
                .append(" | akun: ").append(s.loggedIn
                        ? "masuk" : "belum masuk")
                .append(" | hl/gl: ").append(s.hl)
                .append("/").append(s.gl)
                .append(" | cache halaman: ")
                .append(s.pageCacheHit ? "hit" : "tidak hit");
        b.append("\nDibuka: ").append(time(s.startedAt));
        if (s.finishedAt > 0) {
            b.append(" | selesai: ").append(time(s.finishedAt))
                    .append(" (")
                    .append(Math.max(0,
                            s.finishedAt - s.startedAt))
                    .append(" ms)");
        }
        b.append("\nLagu tampil: ")
                .append(s.serverCount < 0 ? "?" : s.serverCount)
                .append(" | section tampil: ")
                .append(s.shownCount < 0 ? "?" : s.shownCount)
                .append(" | hilang/dibuang: ").append(s.dropped)
                .append(" | tampil belum tertukar: ")
                .append(s.pending)
                .append(" | belum lengkap: ")
                .append(s.incomplete ? "ya" : "tidak");
        if (!s.error.isEmpty()) {
            b.append("\nError halaman: ")
                    .append(cap(s.error, 320));
        }
        if (!s.stages.isEmpty()) {
            b.append("\nTahap:");
            for (String stage : s.stages) {
                b.append("\n- ").append(cap(stage, 420));
            }
        }
        return b.toString();
    }

    public static synchronized String artistText(Context ctx) {
        if (artSession != null && artSession.finishedAt > 0) {
            return renderArtist(artSession);
        }
        if (!lastArtistText.isEmpty()) return lastArtistText;
        try {
            if (ctx != null) {
                String saved = NativeData.getRaw(ctx,
                        ART_KEY, "");
                if (saved != null && !saved.isEmpty()) {
                    lastArtistText = saved;
                    return saved;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    public static synchronized String playlistText(Context ctx) {
        String body = "";
        if (plSession != null && plSession.finishedAt > 0) {
            body = render(plSession, true);
        } else if (!lastPlaylistText.isEmpty()) {
            body = lastPlaylistText;
        } else {
            try {
                if (ctx != null) {
                    String saved = NativeData.getRaw(ctx,
                            PL_KEY, "");
                    if (saved != null && !saved.isEmpty()) {
                        lastPlaylistText = saved;
                        body = saved;
                    }
                }
            } catch (Throwable ignored) {}
        }
        String mix = lastMixCardText;
        if (mix.isEmpty()) {
            try {
                if (ctx != null) {
                    String saved = NativeData.getRaw(ctx,
                            MIX_KEY, "");
                    if (saved != null && !saved.isEmpty()) {
                        lastMixCardText = saved;
                        mix = saved;
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (body.isEmpty()) return mix;
        return mix.isEmpty() ? body
                : body + "\n\n" + mix;
    }

    private static Track find(String videoId, String title) {
        return findIn(session, videoId, title);
    }

    private static Track findIn(Session target, String videoId,
            String title) {
        if (target == null) return null;
        Track t = target.tracks.get(trackKey(videoId, title));
        if (t != null) return t;
        // Judul bisa dibersihkan sebelum query; cocokkan
        // videoId saja bila unik di sesi itu.
        Track found = null;
        for (Track x : target.tracks.values()) {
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
        // Baris penukaran masuk ke sesi album DAN playlist
        // yang memuat lagu ini (satu lagu bisa jadi bukti
        // di keduanya; sesi lain yang tidak memuatnya
        // tidak ikut tercemar).
        for (Session target : new Session[]{session, plSession}) {
            Track t = findIn(target, videoId, title);
            if (t == null) continue;
            if (!t.lines.contains(cleaned)) t.lines.add(cleaned);
        }
    }

    public static synchronized void swapOutcome(String videoId,
            String title, String outcome) {
        String cleaned = clean(outcome);
        for (Session target : new Session[]{session, plSession}) {
            Track t = findIn(target, videoId, title);
            if (t == null) continue;
            if (cleaned.startsWith(
                            "tampil belum tertukar: cache negatif")
                    && !t.outcome.startsWith("video, menunggu")
                    && !t.outcome.startsWith(
                            "tampil belum tertukar: cache")) {
                continue;
            }
            t.outcome = cleaned;
        }
    }

    public static synchronized boolean isActiveTrack(
            String videoId, String title) {
        return findIn(session, videoId, title) != null
                || findIn(plSession, videoId, title) != null;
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
                persistTracks(ctx, session);
            }
        } catch (Throwable ignored) {}
    }

    /** v1.27.7 (Denny): lagu album terakhir dibuka
     *  disimpan terstruktur supaya Diagnostik lirik album
     *  (Pengaturan) bisa memeriksa lirik semua lagunya
     *  sekaligus tanpa memutar satu-satu, juga sesudah
     *  aplikasi dibuka ulang. */
    /** "3:12" / "1:02:03" -> detik, 0 bila tidak terbaca.
     *  Trek album kadang hanya membawa teks durasi
     *  (durationSec 0): diagnostik lirik album yang
     *  menanya provider dengan durasi 0 membuat gerbang
     *  artis ter-lokal soundtrack gagal ambang durasi. */
    private static int parseDurationRaw(String raw) {
        if (raw == null) return 0;
        String t = raw.trim();
        if (!t.matches("\\d{1,3}(:\\d{2}){1,2}")) return 0;
        int sec = 0;
        for (String part : t.split(":")) {
            sec = sec * 60 + Integer.parseInt(part);
        }
        return sec > 0 && sec <= 86400 ? sec : 0;
    }

    private static void persistTracks(Context ctx, Session s) {
        if (ctx == null || s == null) return;
        try {
            org.json.JSONObject root = new org.json.JSONObject();
            root.put("album", s.title == null ? "" : s.title);
            root.put("artist", s.artist == null ? "" : s.artist);
            org.json.JSONArray arr = new org.json.JSONArray();
            for (Track t : s.tracks.values()) {
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("title", t.title == null ? "" : t.title);
                o.put("artist", t.artist == null ? "" : t.artist);
                // Album lagu kosong -> judul album halaman.
                o.put("album", t.album == null
                        || t.album.trim().isEmpty()
                        ? (s.title == null ? "" : s.title)
                        : t.album);
                o.put("videoId",
                        t.videoId == null ? "" : t.videoId);
                o.put("durationSec", t.durationSec > 0
                        ? t.durationSec
                        : parseDurationRaw(t.durationRaw));
                o.put("durationRaw",
                        t.durationRaw == null ? "" : t.durationRaw);
                arr.put(o);
            }
            root.put("tracks", arr);
            NativeData.setRaw(ctx, "__album_tracks__",
                    root.toString());
        } catch (Throwable ignored) {}
    }

    public static String lastAlbumTitle(Context ctx) {
        try {
            String raw = ctx == null ? ""
                    : NativeData.getRaw(ctx, "__album_tracks__",
                            "");
            if (raw == null || raw.isEmpty()) return "";
            return new org.json.JSONObject(raw)
                    .optString("album", "");
        } catch (Throwable ignored) { return ""; }
    }

    public static String lastAlbumArtist(Context ctx) {
        try {
            String raw = ctx == null ? ""
                    : NativeData.getRaw(ctx, "__album_tracks__",
                            "");
            if (raw == null || raw.isEmpty()) return "";
            return new org.json.JSONObject(raw)
                    .optString("artist", "");
        } catch (Throwable ignored) { return ""; }
    }

    public static java.util.List<InnerTube.Song>
            lastAlbumSongs(Context ctx) {
        java.util.List<InnerTube.Song> out =
                new java.util.ArrayList<>();
        try {
            String raw = ctx == null ? ""
                    : NativeData.getRaw(ctx, "__album_tracks__",
                            "");
            if (raw == null || raw.isEmpty()) return out;
            org.json.JSONArray arr = new org.json.JSONObject(raw)
                    .optJSONArray("tracks");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                InnerTube.Song song = new InnerTube.Song();
                song.title = o.optString("title", "");
                song.artist = o.optString("artist", "");
                song.album = o.optString("album", "");
                song.videoId = o.optString("videoId", "");
                song.durationSec = o.optInt("durationSec", 0);
                if (song.durationSec <= 0) {
                    song.durationSec = parseDurationRaw(
                            o.optString("durationRaw", ""));
                }
                song.durationRaw =
                        o.optString("durationRaw", "");
                if (!song.title.isEmpty()) out.add(song);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static String time(long ms) {
        if (ms <= 0) return "-";
        return new java.text.SimpleDateFormat(
                "d MMM yyyy HH:mm:ss z",
                new java.util.Locale("id"))
                .format(new java.util.Date(ms));
    }

    private static String cap(String s, int max) {
        String out = nz(s).trim();
        if (out.length() <= max) return out;
        return out.substring(0, Math.max(0, max - 1)).trim()
                + "…";
    }

    private static boolean problematic(Track t) {
        return t.outcome.startsWith("tampil belum tertukar")
                || t.outcome.startsWith("hilang")
                || t.outcome.equals("belum diproses")
                || t.outcome.startsWith("video, menunggu")
                || !t.artistPlayCountRaw.isEmpty()
                || !t.albumPlayCountRaw.isEmpty();
    }

    private static class Candidate {
        String key = "";
        String identity = "";
        String result = "";
        String reason = "";
        int score = Integer.MIN_VALUE;
        boolean relevant = false;
        final Set<String> modes = new LinkedHashSet<>();
    }

    private static final Pattern CANDIDATE_RE = Pattern.compile(
            "^kandidat \\[(akun|anonim)\\]\\s+(.*)$");
    private static final Pattern SCORE_RE = Pattern.compile(
            "skor(?: judul)?\\s+(-?\\d+)");
    private static final Pattern ATTEMPT_RE = Pattern.compile(
            "^pencarian (akun|anonim) percobaan (\\d+): "
                    + "HTTP (-?\\d+) dalam (\\d+) ms"
                    + "(?: \\((.*)\\))?$");
    private static final Pattern SERVER_COUNT_RE =
            Pattern.compile(
                    "^kandidat dari server \\((akun|anonim)\\): "
                            + "(\\d+)$");
    private static final Pattern BEST_RE = Pattern.compile(
            "^skor terbaik \\((akun|anonim)\\): (.*)$");

    private static Candidate parseCandidate(String rawLine) {
        String line = nz(rawLine).trim();
        boolean last = line.startsWith("[terakhir]");
        if (last) line = line.substring("[terakhir]".length())
                .trim();
        Matcher m = CANDIDATE_RE.matcher(line);
        if (!m.matches()) return null;
        Candidate c = new Candidate();
        c.modes.add(m.group(1) + (last ? "/terakhir" : ""));
        String rest = m.group(2).trim();
        int arrow = rest.lastIndexOf(" -> ");
        if (arrow >= 0) {
            c.identity = rest.substring(0, arrow).trim();
            c.result = rest.substring(arrow + 4).trim();
        } else {
            c.identity = rest;
            c.result = "";
        }
        String videoId = c.identity;
        int pipe = c.identity.lastIndexOf(" | ");
        if (pipe >= 0) {
            videoId = c.identity.substring(pipe + 3).trim();
        }
        c.key = !videoId.isEmpty() && !videoId.contains(" ")
                ? "id:" + videoId
                : "identity:" + c.identity.toLowerCase(
                        java.util.Locale.ROOT);
        Matcher sm = SCORE_RE.matcher(c.result);
        if (sm.find()) {
            try { c.score = Integer.parseInt(sm.group(1)); }
            catch (Throwable ignored) {}
        }
        c.reason = c.result.replaceFirst("^ditolak:\\s*", "")
                .replaceAll(",?\\s*skor judul\\s+-?\\d+", "")
                .replaceAll("\\s*\\((?:di bawah|lolos) ambang "
                        + "140\\)", "")
                .trim();
        if (c.reason.isEmpty()) c.reason = "tanpa alasan";
        c.relevant = c.result.startsWith("skor ")
                || c.reason.startsWith("varian lain")
                || c.reason.startsWith("artis beda")
                || c.reason.startsWith("artis kandidat kosong")
                || c.reason.startsWith("tanpa artis asal");
        return c;
    }

    private static List<Candidate> candidates(Track t) {
        Map<String, Candidate> byKey = new LinkedHashMap<>();
        for (String line : t.lines) {
            Candidate c = parseCandidate(line);
            if (c == null) continue;
            Candidate old = byKey.get(c.key);
            if (old == null) {
                byKey.put(c.key, c);
                continue;
            }
            old.modes.addAll(c.modes);
            boolean better = c.score > old.score
                    || (old.result.startsWith("ditolak:")
                            && c.result.startsWith("skor "));
            if (better) {
                old.identity = c.identity;
                old.result = c.result;
                old.reason = c.reason;
                old.score = c.score;
                old.relevant = c.relevant;
            } else {
                old.relevant = old.relevant || c.relevant;
            }
        }
        List<Candidate> out = new ArrayList<>(byKey.values());
        out.sort(Comparator
                .comparingInt((Candidate c) -> c.score)
                .reversed());
        return out;
    }

    private static String candidateSummary(Track t,
                                           int maxRelevant) {
        List<Candidate> all = candidates(t);
        if (all.isEmpty()) {
            return "   kandidat: tidak ada yang tercatat";
        }
        StringBuilder b = new StringBuilder();
        int shown = 0;
        int relevantHidden = 0;
        Map<String, Integer> irrelevant = new LinkedHashMap<>();
        for (Candidate c : all) {
            if (c.relevant && shown < maxRelevant) {
                if (shown > 0) b.append("\n");
                b.append("   kandidat relevan [")
                        .append(String.join("+", c.modes))
                        .append("] ")
                        .append(cap(c.identity, 330))
                        .append(" -> ")
                        .append(cap(c.result, 130));
                shown++;
            } else if (c.relevant) {
                relevantHidden++;
            } else {
                irrelevant.put(c.reason,
                        irrelevant.getOrDefault(c.reason, 0) + 1);
            }
        }
        if (shown == 0) {
            b.append("   kandidat relevan: tidak ada");
        }
        if (relevantHidden > 0) {
            b.append("\n   kandidat relevan lain: ")
                    .append(relevantHidden)
                    .append(" diringkas");
        }
        if (!irrelevant.isEmpty()) {
            int total = 0;
            StringBuilder reasons = new StringBuilder();
            for (Map.Entry<String, Integer> e
                    : irrelevant.entrySet()) {
                total += e.getValue();
                if (reasons.length() > 0) reasons.append(", ");
                reasons.append(cap(e.getKey(), 70))
                        .append(" ").append(e.getValue());
            }
            b.append("\n   kandidat tidak relevan: ")
                    .append(total).append(" unik (")
                    .append(reasons).append(")");
        }
        return b.toString();
    }

    private static String attemptSummary(Track t) {
        String query = "";
        Set<String> variants = new LinkedHashSet<>();
        Map<String, Integer> attempts = new LinkedHashMap<>();
        Map<String, Long> attemptMs = new LinkedHashMap<>();
        List<String> serverCounts = new ArrayList<>();
        Map<String, String> best = new LinkedHashMap<>();
        Set<String> notes = new LinkedHashSet<>();
        for (String raw : t.lines) {
            String line = nz(raw).trim();
            if (line.startsWith("[terakhir]")) {
                line = line.substring("[terakhir]".length())
                        .trim();
            }
            if (line.startsWith("query swap:")) {
                if (query.isEmpty()) query = line;
            } else if (line.startsWith("query varian:")) {
                variants.add(line.substring(
                        "query varian:".length()).trim());
            } else {
                Matcher am = ATTEMPT_RE.matcher(line);
                Matcher cm = SERVER_COUNT_RE.matcher(line);
                Matcher bm = BEST_RE.matcher(line);
                if (am.matches()) {
                    String key = am.group(1) + " HTTP "
                            + am.group(3)
                            + (am.group(5) == null ? ""
                                    : " (" + am.group(5) + ")");
                    attempts.put(key,
                            attempts.getOrDefault(key, 0) + 1);
                    long ms = 0;
                    try { ms = Long.parseLong(am.group(4)); }
                    catch (Throwable ignored) {}
                    attemptMs.put(key, Math.max(
                            attemptMs.getOrDefault(key, 0L), ms));
                } else if (cm.matches()) {
                    serverCounts.add(cm.group(1) + " "
                            + cm.group(2));
                } else if (bm.matches()) {
                    String old = best.get(bm.group(1));
                    if (old == null
                            || bm.group(2).compareTo(old) > 0) {
                        best.put(bm.group(1), bm.group(2));
                    }
                } else if (line.startsWith("cache penukaran:")
                        || line.startsWith("batas waktu swap")
                        || line.startsWith("pengecualian")
                        || line.startsWith("query kosong")
                        || line.startsWith("jalur akun tidak")
                        || line.startsWith("retry sesudah")) {
                    notes.add(line);
                }
            }
        }
        StringBuilder b = new StringBuilder();
        if (!query.isEmpty()) {
            b.append("\n   ").append(cap(query, 300));
        }
        if (!variants.isEmpty()) {
            List<String> list = new ArrayList<>(variants);
            b.append("\n   query varian: ");
            for (int i = 0; i < Math.min(3, list.size()); i++) {
                if (i > 0) b.append("; ");
                b.append(cap(list.get(i), 150));
            }
            if (list.size() > 3) {
                b.append("; +").append(list.size() - 3)
                        .append(" lagi");
            }
        }
        if (!attempts.isEmpty()) {
            b.append("\n   pencarian: ");
            boolean first = true;
            for (Map.Entry<String, Integer> e
                    : attempts.entrySet()) {
                if (!first) b.append("; ");
                first = false;
                b.append(e.getKey()).append(" x")
                        .append(e.getValue())
                        .append(" maks ")
                        .append(attemptMs.getOrDefault(
                                e.getKey(), 0L))
                        .append(" ms");
            }
        }
        if (!serverCounts.isEmpty()) {
            b.append("\n   kandidat server per pencarian: ");
            for (int i = 0;
                    i < Math.min(6, serverCounts.size()); i++) {
                if (i > 0) b.append(", ");
                b.append(serverCounts.get(i));
            }
            if (serverCounts.size() > 6) {
                b.append(", +").append(serverCounts.size() - 6)
                        .append(" pencarian");
            }
        }
        if (!best.isEmpty()) {
            b.append("\n   skor terbaik: ");
            boolean first = true;
            for (Map.Entry<String, String> e : best.entrySet()) {
                if (!first) b.append("; ");
                first = false;
                b.append(e.getKey()).append(" ")
                        .append(cap(e.getValue(), 80));
            }
        }
        int noteShown = 0;
        for (String note : notes) {
            if (noteShown >= 4) break;
            // Cache tidak-hit adalah keadaan biasa; hanya
            // tampilkan bila tidak ada bukti lain yang lebih
            // penting.
            if (note.equals("cache penukaran: tidak hit")
                    && notes.size() > 1) {
                continue;
            }
            b.append("\n   ").append(cap(note, 220));
            noteShown++;
        }
        if (notes.size() > noteShown + 1) {
            b.append("\n   catatan pencarian lain: ")
                    .append(notes.size() - noteShown)
                    .append(" diringkas");
        }
        return b.toString();
    }

    private static String trackDetail(int number, Track t,
                                      int maxCandidates) {
        StringBuilder b = new StringBuilder();
        b.append("\n\n").append(number).append(". ")
                .append(cap(t.title, 170));
        if (!t.artist.isEmpty()) {
            b.append(" — ").append(cap(t.artist, 110));
        }
        b.append("\n   album lagu: ")
                .append(t.album.isEmpty() ? "(kosong)"
                        : cap(t.album, 140))
                .append(" | jenis: ")
                .append(t.type.isEmpty()
                        ? "(tidak ada dari server)" : t.type)
                .append(t.video ? " [video]" : " [audio]")
                .append(" | durasi: ")
                .append(t.durationRaw.isEmpty()
                        ? "(tidak ada)" : t.durationRaw)
                .append("/").append(t.durationSec).append(" dtk")
                .append(" | videoId: ").append(t.videoId);
        if (!t.artistPlayCountRaw.isEmpty()) {
            b.append("\n   artis terbaca jumlah pemutaran: ")
                    .append(cap(t.artistPlayCountRaw, 90));
        }
        if (!t.albumPlayCountRaw.isEmpty()) {
            b.append("\n   album terbaca jumlah pemutaran: ")
                    .append(cap(t.albumPlayCountRaw, 90));
        }
        b.append("\n   hasil: ").append(cap(t.outcome, 240));
        b.append(attemptSummary(t));
        b.append("\n").append(candidateSummary(t, maxCandidates));
        return b.toString();
    }

    private static String trackCompact(int number, Track t) {
        List<Candidate> all = candidates(t);
        String best = "kandidat tidak tercatat";
        for (Candidate c : all) {
            if (c.relevant) {
                best = "kandidat terbaik "
                        + (c.score == Integer.MIN_VALUE
                                ? c.reason : "skor " + c.score
                                        + ", " + c.reason);
                break;
            }
        }
        return "\n" + number + ". " + cap(t.title, 120)
                + " — " + cap(t.outcome, 150)
                + " | " + cap(best, 130);
    }

    /**
     * Laporan ringkas (Denny, 2026-12-29): salinan lama
     * terpotong saat ditempel ke chat karena semua lagu,
     * semua percobaan akun/anonim/varian, dan semua kandidat
     * ditulis berulang. Sekarang ringkasan + lagu bermasalah
     * + kandidat relevan/terbaik dan alasan; kandidat tidak
     * relevan hanya jumlah per alasan, duplikat antar jalur
     * digabung. Bukti akar tetap ada, panjang jauh di bawah
     * batas tempel chat.
     */
    private static String render(Session s) {
        return render(s, false);
    }

    private static String render(Session s, boolean playlist) {
        StringBuilder b = new StringBuilder();
        b.append(playlist
                        ? "Playlist terakhir dibuka: "
                        : "Album terakhir dibuka: ")
                .append(cap(s.title, 180));
        if (!s.artist.isEmpty()) {
            b.append(" — ").append(cap(s.artist, 120));
        }
        if (!s.artistPlayCountRaw.isEmpty()) {
            b.append(" (artis terbaca jumlah pemutaran: ")
                    .append(cap(s.artistPlayCountRaw, 90))
                    .append(")");
        }
        b.append("\nJenis: ").append(s.kind.isEmpty()
                ? (playlist ? "playlist" : "album") : s.kind)
                .append(" | browseId: ")
                .append(s.browseId.isEmpty()
                        ? "(kosong)" : s.browseId)
                .append(" | akun: ").append(s.loggedIn
                        ? "masuk" : "belum masuk")
                .append(" | hl/gl: ").append(s.hl)
                .append("/").append(s.gl)
                .append(" | cache halaman: ")
                .append(s.pageCacheHit ? "hit" : "tidak hit");
        if (playlist) {
            b.append("\nplaylistId: ")
                    .append(s.playlistId.isEmpty()
                            ? "(kosong)" : s.playlistId)
                    .append(" | params: ")
                    .append(s.params.isEmpty()
                            ? "(kosong)" : s.params);
        }
        b.append("\nDibuka: ").append(time(s.startedAt));
        if (s.finishedAt > 0) {
            b.append(" | selesai: ").append(time(s.finishedAt))
                    .append(" (")
                    .append(Math.max(0,
                            s.finishedAt - s.startedAt))
                    .append(" ms)");
        }
        int swapped = 0, pending = 0, audioAsIs = 0;
        List<Integer> problemNumbers = new ArrayList<>();
        List<Track> problems = new ArrayList<>();
        int n = 0;
        for (Track t : s.tracks.values()) {
            n++;
            if (t.outcome.startsWith("ditukar")) swapped++;
            else if (t.outcome.startsWith(
                    "tampil belum tertukar")) pending++;
            else if (t.outcome.startsWith("audio,")) {
                audioAsIs++;
            }
            if (problematic(t)) {
                problemNumbers.add(n);
                problems.add(t);
            }
        }
        b.append("\nServer: ")
                .append(s.serverCount < 0 ? "?" : s.serverCount)
                .append(" | tampil: ")
                .append(s.shownCount < 0 ? "?" : s.shownCount)
                .append(" | tertukar ke audio: ").append(swapped)
                .append(" | audio apa adanya: ").append(audioAsIs)
                .append(" | tampil belum tertukar: ")
                .append(playlist
                        ? Math.max(pending, s.pending)
                        : pending)
                .append(" | hilang/dibuang: ").append(s.dropped)
                .append(" | belum lengkap: ")
                .append(s.incomplete ? "ya" : "tidak");
        if (!s.error.isEmpty()) {
            b.append("\nError halaman: ")
                    .append(cap(s.error, 320));
        }
        if (playlist && !s.stages.isEmpty()) {
            b.append("\nTahap:");
            for (String stage : s.stages) {
                b.append("\n- ").append(cap(stage, 420));
            }
        }
        if (s.tracks.isEmpty()) {
            b.append("\nBelum ada daftar lagu server yang "
                    + "tercatat.");
            return b.toString();
        }
        if (problems.isEmpty()) {
            b.append("\nSemua lagu server tampil; tidak ada "
                    + "lagu bermasalah.");
            return b.toString();
        }
        b.append("\nLagu bermasalah: ").append(problems.size())
                .append(" (detail di bawah; lagu yang beres "
                        + "tidak diulang)");
        int detailMax = Math.min(5, problems.size());
        int maxCandidates = problems.size() > 4 ? 2 : 3;
        for (int i = 0; i < detailMax; i++) {
            b.append(trackDetail(problemNumbers.get(i),
                    problems.get(i), maxCandidates));
        }
        if (problems.size() > detailMax) {
            b.append("\n\nLagu bermasalah lain diringkas:");
            for (int i = detailMax; i < problems.size(); i++) {
                b.append(trackCompact(problemNumbers.get(i),
                        problems.get(i)));
            }
        }
        return b.toString();
    }

    /** Diagnostik tersimpan format lama (sebelum laporan
     *  ringkas) juga diringkas saat dibaca, supaya salinan
     *  lama tidak tetap terpotong di chat. */
    private static String compactLegacy(String raw) {
        if (raw == null || raw.length() <= 7000) return nz(raw);
        String[] lines = raw.split("\\n");
        Pattern heading = Pattern.compile("^(\\d+)\\.\\s+(.*)$");
        StringBuilder summary = new StringBuilder();
        List<Track> problems = new ArrayList<>();
        List<Integer> numbers = new ArrayList<>();
        Track current = null;
        int currentNumber = 0;
        boolean inTracks = false;
        for (String line : lines) {
            Matcher hm = heading.matcher(line.trim());
            if (hm.matches()) {
                inTracks = true;
                if (current != null && problematic(current)) {
                    problems.add(current);
                    numbers.add(currentNumber);
                }
                current = new Track();
                try {
                    currentNumber = Integer.parseInt(hm.group(1));
                } catch (Throwable ignored) {
                    currentNumber = numbers.size() + 1;
                }
                current.title = hm.group(2).trim();
                continue;
            }
            if (!inTracks) {
                if (!line.trim().isEmpty()
                        && summary.length() < 1400) {
                    if (summary.length() > 0) summary.append("\n");
                    summary.append(cap(line.trim(), 260));
                }
                continue;
            }
            if (current == null) continue;
            String t = line.trim();
            if (t.startsWith("videoId:")) {
                current.videoId = t.substring(8).trim();
            } else if (t.startsWith("jenis:")) {
                current.type = t.substring(6).trim();
                current.video = t.contains("[video]");
            } else if (t.startsWith("durasi mentah:")) {
                current.durationRaw = t.substring(14).trim();
            } else if (t.startsWith("album lagu:")) {
                current.album = t.substring(11).trim();
            } else if (t.startsWith("hasil:")) {
                current.outcome = t.substring(6).trim();
            } else if (!t.isEmpty()) {
                current.lines.add(t);
            }
            if (InnerTube.isPlayCountText(current.artist)) {
                current.artistPlayCountRaw = current.artist;
                current.artist = "";
            }
        }
        if (current != null && problematic(current)) {
            problems.add(current);
            numbers.add(currentNumber);
        }
        StringBuilder b = new StringBuilder(summary);
        b.append("\nDiagnostik lama diringkas; buka album "
                + "lagi untuk laporan format baru.");
        if (problems.isEmpty()) {
            b.append("\nTidak ada lagu bermasalah yang "
                    + "tercatat.");
            return b.toString();
        }
        int detailMax = Math.min(5, problems.size());
        int maxCandidates = problems.size() > 4 ? 2 : 3;
        for (int i = 0; i < detailMax; i++) {
            b.append(trackDetail(numbers.get(i), problems.get(i),
                    maxCandidates));
        }
        if (problems.size() > detailMax) {
            b.append("\n\nLagu bermasalah lain diringkas:");
            for (int i = detailMax; i < problems.size(); i++) {
                b.append(trackCompact(numbers.get(i),
                        problems.get(i)));
            }
        }
        return b.toString();
    }

    public static synchronized String text(Context ctx) {
        if (session != null && session.finishedAt > 0) {
            return render(session);
        }
        if (!lastText.isEmpty()) return compactLegacy(lastText);
        try {
            if (ctx != null) {
                String saved = NativeData.getRaw(ctx, KEY, "");
                if (saved != null && !saved.isEmpty()) {
                    lastText = saved;
                    return compactLegacy(saved);
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }
}
