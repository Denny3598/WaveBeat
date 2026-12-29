package com.denny.music;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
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
        public String browseId = "", playlistId = "", subtitle = "";
        public String query = ""; // v1.6.7 kartu Radio harian
        public int durationSec = 0;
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

        public InnerTube.Song toSong() {
            InnerTube.Song s = new InnerTube.Song();
            s.videoId = nz(videoId);
            s.title = nz(title);
            s.artist = nz(artist);
            s.artistId = nz(artistId);
            s.album = nz(album);
            s.albumId = nz(albumId);
            s.thumbnail = nz(thumbnail);
            s.durationSec = durationSec;
            s.musicVideoType = nz(musicVideoType);
            return s;
        }

        public static Item fromSong(InnerTube.Song s) {
            Item i = new Item();
            if (s == null) return i;
            i.kind = "song";
            i.videoId = nz(s.videoId);
            i.title = nz(s.title);
            i.artist = nz(s.artist);
            i.artistId = nz(s.artistId);
            i.album = nz(s.album);
            i.albumId = nz(s.albumId);
            i.thumbnail = nz(s.thumbnail);
            i.durationSec = s.durationSec;
            i.musicVideoType = nz(s.musicVideoType);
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
        public boolean authExpired = false;
        public String errorKind = "";
        public int droppedCount = 0;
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
        public boolean authExpired = false;
        public String errorKind = "";
        public int droppedCount = 0;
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

    private static Item sanitize(Item i) {
        if (i == null) return new Item();
        i.kind = nz(i.kind).isEmpty() ? "song" : i.kind;
        i.videoId = nz(i.videoId);
        i.title = nz(i.title);
        i.artist = nz(i.artist);
        i.artistId = nz(i.artistId);
        i.album = nz(i.album);
        i.albumId = nz(i.albumId);
        i.thumbnail = nz(i.thumbnail);
        i.browseId = nz(i.browseId);
        i.playlistId = nz(i.playlistId);
        i.subtitle = nz(i.subtitle);
        i.musicVideoType = nz(i.musicVideoType);
        i.rank = nz(i.rank);
        i.trend = nz(i.trend);
        i.query = nz(i.query);
        i.params = nz(i.params);
        i.pageType = nz(i.pageType);
        i.setVideoId = nz(i.setVideoId);
        i.tileKey = nz(i.tileKey);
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
        return rootOf(InnerTube.postYtmResult("browse", p));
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
        return rootOf(InnerTube.postYtmResult("browse", p));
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
            if (out.incomplete) sec.incomplete = true;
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

    /** Pool bersama: dulu tiap parallel() membuat pool+thread baru. */
    private static final ExecutorService PARALLEL_POOL =
            Executors.newCachedThreadPool(DAEMON);

    /**
     * Run tasks in parallel; result list aligns with tasks, null where a
     * task failed or exceeded its timeout (ms from start, per task).
     */
    private static <T> List<T> parallel(List<Callable<T>> tasks, long[] timeoutsMs) {
        List<T> out = new ArrayList<>(Collections.<T>nCopies(tasks.size(), null));
        if (tasks.isEmpty()) return out;
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> t : tasks) {
                futures.add(PARALLEL_POOL.submit(t));
            }
            long start = System.currentTimeMillis();
            for (int i = 0; i < futures.size(); i++) {
                long budget = timeoutsMs[Math.min(i, timeoutsMs.length - 1)];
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
    private static final Map<String, Object> PAGE_LOCKS =
            new ConcurrentHashMap<>();

    private static String accountKey() {
        try {
            Context ctx = InnerTube.appContext;
            if (ctx != null && Auth.isLoggedIn(ctx)) {
                String cookie = Auth.cookie(ctx);
                return "akun:" + accountName() + ":"
                        + (cookie == null ? 0 : cookie.hashCode());
            }
        } catch (Throwable ignored) {}
        return loggedIn() ? "akun:" + accountName() : "anon";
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
        moodCache = null;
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
            if (PAGE_CACHE.size() > 192) PAGE_CACHE.clear();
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
        Object lock = PAGE_LOCKS.get(fullKey);
        if (lock == null) {
            Object fresh = new Object();
            Object prev = PAGE_LOCKS.putIfAbsent(fullKey, fresh);
            lock = prev == null ? fresh : prev;
        }
        synchronized (lock) {
            hit = pageCacheGet(fullKey, copy);
            if (hit != null) return hit;
            T value = null;
            try { value = load.call(); } catch (Throwable ignored) {}
            if (value != null && cacheable.test(value)) {
                pageCachePut(fullKey, value, ttlMs, copy);
            }
            return value;
        }
    }

    /** Buang cache halaman berawalan prefix (pull-to-refresh). */
    public static void invalidatePageCache(String prefix) {
        if (prefix == null) return;
        for (String k : PAGE_CACHE.keySet()) {
            if (k.contains("|" + prefix)) PAGE_CACHE.remove(k);
        }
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
        c.musicVideoType = nz(i.musicVideoType);
        c.rank = nz(i.rank);
        c.trend = nz(i.trend);
        c.params = nz(i.params);
        c.pageType = nz(i.pageType);
        c.setVideoId = nz(i.setVideoId);
        c.owned = i.owned;
        c.ownedKnown = i.ownedKnown;
        c.tileKey = nz(i.tileKey);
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
        c.failed = s.failed;
        c.authExpired = s.authExpired;
        c.errorKind = nz(s.errorKind);
        c.droppedCount = s.droppedCount;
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
        c.artist = nz(d.artist);
        c.meta = nz(d.meta);
        c.songs = copyItems(d.songs);
        c.shelves = copySections(d.shelves);
        c.incomplete = d.incomplete;
        c.failed = d.failed;
        c.authExpired = d.authExpired;
        c.errorKind = nz(d.errorKind);
        c.droppedCount = d.droppedCount;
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
        String simple = str(o, "simpleText");
        if (!simple.isEmpty()) return simple;
        JSONArray runs = arr(o, "runs");
        if (runs == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject r = runs.optJSONObject(i);
            if (r != null) sb.append(str(r, "text"));
        }
        return sb.toString();
    }

    private static void findAll(Object node, String key, List<JSONObject> out) {
        if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) findAll(a.opt(i), key, out);
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            JSONObject hit = o.optJSONObject(key);
            if (hit != null) out.add(hit);
            Iterator<String> it = o.keys();
            while (it.hasNext()) findAll(o.opt(it.next()), key, out);
        }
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
        JSONObject last = thumbs.optJSONObject(thumbs.length() - 1);
        return last == null ? "" : str(last, "url");
    }

    private static class Nav {
        String browseId = "", videoId = "", pageType = "", params = "";
    }

    private static Nav navInfo(JSONObject endpoint) {
        Nav nav = new Nav();
        if (endpoint == null) return nav;
        JSONObject be = obj(endpoint, "browseEndpoint");
        JSONObject we = obj(endpoint, "watchEndpoint");
        if (be != null) {
            nav.browseId = str(be, "browseId");
            nav.params = str(be, "params");
            JSONObject cfg = obj(be, "browseEndpointContextSupportedConfigs");
            JSONObject mcfg = cfg == null ? null
                    : obj(cfg, "browseEndpointContextMusicConfig");
            if (mcfg != null) nav.pageType = str(mcfg, "pageType");
        }
        if (we != null) nav.videoId = str(we, "videoId");
        return nav;
    }

    /** First musicVideoType anywhere in a renderer (watchEndpoint config). */
    private static String musicVideoTypeOf(Object node) {
        if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            String t = str(o, "musicVideoType");
            if (!t.isEmpty()) return t;
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String r = musicVideoTypeOf(o.opt(it.next()));
                if (!r.isEmpty()) return r;
            }
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            for (int i = 0; i < a.length(); i++) {
                String r = musicVideoTypeOf(a.opt(i));
                if (!r.isEmpty()) return r;
            }
        }
        return "";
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
        String sub = nz(i.subtitle).trim().toLowerCase();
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
                List<Item> items = s.videoShelf
                        ? new ArrayList<>(s.items)
                        : audioOnlyItems(s.items);
                int dropped = (s.items == null ? 0 : s.items.size())
                        - items.size();
                if (!items.isEmpty()) {
                    Section ns = copySectionWithItems(s, items);
                    ns.droppedCount += Math.max(0, dropped);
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
    }

    /**
     * Album/playlist tracks that are videos: swap each to the
     * same recording's ATV audio version (strict search, cached
     * in InnerTube); tracks with no audio version are dropped
     * rather than played as video. Parallel, bounded.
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
        SwapResult out = new SwapResult();
        if (songs == null || songs.isEmpty()) return out;
        List<Future<Item>> futures = new ArrayList<>();
        for (final Item song : songs) {
            if (!isVideoSong(song)) {
                futures.add(null);
                continue;
            }
            futures.add(PARALLEL_POOL.submit(new Callable<Item>() {
                @Override public Item call() {
                    InnerTube.Song audio = InnerTube.searchAudioVersion(
                            song.title, song.artist, song.album,
                            song.videoId, song.durationSec);
                    if (audio == null || nz(audio.videoId).isEmpty()) {
                        return null; // no audio version found
                    }
                    Item swapped = copyItem(song);
                    swapped.videoId = audio.videoId;
                    swapped.musicVideoType = "MUSIC_VIDEO_TYPE_ATV";
                    if (audio.durationSec > 0) {
                        swapped.durationSec = audio.durationSec;
                    }
                    if (nz(swapped.thumbnail).isEmpty()) {
                        swapped.thumbnail = nz(audio.thumbnail);
                    }
                    return swapped;
                }
            }));
        }
        long deadline = System.currentTimeMillis() + 20000;
        for (int i = 0; i < songs.size(); i++) {
            Item song = songs.get(i);
            Future<Item> f = futures.get(i);
            if (f == null) {
                out.items.add(song);
                continue;
            }
            Item swapped = null;
            boolean timedOut = false;
            try {
                long remain = deadline - System.currentTimeMillis();
                swapped = f.get(Math.max(remain, 1),
                        TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                timedOut = true;
                f.cancel(true);
            } catch (Throwable t) {
                timedOut = true;
            }
            if (swapped != null) {
                out.items.add(swapped);
            } else {
                // Tidak ada versi audio ATAU tukar gagal/timeout:
                // lagu hilang dari daftar putar, tapi tercatat.
                out.dropped++;
                out.incomplete = true;
                if (timedOut) out.incomplete = true;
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
    private static final Pattern TYPE_WORD_RE =
            Pattern.compile("^(album|single|ep)");
    private static final Pattern SONG_TYPE_WORD_RE =
            Pattern.compile("^(lagu|video|album|single|ep)$", Pattern.CASE_INSENSITIVE);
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
            String raw = it == null ? "" : it.toString();
            if (raw.contains("playlistDeleteEndpoint")
                    || raw.contains("deletePlaylistEndpoint")
                    || raw.contains("ACTION_DELETE_PLAYLIST")
                    || raw.contains("playlistEditEndpoint")) {
                item.owned = true;
                item.ownedKnown = true;
                return;
            }
            String me = accountName().trim();
            if (subParts != null) {
                for (String part : subParts) {
                    String t = nz(part).trim();
                    if (!me.isEmpty() && t.equalsIgnoreCase(me)) {
                        item.owned = true;
                        item.ownedKnown = true;
                        return;
                    }
                }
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
        JSONObject col0 = flexColumnText(cols, 0);
        JSONObject col1 = flexColumnText(cols, 1);
        item.title = runsText(col0);
        JSONArray subRuns = col1 == null ? null : arr(col1, "runs");
        Nav nav = navInfo(obj(it, "navigationEndpoint"));
        JSONObject pid = obj(it, "playlistItemData");
        String videoId = pid == null ? "" : str(pid, "videoId");
        if (videoId.isEmpty()) videoId = nav.videoId;
        item.videoId = videoId;
        List<String> subParts = new ArrayList<>();
        if (subRuns != null) {
            for (int i = 0; i < subRuns.length(); i++) {
                JSONObject r = subRuns.optJSONObject(i);
                if (r == null) continue;
                Nav info = navInfo(obj(r, "navigationEndpoint"));
                String text = str(r, "text").trim();
                if (!text.isEmpty() && !"•".equals(text)) subParts.add(text);
                if ("MUSIC_PAGE_TYPE_ARTIST".equals(info.pageType)
                        && item.artist.isEmpty()) {
                    item.artist = text;
                    item.artistId = info.browseId;
                } else if ("MUSIC_PAGE_TYPE_ALBUM".equals(info.pageType)
                        && item.album.isEmpty()) {
                    item.album = text;
                    item.albumId = info.browseId;
                }
                if (DURATION_RE.matcher(text).matches()) {
                    item.durationSec = InnerTube.parseDuration(text);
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
                if (DURATION_PREFIX_RE.matcher(t.trim()).find()) {
                    item.durationSec = InnerTube.parseDuration(t);
                }
            }
        }
        String typeWord = subParts.isEmpty() ? "" : subParts.get(0).toLowerCase();
        String kind = "song";
        if ("MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE".equals(nav.pageType)
                || nz(nav.browseId).startsWith("MPSP")) {
            kind = "podcast"; // v1.8.2
        } else
        if ("MUSIC_PAGE_TYPE_ARTIST".equals(nav.pageType)
                || "artis".equals(typeWord)) {
            kind = "artist";
        } else if ("MUSIC_PAGE_TYPE_ALBUM".equals(nav.pageType)
                || TYPE_WORD_RE.matcher(typeWord).find()) {
            kind = "album";
        } else if (!nav.browseId.isEmpty() && videoId.isEmpty()) {
            kind = "playlist";
        }
        item.kind = kind;
        if ("song".equals(kind) && item.artist.isEmpty()) {
            List<String> cand = new ArrayList<>();
            for (String p : subParts) {
                if (SONG_TYPE_WORD_RE.matcher(p).matches()) continue;
                if (DURATION_PREFIX_RE.matcher(p).find()) continue;
                if (YEAR_RE.matcher(p).matches()) continue;
                cand.add(p);
            }
            if (!cand.isEmpty()) item.artist = cand.get(0);
            if (item.album.isEmpty() && cand.size() > 1) item.album = cand.get(1);
        }
        item.browseId = nav.browseId;
        item.params = nav.params;
        item.pageType = nav.pageType;
        if (pid != null) item.setVideoId = str(pid, "setVideoId");
        markOwnedSignals(item, it, subParts);
        item.thumbnail = thumbOf(it);
        item.subtitle = joinParts(subParts);
        item.musicVideoType = musicVideoTypeOf(it);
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
        Nav nav = navInfo(obj(it, "navigationEndpoint"));
        JSONObject subtitle = obj(it, "subtitle");
        JSONArray subRuns = subtitle == null ? null : arr(subtitle, "runs");
        List<String> parts = new ArrayList<>();
        if (subRuns != null) {
            for (int i = 0; i < subRuns.length(); i++) {
                JSONObject r = subRuns.optJSONObject(i);
                if (r == null) continue;
                Nav info = navInfo(obj(r, "navigationEndpoint"));
                String text = str(r, "text").trim();
                if (!text.isEmpty() && !"•".equals(text)) parts.add(text);
                if ("MUSIC_PAGE_TYPE_ARTIST".equals(info.pageType)
                        && item.artist.isEmpty()) {
                    item.artist = text;
                    item.artistId = info.browseId;
                }
                if ("MUSIC_PAGE_TYPE_ALBUM".equals(info.pageType)
                        && item.album.isEmpty()) {
                    item.album = text;
                    item.albumId = info.browseId;
                }
            }
        }
        String kind = "playlist";
        if ("MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE".equals(nav.pageType)
                || nz(nav.browseId).startsWith("MPSP")) kind = "podcast";
        else if (!nav.videoId.isEmpty()) kind = "song";
        else if ("MUSIC_PAGE_TYPE_ARTIST".equals(nav.pageType)) kind = "artist";
        else if ("MUSIC_PAGE_TYPE_ALBUM".equals(nav.pageType)) kind = "album";
        item.kind = kind;
        item.videoId = nav.videoId;
        item.browseId = nav.browseId;
        item.params = nav.params;
        item.pageType = nav.pageType;
        markOwnedSignals(item, it, parts);
        item.title = runsText(obj(it, "title"));
        item.thumbnail = thumbOf(it);
        item.subtitle = joinParts(parts);
        item.musicVideoType = musicVideoTypeOf(it);
        return sanitize(item);
    }

    private static Item parseMultiRow(JSONObject it) {
        Item item = new Item();
        if (it == null) return item;
        String videoId = "";
        List<JSONObject> overlays = findAll(it, "musicPlayButtonRenderer");
        if (!overlays.isEmpty()) {
            Nav nav = navInfo(obj(overlays.get(0), "playNavigationEndpoint"));
            videoId = nav.videoId;
        }
        Nav nav = navInfo(obj(it, "onTap"));
        if (videoId.isEmpty()) videoId = nav.videoId;
        item.kind = "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"
                        .equals(nav.pageType)
                        || nz(nav.browseId).startsWith("MPSP")
                ? "podcast"
                : videoId.isEmpty() ? "playlist" : "song";
        item.videoId = videoId;
        item.browseId = nav.browseId;
        item.params = nav.params;
        item.pageType = nav.pageType;
        item.title = runsText(obj(it, "title"));
        item.artist = runsText(obj(it, "secondTitle"));
        item.thumbnail = thumbOf(it);
        item.subtitle = runsText(obj(it, "subtitle"));
        item.musicVideoType = musicVideoTypeOf(it);
        // v1.8.2 durasi episode: playbackProgress.durationText
        // ("1 j, 17 mnt") -- parse jam/menit/detik Indonesia.
        JSONObject pp = obj(it, "playbackProgress");
        String durText = pp == null ? ""
                : runsText(obj(pp, "durationText"));
        if (!durText.isEmpty()) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d+)\\s*(j|mnt|dtk|h|min|s)\\b")
                    .matcher(durText.toLowerCase());
            int sec = 0;
            while (m.find()) {
                int v = Integer.parseInt(m.group(1));
                String u = m.group(2);
                sec += ("j".equals(u) || "h".equals(u)) ? v * 3600
                        : ("mnt".equals(u) || "min".equals(u)) ? v * 60 : v;
            }
            if (sec > 0) item.durationSec = sec;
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
        return sanitize(i);
    }

    private static List<Item> shelfItems(JSONObject shelf) {
        List<Item> items = new ArrayList<>();
        JSONArray contents = shelf == null ? null : arr(shelf, "contents");
        if (contents == null) return items;
        for (int i = 0; i < contents.length(); i++) {
            JSONObject c = contents.optJSONObject(i);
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

    /** Item gridRenderer (Sorotan / Selengkapnya / hero). */
    private static List<Item> gridItems(JSONObject grid) {
        List<Item> items = new ArrayList<>();
        JSONArray arrItems = grid == null ? null : arr(grid, "items");
        if (arrItems == null) return items;
        for (int i = 0; i < arrItems.length(); i++) {
            JSONObject c = arrItems.optJSONObject(i);
            if (c == null) continue;
            JSONObject list = obj(c, "musicResponsiveListItemRenderer");
            JSONObject two = obj(c, "musicTwoRowItemRenderer");
            JSONObject multi = obj(c, "musicMultiRowListItemRenderer");
            Item item = null;
            if (list != null) item = parseListItem(list);
            else if (two != null) item = parseTwoRow(two);
            else if (multi != null) item = parseMultiRow(multi);
            if (item != null && !item.title.isEmpty()) items.add(item);
        }
        return items;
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
                    if (!nav.browseId.isEmpty()) return nav;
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
        if (nz(sec.moreBrowseId).isEmpty()) {
            sec.moreBrowseId = nz(nav.browseId);
        }
        if (nz(sec.moreParams).isEmpty()) {
            sec.moreParams = nz(nav.params);
        }
    }

    private static List<Section> parseShelves(JSONObject root) {
        List<Section> shelves = new ArrayList<>();
        if (root == null) return shelves;
        Set<String> seen = new HashSet<>();
        String[] carouselKeys = {"musicCarouselShelfRenderer",
                "musicImmersiveCarouselShelfRenderer"};
        for (String key : carouselKeys) {
            for (JSONObject sh : findAll(root, key)) {
                JSONObject header = obj(sh, "header");
                JSONObject h = header == null ? null
                        : obj(header, "musicCarouselShelfBasicHeaderRenderer");
                String title = h == null ? "" : runsText(obj(h, "title"));
                String sub = "";
                if (h != null) {
                    sub = runsText(obj(h, "strapline"));
                    if (sub.isEmpty()) sub = runsText(obj(h, "subtitle"));
                }
                Section sec = addShelf(shelves, seen, title, sub,
                        shelfItems(sh), "carousel");
                applyShelfMore(sec, shelfMoreNav(sh, h));
            }
        }
        for (JSONObject g : findAll(root, "gridRenderer")) {
            JSONObject header = obj(g, "header");
            JSONObject gh = header == null ? null
                    : obj(header, "gridHeaderRenderer");
            String title = gh == null ? ""
                    : runsText(obj(gh, "title"));
            Section sec = addShelf(shelves, seen, title, "",
                    gridItems(g), "grid");
            applyShelfMore(sec, shelfMoreNav(g, gh));
        }
        for (String key : new String[]{"musicShelfRenderer",
                "musicPlaylistShelfRenderer"}) {
            for (JSONObject sh : findAll(root, key)) {
                Section sec = addShelf(shelves, seen,
                        runsText(obj(sh, "title")), "",
                        shelfItems(sh),
                        "musicPlaylistShelfRenderer".equals(key)
                                ? "playlistShelf" : "shelf");
                applyShelfMore(sec, shelfMoreNav(sh, null));
            }
        }
        return shelves;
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
            Section sec = addShelf(shelves, seen, title, "",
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
                    runsText(obj(shelf, "title")), "",
                    shelfItems(shelf), shelfKind);
            applyShelfMore(sec, shelfMoreNav(shelf, null));
            return;
        }
        Iterator<String> it = o.keys();
        while (it.hasNext()) walkShelves(o.opt(it.next()), shelves, seen);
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
        StringBuilder key = new StringBuilder(nz(title));
        for (Item i : items) {
            key.append('|').append(nz(i.kind)).append(':')
                    .append(!nz(i.videoId).isEmpty() ? i.videoId
                            : !nz(i.browseId).isEmpty() ? i.browseId
                            : nz(i.title));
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
            Pattern.compile("dengarkan lagi|listen again", Pattern.CASE_INSENSITIVE);
    private static final Pattern LAGU_PREFIX_RE =
            Pattern.compile("^lagu", Pattern.CASE_INSENSITIVE);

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

    private static Section cleanHomeShelf(Section s, int minItems) {
        if (s == null || nz(s.title).isEmpty() || isPodcastShelf(s)) return null;
        // Audio-only Beranda: no video shelf at all (struktural
        // maupun judul id/en).
        if (s.videoShelf || Pattern.compile("video musik|music videos",
                Pattern.CASE_INSENSITIVE).matcher(s.title).find()) return null;
        Set<String> seen = new HashSet<>();
        List<Item> items = new ArrayList<>();
        int dropped = 0;
        for (Item i : s.items == null ? Collections.<Item>emptyList() : s.items) {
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
            String id = homeItemId(i);
            if (id.isEmpty() || !seen.add(id)) continue;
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
            String key = shelf.title.trim().toLowerCase() + "|"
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
        boolean authExpired = false;
        String errorKind = "";
    }

    private static HomeSource fetchHomeFeedResult() {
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
        for (int page = 0; page < 3 && shelves.size() < 16 && root != null; page++) {
            List<JSONObject> lists = findAll(root, "sectionListRenderer");
            String cont = "";
            if (!lists.isEmpty()) {
                JSONArray conts = arr(lists.get(0), "continuations");
                JSONObject firstCont = conts == null || conts.length() == 0
                        ? null : conts.optJSONObject(0);
                JSONObject next = firstCont == null ? null
                        : obj(firstCont, "nextContinuationData");
                if (next != null) cont = str(next, "continuation");
            }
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
        }
        out.sections = shelves;
        if (shelves.isEmpty()) {
            out.failed = true;
            out.incomplete = true;
            if (out.errorKind.isEmpty()) out.errorKind = "empty";
        }
        return out;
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
        int start = (int) ((System.currentTimeMillis() / 86400000L) % picks.size());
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
        List<Callable<HomeSource>> tasks = new ArrayList<>();
        tasks.add(new Callable<HomeSource>() {
            @Override public HomeSource call() {
                return fetchHomeFeedResult();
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
        List<Callable<HomeSource>> tasks = homeSourceTasks();
        long[] budgets = {20000, 12000, 12000, 12000, 14000};
        List<Future<HomeSource>> futures = new ArrayList<>();
        for (Callable<HomeSource> t : tasks) {
            futures.add(PARALLEL_POOL.submit(t));
        }
        long start = System.currentTimeMillis();
        List<HomeSource> groups =
                new ArrayList<>(Collections.<HomeSource>nCopies(5, null));
        try {
            try {
                groups.set(0, futures.get(0).get(budgets[0],
                        TimeUnit.MILLISECONDS));
            } catch (Throwable t) {
                futures.get(0).cancel(true);
            }
            for (int i = 1; i < futures.size(); i++) {
                if (futures.get(i).isDone()) {
                    try { groups.set(i, futures.get(i).get()); }
                    catch (Throwable ignored) {}
                }
            }
            SectionsResult early = assembleHomeResult(groups);
            early.incomplete = true;
            for (Section sec : early.sections) sec.incomplete = true;
            if (!early.sections.isEmpty() && cb != null) {
                try { cb.accept(early, false); }
                catch (Throwable ignored) {}
            }
            for (int i = 1; i < futures.size(); i++) {
                if (groups.get(i) != null) continue;
                long remain = start + budgets[i]
                        - System.currentTimeMillis();
                try {
                    groups.set(i, futures.get(i).get(
                            Math.max(remain, 1),
                            TimeUnit.MILLISECONDS));
                } catch (Throwable t) {
                    futures.get(i).cancel(true);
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

    private static final int HOME_CACHE_VERSION = 3;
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
                    out.add(sec);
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
            for (Section s : sections) {
                if (arr.length() >= HOME_CACHE_MAX_SECTIONS) break;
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
    private static JSONObject itemToCacheJson(Item i) throws Exception {
        JSONObject o = new JSONObject();
        putCacheField(o, "kind", i.kind);
        putCacheField(o, "videoId", i.videoId);
        o.put("title", cacheField(i.title));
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
        return o;
    }

    private static Item itemFromCacheJson(JSONObject o) {
        Item i = new Item();
        i.kind = cacheField(str(o, "kind"));
        if (i.kind.isEmpty()) i.kind = "song";
        i.videoId = cacheField(str(o, "videoId"));
        i.title = cacheField(str(o, "title"));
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
        return i;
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

    /** Never null; an over-long field is corrupt, so it reads as "". */
    private static String cacheField(String s) {
        String v = nz(s);
        return v.length() > HOME_CACHE_MAX_FIELD ? "" : v;
    }

    // ---- Jelajahi moods (fetchMoods + moodCover) ------------------------------

    private static volatile List<Mood> moodCache = null;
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
        List<Mood> cached = moodCache;
        if (cached != null && !cached.isEmpty()) return cached;
        synchronized (Api.class) {
            cached = moodCache;
            if (cached != null && !cached.isEmpty()) return cached;
            List<Mood> moods = fetchMoods();
            if (!moods.isEmpty()) moodCache = moods;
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
            boolean shortcut = false;
            for (Mood b : gridButtons.get(i)) {
                if (later.contains(b.browseId + "|" + b.params)) {
                    shortcut = true;
                    break;
                }
            }
            // Pintasan dikenali struktural (tombolnya muncul
            // lagi di section berikut), bukan judul "For you"
            // bahasa tertentu.
            if (!shortcut) {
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
        moodCoversLoaded = true;
        try {
            Context ctx = InnerTube.appContext;
            if (ctx == null) return;
            JSONObject saved = new JSONObject(
                    NativeData.getRaw(ctx, "music-mood-covers", "{}"));
            Iterator<String> it = saved.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = str(saved, k);
                if (!v.isEmpty()) moodCoverCache.put(k, v);
            }
        } catch (Throwable ignored) {}
    }

    private static void saveMoodCovers() {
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
    }

    /** Shelves of any browse page (mood category, explore, ...). */
    /** Cache rak hanya untuk hasil lengkap berisi; hasil
     *  sebagian/gagal/kosong tidak pernah jadi final. */
    private static boolean sectionsCacheable(SectionsResult v) {
        return v != null && !v.incomplete && !v.failed
                && v.sections != null && !v.sections.isEmpty();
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
        if (!nz(i.browseId).isEmpty()) return "b:" + i.browseId;
        if (!nz(i.videoId).isEmpty()) return "v:" + i.videoId;
        return "t:" + nz(i.title).trim().toLowerCase()
                + "|" + nz(i.artist).trim().toLowerCase();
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
            Item item = null;
            if (list != null) item = parseListItem(list);
            else if (two != null) item = parseTwoRow(two);
            else if (multi != null) item = parseMultiRow(multi);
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
        if (!appends.isEmpty()) {
            for (JSONObject a : appends) {
                out.addAll(rendererArrayItems(
                        arr(a, "continuationItems")));
            }
            return out;
        }
        List<JSONObject> grids = findAll(root, "gridContinuation");
        if (!grids.isEmpty()) {
            for (JSONObject g : grids) {
                JSONArray items = arr(g, "items");
                if (items == null) items = arr(g, "contents");
                out.addAll(rendererArrayItems(items));
            }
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
                InnerTube.YtmResult r =
                        InnerTube.postYtmResult("browse", p);
                more = r.ok ? r.json : null;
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
            String nextToken = gridContinuationToken(more, true);
            String vd = responseVisitorData(more);
            if (!vd.isEmpty()) visitorData = vd;
            if (added == 0) {
                // Halaman berikut tidak menambah apa-apa:
                // berhenti. Bila server masih memberi token,
                // hasilnya belum tentu lengkap.
                if (!nextToken.isEmpty()) incomplete = true;
                break;
            }
            if (nextToken.equals(token)) {
                incomplete = true;
                break;
            }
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
        GridResult out = cachedPage(
                "grid|" + nz(browseId) + "|" + nz(params),
                5 * 60 * 1000L,
                () -> browseGridResultUncached(browseId, params),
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
            String browseId, String params) {
        try {
            return loadGridContinuation(
                    browseRoot(browseId, params), 40, true,
                    (root, continuation) -> {
                        if (continuation) {
                            return gridContinuationItems(root);
                        }
                        List<Item> items = new ArrayList<>();
                        for (Section s : parseShelvesOrdered(root)) {
                            items.addAll(s.items);
                        }
                        return items;
                    }, null);
        } catch (Throwable t) {
            return new GridResult(new ArrayList<>(), true);
        }
    }

    /**
     * Versi audio resmi lagu video (rak Video musik):
     * tukar ke ATV, tidak pernah memutar versi video.
     * Null bila tidak ada versi audio.
     */
    public static Item audioVersion(Item item) {
        try {
            if (item == null) return null;
            if (!isVideoSong(item)) return item;
            InnerTube.Song audio = InnerTube.searchAudioVersion(
                    item.title, item.artist, item.album,
                    item.videoId, item.durationSec);
            if (audio == null || nz(audio.videoId).isEmpty()) return null;
            Item out = new Item();
            out.kind = "song";
            out.videoId = audio.videoId;
            out.title = nz(item.title);
            out.artist = nz(item.artist).isEmpty()
                    ? nz(audio.artist) : item.artist;
            out.artistId = nz(item.artistId);
            out.album = nz(item.album);
            out.albumId = nz(item.albumId);
            out.thumbnail = nz(item.thumbnail).isEmpty()
                    ? nz(audio.thumbnail) : item.thumbnail;
            out.durationSec = audio.durationSec > 0
                    ? audio.durationSec : item.durationSec;
            out.musicVideoType = "MUSIC_VIDEO_TYPE_ATV";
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

    private static final Pattern ADD_PODCAST_RE =
            Pattern.compile("^(tambah|add) podcast$", Pattern.CASE_INSENSITIVE);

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
            try { load.done.await(); }
            catch (InterruptedException e) {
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
            if (!result.incomplete && !result.failed
                    && result.items != null
                    && !result.items.isEmpty()) {
            pageCachePut(fullKey, result, 3 * 60 * 1000L,
                    Api::copyGridResult);
        }
        synchronized (LIBRARY_LOADS) {
            load.result = copyGridResult(result);
            LIBRARY_LOADS.remove(fullKey, load);
        }
        load.done.countDown();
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
        for (Item i : candidates) {
            if (i == null || nz(i.title).isEmpty()) continue;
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
        String[] tries = {nz(tile == null ? "" : tile.query),
                nz(tile == null ? "" : tile.title),
                id ? "lagu populer Indonesia"
                        : "popular songs " + ContentLocale.gl()};
        GridResult last = new GridResult(new ArrayList<>(), true);
        last.failed = true;
        last.errorKind = "empty";
        for (String q : tries) {
            if (q.isEmpty()) continue;
            SearchResult found = searchResult(q);
            List<Item> songs = new ArrayList<>();
            for (Section sec : found.sections) {
                if (!"Lagu".equals(sec.title)) continue;
                for (Item i : sec.items) {
                    if ("song".equals(i.kind)
                            && !nz(i.videoId).isEmpty()) songs.add(i);
                }
            }
            SwapResult swapped = swapVideoSongsResult(songs);
            if (!swapped.items.isEmpty()) {
                GridResult out = new GridResult(swapped.items,
                        swapped.incomplete || found.incomplete);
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

    private static final Pattern MIX_RE =
            Pattern.compile("mix", Pattern.CASE_INSENSITIVE);
    private static final Pattern YOUR_MIX_RE =
            Pattern.compile("mix anda|your mix", Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> mixArtworkCache =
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

    private static boolean isMixShelf(Section sh) {
        if (sh == null || sh.items == null || sh.items.isEmpty()) {
            return false;
        }
        int mixes = 0;
        for (Item i : sh.items) if (isMixItem(i)) mixes++;
        return mixes * 2 >= sh.items.size()
                || MIX_RE.matcher(nz(sh.title)).find();
    }

    public static List<Section> radioShelves() {
        return radioShelvesResult().sections;
    }

    /** Rak Radio + status: sumber yang gagal/timeout
     *  membuat hasil incomplete dan tidak di-cache final. */
    public static SectionsResult radioShelvesResult() {
        return cachedSections("radio",
                Api::radioShelvesUncached);
    }

    private static SectionsResult radioShelvesUncached() {
        List<Section> shelves = new ArrayList<>();
        List<String> failedSources = new ArrayList<>();
        boolean authExpired = false;
        String errorKind = "";
        Future<RootResult> homeFut = PARALLEL_POOL.submit(
                () -> browseResult("FEmusic_home", null));
        Future<GridResult> libFut = loggedIn()
                ? PARALLEL_POOL.submit(
                        () -> libraryResult("playlist", null))
                : null;
        Future<List<Mood>> moodFut = PARALLEL_POOL.submit(
                Api::moodsRaw);
        long radioStart = System.currentTimeMillis();
        List<Section> homeShelves = new ArrayList<>();
        try {
            RootResult got = homeFut.get(15000,
                    TimeUnit.MILLISECONDS);
            if (got == null || got.failed) {
                failedSources.add("home");
                authExpired |= got != null && got.authExpired;
                if (got != null) errorKind = got.errorKind;
            } else {
                homeShelves = parseShelves(got.root);
            }
        } catch (Throwable t) {
            homeFut.cancel(true);
            failedSources.add("home");
            errorKind = "timeout";
        }
        for (Section sh : homeShelves) {
            if (isMixShelf(sh) && !sh.items.isEmpty()) {
                List<Item> items = new ArrayList<>();
                for (Item i : sh.items) {
                    Item c = copyItem(i);
                    if ("playlist".equals(c.kind)) c.kind = "mix";
                    if (!isVideoSong(c)) items.add(c);
                }
                if (!items.isEmpty()) {
                    shelves.add(copySectionWithItems(sh, items));
                }
            }
        }
        if (libFut != null) {
            List<Item> mixes = new ArrayList<>();
            try {
                long remain = radioStart + 15000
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
                    for (Item i : got.items) {
                        if (isMixItem(i)
                                || MIX_RE.matcher(nz(i.title)).find()) {
                            Item c = copyItem(i);
                            if ("playlist".equals(c.kind)) {
                                c.kind = "mix";
                            }
                            mixes.add(c);
                        }
                    }
                }
            } catch (Throwable t) {
                libFut.cancel(true);
                failedSources.add("library");
                if (errorKind.isEmpty()) errorKind = "timeout";
            }
            boolean hasYourMix = false;
            for (Section sh : shelves) {
                if (YOUR_MIX_RE.matcher(nz(sh.title)).find()
                        || isMixShelf(sh)) {
                    hasYourMix = true;
                }
            }
            if (!mixes.isEmpty() && !hasYourMix) {
                Section your = new Section("Mix Anda", "", mixes);
                your.shelfKind = "synthetic";
                shelves.add(0, your);
            }
        }
        List<Mood> moodList = new ArrayList<>();
        try {
            long remain = radioStart + 15000
                    - System.currentTimeMillis();
            List<Mood> got = moodFut.get(Math.max(remain, 1),
                    TimeUnit.MILLISECONDS);
            if (got != null) moodList = got;
            if (moodList.isEmpty()) {
                failedSources.add("mood");
                if (errorKind.isEmpty()) errorKind = "empty";
            }
        } catch (Throwable t) {
            moodFut.cancel(true);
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
                        for (Item i : sh.items) {
                            String k = !nz(i.browseId).isEmpty()
                                    ? i.browseId
                                    : !nz(i.videoId).isEmpty()
                                            ? i.videoId : i.title;
                            if (!nz(i.browseId).isEmpty()
                                    && seen.add(k)) {
                                Item c = copyItem(i);
                                if ("playlist".equals(c.kind)) {
                                    c.kind = "mix";
                                }
                                items.add(c);
                            }
                        }
                    }
                    if (items.isEmpty()) {
                        return sectionsResult(new ArrayList<>(),
                                true, true, false, "empty", null);
                    }
                    if (items.size() > 14) {
                        items = new ArrayList<>(
                                items.subList(0, 14));
                    }
                    Section sec = new Section(name, "", items);
                    sec.shelfKind = "synthetic";
                    List<Section> one = new ArrayList<>();
                    one.add(sec);
                    return sectionsResult(one, false, false,
                            false, "", null);
                }
            });
        }
        for (SectionsResult part : parallel(tasks, 15000)) {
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
            shelves.addAll(part.sections);
        }
        boolean incomplete = !failedSources.isEmpty();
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
                        byId.put(i.browseId, i.thumbnail);
                    }
                }
            }
            for (Map.Entry<String, PageEntry> e
                    : PAGE_CACHE.entrySet()) {
                if (!e.getKey().endsWith("|radio")) continue;
                Object v = e.getValue().value;
                List<?> cachedSections = v instanceof SectionsResult
                        ? ((SectionsResult) v).sections
                        : v instanceof List ? (List<?>) v : null;
                if (cachedSections == null) continue;
                for (Object o : cachedSections) {
                    if (!(o instanceof Section)) continue;
                    for (Item i : ((Section) o).items) {
                        String url = byId.get(i.browseId);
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

    /** Official mix artwork: header thumbnail of the mix page. */
    private static boolean fillMixArtwork(List<Section> shelves) {
        boolean changed = false;
        Map<String, List<Item>> needById =
                new java.util.LinkedHashMap<>();
        for (Section sh : shelves) {
            for (Item i : sh.items) {
                if (nz(i.thumbnail).isEmpty()
                        && !nz(i.browseId).isEmpty()) {
                    String cached = mixArtworkCache.get(i.browseId);
                    if (cached != null) {
                        if (!cached.isEmpty()) {
                            i.thumbnail = cached;
                            changed = true;
                        }
                    } else {
                        List<Item> list = needById.get(i.browseId);
                        if (list == null) {
                            list = new ArrayList<>();
                            needById.put(i.browseId, list);
                        }
                        list.add(i);
                    }
                }
            }
        }
        if (needById.isEmpty()) return changed;
        List<String> ids = new ArrayList<>(needById.keySet());
        List<Callable<String>> tasks = new ArrayList<>();
        for (final String browseId : ids) {
            tasks.add(new Callable<String>() {
                @Override public String call() {
                    JSONObject root = browseRoot(browseId, null);
                    Header head = headerInfo(root);
                    return head == null ? "" : head.thumbnail;
                }
            });
        }
        List<String> urls = parallel(tasks, 15000);
        for (int i = 0; i < ids.size(); i++) {
            String url = urls.get(i) == null ? "" : urls.get(i);
            mixArtworkCache.put(ids.get(i), url);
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
        if (kind == 0 && !nz(i.videoId).isEmpty()
                && !isVideoSong(i)) {
            i.kind = "song";
            return true;
        } else if (kind == 1 && !nz(i.browseId).isEmpty()) {
            if ("song".equals(i.kind)) i.kind = "album";
            return true;
        } else if (kind == 2 && !nz(i.browseId).isEmpty()) {
            i.kind = "artist";
            return true;
        } else if (kind == 3 && !nz(i.browseId).isEmpty()) {
            i.kind = "playlist";
            if (nz(i.playlistId).isEmpty()
                    && i.browseId.startsWith("VL")) {
                i.playlistId = i.browseId.substring(2);
            }
            return true;
        } else if (kind == 4 && !nz(i.browseId).isEmpty()) {
            i.kind = "podcast";
            return true;
        } else if (kind == 5 && !nz(i.videoId).isEmpty()
                && !isVideoSong(i)) {
            i.kind = "song"; // episode
            return true;
        }
        return false;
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
            String key = !nz(i.videoId).isEmpty()
                    ? i.videoId : i.browseId;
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
        collectSearchItems(kind,
                findAll(r.json, "musicResponsiveListItemRenderer"),
                out.items, new HashSet<>());
        return out;
    }

    private static List<Item> searchGroup(int kind, String q) {
        return searchGroupResult(kind, q).items;
    }

    private static SearchResult buildSearchResult(
            List<SearchGroupResult> groups) {
        List<List<Item>> items = new ArrayList<>();
        SearchResult out = new SearchResult();
        for (int k = 0; k < 6; k++) {
            SearchGroupResult g = groups != null && k < groups.size()
                    ? groups.get(k) : null;
            if (g == null) {
                items.add(new ArrayList<>());
                out.failedGroups.add(SEARCH_GROUP_NAMES[k]);
                out.incomplete = true;
                if (out.errorKind.isEmpty()) {
                    out.errorKind = "timeout";
                }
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
        final String q = query.trim();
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
        if ("Lagu".equalsIgnoreCase(t)) return 0;
        if ("Album & Single".equalsIgnoreCase(t)) return 1;
        if ("Artis".equalsIgnoreCase(t)) return 2;
        if ("Playlist".equalsIgnoreCase(t)) return 3;
        if ("Podcast".equalsIgnoreCase(t)) return 4;
        if ("Episode".equalsIgnoreCase(t)) return 5;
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
        final String q = nz(query).trim();
        final int kind = searchKindOfTitle(sectionTitle);
        if (q.isEmpty() || kind < 0) {
            return new GridResult(new ArrayList<>(), false);
        }
        GridResult out = cachedPage(
                "search-all|" + kind + "|" + q.toLowerCase(),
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
        collectSearchItems(kind,
                findAll(root, "musicResponsiveListItemRenderer"),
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
            if (added == 0) {
                if (!nextToken.isEmpty()) {
                    incomplete = true;
                    errorKind = "continuation";
                }
                break;
            }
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
        String query = nz(q).trim();
        if (query.isEmpty()) return new SearchResult();
        SearchResult out = cachedPage(
                "search|" + query.toLowerCase(),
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
        String query = nz(q).trim();
        if (query.isEmpty()) {
            if (cb != null) cb.accept(new SearchResult(), true);
            return;
        }
        String fullKey = pageKey("search|" + query.toLowerCase());
        SearchResult hit = pageCacheGet(fullKey,
                Api::copySearchResult);
        if (hit != null) {
            if (cb != null) cb.accept(hit, true);
            return;
        }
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
            try {
                Future<SearchPart> f = done.poll(wait,
                        TimeUnit.MILLISECONDS);
                if (f == null) break;
                remaining--;
                SearchPart part = f.get();
                if (part != null) groups.set(part.kind, part.result);
                if (remaining > 0 && cb != null) {
                    SearchResult partial = buildSearchResult(groups);
                    partial.incomplete = true;
                    if (!partial.sections.isEmpty()) {
                        try { cb.accept(partial, false); }
                        catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable t) {
                remaining--;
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
        if (cb != null) {
            try { cb.accept(out, true); } catch (Throwable ignored) {}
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
        String thumbnail = "", strapline = "";
    }

    private static Header headerInfo(JSONObject root) {
        if (root == null) return null;
        List<JSONObject> heads = new ArrayList<>();
        heads.addAll(findAll(root, "musicResponsiveHeaderRenderer"));
        heads.addAll(findAll(root, "musicDetailHeaderRenderer"));
        heads.addAll(findAll(root, "musicImmersiveHeaderRenderer"));
        if (heads.isEmpty()) return null;
        JSONObject h = heads.get(0);
        Header head = new Header();
        head.title = runsText(obj(h, "title"));
        head.subtitle = runsText(obj(h, "subtitle"));
        head.second = runsText(obj(h, "secondSubtitle"));
        head.strapline = runsText(obj(h, "straplineTextOne"));
        if (head.strapline.isEmpty()) {
            head.strapline = runsText(obj(h, "strapline"));
        }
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
    }

    private static ContinuationStatus loadPlaylistContinuation(
            JSONObject root) {
        ContinuationStatus status = new ContinuationStatus();
        try {
            List<JSONObject> shelves = findAll(root, "musicPlaylistShelfRenderer");
            // v1.8.2 detail podcast: episode di musicShelfRenderer
            // format lama (continuations nextContinuationData),
            // respons musicShelfContinuation -- jalur sama.
            if (shelves.isEmpty())
                shelves = findAll(root, "musicShelfRenderer");
            if (shelves.isEmpty()) return status;
            JSONObject shelf = shelves.get(0);
            String visitorData = responseVisitorData(root);
            Set<String> usedTokens = new HashSet<>();
            for (int page = 0; ; page++) {
                JSONArray contents = arr(shelf, "contents");
                String cont = playlistContToken(contents, shelf);
                if (cont.isEmpty()) break;
                if (page >= 50 || !usedTokens.add(cont)) {
                    // Batas aman/ token berulang: sebagian,
                    // dinyatakan, bukan diam-diam final.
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
                InnerTube.YtmResult moreResult =
                        InnerTube.postYtmResult("browse", payload);
                if (!moreResult.ok) {
                    status.incomplete = true;
                    status.authExpired = moreResult.authExpired;
                    status.errorKind = nz(moreResult.errorKind);
                    break;
                }
                JSONObject more = moreResult.json;
                String vd = responseVisitorData(more);
                if (!vd.isEmpty()) visitorData = vd;
                // Format baru: appendContinuationItemsAction.
                JSONArray moreContents = null;
                JSONObject contShelf = null;
                JSONArray actions = arr(more, "onResponseReceivedActions");
                if (actions != null) {
                    for (int i = 0; i < actions.length(); i++) {
                        JSONObject a = actions.optJSONObject(i);
                        JSONObject append = a == null ? null
                                : obj(a, "appendContinuationItemsAction");
                        JSONArray items = append == null ? null
                                : arr(append, "continuationItems");
                        if (items != null && items.length() > 0) {
                            moreContents = items;
                            break;
                        }
                    }
                }
                if (moreContents == null) {
                    // Format lama: musicPlaylistShelfContinuation.
                    List<JSONObject> contShelves =
                            findAll(more, "musicPlaylistShelfContinuation");
                    if (contShelves.isEmpty())
                        contShelves = findAll(more,
                                "musicShelfContinuation");
                    if (contShelves.isEmpty()) {
                        status.incomplete = true;
                        status.errorKind = "continuation";
                        break;
                    }
                    contShelf = contShelves.get(0);
                    moreContents = arr(contShelf, "contents");
                }
                if (moreContents == null || moreContents.length() == 0) {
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
                    merged.put(it);
                    if (!isContinuationItem(it)) added++;
                }
                shelf.put("contents", merged);
                if (contShelf != null) {
                    Object nextConts = contShelf.opt("continuations");
                    if (nextConts == null || nextConts == JSONObject.NULL) {
                        shelf.remove("continuations");
                    } else {
                        shelf.put("continuations", nextConts);
                    }
                } else {
                    shelf.remove("continuations");
                }
                if (added == 0) {
                    String next = playlistContToken(
                            arr(shelf, "contents"), shelf);
                    if (!next.isEmpty()) {
                        status.incomplete = true;
                        status.errorKind = "continuation";
                    }
                    break;
                }
            }
            // Buang continuation item sisa (halaman terakhir /
            // cap tercapai) supaya tidak ikut terparse.
            JSONArray contents = arr(shelf, "contents");
            if (contents != null && contents.length() > 0
                    && isContinuationItem(
                            contents.opt(contents.length() - 1))) {
                JSONArray cleaned = new JSONArray();
                for (int i = 0; i < contents.length(); i++) {
                    Object it = contents.opt(i);
                    if (!isContinuationItem(it)) cleaned.put(it);
                }
                shelf.put("contents", cleaned);
            }
        } catch (Throwable t) {
            status.incomplete = true;
            if (status.errorKind.isEmpty()) {
                status.errorKind = "network";
            }
        }
        return status;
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
                        if (nz(i.artist).isEmpty()) {
                            i.artist = nz(artistName);
                        }
                    }
                    if (all.size() > 24) {
                        all = new ArrayList<>(all.subList(0, 24));
                    }
                    SwapResult swapped = swapVideoSongsResult(all);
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
        d.artist = headArtist;
        d.browseId = nz(item.browseId);
        d.playlistId = nz(item.playlistId);
        for (Section sh : shelves) {
            Section c = copySection(sh);
            c.items.removeIf(i -> "song".equals(i.kind)
                    && !nz(i.musicVideoType).isEmpty()
                    && !"MUSIC_VIDEO_TYPE_ATV"
                            .equals(i.musicVideoType));
            if (!c.items.isEmpty()) d.shelves.add(c);
        }
        d.incomplete = true; // tampilan bertahap, belum final
        int topIdx = artistTopSongsIndex(d.shelves);
        for (int si = 0; si < d.shelves.size(); si++) {
            if (si != topIdx) continue;
            Section sh = d.shelves.get(si);
            for (Item i : sh.items) {
                if ("song".equals(i.kind)
                        && !nz(i.videoId).isEmpty()) {
                    Item c = copyItem(i);
                    if (nz(c.artist).isEmpty()) c.artist = headTitle;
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
            Item item,
            java.util.function.Consumer<Detail> early) {
        if (item == null || nz(item.browseId).isEmpty()) {
            Detail d = new Detail();
            d.failed = true;
            d.incomplete = true;
            d.errorKind = "client";
            return d;
        }
        Detail out = cachedPage(
                "detail|" + nz(item.kind) + "|" + nz(item.browseId)
                        + "|" + nz(item.params),
                5 * 60 * 1000L,
                () -> detailUncached(item, early),
                Api::copyDetail,
                // Kosong/sebagian/gagal tidak di-cache final.
                v -> v != null && !v.incomplete && !v.failed
                        && ((v.songs != null && !v.songs.isEmpty())
                            || (v.shelves != null
                                && !v.shelves.isEmpty())));
        if (out == null) {
            out = new Detail();
            out.kind = nz(item.kind);
            out.title = nz(item.title);
            out.browseId = nz(item.browseId);
            out.failed = true;
            out.incomplete = true;
            out.errorKind = "network";
        }
        return out;
    }

    /** Keadaan simpan/subscribe + target like dari header,
     *  struktural dari toggleButtonRenderer (bahasa apa pun). */
    private static void applyHeaderToggleState(Detail d,
                                               JSONObject root) {
        try {
            for (JSONObject t : findAll(root,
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
                String raw = t.toString();
                if (raw.contains("subscribeEndpoint")
                        || raw.contains("unsubscribeEndpoint")) {
                    d.subscribedKnown = true;
                    d.subscribed = toggled;
                }
            }
            if (d.likePlaylistId.isEmpty()) {
                for (JSONObject like : findAll(root, "likeEndpoint")) {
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

    private static Detail detailUncached(
            Item item,
            java.util.function.Consumer<Detail> early) {
        Detail d = new Detail();
        d.kind = nz(item == null ? "" : item.kind);
        d.title = nz(item == null ? "" : item.title);
        d.browseId = nz(item == null ? "" : item.browseId);
        d.playlistId = nz(item == null ? "" : item.playlistId);
        try {
            if (item == null || nz(item.browseId).isEmpty()) {
                d.failed = true;
                d.incomplete = true;
                d.errorKind = "client";
                return d;
            }
            RootResult page = browseResult(item.browseId,
                    nz(item.params).isEmpty() ? null : item.params);
            if (page.failed) {
                d.failed = true;
                d.incomplete = true;
                d.authExpired = page.authExpired;
                d.errorKind = page.errorKind;
                return d;
            }
            JSONObject root = page.root;
            ContinuationStatus cont =
                    loadPlaylistContinuation(root);
            Header head = headerInfo(root);
            List<Section> shelves = new ArrayList<>();
            for (Section s : parseShelves(root)) {
                if (!s.items.isEmpty()) shelves.add(s);
            }
            final boolean isArtist = "artist".equals(item.kind)
                    || nz(item.browseId).startsWith("UC");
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
                    int ra = RILIS_UNTUKMU_RE.matcher(nz(a.title)).find() ? 1 : 0;
                    int rb = RILIS_UNTUKMU_RE.matcher(nz(b.title)).find() ? 1 : 0;
                    return ra - rb;
                }
            });
            String cover = head != null && !head.thumbnail.isEmpty()
                    ? head.thumbnail : nz(item.thumbnail);
            String headTitle = head != null && !head.title.isEmpty()
                    ? head.title : nz(item.title);
            final boolean isAlbumPage = "album".equals(item.kind)
                    || nz(item.browseId).startsWith("MPRE");
            final String headArtist = head != null
                    && !head.strapline.isEmpty()
                    ? head.strapline : nz(item.artist);
            if (isAlbumPage) {
                for (Section sh : shelves) {
                    for (Item i : sh.items) {
                        if (nz(i.artist).isEmpty()) i.artist = headArtist;
                        if (nz(i.album).isEmpty()) i.album = headTitle;
                    }
                }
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
                final JSONObject rootF = root;
                final List<Section> shelvesF = shelves;
                final String headTitleF = headTitle;
                topFuture = PARALLEL_POOL.submit(() ->
                        artistTopSongsResult(rootF, shelvesF,
                                headTitleF));
            }
            int dropped = 0;
            boolean swapIncomplete = false;
            for (Section sh : shelves) {
                if (sh.videoShelf && !isArtist) {
                    // Rak video album/playlist tetap tampil;
                    // klik ditukar versi audio oleh UI.
                    continue;
                }
                SwapResult swapped =
                        swapVideoSongsResult(sh.items);
                sh.items = swapped.items;
                sh.droppedCount += swapped.dropped;
                if (swapped.incomplete) sh.incomplete = true;
                dropped += swapped.dropped;
                swapIncomplete |= swapped.incomplete;
            }
            shelves.removeIf(sh -> sh.items.isEmpty());
            List<Item> songs;
            boolean topIncomplete = false;
            if (isArtist) {
                TopSongsResult top = null;
                if (topFuture != null) {
                    try {
                        top = topFuture.get(25,
                                java.util.concurrent.TimeUnit.SECONDS);
                    } catch (Throwable t) {
                        topIncomplete = true;
                    }
                }
                if (top == null) {
                    top = artistTopSongsResult(root, shelves,
                            headTitle);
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
                // Playlist/album: duplikat sah dipertahankan.
                songs = songsOf(shelves, false);
            }
            boolean isAlbum = "album".equals(item.kind);
            for (Item song : songs) {
                if (isAlbum && !cover.isEmpty()) {
                    song.thumbnail = cover;
                } else if (nz(song.thumbnail).isEmpty()) {
                    song.thumbnail = cover;
                }
                if (nz(song.album).isEmpty() && !isArtist) {
                    song.album = headTitle;
                }
                if (nz(song.artist).isEmpty() && isArtist) {
                    song.artist = headTitle;
                }
                if (nz(song.artist).isEmpty() && !isArtist) {
                    song.artist = headArtist;
                }
                sanitize(song);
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
            d.incomplete = cont.incomplete || swapIncomplete
                    || topIncomplete;
            d.authExpired = cont.authExpired;
            d.errorKind = cont.errorKind;
            if (songs.isEmpty() && shelves.isEmpty()) {
                // Respons sah tapi tanpa isi yang bisa tampil:
                // bukan final, jangan di-cache.
                d.incomplete = true;
                d.failed = true;
                if (d.errorKind.isEmpty()) d.errorKind = "empty";
            }
            applyHeaderToggleState(d, root);
            return d;
        } catch (Throwable t) {
            d.failed = true;
            d.incomplete = true;
            if (d.errorKind.isEmpty()) d.errorKind = "network";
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
                "browseSongs|" + nz(item.kind) + "|" + browseId
                        + "|" + nz(item.params),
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

    private static GridResult browseSongsUncached(Item item) {
        GridResult out = new GridResult();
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
            }
            if (browseId.isEmpty()) {
                out.incomplete = true;
                out.failed = true;
                out.errorKind = "client";
                return out;
            }
            RootResult page = browseResult(browseId,
                    nz(item.params).isEmpty() ? null : item.params);
            if (page.failed) {
                out.incomplete = true;
                out.failed = true;
                out.authExpired = page.authExpired;
                out.errorKind = page.errorKind;
                return out;
            }
            JSONObject root = page.root;
            ContinuationStatus cont =
                    loadPlaylistContinuation(root);
            Header head = headerInfo(root);
            List<Item> raw = songsOf(parseShelves(root), false);
            if ("album".equals(item.kind)
                    || browseId.startsWith("MPRE")) {
                String ha = head != null
                        && !head.strapline.isEmpty()
                        ? head.strapline : nz(item.artist);
                String ht = head != null && !head.title.isEmpty()
                        ? head.title : nz(item.title);
                for (Item i : raw) {
                    if (nz(i.artist).isEmpty()) i.artist = ha;
                    if (nz(i.album).isEmpty()) i.album = ht;
                }
            }
            SwapResult swapped = swapVideoSongsResult(raw);
            String cover = head != null
                    && !head.thumbnail.isEmpty()
                    ? head.thumbnail : nz(item.thumbnail);
            for (Item song : swapped.items) {
                if ("album".equals(item.kind)
                        && !cover.isEmpty()) {
                    song.thumbnail = cover;
                } else if (nz(song.thumbnail).isEmpty()) {
                    song.thumbnail = cover;
                }
                sanitize(song);
            }
            out.items = swapped.items;
            out.droppedCount = swapped.dropped;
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
            return out;
        } catch (Throwable t) {
            out.incomplete = true;
            out.failed = out.items.isEmpty();
            if (out.errorKind.isEmpty()) out.errorKind = "network";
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
            return ctx == null || !AudioFx.isOfflineMode(ctx);
        } catch (Throwable t) {
            return true;
        }
    }

    /** Tab Jelajahi: daftar mood (cover menyusul per tile). */
    public static void prefetchExplore() {
        if (!prefetchAllowed()) return;
        try { moods(); } catch (Throwable ignored) {}
    }

    /** Tab Radio: rak mix + artwork-nya sekalian. */
    public static void prefetchRadio() {
        if (!prefetchAllowed()) return;
        try {
            List<Section> shelves = radioShelves();
            fillRadioArtwork(shelves);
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
        parallel(tasks, 20000);
    }

    /** Halaman Eksplorasi Beranda: Jenis musik/Tangga/Rilis. */
    public static void prefetchExplorePages() {
        if (!prefetchAllowed()) return;
        List<Callable<Object>> tasks = new ArrayList<>();
        tasks.add(() -> { moodSections(); return null; });
        tasks.add(() -> { chartsSections(); return null; });
        tasks.add(() -> { newReleasesSections(); return null; });
        parallel(tasks, 20000);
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
        boolean ok = "STATUS_SUCCEEDED".equals(status)
                || "SUCCEEDED".equals(status)
                || !out.playlistId.isEmpty()
                || root.has("actions")
                || root.has("playlistEditResults");
        if (!ok && successKeys != null) {
            for (String k : successKeys) {
                if (root.has(k)) { ok = true; break; }
            }
        }
        out.ok = ok;
        if (!ok) out.errorKind = "invalid";
        return out;
    }

    private static void invalidateAccountCaches() {
        invalidatePageCache("detail|");
        invalidatePageCache("browseSongs|");
        invalidatePageCache("library|");
        invalidatePageCache("radio");
    }

    /** Buat playlist + id barunya. Judul tidak dibuang oleh
     *  pemanggil bila gagal: errorKind/authExpired jelas. */
    public static MutationResult createPlaylistResult(String title) {
        MutationResult out = new MutationResult();
        if (title == null || title.trim().isEmpty()) {
            out.errorKind = "client";
            return out;
        }
        if (!loggedIn()) {
            out.errorKind = "auth";
            out.authExpired = InnerTube.isSessionExpired();
            return out;
        }
        out = mutationOf(InnerTube.postYtmResult("playlist/create",
                payload("title", title.trim(),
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
        if (album == null) {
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
            String raw = r.json.toString();
            if (raw.contains("\"isSubscribed\":true")
                    && !subscribe) {
                out.ok = false;
                out.errorKind = "invalid";
            } else if (raw.contains("\"isSubscribed\":false")
                    && subscribe) {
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

    // ---- Lihat Artis / Lihat Album: cocok ketat (#20) ----

    /** Normalisasi nama untuk pencocokan ketat: huruf kecil,
     *  diakritik dibuang, tanda baca/spasi diringkas. */
    private static String normName(String s) {
        String t = java.text.Normalizer.normalize(nz(s),
                java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(java.util.Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .trim();
        return t.replaceAll("\\s+", " ");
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
            if (artistIdSane(s.artistId)) {
                Item i = new Item();
                i.kind = "artist";
                i.browseId = s.artistId;
                i.title = nz(s.artist);
                return sanitize(i);
            }
            String want = normName(s.artist);
            if (want.isEmpty()) return null;
            List<Item> exact = new ArrayList<>();
            for (Item a : searchGroup(2, s.artist)) {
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
                String albumNorm = normName(s.album);
                for (Item a : exact) {
                    String sub = normName(a.subtitle);
                    if ((!songNorm.isEmpty()
                            && sub.contains(songNorm))
                            || (!albumNorm.isEmpty()
                                && sub.contains(albumNorm))) {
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
            if (albumIdSane(s.albumId)) {
                Item i = new Item();
                i.kind = "album";
                i.browseId = s.albumId;
                if (s.albumId.startsWith("OLAK")) {
                    i.playlistId = s.albumId;
                }
                i.title = nz(s.album);
                i.artist = nz(s.artist);
                i.artistId = nz(s.artistId);
                i.thumbnail = nz(s.thumbnail);
                return sanitize(i);
            }
            String wantAlbum = normName(s.album);
            if (wantAlbum.isEmpty()) return null;
            String wantArtist = normName(s.artist);
            String q = (s.album + " " + nz(s.artist)).trim();
            List<Item> exact = new ArrayList<>();
            for (Item a : searchGroup(1, q)) {
                if (!wantAlbum.equals(normName(a.title))) continue;
                boolean artistOk = wantArtist.isEmpty()
                        || wantArtist.equals(normName(a.artist))
                        || normName(a.subtitle).contains(wantArtist)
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
