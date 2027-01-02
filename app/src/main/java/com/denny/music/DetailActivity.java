package com.denny.music;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.LinearGradient;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.TransitionDrawable;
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
import android.view.MotionEvent;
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
            "rilis untuk (anda|kamu)|rilis untukmu|new releases for you"
                    + "|lanzamientos para ti|lançamentos para você"
                    + "|neue releases für dich|nouvelles sorties pour vous"
                    + "|nuove uscite per te|senin için yeni çıkanlar"
                    + "|nieuwe releases voor jou",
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
    private Surface heroMotionSurface;
    private SurfaceTexture heroMotionSurfaceTexture;
    // True hanya bila onSurfaceTextureDestroyed mengembalikan
    // false: SurfaceTexture jadi milik kita dan wajib kita
    // release sendiri saat benar-benar berhenti/diganti.
    private boolean heroSurfaceTextureOwned = false;
    private boolean heroMotionStopping = false;
    private int heroMotionErrorRetries = 0;
    private Runnable heroMotionRecovery;
    // Subtree hero album yang dipertahankan antar render
    // progresif: TextureView tidak pernah lepas dari window
    // hanya karena daftar lagu ditukar/dilengkapi.
    private FrameLayout heroContainer;
    private long seenCacheGen = AppleArt.cacheGeneration();
    private String heroMotionFor = "";
    private String heroMotionPath = "";
    private String[] heroMotionArgs;
    private boolean albumNumbered;
    // Identitas halaman satu sumber (album/EP/Single/
    // playlist/podcast/artis) untuk layout+unduh+konteks.
    private boolean pageIsAlbum, pageIsArtist, pageIsPlaylist;
    private boolean pageIsPodcast;
    private int playGen;
    private boolean saveBusy;
    private boolean downloadBusy;
    private String currentVideoId = "";
    private boolean currentPlaying;
    private boolean searchWasFocused;
    private int invalidTrackCount;

    private FrameLayout root;
    // Animasi masuk/kembali halaman (Beta v1.29.32):
    // konten halaman (pageWrap) meluncur dari kanan
    // seperti subhalaman Pengaturan, dock+mini di root
    // tetap diam; pageDim meredupkan halaman lama di
    // belakang jendela translusen ini.
    private FrameLayout pageWrap;
    private View pageDim;
    private View pageBlocker;
    // Gambar halaman lama (Beta v1.29.37): bergeser 25%
    // + meredup di belakang halaman ini persis mock
    // Pengaturan, dipakai lagi terbalik saat kembali.
    private ImageView pageUnderImg;
    private FrameLayout pageUnderHolder;
    private boolean pageEnterPending = false;
    private boolean pageClosing = false;
    private int pageBgColor = 0;
    private ImageView bgBlur;
    private ImageView bgBlurNext;
    private View bgFade;
    // Poin 5 v1.27.5 (mock disetujui Denny): latar cover
    // album/playlist/podcast lebih menyatu. Artis tidak
    // ikut berubah.
    private boolean coverBlendPage = false;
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
    // Signature siap pakai render ulang progresif: bitmap
    // yang sama dipasang sinkron di heroView, nama biasa
    // tidak berkedip dulu lalu berganti signature.
    private android.graphics.Bitmap signatureBitmap;
    private String signatureBitmapFor = "";
    private String signatureUrl = "";
    // Cache hero/barcode satu halaman: render progresif
    // tidak memproses ulang fade/blur, tidak me-restart
    // cover bergerak, tidak memanggil ulang barcode.
    private String heroBitmapKey = "";
    // v1.29.10: cache bitmap hero terproses lintas
    // Activity (raw+faded+blur, maks 6): halaman artis
    // yang dibuka lagi memasang gambar + latar sinkron
    // sebelum frame pertama, tidak putih kosong dulu
    // lalu foto/video/latar datang bertahap (kedip
    // Raim Laode/Ziva). Kunci sama dengan heroBitmapKey.
    private static final java.util.LinkedHashMap<String,
            Bitmap[]> HERO_PROCESSED =
            new java.util.LinkedHashMap<String, Bitmap[]>(
                    8, 0.75f, true) {
                @Override protected boolean
                        removeEldestEntry(java.util.Map.Entry<
                                String, Bitmap[]> e) {
                    return size() > 6;
                }
            };
    private static Bitmap[] heroProcessedGet(String key) {
        synchronized (HERO_PROCESSED) {
            Bitmap[] v = HERO_PROCESSED.get(key);
            if (v == null) return null;
            for (Bitmap b : v) {
                if (b == null || b.isRecycled()) {
                    HERO_PROCESSED.remove(key);
                    return null;
                }
            }
            return v;
        }
    }
    private static void heroProcessedPut(String key,
            Bitmap raw, Bitmap faded, Bitmap blurred) {
        if (raw == null || faded == null || blurred == null
                || raw.isRecycled() || faded.isRecycled()
                || blurred.isRecycled()) return;
        synchronized (HERO_PROCESSED) {
            HERO_PROCESSED.put(key,
                    new Bitmap[]{raw, faded, blurred});
        }
    }
    // Beta v1.29.23: hero artis terbaru dikunci per
    // identitas artis, bukan URL cover. Membuka dari
    // Cari membawa thumbnail kecil/URL lama, sedangkan
    // foto terpilih Apple URL-nya beda; cache per URL
    // lama miss sehingga frame pertama foto lama buram
    // dan latar putih menunggu proses async. Entri:
    // {Bitmap[]{raw,faded,blurred}, sourceUrl, apple?}.
    private static final java.util.LinkedHashMap<String,
            Object[]> ARTIST_HERO_LATEST =
            new java.util.LinkedHashMap<String, Object[]>(
                    16, 0.75f, true) {
                @Override protected boolean
                        removeEldestEntry(java.util.Map.Entry<
                                String, Object[]> e) {
                    return size() > 8;
                }
            };
    // Beta v1.29.31: generasi hapus cache yang sudah
    // diterapkan ke cache hero statis di atas. Hapus
    // cache dari Pengaturan tidak punya receiver di
    // halaman ini (broadcast CLEAR_MEMORY_CACHES tidak
    // didengar DetailActivity), dan instance baru yang
    // dibuka sesudah hapus cache lahir dengan
    // seenCacheGen = generasi kini sehingga onResume
    // tidak melihat perubahan apa pun. Tanpa penanda
    // statis ini bitmap hero terbaru sebelum hapus
    // tetap hidup di memori dan dipakai lagi seolah
    // cache tidak pernah dihapus. Rekonsiliasi jalan
    // di render/beginArtistHeroSequence/onResume:
    // semua entri statis dibuang, kecuali satu seed
    // foto LAMA artis yang sedang dibuka -- seed itu
    // justru tahap pertama urutan v1.29.24 (foto lama
    // HD + latar blur berwarna sinkron, tidak putih),
    // sedangkan foto terbaru dan video tetap diminta
    // ulang dari jaringan sesudahnya.
    private static long heroStaticsCacheGen =
            AppleArt.cacheGeneration();

    private static void reconcileHeroStatics(
            String... keepOldCovers) {
        long gen = AppleArt.cacheGeneration();
        synchronized (HERO_PROCESSED) {
            if (heroStaticsCacheGen == gen) return;
            heroStaticsCacheGen = gen;
            // URL foto lama bisa beda antar render
            // (thumbnail item -> cover header halaman);
            // semua varian seed foto lama artis ini
            // dipertahankan, entri foto terbaru/album
            // sebelum hapus cache dibuang.
            java.util.Map<String, Bitmap[]> keep =
                    new java.util.HashMap<>();
            if (keepOldCovers != null) {
                for (String cover : keepOldCovers) {
                    if (cover == null || cover.isEmpty()) {
                        continue;
                    }
                    String key = cover + "|false|false";
                    Bitmap[] v = HERO_PROCESSED.get(key);
                    if (v == null) continue;
                    boolean valid = true;
                    for (Bitmap b : v) {
                        if (b == null || b.isRecycled()) {
                            valid = false;
                            break;
                        }
                    }
                    if (valid) keep.put(key, v);
                }
            }
            HERO_PROCESSED.clear();
            HERO_PROCESSED.putAll(keep);
        }
        synchronized (ARTIST_HERO_LATEST) {
            ARTIST_HERO_LATEST.clear();
        }
    }

    private String artistHeroSeedSource = "";
    private boolean artistHeroSeedApple = false;
    // Beta v1.29.24 (Denny): urutan hero artis semua
    // halaman artis -- foto lama HD dulu (latar blur
    // gaya yang sama, tidak diubah), lalu foto
    // terbaru, lalu video cover langsung berubah dan
    // latar mengikuti video. Foto terbaru/video yang
    // tiba lebih dulu ditahan sebentar sampai tahap
    // sebelumnya tampil; batas tunggu mencegah macet
    // bila unduhan/lookup tahap sebelumnya gagal.
    private String artistStageTitle = "";
    private String artistOldCover = "";
    private boolean artistOldShown = false;
    private boolean artistNewestShown = false;
    private boolean artistNewestFinal = false;
    private String pendingArtistPhotoUrl = "";
    private String pendingArtistMotionPath = "";
    private String pendingArtistMotionKey = "";
    private final Runnable pendingArtistPhotoTimeout =
            () -> flushPendingArtistPhoto(true);
    private final Runnable pendingArtistMotionTimeout =
            () -> flushPendingArtistMotion(true);
    private boolean heroIsArtist = false;
    private String heroTitle = "";
    private android.graphics.Bitmap heroRawBitmap;
    private android.graphics.Bitmap heroFadedBitmap;
    private String barcodeCacheKey = "";
    private AppleArt.ReleaseInfo barcodeCacheInfo;
    private int detailExplicitState = -1;
    private String detailCoverUrl = "";
    private String barcodeRequestedKey = "";
    // Beta v1.29.22: barcode hanya diminta saat
    // halaman terlihat, supaya render progresif
    // halaman lama di latar tidak menimpa
    // diagnostik album yang sedang dibuka.
    private String[] barcodePendingArgs;
    private LinearLayout barcodeFooter;
    private String barcodeFooterKey = "";
    private String logoRequestedKey = "";
    private String heroMotionRequestedKey = "";
    private String heroMotionAttemptedSignature = "";
    private boolean heroMotionRetryPending = false;
    private final java.util.Set<String>
            heroMotionTriedSignatures =
            new java.util.HashSet<>();
    private int heroBitmapRetry = 0;
    private String heroBitmapRetryKey = "";
    private boolean snapshotShown = false;
    private boolean renderLoading = false;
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
    private Ui.Spinner miniSpinner;
    private FrameLayout miniNextBtn;
    private Ui.RoundImage miniCover;
    private String miniForVid = "";
    private int originTab = 0;
    private int dynamicText = 0, dynamicMuted = 0, dynamicAccent = 0;
    private View heroFade;
    // v1.29.1: overlay melt batas bawah video artis.
    private View artistMotionFade;
    private int heroFadeColor = 0;
    private android.graphics.Bitmap heroBackdrop; // v1.8.1
    // v1.29.4: latar mengikuti foto/video terbaru.
    private android.graphics.Bitmap heroBackdropPhoto;
    private android.graphics.Bitmap heroBackdropPrev;
    private long heroBackdropBlendAt = 0;
    private boolean artistVideoBackdropActive = false;
    private int artistBackdropAvg = 0;
    private boolean artistBackdropSampling = false;
    private String artistPhotoRequestedFor = "";
    // v1.29.7: permintaan foto awal (sebelum lagu halaman
    // tampil) tidak boleh mengunci dedupe; dicoba lagi
    // begitu judul bukti tiba.
    private boolean artistPhotoHadProof = false;
    // v1.29.8: status foto diam yang jelas. 0=belum,
    // 1=sedang diminta, 2=selesai (termasuk hasil
    // kosong). Token permintaan sendiri, bukan
    // loadGen halaman: refresh snapshot menaikkan
    // loadGen dan dulu membuang callback foto yang
    // sebenarnya masih untuk artis yang sama.
    private int artistPhotoState = 0;
    private int artistPhotoSeq = 0;
    // Beta v1.29.31: video artis sama seperti foto --
    // permintaan awal sebelum lagu/bukti tampil (sesudah
    // hapus cache snapshot halaman ikut hilang, jadi
    // render pertama memang tanpa lagu) tidak boleh
    // mengunci dedupe. Dulu render final ter-dedupe
    // oleh permintaan tanpa bukti itu, lalu callback
    // kosongnya membersihkan kunci tanpa ada yang
    // meminta ulang: video tidak pernah dicari lagi.
    // Token sendiri juga membuang callback basi
    // permintaan sebelumnya/sebelum hapus cache.
    private boolean artistMotionHadProof = false;
    private int artistMotionSeq = 0;
    private String artistBgDiagSource = "";
    private String artistPhotoUrl = "";
    private int photoDominantColor = 0;
    private final Runnable artistBackdropSample = new Runnable() {
        @Override public void run() {
            artistBackdropSampling = false;
            sampleArtistVideoBackdrop();
        }
    };
    private float heroFadeEdge = 0.7f;
    private boolean heroAlbum = false;
    private boolean heroLongMelt = false;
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
    private FrameLayout playlistSaveBtn, playlistDownloadBtn;
    private float playlistSearchExpand = 0f;
    private ValueAnimator playlistSearchAnim;
    private int keyboardInsetPx = 0;
    private boolean searchScrollPosted = false;

    // ---- lifecycle ---------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Ui.noWindowTransition(this);
        Ui.refreshAccent(this);
        try {
            darkTheme = NativeData.isDark(this);
            builtLang = Lang.code(this);
        } catch (Throwable ignored) {}
        item = itemFromIntent(getIntent());
        // Beta v1.29.30: album/EP/Single diketuk -> token
        // katalog barcode dipanaskan bersamaan halaman
        // dimuat, bukan menunggu render selesai.
        if ("album".equals(item.kind)
                || nz(item.browseId).startsWith("MPRE")
                || nz(item.albumId).startsWith("MPRE")) {
            AppleArt.prefetchToken(this);
            // Beta v1.29.34: lookup cover+barcode
            // mulai saat kartu diketuk, bersamaan
            // halaman dimuat.
            if (!AudioFx.isOfflineMode(this)) {
                AppleArt.prefetchRelease(this,
                        nz(item.title), nz(item.artist),
                        nz(item.subtitle),
                        item.explicit ? 1 : -1,
                        nz(item.thumbnail),
                        firstMpre(nz(item.albumId),
                                nz(item.browseId)));
            }
        }
        // v1.6.8 (Denny): sort by diingat per playlist, keluar
        // masuk halaman tidak balik ke urutan asli lagi.
        String savedSort = NativeData.playlistSort(this, sortKey());
        if (!savedSort.isEmpty()) sortMode = savedSort;
        originTab = getIntent() == null ? 0
                : Math.max(0, Math.min(4,
                        getIntent().getIntExtra("tab", 0)));
        insetTopPx = statusBarHeight();
        // Masuk halaman baru beranimasi; recreate/restore
        // (tema/bahasa/proses mati) tidak.
        pageEnterPending = savedInstanceState == null
                && Ui.pageAnimEnabled(this);
        setupWindow();
        buildShell();
        if (AudioFx.isOfflineMode(this)) {
            // Mode offline: detail jaringan tidak dimuat.
            showOfflineBlocked();
        } else {
            Api.Detail snap = Api.peekDetailSnapshot(item);
            if (snap != null) {
                detail = snap;
                snapshotShown = true;
                render(snap, false);
            } else {
                render(null, true);
            }
            load();
        }
        if (pageEnterPending && pageWrap != null) {
            // Konten sudah di luar kanan sejak buildShell.
            // Gambar halaman lama diambil dulu (tangkapan
            // PixelCopy activity sebelumnya), dipasang di
            // belakang redup sebatas area di atas
            // dock/minibar yang tetap diam, lalu luncuran
            // mulai: halaman lama bergeser 25% + meredup,
            // halaman ini masuk dari kanan -- persis mock
            // Pengaturan. Urutan hero artis tidak diubah.
            // Beta v1.29.38 jahitan awal: luncuran mulai
            // SEKARANG, tidak menunggu tangkapan PixelCopy
            // halaman lama (menunggu membuat Perpustakaan
            // diam terang lalu album tiba-tiba hampir
            // penuh). Wadah halaman lama ikut bergeser
            // sejak frame pertama; gambar yang tiba
            // belakangan masuk ke wadah yang sama sehingga
            // selalu sefraksi dengan luncuran, persis mock
            // Pengaturan/album. Dock/minibar tetap diam:
            // wadah + redup hanya sebatas area di atasnya.
            int rootH = root.getHeight() > 0
                    ? root.getHeight()
                    : getResources().getDisplayMetrics()
                            .heightPixels;
            // Beta v1.29.39 (Denny: bottom/minibar harus
            // yang sama, bukan bottom/minibar baru):
            // cropTop lama membaca bottomBar.getTop()
            // sebelum layout (0), jadi gambar halaman lama
            // utuh termasuk bottom/minibar lamanya ikut
            // bergeser di belakang bottom/minibar halaman
            // ini -- dobel dan kelihatan meluncur. Sekarang
            // area bottom/minibar dikeluarkan dari luncuran
            // seluruhnya: gambar lama + redup dipotong di
            // atas area itu, halaman ini dipotong di atas
            // area itu, dan bottom/minibar halaman ini
            // disembunyikan selama luncuran sehingga yang
            // terlihat benar-benar bottom/minibar yang sama
            // dari halaman sebelumnya, diam di tempatnya.
            // Sesudah mendarat bottom halaman ini tampil di
            // posisi yang persis sama. Animasi halamannya
            // sendiri tidak diubah.
            int cropTop = dockZoneTop(rootH);
            clipPageAboveDock(cropTop);
            setDockShownForPageAnim(false);
            FrameLayout underHolder = Ui.pageUnderHolder(this);
            pageUnderHolder = underHolder;
            FrameLayout.LayoutParams ulp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            cropTop);
            ulp.gravity = Gravity.TOP;
            root.addView(underHolder, 0, ulp);
            if (pageDim != null) {
                FrameLayout.LayoutParams dlp =
                        new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams
                                        .MATCH_PARENT,
                                cropTop);
                dlp.gravity = Gravity.TOP;
                pageDim.setLayoutParams(dlp);
            }
            Ui.takePageUnder(bmp -> {
                if (bmp == null) return;
                if (isFinishing()) {
                    bmp.recycle();
                    return;
                }
                pageUnderImg = Ui.pageUnderImage(this,
                        bmp, cropTop, rootH);
                underHolder.addView(pageUnderImg,
                        Ui.matchParent());
            });
            Ui.pageEnter(this, pageWrap, pageDim, () -> {
                if (pageBlocker != null) {
                    pageBlocker.setVisibility(View.GONE);
                }
                // Mendarat: bottom/minibar halaman ini
                // tampil di posisi yang sama persis dengan
                // yang tadi diam, potongan area dock dilepas.
                setDockShownForPageAnim(true);
                if (pageWrap != null) {
                    pageWrap.setClipBounds(null);
                }
                getWindow().setBackgroundDrawable(
                        new ColorDrawable(pageBgColor));
            }, underHolder);
        }
    }

    /** Tepi atas area bottom/minibar: mini 58 + jarak 8
     *  + dock 64 + jarak 10 (+ inset bawah), atau dock
     *  saja bila tidak ada lagu. Dihitung dari geometri
     *  tetap, bukan getTop() sebelum layout. Sedikit
     *  lebih tinggi (6dp) supaya tepi atas minibar lama
     *  tidak ikut terpotong masuk gambar yang bergeser. */
    private int dockZoneTop(int rootH) {
        int zone = PlayerService.currentSong() != null
                ? Ui.dp(this, 146) : Ui.dp(this, 80);
        int top = rootH - insetBottomPx - zone;
        return Math.max(Ui.dp(this, 120),
                Math.min(rootH, top));
    }

    /** Potong halaman yang meluncur sebatas area di atas
     *  bottom/minibar selama animasi masuk/kembali. */
    private void clipPageAboveDock(int cropTop) {
        if (pageWrap == null) return;
        int w = pageWrap.getWidth() > 0
                ? pageWrap.getWidth()
                : getResources().getDisplayMetrics()
                        .widthPixels;
        pageWrap.setClipBounds(new android.graphics.Rect(
                0, 0, w, cropTop));
    }

    /** Bottom/minibar halaman ini selama luncuran:
     *  disembunyikan supaya yang terlihat bottom/minibar
     *  yang sama dari halaman sebelumnya, diam; tampil
     *  lagi sesudah mendarat di posisi yang sama persis,
     *  keadaan menyusut dipertahankan. */
    private void setDockShownForPageAnim(boolean shown) {
        if (bottomBar != null) {
            bottomBar.setVisibility(shown
                    ? View.VISIBLE : View.INVISIBLE);
        }
        for (FrameLayout c : new FrameLayout[]{
                compactActiveCircle, compactSearchCircle}) {
            if (c == null) continue;
            c.setVisibility(shown && compactProgress > 0f
                    ? View.VISIBLE : View.INVISIBLE);
            if (shown && compactProgress <= 0f) {
                c.setVisibility(View.GONE);
            }
        }
    }

    /** Kembali dari halaman detail: konten meluncur
     *  keluar ke kanan, halaman lama di belakang
     *  kembali terang; dock+mini tetap diam sampai
     *  activity selesai. Kurangi animasi = langsung. */
    private void closePage() {
        if (pageClosing) return;
        if (!Ui.pageAnimEnabled(this) || pageWrap == null) {
            finish();
            return;
        }
        pageClosing = true;
        getWindow().setBackgroundDrawable(
                new ColorDrawable(Color.TRANSPARENT));
        // Beta v1.29.39: kembali juga bottom/minibar yang
        // sama diam -- halaman meluncur hanya di atas area
        // bottom/minibar, bottom halaman ini disembunyikan
        // sehingga bottom halaman sebelumnya yang terlihat
        // diam, gambar lama + redup sebatas area di atasnya.
        int rootH = root != null && root.getHeight() > 0
                ? root.getHeight()
                : getResources().getDisplayMetrics()
                        .heightPixels;
        int cropTop = dockZoneTop(rootH);
        clipPageAboveDock(cropTop);
        setDockShownForPageAnim(false);
        if (pageDim != null) {
            FrameLayout.LayoutParams dlp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            cropTop);
            dlp.gravity = Gravity.TOP;
            pageDim.setLayoutParams(dlp);
        }
        if (pageUnderHolder != null) {
            FrameLayout.LayoutParams ulp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            cropTop);
            ulp.gravity = Gravity.TOP;
            pageUnderHolder.setLayoutParams(ulp);
        }
        if (pageBlocker != null) {
            pageBlocker.setVisibility(View.VISIBLE);
            pageBlocker.bringToFront();
        }
        // Wadah halaman lama (induk pageUnderImg) yang
        // bergeser kembali, bukan gambarnya sendiri.
        View under = pageUnderHolder != null
                ? pageUnderHolder
                : pageUnderImg != null
                && pageUnderImg.getParent() instanceof View
                ? (View) pageUnderImg.getParent()
                : pageUnderImg;
        if (under == pageDim) under = null;
        Ui.pageExitActivity(this, pageWrap, pageDim,
                this::finish, under);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        mainHandler.removeCallbacks(miniPoll);
        mainHandler.post(miniPoll);
        // v1.7.6: tema/bahasa diganti di Pengaturan -> halaman
        // ini ikut berubah saat kembali, bukan tema lama.
        boolean nowDark = NativeData.isDark(this);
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
        // Beta v1.29.28: cache dihapus selagi di
        // Pengaturan -> state halaman ini direset dan
        // cover/barcode/logo/foto mencari ulang, bukan
        // mempertahankan player/path/dedupe lama.
        // Beta v1.29.31: reset itu belum menyentuh tahap
        // hero artis. artistOldShown/artistNewestShown/
        // artistNewestFinal dan artistPhotoUrl lama tetap
        // true/terisi, jadi urutan terkonfirmasi
        // v1.29.24 (foto lama HD -> foto terbaru ->
        // video, latar mengikuti) tidak diulang: video
        // hasil lookup baru langsung jalan di atas foto
        // lama yang belum tampil lagi dan foto terbaru
        // tidak ditahan tahap sebelumnya. Sekarang tahap
        // diulang dari foto lama: seed foto lama HD yang
        // bitmapnya sudah terdecode dipasang sinkron
        // (hero + latar blur berwarna, tidak putih dan
        // thumbnail kecil tidak direntang), dedupe
        // foto/video/logo dibuang, lalu render meminta
        // foto terbaru dan video lagi untuk semua artis.
        // Seed tidak ada (sudah terevict): gambar dan
        // latar berwarna yang sedang tampil dipertahankan
        // sebagai penahan selagi foto lama HD diunduh
        // ulang, tidak dikosongkan ke putih.
        if (seenCacheGen != AppleArt.cacheGeneration()) {
            seenCacheGen = AppleArt.cacheGeneration();
            Bitmap[] oldSeed = null;
            if (pageIsArtist && !artistOldCover.isEmpty()) {
                oldSeed = heroProcessedGet(
                        artistOldCover + "|false|false");
                if (oldSeed != null
                        && Math.max(oldSeed[0].getWidth(),
                                oldSeed[0].getHeight())
                                < 400) {
                    oldSeed = null;
                }
                if (oldSeed == null
                        && artistOldCover.equals(
                                artistHeroSeedSource)
                        && heroRawBitmap != null
                        && !heroRawBitmap.isRecycled()
                        && heroFadedBitmap != null
                        && !heroFadedBitmap.isRecycled()
                        && heroBackdropPhoto != null
                        && !heroBackdropPhoto.isRecycled()
                        && Math.max(heroRawBitmap.getWidth(),
                                heroRawBitmap.getHeight())
                                >= 400) {
                    oldSeed = new Bitmap[]{heroRawBitmap,
                            heroFadedBitmap,
                            heroBackdropPhoto};
                }
            }
            reconcileHeroStatics(pageIsArtist
                    ? new String[]{artistOldCover,
                            detailCoverUrl, item.thumbnail,
                            detail == null ? ""
                                    : detail.thumbnail}
                    : new String[0]);
            signatureBitmap = null;
            signatureBitmapFor = "";
            signatureFor = "";
            signatureUrl = "";
            signatureColor = 0;
            heroBitmapKey = "";
            heroBitmapRetry = 0;
            heroBitmapRetryKey = "";
            // Callback bitmap hero sebelum hapus cache
            // tidak boleh memasang foto terbaru lama
            // mendahului tahap foto lama.
            heroGen++;
            barcodeCacheKey = "";
            barcodeCacheInfo = null;
            barcodeRequestedKey = "";
            barcodeFooterKey = "";
            logoRequestedKey = "";
            heroMotionFor = "";
            heroMotionPath = "";
            heroMotionRequestedKey = "";
            heroMotionAttemptedSignature = "";
            heroMotionTriedSignatures.clear();
            heroMotionRetryPending = false;
            artistPhotoState = 0;
            artistPhotoSeq++;
            artistPhotoRequestedFor = "";
            artistPhotoHadProof = false;
            artistPhotoUrl = "";
            artistMotionSeq++;
            artistMotionHadProof = false;
            artistOldShown = false;
            artistNewestShown = false;
            artistNewestFinal = false;
            artistHeroSeedSource = "";
            artistHeroSeedApple = false;
            artistBgDiagSource = "";
            artistBackdropAvg = 0;
            photoDominantColor = 0;
            pendingArtistPhotoUrl = "";
            pendingArtistMotionPath = "";
            pendingArtistMotionKey = "";
            mainHandler.removeCallbacks(
                    pendingArtistPhotoTimeout);
            mainHandler.removeCallbacks(
                    pendingArtistMotionTimeout);
            if (pageIsArtist) heroMotionArgs = null;
            stopHeroMotion();
            if (pageIsArtist && oldSeed != null) {
                installArtistHeroSeed(
                        firstNonEmpty(artistStageTitle,
                                heroTitle, item.title),
                        artistOldCover, false,
                        oldSeed[0], oldSeed[1], oldSeed[2]);
                artistOldShown = true;
                ImageView heroImg = findHeroImage();
                if (heroImg != null) {
                    heroImg.animate().cancel();
                    heroImg.setImageBitmap(oldSeed[1]);
                }
            }
            if (pageIsArtist && heroContainer != null) {
                // Signature lama dari cache yang dihapus
                // tidak dipertahankan: nama tampil lagi
                // selagi signature dicari ulang, crossfade
                // seperti biasa saat tiba.
                for (int i = 0;
                        i < heroContainer.getChildCount();
                        i++) {
                    View c = heroContainer.getChildAt(i);
                    if ("artistLogo".equals(c.getTag())) {
                        c.animate().cancel();
                        ((ImageView) c).setImageBitmap(null);
                        c.setAlpha(1f);
                        c.setVisibility(View.GONE);
                    } else if ("artistName".equals(
                            c.getTag())) {
                        c.animate().cancel();
                        c.setAlpha(1f);
                        c.setVisibility(View.VISIBLE);
                    }
                }
            }
            if (detail != null && !offlineBlocked) {
                render(detail, false);
                if (pageIsArtist && oldSeed != null) {
                    applyDynamicContrast(oldSeed[0]);
                    applyArtistNameContrast(oldSeed[0]);
                    applyArtistPlayColor();
                }
            }
        }
        refreshDetailMini();
        if (barcodePendingArgs != null) {
            String[] a = barcodePendingArgs;
            barcodePendingArgs = null;
            requestBarcode(a[0], a[1], a[2], a[3], a[4]);
        }
        // Beta v1.29.31: kembali ke halaman artis (dari
        // Pengaturan/pemutar/halaman lain) meminta lagi
        // foto/video yang belum selesai. onPause selalu
        // menghentikan player video dan membersihkan
        // kunci permintaannya, tetapi dulu onResume
        // hanya memulai ulang cover bergerak album
        // (heroMotionArgs), jadi video artis tidak
        // pernah jalan lagi sampai render berikutnya --
        // termasuk sesudah hapus cache. Foto yang sudah
        // selesai tidak diminta ulang (tidak crossfade
        // ke gambar yang sama); dedupe berbukti di
        // loadArtistMotion menahan permintaan ganda.
        if (pageIsArtist && detail != null
                && !offlineBlocked && !destroyed) {
            String artistTitle = firstNonEmpty(
                    detail.title, item.title, heroTitle);
            if (artistPhotoState == 0
                    && !artistTitle.isEmpty()) {
                loadArtistPhoto(artistTitle,
                        firstNonEmpty(detailCoverUrl,
                                detail.thumbnail,
                                item.thumbnail));
            }
            if (heroMotionPlayer == null
                    && !artistTitle.isEmpty()) {
                loadArtistMotion(artistTitle);
            }
        }
        // Cover bergerak hanya jalan saat halaman terlihat.
        if (!pageIsArtist && heroMotionArgs != null
                && heroMotionPlayer == null
                && !offlineBlocked) {
            loadHeroMotion(heroMotionArgs[0], heroMotionArgs[1],
                    heroMotionArgs[2], heroMotionArgs[3]);
        }
    }

    @Override
    protected void onPause() {
        // Gambar halaman ini untuk halaman tujuan
        // (bergeser 25% + meredup di belakangnya).
        if (!pageClosing) Ui.capturePageUnder(this);
        resumed = false;
        mainHandler.removeCallbacks(miniPoll);
        // Hero tidak jalan di latar (baterai/decoder).
        stopHeroMotion();
        super.onPause();
        // Keluar halaman yang sedang meluncur diselesaikan
        // sekarang (Home/dialog di tengah luncuran tidak
        // meninggalkan halaman setengah pergi).
        if (pageClosing && !isFinishing()) finish();
    }

    /** Pesan simple mode offline + arah ke unduhan/Perpus. */
    private void showOfflineBlocked() {
        offlineBlocked = true;
        loadGen++; // hasil muatan jaringan lama dibuang
        Ui.P p = Ui.palette(darkTheme);
        if (bgBlur != null) {
            bgBlur.animate().cancel();
            bgBlur.setAlpha(0f);
        }
        if (bgBlurNext != null) {
            bgBlurNext.animate().cancel();
            bgBlurNext.setAlpha(0f);
        }
        heroMotionArgs = null;
        stopHeroMotion();
        if (sortBtn != null) sortBtn.setVisibility(View.GONE);
        if (shareBtn != null) shareBtn.setVisibility(View.GONE);
        content.removeAllViews();
        heroContainer = null;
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
        Ui.a11y(openDownloads, "Buka Unduhan offline", null);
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
        Ui.a11y(toLibrary, "Ke Perpus", null);
        toLibrary.setOnClickListener(v -> {
            try {
                Intent i = new Intent(this, MainActivity.class)
                        .putExtra("tab", 3)
                        .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(i);
                finish();
            } catch (Throwable ignored) {}
        });
        col.addView(toLibrary);
        content.addView(col);
    }

    @Override
    public void onBackPressed() {
        if (playlistSearchBox != null
                && playlistSearchBox.hasFocus()) {
            playlistSearchBox.clearFocus();
            try {
                InputMethodManager imm = (InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(
                        playlistSearchBox.getWindowToken(), 0);
            } catch (Throwable ignored) {}
            return;
        }
        if (explorePages != null && explorePages.handleBack()) return;
        closePage();
    }

    @Override
    public void finish() {
        // Beta v1.29.38 jahitan akhir: transisi jendela
        // sistem dimatikan SEBELUM finish. Sesudah finish
        // sistem masih sempat menganimasikan snapshot
        // jendela album (bidang kuning muncul lagi di atas
        // Perpustakaan yang sudah tampil penuh).
        Ui.noWindowTransition(this);
        super.finish();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (pageUnderImg != null
                && pageUnderImg.getTag()
                        instanceof android.graphics.Bitmap) {
            try {
                ((android.graphics.Bitmap)
                        pageUnderImg.getTag()).recycle();
            } catch (Throwable ignored) {}
            pageUnderImg.setImageBitmap(null);
            pageUnderImg = null;
        }
        // Fallback exhaustive album yang ditutup
        // berhenti supaya tidak meracuni album
        // berikutnya dengan kuota/429.
        try {
            AppleArt.cancelAlbumBackground(
                    nz(item.title), nz(item.artist));
        } catch (Throwable ignored) {}
        mainHandler.removeCallbacks(miniPoll);
        mainHandler.removeCallbacks(
                pendingArtistPhotoTimeout);
        mainHandler.removeCallbacks(
                pendingArtistMotionTimeout);
        if (pendingPlaylistSearch != null) {
            mainHandler.removeCallbacks(pendingPlaylistSearch);
        }
        if (playlistSearchAnim != null) {
            playlistSearchAnim.cancel();
        }
        if (compactSnap != null) {
            mainHandler.removeCallbacks(compactSnap);
        }
        if (compactAnim != null) compactAnim.cancel();
        loadGen++;
        playGen++;
        heroGen++;
        heroMotionArgs = null;
        stopHeroMotion();
        super.onDestroy();
    }

    private static String firstMpre(String... ids) {
        if (ids != null) {
            for (String id : ids) {
                if (id != null
                        && id.trim().startsWith("MPRE")) {
                    return id.trim();
                }
            }
        }
        return "";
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
                it.artistId = nz(intent.getStringExtra("artistId"));
                it.albumId = nz(intent.getStringExtra("albumId"));
                it.artist = InnerTube.cleanArtistText(
                        nz(intent.getStringExtra("artist")),
                        it.artistId);
                it.album = InnerTube.cleanAlbumText(
                        nz(intent.getStringExtra("album")),
                        it.albumId);
                it.displayArtist =
                        InnerTube.cleanDisplayArtistText(
                                nz(intent.getStringExtra(
                                        "displayArtist")),
                                it.artistId);
                if (!"artist".equals(it.kind)) {
                    it.subtitle =
                            InnerTube.cleanDisplayArtistText(
                                    it.subtitle, "");
                }
                // Identitas navigasi asli tidak dibuang di
                // batas Intent (params/pageType/kepemilikan/
                // instance playlist/tipe video/durasi).
                it.params = nz(intent.getStringExtra("params"));
                it.pageType = nz(intent.getStringExtra("pageType"));
                it.setVideoId = nz(intent.getStringExtra("setVideoId"));
                it.musicVideoType =
                        nz(intent.getStringExtra("musicVideoType"));
                it.durationSec = intent.getIntExtra("durationSec", 0);
                it.owned = intent.getBooleanExtra("owned", false);
                it.ownedKnown =
                        intent.getBooleanExtra("ownedKnown", false);
            }
        } catch (Throwable ignored) {}
        if (it.kind.isEmpty()) it.kind = "album";
        return it;
    }

    private void setupWindow() {
        Window w = getWindow();
        Ui.P p = Ui.palette(darkTheme);
        pageBgColor = p.bg;
        // Transparan hanya selagi konten meluncur masuk
        // (halaman lama terlihat meredup di belakang);
        // sesudahnya opak lagi supaya recreate tidak
        // mengedipkan halaman lama.
        w.setBackgroundDrawable(new ColorDrawable(
                pageEnterPending ? Color.TRANSPARENT : p.bg));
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

    /** Warna overlay tema di atas blur cover, 3 stop
     *  atas/tengah/bawah. Album/playlist/podcast memakai
     *  overlay mock v1.27.5 yang dikurangi (gelap
     *  14% -> 38% -> 64%, terang dikurangi sebanding)
     *  supaya warna cover tidak putus jadi tema polos di
     *  bawah judul; halaman lain (artis) tetap overlay
     *  lama v1.7.6. Dipakai bgFade DAN shade backdropMelt
     *  heroFade supaya sambungan di tepi cover persis. */
    private int[] coverOverlayColors() {
        Ui.P p = Ui.palette(darkTheme);
        if (coverBlendPage) {
            return darkTheme
                    ? new int[]{withAlpha(p.bg, 0x24),
                            withAlpha(p.bg, 0x61),
                            withAlpha(p.bg, 0xA3)}
                    : new int[]{withAlpha(p.bg, 0x0D),
                            withAlpha(p.bg, 0x3B),
                            withAlpha(p.bg, 0x75)};
        }
        return new int[]{withAlpha(p.bg, darkTheme ? 0x59 : 0x1F),
                withAlpha(p.bg, darkTheme ? 0xA6 : 0x66),
                withAlpha(p.bg, darkTheme ? 0xE6 : 0xA6)};
    }

    private void updateBgFade() {
        if (bgFade == null) return;
        GradientDrawable fade = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                coverOverlayColors());
        fade.setGradientType(GradientDrawable.LINEAR_GRADIENT);
        bgFade.setBackground(fade);
        refreshDetailFrosted();
    }

    private void buildShell() {
        miniForVid = ""; // v1.5.7 mini baru harus terisi lagi
        Ui.P p = Ui.palette(darkTheme);
        root = new FrameLayout(this);
        // Root transparan: latar halaman ada di pageWrap
        // (yang meluncur), pageDim di belakangnya
        // meredupkan halaman lama selagi meluncur.
        // Dock+mini ditambah ke root sesudahnya, diam.
        pageDim = Ui.pageDim(this);
        root.addView(pageDim, Ui.matchParent());
        pageWrap = new FrameLayout(this);
        pageWrap.setBackgroundColor(p.bg);
        pageWrap.setClipChildren(false);
        pageWrap.setClipToPadding(false);
        root.addView(pageWrap, Ui.matchParent());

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
        pageWrap.addView(bgBlur, Ui.matchParent());
        // Lapisan crossfade latar video artis v1.29.4:
        // frame baru memudar masuk di atas latar lama,
        // tidak ada kedip/ganti mendadak.
        bgBlurNext = new ImageView(this);
        bgBlurNext.setScaleType(ImageView.ScaleType.CENTER_CROP);
        bgBlurNext.setAlpha(0f);
        bgBlurNext.setScaleX(1.18f);
        bgBlurNext.setScaleY(1.18f);
        pageWrap.addView(bgBlurNext, Ui.matchParent());
        bgFade = new View(this);
        updateBgFade();
        pageWrap.addView(bgFade, Ui.matchParent());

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
        pageWrap.addView(scroll, Ui.matchParent());

        // Denny: tombol ATAS kembali/berbagi/sortir lebih
        // kecil (visual 45dp, sentuh 48dp) dan kacanya
        // lebih frosted seperti foto referensi. Acak/+
        // baris Putar tetap 56dp kaca bening seperti acak.
        backBtn = glassButton(Ui.IconView.CHEVRON_LEFT, 45,
                v -> {
                    if (explorePages == null
                            || !explorePages.handleBack()) closePage();
                });
        FrameLayout.LayoutParams backLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 48), Ui.dp(this, 48));
        backLp.gravity = Gravity.TOP | Gravity.START;
        backLp.leftMargin = Ui.dp(this, 21);
        pageWrap.addView(backBtn, backLp);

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
        pageWrap.addView(shareBtn, shareLp);

        sortBtn = glassButton(Ui.IconView.SORT, 45, v -> showSortMenu());
        FrameLayout.LayoutParams sortLp = new FrameLayout.LayoutParams(
                Ui.dp(this, 48), Ui.dp(this, 48));
        sortLp.gravity = Gravity.TOP | Gravity.END;
        sortLp.rightMargin = Ui.dp(this, 21);
        sortBtn.setVisibility(View.GONE);
        pageWrap.addView(sortBtn, sortLp);

        // Halaman semua isi section artis (Lihat semua):
        // overlay di atas konten, di bawah dock/mini.
        explorePages = new ExplorePages(this, pageWrap);
        explorePages.setStackListener(empty -> {
            if (!empty) {
                // Simpan keadaan asli hanya pada transisi
                // pertama; push berikutnya tidak menimpa
                // prev dengan GONE.
                if (shareBtn.getVisibility() != View.GONE
                        || sortBtn.getVisibility() != View.GONE) {
                    prevShareVis = shareBtn.getVisibility();
                    prevSortVis = sortBtn.getVisibility();
                }
                shareBtn.setVisibility(View.GONE);
                sortBtn.setVisibility(View.GONE);
            } else {
                shareBtn.setVisibility(prevShareVis);
                sortBtn.setVisibility(prevSortVis);
            }
        });
        buildBottomBar(p);
        pageBlocker = Ui.pageBlocker(this);
        pageBlocker.setVisibility(View.GONE);
        root.addView(pageBlocker, Ui.matchParent());
        if (pageEnterPending) {
            // Keadaan awal luncuran masuk sebelum frame
            // pertama: konten di luar kanan, halaman lama
            // meredup, sentuhan ditahan sampai mendarat.
            pageWrap.setTranslationX(getResources()
                    .getDisplayMetrics().widthPixels);
            // Beta v1.29.37: halaman hidup dipotong persis
            // di tepinya dan meluncur sebagai satu lapisan;
            // gambar halaman lama bergeser + meredup di
            // belakangnya persis mock Pengaturan.
            pageBlocker.setVisibility(View.VISIBLE);
        }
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
        if (name.isEmpty()) name = "WaveBeat";
        String pid = firstNonEmpty(nz(item.playlistId),
                detail == null ? "" : nz(detail.playlistId),
                detail == null ? "" : nz(detail.likePlaylistId));
        String id = firstNonEmpty(item.browseId, item.artistId);
        String link = "";
        if ((pageIsPlaylist || pageIsPodcast) && !pid.isEmpty()) {
            link = "\nhttps://music.youtube.com/playlist?list="
                    + pid;
        } else if (!id.isEmpty()) {
            link = id.startsWith("UC")
                    ? "\nhttps://music.youtube.com/channel/" + id
                    : "\nhttps://music.youtube.com/browse/" + id;
        }
        String text = name + link;
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, name)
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
            // INI saja (bukan semua detail), supaya benar-benar
            // dimuat ulang dari server.
            Api.invalidateDetail(item);
            // Coba lagi juga mengulang pencarian versi audio
            // lagu yang hilang: cache negatif penukaran
            // dibuang (positif tetap), jadi tombol ini tidak
            // lagi menabrak kunci kosong yang sama.
            InnerTube.clearNegativeSwapCache();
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
                        // Snapshot yang sama sudah dirender
                        // sinkron di onCreate: jangan rebuild
                        // halaman + hero/motion dua kali.
                        if (snapshotShown && early.loading
                                && detail != null
                                && detail.songs.size()
                                        == early.songs.size()
                                && detail.shelves.size()
                                        == early.shelves.size()) {
                            snapshotShown = false;
                            return;
                        }
                        snapshotShown = false;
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
                snapshotShown = false;
                // Refresh akhir gagal/kosong tidak
                // mengosongkan isi bagus yang sudah tampil.
                boolean resultEmpty = result == null
                        || result.failed
                        || ((result.songs == null
                                || result.songs.isEmpty())
                            && (result.shelves == null
                                || result.shelves.isEmpty()));
                boolean shownHasContent = detail != null
                        && ((detail.songs != null
                                && !detail.songs.isEmpty())
                            || (detail.shelves != null
                                && !detail.shelves.isEmpty()));
                if (resultEmpty && shownHasContent) {
                    detail.incomplete = true;
                    detail.contentIncomplete = true;
                    detail.loading = false;
                    if (result != null) {
                        detail.authExpired =
                                result.authExpired;
                        detail.errorKind = result.errorKind;
                    }
                    render(detail, false);
                    recolorContent(content);
                    return;
                }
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
        renderLoading = loading || (d != null && d.loading);
        Ui.P p = Ui.palette(darkTheme);
        // Isi lama sengaja belum dibongkar di sini: keputusan
        // mempertahankan hero butuh klasifikasi/cover render
        // ini dulu (lihat sebelum bagian hero di bawah).

        boolean isArtist = "artist".equals(kindOf(d));
        // Album/EP/Single satu perlakuan: latar dinamis dari
        // cover + melt 92/8. EP/Single kadang datang sebagai
        // kind playlist/album dengan meta "EP • tahun" /
        // "Single • tahun", jadi meta/subtitle ikut dibaca.
        String metaProbe = (nz(d == null ? "" : d.meta) + " "
                + nz(d == null ? "" : d.subtitle) + " "
                + nz(item.subtitle)).trim().toLowerCase(Locale.ROOT);
        // Kata jenis utuh (batas kata): "Episodes"/"Epik"
        // bukan EP, "Single..." hanya di awal meta.
        boolean isReleaseMeta = Pattern.compile(
                "(^|[\\u2022|·\\-]\\s*)(album|ep|single)(\\s|\\u2022|$)")
                .matcher(metaProbe).find();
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
        detailCoverUrl = cover;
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
            invalidTrackCount = d.songs == null ? 0
                    : Math.max(0, d.songs.size()
                            - originalSongs.size());
            if (originalSongs.isEmpty()) {
                // Lagu utama dari rak lagu pertama (mis. lagu teratas).
                Api.Section chosen = null;
                for (Api.Section s : allShelves) {
                    // Rak rekomendasi bukan daftar utama
                    // album/playlist (lagunya tidak ikut
                    // Putar/Acak/unduh sebagai isi halaman).
                    String st = nz(s.title).toLowerCase(Locale.ROOT);
                    if (st.contains("mungkin anda suka")
                            || st.contains("you might also like")
                            || st.contains("recommended")
                            || st.contains("rekomendasi")) {
                        continue;
                    }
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
                        // Lagu unik di rak yang sebagian sama
                        // tidak ikut dibuang utuh.
                        List<Api.Item> unique = new ArrayList<>();
                        for (Api.Item i : s.items) {
                            if (i != null
                                    && !mainIds.contains(i.videoId)) {
                                unique.add(i);
                            }
                        }
                        if (!unique.isEmpty()) {
                            Api.Section rest = copySection(s, unique);
                            shelves.add(rest);
                        }
                        continue;
                    }
                    shelves.add(s);
                }
            }
            // Lagu album/EP/Single sering tanpa cover/album:
            // warisi dari header rilisan. Playlist/podcast
            // TIDAK mewarisi judul playlist sebagai album
            // atau pemilik sebagai artis (metadata palsu
            // merusak lirik/menu/unduhan).
            for (Api.Item s : originalSongs) {
                if (isAlbum && !cover.isEmpty()) {
                    s.thumbnail = cover;
                } else if (nz(s.thumbnail).isEmpty()
                        && (isAlbum || isArtist)) {
                    s.thumbnail = cover;
                }
                s.artist = InnerTube.cleanArtistText(
                        nz(s.artist), nz(s.artistId));
                s.album = InnerTube.cleanAlbumText(
                        nz(s.album), nz(s.albumId));
                s.displayArtist =
                        InnerTube.cleanDisplayArtistText(
                                nz(s.displayArtist),
                                nz(s.artistId));
                if (isAlbum) {
                    String albumArtist = firstNonEmpty(
                            d == null ? "" : d.artist,
                            item.artist);
                    albumArtist = InnerTube.cleanArtistText(
                            albumArtist, item.artistId);
                    // Kolom artis yang isinya nama album
                    // (mis. sesudah kolom jumlah pemutaran)
                    // adalah album yang salah baca.
                    if (!albumArtist.isEmpty()
                            && nz(s.artist).equalsIgnoreCase(
                                    title)
                            && !albumArtist.equalsIgnoreCase(
                                    title)) {
                        s.album = title;
                        s.artist = albumArtist;
                        if (!nz(item.artistId).isEmpty()) {
                            s.artistId = item.artistId;
                        }
                        s.displayArtist = albumArtist;
                    }
                    if (nz(s.album).isEmpty()) s.album = title;
                    if (nz(s.artist).isEmpty()) {
                        s.artist = albumArtist;
                        if (!nz(item.artistId).isEmpty()) {
                            s.artistId = item.artistId;
                        }
                    }
                    if (nz(s.displayArtist).isEmpty()) {
                        s.displayArtist = s.artist;
                    }
                    String mpre = firstMpre(s.albumId,
                            item.albumId, item.browseId,
                            d == null ? "" : d.browseId);
                    if (!mpre.isEmpty()) s.albumId = mpre;
                    else if (nz(s.albumId).isEmpty()) {
                        s.albumId = firstNonEmpty(item.albumId,
                                item.browseId);
                    }
                    s.albumArtist = albumArtist;
                    s.albumMeta = firstNonEmpty(
                            d == null ? "" : d.meta, subtitle);
                } else if (isArtist && nz(s.artist).isEmpty()) {
                    s.artist = InnerTube.cleanArtistText(
                            firstNonEmpty(
                                    d == null ? "" : d.artist,
                                    item.artist, title),
                            item.artistId);
                    if (nz(s.displayArtist).isEmpty()) {
                        s.displayArtist = s.artist;
                    }
                }
            }
        }
        // "Rilis untuk Anda" selalu paling bawah.
        List<Api.Section> ordered = new ArrayList<>();
        List<Api.Section> rilis = new ArrayList<>();
        for (Api.Section s : shelves) {
            String shelfLow = nz(s.title).trim()
                    .toLowerCase(Locale.ROOT);
            if (isArtist && (shelfLow.equals("video")
                    || shelfLow.equals("videos")
                    || shelfLow.equals("video musik")
                    || shelfLow.equals("music videos"))) {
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
        boolean isPodcast = !isAlbum && !isArtist
                && "podcast".equals(kindOf(d));
        // Kembaran explicit/clean: explicit terbukti dari
        // flag item/lagu; clean hanya dari penanda clean
        // eksplisit, selain itu tidak diketahui.
        detailExplicitState = -1;
        if (item.explicit) detailExplicitState = 1;
        for (Api.Item song : originalSongs) {
            if (song != null && song.explicit) {
                detailExplicitState = 1;
                break;
            }
        }
        if (detailExplicitState < 0 && (nz(title)
                + " " + nz(subtitle)).toLowerCase(Locale.ROOT)
                .contains("(clean")) {
            detailExplicitState = 0;
        }
        pageIsAlbum = isAlbum;
        pageIsArtist = isArtist;
        pageIsPlaylist = isPlaylist;
        pageIsPodcast = isPodcast;
        if (isPodcast) {
            // v1.29: bawah judul podcast = nama channel
            // seperti Meja Mongol, tidak pernah catatan
            // feed RSS; channel tidak ada = kosong.
            String channel = firstNonEmpty(
                    d == null ? "" : d.artist, item.artist,
                    originalSongs.isEmpty() ? ""
                            : nz(originalSongs.get(0).artist));
            if (!channel.isEmpty() && !channel
                    .toLowerCase(Locale.ROOT).contains("rss")) {
                subtitle = channel;
            } else if (subtitle.toLowerCase(Locale.ROOT)
                    .contains("rss")) {
                subtitle = "";
            }
        }
        // Klasifikasi progresif playlist<->album/podcast
        // sama-sama true; artis tetap false.
        coverBlendPage = isAlbum || isPlaylist || isPodcast;
        updateBgFade();
        // Beta v1.29.31: halaman yang dibuka lagi
        // sesudah hapus cache (instance baru, onResume
        // tidak melihat generasi berubah) tetap
        // membuang cache hero statis sebelum hapus,
        // kecuali seed foto lama artis ini. Foto
        // terbaru/video sesudah itu diminta ulang oleh
        // loadArtistPhoto/loadArtistMotion di bawah
        // karena state/dedupe instance ini masih awal.
        reconcileHeroStatics(isArtist
                ? new String[]{cover, artistOldCover,
                        item.thumbnail}
                : new String[0]);

        // Update progresif (daftar lagu ditukar/dilengkapi,
        // meta menyusul) TIDAK membangun ulang hero: subtree
        // hero yang sama tetap child pertama content dan
        // hanya isi di bawahnya yang diganti. Membongkar
        // hero melepas TextureView dari window, surface-nya
        // dihancurkan, dan video cover bergantian diam/
        // bergerak sampai render menetap. Klasifikasi boleh
        // berubah playlist->album (tinggi hero sama, fade
        // diperbarui di tempat); artis/cover kosong tetap
        // membangun ulang seperti sebelumnya.
        // v1.29.10: hero artis yang sama juga dipertahankan
        // antar render progresif (snapshot->early->final):
        // TextureView/nama/logo tidak dibongkar, jadi
        // foto/video tidak kedip stop-nyala. Artis lain
        // atau klasifikasi berganti tetap bangun ulang.
        boolean keepHero = !cover.isEmpty()
                && heroContainer != null
                && heroIsArtist == isArtist
                && (!isArtist || title.equals(heroTitle))
                && heroContainer.getParent() == content
                && content.getChildCount() > 0
                && content.getChildAt(0) == heroContainer
                && heroMotion != null
                && heroMotion.getParent() == heroContainer
                && (isArtist
                        ? artistMotionFade != null
                                && artistMotionFade.getParent()
                                        == heroContainer
                        : heroFade != null
                                && heroFade.getParent()
                                        == heroContainer);
        if (keepHero) {
            while (content.getChildCount() > 1) {
                content.removeViewAt(1);
            }
        } else {
            content.removeAllViews();
            heroContainer = null;
        }
        songListBox = null;
        barcodeFooter = null;
        barcodeFooterKey = "";

        // Hero + judul.
        if (!cover.isEmpty()) {
            heroAlbum = isAlbum;
            heroLongMelt = isAlbum || isPlaylist || isPodcast;
            // Beta v1.29.24: seed foto LAMA versi HD
            // sebelum heroView/frame pertama, bukan foto
            // terbaru; hero yang dipertahankan antar
            // render progresif tidak diseed ulang dan
            // urutan tahapnya diteruskan.
            if (isArtist && !keepHero) {
                beginArtistHeroSequence(title, cover);
            } else if (isArtist
                    && !title.equals(artistStageTitle)) {
                beginArtistHeroSequence(title, cover);
            }
            if (keepHero) {
                refreshPreservedHero();
            } else {
                content.addView(
                        heroView(p, cover, isArtist, title));
            }
            if (isArtist) {
                boolean oldCoverChanged = false;
                if (!cover.equals(artistOldCover)
                        && !artistNewestShown
                        && heroMotionPlayer == null) {
                    // Cover header halaman yang menyusul
                    // adalah foto lama yang sebenarnya:
                    // ganti tahap lama sebelum foto
                    // terbaru/video tampil.
                    artistOldCover = cover;
                    oldCoverChanged = true;
                    if (!seedOldArtistHero(title, cover)) {
                        artistOldShown = false;
                    }
                }
                if (oldCoverChanged || !artistOldShown
                        || !cover.equals(artistHeroSeedSource)) {
                    loadHeroBitmaps(cover, false, 1080);
                }
            } else {
                loadHeroBitmaps(cover, isAlbum);
            }
            if (isArtist) {
                loadArtistLogo(title);
                loadArtistPhoto(title, cover);
                loadArtistMotion(title);
            }
            if (!isAlbum && !isArtist && !renderLoading) {
                // Cover bergerak hanya milik Album/EP/Single;
                // klasifikasi final berubah menjauh =
                // berhenti, bukan video album lama di hero
                // playlist. Klasifikasi progresif sementara
                // tidak menghentikan video yang sedang jalan.
                heroMotionArgs = null;
                stopHeroMotion();
            }
            if (isAlbum && d != null) {
                // Identitas rilisan ikut dikirim (tipe/tahun/jumlah
                // lagu dari meta + lagu pertama) supaya cover
                // bergerak tidak tertukar Album/EP/Single lain.
                loadHeroMotion(title, firstNonEmpty(d.artist,
                        item.artist),
                        originalSongs.isEmpty() ? ""
                                : nz(originalSongs.get(0).title),
                        firstNonEmpty(d.meta, subtitle));
                // Barcode diminta bersama cover, bukan
                // menunggu render daftar lagu selesai;
                // footer nanti memakai hasil/dedupe
                // yang sama.
                if (resumed && !destroyed) {
                    String bcArtistEarly = firstNonEmpty(
                            d.artist, item.artist);
                    String bcFirstEarly =
                            originalSongs.isEmpty() ? ""
                                    : nz(originalSongs.get(0)
                                            .title);
                    String bcMetaEarly = firstNonEmpty(
                            d.meta, subtitle);
                    String bcKeyEarly = title + "|"
                            + bcArtistEarly + "|"
                            + bcFirstEarly + "|"
                            + bcMetaEarly + "|"
                            + detailExplicitState;
                    if (!bcKeyEarly.equals(
                            barcodeCacheKey)) {
                        requestBarcode(bcKeyEarly, title,
                                bcArtistEarly, bcFirstEarly,
                                bcMetaEarly);
                    }
                }
            }
        } else {
            View spacer = new View(this);
            content.addView(spacer, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    insetTopPx + Ui.dp(this, 64)));
            bgBlur.animate().cancel();
            bgBlur.setAlpha(0f);
            heroMotionArgs = null;
            stopHeroMotion();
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
                        Ui.dp(this, 20), Ui.dp(this, 8));
                a.setMinHeight(Ui.dp(this, 48));
                String artistId = firstNonEmpty(item.artistId,
                        originalSongs.isEmpty() ? ""
                                : nz(originalSongs.get(0).artistId));
                if (!artistId.isEmpty()) {
                    Ui.a11y(a, "Lihat artis " + artistLine, null);
                    a.setOnClickListener(v -> {
                        Api.Item artist = new Api.Item();
                        artist.kind = "artist";
                        artist.browseId = artistId;
                        artist.artistId = artistId;
                        artist.title = artistLine;
                        openItem(artist);
                    });
                }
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

        boolean overlayOpen = explorePages != null
                && explorePages.isOpen();
        sortBtn.setVisibility(!overlayOpen && !isArtist
                && originalSongs.size() > 1
                ? View.VISIBLE : View.GONE);
        if (shareBtn != null) {
            // Berbagi tampil di artis/album/playlist/podcast;
            // di halaman bersortir ia duduk di kiri sortir.
            shareBtn.setVisibility(!overlayOpen
                    && (isArtist || isAlbum || isPlaylist
                            || isPodcast)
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
                    sortBtn.getVisibility() == View.VISIBLE
                            ? 74 : 21);
            shareBtn.setLayoutParams(slp);
            if (!overlayOpen) {
                prevShareVis = shareBtn.getVisibility();
                prevSortVis = sortBtn.getVisibility();
            }
        }

        if (loading) {
            content.addView(Ui.loading(this, "Memuat…"));
            return;
        }

        boolean empty = originalSongs.isEmpty() && ordered.isEmpty()
                && rilis.isEmpty();
        if (empty && renderLoading) {
            // Snapshot progresif belum berisi bukan halaman
            // kosong/gagal: tetap memuat sampai hasil akhir.
            content.addView(Ui.loading(this, "Memuat…"));
            return;
        }
        if (empty) {
            boolean failed = d == null || d.failed
                    || Ui.incompleteFlag(d);
            content.addView(Ui.empty(this,
                    d != null && d.authExpired
                            ? "Sesi berakhir. Masuk lagi lalu coba lagi."
                            : failed
                            ? "Gagal memuat. Periksa koneksi lalu coba lagi."
                            : "Tidak ada isi di halaman ini.",
                    failed ? () -> load(true) : null));
            return;
        }
        int droppedTotal = (d == null ? 0 : d.droppedCount)
                + invalidTrackCount;
        // Banner belum lengkap hanya sesudah muatan akhir;
        // snapshot progresif memang belum lengkap dan
        // bannernya akan tampil lalu hilang berkedip.
        // Lagu pending tetap tampil dan bisa diketuk
        // (gerbang tukar saat putar): bukan alasan
        // banner Coba lagi. Banner hanya gagal/sebagian
        // sungguhan atau lagu benar-benar hilang.
        if (!renderLoading && d != null && (d.failed
                || droppedTotal > 0
                || d.contentIncomplete)) {
            content.addView(Ui.empty(this,
                    droppedTotal > 0
                            ? droppedTotal + " lagu belum bisa "
                                    + "ditampilkan. Yang tampil belum "
                                    + "tentu semuanya."
                            : "Sebagian halaman belum bisa dimuat. "
                                    + "Yang tampil belum tentu semuanya.",
                    () -> load(true)));
        }

        if (!originalSongs.isEmpty()) {
            if (isPodcast) {
                content.addView(podcastPlayRow(p));
            } else {
                content.addView(isAlbum || isArtist
                        ? playRowBitChord(p, isArtist) : playRow(p));
                if (isPlaylist) {
                    content.addView(playlistActionSearchRow(p));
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

        // Denny v1.24: Tentang album di bawah daftar
        // lagu (sebelumnya di atasnya). v1.27.5:
        // barcode pas di bawah Tentang ini, sebelum
        // rak-rak/Rilis untuk Anda (mock
        // wavebeat-barcode-album).
        if (isAlbum && d != null) {
            String about = nz(d.description);
            if (!about.isEmpty()) {
                content.addView(aboutView(p, "About the album",
                        about));
            }
        }

        // Barcode UPC Album/EP/Single pas di bawah
        // Tentang album, sebelum rak-rak dan "Rilis
        // untuk Anda". Album tanpa Tentang: barcode
        // tetap di posisi ini, sesudah daftar lagu
        // dan sebelum rak pertama. Wadahnya
        // tersembunyi sampai katalog Apple membuktikan
        // rilisan persis ini dan memberi UPC sah;
        // tidak ketemu = tidak tampil.
        if (isAlbum && d != null) {
            final LinearLayout footer = new LinearLayout(this);
            footer.setOrientation(LinearLayout.VERTICAL);
            footer.setVisibility(View.GONE);
            content.addView(footer);
            barcodeFooter = footer;
            final String bcArtist =
                    firstNonEmpty(d.artist, item.artist);
            final String bcFirst = originalSongs.isEmpty() ? ""
                    : nz(originalSongs.get(0).title);
            final String bcMeta =
                    firstNonEmpty(d.meta, subtitle);
            final String bcKey = title + "|" + bcArtist + "|"
                    + bcFirst + "|" + bcMeta + "|"
                    + detailExplicitState;
            barcodeFooterKey = bcKey;
            if (bcKey.equals(barcodeCacheKey)
                    && barcodeCacheInfo != null
                    && !barcodeCacheInfo.upc.isEmpty()) {
                // Render progresif: footer yang sama diisi
                // sinkron, tidak hilang lalu muncul lagi.
                fillBarcodeFooter(footer, barcodeCacheInfo);
            } else if (!bcKey.equals(barcodeRequestedKey)) {
                if (resumed && !destroyed) {
                    requestBarcode(bcKey, title, bcArtist,
                            bcFirst, bcMeta);
                } else {
                    barcodePendingArgs = new String[]{
                            bcKey, title, bcArtist,
                            bcFirst, bcMeta};
                }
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

    private void requestBarcode(String bcKey, String title,
                                String bcArtist, String bcFirst,
                                String bcMeta) {
        if (bcKey.equals(barcodeRequestedKey)) return;
        barcodeRequestedKey = bcKey;
        AppleArt.releaseInfo(this, title, bcArtist,
                bcFirst, bcMeta, detailExplicitState,
                detailCoverUrl,
                firstMpre(nz(item.albumId),
                        nz(item.browseId),
                        detail == null ? ""
                                : nz(detail.browseId),
                        originalSongs.isEmpty() ? ""
                                : nz(originalSongs.get(0)
                                        .albumId)),
                info -> {
                    if (info != null
                            && !info.upc.isEmpty()) {
                        barcodeCacheKey = bcKey;
                        barcodeCacheInfo = info;
                    } else if (bcKey.equals(
                            barcodeRequestedKey)) {
                        barcodeRequestedKey = "";
                    }
                    if (destroyed || info == null
                            || info.upc.isEmpty()) {
                        return;
                    }
                    if (barcodeFooter != null
                            && bcKey.equals(
                                    barcodeFooterKey)) {
                        fillBarcodeFooter(
                                barcodeFooter, info);
                    }
                });
    }

    /**
     * Isi bagian barcode seperti mock: garis pemisah, kiri
     * tanggal rilis + hak cipta dari katalog, kanan barcode
     * tergambar dari nomornya + angka di bawahnya. Tanpa
     * tulisan Lossless. Tanggal 1 Januari katalog adalah
     * penanda tahun saja (mis. The Golden Age katalog
     * 2013-01-01), jadi yang ditampilkan tahunnya saja
     * daripada tanggal karangan; hak cipta kosong tidak
     * ditampilkan. RTL: baris mengikuti arah baca (kiri/kanan
     * bertukar), barcode dan angkanya sendiri tetap LTR.
     */
    private void fillBarcodeFooter(LinearLayout footer,
                                   AppleArt.ReleaseInfo info) {
        Ui.P p = Ui.palette(darkTheme);
        int muted = dynamicMuted != 0 ? dynamicMuted : p.muted;
        footer.removeAllViews();
        View divider = new View(this);
        divider.setBackgroundColor(p.line);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Ui.dp(this, 1)));
        dlp.setMargins(Ui.dp(this, 20), Ui.dp(this, 22),
                Ui.dp(this, 20), 0);
        footer.addView(divider, dlp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 26));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        String date = releaseDateText(info.releaseDate);
        if (!date.isEmpty()) {
            TextView dv = Ui.text(this, date, 14.5f, false, muted);
            dv.setTag("dynamicMuted");
            dv.setLineSpacing(0, 1.35f);
            left.addView(dv);
        }
        if (!nz(info.copyright).isEmpty()) {
            TextView cv = Ui.text(this, info.copyright, 14.5f,
                    false, muted);
            cv.setTag("dynamicMuted");
            cv.setLineSpacing(0, 1.35f);
            if (!date.isEmpty()) {
                cv.setPadding(0, Ui.dp(this, 4), 0, 0);
            }
            left.addView(cv);
        }
        row.addView(left, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.CENTER_HORIZONTAL);
        BarcodeView bars = new BarcodeView(this, info.upc, muted);
        bars.setTag("dynamicMuted");
        bars.setContentDescription("Barcode UPC "
                + AppleArt.upcDisplay(info.upc));
        bars.setFocusable(true);
        bars.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        right.addView(bars, new LinearLayout.LayoutParams(
                Ui.dp(this, 150), Ui.dp(this, 54)));
        TextView num = Ui.text(this, AppleArt.upcDisplay(info.upc),
                13.5f, false, muted);
        num.setTag("dynamicMuted");
        num.setGravity(Gravity.CENTER);
        num.setTextDirection(View.TEXT_DIRECTION_LTR);
        num.setPadding(0, Ui.dp(this, 5), 0, 0);
        num.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        right.addView(num);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                Ui.dp(this, 162),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.setMarginStart(Ui.dp(this, 16));
        row.addView(right, rlp);

        footer.addView(row);
        footer.setVisibility(View.VISIBLE);
    }

    /** Tanggal katalog yyyy-MM-dd -> bahasa aplikasi. */
    private String releaseDateText(String iso) {
        if (iso == null || iso.length() < 10) return "";
        try {
            int year = Integer.parseInt(iso.substring(0, 4));
            int month = Integer.parseInt(iso.substring(5, 7));
            int day = Integer.parseInt(iso.substring(8, 10));
            if (month == 1 && day == 1) {
                return String.valueOf(year);
            }
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.clear();
            cal.set(year, month - 1, day);
            return new java.text.SimpleDateFormat("d MMMM yyyy",
                    new Locale(Lang.code(this)))
                    .format(cal.getTime());
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * Barcode tergambar dari modul nomornya (EAN-13/UPC-A/
     * EAN-8 dari AppleArt.barcodeModules), bukan gambar
     * tempelan. Selalu digambar LTR walau halaman RTL.
     */
    static final class BarcodeView extends View {
        private final String modules;
        private final Paint paint = new Paint();

        BarcodeView(Context ctx, String upc, int color) {
            super(ctx);
            modules = AppleArt.barcodeModules(upc);
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
            setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        }

        void setBarColor(int color) {
            paint.setColor(color);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (modules.isEmpty()) return;
            float moduleW = (float) getWidth() / modules.length();
            int runStart = -1;
            for (int i = 0; i <= modules.length(); i++) {
                boolean bar = i < modules.length()
                        && modules.charAt(i) == '1';
                if (bar && runStart < 0) runStart = i;
                if (!bar && runStart >= 0) {
                    canvas.drawRect(runStart * moduleW, 0,
                            i * moduleW, getHeight(), paint);
                    runStart = -1;
                }
            }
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
        Ui.prepareSeeAll(a, darkTheme);
        Ui.a11y(a, "Lihat semua " + heading, null);
        a.setOnClickListener(v -> seeAll.run());
        row.addView(a, Ui.seeAllLayoutParams(this));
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
        View v = Ui.sectionView(this, s, !songShelf, null, 1,
                many ? () -> {
                    if (explorePages != null) {
                        explorePages.openSectionAll(sec);
                    }
                } : null,
                front);
        return withShelfFailure(s, v);
    }

    /** Rak belum lengkap tidak diam: keterangan + coba
     *  lagi memuat ulang halaman ini. */
    private View withShelfFailure(Api.Section s, View inner) {
        if (renderLoading) return inner;
        if (s == null || (!s.contentIncomplete && !s.failed
                && s.droppedCount <= 0)) return inner;
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        Ui.P p = Ui.palette(darkTheme);
        TextView note = Ui.text(this,
                s.droppedCount > 0
                        ? s.droppedCount + " isi bagian ini belum "
                                + "bisa ditampilkan."
                        : "Sebagian isi bagian ini belum bisa dimuat.",
                14, false, p.muted);
        note.setPadding(Ui.dp(this, 20), Ui.dp(this, 10),
                Ui.dp(this, 20), 0);
        wrap.addView(note);
        TextView retry = Ui.text(this, "Coba lagi", 15, true,
                Ui.ACCENT);
        retry.setMinHeight(Ui.dp(this, 48));
        retry.setPadding(Ui.dp(this, 20), Ui.dp(this, 12),
                Ui.dp(this, 20), Ui.dp(this, 12));
        Ui.a11y(retry, "Coba lagi memuat bagian ini", null);
        final boolean[] fired = {false};
        retry.setOnClickListener(v -> {
            if (fired[0]) return;
            fired[0] = true;
            load(true);
        });
        wrap.addView(retry);
        wrap.addView(inner);
        return wrap;
    }

    /** Section detail non-artis + Lihat Semua bila banyak /
     *  ada halaman lanjutan server. */
    private View detailSectionView(Api.Section s) {
        boolean many = (s.items != null && s.items.size() > 20)
                || !nz(s.moreBrowseId).isEmpty();
        final Api.Section sec = s;
        return withShelfFailure(s, Ui.sectionView(this, s,
                !isPureSongShelf(s),
                many && explorePages != null
                        ? () -> explorePages.openSectionAll(sec)
                        : null, 1));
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
        // v1.29.4: warna Putar dari signature bila ada,
        // selain itu dari foto cover terbaru terpilih.
        int color = signatureColor != 0
                ? signatureColor : photoDominantColor;
        if (artistPlayBtn == null || color == 0) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(color);
        artistPlayBtn.setBackground(bg);
        if (artistPlayIcon != null) {
            double lum = (0.299 * Color.red(color)
                    + 0.587 * Color.green(color)
                    + 0.114 * Color.blue(color)) / 255.0;
            artistPlayIcon.setIconColor(
                    lum > 0.6 ? 0xFF1D1D1F : Color.WHITE);
            artistPlayIcon.invalidate();
        }
    }

    /**
     * v1.29.2 (Denny): video cover artis menempati
     * tempat foto cover persis -- panjangnya sama
     * dengan hero foto (1,1x lebar, video persegi
     * diskala setinggi hero lalu tengahnya yang tampil,
     * CENTER_CROP seperti foto) dan melebur sama
     * seperti foto. Bukan video persegi ditempel di
     * atas foto, dan bukan foto diam dilapis lagi di
     * atas video (v1.29.1: itu yang berbayang dobel).
     *
     * TextureView opaque tidak bisa dimask alpha
     * gradasi, jadi leburannya ekuivalen persis cara
     * album (backdropMelt): overlay ini menggambar
     * LATAR itu sendiri (blur backdrop + shade tema,
     * pemetaan sama seperti bgBlur) dengan alpha
     * 1 - alpha fade foto (stop heroFadeAlpha yang
     * sama dengan Img.fadeBottom foto diam). Hasil
     * gabungannya video x alphaFoto + latar x
     * (1-alphaFoto): persis foto cover yang berubah
     * jadi video, melebur ke latar dengan kurva yang
     * sama, tanpa foto kedua. Backdrop belum siap:
     * warna latar tema + shade yang sama.
     */
    private class ArtistMotionFadeView extends View {
        private final Paint bitmapPaint =
                new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Paint maskPaint = new Paint();

        ArtistMotionFadeView() {
            super(DetailActivity.this);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            int screenW = Math.max(1, getResources()
                    .getDisplayMetrics().widthPixels);
            int screenH = Math.max(1, getResources()
                    .getDisplayMetrics().heightPixels);
            int save = canvas.saveLayer(
                    new RectF(0, 0, w, h), null);
            // v1.29.5 (Denny: garis mendatar pas digeser
            // ke atas saat video cover jalan): bgBlur latar
            // asli tetap di layar (root), sedangkan overlay
            // ini ikut bergeser bersama isi scroll. Replika
            // backdrop + shade di sini dulu digambar seolah
            // hero selalu di atas layar, jadi makin digeser
            // makin tidak sejajar dengan latar asli dan
            // sambungannya terbaca garis. Sekarang replika
            // digeser +scrollY dalam koordinat lokal supaya
            // tetap sejajar layar persis seperti bgBlur;
            // mask lebur tetap lokal (melekat video).
            float scrollOff = scroll == null ? 0f
                    : scroll.getScrollY();
            Bitmap bmp = heroBackdrop;
            Bitmap prev = heroBackdropPrev;
            float blend = heroBackdropBlendAt > 0
                    ? Math.min(1f, (System.currentTimeMillis()
                            - heroBackdropBlendAt) / 700f) : 1f;
            if (prev != null && !prev.isRecycled()
                    && blend < 1f) {
                float size0 = Math.max(screenW, screenH) * 1.18f;
                canvas.drawBitmap(prev, null, new RectF(
                        (screenW - size0) / 2f,
                        (screenH - size0) / 2f + scrollOff,
                        (screenW + size0) / 2f,
                        (screenH + size0) / 2f + scrollOff),
                        bitmapPaint);
                bitmapPaint.setAlpha(Math.round(blend * 255f));
                postInvalidateOnAnimation();
            }
            if (bmp != null && !bmp.isRecycled()) {
                // Pemetaan sama seperti bgBlur di
                // buildShell / Ui.backdropMelt: persegi
                // CENTER_CROP ke layar + overscale 1,18
                // dari tengah layar, hero di atas layar.
                float size = Math.max(screenW, screenH)
                        * 1.18f;
                canvas.drawBitmap(bmp, null, new RectF(
                        (screenW - size) / 2f,
                        (screenH - size) / 2f + scrollOff,
                        (screenW + size) / 2f,
                        (screenH + size) / 2f + scrollOff),
                        bitmapPaint);
                bitmapPaint.setAlpha(255);
            } else {
                Paint base = new Paint();
                base.setColor(Ui.palette(darkTheme).bg);
                canvas.drawRect(0, 0, w, h, base);
            }
            Paint shade = new Paint();
            shade.setShader(new LinearGradient(
                    0, scrollOff, 0, scrollOff + screenH,
                    coverOverlayColors(), null,
                    Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, shade);
            // Mask: alpha overlay = 1 - alpha fade foto
            // pada fraksi tinggi hero yang sama, nilai
            // alpha di tiap stop persis Img.fadeBottom
            // foto diam. v1.29.3 (Denny: garis mendatar
            // tipis di bawah logo, lebur harus sama
            // seperti foto cover, hanya garisnya hilang):
            // interpolasi lurus antar-stop lama membuat
            // kemiringan alpha patah di tiap stop (0,30 /
            // 0,86 / 0,92 / 0,97) dan patahan itu terbaca
            // sebagai garis di atas video yang kontras.
            // Sekarang kurvanya kubik monoton mulus
            // (heroFadeAlphaSmooth) lewat nilai stop yang
            // sama persis, jadi leburnya tetap lebur foto
            // cover, tanpa patahan kemiringan. Di bawah
            // tepi hero overlay diteruskan ekor 56dp yang
            // alphanya turun smootherstep 1 -> 0, supaya
            // replika latar menyatu ke latar asli halaman
            // dan tidak berhenti mendadak di tepi hero
            // (sambungan itu juga terbaca garis).
            int heroH = Math.min(h, Math.round(w * 1.1f));
            int tail = Math.max(0, h - heroH);
            int n = 97;
            float[] ys = new float[n];
            int[] mask = new int[n];
            for (int i = 0; i < n; i++) {
                float y = i / (float) (n - 1);
                ys[i] = y;
                float py = y * h;
                float a;
                if (py <= heroH) {
                    a = 1f - heroFadeAlphaSmooth(
                            heroH > 0 ? py / heroH : 1f);
                } else {
                    float t = tail > 0
                            ? (py - heroH) / (float) tail : 1f;
                    t = Math.max(0f, Math.min(1f, t));
                    a = 1f - t * t * t
                            * (t * (t * 6f - 15f) + 10f);
                }
                mask[i] = Color.argb(
                        Math.round(a * 255f), 0, 0, 0);
            }
            maskPaint.setDither(true);
            maskPaint.setShader(new LinearGradient(
                    0, 0, 0, h, mask, ys,
                    Shader.TileMode.CLAMP));
            maskPaint.setXfermode(new PorterDuffXfermode(
                    PorterDuff.Mode.DST_IN));
            canvas.drawRect(0, 0, w, h, maskPaint);
            canvas.restoreToCount(save);
        }
    }

    private View heroView(Ui.P p, String cover, boolean isArtist,
                          String title) {
        int width = root != null && root.getWidth() > 0
                ? root.getWidth()
                : getResources().getDisplayMetrics().widthPixels;
        int height = isArtist ? Math.round(width * 1.1f) : width;
        FrameLayout hero = new FrameLayout(this);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        // Transparent: the baked bottom fade must reveal the blurred
        // dynamic background behind, not a pale surface colour
        // (that pale block was the hard cut Denny saw, v1.0.10).
        img.setBackgroundColor(Color.TRANSPARENT);
        img.setTag("hero");
        // Bitmap hero yang sudah diproses dipasang
        // sinkron: render progresif tidak berkedip kosong.
        // v1.29.10: buka pertama pun diseed dari cache
        // terproses lintas Activity, atau bitmap mentah
        // Img.peek, sebelum frame pertama -- tidak ada
        // putih kosong menunggu jalur async.
        if (heroFadedBitmap != null
                && !heroFadedBitmap.isRecycled()) {
            img.setImageBitmap(heroFadedBitmap);
        } else {
            Bitmap[] seed = null;
            String[] seedKeys = isArtist
                    ? new String[]{cover + "|false|false"}
                    : new String[]{cover + "|true|true",
                            cover + "|false|true",
                            cover + "|false|false"};
            for (String k : seedKeys) {
                seed = heroProcessedGet(k);
                if (seed != null) break;
            }
            if (seed != null) {
                img.setImageBitmap(seed[1]);
            } else {
                Bitmap raw = Img.peek(Img.thumb(cover, 1080));
                if (raw == null) raw = Img.peek(Img.thumb(cover, 800));
                if (raw == null) raw = Img.peek(cover);
                // Artis: thumbnail kecil lama tidak
                // direntangkan buram selagi versi HD-nya
                // dimuat; latar blur berwarna tetap
                // tampil di belakangnya (tidak putih).
                boolean tooSmall = isArtist && raw != null
                        && Math.max(raw.getWidth(),
                                raw.getHeight()) < 400;
                if (raw != null && !raw.isRecycled()
                        && !tooSmall) {
                    img.setImageBitmap(raw);
                }
            }
        }
        hero.addView(img, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        if (!isArtist) {
            // v1.27 (Denny): TextureView cover bergerak
            // dipakai ulang antar render progresif.
            // Membuat yang baru (alpha 0, surface baru)
            // tiap render membuat video cover kedip
            // stop-nyala saat album pertama dibuka.
            if (heroMotion == null) {
                heroMotion = new TextureView(this);
                heroMotion.setOpaque(false);
                heroMotion.setTag("heroMotion");
            } else if (heroMotion.getParent() != null) {
                // Pindah hero (bukan jalur progresif biasa):
                // onSurfaceTextureDestroyed mempertahankan
                // SurfaceTexture + player, lihat listener.
                ((ViewGroup) heroMotion.getParent())
                        .removeView(heroMotion);
            }
            // Listener dipasang sebelum attach pertama, bukan
            // sesudah lookup motion selesai, supaya surface
            // yang datang/pergi di antaranya tidak terlewat.
            attachHeroSurfaceListener();
            heroMotion.setAlpha(
                    heroMotionPlayer != null ? 1f : 0f);
            hero.addView(heroMotion, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            reattachRetainedHeroSurfaceTexture();
            // v1.7.3 (Denny): batas bawah cover BERGERAK menyatu
            // latar. TextureView video persegi menimpa cover diam
            // yang sudah fade, jadi garis batasnya keras; overlay
            // gradasi ke warna latar dinamis di atas video
            // meniru fadeBottom cover diam persis.
            heroFade = new View(this);
            heroFade.setTag("heroFade");
            // Denny v1.24 (mock batas cover playlist/
            // album seperti artis): melt panjang 300dp
            // MELEWATI tepi bawah cover, warna cover
            // berlanjut di belakang judul, tombol, dan
            // lagu pertama lalu memudar ke latar. Overlay
            // ikut scroll bersama isi (bukan latar layar
            // tetap) dan digambar sebelum judul/tombol,
            // jadi teks tetap di atasnya. Album: alpha
            // baru naik di 92% cover sehingga tulisan di
            // bawah cover (DEADLINE) tetap terbaca, lalu
            // turun smootherstep 300dp di bawah tepi.
            // Playlist/podcast: naik dari 58% seperti fade
            // cover diamnya. Podcast disamakan ekor melt
            // 300dp-nya dengan album/playlist (mock
            // v1.27.5); batas bawah cover sendiri (tepi
            // hero + fade cover diam) tidak digeser.
            heroFade.setClickable(false);
            heroFade.setFocusable(false);
            heroFade.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            heroFade.setAlpha(heroLongMelt ? 1f : 0f);
            int meltTail = heroLongMelt ? Ui.dp(this, 300)
                    : Ui.dp(this, 56);
            heroFadeEdge = height / (float) (height + meltTail);
            updateHeroFade();
            hero.setClipChildren(false);
            hero.setClipToPadding(false);
            FrameLayout.LayoutParams fadeLp =
                    new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    height + meltTail);
            fadeLp.gravity = Gravity.TOP;
            hero.addView(heroFade, fadeLp);
        }
        if (isArtist) {
            // v1.29 video cover artis, v1.29.2 geometri:
            // video menempati tempat foto cover persis
            // (panjang + lebur sama), di bawah nama/
            // signature. Signature dan warna Putar tidak
            // berubah; tidak ada editorial = foto diam.
            if (heroMotion == null) {
                heroMotion = new TextureView(this);
                heroMotion.setOpaque(false);
                heroMotion.setTag("heroMotion");
            } else if (heroMotion.getParent() != null) {
                ((ViewGroup) heroMotion.getParent())
                        .removeView(heroMotion);
            }
            attachHeroSurfaceListener();
            heroMotion.setAlpha(
                    heroMotionPlayer != null ? 1f : 0f);
            // v1.29.2 (Denny): panjang video sama seperti
            // foto cover. Video persegi diskala setinggi
            // hero foto (1,1x lebar) dan ditengahkan,
            // sisi kiri/kanannya terpotong tepi hero --
            // CENTER_CROP persis seperti ImageView foto,
            // tanpa melar. Video menggantikan foto di
            // tempat yang sama, bukan persegi ditempel
            // di atasnya. Lebur bawahnya lewat overlay
            // latar di bawah ini (ArtistMotionFadeView),
            // kurva fade yang sama dengan foto.
            FrameLayout.LayoutParams motionLp =
                    new FrameLayout.LayoutParams(height, height);
            motionLp.gravity = Gravity.TOP
                    | Gravity.CENTER_HORIZONTAL;
            hero.addView(heroMotion, motionLp);
            reattachRetainedHeroSurfaceTexture();
            artistMotionFade = new ArtistMotionFadeView();
            artistMotionFade.setTag("artistMotionFade");
            artistMotionFade.setClickable(false);
            artistMotionFade.setFocusable(false);
            artistMotionFade.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            artistMotionFade.setAlpha(
                    heroMotionPlayer != null ? 1f : 0f);
            // v1.29.3: overlay lebur diteruskan ekor 56dp
            // melewati tepi bawah hero (alpha turun ke 0)
            // supaya tidak ada garis sambungan di tepi
            // hero; isi di bawah hero tetap digambar di
            // atas ekor ini. Panjang video dan lebur di
            // dalam hero tidak berubah.
            hero.setClipChildren(false);
            hero.setClipToPadding(false);
            FrameLayout.LayoutParams fadeLp =
                    new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            height + Ui.dp(this, 56));
            fadeLp.gravity = Gravity.TOP;
            hero.addView(artistMotionFade, fadeLp);
            // Tanpa signature nama besarnya hitam (Denny);
            // mock 5 v1.21: putih + bayangan lembut hanya
            // bila cover di belakang nama gelap, diputuskan
            // applyArtistNameContrast saat bitmap cover tiba.
            // Bila signature ada, nama ini disembunyikan dan
            // signature tampil apa adanya.
            TextView name = Ui.text(this, title, 60, true, Color.BLACK);
            name.setGravity(Gravity.CENTER);
            // Awalnya tanpa bayangan; bayangan lembut hanya
            // pada nama putih di cover gelap (mock 5).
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
            // Signature yang bitmapnya sudah siap (cache/
            // prefetch/render progresif) dipasang sinkron
            // sebelum frame pertama: nama biasa tidak
            // tampil dulu lalu berganti. Belum siap = nama
            // tampil seperti biasa, crossfade saat tiba.
            android.graphics.Bitmap ready =
                    readySignatureBitmap(title);
            if (ready != null) {
                logo.setImageBitmap(ready);
                logo.setVisibility(View.VISIBLE);
                name.setVisibility(View.GONE);
            }
        }
        hero.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, height));
        // v1.29.10: hero artis juga dipertahankan antar
        // render progresif untuk artis yang sama.
        heroContainer = hero;
        heroIsArtist = isArtist;
        heroTitle = title;
        return hero;
    }

    /** Perbarui hero yang dipertahankan di tempat: ukuran,
     *  melt/fade mengikuti klasifikasi terbaru, bitmap diam
     *  dan surface video yang sudah ada tidak disentuh
     *  selain reattach bila player masih jalan. */
    private void refreshPreservedHero() {
        int width = root != null && root.getWidth() > 0
                ? root.getWidth()
                : getResources().getDisplayMetrics().widthPixels;
        // Artis: 1,1x lebar seperti heroView; geometri/
        // lebur video tidak diubah, hanya dipertahankan.
        int height = heroIsArtist
                ? Math.round(width * 1.1f) : width;
        ViewGroup.LayoutParams lp = heroContainer.getLayoutParams();
        if (lp == null) {
            heroContainer.setLayoutParams(
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            height));
        } else if (lp.height != height) {
            lp.height = height;
            heroContainer.setLayoutParams(lp);
        }
        if (heroFadedBitmap != null
                && !heroFadedBitmap.isRecycled()) {
            ImageView img = findHeroImage();
            if (img != null
                    && img.getDrawable() == null) {
                img.setImageBitmap(heroFadedBitmap);
            }
        }
        attachHeroSurfaceListener();
        if (heroMotion != null) {
            heroMotion.setAlpha(
                    heroMotionPlayer != null ? 1f : 0f);
            reattachRetainedHeroSurfaceTexture();
            if (heroMotionPlayer != null && resumed
                    && heroMotionRecovery == null
                    && heroMotion.isAvailable()) {
                attachHeroSurface(heroMotionPlayer);
            }
        }
        if (heroIsArtist) {
            if (artistMotionFade != null) {
                artistMotionFade.setAlpha(
                        heroMotionPlayer != null ? 1f : 0f);
                artistMotionFade.invalidate();
            }
            return;
        }
        if (heroFade != null) {
            int meltTail = heroLongMelt ? Ui.dp(this, 300)
                    : Ui.dp(this, 56);
            heroFadeEdge = height / (float) (height + meltTail);
            FrameLayout.LayoutParams fadeLp =
                    (FrameLayout.LayoutParams)
                            heroFade.getLayoutParams();
            if (fadeLp != null
                    && fadeLp.height != height + meltTail) {
                fadeLp.height = height + meltTail;
                heroFade.setLayoutParams(fadeLp);
            }
            heroFade.setAlpha(heroLongMelt ? 1f : 0f);
            updateHeroFade();
        }
    }

    /** Bitmap signature siap tampil sinkron untuk artis
     *  ini, atau null. Hanya dari cache terbukti judul +
     *  bitmap memori Img; tidak menahan render. */
    private android.graphics.Bitmap readySignatureBitmap(
            String title) {
        if (signatureBitmap != null
                && !signatureBitmap.isRecycled()
                && title.equals(signatureBitmapFor)) {
            return signatureBitmap;
        }
        try {
            List<String> titles = new ArrayList<>();
            for (Api.Item song : originalSongs) {
                if (!nz(song.title).isEmpty()) {
                    titles.add(song.title);
                }
                if (!nz(song.album).isEmpty()) {
                    titles.add(song.album);
                }
            }
            String url = AppleArt.cachedArtistLogoUrl(
                    this, title, titles);
            if (!url.isEmpty()) {
                android.graphics.Bitmap bmp =
                        Img.peekDisk(url, 1000);
                if (bmp != null && !bmp.isRecycled()) {
                    signatureBitmap = bmp;
                    signatureBitmapFor = title;
                    signatureUrl = url;
                    signatureColor = dominantColor(bmp);
                    signatureFor = title;
                    return bmp;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** v1.7.1: logo nama artis Apple Music, foto tetap diam.
     *  Signature tiba sesudah nama tampil = crossfade
     *  280 ms di posisi absolute yang sama (tanpa lompat
     *  layout); artis tanpa signature tetap nama biasa;
     *  halaman tidak pernah ditahan menunggu signature. */
    private void loadArtistLogo(String title) {
        List<String> titles = new ArrayList<>();
        for (Api.Item s : originalSongs) {
            if (!nz(s.title).isEmpty()) titles.add(s.title);
            if (!nz(s.album).isEmpty()) titles.add(s.album);
        }
        final int gen = loadGen;
        // Beta v1.29.31: generasi hapus cache ikut
        // kunci + guard callback, supaya signature
        // dari sebelum hapus tidak terpasang lagi dan
        // render sesudah hapus benar-benar mencari
        // ulang walau judul/loadGen sama.
        final long cacheGen = AppleArt.cacheGeneration();
        String logoKey = title + "|" + titles.hashCode()
                + "|" + gen + "|" + cacheGen;
        if (logoKey.equals(logoRequestedKey)) return;
        logoRequestedKey = logoKey;
        AppleArt.artistLogo(this, title, titles, url -> {
            if (destroyed || url.isEmpty() || gen != loadGen
                    || cacheGen != AppleArt.cacheGeneration()
                    || !title.equals(firstNonEmpty(
                            detail == null ? "" : detail.title,
                            item.title))) return;
            if (content.getChildCount() == 0) return;
            View first = content.getChildAt(0);
            if (!(first instanceof FrameLayout)) return;
            final FrameLayout hero = (FrameLayout) first;
            ImageView logo = null;
            View name = null;
            for (int i = 0; i < hero.getChildCount(); i++) {
                View c = hero.getChildAt(i);
                if ("artistLogo".equals(c.getTag())) {
                    logo = (ImageView) c;
                }
                if ("artistName".equals(c.getTag())) name = c;
            }
            if (logo == null) return;
            final ImageView lg = logo;
            final View nm = name;
            // AppleArt memuat bitmap sebelum callback;
            // peek biasanya langsung ketemu.
            android.graphics.Bitmap ready = Img.peek(url);
            if (ready != null && !ready.isRecycled()) {
                applySignature(title, url, ready, hero, lg, nm,
                        gen);
                return;
            }
            Img.load(url, 1000, bmp -> {
                if (bmp == null || destroyed || gen != loadGen
                        || cacheGen
                                != AppleArt.cacheGeneration()) {
                    return;
                }
                applySignature(title, url, bmp, hero, lg, nm,
                        gen);
            });
        });
    }

    private void applySignature(String title, String url,
                                android.graphics.Bitmap bmp,
                                FrameLayout hero, ImageView lg,
                                View nm, int gen) {
        if (destroyed || gen != loadGen || bmp == null
                || content.getChildCount() == 0
                || content.getChildAt(0) != hero) return;
        signatureBitmap = bmp;
        signatureBitmapFor = title;
        signatureUrl = url;
        signatureColor = dominantColor(bmp);
        signatureFor = title;
        applyArtistPlayColor();
        boolean alreadyShown =
                lg.getVisibility() == View.VISIBLE
                        && lg.getDrawable() != null;
        lg.setImageBitmap(bmp);
        if (alreadyShown) {
            lg.setAlpha(1f);
            if (nm != null) nm.setVisibility(View.GONE);
            return;
        }
        if (Ui.reduceAnimations(this) || nm == null
                || nm.getVisibility() != View.VISIBLE) {
            lg.setAlpha(1f);
            lg.setVisibility(View.VISIBLE);
            if (nm != null) nm.setVisibility(View.GONE);
            return;
        }
        lg.setAlpha(0f);
        lg.setVisibility(View.VISIBLE);
        lg.animate().alpha(1f).setDuration(280).start();
        nm.animate().alpha(0f).setDuration(280)
                .withEndAction(() -> {
                    nm.setVisibility(View.GONE);
                    nm.setAlpha(1f);
                }).start();
    }

    private java.util.List<String> artistHeroKeys(String title) {
        java.util.List<String> keys = new ArrayList<>();
        String id = firstNonEmpty(item.browseId, item.artistId);
        if (!id.isEmpty()) keys.add("id:" + id);
        String name = nz(title).trim().toLowerCase(Locale.ROOT);
        if (!name.isEmpty()) keys.add("name:" + name);
        return keys;
    }

    private void rememberLatestArtistHero(
            String title, String source, boolean apple,
            Bitmap raw, Bitmap faded, Bitmap blurred) {
        if (source == null || source.isEmpty()
                || raw == null || faded == null
                || blurred == null || raw.isRecycled()
                || faded.isRecycled() || blurred.isRecycled()
                || Math.max(raw.getWidth(), raw.getHeight())
                        < 400) {
            return;
        }
        Object[] entry = new Object[]{
                new Bitmap[]{raw, faded, blurred},
                source, apple};
        synchronized (ARTIST_HERO_LATEST) {
            for (String key : artistHeroKeys(title)) {
                ARTIST_HERO_LATEST.put(key, entry);
            }
        }
    }

    private void installArtistHeroSeed(
            String title, String source, boolean apple,
            Bitmap raw, Bitmap faded, Bitmap blurred) {
        heroRawBitmap = raw;
        heroFadedBitmap = faded;
        heroBackdrop = blurred;
        heroBackdropPhoto = blurred;
        heroBitmapKey = source + "|false|false";
        artistHeroSeedSource = source;
        artistHeroSeedApple = apple;
        if (apple) artistPhotoUrl = source;
        // Warna Putar mengikuti tahap yang tampil:
        // foto lama dulu, lalu diperbarui foto terbaru.
        photoDominantColor = dominantColor(raw);
        if (bgBlur != null && blurred != null
                && !blurred.isRecycled()) {
            bgBlur.animate().cancel();
            bgBlur.setImageBitmap(blurred);
            bgBlur.setAlpha(1f);
        }
        if (bgBlurNext != null) {
            bgBlurNext.animate().cancel();
            bgBlurNext.setAlpha(0f);
        }
        rememberLatestArtistHero(
                title, source, apple, raw, faded, blurred);
    }

    /** Mulai urutan hero artis baru: foto lama HD,
     *  foto terbaru, lalu video. Cache hero terbaru
     *  kunjungan sebelumnya tidak dipasang duluan. */
    private void beginArtistHeroSequence(
            String title, String cover) {
        // Beta v1.29.31: buka lagi sesudah hapus cache
        // membuang hero statis sebelum hapus kecuali
        // seed foto lama ini (lihat reconcileHeroStatics).
        reconcileHeroStatics(cover, item.thumbnail);
        mainHandler.removeCallbacks(
                pendingArtistPhotoTimeout);
        mainHandler.removeCallbacks(
                pendingArtistMotionTimeout);
        // Hero dibangun ulang selagi video tidak jalan
        // (mis. player dihentikan onPause): kunci
        // permintaan video lama tidak boleh menahan
        // permintaan baru di render ini. Video yang
        // sedang jalan tidak disentuh.
        if (heroMotionPlayer == null) {
            heroMotionFor = "";
            heroMotionRequestedKey = "";
            artistMotionHadProof = false;
            artistMotionSeq++;
        }
        artistStageTitle = nz(title);
        artistOldCover = nz(cover);
        artistOldShown = false;
        artistNewestShown = false;
        artistNewestFinal = false;
        pendingArtistPhotoUrl = "";
        pendingArtistMotionPath = "";
        pendingArtistMotionKey = "";
        artistHeroSeedSource = "";
        artistHeroSeedApple = false;
        heroRawBitmap = null;
        heroFadedBitmap = null;
        heroBitmapKey = "";
        artistVideoBackdropActive = false;
        artistBackdropAvg = 0;
        seedOldArtistHero(title, cover);
    }

    /** Pasang foto lama versi HD + latar blur gaya
     *  yang sama sebelum frame pertama bila bitmap
     *  tajamnya sudah di memori/disk. Bila belum,
     *  latar langsung dari thumbnail yang ada (tidak
     *  putih) dan hero menunggu unduhan HD foto lama
     *  yang sama -- thumbnail kecil tidak direntang
     *  buram dan foto terbaru tidak mendahului. */
    private boolean seedOldArtistHero(
            String title, String cover) {
        if (cover == null || cover.isEmpty()) return false;
        Bitmap[] processed = heroProcessedGet(
                cover + "|false|false");
        if (processed != null
                && Math.max(processed[0].getWidth(),
                        processed[0].getHeight()) >= 400) {
            installArtistHeroSeed(title, cover, false,
                    processed[0], processed[1],
                    processed[2]);
            artistOldShown = true;
            return true;
        }
        Bitmap raw = Img.peekDisk(
                Img.thumb(cover, 1080), 1080);
        if (raw == null || raw.isRecycled()
                || Math.max(raw.getWidth(),
                        raw.getHeight()) < 400) {
            raw = Img.peekDisk(
                    Img.thumb(cover, 800), 800);
        }
        if (raw != null && !raw.isRecycled()
                && Math.max(raw.getWidth(),
                        raw.getHeight()) >= 400) {
            Bitmap faded = Img.fadeBottom(raw, 1f, false);
            float seamF = (float) getResources()
                    .getDisplayMetrics().widthPixels
                    / Math.max(1, getResources()
                            .getDisplayMetrics().heightPixels);
            Bitmap blurred = Img.blurBg(
                    raw, seamF * 1.1f, 1.08f, 0.97f);
            if (faded != null && blurred != null) {
                heroProcessedPut(cover + "|false|false",
                        raw, faded, blurred);
                installArtistHeroSeed(title, cover, false,
                        raw, faded, blurred);
                artistOldShown = true;
                return true;
            }
        }
        // Beta v1.29.31: thumbnail yang sama bisa
        // tersimpan di ukuran kartu (160) sesudah
        // hapus cache lalu pengguna menelusuri lagi ke
        // artis ini; cari semua ukuran kecil yang
        // mungkin supaya latar blur berwarna tetap
        // terpasang sinkron, bukan putih menunggu
        // unduhan foto lama HD. Thumbnail kecil ini
        // hanya jadi latar blur, tidak direntang jadi
        // hero.
        Bitmap small = Img.peekDisk(cover, 320);
        if (small == null || small.isRecycled()) {
            small = Img.peekDisk(cover, 160);
        }
        if (small == null || small.isRecycled()) {
            small = Img.peek(Img.thumb(cover, 160));
        }
        if (small == null || small.isRecycled()) {
            small = Img.peek(Img.thumb(cover, 320));
        }
        if (small != null && !small.isRecycled()) {
            float seamF = (float) getResources()
                    .getDisplayMetrics().widthPixels
                    / Math.max(1, getResources()
                            .getDisplayMetrics().heightPixels);
            Bitmap blurred = Img.blurBg(
                    small, seamF * 1.1f, 1.08f, 0.97f);
            if (blurred != null && bgBlur != null) {
                heroBackdrop = blurred;
                heroBackdropPhoto = blurred;
                bgBlur.animate().cancel();
                bgBlur.setImageBitmap(blurred);
                bgBlur.setAlpha(1f);
                if (bgBlurNext != null) {
                    bgBlurNext.animate().cancel();
                    bgBlurNext.setAlpha(0f);
                }
            }
        }
        return false;
    }

    /** Foto terbaru hanya tampil sesudah foto lama
     *  HD tampil (atau batas tunggu lewat). */
    private void requestArtistNewestPhoto(String url) {
        if (url == null || url.isEmpty()) return;
        if (url.equals(artistOldCover)) {
            artistNewestShown = artistOldShown;
            artistNewestFinal = true;
            flushPendingArtistMotion(false);
            return;
        }
        if (!artistOldShown
                && heroMotionPlayer == null) {
            pendingArtistPhotoUrl = url;
            mainHandler.removeCallbacks(
                    pendingArtistPhotoTimeout);
            mainHandler.postDelayed(
                    pendingArtistPhotoTimeout, 2500L);
            return;
        }
        pendingArtistPhotoUrl = "";
        loadHeroBitmaps(url, false, 1080);
    }

    private void flushPendingArtistPhoto(boolean force) {
        if (pendingArtistPhotoUrl.isEmpty()) return;
        if (!force && !artistOldShown) return;
        String url = pendingArtistPhotoUrl;
        pendingArtistPhotoUrl = "";
        mainHandler.removeCallbacks(
                pendingArtistPhotoTimeout);
        if (!destroyed && pageIsArtist) {
            loadHeroBitmaps(url, false, 1080);
        }
    }

    /** Video hanya tampil sesudah foto terbaru
     *  tampil, atau terbukti tidak ada foto terbaru;
     *  batas tunggu mencegah video tertahan lookup
     *  foto yang lambat/gagal. */
    private void flushPendingArtistMotion(boolean force) {
        if (pendingArtistMotionPath.isEmpty()) return;
        if (!force && !(artistOldShown
                && (artistNewestShown
                        || artistNewestFinal))) {
            return;
        }
        String path = pendingArtistMotionPath;
        String key = pendingArtistMotionKey;
        pendingArtistMotionPath = "";
        pendingArtistMotionKey = "";
        mainHandler.removeCallbacks(
                pendingArtistMotionTimeout);
        if (!destroyed && resumed && pageIsArtist
                && key.equals(heroMotionFor)) {
            startArtistMotion(path, key);
        }
    }

    /** Cover memudar di bawah + latar blur, diproses off-main. */
    private void loadHeroBitmaps(final String cover, final boolean shortFade) {
        loadHeroBitmaps(cover, shortFade, 800);
    }

    private void loadHeroBitmaps(final String cover,
                                 final boolean shortFade,
                                 final int size) {
        final String key = cover + "|" + shortFade
                + "|" + coverBlendPage;
        // Render progresif cover yang sama: bitmap fade/
        // blur yang sudah diproses dipasang sinkron,
        // tidak kosong berkedip + proses ulang tiap render.
        if (key.equals(heroBitmapKey)
                && heroFadedBitmap != null
                && !heroFadedBitmap.isRecycled()
                && heroRawBitmap != null
                && !heroRawBitmap.isRecycled()) {
            heroGen++;
            applyHeroBitmapsReady(heroRawBitmap,
                    heroFadedBitmap, heroBackdrop, false);
            return;
        }
        // v1.29.10: cache terproses lintas Activity
        // dipasang sinkron (hero + latar, tanpa fade
        // dari putih) sebelum jalur async apa pun.
        Bitmap[] seed = heroProcessedGet(key);
        if (seed != null) {
            heroGen++;
            heroBitmapKey = key;
            heroRawBitmap = seed[0];
            heroFadedBitmap = seed[1];
            applyHeroBitmapsReady(seed[0], seed[1], seed[2],
                    false);
            return;
        }
        final int gen = ++heroGen;
        if (!key.equals(heroBitmapRetryKey)) {
            heroBitmapRetryKey = key;
            heroBitmapRetry = 0;
        }
        // v1.27 (Denny): bitmap hero gagal (jaringan)
        // tidak lagi terkunci negative cache; dicoba
        // lagi melewatinya, lalu dijadwalkan ulang
        // bertahap selagi halaman ini masih dibuka,
        // supaya latar tidak menetap putih.
        Img.loadFresh(Img.thumb(cover, size), size, bmp -> {
            if (destroyed || gen != heroGen) return;
            if (bmp == null) {
                if (size > 800) {
                    loadHeroBitmaps(cover, shortFade, 800);
                } else if (size > 400) {
                    loadHeroBitmaps(cover, shortFade, 400);
                } else if (!cover.equals(Img.thumb(cover, size))) {
                    Img.loadFresh(cover, 400, raw -> {
                        if (raw != null && !destroyed
                                && gen == heroGen) {
                            applyHeroBitmap(raw, shortFade,
                                    gen, key);
                        } else if (!destroyed
                                && gen == heroGen) {
                            scheduleHeroBitmapRetry(
                                    cover, shortFade, key);
                        }
                    });
                } else {
                    scheduleHeroBitmapRetry(
                            cover, shortFade, key);
                }
                return;
            }
            heroBitmapRetry = 0;
            applyHeroBitmap(bmp, shortFade, gen, key);
        });
    }

    private void scheduleHeroBitmapRetry(
            final String cover, final boolean shortFade,
            final String key) {
        if (destroyed || heroBitmapRetry >= 4) return;
        final long[] delays = {2000L, 5000L, 12000L, 25000L};
        final long delay = delays[heroBitmapRetry++];
        final int genAtSchedule = heroGen;
        if (root == null) return;
        root.postDelayed(() -> {
            if (destroyed || !resumed) return;
            // Sudah berhasil / cover berganti: jangan ulang.
            if (key.equals(heroBitmapKey)
                    && heroFadedBitmap != null) return;
            if (!key.equals(heroBitmapRetryKey)) return;
            loadHeroBitmaps(cover, shortFade, 800);
        }, delay);
    }

    private void applyHeroBitmap(final Bitmap bmp,
                                 final boolean shortFade,
                                 final int gen,
                                 final String key) {
        if (bmp == null || destroyed) return;
        Ui.io(() -> {
            Bitmap faded = shortFade
                    ? Img.fadeBottomAlbumStill(bmp)
                    : Img.fadeBottom(bmp, 1f, false);
            float seamF = (float) getResources()
                    .getDisplayMetrics().widthPixels
                    / Math.max(1, getResources()
                            .getDisplayMetrics().heightPixels);
            // Blur latar album/playlist/podcast dibuat
            // lebih hidup (mock v1.27.5): saturasi naik,
            // tanpa dim, supaya cover rame tidak kusam
            // keabu-abuan hasil rata-rata blur. Artis lama.
            Bitmap blurred = Img.blurBg(bmp,
                    shortFade ? seamF : seamF * 1.1f,
                    coverBlendPage ? 1.45f : 1.08f,
                    coverBlendPage ? 1.0f : 0.97f);
            Ui.main(() -> {
                if (destroyed || gen != heroGen) return;
                heroBitmapKey = key;
                heroRawBitmap = bmp;
                heroFadedBitmap = faded;
                heroProcessedPut(key, bmp, faded, blurred);
                applyHeroBitmapsReady(bmp, faded, blurred,
                        true);
            });
        });
    }

    private void applyHeroBitmapsReady(Bitmap raw,
                                       Bitmap faded,
                                       Bitmap blurred,
                                       boolean animateBlur) {
        if (pageIsArtist && raw != null && faded != null
                && blurred != null) {
            String source = heroBitmapKey;
            int cut = source.lastIndexOf('|');
            if (cut > 0) {
                cut = source.lastIndexOf('|', cut - 1);
                if (cut > 0) source = source.substring(0, cut);
            }
            boolean apple = source.equals(artistPhotoUrl)
                    || (source.equals(artistHeroSeedSource)
                            && artistHeroSeedApple);
            rememberLatestArtistHero(
                    firstNonEmpty(heroTitle, item.title),
                    source, apple, raw, faded, blurred);
            if (!source.isEmpty()
                    && Math.max(raw.getWidth(),
                            raw.getHeight()) >= 400) {
                artistHeroSeedSource = source;
                artistHeroSeedApple = apple;
            }
            // Tahap urutan v1.29.24 ditandai dari
            // sumber yang benar-benar tampil.
            if (source.equals(artistOldCover)) {
                artistOldShown = true;
            }
            if (!artistPhotoUrl.isEmpty()
                    && source.equals(artistPhotoUrl)) {
                artistNewestShown = true;
                artistNewestFinal = true;
            }
        }
        ImageView hero = findHeroImage();
        if (hero != null && faded != null) {
            // v1.29.10: foto terbaru masuk crossfade di
            // atas seed yang sudah tampil, hero tidak
            // pernah dikosongkan. Frame pertama (belum
            // ada gambar) tetap pasang langsung.
            android.graphics.drawable.Drawable old =
                    hero.getDrawable();
            if (pageIsArtist && old != null
                    && !Ui.reduceAnimations(this)) {
                TransitionDrawable td =
                        new TransitionDrawable(
                                new android.graphics.drawable
                                        .Drawable[]{old,
                                        new BitmapDrawable(
                                                getResources(),
                                                faded)});
                td.setCrossFadeEnabled(true);
                hero.setImageDrawable(td);
                td.startTransition(280);
            } else {
                hero.setImageBitmap(faded);
            }
        }
        if (artistMotionFade != null) {
            artistMotionFade.invalidate();
        }
        applyDynamicContrast(raw);
        applyArtistNameContrast(raw);
        if (pageIsArtist && raw != null) {
            photoDominantColor = dominantColor(raw);
            applyArtistPlayColor();
        }
        if (blurred != null && !blurred.isRecycled()) {
            heroBackdropPhoto = blurred;
            // Video artis sedang tampil: latar tetap
            // mengikuti frame video, foto terbaru hanya
            // jadi latar cadangan saat video berhenti.
            if (artistVideoBackdropActive) return;
            if (pageIsArtist) {
                recordArtistBgDiag(artistPhotoUrl.isEmpty()
                        ? "foto YouTube Music"
                        : "foto Apple Music terpilih");
            }
            heroBackdrop = blurred;
            updateHeroFade();
            // v1.29.10: latar yang sudah tampil diganti
            // crossfade lewat bgBlurNext, bukan lompat;
            // latar pertama tetap fade dari tema.
            if (pageIsArtist && animateBlur
                    && bgBlur.getAlpha() > 0.5f
                    && bgBlurNext != null
                    && !Ui.reduceAnimations(this)) {
                final Bitmap target = blurred;
                bgBlurNext.animate().cancel();
                bgBlurNext.setImageBitmap(target);
                bgBlurNext.setAlpha(0f);
                bgBlurNext.animate().alpha(1f)
                        .setDuration(350)
                        .withEndAction(() -> {
                            bgBlur.animate().cancel();
                            bgBlur.setImageBitmap(target);
                            bgBlur.setAlpha(1f);
                            bgBlurNext.setAlpha(0f);
                        }).start();
            } else {
                bgBlur.setImageBitmap(blurred);
                if (animateBlur) {
                    bgBlur.animate().alpha(1f)
                            .setDuration(350).start();
                } else {
                    bgBlur.animate().cancel();
                    bgBlur.setAlpha(1f);
                }
            }
            refreshDetailFrosted();
        } else if (heroFadeColor != 0 && pageWrap != null) {
            pageWrap.setBackgroundColor(heroFadeColor);
        }
        if (pageIsArtist) {
            // Foto lama tampil -> foto terbaru yang
            // menunggu langsung masuk; foto terbaru
            // tampil -> video yang menunggu langsung
            // berubah. Dipost supaya crossfade/latar
            // tahap ini terpasang lebih dulu.
            mainHandler.post(() -> {
                flushPendingArtistPhoto(false);
                flushPendingArtistMotion(false);
            });
        }
    }

    /**
     * Mock 5 v1.21 (Denny): nama artis tanpa signature putih +
     * bayangan lembut HANYA bila cover di belakang nama gelap;
     * cover terang tetap hitam tanpa bayangan seperti semula.
     * Ukuran/posisi nama, tombol Putar, dan elemen lain tidak
     * berubah. Hanya warna/bayangan yang diatur di sini,
     * visibilitas tidak disentuh, jadi signature Apple tetap
     * menyembunyikan nama seperti sekarang urutan async apa pun.
     *
     * Keputusan diambil dari sampel wilayah glyph nama pada
     * bitmap cover asli (bukan rata-rata seluruh cover),
     * dikomposit sebisa mungkin dengan fade bawah hero, latar
     * blur, dan overlay tema, lalu luminansi relatif WCAG
     * persentil-40 (bukan rata-rata, supaya bercak gelap tempat
     * huruf tenggelam tidak tertutup bercak terang): putih
     * bila luminansi efektif < 0,179 (titik silang kontras
     * putih vs hitam sama besar; di bawahnya putih lebih
     * kontras) DAN luminansi cover mentah < 0,30 (cover terang
     * tidak ikut putih hanya karena overlay tema gelap
     * menggelapkan latar di belakangnya).
     */
    private void applyArtistNameContrast(Bitmap bmp) {
        try {
            if (bmp == null || bmp.isRecycled() || content == null
                    || content.getChildCount() == 0) return;
            View first = content.getChildAt(0);
            if (!(first instanceof FrameLayout)) return;
            FrameLayout hero = (FrameLayout) first;
            TextView name = null;
            for (int i = 0; i < hero.getChildCount(); i++) {
                View c = hero.getChildAt(i);
                if (c instanceof TextView
                        && "artistName".equals(c.getTag())) {
                    name = (TextView) c;
                }
            }
            if (name == null) return;
            int heroW = hero.getWidth() > 0 ? hero.getWidth()
                    : root != null && root.getWidth() > 0
                            ? root.getWidth()
                            : getResources().getDisplayMetrics()
                                    .widthPixels;
            int heroH = hero.getHeight() > 0 ? hero.getHeight()
                    : Math.round(heroW * 1.1f);
            if (heroW <= 0 || heroH <= 0) return;
            float textPx = name.getTextSize();
            float textW = name.getPaint().measureText(
                    name.getText() == null ? ""
                            : name.getText().toString());
            float pad = Ui.dp(this, 28);
            float x0 = textW > 0
                    ? Math.max(pad, heroW / 2f - textW / 2f)
                    : heroW * 0.12f;
            float x1 = textW > 0
                    ? Math.min(heroW - pad, heroW / 2f + textW / 2f)
                    : heroW * 0.88f;
            // Band glyph nama: dasarnya di bottomMargin 5%
            // hero, cap-height ~0,72em di atas baseline plus
            // sedikit descender. Strip tepi terbawah hero di
            // bawah nama tidak ikut disampel.
            float y1 = heroH - Math.round(heroH * 0.05f)
                    - textPx * 0.10f;
            float y0 = y1 - textPx * 0.82f;
            if (x1 <= x0 || y1 <= y0) return;
            int bw = bmp.getWidth(), bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0) return;
            // Pemetaan CENTER_CROP hero -> bitmap cover asli.
            float scale = Math.max(heroW / (float) bw,
                    heroH / (float) bh);
            float offX = (heroW - bw * scale) / 2f;
            float offY = (heroH - bh * scale) / 2f;
            final int nx = 48, ny = 14;
            int[] rs = new int[nx * ny];
            int[] gs = new int[nx * ny];
            int[] bs = new int[nx * ny];
            float[] fadeA = new float[ny];
            for (int j = 0; j < ny; j++) {
                float hy = y0 + (y1 - y0) * (j + 0.5f) / ny;
                float by = (hy - offY) / scale;
                fadeA[j] = heroFadeAlpha(by / bh);
                int sy = Math.max(0, Math.min(bh - 1,
                        Math.round(by)));
                for (int i = 0; i < nx; i++) {
                    float hx = x0 + (x1 - x0) * (i + 0.5f) / nx;
                    int sx = Math.max(0, Math.min(bw - 1,
                            Math.round((hx - offX) / scale)));
                    int c = bmp.getPixel(sx, sy);
                    rs[j * nx + i] = Color.red(c);
                    gs[j * nx + i] = Color.green(c);
                    bs[j * nx + i] = Color.blue(c);
                }
            }
            // Latar di belakang fade: blur berat (blurBg) dari
            // cover yang sama, didekati rata-rata lokal per
            // kolom (jendela +-12 kolom, semua baris band) yang
            // didim 0,97 seperti blurBg, lalu ditimpa overlay
            // tema bgFade pada posisi layar nama (gradasi
            // 3 stop setinggi layar, alpha sama seperti
            // buildShell).
            int screenH = Math.max(1, getResources()
                    .getDisplayMetrics().heightPixels);
            float screenFrac = Math.max(0f, Math.min(1f,
                    (y0 + y1) / 2f / screenH));
            float[] ovA = darkTheme
                    ? new float[]{0x59 / 255f, 0xA6 / 255f,
                            0xE6 / 255f}
                    : new float[]{0x1F / 255f, 0x66 / 255f,
                            0xA6 / 255f};
            float overlayA = screenFrac < 0.5f
                    ? ovA[0] + (ovA[1] - ovA[0]) * screenFrac * 2f
                    : ovA[1] + (ovA[2] - ovA[1])
                            * (screenFrac - 0.5f) * 2f;
            Ui.P p = Ui.palette(darkTheme);
            long[] colR = new long[nx];
            long[] colG = new long[nx];
            long[] colB = new long[nx];
            for (int j = 0; j < ny; j++) {
                for (int i = 0; i < nx; i++) {
                    colR[i] += rs[j * nx + i];
                    colG[i] += gs[j * nx + i];
                    colB[i] += bs[j * nx + i];
                }
            }
            ArrayList<Double> effL = new ArrayList<>(nx * ny);
            ArrayList<Double> rawL = new ArrayList<>(nx * ny);
            for (int i = 0; i < nx; i++) {
                int lo = Math.max(0, i - 12);
                int hi = Math.min(nx - 1, i + 12);
                long sr = 0, sg = 0, sb = 0;
                for (int k = lo; k <= hi; k++) {
                    sr += colR[k]; sg += colG[k]; sb += colB[k];
                }
                double cnt = (hi - lo + 1) * (double) ny;
                double backR = sr / cnt * 0.97 * (1 - overlayA)
                        + Color.red(p.bg) * overlayA;
                double backG = sg / cnt * 0.97 * (1 - overlayA)
                        + Color.green(p.bg) * overlayA;
                double backB = sb / cnt * 0.97 * (1 - overlayA)
                        + Color.blue(p.bg) * overlayA;
                for (int j = 0; j < ny; j++) {
                    double a = fadeA[j];
                    int idx = j * nx + i;
                    effL.add(lumRgb(
                            a * rs[idx] + (1 - a) * backR,
                            a * gs[idx] + (1 - a) * backG,
                            a * bs[idx] + (1 - a) * backB));
                    rawL.add(lumRgb(rs[idx], gs[idx], bs[idx]));
                }
            }
            Collections.sort(effL);
            Collections.sort(rawL);
            int p40 = (int) (0.40 * (effL.size() - 1));
            boolean white = effL.get(p40) < 0.179
                    && rawL.get(p40) < 0.30;
            if (white) {
                name.setTextColor(Color.WHITE);
                name.setShadowLayer(Ui.dp(this, 6), 0,
                        Ui.dp(this, 2), 0x99000000);
            } else {
                name.setTextColor(Color.BLACK);
                name.setShadowLayer(0f, 0f, 0f,
                        Color.TRANSPARENT);
            }
        } catch (Throwable ignored) {}
    }

    /** Luminansi relatif WCAG dari RGB 0-255. */
    private static double lumRgb(double r, double g, double b) {
        return 0.2126 * lin(Math.round(r))
                + 0.7152 * lin(Math.round(g))
                + 0.0722 * lin(Math.round(b));
    }

    /**
     * Alpha fade bawah hero artis pada fraksi tinggi bitmap,
     * stop yang sama persis dengan Img.fadeBottom lama
     * (endFraction=1, bukan shortFade album).
     */
    private static float heroFadeAlpha(float yFrac) {
        float[] ys = {0f, 0.30f, 0.48f, 0.62f, 0.74f, 0.86f,
                0.92f, 0.97f, 1f};
        float[] as = {1f, 1f, 0xE6 / 255f, 0xB3 / 255f,
                0x80 / 255f, 0x4D / 255f, 0x26 / 255f,
                0x0D / 255f, 0f};
        if (yFrac <= ys[0]) return as[0];
        for (int i = 1; i < ys.length; i++) {
            if (yFrac <= ys[i]) {
                float t = (yFrac - ys[i - 1])
                        / (ys[i] - ys[i - 1]);
                return as[i - 1] + (as[i] - as[i - 1]) * t;
            }
        }
        return 0f;
    }

    /**
     * v1.29.3: alpha fade hero artis yang sama persis
     * nilainya di tiap stop heroFadeAlpha (lebur foto
     * cover diam), tapi interpolasi antar-stop kubik
     * monoton Fritsch-Carlson, bukan lurus. Kemiringan
     * kurva kontinu di tiap stop, jadi tidak ada
     * patahan kemiringan yang terbaca sebagai garis
     * mendatar di atas video; alpha tidak pernah naik
     * lagi (monoton turun) dan menyimpang dari kurva
     * lurus lama paling jauh ~0,02 alpha.
     */
    private static float heroFadeAlphaSmooth(float yFrac) {
        float[] ys = {0f, 0.30f, 0.48f, 0.62f, 0.74f, 0.86f,
                0.92f, 0.97f, 1f};
        float[] as = {1f, 1f, 0xE6 / 255f, 0xB3 / 255f,
                0x80 / 255f, 0x4D / 255f, 0x26 / 255f,
                0x0D / 255f, 0f};
        int last = ys.length - 1;
        if (yFrac <= ys[0]) return as[0];
        if (yFrac >= ys[last]) return as[last];
        float[] d = new float[last];
        for (int i = 0; i < last; i++) {
            d[i] = (as[i + 1] - as[i]) / (ys[i + 1] - ys[i]);
        }
        float[] m = new float[ys.length];
        m[0] = d[0];
        m[last] = d[last - 1];
        for (int i = 1; i < last; i++) {
            m[i] = (d[i - 1] + d[i]) / 2f;
        }
        for (int i = 0; i < last; i++) {
            if (d[i] == 0f) {
                m[i] = 0f;
                m[i + 1] = 0f;
            } else {
                float alpha = m[i] / d[i];
                float beta = m[i + 1] / d[i];
                float s = alpha * alpha + beta * beta;
                if (s > 9f) {
                    float tau = 3f / (float) Math.sqrt(s);
                    m[i] = tau * alpha * d[i];
                    m[i + 1] = tau * beta * d[i];
                }
            }
        }
        for (int i = 0; i < last; i++) {
            if (yFrac <= ys[i + 1]) {
                float hseg = ys[i + 1] - ys[i];
                float t = (yFrac - ys[i]) / hseg;
                float t2 = t * t, t3 = t2 * t;
                float h00 = 2f * t3 - 3f * t2 + 1f;
                float h10 = t3 - 2f * t2 + t;
                float h01 = -2f * t3 + 3f * t2;
                float h11 = t3 - t2;
                float a = h00 * as[i] + h10 * hseg * m[i]
                        + h01 * as[i + 1]
                        + h11 * hseg * m[i + 1];
                return Math.max(0f, Math.min(1f, a));
            }
        }
        return 0f;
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
                    coverOverlayColors(),
                    heroAlbum ? 0.92f : 0.58f));
            return;
        }
        int base = dynamicAccent != 0 && heroFadeColor != 0
                ? heroFadeColor : p.bg;
        heroFade.setBackground(Ui.meltFade(base, heroFadeEdge,
                heroAlbum ? 0.92f : 0.58f));
    }


    /** v1.29.4 (Denny): foto cover artis dua sumber,
     *  Apple Music dulu, YouTube Music cadangan. Foto
     *  diam tetap tampil walau toggle video artis mati.
     *  Latar/Putar/backdrop lebur diturunkan dari foto
     *  terpilih lewat loadHeroBitmaps yang sama. */
    private void loadArtistPhoto(String title, String ytmCover) {
        if (title == null || title.isEmpty()) return;
        // Judul bukti: lagu utama + rilisan/lagu rak milik
        // artis ini (rak artis lain/playlist tidak ikut).
        List<String> titles = new ArrayList<>();
        for (Api.Item song : originalSongs) {
            if (!nz(song.title).isEmpty()) titles.add(song.title);
            if (!nz(song.album).isEmpty()) titles.add(song.album);
        }
        if (detail != null && detail.shelves != null) {
            for (Api.Section shelf : detail.shelves) {
                if (shelf == null || shelf.items == null) continue;
                for (Api.Item it : shelf.items) {
                    if (it == null) continue;
                    String kind = nz(it.kind);
                    boolean release = "album".equals(kind)
                            || "single".equals(kind)
                            || "ep".equals(kind);
                    boolean ownSong = "song".equals(kind)
                            && title.equalsIgnoreCase(
                                    nz(it.artist).trim());
                    if (!release && !ownSong) continue;
                    if (release && !nz(it.artist).trim().isEmpty()
                            && !title.equalsIgnoreCase(
                                    nz(it.artist).trim())) {
                        continue;
                    }
                    if (!nz(it.title).isEmpty()) {
                        titles.add(it.title);
                    }
                    if (!nz(it.album).isEmpty()) {
                        titles.add(it.album);
                    }
                }
            }
        }
        if (title.equals(artistPhotoRequestedFor)) {
            // Selesai: pakai hasil yang sudah ada, jangan
            // cari lagi (termasuk artis tanpa foto Apple).
            // Sedang diminta dengan bukti: tunggu callback
            // yang sama, render berulang tidak menembak
            // pencarian baru. Sedang diminta tanpa bukti
            // lalu bukti tiba: naikkan ke pencarian
            // berbukti di bawah (v1.29.7).
            if (artistPhotoState == 2
                    || (artistPhotoState == 1
                            && (artistPhotoHadProof
                                    || titles.isEmpty()))) {
                if (!artistPhotoUrl.isEmpty()) {
                    requestArtistNewestPhoto(
                            artistPhotoUrl);
                } else if (artistPhotoState == 2) {
                    // Apple terbukti kosong: foto lama
                    // HD adalah foto final, video boleh
                    // langsung sesudahnya.
                    artistNewestFinal = true;
                    flushPendingArtistMotion(false);
                }
                return;
            }
        }
        // v1.29.7: render awal tanpa lagu tidak lagi
        // mengunci dedupe (Lady Gaga/Beyonce/DJ Emps:
        // foto Apple tidak pernah dicari). Begitu judul
        // bukti tiba, pencarian foto dicoba lagi; bagian
        // video tidak diubah sama sekali.
        // v1.29.8: callback tidak lagi diikat loadGen.
        // Buka lagi dari snapshot: render snapshot
        // memulai pencarian berbukti, lalu load()
        // menaikkan loadGen untuk data segar dan
        // callback foto dibuang sebagai hasil lama;
        // dedupe lalu mengunci foto lama. Sekarang
        // callback hanya dibuang bila artis berganti
        // atau permintaan yang lebih baru menggantikannya.
        if (!title.equals(artistPhotoRequestedFor)) {
            artistPhotoUrl = "";
        }
        artistPhotoRequestedFor = title;
        artistPhotoHadProof = !titles.isEmpty();
        artistPhotoState = 1;
        final int seq = ++artistPhotoSeq;
        final long cacheGen = AppleArt.cacheGeneration();
        AppleArt.artistPhotoUrl(this, title, titles, url -> {
            if (destroyed || seq != artistPhotoSeq
                    || cacheGen != AppleArt.cacheGeneration()
                    || !pageIsArtist
                    || !title.equals(artistPhotoRequestedFor)) {
                return;
            }
            // Selesai hanya bila permintaan ini berbukti;
            // hasil tanpa bukti bukan keputusan akhir,
            // pencarian dicoba lagi begitu bukti tiba.
            artistPhotoState = artistPhotoHadProof ? 2 : 0;
            if (url == null || url.isEmpty()) {
                if (artistPhotoHadProof) {
                    artistPhotoUrl = "";
                    artistNewestFinal = true;
                    flushPendingArtistMotion(false);
                }
                return;
            }
            artistPhotoUrl = url;
            requestArtistNewestPhoto(url);
        });
    }

    /** v1.29.4: latar halaman artis mengikuti video
     *  yang sedang tampil. Frame TextureView disampel
     *  kecil berkala (bukan tiap frame), diblur di luar
     *  main thread, lalu crossfade 700ms di bgBlurNext
     *  dan replika backdrop overlay lebur bersamaan,
     *  jadi tidak kedip dan tidak ada garis sambungan.
     *  Perubahan warna kecil dilewati. */
    private void scheduleArtistBackdropSample(long delayMs) {
        if (!pageIsArtist || destroyed || !resumed
                || heroMotionPlayer == null) return;
        if (artistBackdropSampling) return;
        artistBackdropSampling = true;
        mainHandler.postDelayed(artistBackdropSample, delayMs);
    }

    private void sampleArtistVideoBackdrop() {
        if (!pageIsArtist || destroyed || !resumed
                || offlineBlocked || heroMotionPlayer == null
                || heroMotion == null || !heroMotion.isAvailable()
                || heroMotion.getAlpha() < 0.5f) {
            return;
        }
        Bitmap frame;
        try {
            frame = heroMotion.getBitmap(96, 96);
        } catch (Throwable t) {
            frame = null;
        }
        if (frame == null) {
            scheduleArtistBackdropSample(1200);
            return;
        }
        final Bitmap sample = frame;
        Ui.io(() -> {
            int avg = dominantColor(sample);
            float seamF = (float) getResources()
                    .getDisplayMetrics().widthPixels
                    / Math.max(1, getResources()
                            .getDisplayMetrics().heightPixels);
            Bitmap blurred = Img.blurBg(sample, seamF * 1.1f,
                    1.08f, 0.97f);
            sample.recycle();
            Ui.main(() -> {
                if (destroyed || !resumed || !pageIsArtist
                        || heroMotionPlayer == null
                        || blurred == null) {
                    scheduleArtistBackdropSample(1200);
                    return;
                }
                int prevAvg = artistBackdropAvg;
                int diff = prevAvg == 0 ? 999
                        : Math.abs(Color.red(avg)
                                - Color.red(prevAvg))
                        + Math.abs(Color.green(avg)
                                - Color.green(prevAvg))
                        + Math.abs(Color.blue(avg)
                                - Color.blue(prevAvg));
                if (!artistVideoBackdropActive || diff >= 18) {
                    artistBackdropAvg = avg;
                    crossfadeArtistBackdrop(blurred);
                }
                scheduleArtistBackdropSample(900);
            });
        });
    }

    /** v1.29.6: sumber latar untuk diagnostik video
     *  cover artis; dicatat hanya saat sumber berganti
     *  supaya sampling berkala tidak menulis terus. */
    private void recordArtistBgDiag(String source) {
        if (!pageIsArtist || artistPhotoRequestedFor.isEmpty()
                || source.equals(artistBgDiagSource)) return;
        artistBgDiagSource = source;
        AppleArt.recordArtistDiag(this,
                artistPhotoRequestedFor, "bg",
                "Latar: sumber=" + source
                + " | waktu=" + new java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss z", java.util.Locale.ROOT)
                .format(new java.util.Date()));
    }

    private void crossfadeArtistBackdrop(Bitmap blurred) {
        if (blurred == null || blurred.isRecycled()) return;
        artistVideoBackdropActive = true;
        recordArtistBgDiag("frame video artis yang jalan");
        refreshDetailFrosted();
        mainHandler.postDelayed(this::refreshDetailFrosted, 750);
        heroBackdropPrev = heroBackdrop;
        heroBackdrop = blurred;
        heroBackdropBlendAt = System.currentTimeMillis();
        if (artistMotionFade != null) {
            artistMotionFade.invalidate();
        }
        if (bgBlurNext != null) {
            bgBlurNext.animate().cancel();
            bgBlurNext.setImageBitmap(blurred);
            bgBlurNext.setAlpha(0f);
            bgBlurNext.animate().alpha(1f).setDuration(700)
                    .withEndAction(() -> {
                        if (bgBlur != null) {
                            bgBlur.animate().cancel();
                            bgBlur.setImageBitmap(blurred);
                            bgBlur.setAlpha(1f);
                        }
                        bgBlurNext.setAlpha(0f);
                    }).start();
        } else if (bgBlur != null) {
            bgBlur.setImageBitmap(blurred);
            bgBlur.setAlpha(1f);
        }
    }

    private void restorePhotoBackdrop() {
        mainHandler.removeCallbacks(artistBackdropSample);
        artistBackdropSampling = false;
        if (!artistVideoBackdropActive) return;
        artistVideoBackdropActive = false;
        recordArtistBgDiag(artistPhotoUrl.isEmpty()
                ? "foto YouTube Music"
                : "foto Apple Music terpilih");
        refreshDetailFrosted();
        mainHandler.postDelayed(this::refreshDetailFrosted, 550);
        artistBackdropAvg = 0;
        if (heroBackdropPhoto != null
                && !heroBackdropPhoto.isRecycled()) {
            Bitmap photo = heroBackdropPhoto;
            heroBackdropPrev = heroBackdrop;
            heroBackdrop = photo;
            heroBackdropBlendAt = System.currentTimeMillis();
            if (artistMotionFade != null) {
                artistMotionFade.invalidate();
            }
            if (bgBlurNext != null) {
                bgBlurNext.animate().cancel();
                bgBlurNext.setImageBitmap(photo);
                bgBlurNext.setAlpha(0f);
                bgBlurNext.animate().alpha(1f).setDuration(500)
                        .withEndAction(() -> {
                            if (bgBlur != null) {
                                bgBlur.animate().cancel();
                                bgBlur.setImageBitmap(photo);
                                bgBlur.setAlpha(1f);
                            }
                            bgBlurNext.setAlpha(0f);
                        }).start();
            }
        }
    }

    private void loadArtistMotion(String title) {
        // Halaman artis tidak memakai args cover
        // bergerak album; args basi tidak boleh
        // memulai video album di atas hero artis
        // saat onResume.
        heroMotionArgs = null;
        final String key = "artist|" + nz(title).trim()
                .toLowerCase(java.util.Locale.ROOT);
        List<String> titles = new ArrayList<>();
        for (Api.Item song : originalSongs) {
            if (!nz(song.title).isEmpty()) titles.add(song.title);
            if (!nz(song.album).isEmpty()) titles.add(song.album);
        }
        if (key.equals(heroMotionFor)
                && heroMotionPlayer != null
                && !heroMotionPath.isEmpty()
                && resumed && !destroyed && !offlineBlocked) {
            attachHeroSurfaceListener();
            if (heroMotion != null) {
                heroMotion.setAlpha(1f);
                reattachRetainedHeroSurfaceTexture();
                if (heroMotion.isAvailable()
                        && heroMotionRecovery == null) {
                    attachHeroSurface(heroMotionPlayer);
                }
            }
            if (artistMotionFade != null) {
                artistMotionFade.setAlpha(1f);
            }
            return;
        }
        // Beta v1.29.31: dedupe hanya untuk permintaan
        // berbukti (atau bukti memang belum ada).
        // Permintaan pertama tanpa judul bukti --
        // render memuat sesudah hapus cache, snapshot
        // halaman ikut hilang -- dijawab kosong oleh
        // AppleArt; render final berbukti harus naik
        // jadi permintaan baru, bukan ter-dedupe lalu
        // ditinggal callback kosong permintaan pertama.
        if (key.equals(heroMotionRequestedKey)
                && key.equals(heroMotionFor)
                && (artistMotionHadProof || titles.isEmpty())
                && resumed && !destroyed && !offlineBlocked) {
            attachHeroSurfaceListener();
            flushPendingArtistMotion(false);
            return;
        }
        stopHeroMotion();
        if (!resumed || destroyed || offlineBlocked) return;
        heroMotionFor = key;
        heroMotionRequestedKey = key;
        artistMotionHadProof = !titles.isEmpty();
        final int seq = ++artistMotionSeq;
        final long cacheGen = AppleArt.cacheGeneration();
        AppleArt.artistMotionFile(this, title, titles, path -> {
            // Callback permintaan yang sudah digantikan
            // (bukti tiba / hapus cache / hero dibangun
            // ulang) tidak boleh membersihkan kunci
            // permintaan kini atau memasang file video
            // dari cache yang sudah dihapus.
            if (seq != artistMotionSeq
                    || cacheGen != AppleArt.cacheGeneration()) {
                return;
            }
            if (path.isEmpty()
                    && key.equals(heroMotionRequestedKey)) {
                heroMotionRequestedKey = "";
                artistMotionHadProof = false;
            }
            if (destroyed || !resumed || path.isEmpty()
                    || !key.equals(heroMotionFor)
                    || heroMotion == null) return;
            // Urutan v1.29.24: video menunggu foto
            // lama HD lalu foto terbaru tampil, baru
            // langsung berubah. Batas tunggu 2,5 detik
            // supaya lookup foto lambat tidak menahan
            // video terus-menerus.
            if (!(artistOldShown
                    && (artistNewestShown
                            || artistNewestFinal))) {
                pendingArtistMotionPath = path;
                pendingArtistMotionKey = key;
                mainHandler.removeCallbacks(
                        pendingArtistMotionTimeout);
                mainHandler.postDelayed(
                        pendingArtistMotionTimeout, 2500L);
                return;
            }
            startArtistMotion(path, key);
        });
    }

    private void startArtistMotion(String path, String key) {
        if (destroyed || !resumed || path == null
                || path.isEmpty() || heroMotion == null) {
            return;
        }
        if (heroMotionPlayer != null
                && path.equals(heroMotionPath)) {
            attachHeroSurfaceListener();
            reattachRetainedHeroSurfaceTexture();
            if (heroMotionRecovery == null) {
                attachHeroSurface(heroMotionPlayer);
            }
            return;
        }
        if (heroMotionPlayer != null) stopHeroMotion();
        heroMotionFor = key;
        heroMotionRequestedKey = key;
        heroMotionPath = path;
        heroMotionErrorRetries = 0;
        try {
            heroMotionPlayer = new MediaPlayer();
            attachHeroSurfaceListener();
            prepareHeroMotionPlayer(
                    heroMotionPlayer, path, key);
        } catch (Throwable t) {
            stopHeroMotion();
        }
    }

    private void loadHeroMotion(String album, String artist,
                                String firstTrack, String meta) {
        heroMotionArgs = new String[]{nz(album), nz(artist),
                nz(firstTrack), nz(meta)};
        final String signature = nz(album) + "\u0001"
                + nz(artist) + "\u0001" + nz(firstTrack)
                + "\u0001" + nz(meta);
        // v1.27 (Denny): identitas stabil halaman ini
        // album+artis saja. Meta/lagu pertama berubah
        // antar render progresif (kosong -> lengkap);
        // memasukkannya ke key menghentikan dan
        // memulai ulang video cover berkali-kali
        // (kedip stop-nyala). Meta tetap dikirim ke
        // pencarian exact-release di bawah.
        final String key = nz(album).trim().toLowerCase(
                java.util.Locale.ROOT) + "|"
                + nz(artist).trim().toLowerCase(
                        java.util.Locale.ROOT) + "|"
                + detailExplicitState;
        // Render progresif rilisan persis yang sama:
        // player cover bergerak yang sedang jalan tidak
        // dihentikan/di-restart, surface dipindah ke
        // TextureView hero baru saja.
        if (key.equals(heroMotionFor)
                && heroMotionPlayer != null
                && !heroMotionPath.isEmpty()
                && resumed && !destroyed && !offlineBlocked) {
            attachHeroSurfaceListener();
            if (heroMotion != null) {
                heroMotion.setAlpha(1f);
                reattachRetainedHeroSurfaceTexture();
                if (heroMotion.isAvailable()
                        && heroMotionRecovery == null) {
                    attachHeroSurface(heroMotionPlayer);
                }
            }
            if (heroFade != null && heroAlbum) {
                heroFade.setAlpha(1f);
            }
            return;
        }
        if (key.equals(heroMotionRequestedKey)
                && key.equals(heroMotionFor)
                && resumed && !destroyed && !offlineBlocked) {
            // Lookup masih berjalan. Bila render ini
            // membawa meta/lagu pertama lebih lengkap,
            // tandai satu retry sesudah callback kosong;
            // signature yang sudah dicoba tidak diulang
            // (anti loop A->B->A).
            if (!signature.equals(
                    heroMotionAttemptedSignature)
                    && !heroMotionTriedSignatures
                            .contains(signature)) {
                heroMotionRetryPending = true;
            }
            attachHeroSurfaceListener();
            return;
        }
        stopHeroMotion();
        if (!resumed || destroyed || offlineBlocked) return;
        heroMotionFor = key;
        heroMotionRequestedKey = key;
        heroMotionAttemptedSignature = signature;
        heroMotionTriedSignatures.add(signature);
        heroMotionRetryPending = false;
        AppleArt.motionFileForAlbum(this, album, artist,
                firstTrack, meta, detailExplicitState,
                detailCoverUrl,
                firstMpre(nz(item.albumId),
                        nz(item.browseId),
                        detail == null ? ""
                                : nz(detail.browseId),
                        originalSongs.isEmpty() ? ""
                                : nz(originalSongs.get(0)
                                        .albumId)), path -> {
            if (!path.isEmpty()) {
                heroMotionRetryPending = false;
            }
            if (path.isEmpty()
                    && key.equals(heroMotionRequestedKey)) {
                heroMotionRequestedKey = "";
                // Meta lengkap datang selagi lookup awal
                // berjalan dan ini render terakhir: coba
                // sekali lagi sekarang dengan args terbaru,
                // bukan menunggu render/resume berikutnya.
                if (heroMotionRetryPending
                        && heroMotionArgs != null
                        && resumed && !destroyed
                        && !offlineBlocked
                        && key.equals(heroMotionFor)) {
                    heroMotionRetryPending = false;
                    heroMotionFor = "";
                    loadHeroMotion(heroMotionArgs[0],
                            heroMotionArgs[1],
                            heroMotionArgs[2],
                            heroMotionArgs[3]);
                    return;
                }
            }
            if (destroyed || !resumed || path.isEmpty()
                    || !key.equals(heroMotionFor)
                    || heroMotion == null) return;
            if (heroMotionPlayer != null
                    && path.equals(heroMotionPath)) {
                attachHeroSurfaceListener();
                reattachRetainedHeroSurfaceTexture();
                if (heroMotionRecovery == null) {
                    attachHeroSurface(heroMotionPlayer);
                }
                return;
            }
            if (heroMotionPlayer != null) stopHeroMotion();
            heroMotionPath = path;
            heroMotionErrorRetries = 0;
            try {
                heroMotionPlayer = new MediaPlayer();
                attachHeroSurfaceListener();
                prepareHeroMotionPlayer(
                        heroMotionPlayer, path, key);
            } catch (Throwable t) {
                stopHeroMotion();
            }
        });
    }

    /** Siapkan (ulang) player cover bergerak untuk file
     *  yang sama. Dipakai pembuatan awal dan pemulihan
     *  error surface sesaat: sesudah onError MediaPlayer
     *  wajib reset() dulu, jadi player/path yang sama
     *  disiapkan lagi, bukan dibuang lalu lookup ulang. */
    private void prepareHeroMotionPlayer(MediaPlayer mp,
                                         String path,
                                         String key) {
        mp.setVolume(0f, 0f);
        mp.setLooping(true);
        mp.setOnPreparedListener(prepared -> {
            if (prepared != heroMotionPlayer) return;
            if (destroyed || !resumed
                    || !key.equals(heroMotionFor)
                    || !path.equals(heroMotionPath)) {
                stopHeroMotion();
                return;
            }
            heroMotionErrorRetries = 0;
            reattachRetainedHeroSurfaceTexture();
            attachHeroSurface(prepared);
            try { prepared.start(); } catch (Throwable ignored) {}
            if (heroMotion != null) {
                heroMotion.animate().alpha(1f)
                        .setDuration(500).start();
            }
            if (heroFade != null && heroAlbum) {
                heroFade.animate().alpha(1f)
                        .setDuration(500).start();
            }
            if (artistMotionFade != null && pageIsArtist) {
                artistMotionFade.animate().alpha(1f)
                        .setDuration(500).start();
            }
            if (pageIsArtist) {
                scheduleArtistBackdropSample(120);
            }
        });
        mp.setOnErrorListener((errored, what, extra) -> {
            if (errored != heroMotionPlayer) return true;
            // Error sesaat (surface dilepas/dipindah di
            // tengah jalan) tidak menghapus cache motion
            // yang sah dan tidak membuang player: lepas
            // surface basi, lalu reset+prepare file yang
            // sama maksimal dua kali. Gagal terus = berhenti
            // ke cover diam seperti sebelumnya.
            if (destroyed || !resumed || heroMotionStopping
                    || offlineBlocked
                    || !key.equals(heroMotionFor)
                    || !path.equals(heroMotionPath)
                    || heroMotionErrorRetries >= 2) {
                stopHeroMotion();
                return true;
            }
            heroMotionErrorRetries++;
            try { errored.setSurface(null); }
            catch (Throwable ignored) {}
            releaseHeroSurface();
            if (heroMotionRecovery != null) {
                mainHandler.removeCallbacks(
                        heroMotionRecovery);
            }
            final Runnable recovery = () -> {
                heroMotionRecovery = null;
                if (destroyed || !resumed
                        || heroMotionStopping
                        || offlineBlocked
                        || errored != heroMotionPlayer
                        || !key.equals(heroMotionFor)
                        || !path.equals(heroMotionPath)) {
                    return;
                }
                try {
                    errored.reset();
                    reattachRetainedHeroSurfaceTexture();
                    prepareHeroMotionPlayer(errored, path, key);
                } catch (Throwable t) {
                    stopHeroMotion();
                }
            };
            heroMotionRecovery = recovery;
            mainHandler.postDelayed(recovery,
                    300L * heroMotionErrorRetries);
            return true;
        });
        try {
            mp.setDataSource(path);
        } catch (Throwable t) {
            stopHeroMotion();
            return;
        }
        mp.prepareAsync();
    }

    private boolean heroSurfaceListenerAttached = false;

    private void attachHeroSurfaceListener() {
        if (heroMotion == null || heroSurfaceListenerAttached) {
            return;
        }
        heroSurfaceListenerAttached = true;
        heroMotion.setSurfaceTextureListener(
                new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(
                    SurfaceTexture st, int w, int h) {
                // Surface baru menggantikan yang lama yang
                // sempat kita miliki: yang lama dilepas di
                // sini supaya tidak bocor.
                if (heroSurfaceTextureOwned
                        && heroMotionSurfaceTexture != null
                        && heroMotionSurfaceTexture != st) {
                    try { heroMotionSurfaceTexture.release(); }
                    catch (Throwable ignored) {}
                }
                heroMotionSurfaceTexture = st;
                heroSurfaceTextureOwned = false;
                if (heroMotionPlayer != null && resumed
                        && !heroMotionStopping
                        && heroMotionRecovery == null) {
                    attachHeroSurface(heroMotionPlayer);
                    try { heroMotionPlayer.start(); }
                    catch (Throwable ignored) {}
                }
            }
            @Override public void onSurfaceTextureSizeChanged(
                    SurfaceTexture st, int w, int h) {
                if (heroMotionPlayer != null && resumed
                        && !heroMotionStopping
                        && heroMotionRecovery == null) {
                    attachHeroSurface(heroMotionPlayer);
                }
            }
            @Override public boolean
                    onSurfaceTextureDestroyed(
                            SurfaceTexture st) {
                if (heroMotionPlayer != null && resumed
                        && !destroyed && !heroMotionStopping
                        && !offlineBlocked) {
                    // Hero/TextureView sedang dipindah, bukan
                    // berhenti: player dipertahankan, output
                    // dilepas dari surface basi dengan
                    // setSurface(null), dan SurfaceTexture
                    // diambil alih (return false) untuk
                    // dipasang lagi saat reattach. Melepasnya
                    // di sini (perilaku lama) membuat decoder
                    // menulis ke surface mati -> error ->
                    // player dibuang -> cover diam.
                    heroMotionSurfaceTexture = st;
                    heroSurfaceTextureOwned = true;
                    try {
                        heroMotionPlayer.setSurface(null);
                    } catch (Throwable ignored) {}
                    releaseHeroSurface();
                    return false;
                }
                if (heroMotionSurfaceTexture == st) {
                    heroMotionSurfaceTexture = null;
                    heroSurfaceTextureOwned = false;
                }
                releaseHeroSurface();
                return true;
            }
            @Override public void onSurfaceTextureUpdated(
                    SurfaceTexture st) {
                // Frame benar-benar tampil: hitungan error
                // sesaat tidak menumpuk selamanya.
                if (heroMotionErrorRetries != 0
                        && heroMotionRecovery == null) {
                    heroMotionErrorRetries = 0;
                }
            }
        });
    }

    /** Pasang lagi SurfaceTexture yang kita miliki sesudah
     *  TextureView dipindah ke hero lain. Hanya bila
     *  TextureView belum punya surface sendiri. */
    private void reattachRetainedHeroSurfaceTexture() {
        if (heroMotion == null || !heroSurfaceTextureOwned
                || heroMotionSurfaceTexture == null) {
            return;
        }
        try {
            if (heroMotion.getSurfaceTexture() == null) {
                heroMotion.setSurfaceTexture(
                        heroMotionSurfaceTexture);
                // Kepemilikan kembali ke TextureView;
                // onSurfaceTextureAvailable juga menegaskan
                // ini dan memasang player lagi.
                heroSurfaceTextureOwned = false;
            }
        } catch (Throwable ignored) {}
    }

    private void attachHeroSurface(MediaPlayer mp) {
        if (mp == null || heroMotion == null
                || !heroMotion.isAvailable()) return;
        try {
            SurfaceTexture st = heroMotion.getSurfaceTexture();
            if (st == null) return;
            if (heroMotionSurface != null
                    && heroMotionSurfaceTexture == st
                    && heroMotionSurface.isValid()) {
                // Surface yang sama: jangan release/buat
                // ulang tiap render progresif, itu sendiri
                // sumber kedip/error.
                mp.setSurface(heroMotionSurface);
                return;
            }
            Surface next = new Surface(st);
            mp.setSurface(next);
            Surface old = heroMotionSurface;
            heroMotionSurface = next;
            heroMotionSurfaceTexture = st;
            heroSurfaceTextureOwned = false;
            if (old != null) {
                try { old.release(); }
                catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
            // Surface sesaat belum siap bukan alasan
            // membuang player; available/sizeChanged
            // berikutnya memasangnya lagi.
        }
    }

    /** Lepas wrapper Surface saja; SurfaceTexture-nya
     *  milik TextureView (atau kita, bila owned) dan
     *  ditangani terpisah. */
    private void releaseHeroSurface() {
        if (heroMotionSurface != null) {
            try { heroMotionSurface.release(); }
            catch (Throwable ignored) {}
            heroMotionSurface = null;
        }
    }

    private void stopHeroMotion() {
        restorePhotoBackdrop();
        heroMotionStopping = true;
        if (heroMotionRecovery != null) {
            mainHandler.removeCallbacks(heroMotionRecovery);
            heroMotionRecovery = null;
        }
        heroMotionErrorRetries = 0;
        if (heroMotion != null) {
            heroMotion.animate().cancel();
            heroMotion.setAlpha(0f);
        }
        if (heroFade != null && heroAlbum && !heroLongMelt) {
            heroFade.animate().cancel();
            heroFade.setAlpha(0f);
        }
        if (artistMotionFade != null) {
            artistMotionFade.animate().cancel();
            artistMotionFade.setAlpha(0f);
        }
        if (heroMotionPlayer != null) {
            // Lepas output dulu sebelum release supaya
            // decoder tidak menulis ke surface yang sedang
            // dihancurkan.
            try { heroMotionPlayer.setSurface(null); }
            catch (Throwable ignored) {}
            try { heroMotionPlayer.release(); }
            catch (Throwable ignored) {}
            heroMotionPlayer = null;
        }
        releaseHeroSurface();
        if (heroSurfaceTextureOwned
                && heroMotionSurfaceTexture != null) {
            // Kita yang mengambil alih saat destroyed dan
            // sekarang benar-benar berhenti: wajib release
            // sendiri. Bila TextureView ternyata sudah
            // memilikinya lagi, jangan disentuh.
            if (heroMotion == null
                    || heroMotion.getSurfaceTexture()
                            != heroMotionSurfaceTexture) {
                try { heroMotionSurfaceTexture.release(); }
                catch (Throwable ignored) {}
            }
            heroMotionSurfaceTexture = null;
            heroSurfaceTextureOwned = false;
        }
        heroMotionPath = "";
        heroMotionRequestedKey = "";
        heroMotionRetryPending = false;
        heroMotionStopping = false;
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
        Ui.a11y(shuffle, "Acak", null);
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
        final FrameLayout save = makeSaveButton(p, isArtist);
        // v1.7.6 (Denny): tombol unduh di halaman ALBUM/EP/
        // Single dihapus; unduh lagu tetap dari popup lagu.
        // Identitas satu sumber: EP/Single-as-playlist juga
        // tanpa unduh-semua, jalur masuk mana pun.
        if (!isArtist && !pageIsAlbum) {
            FrameLayout dl = makeDownloadButton(p);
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


    /** v1.27.9 (mock Denny): semua halaman podcast
     *  tombol simbol saja satu baris berjarak:
     *  +, Acak, Putar, Unduh lingkaran 52dp jarak 24dp
     *  (v1.27.10: + paling kiri, Acak/Putar di tengah),
     *  tanpa
     *  label terlihat. Fungsi dan label aksesibilitas
     *  sama; album/playlist/artis tidak berubah. */
    private View podcastPlayRow(Ui.P p) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 20));
        FrameLayout shuffle = new FrameLayout(this);
        GradientDrawable shuffleBg = new GradientDrawable();
        shuffleBg.setShape(GradientDrawable.OVAL);
        shuffleBg.setColor(p.surface2);
        shuffle.setBackground(shuffleBg);
        shuffle.addView(new ShuffleIcon(this, Ui.ACCENT),
                Ui.centered(Ui.dp(this, 24), Ui.dp(this, 24)));
        Ui.a11y(shuffle, "Acak", null);
        shuffle.setOnClickListener(v -> {
            List<Api.Item> list = new ArrayList<>(displayedSongs);
            Collections.shuffle(list, new Random());
            playItems(list, 0);
        });
        FrameLayout save = makeSaveButton(p, false);
        row.addView(save, new LinearLayout.LayoutParams(
                Ui.dp(this, 52), Ui.dp(this, 52)));
        LinearLayout.LayoutParams shuffleLp =
                new LinearLayout.LayoutParams(
                        Ui.dp(this, 52), Ui.dp(this, 52));
        shuffleLp.leftMargin = Ui.dp(this, 24);
        row.addView(shuffle, shuffleLp);
        FrameLayout play = new FrameLayout(this);
        GradientDrawable playBg = new GradientDrawable();
        playBg.setShape(GradientDrawable.OVAL);
        playBg.setColor(p.text);
        play.setBackground(playBg);
        Ui.IconView playIcon = new Ui.IconView(this,
                Ui.IconView.PLAY);
        playIcon.setIconColor(p.bg);
        play.addView(playIcon, Ui.centered(Ui.dp(this, 24),
                Ui.dp(this, 24)));
        Ui.a11y(play, "Putar", null);
        play.setOnClickListener(v -> playItems(displayedSongs, 0));
        LinearLayout.LayoutParams playLp =
                new LinearLayout.LayoutParams(
                        Ui.dp(this, 52), Ui.dp(this, 52));
        playLp.leftMargin = Ui.dp(this, 24);
        row.addView(play, playLp);
        FrameLayout dl = makeDownloadButton(p);
        LinearLayout.LayoutParams dlLp =
                new LinearLayout.LayoutParams(
                        Ui.dp(this, 52), Ui.dp(this, 52));
        dlLp.leftMargin = Ui.dp(this, 24);
        row.addView(dl, dlLp);
        return row;
    }

    /** Baris Simpan + Unduh untuk playlist/podcast (Acak/
     *  Putar oval di atasnya tidak diubah). */
    private View saveDownloadRow(Ui.P p) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20),
                Ui.dp(this, 16));
        FrameLayout save = makeSaveButton(p, false);
        row.addView(save, new LinearLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56)));
        FrameLayout dl = makeDownloadButton(p);
        LinearLayout.LayoutParams dlLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56));
        dlLp.leftMargin = Ui.dp(this, 16);
        row.addView(dl, dlLp);
        return row;
    }

    private String pageWhat(boolean isArtist) {
        if (isArtist) return "artis";
        if (pageIsPodcast) return "podcast";
        if (pageIsPlaylist) return "playlist";
        return "album";
    }

    /** Tombol Simpan/Berlangganan: busy guard + generasi,
     *  rollback keadaan bila mutasi gagal, podcast tidak
     *  jatuh ke mutasi album. */
    private FrameLayout makeSaveButton(Ui.P p, boolean isArtist) {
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
            String what = pageWhat(isArtist);
            Ui.a11y(save, saveState[0]
                    ? (isArtist
                            ? "Berlangganan, ketuk untuk berhenti "
                                    + "berlangganan artis ini"
                            : "Tersimpan, ketuk untuk menghapus "
                                    + what + " dari simpanan")
                    : (isArtist ? "Berlangganan artis ini"
                            : "Simpan " + what), saveState[0]);
        };
        save.addView(saveIcon,
                Ui.centered(Ui.dp(this, 24), Ui.dp(this, 24)));
        paintSave.run();
        save.setOnClickListener(v -> {
            if (saveBusy) return;
            boolean want = !saveState[0];
            if (Auth.isLoggedIn(this)) {
                saveBusy = true;
                save.setEnabled(false);
                save.setAlpha(0.55f);
                // Optimistis, di-rollback bila server gagal.
                saveState[0] = want;
                paintSave.run();
                Ui.io(() -> {
                    Api.MutationResult r;
                    try {
                        if (isArtist) {
                            r = Api.setArtistSubscribed(item, want);
                        } else if (pageIsPlaylist || pageIsPodcast) {
                            String pid = firstNonEmpty(
                                    nz(item.playlistId),
                                    detail == null ? ""
                                            : nz(detail.likePlaylistId),
                                    nz(item.browseId));
                            r = pid.isEmpty()
                                    ? new Api.MutationResult()
                                    : Api.setPlaylistSaved(pid, want);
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
                        saveBusy = false;
                        save.setEnabled(true);
                        save.setAlpha(1f);
                        if (destroyed) return;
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
                            // Rollback: keadaan lama kembali,
                            // simpanan lokal tidak ditulis.
                            saveState[0] = !want;
                            paintSave.run();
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
        return save;
    }

    /** Unduh semua lagu halaman ini: konfirmasi jumlah,
     *  ketuk dobel tidak mengantre batch sama, bisa
     *  dibatalkan, label jujur per jenis halaman.
     *  (Fitur unduh album sekaligus yang ditolak tidak
     *  dibangun: tombol ini hanya playlist/podcast yang
     *  memang sudah ada.) */
    private FrameLayout makeDownloadButton(Ui.P p) {
        FrameLayout dl = circleBtn(p, null, null);
        Ui.IconView dlIcon = new Ui.IconView(this,
                Ui.IconView.DOWNLOAD);
        dlIcon.setIconColor(p.text);
        dl.addView(dlIcon, Ui.centered(Ui.dp(this, 24),
                Ui.dp(this, 24)));
        Ui.a11y(dl, "Unduh lagu di halaman ini", null);
        dl.setOnClickListener(v -> {
            if (downloadBusy) {
                // Ketuk lagi saat jalan = batalkan batch.
                Downloads.cancelDownloads();
                downloadBusy = false;
                dl.setAlpha(1f);
                Ui.a11y(dl, "Unduh lagu di halaman ini", null);
                toast("Unduhan dibatalkan");
                return;
            }
            List<InnerTube.Song> songs = new ArrayList<>();
            java.util.Set<String> seen = new HashSet<>();
            for (Api.Item it : originalSongs) {
                if (it != null && !nz(it.videoId).isEmpty()
                        && seen.add(it.videoId)) {
                    songs.add(it.toSong());
                }
            }
            if (songs.isEmpty()) {
                toast("Tidak ada lagu untuk diunduh");
                return;
            }
            int already = 0;
            for (InnerTube.Song song : songs) {
                if (Downloads.isDownloaded(this, song.videoId)) {
                    already++;
                }
            }
            final int todo = songs.size() - already;
            String what = pageIsPodcast ? "episode" : "lagu";
            String msg = todo <= 0
                    ? "Semua " + songs.size() + " " + what
                            + " sudah terunduh."
                    : "Unduh " + todo + " " + what + "?"
                            + (already > 0
                                    ? " (" + already
                                            + " sudah terunduh)"
                                    : "");
            new android.app.AlertDialog.Builder(this)
                    .setMessage(Lang.t(this, msg))
                    .setNegativeButton(Lang.t(this, "Batal"), null)
                    .setPositiveButton(Lang.t(this, "Unduh"),
                            (d, w) -> {
                                if (todo <= 0 || downloadBusy) return;
                                downloadBusy = true;
                                dl.setAlpha(0.55f);
                                Ui.a11y(dl,
                                        "Batalkan unduhan", null);
                                toast(pageIsPodcast
                                        ? "Mengunduh episode…"
                                        : "Mengunduh lagu…");
                                Downloads.downloadAll(this, songs,
                                        (ok, m) -> {
                                            downloadBusy = false;
                                            dl.setAlpha(1f);
                                            Ui.a11y(dl,
                                                    "Unduh lagu di "
                                                            + "halaman ini",
                                                    null);
                                            toast(m);
                                        });
                            })
                    .show();
        });
        return dl;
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
        // Kunci terikat akun (simpanan akun lama tidak
        // diwarisi akun berikutnya / anonim) dan memakai
        // semua alias identitas rilisan yang sama
        // (MPRE/OLAK/playlistId) supaya jalur masuk beda
        // tetap satu keadaan.
        // Pemilik stabil berbasis nama akun supaya Perpus
        // bisa mencocokkan simpanan lokal yang sama;
        // kunci lama (akun:akun:hash:nama) tetap dibaca.
        String owner = Auth.isLoggedIn(this)
                ? "akun-nama:" + accountName() : "lokal";
        java.util.TreeSet<String> ids = new java.util.TreeSet<>();
        for (String id : new String[]{nz(item.browseId),
                nz(item.playlistId), nz(item.albumId),
                detail == null ? "" : nz(detail.likePlaylistId),
                detail == null ? "" : nz(detail.browseId),
                detail == null ? "" : nz(detail.playlistId)}) {
            if (!id.isEmpty()) ids.add(id);
        }
        String key = ids.isEmpty()
                ? "judul:" + nz(item.title).trim()
                        .toLowerCase(Locale.ROOT)
                : String.join("|", ids);
        return owner + "\u0001" + key;
    }

    private boolean savedPage() {
        try {
            JSONObject o = new JSONObject(NativeData.getRaw(this,
                    "__saved_pages__", "{}"));
            if (o.optBoolean(savedPageKey(), false)) return true;
            // Kunci lama sebelum pemilik stabil.
            String legacy = "akun:" + accountKey()
                    + savedPageKey().substring(
                            savedPageKey().indexOf('\u0001'));
            return o.optBoolean(legacy, false);
        } catch (Throwable t) { return false; }
    }

    private void setSavedPageLocal(boolean now) {
        try {
            JSONObject o = new JSONObject(NativeData.getRaw(this,
                    "__saved_pages__", "{}"));
            o.put(savedPageKey(), now);
            NativeData.setRaw(this, "__saved_pages__", o.toString());
            // Metadata simpanan lokal disimpan supaya
            // halaman bisa dibuka lagi (bukan boolean saja).
            JSONObject meta = new JSONObject(NativeData.getRaw(this,
                    "__saved_pages_meta__", "{}"));
            if (now) {
                JSONObject m = new JSONObject();
                m.put("kind", nz(item.kind));
                m.put("browseId", nz(item.browseId));
                m.put("playlistId", nz(item.playlistId));
                m.put("albumId", nz(item.albumId));
                m.put("title", firstNonEmpty(
                        detail == null ? "" : detail.title,
                        item.title));
                m.put("subtitle", firstNonEmpty(
                        detail == null ? "" : detail.subtitle,
                        item.subtitle));
                m.put("thumbnail", firstNonEmpty(
                        detail == null ? "" : detail.thumbnail,
                        item.thumbnail));
                m.put("artist", nz(item.artist));
                m.put("artistId", nz(item.artistId));
                meta.put(savedPageKey(), m);
            } else {
                meta.remove(savedPageKey());
            }
            NativeData.setRaw(this, "__saved_pages_meta__",
                    meta.toString());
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
        // "Selengkapnya" hanya bila teks memang terpotong
        // 3 baris (diperkirakan dari panjang), target 48dp.
        if (body.length() > 180) {
            final TextView more = Ui.text(this, "Selengkapnya",
                    15, false,
                    dynamicAccent != 0 ? dynamicAccent : p.muted);
            more.setTag("dynamicAccent");
            more.setMinHeight(Ui.dp(this, 48));
            more.setGravity(Gravity.CENTER_VERTICAL);
            more.setPadding(0, Ui.dp(this, 6), 0, 0);
            Ui.a11y(more, "Selengkapnya tentang ini", false);
            final boolean[] open = {false};
            more.setOnClickListener(v -> {
                open[0] = !open[0];
                tv.setMaxLines(open[0] ? Integer.MAX_VALUE : 3);
                more.setText(open[0]
                        ? "Lebih sedikit" : "Selengkapnya");
                Ui.a11y(more, open[0]
                        ? "Lebih sedikit tentang ini"
                        : "Selengkapnya tentang ini", open[0]);
            });
            wrap.addView(more);
        } else {
            tv.setMaxLines(Integer.MAX_VALUE);
            tv.setEllipsize(null);
        }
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
        Pattern typeWord = Pattern.compile(
                "(^|[^a-z])(album|single|ep)([^a-z]|$)");
        for (Api.Section s : shelves) {
            String t = nz(s.title).toLowerCase(Locale.ROOT);
            // Kata utuh: rak "Episodes" bukan EP, "Singles"
            // tetap single, judul berisi "ep" di tengah kata
            // lain tidak dihitung.
            boolean shelfSingle = Pattern.compile(
                    "(^|[^a-z])singles?([^a-z]|$)").matcher(t).find();
            boolean shelfRelease = shelfSingle
                    || Pattern.compile("(^|[^a-z])(albums?|eps?|"
                            + "rilisan|rilis|releases?|diskografi|"
                            + "discography)([^a-z]|$)")
                            .matcher(t).find();
            if (!shelfRelease) continue;
            int pos = 0;
            for (Api.Item i : s.items) {
                pos++;
                if ("song".equals(nz(i.kind))
                        || "artist".equals(nz(i.kind))
                        || "podcast".equals(nz(i.kind))
                        || nz(i.browseId).isEmpty()) {
                    continue;
                }
                String sub = nz(i.subtitle).toLowerCase(Locale.ROOT);
                java.util.regex.Matcher tm = typeWord.matcher(sub);
                String type = tm.find() ? tm.group(2) : "";
                boolean single = "single".equals(type)
                        || (type.isEmpty() && shelfSingle);
                int year = 0;
                java.util.regex.Matcher ym = Pattern
                        .compile("(19|20)\\d{2}").matcher(nz(i.subtitle));
                if (ym.find()) year = Integer.parseInt(ym.group());
                // Tahun terbaru menang; tanpa tahun urutan
                // rak server yang menentukan (pos kecil).
                int score = year * 1000 + (single ? 20
                        : "ep".equals(type) ? 10 : 0)
                        - Math.min(pos, 999);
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
        java.util.regex.Matcher tm2 = Pattern.compile(
                "(^|[^a-z])(album|single|ep)([^a-z]|$)")
                .matcher(subLow);
        String type = tm2.find()
                ? ("ep".equals(tm2.group(2)) ? "EP"
                        : "single".equals(tm2.group(2))
                                ? "Single" : "Album")
                : "Rilisan";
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
        Ui.a11y(plus, "Buka rilisan terbaru " + nz(rel.title), null);
        Ui.ripple(plus, 999, p.dark);
        Ui.expandTouch(plus);
        Ui.IconView plusIcon = new Ui.IconView(this, Ui.IconView.PLUS);
        plusIcon.setIconColor(p.text);
        plus.addView(plusIcon,
                Ui.centered(Ui.dp(this, 16), Ui.dp(this, 16)));
        LinearLayout.LayoutParams plusLp =
                new LinearLayout.LayoutParams(
                        Ui.dp(this, 34), Ui.dp(this, 34));
        plusLp.leftMargin = Ui.dp(this, 8);
        // Denny: tombol + digeser sedikit ke kiri saja
        // (tidak dihilangkan, ukuran/ikon/klik sama);
        // meta menyusut 6dp, jarak teks-ke-tombol tetap
        // 8dp dan tombol menjauh dari tepi kanan kartu.
        plusLp.rightMargin = Ui.dp(this, 6);
        card.addView(plus, plusLp);
        Ui.a11y(card, "Rilisan terbaru, " + nz(rel.title), null);
        // Ripple kartu rilisan terbaru terpotong radius
        // kartunya (20dp, mock #3); background kaca kartu
        // tidak disentuh.
        Ui.ripple(card, 20, p.dark);
        card.setOnClickListener(v -> openItem(rel));
        card.setOnLongClickListener(v -> {
            albumMenuLong(rel);
            return true;
        });
        Ui.addLongPressA11y(card, "Menu album");
        return card;
    }

    private View playRow(Ui.P p) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(Ui.dp(this, 20), Ui.dp(this, 18),
                Ui.dp(this, 20), Ui.dp(this, 20));

        LinearLayout shuffle = bigButton(p.surface2, Ui.ACCENT,
                new ShuffleIcon(this, Ui.ACCENT), "Acak");
        Ui.a11y(shuffle, "Acak", null);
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
        Ui.a11y(play, "Putar", null);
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

    /** Playlist (mock Denny 2026-12-29): + di kiri, cari
     *  di tengah, download di kanan, satu baris. Fokus cari:
     *  tombol menyusut hilang ke samping dan kolom melebar
     *  penuh sambil naik di atas keyboard; lepas fokus
     *  berbalik halus. Podcast/album/artis tidak diubah. */
    private View playlistActionSearchRow(Ui.P p) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20),
                Ui.dp(this, 14));
        playlistSaveBtn = makeSaveButton(p, false);
        row.addView(playlistSaveBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 56), Ui.dp(this, 56)));
        View box = playlistSearchView(p);
        LinearLayout.LayoutParams boxLp =
                new LinearLayout.LayoutParams(0, Ui.dp(this, 56), 1f);
        boxLp.leftMargin = Ui.dp(this, 12);
        boxLp.rightMargin = Ui.dp(this, 12);
        row.addView(box, boxLp);
        playlistDownloadBtn = makeDownloadButton(p);
        row.addView(playlistDownloadBtn,
                new LinearLayout.LayoutParams(
                        Ui.dp(this, 56), Ui.dp(this, 56)));
        applyPlaylistSearchExpand(searchWasFocused ? 1f : 0f);
        return row;
    }

    private void applyPlaylistSearchExpand(float f) {
        playlistSearchExpand = Math.max(0f, Math.min(1f, f));
        float left = 1f - playlistSearchExpand;
        for (FrameLayout b : new FrameLayout[]{
                playlistSaveBtn, playlistDownloadBtn}) {
            if (b == null) continue;
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams) b.getLayoutParams();
            if (lp == null) continue;
            lp.width = Math.round(Ui.dp(this, 56) * left);
            lp.height = Ui.dp(this, 56);
            b.setLayoutParams(lp);
            b.setAlpha(left);
            float scale = 0.55f + 0.45f * left;
            b.setScaleX(scale);
            b.setScaleY(scale);
            b.setVisibility(playlistSearchExpand >= 0.999f
                    ? View.GONE : View.VISIBLE);
            b.setEnabled(playlistSearchExpand < 0.5f);
        }
        if (playlistSearchBox != null
                && playlistSearchBox.getLayoutParams()
                        instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams)
                    playlistSearchBox.getLayoutParams();
            int m = Math.round(Ui.dp(this, 12) * left);
            lp.leftMargin = m;
            lp.rightMargin = m;
            playlistSearchBox.setLayoutParams(lp);
        }
    }

    private void animatePlaylistSearchExpand(boolean expand) {
        float target = expand ? 1f : 0f;
        if (playlistSearchAnim != null) playlistSearchAnim.cancel();
        if (Math.abs(playlistSearchExpand - target) < 0.001f) {
            applyPlaylistSearchExpand(target);
            return;
        }
        playlistSearchAnim = ValueAnimator.ofFloat(
                playlistSearchExpand, target);
        playlistSearchAnim.setDuration(Ui.animMs(this, 320));
        playlistSearchAnim.setInterpolator(
                new DecelerateInterpolator());
        playlistSearchAnim.addUpdateListener(a ->
                applyPlaylistSearchExpand(
                        (Float) a.getAnimatedValue()));
        playlistSearchAnim.start();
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
        // v1.29.7: font padding bawaan Plus Jakarta Sans
        // asimetris (winAscent jauh lebih besar), tulisan
        // terlihat turun dari tengah kolom. Tanpa font
        // padding + geser 1dp, placeholder/teks ketikan
        // tepat di tengah vertikal di semua playlist.
        box.setIncludeFontPadding(false);
        box.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16),
                Ui.dp(this, 1));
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
            searchWasFocused = hasFocus;
            animatePlaylistSearchExpand(hasFocus);
            if (hasFocus) scrollPlaylistSearchUp();
        });
        if (searchWasFocused) {
            box.post(() -> {
                if (!destroyed && playlistSearchBox == box) {
                    box.requestFocus();
                    box.setSelection(box.getText().length());
                }
            });
        }
        box.setOnEditorActionListener((v, actionId, event) -> {
            try {
                InputMethodManager imm = (InputMethodManager)
                        getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(
                        v.getWindowToken(), 0);
            } catch (Throwable ignored) {}
            return true;
        });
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
            int top = 0;
            View v = playlistSearchBox;
            while (v != null && v != content) {
                top += v.getTop();
                v = v.getParent() instanceof View
                        ? (View) v.getParent() : null;
            }
            int target = Math.max(0, top
                    - insetTopPx - Ui.dp(this, 64));
            scroll.smoothScrollTo(0, target);
        }, 120);
    }

    /** Filter daftar playlist menurut query (judul/artis/album). */
    private static String foldSearch(String t) {
        return java.text.Normalizer.normalize(nz(t),
                java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{Mn}+", "")
                .replace('\u00A0', ' ')
                .toLowerCase(Locale.ROOT);
    }

    private List<Api.Item> filteredSongs(List<Api.Item> songs) {
        String q = foldSearch(playlistQuery).trim();
        if (q.isEmpty() || songs == null) return songs;
        List<Api.Item> out = new ArrayList<>();
        for (Api.Item s : songs) {
            if (s == null) continue;
            if (foldSearch(s.title).contains(q)
                    || foldSearch(s.artist).contains(q)
                    || foldSearch(s.album).contains(q)) {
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
        // Tanpa cap mati 400: tombol tampilkan lagi selalu
        // menambah sampai seluruh daftar terjangkau.
        int limit = songRowLimit;
        for (Api.Item song : displayedSongs) {
            if (shown >= limit) break;
            shown++;
            // Konteks = daftar yang tampil (hasil sortir), jadi
            // antrean mengikuti urutan ini persis. Nomor trek
            // album = nomor asli, bukan posisi hasil sortir.
            if (albumNumbered) {
                int trackNo = originalSongs.indexOf(song) + 1;
                songListBox.addView(numberedRow(song,
                        trackNo > 0 ? trackNo : shown));
            } else {
                songListBox.addView(Ui.songRow(this, song,
                        displayedSongs, true));
            }
        }
        recolorContent(songListBox);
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
        boolean current = nz(song.videoId).equals(currentVideoId)
                && !currentVideoId.isEmpty();
        TextView num = Ui.text(this,
                current ? (currentPlaying ? "▶" : "❚❚")
                        : String.valueOf(number), 16,
                current, current ? Ui.ACCENT
                        : dynamicAccent != 0 ? dynamicAccent
                                : p.muted);
        num.setTag("dynamicAccent");
        num.setGravity(Gravity.CENTER);
        row.addView(num, new LinearLayout.LayoutParams(
                Ui.dp(this, 34), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mlp.leftMargin = Ui.dp(this, 10);
        TextView titleTv = Ui.oneLine(Ui.text(this, song.title,
                16.5f, current, current ? Ui.ACCENT : p.text));
        if (current) titleTv.setTag("keepColor");
        meta.addView(titleTv);
        if (!Ui.displayArtistOf(song).isEmpty()
                || song.explicit
                || song.playbackPositionSec > 0) {
            TextView artistTv = Ui.oneLine(Ui.text(this,
                    Ui.displayArtistOf(song)
                            + Ui.badgeSuffix(song), 14, false,
                    dynamicAccent != 0 ? dynamicAccent : p.muted));
            artistTv.setTag("dynamicAccent");
            meta.addView(artistTv);
        }
        row.addView(meta, mlp);
        FrameLayout dots = new FrameLayout(this);
        Ui.IconView icon = new Ui.IconView(this, Ui.IconView.DOTS);
        icon.setTag("dynamicIcon");
        icon.setIconColor(dynamicMuted != 0 ? dynamicMuted : p.muted);
        dots.addView(icon, Ui.centered(Ui.dp(this, 20), Ui.dp(this, 20)));
        Ui.a11y(dots, "Menu lagu " + nz(song.title), null);
        Ui.expandTouch(dots);
        dots.setOnClickListener(v -> songMenu(song.toSong()));
        row.addView(dots, new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 44)));
        Ui.a11y(row, number + ". " + nz(song.title)
                + (current ? (currentPlaying
                        ? ", sedang diputar" : ", dijeda") : "")
                + (Ui.displayArtistOf(song).isEmpty() ? ""
                        : ", " + Ui.displayArtistOf(song))
                + (song.explicit ? ", eksplisit" : ""), null);
        row.setOnClickListener(v -> playItem(song, displayedSongs));
        // Ada titik tiga: popup hanya dari titik tiga (v1.7.0).
        return row;
    }

    // ---- sort --------------------------------------------------------------

    /** Banding judul kolasi + angka alami (Bab 2 < Bab 10). */
    private static int compareNatural(Collator collator,
                                      String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int i2 = i, j2 = j;
                while (i2 < a.length()
                        && Character.isDigit(a.charAt(i2))) i2++;
                while (j2 < b.length()
                        && Character.isDigit(b.charAt(j2))) j2++;
                String na = a.substring(i, i2)
                        .replaceFirst("^0+(?!$)", "");
                String nb = b.substring(j, j2)
                        .replaceFirst("^0+(?!$)", "");
                if (na.length() != nb.length()) {
                    return na.length() - nb.length();
                }
                int c = na.compareTo(nb);
                if (c != 0) return c;
                i = i2; j = j2;
            } else {
                int c = collator.compare(
                        String.valueOf(ca), String.valueOf(cb));
                if (c != 0) return c;
                i++; j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    private List<Api.Item> sortedSongs() {
        List<Api.Item> list = new ArrayList<>(originalSongs);
        final Collator collator = Collator.getInstance(
                new Locale(Lang.code(this)));
        Comparator<Api.Item> byTitle = (a, b) ->
                compareNatural(collator, nz(a.title), nz(b.title));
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
                // Durasi tak dikenal (0) di akhir, bukan
                // terdepan sebagai "terpendek".
                Collections.sort(list, (a, b) -> {
                    int da = a.durationSec > 0
                            ? a.durationSec : Integer.MAX_VALUE;
                    int db = b.durationSec > 0
                            ? b.durationSec : Integer.MAX_VALUE;
                    int c = Integer.compare(da, db);
                    return c != 0 ? c : byTitle.compare(a, b);
                });
                break;
            case "durasi-panjang":
                Collections.sort(list, (a, b) -> {
                    int c = Integer.compare(
                            b.durationSec, a.durationSec);
                    return c != 0 ? c : byTitle.compare(a, b);
                });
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

    private void openDetailPlayer() {
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("tab", originTab);
        if (detailMini.getWidth() > 0) {
            int[] loc = new int[2];
            detailMini.getLocationOnScreen(loc);
            // v1.27.3 akar cover menghilang ke bawah:
            // getLocationOnScreen SUDAH menghitung
            // translationY menyusut (68dp x progress);
            // dulu ditambah lagi di sini, jadi target
            // morph cover 68dp terlalu rendah di halaman
            // detail, tidak kembali ke cover minibar.
            intent.putExtra("miniLeft", loc[0]);
            intent.putExtra("miniTop", loc[1]);
            intent.putExtra("miniRight",
                    loc[0] + detailMini.getWidth());
            intent.putExtra("miniBottom",
                    loc[1] + detailMini.getHeight());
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
        overridePendingTransition(0, 0);
    }

    /** v1.29.6: latar berubah (foto/video/tema):
     *  backdrop kaca mini/bottom/lingkaran disegarkan
     *  seperti halaman tab, tidak menunggu basi 4 detik. */
    private void refreshDetailFrosted() {
        Ui.refreshFrosted(detailMini);
        if (detailDockHolder != null
                && detailDockHolder.getChildCount() > 0) {
            Ui.refreshFrosted(detailDockHolder.getChildAt(0));
        }
        Ui.refreshFrosted(compactActiveCircle);
        Ui.refreshFrosted(compactSearchCircle);
    }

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
        // v1.27.3: geometri meta persis minibar tab.
        miniTitle = Ui.oneLine(Ui.text(this, "", 15, true, p.text));
        // Denny: penyanyi mini bar jelas terbaca di atas kaca
        // (bukan muted pudar), ukuran/letak tetap.
        miniArtist = Ui.oneLine(Ui.text(this, "", 13, false,
                p.dark ? 0xFFE5E5EA : 0xFF48484A));
        meta.addView(miniTitle);
        meta.addView(miniArtist);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaLp.setMarginStart(Ui.dp(this, 11));
        row.addView(meta, metaLp);
        miniPlayIcon = new Ui.IconView(this, Ui.IconView.PLAY);
        miniPlayIcon.setIconColor(p.text);
        FrameLayout playBtn = new FrameLayout(this);
        playBtn.addView(miniPlayIcon, Ui.centered(Ui.dp(this, 27),
                Ui.dp(this, 27)));
        miniSpinner = new Ui.Spinner(this, p.muted);
        miniSpinner.setVisibility(View.GONE);
        playBtn.addView(miniSpinner, Ui.centered(Ui.dp(this, 22),
                Ui.dp(this, 22)));
        Ui.a11y(playBtn, "Putar atau jeda", null);
        Ui.ripple(playBtn, 999, p.dark);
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
        nextBtn.addView(nextIcon, Ui.centered(Ui.dp(this, 25),
                Ui.dp(this, 25)));
        Ui.a11y(nextBtn, "Lagu berikutnya", null);
        Ui.ripple(nextBtn, 999, p.dark);
        Ui.expandTouch(nextBtn);
        nextBtn.setOnClickListener(v -> {
            startService(new Intent(this, PlayerService.class)
                    .setAction(PlayerService.ACTION_NEXT));
            mainHandler.postDelayed(this::refreshDetailMini, 350);
        });
        row.addView(nextBtn, new LinearLayout.LayoutParams(
                Ui.dp(this, 40), Ui.dp(this, 44)));
        detailMini.addView(row, Ui.matchParent());
        // v1.27.3 (Denny): minibar halaman detail persis
        // minibar tab/Lihat Semua — ripple, ketuk buka
        // pemutar, geser ke bawah tutup antrean.
        detailMini.setClickable(true);
        Ui.ripple(detailMini, 999, p.dark);
        detailMini.setOnClickListener(v -> openDetailPlayer());
        final float[] downY = {0f};
        final float[] downX = {0f};
        final float[] baseTy = {0f};
        final boolean[] swiped = {false};
        final int[] activePointer = {-1};
        detailMini.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    activePointer[0] = e.getPointerId(0);
                    downY[0] = e.getRawY();
                    downX[0] = e.getRawX();
                    // Posisi menyusut saat ini (68dp x progress)
                    // adalah dasar; geser menambah di atasnya.
                    baseTy[0] = Ui.dp(this, 68) * compactProgress;
                    swiped[0] = false;
                    Ui.pressRipple(detailMini, e.getX(), e.getY());
                    return true;
                case MotionEvent.ACTION_POINTER_DOWN:
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (e.findPointerIndex(activePointer[0]) < 0)
                        return true;
                    float dy = e.getRawY() - downY[0];
                    if (dy > 0) {
                        detailMini.setTranslationY(
                                baseTy[0] + dy * 0.7f);
                        if (dy > Ui.dp(this, 44)) swiped[0] = true;
                        if (dy > Ui.dp(this, 14))
                            Ui.releaseRipple(detailMini);
                    }
                    return true;
                }
                case MotionEvent.ACTION_POINTER_UP:
                    if (e.getPointerId(e.getActionIndex())
                            == activePointer[0]) {
                        activePointer[0] = -1;
                        swiped[0] = false;
                        Ui.releaseRipple(detailMini);
                        detailMini.animate()
                                .translationY(baseTy[0])
                                .setDuration(Ui.animMs(this, 180))
                                .start();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    activePointer[0] = -1;
                    swiped[0] = false;
                    Ui.releaseRipple(detailMini);
                    detailMini.animate().translationY(baseTy[0])
                            .setDuration(Ui.animMs(this, 180))
                            .start();
                    return true;
                case MotionEvent.ACTION_UP: {
                    if (activePointer[0] < 0) return true;
                    activePointer[0] = -1;
                    Ui.releaseRipple(detailMini);
                    float dy = e.getRawY() - downY[0];
                    float dx = e.getRawX() - downX[0];
                    if (swiped[0] || dy > Ui.dp(this, 64)) {
                        detailMini.animate()
                                .translationY(baseTy[0]
                                        + Ui.dp(this, 120))
                                .alpha(0f)
                                .setDuration(Ui.animMs(this, 220))
                                .withEndAction(() -> {
                                    detailMini.setTranslationY(
                                            baseTy[0]);
                                    detailMini.setAlpha(1f);
                                    startService(new Intent(this,
                                            PlayerService.class)
                                            .setAction(PlayerService
                                                    .ACTION_STOP));
                                    mainHandler.postDelayed(
                                            this::refreshDetailMini,
                                            250);
                                }).start();
                    } else {
                        detailMini.animate()
                                .translationY(baseTy[0])
                                .setDuration(Ui.animMs(this, 180))
                                .start();
                        if (Math.abs(dy) < Ui.dp(this, 14)
                                && Math.abs(dx) < Ui.dp(this, 14)) {
                            openDetailPlayer();
                        }
                    }
                    return true;
                }
                default:
                    return true;
            }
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
            String shownLabel = Lang.t(this, labels[i]);
            TextView label = Ui.oneLine(Ui.text(this, labels[i],
                    shownLabel.length() > 9 ? 9.5f : 10.5f, i == originTab,
                    i == originTab ? p.text : (darkTheme ? 0xFFD1D1D6 : 0xFF3A3A3C))); // v1.7.3 hitam
            label.setGravity(Gravity.CENTER);
            // v1.29.6 (Denny): ukuran teks label persis
            // halaman tab, autosize 8-11sp yang sama.
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                label.setAutoSizeTextTypeUniformWithConfiguration(
                        8, 11, 1,
                        android.util.TypedValue.COMPLEX_UNIT_SP);
            }
            item.addView(label);
            // Ripple oval tab sama seperti dock utama:
            // warna ikon tab, terpotong slot, digerakkan
            // attachPillDrag. Oval aktif tidak berubah.
            Ui.rippleTint(item, 999, Ui.tabColor(i), darkTheme);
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
        // v1.29.6 (Denny): blur kaca detail persis tab:
        // snapshot memasukkan SEMUA lapisan latar asli
        // terbaru (bgBlur + crossfade bgBlurNext +
        // overlay tema bgFade) lalu isi scroll dan
        // overlay Lihat Semua, untuk mini, bottom bar,
        // dan kedua lingkaran menyusut. Sebelumnya
        // bgBlurNext/bgFade terlewat, jadi kaca lebih
        // jenuh/tertinggal dari latar di belakangnya.
        View exploreOverlay = explorePages == null ? null
                : explorePages.overlayView();
        Ui.installFrosted(detailMini, darkTheme, bgBlur,
                bgBlurNext, bgFade, scroll, exploreOverlay);
        if (detailDockHolder != null
                && detailDockHolder.getChildCount() > 0) {
            Ui.installFrosted(detailDockHolder.getChildAt(0),
                    darkTheme, bgBlur, bgBlurNext, bgFade,
                    scroll, exploreOverlay);
        }
        Ui.installFrosted(compactActiveCircle, darkTheme,
                bgBlur, bgBlurNext, bgFade, scroll,
                exploreOverlay);
        Ui.installFrosted(compactSearchCircle, darkTheme,
                bgBlur, bgBlurNext, bgFade, scroll,
                exploreOverlay);
        if (scroll != null) {
            scroll.setOnScrollChangeListener((v, x, y, ox, oy) -> {
                // Replika latar overlay video artis harus
                // digambar ulang sejajar layar tiap geser
                // (v1.29.5, garis saat scroll).
                if (artistMotionFade != null
                        && artistMotionFade.getAlpha() > 0f) {
                    artistMotionFade.invalidate();
                }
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
                Math.round(Ui.dp(this, 12) * compactProgress),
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
            int screenW = Ui.windowWidth(this);
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams)
                            detailMini.getLayoutParams();
            int fullW = screenW - Ui.dp(this, 32);
            int pillW = Math.max(Ui.dp(this, 120),
                    screenW - Ui.dp(this, 168));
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
            currentVideoId = "";
            currentPlaying = false;
            // Dock tidak tertinggal tak terlihat + lingkaran
            // compact yatim saat lagu berhenti.
            if (compactProgress != 0f) setCompact(false);
            return;
        }
        boolean changed = !nz(song.videoId).equals(currentVideoId)
                || PlayerService.isPlaying() != currentPlaying;
        currentVideoId = nz(song.videoId);
        currentPlaying = PlayerService.isPlaying();
        if (changed && content != null) {
            // Penanda aktif rak geser (Top songs) tanpa
            // membangun ulang halaman artis.
            Ui.refreshSongRowMarkers(content, darkTheme);
        }
        if (changed && songListBox != null
                && !displayedSongs.isEmpty()) {
            // Penanda lagu aktif mengikuti lagu yang bunyi.
            int y = scroll == null ? 0 : scroll.getScrollY();
            renderSongList();
            if (y > 0 && scroll != null) {
                scroll.post(() -> scroll.scrollTo(0, y));
            }
        }
        detailMini.setVisibility(View.VISIBLE);
        if (!song.videoId.equals(miniForVid)) {
            miniForVid = song.videoId;
            miniTitle.setText(song.title == null ? "" : song.title);
            miniArtist.setText(InnerTube.cleanDisplayArtistText(
                    song.displayArtist == null
                            || song.displayArtist.isEmpty()
                            ? nz(song.artist)
                            : song.displayArtist,
                    nz(song.artistId)));
            Img.load(miniCover, song.thumbnail, 120);
        }
        miniPlayIcon.setType(PlayerService.isPlaying()
                ? Ui.IconView.PAUSE : Ui.IconView.PLAY);
        // v1.27.3: tanda loading sama seperti minibar tab.
        if (miniSpinner != null) {
            int spinnerVis = PlayerService.buffering
                    ? View.VISIBLE : View.GONE;
            if (miniSpinner.getVisibility() != spinnerVis)
                miniSpinner.setVisibility(spinnerVis);
            int playVis = PlayerService.buffering
                    ? View.GONE : View.VISIBLE;
            if (miniPlayIcon.getVisibility() != playVis)
                miniPlayIcon.setVisibility(playVis);
        }
        if (detailMini != null) {
            Ui.a11y(detailMini, nz(song.title)
                    + (nz(song.artist).isEmpty() ? ""
                            : ", " + song.artist)
                    + (PlayerService.isPlaying()
                            ? ", sedang diputar" : ", dijeda")
                    + ", ketuk untuk membuka pemutar", null);
        }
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
            // Blend with fade overlay at song list. Overlay
            // album/playlist/podcast dikurangi (mock
            // v1.27.5), jadi baurannya ikut lebih tipis
            // supaya pilihan teks terang/gelap tetap jujur
            // terhadap latar yang benar-benar tampil.
            Ui.P p = Ui.palette(darkTheme);
            float a = coverBlendPage
                    ? (darkTheme ? 0.45f : 0.28f) : 0.55f;
            r = Math.round(r * (1 - a) + Color.red(p.bg) * a);
            g = Math.round(g * (1 - a) + Color.green(p.bg) * a);
            b = Math.round(b * (1 - a) + Color.blue(p.bg) * a);
            // Luminansi relatif WCAG (linearisasi sRGB),
            // bukan rata-rata gamma sederhana.
            double lum = 0.2126 * lin(r) + 0.7152 * lin(g)
                    + 0.0722 * lin(b);
            boolean lightBg = lum > 0.18;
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

    private static double lin(long v) {
        double c = v / 255.0;
        return c <= 0.03928 ? c / 12.92
                : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private void recolorContent(View v) {
        if (v == null || dynamicText == 0) return;
        if (v instanceof Ui.IconView
                && "dynamicIcon".equals(v.getTag())) {
            Ui.IconView icon = (Ui.IconView) v;
            icon.setIconColor(dynamicMuted);
            icon.invalidate();
        }
        if (v instanceof BarcodeView
                && "dynamicMuted".equals(v.getTag())) {
            ((BarcodeView) v).setBarColor(dynamicMuted);
        }
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            // Keep accent (Acak) and hero artist name (white+shadow).
            int cur = t.getCurrentTextColor();
            if ("dynamicMuted".equals(t.getTag())) {
                t.setTextColor(dynamicMuted);
            } else if ("dynamicAccent".equals(t.getTag())) {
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
            out.add(copySection(s, items));
        }
        return out;
    }

    private Api.Section copySection(Api.Section s,
                                    List<Api.Item> items) {
        Api.Section copy = new Api.Section(nz(s.title),
                nz(s.subtitle), items);
        copy.moreBrowseId = nz(s.moreBrowseId);
        copy.moreParams = nz(s.moreParams);
        copy.videoShelf = s.videoShelf;
        copy.incomplete = s.incomplete;
        copy.contentIncomplete = s.contentIncomplete;
        copy.failed = s.failed;
        copy.authExpired = s.authExpired;
        copy.errorKind = nz(s.errorKind);
        copy.droppedCount = s.droppedCount;
        copy.pendingSwapCount = s.pendingSwapCount;
        copy.shelfKind = nz(s.shelfKind);
        return copy;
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
        // Rak rilisan (Single/EP/Album) bukan duplikat
        // lagu teratas walau lagu benihnya sama dengan
        // top songs (BABYMONSTER: section-nya hilang).
        if (java.util.regex.Pattern.compile(
                "\\b(album|single|singel|ep)\\b",
                java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(nz(s.title)).find()) return false;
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
        playGen++;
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
        // Ketukan terakhir menang: hasil muatan lama tidak
        // membajak pilihan terbaru.
        final int gen = ++playGen;
        Ui.io(() -> {
            Api.GridResult result = null;
            try { result = Api.browseSongsResult(target); }
            catch (Throwable ignored) {}
            final Api.GridResult got = result;
            Ui.main(() -> {
                if (destroyed || gen != playGen) return;
                if (got == null || got.items == null
                        || got.items.isEmpty()) {
                    toast(got != null && got.authExpired
                            ? "Sesi berakhir. Masuk lagi lalu coba lagi"
                            : "Tidak ada lagu yang bisa diputar");
                } else {
                    if (got.incomplete || got.droppedCount > 0) {
                        toast("Sebagian lagu belum bisa dimuat");
                    }
                    playItems(got.items, 0);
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
            i.putExtra("artist", InnerTube.cleanArtistText(
                    nz(target.artist), nz(target.artistId)));
            i.putExtra("artistId", nz(target.artistId));
            i.putExtra("album", InnerTube.cleanAlbumText(
                    nz(target.album), nz(target.albumId)));
            i.putExtra("albumId", nz(target.albumId));
            i.putExtra("displayArtist",
                    InnerTube.cleanDisplayArtistText(
                            nz(target.displayArtist),
                            nz(target.artistId)));
            i.putExtra("params", nz(target.params));
            i.putExtra("pageType", nz(target.pageType));
            i.putExtra("setVideoId", nz(target.setVideoId));
            i.putExtra("musicVideoType", nz(target.musicVideoType));
            i.putExtra("durationSec", target.durationSec);
            i.putExtra("owned", target.owned);
            i.putExtra("ownedKnown", target.ownedKnown);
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
        // "Hapus dari playlist ini" hanya playlist milik
        // sendiri: bukan mix, bukan playlist orang, dan
        // VL... dikenali sebagai playlistId-nya.
        if (!pageIsPlaylist || pageIsAlbum || pageIsPodcast
                || !Auth.isLoggedIn(this)) return "";
        if (item != null && item.ownedKnown && !item.owned) {
            return "";
        }
        String pid = firstNonEmpty(
                item == null ? "" : nz(item.playlistId),
                detail == null ? "" : nz(detail.playlistId));
        if (pid.isEmpty() && item != null
                && nz(item.browseId).startsWith("VL")) {
            pid = nz(item.browseId).substring(2);
        }
        if (pid.startsWith("VL")) pid = pid.substring(2);
        // Mix/radio (RD...) bukan playlist yang bisa diedit.
        if (pid.startsWith("RD") || pid.startsWith("OLAK")) {
            return "";
        }
        return pid;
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
        // Overlay Lihat Semua di Detail: dock/mini ikut
        // morph menyusut seperti halaman utama.
        if (scrollView == null) return;
        scrollView.setOnScrollChangeListener((v, x, y, ox, oy) -> {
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
                if (compactProgress > 0f && compactProgress < 1f) {
                    setCompact(compactProgress >= 0.5f);
                }
            };
            mainHandler.postDelayed(compactSnap, 160);
        });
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
