package com.denny.music;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.media.MediaMetadataRetriever;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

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
    private static final java.util.concurrent.atomic.AtomicInteger
            CANCEL_GEN = new java.util.concurrent.atomic.AtomicInteger();
    private static volatile long lastTmpCleanupMs = 0;
    private static final Set<HttpURLConnection> ACTIVE_CONNS =
            Collections.synchronizedSet(new HashSet<HttpURLConnection>());
    private static final java.util.concurrent.atomic.AtomicBoolean
            BATCH_RUNNING = new java.util.concurrent.atomic.AtomicBoolean();
    private static final java.util.concurrent.atomic.AtomicInteger
            ACTIVE_JOBS = new java.util.concurrent.atomic.AtomicInteger();

    /** Batalkan unduhan offline yang antre/sedang jalan:
     *  generasi naik + koneksi aktif diputus, bukan hanya
     *  flag yang dicek sesudah segmen selesai. File yang
     *  sudah selesai TIDAK dihapus. */
    public static void cancelDownloads() {
        CANCEL_GEN.incrementAndGet();
        synchronized (ACTIVE_CONNS) {
            for (HttpURLConnection c : ACTIVE_CONNS) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }
    private static int cancelGeneration() { return CANCEL_GEN.get(); }

    /** FGS unduhan (mega3): proses tidak dibunuh diam-diam
     *  selagi unduhan jalan tanpa pemutaran. */
    public static class DownloadService extends Service {
        @Override public IBinder onBind(Intent i) { return null; }
        @Override public int onStartCommand(Intent i, int f, int id) {
            try {
                NotificationManager nm = (NotificationManager)
                        getSystemService(NOTIFICATION_SERVICE);
                if (Build.VERSION.SDK_INT >= 26 && nm != null) {
                    nm.createNotificationChannel(new NotificationChannel(
                            "downloads", "Unduhan",
                            NotificationManager.IMPORTANCE_LOW));
                }
                Notification.Builder b = Build.VERSION.SDK_INT >= 26
                        ? new Notification.Builder(this, "downloads")
                        : new Notification.Builder(this);
                Notification n = b.setContentTitle("WaveBeat")
                        .setContentText("Mengunduh lagu untuk offline…")
                        .setSmallIcon(R.drawable.ic_stat_music)
                        .setOngoing(true).build();
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(4711, n,
                            android.content.pm.ServiceInfo
                                    .FOREGROUND_SERVICE_TYPE_DATA_SYNC);
                } else {
                    startForeground(4711, n);
                }
            } catch (Throwable ignored) {}
            return START_NOT_STICKY;
        }
    }
    private static void jobStarted(Context ctx) {
        if (ACTIVE_JOBS.incrementAndGet() == 1) {
            try {
                Intent i = new Intent(ctx, DownloadService.class);
                if (Build.VERSION.SDK_INT >= 26)
                    ctx.startForegroundService(i);
                else ctx.startService(i);
            } catch (Throwable ignored) {}
        }
    }
    private static void jobFinished(Context ctx) {
        if (ACTIVE_JOBS.decrementAndGet() <= 0) {
            ACTIVE_JOBS.set(0);
            try { ctx.stopService(new Intent(ctx,
                    DownloadService.class)); }
            catch (Throwable ignored) {}
        }
    }

    private Downloads() {}

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "downloads");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static String safe(String videoId) {
        if (videoId == null) return "";
        String cleaned = videoId.replaceAll("[^A-Za-z0-9_-]", "_");
        // H30/D3: a/b, a_b, a:b tidak lagi bertabrakan dan
        // nama tidak pernah ENAMETOOLONG: sufiks hash id asli
        // + potong 80 char. File lama tetap dicari fileFor.
        String hash;
        try {
            byte[] d = java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(videoId.getBytes("UTF-8"));
            hash = String.format(java.util.Locale.US,
                    "%02x%02x%02x%02x", d[0], d[1], d[2], d[3]);
        } catch (Throwable t) {
            hash = Integer.toHexString(videoId.hashCode());
        }
        if (cleaned.length() > 80) cleaned = cleaned.substring(0, 80);
        return cleaned + "-" + hash;
    }
    private static String legacySafe(String videoId) {
        return videoId == null ? ""
                : videoId.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    /** Alias baris video album -> videoId audio hasil swap,
     *  supaya menu unduhan dan putar offline dari baris asal
     *  menemukan file audio yang sama. */
    private static String downloadAlias(Context ctx,
                                        String videoId) {
        try {
            JSONObject a = new JSONObject(NativeData.getRaw(
                    ctx, "__download_aliases__", "{}"));
            String target = a.optString(videoId, "");
            return target == null ? "" : target;
        } catch (Throwable ignored) { return ""; }
    }
    private static void rememberDownloadAlias(Context ctx,
            String originalId, String audioId) {
        if (ctx == null || originalId == null
                || audioId == null || originalId.isEmpty()
                || audioId.isEmpty()
                || originalId.equals(audioId)) return;
        try {
            JSONObject a = new JSONObject(NativeData.getRaw(
                    ctx, "__download_aliases__", "{}"));
            a.put(originalId, audioId);
            NativeData.setRaw(ctx, "__download_aliases__",
                    a.toString());
        } catch (Throwable ignored) {}
    }
    private static void forgetDownloadAliases(Context ctx,
            String videoId, String targetId) {
        try {
            JSONObject a = new JSONObject(NativeData.getRaw(
                    ctx, "__download_aliases__", "{}"));
            JSONArray names = a.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String key = names.optString(i, "");
                    if (key.equals(videoId)
                            || key.equals(targetId)
                            || a.optString(key, "")
                                    .equals(targetId)) {
                        a.remove(key);
                    }
                }
            }
            NativeData.setRaw(ctx, "__download_aliases__",
                    a.toString());
        } catch (Throwable ignored) {}
    }

    /** File unduhan lagu ini, atau null bila belum diunduh. */
    public static File fileFor(Context ctx, String videoId) {
        if (ctx == null || videoId == null || videoId.isEmpty()) {
            return null;
        }
        File direct = directFileFor(ctx, videoId);
        if (direct != null) return direct;
        String alias = downloadAlias(ctx, videoId);
        return alias.isEmpty() || alias.equals(videoId)
                ? null : directFileFor(ctx, alias);
    }
    private static File directFileFor(Context ctx,
                                      String videoId) {
        for (String baseName : new String[]{safe(videoId),
                legacySafe(videoId)}) {
            for (String ext : new String[]{".aac", ".prog"}) {
                File f = new File(dir(ctx), baseName + ext);
                // File final hanya lahir sesudah validFile:
                // interlude pendek sah tidak ditolak ukuran.
                if (f.isFile() && f.length() > 8192) return f;
            }
        }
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
        if (bytes < 0) bytes = 0;
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) {
            return trim1(bytes / 1024f) + " KB";
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return trim1(bytes / (1024f * 1024f)) + " MB";
        }
        if (bytes < 1024L * 1024L * 1024L * 1024L) {
            return trim1(bytes / (1024f * 1024f * 1024f)) + " GB";
        }
        return trim1(bytes / (1024f * 1024f * 1024f * 1024f)) + " TB";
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
                    total += f.length();
                    // F58: otomatis juga dibatasi byte, bukan
                    // hanya 12 lagu (episode panjang = GB).
                    if ((keptSongs > 12
                            || total > 1536L * 1024 * 1024)
                            && !protectedFile && f.delete()) {
                        deleted++;
                        total -= f.length();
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
        try { Img.clearMemoryCache(); } catch (Throwable ignored) {}
        try { AppleArt.clearCaches(app); } catch (Throwable ignored) {}
        try { LyricsEngine.clearCaches(app); } catch (Throwable ignored) {}
        try { Api.clearContentCaches(app); } catch (Throwable ignored) {}
        // APK update lama (F39): hanya pending terbaru yang
        // dilindungi deleteCacheRec, sisanya dibersihkan di
        // Updater.pruneOldApks.
        try { Updater.pruneOldApks(app); } catch (Throwable ignored) {}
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
        Set<String> seenIds = new HashSet<>();
        try {
            JSONArray a = new JSONArray(
                    NativeData.getRaw(ctx, "__downloads__", "[]"));
            for (int i = 0; i < a.length(); i++) {
                InnerTube.Song s = InnerTube.Song.fromJson(
                        a.optJSONObject(i));
                if (!s.videoId.isEmpty()
                        && fileFor(ctx, s.videoId) != null
                        && !seenIds.contains(s.videoId)) {
                    seenIds.add(s.videoId);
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

    private static boolean remember(Context ctx, InnerTube.Song song) {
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
            return NativeData.setRaw(ctx, "__downloads__",
                    keep.toString());
        } catch (Throwable ignored) { return false; }
    }

    private static boolean rememberDownloaded(Context ctx,
                                              InnerTube.Song song) {
        if (directFileFor(ctx, song.videoId) != null) {
            return remember(ctx, song);
        }
        // File ditemukan lewat alias audio: metadata audio
        // sudah tersimpan; jangan simpan baris video asal
        // sebagai entri unduhan kedua.
        return fileFor(ctx, song.videoId) != null;
    }

    public static boolean delete(Context ctx, String videoId) {
        try {
            String aliasTarget = downloadAlias(ctx, videoId);
            if (!aliasTarget.isEmpty()
                    && !aliasTarget.equals(videoId)) {
                boolean ok = delete(ctx, aliasTarget);
                forgetDownloadAliases(ctx, videoId,
                        aliasTarget);
                return ok;
            }
            forgetDownloadAliases(ctx, videoId, videoId);
            // Kedua format + tmp/bak, bukan hanya fileFor (D4).
            for (String baseName : new String[]{safe(videoId),
                    legacySafe(videoId)}) {
                for (String ext : new String[]{".aac", ".prog",
                        ".tmp", ".bak"}) {
                    File f = new File(dir(ctx), baseName + ext);
                    if (f.exists()) f.delete();
                }
            }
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
            return NativeData.setRaw(ctx, "__downloads__",
                    keep.toString());
        } catch (Throwable ignored) { return false; }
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
            boolean remembered = rememberDownloaded(app, song);
            if (cb != null) cb.onDone(remembered, remembered
                    ? "Sudah terunduh"
                    : "File ada tapi metadata gagal disimpan");
            return;
        }
        if (!hasFreeSpace(app, song)) {
            if (cb != null) cb.onDone(false,
                    "Ruang penyimpanan tidak cukup untuk unduhan");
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
        final int gen = cancelGeneration();
        jobStarted(app);
        IO.execute(() -> {
            boolean ok = false;
            try {
                // Antrean dicek ulang (mega): lagu yang
                // keburu terunduh jalur lain tidak diunduh
                // ulang penuh.
                if (isDownloaded(app, song.videoId)) {
                    ok = rememberDownloaded(app, song);
                } else {
                    ok = downloadBlocking(app, song, gen);
                }
            } catch (Throwable ignored) {}
            IN_PROGRESS.remove(song.videoId);
            jobFinished(app);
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
        if (!BATCH_RUNNING.compareAndSet(false, true)) {
            if (cb != null) cb.onDone(false, "Sedang diunduh…");
            return;
        }
        // Dedupe + buang tidak valid sebelum hitung (F57).
        List<InnerTube.Song> unique = new ArrayList<>();
        Set<String> seenBatch = new HashSet<>();
        for (InnerTube.Song s : songs) {
            if (s == null || s.videoId.isEmpty()) continue;
            if (seenBatch.add(s.videoId)) unique.add(s);
        }
        final int gen = cancelGeneration();
        jobStarted(app);
        IO.execute(() -> {
            int okCount = 0;
            int skipped = 0;
            for (InnerTube.Song s : unique) {
                if (isDownloaded(app, s.videoId)) {
                    if (rememberDownloaded(app, s)) okCount++; else skipped++;
                    continue;
                }
                // P11: cek ULANG tiap lagu, bukan hanya di
                // awal batch: Wi-Fi bisa putus / mode offline
                // bisa dinyalakan di tengah unduhan album.
                if (gen != cancelGeneration()) { skipped++; break; }
                if (AudioFx.isOfflineMode(app)
                        || !hasFreeSpace(app, s)
                        || (SettingsActivity.wifiOnlyDownloads(app)
                                && !onWifi(app))) {
                    skipped++; continue;
                }
                if (!IN_PROGRESS.add(s.videoId)) { skipped++; continue; }
                try {
                    if (isDownloaded(app, s.videoId)) {
                        if (rememberDownloaded(app, s)) okCount++;
                        else skipped++;
                    } else if (downloadBlocking(app, s, gen)) okCount++;
                    else skipped++;
                } catch (Throwable ignored) { skipped++; }
                IN_PROGRESS.remove(s.videoId);
            }
            BATCH_RUNNING.set(false);
            jobFinished(app);
            final int done = okCount;
            final int total = unique.size();
            final int skip = skipped;
            Ui.main(() -> {
                if (cb != null) {
                    cb.onDone(done > 0 && skip == 0,
                            done + " dari " + total
                                    + " lagu terunduh offline"
                                    + (skip > 0 ? " (" + skip
                                            + " dilewati/gagal)" : ""));
                }
            });
        });
    }

    /** Alasan unduhan tidak boleh jalan sekarang, atau null.
     *  Dicek saat mulai, sebelum tiap kandidat, dan berkala
     *  di tengah transfer (P11): Wi-Fi putus ke seluler atau
     *  mode offline dinyalakan = berhenti, .tmp dibuang,
     *  unduhan lama yang utuh tidak disentuh. */
    private static boolean hasFreeSpace(Context ctx,
                                        InnerTube.Song song) {
        try {
            long usable = dir(ctx).getUsableSpace();
            long need = song != null && song.durationSec > 0
                    ? Math.max(8L * 1024 * 1024,
                            song.durationSec * 40L * 1024)
                    : 32L * 1024 * 1024;
            return usable <= 0 || usable > need;
        } catch (Throwable t) { return true; }
    }
    private static String downloadBlockedReason(Context ctx,
                                                int gen) {
        if (gen != cancelGeneration()) return "dibatalkan";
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
        // Audio-only: baris album belum tertukar dicoba
        // swap lagi di sini; gagal = tidak mengunduh
        // stream video diam-diam.
        if (PlayerService.needsAudioSwap(song)) {
            InnerTube.clearNegativeSwapCache();
            InnerTube.Song audio = null;
            try {
                audio = InnerTube.searchAudioVersion(
                        song.title, song.artist, song.album,
                        song.videoId, song.durationSec,
                        song.artistId, song.albumId, 15000L);
            } catch (Throwable ignored) {}
            if (audio == null || audio.videoId == null
                    || audio.videoId.isEmpty()) return false;
            String originalId = song.videoId;
            song = PlayerService.swappedSong(song, audio);
            rememberDownloadAlias(ctx, originalId,
                    song.videoId);
            if (isDownloaded(ctx, song.videoId)) {
                return remember(ctx, song);
            }
            if (downloadBlockedReason(ctx, gen) != null) {
                return false;
            }
        }
        InnerTube.authCookie = Auth.cookie(ctx);
        List<InnerTube.Stream> cands = InnerTube
                .resolveStreamCandidates(song.videoId, true, false);
        if (cands == null || cands.isEmpty()) {
            cands = InnerTube.resolveStreamCandidates(
                    song.videoId, false, false);
        }
        if (cands == null) cands = Collections.emptyList();
        boolean ok = tryCandidates(ctx, song, gen, cands);
        if (ok) return true;
        // Mega: kandidat auth gagal fetch -> coba anonim,
        // bukan langsung menyerah.
        if (downloadBlockedReason(ctx, gen) != null) return false;
        String savedCookie = InnerTube.authCookie;
        try {
            InnerTube.authCookie = null;
            List<InnerTube.Stream> anon = InnerTube
                    .resolveStreamCandidates(song.videoId, false, false);
            if (anon != null && !anon.isEmpty()) {
                return tryCandidates(ctx, song, gen, anon);
            }
            return false;
        } finally {
            InnerTube.authCookie = savedCookie;
        }
    }
    private static boolean tryCandidates(Context ctx,
            InnerTube.Song song, int gen,
            List<InnerTube.Stream> candsIn) {
        List<InnerTube.Stream> cands = candsIn;
        // Kualitas unduhan (terpisah dari streaming):
        // urutan kandidat digeser sesuai pilihan, semua
        // kandidat tetap dicoba sebagai cadangan supaya
        // unduhan tidak gagal hanya karena kualitas.
        cands = orderForDownloadQuality(ctx, cands);
        // H38: Rendah/Sedang tidak diam-diam memakai HLS
        // penuh bila kandidat kualitas itu ada.
        String dlQ = SettingsActivity.downloadQuality(ctx);
        if ("low".equals(dlQ) || "medium".equals(dlQ)) {
            List<InnerTube.Stream> filtered = new ArrayList<>();
            for (InnerTube.Stream st : cands) {
                if (st != null && !st.isHls
                        && downloadRank(dlQ, st) <= 1) filtered.add(st);
            }
            if (!filtered.isEmpty()) cands = filtered;
        }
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
                        // Metadata gagal = tidak mengaku sukses.
                        return remember(ctx, song);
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
                if (caps == null) return false;
                if (caps.hasTransport(
                        NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    return true;
                }
                // F59: hotspot/metered/captive bukan Wi-Fi
                // bebas untuk "Unduh hanya lewat Wi-Fi".
                return caps.hasTransport(
                                NetworkCapabilities.TRANSPORT_WIFI)
                        && caps.hasCapability(NetworkCapabilities
                                .NET_CAPABILITY_NOT_METERED)
                        && !caps.hasCapability(NetworkCapabilities
                                .NET_CAPABILITY_CAPTIVE_PORTAL);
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
            if (f == null || !f.isFile() || f.length() <= 8192) {
                return false;
            }
            try (java.io.FileInputStream in =
                    new java.io.FileInputStream(f)) {
                int first = in.read();
                if (first == '<' || first == '#') return false;
            } catch (Throwable ignored) {}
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
                if (durationSec > 0 && durationSec <= 20
                        && durMs < Math.max(1000,
                                (durationSec - 3) * 1000L)) {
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
        // G28: cookie sesi hanya ke host Google https.
        if (st.authenticatedMusic && cookie != null
                && !cookie.isEmpty() && isGoogleHost(url)) {
            c.setRequestProperty("Cookie", cookie);
        }
        ACTIVE_CONNS.add(c);
        return c;
    }
    private static boolean isGoogleHost(String url) {
        try {
            URL u = new URL(url);
            if (!"https".equals(u.getProtocol())) return false;
            String h = u.getHost().toLowerCase(java.util.Locale.US);
            return h.endsWith(".googlevideo.com")
                    || h.endsWith(".youtube.com")
                    || h.endsWith(".google.com")
                    || h.equals("googlevideo.com")
                    || h.equals("youtube.com");
        } catch (Throwable t) { return false; }
    }

    private static byte[] fetch(String url, InnerTube.Stream st,
                                String range) throws Exception {
        long cap = range != null ? 1024L * 1024 : 32L * 1024 * 1024;
        long rangeStart = -1, rangeEnd = -1;
        if (range != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("bytes=(\\d+)-(\\d+)").matcher(range);
            if (m.find()) {
                rangeStart = Long.parseLong(m.group(1));
                rangeEnd = Long.parseLong(m.group(2));
                cap = rangeEnd - rangeStart + 1;
            }
        }
        HttpURLConnection c = open(url, st);
        if (range != null) c.setRequestProperty("Range", range);
        try {
            int code = c.getResponseCode();
            if (code != 200 && code != 206) return null;
            if (range != null && code == 206) {
                String cr = c.getHeaderField("Content-Range");
                if (cr == null || !cr.contains(
                        "bytes " + rangeStart + "-")) return null;
            }
            long deadline = System.currentTimeMillis() + 60000;
            try (InputStream in = c.getInputStream();
                 ByteArrayOutputStream out =
                         new ByteArrayOutputStream()) {
                byte[] buf = new byte[65536];
                int n; long total = 0;
                while ((n = in.read(buf)) > 0) {
                    if (System.currentTimeMillis() > deadline)
                        return null;
                    total += n;
                    if (range != null && code == 200) {
                        // Server abaikan Range (F55): hanya
                        // jendela yang diminta yang disimpan,
                        // bukan body utuh ditempel berulang.
                        long pos = total - n;
                        long from = Math.max(pos, rangeStart);
                        long to = Math.min(total - 1, rangeEnd);
                        if (to >= from) {
                            out.write(buf, (int) (from - pos),
                                    (int) (to - from + 1));
                        }
                        if (total > rangeEnd) break;
                    } else {
                        if (total > cap) return null;
                        out.write(buf, 0, n);
                    }
                }
                return out.toByteArray();
            }
        } finally {
            ACTIVE_CONNS.remove(c);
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
                if (part.length > end - got + 1) return false;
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
            try { out.getFD().sync(); } catch (Throwable ignored) {}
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
            if (segments.size() > 2000) return false;
            long hlsTotal = 0;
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
                    hlsTotal += data.length - skip;
                    if (hlsTotal > 500L * 1024 * 1024) return false;
                    out.write(data, skip, data.length - skip);
                }
                out.flush();
                try { out.getFD().sync(); } catch (Throwable ignored) {}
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
            boolean pendingVariant = false;
            if (text.contains("#EXT-X-KEY")
                    && !text.contains("METHOD=NONE")) {
                return Collections.emptyList(); // terenkripsi
            }
            for (String raw : text.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("#EXT-X-STREAM-INF")) {
                    pendingVariant = true;
                    pendingBandwidth = 0;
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
                if (line.startsWith("#EXT-X-MAP")) {
                    int u0 = line.indexOf("URI=\"");
                    if (u0 >= 0) {
                        int u1 = line.indexOf('"', u0 + 5);
                        if (u1 > u0) {
                            String uri = line.substring(u0 + 5, u1);
                            segments.add(uri.startsWith("http") ? uri
                                    : new URL(new URL(url), uri)
                                            .toString());
                        }
                    }
                    continue;
                }
                if (line.startsWith("#")) continue;
                String abs = line.startsWith("http")
                        ? line
                        : new URL(new URL(url), line).toString();
                if (pendingVariant) {
                    if (pendingBandwidth > bestBandwidth) {
                        bestBandwidth = pendingBandwidth;
                        bestVariant = abs;
                    }
                    pendingVariant = false;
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
