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
import java.util.Collections;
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
    public static final String ACTION_PLAY = "com.denny.music.PLAY";
    public static final String ACTION_PAUSE = "com.denny.music.PAUSE";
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
    private volatile ChunkedDataSource currentDataSource;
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
    // Beta v1.29.30: target preload lagu berikutnya. Generasi
    // naik tiap target berganti supaya tugas antre lama yang
    // belum jalan dibatalkan, bukan menahan target baru di
    // belakang resolve/unduhan lagu basi. Unduhan file lagu
    // berikut jalan di hlsIo, bukan preloadIo, jadi resolve
    // target berikutnya tidak menunggu unduhan selesai.
    private volatile int preloadGeneration = 0;
    private volatile String preloadTargetVideoId = "";
    private final Set<String> preloadInFlight =
            Collections.synchronizedSet(new HashSet<>());
    // v1.2.5: HLS segment downloads (current song + next prefetch).
    private final ExecutorService hlsIo = Executors.newFixedThreadPool(4, r -> {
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
    // v1.21: forward-history (Prev lalu Next kembali),
    // kantong acak adil (tanpa pengulangan sampai habis),
    // semua diakses di bawah lock queue yang sama.
    private final ArrayDeque<Integer> forwardHistory =
            new ArrayDeque<>();
    private final List<Integer> shuffleBag = new ArrayList<>();
    private final Random random = new Random();
    private int consecutiveFailures = 0;
    private boolean everStartedForLoad = false;
    private boolean endedAtQueueEnd = false;
    private String lastAuthSig = null;
    private boolean radioRetryPending = false;
    private String radioSeedInFlight = "";
    // Statistik: play baru dicatat sesudah benar-benar
    // didengar >=8 detik; skip cepat tidak dihitung play.
    private long statsDueAtMs = 0;
    private long statsRecordedSession = -1;
    private Runnable statsRunnable;
    private final ExecutorService stateIo =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "player-state");
                t.setDaemon(true);
                return t;
            });
    private Runnable stateSaveQueued;
    private final Map<String, Boolean> cacheValidMemo =
            new LinkedHashMap<>(64, 0.75f, true);
    private boolean manualFadeFromHistory = false;
    private int manualFadeFrom = -1;
    private InnerTube.Song manualFadeSong = null;
    private boolean sleepTimerFiring = false;
    // Lagu "Putar berikutnya" eksplisit: menang atas
    // Acak/Ulangi lagu sekali (sapuan8 C1).
    private final ArrayDeque<InnerTube.Song> playNextSongs =
            new ArrayDeque<>();
    private long sleepTimerPendingMs = 0;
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
    private volatile String currentVideoId = "";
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
    // v1.29.26: lagu asal sebelum swap audio/alternatif,
    // untuk snapshot diagnostik kegagalan (InnerTube.
    // capturePlaybackFailure). Dipertahankan melewati
    // loadAndPlay hasil swap/alternatif saja; muat lagu
    // lain mengosongkannya.
    private InnerTube.Song failureOriginSong = null;
    private boolean preserveFailureOrigin = false;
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
            remapDeque(forwardHistory, -1, -1, 0, queue.size());
            shuffleBag.removeIf(v -> v == null || v < 0
                    || v >= queue.size() || v == index);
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

    /** Remap satu deque indeks sesudah mutasi antrean.
     *  Caller memegang lock queue. dropAt = indeks yang
     *  dihapus (-1 = tidak ada), shiftFrom/shiftBy untuk
     *  sisipan, keepBelow untuk potong ekor. */
    private static void remapDeque(ArrayDeque<Integer> dq,
            int dropAt, int shiftFrom, int shiftBy,
            int keepBelow) {
        List<Integer> out = new ArrayList<>();
        for (Integer h : dq) {
            if (h == null || h == dropAt) continue;
            int v = h;
            if (shiftFrom >= 0 && v >= shiftFrom) v += shiftBy;
            if (dropAt >= 0 && v > dropAt) v--;
            if (keepBelow >= 0 && v >= keepBelow) continue;
            if (v < 0) continue;
            if (!out.isEmpty() && out.get(out.size() - 1) == v) {
                continue;
            }
            out.add(v);
            if (out.size() >= 100) break;
        }
        dq.clear();
        for (Integer v : out) dq.addLast(v);
    }

    private void remapAllDeques(int dropAt, int shiftFrom,
            int shiftBy, int keepBelow) {
        remapDeque(history, dropAt, shiftFrom, shiftBy, keepBelow);
        remapDeque(forwardHistory, dropAt, shiftFrom, shiftBy,
                keepBelow);
        List<Integer> bag = new ArrayList<>();
        for (Integer h : shuffleBag) {
            if (h == null || h == dropAt) continue;
            int v = h;
            if (shiftFrom >= 0 && v >= shiftFrom) v += shiftBy;
            if (dropAt >= 0 && v > dropAt) v--;
            if (keepBelow >= 0 && v >= keepBelow) continue;
            if (v >= 0 && v != index && !bag.contains(v)) {
                bag.add(v);
            }
        }
        shuffleBag.clear();
        shuffleBag.addAll(bag);
        if (manualFadeTarget >= 0) {
            if (manualFadeTarget == dropAt) {
                manualFadeTarget = -1;
                manualFadeSong = null;
            } else {
                if (shiftFrom >= 0
                        && manualFadeTarget >= shiftFrom) {
                    manualFadeTarget += shiftBy;
                }
                if (dropAt >= 0 && manualFadeTarget > dropAt) {
                    manualFadeTarget--;
                }
            }
        }
    }

    /** Bangun kantong acak: permutasi semua indeks selain
     *  lagu sekarang. Caller memegang lock queue. */
    private void refillShuffleBagLocked() {
        shuffleBag.clear();
        for (int i = 0; i < queue.size(); i++) {
            if (i != index) shuffleBag.add(i);
        }
        Collections.shuffle(shuffleBag, random);
        // Hindari lagu yang baru saja bunyi (history head)
        // langsung terpilih lagi sesudah kantong diisi ulang.
        if (shuffleBag.size() > 1 && !history.isEmpty()
                && shuffleBag.get(0).equals(history.peek())) {
            Collections.swap(shuffleBag, 0,
                    shuffleBag.size() - 1);
        }
    }

    /** Target acak berikutnya (adil, tanpa ulang sampai
     *  kantong habis), atau -1. Caller memegang lock queue;
     *  consume=false hanya mengintip untuk preload. */
    private int shuffleTargetLocked(boolean consume) {
        if (queue.size() <= 1) return -1;
        shuffleBag.removeIf(v -> v == null || v < 0
                || v >= queue.size() || v == index);
        if (shuffleBag.isEmpty()) refillShuffleBagLocked();
        if (shuffleBag.isEmpty()) return -1;
        return consume ? shuffleBag.remove(0)
                : shuffleBag.get(0);
    }

    /** Pangkas lagu yang sudah jauh lewat supaya antrean
     *  radio/autoplay tidak tumbuh tanpa batas dan
     *  serialisasi state tetap ringan. Indeks/history/
     *  forward/bag di-remap; lagu sekarang tidak berubah. */
    private void pruneQueueBehind() {
        synchronized (queue) {
            if (queue.size() <= 600 || index <= 300) return;
            int drop = index - 100;
            queue.subList(0, drop).clear();
            index -= drop;
            remapDeque(history, -1, 0, -drop, -1);
            remapDeque(forwardHistory, -1, 0, -drop, -1);
            List<Integer> bag = new ArrayList<>();
            for (Integer h : shuffleBag) {
                int v = h - drop;
                if (v >= 0 && v != index && !bag.contains(v)) {
                    bag.add(v);
                }
            }
            shuffleBag.clear();
            shuffleBag.addAll(bag);
            if (manualFadeTarget >= 0) {
                manualFadeTarget -= drop;
                if (manualFadeTarget < 0) {
                    manualFadeTarget = -1;
                    manualFadeSong = null;
                }
            }
            queueVersion++;
        }
        emit("queue");
    }

    /**
     * Hapus satu item antrean dengan remap index+history
     * (Audit15). UI antrean WAJIB memakai ini / moveQueueItem,
     * bukan queue.remove langsung. Menghapus lagu sekarang
     * melanjutkan ke lagu berikut di indeks yang sama
     * (v1.21 B2), bukan membiarkan audio lama bunyi dengan
     * metadata lagu lain.
     */
    public static boolean removeQueueItem(int at) {
        boolean removedCurrent = false;
        boolean nowEmpty = false;
        int newIndex = -1;
        synchronized (queue) {
            if (at < 0 || at >= queue.size()) return false;
            removedCurrent = at == index;
            queue.remove(at);
            if (queue.isEmpty()) {
                index = -1;
                nowEmpty = true;
            } else if (at < index) {
                index--;
            } else if (at == index && index >= queue.size()) {
                index = queue.size() - 1;
            }
            newIndex = index;
            PlayerService s = instance;
            if (s != null) s.remapAllDeques(at, -1, 0, -1);
        }
        notifyQueueChanged();
        // v1.21 (B2): menghapus lagu yang sedang bunyi tidak
        // boleh memisahkan audio dari metadata/notifikasi:
        // lanjut ke lagu yang kini di indeks itu (atau
        // berhenti bersih bila antrean habis), niat
        // putar/jeda pengguna dipertahankan.
        PlayerService s = instance;
        if (s != null && removedCurrent) {
            final boolean emptyF = nowEmpty;
            final int indexF = newIndex;
            s.main.post(() -> {
                if (emptyF) {
                    s.stopAndClear();
                } else if (indexF >= 0) {
                    s.pendingSeekMs = 0;
                    s.loadAndPlay(indexF);
                }
            });
        }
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
            if (s != null) s.remapAllDeques(-1, -1, 0, keep);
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
            if (s != null) {
                remapMoveDeque(s.history, from, to);
                remapMoveDeque(s.forwardHistory, from, to);
                for (int i = 0; i < s.shuffleBag.size(); i++) {
                    s.shuffleBag.set(i, adjustIndexAfterMove(
                            s.shuffleBag.get(i), from, to));
                }
                s.shuffleBag.removeIf(v -> v == index);
                if (s.manualFadeTarget >= 0) {
                    s.manualFadeTarget = adjustIndexAfterMove(
                            s.manualFadeTarget, from, to);
                }
            }
        }
        notifyQueueChanged();
        return true;
    }

    private static void remapMoveDeque(ArrayDeque<Integer> dq,
            int from, int to) {
        List<Integer> out = new ArrayList<>();
        for (Integer h : dq) {
            int v = adjustIndexAfterMove(h, from, to);
            if (!out.isEmpty() && out.get(out.size() - 1) == v) {
                continue;
            }
            out.add(v);
        }
        dq.clear();
        for (Integer v : out) dq.addLast(v);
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
        synchronized (queue) {
            if (shuffleMode != shuffle) {
                shuffle = shuffleMode;
                PlayerService svc0 = instance;
                if (svc0 != null) {
                    svc0.shuffleBag.clear();
                    if (shuffleMode) {
                        svc0.refillShuffleBagLocked();
                    }
                }
            }
            repeat = Math.max(0, Math.min(2, repeatMode));
            autoplay = autoplayMode;
        }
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
                // Autoplay dinyalakan sesudah antrean habis:
                // lanjutkan radio, bukan diam (B7). Hanya
                // bila niat putar masih hidup.
                if (autoplayMode && s.wantPlay && !s.playing
                        && !s.buffering && !s.stopped
                        && s.currentSong() != null
                        && !s.hasNext() && repeat == 0
                        && !shuffle) {
                    s.waitingForRadio = true;
                    s.waitingRadioGeneration = s.queueGeneration;
                    s.cancelFadeRestore();
                }
                s.maybeExtendRadio();
                s.preloadNext();
                s.updateSessionAndNotification();
            });
        }
    }

    /** Toggle atomik dari keadaan service sendiri (G13):
     *  ketuk cepat tidak kehilangan perubahan karena UI
     *  membaca statis basi lalu mengirim intent async.
     *  Return nilai baru. UI sebaiknya memakai ini. */
    public static boolean toggleShuffle() {
        boolean v;
        synchronized (queue) { v = !shuffle; }
        setModes(v, repeat, autoplay);
        return v;
    }

    public static int cycleRepeat() {
        int v;
        synchronized (queue) { v = (repeat + 1) % 3; }
        setModes(shuffle, v, autoplay);
        return v;
    }

    public static boolean toggleAutoplay() {
        boolean v;
        synchronized (queue) { v = !autoplay; }
        setModes(shuffle, repeat, v);
        return v;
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
        synchronized (queue) {
            if (target < 0 || target >= queue.size()) return;
        }
        if (manualFadePending) {
            // Ketukan eksplisit selagi fade manual: ganti
            // target fade yang berjalan, jangan buang (B9).
            synchronized (queue) {
                manualFadeTarget = target;
                manualFadeSong = queue.get(target);
            }
            return;
        }
        synchronized (queue) {
            if (index >= 0 && index != target) pushHistory(index);
            forwardHistory.clear();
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
            @Override public void onFastForward() {
                seekTo(positionMs() + 10000);
            }
            @Override public void onRewind() {
                seekTo(Math.max(0, positionMs() - 10000));
            }
            @Override public void onSkipToQueueItem(long id) {
                jumpToInternal((int) id);
            }
            // Framework MediaSession tidak punya repeat/
            // shuffle mode (itu AndroidX): mode diterbitkan
            // lewat extras sesi + custom action di bawah.
            @Override public void onCustomAction(String action,
                    android.os.Bundle extras) {
                if ("com.denny.music.REPEAT".equals(action)) {
                    cycleRepeat();
                } else if ("com.denny.music.SHUFFLE"
                        .equals(action)) {
                    toggleShuffle();
                }
            }
        });
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setActive(true);
        try {
            Intent mb = new Intent(this,
                    MediaButtonReceiver.class);
            mb.setAction(Intent.ACTION_MEDIA_BUTTON);
            session.setMediaButtonReceiver(
                    android.app.PendingIntent.getBroadcast(
                            this, 0, mb,
                            android.app.PendingIntent
                                    .FLAG_UPDATE_CURRENT
                                    | android.app.PendingIntent
                                            .FLAG_IMMUTABLE));
        } catch (Throwable ignored) {}
        try {
            Intent open = new Intent(this, MainActivity.class)
                    .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("openPlayer", true);
            session.setSessionActivity(PendingIntent.getActivity(
                    this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE));
        } catch (Throwable ignored) {}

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
        // Snapshot murah di thread pemanggil; serialisasi
        // JSON antrean besar + tulis prefs di thread state
        // (mega3#1: tiap 5 detik di main thread = jank).
        // commit=true (jeda/stop/timer) tetap sinkron.
        final List<InnerTube.Song> snap;
        final List<Integer> histSnap;
        final int idxSnap;
        synchronized (queue) {
            snap = new ArrayList<>(queue);
            histSnap = new ArrayList<>(history);
            idxSnap = index;
        }
        final int posSnap = Math.max(0, lastKnownPosMs);
        final boolean shSnap = shuffle;
        final int repSnap = repeat;
        final boolean autoSnap = autoplay;
        final long sleepSnap = sleepTimerEndMs;
        Runnable write = () -> {
            try {
                if (snap.isEmpty()) {
                    NativeData.savePlayerState(
                            PlayerService.this, null, commit);
                    return;
                }
                JSONObject o = new JSONObject();
                JSONArray a = new JSONArray();
                for (InnerTube.Song song : snap) {
                    a.put(song.toJson());
                }
                o.put("queue", a);
                o.put("index", idxSnap);
                JSONArray h = new JSONArray();
                for (Integer v : histSnap) h.put(v.intValue());
                o.put("history", h);
                o.put("positionMs", posSnap);
                o.put("shuffle", shSnap);
                o.put("repeat", repSnap);
                o.put("autoplay", autoSnap);
                o.put("sleepTimerEndMs", sleepSnap);
                // sleepTimerUserCancelled SENGAJA tidak
                // disimpan: maksudnya sesi ini saja (B9).
                NativeData.savePlayerState(PlayerService.this,
                        o.toString(), commit);
            } catch (Throwable ignored) {}
        };
        if (commit) {
            write.run();
            return;
        }
        // Coalesce: snapshot terbaru selalu menang,
        // tidak ada simpan terakhir yang hilang.
        synchronized (stateIo) {
            boolean alreadyQueued = stateSaveQueued != null;
            stateSaveQueued = write;
            if (alreadyQueued) return;
        }
        try {
            stateIo.execute(() -> {
                while (true) {
                    Runnable w;
                    synchronized (stateIo) {
                        w = stateSaveQueued;
                        stateSaveQueued = null;
                    }
                    if (w == null) return;
                    w.run();
                }
            });
        } catch (Throwable t) {
            synchronized (stateIo) { stateSaveQueued = null; }
        }
    }

    private void restorePlayerState() {
        try {
            String raw = NativeData.loadPlayerState(this);
            if (raw == null || raw.isEmpty()) return;
            JSONObject o = new JSONObject(raw);
            JSONArray a = o.optJSONArray("queue");
            if (a == null || a.length() == 0) return;
            int savedIndex = o.optInt("index", 0);
            synchronized (queue) {
                queue.clear();
                int validBefore = 0;
                for (int i = 0; i < a.length(); i++) {
                    InnerTube.Song song = InnerTube.Song.fromJson(
                            a.optJSONObject(i));
                    if (!song.videoId.isEmpty()) {
                        if (i < savedIndex) validBefore++;
                        queue.add(song);
                    }
                }
                if (queue.isEmpty()) {
                    index = -1;
                    return;
                }
                // Entri kosong yang dibuang tidak menggeser
                // lagu pulihan ke lagu lain (F24).
                index = Math.max(0, Math.min(validBefore,
                        queue.size() - 1));
                history.clear();
                JSONArray h = o.optJSONArray("history");
                if (h != null) {
                    for (int i = 0; i < h.length()
                            && history.size() < 100; i++) {
                        int v = h.optInt(i, -1);
                        if (v >= 0 && v < queue.size()
                                && v != index) {
                            history.addLast(v);
                        }
                    }
                }
                forwardHistory.clear();
                shuffleBag.clear();
                queueVersion++;
            }
            pendingSeekMs = Math.max(0, o.optInt("positionMs", 0));
            lastKnownPosMs = pendingSeekMs;
            shuffle = o.optBoolean("shuffle", shuffle);
            repeat = Math.max(0, Math.min(2,
                    o.optInt("repeat", repeat)));
            // autoplay TIDAK dipulihkan dari state lama:
            // toggle Pengaturan selagi proses mati menang
            // (F24). Nilai prefs dibaca di onCreate.
            currentVideoId = currentSong() == null ? ""
                    : currentSong().videoId;
            playing = false;
            buffering = false;
            wantPlay = false;
            sleepTimerUserCancelled = false;
            long sleepEnd = o.optLong("sleepTimerEndMs", 0);
            long remain = sleepEnd - System.currentTimeMillis();
            // Jam dinding berubah tidak boleh membuat timer
            // berjam-jam (F28): batasi sisa pulihan.
            if (remain > 0 && remain <= 12L * 3600 * 1000) {
                sleepTimerPendingMs = remain;
            }
            emit("queue");
            emit("state");
            // Sesi/metadata/notifikasi langsung jujur
            // sesudah pulih, bukan kosong sampai play (F24).
            updateSessionAndNotification();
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
                    wantPlay = true;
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
                case ACTION_PLAY: play(); break;
                case ACTION_PAUSE: pause(); break;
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
        // Parse ke daftar sementara dulu: JSON rusak di
        // tengah tidak meninggalkan antrean parsial
        // (mega7#10); antrean lama hanya diganti utuh.
        List<InnerTube.Song> parsed = new ArrayList<>();
        int effective = -1;
        int validBefore = 0;
        int seenTapped = 0;
        try {
            JSONArray a = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < a.length(); i++) {
                InnerTube.Song song = InnerTube.Song.fromJson(
                        a.optJSONObject(i));
                if (!song.videoId.isEmpty()) {
                    if (i < idx) validBefore++;
                    if (tappedVideoId != null
                            && occurrence >= 0
                            && tappedVideoId.equals(song.videoId)) {
                        if (seenTapped == occurrence) {
                            effective = parsed.size();
                        }
                        seenTapped++;
                    }
                    parsed.add(song);
                }
            }
        } catch (Exception e) {
            return -1;
        }
        if (effective < 0) {
            effective = parsed.isEmpty() ? -1
                    : Math.max(0, Math.min(validBefore,
                            parsed.size() - 1));
        }
        synchronized (queue) {
            queue.clear();
            queue.addAll(parsed);
            index = effective;
            queueVersion++;
            queueGeneration++;
            history.clear();
            forwardHistory.clear();
            shuffleBag.clear();
            playNextSongs.clear();
            if (shuffle) refillShuffleBagLocked();
        }
        waitingForRadio = false;
        endedAtQueueEnd = false;
        consecutiveFailures = 0;
        lastKnownPosMs = 0;
        emit("queue");
        savePlayerState(false);
        return effective;
    }

    private void appendFromJson(String json) {
        List<InnerTube.Song> parsed = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < a.length(); i++) {
                InnerTube.Song song = InnerTube.Song.fromJson(
                        a.optJSONObject(i));
                if (!song.videoId.isEmpty()) parsed.add(song);
            }
        } catch (Exception e) {
            return;
        }
        if (parsed.isEmpty()) return;
        boolean wasEmpty;
        synchronized (queue) {
            wasEmpty = index < 0 || queue.isEmpty();
            // Duplikat disengaja pengguna tetap ditambah
            // (B8); dedupe hanya untuk radio otomatis.
            queue.addAll(parsed);
            if (index < 0 && !queue.isEmpty()) index = 0;
            queueVersion++;
        }
        if (wasEmpty) {
            // Stop -> Append: posisi lagu lama tidak
            // menyeberang ke lagu baru (mega PSFX#9).
            pendingSeekMs = 0;
            lastKnownPosMs = 0;
            endedAtQueueEnd = false;
        }
        emit("queue");
        savePlayerState(false);
        updateSessionAndNotification();
        preloadNext();
        maybeExtendRadio();
    }

    /** "Putar berikutnya": insert right after the current song. */
    private void insertNextFromJson(String json) {
        List<InnerTube.Song> parsed = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < a.length(); i++) {
                InnerTube.Song song = InnerTube.Song.fromJson(
                        a.optJSONObject(i));
                if (!song.videoId.isEmpty()) parsed.add(song);
            }
        } catch (Exception e) {
            return;
        }
        if (parsed.isEmpty()) return;
        synchronized (queue) {
            playNextSongs.addAll(parsed);
            int at = Math.min(index + 1, queue.size());
            int inserted = 0;
            for (InnerTube.Song song : parsed) {
                // Pindah, bukan duplikat, bila sudah antre
                // lebih jauh; lagu yang sedang bunyi BOLEH
                // diantrekan lagi sebagai berikutnya (B8).
                for (int j = queue.size() - 1; j > index; j--) {
                    if (queue.get(j).videoId.equals(song.videoId)
                            && j >= at) {
                        queue.remove(j);
                        remapAllDeques(j, -1, 0, -1);
                    }
                }
                queue.add(Math.min(at, queue.size()), song);
                at++;
                inserted++;
            }
            // Indeks history/forward/bag sesudah titik
            // sisip bergeser (sapuan8 perluasan).
            if (inserted > 0 && index >= 0) {
                remapAllDeques(-1, index + 1, inserted, -1);
            }
            if (index < 0 && !queue.isEmpty()) {
                index = 0;
                pendingSeekMs = 0;
                lastKnownPosMs = 0;
            }
            queueVersion++;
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
        // Posisi episode podcast terakhir dipulihkan
        // (F48); satu entri saja, tidak tumbuh.
        // Posisi server (playbackPositionSec) dipakai bila
        // posisi lokal belum ada; dekat ujung = sudah
        // selesai, mulai dari awal. Hanya pendingSeek,
        // kandidat playback tidak diubah.
        if (pendingSeekMs <= 0 && song.playbackPositionSec > 0
                && (song.durationSec <= 0
                    || song.playbackPositionSec
                            < song.durationSec - 10)) {
            pendingSeekMs = song.playbackPositionSec * 1000;
        }
        if (pendingSeekMs <= 0 && song.musicVideoType != null
                && song.musicVideoType.contains("PODCAST")) {
            try {
                android.content.SharedPreferences pr =
                        getSharedPreferences(
                                SettingsActivity.PREFS,
                                Context.MODE_PRIVATE);
                if (song.videoId.equals(pr.getString(
                        "episodePosId", ""))) {
                    pendingSeekMs = Math.max(0,
                            pr.getInt("episodePosMs", 0));
                }
            } catch (Throwable ignored) {}
        }
        stopped = false;
        waitingForRadio = false;
        endedAtQueueEnd = false;
        everStartedForLoad = false;
        stallRearms = 0;
        cancelPendingStats();
        pruneQueueBehind();
        // Sesi putar baru untuk statistik, kecuali pergantian
        // versi alternatif lagu yang sama (satu play).
        if (preservePlaySession) {
            preservePlaySession = false;
        } else {
            playSessionSeq++;
        }
        if (preserveFailureOrigin) {
            preserveFailureOrigin = false;
        } else {
            failureOriginSong = null;
        }
        buffering = true;
        // Niat jeda pengguna dipertahankan melewati
        // load/failSkip/alternate (mega PSFX#1): hanya
        // play()/toggle/ACTION_PLAY_QUEUE yang menyalakan
        // wantPlay. Next/Prev/jump saat jeda memuat lagu
        // dalam keadaan jeda.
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
        // Cache stream terikat identitas sesi (G16):
        // logout/ganti akun/rotasi cookie membuang pool
        // lama; kandidat & params tidak diubah.
        String authSig = InnerTube.authCookie == null
                || InnerTube.authCookie.isEmpty() ? ""
                : Integer.toHexString(
                        InnerTube.authCookie.hashCode());
        if (lastAuthSig != null && !lastAuthSig.equals(authSig)) {
            synchronized (cacheLock) { streamCache.clear(); }
        }
        lastAuthSig = authSig;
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
            lastError = "Mode offline aktif: lagu ini belum "
                    + "diunduh";
            releasePlayer();
            updateSessionAndNotification();
            emit("state");
            return;
        } else if (needsAudioSwap(song)) {
            // Jaminan audio-only: baris album yang belum
            // tertukar (atau video dari jalur mana pun)
            // tidak pernah masuk resolve stream. Swap
            // dicoba lagi sekarang; gagal = pesan + skip
            // jujur, bukan memutar video diam-diam.
            // Jalur resolve/HLS/Prince Ali tidak diubah.
            cancelResolveWatchdog();
            buffering = true;
            emit("state");
            final int gateGen = gen;
            final int gateIdx = idx;
            resolveIo.execute(() -> {
                InnerTube.clearNegativeSwapCache();
                InnerTube.Song audio = null;
                try {
                    audio = InnerTube.searchAudioVersion(
                            song.title, song.artist, song.album,
                            song.videoId, song.durationSec,
                            song.artistId, song.albumId, 15000L);
                } catch (Throwable ignored) {}
                final InnerTube.Song found = audio;
                main.post(() -> {
                    if (gateGen != loadGeneration) return;
                    if (!song.videoId.equals(currentVideoId)) {
                        return;
                    }
                    if (found == null
                            || found.videoId == null
                            || found.videoId.isEmpty()) {
                        failSkip("Versi audio lagu ini belum "
                                + "ketemu. Ketuk putar untuk "
                                + "coba lagi.");
                        return;
                    }
                    InnerTube.Song swapped =
                            swappedSong(song, found);
                    synchronized (queue) {
                        if (gateIdx < 0
                                || gateIdx >= queue.size()
                                || !queue.get(gateIdx).videoId
                                        .equals(song.videoId)) {
                            return;
                        }
                        queue.set(gateIdx, swapped);
                        queueVersion++;
                    }
                    emit("queue");
                    savePlayerState(false);
                    if (stopped || !wantPlay) {
                        buffering = false;
                        playing = false;
                        updateSessionAndNotification();
                        emit("state");
                        return;
                    }
                    // Asal sebelum swap ikut ke snapshot
                    // bila versi audionya pun gagal diputar.
                    if (failureOriginSong == null) {
                        failureOriginSong = song;
                    }
                    preserveFailureOrigin = true;
                    loadAndPlay(gateIdx);
                });
            });
            savePlayerState(false);
            return;
        } else {
            resolveAndPlay(song, hasAuthSession(), false);
        }
        savePlayerState(false);
        maybeExtendRadio();
    }

    /** Swap album latar belakang memperbarui antrean yang
     *  sudah dibuat dari baris pending. Lagu yang sedang
     *  diputar/digerbang tidak diganti di tengah jalan:
     *  gerbangnya sendiri akan memakai cache positif. */
    public static void applyAlbumSwapUpdates(
            java.util.Map<String, InnerTube.Song> byOriginal) {
        if (byOriginal == null || byOriginal.isEmpty()) return;
        boolean changed = false;
        synchronized (queue) {
            for (int i = 0; i < queue.size(); i++) {
                if (i == index) continue;
                InnerTube.Song cur = queue.get(i);
                if (cur == null || !needsAudioSwap(cur)) continue;
                InnerTube.Song audio = byOriginal.get(
                        cur.videoId == null ? "" : cur.videoId);
                if (audio == null || audio.videoId == null
                        || audio.videoId.isEmpty()
                        || audio.videoId.equals(cur.videoId)) {
                    continue;
                }
                queue.set(i, swappedSong(cur, audio));
                changed = true;
            }
            if (changed) queueVersion++;
        }
        if (changed) {
            emit("queue");
            PlayerService svc = instance;
            if (svc != null) svc.savePlayerState(false);
        }
    }

    /** Lagu ini wajib ditukar ke ATV sebelum boleh bunyi. */
    static boolean needsAudioSwap(InnerTube.Song song) {
        if (song == null) return false;
        if (song.audioSwapPending) return true;
        String t = song.musicVideoType == null ? ""
                : song.musicVideoType;
        return !t.isEmpty()
                && !"MUSIC_VIDEO_TYPE_ATV".equals(t)
                && !"MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
                        .equals(t);
    }

    /** Metadata asal dipertahankan, identitas audio baru. */
    static InnerTube.Song swappedSong(InnerTube.Song orig,
            InnerTube.Song audio) {
        InnerTube.Song out = new InnerTube.Song();
        out.videoId = audio.videoId;
        out.title = orig.title;
        out.artistId = orig.artistId == null
                || orig.artistId.isEmpty()
                ? audio.artistId : orig.artistId;
        out.albumId = orig.albumId == null
                || orig.albumId.isEmpty()
                ? audio.albumId : orig.albumId;
        out.artist = InnerTube.cleanArtistText(
                orig.artist == null ? "" : orig.artist,
                out.artistId);
        if (out.artist.isEmpty()) {
            out.artist = InnerTube.cleanArtistText(
                    audio.artist == null ? "" : audio.artist,
                    audio.artistId);
        }
        out.album = InnerTube.cleanAlbumText(
                orig.album == null ? "" : orig.album,
                out.albumId);
        if (out.album.isEmpty()) {
            out.album = InnerTube.cleanAlbumText(
                    audio.album == null ? "" : audio.album,
                    audio.albumId);
        }
        out.thumbnail = orig.thumbnail != null
                && !orig.thumbnail.isEmpty()
                ? orig.thumbnail : audio.thumbnail;
        out.durationSec = audio.durationSec > 0
                ? audio.durationSec : orig.durationSec;
        out.durationRaw = orig.durationRaw;
        out.musicVideoType = "MUSIC_VIDEO_TYPE_ATV";
        out.explicit = orig.explicit;
        out.displayArtist =
                InnerTube.cleanDisplayArtistText(
                        orig.displayArtist == null ? ""
                                : orig.displayArtist,
                        out.artistId);
        if (out.displayArtist.isEmpty()) {
            out.displayArtist =
                    InnerTube.cleanDisplayArtistText(
                            audio.displayArtist == null ? ""
                                    : audio.displayArtist,
                            audio.artistId);
        }
        if (out.displayArtist.isEmpty()) {
            out.displayArtist = out.artist;
        }
        out.playbackPositionSec = orig.playbackPositionSec;
        out.audioSwapPending = false;
        return out;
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
        // Kandidat pertama sudah kelas terendah: jangan
        // tukar dengan sesama rank-0 (tidak hemat, hanya
        // mengganti rute yang terbukti) (B5).
        if (first.itag == 139 || first.itag == 249) {
            return cands;
        }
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
        // Fase resolve selesai: watchdog resolve tidak
        // boleh meletus di tengah prepare (mega3#3).
        cancelResolveWatchdog();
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
                // Expiry semua kandidat, bukan hanya pertama
                // (mega2): kandidat kedaluwarsa dibuang,
                // sisanya yang masih sah tetap dipakai.
                long horizon = System.currentTimeMillis()
                        + STREAM_CACHE_MARGIN_MS;
                List<InnerTube.Stream> fresh = new ArrayList<>();
                for (InnerTube.Stream st : hit) {
                    if (st != null && (st.expiresAtMs <= 0
                            || st.expiresAtMs >= horizon)) {
                        fresh.add(st);
                    }
                }
                if (fresh.isEmpty()) {
                    streamCache.remove(key);
                    continue;
                }
                if (fresh.size() != hit.size()) {
                    streamCache.put(key, fresh);
                    hit = fresh;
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
                    // Remap candidateIdx ke kandidat yang
                    // sama di daftar baru (mega4#4), jangan
                    // lewati URL MUSIC segar di depan.
                    InnerTube.Stream cur = candidateIdx >= 0
                            && candidateIdx
                                    < currentCandidates.size()
                            ? currentCandidates.get(candidateIdx)
                            : null;
                    currentCandidates = mergedFinal;
                    candidateIdx = 0;
                    if (cur != null && cur.url != null) {
                        for (int i = 0;
                                i < mergedFinal.size(); i++) {
                            if (cur.url.equals(
                                    mergedFinal.get(i).url)) {
                                candidateIdx = i;
                                break;
                            }
                        }
                    }
                    candidatesUsedAuth =
                            InnerTube.hasAuthenticatedMusic(
                                    mergedFinal);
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
        // Resolve quick (preload, tanpa wave2/poToken)
        // tidak boleh di-join foreground (G22); quick
        // boleh join resolve penuh yang sedang jalan.
        String key = videoId + (useAuth ? "|a" : "|u")
                + (quick ? "|q" : "");
        ResolveTask task;
        boolean owner;
        synchronized (cacheLock) {
            task = resolveInFlight.get(key);
            if (task == null && quick) {
                task = resolveInFlight.get(
                        videoId + (useAuth ? "|a" : "|u"));
                if (task != null) {
                    key = videoId + (useAuth ? "|a" : "|u");
                }
            }
            if (task == null) {
                task = new ResolveTask();
                resolveInFlight.put(key, task);
                owner = true;
            } else {
                owner = false;
            }
        }
        if (!owner) {
            // Timeout join != pemilik menemukan kosong
            // (mega4#1): tunggu berbatas lebih lama dari
            // watchdog resolve foreground.
            try {
                long deadline = System.currentTimeMillis()
                        + 30000;
                while (task.done.getCount() > 0
                        && System.currentTimeMillis()
                                < deadline) {
                    task.done.await(5, TimeUnit.SECONDS);
                }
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

    /** Indeks lagu berikutnya menurut mode sekarang, atau
     *  -1. Caller memegang lock queue. consume=false:
     *  shuffle hanya diintip, tidak dikonsumsi. */
    private int nextTargetIndexLocked() {
        if (index < 0 || queue.isEmpty()) return -1;
        int target;
        if (!playNextSongs.isEmpty()) {
            target = queue.indexOf(playNextSongs.peek());
            if (target < 0) target = index + 1;
        } else if (shuffle) {
            target = shuffleTargetLocked(false);
        } else if (index + 1 < queue.size()) {
            target = index + 1;
        } else if (repeat == 1) {
            target = 0;
        } else {
            return -1;
        }
        if (target < 0 || target >= queue.size()
                || target == index) return -1;
        return target;
    }

    /** Lagu ini masih target preload (lagu berikutnya)
     *  atau sudah jadi lagu sekarang? Unduhan preload
     *  berhenti bila antrean/mode sudah pindah target. */
    private boolean isPreloadRelevant(String videoId) {
        if (videoId == null || videoId.isEmpty()) return false;
        if (videoId.equals(currentVideoId)) return true;
        synchronized (queue) {
            int target = nextTargetIndexLocked();
            return target >= 0
                    && videoId.equals(queue.get(target).videoId);
        }
    }

    /** Siapkan file lagu berikutnya dari kandidat yang
     *  sudah ada: HLS diunduh utuh seperti sebelumnya,
     *  progressive kini juga diunduh utuh di latar
     *  (sebelumnya hanya resolve, jadi pindah lagu
     *  progressive tetap menunggu chunk pertama).
     *  Jalan di hlsIo supaya preloadIo bebas me-resolve
     *  target baru. Dedupe per lagu+jenis file. */
    private void preloadNextFile(InnerTube.Song nextSong,
                                 List<InnerTube.Stream> candidates) {
        if (nextSong == null || candidates == null
                || candidates.isEmpty()) return;
        InnerTube.Stream chosen = null;
        for (InnerTube.Stream st : candidates) {
            if (st != null && st.isHls) { chosen = st; break; }
        }
        if (chosen == null) chosen = candidates.get(0);
        if (chosen == null) return;
        final InnerTube.Stream stream = chosen;
        final String vid = nextSong.videoId;
        final int dur = nextSong.durationSec;
        String key = vid + (stream.isHls ? "|hls" : "|prog");
        synchronized (preloadInFlight) {
            if (!preloadInFlight.add(key)) return;
        }
        try {
            hlsIo.execute(() -> {
                try {
                    if (!isPreloadRelevant(vid)) return;
                    if (stream.isHls) {
                        downloadHlsFile(vid, stream, false, dur, true);
                    } else {
                        downloadProgressiveFile(vid, stream, dur,
                                true);
                    }
                } finally {
                    preloadInFlight.remove(key);
                }
            });
        } catch (Throwable t) {
            preloadInFlight.remove(key);
        }
    }

    /**
     * Muat lagu berikutnya di latar belakang selagi lagu
     * sekarang bunyi, supaya pindah lagu tidak lama
     * memuat: cover diam disiapkan, stream di-resolve,
     * dan file audionya (HLS maupun progressive) diunduh
     * duluan ke cache. Lagu berikutnya yang masih harus
     * ditukar ke versi audio ditukar duluan di latar,
     * lalu hasil tukarnya yang di-preload. Jalan sesudah
     * lagu sekarang mulai (onPrepared), tertunda sesudah
     * antrean dipasang, dan tiap antrean/mode mengubah
     * lagu berikutnya. Tidak menyentuh keadaan pemutaran
     * lagu sekarang; gagal preload hanya membiarkan
     * jalur normal bekerja saat lagu itu tiba.
     */
    private void preloadNext() {
        if (stopped) return;
        // Jeda/stop: jangan bakar jaringan preload
        // (mega4#11 + perluasan mega5).
        if (!playing && !buffering && !wantPlay) return;
        if (repeat == 2) return; // lagu sama diulang
        // Mode offline: jangan resolve/unduh segmen lagu
        // berikutnya lewat jaringan.
        if (AudioFx.isOfflineMode(this)) return;
        // P4: hemat data di seluler = tanpa prefetch
        // jaringan (resolve + segmen lagu berikut); lagu
        // berikut tetap dimuat saat gilirannya tiba.
        if (AudioFx.dataSaverOnMobile(this)) return;
        final InnerTube.Song nextSong;
        final int targetIdx;
        synchronized (queue) {
            targetIdx = nextTargetIndexLocked();
            if (targetIdx < 0) return;
            nextSong = queue.get(targetIdx);
        }
        if (nextSong == null || nextSong.videoId.isEmpty()
                || nextSong.videoId.equals(currentVideoId)) return;
        // Target berganti: tugas preload lama yang belum
        // jalan tidak boleh menahan target baru.
        final int gen;
        if (!nextSong.videoId.equals(preloadTargetVideoId)) {
            preloadTargetVideoId = nextSong.videoId;
            gen = ++preloadGeneration;
        } else {
            gen = preloadGeneration;
        }
        // Cover diam lagu berikutnya disiapkan duluan
        // (cache gambar yang sama dengan pemutar), jadi
        // pindah lagu tidak menunggu cover dimuat.
        if (nextSong.thumbnail != null
                && !nextSong.thumbnail.isEmpty()) {
            Img.load(nextSong.thumbnail, 800, bmp -> {});
        }
        // Lagu berikutnya masih versi video / swap
        // tertunda: tukar ke versi audio resmi di latar
        // sekarang, bukan menunggu gerbang saat pindah
        // lagu. Hasil tukar menggantikan antrean di
        // indeks yang sama (hanya bila belum berubah),
        // lalu lagu audionya di-preload seperti biasa.
        if (needsAudioSwap(nextSong)) {
            String key = nextSong.videoId + "|swap";
            synchronized (preloadInFlight) {
                if (!preloadInFlight.add(key)) return;
            }
            preloadIo.execute(() -> {
                try {
                    if (gen != preloadGeneration
                            || !isPreloadRelevant(
                                    nextSong.videoId)) {
                        return;
                    }
                    InnerTube.Song audio = null;
                    try {
                        audio = InnerTube.searchAudioVersion(
                                nextSong.title, nextSong.artist,
                                nextSong.album, nextSong.videoId,
                                nextSong.durationSec,
                                nextSong.artistId,
                                nextSong.albumId, 15000L);
                    } catch (Throwable ignored) {}
                    if (audio == null || audio.videoId == null
                            || audio.videoId.isEmpty()
                            || audio.videoId.equals(
                                    nextSong.videoId)) {
                        return;
                    }
                    boolean replaced = false;
                    synchronized (queue) {
                        if (targetIdx >= 0
                                && targetIdx < queue.size()
                                && targetIdx != index
                                && queue.get(targetIdx).videoId
                                        .equals(nextSong.videoId)) {
                            queue.set(targetIdx, swappedSong(
                                    nextSong, audio));
                            queueVersion++;
                            replaced = true;
                        }
                    }
                    if (!replaced) return;
                    emit("queue");
                    main.post(() -> {
                        savePlayerState(false);
                        updateSessionAndNotification();
                        preloadNext();
                    });
                } finally {
                    preloadInFlight.remove(key);
                }
            });
            return;
        }
        boolean useAuth = hasAuthSession();
        // v1.1.1 preload labelling: a signed-out-only "|u" pool is
        // NOT good enough when signed in — keep preloading so the
        // next song can start from a real MUSIC URL. Only an "|a"
        // pool (or any pool when signed out) skips the preload.
        Resolved peeked = peekCache(nextSong.videoId, useAuth, !useAuth);
        if (peeked != null) {
            // Kandidat sudah ada: siapkan file audionya
            // sekarang (HLS/progressive), bukan hanya
            // resolve-nya.
            preloadNextFile(nextSong, peeked.candidates);
            return;
        }
        synchronized (cacheLock) {
            if (resolveInFlight.containsKey(
                    nextSong.videoId + (useAuth ? "|a" : "|u"))
                    || resolveInFlight.containsKey(
                    nextSong.videoId + (useAuth ? "|a|q" : "|u|q"))) {
                return;
            }
        }
        String key = nextSong.videoId + "|resolve";
        synchronized (preloadInFlight) {
            if (!preloadInFlight.add(key)) return;
        }
        preloadIo.execute(() -> {
            try {
                // Antrean/mode sudah pindah target selagi
                // tugas ini menunggu: jangan bakar jaringan
                // untuk lagu basi di depan target baru.
                if (gen != preloadGeneration
                        && !isPreloadRelevant(nextSong.videoId)) {
                    return;
                }
                Resolved r = resolveCached(nextSong.videoId,
                        useAuth, false, true);
                if (r != null && !r.candidates.isEmpty()) {
                    preloadNextFile(nextSong, r.candidates);
                }
                if ((r == null || r.candidates.isEmpty()) && useAuth
                        && isPreloadRelevant(nextSong.videoId)) {
                    // Signed-in resolve refused: pre-warm the
                    // signed-out URLs too so the next song is
                    // still instant.
                    Resolved r2 = resolveCached(nextSong.videoId,
                            false, false, true);
                    if (r2 != null && !r2.candidates.isEmpty()) {
                        preloadNextFile(nextSong, r2.candidates);
                    }
                }
            } finally {
                preloadInFlight.remove(key);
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
        cancelResolveWatchdog();
        int posAtError = 0;
        if (prepared) {
            posAtError = positionMs();
            if (posAtError <= 0) posAtError = lastKnownPosMs;
            if (posAtError > 0) pendingSeekMs = posAtError;
        }
        prepared = false;
        buffering = true;
        emit("state");
        candidateIdx++;
        // v1.1.0: when the song died MID-PLAY the chunk pool has
        // already tried every pooled URL for the failing chunk;
        // cycling the remaining candidates just replays the same
        // pool from the same position (long spinner, song jumping
        // around). Go straight to the fresh-URL refresh below.
        // Prepare failures try at most 3 candidates total.
        // Mati di tengah lagu hanya bila lagu ini memang
        // pernah bunyi (mega4#3); resume di 1:00 yang gagal
        // prepare tetap mencoba kandidat cadangan.
        boolean midSong = everStartedForLoad
                && posAtError > 8000;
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
        cancelResolveWatchdog();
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
        if (alternateTriedFor.size() > 200) {
            alternateTriedFor.clear();
            alternateTriedFor.add(song.videoId);
        }
        buffering = true;
        emit("state");
        final int gen = loadGeneration;
        resolveIo.execute(() -> {
            InnerTube.Song alt = InnerTube.searchAlternate(
                    song.title, song.artist, song.videoId, song.durationSec);
            main.post(() -> {
                if (gen != loadGeneration) return;
                if (!song.videoId.equals(currentVideoId)) return;
                if (alt == null || alt.videoId.isEmpty()) {
                    failSkip();
                    return;
                }
                // Keep Denny-facing metadata; only the playable id changes.
                if (!song.title.isEmpty()) alt.title = song.title;
                String cleanArtist = InnerTube.cleanArtistText(
                        song.artist == null ? "" : song.artist,
                        song.artistId);
                if (!cleanArtist.isEmpty()) {
                    alt.artist = cleanArtist;
                    alt.artistId = song.artistId;
                }
                String cleanAlbum = InnerTube.cleanAlbumText(
                        song.album == null ? "" : song.album,
                        song.albumId);
                if (!cleanAlbum.isEmpty()) {
                    alt.album = cleanAlbum;
                    alt.albumId = song.albumId;
                }
                String cleanDisplay =
                        InnerTube.cleanDisplayArtistText(
                                song.displayArtist == null ? ""
                                        : song.displayArtist,
                                song.artistId);
                if (!cleanDisplay.isEmpty()) {
                    alt.displayArtist = cleanDisplay;
                }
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
                // Asal sebelum alternatif ikut ke snapshot
                // bila alternatifnya pun gagal diputar.
                if (failureOriginSong == null) {
                    failureOriginSong = song;
                }
                preserveFailureOrigin = true;
                loadAndPlay(idx);
            });
        });
    }

    private void failSkip() {
        failSkip("Lagu ini tidak bisa diputar");
    }

    private void failSkip(String message) {
        cancelResolveWatchdog();
        loadGeneration++; // hasil alternate telat gugur
        buffering = false;
        prepared = false;
        lastError = message;
        // v1.29.26: bekukan diagnostik lagu gagal ini
        // SEBELUM lanjut ke lagu berikutnya di bawah:
        // sesudah pindah, diag klien sudah milik lagu
        // berikutnya dan lastError dikosongkan loadAndPlay,
        // jadi penyebab lagu ini (mis. Your Idol) hilang.
        // Snapshot tampil di Diagnostik pemutaran walau
        // lagu berikutnya berhasil. Jalur playback/
        // resolve/swap tidak diubah sama sekali.
        InnerTube.Song failedSong = currentSong();
        if (failedSong != null && currentVideoId != null
                && !currentVideoId.isEmpty()
                && !currentVideoId.equals(failedSong.videoId)) {
            // Antrean sudah berubah di bawah hasil telat:
            // jangan tempelkan kegagalan ke lagu lain.
            failedSong = null;
        }
        InnerTube.capturePlaybackFailure(failedSong,
                failureOriginSong, message);
        emit("error");
        consecutiveFailures++;
        int qsize;
        synchronized (queue) { qsize = queue.size(); }
        // Semua lagu gagal beruntun satu putaran penuh:
        // berhenti jujur, jangan loop selamanya.
        if (qsize > 0 && consecutiveFailures >= qsize
                && repeat != 2) {
            playing = false;
            endedAtQueueEnd = true;
            cancelFadeRestore();
            updateSessionAndNotification();
            emit("state");
            return;
        }
        // Ujung antrean menghormati Acak/Ulangi-semua
        // sama seperti lagu habis normal (mega3#2).
        synchronized (queue) {
            if (shuffle && queue.size() > 1) {
                next(false);
                return;
            }
        }
        if (hasNext()) next(false);
        else if (repeat == 1 && qsize > 0) {
            synchronized (queue) { history.clear(); }
            loadAndPlay(0);
        } else if (autoplay && !AudioFx.isOfflineMode(this)
                && !stopped && repeat == 0 && !shuffle) {
            waitingForRadio = true;
            waitingRadioGeneration = queueGeneration;
            playing = false;
            updateSessionAndNotification();
            emit("state");
            maybeExtendRadio();
        } else {
            playing = false;
            endedAtQueueEnd = true;
            cancelFadeRestore();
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
            // Stall saat jeda pengguna bukan alasan skip
            // lagu yang dijeda (mega PSFX#3).
            if (stall && !playing && !wantPlay) return;
            // v1.1.0: a buffering stall that is still making
            // progress (slow 4G chunk fetch) is not a dead stream;
            // re-arm a bounded number of times instead of tearing
            // the player down and restarting the song.
            if (stall && stallRearms < 20
                    && positionMs() > stallStartPosMs + 1000) {
                stallRearms++;
                armWatchdog(song, mp, token, STALL_WATCHDOG_MS, true);
                return;
            }
            handleStreamError(song);
        };
        main.postDelayed(watchdog, budgetMs);
    }

    /** Cookie sesi hanya ke host Google yang dikenal
     *  (G28): URL stream/HLS/segmen dari server tidak
     *  boleh menerima cookie di host sembarang. */
    static boolean cookieAllowedFor(String url) {
        try {
            URL u = new URL(url);
            if (!"https".equalsIgnoreCase(u.getProtocol())) {
                return false;
            }
            String host = u.getHost() == null ? ""
                    : u.getHost().toLowerCase(java.util.Locale.US);
            return host.endsWith(".googlevideo.com")
                    || host.equals("googlevideo.com")
                    || host.endsWith(".youtube.com")
                    || host.equals("youtube.com")
                    || host.endsWith(".googleusercontent.com")
                    || host.endsWith(".ytimg.com")
                    || host.endsWith(".google.com");
        } catch (Exception e) {
            return false;
        }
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
            // Hemat data seluler/offline: tidak ada unduhan
            // cache file penuh di latar (B4/B10). Pemutaran
            // chunk langsung tidak diubah.
            if (!AudioFx.dataSaverOnMobile(this)
                    && !AudioFx.isOfflineMode(this)) {
                hlsIo.execute(() ->
                    downloadProgressiveFile(song.videoId, stream,
                            song.durationSec));
            }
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
        return downloadProgressiveFile(videoId, stream,
                durationSec, false);
    }

    /** preloadNextSong=true: unduhan file lagu berikutnya
     *  di latar; lanjut selagi lagu itu masih target
     *  berikutnya (atau sudah jadi lagu sekarang), berhenti
     *  bila antrean/mode pindah target. Jalur lagu sekarang
     *  (false) tidak berubah. */
    private File downloadProgressiveFile(String videoId,
                                         InnerTube.Stream stream,
                                         int durationSec,
                                         boolean preloadNextSong) {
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
                        if (gen != cacheDownloadGeneration
                                || AudioFx.isOfflineMode(this)
                                || (preloadNextSong
                                        ? !isPreloadRelevant(
                                                videoId)
                                        : !videoId.equals(
                                                currentVideoId))) {
                            // Skip/stop/offline membatalkan
                            // unduhan latar lagu lama (B4);
                            // preload lagu berikut berhenti
                            // bila targetnya sudah berganti.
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
                            if (code == 416 && pos > 0) {
                                // EOF tepat di batas chunk:
                                // file utuh, bukan gagal
                                // (mega PSFX#15).
                                break;
                            }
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
                                // Range diabaikan server
                                // (200): lewati byte yang
                                // sudah punya, jangan tempel
                                // dari awal (F55).
                                long skip = code == 200 ? pos : 0;
                                while (skip > 0) {
                                    int r = in.read(buf, 0,
                                            (int) Math.min(
                                                    buf.length,
                                                    skip));
                                    if (r <= 0) break;
                                    skip -= r;
                                }
                                int r;
                                while (n < 524288
                                        && (r = in.read(buf, 0,
                                                (int) Math.min(
                                                        buf.length,
                                                        524288 - n)))
                                                > 0) {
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
                if (pos < minCacheBytes(durationSec)
                        || (stream.contentLength > 0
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
            // Hanya itag + panjang yang sama boleh
            // menyambung file (mega3#4): byte container
            // lain tidak ditempel ke file ini.
            InnerTube.Stream best = null;
            for (InnerTube.Stream st : cands) {
                if (st.isHls || st.itag != cur.itag) continue;
                if (cur.contentLength > 0
                        && st.contentLength > 0
                        && Math.abs(st.contentLength
                                - cur.contentLength) > 8192) {
                    continue;
                }
                if (st.hasPot) return st;
                if (best == null) best = st;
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

    /** Byte minimum cache sah: interlude pendek tidak
     *  ditolak ambang 200KB (B11). */
    static long minCacheBytes(int durationSec) {
        if (durationSec > 0 && durationSec <= 60) {
            return Math.max(16384L, durationSec * 4000L);
        }
        return 200000L;
    }

    /** v1.3.6: a cache file is only reused after its container
     *  and duration check out against the song. */
    private boolean validCacheFile(File f, boolean adts,
                                   int durationSec) {
        String memoKey = null;
        try {
            if (f == null || !f.isFile()
                    || f.length() < minCacheBytes(durationSec))
                return false;
            // Hasil validasi di-memo per path+ukuran+mtime
            // supaya retriever tidak jalan di main thread
            // tiap putar (mega PSFX#16).
            memoKey = f.getAbsolutePath() + "|" + f.length()
                    + "|" + f.lastModified() + "|" + durationSec;
            synchronized (cacheValidMemo) {
                Boolean memo = cacheValidMemo.get(memoKey);
                if (memo != null) return memo;
            }
            boolean ok = validCacheFileUncached(f, adts,
                    durationSec);
            synchronized (cacheValidMemo) {
                cacheValidMemo.put(memoKey, ok);
                while (cacheValidMemo.size() > 64) {
                    Iterator<String> it =
                            cacheValidMemo.keySet().iterator();
                    it.next();
                    it.remove();
                }
            }
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean validCacheFileUncached(File f, boolean adts,
                                   int durationSec) {
        try {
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
                    if (d == null) {
                        // Metadata gagal + file jauh lebih
                        // kecil dari durasi lagu = tolak
                        // (H32); file besar tetap diterima.
                        return f.length()
                                >= durationSec * 8000L;
                    }
                    long fileSec = Long.parseLong(d) / 1000;
                    if (fileSec <= 0) {
                        return f.length()
                                >= durationSec * 8000L;
                    }
                    if (Math.abs(fileSec - durationSec) > 12
                            && Math.abs(fileSec - durationSec)
                                    > durationSec / 6) return false;
                } catch (Exception ignored) {
                    return f.length() >= durationSec * 8000L;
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
        return downloadHlsFile(videoId, stream, reportDiag,
                durationSec, false);
    }

    /** preloadNextSong=true: berhenti di tengah bila
     *  target lagu berikutnya sudah berganti, supaya
     *  unduhan basi tidak menahan bandwidth target baru.
     *  Jalur lagu sekarang tidak berubah. */
    private File downloadHlsFile(String videoId,
                                 InnerTube.Stream stream,
                                 boolean reportDiag,
                                 int durationSec,
                                 boolean preloadNextSong) {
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
            // Cache lama hanya diganti sesudah pengganti
            // terbukti utuh (mega4#7), seperti progressive.
            try {
                List<String> segments = hlsSegments(stream);
                if (segments.isEmpty()
                        || segments.size() > 2000) {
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
                        if (gen != cacheDownloadGeneration
                                || (preloadNextSong
                                        && !isPreloadRelevant(
                                                videoId))) {
                            pool.shutdownNow();
                            tmp.delete();
                            return null;
                        }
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
                if (bytes < minCacheBytes(durationSec)) {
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
                if (line.startsWith("#EXT-X-MAP")) {
                    // fMP4 bukan ADTS: concat segmen akan
                    // rusak, jangan buat cache korup (H31).
                    return new ArrayList<>();
                }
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
                    if (b.length() > 2 * 1024 * 1024) {
                        throw new IOException("playlist raksasa");
                    }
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
                        if (out.size() > 8 * 1024 * 1024) {
                            throw new IOException(
                                    "segmen raksasa");
                        }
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
                && !cookie.isEmpty()
                && cookieAllowedFor(url)) {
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
                    && !cookie.isEmpty()
                    && cookieAllowedFor(stream.url)) {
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
                try {
                    p.start();
                    playing = true;
                    onPlaybackStarted(p);
                } catch (Exception e) {
                    playing = false;
                    handleStreamError(song);
                    return;
                }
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
                // Error file lokal tengah lagu lanjut dari
                // posisi terakhir, bukan 0 (mega PSFX#6).
                if (lastKnownPosMs > 0) {
                    pendingSeekMs = lastKnownPosMs;
                }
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
                if (playing || wantPlay) {
                    armWatchdog(song, mp, token,
                            STALL_WATCHDOG_MS, true);
                }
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
                    && System.currentTimeMillis() - prepareStartedAt < 45000) {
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
        // Seek ke ujung saat jeda tidak boleh lanjut
        // bunyi lagu berikut (keluarga mega PSFX#1).
        if (!wantPlay && !playing) {
            playing = false;
            buffering = false;
            endedAtQueueEnd = true;
            updateSessionAndNotification();
            emit("state");
            return;
        }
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
        // "Putar berikutnya" eksplisit menang sekali atas
        // Ulangi lagu (sapuan8 C1).
        synchronized (queue) {
            if (!playNextSongs.isEmpty()) {
                next(false);
                return;
            }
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
            synchronized (queue) {
                history.clear();
                forwardHistory.clear();
            }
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
            endedAtQueueEnd = true;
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
            endedAtQueueEnd = true;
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
        // Timer tidur tertunda (dipilih saat jeda / sisa
        // beku saat jeda / pulihan) mulai menghitung
        // sejak benar-benar putar (B9/F28).
        if (sleepTimerPendingMs > 0) {
            long pending = sleepTimerPendingMs;
            sleepTimerPendingMs = 0;
            setSleepTimerMs(pending);
        } else {
            int sleepDefault = SettingsActivity
                    .sleepDefaultMinutes(this);
            if (sleepDefault > 0 && sleepTimerEndMs == 0
                    && !sleepTimerUserCancelled
                    && currentSong() != null) {
                setSleepTimer(sleepDefault);
            }
        }
        if (waitingSeekStart && player != null && prepared) {
            // Seek resume belum mendarat: niat saja,
            // seek-complete/fallback yang memulai
            // (mega4#2, tanpa start dobel).
            emit("state");
            return;
        }
        if (player != null && prepared) {
            if (endedAtQueueEnd) {
                // Putar lagi sesudah habis = play baru
                // untuk statistik, dari awal (C8).
                endedAtQueueEnd = false;
                playSessionSeq++;
                try { player.seekTo(0); }
                catch (Exception ignored) {}
                lastKnownPosMs = 0;
            }
            if (requestFocus()) {
                try {
                    player.start();
                    playing = true;
                    onPlaybackStarted(player);
                } catch (Exception e) {
                    // Play sesudah error di ujung antrean
                    // tidak crash (mega PSFX#2): muat ulang.
                    prepared = false;
                    playing = false;
                    if (index >= 0) loadAndPlay(index);
                    return;
                }
            } else {
                playing = false;
                resumeOnFocusGain = true;
            }
            updateSessionAndNotification();
            emit("state");
        } else if (buffering) {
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
            sleepTimerUserCancelled = true;
            sleepTimerPendingMs = 0;
            cancelSleepTimer();
            savePlayerState(false);
            return;
        }
        sleepTimerUserCancelled = false;
        if (playing) {
            sleepTimerPendingMs = 0;
            setSleepTimerMs(minutes * 60000L);
        } else {
            // Dipilih saat jeda: hitung sejak putar,
            // bukan sejak dipilih (mega3 UI/B9).
            cancelSleepTimer();
            sleepTimerPendingMs = minutes * 60000L;
            sleepTimerEndMs = System.currentTimeMillis()
                    + sleepTimerPendingMs;
        }
        savePlayerState(false);
    }

    /** Sisa timer tidur ms (0 = mati), untuk UI. */
    public static long sleepTimerRemainingMs() {
        PlayerService s = instance;
        if (s != null && s.sleepTimerPendingMs > 0
                && !playing) {
            return s.sleepTimerPendingMs;
        }
        return Math.max(0,
                sleepTimerEndMs - System.currentTimeMillis());
    }

    private void setSleepTimerMs(long delayMs) {
        cancelSleepTimer();
        if (delayMs <= 0) return;
        sleepTimerEndMs = System.currentTimeMillis() + delayMs;
        final long endAt = sleepTimerEndMs;
        sleepTimerRunnable = () -> {
            if (sleepTimerEndMs != endAt || stopped) return;
            sleepTimerEndMs = 0;
            sleepTimerRunnable = null;
            sleepTimerPendingMs = 0;
            sleepTimerFiring = true;
            pause();
            sleepTimerFiring = false;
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

    /** Bekukan sisa timer saat jeda; play() melanjutkannya. */
    private void freezeSleepTimer() {
        if (sleepTimerFiring) return;
        if (sleepTimerEndMs > 0 && sleepTimerRunnable != null) {
            long remain = sleepTimerEndMs
                    - System.currentTimeMillis();
            cancelSleepTimer();
            sleepTimerPendingMs = Math.max(0, remain);
            if (sleepTimerPendingMs > 0) {
                sleepTimerEndMs = System.currentTimeMillis()
                        + sleepTimerPendingMs;
            }
        }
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
        // Kosong membuat label Bluetooth lama menetap di
        // UI (mega4#12): bawaan jujur = speaker HP.
        // v1.27 (Denny): speaker HP ini namanya
        // "Denny's Phone", bukan model perangkat.
        return "Denny's Phone";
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
     * Device output aktif apa adanya (read-only, buat
     * Audio Pipeline: rute + sample rate device).
     * Playback tidak diubah sama sekali.
     */
    public android.media.AudioDeviceInfo routedDeviceInfo() {
        try {
            if (player != null
                    && android.os.Build.VERSION.SDK_INT >= 28) {
                return player.getRoutedDevice();
            }
        } catch (Throwable ignored) {}
        return null;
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
            return "Denny's Phone";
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
            case 10: // TYPE_HDMI_ARC
            case 30: // TYPE_HDMI_EARC
                return "HDMI ARC";
            case 23: // TYPE_HEARING_AID
                return "Alat bantu dengar";
            case 29: // TYPE_BLE_BROADCAST
                return "Bluetooth";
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
                // Hanya kunci persis (tipe|nama|alamat):
                // fallback nama saja bisa memilih perangkat
                // generik yang salah (B6). Bluetooth yang
                // sama tetap cocok lewat alamatnya di kunci
                // bila tipenya berubah A2DP<->SCO/BLE.
                if (outputKey(d).equals(saved)) {
                    mp.setPreferredDevice(d);
                    return;
                }
                String[] parts = saved.split("\\|", -1);
                // Kunci lama speaker bawaan memakai model
                // perangkat; label baru "Denny's Phone"
                // tidak boleh membatalkan pilihan itu.
                if (parts.length == 3
                        && d.getType() == android.media
                                .AudioDeviceInfo
                                .TYPE_BUILTIN_SPEAKER
                        && parts[0].equals(
                                String.valueOf(d.getType()))
                        && (parts[1].equals(outputLabel(d))
                            || parts[1].equals(
                                    String.valueOf(Build.MODEL)))) {
                    mp.setPreferredDevice(d);
                    return;
                }
                if (parts.length == 3 && !parts[2].isEmpty()) {
                    String addr = "";
                    try { addr = d.getAddress(); }
                    catch (Throwable ignored) {}
                    if (parts[2].equals(addr)
                            && parts[1].equals(outputLabel(d))) {
                        mp.setPreferredDevice(d);
                        return;
                    }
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
        pauseInternal(true);
    }

    private void pauseInternal(boolean cancelTransition) {
        wantPlay = false;
        waitingForRadio = false;
        freezeSleepTimer();
        if (stallWatching) cancelWatchdog();
        // Pause manual membatalkan fade; jeda fokus
        // transient mempertahankan target transisi
        // (mega PSFX#5) dan volume dipulihkan di sana.
        if (cancelTransition) {
            rollbackManualFadeHistory();
            cancelFadeRestore();
        }
        if (player != null && prepared) {
            try { if (player.isPlaying()) player.pause(); } catch (Exception ignored) {}
        }
        playing = false;
        updateSessionAndNotification();
        emit("state");
    }

    public void toggle() {
        if (waitingSeekStart) {
            // Jendela seek-resume: ketuk = batalkan mulai
            // bila akan bunyi, atau niatkan bunyi bila
            // jeda (mega4#2).
            if (wantPlay) pause();
            else play();
            return;
        }
        if (buffering && !prepared) {
            wantPlay = !wantPlay;
            if (!wantPlay) freezeSleepTimer();
            updateSessionAndNotification();
            emit("state");
        } else if (playing) pause();
        else play();
    }

    public void next(boolean manual) {
        if (manual && finishManualFadeIfPending()) return;
        int target;
        synchronized (queue) {
            if (queue.isEmpty()) return;
            // "Putar berikutnya" eksplisit didahulukan.
            InnerTube.Song pn = playNextSongs.peek();
            int pnIdx = pn == null ? -1 : queue.indexOf(pn);
            if (pn != null && pnIdx < 0) {
                playNextSongs.poll();
                pn = null;
            }
            if (pn != null && pnIdx != index) {
                playNextSongs.poll();
                target = pnIdx;
            } else if (manual && !forwardHistory.isEmpty()) {
                // Prev lalu Next kembali ke lagu sebelum
                // Prev (mega PSFX#14).
                Integer f = null;
                while (!forwardHistory.isEmpty()) {
                    Integer v = forwardHistory.poll();
                    if (v != null && v >= 0
                            && v < queue.size() && v != index) {
                        f = v;
                        break;
                    }
                }
                if (f != null) {
                    target = f;
                } else if (shuffle && queue.size() > 1) {
                    target = shuffleTargetLocked(true);
                } else {
                    target = index + 1;
                    if (target >= queue.size()) {
                        if (repeat == 1 || manual) target = 0;
                        else return;
                    }
                }
            } else if (shuffle && queue.size() > 1) {
                target = shuffleTargetLocked(true);
                if (target < 0) return;
                if (!manual) forwardHistory.clear();
            } else {
                target = index + 1;
                if (target >= queue.size()) {
                    if (repeat == 1 || manual) target = 0;
                    else return;
                }
                if (!manual) forwardHistory.clear();
            }
            shuffleBag.remove(Integer.valueOf(target));
            if (index >= 0 && target != index) {
                pushHistory(index);
            }
        }
        transitionTo(target, manual);
    }

    public void prev() {
        if (finishManualFadeIfPending()) return;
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
            if (target != index && index >= 0) {
                forwardHistory.push(index);
                while (forwardHistory.size() > 100) {
                    forwardHistory.pollLast();
                }
            }
        }
        // Prev di lagu pertama = restart lagu sama, bukan
        // play statistik baru (sapuan8 C4).
        if (target == index) {
            seekTo(0);
            return;
        }
        transitionTo(target, true);
    }

    public void seekTo(int ms) {
        int target = Math.max(0, ms);
        if (waitingForRadio) {
            // Seek mundur saat menunggu radio: lagu
            // terakhir bisa diputar lagi dari posisi itu
            // (mega5 perluasan), bukan menggantung.
            waitingForRadio = false;
            endedAtQueueEnd = false;
        }
        if (player != null && prepared) {
            cancelFadeRestore();
            try { player.seekTo(target); } catch (Exception ignored) {}
            // Seek saat jeda persisten (B11/F24).
            lastKnownPosMs = target;
            pendingSeekMs = 0;
            if (target > 0) endedAtQueueEnd = false;
            savePlayerState(false);
            updateSessionAndNotification();
            emit("state");
        } else {
            pendingSeekMs = target;
            lastKnownPosMs = target;
            savePlayerState(false);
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

    private void cancelPendingStats() {
        if (statsRunnable != null) {
            main.removeCallbacks(statsRunnable);
            statsRunnable = null;
        }
        statsDueAtMs = 0;
    }

    /** Catat play sesudah lagu benar-benar didengar
     *  >=8 detik (atau separuh lagu pendek): skip cepat
     *  tidak dihitung play/riwayat dari service. */
    private void scheduleStatsRecord(MediaPlayer mp) {
        if (statsRecordedSession == playSessionSeq) return;
        if (statsRunnable != null) return;
        final long session = playSessionSeq;
        final String vid = currentVideoId;
        int dur = durationMs();
        long delay = dur > 0 && dur < 16000
                ? Math.max(1000, dur / 2) : 8000;
        int pos = 0;
        try { pos = mp.getCurrentPosition(); }
        catch (Throwable ignored) {}
        if (pos >= delay) delay = 0;
        else delay -= pos;
        statsDueAtMs = System.currentTimeMillis() + delay;
        statsRunnable = () -> {
            statsRunnable = null;
            if (session != playSessionSeq
                    || !vid.equals(currentVideoId)
                    || !playing) {
                return;
            }
            statsRecordedSession = session;
            try {
                InnerTube.Song cur = currentSong();
                int p2 = 0;
                if (player != null) {
                    try { p2 = player.getCurrentPosition(); }
                    catch (Throwable ignored) {}
                }
                if (cur != null) {
                    NativeData.notePlaybackStarted(this,
                            cur.toJson().toString(), p2,
                            Math.max(1, session));
                }
            } catch (Throwable ignored) {}
        };
        if (delay <= 0) {
            Runnable r = statsRunnable;
            statsRunnable = null;
            r.run();
        } else {
            main.postDelayed(statsRunnable, delay);
        }
    }

    /** Lagu benar-benar mulai bunyi: fade-in + pantau ujung lagu. */
    private void onPlaybackStarted(MediaPlayer mp) {
        if (mp != player) return;
        everStartedForLoad = true;
        consecutiveFailures = 0;
        alternateTriedFor.remove(currentVideoId);
        scheduleStatsRecord(mp);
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
            synchronized (queue) {
                manualFadeSong = target >= 0
                        && target < queue.size()
                        ? queue.get(target) : null;
                manualFadeFrom = index;
                manualFadeFromHistory = !history.isEmpty()
                        && history.peek() == index;
            }
            startFade(currentVolume, 0f, Math.min(cfMs, 700), () -> {
                manualFadePending = false;
                int resolved = resolveFadeTarget();
                manualFadeTarget = -1;
                manualFadeSong = null;
                manualFadeFromHistory = false;
                pendingSeekMs = 0;
                if (resolved >= 0) loadAndPlay(resolved);
                else cancelFadeRestore();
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
    /** Indeks target fade dari identitas lagu, bukan
     *  indeks mentah yang bisa geser oleh mutasi antrean
     *  dalam jendela fade (mega PSFX#4/sapuan8 C2). */
    private int resolveFadeTarget() {
        synchronized (queue) {
            if (manualFadeSong != null) {
                int byIdentity = queue.indexOf(manualFadeSong);
                if (byIdentity >= 0) return byIdentity;
                for (int i = 0; i < queue.size(); i++) {
                    if (queue.get(i).videoId.equals(
                            manualFadeSong.videoId)
                            && i != index) {
                        return i;
                    }
                }
                return -1;
            }
            return manualFadeTarget >= 0
                    && manualFadeTarget < queue.size()
                    ? manualFadeTarget : -1;
        }
    }

    /** Transisi manual batal (jeda): history yang sudah
     *  didorong untuk transisi itu ditarik lagi supaya
     *  Prev tidak melompat dua (mega PSFX#5). */
    private void rollbackManualFadeHistory() {
        if (!manualFadePending || !manualFadeFromHistory) {
            return;
        }
        synchronized (queue) {
            if (!history.isEmpty()
                    && history.peek() == manualFadeFrom) {
                history.poll();
            }
        }
        manualFadeFromHistory = false;
    }

    private boolean finishManualFadeIfPending() {
        if (!manualFadePending) return false;
        int target = resolveFadeTarget();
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
                if (player == null || !prepared || !playing) {
                    crossfadeTicker = null;
                    return;
                }
                try {
                    int cfMs = AudioFx.crossfadeMs(PlayerService.this);
                    if (cfMs > 0 && playing && !buffering
                            && fadeRunnable == null
                            && !manualFadePending && repeat != 2
                            && (hasNext() || repeat == 1
                                    || autoplay
                                    || (shuffle
                                            && queue.size() > 1)
                                    || !playNextSongs.isEmpty())) {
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
        stopAndClear(true);
    }

    /** eraseSaved=false hanya untuk swipe dari recent apps
     *  saat jeda: service dibersihkan, tetapi antrean yang
     *  memang ada sebelum aplikasi terbunuh disimpan dulu
     *  (sinkron, sebelum timer/antrean dibersihkan) supaya
     *  minibar kembali saat aplikasi dibuka lagi. Penutupan
     *  oleh pengguna sendiri (geser minibar ke bawah,
     *  notifikasi, stop) tetap menghapus keadaan. */
    private void stopAndClear(boolean eraseSaved) {
        if (!eraseSaved) savePlayerState(true);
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
            history.clear();
            forwardHistory.clear();
            shuffleBag.clear();
            playNextSongs.clear();
        }
        cancelPendingStats();
        pendingSeekMs = 0;
        lastKnownPosMs = 0;
        endedAtQueueEnd = false;
        consecutiveFailures = 0;
        sleepTimerPendingMs = 0;
        currentVideoId = "";
        currentLocalFile = null;
        artwork = null;
        artworkFor = "";
        if (eraseSaved) {
            NativeData.savePlayerState(this, null, true);
        }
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
        synchronized (cacheValidMemo) {
            cacheValidMemo.clear();
        }
        artwork = null;
        artworkFor = "";
    }

    /** Keluar akun: hentikan playback/notifikasi/antrean
     *  persisten (L6). Dipanggil jalur logout. */
    public static void stopForLogout() {
        PlayerService s = instance;
        if (s != null) s.main.post(s::stopAndClear);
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
                    // Mode offline dinyalakan selagi streaming
                    // jalan: hentikan streaming + unduhan
                    // cache, lagu unduhan tetap boleh (B10).
                    if (AudioFx.isOfflineMode(
                            PlayerService.this)
                            && currentLocalFile == null
                            && (playing || buffering)) {
                        cacheDownloadGeneration++;
                        for (HttpURLConnection c
                                : new ArrayList<>(
                                        activeCacheConns)) {
                            try { c.disconnect(); }
                            catch (Throwable ignored) {}
                        }
                        activeCacheConns.clear();
                        lastError = "Mode offline aktif: "
                                + "streaming dihentikan";
                        pauseInternal();
                        emit("state");
                    }
                    // Detik dengar statistik diakumulasi dari
                    // service juga (pemutar saja/layar terkunci);
                    // state bersama NativeData mencegah dobel
                    // dengan poll Main/Detail.
                    InnerTube.Song cur = currentSong();
                    // Detik dengar hanya sesudah play
                    // tercatat (>=8 dtk) supaya skip cepat
                    // tidak masuk statistik lewat ticker.
                    if (statsRecordedSession == playSessionSeq) {
                        NativeData.observePlayback(
                                PlayerService.this,
                                cur == null ? null
                                        : cur.toJson().toString(),
                                playing && player.isPlaying(),
                                pos);
                    }
                    if (++posSaveTicks >= 10) {
                        posSaveTicks = 0;
                        savePlayerState(false);
                        InnerTube.Song cur2 = currentSong();
                        if (cur2 != null
                                && cur2.musicVideoType != null
                                && cur2.musicVideoType
                                        .contains("PODCAST")
                                && pos > 0) {
                            try {
                                getSharedPreferences(
                                        SettingsActivity.PREFS,
                                        Context.MODE_PRIVATE)
                                        .edit()
                                        .putString("episodePosId",
                                                cur2.videoId)
                                        .putInt("episodePosMs",
                                                pos)
                                        .apply();
                            } catch (Throwable ignored) {}
                        }
                    }
                } catch (Exception ignored) {}
                // Jeda: ticker melambat, tidak membakar
                // baterai tiap 500ms (B10/G49).
                main.postDelayed(this, playing ? 500 : 2000);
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
        if (!autoplay || stopped) return;
        if (AudioFx.isOfflineMode(this)) return;
        // Ulangi-semua/lagu dan Acak tidak mencapai ujung
        // antrean berurutan: radio tidak ditempel (B3,
        // mega3#1), kecuali benar-benar menunggu radio.
        if ((repeat != 0 || shuffle) && !waitingForRadio) {
            return;
        }
        final InnerTube.Song cur = currentSong();
        if (cur == null) return;
        // Episode podcast tidak dilanjutkan radio lagu
        // (F51).
        if (cur.musicVideoType != null
                && cur.musicVideoType.contains("PODCAST")) {
            if (waitingForRadio) {
                waitingForRadio = false;
                playing = false;
                cancelFadeRestore();
                updateSessionAndNotification();
                emit("state");
            }
            return;
        }
        int remaining;
        int qsize;
        synchronized (queue) {
            remaining = queue.size() - 1 - index;
            qsize = queue.size();
        }
        int threshold = AudioFx.dataSaverOnMobile(this) ? 0 : 3;
        if (remaining > threshold && !waitingForRadio) return;
        if (qsize >= 800 && !waitingForRadio) return;
        if (radioFetchInFlight) {
            // Seed/antrean berubah selagi fetch terbang:
            // coba lagi sesudah yang lama selesai, jangan
            // hilang selamanya (mega PSFX#8).
            if (!cur.videoId.equals(radioSeedInFlight)) {
                radioRetryPending = true;
            }
            return;
        }
        final int gen = queueGeneration;
        final String seedId = cur.videoId;
        radioFetchInFlight = true;
        radioSeedInFlight = seedId;
        io.execute(() -> {
            List<InnerTube.Song> radio = InnerTube.radioQueue(seedId);
            main.post(() -> {
                radioFetchInFlight = false;
                radioSeedInFlight = "";
                boolean retry = radioRetryPending;
                radioRetryPending = false;
                if (gen != queueGeneration || stopped
                        || !autoplay) {
                    if (retry) maybeExtendRadio();
                    return;
                }
                boolean changed = false;
                if (radio != null && !radio.isEmpty()) {
                    synchronized (queue) {
                        Set<String> seen = new HashSet<>();
                        for (InnerTube.Song q : queue) {
                            seen.add(q.videoId);
                        }
                        for (InnerTube.Song r : radio) {
                            if (queue.size() >= 800) break;
                            if (r != null
                                    && !r.videoId.isEmpty()
                                    && seen.add(r.videoId)) {
                                queue.add(r);
                                changed = true;
                            }
                        }
                        if (changed) queueVersion++;
                    }
                }
                if (changed) {
                    pruneQueueBehind();
                    emit("queue");
                    savePlayerState(false);
                }
                if (waitingForRadio
                        && waitingRadioGeneration == gen) {
                    if (wantPlay && !playing && hasNext()) {
                        waitingForRadio = false;
                        next(false);
                        return;
                    }
                    // Radio kosong/semua duplikat: waiting
                    // dibersihkan + volume dipulihkan,
                    // tidak menggantung senyap (B7).
                    waitingForRadio = false;
                    playing = false;
                    endedAtQueueEnd = true;
                    cancelFadeRestore();
                    updateSessionAndNotification();
                    emit("state");
                    return;
                }
                if (retry) maybeExtendRadio();
                else preloadNext();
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
                    .setAcceptsDelayedFocusGain(true)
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
                            // Transisi manual yang sedang fade
                            // tidak kehilangan target (PSFX#5).
                            pauseInternal(false);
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
            resumeOnFocusGain = wantPlay;
            return false;
        }
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            // Ditolak (mis. telepon): niat putar disimpan,
            // resume saat fokus kembali, tidak menggantung
            // diam tanpa keadaan (F27).
            resumeOnFocusGain = wantPlay;
            lastError = "Audio sedang dipakai aplikasi lain";
            return false;
        }
        return true;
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
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("openPlayer", true);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // Ikon mencerminkan niat putar saat buffering
        // (mega PSFX#10): buffering+wantPlay = Jeda.
        boolean showPause = playing || (buffering && wantPlay);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_music)
                .setContentTitle(song == null ? "WaveBeat" : song.title)
                .setContentText(song == null ? "" : song.artist)
                .setContentIntent(content)
                .setDeleteIntent(actionIntent(ACTION_STOP, 4))
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOngoing(showPause)
                .setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_media_previous, "Sebelumnya",
                        actionIntent(ACTION_PREV, 1)).build())
                .addAction(new Notification.Action.Builder(
                        showPause ? android.R.drawable.ic_media_pause
                                : android.R.drawable.ic_media_play,
                        showPause ? "Jeda" : "Putar",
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
                    | PlaybackState.ACTION_STOP
                    | PlaybackState.ACTION_FAST_FORWARD
                    | PlaybackState.ACTION_REWIND
                    | PlaybackState.ACTION_SKIP_TO_QUEUE_ITEM;
            session.setPlaybackState(new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(buffering ? PlaybackState.STATE_BUFFERING
                                    : playing ? PlaybackState.STATE_PLAYING
                                    : PlaybackState.STATE_PAUSED,
                            positionMs(),
                            playing ? AudioFx.currentSpeed(this)
                                    : 0f)
                    .build());
            android.os.Bundle extras = new android.os.Bundle();
            extras.putInt("repeat", repeat);
            extras.putBoolean("shuffle", shuffle);
            extras.putBoolean("autoplay", autoplay);
            session.setExtras(extras);
            // Antrean sesi dibatasi jendela di sekitar lagu
            // sekarang supaya antrean >300 tidak membebani
            // binder/AVRCP; id item = indeks antrean.
            List<MediaSession.QueueItem> items =
                    new ArrayList<>();
            synchronized (queue) {
                int from = Math.max(0, index - 25);
                int to = Math.min(queue.size(), index + 26);
                for (int i = from; i < to; i++) {
                    InnerTube.Song q = queue.get(i);
                    items.add(new MediaSession.QueueItem(
                            new MediaMetadata.Builder()
                                    .putString(MediaMetadata
                                            .METADATA_KEY_TITLE,
                                            q.title)
                                    .putString(MediaMetadata
                                            .METADATA_KEY_ARTIST,
                                            q.artist)
                                    .putLong(MediaMetadata
                                            .METADATA_KEY_DURATION,
                                            q.durationSec * 1000L)
                                    .build()
                                    .getDescription(),
                            i));
                }
            }
            session.setQueue(items);
            session.setQueueTitle("Antrean");
        }
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        fetchArtwork(song);
    }

    private String artworkFetchingFor = "";
    private String artworkFailedFor = "";
    private long artworkFailedAtMs = 0;

    private void fetchArtwork(InnerTube.Song song) {
        if (song == null || song.thumbnail == null || song.thumbnail.isEmpty()) return;
        if (song.videoId.equals(artworkFor)) return;
        if (song.videoId.equals(artworkFetchingFor)) return;
        if (song.videoId.equals(artworkFailedFor)
                && System.currentTimeMillis()
                        - artworkFailedAtMs < 60000) return;
        // Offline: tidak ada fetch jaringan sama sekali.
        if (AudioFx.isOfflineMode(this)) return;
        final String vid = song.videoId;
        String size = AudioFx.dataSaverOnMobile(this)
                ? "=w256-h256" : "=w512-h512";
        final String url = song.thumbnail.replaceAll(
                "=w\\d+-h\\d+", size);
        artworkFetchingFor = vid;
        io.execute(() -> {
            boolean ok = false;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(15000);
                try (InputStream in = c.getInputStream()) {
                    Bitmap bmp = BitmapFactory.decodeStream(in);
                    if (bmp != null) {
                        ok = true;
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
            final boolean okFinal = ok;
            main.post(() -> {
                if (vid.equals(artworkFetchingFor)) {
                    artworkFetchingFor = "";
                }
                if (!okFinal) {
                    artworkFailedFor = vid;
                    artworkFailedAtMs =
                            System.currentTimeMillis();
                }
            });
        });
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Aplikasi di-swipe saat jeda: jangan tinggalkan
        // service+sesi+fokus zombie (F25), tetapi jangan
        // hapus antrean tersimpan -- minibar harus kembali
        // saat dibuka lagi. Saat bunyi, pemutaran latar
        // diteruskan.
        if (!playing && !buffering) {
            stopAndClear(false);
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            clearMemoryCaches();
        }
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
        stateIo.shutdownNow();
        cancelPendingStats();
        // Statis tidak basi sesudah service mati (F24):
        // antrean persisten tetap untuk pemulihan,
        // keadaan bunyi direset jujur.
        playing = false;
        buffering = false;
        wantPlay = false;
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
            PlayerService svc = instance;
            o.put("speed", svc == null ? 1.0
                    : AudioFx.currentSpeed(svc));
            o.put("sleepTimerRemainingMs",
                    sleepTimerRemainingMs());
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

    /** Jendela antrean untuk UI antrean >300 baris:
     *  {start,total,index,items[]} tanpa menyalin
     *  seluruh antrean tiap refresh. */
    public static String queueWindowJson(int center,
                                         int radius) {
        try {
            JSONObject o = new JSONObject();
            JSONArray a = new JSONArray();
            synchronized (queue) {
                int c = center >= 0 ? center : index;
                int r = Math.max(10, radius);
                int from = Math.max(0, c - r);
                int to = Math.min(queue.size(), c + r + 1);
                for (int i = from; i < to; i++) {
                    a.put(queue.get(i).toJson());
                }
                o.put("start", from);
                o.put("total", queue.size());
                o.put("index", index);
            }
            o.put("items", a);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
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
        // URL buruk berumur: 403 dinding lama, gangguan
        // transien sebentar; refresh URL sama boleh
        // dicoba lagi (mega4#5).
        private final Map<String, Long> badUntil =
                new HashMap<>();
        private volatile long lastReadChunk = -1;

        private boolean isBad(String url) {
            Long until = badUntil.get(url);
            if (until == null) return false;
            if (System.currentTimeMillis() >= until) {
                badUntil.remove(url);
                return false;
            }
            return true;
        }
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
                badUntil.remove(st.url);
                if (!addToPool(st, true)) {
                    // URL sama sudah di pool: bad-nya
                    // dibersihkan di atas, itu gunanya.
                    return true;
                }
                goodIdx = 0;
                return true;
            }
        }

        private boolean hasUntriedAuthMusic() {
            for (InnerTube.Stream st : pool) {
                if (st.authenticatedMusic
                        && !isBad(st.url)) return true;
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
                if (closed) throw new IOException("closed");
                long pos = position + done;
                long chunkIndex = pos / CHUNK;
                lastReadChunk = chunkIndex;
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
                    // Prefetch basi jauh dari posisi baca
                    // terbaru (seek) tidak mengantre di
                    // depan fetch seek (G23).
                    if (lastReadChunk >= 0
                            && Math.abs(index - lastReadChunk)
                                    > 3) {
                        return;
                    }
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
                    if (closed) throw new IOException("closed");
                    if (tries >= MAX_URL_TRIES_PER_CHUNK) break;
                    InnerTube.Stream st = pool.get(idx);
                    if (isBad(st.url)) continue;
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
                        if (closed) throw e;
                        boolean is403 = e.getMessage() != null
                                && e.getMessage().startsWith("HTTP 403");
                        badUntil.put(st.url,
                                System.currentTimeMillis()
                                        + (is403 ? 600000
                                                : 30000));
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
                    if (fresh != null && !fresh.isEmpty()
                            && !closed) {
                        int before = pool.size();
                        boolean clearedBad = false;
                        for (InnerTube.Stream st : fresh) {
                            if (st != null && st.url != null
                                    && badUntil.remove(st.url)
                                            != null) {
                                clearedBad = true;
                            }
                            addToPool(st, false);
                        }
                        if (pool.size() > before
                                || clearedBad) {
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
            int subRequests = 0;
            long deadline = System.currentTimeMillis() + 25000;
            while (pos <= end) {
                if (closed) throw new IOException("closed");
                // Progres 1 byte/respons tidak boleh jadi
                // ratusan ribu request (mega4#6).
                if (++subRequests > 64
                        || System.currentTimeMillis()
                                > deadline) {
                    throw new IOException("sub-range berlebih");
                }
                byte[] part = fetchRange(st, pos, end, readTimeoutMs);
                if (part.length < 1024 && pos + part.length <= end) {
                    if (++stalls > 8) {
                        throw new IOException("range terlalu kecil");
                    }
                }
                if (part.length == 0) {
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
                        && st.clientName.contains("MUSIC")
                        && cookieAllowedFor(st.url)) {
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
