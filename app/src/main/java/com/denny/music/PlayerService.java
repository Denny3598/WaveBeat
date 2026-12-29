package com.denny.music;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaDataSource;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Foreground playback service: MediaPlayer + MediaSession + media notification.
 * Owns the queue so next/prev/autoplay keep working with the screen locked
 * or the UI closed. MainActivity talks to it through static state + intents.
 */
public class PlayerService extends Service {

    public static final String ACTION_PLAY_QUEUE = "com.denny.music.PLAY_QUEUE";
    public static final String ACTION_TOGGLE = "com.denny.music.TOGGLE";
    public static final String ACTION_NEXT = "com.denny.music.NEXT";
    public static final String ACTION_PREV = "com.denny.music.PREV";
    public static final String ACTION_STOP = "com.denny.music.STOP";
    public static final String ACTION_SEEK = "com.denny.music.SEEK";
    public static final String ACTION_SET_MODES = "com.denny.music.SET_MODES";
    public static final String ACTION_APPEND = "com.denny.music.APPEND";
    public static final String ACTION_JUMP = "com.denny.music.JUMP";
    public static final String ACTION_PLAY_NEXT = "com.denny.music.PLAY_NEXT";
    // v1.7.5 (Denny): timer tidur di popup pemutar.
    public static final String ACTION_SLEEP_TIMER = "com.denny.music.SLEEP_TIMER";
    /** Epoch ms timer tidur berakhir; 0 = mati. */
    public static volatile long sleepTimerEndMs = 0;

    private static final String CHANNEL_ID = "pemutaran";
    private static final int NOTIF_ID = 1001;

    // Shared state read by MainActivity's JS bridge.
    public static volatile PlayerService instance;
    public static final List<InnerTube.Song> queue = new ArrayList<>();
    public static volatile int index = -1;
    public static volatile boolean playing = false;
    public static volatile boolean buffering = false;
    public static volatile boolean shuffle = false;
    public static volatile int repeat = 0; // 0 off, 1 all, 2 one
    public static volatile boolean autoplay = true;
    public static volatile String lastError = "";
    public static volatile int queueVersion = 0;

    public interface Listener { void onEvent(String type); }
    public static volatile Listener listener;

    private MediaPlayer player;
    private ChunkedDataSource currentDataSource;
    private MediaSession session;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean resumeOnFocusGain = false;
    // v1.0.8: separate executors so a song resolve never queues behind
    // artwork/radio work (the old single thread serialized everything,
    // adding to Denny's long spinner). resolveIo = playback-critical
    // resolves + alternate search; preloadIo = next-song pre-resolution;
    // io = artwork + radio (non-critical).
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final ExecutorService resolveIo = Executors.newFixedThreadPool(6);
    private final ExecutorService preloadIo = Executors.newSingleThreadExecutor();
    // v1.2.5: HLS segment downloads (current song + next prefetch).
    private final ExecutorService hlsIo = Executors.newCachedThreadPool(r -> {
        Thread th = new Thread(r, "hls-download");
        th.setDaemon(true);
        return th;
    });
    private final Map<String, Object> hlsLocks = new HashMap<>();
    private Runnable hlsWatchdog;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Stream URL cache, key "videoId|a" ONLY when the pool really
    // contains an authenticated MUSIC URL, else "videoId|u"
    // (signed-out-only pool, even if the resolve ran signed-in).
    // v1.1.1: before, a signed-in resolve whose MUSIC clients were
    // discarded/refused stored a signed-out-only pool under "|a",
    // so later plays trusted it as authenticated and walled again
    // mid-song without ever re-racing MUSIC. Access-order LRU,
    // guarded by cacheLock.
    private final Map<String, List<InnerTube.Stream>> streamCache =
            new LinkedHashMap<>(64, 0.75f, true);
    private final Object cacheLock = new Object();
    private final Map<String, ResolveTask> resolveInFlight = new HashMap<>();
    private static final int STREAM_CACHE_MAX = 64;
    private static final long STREAM_CACHE_MARGIN_MS = 5 * 60 * 1000L;
    private List<InnerTube.Stream> currentCandidates = new ArrayList<>();
    private int candidateIdx = 0;
    // True while the current candidates were resolved WITH the sign-in
    // cookie; on total failure we retry once signed-out (see InnerTube).
    private boolean candidatesUsedAuth = false;
    private boolean triedUnauthForCurrent = false;
    // True once we already retried with a fresh signed-in resolve after
    // signed-out cached candidates failed at playback (see resolveAndPlay).
    private boolean triedAuthFreshForCurrent = false;
    // v1.0.10: bounded fresh-URL retries when playback dies or
    // "completes" far from the real duration (googlevideo cutting
    // signed-out URLs off part-way: Denny heard every song play
    // about half, then skip to the next as if finished).
    private int midPlayRefreshes = 0;
    // v1.3.8: early-completion resume retries (local ADTS file
    // "finishing" after a few seconds, Denny: bunyi cuma
    // sebentar lalu ganti lagu, no player error).
    private int completionRetries = 0;
    private int lastCompletionRetryPosMs = -1;
    private InnerTube.Stream currentStream = null;
    private boolean waitingSeekStart = false;
    private boolean posTickerRunning = false;
    // v1.1.1: HLS manifest tried once as last resort per song.
    private boolean triedHlsForCurrent = false;
    private boolean triedHlsRefresh = false;
    private boolean triedCacheRedownload = false;
    private File currentLocalFile = null;
    // Prepare/stall watchdogs: a candidate whose MediaPlayer prepare (or
    // mid-play buffering) hangs must not spin forever at 0:00.
    private Runnable watchdog;
    private int startToken = 0;
    private boolean stallWatching = false;
    private static final long PREPARE_WATCHDOG_MS = 6000;
    private static final long PREPARE_WATCHDOG_NEXT_MS = 3500;
    private static final long STALL_WATCHDOG_MS = 12000;
    private int stallRearms = 0;
    private int stallStartPosMs = 0;
    // Resolve-phase watchdog: previously nothing bounded the time
    // spent resolving (pool starvation / dedupe join / slow waves),
    // so the spinner could run forever. Generation token makes a
    // superseded resolve's late result a no-op.
    private int loadGeneration = 0;
    // v1.1.0: every resolveAndPlay gets its own sequence number.
    // Before, only loadAndPlay bumped the generation, so a guard
    // resume / error retry resolve could race an earlier resolve
    // for the same song and the late result restarted playback
    // (song jumping back / loading again in Denny's video).
    private int resolveSeq = 0;
    // Last position seen while prepared (UI polls positionMs()).
    // After a truncated-stream completion MediaPlayer often
    // reports position == duration, which defeated the v1.0.10
    // guard and skipped to the next song instead of resuming.
    private volatile int lastKnownPosMs = 0;
    private Runnable resolveWatchdog;
    private static final long RESOLVE_WATCHDOG_MS = 14000;
    /** User intent while loading: tap pause during spinner must stick. */
    private boolean wantPlay = true;
    private long prepareStartedAt = 0;
    private int lastBufferPercent = -1;

    /** One in-flight stream resolution other callers can join. */
    private static class ResolveTask {
        final CountDownLatch done = new CountDownLatch(1);
        volatile List<InnerTube.Stream> result;
    }

    /** Candidates plus which cache flavour they came from. */
    private static class Resolved {
        final List<InnerTube.Stream> candidates;
        final boolean fromAuth;
        Resolved(List<InnerTube.Stream> c, boolean a) {
            candidates = c; fromAuth = a;
        }
    }
    private final Set<String> alternateTriedFor = new HashSet<>();
    private String alternateChainKey = "";
    private int alternateChain = 0;
    private final ArrayDeque<Integer> history = new ArrayDeque<>();
    private final Random random = new Random();
    private int pendingSeekMs = 0;
    private boolean prepared = false;
    // Subset B: crossfade volume sekuensial (fade-out ujung
    // lagu -> fade-in lagu berikut) pada MediaPlayer yang
    // sama; jalur stream/route terkunci tidak disentuh.
    // fadeInPending hanya untuk pindah lagu, bukan retry/
    // resume lagu yang sama (volume dipulihkan penuh di sana).
    private Runnable fadeRunnable;
    private Runnable crossfadeTicker;
    private float currentVolume = 1f;
    private boolean fadeInPending = false;
    private int fadeInMs = 0;
    private boolean manualFadePending = false;
    private int manualFadeTarget = -1;
    private boolean fadingOut = false;
    private String currentVideoId = "";
    private Bitmap artwork;
    private String artworkFor = "";
    private boolean radioFetchInFlight = false;
    private BroadcastReceiver noisyReceiver;
    // v1.20 domain D: generasi antrean (radio lama tidak
    // menempel antrean baru), sesi putar statistik, keadaan
    // berhenti (callback telat tidak memunculkan notifikasi),
    // tunggu radio di ujung antrean, duck fokus audio.
    private volatile int queueGeneration = 0;
    private long playSessionSeq = 0;
    private boolean preservePlaySession = false;
    private volatile boolean stopped = false;
    private boolean waitingForRadio = false;
    private int waitingRadioGeneration = -1;
    private float duckFactor = 1f;
    private boolean sleepTimerUserCancelled = false;
    private volatile int cacheDownloadGeneration = 0;
    private final Set<HttpURLConnection> activeCacheConns =
            java.util.Collections.synchronizedSet(
                    new HashSet<HttpURLConnection>());
    private int posSaveTicks = 0;

    public static int positionMs() {
        PlayerService s = instance;
        if (s != null && s.player != null && s.prepared) {
            try {
                int pos = s.player.getCurrentPosition();
                if (pos > 0) s.lastKnownPosMs = pos;
                return pos;
            } catch (Exception ignored) {}
        }
        return 0;
    }

    /** Expected duration from song metadata. v1.3.8: for a
     *  local ADTS (.aac) file MediaPlayer's own duration is an
     *  estimate that can read far short of the real song, which
     *  made the seekbar wrong and let an early completion look
     *  like a finished song. Metadata wins there, and whenever
     *  the player duration disagrees wildly with it. */
    public static int expectedDurationMs() {
        synchronized (queue) {
            if (index >= 0 && index < queue.size())
                return Math.max(0, queue.get(index).durationSec * 1000);
        }
        return 0;
    }

    public static int durationMs() {
        int expected = expectedDurationMs();
        PlayerService s = instance;
        if (s != null && s.player != null && s.prepared) {
            try {
                int playerDur = Math.max(0, s.player.getDuration());
                boolean localAdts = s.currentLocalFile != null
                        && s.currentLocalFile.getName().endsWith(".aac");
                if (expected > 0 && (localAdts || playerDur <= 0
                        || playerDur < expected / 2
                        || Math.abs(playerDur - expected) > 30000)) {
                    return expected;
                }
                if (playerDur > 0) return playerDur;
            } catch (Exception ignored) {}
        }
        return expected;
    }

    public static InnerTube.Song currentSong() {
        synchronized (queue) {
            if (index >= 0 && index < queue.size()) return queue.get(index);
        }
        return null;
    }

    public static boolean isPlaying() {
        PlayerService s = instance;
        return s != null && s.playing;
    }

    public static boolean isBuffering() {
        PlayerService s = instance;
        return s != null && s.buffering;
    }

    private static void emit(String type) {
        Listener l = listener;
        if (l != null) l.onEvent(type);
    }

    // ---- native-player helpers (v1.0.8 stage 1) --------------------------------
    // The native player UI mutates the shared static queue/modes through
    // these instead of intents. Existing intent actions keep working and
    // delegate here where they overlap (SET_MODES, JUMP).

    /**
     * Call after mutating {@link #queue} directly (add/remove/reorder;
     * keep {@link #index} valid and pointing at the current song, or
     * use {@link #moveQueueItem} which does that for reorders).
     * Bumps queueVersion (do NOT also increment it yourself), emits
     * "queue", refreshes the notification/session, and pre-resolves the
     * (possibly new) next song. Safe from any thread.
     */
    public static void notifyQueueChanged() {
        synchronized (queue) { queueVersion++; }
        emit("queue");
        PlayerService s = instance;
        if (s != null) {
            s.main.post(() -> {
                s.sanitizeHistory();
                s.savePlayerState(false);
                s.updateSessionAndNotification();
                s.preloadNext();
            });
        }
    }

    /** History Previous hanya berisi indeks valid, bukan
     *  lagu sekarang, tanpa duplikat berurutan, maks 100.
     *  Mutasi antrean dari UI yang tidak lewat helper di
     *  sini tetap tidak membuat Previous melompat liar. */
    private void sanitizeHistory() {
        synchronized (queue) {
            List<Integer> keep = new ArrayList<>();
            for (Integer h : history) {
                if (h == null || h < 0 || h >= queue.size()) {
                    continue;
                }
                if (h == index) continue;
                if (!keep.isEmpty()
                        && keep.get(keep.size() - 1).equals(h)) {
                    continue;
                }
                keep.add(h);
                if (keep.size() >= 100) break;
            }
            history.clear();
            for (Integer h : keep) history.addLast(h);
        }
    }

    private void pushHistory(int idx) {
        if (idx < 0) return;
        synchronized (queue) {
            if (!history.isEmpty() && history.peek() == idx) {
                return;
            }
            history.push(idx);
            while (history.size() > 100) history.pollLast();
        }
    }

    /**
     * Hapus satu item antrean dengan remap index+history
     * (Audit15). UI antrean WAJIB memakai ini / moveQueueItem,
     * bukan queue.remove langsung. Menghapus lagu sekarang
     * tidak menghentikan bunyi; index menunjuk lagu berikut
     * (atau terakhir) untuk next/prev berikutnya.
     */
    public static boolean removeQueueItem(int at) {
        synchronized (queue) {
            if (at < 0 || at >= queue.size()) return false;
            queue.remove(at);
            if (queue.isEmpty()) {
                index = -1;
            } else if (at < index) {
                index--;
            } else if (at == index && index >= queue.size()) {
                index = queue.size() - 1;
            }
            PlayerService s = instance;
            if (s != null) {
                List<Integer> remapped = new ArrayList<>();
                for (Integer h : s.history) {
                    if (h == at) continue;
                    remapped.add(h > at ? h - 1 : h);
                }
                s.history.clear();
                for (Integer h : remapped) s.history.addLast(h);
            }
        }
        notifyQueueChanged();
        return true;
    }

    /** Potong antrean sesudah lagu sekarang (mulai radio),
     *  history sesudahnya dibuang, bukan menunjuk lagu lain. */
    public static void truncateQueueAfterCurrent() {
        synchronized (queue) {
            int keep = Math.min(index + 1, queue.size());
            if (index < 0) keep = 0;
            while (queue.size() > keep) {
                queue.remove(queue.size() - 1);
            }
            PlayerService s = instance;
            if (s != null) {
                final int keepFinal = keep;
                s.history.removeIf(h -> h >= keepFinal);
            }
        }
        notifyQueueChanged();
    }

    /**
     * Move a queue item, keeping {@link #index} (and prev-history)
     * pointing at the same songs. Playback is not restarted; the
     * current song object is unchanged. Returns false if out of range.
     */
    public static boolean moveQueueItem(int from, int to) {
        synchronized (queue) {
            if (from < 0 || from >= queue.size()
                    || to < 0 || to >= queue.size()) return false;
            if (from == to) return true;
            InnerTube.Song moved = queue.remove(from);
            queue.add(to, moved);
            index = adjustIndexAfterMove(index, from, to);
            PlayerService s = instance;
            if (s != null && !s.history.isEmpty()) {
                List<Integer> remapped = new ArrayList<>();
                for (Integer h : s.history) {
                    remapped.add(adjustIndexAfterMove(h, from, to));
                }
                s.history.clear();
                // ArrayDeque head is the most recent; addLast in the
                // original iteration order preserves that.
                for (Integer h : remapped) s.history.addLast(h);
            }
        }
        notifyQueueChanged();
        return true;
    }

    /** Pure index remap for a queue move (unit-testable). */
    static int adjustIndexAfterMove(int idx, int from, int to) {
        if (idx < 0) return idx;
        if (idx == from) return to;
        if (from < idx && idx <= to) return idx - 1;
        if (to <= idx && idx < from) return idx + 1;
        return idx;
    }

    /**
     * Apply shuffle/repeat/autoplay from the native UI: sets the shared
     * statics, emits "modes", and tops up radio + next-song preload when
     * autoplay is on. Repeat is clamped to 0..2. Any thread.
     */
    public static void setModes(boolean shuffleMode, int repeatMode,
                                boolean autoplayMode) {
        shuffle = shuffleMode;
        repeat = Math.max(0, Math.min(2, repeatMode));
        autoplay = autoplayMode;
        // Audit17: toggle Autoplay di pemutar persisten,
        // sama seperti toggle di Pengaturan.
        PlayerService svc = instance;
        if (svc != null) {
            try {
                svc.getSharedPreferences(SettingsActivity.PREFS,
                        Context.MODE_PRIVATE).edit()
                        .putBoolean("autoplay", autoplayMode)
                        .apply();
            } catch (Throwable ignored) {}
            svc.savePlayerState(false);
        }
        if (!autoplayMode) {
            // Radio yang sedang ditunggu di ujung antrean
            // tidak boleh menghidupkan putar lagi.
            if (svc != null) svc.waitingForRadio = false;
        }
        emit("modes");
        PlayerService s = instance;
        if (s != null) {
            s.main.post(() -> {
                s.maybeExtendRadio();
                s.preloadNext();
            });
        }
    }

    /**
     * Jump to a queue position and play it (native queue tap). Pushes
     * the current index onto prev-history like ACTION_JUMP. Returns
     * false when the service is not running or index is out of range;
     * the actual load is posted to the main thread.
     */
    public static boolean jumpTo(final int target) {
        PlayerService s = instance;
        if (s == null) return false;
        synchronized (queue) {
            if (target < 0 || target >= queue.size()) return false;
        }
        s.main.post(() -> s.jumpToInternal(target));
        return true;
    }

    private void jumpToInternal(int target) {
        if (finishManualFadeIfPending()) return;
        synchronized (queue) {
            if (target < 0 || target >= queue.size()) return;
            if (index >= 0 && index != target) pushHistory(index);
        }
        transitionTo(target, true);
    }

    /**
     * Any usable sign-in session: cookie session or device-code
     * bearer. v1.1.1: bearer-only login previously resolved as
     * signed-out, so MUSIC clients never got auth at all.
     */
    private boolean hasAuthSession() {
        try { return Auth.isLoggedIn(this); }
        catch (Throwable t) {
            return InnerTube.authCookie != null
                    && !InnerTube.authCookie.isEmpty();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        stopped = false;
        try {
            autoplay = getSharedPreferences(
                    SettingsActivity.PREFS, Context.MODE_PRIVATE)
                    .getBoolean("autoplay", true);
        } catch (Throwable ignored) {}
        InnerTube.authCookie = Auth.cookie(this);
        // v1.1.1: MUSIC URLs that arrive after the resolve race has
        // closed are injected into the live pool/cache (InnerTube
        // raceWave) instead of being discarded.
        InnerTube.lateMusicListener = this::injectLateMusic;
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        createChannel();
        session = new MediaSession(this, "MusicDenny");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { play(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(true); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onSeekTo(long pos) { seekTo((int) pos); }
            @Override public void onStop() { stopAndClear(); }
        });
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setActive(true);

        noisyReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { pause(); }
        };
        registerReceiver(noisyReceiver,
                new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        // Audit26: pulihkan antrean/posisi sesudah proses
        // mati (keadaan jeda, tidak bunyi sendiri). Tanpa
        // keadaan tersimpan, onStartCommand menghentikan
        // service kosong alih-alih zombie "Music".
        if (queue.isEmpty()) restorePlayerState();
    }

    private void savePlayerState(boolean commit) {
        try {
            JSONObject o = new JSONObject();
            JSONArray a = new JSONArray();
            synchronized (queue) {
                for (InnerTube.Song song : queue) {
                    a.put(song.toJson());
                }
                o.put("index", index);
            }
            if (a.length() == 0) {
                NativeData.savePlayerState(this, null, commit);
                return;
            }
            o.put("queue", a);
            o.put("positionMs", Math.max(0, lastKnownPosMs));
            o.put("shuffle", shuffle);
            o.put("repeat", repeat);
            o.put("autoplay", autoplay);
            o.put("sleepTimerEndMs", sleepTimerEndMs);
            o.put("sleepTimerUserCancelled",
                    sleepTimerUserCancelled);
            NativeData.savePlayerState(this, o.toString(), commit);
        } catch (Throwable ignored) {}
    }

    private void restorePlayerState() {
        try {
            String raw = NativeData.loadPlayerState(this);
            if (raw == null || raw.isEmpty()) return;
            JSONObject o = new JSONObject(raw);
            JSONArray a = o.optJSONArray("queue");
            if (a == null || a.length() == 0) return;
            synchronized (queue) {
                queue.clear();
                for (int i = 0; i < a.length(); i++) {
                    InnerTube.Song song = InnerTube.Song.fromJson(
                            a.optJSONObject(i));
                    if (!song.videoId.isEmpty()) queue.add(song);
                }
                if (queue.isEmpty()) {
                    index = -1;
                    return;
                }
                index = Math.max(0, Math.min(
                        o.optInt("index", 0), queue.size() - 1));
                queueVersion++;
            }
            pendingSeekMs = Math.max(0, o.optInt("positionMs", 0));
            lastKnownPosMs = pendingSeekMs;
            shuffle = o.optBoolean("shuffle", shuffle);
            repeat = Math.max(0, Math.min(2,
                    o.optInt("repeat", repeat)));
            autoplay = o.optBoolean("autoplay", autoplay);
            currentVideoId = currentSong() == null ? ""
                    : currentSong().videoId;
            playing = false;
            buffering = false;
            wantPlay = false;
            sleepTimerUserCancelled = o.optBoolean(
                    "sleepTimerUserCancelled", false);
            long sleepEnd = o.optLong("sleepTimerEndMs", 0);
            long remain = sleepEnd - System.currentTimeMillis();
            if (remain > 0) {
                setSleepTimerMs(remain);
            }
            emit("queue");
            emit("state");
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Audit26: restart sticky sesudah proses mati tanpa
        // antrean (tidak ada yang dipulihkan) = berhenti,
        // bukan foreground zombie "Music" selamanya.
        String action = intent == null ? null : intent.getAction();
        if (action == null && currentSong() == null) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        // Must go foreground promptly after startForegroundService().
        startForegroundCompat(buildNotification());
        if (action != null
                && !ACTION_PLAY_QUEUE.equals(action)
                && !ACTION_APPEND.equals(action)
                && !ACTION_PLAY_NEXT.equals(action)
                && !ACTION_SET_MODES.equals(action)
                && !ACTION_SLEEP_TIMER.equals(action)
                && currentSong() == null) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case ACTION_PLAY_QUEUE: {
                    stopped = false;
                    waitingForRadio = false;
                    String q = intent.getStringExtra("queue");
                    int idx = intent.getIntExtra("index", 0);
                    int pos = intent.getIntExtra("positionMs", 0);
                    // Audit16: pemanggil boleh mengirim
                    // videoId+occurrence lagu yang diketuk;
                    // indeks dihitung dari antrean hasil
                    // filter, duplikat tidak menggesernya.
                    int effective = setQueueFromJson(q, idx,
                            intent.getStringExtra("videoId"),
                            intent.getIntExtra("occurrence", -1));
                    pendingSeekMs = pos;
                    // Timer tidur bawaan (Pengaturan >
                    // Pemutaran): dipasang saat mulai putar
                    // bila belum ada timer manual berjalan
                    // dan pengguna belum membatalkannya di
                    // sesi ini (P19).
                    int sleepDefault = SettingsActivity
                            .sleepDefaultMinutes(this);
                    if (sleepDefault > 0 && sleepTimerEndMs == 0
                            && !sleepTimerUserCancelled) {
                        setSleepTimer(sleepDefault);
                    }
                    if (effective >= 0) loadAndPlay(effective);
                    else {
                        playing = false;
                        buffering = false;
                        updateSessionAndNotification();
                    }
                    // Pre-resolve the next song too, but delayed so it
                    // never competes with the current song's resolve +
                    // prepare; if the current song starts first, its
                    // onPrepared preload makes this a no-op.
                    main.postDelayed(this::preloadNext, 2000);
                    break;
                }
                case ACTION_TOGGLE: toggle(); break;
                case ACTION_NEXT: next(true); break;
                case ACTION_PREV: prev(); break;
                case ACTION_STOP: stopAndClear(); break;
                case ACTION_SEEK: seekTo(intent.getIntExtra("positionMs", 0)); break;
                case ACTION_SET_MODES:
                    setModes(intent.getBooleanExtra("shuffle", shuffle),
                            intent.getIntExtra("repeat", repeat),
                            intent.getBooleanExtra("autoplay", autoplay));
                    break;
                case ACTION_APPEND: {
                    appendFromJson(intent.getStringExtra("queue"));
                    break;
                }
                case ACTION_PLAY_NEXT: {
                    insertNextFromJson(intent.getStringExtra("queue"));
                    break;
                }
                case ACTION_JUMP:
                    jumpToInternal(intent.getIntExtra("index", -1));
                    break;
                case ACTION_SLEEP_TIMER:
                    setSleepTimer(intent.getIntExtra("minutes", 0));
                    break;
            }
        }
        // Service yang hanya dibangunkan untuk mode/timer/
        // antrean kosong tidak tinggal sebagai foreground
        // zombie; keadaan tersimpan tetap untuk pemulihan.
        if (currentSong() == null) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    /**
     * Pasang antrean dari JSON. Indeks yang diminta adalah
     * indeks daftar ASAL pemanggil (belum difilter): entri
     * tanpa videoId dibuang dan indeks digeser mengikuti
     * lagu yang diketuk, bukan menunjuk lagu lain (Audit16).
     * Bila videoId+occurrence dikirim, kemunculan ke-n lagu
     * itu yang dipilih (duplikat aman). Return indeks
     * efektif, atau -1 bila antrean kosong.
     */
    private int setQueueFromJson(String json, int idx,
                                 String tappedVideoId,
                                 int occurrence) {
        int effective = -1;
        synchronized (queue) {
            queue.clear();
            int validBefore = 0;
            int pos = 0;
            int seenTapped = 0;
            try {
                JSONArray a = new JSONArray(json == null ? "[]" : json);
                for (int i = 0; i < a.length(); i++) {
                    InnerTube.Song song = InnerTube.Song.fromJson(
                            a.optJSONObject(i));
                    if (!song.videoId.isEmpty()) {
                        if (pos < idx) validBefore++;
                        if (tappedVideoId != null
                                && occurrence >= 0
                                && tappedVideoId.equals(song.videoId)) {
                            if (seenTapped == occurrence) {
                                effective = queue.size();
                            }
                            seenTapped++;
                        }
                        queue.add(song);
                    }
                    pos++;
                }
            } catch (Exception ignored) {}
            if (effective < 0) {
                effective = queue.isEmpty() ? -1
                        : Math.max(0, Math.min(validBefore,
                                queue.size() - 1));
            }
            index = effective;
            queueVersion++;
            queueGeneration++;
        }
        history.clear();
        waitingForRadio = false;
        emit("queue");
        savePlayerState(false);
        return effective;
    }

    private void appendFromJson(String json) {
        synchronized (queue) {
            Set<String> seen = new HashSet<>();
            for (InnerTube.Song s : queue) seen.add(s.videoId);
            try {
                JSONArray a = new JSONArray(json == null ? "[]" : json);
                for (int i = 0; i < a.length(); i++) {
                    InnerTube.Song s = InnerTube.Song.fromJson(a.optJSONObject(i));
                    if (!s.videoId.isEmpty() && seen.add(s.videoId)) queue.add(s);
                }
            } catch (Exception ignored) {}
            if (index < 0 && !queue.isEmpty()) index = 0;
            queueVersion++;
        }
        emit("queue");
        savePlayerState(false);
        updateSessionAndNotification();
        preloadNext();
    }

    /** "Putar berikutnya": insert right after the current song. */
    private void insertNextFromJson(String json) {
        synchronized (queue) {
            try {
                JSONArray a = new JSONArray(json == null ? "[]" : json);
                int at = Math.min(index + 1, queue.size());
                for (int i = 0; i < a.length(); i++) {
                    InnerTube.Song s = InnerTube.Song.fromJson(a.optJSONObject(i));
                    if (s.videoId.isEmpty()) continue;
                    if (index >= 0 && index < queue.size()
                            && queue.get(index).videoId.equals(s.videoId)) continue;
                    // Move, don't duplicate, if it is already queued later.
                    for (int j = queue.size() - 1; j > index; j--) {
                        if (queue.get(j).videoId.equals(s.videoId)) {
                            queue.remove(j);
                            // History sesudah j bergeser satu.
                            List<Integer> remapped =
                                    new ArrayList<>();
                            for (Integer h : history) {
                                if (h == j) continue;
                                remapped.add(h > j ? h - 1 : h);
                            }
                            history.clear();
                            for (Integer h : remapped) {
                                history.addLast(h);
                            }
                            if (at > j) at--;
                        }
                    }
                    queue.add(Math.min(at, queue.size()), s);
                    at++;
                }
                if (index < 0 && !queue.isEmpty()) index = 0;
                queueVersion++;
            } catch (Exception ignored) {}
        }
        emit("queue");
        savePlayerState(false);
        updateSessionAndNotification();
        preloadNext();
    }

    // ---- playback core ---------------------------------------------------------

    private void loadAndPlay(final int idx) {
        final InnerTube.Song song;
        synchronized (queue) {
            if (idx < 0 || idx >= queue.size()) { pause(); return; }
            index = idx;
            song = queue.get(idx);
        }
        // Subset B: ketuk lagu lain selagi lagu bunyi (antrean
        // baru/skip setelah gagal) ikut fade-in crossfade;
        // transisi next/prev/jump sudah mengatur fadeInPending
        // sendiri (termasuk batas manual) dan tidak ditimpa.
        if (!fadeInPending && playing && prepared
                && !song.videoId.equals(currentVideoId)) {
            fadeInMs = AudioFx.crossfadeMs(this);
            fadeInPending = fadeInMs > 0;
        }
        currentVideoId = song.videoId;
        stopped = false;
        waitingForRadio = false;
        // Sesi putar baru untuk statistik, kecuali pergantian
        // versi alternatif lagu yang sama (satu play).
        if (preservePlaySession) {
            preservePlaySession = false;
        } else {
            playSessionSeq++;
        }
        buffering = true;
        wantPlay = true;
        lastError = "";
        triedUnauthForCurrent = false;
        triedAuthFreshForCurrent = false;
        triedHlsForCurrent = false;
        triedHlsRefresh = false;
        triedCacheRedownload = false;
        midPlayRefreshes = 0;
        completionRetries = 0;
        lastCompletionRetryPosMs = -1;
        lastKnownPosMs = pendingSeekMs;
        final int gen = ++loadGeneration;
        armResolveWatchdog(song, gen);
        // Refresh the cookie copy every track: the WebView session can
        // rotate after login, and a stale cookie captured at service
        // start made every player client refuse (v1.0.6 album bug).
        InnerTube.authCookie = Auth.cookie(this);
        updateSessionAndNotification();
        emit("track");
        emit("state");
        // v1.7.5 (Denny): lagu terunduh diputar dari file
        // lokal langsung (offline), tanpa resolve jaringan.
        // Jalur resolve/HLS terkunci tidak diubah; file rusak
        // jatuh ke jalur lama lewat onError/onCompletion.
        java.io.File downloaded = Downloads.fileFor(this, song.videoId);
        if (downloaded != null
                && validCacheFile(downloaded,
                        downloaded.getName().endsWith(".aac"),
                        song.durationSec)) {
            InnerTube.Stream local = new InnerTube.Stream();
            local.url = "";
            local.mime = downloaded.getName().endsWith(".aac")
                    ? "audio/mp4" : "audio/mp4";
            local.isHls = true; // gagal file -> re-resolve segar
            local.clientLabel = "Unduhan offline";
            local.contentLength = downloaded.length();
            local.videoId = song.videoId;
            currentCandidates = new ArrayList<>();
            candidateIdx = 0;
            startPlayerInternal(song, local, downloaded);
        } else if (AudioFx.isOfflineMode(this)) {
            // Mode offline: lagu streaming yang tidak terunduh
            // tidak mulai (tanpa resolve jaringan). Antrean/
            // indeks tetap, jadi mematikan mode lalu ketuk
            // putar memulihkan lagu yang sama. Lagu unduhan di
            // atas tetap jalan seperti biasa.
            buffering = false;
            playing = false;
            wantPlay = false;
            lastError = "Mode offline aktif: lagu ini belum "
                    + "diunduh";
            releasePlayer();
            updateSessionAndNotification();
            emit("state");
            return;
        } else {
            resolveAndPlay(song, hasAuthSession(), false);
        }
        savePlayerState(false);
        maybeExtendRadio();
    }

    /** File ini unduhan offline pengguna? Tidak pernah
     *  dihapus jalur pemulihan/cache (P17). */
    private boolean isDownloadFile(File f) {
        if (f == null) return false;
        try {
            File dir = Downloads.dir(this);
            return f.getAbsolutePath().startsWith(
                    dir.getAbsolutePath() + File.separator);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Hemat data di seluler (P4): kandidat bitrate lebih
     * rendah hanya dimajukan bila kelas terbuktinya sama
     * persis dengan kandidat pertama (authenticatedMusic +
     * hasPot sama, sama-sama progressive) sehingga rute
     * terkunci Prince Ali tidak diganti kelasnya; kandidat
     * lain tetap urutan lama sebagai cadangan. Pertama HLS
     * (rute utuh terbukti) tidak pernah diturunkan. Di Wi-Fi
     * / hemat data mati urutan tidak berubah sama sekali.
     */
    private List<InnerTube.Stream> orderForDataSaver(
            List<InnerTube.Stream> cands) {
        if (cands == null || cands.size() < 2
                || !AudioFx.dataSaverOnMobile(this)) {
            return cands;
        }
        InnerTube.Stream first = cands.get(0);
        if (first == null || first.isHls) return cands;
        int bestIdx = -1;
        int bestRank = Integer.MAX_VALUE;
        for (int i = 1; i < cands.size(); i++) {
            InnerTube.Stream st = cands.get(i);
            if (st == null || st.isHls) continue;
            if (st.authenticatedMusic != first.authenticatedMusic
                    || st.hasPot != first.hasPot) continue;
            int rank;
            switch (st.itag) {
                case 139: case 249: rank = 0; break;
                case 250: rank = 1; break;
                default: continue;
            }
            if (rank < bestRank) {
                bestRank = rank;
                bestIdx = i;
            }
        }
        if (bestIdx < 0) return cands;
        List<InnerTube.Stream> out = new ArrayList<>(cands);
        out.add(0, out.remove(bestIdx));
        return out;
    }

    /**
     * Resolve candidates (with or without sign-in cookie) and play.
     * allowCrossAuthCache: a signed-in request may reuse signed-out
     * cached URLs (they play fine and are often the reliable ones);
     * a signed-out retry never reuses signed-in cached URLs, so the
     * v1.0.7 layered fallback (cookie -> no-login -> alternate) stays
     * a real retry. Main thread.
     */
    private void resolveAndPlay(final InnerTube.Song song, final boolean useAuth,
                                final boolean allowCrossAuthCache) {
        // P17: mode offline tidak pernah resolve jaringan,
        // dari jalur mana pun (retry/alternate/watchdog).
        if (AudioFx.isOfflineMode(this)
                && Downloads.fileFor(this, song.videoId) == null) {
            buffering = false;
            playing = false;
            wantPlay = false;
            lastError = "Mode offline aktif: lagu ini belum "
                    + "diunduh";
            updateSessionAndNotification();
            emit("state");
            return;
        }
        final int gen = loadGeneration;
        final int seq = ++resolveSeq;
        // Fast path: preloaded/cached candidates start immediately on
        // this thread, no executor hop before MediaPlayer prepare.
        Resolved cached = peekCache(song.videoId, useAuth, allowCrossAuthCache);
        if (cached != null) {
            onResolved(song, useAuth, cached);
            return;
        }
        resolveIo.execute(() -> {
            Resolved resolved = resolveCached(song.videoId, useAuth,
                    allowCrossAuthCache, false);
            main.post(() -> {
                if (gen != loadGeneration) return; // superseded song
                if (seq != resolveSeq) return;     // superseded retry
                if (!song.videoId.equals(currentVideoId)) return;
                onResolved(song, useAuth, resolved);
            });
        });
    }

    /**
     * Bound the resolve phase: if this song is still buffering and
     * not prepared after the budget, force the layered fallback
     * (signed-out retry, then alternate/skip) instead of spinning
     * forever. Late resolve results are dropped by generation.
     */
    private void armResolveWatchdog(final InnerTube.Song song, final int gen) {
        if (resolveWatchdog != null) main.removeCallbacks(resolveWatchdog);
        resolveWatchdog = () -> {
            if (gen != loadGeneration) return;
            if (!song.videoId.equals(currentVideoId)) return;
            if (prepared || !buffering) return;
            loadGeneration++; // drop any late resolve result
            if (!triedUnauthForCurrent && hasAuthSession()) {
                triedUnauthForCurrent = true;
                armResolveWatchdog(song, loadGeneration);
                resolveAndPlay(song, false, false);
            } else {
                tryAlternateOrSkip(song);
            }
        };
        main.postDelayed(resolveWatchdog, RESOLVE_WATCHDOG_MS);
    }

    private void cancelResolveWatchdog() {
        if (resolveWatchdog != null) {
            main.removeCallbacks(resolveWatchdog);
            resolveWatchdog = null;
        }
    }

    /** Main thread: candidates arrived (or not) for the current song. */
    private void onResolved(InnerTube.Song song, boolean useAuth,
                            Resolved resolved) {
        if (!song.videoId.equals(currentVideoId)) return;
        if (resolved == null || resolved.candidates.isEmpty()) {
            if (useAuth && !triedUnauthForCurrent) {
                triedUnauthForCurrent = true;
                resolveAndPlay(song, false, false);
            } else {
                tryAlternateOrSkip(song);
            }
            return;
        }
        candidatesUsedAuth = resolved.fromAuth;
        currentCandidates = orderForDataSaver(resolved.candidates);
        candidateIdx = 0;
        startPlayer(song, currentCandidates.get(0));
    }

    /** Cache keys to try, in order (pure, unit-testable). */
    static String[] cacheKeysToTry(String videoId, boolean useAuth,
                                   boolean allowCrossAuthCache) {
        if (useAuth && allowCrossAuthCache) {
            return new String[]{videoId + "|a", videoId + "|u"};
        }
        return new String[]{videoId + (useAuth ? "|a" : "|u")};
    }

    /** Valid cached candidates or null; never blocks on network. */
    private Resolved peekCache(String videoId, boolean useAuth,
                               boolean allowCrossAuthCache) {
        synchronized (cacheLock) {
            for (String key : cacheKeysToTry(videoId, useAuth,
                    allowCrossAuthCache)) {
                List<InnerTube.Stream> hit = streamCache.get(key);
                if (hit == null || hit.isEmpty()) continue;
                if (hit.get(0).expiresAtMs
                        < System.currentTimeMillis() + STREAM_CACHE_MARGIN_MS) {
                    streamCache.remove(key);
                    continue;
                }
                boolean realAuth = InnerTube.hasAuthenticatedMusic(hit);
                if (key.endsWith("|a") && !realAuth) {
                    // Mislabelled signed-out-only pool (pre-v1.1.1
                    // entries / defensive): relabel as "|u" and keep
                    // looking, so a signed-in request re-races MUSIC
                    // instead of trusting it as authenticated.
                    streamCache.remove(key);
                    streamCache.put(videoId + "|u", hit);
                    if (allowCrossAuthCache) {
                        return new Resolved(hit, false);
                    }
                    continue;
                }
                return new Resolved(hit, realAuth);
            }
        }
        return null;
    }

    /**
     * Store candidates under the label they earned: "|a" only with
     * a real authenticated MUSIC URL present, else "|u" even when
     * the resolve ran signed-in. Returns the effective label.
     */
    private boolean putCache(String videoId, boolean fromAuth,
                             List<InnerTube.Stream> candidates) {
        boolean realAuth = fromAuth
                && InnerTube.hasAuthenticatedMusic(candidates);
        if (candidates == null || candidates.isEmpty()) return realAuth;
        synchronized (cacheLock) {
            streamCache.put(videoId + (realAuth ? "|a" : "|u"), candidates);
            while (streamCache.size() > STREAM_CACHE_MAX) {
                Iterator<String> it = streamCache.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove(); // eldest (access-order LRU)
            }
        }
        return realAuth;
    }

    /**
     * v1.1.1 late MUSIC injection: merge late authenticated MUSIC
     * URLs into the cache (now honestly "|a") and, when this song
     * is playing, at the front of its live chunk pool so the next
     * chunk already uses MUSIC instead of hitting the preview wall.
     * Returns true if the live pool accepted a URL (same itag and
     * length); a format mismatch upgrades the cache only.
     */
    private boolean injectLateMusic(String videoId,
                                    List<InnerTube.Stream> late) {
        if (late == null || late.isEmpty()) return false;
        List<InnerTube.Stream> merged = new ArrayList<>(late);
        synchronized (cacheLock) {
            List<InnerTube.Stream> existing =
                    streamCache.get(videoId + "|a");
            if (existing == null) {
                existing = streamCache.get(videoId + "|u");
            }
            if (existing != null) {
                for (InnerTube.Stream st : existing) {
                    boolean dup = false;
                    for (InnerTube.Stream m : merged) {
                        if (m.url != null && m.url.equals(st.url)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) merged.add(st);
                }
            }
        }
        if (merged.size() > InnerTube.MAX_CANDIDATES) {
            merged = new ArrayList<>(
                    merged.subList(0, InnerTube.MAX_CANDIDATES));
        }
        putCache(videoId, true, merged);
        boolean injectedLive = false;
        ChunkedDataSource ds = currentDataSource;
        if (ds != null && videoId.equals(currentVideoId)) {
            for (InnerTube.Stream st : late) {
                if (ds.injectLate(st)) injectedLive = true;
            }
        }
        if (videoId.equals(currentVideoId)) {
            final List<InnerTube.Stream> mergedFinal = merged;
            main.post(() -> {
                if (videoId.equals(currentVideoId)) {
                    currentCandidates = mergedFinal;
                    candidatesUsedAuth = true;
                }
            });
        }
        return injectedLive;
    }

    private void invalidateCache(String videoId, boolean fromAuth) {
        synchronized (cacheLock) {
            streamCache.remove(videoId + (fromAuth ? "|a" : "|u"));
        }
    }

    /**
     * Blocking resolve with cache + in-flight dedupe: if a preload (or
     * an earlier tap) is already resolving this song the same way, join
     * it instead of firing a second set of player calls. Call off-main.
     */
    private Resolved resolveCached(String videoId, boolean useAuth,
                                   boolean allowCrossAuthCache, boolean quick) {
        if (AudioFx.isOfflineMode(this)) {
            return new Resolved(new ArrayList<>(), false);
        }
        Resolved cached = peekCache(videoId, useAuth, allowCrossAuthCache);
        if (cached != null) return cached;
        String key = videoId + (useAuth ? "|a" : "|u");
        ResolveTask task;
        boolean owner;
        synchronized (cacheLock) {
            task = resolveInFlight.get(key);
            if (task == null) {
                task = new ResolveTask();
                resolveInFlight.put(key, task);
                owner = true;
            } else {
                owner = false;
            }
        }
        if (!owner) {
            try {
                task.done.await(7, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            List<InnerTube.Stream> joined = task.result;
            if (joined != null && !joined.isEmpty()) {
                return new Resolved(joined, useAuth
                        && InnerTube.hasAuthenticatedMusic(joined));
            }
            // Owner found nothing; report empty so the caller's layered
            // fallback (no-login, then alternate) decides what is next.
            return new Resolved(new ArrayList<>(), false);
        }
        List<InnerTube.Stream> candidates = new ArrayList<>();
        try {
            candidates = InnerTube.resolveStreamCandidates(videoId, useAuth, quick);
            if (candidates == null) candidates = new ArrayList<>();
            boolean realAuth = putCache(videoId, useAuth, candidates);
            return new Resolved(candidates, realAuth);
        } finally {
            synchronized (cacheLock) { resolveInFlight.remove(key); }
            task.result = candidates;
            task.done.countDown();
        }
    }

    /**
     * Pre-resolve the next queue song's stream in the background so
     * next/auto-advance starts from cache. Runs after the current song
     * starts (onPrepared), delayed after a queue is set, and whenever
     * the queue/modes change what "next" is. Never touches playback
     * state or the alternate-version logic; failures just leave the
     * cache empty for the normal layered path when the song plays.
     * Shuffle is skipped: the next song is random there.
     */
    private void preloadNext() {
        if (shuffle) return;
        // Mode offline: jangan resolve/unduh segmen lagu
        // berikutnya lewat jaringan.
        if (AudioFx.isOfflineMode(this)) return;
        // P4: hemat data di seluler = tanpa prefetch
        // jaringan (resolve + segmen lagu berikut); lagu
        // berikut tetap dimuat saat gilirannya tiba.
        if (AudioFx.dataSaverOnMobile(this)) return;
        final InnerTube.Song nextSong;
        synchronized (queue) {
            if (index < 0 || index + 1 >= queue.size()) return;
            nextSong = queue.get(index + 1);
        }
        if (nextSong == null || nextSong.videoId.isEmpty()
                || nextSong.videoId.equals(currentVideoId)) return;
        boolean useAuth = hasAuthSession();
        // v1.1.1 preload labelling: a signed-out-only "|u" pool is
        // NOT good enough when signed in — keep preloading so the
        // next song can start from a real MUSIC URL. Only an "|a"
        // pool (or any pool when signed out) skips the preload.
        Resolved peeked = peekCache(nextSong.videoId, useAuth, !useAuth);
        if (peeked != null) {
            // v1.2.5: candidates cached; still pre-download the
            // HLS segments so next starts instantly from file.
            if (!peeked.candidates.isEmpty()
                    && peeked.candidates.get(0).isHls) {
                final InnerTube.Stream hls = peeked.candidates.get(0);
                preloadIo.execute(() -> downloadHlsFile(
                        nextSong.videoId, hls, false, nextSong.durationSec));
            }
            return;
        }
        synchronized (cacheLock) {
            if (resolveInFlight.containsKey(
                    nextSong.videoId + (useAuth ? "|a" : "|u"))) return;
        }
        preloadIo.execute(() -> {
            // Queue may have moved on while this waited; only spend
            // network if it is still next (or already current, in which
            // case the foreground resolve joins this via dedupe).
            synchronized (queue) {
                boolean stillNext = index >= 0 && index + 1 < queue.size()
                        && queue.get(index + 1).videoId.equals(nextSong.videoId);
                if (!stillNext && !nextSong.videoId.equals(currentVideoId)) {
                    return;
                }
            }
            Resolved r = resolveCached(nextSong.videoId, useAuth, false, true);
            if (r != null && !r.candidates.isEmpty()
                    && r.candidates.get(0).isHls) {
                downloadHlsFile(nextSong.videoId,
                        r.candidates.get(0), false, nextSong.durationSec);
            }
            if ((r == null || r.candidates.isEmpty()) && useAuth) {
                // Signed-in resolve refused: pre-warm the signed-out
                // URLs too so the next song is still instant.
                resolveCached(nextSong.videoId, false, false, true);
            }
        });
    }

    /**
     * A stream candidate failed (prepare error, 403 mid-play, ...):
     * try the next client/format for the same song before giving up,
     * resuming at the current position when it had already started.
     */
    private void handleStreamError(InnerTube.Song song) {
        if (!song.videoId.equals(currentVideoId)) return;
        cancelWatchdog();
        if (prepared) {
            int pos = positionMs();
            if (pos <= 0) pos = lastKnownPosMs;
            if (pos > 0) pendingSeekMs = pos;
        }
        buffering = true;
        emit("state");
        candidateIdx++;
        // v1.1.0: when the song died MID-PLAY the chunk pool has
        // already tried every pooled URL for the failing chunk;
        // cycling the remaining candidates just replays the same
        // pool from the same position (long spinner, song jumping
        // around). Go straight to the fresh-URL refresh below.
        // Prepare failures try at most 3 candidates total.
        boolean midSong = pendingSeekMs > 8000;
        if (!midSong && candidateIdx < Math.min(3, currentCandidates.size())) {
            startPlayer(song, currentCandidates.get(candidateIdx));
        } else if (!triedHlsForCurrent && hlsCandidateIndex() >= 0) {
            // v1.1.1: HLS manifest as bounded last resort (once per
            // song, prepare watchdog still applies, seek position
            // kept) before fresh-URL refresh / alternate / skip.
            // Not preferred over adaptive audio; see InnerTube.
            triedHlsForCurrent = true;
            candidateIdx = hlsCandidateIndex();
            startPlayer(song, currentCandidates.get(candidateIdx));
        } else {
            invalidateCache(song.videoId, candidatesUsedAuth);
            currentCandidates = new ArrayList<>();
            candidateIdx = 0;
            if (midSong && midPlayRefreshes < 2) {
                // Died mid-song (URL cut off part-way): fresh
                // authenticated resolve and resume at the same
                // position FIRST — a signed-out retry here would
                // hand back URLs that die at the same ~1MiB wall.
                midPlayRefreshes++;
                triedUnauthForCurrent = false;
                triedAuthFreshForCurrent = false;
                resolveAndPlay(song, hasAuthSession(), false);
            } else if (candidatesUsedAuth && !triedUnauthForCurrent) {
                // Signed-in streams all failed at playback too: retry
                // the same song signed-out before swapping versions.
                triedUnauthForCurrent = true;
                resolveAndPlay(song, false, false);
            } else if (!candidatesUsedAuth && !triedUnauthForCurrent
                    && !triedAuthFreshForCurrent
                    && hasAuthSession()) {
                // These were signed-out cached URLs reused for a
                // signed-in request and they all failed: one fresh
                // signed-in resolve (no cross-auth cache) before the
                // alternate-version swap.
                triedAuthFreshForCurrent = true;
                triedUnauthForCurrent = true;
                resolveAndPlay(song, true, false);
            } else {
                tryAlternateOrSkip(song);
            }
        }
    }

    private int hlsCandidateIndex() {
        for (int i = 0; i < currentCandidates.size(); i++) {
            InnerTube.Stream st = currentCandidates.get(i);
            if (st != null && (st.isHls || (st.mime != null
                    && st.mime.contains("mpegURL")))) return i;
        }
        return -1;
    }

    /**
     * Every stream for this upload failed: swap in another upload of
     * the same song (max two swaps per song) instead of skipping it.
     */
    private void tryAlternateOrSkip(final InnerTube.Song song) {
        if (AudioFx.isOfflineMode(this)) {
            failSkip();
            return;
        }
        String key = (song.title + "|" + song.artist).toLowerCase();
        if (!key.equals(alternateChainKey)) {
            alternateChainKey = key;
            alternateChain = 0;
        }
        if (alternateChain >= 2 || alternateTriedFor.contains(song.videoId)) {
            failSkip();
            return;
        }
        alternateChain++;
        alternateTriedFor.add(song.videoId);
        buffering = true;
        emit("state");
        resolveIo.execute(() -> {
            InnerTube.Song alt = InnerTube.searchAlternate(
                    song.title, song.artist, song.videoId, song.durationSec);
            main.post(() -> {
                if (!song.videoId.equals(currentVideoId)) return;
                if (alt == null || alt.videoId.isEmpty()) {
                    failSkip();
                    return;
                }
                // Keep Denny-facing metadata; only the playable id changes.
                if (!song.title.isEmpty()) alt.title = song.title;
                if (!song.artist.isEmpty()) alt.artist = song.artist;
                if (!song.album.isEmpty()) alt.album = song.album;
                if (!song.thumbnail.isEmpty()) alt.thumbnail = song.thumbnail;
                if (alt.durationSec <= 0) alt.durationSec = song.durationSec;
                int idx;
                synchronized (queue) {
                    idx = index;
                    if (idx >= 0 && idx < queue.size()
                            && queue.get(idx).videoId.equals(song.videoId)) {
                        queue.set(idx, alt);
                        queueVersion++;
                    } else {
                        idx = -1;
                    }
                }
                if (idx < 0) { failSkip(); return; }
                emit("alternate");
                emit("queue");
                preservePlaySession = true;
                loadAndPlay(idx);
            });
        });
    }

    private void failSkip() {
        cancelResolveWatchdog();
        buffering = false;
        lastError = "Lagu ini tidak bisa diputar";
        emit("error");
        if (hasNext()) next(false);
        else if (autoplay && !AudioFx.isOfflineMode(this)
                && !stopped) {
            // Ujung antrean: radio telat masih boleh
            // melanjutkan (P20), kecuali pengguna berhenti.
            waitingForRadio = true;
            waitingRadioGeneration = queueGeneration;
            playing = false;
            updateSessionAndNotification();
            emit("state");
            maybeExtendRadio();
        } else {
            playing = false;
            updateSessionAndNotification();
            emit("state");
        }
    }

    private void cancelWatchdog() {
        if (watchdog != null) {
            main.removeCallbacks(watchdog);
            watchdog = null;
        }
        stallWatching = false;
    }

    /**
     * Arm a watchdog for this player instance: if prepare (or a
     * mid-play buffering stall) exceeds the budget, treat the
     * candidate as failed and move to the next one instead of
     * spinning forever. Token + instance + videoId guards make a
     * superseded song's watchdog a no-op.
     */
    private void armWatchdog(final InnerTube.Song song, final MediaPlayer mp,
                             final int token, long budgetMs,
                             final boolean stall) {
        cancelWatchdog();
        stallWatching = stall;
        if (stall) stallStartPosMs = positionMs();
        watchdog = () -> {
            if (token != startToken || mp != player) return;
            if (!song.videoId.equals(currentVideoId)) return;
            if (!stall && prepared) return;
            if (stall && !buffering) return;
            // v1.1.0: a buffering stall that is still making
            // progress (slow 4G chunk fetch) is not a dead stream;
            // re-arm a bounded number of times instead of tearing
            // the player down and restarting the song.
            if (stall && stallRearms < 2
                    && positionMs() > stallStartPosMs + 1000) {
                stallRearms++;
                armWatchdog(song, mp, token, STALL_WATCHDOG_MS, true);
                return;
            }
            handleStreamError(song);
        };
        main.postDelayed(watchdog, budgetMs);
    }

    private void startPlayer(InnerTube.Song song, InnerTube.Stream stream) {
        // v1.5.2: progressive TIDAK menunggu download penuh
        // (v1.5.1 Prince Ali tidak bunyi sama sekali: chunk
        // gagal di dinding 1MiB -> file null -> tidak play).
        // Play stream langsung seperti sebelumnya (chunk pool
        // re-resolve sendiri), download per-chunk jalan di
        // latar hanya untuk cache; gagal download tidak
        // menghentikan bunyi. Cache valid -> play file.
        if (!stream.isHls) {
            File cache = progCacheFile(song.videoId);
            if (validCacheFile(cache, false, song.durationSec)) {
                startPlayerInternal(song, stream, cache);
                return;
            }
            startPlayerInternal(song, stream, null);
            hlsIo.execute(() ->
                downloadProgressiveFile(song.videoId, stream,
                        song.durationSec));
            return;
        }
        startHlsDownload(song, stream);
    }

    /**
     * v1.2.5: no MediaPlayer HLS, no mixed pool. Denny v1.2.4
     * bunyi tapi berhenti di tengah with Pool VISIONOS/HLS+140+
     * 139+251 and no 403: MediaPlayer HLS segment handling /
     * fallback to progressive 140 (which walls) stalls silently.
     * Instead download every HLS audio segment ourselves
     * (parallel, retries; VM proof 2026-12-17: MAe325dOhlo
     * 35/35 segmen 2.864.509 byte, OfXXKPiLRLQ 27/27
     * 3.094.094 byte, concat ffprobe AAC + full decode OK),
     * cache to a local file, and play that file. Seek is then
     * local and exact; next song is prefetched the same way.
     */
    private void startHlsDownload(final InnerTube.Song song,
                                  final InnerTube.Stream stream) {
        releasePlayer();
        cancelResolveWatchdog();
        prepared = false;
        buffering = true;
        emit("state");
        final int token = ++startToken;
        InnerTube.notePlaybackStart(song.videoId, stream,
                currentCandidates, candidatesUsedAuth);
        if (hlsWatchdog != null) main.removeCallbacks(hlsWatchdog);
        hlsWatchdog = () -> {
            if (token != startToken) return;
            if (!song.videoId.equals(currentVideoId) || prepared) return;
            InnerTube.noteHlsDownload("timeout 60 dtk");
            triedHlsForCurrent = true;
            handleStreamError(song);
        };
        main.postDelayed(hlsWatchdog, 60000);
        hlsIo.execute(() -> {
            File f = stream.isHls ? downloadHlsFile(song.videoId, stream, true, song.durationSec)
                    : downloadProgressiveFile(song.videoId, stream, song.durationSec);
            main.post(() -> {
                if (token != startToken) return;
                if (!song.videoId.equals(currentVideoId)) return;
                if (hlsWatchdog != null) {
                    main.removeCallbacks(hlsWatchdog);
                    hlsWatchdog = null;
                }
                if (f == null && !triedHlsRefresh) {
                    // v1.2.6: HLS 404 = stale playlist URL;
                    // re-resolve fresh once instead of falling
                    // to walled IOS/VR progressive.
                    triedHlsRefresh = true;
                    invalidateCache(song.videoId, candidatesUsedAuth);
                    currentCandidates = new ArrayList<>();
                    candidateIdx = 0;
                    resolveAndPlay(song, hasAuthSession(), false);
                } else if (f == null) {
                    triedHlsForCurrent = true;
                    handleStreamError(song);
                } else {
                    startPlayerInternal(song, stream, f);
                }
            });
        });
    }

    /** v1.2.7: full progressive download to cache (range
     * chunks, verify vs contentLength); play local file. */
    private File downloadProgressiveFile(String videoId,
                                         InnerTube.Stream stream,
                                         int durationSec) {
        File out = progCacheFile(videoId);
        if (validCacheFile(out, false, durationSec)) return out;
        // Audit27: dedupe+lock per lagu sama seperti HLS;
        // dua unduhan progressive tidak saling menghapus
        // file selesai/sedang diputar.
        Object lock;
        synchronized (hlsLocks) {
            lock = hlsLocks.get(videoId);
            if (lock == null) {
                lock = new Object();
                hlsLocks.put(videoId, lock);
            }
        }
        synchronized (lock) {
            if (validCacheFile(out, false, durationSec)) {
                return out;
            }
            if (out.equals(currentLocalFile)) return out;
            final int gen = cacheDownloadGeneration;
            File tmp = null;
            try {
                tmp = new File(out.getParentFile(),
                        out.getName() + "." + System.nanoTime()
                                + ".part");
                long pos = 0;
                int chunkRetries = 0;
                try (FileOutputStream fos =
                        new FileOutputStream(tmp)) {
                    while (true) {
                        if (gen != cacheDownloadGeneration) {
                            tmp.delete();
                            return null;
                        }
                        HttpURLConnection c = (HttpURLConnection)
                                new URL(stream.url).openConnection();
                        activeCacheConns.add(c);
                        try {
                            c.setConnectTimeout(5000);
                            c.setReadTimeout(20000);
                            c.setRequestProperty("User-Agent",
                                    stream.userAgent);
                            c.setRequestProperty("Range",
                                    "bytes=" + pos + "-"
                                            + (pos + 524287));
                            int code = c.getResponseCode();
                            if (code != 200 && code != 206) {
                                if (chunkRetries < 3) {
                                    chunkRetries++;
                                    InnerTube.Stream fresh =
                                        freshChunkStream(videoId,
                                                stream);
                                    if (fresh != null) {
                                        stream = fresh;
                                        InnerTube.noteHlsDownload(
                                            "chunk " + pos
                                            + " HTTP " + code
                                            + " re-resolve "
                                            + fresh.clientLabel
                                            + " pot=" + fresh.hasPot);
                                        continue;
                                    }
                                }
                                InnerTube.noteHlsDownload(
                                        "unduh file gagal HTTP "
                                        + code + " di byte " + pos);
                                tmp.delete();
                                return null;
                            }
                            chunkRetries = 0;
                            long n = 0;
                            try (java.io.InputStream in =
                                    c.getInputStream()) {
                                byte[] buf = new byte[65536];
                                int r;
                                while ((r = in.read(buf)) > 0) {
                                    fos.write(buf, 0, r);
                                    n += r;
                                }
                            }
                            pos += n;
                            InnerTube.noteHlsDownload(
                                    "unduh file " + pos + " byte");
                            if (stream.contentLength > 0
                                    && pos >= stream.contentLength) {
                                break;
                            }
                            if (n < 524288) break;
                        } finally {
                            activeCacheConns.remove(c);
                            c.disconnect();
                        }
                    }
                }
                if (pos < 200000 || (stream.contentLength > 0
                        && pos < stream.contentLength)) {
                    tmp.delete();
                    return null;
                }
                if (!validCacheFile(tmp, false, durationSec)) {
                    tmp.delete();
                    return null;
                }
                if (validCacheFile(out, false, durationSec)
                        || out.equals(currentLocalFile)) {
                    tmp.delete();
                    return out;
                }
                out.delete();
                if (!tmp.renameTo(out)) {
                    tmp.delete();
                    return validCacheFile(out, false, durationSec)
                            ? out : null;
                }
                pruneHlsCache(out);
                return out;
            } catch (Exception e) {
                if (tmp != null) tmp.delete();
                InnerTube.noteHlsDownload("unduh file gagal: " + e);
                return null;
            }
        }
    }

    /** v1.5.1: fresh URL for a walled chunk: full re-resolve
     *  (new poToken mint), prefer same itag with pot=. VM probe
     *  2026-12-17 Prince Ali: same-URL and fresh-URL chunks both
     *  403 at exactly 1048576 without pot; on Denny's phone the
     *  pot mint exists, so each retry carries a fresh pot=. */
    private InnerTube.Stream freshChunkStream(String videoId,
                                              InnerTube.Stream cur) {
        if (AudioFx.isOfflineMode(this)) return null;
        try {
            String vid = cur.videoId != null && !cur.videoId.isEmpty()
                    ? cur.videoId : videoId;
            java.util.List<InnerTube.Stream> cands =
                InnerTube.resolveStreamCandidates(vid,
                        hasAuthSession(), false);
            InnerTube.Stream best = null;
            for (InnerTube.Stream st : cands) {
                if (st.isHls) continue;
                if (st.itag == cur.itag && st.hasPot) return st;
                if (best == null && st.hasPot) best = st;
                if (best == null && st.itag == cur.itag) best = st;
            }
            return best;
        } catch (Exception e) { return null; }
    }

    private File cacheDirV4() {
        File dir = new File(getCacheDir(), "hls");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        // v1.3.6: drop every pre-v4 cache file. Progressive MP4
        // downloads used to share the HLS "_v2.aac" filename, so
        // one format could be handed to the player as the other.
        File[] old = dir.listFiles((d, n) ->
                !n.contains("_v4."));
        if (old != null) for (File f : old) f.delete();
        return dir;
    }

    private File hlsCacheFile(String videoId) {
        String safe = videoId.replaceAll("[^A-Za-z0-9_-]", "_");
        return new File(cacheDirV4(), safe + "_v4.aac");
    }

    private File progCacheFile(String videoId) {
        String safe = videoId.replaceAll("[^A-Za-z0-9_-]", "_");
        return new File(cacheDirV4(), safe + "_v4.prog");
    }

    /** v1.3.6: a cache file is only reused after its container
     *  and duration check out against the song. */
    private boolean validCacheFile(File f, boolean adts,
                                   int durationSec) {
        try {
            if (f == null || !f.isFile() || f.length() <= 200000)
                return false;
            byte[] head = new byte[12];
            try (java.io.FileInputStream in =
                         new java.io.FileInputStream(f)) {
                if (in.read(head) < 12) return false;
            }
            if (adts) {
                if ((head[0] & 0xff) != 0xff
                        || (head[1] & 0xf6) != 0xf0) return false;
            } else {
                boolean mp4 = head[4] == 'f' && head[5] == 't'
                        && head[6] == 'y' && head[7] == 'p';
                boolean webm = (head[0] & 0xff) == 0x1a
                        && (head[1] & 0xff) == 0x45;
                if (!mp4 && !webm) return false;
            }
            // Audit31: cache yang dipakai disentuh supaya
            // eviction benar-benar LRU (terakhir dipakai),
            // bukan waktu unduh. Dibatasi 1x/menit per file.
            try {
                long nowMs = System.currentTimeMillis();
                if (nowMs - f.lastModified() > 60000
                        && !isDownloadFile(f)) {
                    //noinspection ResultOfMethodCallIgnored
                    f.setLastModified(nowMs);
                }
            } catch (Throwable ignored) {}
            if (durationSec > 20) {
                MediaMetadataRetriever r =
                        new MediaMetadataRetriever();
                try {
                    r.setDataSource(f.getAbsolutePath());
                    String d = r.extractMetadata(
                            MediaMetadataRetriever
                                    .METADATA_KEY_DURATION);
                    if (d == null) return true;
                    long fileSec = Long.parseLong(d) / 1000;
                    if (fileSec <= 0) return true;
                    if (Math.abs(fileSec - durationSec) > 12
                            && Math.abs(fileSec - durationSec)
                                    > durationSec / 6) return false;
                } catch (Exception ignored) {
                    return true;
                } finally {
                    try { r.release(); } catch (Exception ignored) {}
                }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Blocking HLS segment download to the cache file; returns
     * the file or null. Dedupe per videoId via a lock object so
     * current + prefetch never download the same song twice.
     */
    private File downloadHlsFile(String videoId,
                                 InnerTube.Stream stream,
                                 boolean reportDiag,
                                 int durationSec) {
        File out = hlsCacheFile(videoId);
        if (validCacheFile(out, true, durationSec)) {
            if (reportDiag) InnerTube.noteHlsDownload(
                    "dari cache, " + out.length() + " byte");
            return out;
        }
        Object lock;
        synchronized (hlsLocks) {
            lock = hlsLocks.get(videoId);
            if (lock == null) {
                lock = new Object();
                hlsLocks.put(videoId, lock);
            }
        }
        final int gen = cacheDownloadGeneration;
        synchronized (lock) {
            if (validCacheFile(out, true, durationSec)) return out;
            // File yang sedang diputar tidak dihapus walau
            // validasi durasi sesaat tidak cocok (Audit27).
            if (out.equals(currentLocalFile)) return out;
            out.delete();
            try {
                List<String> segments = hlsSegments(stream);
                if (segments.isEmpty()) {
                    if (reportDiag) InnerTube.noteHlsDownload(
                            "playlist kosong/gagal");
                    return null;
                }
                final int total = segments.size();
                if (reportDiag) InnerTube.noteHlsDownload(
                        "0/" + total + " segmen");
                ExecutorService pool =
                        Executors.newFixedThreadPool(6);
                List<Future<byte[]>> futures = new ArrayList<>();
                for (String seg : segments) {
                    final String url = seg;
                    futures.add(pool.submit((Callable<byte[]>) () ->
                            fetchSegment(url, stream)));
                }
                pool.shutdown();
                File tmp = new File(out.getParentFile(),
                        out.getName() + "." + System.nanoTime()
                                + ".part");
                long bytes = 0;
                int done = 0;
                try (FileOutputStream fos =
                             new FileOutputStream(tmp)) {
                    for (Future<byte[]> fu : futures) {
                        byte[] part = fu.get(45, TimeUnit.SECONDS);
                        if (part == null || part.length == 0) {
                            throw new IOException("segmen kosong");
                        }
                        // v1.2.8: each HLS audio segment is
                        // ID3(PRIV com.apple.streaming)+ADTS AAC.
                        // Raw concat plays only the first
                        // segment (~6s, Denny v1.2.7, error
                        // what=-38): Android's AAC extractor
                        // stops at the next segment's ID3 tag.
                        // Strip ID3 per segment -> one pure
                        // ADTS stream (VM: 35 tags stripped,
                        // 7561 frames, 175.6s, decode OK).
                        int off = id3Length(part);
                        fos.write(part, off, part.length - off);
                        bytes += part.length - off;
                        done++;
                        if (reportDiag) InnerTube.noteHlsDownload(
                                done + "/" + total + " segmen, "
                                        + bytes + " byte");
                    }
                } catch (Exception e) {
                    pool.shutdownNow();
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    if (reportDiag) InnerTube.noteHlsDownload(
                            "gagal di segmen " + (done + 1) + "/"
                                    + total + ": " + e);
                    return null;
                }
                if (bytes < 200000) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    if (reportDiag) InnerTube.noteHlsDownload(
                            "terlalu kecil: " + bytes + " byte");
                    return null;
                }
                if (!validCacheFile(tmp, true, durationSec)) {
                    tmp.delete();
                    if (reportDiag) InnerTube.noteHlsDownload(
                            "file tidak valid, dibuang");
                    return null;
                }
                if (gen != cacheDownloadGeneration) {
                    tmp.delete();
                    return null;
                }
                if (validCacheFile(out, true, durationSec)
                        || out.equals(currentLocalFile)) {
                    tmp.delete();
                    return out;
                }
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                if (!tmp.renameTo(out)) {
                    if (reportDiag) InnerTube.noteHlsDownload(
                            "gagal simpan file");
                    return null;
                }
                if (reportDiag) InnerTube.noteHlsDownload(
                        total + "/" + total + " segmen, " + bytes
                                + " byte, selesai");
                pruneHlsCache(out);
                return out;
            } catch (Exception e) {
                if (reportDiag) InnerTube.noteHlsDownload(
                        "gagal: " + e);
                return null;
            }
        }
    }

        /** ID3v2 tag length at start of a segment, else 0. */
    private static int id3Length(byte[] b) {
        if (b.length < 10 || b[0] != 'I' || b[1] != 'D'
                || b[2] != '3') return 0;
        int size = ((b[6] & 0x7f) << 21) | ((b[7] & 0x7f) << 14)
                | ((b[8] & 0x7f) << 7) | (b[9] & 0x7f);
        int total = 10 + size + ((b[5] & 0x10) != 0 ? 10 : 0);
        return total > 10 && total < b.length ? total : 0;
    }

    /**
     * Batas cache lagu dari Pengaturan (subset B): otomatis
     * = perilaku lama (12 lagu terbaru), selain itu batas
     * byte pilihan pengguna. Logika trim di Downloads
     * supaya Pengaturan bisa menegakkannya segera juga;
     * file lagu yang sedang diputar tidak pernah dihapus.
     */
    private void pruneHlsCache(File keep) {
        Downloads.trimSongCache(this, keep, currentLocalFile);
    }

    /**
     * Segment URLs from an HLS playlist; a master playlist is
     * resolved to its best audio-only (or highest-bandwidth)
     * variant first.
     */
    private List<String> hlsSegments(InnerTube.Stream stream)
            throws IOException {
        String url = stream.url;
        for (int hop = 0; hop < 3; hop++) {
            String text = fetchText(url, stream);
            List<String> segments = new ArrayList<>();
            String bestAudio = "";
            int bestGroup = -1;
            String bestVariant = "";
            long bestBandwidth = -1;
            long pendingBandwidth = -1;
            for (String raw : text.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty()) continue;
                if (line.contains("TYPE=AUDIO")
                        && line.contains("URI=\"")) {
                    int u = line.indexOf("URI=\"");
                    int e = line.indexOf('"', u + 5);
                    if (e > u) {
                        int group = 0;
                        int g = line.indexOf("GROUP-ID=\"");
                        if (g >= 0) {
                            int ge = line.indexOf('"', g + 10);
                            try {
                                group = Integer.parseInt(
                                        line.substring(g + 10, ge));
                            } catch (Exception ignored) {}
                        }
                        if (group >= bestGroup) {
                            bestGroup = group;
                            bestAudio = line.substring(u + 5, e);
                        }
                    }
                } else if (line.startsWith("#EXT-X-STREAM-INF")) {
                    pendingBandwidth = 0;
                    int bw = line.indexOf("BANDWIDTH=");
                    if (bw >= 0) {
                        String rest = line.substring(bw + 10);
                        int comma = rest.indexOf(',');
                        try {
                            pendingBandwidth = Long.parseLong(
                                    (comma >= 0
                                            ? rest.substring(0, comma)
                                            : rest).trim());
                        } catch (Exception ignored) {}
                    }
                } else if (!line.startsWith("#")) {
                    String abs = new URL(new URL(url), line)
                            .toString();
                    if (pendingBandwidth >= 0) {
                        if (pendingBandwidth >= bestBandwidth) {
                            bestBandwidth = pendingBandwidth;
                            bestVariant = abs;
                        }
                        pendingBandwidth = -1;
                    } else {
                        segments.add(abs);
                    }
                }
            }
            if (!segments.isEmpty()) return segments;
            String next = !bestAudio.isEmpty()
                    ? new URL(new URL(url), bestAudio).toString()
                    : bestVariant;
            if (next.isEmpty()) return segments;
            url = next;
        }
        return new ArrayList<>();
    }

    private String fetchText(String url, InnerTube.Stream stream)
            throws IOException {
        HttpURLConnection c = openHls(url, stream);
        try {
            int status = c.getResponseCode();
            if (status != 200) {
                throw new IOException("HTTP " + status);
            }
            StringBuilder b = new StringBuilder();
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(c.getInputStream(),
                            "UTF-8"))) {
                String line;
                while ((line = r.readLine()) != null) {
                    b.append(line).append('\n');
                }
            }
            return b.toString();
        } finally {
            activeCacheConns.remove(c);
            c.disconnect();
        }
    }

    /** One segment with bounded retries; null on total failure. */
    private byte[] fetchSegment(String url, InnerTube.Stream stream) {
        IOException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            HttpURLConnection c = null;
            try {
                c = openHls(url, stream);
                int status = c.getResponseCode();
                if (status != 200) {
                    throw new IOException("HTTP " + status);
                }
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream out =
                            new ByteArrayOutputStream(180000);
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                    }
                    if (out.size() == 0) {
                        throw new IOException("kosong");
                    }
                    return out.toByteArray();
                }
            } catch (IOException e) {
                last = e;
                try { Thread.sleep(400L * (attempt + 1)); }
                catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            } finally {
                if (c != null) {
                    activeCacheConns.remove(c);
                    c.disconnect();
                }
            }
        }
        InnerTube.noteHlsDownload("segmen gagal: " + last);
        return null;
    }

    private HttpURLConnection openHls(String url,
                                      InnerTube.Stream stream)
            throws IOException {
        HttpURLConnection c =
                (HttpURLConnection) new URL(url).openConnection();
        activeCacheConns.add(c);
        c.setConnectTimeout(5000);
        c.setReadTimeout(15000);
        String ua = stream.userAgent == null
                || stream.userAgent.isEmpty()
                ? "Mozilla/5.0" : stream.userAgent;
        c.setRequestProperty("User-Agent", ua);
        String cookie = InnerTube.authCookie;
        if (stream.authenticatedMusic && cookie != null
                && !cookie.isEmpty()) {
            c.setRequestProperty("Cookie", cookie);
        }
        return c;
    }

    private void startPlayerInternal(InnerTube.Song song,
                                     InnerTube.Stream stream,
                                     File localFile) {
        releasePlayer();
        currentLocalFile = localFile;
        currentStream = stream;
        prepared = false;
        buffering = true;
        player = new MediaPlayer();
        final MediaPlayer mp = player;
        final int token = ++startToken;
        mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        mp.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
        // Subset B: equalizer ditempel ke sesi pemutar ini
        // (gagal = diam, pemutaran jalan seperti biasa) dan
        // volume awal 0 hanya bila pindah lagu dengan
        // crossfade; retry/resume lagu sama selalu penuh.
        AudioFx.attach(this, mp);
        currentVolume = fadeInPending ? 0f : 1f;
        // P7: volume dasar x gain kanal 8D/Offset.
        AudioFx.setBaseVolume(currentVolume * duckFactor);
        // Audit33: output pilihan pengguna diterapkan ke
        // tiap pemutar baru, bukan reset tiap lagu.
        applyPreferredOutput(mp);
        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("User-Agent", stream.userAgent == null
                    || stream.userAgent.isEmpty()
                    ? "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L) gzip"
                    : stream.userAgent);
            // Cookie only on authenticated MUSIC URLs (direct/HLS
            // path); the chunk source gates it per-URL itself, so
            // it always receives the cookie copy — a late-injected
            // MUSIC URL must not fetch without it just because the
            // pool started signed-out (v1.1.1).
            String cookie = InnerTube.authCookie;
            if (stream.authenticatedMusic && cookie != null
                    && !cookie.isEmpty()) {
                headers.put("Cookie", cookie);
            }
            InnerTube.notePlaybackStart(song.videoId, stream,
                    currentCandidates, candidatesUsedAuth);
            if (localFile != null) {
                mp.setDataSource(localFile.getAbsolutePath());
            } else if (stream.contentLength > 0 && stream.mime != null
                    && !stream.mime.contains("mpegURL")) {
                // googlevideo only serves bounded range chunks now;
                // a raw URL makes MediaPlayer send no-range/open-ended
                // requests that 403 (VM probe 2026-12-16). Serve the
                // bytes ourselves in 512KiB ranges instead.
                currentDataSource = new ChunkedDataSource(song.videoId,
                        stream, currentCandidates, cookie,
                        hasAuthSession(),
                        AudioFx.dataSaverOnMobile(this),
                        () -> {
                            // Fresh URLs for the same song, fetched
                            // on MediaPlayer's read thread when every
                            // pooled URL refuses a chunk (bounded in
                            // the data source). Authenticated first.
                            invalidateCache(song.videoId, true);
                            invalidateCache(song.videoId, false);
                            boolean auth = hasAuthSession();
                            Resolved r = resolveCached(song.videoId,
                                    auth, false, false);
                            if ((r == null || r.candidates.isEmpty())
                                    && auth) {
                                r = resolveCached(song.videoId,
                                        false, false, false);
                            }
                            return r == null ? null : r.candidates;
                        });
                mp.setDataSource(currentDataSource);
            } else {
                mp.setDataSource(this, Uri.parse(stream.url), headers);
            }
        } catch (Exception e) {
            handleStreamError(song);
            return;
        }
        mp.setOnPreparedListener(p -> {
            if (p != player) return;
            cancelWatchdog();
            cancelResolveWatchdog();
            stallRearms = 0;
            prepared = true;
            buffering = false;
            startPosTicker();
            if (pendingSeekMs > 0) {
                // v1.3.8: start only after the seek lands, so a
                // resume does not blip from 0 / re-complete at
                // the wrong place. Fallback timer in case the
                // seek-complete callback never arrives.
                waitingSeekStart = true;
                try { p.seekTo(pendingSeekMs); } catch (Exception ignored) {}
                pendingSeekMs = 0;
                playing = false;
                main.postDelayed(() -> {
                    if (p == player && waitingSeekStart) {
                        waitingSeekStart = false;
                        if (wantPlay && requestFocus()) {
                            try { p.start(); } catch (Exception ignored) {}
                            playing = true;
                            onPlaybackStarted(p);
                        }
                        emit("state");
                    }
                }, 2000);
            } else if (wantPlay && requestFocus()) {
                p.start();
                playing = true;
                onPlaybackStarted(p);
            } else {
                playing = false;
            }
            updateSessionAndNotification();
            emit("state");
            // Current song is sounding: pre-resolve the next one now.
            preloadNext();
        });
        mp.setOnSeekCompleteListener(p -> {
            if (p != player || !waitingSeekStart) return;
            waitingSeekStart = false;
            if (wantPlay && requestFocus()) {
                try { p.start(); } catch (Exception ignored) {}
                playing = true;
                onPlaybackStarted(p);
            }
            updateSessionAndNotification();
            emit("state");
        });
        mp.setOnCompletionListener(p -> { if (p == player) onTrackEnded(); });
        mp.setOnErrorListener((p, what, extra) -> {
            if (p != player) return true;
            InnerTube.notePlayerError(what, extra);
            if (currentLocalFile != null
                    && !triedCacheRedownload) {
                // v1.3.6: local cache refused -> delete it and
                // re-download fresh once, same candidate.
                // P17: file UNDUHAN offline tidak pernah
                // dihapus di sini; lagu jatuh ke streaming
                // (online) atau gagal jujur (offline).
                triedCacheRedownload = true;
                boolean wasDownload =
                        isDownloadFile(currentLocalFile);
                if (!wasDownload) currentLocalFile.delete();
                currentLocalFile = null;
                if (wasDownload
                        && AudioFx.isOfflineMode(this)) {
                    failSkip();
                } else if (wasDownload) {
                    resolveAndPlay(song, hasAuthSession(), false);
                } else {
                    startPlayer(song, stream);
                }
                return true;
            }
            handleStreamError(song);
            return true;
        });
        mp.setOnInfoListener((p, what, extra) -> {
            if (p != player || !prepared) return false;
            if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                buffering = true;
                // Stall di ujung lagu: jangan biarkan fade-out
                // membuat lagu senyap selagi buffering.
                if (fadingOut && !manualFadePending) {
                    cancelFadeRestore();
                }
                emit("state");
                armWatchdog(song, mp, token, STALL_WATCHDOG_MS, true);
            } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                buffering = false;
                stallRearms = 0;
                cancelWatchdog();
                emit("state");
            }
            return false;
        });
        mp.setOnBufferingUpdateListener((p, percent) -> {
            if (p != player || prepared) return;
            if (percent > lastBufferPercent
                    && System.currentTimeMillis() - prepareStartedAt < 15000) {
                lastBufferPercent = percent;
                armWatchdog(song, mp, token, PREPARE_WATCHDOG_NEXT_MS, false);
            }
        });
        prepareStartedAt = System.currentTimeMillis();
        lastBufferPercent = -1;
        try {
            mp.prepareAsync();
            armWatchdog(song, mp, token,
                    candidateIdx == 0 ? PREPARE_WATCHDOG_MS
                            : PREPARE_WATCHDOG_NEXT_MS, false);
        } catch (Exception e) {
            handleStreamError(song);
        }
    }

    private void onTrackEnded() {
        // Completion guard. v1.3.8 (Denny: bunyi cuma sebentar
        // lalu ganti lagu, diagnostics no player error, cache
        // HLS): a local ADTS file can fire onCompletion far
        // before the song is over, and MediaPlayer's own
        // duration for ADTS can read short too, so the old
        // guard (dur > 20s from the player, pos > 3s) never
        // fired and the queue advanced. Judge completion
        // against the EXPECTED duration from song metadata:
        // if we stopped more than 3s short of it, this is not
        // a finished song -- re-prepare the SAME local file at
        // the same position and keep playing, never advance.
        // Bounded: max 6 resume retries, and a retry that made
        // no progress (<2s further than the last one) counts
        // double, so a truly broken file cannot loop forever;
        // after that, one fresh re-download, then advance.
        InnerTube.Song cur = currentSong();
        int expected = expectedDurationMs();
        int known = lastKnownPosMs;
        int reported = 0;
        try {
            if (player != null) reported = player.getCurrentPosition();
        } catch (Exception ignored) {}
        // lastKnownPosMs is polled while playing (UI + ticker);
        // the position read after completion often just echoes
        // the (possibly short) player duration, so prefer the
        // polled value when we have one.
        int pos = known > 0 ? known : reported;
        float served = currentDataSource == null ? 1f
                : currentDataSource.servedFraction();
        boolean early = expected > 20000
                && pos < expected - 3000;
        if (cur != null && early && currentLocalFile != null
                && currentStream != null
                && completionRetries < 6) {
            if (lastCompletionRetryPosMs >= 0
                    && pos < lastCompletionRetryPosMs + 2000) {
                completionRetries++; // no progress: burn faster
            }
            completionRetries++;
            lastCompletionRetryPosMs = pos;
            pendingSeekMs = Math.max(0, pos);
            buffering = true;
            emit("state");
            startPlayerInternal(cur, currentStream, currentLocalFile);
            return;
        }
        if (cur != null && early && currentLocalFile != null
                && currentStream != null
                && !triedCacheRedownload) {
            // Resumes exhausted: file itself is suspect.
            // Cache: delete + re-download fresh once.
            // P17: unduhan offline tidak dihapus; online
            // lanjut streaming posisi sama, offline berhenti
            // jujur tanpa menghapus file pengguna.
            triedCacheRedownload = true;
            completionRetries = 0;
            lastCompletionRetryPosMs = -1;
            pendingSeekMs = Math.max(0, pos);
            boolean wasDownload =
                    isDownloadFile(currentLocalFile);
            if (!wasDownload) currentLocalFile.delete();
            currentLocalFile = null;
            buffering = true;
            emit("state");
            if (wasDownload && AudioFx.isOfflineMode(this)) {
                buffering = false;
                playing = false;
                lastError = "File unduhan tidak bisa diputar";
                updateSessionAndNotification();
                emit("state");
            } else if (wasDownload) {
                resolveAndPlay(cur, hasAuthSession(), false);
            } else {
                startPlayer(cur, currentStream);
            }
            return;
        }
        // Non-local (chunked/streamed) truncation: previous
        // behaviour, judged against expected duration too.
        boolean truncated = expected > 20000 && pos > 3000
                && (pos < expected - 5000 || served < 0.96f);
        if (cur != null && truncated && currentLocalFile == null
                && midPlayRefreshes < 2) {
            midPlayRefreshes++;
            pendingSeekMs = pos < expected - 3000 ? pos
                    : Math.max(3000, Math.round(expected * served) - 2000);
            buffering = true;
            emit("state");
            invalidateCache(cur.videoId, true);
            invalidateCache(cur.videoId, false);
            triedUnauthForCurrent = false;
            triedAuthFreshForCurrent = false;
            resolveAndPlay(cur, hasAuthSession(), false);
            return;
        }
        if (repeat == 2) {
            completionRetries = 0;
            lastCompletionRetryPosMs = -1;
            // Sesi baru: repeat-one dihitung play baru.
            playSessionSeq++;
            seekTo(0);
            play();
            return;
        }
        // P20 urutan ujung antrean: shuffle (acak lagu lain
        // walau di indeks terakhir) -> berikutnya -> repeat
        // all -> autoplay radio (termasuk radio telat).
        synchronized (queue) {
            if (shuffle && queue.size() > 1) {
                next(false);
                return;
            }
        }
        if (hasNext()) {
            next(false);
        } else if (repeat == 1 && !queue.isEmpty()) {
            history.clear();
            fadeInMs = AudioFx.crossfadeMs(this);
            fadeInPending = fadeInMs > 0;
            loadAndPlay(0);
        } else if (autoplay && !AudioFx.isOfflineMode(this)) {
            // Radio mungkin masih terbang; tunggu kedatangannya
            // (maybeExtendRadio melanjutkan), bukan berhenti
            // sesudah 2,5 detik lalu radio telat menempel.
            waitingForRadio = true;
            waitingRadioGeneration = queueGeneration;
            playing = false;
            updateSessionAndNotification();
            emit("state");
            maybeExtendRadio();
            final int gen = queueGeneration;
            main.postDelayed(() -> {
                if (!waitingForRadio
                        || gen != queueGeneration) return;
                if (!autoplay || stopped || !wantPlay) {
                    waitingForRadio = false;
                    return;
                }
                if (hasNext()) {
                    waitingForRadio = false;
                    next(false);
                } else if (!radioFetchInFlight) {
                    waitingForRadio = false;
                    cancelFadeRestore();
                    playing = false;
                    updateSessionAndNotification();
                    emit("state");
                }
                // Masih terbang: kedatangan radio yang
                // memutuskan, bukan timer ini.
            }, 2500);
        } else {
            cancelFadeRestore();
            playing = false;
            updateSessionAndNotification();
            emit("state");
        }
    }

    private boolean hasNext() {
        synchronized (queue) { return index >= 0 && index < queue.size() - 1; }
    }

    public void play() {
        wantPlay = true;
        stopped = false;
        waitingForRadio = false;
        if (player != null && prepared) {
            if (requestFocus()) {
                player.start();
                playing = true;
                onPlaybackStarted(player);
            } else {
                // Fokus ditunda/ditolak: niat putar disimpan,
                // resume saat fokus datang (Audit32).
                playing = false;
            }
            updateSessionAndNotification();
            emit("state");
        } else if (buffering) {
            // Already loading: just record intent, do not restart.
            emit("state");
        } else if (index >= 0) {
            loadAndPlay(index);
        }
    }

    // ---- v1.7.5 aditif: timer tidur + info pipeline/output ----
    private Runnable sleepTimerRunnable;

    /** minutes <= 0 mematikan timer. Berakhir = pause. */
    public void setSleepTimer(int minutes) {
        if (minutes <= 0) {
            // Pembatalan manual: timer bawaan tidak dipasang
            // lagi di sesi ini (P19).
            sleepTimerUserCancelled = true;
            cancelSleepTimer();
            savePlayerState(false);
            return;
        }
        sleepTimerUserCancelled = false;
        setSleepTimerMs(minutes * 60000L);
        savePlayerState(false);
    }

    private void setSleepTimerMs(long delayMs) {
        cancelSleepTimer();
        if (delayMs <= 0) return;
        sleepTimerEndMs = System.currentTimeMillis() + delayMs;
        final long endAt = sleepTimerEndMs;
        sleepTimerRunnable = () -> {
            // Hanya timer yang masih berlaku yang boleh
            // menghentikan; callback basi sesudah batal/
            // stop/destroy tidak melakukan apa-apa.
            if (sleepTimerEndMs != endAt || stopped) return;
            sleepTimerEndMs = 0;
            sleepTimerRunnable = null;
            pause();
            savePlayerState(true);
        };
        main.postDelayed(sleepTimerRunnable, delayMs);
    }

    private void cancelSleepTimer() {
        if (sleepTimerRunnable != null) {
            main.removeCallbacks(sleepTimerRunnable);
            sleepTimerRunnable = null;
        }
        sleepTimerEndMs = 0;
    }

    /** Stream lagu sekarang (read-only, buat Audio Pipeline). */
    public InnerTube.Stream currentStreamInfo() {
        return currentStream;
    }

    /** File lokal lagu sekarang, atau null bila streaming. */
    public java.io.File currentLocalFileInfo() {
        return currentLocalFile;
    }

    /** Nama device output yang sedang dipakai pemutar. */
    public String routedDeviceName() {
        try {
            if (player != null
                    && android.os.Build.VERSION.SDK_INT >= 28) {
                android.media.AudioDeviceInfo d =
                        player.getRoutedDevice();
                if (d != null) return outputLabel(d);
            }
        } catch (Throwable ignored) {}
        return "";
    }

    public int routedDeviceId() {
        try {
            if (player != null
                    && android.os.Build.VERSION.SDK_INT >= 28) {
                android.media.AudioDeviceInfo d =
                        player.getRoutedDevice();
                if (d != null) return d.getId();
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    /**
     * Label output jujur (Audit33): speaker bawaan memakai
     * model perangkat, bukan nama statis; Bluetooth/kabel
     * memakai nama produknya bila ada. UI WAJIB memakai ini.
     */
    public static String outputLabel(
            android.media.AudioDeviceInfo d) {
        if (d == null) return "";
        int type = d.getType();
        if (type == android.media.AudioDeviceInfo
                .TYPE_BUILTIN_SPEAKER) {
            String model = Build.MODEL;
            return model == null || model.trim().isEmpty()
                    ? "Speaker HP" : model.trim();
        }
        if (type == android.media.AudioDeviceInfo
                .TYPE_BUILTIN_EARPIECE) {
            return "Earpiece";
        }
        CharSequence name = d.getProductName();
        if (name != null && name.toString().trim().length() > 0
                && !name.toString().trim()
                        .equalsIgnoreCase("unknown")) {
            return name.toString().trim();
        }
        switch (type) {
            case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
            case android.media.AudioDeviceInfo.TYPE_BLE_HEADSET:
            case android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER:
                return "Bluetooth";
            case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                return "Headset kabel";
            case android.media.AudioDeviceInfo.TYPE_USB_HEADSET:
            case android.media.AudioDeviceInfo.TYPE_USB_DEVICE:
                return "USB audio";
            case android.media.AudioDeviceInfo.TYPE_HDMI:
                return "HDMI";
            default:
                return "Output audio";
        }
    }

    private static int outputPriority(
            android.media.AudioDeviceInfo d) {
        switch (d.getType()) {
            case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                return 0;
            case android.media.AudioDeviceInfo.TYPE_BLE_HEADSET:
            case android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER:
                return 1;
            case android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
            case android.media.AudioDeviceInfo.TYPE_USB_HEADSET:
            case android.media.AudioDeviceInfo.TYPE_USB_DEVICE:
                return 2;
            case android.media.AudioDeviceInfo.TYPE_HDMI:
                return 3;
            case android.media.AudioDeviceInfo
                    .TYPE_BUILTIN_SPEAKER:
                return 4;
            case android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                return 5;
            default:
                return 6;
        }
    }

    /**
     * Output yang benar-benar bisa dipilih: hanya sink,
     * tanpa earpiece/teleponi, Bluetooth yang sama
     * (A2DP/SCO/BLE nama sama) didedupe ke yang terbaik.
     */
    public java.util.List<android.media.AudioDeviceInfo>
            availableOutputs() {
        java.util.List<android.media.AudioDeviceInfo> out =
                new ArrayList<>();
        if (audioManager == null
                || Build.VERSION.SDK_INT < 23) return out;
        try {
            android.media.AudioDeviceInfo[] devs = audioManager
                    .getDevices(
                            AudioManager.GET_DEVICES_OUTPUTS);
            Map<String, android.media.AudioDeviceInfo> byKey =
                    new LinkedHashMap<>();
            for (android.media.AudioDeviceInfo d : devs) {
                if (!d.isSink()) continue;
                int type = d.getType();
                if (type == android.media.AudioDeviceInfo
                        .TYPE_BUILTIN_EARPIECE
                        || type == android.media.AudioDeviceInfo
                                .TYPE_TELEPHONY) {
                    continue;
                }
                String addr = "";
                if (Build.VERSION.SDK_INT >= 28) {
                    try { addr = d.getAddress(); }
                    catch (Throwable ignored) {}
                }
                boolean bluetooth = type
                        == android.media.AudioDeviceInfo
                                .TYPE_BLUETOOTH_A2DP
                        || type == android.media.AudioDeviceInfo
                                .TYPE_BLUETOOTH_SCO
                        || type == android.media.AudioDeviceInfo
                                .TYPE_BLE_HEADSET
                        || type == android.media.AudioDeviceInfo
                                .TYPE_BLE_SPEAKER;
                String key = bluetooth
                        ? "bt|" + outputLabel(d).toLowerCase()
                                + "|" + addr
                        : type + "|" + outputLabel(d) + "|" + addr;
                android.media.AudioDeviceInfo prev = byKey.get(key);
                if (prev == null || outputPriority(d)
                        < outputPriority(prev)) {
                    byKey.put(key, d);
                }
            }
            out.addAll(byKey.values());
            out.sort((a, b) -> Integer.compare(
                    outputPriority(a), outputPriority(b)));
        } catch (Throwable ignored) {}
        return out;
    }

    private String outputKey(
            android.media.AudioDeviceInfo d) {
        String addr = "";
        if (Build.VERSION.SDK_INT >= 28) {
            try { addr = d.getAddress(); }
            catch (Throwable ignored) {}
        }
        return d.getType() + "|" + outputLabel(d) + "|" + addr;
    }

    private void applyPreferredOutput(MediaPlayer mp) {
        if (mp == null || Build.VERSION.SDK_INT < 28) return;
        try {
            String saved = getSharedPreferences(
                    SettingsActivity.PREFS, Context.MODE_PRIVATE)
                    .getString("outputDeviceKey", "");
            if (saved == null || saved.isEmpty()) return;
            for (android.media.AudioDeviceInfo d
                    : availableOutputs()) {
                // Bluetooth tersimpan sebagai A2DP bisa muncul
                // lagi sebagai SCO/BLE: cocokkan nama juga.
                String savedName = saved.contains("|")
                        ? saved.substring(saved.indexOf('|') + 1)
                        : saved;
                if (outputKey(d).equals(saved)
                        || outputLabel(d).equals(
                                savedName.split("\\|")[0])) {
                    mp.setPreferredDevice(d);
                    return;
                }
            }
            // Perangkat tidak ada: pilihan tetap tersimpan,
            // lagu ini memakai output bawaan sistem.
        } catch (Throwable ignored) {}
    }

    /**
     * Pilih output buat pemutar. Return true hanya bila
     * Android benar-benar menerima perangkat itu sebagai
     * preferred (dicek balik), bukan sukses palsu; pilihan
     * persisten antar lagu/proses. null = kembali otomatis.
     */
    public boolean setPreferredOutput(
            android.media.AudioDeviceInfo device) {
        try {
            if (Build.VERSION.SDK_INT < 28) return false;
            if (device == null) {
                getSharedPreferences(SettingsActivity.PREFS,
                        Context.MODE_PRIVATE).edit()
                        .remove("outputDeviceKey").apply();
                return player == null
                        || player.setPreferredDevice(null);
            }
            if (!device.isSink()) return false;
            boolean ok = true;
            if (player != null) {
                ok = player.setPreferredDevice(device);
                if (ok) {
                    android.media.AudioDeviceInfo pref =
                            player.getPreferredDevice();
                    ok = pref != null
                            && pref.getId() == device.getId();
                }
            }
            if (ok) {
                getSharedPreferences(SettingsActivity.PREFS,
                        Context.MODE_PRIVATE).edit()
                        .putString("outputDeviceKey",
                                outputKey(device)).apply();
            }
            return ok;
        } catch (Throwable ignored) {}
        return false;
    }

    public void pause() {
        // Pause manual mengalahkan auto-resume fokus audio:
        // fokus kembali tidak boleh membunyikan lagi.
        resumeOnFocusGain = false;
        duckFactor = 1f;
        pauseInternal();
        savePlayerState(true);
    }

    private void pauseInternal() {
        wantPlay = false;
        waitingForRadio = false;
        // Pause membatalkan fade (termasuk transisi manual yang
        // belum jalan) dan memulihkan volume penuh.
        cancelFadeRestore();
        if (player != null && prepared) {
            try { if (player.isPlaying()) player.pause(); } catch (Exception ignored) {}
        }
        playing = false;
        updateSessionAndNotification();
        emit("state");
    }

    public void toggle() {
        if (buffering && !prepared) {
            wantPlay = !wantPlay;
            emit("state");
        } else if (playing) pause();
        else play();
    }

    public void next(boolean manual) {
        if (manual && finishManualFadeIfPending()) return;
        int target;
        synchronized (queue) {
            if (queue.isEmpty()) return;
            if (shuffle && queue.size() > 1) {
                do { target = random.nextInt(queue.size()); } while (target == index);
            } else {
                target = index + 1;
                if (target >= queue.size()) {
                    if (repeat == 1 || manual) target = 0;
                    else return;
                }
            }
            if (index >= 0) pushHistory(index);
        }
        transitionTo(target, manual);
    }

    public void prev() {
        if (finishManualFadeIfPending()) return;
        // Restart current song if well into it (Apple Music behaviour).
        if (positionMs() > 3000) { seekTo(0); return; }
        Integer target = null;
        synchronized (queue) {
            while (!history.isEmpty()) {
                Integer h = history.poll();
                if (h != null && h >= 0 && h < queue.size()
                        && h != index) {
                    target = h;
                    break;
                }
            }
            if (target == null) {
                target = Math.max(0, index - 1);
            }
        }
        transitionTo(target, true);
    }

    public void seekTo(int ms) {
        if (player != null && prepared) {
            // Seek membatalkan fade yang sedang jalan (mis.
            // mundur dari ujung lagu) dan memulihkan volume.
            cancelFadeRestore();
            try { player.seekTo(Math.max(0, ms)); } catch (Exception ignored) {}
            updateSessionAndNotification();
            emit("state");
        } else {
            pendingSeekMs = Math.max(0, ms);
        }
    }

    // ---- subset B: crossfade + equalizer hooks ------------------------------
    // Hanya volume MediaPlayer yang digerakkan; resolusi
    // stream, kandidat, cache file, dan route output persis
    // seperti sebelumnya. Crossfade bersifat sekuensial
    // (fade-out lalu fade-in, tanpa tumpang tindih dua lagu)
    // karena pemutar tunggal yang terkunci tidak digandakan.

    /** Sesi audio pemutar hidup, atau -1 bila tidak ada. */
    public static int audioSessionId() {
        PlayerService s = instance;
        if (s == null || s.player == null) return -1;
        try {
            return s.player.getAudioSessionId();
        } catch (Throwable t) {
            return -1;
        }
    }

    /**
     * Terapkan ulang pengaturan equalizer tersimpan ke sesi
     * pemutar hidup (dipanggil Pengaturan saat toggle/preset/
     * slider berubah). Return true bila efek EQ hidup;
     * false = belum ada pemutar/sesi atau perangkat menolak
     * efek (pengaturan tetap tersimpan, dicoba lagi saat
     * lagu berikut diputar).
     */
    public static boolean refreshAudioFx() {
        PlayerService s = instance;
        if (s == null || s.player == null) return false;
        final boolean[] ok = {false};
        // AudioEffect aman dari thread mana pun, tapi samakan
        // dengan thread pemutar supaya tidak balapan dengan
        // releasePlayer/startPlayerInternal.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            ok[0] = AudioFx.attach(s, s.player);
        } else {
            s.main.post(() -> {
                if (s.player != null) AudioFx.attach(s, s.player);
            });
            ok[0] = AudioFx.isAttached();
        }
        return ok[0];
    }

    /** Lagu benar-benar mulai bunyi: fade-in + pantau ujung lagu. */
    private void onPlaybackStarted(MediaPlayer mp) {
        if (mp != player) return;
        // Riwayat + statistik: catat saat lagu benar-benar
        // mulai bunyi di sini (termasuk ganti lagu selagi
        // hanya pemutar terbuka / layar terkunci). Dedupe
        // dengan poll Main/Detail satu state di NativeData.
        try {
            InnerTube.Song cur = currentSong();
            int pos = 0;
            try { pos = mp.getCurrentPosition(); }
            catch (Throwable ignored) {}
            if (cur != null) {
                NativeData.notePlaybackStarted(this,
                        cur.toJson().toString(), pos,
                        Math.max(1, playSessionSeq));
            }
        } catch (Throwable ignored) {}
        // Sesi bisa baru valid setelah prepare di sebagian
        // perangkat; attach idempoten untuk sesi yang sama.
        AudioFx.attach(this, mp);
        if (fadeInPending) {
            fadeInPending = false;
            startFade(currentVolume, 1f, Math.max(1, fadeInMs), null);
        }
        startCrossfadeTicker();
    }

    /**
     * Pindah lagu dengan crossfade. Transisi otomatis
     * (lagu habis) langsung load (fade-out sudah jalan di
     * ujung lagu) lalu fade-in penuh; transisi manual
     * fade-out singkat (maks 700ms) dulu supaya skip terasa
     * responsif, fade-in maks 900ms.
     */
    private void transitionTo(final int target, boolean manual) {
        int cfMs = AudioFx.crossfadeMs(this);
        fadeInMs = manual ? Math.min(cfMs, 900) : cfMs;
        fadeInPending = cfMs > 0;
        if (manual && cfMs > 0 && playing && prepared
                && player != null) {
            manualFadePending = true;
            manualFadeTarget = target;
            startFade(currentVolume, 0f, Math.min(cfMs, 700), () -> {
                manualFadePending = false;
                manualFadeTarget = -1;
                pendingSeekMs = 0;
                loadAndPlay(target);
            });
        } else {
            pendingSeekMs = 0;
            loadAndPlay(target);
        }
    }

    /**
     * Ketuk next/prev lagi saat fade-out manual masih jalan:
     * selesaikan transisi yang sudah dipilih sekarang juga
     * (bukan menumpuk target/history ganda). Return true
     * bila ada transisi pending yang diselesaikan.
     */
    private boolean finishManualFadeIfPending() {
        if (!manualFadePending) return false;
        int target = manualFadeTarget;
        cancelFade();
        pendingSeekMs = 0;
        if (target >= 0) loadAndPlay(target);
        return true;
    }

    private void applyVolume(float v) {
        currentVolume = Math.max(0f, Math.min(1f, v));
        // P7: dasar (crossfade x duck) dikalikan gain kanal
        // 8D/Offset di AudioFx, tidak saling menimpa.
        AudioFx.setBaseVolume(currentVolume * duckFactor);
    }

    private void startFade(float from, float to, int durationMs,
                           Runnable done) {
        cancelFadeRunnable();
        fadingOut = to < from;
        if (durationMs <= 0 || player == null) {
            applyVolume(to);
            if (done != null) done.run();
            return;
        }
        final MediaPlayer mp = player;
        final long startAt = SystemClock.uptimeMillis();
        fadeRunnable = new Runnable() {
            @Override public void run() {
                if (player != mp) {
                    fadeRunnable = null;
                    return;
                }
                float f = Math.min(1f,
                        (SystemClock.uptimeMillis() - startAt)
                                / (float) durationMs);
                float eased = f * f * (3f - 2f * f);
                applyVolume(from + (to - from) * eased);
                if (f < 1f) {
                    main.postDelayed(this, 50);
                } else {
                    fadeRunnable = null;
                    if (done != null) done.run();
                }
            }
        };
        main.post(fadeRunnable);
    }

    private void cancelFadeRunnable() {
        if (fadeRunnable != null) {
            main.removeCallbacks(fadeRunnable);
            fadeRunnable = null;
        }
        fadingOut = false;
    }

    /** Batalkan fade tanpa menjalankan callback transisinya. */
    private void cancelFade() {
        cancelFadeRunnable();
        manualFadePending = false;
        manualFadeTarget = -1;
    }

    /** Batalkan fade + volume penuh + tidak ada fade-in tertunda. */
    private void cancelFadeRestore() {
        cancelFade();
        fadeInPending = false;
        applyVolume(1f);
    }

    /**
     * Pantau ujung lagu tiap 150ms selagi prepared: mulai
     * fade-out tepat crossfadeMs sebelum habis, hanya bila
     * memang ada lagu berikut (antrean/repeat-all/autoplay)
     * dan bukan repeat-one. Durasi memakai durationMs()
     * yang sudah menghormati metadata untuk file ADTS.
     */
    private void startCrossfadeTicker() {
        if (crossfadeTicker != null) return;
        crossfadeTicker = new Runnable() {
            @Override public void run() {
                if (player == null || !prepared) {
                    crossfadeTicker = null;
                    return;
                }
                try {
                    int cfMs = AudioFx.crossfadeMs(PlayerService.this);
                    if (cfMs > 0 && playing && !buffering
                            && fadeRunnable == null
                            && !manualFadePending && repeat != 2
                            && (hasNext() || repeat == 1 || autoplay)) {
                        int dur = durationMs();
                        int remaining = dur - positionMs();
                        if (dur > cfMs + 2000 && remaining > 300
                                && remaining <= cfMs) {
                            startFade(currentVolume, 0f,
                                    remaining, null);
                        }
                    }
                } catch (Throwable ignored) {}
                main.postDelayed(this, 150);
            }
        };
        main.postDelayed(crossfadeTicker, 150);
    }

    private void stopCrossfadeTicker() {
        if (crossfadeTicker != null) {
            main.removeCallbacks(crossfadeTicker);
            crossfadeTicker = null;
        }
    }

    public void stopAndClear() {
        stopped = true;
        waitingForRadio = false;
        queueGeneration++;
        loadGeneration++;
        resolveSeq++;
        cancelResolveWatchdog();
        cancelSleepTimer();
        sleepTimerUserCancelled = false;
        // Unduhan cache (HLS/progressive/prefetch segmen)
        // dibatalkan: generasi naik + koneksi aktif diputus.
        // Unduhan offline pengguna tidak ikut dibatalkan.
        cacheDownloadGeneration++;
        for (HttpURLConnection c
                : new ArrayList<>(activeCacheConns)) {
            try { c.disconnect(); } catch (Throwable ignored) {}
        }
        activeCacheConns.clear();
        releasePlayer();
        playing = false;
        buffering = false;
        wantPlay = false;
        resumeOnFocusGain = false;
        duckFactor = 1f;
        synchronized (queue) {
            queue.clear();
            index = -1;
            queueVersion++;
        }
        history.clear();
        currentVideoId = "";
        currentLocalFile = null;
        artwork = null;
        artworkFor = "";
        NativeData.savePlayerState(this, null, true);
        abandonFocus();
        emit("queue");
        emit("stopped");
        NotificationManager nm =
                getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_ID);
        stopForeground(true);
        stopSelf();
    }

    /** Bersihkan cache memori service (Audit29 hook). */
    public void clearMemoryCaches() {
        synchronized (cacheLock) {
            streamCache.clear();
        }
        artwork = null;
        artworkFor = "";
    }

    /** Keep lastKnownPosMs fresh even when no UI is polling
     *  (screen locked / player closed), so the completion
     *  guard knows where the song really stopped. */
    private void startPosTicker() {
        if (posTickerRunning) return;
        posTickerRunning = true;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                if (player == null || !prepared) {
                    posTickerRunning = false;
                    return;
                }
                try {
                    int pos = player.getCurrentPosition();
                    if (player.isPlaying() && pos > 0) {
                        lastKnownPosMs = pos;
                    }
                    // Detik dengar statistik diakumulasi dari
                    // service juga (pemutar saja/layar terkunci);
                    // state bersama NativeData mencegah dobel
                    // dengan poll Main/Detail.
                    InnerTube.Song cur = currentSong();
                    NativeData.observePlayback(PlayerService.this,
                            cur == null ? null
                                    : cur.toJson().toString(),
                            playing && player.isPlaying(), pos);
                    if (++posSaveTicks >= 10) {
                        posSaveTicks = 0;
                        savePlayerState(false);
                    }
                } catch (Exception ignored) {}
                main.postDelayed(this, 500);
            }
        }, 500);
    }

    private void releasePlayer() {
        waitingSeekStart = false;
        // Subset B: fade/ticker berhenti bersama pemutar ini;
        // fadeInPending SENGAJA dipertahankan supaya lagu
        // berikut tetap fade-in, dan EQ sesi lama dilepas
        // sebelum sesi baru ditempeli di startPlayerInternal.
        cancelFade();
        stopCrossfadeTicker();
        AudioFx.release();
        if (hlsWatchdog != null) {
            main.removeCallbacks(hlsWatchdog);
            hlsWatchdog = null;
        }
        if (currentDataSource != null) {
            try { currentDataSource.close(); } catch (Throwable ignored) {}
            currentDataSource = null;
        }
        cancelWatchdog();
        startToken++;
        if (player != null) {
            try { player.reset(); } catch (Exception ignored) {}
            try { player.release(); } catch (Exception ignored) {}
            player = null;
        }
        prepared = false;
    }

    /** Autoplay: keep the queue topped up with radio songs. */
    private void maybeExtendRadio() {
        if (!autoplay || radioFetchInFlight || stopped) return;
        if (AudioFx.isOfflineMode(this)) return;
        final InnerTube.Song cur = currentSong();
        if (cur == null) return;
        int remaining;
        synchronized (queue) { remaining = queue.size() - 1 - index; }
        // Hemat data seluler: radio hanya saat benar-benar
        // di ujung, bukan menimbun 3 lagu di muka.
        int threshold = AudioFx.dataSaverOnMobile(this) ? 0 : 3;
        if (remaining > threshold && !waitingForRadio) return;
        final int gen = queueGeneration;
        final String seedId = cur.videoId;
        radioFetchInFlight = true;
        io.execute(() -> {
            List<InnerTube.Song> radio = InnerTube.radioQueue(seedId);
            main.post(() -> {
                radioFetchInFlight = false;
                // Audit14: radio lama tidak menempel antrean
                // baru / autoplay yang sudah dimatikan /
                // sesudah stop.
                if (gen != queueGeneration || stopped
                        || !autoplay) {
                    return;
                }
                if (radio == null || radio.isEmpty()) {
                    if (waitingForRadio
                            && waitingRadioGeneration == gen) {
                        waitingForRadio = false;
                        playing = false;
                        updateSessionAndNotification();
                        emit("state");
                    }
                    return;
                }
                boolean changed = false;
                synchronized (queue) {
                    Set<String> seen = new HashSet<>();
                    for (InnerTube.Song q : queue) {
                        seen.add(q.videoId);
                    }
                    for (InnerTube.Song r : radio) {
                        if (r != null && !r.videoId.isEmpty()
                                && seen.add(r.videoId)) {
                            queue.add(r);
                            changed = true;
                        }
                    }
                    if (changed) queueVersion++;
                }
                emit("queue");
                savePlayerState(false);
                // P20: lagu habis selagi radio terbang ->
                // kedatangan radio melanjutkan putar, asal
                // pengguna tidak jeda/stop/mematikan autoplay.
                if (waitingForRadio
                        && waitingRadioGeneration == gen
                        && wantPlay && !playing && hasNext()) {
                    waitingForRadio = false;
                    next(false);
                    return;
                }
                preloadNext();
            });
        });
    }

    // ---- audio focus -----------------------------------------------------------

    private boolean requestFocus() {
        if (focusRequest == null) {
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(change -> {
                        if (change == AudioManager.AUDIOFOCUS_LOSS) {
                            resumeOnFocusGain = false;
                            duckFactor = 1f;
                            pauseInternal();
                        } else if (change
                                == AudioManager
                                        .AUDIOFOCUS_LOSS_TRANSIENT) {
                            // Ingat niat putar SEBELUM jeda;
                            // pause manual sesudah ini
                            // membatalkan resume (pause()).
                            boolean wasPlaying = playing || wantPlay;
                            pauseInternal();
                            resumeOnFocusGain = wasPlaying;
                            wantPlay = wasPlaying;
                        } else if (change == AudioManager
                                .AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                            duckFactor = 0.3f;
                            applyVolume(currentVolume);
                        } else if (change
                                == AudioManager.AUDIOFOCUS_GAIN) {
                            if (duckFactor != 1f) {
                                duckFactor = 1f;
                                applyVolume(currentVolume);
                            }
                            if (resumeOnFocusGain && !stopped) {
                                resumeOnFocusGain = false;
                                play();
                            }
                        }
                    })
                    .build();
        }
        int result = audioManager.requestAudioFocus(focusRequest);
        if (result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
            // Fokus datang belakangan: resume saat GAIN,
            // kecuali pengguna jeda manual di antaranya.
            resumeOnFocusGain = wantPlay;
            return false;
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest);
    }

    // ---- session + notification ------------------------------------------------

    private void createChannel() {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Pemutaran musik", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Kontrol lagu yang sedang diputar");
        ch.setShowBadge(false);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private PendingIntent actionIntent(String action, int code) {
        Intent i = new Intent(this, PlayerService.class).setAction(action);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification buildNotification() {
        InnerTube.Song song = currentSong();
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(song == null ? "WaveBeat" : song.title)
                .setContentText(song == null ? "" : song.artist)
                .setContentIntent(content)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_previous, "Sebelumnya",
                        actionIntent(ACTION_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(
                        playing ? android.R.drawable.ic_media_pause
                                : android.R.drawable.ic_media_play,
                        playing ? "Jeda" : "Putar",
                        actionIntent(ACTION_TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_next, "Berikutnya",
                        actionIntent(ACTION_NEXT, 3)).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session == null ? null : session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (artwork != null && song != null && song.videoId.equals(artworkFor)) {
            b.setLargeIcon(artwork);
        }
        return b.build();
    }

    private void updateSessionAndNotification() {
        // Callback telat sesudah stop/antrean kosong tidak
        // memunculkan notifikasi lagi (Audit26/28).
        if (stopped || currentSong() == null) {
            NotificationManager nm0 =
                    getSystemService(NotificationManager.class);
            if (nm0 != null) nm0.cancel(NOTIF_ID);
            return;
        }
        InnerTube.Song song = currentSong();
        if (session != null) {
            MediaMetadata.Builder md = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,
                            song == null ? "WaveBeat" : song.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,
                            song == null ? "" : song.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM,
                            song == null ? "" : song.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs());
            if (artwork != null && song != null && song.videoId.equals(artworkFor)) {
                md.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork);
            }
            session.setMetadata(md.build());
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
                    | PlaybackState.ACTION_STOP;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(buffering ? PlaybackState.STATE_BUFFERING
                                    : playing ? PlaybackState.STATE_PLAYING
                                    : PlaybackState.STATE_PAUSED,
                            positionMs(), playing ? 1f : 0f)
                    .build());
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        fetchArtwork(song);
    }

    private void fetchArtwork(InnerTube.Song song) {
        if (song == null || song.thumbnail == null || song.thumbnail.isEmpty()) return;
        if (song.videoId.equals(artworkFor)) return;
        // Offline: tidak ada fetch jaringan sama sekali.
        if (AudioFx.isOfflineMode(this)) return;
        final String vid = song.videoId;
        String size = AudioFx.dataSaverOnMobile(this)
                ? "=w256-h256" : "=w512-h512";
        final String url = song.thumbnail.replaceAll(
                "=w\\d+-h\\d+", size);
        io.execute(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                try (InputStream in = c.getInputStream()) {
                    Bitmap bmp = BitmapFactory.decodeStream(in);
                    if (bmp != null) {
                        main.post(() -> {
                            if (stopped
                                    || !vid.equals(currentVideoId)) {
                                return;
                            }
                            artwork = bmp;
                            artworkFor = vid;
                            updateSessionAndNotification();
                        });
                    }
                }
                c.disconnect();
            } catch (Exception ignored) {}
        });
    }

    @Override
    public void onDestroy() {
        InnerTube.lateMusicListener = null;
        stopped = true;
        waitingForRadio = false;
        cacheDownloadGeneration++;
        for (HttpURLConnection c
                : new ArrayList<>(activeCacheConns)) {
            try { c.disconnect(); } catch (Throwable ignored) {}
        }
        activeCacheConns.clear();
        cancelSleepTimer();
        cancelResolveWatchdog();
        cancelWatchdog();
        stopCrossfadeTicker();
        cancelFade();
        main.removeCallbacksAndMessages(null);
        releasePlayer();
        io.shutdownNow();
        resolveIo.shutdownNow();
        preloadIo.shutdownNow();
        hlsIo.shutdownNow();
        if (session != null) { session.setActive(false); session.release(); }
        if (noisyReceiver != null) {
            try { unregisterReceiver(noisyReceiver); } catch (Exception ignored) {}
        }
        abandonFocus();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    public IBinder onBind(Intent intent) { return null; }

    // ---- state export for the JS bridge ----------------------------------------

    public static String stateJson() {
        try {
            JSONObject o = new JSONObject();
            InnerTube.Song s = currentSong();
            o.put("playing", playing);
            o.put("buffering", buffering);
            o.put("positionMs", positionMs());
            o.put("durationMs", durationMs());
            o.put("index", index);
            o.put("queueLength", queue.size());
            o.put("queueVersion", queueVersion);
            o.put("shuffle", shuffle);
            o.put("repeat", repeat);
            o.put("autoplay", autoplay);
            o.put("error", lastError);
            o.put("song", s == null ? JSONObject.NULL : s.toJson());
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    public static String queueJson() {
        JSONArray a = new JSONArray();
        synchronized (queue) {
            for (InnerTube.Song s : queue) a.put(s.toJson());
        }
        return a.toString();
    }

    /**
     * Bounded-range byte source for googlevideo URLs. MediaPlayer
     * reads/seeks through readAt; each miss fetches one 512KiB chunk
     * with an explicit Range header (the only shape googlevideo
     * reliably serves), cached LRU.
     *
     * v1.0.10 (Denny: every song played about half, then skipped):
     * VM probe 2026-12-16 showed signed-out googlevideo URLs serve
     * only roughly the first 1MiB — range requests past that return
     * 403 (fresh URL, chunk at end requested first: still 403;
     * chunk at 0: 206). So one URL cannot be trusted for a whole
     * song. This source therefore holds a POOL of candidate URLs
     * for the same format (same itag, near-identical length, from
     * different clients — authenticated MUSIC clients first) and
     * fetches each chunk from whichever URL still serves it,
     * remembering URLs that refused. If every pooled URL refuses,
     * it re-resolves fresh URLs (bounded) and retries the chunk.
     * Short reads are assembled to the exact chunk size or treated
     * as failure — never surfaced as a premature EOF.
     */
    static class ChunkedDataSource extends MediaDataSource {
        private static final int CHUNK = 512 * 1024;
        // v1.1.0: bounded harder — 6 refreshes x a full client
        // race each, inside a blocking readAt, was minutes of
        // spinner. 3 refreshes, at most 4 pooled URLs per chunk.
        private static final int MAX_REFRESHES = 3;
        private static final int MAX_URL_TRIES_PER_CHUNK = 4;

        interface Refresher {
            /** Blocking fresh-candidate resolve; may return null. */
            List<InnerTube.Stream> refresh();
        }

        private final List<InnerTube.Stream> pool = new ArrayList<>();
        private final Set<String> badUrls = new HashSet<>();
        private final String videoId;
        private final String cookie;
        private final boolean authAvailable;
        private final boolean dataSaver;
        private final Refresher refresher;
        private final long length;
        private final int itag;
        private int goodIdx = 0;
        private int refreshes = 0;
        // v1.1.1: at most one refresh is spent on the preview wall;
        // fresh signed-out URLs wall at the same offset, so more
        // refreshes only lengthen the stall before the skip.
        private int wallRefreshes = 0;
        private final LinkedHashMap<Long, byte[]> chunks =
                new LinkedHashMap<>(16, 0.75f, true);
        private volatile boolean closed = false;
        // v1.1.0: fetch lock is separate from close(). Before,
        // readAt and close() shared this object's monitor, so
        // releasePlayer() on the MAIN thread blocked behind an
        // in-flight chunk fetch (up to the read timeout, times
        // pool URLs, times refreshes) — the whole UI froze
        // ("macet") on every skip/retry. close() now only flips
        // the flag and disconnects the active connection.
        private final Object fetchLock = new Object();
        private volatile HttpURLConnection activeConn;
        private volatile long maxServedEnd = 0;
        private final java.util.concurrent.ExecutorService prefetchIo =
                Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "chunk-prefetch");
                    t.setDaemon(true);
                    return t;
                });

        /** Fraction of the file actually served to MediaPlayer. */
        float servedFraction() {
            return length <= 0 ? 1f
                    : Math.min(1f, maxServedEnd / (float) length);
        }

        ChunkedDataSource(String videoId, InnerTube.Stream primary,
                          List<InnerTube.Stream> candidates,
                          String cookie, boolean authAvailable,
                          boolean dataSaver,
                          Refresher refresher) {
            this.videoId = videoId == null ? "" : videoId;
            this.cookie = cookie;
            this.authAvailable = authAvailable;
            this.dataSaver = dataSaver;
            this.refresher = refresher;
            this.length = primary.contentLength;
            this.itag = primary.itag;
            addToPool(primary, false);
            if (candidates != null) {
                for (InnerTube.Stream st : candidates) {
                    addToPool(st, false);
                }
            }
        }

        /** Same format only: bytes must line up across URLs. */
        private boolean addToPool(InnerTube.Stream st, boolean front) {
            if (st == null || st.url == null || st.url.isEmpty()) {
                return false;
            }
            if (st.mime != null && st.mime.contains("mpegURL")) {
                return false;
            }
            if (st.itag != itag) return false;
            if (st.contentLength > 0
                    && Math.abs(st.contentLength - length) > 8192) {
                return false;
            }
            for (InnerTube.Stream existing : pool) {
                if (existing.url.equals(st.url)) return false;
            }
            if (front) pool.add(0, st);
            else pool.add(st);
            return true;
        }

        /**
         * v1.1.1 late MUSIC URL into the live pool, at the front
         * and as the next URL tried, so playback switches to MUSIC
         * before the signed-out preview wall. Thread-safe against
         * chunk fetches via fetchLock. False on format mismatch.
         */
        boolean injectLate(InnerTube.Stream st) {
            synchronized (fetchLock) {
                if (closed) return false;
                if (!addToPool(st, true)) return false;
                badUrls.remove(st.url);
                goodIdx = 0;
                return true;
            }
        }

        private boolean hasUntriedAuthMusic() {
            for (InnerTube.Stream st : pool) {
                if (st.authenticatedMusic
                        && !badUrls.contains(st.url)) return true;
            }
            return false;
        }

        @Override
        public int readAt(long position, byte[] buffer,
                          int offset, int size) throws IOException {
            if (closed) throw new IOException("closed");
            if (position >= length) return -1;
            int want = (int) Math.min(size, length - position);
            int done = 0;
            long lastChunk = -1;
            while (done < want) {
                long pos = position + done;
                long chunkIndex = pos / CHUNK;
                byte[] chunk = chunk(chunkIndex);
                lastChunk = chunkIndex;
                int inChunk = (int) (pos - chunkIndex * CHUNK);
                int avail = chunk.length - inChunk;
                if (avail <= 0) {
                    // Never report EOF mid-file: that is exactly the
                    // half-song completion Denny heard.
                    throw new IOException("short chunk at " + pos);
                }
                int n = Math.min(avail, want - done);
                System.arraycopy(chunk, inChunk, buffer, offset + done, n);
                done += n;
            }
            if (position + done > maxServedEnd) {
                maxServedEnd = position + done;
            }
            prefetch(lastChunk + 1);
            // Hemat data seluler: satu chunk di muka saja.
            if (!dataSaver) {
                prefetch(lastChunk + 2); // v1.1.3: deeper warm-up
            }
            return done;
        }

        /** Warm the next chunk so playback never waits on a fetch. */
        private void prefetch(final long index) {
            if (closed || index < 0 || index * CHUNK >= length) return;
            synchronized (fetchLock) {
                if (chunks.containsKey(index)) return;
            }
            try {
                prefetchIo.execute(() -> {
                    if (closed) return;
                    try { chunk(index); } catch (Throwable ignored) {}
                });
            } catch (Throwable ignored) {}
        }

        private byte[] chunk(long index) throws IOException {
            synchronized (fetchLock) {
                return chunkLocked(index);
            }
        }

        private byte[] chunkLocked(long index) throws IOException {
            byte[] hit = chunks.get(index);
            if (hit != null) return hit;
            if (closed) throw new IOException("closed");
            long start = index * CHUNK;
            long end = Math.min(length - 1, start + CHUNK - 1);
            // v1.1.1 preview-wall fail-fast. Proven 2026-12-16:
            // signed-out URLs without poToken serve only roughly
            // the first 30% then 403 (Prince Ali itag140 wall
            // ~1MiB/~63s), and each 403 took ~6.2s against a 6s
            // read timeout. Cycling every signed-out pool URL and
            // several refreshes therefore stalled for tens of
            // seconds at the same wall. Now: a 403 (or the shorter
            // wall timeout below) on a chunk starting beyond 25%
            // from a signed-out, no-pot URL stops signed-out
            // cycling immediately. An untried authenticated MUSIC
            // URL is still tried first; otherwise at most ONE
            // refresh is spent (only when a sign-in session exists
            // that could yield MUSIC URLs), and the error then
            // surfaces quickly to handleStreamError/alternate/skip.
            // URLs with pot= or MUSIC auth are exempt: they may
            // legitimately serve the full file.
            boolean wallZone = length > 0 && start > length / 4;
            IOException last = null;
            boolean wallFail = false;
            for (int round = 0; round < 2; round++) {
                // Try order: authenticated MUSIC first in the wall
                // zone, otherwise from the last URL that worked.
                List<Integer> order = new ArrayList<>();
                for (int k = 0; k < pool.size(); k++) {
                    order.add((goodIdx + k) % pool.size());
                }
                if (wallZone) {
                    order.sort((a, b) -> Boolean.compare(
                            pool.get(b).authenticatedMusic,
                            pool.get(a).authenticatedMusic));
                }
                int tries = 0;
                for (int idx : order) {
                    if (tries >= MAX_URL_TRIES_PER_CHUNK) break;
                    InnerTube.Stream st = pool.get(idx);
                    if (badUrls.contains(st.url)) continue;
                    boolean wallProne = wallZone
                            && !st.authenticatedMusic && !st.hasPot;
                    if (wallFail && wallProne) continue;
                    tries++;
                    // Shorter read timeout where a slow 403 is the
                    // expected answer (wall-prone signed-out) and
                    // for later pool attempts; first/early/auth
                    // fetches keep 6s for slow 4G. Read timeout is
                    // inactivity, not total transfer time.
                    int readTimeoutMs = wallProne ? 3500
                            : tries > 1 ? 4000 : 6000;
                    try {
                        byte[] bytes = fetchExact(st, start, end,
                                readTimeoutMs);
                        goodIdx = idx;
                        chunks.put(index, bytes);
                        while (chunks.size() > 14) {
                            Iterator<Long> it = chunks.keySet().iterator();
                            it.next();
                            it.remove();
                        }
                        return bytes;
                    } catch (IOException e) {
                        last = e;
                        badUrls.add(st.url);
                        boolean is403 = e.getMessage() != null
                                && e.getMessage().startsWith("HTTP 403");
                        boolean isTimeout = e instanceof
                                java.net.SocketTimeoutException;
                        if (is403 || isTimeout) {
                            InnerTube.noteChunk403(videoId, start,
                                    length, st.clientName,
                                    st.authenticatedMusic,
                                    is403 ? "403" : "timeout dinding");
                        }
                        if (wallZone && (is403 || isTimeout)
                                && (wallProne || st.authenticatedMusic)) {
                            wallFail = true;
                            // MUSIC auth walled too, or no MUSIC
                            // left to try: stop cycling now.
                            if (st.authenticatedMusic
                                    || !hasUntriedAuthMusic()) {
                                break;
                            }
                        }
                    }
                }
                boolean canRefresh = refresher != null && !closed
                        && (wallFail
                                ? wallRefreshes < 1 && authAvailable
                                : refreshes < MAX_REFRESHES);
                if (round == 0 && canRefresh) {
                    refreshes++;
                    if (wallFail) wallRefreshes++;
                    List<InnerTube.Stream> fresh = null;
                    try { fresh = refresher.refresh(); }
                    catch (Throwable ignored) {}
                    if (fresh != null && !fresh.isEmpty()) {
                        int before = pool.size();
                        for (InnerTube.Stream st : fresh) {
                            addToPool(st, false);
                        }
                        if (pool.size() > before) {
                            // Fresh signed-out URLs wall at the
                            // same offset: only retry the chunk
                            // if MUSIC auth actually arrived.
                            if (wallFail && !hasUntriedAuthMusic()) {
                                break;
                            }
                            continue;
                        }
                    }
                }
                break;
            }
            throw last == null ? new IOException("chunk failed") : last;
        }

        /**
         * Fetch exactly [start, end] from one URL, assembling short
         * responses with follow-up sub-range requests. A response
         * that cannot be completed is an IOException, never a
         * silently truncated chunk.
         */
        private byte[] fetchExact(InnerTube.Stream st, long start, long end,
                                  int readTimeoutMs) throws IOException {
            int want = (int) (end - start + 1);
            ByteArrayOutputStream out = new ByteArrayOutputStream(want);
            long pos = start;
            int stalls = 0;
            while (pos <= end) {
                byte[] part = fetchRange(st, pos, end, readTimeoutMs);
                if (part.length == 0) {
                    if (++stalls > 2) throw new IOException("empty range");
                    continue;
                }
                int take = (int) Math.min(part.length, end - pos + 1);
                out.write(part, 0, take);
                pos += take;
            }
            byte[] bytes = out.toByteArray();
            if (bytes.length != want) {
                throw new IOException("short chunk " + bytes.length
                        + "/" + want);
            }
            return bytes;
        }

        private byte[] fetchRange(InnerTube.Stream st, long start, long end,
                                  int readTimeoutMs) throws IOException {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(st.url).openConnection();
                activeConn = c;
                c.setConnectTimeout(3000);
                c.setReadTimeout(readTimeoutMs);
                String ua = st.userAgent == null || st.userAgent.isEmpty()
                        ? "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L) gzip"
                        : st.userAgent;
                c.setRequestProperty("User-Agent", ua);
                // Web cookie only to MUSIC-client URLs (native
                // clients reject it, v1.0.6 album bug).
                if (cookie != null && !cookie.isEmpty()
                        && st.clientName != null
                        && st.clientName.contains("MUSIC")) {
                    c.setRequestProperty("Cookie", cookie);
                }
                c.setRequestProperty("Range", "bytes=" + start + "-" + end);
                int status = c.getResponseCode();
                if (status != 206 && status != 200) {
                    throw new IOException("HTTP " + status);
                }
                try (InputStream in = c.getInputStream()) {
                    // Stream only the bytes we need: a 200 means the
                    // server ignored Range, so skip to start and
                    // stop at end instead of downloading the whole
                    // file for every chunk (v1.1.0).
                    long skip = status == 200 ? start : 0;
                    byte[] buf = new byte[32768];
                    while (skip > 0) {
                        int n = in.read(buf, 0,
                                (int) Math.min(buf.length, skip));
                        if (n <= 0) break;
                        skip -= n;
                    }
                    int want = (int) (end - start + 1);
                    ByteArrayOutputStream out =
                            new ByteArrayOutputStream(want);
                    int n;
                    while (out.size() < want
                            && (n = in.read(buf, 0, Math.min(buf.length,
                                    want - out.size()))) > 0) {
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                }
            } finally {
                if (activeConn == c) activeConn = null;
                if (c != null) c.disconnect();
            }
        }

        @Override
        public long getSize() { return length; }

        @Override
        public void close() {
            // Never blocks: flip the flag, kill the in-flight
            // fetch, stop prefetching. The read thread wakes with
            // an IOException on a player that is already gone.
            closed = true;
            HttpURLConnection c = activeConn;
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) {}
            }
            try { prefetchIo.shutdownNow(); } catch (Throwable ignored) {}
        }
    }
}
