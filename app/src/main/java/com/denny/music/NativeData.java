package com.denny.music;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * Native mirror of the WebView localStorage data (stage-1 migration).
 *
 * Values are stored in SharedPreferences "native_data" under the exact
 * localStorage keys ("music-favorites", "music-history",
 * "music-recent-searches", "music-theme", "music-account",
 * "music-session", any "music-*"), each value being the raw JSON string
 * localStorage would hold (e.g. favorites = JSON array string, theme =
 * "\"light\""). That keeps the two stores interchangeable: the WebView
 * can export its localStorage as one JSON object and import it here,
 * and {@link #exportJson(Context)} produces the same shape back.
 *
 * Import is an idempotent merge, never a wipe:
 *  - empty incoming values ("null", "[]", "{}", "\"\"") never replace
 *    non-empty native data;
 *  - arrays merge by identity (videoId for song objects, the value
 *    itself otherwise) so the longer/union array wins — except when
 *    the native copy is untouched since the last import, in which
 *    case the incoming array is simply newer and replaces it (so
 *    deletions made in the WebView do propagate);
 *  - objects/scalars: a non-empty incoming value is newer and wins.
 *
 * Handback to the WebView: native screens queue actions with
 * {@link #setPendingWebAction(String)}; MainActivity consumes them in
 * onResume (see {@link #consumePendingWebAction()}) and forwards them
 * to JS window.__nativeAction(json). The JSON is a single action
 * object when one action is pending, or a JSON array of action
 * objects when several queued up — the JS handler should accept both.
 * Action shapes used by PlayerActivity:
 *   {"type":"favorite","song":{...},"fav":true|false}
 *   {"type":"addToPlaylist"|"radio"|"artist"|"album","song":{...}}
 */
public final class NativeData {

    private static final String PREFS = "native_data";
    /** Prefix for bookkeeping keys (last imported raw value per key). */
    private static final String IMPORTED_PREFIX = "__imported__";

    public static final String KEY_FAVORITES = "music-favorites";
    public static final String KEY_HISTORY = "music-history";
    public static final String KEY_RECENT_SEARCHES = "music-recent-searches";
    public static final String KEY_THEME = "music-theme";
    public static final String KEY_ACCOUNT = "music-account";
    public static final String KEY_SESSION = "music-session";
    /**
     * Persistent Beranda sections cache (see Api.cachedHomeSections /
     * Api.saveHomeCache). Deliberately NOT a "music-*" key: it must
     * stay out of the WebView localStorage export/import merge above,
     * which would otherwise ship the whole cache to the WebView and
     * could merge an empty/stale copy back over a good one.
     */
    public static final String KEY_HOME_CACHE = "__home_sections_cache__";
    /** v1.6.7 pilihan sumber lirik per videoId (JSON object).
     *  Bukan "music-*": di luar export/import WebView. */
    public static final String KEY_LYRIC_SOURCES = "__lyric_sources__";
    public static final String KEY_LYRIC_OFFSETS = "__lyric_offsets__";
    /** browseId+params tab Lirik YTM per videoId: probe
     *  berikutnya cukup browse ~3 KB, bukan next ~21 KB. */
    public static final String KEY_YTM_LYRICS_BROWSE =
            "__ytm_lyrics_browse__";
    /** v1.6.8 sort by per halaman playlist/album (JSON object). */
    public static final String KEY_PLAYLIST_SORTS = "__playlist_sorts__";
    /**
     * Statistik dengar: {"seeded":bool,"events":[{videoId,title,
     * artist,thumbnail,durationSec,ts,playedSec}]}. Bukan "music-*":
     * di luar export/import WebView. Riwayatnya sendiri tetap di
     * KEY_HISTORY ("music-history", bentuk sama seperti WebView).
     */
    public static final String KEY_PLAY_STATS = "__play_stats__";
    /** Keadaan pemutar terakhir (antrean/indeks/posisi/mode)
     *  untuk pemulihan sesudah proses mati; bukan "music-*". */
    public static final String KEY_PLAYER_STATE =
            "__player_state__";

    public static void savePlayerState(Context ctx, String json,
                                       boolean commit) {
        if (ctx == null) return;
        try {
            SharedPreferences.Editor ed = prefs(ctx).edit();
            if (json == null || json.isEmpty()) {
                ed.remove(KEY_PLAYER_STATE);
            } else {
                ed.putString(KEY_PLAYER_STATE, json);
            }
            if (commit) ed.commit(); else ed.apply();
        } catch (Throwable ignored) {}
    }

    public static String loadPlayerState(Context ctx) {
        if (ctx == null) return null;
        try {
            return prefs(ctx).getString(KEY_PLAYER_STATE, null);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String playlistSort(Context ctx, String key) {
        if (ctx == null || key == null || key.isEmpty()) return "";
        Object v = parse(prefs(ctx).getString(KEY_PLAYLIST_SORTS, null));
        return v instanceof JSONObject
                ? ((JSONObject) v).optString(key, "") : "";
    }

    public static void setPlaylistSort(Context ctx, String key,
                                       String mode) {
        if (ctx == null || key == null || key.isEmpty()) return;
        Object v = parse(prefs(ctx).getString(KEY_PLAYLIST_SORTS, null));
        JSONObject o = v instanceof JSONObject ? (JSONObject) v
                : new JSONObject();
        try { o.put(key.length() > 200 ? key.substring(0, 200) : key,
                mode == null ? "asli" : mode); }
        catch (Exception ignored) {}
        pruneMap(o, 500);
        prefs(ctx).edit().putString(KEY_PLAYLIST_SORTS, o.toString())
                .commit();
    }

    private static void pruneMap(JSONObject o, int max) {
        while (o.length() > max) {
            Iterator<String> it = o.keys();
            if (!it.hasNext()) break;
            o.remove(it.next());
        }
    }
    public static String lyricSource(Context ctx, String videoId) {
        if (ctx == null || videoId == null || videoId.isEmpty()) return "";
        Object v = parse(prefs(ctx).getString(KEY_LYRIC_SOURCES, null));
        return v instanceof JSONObject
                ? ((JSONObject) v).optString(videoId, "") : "";
    }

    /** Sumber lirik utama dari Pengaturan ("lyricSource" di
     *  wavebeat_settings), atau "" untuk Otomatis. Dulu baris
     *  Pengaturan ini tersimpan tapi tidak pernah dibaca
     *  LyricsEngine, jadi pilihan Denny tidak berpengaruh. */
    public static String mainLyricSource(Context ctx) {
        if (ctx == null) return "";
        try {
            String v = ctx.getSharedPreferences(
                    "wavebeat_settings", Context.MODE_PRIVATE)
                    .getString("lyricSource", "");
            if (v == null || v.isEmpty() || isAutomaticLabel(v)) return "";
            return v;
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** Label "Otomatis" di semua bahasa aplikasi (F60):
     *  nilai tersimpan label terjemahan tetap dikenali. */
    public static boolean isAutomaticLabel(String v) {
        if (v == null) return true;
        switch (v.trim()) {
            case "": case "Otomatis": case "Automatic":
            case "Automatik": case "자동": case "自動":
            case "自动": case "Automático": case "स्वचालित":
            case "تلقائي": case "auto": case "automatic":
                return true;
            default: return false;
        }
    }
    public static void setLyricSource(Context ctx, String videoId,
                                      String source) {
        if (ctx == null || videoId == null || videoId.isEmpty()) return;
        Object v = parse(prefs(ctx).getString(KEY_LYRIC_SOURCES, null));
        JSONObject o = v instanceof JSONObject ? (JSONObject) v
                : new JSONObject();
        try {
            if (source == null || source.isEmpty()) o.remove(videoId);
            else o.put(videoId, source);
        } catch (Exception ignored) {}
        pruneMap(o, 1000);
        // commit: pilihan harus tersimpan sebelum mini bar
        // ditutup / proses dimatikan.
        prefs(ctx).edit().putString(KEY_LYRIC_SOURCES, o.toString())
                .commit();
    }

    /** v1.7.8 offset sinkron lirik per lagu (ms), ala ReChord. */
    public static int lyricOffset(Context ctx, String videoId) {
        if (ctx == null || videoId == null || videoId.isEmpty()) return 0;
        Object v = parse(prefs(ctx).getString(KEY_LYRIC_OFFSETS, null));
        return v instanceof JSONObject ? ((JSONObject) v).optInt(videoId, 0) : 0;
    }
    public static void setLyricOffset(Context ctx, String videoId, int ms) {
        if (ctx == null || videoId == null || videoId.isEmpty()) return;
        Object v = parse(prefs(ctx).getString(KEY_LYRIC_OFFSETS, null));
        JSONObject o = v instanceof JSONObject ? (JSONObject) v : new JSONObject();
        try { if (ms == 0) o.remove(videoId); else o.put(videoId, ms); }
        catch (Exception ignored) {}
        pruneMap(o, 1000);
        prefs(ctx).edit().putString(KEY_LYRIC_OFFSETS, o.toString()).commit();
    }
    /** Offset per lagu+SUMBER (mega): sumber beda timing
     *  beda, offset lama per lagu jadi fallback baca. */
    public static int lyricOffset(Context ctx, String videoId,
                                  String source) {
        if (source == null || source.isEmpty())
            return lyricOffset(ctx, videoId);
        Object v = parse(prefs(ctx).getString(KEY_LYRIC_OFFSETS, null));
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            String k = videoId + "|" + source;
            if (o.has(k)) return o.optInt(k, 0);
        }
        return lyricOffset(ctx, videoId);
    }
    public static void setLyricOffset(Context ctx, String videoId,
                                      String source, int ms) {
        if (source == null || source.isEmpty()) {
            setLyricOffset(ctx, videoId, ms); return;
        }
        if (ctx == null || videoId == null || videoId.isEmpty()) return;
        Object v = parse(prefs(ctx).getString(KEY_LYRIC_OFFSETS, null));
        JSONObject o = v instanceof JSONObject ? (JSONObject) v
                : new JSONObject();
        String k = videoId + "|" + source;
        try { if (ms == 0) o.remove(k); else o.put(k, ms); }
        catch (Exception ignored) {}
        pruneMap(o, 1000);
        prefs(ctx).edit().putString(KEY_LYRIC_OFFSETS, o.toString())
                .commit();
    }

    /** "browseId\tparams" tab Lirik YTM, atau "". */
    public static String ytmLyricsBrowse(Context ctx, String videoId) {
        if (ctx == null || videoId == null || videoId.isEmpty()) {
            return "";
        }
        Object v = parse(prefs(ctx).getString(
                KEY_YTM_LYRICS_BROWSE, null));
        return v instanceof JSONObject
                ? ((JSONObject) v).optString(videoId, "") : "";
    }

    public static void setYtmLyricsBrowse(Context ctx, String videoId,
                                          String browseId,
                                          String params) {
        if (ctx == null || videoId == null || videoId.isEmpty()) {
            return;
        }
        Object v = parse(prefs(ctx).getString(
                KEY_YTM_LYRICS_BROWSE, null));
        JSONObject o = v instanceof JSONObject ? (JSONObject) v
                : new JSONObject();
        try {
            if (browseId == null || browseId.isEmpty()) {
                o.remove(videoId);
            } else {
                // Batasi ukuran cache: buang entri lama
                // sembarang bila sudah terlalu banyak.
                while (o.length() >= 300) {
                    java.util.Iterator<String> it = o.keys();
                    if (!it.hasNext()) break;
                    o.remove(it.next());
                }
                o.put(videoId, browseId + "\t"
                        + (params == null ? "" : params));
            }
        } catch (Exception ignored) {}
        prefs(ctx).edit().putString(KEY_YTM_LYRICS_BROWSE,
                o.toString()).apply();
    }

    /** Buang semua browseId tab Lirik YTM persisten
     *  (hook Hapus cache di LyricsEngine.clearCaches). */
    public static void clearYtmLyricsBrowse(Context ctx) {
        if (ctx == null) return;
        prefs(ctx).edit().remove(KEY_YTM_LYRICS_BROWSE).apply();
    }

    /** Pending handback action(s) for the WebView; null when none. */
    public static volatile String pendingWebAction = null;
    private static final List<String> pendingQueue = new ArrayList<>();

    private NativeData() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- handback queue ------------------------------------------------------

    /** Queue one action JSON object for the WebView to apply on resume. */
    public static void setPendingWebAction(String json) {
        if (json == null || json.trim().isEmpty()) return;
        String normalized = json;
        try {
            JSONObject o = new JSONObject(json);
            // Kontrak handback (mega4): pemutar mengirim
            // "favorite", konsumen mengenal "favoritesChanged".
            if ("favorite".equals(o.optString("type"))) {
                o.put("type", "favoritesChanged");
                normalized = o.toString();
            }
        } catch (Throwable ignored) {}
        synchronized (pendingQueue) {
            if (pendingQueue.size() < 50) pendingQueue.add(normalized);
            pendingWebAction = pendingQueue.isEmpty() ? null
                    : pendingQueue.get(0);
        }
    }

    /** Return and clear the pending action JSON (null when none). */
    public static String consumePendingWebAction() {
        synchronized (pendingQueue) {
            // Satu aksi per konsumsi: konsumen mem-parse
            // objek tunggal, array lama gagal di-parse dan
            // semua aksi hilang (mega4). Sisa tetap antre.
            if (pendingQueue.isEmpty()) {
                pendingWebAction = null;
                return null;
            }
            String out = pendingQueue.remove(0);
            pendingWebAction = pendingQueue.isEmpty() ? null
                    : pendingQueue.get(0);
            return out;
        }
    }
    public static boolean hasPendingWebAction() {
        synchronized (pendingQueue) { return !pendingQueue.isEmpty(); }
    }

    // ---- import / export -----------------------------------------------------

    /**
     * Merge a localStorage export into the native store. {@code json}
     * is an object mapping "music-*" keys to values; each value may be
     * the raw localStorage string (JSON-encoded) or the already-parsed
     * JSON value. Safe to call repeatedly with the same export.
     */
    public static void importExportJson(Context ctx, String json) {
        if (ctx == null || json == null || json.trim().isEmpty()) return;
        final JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (Exception e) {
            return;
        }
        SharedPreferences p = prefs(ctx);
        SharedPreferences.Editor ed = p.edit();
        Iterator<String> keys = root.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key == null || !key.startsWith("music-")) continue;
            Object v = root.opt(key);
            if (v == null || v == JSONObject.NULL) continue;
            // Normalize to the raw localStorage string form. A plain
            // (already-parsed) string like "dark" is not valid JSON,
            // so quote it back to the localStorage form "\"dark\"".
            String incoming;
            if (v instanceof String) {
                String sv = (String) v;
                incoming = (!isEmptyValue(sv) && parse(sv) == null)
                        ? JSONObject.quote(sv) : sv;
            } else {
                incoming = v.toString();
            }
            String existing = p.getString(key, null);
            String merged = mergeValue(existing, incoming,
                    p.getString(IMPORTED_PREFIX + key, null));
            if (merged != null && !merged.equals(existing)) {
                ed.putString(key, merged);
            }
            // Remember what the WebView last sent, for the 3-way merge.
            ed.putString(IMPORTED_PREFIX + key, incoming);
        }
        ed.apply();
    }

    /** All stored "music-*" values as one JSON object (parsed values). */
    public static String exportJson(Context ctx) {
        JSONObject out = new JSONObject();
        if (ctx == null) return out.toString();
        for (java.util.Map.Entry<String, ?> e : prefs(ctx).getAll().entrySet()) {
            String key = e.getKey();
            if (key == null || !key.startsWith("music-")) continue;
            if (!(e.getValue() instanceof String)) continue;
            Object parsed = parse((String) e.getValue());
            try {
                out.put(key, parsed == null ? JSONObject.NULL : parsed);
            } catch (Exception ignored) {}
        }
        return out.toString();
    }

    private static String mergeValue(String existing, String incoming,
                                     String lastImported) {
        if (isEmptyValue(incoming)) {
            // Never wipe native data with an empty export.
            return existing != null ? existing : incoming;
        }
        if (existing == null || isEmptyValue(existing)) return incoming;
        if (existing.equals(incoming)) return existing;
        Object ex = parse(existing);
        Object in = parse(incoming);
        boolean nativeChanged = lastImported != null
                && !existing.equals(lastImported);
        if (ex instanceof JSONArray && in instanceof JSONArray) {
            if (!nativeChanged) return incoming;
            // Native berubah sesudah impor terakhir: entri
            // native (terbaru di depan) tetap di depan,
            // incoming hanya menambah yang belum ada.
            return unionArrays((JSONArray) ex, (JSONArray) in).toString();
        }
        // Objek/skalar: native yang berubah sesudah impor
        // terakhir lebih baru daripada ekspor lama.
        if (nativeChanged) return existing;
        return incoming;
    }

    private static JSONArray unionArrays(JSONArray first, JSONArray second) {
        JSONArray out = new JSONArray();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < first.length(); i++) {
            Object o = first.opt(i);
            if (seen.add(identityOf(o))) out.put(o);
        }
        for (int i = 0; i < second.length(); i++) {
            Object o = second.opt(i);
            if (seen.add(identityOf(o))) out.put(o);
        }
        return out;
    }

    private static String identityOf(Object o) {
        if (o instanceof JSONObject) {
            String vid = ((JSONObject) o).optString("videoId");
            if (!vid.isEmpty()) return "v:" + vid;
        }
        return "x:" + String.valueOf(o);
    }

    private static boolean isEmptyValue(String raw) {
        if (raw == null) return true;
        String t = raw.trim().replaceAll("\\s+", "");
        return t.isEmpty() || t.equals("null") || t.equals("[]")
                || t.equals("{}") || t.equals("\"\"");
    }

    private static Object parse(String raw) {
        if (raw == null) return null;
        try {
            JSONTokener tok = new JSONTokener(raw);
            Object v = tok.nextValue();
            if (tok.nextClean() != 0) return null; // sampah ekor
            return v == JSONObject.NULL ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- raw access ------------------------------------------------------------

    private static final Object RAW_LOCK = new Object();
    private static String scopedKey(Context ctx, String key) {
        // __saved_pages__ terikat akun (mega4): keadaan
        // simpan akun lama tidak diwarisi akun berikutnya.
        if (!"__saved_pages__".equals(key)) return key;
        String acct = prefs(ctx).getString(KEY_ACCOUNT, "null");
        int h = acct == null ? 0 : acct.hashCode();
        return key + ":" + Integer.toHexString(h);
    }
    public static String getRaw(Context ctx, String key, String def) {
        if (ctx == null) return def;
        synchronized (RAW_LOCK) {
            String v = prefs(ctx).getString(scopedKey(ctx, key), null);
            return v == null ? def : v;
        }
    }
    /** Return hasil commit jujur (F35), bukan apply diam. */
    public static boolean setRaw(Context ctx, String key,
                                 String rawJson) {
        if (ctx == null || key == null) return false;
        synchronized (RAW_LOCK) {
            SharedPreferences.Editor ed = prefs(ctx).edit();
            String k = scopedKey(ctx, key);
            if (rawJson == null) ed.remove(k);
            else ed.putString(k, rawJson);
            return ed.commit();
        }
    }
    public static void clearHistoryAndStats(Context ctx) {
        if (ctx == null) return;
        synchronized (NativeData.class) {
            statsCache = null; statsDirty = false;
            obsVid = ""; obsRecorded = false; obsSession = 0;
            prefs(ctx).edit().remove(KEY_HISTORY)
                    .remove(KEY_PLAY_STATS).commit();
        }
    }

    // ---- typed getters ---------------------------------------------------------

    public static String favoritesJson(Context ctx) {
        return getRaw(ctx, KEY_FAVORITES, "[]");
    }

    public static String historyJson(Context ctx) {
        return getRaw(ctx, KEY_HISTORY, "[]");
    }

    public static String recentSearchesJson(Context ctx) {
        return getRaw(ctx, KEY_RECENT_SEARCHES, "[]");
    }

    /** "system"/"light"/"dark" (unquoted), default "light". */
    public static String theme(Context ctx) {
        Object v = parse(getRaw(ctx, KEY_THEME, null));
        return v instanceof String && !((String) v).isEmpty()
                ? (String) v : "light";
    }

    /** Tema efektif: "system" mengikuti mode gelap HP. */
    public static boolean isDark(Context ctx) {
        String th = theme(ctx);
        if ("dark".equals(th)) return true;
        if ("system".equals(th)) {
            int mode = ctx.getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            return mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        }
        return false;
    }

    public static String accountJson(Context ctx) {
        return getRaw(ctx, KEY_ACCOUNT, "null");
    }

    public static String sessionJson(Context ctx) {
        return getRaw(ctx, KEY_SESSION, "null");
    }

    /** Raw Beranda cache JSON (Api envelope), or null when absent. */
    public static String homeCacheJson(Context ctx) {
        if (ctx == null) return null;
        try {
            return prefs(ctx).getString(KEY_HOME_CACHE, null);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Store the Beranda cache JSON; null/empty removes it. Uses
     * commit() (not apply()) so the cache is on disk before the
     * process can be killed — the whole point is the next cold start
     * rendering instantly. Call off the main thread.
     */
    public static void setHomeCacheJson(Context ctx, String rawJson) {
        if (ctx == null) return;
        try {
            SharedPreferences.Editor ed = prefs(ctx).edit();
            if (rawJson == null || rawJson.isEmpty()) {
                ed.remove(KEY_HOME_CACHE);
            } else {
                ed.putString(KEY_HOME_CACHE, rawJson);
            }
            ed.commit();
        } catch (Throwable ignored) {}
    }

    // ---- favorites ---------------------------------------------------------------

    public static boolean isFavorite(Context ctx, String videoId) {
        if (ctx == null || videoId == null || videoId.isEmpty()) return false;
        JSONArray a = favoritesArray(ctx);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && videoId.equals(o.optString("videoId"))) return true;
        }
        return false;
    }

    /**
     * Add (prepended, newest first — same as the WebView's toggleFav)
     * or remove a song in the native favorites array.
     */
    public static void setFavorite(Context ctx, String songJson, boolean fav) {
        if (ctx == null || songJson == null) return;
        final JSONObject song;
        try {
            song = new JSONObject(songJson);
        } catch (Exception e) {
            return;
        }
        String videoId = song.optString("videoId");
        if (videoId.isEmpty()) return;
        JSONArray cur = favoritesArray(ctx);
        JSONArray out = new JSONArray();
        if (fav) out.put(song);
        for (int i = 0; i < cur.length(); i++) {
            JSONObject o = cur.optJSONObject(i);
            if (o != null && videoId.equals(o.optString("videoId"))) continue;
            out.put(cur.opt(i));
        }
        setRaw(ctx, KEY_FAVORITES, out.toString());
    }

    private static JSONArray favoritesArray(Context ctx) {
        Object v = parse(favoritesJson(ctx));
        return v instanceof JSONArray ? (JSONArray) v : new JSONArray();
    }

    // ---- riwayat + statistik dengar ------------------------------------------
    //
    // Akar riwayat kosong: tidak ada jalur native yang menulis
    // "music-history" -- hanya dibaca Perpustakaan dan dulu ditulis
    // WebView (localStorage). PlayerService tidak mencatat apa pun.
    // Pencatatan sekarang lewat observasi lagu yang sedang diputar
    // dari MainActivity (poll mini bar, hanya saat resume) dan
    // DetailActivity (poll mini bar, tetap jalan di bawah pemutar).
    // State observasi statis + synchronized di sini, jadi poller
    // Main/Detail dan PlayerService (notePlaybackStarted +
    // ticker posisi) tidak pernah mencatat/menghitung dobel:
    // semua lewat observePlayback yang sama. Lagu yang berganti
    // selagi hanya pemutar yang terbuka / layar terkunci tetap
    // tercatat dari PlayerService saat benar-benar mulai bunyi.

    private static final int HISTORY_MAX = 100;
    private static final int STATS_EVENTS_MAX = 1000;
    private static String obsVid = "";
    private static boolean obsRecorded = false;
    // Sesi putar PlayerService (Audit25): sesi baru = play
    // baru walau videoId sama (repeat-one, lagu sama
    // berurutan, ketuk ulang), sesi sama = resume/seek/
    // retry tidak dihitung lagi. 0 = belum ada sesi (poll).
    private static long obsSession = 0;
    private static long obsRecordedAtMs = 0;
    private static long obsLastMs = 0;
    private static int obsPrevPosMs = -1;
    private static double obsUnflushedSec = 0;
    // Gerbang poll: play baru dicatat poll hanya sesudah
    // benar-benar didengar >=8 dtk (separuh lagu pendek),
    // sama seperti PlayerService. Skip cepat tidak masuk
    // riwayat/statistik lewat poll Main/Detail/ticker.
    private static long obsPlayingAccumMs = 0;
    private static boolean obsPrevPlaying = false;
    private static JSONObject statsCache = null;
    private static boolean statsDirty = false;

    /**
     * Amati lagu saat ini dari poll mini bar. songJson null/kosong =
     * tidak ada lagu. Sekali lagu benar-benar diputar (playing),
     * lagu masuk riwayat (terbaru di depan, tanpa duplikat) dan
     * satu event statistik dibuat; detik dengar diakumulasi dari
     * gerak posisi (seek maju tidak ikut terhitung, kembali dari
     * pemutar tetap terhitung) dan disimpan berkala.
     */
    public static synchronized void observePlayback(Context ctx,
            String songJson, boolean playing, int positionMs) {
        observePlaybackInternal(ctx, songJson, playing,
                positionMs, false);
    }

    private static synchronized void observePlaybackInternal(
            Context ctx, String songJson, boolean playing,
            int positionMs, boolean trusted) {
        if (ctx == null) return;
        try {
            JSONObject song = null;
            String vid = "";
            if (songJson != null && !songJson.isEmpty()) {
                song = new JSONObject(songJson);
                // Jumlah pemutaran lama tidak ditulis lagi
                // sebagai artis/album riwayat/statistik.
                song.put("artist", InnerTube.cleanArtistText(
                        song.optString("artist"),
                        song.optString("artistId")));
                song.put("album", InnerTube.cleanAlbumText(
                        song.optString("album"),
                        song.optString("albumId")));
                song.put("displayArtist",
                        InnerTube.cleanDisplayArtistText(
                                song.optString("displayArtist"),
                                song.optString("artistId")));
                vid = song.optString("videoId");
            }
            long now = System.currentTimeMillis();
            if (vid.isEmpty()) {
                flushStats(ctx, true);
                obsVid = "";
                obsRecorded = false;
                obsSession = 0;
                obsPrevPosMs = -1;
                obsPlayingAccumMs = 0;
                obsPrevPlaying = false;
                obsLastMs = now;
                return;
            }
            if (!vid.equals(obsVid)) {
                flushStats(ctx, true);
                obsVid = vid;
                obsRecorded = false;
                obsPrevPosMs = -1;
                obsPlayingAccumMs = 0;
                obsPrevPlaying = false;
                obsLastMs = now;
            }
            // Repeat/lagu sama berurutan TIDAK ditebak dari
            // posisi balik ke awal: seek manual ke awal bukan
            // play baru (Audit25). Play baru lagu sama datang
            // lewat sesi baru notePlaybackStarted().
            if (playing && !obsRecorded) {
                if (!trusted) {
                    if (obsPrevPlaying) {
                        obsPlayingAccumMs += Math.max(0,
                                Math.min(now - obsLastMs, 2000));
                    }
                    int durSec = song == null ? 0
                            : song.optInt("durationSec");
                    long needMs = durSec > 0 && durSec < 16
                            ? Math.max(1000, durSec * 500L)
                            : 8000;
                    if (obsPlayingAccumMs < needMs) {
                        obsPrevPlaying = true;
                        obsLastMs = now;
                        if (positionMs >= 0) {
                            obsPrevPosMs = positionMs;
                        }
                        return;
                    }
                }
                recordPlay(ctx, song, now);
                obsRecorded = true;
                obsRecordedAtMs = now;
                obsPrevPlaying = true;
                obsLastMs = now;
                obsPrevPosMs = positionMs;
                return;
            }
            if (playing && obsRecorded) {
                double elapsed = Math.max(0, now - obsLastMs) / 1000.0;
                double add = Math.min(elapsed, 2.0);
                if (positionMs >= 0 && obsPrevPosMs >= 0) {
                    double posDelta = (positionMs - obsPrevPosMs) / 1000.0;
                    if (posDelta > 0) {
                        // Gerak posisi wajar (termasuk jeda observasi
                        // selagi di pemutar); seek maju dibatasi
                        // waktu nyata yang berlalu.
                        add = Math.min(posDelta, elapsed + 1.0);
                    } else {
                        add = 0;
                    }
                }
                if (add > 0) {
                    JSONObject ev = currentEvent(ctx);
                    if (ev != null) {
                        double cur = ev.optDouble("playedSec", 0);
                        if (Double.isNaN(cur) || Double.isInfinite(cur)
                                || cur < 0) cur = 0;
                        ev.put("playedSec", Math.min(86400, cur + add));
                        obsUnflushedSec += add;
                        statsDirty = true;
                    }
                }
                if (obsUnflushedSec >= 4) flushStats(ctx, false);
            } else if (!playing) {
                flushStats(ctx, false);
            }
            obsPrevPlaying = playing;
            obsLastMs = now;
            if (positionMs >= 0) obsPrevPosMs = positionMs;
        } catch (Throwable ignored) {}
    }

    /**
     * PlayerService: lagu benar-benar mulai bunyi (onPrepared/
     * seek-complete/resume). Delegasi ke observePlayback supaya
     * dedupe dengan poll Main/Detail satu state: lagu sama yang
     * dilanjutkan tidak dicatat ulang, lagu baru/ulang dari awal
     * dicatat sekali, detik dengar lanjut diakumulasi ticker.
     */
    public static synchronized void notePlaybackStarted(Context ctx,
            String songJson, int positionMs) {
        // Service sudah menunda >=8 dtk: dipercaya.
        observePlaybackInternal(ctx, songJson, true,
                positionMs, true);
    }

    /**
     * Sama, dengan identitas sesi putar PlayerService.
     * Sesi berubah = lagu dimuat ulang (termasuk repeat-one
     * dan lagu sama berurutan) = satu play baru, berapa pun
     * posisinya. Sesi sama (resume dari jeda, seek-complete,
     * retry error lagu yang sama) tidak dicatat ulang.
     * Bila poll Main/Detail keburu mencatat lagu ini sebelum
     * sesi tiba (catatan <8 detik, sesi lama), sesi diadopsi
     * tanpa hitung dobel.
     */
    public static synchronized void notePlaybackStarted(Context ctx,
            String songJson, int positionMs, long sessionId) {
        if (ctx == null || sessionId <= 0) {
            observePlaybackInternal(ctx, songJson, true,
                    positionMs, true);
            return;
        }
        String vid = "";
        try {
            if (songJson != null && !songJson.isEmpty()) {
                vid = new JSONObject(songJson)
                        .optString("videoId");
            }
        } catch (Throwable ignored) {}
        long now = System.currentTimeMillis();
        if (!vid.isEmpty() && vid.equals(obsVid)
                && sessionId != obsSession) {
            boolean pollBeatUs = obsRecorded
                    && now - obsRecordedAtMs < 2000;
            if (!pollBeatUs && obsRecorded) {
                // Play baru lagu yang sama.
                flushStats(ctx, true);
                obsRecorded = false;
                obsPrevPosMs = -1;
                obsPlayingAccumMs = 0;
                obsPrevPlaying = false;
                obsLastMs = now;
            }
            obsSession = sessionId;
        } else if (!vid.equals(obsVid)) {
            obsSession = sessionId;
        }
        observePlaybackInternal(ctx, songJson, true,
                positionMs, true);
    }

    private static void recordPlay(Context ctx, JSONObject song,
                                   long now) throws Exception {
        String vid = song.optString("videoId");
        // Seed statistik dari riwayat LAMA dulu (E2): bila
        // riwayat ditulis dulu, lagu ini ikut seed lalu
        // ditambah lagi sebagai event = dobel.
        JSONObject root = statsRoot(ctx);
        // Riwayat: terbaru di depan, duplikat videoId dibuang.
        Object hv = parse(historyJson(ctx));
        JSONArray cur = hv instanceof JSONArray
                ? (JSONArray) hv : new JSONArray();
        JSONArray hist = new JSONArray();
        hist.put(song);
        for (int i = 0; i < cur.length() && hist.length() < HISTORY_MAX;
             i++) {
            JSONObject o = cur.optJSONObject(i);
            if (o != null && vid.equals(o.optString("videoId"))) continue;
            hist.put(cur.opt(i));
        }
        prefs(ctx).edit().putString(KEY_HISTORY, hist.toString())
                .commit();
        JSONArray events = root.optJSONArray("events");
        if (events == null) {
            events = new JSONArray();
            root.put("events", events);
        }
        JSONObject ev = new JSONObject();
        ev.put("videoId", vid);
        ev.put("title", cap(song.optString("title"), 300));
        ev.put("artist", cap(InnerTube.cleanArtistText(
                song.optString("artist"),
                song.optString("artistId")), 300));
        ev.put("artistId", cap(song.optString("artistId"), 300));
        ev.put("thumbnail", cap(song.optString("thumbnail"), 1000));
        ev.put("durationSec", Math.max(0,
                Math.min(86400, song.optInt("durationSec"))));
        ev.put("ts", now);
        ev.put("playedSec", 0);
        String acct = prefs(ctx).getString(KEY_ACCOUNT, "null");
        ev.put("acct", Integer.toHexString(
                acct == null ? 0 : acct.hashCode()));
        statsDirty = true;
        events.put(ev);
        while (events.length() > STATS_EVENTS_MAX) events.remove(0);
        flushStats(ctx, true);
    }

    /** Event terakhir bila masih lagu yang sama, else null. */
    private static JSONObject currentEvent(Context ctx) {
        try {
            JSONArray events = statsRoot(ctx).optJSONArray("events");
            if (events == null || events.length() == 0) return null;
            JSONObject ev = events.optJSONObject(events.length() - 1);
            return ev != null && obsVid.equals(ev.optString("videoId"))
                    ? ev : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String cap(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) : s;
    }
    private static void flushStats(Context ctx, boolean commit) {
        if (statsCache == null) return;
        // Mega: tidak commit disk berkala bila tidak kotor.
        if (!statsDirty && obsUnflushedSec <= 0) return;
        if (!commit && obsUnflushedSec <= 0 && !statsDirty) return;
        obsUnflushedSec = 0;
        statsDirty = false;
        SharedPreferences.Editor ed = prefs(ctx).edit()
                .putString(KEY_PLAY_STATS, statsCache.toString());
        if (commit) ed.commit(); else ed.apply();
    }

    /**
     * Akar statistik (cache proses). Pertama kali: bila riwayat lama
     * sudah ada tapi statistik belum, riwayat itu dijadikan event
     * awal bertanda ts=0 (tanggal tidak diketahui -- hanya masuk
     * hitungan "Semua", playedSec = durasi lagu) supaya kartu tidak
     * mulai dari nol padahal riwayat ada. Sekali saja.
     */
    private static JSONObject statsRoot(Context ctx) {
        if (statsCache != null) return statsCache;
        Object v = parse(prefs(ctx).getString(KEY_PLAY_STATS, null));
        if (v instanceof JSONObject) {
            statsCache = (JSONObject) v;
            return statsCache;
        }
        JSONObject root = new JSONObject();
        JSONArray events = new JSONArray();
        try {
            root.put("seeded", true);
            Object hv = parse(historyJson(ctx));
            if (hv instanceof JSONArray) {
                JSONArray hist = (JSONArray) hv;
                // Riwayat terbaru-di-depan; event kronologis.
                for (int i = hist.length() - 1; i >= 0; i--) {
                    JSONObject o = hist.optJSONObject(i);
                    if (o == null
                            || o.optString("videoId").isEmpty()) continue;
                    JSONObject ev = new JSONObject();
                    ev.put("videoId", o.optString("videoId"));
                    ev.put("title", o.optString("title"));
                    ev.put("artist",
                            InnerTube.cleanArtistText(
                                    o.optString("artist"),
                                    o.optString("artistId")));
                    ev.put("artistId",
                            o.optString("artistId"));
                    ev.put("thumbnail", o.optString("thumbnail"));
                    ev.put("durationSec", o.optInt("durationSec"));
                    ev.put("ts", 0);
                    ev.put("playedSec",
                            Math.max(0, o.optInt("durationSec")));
                    events.put(ev);
                }
            }
            root.put("events", events);
        } catch (Throwable ignored) {}
        statsCache = root;
        prefs(ctx).edit().putString(KEY_PLAY_STATS, root.toString())
                .apply();
        return statsCache;
    }

    /** JSON statistik dengar (lihat KEY_PLAY_STATS). */
    public static synchronized String playStatsJson(Context ctx) {
        if (ctx == null) return "{\"events\":[]}";
        try {
            JSONObject root = statsRoot(ctx);
            JSONArray events = root.optJSONArray("events");
            if (events == null) return root.toString();
            String acct = prefs(ctx).getString(KEY_ACCOUNT, "null");
            String acctHash = Integer.toHexString(
                    acct == null ? 0 : acct.hashCode());
            long now = System.currentTimeMillis();
            JSONArray out = new JSONArray();
            for (int i = 0; i < events.length(); i++) {
                JSONObject ev = events.optJSONObject(i);
                if (ev == null) continue;
                String ea = ev.optString("acct", "");
                // Event lama tanpa tag tetap dihitung; event
                // akun lain tidak diwarisi (G3).
                if (!ea.isEmpty() && !ea.equals(acctHash)) continue;
                JSONObject copy = new JSONObject(ev.toString());
                long ts = copy.optLong("ts", 0);
                if (ts > now) copy.put("ts", now);
                double ps = copy.optDouble("playedSec", 0);
                if (Double.isNaN(ps) || Double.isInfinite(ps) || ps < 0)
                    ps = 0;
                copy.put("playedSec", Math.min(86400, ps));
                out.put(copy);
            }
            JSONObject res = new JSONObject();
            res.put("seeded", root.optBoolean("seeded"));
            res.put("events", out);
            // Total seumur hidup tetap jujur sesudah cap 1000:
            res.put("capped", events.length() >= STATS_EVENTS_MAX);
            return res.toString();
        } catch (Throwable t) {
            return "{\"events\":[]}";
        }
    }
}
