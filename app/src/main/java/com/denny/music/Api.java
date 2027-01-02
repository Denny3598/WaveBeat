package com.denny.music;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * InnerTube data layer for the native UI: model + parsers ported
 * faithfully from index.html (innertube/runsText/thumbOf/navInfo/
 * parseListItem/parseTwoRow/parseMultiRow/shelfItems/parseShelves,
 * home assembly, moods, radio, library, search, browse detail,
 * add-to-playlist, artist/album resolution). All methods are
 * blocking (call off-main), never throw, and return empty/null on
 * failure. String fields are never null. See NATIVE-SPEC-v1.0.9.md.
 */
public final class Api {

    private Api() {}

    public static class Item {
        public String kind = "song"; // song|album|artist|playlist|podcast|mix|tile
        public String videoId = "", title = "", artist = "", artistId = "";
        public String album = "", albumId = "", thumbnail = "";
        public String albumArtist = "", albumMeta = "";
        public String browseId = "", playlistId = "", subtitle = "";
        public String query = ""; // v1.6.7 kartu Radio harian
        public int durationSec = 0;
        public String durationRaw = "";
        // v1.1.2 audio-only: MUSIC_VIDEO_TYPE_ATV = audio track;
        // OMV/UGC/etc = video. "" when the renderer carries none.
        public String musicVideoType = "";
        // Tangga lagu: peringkat + arah (naik/turun/tetap).
        public String rank = "", trend = "";
        // v1.20 model jujur: alamat navigasi asli item (rak
        // campuran/podcast tidak kehilangan params/pageType),
        // identitas instance di playlist (hapus lagu), dan
        // kepemilikan playlist akun.
        public String params = "", pageType = "";
        public String setVideoId = "";
        public boolean owned = false, ownedKnown = false;
        /** Kunci tile Radio harian untuk label bahasa aplikasi. */
        public String tileKey = "";
        // v1.21 (F45/G36/F48): badge eksplisit server,
        // artis tampilan lengkap (feat./artis kedua; field
        // artist tetap untuk pencocokan lirik/cover), dan
        // posisi dengar episode podcast (detik).
        public boolean explicit = false;
        // Album/EP/Single: lagu server yang versi audionya
        // belum ketemu TETAP tampil dengan metadata asal;
        // flag ini mewajibkan swap ulang sebelum putar/
        // antre/download, video asal tidak pernah diputar.
        public boolean audioSwapPending = false;
        public String displayArtist = "";
        public int playbackPositionSec = 0;

        public InnerTube.Song toSong() {
            InnerTube.Song s = new InnerTube.Song();
            s.videoId = nz(videoId);
            s.title = nz(title);
            s.artistId = nz(artistId);
            s.albumId = nz(albumId);
            s.albumArtist = nz(albumArtist);
            s.albumMeta = nz(albumMeta);
            s.artist = InnerTube.cleanArtistText(
                    nz(artist), s.artistId);
            s.album = InnerTube.cleanAlbumText(
                    nz(album), s.albumId);
            s.thumbnail = nz(thumbnail);
            s.durationSec = durationSec;
            s.durationRaw = nz(durationRaw);
            s.musicVideoType = nz(musicVideoType);
            s.explicit = explicit;
            s.audioSwapPending = audioSwapPending;
            s.displayArtist = InnerTube
                    .cleanDisplayArtistText(
                            nz(displayArtist), s.artistId);
            if (s.displayArtist.isEmpty()) {
                s.displayArtist = s.artist;
            }
            s.playbackPositionSec =
                    Math.max(0, playbackPositionSec);
            return s;
        }

        public static Item fromSong(InnerTube.Song s) {
            Item i = new Item();
            if (s == null) return i;
            i.kind = "song";
            i.videoId = nz(s.videoId);
            i.title = nz(s.title);
            i.artistId = nz(s.artistId);
            i.albumId = nz(s.albumId);
            i.albumArtist = nz(s.albumArtist);
            i.albumMeta = nz(s.albumMeta);
            i.artist = InnerTube.cleanArtistText(
                    nz(s.artist), i.artistId);
            i.album = InnerTube.cleanAlbumText(
                    nz(s.album), i.albumId);
            i.thumbnail = nz(s.thumbnail);
            i.durationSec = s.durationSec;
            i.durationRaw = nz(s.durationRaw);
            i.musicVideoType = nz(s.musicVideoType);
            i.explicit = s.explicit;
            i.audioSwapPending = s.audioSwapPending;
            i.displayArtist = InnerTube
                    .cleanDisplayArtistText(
                            nz(s.displayArtist), i.artistId);
            if (i.displayArtist.isEmpty()) {
                i.displayArtist = i.artist;
            }
            i.playbackPositionSec =
                    Math.max(0, s.playbackPositionSec);
            return i;
        }
    }

    public static class Section {
        public String title = "", subtitle = "";
        public List<Item> items = new ArrayList<>();
        // Tombol Selengkapnya YT Music (moreContentButton).
        public String moreBrowseId = "", moreParams = "";
        // Rak Video musik: tampil, tapi klik ditukar versi audio.
        public boolean videoShelf = false;
        // v1.20: kelengkapan rak. incomplete = ada sumber/
        // halaman/penukaran yang gagal atau terpotong;
        // failed = rak ini hasil kegagalan, bukan kosong sah;
        // droppedCount = item yang tidak bisa ditampilkan
        // (mis. video tanpa versi audio) -- tidak diam-diam.
        public boolean incomplete = false, failed = false;
        /** Isi rak benar-benar mungkin hilang (gagal/
         *  terbuang), bukan hanya lagu tampil yang
         *  penukaran audionya belum final. */
        public boolean contentIncomplete = false;
        public boolean authExpired = false;
        public String errorKind = "";
        public int droppedCount = 0;
        /** Lagu tampil tapi versi audio belum tertukar. */
        public int pendingSwapCount = 0;
        /** carousel|grid|shelf|playlistShelf|search|synthetic */
        public String shelfKind = "";

        public Section() {}

        public Section(String title, String subtitle, List<Item> items) {
            this.title = nz(title);
            this.subtitle = nz(subtitle);
            if (items != null) this.items = items;
        }
    }

    /** Hasil grid Selengkapnya/perpustakaan beserta status
     *  kelengkapannya. incomplete=true berarti hasil yang
     *  tampil belum tentu semua: halaman lanjutan gagal,
     *  kosong, berulang, atau batas aman tercapai. Hasil
     *  seperti itu tidak boleh di-cache sebagai final. */
    public static class GridResult {
        public List<Item> items = new ArrayList<>();
        public boolean incomplete = false;
        // failed membedakan gagal muat dari memang kosong;
        // authExpired = sesi ditolak, tawarkan masuk ulang.
        public boolean failed = false, authExpired = false;
        public String errorKind = "";
        public int droppedCount = 0;
        public int pendingSwapCount = 0;

        public GridResult() {}

        public GridResult(List<Item> items, boolean incomplete) {
            if (items != null) this.items = items;
            this.incomplete = incomplete;
        }
    }

    public static class Mood {
        public String title = "", params = "", browseId = "", thumbnail = "";
        public int color = 0xFF444444; // ARGB
    }

    /** Section halaman Jenis musik & suasana (Untuk Anda /
     *  Mood & momen / Genre), urutan persis YT Music. */
    public static class MoodSection {
        public String title = "";
        public List<Mood> buttons = new ArrayList<>();
        public boolean incomplete = false, failed = false;
        public boolean authExpired = false;
        public String errorKind = "";
    }

    /** Daftar mood Jelajahi + statusnya. */
    public static class MoodListResult {
        public List<Mood> moods = new ArrayList<>();
        public boolean incomplete = false, failed = false;
        public boolean authExpired = false;
        public String errorKind = "";
    }

    /** Hasil halaman Jenis musik & suasana + statusnya. */
    public static class MoodSectionsResult {
        public List<MoodSection> sections = new ArrayList<>();
        public boolean incomplete = false, failed = false;
        public boolean authExpired = false;
        public String errorKind = "";
    }

    public static class Detail {
        public String kind = "", title = "", subtitle = "", thumbnail = "";
        public String description = "", browseId = "", playlistId = "";
        public String artist = "", meta = "";
        public List<Item> songs = new ArrayList<>();
        public List<Section> shelves = new ArrayList<>();
        // v1.20: halaman kosong/sebagian tidak lagi menyamar
        // sebagai final. incomplete/failed => jangan cache
        // final, tampilkan coba lagi. droppedCount = lagu
        // yang hilang karena penukaran audio gagal/tidak ada.
        public boolean incomplete = false, failed = false;
        /** Isi halaman benar-benar mungkin hilang.
         *  incomplete saja juga mencakup lagu tampil
         *  pending tukar (belum final/tidak di-cache),
         *  yang bukan alasan banner sebagian gagal. */
        public boolean contentIncomplete = false;
        public boolean authExpired = false;
        public String errorKind = "";
        public int droppedCount = 0;
        /** Snapshot progresif: isi sudah tampil, muatan
         *  lengkap (continuation/swap) masih berjalan.
         *  Bukan hasil akhir dan tidak di-cache final. */
        public boolean loading = false;
        /** Lagu album/playlist tampil belum tertukar. */
        public int pendingSwapCount = 0;
        // Keadaan simpan/subscribe di akun bila header
        // menyatakannya secara struktural (tombol toggle).
        public boolean savedKnown = false, saved = false;
        public boolean subscribedKnown = false, subscribed = false;
        /** Target like album/playlist (OLAK/PL) dari header. */
        public String likePlaylistId = "";
    }

    /** Hasil rak-rak + status jujurnya (Beranda/Radio/
     *  Jelajahi/Eksplorasi/podcast). UI domain lain WAJIB
     *  memakai ini (bukan List lama) untuk membedakan
     *  gagal vs kosong dan sebagian vs lengkap. */
    public static class SectionsResult {
        public List<Section> sections = new ArrayList<>();
        public boolean incomplete = false, failed = false;
        public boolean authExpired = false;
        public String errorKind = "";
        public int droppedCount = 0;
        /** Nama sumber yang gagal (mis. home/mood/charts). */
        public List<String> failedSources = new ArrayList<>();
    }

    /** Hasil pencarian: grup yang gagal disebut namanya
     *  (songs/albums/artists/playlists/podcasts/episodes)
     *  supaya UI bisa coba lagi, bukan "tidak ada hasil". */
    public static class SearchResult {
        public List<Section> sections = new ArrayList<>();
        public boolean incomplete = false, failed = false;
        public boolean authExpired = false;
        public String errorKind = "";
        public List<String> failedGroups = new ArrayList<>();
    }

    /** Hasil mutasi akun (buat/tambah/hapus playlist,
     *  simpan album, subscribe artis). ok hanya bila server
     *  benar-benar menyatakan sukses. */
    public static class MutationResult {
        public boolean ok = false, authExpired = false;
        public String errorKind = "";
        public String playlistId = "";
    }

    static String nz(String s) { return s == null ? "" : s; }

    /** Lowercase bebas locale perangkat (Turki i/I, H4). */
    private static String lower(String s) {
        return nz(s).toLowerCase(Locale.ROOT);
    }

    /** Trim termasuk spasi non-ASCII (NBSP/ZWSP/BOM) yang
     *  tidak dibuang String.trim() (mega10). */
    private static String trimWs(String s) {
        String t = nz(s);
        int a = 0, b = t.length();
        while (a < b) {
            char c = t.charAt(a);
            if (c <= ' ' || c == '\u00A0' || c == '\u200B'
                    || c == '\uFEFF' || Character.isWhitespace(c)
                    || Character.isSpaceChar(c)) a++;
            else break;
        }
        while (b > a) {
            char c = t.charAt(b - 1);
            if (c <= ' ' || c == '\u00A0' || c == '\u200B'
                    || c == '\uFEFF' || Character.isWhitespace(c)
                    || Character.isSpaceChar(c)) b--;
            else break;
        }
        return t.substring(a, b);
    }

    /** Kunci gabungan anti-injeksi separator (E12): tiap
     *  bagian diberi panjangnya, jadi "a|b"+"c" != "a"+"b|c". */
    private static String joinKey(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            String v = nz(p);
            sb.append(v.length()).append(':').append(v).append('\u0001');
        }
        return sb.toString();
    }

    // ---- small JSON helpers -------------------------------------------------

    private static JSONObject obj(JSONObject o, String k) {
        return o == null ? null : o.optJSONObject(k);
    }

    private static JSONArray arr(JSONObject o, String k) {
        return o == null ? null : o.optJSONArray(k);
    }

    /** String field, "" when missing/null/not a scalar (never "null"). */
    private static String str(JSONObject o, String k) {
        if (o == null) return "";
        Object v = o.opt(k);
        if (v == null || v == JSONObject.NULL) return "";
        if (v instanceof String) return (String) v;
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        return "";
    }

    private static JSONObject payload(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) {
                o.put((String) kv[i], kv[i + 1]);
            }
        } catch (Exception ignored) {}
        return o;
    }

    /**
     * Kandidat artis/album dari segmen subtitle.
     * Pemisah artis gabungan ("&", ",", "feat.") dan nama
     * sesudahnya adalah artis kedua, bukan album. Ae Dil
     * v1.22.4 membuktikan kegagalannya: subtitle
     * "Pritam & Arijit Singh" membuat album terbaca "&",
     * lalu fallback judul halaman tidak berjalan.
     */
    private static List<String> metadataCandidates(
            List<String> parts, List<String> artistRuns) {
        List<String> cand = new ArrayList<>();
        boolean nextIsCoArtist = false;
        for (String raw : parts) {
            String p = trimWs(raw);
            if (p.isEmpty()
                    || SONG_TYPE_WORD_RE.matcher(p).matches()
                    || DURATION_PREFIX_RE.matcher(p).find()
                    || parseDurationText(p) > 0
                    || YEAR_RE.matcher(p).matches()
                    || isDatePart(p)
                    || InnerTube.isPlayCountText(p)
                    || InnerTube.isPunctuationOnlyText(p)) {
                continue;
            }
            if (InnerTube.isArtistJoinerText(p)) {
                nextIsCoArtist = true;
                continue;
            }
            if (InnerTube.startsWithArtistJoiner(p)) {
                nextIsCoArtist = false;
                continue;
            }
            if (nextIsCoArtist) {
                nextIsCoArtist = false;
                continue;
            }
            if (artistRuns != null
                    && artistRuns.contains(p)) {
                continue;
            }
            if (!cand.contains(p)) cand.add(p);
        }
        return cand;
    }

    private static Item sanitize(Item i) {
        if (i == null) return new Item();
        i.kind = nz(i.kind).isEmpty() ? "song" : i.kind;
        i.videoId = nz(i.videoId);
        i.title = nz(i.title);
        i.artistId = nz(i.artistId);
        i.albumId = nz(i.albumId);
        // Jumlah pemutaran/views bukan artis/album.
        // Id endpoint membuktikan nama asli yang mirip
        // hitungan, jadi hanya yang tanpa id dibuang.
        i.artist = InnerTube.cleanArtistText(
                nz(i.artist), i.artistId);
        i.album = InnerTube.cleanAlbumText(
                nz(i.album), i.albumId);
        i.thumbnail = nz(i.thumbnail);
        i.browseId = nz(i.browseId);
        i.playlistId = nz(i.playlistId);
        // Identitas kartu playlist/mix selalu utuh
        // VL+playlistId (v1.24.1): kartu yang hanya
        // membawa salah satunya tetap bisa dibuka dan
        // didiagnostik, params-nya tidak dibuang.
        if ("playlist".equals(i.kind)
                || "mix".equals(i.kind)) {
            if (i.playlistId.isEmpty()
                    && i.browseId.startsWith("VL")
                    && i.browseId.length() > 2) {
                i.playlistId = i.browseId.substring(2);
            }
            if (i.browseId.isEmpty()
                    && !i.playlistId.isEmpty()) {
                i.browseId = "VL" + i.playlistId;
            }
        }
        i.subtitle = nz(i.subtitle);
        if ("song".equals(i.kind) || "album".equals(i.kind)
                || "single".equals(i.kind)
                || "ep".equals(i.kind)) {
            // Segmen jumlah pemutaran di subtitle lagu/album
            // bukan artis/album; halaman artis tetap boleh
            // menampilkan pendengar bulanan sebagai subtitle.
            i.subtitle = InnerTube.cleanDisplayArtistText(
                    i.subtitle, "");
        }
        i.musicVideoType = nz(i.musicVideoType);
        i.rank = nz(i.rank);
        i.trend = nz(i.trend);
        i.query = nz(i.query);
        i.params = nz(i.params);
        i.pageType = nz(i.pageType);
        i.setVideoId = nz(i.setVideoId);
        i.tileKey = nz(i.tileKey);
        i.displayArtist = InnerTube.cleanDisplayArtistText(
                nz(i.displayArtist), i.artistId);
        if (i.displayArtist.isEmpty()
                && "song".equals(i.kind)) {
            i.displayArtist = i.artist;
        }
        if (i.playbackPositionSec < 0) i.playbackPositionSec = 0;
        i.durationRaw = nz(i.durationRaw);
        if (i.durationSec < 0) i.durationSec = 0;
        return i;
    }

    private static boolean loggedIn() {
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null) return Auth.isLoggedIn(ctx);
        } catch (Throwable ignored) {}
        String c = InnerTube.authCookie;
        return c != null && !c.isEmpty();
    }

    private static String accountName() {
        try {
            Context ctx = InnerTube.appContext;
            if (ctx == null) return "";
            JSONObject a = new JSONObject(NativeData.accountJson(ctx));
            return str(a, "name");
        } catch (Throwable t) {
            return "";
        }
    }

    /** Satu respons browse + status gagalnya (audit #3/#9). */
    private static class RootResult {
        JSONObject root = null;
        boolean failed = false, authExpired = false;
        String errorKind = "";
    }

    private static RootResult rootOf(InnerTube.YtmResult r) {
        RootResult out = new RootResult();
        if (r != null && r.ok) {
            out.root = r.json;
        } else {
            out.failed = true;
            out.authExpired = r != null && r.authExpired;
            out.errorKind = r == null ? "network" : nz(r.errorKind);
            if (out.errorKind.isEmpty()) out.errorKind = "network";
        }
        return out;
    }

    private static RootResult browseResult(String browseId,
                                           String params) {
        if (browseId == null || browseId.isEmpty()) {
            RootResult out = new RootResult();
            out.failed = true;
            out.errorKind = "client";
            return out;
        }
        JSONObject p = payload("browseId", browseId);
        if (params != null && !params.isEmpty()) {
            try { p.put("params", params); } catch (Exception ignored) {}
        }
        return browsePostRetry(p);
    }

    /** Browse baca-saja: satu retry hanya untuk gagal
     *  transient yang cepat (network/server/invalid
     *  <3 dtk). Server lambat yang timeout tidak diulang
     *  (spinner tidak berlipat), auth/rate/client tidak
     *  diulang. Payload persis sama. */
    private static RootResult browsePostRetry(JSONObject p) {
        long start = System.currentTimeMillis();
        RootResult first = rootOf(
                InnerTube.postYtmResult("browse", p));
        if (!first.failed) return first;
        String kind = nz(first.errorKind);
        if (!("network".equals(kind) || "server".equals(kind)
                || "invalid".equals(kind))
                || System.currentTimeMillis() - start >= 3000L) {
            return first;
        }
        try { Thread.sleep(350); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return first;
        }
        RootResult second = rootOf(
                InnerTube.postYtmResult("browse", p));
        return second.failed ? first : second;
    }

    private static JSONObject browseRoot(String browseId, String params) {
        return browseResult(browseId, params).root;
    }

    /** Browse dengan formData negara (Tangga lagu mengikuti
     *  wilayah konten pilihan, bukan selalu Indonesia). */
    private static RootResult browseCountryResult(String browseId,
                                                  String country) {
        if (browseId == null || browseId.isEmpty()) {
            RootResult out = new RootResult();
            out.failed = true;
            out.errorKind = "client";
            return out;
        }
        JSONObject p = payload("browseId", browseId);
        try {
            org.json.JSONArray vals = new org.json.JSONArray();
            vals.put(country);
            JSONObject form = new JSONObject();
            form.put("selectedValues", vals);
            p.put("formData", form);
        } catch (Exception ignored) {}
        return browsePostRetry(p);
    }

    private static JSONObject browseRootCountry(String browseId,
                                                String country) {
        return browseCountryResult(browseId, country).root;
    }

    /** Tandai semua rak hasil sebagian/gagal (salinan UI lama
     *  tetap melihat flag-nya, bukan mengira lengkap). */
    private static SectionsResult sectionsResult(
            List<Section> sections, boolean incomplete,
            boolean failed, boolean authExpired, String errorKind,
            List<String> failedSources) {
        SectionsResult out = new SectionsResult();
        if (sections != null) out.sections = sections;
        out.incomplete = incomplete || failed;
        out.failed = failed;
        out.authExpired = authExpired;
        out.errorKind = nz(errorKind);
        if (failedSources != null) out.failedSources = failedSources;
        for (Section sec : out.sections) {
            if (sec == null) continue;
            if (sec.incomplete || sec.failed) {
                out.incomplete = true;
            }
            // Kegagalan satu sumber global tidak menandai
            // semua section yang berhasil sebagai gagal;
            // flag section hanya dari section itu sendiri.
            if (authExpired) sec.authExpired = true;
            if (sec.errorKind == null || sec.errorKind.isEmpty()) {
                sec.errorKind = out.errorKind;
            }
            out.droppedCount += Math.max(0, sec.droppedCount);
        }
        return out;
    }

    private static SectionsResult copySectionsResult(
            SectionsResult in) {
        if (in == null) {
            return sectionsResult(new ArrayList<>(), true, true,
                    false, "network", null);
        }
        SectionsResult out = new SectionsResult();
        out.sections = copySections(in.sections);
        out.incomplete = in.incomplete;
        out.failed = in.failed;
        out.authExpired = in.authExpired;
        out.errorKind = nz(in.errorKind);
        out.droppedCount = in.droppedCount;
        out.failedSources = in.failedSources == null
                ? new ArrayList<>()
                : new ArrayList<>(in.failedSources);
        return out;
    }

    private static SearchResult copySearchResult(SearchResult in) {
        SearchResult out = new SearchResult();
        if (in == null) {
            out.incomplete = true;
            out.failed = true;
            out.errorKind = "network";
            return out;
        }
        out.sections = copySections(in.sections);
        out.incomplete = in.incomplete;
        out.failed = in.failed;
        out.authExpired = in.authExpired;
        out.errorKind = nz(in.errorKind);
        out.failedGroups = in.failedGroups == null
                ? new ArrayList<>()
                : new ArrayList<>(in.failedGroups);
        return out;
    }

    // ---- parallel helper (JS Promise.allSettled + promiseTimeout) -----------

    private static final AtomicInteger THREAD_N = new AtomicInteger();
    private static final ThreadFactory DAEMON = new ThreadFactory() {
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r,
                    "api-" + THREAD_N.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    };

    /** Pool bersama TERBATAS (G54): dulu cached pool tanpa
     *  batas, playlist ribuan OMV = ribuan thread. Antrean
     *  penuh -> pemanggil menjalankan sendiri (backpressure),
     *  bukan thread baru tanpa batas. */
    private static final ExecutorService PARALLEL_POOL =
            // Inti = maks, kalau tidak antrean menelan tugas
            // dan thread di atas inti tidak pernah lahir.
            new java.util.concurrent.ThreadPoolExecutor(
                    12, 12, 30, TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(512),
                    DAEMON,
                    new java.util.concurrent.ThreadPoolExecutor
                            .CallerRunsPolicy());

    /**
     * Run tasks in parallel; result list aligns with tasks, null where a
     * task failed or exceeded its timeout (ms from start, per task).
     */
    private static <T> List<T> parallel(List<Callable<T>> tasks, long[] timeoutsMs) {
        List<T> out = new ArrayList<>(Collections.<T>nCopies(tasks.size(), null));
        if (tasks.isEmpty()) return out;
        // timeouts kosong/null tidak boleh indeks -1 (mega11).
        long[] budgets = timeoutsMs == null || timeoutsMs.length == 0
                ? new long[]{15000} : timeoutsMs;
        List<Future<T>> futures = new ArrayList<>();
        try {
            for (Callable<T> t : tasks) {
                futures.add(PARALLEL_POOL.submit(t));
            }
        } catch (Throwable submitFailed) {
            // Submit gagal di tengah: batalkan yang sudah jalan,
            // jangan tinggalkan yatim (mega7 perluasan).
            for (Future<T> f : futures) f.cancel(true);
            return out;
        }
        try {
            long start = System.currentTimeMillis();
            for (int i = 0; i < futures.size(); i++) {
                long budget = budgets[Math.min(i, budgets.length - 1)];
                long remain = start + budget - System.currentTimeMillis();
                try {
                    out.set(i, futures.get(i).get(Math.max(remain, 1),
                            TimeUnit.MILLISECONDS));
                } catch (Throwable t) {
                    futures.get(i).cancel(true);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static <T> List<T> parallel(List<Callable<T>> tasks, long timeoutMs) {
        return parallel(tasks, new long[]{timeoutMs});
    }

    // ---- cache halaman + dedupe in-flight -------------------------------
    // Denny (2026-12-28): loading tiap tab/halaman dipercepat.
    // Dulu tiap halaman selalu menembak jaringan dari nol dan
    // permintaan sama yang bersamaan (prefetch + ketuk tab)
    // berjalan dobel. Sekarang hasil halaman di-cache sebentar
    // di memori per akun, permintaan sama berbagi satu muatan,
    // dan salinan dalam (deep copy) dikembalikan supaya mutasi
    // UI (kind/thumbnail/judul) tidak merusak cache. Hasil
    // kosong/gagal tidak di-cache. Pull-to-refresh membuang
    // cache lewat invalidatePageCache() di jalur refresh-nya.

    private static class PageEntry {
        final Object value;
        final long expiresAt;
        PageEntry(Object value, long ttlMs) {
            this.value = value;
            this.expiresAt = System.currentTimeMillis() + ttlMs;
        }
    }

    private static final Map<String, PageEntry> PAGE_CACHE =
            new ConcurrentHashMap<>();
    private static class PageLoad {
        final CountDownLatch done = new CountDownLatch(1);
        volatile Object value = null;
    }

    private static final Map<String, PageLoad> PAGE_INFLIGHT =
            new ConcurrentHashMap<>();

    /** Snapshot detail terakhir per identitas halaman
     *  untuk paint pertama saat dibuka lagi (stale-while-
     *  revalidate): halaman tampil seketika dari snapshot,
     *  muatan segar tetap jalan dan menggantikannya.
     *  Bukan cache final: hasil incomplete tidak pernah
     *  disajikan sebagai hasil akhir. */
    private static final Map<String, Detail> DETAIL_SNAPSHOTS =
            new java.util.LinkedHashMap<>(16, 0.75f, true);
    private static final Map<String, Long> DETAIL_SNAPSHOT_AT =
            new HashMap<>();

    private static String detailSnapshotKey(Item item) {
        // Identitas kanonis: rilisan sama bisa datang
        // sebagai kind album/playlist, playlist sebagai
        // VL... atau playlistId polos, params kadang ada
        // kadang tidak. Kunci lama melewatkan snapshot
        // yang sebenarnya ada.
        String browse = nz(item.browseId);
        String playlist = nz(item.playlistId);
        if (browse.isEmpty() && !playlist.isEmpty()) {
            browse = "VL" + playlist;
        }
        if (playlist.isEmpty() && browse.startsWith("VL")
                && browse.length() > 2) {
            playlist = browse.substring(2);
        }
        return pageKey("detailSnap|" + joinKey(browse,
                playlist, item.params, item.pageType));
    }

    private static long detailQuality(Detail d) {
        if (d == null || d.failed) return -1;
        long songs = d.songs == null ? 0 : d.songs.size();
        long shelfItems = 0;
        if (d.shelves != null) {
            for (Section sh : d.shelves) {
                if (sh != null && sh.items != null) {
                    shelfItems += sh.items.size();
                }
            }
        }
        if (songs == 0 && shelfItems == 0) return -1;
        return (!d.incomplete && !d.loading
                ? 1000000L : 0L)
                + songs * 100L + shelfItems
                - d.pendingSwapCount * 10L
                - d.droppedCount * 50L;
    }

    private static void putDetailSnapshot(Item item,
            Detail detail) {
        if (item == null || detail == null
                || (nz(item.browseId).isEmpty()
                    && nz(item.playlistId).isEmpty())) return;
        if (detailQuality(detail) < 0) return;
        synchronized (DETAIL_SNAPSHOTS) {
            String key = detailSnapshotKey(item);
            Detail old = DETAIL_SNAPSHOTS.get(key);
            // Hasil sebagian/lebih buruk tidak menimpa
            // snapshot lengkap yang sudah tampil bagus.
            if (old != null && detailQuality(old)
                    > detailQuality(detail)) return;
            DETAIL_SNAPSHOTS.put(key, copyDetail(detail));
            DETAIL_SNAPSHOT_AT.put(key,
                    System.currentTimeMillis());
            while (DETAIL_SNAPSHOTS.size() > 32) {
                String oldest = DETAIL_SNAPSHOTS.keySet()
                        .iterator().next();
                DETAIL_SNAPSHOTS.remove(oldest);
                DETAIL_SNAPSHOT_AT.remove(oldest);
            }
        }
    }

    public static Detail peekDetailSnapshot(Item item) {
        return getDetailSnapshot(item);
    }

    private static Detail getDetailSnapshot(Item item) {
        if (item == null || (nz(item.browseId).isEmpty()
                && nz(item.playlistId).isEmpty())) {
            return null;
        }
        synchronized (DETAIL_SNAPSHOTS) {
            String key = detailSnapshotKey(item);
            Detail d = DETAIL_SNAPSHOTS.get(key);
            Long at = DETAIL_SNAPSHOT_AT.get(key);
            long ttl = d != null && !d.incomplete
                    && !d.loading
                    ? 7L * 24 * 60 * 60 * 1000
                    : 30L * 60 * 1000;
            if (d == null || at == null
                    || System.currentTimeMillis() - at > ttl) {
                return null;
            }
            Detail copy = copyDetail(d);
            copy.loading = true;
            copy.incomplete = true;
            copy.failed = false;
            return copy;
        }
    }

    private static String accountKey() {
        // F40: rotasi cookie utuh bukan ganti akun. Identitas
        // = nama akun + nilai SAPISID saja (stabil lintas
        // rotasi cookie lain); tanpa SAPISID, nama saja.
        // joinKey anti tabrakan separator (mega3).
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null && Auth.isLoggedIn(ctx)) {
                String cookie = Auth.cookie(ctx);
                String sapisid = "";
                if (cookie != null) {
                    for (String part : cookie.split(";")) {
                        String p = part.trim();
                        if (p.startsWith("SAPISID=")) {
                            sapisid = p.substring(8);
                            break;
                        }
                    }
                }
                return "akun:" + joinKey(accountName(),
                        sapisid.isEmpty() ? ""
                                : String.valueOf(sapisid.hashCode()));
            }
        } catch (Throwable ignored) {}
        return loggedIn() ? "akun:" + joinKey(accountName(), "")
                : "anon";
    }

    private static String pageKey(String key) {
        // Cache terpisah per akun + bahasa/wilayah konten:
        // ganti bahasa/wilayah tidak memakai cache lama.
        return accountKey() + "|" + ContentLocale.hl()
                + "/" + ContentLocale.gl() + "|" + key;
    }

    /** Buang semua cache konten (ganti bahasa/wilayah
     *  konten atau negara otomatis berubah). */
    public static void clearContentCaches(Context ctx) {
        PAGE_CACHE.clear();
        synchronized (DETAIL_SNAPSHOTS) {
            DETAIL_SNAPSHOTS.clear();
            DETAIL_SNAPSHOT_AT.clear();
        }
        mixArtworkCache.clear();
        mixArtworkMissAt.clear();
        moodCache = null;
        moodCacheAt = 0;
        lastMoodFetch = null;
        if (ctx != null) {
            try { NativeData.setHomeCacheJson(ctx, null); }
            catch (Throwable ignored) {}
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T pageCacheGet(String fullKey,
                                      Function<T, T> copy) {
        PageEntry e = PAGE_CACHE.get(fullKey);
        if (e == null) return null;
        if (System.currentTimeMillis() > e.expiresAt) {
            PAGE_CACHE.remove(fullKey, e);
            return null;
        }
        return copy.apply((T) e.value);
    }

    private static <T> void pageCachePut(String fullKey, T value,
                                         long ttlMs,
                                         Function<T, T> copy) {
        if (PAGE_CACHE.size() > 128) {
            long now = System.currentTimeMillis();
            for (Map.Entry<String, PageEntry> e
                    : PAGE_CACHE.entrySet()) {
                if (now > e.getValue().expiresAt) {
                    PAGE_CACHE.remove(e.getKey(), e.getValue());
                }
            }
            // Masih penuh: buang entri terdekat kedaluwarsa
            // secukupnya, bukan seluruh cache (A8).
            while (PAGE_CACHE.size() > 128) {
                String victim = null;
                long soonest = Long.MAX_VALUE;
                for (Map.Entry<String, PageEntry> e
                        : PAGE_CACHE.entrySet()) {
                    if (e.getValue().expiresAt < soonest) {
                        soonest = e.getValue().expiresAt;
                        victim = e.getKey();
                    }
                }
                if (victim == null) break;
                PAGE_CACHE.remove(victim);
            }
        }
        PAGE_CACHE.put(fullKey,
                new PageEntry(copy.apply(value), ttlMs));
    }

    private static <T> T cachedPage(String key, long ttlMs,
                                    Callable<T> load,
                                    Function<T, T> copy,
                                    Predicate<T> cacheable) {
        String fullKey = pageKey(key);
        T hit = pageCacheGet(fullKey, copy);
        if (hit != null) return hit;
        // Dedupe in-flight: pemilik memuat TANPA menahan lock
        // (F29: load jaringan di dalam synchronized mengunci
        // semua penunggu); penunggu bergabung dengan batas
        // waktu, dan entri in-flight selalu dibersihkan (A8).
        PageLoad mine = new PageLoad();
        PageLoad existing = PAGE_INFLIGHT.putIfAbsent(fullKey, mine);
        if (existing != null) {
            try {
                // Pemilik selalu countDown di finally dan
                // muatannya dibatasi timeout jaringan:
                // penunggu tidak boleh menyerah 60 detik
                // lalu mengarang gagal/Coba lagi palsu
                // selagi pemilik masih memuat.
                existing.done.await();
                if (existing.value != null) {
                    @SuppressWarnings("unchecked")
                    T joined = (T) existing.value;
                    return copy.apply(joined);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            hit = pageCacheGet(fullKey, copy);
            if (hit != null) return hit;
            return null;
        }
        try {
            hit = pageCacheGet(fullKey, copy);
            if (hit != null) {
                mine.value = hit;
                return hit;
            }
            T value = null;
            try { value = load.call(); } catch (Throwable ignored) {}
            if (value != null && cacheable.test(value)) {
                pageCachePut(fullKey, value, ttlMs, copy);
            }
            mine.value = value;
            return value;
        } finally {
            PAGE_INFLIGHT.remove(fullKey, mine);
            mine.done.countDown();
        }
    }

    /** Buang cache halaman yang segmen kuncinya berawalan
     *  prefix (pull-to-refresh). Cocok per segmen sesudah
     *  akun|hl/gl|, bukan substring di mana pun (mega3:
     *  "radio" tidak membuang kunci yang memuat kata itu di
     *  query pencarian). */
    public static void invalidatePageCache(String prefix) {
        if (prefix == null) return;
        String p = prefix.endsWith("|")
                ? prefix.substring(0, prefix.length() - 1) : prefix;
        for (String k : PAGE_CACHE.keySet()) {
            int first = k.indexOf('|');
            int second = first < 0 ? -1 : k.indexOf('|', first + 1);
            String rest = second < 0 ? k : k.substring(second + 1);
            if (rest.equals(p) || rest.startsWith(p + "|")) {
                PAGE_CACHE.remove(k);
            }
        }
    }

    /** Buang cache detail + browseSongs untuk item ini.
     *  Kunci aslinya "detail|" + joinKey(kind, browseId,
     *  ...) berformat panjang-prefiks, jadi prefix lama
     *  "detail|kind|browseId" tidak pernah cocok dan
     *  pull-to-refresh tidak pernah membuang cache
     *  (section yang hilang ikut tersimpan 5 menit).
     *  Prefix joinKey dua bagian pertama cocok persis
     *  dengan awal kunci aslinya. */
    public static void invalidateDetail(Item item) {
        if (item == null) return;
        String browseId = nz(item.browseId);
        if (browseId.isEmpty() && !nz(item.playlistId).isEmpty()) {
            browseId = "VL" + item.playlistId;
        }
        String[] prefixes = {
                "detail|" + joinKey(item.kind, nz(item.browseId)),
                "browseSongs|" + joinKey(item.kind, browseId)};
        for (String k : PAGE_CACHE.keySet()) {
            int first = k.indexOf('|');
            int second = first < 0 ? -1
                    : k.indexOf('|', first + 1);
            String rest = second < 0 ? k : k.substring(second + 1);
            for (String prefix : prefixes) {
                if (rest.startsWith(prefix)) {
                    PAGE_CACHE.remove(k);
                    break;
                }
            }
        }
        // Snapshot sengaja dipertahankan saat refresh:
        // isi lama tetap tampil selagi muatan segar
        // berjalan, gagal refresh tidak mengosongkan
        // halaman yang sudah lengkap.
    }

    private static Item copyItem(Item i) {
        if (i == null) return null;
        Item c = new Item();
        c.kind = nz(i.kind);
        c.videoId = nz(i.videoId);
        c.title = nz(i.title);
        c.artist = nz(i.artist);
        c.artistId = nz(i.artistId);
        c.album = nz(i.album);
        c.albumId = nz(i.albumId);
        c.thumbnail = nz(i.thumbnail);
        c.browseId = nz(i.browseId);
        c.playlistId = nz(i.playlistId);
        c.subtitle = nz(i.subtitle);
        c.query = nz(i.query);
        c.durationSec = i.durationSec;
        c.durationRaw = nz(i.durationRaw);
        c.musicVideoType = nz(i.musicVideoType);
        c.rank = nz(i.rank);
        c.trend = nz(i.trend);
        c.params = nz(i.params);
        c.pageType = nz(i.pageType);
        c.setVideoId = nz(i.setVideoId);
        c.owned = i.owned;
        c.ownedKnown = i.ownedKnown;
        c.tileKey = nz(i.tileKey);
        c.explicit = i.explicit;
        c.audioSwapPending = i.audioSwapPending;
        c.displayArtist = nz(i.displayArtist);
        c.playbackPositionSec = i.playbackPositionSec;
        return c;
    }

    private static List<Item> copyItems(List<Item> in) {
        List<Item> out = new ArrayList<>();
        if (in != null) {
            for (Item i : in) if (i != null) out.add(copyItem(i));
        }
        return out;
    }

    private static Section copySection(Section s) {
        if (s == null) return null;
        Section c = new Section(nz(s.title), nz(s.subtitle),
                copyItems(s.items));
        c.moreBrowseId = nz(s.moreBrowseId);
        c.moreParams = nz(s.moreParams);
        c.videoShelf = s.videoShelf;
        c.incomplete = s.incomplete;
        c.contentIncomplete = s.contentIncomplete;
        c.failed = s.failed;
        c.authExpired = s.authExpired;
        c.errorKind = nz(s.errorKind);
        c.droppedCount = s.droppedCount;
        c.pendingSwapCount = s.pendingSwapCount;
        c.shelfKind = nz(s.shelfKind);
        return c;
    }

    /** Salinan rak dengan item baru, metadata rak utuh.
     *  Semua jalur clean/filter WAJIB lewat sini supaya
     *  moreBrowseId/moreParams/videoShelf/flag tidak hilang
     *  (audit #8: cleanSections Jelajahi/Radio). */
    public static Section copySectionWithItems(
            Section s, List<Item> items) {
        if (s == null) {
            return new Section("", "", items == null
                    ? new ArrayList<>() : items);
        }
        Section c = copySection(s);
        c.items = items == null ? new ArrayList<>() : items;
        return c;
    }

    private static List<Section> copySections(List<Section> in) {
        List<Section> out = new ArrayList<>();
        if (in != null) {
            for (Section s : in) {
                if (s != null) out.add(copySection(s));
            }
        }
        return out;
    }

    private static GridResult copyGridResult(GridResult in) {
        if (in == null) {
            GridResult g = new GridResult(new ArrayList<>(), true);
            g.failed = true;
            g.errorKind = "network";
            return g;
        }
        GridResult g = new GridResult(copyItems(in.items),
                in.incomplete);
        g.failed = in.failed;
        g.authExpired = in.authExpired;
        g.errorKind = nz(in.errorKind);
        g.droppedCount = in.droppedCount;
        g.pendingSwapCount = in.pendingSwapCount;
        return g;
    }

    private static Mood copyMood(Mood m) {
        if (m == null) return null;
        Mood c = new Mood();
        c.title = nz(m.title);
        c.params = nz(m.params);
        c.browseId = nz(m.browseId);
        c.thumbnail = nz(m.thumbnail);
        c.color = m.color;
        return c;
    }

    private static List<MoodSection> copyMoodSections(
            List<MoodSection> in) {
        List<MoodSection> out = new ArrayList<>();
        if (in != null) {
            for (MoodSection s : in) {
                if (s == null) continue;
                MoodSection c = new MoodSection();
                c.title = nz(s.title);
                c.incomplete = s.incomplete;
                c.failed = s.failed;
                c.authExpired = s.authExpired;
                c.errorKind = nz(s.errorKind);
                if (s.buttons != null) {
                    for (Mood m : s.buttons) {
                        if (m != null) c.buttons.add(copyMood(m));
                    }
                }
                out.add(c);
            }
        }
        return out;
    }

    private static Detail copyDetail(Detail d) {
        if (d == null) return null;
        Detail c = new Detail();
        c.kind = nz(d.kind);
        c.title = nz(d.title);
        c.subtitle = nz(d.subtitle);
        c.thumbnail = nz(d.thumbnail);
        c.description = nz(d.description);
        c.browseId = nz(d.browseId);
        c.playlistId = nz(d.playlistId);
        c.artist = InnerTube.cleanArtistText(nz(d.artist), "");
        c.meta = nz(d.meta);
        c.songs = copyItems(d.songs);
        c.shelves = copySections(d.shelves);
        c.incomplete = d.incomplete;
        c.contentIncomplete = d.contentIncomplete;
        c.loading = d.loading;
        c.failed = d.failed;
        c.authExpired = d.authExpired;
        c.errorKind = nz(d.errorKind);
        c.droppedCount = d.droppedCount;
        c.pendingSwapCount = d.pendingSwapCount;
        c.savedKnown = d.savedKnown;
        c.saved = d.saved;
        c.subscribedKnown = d.subscribedKnown;
        c.subscribed = d.subscribed;
        c.likePlaylistId = nz(d.likePlaylistId);
        return c;
    }

    // ---- InnerTube parsing (port of index.html) ------------------------------

    private static String runsText(JSONObject o) {
        if (o == null) return "";
        Object simpleRaw = o.opt("simpleText");
        String simple = simpleRaw instanceof String
                ? (String) simpleRaw : "";
        JSONArray runs = arr(o, "runs");
        if (runs == null) return simple;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r == null) continue;
            Object t = r.opt("text");
            if (t instanceof String) sb.append((String) t);
        }
        String fromRuns = sb.toString();
        // simpleText " " tidak mengalahkan runs berisi (E9);
        // runs kosong -> simpleText apa adanya.
        return trimWs(fromRuns).isEmpty() ? simple : fromRuns;
    }

    /** Teks field yang bisa string polos atau {simpleText/runs}
     *  (H12: title:"..." dulu hilang). Nilai bukan teks
     *  (true/123/objek lain) = kosong, bukan "true" (E9). */
    private static String textOf(Object v) {
        if (v instanceof String) return (String) v;
        if (v instanceof JSONObject) return runsText((JSONObject) v);
        return "";
    }

    private static String textField(JSONObject o, String key) {
        return o == null ? "" : textOf(o.opt(key));
    }

    private static void findAll(Object node, String key, List<JSONObject> out) {
        findAll(node, key, out, 0);
    }

    private static void findAll(Object node, String key,
                                List<JSONObject> out, int depth) {
        if (depth > 64 || out.size() > 4096) return;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                findAll(a.opt(i), key, out, depth + 1);
            }
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject hit = o.optJSONObject(key);
            if (hit != null) out.add(hit);
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                findAll(o.opt(it.next()), key, out, depth + 1);
            }
        }
    }

    /** Ada kunci struktural ini di renderer (bukan sebagai
     *  teks judul/subtitle)? Untuk sinyal kepemilikan (E15:
     *  playlist berjudul persis "playlistDeleteEndpoint"
     *  tidak lagi dianggap milik sendiri). */
    private static boolean hasStructuralKey(Object node, String key,
                                            int depth) {
        if (depth > 32 || node == null) return false;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                if (hasStructuralKey(a.opt(i), key, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (!(node instanceof JSONObject)) return false;
        JSONObject o = (JSONObject) node;
        if (o.has(key) && o.opt(key) instanceof JSONObject) {
            return true;
        }
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if ("title".equals(k) || "subtitle".equals(k)
                    || "text".equals(k) || "simpleText".equals(k)) {
                continue;
            }
            if (hasStructuralKey(o.opt(k), key, depth + 1)) {
                return true;
            }
        }
        return false;
    }

    /** Badge eksplisit server (F45): hanya dari field badges,
     *  bukan substring judul. */
    private static boolean explicitOf(JSONObject it) {
        if (it == null) return false;
        JSONArray badges = arr(it, "badges");
        if (badges == null) return false;
        for (int i = 0; i < badges.length(); i++) {
            JSONObject b = badges.optJSONObject(i);
            if (b == null) continue;
            String raw = b.toString();
            if (raw.contains("MUSIC_EXPLICIT_BADGE")
                    || raw.contains("explicitBadge")) return true;
        }
        return false;
    }

    private static List<JSONObject> findAll(JSONObject root, String key) {
        List<JSONObject> out = new ArrayList<>();
        if (root != null) findAll(root, key, out);
        return out;
    }

    private static String thumbOf(JSONObject item) {
        if (item == null) return "";
        JSONObject t = obj(item, "thumbnail");
        if (t == null) t = obj(item, "thumbnailRenderer");
        if (t == null) return "";
        JSONObject mt = obj(t, "musicThumbnailRenderer");
        if (mt == null) mt = t;
        JSONArray thumbs = null;
        JSONObject inner = obj(mt, "thumbnail");
        if (inner != null) thumbs = arr(inner, "thumbnails");
        if (thumbs == null) thumbs = arr(mt, "thumbnails");
        if (thumbs == null || thumbs.length() == 0) return "";
        // Elemen terakhir rusak/kecil tidak menang (H13):
        // pilih URL sah berukuran terbesar; tanpa ukuran,
        // yang terakhir yang sah.
        String best = "";
        long bestArea = -1;
        for (int i = 0; i < thumbs.length(); i++) {
            JSONObject th = thumbs.optJSONObject(i);
            if (th == null) continue;
            String url = trimWs(str(th, "url"));
            if (!url.startsWith("http")) continue;
            long area = (long) Math.max(0, th.optInt("width", 0))
                    * Math.max(0, th.optInt("height", 0));
            if (area >= bestArea) {
                bestArea = area;
                best = url;
            }
        }
        return best;
    }

    private static class Nav {
        String browseId = "", videoId = "", pageType = "", params = "";
        String playlistId = "";
    }

    private static Nav navInfo(JSONObject endpoint) {
        Nav nav = new Nav();
        if (endpoint == null) return nav;
        JSONObject be = obj(endpoint, "browseEndpoint");
        JSONObject we = obj(endpoint, "watchEndpoint");
        JSONObject wpe = obj(endpoint,
                "watchPlaylistEndpoint");
        if (be != null) {
            nav.browseId = trimWs(str(be, "browseId"));
            nav.params = str(be, "params");
            JSONObject cfg = obj(be, "browseEndpointContextSupportedConfigs");
            JSONObject mcfg = cfg == null ? null
                    : obj(cfg, "browseEndpointContextMusicConfig");
            if (mcfg != null) nav.pageType = str(mcfg, "pageType");
        }
        if (we != null) {
            nav.videoId = trimWs(str(we, "videoId"));
            nav.playlistId = trimWs(str(we, "playlistId"));
            // Params watchEndpoint ikut terbawa (dulu
            // dibuang): kartu mix seed-song membuka
            // playlist-nya dengan params ini bila tidak
            // ada params browse.
            if (nav.params.isEmpty()) {
                nav.params = str(we, "params");
            }
        }
        if (wpe != null) {
            if (nav.playlistId.isEmpty()) {
                nav.playlistId = trimWs(str(wpe, "playlistId"));
            }
            if (nav.params.isEmpty()) {
                nav.params = str(wpe, "params");
            }
        }
        return nav;
    }

    /** Lengkapi identitas endpoint utama dari endpoint
     *  lain item yang sama (onTap/overlay play): playlistId
     *  yang hanya ada di overlay tidak lagi hilang, tetapi
     *  browseId navigasi tidak ditimpa videoId lagu benih
     *  overlay (kartu playlist/album tetap kartu, bukan
     *  lagu lepas). */
    private static Nav mergeNav(Nav primary, Nav extra) {
        if (primary == null) return extra == null ? new Nav() : extra;
        if (extra == null) return primary;
        if (primary.playlistId.isEmpty()) {
            primary.playlistId = extra.playlistId;
        }
        // browseId dilengkapi walau videoId lagu benih
        // sudah ada (dulu digugurkan di sini, sehingga
        // kartu mix watch+overlay kehilangan alamat
        // playlist-nya). Params browse yang menyertai
        // browseId itu menang atas params watch untuk
        // membuka halaman; tanpa params browse, params
        // watch dipertahankan.
        if (primary.browseId.isEmpty()
                && !extra.browseId.isEmpty()) {
            primary.browseId = extra.browseId;
            if (primary.pageType.isEmpty()) {
                primary.pageType = extra.pageType;
            }
            if (!extra.params.isEmpty()) {
                primary.params = extra.params;
            }
        }
        if (primary.pageType.isEmpty()) {
            primary.pageType = extra.pageType;
        }
        if (primary.params.isEmpty()) {
            primary.params = extra.params;
        }
        // VideoId lagu benih tidak ditempel ke kartu
        // playlist/album/artis yang alamat browse-nya
        // sudah jelas (kartu tetap kartu, bukan lagu
        // lepas); episode podcast (MPED) pengecualian.
        if (primary.videoId.isEmpty()
                && (primary.browseId.isEmpty()
                    || primary.browseId.startsWith("MPED"))) {
            primary.videoId = extra.videoId;
        }
        return primary;
    }

    /** Alamat browse ini halaman playlist (VL... atau
     *  pageType playlist server), bukan lagu/artis/album. */
    private static boolean isPlaylistBrowseNav(Nav nav) {
        if (nav == null) return false;
        return nz(nav.browseId).startsWith("VL")
                || nz(nav.pageType).contains("PLAYLIST");
    }

    /** Identitas item dari semua endpoint-nya sendiri:
     *  navigationEndpoint, onTap, dan tombol putar
     *  overlay. Akar Mix Anda v1.23 masih satu kartu:
     *  playlistId mix pribadi sering hanya ada di
     *  overlay/onTap, parser lama hanya membaca
     *  navigationEndpoint sehingga kartu tidak pernah
     *  memenuhi syarat kartu playlist. */
    private static Nav itemNav(JSONObject it) {
        Nav nav = navInfo(obj(it, "navigationEndpoint"));
        nav = mergeNav(nav, navInfo(obj(it, "onTap")));
        // Tombol putar overlay dalam semua bentuk
        // bungkusnya (v1.24.1, akar Mix Anda masih satu
        // kartu): overlay.musicPlayButtonRenderer,
        // overlay.musicItemThumbnailOverlayRenderer
        // .content.musicPlayButtonRenderer, dan
        // thumbnailOverlay.* yang sama. Dulu hanya bentuk
        // pertama yang dibaca, jadi playlistId/params
        // mix pribadi di overlay terbungkus tidak pernah
        // terbaca dan kartunya gugur sebagai lagu video.
        // Pencarian dibatasi subtree overlay/thumbnail
        // item INI saja (bukan menu item lain).
        for (String key : new String[]{"overlay",
                "thumbnailOverlay"}) {
            JSONObject box = obj(it, key);
            if (box == null) continue;
            for (JSONObject playBtn : findAll(box,
                    "musicPlayButtonRenderer")) {
                nav = mergeNav(nav, navInfo(obj(playBtn,
                        "playNavigationEndpoint")));
            }
        }
        JSONObject playBtn = obj(it, "musicPlayButtonRenderer");
        if (playBtn != null) {
            nav = mergeNav(nav, navInfo(
                    obj(playBtn, "playNavigationEndpoint")));
        }
        return nav;
    }

    /** Segmen subtitle adalah kata jenis rilisan utuh
     *  (Single/Singel/EP/Album) di posisi pertama, atau
     *  berdampingan segmen tahun. "Epik High" bukan EP,
     *  album bernama "Single" di tengah subtitle lagu
     *  bukan rilisan. */
    private static boolean isReleaseSubtitle(List<String> parts) {
        if (parts == null || parts.isEmpty()) return false;
        java.util.function.Predicate<String> typeWord = part -> {
            String t = lower(trimWs(part));
            return t.equals("album") || t.equals("single")
                    || t.equals("singel") || t.equals("ep")
                    || t.equals("\u00e1lbum");
        };
        if (typeWord.test(parts.get(0))) return true;
        boolean hasType = false, hasYear = false;
        for (String part : parts) {
            if (typeWord.test(part)) hasType = true;
            if (YEAR_RE.matcher(trimWs(part)).matches()) {
                hasYear = true;
            }
        }
        return hasType && hasYear;
    }

    /**
     * musicVideoType item INI (E1): endpoint navigasi/putar
     * item sendiri didahulukan; menu/feedback bersarang
     * (tipe lagu lain) tidak pernah menang. Scan dibatasi
     * kedalaman, bukan kuadratik seluruh renderer.
     */
    private static String musicVideoTypeOf(Object node) {
        return musicVideoTypeOf(node, 0);
    }

    private static String musicVideoTypeOf(Object node, int depth) {
        if (depth > 24 || node == null) return "";
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String r = musicVideoTypeOf(a.opt(i), depth + 1);
                if (!r.isEmpty()) return r;
            }
            return "";
        }
        if (!(node instanceof JSONObject)) return "";
        JSONObject o = (JSONObject) node;
        String direct = trimWs(str(o, "musicVideoType"));
        if (!direct.isEmpty()) return direct;
        String[] preferred = {"navigationEndpoint", "onTap",
                "playNavigationEndpoint", "watchEndpoint",
                "overlay", "musicPlayButtonRenderer",
                "watchEndpointMusicSupportedConfigs",
                "watchEndpointMusicConfig"};
        for (String k : preferred) {
            if (!o.has(k)) continue;
            String r = musicVideoTypeOf(o.opt(k), depth + 1);
            if (!r.isEmpty()) return r;
        }
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.contains("menu") || k.contains("Menu")
                    || k.contains("feedback")
                    || k.contains("Feedback")) {
                continue;
            }
            String r = musicVideoTypeOf(o.opt(k), depth + 1);
            if (!r.isEmpty()) return r;
        }
        return "";
    }

    /** Durasi "m:ss"/"h:mm:ss" ketat + aman overflow (H14/B13):
     *  pecahan detik diabaikan, komponen >=60 ditolak,
     *  bukan berubah jadi jam. 0 = bukan durasi. */
    private static int parseDurationText(String text) {
        String t = trimWs(text);
        java.util.regex.Matcher m = Pattern.compile(
                "^(\\d{1,3}):([0-5]\\d)(?::([0-5]\\d))?(?:\\.\\d+)?$")
                .matcher(t);
        if (!m.matches()) return 0;
        try {
            long a = Long.parseLong(m.group(1));
            long b = Long.parseLong(m.group(2));
            long sec = m.group(3) == null ? a * 60 + b
                    : a * 3600 + b * 60 + Long.parseLong(m.group(3));
            if (sec <= 0 || sec > 48L * 3600) return 0;
            return (int) sec;
        } catch (Throwable e) {
            return 0;
        }
    }

    private static boolean isDatePart(String part) {
        return Pattern.compile(
                "^\\d{1,2} (jan|feb|mar|apr|mei|may|jun|jul|agu|aug|"
                        + "sep|okt|oct|nov|des|dec)[a-z]*$",
                Pattern.CASE_INSENSITIVE).matcher(trimWs(part)).matches()
                || Pattern.compile(
                        "^(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|"
                                + "nov|dec)[a-z]* \\d{1,2}(, \\d{4})?$",
                        Pattern.CASE_INSENSITIVE)
                        .matcher(trimWs(part)).matches();
    }

    /**
     * v1.1.2 (Denny: "khusus buat audio saja"): a song item is a
     * VIDEO when its musicVideoType is known and not ATV, or its
     * subtitle type word says Video. Unknown type + no Video word
     * is kept (album/playlist tracks often carry no type and are
     * audio); known videos are dropped or swapped to ATV.
     */
    static boolean isVideoSong(Item i) {
        if (i == null || !"song".equals(i.kind)) return false;
        String t = nz(i.musicVideoType);
        // v1.8.2 (Denny podcast kosong): episode podcast
        // adalah audio, bukan video musik -- jangan dibuang/
        // dicarikan versi ATV di detail/search/shelf.
        if ("MUSIC_VIDEO_TYPE_PODCAST_EPISODE".equals(t)) return false;
        if (!t.isEmpty()) return !"MUSIC_VIDEO_TYPE_ATV".equals(t);
        String sub = lower(trimWs(i.subtitle));
        return sub.startsWith("video ") || sub.startsWith("video\u2022")
                || sub.equals("video");
    }

    /** Drop video songs; albums/artists/playlists always kept. */
    private static List<Item> audioOnlyItems(List<Item> items) {
        List<Item> out = new ArrayList<>();
        if (items != null) {
            for (Item i : items) if (!isVideoSong(i)) out.add(i);
        }
        return out;
    }

    private static List<Section> audioOnlyShelves(List<Section> shelves) {
        List<Section> out = new ArrayList<>();
        if (shelves != null) {
            for (Section s : shelves) {
                // Rak campuran: hanya lagu video yang disaring;
                // album/artis/playlist/podcast tetap terjangkau.
                // Kartu mix lagu benih di rak mix diubah jadi
                // kartu mix dulu, bukan dibuang sebagai video.
                List<Item> source = s.items;
                if (!s.videoShelf && isSongMixShelf(s)) {
                    // Mix lagu struktural/judul: benih tetap
                    // lagu, bukan kartu mix; minoritas bukan
                    // lagu di rak umum tetap terjangkau.
                    source = normalizeSongMixSection(
                            s, false, false).items;
                } else if (!s.videoShelf && isMixShelf(s)) {
                    source = new ArrayList<>();
                    for (Item i : s.items) {
                        source.add(isPlaylistCardInMixShelf(i)
                                ? asMixItem(i) : i);
                    }
                }
                List<Item> items = s.videoShelf
                        ? new ArrayList<>(s.items)
                        : audioOnlyItems(source);
                int dropped = (s.items == null ? 0 : s.items.size())
                        - items.size();
                if (!items.isEmpty()) {
                    Section ns = copySectionWithItems(s, items);
                    ns.droppedCount += Math.max(0, dropped);
                    out.add(ns);
                } else if (dropped > 0) {
                    // Rak hilang total tidak menyamar lengkap
                    // dan tidak ikut ter-cache final (A7).
                    Section ns = copySectionWithItems(s, items);
                    ns.droppedCount += dropped;
                    ns.incomplete = true;
                    out.add(ns);
                }
            }
        }
        return out;
    }

    /** Hasil penukaran video->audio beserta kehilangannya. */
    private static class SwapResult {
        List<Item> items = new ArrayList<>();
        boolean incomplete = false;
        int dropped = 0;
        int pending = 0;
        Map<String, Item> swappedByVideo = new HashMap<>();
    }

    /**
     * Album/playlist tracks that are videos: swap each to the
     * same recording's ATV audio version (strict search, cached
     * in InnerTube). Album/EP/Single (keepOriginal): lagu yang
     * belum tertukar TETAP tampil metadata asal dengan
     * audioSwapPending, tidak pernah dibuang dan tidak pernah
     * diputar sebagai video. Di luar album, perilaku lama:
     * dibuang. Parallel, bounded.
     *
     * v1.20 (P8): duplikat sah di playlist TIDAK diruntuhkan
     * (identitas = posisi/setVideoId, bukan videoId+judul),
     * dan timeout/gagal tukar dibedakan dari "memang tidak
     * ada versi audio": keduanya dihitung dropped +
     * incomplete supaya pemanggil tidak meng-cache hasil
     * sebagian sebagai final dan UI bisa menampilkan coba
     * lagi. Urutan server dipertahankan persis.
     */
    private static SwapResult swapVideoSongsResult(List<Item> songs) {
        return swapVideoSongsResult(songs, false);
    }

    private static SwapResult swapVideoSongsResult(
            List<Item> songs, boolean keepOriginal) {
        return swapVideoSongsResult(songs, keepOriginal,
                null, false);
    }

    private static SwapResult swapVideoSongsResult(
            List<Item> songs, boolean keepOriginal,
            java.util.function.Consumer<SwapResult> progress,
            boolean progressive) {
        return swapVideoSongsResult(songs, keepOriginal,
                progress, progressive, 0L);
    }

    /** budgetMs > 0: anggaran total pemanggil (detail
     *  progresif sudah tampil, jadi anggaran swap tidak
     *  lagi menahan paint pertama; batasnya tetap ada
     *  supaya hasil akhir/cache/diagnostik selesai). */
    private static SwapResult swapVideoSongsResult(
            List<Item> songs, boolean keepOriginal,
            java.util.function.Consumer<SwapResult> progress,
            boolean progressive, long budgetMs) {
        SwapResult out = new SwapResult();
        if (songs == null || songs.isEmpty()) return out;
        // mega Api#2: konkurensi TERBATAS (maks 8 pencarian
        // bersamaan), bukan submit semua sekaligus. VideoId
        // sama yang berulang berbagi satu pencarian, tapi
        // tiap instance (setVideoId/posisi) tetap dipertahankan.
        // Poin 1 (Ae Dil): kegagalan sesaat dicoba sekali lagi
        // untuk daftar kecil (album) sebelum lagu dibuang.
        Map<String, Item> swappedByVideo = new HashMap<>();
        Set<String> failedVideos = new HashSet<>();
        List<Integer> pending = new ArrayList<>();
        for (int i = 0; i < songs.size(); i++) {
            if (isVideoSong(songs.get(i))) pending.add(i);
        }
        boolean retrySmall = pending.size() <= 50;
        // Batas waktu keseluruhan swap halaman: timeout
        // tidak beruntun per lagu/jalur/query. Album/EP/
        // Single total 15 dtk untuk semua batch; lagu yang
        // belum tertukar tetap tampil pending dan dicoba
        // lagi saat diputar. Di luar album total 25 dtk.
        // Satu lagu (TOO LATE) anggaran swap-nya 9 dtk,
        // bukan 20,6 dtk timeout beruntun.
        // Album besar progresif: halaman sudah tampil,
        // jadi tidak ada deadline halaman 15 dtk yang
        // dibagi ke semua lagu. Pass 1 akun saja, pass 2
        // penuh (anonim/varian) di latar belakang.
        long totalBudgetMs = budgetMs > 0 ? budgetMs
                : progressive ? 120000L
                : keepOriginal ? 15000L : 25000L;
        int batches = Math.max(1,
                (pending.size() + 7) / 8);
        long perSongBudgetMs = Math.max(3000L,
                Math.min(9000L, totalBudgetMs / batches));
        long hardDeadline = System.currentTimeMillis()
                + totalBudgetMs;
        for (int attempt = 0; attempt < 2; attempt++) {
            List<Integer> todo = new ArrayList<>();
            Set<String> queued = new HashSet<>();
            for (int idx : pending) {
                String vid = nz(songs.get(idx).videoId);
                if (swappedByVideo.containsKey(vid)) continue;
                if (attempt > 0 && !failedVideos.contains(vid)) {
                    continue;
                }
                if (queued.add(vid)) todo.add(idx);
            }
            if (todo.isEmpty()) break;
            if (attempt > 0) {
                if (progressive && todo.isEmpty()) break;
                // Anonim: pass 1 akun-saja sudah jatuh ke
                // jalur anonim/varian penuh; pass 2 identik
                // hanya mengulang pencarian yang sama.
                if (progressive && !loggedIn()) break;
                if (!progressive && !retrySmall
                        || hardDeadline
                                - System.currentTimeMillis()
                                < 2000L) {
                    break;
                }
                // Retry dalam pemuatan yang sama harus
                // benar-benar mencari ulang: cache negatif
                // 15 dtk dari percobaan pertama tidak boleh
                // memblokirnya dan menimpa hasil diagnostik
                // dengan "hit negatif" (Barbie v1.22.3).
                InnerTube.clearNegativeSwapCache();
                try { Thread.sleep(400); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            // Jendela geser 8 pencarian: lagu berikutnya
            // langsung masuk begitu satu selesai (dulu batch
            // 8 menunggu yang paling lambat/timeout, slot
            // lain menganggur). Anggaran per lagu, mode,
            // pencocokan identitas, dan deadline total sama.
            class SwapPart {
                final int songIndex;
                final Item swapped;
                SwapPart(int i, Item v) {
                    songIndex = i; swapped = v;
                }
            }
            final int swapMode = progressive && attempt == 0
                    ? InnerTube.SWAP_ACCOUNT_ONLY
                    : InnerTube.SWAP_FULL;
            CompletionService<SwapPart> swapDone =
                    new ExecutorCompletionService<>(PARALLEL_POOL);
            Map<Future<SwapPart>, Long> swapDeadlines =
                    new HashMap<>();
            Map<Future<SwapPart>, Integer> swapIndexes =
                    new HashMap<>();
            int nextTodo = 0;
            while (nextTodo < todo.size()
                    || !swapDeadlines.isEmpty()) {
                while (swapDeadlines.size() < 8
                        && nextTodo < todo.size()
                        && hardDeadline
                                - System.currentTimeMillis()
                                >= 700L) {
                    final int songIndex = todo.get(nextTodo++);
                    final Item song = sanitize(
                            copyItem(songs.get(songIndex)));
                    final long songBudgetMs = Math.max(700L,
                            Math.min(progressive
                                            ? (attempt == 0
                                                    ? 6000L
                                                    : 9000L)
                                            : perSongBudgetMs,
                                    hardDeadline
                                            - System
                                                    .currentTimeMillis()));
                    try {
                        Future<SwapPart> f = swapDone.submit(
                                () -> {
                            InnerTube.Song audio = InnerTube
                                    .searchAudioVersion(
                                            song.title,
                                            song.artist,
                                            song.album,
                                            song.videoId,
                                            song.durationSec,
                                            song.artistId,
                                            song.albumId,
                                            songBudgetMs,
                                            swapMode);
                            if (audio == null
                                    || nz(audio.videoId)
                                            .isEmpty()) {
                                return new SwapPart(
                                        songIndex, null);
                            }
                            Item swapped = copyItem(song);
                            swapped.videoId = audio.videoId;
                            swapped.musicVideoType =
                                    "MUSIC_VIDEO_TYPE_ATV";
                            swapped.audioSwapPending = false;
                            if (audio.durationSec > 0) {
                                swapped.durationSec =
                                        audio.durationSec;
                            }
                            if (nz(swapped.thumbnail)
                                    .isEmpty()) {
                                swapped.thumbnail =
                                        nz(audio.thumbnail);
                            }
                            return new SwapPart(
                                    songIndex, swapped);
                        });
                        swapDeadlines.put(f, Math.min(
                                hardDeadline,
                                System.currentTimeMillis()
                                        + songBudgetMs + 500L));
                        swapIndexes.put(f, songIndex);
                    } catch (Throwable submitFailed) {
                        failedVideos.add(nz(song.videoId));
                    }
                }
                if (swapDeadlines.isEmpty()) break;
                long now = System.currentTimeMillis();
                long wait = hardDeadline - now;
                for (long deadline : swapDeadlines.values()) {
                    wait = Math.min(wait, deadline - now);
                }
                Future<SwapPart> doneFuture = null;
                if (wait > 0) {
                    try {
                        doneFuture = swapDone.poll(wait,
                                TimeUnit.MILLISECONDS);
                    } catch (Throwable t) {
                        break;
                    }
                }
                boolean changed = false;
                if (doneFuture != null
                        && swapDeadlines.containsKey(
                                doneFuture)) {
                    swapDeadlines.remove(doneFuture);
                    Integer songIndex =
                            swapIndexes.remove(doneFuture);
                    SwapPart part = null;
                    try { part = doneFuture.get(); }
                    catch (Throwable ignored) {}
                    int idx = part != null ? part.songIndex
                            : songIndex == null ? -1
                            : songIndex;
                    if (idx >= 0) {
                        Item song = songs.get(idx);
                        if (part != null
                                && part.swapped != null) {
                            swappedByVideo.put(
                                    nz(song.videoId),
                                    part.swapped);
                            failedVideos.remove(
                                    nz(song.videoId));
                        } else {
                            failedVideos.add(
                                    nz(song.videoId));
                        }
                        changed = true;
                    }
                }
                now = System.currentTimeMillis();
                List<Future<SwapPart>> expired =
                        new ArrayList<>();
                for (Map.Entry<Future<SwapPart>, Long> e
                        : swapDeadlines.entrySet()) {
                    if (e.getValue() <= now
                            || now >= hardDeadline) {
                        expired.add(e.getKey());
                    }
                }
                for (Future<SwapPart> f : expired) {
                    swapDeadlines.remove(f);
                    Integer songIndex = swapIndexes.remove(f);
                    f.cancel(true);
                    if (songIndex != null) {
                        failedVideos.add(nz(songs
                                .get(songIndex).videoId));
                        changed = true;
                    }
                }
                if (changed && progress != null) {
                    SwapResult snap = assembleSwapResult(
                            songs, swappedByVideo,
                            keepOriginal);
                    try { progress.accept(snap); }
                    catch (Throwable ignored) {}
                }
                if (now >= hardDeadline) break;
            }
        }
        return assembleSwapResult(songs, swappedByVideo,
                keepOriginal);
    }

    /** Susun hasil akhir urutan server persis. keepOriginal
     *  (Album/EP/Single): swap gagal total pun semua baris
     *  tampil, pending ditandai untuk swap ulang saat
     *  putar/antre/download. */
    static SwapResult assembleSwapResult(List<Item> songs,
            Map<String, Item> swappedByVideo,
            boolean keepOriginal) {
        SwapResult out = new SwapResult();
        if (swappedByVideo != null) {
            out.swappedByVideo.putAll(swappedByVideo);
        }
        if (songs == null) return out;
        for (Item song : songs) {
            if (song == null) continue;
            if (!isVideoSong(song)) {
                Item shown = sanitize(copyItem(song));
                shown.audioSwapPending = false;
                out.items.add(shown);
                continue;
            }
            Item proto = swappedByVideo == null ? null
                    : swappedByVideo.get(nz(song.videoId));
            if (proto == null) {
                if (keepOriginal) {
                    Item pending = sanitize(copyItem(song));
                    pending.audioSwapPending = true;
                    out.items.add(pending);
                    out.pending++;
                } else {
                    out.dropped++;
                }
                out.incomplete = true;
            } else {
                Item swapped = sanitize(copyItem(song));
                swapped.videoId = proto.videoId;
                swapped.musicVideoType = "MUSIC_VIDEO_TYPE_ATV";
                swapped.audioSwapPending = false;
                swapped.durationSec = proto.durationSec;
                if (nz(swapped.thumbnail).isEmpty()) {
                    swapped.thumbnail = proto.thumbnail;
                }
                out.items.add(swapped);
            }
        }
        return out;
    }

    private static List<Item> swapVideoSongs(List<Item> songs) {
        return swapVideoSongsResult(songs).items;
    }

    private static final Pattern DURATION_RE =
            Pattern.compile("^\\d+[.:]\\d{2}([.:]\\d{2})?$");
    private static final Pattern DURATION_PREFIX_RE =
            Pattern.compile("^\\d+[.:]\\d{2}");
    // Batas kata wajib (mega9: "Epik High" bukan EP) dan
    // kata jenis bahasa konten lain (A4).
    private static final Pattern TYPE_WORD_RE = Pattern.compile(
            "^(album|single|ep|singel|\u00e1lbum)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern SONG_TYPE_WORD_RE =
            Pattern.compile("^(lagu|song|video|album|single|ep|"
                    + "podcast|episode|artis|artist|playlist|mix)$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern YEAR_RE = Pattern.compile("^\\d{4}$");

    /**
     * Kepemilikan playlist dari sinyal struktural renderer:
     * endpoint hapus/edit playlist di menu hanya ada pada
     * playlist sendiri; penulis di subtitle yang sama dengan
     * nama akun juga milik sendiri, penulis lain (termasuk
     * YouTube Music) bukan. Tanpa sinyal: ownedKnown=false
     * dan playlist tidak ditawarkan untuk ditambah (P22/#45).
     */
    private static void markOwnedSignals(Item item, JSONObject it,
                                         List<String> subParts) {
        try {
            if (!"playlist".equals(item.kind)
                    && !"mix".equals(item.kind)
                    && !nz(item.browseId).startsWith("VL")) return;
            if (it != null && (hasStructuralKey(it,
                            "playlistDeleteEndpoint", 0)
                    || hasStructuralKey(it,
                            "deletePlaylistEndpoint", 0)
                    || hasStructuralKey(it,
                            "playlistEditEndpoint", 0))) {
                item.owned = true;
                item.ownedKnown = true;
                return;
            }
            String me = trimWs(accountName());
            // Nama kosong/angka tidak membuktikan apa pun (F44);
            // nama sama hanya sinyal pada bentuk subtitle
            // perpustakaan "Playlist • <penulis> • N lagu".
            boolean meUsable = !me.isEmpty()
                    && !me.matches("\\d+.*");
            if (subParts != null && meUsable
                    && subParts.size() >= 2
                    && SONG_TYPE_WORD_RE.matcher(
                            trimWs(subParts.get(0))).matches()
                    && me.equalsIgnoreCase(trimWs(subParts.get(1)))) {
                item.owned = true;
                item.ownedKnown = true;
                return;
            }
            if (subParts != null) {
                // Subtitle playlist perpustakaan: "Playlist •
                // <penulis> • N lagu". Penulis yang bukan akun
                // dan bukan kata jenis = playlist orang lain.
                if (subParts.size() >= 2 && !me.isEmpty()) {
                    String author = nz(subParts.get(1)).trim();
                    if (!author.isEmpty()
                            && !author.matches("(?i)\\d+.*")
                            && !YEAR_RE.matcher(author).matches()) {
                        item.owned = false;
                        item.ownedKnown = true;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static Item parseListItem(JSONObject it) {
        Item item = new Item();
        if (it == null) return item;
        JSONArray cols = arr(it, "flexColumns");
        // E10: kolom ekstra di depan tidak menggeser judul.
        // Judul = kolom pertama berisi; subtitle = kolom
        // berikutnya yang memuat pemisah/durasi/tautan.
        JSONObject col0 = null, col1 = null;
        List<JSONObject> extraCols = new ArrayList<>();
        if (cols != null) {
            for (int i = 0; i < cols.length(); i++) {
                JSONObject t = flexColumnText(cols, i);
                if (t == null) continue;
                String txt = runsText(t);
                if (trimWs(txt).isEmpty()) continue;
                if (col0 == null) {
                    col0 = t;
                } else if (col1 == null) {
                    col1 = t;
                } else {
                    // Kolom sesudah subtitle tetap diperiksa
                    // untuk artis/album tertaut: baris album
                    // bisa judul | jumlah pemutaran | artis.
                    // Subtitle tampilan tetap kolom kedua
                    // seperti sebelumnya.
                    extraCols.add(t);
                }
            }
        }
        item.title = col0 == null
                ? textField(it, "title") : runsText(col0);
        JSONArray subRuns = col1 == null ? null : arr(col1, "runs");
        if (subRuns == null && col1 != null) {
            String plain = runsText(col1);
            if (!trimWs(plain).isEmpty()) {
                // Subtitle simpleText (E5) dipecah pemisahnya.
                JSONArray synth = new JSONArray();
                for (String part : plain.split(
                        "\\s*[\u2022\u00b7|]\\s*")) {
                    if (!trimWs(part).isEmpty()) {
                        synth.put(payload("text", part));
                    }
                }
                subRuns = synth;
            }
        }
        Nav nav = itemNav(it);
        JSONObject pid = obj(it, "playlistItemData");
        String videoId = pid == null ? ""
                : trimWs(str(pid, "videoId"));
        if (videoId.isEmpty()) videoId = nav.videoId;
        item.videoId = videoId;
        item.playlistId = nav.playlistId;
        List<String> artistRuns = new ArrayList<>();
        List<String> subParts = new ArrayList<>();
        if (subRuns != null) {
            for (int i = 0; i < subRuns.length(); i++) {
                JSONObject r = subRuns.optJSONObject(i);
                if (r == null) continue;
                Nav info = navInfo(obj(r, "navigationEndpoint"));
                String text = trimWs(str(r, "text"));
                if (!text.isEmpty() && !"\u2022".equals(text)
                        && !"\u00b7".equals(text)
                        && !"|".equals(text)) {
                    // Run gabungan "A \u00b7 B"/"A | B" dipecah (E5),
                    // kecuali run bertautan (nama utuh).
                    if (info.browseId.isEmpty()
                            && info.videoId.isEmpty()) {
                        for (String part : text.split(
                                "\\s*[\u2022\u00b7|]\\s*")) {
                            if (!trimWs(part).isEmpty()) {
                                subParts.add(trimWs(part));
                            }
                        }
                    } else {
                        subParts.add(text);
                    }
                }
                if ("MUSIC_PAGE_TYPE_ARTIST".equals(info.pageType)) {
                    if (!text.isEmpty()
                            && !artistRuns.contains(text)) {
                        artistRuns.add(text);
                    }
                    if (item.artist.isEmpty()) {
                        item.artist = text;
                        item.artistId = info.browseId;
                    }
                } else if ("MUSIC_PAGE_TYPE_ALBUM".equals(info.pageType)
                        && item.album.isEmpty()) {
                    item.album = text;
                    item.albumId = info.browseId;
                }
                int dur = parseDurationText(text);
                if (dur > 0) {
                    item.durationSec = dur;
                    item.durationRaw = text;
                }
            }
        }
        List<String> extraParts = new ArrayList<>();
        for (JSONObject extraCol : extraCols) {
            JSONArray extraRuns = arr(extraCol, "runs");
            if (extraRuns == null) {
                String plain = runsText(extraCol);
                for (String part : plain.split(
                        "\\s*[\u2022\u00b7|]\\s*")) {
                    if (!trimWs(part).isEmpty()) {
                        extraParts.add(trimWs(part));
                    }
                }
                continue;
            }
            for (int i = 0; i < extraRuns.length(); i++) {
                JSONObject r = extraRuns.optJSONObject(i);
                if (r == null) continue;
                Nav info = navInfo(obj(r,
                        "navigationEndpoint"));
                String text = trimWs(str(r, "text"));
                if (text.isEmpty() || "\u2022".equals(text)
                        || "\u00b7".equals(text)
                        || "|".equals(text)) continue;
                if ("MUSIC_PAGE_TYPE_ARTIST"
                        .equals(info.pageType)) {
                    if (!artistRuns.contains(text)) {
                        artistRuns.add(text);
                    }
                    if (item.artist.isEmpty()) {
                        item.artist = text;
                        item.artistId = info.browseId;
                    }
                } else if ("MUSIC_PAGE_TYPE_ALBUM"
                        .equals(info.pageType)) {
                    if (item.album.isEmpty()) {
                        item.album = text;
                        item.albumId = info.browseId;
                    }
                } else if (info.browseId.isEmpty()
                        && info.videoId.isEmpty()) {
                    for (String part : text.split(
                            "\\s*[\u2022\u00b7|]\\s*")) {
                        if (!trimWs(part).isEmpty()) {
                            extraParts.add(trimWs(part));
                        }
                    }
                }
                if (item.durationSec == 0) {
                    int dur = parseDurationText(text);
                    if (dur > 0) {
                        item.durationSec = dur;
                        item.durationRaw = text;
                    }
                }
            }
        }
        JSONArray fixed = arr(it, "fixedColumns");
        if (fixed != null) {
            for (int i = 0; i < fixed.length(); i++) {
                JSONObject c = fixed.optJSONObject(i);
                JSONObject rend = c == null ? null
                        : obj(c, "musicResponsiveListItemFixedColumnRenderer");
                String t = runsText(rend == null ? null : obj(rend, "text"));
                // Kolom fixed hanya mengisi bila belum ada
                // durasi sah; tidak menimpa (E6).
                if (item.durationSec == 0) {
                    int dur = parseDurationText(t);
                    if (dur > 0) {
                        item.durationSec = dur;
                        item.durationRaw = t;
                    }
                }
            }
        }
        String typeWord = subParts.isEmpty() ? "" : lower(trimWs(subParts.get(0)));
        String kind = "song";
        if ("MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE".equals(nav.pageType)
                || nz(nav.browseId).startsWith("MPSP")) {
            kind = "podcast"; // v1.8.2
        } else if (nz(nav.browseId).startsWith("MPED")) {
            kind = "song"; // episode podcast (P2)
        } else if ("MUSIC_PAGE_TYPE_ARTIST".equals(nav.pageType)
                || nz(nav.browseId).startsWith("UC")
                || (videoId.isEmpty()
                    && ("artis".equals(typeWord)
                        || "artist".equals(typeWord)))) {
            kind = "artist";
        } else if ("MUSIC_PAGE_TYPE_ALBUM".equals(nav.pageType)
                || nz(nav.browseId).startsWith("MPRE")
                || isReleaseSubtitle(subParts)) {
            // Kartu Single/EP/Album berbentuk watchEndpoint
            // lagu benih tetap rilisan: segmen jenis utuh
            // di subtitle adalah buktinya. "Epik High"
            // bukan segmen EP, tetap lagu.
            kind = "album";
        } else if (isPlaylistBrowseNav(nav)) {
            // Kartu playlist VL dengan lagu benih watch:
            // tetap kartu playlist, bukan lagu lepas.
            kind = "playlist";
        } else if (!nav.browseId.isEmpty() && videoId.isEmpty()) {
            kind = "playlist";
        }
        item.kind = kind;
        if ("song".equals(kind)) {
            // Jumlah pemutaran/views bukan artis/album
            // (iqro' "44 jt pemutaran", TOO LATE
            // "1,6 jt pemutaran"). Bagian itu dilewati,
            // bagian berikutnya yang menjadi artis/album;
            // bila tidak ada, artis tetap kosong supaya
            // fallback artis album bisa mengisinya.
            List<String> allParts = new ArrayList<>(subParts);
            allParts.addAll(extraParts);
            List<String> cand = metadataCandidates(
                    allParts, artistRuns);
            if (item.artist.isEmpty() && !cand.isEmpty()) {
                item.artist = cand.get(0);
            }
            if (item.album.isEmpty()) {
                for (String p : cand) {
                    if (!p.equals(item.artist)) {
                        item.album = p;
                        break;
                    }
                }
            }
        }
        // P3: episode "16 Mei \u2022 NAMA ACARA" -- tanggal
        // bukan artis, acara adalah album/show-nya.
        if ("song".equals(kind) && subParts.size() >= 2
                && isDatePart(subParts.get(0))) {
            if (item.album.isEmpty()) {
                for (int i = subParts.size() - 1; i >= 0; i--) {
                    String p = subParts.get(i);
                    if (!isDatePart(p)
                            && !InnerTube.isPlayCountText(p)
                            && !InnerTube.isPunctuationOnlyText(p)
                            && !InnerTube.isArtistJoinerText(p)) {
                        item.album = p;
                        break;
                    }
                }
            }
            if (isDatePart(item.artist)) item.artist = "";
            if (item.artist.equals(item.album)) item.artist = "";
        }
        item.displayArtist = artistRuns.isEmpty()
                ? item.artist : joinParts(artistRuns)
                        .replace(" \u2022 ", ", ");
        item.browseId = nav.browseId;
        if ("album".equals(kind) && item.browseId.isEmpty()
                && !nz(item.playlistId).isEmpty()) {
            item.browseId = "VL" + item.playlistId;
        }
        item.params = nav.params;
        item.pageType = nav.pageType;
        if (pid != null) {
            item.setVideoId = trimWs(str(pid, "setVideoId"));
        }
        if (nz(nav.browseId).startsWith("MPED")) {
            item.musicVideoType =
                    "MUSIC_VIDEO_TYPE_PODCAST_EPISODE";
        }
        markOwnedSignals(item, it, subParts);
        item.thumbnail = thumbOf(it);
        item.subtitle = joinParts(subParts);
        if (item.musicVideoType.isEmpty()) {
            item.musicVideoType = musicVideoTypeOf(it);
        }
        item.explicit = explicitOf(it);
        // Tangga lagu Artis teratas: customIndexColumn =
        // peringkat + ikon naik/turun/tetap.
        JSONObject cic = obj(obj(it, "customIndexColumn"),
                "musicCustomIndexColumnRenderer");
        if (cic != null) {
            item.rank = runsText(obj(cic, "text")).trim();
            String icon = str(obj(cic, "icon"), "iconType");
            item.trend = icon.contains("UP") ? "naik"
                    : icon.contains("DOWN") ? "turun" : "tetap";
        }
        return sanitize(item);
    }

    private static JSONObject flexColumnText(JSONArray cols, int i) {
        if (cols == null || i >= cols.length()) return null;
        JSONObject c = cols.optJSONObject(i);
        JSONObject rend = c == null ? null
                : obj(c, "musicResponsiveListItemFlexColumnRenderer");
        return rend == null ? null : obj(rend, "text");
    }

    private static String joinParts(List<String> parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(" • ");
            sb.append(p);
        }
        return sb.toString();
    }

    private static Item parseTwoRow(JSONObject it) {
        Item item = new Item();
        if (it == null) return item;
        Nav nav = itemNav(it);
        JSONObject subtitle = obj(it, "subtitle");
        JSONArray subRuns = subtitle == null ? null : arr(subtitle, "runs");
        List<String> parts = new ArrayList<>();
        List<String> artistRuns = new ArrayList<>();
        if (subRuns != null) {
            for (int i = 0; i < subRuns.length(); i++) {
                JSONObject r = subRuns.optJSONObject(i);
                if (r == null) continue;
                Nav info = navInfo(obj(r, "navigationEndpoint"));
                String text = trimWs(str(r, "text"));
                if (!text.isEmpty() && !"\u2022".equals(text)
                        && !"\u00b7".equals(text)
                        && !"|".equals(text)) {
                    if (info.browseId.isEmpty()
                            && info.videoId.isEmpty()) {
                        for (String part : text.split(
                                "\\s*[\u2022\u00b7|]\\s*")) {
                            if (!trimWs(part).isEmpty()) {
                                parts.add(trimWs(part));
                            }
                        }
                    } else {
                        parts.add(text);
                    }
                }
                if ("MUSIC_PAGE_TYPE_ARTIST".equals(info.pageType)) {
                    if (!text.isEmpty()
                            && !artistRuns.contains(text)) {
                        artistRuns.add(text);
                    }
                    if (item.artist.isEmpty()) {
                        item.artist = text;
                        item.artistId = info.browseId;
                    }
                }
                if ("MUSIC_PAGE_TYPE_ALBUM".equals(info.pageType)
                        && item.album.isEmpty()) {
                    item.album = text;
                    item.albumId = info.browseId;
                }
                int dur = parseDurationText(text);
                if (dur > 0) {
                    item.durationSec = dur;
                    item.durationRaw = text;
                }
            }
        } else {
            // Subtitle simpleText/string polos (E5/H12).
            String plain = textField(it, "subtitle");
            for (String part : plain.split(
                    "\\s*[\u2022\u00b7|]\\s*")) {
                if (!trimWs(part).isEmpty()) {
                    parts.add(trimWs(part));
                    int dur = parseDurationText(part);
                    if (dur > 0) {
                        item.durationSec = dur;
                        item.durationRaw = part;
                    }
                }
            }
        }
        String kind = "playlist";
        if ("MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE".equals(nav.pageType)
                || nz(nav.browseId).startsWith("MPSP")) kind = "podcast";
        else if (nz(nav.browseId).startsWith("MPED")) kind = "song";
        else if ("MUSIC_PAGE_TYPE_ARTIST".equals(nav.pageType)
                || nz(nav.browseId).startsWith("UC")) kind = "artist";
        else if ("MUSIC_PAGE_TYPE_ALBUM".equals(nav.pageType)
                || nz(nav.browseId).startsWith("MPRE")
                || isReleaseSubtitle(parts)) kind = "album";
        else if (isPlaylistBrowseNav(nav)) kind = "playlist";
        else if (nz(nav.playlistId).startsWith("RD"))
            // Kartu carousel mix radio: watch lagu benih +
            // playlistId RD adalah kartu mix, bukan lagu.
            // (Baris lagu di dalam playlist adalah
            // listItem, bukan twoRow, jadi tidak ikut.)
            kind = "mix";
        else if (!nav.videoId.isEmpty()) kind = "song";
        item.kind = kind;
        item.videoId = nav.videoId;
        item.browseId = nav.browseId;
        if ("album".equals(kind) && item.browseId.isEmpty()
                && !nz(nav.playlistId).isEmpty()) {
            item.browseId = "VL" + nav.playlistId;
        }
        item.params = nav.params;
        item.pageType = nav.pageType;
        item.playlistId = nav.playlistId;
        // Artis tak bertautan dari bagian subtitle (A16),
        // tanggal episode bukan artis (P3), dan jumlah
        // pemutaran/views bukan artis/album.
        if ("song".equals(kind)) {
            List<String> cand = metadataCandidates(
                    parts, artistRuns);
            if (item.artist.isEmpty() && !cand.isEmpty()) {
                item.artist = cand.get(0);
            }
            if (item.album.isEmpty()) {
                for (String p : cand) {
                    if (!p.equals(item.artist)) {
                        item.album = p;
                        break;
                    }
                }
            }
        }
        if ("song".equals(kind) && parts.size() >= 2
                && isDatePart(parts.get(0))
                && item.album.isEmpty()) {
            for (int i = parts.size() - 1; i >= 0; i--) {
                String p = parts.get(i);
                if (!isDatePart(p)
                        && !InnerTube.isPlayCountText(p)
                        && !InnerTube.isPunctuationOnlyText(p)
                        && !InnerTube.isArtistJoinerText(p)) {
                    item.album = p;
                    break;
                }
            }
            if (item.artist.equals(item.album)) item.artist = "";
        }
        item.displayArtist = artistRuns.isEmpty()
                ? item.artist
                : joinParts(artistRuns).replace(" \u2022 ", ", ");
        markOwnedSignals(item, it, parts);
        item.title = textField(it, "title");
        item.thumbnail = thumbOf(it);
        item.subtitle = joinParts(parts);
        item.musicVideoType = nz(nav.browseId).startsWith("MPED")
                ? "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
                : musicVideoTypeOf(it);
        item.explicit = explicitOf(it);
        return sanitize(item);
    }

    /** "1 j, 17 mnt"/"1 hr 17 min"/"45:10" -> detik, aman
     *  overflow & satuan bahasa lain (H14/A4). */
    private static int parsePodcastDuration(String text) {
        String t = lower(trimWs(text));
        if (t.isEmpty()) return 0;
        int colon = parseDurationText(t);
        if (colon > 0) return colon;
        java.util.regex.Matcher m = Pattern.compile(
                "(\\d{1,6})\\s*(jam|j|hr|h|mnt|menit|min|m|dtk|detik|sec|s)\\b")
                .matcher(t);
        long sec = 0;
        boolean any = false;
        while (m.find()) {
            any = true;
            long v;
            try { v = Long.parseLong(m.group(1)); }
            catch (Throwable e) { return 0; }
            String u = m.group(2);
            if ("jam".equals(u) || "j".equals(u)
                    || "hr".equals(u) || "h".equals(u)) {
                sec += v * 3600;
            } else if ("mnt".equals(u) || "menit".equals(u)
                    || "min".equals(u) || "m".equals(u)) {
                sec += v * 60;
            } else {
                sec += v;
            }
            if (sec > 48L * 3600) return 0;
        }
        return any ? (int) sec : 0;
    }

    private static Item parseMultiRow(JSONObject it) {
        Item item = new Item();
        if (it == null) return item;
        // Identitas dari onTap + overlay item INI saja
        // (E17): playlistId di salah satunya tidak hilang,
        // browseId kartu tidak ditimpa lagu benih overlay.
        Nav nav = itemNav(it);
        String videoId = nav.videoId;
        item.playlistId = nav.playlistId;
        item.title = textField(it, "title");
        item.thumbnail = thumbOf(it);
        item.subtitle = textField(it, "subtitle");
        List<String> subtitleParts = new ArrayList<>();
        for (String part : item.subtitle.split(
                "\\s*[\u2022\u00b7|]\\s*")) {
            if (!trimWs(part).isEmpty()) {
                subtitleParts.add(trimWs(part));
            }
        }
        item.kind = "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"
                        .equals(nav.pageType)
                        || nz(nav.browseId).startsWith("MPSP")
                ? "podcast"
                : nz(nav.browseId).startsWith("MPED") ? "song"
                : "MUSIC_PAGE_TYPE_ARTIST".equals(nav.pageType)
                        || nz(nav.browseId).startsWith("UC")
                        ? "artist"
                : "MUSIC_PAGE_TYPE_ALBUM".equals(nav.pageType)
                        || nz(nav.browseId).startsWith("MPRE")
                        || isReleaseSubtitle(subtitleParts)
                        ? "album"
                : isPlaylistBrowseNav(nav) ? "playlist"
                : nz(nav.playlistId).startsWith("RD") ? "mix"
                : videoId.isEmpty() ? "playlist" : "song";
        item.videoId = videoId;
        item.browseId = nav.browseId;
        if ("album".equals(item.kind) && item.browseId.isEmpty()
                && !nz(item.playlistId).isEmpty()) {
            item.browseId = "VL" + item.playlistId;
        }
        item.params = nav.params;
        item.pageType = nav.pageType;
        // secondTitle bisa jumlah pemutaran, bukan artis.
        // Bila begitu, cari artis/album dari bagian
        // subtitle yang bukan hitungan/tanggal/durasi.
        item.artist = InnerTube.cleanArtistText(
                textField(it, "secondTitle"), "");
        if ("song".equals(item.kind)) {
            List<String> subParts = new ArrayList<>();
            for (String part : item.subtitle.split(
                    "\\s*[\u2022\u00b7|]\\s*")) {
                subParts.add(trimWs(part));
            }
            List<String> cand = metadataCandidates(
                    subParts, null);
            if (item.artist.isEmpty() && !cand.isEmpty()) {
                item.artist = cand.get(0);
            }
            if (item.album.isEmpty()) {
                for (String p : cand) {
                    if (!p.equals(item.artist)) {
                        item.album = p;
                        break;
                    }
                }
            }
        }
        item.displayArtist = item.artist;
        item.musicVideoType = nz(nav.browseId).startsWith("MPED")
                ? "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
                : musicVideoTypeOf(it);
        item.explicit = explicitOf(it);
        // Durasi + posisi episode (P1/F48): server membungkus
        // playbackProgress.musicPlaybackProgressRenderer.
        JSONObject pp = obj(it, "playbackProgress");
        JSONObject ppr = pp == null ? null
                : obj(pp, "musicPlaybackProgressRenderer");
        if (ppr == null) ppr = pp;
        String durText = ppr == null ? ""
                : textField(ppr, "durationText");
        item.durationSec = parsePodcastDuration(durText);
        String posText = ppr == null ? ""
                : textField(ppr, "currentPositionText");
        if (posText.isEmpty() && ppr != null) {
            posText = textField(ppr, "playbackPositionText");
        }
        item.playbackPositionSec = parsePodcastDuration(posText);
        if (item.durationSec == 0) {
            int dur = parseDurationText(item.subtitle);
            if (dur > 0) item.durationSec = dur;
        }
        return sanitize(item);
    }

    /** Tombol navigasi di rak campuran (genre/suasana):
     *  tetap terjangkau sebagai tile, bukan dibuang. */
    private static Item parseNavigationButton(JSONObject b) {
        if (b == null) return null;
        Mood m = moodButton(b);
        if (m == null) return null;
        Item i = new Item();
        i.kind = "tile";
        i.title = m.title;
        i.browseId = m.browseId;
        i.params = m.params;
        i.thumbnail = nz(m.thumbnail);
        if (i.thumbnail.isEmpty()) {
            // Tombol kategori tidak membawa cover; pakai cover
            // mood yang sudah diketahui Jelajahi bila ada.
            loadMoodCovers();
            String cover = moodCoverCache.get(
                    m.browseId + "|" + m.params);
            if (cover != null) i.thumbnail = cover;
        }
        return sanitize(i);
    }

    /** Satu item rak/grid dari renderer dikenal, termasuk
     *  bila dibungkus renderer tak dikenal satu lapis
     *  (varian server baru tidak menghilangkan section). */
    private static Item parseShelfItem(JSONObject c) {
        if (c == null) return null;
        JSONObject list = obj(c, "musicResponsiveListItemRenderer");
        JSONObject two = obj(c, "musicTwoRowItemRenderer");
        JSONObject multi = obj(c, "musicMultiRowListItemRenderer");
        JSONObject navBtn = obj(c, "musicNavigationButtonRenderer");
        if (list != null) return parseListItem(list);
        if (two != null) return parseTwoRow(two);
        if (multi != null) return parseMultiRow(multi);
        if (navBtn != null) return parseNavigationButton(navBtn);
        Iterator<String> it = c.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.contains("menu") || k.contains("Menu")) continue;
            JSONObject v = c.optJSONObject(k);
            if (v == null) continue;
            Item item = parseShelfItem(v);
            if (item != null && !nz(item.title).isEmpty()) {
                return item;
            }
        }
        return null;
    }

    private static List<Item> shelfItems(JSONObject shelf) {
        List<Item> items = new ArrayList<>();
        JSONArray contents = shelf == null ? null
                : arr(shelf, "contents");
        if (contents == null) return items;
        for (int i = 0; i < contents.length(); i++) {
            Item item = parseShelfItem(contents.optJSONObject(i));
            if (item != null && !item.title.isEmpty()) {
                items.add(item);
            }
        }
        return items;
    }

    /** Item gridRenderer (Sorotan / Selengkapnya / hero). */
    private static List<Item> gridItems(JSONObject grid) {
        List<Item> items = new ArrayList<>();
        JSONArray arrItems = grid == null ? null
                : arr(grid, "items");
        if (arrItems == null) return items;
        for (int i = 0; i < arrItems.length(); i++) {
            Item item = parseShelfItem(arrItems.optJSONObject(i));
            if (item != null && !item.title.isEmpty()) {
                items.add(item);
            }
        }
        return items;
    }

    /** Item rilisan (Album/Single/EP) apa pun bentuk
     *  endpoint-nya: kind album, atau segmen jenis utuh
     *  di subtitle. */
    private static boolean isReleaseItem(Item i) {
        if (i == null) return false;
        if ("album".equals(i.kind)) return true;
        List<String> parts = new ArrayList<>();
        for (String part : nz(i.subtitle).split(
                "\\s*[\u2022\u00b7|]\\s*")) {
            if (!trimWs(part).isEmpty()) parts.add(trimWs(part));
        }
        return isReleaseSubtitle(parts);
    }

    /** Rak rilisan artis (Album / Single & EP): judul
     *  menyebut jenisnya, atau mayoritas item rilisan.
     *  Rak seperti ini tidak boleh dibuang sebagai rak
     *  video/duplikat lagu teratas (BABYMONSTER v1.24). */
    private static boolean isReleaseShelf(Section sec) {
        if (sec == null || sec.items == null
                || sec.items.isEmpty()) return false;
        if (Pattern.compile(
                "\\b(album|single|singel|ep)\\b",
                Pattern.CASE_INSENSITIVE)
                .matcher(nz(sec.title)).find()) return true;
        int releases = 0;
        for (Item i : sec.items) {
            if (isReleaseItem(i)) releases++;
        }
        return releases * 2 >= sec.items.size();
    }

    private static boolean isVideoShelfTitle(String title) {
        return Pattern.compile("video musik|music videos",
                Pattern.CASE_INSENSITIVE).matcher(nz(title)).find();
    }

    /**
     * Alamat Selengkapnya satu rak dari semua bentuk renderer:
     * header carousel moreContentButton, bottomEndpoint rak
     * daftar (Top songs/podcast), endpoint judul, dan header
     * grid. P5: rak podcast kehilangan more id/params karena
     * hanya carousel yang dibaca dan salinannya dibuang.
     */
    private static Nav shelfMoreNav(JSONObject shelf,
                                    JSONObject headerRenderer) {
        if (headerRenderer != null) {
            JSONObject more = obj(obj(headerRenderer,
                    "moreContentButton"), "buttonRenderer");
            Nav nav = navInfo(more == null ? null
                    : obj(more, "navigationEndpoint"));
            if (!nav.browseId.isEmpty()) return nav;
        }
        if (shelf != null) {
            Nav nav = navInfo(obj(shelf, "bottomEndpoint"));
            if (!nav.browseId.isEmpty()) return nav;
            JSONObject title = obj(shelf, "title");
            JSONArray runs = title == null ? null : arr(title, "runs");
            if (runs != null) {
                for (int i = 0; i < runs.length(); i++) {
                    JSONObject r = runs.optJSONObject(i);
                    if (r == null) continue;
                    nav = navInfo(obj(r, "navigationEndpoint"));
                    // Tautan artis (UC/pageType artist) di judul
                    // bukan alamat Lihat Semua (E4).
                    if (!nav.browseId.isEmpty()
                            && !nav.browseId.startsWith("UC")
                            && !"MUSIC_PAGE_TYPE_ARTIST"
                                    .equals(nav.pageType)) {
                        return nav;
                    }
                }
            }
            JSONObject more = obj(obj(shelf, "moreContentButton"),
                    "buttonRenderer");
            nav = navInfo(more == null ? null
                    : obj(more, "navigationEndpoint"));
            if (!nav.browseId.isEmpty()) return nav;
        }
        return new Nav();
    }

    private static void applyShelfMore(Section sec, Nav nav) {
        if (sec == null || nav == null) return;
        // Poin 13: browseId+params selalu dari endpoint yang
        // SAMA, utuh. Params endpoint lain tidak ditempel ke
        // browseId yang sudah ada.
        if (nz(sec.moreBrowseId).isEmpty()) {
            sec.moreBrowseId = nz(nav.browseId);
            sec.moreParams = nz(nav.params);
        } else if (sec.moreBrowseId.equals(nz(nav.browseId))
                && nz(sec.moreParams).isEmpty()) {
            sec.moreParams = nz(nav.params);
        }
    }

    private static List<Section> parseShelves(JSONObject root) {
        // Urutan dokumen server (E2), bukan urutan jenis
        // renderer. walkShelves berhenti di tiap rak dan
        // melewati subtree menu (E3).
        return parseShelvesOrdered(root);
    }

    /**
     * parseShelves urutan dokumen (halaman Eksplorasi baru:
     * Sorotan grid harus di depan rak carousel, persis
     * YT Music). Parser lama tidak diubah urutannya.
     */
    private static List<Section> parseShelvesOrdered(JSONObject root) {
        List<Section> shelves = new ArrayList<>();
        if (root != null) {
            walkShelves(root, shelves, new HashSet<>());
        }
        return shelves;
    }

    private static void walkShelves(Object node, List<Section> shelves,
                                    Set<String> seen) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                walkShelves(a.opt(i), shelves, seen);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        JSONObject carousel = obj(o, "musicCarouselShelfRenderer");
        if (carousel == null) {
            carousel = obj(o, "musicImmersiveCarouselShelfRenderer");
        }
        if (carousel != null) {
            JSONObject header = obj(carousel, "header");
            JSONObject h = header == null ? null : obj(header,
                    "musicCarouselShelfBasicHeaderRenderer");
            String title = h == null ? "" : runsText(obj(h, "title"));
            String sub = "";
            if (h != null) {
                sub = runsText(obj(h, "strapline"));
                if (sub.isEmpty()) sub = runsText(obj(h, "subtitle"));
            }
            Section sec = addShelf(shelves, seen, title, sub,
                    shelfItems(carousel), "carousel");
            applyShelfMore(sec, shelfMoreNav(carousel, h));
            return; // jangan masuk lagi ke isi rak
        }
        JSONObject grid = obj(o, "gridRenderer");
        if (grid != null) {
            JSONObject header = obj(grid, "header");
            JSONObject gh = header == null ? null
                    : obj(header, "gridHeaderRenderer");
            String title = gh == null ? ""
                    : runsText(obj(gh, "title"));
            String sub = gh == null ? ""
                    : runsText(obj(gh, "subtitle"));
            Section sec = addShelf(shelves, seen, title, sub,
                    gridItems(grid), "grid");
            applyShelfMore(sec, shelfMoreNav(grid, gh));
            return;
        }
        JSONObject shelf = obj(o, "musicShelfRenderer");
        String shelfKind = "shelf";
        if (shelf == null) {
            shelf = obj(o, "musicPlaylistShelfRenderer");
            shelfKind = "playlistShelf";
        }
        if (shelf != null) {
            Section sec = addShelf(shelves, seen,
                    runsText(obj(shelf, "title")),
                    runsText(obj(shelf, "subtitle")),
                    shelfItems(shelf), shelfKind);
            applyShelfMore(sec, shelfMoreNav(shelf, null));
            return;
        }
        // Renderer rak tak dikenal: objek berjudul dengan
        // contents/items berisi item dikenal tetap rak,
        // bukan hilang diam-diam (section Single/EP
        // artis bisa datang dalam varian renderer baru).
        Iterator<String> git = o.keys();
        while (git.hasNext()) {
            String k = git.next();
            if (k.contains("menu") || k.contains("Menu")
                    || !k.endsWith("Renderer")) {
                continue;
            }
            JSONObject v = o.optJSONObject(k);
            if (v == null) continue;
            List<Item> items = arr(v, "contents") != null
                    ? shelfItems(v) : gridItems(v);
            if (items.isEmpty()) continue;
            String title = runsText(obj(v, "title"));
            String sub = runsText(obj(v, "subtitle"));
            if (title.isEmpty()) {
                JSONObject header = obj(v, "header");
                if (header != null) {
                    title = runsText(obj(header, "title"));
                    Iterator<String> hit = header.keys();
                    while (title.isEmpty() && hit.hasNext()) {
                        JSONObject hr = header.optJSONObject(
                                hit.next());
                        if (hr == null) continue;
                        title = runsText(obj(hr, "title"));
                        if (sub.isEmpty()) {
                            sub = runsText(obj(hr, "strapline"));
                        }
                        if (sub.isEmpty()) {
                            sub = runsText(obj(hr, "subtitle"));
                        }
                    }
                }
            }
            if (!title.isEmpty()) {
                addShelf(shelves, seen, title, sub, items,
                        "generic");
                return;
            }
        }
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            // Rak di dalam menu bukan rak utama (E3).
            if (k.contains("menu") || k.contains("Menu")) {
                continue;
            }
            walkShelves(o.opt(k), shelves, seen);
        }
    }

    private static Section addShelf(List<Section> shelves,
            Set<String> seen, String title, String subtitle,
            List<Item> items) {
        return addShelf(shelves, seen, title, subtitle, items, "");
    }

    private static Section addShelf(List<Section> shelves,
            Set<String> seen, String title, String subtitle,
            List<Item> items, String shelfKind) {
        if (items == null || items.isEmpty()) return null;
        // Dedupe hanya rak yang benar-benar sama (judul + semua
        // identitas item). Dulu judul+item pertama saja, jadi
        // rak campuran/berjudul sama yang isinya beda hilang
        // diam-diam (audit #10).
        StringBuilder key = new StringBuilder(
                joinKey(title, subtitle, shelfKind));
        for (Item i : items) {
            key.append(joinKey(i.kind, i.videoId, i.browseId,
                    i.playlistId, i.params, i.setVideoId,
                    i.title));
        }
        if (!seen.add(key.toString())) return null;
        Section sec = new Section(nz(title), nz(subtitle), items);
        sec.shelfKind = nz(shelfKind);
        sec.videoShelf = isVideoShelfTitle(sec.title)
                || isStructuralVideoShelf(sec);
        shelves.add(sec);
        return sec;
    }

    /**
     * Rak video secara struktural (bahasa konten apa pun):
     * rak kartu yang hampir semua itemnya lagu video non-ATV.
     * Rak daftar lagu teratas artis (shelfKind shelf) bukan
     * rak video walau lagunya OMV -- itu Top songs.
     */
    private static boolean isStructuralVideoShelf(Section sec) {
        if (sec == null || "shelf".equals(sec.shelfKind)
                || "playlistShelf".equals(sec.shelfKind)) {
            return false;
        }
        if (isReleaseShelf(sec)) return false;
        int songs = 0, videos = 0;
        for (Item i : sec.items) {
            if (!"song".equals(i.kind)) continue;
            songs++;
            if (isVideoSong(i)) videos++;
        }
        return songs >= 3 && videos * 4 >= songs * 3;
    }

    // ---- Beranda (home assembly, port of HOME-ASSEMBLE + fetchers) -----------

    private static final Pattern PODCAST_SHELF_RE =
            Pattern.compile("podcast|episode", Pattern.CASE_INSENSITIVE);
    private static final Pattern PODCAST_SUB_RE =
            Pattern.compile("^(podcast|episode)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern LISTEN_AGAIN_RE =
            Pattern.compile("dengarkan lagi|dengar semula|listen again|escuchar de nuevo|ouvir novamente|\uB2E4\uC2DC \uB4E3\uAE30|\u3082\u3046\u4E00\u5EA6\u805E\u304F|\u518D\u542C\u4E00\u6B21|\u092B\u093F\u0930 \u0938\u0941\u0928\u0947\u0902|\u0627\u0633\u062A\u0645\u0639 \u0645\u062C\u062F\u062F\u064B\u0627", Pattern.CASE_INSENSITIVE);
    // Cadangan judul saja; bentuk jamak server (en "Song
    // mixes", es "Mixes de canciones", pt "Mixes de
    // m\u00fasicas") ikut. Deteksi utama struktural di
    // isSongMixShelf, jadi judul bahasa lain (ko/ja/ar/zh
    // dll) tidak perlu ditebak di sini.
    private static final Pattern SONG_MIX_RE = Pattern.compile(
            "^\\s*(mix lagu|song mix(?:es)?|"
                    + "mix(?:es)? de canciones|"
                    + "mix(?:es)? de m\\u00fasicas|"
                    + "mix(?:es)? de musicas)\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LAGU_PREFIX_RE =
            Pattern.compile("^lagu\\b", Pattern.CASE_INSENSITIVE);

    /** Playlist radio benih satu item: playlistId, atau
     *  browseId VL-nya dibuka bila playlistId kosong. */
    private static String songMixSeedPlaylistId(Item i) {
        if (i == null) return "";
        String pl = nz(i.playlistId);
        if (!pl.isEmpty()) return pl;
        String b = nz(i.browseId);
        return b.startsWith("VL") && b.length() > 2
                ? b.substring(2) : b;
    }

    /** Item Mix lagu: lagu yang bisa diputar, identitas
     *  radionya persis RDAMVM + videoId-nya sendiri.
     *  Beda dari kartu mix sungguhan (kind mix/playlist,
     *  playlistId RDCLAK/RDTMAK dll) dan dari lagu di
     *  antrean/playlist (playlistId sama untuk semua
     *  item atau kosong, bukan RDAMVM+videoId sendiri). */
    private static boolean isSongMixSeedItem(Item i) {
        return i != null && "song".equals(i.kind)
                && !nz(i.videoId).isEmpty()
                && ("RDAMVM" + i.videoId)
                        .equals(songMixSeedPlaylistId(i));
    }

    /** Bentuk terlanjur terkonversi kartu mix oleh jalur
     *  lama (kind mix, identitas benih sama persis);
     *  hanya untuk normalisasi cache Beranda. */
    private static boolean isConvertedSongMixSeedItem(Item i) {
        return i != null && "mix".equals(i.kind)
                && !nz(i.videoId).isEmpty()
                && ("RDAMVM" + i.videoId)
                        .equals(songMixSeedPlaylistId(i));
    }

    /** Rak Mix lagu secara struktural, bahasa judul apa
     *  pun: mayoritas item lagu benih RDAMVM+videoId
     *  sendiri. Ini daftar lagu (4 baris di Beranda),
     *  bukan rak kartu mix dan bukan isi Radio. */
    private static boolean isStructuralSongMixShelf(Section s) {
        if (s == null || s.items == null || s.items.isEmpty()) {
            return false;
        }
        int seeds = 0;
        for (Item i : s.items) {
            if (isSongMixSeedItem(i)) seeds++;
        }
        return seeds > 0 && seeds * 2 >= s.items.size();
    }

    private static boolean isSongMixShelf(Section s) {
        return s != null && (isStructuralSongMixShelf(s)
                || SONG_MIX_RE.matcher(nz(s.title)).matches());
    }

    /** Rak Beranda lama yang item Mix lagunya sudah
     *  terlanjur jadi kartu mix: mayoritas identitas
     *  benih (kind song/mix), minimal satu terkonversi,
     *  dan bukan rak Mix Anda. Hanya dipakai saat
     *  membaca/menulis cache Beranda; rak mix sungguhan
     *  dari server tidak pernah dinilai dari sini. */
    private static boolean isConvertedSongMixShelf(Section s) {
        if (s == null || s.items == null || s.items.isEmpty()
                || YOUR_MIX_RE.matcher(nz(s.title)).find()) {
            return false;
        }
        int seeds = 0, converted = 0;
        for (Item i : s.items) {
            if (isSongMixSeedItem(i)) {
                seeds++;
            } else if (isConvertedSongMixSeedItem(i)) {
                seeds++;
                converted++;
            }
        }
        return converted > 0 && seeds * 2 >= s.items.size();
    }

    /** Salinan item benih sebagai lagu: kind song,
     *  playlistId radio dipertahankan, browseId kartu
     *  (VL+RDAMVM+videoId) hasil konversi lama dibuang
     *  supaya bentuknya lagu lagi, bukan kartu. */
    private static Item asSongMixSongItem(Item i) {
        Item c = copyItem(i);
        c.kind = "song";
        String seedPl = "RDAMVM" + nz(c.videoId);
        if (nz(c.playlistId).isEmpty()) c.playlistId = seedPl;
        if (seedPl.equals(nz(c.browseId))
                || ("VL" + seedPl).equals(nz(c.browseId))) {
            c.browseId = "";
        }
        return c;
    }

    /** Normalisasi rak Mix lagu (struktural/judul/bentuk
     *  terkonversi cache): benih jadi lagu. dropNonSongs
     *  (Beranda/cache Beranda) membuang minoritas bukan
     *  lagu tercatat, supaya rak tampil murni 4 baris;
     *  tanpa itu minoritas tetap terjangkau apa adanya.
     *  Rak lain dikembalikan apa adanya. */
    private static Section normalizeSongMixSection(
            Section s, boolean dropNonSongs,
            boolean allowConverted) {
        if (s == null || s.items == null
                || (!isSongMixShelf(s)
                    && !(allowConverted
                        && isConvertedSongMixShelf(s)))) {
            return s;
        }
        List<Item> items = new ArrayList<>();
        int dropped = 0;
        for (Item i : s.items) {
            if (i == null) { dropped++; continue; }
            if (isSongMixSeedItem(i)
                    || isConvertedSongMixSeedItem(i)) {
                items.add(asSongMixSongItem(i));
            } else if ("song".equals(i.kind)
                    && !nz(i.videoId).isEmpty()) {
                items.add(copyItem(i));
            } else if (dropNonSongs) {
                dropped++;
            } else {
                items.add(i);
            }
        }
        Section out = copySectionWithItems(s, items);
        out.droppedCount += dropped;
        return out;
    }

    public static boolean isListenAgainShelf(String title) {
        return title != null && LISTEN_AGAIN_RE.matcher(title).find();
    }

    private static String homeItemId(Item i) {
        if (!nz(i.videoId).isEmpty()) return i.videoId;
        if (!nz(i.browseId).isEmpty()) return i.browseId;
        return nz(i.title);
    }

    private static boolean isPodcastShelf(Section s) {
        // Struktural dulu (bahasa apa pun): mayoritas item
        // podcast/episode. Judul hanya sinyal tambahan.
        List<Item> items = s.items == null
                ? Collections.<Item>emptyList() : s.items;
        int podcasts = 0;
        for (Item i : items) {
            if ("podcast".equals(i.kind)
                    || "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
                            .equals(nz(i.musicVideoType))) {
                podcasts++;
            }
        }
        if (!items.isEmpty() && podcasts * 2 >= items.size()) {
            return true;
        }
        return PODCAST_SHELF_RE.matcher(nz(s.title)).find()
                && podcasts > 0;
    }

    /** Rak Jenis musik & suasana Beranda: mayoritas item
     *  tombol navigasi kind tile (struktural, bahasa apa
     *  pun). Denny: section ini dihapus dari Beranda karena
     *  sudah ada kartu Jenis musik di Eksplorasi bawah;
     *  kartu + halaman Jenis musiknya tetap ada. */
    private static boolean isMoodGenreHomeShelf(Section s) {
        if (s == null || s.items == null || s.items.isEmpty()) {
            return false;
        }
        int tiles = 0;
        for (Item i : s.items) {
            if (i != null && "tile".equals(i.kind)) tiles++;
        }
        return tiles >= 2 && tiles * 2 >= s.items.size();
    }

    private static Section cleanHomeShelf(Section s, int minItems) {
        if (s == null || nz(s.title).isEmpty() || isPodcastShelf(s)
                || isMoodGenreHomeShelf(s)) return null;
        // Audio-only Beranda: no video shelf at all (struktural
        // maupun judul id/en).
        if (s.videoShelf || Pattern.compile("video musik|music videos",
                Pattern.CASE_INSENSITIVE).matcher(s.title).find()) return null;
        Set<String> seen = new HashSet<>();
        List<Item> items = new ArrayList<>();
        int dropped = 0;
        // Struktural dulu (mayoritas lagu benih
        // RDAMVM+videoId sendiri), judul hanya cadangan:
        // "Song mixes"/judul bahasa lain tetap daftar
        // lagu 4 baris, tidak jadi kartu mix.
        boolean songMix = isSongMixShelf(s);
        boolean mixShelf = !songMix && isMixShelf(s);
        for (Item raw : s.items == null ? Collections.<Item>emptyList() : s.items) {
            Item i = mixShelf && isPlaylistCardInMixShelf(raw)
                    ? asMixItem(raw) : raw;
            if (songMix && i != null) {
                // Mix lagu is a song list, not mix cards: RD
                // playlistId is only the radio identity of
                // each playable song. Benih (termasuk bentuk
                // kartu terkonversi) dan lagu lain jadi
                // kind song supaya Beranda render 4 baris;
                // minoritas bukan lagu gugur tercatat, tidak
                // disamarkan jadi lagu dan tidak merusak
                // kemurnian rak lagu.
                if (isSongMixSeedItem(i)
                        || isConvertedSongMixSeedItem(i)) {
                    i = asSongMixSongItem(i);
                } else if ("song".equals(i.kind)
                        && !nz(i.videoId).isEmpty()) {
                    i = copyItem(i);
                } else {
                    dropped++;
                    continue;
                }
            }
            if (i == null || nz(i.title).isEmpty()) continue;
            // Rak campuran: item bukan-lagu (album/artis/
            // playlist) tetap terjangkau; hanya episode/
            // podcast dan lagu video yang disaring dari
            // Beranda, secara struktural bukan kata subtitle
            // bahasa tertentu.
            if ("podcast".equals(i.kind)
                    || "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
                            .equals(nz(i.musicVideoType))) {
                dropped++;
                continue;
            }
            if (isVideoSong(i)) { dropped++; continue; }
            String id = joinKey(i.kind, i.videoId, i.browseId,
                    i.playlistId, i.params, i.setVideoId,
                    nz(i.videoId).isEmpty()
                            && nz(i.browseId).isEmpty()
                            ? i.title : "");
            if (!seen.add(id)) continue;
            items.add(i);
        }
        if (items.size() < minItems) return null;
        Section out = copySectionWithItems(s, items);
        out.droppedCount += dropped;
        return out;
    }

    private static int supplementScore(Section s) {
        String t = nz(s.title);
        if (Pattern.compile("trending|sedang tren", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) return 10;
        if (Pattern.compile("album & single|rilis baru", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) return 20;
        if (Pattern.compile("video musik", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) return 30;
        if (Pattern.compile("tangga lagu", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) return 40;
        if (Pattern.compile("album teratas", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) return 50;
        if (Pattern.compile("artis teratas", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) return 60;
        if (Pattern.compile("^genre$", Pattern.CASE_INSENSITIVE)
                .matcher(t).find()) return 70;
        return 45;
    }

    private static class Ranked {
        final Section shelf;
        final int idx;
        Ranked(Section s, int i) { shelf = s; idx = i; }
    }

    /** groups: parallel lists of source names and their shelves. */
    private static List<Section> assembleHomeShelves(List<String> sources,
            List<List<Section>> groups, int maxShelves) {
        List<Ranked> home = new ArrayList<>();
        List<Ranked> supp = new ArrayList<>();
        for (int g = 0; g < groups.size(); g++) {
            boolean isHome = "home".equals(sources.get(g));
            List<Section> shelves = groups.get(g);
            if (shelves == null) continue;
            for (int idx = 0; idx < shelves.size(); idx++) {
                Section raw = shelves.get(idx);
                int min = isHome
                        ? (LISTEN_AGAIN_RE.matcher(nz(raw.title)).find() ? 1 : 2)
                        : 4;
                Section shelf = cleanHomeShelf(raw, min);
                if (shelf != null) (isHome ? home : supp).add(new Ranked(shelf, idx));
            }
        }
        Collections.sort(home, new Comparator<Ranked>() {
            @Override public int compare(Ranked a, Ranked b) {
                int da = LISTEN_AGAIN_RE.matcher(a.shelf.title).find() ? 0 : 1;
                int db = LISTEN_AGAIN_RE.matcher(b.shelf.title).find() ? 0 : 1;
                return da != db ? da - db : a.idx - b.idx;
            }
        });
        Collections.sort(supp, new Comparator<Ranked>() {
            @Override public int compare(Ranked a, Ranked b) {
                int d = supplementScore(a.shelf) - supplementScore(b.shelf);
                return d != 0 ? d : a.idx - b.idx;
            }
        });
        List<Section> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        List<Set<String>> idSets = new ArrayList<>();
        List<Ranked> ordered = new ArrayList<>(home);
        ordered.addAll(supp);
        for (Ranked r : ordered) {
            if (out.size() >= maxShelves) break;
            Section shelf = r.shelf;
            String key = lower(trimWs(shelf.title)) + "|"
                    + homeItemId(shelf.items.get(0));
            if (keys.contains(key)) continue;
            Set<String> ids = new HashSet<>();
            for (Item i : shelf.items) ids.add(homeItemId(i));
            boolean nearDuplicate = false;
            for (Set<String> prev : idSets) {
                int overlap = 0;
                for (String id : ids) if (prev.contains(id)) overlap++;
                int minSize = Math.min(ids.size(), prev.size());
                if (overlap >= 4 && minSize > 0
                        && (double) overlap / minSize >= 0.8) {
                    nearDuplicate = true;
                    break;
                }
            }
            if (nearDuplicate) continue;
            keys.add(key);
            idSets.add(ids);
            out.add(shelf);
        }
        return out;
    }

    /** Satu sumber Beranda + statusnya. */
    private static class HomeSource {
        List<Section> sections = new ArrayList<>();
        boolean failed = false, incomplete = false;
        int pages = 0;
        boolean authExpired = false;
        String errorKind = "";
    }

    private static HomeSource fetchHomeFeedResult() {
        return fetchHomeFeedResult(null);
    }

    private static HomeSource fetchHomeFeedResult(
            Consumer<List<Section>> progress) {
        HomeSource out = new HomeSource();
        RootResult first = browseResult("FEmusic_home", null);
        if (first.failed) {
            out.failed = true;
            out.incomplete = true;
            out.authExpired = first.authExpired;
            out.errorKind = first.errorKind;
            return out;
        }
        JSONObject root = first.root;
        List<Section> shelves = parseShelves(root);
        if (progress != null && !shelves.isEmpty()) {
            try { progress.accept(copySections(shelves)); }
            catch (Throwable ignored) {}
        }
        boolean tokenRemains = false;
        for (int page = 0; page < 3 && shelves.size() < 16 && root != null; page++) {
            String cont = homeContinuationToken(root);
            tokenRemains = !cont.isEmpty();
            if (cont.isEmpty()) break;
            JSONObject p = payload("continuation", cont);
            JSONObject rc = obj(root, "responseContext");
            String vd = rc == null ? "" : str(rc, "visitorData");
            if (!vd.isEmpty()) {
                try { p.put("__visitorData", vd); } catch (Exception ignored) {}
            }
            InnerTube.YtmResult more =
                    InnerTube.postYtmResult("browse", p);
            if (!more.ok) {
                // Continuation gagal: feed akun sebagian,
                // bukan lengkap (audit #5).
                out.incomplete = true;
                out.authExpired = more.authExpired;
                out.errorKind = nz(more.errorKind);
                break;
            }
            root = more.json;
            List<Section> moreShelves = parseShelves(root);
            if (moreShelves.isEmpty()) {
                out.incomplete = true;
                break;
            }
            shelves.addAll(moreShelves);
            if (progress != null) {
                try {
                    progress.accept(copySections(shelves));
                } catch (Throwable ignored) {}
            }
            tokenRemains = !homeContinuationToken(root).isEmpty();
            if (Thread.currentThread().isInterrupted()) {
                out.incomplete = true;
                if (out.errorKind.isEmpty()) {
                    out.errorKind = "timeout";
                }
                break;
            }
        }
        // Cap halaman/rak tercapai padahal token masih ada:
        // hasil terpotong dinyatakan incomplete (H3), tidak
        // mengganti cache persisten sebagai lengkap.
        if (tokenRemains && !out.incomplete) {
            out.incomplete = true;
            if (out.errorKind.isEmpty()) {
                out.errorKind = "continuation";
            }
        }
        out.sections = shelves;
        if (shelves.isEmpty()) {
            out.failed = true;
            out.incomplete = true;
            if (out.errorKind.isEmpty()) out.errorKind = "empty";
        }
        return out;
    }

    /** Beranda untuk Radio: ikuti continuation (seperti
     *  Beranda 3 halaman lanjutan) sampai rak Mix Anda
     *  berisi minimal 2 kartu playlist terbaca, lalu
     *  berhenti -- rak itu bisa ada di halaman lanjutan,
     *  dan halaman pertama saja menyisakan Mix Anda
     *  satu kartu dari gabungan perpustakaan. */
    private static HomeSource fetchRadioHome() {
        HomeSource out = new HomeSource();
        RootResult first = browseResult("FEmusic_home", null);
        if (first.failed) {
            out.failed = true;
            out.incomplete = true;
            out.authExpired = first.authExpired;
            out.errorKind = first.errorKind;
            return out;
        }
        JSONObject root = first.root;
        List<Section> shelves = parseShelves(root);
        out.pages = 1;
        for (int page = 0; page < 3
                && yourMixCardCount(shelves) < 2
                && root != null; page++) {
            String cont = homeContinuationToken(root);
            if (cont.isEmpty()) break;
            JSONObject payload = payload("continuation", cont);
            JSONObject rc = obj(root, "responseContext");
            String vd = rc == null ? "" : str(rc, "visitorData");
            if (!vd.isEmpty()) {
                try {
                    payload.put("__visitorData", vd);
                } catch (Exception ignored) {}
            }
            InnerTube.YtmResult more =
                    InnerTube.postYtmResult("browse", payload);
            if (!more.ok) {
                out.incomplete = true;
                out.authExpired = more.authExpired;
                out.errorKind = nz(more.errorKind);
                break;
            }
            root = more.json;
            List<Section> moreShelves = parseShelves(root);
            if (moreShelves.isEmpty()) {
                out.incomplete = true;
                break;
            }
            shelves.addAll(moreShelves);
            out.pages++;
        }
        if (yourMixCardCount(shelves) < 2
                && root != null
                && !homeContinuationToken(root).isEmpty()) {
            out.incomplete = true;
            if (out.errorKind.isEmpty()) {
                out.errorKind = "continuation";
            }
        }
        out.sections = shelves;
        if (shelves.isEmpty()) {
            out.failed = true;
            out.incomplete = true;
            if (out.errorKind.isEmpty()) out.errorKind = "empty";
        }
        return out;
    }

    /** Token continuation Beranda kedua format (E14):
     *  continuations lama + continuationItemRenderer baru,
     *  dilingkup sectionListRenderer. */
    private static String homeContinuationToken(JSONObject root) {
        if (root == null) return "";
        for (JSONObject list : findAll(root,
                "sectionListRenderer")) {
            String t = lastContinuationItemToken(list);
            if (!t.isEmpty()) return t;
            JSONArray conts = arr(list, "continuations");
            JSONObject firstCont = conts == null
                    || conts.length() == 0 ? null
                    : conts.optJSONObject(0);
            JSONObject next = firstCont == null ? null
                    : obj(firstCont, "nextContinuationData");
            if (next != null) {
                t = str(next, "continuation");
                if (!t.isEmpty()) return t;
            }
        }
        return "";
    }

    private static List<Section> fetchHomeFeed() {
        return fetchHomeFeedResult().sections;
    }

    private static HomeSource fetchBrowseShelvesResult(String browseId) {
        HomeSource out = new HomeSource();
        RootResult r = browseResult(browseId, null);
        if (r.failed) {
            out.failed = true;
            out.incomplete = true;
            out.authExpired = r.authExpired;
            out.errorKind = r.errorKind;
            return out;
        }
        out.sections = parseShelves(r.root);
        if (out.sections.isEmpty()) {
            out.failed = true;
            out.incomplete = true;
            out.errorKind = "empty";
        }
        return out;
    }

    private static List<Section> fetchBrowseShelves(String browseId) {
        return fetchBrowseShelvesResult(browseId).sections;
    }

    private static HomeSource fetchMoodShelvesResult() {
        HomeSource out = new HomeSource();
        List<Mood> moods = moodsRaw();
        if (moods.isEmpty()) {
            out.failed = true;
            out.incomplete = true;
            out.errorKind = InnerTube.isSessionExpired()
                    ? "auth" : "empty";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        // Pilihan bernama hanya bila judul mood memang cocok
        // (hl=id/en). Bahasa konten lain: rotasi harian
        // deterministik atas daftar mood server apa adanya,
        // tanpa mengandalkan kata Indonesia (audit #12).
        Pattern[] prefs = {
                Pattern.compile("santai|chill|relax", Pattern.CASE_INSENSITIVE),
                Pattern.compile("fokus|focus", Pattern.CASE_INSENSITIVE),
                Pattern.compile("semangat|workout|energy", Pattern.CASE_INSENSITIVE),
                Pattern.compile("merasa senang|feel good|happy", Pattern.CASE_INSENSITIVE),
                Pattern.compile("romantis|romance|love", Pattern.CASE_INSENSITIVE),
                Pattern.compile("olah ?raga|workout", Pattern.CASE_INSENSITIVE),
                Pattern.compile("sedih|sad", Pattern.CASE_INSENSITIVE),
                Pattern.compile("pesta|parti|party", Pattern.CASE_INSENSITIVE),
                Pattern.compile("tidur|sleep", Pattern.CASE_INSENSITIVE),
                Pattern.compile("bepergian|travel|commute", Pattern.CASE_INSENSITIVE)};
        List<Mood> picks = new ArrayList<>();
        for (Pattern re : prefs) {
            for (Mood m : moods) {
                if (re.matcher(m.title).find()) {
                    if (!picks.contains(m)) picks.add(m);
                    break;
                }
            }
        }
        if (picks.size() < 3) picks = new ArrayList<>(moods);
        // Rotasi tengah malam LOKAL, bukan 07.00 WIB (F28).
        java.util.Calendar cal = java.util.Calendar.getInstance();
        long localDay = (System.currentTimeMillis()
                + cal.getTimeZone().getOffset(
                        System.currentTimeMillis())) / 86400000L;
        int start = (int) (Math.floorMod(localDay, picks.size()));
        List<Mood> chosen = new ArrayList<>();
        for (int i = 0; i < 3 && i < picks.size(); i++) {
            Mood m = picks.get((start + i) % picks.size());
            if (!chosen.contains(m)) chosen.add(m);
        }
        List<Callable<HomeSource>> tasks = new ArrayList<>();
        for (final Mood mood : chosen) {
            tasks.add(new Callable<HomeSource>() {
                @Override public HomeSource call() {
                    HomeSource one = new HomeSource();
                    RootResult r = browseResult(
                            mood.browseId, mood.params);
                    if (r.failed) {
                        one.failed = true;
                        one.incomplete = true;
                        one.authExpired = r.authExpired;
                        one.errorKind = r.errorKind;
                        return one;
                    }
                    List<Section> shelves = parseShelves(r.root);
                    one.sections = shelves.size() > 2
                            ? new ArrayList<>(shelves.subList(0, 2))
                            : shelves;
                    if (one.sections.isEmpty()) {
                        one.failed = true;
                        one.incomplete = true;
                        one.errorKind = "empty";
                    }
                    return one;
                }
            });
        }
        int okCount = 0;
        for (HomeSource part : parallel(tasks, 10000)) {
            if (part == null) {
                out.incomplete = true;
                if (out.errorKind.isEmpty()) out.errorKind = "timeout";
                continue;
            }
            if (part.failed || part.incomplete) {
                out.incomplete = true;
                out.authExpired |= part.authExpired;
                if (out.errorKind.isEmpty()) {
                    out.errorKind = part.errorKind;
                }
            } else {
                okCount++;
            }
            out.sections.addAll(part.sections);
        }
        if (out.sections.isEmpty()) out.failed = true;
        return out;
    }

    private static List<Section> fetchMoodShelves() {
        return fetchMoodShelvesResult().sections;
    }

    private static final String[] HOME_SOURCE_NAMES = {
            "home", "explore", "charts", "new", "mood"};

    private static List<Callable<HomeSource>> homeSourceTasks() {
        return homeSourceTasks(null);
    }

    private static List<Callable<HomeSource>> homeSourceTasks(
            Consumer<List<Section>> homeProgress) {
        List<Callable<HomeSource>> tasks = new ArrayList<>();
        tasks.add(new Callable<HomeSource>() {
            @Override public HomeSource call() {
                return fetchHomeFeedResult(homeProgress);
            }
        });
        tasks.add(new Callable<HomeSource>() {
            @Override public HomeSource call() {
                return fetchBrowseShelvesResult("FEmusic_explore");
            }
        });
        tasks.add(new Callable<HomeSource>() {
            @Override public HomeSource call() {
                return fetchBrowseShelvesResult("FEmusic_charts");
            }
        });
        tasks.add(new Callable<HomeSource>() {
            @Override public HomeSource call() {
                return fetchBrowseShelvesResult(
                        "FEmusic_new_releases");
            }
        });
        tasks.add(new Callable<HomeSource>() {
            @Override public HomeSource call() {
                return fetchMoodShelvesResult();
            }
        });
        return tasks;
    }

    private static SectionsResult assembleHomeResult(
            List<HomeSource> sources) {
        List<List<Section>> groups = new ArrayList<>();
        List<String> failedSources = new ArrayList<>();
        boolean incomplete = false, authExpired = false;
        String errorKind = "";
        for (int i = 0; i < HOME_SOURCE_NAMES.length; i++) {
            HomeSource src = sources != null && i < sources.size()
                    ? sources.get(i) : null;
            if (src == null) {
                groups.add(new ArrayList<>());
                failedSources.add(HOME_SOURCE_NAMES[i]);
                incomplete = true;
                if (errorKind.isEmpty()) errorKind = "timeout";
                continue;
            }
            groups.add(src.sections);
            if (src.failed || src.incomplete) {
                failedSources.add(HOME_SOURCE_NAMES[i]);
                incomplete = true;
                authExpired |= src.authExpired;
                if (errorKind.isEmpty()) errorKind = src.errorKind;
            }
        }
        // Feed akun adalah isi utama: tanpa dia Beranda tidak
        // lengkap walau suplemen tampil, dan tidak boleh
        // mengganti cache persisten (audit #5).
        boolean homeFailed = failedSources.contains("home");
        List<Section> shelves = assembleHome(groups);
        boolean failed = shelves.isEmpty();
        return sectionsResult(shelves,
                incomplete || homeFailed, failed, authExpired,
                errorKind, failedSources);
    }

    private static List<Section> assembleHome(
            List<List<Section>> groups) {
        List<String> sources = new ArrayList<>();
        Collections.addAll(sources,
                "home", "explore", "charts", "new", "mood");
        List<Section> shelves = assembleHomeShelves(sources, groups, 18);
        // Dengarkan lagi: account-name subtitle + "Lagu \u2022 Artis"
        // captions, as approved in renderHome.
        for (Section s : shelves) {
            if (!LISTEN_AGAIN_RE.matcher(s.title).find()) continue;
            if (nz(s.subtitle).isEmpty()) s.subtitle = accountName();
            for (Item i : s.items) {
                if ("song".equals(i.kind) && !nz(i.artist).isEmpty()
                        && !LAGU_PREFIX_RE.matcher(nz(i.subtitle)).find()) {
                    i.subtitle = "Lagu \u2022 " + i.artist;
                }
            }
        }
        return shelves;
    }

    public static List<Section> homeSections() {
        return homeSectionsResult().sections;
    }

    /** Beranda + status: incomplete bila ada sumber gagal/
     *  timeout, failed bila tidak ada yang tampil. Hasil
     *  incomplete tidak boleh disimpan ke cache persisten. */
    public static SectionsResult homeSectionsResult() {
        try {
            return assembleHomeResult(parallel(homeSourceTasks(),
                    new long[]{20000, 12000, 12000, 12000, 14000}));
        } catch (Throwable t) {
            return sectionsResult(new ArrayList<>(), true, true,
                    InnerTube.isSessionExpired(), "network", null);
        }
    }

    public static void homeSectionsProgressive(
            BiConsumer<List<Section>, Boolean> cb) {
        homeSectionsProgressiveResult((result, done) -> {
            if (cb != null) cb.accept(result.sections, done);
        });
    }

    /**
     * Beranda progresif (muat pertama tanpa cache): tampilkan
     * begitu feed akun + suplemen yang sudah tiba cukup.
     * Callback awal selalu incomplete=true; callback akhir
     * jujur soal sumber yang gagal/timeout.
     */
    public static void homeSectionsProgressiveResult(
            BiConsumer<SectionsResult, Boolean> cb) {
        final List<HomeSource> groups =
                new ArrayList<>(Collections.<HomeSource>nCopies(5, null));
        List<Callable<HomeSource>> tasks = homeSourceTasks(
                shelves -> {
                    if (cb == null) return;
                    synchronized (groups) {
                        HomeSource partial = new HomeSource();
                        partial.sections = shelves;
                        partial.incomplete = true;
                        groups.set(0, partial);
                        SectionsResult early =
                                assembleHomeResult(groups);
                        early.incomplete = true;
                        for (Section sec : early.sections) {
                            sec.incomplete = true;
                        }
                        if (!early.sections.isEmpty()) {
                            try { cb.accept(early, false); }
                            catch (Throwable ignored) {}
                        }
                    }
                });
        long[] budgets = {20000, 12000, 12000, 12000, 14000};
        // Paint pertama begitu sumber MANA PUN tiba (dulu
        // menunggu feed akun sampai 20 dtk walau suplemen
        // sudah datang: spinner kelamaan padahal isi ada).
        // Tiap kedatangan berikutnya ikut ditampilkan;
        // hasil akhir tetap menunggu semua sumber/anggaran
        // masing-masing, jadi kelengkapan tidak dikurangi.
        class HomePart {
            final int index;
            final HomeSource source;
            HomePart(int i, HomeSource s) {
                index = i; source = s;
            }
        }
        CompletionService<HomePart> homeDone =
                new ExecutorCompletionService<>(PARALLEL_POOL);
        List<Future<HomePart>> futures = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            final int index = i;
            final Callable<HomeSource> task = tasks.get(i);
            futures.add(homeDone.submit(() ->
                    new HomePart(index, task.call())));
        }
        long start = System.currentTimeMillis();
        boolean[] settled = new boolean[tasks.size()];
        int remaining = tasks.size();
        try {
            while (remaining > 0) {
                long now = System.currentTimeMillis();
                long wait = Long.MAX_VALUE;
                for (int i = 0; i < tasks.size(); i++) {
                    if (settled[i]) continue;
                    long remain = start + budgets[i] - now;
                    if (remain <= 0) {
                        settled[i] = true;
                        remaining--;
                        futures.get(i).cancel(true);
                    } else {
                        wait = Math.min(wait, remain);
                    }
                }
                if (remaining <= 0) break;
                Future<HomePart> f;
                try {
                    f = homeDone.poll(Math.max(wait, 1),
                            TimeUnit.MILLISECONDS);
                } catch (Throwable t) {
                    break;
                }
                if (f == null) continue;
                HomePart part = null;
                try { part = f.get(); }
                catch (Throwable ignored) {}
                if (part == null || settled[part.index]) {
                    continue;
                }
                settled[part.index] = true;
                remaining--;
                synchronized (groups) {
                groups.set(part.index, part.source);
                if (remaining > 0 && cb != null) {
                    SectionsResult early =
                            assembleHomeResult(groups);
                    early.incomplete = true;
                    for (Section sec : early.sections) {
                        sec.incomplete = true;
                    }
                    if (!early.sections.isEmpty()) {
                        try { cb.accept(early, false); }
                        catch (Throwable ignored) {}
                    }
                }
                }
            }
        } catch (Throwable ignored) {}
        SectionsResult done;
        try { done = assembleHomeResult(groups); }
        catch (Throwable t) {
            done = sectionsResult(new ArrayList<>(), true, true,
                    false, "network", null);
        }
        if (cb != null) {
            try { cb.accept(done, true); } catch (Throwable ignored) {}
        }
    }

    // ---- Beranda persistent cache (instant cold start, no loading) --------
    //
    // Denny: opening the app must show everything at once, not a
    // loading state. MainActivity renders cachedHomeSections(ctx)
    // immediately, refreshes via homeSections() in the background,
    // then saveHomeCache(ctx, fresh) so the next cold start is
    // current. Envelope in NativeData (KEY_HOME_CACHE):
    //   {"v":2,"savedAt":<millis>,"sections":[
    //     {"title":..,"subtitle":..,"items":[{<all Item fields>}]}]}
    // Empty Item fields are omitted (deserialize restores the ""
    // defaults), so the round-trip is lossless for every field.
    // Caps sit just above what homeSections() can produce (18
    // sections, 20 items each) so a normal Beranda is never
    // truncated, while a corrupt/hostile value stays bounded.

    // v5: cache lama bisa menyimpan Mix lagu bahasa
    // lain sebagai kartu kind mix; versi lama dibuang,
    // bukan ditampilkan, dan rak Mix lagu dinormalisasi
    // jadi lagu saat dibaca/ditulis di bawah.
    private static final int HOME_CACHE_VERSION = 5;
    private static final int HOME_CACHE_MAX_SECTIONS = 24;
    private static final int HOME_CACHE_MAX_ITEMS = 64;
    private static final int HOME_CACHE_MAX_CHARS = 512 * 1024;
    private static final int HOME_CACHE_MAX_FIELD = 2048;
    // moreParams adalah alamat halaman Selengkapnya; tokennya
    // bisa jauh lebih panjang dari field biasa dan tidak boleh
    // dipotong/dibuang oleh batas 2048 di atas.
    private static final int HOME_CACHE_MAX_MORE_PARAMS = 128 * 1024;

    /**
     * Last saved Beranda sections, ready to render on cold start.
     * Never null, never throws: absent/corrupt/oversized/wrong-version
     * cache returns an empty list (and a corrupt value is cleared so
     * it is not re-parsed every launch). Cheap local read + parse;
     * safe to call before the network refresh.
     */
    /** Sidik akun untuk cache persisten: hash, bukan nama/
     *  cookie mentah. Cache akun lama tidak pernah tampil
     *  sesudah logout/ganti akun (P15). */
    private static String homeAccountFingerprint() {
        try {
            byte[] digest = java.security.MessageDigest
                    .getInstance("SHA-256").digest(
                            accountKey().getBytes(
                                    java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 12 && i < digest.length; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(accountKey().hashCode());
        }
    }

    public static List<Section> cachedHomeSections(Context ctx) {
        List<Section> out = new ArrayList<>();
        if (ctx == null) return out;
        try {
            String raw = NativeData.homeCacheJson(ctx);
            if (raw == null || raw.trim().isEmpty()) return out;
            if (raw.length() > HOME_CACHE_MAX_CHARS) {
                NativeData.setHomeCacheJson(ctx, null);
                return out;
            }
            JSONObject root = new JSONObject(raw);
            long savedAt = root.optLong("savedAt", 0);
            if (savedAt <= 0
                    || System.currentTimeMillis() - savedAt
                            > 7L * 24 * 3600 * 1000
                    || savedAt > System.currentTimeMillis()
                            + 3600_000L) {
                // Cache terlalu tua/masa depan tidak dipakai (A8).
                NativeData.setHomeCacheJson(ctx, null);
                return out;
            }
            if (root.optInt("v", -1) != HOME_CACHE_VERSION
                    || !homeAccountFingerprint().equals(
                            root.optString("acct"))
                    || !ContentLocale.hl().equals(
                            root.optString("hl"))
                    || !ContentLocale.gl().equals(
                            root.optString("gl"))) {
                // Cache akun/bahasa/wilayah lama tidak dipakai.
                NativeData.setHomeCacheJson(ctx, null);
                return out;
            }
            JSONArray sections = root.optJSONArray("sections");
            if (sections == null) {
                NativeData.setHomeCacheJson(ctx, null);
                return out;
            }
            int n = Math.min(sections.length(), HOME_CACHE_MAX_SECTIONS);
            for (int i = 0; i < n; i++) {
                JSONObject so = sections.optJSONObject(i);
                if (so == null) continue;
                String title = cacheField(str(so, "title"));
                if (title.isEmpty()) continue;
                JSONArray items = so.optJSONArray("items");
                if (items == null) continue;
                List<Item> list = new ArrayList<>();
                int m = Math.min(items.length(), HOME_CACHE_MAX_ITEMS);
                for (int j = 0; j < m; j++) {
                    JSONObject io = items.optJSONObject(j);
                    if (io == null) continue;
                    Item item = itemFromCacheJson(io);
                    if (!item.title.isEmpty()) list.add(item);
                }
                if (!list.isEmpty()) {
                    Section sec = new Section(title,
                            cacheField(str(so, "subtitle")), list);
                    sec.moreBrowseId = cacheField(
                            str(so, "moreBrowseId"));
                    sec.moreParams = cacheMoreParams(
                            str(so, "moreParams"));
                    sec.videoShelf = so.optBoolean("videoShelf");
                    sec.shelfKind = cacheField(str(so, "shelfKind"));
                    sec.droppedCount = Math.max(0,
                            so.optInt("droppedCount", 0));
                    // Cache versi lama tidak menghidupkan lagi
                    // section Jenis musik & suasana di Beranda.
                    // Mix lagu yang terlanjur tersimpan sebagai
                    // kartu mix dinormalisasi jadi lagu murni
                    // (4 baris), minoritas bukan lagu gugur.
                    sec = normalizeSongMixSection(
                            sec, true, true);
                    if (!sec.items.isEmpty()
                            && !isMoodGenreHomeShelf(sec)) {
                        out.add(sec);
                    }
                }
            }
            return out;
        } catch (Throwable t) {
            // Corrupt JSON etc.: drop it, render from network instead.
            try { NativeData.setHomeCacheJson(ctx, null); }
            catch (Throwable ignored) {}
            return new ArrayList<>();
        }
    }

    /**
     * Persist Beranda sections for the next cold start. No-op on
     * null/empty input — a failed refresh must never wipe the good
     * cache already on disk. Sections/items beyond the caps are
     * dropped from the end, and trailing sections are shed until the
     * JSON fits HOME_CACHE_MAX_CHARS. Never throws. Writes with
     * commit(), so call off the main thread (e.g. right after
     * homeSections() on the same background thread).
     */
    public static void saveHomeCache(Context ctx, List<Section> sections) {
        if (ctx == null || sections == null || sections.isEmpty()) return;
        // Hasil sebagian/gagal tidak mengganti cache baik
        // yang sudah ada (audit #5).
        for (Section s : sections) {
            if (s != null && (s.incomplete || s.failed
                    || s.authExpired)) return;
        }
        try {
            JSONArray arr = new JSONArray();
            for (Section rawSection : sections) {
                if (arr.length() >= HOME_CACHE_MAX_SECTIONS) break;
                // Jangan pernah menulis Mix lagu sebagai
                // kartu mix ke cache v5, dari jalur mana pun
                // section ini datang.
                Section s = normalizeSongMixSection(
                        rawSection, true, true);
                if (s == null || nz(s.title).trim().isEmpty()
                        || s.items == null || s.items.isEmpty()) continue;
                JSONArray items = new JSONArray();
                for (Item item : s.items) {
                    if (items.length() >= HOME_CACHE_MAX_ITEMS) break;
                    if (item == null || nz(item.title).trim().isEmpty()) {
                        continue;
                    }
                    items.put(itemToCacheJson(item));
                }
                if (items.length() == 0) continue;
                JSONObject so = new JSONObject();
                so.put("title", cacheField(s.title));
                putCacheField(so, "subtitle", s.subtitle);
                putCacheField(so, "moreBrowseId", s.moreBrowseId);
                putCacheMoreParams(so, s.moreParams);
                if (s.videoShelf) so.put("videoShelf", true);
                putCacheField(so, "shelfKind", s.shelfKind);
                if (s.droppedCount > 0) {
                    so.put("droppedCount", s.droppedCount);
                }
                so.put("items", items);
                arr.put(so);
            }
            if (arr.length() == 0) return;
            JSONObject root = new JSONObject();
            root.put("v", HOME_CACHE_VERSION);
            root.put("acct", homeAccountFingerprint());
            root.put("hl", ContentLocale.hl());
            root.put("gl", ContentLocale.gl());
            root.put("savedAt", System.currentTimeMillis());
            root.put("sections", arr);
            String raw = root.toString();
            // Shed trailing sections until it fits; keep at least one.
            while (raw.length() > HOME_CACHE_MAX_CHARS
                    && arr.length() > 1) {
                arr.remove(arr.length() - 1);
                raw = root.toString();
            }
            if (raw.length() > HOME_CACHE_MAX_CHARS) return;
            NativeData.setHomeCacheJson(ctx, raw);
        } catch (Throwable ignored) {}
    }

    /** All Item fields; empty strings / 0 duration omitted losslessly. */
    private static JSONObject itemToCacheJson(Item in) throws Exception {
        // Cache lama/baru tidak menulis ulang artis/album
        // yang sebenarnya jumlah pemutaran.
        Item i = sanitize(copyItem(in));
        JSONObject o = new JSONObject();
        putCacheField(o, "kind", i.kind);
        putCacheField(o, "videoId", i.videoId);
        o.put("title", cacheText(i.title));
        putCacheField(o, "artist", i.artist);
        putCacheField(o, "artistId", i.artistId);
        putCacheField(o, "album", i.album);
        putCacheField(o, "albumId", i.albumId);
        putCacheField(o, "thumbnail", i.thumbnail);
        putCacheField(o, "browseId", i.browseId);
        putCacheField(o, "playlistId", i.playlistId);
        putCacheField(o, "subtitle", i.subtitle);
        putCacheField(o, "query", i.query);
        if (!nz(i.params).isEmpty()
                && i.params.length() <= HOME_CACHE_MAX_MORE_PARAMS) {
            o.put("params", i.params);
        }
        putCacheField(o, "pageType", i.pageType);
        putCacheField(o, "setVideoId", i.setVideoId);
        putCacheField(o, "rank", i.rank);
        putCacheField(o, "trend", i.trend);
        if (i.ownedKnown) o.put("owned", i.owned);
        if (i.durationSec > 0) o.put("durationSec", i.durationSec);
        putCacheField(o, "musicVideoType", i.musicVideoType);
        putCacheField(o, "tileKey", i.tileKey);
        putCacheField(o, "displayArtist", i.displayArtist);
        if (i.explicit) o.put("explicit", true);
        if (i.playbackPositionSec > 0) {
            o.put("playbackPositionSec", i.playbackPositionSec);
        }
        return o;
    }

    private static Item itemFromCacheJson(JSONObject o) {
        Item i = new Item();
        i.kind = cacheField(str(o, "kind"));
        if (i.kind.isEmpty()) i.kind = "song";
        i.videoId = cacheField(str(o, "videoId"));
        i.title = cacheText(str(o, "title"));
        i.artist = cacheField(str(o, "artist"));
        i.artistId = cacheField(str(o, "artistId"));
        i.album = cacheField(str(o, "album"));
        i.albumId = cacheField(str(o, "albumId"));
        i.thumbnail = cacheField(str(o, "thumbnail"));
        i.browseId = cacheField(str(o, "browseId"));
        i.playlistId = cacheField(str(o, "playlistId"));
        i.subtitle = cacheField(str(o, "subtitle"));
        i.query = cacheField(str(o, "query"));
        i.params = cacheMoreParams(str(o, "params"));
        i.pageType = cacheField(str(o, "pageType"));
        i.setVideoId = cacheField(str(o, "setVideoId"));
        i.rank = cacheField(str(o, "rank"));
        i.trend = cacheField(str(o, "trend"));
        if (o.has("owned")) {
            i.ownedKnown = true;
            i.owned = o.optBoolean("owned");
        }
        int dur = o.optInt("durationSec", 0);
        i.durationSec = dur < 0 ? 0 : Math.min(dur, 86400);
        i.musicVideoType = cacheField(str(o, "musicVideoType"));
        i.tileKey = cacheField(str(o, "tileKey"));
        i.displayArtist = cacheField(str(o, "displayArtist"));
        i.explicit = o.optBoolean("explicit");
        i.playbackPositionSec = Math.max(0,
                o.optInt("playbackPositionSec", 0));
        return sanitize(i);
    }

    private static void putCacheField(JSONObject o, String key, String v)
            throws Exception {
        String s = cacheField(v);
        if (!s.isEmpty()) o.put(key, s);
    }

    private static void putCacheMoreParams(JSONObject o, String v)
            throws Exception {
        String s = nz(v);
        if (!s.isEmpty()
                && s.length() <= HOME_CACHE_MAX_MORE_PARAMS) {
            o.put("moreParams", s);
        }
    }

    private static String cacheMoreParams(String s) {
        String v = nz(s);
        return v.length() > HOME_CACHE_MAX_MORE_PARAMS ? "" : v;
    }

    /** Teks tampilan kepanjangan dipotong, bukan dikosongkan
     *  sampai item hilang (A8). ID tetap ketat di cacheField. */
    private static String cacheText(String s) {
        String v = nz(s);
        return v.length() > HOME_CACHE_MAX_FIELD
                ? v.substring(0, HOME_CACHE_MAX_FIELD) : v;
    }

    /** Never null; an over-long field is corrupt, so it reads as "". */
    private static String cacheField(String s) {
        String v = nz(s);
        return v.length() > HOME_CACHE_MAX_FIELD ? "" : v;
    }

    // ---- Jelajahi moods (fetchMoods + moodCover) ------------------------------

    private static volatile List<Mood> moodCache = null;
    private static volatile long moodCacheAt = 0;
    private static final java.util.concurrent.atomic.AtomicBoolean
            moodRefreshing =
            new java.util.concurrent.atomic.AtomicBoolean();
    private static final Map<String, String> moodCoverCache =
            new ConcurrentHashMap<>();
    private static volatile boolean moodCoversLoaded = false;

    private static Mood moodButton(JSONObject b) {
        if (b == null) return null;
        JSONObject ep = null;
        JSONObject click = obj(b, "clickCommand");
        if (click != null) ep = obj(click, "browseEndpoint");
        if (ep == null) {
            JSONObject nav = obj(b, "navigationEndpoint");
            if (nav != null) ep = obj(nav, "browseEndpoint");
        }
        Mood m = new Mood();
        m.title = runsText(obj(b, "buttonText"));
        m.browseId = ep == null ? "" : str(ep, "browseId");
        m.params = ep == null ? "" : str(ep, "params");
        JSONObject solid = obj(b, "solid");
        long stripe = solid == null ? 0 : solid.optLong("leftStripeColor", 0);
        if (stripe != 0) {
            m.color = (int) (stripe & 0xFFFFFFFFL);
            if ((m.color >>> 24) == 0) m.color |= 0xFF000000;
        } else {
            m.color = 0xFF8C8CA0; // JS fallback base [140,140,160]
        }
        return m.title.isEmpty() || m.browseId.isEmpty() ? null : m;
    }

    /** Mood list without covers (cached for the session, like JS moodList). */
    private static List<Mood> moodsRaw() {
        // TTL 30 menit (A14: dulu seumur proses tanpa TTL).
        List<Mood> cached = moodCache;
        if (cached != null && !cached.isEmpty()
                && System.currentTimeMillis() - moodCacheAt
                        < 30 * 60 * 1000L) {
            return cached;
        }
        if (cached != null && !cached.isEmpty()) {
            // Basi tetap tampil seketika; segarkan di latar
            // satu kali, jangan tahan spinner/lock HTTP.
            if (moodRefreshing.compareAndSet(false, true)) {
                try {
                    PARALLEL_POOL.submit(() -> {
                        try {
                            List<Mood> fresh = fetchMoods();
                            if (!fresh.isEmpty()) {
                                moodCache = fresh;
                                moodCacheAt =
                                        System.currentTimeMillis();
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            moodRefreshing.set(false);
                        }
                    });
                } catch (Throwable t) {
                    moodRefreshing.set(false);
                }
            }
            return cached;
        }
        synchronized (Api.class) {
            cached = moodCache;
            if (cached != null && !cached.isEmpty()
                    && System.currentTimeMillis() - moodCacheAt
                            < 30 * 60 * 1000L) {
                return cached;
            }
            List<Mood> moods = fetchMoods();
            if (!moods.isEmpty()) {
                moodCache = moods;
                moodCacheAt = System.currentTimeMillis();
            } else if (cached != null && !cached.isEmpty()) {
                return cached; // gagal segar: sajikan lama
            }
            return moods;
        }
    }

    private static MoodListResult lastMoodFetch = null;

    private static List<Mood> fetchMoods() {
        RootResult page = browseResult(
                "FEmusic_moods_and_genres", null);
        MoodListResult status = new MoodListResult();
        lastMoodFetch = status;
        JSONObject root = page.root;
        List<Mood> out = new ArrayList<>();
        if (page.failed) {
            status.incomplete = true;
            status.failed = true;
            status.authExpired = page.authExpired;
            status.errorKind = page.errorKind;
            return out;
        }
        List<String> gridTitles = new ArrayList<>();
        List<List<Mood>> gridButtons = new ArrayList<>();
        for (JSONObject g : findAll(root, "gridRenderer")) {
            JSONObject header = obj(g, "header");
            JSONObject gh = header == null ? null : obj(header, "gridHeaderRenderer");
            String title = gh == null ? "" : runsText(obj(gh, "title"));
            List<Mood> buttons = new ArrayList<>();
            JSONArray items = arr(g, "items");
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    Mood m = moodButton(it == null ? null
                            : obj(it, "musicNavigationButtonRenderer"));
                    if (m != null) buttons.add(m);
                }
            }
            if (!title.isEmpty() && !buttons.isEmpty()) {
                gridTitles.add(title);
                gridButtons.add(buttons);
            }
        }
        // Drop shortcut sections whose buttons reappear later, and "For you".
        List<Mood> moods = new ArrayList<>();
        for (int i = 0; i < gridTitles.size(); i++) {
            Set<String> later = new HashSet<>();
            for (int j = i + 1; j < gridButtons.size(); j++) {
                for (Mood b : gridButtons.get(j)) later.add(b.browseId + "|" + b.params);
            }
            // Pintasan hanya bila SEMUA tombolnya muncul lagi
            // di section berikut (E11/A14: satu tombol sama
            // tidak membuang section utuh).
            boolean allLater = !gridButtons.get(i).isEmpty();
            for (Mood b : gridButtons.get(i)) {
                if (!later.contains(b.browseId + "|" + b.params)) {
                    allLater = false;
                    break;
                }
            }
            if (!allLater) {
                moods.addAll(gridButtons.get(i));
            }
        }
        if (moods.isEmpty()) {
            for (JSONObject b : findAll(root, "musicNavigationButtonRenderer")) {
                Mood m = moodButton(b);
                if (m != null) moods.add(m);
            }
        }
        Set<String> seen = new HashSet<>();
        for (Mood m : moods) {
            if (seen.add(m.browseId + "|" + m.params)) out.add(m);
        }
        if (out.isEmpty()) {
            status.incomplete = true;
            status.failed = true;
            status.errorKind = "empty";
        }
        status.moods = out;
        return out;
    }

    private static void loadMoodCovers() {
        if (moodCoversLoaded) return;
        try {
            Context ctx = InnerTube.appContext;
            if (ctx == null) return; // coba lagi nanti
            JSONObject saved = new JSONObject(
                    NativeData.getRaw(ctx, "music-mood-covers", "{}"));
            Iterator<String> it = saved.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = str(saved, k);
                if (!v.isEmpty() && moodCoverCache.size() < 512) {
                    moodCoverCache.put(k, v);
                }
            }
            // Loaded hanya sesudah berhasil dibaca (mega Api#6):
            // gagal pertama tidak lagi membuat save menimpa
            // peta persisten dengan peta nyaris kosong.
            moodCoversLoaded = true;
        } catch (Throwable ignored) {}
    }

    private static void saveMoodCovers() {
        if (!moodCoversLoaded) return;
        try {
            Context ctx = InnerTube.appContext;
            if (ctx == null) return;
            JSONObject o = new JSONObject();
            for (Map.Entry<String, String> e : moodCoverCache.entrySet()) {
                o.put(e.getKey(), e.getValue());
            }
            NativeData.setRaw(ctx, "music-mood-covers", o.toString());
        } catch (Throwable ignored) {}
    }

    /**
     * Mood/genre tiles for Jelajahi: title, params, browseId, stripe
     * color (ARGB), and a cover thumbnail (first shelf artwork of the
     * mood page, cached in memory + NativeData like JS moodCoverCache).
     */
    /** Mood Jelajahi + status gagal/kosong untuk coba lagi. */
    public static MoodListResult moodsResult() {
        MoodListResult out = new MoodListResult();
        out.moods = moods();
        if (out.moods.isEmpty()) {
            MoodListResult last = lastMoodFetch;
            out.incomplete = true;
            out.failed = true;
            out.authExpired = last != null && last.authExpired;
            out.errorKind = last == null
                    || nz(last.errorKind).isEmpty()
                    ? "empty" : last.errorKind;
        }
        return out;
    }

    public static List<Mood> moods() {
        try {
            List<Mood> raw = moodsRaw();
            loadMoodCovers();
            // Denny (2026-12-28): tile Jelajahi jangan menunggu
            // cover. Dulu fungsi ini menembak halaman tiap mood
            // yang cover-nya belum ada (belasan browse, tenggat
            // 20 dtk) sebelum tile pertama tampil, padahal UI
            // sudah memuat cover lazy per tile (maks 3 bersamaan,
            // sekalian mengisi cache rak mood). Sekarang hanya
            // cover yang sudah tersimpan yang ditempel; sisanya
            // menyusul di tile-nya masing-masing.
            List<Mood> out = new ArrayList<>();
            for (Mood m : raw) {
                Mood copy = copyMood(m);
                String cover = moodCoverCache.get(
                        m.browseId + "|" + m.params);
                if (cover != null && !cover.isEmpty()) {
                    copy.thumbnail = cover;
                }
                out.add(copy);
            }
            return out;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    /** Simpan cover mood yang ditemukan UI (lazy per tile). */
    public static void rememberMoodCover(Mood mood, String url) {
        if (mood == null || url == null || url.isEmpty()) return;
        loadMoodCovers();
        String key = mood.browseId + "|" + mood.params;
        if (!url.equals(moodCoverCache.get(key))) {
            moodCoverCache.put(key, url);
            saveMoodCovers();
        }
    }

    /** Pull-to-refresh Jelajahi: daftar mood dimuat ulang. */
    public static void invalidateMoods() {
        moodCache = null;
        moodCacheAt = 0;
        invalidatePageCache("moodSections");
    }

    /** Shelves of any browse page (mood category, explore, ...). */
    /** Cache rak hanya untuk hasil lengkap berisi; hasil
     *  sebagian/gagal/kosong tidak pernah jadi final. */
    private static boolean sectionsCacheable(SectionsResult v) {
        if (v == null || v.incomplete || v.failed
                || v.sections == null || v.sections.isEmpty()) {
            return false;
        }
        for (Section s : v.sections) {
            if (s != null && (s.incomplete || s.failed)) {
                return false;
            }
        }
        return true;
    }

    private static SectionsResult cachedSections(
            String key, java.util.function.Supplier<SectionsResult> load) {
        SectionsResult out = cachedPage(key, 5 * 60 * 1000L,
                load::get, Api::copySectionsResult,
                Api::sectionsCacheable);
        return out == null ? sectionsResult(new ArrayList<>(),
                true, true, false, "network", null) : out;
    }

    public static List<Section> browseShelves(String browseId,
                                              String params) {
        return browseShelvesResult(browseId, params).sections;
    }

    public static SectionsResult browseShelvesResult(
            String browseId, String params) {
        return cachedSections(
                "browse|" + nz(browseId) + "|" + nz(params),
                () -> browseShelvesUncached(browseId, params));
    }

    private static SectionsResult browseShelvesUncached(
            String browseId, String params) {
        RootResult r = browseResult(browseId, params);
        if (r.failed) {
            return sectionsResult(new ArrayList<>(), true, true,
                    r.authExpired, r.errorKind, null);
        }
        List<Section> shelves = audioOnlyShelves(parseShelves(r.root));
        return sectionsResult(shelves, shelves.isEmpty(),
                shelves.isEmpty(), false,
                shelves.isEmpty() ? "empty" : "", null);
    }

    public static List<MoodSection> moodSections() {
        return moodSectionsResult().sections;
    }

    public static MoodSectionsResult moodSectionsResult() {
        MoodSectionsResult out = cachedPage("moodSections",
                5 * 60 * 1000L,
                Api::moodSectionsUncached,
                in -> {
                    MoodSectionsResult c = new MoodSectionsResult();
                    if (in == null) {
                        c.incomplete = true;
                        c.failed = true;
                        c.errorKind = "network";
                        return c;
                    }
                    c.sections = copyMoodSections(in.sections);
                    c.incomplete = in.incomplete;
                    c.failed = in.failed;
                    c.authExpired = in.authExpired;
                    c.errorKind = nz(in.errorKind);
                    return c;
                },
                v -> v != null && !v.incomplete && !v.failed
                        && v.sections != null
                        && !v.sections.isEmpty());
        if (out == null) {
            out = new MoodSectionsResult();
            out.incomplete = true;
            out.failed = true;
            out.errorKind = "network";
        }
        return out;
    }

    private static MoodSectionsResult moodSectionsUncached() {
        MoodSectionsResult out = new MoodSectionsResult();
        RootResult r = browseResult("FEmusic_moods_and_genres", null);
        if (r.failed) {
            out.incomplete = true;
            out.failed = true;
            out.authExpired = r.authExpired;
            out.errorKind = r.errorKind;
            return out;
        }
        // Urutan dokumen dipertahankan; judul section server
        // apa adanya dalam bahasa konten (tidak ditebak).
        for (JSONObject g : findAll(r.root, "gridRenderer")) {
            JSONObject header = obj(g, "header");
            JSONObject gh = header == null ? null
                    : obj(header, "gridHeaderRenderer");
            String title = gh == null ? ""
                    : runsText(obj(gh, "title"));
            MoodSection sec = new MoodSection();
            sec.title = nz(title);
            JSONArray items = arr(g, "items");
            Set<String> seen = new HashSet<>();
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    Mood m = moodButton(it == null ? null : obj(it,
                            "musicNavigationButtonRenderer"));
                    if (m != null && seen.add(
                            m.browseId + "|" + m.params)) {
                        sec.buttons.add(m);
                    }
                }
            }
            if (!sec.buttons.isEmpty()) out.sections.add(sec);
        }
        if (out.sections.isEmpty()) {
            out.incomplete = true;
            out.failed = true;
            out.errorKind = "empty";
        }
        return out;
    }

    public static List<Section> categoryShelves(String browseId,
                                                String params) {
        return categoryShelvesResult(browseId, params).sections;
    }

    public static SectionsResult categoryShelvesResult(
            String browseId, String params) {
        return cachedSections(
                "category|" + nz(browseId) + "|" + nz(params),
                () -> categoryShelvesUncached(browseId, params));
    }

    private static SectionsResult categoryShelvesUncached(
            String browseId, String params) {
        RootResult r = browseResult(browseId, params);
        if (r.failed) {
            return sectionsResult(new ArrayList<>(), true, true,
                    r.authExpired, r.errorKind, null);
        }
        List<Section> out = audioOnlyShelves(
                parseShelvesOrdered(r.root));
        return sectionsResult(out, out.isEmpty(), out.isEmpty(),
                false, out.isEmpty() ? "empty" : "", null);
    }

    public static List<Section> chartsSections() {
        return chartsSectionsResult().sections;
    }

    /**
     * Tangga lagu mengikuti bahasa + wilayah konten pilihan
     * (hl/gl postYtm dan formData negara = gl), bukan selalu
     * Indonesia. Metadata rak (more/video/dropped) utuh;
     * rak video tetap tampil, klik ditukar versi audio.
     */
    public static SectionsResult chartsSectionsResult() {
        return cachedSections("charts",
                Api::chartsSectionsUncached);
    }

    private static SectionsResult chartsSectionsUncached() {
        RootResult r = browseCountryResult("FEmusic_charts",
                ContentLocale.gl());
        if (r.failed) {
            return sectionsResult(new ArrayList<>(), true, true,
                    r.authExpired, r.errorKind, null);
        }
        List<Section> out = new ArrayList<>();
        for (Section s : parseShelvesOrdered(r.root)) {
            if (s.items.isEmpty()) continue;
            List<Item> items = s.videoShelf
                    ? new ArrayList<>(s.items)
                    : audioOnlyItems(s.items);
            if (items.isEmpty()) continue;
            Section ns = copySectionWithItems(s, items);
            ns.droppedCount += s.items.size() - items.size();
            out.add(ns);
        }
        return sectionsResult(out, out.isEmpty(), out.isEmpty(),
                false, out.isEmpty() ? "empty" : "", null);
    }

    public static List<Section> newReleasesSections() {
        return newReleasesSectionsResult().sections;
    }

    public static SectionsResult newReleasesSectionsResult() {
        return cachedSections("newReleases",
                Api::newReleasesSectionsUncached);
    }

    private static SectionsResult newReleasesSectionsUncached() {
        RootResult r = browseResult("FEmusic_new_releases", null);
        if (r.failed) {
            return sectionsResult(new ArrayList<>(), true, true,
                    r.authExpired, r.errorKind, null);
        }
        List<Section> out = audioOnlyShelves(
                parseShelvesOrdered(r.root));
        return sectionsResult(out, out.isEmpty(), out.isEmpty(),
                false, out.isEmpty() ? "empty" : "", null);
    }

    // ---- grid continuation bersama (Selengkapnya + Perpus) ------
    // Denny (2026-12-28): halaman Lihat Semua terasa terbatas.
    // Akarnya dua: grid Selengkapnya hanya dibaca satu respons,
    // dan perpustakaan (Album dll.) hanya halaman pertama --
    // token continuation grid tidak pernah diikuti. Helper ini
    // dipakai keduanya: ikuti token sampai habis (batas aman),
    // dedupe urutan server, dan laporkan incomplete bila ada
    // halaman yang gagal/kosong/berulang/tidak menambah item
    // padahal server masih memberi token, atau batas tercapai.

    private interface GridPageParser {
        List<Item> parse(JSONObject root, boolean continuation);
    }

    /** Kunci dedupe grid: browseId dulu supaya album berbeda
     *  yang berbagi videoId lagu utama tidak runtuh jadi satu,
     *  lalu videoId, terakhir judul+artis. */
    private static String gridItemKey(Item i) {
        if (i == null) return "";
        // E12: identitas penuh -- browseId sama params beda,
        // dua lagu berbagi browseId album, dan varian
        // diakritik/NBSP tidak lagi runtuh/salah dedupe.
        if (!nz(i.videoId).isEmpty()
                || !nz(i.browseId).isEmpty()) {
            return joinKey(i.kind, i.videoId, i.browseId,
                    i.playlistId, i.params, i.setVideoId);
        }
        return "t:" + joinKey(normName(i.title),
                normName(i.artist));
    }

    private static int addGridItems(List<Item> candidates,
                                    List<Item> out,
                                    Set<String> seen) {
        int added = 0;
        if (candidates == null) return 0;
        for (Item i : candidates) {
            if (i == null || nz(i.title).isEmpty()) continue;
            if (!seen.add(gridItemKey(i))) continue;
            out.add(i);
            added++;
        }
        return added;
    }

    /** Item dari array renderer (contents/items/continuationItems)
     *  dengan parser yang sama seperti rak/grid biasa. */
    private static List<Item> rendererArrayItems(JSONArray arrItems) {
        List<Item> items = new ArrayList<>();
        if (arrItems == null) return items;
        for (int i = 0; i < arrItems.length(); i++) {
            JSONObject c = arrItems.optJSONObject(i);
            if (c == null) continue;
            JSONObject list = obj(c, "musicResponsiveListItemRenderer");
            JSONObject two = obj(c, "musicTwoRowItemRenderer");
            JSONObject multi = obj(c, "musicMultiRowListItemRenderer");
            JSONObject navBtn = obj(c,
                    "musicNavigationButtonRenderer");
            Item item = null;
            if (list != null) item = parseListItem(list);
            else if (two != null) item = parseTwoRow(two);
            else if (multi != null) item = parseMultiRow(multi);
            else if (navBtn != null) {
                item = parseNavigationButton(navBtn);
            }
            if (item != null && !item.title.isEmpty()) items.add(item);
        }
        return items;
    }

    /**
     * Item halaman continuation grid. Format baru:
     * appendContinuationItemsAction.continuationItems; format
     * lama: gridContinuation.items (atau .contents). Bila salah
     * satu wadah itu ada, hanya isinya yang dipakai (kosong =
     * kosong, pemanggil berhenti) supaya fallback tidak
     * mengulang halaman sebelumnya. Tanpa wadah itu, fallback
     * rak biasa dari respons.
     */
    private static List<Item> gridContinuationItems(JSONObject root) {
        List<Item> out = new ArrayList<>();
        if (root == null) return out;
        List<JSONObject> appends = findAll(root,
                "appendContinuationItemsAction");
        for (JSONObject a : appends) {
            out.addAll(rendererArrayItems(
                    arr(a, "continuationItems")));
        }
        if (!out.isEmpty()) return out;
        // Wadah append kosong tidak memblokir format lain
        // yang berisi (E13).
        List<JSONObject> grids = findAll(root, "gridContinuation");
        for (JSONObject g : grids) {
            JSONArray items = arr(g, "items");
            if (items == null) items = arr(g, "contents");
            out.addAll(rendererArrayItems(items));
        }
        if (!out.isEmpty() || !appends.isEmpty()
                || !grids.isEmpty()) {
            return out;
        }
        for (Section s : parseShelvesOrdered(root)) {
            out.addAll(s.items);
        }
        return out;
    }

    /** Token continuation di dalam lingkup renderer tertentu:
     *  continuationItemRenderer terakhir dulu, lalu
     *  continuations[].nextContinuationData pertama. */
    private static String gridTokenInScopes(JSONObject root,
                                            String... keys) {
        for (String key : keys) {
            for (JSONObject scope : findAll(root, key)) {
                String t = lastContinuationItemToken(scope);
                if (!t.isEmpty()) return t;
            }
        }
        for (String key : keys) {
            for (JSONObject scope : findAll(root, key)) {
                String t = firstNextContinuationToken(scope);
                if (!t.isEmpty()) return t;
            }
        }
        return "";
    }

    /**
     * Token halaman berikut grid. Halaman pertama: token di
     * dalam gridRenderer (format baru continuationItemRenderer
     * di akhir items, format lama continuations). Halaman
     * continuation: token di append/gridContinuation. Terakhir
     * pencarian menyeluruh sebagai fallback format tak dikenal.
     */
    private static String gridContinuationToken(JSONObject root,
                                                boolean continuation) {
        if (root == null) return "";
        String t = continuation
                ? gridTokenInScopes(root,
                        "appendContinuationItemsAction",
                        "gridContinuation")
                : gridTokenInScopes(root, "gridRenderer");
        if (!t.isEmpty()) return t;
        // Token rak lain tidak diikuti (E14): fallback global
        // hanya bila lingkup yang benar tidak ada sama sekali.
        boolean scopeExists = continuation
                ? !findAll(root, "appendContinuationItemsAction")
                        .isEmpty()
                    || !findAll(root, "gridContinuation").isEmpty()
                : !findAll(root, "gridRenderer").isEmpty();
        if (scopeExists) return "";
        t = lastContinuationItemToken(root);
        if (!t.isEmpty()) return t;
        return firstNextContinuationToken(root);
    }

    /**
     * Ikuti continuation grid dari respons pertama sampai
     * habis. maxContinuationPages adalah batas aman halaman
     * tambahan. firstPage (boleh null) dipanggil sekali dengan
     * item halaman pertama yang sudah didedupe, supaya rak
     * depan Perpus bisa tampil sebelum halaman berikut selesai.
     * emptyIsFailure: grid Selengkapnya yang kosong berarti
     * gagal dimuat; perpustakaan kosong bisa memang kosong.
     */
    private static GridResult loadGridContinuation(
            JSONObject firstRoot, int maxContinuationPages,
            boolean emptyIsFailure, GridPageParser parser,
            Consumer<List<Item>> firstPage) {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (firstRoot == null) {
            GridResult g = new GridResult(out, true);
            g.failed = true;
            g.authExpired = InnerTube.isSessionExpired();
            g.errorKind = g.authExpired ? "auth" : "network";
            return g;
        }
        addGridItems(parser.parse(firstRoot, false), out, seen);
        if (firstPage != null) {
            try { firstPage.accept(copyItems(out)); }
            catch (Throwable ignored) {}
        }
        String token = gridContinuationToken(firstRoot, false);
        String visitorData = responseVisitorData(firstRoot);
        Set<String> usedTokens = new HashSet<>();
        boolean incomplete = false;
        int page = 0;
        while (!token.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) {
                incomplete = true;
                break;
            }
            if (page >= maxContinuationPages
                    || !usedTokens.add(token)) {
                incomplete = true;
                break;
            }
            page++;
            JSONObject more;
            boolean authExpired = false;
            String errorKind = "";
            try {
                JSONObject p = payload("continuation", token);
                if (!visitorData.isEmpty()) {
                    p.put("__visitorData", visitorData);
                }
                RootResult r = browsePostRetry(p);
                more = r.failed ? null : r.root;
                authExpired = r.authExpired;
                errorKind = nz(r.errorKind);
            } catch (Throwable t) {
                more = null;
                errorKind = "network";
            }
            if (more == null) {
                incomplete = true;
                GridResult g = new GridResult(out, true);
                g.failed = out.isEmpty();
                g.authExpired = authExpired;
                g.errorKind = errorKind.isEmpty()
                        ? "network" : errorKind;
                return g;
            }
            int added = addGridItems(
                    parser.parse(more, true), out, seen);
            if (added > 0 && firstPage != null) {
                try { firstPage.accept(copyItems(out)); }
                catch (Throwable ignored) {}
            }
            String nextToken = gridContinuationToken(more, true);
            String vd = responseVisitorData(more);
            if (!vd.isEmpty()) visitorData = vd;
            if (nextToken.equals(token)) {
                incomplete = true;
                break;
            }
            // Halaman sama/duplikat dengan token baru (H7):
            // ikuti token berikutnya (usedTokens+cap menjaga
            // loop), jangan berhenti mengklaim lengkap dan
            // jangan mengulang entri yang sama.
            token = nextToken;
        }
        GridResult g = new GridResult(out, incomplete);
        if (emptyIsFailure && out.isEmpty()) {
            g.incomplete = true;
            g.failed = true;
            g.errorKind = "empty";
        }
        return g;
    }

    /** Halaman Selengkapnya (grid semua kartu) + statusnya.
     *  Hanya hasil lengkap yang di-cache; hasil sebagian
     *  dikembalikan apa adanya dengan incomplete=true supaya
     *  UI menampilkan kegagalan + coba lagi, bukan diam-diam
     *  menganggap kartu awal sudah semuanya. */
    public static GridResult browseGridResult(String browseId,
                                              String params) {
        return browseGridProgressive(browseId, params, null);
    }

    public static GridResult browseGridProgressive(
            String browseId, String params,
            Consumer<List<Item>> progress) {
        GridResult out = cachedPage(
                "grid|" + nz(browseId) + "|" + nz(params),
                5 * 60 * 1000L,
                () -> browseGridResultUncached(browseId, params,
                        progress),
                Api::copyGridResult,
                v -> v != null && !v.incomplete && !v.failed
                        && v.items != null && !v.items.isEmpty());
        if (out == null) {
            out = new GridResult(new ArrayList<>(), true);
            out.failed = true;
            out.errorKind = "network";
        }
        return out;
    }

    private static GridResult browseGridResultUncached(
            String browseId, String params,
            Consumer<List<Item>> progress) {
        try {
            return loadGridContinuation(
                    browseRoot(browseId, params), 40, true,
                    (root, continuation) -> {
                        if (continuation) {
                            return gridContinuationItems(root);
                        }
                        // Grid pertama tidak meratakan semua
                        // rak lain (E20).
                        List<JSONObject> grids = findAll(root,
                                "gridRenderer");
                        List<Item> items = new ArrayList<>();
                        if (!grids.isEmpty()) {
                            for (JSONObject g : grids) {
                                items.addAll(gridItems(g));
                            }
                            return items;
                        }
                        for (Section s : parseShelvesOrdered(root)) {
                            items.addAll(s.items);
                        }
                        return items;
                    }, progress);
        } catch (Throwable t) {
            return new GridResult(new ArrayList<>(), true);
        }
    }

    /**
     * Versi audio resmi lagu video (rak Video musik):
     * tukar ke ATV, tidak pernah memutar versi video.
     * Null bila tidak ada versi audio.
     */
    public static Item audioVersion(Item itemIn) {
        try {
            if (itemIn == null) return null;
            Item item = sanitize(copyItem(itemIn));
            // Salinan, bukan referensi sama (mega Api#9);
            // setVideoId/identitas instance dipertahankan.
            if (!isVideoSong(item)) {
                return item;
            }
            InnerTube.Song audio = InnerTube.searchAudioVersion(
                    item.title, item.artist, item.album,
                    item.videoId, item.durationSec,
                    item.artistId, item.albumId, 12000L);
            if (audio == null || nz(audio.videoId).isEmpty()) return null;
            Item out = copyItem(item);
            out.kind = "song";
            out.videoId = audio.videoId;
            if (nz(out.artist).isEmpty()) {
                out.artist = InnerTube.cleanArtistText(
                        nz(audio.artist), nz(audio.artistId));
                out.artistId = nz(audio.artistId);
                out.displayArtist = InnerTube
                        .cleanDisplayArtistText(
                                nz(audio.displayArtist),
                                out.artistId);
            }
            if (nz(out.album).isEmpty()) {
                out.album = InnerTube.cleanAlbumText(
                        nz(audio.album), nz(audio.albumId));
                out.albumId = nz(audio.albumId);
            }
            if (nz(out.thumbnail).isEmpty()) {
                out.thumbnail = nz(audio.thumbnail);
            }
            if (audio.durationSec > 0) {
                out.durationSec = audio.durationSec;
            }
            out.musicVideoType = "MUSIC_VIDEO_TYPE_ATV";
            out.audioSwapPending = false;
            return sanitize(out);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * v1.8.2 (Denny: halaman podcast kosong, layanan belum
     * ditambah): discovery podcast YouTube Music
     * FEmusic_podcasts, terbukti probe anonim 17 rak
     * (Acara populer/Episode populer/kategori), tanpa login.
     * Tanpa audioOnly/cleanHome yang dulu membuang podcast.
     */
    public static List<Section> podcastSections() {
        return podcastSectionsResult().sections;
    }

    /**
     * Discovery podcast + statusnya. moreBrowseId/moreParams/
     * videoShelf/shelfKind tiap rak dipertahankan persis
     * (P5), item campuran tidak dibuang, dan kegagalan
     * dibedakan dari kosong serta tidak di-cache final.
     */
    public static SectionsResult podcastSectionsResult() {
        return cachedSections("podcast",
                Api::podcastSectionsUncached);
    }

    private static SectionsResult podcastSectionsUncached() {
        RootResult r = browseResult("FEmusic_podcasts", null);
        if (r.failed) {
            return sectionsResult(new ArrayList<>(), true, true,
                    r.authExpired, r.errorKind, null);
        }
        List<Section> out = new ArrayList<>();
        for (Section sh : parseShelves(r.root)) {
            List<Item> items = new ArrayList<>();
            int dropped = 0;
            for (Item i : sh.items) {
                if (!isVideoSong(i)) items.add(i);
                else dropped++;
            }
            if (!items.isEmpty()) {
                Section ns = copySectionWithItems(sh, items);
                ns.droppedCount += dropped;
                out.add(ns);
            }
        }
        return sectionsResult(out, out.isEmpty(), out.isEmpty(),
                false, out.isEmpty() ? "empty" : "", null);
    }

    // ---- Perpustakaan (LIB_SECTIONS + fetchLibraryItems) ----------------------

    private static class LibSection {
        final String id, browseId, kind;
        LibSection(String id, String browseId, String kind) {
            this.id = id; this.browseId = browseId; this.kind = kind;
        }
    }

    private static LibSection libSection(String key) {
        if (key == null) return null;
        switch (key) {
            case "playlist":
                return new LibSection("playlist", "FEmusic_liked_playlists", "playlist");
            case "album":
                return new LibSection("album", "FEmusic_liked_albums", "album");
            case "artist":
            case "artis":
                return new LibSection("artis",
                        "FEmusic_library_corpus_track_artists", "artist");
            case "podcast":
                return new LibSection("podcast",
                        "FEmusic_library_non_music_audio_list", "podcast");
            case "subscribe":
                return new LibSection("subscribe",
                        "FEmusic_library_corpus_artists", "artist");
            default:
                return null;
        }
    }

    private static final Pattern ADD_PODCAST_RE = Pattern.compile(
            "^(tambah|add|a\u00f1adir|adicionar|ajouter|"
                    + "hinzuf\u00fcgen) podcast$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /**
     * Library items for key playlist|album|artist|podcast|subscribe
     * ("artis" also accepted, the JS id). Empty when signed out.
     */
    public static List<Item> libraryItems(String key) {
        return libraryResult(key, null).items;
    }

    /** Satu muatan perpustakaan yang sedang berjalan: pemanggil
     *  berikutnya bergabung (join) ke muatan yang sama dan
     *  ikut menerima halaman pertama begitu tiba, bukan
     *  menembak jaringan dobel. */
    private static class LibraryLoad {
        final CountDownLatch done = new CountDownLatch(1);
        final List<Consumer<List<Item>>> firstCallbacks =
                new ArrayList<>();
        List<Item> firstItems = null;
        GridResult result = null;
    }

    private static final Map<String, LibraryLoad> LIBRARY_LOADS =
            new ConcurrentHashMap<>();

    /**
     * Perpustakaan lengkap + statusnya. Halaman pertama
     * dikirim ke firstPage (boleh null) segera setelah tiba
     * supaya rak depan Perpus tampil cepat; halaman
     * continuation dilengkapi di belakang dan hasil akhir
     * dikembalikan di sini (halaman Lihat Semua menunggu/
     * bergabung ke hasil ini). Hanya hasil lengkap yang
     * di-cache sebagai final; hasil sebagian tidak.
     */
    public static GridResult libraryResult(
            String key, Consumer<List<Item>> firstPage) {
        String fullKey = pageKey("library|" + nz(key));
        GridResult hit = pageCacheGet(fullKey, Api::copyGridResult);
        if (hit != null) return hit;
        final LibraryLoad load;
        boolean owner;
        List<Item> firstNow = null;
        synchronized (LIBRARY_LOADS) {
            LibraryLoad existing = LIBRARY_LOADS.get(fullKey);
            if (existing == null) {
                load = new LibraryLoad();
                LIBRARY_LOADS.put(fullKey, load);
                owner = true;
            } else {
                load = existing;
                owner = false;
            }
            if (firstPage != null) {
                if (load.firstItems != null) {
                    firstNow = copyItems(load.firstItems);
                } else {
                    load.firstCallbacks.add(firstPage);
                }
            }
        }
        if (firstNow != null && firstPage != null) {
            try { firstPage.accept(firstNow); }
            catch (Throwable ignored) {}
        }
        if (!owner) {
            try {
                load.done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new GridResult(new ArrayList<>(), true);
            }
            return load.result == null
                    ? new GridResult(new ArrayList<>(), true)
                    : copyGridResult(load.result);
        }
        GridResult result;
        try {
            result = libraryResultUncached(key, items -> {
                List<Consumer<List<Item>>> callbacks;
                synchronized (LIBRARY_LOADS) {
                    load.firstItems = copyItems(items);
                    callbacks = new ArrayList<>(
                            load.firstCallbacks);
                    load.firstCallbacks.clear();
                }
                for (Consumer<List<Item>> cb : callbacks) {
                    try { cb.accept(copyItems(items)); }
                    catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            result = new GridResult(new ArrayList<>(), true);
        }
        if (result == null) {
            result = new GridResult(new ArrayList<>(), true);
        }
        try {
            if (!result.incomplete && !result.failed
                    && result.items != null) {
                // Kosong sah ikut di-cache singkat (A8), bukan
                // request besar diulang tiap kunjungan.
                pageCachePut(fullKey, result,
                        result.items.isEmpty() ? 60 * 1000L
                                : 3 * 60 * 1000L,
                        Api::copyGridResult);
            }
        } catch (Throwable ignored) {
        } finally {
            // Penunggu tidak pernah menggantung (mega11).
            synchronized (LIBRARY_LOADS) {
                load.result = copyGridResult(result);
                LIBRARY_LOADS.remove(fullKey, load);
            }
            load.done.countDown();
        }
        return copyGridResult(result);
    }

    private static GridResult libraryResultUncached(
            String key, Consumer<List<Item>> firstPage) {
        LibSection sec = libSection(key);
        if (sec == null || !loggedIn()) {
            // Belum masuk: memang kosong, bukan kegagalan.
            return new GridResult(new ArrayList<>(), false);
        }
        try {
            return loadGridContinuation(
                    browseRoot(sec.browseId, null), 40, false,
                    (root, continuation) ->
                            libraryPageItems(sec, root, continuation),
                    firstPage);
        } catch (Throwable t) {
            return new GridResult(new ArrayList<>(), true);
        }
    }

    /**
     * Item satu halaman perpustakaan, sudah disaring dan
     * kind-nya dibetulkan. Halaman pertama: rak + semua
     * renderer list/two-row/multi-row seperti dulu (dedupe
     * di helper bersama). Halaman continuation: wadah
     * append/gridContinuation; tanpa wadah itu, cara yang
     * sama seperti halaman pertama.
     */
    private static List<Item> libraryPageItems(LibSection sec,
                                               JSONObject root,
                                               boolean continuation) {
        List<Item> candidates = new ArrayList<>();
        if (root == null) return candidates;
        if (continuation
                && (!findAll(root, "appendContinuationItemsAction")
                        .isEmpty()
                    || !findAll(root, "gridContinuation")
                        .isEmpty())) {
            candidates.addAll(gridContinuationItems(root));
        } else {
            for (Section s : parseShelves(root)) {
                candidates.addAll(s.items);
            }
            for (JSONObject r : findAll(root,
                    "musicResponsiveListItemRenderer")) {
                candidates.add(parseListItem(r));
            }
            for (JSONObject r : findAll(root,
                    "musicTwoRowItemRenderer")) {
                candidates.add(parseTwoRow(r));
            }
            for (JSONObject r : findAll(root,
                    "musicMultiRowListItemRenderer")) {
                candidates.add(parseMultiRow(r));
            }
        }
        List<Item> items = new ArrayList<>();
        Set<String> seenCand = new HashSet<>();
        for (Item i : candidates) {
            if (i == null || nz(i.title).isEmpty()) continue;
            // Kandidat dobel rak+renderer tidak dobel (E20).
            if (!seenCand.add(gridItemKey(i))) continue;
            // Kartu mix perpustakaan berbentuk lagu benih
            // bukan lagu video lepas: ubah jadi kartu
            // playlist/mix sebelum saringan video, kalau
            // tidak mix pribadi hilang sebelum digabung
            // ke Mix Anda Radio.
            if ("playlist".equals(sec.id)
                    && "song".equals(i.kind)
                    && isPlaylistCardInMixShelf(i)) {
                i.kind = isMixItem(i) ? "mix" : "playlist";
            }
            if (isVideoSong(i)) continue;
            if (ADD_PODCAST_RE.matcher(i.title.trim()).matches()) {
                continue;
            }
            if ("artis".equals(sec.id)
                    || nz(i.browseId).startsWith("UC")) {
                // v1.7.1 (Denny): subscribe items are artists
                // (UC channel id); forcing playlist made their
                // page keep the Video section.
                i.kind = "artist";
            } else if ("subscribe".equals(sec.id)
                    && !"song".equals(i.kind)) {
                i.kind = "playlist"; // square cards, as approved
            } else if (!"song".equals(i.kind)
                    || nz(i.videoId).isEmpty()) {
                i.kind = sec.kind;
            }
            if (nz(i.playlistId).isEmpty()
                    && nz(i.browseId).startsWith("VL")) {
                i.playlistId = i.browseId.substring(2);
            }
            items.add(sanitize(i));
        }
        return items;
    }

    // ---- Radio (resolveRadioTiles + fetchRadioShelves + fillMixArtwork) -------

    private static class RadioTileDef {
        final String label;
        final Pattern match;      // matched against library playlist titles
        final String browseId;    // or a fixed browse page verified to have content
        RadioTileDef(String label, String matchRe, String browseId) {
            this.label = label;
            this.match = matchRe == null ? null
                    : Pattern.compile(matchRe, Pattern.CASE_INSENSITIVE);
            this.browseId = browseId;
        }
    }

    // Order/labels exactly as RADIO_TILES; gradients live in the UI
    // (Item has no color field).
    private static final RadioTileDef[] RADIO_TILES = {
            new RadioTileDef("Mix Favorit Saya", "mix favorit|supermix", null),
            new RadioTileDef("Kompilasi Musik yang Disukai", "kompilasi", null),
            new RadioTileDef("Rilis Baru", null, "FEmusic_new_releases"),
            new RadioTileDef("Replay Mix", "replay", null),
            new RadioTileDef("Arsipkan Video Musik yang Disukai", "arsip", null),
            new RadioTileDef("Musik yang Disukai", null, "VLLM"),
    };

    private static Item tileItem(String title, String browseId, String thumbnail,
                                 String subtitle) {
        Item i = new Item();
        i.kind = "tile";
        i.title = nz(title);
        i.browseId = nz(browseId);
        i.thumbnail = nz(thumbnail);
        i.subtitle = nz(subtitle);
        if (i.browseId.startsWith("VL")) i.playlistId = i.browseId.substring(2);
        return sanitize(i);
    }

    /**
     * v1.6.7 (Denny contoh disetujui): Radio atas 6 kartu
     * sama besar -- Rilis Baru, Musik yang lagi naik, Top
     * Indonesia, K-Pop Hits, Santai, Workout. Isinya dicari
     * segar saat kartu diklik (query trending/harian, bukan
     * cache lama), jadi update tiap hari dan tidak kosong:
     * klik mencari lagu query itu, fallback label lalu
     * "lagu populer" (lihat TabsExploreRadio).
     */
    // tileKey, judul id, sub id, query id, judul en, sub en, query en.
    // Bahasa konten id memakai persis yang disetujui Denny;
    // bahasa lain memakai query internasional + wilayah
    // konten (hl/gl permintaan pencarian), bukan kata
    // Indonesia/"Top Indonesia" (audit #12). UI melabeli
    // tile dari tileKey dalam bahasa aplikasi.
    private static final String[][] RADIO_DAILY = {
            {"new", "Rilis Baru", "Lagu baru tiap hari",
                    "rilis baru lagu terbaru",
                    "New Releases", "New songs every day",
                    "new release songs"},
            {"trending", "Musik yang lagi naik", "Sedang tren",
                    "lagu viral trending hari ini",
                    "Trending", "Rising now",
                    "trending songs today"},
            {"top", "Top Indonesia", "50 teratas",
                    "top lagu Indonesia terpopuler",
                    "Top Songs", "Top 50",
                    "top songs chart"},
            {"kpop", "K-Pop Hits", "Update tiap hari",
                    "kpop hits terbaru",
                    "K-Pop Hits", "Updated daily",
                    "kpop hits"},
            {"chill", "Santai", "Chill & akustik",
                    "lagu santai akustik Indonesia",
                    "Chill", "Chill & acoustic",
                    "chill acoustic songs"},
            {"workout", "Workout", "Energi penuh",
                    "lagu workout semangat olahraga",
                    "Workout", "Full energy",
                    "workout songs"},
    };

    public static List<Item> radioTiles() {
        boolean id = "id".equals(ContentLocale.hl());
        List<Item> tiles = new ArrayList<>();
        for (String[] def : RADIO_DAILY) {
            Item i = new Item();
            i.kind = "tile";
            i.tileKey = def[0];
            i.title = id ? def[1] : def[4];
            i.subtitle = id ? def[2] : def[5];
            i.query = id ? def[3] : def[6];
            tiles.add(i);
        }
        return tiles;
    }

    public static List<Item> radioDailySongs(Item tile) {
        return radioDailySongsResult(tile).items;
    }

    /** Lagu segar kartu Radio harian + statusnya: kegagalan
     *  pencarian/penukaran tidak tampil sebagai kosong sah. */
    public static GridResult radioDailySongsResult(Item tile) {
        boolean id = "id".equals(ContentLocale.hl());
        // Kartu gagal tidak diganti lagu populer generik
        // berlabel kartu itu (mega Api#5).
        String[] tries = {nz(tile == null ? "" : tile.query),
                nz(tile == null ? "" : tile.title)};
        GridResult last = new GridResult(new ArrayList<>(), true);
        last.failed = true;
        last.errorKind = "empty";
        for (String q : tries) {
            if (q.isEmpty()) continue;
            SearchResult found = searchResult(q);
            List<Item> songs = new ArrayList<>();
            Set<String> seenSongs = new HashSet<>();
            for (Section sec : found.sections) {
                if (!"Lagu".equals(sec.title)) continue;
                for (Item i : sec.items) {
                    if ("song".equals(i.kind)
                            && !nz(i.videoId).isEmpty()
                            && seenSongs.add(i.videoId)
                            && songs.size() < 50) {
                        songs.add(i);
                    }
                }
            }
            SwapResult swapped = swapVideoSongsResult(songs);
            if (!swapped.items.isEmpty()) {
                boolean topShort = tile != null
                        && "top".equals(nz(tile.tileKey))
                        && swapped.items.size() < 50;
                GridResult out = new GridResult(swapped.items,
                        swapped.incomplete || found.incomplete
                                || topShort);
                out.droppedCount = swapped.dropped;
                out.authExpired = found.authExpired;
                out.errorKind = found.errorKind;
                return out;
            }
            last.incomplete = true;
            last.failed = found.failed;
            last.authExpired = found.authExpired;
            last.errorKind = found.errorKind.isEmpty()
                    ? "empty" : found.errorKind;
            last.droppedCount = swapped.dropped;
        }
        return last;
    }

    private static final String[][] RADIO_MIX_SHELVES = {
            {"Mix Olahraga", "olah ?raga|workout"},
            {"Mix Fokus", "^fokus$|^focus$"},
            {"Mix Santai", "santai|chill|relax"},
            {"Mix Menghibur", "merasa senang|feel good"},
            {"Mix Tidur", "tidur|sleep"},
            {"Mix Pesta", "pesta|parti|party"},
            {"Mix Lagu Sedih", "sedih|sad"},
            {"Mix Semangat", "semangat|energy"},
            {"Mix Romantis", "romantis|romance|love"},
    };

    private static final Pattern MIX_RE = Pattern.compile(
            "\\bmix\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern YOUR_MIX_RE = Pattern.compile(
            "mix anda|your mix|mix untuk anda|mix untukmu|"
                    + "mixed for you|mixes for you",
            Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> mixArtworkCache =
            new ConcurrentHashMap<>();
    private static final Map<String, Long> mixArtworkMissAt =
            new ConcurrentHashMap<>();

    /** Mix secara struktural: playlist radio/mix server
     *  berawalan RD (RDCLAK/RDAMVM/dll), bahasa apa pun. */
    private static boolean isMixItem(Item i) {
        if (i == null) return false;
        String b = nz(i.browseId);
        String pl = nz(i.playlistId);
        return b.startsWith("RD") || b.startsWith("VLRD")
                || pl.startsWith("RD") || "mix".equals(i.kind);
    }

    /**
     * Kartu mix/playlist di dalam rak mix, bentuk renderer
     * apa pun: browseEndpoint VL/RD, atau watchEndpoint
     * (videoId lagu benih + playlistId mix) yang parser
     * tandai kind "song". Kartu bentuk kedua BUKAN lagu
     * lepas: musicVideoType-nya tipe lagu benih, jadi
     * menyaringnya dengan isVideoSong membuang hampir
     * semua mix pribadi dan menyisakan kartu yang benihnya
     * episode podcast (pengecualian isVideoSong) -- akar
     * "Mix Anda hanya satu kartu Episode Baru".
     */
    private static boolean isPlaylistCardInMixShelf(Item i) {
        if (i == null) return false;
        if (isMixItem(i)) return true;
        if ("song".equals(i.kind)
                && (!nz(i.playlistId).isEmpty()
                    || nz(i.browseId).startsWith("VL"))) {
            return true;
        }
        // Kartu playlist biasa (VL...) di rak mix adalah
        // mix pribadi yang id-nya bukan awalan RD; v1.23
        // hanya mengakui bentuk watchEndpoint sehingga
        // rak ini tetap gugur seluruhnya di HP Denny.
        return ("playlist".equals(i.kind)
                || "mix".equals(i.kind))
                && (nz(i.browseId).startsWith("VL")
                    || !nz(i.playlistId).isEmpty());
    }

    /** Mix pribadi perpustakaan: struktural RD, atau
     *  kartu playlist VL berjudul mix kata utuh
     *  ("My Mix 1", "Supermix", "Mix Favorit Saya").
     *  Judul saja tanpa identitas playlist tidak cukup,
     *  dan "Remix Favorit" bukan mix pribadi. */
    private static boolean isLibraryMixItem(Item i) {
        if (isMixItem(i)) return true;
        if (i == null || !"playlist".equals(i.kind)) return false;
        if (!nz(i.browseId).startsWith("VL")
                && nz(i.playlistId).isEmpty()) return false;
        String t = nz(i.title);
        return MIX_RE.matcher(t).find()
                || Pattern.compile("\\b(supermix|my mix|mix saya|"
                        + "mix favorit)\\b",
                        Pattern.CASE_INSENSITIVE).matcher(t).find();
    }

    private static boolean isMixShelf(Section sh) {
        if (sh == null || sh.items == null || sh.items.isEmpty()) {
            return false;
        }
        // "Mix lagu" is a list of playable songs carrying
        // RD radio identity, not a shelf of mix cards. It
        // belongs on Beranda as 4-row pages and must not
        // leak into Radio as cards. Struktural (mayoritas
        // lagu benih RDAMVM+videoId sendiri) bahasa apa
        // pun; judul hanya cadangan. Tanpa ini judul
        // jamak/bahasa lain lolos jadi rak mix karena
        // playlistId benih berawalan RD.
        if (isSongMixShelf(sh)) {
            return false;
        }
        if (!YOUR_MIX_RE.matcher(nz(sh.title)).find()
                && ("shelf".equals(sh.shelfKind)
                    || "playlistShelf".equals(sh.shelfKind))) {
            return false;
        }
        int mixes = 0, cards = 0;
        for (Item i : sh.items) {
            if (isMixItem(i)) mixes++;
            if (isPlaylistCardInMixShelf(i)) cards++;
        }
        if (mixes > 0 && mixes * 2 >= sh.items.size()) {
            return true;
        }
        // Rak Mix Anda sungguhan tetap rak mix walau id
        // mix pribadinya bukan awalan RD dan walau kartu
        // playlistnya bukan mayoritas (mis. dicampur
        // kartu episode): satu kartu playlist sah cukup,
        // sisanya dibersihkan per item. Syarat mayoritas
        // lama menggugurkan seluruh rak di HP Denny.
        return YOUR_MIX_RE.matcher(nz(sh.title)).find()
                && cards > 0;
    }

    /** Identitas mix untuk dedupe lintas sumber (Beranda
     *  watchEndpoint vs perpustakaan browseEndpoint):
     *  playlistId yang sama, browseId VL-nya dibuka. */
    private static String mixIdentity(Item i) {
        if (i == null) return "";
        String pl = nz(i.playlistId);
        if (!pl.isEmpty()) return "pl:" + pl;
        String b = nz(i.browseId);
        if (b.startsWith("VL") && b.length() > 2) {
            return "pl:" + b.substring(2);
        }
        return b.isEmpty() ? "" : "br:" + b;
    }

    /** Salinan kartu mix siap tampil/dibuka: kind "mix"
     *  (klik membuka detail mix, bukan memutar lagu benih)
     *  dan browseId/playlistId saling dilengkapi supaya
     *  detail + artwork jalan untuk kedua bentuk renderer. */
    private static Item asMixItem(Item i) {
        Item c = copyItem(i);
        if (nz(c.playlistId).isEmpty()
                && nz(c.browseId).startsWith("VL")) {
            c.playlistId = c.browseId.substring(2);
        }
        if (nz(c.browseId).isEmpty()
                && !nz(c.playlistId).isEmpty()) {
            c.browseId = "VL" + c.playlistId;
        }
        c.kind = "mix";
        return c;
    }

    private static String mixDedupeKey(Item i) {
        String id = mixIdentity(i);
        return !id.isEmpty() ? id
                : joinKey(i.kind, i.videoId, i.title);
    }

    /**
     * Rak mix Beranda dibersihkan: kartu mix/playlist
     * dipertahankan apa pun tipe lagu benihnya (aturan
     * audio-only berlaku untuk lagu di dalam mix, yang
     * disaring/ditukar di detail seperti playlist lain);
     * item bukan kartu playlist tetap lewat saringan
     * video seperti sebelumnya. Null bila bukan rak mix
     * atau kosong sesudah dibersihkan.
     */
    private static Section cleanRadioMixShelf(Section sh) {
        // Mix lagu tidak pernah masuk Radio sebagai kartu,
        // judul bahasa apa pun (struktural).
        if (isSongMixShelf(sh) || !isMixShelf(sh)) return null;
        List<Item> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int dropped = 0;
        for (Item i : sh.items) {
            if (i == null) continue;
            Item c;
            if (isPlaylistCardInMixShelf(i)) {
                c = asMixItem(i);
            } else {
                // Bukan kartu playlist dan lagu video:
                // identitas playlist-nya memang tidak
                // terbaca dari renderer mana pun. Gugur
                // tercatat (incomplete, tidak di-cache
                // final), bukan hilang diam-diam.
                if (isVideoSong(i)) { dropped++; continue; }
                c = copyItem(i);
                if ("playlist".equals(c.kind)) c.kind = "mix";
            }
            if (seen.add(mixDedupeKey(c))) items.add(c);
            else dropped++;
        }
        if (items.isEmpty()) return null;
        Section out = copySectionWithItems(sh, items);
        out.droppedCount += dropped;
        if (dropped > 0) out.incomplete = true;
        return out;
    }

    /** Gabung rak Mix Anda duplikat dari halaman
     *  continuation Beranda berikutnya ke rak pertama
     *  (dedupe identitas mix), urutan server dipertahankan. */
    private static List<Section> mergeYourMixShelves(
            List<Section> shelves) {
        Section first = null;
        List<Section> out = new ArrayList<>();
        for (Section sh : shelves) {
            if (YOUR_MIX_RE.matcher(nz(sh.title)).find()) {
                if (first == null) {
                    first = sh;
                    out.add(sh);
                    continue;
                }
                Set<String> seen = new HashSet<>();
                for (Item i : first.items) {
                    seen.add(mixDedupeKey(i));
                }
                for (Item i : sh.items) {
                    if (seen.add(mixDedupeKey(i))) {
                        first.items.add(i);
                    }
                }
                first.droppedCount += sh.droppedCount;
                first.incomplete |= sh.incomplete;
                continue;
            }
            out.add(sh);
        }
        return out;
    }

    private static int yourMixCardCount(List<Section> shelves) {
        int n = 0;
        for (Section sh : shelves) {
            if (isSongMixShelf(sh)
                    || !YOUR_MIX_RE.matcher(nz(sh.title)).find()) {
                continue;
            }
            for (Item i : sh.items) {
                if (isPlaylistCardInMixShelf(i)) n++;
            }
        }
        return n;
    }

    /**
     * Mix pribadi perpustakaan digabung ke rak Mix Anda,
     * bukan ditahan hanya karena rak itu sudah ada dari
     * Beranda (rak Beranda bisa subset): yang belum ada
     * ditambah di belakang urutan Beranda, dedupe per
     * identitas mix. Tanpa rak Mix Anda, rak sintetis
     * dibuat di depan berisi mix yang belum tampil di rak
     * mix Beranda mana pun, supaya tidak dobel.
     */
    private static void mergeLibraryMixes(
            List<Section> shelves, List<Item> mixes) {
        if (shelves == null || mixes == null || mixes.isEmpty()) {
            return;
        }
        Section yourMix = null;
        for (Section sh : shelves) {
            if (YOUR_MIX_RE.matcher(nz(sh.title)).find()) {
                yourMix = sh;
                break;
            }
        }
        if (yourMix != null) {
            if (yourMix.items == null) {
                yourMix.items = new ArrayList<>();
            }
            Set<String> seen = new HashSet<>();
            for (Item i : yourMix.items) {
                seen.add(mixDedupeKey(i));
            }
            for (Item m : mixes) {
                if (seen.add(mixDedupeKey(m))) {
                    yourMix.items.add(m);
                }
            }
            return;
        }
        Set<String> shown = new HashSet<>();
        for (Section sh : shelves) {
            if (sh.items == null) continue;
            for (Item i : sh.items) shown.add(mixDedupeKey(i));
        }
        List<Item> fresh = new ArrayList<>();
        for (Item m : mixes) {
            if (shown.add(mixDedupeKey(m))) fresh.add(m);
        }
        if (fresh.isEmpty()) return;
        Section your = new Section(
                "id".equals(ContentLocale.hl())
                        ? "Mix Anda" : "Your Mix",
                "", fresh);
        your.shelfKind = "synthetic";
        shelves.add(0, your);
    }


    private static final String MIXED_FOR_YOU_BROWSE_ID =
            "FEmusic_mixed_for_you";
    private static final String MIXED_FOR_YOU_PARAMS =
            "ggMEgAKCBA==";

    private static class MixedForYouResult {
        Section section;
        boolean failed, incomplete, authExpired;
        String errorKind = "";
        int raw, playlistCards, likedFiltered, internalDup,
                moodDup, nonCards, unknownDropped;
    }

    private static boolean isLikedMusicCard(Item i) {
        return i != null && ("VLLM".equals(nz(i.browseId))
                || "LM".equals(nz(i.playlistId)));
    }

    /** Mix Anda langsung dari halaman khusus Mixed for you.
     *  Akar lama: hanya mencari rak Beranda berjudul cocok
     *  pola + mix perpustakaan; rak tidak muncul/judul
     *  berubah = 0 kartu, tersisa Episode Baru. */
    private static MixedForYouResult fetchMixedForYou() {
        MixedForYouResult out = new MixedForYouResult();
        if (!loggedIn()) {
            out.failed = true;
            out.incomplete = true;
            out.errorKind = "auth";
            return out;
        }
        RootResult r = browseResult(MIXED_FOR_YOU_BROWSE_ID,
                MIXED_FOR_YOU_PARAMS);
        if (r.failed || r.root == null) {
            out.failed = true;
            out.incomplete = true;
            out.authExpired = r.authExpired;
            out.errorKind = nz(r.errorKind).isEmpty()
                    ? "network" : r.errorKind;
            return out;
        }
        GridResult grid = loadGridContinuation(r.root, 10, false,
                (root, continuation) -> {
                    if (continuation) {
                        return gridContinuationItems(root);
                    }
                    List<JSONObject> grids = findAll(root,
                            "gridRenderer");
                    List<Item> items = new ArrayList<>();
                    if (!grids.isEmpty()) {
                        for (JSONObject g : grids) {
                            items.addAll(gridItems(g));
                        }
                        return items;
                    }
                    List<Section> shelves =
                            parseShelvesOrdered(root);
                    for (Section sh : shelves) {
                        if (!isSongMixShelf(sh)
                                && (YOUR_MIX_RE.matcher(
                                        nz(sh.title)).find()
                                    || isMixShelf(sh))) {
                            items.addAll(sh.items);
                        }
                    }
                    if (items.isEmpty() && shelves.size() == 1
                            && !isSongMixShelf(shelves.get(0))) {
                        items.addAll(shelves.get(0).items);
                    }
                    return items;
                }, null);
        out.incomplete = grid.incomplete;
        out.authExpired = grid.authExpired;
        out.errorKind = nz(grid.errorKind);
        out.raw = grid.items == null ? 0 : grid.items.size();
        List<Item> cards = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (grid.items != null) {
            for (Item i : grid.items) {
                if (i == null) continue;
                if (isLikedMusicCard(i)) {
                    out.likedFiltered++;
                    continue;
                }
                if (isSongMixSeedItem(i)) {
                    // Lagu benih Mix lagu, bukan kartu mix:
                    // jangan bocor ke Mix Anda Radio.
                    out.nonCards++;
                    continue;
                }
                if (!isPlaylistCardInMixShelf(i)) {
                    // Tampak mix/playlist tapi identitas tak
                    // terbaca = gugur sungguhan; tile/lagu/
                    // artis/album bukan kartu = saring sengaja.
                    if ("mix".equals(i.kind)
                            || "playlist".equals(i.kind)) {
                        out.unknownDropped++;
                    } else {
                        out.nonCards++;
                    }
                    continue;
                }
                out.playlistCards++;
                Item c = asMixItem(i);
                if (seen.add(mixDedupeKey(c))) cards.add(c);
                else out.internalDup++;
            }
        }
        if (cards.isEmpty()) {
            out.failed = true;
            out.incomplete = true;
            if (out.errorKind.isEmpty()) {
                out.errorKind = out.raw == 0 ? "empty" : "parse";
            }
            return out;
        }
        Section sec = new Section(
                "id".equals(ContentLocale.hl())
                        ? "Mix Anda" : "Your Mix", "", cards);
        sec.shelfKind = "synthetic";
        sec.droppedCount = out.unknownDropped;
        sec.incomplete = out.incomplete
                || out.unknownDropped > 0;
        out.incomplete = sec.incomplete;
        out.section = sec;
        return out;
    }

    public static List<Section> radioShelves() {
        return radioShelvesResult().sections;
    }

    /** Rak Radio + status: sumber yang gagal/timeout
     *  membuat hasil incomplete dan tidak di-cache final. */
    public static SectionsResult radioShelvesResult() {
        return cachedSections("radio",
                () -> radioShelvesUncached(null));
    }

    /** Pendengar paint progresif Radio per kunci halaman
     *  (akun|hl/gl): penunggu yang bergabung ke muatan
     *  prefetch yang sedang berjalan ikut menerima rak
     *  sebagian begitu tiba, bukan menunggu seluruh muatan
     *  selesai dalam diam (oval sudah pindah ke Radio tapi
     *  halaman kosong lama). */
    private static final Map<String,
            List<BiConsumer<SectionsResult, Boolean>>>
            RADIO_EARLY_LISTENERS = new ConcurrentHashMap<>();
    private static final Map<String, SectionsResult>
            RADIO_EARLY_LAST = new ConcurrentHashMap<>();

    private static void broadcastRadioEarly(String fullKey,
            SectionsResult partial) {
        if (partial == null || partial.sections == null
                || partial.sections.isEmpty()) return;
        RADIO_EARLY_LAST.put(fullKey,
                copySectionsResult(partial));
        List<BiConsumer<SectionsResult, Boolean>> listeners;
        synchronized (RADIO_EARLY_LISTENERS) {
            List<BiConsumer<SectionsResult, Boolean>> cur =
                    RADIO_EARLY_LISTENERS.get(fullKey);
            listeners = cur == null ? new ArrayList<>()
                    : new ArrayList<>(cur);
        }
        for (BiConsumer<SectionsResult, Boolean> l : listeners) {
            try { l.accept(copySectionsResult(partial), false); }
            catch (Throwable ignored) {}
        }
    }

    /** Radio progresif: Mix Anda tampil begitu tiba,
     *  rak mood menyusul satu-satu; hasil akhir dan
     *  kelengkapannya sama seperti radioShelvesResult. */
    public static void radioShelvesProgressiveResult(
            BiConsumer<SectionsResult, Boolean> cb) {
        String fullKey = pageKey("radio");
        SectionsResult replay = null;
        if (cb != null) {
            synchronized (RADIO_EARLY_LISTENERS) {
                RADIO_EARLY_LISTENERS
                        .computeIfAbsent(fullKey,
                                k -> new ArrayList<>())
                        .add(cb);
                replay = RADIO_EARLY_LAST.get(fullKey);
            }
            if (replay != null) {
                try {
                    cb.accept(copySectionsResult(replay), false);
                } catch (Throwable ignored) {}
            }
        }
        try {
            SectionsResult out = cachedSections("radio",
                    () -> radioShelvesUncached(partial ->
                            broadcastRadioEarly(fullKey, partial)));
            if (cb != null) {
                try { cb.accept(out, true); }
                catch (Throwable ignored) {}
            }
        } finally {
            if (cb != null) {
                synchronized (RADIO_EARLY_LISTENERS) {
                    List<BiConsumer<SectionsResult, Boolean>> cur =
                            RADIO_EARLY_LISTENERS.get(fullKey);
                    if (cur != null) {
                        cur.remove(cb);
                        if (cur.isEmpty()) {
                            RADIO_EARLY_LISTENERS.remove(fullKey);
                            RADIO_EARLY_LAST.remove(fullKey);
                        }
                    }
                }
            }
        }
    }

    private static void paintRadioEarly(
            Consumer<SectionsResult> early,
            List<Section> base, List<Section> moodSoFar) {
        if (early == null) return;
        List<Section> copy = copySections(base);
        if (moodSoFar != null && !moodSoFar.isEmpty()) {
            Set<String> moodIds = new HashSet<>();
            for (Section sh : moodSoFar) {
                if (sh.items == null) continue;
                for (Item i : sh.items) {
                    String id = mixIdentity(i);
                    if (!id.isEmpty()) moodIds.add(id);
                }
            }
            for (int si = copy.size() - 1; si >= 0; si--) {
                Section sh = copy.get(si);
                if (!YOUR_MIX_RE.matcher(nz(sh.title)).find()
                        || sh.items == null) continue;
                List<Item> kept = new ArrayList<>();
                for (Item i : sh.items) {
                    if (!moodIds.contains(mixIdentity(i))) {
                        kept.add(i);
                    }
                }
                sh.items = kept;
                if (kept.isEmpty()) copy.remove(si);
            }
            copy.addAll(copySections(moodSoFar));
        }
        if (copy.isEmpty()) return;
        SectionsResult partial = sectionsResult(copy, true,
                false, false, "", null);
        for (Section sec : partial.sections) {
            sec.incomplete = true;
        }
        try { early.accept(partial); }
        catch (Throwable ignored) {}
    }

    private static SectionsResult radioShelvesUncached(
            Consumer<SectionsResult> early) {
        List<Section> shelves = new ArrayList<>();
        List<String> failedSources = new ArrayList<>();
        boolean authExpired = false;
        String errorKind = "";
        Future<MixedForYouResult> mixedFut =
                PARALLEL_POOL.submit(Api::fetchMixedForYou);
        Future<List<Mood>> moodFut = PARALLEL_POOL.submit(
                Api::moodsRaw);
        long radioStart = System.currentTimeMillis();
        MixedForYouResult mixed = null;
        boolean directOk = false;
        Future<HomeSource> homeFut = null;
        Future<GridResult> libFut = null;
        try {
            try {
                mixed = mixedFut.get(3000,
                        TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException t) {
                // Sumber langsung lambat: fallback mulai
                // paralel sekarang, bukan sesudah direct
                // menyerah 20 dtk. Direct tetap ditunggu
                // sisa anggarannya dan menang bila tiba.
                homeFut = PARALLEL_POOL.submit(
                        Api::fetchRadioHome);
                libFut = !loggedIn() ? null
                        : PARALLEL_POOL.submit(() ->
                                libraryResult("playlist", null));
                mixed = mixedFut.get(17000,
                        TimeUnit.MILLISECONDS);
            }
        } catch (Throwable t) {
            mixedFut.cancel(true);
            mixed = new MixedForYouResult();
            mixed.failed = true;
            mixed.incomplete = true;
            mixed.errorKind = "timeout";
        }
        if (mixed != null && mixed.section != null
                && !mixed.section.items.isEmpty()) {
            directOk = true;
            shelves.add(mixed.section);
            if (mixed.incomplete) {
                failedSources.add("mixedForYouContinuation");
                authExpired |= mixed.authExpired;
                if (errorKind.isEmpty()) {
                    errorKind = mixed.errorKind;
                }
            }
        } else {
            // Direct gagal/kosong: fallback lama boleh
            // tampil, tapi hasil tetap incomplete dan
            // tidak di-cache final.
            failedSources.add("mixedForYou");
            if (mixed != null) {
                authExpired |= mixed.authExpired;
                if (errorKind.isEmpty()) {
                    errorKind = mixed.errorKind;
                }
            }
        }
        if (directOk) {
            // Fallback hedge tidak dipakai; perpustakaan
            // dibiarkan selesai masuk cache Perpus.
            if (homeFut != null) homeFut.cancel(true);
            homeFut = null;
            libFut = null;
            paintRadioEarly(early, shelves, null);
        } else {
            if (homeFut == null) {
                homeFut = PARALLEL_POOL.submit(
                        Api::fetchRadioHome);
            }
            if (libFut == null && loggedIn()) {
                libFut = PARALLEL_POOL.submit(() ->
                        libraryResult("playlist", null));
            }
        }
        List<Section> homeShelves = new ArrayList<>();
        int homePages = 0;
        // Anggaran tiap sumber mandiri dari awal muatan
        // (dulu batas bersama 15 dtk: Beranda yang lambat
        // membatalkan perpustakaan/mood yang berjalan
        // paralel). Tugas yang timeout tidak dibatalkan
        // paksa: muatan perpustakaan bersama Perpus tetap
        // selesai dan masuk cache untuk kunjungan berikut.
        try {
            HomeSource got = homeFut == null ? null
                    : homeFut.get(20000,
                    TimeUnit.MILLISECONDS);
            if (homeFut != null
                    && (got == null || got.failed)) {
                failedSources.add("home");
                authExpired |= got != null && got.authExpired;
                if (got != null) errorKind = got.errorKind;
            } else {
                homeShelves = got.sections;
                homePages = got.pages;
                if (got.incomplete) {
                    failedSources.add("homeContinuation");
                    authExpired |= got.authExpired;
                    if (errorKind.isEmpty()) {
                        errorKind = got.errorKind;
                    }
                }
            }
        } catch (Throwable t) {
            if (homeFut != null) {
                failedSources.add("home");
                if (errorKind.isEmpty()) {
                    errorKind = "timeout";
                }
            }
        }
        int homeYourMixRaw = 0, homeYourMixCards = 0;
        for (Section sh : homeShelves) {
            if (!YOUR_MIX_RE.matcher(nz(sh.title)).find()) {
                continue;
            }
            homeYourMixRaw += sh.items == null
                    ? 0 : sh.items.size();
            homeYourMixCards += yourMixCardCount(
                    Collections.singletonList(sh));
        }
        for (Section sh : homeShelves) {
            Section clean = cleanRadioMixShelf(sh);
            if (clean != null) shelves.add(clean);
            // Rak Mix Anda terlihat tetapi bersihnya kosong
            // atau menyusut jadi satu kartu dari banyak:
            // hasil belum lengkap, jangan di-cache final
            // seolah memang hanya segitu isinya.
            if (!isSongMixShelf(sh)
                    && YOUR_MIX_RE.matcher(nz(sh.title)).find()
                    && sh.items != null && sh.items.size() > 1
                    && (clean == null
                        || clean.items.size() <= 1)) {
                if (!failedSources.contains("mix")) {
                    failedSources.add("mix");
                }
            }
        }
        shelves = mergeYourMixShelves(shelves);
        paintRadioEarly(early, shelves, null);
        int libraryMixCount = 0;
        int yourMixBeforeMerge = 0;
        for (Section sh : shelves) {
            if (YOUR_MIX_RE.matcher(nz(sh.title)).find()) {
                yourMixBeforeMerge = sh.items.size();
            }
        }
        if (libFut != null) {
            List<Item> mixes = new ArrayList<>();
            try {
                long remain = radioStart + 25000
                        - System.currentTimeMillis();
                GridResult got = libFut.get(Math.max(remain, 1),
                        TimeUnit.MILLISECONDS);
                if (got == null || got.incomplete || got.failed) {
                    failedSources.add("library");
                    authExpired |= got != null && got.authExpired;
                    if (errorKind.isEmpty() && got != null) {
                        errorKind = got.errorKind;
                    }
                }
                if (got != null) {
                    Set<String> seenMix = new HashSet<>();
                    for (Item i : got.items) {
                        if (isLibraryMixItem(i)) {
                            Item c = asMixItem(i);
                            if (seenMix.add(mixDedupeKey(c))) {
                                mixes.add(c);
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                // Tidak cancel: muatan perpustakaan bersama
                // Perpus dibiarkan selesai masuk cache.
                failedSources.add("library");
                if (errorKind.isEmpty()) errorKind = "timeout";
            }
            // Rak Mix Anda dari Beranda bukan alasan menahan
            // mix pribadi perpustakaan: gabung yang belum
            // ada (mergeLibraryMixes), jangan cuma sintetis
            // saat raknya absen.
            libraryMixCount = mixes.size();
            mergeLibraryMixes(shelves, mixes);
            paintRadioEarly(early, shelves, null);
        }
        List<Mood> moodList = new ArrayList<>();
        try {
            long remain = radioStart + 20000
                    - System.currentTimeMillis();
            List<Mood> got = moodFut.get(Math.max(remain, 1),
                    TimeUnit.MILLISECONDS);
            if (got != null) moodList = got;
            if (moodList.isEmpty()) {
                failedSources.add("mood");
                if (errorKind.isEmpty()) errorKind = "empty";
            }
        } catch (Throwable t) {
            failedSources.add("mood");
            if (errorKind.isEmpty()) errorKind = "timeout";
        }
        final List<Mood> moods = moodList;
        // Rak mood bernama bila judul cocok (id/en); bahasa
        // lain: sembilan mood pertama server dengan judul
        // server apa adanya, bukan regex Indonesia.
        List<String[]> defs = new ArrayList<>();
        List<Mood> defMoods = new ArrayList<>();
        for (String[] def : RADIO_MIX_SHELVES) {
            Pattern re = Pattern.compile(def[1],
                    Pattern.CASE_INSENSITIVE);
            for (Mood m : moods) {
                if (re.matcher(m.title).find()
                        && !defMoods.contains(m)) {
                    defs.add(def);
                    defMoods.add(m);
                    break;
                }
            }
        }
        if (defMoods.size() < 3) {
            defs.clear();
            defMoods.clear();
            for (Mood m : moods) {
                if (defMoods.size() >= 9) break;
                defs.add(new String[]{m.title, ""});
                defMoods.add(m);
            }
        }
        List<Callable<SectionsResult>> tasks = new ArrayList<>();
        for (int d = 0; d < defs.size(); d++) {
            final String name = defs.get(d)[0];
            final Mood mood = defMoods.get(d);
            tasks.add(new Callable<SectionsResult>() {
                @Override public SectionsResult call() {
                    RootResult r = browseResult(
                            mood.browseId, mood.params);
                    if (r.failed) {
                        return sectionsResult(new ArrayList<>(),
                                true, true, r.authExpired,
                                r.errorKind, null);
                    }
                    List<Item> items = new ArrayList<>();
                    Set<String> seen = new HashSet<>();
                    for (Section sh : parseShelves(r.root)) {
                        // Rak Mix lagu bukan rak kartu mix
                        // Radio, bahasa judul apa pun.
                        if (isSongMixShelf(sh)) continue;
                        for (Item i : sh.items) {
                            // Hanya mix sungguhan (F54): album/
                            // artis/podcast tidak berlabel Mix,
                            // lagu tidak dibuang diam-diam.
                            // Bentuk watchEndpoint (browseId
                            // kosong, playlistId RD) sah juga:
                            // asMixItem melengkapi browseId-nya.
                            // Lagu benih Mix lagu (kind song,
                            // RDAMVM+videoId sendiri) bukan
                            // kartu, jangan bocor ke Radio.
                            if (isSongMixSeedItem(i)
                                    || !isPlaylistCardInMixShelf(i)) {
                                continue;
                            }
                            Item c = asMixItem(i);
                            String k = mixIdentity(c);
                            if (!k.isEmpty() && seen.add(k)) {
                                items.add(c);
                            }
                        }
                    }
                    if (items.isEmpty()) {
                        return sectionsResult(new ArrayList<>(),
                                true, true, false, "empty", null);
                    }
                    if (items.size() > 100) {
                        items = new ArrayList<>(
                                items.subList(0, 100));
                    }
                    Section sec = new Section(
                            "id".equals(ContentLocale.hl())
                                    ? name : mood.title,
                            "", items);
                    // Batas kurasi rak Radio bukan kegagalan
                    // muat; jangan tandai incomplete, kalau
                    // tidak semua mix tampil error dan hasil
                    // tidak pernah bisa masuk cache final.
                    sec.shelfKind = "synthetic";
                    List<Section> one = new ArrayList<>();
                    one.add(sec);
                    return sectionsResult(one, false, false,
                            false, "", null);
                }
            });
        }
        // Rak mood tampil satu-satu begitu tiba (urutan
        // akhir tetap urutan defs), bukan menunggu rak
        // paling lambat/timeout 15 dtk.
        class MoodPart {
            final int index;
            final SectionsResult result;
            MoodPart(int i, SectionsResult r) {
                index = i; result = r;
            }
        }
        CompletionService<MoodPart> moodDone =
                new ExecutorCompletionService<>(PARALLEL_POOL);
        List<Future<MoodPart>> moodFutures = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            final int index = i;
            final Callable<SectionsResult> task = tasks.get(i);
            moodFutures.add(moodDone.submit(() ->
                    new MoodPart(index, task.call())));
        }
        SectionsResult[] moodParts =
                new SectionsResult[tasks.size()];
        boolean[] moodSettled = new boolean[tasks.size()];
        int moodRemaining = tasks.size();
        long moodDeadline = System.currentTimeMillis() + 15000;
        while (moodRemaining > 0) {
            long wait = moodDeadline
                    - System.currentTimeMillis();
            if (wait <= 0) break;
            Future<MoodPart> f;
            try {
                f = moodDone.poll(wait, TimeUnit.MILLISECONDS);
            } catch (Throwable t) {
                break;
            }
            if (f == null) break;
            MoodPart part = null;
            try { part = f.get(); }
            catch (Throwable ignored) {}
            if (part == null || moodSettled[part.index]) {
                continue;
            }
            moodSettled[part.index] = true;
            moodRemaining--;
            moodParts[part.index] = part.result;
            if (moodRemaining > 0) {
                List<Section> soFar = new ArrayList<>();
                for (SectionsResult r : moodParts) {
                    if (r != null && !r.failed) {
                        soFar.addAll(r.sections);
                    }
                }
                paintRadioEarly(early, shelves, soFar);
            }
        }
        for (int i = 0; i < moodFutures.size(); i++) {
            if (!moodSettled[i]) moodFutures.get(i).cancel(true);
        }
        List<Section> moodShelves = new ArrayList<>();
        for (SectionsResult part : moodParts) {
            if (part == null || part.failed) {
                if (!failedSources.contains("moodShelves")) {
                    failedSources.add("moodShelves");
                }
                authExpired |= part != null && part.authExpired;
                if (errorKind.isEmpty() && part != null) {
                    errorKind = part.errorKind;
                }
                continue;
            }
            moodShelves.addAll(part.sections);
        }
        // Duplikat mood disaring dari Mix Anda berdasarkan
        // identitas playlist, bukan judul: kartu yang sama
        // tidak tampil dua kali, filter sengaja ini tidak
        // membuat hasil incomplete.
        Set<String> moodIds = new HashSet<>();
        for (Section sh : moodShelves) {
            if (sh.items == null) continue;
            for (Item i : sh.items) {
                String id = mixIdentity(i);
                if (!id.isEmpty()) moodIds.add(id);
            }
        }
        int moodDup = 0;
        for (int si = shelves.size() - 1; si >= 0; si--) {
            Section sh = shelves.get(si);
            if (!YOUR_MIX_RE.matcher(nz(sh.title)).find()
                    || sh.items == null) continue;
            List<Item> kept = new ArrayList<>();
            for (Item i : sh.items) {
                if (moodIds.contains(mixIdentity(i))) {
                    moodDup++;
                } else {
                    kept.add(i);
                }
            }
            sh.items = kept;
            if (kept.isEmpty()) shelves.remove(si);
        }
        if (mixed != null) mixed.moodDup = moodDup;
        shelves.addAll(moodShelves);
        boolean incomplete = !failedSources.isEmpty();
        // Bukti kartu mix untuk Diagnostik playlist:
        // tahap parse/gabung/dedupe rak Mix Anda dan
        // identitas kartu yang tampil.
        try {
            StringBuilder rep = new StringBuilder();
            rep.append("Kartu mix Radio terakhir dirakit:");
            rep.append("\n- sumber Mix Anda: ")
                    .append(directOk
                            ? (mixed != null && mixed.incomplete
                                ? "direct sebagian"
                                : "direct FEmusic_mixed_for_you")
                            : "fallback Beranda+perpustakaan");
            if (mixed != null) {
                rep.append("\n- direct: kandidat ")
                        .append(mixed.raw)
                        .append(", kartu playlist ")
                        .append(mixed.playlistCards)
                        .append(", Liked VLLM tersaring ")
                        .append(mixed.likedFiltered)
                        .append(", duplikat internal ")
                        .append(mixed.internalDup)
                        .append(", duplikat mood ")
                        .append(mixed.moodDup)
                        .append(", bukan kartu ")
                        .append(mixed.nonCards)
                        .append(", tak dikenal gugur ")
                        .append(mixed.unknownDropped)
                        .append(", status ")
                        .append(mixed.failed ? "gagal"
                                : mixed.incomplete
                                    ? "sebagian" : "sukses")
                        .append(mixed.errorKind.isEmpty()
                                ? "" : " (" + mixed.errorKind
                                    + ")");
            }
            if (!directOk) {
                rep.append("\n- parse Beranda: ")
                        .append(homePages)
                        .append(" halaman, item rak berjudul "
                                + "Mix Anda ")
                        .append(homeYourMixRaw)
                        .append(", kartu playlist terbaca ")
                        .append(homeYourMixCards);
                rep.append("\n- gabung perpustakaan: mix "
                                + "pribadi ")
                        .append(libraryMixCount)
                        .append(", Mix Anda sebelum gabung ")
                        .append(yourMixBeforeMerge)
                        .append(" kartu");
            } else {
                rep.append("\n- fallback Beranda+"
                        + "perpustakaan: tidak dipakai");
            }
            rep.append("\n- cache final: ")
                    .append(incomplete ? "tidak" : "ya");
            int moodCards = 0;
            for (Section sh : shelves) {
                if (!YOUR_MIX_RE.matcher(nz(sh.title))
                        .find()) {
                    moodCards += sh.items == null
                            ? 0 : sh.items.size();
                }
            }
            rep.append("\n- rak mood: ").append(moodCards)
                    .append(" kartu mix");
            if (!failedSources.isEmpty()) {
                rep.append("\n- sumber belum lengkap: ")
                        .append(failedSources);
            }
            for (Section sh : shelves) {
                if (!YOUR_MIX_RE.matcher(nz(sh.title))
                        .find()) continue;
                rep.append("\nMix Anda tampil: ")
                        .append(sh.items.size())
                        .append(" kartu, gugur/dedupe ")
                        .append(sh.droppedCount);
                int shown = 0;
                for (Item i : sh.items) {
                    if (shown++ >= 20) break;
                    rep.append("\n- ").append(nz(i.title))
                            .append(" | kind: ").append(nz(i.kind))
                            .append(" | browseId: ")
                            .append(nz(i.browseId).isEmpty()
                                    ? "(kosong)" : i.browseId)
                            .append(" | playlistId: ")
                            .append(nz(i.playlistId).isEmpty()
                                    ? "(kosong)" : i.playlistId)
                            .append(" | params: ")
                            .append(nz(i.params).isEmpty()
                                    ? "(kosong)" : i.params);
                }
            }
            AlbumDiag.mixCardReport(rep.toString());
        } catch (Throwable ignored) {}
        return sectionsResult(shelves, incomplete,
                shelves.isEmpty(), authExpired,
                errorKind, failedSources);
    }

    /** Artwork mix menyusul setelah rak Radio tampil.
     *  True bila ada thumbnail yang berubah (UI render ulang). */
    public static boolean fillRadioArtwork(List<Section> shelves) {
        try {
            if (shelves == null || !fillMixArtwork(shelves)) {
                return false;
            }
            // Salin thumbnail ke cache halaman Radio supaya
            // kunjungan berikutnya langsung lengkap.
            Map<String, String> byId = new HashMap<>();
            for (Section sh : shelves) {
                for (Item i : sh.items) {
                    if (!nz(i.browseId).isEmpty()
                            && !nz(i.thumbnail).isEmpty()) {
                        byId.put(joinKey(i.browseId, i.params),
                                i.thumbnail);
                    }
                }
            }
            // Hanya entri cache akun/bahasa saat ini (mega
            // Api#7), bukan semua entri Radio lintas akun.
            String radioKey = pageKey("radio");
            for (Map.Entry<String, PageEntry> e
                    : PAGE_CACHE.entrySet()) {
                if (!e.getKey().equals(radioKey)) continue;
                Object v = e.getValue().value;
                List<?> cachedSections = v instanceof SectionsResult
                        ? ((SectionsResult) v).sections
                        : v instanceof List ? (List<?>) v : null;
                if (cachedSections == null) continue;
                for (Object o : cachedSections) {
                    if (!(o instanceof Section)) continue;
                    for (Item i : ((Section) o).items) {
                        String url = byId.get(
                                joinKey(i.browseId, i.params));
                        if (url != null && nz(i.thumbnail).isEmpty()) {
                            i.thumbnail = url;
                        }
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Cover tile kategori (Jenis musik & suasana di Beranda/
     * Lihat Semua): tombol navigasi server tidak membawa
     * thumbnail, jadi ambil artwork rak pertama halaman
     * kategorinya seperti tile Jelajahi, simpan ke cache
     * cover mood yang sama. True bila ada yang berubah.
     * Panggil di latar; hemat data/offline ditahan pemanggil.
     */
    public static boolean fillTileArtwork(List<Section> shelves) {
        try {
            if (shelves == null) return false;
            loadMoodCovers();
            Map<String, List<Item>> need = new java.util.LinkedHashMap<>();
            boolean changed = false;
            for (Section sh : shelves) {
                if (sh == null || sh.items == null) continue;
                for (Item i : sh.items) {
                    if (i == null || !"tile".equals(i.kind)
                            || !nz(i.thumbnail).isEmpty()
                            || nz(i.browseId).isEmpty()) continue;
                    String key = i.browseId + "|" + nz(i.params);
                    String cover = moodCoverCache.get(key);
                    if (cover != null && !cover.isEmpty()) {
                        i.thumbnail = cover;
                        changed = true;
                    } else {
                        List<Item> list = need.get(key);
                        if (list == null) {
                            list = new ArrayList<>();
                            need.put(key, list);
                        }
                        list.add(i);
                    }
                }
            }
            if (need.isEmpty()) return changed;
            List<String> keys = new ArrayList<>(need.keySet());
            // Batasi sekali jalan supaya Beranda tidak menembak
            // puluhan browse; sisanya kunjungan berikutnya
            // (cache persisten mengisi yang sudah ketemu).
            if (keys.size() > 24) keys = keys.subList(0, 24);
            List<Callable<String>> tasks = new ArrayList<>();
            for (String key : keys) {
                final Item proto = need.get(key).get(0);
                tasks.add(() -> {
                    JSONObject root = browseRoot(proto.browseId,
                            nz(proto.params).isEmpty()
                                    ? null : proto.params);
                    if (root == null) return "";
                    Header head = headerInfo(root);
                    if (head != null
                            && !nz(head.thumbnail).isEmpty()) {
                        return head.thumbnail;
                    }
                    for (Section s : parseShelvesOrdered(root)) {
                        if (s == null || s.items == null) continue;
                        for (Item item : s.items) {
                            if (item != null
                                    && !nz(item.thumbnail)
                                            .isEmpty()) {
                                return item.thumbnail;
                            }
                        }
                    }
                    return "";
                });
            }
            List<String> urls = parallel(tasks, 15000);
            for (int k = 0; k < keys.size(); k++) {
                String url = urls.get(k) == null ? "" : urls.get(k);
                if (url.isEmpty()) continue;
                moodCoverCache.put(keys.get(k), url);
                for (Item item : need.get(keys.get(k))) {
                    item.thumbnail = url;
                }
                changed = true;
            }
            if (changed) saveMoodCovers();
            return changed;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Official mix artwork: header thumbnail of the mix page. */
    private static boolean fillMixArtwork(List<Section> shelves) {
        boolean changed = false;
        Map<String, List<Item>> needById =
                new java.util.LinkedHashMap<>();
        for (Section sh : shelves) {
            for (Item i : sh.items) {
                if (nz(i.thumbnail).isEmpty()
                        && !nz(i.browseId).isEmpty()) {
                    // Identitas browseId+params (mega Api#8).
                    String key = joinKey(i.browseId, i.params);
                    String cached = mixArtworkCache.get(key);
                    Long missAt = mixArtworkMissAt.get(key);
                    boolean missFresh = missAt != null
                            && System.currentTimeMillis() - missAt
                                    < 10 * 60 * 1000L;
                    if (cached != null && !cached.isEmpty()) {
                        i.thumbnail = cached;
                        changed = true;
                    } else if (!missFresh) {
                        List<Item> list = needById.get(key);
                        if (list == null) {
                            list = new ArrayList<>();
                            needById.put(key, list);
                        }
                        list.add(i);
                    }
                }
            }
        }
        if (needById.isEmpty()) return changed;
        List<String> ids = new ArrayList<>(needById.keySet());
        if (ids.size() > 12) {
            ids = new ArrayList<>(ids.subList(0, 12));
        }
        List<Callable<String>> tasks = new ArrayList<>();
        for (final String key : ids) {
            final Item proto = needById.get(key).get(0);
            tasks.add(new Callable<String>() {
                @Override public String call() {
                    JSONObject root = browseRoot(proto.browseId,
                            nz(proto.params).isEmpty()
                                    ? null : proto.params);
                    Header head = headerInfo(root);
                    return head == null ? "" : head.thumbnail;
                }
            });
        }
        List<String> urls = parallel(tasks, 15000);
        for (int i = 0; i < ids.size(); i++) {
            String url = urls.get(i) == null ? "" : urls.get(i);
            if (url.isEmpty()) {
                // Gagal tidak dikunci seumur proses (mega5#2):
                // negative-cache 10 menit saja.
                mixArtworkMissAt.put(ids.get(i),
                        System.currentTimeMillis());
                mixArtworkCache.remove(ids.get(i));
            } else {
                mixArtworkCache.put(ids.get(i), url);
                mixArtworkMissAt.remove(ids.get(i));
            }
            if (!url.isEmpty()) {
                for (Item item : needById.get(ids.get(i))) {
                    item.thumbnail = url;
                }
                changed = true;
            }
        }
        return changed;
    }

    // ---- Cari (searchMusic + grouped sections) --------------------------------

    /** [songs, albums, artists, playlists, podcasts, episodes]. */
    private static final String[] SEARCH_PARAMS = {
            "EgWKAQIIAWoMEA4QChADEAQQCRAF",   // songs
            "EgWKAQIYAWoMEA4QChADEAQQCRAF",   // albums
            "EgWKAQIgAWoMEA4QChADEAQQCRAF",   // artists
            "EgWKAQIoAWoMEA4QChADEAQQCRAF",   // playlists
            "EgWKAQJQAWoMEA4QChADEAQQCRAF",   // v1.8.2 podcasts
            "EgWKAQJIAWoMEA4QChADEAQQCRAF"};  // v1.8.2 episodes

    /**
     * Filter kind satu grup pencarian (dipakai halaman pertama
     * dan halaman continuation searchSectionAll, supaya aturan
     * audio-only/kind-nya persis sama). true = item diterima;
     * kind/playlistId item disesuaikan di sini.
     */
    private static boolean acceptSearchItem(int kind, Item i) {
        // Kind tidak dipaksa membabi buta (H11): sinyal
        // identitas harus cocok dengan grupnya.
        String b = nz(i.browseId);
        if (kind == 0 && !nz(i.videoId).isEmpty()
                && !isVideoSong(i)) {
            i.kind = "song";
            return true;
        } else if (kind == 1 && !b.isEmpty()
                && ("album".equals(i.kind)
                    || b.startsWith("MPRE") || b.startsWith("OLAK")
                    || "MUSIC_PAGE_TYPE_ALBUM".equals(i.pageType))) {
            i.kind = "album";
            return true;
        } else if (kind == 2 && !b.isEmpty()
                && ("artist".equals(i.kind) || b.startsWith("UC")
                    || "MUSIC_PAGE_TYPE_ARTIST".equals(i.pageType))) {
            i.kind = "artist";
            return true;
        } else if (kind == 3 && !b.isEmpty()
                && ("playlist".equals(i.kind) || "mix".equals(i.kind)
                    || b.startsWith("VL") || b.startsWith("PL")
                    || b.startsWith("RD") || b.startsWith("OLAK"))) {
            i.kind = "playlist";
            if (nz(i.playlistId).isEmpty()
                    && i.browseId.startsWith("VL")) {
                i.playlistId = i.browseId.substring(2);
            }
            return true;
        } else if (kind == 4 && !b.isEmpty()
                && ("podcast".equals(i.kind)
                    || b.startsWith("MPSP")
                    || "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"
                            .equals(i.pageType))) {
            i.kind = "podcast";
            return true;
        } else if (kind == 5 && !nz(i.videoId).isEmpty()
                && !isVideoSong(i)) {
            i.kind = "song"; // episode
            if (nz(i.musicVideoType).isEmpty()) {
                i.musicVideoType =
                        "MUSIC_VIDEO_TYPE_PODCAST_EPISODE";
            }
            return true;
        }
        return false;
    }

    /** Renderer hasil pencarian dari rak hasil saja, bukan
     *  item menu/terkait bersarang (H11). */
    private static List<JSONObject> searchRenderers(JSONObject root) {
        List<JSONObject> out = new ArrayList<>();
        if (root == null) return out;
        for (String key : new String[]{"musicShelfRenderer",
                "musicPlaylistShelfRenderer"}) {
            for (JSONObject shelf : findAll(root, key)) {
                addSearchRenderers(arr(shelf, "contents"), out);
            }
        }
        if (!out.isEmpty()) return out;
        return findAll(root, "musicResponsiveListItemRenderer");
    }

    /**
     * Parse + filter + dedupe renderer pencarian ke out (seen
     * dipertahankan antar halaman). Mengembalikan jumlah item
     * baru yang benar-benar ditambahkan.
     */
    private static int collectSearchItems(int kind,
            List<JSONObject> renderers, List<Item> out,
            Set<String> seen) {
        int added = 0;
        if (renderers == null) return 0;
        for (JSONObject r : renderers) {
            Item i = parseListItem(r);
            if (nz(i.title).isEmpty()) continue;
            if (!acceptSearchItem(kind, i)) continue;
            String key = gridItemKey(i);
            if (key.isEmpty() || !seen.add(key)) continue;
            out.add(sanitize(i));
            added++;
        }
        return added;
    }

    private static final String[] SEARCH_GROUP_NAMES = {
            "songs", "albums", "artists", "playlists",
            "podcasts", "episodes"};

    private static class SearchGroupResult {
        List<Item> items = new ArrayList<>();
        boolean failed = false, authExpired = false;
        String errorKind = "";
    }

    /** Satu grup pencarian: kosong sah dibedakan dari gagal. */
    private static SearchGroupResult searchGroupResult(
            int kind, String q) {
        SearchGroupResult out = new SearchGroupResult();
        InnerTube.YtmResult r = InnerTube.postYtmResult("search",
                payload("query", q, "params", SEARCH_PARAMS[kind]));
        if (!r.ok) {
            out.failed = true;
            out.authExpired = r.authExpired;
            out.errorKind = nz(r.errorKind);
            return out;
        }
        collectSearchItems(kind, searchRenderers(r.json),
                out.items, new HashSet<>());
        return out;
    }

    private static List<Item> searchGroup(int kind, String q) {
        return searchGroupResult(kind, q).items;
    }

    private static SearchResult buildSearchResult(
            List<SearchGroupResult> groups) {
        return buildSearchResult(groups, true);
    }

    private static SearchResult buildSearchResult(
            List<SearchGroupResult> groups,
            boolean pendingAsFailed) {
        List<List<Item>> items = new ArrayList<>();
        SearchResult out = new SearchResult();
        for (int k = 0; k < 6; k++) {
            SearchGroupResult g = groups != null && k < groups.size()
                    ? groups.get(k) : null;
            if (g == null) {
                items.add(new ArrayList<>());
                // Callback awal: grup belum tiba bukan gagal
                // timeout (mega Api#11).
                if (pendingAsFailed) {
                    out.failedGroups.add(SEARCH_GROUP_NAMES[k]);
                    if (out.errorKind.isEmpty()) {
                        out.errorKind = "timeout";
                    }
                }
                out.incomplete = true;
                continue;
            }
            items.add(g.items == null
                    ? new ArrayList<>() : g.items);
            if (g.failed) {
                out.failedGroups.add(SEARCH_GROUP_NAMES[k]);
                out.incomplete = true;
                out.authExpired |= g.authExpired;
                if (out.errorKind.isEmpty()) {
                    out.errorKind = g.errorKind;
                }
            }
        }
        out.sections = buildSearchSections(items);
        for (Section sec : out.sections) {
            sec.shelfKind = "search";
            if (out.incomplete) sec.incomplete = true;
            sec.authExpired = out.authExpired;
            if (nz(sec.errorKind).isEmpty()) {
                sec.errorKind = out.errorKind;
            }
        }
        // Semua grup gagal = gagal, bukan "tidak ada hasil".
        // Semua grup sukses tapi kosong = memang tidak ada.
        out.failed = out.failedGroups.size() >= 6;
        if (out.failed) out.incomplete = true;
        return out;
    }

    private static SearchResult searchGroupsResult(String query) {
        List<SearchGroupResult> groups = new ArrayList<>();
        for (int i = 0; i < 6; i++) groups.add(null);
        if (query == null || query.trim().isEmpty()) {
            SearchResult empty = new SearchResult();
            return empty;
        }
        final String q = trimWs(query);
        List<Callable<SearchGroupResult>> tasks = new ArrayList<>();
        for (int k = 0; k < SEARCH_PARAMS.length; k++) {
            final int kind = k;
            tasks.add(() -> searchGroupResult(kind, q));
        }
        List<SearchGroupResult> results = parallel(tasks, 15000);
        for (int k = 0; k < 6; k++) groups.set(k, results.get(k));
        return buildSearchResult(groups);
    }

    public static List<Item> searchSongsOnly(String query) {
        if (query == null || query.trim().isEmpty()) {
            return new ArrayList<>();
        }
        try {
            return searchGroup(0, query.trim());
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    /** Judul section Cari -> indeks grup SEARCH_PARAMS (-1: tidak dikenal). */
    private static int searchKindOfTitle(String sectionTitle) {
        String t = nz(sectionTitle).trim();
        // Judul internal Indonesia + alias bahasa lain
        // (tampilan diterjemahkan Lang; kontrak UI tetap).
        if ("Lagu".equalsIgnoreCase(t)
                || "Song".equalsIgnoreCase(t)
                || "Songs".equalsIgnoreCase(t)) return 0;
        if ("Album & Single".equalsIgnoreCase(t)
                || "Albums & Singles".equalsIgnoreCase(t)
                || "Album & Singles".equalsIgnoreCase(t)) return 1;
        if ("Artis".equalsIgnoreCase(t)
                || "Artist".equalsIgnoreCase(t)
                || "Artists".equalsIgnoreCase(t)) return 2;
        if ("Playlist".equalsIgnoreCase(t)
                || "Playlists".equalsIgnoreCase(t)) return 3;
        if ("Podcast".equalsIgnoreCase(t)
                || "Podcasts".equalsIgnoreCase(t)) return 4;
        if ("Episode".equalsIgnoreCase(t)
                || "Episodes".equalsIgnoreCase(t)) return 5;
        return -1;
    }

    /** Renderer list-item dari array contents/continuationItems. */
    private static void addSearchRenderers(JSONArray contents,
            List<JSONObject> out) {
        if (contents == null) return;
        for (int i = 0; i < contents.length(); i++) {
            JSONObject c = contents.optJSONObject(i);
            JSONObject r = c == null ? null
                    : obj(c, "musicResponsiveListItemRenderer");
            if (r != null) out.add(r);
        }
    }

    /**
     * Renderer halaman continuation pencarian. Format baru:
     * appendContinuationItemsAction.continuationItems; format
     * lama: musicShelfContinuation/musicPlaylistShelfContinuation
     * .contents; selain itu fallback semua list-item di respons
     * (mis. sectionListContinuation). Bila format baru/lama ada
     * tapi kosong, hasilnya kosong (pemanggil berhenti), bukan
     * fallback yang bisa mengulang halaman sebelumnya.
     */
    private static List<JSONObject> searchContinuationRenderers(
            JSONObject root) {
        List<JSONObject> out = new ArrayList<>();
        if (root == null) return out;
        List<JSONObject> appends = findAll(root,
                "appendContinuationItemsAction");
        if (!appends.isEmpty()) {
            for (JSONObject a : appends) {
                addSearchRenderers(arr(a, "continuationItems"), out);
            }
            return out;
        }
        List<JSONObject> shelves = findAll(root,
                "musicShelfContinuation");
        shelves.addAll(findAll(root,
                "musicPlaylistShelfContinuation"));
        if (!shelves.isEmpty()) {
            for (JSONObject sh : shelves) {
                addSearchRenderers(arr(sh, "contents"), out);
            }
            return out;
        }
        return findAll(root, "musicResponsiveListItemRenderer");
    }

    /** Token dari satu continuationItemRenderer ("" bila tidak ada). */
    private static String continuationItemToken(JSONObject cir) {
        JSONObject ep = cir == null ? null
                : obj(cir, "continuationEndpoint");
        JSONObject cmd = ep == null ? null
                : obj(ep, "continuationCommand");
        return cmd == null ? "" : str(cmd, "token");
    }

    /**
     * Token continuationItemRenderer terakhir di dalam node
     * (item continuation ada di akhir contents rak/append).
     */
    private static String lastContinuationItemToken(Object node) {
        List<JSONObject> cirs = new ArrayList<>();
        findAll(node, "continuationItemRenderer", cirs);
        String token = "";
        for (JSONObject cir : cirs) {
            String t = continuationItemToken(cir);
            if (!t.isEmpty()) token = t;
        }
        return token;
    }

    /** Token nextContinuationData pertama di dalam node. */
    private static String firstNextContinuationToken(Object node) {
        List<JSONObject> nexts = new ArrayList<>();
        findAll(node, "nextContinuationData", nexts);
        for (JSONObject n : nexts) {
            String t = str(n, "continuation");
            if (!t.isEmpty()) return t;
        }
        return "";
    }

    /**
     * Token halaman berikut pencarian: utamakan
     * continuationItemRenderer di append/rak pencarian, lalu
     * continuations nextContinuationData di rak, terakhir
     * pencarian menyeluruh (format lama). "" = tidak ada lagi.
     */
    private static String searchContinuationToken(JSONObject root) {
        if (root == null) return "";
        String[] scopes = {"appendContinuationItemsAction",
                "musicShelfRenderer", "musicPlaylistShelfRenderer",
                "musicShelfContinuation",
                "musicPlaylistShelfContinuation"};
        for (String key : scopes) {
            for (JSONObject scope : findAll(root, key)) {
                String t = lastContinuationItemToken(scope);
                if (!t.isEmpty()) return t;
            }
        }
        String t = lastContinuationItemToken(root);
        if (!t.isEmpty()) return t;
        for (String key : scopes) {
            for (JSONObject scope : findAll(root, key)) {
                t = firstNextContinuationToken(scope);
                if (!t.isEmpty()) return t;
            }
        }
        return firstNextContinuationToken(root);
    }

    private static String responseVisitorData(JSONObject root) {
        JSONObject rc = root == null ? null
                : obj(root, "responseContext");
        return rc == null ? "" : str(rc, "visitorData");
    }

    public static List<Item> searchSectionAll(String query,
                                              String sectionTitle) {
        return searchSectionAllResult(query, sectionTitle).items;
    }

    /**
     * SEMUA hasil satu section Cari + statusnya. Continuation
     * gagal/berulang/kosong padahal token masih ada/batas
     * halaman = incomplete (tidak di-cache final); halaman
     * pertama gagal = failed, dibedakan dari memang kosong.
     */
    public static GridResult searchSectionAllResult(
            String query, String sectionTitle) {
        final String q = trimWs(query);
        final int kind = searchKindOfTitle(sectionTitle);
        if (q.isEmpty() || kind < 0) {
            return new GridResult(new ArrayList<>(), false);
        }
        GridResult out = cachedPage(
                "search-all|" + kind + "|" + lower(q),
                2 * 60 * 1000L,
                () -> searchSectionAllUncached(kind, q),
                Api::copyGridResult,
                v -> v != null && !v.incomplete && !v.failed
                        && v.items != null && !v.items.isEmpty());
        if (out == null) {
            out = new GridResult(new ArrayList<>(), true);
            out.failed = true;
            out.errorKind = "network";
        }
        return out;
    }

    private static GridResult searchSectionAllUncached(int kind,
                                                       String q) {
        List<Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        InnerTube.YtmResult first = InnerTube.postYtmResult(
                "search", payload("query", q, "params",
                        SEARCH_PARAMS[kind]));
        if (!first.ok) {
            GridResult g = new GridResult(out, true);
            g.failed = true;
            g.authExpired = first.authExpired;
            g.errorKind = nz(first.errorKind);
            return g;
        }
        JSONObject root = first.json;
        collectSearchItems(kind, searchRenderers(root),
                out, seen);
        String token = searchContinuationToken(root);
        String visitorData = responseVisitorData(root);
        Set<String> usedTokens = new HashSet<>();
        boolean incomplete = false, authExpired = false;
        String errorKind = "";
        int page = 0;
        while (!token.isEmpty()) {
            if (page >= 40 || !usedTokens.add(token)) {
                incomplete = true;
                errorKind = "continuation";
                break;
            }
            page++;
            JSONObject p = payload("continuation", token);
            if (!visitorData.isEmpty()) {
                try { p.put("__visitorData", visitorData); }
                catch (Exception ignored) {}
            }
            InnerTube.YtmResult more =
                    InnerTube.postYtmResult("search", p);
            if (!more.ok) {
                incomplete = true;
                authExpired = more.authExpired;
                errorKind = nz(more.errorKind);
                break;
            }
            int added = collectSearchItems(kind,
                    searchContinuationRenderers(more.json),
                    out, seen);
            String nextToken = searchContinuationToken(more.json);
            String vd = responseVisitorData(more.json);
            if (!vd.isEmpty()) visitorData = vd;
            if (nextToken.equals(token)) {
                incomplete = true;
                errorKind = "continuation";
                break;
            }
            token = nextToken;
        }
        GridResult g = new GridResult(out, incomplete);
        g.authExpired = authExpired;
        g.errorKind = errorKind;
        g.failed = out.isEmpty() && incomplete;
        return g;
    }

    public static List<Section> search(String q) {
        return searchResult(q).sections;
    }

    /**
     * Pencarian enam grup + status per grup (P13). Hanya
     * hasil lengkap (semua grup sukses) yang di-cache;
     * sebagian gagal = incomplete + failedGroups terisi
     * supaya UI menampilkan coba lagi untuk grup itu.
     */
    public static SearchResult searchResult(String q) {
        String query = trimWs(q);
        if (query.isEmpty()) return new SearchResult();
        SearchResult out = cachedPage(
                "search|" + lower(query),
                2 * 60 * 1000L,
                () -> searchGroupsResult(query),
                Api::copySearchResult,
                v -> v != null && !v.incomplete && !v.failed
                        && v.sections != null
                        && !v.sections.isEmpty());
        if (out == null) {
            out = new SearchResult();
            out.incomplete = true;
            out.failed = true;
            out.errorKind = "network";
        }
        return out;
    }

    private static List<Section> buildSearchSections(
            List<List<Item>> g) {
        List<Section> out = new ArrayList<>();
        addSearchSection(out, "Lagu", g.get(0));
        addSearchSection(out, "Album & Single", g.get(1));
        addSearchSection(out, "Artis", g.get(2));
        addSearchSection(out, "Playlist", g.get(3));
        addSearchSection(out, "Podcast", g.get(4));
        addSearchSection(out, "Episode", g.get(5));
        return out;
    }

    private static class SearchPart {
        final int kind;
        final SearchGroupResult result;
        SearchPart(int kind, SearchGroupResult result) {
            this.kind = kind;
            this.result = result;
        }
    }

    public static void searchProgressive(
            String q, BiConsumer<List<Section>, Boolean> cb) {
        searchProgressiveResult(q, (result, done) -> {
            if (cb != null) cb.accept(result.sections, done);
        });
    }

    /**
     * Pencarian progresif + status: callback awal selalu
     * incomplete; callback akhir menyebut grup yang gagal/
     * timeout. Hasil sebagian tidak masuk cache.
     */
    public static void searchProgressiveResult(
            String q, BiConsumer<SearchResult, Boolean> cb) {
        String query = trimWs(q);
        if (query.isEmpty()) {
            if (cb != null) cb.accept(new SearchResult(), true);
            return;
        }
        String fullKey = pageKey("search|" + lower(query));
        SearchResult hit = pageCacheGet(fullKey,
                Api::copySearchResult);
        if (hit != null) {
            if (cb != null) cb.accept(hit, true);
            return;
        }
        // Dedupe in-flight (mega10): pencarian sama yang
        // bersamaan bergabung, tidak menembak 6 grup dobel.
        PageLoad mine = new PageLoad();
        PageLoad existing = PAGE_INFLIGHT.putIfAbsent(
                fullKey, mine);
        if (existing != null) {
            SearchResult joined = null;
            try {
                existing.done.await();
                if (existing.value instanceof SearchResult) {
                    joined = copySearchResult(
                            (SearchResult) existing.value);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (joined == null) {
                joined = pageCacheGet(fullKey,
                        Api::copySearchResult);
            }
            if (joined == null) {
                joined = new SearchResult();
                joined.incomplete = true;
                joined.failed = true;
                joined.errorKind = "empty";
            }
            if (cb != null) {
                try { cb.accept(joined, true); }
                catch (Throwable ignored) {}
            }
            return;
        }
        try {
        List<SearchGroupResult> groups = new ArrayList<>();
        for (int i = 0; i < 6; i++) groups.add(null);
        CompletionService<SearchPart> done =
                new ExecutorCompletionService<>(PARALLEL_POOL);
        List<Future<SearchPart>> futures = new ArrayList<>();
        for (int k = 0; k < SEARCH_PARAMS.length; k++) {
            final int kind = k;
            futures.add(done.submit(() -> new SearchPart(kind,
                    searchGroupResult(kind, query))));
        }
        long deadline = System.currentTimeMillis() + 15000;
        int remaining = futures.size();
        while (remaining > 0) {
            long wait = deadline - System.currentTimeMillis();
            if (wait <= 0) break;
            Future<SearchPart> f;
            try {
                f = done.poll(wait, TimeUnit.MILLISECONDS);
            } catch (Throwable t) {
                break;
            }
            if (f == null) break;
            // remaining berkurang TEPAT sekali per tugas
            // selesai (mega7#1), termasuk bila get/callback
            // melempar.
            remaining--;
            try {
                SearchPart part = f.get();
                if (part != null) groups.set(part.kind, part.result);
            } catch (Throwable ignored) {}
            if (remaining > 0 && cb != null) {
                try {
                    SearchResult partial =
                            buildSearchResult(groups, false);
                    partial.incomplete = true;
                    if (!partial.sections.isEmpty()) {
                        cb.accept(partial, false);
                    }
                } catch (Throwable ignored) {}
            }
        }
        for (Future<SearchPart> f : futures) {
            if (!f.isDone()) f.cancel(true);
        }
        SearchResult out = buildSearchResult(groups);
        if (!out.incomplete && !out.failed
                && !out.sections.isEmpty()) {
            pageCachePut(fullKey, out, 2 * 60 * 1000L,
                    Api::copySearchResult);
        }
        mine.value = out;
        if (cb != null) {
            try { cb.accept(out, true); } catch (Throwable ignored) {}
        }
        } finally {
            PAGE_INFLIGHT.remove(fullKey, mine);
            mine.done.countDown();
        }
    }

    private static void addSearchSection(List<Section> out, String title,
                                         List<Item> items) {
        if (items == null || items.isEmpty()) return;
        out.add(new Section(title, "", new ArrayList<>(items)));
    }

    // ---- Detail (openBrowse/headerInfo/continuation/renderBrowse data) --------

    private static class Header {
        String title = "", subtitle = "", second = "", description = "";
        String thumbnail = "", strapline = "", straplineArtistId = "";
    }

    /** Nama artis header/item bersih dari teks pemutaran. */
    private static String cleanArtistName(String name,
            String artistId) {
        return InnerTube.cleanArtistText(nz(name), nz(artistId));
    }

    /**
     * Fallback metadata lagu Album/EP/Single dari header.
     * Artis kosong (mis. kolom lagu hanya jumlah
     * pemutaran) diisi artis album; album kosong diisi
     * judul album. Bentuk ambigu "pemutaran • nama album"
     * yang parser baca sebagai artis=nama album juga
     * dibetulkan di sini karena konteks halamannya jelas.
     */
    private static void applyAlbumFallback(Item i,
            String albumTitle, String albumArtist,
            String albumArtistId, String albumId) {
        if (i == null || !"song".equals(i.kind)) return;
        sanitize(i);
        String album = nz(albumTitle).trim();
        String artist = cleanArtistName(albumArtist,
                albumArtistId);
        if (!album.isEmpty() && !artist.isEmpty()
                && !artist.equalsIgnoreCase(album)
                && nz(i.artist).equalsIgnoreCase(album)) {
            i.album = album;
            if (!nz(albumId).isEmpty()) i.albumId = albumId;
            i.artist = artist;
            if (!nz(albumArtistId).isEmpty()) {
                i.artistId = albumArtistId;
            }
            i.displayArtist = artist;
        }
        if (nz(i.artist).isEmpty() && !artist.isEmpty()) {
            i.artist = artist;
            if (!nz(albumArtistId).isEmpty()) {
                i.artistId = albumArtistId;
            }
            if (nz(i.displayArtist).isEmpty()) {
                i.displayArtist = artist;
            }
        }
        if (nz(i.album).isEmpty() && !album.isEmpty()) {
            i.album = album;
            if (!nz(albumId).isEmpty()) i.albumId = albumId;
        }
        sanitize(i);
    }

    /** Fallback lagu halaman artis dari nama artis header. */
    private static void applyArtistFallback(Item i,
            String artistName, String artistId) {
        if (i == null || !"song".equals(i.kind)) return;
        sanitize(i);
        String artist = cleanArtistName(artistName, artistId);
        if (!artist.isEmpty()
                && (nz(i.artist).isEmpty()
                    || (!nz(i.album).isEmpty()
                        && nz(i.artist).equalsIgnoreCase(
                                i.album)
                        && !artist.equalsIgnoreCase(i.album)))) {
            i.artist = artist;
            if (!nz(artistId).isEmpty()) i.artistId = artistId;
            i.displayArtist = artist;
        }
        sanitize(i);
    }

    private static JSONObject firstHeader(JSONObject root) {
        // Header pertama urutan dokumen, bukan urutan jenis
        // renderer (E3), dan bukan header di dalam menu.
        List<JSONObject> found = new ArrayList<>();
        firstHeader(root, found, 0);
        return found.isEmpty() ? null : found.get(0);
    }

    private static void firstHeader(Object node,
                                    List<JSONObject> out,
                                    int depth) {
        if (!out.isEmpty() || depth > 32 || node == null) return;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length() && out.isEmpty(); i++) {
                firstHeader(a.opt(i), out, depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        for (String k : new String[]{
                "musicResponsiveHeaderRenderer",
                "musicDetailHeaderRenderer",
                "musicImmersiveHeaderRenderer"}) {
            JSONObject h = obj(o, k);
            if (h != null) {
                out.add(h);
                return;
            }
        }
        Iterator<String> it = o.keys();
        while (it.hasNext() && out.isEmpty()) {
            String k = it.next();
            if (k.contains("menu") || k.contains("Menu")) {
                continue;
            }
            firstHeader(o.opt(k), out, depth + 1);
        }
    }

    private static Header headerInfo(JSONObject root) {
        if (root == null) return null;
        JSONObject h = firstHeader(root);
        if (h == null) return null;
        Header head = new Header();
        head.title = runsText(obj(h, "title"));
        head.subtitle = runsText(obj(h, "subtitle"));
        head.second = runsText(obj(h, "secondSubtitle"));
        JSONObject straplineObj = obj(h, "straplineTextOne");
        if (straplineObj == null
                || runsText(straplineObj).trim().isEmpty()) {
            straplineObj = obj(h, "strapline");
        }
        head.strapline = runsText(straplineObj);
        JSONArray straplineRuns = straplineObj == null ? null
                : arr(straplineObj, "runs");
        if (straplineRuns != null) {
            for (int i = 0; i < straplineRuns.length(); i++) {
                JSONObject r = straplineRuns.optJSONObject(i);
                if (r == null) continue;
                Nav info = navInfo(obj(r,
                        "navigationEndpoint"));
                if ("MUSIC_PAGE_TYPE_ARTIST"
                        .equals(info.pageType)
                        && !info.browseId.isEmpty()) {
                    head.straplineArtistId = info.browseId;
                    break;
                }
            }
        }
        head.strapline = cleanArtistName(head.strapline,
                head.straplineArtistId);
        // v1.7.2: album/artist About lives nested in
        // description.musicDescriptionShelfRenderer.description
        // (probe DRIP) - plain runsText(description) was empty,
        // so About never showed.
        JSONObject desc = obj(h, "description");
        head.description = runsText(desc);
        if (head.description.isEmpty() && desc != null) {
            JSONObject shelf = obj(desc, "musicDescriptionShelfRenderer");
            if (shelf != null) {
                head.description = runsText(obj(shelf, "description"));
            }
        }
        if (head.description.isEmpty()) {
            List<JSONObject> ds = findAll(root,
                    "musicDescriptionShelfRenderer");
            if (!ds.isEmpty()) {
                head.description = runsText(obj(ds.get(0), "description"));
            }
        }
        if (head.subtitle.isEmpty()) {
            // monthlyListenerCount header artis (P7).
            head.subtitle = textField(h, "monthlyListenerCount");
        }
        head.thumbnail = thumbOf(h);
        return head;
    }

    /** Long playlists (incl. Musik yang Disukai) continue in stages. */
    // v1.6.9 (Denny): lagu playlist di atas 100 tidak keluar.
    // Akar terbukti probe: format continuation server berubah --
    // token sekarang di item terakhir contents
    // (continuationItemRenderer...continuationCommand.token),
    // hasil halaman berikut di
    // onResponseReceivedActions[0].appendContinuationItemsAction
    // .continuationItems. Format lama tetap diterima fallback.
    private static String playlistContToken(JSONArray contents,
                                            JSONObject shelf) {
        if (contents != null && contents.length() > 0) {
            JSONObject last = contents.optJSONObject(
                    contents.length() - 1);
            JSONObject cir = last == null ? null
                    : obj(last, "continuationItemRenderer");
            JSONObject ep = cir == null ? null
                    : obj(cir, "continuationEndpoint");
            JSONObject cmd = ep == null ? null
                    : obj(ep, "continuationCommand");
            String tok = cmd == null ? "" : str(cmd, "token");
            if (!tok.isEmpty()) return tok;
        }
        JSONArray conts = shelf == null ? null
                : arr(shelf, "continuations");
        JSONObject first = conts == null || conts.length() == 0
                ? null : conts.optJSONObject(0);
        JSONObject next = first == null ? null
                : obj(first, "nextContinuationData");
        return next == null ? "" : str(next, "continuation");
    }

    private static boolean isContinuationItem(Object item) {
        return item instanceof JSONObject
                && ((JSONObject) item).has("continuationItemRenderer");
    }

    /** Status continuation playlist/podcast. */
    private static class ContinuationStatus {
        boolean incomplete = false, authExpired = false;
        String errorKind = "";
        int pages = 0, added = 0, containers = 0;
        String kinds = "";
    }

    private static ContinuationStatus loadPlaylistContinuation(
            JSONObject root) {
        return loadPlaylistContinuation(root, null);
    }

    /** Continuation semua rak daftar paralel (halaman
     *  satu rak tetap berurutan karena tokennya), plus
     *  wadah carousel/grid/generic utama bila rak daftar
     *  tidak berisi lagu (playlist mix carousel dulu
     *  terpotong di halaman pertama). Rak rekomendasi
     *  tidak diikuti continuation-nya. */
    private static final Object CONTINUATION_LOCK =
            new Object();

    private static ContinuationStatus loadPlaylistContinuation(
            JSONObject root, List<Section> parsed) {
        return loadPlaylistContinuation(root, parsed, null);
    }

    private static ContinuationStatus loadPlaylistContinuation(
            JSONObject root, List<Section> parsed,
            Runnable progress) {
        ContinuationStatus status = new ContinuationStatus();
        try {
            List<JSONObject> shelves = new ArrayList<>();
            List<String> keys = new ArrayList<>();
            for (JSONObject sh : findAll(root,
                    "musicPlaylistShelfRenderer")) {
                shelves.add(sh); keys.add("contents");
            }
            for (JSONObject sh : findAll(root,
                    "musicShelfRenderer")) {
                shelves.add(sh); keys.add("contents");
            }
            List<Section> known = parsed != null ? parsed
                    : parseShelves(root);
            boolean listHasSongs = false;
            for (Section sh : known) {
                if (!"shelf".equals(sh.shelfKind)
                        && !"playlistShelf"
                                .equals(sh.shelfKind)) {
                    continue;
                }
                for (Item i : sh.items) {
                    if ("song".equals(i.kind)
                            && !nz(i.videoId).isEmpty()) {
                        listHasSongs = true;
                    }
                }
            }
            if (!listHasSongs) {
                JSONObject generic = mainGenericContainer(root);
                if (generic != null) {
                    shelves.add(generic);
                    keys.add(arr(generic, "contents") != null
                            ? "contents" : "items");
                }
            }
            status.containers = shelves.size();
            if (shelves.isEmpty()) return status;
            String visitorData = responseVisitorData(root);
            List<Callable<ContinuationStatus>> tasks =
                    new ArrayList<>();
            for (int i = 0; i < shelves.size(); i++) {
                final JSONObject shelf = shelves.get(i);
                final String key = keys.get(i);
                tasks.add(() -> {
                    ContinuationStatus one =
                            new ContinuationStatus();
                    loadShelfContinuation(shelf, key,
                            visitorData, one, progress);
                    return one;
                });
            }
            for (ContinuationStatus one
                    : parallel(tasks, 90000)) {
                if (one == null) {
                    status.incomplete = true;
                    if (status.errorKind.isEmpty()) {
                        status.errorKind = "continuation";
                    }
                    continue;
                }
                status.incomplete |= one.incomplete;
                status.authExpired |= one.authExpired;
                if (status.errorKind.isEmpty()) {
                    status.errorKind = one.errorKind;
                }
                status.pages += one.pages;
                status.added += one.added;
            }
        } catch (Throwable t) {
            status.incomplete = true;
            if (status.errorKind.isEmpty()) {
                status.errorKind = "network";
            }
        }
        return status;
    }

    /** Wadah carousel/grid/generic pertama yang isinya
     *  mayoritas lagu dan bukan rekomendasi/video. */
    private static JSONObject mainGenericContainer(
            JSONObject root) {
        List<JSONObject> candidates = new ArrayList<>();
        candidates.addAll(findAll(root,
                "musicCarouselShelfRenderer"));
        candidates.addAll(findAll(root,
                "musicImmersiveCarouselShelfRenderer"));
        candidates.addAll(findAll(root, "gridRenderer"));
        collectGenericContainers(root, candidates, 0);
        for (JSONObject c : candidates) {
            String title = runsText(obj(c, "title"));
            if (title.isEmpty()) {
                JSONObject header = obj(c, "header");
                if (header != null) {
                    for (String hk : new String[]{
                            "musicCarouselShelfBasicHeaderRenderer",
                            "gridHeaderRenderer"}) {
                        JSONObject hr = obj(header, hk);
                        if (hr != null) {
                            title = runsText(obj(hr, "title"));
                        }
                    }
                }
            }
            if (RECOMMEND_SHELF_RE.matcher(title).find()
                    || isVideoShelfTitle(title)) {
                continue;
            }
            List<Item> items = arr(c, "contents") != null
                    ? shelfItems(c) : gridItems(c);
            int songs = 0;
            for (Item i : items) {
                if ("song".equals(i.kind)
                        && !nz(i.videoId).isEmpty()) songs++;
            }
            if (songs > 0 && songs * 2 >= items.size()) {
                return c;
            }
        }
        return null;
    }

    private static void collectGenericContainers(Object node,
            List<JSONObject> out, int depth) {
        if (depth > 24 || node == null || out.size() > 64) {
            return;
        }
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                collectGenericContainers(a.opt(i), out,
                        depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            String k = it.next();
            if (k.contains("menu") || k.contains("Menu")) {
                continue;
            }
            JSONObject v = o.optJSONObject(k);
            if (v == null) continue;
            if (k.endsWith("Renderer")
                    && (arr(v, "contents") != null
                        || arr(v, "items") != null)
                    && !out.contains(v)) {
                out.add(v);
            }
            collectGenericContainers(v, out, depth + 1);
        }
    }

    private static String loadShelfContinuation(JSONObject shelf,
            String visitorData, ContinuationStatus status) {
        return loadShelfContinuation(shelf, "contents",
                visitorData, status);
    }

    private static String loadShelfContinuation(JSONObject shelf,
            String itemsKey, String visitorData,
            ContinuationStatus status) {
        return loadShelfContinuation(shelf, itemsKey,
                visitorData, status, null);
    }

    private static String loadShelfContinuation(JSONObject shelf,
            String itemsKey, String visitorData,
            ContinuationStatus status, Runnable progress) {
        try {
            return loadShelfContinuationInner(shelf, itemsKey,
                    visitorData, status, progress);
        } catch (Throwable t) {
            status.incomplete = true;
            if (status.errorKind.isEmpty()) {
                status.errorKind = "network";
            }
            return visitorData;
        }
    }

    /** Kunci dedupe continuation ringkas: identitas
     *  struktural item, bukan JSON utuh per item
     *  (kuadratik di playlist ribuan lagu). Duplikat sah
     *  berbeda setVideoId tetap masuk. */
    private static String continuationItemKey(Object it) {
        if (it instanceof JSONObject) {
            Item item = parseShelfItem((JSONObject) it);
            if (item != null && (!nz(item.setVideoId).isEmpty()
                    || !nz(item.videoId).isEmpty()
                    || !nz(item.browseId).isEmpty()
                    || !nz(item.playlistId).isEmpty())) {
                return joinKey(item.kind, item.setVideoId,
                        item.videoId, item.browseId,
                        item.playlistId, item.params,
                        item.title);
            }
        }
        return String.valueOf(it);
    }

    private static String loadShelfContinuationInner(
            JSONObject shelf, String itemsKey,
            String visitorData,
            ContinuationStatus status,
            Runnable progress) throws Exception {
        Set<String> usedTokens = new HashSet<>();
        Set<String> seenItems = new HashSet<>();
        JSONArray initial = arr(shelf, itemsKey);
        if (initial != null) {
            for (int i = 0; i < initial.length(); i++) {
                Object it = initial.opt(i);
                if (!isContinuationItem(it)) {
                    seenItems.add(continuationItemKey(it));
                }
            }
        }
        for (int page = 0; ; page++) {
            JSONArray contents = arr(shelf, itemsKey);
            String cont = playlistContToken(contents, shelf);
            if (cont.isEmpty()) break;
            if (page >= 50 || !usedTokens.add(cont)) {
                status.incomplete = true;
                status.errorKind = "continuation";
                break;
            }
            JSONObject payload = payload("continuation", cont);
            if (!visitorData.isEmpty()) {
                try {
                    payload.put("__visitorData", visitorData);
                } catch (Exception ignored) {}
            }
            RootResult moreResult = browsePostRetry(payload);
            if (moreResult.failed) {
                status.incomplete = true;
                status.authExpired = moreResult.authExpired;
                status.errorKind = nz(moreResult.errorKind);
                break;
            }
            JSONObject more = moreResult.root;
            String vd = responseVisitorData(more);
            if (!vd.isEmpty()) visitorData = vd;
            // Semua append action, bukan yang pertama saja.
            JSONArray moreContents = new JSONArray();
            JSONObject contShelf = null;
            JSONArray actions = arr(more,
                    "onResponseReceivedActions");
            if (actions != null) {
                for (int i = 0; i < actions.length(); i++) {
                    JSONObject a = actions.optJSONObject(i);
                    JSONObject append = a == null ? null
                            : obj(a,
                                "appendContinuationItemsAction");
                    JSONArray items = append == null ? null
                            : arr(append, "continuationItems");
                    if (items != null) {
                        for (int j = 0; j < items.length(); j++) {
                            moreContents.put(items.opt(j));
                        }
                    }
                }
            }
            if (moreContents.length() == 0) {
                List<JSONObject> contShelves = findAll(more,
                        "musicPlaylistShelfContinuation");
                if (contShelves.isEmpty()) {
                    contShelves = findAll(more,
                            "musicShelfContinuation");
                }
                if (contShelves.isEmpty()) {
                    contShelves = findAll(more,
                            "gridContinuation");
                }
                if (contShelves.isEmpty()) {
                    contShelves = findAll(more,
                            "musicCarouselShelfContinuation");
                }
                for (JSONObject cs : contShelves) {
                    JSONArray items = arr(cs, "contents");
                    if (items == null) items = arr(cs, "items");
                    if (items != null) {
                        for (int j = 0; j < items.length(); j++) {
                            moreContents.put(items.opt(j));
                        }
                    }
                    if (contShelf == null) contShelf = cs;
                }
            }
            if (moreContents.length() == 0) {
                status.incomplete = true;
                status.errorKind = "continuation";
                break;
            }
            JSONArray merged = new JSONArray();
            if (contents != null) {
                for (int i = 0; i < contents.length(); i++) {
                    Object it = contents.opt(i);
                    if (!isContinuationItem(it)) merged.put(it);
                }
            }
            int added = 0;
            for (int i = 0; i < moreContents.length(); i++) {
                Object it = moreContents.opt(i);
                if (isContinuationItem(it)) {
                    merged.put(it);
                    continue;
                }
                // Halaman sama token baru (H7): entri yang
                // persis sama tidak diulang 50 halaman.
                // Duplikat sah playlist berbeda setVideoId,
                // jadi JSON-nya berbeda dan tetap masuk.
                if (!seenItems.add(continuationItemKey(it))) {
                    continue;
                }
                merged.put(it);
                added++;
            }
            synchronized (CONTINUATION_LOCK) {
                shelf.put(itemsKey, merged);
                if (contShelf != null) {
                    Object nextConts =
                            contShelf.opt("continuations");
                    if (nextConts == null
                            || nextConts == JSONObject.NULL) {
                        shelf.remove("continuations");
                    } else {
                        shelf.put("continuations", nextConts);
                    }
                } else {
                    shelf.remove("continuations");
                }
            }
            status.pages++;
            status.added += added;
            if (progress != null && added > 0) {
                try { progress.run(); }
                catch (Throwable ignored) {}
            }
            if (added == 0) {
                String next = playlistContToken(
                        arr(shelf, itemsKey), shelf);
                if (next.isEmpty()) break;
                // Token maju walau halaman duplikat: lanjut,
                // usedTokens/cap menjaga loop.
                continue;
            }
        }
        JSONArray contents = arr(shelf, itemsKey);
        if (contents != null && contents.length() > 0) {
            JSONArray cleaned = new JSONArray();
            boolean anyCont = false;
            for (int i = 0; i < contents.length(); i++) {
                Object it = contents.opt(i);
                if (isContinuationItem(it)) {
                    anyCont = true;
                } else {
                    cleaned.put(it);
                }
            }
            if (anyCont) {
                synchronized (CONTINUATION_LOCK) {
                    shelf.put(itemsKey, cleaned);
                }
            }
        }
        return visitorData;
    }

    private static List<Item> songsOf(List<Section> shelves) {
        return songsOf(shelves, true);
    }

    /** dedupe=false untuk playlist/album: lagu sama yang
     *  memang muncul dua kali tetap dua kali (P8). */
    private static List<Item> songsOf(List<Section> shelves,
                                      boolean dedupe) {
        List<Item> songs = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Section sh : shelves) {
            for (Item i : sh.items) {
                if (!"song".equals(i.kind)
                        || nz(i.videoId).isEmpty()) continue;
                if (dedupe && !seen.add(i.videoId)) continue;
                songs.add(i);
            }
        }
        return songs;
    }

    /** Judul rak rekomendasi (bukan isi playlist/album):
     *  lagunya tidak ikut daftar utama Putar/Acak. */
    private static final Pattern RECOMMEND_SHELF_RE =
            Pattern.compile("mungkin anda suka|you might also like|"
                    + "recommended|rekomendasi|related|serupa|"
                    + "similar|fans also|penggemar juga|"
                    + "more like|lagu terkait",
                    Pattern.CASE_INSENSITIVE);

    /** Indeks rak daftar utama: rak daftar
     *  (shelf/playlistShelf) bila berisi lagu; bila tidak
     *  ada, rak carousel/grid/generic lagu pertama yang
     *  bukan rekomendasi/video (playlist mix bisa datang
     *  sebagai carousel kartu lagu, dulu lagunya tidak
     *  keluar sama sekali). */
    private static List<Integer> mainShelfIndices(
            List<Section> shelves) {
        List<Integer> main = new ArrayList<>();
        if (shelves == null) return main;
        for (int i = 0; i < shelves.size(); i++) {
            Section sh = shelves.get(i);
            if (sh == null) continue;
            if ("shelf".equals(sh.shelfKind)
                    || "playlistShelf".equals(sh.shelfKind)) {
                main.add(i);
            }
        }
        if (!songsOfIndices(shelves, main).isEmpty()) {
            return main;
        }
        main.clear();
        for (int i = 0; i < shelves.size(); i++) {
            Section sh = shelves.get(i);
            if (sh == null || sh.videoShelf
                    || RECOMMEND_SHELF_RE.matcher(nz(sh.title))
                            .find()) {
                continue;
            }
            int songs = 0;
            for (Item item : sh.items) {
                if ("song".equals(item.kind)
                        && !nz(item.videoId).isEmpty()) songs++;
            }
            if (songs > 0 && songs * 2 >= sh.items.size()) {
                main.add(i);
                return main;
            }
        }
        return main;
    }

    private static List<Item> songsOfIndices(
            List<Section> shelves, List<Integer> indices) {
        List<Section> picked = new ArrayList<>();
        for (int i : indices) {
            if (i >= 0 && i < shelves.size()) {
                picked.add(shelves.get(i));
            }
        }
        return songsOf(picked, false);
    }

    /** Lagu daftar utama album/playlist (H9): rak daftar
     *  didahulukan, bukan rak rekomendasi carousel/grid
     *  "Mungkin Anda suka". Tanpa rak daftar berisi lagu,
     *  rak carousel/grid lagu pertama jadi daftar utama
     *  (playlist mix), bukan kosong. */
    private static List<Item> mainSongs(List<Section> shelves) {
        if (shelves == null || shelves.isEmpty()) {
            return new ArrayList<>();
        }
        List<Integer> main = mainShelfIndices(shelves);
        if (!main.isEmpty()) return songsOfIndices(shelves, main);
        return songsOf(shelves, false);
    }

    private static final Pattern TOP_SONGS_RE =
            Pattern.compile("teratas|top songs", Pattern.CASE_INSENSITIVE);
    private static final Pattern VIDEO_SHELF_RE = Pattern.compile(
            "^video$|video musik|music videos", Pattern.CASE_INSENSITIVE);
    private static final Pattern RILIS_UNTUKMU_RE = Pattern.compile(
            "rilis untuk (anda|kamu)|rilis untukmu|new releases for you",
            Pattern.CASE_INSENSITIVE);

    /**
     * v1.7.0 (Denny): artist first section is Top songs, audio only.
     * The "Lagu teratas" shelf only carries 5 rows; its bottom/title
     * endpoint is the full top-songs playlist (official audio), so
     * fetch that (cap 20 for the 4-row swipe pages) and swap any
     * video track to ATV. Falls back to the shelf rows themselves.
     */
    /**
     * Rak lagu teratas artis secara struktural (P24, bahasa
     * konten apa pun): rak daftar (musicShelfRenderer) berisi
     * lagu dengan alamat lanjutan playlist. Judul id/en hanya
     * sinyal tambahan, bukan satu-satunya.
     */
    private static boolean isArtistTopSongsShelf(Section sh) {
        if (sh == null || sh.items == null || sh.items.isEmpty()) {
            return false;
        }
        int songs = 0;
        for (Item i : sh.items) {
            if ("song".equals(i.kind)
                    && !nz(i.videoId).isEmpty()) songs++;
        }
        if (songs == 0 || songs * 2 < sh.items.size()) return false;
        if (TOP_SONGS_RE.matcher(nz(sh.title)).find()) return true;
        return "shelf".equals(sh.shelfKind)
                && !nz(sh.moreBrowseId).isEmpty();
    }

    private static int artistTopSongsIndex(List<Section> shelves) {
        // Judul lagu teratas menang atas rak struktural lain
        // seperti Diskografi (E18).
        for (int i = 0; i < shelves.size(); i++) {
            Section sh = shelves.get(i);
            if (TOP_SONGS_RE.matcher(nz(sh.title)).find()
                    && isArtistTopSongsShelf(sh)) {
                return i;
            }
        }
        for (int i = 0; i < shelves.size(); i++) {
            if (isArtistTopSongsShelf(shelves.get(i))) return i;
        }
        // Cadangan struktural: rak daftar lagu pertama.
        for (int i = 0; i < shelves.size(); i++) {
            Section sh = shelves.get(i);
            if (!"shelf".equals(sh.shelfKind)) continue;
            for (Item item : sh.items) {
                if ("song".equals(item.kind)) return i;
            }
        }
        return -1;
    }

    private static boolean isArtistVideoShelf(Section sh) {
        if (sh == null) return false;
        if (isArtistTopSongsShelf(sh)) return false;
        if (isReleaseShelf(sh)
                && !isVideoShelfTitle(sh.title)) return false;
        if (sh.videoShelf) return true;
        return VIDEO_SHELF_RE.matcher(nz(sh.title).trim()).find()
                && !"shelf".equals(sh.shelfKind);
    }

    private static class TopSongsResult {
        List<Item> songs = new ArrayList<>();
        boolean incomplete = false;
        int dropped = 0;
    }

    private static TopSongsResult artistTopSongsResult(
            JSONObject root, List<Section> shelves,
            String artistName) {
        TopSongsResult out = new TopSongsResult();
        try {
            int idx = artistTopSongsIndex(shelves);
            Section topShelf = idx >= 0 ? shelves.get(idx) : null;
            String browseId = topShelf == null ? ""
                    : nz(topShelf.moreBrowseId);
            String params = topShelf == null ? ""
                    : nz(topShelf.moreParams);
            if (browseId.isEmpty() && root != null) {
                // Cadangan: bottomEndpoint rak daftar pertama
                // yang berisi lagu (struktural, tanpa judul).
                for (JSONObject sh : findAll(root,
                        "musicShelfRenderer")) {
                    Nav nav = shelfMoreNav(sh, null);
                    if (!nav.browseId.isEmpty()) {
                        browseId = nav.browseId;
                        params = nav.params;
                        break;
                    }
                }
            }
            if (!browseId.isEmpty()) {
                RootResult page = browseResult(browseId, params);
                if (page.failed) {
                    out.incomplete = true;
                } else {
                    List<Item> all = songsOf(
                            parseShelves(page.root));
                    for (Item i : all) {
                        applyArtistFallback(i, artistName, "");
                    }
                    if (all.size() > 24) {
                        all = new ArrayList<>(all.subList(0, 24));
                    }
                    // Akun dulu untuk semua, jalur penuh
                    // hanya yang gagal: Top songs tidak
                    // menunggu akun+anonim berurutan per lagu.
                    SwapResult swapped = swapVideoSongsResult(
                            all, false, null, true, 20000L);
                    out.dropped = swapped.dropped;
                    out.incomplete = swapped.incomplete;
                    List<Item> top = swapped.items;
                    if (top.size() > 20) {
                        top = new ArrayList<>(top.subList(0, 20));
                    }
                    if (top.size() >= 4) {
                        out.songs = top;
                        return out;
                    }
                    out.incomplete = true;
                }
            }
        } catch (Throwable t) {
            out.incomplete = true;
        }
        int idx = artistTopSongsIndex(shelves);
        if (idx >= 0) {
            List<Item> top = new ArrayList<>();
            for (Item i : shelves.get(idx).items) {
                if ("song".equals(i.kind)
                        && !nz(i.videoId).isEmpty()
                        && !isVideoSong(i)) top.add(i);
                if (top.size() >= 20) break;
            }
            out.songs = top;
        }
        return out;
    }

    private static List<Item> artistTopSongs(JSONObject root,
                                             List<Section> shelves,
                                             String artistName) {
        return artistTopSongsResult(root, shelves, artistName).songs;
    }

    /** Salinan awal halaman artis untuk tampil bertahap:
     *  section apa adanya, lagu video disaring keluar
     *  (audio saja; versi audio resminya menyusul di
     *  hasil akhir). */
    private static Detail earlyArtistDetail(
            Item item, Header head, String headTitle,
            String headArtist, String cover,
            List<Section> shelves) {
        Detail d = new Detail();
        d.kind = "artist";
        d.title = headTitle;
        String sub = "";
        if (head != null) {
            if (!head.subtitle.isEmpty()) sub = head.subtitle;
            if (!head.second.isEmpty()) {
                sub = sub.isEmpty() ? head.second
                        : sub + "\n" + head.second;
            }
        }
        d.subtitle = sub.isEmpty() ? nz(item.subtitle) : sub;
        d.thumbnail = cover;
        d.description = head == null ? "" : head.description;
        d.artist = cleanArtistName(headArtist,
                nz(item.browseId));
        d.browseId = nz(item.browseId);
        d.playlistId = nz(item.playlistId);
        for (Section sh : shelves) {
            Section c = copySection(sh);
            // Episode podcast bukan video; lagu video
            // disaring, tetapi kartu rilisan Single/EP/
            // Album berbentuk lagu benih tetap tampil
            // sejak paint pertama.
            c.items.removeIf(i -> isVideoSong(i)
                    && !isReleaseItem(i));
            if (!c.items.isEmpty()) d.shelves.add(c);
        }
        d.incomplete = true; // tampilan bertahap, belum final
        d.contentIncomplete = true;
        d.loading = true;
        int topIdx = artistTopSongsIndex(d.shelves);
        for (int si = 0; si < d.shelves.size(); si++) {
            if (si != topIdx) continue;
            Section sh = d.shelves.get(si);
            for (Item i : sh.items) {
                if ("song".equals(i.kind)
                        && !nz(i.videoId).isEmpty()) {
                    Item c = copyItem(i);
                    applyArtistFallback(c, headTitle,
                            nz(item.browseId));
                    if (nz(c.thumbnail).isEmpty()) {
                        c.thumbnail = cover;
                    }
                    sanitize(c);
                    d.songs.add(c);
                }
                if (d.songs.size() >= 20) break;
            }
            break;
        }
        return d;
    }

    /**
     * Album/artist/playlist/mix/podcast page data: header, main song
     * list (deduped, cover/album inherited), and all shelves in
     * display order (artist top-songs first, Rilis untuk Anda last).
     * Null when the item has no browseId or the page cannot load.
     */
    public static Detail detail(Item item) {
        return detailProgressive(item, null);
    }

    /** Penunggu muatan detail yang sama ikut menerima
     *  paint progresif pemilik, bukan spinner sampai
     *  hasil akhir. */
    private static final Map<String,
            List<Consumer<Detail>>> DETAIL_EARLY =
            new ConcurrentHashMap<>();

    /**
     * Halaman artis tampil bertahap (Denny, 2026-12-29):
     * begitu data utama artis tiba, early dipanggil dengan
     * foto/nama/rilisan terbaru/section pertama (lagu video
     * disaring, audio saja), sementara Top songs lengkap +
     * penukaran audio section lain menyusul di latar
     * belakang dan hasil akhirnya tetap masuk cache 5 menit
     * seperti biasa. Cache hit: early tidak dipanggil,
     * hasil langsung kembali.
     */
    public static Detail detailProgressive(
            Item itemIn,
            java.util.function.Consumer<Detail> early) {
        Item item = itemIn == null ? null
                : sanitize(copyItem(itemIn));
        // Identitas kartu dilengkapi sebelum cache/detail:
        // playlistId saja cukup membuka VL-nya, browseId
        // VL saja cukup mengisi playlistId-nya.
        if (item != null && !"song".equals(item.kind)) {
            if (nz(item.browseId).isEmpty()
                    && !nz(item.playlistId).isEmpty()) {
                item.browseId = "VL" + item.playlistId;
            }
            if (nz(item.playlistId).isEmpty()
                    && nz(item.browseId).startsWith("VL")
                    && item.browseId.length() > 2) {
                item.playlistId = item.browseId.substring(2);
            }
            sanitize(item);
        }
        if (item == null || nz(item.browseId).isEmpty()) {
            Detail d = new Detail();
            d.failed = true;
            d.incomplete = true;
            d.errorKind = "client";
            return d;
        }
        // Identitas halaman saja: judul/thumbnail kartu
        // yang sama dari sumber berbeda tidak membuat
        // cache-miss dan muat ulang dari nol.
        String cacheKey = "detail|" + joinKey(item.kind,
                item.browseId, item.params, item.playlistId,
                item.pageType);
        Detail hit = pageCacheGet(pageKey(cacheKey),
                Api::copyDetail);
        final boolean[] diagLoaded = {false};
        Detail out;
        if (hit != null) {
            out = hit;
        } else {
            // Paint pertama dari snapshot kunjungan
            // sebelumnya selagi muatan segar berjalan;
            // halaman tidak ditahan menunggu jaringan.
            if (early != null) {
                Detail snap = getDetailSnapshot(item);
                if (snap != null) {
                    try { early.accept(snap); }
                    catch (Throwable ignored) {}
                }
            }
            final String earlyKey = pageKey(cacheKey);
            final Consumer<Detail> earlyListener = early;
            if (earlyListener != null) {
                DETAIL_EARLY.computeIfAbsent(earlyKey,
                        k -> Collections.synchronizedList(
                                new ArrayList<>()))
                        .add(earlyListener);
            }
            try {
            out = cachedPage(cacheKey, 5 * 60 * 1000L,
                    () -> {
                        diagLoaded[0] = true;
                        // Pemilik menerima early langsung;
                        // keluarkan dirinya dari daftar
                        // penunggu supaya tidak dobel.
                        if (earlyListener != null) {
                            List<Consumer<Detail>> listeners =
                                    DETAIL_EARLY.get(earlyKey);
                            if (listeners != null) {
                                listeners.remove(earlyListener);
                            }
                        }
                        // Snapshot disimpan sejak paint
                        // pertama/progresif, bukan hanya
                        // sesudah muatan lengkap: keluar di
                        // tengah loading tidak mengulang
                        // dari nol saat dibuka lagi.
                        java.util.function.Consumer<Detail>
                                storingEarly = d -> {
                                    putDetailSnapshot(item, d);
                                    List<Consumer<Detail>>
                                            listeners =
                                            DETAIL_EARLY.get(
                                                    earlyKey);
                                    if (listeners != null) {
                                        List<Consumer<Detail>>
                                                copy;
                                        synchronized (listeners) {
                                            copy = new ArrayList<>(
                                                    listeners);
                                        }
                                        for (Consumer<Detail> l
                                                : copy) {
                                            try {
                                                l.accept(
                                                        copyDetail(d));
                                            } catch (Throwable
                                                    ignored) {}
                                        }
                                    }
                                    if (early != null) {
                                        early.accept(d);
                                    }
                                };
                        return detailUncached(item,
                                storingEarly);
                    },
                    Api::copyDetail,
                    // Kosong/sebagian/gagal tidak di-cache final.
                    v -> v != null && !v.incomplete && !v.failed
                            && ((v.songs != null
                                    && !v.songs.isEmpty())
                                || (v.shelves != null
                                    && !v.shelves.isEmpty())));
            } finally {
                if (earlyListener != null) {
                    List<Consumer<Detail>> listeners =
                            DETAIL_EARLY.get(earlyKey);
                    if (listeners != null) {
                        listeners.remove(earlyListener);
                        if (listeners.isEmpty()) {
                            DETAIL_EARLY.remove(earlyKey,
                                    listeners);
                        }
                    }
                }
            }
        }
        if (out == null) {
            out = new Detail();
            out.kind = nz(item.kind);
            out.title = nz(item.title);
            out.browseId = nz(item.browseId);
            out.failed = true;
            out.incomplete = true;
            out.errorKind = "network";
        }
        putDetailSnapshot(item, out);
        // Diagnostik album/playlist: cache halaman hit
        // berarti tidak ada pencarian penukaran baru yang
        // bisa dicatat.
        if (!diagLoaded[0]
                && ("album".equals(item.kind)
                    || nz(item.browseId).startsWith("MPRE"))) {
            AlbumDiag.pageCacheHit(item.kind,
                    nz(out.title).isEmpty()
                            ? item.title : out.title,
                    nz(out.artist).isEmpty()
                            ? item.artist : out.artist,
                    item.browseId, loggedIn(), out.songs);
        } else if (!diagLoaded[0]
                && ("artist".equals(item.kind)
                    || nz(item.browseId).startsWith("UC"))) {
            AlbumDiag.artistPageCacheHit(
                    nz(out.title).isEmpty()
                            ? item.title : out.title,
                    item.browseId, loggedIn(),
                    out.songs == null ? 0 : out.songs.size(),
                    out.shelves == null ? 0 : out.shelves.size(),
                    out.incomplete, out.errorKind);
        } else if (!diagLoaded[0]
                && isPlaylistPageItem(item)) {
            AlbumDiag.playlistPageCacheHit(item.kind,
                    nz(out.title).isEmpty()
                            ? item.title : out.title,
                    nz(out.artist).isEmpty()
                            ? item.artist : out.artist,
                    item.browseId,
                    nz(out.playlistId).isEmpty()
                            ? item.playlistId : out.playlistId,
                    item.params, loggedIn(), out.songs,
                    out.pendingSwapCount);
        }
        return out;
    }

    /** Halaman playlist/mix (bukan album/artis/podcast)
     *  untuk diagnostik + lagu pending tampil. */
    private static boolean isPlaylistPageItem(Item item) {
        if (item == null) return false;
        if ("album".equals(item.kind)
                || "artist".equals(item.kind)
                || "podcast".equals(item.kind)
                || "song".equals(item.kind)) return false;
        return "playlist".equals(item.kind)
                || "mix".equals(item.kind)
                || nz(item.browseId).startsWith("VL")
                || !nz(item.playlistId).isEmpty();
    }

    /** Keadaan simpan/subscribe + target like dari header,
     *  struktural dari toggleButtonRenderer (bahasa apa pun). */
    private static void applyHeaderToggleState(Detail d,
                                               JSONObject root) {
        try {
            // Hanya toggle header halaman ini (H10): toggle
            // lagu lain di rak/menu tidak menimpa keadaan.
            JSONObject header = firstHeader(root);
            if (header == null) return;
            for (JSONObject t : findAll(header,
                    "toggleButtonRenderer")) {
                boolean toggled = t.optBoolean("isToggled");
                JSONObject like = obj(obj(t, "defaultServiceEndpoint"),
                        "likeEndpoint");
                if (like == null) {
                    like = obj(obj(t, "toggledServiceEndpoint"),
                            "likeEndpoint");
                }
                if (like != null) {
                    JSONObject target = obj(like, "target");
                    String pid = target == null ? ""
                            : str(target, "playlistId");
                    if (!pid.isEmpty()) d.likePlaylistId = pid;
                    d.savedKnown = true;
                    d.saved = toggled;
                    continue;
                }
                if (hasStructuralKey(t, "subscribeEndpoint", 0)
                        || hasStructuralKey(t,
                                "unsubscribeEndpoint", 0)) {
                    d.subscribedKnown = true;
                    d.subscribed = toggled;
                }
            }
            if (d.likePlaylistId.isEmpty()) {
                for (JSONObject like : findAll(header, "likeEndpoint")) {
                    JSONObject target = obj(like, "target");
                    String pid = target == null ? ""
                            : str(target, "playlistId");
                    if (!pid.isEmpty()) {
                        d.likePlaylistId = pid;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }


    private static void pushSwapUpdatesToQueue(
            Map<String, Item> swappedByVideo) {
        if (swappedByVideo == null
                || swappedByVideo.isEmpty()) return;
        Map<String, InnerTube.Song> byOriginal =
                new HashMap<>();
        for (Map.Entry<String, Item> e
                : swappedByVideo.entrySet()) {
            if (e.getValue() != null) {
                byOriginal.put(e.getKey(),
                        e.getValue().toSong());
            }
        }
        PlayerService.applyAlbumSwapUpdates(byOriginal);
    }

    /** Snapshot detail untuk tampil dulu + pembaruan
     *  progresif (album/playlist/podcast): lagu daftar
     *  utama tampil urutan server persis, yang belum
     *  tertukar ditandai pending dan gerbang putar/
     *  download menukarnya sebelum bunyi; lagu video rak
     *  rekomendasi disaring sampai versi audionya ketemu
     *  supaya tidak tampil lalu hilang. */
    /** v1.29 podcast: subjudul = nama channel/author
     *  (strapline/artis), tidak pernah catatan feed RSS
     *  server dalam bahasa apa pun. Channel tidak ada =
     *  kosong, bukan catatan RSS. */
    private static String podcastSubtitle(Item item, Header head,
                                          String headArtist,
                                          String sub) {
        String channel = nz(headArtist).trim();
        if (channel.isEmpty() && head != null) {
            channel = nz(head.strapline).trim();
        }
        if (channel.isEmpty()) channel = nz(item.artist).trim();
        if (!channel.isEmpty()
                && !channel.toLowerCase(Locale.ROOT)
                        .contains("rss")) {
            return channel;
        }
        StringBuilder kept = new StringBuilder();
        for (String line : nz(sub).split("\n")) {
            if (line.toLowerCase(Locale.ROOT).contains("rss")) {
                continue;
            }
            if (kept.length() > 0) kept.append("\n");
            kept.append(line);
        }
        return kept.toString().trim();
    }

    private static Detail detailSnapshot(Item item,
            List<Section> shelves, Header head,
            String headTitle, String headArtist,
            String cover, boolean isAlbum,
            List<Integer> mainIndices) {
        Detail d = new Detail();
        d.kind = nz(item.kind);
        d.title = headTitle;
        d.artist = headArtist;
        d.thumbnail = cover;
        d.browseId = nz(item.browseId);
        d.playlistId = nz(item.playlistId);
        if (d.playlistId.isEmpty()
                && d.browseId.startsWith("VL")
                && d.browseId.length() > 2) {
            d.playlistId = d.browseId.substring(2);
        }
        if (head != null) {
            d.subtitle = head.subtitle;
            if (!head.second.isEmpty()) {
                d.subtitle = d.subtitle.isEmpty()
                        ? head.second
                        : d.subtitle + "\n" + head.second;
            }
            d.description = head.description;
            d.meta = head.subtitle;
            if (!head.second.isEmpty()) {
                String first = head.second
                        .split("\\u2022")[0].trim();
                if (!first.isEmpty()) {
                    d.meta = d.meta.isEmpty() ? first
                            : d.meta + " \u2022 " + first;
                }
            }
        }
        if (d.subtitle.isEmpty()) d.subtitle = nz(item.subtitle);
        if ("podcast".equals(d.kind)) {
            d.subtitle = podcastSubtitle(item, head,
                    headArtist, d.subtitle);
        }
        d.shelves = copySections(shelves);
        for (int si = 0; si < d.shelves.size(); si++) {
            Section sh = d.shelves.get(si);
            boolean keepPending = isAlbum
                    || (mainIndices != null
                        && mainIndices.contains(si));
            if (!keepPending && !sh.videoShelf) {
                sh.items.removeIf(i -> isVideoSong(i)
                        && !isReleaseItem(i));
            }
            for (Item i : sh.items) {
                if (keepPending && isVideoSong(i)) {
                    i.audioSwapPending = true;
                }
                if ("song".equals(i.kind)
                        && !cover.isEmpty()
                        && (isAlbum
                            || nz(i.thumbnail).isEmpty())) {
                    i.thumbnail = cover;
                }
            }
            sh.pendingSwapCount = 0;
            for (Item i : sh.items) {
                if (i.audioSwapPending) {
                    sh.pendingSwapCount++;
                }
            }
        }
        d.shelves.removeIf(sh -> sh.items.isEmpty());
        d.songs = mainSongs(d.shelves);
        d.pendingSwapCount = countPendingSwap(d.songs,
                d.shelves);
        d.incomplete = true;
        d.contentIncomplete = true;
        d.loading = true;
        return d;
    }

    private static String shelfSummary(List<Section> shelves) {
        StringBuilder b = new StringBuilder();
        for (Section sh : shelves) {
            if (b.length() > 0) b.append("; ");
            int songs = 0;
            for (Item i : sh.items) {
                if ("song".equals(i.kind)) songs++;
            }
            b.append(nz(sh.title).isEmpty()
                            ? "(tanpa judul)" : sh.title)
                    .append(" [").append(nz(sh.shelfKind))
                    .append(" ").append(sh.items.size())
                    .append(" item/").append(songs)
                    .append(" lagu")
                    .append(sh.videoShelf ? "/video" : "")
                    .append("]");
            if (b.length() > 700) {
                b.append("; ...");
                break;
            }
        }
        return b.toString();
    }


    /** Rak detail dari root: urutan artis (Top songs
     *  depan, rak video artis dibuang), Rilis untuk Anda
     *  belakang, fallback metadata album. Dipakai parse
     *  halaman pertama dan parse ulang sesudah
     *  continuation supaya aturannya sama persis. */
    private static List<Section> parseDetailShelves(
            JSONObject root, boolean isArtist,
            boolean isAlbumPage, String headTitle,
            String headArtist, String headArtistId,
            Item item) {
        List<Section> shelves = new ArrayList<>();
        for (Section s : parseShelves(root)) {
            if (!s.items.isEmpty()) shelves.add(s);
        }
        if (isArtist) {
            int topIdx = artistTopSongsIndex(shelves);
            if (topIdx > 0) {
                Section top = shelves.remove(topIdx);
                shelves.add(0, top);
            }
            shelves.removeIf(Api::isArtistVideoShelf);
        }
        Collections.sort(shelves, new Comparator<Section>() {
            @Override public int compare(Section a, Section b) {
                int ra = RILIS_UNTUKMU_RE.matcher(nz(a.title))
                        .find() ? 1 : 0;
                int rb = RILIS_UNTUKMU_RE.matcher(nz(b.title))
                        .find() ? 1 : 0;
                return ra - rb;
            }
        });
        if (isAlbumPage) {
            for (Section sh : shelves) {
                for (Item i : sh.items) {
                    applyAlbumFallback(i, headTitle, headArtist,
                            headArtistId, nz(item.browseId));
                }
            }
        }
        return shelves;
    }

    /** Hitung lagu tampil pending tukar di daftar utama
     *  DAN semua rak (halaman artis: pending ada di rak,
     *  bukan Top songs), tanpa hitung ganda objek yang
     *  sama di album/playlist. */
    private static int countPendingSwap(List<Item> songs,
            List<Section> shelves) {
        IdentityHashMap<Item, Boolean> seen =
                new IdentityHashMap<>();
        int pending = 0;
        if (songs != null) {
            for (Item i : songs) {
                if (i != null && i.audioSwapPending
                        && seen.put(i, Boolean.TRUE) == null) {
                    pending++;
                }
            }
        }
        if (shelves != null) {
            for (Section sh : shelves) {
                if (sh == null || sh.items == null) continue;
                for (Item i : sh.items) {
                    if (i != null && i.audioSwapPending
                            && seen.put(i, Boolean.TRUE)
                                    == null) {
                        pending++;
                    }
                }
            }
        }
        return pending;
    }

    /** Bagi hasil penukaran gabungan kembali ke rak:
     *  album semua rak + daftar utama playlist/podcast
     *  lagu pending tetap tampil; rak lain/artis lagu
     *  video gagal tukar dibuang tercatat seperti dulu.
     *  Return {dropped, pendingAtauDropped}. */
    private static int[] distributeSwap(List<Section> shelves,
            List<Integer> mainIndices, boolean isAlbumPage,
            boolean isArtist,
            Map<String, Item> swappedByVideo) {
        int dropped = 0, unresolved = 0;
        for (int si = 0; si < shelves.size(); si++) {
            Section sh = shelves.get(si);
            if (sh.videoShelf && !isArtist) continue;
            boolean keep = isAlbumPage
                    || (mainIndices != null
                        && mainIndices.contains(si));
            SwapResult part = assembleSwapResult(sh.items,
                    swappedByVideo, keep);
            sh.items = part.items;
            // Ditulis ulang, bukan ditambah: distribusi
            // progresif bisa jalan beberapa kali.
            sh.droppedCount = part.dropped;
            sh.pendingSwapCount = part.pending;
            // Isi hilang lengket (item terbuang tidak
            // kembali di muatan ini); pending saja bukan
            // isi hilang dan flag-nya dihitung ulang
            // supaya rak yang akhirnya tertukar bersih.
            sh.contentIncomplete |= part.dropped > 0
                    || sh.failed;
            sh.incomplete = sh.contentIncomplete
                    || part.incomplete;
            dropped += part.dropped;
            unresolved += part.dropped + part.pending;
        }
        return new int[]{dropped, unresolved};
    }

    private static Detail detailUncached(
            Item itemIn,
            java.util.function.Consumer<Detail> early) {
        Item item = itemIn == null ? null
                : sanitize(copyItem(itemIn));
        if (item != null && !"song".equals(item.kind)) {
            if (nz(item.browseId).isEmpty()
                    && !nz(item.playlistId).isEmpty()) {
                item.browseId = "VL" + item.playlistId;
            }
            if (nz(item.playlistId).isEmpty()
                    && nz(item.browseId).startsWith("VL")
                    && item.browseId.length() > 2) {
                item.playlistId = item.browseId.substring(2);
            }
            sanitize(item);
        }
        Detail d = new Detail();
        d.kind = nz(item == null ? "" : item.kind);
        d.title = nz(item == null ? "" : item.title);
        d.browseId = nz(item == null ? "" : item.browseId);
        d.playlistId = nz(item == null ? "" : item.playlistId);
        final boolean albumDiag = item != null
                && ("album".equals(item.kind)
                    || nz(item.browseId).startsWith("MPRE"));
        final boolean playlistDiag = item != null
                && !albumDiag && isPlaylistPageItem(item);
        final boolean artistDiag = item != null
                && !albumDiag && !playlistDiag
                && ("artist".equals(item.kind)
                    || nz(item.browseId).startsWith("UC"));
        int diagServerCount = -1;
        long plToken = 0;
        long artToken = 0;
        if (artistDiag) {
            artToken = AlbumDiag.startArtist(item.title,
                    item.browseId, item.params, loggedIn());
            AlbumDiag.artistStage(artToken,
                    "detail: kartu dibuka kind=" + item.kind
                            + " browseId=" + item.browseId);
        }
        if (albumDiag) {
            AlbumDiag.start(item.kind, item.title, item.artist,
                    item.browseId, loggedIn());
        }
        if (playlistDiag) {
            plToken = AlbumDiag.startPlaylist(item.kind,
                    item.title, item.artist, item.browseId,
                    item.playlistId, item.params, loggedIn());
            AlbumDiag.playlistStage(plToken,
                    "detail: kartu dibuka kind=" + item.kind
                            + " browseId=" + item.browseId
                            + " playlistId="
                            + (nz(item.playlistId).isEmpty()
                                    ? "(kosong)"
                                    : item.playlistId)
                            + " params="
                            + (nz(item.params).isEmpty()
                                    ? "(kosong)" : item.params));
        }
        try {
            if (item == null || nz(item.browseId).isEmpty()) {
                d.failed = true;
                d.incomplete = true;
                d.contentIncomplete = true;
                d.errorKind = "client";
                if (artistDiag) {
                    AlbumDiag.artistStage(artToken,
                            "detail: gugur sebelum browse, "
                                    + "browseId kosong");
                    AlbumDiag.artistFinish(artToken,
                            item == null ? "" : item.title,
                            0, 0, 0, 0, true, true, "client");
                }
                if (playlistDiag) {
                    AlbumDiag.playlistStage(plToken,
                            "detail: gugur sebelum browse, "
                                    + "browseId kosong dan "
                                    + "playlistId tidak bisa "
                                    + "melengkapinya");
                    AlbumDiag.playlistFinish(plToken, -1, 0,
                            0, 0, true, "client");
                }
                return d;
            }
            RootResult page = browseResult(item.browseId,
                    nz(item.params).isEmpty() ? null : item.params);
            if (page.failed) {
                d.failed = true;
                d.incomplete = true;
                d.contentIncomplete = true;
                d.authExpired = page.authExpired;
                d.errorKind = page.errorKind;
                if (albumDiag) {
                    AlbumDiag.finish(-1, 0, 0, true,
                            "browse gagal: " + page.errorKind
                                    + (page.authExpired
                                        ? " (sesi kedaluwarsa)"
                                        : ""));
                }
                if (artistDiag) {
                    AlbumDiag.artistStage(artToken,
                            "detail: browse gagal "
                                    + page.errorKind
                                    + (page.authExpired
                                            ? " (sesi kedaluwarsa)"
                                            : ""));
                    AlbumDiag.artistFinish(artToken, item.title,
                            0, 0, 0, 0, true, true,
                            "browse gagal: " + page.errorKind);
                }
                if (playlistDiag) {
                    AlbumDiag.playlistStage(plToken,
                            "detail: browse gagal "
                                    + page.errorKind
                                    + (page.authExpired
                                            ? " (sesi kedaluwarsa)"
                                            : ""));
                    AlbumDiag.playlistFinish(plToken, -1, 0,
                            0, 0, true,
                            "browse gagal: " + page.errorKind);
                }
                return d;
            }
            JSONObject root = page.root;
            Header head = headerInfo(root);
            final boolean isArtist = "artist".equals(item.kind)
                    || nz(item.browseId).startsWith("UC");
            final boolean isAlbumPage = "album".equals(item.kind)
                    || nz(item.browseId).startsWith("MPRE");
            String cover = head != null && !head.thumbnail.isEmpty()
                    ? head.thumbnail : nz(item.thumbnail);
            String headTitle = head != null && !head.title.isEmpty()
                    ? head.title : nz(item.title);
            final String headArtistId = head != null
                    && !head.straplineArtistId.isEmpty()
                    ? head.straplineArtistId
                    : nz(item.artistId);
            final String headArtist = cleanArtistName(
                    head != null && !head.strapline.isEmpty()
                            ? head.strapline : nz(item.artist),
                    headArtistId);
            if (playlistDiag) {
                AlbumDiag.setPlaylistHeader(plToken, headTitle,
                        headArtist, item.browseId,
                        item.playlistId, item.params);
            }

            // Paint pertama dari halaman pertama SEBELUM
            // continuation + penukaran audio (dulu semua
            // itu serial menahan halaman album/playlist/
            // artis): isi tampil seketika, kelengkapan
            // menyusul progresif tanpa mengurangi lagu.
            List<Section> shelves = parseDetailShelves(root,
                    isArtist, isAlbumPage, headTitle,
                    headArtist, headArtistId, item);
            if (artistDiag) {
                AlbumDiag.artistStage(artToken,
                        "header: " + headTitle
                                + " | parse halaman pertama: "
                                + shelfSummary(shelves));
            }
            if (playlistDiag) {
                AlbumDiag.playlistStage(plToken,
                        "parse halaman pertama: "
                                + shelfSummary(shelves)
                                + " | lagu utama "
                                + mainSongs(shelves).size());
            }
            Future<TopSongsResult> topFuture = null;
            if (isArtist) {
                if (early != null) {
                    try {
                        early.accept(earlyArtistDetail(item, head,
                                headTitle, headArtist, cover,
                                shelves));
                    } catch (Throwable ignored) {}
                }
                // Signature diprefetch paralel sejak header
                // tiba (dengan judul lagu pembuktian), bukan
                // sesudah halaman selesai: nama biasa tidak
                // lama berganti signature.
                try {
                    Context ctx = InnerTube.appContext;
                    if (ctx != null) {
                        List<String> titles = new ArrayList<>();
                        for (Section sh : shelves) {
                            for (Item i : sh.items) {
                                if ("song".equals(i.kind)
                                        && titles.size() < 24) {
                                    if (!nz(i.title).isEmpty()) {
                                        titles.add(i.title);
                                    }
                                    if (!nz(i.album).isEmpty()) {
                                        titles.add(i.album);
                                    }
                                }
                            }
                        }
                        AppleArt.prefetchArtistLogo(ctx,
                                headTitle, titles);
                    }
                } catch (Throwable ignored) {}
                final JSONObject rootF = root;
                final List<Section> shelvesF =
                        copySections(shelves);
                final String headTitleF = headTitle;
                topFuture = PARALLEL_POOL.submit(() ->
                        artistTopSongsResult(rootF, shelvesF,
                                headTitleF));
            } else if (early != null) {
                try {
                    early.accept(detailSnapshot(item, shelves,
                            head, headTitle, headArtist, cover,
                            isAlbumPage,
                            mainShelfIndices(shelves)));
                } catch (Throwable ignored) {}
            }

            // Halaman continuation tampil bertahap
            // (throttle 700 ms), bukan menunggu semua rak
            // selesai. Parse di bawah lock yang sama
            // dengan penulisan rak continuation.
            final long[] lastContPaintAt = {0L};
            Runnable contProgress = early == null ? null
                    : () -> {
                long now = System.currentTimeMillis();
                synchronized (lastContPaintAt) {
                    if (now - lastContPaintAt[0] < 700L) {
                        return;
                    }
                    lastContPaintAt[0] = now;
                }
                List<Section> soFar;
                synchronized (CONTINUATION_LOCK) {
                    soFar = parseDetailShelves(root, isArtist,
                            isAlbumPage, headTitle, headArtist,
                            headArtistId, item);
                }
                try {
                    early.accept(isArtist
                            ? earlyArtistDetail(item, head,
                                    headTitle, headArtist,
                                    cover, soFar)
                            : detailSnapshot(item, soFar, head,
                                    headTitle, headArtist,
                                    cover, isAlbumPage,
                                    mainShelfIndices(soFar)));
                } catch (Throwable ignored) {}
            };
            ContinuationStatus cont =
                    loadPlaylistContinuation(root, shelves,
                            contProgress);
            if (cont.pages > 0 || cont.added > 0) {
                shelves = parseDetailShelves(root, isArtist,
                        isAlbumPage, headTitle, headArtist,
                        headArtistId, item);
                if (early != null && !isArtist) {
                    try {
                        early.accept(detailSnapshot(item,
                                shelves, head, headTitle,
                                headArtist, cover, isAlbumPage,
                                mainShelfIndices(shelves)));
                    } catch (Throwable ignored) {}
                }
            }
            if (artistDiag) {
                AlbumDiag.artistStage(artToken,
                        "continuation/gabung: "
                                + cont.containers + " wadah, "
                                + cont.pages + " halaman, +"
                                + cont.added + " item"
                                + (cont.incomplete
                                        ? ", belum lengkap ("
                                                + cont.errorKind
                                                + ")"
                                        : ", tuntas")
                                + " | parse akhir: "
                                + shelfSummary(shelves));
            }
            if (playlistDiag) {
                AlbumDiag.playlistStage(plToken,
                        "continuation/gabung: "
                                + cont.containers + " wadah, "
                                + cont.pages + " halaman, +"
                                + cont.added + " item"
                                + (cont.incomplete
                                        ? ", belum lengkap ("
                                                + cont.errorKind
                                                + ")"
                                        : ", tuntas"));
                AlbumDiag.playlistStage(plToken,
                        "parse akhir: "
                                + shelfSummary(shelves));
            }
            if (albumDiag) {
                AlbumDiag.setHeader(headTitle, headArtist);
                List<Item> rawMain =
                        mainSongs(copySections(shelves));
                diagServerCount = rawMain.size();
                AlbumDiag.addServerTracks(rawMain,
                        Api::isVideoSong);
            }

            List<Integer> mainIndices =
                    mainShelfIndices(shelves);
            List<Item> mainBefore = mainSongs(shelves);
            if (playlistDiag) {
                diagServerCount = mainBefore.size();
                AlbumDiag.addPlaylistServerTracks(plToken,
                        copyItems(mainBefore),
                        Api::isVideoSong);
                int video = 0, dup = 0;
                Set<String> seenSong = new HashSet<>();
                for (Item i : mainBefore) {
                    if (isVideoSong(i)) video++;
                    if (!seenSong.add(nz(i.videoId) + "|"
                            + nz(i.title))) dup++;
                }
                int nonMainSongs = 0;
                for (int si = 0; si < shelves.size(); si++) {
                    if (mainIndices.contains(si)) continue;
                    for (Item i : shelves.get(si).items) {
                        if ("song".equals(i.kind)) {
                            nonMainSongs++;
                        }
                    }
                }
                AlbumDiag.playlistStage(plToken,
                        "detail/daftar utama: rak utama "
                                + mainIndices + " berisi "
                                + mainBefore.size()
                                + " lagu server; lagu rak lain "
                                + nonMainSongs
                                + " tidak ikut daftar utama "
                                + "(rekomendasi/section)");
                AlbumDiag.playlistStage(plToken,
                        "video: " + video + " lagu video "
                                + "ditukar ke audio, "
                                + (mainBefore.size() - video)
                                + " audio apa adanya; gagal "
                                + "tukar tetap tampil pending "
                                + "(gerbang putar/download), "
                                + "tidak dibuang");
                AlbumDiag.playlistStage(plToken,
                        "dedupe: " + dup + " duplikat "
                                + "videoId+judul di daftar "
                                + "utama tetap tampil sebagai "
                                + "duplikat sah playlist");
            }

            // Satu penukaran gabungan semua rak (dulu per
            // rak serial, anggaran 15/25 dtk berlipat):
            // batch paralel 8, akun dulu lalu jalur penuh
            // untuk yang gagal, snapshot progresif
            // dibatasi 700 ms supaya render tidak beruntun.
            int dropped = 0;
            boolean swapIncomplete = false;
            // Prioritas swap: daftar utama dulu, rak lain
            // berikutnya, rekomendasi terakhir. Semua tetap
            // dikerjakan sebelum lengkap; deadline memotong
            // rekomendasi dulu, bukan lagu utama.
            List<Item> union = new ArrayList<>();
            for (int pass = 0; pass < 3; pass++) {
                for (int si = 0; si < shelves.size(); si++) {
                    Section sh = shelves.get(si);
                    if (sh.videoShelf && !isArtist) continue;
                    boolean main = mainIndices.contains(si)
                            || (isArtist
                                && si == artistTopSongsIndex(
                                        shelves));
                    boolean recommend = RECOMMEND_SHELF_RE
                            .matcher(nz(sh.title)).find();
                    int shelfPass = main ? 0
                            : recommend ? 2 : 1;
                    if (shelfPass == pass) {
                        union.addAll(sh.items);
                    }
                }
            }
            int pendingUnion = 0;
            Set<String> pendingIds = new HashSet<>();
            for (Item i : union) {
                if (isVideoSong(i)
                        && pendingIds.add(nz(i.videoId))) {
                    pendingUnion++;
                }
            }
            long swapBudget;
            if (pendingUnion == 0) {
                swapBudget = 1000L;
            } else if (early == null) {
                swapBudget = isAlbumPage ? 15000L : 25000L;
            } else {
                int batches = Math.max(1,
                        (pendingUnion + 7) / 8);
                swapBudget = Math.min(45000L,
                        15000L + batches * 3500L);
            }
            final List<Section> shelvesRef = shelves;
            final long[] lastProgressAt = {0L};
            java.util.function.Consumer<SwapResult> progress =
                    early == null ? null : snap -> {
                        pushSwapUpdatesToQueue(
                                snap.swappedByVideo);
                        long now = System.currentTimeMillis();
                        if (now - lastProgressAt[0] < 700L) {
                            return;
                        }
                        lastProgressAt[0] = now;
                        distributeSwap(shelvesRef, mainIndices,
                                isAlbumPage, isArtist,
                                snap.swappedByVideo);
                        try {
                            early.accept(isArtist
                                    ? earlyArtistDetail(item,
                                            head, headTitle,
                                            headArtist, cover,
                                            shelvesRef)
                                    : detailSnapshot(item,
                                            shelvesRef, head,
                                            headTitle,
                                            headArtist, cover,
                                            isAlbumPage,
                                            mainIndices));
                        } catch (Throwable ignored) {}
                    };
            SwapResult swappedAll = swapVideoSongsResult(
                    union, true, progress, true, swapBudget);
            pushSwapUpdatesToQueue(swappedAll.swappedByVideo);
            int[] dist = distributeSwap(shelves, mainIndices,
                    isAlbumPage, isArtist,
                    swappedAll.swappedByVideo);
            dropped += dist[0];
            swapIncomplete = swappedAll.incomplete
                    && dist[1] > 0;
            // Pending di daftar utama bukan kegagalan
            // tampil: lagu tetap ada, halaman ditandai
            // belum lengkap supaya tidak di-cache final.
            if (swappedAll.pending > 0) {
                swapIncomplete = true;
            }
            shelves.removeIf(sh -> sh.items.isEmpty());
            List<Item> songs;
            boolean topIncomplete = false;
            if (isArtist) {
                TopSongsResult top = null;
                if (topFuture != null) {
                    try {
                        top = topFuture.get(15,
                                java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Throwable t) {
                        topFuture.cancel(true);
                        topIncomplete = true;
                    }
                }
                if (top == null) {
                    top = new TopSongsResult();
                    top.incomplete = true;
                    int idx = artistTopSongsIndex(shelves);
                    if (idx >= 0) {
                        for (Item i : shelves.get(idx).items) {
                            if ("song".equals(i.kind)
                                    && !nz(i.videoId).isEmpty()
                                    && !isVideoSong(i)) {
                                top.songs.add(i);
                            }
                            if (top.songs.size() >= 20) break;
                        }
                    }
                }
                songs = top.songs;
                topIncomplete |= top.incomplete;
                dropped += top.dropped;
                if (songs.isEmpty()) {
                    songs = songsOf(shelves);
                    if (songs.size() > 20) {
                        songs = new ArrayList<>(
                                songs.subList(0, 20));
                    }
                }
            } else {
                songs = mainSongs(shelves);
            }
            boolean isAlbum = isAlbumPage;
            for (Item song : songs) {
                if (isAlbum && !cover.isEmpty()) {
                    song.thumbnail = cover;
                } else if (nz(song.thumbnail).isEmpty()) {
                    song.thumbnail = cover;
                }
                if (isAlbum) {
                    applyAlbumFallback(song, headTitle,
                            headArtist, headArtistId,
                            nz(item.browseId));
                } else if (isArtist) {
                    applyArtistFallback(song, headTitle,
                            nz(item.browseId));
                } else {
                    // Playlist: judul playlist bukan album
                    // lagu dan pemilik bukan artis lagu;
                    // metadata asal dipertahankan apa
                    // adanya (dulu diisi palsu di sini).
                    sanitize(song);
                }
            }
            d.kind = isArtist ? "artist" : nz(item.kind);
            d.title = headTitle;
            String sub = "";
            if (head != null) {
                if (!head.subtitle.isEmpty()) sub = head.subtitle;
                if (!head.second.isEmpty()) {
                    sub = sub.isEmpty() ? head.second
                            : sub + "\n" + head.second;
                }
            }
            d.subtitle = sub.isEmpty() ? nz(item.subtitle) : sub;
            if ("podcast".equals(d.kind)) {
                d.subtitle = podcastSubtitle(item, head,
                        headArtist, d.subtitle);
            }
            d.thumbnail = cover;
            d.description = head == null ? "" : head.description;
            d.artist = headArtist;
            if (head != null) {
                String meta = head.subtitle;
                String second = head.second;
                if (!second.isEmpty()) {
                    String first = second.split("\\u2022")[0].trim();
                    if (!first.isEmpty()) {
                        meta = meta.isEmpty() ? first
                                : meta + " \u2022 " + first;
                    }
                }
                d.meta = meta;
            }
            d.browseId = nz(item.browseId);
            d.playlistId = nz(item.playlistId);
            if (d.playlistId.isEmpty()
                    && d.browseId.startsWith("VL")) {
                d.playlistId = d.browseId.substring(2);
            }
            d.songs = songs;
            d.shelves = shelves;
            d.droppedCount = dropped;
            d.pendingSwapCount = countPendingSwap(songs,
                    shelves);
            // Pending tukar saja: isi tampil lengkap,
            // hanya belum final (tetap tidak di-cache).
            // Banner/diagnostik isi memakai
            // contentIncomplete; kekurangan nyata
            // (continuation/Top songs/terbuang) tetap
            // ditampilkan jujur.
            d.contentIncomplete = cont.incomplete
                    || topIncomplete || dropped > 0;
            d.incomplete = d.contentIncomplete
                    || swapIncomplete;
            d.authExpired = cont.authExpired;
            d.errorKind = cont.errorKind;
            if (songs.isEmpty() && shelves.isEmpty()) {
                d.incomplete = true;
                d.contentIncomplete = true;
                d.failed = true;
                if (d.errorKind.isEmpty()) d.errorKind = "empty";
            }
            applyHeaderToggleState(d, root);
            if (!d.likePlaylistId.isEmpty()
                    && d.playlistId.isEmpty()) {
                d.playlistId = d.likePlaylistId;
            }
            if (albumDiag) {
                AlbumDiag.finish(diagServerCount,
                        songs == null ? 0 : songs.size(),
                        dropped, d.incomplete, d.errorKind);
            }
            if (artistDiag) {
                AlbumDiag.artistStage(artToken,
                        "detail akhir: lagu " + songs.size()
                                + ", section " + shelves.size()
                                + ", hilang/dibuang " + dropped
                                + ", pending "
                                + d.pendingSwapCount
                                + ", penukaran belum lengkap "
                                + (swapIncomplete ? "ya" : "tidak")
                                + ", Top songs belum lengkap "
                                + (topIncomplete ? "ya" : "tidak")
                                + ", isi belum lengkap "
                                + (d.contentIncomplete
                                        ? "ya" : "tidak")
                                + ", belum lengkap "
                                + (d.incomplete ? "ya" : "tidak"));
                AlbumDiag.artistFinish(artToken, d.title,
                        songs.size(), shelves.size(), dropped,
                        d.pendingSwapCount, d.incomplete,
                        d.failed, d.errorKind);
            }
            if (playlistDiag) {
                AlbumDiag.setPlaylistHeader(plToken, d.title,
                        d.artist, d.browseId, d.playlistId,
                        item.params);
                AlbumDiag.playlistStage(plToken,
                        "detail akhir: server "
                                + diagServerCount
                                + " lagu utama, tampil "
                                + songs.size() + ", hilang/"
                                + "dibuang " + dropped
                                + ", pending "
                                + d.pendingSwapCount
                                + ", belum lengkap "
                                + (d.incomplete ? "ya" : "tidak"));
                AlbumDiag.playlistFinish(plToken,
                        diagServerCount, songs.size(), dropped,
                        d.pendingSwapCount, d.incomplete,
                        d.errorKind);
            }
            return d;
        } catch (Throwable t) {
            d.failed = true;
            d.incomplete = true;
            d.contentIncomplete = true;
            if (d.errorKind.isEmpty()) d.errorKind = "network";
            if (albumDiag) {
                AlbumDiag.finish(diagServerCount,
                        d.songs == null ? 0 : d.songs.size(),
                        d.droppedCount, true,
                        "pengecualian: "
                                + t.getClass().getSimpleName());
            }
            if (artistDiag) {
                AlbumDiag.artistFinish(artToken, d.title,
                        d.songs == null ? 0 : d.songs.size(),
                        d.shelves == null ? 0 : d.shelves.size(),
                        d.droppedCount, d.pendingSwapCount,
                        true, true, "pengecualian: "
                                + t.getClass().getSimpleName());
            }
            if (playlistDiag) {
                AlbumDiag.playlistFinish(plToken,
                        diagServerCount,
                        d.songs == null ? 0 : d.songs.size(),
                        d.droppedCount, d.pendingSwapCount,
                        true, "pengecualian: "
                                + t.getClass().getSimpleName());
            }
            return d;
        }
    }

    /**
     * Songs for direct play of a tile/mix/playlist/album (playBrowse),
     * including playlist continuations. Empty when the page has no
     * songs (caller opens the detail page instead, as JS did).
     */
    public static List<Item> browseSongs(Item item) {
        return browseSongsResult(item).items;
    }

    /** Lagu putar langsung + kelengkapannya (P8): continuation
     *  gagal/penukaran gagal = incomplete + droppedCount,
     *  duplikat playlist dipertahankan, hasil sebagian tidak
     *  di-cache final. */
    public static GridResult browseSongsResult(Item item) {
        if (item == null) {
            GridResult g = new GridResult(new ArrayList<>(), true);
            g.failed = true;
            g.errorKind = "client";
            return g;
        }
        String browseId = nz(item.browseId);
        if (browseId.isEmpty() && !nz(item.playlistId).isEmpty()) {
            browseId = "VL" + item.playlistId;
        }
        if (browseId.isEmpty()) return browseSongsUncached(item);
        GridResult out = cachedPage(
                "browseSongs|" + joinKey(item.kind, browseId,
                        item.params, item.playlistId, item.title,
                        item.artist, item.thumbnail),
                5 * 60 * 1000L,
                () -> browseSongsUncached(item),
                Api::copyGridResult,
                v -> v != null && !v.incomplete && !v.failed
                        && v.items != null && !v.items.isEmpty());
        if (out == null) {
            out = new GridResult(new ArrayList<>(), true);
            out.failed = true;
            out.errorKind = "network";
        }
        return out;
    }

    private static GridResult browseSongsUncached(Item itemIn) {
        Item item = itemIn == null ? null
                : sanitize(copyItem(itemIn));
        GridResult out = new GridResult();
        long plToken = 0;
        boolean playlistDiag = false;
        try {
            if (item == null) {
                out.incomplete = true;
                out.failed = true;
                out.errorKind = "client";
                return out;
            }
            if ("song".equals(item.kind)
                    && !nz(item.videoId).isEmpty()) {
                out.items.add(sanitize(copyItem(item)));
                return out;
            }
            String browseId = nz(item.browseId);
            if (browseId.isEmpty()
                    && !nz(item.playlistId).isEmpty()) {
                browseId = "VL" + item.playlistId;
                item.browseId = browseId;
            }
            if (nz(item.playlistId).isEmpty()
                    && browseId.startsWith("VL")
                    && browseId.length() > 2) {
                item.playlistId = browseId.substring(2);
            }
            sanitize(item);
            playlistDiag = isPlaylistPageItem(item);
            if (playlistDiag) {
                plToken = AlbumDiag.startPlaylist(item.kind,
                        item.title, item.artist, browseId,
                        item.playlistId, item.params,
                        loggedIn());
                AlbumDiag.playlistStage(plToken,
                        "detail: putar langsung kartu kind="
                                + item.kind + " browseId="
                                + browseId + " playlistId="
                                + (nz(item.playlistId).isEmpty()
                                        ? "(kosong)"
                                        : item.playlistId)
                                + " params="
                                + (nz(item.params).isEmpty()
                                        ? "(kosong)"
                                        : item.params));
            }
            if (browseId.isEmpty()) {
                out.incomplete = true;
                out.failed = true;
                out.errorKind = "client";
                if (playlistDiag) {
                    AlbumDiag.playlistFinish(plToken, -1, 0,
                            0, 0, true, "client");
                }
                return out;
            }
            RootResult page = browseResult(browseId,
                    nz(item.params).isEmpty() ? null : item.params);
            if (page.failed) {
                out.incomplete = true;
                out.failed = true;
                out.authExpired = page.authExpired;
                out.errorKind = page.errorKind;
                if (playlistDiag) {
                    AlbumDiag.playlistFinish(plToken, -1, 0,
                            0, 0, true,
                            "browse gagal: " + page.errorKind);
                }
                return out;
            }
            JSONObject root = page.root;
            Header head = headerInfo(root);
            List<Section> shelves = parseShelves(root);
            ContinuationStatus cont =
                    loadPlaylistContinuation(root, shelves);
            if (cont.pages > 0 || cont.added > 0) {
                shelves = parseShelves(root);
            }
            List<Item> raw = mainSongs(shelves);
            boolean albumPage = "album".equals(item.kind)
                    || browseId.startsWith("MPRE");
            if (albumPage) {
                String haId = head != null
                        && !head.straplineArtistId.isEmpty()
                        ? head.straplineArtistId
                        : nz(item.artistId);
                String ha = cleanArtistName(
                        head != null && !head.strapline.isEmpty()
                                ? head.strapline
                                : nz(item.artist), haId);
                String ht = head != null && !head.title.isEmpty()
                        ? head.title : nz(item.title);
                for (Item i : raw) {
                    applyAlbumFallback(i, ht, ha, haId,
                            browseId);
                }
            }
            int pendingRaw = 0, dup = 0;
            Set<String> seenSong = new HashSet<>();
            for (Item i : raw) {
                if (isVideoSong(i)) pendingRaw++;
                if (!seenSong.add(nz(i.videoId) + "|"
                        + nz(i.title))) dup++;
            }
            if (playlistDiag) {
                AlbumDiag.setPlaylistHeader(plToken,
                        head != null && !head.title.isEmpty()
                                ? head.title : item.title,
                        head != null ? head.strapline
                                : item.artist,
                        browseId, item.playlistId, item.params);
                AlbumDiag.addPlaylistServerTracks(plToken,
                        copyItems(raw), Api::isVideoSong);
                AlbumDiag.playlistStage(plToken,
                        "parse: " + shelfSummary(shelves)
                                + " | lagu utama server "
                                + raw.size());
                AlbumDiag.playlistStage(plToken,
                        "continuation/gabung: "
                                + cont.containers + " wadah, "
                                + cont.pages + " halaman, +"
                                + cont.added + " item"
                                + (cont.incomplete
                                        ? ", belum lengkap ("
                                                + cont.errorKind
                                                + ")"
                                        : ", tuntas"));
                AlbumDiag.playlistStage(plToken,
                        "video/dedupe: " + pendingRaw
                                + " lagu video ditukar, gagal "
                                + "tetap tampil pending; " + dup
                                + " duplikat sah tetap tampil");
            }
            // Playlist/mix sama seperti album: lagu gagal
            // tukar tetap tampil pending, tidak dibuang
            // sampai playlist kosong. Gerbang putar/
            // download menukar dulu, video asal tidak
            // pernah diputar/diunduh diam-diam.
            boolean keep = albumPage || playlistDiag
                    || "podcast".equals(item.kind);
            SwapResult swapped;
            boolean background = keep && (raw.size() > 20
                    || pendingRaw > 12);
            if (background) {
                swapped = assembleSwapResult(raw,
                        new HashMap<>(), true);
                final List<Item> rawF = copyItems(raw);
                final long tokenF = plToken;
                final boolean diagF = playlistDiag;
                final int serverF = raw.size();
                PARALLEL_POOL.submit(() -> {
                    SwapResult done = swapVideoSongsResult(
                            rawF, true,
                            snap -> pushSwapUpdatesToQueue(
                                    snap.swappedByVideo),
                            true, 120000L);
                    pushSwapUpdatesToQueue(
                            done.swappedByVideo);
                    if (diagF) {
                        AlbumDiag.playlistStage(tokenF,
                                "video latar belakang selesai: "
                                        + "pending "
                                        + done.pending
                                        + ", hilang "
                                        + done.dropped);
                        AlbumDiag.playlistFinish(tokenF,
                                serverF, done.items.size(),
                                done.dropped, done.pending,
                                done.incomplete, "");
                    }
                    return null;
                });
            } else {
                swapped = swapVideoSongsResult(raw, keep,
                        null, true,
                        albumPage ? 15000L : 25000L);
            }
            String cover = head != null
                    && !head.thumbnail.isEmpty()
                    ? head.thumbnail : nz(item.thumbnail);
            for (Item song : swapped.items) {
                if (albumPage && !cover.isEmpty()) {
                    song.thumbnail = cover;
                } else if (nz(song.thumbnail).isEmpty()) {
                    song.thumbnail = cover;
                }
                sanitize(song);
            }
            out.items = swapped.items;
            out.droppedCount = swapped.dropped;
            out.pendingSwapCount = swapped.pending;
            out.incomplete = cont.incomplete
                    || swapped.incomplete;
            out.authExpired = cont.authExpired;
            out.errorKind = cont.errorKind;
            if (out.items.isEmpty()) {
                out.incomplete = true;
                out.failed = true;
                if (out.errorKind.isEmpty()) {
                    out.errorKind = "empty";
                }
            }
            if (playlistDiag) {
                AlbumDiag.playlistStage(plToken,
                        "detail akhir: server " + raw.size()
                                + ", tampil "
                                + out.items.size()
                                + ", hilang/dibuang "
                                + out.droppedCount
                                + ", pending "
                                + out.pendingSwapCount
                                + (background
                                        ? " (swap latar "
                                                + "belakang jalan)"
                                        : ""));
                AlbumDiag.playlistFinish(plToken, raw.size(),
                        out.items.size(), out.droppedCount,
                        out.pendingSwapCount, out.incomplete,
                        out.errorKind);
            }
            return out;
        } catch (Throwable t) {
            out.incomplete = true;
            out.failed = out.items.isEmpty();
            if (out.errorKind.isEmpty()) out.errorKind = "network";
            if (playlistDiag) {
                AlbumDiag.playlistFinish(plToken, -1,
                        out.items.size(), out.droppedCount,
                        out.pendingSwapCount, true,
                        "pengecualian: "
                                + t.getClass().getSimpleName());
            }
            return out;
        }
    }

    // ---- prefetch tab/halaman (background, sesudah Beranda) -------------
    // Denny (2026-12-28): tab/halaman jangan loading lama saat
    // pertama diketuk. MainActivity menjadwalkan ini bertahap
    // sesudah Beranda tampil; hasilnya masuk cache halaman di
    // atas, jadi ketukan pertama langsung tampil. Permintaan
    // yang sama dari UI berbagi muatan yang sama (dedupe).
    // Mode offline: tidak ada prefetch jaringan.

    private static boolean prefetchAllowed() {
        try {
            Context ctx = InnerTube.appContext;
            // Hemat data di seluler menghentikan prefetch
            // konten besar (A1), bukan hanya offline.
            return ctx != null
                    && !AudioFx.isOfflineMode(ctx)
                    && !AudioFx.dataSaverOnMobile(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Tab Jelajahi: daftar mood (cover menyusul per tile). */
    public static void prefetchExplore() {
        if (!prefetchAllowed()) return;
        try { moods(); } catch (Throwable ignored) {}
    }

    /** Tab Radio: rak mix + artwork-nya sekalian.
     *  Progresif supaya ketukan Radio di tengah prefetch
     *  ikut menerima rak sebagian (broadcast di atas),
     *  bukan menunggu muatan prefetch selesai seluruhnya. */
    public static void prefetchRadio() {
        if (!prefetchAllowed()) return;
        try {
            radioShelvesProgressiveResult((res, done) -> {
                if (done && res != null) {
                    fillRadioArtwork(res.sections);
                }
            });
        } catch (Throwable ignored) {}
    }

    /** Tab Perpus: semua rak akun + discovery podcast. */
    public static void prefetchLibrary() {
        if (!prefetchAllowed()) return;
        List<Callable<Object>> tasks = new ArrayList<>();
        if (loggedIn()) {
            for (String key : new String[]{"playlist", "album",
                    "artist", "podcast", "subscribe"}) {
                final String k = key;
                tasks.add(() -> { libraryItems(k); return null; });
            }
        }
        tasks.add(() -> { podcastSections(); return null; });
        for (Callable<Object> task : tasks) {
            if (!prefetchAllowed()) return;
            try { task.call(); } catch (Throwable ignored) {}
        }
    }

    /** Halaman Eksplorasi Beranda: Jenis musik/Tangga/Rilis. */
    public static void prefetchExplorePages() {
        if (!prefetchAllowed()) return;
        List<Callable<Object>> tasks = new ArrayList<>();
        tasks.add(() -> { moodSections(); return null; });
        tasks.add(() -> { chartsSections(); return null; });
        tasks.add(() -> { newReleasesSections(); return null; });
        for (Callable<Object> task : tasks) {
            if (!prefetchAllowed()) return;
            try { task.call(); } catch (Throwable ignored) {}
        }
    }

    // ---- Tambah ke playlist (addToPlaylistMenu) -------------------------------

    /**
     * Playlist akun untuk sheet tambah-ke-playlist: SEMUA
     * halaman perpustakaan (continuation, bukan 30 pertama)
     * dan hanya yang terbukti milik sendiri (P22/#45).
     * incomplete pada GridResult berarti daftar belum tentu
     * lengkap; authExpired berarti sesi ditolak.
     */
    public static GridResult accountPlaylistsResult() {
        GridResult out = new GridResult();
        if (!loggedIn()) {
            out.incomplete = true;
            out.failed = true;
            out.errorKind = "auth";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        GridResult lib = libraryResult("playlist", null);
        out.incomplete = lib.incomplete;
        out.failed = lib.failed;
        out.authExpired = lib.authExpired;
        out.errorKind = lib.errorKind;
        for (Item i : lib.items) {
            if (nz(i.browseId).isEmpty()
                    || "song".equals(i.kind)) continue;
            Item c = copyItem(i);
            if (nz(c.playlistId).isEmpty()
                    && c.browseId.startsWith("VL")) {
                c.playlistId = c.browseId.substring(2);
            }
            // Mix/radio server dan playlist orang lain tidak
            // bisa ditambah lagu: jangan ditawarkan.
            if (isMixItem(c)) continue;
            if (c.ownedKnown && !c.owned) continue;
            if (!c.ownedKnown && hasPlaylistAuthor(c)) continue;
            // Tanpa penulis di subtitle perpustakaan =
            // playlist sendiri ("Playlist • N lagu");
            // dengan penulis lain sudah tersaring di atas.
            c.owned = true;
            c.ownedKnown = true;
            out.items.add(c);
        }
        return out;
    }

    private static boolean hasPlaylistAuthor(Item i) {
        for (String part : nz(i.subtitle).split("\\u2022")) {
            String t = part.trim();
            if (t.isEmpty()) continue;
            if (t.matches("(?i)playlist|album|single|ep|lagu|"
                    + "video|podcast|episode|mix")) continue;
            if (t.matches("(?i)\\d+.*")) continue;
            if (YEAR_RE.matcher(t).matches()) continue;
            return true;
        }
        return false;
    }

    public static List<Item> accountPlaylists() {
        return accountPlaylistsResult().items;
    }

    /** Sukses mutasi hanya bila server menyatakannya:
     *  status SUCCEEDED, playlistId baru, atau actions
     *  hasil. Respons 200 berisi error bukan sukses. */
    private static MutationResult mutationOf(
            InnerTube.YtmResult r, String... successKeys) {
        MutationResult out = new MutationResult();
        if (r == null || !r.ok || r.json == null) {
            out.authExpired = r != null && r.authExpired;
            out.errorKind = r == null ? "network"
                    : nz(r.errorKind);
            if (out.errorKind.isEmpty()) out.errorKind = "network";
            return out;
        }
        JSONObject root = r.json;
        if (root.has("error")) {
            out.errorKind = "server";
            return out;
        }
        String status = str(root, "status");
        if (!status.isEmpty()
                && !"STATUS_SUCCEEDED".equals(status)
                && !"SUCCEEDED".equals(status)) {
            out.errorKind = "server";
            return out;
        }
        out.playlistId = str(root, "playlistId");
        // actions/playlistEditResults kosong atau berstatus
        // gagal bukan sukses (A9).
        boolean actionsOk = false;
        JSONArray acts = arr(root, "actions");
        if (acts != null && acts.length() > 0) actionsOk = true;
        JSONArray edits = arr(root, "playlistEditResults");
        if (edits != null && edits.length() > 0) {
            actionsOk = true;
            for (int i = 0; i < edits.length(); i++) {
                JSONObject e = edits.optJSONObject(i);
                String st = e == null ? "" : str(e, "status");
                if (!st.isEmpty()
                        && !"STATUS_SUCCEEDED".equals(st)
                        && !"SUCCEEDED".equals(st)) {
                    actionsOk = false;
                }
            }
        }
        boolean ok = "STATUS_SUCCEEDED".equals(status)
                || "SUCCEEDED".equals(status)
                || !out.playlistId.isEmpty()
                || actionsOk;
        if (!ok && successKeys != null) {
            for (String k : successKeys) {
                if ("actions".equals(k)) continue;
                if (root.has(k)) { ok = true; break; }
            }
        }
        out.ok = ok;
        if (!ok) out.errorKind = "invalid";
        return out;
    }

    private static void invalidateAccountCaches() {
        // Semua cache konten akun (A9): Beranda persisten,
        // Cari, mood, podcast, kategori, grid, tangga, rilis.
        PAGE_CACHE.clear();
        moodCache = null;
        moodCacheAt = 0;
        lastMoodFetch = null;
        mixArtworkCache.clear();
        mixArtworkMissAt.clear();
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null) {
                NativeData.setHomeCacheJson(ctx, null);
            }
        } catch (Throwable ignored) {}
    }

    /** Buat playlist + id barunya. Judul tidak dibuang oleh
     *  pemanggil bila gagal: errorKind/authExpired jelas. */
    public static MutationResult createPlaylistResult(String title) {
        MutationResult out = new MutationResult();
        if (title == null || trimWs(title).isEmpty()
                || trimWs(title).length() > 200) {
            out.errorKind = "client";
            return out;
        }
        if (!loggedIn()) {
            out.errorKind = "auth";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        out = mutationOf(InnerTube.postYtmResult("playlist/create",
                payload("title", trimWs(title),
                        "privacyStatus", "PRIVATE")),
                "playlistId");
        if (out.ok && out.playlistId.isEmpty()) {
            // Sukses tanpa id tidak bisa diverifikasi.
            out.ok = false;
            out.errorKind = "invalid";
        }
        if (out.ok) invalidateAccountCaches();
        return out;
    }

    public static boolean createPlaylist(String title) {
        return createPlaylistResult(title).ok;
    }

    private static String barePlaylistId(String playlistId) {
        String pid = nz(playlistId).trim();
        if (pid.startsWith("VL")) pid = pid.substring(2);
        return pid;
    }

    public static MutationResult addToPlaylistResult(
            String playlistId, InnerTube.Song song) {
        MutationResult out = new MutationResult();
        String pid = barePlaylistId(playlistId);
        if (pid.isEmpty() || song == null
                || nz(song.videoId).isEmpty()) {
            out.errorKind = "client";
            return out;
        }
        if (!loggedIn()) {
            out.errorKind = "auth";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        JSONArray actions = new JSONArray();
        actions.put(payload("action", "ACTION_ADD_VIDEO",
                "addedVideoId", song.videoId));
        out = mutationOf(InnerTube.postYtmResult("playlist/edit",
                payload("playlistId", pid, "actions", actions)));
        out.playlistId = pid;
        if (out.ok) invalidateAccountCaches();
        return out;
    }

    /** Tambah hanya ke playlist yang terbukti milik sendiri. */
    public static MutationResult addToOwnedPlaylist(
            Item playlist, InnerTube.Song song) {
        MutationResult out = new MutationResult();
        if (playlist == null || !playlist.ownedKnown
                || !playlist.owned) {
            out.errorKind = "not-owned";
            return out;
        }
        String pid = !nz(playlist.playlistId).isEmpty()
                ? playlist.playlistId : playlist.browseId;
        return addToPlaylistResult(pid, song);
    }

    public static boolean addToPlaylist(String playlistId,
                                        InnerTube.Song song) {
        return addToPlaylistResult(playlistId, song).ok;
    }

    /**
     * Hapus satu instance lagu dari playlist sendiri.
     * setVideoId (dari Item.setVideoId detail playlist)
     * mengidentifikasi instance yang tepat bila lagu sama
     * muncul dua kali; tanpa itu server menghapus berdasarkan
     * videoId. Sukses hanya bila server menyatakannya.
     */
    public static MutationResult removeFromPlaylistResult(
            String playlistId, String videoId, String setVideoId) {
        MutationResult out = new MutationResult();
        String pid = barePlaylistId(playlistId);
        if (pid.isEmpty()
                || (nz(videoId).isEmpty()
                    && nz(setVideoId).isEmpty())) {
            out.errorKind = "client";
            return out;
        }
        if (!loggedIn()) {
            out.errorKind = "auth";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        JSONObject action = payload("action", "ACTION_REMOVE_VIDEO");
        try {
            if (!nz(setVideoId).isEmpty()) {
                action.put("setVideoId", setVideoId);
            }
            if (!nz(videoId).isEmpty()) {
                action.put("removedVideoId", videoId);
            }
        } catch (Exception ignored) {}
        JSONArray actions = new JSONArray();
        actions.put(action);
        out = mutationOf(InnerTube.postYtmResult("playlist/edit",
                payload("playlistId", pid, "actions", actions)));
        out.playlistId = pid;
        if (out.ok) invalidateAccountCaches();
        return out;
    }

    public static MutationResult removeFromPlaylist(
            Item playlist, Item song) {
        MutationResult out = new MutationResult();
        if (playlist == null || song == null) {
            out.errorKind = "client";
            return out;
        }
        if (playlist.ownedKnown && !playlist.owned) {
            out.errorKind = "not-owned";
            return out;
        }
        String pid = !nz(playlist.playlistId).isEmpty()
                ? playlist.playlistId : playlist.browseId;
        return removeFromPlaylistResult(pid, song.videoId,
                song.setVideoId);
    }

    public static boolean removeFromPlaylist(
            String playlistId, InnerTube.Song song) {
        return song != null && removeFromPlaylistResult(
                playlistId, song.videoId, "").ok;
    }

    // ---- Simpan album/playlist + subscribe artis (P23) ----

    private static MutationResult likePlaylist(
            String playlistId, boolean save) {
        MutationResult out = new MutationResult();
        String pid = barePlaylistId(playlistId);
        if (pid.isEmpty()) {
            out.errorKind = "client";
            return out;
        }
        if (!loggedIn()) {
            out.errorKind = "auth";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        JSONObject target = payload("playlistId", pid);
        out = mutationOf(InnerTube.postYtmResult(
                save ? "like/like" : "like/removelike",
                payload("target", target)), "actions");
        out.playlistId = pid;
        if (out.ok) invalidateAccountCaches();
        return out;
    }

    /** Simpan/hapus playlist dari perpustakaan akun. */
    public static MutationResult setPlaylistSaved(
            String playlistId, boolean save) {
        return likePlaylist(playlistId, save);
    }

    /**
     * Simpan/hapus album di akun. Album dikenali dari
     * playlistId OLAK item, atau target like header halaman
     * album (Detail.likePlaylistId) yang diambil segar bila
     * item belum membawanya. Gagal dinyatakan, bukan sukses
     * palsu lokal.
     */
    public static MutationResult setAlbumSaved(
            Item album, boolean save) {
        MutationResult out = new MutationResult();
        if (album == null || "podcast".equals(album.kind)) {
            // Podcast bukan album (F49).
            out.errorKind = "client";
            return out;
        }
        String pid = nz(album.playlistId);
        if (pid.isEmpty() && nz(album.browseId).startsWith("OLAK")) {
            pid = album.browseId;
        }
        if (pid.isEmpty() && !nz(album.browseId).isEmpty()) {
            Detail d = detail(album);
            if (d != null) pid = nz(d.likePlaylistId);
            if (pid.isEmpty() && d != null && d.failed) {
                out.errorKind = d.errorKind.isEmpty()
                        ? "network" : d.errorKind;
                out.authExpired = d.authExpired;
                return out;
            }
        }
        if (pid.isEmpty()) {
            out.errorKind = "invalid";
            return out;
        }
        return likePlaylist(pid, save);
    }

    public static MutationResult setAlbumSaved(
            String albumBrowseId, boolean save) {
        Item album = new Item();
        album.kind = "album";
        album.browseId = nz(albumBrowseId);
        return setAlbumSaved(album, save);
    }

    /**
     * Subscribe/unsubscribe artis di akun
     * (subscription/subscribe|unsubscribe, channelIds).
     * Bila respons memuat keadaan subscribe, keadaan itu
     * harus cocok dengan yang diminta.
     */
    public static MutationResult setArtistSubscribed(
            String artistId, boolean subscribe) {
        MutationResult out = new MutationResult();
        String id = nz(artistId).trim();
        if (!id.startsWith("UC") || id.length() <= 10) {
            out.errorKind = "client";
            return out;
        }
        if (!loggedIn()) {
            out.errorKind = "auth";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        JSONArray ids = new JSONArray();
        ids.put(id);
        InnerTube.YtmResult r = InnerTube.postYtmResult(
                subscribe ? "subscription/subscribe"
                        : "subscription/unsubscribe",
                payload("channelIds", ids));
        out = mutationOf(r, "actions");
        if (out.ok && r.json != null) {
            // Keadaan struktural saja (mega3): substring di
            // teks lain tidak menggagalkan sukses benar.
            java.util.Set<Boolean> states = new HashSet<>();
            collectBooleans(r.json, "isSubscribed", states, 0);
            if (states.size() == 1
                    && states.contains(!subscribe)) {
                out.ok = false;
                out.errorKind = "invalid";
            }
        }
        if (out.ok) invalidateAccountCaches();
        return out;
    }

    public static MutationResult setArtistSubscribed(
            Item artist, boolean subscribe) {
        return setArtistSubscribed(
                artist == null ? "" : artist.browseId, subscribe);
    }

    private static void collectBooleans(Object node, String key,
                                        java.util.Set<Boolean> out,
                                        int depth) {
        if (depth > 32 || node == null) return;
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                collectBooleans(a.opt(i), key, out, depth + 1);
            }
            return;
        }
        if (!(node instanceof JSONObject)) return;
        JSONObject o = (JSONObject) node;
        Object v = o.opt(key);
        if (v instanceof Boolean) out.add((Boolean) v);
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            collectBooleans(o.opt(it.next()), key, out, depth + 1);
        }
    }

    // ---- Lihat Artis / Lihat Album: cocok ketat (#20) ----

    /** Normalisasi nama untuk pencocokan ketat: huruf kecil,
     *  diakritik dibuang, tanda baca/spasi diringkas. */
    private static String normName(String s) {
        // Diakritik Latin dibuang, tapi mark fonemik
        // Indic/Thai/Arab/Ibrani dipertahankan (B1: Hindi
        // ki/ka/k tidak lagi sama); ZWNJ menyambung kata;
        // emoji dipertahankan sebagai pembeda.
        String t = java.text.Normalizer.normalize(nz(s),
                java.text.Normalizer.Form.NFKC);
        t = java.text.Normalizer.normalize(t,
                java.text.Normalizer.Form.NFD)
                .toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        int base = -1;
        for (int i = 0; i < t.length();) {
            int cp = t.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            boolean mark = type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK
                    || type == Character.ENCLOSING_MARK;
            if (mark) {
                boolean latinBase = base >= 0 && base < 0x2500;
                if (!latinBase && sb.length() > 0) {
                    sb.appendCodePoint(cp);
                }
                continue;
            }
            if (cp == 0x200C || cp == 0x200D) {
                continue; // ZWNJ/ZWJ menyambung, bukan pemisah
            }
            if (Character.isLetterOrDigit(cp)
                    || cp >= 0x1F000
                    || (cp >= 0x2600 && cp <= 0x27BF)) {
                sb.appendCodePoint(cp);
                base = cp;
            } else {
                sb.append(' ');
                base = -1;
            }
        }
        return trimWs(sb.toString().replaceAll("\\s+", " "));
    }

    /** Frasa utuh berbatas kata di teks ternormalisasi (B7). */
    private static boolean containsPhrase(String haystack,
                                          String phrase) {
        if (phrase == null || phrase.isEmpty()) return false;
        return (" " + nz(haystack) + " ")
                .contains(" " + phrase + " ");
    }

    private static boolean artistIdSane(String id) {
        return id != null && id.startsWith("UC") && id.length() > 10;
    }

    private static boolean albumIdSane(String id) {
        return id != null && id.length() > 8
                && (id.startsWith("MPRE") || id.startsWith("OLAK"));
    }

    /**
     * Artis lagu: id sah dipakai apa adanya; selain itu
     * hanya hasil pencarian yang namanya cocok persis
     * (ternormalisasi) dan tidak ambigu. Hasil pertama yang
     * mirip TIDAK lagi dibuka.
     */
    public static Item resolveArtist(InnerTube.Song s) {
        try {
            if (s == null) return null;
            String artist = InnerTube.cleanArtistText(
                    nz(s.artist), nz(s.artistId));
            if (artistIdSane(s.artistId)) {
                Item i = new Item();
                i.kind = "artist";
                i.browseId = s.artistId;
                i.title = artist;
                return sanitize(i);
            }
            String want = normName(artist);
            if (want.isEmpty()) return null;
            List<Item> exact = new ArrayList<>();
            for (Item a : searchGroup(2, artist)) {
                if (artistIdSane(a.browseId)
                        && want.equals(normName(a.title))) {
                    exact.add(a);
                }
            }
            if (exact.size() == 1) return exact.get(0);
            if (exact.size() > 1 && !nz(s.title).isEmpty()) {
                // Nama sama, artis beda: hanya terima bila
                // satu kandidat yang subtitle-nya menyebut
                // lagu/album lagu ini.
                List<Item> narrowed = new ArrayList<>();
                String songNorm = normName(s.title);
                String albumNorm = normName(
                        InnerTube.cleanAlbumText(
                                nz(s.album), nz(s.albumId)));
                for (Item a : exact) {
                    String sub = normName(a.subtitle);
                    if (containsPhrase(sub, songNorm)
                            || containsPhrase(sub, albumNorm)) {
                        narrowed.add(a);
                    }
                }
                if (narrowed.size() == 1) return narrowed.get(0);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Album lagu: id sah dipakai apa adanya; selain itu
     * judul album harus cocok persis dan artisnya cocok
     * (nama ternormalisasi di artist/subtitle atau artistId
     * sama). Tanpa nama album tidak menebak dari judul lagu.
     */
    public static Item resolveAlbum(InnerTube.Song s) {
        try {
            if (s == null) return null;
            // Album kosong: lengkapi ketat dari lagu yang
            // sama (judul+artis+durasi, ambigu tidak
            // ditebak) supaya Lihat Album yang selalu
            // tampil benar-benar mencari, bukan langsung
            // menyerah.
            if (InnerTube.cleanAlbumText(nz(s.album),
                    nz(s.albumId)).isEmpty()
                    && !albumIdSane(s.albumId)) {
                InnerTube.Song filled =
                        LyricsEngine.enrichAlbumStrict(s);
                if (filled != null) s = filled;
            }
            String album = InnerTube.cleanAlbumText(
                    nz(s.album), nz(s.albumId));
            String artist = InnerTube.cleanArtistText(
                    nz(s.artist), nz(s.artistId));
            if (albumIdSane(s.albumId)) {
                Item i = new Item();
                i.kind = "album";
                i.browseId = s.albumId;
                if (s.albumId.startsWith("OLAK")) {
                    i.playlistId = s.albumId;
                }
                i.title = album;
                i.artist = artist;
                i.artistId = nz(s.artistId);
                i.thumbnail = nz(s.thumbnail);
                return sanitize(i);
            }
            String wantAlbum = normName(album);
            if (wantAlbum.isEmpty()) return null;
            String wantArtist = normName(artist);
            String q = (album + " " + artist).trim();
            List<Item> exact = new ArrayList<>();
            for (Item a : searchGroup(1, q)) {
                if (!wantAlbum.equals(normName(a.title))) continue;
                boolean artistOk = wantArtist.isEmpty()
                        || wantArtist.equals(normName(a.artist))
                        || containsPhrase(normName(a.subtitle),
                                wantArtist)
                        || (!nz(s.artistId).isEmpty()
                            && nz(s.artistId).equals(a.artistId));
                if (artistOk) exact.add(a);
            }
            return exact.size() == 1 ? exact.get(0) : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
