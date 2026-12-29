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
    private ValueAnimator compactAnim;
    private Runnable compactSnap;
    private boolean hasSong = false;
    private String miniForVid = "";

    private JSONObject account;
    private int accountGen = 0;
    private String lastAccountSig = null;
    private ExplorePages explorePages;
    private WebView exportWeb;
    private View splashOverlay;
    private android.media.MediaPlayer splashPlayer;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            try { refreshMini(); } catch (Throwable ignored) {}
            try { updateOfflineOverlay(); } catch (Throwable ignored) {}
            try { checkAccountChanged(); } catch (Throwable ignored) {}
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
            JSONArray arr = new JSONArray();
            for (InnerTube.Song s : songs) arr.put(s.toJson());
            Intent i = new Intent(this, PlayerService.class);
            i.setAction(PlayerService.ACTION_PLAY_QUEUE);
            i.putExtra("queue", arr.toString());
            i.putExtra("index", Math.max(0, Math.min(index, songs.size() - 1)));
            startServiceCompat(i);
        } catch (Throwable t) {
            toast("Lagu gagal diputar");
        }
    }

    @Override
    public void playItem(Api.Item item, List<Api.Item> context) {
        if (item == null) return;
        if ("song".equals(item.kind)) {
            List<InnerTube.Song> songs = new ArrayList<>();
            int index = 0;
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
                if (index == 0 && firstMatch > 0
                        && (context.isEmpty()
                                || context.get(0) != item)) {
                    // Ketukan duplikat: identitas objek menang;
                    // tanpa identitas, kemunculan pertama.
                    boolean identityFound = false;
                    for (Api.Item c : context) {
                        if (c == item) identityFound = true;
                    }
                    if (!identityFound) index = firstMatch;
                }
            }
            if (songs.isEmpty()) songs.add(item.toSong());
            playSongs(songs, index);
            return;
        }
        toast("Memuat lagu…");
        Ui.io(() -> {
            List<Api.Item> found = Api.browseSongs(item);
            List<InnerTube.Song> songs = new ArrayList<>();
            for (Api.Item c : found) {
                if ("song".equals(c.kind) && !c.videoId.isEmpty()) {
                    songs.add(c.toSong());
                }
            }
            Ui.main(() -> {
                if (songs.isEmpty()) toast("Tidak ada lagu yang bisa diputar");
                else playSongs(songs, 0);
            });
        });
    }

    @Override
    public void openItem(Api.Item item) {
        if (item == null) return;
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
            i.putExtra("artist", item.artist);
            i.putExtra("artistId", item.artistId);
            i.putExtra("album", item.album);
            i.putExtra("albumId", item.albumId);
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
                Toast.makeText(this, Lang.t(this, msg), Toast.LENGTH_SHORT).show();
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
            String cookie = Auth.cookie(this);
            return "akun:" + (cookie == null ? 0 : cookie.hashCode())
                    + ":" + accountName();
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
                setCompact(false);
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
            if (compactSnap != null) main.removeCallbacks(compactSnap);
            compactSnap = () -> {
                if (compactProgress > 0f && compactProgress < 1f) {
                    setCompact(compactProgress >= 0.5f);
                }
            };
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
        InnerTube.appContext = getApplicationContext();
        InnerTube.authCookie = Auth.cookie(this);
        PlayerService.autoplay = SettingsActivity.savedAutoplay(this);
        dark = "dark".equals(NativeData.theme(this));
        builtLang = Lang.code(this);
        builtContentVersion = getSharedPreferences(
                SettingsActivity.PREFS, MODE_PRIVATE)
                .getInt("contentVersion", 0);
        loadAccountCache();
        lastAccountSig = accountSig();
        setupWindow();
        buildShell();
        // Tab awal dari Pengaturan; extra intent (dari
        // halaman detail dll) tetap menang.
        int startTab = getSharedPreferences(
                SettingsActivity.PREFS, MODE_PRIVATE)
                .getInt("startTab", TAB_HOME);
        selectTab(Math.max(0, Math.min(4,
                getIntent().getIntExtra("tab", startTab))), false);
        tabHistoryReady = true;
        // Bahasa/wilayah konten Otomatis dari lokasi:
        // dicek sekali saat aplikasi dibuka (tanpa
        // pelacakan latar belakang terus-menerus).
        ContentLocale.refreshFromLocation(this, null);
        // Animasi pembuka/splash dihapus (Denny: kadang
        // keluar). Cold start langsung Beranda; cek update
        // cold-start tetap jalan seperti sebelumnya.
        if (savedInstanceState == null)
            Updater.checkColdStart(MainActivity.this);
        schedulePrefetch();
        runOneShotExport();
        if (Auth.isLoggedIn(this)) fetchAccount();
        String crash = MusicApp.consumeLastCrashSummary(this);
        if (crash != null) toast("Catatan crash terakhir: " + crash);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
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
        main.postDelayed(() -> prefetch(Api::prefetchExplore), 2000);
        main.postDelayed(() -> prefetch(Api::prefetchRadio), 4000);
        main.postDelayed(() -> prefetch(Api::prefetchLibrary), 7000);
        main.postDelayed(
                () -> prefetch(Api::prefetchExplorePages), 10000);
    }

    private void prefetch(Runnable work) {
        if (isFinishing() || isDestroyed()) return;
        if (AudioFx.isOfflineMode(this)) return;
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
        boolean nowDark = "dark".equals(NativeData.theme(this));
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
        Updater.resumePendingInstall(this);
        // v1.5.7 (Denny): dialog pembaruan hanya saat aplikasi
        // baru dibuka, jangan setiap saat -- tidak cek di resume.
        main.removeCallbacks(poll);
        main.post(poll);
        try {
            String pending = NativeData.consumePendingWebAction();
            if (pending != null && !pending.isEmpty()) handlePending(pending);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(poll);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (activeTab == TAB_HOME && explorePages != null
                && explorePages.handleBack()) return;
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
            } else {
                toast("Login belum berhasil. Coba lagi ya, Denny");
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
                JSONObject photo = head.optJSONObject("accountPhoto");
                String url = "";
                if (photo != null) {
                    JSONArray thumbs = photo.optJSONArray("thumbnails");
                    if (thumbs != null && thumbs.length() > 0) {
                        JSONObject last = thumbs.optJSONObject(thumbs.length() - 1);
                        if (last != null) url = last.optString("url");
                    }
                }
                JSONObject acc = new JSONObject();
                acc.put("name", runsText(head.optJSONObject("accountName")));
                String handle = runsText(head.optJSONObject("email"));
                if (handle.isEmpty()) {
                    handle = runsText(head.optJSONObject("channelHandle"));
                }
                if (handle.isEmpty()) {
                    handle = runsText(head.optJSONObject("accountByline"));
                }
                acc.put("handle", handle);
                acc.put("photo", Img.thumb(url, 160));
                if (gen != accountGen
                        || !sigAtStart.equals(accountSig())) return;
                NativeData.setRaw(this, NativeData.KEY_ACCOUNT, acc.toString());
                Ui.main(() -> {
                    if (gen != accountGen
                            || !sigAtStart.equals(accountSig())) return;
                    boolean changed = account == null
                            || !acc.optString("name").equals(
                                    account.optString("name"))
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
        try {
            if (node instanceof JSONObject) {
                JSONObject o = (JSONObject) node;
                if (o.optJSONObject(key) != null) return o.optJSONObject(key);
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    JSONObject found = findObject(o.opt(it.next()), key);
                    if (found != null) return found;
                }
            } else if (node instanceof JSONArray) {
                JSONArray a = (JSONArray) node;
                for (int i = 0; i < a.length(); i++) {
                    JSONObject found = findObject(a.opt(i), key);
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
        Ui.RoundImage avatar = new Ui.RoundImage(this, 999);
        avatar.setBackgroundColor(p.surface2);
        if (!accountPhoto().isEmpty()) Img.load(avatar, accountPhoto(), 128);
        head.addView(avatar, new LinearLayout.LayoutParams(
                Ui.dp(this, 52), Ui.dp(this, 52)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.leftMargin = Ui.dp(this, 14);
        meta.addView(Ui.oneLine(Ui.text(this,
                loggedIn && account != null && !accountName().isEmpty()
                        ? accountName() : "Belum masuk",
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
                            NativeData.importExportJson(MainActivity.this, json);
                            flag.edit().putBoolean("exported_v109", true).apply();
                            dark = "dark".equals(
                                    NativeData.theme(MainActivity.this));
                            loadAccountCache();
                            applyBarColors();
                            rebuildShellForTheme();
                            refreshAllTabs();
                        } catch (Throwable ignored) {}
                        destroyExportWeb();
                    });
                }
            }, "AndroidExport");
            exportWeb.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageFinished(WebView view, String url) {
                    view.evaluateJavascript(
                            "(function(){var o={};"
                                    + "['music-favorites','music-history',"
                                    + "'music-recent-searches','music-theme',"
                                    + "'music-account','music-session']"
                                    + ".forEach(function(k){var v=null;"
                                    + "try{v=localStorage.getItem(k)}catch(e){}"
                                    + "if(v!=null)o[k]=v});"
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

    /**
     * Animasi video pembuka (Denny, 2026-12-18): pakai video
     * splash HD yang dibikin kemarin (assets/splash.mp4).
     * Ketuk untuk lewati. Gagal putar -> SplashView lama.
     */
    private void showSplash() {
        try {
            FrameLayout overlay = new FrameLayout(this);
            overlay.setBackgroundColor(0xFF7C3AED);
            android.view.SurfaceView surface =
                    new android.view.SurfaceView(this);
            FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            slp.gravity = Gravity.CENTER;
            overlay.addView(surface, slp);
            splashOverlay = overlay;
            root.addView(overlay, Ui.matchParent());

            tabContainer.setAlpha(0f);
            tabContainer.setScaleX(0.965f);
            tabContainer.setScaleY(0.965f);
            dockWrap.setAlpha(0f);
            dockWrap.setTranslationY(Ui.dp(this, 26));
            // v1.6.1 (Denny): video splash sendiri berakhir
            // dengan Beranda putih palsu (~detik ke-2 ke atas)
            // -- itu "bagian putih-putih" sebelum Beranda asli.
            // Sekarang video dipotong sebelum bagian itu dan
            // crossfade langsung ke Beranda asli (di onPrepared).

            overlay.setOnClickListener(v -> finishSplash());
            surface.getHolder().addCallback(
                    new android.view.SurfaceHolder.Callback() {
                @Override public void surfaceCreated(
                        android.view.SurfaceHolder holder) {
                    try {
                        android.media.MediaPlayer mp =
                                new android.media.MediaPlayer();
                        splashPlayer = mp;
                        android.content.res.AssetFileDescriptor afd =
                                getAssets().openFd("splash.mp4");
                        mp.setDataSource(afd.getFileDescriptor(),
                                afd.getStartOffset(), afd.getLength());
                        afd.close();
                        mp.setSurface(holder.getSurface());
                        mp.setOnVideoSizeChangedListener((m, vw, vh) -> {
                            // Centre-crop: scale surface to fill.
                            try {
                                int sw = overlay.getWidth();
                                int sh = overlay.getHeight();
                                if (sw <= 0 || sh <= 0 || vw <= 0) return;
                                float scale = Math.max(
                                        sw / (float) vw, sh / (float) vh);
                                FrameLayout.LayoutParams lp =
                                        (FrameLayout.LayoutParams)
                                                surface.getLayoutParams();
                                lp.width = Math.round(vw * scale);
                                lp.height = Math.round(vh * scale);
                                lp.gravity = Gravity.CENTER;
                                surface.setLayoutParams(lp);
                            } catch (Throwable ignored) {}
                        });
                        mp.setOnCompletionListener(m -> finishSplash());
                        mp.setOnErrorListener((m, what, extra) -> {
                            finishSplash();
                            return true;
                        });
                        mp.prepareAsync();
                        mp.setOnPreparedListener(m -> {
                            try {
                                m.start();
                                main.postDelayed(() -> {
                                    if (splashOverlay == null) return;
                                    tabContainer.animate().alpha(1f)
                                            .scaleX(1f).scaleY(1f)
                                            .setDuration(560)
                                            .setInterpolator(
                                                    new DecelerateInterpolator(1.6f))
                                            .start();
                                    dockWrap.animate().alpha(1f)
                                            .translationY(0f)
                                            .setDuration(560)
                                            .setInterpolator(
                                                    new DecelerateInterpolator(1.6f))
                                            .start();
                                }, 1600);
                                main.postDelayed(
                                        MainActivity.this::finishSplash,
                                        2000);
                            } catch (Throwable t) {
                                finishSplash();
                            }
                        });
                    } catch (Throwable t) {
                        finishSplash();
                    }
                }
                @Override public void surfaceChanged(
                        android.view.SurfaceHolder h, int f, int w, int ht) {}
                @Override public void surfaceDestroyed(
                        android.view.SurfaceHolder h) {}
            });
            // Safety: never trap Denny on the splash.
            main.postDelayed(this::finishSplash, 5200);
        } catch (Throwable ignored) {
            finishSplash();
        }
    }

    private void finishSplash() {
        if (splashOverlay == null) return;
        View overlay = splashOverlay;
        splashOverlay = null;
        try {
            if (splashPlayer != null) {
                splashPlayer.release();
                splashPlayer = null;
            }
        } catch (Throwable ignored) {}
        tabContainer.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(480)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
        dockWrap.animate().alpha(1f).translationY(0f)
                .setDuration(480)
                .setInterpolator(new DecelerateInterpolator(1.6f))
                .start();
        overlay.animate().alpha(0f).setDuration(480)
                .withEndAction(() -> {
                    try {
                        if (overlay.getParent() != null) {
                            ((ViewGroup) overlay.getParent())
                                    .removeView(overlay);
                        }
                    } catch (Throwable ignored) {}
                }).start();
        Updater.checkColdStart(MainActivity.this);
    }

    private void buildShell() {
        // v1.5.7 (Denny): mini bar kosong setelah tutup recent
        // app & buka lagi -- shell dibangun ulang (fetchAccount)
        // dengan mini view baru yang kosong, tapi miniForVid
        // masih lagu lama sehingga refreshMini tidak mengisi.
        miniForVid = "";
        Ui.P p = Ui.palette(dark);
        root = new FrameLayout(this);
        root.setBackgroundColor(p.bg);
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
        miniLp.leftMargin = Ui.dp(this, 16);
        miniLp.rightMargin = Ui.dp(this, 16);
        miniLp.bottomMargin = Ui.dp(this, 82);
        dockWrap.addView(mini, miniLp);

        // Compact circles
        compactActiveCircle = buildCompactCircle(p, TAB_ICONS[activeTab]);
        compactActiveIcon = (Ui.IconView) compactActiveCircle.getChildAt(0);
        compactActiveIcon.setIconColor(Ui.tabColor(activeTab));
        Ui.a11y(compactActiveCircle,
                "Tab aktif, ketuk untuk membuka bottom bar", null);
        compactActiveCircle.setOnClickListener(v -> setCompact(false));
        FrameLayout.LayoutParams cacLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 58), Ui.dp(this, 58));
        cacLp.gravity = Gravity.BOTTOM | Gravity.START;
        cacLp.leftMargin = Ui.dp(this, 16);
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
        cscLp.rightMargin = Ui.dp(this, 16);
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
            TextView label = Ui.oneLine(Ui.text(this, TAB_LABELS[i],
                    TAB_LABELS[i].length() > 9 ? 9.5f : 10.5f,
                    false, dark ? 0xFFD1D1D6 : 0xFF3A3A3C));
            label.setGravity(Gravity.CENTER);
            item.addView(label);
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
        dockLp.leftMargin = Ui.dp(this, 16);
        dockLp.rightMargin = Ui.dp(this, 16);
        dockLp.bottomMargin = Ui.dp(this, 10);
        dockHolder.setLayoutParams(dockLp);
        dockHolder.setElevation(Ui.dp(this, 10));
        dockHolder.setTag("dockHolder");
        dockWrap.addView(dockHolder);
        // v1.7.4 (Denny): oval bisa diseret kiri-kanan seperti
        // BitChord, tap biasa tetap jalan.
        Ui.attachPillDrag(this, dockHolder, dockPill, dockItems,
                Ui.palette(dark), new Ui.PillDrag() {
            @Override public int currentTab() { return activeTab; }
            @Override public void onHover(int tab) {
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
        Ui.installFrosted(mini, dark, tabContainer);
        Ui.installFrosted(dockBgView, dark, tabContainer);
        Ui.installFrosted(compactActiveCircle, dark, tabContainer);
        Ui.installFrosted(compactSearchCircle, dark, tabContainer);

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            insetTop = insets.getSystemWindowInsetTop();
            insetBottom = insets.getSystemWindowInsetBottom();
            applyDockInsets();
            return insets;
        });
        setContentView(root);
        if (splashOverlay != null) {
            // v1.5.7: rebuild shell (akun termuat) jangan membuang
            // animasi pembuka yang sedang jalan.
            if (splashOverlay.getParent() != null) {
                ((ViewGroup) splashOverlay.getParent())
                        .removeView(splashOverlay);
            }
            root.addView(splashOverlay, Ui.matchParent());
        }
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
        return circle;
    }

    private void applyDockInsets() {
        if (dockWrap == null) return;
        View dockHolder = dockWrap.findViewWithTag("dockHolder");
        if (dockHolder != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) dockHolder.getLayoutParams();
            lp.bottomMargin = insetBottom + Ui.dp(this, 10);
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
        metaLp.leftMargin = Ui.dp(this, 11);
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
        Ui.expandTouch(nextBtn);
        nextBtn.setOnClickListener(v -> sendService(PlayerService.ACTION_NEXT));
        row.addView(nextBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 44)));

        bar.addView(row, Ui.matchParent());
        bar.setVisibility(View.GONE);

        // Tap opens player; swipe down dismisses + clears queue.
        final float[] downY = {0f};
        final boolean[] swiped = {false};
        bar.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY[0] = e.getRawY();
                    swiped[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dy = e.getRawY() - downY[0];
                    if (dy > 0) {
                        bar.setTranslationY(dy * 0.7f);
                        if (dy > Ui.dp(this, 44)) swiped[0] = true;
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float dy = e.getRawY() - downY[0];
                    if (swiped[0] || dy > Ui.dp(this, 64)) {
                        bar.animate().translationY(Ui.dp(this, 120)).alpha(0f)
                                .setDuration(220).withEndAction(() -> {
                                    bar.setTranslationY(0);
                                    bar.setAlpha(1f);
                                    sendService(PlayerService.ACTION_STOP);
                                }).start();
                    } else {
                        bar.animate().translationY(0).setDuration(180).start();
                        if (e.getActionMasked() == MotionEvent.ACTION_UP
                                && Math.abs(dy) < Ui.dp(this, 14)) {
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
        try {
            Intent intent = new Intent(this, PlayerActivity.class);
            // Koordinat asli mini bar (compact/expanded +
            // insetBottom apa adanya) untuk morph player.
            if (mini != null && mini.getWidth() > 0) {
                int[] loc = new int[2];
                mini.getLocationOnScreen(loc);
                int ty = Math.round(mini.getTranslationY());
                intent.putExtra("miniLeft", loc[0]);
                intent.putExtra("miniTop", loc[1] + ty);
                intent.putExtra("miniRight", loc[0] + mini.getWidth());
                intent.putExtra("miniBottom",
                        loc[1] + ty + mini.getHeight());
                // Thumbnail asli (menyusut maupun tidak)
                // untuk animasi cover pemutar persis mock.
                if (miniCover != null && miniCover.getWidth() > 0) {
                    int[] cloc = new int[2];
                    miniCover.getLocationOnScreen(cloc);
                    intent.putExtra("miniCoverLeft", cloc[0]);
                    intent.putExtra("miniCoverTop", cloc[1] + ty);
                    intent.putExtra("miniCoverRight",
                            cloc[0] + miniCover.getWidth());
                    intent.putExtra("miniCoverBottom",
                            cloc[1] + ty + miniCover.getHeight());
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
            mini.setVisibility(View.GONE);
            if (compact) setCompact(false);
            miniForVid = "";
            return;
        }
        mini.setVisibility(View.VISIBLE);
        if (!song.videoId.equals(miniForVid)) {
            miniForVid = song.videoId;
            miniTitle.setText(song.title == null ? "" : song.title);
            miniArtist.setText(song.artist == null ? "" : song.artist);
            Ui.a11y(mini, "Sedang diputar: "
                    + (song.title == null ? "" : song.title)
                    + (song.artist == null || song.artist.isEmpty()
                            ? "" : ", " + song.artist)
                    + ". Ketuk untuk membuka pemutar", null);
            Img.load(miniCover, song.thumbnail, 120);
        }
        boolean buffering = PlayerService.isBuffering()
                && !PlayerService.isPlaying();
        miniSpinner.setVisibility(buffering ? View.VISIBLE : View.GONE);
        miniPlayIcon.setVisibility(buffering ? View.GONE : View.VISIBLE);
        miniPlayIcon.setType(PlayerService.isPlaying()
                ? Ui.IconView.PAUSE : Ui.IconView.PLAY);
        if (mini != null && mini.getChildCount() > 2) {
            // Baris isi mini sesudah lapisan frosted.
            View row = mini.getChildAt(mini.getChildCount() - 1);
            if (row instanceof ViewGroup
                    && ((ViewGroup) row).getChildCount() > 2) {
                Ui.a11y(((ViewGroup) row).getChildAt(2),
                        PlayerService.isPlaying()
                                ? "Jeda" : "Putar", null);
            }
        }
    }

    // ---- dock animation ---------------------------------------------------------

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
                ? tabContainer.getChildAt(0) : null;
        View newView = pages[tab] == null ? null : pages[tab].view();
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
                float dir = tab > prevTab ? 1f : -1f;
                newView.setAlpha(0f);
                newView.setTranslationX(dir * Ui.dp(this, 26));
                newView.animate().alpha(1f).translationX(0f)
                        .setDuration(Ui.animMs(this, 300))
                        .setInterpolator(new DecelerateInterpolator(1.6f))
                        .start();
                final View out = oldView;
                out.animate().alpha(0f)
                        .translationX(-dir * Ui.dp(this, 18))
                        .setDuration(Ui.animMs(this, 240))
                        .withEndAction(() -> {
                            tabContainer.removeView(out);
                            out.setAlpha(1f);
                            out.setTranslationX(0f);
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
        View dockHolderView = dockWrap == null ? null
                : dockWrap.findViewWithTag("dockHolder");
        if (dockHolderView instanceof ViewGroup
                && ((ViewGroup) dockHolderView).getChildCount() > 0) {
            Ui.refreshFrosted(
                    ((ViewGroup) dockHolderView).getChildAt(0));
        }
        if (compactActiveIcon != null) {
            compactActiveIcon.setType(TAB_ICONS[tab]);
            compactActiveIcon.setIconColor(Ui.tabColor(tab));
        }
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
                if (animate) {
                    ValueAnimator anim = ValueAnimator.ofFloat(
                            dockPill.getTranslationX(), targetX);
                    anim.setDuration(Ui.animMs(this, 340));
                    anim.setInterpolator(new DecelerateInterpolator(1.6f));
                    anim.addUpdateListener(a ->
                            dockPill.setTranslationX(
                                    (Float) a.getAnimatedValue()));
                    anim.start();
                } else {
                    dockPill.setTranslationX(targetX);
                }
            } catch (Throwable ignored) {}
        });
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
        View dockHolder = dockWrap.findViewWithTag("dockHolder");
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
            cl.width = cover; cl.height = cover;
            miniCover.setLayoutParams(cl);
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
            c.setVisibility(compactProgress <= 0f
                    ? View.GONE : View.VISIBLE);
            c.setAlpha(compactProgress);
            float scale = 0.7f + 0.3f * compactProgress;
            c.setScaleX(scale);
            c.setScaleY(scale);
            FrameLayout.LayoutParams clp =
                    (FrameLayout.LayoutParams) c.getLayoutParams();
            clp.width = slimH;
            clp.height = slimH;
            clp.bottomMargin = insetBottom + Ui.dp(this, 14);
            c.setLayoutParams(clp);
        }
        if (mini != null) {
            int screenW = getResources().getDisplayMetrics().widthPixels;
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) mini.getLayoutParams();
            int fullW = screenW - Ui.dp(this, 32);
            int pillW = screenW - Ui.dp(this, 168); // v1.2.9 longer
            lp.width = Math.round(fullW + (pillW - fullW) * compactProgress);
            lp.height = slimH;
            lp.leftMargin = Math.round(Ui.dp(this, 16)
                    + (Ui.dp(this, 84) - Ui.dp(this, 16)) * compactProgress);
            lp.rightMargin = Ui.dp(this, 16);
            lp.bottomMargin = insetBottom + Math.round(Ui.dp(this, 82)
                    + (Ui.dp(this, 14) - Ui.dp(this, 82)) * compactProgress);
            mini.setLayoutParams(lp);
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
                    if (x > 0) {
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
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, Ui.dp(this, 170));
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
        java.util.function.Consumer<List<Api.Section>> render = sections -> {
            int keepY = scroll.getScrollY();
            java.util.Map<String, Integer> shelfX =
                    captureShelfScroll.get();
            col.removeAllViews();
            col.addView(Ui.header(MainActivity.this, "Beranda", null));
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
                boolean cards = i == 0
                        || section.title.toLowerCase()
                        .contains("dengarkan lagi");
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
                        1);
                sectionView.setTag("shelf:" + section.title);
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
        };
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
                    col.addView(Ui.header(MainActivity.this,
                            "Beranda", null));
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
                        if (sections != null) {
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
                                    col.addView(Ui.header(
                                            MainActivity.this,
                                            "Beranda", null));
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
