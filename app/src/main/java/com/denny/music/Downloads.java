package com.denny.music;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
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
    /** Path .tmp unduhan yang sedang ditulis (dilindungi
     *  dari hapus cache / pembersihan basi). */
    private static final Set<String> ACTIVE_TMP =
            Collections.synchronizedSet(new HashSet<String>());
    /** Generasi pembatalan unduhan offline (cancelDownloads). */
    private static volatile int cancelGeneration = 0;
    private static volatile long lastTmpCleanupMs = 0;

    /** Batalkan unduhan offline yang antre/sedang jalan.
     *  File unduhan yang sudah selesai TIDAK dihapus. */
    public static void cancelDownloads() {
        cancelGeneration++;
    }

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

    /** Total byte semua file unduhan yang masih ada. */
    public static long totalBytes(Context ctx) {
        long total = 0;
        for (InnerTube.Song s : list(ctx)) {
            File f = fileFor(ctx, s.videoId);
            if (f != null) total += f.length();
        }
        return total;
    }

    /** "3,2 MB" / "512 KB" / "1,1 GB" (koma desimal Indonesia). */
    public static String formatBytes(long bytes) {
        if (bytes < 1024L * 1024L) {
            return Math.max(0, bytes / 1024L) + " KB";
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return trim1(bytes / (1024f * 1024f)) + " MB";
        }
        return trim1(bytes / (1024f * 1024f * 1024f)) + " GB";
    }

    private static String trim1(float v) {
        String s = String.format(java.util.Locale.US, "%.1f", v);
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s.replace('.', ',');
    }

    /**
     * Tegakkan batas cache lagu (Pengaturan > Batas cache):
     * file cache lagu di cacheDir/hls (*_v4.aac/*.prog, bukan
     * file .part yang sedang ditulis dan bukan unduhan
     * offline di files/downloads) dihapus dari yang paling
     * lama sampai di bawah batas. Batas 0/"otomatis" =
     * perilaku lama persis (12 lagu terbaru). File keep,
     * alsoKeep, dan file lagu yang sedang diputar tidak
     * pernah dihapus. Return jumlah file yang dihapus.
     * Dipanggil PlayerService setelah cache baru tersimpan
     * dan Pengaturan segera setelah batas diganti.
     */
    public static int trimSongCache(Context ctx, File keep,
                                    File alsoKeep) {
        if (ctx == null) return 0;
        int deleted = 0;
        try {
            File dir = new File(ctx.getCacheDir(), "hls");
            // .part/.tmp ikut dihitung batas (Audit30); yang
            // basi (>1 jam, bukan sedang ditulis) dibersihkan,
            // yang segar/aktif tidak pernah dihapus di sini.
            File[] files = dir.listFiles((d, name) ->
                    name.contains("_v4."));
            if (files == null || files.length == 0) return 0;
            // LRU: urut terakhir dipakai (validCacheFile
            // menyentuh mtime saat cache dipakai, Audit31),
            // bukan waktu unduh.
            java.util.Arrays.sort(files, (a, b) -> Long.compare(
                    b.lastModified(), a.lastModified()));
            File playing = null;
            try {
                PlayerService svc = PlayerService.instance;
                if (svc != null) playing = svc.currentLocalFileInfo();
            } catch (Throwable ignored) {}
            long limit = AudioFx.cacheLimitBytes(ctx);
            long now = System.currentTimeMillis();
            long total = 0;
            int keptSongs = 0;
            for (File f : files) {
                String name = f.getName();
                boolean partial = name.endsWith(".part")
                        || name.endsWith(".tmp");
                boolean protectedFile = f.equals(keep)
                        || f.equals(alsoKeep)
                        || f.equals(playing)
                        || ACTIVE_TMP.contains(f.getAbsolutePath());
                if (partial) {
                    boolean stale = now - f.lastModified()
                            > 60L * 60 * 1000;
                    if (stale && !protectedFile) {
                        if (f.delete()) deleted++;
                    } else {
                        total += f.length();
                    }
                    continue;
                }
                keptSongs++;
                if (limit <= 0) {
                    if (keptSongs > 12 && !protectedFile
                            && f.delete()) {
                        deleted++;
                    }
                } else {
                    total += f.length();
                    if (total > limit && !protectedFile) {
                        long len = f.length();
                        if (f.delete()) {
                            deleted++;
                            total -= len;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return deleted;
    }

    // ---- hapus cache aman + jujur (Audit29) -------------------------------
    // Pengaturan WAJIB memakai ini, bukan deleteRec(cacheDir):
    // file yang sedang diputar, unduhan offline (files/downloads,
    // di luar cache), APK pembaruan, data WebView, dan .part/.tmp
    // yang sedang ditulis tidak dihapus. Hasilnya jujur:
    // jumlah/byte terhapus, gagal, dan dilindungi dilaporkan.

    public static final class ClearResult {
        public int deletedFiles;
        public long deletedBytes;
        public int failedFiles;
        public int protectedFiles;
    }

    private static final List<Runnable> MEMORY_CLEARERS =
            Collections.synchronizedList(new ArrayList<Runnable>());

    /** Daftarkan pembersih cache memori (bitmap, daftar, dll)
     *  dari permukaan lain; dipanggil clearCache(). */
    public static void registerMemoryCacheClearer(Runnable r) {
        if (r != null) MEMORY_CLEARERS.add(r);
    }

    public static ClearResult clearCache(Context ctx) {
        ClearResult result = new ClearResult();
        if (ctx == null) return result;
        Context app = ctx.getApplicationContext();
        File playing = null;
        try {
            PlayerService svc = PlayerService.instance;
            if (svc != null) {
                playing = svc.currentLocalFileInfo();
                svc.clearMemoryCaches();
            }
        } catch (Throwable ignored) {}
        // Cache konten persisten + hook memori permukaan lain.
        try { NativeData.setHomeCacheJson(app, null); }
        catch (Throwable ignored) {}
        synchronized (MEMORY_CLEARERS) {
            for (Runnable r : MEMORY_CLEARERS) {
                try { r.run(); } catch (Throwable ignored) {}
            }
        }
        try {
            app.sendBroadcast(new android.content.Intent(
                    "com.denny.music.CLEAR_MEMORY_CACHES")
                    .setPackage(app.getPackageName()));
        } catch (Throwable ignored) {}
        File cache = app.getCacheDir();
        File[] kids = cache == null ? null : cache.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteCacheRec(k, playing, result);
            }
        }
        cleanupStaleDownloadTmp(app, true);
        return result;
    }

    private static void deleteCacheRec(File f, File playing,
                                       ClearResult result) {
        if (f == null) return;
        String name = f.getName().toLowerCase(java.util.Locale.US);
        boolean protect = f.equals(playing)
                || ACTIVE_TMP.contains(f.getAbsolutePath())
                || name.endsWith(".apk")
                || name.contains("webview")
                || name.equals("downloads");
        if (f.isDirectory()) {
            if (protect) { result.protectedFiles++; return; }
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    deleteCacheRec(k, playing, result);
                }
            }
            // Direktori kosong saja yang dihapus; bila masih
            // ada isi terlindungi, biarkan (jujur, bukan gagal).
            File[] left = f.listFiles();
            if (left == null || left.length == 0) f.delete();
            return;
        }
        // .part/.tmp segar mungkin sedang ditulis pemutar.
        if ((name.endsWith(".part") || name.endsWith(".tmp"))
                && System.currentTimeMillis() - f.lastModified()
                        < 10L * 60 * 1000) {
            protect = true;
        }
        if (protect) { result.protectedFiles++; return; }
        long len = f.length();
        if (f.delete()) {
            result.deletedFiles++;
            result.deletedBytes += len;
        } else {
            result.failedFiles++;
        }
    }

    /** Bersihkan .tmp unduhan basi (crash/batal) di
     *  files/downloads; .tmp unduhan berjalan dilindungi.
     *  File unduhan selesai tidak pernah disentuh. */
    public static int cleanupStaleDownloadTmp(Context ctx,
                                              boolean force) {
        if (ctx == null) return 0;
        long now = System.currentTimeMillis();
        if (!force && now - lastTmpCleanupMs < 10L * 60 * 1000) {
            return 0;
        }
        lastTmpCleanupMs = now;
        int deleted = 0;
        try {
            File[] files = dir(ctx).listFiles((d, name) ->
                    name.endsWith(".tmp") || name.endsWith(".bak"));
            if (files == null) return 0;
            for (File f : files) {
                if (ACTIVE_TMP.contains(f.getAbsolutePath())) {
                    continue;
                }
                // .bak adalah cadangan unduhan lama saat
                // penggantian; hanya basi yang dibuang.
                if (now - f.lastModified() > 60L * 60 * 1000
                        && f.delete()) {
                    deleted++;
                }
            }
        } catch (Throwable ignored) {}
        return deleted;
    }

    public static List<InnerTube.Song> list(Context ctx) {
        cleanupStaleDownloadTmp(ctx, false);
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

    /**
     * Metadata unduhan yang filenya hilang/rusak (P17):
     * entri TIDAK dihapus dari metadata, jadi lagu bisa
     * diunduh ulang/memulihkan tanpa kehilangan daftar.
     * list() hanya menampilkan yang filenya utuh.
     */
    public static List<InnerTube.Song> missingDownloads(Context ctx) {
        List<InnerTube.Song> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(
                    NativeData.getRaw(ctx, "__downloads__", "[]"));
            for (int i = 0; i < a.length(); i++) {
                InnerTube.Song s = InnerTube.Song.fromJson(
                        a.optJSONObject(i));
                if (!s.videoId.isEmpty()
                        && fileFor(ctx, s.videoId) == null) {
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
        // Mode offline: hanya lagu unduhan, tidak ada unduhan
        // baru (jaringan) sampai mode dimatikan di Pengaturan.
        if (AudioFx.isOfflineMode(app)) {
            if (cb != null) {
                cb.onDone(false, "Mode offline aktif, "
                        + "matikan dulu di Pengaturan untuk mengunduh");
            }
            return;
        }
        // Unduh hanya lewat Wi-Fi (Pengaturan): di data
        // seluler unduhan tidak dimulai, pesan jelas.
        if (SettingsActivity.wifiOnlyDownloads(app)
                && !onWifi(app)) {
            if (cb != null) {
                cb.onDone(false, "Unduh hanya lewat Wi-Fi aktif, "
                        + "sambungkan Wi-Fi dulu untuk mengunduh");
            }
            return;
        }
        if (!IN_PROGRESS.add(song.videoId)) {
            if (cb != null) cb.onDone(false, "Sedang diunduh…");
            return;
        }
        final int gen = cancelGeneration;
        IO.execute(() -> {
            boolean ok = false;
            try {
                ok = downloadBlocking(app, song, gen);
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
        if (SettingsActivity.wifiOnlyDownloads(app)
                && !onWifi(app)) {
            if (cb != null) {
                cb.onDone(false, "Unduh hanya lewat Wi-Fi aktif, "
                        + "sambungkan Wi-Fi dulu untuk mengunduh");
            }
            return;
        }
        final int gen = cancelGeneration;
        IO.execute(() -> {
            int okCount = 0;
            for (InnerTube.Song s : songs) {
                if (s == null || s.videoId.isEmpty()) continue;
                if (isDownloaded(app, s.videoId)) {
                    remember(app, s);
                    okCount++;
                    continue;
                }
                // P11: cek ULANG tiap lagu, bukan hanya di
                // awal batch: Wi-Fi bisa putus / mode offline
                // bisa dinyalakan di tengah unduhan album.
                if (gen != cancelGeneration) break;
                if (AudioFx.isOfflineMode(app)) continue;
                if (SettingsActivity.wifiOnlyDownloads(app)
                        && !onWifi(app)) continue;
                if (!IN_PROGRESS.add(s.videoId)) continue;
                try {
                    if (downloadBlocking(app, s, gen)) okCount++;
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

    /** Alasan unduhan tidak boleh jalan sekarang, atau null.
     *  Dicek saat mulai, sebelum tiap kandidat, dan berkala
     *  di tengah transfer (P11): Wi-Fi putus ke seluler atau
     *  mode offline dinyalakan = berhenti, .tmp dibuang,
     *  unduhan lama yang utuh tidak disentuh. */
    private static String downloadBlockedReason(Context ctx,
                                                int gen) {
        if (gen != cancelGeneration) return "dibatalkan";
        if (AudioFx.isOfflineMode(ctx)) return "mode offline";
        if (SettingsActivity.wifiOnlyDownloads(ctx)
                && !onWifi(ctx)) {
            return "bukan Wi-Fi";
        }
        return null;
    }

    private static boolean downloadBlocking(Context ctx,
                                            InnerTube.Song song,
                                            int gen) {
        if (downloadBlockedReason(ctx, gen) != null) return false;
        InnerTube.authCookie = Auth.cookie(ctx);
        List<InnerTube.Stream> cands = InnerTube
                .resolveStreamCandidates(song.videoId, true, false);
        if (cands == null || cands.isEmpty()) {
            cands = InnerTube.resolveStreamCandidates(
                    song.videoId, false, false);
        }
        if (cands == null) return false;
        // Kualitas unduhan (terpisah dari streaming):
        // urutan kandidat digeser sesuai pilihan, semua
        // kandidat tetap dicoba sebagai cadangan supaya
        // unduhan tidak gagal hanya karena kualitas.
        cands = orderForDownloadQuality(ctx, cands);
        // Tinggi: HLS dulu (terbukti utuh), lalu
        // progressive -- perilaku lama. Sedang/Rendah:
        // satu putaran mengikuti urutan kualitas di atas.
        boolean highQ = "high".equals(
                SettingsActivity.downloadQuality(ctx));
        for (int pass = 0; pass < (highQ ? 2 : 1); pass++) {
            for (InnerTube.Stream st : cands) {
                if (downloadBlockedReason(ctx, gen) != null) {
                    return false;
                }
                if (st == null || st.url == null || st.url.isEmpty()) {
                    continue;
                }
                if (highQ && pass == 0 && !st.isHls) continue;
                if (highQ && pass == 1 && st.isHls) continue;
                File out = new File(dir(ctx), safe(song.videoId)
                        + (st.isHls ? ".aac" : ".prog"));
                File tmp = new File(dir(ctx),
                        safe(song.videoId) + ".tmp");
                ACTIVE_TMP.add(tmp.getAbsolutePath());
                boolean ok;
                try {
                    ok = st.isHls
                            ? downloadHls(ctx, st, tmp, gen)
                            : downloadProgressive(ctx, st, tmp, gen);
                } finally {
                    ACTIVE_TMP.remove(tmp.getAbsolutePath());
                }
                if (ok && validFile(tmp, song.durationSec)) {
                    // P17: unduhan lama tidak dihapus sebelum
                    // penggantinya terbukti terpasang; gagal
                    // rename = cadangan dipulihkan.
                    File bak = new File(dir(ctx),
                            safe(song.videoId) + ".bak");
                    boolean hadOld = out.exists();
                    if (hadOld) {
                        if (bak.exists()) bak.delete();
                        if (!out.renameTo(bak)) {
                            tmp.delete();
                            return isDownloaded(ctx, song.videoId);
                        }
                    }
                    if (tmp.renameTo(out)) {
                        if (bak.exists()) bak.delete();
                        remember(ctx, song);
                        return true;
                    }
                    if (hadOld && bak.exists()) bak.renameTo(out);
                }
                tmp.delete();
            }
        }
        return false;
    }

    /** Sedang tersambung Wi-Fi/ethernet? */
    public static boolean onWifi(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(
                            Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= 23) {
                Network net = cm.getActiveNetwork();
                if (net == null) return false;
                NetworkCapabilities caps =
                        cm.getNetworkCapabilities(net);
                return caps != null && (caps.hasTransport(
                        NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(
                                NetworkCapabilities.TRANSPORT_ETHERNET));
            }
            android.net.NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected()
                    && info.getType() == ConnectivityManager.TYPE_WIFI;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Sedang di data seluler (bukan Wi-Fi/ethernet)? */
    public static boolean onMobileData(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getSystemService(
                            Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= 23) {
                Network net = cm.getActiveNetwork();
                if (net == null) return false;
                NetworkCapabilities caps =
                        cm.getNetworkCapabilities(net);
                return caps != null
                        && caps.hasTransport(
                                NetworkCapabilities.TRANSPORT_CELLULAR)
                        && !caps.hasTransport(
                                NetworkCapabilities.TRANSPORT_WIFI)
                        && !caps.hasTransport(
                                NetworkCapabilities.TRANSPORT_ETHERNET);
            }
            android.net.NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected()
                    && info.getType()
                            == ConnectivityManager.TYPE_MOBILE;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Urutan kandidat unduhan menurut Kualitas unduhan.
     * Tinggi = perilaku lama persis (HLS dulu). Sedang
     * mengutamakan progressive ~128-160k (itag 140/251).
     * Rendah mengutamakan bitrate kecil (139/249/250).
     * Jalur pemutaran tidak disentuh sama sekali.
     */
    private static List<InnerTube.Stream> orderForDownloadQuality(
            Context ctx, List<InnerTube.Stream> cands) {
        String q = SettingsActivity.downloadQuality(ctx);
        if ("high".equals(q)) return cands;
        List<InnerTube.Stream> out = new ArrayList<>(cands);
        java.util.Collections.sort(out, (a, b) ->
                Integer.compare(downloadRank(q, a),
                        downloadRank(q, b)));
        return out;
    }

    private static int downloadRank(String q,
                                    InnerTube.Stream st) {
        if (st == null) return 99;
        if ("low".equals(q)) {
            switch (st.itag) {
                case 139: case 249: return 0;
                case 250: return 1;
                case 140: case 251: return 2;
                default: return st.isHls ? 4 : 3;
            }
        }
        // medium
        switch (st.itag) {
            case 140: case 251: return 0;
            case 250: return 1;
            case 139: case 249: return 2;
            default: return st.isHls ? 4 : 3;
        }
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

    private static boolean downloadProgressive(Context ctx,
                                               InnerTube.Stream st,
                                               File tmp, int gen) {
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            long total = st.contentLength;
            long got = 0;
            int chunk = 512 * 1024;
            while (total <= 0 || got < total) {
                if (downloadBlockedReason(ctx, gen) != null) {
                    return false;
                }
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

    private static boolean downloadHls(Context ctx,
                                       InnerTube.Stream st,
                                       File tmp, int gen) {
        try {
            List<String> segments = hlsSegments(st);
            if (segments.isEmpty()) return false;
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                for (String seg : segments) {
                    if (downloadBlockedReason(ctx, gen) != null) {
                        return false;
                    }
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
