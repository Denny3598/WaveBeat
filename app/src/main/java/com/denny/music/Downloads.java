package com.denny.music;

import android.content.Context;
import android.media.MediaMetadataRetriever;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v1.7.5 (Denny): unduh lagu buat offline. File disimpan di
 * files/downloads (bukan cache, tidak di-prune), metadata di
 * NativeData "__downloads__". Jalur unduh memakai resolve yang
 * sama dengan pemutaran (HLS diunduh utuh + strip ID3 per
 * segmen, progressive diunduh utuh terverifikasi ukuran);
 * jalur pemutaran terkunci tidak diubah -- PlayerService
 * hanya memeriksa file unduhan sebelum resolve.
 */
public final class Downloads {

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private static final ExecutorService IO =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "wavebeat-download");
                t.setDaemon(true);
                return t;
            });
    private static final Set<String> IN_PROGRESS =
            Collections.synchronizedSet(new HashSet<String>());

    private Downloads() {}

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "downloads");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static String safe(String videoId) {
        return videoId == null ? ""
                : videoId.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    /** File unduhan lagu ini, atau null bila belum diunduh. */
    public static File fileFor(Context ctx, String videoId) {
        if (ctx == null || videoId == null || videoId.isEmpty()) {
            return null;
        }
        File aac = new File(dir(ctx), safe(videoId) + ".aac");
        if (aac.isFile() && aac.length() > 200000) return aac;
        File prog = new File(dir(ctx), safe(videoId) + ".prog");
        if (prog.isFile() && prog.length() > 200000) return prog;
        return null;
    }

    public static boolean isDownloaded(Context ctx, String videoId) {
        return fileFor(ctx, videoId) != null;
    }

    public static boolean isDownloading(String videoId) {
        return videoId != null && IN_PROGRESS.contains(videoId);
    }

    public static List<InnerTube.Song> list(Context ctx) {
        List<InnerTube.Song> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(
                    NativeData.getRaw(ctx, "__downloads__", "[]"));
            for (int i = 0; i < a.length(); i++) {
                InnerTube.Song s = InnerTube.Song.fromJson(
                        a.optJSONObject(i));
                if (!s.videoId.isEmpty()
                        && fileFor(ctx, s.videoId) != null) {
                    out.add(s);
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void remember(Context ctx, InnerTube.Song song) {
        try {
            JSONArray a = new JSONArray(
                    NativeData.getRaw(ctx, "__downloads__", "[]"));
            JSONArray keep = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !song.videoId.equals(
                        o.optString("videoId"))) {
                    keep.put(o);
                }
            }
            keep.put(song.toJson());
            NativeData.setRaw(ctx, "__downloads__", keep.toString());
        } catch (Throwable ignored) {}
    }

    public static void delete(Context ctx, String videoId) {
        try {
            File f = fileFor(ctx, videoId);
            if (f != null) f.delete();
            JSONArray a = new JSONArray(
                    NativeData.getRaw(ctx, "__downloads__", "[]"));
            JSONArray keep = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !videoId.equals(
                        o.optString("videoId"))) {
                    keep.put(o);
                }
            }
            NativeData.setRaw(ctx, "__downloads__", keep.toString());
        } catch (Throwable ignored) {}
    }

    /**
     * Unduh satu lagu di latar. Callback dipanggil di main
     * thread. Bila sudah terunduh, langsung ok.
     */
    public static void download(final Context ctx,
                                final InnerTube.Song song,
                                final Callback cb) {
        if (ctx == null || song == null || song.videoId.isEmpty()) {
            if (cb != null) cb.onDone(false, "Lagu tidak valid");
            return;
        }
        final Context app = ctx.getApplicationContext();
        if (isDownloaded(app, song.videoId)) {
            remember(app, song);
            if (cb != null) cb.onDone(true, "Sudah terunduh");
            return;
        }
        if (!IN_PROGRESS.add(song.videoId)) {
            if (cb != null) cb.onDone(false, "Sedang diunduh…");
            return;
        }
        IO.execute(() -> {
            boolean ok = false;
            try {
                ok = downloadBlocking(app, song);
            } catch (Throwable ignored) {}
            IN_PROGRESS.remove(song.videoId);
            final boolean done = ok;
            Ui.main(() -> {
                if (cb != null) {
                    cb.onDone(done, done
                            ? "Terunduh, bisa diputar offline"
                            : "Unduh gagal, coba lagi");
                }
            });
        });
    }

    /** Unduh banyak lagu (album) berurutan di latar. */
    public static void downloadAll(final Context ctx,
                                   final List<InnerTube.Song> songs,
                                   final Callback cb) {
        if (ctx == null || songs == null || songs.isEmpty()) {
            if (cb != null) cb.onDone(false, "Tidak ada lagu");
            return;
        }
        final Context app = ctx.getApplicationContext();
        IO.execute(() -> {
            int okCount = 0;
            for (InnerTube.Song s : songs) {
                if (s == null || s.videoId.isEmpty()) continue;
                if (isDownloaded(app, s.videoId)) {
                    remember(app, s);
                    okCount++;
                    continue;
                }
                if (!IN_PROGRESS.add(s.videoId)) continue;
                try {
                    if (downloadBlocking(app, s)) okCount++;
                } catch (Throwable ignored) {}
                IN_PROGRESS.remove(s.videoId);
            }
            final int done = okCount;
            final int total = songs.size();
            Ui.main(() -> {
                if (cb != null) {
                    cb.onDone(done > 0,
                            done + " dari " + total
                                    + " lagu terunduh offline");
                }
            });
        });
    }

    private static boolean downloadBlocking(Context ctx,
                                            InnerTube.Song song) {
        InnerTube.authCookie = Auth.cookie(ctx);
        List<InnerTube.Stream> cands = InnerTube
                .resolveStreamCandidates(song.videoId, true, false);
        if (cands == null || cands.isEmpty()) {
            cands = InnerTube.resolveStreamCandidates(
                    song.videoId, false, false);
        }
        if (cands == null) return false;
        // HLS dulu (terbukti utuh), lalu progressive.
        for (int pass = 0; pass < 2; pass++) {
            for (InnerTube.Stream st : cands) {
                if (st == null || st.url == null || st.url.isEmpty()) {
                    continue;
                }
                if (pass == 0 && !st.isHls) continue;
                if (pass == 1 && st.isHls) continue;
                File out = new File(dir(ctx), safe(song.videoId)
                        + (st.isHls ? ".aac" : ".prog"));
                File tmp = new File(dir(ctx),
                        safe(song.videoId) + ".tmp");
                boolean ok = st.isHls
                        ? downloadHls(st, tmp)
                        : downloadProgressive(st, tmp);
                if (ok && validFile(tmp, song.durationSec)) {
                    if (out.exists()) out.delete();
                    if (tmp.renameTo(out)) {
                        remember(ctx, song);
                        return true;
                    }
                }
                tmp.delete();
            }
        }
        return false;
    }

    private static boolean validFile(File f, int durationSec) {
        try {
            if (f == null || !f.isFile() || f.length() <= 200000) {
                return false;
            }
            MediaMetadataRetriever r = new MediaMetadataRetriever();
            try {
                r.setDataSource(f.getAbsolutePath());
                String d = r.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d == null) return false;
                long durMs = Long.parseLong(d);
                if (durMs <= 0) return false;
                // Toleransi sama seperti cache pemutaran:
                // durasi file tidak boleh jauh lebih pendek.
                if (durationSec > 20
                        && durMs < (durationSec - 8) * 1000L) {
                    return false;
                }
                return true;
            } finally {
                try { r.release(); } catch (Throwable ignored) {}
            }
        } catch (Throwable t) {
            return false;
        }
    }

    private static HttpURLConnection open(String url,
                                          InnerTube.Stream st)
            throws Exception {
        HttpURLConnection c =
                (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        String ua = st.userAgent == null || st.userAgent.isEmpty()
                ? "Mozilla/5.0" : st.userAgent;
        c.setRequestProperty("User-Agent", ua);
        String cookie = InnerTube.authCookie;
        if (st.authenticatedMusic && cookie != null
                && !cookie.isEmpty()) {
            c.setRequestProperty("Cookie", cookie);
        }
        return c;
    }

    private static byte[] fetch(String url, InnerTube.Stream st,
                                String range) throws Exception {
        HttpURLConnection c = open(url, st);
        if (range != null) c.setRequestProperty("Range", range);
        try {
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return null;
            try (InputStream in = c.getInputStream();
                 ByteArrayOutputStream out =
                         new ByteArrayOutputStream()) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            c.disconnect();
        }
    }

    private static boolean downloadProgressive(InnerTube.Stream st,
                                               File tmp) {
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            long total = st.contentLength;
            long got = 0;
            int chunk = 512 * 1024;
            while (total <= 0 || got < total) {
                long end = total > 0
                        ? Math.min(total - 1, got + chunk - 1)
                        : got + chunk - 1;
                byte[] part = fetch(st.url, st,
                        "bytes=" + got + "-" + end);
                if (part == null || part.length == 0) return false;
                out.write(part);
                got += part.length;
                if (total <= 0 && part.length < chunk) break;
                if (part.length < (end - (got - part.length) + 1)
                        && total > 0 && got < total) {
                    // Potongan pendek tapi belum utuh: lanjut
                    // dari posisi sekarang, jangan berhenti.
                    continue;
                }
            }
            out.flush();
            return total <= 0 || got >= total;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean downloadHls(InnerTube.Stream st, File tmp) {
        try {
            List<String> segments = hlsSegments(st);
            if (segments.isEmpty()) return false;
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                for (String seg : segments) {
                    byte[] data = null;
                    for (int attempt = 0; attempt < 3
                            && data == null; attempt++) {
                        try {
                            data = fetch(seg, st, null);
                        } catch (Throwable ignored) {}
                    }
                    if (data == null || data.length == 0) {
                        return false;
                    }
                    // Strip ID3 per segmen (akar v1.2.8: Android
                    // berhenti di ID3 segmen kedua).
                    int skip = id3Length(data);
                    out.write(data, skip, data.length - skip);
                }
                out.flush();
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static List<String> hlsSegments(InnerTube.Stream st)
            throws Exception {
        String url = st.url;
        for (int hop = 0; hop < 3; hop++) {
            byte[] body = fetch(url, st, null);
            if (body == null) return Collections.emptyList();
            String text = new String(body, "UTF-8");
            List<String> segments = new ArrayList<>();
            String bestVariant = "";
            long bestBandwidth = -1;
            long pendingBandwidth = -1;
            for (String raw : text.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    pendingBandwidth = -1;
                    int at = line.indexOf("BANDWIDTH=");
                    if (at >= 0) {
                        String rest = line.substring(at + 10);
                        int comma = rest.indexOf(',');
                        if (comma >= 0) rest = rest.substring(0, comma);
                        try {
                            pendingBandwidth =
                                    Long.parseLong(rest.trim());
                        } catch (Throwable ignored) {}
                    }
                    continue;
                }
                if (line.startsWith("#")) continue;
                String abs = line.startsWith("http")
                        ? line
                        : new URL(new URL(url), line).toString();
                if (pendingBandwidth >= 0 || bestVariant.isEmpty()
                        && segments.isEmpty()
                        && text.contains("#EXT-X-STREAM-INF")) {
                    if (pendingBandwidth > bestBandwidth) {
                        bestBandwidth = pendingBandwidth;
                        bestVariant = abs;
                    }
                    pendingBandwidth = -1;
                } else {
                    segments.add(abs);
                }
            }
            if (!segments.isEmpty()) return segments;
            if (bestVariant.isEmpty()) return segments;
            url = bestVariant;
        }
        return Collections.emptyList();
    }

    private static int id3Length(byte[] b) {
        if (b.length < 10 || b[0] != 'I' || b[1] != 'D'
                || b[2] != '3') return 0;
        int size = ((b[6] & 0x7f) << 21) | ((b[7] & 0x7f) << 14)
                | ((b[8] & 0x7f) << 7) | (b[9] & 0x7f);
        int total = 10 + size + ((b[5] & 0x10) != 0 ? 10 : 0);
        return total > 10 && total < b.length ? total : 0;
    }
}
