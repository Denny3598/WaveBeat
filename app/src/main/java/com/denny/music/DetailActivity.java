package com.denny.music;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import android.animation.ValueAnimator;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Halaman detail album/artis/playlist/mix/podcast (full-native
 * v1.0.9), port renderBrowse di index.html: cover full-bleed
 * memudar di bawah ke latar blur warna cover, tombol kembali +
 * urutkan kaca, judul/subjudul tengah, Acak + Putar, daftar lagu
 * (antrean mengikuti sortir), rak-rak di bawah dengan
 * "Rilis untuk Anda" paling akhir. Artis: foto besar + nama di
 * atas foto, pendengar bulanan, lagu teratas, rak album/single,
 * artis serupa bulat. v1.1.9: dock + mini bar juga tampil di
 * halaman detail (permintaan Denny, semua halaman).
 */
public class DetailActivity extends Activity implements Host {

    private static final Pattern RILIS = Pattern.compile(
            "rilis untuk (anda|kamu)|rilis untukmu|new releases for you",
            Pattern.CASE_INSENSITIVE);
    private static final int MAX_ROWS = 400;

    private Api.Item item = new Api.Item();
    private Api.Detail detail;
    private boolean darkTheme;
    private String builtLang = "id";
    private int insetTopPx;
    private int insetBottomPx;
    private boolean destroyed;
    private boolean offlineBlocked;
    private int loadGen;
    private int heroGen;
    // v1.7.2: Apple motion cover on album hero.
    private TextureView heroMotion;
    private MediaPlayer heroMotionPlayer;
    private String heroMotionFor = "";
    private boolean albumNumbered;

    private FrameLayout root;
    private ImageView bgBlur;
    private ScrollView scroll;
    private LinearLayout content;
    private FrameLayout backBtn;
    private FrameLayout sortBtn;
    private FrameLayout shareBtn; // v1.8.5 Denny: share halaman artis
    private ExplorePages explorePages;
    private int prevShareVis = View.GONE, prevSortVis = View.GONE;
    private FrameLayout artistPlayBtn;
    private Ui.IconView artistPlayIcon;
    private int signatureColor = 0;
    private String signatureFor = "";
    private LinearLayout songListBox;
    private LinearLayout bottomBar;
    private FrameLayout detailMini;
    private FrameLayout detailDockHolder;
    private FrameLayout compactActiveCircle, compactSearchCircle;
    private float compactProgress = 0f;
    private ValueAnimator compactAnim;
    private Runnable compactSnap;
    private TextView miniTitle, miniArtist;
    private LinearLayout miniMeta;
    private Ui.IconView miniPlayIcon;
    private FrameLayout miniNextBtn;
    private Ui.RoundImage miniCover;
    private String miniForVid = "";
    private int originTab = 0;
    private int dynamicText = 0, dynamicMuted = 0, dynamicAccent = 0;
    private View heroFade;
    private int heroFadeColor = 0;
    private android.graphics.Bitmap heroBackdrop; // v1.8.1
    private float heroFadeEdge = 0.7f;
    private boolean heroAlbum = false;
    private final android.os.Handler mainHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean resumed = false;
    private final Runnable miniPoll = new Runnable() {
        @Override public void run() {
            // Poll hanya saat halaman benar-benar terlihat;
            // di bawah pemutar/tab lain tidak jalan.
            if (destroyed || !resumed) return;
            refreshDetailMini();
            mainHandler.postDelayed(this, 700);
        }
    };

    private List<Api.Item> originalSongs = new ArrayList<>();
    private List<Api.Item> displayedSongs = new ArrayList<>();
    private String sortMode = "asli";
    // Cari di playlist (bukan album/artis): query + kotak + tinggi
    // keyboard, supaya daftar bisa naik mengikuti keyboard.
    private String playlistQuery = "";
    private int songRowLimit = 100;
    private Runnable pendingPlaylistSearch;
    private EditText playlistSearchBox;
    private int keyboardInsetPx = 0;
    private boolean searchScrollPosted = false;

    // ---- lifecycle ---------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            darkTheme = "dark".equals(NativeData.theme(this));
            builtLang = Lang.code(this);
        } catch (Throwable ignored) {}
        item = itemFromIntent(getIntent());
        // v1.6.8 (Denny): sort by diingat per playlist, keluar
        // masuk halaman tidak balik ke urutan asli lagi.
        String savedSort = NativeData.playlistSort(this, sortKey());
        if (!savedSort.isEmpty()) sortMode = savedSort;
        originTab = getIntent() == null ? 0
                : Math.max(0, Math.min(4,
                        getIntent().getIntExtra("tab", 0)));
        insetTopPx = statusBarHeight();
        setupWindow();
        buildShell();
        if (AudioFx.isOfflineMode(this)) {
            // Mode offline: detail jaringan tidak dimuat.
            showOfflineBlocked();
        } else {
            render(null, true);
            load();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        mainHandler.removeCallbacks(miniPoll);
        mainHandler.post(miniPoll);
        // v1.7.6: tema/bahasa diganti di Pengaturan -> halaman
        // ini ikut berubah saat kembali, bukan tema lama.
        boolean nowDark = "dark".equals(NativeData.theme(this));
        if (nowDark != darkTheme
                || !Lang.code(this).equals(builtLang)) {
            recreate();
            return;
        }
        // Mode offline diganti di Pengaturan: halaman ini
        // ikut menahan/memulihkan muatan jaringannya.
        boolean offline = AudioFx.isOfflineMode(this);
        if (offline && !offlineBlocked) {
            showOfflineBlocked();
        } else if (!offline && offlineBlocked) {
            offlineBlocked = false;
            render(null, true);
            load();
        }
        refreshDetailMini();
    }

    @Override
    protected void onPause() {
        resumed = false;
        mainHandler.removeCallbacks(miniPoll);
        super.onPause();
    }

    /** Pesan simple mode offline + arah ke unduhan/Perpus. */
    private void showOfflineBlocked() {
        offlineBlocked = true;
        loadGen++; // hasil muatan jaringan lama dibuang
        Ui.P p = Ui.palette(darkTheme);
        if (bgBlur != null) bgBlur.setAlpha(0f);
        stopHeroMotion();
        if (sortBtn != null) sortBtn.setVisibility(View.GONE);
        if (shareBtn != null) shareBtn.setVisibility(View.GONE);
        content.removeAllViews();
        songListBox = null;
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(Ui.dp(this, 36), insetTopPx + Ui.dp(this, 120),
                Ui.dp(this, 36), 0);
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
            } catch (Throwable ignored) {}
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
        toLibrary.setOnClickListener(v -> {
            try {
                Intent i = new Intent(this, MainActivity.class)
                        .putExtra("tab", 3)
                        .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(i);
                finish();
            } catch (Throwable ignored) {}
        });
        col.addView(toLibrary);
        content.addView(col);
    }

    @Override
    public void onBackPressed() {
        if (explorePages != null && explorePages.handleBack()) return;
        super.onBackPressed();
    }

    @Override
    public void finish() {
        super.finish();
        // v1.2.0: dock+mini diam saat halaman ditutup.
        overridePendingTransition(0, 0);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        mainHandler.removeCallbacks(miniPoll);
        loadGen++;
        stopHeroMotion();
        super.onDestroy();
    }

    private Api.Item itemFromIntent(Intent intent) {
        Api.Item it = new Api.Item();
        try {
            if (intent != null) {
                it.kind = nz(intent.getStringExtra("kind"));
                it.browseId = nz(intent.getStringExtra("browseId"));
                it.playlistId = nz(intent.getStringExtra("playlistId"));
                it.videoId = nz(intent.getStringExtra("videoId"));
                it.title = nz(intent.getStringExtra("title"));
                it.subtitle = nz(intent.getStringExtra("subtitle"));
                it.thumbnail = nz(intent.getStringExtra("thumbnail"));
                it.artist = nz(intent.getStringExtra("artist"));
                it.artistId = nz(intent.getStringExtra("artistId"));
                it.album = nz(intent.getStringExtra("album"));
                it.albumId = nz(intent.getStringExtra("albumId"));
            }
        } catch (Throwable ignored) {}
        if (it.kind.isEmpty()) it.kind = "album";
        return it;
    }

    private void setupWindow() {
        Window w = getWindow();
        Ui.P p = Ui.palette(darkTheme);
        w.setBackgroundDrawable(new ColorDrawable(p.bg));
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        }
        // Ikon status bar: putih di tema gelap / di atas
        // foto artis, hitam di tema terang. Lewat
        // WindowInsetsController juga (flag deprecated
        // saja tidak mengalahkan tema di HP Denny).
        boolean lightIcons = darkTheme || "artist".equals(item.kind);
        Ui.applySystemBars(w, lightIcons);
        w.getDecorView().setOnApplyWindowInsetsListener((v, insets) -> {
            insetTopPx = insets.getSystemWindowInsetTop();
            // Pisahkan keyboard dari nav bar: insetBottomPx tetap
            // nav bar saja (mini/bottom bar tidak ikut naik),
            // keyboardInsetPx dipakai padding konten + scroll
            // kotak cari playlist.
            int bottom = insets.getSystemWindowInsetBottom();
            if (Build.VERSION.SDK_INT >= 30) {
                keyboardInsetPx = insets.getInsets(
                        WindowInsets.Type.ime()).bottom;
                insetBottomPx = insets.getInsets(
                        WindowInsets.Type.navigationBars()).bottom;
            } else if (bottom > insetBottomPx + Ui.dp(this, 120)) {
                keyboardInsetPx = bottom - insetBottomPx;
            } else {
                keyboardInsetPx = 0;
                insetBottomPx = bottom;
            }
            applyInsets();
            if (keyboardInsetPx > 0) scrollPlaylistSearchUp();
            return insets;
        });
    }

    private int statusBarHeight() {
        try {
            int id = getResources().getIdentifier(
                    "status_bar_height", "dimen", "android");
            if (id > 0) return getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) {}
        return Ui.dp(this, 24);
    }

    private void buildShell() {
        miniForVid = ""; // v1.5.7 mini baru harus terisi lagi
        Ui.P p = Ui.palette(darkTheme);
        root = new FrameLayout(this);
        root.setBackgroundColor(p.bg);

        // Latar dinamis v1.0.10: blur warna cover mengisi SELURUH
        // halaman (seperti referensi Jamila Denny), bukan cuma strip
        // 560dp di atas yang memudar ke putih polos. Overlay tema
        // tipis di atas, makin kuat ke bawah supaya daftar lagu tetap
        // terbaca, tapi warna cover tetap terasa di seluruh halaman.
        bgBlur = new ImageView(this);
        bgBlur.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgBlur.setAlpha(0f);
        // Slight overscale so blur edges never show.
        bgBlur.setScaleX(1.18f);
        bgBlur.setScaleY(1.18f);
        root.addView(bgBlur, Ui.matchParent());
        View bgFade = new View(this);
        GradientDrawable fade = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                // v1.7.6 (Denny): tema hitam di semua tempat --
                // overlay gelap diperkuat, cover terang tidak
                // lagi bikin halaman detail ikut terang.
                new int[]{withAlpha(p.bg, darkTheme ? 0x59 : 0x1F),
                        withAlpha(p.bg, darkTheme ? 0xA6 : 0x66),
                        withAlpha(p.bg, darkTheme ? 0xE6 : 0xA6)});
        fade.setGradientType(GradientDrawable.LINEAR_GRADIENT);
        bgFade.setBackground(fade);
        root.addView(bgFade, Ui.matchParent());

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        // v1.7.4: fade cover meleleh melewati batas hero.
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, Ui.matchParent());

        // Denny: tombol ATAS kembali/berbagi/sortir lebih
        // kecil (visual 45dp, sentuh 48dp) dan kacanya
        // lebih frosted seperti foto referensi. Acak/+
        // baris Putar tetap 56dp kaca bening seperti acak.
        backBtn = glassButton(Ui.IconView.CHEVRON_LEFT, 45,
                v -> {
                    if (explorePages == null
                            || !explorePages.handleBack()) finish();
                });
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 48), Ui.dp(this, 48));
        backLp.gravity = Gravity.TOP | Gravity.START;
        backLp.leftMargin = Ui.dp(this, 21);
        root.addView(backBtn, backLp);

        // v1.8.5 (Denny foto Jennie): tombol share pojok
        // kanan atas halaman artis, ala liquid glass.
        shareBtn = glassButton(Ui.IconView.SHARE, 45,
                v -> shareArtist());
        FrameLayout.LayoutParams shareLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 48), Ui.dp(this, 48));
        shareLp.gravity = Gravity.TOP | Gravity.END;
        shareLp.rightMargin = Ui.dp(this, 21);
        shareBtn.setVisibility("artist".equals(item.kind)
                || nz(item.browseId).startsWith("UC")
                ? View.VISIBLE : View.GONE);
        root.addView(shareBtn, shareLp);

        sortBtn = glassButton(Ui.IconView.SORT, 45, v -> showSortMenu());
        FrameLayout.LayoutParams sortLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 48), Ui.dp(this, 48));
        sortLp.gravity = Gravity.TOP | Gravity.END;
        sortLp.rightMargin = Ui.dp(this, 21);
        sortBtn.setVisibility(View.GONE);
        root.addView(sortBtn, sortLp);

        // Halaman semua isi section artis (Lihat semua):
        // overlay di atas konten, di bawah dock/mini.
        explorePages = new ExplorePages(this, root);
        explorePages.setStackListener(empty -> {
            if (!empty) {
                prevShareVis = shareBtn.getVisibility();
                prevSortVis = sortBtn.getVisibility();
                shareBtn.setVisibility(View.GONE);
                sortBtn.setVisibility(View.GONE);
            } else {
                shareBtn.setVisibility(prevShareVis);
                sortBtn.setVisibility(prevSortVis);
            }
        });
        buildBottomBar(p);
        setContentView(root);
        applyInsets();
        Ui.pullRefresh(this, scroll, () -> load(true));
    }

    private void applyInsets() {
        if (backBtn != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) backBtn.getLayoutParams();
            lp.topMargin = insetTopPx + Ui.dp(this, 15);
            backBtn.setLayoutParams(lp);
        }
        if (sortBtn != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) sortBtn.getLayoutParams();
            lp.topMargin = insetTopPx + Ui.dp(this, 15);
            sortBtn.setLayoutParams(lp);
        }
        if (shareBtn != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) shareBtn.getLayoutParams();
            lp.topMargin = insetTopPx + Ui.dp(this, 15);
            shareBtn.setLayoutParams(lp);
        }
        if (content != null) {
            content.setPadding(0, 0, 0, insetBottomPx
                    + keyboardInsetPx + Ui.dp(this, 170));
        }
        if (bottomBar != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) bottomBar.getLayoutParams();
            lp.bottomMargin = insetBottomPx;
            bottomBar.setLayoutParams(lp);
        }
    }

    /** v1.8.5 (Denny): bagikan halaman artis. */
    private void shareArtist() {
        String name = firstNonEmpty(
                detail == null ? "" : detail.title, item.title);
        String id = firstNonEmpty(item.browseId, item.artistId);
        String link = id.isEmpty() ? ""
                : id.startsWith("UC")
                        ? "\nhttps://music.youtube.com/channel/" + id
                        : "\nhttps://music.youtube.com/browse/" + id;
        String text = name + link;
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(send, "Bagikan"));
        } catch (Exception e) {
            Toast.makeText(this, "Bagikan tidak tersedia",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** Tombol ATAS kembali/berbagi/sortir saja: visual
     *  45dp kaca frosted abu terang seperti mock
     *  referensi Denny, ikon selalu hitam supaya jelas
     *  di cover gelap/terang dan tema gelap. Area sentuh
     *  diatur pemanggil 48dp. */
    private FrameLayout glassButton(int iconType, int sizeDp,
                                    View.OnClickListener click) {
        FrameLayout b = new FrameLayout(this);
        View circle = new View(this);
        circle.setBackground(Ui.topGlass(this));
        b.addView(circle, Ui.centered(Ui.dp(this, sizeDp),
                Ui.dp(this, sizeDp)));
        Ui.IconView icon = new Ui.IconView(this, iconType);
        icon.setIconColor(0xFF111111);
        icon.setStrokeUnits(2f);
        b.addView(icon, Ui.centered(Ui.dp(this, 22),
                Ui.dp(this, 22)));
        Ui.a11y(b, Ui.iconLabel(iconType), null);
        b.setOnClickListener(click);
        return b;
    }

    // ---- loading -----------------------------------------------------------

    private void load() { load(false); }

    private void load(boolean force) {
        if (force) {
            // Pull-to-refresh / coba lagi: buang cache halaman
            // ini supaya benar-benar dimuat ulang dari server.
            Api.invalidatePageCache("detail|");
            Api.invalidatePageCache("browseSongs|");
        }
        if (AudioFx.isOfflineMode(this)) {
            showOfflineBlocked();
            return;
        }
        offlineBlocked = false;
        final int gen = ++loadGen;
        final Api.Item target = item;
        Ui.io(() -> {
            Api.Detail got = null;
            try {
                // Artis: tampil bertahap begitu data utama
                // tiba; hasil lengkap menyusul menggantikannya
                // dengan posisi scroll dipertahankan.
                got = Api.detailProgressive(target, early -> {
                    if (early == null) return;
                    Ui.main(() -> {
                        if (destroyed || gen != loadGen) return;
                        detail = early;
                        int y = scroll == null ? 0
                                : scroll.getScrollY();
                        render(early, false);
                        recolorContent(content);
                        if (y > 0 && scroll != null) {
                            scroll.post(() -> scroll.scrollTo(0, y));
                        }
                    });
                });
            } catch (Throwable ignored) {}
            final Api.Detail result = got;
            Ui.main(() -> {
                if (destroyed || gen != loadGen) return;
                detail = result;
                int y = scroll == null ? 0 : scroll.getScrollY();
                render(result, false);
                recolorContent(content);
                if (y > 0 && scroll != null) {
                    scroll.post(() -> scroll.scrollTo(0, y));
                }
            });
        });
    }

    // ---- rendering ---------------------------------------------------------

    private void render(Api.Detail d, boolean loading) {
        Ui.P p = Ui.palette(darkTheme);
        content.removeAllViews();
        songListBox = null;

        boolean isArtist = "artist".equals(kindOf(d));
        // Album/EP/Single satu perlakuan: latar dinamis dari
        // cover + melt 92/8. EP/Single kadang datang sebagai
        // kind playlist/album dengan meta "EP • tahun" /
        // "Single • tahun", jadi meta/subtitle ikut dibaca.
        String metaProbe = (nz(d == null ? "" : d.meta) + " "
                + nz(d == null ? "" : d.subtitle) + " "
                + nz(item.subtitle)).trim().toLowerCase(Locale.ROOT);
        boolean isReleaseMeta = metaProbe.startsWith("album")
                || metaProbe.startsWith("ep ")
                || metaProbe.startsWith("ep \u2022")
                || metaProbe.startsWith("single")
                || metaProbe.contains("\u2022 ep")
                || metaProbe.contains("\u2022 single");
        boolean isAlbum = "album".equals(kindOf(d))
                || nz(item.browseId).startsWith("MPRE")
                || nz(item.albumId).startsWith("MPRE")
                || isReleaseMeta;
        if (isArtist) isAlbum = false;
        String cover = firstNonEmpty(d == null ? "" : d.thumbnail,
                item.thumbnail);
        if (cover.isEmpty() && d != null && d.songs != null) {
            for (Api.Item song : d.songs) {
                if (song != null && !nz(song.thumbnail).isEmpty()) {
                    cover = song.thumbnail;
                    break;
                }
            }
        }
        String title = firstNonEmpty(d == null ? "" : d.title, item.title);
        if (title.isEmpty()) title = "Music";
        String subtitle = firstNonEmpty(d == null ? "" : d.subtitle,
                item.subtitle);
        if (subtitle.isEmpty() && !isArtist) subtitle = nz(item.artist);

        // Pisahkan lagu utama + rak yang ditampilkan.
        List<Api.Section> shelves = new ArrayList<>();
        String mainTitle = "";
        originalSongs = new ArrayList<>();
        if (d != null) {
            List<Api.Section> allShelves = cleanShelves(d.shelves);
            originalSongs = validSongs(d.songs);
            if (originalSongs.isEmpty()) {
                // Lagu utama dari rak lagu pertama (mis. lagu teratas).
                Api.Section chosen = null;
                for (Api.Section s : allShelves) {
                    if (isPureSongShelf(s)) { chosen = s; break; }
                }
                if (chosen != null) {
                    originalSongs = validSongs(chosen.items);
                    mainTitle = nz(chosen.title);
                    for (Api.Section s : allShelves) {
                        if (s == chosen) continue;
                        // Non-artis: rak lagu murni lain dilewati (JS).
                        if (!isArtist && isPureSongShelf(s)) continue;
                        shelves.add(s);
                    }
                } else {
                    shelves.addAll(allShelves);
                }
            } else {
                Set<String> mainIds = new HashSet<>();
                for (Api.Item s : originalSongs) mainIds.add(s.videoId);
                for (Api.Section s : allShelves) {
                    if (isDuplicateOfMain(s, mainIds)) {
                        if (mainTitle.isEmpty()) mainTitle = nz(s.title);
                        continue;
                    }
                    shelves.add(s);
                }
            }
            // Lagu album sering tanpa cover/album: warisi dari header.
            for (Api.Item s : originalSongs) {
                // v1.7.0 (Denny): album tracks keep the album cover.
                if ("album".equals(kindOf(d)) && !cover.isEmpty()) {
                    s.thumbnail = cover;
                } else if (nz(s.thumbnail).isEmpty()) {
                    s.thumbnail = cover;
                }
                if (nz(s.album).isEmpty() && !isArtist) s.album = title;
                if (nz(s.artist).isEmpty() && !isArtist) {
                    s.artist = firstNonEmpty(
                            d == null ? "" : d.artist, item.artist);
                }
            }
        }
        // "Rilis untuk Anda" selalu paling bawah.
        List<Api.Section> ordered = new ArrayList<>();
        List<Api.Section> rilis = new ArrayList<>();
        for (Api.Section s : shelves) {
            if (isArtist && nz(s.title).trim().equalsIgnoreCase("Video")) {
                continue;
            }
            if (RILIS.matcher(nz(s.title)).find()) rilis.add(s);
            else ordered.add(s);
        }

        displayedSongs = filteredSongs(sortedSongs());
        albumNumbered = isAlbum;
        // Cari lagu hanya di playlist (mix = playlist); album dan
        // artis tidak.
        boolean isPlaylist = !isAlbum && !isArtist
                && ("playlist".equals(kindOf(d))
                    || "mix".equals(kindOf(d)));

        // Hero + judul.
        if (!cover.isEmpty()) {
            heroAlbum = isAlbum;
            content.addView(heroView(p, cover, isArtist, title));
            loadHeroBitmaps(cover, isAlbum);
            if (isArtist) loadArtistLogo(title);
            if (isAlbum && d != null) {
                // Identitas rilisan ikut dikirim (tipe/tahun/jumlah
                // lagu dari meta + lagu pertama) supaya cover
                // bergerak tidak tertukar Album/EP/Single lain.
                loadHeroMotion(title, firstNonEmpty(d.artist,
                        item.artist),
                        originalSongs.isEmpty() ? ""
                                : nz(originalSongs.get(0).title),
                        firstNonEmpty(d.meta, subtitle));
            }
        } else {
            View spacer = new View(this);
            content.addView(spacer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    insetTopPx + Ui.dp(this, 64)));
            bgBlur.setAlpha(0f);
        }
        if (!isArtist) {
            TextView t = Ui.text(this, title, isAlbum ? 28 : 25,
                    true, p.text);
            t.setGravity(Gravity.CENTER);
            t.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                    Ui.dp(this, 20), 0);
            content.addView(t);
        }
        if (isAlbum && d != null) {
            // v1.7.2 foto DRIP: artis di bawah judul, lalu
            // Album \u2022 tahun \u2022 jumlah lagu.
            String artistLine = firstNonEmpty(d.artist, item.artist);
            if (!artistLine.isEmpty()) {
                TextView a = Ui.text(this, artistLine, 19, false,
                        dynamicAccent != 0 ? dynamicAccent : p.muted);
                a.setTag("dynamicAccent");
                a.setGravity(Gravity.CENTER);
                a.setPadding(Ui.dp(this, 20), Ui.dp(this, 4),
                        Ui.dp(this, 20), 0);
                content.addView(a);
            }
            String meta = nz(d.meta);
            if (meta.isEmpty()) meta = subtitle;
            if (!meta.isEmpty()) {
                TextView m = Ui.text(this, meta, 14, false, p.muted);
                m.setGravity(Gravity.CENTER);
                m.setPadding(Ui.dp(this, 20), Ui.dp(this, 3),
                        Ui.dp(this, 20), 0);
                content.addView(m);
            }
        } else if (!subtitle.isEmpty()) {
            TextView sub = Ui.text(this, subtitle, 15, false, p.muted);
            sub.setGravity(Gravity.CENTER);
            sub.setLineSpacing(0, 1.45f);
            sub.setPadding(Ui.dp(this, 24),
                    Ui.dp(this, isArtist ? 14 : 4),
                    Ui.dp(this, 24), 0);
            content.addView(sub);
        }

        sortBtn.setVisibility(!isArtist && originalSongs.size() > 1
                ? View.VISIBLE : View.GONE);
        if (shareBtn != null) {
            // Berbagi tampil di artis dan album; di album ia
            // duduk di kiri tombol sortir (sebelumnya album
            // belum punya tombol berbagi).
            shareBtn.setVisibility(isArtist || isAlbum
                    ? View.VISIBLE : View.GONE);
            FrameLayout.LayoutParams slp =
                    (FrameLayout.LayoutParams)
                            shareBtn.getLayoutParams();
            // Mock revisi disetujui Denny: pasangan
            // berbagi+sortir lebih dekat, celah visual
            // ~8dp (mock 17px/907px). Sortir tetap margin
            // kanan 21dp seimbang tombol kembali kiri;
            // berbagi margin 74dp = 21+48 sentuh sortir
            // +8 celah visual -3 inset visual kedua tombol.
            // Berbagi sendiri margin 21dp sama seperti sortir.
            slp.rightMargin = Ui.dp(this,
                    isAlbum && sortBtn.getVisibility() == View.VISIBLE
                            ? 74 : 21);
            shareBtn.setLayoutParams(slp);
        }

        if (loading) {
            content.addView(Ui.loading(this, "Memuat…"));
            return;
        }

        boolean empty = originalSongs.isEmpty() && ordered.isEmpty()
                && rilis.isEmpty();
        if (empty) {
            content.addView(Ui.empty(this,
                    d == null || Ui.incompleteFlag(d)
                            ? "Gagal memuat. Periksa koneksi lalu coba lagi."
                            : "Tidak ada isi di halaman ini.",
                    () -> load(true)));
            return;
        }
        if (Ui.incompleteFlag(d)) {
            content.addView(Ui.empty(this,
                    "Sebagian halaman belum bisa dimuat. "
                            + "Yang tampil belum tentu semuanya.",
                    () -> load(true)));
        }

        if (!originalSongs.isEmpty()) {
            content.addView(isAlbum || isArtist
                    ? playRowBitChord(p, isArtist) : playRow(p));
            if (isPlaylist) content.addView(playlistSearchView(p));
            if (isAlbum) {
                String about = d == null ? "" : nz(d.description);
                if (!about.isEmpty()) {
                    content.addView(aboutView(p, "About the album",
                            about));
                }
            }
            if (isArtist) {
                View latest = latestReleaseView(p, ordered);
                if (latest != null) content.addView(latest);
            }
            String heading = mainTitle;
            if (isArtist) heading = "Top songs";
            if (isAlbum) heading = "";
            if (!heading.isEmpty() && !heading.equals(title)) {
                if (isArtist && displayedSongs.size() > 8) {
                    final String topHeading = heading;
                    content.addView(artistHeadingRow(p, heading,
                            () -> openArtistAll(topHeading,
                                    displayedSongs)));
                } else {
                    TextView h = Ui.text(this, heading, 22, true, p.text);
                    h.setPadding(Ui.dp(this, 20), Ui.dp(this, 4),
                            Ui.dp(this, 20), Ui.dp(this, 6));
                    content.addView(Ui.oneLine(h));
                }
            }
            if (isArtist) {
                // Top songs tampil di depan maks 8 (2 halaman
                // 4 baris geser); sisanya lewat Lihat semua.
                List<Api.Item> front = displayedSongs.size() > 8
                        ? new ArrayList<>(
                                displayedSongs.subList(0, 8))
                        : displayedSongs;
                content.addView(Ui.pagedSongs(this, front));
            } else {
                songListBox = new LinearLayout(this);
                songListBox.setOrientation(LinearLayout.VERTICAL);
                content.addView(songListBox);
                renderSongList();
            }
        }

        for (Api.Section s : ordered) {
            content.addView(isArtist ? artistSectionView(s)
                    : detailSectionView(s));
        }

        String bio = d == null ? "" : nz(d.description);
        if (!bio.isEmpty() && !bio.equals(subtitle) && !isAlbum) {
            // v1.7.2: section About artis (album About di atas
            // daftar lagu seperti foto DRIP).
            content.addView(aboutView(p, "About", bio));
        }

        for (Api.Section s : rilis) {
            content.addView(isArtist ? artistSectionView(s)
                    : detailSectionView(s));
        }
    }


    /** Judul section artis + tulisan Lihat semua di ujungnya. */
    private View artistHeadingRow(Ui.P p, String heading,
                                  Runnable seeAll) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 4),
                Ui.dp(this, 20), Ui.dp(this, 6));
        TextView h = Ui.oneLine(Ui.text(this, heading, 22, true, p.text));
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setIncludeFontPadding(false);
        row.addView(h, new LinearLayout.LayoutParams(0,
                Ui.dp(this, 34), 1f));
        TextView a = Ui.text(this, "Lihat semua", 16, false, Ui.ACCENT);
        a.setGravity(Gravity.CENTER_VERTICAL);
        a.setIncludeFontPadding(false);
        a.setPadding(Ui.dp(this, 16), 0, 0, 0);
        Ui.a11y(a, "Lihat semua " + heading, null);
        Ui.expandTouch(a);
        a.setOnClickListener(v -> seeAll.run());
        row.addView(a, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 34)));
        return row;
    }

    /**
     * Section halaman artis: yang banyak ditambah tulisan
     * Lihat semua di ujung judul (bukan simbol). Tampil di
     * depan: kartu maks 6, lagu maks 8 (2 halaman 4 baris);
     * klik Lihat semua membuka semua isi section itu
     * (grid Selengkapnya server bila ada).
     */
    private View artistSectionView(Api.Section s) {
        boolean songShelf = isPureSongShelf(s);
        int front = songShelf ? 8 : 6;
        boolean many = s.items.size() > front
                || !nz(s.moreBrowseId).isEmpty();
        final Api.Section sec = s;
        return Ui.sectionView(this, s, !songShelf, null, 1,
                many ? () -> {
                    if (explorePages != null) {
                        explorePages.openSectionAll(sec);
                    }
                } : null,
                front);
    }

    /** Section detail non-artis + Lihat Semua bila banyak /
     *  ada halaman lanjutan server. */
    private View detailSectionView(Api.Section s) {
        boolean many = s.items != null && s.items.size() > 20
                || !nz(s.moreBrowseId).isEmpty();
        final Api.Section sec = s;
        return Ui.sectionView(this, s, !isPureSongShelf(s),
                many && explorePages != null
                        ? () -> explorePages.openSectionAll(sec)
                        : null, 1);
    }

    private void openArtistAll(String heading, List<Api.Item> items) {
        if (explorePages == null) return;
        explorePages.openSectionAll(
                new Api.Section(heading, "", new ArrayList<>(items)));
    }

    /** Warna dominan signature (piksel opak terbanyak). */
    private static int dominantColor(Bitmap bmp) {
        if (bmp == null) return 0;
        try {
            int w = bmp.getWidth(), h = bmp.getHeight();
            int step = Math.max(1, Math.min(w, h) / 120);
            java.util.Map<Integer, long[]> buckets =
                    new java.util.HashMap<>();
            for (int y = 0; y < h; y += step) {
                for (int x = 0; x < w; x += step) {
                    int c = bmp.getPixel(x, y);
                    int a = Color.alpha(c);
                    if (a < 160) continue;
                    int key = ((Color.red(c) >> 4) << 8)
                            | ((Color.green(c) >> 4) << 4)
                            | (Color.blue(c) >> 4);
                    long[] v = buckets.get(key);
                    if (v == null) {
                        v = new long[4];
                        buckets.put(key, v);
                    }
                    v[0] += a;
                    v[1] += (long) Color.red(c) * a;
                    v[2] += (long) Color.green(c) * a;
                    v[3] += (long) Color.blue(c) * a;
                }
            }
            long[] best = null;
            for (long[] v : buckets.values()) {
                if (best == null || v[0] > best[0]) best = v;
            }
            if (best == null || best[0] == 0) return 0;
            return Color.rgb((int) (best[1] / best[0]),
                    (int) (best[2] / best[0]),
                    (int) (best[3] / best[0]));
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * Tombol Putar halaman artis warnanya sama dengan warna
     * signature bila ada signature; ikon menyesuaikan kontras.
     */
    private void applyArtistPlayColor() {
        if (artistPlayBtn == null || signatureColor == 0) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(signatureColor);
        artistPlayBtn.setBackground(bg);
        if (artistPlayIcon != null) {
            double lum = (0.299 * Color.red(signatureColor)
                    + 0.587 * Color.green(signatureColor)
                    + 0.114 * Color.blue(signatureColor)) / 255.0;
            artistPlayIcon.setIconColor(
                    lum > 0.6 ? 0xFF1D1D1F : Color.WHITE);
            artistPlayIcon.invalidate();
        }
    }

    private View heroView(Ui.P p, String cover, boolean isArtist,
                          String title) {
        int width = getResources().getDisplayMetrics().widthPixels;
        int height = isArtist ? Math.round(width * 1.1f) : width;
        FrameLayout hero = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        // Transparent: the baked bottom fade must reveal the blurred
        // dynamic background behind, not a pale surface colour
        // (that pale block was the hard cut Denny saw, v1.0.10).
        img.setBackgroundColor(Color.TRANSPARENT);
        img.setTag("hero");
        hero.addView(img, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (!isArtist) {
            // v1.7.2: cover album bergerak Apple di hero album.
            heroMotion = new TextureView(this);
            heroMotion.setOpaque(false);
            heroMotion.setAlpha(0f);
            heroMotion.setTag("heroMotion");
            hero.addView(heroMotion, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            // v1.7.3 (Denny): batas bawah cover BERGERAK menyatu
            // latar. TextureView video persegi menimpa cover diam
            // yang sudah fade, jadi garis batasnya keras; overlay
            // gradasi ke warna latar dinamis di atas video
            // meniru fadeBottom cover diam persis.
            heroFade = new View(this);
            heroFade.setTag("heroFade");
            // Overlay melt HANYA untuk cover BERGERAK.
            // Cover diam (album maupun playlist) sudah
            // meleleh di bitmapnya sendiri sampai
            // transparan di tepi bawah. Overlay lama yang
            // tetap tampil di playlist menimpa melt itu
            // dengan bitmap backdrop + shade terkompresi
            // setinggi overlay: alpha-nya memuncak tepat
            // di tepi hero lalu turun di ekor 56dp, dan
            // pemetaannya tidak mengikuti latar tetap di
            // belakang scroll -- itulah garis horizontal
            // di atas judul playlist yang terlihat patah
            // saat digeser. Overlay tampil lagi bersama
            // video yang benar-benar jalan (album 92%).
            heroFade.setAlpha(0f);
            heroFadeEdge = height / (float) (height + Ui.dp(this, 56));
            updateHeroFade();
            // v1.7.4 (Denny): fade memanjang 150dp MELEWATI tepi
            // bawah cover dan meleleh ke latar di bawahnya,
            // tidak berhenti solid di tepi (garis kasar).
            hero.setClipChildren(false);
            hero.setClipToPadding(false);
            FrameLayout.LayoutParams fadeLp =
                    new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    height + Ui.dp(this, 56));
            fadeLp.gravity = Gravity.TOP;
            hero.addView(heroFade, fadeLp);
        }
        if (isArtist) {
            // Tanpa signature nama besarnya hitam saja
            // (Denny); bila signature ada, nama ini
            // disembunyikan dan signature tampil apa adanya.
            TextView name = Ui.text(this, title, 60, true, Color.BLACK);
            name.setGravity(Gravity.CENTER);
            // tanpa bayangan hitam sekeliling nama (Denny)
            name.setTag("artistName");
            // Dikecilkan sedikit dari mock Jennie. Autosize
            // bawaan Android tidak cukup mengecilkan nama
            // panjang di HP Denny (BABYMONSTER kepotong jadi
            // BABYMONS), jadi lebar teks diukur sendiri dengan
            // Paint yang sama persis dengan yang menggambar:
            // nama pendek tetap 60sp, nama panjang mengecil
            // sampai seluruhnya muat di antara padding tepi.
            name.setSingleLine(true);
            name.setEllipsize(null);
            name.setPadding(Ui.dp(this, 28), 0, Ui.dp(this, 28), 0);
            float scaledDensity = getResources()
                    .getDisplayMetrics().scaledDensity;
            float maxPx = 60f * scaledDensity;
            float availablePx = width - Ui.dp(this, 56);
            Paint namePaint = name.getPaint();
            namePaint.setTextSize(maxPx);
            float textPx = namePaint.measureText(
                    name.getText().toString());
            float fittedPx = maxPx;
            if (textPx > availablePx && textPx > 0) {
                // Faktor keamanan 1% untuk pembulatan glyph.
                fittedPx = maxPx * (availablePx / textPx) * 0.99f;
            }
            name.setTextSize(android.util.TypedValue
                    .COMPLEX_UNIT_PX, fittedPx);
            FrameLayout.LayoutParams nameLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            nameLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            nameLp.bottomMargin = Math.round(height * 0.05f);
            hero.addView(name, nameLp);
            // v1.7.1 (Denny): Apple Music artist logo over the
            // still hero photo; hidden until a logo is found.
            ImageView logo = new ImageView(this);
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            logo.setTag("artistLogo");
            logo.setVisibility(View.GONE);
            // Signature dikecilkan sedikit dari mock Jennie:
            // 86% lebar layar x 128dp (sebelumnya 94% x
            // 150dp), tetap besar tapi tidak kepotong tepi.
            FrameLayout.LayoutParams logoLp = new FrameLayout.LayoutParams(
                    Math.round(width * 0.86f), Ui.dp(this, 128));
            logoLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            logoLp.bottomMargin = Math.round(height * 0.03f);
            hero.addView(logo, logoLp);
        }
        hero.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height));
        return hero;
    }

    /** v1.7.1: logo nama artis Apple Music, foto tetap diam. */
    private void loadArtistLogo(String title) {
        List<String> titles = new ArrayList<>();
        for (Api.Item s : originalSongs) {
            if (!nz(s.title).isEmpty()) titles.add(s.title);
            if (!nz(s.album).isEmpty()) titles.add(s.album);
        }
        AppleArt.artistLogo(this, title, titles, url -> {
            if (destroyed || url.isEmpty()) return;
            if (content.getChildCount() == 0) return;
            View first = content.getChildAt(0);
            if (!(first instanceof FrameLayout)) return;
            FrameLayout hero = (FrameLayout) first;
            ImageView logo = null;
            View name = null;
            for (int i = 0; i < hero.getChildCount(); i++) {
                View c = hero.getChildAt(i);
                if ("artistLogo".equals(c.getTag())) logo = (ImageView) c;
                if ("artistName".equals(c.getTag())) name = c;
            }
            if (logo == null) return;
            final ImageView lg = logo;
            final View nm = name;
            Img.load(url, 1000, bmp -> {
                if (bmp == null || destroyed) return;
                signatureColor = dominantColor(bmp);
                signatureFor = title;
                applyArtistPlayColor();
                lg.setImageBitmap(bmp);
                lg.setVisibility(View.VISIBLE);
                if (nm != null) nm.setVisibility(View.GONE);
            });
        });
    }

    /** Cover memudar di bawah + latar blur, diproses off-main. */
    private void loadHeroBitmaps(final String cover, final boolean shortFade) {
        loadHeroBitmaps(cover, shortFade, 800);
    }

    private void loadHeroBitmaps(final String cover,
                                 final boolean shortFade,
                                 final int size) {
        final int gen = ++heroGen;
        Img.load(Img.thumb(cover, size), size, bmp -> {
            if (destroyed || gen != heroGen) return;
            if (bmp == null) {
                // URL ukuran besar gagal: coba ukuran lain /
                // URL asli sebelum menyerah, supaya latar
                // dinamis Album/EP/Single tidak kosong.
                if (size > 400) {
                    loadHeroBitmaps(cover, shortFade, 400);
                } else if (!cover.equals(Img.thumb(cover, size))) {
                    Img.load(cover, 400, raw -> {
                        if (raw != null && !destroyed
                                && gen == heroGen) {
                            applyHeroBitmap(raw, shortFade, gen);
                        }
                    });
                }
                return;
            }
            applyHeroBitmap(bmp, shortFade, gen);
        });
    }

    private void applyHeroBitmap(final Bitmap bmp,
                                 final boolean shortFade,
                                 final int gen) {
        {
            if (bmp == null || destroyed) return;
            Ui.io(() -> {
                // Halaman Album/EP/Single: cover diam
                // meleleh hanya di 8% terbawah. Artis
                // memakai fade lama; pemutar tidak disentuh.
                Bitmap faded = shortFade
                        ? Img.fadeBottomAlbumStill(bmp)
                        : Img.fadeBottom(bmp, 1f, false);
                float seamF = (float) getResources()
                        .getDisplayMetrics().widthPixels
                        / Math.max(1, getResources()
                                .getDisplayMetrics().heightPixels);
                Bitmap blurred = Img.blurBg(bmp,
                        shortFade ? seamF : seamF * 1.1f);
                Ui.main(() -> {
                    if (destroyed || gen != heroGen) return;
                    ImageView hero = findHeroImage();
                    if (hero != null && faded != null) {
                        hero.setImageBitmap(faded);
                    }
                    applyDynamicContrast(bmp);
                    if (blurred != null) {
                        heroBackdrop = blurred; // v1.8.1
                        updateHeroFade();
                        bgBlur.setImageBitmap(blurred);
                        bgBlur.animate().alpha(1f)
                                .setDuration(350).start();
                    } else if (heroFadeColor != 0) {
                        // Blur gagal: latar tetap dinamis dari
                        // warna cover, bukan tema polos.
                        root.setBackgroundColor(heroFadeColor);
                    }
                });
            });
        }
    }

    private ImageView findHeroImage() {
        if (content.getChildCount() == 0) return null;
        View first = content.getChildAt(0);
        if (first instanceof FrameLayout) {
            FrameLayout hero = (FrameLayout) first;
            for (int i = 0; i < hero.getChildCount(); i++) {
                View c = hero.getChildAt(i);
                if (c instanceof ImageView && "hero".equals(c.getTag())) {
                    return (ImageView) c;
                }
            }
        }
        return null;
    }


    // ---- v1.7.2 album/artist seperti BitChord (foto DRIP Denny) ----

    /** Gradasi fade bawah hero meleleh ke latar (v1.7.4). */
    private void updateHeroFade() {
        if (heroFade == null) return;
        Ui.P p = Ui.palette(darkTheme);
        // v1.8.1: overlay bitmap backdrop + overlay tema
        // persis di belakang hero (mask BitChord), bukan
        // warna rata 62% yang menyisakan garis tepi video.
        if (heroBackdrop != null && !heroBackdrop.isRecycled()) {
            heroFade.setBackground(Ui.backdropMelt(heroBackdrop,
                    heroFadeEdge,
                    getResources().getDisplayMetrics().widthPixels,
                    getResources().getDisplayMetrics().heightPixels,
                    new int[]{withAlpha(p.bg, darkTheme ? 0x59 : 0x1F),
                            withAlpha(p.bg, darkTheme ? 0xA6 : 0x66),
                            withAlpha(p.bg, darkTheme ? 0xE6 : 0xA6)},
                    heroAlbum ? 0.92f : 0.58f));
            return;
        }
        int base = dynamicAccent != 0 && heroFadeColor != 0
                ? heroFadeColor : p.bg;
        heroFade.setBackground(Ui.meltFade(base, heroFadeEdge,
                heroAlbum ? 0.92f : 0.58f));
    }

    private void loadHeroMotion(String album, String artist,
                                String firstTrack, String meta) {
        stopHeroMotion();
        final String key = album + "|" + artist + "|" + firstTrack
                + "|" + meta;
        heroMotionFor = key;
        AppleArt.motionFile(this, album, artist, firstTrack, meta,
                path -> {
            if (destroyed || path.isEmpty()
                    || !key.equals(heroMotionFor)
                    || heroMotion == null) return;
            try {
                heroMotionPlayer = new MediaPlayer();
                heroMotionPlayer.setVolume(0f, 0f);
                heroMotionPlayer.setLooping(true);
                heroMotionPlayer.setDataSource(path);
                heroMotionPlayer.setOnPreparedListener(mp -> {
                    if (destroyed || !key.equals(heroMotionFor)) return;
                    if (heroMotion != null && heroMotion.isAvailable()) {
                        mp.setSurface(new Surface(
                                heroMotion.getSurfaceTexture()));
                    }
                    mp.start();
                    if (heroMotion != null) {
                        heroMotion.animate().alpha(1f)
                                .setDuration(500).start();
                    }
                    if (heroFade != null && heroAlbum) {
                        heroFade.animate().alpha(1f)
                                .setDuration(500).start();
                    }
                });
                heroMotionPlayer.setOnErrorListener((mp, w, e) -> {
                    AppleArt.invalidateMotion(path);
                    stopHeroMotion();
                    return true;
                });
                if (heroMotion != null) {
                    heroMotion.setSurfaceTextureListener(
                            new TextureView.SurfaceTextureListener() {
                        @Override public void onSurfaceTextureAvailable(
                                SurfaceTexture st, int w, int h) {
                            if (heroMotionPlayer != null) {
                                try {
                                    heroMotionPlayer.setSurface(
                                            new Surface(st));
                                } catch (Throwable ignored) {}
                            }
                        }
                        @Override public void onSurfaceTextureSizeChanged(
                                SurfaceTexture st, int w, int h) {}
                        @Override public boolean
                                onSurfaceTextureDestroyed(
                                        SurfaceTexture st) {
                            return true;
                        }
                        @Override public void onSurfaceTextureUpdated(
                                SurfaceTexture st) {}
                    });
                }
                heroMotionPlayer.prepareAsync();
            } catch (Throwable t) {
                stopHeroMotion();
            }
        });
    }

    private void stopHeroMotion() {
        if (heroMotion != null) {
            heroMotion.animate().cancel();
            heroMotion.setAlpha(0f);
        }
        if (heroFade != null && heroAlbum) {
            heroFade.animate().cancel();
            heroFade.setAlpha(0f);
        }
        if (heroMotionPlayer != null) {
            try { heroMotionPlayer.release(); }
            catch (Throwable ignored) {}
            heroMotionPlayer = null;
        }
    }

    /** Acak simbol saja lingkaran + Putar pill besar + bintang/+. */
    private View playRowBitChord(Ui.P p, boolean isArtist) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(isArtist ? Gravity.CENTER
                : Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 20),
                Ui.dp(this, 20), Ui.dp(this, 20));
        FrameLayout shuffle = circleBtn(p, null, v -> {
            List<Api.Item> list = new ArrayList<>(displayedSongs);
            Collections.shuffle(list, new Random());
            playItems(list, 0);
        });
        shuffle.addView(new ShuffleIcon(this, p.text),
                Ui.centered(Ui.dp(this, 24), Ui.dp(this, 24)));
        row.addView(shuffle, new LinearLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56)));
        if (isArtist) {
            // v1.7.3 (Denny): halaman artis SAJA tombol Putar
            // hanya simbol, lingkaran membesar sendiri dari
            // acak/bintang kanan-kiri (seperti foto DJ Emps).
            FrameLayout play = new FrameLayout(this);
            GradientDrawable playBg = new GradientDrawable();
            playBg.setShape(GradientDrawable.OVAL);
            playBg.setColor(darkTheme ? 0xFFF5F5F7 : 0xFFFFFFFF);
            play.setBackground(playBg);
            Ui.IconView playIcon = new Ui.IconView(this,
                    Ui.IconView.PLAY);
            playIcon.setIconColor(0xFF1D1D1F);
            play.addView(playIcon, Ui.centered(Ui.dp(this, 34),
                    Ui.dp(this, 34)));
            artistPlayBtn = play;
            artistPlayIcon = playIcon;
            applyArtistPlayColor();
            Ui.a11y(play, "Putar", null);
            play.setOnClickListener(v -> playItems(displayedSongs, 0));
            LinearLayout.LayoutParams playLp =
                    new LinearLayout.LayoutParams(
                            Ui.dp(this, 76), Ui.dp(this, 76));
            playLp.leftMargin = Ui.dp(this, 20);
            playLp.rightMargin = Ui.dp(this, 20);
            row.addView(play, playLp);
        } else {
            LinearLayout play = new LinearLayout(this);
            play.setOrientation(LinearLayout.HORIZONTAL);
            play.setGravity(Gravity.CENTER);
            play.setBackground(Ui.rounded(
                    darkTheme ? 0xFFF5F5F7 : 0xFFFFFFFF, Ui.dp(this, 28)));
            Ui.IconView playIcon = new Ui.IconView(this, Ui.IconView.PLAY);
            playIcon.setIconColor(0xFF1D1D1F);
            play.addView(playIcon, new LinearLayout.LayoutParams(
                    Ui.dp(this, 22), Ui.dp(this, 22)));
            TextView playTv = Ui.text(this, "Putar", 17, true, 0xFF1D1D1F);
            playTv.setTag("keepColor");
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ptLp.leftMargin = Ui.dp(this, 8);
            play.addView(playTv, ptLp);
            Ui.a11y(play, "Putar", null);
            play.setOnClickListener(v -> playItems(displayedSongs, 0));
            LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                    0, Ui.dp(this, 56), 1f);
            playLp.leftMargin = Ui.dp(this, 16);
            playLp.rightMargin = Ui.dp(this, 16);
            row.addView(play, playLp);
        }
        final int iconType = isArtist
                ? Ui.IconView.STAR : Ui.IconView.PLUS;
        final FrameLayout save = circleBtn(p, null, null);
        final Ui.IconView saveIcon = new Ui.IconView(this, iconType);
        final boolean[] saveState = {savedPage()};
        if (Auth.isLoggedIn(this) && detail != null) {
            if (isArtist && detail.subscribedKnown) {
                saveState[0] = detail.subscribed;
            } else if (!isArtist && detail.savedKnown) {
                saveState[0] = detail.saved;
            }
        }
        Runnable paintSave = () -> {
            saveIcon.setIconColor(saveState[0] ? Ui.ACCENT : p.text);
            saveIcon.invalidate();
            String what = isArtist ? "artis" : "album";
            Ui.a11y(save, saveState[0]
                    ? "Tersimpan, ketuk untuk menghapus "
                            + what + " dari simpanan"
                    : "Simpan " + what, saveState[0]);
        };
        save.addView(saveIcon,
                Ui.centered(Ui.dp(this, 24), Ui.dp(this, 24)));
        paintSave.run();
        save.setOnClickListener(v -> {
            boolean want = !saveState[0];
            if (Auth.isLoggedIn(this)) {
                save.setAlpha(0.55f);
                Ui.io(() -> {
                    Api.MutationResult r;
                    try {
                        if (isArtist) {
                            r = Api.setArtistSubscribed(item, want);
                        } else if ("playlist".equals(nz(item.kind))
                                || "mix".equals(nz(item.kind))) {
                            String pid = firstNonEmpty(
                                    nz(item.playlistId),
                                    detail == null ? ""
                                            : nz(detail.likePlaylistId),
                                    nz(item.browseId));
                            r = Api.setPlaylistSaved(pid, want);
                        } else {
                            Api.Item album = item;
                            if (detail != null
                                    && !nz(detail.likePlaylistId)
                                            .isEmpty()
                                    && nz(item.playlistId).isEmpty()) {
                                album = new Api.Item();
                                album.kind = item.kind;
                                album.browseId = item.browseId;
                                album.playlistId =
                                        detail.likePlaylistId;
                                album.title = item.title;
                            }
                            r = Api.setAlbumSaved(album, want);
                        }
                    } catch (Throwable t) {
                        r = new Api.MutationResult();
                    }
                    final Api.MutationResult result = r;
                    Ui.main(() -> {
                        save.setAlpha(1f);
                        if (result.ok) {
                            saveState[0] = want;
                            setSavedPageLocal(want);
                            paintSave.run();
                            toast(want
                                    ? (isArtist
                                            ? "Berlangganan artis ini"
                                            : "Disimpan ke akunmu")
                                    : (isArtist
                                            ? "Berhenti berlangganan"
                                            : "Dihapus dari akunmu"));
                        } else {
                            toast(result.authExpired
                                    ? "Sesi berakhir. Masuk lagi lalu coba lagi"
                                    : "Belum bisa menyimpan ke akun. "
                                            + "Coba lagi.");
                        }
                    });
                });
                return;
            }
            boolean now = toggleSavedPage();
            saveState[0] = now;
            paintSave.run();
            toast(now
                    ? "Disimpan di HP ini. Masuk untuk "
                            + "menyimpan ke akun"
                    : "Dihapus dari simpanan HP ini");
        });
        // v1.7.6 (Denny): tombol unduh di halaman ALBUM
        // dihapus; unduh lagu tetap dari popup lagu.
        if (!isArtist && !"album".equals(item.kind)
                && !nz(item.browseId).startsWith("MPRE")) {
            FrameLayout dl = circleBtn(p, null, null);
            Ui.IconView dlIcon = new Ui.IconView(this,
                    Ui.IconView.DOWNLOAD);
            dlIcon.setIconColor(p.text);
            dl.addView(dlIcon, Ui.centered(Ui.dp(this, 24),
                    Ui.dp(this, 24)));
            Ui.a11y(dl, "Unduh lagu di halaman ini", null);
            dl.setOnClickListener(v -> {
                List<InnerTube.Song> songs = new ArrayList<>();
                for (Api.Item it : displayedSongs) {
                    if (it != null && !nz(it.videoId).isEmpty()) {
                        songs.add(it.toSong());
                    }
                }
                if (songs.isEmpty()) {
                    toast("Tidak ada lagu untuk diunduh");
                    return;
                }
                toast("Mengunduh album…");
                Downloads.downloadAll(this, songs,
                        (ok, msg) -> toast(msg));
            });
            LinearLayout.LayoutParams dlLp =
                    new LinearLayout.LayoutParams(
                            Ui.dp(this, 56), Ui.dp(this, 56));
            dlLp.rightMargin = Ui.dp(this, 12);
            row.addView(dl, dlLp);
        }
        row.addView(save, new LinearLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56)));
        return row;
    }

    private FrameLayout circleBtn(Ui.P p, View icon,
                                  View.OnClickListener click) {
        FrameLayout b = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0x1AFFFFFF);
        bg.setStroke(Ui.dp(this, 1), 0x66FFFFFF);
        b.setBackground(bg);
        if (icon != null) b.addView(icon);
        if (click != null) b.setOnClickListener(click);
        return b;
    }

    private String savedPageKey() {
        String key = firstNonEmpty(nz(item.browseId),
                nz(item.playlistId), nz(item.albumId));
        return key.isEmpty() ? nz(item.title) : key;
    }

    private boolean savedPage() {
        try {
            JSONObject o = new JSONObject(NativeData.getRaw(this,
                    "__saved_pages__", "{}"));
            return o.optBoolean(savedPageKey(), false);
        } catch (Throwable t) { return false; }
    }

    private void setSavedPageLocal(boolean now) {
        try {
            JSONObject o = new JSONObject(NativeData.getRaw(this,
                    "__saved_pages__", "{}"));
            o.put(savedPageKey(), now);
            NativeData.setRaw(this, "__saved_pages__", o.toString());
        } catch (Throwable ignored) {}
    }

    private boolean toggleSavedPage() {
        boolean now = !savedPage();
        setSavedPageLocal(now);
        return now;
    }

    /** About + More/Lebih sedikit, teks awal 3 baris. */
    private View aboutView(Ui.P p, String heading, String body) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(Ui.dp(this, 20), Ui.dp(this, 6),
                Ui.dp(this, 20), Ui.dp(this, 18));
        TextView h = Ui.text(this, heading, 20, true, p.text);
        wrap.addView(h);
        final TextView tv = Ui.text(this, body, 15.5f, false,
                dynamicAccent != 0 ? dynamicAccent : p.muted);
        tv.setTag("dynamicAccent");
        tv.setLineSpacing(0, 1.5f);
        tv.setMaxLines(3);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.topMargin = Ui.dp(this, 8);
        wrap.addView(tv, tvLp);
        final TextView more = Ui.text(this, "More", 15, false,
                dynamicAccent != 0 ? dynamicAccent : p.muted);
        more.setTag("dynamicAccent");
        more.setPadding(0, Ui.dp(this, 6), 0, 0);
        final boolean[] open = {false};
        more.setOnClickListener(v -> {
            open[0] = !open[0];
            tv.setMaxLines(open[0] ? Integer.MAX_VALUE : 3);
            more.setText(open[0] ? "Lebih sedikit" : "More");
        });
        wrap.addView(more);
        return wrap;
    }

    /** Kartu rilisan terbaru artis. v1.7.6 (Denny): jangan
     *  album saja, single juga masuk. Dulu item pertama rak
     *  pertama yang cocok (rak Album biasanya sebelum Single,
     *  jadi single lebih baru kalah album lama). Sekarang
     *  semua rak Album/Single/EP dipindai, kandidat dinilai
     *  tahun rilis di subtitle-nya, tahun terbaru menang;
     *  seri tahun single didahulukan. */
    private View latestReleaseView(Ui.P p, List<Api.Section> shelves) {
        Api.Item found = null;
        int bestScore = -1;
        for (Api.Section s : shelves) {
            String t = nz(s.title).toLowerCase(Locale.ROOT);
            boolean shelfSingle = t.contains("single");
            if (!(t.contains("album") || shelfSingle
                    || t.contains("rilis") || t.contains("ep"))) {
                continue;
            }
            int pos = 0;
            for (Api.Item i : s.items) {
                if (pos++ >= 3) break; // rak urut terbaru dulu
                if ("song".equals(nz(i.kind))
                        || "artist".equals(nz(i.kind))
                        || nz(i.browseId).isEmpty()) {
                    continue;
                }
                String sub = nz(i.subtitle).toLowerCase(Locale.ROOT);
                boolean single = shelfSingle
                        || sub.startsWith("single");
                int year = 0;
                java.util.regex.Matcher ym = Pattern
                        .compile("(19|20)\\d{2}").matcher(nz(i.subtitle));
                if (ym.find()) year = Integer.parseInt(ym.group());
                int score = year * 10 + (single ? 2
                        : sub.startsWith("ep") ? 1 : 0) - pos;
                if (score > bestScore) {
                    bestScore = score;
                    found = i;
                }
            }
        }
        if (found == null) return null;
        final Api.Item rel = found;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(Ui.rounded(0x24FFFFFF, Ui.dp(this, 20)));
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 14),
                Ui.dp(this, 14), Ui.dp(this, 14));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.leftMargin = Ui.dp(this, 20);
        cardLp.rightMargin = Ui.dp(this, 20);
        cardLp.bottomMargin = Ui.dp(this, 18);
        card.setLayoutParams(cardLp);
        Ui.RoundImage cover = new Ui.RoundImage(this, 14);
        cover.setBackgroundColor(p.surface2);
        Img.load(cover, rel.thumbnail, 240);
        card.addView(cover, new LinearLayout.LayoutParams(
                Ui.dp(this, 92), Ui.dp(this, 92)));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = Ui.dp(this, 16);
        String year = "";
        java.util.regex.Matcher ym = Pattern.compile("(19|20)\\d{2}")
                .matcher(nz(rel.subtitle));
        if (ym.find()) year = ym.group();
        String subLow = nz(rel.subtitle).toLowerCase(Locale.ROOT);
        String type = subLow.startsWith("single") ? "Single"
                : subLow.startsWith("ep") ? "EP" : "Album";
        // Ukuran seperti foto pembanding Denny: teks kartu
        // lebih kecil (meta/rilisan 14->12,5sp, judul
        // 19->16,5sp) supaya judul panjang tampil lebih
        // utuh, dan buletan kaca + jauh lebih kecil
        // (56->34dp, ikon 24->16dp); kaca circleBtn sama
        // persis, hanya ukurannya. Acak/Putar/bintang di
        // atas kartu tidak diubah.
        meta.addView(Ui.text(this,
                year.isEmpty() ? type : type + " \u2022 " + year,
                12.5f, false, p.muted));
        TextView t = Ui.text(this, rel.title, 16.5f, true, p.text);
        t.setMaxLines(2);
        meta.addView(t);
        meta.addView(Ui.text(this, "Rilisan terbaru", 12.5f, false,
                p.muted));
        card.addView(meta, mlp);
        FrameLayout plus = circleBtn(p, null,
                v -> openItem(rel));
        Ui.IconView plusIcon = new Ui.IconView(this, Ui.IconView.PLUS);
        plusIcon.setIconColor(p.text);
        plus.addView(plusIcon,
                Ui.centered(Ui.dp(this, 16), Ui.dp(this, 16)));
        LinearLayout.LayoutParams plusLp =
                new LinearLayout.LayoutParams(
                        Ui.dp(this, 34), Ui.dp(this, 34));
        plusLp.leftMargin = Ui.dp(this, 8);
        card.addView(plus, plusLp);
        card.setOnClickListener(v -> openItem(rel));
        return card;
    }

    private View playRow(Ui.P p) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 20));

        LinearLayout shuffle = bigButton(p.surface2, Ui.ACCENT,
                new ShuffleIcon(this, Ui.ACCENT), "Acak");
        shuffle.setOnClickListener(v -> {
            List<Api.Item> list = new ArrayList<>(displayedSongs);
            Collections.shuffle(list, new Random());
            playItems(list, 0);
        });
        row.addView(shuffle, new LinearLayout.LayoutParams(0,
                Ui.dp(this, 52), 1f));

        View gap = new View(this);
        row.addView(gap, new LinearLayout.LayoutParams(Ui.dp(this, 12), 1));

        Ui.IconView playIcon = new Ui.IconView(this, Ui.IconView.PLAY);
        playIcon.setIconColor(p.bg);
        LinearLayout play = bigButton(p.text, p.bg, playIcon, "Putar");
        play.setOnClickListener(v -> playItems(displayedSongs, 0));
        row.addView(play, new LinearLayout.LayoutParams(0,
                Ui.dp(this, 52), 1f));
        return row;
    }

    private LinearLayout bigButton(int bgColor, int fgColor, View icon,
                                   String label) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        // Oval penuh seperti mock terakhir Denny (sudut
        // 13dp lama -> pill); ukuran/warna/ikon/perilaku
        // sama, grup ikon+label tetap di tengah (Gravity
        // CENTER pada baris tombol).
        b.setBackground(Ui.rounded(bgColor, Ui.dp(this, 999)));
        b.addView(icon, new LinearLayout.LayoutParams(
                Ui.dp(this, 20), Ui.dp(this, 20)));
        TextView tv = Ui.text(this, label, 17, true, fgColor);
        // v1.6.8: label tombol besar (Putar/Acak) warnanya
        // tetap kontras tombolnya, jangan di-recolor dinamis
        // (akar tulisan Putar hilang/hitam di tombol hitam).
        tv.setTag("keepColor");
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.leftMargin = Ui.dp(this, 8);
        b.addView(tv, tvLp);
        return b;
    }

    /** Ikon acak seperti ICO.shuffle di JS. */
    private static class ShuffleIcon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        ShuffleIcon(Context ctx, int color) {
            super(ctx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (getWidth() <= 0 || getHeight() <= 0) return;
            float scale = Math.min(getWidth(), getHeight()) / 24f;
            canvas.save();
            canvas.translate((getWidth() - 24 * scale) / 2f,
                    (getHeight() - 24 * scale) / 2f);
            canvas.scale(scale, scale);
            paint.setStrokeWidth(2f);
            Path p = new Path();
            p.moveTo(4, 6); p.lineTo(7.5f, 6);
            p.cubicTo(12.5f, 6, 13.5f, 18, 17.5f, 18);
            p.lineTo(20, 18);
            p.moveTo(4, 18); p.lineTo(7.5f, 18);
            p.cubicTo(9.1f, 18, 10.3f, 16.1f, 11.7f, 13.6f);
            p.moveTo(13.2f, 10.4f);
            p.cubicTo(14.3f, 7.9f, 15.4f, 6, 17, 6);
            p.lineTo(20, 6);
            p.moveTo(17.5f, 3.5f); p.lineTo(20.2f, 6); p.lineTo(17.5f, 8.5f);
            p.moveTo(17.5f, 15.5f); p.lineTo(20.2f, 18);
            p.lineTo(17.5f, 20.5f);
            canvas.drawPath(p, paint);
            canvas.restore();
        }
    }

    /**
     * Kotak cari di playlist: bentuk sama seperti tombol Acak/Putar
     * (tinggi 52, oval penuh, latar surface2), tanpa ikon, tulisan
     * tengah. Klik/fokus: keyboard naik dan halaman bergeser mulus
     * ke atas (kotak + daftar ikut naik, lihat
     * scrollPlaylistSearchUp + padding keyboard di applyInsets).
     */
    private View playlistSearchView(Ui.P p) {
        EditText box = new EditText(this);
        playlistSearchBox = box;
        box.setHint(Lang.t(this, "Cari lagu di playlist ini"));
        box.setSingleLine(true);
        box.setGravity(Gravity.CENTER);
        box.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        box.setTypeface(Ui.font(this, 400));
        box.setTextColor(p.text);
        box.setHintTextColor(p.muted);
        box.setBackground(Ui.rounded(p.surface2, Ui.dp(this, 999)));
        box.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        box.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        box.setTag("keepColor"); // jangan di-recolor dinamis
        if (!playlistQuery.isEmpty()) {
            box.setText(playlistQuery);
            box.setSelection(playlistQuery.length());
        }
        box.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s,
                    int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                playlistQuery = s == null ? "" : s.toString();
                // Debounce: ketikan cepat tidak me-render
                // ratusan baris setiap huruf.
                if (pendingPlaylistSearch != null) {
                    mainHandler.removeCallbacks(
                            pendingPlaylistSearch);
                }
                pendingPlaylistSearch = () -> {
                    songRowLimit = 100;
                    displayedSongs = filteredSongs(sortedSongs());
                    renderSongList();
                };
                mainHandler.postDelayed(pendingPlaylistSearch, 180);
            }
        });
        box.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) scrollPlaylistSearchUp();
        });
        box.setOnEditorActionListener((v, actionId, event) -> {
            try {
                InputMethodManager imm = (InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(
                        v.getWindowToken(), 0);
            } catch (Throwable ignored) {}
            return true;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52));
        lp.leftMargin = Ui.dp(this, 20);
        lp.rightMargin = Ui.dp(this, 20);
        lp.bottomMargin = Ui.dp(this, 14);
        box.setLayoutParams(lp);
        return box;
    }

    /** Geser mulus supaya kotak cari (dan daftar di bawahnya)
     *  naik ke atas keyboard. */
    private void scrollPlaylistSearchUp() {
        if (scroll == null || playlistSearchBox == null) return;
        if (!playlistSearchBox.hasFocus()) return;
        if (searchScrollPosted) return;
        searchScrollPosted = true;
        playlistSearchBox.postDelayed(() -> {
            searchScrollPosted = false;
            if (destroyed || scroll == null
                    || playlistSearchBox == null
                    || !playlistSearchBox.hasFocus()) return;
            int target = Math.max(0, playlistSearchBox.getTop()
                    - insetTopPx - Ui.dp(this, 64));
            scroll.smoothScrollTo(0, target);
        }, 120);
    }

    /** Filter daftar playlist menurut query (judul/artis/album). */
    private List<Api.Item> filteredSongs(List<Api.Item> songs) {
        String q = nz(playlistQuery).trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty() || songs == null) return songs;
        List<Api.Item> out = new ArrayList<>();
        for (Api.Item s : songs) {
            if (s == null) continue;
            if (nz(s.title).toLowerCase(Locale.ROOT).contains(q)
                    || nz(s.artist).toLowerCase(Locale.ROOT).contains(q)
                    || nz(s.album).toLowerCase(Locale.ROOT).contains(q)) {
                out.add(s);
            }
        }
        return out;
    }

    private void renderSongList() {
        if (songListBox == null) return;
        songListBox.removeAllViews();
        if (displayedSongs.isEmpty()
                && !nz(playlistQuery).trim().isEmpty()) {
            Ui.P p = Ui.palette(darkTheme);
            TextView none = Ui.text(this,
                    "Tidak ada lagu yang cocok.", 15, false, p.muted);
            none.setGravity(Gravity.CENTER);
            none.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                    Ui.dp(this, 20), Ui.dp(this, 18));
            songListBox.addView(none);
            return;
        }
        int shown = 0;
        int limit = Math.min(MAX_ROWS, songRowLimit);
        for (Api.Item song : displayedSongs) {
            if (shown >= limit) break;
            shown++;
            // Konteks = daftar yang tampil (hasil sortir), jadi
            // antrean mengikuti urutan ini persis.
            if (albumNumbered) {
                songListBox.addView(numberedRow(song, shown));
            } else {
                songListBox.addView(Ui.songRow(this, song,
                        displayedSongs, true));
            }
        }
        if (displayedSongs.size() > shown) {
            Ui.P p = Ui.palette(darkTheme);
            TextView more = Ui.text(this,
                    "Tampilkan lebih banyak ("
                            + shown + " dari "
                            + displayedSongs.size() + ")",
                    15, true, Ui.ACCENT);
            more.setGravity(Gravity.CENTER);
            more.setMinHeight(Ui.dp(this, 48));
            more.setPadding(Ui.dp(this, 20), Ui.dp(this, 14),
                    Ui.dp(this, 20), Ui.dp(this, 14));
            Ui.a11y(more, "Tampilkan lebih banyak lagu", null);
            more.setOnClickListener(v -> {
                songRowLimit += 100;
                renderSongList();
            });
            songListBox.addView(more);
        }
    }

    /** v1.7.2 foto DRIP: track bernomor, tanpa cover kecil. */
    private View numberedRow(Api.Item song, int number) {
        Ui.P p = Ui.palette(darkTheme);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 9),
                Ui.dp(this, 12), Ui.dp(this, 9));
        TextView num = Ui.text(this, String.valueOf(number), 16,
                false, dynamicAccent != 0 ? dynamicAccent : p.muted);
        num.setTag("dynamicAccent");
        num.setGravity(Gravity.CENTER);
        row.addView(num, new LinearLayout.LayoutParams(
                Ui.dp(this, 34), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = Ui.dp(this, 10);
        meta.addView(Ui.oneLine(Ui.text(this, song.title, 16.5f,
                false, p.text)));
        if (!nz(song.artist).isEmpty()) {
            TextView artistTv = Ui.oneLine(Ui.text(this,
                    song.artist, 14, false,
                    dynamicAccent != 0 ? dynamicAccent : p.muted));
            artistTv.setTag("dynamicAccent");
            meta.addView(artistTv);
        }
        row.addView(meta, mlp);
        FrameLayout dots = new FrameLayout(this);
        Ui.IconView icon = new Ui.IconView(this, Ui.IconView.DOTS);
        icon.setIconColor(p.muted);
        dots.addView(icon, Ui.centered(Ui.dp(this, 20), Ui.dp(this, 20)));
        Ui.a11y(dots, "Menu lagu " + nz(song.title), null);
        Ui.expandTouch(dots);
        dots.setOnClickListener(v -> songMenu(song.toSong()));
        row.addView(dots, new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 44)));
        Ui.a11y(row, number + ". " + nz(song.title)
                + (nz(song.artist).isEmpty() ? ""
                        : ", " + song.artist), null);
        row.setOnClickListener(v -> playItem(song, displayedSongs));
        // Ada titik tiga: popup hanya dari titik tiga (v1.7.0).
        return row;
    }

    // ---- sort --------------------------------------------------------------

    private List<Api.Item> sortedSongs() {
        List<Api.Item> list = new ArrayList<>(originalSongs);
        final Collator collator = Collator.getInstance(new Locale("id"));
        Comparator<Api.Item> byTitle = (a, b) ->
                collator.compare(nz(a.title), nz(b.title));
        switch (sortMode) {
            case "judul-az":
                Collections.sort(list, byTitle);
                break;
            case "judul-za":
                Collections.sort(list, (a, b) -> byTitle.compare(b, a));
                break;
            case "artis":
                Collections.sort(list, (a, b) -> {
                    int c = collator.compare(nz(a.artist), nz(b.artist));
                    return c != 0 ? c : byTitle.compare(a, b);
                });
                break;
            case "durasi-pendek":
                Collections.sort(list, (a, b) ->
                        Integer.compare(a.durationSec, b.durationSec));
                break;
            case "durasi-panjang":
                Collections.sort(list, (a, b) ->
                        Integer.compare(b.durationSec, a.durationSec));
                break;
            default:
                break;
        }
        return list;
    }

    private String sortKey() {
        String id = nz(item.playlistId);
        if (id.isEmpty()) id = nz(item.browseId);
        if (id.isEmpty()) id = nz(item.albumId);
        if (id.isEmpty()) id = nz(item.kind) + ":" + nz(item.title);
        return id;
    }

    private void showSortMenu() {
        Ui.P p = Ui.palette(darkTheme);
        // v1.6.6: popup di luar pemutar tanpa header.
        LinearLayout panel = SongMenu.newPanel(this, p);

        String[][] opts = {
                {"asli", "Urutan asli"},
                {"judul-az", "Judul A–Z"},
                {"judul-za", "Judul Z–A"},
                {"artis", "Artis A–Z"},
                {"durasi-pendek", "Durasi terpendek"},
                {"durasi-panjang", "Durasi terpanjang"},
        };
        for (String[] opt : opts) {
            final String mode = opt[0];
            final String label = opt[1];
            if (panel.getChildCount() > 0)
                panel.addView(SongMenu.divider(this, p));
            panel.addView(SongMenu.menuRow(this, Ui.IconView.SORT, label,
                    mode.equals(sortMode), () -> {
                        sortMode = mode;
                        NativeData.setPlaylistSort(
                                DetailActivity.this, sortKey(), mode);
                        songRowLimit = 100;
                        displayedSongs = filteredSongs(sortedSongs());
                        renderSongList();
                        toast(label);
                    }));
        }
        SongMenu.showSheet(this, panel, false);
    }


    // ---- v1.1.9 dock + mini on detail pages -------------------------

    private void buildBottomBar(Ui.P p) {
        bottomBar = new LinearLayout(this);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        // v1.2.4: mini pill translates down over the collapsed
        // dock; without this it was clipped by bottomBar bounds
        // and vanished on scroll (Denny album video), leaving
        // only the side circles. Same on every detail page.
        bottomBar.setClipChildren(false);
        bottomBar.setClipToPadding(false);
        if (root != null) {
            root.setClipChildren(false);
            root.setClipToPadding(false);
        }
        // Mini bar
        detailMini = new FrameLayout(this);
        detailMini.setBackground(Ui.liquidGlass(this, p, false));
        detailMini.setElevation(Ui.dp(this, 10));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        // v1.3.0 (Denny): expanded cover+title/artist shifted
        // slightly right, sizes unchanged.
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 6),
                Ui.dp(this, 14), Ui.dp(this, 6));
        // v1.2.8 (Denny): mini cover smaller expanded too
        // (42->36dp, radius 8); morphs to a 24dp circle shrunk.
        miniCover = new Ui.RoundImage(this, 8);
        miniCover.setBackgroundColor(p.surface2);
        row.addView(miniCover, new LinearLayout.LayoutParams(
                Ui.dp(this, 36), Ui.dp(this, 36)));
        LinearLayout meta = new LinearLayout(this);
        miniMeta = meta;
        meta.setOrientation(LinearLayout.VERTICAL);
        meta.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 8), 0);
        miniTitle = Ui.oneLine(Ui.text(this, "", 15, true, p.text));
        // Denny: penyanyi mini bar jelas terbaca di atas kaca
        // (bukan muted pudar), ukuran/letak tetap.
        miniArtist = Ui.oneLine(Ui.text(this, "", 13, false,
                p.dark ? 0xFFE5E5EA : 0xFF48484A));
        meta.addView(miniTitle);
        meta.addView(miniArtist);
        row.addView(meta, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        miniPlayIcon = new Ui.IconView(this, Ui.IconView.PLAY);
        miniPlayIcon.setIconColor(p.text);
        FrameLayout playBtn = new FrameLayout(this);
        playBtn.addView(miniPlayIcon, Ui.centered(Ui.dp(this, 27),
                Ui.dp(this, 27)));
        Ui.a11y(playBtn, "Putar atau jeda", null);
        Ui.expandTouch(playBtn);
        playBtn.setOnClickListener(v -> {
            startService(new Intent(this, PlayerService.class)
                    .setAction(PlayerService.ACTION_TOGGLE));
            mainHandler.postDelayed(this::refreshDetailMini, 250);
        });
        row.addView(playBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        Ui.IconView nextIcon = new Ui.IconView(this, Ui.IconView.NEXT2);
        nextIcon.setIconColor(p.text);
        FrameLayout nextBtn = new FrameLayout(this);
        miniNextBtn = nextBtn;
        nextBtn.addView(nextIcon, Ui.centered(Ui.dp(this, 27),
                Ui.dp(this, 27)));
        Ui.a11y(nextBtn, "Lagu berikutnya", null);
        Ui.expandTouch(nextBtn);
        nextBtn.setOnClickListener(v -> {
            startService(new Intent(this, PlayerService.class)
                    .setAction(PlayerService.ACTION_NEXT));
            mainHandler.postDelayed(this::refreshDetailMini, 350);
        });
        row.addView(nextBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 44), Ui.dp(this, 44)));
        detailMini.addView(row, Ui.matchParent());
        detailMini.setOnClickListener(v -> {
            Intent intent = new Intent(this, PlayerActivity.class);
            if (detailMini.getWidth() > 0) {
                int[] loc = new int[2];
                detailMini.getLocationOnScreen(loc);
                // Menyusut: detailMini digeser translationY,
                // getLocationOnScreen tidak menghitungnya.
                int ty = Math.round(detailMini.getTranslationY());
                intent.putExtra("miniLeft", loc[0]);
                intent.putExtra("miniTop", loc[1] + ty);
                intent.putExtra("miniRight",
                        loc[0] + detailMini.getWidth());
                intent.putExtra("miniBottom",
                        loc[1] + ty + detailMini.getHeight());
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
            overridePendingTransition(0, 0);
        });
        detailMini.setVisibility(View.GONE);
        LinearLayout.LayoutParams miniLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 58));
        miniLp.leftMargin = Ui.dp(this, 16);
        miniLp.rightMargin = Ui.dp(this, 16);
        miniLp.bottomMargin = Ui.dp(this, 8);
        bottomBar.addView(detailMini, miniLp);
        // Dock (5 tabs, same labels/icons as shell)
        LinearLayout dock = new LinearLayout(this);
        dock.setOrientation(LinearLayout.HORIZONTAL);
        dock.setGravity(Gravity.CENTER_VERTICAL);
        dock.setPadding(Ui.dp(this, 8), Ui.dp(this, 6),
                Ui.dp(this, 8), Ui.dp(this, 6));
        // v1.3.3: dock background is its own bottom layer so
        // the oval pill above it stays visible (see Main).
        final View[] dockItemsArr = new View[5];
        String[] labels = {"Beranda", "Jelajahi", "Radio",
                "Perpus", "Cari"};
        int[] icons = {Ui.IconView.HOME, Ui.IconView.EXPLORE,
                Ui.IconView.RADIO, Ui.IconView.LIBRARY,
                Ui.IconView.SEARCH};
        for (int i = 0; i < 5; i++) {
            final int tab = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            Ui.IconView icon = new Ui.IconView(this, icons[i]);
            icon.setStrokeUnits(1.8f);
            icon.setIconColor(Ui.tabColor(i)); // warna-warni per tab
            item.addView(icon, new LinearLayout.LayoutParams(
                    Ui.dp(this, 24), Ui.dp(this, 24)));
            TextView label = Ui.oneLine(Ui.text(this, labels[i],
                    labels[i].length() > 9 ? 9.5f : 10.5f, i == originTab,
                    i == originTab ? p.text : (darkTheme ? 0xFFD1D1D6 : 0xFF3A3A3C))); // v1.7.3 hitam
            label.setGravity(Gravity.CENTER);
            item.addView(label);
            dockItemsArr[i] = item;
            Ui.a11y(item, tabLabel(i), i == originTab);
            final int tabIdx = i;
            item.setAccessibilityDelegate(
                    new View.AccessibilityDelegate() {
                @Override
                public boolean performAccessibilityAction(
                        View host, int action,
                        android.os.Bundle args) {
                    if (action == android.view.accessibility
                            .AccessibilityNodeInfo.ACTION_CLICK) {
                        Intent in = new Intent(
                                DetailActivity.this,
                                MainActivity.class);
                        in.putExtra("tab", tabIdx);
                        in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        startActivity(in);
                        finish();
                        return true;
                    }
                    return super.performAccessibilityAction(
                            host, action, args);
                }
            });
            // v1.7.4: tap+seret oval ditangani dockHolder.
            dock.addView(item, new LinearLayout.LayoutParams(0,
                    Ui.dp(this, 52), 1f));
        }
        // v1.2.1 ref Denny: mini pill melayang tepat di atas
        // dock pill, indikator tab aktif pill di slot tab asal,
        // letak sama persis shell utama. Animasi tidak diubah.
        FrameLayout dockHolder = new FrameLayout(this);
        detailDockHolder = dockHolder;
        dockHolder.setElevation(Ui.dp(this, 10));
        FrameLayout dockBgView = new FrameLayout(this);
        dockBgView.setBackground(Ui.liquidGlass(this, p, false));
        // v1.3.6: NO elevation here -- elevated bg draws
        // above pill/icons (Z-order), washing the whole
        // dock white (Denny: bottom bar pudar putih).
        // Shadow lives on dockHolder instead.
        dockHolder.addView(dockBgView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64)));
        View pill = new View(this);
        // v1.7.4 (Denny): oval ala liquid glass juga.
        pill.setBackground(Ui.liquidGlassPill(this, p, false));
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 74), Ui.dp(this, 52));
        pillLp.gravity = Gravity.CENTER_VERTICAL;
        dockHolder.addView(pill, pillLp);
        dockHolder.addView(dock, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64)));
        // v1.7.4 (Denny): oval bisa diseret seperti BitChord,
        // tap biasa tetap jalan, di halaman detail juga.
        Ui.attachPillDrag(this, dockHolder, pill, dockItemsArr, p,
                new Ui.PillDrag() {
            @Override public int currentTab() { return originTab; }
            @Override public void onHover(int tab) {}
            @Override public void onTab(int tab) {
                Intent in = new Intent(DetailActivity.this,
                        MainActivity.class);
                in.putExtra("tab", tab);
                in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(in);
                finish();
            }
        });
        dockHolder.post(() -> {
            int slotW = (dockHolder.getWidth() - Ui.dp(this, 16)) / 5;
            // v1.3.8: oval a bit wider than the slot so the
            // label (Perpustakaan) sits inside it (see Main).
            int pillW = slotW + Ui.dp(this, 4); // v1.4.1 oval dikecilin dikit
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) pill.getLayoutParams();
            lp.width = pillW;
            pill.setLayoutParams(lp);
            pill.setTranslationX(Ui.dp(this, 8)
                    + slotW * originTab
                    + (slotW - pillW) / 2f);
        });
        LinearLayout.LayoutParams dockLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 64));
        dockLp.leftMargin = Ui.dp(this, 16);
        dockLp.rightMargin = Ui.dp(this, 16);
        dockLp.bottomMargin = Ui.dp(this, 10);
        bottomBar.addView(dockHolder, dockLp);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.BOTTOM;
        // v1.2.1: letak persis shell utama (inset bawah sama).
        barLp.bottomMargin = insetBottomPx;
        root.addView(bottomBar, barLp);
        // v1.2.2: same scroll morph as home (Denny: bottom/mini
        // bar di halaman lain juga menyusut pas scroll ke bawah
        // seperti Beranda). Home animation itself unchanged;
        // detail mirrors its exact progress math.
        int[] tabIcons = {Ui.IconView.HOME, Ui.IconView.EXPLORE,
                Ui.IconView.RADIO, Ui.IconView.LIBRARY,
                Ui.IconView.SEARCH};
        compactActiveCircle = buildCompactCircle(p,
                tabIcons[originTab]);
        ((Ui.IconView) compactActiveCircle.getChildAt(0))
                .setIconColor(Ui.tabColor(originTab));
        Ui.a11y(compactActiveCircle,
                "Tab aktif, ketuk untuk membuka bottom bar", null);
        compactActiveCircle.setOnClickListener(v -> setCompact(false));
        FrameLayout.LayoutParams cacLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 58), Ui.dp(this, 58));
        cacLp.gravity = Gravity.BOTTOM | Gravity.START;
        cacLp.leftMargin = Ui.dp(this, 16);
        cacLp.bottomMargin = insetBottomPx + Ui.dp(this, 14);
        compactActiveCircle.setVisibility(View.GONE);
        root.addView(compactActiveCircle, cacLp);
        compactSearchCircle = buildCompactCircle(p,
                Ui.IconView.SEARCH);
        ((Ui.IconView) compactSearchCircle.getChildAt(0))
                .setIconColor(Ui.tabColor(4));
        Ui.a11y(compactSearchCircle, "Cari", null);
        compactSearchCircle.setOnClickListener(v -> {
            Intent in = new Intent(this, MainActivity.class);
            in.putExtra("tab", 4);
            in.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(in);
            finish();
        });
        FrameLayout.LayoutParams cscLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 58), Ui.dp(this, 58));
        cscLp.gravity = Gravity.BOTTOM | Gravity.END;
        cscLp.rightMargin = Ui.dp(this, 16);
        cscLp.bottomMargin = insetBottomPx + Ui.dp(this, 14);
        compactSearchCircle.setVisibility(View.GONE);
        root.addView(compactSearchCircle, cscLp);
        Ui.installFrosted(detailMini, darkTheme, bgBlur, scroll,
                explorePages == null ? null
                        : explorePages.overlayView());
        if (detailDockHolder != null
                && detailDockHolder.getChildCount() > 0) {
            Ui.installFrosted(detailDockHolder.getChildAt(0),
                    darkTheme, bgBlur, scroll,
                    explorePages == null ? null
                            : explorePages.overlayView());
        }
        Ui.installFrosted(compactActiveCircle, darkTheme, bgBlur, scroll);
        Ui.installFrosted(compactSearchCircle, darkTheme, bgBlur, scroll);
        if (scroll != null) {
            scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
                int dy = y - oy;
                if (PlayerService.currentSong() == null) {
                    if (compactProgress != 0f) setCompact(false);
                    return;
                }
                if (y <= Ui.dp(this, 8)) {
                    setCompact(false);
                    return;
                }
                if (compactAnim != null) compactAnim.cancel();
                float next = compactProgress
                        + dy / (float) Ui.dp(this, 140);
                next = Math.max(0f, Math.min(1f, next));
                if (next != compactProgress) {
                    applyCompactProgress(next);
                }
                if (compactSnap != null) {
                    mainHandler.removeCallbacks(compactSnap);
                }
                compactSnap = () -> {
                    if (compactProgress > 0f
                            && compactProgress < 1f) {
                        setCompact(compactProgress >= 0.5f);
                    }
                };
                mainHandler.postDelayed(compactSnap, 160);
            });
        }
    }

    private String tabLabel(int tab) {
        String[] labels = {"Beranda", "Jelajahi", "Radio",
                "Perpustakaan", "Cari"};
        return tab >= 0 && tab < labels.length
                ? labels[tab] : "Tab";
    }

    private FrameLayout buildCompactCircle(Ui.P p, int iconType) {
        FrameLayout circle = new FrameLayout(this);
        circle.setBackground(Ui.liquidGlass(this, p, true));
        circle.setElevation(Ui.dp(this, 10));
        Ui.IconView icon = new Ui.IconView(this, iconType);
        icon.setIconColor(p.text); // v1.7.3 ikon hitam
        icon.setStrokeUnits(1.9f);
        circle.addView(icon, Ui.centered(Ui.dp(this, 25),
                Ui.dp(this, 25)));
        return circle;
    }

    private void setCompact(boolean want) {
        if (want && PlayerService.currentSong() == null) want = false;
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

    private void applyCompactProgress(float f) {
        compactProgress = Math.max(0f, Math.min(1f, f));
        if (detailDockHolder != null) {
            detailDockHolder.setVisibility(compactProgress >= 1f
                    ? View.INVISIBLE : View.VISIBLE);
            detailDockHolder.setTranslationY(
                    Ui.dp(this, 110) * compactProgress);
            detailDockHolder.setAlpha(1f - compactProgress);
        }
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
                Ui.dp(this, 10) + Math.round(Ui.dp(this, 12) * compactProgress),
                0, 0, 0);
        // v1.2.5 (Denny ref): shrunk mini play/pause only.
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
            clp.bottomMargin = insetBottomPx + Ui.dp(this, 14);
            c.setLayoutParams(clp);
        }
        if (detailMini != null) {
            int screenW = getResources().getDisplayMetrics()
                    .widthPixels;
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams)
                            detailMini.getLayoutParams();
            int fullW = screenW - Ui.dp(this, 32);
            int pillW = screenW - Ui.dp(this, 168); // v1.2.9 longer
            lp.width = Math.round(fullW
                    + (pillW - fullW) * compactProgress);
            lp.leftMargin = Math.round(Ui.dp(this, 16)
                    + (Ui.dp(this, 84) - Ui.dp(this, 16))
                    * compactProgress);
            lp.rightMargin = Ui.dp(this, 16);
            lp.height = slimH;
            detailMini.setLayoutParams(lp);
            if (detailMini.getChildCount() > 0) {
// v1.2.8: no row scaleY (circle stays round).
            }
            // Dock (64) + gaps (10+8) collapse: mini drops to
            // inset+14 like home compact pill.
            detailMini.setTranslationY(
                    Ui.dp(this, 68) * compactProgress);
        }
    }

    private void refreshDetailMini() {
        if (detailMini == null || destroyed) return;
        InnerTube.Song song = PlayerService.currentSong();
        // Riwayat + statistik dengar (poll ini tetap jalan di
        // bawah pemutar; dedupe di NativeData.observePlayback).
        try {
            NativeData.observePlayback(this,
                    song == null ? null : song.toJson().toString(),
                    PlayerService.isPlaying(),
                    PlayerService.positionMs());
        } catch (Throwable ignored) {}
        if (song == null) {
            detailMini.setVisibility(View.GONE);
            miniForVid = "";
            return;
        }
        detailMini.setVisibility(View.VISIBLE);
        if (!song.videoId.equals(miniForVid)) {
            miniForVid = song.videoId;
            miniTitle.setText(song.title == null ? "" : song.title);
            miniArtist.setText(song.artist == null ? "" : song.artist);
            Img.load(miniCover, song.thumbnail, 120);
        }
        miniPlayIcon.setType(PlayerService.isPlaying()
                ? Ui.IconView.PAUSE : Ui.IconView.PLAY);
    }

    // ---- v1.1.9 dynamic-background text contrast --------------------
    // Song/title text follows the cover-colour background: sample
    // the cover average, blend with the theme fade overlay, then
    // pick white or near-black text (and a muted variant) with
    // real contrast instead of theme colours that camouflage.
    private void applyDynamicContrast(Bitmap bmp) {
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 24, 24, true);
            long r = 0, g = 0, b = 0;
            int n = 0;
            for (int y = 8; y < 24; y++) {
                for (int x = 0; x < 24; x++) {
                    int c = small.getPixel(x, y);
                    r += Color.red(c); g += Color.green(c);
                    b += Color.blue(c); n++;
                }
            }
            r /= n; g /= n; b /= n;
            // Blend with fade overlay (theme bg, ~55% at song list).
            Ui.P p = Ui.palette(darkTheme);
            float a = 0.55f;
            r = Math.round(r * (1 - a) + Color.red(p.bg) * a);
            g = Math.round(g * (1 - a) + Color.green(p.bg) * a);
            b = Math.round(b * (1 - a) + Color.blue(p.bg) * a);
            double lum = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
            boolean lightBg = lum > 0.52;
            dynamicText = lightBg ? 0xFF1D1D1F : 0xFFF5F5F7;
            dynamicMuted = lightBg ? 0xFF5A5A5E : 0xFFC7C7CC;
            // v1.7.3 (Denny): warna aksen dinamis mengikuti latar
            // cover (DRIP: ungu seperti foto BitChord), bukan
            // merah ACCENT. Hue dari rata-rata cover, lightness
            // disesuaikan kontras latar terang/gelap.
            float[] hsv = new float[3];
            Color.colorToHSV(Color.rgb((int) r, (int) g, (int) b), hsv);
            if (hsv[1] < 0.08f) {
                dynamicAccent = dynamicMuted;
            } else {
                hsv[1] = Math.max(0.45f, Math.min(0.85f, hsv[1] * 1.6f));
                hsv[2] = lightBg ? 0.42f : 0.88f;
                dynamicAccent = Color.HSVToColor(hsv);
            }
            // Warna latar di tepi bawah hero: rata-rata cover
            // dibaur overlay tema lebih tipis dari daftar lagu.
            // r/g/b di atas sudah dibaur 55%; pakai itu sebagai
            // pendekatan latar bawah hero (blur + fade tema).
            heroFadeColor = Color.rgb((int) r, (int) g, (int) b);
            updateHeroFade();
            recolorContent(content);
        } catch (Throwable ignored) {}
    }

    private void recolorContent(View v) {
        if (v == null || dynamicText == 0) return;
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            // Keep accent (Acak) and hero artist name (white+shadow).
            int cur = t.getCurrentTextColor();
            if ("dynamicAccent".equals(t.getTag())) {
                if (dynamicAccent != 0) t.setTextColor(dynamicAccent);
            } else if (cur != Ui.ACCENT && !"keepWhite".equals(t.getTag()) && !"artistName".equals(t.getTag())
                    && !"keepColor".equals(t.getTag())) {
                boolean muted = (cur & 0xFFFFFF) == 0x98989F
                        || (cur & 0xFFFFFF) == 0x86868B;
                t.setTextColor(muted ? dynamicMuted : dynamicText);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                recolorContent(g.getChildAt(i));
            }
        }
    }

    // ---- data helpers ------------------------------------------------------

    private String kindOf(Api.Detail d) {
        String k = d == null ? "" : nz(d.kind);
        if (k.isEmpty()) k = nz(item.kind);
        // v1.7.1 (Denny): UC browseId = artist on every path
        // (subscribe included), never a playlist page.
        if (nz(item.browseId).startsWith("UC")) k = "artist";
        return k;
    }

    private List<Api.Section> cleanShelves(List<Api.Section> in) {
        List<Api.Section> out = new ArrayList<>();
        if (in == null) return out;
        for (Api.Section s : in) {
            if (s == null || s.items == null || s.items.isEmpty()) continue;
            List<Api.Item> items = new ArrayList<>();
            for (Api.Item i : s.items) if (i != null) items.add(i);
            if (items.isEmpty()) continue;
            Api.Section copy = new Api.Section(nz(s.title), nz(s.subtitle),
                    items);
            copy.moreBrowseId = nz(s.moreBrowseId);
            copy.moreParams = nz(s.moreParams);
            copy.videoShelf = s.videoShelf;
            out.add(copy);
        }
        return out;
    }

    private List<Api.Item> validSongs(List<Api.Item> in) {
        List<Api.Item> out = new ArrayList<>();
        if (in == null) return out;
        for (Api.Item i : in) {
            if (i != null && !nz(i.videoId).isEmpty()) out.add(i);
        }
        return out;
    }

    private boolean isPureSongShelf(Api.Section s) {
        if (s.items.isEmpty()) return false;
        for (Api.Item i : s.items) {
            if (!"song".equals(nz(i.kind)) || nz(i.videoId).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private boolean isDuplicateOfMain(Api.Section s, Set<String> mainIds) {
        if (!isPureSongShelf(s)) return false;
        int hit = 0;
        for (Api.Item i : s.items) if (mainIds.contains(i.videoId)) hit++;
        return hit * 5 >= s.items.size() * 3; // >= 60% sama
    }

    private void playItems(List<Api.Item> items, int index) {
        List<InnerTube.Song> songs = new ArrayList<>();
        if (items != null) {
            for (Api.Item i : items) {
                if (i != null && !nz(i.videoId).isEmpty()) {
                    songs.add(i.toSong());
                }
            }
        }
        playSongs(songs, index);
    }

    // ---- Host --------------------------------------------------------------

    @Override public Context ctx() { return this; }

    @Override public boolean dark() { return darkTheme; }

    @Override public int insetTop() { return insetTopPx; }

    @Override public int insetBottom() { return insetBottomPx; }

    @Override
    public void playSongs(List<InnerTube.Song> songs, int index) {
        try {
            JSONArray q = new JSONArray();
            int validBefore = 0;
            int pos = 0;
            if (songs != null) {
                for (InnerTube.Song s : songs) {
                    if (s != null && !nz(s.videoId).isEmpty()) {
                        q.put(s.toJson());
                        if (pos < index) validBefore++;
                    }
                    pos++;
                }
            }
            if (q.length() == 0) {
                toast("Tidak ada lagu yang bisa diputar");
                return;
            }
            int idx = Math.max(0, Math.min(validBefore, q.length() - 1));
            Intent i = new Intent(this, PlayerService.class)
                    .setAction(PlayerService.ACTION_PLAY_QUEUE)
                    .putExtra("queue", q.toString())
                    .putExtra("index", idx);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable t) {
            toast("Gagal memutar lagu");
        }
    }

    @Override
    public void playItem(Api.Item target, List<Api.Item> context) {
        if (target == null) return;
        if (!nz(target.videoId).isEmpty()
                && ("song".equals(nz(target.kind))
                    || nz(target.kind).isEmpty() || context != null)) {
            List<Api.Item> list = context == null || context.isEmpty()
                    ? Collections.singletonList(target) : context;
            int index = -1;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) == target) { index = i; break; }
            }
            if (index < 0) {
                for (int i = 0; i < list.size(); i++) {
                    Api.Item c = list.get(i);
                    if (c != null && nz(target.videoId).equals(nz(c.videoId))) {
                        index = i;
                        break;
                    }
                }
            }
            if (index < 0) {
                playItems(Collections.singletonList(target), 0);
            } else {
                playItems(list, index);
            }
            return;
        }
        // Album/playlist/mix/tile: ambil lagunya lalu putar.
        toast("Memuat " + nz(target.title) + "…");
        Ui.io(() -> {
            List<Api.Item> songs = null;
            try { songs = Api.browseSongs(target); } catch (Throwable ignored) {}
            final List<Api.Item> result = songs;
            Ui.main(() -> {
                if (destroyed) return;
                if (result == null || result.isEmpty()) {
                    toast("Tidak ada lagu yang bisa diputar");
                } else {
                    playItems(result, 0);
                }
            });
        });
    }

    @Override
    public void openItem(Api.Item target) {
        if (target == null) return;
        if ("song".equals(nz(target.kind))
                || (!nz(target.videoId).isEmpty()
                    && nz(target.browseId).isEmpty()
                    && nz(target.playlistId).isEmpty())) {
            playItem(target, null);
            return;
        }
        try {
            Intent i = new Intent(this, DetailActivity.class);
            i.putExtra("tab", originTab);
            i.putExtra("kind", nz(target.kind));
            i.putExtra("browseId", nz(target.browseId));
            i.putExtra("playlistId", nz(target.playlistId));
            i.putExtra("videoId", nz(target.videoId));
            i.putExtra("title", nz(target.title));
            i.putExtra("subtitle", nz(target.subtitle));
            i.putExtra("thumbnail", nz(target.thumbnail));
            i.putExtra("artist", nz(target.artist));
            i.putExtra("artistId", nz(target.artistId));
            i.putExtra("album", nz(target.album));
            i.putExtra("albumId", nz(target.albumId));
            startActivity(i);
            overridePendingTransition(0, 0);
        } catch (Throwable t) {
            toast("Halaman tidak bisa dibuka");
        }
    }

    @Override
    public void songMenu(InnerTube.Song song) {
        SongMenu.show(this, song, false);
    }

    @Override
    public void songMenuLong(InnerTube.Song song) {
        SongMenu.show(this, song, true);
    }

    @Override
    public void toast(final String msg) {
        if (msg == null || msg.isEmpty()) return;
        runOnUiThread(() -> {
            try {
                Toast.makeText(this, Lang.t(this, msg), Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {}
        });
    }

    @Override public String accountName() { return accountField("name"); }

    @Override
    public String accountKey() {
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
    public String playlistContextId() {
        String kind = item == null ? "" : nz(item.kind);
        if (("playlist".equals(kind) || "mix".equals(kind))
                && Auth.isLoggedIn(this)) {
            return nz(item.playlistId);
        }
        return "";
    }

    @Override
    public String setVideoIdFor(InnerTube.Song song) {
        if (song == null) return "";
        for (Api.Item it : originalSongs) {
            if (it != null
                    && nz(it.videoId).equals(nz(song.videoId))
                    && nz(it.title).equals(nz(song.title))
                    && !nz(it.setVideoId).isEmpty()) {
                return it.setVideoId;
            }
        }
        return "";
    }

    @Override
    public String playlistContextTitle() {
        return playlistContextId().isEmpty() ? ""
                : firstNonEmpty(
                        detail == null ? "" : detail.title,
                        item == null ? "" : item.title);
    }

    @Override public String accountPhoto() { return accountField("photo"); }

    private String accountField(String key) {
        if (!Auth.isLoggedIn(this)) return "";
        try {
            String raw = NativeData.accountJson(this);
            if (raw == null || raw.isEmpty() || "null".equals(raw)) return "";
            JSONObject o = new JSONObject(raw);
            return o.optString(key, "");
        } catch (Throwable t) {
            return "";
        }
    }

    @Override
    public void avatarClicked() {
        // v1.5.7 (Denny): klik avatar di mana pun langsung
        // masuk menu Pengaturan.
        try {
            startActivity(new android.content.Intent(
                    this, SettingsActivity.class));
            overridePendingTransition(0, 0);
        } catch (Throwable t) {
            toast("Pengaturan gagal dibuka");
        }
    }

    @Override public void registerScroll(View scrollView) {
        // Detail tanpa dock: tidak ada yang perlu diatur.
    }

    // ---- misc --------------------------------------------------------------

    private static String nz(String s) { return s == null ? "" : s; }

    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.isEmpty()) return v;
        return "";
    }

    private static int withAlpha(int color, int alpha) {
        return (alpha << 24) | (color & 0x00FFFFFF);
    }
}
