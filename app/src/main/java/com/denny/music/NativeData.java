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
    /** v1.6.8 sort by per halaman playlist/album (JSON object). */
    public static final String KEY_PLAYLIST_SORTS = "__playlist_sorts__";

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
        try { o.put(key, mode == null ? "asli" : mode); }
        catch (Exception ignored) {}
        prefs(ctx).edit().putString(KEY_PLAYLIST_SORTS, o.toString())
                .commit();
    }

    public static String lyricSource(Context ctx, String videoId) {
        if (ctx == null || videoId == null || videoId.isEmpty()) return "";
        Object v = parse(prefs(ctx).getString(KEY_LYRIC_SOURCES, null));
        return v instanceof JSONObject
                ? ((JSONObject) v).optString(videoId, "") : "";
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
        prefs(ctx).edit().putString(KEY_LYRIC_OFFSETS, o.toString()).commit();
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
        synchronized (pendingQueue) {
            pendingQueue.add(json);
            pendingWebAction = pendingQueue.size() == 1
                    ? pendingQueue.get(0)
                    : "[" + String.join(",", pendingQueue) + "]";
        }
    }

    /** Return and clear the pending action JSON (null when none). */
    public static String consumePendingWebAction() {
        synchronized (pendingQueue) {
            String out = pendingWebAction;
            pendingQueue.clear();
            pendingWebAction = null;
            return out;
        }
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
        if (ex instanceof JSONArray && in instanceof JSONArray) {
            // Native copy untouched since last import -> incoming is
            // simply newer (deletions included). Otherwise both sides
            // changed: union, incoming order first, keep the longer.
            if (existing.equals(lastImported)) return incoming;
            return unionArrays((JSONArray) in, (JSONArray) ex).toString();
        }
        // Objects and scalars: non-empty incoming is newer.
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
        String t = raw.trim();
        return t.isEmpty() || t.equals("null") || t.equals("[]")
                || t.equals("{}") || t.equals("\"\"");
    }

    private static Object parse(String raw) {
        if (raw == null) return null;
        try {
            Object v = new JSONTokener(raw).nextValue();
            return v == JSONObject.NULL ? null : v;
        } catch (Exception e) {
            return null;
        }
    }

    // ---- raw access ------------------------------------------------------------

    /** Raw stored JSON string for a key, or {@code def} when absent. */
    public static String getRaw(Context ctx, String key, String def) {
        if (ctx == null) return def;
        String v = prefs(ctx).getString(key, null);
        return v == null ? def : v;
    }

    /** Store a raw JSON string under a "music-*" key. */
    public static void setRaw(Context ctx, String key, String rawJson) {
        if (ctx == null || key == null) return;
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (rawJson == null) ed.remove(key);
        else ed.putString(key, rawJson);
        ed.apply();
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

    /** "light"/"dark" (unquoted), default "light" like the WebView. */
    public static String theme(Context ctx) {
        Object v = parse(getRaw(ctx, KEY_THEME, null));
        return v instanceof String && !((String) v).isEmpty()
                ? (String) v : "light";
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
}
