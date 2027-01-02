package com.denny.music;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Native shell (v1.0.9, full native): 5 tabs with Apple-style dock
 * pill animation, scroll compact morph, mini player, account sheet.
 * WebView remains only for Google login + one-shot localStorage
 * export for upgraders. See NATIVE-SPEC-v1.0.9.md.
 */
public class MainActivity extends Activity implements Host {

    private static final int TAB_HOME = 0, TAB_EXPLORE = 1, TAB_RADIO = 2,
            TAB_LIBRARY = 3, TAB_SEARCH = 4;
    private static final String[] TAB_LABELS =
            {"Beranda", "Jelajahi", "Radio", "Perpus", "Cari"};
    private static final int[] TAB_ICONS = {Ui.IconView.HOME,
            Ui.IconView.EXPLORE, Ui.IconView.RADIO, Ui.IconView.LIBRARY,
            Ui.IconView.SEARCH};

    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean dark = false;
    private String builtLang = "id";
    private int builtContentVersion = 0;
    private int insetTop = 0, insetBottom = 0;
    private int insetLeft = 0, insetRight = 0;

    private FrameLayout root;
    private FrameLayout tabContainer;
    private FrameLayout offlineOverlay;
    private boolean offlineWasActive = false;
    private Host.TabPage[] pages = new Host.TabPage[5];
    private int activeTab = TAB_HOME;
    /** Riwayat tab untuk tombol kembali HP: kembali ke
     *  tab sebelumnya satu langkah, bukan langsung
     *  Beranda. Tanpa duplikat berurutan. */
    private final java.util.ArrayDeque<Integer> tabHistory =
            new java.util.ArrayDeque<>();
    private boolean tabHistoryReady = false;

    private FrameLayout dockWrap;
    private LinearLayout dockBar;
    private View dockPill;
    private LinearLayout[] dockItems = new LinearLayout[5];
    private Ui.IconView[] dockIcons = new Ui.IconView[5];
    private TextView[] dockLabels = new TextView[5];
    private FrameLayout mini;
    private Ui.RoundImage miniCover;
    private TextView miniTitle, miniArtist;
    private LinearLayout miniMeta;
    private Ui.IconView miniPlayIcon;
    private FrameLayout miniNextBtn;
    private Ui.Spinner miniSpinner;
    private FrameLayout compactActiveCircle, compactSearchCircle;
    private Ui.IconView compactActiveIcon;
    private boolean compact = false;
    // v1.0.10: continuous morph progress 0 (full dock) .. 1 (compact
    // circles + mini pill), driven by accumulated scroll delta so a
    // slow scroll moves it too (was: per-event dy threshold of 10dp,
    // which slow scrolling never reached, so nothing moved).
    private float compactProgress = 0f;
    // v1.29.2 (Denny, mock GIF disetujui): di tab Cari
    // keadaan menyusut tidak punya lingkaran Cari dobel
    // di kiri; minibar melebar panjang di kiri dan Cari
    // tinggal satu lingkaran di kanan. Faktor ini
    // dianimasikan sendiri supaya ganti tab saat sudah
    // menyusut juga mulus, bukan melompat.
    private float searchCompactF = 0f;
    private ValueAnimator searchCompactAnim;
    private ValueAnimator compactAnim;
    private Runnable compactSnap;
    private boolean hasSong = false;
    private String miniForVid = "";
    private String miniForThumb = "";
    private String miniLabel = "";
    private FrameLayout dockHolderView;
    private LinearLayout homeCol;
    private Toast lastToast;
    private ValueAnimator pillAnim;
    private int lastHoverTab = -1;
    private int pollTick = 0;
    private long playItemGen = 0;
    private long lastNavAt = 0;
    private String lastNavKey = "";

    private JSONObject account;
    private int accountGen = 0;
    private String lastAccountSig = null;
    private ExplorePages explorePages;
    private WebView exportWeb;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            try { refreshMini(); } catch (Throwable ignored) {}
            // Cek akun (hash cookie) + overlay offline
            // cukup 2 detik sekali, bukan tiap 500ms.
            if ((pollTick++ & 3) == 0) {
                try { updateOfflineOverlay(); }
                catch (Throwable ignored) {}
                try { checkAccountChanged(); }
                catch (Throwable ignored) {}
            }
            main.postDelayed(this, 500);
        }
    };

    // ---- Host ---------------------------------------------------------------

    @Override public Context ctx() { return this; }
    @Override public boolean dark() { return dark; }
    @Override public int insetTop() { return insetTop; }
    @Override public int insetBottom() { return insetBottom; }

    @Override
    public void playSongs(List<InnerTube.Song> songs, int index) {
        if (songs == null || songs.isEmpty()) return;
        try {
            // Antrean raksasa lewat Intent bisa kena
            // TransactionTooLarge dan seluruh playlist
            // gagal putar: kirim jendela di sekitar lagu
            // terpilih (maks 400) dengan indeks disesuaikan.
            int idx = Math.max(0, Math.min(index, songs.size() - 1));
            List<InnerTube.Song> window = songs;
            if (songs.size() > 400) {
                int from = Math.max(0, Math.min(idx - 100,
                        songs.size() - 400));
                window = songs.subList(from, from + 400);
                idx -= from;
            }
            JSONArray arr = new JSONArray();
            for (InnerTube.Song s : window) arr.put(s.toJson());
            Intent i = new Intent(this, PlayerService.class);
            i.setAction(PlayerService.ACTION_PLAY_QUEUE);
            i.putExtra("queue", arr.toString());
            i.putExtra("index", idx);
            startServiceCompat(i);
        } catch (Throwable t) {
            toast("Lagu gagal diputar");
        }
    }

    @Override
    public void playItem(Api.Item item, List<Api.Item> context) {
        if (item == null) return;
        // Pilihan terbaru menang untuk muatan async di bawah.
        final long gen = ++playItemGen;
        if ("song".equals(item.kind)) {
            List<InnerTube.Song> songs = new ArrayList<>();
            int index = -1;
            if (context != null && !context.isEmpty()) {
                int firstMatch = -1;
                for (Api.Item c : context) {
                    if ("song".equals(c.kind) && !c.videoId.isEmpty()) {
                        if (c == item) index = songs.size();
                        else if (firstMatch < 0
                                && c.videoId.equals(item.videoId)) {
                            firstMatch = songs.size();
                        }
                        songs.add(c.toSong());
                    }
                }
                if (index < 0) index = firstMatch;
            }
            if (index < 0) {
                // Item di luar konteks: putar lagu itu saja,
                // bukan lagu pertama konteks (dulu index
                // bawaan 0 memutar lagu yang salah).
                songs.clear();
                if (item.videoId != null && !item.videoId.isEmpty()) {
                    songs.add(item.toSong());
                }
                index = 0;
            }
            if (!songs.isEmpty()) playSongs(songs, index);
            return;
        }
        Ui.io(() -> {
            List<Api.Item> found = Api.browseSongs(item);
            List<InnerTube.Song> songs = new ArrayList<>();
            for (Api.Item c : found) {
                if ("song".equals(c.kind) && !c.videoId.isEmpty()) {
                    songs.add(c.toSong());
                }
            }
            Ui.main(() -> {
                // Ketukan yang lebih baru sudah menang.
                if (gen != playItemGen || isFinishing()) return;
                if (!songs.isEmpty()) playSongs(songs, 0);
                else if (item.videoId != null
                        && !item.videoId.isEmpty()) {
                    // Kartu Dengarkan lagi tanpa identitas
                    // halaman tetap lagu yang bisa diputar
                    // dari videoId benihnya, bukan halaman
                    // kosong Coba lagi.
                    List<InnerTube.Song> seed = new ArrayList<>();
                    seed.add(item.toSong());
                    playSongs(seed, 0);
                } else toast("Tidak ada lagu yang bisa diputar");
            });
        });
    }

    /** Ketuk dobel tidak menumpuk Activity yang sama. */
    private boolean navDebounced(String key) {
        long now = System.currentTimeMillis();
        if (key.equals(lastNavKey) && now - lastNavAt < 700) {
            return true;
        }
        lastNavKey = key;
        lastNavAt = now;
        return false;
    }

    @Override
    public void openItem(Api.Item item) {
        if (item == null) return;
        if (!"song".equals(item.kind) && navDebounced("open:"
                + item.kind + ":" + item.browseId + ":"
                + item.playlistId + ":" + item.videoId)) return;
        if ("song".equals(item.kind)) {
            playItem(item, null);
            return;
        }
        try {
            Intent i = new Intent(this, DetailActivity.class);
            i.putExtra("tab", activeTab);
            i.putExtra("kind", item.kind);
            i.putExtra("browseId", item.browseId);
            i.putExtra("playlistId", item.playlistId);
            i.putExtra("videoId", item.videoId);
            i.putExtra("title", item.title);
            i.putExtra("subtitle", item.subtitle);
            i.putExtra("thumbnail", item.thumbnail);
            i.putExtra("artist", InnerTube.cleanArtistText(
                    item.artist == null ? "" : item.artist,
                    item.artistId == null ? ""
                            : item.artistId));
            i.putExtra("artistId", item.artistId);
            i.putExtra("album", InnerTube.cleanAlbumText(
                    item.album == null ? "" : item.album,
                    item.albumId == null ? "" : item.albumId));
            i.putExtra("albumId", item.albumId);
            i.putExtra("displayArtist",
                    InnerTube.cleanDisplayArtistText(
                            item.displayArtist == null ? ""
                                    : item.displayArtist,
                            item.artistId == null ? ""
                                    : item.artistId));
            // Identitas halaman utuh (params mix/playlist
            // tidak hilang di Intent = halaman kosong).
            i.putExtra("params", item.params);
            i.putExtra("pageType", item.pageType);
            i.putExtra("setVideoId", item.setVideoId);
            i.putExtra("musicVideoType", item.musicVideoType);
            i.putExtra("durationSec", item.durationSec);
            i.putExtra("owned", item.owned);
            i.putExtra("ownedKnown", item.ownedKnown);
            startActivity(i);
            overridePendingTransition(0, 0);
        } catch (Throwable t) {
            toast("Halaman gagal dibuka");
        }
    }

    @Override
    public void songMenu(InnerTube.Song song) {
        try { SongMenu.show(this, song, false); } catch (Throwable t) {
            toast("Menu gagal dibuka");
        }
    }

    @Override
    public void songMenuLong(InnerTube.Song song) {
        try { SongMenu.show(this, song, true); } catch (Throwable t) {
            toast("Menu gagal dibuka");
        }
    }

    @Override
    public void toast(String msg) {
        main.post(() -> {
            try {
                // Toast baru membatalkan toast basi yang
                // masih antre, tidak menunggu giliran.
                if (lastToast != null) lastToast.cancel();
                lastToast = Toast.makeText(this, Lang.t(this, msg),
                        Toast.LENGTH_SHORT);
                lastToast.show();
            } catch (Throwable ignored) {}
        });
    }

    @Override
    public String accountName() {
        if (!Auth.isLoggedIn(this)) return "";
        return account == null ? "" : account.optString("name");
    }

    @Override
    public String accountPhoto() {
        if (!Auth.isLoggedIn(this)) return "";
        return account == null ? "" : account.optString("photo");
    }

    /** Tanda sesi akun: berubah saat keluar/ganti akun.
     *  Cookie di-hash, tidak pernah ditampilkan/disimpan
     *  apa adanya di UI. */
    private String accountSig() {
        try {
            if (!Auth.isLoggedIn(this)) return "";
            // Identitas akun, bukan hash cookie utuh:
            // rotasi cookie akun yang sama tidak lagi
            // dianggap ganti akun (buang cache+rebuild).
            String handle = account == null ? ""
                    : account.optString("handle");
            return "akun:" + accountName() + "|" + handle
                    + "|" + accountPhoto();
        } catch (Throwable t) {
            return "";
        }
    }

    @Override
    public String accountKey() { return accountSig(); }

    /** Akun berubah (keluar/ganti/masuk): UI + cache akun
     *  lama dibuang, tab dimuat ulang untuk akun sekarang. */
    private void checkAccountChanged() {
        String sig = accountSig();
        if (lastAccountSig == null) {
            lastAccountSig = sig;
            return;
        }
        if (sig.equals(lastAccountSig)) return;
        lastAccountSig = sig;
        accountGen++;
        if (sig.isEmpty()) {
            account = null;
            NativeData.setRaw(this, NativeData.KEY_ACCOUNT, "null");
        }
        Api.clearContentCaches(this);
        getSharedPreferences("native_ui", MODE_PRIVATE).edit()
                .remove("homeCacheAccountSig").apply();
        rebuildShellForTheme();
        refreshAllTabs();
        if (!sig.isEmpty()) fetchAccount();
    }

    @Override
    public void avatarClicked() {
        if (navDebounced("settings")) return;
        // v1.5.7 (Denny): klik avatar di Beranda / di mana pun
        // langsung masuk menu Pengaturan (tema, keluar akun,
        // diagnostik ada di dalam sana).
        try {
            startActivity(new Intent(this, SettingsActivity.class));
            overridePendingTransition(0, 0);
        } catch (Throwable t) {
            showAccountSheet();
        }
    }

    @Override
    // v1.2.0 klarifikasi Denny: letak bottom/mini bar tetap di
    // semua halaman (tidak ikut transisi), tapi perilaku scroll
    // tetap morph menyusut/mengembang seperti sebelumnya.
    public void registerScroll(View scrollView) {
        if (scrollView == null) return;
        scrollView.setOnScrollChangeListener((v, x, y, ox, oy) -> {
            int dy = y - oy;
            if (!hasSong) {
                if (compactProgress != 0f) setCompact(false);
                return;
            }
            if (y <= Ui.dp(this, 8)) {
                if (compactProgress != 0f) setCompact(false);
                return;
            }
            // Accumulate every small delta: ~140dp of scrolling in
            // either direction drives the morph fully, following the
            // finger even on a slow scroll. Snap to the nearest end
            // shortly after scrolling stops.
            if (compactAnim != null) compactAnim.cancel();
            float next = compactProgress + dy / (float) Ui.dp(this, 140);
            next = Math.max(0f, Math.min(1f, next));
            if (next != compactProgress) applyCompactProgress(next);
            if (compactSnap == null) {
                compactSnap = () -> {
                    if (compactProgress > 0f && compactProgress < 1f) {
                        setCompact(compactProgress >= 0.5f);
                    }
                };
            }
            main.removeCallbacks(compactSnap);
            main.postDelayed(compactSnap, 160);
        });
    }

    private void startServiceCompat(Intent i) {
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable t) {
            try { startService(i); } catch (Throwable ignored) {}
        }
    }

    // ---- lifecycle ----------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.refreshAccent(this);
        InnerTube.appContext = getApplicationContext();
        InnerTube.authCookie = Auth.cookie(this);
        PlayerService.autoplay = SettingsActivity.savedAutoplay(this);
        dark = NativeData.isDark(this);
        builtLang = Lang.code(this);
        builtContentVersion = getSharedPreferences(
                SettingsActivity.PREFS, MODE_PRIVATE)
                .getInt("contentVersion", 0);
        loadAccountCache();
        lastAccountSig = accountSig();
        setupWindow();
        buildShell();
        // Tab awal dari Pengaturan; extra intent (dari
        // halaman detail dll) menang; keadaan tersimpan
        // (recreate/rotasi/proses mati) memulihkan tab +
        // riwayat + morph terakhir.
        int startTab = getSharedPreferences(
                SettingsActivity.PREFS, MODE_PRIVATE)
                .getInt("startTab", TAB_HOME);
        if (savedInstanceState != null
                && !getIntent().hasExtra("tab")) {
            startTab = savedInstanceState.getInt("activeTab",
                    startTab);
            int[] hist = savedInstanceState
                    .getIntArray("tabHistory");
            if (hist != null) {
                for (int i = hist.length - 1; i >= 0; i--) {
                    tabHistory.push(hist[i]);
                }
            }
            compactProgress = Math.max(0f, Math.min(1f,
                    savedInstanceState.getFloat(
                            "compactProgress", 0f)));
        }
        selectTab(Math.max(0, Math.min(4,
                getIntent().getIntExtra("tab", startTab))), false);
        tabHistoryReady = true;
        // Minibar pulih sesudah aplikasi terbunuh total:
        // keadaan antrean memang tersimpan, tetapi restore
        // hanya jalan di PlayerService.onCreate yang tidak
        // pernah dimulai saat membuka aplikasi. Mulai
        // service hanya bila ada keadaan tersimpan (minibar
        // memang ada sebelum terbunuh); bila pengguna sudah
        // menutup antrean sendiri keadaannya kosong, jadi
        // tidak muncul lagi. Pulih dalam keadaan jeda,
        // tidak bunyi sendiri.
        if (PlayerService.currentSong() == null
                && NativeData.loadPlayerState(this) != null) {
            try {
                startService(new Intent(this,
                        PlayerService.class));
            } catch (Throwable ignored) {}
        }
        if (compactProgress > 0f) {
            root.post(() -> applyCompactProgress(compactProgress));
        }
        // Bahasa/wilayah konten Otomatis dari lokasi:
        // dicek sekali saat aplikasi dibuka (tanpa
        // pelacakan latar belakang terus-menerus).
        final String countryBefore =
                ContentLocale.autoCountry(this);
        ContentLocale.refreshFromLocation(this, () -> {
            // Negara otomatis berubah saat aplikasi dibuka:
            // isi tab dimuat ulang, bukan menunggu refresh
            // manual/buka lagi.
            if (!isFinishing() && !ContentLocale.autoCountry(this)
                    .equals(countryBefore)) {
                refreshAllTabs();
            }
        });
        // Animasi pembuka/splash dihapus (Denny: kadang
        // keluar). Cold start langsung Beranda. Cek update
        // selalu dipanggil di sini; Updater yang membedakan
        // peluncuran baru / proses baru (cek) dari recreate
        // seproses (tidak cek lagi) -- gate savedInstanceState
        // di sini dulu membuat restore sesudah proses mati
        // tidak pernah mengecek.
        Updater.checkColdStart(MainActivity.this,
                savedInstanceState != null);
        schedulePrefetch();
        runOneShotExport();
        if (Auth.isLoggedIn(this)) fetchAccount();
        String crash = MusicApp.consumeLastCrashSummary(this);
        if (crash != null) toast("Catatan crash terakhir: " + crash);
        // Izin notifikasi diminta sekali saja; penolakan
        // tidak diminta ulang tiap cold start/recreate.
        android.content.SharedPreferences uiPrefs =
                getSharedPreferences("native_ui", MODE_PRIVATE);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
                && !uiPrefs.getBoolean("notifAsked", false)) {
            uiPrefs.edit().putBoolean("notifAsked", true).apply();
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }
    }

    private boolean prefetchScheduled = false;

    /**
     * Panaskan data tab/halaman lain bertahap sesudah Beranda
     * tampil (Denny: loading tiap tab/halaman dipercepat),
     * supaya ketukan pertama ke Jelajahi/Radio/Perpus/
     * Eksplorasi langsung tampil dari cache, bukan spinner.
     * Bertahap supaya tidak merebut bandwidth muatan Beranda;
     * permintaan yang sama dari UI berbagi muatan (dedupe Api).
     */
    private void schedulePrefetch() {
        if (prefetchScheduled) return;
        prefetchScheduled = true;
        // Cari: halaman dibangun duluan (lokal, tanpa jaringan)
        // supaya ketukan pertama langsung keluar.
        main.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (pages[TAB_SEARCH] == null) {
                pages[TAB_SEARCH] = createPage(TAB_SEARCH);
                try { pages[TAB_SEARCH].view(); }
                catch (Throwable ignored) {}
            }
        }, 1200);
        main.postDelayed(() -> prefetch(Api::prefetchExplore), 4000);
        main.postDelayed(() -> prefetch(Api::prefetchRadio), 9000);
        main.postDelayed(() -> prefetch(Api::prefetchLibrary), 16000);
        main.postDelayed(
                () -> prefetch(Api::prefetchExplorePages), 24000);
    }

    private void prefetch(Runnable work) {
        if (isFinishing() || isDestroyed()) return;
        if (AudioFx.isOfflineMode(this)) return;
        // Hemat data di seluler: prefetch tab lain tidak
        // membakar kuota sebelum diminta.
        if (AudioFx.dataSaverOnMobile(this)) return;
        Ui.io(work);
    }

    private void setupWindow() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        w.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        } else {
            w.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        applyBarColors();
    }

    private void applyBarColors() {
        // Tema gelap: ikon status bar putih; terang: hitam.
        Ui.applySystemBars(getWindow(), dark);
    }

    @Override
    public void onConfigurationChanged(
            android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Resize/split/fold tanpa recreate: oval + morph
        // + backdrop mengikuti ukuran jendela baru.
        if (root != null) {
            root.post(() -> {
                applyDockInsets();
                movePill(activeTab, false);
                Ui.refreshFrosted(mini);
                if (dockHolderView instanceof ViewGroup
                        && ((ViewGroup) dockHolderView)
                                .getChildCount() > 0) {
                    Ui.refreshFrosted(((ViewGroup) dockHolderView)
                            .getChildAt(0));
                }
            });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.hasExtra("tab")) {
            selectTab(Math.max(0, Math.min(4,
                    intent.getIntExtra("tab", TAB_HOME))), true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // v1.7.6: tema/bahasa dari Pengaturan diterapkan di
        // semua tempat -- shell dibangun ulang saat berubah.
        boolean nowDark = NativeData.isDark(this);
        int contentVersion = getSharedPreferences(
                SettingsActivity.PREFS, MODE_PRIVATE)
                .getInt("contentVersion", 0);
        if (root != null && (nowDark != dark
                || !Lang.code(this).equals(builtLang)
                || contentVersion != builtContentVersion)) {
            // Tema/bahasa aplikasi/bahasa-wilayah konten
            // berubah: tab dibangun ulang, isi dimuat
            // ulang dengan bahasa/wilayah baru.
            dark = nowDark;
            builtLang = Lang.code(this);
            builtContentVersion = contentVersion;
            applyBarColors();
            rebuildShellForTheme();
        }
        checkAccountChanged();
        // v1.5.7 (Denny): dialog pembaruan hanya saat aplikasi
        // baru dibuka, jangan setiap saat -- tidak ada cek
        // baru di resume. deliverPendingUpdate hanya
        // menyampaikan hasil cek cold-start yang tertunda
        // (activity belum fokus / aplikasi sempat di latar),
        // dan hanya bila installer pending tidak dibuka.
        if (!Updater.resumePendingInstall(this)) {
            Updater.deliverPendingUpdate(this);
        }
        main.removeCallbacks(poll);
        main.post(poll);
        try {
            String pending = NativeData.consumePendingWebAction();
            if (pending != null && !pending.isEmpty()) handlePending(pending);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onPause() {
        Ui.capturePageUnder(this);
        main.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("activeTab", activeTab);
        int[] hist = new int[tabHistory.size()];
        int i = 0;
        for (Integer t : tabHistory) hist[i++] = t;
        outState.putIntArray("tabHistory", hist);
        outState.putFloat("compactProgress", compactProgress);
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(poll);
        if (compactSnap != null) main.removeCallbacks(compactSnap);
        if (compactAnim != null) compactAnim.cancel();
        if (searchCompactAnim != null) searchCompactAnim.cancel();
        if (pillAnim != null) pillAnim.cancel();
        destroyExportWeb();
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            Ui.trimFrosted();
        }
    }

    @Override
    public void onBackPressed() {
        if (activeTab == TAB_HOME && explorePages != null
                && explorePages.handleBack()) return;
        // Overlay/subhalaman di dalam tab aktif dulu
        // (mis. overlay Perpus), baru riwayat tab.
        Host.TabPage page = pages[activeTab];
        if (page != null) {
            try {
                if (page.handleBack()) return;
            } catch (Throwable ignored) {}
        }
        if (offlineOverlay != null
                && offlineOverlay.getVisibility() == View.VISIBLE
                && activeTab != TAB_LIBRARY) {
            selectTab(TAB_LIBRARY, true);
            return;
        }
        if (compactProgress >= 0.5f) {
            setCompact(false);
            return;
        }
        // Kembali mengikuti riwayat tab satu langkah.
        while (!tabHistory.isEmpty()) {
            int prev = tabHistory.pop();
            if (prev != activeTab) {
                selectTab(prev, true, false);
                return;
            }
        }
        moveTaskToBack(true);
    }

    @Override
    public void startActivityForResult(Intent intent,
                                       int requestCode) {
        super.startActivityForResult(intent, requestCode);
        // Halaman login meluncur masuk sendiri (level
        // konten, Beta v1.29.32); jendela tidak ikut
        // beranimasi sistem.
        if (requestCode == 42) overridePendingTransition(0, 0);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 42) {
            boolean ok = resultCode == RESULT_OK && Auth.isLoggedIn(this);
            if (ok) {
                InnerTube.authCookie = Auth.cookie(this);
                accountGen++;
                lastAccountSig = accountSig();
                Api.clearContentCaches(this);
                fetchAccount();
                rebuildShellForTheme();
                refreshAllTabs();
                toast("Berhasil masuk ke YouTube Music");
            } else if (resultCode == RESULT_CANCELED
                    && Auth.isLoggedIn(this)) {
                // Batal login opsional saat sudah masuk:
                // bukan kegagalan, tidak perlu toast.
            } else {
                toast("Login belum berhasil. Coba lagi ya");
            }
        }
    }

    private void handlePending(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String type = o.optString("type");
            if ("artist".equals(type) || "album".equals(type)
                    || "browse".equals(type)) {
                Api.Item item = new Api.Item();
                item.kind = "artist".equals(type) ? "artist"
                        : "album".equals(type) ? "album" : "playlist";
                item.browseId = o.optString("browseId");
                item.playlistId = o.optString("playlistId");
                item.title = o.optString("title");
                if (!item.browseId.isEmpty() || !item.playlistId.isEmpty()) {
                    openItem(item);
                }
            } else if ("addToPlaylist".equals(type)
                    || "radio".equals(type)) {
                // handBack pemutar mengirim {"type","song":{...}};
                // dulu radio hanya pindah tab dan addToPlaylist
                // tidak ditangani sama sekali (diam). Sekarang
                // keduanya benar-benar dijalankan dari lagu itu.
                JSONObject songJson = o.optJSONObject("song");
                InnerTube.Song song = songJson == null ? null
                        : InnerTube.Song.fromJson(songJson);
                if (song == null || song.videoId.isEmpty()) {
                    if ("radio".equals(type)) selectTab(TAB_RADIO, true);
                } else if ("addToPlaylist".equals(type)) {
                    SongMenu.showPlaylists(this, song, false);
                } else {
                    SongMenu.startRadio(this, song);
                }
            } else if ("favoritesChanged".equals(type)) {
                if (pages[TAB_LIBRARY] != null) pages[TAB_LIBRARY].refresh(true);
            }
        } catch (Throwable ignored) {}
    }

    private void refreshAllTabs() {
        for (Host.TabPage p : pages) {
            if (p != null) {
                try { p.refresh(true); } catch (Throwable ignored) {}
            }
        }
    }

    // ---- account --------------------------------------------------------------

    private void loadAccountCache() {
        try {
            if (!Auth.isLoggedIn(this)) {
                account = null;
                return;
            }
            String raw = NativeData.accountJson(this);
            if (raw != null && raw.startsWith("{")) account = new JSONObject(raw);
        } catch (Throwable t) {
            account = null;
        }
    }

    private void fetchAccount() {
        final int gen = ++accountGen;
        final String sigAtStart = accountSig();
        Ui.io(() -> {
            try {
                JSONObject root = InnerTube.postYtm("account/account_menu",
                        new JSONObject());
                JSONObject head = root == null ? null
                        : findObject(root, "activeAccountHeaderRenderer");
                if (head == null) return;
                if (gen != accountGen
                        || !sigAtStart.equals(accountSig())) return;
                JSONObject photoObj = head.optJSONObject("accountPhoto");
                String url = "";
                if (photoObj != null) {
                    JSONArray thumbs = photoObj.optJSONArray("thumbnails");
                    if (thumbs != null && thumbs.length() > 0) {
                        JSONObject last = thumbs.optJSONObject(thumbs.length() - 1);
                        if (last != null) url = last.optString("url");
                    }
                }
                String name = runsText(
                        head.optJSONObject("accountName"));
                String handle = runsText(head.optJSONObject("email"));
                if (handle.isEmpty()) {
                    handle = runsText(head.optJSONObject("channelHandle"));
                }
                if (handle.isEmpty()) {
                    handle = runsText(head.optJSONObject("accountByline"));
                }
                String photo = Img.thumb(url, 160);
                // Respons kosong tidak menimpa cache akun
                // yang baik; handle lama dipertahankan bila
                // respons baru tidak membawanya.
                if (name.isEmpty() && photo.isEmpty()
                        && handle.isEmpty()) return;
                if (account != null) {
                    if (name.isEmpty()) {
                        name = account.optString("name");
                    }
                    if (handle.isEmpty()) {
                        handle = account.optString("handle");
                    }
                    if (photo.isEmpty()) {
                        photo = account.optString("photo");
                    }
                }
                JSONObject acc = new JSONObject();
                acc.put("name", name);
                acc.put("handle", handle);
                acc.put("photo", photo);
                if (gen != accountGen
                        || !sigAtStart.equals(accountSig())) return;
                NativeData.setRaw(this, NativeData.KEY_ACCOUNT, acc.toString());
                Ui.main(() -> {
                    if (gen != accountGen
                            || !sigAtStart.equals(accountSig())) return;
                    boolean changed = account == null
                            || !acc.optString("name").equals(
                                    account.optString("name"))
                            || !acc.optString("handle").equals(
                                    account.optString("handle"))
                            || !acc.optString("photo").equals(
                                    account.optString("photo"));
                    account = acc;
                    lastAccountSig = accountSig();
                    if (changed) rebuildShellForTheme();
                });
            } catch (Throwable ignored) {}
        });
    }

    private static JSONObject findObject(Object node, String key) {
        return findObject(node, key, 0);
    }

    private static JSONObject findObject(Object node, String key,
                                         int depth) {
        if (depth > 40) return null;
        try {
            if (node instanceof JSONObject) {
                JSONObject o = (JSONObject) node;
                if (o.optJSONObject(key) != null) return o.optJSONObject(key);
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    JSONObject found = findObject(o.opt(it.next()), key, depth + 1);
                    if (found != null) return found;
                }
            } else if (node instanceof JSONArray) {
                JSONArray a = (JSONArray) node;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject found = findObject(a.opt(i), key, depth + 1);
                    if (found != null) return found;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String runsText(JSONObject o) {
        if (o == null) return "";
        String simple = o.optString("simpleText");
        if (!simple.isEmpty()) return simple;
        StringBuilder sb = new StringBuilder();
        JSONArray runs = o.optJSONArray("runs");
        if (runs != null) {
            for (int i = 0; i < runs.length(); i++) {
                JSONObject r = runs.optJSONObject(i);
                if (r != null) sb.append(r.optString("text"));
            }
        }
        return sb.toString();
    }

    private void showAccountSheet() {
        Ui.P p = Ui.palette(dark);
        boolean loggedIn = Auth.isLoggedIn(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(Ui.dp(this, 22), Ui.dp(this, 18),
                Ui.dp(this, 22), Ui.dp(this, 14));
        panel.setBackground(SongMenu.frostedBg(this, dark)); // v1.6.6 frosted

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout avatarWrap = new FrameLayout(this);
        Ui.RoundImage avatar = new Ui.RoundImage(this, 999);
        avatar.setBackgroundColor(p.surface2);
        avatarWrap.addView(avatar, Ui.matchParent());
        if (!accountPhoto().isEmpty()) {
            Img.load(avatar, accountPhoto(), 128);
        } else if (loggedIn && !accountName().isEmpty()) {
            // Tanpa foto: inisial nama, bukan lingkaran kosong.
            TextView initial = Ui.text(this,
                    accountName().substring(0, 1).toUpperCase(),
                    22, true, p.muted);
            initial.setGravity(Gravity.CENTER);
            avatarWrap.addView(initial, Ui.matchParent());
        }
        head.addView(avatarWrap, new LinearLayout.LayoutParams(
                Ui.dp(this, 52), Ui.dp(this, 52)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.setMarginStart(Ui.dp(this, 14));
        meta.addView(Ui.oneLine(Ui.text(this,
                !loggedIn ? "Belum masuk"
                        : accountName().isEmpty()
                                ? "Akun YouTube Music"
                                : accountName(),
                18, true, p.text)));
        String handle = account == null ? "" : account.optString("handle");
        meta.addView(Ui.oneLine(Ui.text(this,
                loggedIn && !handle.isEmpty() ? handle : "YouTube Music",
                14, false, p.muted)));
        head.addView(meta, metaLp);
        panel.addView(head);

        // v1.6.6: popup akun frosted melayang di tengah
        // (showPopup membungkus scroll sendiri). Dialog
        // ditampilkan setelah baris-barisnya ditambahkan di
        // bawah; add() menutup lewat dialogBox.
        final android.app.Dialog[] dialogBox = new android.app.Dialog[1];

        java.util.function.BiConsumer<String, Runnable> add = (label, fn) -> {
            TextView b = Ui.text(this, label, 16.5f, false, p.text);
            b.setPadding(Ui.dp(this, 4), Ui.dp(this, 15),
                    Ui.dp(this, 4), Ui.dp(this, 15));
            b.setMinHeight(Ui.dp(this, 48));
            Ui.a11y(b, label, null);
            // Ripple baris popup akun di foreground; latar
            // frosted panel tidak disentuh.
            Ui.ripple(b, 12, dark);
            b.setOnClickListener(v -> {
                if (dialogBox[0] != null) dialogBox[0].dismiss();
                fn.run();
            });
            panel.addView(b);
        };

        if (!loggedIn) {
            TextView note = Ui.text(this,
                    "Masuk supaya Beranda jadi personal, Perpustakaan "
                            + "terisi, dan foto profilmu tampil di sini. "
                            + "Login-nya langsung di aplikasi ini lewat "
                            + "halaman resmi Google, sama seperti di ByteBeat.",
                    14, false, p.muted);
            note.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
            panel.addView(note);
            add.accept("Masuk dengan Google", () -> startActivityForResult(
                    new Intent(this, WebLoginActivity.class), 42));
            add.accept("Cara lain: masuk pakai kode", () ->
                    startActivityForResult(
                            new Intent(this, LoginActivity.class), 42));
        }
        if (loggedIn && !Auth.hasBearer(this)) {
            // v1.1.2: cookie login alone left songs walled at ~30%;
            // the one-time code login gives the bearer token native
            // MUSIC clients need for full-length playback. Cookie
            // session is kept (dual session).
            TextView note = Ui.text(this,
                    "Supaya lagu bisa diputar sampai habis, aktifkan "
                            + "sekali login pakai kode (akunmu tetap "
                            + "masuk, ini hanya menambah izin putar).",
                    14, false, p.muted);
            note.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
            panel.addView(note);
            add.accept("Aktifkan putar full (login pakai kode)", () ->
                    startActivityForResult(
                            new Intent(this, LoginActivity.class), 42));
        }
        add.accept(dark ? "Tema terang" : "Tema gelap", () -> {
            dark = !dark;
            NativeData.setRaw(this, NativeData.KEY_THEME,
                    JSONObject.quote(dark ? "dark" : "light"));
            applyBarColors();
            rebuildShellForTheme();
            refreshAllTabs();
        });
        if (loggedIn) {
            add.accept("Keluar dari Akun", () -> {
                accountGen++;
                Auth.clear(this);
                InnerTube.authCookie = "";
                CookieManager.getInstance().removeAllCookies(null);
                CookieManager.getInstance().flush();
                account = null;
                lastAccountSig = "";
                NativeData.setRaw(this, NativeData.KEY_ACCOUNT, "null");
                Api.clearContentCaches(this);
                getSharedPreferences("native_ui", MODE_PRIVATE)
                        .edit().remove("homeCacheAccountSig").apply();
                rebuildShellForTheme();
                refreshAllTabs();
                toast("Sudah keluar dari akun");
            });
        }
        TextView version = Ui.text(this, "WaveBeat " + appVersion(), 13,
                false, p.muted);
        version.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), 0, Ui.dp(this, 4));
        panel.addView(version);
        // v1.1.1 diagnostics: compact, secret-free resolve summary
        // (client names/status/flags/offsets only, never cookies,
        // tokens or stream URLs) so a mid-song stall can be
        // screenshotted and diagnosed exactly.
        TextView diag = Ui.text(this,
                "Diagnostik putar terakhir:\n" + InnerTube.diagSummary(),
                11.5f, false, p.muted);
        diag.setPadding(Ui.dp(this, 4), Ui.dp(this, 6),
                Ui.dp(this, 4), Ui.dp(this, 4));
        panel.addView(diag);
        dialogBox[0] = SongMenu.showPopup(this, insetBottom(), panel, true);
    }

    private String appVersion() {
        try {
            android.content.pm.PackageInfo pi = getPackageManager()
                    .getPackageInfo(getPackageName(), 0);
            return pi.versionName + " (" + pi.versionCode + ")";
        } catch (Throwable t) {
            return "";
        }
    }

    // ---- one-shot localStorage export for upgraders ---------------------------

    private void runOneShotExport() {
        try {
            android.content.SharedPreferences flag =
                    getSharedPreferences("native_ui", MODE_PRIVATE);
            if (flag.getBoolean("exported_v109", false)) return;
            exportWeb = new WebView(this);
            WebSettings ws = exportWeb.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);
            exportWeb.addJavascriptInterface(new Object() {
                @JavascriptInterface
                public void exportData(String json) {
                    main.post(() -> {
                        try {
                            if (json == null || json.isEmpty()) return;
                            NativeData.importExportJson(MainActivity.this, json);
                            flag.edit().putBoolean("exported_v109", true).apply();
                            dark = NativeData.isDark(MainActivity.this);
                            loadAccountCache();
                            applyBarColors();
                            rebuildShellForTheme();
                            refreshAllTabs();
                        } catch (Throwable ignored) {}
                        destroyExportWeb();
                    });
                }
            }, "AndroidExport");
            exportWeb.getSettings().setAllowFileAccess(false);
            exportWeb.getSettings().setAllowContentAccess(false);
            exportWeb.setWebViewClient(new WebViewClient() {
                @Override
                public boolean onRenderProcessGone(WebView view,
                        android.webkit.RenderProcessGoneDetail detail) {
                    // Renderer mati tidak membunuh proses
                    // aplikasi/pemutaran; ekspor dicoba lagi
                    // pembukaan berikutnya (flag belum ditulis).
                    destroyExportWeb();
                    return true;
                }
                @Override
                public void onPageFinished(WebView view, String url) {
                    // Semua kunci music-* ikut (dulu hanya 6,
                    // mood-cover/home-cache/antrean tertinggal).
                    view.evaluateJavascript(
                            "(function(){var o={};"
                                    + "for(var i=0;i<localStorage.length;i++){"
                                    + "var k=localStorage.key(i);"
                                    + "if(k&&k.indexOf('music-')===0){"
                                    + "try{o[k]=localStorage.getItem(k)}"
                                    + "catch(e){}}}"
                                    + "AndroidExport.exportData(JSON.stringify(o))})()",
                            null);
                }
            });
            exportWeb.loadUrl("file:///android_asset/index.html");
            main.postDelayed(this::destroyExportWeb, 6000);
        } catch (Throwable t) {
            destroyExportWeb();
        }
    }

    private void destroyExportWeb() {
        if (exportWeb != null) {
            try { exportWeb.destroy(); } catch (Throwable ignored) {}
            exportWeb = null;
        }
    }

    // ---- shell ----------------------------------------------------------------

    private void rebuildShellForTheme() {
        int tab = activeTab;
        pages = new Host.TabPage[5];
        buildShell();
        selectTab(tab, false);
        refreshMini();
    }

    private void buildShell() {
        // v1.5.7 (Denny): mini bar kosong setelah tutup recent
        // app & buka lagi -- shell dibangun ulang (fetchAccount)
        // dengan mini view baru yang kosong, tapi miniForVid
        // masih lagu lama sehingga refreshMini tidak mengisi.
        miniForVid = "";
        miniForThumb = "";
        miniLabel = "";
        lastHoverTab = -1;
        Ui.P p = Ui.palette(dark);
        root = new FrameLayout(this);
        root.setBackgroundColor(p.bg);
        // Bahasa Arab = RTL sungguhan mengikuti bahasa
        // aplikasi (bukan bahasa sistem): baris, rak, dan
        // bottom bar dicerminkan; geometri bar tetap.
        root.setLayoutDirection("ar".equals(Lang.code(this))
                ? View.LAYOUT_DIRECTION_RTL
                : View.LAYOUT_DIRECTION_LTR);
        tabContainer = new FrameLayout(this);
        root.addView(tabContainer, Ui.matchParent());
        offlineOverlay = buildOfflineOverlay(p);
        root.addView(offlineOverlay, Ui.matchParent());

        dockWrap = new FrameLayout(this);
        dockWrap.setClipChildren(false);
        dockWrap.setClipToPadding(false);

        // Mini player (above dock; in compact mode it becomes the pill)
        mini = buildMini(p);
        FrameLayout.LayoutParams miniLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 58));
        miniLp.gravity = Gravity.BOTTOM;
        miniLp.setMarginStart(Ui.dp(this, 16));
        miniLp.setMarginEnd(Ui.dp(this, 16));
        miniLp.bottomMargin = Ui.dp(this, 82);
        dockWrap.addView(mini, miniLp);

        // Compact circles
        compactActiveCircle = buildCompactCircle(p, TAB_ICONS[activeTab]);
        compactActiveIcon = (Ui.IconView) compactActiveCircle.getChildAt(0);
        compactActiveIcon.setIconColor(Ui.tabColor(activeTab));
        Ui.a11y(compactActiveCircle,
                TAB_LABELS[activeTab]
                        + ", tab aktif, ketuk untuk membuka bottom bar",
                null);
        compactActiveCircle.setOnClickListener(v -> setCompact(false));
        FrameLayout.LayoutParams cacLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 58), Ui.dp(this, 58));
        cacLp.gravity = Gravity.BOTTOM | Gravity.START;
        cacLp.setMarginStart(Ui.dp(this, 16));
        cacLp.bottomMargin = Ui.dp(this, 14);
        compactActiveCircle.setVisibility(View.GONE);
        dockWrap.addView(compactActiveCircle, cacLp);

        compactSearchCircle = buildCompactCircle(p, Ui.IconView.SEARCH);
        ((Ui.IconView) compactSearchCircle.getChildAt(0))
                .setIconColor(Ui.tabColor(TAB_SEARCH));
        Ui.a11y(compactSearchCircle, "Cari", null);
        compactSearchCircle.setOnClickListener(v -> {
            setCompact(false);
            selectTab(TAB_SEARCH, true);
        });
        FrameLayout.LayoutParams cscLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 58), Ui.dp(this, 58));
        cscLp.gravity = Gravity.BOTTOM | Gravity.END;
        cscLp.setMarginEnd(Ui.dp(this, 16));
        cscLp.bottomMargin = Ui.dp(this, 14);
        compactSearchCircle.setVisibility(View.GONE);
        dockWrap.addView(compactSearchCircle, cscLp);

        // Dock bar with sliding pill. v1.3.3: pill was added
        // BEFORE dockBar, whose opaque background covered it
        // completely (Denny: oval tidak kelihatan). Layer
        // order is now dock background, oval pill, then the
        // transparent tab row on top, with stronger contrast
        // in both themes like the YT Music reference.
        FrameLayout dockHolder = new FrameLayout(this);
        FrameLayout dockBgView = new FrameLayout(this);
        dockBgView.setBackground(Ui.liquidGlass(this, p, false));
        // v1.3.6: NO elevation here -- elevated bg draws
        // above pill/icons (Z-order), washing the whole
        // dock white (Denny: bottom bar pudar putih).
        // Shadow lives on dockHolder instead.
        dockHolder.addView(dockBgView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64)));
        dockPill = new View(this);
        // v1.7.4 (Denny): oval ala liquid glass juga.
        dockPill.setBackground(Ui.liquidGlassPill(this,
                Ui.palette(dark), false));
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 74), Ui.dp(this, 52));
        pillLp.gravity = Gravity.CENTER_VERTICAL;
        dockHolder.addView(dockPill, pillLp);

        dockBar = new LinearLayout(this);
        dockBar.setOrientation(LinearLayout.HORIZONTAL);
        dockBar.setGravity(Gravity.CENTER_VERTICAL);
        dockBar.setPadding(Ui.dp(this, 8), Ui.dp(this, 6),
                Ui.dp(this, 8), Ui.dp(this, 6));
        for (int i = 0; i < 5; i++) {
            final int tab = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            Ui.IconView icon = new Ui.IconView(this, TAB_ICONS[i]);
            icon.setStrokeUnits(1.8f);
            icon.setIconColor(Ui.tabColor(i));
            item.addView(icon, new LinearLayout.LayoutParams(
                    Ui.dp(this, 24), Ui.dp(this, 24)));
            // v1.3.8: long label (Perpustakaan) slightly
            // smaller so it fits its column/oval.
            // Ukuran dari panjang label TERJEMAHAN, bukan
            // Indonesia (Perpustakaan ms/jv/su terpotong).
            String shownLabel = Lang.t(this, TAB_LABELS[i]);
            TextView label = Ui.oneLine(Ui.text(this, TAB_LABELS[i],
                    shownLabel.length() > 9 ? 9.5f : 10.5f,
                    false, dark ? 0xFFD1D1D6 : 0xFF3A3A3C));
            label.setGravity(Gravity.CENTER);
            if (Build.VERSION.SDK_INT >= 26) {
                label.setAutoSizeTextTypeUniformWithConfiguration(
                        8, 11, 1,
                        android.util.TypedValue.COMPLEX_UNIT_SP);
            }
            item.addView(label);
            // Ripple oval tab mengikuti warna ikon tabnya,
            // terpotong bentuk slot oval; digerakkan manual
            // di attachPillDrag karena sentuhan ditelan
            // holder. Bentuk/warna oval aktif tidak berubah.
            Ui.rippleTint(item, 999, Ui.tabColor(i), dark);
            // v1.7.4: tap+seret oval ditangani dockHolder.
            Ui.a11y(item, TAB_LABELS[i], i == activeTab);
            item.setAccessibilityDelegate(
                    new View.AccessibilityDelegate() {
                @Override
                public boolean performAccessibilityAction(
                        View host, int action,
                        android.os.Bundle args) {
                    if (action == android.view.accessibility
                            .AccessibilityNodeInfo.ACTION_CLICK) {
                        selectTab(tab, true);
                        return true;
                    }
                    return super.performAccessibilityAction(
                            host, action, args);
                }
            });
            dockItems[i] = item;
            dockIcons[i] = icon;
            dockLabels[i] = label;
            dockBar.addView(item, new LinearLayout.LayoutParams(0,
                    Ui.dp(this, 52), 1f));
        }
        dockHolder.addView(dockBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64)));
        FrameLayout.LayoutParams dockLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64));
        dockLp.gravity = Gravity.BOTTOM;
        dockLp.setMarginStart(Ui.dp(this, 16));
        dockLp.setMarginEnd(Ui.dp(this, 16));
        dockLp.bottomMargin = Ui.dp(this, 10);
        dockHolder.setLayoutParams(dockLp);
        dockHolder.setElevation(Ui.dp(this, 10));
        dockHolder.setTag("dockHolder");
        dockHolderView = dockHolder;
        dockWrap.addView(dockHolder);
        if (Build.VERSION.SDK_INT >= 29) {
            // Seret oval di tepi tidak bersaing dengan
            // gesture Back sistem.
            dockHolder.addOnLayoutChangeListener(
                    (v, l, t, r, b, ol, ot, orr, ob) -> {
                        try {
                            v.setSystemGestureExclusionRects(
                                    java.util.Collections.singletonList(
                                            new android.graphics.Rect(
                                                    0, 0, v.getWidth(),
                                                    v.getHeight())));
                        } catch (Throwable ignored) {}
                    });
        }
        // v1.7.4 (Denny): oval bisa diseret kiri-kanan seperti
        // BitChord, tap biasa tetap jalan.
        Ui.attachPillDrag(this, dockHolder, dockPill, dockItems,
                Ui.palette(dark), new Ui.PillDrag() {
            @Override public int currentTab() { return activeTab; }
            @Override public void onHover(int tab) {
                if (tab == lastHoverTab) return;
                lastHoverTab = tab;
                Ui.P pp = Ui.palette(dark);
                int inactive = dark ? 0xFFD1D1D6 : 0xFF3A3A3C;
                for (int i = 0; i < 5; i++) {
                    dockIcons[i].setIconColor(Ui.tabColor(i));
                    dockLabels[i].setTextColor(i == tab ? pp.text : inactive);
                    dockLabels[i].setTypeface(Ui.font(
                            MainActivity.this, i == tab ? 700 : 400));
                }
            }
            @Override public void onTab(int tab) {
                selectTab(tab, true);
            }
        });

        FrameLayout.LayoutParams wrapLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        root.addView(dockWrap, wrapLp);
        // Kaca frosted sungguhan (mock): backdrop konten
        // diburamkan + lapisan susu + tepi terang di dalam
        // mini/bottom/lingkaran menyusut. Geometri tetap.
        // Sumber snapshot = latar sebenarnya di belakang
        // bar: isi tab + overlay offline opaque di atasnya.
        Ui.installFrosted(mini, dark, tabContainer, offlineOverlay);
        Ui.installFrosted(dockBgView, dark, tabContainer,
                offlineOverlay);
        Ui.installFrosted(compactActiveCircle, dark, tabContainer,
                offlineOverlay);
        Ui.installFrosted(compactSearchCircle, dark, tabContainer,
                offlineOverlay);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                // Inset navigasi saja: keyboard (IME) tidak
                // mengangkat dock/mini melayang menutupi hasil.
                android.graphics.Insets nav = insets.getInsets(
                        android.view.WindowInsets.Type
                                .navigationBars()
                                | android.view.WindowInsets.Type
                                        .displayCutout());
                android.graphics.Insets status = insets.getInsets(
                        android.view.WindowInsets.Type.statusBars());
                insetTop = status.top;
                insetBottom = nav.bottom;
                insetLeft = nav.left;
                insetRight = nav.right;
            } else {
                insetTop = insets.getSystemWindowInsetTop();
                insetBottom = insets.getSystemWindowInsetBottom();
                insetLeft = insets.getSystemWindowInsetLeft();
                insetRight = insets.getSystemWindowInsetRight();
            }
            applyDockInsets();
            return insets;
        });
        setContentView(root);
        root.post(() -> {
            applyDockInsets();
            movePill(activeTab, false);
        });
    }

    private FrameLayout buildCompactCircle(Ui.P p, int iconType) {
        FrameLayout circle = new FrameLayout(this);
        circle.setBackground(Ui.liquidGlass(this, p, true));
        circle.setElevation(Ui.dp(this, 10));
        Ui.IconView icon = new Ui.IconView(this, iconType);
        icon.setIconColor(p.text); // v1.7.3 ikon hitam
        icon.setStrokeUnits(1.9f);
        circle.addView(icon, Ui.centered(Ui.dp(this, 25), Ui.dp(this, 25)));
        // Ripple lingkaran menyusut di foreground; kaca
        // frosted (background + lapisan backdrop) tetap.
        Ui.ripple(circle, 999, p.dark);
        return circle;
    }

    private void applyDockInsets() {
        if (homeCol != null) {
            int want = Ui.dp(this, 170) + insetBottom;
            if (homeCol.getPaddingBottom() != want) {
                homeCol.setPadding(homeCol.getPaddingLeft(),
                        homeCol.getPaddingTop(),
                        homeCol.getPaddingRight(), want);
            }
        }
        if (dockWrap == null) return;
        View dockHolder = dockHolderView;
        if (dockHolder != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) dockHolder.getLayoutParams();
            lp.bottomMargin = insetBottom + Ui.dp(this, 10);
            lp.leftMargin = Ui.dp(this, 16) + insetLeft;
            lp.rightMargin = Ui.dp(this, 16) + insetRight;
            dockHolder.setLayoutParams(lp);
        }
        for (FrameLayout circle : new FrameLayout[]{
                compactActiveCircle, compactSearchCircle}) {
            if (circle != null) {
                FrameLayout.LayoutParams lp =
                        (FrameLayout.LayoutParams) circle.getLayoutParams();
                lp.bottomMargin = insetBottom + Ui.dp(this, 14);
                circle.setLayoutParams(lp);
            }
        }
        if (mini != null) applyCompactProgress(compactProgress);
    }

    private FrameLayout buildMini(Ui.P p) {
        FrameLayout bar = new FrameLayout(this);
        bar.setBackground(Ui.liquidGlass(this, p, false));
        bar.setElevation(Ui.dp(this, 10));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // v1.3.0 (Denny): expanded cover+title/artist shifted
        // slightly right, sizes unchanged (sudah pas).
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                Ui.dp(this, 10), Ui.dp(this, 6));
        // v1.2.8 (Denny): mini cover smaller expanded too
        // (42->36dp, radius 8); morphs to a 24dp circle shrunk.
        miniCover = new Ui.RoundImage(this, 8);
        miniCover.setBackgroundColor(p.surface2);
        row.addView(miniCover, new LinearLayout.LayoutParams(
                Ui.dp(this, 36), Ui.dp(this, 36)));
        LinearLayout meta = new LinearLayout(this);
        miniMeta = meta;
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.setMarginStart(Ui.dp(this, 11));
        miniTitle = Ui.oneLine(Ui.text(this, "", 15, true, p.text));
        // Denny: penyanyi mini bar jelas terbaca di atas kaca
        // (bukan muted pudar), ukuran/letak tetap.
        miniArtist = Ui.oneLine(Ui.text(this, "", 13, false,
                p.dark ? 0xFFE5E5EA : 0xFF48484A));
        meta.addView(miniTitle);
        meta.addView(miniArtist);
        row.addView(meta, metaLp);

        FrameLayout playBtn = new FrameLayout(this);
        miniPlayIcon = new Ui.IconView(this, Ui.IconView.PLAY);
        miniPlayIcon.setIconColor(p.text);
        playBtn.addView(miniPlayIcon, Ui.centered(Ui.dp(this, 27), Ui.dp(this, 27)));
        miniSpinner = new Ui.Spinner(this, p.muted);
        miniSpinner.setVisibility(View.GONE);
        playBtn.addView(miniSpinner, Ui.centered(Ui.dp(this, 22), Ui.dp(this, 22)));
        Ui.a11y(playBtn, "Putar atau jeda", null);
        Ui.ripple(playBtn, 999, p.dark);
        Ui.expandTouch(playBtn);
        playBtn.setOnClickListener(v -> sendService(PlayerService.ACTION_TOGGLE));
        row.addView(playBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));

        FrameLayout nextBtn = new FrameLayout(this);
        miniNextBtn = nextBtn;
        Ui.IconView nextIcon = new Ui.IconView(this, Ui.IconView.NEXT2);
        nextIcon.setIconColor(p.text);
        nextBtn.addView(nextIcon, Ui.centered(Ui.dp(this, 25), Ui.dp(this, 25)));
        Ui.a11y(nextBtn, "Lagu berikutnya", null);
        Ui.ripple(nextBtn, 999, p.dark);
        Ui.expandTouch(nextBtn);
        nextBtn.setOnClickListener(v -> sendService(PlayerService.ACTION_NEXT));
        row.addView(nextBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 44)));

        bar.addView(row, Ui.matchParent());
        bar.setVisibility(View.GONE);

        // Tap opens player; swipe down dismisses + clears queue.
        // ACTION_CLICK TalkBack membuka pemutar juga
        // (dulu mini hanya touch, tidak bisa dioperasikan).
        bar.setClickable(true);
        // Ripple minibar terpotong bentuk pill-nya di
        // foreground; kaca frosted tidak disentuh. Listener
        // sentuh di bawah menelan event, jadi pressed/
        // hotspot digerakkan manual di sana.
        Ui.ripple(bar, 999, p.dark);
        bar.setOnClickListener(v -> openPlayer());
        final float[] downY = {0f};
        final float[] downX = {0f};
        final boolean[] swiped = {false};
        final int[] activePointer = {-1};
        bar.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    activePointer[0] = e.getPointerId(0);
                    downY[0] = e.getRawY();
                    downX[0] = e.getRawX();
                    swiped[0] = false;
                    Ui.pressRipple(bar, e.getX(), e.getY());
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (e.findPointerIndex(activePointer[0]) < 0) {
                        return true;
                    }
                    float dy = e.getRawY() - downY[0];
                    if (dy > 0) {
                        bar.setTranslationY(dy * 0.7f);
                        if (dy > Ui.dp(this, 44)) swiped[0] = true;
                        // Geser-tutup dimulai: ripple memudar,
                        // gerakan bar yang mengambil alih.
                        if (dy > Ui.dp(this, 14)) {
                            Ui.releaseRipple(bar);
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP:
                    if (e.getPointerId(e.getActionIndex())
                            == activePointer[0]) {
                        activePointer[0] = -1;
                        swiped[0] = false;
                        Ui.releaseRipple(bar);
                        bar.animate().translationY(0)
                                .setDuration(Ui.animMs(this, 180))
                                .start();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    // Batal bukan swipe-tutup: pulang saja,
                    // antrean tidak dibersihkan.
                    activePointer[0] = -1;
                    swiped[0] = false;
                    Ui.releaseRipple(bar);
                    bar.animate().translationY(0)
                            .setDuration(Ui.animMs(this, 180)).start();
                    return true;
                case MotionEvent.ACTION_UP: {
                    if (activePointer[0] < 0) return true;
                    activePointer[0] = -1;
                    Ui.releaseRipple(bar);
                    float dy = e.getRawY() - downY[0];
                    float dx = e.getRawX() - downX[0];
                    if (swiped[0] || dy > Ui.dp(this, 64)) {
                        bar.animate().translationY(Ui.dp(this, 120)).alpha(0f)
                                .setDuration(Ui.animMs(this, 220))
                                .withEndAction(() -> {
                                    bar.setTranslationY(0);
                                    bar.setAlpha(1f);
                                    sendService(PlayerService.ACTION_STOP);
                                }).start();
                    } else {
                        bar.animate().translationY(0)
                                .setDuration(Ui.animMs(this, 180)).start();
                        if (Math.abs(dy) < Ui.dp(this, 14)
                                && Math.abs(dx) < Ui.dp(this, 14)) {
                            openPlayer();
                        }
                    }
                    return true;
                }
                default:
                    return true;
            }
        });
        return bar;
    }

    private void sendService(String action) {
        try {
            Intent i = new Intent(this, PlayerService.class);
            i.setAction(action);
            startServiceCompat(i);
        } catch (Throwable ignored) {}
        main.postDelayed(this::refreshMini, 180);
    }

    private void openPlayer() {
        if (PlayerService.currentSong() == null) return;
        if (navDebounced("player")) return;
        try {
            Intent intent = new Intent(this, PlayerActivity.class);
            intent.putExtra("tab", activeTab);
            // Koordinat asli mini bar (compact/expanded +
            // insetBottom apa adanya) untuk morph player.
            if (mini != null && mini.getWidth() > 0) {
                int[] loc = new int[2];
                mini.getLocationOnScreen(loc);
                // getLocationOnScreen sudah menghitung
                // translationY; jangan ditambah lagi
                // (v1.27.3, sama halaman detail).
                intent.putExtra("miniLeft", loc[0]);
                intent.putExtra("miniTop", loc[1]);
                intent.putExtra("miniRight", loc[0] + mini.getWidth());
                intent.putExtra("miniBottom",
                        loc[1] + mini.getHeight());
                // Thumbnail asli (menyusut maupun tidak)
                // untuk animasi cover pemutar persis mock.
                if (miniCover != null && miniCover.getWidth() > 0) {
                    int[] cloc = new int[2];
                    miniCover.getLocationOnScreen(cloc);
                    intent.putExtra("miniCoverLeft", cloc[0]);
                    intent.putExtra("miniCoverTop", cloc[1]);
                    intent.putExtra("miniCoverRight",
                            cloc[0] + miniCover.getWidth());
                    intent.putExtra("miniCoverBottom",
                            cloc[1] + miniCover.getHeight());
                }
            }
            startActivity(intent);
            // Player morphs up from the mini itself (v1.3.0).
            overridePendingTransition(0, 0);
        } catch (Throwable t) {
            toast("Pemutar gagal dibuka");
        }
    }

    private void refreshMini() {
        InnerTube.Song song = PlayerService.currentSong();
        // Riwayat + statistik dengar: catat lagu yang benar-benar
        // diputar lewat observasi poll ini (PlayerService tidak
        // mencatat; lihat NativeData.observePlayback).
        try {
            NativeData.observePlayback(this,
                    song == null ? null : song.toJson().toString(),
                    PlayerService.isPlaying(),
                    PlayerService.positionMs());
        } catch (Throwable ignored) {}
        hasSong = song != null;
        if (!hasSong) {
            if (mini != null
                    && mini.getVisibility() != View.GONE) {
                mini.setVisibility(View.GONE);
            }
            if (compact) setCompact(false);
            miniForVid = "";
            miniForThumb = "";
            miniLabel = "";
            return;
        }
        if (mini.getVisibility() != View.VISIBLE) {
            mini.setVisibility(View.VISIBLE);
        }
        String title = song.title == null ? "" : song.title;
        String artist = InnerTube.cleanDisplayArtistText(
                song.displayArtist == null
                        || song.displayArtist.isEmpty()
                        ? (song.artist == null ? "" : song.artist)
                        : song.displayArtist,
                song.artistId == null ? "" : song.artistId);
        boolean buffering = PlayerService.isBuffering()
                && !PlayerService.isPlaying();
        boolean playing = PlayerService.isPlaying();
        if (!song.videoId.equals(miniForVid)) {
            boolean first = miniForVid.isEmpty();
            miniForVid = song.videoId;
            miniForThumb = "";
            if (!first && mini != null) {
                mini.announceForAccessibility(
                        Lang.t(this, "Sedang diputar: ") + title
                                + (artist.isEmpty()
                                        ? "" : ", " + artist));
            }
        }
        // Metadata videoId sama bisa berubah: judul/artis/
        // cover mengikuti, tidak basi sampai lagu berganti.
        if (!title.equals(miniTitle.getText().toString())) {
            miniTitle.setText(title);
        }
        if (!artist.equals(miniArtist.getText().toString())) {
            miniArtist.setText(artist);
        }
        String thumb = song.thumbnail == null ? "" : song.thumbnail;
        if (!thumb.equals(miniForThumb)) {
            miniForThumb = thumb;
            Img.load(miniCover, thumb, 120);
        }
        String label = (buffering ? "Memuat: "
                : playing ? "Sedang diputar: " : "Jeda: ")
                + title
                + (artist.isEmpty() ? "" : ", " + artist)
                + ". Ketuk untuk membuka pemutar";
        if (!label.equals(miniLabel)) {
            miniLabel = label;
            Ui.a11y(mini, label, null);
        }
        int spinnerVis = buffering ? View.VISIBLE : View.GONE;
        if (miniSpinner.getVisibility() != spinnerVis) {
            miniSpinner.setVisibility(spinnerVis);
        }
        int playVis = buffering ? View.GONE : View.VISIBLE;
        if (miniPlayIcon.getVisibility() != playVis) {
            miniPlayIcon.setVisibility(playVis);
        }
        miniPlayIcon.setType(playing
                ? Ui.IconView.PAUSE : Ui.IconView.PLAY);
        // Label tombol putar/jeda mengikuti keadaan,
        // disimpan referensinya dari baris isi mini.
        View playBtn = miniPlayIcon.getParent() instanceof View
                ? (View) miniPlayIcon.getParent() : null;
        if (playBtn != null) {
            String want = buffering ? "Memuat"
                    : playing ? "Jeda" : "Putar";
            CharSequence cur = playBtn.getContentDescription();
            if (cur == null || !want.equals(cur.toString())) {
                Ui.a11y(playBtn, want, null);
            }
        }
    }

    // ---- dock animation ---------------------------------------------------------

    private ScrollView findScroll(View v) {
        if (v instanceof ScrollView) return (ScrollView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                ScrollView found = findScroll(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void selectTab(int tab, boolean animate) {
        selectTab(tab, animate, true);
    }

    private void selectTab(int tab, boolean animate,
                           boolean recordHistory) {
        int prevTab = activeTab;
        if (recordHistory && tabHistoryReady && prevTab != tab
                && (tabHistory.isEmpty()
                        || tabHistory.peek() != prevTab)) {
            tabHistory.push(prevTab);
            while (tabHistory.size() > 30) tabHistory.removeLast();
        }
        activeTab = tab;
        animateSearchCompact(tab == TAB_SEARCH ? 1f : 0f,
                animate);
        if (tab != TAB_SEARCH && root != null) {
            try {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager)
                                getSystemService(
                                        Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.hideSoftInputFromWindow(
                            root.getWindowToken(), 0);
                }
            } catch (Throwable ignored) {}
        }
        // Mode offline: Beranda/Jelajahi/Radio/Cari tidak
        // dibuat/dimuat (onShow = muat jaringan); overlay
        // sederhana menutupinya dan mengarah ke unduhan/
        // Perpus. Perpus (lokal) tetap jalan.
        boolean offlineBlock = AudioFx.isOfflineMode(this)
                && tab != TAB_LIBRARY;
        if (!offlineBlock && pages[tab] == null) {
            pages[tab] = createPage(tab);
        }
        View oldView = tabContainer.getChildCount() > 0
                ? tabContainer.getChildAt(
                        tabContainer.getChildCount() - 1) : null;
        View newView = pages[tab] == null ? null : pages[tab].view();
        // Ganti tab cepat: halaman lama yang masih animasi
        // keluar dibuang sekarang juga, tidak menumpuk
        // permanen di bawah halaman baru.
        for (int i = tabContainer.getChildCount() - 1; i >= 0; i--) {
            View child = tabContainer.getChildAt(i);
            if (child != newView && child != oldView) {
                child.animate().cancel();
                tabContainer.removeView(child);
                child.setAlpha(1f);
                child.setTranslationX(0f);
            }
        }
        if (newView != null && newView == oldView && animate
                && prevTab == tab && recordHistory) {
            // Ketuk tab aktif: gulir ke atas; sudah di atas
            // = segarkan halaman.
            ScrollView scroll = findScroll(newView);
            if (scroll != null && scroll.getScrollY() > 0) {
                scroll.smoothScrollTo(0, 0);
            } else if (!offlineBlock) {
                try { pages[tab].refresh(false); }
                catch (Throwable ignored) {}
            }
        }
        if (newView != null && newView != oldView) {
            if (newView.getParent() != null) {
                ((ViewGroup) newView.getParent()).removeView(newView);
            }
            tabContainer.addView(newView, Ui.matchParent());
            if (animate && oldView != null) {
                newView.animate().cancel();
                oldView.animate().cancel();
                // Native tab transition: incoming page fades/slides
                // in from the direction of travel, outgoing fades.
                float dir = (tab > prevTab ? 1f : -1f)
                        * (root != null && root.getLayoutDirection()
                                == View.LAYOUT_DIRECTION_RTL
                                ? -1f : 1f);
                newView.setAlpha(0f);
                newView.setTranslationX(dir * Ui.dp(this, 26));
                newView.animate().alpha(1f).translationX(0f)
                        .setDuration(Ui.animMs(this, 300))
                        .setInterpolator(new DecelerateInterpolator(1.6f))
                        .start();
                final View out = oldView;
                // Halaman yang animasi keluar tidak menelan
                // ketukan / fokus TalkBack halaman baru.
                out.setImportantForAccessibility(
                        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                out.animate().alpha(0f)
                        .translationX(-dir * Ui.dp(this, 18))
                        .setDuration(Ui.animMs(this, 240))
                        .withEndAction(() -> {
                            tabContainer.removeView(out);
                            out.setAlpha(1f);
                            out.setTranslationX(0f);
                            out.setImportantForAccessibility(
                                    View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                        }).start();
            } else if (oldView != null) {
                tabContainer.removeView(oldView);
            }
            if (!offlineBlock) {
                try { pages[tab].onShow(); } catch (Throwable ignored) {}
            }
        }
        Ui.P p = Ui.palette(dark);
        for (int i = 0; i < 5; i++) {
            boolean active = i == tab;
            int inactive = dark ? 0xFFD1D1D6 : 0xFF3A3A3C;
            // Ikon warna-warni per tab (mock Denny);
            // label aktif tebal + warna teks tema.
            dockIcons[i].setIconColor(Ui.tabColor(i));
            dockLabels[i].setTextColor(active ? p.text : inactive);
            dockLabels[i].setTypeface(Ui.font(this, active ? 700 : 400));
            if (dockItems[i] != null) {
                Ui.a11y(dockItems[i], TAB_LABELS[i], active);
            }
        }
        Ui.refreshFrosted(mini);
        View dockHolderView = this.dockHolderView;
        if (dockHolderView instanceof ViewGroup
                && ((ViewGroup) dockHolderView).getChildCount() > 0) {
            Ui.refreshFrosted(
                    ((ViewGroup) dockHolderView).getChildAt(0));
        }
        if (compactActiveIcon != null) {
            compactActiveIcon.setType(TAB_ICONS[tab]);
            compactActiveIcon.setIconColor(Ui.tabColor(tab));
        }
        if (compactActiveCircle != null) {
            Ui.a11y(compactActiveCircle,
                    TAB_LABELS[tab]
                            + ", tab aktif, ketuk untuk membuka bottom bar",
                    null);
        }
        lastHoverTab = tab;
        if (animate && dockIcons[tab] != null) {
            dockIcons[tab].setScaleX(0.82f);
            dockIcons[tab].setScaleY(0.82f);
            dockIcons[tab].animate().scaleX(1f).scaleY(1f)
                    .setDuration(Ui.animMs(this, 320))
                    .setInterpolator(new DecelerateInterpolator(1.8f))
                    .start();
        }
        movePill(tab, animate);
        updateOfflineOverlay();
    }

    /** Overlay mode offline: pesan simple + arah unduhan/Perpus. */
    private FrameLayout buildOfflineOverlay(Ui.P p) {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(p.bg);
        overlay.setClickable(true);
        overlay.setFocusable(false);
        overlay.setContentDescription(
                Lang.t(this, "Mode offline aktif"));
        overlay.setVisibility(View.GONE);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(Ui.dp(this, 36), 0, Ui.dp(this, 36), 0);
        Ui.IconView icon = new Ui.IconView(this, Ui.IconView.DOWNLOAD);
        icon.setIconColor(p.muted);
        icon.setStrokeUnits(1.8f);
        col.addView(icon, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        TextView title = Ui.text(this, "Mode offline aktif", 22,
                true, p.text);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = Ui.dp(this, 18);
        col.addView(title, titleLp);
        TextView sub = Ui.text(this,
                "Halaman ini butuh internet. Lagu yang sudah "
                        + "diunduh tetap bisa diputar.", 15, false,
                p.muted);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Ui.dp(this, 10);
        col.addView(sub, subLp);
        TextView openDownloads = Ui.text(this,
                "Buka Unduhan offline", 16, true, p.bg);
        openDownloads.setGravity(Gravity.CENTER);
        openDownloads.setPadding(Ui.dp(this, 26), Ui.dp(this, 14),
                Ui.dp(this, 26), Ui.dp(this, 14));
        openDownloads.setBackground(Ui.rounded(p.text, Ui.dp(this, 999)));
        Ui.rippleNeutral(openDownloads, 999, !p.dark); // latar tombol terbalik dari tema
        openDownloads.setOnClickListener(v -> {
            try {
                startActivity(new Intent(this, SettingsActivity.class)
                        .putExtra("page", "downloads"));
                overridePendingTransition(0, 0);
            } catch (Throwable t) {
                selectTab(TAB_LIBRARY, true);
            }
        });
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        btnLp.topMargin = Ui.dp(this, 26);
        col.addView(openDownloads, btnLp);
        TextView toLibrary = Ui.text(this, "Ke Perpus", 16, true,
                p.text);
        toLibrary.setGravity(Gravity.CENTER);
        toLibrary.setPadding(Ui.dp(this, 26), Ui.dp(this, 14),
                Ui.dp(this, 26), Ui.dp(this, 14));
        Ui.ripple(toLibrary, 999, p.dark);
        toLibrary.setOnClickListener(v -> selectTab(TAB_LIBRARY, true));
        col.addView(toLibrary);
        FrameLayout.LayoutParams colLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        colLp.gravity = Gravity.CENTER;
        overlay.addView(col, colLp);
        return overlay;
    }

    /**
     * Tampilkan/sembunyikan overlay offline mengikuti
     * AudioFx.isOfflineMode + tab aktif. Mematikan mode
     * memulihkan tab aktif (dibuat/dimuat lagi bila tadi
     * ditahan). Dipanggil dari selectTab + poll + onResume
     * lewat poll, jadi balik dari Pengaturan langsung benar.
     */
    private void updateOfflineOverlay() {
        if (offlineOverlay == null) return;
        boolean offline = AudioFx.isOfflineMode(this);
        boolean show = offline && activeTab != TAB_LIBRARY;
        offlineOverlay.setVisibility(show ? View.VISIBLE : View.GONE);
        if (offlineWasActive && !offline
                && activeTab != TAB_LIBRARY) {
            offlineWasActive = false; // cegah pulih dobel
            // Pulih: halaman yang belum sempat dibuat dibuat
            // sekarang; yang sudah ada disegarkan lewat onShow.
            if (pages[activeTab] == null) {
                selectTab(activeTab, false);
            } else {
                try { pages[activeTab].onShow(); }
                catch (Throwable ignored) {}
            }
        }
        offlineWasActive = offline;
    }

    private Host.TabPage createPage(int tab) {
        try {
            switch (tab) {
                case TAB_HOME: return homePage();
                case TAB_EXPLORE: return TabsExploreRadio.explore(this);
                case TAB_RADIO: return TabsExploreRadio.radio(this);
                case TAB_LIBRARY: return TabsLibrarySearch.library(this);
                case TAB_SEARCH: return TabsLibrarySearch.search(this);
                default: return homePage();
            }
        } catch (Throwable t) {
            return fallbackPage(TAB_LABELS[tab], tab);
        }
    }

    private Host.TabPage fallbackPage(String title) {
        return fallbackPage(title, activeTab);
    }

    private Host.TabPage fallbackPage(String title, final int tab) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(Ui.palette(dark).bg);
        // Fallback tidak permanen: Coba lagi membangun
        // ulang halaman tab ini dari awal.
        wrap.addView(Ui.empty(this, title + " gagal dimuat.",
                () -> {
                    pages[tab] = null;
                    if (activeTab == tab) selectTab(tab, false);
                }),
                Ui.centered(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        return new Host.TabPage() {
            @Override public View view() { return wrap; }
            @Override public void refresh(boolean force) {
                if (force) {
                    pages[tab] = null;
                    if (activeTab == tab) selectTab(tab, false);
                }
            }
            @Override public void onShow() {}
        };
    }

    private void movePill(int tab, boolean animate) {
        if (dockBar == null || dockItems[tab] == null) return;
        dockBar.post(() -> {
            try {
                View item = dockItems[tab];
                int itemW = item.getWidth();
                if (itemW <= 0) return;
                // v1.3.8: oval a bit wider than the slot so
                // the label (Perpustakaan) sits inside it.
                int pillW = itemW + Ui.dp(this, 4); // v1.4.1 oval dikecilin dikit
                FrameLayout.LayoutParams lp =
                        (FrameLayout.LayoutParams) dockPill.getLayoutParams();
                lp.width = pillW;
                lp.height = Ui.dp(this, 52);
                lp.gravity = Gravity.TOP;
                lp.topMargin = Ui.dp(this, 6);
                dockPill.setLayoutParams(lp);
                float targetX = item.getLeft()
                        + (itemW - pillW) / 2f;
                if (pillAnim != null) pillAnim.cancel();
                if (animate) {
                    pillAnim = ValueAnimator.ofFloat(
                            dockPill.getTranslationX(), targetX);
                    pillAnim.setDuration(Ui.animMs(this, 340));
                    pillAnim.setInterpolator(
                            new DecelerateInterpolator(1.6f));
                    pillAnim.addUpdateListener(a ->
                            dockPill.setTranslationX(
                                    (Float) a.getAnimatedValue()));
                    pillAnim.start();
                } else {
                    dockPill.setTranslationX(targetX);
                }
            } catch (Throwable ignored) {}
        });
    }

    /** Geometri menyusut khusus tab Cari (v1.29.2). */
    private void animateSearchCompact(float target,
                                      boolean animate) {
        if (searchCompactAnim != null) {
            searchCompactAnim.cancel();
            searchCompactAnim = null;
        }
        if (!animate || searchCompactF == target) {
            searchCompactF = target;
            if (dockWrap != null) {
                applyCompactProgress(compactProgress);
            }
            return;
        }
        searchCompactAnim = ValueAnimator.ofFloat(
                searchCompactF, target);
        searchCompactAnim.setDuration(Ui.animMs(this, 300));
        searchCompactAnim.setInterpolator(
                new DecelerateInterpolator(1.5f));
        searchCompactAnim.addUpdateListener(a -> {
            searchCompactF = (Float) a.getAnimatedValue();
            applyCompactProgress(compactProgress);
        });
        searchCompactAnim.start();
    }

    /** Scroll-down compact morph; only while a song is playing. */
    private void setCompact(boolean want) {
        if (want && !hasSong) want = false;
        compact = want;
        float target = want ? 1f : 0f;
        if (compactAnim != null) compactAnim.cancel();
        if (compactProgress == target) {
            applyCompactProgress(target);
            return;
        }
        compactAnim = ValueAnimator.ofFloat(compactProgress, target);
        compactAnim.setDuration(Ui.animMs(this, 300));
        compactAnim.setInterpolator(new DecelerateInterpolator(1.5f));
        compactAnim.addUpdateListener(a ->
                applyCompactProgress((Float) a.getAnimatedValue()));
        compactAnim.start();
    }

    /**
     * One joined morph at progress f: dock slides/fades away, the
     * two compact circles scale/fade in, and the mini player shrinks
     * into the centre pill — all interpolated from the same f, so
     * scroll position and animation never disagree.
     */
    private void applyCompactProgress(float f) {
        compactProgress = Math.max(0f, Math.min(1f, f));
        compact = compactProgress >= 0.5f;
        if (dockWrap == null) return;
        View dockHolder = dockHolderView;
        if (dockHolder != null) {
            dockHolder.setVisibility(compactProgress >= 1f
                    ? View.GONE : View.VISIBLE);
            dockHolder.setTranslationY(Ui.dp(this, 110) * compactProgress);
            dockHolder.setAlpha(1f - compactProgress);
        }
        // v1.2.3 ref YT Music (Denny): shrunk mini is slim
        // (58->44dp) centred, side circles same height (44dp)
        // and same baseline as the slim mini.
        // v1.2.9 (Denny): shrunk mini slightly bigger
        // (52->56dp tall); both side circles use this exact
        // height, so left/right circles are equalised.
        int slimH = Math.round(Ui.dp(this, 58)
                + (Ui.dp(this, 56) - Ui.dp(this, 58))
                * compactProgress);
        // v1.2.4: slim pill tall enough (52dp) with cover and
        // title/artist shrunk like Denny's YT Music reference,
        // nothing clipped.
        if (miniCover != null) {
            // v1.2.8 (Denny): cover 36->24dp and radius
            // 8->12dp (= cover/2) so it morphs smoothly from
            // rounded square to a full circle while shrinking,
            // and back while expanding.
            // v1.2.9: shrunk cover slightly bigger (24->28dp,
            // radius 8->14 = cover/2, round morph kept).
            // v1.3.0 (Denny): shrunk cover slightly bigger
            // again (28->32dp, radius to 16 = round).
            int cover = Math.round(Ui.dp(this, 36)
                    + (Ui.dp(this, 32) - Ui.dp(this, 36))
                    * compactProgress);
            miniCover.setRadiusDp(8f + 8f * compactProgress);
            android.view.ViewGroup.LayoutParams cl =
                    miniCover.getLayoutParams();
            if (cl.width != cover || cl.height != cover) {
                cl.width = cover; cl.height = cover;
                miniCover.setLayoutParams(cl);
            }
        }
        if (miniTitle != null) miniTitle.setTextSize(
                15f + (13.5f - 15f) * compactProgress);
        if (miniArtist != null) miniArtist.setTextSize(
                13f + (11.5f - 13f) * compactProgress);
        // v1.3.0 (Denny): shrunk title/artist shifted toward
        // the centre of the pill; v1.3.1: too central, back
        // left a bit (20->12dp).
        if (miniMeta != null) miniMeta.setPadding(
                Math.round(Ui.dp(this, 12) * compactProgress),
                0, 0, 0);
        // v1.2.5 (Denny ref): shrunk mini has no next button,
        // play/pause only, so the pill fits like the reference.
        if (miniNextBtn != null) {
            miniNextBtn.setVisibility(compactProgress >= 0.5f
                    ? View.GONE : View.VISIBLE);
            miniNextBtn.setAlpha(1f - compactProgress);
        }
        for (FrameLayout c : new FrameLayout[]{
                compactActiveCircle, compactSearchCircle}) {
            if (c == null) continue;
            // Lingkaran kiri (tab aktif) di tab Cari adalah
            // Cari dobel: memudar + mengecil hilang seiring
            // minibar melebar; lingkaran Cari kanan tetap.
            float circleF = c == compactActiveCircle
                    ? compactProgress * (1f - searchCompactF)
                    : compactProgress;
            c.setVisibility(circleF <= 0f
                    ? View.GONE : View.VISIBLE);
            c.setAlpha(circleF);
            c.setClickable(circleF >= 0.5f);
            float scale = 0.7f + 0.3f * circleF;
            c.setScaleX(scale);
            c.setScaleY(scale);
            FrameLayout.LayoutParams clp =
                    (FrameLayout.LayoutParams) c.getLayoutParams();
            int circleBottom = insetBottom + Ui.dp(this, 14);
            if (clp.width != slimH || clp.height != slimH
                    || clp.bottomMargin != circleBottom) {
                clp.width = slimH;
                clp.height = slimH;
                clp.bottomMargin = circleBottom;
                c.setLayoutParams(clp);
            }
        }
        if (mini != null) {
            // Lebar jendela sekarang (split-screen), bukan
            // lebar layar fisik.
            int screenW = Ui.windowWidth(this);
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) mini.getLayoutParams();
            int fullW = screenW - Ui.dp(this, 32);
            int pillW = Math.max(Ui.dp(this, 120),
                    screenW - Ui.dp(this, 168)); // v1.2.9 longer
            // Tab Cari (mock disetujui): minibar panjang
            // dari margin 16dp sampai 12dp sebelum
            // lingkaran Cari 56dp di kanan (layar 360dp
            // = 260dp), tanpa lingkaran kiri.
            int searchPillW = Math.max(Ui.dp(this, 120),
                    screenW - Ui.dp(this, 100));
            int compactW = Math.round(pillW
                    + (searchPillW - pillW) * searchCompactF);
            int compactStart = Math.round(Ui.dp(this, 84)
                    + (Ui.dp(this, 16) - Ui.dp(this, 84))
                    * searchCompactF);
            int newW = Math.round(
                    fullW + (compactW - fullW) * compactProgress);
            int newStart = Math.round(Ui.dp(this, 16)
                    + (compactStart - Ui.dp(this, 16))
                    * compactProgress);
            int newBottom = insetBottom + Math.round(Ui.dp(this, 82)
                    + (Ui.dp(this, 14) - Ui.dp(this, 82))
                    * compactProgress);
            if (lp.width != newW || lp.height != slimH
                    || lp.getMarginStart() != newStart
                    || lp.bottomMargin != newBottom) {
                lp.width = newW;
                lp.height = slimH;
                lp.setMarginStart(newStart);
                lp.setMarginEnd(Ui.dp(this, 16));
                lp.bottomMargin = newBottom;
                mini.setLayoutParams(lp);
            }
            if (mini.getChildCount() > 0) {
                View row = mini.getChildAt(0);
                // v1.2.8: no row scaleY (would squash the
                // circular cover into an ellipse).
            }
        }
    }

    // ---- Beranda ----------------------------------------------------------------

    private void collectShelfScroll(View v,
            java.util.Map<String, Integer> map) {
        if (v instanceof android.widget.HorizontalScrollView
                && v.getParent() instanceof View) {
            Object tag = ((View) v.getParent()).getTag();
            // Rak berada di dalam sectionView bertanda judul;
            // cari tanda di leluhur terdekat.
            View cur = (View) v.getParent();
            while (cur != null) {
                Object t = cur.getTag();
                if (t instanceof String
                        && ((String) t).startsWith("shelf:")) {
                    map.put((String) t,
                            ((android.widget.HorizontalScrollView) v)
                                    .getScrollX());
                    break;
                }
                cur = cur.getParent() instanceof View
                        ? (View) cur.getParent() : null;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectShelfScroll(g.getChildAt(i), map);
            }
        }
    }

    private void restoreShelfScroll(View v,
            java.util.Map<String, Integer> map) {
        if (map == null || map.isEmpty()) return;
        if (v instanceof android.widget.HorizontalScrollView) {
            View cur = v.getParent() instanceof View
                    ? (View) v.getParent() : null;
            while (cur != null) {
                Object t = cur.getTag();
                if (t instanceof String
                        && map.containsKey(t)) {
                    int x = map.get(t);
                    if (x != 0) {
                        ((android.widget.HorizontalScrollView) v)
                                .scrollTo(x, 0);
                    }
                    break;
                }
                cur = cur.getParent() instanceof View
                        ? (View) cur.getParent() : null;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                restoreShelfScroll(g.getChildAt(i), map);
            }
        }
    }

    private Host.TabPage homePage() {
        Ui.P p = Ui.palette(dark);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(p.bg);
        ScrollView scroll = new Ui.StickyScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        // Padding bawah ikut inset navigasi, isi terakhir
        // tidak tertutup mini/bottom bar di HP gesture.
        col.setPadding(0, 0, 0, Ui.dp(this, 170) + insetBottom);
        homeCol = col;
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(scroll, Ui.matchParent());
        registerScroll(scroll);
        // Halaman Eksplorasi + semua kartu: overlay di dalam
        // Beranda, dock/mini tetap di atasnya seperti mock.
        explorePages = new ExplorePages(this, wrap);

        final boolean[] loaded = {false};
        final boolean[] loading = {false};
        final int[] homeGen = {0};
        final long[] lastLoadAt = {0};
        final boolean[] homeIncomplete = {false};

        // Posisi scroll rak samping dipertahankan per judul
        // section saat suplemen tiba / segarkan diam-diam,
        // supaya Beranda tidak melompat ke awal.
        java.util.function.Supplier<java.util.Map<String, Integer>>
                captureShelfScroll = () -> {
            java.util.Map<String, Integer> map =
                    new java.util.HashMap<>();
            collectShelfScroll(col, map);
            return map;
        };

        // v1.5.7 (Denny): buka app jangan loading, langsung
        // keluar semuanya -- render cache Beranda seketika,
        // segarkan diam-diam di belakang.
        final String[] lastRenderSig = {""};
        final java.util.function.Consumer<List<Api.Section>>[]
                renderBox = new java.util.function.Consumer[1];
        java.util.function.Consumer<List<Api.Section>> render = sections -> {
            // Suplemen progresif dengan isi sama tidak
            // membangun ulang semua rak (jank + scroll
            // rak hilang).
            StringBuilder sigB = new StringBuilder();
            sigB.append(homeIncomplete[0]).append('|');
            for (Api.Section sec : sections) {
                if (sec == null) continue;
                sigB.append(sec.title).append(':')
                        .append(sec.items == null
                                ? 0 : sec.items.size()).append(':');
                if (sec.items != null) {
                    for (Api.Item it : sec.items) {
                        sigB.append(it == null ? ""
                                : it.videoId).append(',')
                                .append(it == null ? ""
                                        : it.browseId).append(':')
                                .append(it == null ? ""
                                        : it.kind).append(';');
                    }
                }
                sigB.append('|');
            }
            String sig = sigB.toString();
            if (sig.equals(lastRenderSig[0])
                    && col.getChildCount() > 0) return;
            lastRenderSig[0] = sig;
            int keepY = scroll.getScrollY();
            java.util.Map<String, Integer> shelfX =
                    captureShelfScroll.get();
            col.removeAllViews();
            View homeHeader = Ui.header(
                    MainActivity.this, "Beranda", null);
            col.addView(homeHeader);
            Ui.stickyHeaderButtons(homeHeader);
            if (homeIncomplete[0]) {
                col.addView(Ui.empty(MainActivity.this,
                        "Sebagian Beranda belum bisa dimuat. "
                                + "Yang tampil belum tentu semuanya.",
                        () -> {
                            Api.invalidatePageCache("home");
                            homeGen[0]++;
                            loading[0] = false;
                            lastLoadAt[0] = 0;
                            pages[TAB_HOME].refresh(true);
                        }));
            }
            int i = 0;
            for (Api.Section section : sections) {
                if (section == null || section.items == null
                        || section.items.isEmpty()) continue;
                boolean cards = Api.isListenAgainShelf(
                        section.title);
                long songCount = 0;
                for (Api.Item it : section.items) {
                    if (Ui.isSongItem(it)) songCount++;
                }
                boolean songShelf = !cards
                        && songCount == section.items.size();
                boolean hasMore = section.moreBrowseId != null
                        && !section.moreBrowseId.isEmpty()
                        || section.items.size() > 20;
                final Api.Section sec = section;
                View sectionView = Ui.sectionView(
                        MainActivity.this, section, cards,
                        songShelf || !hasMore ? null
                                : () -> explorePages.openSectionAll(sec),
                        1, cards);
                sectionView.setTag("shelf:" + i + ":" + section.title);
                col.addView(sectionView);
                i++;
            }
            // Eksplorasi paling bawah Beranda.
            col.addView(explorePages.explorationSection());
            // Kembalikan posisi scroll vertikal + rak samping
            // persis seperti sebelum render ulang.
            scroll.post(() -> {
                restoreShelfScroll(col, shelfX);
                if (keepY > 0) scroll.scrollTo(0, keepY);
            });
            Ui.refreshFrosted(mini);
            // Cover tile kategori (Jenis musik & suasana)
            // menyusul di latar, Beranda tidak ditahan.
            boolean tileMissing = false;
            for (Api.Section sec : sections) {
                if (sec == null || sec.items == null) continue;
                for (Api.Item it : sec.items) {
                    if (it != null && "tile".equals(it.kind)
                            && (it.thumbnail == null
                                    || it.thumbnail.isEmpty())) {
                        tileMissing = true;
                    }
                }
            }
            if (tileMissing && !AudioFx.isOfflineMode(this)
                    && !AudioFx.dataSaverOnMobile(this)) {
                Ui.io(() -> {
                    if (Api.fillTileArtwork(sections)) {
                        Ui.main(() -> {
                            lastRenderSig[0] = "";
                            if (renderBox[0] != null) {
                                renderBox[0].accept(sections);
                            }
                        });
                    }
                });
            }
        };
        renderBox[0] = render;
        try {
            // Cache Beranda hanya untuk akun yang sama:
            // penanda tanda-akun disimpan UI karena envelope
            // cache data belum membawa kunci akun.
            String marker = getSharedPreferences(
                    "native_ui", MODE_PRIVATE)
                    .getString("homeCacheAccountSig", null);
            List<Api.Section> cached = Api.cachedHomeSections(this);
            if (cached != null && !cached.isEmpty()
                    && marker != null
                    && marker.equals(accountSig())) {
                render.accept(cached);
                loaded[0] = true;
            } else if (cached != null && !cached.isEmpty()) {
                Api.clearContentCaches(this);
            }
        } catch (Throwable ignored) {}

        java.util.function.Consumer<Boolean>[] loadForceBox = new java.util.function.Consumer[1];
        java.util.function.Consumer<Boolean> loadForce = force -> {
                long now = System.currentTimeMillis();
                // Kesegaran: buka tab berulang tidak menembak
                // lima sumber lagi bila baru saja dimuat;
                // pull-to-refresh/force selalu memuat.
                if (!force && loaded[0] && lastLoadAt[0] > 0
                        && now - lastLoadAt[0] < 5 * 60 * 1000L) {
                    return;
                }
                if (loading[0] && !force) return;
                final int gen = ++homeGen[0];
                final String sigAtStart = accountSig();
                loading[0] = true;
                if (!loaded[0]) {
                    col.removeAllViews();
                    View homeHeader = Ui.header(
                            MainActivity.this, "Beranda", null);
                    col.addView(homeHeader);
                    Ui.stickyHeaderButtons(homeHeader);
                    col.addView(Ui.loading(MainActivity.this,
                            "Memuat Beranda\u2026"));
                }
                if (loaded[0]) {
                    Ui.io(() -> {
                        Api.SectionsResult result =
                                Api.homeSectionsResult();
                        List<Api.Section> sections = result.sections;
                        boolean incomplete = result.incomplete
                                || result.failed
                                || sections == null
                                || sections.isEmpty();
                        if (sections != null) {
                            for (Api.Section sec : sections) {
                                if (Ui.incompleteFlag(sec)) {
                                    incomplete = true;
                                }
                            }
                        }
                        if (!incomplete && sections != null
                                && !sections.isEmpty()
                                && gen == homeGen[0]
                                && sigAtStart.equals(accountSig())) {
                            Api.saveHomeCache(MainActivity.this, sections);
                            getSharedPreferences("native_ui",
                                    MODE_PRIVATE).edit()
                                    .putString("homeCacheAccountSig",
                                            sigAtStart).apply();
                        }
                        final boolean inc = incomplete;
                        Ui.main(() -> {
                            if (gen != homeGen[0]
                                    || !sigAtStart.equals(
                                            accountSig())) return;
                            loading[0] = false;
                            lastLoadAt[0] =
                                    System.currentTimeMillis();
                            if (sections != null
                                    && !sections.isEmpty()) {
                                homeIncomplete[0] = inc;
                                render.accept(sections);
                            } else {
                                homeIncomplete[0] = true;
                                // Isi lama tetap tampil + keterangan
                                // gagal di atasnya, bukan kosong.
                                col.addView(Ui.empty(
                                        MainActivity.this,
                                        "Beranda belum bisa "
                                                + "disegarkan. Periksa "
                                                + "koneksi lalu coba lagi.",
                                        () -> loadForceBox[0].accept(true)), 1);
                            }
                        });
                    });
                } else {
                    Ui.io(() -> Api.homeSectionsProgressiveResult(
                            (result, done) -> {
                        List<Api.Section> sections = result.sections;
                        boolean incomplete = done
                                && (result.incomplete
                                        || result.failed);
                        if (done && sections != null) {
                            for (Api.Section sec : sections) {
                                if (Ui.incompleteFlag(sec)) {
                                    incomplete = true;
                                }
                            }
                        }
                        if (done && !incomplete && sections != null
                                && !sections.isEmpty()
                                && gen == homeGen[0]
                                && sigAtStart.equals(accountSig())) {
                            Api.saveHomeCache(MainActivity.this,
                                    sections);
                            getSharedPreferences("native_ui",
                                    MODE_PRIVATE).edit()
                                    .putString("homeCacheAccountSig",
                                            sigAtStart).apply();
                        }
                        final boolean inc = incomplete;
                        Ui.main(() -> {
                            if (gen != homeGen[0]
                                    || !sigAtStart.equals(
                                            accountSig())) return;
                            if (done) {
                                loading[0] = false;
                                lastLoadAt[0] =
                                        System.currentTimeMillis();
                            }
                            if (sections == null
                                    || sections.isEmpty()) {
                                if (done && !loaded[0]) {
                                    homeIncomplete[0] = true;
                                    col.removeAllViews();
                                    View homeHeader = Ui.header(
                                            MainActivity.this,
                                            "Beranda", null);
                                    col.addView(homeHeader);
                                    Ui.stickyHeaderButtons(
                                            homeHeader);
                                    col.addView(Ui.empty(
                                            MainActivity.this,
                                            "Beranda belum bisa dimuat. "
                                                    + "Periksa koneksi lalu coba lagi.",
                                            () -> loadForceBox[0].accept(true)));
                                }
                                return;
                            }
                            loaded[0] = true;
                            if (done) homeIncomplete[0] = inc;
                            render.accept(sections);
                        });
                    }));
                }
        };
        loadForceBox[0] = loadForce;
        Runnable load = () -> loadForce.accept(false);
        Ui.pullRefresh(this, scroll, () -> loadForceBox[0].accept(true));

        return new Host.TabPage() {
            @Override public View view() { return wrap; }

            @Override
            public void refresh(boolean force) {
                if (force) {
                    homeGen[0]++;
                    loading[0] = false;
                    lastLoadAt[0] = 0;
                    loadForce.accept(true);
                }
            }

            @Override
            public void onShow() {
                // Cache already on screen (no loading); refresh
                // silently in the background.
                load.run();
            }
        };
    }
}
